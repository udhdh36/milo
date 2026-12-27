package orchestrator

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	x11ScreenMaxW    = 1366
	x11ScreenMaxH    = 1024
	x11VirtualRootW  = 2560
	x11VirtualRootH  = 1200
	x11OffStageParkX = 1520
)

// canUseLinuxX11GraphicalBrowser reports whether isolated X11 GUI browser mode (Xvfb + xdotool + ffmpeg)
// is available and enabled on this host.
func canUseLinuxX11GraphicalBrowser(allowLoopbackForTest bool) bool {
	if runtime.GOOS != "linux" {
		return false
	}
	mode := strings.ToLower(strings.TrimSpace(os.Getenv("MILO_BROWSER_MODE")))
	if mode == "headless" || mode == "cdp" {
		return false
	}
	if allowLoopbackForTest && mode != "x11" && mode != "gui" {
		// Keep fast unit tests deterministic on CDP path unless explicitly testing X11 GUI mode.
		return false
	}
	for _, bin := range []string{"Xvfb", "xdotool", "ffmpeg"} {
		if p, err := exec.LookPath(bin); err != nil || p == "" {
			return false
		}
	}
	return true
}

func buildX11ChromeEnvForOS(goos string, rawEnv []string, display string) []string {
	return buildX11ChromeEnvWithAuthForOS(goos, rawEnv, display, "")
}

func buildX11ChromeEnvWithAuthForOS(goos string, rawEnv []string, display, xauthPath string) []string {
	if goos != "linux" {
		return rawEnv
	}
	out := make([]string, 0, len(rawEnv)+5)
	for _, kv := range rawEnv {
		if strings.HasPrefix(kv, "DISPLAY=") ||
			strings.HasPrefix(kv, "WAYLAND_DISPLAY=") ||
			strings.HasPrefix(kv, "XDG_SESSION_TYPE=") ||
			strings.HasPrefix(kv, "XAUTHORITY=") ||
			strings.HasPrefix(kv, "GNOME_SETUP_DISPLAY=") ||
			strings.HasPrefix(kv, "GTK_MODULES=") ||
			strings.HasPrefix(kv, "DBUS_SESSION_BUS_ADDRESS=") ||
			strings.HasPrefix(kv, "DBUS_SYSTEM_BUS_ADDRESS=") ||
			strings.HasPrefix(kv, "GDK_BACKEND=") ||
			strings.HasPrefix(kv, "OZONE_PLATFORM=") {
			continue
		}
		out = append(out, kv)
	}
	out = append(out,
		"DISPLAY="+display,
		"GDK_BACKEND=x11",
		"XDG_SESSION_TYPE=x11",
		"DBUS_SESSION_BUS_ADDRESS=/dev/null",
	)
	if strings.TrimSpace(xauthPath) != "" {
		out = append(out, "XAUTHORITY="+xauthPath)
	}
	return out
}

// createPrivateXauthorityFile writes a mode-0600 libXau MIT-MAGIC-COOKIE-1 record for displayNum
// so Xvfb runs with strict cookie access control instead of `-ac` on multi-user Linux hosts.
func createPrivateXauthorityFile(dispNum int) (string, error) {
	var cookie [16]byte
	if _, err := rand.Read(cookie[:]); err != nil {
		return "", err
	}
	dispStr := strconv.Itoa(dispNum)
	const protoName = "MIT-MAGIC-COOKIE-1"
	var buf bytes.Buffer
	writeU16 := func(v uint16) {
		var b [2]byte
		binary.BigEndian.PutUint16(b[:], v)
		_, _ = buf.Write(b[:])
	}
	// FamilyWild (0xFFFF) matches local unix socket connections (:<dispNum>) regardless of hostname.
	writeU16(0xFFFF)
	writeU16(0) // empty address
	writeU16(uint16(len(dispStr)))
	_, _ = buf.WriteString(dispStr)
	writeU16(uint16(len(protoName)))
	_, _ = buf.WriteString(protoName)
	writeU16(uint16(len(cookie)))
	_, _ = buf.Write(cookie[:])

	f, err := os.CreateTemp("", fmt.Sprintf("milo-xauth-%d-*", dispNum))
	if err != nil {
		return "", err
	}
	path := f.Name()
	_ = f.Chmod(0o600)
	if _, wErr := f.Write(buf.Bytes()); wErr != nil {
		_ = f.Close()
		_ = os.Remove(path)
		return "", wErr
	}
	if cErr := f.Close(); cErr != nil {
		_ = os.Remove(path)
		return "", cErr
	}
	return path, nil
}

// x11DisplayHost manages an isolated off-screen Xvfb X11 server and persistent xdotool command pipe.
// It never touches the user's physical monitor (:0 / wayland-0).
type x11DisplayHost struct {
	display    string
	displayNum int
	xauthPath  string

	mu         sync.Mutex
	xvfbCmd    *exec.Cmd
	xvfbCancel context.CancelFunc
	xvfbExited *atomic.Bool

	xdoMu     sync.Mutex
	xdoCmd    *exec.Cmd
	xdoStdin  io.WriteCloser
	xdoCancel context.CancelFunc
	xdoAlive  *atomic.Bool

	mouseX float64
	mouseY float64
	closed bool
}

func (h *x11DisplayHost) childEnv() []string {
	if h == nil {
		return os.Environ()
	}
	return buildX11ChromeEnvWithAuthForOS(runtime.GOOS, os.Environ(), h.display, h.xauthPath)
}

func pickFreeX11DisplayNum() (int, error) {
	for n := 95; n <= 155; n++ {
		lockPath := fmt.Sprintf("/tmp/.X%d-lock", n)
		sockPath := fmt.Sprintf("/tmp/.X11-unix/X%d", n)
		if _, err := os.Stat(lockPath); err == nil {
			continue
		}
		if _, err := os.Stat(sockPath); err == nil {
			continue
		}
		return n, nil
	}
	return 0, errors.New("no free Xvfb display number in 95..155")
}

func startX11DisplayHost(ctx context.Context) (*x11DisplayHost, error) {
	xvfbBin, err := exec.LookPath("Xvfb")
	if err != nil || xvfbBin == "" {
		return nil, errors.New("Xvfb binary not found")
	}
	dispNum, err := pickFreeX11DisplayNum()
	if err != nil {
		return nil, err
	}
	disp := fmt.Sprintf(":%d", dispNum)
	sockPath := fmt.Sprintf("/tmp/.X11-unix/X%d", dispNum)
	xauthPath, err := createPrivateXauthorityFile(dispNum)
	if err != nil {
		return nil, fmt.Errorf("create xauthority %s: %w", disp, err)
	}

	procCtx, procCancel := context.WithCancel(context.Background())
	cmd := exec.CommandContext(
		procCtx,
		xvfbBin,
		disp,
		"-screen", "0", fmt.Sprintf("%dx%dx24", x11VirtualRootW, x11VirtualRootH),
		"-auth", xauthPath,
		"-noreset",
		"-nolisten", "tcp",
		"-dpi", "96",
		"+extension", "RANDR",
	)
	configureExecProcAttr(cmd)
	cmd.Stdout = io.Discard
	cmd.Stderr = io.Discard
	if err := cmd.Start(); err != nil {
		procCancel()
		_ = os.Remove(xauthPath)
		return nil, fmt.Errorf("start Xvfb %s: %w", disp, err)
	}

	exited := &atomic.Bool{}
	exitCh := make(chan struct{})
	go func() {
		_ = cmd.Wait()
		exited.Store(true)
		close(exitCh)
	}()

	deadline := time.NewTimer(3 * time.Second)
	defer deadline.Stop()
	tick := time.NewTicker(20 * time.Millisecond)
	defer tick.Stop()

	ready := false
	for !ready {
		select {
		case <-exitCh:
			procCancel()
			_ = os.Remove(xauthPath)
			return nil, fmt.Errorf("Xvfb %s exited prematurely", disp)
		case <-ctx.Done():
			terminateExecProcessGroup(cmd.Process)
			procCancel()
			_ = os.Remove(xauthPath)
			return nil, ctx.Err()
		case <-deadline.C:
			terminateExecProcessGroup(cmd.Process)
			procCancel()
			_ = os.Remove(xauthPath)
			return nil, fmt.Errorf("Xvfb %s socket timeout", disp)
		case <-tick.C:
			if _, stErr := os.Stat(sockPath); stErr == nil {
				ready = true
			}
		}
	}

	h := &x11DisplayHost{
		display:    disp,
		displayNum: dispNum,
		xauthPath:  xauthPath,
		xvfbCmd:    cmd,
		xvfbCancel: procCancel,
		xvfbExited: exited,
		mouseX:     195,
		mouseY:     380,
	}
	_ = h.ensureXdotoolPipe()
	return h, nil
}

