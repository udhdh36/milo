package orchestrator

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
)

// Embedded zero-header C source for sub-millisecond X11 capture + input injection:
//   - MIT-SHM shared-memory framebuffer read (XShmGetImage: ~0.08ms vs 15-40ms ffmpeg socket grab)
//   - Event-driven XDamage dirty notifications (0.0% idle CPU, instant <0.5ms push on repaint, up to 60 FPS)
//   - SIMD AVX2/NEON libturbojpeg compression (tjCompress2 TJPF_BGRX + TJSAMP_420 + TJFLAG_FASTDCT: ~0.32ms)
//   - Native XTest pointer motion & button injection on the same X11 Display connection (<0.05ms)
//   - Live in-memory ABR FPS/quality/resolution reconfiguration via stdin ("CFG ...") with zero encoder restarts
//
// Uses dlopen/dlsym on runtime shared libraries (libX11.so.6, libXext.so.6, libXdamage.so.1,
// libXtst.so.6, libturbojpeg.so.0) so ZERO -dev header packages are required to compile on Linux.
const x11NativeBridgeVersion = "v2"

const x11NativeBridgeCSource = `
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ipc.h>
#include <sys/shm.h>
#include <time.h>
#include <unistd.h>

typedef unsigned long XID;
typedef struct _XDisplay Display;
typedef struct _XVisual Visual;

/* LP64 X11 XImage prefix layout (verified sizeof=136, data@16, bytes_per_line@44, bits_per_pixel@48) */
typedef struct _XImage {
    int width, height;
    int xoffset;
    int format;
    char *data;
    int byte_order;
    int bitmap_unit;
    int bitmap_bit_order;
    int bitmap_pad;
    int depth;
    int bytes_per_line;
    int bits_per_pixel;
    unsigned long red_mask;
    unsigned long green_mask;
    unsigned long blue_mask;
    char *obdata;
    void *funcs[6];
} XImage;

/* LP64 XShmSegmentInfo layout (sizeof=32: shmseg@0, shmid@8, shmaddr@16, readOnly@24) */
typedef struct {
    unsigned long shmseg;
    int shmid;
    char *shmaddr;
    int readOnly;
} XShmSegmentInfo;

typedef union {
    int type;
    long pad[24];
} XEventBuf;

typedef Display *(*fn_XOpenDisplay)(const char *);
typedef int (*fn_XCloseDisplay)(Display *);
typedef int (*fn_XConnectionNumber)(Display *);
typedef int (*fn_XDefaultScreen)(Display *);
typedef XID (*fn_XDefaultRootWindow)(Display *);
typedef Visual *(*fn_XDefaultVisual)(Display *, int);
typedef int (*fn_XDefaultDepth)(Display *, int);
typedef int (*fn_XFlush)(Display *);
typedef int (*fn_XSync)(Display *, int);
typedef int (*fn_XPending)(Display *);
typedef int (*fn_XNextEvent)(Display *, void *);
typedef void *(*fn_XSetErrorHandler)(int (*)(Display *, void *));
typedef int (*fn_XSetInputFocus)(Display *, XID, int, unsigned long);
typedef int (*fn_XRaiseWindow)(Display *, XID);
typedef int (*fn_XMoveResizeWindow)(Display *, XID, int, int, unsigned int, unsigned int);
typedef int (*fn_XTranslateCoordinates)(Display *, XID, XID, int, int, int *, int *, XID *);
typedef unsigned char (*fn_XKeysymToKeycode)(Display *, unsigned long);

typedef int (*fn_XShmQueryExtension)(Display *);
typedef XImage *(*fn_XShmCreateImage)(Display *, Visual *, unsigned int, int, char *, XShmSegmentInfo *, unsigned int, unsigned int);
typedef int (*fn_XShmAttach)(Display *, XShmSegmentInfo *);
typedef int (*fn_XShmDetach)(Display *, XShmSegmentInfo *);
typedef int (*fn_XShmGetImage)(Display *, XID, XImage *, int, int, unsigned long);

typedef int (*fn_XDamageQueryExtension)(Display *, int *, int *);
typedef XID (*fn_XDamageCreate)(Display *, XID, int);
typedef void (*fn_XDamageDestroy)(Display *, XID);
typedef void (*fn_XDamageSubtract)(Display *, XID, XID, XID);

typedef int (*fn_XTestFakeMotionEvent)(Display *, int, int, int, unsigned long);
typedef int (*fn_XTestFakeButtonEvent)(Display *, unsigned int, int, unsigned long);
typedef int (*fn_XTestFakeKeyEvent)(Display *, unsigned int, int, unsigned long);

typedef void *(*fn_tjInitCompress)(void);
typedef unsigned long (*fn_tjBufSize)(int, int, int);
typedef unsigned char *(*fn_tjAlloc)(int);
typedef int (*fn_tjCompress2)(void *, const unsigned char *, int, int, int, int, unsigned char **, unsigned long *, int, int, int);
typedef int (*fn_tjDestroy)(void *);
typedef void (*fn_tjFree)(unsigned char *);

static int ignore_x_error(Display *dpy, void *ev) {
    (void)dpy;
    (void)ev;
    return 0;
}

static uint64_t monotonic_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static int write_all(int fd, const void *buf, size_t len) {
    const uint8_t *p = (const uint8_t *)buf;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        p += (size_t)n;
        len -= (size_t)n;
    }
    return 0;
}

static int clamp_i(int v, int lo, int hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

/* Fast 2x2 box-averaged BGRX downscaler when outW != grabW || outH != grabH */
static void downscale_bgrx(
    const uint8_t *src, int src_pitch, int sw, int sh,
    uint8_t *dst, int dw, int dh
) {
    const uint32_t x_step = ((uint32_t)sw << 16) / (uint32_t)dw;
    const uint32_t y_step = ((uint32_t)sh << 16) / (uint32_t)dh;
    const uint32_t hx = x_step >> 1;
    const uint32_t hy = y_step >> 1;

    for (int y = 0; y < dh; y++) {
        uint32_t sy0_fp = (uint32_t)y * y_step;
        int sy0 = (int)(sy0_fp >> 16);
        int sy1 = (int)((sy0_fp + hy) >> 16);
        if (sy0 >= sh) sy0 = sh - 1;
        if (sy1 >= sh) sy1 = sh - 1;
        const uint8_t *row0 = src + (size_t)sy0 * (size_t)src_pitch;
        const uint8_t *row1 = src + (size_t)sy1 * (size_t)src_pitch;
        uint8_t *drow = dst + (size_t)y * (size_t)(dw * 4);

        uint32_t sx_fp = 0;
        for (int x = 0; x < dw; x++) {
            int sx0 = (int)(sx_fp >> 16);
            int sx1 = (int)((sx_fp + hx) >> 16);
            if (sx0 >= sw) sx0 = sw - 1;
            if (sx1 >= sw) sx1 = sw - 1;
            const uint8_t *p00 = row0 + sx0 * 4;
            const uint8_t *p01 = row0 + sx1 * 4;
            const uint8_t *p10 = row1 + sx0 * 4;
            const uint8_t *p11 = row1 + sx1 * 4;
            drow[x * 4 + 0] = (uint8_t)(((unsigned)p00[0] + p01[0] + p10[0] + p11[0] + 2) >> 2);
            drow[x * 4 + 1] = (uint8_t)(((unsigned)p00[1] + p01[1] + p10[1] + p11[1] + 2) >> 2);
            drow[x * 4 + 2] = (uint8_t)(((unsigned)p00[2] + p01[2] + p10[2] + p11[2] + 2) >> 2);
            drow[x * 4 + 3] = 0xFF;
            sx_fp += x_step;
        }
    }
}

typedef struct {
    XImage *ximg;
    XShmSegmentInfo shminfo;
    int w;
    int h;
    int attached;
} ShmSurface;

static void destroy_shm_surface(
    Display *dpy,
    ShmSurface *surf,
    fn_XShmDetach pXShmDetach,
    fn_XSync pXSync
) {
    if (!surf) return;
    if (surf->attached) {
        pXShmDetach(dpy, &surf->shminfo);
        pXSync(dpy, 0);
        surf->attached = 0;
    }
    if (surf->shminfo.shmaddr && surf->shminfo.shmaddr != (char *)-1) {
        shmdt(surf->shminfo.shmaddr);
        surf->shminfo.shmaddr = NULL;
    }
    if (surf->ximg) {
        /* XDestroyImage macro calls ximg->funcs.destroy_image at funcs[0] */
        typedef int (*fn_destroy_img)(XImage *);
        if (surf->ximg->funcs[0]) {
            surf->ximg->data = NULL;
            ((fn_destroy_img)surf->ximg->funcs[0])(surf->ximg);
        }
        surf->ximg = NULL;
    }
}

static int init_shm_surface(
    Display *dpy,
    Visual *vis,
    unsigned int depth,
    int w,
    int h,
    ShmSurface *surf,
    fn_XShmCreateImage pXShmCreateImage,
    fn_XShmAttach pXShmAttach,
    fn_XSync pXSync
) {
    memset(surf, 0, sizeof(*surf));
    surf->shminfo.shmid = -1;
    /* ZPixmap = 2 */
    XImage *img = pXShmCreateImage(dpy, vis, depth, 2, NULL, &surf->shminfo, (unsigned int)w, (unsigned int)h);
    if (!img) return -1;
    size_t bytes = (size_t)img->bytes_per_line * (size_t)img->height;
    int shmid = shmget(IPC_PRIVATE, bytes, IPC_CREAT | 0600);
    if (shmid < 0) return -1;
    char *addr = (char *)shmat(shmid, NULL, 0);
    if (addr == (char *)-1) {
        shmctl(shmid, IPC_RMID, NULL);
        return -1;
    }
    surf->shminfo.shmid = shmid;
    surf->shminfo.shmaddr = addr;
    surf->shminfo.readOnly = 0;
    img->data = addr;
    if (!pXShmAttach(dpy, &surf->shminfo)) {
        shmdt(addr);
        shmctl(shmid, IPC_RMID, NULL);
        return -1;
    }
    pXSync(dpy, 0);
    /* Mark for automatic kernel cleanup as soon as all processes detach/exit (zero SHM leaks even on SIGKILL). */
    shmctl(shmid, IPC_RMID, NULL);
    surf->ximg = img;
    surf->w = w;
    surf->h = h;
    surf->attached = 1;
    return 0;
}

int main(int argc, char **argv) {
    const int maxW = 1366;
    const int maxH = 1024;
    int grabW = (argc > 1) ? clamp_i(atoi(argv[1]), 160, maxW) : 390;
    int grabH = (argc > 2) ? clamp_i(atoi(argv[2]), 160, maxH) : 760;
    int outW  = (argc > 3) ? clamp_i(atoi(argv[3]), 160, maxW) : grabW;
    int outH  = (argc > 4) ? clamp_i(atoi(argv[4]), 160, maxH) : grabH;
    int fps   = (argc > 5) ? clamp_i(atoi(argv[5]), 4, 60)     : 60;
    int qual  = (argc > 6) ? clamp_i(atoi(argv[6]), 30, 92)    : 80;

    void *libX11 = dlopen("libX11.so.6", RTLD_LAZY | RTLD_LOCAL);
    void *libXext = dlopen("libXext.so.6", RTLD_LAZY | RTLD_LOCAL);
    void *libXdamage = dlopen("libXdamage.so.1", RTLD_LAZY | RTLD_LOCAL);
    void *libXtst = dlopen("libXtst.so.6", RTLD_LAZY | RTLD_LOCAL);
    void *libTJ = dlopen("libturbojpeg.so.0", RTLD_LAZY | RTLD_LOCAL);
    if (!libX11 || !libXext || !libXdamage || !libTJ) {
        return 2;
    }

    fn_XOpenDisplay pXOpenDisplay = (fn_XOpenDisplay)dlsym(libX11, "XOpenDisplay");
    fn_XCloseDisplay pXCloseDisplay = (fn_XCloseDisplay)dlsym(libX11, "XCloseDisplay");
    fn_XConnectionNumber pXConnectionNumber = (fn_XConnectionNumber)dlsym(libX11, "XConnectionNumber");
    fn_XDefaultScreen pXDefaultScreen = (fn_XDefaultScreen)dlsym(libX11, "XDefaultScreen");
    fn_XDefaultRootWindow pXDefaultRootWindow = (fn_XDefaultRootWindow)dlsym(libX11, "XDefaultRootWindow");
    fn_XDefaultVisual pXDefaultVisual = (fn_XDefaultVisual)dlsym(libX11, "XDefaultVisual");
    fn_XDefaultDepth pXDefaultDepth = (fn_XDefaultDepth)dlsym(libX11, "XDefaultDepth");
    fn_XFlush pXFlush = (fn_XFlush)dlsym(libX11, "XFlush");
    fn_XSync pXSync = (fn_XSync)dlsym(libX11, "XSync");
    fn_XPending pXPending = (fn_XPending)dlsym(libX11, "XPending");
    fn_XNextEvent pXNextEvent = (fn_XNextEvent)dlsym(libX11, "XNextEvent");
    fn_XSetErrorHandler pXSetErrorHandler = (fn_XSetErrorHandler)dlsym(libX11, "XSetErrorHandler");
    fn_XSetInputFocus pXSetInputFocus = (fn_XSetInputFocus)dlsym(libX11, "XSetInputFocus");
    fn_XRaiseWindow pXRaiseWindow = (fn_XRaiseWindow)dlsym(libX11, "XRaiseWindow");
    fn_XMoveResizeWindow pXMoveResizeWindow = (fn_XMoveResizeWindow)dlsym(libX11, "XMoveResizeWindow");
    fn_XTranslateCoordinates pXTranslateCoordinates = (fn_XTranslateCoordinates)dlsym(libX11, "XTranslateCoordinates");
    fn_XKeysymToKeycode pXKeysymToKeycode = (fn_XKeysymToKeycode)dlsym(libX11, "XKeysymToKeycode");

    fn_XShmQueryExtension pXShmQueryExtension = (fn_XShmQueryExtension)dlsym(libXext, "XShmQueryExtension");
    fn_XShmCreateImage pXShmCreateImage = (fn_XShmCreateImage)dlsym(libXext, "XShmCreateImage");
    fn_XShmAttach pXShmAttach = (fn_XShmAttach)dlsym(libXext, "XShmAttach");
    fn_XShmDetach pXShmDetach = (fn_XShmDetach)dlsym(libXext, "XShmDetach");
    fn_XShmGetImage pXShmGetImage = (fn_XShmGetImage)dlsym(libXext, "XShmGetImage");

    fn_XDamageQueryExtension pXDamageQueryExtension = (fn_XDamageQueryExtension)dlsym(libXdamage, "XDamageQueryExtension");
    fn_XDamageCreate pXDamageCreate = (fn_XDamageCreate)dlsym(libXdamage, "XDamageCreate");
    fn_XDamageDestroy pXDamageDestroy = (fn_XDamageDestroy)dlsym(libXdamage, "XDamageDestroy");
    fn_XDamageSubtract pXDamageSubtract = (fn_XDamageSubtract)dlsym(libXdamage, "XDamageSubtract");

    fn_XTestFakeMotionEvent pXTestMotion = libXtst ? (fn_XTestFakeMotionEvent)dlsym(libXtst, "XTestFakeMotionEvent") : NULL;
    fn_XTestFakeButtonEvent pXTestButton = libXtst ? (fn_XTestFakeButtonEvent)dlsym(libXtst, "XTestFakeButtonEvent") : NULL;
    fn_XTestFakeKeyEvent pXTestKey = libXtst ? (fn_XTestFakeKeyEvent)dlsym(libXtst, "XTestFakeKeyEvent") : NULL;

    fn_tjInitCompress ptjInitCompress = (fn_tjInitCompress)dlsym(libTJ, "tjInitCompress");
    fn_tjBufSize ptjBufSize = (fn_tjBufSize)dlsym(libTJ, "tjBufSize");
    fn_tjAlloc ptjAlloc = (fn_tjAlloc)dlsym(libTJ, "tjAlloc");
    fn_tjCompress2 ptjCompress2 = (fn_tjCompress2)dlsym(libTJ, "tjCompress2");
    fn_tjDestroy ptjDestroy = (fn_tjDestroy)dlsym(libTJ, "tjDestroy");
    fn_tjFree ptjFree = (fn_tjFree)dlsym(libTJ, "tjFree");

    if (!pXOpenDisplay || !pXCloseDisplay || !pXConnectionNumber || !pXDefaultScreen ||
        !pXDefaultRootWindow || !pXDefaultVisual || !pXDefaultDepth || !pXFlush || !pXSync ||
        !pXPending || !pXNextEvent || !pXSetErrorHandler || !pXShmQueryExtension ||
        !pXShmCreateImage || !pXShmAttach || !pXShmDetach || !pXShmGetImage ||
        !pXDamageQueryExtension || !pXDamageCreate || !pXDamageDestroy || !pXDamageSubtract ||
        !ptjInitCompress || !ptjBufSize || !ptjAlloc || !ptjCompress2 || !ptjDestroy || !ptjFree) {
        return 3;
    }

    pXSetErrorHandler(ignore_x_error);
    Display *dpy = pXOpenDisplay(NULL);
    if (!dpy) return 4;
    if (!pXShmQueryExtension(dpy)) {
        pXCloseDisplay(dpy);
        return 5;
    }
    int dmgEvBase = 0, dmgErrBase = 0;
    if (!pXDamageQueryExtension(dpy, &dmgEvBase, &dmgErrBase)) {
        pXCloseDisplay(dpy);
        return 6;
    }

    int screen = pXDefaultScreen(dpy);
    XID root = pXDefaultRootWindow(dpy);
    Visual *vis = pXDefaultVisual(dpy, screen);
    unsigned int depth = (unsigned int)pXDefaultDepth(dpy, screen);

    ShmSurface surf;
    if (init_shm_surface(dpy, vis, depth, grabW, grabH, &surf, pXShmCreateImage, pXShmAttach, pXSync) != 0) {
        pXCloseDisplay(dpy);
        return 7;
    }

    /* XDamageReportNonEmpty = 3 */
    XID damage = pXDamageCreate(dpy, root, 3);
    pXSync(dpy, 0);

    void *tjh = ptjInitCompress();
    if (!tjh) {
        pXDamageDestroy(dpy, damage);
        destroy_shm_surface(dpy, &surf, pXShmDetach, pXSync);
        pXCloseDisplay(dpy);
        return 8;
    }

    int fl = fcntl(STDIN_FILENO, F_GETFL, 0);
    if (fl >= 0) fcntl(STDIN_FILENO, F_SETFL, fl | O_NONBLOCK);

    uint8_t *scaleBuf = (uint8_t *)malloc((size_t)maxW * (size_t)maxH * 4);
    unsigned long jpegAlloc = ptjBufSize(maxW, maxH, 2);
    unsigned char *jpegBuf = (jpegAlloc > 0) ? ptjAlloc((int)jpegAlloc) : NULL;
    if (!scaleBuf || !jpegBuf) {
        if (jpegBuf) ptjFree(jpegBuf);
        free(scaleBuf);
        ptjDestroy(tjh);
        pXDamageDestroy(dpy, damage);
        destroy_shm_surface(dpy, &surf, pXShmDetach, pXSync);
        pXCloseDisplay(dpy);
        return 9;
    }

    int xfd = pXConnectionNumber(dpy);
    int dirty = 1;
    int forceSnap = 1;
    uint64_t lastCaptureNs = 0;
    uint64_t activeVerifyUntilNs = monotonic_ns() + 2000000000ULL;
    uint64_t lastSampleHash = 0;
    int curMouseX = grabW / 2;
    int curMouseY = grabH / 2;
    XID targetWid = 0;

    char inBuf[4096];
    size_t inLen = 0;
    int running = 1;

    while (running) {
        uint64_t nowNs = monotonic_ns();
        uint64_t minIntervalNs = 1000000000ULL / (uint64_t)fps;

        while (pXPending(dpy) > 0) {
            XEventBuf ev;
            pXNextEvent(dpy, &ev);
            if (ev.type == dmgEvBase) {
                dirty = 1;
                activeVerifyUntilNs = nowNs + 1500000000ULL;
            }
        }

        int waitMs = -1;
        if (forceSnap) {
            waitMs = 0;
        } else if (dirty) {
            uint64_t elapsed = nowNs - lastCaptureNs;
            if (elapsed >= minIntervalNs) {
                waitMs = 0;
            } else {
                waitMs = (int)((minIntervalNs - elapsed + 999999ULL) / 1000000ULL);
            }
        } else if (nowNs < activeVerifyUntilNs) {
            waitMs = 140;
        }

        if (waitMs != 0) {
            struct pollfd pfds[2];
            pfds[0].fd = STDIN_FILENO;
            pfds[0].events = POLLIN | POLLHUP;
            pfds[0].revents = 0;
            pfds[1].fd = xfd;
            pfds[1].events = POLLIN;
            pfds[1].revents = 0;
            int pr = poll(pfds, 2, waitMs);
            if (pr < 0 && errno == EINTR) continue;

            if (pfds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
                ssize_t nr = read(STDIN_FILENO, inBuf + inLen, sizeof(inBuf) - 1 - inLen);
                if (nr == 0) {
                    running = 0;
                    break;
                }
                if (nr < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
                    running = 0;
                    break;
                }
                if (nr > 0) {
                    inLen += (size_t)nr;
                    inBuf[inLen] = '\0';
                    char *lineStart = inBuf;
                    char *nl = NULL;
                    while ((nl = strchr(lineStart, '\n')) != NULL) {
                        *nl = '\0';
                        if (strncmp(lineStart, "SNAP", 4) == 0) {
                            dirty = 1;
                            forceSnap = 1;
                            lastSampleHash = 0;
                            activeVerifyUntilNs = monotonic_ns() + 2000000000ULL;
                        } else if (strncmp(lineStart, "WIN ", 4) == 0) {
                            char *endp = NULL;
                            unsigned long long rawWid = strtoull(lineStart + 4, &endp, 0);
                            int ww = grabW, wh = grabH;
                            if (endp && *endp != '\0') {
                                sscanf(endp, "%d %d", &ww, &wh);
                            }
                            ww = clamp_i(ww, 160, maxW);
                            wh = clamp_i(wh, 160, maxH);
                            if (rawWid > 0) {
                                targetWid = (XID)rawWid;
                                if (pXMoveResizeWindow) pXMoveResizeWindow(dpy, targetWid, 0, 0, (unsigned int)ww, (unsigned int)wh);
                                if (pXRaiseWindow) pXRaiseWindow(dpy, targetWid);
                                if (pXSetInputFocus) pXSetInputFocus(dpy, targetWid, 1, 0);
                                pXFlush(dpy);
                                dirty = 1;
                                forceSnap = 1;
                                lastSampleHash = 0;
                                activeVerifyUntilNs = monotonic_ns() + 2000000000ULL;
                            }
                        } else if (strncmp(lineStart, "CFG ", 4) == 0) {
                            int ngw = grabW, ngh = grabH, nowW = outW, nowH = outH, nfps = fps, nq = qual;
                            if (sscanf(lineStart + 4, "%d %d %d %d %d %d", &ngw, &ngh, &nowW, &nowH, &nfps, &nq) == 6) {
                                ngw = clamp_i(ngw, 160, maxW);
                                ngh = clamp_i(ngh, 160, maxH);
                                nowW = clamp_i(nowW, 160, maxW);
                                nowH = clamp_i(nowH, 160, maxH);
                                fps = clamp_i(nfps, 4, 60);
                                qual = clamp_i(nq, 30, 92);
                                outW = nowW;
                                outH = nowH;
                                if (ngw != grabW || ngh != grabH) {
                                    destroy_shm_surface(dpy, &surf, pXShmDetach, pXSync);
                                    if (init_shm_surface(dpy, vis, depth, ngw, ngh, &surf, pXShmCreateImage, pXShmAttach, pXSync) != 0) {
                                        running = 0;
                                        break;
                                    }
                                    grabW = ngw;
                                    grabH = ngh;
                                }
                                dirty = 1;
                                forceSnap = 1;
                                lastSampleHash = 0;
                            }
                        } else if (strncmp(lineStart, "MOVE ", 5) == 0 && pXTestMotion) {
                            int mx = 0, my = 0;
                            if (sscanf(lineStart + 5, "%d %d", &mx, &my) == 2) {
                                pXTestMotion(dpy, screen, mx, my, 0);
                                pXFlush(dpy);
                                curMouseX = mx;
                                curMouseY = my;
                                activeVerifyUntilNs = monotonic_ns() + 1500000000ULL;
                            }
                        } else if (strncmp(lineStart, "BTN ", 4) == 0 && pXTestButton) {
                            int btn = 1, down = 0;
                            if (sscanf(lineStart + 4, "%d %d", &btn, &down) == 2) {
                                if (down && pXSetInputFocus) {
                                    XID child = 0;
                                    int dx = 0, dy = 0;
                                    if (pXTranslateCoordinates && pXTranslateCoordinates(dpy, root, root, curMouseX, curMouseY, &dx, &dy, &child) && child != 0) {
                                        targetWid = child;
                                        pXSetInputFocus(dpy, child, 1, 0);
                                    } else if (targetWid != 0) {
                                        pXSetInputFocus(dpy, targetWid, 1, 0);
                                    }
                                }
                                pXTestButton(dpy, (unsigned int)btn, down ? 1 : 0, 0);
                                pXFlush(dpy);
                                dirty = 1;
                                activeVerifyUntilNs = monotonic_ns() + 1800000000ULL;
                            }
                        } else if (strncmp(lineStart, "CLICK ", 6) == 0 && pXTestMotion && pXTestButton) {
                            int mx = 0, my = 0, btn = 1;
                            if (sscanf(lineStart + 6, "%d %d %d", &mx, &my, &btn) >= 2) {
                                int dx = mx - curMouseX;
                                int dy = my - curMouseY;
                                if (dx * dx + dy * dy > 324) {
                                    pXTestMotion(dpy, screen, curMouseX + (dx * 55) / 100, curMouseY + (dy * 55) / 100, 0);
                                    pXFlush(dpy);
                                    usleep(800);
                                }
                                pXTestMotion(dpy, screen, mx, my, 0);
                                if (pXSetInputFocus) {
                                    XID child = 0;
                                    int tx = 0, ty = 0;
                                    if (pXTranslateCoordinates && pXTranslateCoordinates(dpy, root, root, mx, my, &tx, &ty, &child) && child != 0) {
                                        targetWid = child;
                                        pXSetInputFocus(dpy, child, 1, 0);
                                    } else if (targetWid != 0) {
                                        pXSetInputFocus(dpy, targetWid, 1, 0);
                                    }
                                }
                                pXFlush(dpy);
                                usleep(2000);
                                pXTestButton(dpy, (unsigned int)btn, 1, 0);
                                pXFlush(dpy);
                                usleep(10000);
                                pXTestButton(dpy, (unsigned int)btn, 0, 0);
                                pXFlush(dpy);
                                curMouseX = mx;
                                curMouseY = my;
                                dirty = 1;
                                forceSnap = 1;
                                activeVerifyUntilNs = monotonic_ns() + 2000000000ULL;
                            }
                        } else if (strncmp(lineStart, "KEY ", 4) == 0 && pXTestKey && pXKeysymToKeycode) {
                            char *endp = NULL;
                            unsigned long ks = strtoul(lineStart + 4, &endp, 0);
                            int rep = 1;
                            if (endp && *endp != '\0') {
                                sscanf(endp, "%d", &rep);
                            }
                            rep = clamp_i(rep, 1, 64);
                            if (ks != 0) {
                                if (pXSetInputFocus) {
                                    if (targetWid != 0) {
                                        pXSetInputFocus(dpy, targetWid, 1, 0);
                                    } else if (pXTranslateCoordinates) {
                                        XID child = 0;
                                        int tx = 0, ty = 0;
                                        if (pXTranslateCoordinates(dpy, root, root, curMouseX, curMouseY, &tx, &ty, &child) && child != 0) {
                                            targetWid = child;
                                            pXSetInputFocus(dpy, child, 1, 0);
                                        }
                                    }
                                }
                                unsigned char kc = pXKeysymToKeycode(dpy, ks);
                                if (kc != 0) {
                                    for (int r = 0; r < rep; r++) {
                                        pXTestKey(dpy, (unsigned int)kc, 1, 0);
                                        pXFlush(dpy);
                                        usleep(1600);
                                        pXTestKey(dpy, (unsigned int)kc, 0, 0);
                                        pXFlush(dpy);
                                        if (r + 1 < rep) usleep(1600);
                                    }
                                    dirty = 1;
                                    forceSnap = 1;
                                    activeVerifyUntilNs = monotonic_ns() + 2000000000ULL;
                                }
                            }
                        }
                        lineStart = nl + 1;
                    }
                    size_t rem = (size_t)(inBuf + inLen - lineStart);
                    if (rem > 0 && lineStart != inBuf) {
                        memmove(inBuf, lineStart, rem);
                    }
                    inLen = rem;
                    if (inLen >= sizeof(inBuf) - 2) {
                        inLen = 0;
                    }
                }
            }
            while (pXPending(dpy) > 0) {
                XEventBuf ev;
                pXNextEvent(dpy, &ev);
                if (ev.type == dmgEvBase) {
                    dirty = 1;
                    activeVerifyUntilNs = monotonic_ns() + 1500000000ULL;
                }
            }
        }

        if (!running) break;
        nowNs = monotonic_ns();
        int idleVerifyTick = (!dirty && !forceSnap && nowNs < activeVerifyUntilNs && (nowNs - lastCaptureNs >= 135000000ULL));
        if (!forceSnap && !idleVerifyTick) {
            if (!dirty || (nowNs - lastCaptureNs < minIntervalNs)) {
                continue;
            }
        }

        /* Clear XDamage BEFORE XShmGetImage so any repaint occurring mid-capture immediately triggers a new XDamageNotify */
        pXDamageSubtract(dpy, damage, 0, 0);
        if (!pXShmGetImage(dpy, root, surf.ximg, 0, 0, ~0UL)) {
            dirty = 0;
            forceSnap = 0;
            continue;
        }

        const uint8_t *rawPixels = (const uint8_t *)surf.ximg->data;
        int rawPitch = surf.ximg->bytes_per_line;

        if (idleVerifyTick) {
            /* Fast 256-point FNV-1a pixel sample check; skip JPEG encode if unchanged */
            uint64_t h64 = 1469598103934665603ULL;
            size_t totalBytes = (size_t)rawPitch * (size_t)grabH;
            size_t stride = totalBytes / 256;
            if (stride < 4) stride = 4;
            for (size_t off = 0; off + 4 <= totalBytes; off += stride) {
                uint32_t px = *(const uint32_t *)(rawPixels + off) & 0x00FFFFFFU;
                h64 ^= (uint64_t)px;
                h64 *= 1099511628211ULL;
            }
            if (h64 == lastSampleHash) {
                lastCaptureNs = nowNs;
                continue;
            }
            lastSampleHash = h64;
        } else {
            size_t totalBytes = (size_t)rawPitch * (size_t)grabH;
            size_t stride = totalBytes / 256;
            if (stride < 4) stride = 4;
            uint64_t h64 = 1469598103934665603ULL;
            for (size_t off = 0; off + 4 <= totalBytes; off += stride) {
                uint32_t px = *(const uint32_t *)(rawPixels + off) & 0x00FFFFFFU;
                h64 ^= (uint64_t)px;
                h64 *= 1099511628211ULL;
            }
            lastSampleHash = h64;
        }

        dirty = 0;
        forceSnap = 0;
        lastCaptureNs = nowNs;

        const unsigned char *encSrc = rawPixels;
        int encPitch = rawPitch;
        if (outW != grabW || outH != grabH) {
            downscale_bgrx(rawPixels, rawPitch, grabW, grabH, scaleBuf, outW, outH);
            encSrc = scaleBuf;
            encPitch = outW * 4;
        }

        unsigned long jpegLen = jpegAlloc;
        /* TJPF_BGRX = 8, TJSAMP_420 = 2, TJFLAG_NOREALLOC (1024) | TJFLAG_FASTDCT (2048) = 3072 */
        int rc = ptjCompress2(
            tjh, encSrc, outW, encPitch, outH,
            8, &jpegBuf, &jpegLen, 2, qual, 3072
        );
        if (rc != 0 || !jpegBuf || jpegLen == 0 || jpegLen > (4U * 1024U * 1024U)) {
            continue;
        }

        uint8_t hdr[12];
        hdr[0] = 'M'; hdr[1] = 'X'; hdr[2] = 'F'; hdr[3] = '1';
        uint32_t ulen = (uint32_t)jpegLen;
        hdr[4] = (uint8_t)(ulen >> 24);
        hdr[5] = (uint8_t)(ulen >> 16);
        hdr[6] = (uint8_t)(ulen >> 8);
        hdr[7] = (uint8_t)(ulen);
        uint16_t uw = (uint16_t)outW;
        uint16_t uh = (uint16_t)outH;
        hdr[8]  = (uint8_t)(uw >> 8);
        hdr[9]  = (uint8_t)(uw);
        hdr[10] = (uint8_t)(uh >> 8);
        hdr[11] = (uint8_t)(uh);

        if (write_all(STDOUT_FILENO, hdr, sizeof(hdr)) != 0 ||
            write_all(STDOUT_FILENO, jpegBuf, (size_t)jpegLen) != 0) {
            break;
        }
    }

    if (jpegBuf) ptjFree(jpegBuf);
    free(scaleBuf);
    ptjDestroy(tjh);
    pXDamageDestroy(dpy, damage);
    destroy_shm_surface(dpy, &surf, pXShmDetach, pXSync);
    pXCloseDisplay(dpy);
    return 0;
}
`