func (h *x11DisplayHost) isAlive() bool {
	if h == nil {
		return false
	}
	h.mu.Lock()
	closed := h.closed
	exited := h.xvfbExited != nil && h.xvfbExited.Load()
	dispNum := h.displayNum
	h.mu.Unlock()
	if closed || exited {
		return false
	}
	sockPath := fmt.Sprintf("/tmp/.X11-unix/X%d", dispNum)
	_, err := os.Stat(sockPath)
	return err == nil
}

func (h *x11DisplayHost) stop() {
	if h == nil {
		return
	}
	h.mu.Lock()
	if h.closed {
		h.mu.Unlock()
		return
	}
	h.closed = true
	xvfbCmd := h.xvfbCmd
	xvfbCancel := h.xvfbCancel
	dispNum := h.displayNum
	xauthPath := h.xauthPath
	h.xvfbCmd = nil
	h.xvfbCancel = nil
	h.xauthPath = ""
	h.mu.Unlock()

	h.xdoMu.Lock()
	if h.xdoStdin != nil {
		_ = h.xdoStdin.Close()
		h.xdoStdin = nil
	}
	if h.xdoCmd != nil && h.xdoCmd.Process != nil {
		terminateExecProcessGroup(h.xdoCmd.Process)
	}
	if h.xdoCancel != nil {
		h.xdoCancel()
	}
	h.xdoCmd = nil
	h.xdoCancel = nil
	h.xdoMu.Unlock()

	if xvfbCmd != nil && xvfbCmd.Process != nil {
		terminateExecProcessGroup(xvfbCmd.Process)
	}
	if xvfbCancel != nil {
		xvfbCancel()
	}
	if dispNum > 0 {
		_ = os.Remove(fmt.Sprintf("/tmp/.X%d-lock", dispNum))
		_ = os.Remove(fmt.Sprintf("/tmp/.X11-unix/X%d", dispNum))
	}
	if xauthPath != "" {
		_ = os.Remove(xauthPath)
	}
}

func (h *x11DisplayHost) ensureXdotoolPipeLocked() error {
	if h.xdoCmd != nil && h.xdoStdin != nil && h.xdoAlive != nil && h.xdoAlive.Load() {
		return nil
	}
	if h.xdoStdin != nil {
		_ = h.xdoStdin.Close()
		h.xdoStdin = nil
	}
	if h.xdoCmd != nil && h.xdoCmd.Process != nil {
		terminateExecProcessGroup(h.xdoCmd.Process)
	}
	if h.xdoCancel != nil {
		h.xdoCancel()
	}
	xdoBin, err := exec.LookPath("xdotool")
	if err != nil || xdoBin == "" {
		return errors.New("xdotool not found")
	}
	pctx, pcancel := context.WithCancel(context.Background())
	cmd := exec.CommandContext(pctx, xdoBin, "-")
	cmd.Env = h.childEnv()
	configureExecProcAttr(cmd)
	stdinPipe, err := cmd.StdinPipe()
	if err != nil {
		pcancel()
		return err
	}
	cmd.Stdout = io.Discard
	cmd.Stderr = io.Discard
	if err := cmd.Start(); err != nil {
		_ = stdinPipe.Close()
		pcancel()
		return err
	}
	alive := &atomic.Bool{}
	alive.Store(true)
	go func(c *exec.Cmd, fl *atomic.Bool) {
		_ = c.Wait()
		fl.Store(false)
	}(cmd, alive)
	h.xdoCmd = cmd
	h.xdoStdin = stdinPipe
	h.xdoCancel = pcancel
	h.xdoAlive = alive
	return nil
}

func (h *x11DisplayHost) ensureXdotoolPipe() error {
	h.xdoMu.Lock()
	defer h.xdoMu.Unlock()
	return h.ensureXdotoolPipeLocked()
}

func (h *x11DisplayHost) sendCommands(cmds ...string) error {
	if h == nil || len(cmds) == 0 {
		return nil
	}
	payload := strings.Join(cmds, "\n") + "\n"
	h.xdoMu.Lock()
	defer h.xdoMu.Unlock()
	for attempt := 0; attempt < 2; attempt++ {
		if err := h.ensureXdotoolPipeLocked(); err != nil {
			return err
		}
		if _, err := io.WriteString(h.xdoStdin, payload); err == nil {
			return nil
		}
		_ = h.xdoStdin.Close()
		h.xdoStdin = nil
	}
	return errors.New("write xdotool stdin failed")
}

func (h *x11DisplayHost) runXdotoolOutput(ctx context.Context, args ...string) (string, error) {
	xdoBin, err := exec.LookPath("xdotool")
	if err != nil || xdoBin == "" {
		return "", errors.New("xdotool not found")
	}
	cmd := exec.CommandContext(ctx, xdoBin, args...)
	cmd.Env = h.childEnv()
	out, err := cmd.Output()
	return strings.TrimSpace(string(out)), err
}

func (h *x11DisplayHost) findWindowByMarker(ctx context.Context, marker string) string {
	if h == nil || marker == "" {
		return ""
	}
	deadline := time.Now().Add(3200 * time.Millisecond)
	for time.Now().Before(deadline) && ctx.Err() == nil {
		out, err := h.runXdotoolOutput(ctx, "search", "--onlyvisible", "--name", marker)
		if err == nil && out != "" {
			lines := strings.Fields(out)
			if len(lines) > 0 {
				return lines[len(lines)-1]
			}
		}
		select {
		case <-ctx.Done():
			return ""
		case <-time.After(40 * time.Millisecond):
		}
	}
	return ""
}

func (h *x11DisplayHost) windowExists(ctx context.Context, wid string) bool {
	if h == nil || strings.TrimSpace(wid) == "" {
		return false
	}
	pctx, cancel := context.WithTimeout(ctx, 250*time.Millisecond)
	defer cancel()
	geom, err := h.runXdotoolOutput(pctx, "getwindowgeometry", "--shell", wid)
	return err == nil && strings.Contains(geom, "WIDTH=")
}

func (h *x11DisplayHost) parkWindowOffStage(wid string) {
	if h == nil || strings.TrimSpace(wid) == "" {
		return
	}
	pctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel()
	_, _ = h.runXdotoolOutput(pctx, "windowmove", wid, strconv.Itoa(x11OffStageParkX), "0")
}

func (h *x11DisplayHost) focusAndFitWindow(wid string, w, hPx int) {
	if h == nil || wid == "" {
		return
	}
	w = clampInt(w, 320, x11ScreenMaxW)
	hPx = clampInt(hPx, 380, x11ScreenMaxH)
	fctx, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
	defer cancel()
	// Bare Xvfb runs without an EWMH window manager (_NET_ACTIVE_WINDOW), so use raw X11
	// windowmove/windowsize/windowraise/windowfocus in a dedicated invocation so transient
	// window errors can never abort the persistent pointer/keyboard xdotool stdin pipe.
	_, _ = h.runXdotoolOutput(
		fctx,
		"windowmove", wid, "0", "0",
		"windowsize", wid, strconv.Itoa(w), strconv.Itoa(hPx),
		"windowraise", wid,
		"windowfocus", wid,
	)
}

// clampPopupWindows ensures any transient OAuth/login popup window opened via window.open() on the
// Xvfb display stays positioned within the streamed (0, 0, vw, vh) region, while ignoring off-stage parked tabs.
func (h *x11DisplayHost) clampPopupWindows(ctx context.Context, primaryWID string, parkedWIDs map[string]bool, vw, vh int) {
	if h == nil || vw <= 0 || vh <= 0 {
		return
	}
	pctx, cancel := context.WithTimeout(ctx, 350*time.Millisecond)
	defer cancel()
	out, err := h.runXdotoolOutput(pctx, "search", "--onlyvisible", "--name", ".")
	if err != nil || out == "" {
		return
	}
	for _, wid := range strings.Fields(out) {
		if wid == "" || wid == primaryWID || parkedWIDs[wid] {
			continue
		}
		geom, gErr := h.runXdotoolOutput(pctx, "getwindowgeometry", "--shell", wid)
		if gErr != nil || geom == "" {
			continue
		}
		var x, y, w, wh int
		for _, ln := range strings.Split(geom, "\n") {
			parts := strings.SplitN(strings.TrimSpace(ln), "=", 2)
			if len(parts) != 2 {
				continue
			}
			v, _ := strconv.Atoi(parts[1])
			switch parts[0] {
			case "X":
				x = v
			case "Y":
				y = v
			case "WIDTH":
				w = v
			case "HEIGHT":
				wh = v
			}
		}
		// Ignore windows explicitly parked in the off-stage zone or tiny utility helper windows.
		if x >= x11OffStageParkX-60 || w < 80 || wh < 80 {
			continue
		}
		// Park accidental full tabbed "- Google Chrome" windows off-stage so their 85px omnibox never hijacks clicks.
		if title, tErr := h.runXdotoolOutput(pctx, "getwindowname", wid); tErr == nil && strings.HasSuffix(strings.TrimSpace(title), "- Google Chrome") {
			h.parkWindowOffStage(wid)
			continue
		}
		targetX, targetY := 0, 0
		targetW, targetH := vw, vh
		if targetX != x || targetY != y || targetW != w || targetH != wh {
			_, _ = h.runXdotoolOutput(
				pctx,
				"windowmove", wid, strconv.Itoa(targetX), strconv.Itoa(targetY),
				"windowsize", wid, strconv.Itoa(targetW), strconv.Itoa(targetH),
				"windowraise", wid,
				"windowfocus", wid,
			)
		}
	}
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}

func (h *x11DisplayHost) movePointerSmooth(targetX, targetY float64) {
	if h == nil {
		return
	}
	tx := int(math.Round(targetX))
	ty := int(math.Round(targetY))
	h.mu.Lock()
	sx, sy := h.mouseX, h.mouseY
	h.mouseX, h.mouseY = float64(tx), float64(ty)
	h.mu.Unlock()

	dist := math.Hypot(float64(tx)-sx, float64(ty)-sy)
	if dist > 24 {
		m1x := int(math.Round(sx + (float64(tx)-sx)*0.55))
		m1y := int(math.Round(sy + (float64(ty)-sy)*0.55))
		_ = h.sendCommands(
			fmt.Sprintf("mousemove %d %d", m1x, m1y),
			fmt.Sprintf("mousemove %d %d", tx, ty),
		)
		return
	}
	_ = h.sendCommands(fmt.Sprintf("mousemove %d %d", tx, ty))
}

func (h *x11DisplayHost) clickLeftAt(x, y float64) error {
	if h == nil {
		return errors.New("x11 display inactive")
	}
	h.movePointerSmooth(x, y)
	if err := h.sendCommands("mousedown 1"); err != nil {
		return err
	}
	time.Sleep(3 * time.Millisecond)
	return h.sendCommands("mouseup 1")
}

func (h *x11DisplayHost) grabSingleFrame(ctx context.Context, w, hPx int, format string, jpegQuality int) ([]byte, error) {
	if h == nil || !h.isAlive() {
		return nil, errors.New("x11 display not running")
	}
	ffBin, err := exec.LookPath("ffmpeg")
	if err != nil || ffBin == "" {
		return nil, errors.New("ffmpeg not found")
	}
	w = clampInt(w, 160, x11ScreenMaxW)
	hPx = clampInt(hPx, 160, x11ScreenMaxH)
	if w%2 != 0 {
		w--
	}
	if hPx%2 != 0 {
		hPx--
	}
	args := []string{
		"-loglevel", "error",
		"-probesize", "32",
		"-analyzeduration", "0",
		"-f", "x11grab",
		"-video_size", fmt.Sprintf("%dx%d", w, hPx),
		"-draw_mouse", "0",
		"-i", h.display + ".0+0,0",
		"-frames:v", "1",
	}
	if format == "png" {
		args = append(args, "-c:v", "png", "-f", "image2pipe", "-")
	} else {
		// Map 24..90 JPEG quality -> ffmpeg mjpeg qscale 16..3.
		qv := clampInt(18-(clampInt(jpegQuality, 24, 90)-24)*15/66, 3, 18)
		args = append(args, "-c:v", "mjpeg", "-q:v", strconv.Itoa(qv), "-f", "image2pipe", "-")
	}
	cmd := exec.CommandContext(ctx, ffBin, args...)
	cmd.Env = h.childEnv()
	out, err := cmd.Output()
	if err != nil || len(out) == 0 {
		return nil, fmt.Errorf("x11grab single frame: %w", err)
	}
	return out, nil
}

// x11MJPEGStream runs either the zero-copy XDamage+XShm+TurboJPEG+XTest native bridge (up to 60fps, <0.5ms latency,
// live zero-restart ABR reconfiguration) or a low-latency ffmpeg x11grab -> MJPEG stdout pipe fallback.
type x11MJPEGStream struct {
	mu      sync.Mutex
	modeKey string
	native  bool
	stdin   io.WriteCloser
	alive   *atomic.Bool
	cancel  context.CancelFunc
	cmd     *exec.Cmd
	done    chan struct{}
}

func startX11MJPEGStream(
	disp *x11DisplayHost,
	modeKey string,
	grabW, grabH int,
	maxW, maxH int,
	fps int,
	qscale int,
	onRawFrame func(rawJPEG []byte, w, h int),
) (*x11MJPEGStream, error) {
	if disp == nil || !disp.isAlive() {
		return nil, errors.New("x11 display inactive")
	}
	grabW = clampInt(grabW, 240, x11ScreenMaxW)
	grabH = clampInt(grabH, 240, x11ScreenMaxH)
	if grabW%2 != 0 {
		grabW--
	}
	if grabH%2 != 0 {
		grabH--
	}
	fps = clampInt(fps, 6, 60)
	qscale = clampInt(qscale, 3, 22)
	outW, outH := computeScaledStreamDims(grabW, grabH, maxW, maxH)

	// 1. Fast Path: XDamage + MIT-SHM + TurboJPEG AVX2 + XTest native bridge (<0.5ms capture+encode, 0% idle CPU).
	if bridgeBin := ensureX11NativeBridgeBinary(); bridgeBin != "" {
		qual := qscaleToTurboJPEGQuality(qscale)
		sctx, scancel := context.WithCancel(context.Background())
		cmd := exec.CommandContext(
			sctx,
			bridgeBin,
			strconv.Itoa(grabW),
			strconv.Itoa(grabH),
			strconv.Itoa(outW),
			strconv.Itoa(outH),
			strconv.Itoa(fps),
			strconv.Itoa(qual),
		)
		cmd.Env = disp.childEnv()
		configureExecProcAttr(cmd)
		stdinPipe, inErr := cmd.StdinPipe()
		stdoutPipe, outErr := cmd.StdoutPipe()
		if inErr == nil && outErr == nil {
			cmd.Stderr = io.Discard
			if startErr := cmd.Start(); startErr == nil {
				alive := &atomic.Bool{}
				alive.Store(true)
				firstFrameReady := make(chan bool, 1)
				st := &x11MJPEGStream{
					modeKey: modeKey,
					native:  true,
					stdin:   stdinPipe,
					alive:   alive,
					cancel:  scancel,
					cmd:     cmd,
					done:    make(chan struct{}),
				}
				go func() {
					defer func() {
						alive.Store(false)
						close(st.done)
						_ = cmd.Wait()
					}()
					sentFirst := false
					_ = readNativeBridgeFrames(stdoutPipe, func(jpg []byte, fw, fh int) {
						if !sentFirst {
							sentFirst = true
							select {
							case firstFrameReady <- true:
							default:
							}
						}
						if len(jpg) > 0 && onRawFrame != nil {
							onRawFrame(jpg, fw, fh)
						}
					})
					if !sentFirst {
						select {
						case firstFrameReady <- false:
						default:
						}
					}
				}()
				// Native bridge emits its initial SHM keyframe in <2ms; verify before committing so
				// missing runtime .so libraries cleanly fall back to ffmpeg with zero user impact.
				select {
				case ok := <-firstFrameReady:
					if ok {
						return st, nil
					}
				case <-time.After(180 * time.Millisecond):
				}
				st.stop()
			} else {
				if stdinPipe != nil {
					_ = stdinPipe.Close()
				}
				scancel()
			}
		} else {
			if stdinPipe != nil {
				_ = stdinPipe.Close()
			}
			scancel()
		}
	}

	// 2. Universal Fallback: Low-latency unbuffered ffmpeg x11grab -> MJPEG image2pipe.
	ffBin, err := exec.LookPath("ffmpeg")
	if err != nil || ffBin == "" {
		return nil, errors.New("ffmpeg not found")
	}
	vf := ""
	if outW != grabW || outH != grabH {
		vf = fmt.Sprintf("scale=%d:%d:flags=fast_bilinear", outW, outH)
	}

	sctx, scancel := context.WithCancel(context.Background())
	args := []string{
		"-loglevel", "error",
		"-probesize", "32",
		"-analyzeduration", "0",
		"-fflags", "nobuffer",
		"-flags", "low_delay",
		"-f", "x11grab",
		"-framerate", strconv.Itoa(fps),
		"-video_size", fmt.Sprintf("%dx%d", grabW, grabH),
		"-draw_mouse", "0",
		"-i", disp.display + ".0+0,0",
	}
	if vf != "" {
		args = append(args, "-vf", vf)
	}
	args = append(args,
		"-c:v", "mjpeg",
		"-q:v", strconv.Itoa(qscale),
		"-avioflags", "direct",
		"-flush_packets", "1",
		"-f", "image2pipe",
		"-",
	)
	cmd := exec.CommandContext(sctx, ffBin, args...)
	cmd.Env = disp.childEnv()
	configureExecProcAttr(cmd)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		scancel()
		return nil, err
	}
	cmd.Stderr = io.Discard
	if err := cmd.Start(); err != nil {
		scancel()
		return nil, err
	}

	alive := &atomic.Bool{}
	alive.Store(true)
	st := &x11MJPEGStream{
		modeKey: modeKey,
		native:  false,
		alive:   alive,
		cancel:  scancel,
		cmd:     cmd,
		done:    make(chan struct{}),
	}
	go func() {
		defer func() {
			alive.Store(false)
			close(st.done)
			_ = cmd.Wait()
		}()
		readMJPEGPipeFrames(stdout, func(jpg []byte) {
			if len(jpg) > 0 && onRawFrame != nil {
				onRawFrame(jpg, outW, outH)
			}
		})
	}()
	return st, nil
}