var (
	x11NativeBridgeOnce sync.Once
	x11NativeBridgePath string
)

// ensureX11NativeBridgeBinary compiles the zero-header XDamage+XShm+TurboJPEG+XTest helper once on Linux
// and caches the native executable under a private 0700 directory. Returns "" if unavailable.
func ensureX11NativeBridgeBinary() string {
	if runtime.GOOS != "linux" {
		return ""
	}
	if os.Getenv("MILO_DISABLE_X11_NATIVE_BRIDGE") == "1" {
		return ""
	}
	x11NativeBridgeOnce.Do(func() {
		ccBin := ""
		for _, cand := range []string{"cc", "gcc", "clang"} {
			if p, err := exec.LookPath(cand); err == nil && p != "" {
				ccBin = p
				break
			}
		}
		if ccBin == "" {
			return
		}

		var binDir string
		tryPrivateDir := func(dir string) bool {
			if strings.TrimSpace(dir) == "" {
				return false
			}
			if err := os.MkdirAll(dir, 0o700); err != nil {
				return false
			}
			_ = os.Chmod(dir, 0o700)
			st, err := os.Lstat(dir)
			if err != nil || !st.IsDir() || (st.Mode()&os.ModeSymlink) != 0 || (st.Mode().Perm()&0o077) != 0 {
				return false
			}
			binDir = dir
			return true
		}

		if cacheRoot, err := os.UserCacheDir(); err == nil && cacheRoot != "" {
			_ = tryPrivateDir(filepath.Join(cacheRoot, "milo", "bin"))
		}
		if binDir == "" {
			if home, err := os.UserHomeDir(); err == nil && home != "" {
				_ = tryPrivateDir(filepath.Join(home, ".milo", "bin"))
			}
		}
		if binDir == "" {
			// Never fall back to shared /tmp directly; allocate an O_EXCL 0700 temp directory owned by us.
			if td, err := os.MkdirTemp("", "milo-x11-bin-*"); err == nil {
				_ = tryPrivateDir(td)
			}
		}
		if binDir == "" {
			return
		}

		binName := fmt.Sprintf("milo-x11-bridge-%s-%s-%d", x11NativeBridgeVersion, runtime.GOARCH, len(x11NativeBridgeCSource))
		finalBin := filepath.Join(binDir, binName)
		if st, stErr := os.Lstat(finalBin); stErr == nil &&
			st.Mode().IsRegular() &&
			st.Size() > 4096 &&
			(st.Mode().Perm()&0o111) != 0 &&
			(st.Mode().Perm()&0o022) == 0 {
			x11NativeBridgePath = finalBin
			return
		}

		tmpSrc := filepath.Join(binDir, fmt.Sprintf(".%s.%d.c", binName, os.Getpid()))
		tmpBin := filepath.Join(binDir, fmt.Sprintf(".%s.%d.tmp", binName, os.Getpid()))
		defer func() {
			_ = os.Remove(tmpSrc)
			_ = os.Remove(tmpBin)
		}()
		_ = os.Remove(tmpSrc)
		_ = os.Remove(tmpBin)
		if wErr := os.WriteFile(tmpSrc, []byte(x11NativeBridgeCSource), 0o600); wErr != nil {
			return
		}
		cctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
		defer cancel()
		cmd := exec.CommandContext(cctx, ccBin, "-O3", "-o", tmpBin, tmpSrc, "-ldl")
		cmd.Stdout = io.Discard
		cmd.Stderr = io.Discard
		if cErr := cmd.Run(); cErr != nil {
			return
		}
		if chErr := os.Chmod(tmpBin, 0o700); chErr != nil {
			return
		}
		if rnErr := os.Rename(tmpBin, finalBin); rnErr != nil {
			return
		}
		x11NativeBridgePath = finalBin
	})
	return x11NativeBridgePath
}

// qscaleToTurboJPEGQuality converts ffmpeg mjpeg qscale (3..22, lower=better) to JPEG quality (38..88).
func qscaleToTurboJPEGQuality(qscale int) int {
	switch {
	case qscale <= 4:
		return 86
	case qscale <= 5:
		return 82
	case qscale <= 6:
		return 77
	case qscale <= 7:
		return 73
	case qscale <= 9:
		return 67
	case qscale <= 12:
		return 58
	case qscale <= 15:
		return 50
	default:
		return 42
	}
}

func computeScaledStreamDims(grabW, grabH, maxW, maxH int) (int, int) {
	grabW = clampInt(grabW, 240, x11ScreenMaxW)
	grabH = clampInt(grabH, 240, x11ScreenMaxH)
	if grabW%2 != 0 {
		grabW--
	}
	if grabH%2 != 0 {
		grabH--
	}
	outW, outH := grabW, grabH
	if maxW > 0 && maxH > 0 && (grabW > maxW || grabH > maxH) {
		scale := math.Min(float64(maxW)/float64(grabW), float64(maxH)/float64(grabH))
		outW = maxInt(160, int(math.Round(float64(grabW)*scale)))
		outH = maxInt(160, int(math.Round(float64(grabH)*scale)))
		if outW%2 != 0 {
			outW--
		}
		if outH%2 != 0 {
			outH--
		}
	}
	return outW, outH
}

// readNativeBridgeFrames parses [4B "MXF1"][4B uint32 len][2B uint16 w][2B uint16 h][raw JPEG] packets.
func readNativeBridgeFrames(r io.Reader, onJPEG func(raw []byte, w, h int)) error {
	var hdr [12]byte
	for {
		if _, err := io.ReadFull(r, hdr[:]); err != nil {
			return err
		}
		if hdr[0] != 'M' || hdr[1] != 'X' || hdr[2] != 'F' || hdr[3] != '1' {
			return errors.New("invalid MXF1 frame magic")
		}
		n := binary.BigEndian.Uint32(hdr[4:8])
		if n == 0 || n > 4*1024*1024 {
			return fmt.Errorf("invalid MXF1 frame size %d", n)
		}
		w := int(binary.BigEndian.Uint16(hdr[8:10]))
		h := int(binary.BigEndian.Uint16(hdr[10:12]))
		buf := make([]byte, n)
		if _, err := io.ReadFull(r, buf); err != nil {
			return err
		}
		if onJPEG != nil {
			onJPEG(buf, w, h)
		}
	}
}