func (s *x11MJPEGStream) isNativeAlive() bool {
	if s == nil || !s.native || s.alive == nil || !s.alive.Load() {
		return false
	}
	s.mu.Lock()
	ok := s.stdin != nil
	s.mu.Unlock()
	return ok
}

func (s *x11MJPEGStream) writeNativeCmd(line string) bool {
	if s == nil || !s.native || s.alive == nil || !s.alive.Load() {
		return false
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.stdin == nil {
		return false
	}
	if _, err := io.WriteString(s.stdin, line); err != nil {
		_ = s.stdin.Close()
		s.stdin = nil
		return false
	}
	return true
}

// reconfigure updates target resolution, FPS, and JPEG quality in-place without restarting the native bridge.
func (s *x11MJPEGStream) reconfigure(modeKey string, grabW, grabH, maxW, maxH, fps, qscale int) bool {
	if !s.isNativeAlive() {
		return false
	}
	grabW = clampInt(grabW, 240, x11ScreenMaxW)
	grabH = clampInt(grabH, 240, x11ScreenMaxH)
	if grabW%2 != 0 {
		grabW--
	}
	if grabH%2 != 0 {
		grabH--
	}
	fps = clampInt(fps, 6, 60)
	qual := qscaleToTurboJPEGQuality(clampInt(qscale, 3, 22))
	outW, outH := computeScaledStreamDims(grabW, grabH, maxW, maxH)
	if !s.writeNativeCmd(fmt.Sprintf("CFG %d %d %d %d %d %d\n", grabW, grabH, outW, outH, fps, qual)) {
		return false
	}
	s.mu.Lock()
	s.modeKey = modeKey
	s.mu.Unlock()
	return true
}

func (s *x11MJPEGStream) requestImmediateFrame() bool {
	return s.writeNativeCmd("SNAP\n")
}

func (s *x11MJPEGStream) nativeBindWindow(wid string, w, h int) bool {
	wid = strings.TrimSpace(wid)
	if wid == "" {
		return false
	}
	return s.writeNativeCmd(fmt.Sprintf("WIN %s %d %d\n", wid, w, h))
}

func (s *x11MJPEGStream) nativeClickLeft(x, y float64) bool {
	ix, iy := int(math.Round(x)), int(math.Round(y))
	return s.writeNativeCmd(fmt.Sprintf("CLICK %d %d 1\n", ix, iy))
}

func (s *x11MJPEGStream) nativeMovePointer(x, y float64) bool {
	ix, iy := int(math.Round(x)), int(math.Round(y))
	return s.writeNativeCmd(fmt.Sprintf("MOVE %d %d\n", ix, iy))
}

func (s *x11MJPEGStream) nativeMouseButton(button int, down bool) bool {
	d := 0
	if down {
		d = 1
	}
	return s.writeNativeCmd(fmt.Sprintf("BTN %d %d\n", button, d))
}

func (s *x11MJPEGStream) nativeKey(keysym uint32, repeat int) bool {
	if keysym == 0 {
		return false
	}
	if repeat <= 0 {
		repeat = 1
	}
	if repeat > 64 {
		repeat = 64
	}
	return s.writeNativeCmd(fmt.Sprintf("KEY 0x%x %d\n", keysym, repeat))
}

func (s *x11MJPEGStream) stop() {
	if s == nil {
		return
	}
	s.mu.Lock()
	if s.stdin != nil {
		_ = s.stdin.Close()
		s.stdin = nil
	}
	s.mu.Unlock()
	if s.cmd != nil && s.cmd.Process != nil {
		terminateExecProcessGroup(s.cmd.Process)
	}
	if s.cancel != nil {
		s.cancel()
	}
	select {
	case <-s.done:
	case <-time.After(220 * time.Millisecond):
	}
}

// readMJPEGPipeFrames parses concatenated JPEG images (SOI 0xFFD8 .. EOI 0xFFD9) from an ffmpeg image2pipe stream.
func readMJPEGPipeFrames(r io.Reader, onJPEG func([]byte)) {
	var buf []byte
	chunk := make([]byte, 32*1024)
	soiMarker := []byte{0xFF, 0xD8}
	eoiMarker := []byte{0xFF, 0xD9}

	for {
		n, err := r.Read(chunk)
		if n > 0 {
			buf = append(buf, chunk[:n]...)
			// Prevent unbounded growth on malformed bytes.
			if len(buf) > 4*1024*1024 {
				buf = buf[len(buf)-512*1024:]
			}
			for {
				soi := bytes.Index(buf, soiMarker)
				if soi < 0 {
					if len(buf) > 1 {
						buf = buf[len(buf)-1:]
					}
					break
				}
				if soi > 0 {
					buf = buf[soi:]
				}
				if len(buf) < 4 {
					break
				}
				eoi := bytes.Index(buf[2:], eoiMarker)
				if eoi < 0 {
					break
				}
				end := 2 + eoi + 2
				frame := make([]byte, end)
				copy(frame, buf[:end])
				buf = buf[end:]
				onJPEG(frame)
			}
		}
		if err != nil {
			return
		}
	}
}

// sanitizeChromeProfileCleanExit marks Chrome's Default/Preferences as a clean exit before boot so
// restarting milod never causes Chrome to restore stale multi-tab browser windows onto Xvfb.
func sanitizeChromeProfileCleanExit(effectiveProfileDir string) {
	if strings.TrimSpace(effectiveProfileDir) == "" {
		return
	}
	prefPath := filepath.Join(effectiveProfileDir, "Default", "Preferences")
	raw, err := os.ReadFile(prefPath)
	if err != nil || len(raw) == 0 || len(raw) > 8*1024*1024 {
		return
	}
	s := string(raw)
	updated := strings.ReplaceAll(s, `"exit_type":"Crashed"`, `"exit_type":"Normal"`)
	updated = strings.ReplaceAll(updated, `"exited_cleanly":false`, `"exited_cleanly":true`)
	if updated != s {
		_ = os.WriteFile(prefPath, []byte(updated), 0o600)
	}
}

func (m *browserHostManager) launchX11GraphicalChromeProcessLocked(
	ctx context.Context,
	chromeBin string,
	effectiveProfileDir string,
	noSandbox bool,
) error {
	for _, lockName := range []string{"SingletonLock", "SingletonCookie", "SingletonSocket", "DevToolsActivePort"} {
		_ = os.Remove(filepath.Join(effectiveProfileDir, lockName))
	}
	sanitizeChromeProfileCleanExit(effectiveProfileDir)
	if m.x11Host == nil || !m.x11Host.isAlive() {
		if m.x11Host != nil {
			m.x11Host.stop()
		}
		xh, err := startX11DisplayHost(ctx)
		if err != nil {
			return err
		}
		m.x11Host = xh
	}

	initMarker := "milo-init-boot"
	initAppURL := "data:text/html,<html><head><title>" + initMarker + "</title></head><body style='margin:0;background:#fff'></body></html>"
	args := []string{
		"--ozone-platform=x11",
		"--remote-debugging-port=0",
		"--remote-debugging-address=127.0.0.1",
		"--user-data-dir=" + effectiveProfileDir,
		"--app=" + initAppURL,
		"--window-position=0,0",
		fmt.Sprintf("--window-size=%d,%d", defaultMobileViewportW, defaultMobileViewportH),
		"--no-first-run",
		"--no-default-browser-check",
		"--no-session-restore",
		"--hide-crash-restore-bubble",
		"--disable-session-crashed-bubble",
		"--disable-infobars",
		"--test-type",
		"--force-device-scale-factor=1",
		"--disable-smooth-scrolling",
		"--disable-dbus",
		"--disable-background-networking",
		"--disable-background-timer-throttling",
		"--disable-backgrounding-occluded-windows",
		"--disable-renderer-backgrounding",
		"--disable-sync",
		"--disable-default-apps",
		"--disable-component-update",
		"--disable-translate",
		"--disable-save-password-bubble",
		"--disable-features=OptimizationHints,MediaRouter,DialMediaRouteProvider,Translate,AutofillServerCommunication,PasswordManagerOnboarding,OverscrollHistoryNavigation,TouchpadOverscrollHistoryNavigation",
		"--metrics-recording-only",
		"--mute-audio",
		"--password-store=basic",
		"--use-mock-keychain",
		"--disable-blink-features=AutomationControlled",
		"--disable-dev-shm-usage",
	}
	if noSandbox {
		args = append(args, "--no-sandbox", "--disable-setuid-sandbox")
	}

	procCtx, procCancel := context.WithCancel(context.Background())
	cmd := exec.CommandContext(procCtx, chromeBin, args...)
	cmd.Env = m.x11Host.childEnv()
	configureExecProcAttr(cmd)
	stderrPipe, err := cmd.StderrPipe()
	if err != nil {
		procCancel()
		return err
	}
	cmd.Stdout = io.Discard
	if err := cmd.Start(); err != nil {
		procCancel()
		return fmt.Errorf("start x11 chrome: %w", err)
	}

	wsCh := make(chan string, 1)
	var stderrMu sync.Mutex
	var stderrTail []string
	// CRITICAL: Drain stderrPipe continuously for the entire lifetime of the Chrome process!
	// Returning early after "DevTools listening on ws://" would leave stderrPipe unread, causing
	// Chrome's main UI thread to deadlock inside write(2, ...) once 64KB of stderr logs accumulate.
	go func() {
		sc := bufio.NewScanner(stderrPipe)
		sc.Buffer(make([]byte, 0, 16*1024), 256*1024)
		for sc.Scan() {
			line := sc.Text()
			if trimmed := strings.TrimSpace(line); trimmed != "" {
				stderrMu.Lock()
				if len(stderrTail) >= 12 {
					stderrTail = stderrTail[1:]
				}
				stderrTail = append(stderrTail, trimmed)
				stderrMu.Unlock()
			}
			if idx := strings.Index(line, "DevTools listening on ws://"); idx >= 0 {
				wsURL := strings.TrimSpace(line[idx+len("DevTools listening on "):])
				select {
				case wsCh <- wsURL:
				default:
				}
			}
		}
		_, _ = io.Copy(io.Discard, stderrPipe)
	}()
	formatBootErr := func(base string) error {
		stderrMu.Lock()
		tail := strings.Join(stderrTail, " | ")
		stderrMu.Unlock()
		if len(tail) > 360 {
			tail = tail[len(tail)-360:]
		}
		if tail == "" {
			return errors.New(base)
		}
		return fmt.Errorf("%s (%s)", base, tail)
	}

	exited := &atomic.Bool{}
	exitCh := make(chan struct{})
	go func() {
		_ = cmd.Wait()
		exited.Store(true)
		close(exitCh)
	}()

	deadline := time.NewTimer(12 * time.Second)
	defer deadline.Stop()
	poll := time.NewTicker(25 * time.Millisecond)
	defer poll.Stop()

	activePortFile := filepath.Join(effectiveProfileDir, "DevToolsActivePort")
	var detectedWS string
	for detectedWS == "" {
		select {
		case wsURL := <-wsCh:
			detectedWS = wsURL
		case <-exitCh:
			select {
			case wsURL := <-wsCh:
				detectedWS = wsURL
			default:
				procCancel()
				return formatBootErr("X11 Chrome process exited prematurely")
			}
		case <-poll.C:
			if raw, rErr := os.ReadFile(activePortFile); rErr == nil {
				lines := strings.Split(strings.TrimSpace(string(raw)), "\n")
				if len(lines) >= 2 && strings.TrimSpace(lines[0]) != "" && strings.HasPrefix(strings.TrimSpace(lines[1]), "/") {
					detectedWS = "ws://127.0.0.1:" + strings.TrimSpace(lines[0]) + strings.TrimSpace(lines[1])
				}
			}
		case <-ctx.Done():
			terminateExecProcessGroup(cmd.Process)
			procCancel()
			return ctx.Err()
		case <-deadline.C:
			terminateExecProcessGroup(cmd.Process)
			procCancel()
			return formatBootErr("start X11 Chrome timeout")
		}
	}

	idxColon := strings.LastIndex(detectedWS, ":")
	if idxColon < 0 {
		terminateExecProcessGroup(cmd.Process)
		procCancel()
		return fmt.Errorf("invalid devtools ws: %s", detectedWS)
	}
	portPart := detectedWS[idxColon+1:]
	if slash := strings.IndexByte(portPart, '/'); slash >= 0 {
		portPart = portPart[:slash]
	}
	if portPart == "" {
		terminateExecProcessGroup(cmd.Process)
		procCancel()
		return fmt.Errorf("missing port in devtools ws: %s", detectedWS)
	}

	m.cmd = cmd
	m.cmdCancel = procCancel
	m.cmdExited = exited
	m.browserWS = detectedWS
	m.httpBase = "http://127.0.0.1:" + portPart
	m.externalMode = false
	m.chromeBin = chromeBin
	m.effectiveProfile = effectiveProfileDir
	return nil
}

// openNewX11AppWindowTarget claims the initial chromeless --app window or spawns a new chromeless --app
// window inside the running persistent Chrome session and binds its 1:1 X11 Window ID.
func (m *browserHostManager) openNewX11AppWindowTarget(ctx context.Context, sid, httpBase string) (targetID, pageWS, wid string, err error) {
	m.mu.Lock()
	xh := m.x11Host
	chromeBin := m.chromeBin
	profDir := m.effectiveProfile
	m.mu.Unlock()
	if xh == nil || !xh.isAlive() {
		return "", "", "", errors.New("x11 display inactive")
	}

	type cdpListEntry struct {
		ID                   string `json:"id"`
		Type                 string `json:"type"`
		Title                string `json:"title"`
		URL                  string `json:"url"`
		WebSocketDebuggerURL string `json:"webSocketDebuggerUrl"`
	}
	fetchList := func() []cdpListEntry {
		req, rErr := http.NewRequestWithContext(ctx, http.MethodGet, httpBase+"/json/list", nil)
		if rErr != nil {
			return nil
		}
		resp, dErr := m.httpClient.Do(req)
		if dErr != nil {
			return nil
		}
		defer func() { _ = resp.Body.Close() }()
		var list []cdpListEntry
		_ = json.NewDecoder(resp.Body).Decode(&list)
		return list
	}

	// 1. Check if the initial boot chromeless --app window ("milo-init-boot") is unclaimed.
	for _, item := range fetchList() {
		if item.Type == "page" && item.WebSocketDebuggerURL != "" &&
			(strings.Contains(item.Title, "milo-init-boot") || strings.Contains(item.URL, "milo-init-boot")) {
			m.mu.Lock()
			alreadyUsed := m.claimedTargets[item.ID]
			for _, t := range m.tabs {
				if t != nil && t.targetID == item.ID {
					alreadyUsed = true
					break
				}
			}
			if !alreadyUsed {
				m.claimedTargets[item.ID] = true
				m.mu.Unlock()
				w := xh.findWindowByMarker(ctx, "milo-init-boot")
				if w != "" {
					xh.focusAndFitWindow(w, defaultMobileViewportW, defaultMobileViewportH)
				}
				return item.ID, item.WebSocketDebuggerURL, w, nil
			}
			m.mu.Unlock()
		}
	}

	// 2. Spawn an additional chromeless --app window inside the existing Chrome profile process.
	marker := fmt.Sprintf("milo-win-%d", time.Now().UnixNano())
	appURL := "data:text/html,<html><head><title>" + marker + "</title></head><body style='margin:0;background:#fff'></body></html>"
	if chromeBin != "" && profDir != "" {
		sctx, scancel := context.WithTimeout(ctx, 5*time.Second)
		spawnCmd := exec.CommandContext(
			sctx,
			chromeBin,
			"--ozone-platform=x11",
			"--user-data-dir="+profDir,
			"--app="+appURL,
			"--window-position=0,0",
			fmt.Sprintf("--window-size=%d,%d", defaultMobileViewportW, defaultMobileViewportH),
			"--force-device-scale-factor=1",
			"--disable-smooth-scrolling",
			"--no-session-restore",
			"--hide-crash-restore-bubble",
			"--disable-session-crashed-bubble",
			"--disable-infobars",
			"--test-type",
			"--disable-dbus",
		)
		spawnCmd.Env = xh.childEnv()
		spawnCmd.Stdout = io.Discard
		spawnCmd.Stderr = io.Discard
		_ = spawnCmd.Run()
		scancel()

		deadline := time.Now().Add(6 * time.Second)
		for time.Now().Before(deadline) && ctx.Err() == nil {
			for _, item := range fetchList() {
				if item.Type == "page" && item.WebSocketDebuggerURL != "" &&
					(strings.Contains(item.Title, marker) || strings.Contains(item.URL, marker)) {
					m.mu.Lock()
					m.claimedTargets[item.ID] = true
					m.mu.Unlock()
					w := xh.findWindowByMarker(ctx, marker)
					if w != "" {
						xh.focusAndFitWindow(w, defaultMobileViewportW, defaultMobileViewportH)
					}
					return item.ID, item.WebSocketDebuggerURL, w, nil
				}
			}
			select {
			case <-ctx.Done():
				return "", "", "", ctx.Err()
			case <-time.After(45 * time.Millisecond):
			}
		}
	}

	targetID, pageWS, err = m.openNewTabTarget(ctx, httpBase)
	return targetID, pageWS, "", err
}

func isPurePrintableASCII(s string) bool {
	if s == "" || len(s) > 160 {
		return false
	}
	for i := 0; i < len(s); i++ {
		b := s[i]
		if b < 0x20 || b > 0x7E {
			return false
		}
	}
	return true
}

func mapX11KeysymCode(keyName string) (uint32, string, bool) {
	switch strings.ToLower(strings.TrimSpace(keyName)) {
	case "enter", "return":
		return 0xff0d, "Return", true
	case "backspace":
		return 0xff08, "BackSpace", true
	case "delete":
		return 0xffff, "Delete", true
	case "tab":
		return 0xff09, "Tab", true
	case "escape", "esc":
		return 0xff1b, "Escape", true
	case "arrowup", "up":
		return 0xff52, "Up", true
	case "arrowdown", "down":
		return 0xff54, "Down", true
	case "arrowleft", "left":
		return 0xff51, "Left", true
	case "arrowright", "right":
		return 0xff53, "Right", true
	case "space":
		return 0x0020, "space", true
	default:
		return 0, "", false
	}
}

func mapX11Keysym(keyName string) (string, bool) {
	_, name, ok := mapX11KeysymCode(keyName)
	return name, ok
}

// resolveTabX11WindowID recovers a tab's exact X11 Window ID via a 1ms temporary document.title probe
// whenever the initial window binding was missed or recreated.
func (t *liveBrowserTab) resolveTabX11WindowID(ctx context.Context) string {
	if t == nil || !t.x11Mode || t.x11Host == nil || !t.x11Host.isAlive() {
		return ""
	}
	t.mu.Lock()
	existing := t.x11WindowID
	t.mu.Unlock()
	if existing != "" && t.x11Host.windowExists(ctx, existing) {
		return existing
	}
	if t.cdp == nil || t.cdp.IsClosed() {
		return existing
	}
	marker := fmt.Sprintf("milo-bind-%d", time.Now().UnixNano())
	pctx, cancel := context.WithTimeout(ctx, 900*time.Millisecond)
	defer cancel()
	raw, err := t.cdp.Call(pctx, "Runtime.evaluate", map[string]any{
		"expression":    fmt.Sprintf(`(() => { const prev = document.title || ""; document.title = %q; return prev; })()`, marker),
		"returnByValue": true,
	})
	if err != nil {
		return existing
	}
	var prevResp struct {
		Result struct {
			Value string `json:"value"`
		} `json:"result"`
	}
	_ = json.Unmarshal(raw, &prevResp)
	var found string
	for i := 0; i < 8; i++ {
		if out, sErr := t.x11Host.runXdotoolOutput(pctx, "search", "--onlyvisible", "--name", marker); sErr == nil && out != "" {
			fields := strings.Fields(out)
			if len(fields) > 0 {
				found = fields[len(fields)-1]
				break
			}
		}
		time.Sleep(25 * time.Millisecond)
	}
	_, _ = t.cdp.Call(pctx, "Runtime.evaluate", map[string]any{
		"expression": fmt.Sprintf(`(() => { if (document.title === %q) document.title = %q; })()`, marker, prevResp.Result.Value),
	})
	if found != "" {
		t.mu.Lock()
		t.x11WindowID = found
		t.mu.Unlock()
		return found
	}
	return existing
}

// stageX11TabWindow guarantees ONLY activeTab's chromeless --app window occupies (0, 0, w, h) on the
// shared Xvfb display: sibling session windows and accidental tabbed Chrome windows are parked off-stage
// at (x11OffStageParkX, 0), and activeTab receives XRaiseWindow + XSetInputFocus.
func (m *browserHostManager) stageX11TabWindow(ctx context.Context, activeTab *liveBrowserTab, w, h int) {
	if m == nil || activeTab == nil || !activeTab.x11Mode || activeTab.x11Host == nil || !activeTab.x11Host.isAlive() {
		return
	}
	xh := activeTab.x11Host
	w = clampInt(w, 320, x11ScreenMaxW)
	h = clampInt(h, 380, x11ScreenMaxH)

	wid := activeTab.resolveTabX11WindowID(ctx)

	parked := make(map[string]bool)
	m.mu.Lock()
	for _, other := range m.tabs {
		if other == nil || other == activeTab {
			continue
		}
		other.mu.Lock()
		owid := other.x11WindowID
		other.mu.Unlock()
		if owid != "" && owid != wid {
			parked[owid] = true
		}
	}
	m.mu.Unlock()

	for owid := range parked {
		xh.parkWindowOffStage(owid)
	}

	// Also park any accidental normal tabbed "- Google Chrome" window sitting near (0,0) so its 85px omnibox never steals clicks.
	pctx, cancel := context.WithTimeout(ctx, 350*time.Millisecond)
	if out, err := xh.runXdotoolOutput(pctx, "search", "--onlyvisible", "--name", "Google Chrome"); err == nil && out != "" {
		for _, rwid := range strings.Fields(out) {
			if rwid != "" && rwid != wid {
				parked[rwid] = true
				xh.parkWindowOffStage(rwid)
			}
		}
	}
	cancel()

	if wid != "" {
		activeTab.mu.Lock()
		xst := activeTab.x11Stream
		activeTab.mu.Unlock()
		if xst != nil {
			_ = xst.nativeBindWindow(wid, w, h)
		}
		xh.focusAndFitWindow(wid, w, h)
	}
}

func isBlankOrInitBrowserURL(u string) bool {
	s := strings.TrimSpace(u)
	return s == "" || strings.EqualFold(s, "about:blank") || strings.HasPrefix(strings.ToLower(s), "data:text/html,")
}

func isInitBrowserTitle(title string) bool {
	s := strings.TrimSpace(title)
	return strings.HasPrefix(s, "milo-init-boot") || strings.HasPrefix(s, "milo-win-")
}

func sanitizeWireBrowserURL(u string) string {
	s := strings.TrimSpace(u)
	if strings.HasPrefix(strings.ToLower(s), "data:text/html,") {
		return ""
	}
	return s
}

func sanitizeWireBrowserTitle(title string) string {
	if isInitBrowserTitle(title) {
		return ""
	}
	return title
}

// attachX11PopupTarget connects a lightweight CDP session to any newly opened unclaimed OAuth/login popup
// page target on the X11 Chrome instance so CDP pointer/keyboard input routes into the visible popup window
// until the popup closes.
func (t *liveBrowserTab) attachX11PopupTarget(ctx context.Context) {
	if t == nil || !t.x11Mode || t.hostMgr == nil {
		return
	}
	t.mu.Lock()
	if t.x11PopupCDP != nil && !t.x11PopupCDP.IsClosed() {
		t.mu.Unlock()
		return
	}
	t.x11PopupCDP = nil
	t.x11PopupTargetID = ""
	t.mu.Unlock()

	mgr := t.hostMgr
	mgr.mu.Lock()
	httpBase := mgr.httpBase
	claimed := make(map[string]bool, len(mgr.tabs)+len(mgr.claimedTargets))
	for _, ot := range mgr.tabs {
		if ot != nil && ot.targetID != "" {
			claimed[ot.targetID] = true
		}
		if ot != nil {
			ot.mu.Lock()
			if ot.x11PopupTargetID != "" {
				claimed[ot.x11PopupTargetID] = true
			}
			ot.mu.Unlock()
		}
	}
	for cid := range mgr.claimedTargets {
		claimed[cid] = true
	}
	hc := mgr.httpClient
	mgr.mu.Unlock()
	if httpBase == "" || hc == nil {
		return
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, httpBase+"/json/list", nil)
	if err != nil {
		return
	}
	resp, err := hc.Do(req)
	if err != nil {
		return
	}
	var list []struct {
		ID                   string `json:"id"`
		Type                 string `json:"type"`
		URL                  string `json:"url"`
		Title                string `json:"title"`
		WebSocketDebuggerURL string `json:"webSocketDebuggerUrl"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&list)
	_ = resp.Body.Close()

	for _, item := range list {
		if item.Type != "page" || item.ID == "" || item.WebSocketDebuggerURL == "" || claimed[item.ID] {
			continue
		}
		if isBlankOrInitBrowserURL(item.URL) || isInitBrowserTitle(item.Title) {
			continue
		}
		pcdp, dErr := dialCDP(item.WebSocketDebuggerURL, 1200*time.Millisecond, nil)
		if dErr != nil {
			continue
		}
		ictx, cancel := context.WithTimeout(ctx, 800*time.Millisecond)
		_, _ = pcdp.Call(ictx, "Page.bringToFront", nil)
		_, _ = pcdp.Call(ictx, "Emulation.setFocusEmulationEnabled", map[string]any{"enabled": true})
		cancel()
		t.mu.Lock()
		if t.x11PopupCDP != nil {
			_ = t.x11PopupCDP.Close()
		}
		t.x11PopupCDP = pcdp
		t.x11PopupTargetID = item.ID
		t.mu.Unlock()
		t.nudgeX11StreamFrames(40*time.Millisecond, 180*time.Millisecond)
		return
	}
}

func (t *liveBrowserTab) activeX11InputCDP() *cdpConn {
	if t == nil {
		return nil
	}
	t.mu.Lock()
	pcdp := t.x11PopupCDP
	if pcdp != nil && !pcdp.IsClosed() {
		t.mu.Unlock()
		return pcdp
	}
	if pcdp != nil {
		t.x11PopupCDP = nil
		t.x11PopupTargetID = ""
	}
	base := t.cdp
	t.mu.Unlock()
	if base != nil && !base.IsClosed() {
		return base
	}
	return nil
}

func (t *liveBrowserTab) resetDanglingX11PointerLocked(ctx context.Context, icdp *cdpConn, xst *x11MJPEGStream, xh *x11DisplayHost) {
	if !t.touchActive {
		return
	}
	t.touchActive = false
	if icdp != nil {
		rctx, cancel := context.WithTimeout(ctx, 60*time.Millisecond)
		_, _ = icdp.Call(rctx, "Input.dispatchMouseEvent", map[string]any{
			"type":       "mouseReleased",
			"x":          t.touchStartX,
			"y":          t.touchStartY,
			"button":     "left",
			"buttons":    0,
			"clickCount": 1,
		})
		cancel()
		return
	}
	if xst == nil || !xst.nativeMouseButton(1, false) {
		_ = xh.sendCommands("mouseup 1")
	}
}

// handleX11Input dispatches trusted browser-process CDP pointer/wheel/keyboard events directly into the
// visible X11 Chrome window running inside the isolated Xvfb display (bypassing Chromium 158 Ozone/X11's
// bare-Xvfb XTest drop bug while keeping 60fps MIT-SHM XDamage capture), falling back to XTest/xdotool only
// when no CDP connection is attached.
func (t *liveBrowserTab) handleX11Input(ctx context.Context, p BrowserTakeoverInputParams, vw, vh float64) (BrowserTakeoverState, bool, error) {
	xh := t.x11Host
	if !t.x11Mode || xh == nil || !xh.isAlive() {
		return BrowserTakeoverState{}, false, nil
	}
	clamp01 := func(v float64) float64 {
		if v < 0 {
			return 0
		}
		if v > 1 {
			return 1
		}
		return v
	}
	act := strings.ToLower(strings.TrimSpace(p.Action))
	t.mu.Lock()
	xst := t.x11Stream
	primaryWID := t.x11WindowID
	t.mu.Unlock()
	icdp := t.activeX11InputCDP()

	nudgeFrame := func() {
		if xst != nil {
			_ = xst.requestImmediateFrame()
		}
	}
	scheduleNudgeBurst := func(delays ...time.Duration) {
		nudgeFrame()
		for _, d := range delays {
			delay := d
			go func() {
				time.Sleep(delay)
				t.mu.Lock()
				curSt := t.x11Stream
				t.mu.Unlock()
				if curSt != nil {
					_ = curSt.requestImmediateFrame()
				}
			}()
		}
	}

	afterClick := func(cx, cy float64) {
		scheduleNudgeBurst(55*time.Millisecond, 180*time.Millisecond, 360*time.Millisecond)
		t.refreshFocusedInputAfterTapAt(ctx, cx, cy)
		t.triggerAsyncMetadataRefresh(140 * time.Millisecond)
		go func(w, h int, wid string) {
			time.Sleep(200 * time.Millisecond)
			cctx, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
			defer cancel()
			xh.clampPopupWindows(cctx, wid, nil, w, h)
			t.attachX11PopupTarget(cctx)
		}(int(vw), int(vh), primaryWID)
	}

	switch act {
	case "tap", "click":
		x := clamp01(p.X) * vw
		y := clamp01(p.Y) * vh
		if primaryWID == "" {
			primaryWID = t.resolveTabX11WindowID(ctx)
			if primaryWID != "" {
				if xst != nil {
					_ = xst.nativeBindWindow(primaryWID, int(vw), int(vh))
				}
				xh.focusAndFitWindow(primaryWID, int(vw), int(vh))
			}
		}
		t.touchMu.Lock()
		t.resetDanglingX11PointerLocked(ctx, icdp, xst, xh)
		var err error
		if icdp != nil {
			_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y})
			_, err = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
				"type":       "mousePressed",
				"x":          x,
				"y":          y,
				"button":     "left",
				"buttons":    1,
				"clickCount": 1,
			})
			if err == nil {
				time.Sleep(2 * time.Millisecond)
				_, err = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
					"type":       "mouseReleased",
					"x":          x,
					"y":          y,
					"button":     "left",
					"buttons":    0,
					"clickCount": 1,
				})
			}
			xh.mu.Lock()
			xh.mouseX, xh.mouseY = math.Round(x), math.Round(y)
			xh.mu.Unlock()
		} else if xst != nil && xst.nativeClickLeft(x, y) {
			xh.mu.Lock()
			xh.mouseX, xh.mouseY = math.Round(x), math.Round(y)
			xh.mu.Unlock()
		} else {
			if primaryWID != "" {
				xh.focusAndFitWindow(primaryWID, int(vw), int(vh))
			}
			err = xh.clickLeftAt(x, y)
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, true, err
		}
		afterClick(x, y)
		return t.snapshotState(false, nil), true, nil

	case "touchstart", "mousedown":
		x := clamp01(p.X) * vw
		y := clamp01(p.Y) * vh
		t.touchMu.Lock()
		t.resetDanglingX11PointerLocked(ctx, icdp, xst, xh)
		t.touchActive = true
		t.touchStartX = x
		t.touchStartY = y
		t.touchMaxDist = 0
		var err error
		if icdp != nil {
			_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y})
			_, err = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
				"type":       "mousePressed",
				"x":          x,
				"y":          y,
				"button":     "left",
				"buttons":    1,
				"clickCount": 1,
			})
			xh.mu.Lock()
			xh.mouseX, xh.mouseY = math.Round(x), math.Round(y)
			xh.mu.Unlock()
		} else if xst != nil && xst.nativeMovePointer(x, y) && xst.nativeMouseButton(1, true) {
			xh.mu.Lock()
			xh.mouseX, xh.mouseY = math.Round(x), math.Round(y)
			xh.mu.Unlock()
		} else {
			xh.movePointerSmooth(x, y)
			err = xh.sendCommands("mousedown 1")
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, true, err
		}
		nudgeFrame()
		return t.snapshotState(false, nil), true, nil

	case "touchmove", "mousemove":
		x := clamp01(p.X) * vw
		y := clamp01(p.Y) * vh
		ix, iy := int(math.Round(x)), int(math.Round(y))
		t.touchMu.Lock()
		if !t.touchActive {
			t.touchMu.Unlock()
			return t.snapshotState(false, nil), true, nil
		}
		if d := math.Hypot(x-t.touchStartX, y-t.touchStartY); d > t.touchMaxDist {
			t.touchMaxDist = d
		}
		xh.mu.Lock()
		xh.mouseX, xh.mouseY = float64(ix), float64(iy)
		xh.mu.Unlock()
		var err error
		if icdp != nil {
			_, err = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
				"type":    "mouseMoved",
				"x":       x,
				"y":       y,
				"button":  "left",
				"buttons": 1,
			})
		} else if xst == nil || !xst.nativeMovePointer(float64(ix), float64(iy)) {
			err = xh.sendCommands(fmt.Sprintf("mousemove %d %d", ix, iy))
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, true, err
		}
		nudgeFrame()
		return t.snapshotState(false, nil), true, nil

	case "touchend", "mouseup":
		x := clamp01(p.X) * vw
		y := clamp01(p.Y) * vh
		ix, iy := int(math.Round(x)), int(math.Round(y))
		t.touchMu.Lock()
		if !t.touchActive {
			t.touchMu.Unlock()
			return t.snapshotState(false, nil), true, nil
		}
		if d := math.Hypot(x-t.touchStartX, y-t.touchStartY); d > t.touchMaxDist {
			t.touchMaxDist = d
		}
		wasTap := t.touchMaxDist < 12.0
		t.touchActive = false
		xh.mu.Lock()
		xh.mouseX, xh.mouseY = float64(ix), float64(iy)
		xh.mu.Unlock()
		var err error
		if icdp != nil {
			_, err = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
				"type":       "mouseReleased",
				"x":          x,
				"y":          y,
				"button":     "left",
				"buttons":    0,
				"clickCount": 1,
			})
		} else if xst != nil && xst.nativeMovePointer(float64(ix), float64(iy)) && xst.nativeMouseButton(1, false) {
			// Dispatched directly via XTest (<0.05ms)
		} else {
			err = xh.sendCommands(
				fmt.Sprintf("mousemove %d %d", ix, iy),
				"mouseup 1",
			)
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, true, err
		}
		if wasTap {
			afterClick(x, y)
		} else {
			nudgeFrame()
			t.scheduleSettleFrame(180 * time.Millisecond)
		}
		return t.snapshotState(false, nil), true, nil

	case "touchcancel":
		t.touchMu.Lock()
		wasActive := t.touchActive
		t.touchActive = false
		if wasActive {
			if icdp != nil {
				_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
					"type":       "mouseReleased",
					"x":          t.touchStartX,
					"y":          t.touchStartY,
					"button":     "left",
					"buttons":    0,
					"clickCount": 1,
				})
			} else if xst == nil || !xst.nativeMouseButton(1, false) {
				_ = xh.sendCommands("mouseup 1")
			}
		}
		t.touchMu.Unlock()
		return t.snapshotState(false, nil), true, nil

	case "scroll":
		x := clamp01(p.X) * vw
		y := clamp01(p.Y) * vh
		if p.X == 0 && p.Y == 0 {
			x, y = vw*0.5, vh*0.5
		}
		// 1px-exact sub-millisecond smooth scrolling via local loopback CDP mouseWheel (~0.3ms, zero 48px stair-stepping).
		if icdp != nil && (math.Abs(p.DeltaX) > 0.01 || math.Abs(p.DeltaY) > 0.01) {
			wctx, wcancel := context.WithTimeout(ctx, 350*time.Millisecond)
			_, cdpErr := icdp.Call(wctx, "Input.dispatchMouseEvent", map[string]any{
				"type":   "mouseWheel",
				"x":      x,
				"y":      y,
				"deltaX": p.DeltaX,
				"deltaY": p.DeltaY,
			})
			wcancel()
			if cdpErr == nil {
				nudgeFrame()
				t.scheduleSettleFrame(160 * time.Millisecond)
				return t.snapshotState(false, nil), true, nil
			}
		}
		ix, iy := int(math.Round(x)), int(math.Round(y))
		const pxPerWheelTick = 24.0
		t.touchMu.Lock()
		t.scrollRemY += p.DeltaY
		t.scrollRemX += p.DeltaX
		ticksY := int(t.scrollRemY / pxPerWheelTick)
		t.scrollRemY -= float64(ticksY) * pxPerWheelTick
		ticksX := int(t.scrollRemX / pxPerWheelTick)
		t.scrollRemX -= float64(ticksX) * pxPerWheelTick
		var cmds []string
		if ticksY != 0 || ticksX != 0 {
			cmds = append(cmds, fmt.Sprintf("mousemove %d %d", ix, iy))
			if ticksY > 0 {
				cmds = append(cmds, fmt.Sprintf("click --repeat %d --delay 1 5", clampInt(ticksY, 1, 32)))
			} else if ticksY < 0 {
				cmds = append(cmds, fmt.Sprintf("click --repeat %d --delay 1 4", clampInt(-ticksY, 1, 32)))
			}
			if ticksX > 0 {
				cmds = append(cmds, fmt.Sprintf("click --repeat %d --delay 1 7", clampInt(ticksX, 1, 24)))
			} else if ticksX < 0 {
				cmds = append(cmds, fmt.Sprintf("click --repeat %d --delay 1 6", clampInt(-ticksX, 1, 24)))
			}
		}
		var err error
		if len(cmds) > 0 {
			err = xh.sendCommands(cmds...)
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, true, err
		}
		nudgeFrame()
		t.scheduleSettleFrame(180 * time.Millisecond)
		return t.snapshotState(false, nil), true, nil

	case "drag":
		x1 := clamp01(p.X) * vw
		y1 := clamp01(p.Y) * vh
		x2 := clamp01(p.X2) * vw
		y2 := clamp01(p.Y2) * vh
		steps := clampInt(p.Steps, 6, 28)
		if p.Steps == 0 {
			steps = 12
		}
		durMs := clampInt(p.DurationMs, 60, 1200)
		if p.DurationMs == 0 {
			durMs = 180
		}
		stepDelay := time.Duration(durMs/steps) * time.Millisecond

		t.opMu.Lock()
		t.touchMu.Lock()
		t.resetDanglingX11PointerLocked(ctx, icdp, xst, xh)
		t.touchMu.Unlock()
		if icdp != nil {
			_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x1, "y": y1})
			_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
				"type":       "mousePressed",
				"x":          x1,
				"y":          y1,
				"button":     "left",
				"buttons":    1,
				"clickCount": 1,
			})
			for i := 1; i <= steps; i++ {
				f := float64(i) / float64(steps)
				_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
					"type":    "mouseMoved",
					"x":       x1 + (x2-x1)*f,
					"y":       y1 + (y2-y1)*f,
					"button":  "left",
					"buttons": 1,
				})
				nudgeFrame()
				time.Sleep(stepDelay)
			}
			_, _ = icdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
				"type":       "mouseReleased",
				"x":          x2,
				"y":          y2,
				"button":     "left",
				"buttons":    0,
				"clickCount": 1,
			})
		} else if xst != nil && xst.nativeMovePointer(x1, y1) && xst.nativeMouseButton(1, true) {
			for i := 1; i <= steps; i++ {
				f := float64(i) / float64(steps)
				_ = xst.nativeMovePointer(x1+(x2-x1)*f, y1+(y2-y1)*f)
				time.Sleep(stepDelay)
			}
			_ = xst.nativeMouseButton(1, false)
		} else {
			xh.movePointerSmooth(x1, y1)
			_ = xh.sendCommands("mousedown 1")
			for i := 1; i <= steps; i++ {
				f := float64(i) / float64(steps)
				cx := int(math.Round(x1 + (x2-x1)*f))
				cy := int(math.Round(y1 + (y2-y1)*f))
				_ = xh.sendCommands(fmt.Sprintf("mousemove %d %d", cx, cy))
				time.Sleep(stepDelay)
			}
			_ = xh.sendCommands("mouseup 1")
		}
		xh.mu.Lock()
		xh.mouseX, xh.mouseY = x2, y2
		xh.mu.Unlock()
		t.opMu.Unlock()
		nudgeFrame()
		t.scheduleSettleFrame(180 * time.Millisecond)
		return t.snapshotState(false, nil), true, nil

	case "key":
		count := p.Repeat
		if count <= 0 {
			count = 1
		}
		if count > 64 {
			count = 64
		}
		if icdp != nil {
			t.touchMu.Lock()
			var keyErr error
			for i := 0; i < count; i++ {
				if err := dispatchNamedKeyOnCDP(ctx, icdp, p.Key); err != nil {
					keyErr = err
					break
				}
			}
			t.touchMu.Unlock()
			if keyErr == nil {
				scheduleNudgeBurst(45*time.Millisecond, 140*time.Millisecond)
				if strings.EqualFold(strings.TrimSpace(p.Key), "enter") || strings.EqualFold(strings.TrimSpace(p.Key), "return") || strings.EqualFold(strings.TrimSpace(p.Key), "tab") {
					t.triggerAsyncMetadataRefresh(90 * time.Millisecond)
				}
				t.scheduleSettleFrame(160 * time.Millisecond)
				return t.snapshotState(false, nil), true, nil
			}
		}
		if ksHex, ksName, ok := mapX11KeysymCode(p.Key); ok {
			if primaryWID == "" {
				primaryWID = t.resolveTabX11WindowID(ctx)
			}
			t.touchMu.Lock()
			dispatchedNative := false
			if xst != nil {
				dispatchedNative = xst.nativeKey(ksHex, count)
			}
			t.touchMu.Unlock()
			if dispatchedNative {
				scheduleNudgeBurst(45*time.Millisecond, 140*time.Millisecond)
				if ksName == "Return" || ksName == "Tab" {
					t.triggerAsyncMetadataRefresh(90 * time.Millisecond)
				}
				t.scheduleSettleFrame(160 * time.Millisecond)
				return t.snapshotState(false, nil), true, nil
			}
			if primaryWID != "" {
				xh.focusAndFitWindow(primaryWID, int(vw), int(vh))
				t.touchMu.Lock()
				err := xh.sendCommands(fmt.Sprintf("key --clearmodifiers --repeat %d --delay 2 %s", count, ksName))
				t.touchMu.Unlock()
				if err == nil {
					t.scheduleSettleFrame(160 * time.Millisecond)
					return t.snapshotState(false, nil), true, nil
				}
			}
		}

	case "text", "type", "paste":
		if p.Text != "" && icdp != nil {
			t.touchMu.Lock()
			_, err := icdp.Call(ctx, "Input.insertText", map[string]any{"text": p.Text})
			t.touchMu.Unlock()
			if err == nil {
				scheduleNudgeBurst(35*time.Millisecond, 120*time.Millisecond)
				if act == "paste" {
					t.triggerAsyncMetadataRefresh(100 * time.Millisecond)
				}
				t.scheduleSettleFrame(160 * time.Millisecond)
				return t.snapshotState(false, nil), true, nil
			}
		}

	case "back", "forward", "reload":
		// Delegate history navigation & reload to deterministic CDP Page methods below, while nudging X11 capture!
		defer func() {
			scheduleNudgeBurst(120*time.Millisecond, 320*time.Millisecond)
		}()
	}

	return BrowserTakeoverState{}, false, nil
}
