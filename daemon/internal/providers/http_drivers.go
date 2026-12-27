package providers

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"encoding/xml"
	"fmt"
	"html"
	"image"
	"image/color"
	"image/png"
	"io"
	"math"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
)

const maxReadFileBytes = 2 * 1024 * 1024

func truncateUTF8Bytes(s string, maxBytes int) (string, bool) {
	if maxBytes <= 0 {
		return "", len(s) > 0
	}
	if len(s) <= maxBytes {
		return s, false
	}
	cut := maxBytes
	for cut > 0 && !utf8.RuneStart(s[cut]) {
		cut--
	}
	return s[:cut], true
}

func truncateUTF8TailBytes(s string, maxBytes int) string {
	if maxBytes <= 0 || len(s) <= maxBytes {
		return s
	}
	start := len(s) - maxBytes
	for start < len(s) && !utf8.RuneStart(s[start]) {
		start++
	}
	return s[start:]
}

func truncateUTF8WithSuffix(s string, maxBytes int, suffix string) string {
	if t, truncated := truncateUTF8Bytes(s, maxBytes); truncated {
		return t + suffix
	}
	return s
}

var (
	ssrfCGNATPrefix   = netip.MustParsePrefix("100.64.0.0/10")
	ssrfZeroNetPrefix = netip.MustParsePrefix("0.0.0.0/8")
	ssrfNAT64Prefix1  = netip.MustParsePrefix("64:ff9b::/96")
	ssrfNAT64Prefix2  = netip.MustParsePrefix("64:ff9b:1::/48")
	ssrf6to4Prefix    = netip.MustParsePrefix("2002::/16")
	urlKeyQueryRe     = regexp.MustCompile(`([?&]key=)[^&\s"']+`)
)

func isBlockedSSRFAddr(addr netip.Addr) bool {
	if !addr.IsValid() {
		return true
	}
	addr = addr.Unmap()
	if addr.IsLoopback() ||
		addr.IsPrivate() ||
		addr.IsLinkLocalUnicast() ||
		addr.IsLinkLocalMulticast() ||
		addr.IsMulticast() ||
		addr.IsUnspecified() ||
		addr.IsInterfaceLocalMulticast() {
		return true
	}
	if addr.Is4() {
		return ssrfCGNATPrefix.Contains(addr) || ssrfZeroNetPrefix.Contains(addr)
	}
	if ssrfNAT64Prefix1.Contains(addr) || ssrfNAT64Prefix2.Contains(addr) {
		raw16 := addr.As16()
		v4 := netip.AddrFrom4([4]byte{raw16[12], raw16[13], raw16[14], raw16[15]})
		return isBlockedSSRFAddr(v4)
	}
	if ssrf6to4Prefix.Contains(addr) {
		raw16 := addr.As16()
		v4 := netip.AddrFrom4([4]byte{raw16[2], raw16[3], raw16[4], raw16[5]})
		return isBlockedSSRFAddr(v4)
	}
	return false
}

func isBlockedSSRFIP(ip net.IP) bool {
	if ip == nil {
		return true
	}
	addr, ok := netip.AddrFromSlice(ip)
	if !ok {
		return true
	}
	return isBlockedSSRFAddr(addr)
}

// validateProviderEndpointURL permits http/https provider BaseURLs (including localhost/LAN for Ollama/vLLM)
// while blocking non-HTTP schemes and cloud link-local metadata endpoints (169.254.169.254 / fe80::/10).
func validateProviderEndpointURL(rawURL string) error {
	trimmed := strings.TrimSpace(rawURL)
	if trimmed == "" {
		return nil
	}
	u, err := url.Parse(trimmed)
	if err != nil {
		return fmt.Errorf("invalid provider BaseURL: %w", err)
	}
	scheme := strings.ToLower(u.Scheme)
	if scheme != "http" && scheme != "https" {
		return fmt.Errorf("unsupported provider BaseURL scheme %q", u.Scheme)
	}
	host := strings.ToLower(strings.TrimSpace(u.Hostname()))
	if host == "" {
		return fmt.Errorf("missing host in provider BaseURL")
	}
	if host == "metadata.google.internal" || host == "metadata" {
		return fmt.Errorf("blocked metadata host in provider BaseURL")
	}
	if ip := net.ParseIP(host); ip != nil {
		if addr, ok := netip.AddrFromSlice(ip); ok {
			addr = addr.Unmap()
			if addr.IsLinkLocalUnicast() || addr.IsLinkLocalMulticast() || addr.IsMulticast() {
				return fmt.Errorf("blocked link-local IP in provider BaseURL: %s", host)
			}
		}
	}
	return nil
}

// ValidatePublicFetchURL validates that rawURL is an http(s) URL resolving exclusively to public IPs.
func ValidatePublicFetchURL(ctx context.Context, rawURL string) (*url.URL, error) {
	return validatePublicFetchURL(ctx, rawURL)
}

// SafePublicHTTPClient returns an HTTP client that blocks SSRF dials and redirects to loopback/private/link-local IPs.
func SafePublicHTTPClient(timeout time.Duration) *http.Client {
	return safePublicHTTPClient(timeout)
}

func validatePublicFetchURL(ctx context.Context, rawURL string) (*url.URL, error) {
	u, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil {
		return nil, fmt.Errorf("invalid url: %w", err)
	}
	scheme := strings.ToLower(u.Scheme)
	if scheme != "http" && scheme != "https" {
		return nil, fmt.Errorf("unsupported url scheme %q (only http/https allowed)", u.Scheme)
	}
	host := strings.TrimSpace(u.Hostname())
	if host == "" {
		return nil, fmt.Errorf("missing url host")
	}
	lowerHost := strings.ToLower(host)
	if lowerHost == "localhost" || strings.HasSuffix(lowerHost, ".localhost") || strings.HasSuffix(lowerHost, ".local") {
		return nil, fmt.Errorf("blocked SSRF target host: %s", host)
	}
	if ip := net.ParseIP(host); ip != nil {
		if isBlockedSSRFIP(ip) {
			return nil, fmt.Errorf("blocked SSRF target IP: %s", ip.String())
		}
		return u, nil
	}
	ips, err := net.DefaultResolver.LookupIPAddr(ctx, host)
	if err != nil {
		return nil, fmt.Errorf("resolve host %s: %w", host, err)
	}
	if len(ips) == 0 {
		return nil, fmt.Errorf("host %s resolved to no addresses", host)
	}
	for _, ipa := range ips {
		if isBlockedSSRFIP(ipa.IP) {
			return nil, fmt.Errorf("blocked SSRF target %s resolved to private/internal IP %s", host, ipa.IP.String())
		}
	}
	return u, nil
}

var (
	sharedGuardedDialer = &net.Dialer{
		Timeout:   10 * time.Second,
		KeepAlive: 15 * time.Second,
	}

	// sharedGuardedWebTransport pools TLS/TCP connections for web_fetch/web_search
	// while strictly enforcing SSRF IP checks on every dial and disabling proxy bypass.
	sharedGuardedWebTransport = &http.Transport{
		Proxy: nil, // prevent proxy bypass of SSRF check
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			host, port, err := net.SplitHostPort(addr)
			if err != nil {
				return nil, err
			}
			lowerHost := strings.ToLower(strings.TrimSpace(host))
			if lowerHost == "localhost" || strings.HasSuffix(lowerHost, ".localhost") || strings.HasSuffix(lowerHost, ".local") {
				return nil, fmt.Errorf("blocked SSRF dial to %s", host)
			}
			if ip := net.ParseIP(host); ip != nil {
				if isBlockedSSRFIP(ip) {
					return nil, fmt.Errorf("blocked SSRF dial to %s", ip.String())
				}
				return sharedGuardedDialer.DialContext(ctx, network, net.JoinHostPort(ip.String(), port))
			}
			ips, err := net.DefaultResolver.LookupIPAddr(ctx, host)
			if err != nil {
				return nil, err
			}
			for _, ipa := range ips {
				if isBlockedSSRFIP(ipa.IP) {
					return nil, fmt.Errorf("blocked SSRF dial to %s (%s)", host, ipa.IP.String())
				}
			}
			var lastErr error
			for _, ipa := range ips {
				conn, dErr := sharedGuardedDialer.DialContext(ctx, network, net.JoinHostPort(ipa.IP.String(), port))
				if dErr == nil {
					return conn, nil
				}
				lastErr = dErr
			}
			if lastErr != nil {
				return nil, lastErr
			}
			return nil, fmt.Errorf("no routable public IP for %s", host)
		},
		MaxIdleConns:          64,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ResponseHeaderTimeout: 20 * time.Second,
		ForceAttemptHTTP2:     true,
	}

	sharedProviderTransport = &http.Transport{
		Proxy: http.ProxyFromEnvironment,
		DialContext: (&net.Dialer{
			Timeout:   15 * time.Second,
			KeepAlive: 30 * time.Second,
		}).DialContext,
		MaxIdleConns:          64,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   15 * time.Second,
		ResponseHeaderTimeout: 90 * time.Second,
		ForceAttemptHTTP2:     true,
	}

	sharedLoopbackTransport = &http.Transport{
		Proxy: nil,
		DialContext: (&net.Dialer{
			Timeout:   5 * time.Second,
			KeepAlive: 30 * time.Second,
		}).DialContext,
		MaxIdleConns:          32,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ResponseHeaderTimeout: 30 * time.Second,
		ForceAttemptHTTP2:     true,
	}

	sharedStreamingHTTPClient = &http.Client{
		Timeout:   0, // streaming body lifetime controlled by ctx
		Transport: sharedProviderTransport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 5 {
				return fmt.Errorf("too many redirects")
			}
			if err := validateProviderEndpointURL(req.URL.String()); err != nil {
				return err
			}
			if len(via) > 0 && !strings.EqualFold(req.URL.Host, via[0].URL.Host) {
				req.Header.Del("Authorization")
				req.Header.Del("x-api-key")
				req.Header.Del("x-goog-api-key")
			}
			return nil
		},
	}

	sharedLoopbackStreamingClient = &http.Client{
		Timeout:   0, // streaming body lifetime controlled by ctx
		Transport: sharedLoopbackTransport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 5 {
				return fmt.Errorf("too many redirects")
			}
			if err := validateProviderEndpointURL(req.URL.String()); err != nil {
				return err
			}
			return nil
		},
	}
)

func isLoopbackEndpointURL(rawURL string) bool {
	return strings.Contains(rawURL, "127.0.0.1") || strings.Contains(rawURL, "localhost") || strings.Contains(rawURL, "[::1]")
}

// pooledHTTPClient returns a lightweight http.Client sharing a singleton pooled Transport
// (using Proxy:nil for loopback targets like Ollama/LM Studio) with the caller's timeout.
func pooledHTTPClient(timeout time.Duration, rawURL string) *http.Client {
	tr := sharedProviderTransport
	if isLoopbackEndpointURL(rawURL) {
		tr = sharedLoopbackTransport
	}
	return &http.Client{
		Timeout:   timeout,
		Transport: tr,
	}
}

func safePublicHTTPClient(timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout:   timeout,
		Transport: sharedGuardedWebTransport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 5 {
				return fmt.Errorf("too many redirects")
			}
			if _, err := validatePublicFetchURL(req.Context(), req.URL.String()); err != nil {
				return fmt.Errorf("redirect blocked: %w", err)
			}
			return nil
		},
	}
}

func newStreamingHTTPClient() *http.Client {
	return sharedStreamingHTTPClient
}

func newStreamingHTTPClientForURL(rawURL string) *http.Client {
	if isLoopbackEndpointURL(rawURL) {
		return sharedLoopbackStreamingClient
	}
	return sharedStreamingHTTPClient
}

func scrubAPIKeyErr(err error, keys ...string) error {
	if err == nil {
		return nil
	}
	msg := urlKeyQueryRe.ReplaceAllString(err.Error(), "${1}[REDACTED]")
	for _, k := range keys {
		tk := strings.TrimSpace(k)
		if len(tk) >= 6 {
			msg = strings.ReplaceAll(msg, tk, "[REDACTED]")
		}
	}
	return fmt.Errorf("%s", msg)
}

func lookupShell() string {
	if envShell := strings.TrimSpace(os.Getenv("SHELL")); envShell != "" {
		base := strings.ToLower(filepath.Base(envShell))
		if base == "bash" || base == "zsh" || base == "sh" || base == "dash" {
			if st, err := os.Stat(envShell); err == nil && !st.IsDir() && (st.Mode()&0o111) != 0 {
				return envShell
			}
		}
	}
	for _, sh := range []string{"bash", "zsh", "sh"} {
		if p := FindBinary(sh); p != "" {
			return p
		}
		if p, err := exec.LookPath(sh); err == nil {
			return p
		}
	}
	return "/bin/sh"
}

func allowedAttachmentRoots(uploadsDirs []string) []string {
	var roots []string
	addRoot := func(dir string) {
		d := strings.TrimSpace(dir)
		if d == "" {
			return
		}
		if abs, err := filepath.Abs(d); err == nil {
			if realPath, rErr := filepath.EvalSymlinks(abs); rErr == nil {
				roots = append(roots, realPath)
			} else {
				roots = append(roots, filepath.Clean(abs))
			}
		}
	}
	for _, d := range uploadsDirs {
		addRoot(d)
	}
	if xdgCache := strings.TrimSpace(os.Getenv("XDG_CACHE_HOME")); xdgCache != "" {
		addRoot(filepath.Join(xdgCache, "milo-desktop"))
		addRoot(filepath.Join(xdgCache, "milo"))
	}
	if xdgData := strings.TrimSpace(os.Getenv("XDG_DATA_HOME")); xdgData != "" {
		addRoot(filepath.Join(xdgData, "milo-desktop", "cache"))
		addRoot(filepath.Join(xdgData, "milo-desktop", "uploads"))
		addRoot(filepath.Join(xdgData, "milo", "cache"))
		addRoot(filepath.Join(xdgData, "milo", "uploads"))
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		addRoot(filepath.Join(home, ".milo", "uploads"))
		addRoot(filepath.Join(home, ".cache", "milo-desktop"))
		addRoot(filepath.Join(home, ".cache", "milo"))
		addRoot(filepath.Join(home, ".local", "share", "milo-desktop", "cache"))
		addRoot(filepath.Join(home, ".local", "share", "milo-desktop", "uploads"))
		addRoot(filepath.Join(home, ".local", "share", "milo", "cache"))
		addRoot(filepath.Join(home, ".local", "share", "milo", "uploads"))
		addRoot(filepath.Join(home, "Library", "Caches", "Milo"))
		addRoot(filepath.Join(home, "Library", "Caches", "MiloDesktop"))
		addRoot(filepath.Join(home, "Library", "Application Support", "Milo", "cache"))
		addRoot(filepath.Join(home, "Library", "Application Support", "Milo", "uploads"))
		addRoot(filepath.Join(home, "Library", "Application Support", "MiloDesktop", "cache"))
		addRoot(filepath.Join(home, "Library", "Application Support", "MiloDesktop", "uploads"))
	}
	return roots
}

func isPathWithinRoots(candidate string, roots []string) (string, bool) {
	if candidate == "" || len(roots) == 0 {
		return "", false
	}
	abs, err := filepath.Abs(candidate)
	if err != nil {
		return "", false
	}
	realPath, err := filepath.EvalSymlinks(abs)
	if err != nil {
		return "", false
	}
	st, err := os.Lstat(realPath)
	if err != nil || !st.Mode().IsRegular() {
		return "", false
	}
	if IsSensitiveAttachmentPath(realPath) {
		return "", false
	}
	for _, root := range roots {
		rel, rErr := filepath.Rel(root, realPath)
		if rErr == nil && rel != "" && rel != "." && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) && !filepath.IsAbs(rel) {
			return realPath, true
		}
	}
	return "", false
}

func resolveCandidateAttachmentPath(raw string, uploadsDirs []string) string {
	p := strings.TrimSpace(raw)
	if p == "" {
		return ""
	}
	if strings.HasPrefix(p, "file://") {
		if u, err := url.Parse(p); err == nil && u.Path != "" {
			if unescaped, uErr := url.PathUnescape(u.Path); uErr == nil && unescaped != "" {
				p = unescaped
			} else {
				p = u.Path
			}
		} else {
			rawPath := strings.TrimPrefix(p, "file://")
			if unescaped, uErr := url.PathUnescape(rawPath); uErr == nil && unescaped != "" {
				p = unescaped
			} else {
				p = rawPath
			}
		}
	}
	roots := allowedAttachmentRoots(uploadsDirs)
	if !strings.HasPrefix(p, "/v1/attachments/") {
		// Security: NEVER read arbitrary host paths (e.g. ~/.ssh/id_rsa or ~/.milo/provider_secrets.json)
		// supplied in client attachment uriString. Only permit files strictly inside authorized attachment roots.
		if safeReal, ok := isPathWithinRoots(p, roots); ok {
			return safeReal
		}
	}
	if strings.HasPrefix(p, "/v1/attachments/") || strings.Contains(p, "/.milo/uploads/") || strings.Contains(p, "/uploads/") {
		base := filepath.Base(p)
		if base != "" && base != "." && base != ".." && !strings.HasPrefix(base, ".part_") {
			for _, d := range roots {
				cand := filepath.Join(d, base)
				if safeReal, ok := isPathWithinRoots(cand, []string{d}); ok {
					return safeReal
				}
			}
		}
	}
	return ""
}

// ResolveAttachmentLocalPath resolves daemon-hosted /v1/attachments/<name> paths or
// authorized attachment-root file:// URLs to a verified readable local file.
func ResolveAttachmentLocalPath(att proto.Attachment, uploadsDirs ...string) string {
	if lp := resolveCandidateAttachmentPath(derefStr(att.RemotePath), uploadsDirs); lp != "" {
		return lp
	}
	if lp := resolveCandidateAttachmentPath(derefStr(att.URIString), uploadsDirs); lp != "" {
		return lp
	}
	return ""
}

func resolveAttachmentLocalPath(att proto.Attachment, uploadsDirs ...string) string {
	return ResolveAttachmentLocalPath(att, uploadsDirs...)
}

func derefStr(s *string) string {
	if s == nil {
		return ""
	}
	return *s
}

func isImageAttachment(att proto.Attachment, localPath string) bool {
	if att.Kind == "IMAGE" || att.Kind == "CAMERA_PHOTO" {
		return true
	}
	if att.MimeType != nil && strings.HasPrefix(strings.ToLower(*att.MimeType), "image/") {
		return true
	}
	ext := strings.ToLower(filepath.Ext(localPath))
	switch ext {
	case ".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic":
		return true
	}
	return false
}

func isVideoAttachment(att proto.Attachment, localPath string) bool {
	if att.Kind == "VIDEO" {
		return true
	}
	if att.MimeType != nil && strings.HasPrefix(strings.ToLower(*att.MimeType), "video/") {
		return true
	}
	ext := strings.ToLower(filepath.Ext(localPath))
	switch ext {
	case ".mp4", ".mov", ".m4v", ".webm", ".mkv":
		return true
	}
	return false
}

// DetectFileMimeType sniffs magic bytes first and falls back to extension matching.
func DetectFileMimeType(p string, fallbackName string) string {
	if p != "" {
		if st, sErr := os.Lstat(p); sErr == nil && st.Mode().IsRegular() {
			if f, err := os.Open(p); err == nil {
				var header [512]byte
				n, _ := f.Read(header[:])
				_ = f.Close()
				h := header[:n]
				if len(h) >= 8 && bytes.Equal(h[:8], []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}) {
					return "image/png"
				}
				if len(h) >= 3 && h[0] == 0xFF && h[1] == 0xD8 && h[2] == 0xFF {
					return "image/jpeg"
				}
				if len(h) >= 6 && (bytes.HasPrefix(h, []byte("GIF87a")) || bytes.HasPrefix(h, []byte("GIF89a"))) {
					return "image/gif"
				}
				if len(h) >= 12 && bytes.Equal(h[:4], []byte("RIFF")) && bytes.Equal(h[8:12], []byte("WEBP")) {
					return "image/webp"
				}
				if len(h) >= 5 && bytes.HasPrefix(h, []byte("%PDF-")) {
					return "application/pdf"
				}
				if len(h) >= 12 && bytes.Equal(h[4:8], []byte("ftyp")) {
					brand := string(h[8:12])
					switch brand {
					case "qt  ":
						return "video/quicktime"
					case "heic", "heix", "mif1":
						return "image/heic"
					default:
						return "video/mp4"
					}
				}
				if len(h) >= 4 && bytes.Equal(h[:4], []byte{0x1A, 0x45, 0xDF, 0xA3}) {
					if strings.EqualFold(filepath.Ext(p), ".mkv") || strings.EqualFold(filepath.Ext(fallbackName), ".mkv") {
						return "video/x-matroska"
					}
					return "video/webm"
				}
			}
		}
	}
	ext := strings.ToLower(filepath.Ext(p))
	if ext == "" {
		ext = strings.ToLower(filepath.Ext(fallbackName))
	}
	switch ext {
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".gif":
		return "image/gif"
	case ".webp":
		return "image/webp"
	case ".heic":
		return "image/heic"
	case ".pdf":
		return "application/pdf"
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".mov":
		return "video/quicktime"
	case ".webm":
		return "video/webm"
	case ".mkv":
		return "video/x-matroska"
	case ".md", ".markdown":
		return "text/markdown"
	case ".json":
		return "application/json"
	case ".csv":
		return "text/csv"
	case ".txt", ".log", ".swift", ".kt", ".go", ".py", ".ts", ".js", ".yaml", ".yml", ".xml":
		return "text/plain"
	default:
		return "application/octet-stream"
	}
}

func readFileBase64Bounded(path string, maxBytes int64) (string, string, bool) {
	st, err := os.Lstat(path)
	if err != nil || !st.Mode().IsRegular() || st.Size() <= 0 || st.Size() > maxBytes {
		return "", "", false
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return "", "", false
	}
	return base64.StdEncoding.EncodeToString(b), DetectFileMimeType(path, ""), true
}

func extractVideoKeyframesBase64(ctx context.Context, videoPath string, maxFrames int) []string {
	if maxFrames <= 0 || videoPath == "" {
		return nil
	}
	ffmpegBin := FindBinary("ffmpeg")
	if ffmpegBin == "" {
		return nil
	}
	tmpDir, err := os.MkdirTemp("", "milo_vframes_*")
	if err != nil {
		return nil
	}
	defer os.RemoveAll(tmpDir)

	cctx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	outPat := filepath.Join(tmpDir, "frame_%02d.jpg")
	cmd := exec.CommandContext(cctx, ffmpegBin, "-hide_banner", "-loglevel", "error", "-y", "-i", videoPath, "-vf", "fps=0.5,scale='min(960,iw)':-2", "-frames:v", fmt.Sprintf("%d", maxFrames), "-q:v", "5", outPat)
	_ = cmd.Run()

	matches, _ := filepath.Glob(filepath.Join(tmpDir, "frame_*.jpg"))
	if len(matches) == 0 {
		cmd2 := exec.CommandContext(cctx, ffmpegBin, "-hide_banner", "-loglevel", "error", "-y", "-ss", "0", "-i", videoPath, "-frames:v", "1", "-vf", "scale='min(960,iw)':-2", "-q:v", "5", filepath.Join(tmpDir, "frame_01.jpg"))
		_ = cmd2.Run()
		matches, _ = filepath.Glob(filepath.Join(tmpDir, "frame_*.jpg"))
	}
	sort.Strings(matches)
	var frames []string
	for i, m := range matches {
		if i >= maxFrames {
			break
		}
		if b, rErr := os.ReadFile(m); rErr == nil && len(b) > 0 && len(b) <= 2*1024*1024 {
			frames = append(frames, base64.StdEncoding.EncodeToString(b))
		}
	}
	return frames
}

func formatAttachmentPromptContext(atts []proto.Attachment, uploadsDirs ...string) string {
	if len(atts) == 0 {
		return ""
	}
	var sb strings.Builder
	sb.WriteString("\n\n[Attached Files]")
	for _, a := range atts {
		lp := resolveAttachmentLocalPath(a, uploadsDirs...)
		if lp != "" {
			fmt.Fprintf(&sb, "\n- %s (%s): %s", a.Name, a.Kind, lp)
			mimeT := DetectFileMimeType(lp, a.Name)
			if !isImageAttachment(a, lp) && !isVideoAttachment(a, lp) && mimeT != "application/pdf" {
				if st, err := os.Lstat(lp); err == nil && st.Mode().IsRegular() && st.Size() <= 64*1024 {
					if raw, rErr := os.ReadFile(lp); rErr == nil && !bytes.Contains(raw, []byte{0}) {
						fmt.Fprintf(&sb, "\n```text\n%s\n```", string(raw))
					}
				}
			}
		} else {
			fmt.Fprintf(&sb, "\n- %s (%s)", a.Name, a.Kind)
		}
	}
	return sb.String()
}

// ---------- Built-in Agentic Workspace Tools for HTTP/BYOM Drivers ----------

var (
	staticReadOnlyBuiltInTools = []map[string]any{
		{
			"type": "function",
			"function": map[string]any{
				"name":        "read_file",
				"description": "Read contents of a UTF-8 text file in the workspace.",
				"parameters": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"path":       map[string]any{"type": "string", "description": "Relative or absolute path"},
						"start_line": map[string]any{"type": "integer"},
						"end_line":   map[string]any{"type": "integer"},
					},
					"required": []string{"path"},
				},
			},
		},
		{
			"type": "function",
			"function": map[string]any{
				"name":        "list_files",
				"description": "List files and directories under a directory.",
				"parameters": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"dir":       map[string]any{"type": "string"},
						"max_depth": map[string]any{"type": "integer"},
					},
				},
			},
		},
		{
			"type": "function",
			"function": map[string]any{
				"name":        "search_code",
				"description": "Search regex pattern in workspace text files.",
				"parameters": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"pattern": map[string]any{"type": "string"},
						"dir":     map[string]any{"type": "string"},
					},
					"required": []string{"pattern"},
				},
			},
		},
		{
			"type": "function",
			"function": map[string]any{
				"name":        "web_search",
				"description": "Search the public web for real-time news, docs, or facts and return titled results with URLs.",
				"parameters": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"query":       map[string]any{"type": "string", "description": "Search query keywords"},
						"max_results": map[string]any{"type": "integer", "description": "Max results (default 6, max 10)"},
					},
					"required": []string{"query"},
				},
			},
		},
		{
			"type": "function",
			"function": map[string]any{
				"name":        "web_fetch",
				"description": "Fetch plaintext or readable content from an HTTP/HTTPS URL.",
				"parameters": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"url": map[string]any{"type": "string"},
					},
					"required": []string{"url"},
				},
			},
		},
		{
			"type": "function",
			"function": map[string]any{
				"name":        "send_attachment",
				"description": "Send an image, video, or file from the current workspace or uploads directory directly to the user in chat (visible and downloadable on desktop and mobile).",
				"parameters": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"path":         map[string]any{"type": "string", "description": "Relative or absolute path inside the current workspace or uploads directory."},
						"display_name": map[string]any{"type": "string", "description": "Optional friendly file name shown to the user."},
						"kind":         map[string]any{"type": "string", "description": "Optional kind hint: IMAGE | VIDEO | FILE."},
					},
					"required": []string{"path"},
				},
			},
		},
	}

	staticWriteFileTool = map[string]any{
		"type": "function",
		"function": map[string]any{
			"name":        "write_file",
			"description": "Create or overwrite a file in the workspace.",
			"parameters": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path":    map[string]any{"type": "string"},
					"content": map[string]any{"type": "string"},
				},
				"required": []string{"path", "content"},
			},
		},
	}

	staticRunShellTool = map[string]any{
		"type": "function",
		"function": map[string]any{
			"name":        "run_shell",
			"description": "Run a shell command in the workspace directory and return stdout/stderr.",
			"parameters": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"command": map[string]any{"type": "string"},
				},
				"required": []string{"command"},
			},
		},
	}
)

// builtInToolSpecsPolicy advertises write_file only when allowWrite and run_shell only when allowShell.
// Returns a fresh outer slice backed by pre-allocated read-only tool schema templates.
func builtInToolSpecsPolicy(allowWrite, allowShell bool) []map[string]any {
	extra := 0
	if allowWrite {
		extra++
	}
	if allowShell {
		extra++
	}
	tools := make([]map[string]any, 0, len(staticReadOnlyBuiltInTools)+extra)
	tools = append(tools, staticReadOnlyBuiltInTools...)
	if allowWrite {
		tools = append(tools, staticWriteFileTool)
	}
	if allowShell {
		tools = append(tools, staticRunShellTool)
	}
	return tools
}

func resolveSymlinkAware(path string) (string, error) {
	clean := filepath.Clean(path)
	if resolved, err := filepath.EvalSymlinks(clean); err == nil {
		return resolved, nil
	}
	// Component-wise resolution that also follows dangling symlinks (preventing write_file escapes via dangling symlinks).
	const maxSymlinkHops = 40
	cur := clean
	for hops := 0; hops < maxSymlinkHops; hops++ {
		vol := filepath.VolumeName(cur)
		rest := strings.TrimPrefix(cur, vol)
		isAbs := strings.HasPrefix(rest, string(filepath.Separator))
		parts := strings.Split(strings.TrimPrefix(rest, string(filepath.Separator)), string(filepath.Separator))
		built := vol
		if isAbs {
			built += string(filepath.Separator)
		}
		followed := false
		for i, part := range parts {
			if part == "" || part == "." {
				continue
			}
			next := filepath.Join(built, part)
			fi, err := os.Lstat(next)
			if err != nil {
				for j := i; j < len(parts); j++ {
					if parts[j] != "" && parts[j] != "." {
						built = filepath.Join(built, parts[j])
					}
				}
				return filepath.Clean(built), nil
			}
			if fi.Mode()&os.ModeSymlink != 0 {
				target, rErr := os.Readlink(next)
				if rErr != nil {
					return "", rErr
				}
				if !filepath.IsAbs(target) {
					target = filepath.Join(built, target)
				}
				tailParts := make([]string, 0, len(parts)-i-1)
				for _, tp := range parts[i+1:] {
					if tp != "" && tp != "." {
						tailParts = append(tailParts, tp)
					}
				}
				if len(tailParts) > 0 {
					cur = filepath.Clean(filepath.Join(append([]string{target}, tailParts...)...))
				} else {
					cur = filepath.Clean(target)
				}
				followed = true
				break
			}
			built = next
		}
		if !followed {
			return filepath.Clean(built), nil
		}
	}
	return "", fmt.Errorf("too many symlink levels resolving %s", path)
}

func resolveWorkspaceRoot(workdir string) (baseAbs, baseReal string, err error) {
	base := strings.TrimSpace(workdir)
	if base == "" {
		return "", "", fmt.Errorf("workspace directory is not configured")
	}
	baseAbs, err = filepath.Abs(base)
	if err != nil {
		return "", "", err
	}
	baseReal, err = resolveSymlinkAware(baseAbs)
	if err != nil {
		return "", "", err
	}
	return baseAbs, baseReal, nil
}

func resolveSafeWorkdirPathWithBase(baseAbs, baseReal, rawPath string) (string, error) {
	p := strings.TrimSpace(rawPath)
	if p == "" || p == "." {
		return baseReal, nil
	}
	if !filepath.IsAbs(p) {
		p = filepath.Join(baseAbs, p)
	}
	targetAbs, err := filepath.Abs(p)
	if err != nil {
		return "", err
	}
	targetReal, err := resolveSymlinkAware(targetAbs)
	if err != nil {
		return "", err
	}
	rel, err := filepath.Rel(baseReal, targetReal)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
		return "", fmt.Errorf("path escapes workspace root: %s", rawPath)
	}
	return targetReal, nil
}

func resolveSafeWorkdirPath(workdir, rawPath string) (string, error) {
	baseAbs, baseReal, err := resolveWorkspaceRoot(workdir)
	if err != nil {
		return "", err
	}
	return resolveSafeWorkdirPathWithBase(baseAbs, baseReal, rawPath)
}

func executeBuiltInTool(ctx context.Context, workdir, name, rawArgs string, allowWrite bool, cb StreamCallbacks) (resOut string, stepOut proto.BotProcessStep) {
	return executeBuiltInToolPolicy(ctx, workdir, name, rawArgs, allowWrite, allowWrite, cb)
}

// builtInToolPolicy maps permission modes: FULL_ACCESS may write and run shell; AUTO_EDIT may only
// write files; APPROVAL may write/run shell only after the user approves each call (askApproval);
// everything else is read-only.
func builtInToolPolicy(req TurnRequest) (allowWrite, allowShell, askApproval bool) {
	if req.PlanMode {
		return false, false, false
	}
	switch strings.ToUpper(strings.TrimSpace(req.Permission)) {
	case "FULL_ACCESS":
		return true, true, false
	case "AUTO_EDIT":
		return true, false, false
	case "APPROVAL":
		return true, true, true
	}
	return false, false, false
}

// runBuiltInToolGated executes a built-in tool, first asking the user when askApproval is set and the
// tool mutates state. Without an approval callback such calls are rejected.
func runBuiltInToolGated(ctx context.Context, workdir, name, rawArgs string, allowWrite, allowShell, askApproval bool, cb StreamCallbacks) (string, proto.BotProcessStep) {
	return runBuiltInToolGatedWithUploads(ctx, workdir, "", name, rawArgs, allowWrite, allowShell, askApproval, cb)
}

func runBuiltInToolGatedWithUploads(ctx context.Context, workdir, uploadsDir, name, rawArgs string, allowWrite, allowShell, askApproval bool, cb StreamCallbacks) (string, proto.BotProcessStep) {
	if askApproval && (name == "write_file" || name == "run_shell") {
		var args map[string]any
		_ = json.Unmarshal([]byte(rawArgs), &args)
		detail, title, risk := "", "写入文件", "修改文件"
		if name == "run_shell" {
			title, risk = "执行命令", "执行命令"
			detail, _ = args["command"].(string)
		} else {
			detail, _ = args["path"].(string)
		}
		approved := false
		if cb.OnPermissionRequest != nil {
			approved = cb.OnPermissionRequest(ctx, PermissionRequest{ToolName: name, Title: title, Detail: truncateUTF8WithSuffix(detail, 600, "…"), Risk: risk})
		}
		if !approved {
			msg := "用户拒绝了此操作（或审批超时）"
			if cb.OnPermissionRequest == nil {
				msg = "需审批模式：当前无法弹出审批，已拒绝此操作"
			}
			return "Error: " + msg, proto.BotProcessStep{
				Title:     "已拦截：内置工具 · " + name,
				Command:   truncateUTF8WithSuffix(detail, 220, "…"),
				OutputLog: msg,
				IsWarning: true,
			}
		}
	}
	return executeBuiltInToolPolicyWithUploads(ctx, workdir, uploadsDir, name, rawArgs, allowWrite, allowShell, cb)
}

func executeBuiltInToolPolicy(ctx context.Context, workdir, name, rawArgs string, allowWrite, allowShell bool, cb StreamCallbacks) (resOut string, stepOut proto.BotProcessStep) {
	return executeBuiltInToolPolicyWithUploads(ctx, workdir, "", name, rawArgs, allowWrite, allowShell, cb)
}

func executeBuiltInToolPolicyWithUploads(ctx context.Context, workdir, uploadsDir, name, rawArgs string, allowWrite, allowShell bool, cb StreamCallbacks) (resOut string, stepOut proto.BotProcessStep) {
	t0 := time.Now()
	cmdPreview := truncateUTF8WithSuffix(name+" "+rawArgs, 120, "…")
	defer func() {
		if r := recover(); r != nil {
			errMsg := fmt.Sprintf("tool panic (%s): %v", name, r)
			resOut = "Error: " + errMsg
			stepOut = proto.BotProcessStep{
				Title:         "内置工具 · " + name,
				Command:       cmdPreview,
				DurationLabel: fmt.Sprintf("%dms", time.Since(t0).Milliseconds()),
				OutputLog:     truncateUTF8WithSuffix(errMsg, 220, "…"),
				IsWarning:     true,
			}
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(stepOut)
			}
		}
	}()

	var args map[string]any
	_ = json.Unmarshal([]byte(rawArgs), &args)
	if args == nil {
		args = map[string]any{}
	}
	strArg := func(k string) string {
		if v, ok := args[k].(string); ok {
			return v
		}
		return ""
	}
	intArg := func(k string, def int) int {
		if v, ok := args[k].(float64); ok {
			return int(v)
		}
		return def
	}

	var result string
	var err error

	switch name {
	case "read_file":
		p, pErr := resolveSafeWorkdirPath(workdir, strArg("path"))
		if pErr != nil {
			err = pErr
		} else {
			st, stErr := os.Lstat(p)
			if stErr != nil {
				err = stErr
			} else if st.IsDir() {
				err = fmt.Errorf("cannot read_file on directory: %s", p)
			} else if !st.Mode().IsRegular() {
				err = fmt.Errorf("cannot read_file on non-regular file: %s", p)
			} else if st.Size() > maxReadFileBytes {
				err = fmt.Errorf("file too large (%d bytes > %d byte limit)", st.Size(), maxReadFileBytes)
			} else {
				f, oErr := os.Open(p)
				if oErr != nil {
					err = oErr
				} else {
					data, rErr := io.ReadAll(io.LimitReader(f, maxReadFileBytes+1))
					_ = f.Close()
					if rErr != nil {
						err = rErr
					} else if len(data) > maxReadFileBytes {
						err = fmt.Errorf("file exceeds %d byte limit", maxReadFileBytes)
					} else {
						lines := strings.Split(string(data), "\n")
						start := intArg("start_line", 1) - 1
						if start < 0 {
							start = 0
						}
						end := intArg("end_line", start+250)
						if end < start {
							end = start
						}
						if end > len(lines) {
							end = len(lines)
						}
						if start >= len(lines) || start >= end {
							result = ""
						} else {
							result = strings.Join(lines[start:end], "\n")
						}
						result = truncateUTF8WithSuffix(result, 16000, "\n... (truncated)")
					}
				}
			}
		}

	case "list_files", "list_dir", "list_directory":
		baseAbs, baseReal, rootErr := resolveWorkspaceRoot(workdir)
		if rootErr != nil {
			err = rootErr
			break
		}
		dir, dirErr := resolveSafeWorkdirPathWithBase(baseAbs, baseReal, strArg("dir"))
		if dirErr != nil {
			err = dirErr
			break
		}
		maxDepth := intArg("max_depth", 3)
		var out []string
		baseClean := filepath.Clean(dir)
		_ = filepath.WalkDir(baseClean, func(path string, d os.DirEntry, wErr error) error {
			if wErr != nil {
				return nil
			}
			rel, _ := filepath.Rel(baseClean, path)
			if rel == "." {
				return nil
			}
			// baseClean is already symlink-resolved inside baseReal and WalkDir never follows
			// symlink dirs, so only symlink entries need full symlink-escape resolution.
			if d.Type()&os.ModeSymlink != 0 {
				if _, safeErr := resolveSafeWorkdirPathWithBase(baseAbs, baseReal, path); safeErr != nil {
					if d.IsDir() {
						return filepath.SkipDir
					}
					return nil
				}
			}
			baseName := d.Name()
			if d.IsDir() && (baseName == ".git" || baseName == "node_modules" || baseName == ".build" || baseName == "build") {
				return filepath.SkipDir
			}
			depth := strings.Count(rel, string(filepath.Separator)) + 1
			if depth > maxDepth {
				if d.IsDir() {
					return filepath.SkipDir
				}
				return nil
			}
			suffix := ""
			if d.IsDir() {
				suffix = "/"
			}
			out = append(out, rel+suffix)
			if len(out) >= 200 {
				return io.EOF
			}
			return nil
		})
		result = strings.Join(out, "\n")

	case "search_code":
		pat := strArg("pattern")
		baseAbs, baseReal, rootErr := resolveWorkspaceRoot(workdir)
		if rootErr != nil {
			err = rootErr
			break
		}
		dir, dirErr := resolveSafeWorkdirPathWithBase(baseAbs, baseReal, strArg("dir"))
		if dirErr != nil {
			err = dirErr
			break
		}
		re, rErr := regexp.Compile(pat)
		if rErr != nil {
			err = rErr
		} else {
			var hits []string
			_ = filepath.WalkDir(dir, func(path string, d os.DirEntry, wErr error) error {
				if wErr != nil || d == nil {
					return nil
				}
				if d.IsDir() {
					if d.Name() == ".git" || d.Name() == "node_modules" || d.Name() == ".build" {
						return filepath.SkipDir
					}
					return nil
				}
				// Enforce workspace symlink sandbox without re-evaluating workspace root per file.
				safePath := path
				if d.Type()&os.ModeSymlink != 0 {
					var safeErr error
					safePath, safeErr = resolveSafeWorkdirPathWithBase(baseAbs, baseReal, path)
					if safeErr != nil {
						return nil
					}
				}
				st, sErr := os.Lstat(safePath)
				if sErr != nil || !st.Mode().IsRegular() || st.Size() > 512*1024 {
					return nil
				}
				f, oErr := os.Open(safePath)
				if oErr != nil {
					return nil
				}
				raw, fErr := io.ReadAll(io.LimitReader(f, 512*1024+1))
				_ = f.Close()
				if fErr != nil || len(raw) > 512*1024 || bytes.Contains(raw, []byte{0}) {
					return nil
				}
				rel, _ := filepath.Rel(dir, path)
				for idx, line := range strings.Split(string(raw), "\n") {
					if re.MatchString(line) {
						hits = append(hits, fmt.Sprintf("%s:%d: %s", rel, idx+1, strings.TrimSpace(line)))
						if len(hits) >= 60 {
							return io.EOF
						}
					}
				}
				return nil
			})
			result = strings.Join(hits, "\n")
			if result == "" {
				result = "(no matches)"
			}
		}

	case "write_file":
		if !allowWrite {
			err = fmt.Errorf("read-only mode forbids write_file")
		} else {
			p, pErr := resolveSafeWorkdirPath(workdir, strArg("path"))
			if pErr != nil {
				err = pErr
			} else if mkErr := os.MkdirAll(filepath.Dir(p), 0o755); mkErr != nil {
				err = mkErr
			} else if wErr := os.WriteFile(p, []byte(strArg("content")), 0o644); wErr != nil {
				err = wErr
			} else {
				result = "wrote " + p
			}
		}

	case "run_shell":
		if !allowShell {
			err = fmt.Errorf("run_shell requires FULL_ACCESS permission (current mode only allows reading/editing files)")
		} else if strings.TrimSpace(workdir) == "" {
			err = fmt.Errorf("workspace directory is not configured")
		} else {
			cctx, cancel := context.WithTimeout(ctx, 20*time.Second)
			defer cancel()
			shBin := lookupShell()
			shFlag := "-c"
			if filepath.Base(shBin) == "zsh" || filepath.Base(shBin) == "bash" {
				shFlag = "-lc"
			}
			cmd := exec.CommandContext(cctx, shBin, shFlag, strArg("command"))
			if workdir != "" {
				if st, sErr := os.Stat(workdir); sErr == nil && st.IsDir() {
					cmd.Dir = workdir
				}
			}
			cmd.Env = EnrichedEnv()
			configureProcAttr(&cmd.SysProcAttr)
			cmd.WaitDelay = 2 * time.Second
			cmd.Cancel = func() error {
				terminateProcessGroup(cmd.Process)
				return nil
			}
			out, rErr := cmd.CombinedOutput()
			result = strings.TrimSpace(string(out))
			result = truncateUTF8WithSuffix(result, 12000, "\n... (truncated)")
			if rErr != nil {
				err = fmt.Errorf("%v\n%s", rErr, result)
			}
		}

	case "web_search":
		q := strings.TrimSpace(strArg("query"))
		maxRes := intArg("max_results", 6)
		result, err = WebSearch(ctx, q, maxRes)

	case "web_fetch":
		targetURL := strings.TrimSpace(strArg("url"))
		cctx, cancel := context.WithTimeout(ctx, 12*time.Second)
		defer cancel()
		if _, vErr := validatePublicFetchURL(cctx, targetURL); vErr != nil {
			err = vErr
		} else {
			hReq, rErr := http.NewRequestWithContext(cctx, http.MethodGet, targetURL, nil)
			if rErr != nil {
				err = rErr
			} else {
				hReq.Header.Set("User-Agent", "MiloAgent/2.35")
				resp, dErr := safePublicHTTPClient(12 * time.Second).Do(hReq)
				if dErr != nil {
					err = dErr
				} else {
					raw, _ := io.ReadAll(io.LimitReader(resp.Body, 48*1024))
					resp.Body.Close()
					result = stripHTMLTags(string(raw))
					result = truncateUTF8WithSuffix(result, 12000, "\n... (truncated)")
				}
			}
		}

	case "send_attachment":
		rawPath := strings.TrimSpace(strArg("path"))
		dispName := strings.TrimSpace(strArg("display_name"))
		if dispName == "" {
			dispName = strings.TrimSpace(strArg("displayName"))
		}
		attKind := strings.TrimSpace(strArg("kind"))
		effUploads := strings.TrimSpace(uploadsDir)
		if effUploads == "" {
			if home, hErr := os.UserHomeDir(); hErr == nil {
				effUploads = filepath.Join(home, ".milo", "uploads")
			}
		}
		att, _, pErr := PublishAttachmentFromPath(workdir, effUploads, rawPath, dispName, attKind)
		if pErr != nil {
			err = pErr
		} else {
			if cb.OnAttachment != nil {
				cb.OnAttachment(att)
			}
			dl := ""
			if att.RemotePath != nil {
				dl = *att.RemotePath
			}
			b, _ := json.Marshal(map[string]any{
				"ok":           true,
				"attachment":   att,
				"downloadPath": dl,
				"message":      fmt.Sprintf("已发送附件 %s (%s, %d bytes) 给用户", att.Name, att.Kind, att.SizeBytes),
			})
			result = string(b)
		}

	default:
		err = fmt.Errorf("unknown tool %s", name)
	}

	outLog := result
	isWarn := false
	if err != nil {
		outLog = err.Error()
		isWarn = true
		if result == "" {
			result = "Error: " + err.Error()
		}
	}
	outLog = clipStepOutputLog(outLog)
	step := proto.BotProcessStep{
		Title:         "内置工具 · " + name,
		Command:       cmdPreview,
		DurationLabel: fmt.Sprintf("%dms", time.Since(t0).Milliseconds()),
		OutputLog:     outLog,
		IsWarning:     isWarn,
	}
	if cb.OnProcessStep != nil {
		cb.OnProcessStep(step)
	}
	return result, step
}

var (
	htmlTagRe     = regexp.MustCompile(`(?s)<script.*?</script>|<style.*?</style>|<[^>]+>`)
	ddgResultRe   = regexp.MustCompile(`(?is)<a[^>]+class="[^"]*result__a[^"]*"[^>]+href="([^"]+)"[^>]*>(.*?)</a>`)
	ddgSnippetRe  = regexp.MustCompile(`(?is)<(?:a|div)[^>]+class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div)>`)
	bingBlockRe   = regexp.MustCompile(`(?is)<li[^>]+class="[^"]*b_algo[^"]*"[^>]*>(.*?)</li>`)
	bingTitleRe   = regexp.MustCompile(`(?is)<h2[^>]*>\s*<a[^>]+href="([^"]+)"[^>]*>(.*?)</a>`)
	bingSnippetRe = regexp.MustCompile(`(?is)<p[^>]*>(.*?)</p>`)
)

type webSearchItem struct {
	Title   string
	URL     string
	Snippet string
}

func formatWebSearchItems(items []webSearchItem, maxResults int) string {
	var sb strings.Builder
	count := 0
	seen := make(map[string]bool, len(items))
	for _, it := range items {
		title := strings.TrimSpace(it.Title)
		target := strings.TrimSpace(it.URL)
		if title == "" || target == "" || (!strings.HasPrefix(target, "http://") && !strings.HasPrefix(target, "https://")) {
			continue
		}
		if seen[target] {
			continue
		}
		seen[target] = true
		count++
		fmt.Fprintf(&sb, "%d. %s\n   URL: %s\n", count, title, target)
		if snip := strings.TrimSpace(it.Snippet); snip != "" {
			fmt.Fprintf(&sb, "   摘要: %s\n", truncateUTF8WithSuffix(snip, 260, "…"))
		}
		if count >= maxResults {
			break
		}
	}
	return strings.TrimSpace(sb.String())
}

func parseDuckDuckGoSearchHTML(raw string, maxResults int) []webSearchItem {
	links := ddgResultRe.FindAllStringSubmatch(raw, maxResults*2)
	snippets := ddgSnippetRe.FindAllStringSubmatch(raw, maxResults*2)
	out := make([]webSearchItem, 0, len(links))
	for i, m := range links {
		if len(m) != 3 {
			continue
		}
		target := unwrapDuckDuckGoRedirect(m[1])
		title := stripHTMLTags(m[2])
		if title == "" || target == "" {
			continue
		}
		var snip string
		if i < len(snippets) && len(snippets[i]) == 2 {
			snip = stripHTMLTags(snippets[i][1])
		}
		out = append(out, webSearchItem{Title: title, URL: target, Snippet: snip})
		if len(out) >= maxResults {
			break
		}
	}
	return out
}

func parseBingSearchHTML(raw string, maxResults int) []webSearchItem {
	blocks := bingBlockRe.FindAllStringSubmatch(raw, maxResults*2)
	out := make([]webSearchItem, 0, len(blocks))
	for _, blk := range blocks {
		if len(blk) != 2 {
			continue
		}
		tm := bingTitleRe.FindStringSubmatch(blk[1])
		if len(tm) != 3 {
			continue
		}
		target := html.UnescapeString(strings.TrimSpace(tm[1]))
		title := stripHTMLTags(tm[2])
		if title == "" || (!strings.HasPrefix(target, "http://") && !strings.HasPrefix(target, "https://")) {
			continue
		}
		var snip string
		if sm := bingSnippetRe.FindStringSubmatch(blk[1]); len(sm) == 2 {
			snip = stripHTMLTags(sm[1])
		}
		out = append(out, webSearchItem{Title: title, URL: target, Snippet: snip})
		if len(out) >= maxResults {
			break
		}
	}
	return out
}

func parseHNAlgoliaSearchJSON(raw string, maxResults int) []webSearchItem {
	var resp struct {
		Hits []struct {
			Title     string `json:"title"`
			URL       string `json:"url"`
			ObjectID  string `json:"objectID"`
			Points    int    `json:"points"`
			NumComms  int    `json:"num_comments"`
			CreatedAt string `json:"created_at"`
		} `json:"hits"`
	}
	if json.Unmarshal([]byte(raw), &resp) != nil {
		return nil
	}
	out := make([]webSearchItem, 0, len(resp.Hits))
	for _, h := range resp.Hits {
		title := strings.TrimSpace(h.Title)
		if title == "" {
			continue
		}
		target := strings.TrimSpace(h.URL)
		if target == "" && strings.TrimSpace(h.ObjectID) != "" {
			target = "https://news.ycombinator.com/item?id=" + strings.TrimSpace(h.ObjectID)
		}
		if target == "" {
			continue
		}
		datePart := h.CreatedAt
		if len(datePart) >= 10 {
			datePart = datePart[:10]
		}
		snip := fmt.Sprintf("Hacker News (%s · %d pts · %d comments)", datePart, h.Points, h.NumComms)
		out = append(out, webSearchItem{Title: title, URL: target, Snippet: snip})
		if len(out) >= maxResults {
			break
		}
	}
	return out
}

func stripHTMLTags(raw string) string {
	txt := htmlTagRe.ReplaceAllString(raw, " ")
	txt = html.UnescapeString(txt)
	fields := strings.Fields(txt)
	return strings.Join(fields, " ")
}

// FetchWebRawHTML fetches bounded raw HTML/text from a validated public URL.
func FetchWebRawHTML(ctx context.Context, rawURL string) (string, error) {
	cctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	if _, err := validatePublicFetchURL(cctx, rawURL); err != nil {
		return "", err
	}
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) MiloAgent/2.36")
	resp, err := safePublicHTTPClient(12 * time.Second).Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return "", fmt.Errorf("http %d", resp.StatusCode)
	}
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 192*1024))
	return string(b), nil
}

// FetchWebSnippet fetches public text content from a URL for Deep Research & web_browser plugin.
func FetchWebSnippet(ctx context.Context, rawURL string) (string, error) {
	raw, err := FetchWebRawHTML(ctx, rawURL)
	if err != nil {
		return "", err
	}
	return truncateUTF8WithSuffix(stripHTMLTags(raw), 16000, "\n…"), nil
}

func unwrapDuckDuckGoRedirect(rawHref string) string {
	href := html.UnescapeString(strings.TrimSpace(rawHref))
	if strings.HasPrefix(href, "//") {
		href = "https:" + href
	}
	if u, err := url.Parse(href); err == nil {
		if uddg := u.Query().Get("uddg"); uddg != "" {
			return uddg
		}
	}
	return href
}

// WebSearch performs an SSRF-safe public web search and returns structured titled results with URLs.
// Falls back cleanly across public search endpoints (DuckDuckGo HTML -> Bing HTML -> HN Algolia API)
// when the primary source fails or returns empty results.
func WebSearch(ctx context.Context, query string, maxResults int) (string, error) {
	q := strings.TrimSpace(query)
	if q == "" {
		return "", fmt.Errorf("query is required")
	}
	if maxResults <= 0 {
		maxResults = 6
	}
	if maxResults > 10 {
		maxResults = 10
	}

	var firstErr error
	// 1. Primary: DuckDuckGo HTML
	ddgURL := "https://html.duckduckgo.com/html/?q=" + url.QueryEscape(q)
	if raw, err := FetchWebRawHTML(ctx, ddgURL); err == nil {
		if items := parseDuckDuckGoSearchHTML(raw, maxResults); len(items) > 0 {
			if formatted := formatWebSearchItems(items, maxResults); formatted != "" {
				return formatted, nil
			}
		}
	} else {
		firstErr = err
	}

	// 2. Fallback: Bing public search HTML
	bingURL := "https://www.bing.com/search?q=" + url.QueryEscape(q)
	if raw, err := FetchWebRawHTML(ctx, bingURL); err == nil {
		if items := parseBingSearchHTML(raw, maxResults); len(items) > 0 {
			if formatted := formatWebSearchItems(items, maxResults); formatted != "" {
				return formatted, nil
			}
		}
	} else if firstErr == nil {
		firstErr = err
	}

	// 3. Fallback: Hacker News Algolia public JSON API (high signal for tech/open-source/AI news)
	hnURL := fmt.Sprintf("https://hn.algolia.com/api/v1/search?query=%s&tags=story&hitsPerPage=%d", url.QueryEscape(q), maxResults)
	if raw, err := FetchWebRawHTML(ctx, hnURL); err == nil {
		if items := parseHNAlgoliaSearchJSON(raw, maxResults); len(items) > 0 {
			if formatted := formatWebSearchItems(items, maxResults); formatted != "" {
				return formatted, nil
			}
		}
	} else if firstErr == nil {
		firstErr = err
	}

	if firstErr != nil {
		return "", firstErr
	}
	return "(未找到相关搜索结果)", nil
}

// ---------- Merged Built-in + Custom Tool Specs & Gated Dispatcher ----------

func filterCustomToolsForPolicy(custom []CustomToolSpec, allowWrite, allowShell bool) []CustomToolSpec {
	if len(custom) == 0 {
		return nil
	}
	out := make([]CustomToolSpec, 0, len(custom))
	for _, ct := range custom {
		if strings.TrimSpace(ct.Name) == "" {
			continue
		}
		if ct.RequiresShell && !allowShell {
			continue
		}
		if ct.IsMutating && !allowWrite {
			continue
		}
		out = append(out, ct)
	}
	return out
}

func allOpenAITools(allowWrite, allowShell bool, custom []CustomToolSpec) []map[string]any {
	return allOpenAIToolsWithWorkdir(true, allowWrite, allowShell, custom)
}

func allOpenAIToolsWithWorkdir(hasWorkdir, allowWrite, allowShell bool, custom []CustomToolSpec) []map[string]any {
	var tools []map[string]any
	if hasWorkdir {
		tools = builtInToolSpecsPolicy(allowWrite, allowShell)
	} else {
		for _, spec := range builtInToolSpecsPolicy(false, false) {
			if fn, _ := spec["function"].(map[string]any); fn != nil {
				if n, _ := fn["name"].(string); n == "web_search" || n == "web_fetch" {
					tools = append(tools, spec)
				}
			}
		}
	}
	seen := make(map[string]bool, len(tools))
	for _, t := range tools {
		if fn, _ := t["function"].(map[string]any); fn != nil {
			if n, _ := fn["name"].(string); n != "" {
				seen[n] = true
			}
		}
	}
	for _, ct := range filterCustomToolsForPolicy(custom, allowWrite, allowShell) {
		if seen[ct.Name] {
			continue
		}
		seen[ct.Name] = true
		params := ct.Parameters
		if params == nil {
			params = map[string]any{"type": "object", "properties": map[string]any{}}
		}
		tools = append(tools, map[string]any{
			"type": "function",
			"function": map[string]any{
				"name":        ct.Name,
				"description": ct.Description,
				"parameters":  params,
			},
		})
	}
	return tools
}

func allAnthropicTools(allowWrite, allowShell bool, custom []CustomToolSpec) []map[string]any {
	return allAnthropicToolsWithWorkdir(true, allowWrite, allowShell, custom)
}

func allAnthropicToolsWithWorkdir(hasWorkdir, allowWrite, allowShell bool, custom []CustomToolSpec) []map[string]any {
	oa := allOpenAIToolsWithWorkdir(hasWorkdir, allowWrite, allowShell, custom)
	out := make([]map[string]any, 0, len(oa))
	for _, s := range oa {
		fn, _ := s["function"].(map[string]any)
		if fn == nil {
			continue
		}
		out = append(out, map[string]any{
			"name":         fn["name"],
			"description":  fn["description"],
			"input_schema": fn["parameters"],
		})
	}
	return out
}

func sanitizeSchemaForGemini(v any) any {
	switch tv := v.(type) {
	case map[string]any:
		out := make(map[string]any, len(tv))
		for k, val := range tv {
			if k == "additionalProperties" || k == "$schema" || k == "default" {
				continue
			}
			out[k] = sanitizeSchemaForGemini(val)
		}
		return out
	case []any:
		out := make([]any, len(tv))
		for i := range tv {
			out[i] = sanitizeSchemaForGemini(tv[i])
		}
		return out
	default:
		return v
	}
}

func allGeminiTools(allowWrite, allowShell bool, custom []CustomToolSpec) []map[string]any {
	return allGeminiToolsWithWorkdir(true, allowWrite, allowShell, custom)
}

func allGeminiToolsWithWorkdir(hasWorkdir, allowWrite, allowShell bool, custom []CustomToolSpec) []map[string]any {
	oa := allOpenAIToolsWithWorkdir(hasWorkdir, allowWrite, allowShell, custom)
	decls := make([]map[string]any, 0, len(oa))
	for _, s := range oa {
		fn, _ := s["function"].(map[string]any)
		if fn == nil {
			continue
		}
		decl := map[string]any{
			"name":        fn["name"],
			"description": fn["description"],
		}
		if p := fn["parameters"]; p != nil {
			decl["parameters"] = sanitizeSchemaForGemini(p)
		}
		decls = append(decls, decl)
	}
	if len(decls) == 0 {
		return nil
	}
	return []map[string]any{{"functionDeclarations": decls}}
}

func findCustomToolSpec(custom []CustomToolSpec, name string) (CustomToolSpec, bool) {
	for _, ct := range custom {
		if ct.Name == name {
			return ct, true
		}
	}
	return CustomToolSpec{}, false
}

func executeHTTPDriverTool(
	ctx context.Context,
	req TurnRequest,
	name, rawArgs string,
	allowWrite, allowShell, askApproval bool,
	cb StreamCallbacks,
	repeatTracker map[string]int,
) (string, proto.BotProcessStep) {
	return executeHTTPDriverToolWithID(ctx, req, "", name, rawArgs, allowWrite, allowShell, askApproval, cb, repeatTracker)
}

func executeHTTPDriverToolWithID(
	ctx context.Context,
	req TurnRequest,
	callID, name, rawArgs string,
	allowWrite, allowShell, askApproval bool,
	cb StreamCallbacks,
	repeatTracker map[string]int,
) (string, proto.BotProcessStep) {
	sig := name + "::" + strings.TrimSpace(rawArgs)
	if repeatTracker != nil {
		repeatTracker[sig]++
		if repeatTracker[sig] >= 3 {
			msg := fmt.Sprintf("检测到重复调用 %s（已连续第 %d 次相同参数），请勿循环重试，请直接基于已有信息总结或换一种思路。", name, repeatTracker[sig])
			step := EnrichToolStep(proto.BotProcessStep{
				UID:       callID,
				Title:     "已阻止重复调用 · " + name,
				Command:   truncateUTF8WithSuffix(rawArgs, 120, "…"),
				OutputLog: msg,
				IsWarning: true,
				Status:    "blocked",
				ToolName:  name,
			}, name, json.RawMessage(rawArgs), nil)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(step)
			}
			return "Error: " + msg, step
		}
	}

	startedAt := time.Now()
	emitStart := func() {
		if cb.OnProcessStep == nil || strings.TrimSpace(callID) == "" {
			return
		}
		cmdPreview := extractToolArgsPreview(json.RawMessage(rawArgs), nil)
		startStep := EnrichToolStep(proto.BotProcessStep{
			UID:           callID,
			Title:         "调用工具 · " + name,
			Command:       strings.TrimSpace(name + " " + cmdPreview),
			DurationLabel: "运行中",
			Status:        "running",
			ToolName:      name,
			StartedAtMs:   startedAt.UnixMilli(),
		}, name, json.RawMessage(rawArgs), nil)
		cb.OnProcessStep(startStep)
	}
	finalizeStep := func(step proto.BotProcessStep) proto.BotProcessStep {
		if step.UID == "" {
			step.UID = callID
		}
		if step.StartedAtMs == 0 {
			step.StartedAtMs = startedAt.UnixMilli()
		}
		if step.DurationMs == 0 {
			if ms := time.Since(startedAt).Milliseconds(); ms > 0 {
				step.DurationMs = ms
			}
		}
		return EnrichToolStep(step, name, json.RawMessage(rawArgs), nil)
	}

	if req.ExecuteCustomTool != nil {
		if spec, isCustom := findCustomToolSpec(req.CustomTools, name); isCustom {
			if spec.RequiresShell && !allowShell {
				msg := fmt.Sprintf("%s 需要宿主机命令执行权限（当前权限模式仅允许读/改文件）", name)
				step := finalizeStep(proto.BotProcessStep{Title: "已拦截：" + name, OutputLog: msg, IsWarning: true, Status: "blocked"})
				if cb.OnProcessStep != nil {
					cb.OnProcessStep(step)
				}
				return "Error: " + msg, step
			}
			if spec.IsMutating && !allowWrite {
				msg := fmt.Sprintf("只读模式禁止调用写入工具 %s", name)
				step := finalizeStep(proto.BotProcessStep{Title: "已拦截：" + name, OutputLog: msg, IsWarning: true, Status: "blocked"})
				if cb.OnProcessStep != nil {
					cb.OnProcessStep(step)
				}
				return "Error: " + msg, step
			}
			if askApproval && (spec.IsMutating || spec.RequiresShell) {
				risk := "修改状态"
				if spec.RequiresShell {
					risk = "执行命令"
				}
				approved := false
				if cb.OnPermissionRequest != nil {
					approved = cb.OnPermissionRequest(ctx, PermissionRequest{
						ToolName: name,
						Title:    "调用工具 · " + name,
						Detail:   truncateUTF8WithSuffix(rawArgs, 600, "…"),
						Risk:     risk,
					})
				}
				if !approved {
					msg := "用户拒绝了此操作（或审批超时）"
					if cb.OnPermissionRequest == nil {
						msg = "需审批模式：当前无法弹出审批，已拒绝此操作"
					}
					step := finalizeStep(proto.BotProcessStep{
						Title:     "已拦截：" + name,
						Command:   truncateUTF8WithSuffix(rawArgs, 160, "…"),
						OutputLog: msg,
						IsWarning: true,
						Status:    "blocked",
					})
					if cb.OnProcessStep != nil {
						cb.OnProcessStep(step)
					}
					return "Error: " + msg, step
				}
			}
			emitStart()
			if out, step, handled := req.ExecuteCustomTool(ctx, name, rawArgs); handled {
				step = finalizeStep(step)
				if cb.OnProcessStep != nil && strings.TrimSpace(step.Title) != "" {
					cb.OnProcessStep(step)
				}
				return out, step
			}
		}
	}
	emitStart()
	emittedFinal := false
	wrappedCB := cb
	if cb.OnProcessStep != nil {
		wrappedCB.OnProcessStep = func(st proto.BotProcessStep) {
			emittedFinal = true
			cb.OnProcessStep(finalizeStep(st))
		}
	}
	out, step := runBuiltInToolGatedWithUploads(ctx, req.Workdir, req.UploadsDir, name, rawArgs, allowWrite, allowShell, askApproval, wrappedCB)
	finalStep := finalizeStep(step)
	if !emittedFinal && cb.OnProcessStep != nil {
		cb.OnProcessStep(finalStep)
	}
	return out, finalStep
}

// ---------- OpenAI-Compatible Multi-Turn + Vision + Tool SSE Driver ----------

func recentAttachmentThreshold(msgs []proto.TurnMessage) int {
	withAtt := 0
	for i := len(msgs) - 1; i >= 0; i-- {
		if msgs[i].Role != "assistant" && len(msgs[i].Attachments) > 0 {
			withAtt++
			if withAtt >= 2 {
				return i
			}
		}
	}
	return 0
}

func buildOpenAIMessages(ctx context.Context, req TurnRequest) []any {
	msgs := make([]any, 0, len(req.Messages)+4)
	if strings.TrimSpace(req.SystemPrompt) != "" {
		msgs = append(msgs, map[string]any{"role": "system", "content": req.SystemPrompt})
	}
	if len(req.Messages) > 0 {
		mediaFrom := recentAttachmentThreshold(req.Messages)
		for i, m := range req.Messages {
			role := m.Role
			if role != "assistant" && role != "system" {
				role = "user"
			}
			msgs = append(msgs, buildSingleOpenAIMessage(ctx, role, m.Text, m.Attachments, req.UploadsDir, i >= mediaFrom))
		}
		last := req.Messages[len(req.Messages)-1]
		if strings.TrimSpace(req.Prompt) != "" && ((last.Role != "user" && last.Role != "") || strings.TrimSpace(last.Text) != strings.TrimSpace(req.Prompt)) {
			msgs = append(msgs, buildSingleOpenAIMessage(ctx, "user", req.Prompt, req.Attachments, req.UploadsDir, true))
		}
	} else {
		msgs = append(msgs, buildSingleOpenAIMessage(ctx, "user", req.Prompt, req.Attachments, req.UploadsDir, true))
	}
	return msgs
}

func buildSingleOpenAIMessage(ctx context.Context, role, text string, atts []proto.Attachment, uploadsDir string, includeBinary bool) map[string]any {
	if role == "assistant" {
		return map[string]any{"role": role, "content": text + FormatAssistantAttachmentHistoryContext(atts)}
	}
	var parts []map[string]any
	hasVision := false
	if includeBinary {
		for _, a := range atts {
			lp := resolveAttachmentLocalPath(a, uploadsDir)
			if lp == "" {
				continue
			}
			if isImageAttachment(a, lp) {
				if b64, mimeT, ok := readFileBase64Bounded(lp, 12*1024*1024); ok && strings.HasPrefix(mimeT, "image/") {
					hasVision = true
					parts = append(parts, map[string]any{
						"type": "image_url",
						"image_url": map[string]string{
							"url": "data:" + mimeT + ";base64," + b64,
						},
					})
				}
			} else if isVideoAttachment(a, lp) {
				for _, frameB64 := range extractVideoKeyframesBase64(ctx, lp, 3) {
					hasVision = true
					parts = append(parts, map[string]any{
						"type": "image_url",
						"image_url": map[string]string{
							"url": "data:image/jpeg;base64," + frameB64,
						},
					})
				}
			}
		}
	}
	fullText := text + formatAttachmentPromptContext(atts, uploadsDir)
	if hasVision {
		allParts := append([]map[string]any{{"type": "text", "text": fullText}}, parts...)
		return map[string]any{"role": role, "content": allParts}
	}
	return map[string]any{"role": role, "content": fullText}
}

func hasStreamErrorPayload(raw *json.RawMessage) bool {
	if raw == nil {
		return false
	}
	s := strings.TrimSpace(string(*raw))
	return s != "" && s != "null" && s != "false" && s != `""` && s != "{}" && s != "[]"
}

func isRawJSONStreamErrorLine(line string) bool {
	if !strings.HasPrefix(line, "{") {
		return false
	}
	var env struct {
		Error *json.RawMessage `json:"error"`
		Type  string           `json:"type"`
	}
	if json.Unmarshal([]byte(line), &env) != nil {
		return false
	}
	return hasStreamErrorPayload(env.Error) || env.Type == "error"
}

func runOpenAICompatSSE(ctx context.Context, url, apiKey, model string, req TurnRequest, cb StreamCallbacks, isAnthropic bool) TurnResult {
	if err := validateProviderEndpointURL(url); err != nil {
		return TurnResult{Error: err}
	}
	if isAnthropic {
		return runAnthropicSSE(ctx, url, apiKey, model, req, cb)
	}
	messages := buildOpenAIMessages(ctx, req)
	allowWrite, allowShell, askApproval := builtInToolPolicy(req)
	enableTools := !req.QuickDirect && (req.Workdir != "" || len(req.CustomTools) > 0)

	var allSteps []proto.BotProcessStep
	var allAttachments []proto.Attachment
	origOnAttachment := cb.OnAttachment
	cb.OnAttachment = func(att proto.Attachment) {
		allAttachments = DeduplicateAttachments(allAttachments, att)
		if origOnAttachment != nil {
			origOnAttachment(att)
		}
	}
	var finalFull strings.Builder
	var finalThinking strings.Builder
	maxRounds := 1
	if enableTools {
		maxRounds = 18
	}
	repeatTracker := make(map[string]int)
	var totalIn, totalOut int
	client := newStreamingHTTPClientForURL(url)

	for round := 0; round < maxRounds; round++ {
		bodyMap := map[string]any{
			"model":    model,
			"stream":   true,
			"messages": messages,
		}
		if req.MaxTokens > 0 {
			bodyMap["max_tokens"] = req.MaxTokens
		}
		// Omit tools on final round so the model summarizes executed tool results instead of dropping them.
		if enableTools && round < maxRounds-1 {
			bodyMap["tools"] = allOpenAIToolsWithWorkdir(strings.TrimSpace(req.Workdir) != "", allowWrite, allowShell, req.CustomTools)
		}

		rawBody, _ := json.Marshal(bodyMap)
		httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(rawBody))
		if err != nil {
			return TurnResult{Error: scrubAPIKeyErr(err, apiKey), Steps: allSteps}
		}
		httpReq.Header.Set("Content-Type", "application/json")
		httpReq.Header.Set("Accept", "text/event-stream")
		httpReq.Header.Set("Accept-Encoding", "identity")
		if strings.TrimSpace(apiKey) != "" {
			httpReq.Header.Set("Authorization", "Bearer "+apiKey)
		}

		resp, err := client.Do(httpReq)
		if err != nil {
			return TurnResult{Error: scrubAPIKeyErr(err, apiKey), Steps: allSteps}
		}
		if resp.StatusCode >= 400 {
			b, _ := io.ReadAll(io.LimitReader(resp.Body, 2048))
			resp.Body.Close()
			return TurnResult{Error: scrubAPIKeyErr(fmt.Errorf("http %d: %s", resp.StatusCode, strings.TrimSpace(string(b))), apiKey), Steps: allSteps}
		}
		if cb.OnModelConnected != nil {
			cb.OnModelConnected()
		}

		type pendingToolCall struct {
			id   string
			name strings.Builder
			args strings.Builder
		}
		toolCalls := map[int]*pendingToolCall{}
		nextFallbackKey := 10000
		var roundText strings.Builder

		scanner := bufio.NewScanner(resp.Body)
		scanner.Buffer(make([]byte, 32*1024), 2*1024*1024)
		var streamErr error
		for scanner.Scan() {
			line := strings.TrimSpace(scanner.Text())
			if !strings.HasPrefix(line, "data:") {
				if isRawJSONStreamErrorLine(line) {
					streamErr = fmt.Errorf("provider reported an error during streaming")
					break
				}
				continue
			}
			data := strings.TrimSpace(strings.TrimPrefix(line, "data:"))
			if data == "[DONE]" {
				break
			}
			var chunk struct {
				Error *json.RawMessage `json:"error"`
				Usage *struct {
					PromptTokens     int `json:"prompt_tokens"`
					CompletionTokens int `json:"completion_tokens"`
				} `json:"usage"`
				Choices []struct {
					Delta struct {
						Content          string `json:"content"`
						ReasoningContent string `json:"reasoning_content"`
						Reasoning        string `json:"reasoning"`
						ToolCalls        []struct {
							Index    int    `json:"index"`
							ID       string `json:"id"`
							Function struct {
								Name      string `json:"name"`
								Arguments string `json:"arguments"`
							} `json:"function"`
						} `json:"tool_calls"`
					} `json:"delta"`
				} `json:"choices"`
			}
			if json.Unmarshal([]byte(data), &chunk) != nil {
				continue
			}
			if hasStreamErrorPayload(chunk.Error) {
				streamErr = fmt.Errorf("provider reported an error during streaming")
				break
			}
			if chunk.Usage != nil {
				totalIn += chunk.Usage.PromptTokens
				totalOut += chunk.Usage.CompletionTokens
			}
			if len(chunk.Choices) > 0 {
				d := chunk.Choices[0].Delta
				reasonDelta := d.ReasoningContent
				if reasonDelta == "" {
					reasonDelta = d.Reasoning
				}
				if reasonDelta != "" {
					finalThinking.WriteString(reasonDelta)
					if cb.OnThinkingDelta != nil {
						cb.OnThinkingDelta(reasonDelta)
					}
				}
				if d.Content != "" {
					roundText.WriteString(d.Content)
					finalFull.WriteString(d.Content)
					if cb.OnTextDelta != nil {
						cb.OnTextDelta(d.Content)
					}
				}
				for _, tc := range d.ToolCalls {
					slotKey := tc.Index
					entry := toolCalls[slotKey]
					// Guard against providers reusing index 0 for multiple distinct tool_calls in one turn.
					if entry != nil && tc.ID != "" && entry.id != "" && tc.ID != entry.id {
						slotKey = nextFallbackKey
						nextFallbackKey++
						entry = nil
					}
					if entry == nil {
						entry = &pendingToolCall{}
						toolCalls[slotKey] = entry
					}
					if tc.ID != "" {
						entry.id = tc.ID
					}
					if tc.Function.Name != "" {
						entry.name.WriteString(tc.Function.Name)
					}
					if tc.Function.Arguments != "" {
						entry.args.WriteString(tc.Function.Arguments)
					}
				}
			}
		}
		scanErr := scanner.Err()
		if streamErr != nil {
			scanErr = streamErr
		}
		resp.Body.Close()

		if scanErr != nil {
			return TurnResult{
				FullText:     strings.TrimSpace(finalFull.String()),
				ThinkingText: strings.TrimSpace(finalThinking.String()),
				ProviderUsed: req.Provider,
				ModelUsed:    model,
				Steps:        allSteps,
				InputTokens:  totalIn,
				OutputTokens: totalOut,
				Error:        scrubAPIKeyErr(scanErr, apiKey),
			}
		}
		if ctx.Err() != nil {
			return TurnResult{
				FullText:     strings.TrimSpace(finalFull.String()),
				ThinkingText: strings.TrimSpace(finalThinking.String()),
				ProviderUsed: req.Provider,
				ModelUsed:    model,
				Steps:        allSteps,
				InputTokens:  totalIn,
				OutputTokens: totalOut,
				Error:        ctx.Err(),
			}
		}

		if len(toolCalls) == 0 || !enableTools || round >= maxRounds-1 {
			break
		}

		// Iterate sorted keys so sparse indices (e.g. 0, 2) are never dropped.
		keys := make([]int, 0, len(toolCalls))
		for k := range toolCalls {
			keys = append(keys, k)
		}
		sort.Ints(keys)

		var assistantTCs []map[string]any
		var toolReplies []map[string]any
		for _, idx := range keys {
			tc := toolCalls[idx]
			if tc == nil {
				continue
			}
			tid := tc.id
			if tid == "" {
				tid = fmt.Sprintf("call_%d_%d", round, idx)
			}
			tName := tc.name.String()
			tArgs := tc.args.String()
			assistantTCs = append(assistantTCs, map[string]any{
				"id":   tid,
				"type": "function",
				"function": map[string]any{
					"name":      tName,
					"arguments": tArgs,
				},
			})
			out, step := executeHTTPDriverToolWithID(ctx, req, tid, tName, tArgs, allowWrite, allowShell, askApproval, cb, repeatTracker)
			allSteps = append(allSteps, step)
			toolReplies = append(toolReplies, map[string]any{
				"role":         "tool",
				"tool_call_id": tid,
				"content":      out,
			})
		}
		messages = append(messages, map[string]any{
			"role":       "assistant",
			"content":    roundText.String(),
			"tool_calls": assistantTCs,
		})
		for _, tr := range toolReplies {
			messages = append(messages, tr)
		}
		if roundText.Len() > 0 {
			finalFull.WriteString("\n\n")
			if cb.OnTextDelta != nil {
				cb.OnTextDelta("\n\n")
			}
		}
	}

	return TurnResult{
		FullText:     strings.TrimSpace(finalFull.String()),
		ThinkingText: strings.TrimSpace(finalThinking.String()),
		ProviderUsed: req.Provider,
		ModelUsed:    model,
		Steps:        allSteps,
		Attachments:  allAttachments,
		InputTokens:  totalIn,
		OutputTokens: totalOut,
	}
}

// ---------- Anthropic Messages Multi-Turn + Vision + Tool SSE Driver ----------

func builtInAnthropicToolSpecsPolicy(allowWrite, allowShell bool) []map[string]any {
	oaSpecs := builtInToolSpecsPolicy(allowWrite, allowShell)
	out := make([]map[string]any, 0, len(oaSpecs))
	for _, s := range oaSpecs {
		fn, _ := s["function"].(map[string]any)
		if fn == nil {
			continue
		}
		out = append(out, map[string]any{
			"name":         fn["name"],
			"description":  fn["description"],
			"input_schema": fn["parameters"],
		})
	}
	return out
}

func anthropicContentBlocks(content any) []map[string]any {
	switch c := content.(type) {
	case string:
		if strings.TrimSpace(c) == "" {
			return nil
		}
		return []map[string]any{{"type": "text", "text": c}}
	case []map[string]any:
		out := make([]map[string]any, len(c))
		copy(out, c)
		return out
	default:
		return nil
	}
}

// mergeConsecutiveAnthropicMessages collapses adjacent same-role messages so Anthropic's
// strict alternating user/assistant contract is preserved after interrupted or steered turns.
func mergeConsecutiveAnthropicMessages(in []map[string]any) []map[string]any {
	var out []map[string]any
	for _, m := range in {
		role, _ := m["role"].(string)
		if role == "" {
			role = "user"
		}
		if len(out) == 0 {
			if role != "user" {
				out = append(out, map[string]any{"role": "user", "content": "(continued)"})
			}
			out = append(out, m)
			continue
		}
		prev := out[len(out)-1]
		prevRole, _ := prev["role"].(string)
		if prevRole != role {
			out = append(out, m)
			continue
		}
		prevStr, prevIsStr := prev["content"].(string)
		curStr, curIsStr := m["content"].(string)
		if prevIsStr && curIsStr {
			if prevStr == "" {
				prev["content"] = curStr
			} else if curStr != "" {
				prev["content"] = prevStr + "\n\n" + curStr
			}
			continue
		}
		merged := append(anthropicContentBlocks(prev["content"]), anthropicContentBlocks(m["content"])...)
		if len(merged) == 0 {
			merged = []map[string]any{{"type": "text", "text": ""}}
		}
		prev["content"] = merged
	}
	return out
}

func buildSingleAnthropicMessage(ctx context.Context, role, text string, atts []proto.Attachment, uploadsDir string, includeBinary bool) map[string]any {
	if role == "assistant" {
		return map[string]any{"role": role, "content": text + FormatAssistantAttachmentHistoryContext(atts)}
	}
	var content []map[string]any
	if includeBinary {
		for _, a := range atts {
			lp := resolveAttachmentLocalPath(a, uploadsDir)
			if lp == "" {
				continue
			}
			if isImageAttachment(a, lp) {
				if b64, mimeT, ok := readFileBase64Bounded(lp, 15*1024*1024); ok && (mimeT == "image/jpeg" || mimeT == "image/png" || mimeT == "image/gif" || mimeT == "image/webp") {
					content = append(content, map[string]any{
						"type": "image",
						"source": map[string]any{
							"type":       "base64",
							"media_type": mimeT,
							"data":       b64,
						},
					})
				}
			} else if isVideoAttachment(a, lp) {
				for _, frameB64 := range extractVideoKeyframesBase64(ctx, lp, 3) {
					content = append(content, map[string]any{
						"type": "image",
						"source": map[string]any{
							"type":       "base64",
							"media_type": "image/jpeg",
							"data":       frameB64,
						},
					})
				}
			} else if DetectFileMimeType(lp, a.Name) == "application/pdf" {
				if b64, mimeT, ok := readFileBase64Bounded(lp, 20*1024*1024); ok && mimeT == "application/pdf" {
					content = append(content, map[string]any{
						"type": "document",
						"source": map[string]any{
							"type":       "base64",
							"media_type": "application/pdf",
							"data":       b64,
						},
					})
				}
			}
		}
	}
	fullText := text + formatAttachmentPromptContext(atts, uploadsDir)
	if len(content) == 0 {
		return map[string]any{"role": role, "content": fullText}
	}
	content = append(content, map[string]any{
		"type": "text",
		"text": fullText,
	})
	return map[string]any{"role": role, "content": content}
}

func runAnthropicSSE(ctx context.Context, url, apiKey, model string, req TurnRequest, cb StreamCallbacks) TurnResult {
	var rawMsgs []map[string]any
	if len(req.Messages) > 0 {
		mediaFrom := recentAttachmentThreshold(req.Messages)
		for i, m := range req.Messages {
			role := "user"
			if m.Role == "assistant" {
				role = "assistant"
			}
			rawMsgs = append(rawMsgs, buildSingleAnthropicMessage(ctx, role, m.Text, m.Attachments, req.UploadsDir, i >= mediaFrom))
		}
		last := req.Messages[len(req.Messages)-1]
		if strings.TrimSpace(req.Prompt) != "" && (last.Role == "assistant" || strings.TrimSpace(last.Text) != strings.TrimSpace(req.Prompt)) {
			rawMsgs = append(rawMsgs, buildSingleAnthropicMessage(ctx, "user", req.Prompt, req.Attachments, req.UploadsDir, true))
		}
	} else {
		rawMsgs = append(rawMsgs, buildSingleAnthropicMessage(ctx, "user", req.Prompt, req.Attachments, req.UploadsDir, true))
	}
	msgs := mergeConsecutiveAnthropicMessages(rawMsgs)

	allowWrite, allowShell, askApproval := builtInToolPolicy(req)
	hasWorkdir := strings.TrimSpace(req.Workdir) != ""
	enableTools := !req.QuickDirect && (hasWorkdir || len(req.CustomTools) > 0)
	maxRounds := 1
	if enableTools {
		maxRounds = 18
	}
	repeatTracker := make(map[string]int)
	maxTokens := 8192
	if req.MaxTokens > 0 {
		maxTokens = req.MaxTokens
	}

	var allSteps []proto.BotProcessStep
	var allAttachments []proto.Attachment
	origOnAttachment := cb.OnAttachment
	cb.OnAttachment = func(att proto.Attachment) {
		allAttachments = DeduplicateAttachments(allAttachments, att)
		if origOnAttachment != nil {
			origOnAttachment(att)
		}
	}
	var full strings.Builder
	var thinking strings.Builder
	var totalIn, totalOut int
	client := newStreamingHTTPClientForURL(url)

	for round := 0; round < maxRounds; round++ {
		bodyMap := map[string]any{
			"model":      model,
			"max_tokens": maxTokens,
			"stream":     true,
			"messages":   msgs,
		}
		if strings.TrimSpace(req.SystemPrompt) != "" {
			bodyMap["system"] = req.SystemPrompt
		}
		if enableTools && round < maxRounds-1 {
			bodyMap["tools"] = allAnthropicToolsWithWorkdir(hasWorkdir, allowWrite, allowShell, req.CustomTools)
		}

		rawBody, _ := json.Marshal(bodyMap)
		httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(rawBody))
		if err != nil {
			return TurnResult{Error: scrubAPIKeyErr(err, apiKey), Steps: allSteps}
		}
		httpReq.Header.Set("Content-Type", "application/json")
		httpReq.Header.Set("Accept", "text/event-stream")
		httpReq.Header.Set("Accept-Encoding", "identity")
		httpReq.Header.Set("x-api-key", apiKey)
		httpReq.Header.Set("anthropic-version", "2023-06-01")

		resp, err := client.Do(httpReq)
		if err != nil {
			return TurnResult{Error: scrubAPIKeyErr(err, apiKey), Steps: allSteps}
		}
		if resp.StatusCode >= 400 {
			b, _ := io.ReadAll(io.LimitReader(resp.Body, 2048))
			resp.Body.Close()
			return TurnResult{Error: scrubAPIKeyErr(fmt.Errorf("anthropic http %d: %s", resp.StatusCode, strings.TrimSpace(string(b))), apiKey), Steps: allSteps}
		}
		if cb.OnModelConnected != nil {
			cb.OnModelConnected()
		}

		type anthropicToolUse struct {
			id      string
			name    string
			argsBuf strings.Builder
		}
		toolUses := map[int]*anthropicToolUse{}
		var roundText strings.Builder
		roundIn, roundOut := 0, 0

		scanner := bufio.NewScanner(resp.Body)
		scanner.Buffer(make([]byte, 32*1024), 1024*1024)
		var streamErr error
		for scanner.Scan() {
			line := strings.TrimSpace(scanner.Text())
			if !strings.HasPrefix(line, "data:") {
				if isRawJSONStreamErrorLine(line) {
					streamErr = fmt.Errorf("provider reported an error during streaming")
					break
				}
				continue
			}
			data := strings.TrimSpace(strings.TrimPrefix(line, "data:"))
			if data == "[DONE]" {
				break
			}
			var ev struct {
				Error        *json.RawMessage `json:"error"`
				Type         string           `json:"type"`
				Index        int              `json:"index"`
				ContentBlock *struct {
					Type string `json:"type"`
					ID   string `json:"id"`
					Name string `json:"name"`
				} `json:"content_block"`
				Delta *struct {
					Type        string `json:"type"`
					Text        string `json:"text"`
					Thinking    string `json:"thinking"`
					PartialJSON string `json:"partial_json"`
				} `json:"delta"`
				Usage *struct {
					OutputTokens int `json:"output_tokens"`
				} `json:"usage"`
				Message *struct {
					Usage *struct {
						InputTokens  int `json:"input_tokens"`
						OutputTokens int `json:"output_tokens"`
					} `json:"usage"`
				} `json:"message"`
			}
			if json.Unmarshal([]byte(data), &ev) != nil {
				continue
			}
			if hasStreamErrorPayload(ev.Error) || ev.Type == "error" {
				streamErr = fmt.Errorf("provider reported an error during streaming")
				break
			}
			if ev.Type == "message_stop" {
				break
			}
			if ev.Message != nil && ev.Message.Usage != nil {
				if ev.Message.Usage.InputTokens > roundIn {
					roundIn = ev.Message.Usage.InputTokens
				}
				if ev.Message.Usage.OutputTokens > roundOut {
					roundOut = ev.Message.Usage.OutputTokens
				}
			}
			if ev.Usage != nil && ev.Usage.OutputTokens > roundOut {
				// Anthropic message_delta usage.output_tokens is cumulative for the message.
				roundOut = ev.Usage.OutputTokens
			}
			if ev.Type == "content_block_start" && ev.ContentBlock != nil && ev.ContentBlock.Type == "tool_use" {
				toolUses[ev.Index] = &anthropicToolUse{
					id:   ev.ContentBlock.ID,
					name: ev.ContentBlock.Name,
				}
			}
			if ev.Delta != nil {
				if ev.Delta.Type == "input_json_delta" && ev.Delta.PartialJSON != "" {
					if tu := toolUses[ev.Index]; tu != nil {
						tu.argsBuf.WriteString(ev.Delta.PartialJSON)
					}
				}
				if ev.Delta.Thinking != "" {
					thinking.WriteString(ev.Delta.Thinking)
					if cb.OnThinkingDelta != nil {
						cb.OnThinkingDelta(ev.Delta.Thinking)
					}
				}
				if ev.Delta.Text != "" {
					roundText.WriteString(ev.Delta.Text)
					full.WriteString(ev.Delta.Text)
					if cb.OnTextDelta != nil {
						cb.OnTextDelta(ev.Delta.Text)
					}
				}
			}
		}
		scanErr := scanner.Err()
		if streamErr != nil {
			scanErr = streamErr
		}
		resp.Body.Close()

		totalIn += roundIn
		totalOut += roundOut

		if scanErr != nil {
			return TurnResult{
				FullText:     strings.TrimSpace(full.String()),
				ThinkingText: strings.TrimSpace(thinking.String()),
				ProviderUsed: req.Provider,
				ModelUsed:    model,
				Steps:        allSteps,
				InputTokens:  totalIn,
				OutputTokens: totalOut,
				Error:        scrubAPIKeyErr(scanErr, apiKey),
			}
		}
		if ctx.Err() != nil {
			return TurnResult{
				FullText:     strings.TrimSpace(full.String()),
				ThinkingText: strings.TrimSpace(thinking.String()),
				ProviderUsed: req.Provider,
				ModelUsed:    model,
				Steps:        allSteps,
				InputTokens:  totalIn,
				OutputTokens: totalOut,
				Error:        ctx.Err(),
			}
		}

		if len(toolUses) == 0 || !enableTools || round >= maxRounds-1 {
			break
		}

		idxs := make([]int, 0, len(toolUses))
		for k := range toolUses {
			idxs = append(idxs, k)
		}
		sort.Ints(idxs)

		var assistantBlocks []map[string]any
		if roundText.Len() > 0 {
			assistantBlocks = append(assistantBlocks, map[string]any{"type": "text", "text": roundText.String()})
		}
		var resultBlocks []map[string]any
		for _, idx := range idxs {
			tu := toolUses[idx]
			if tu == nil {
				continue
			}
			tid := tu.id
			if tid == "" {
				tid = fmt.Sprintf("toolu_%d_%d", round, idx)
			}
			argsRaw := strings.TrimSpace(tu.argsBuf.String())
			if argsRaw == "" {
				argsRaw = "{}"
			}
			var parsedInput any
			if json.Unmarshal([]byte(argsRaw), &parsedInput) != nil || parsedInput == nil {
				parsedInput = map[string]any{}
			}
			assistantBlocks = append(assistantBlocks, map[string]any{
				"type":  "tool_use",
				"id":    tid,
				"name":  tu.name,
				"input": parsedInput,
			})
			out, step := executeHTTPDriverToolWithID(ctx, req, tid, tu.name, argsRaw, allowWrite, allowShell, askApproval, cb, repeatTracker)
			allSteps = append(allSteps, step)
			resultBlocks = append(resultBlocks, map[string]any{
				"type":        "tool_result",
				"tool_use_id": tid,
				"content":     out,
			})
		}
		msgs = append(msgs,
			map[string]any{"role": "assistant", "content": assistantBlocks},
			map[string]any{"role": "user", "content": resultBlocks},
		)
		if roundText.Len() > 0 {
			full.WriteString("\n\n")
			if cb.OnTextDelta != nil {
				cb.OnTextDelta("\n\n")
			}
		}
	}

	return TurnResult{
		FullText:     strings.TrimSpace(full.String()),
		ThinkingText: strings.TrimSpace(thinking.String()),
		ProviderUsed: req.Provider,
		ModelUsed:    model,
		Steps:        allSteps,
		Attachments:  allAttachments,
		InputTokens:  totalIn,
		OutputTokens: totalOut,
	}
}

// ---------- Google Gemini v1beta HTTP SSE Driver ----------

func buildSingleGeminiContent(role, text string, atts []proto.Attachment, uploadsDir string, includeBinary bool) map[string]any {
	if role == "model" {
		return map[string]any{
			"role":  role,
			"parts": []map[string]any{{"text": text + FormatAssistantAttachmentHistoryContext(atts)}},
		}
	}
	var parts []map[string]any
	if includeBinary {
		for _, a := range atts {
			lp := resolveAttachmentLocalPath(a, uploadsDir)
			if lp == "" {
				continue
			}
			mimeT := DetectFileMimeType(lp, a.Name)
			if isImageAttachment(a, lp) || isVideoAttachment(a, lp) || mimeT == "application/pdf" {
				if b64, resolvedMime, ok := readFileBase64Bounded(lp, 20*1024*1024); ok {
					if strings.HasPrefix(resolvedMime, "image/") || strings.HasPrefix(resolvedMime, "video/") || resolvedMime == "application/pdf" {
						parts = append(parts, map[string]any{
							"inlineData": map[string]string{
								"mimeType": resolvedMime,
								"data":     b64,
							},
						})
					}
				}
			}
		}
	}
	parts = append(parts, map[string]any{"text": text + formatAttachmentPromptContext(atts, uploadsDir)})
	return map[string]any{"role": role, "parts": parts}
}

func geminiModelSupportsThoughts(slug, effort string) bool {
	eff := strings.ToUpper(strings.TrimSpace(effort))
	if eff == "OFF" || eff == "NONE" {
		return false
	}
	s := strings.ToLower(strings.TrimSpace(slug))
	return strings.HasPrefix(s, "gemini-2.5") ||
		strings.HasPrefix(s, "gemini-3") ||
		strings.HasPrefix(s, "gemini-4") ||
		strings.Contains(s, "thinking")
}

func runGeminiHTTP(ctx context.Context, apiKey, slug string, req TurnRequest, cb StreamCallbacks) TurnResult {
	if slug == "" || strings.HasPrefix(slug, "gemini-4") {
		slug = "gemini-2.5-pro"
	}
	base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("Antigravity").BaseURL), "/")
	if base == "" {
		base = "https://generativelanguage.googleapis.com"
	}
	if err := validateProviderEndpointURL(base); err != nil {
		return TurnResult{Error: err}
	}
	endpoint := fmt.Sprintf("%s/v1beta/models/%s:streamGenerateContent?alt=sse", base, url.PathEscape(slug))

	var contents []map[string]any
	if len(req.Messages) > 0 {
		mediaFrom := recentAttachmentThreshold(req.Messages)
		for i, m := range req.Messages {
			role := "user"
			if m.Role == "assistant" {
				role = "model"
			}
			contents = append(contents, buildSingleGeminiContent(role, m.Text, m.Attachments, req.UploadsDir, i >= mediaFrom))
		}
		last := req.Messages[len(req.Messages)-1]
		if strings.TrimSpace(req.Prompt) != "" && (last.Role == "assistant" || strings.TrimSpace(last.Text) != strings.TrimSpace(req.Prompt)) {
			contents = append(contents, buildSingleGeminiContent("user", req.Prompt, req.Attachments, req.UploadsDir, true))
		}
	} else {
		contents = append(contents, buildSingleGeminiContent("user", req.Prompt, req.Attachments, req.UploadsDir, true))
	}

	allowWrite, allowShell, askApproval := builtInToolPolicy(req)
	hasWorkdir := strings.TrimSpace(req.Workdir) != ""
	enableTools := !req.QuickDirect && (hasWorkdir || len(req.CustomTools) > 0)
	maxRounds := 1
	if enableTools {
		maxRounds = 18
	}
	repeatTracker := make(map[string]int)
	var allSteps []proto.BotProcessStep
	var allAttachments []proto.Attachment
	origOnAttachment := cb.OnAttachment
	cb.OnAttachment = func(att proto.Attachment) {
		allAttachments = DeduplicateAttachments(allAttachments, att)
		if origOnAttachment != nil {
			origOnAttachment(att)
		}
	}
	var full strings.Builder
	var thinking strings.Builder
	var totalIn, totalOut int
	client := newStreamingHTTPClientForURL(endpoint)

	for round := 0; round < maxRounds; round++ {
		bodyMap := map[string]any{"contents": contents}
		if strings.TrimSpace(req.SystemPrompt) != "" {
			bodyMap["systemInstruction"] = map[string]any{
				"parts": []map[string]any{{"text": req.SystemPrompt}},
			}
		}
		genCfg := map[string]any{}
		if req.MaxTokens > 0 {
			genCfg["maxOutputTokens"] = req.MaxTokens
		}
		if geminiModelSupportsThoughts(slug, req.ReasoningEffort) {
			genCfg["thinkingConfig"] = map[string]any{
				"includeThoughts": true,
			}
		}
		if len(genCfg) > 0 {
			bodyMap["generationConfig"] = genCfg
		}
		if enableTools && round < maxRounds-1 {
			if gTools := allGeminiToolsWithWorkdir(hasWorkdir, allowWrite, allowShell, req.CustomTools); len(gTools) > 0 {
				bodyMap["tools"] = gTools
			}
		}

		rawBody, _ := json.Marshal(bodyMap)
		httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(rawBody))
		if err != nil {
			return TurnResult{Error: scrubAPIKeyErr(err, apiKey), Steps: allSteps}
		}
		httpReq.Header.Set("Content-Type", "application/json")
		httpReq.Header.Set("Accept", "text/event-stream")
		httpReq.Header.Set("Accept-Encoding", "identity")
		if strings.TrimSpace(apiKey) != "" {
			httpReq.Header.Set("x-goog-api-key", strings.TrimSpace(apiKey))
		}

		resp, err := client.Do(httpReq)
		if err != nil {
			return TurnResult{Error: scrubAPIKeyErr(err, apiKey), Steps: allSteps}
		}
		if resp.StatusCode >= 400 {
			b, _ := io.ReadAll(io.LimitReader(resp.Body, 2048))
			resp.Body.Close()
			return TurnResult{Error: scrubAPIKeyErr(fmt.Errorf("gemini http %d: %s", resp.StatusCode, strings.TrimSpace(string(b))), apiKey), Steps: allSteps}
		}
		if cb.OnModelConnected != nil {
			cb.OnModelConnected()
		}

		type geminiFnCall struct {
			Name string         `json:"name"`
			Args map[string]any `json:"args"`
		}
		var roundText strings.Builder
		var roundCalls []geminiFnCall
		var roundIn, roundOut int
		scanner := bufio.NewScanner(resp.Body)
		scanner.Buffer(make([]byte, 32*1024), 1024*1024)
		var streamErr error
		for scanner.Scan() {
			line := strings.TrimSpace(scanner.Text())
			if !strings.HasPrefix(line, "data:") {
				if isRawJSONStreamErrorLine(line) {
					streamErr = fmt.Errorf("provider reported an error during streaming")
					break
				}
				continue
			}
			data := strings.TrimSpace(strings.TrimPrefix(line, "data:"))
			if data == "[DONE]" {
				break
			}
			var ev struct {
				Error      *json.RawMessage `json:"error"`
				Candidates []struct {
					Content struct {
						Parts []struct {
							Text         string        `json:"text"`
							Thought      bool          `json:"thought"`
							FunctionCall *geminiFnCall `json:"functionCall"`
							InlineData   *struct {
								MimeType string `json:"mimeType"`
								Data     string `json:"data"`
							} `json:"inlineData"`
						} `json:"parts"`
					} `json:"content"`
				} `json:"candidates"`
				UsageMetadata *struct {
					PromptTokenCount     int `json:"promptTokenCount"`
					CandidatesTokenCount int `json:"candidatesTokenCount"`
					ThoughtsTokenCount   int `json:"thoughtsTokenCount"`
				} `json:"usageMetadata"`
			}
			if json.Unmarshal([]byte(data), &ev) != nil {
				continue
			}
			if hasStreamErrorPayload(ev.Error) {
				streamErr = fmt.Errorf("provider reported an error during streaming")
				break
			}
			if ev.UsageMetadata != nil {
				roundIn = ev.UsageMetadata.PromptTokenCount
				roundOut = ev.UsageMetadata.CandidatesTokenCount
				_ = ev.UsageMetadata.ThoughtsTokenCount
			}
			for _, c := range ev.Candidates {
				for _, p := range c.Content.Parts {
					if p.FunctionCall != nil && strings.TrimSpace(p.FunctionCall.Name) != "" {
						roundCalls = append(roundCalls, *p.FunctionCall)
					}
					if p.InlineData != nil && strings.TrimSpace(p.InlineData.Data) != "" {
						if dec, dErr := base64.StdEncoding.DecodeString(strings.TrimSpace(p.InlineData.Data)); dErr == nil && len(dec) > 0 {
							effUploads := strings.TrimSpace(req.UploadsDir)
							if effUploads == "" {
								if home, hErr := os.UserHomeDir(); hErr == nil {
									effUploads = filepath.Join(home, ".milo", "uploads")
								}
							}
							if att, _, pErr := PublishAttachmentBytes(effUploads, "", p.InlineData.MimeType, "", dec); pErr == nil {
								cb.OnAttachment(att)
							}
						}
					}
					if p.Text == "" {
						continue
					}
					if p.Thought {
						thinking.WriteString(p.Text)
						if cb.OnThinkingDelta != nil {
							cb.OnThinkingDelta(p.Text)
						}
					} else {
						roundText.WriteString(p.Text)
						full.WriteString(p.Text)
						if cb.OnTextDelta != nil {
							cb.OnTextDelta(p.Text)
						}
					}
				}
			}
		}
		scanErr := scanner.Err()
		if streamErr != nil {
			scanErr = streamErr
		}
		resp.Body.Close()
		totalIn += roundIn
		totalOut += roundOut

		if scanErr != nil {
			return TurnResult{
				FullText:     strings.TrimSpace(full.String()),
				ThinkingText: strings.TrimSpace(thinking.String()),
				ProviderUsed: "Antigravity",
				ModelUsed:    slug,
				Steps:        allSteps,
				InputTokens:  totalIn,
				OutputTokens: totalOut,
				Error:        scrubAPIKeyErr(scanErr, apiKey),
			}
		}
		if ctx.Err() != nil {
			return TurnResult{
				FullText:     strings.TrimSpace(full.String()),
				ThinkingText: strings.TrimSpace(thinking.String()),
				ProviderUsed: "Antigravity",
				ModelUsed:    slug,
				Steps:        allSteps,
				InputTokens:  totalIn,
				OutputTokens: totalOut,
				Error:        ctx.Err(),
			}
		}

		if len(roundCalls) == 0 || !enableTools || round >= maxRounds-1 {
			break
		}

		var modelParts []map[string]any
		if roundText.Len() > 0 {
			modelParts = append(modelParts, map[string]any{"text": roundText.String()})
		}
		var responseParts []map[string]any
		for fcIdx, fc := range roundCalls {
			argsMap := fc.Args
			if argsMap == nil {
				argsMap = map[string]any{}
			}
			argsRaw, _ := json.Marshal(argsMap)
			modelParts = append(modelParts, map[string]any{
				"functionCall": map[string]any{
					"name": fc.Name,
					"args": argsMap,
				},
			})
			fcID := fmt.Sprintf("gem_fc_%d_%d", round, fcIdx)
			out, step := executeHTTPDriverToolWithID(ctx, req, fcID, fc.Name, string(argsRaw), allowWrite, allowShell, askApproval, cb, repeatTracker)
			allSteps = append(allSteps, step)
			responseParts = append(responseParts, map[string]any{
				"functionResponse": map[string]any{
					"name": fc.Name,
					"response": map[string]any{
						"result": out,
					},
				},
			})
		}
		contents = append(contents,
			map[string]any{"role": "model", "parts": modelParts},
			map[string]any{"role": "user", "parts": responseParts},
		)
		if roundText.Len() > 0 {
			full.WriteString("\n\n")
			if cb.OnTextDelta != nil {
				cb.OnTextDelta("\n\n")
			}
		}
	}

	return TurnResult{
		FullText:     strings.TrimSpace(full.String()),
		ThinkingText: strings.TrimSpace(thinking.String()),
		ProviderUsed: "Antigravity",
		ModelUsed:    slug,
		Steps:        allSteps,
		Attachments:  allAttachments,
		InputTokens:  totalIn,
		OutputTokens: totalOut,
	}
}

// PingProviderQuick measures real 1-token API TTFT when an API key / local endpoint is available,
// or real CLI readiness latency when only CLI auth is configured.
func PingProviderQuick(ctx context.Context, provider, model string) (latencyMs int64, available bool, detail string) {
	t0 := time.Now()
	cctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()

	switch provider {
	case "Ollama":
		base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("Ollama").BaseURL), "/")
		if base == "" {
			base = "http://127.0.0.1:11434"
		}
		req, reqErr := http.NewRequestWithContext(cctx, http.MethodGet, base+"/api/tags", nil)
		if reqErr != nil {
			return 999, false, "Ollama BaseURL 无效: " + reqErr.Error()
		}
		resp, err := pooledHTTPClient(3*time.Second, base+"/api/tags").Do(req)
		if err != nil || resp.StatusCode >= 400 {
			if resp != nil {
				resp.Body.Close()
			}
			return 999, false, "Ollama offline"
		}
		resp.Body.Close()
		return max64(1, time.Since(t0).Milliseconds()), true, "Ollama 本地可达"

	case "Claude":
		if k := effectiveAPIKey("Claude", "ANTHROPIC_API_KEY"); k != "" {
			base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("Claude").BaseURL), "/")
			if base == "" {
				base = "https://api.anthropic.com"
			}
			res := runAnthropicSSE(cctx, base+"/v1/messages", k, "claude-haiku-4-5", TurnRequest{
				Provider: "Claude", Prompt: "ping", QuickDirect: true, MaxTokens: 16,
			}, StreamCallbacks{})
			if res.Error == nil {
				return max64(1, time.Since(t0).Milliseconds()), true, "Anthropic 1-tok TTFT"
			}
		}
	case "ChatGPT":
		if k := effectiveAPIKey("ChatGPT", "OPENAI_API_KEY"); k != "" {
			base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("ChatGPT").BaseURL), "/")
			if base == "" {
				base = "https://api.openai.com/v1"
			}
			res := runOpenAICompatSSE(cctx, base+"/chat/completions", k, "gpt-4.1-mini", TurnRequest{
				Provider: "ChatGPT", Prompt: "ping", QuickDirect: true, MaxTokens: 16,
			}, StreamCallbacks{}, false)
			if res.Error == nil {
				return max64(1, time.Since(t0).Milliseconds()), true, "OpenAI 1-tok TTFT"
			}
		}
	case "Antigravity":
		if k := effectiveAPIKey("Antigravity", "GEMINI_API_KEY", "GOOGLE_API_KEY"); k != "" {
			res := runGeminiHTTP(cctx, k, "gemini-2.5-flash", TurnRequest{
				Provider: "Antigravity", Prompt: "ping", QuickDirect: true, MaxTokens: 16,
			}, StreamCallbacks{})
			if res.Error == nil {
				return max64(1, time.Since(t0).Milliseconds()), true, "Gemini 1-tok TTFT"
			}
		}
	case "DeepSeek":
		if k := effectiveAPIKey("DeepSeek", "DEEPSEEK_API_KEY"); k != "" {
			base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("DeepSeek").BaseURL), "/")
			if base == "" {
				base = "https://api.deepseek.com"
			}
			res := runOpenAICompatSSE(cctx, base+"/chat/completions", k, "deepseek-chat", TurnRequest{
				Provider: "DeepSeek", Prompt: "ping", QuickDirect: true, MaxTokens: 16,
			}, StreamCallbacks{}, false)
			if res.Error == nil {
				return max64(1, time.Since(t0).Milliseconds()), true, "DeepSeek 1-tok TTFT"
			}
		}
	case "Custom":
		sec := getRuntimeSecret("Custom")
		base := strings.TrimRight(strings.TrimSpace(sec.BaseURL), "/")
		if base == "" {
			return 999, false, "Custom BaseURL 未配置"
		}
		m := strings.TrimSpace(model)
		if m == "" && len(sec.CustomModels) > 0 {
			m = sec.CustomModels[0]
		}
		res := runOpenAICompatSSE(cctx, base+"/chat/completions", sec.APIKey, m, TurnRequest{
			Provider: "Custom", Prompt: "ping", QuickDirect: true, MaxTokens: 16,
		}, StreamCallbacks{}, false)
		if res.Error == nil {
			return max64(1, time.Since(t0).Milliseconds()), true, "Custom 1-tok TTFT"
		}
		return 999, false, res.Error.Error()
	}

	var binName string
	switch provider {
	case "Claude":
		binName = "claude"
	case "ChatGPT":
		binName = "codex"
	case "Antigravity":
		binName = "agy"
		if FindBinary(binName) == "" {
			binName = "gemini"
		}
	case "OpenCode":
		binName = "opencode"
	case "DeepSeek":
		// DeepSeek is API-key-only, never mapped to opencode CLI.
		binName = ""
	}
	bin := FindBinary(binName)
	if bin == "" {
		return 999, false, "未配置"
	}
	cmd := exec.CommandContext(cctx, bin, "--version")
	cmd.Env = EnrichedEnv()
	if err := cmd.Run(); err != nil {
		return 999, false, err.Error()
	}
	return max64(1, time.Since(t0).Milliseconds()), true, "CLI 就绪"
}

func max64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}

// GenerateImageFromProvider produces a real PNG artwork file via OpenAI Images, Gemini Imagen,
// or LLM SVG-to-PNG synthesis when only text CLI models are authenticated.
func GenerateImageFromProvider(ctx context.Context, uploadsDir, prompt, style, ratio, preferredProvider string) (filePath, fileName, providerUsed string, err error) {
	if err = os.MkdirAll(uploadsDir, 0o700); err != nil {
		return "", "", "", err
	}
	ts := time.Now().UnixMilli()
	fileName = fmt.Sprintf("milo_art_%d.png", ts)
	filePath = filepath.Join(uploadsDir, fileName)

	sizeStr := "1024x1024"
	wPx, hPx := 1024, 1024
	switch strings.TrimSpace(ratio) {
	case "16:9 横图", "16:9":
		sizeStr = "1536x1024"
		wPx, hPx = 1280, 720
	case "3:4 竖图", "3:4", "9:16":
		sizeStr = "1024x1536"
		wPx, hPx = 768, 1024
	}
	styledPrompt := fmt.Sprintf("%s. Style: %s. High visual craft, clean composition.", strings.TrimSpace(prompt), style)

	// 1. Try OpenAI Images API if key configured
	if k := effectiveAPIKey("ChatGPT", "OPENAI_API_KEY"); k != "" {
		cctx, cancel := context.WithTimeout(ctx, 45*time.Second)
		defer cancel()
		base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("ChatGPT").BaseURL), "/")
		if base == "" {
			base = "https://api.openai.com/v1"
		}
		body, _ := json.Marshal(map[string]any{
			"model":           "gpt-image-1",
			"prompt":          styledPrompt,
			"size":            sizeStr,
			"response_format": "b64_json",
		})
		if req, reqErr := http.NewRequestWithContext(cctx, http.MethodPost, base+"/images/generations", bytes.NewReader(body)); reqErr == nil {
			req.Header.Set("Content-Type", "application/json")
			req.Header.Set("Authorization", "Bearer "+k)
			if resp, dErr := pooledHTTPClient(45*time.Second, base+"/images/generations").Do(req); dErr == nil {
				defer resp.Body.Close()
				if resp.StatusCode < 400 {
					var out struct {
						Data []struct {
							B64JSON string `json:"b64_json"`
						} `json:"data"`
					}
					if json.NewDecoder(resp.Body).Decode(&out) == nil && len(out.Data) > 0 && out.Data[0].B64JSON != "" {
						if rawPNG, bErr := base64.StdEncoding.DecodeString(out.Data[0].B64JSON); bErr == nil {
							if wErr := os.WriteFile(filePath, rawPNG, 0o600); wErr == nil {
								return filePath, fileName, "OpenAI Image (gpt-image-1)", nil
							}
						}
					}
				}
			}
		}
	}

	// 2. Try Gemini Imagen API if key configured
	if k := effectiveAPIKey("Antigravity", "GEMINI_API_KEY", "GOOGLE_API_KEY"); k != "" {
		cctx, cancel := context.WithTimeout(ctx, 45*time.Second)
		defer cancel()
		base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("Antigravity").BaseURL), "/")
		if base == "" {
			base = "https://generativelanguage.googleapis.com"
		}
		imgURL := base + "/v1beta/models/imagen-3.0-generate-002:predict"
		body, _ := json.Marshal(map[string]any{
			"instances": []map[string]string{{"prompt": styledPrompt}},
			"parameters": map[string]any{
				"sampleCount": 1,
			},
		})
		if req, reqErr := http.NewRequestWithContext(cctx, http.MethodPost, imgURL, bytes.NewReader(body)); reqErr == nil {
			req.Header.Set("Content-Type", "application/json")
			req.Header.Set("x-goog-api-key", k)
			if resp, dErr := pooledHTTPClient(45*time.Second, imgURL).Do(req); dErr == nil {
				defer resp.Body.Close()
				if resp.StatusCode < 400 {
					var out struct {
						Predictions []struct {
							BytesBase64Encoded string `json:"bytesBase64Encoded"`
						} `json:"predictions"`
					}
					if json.NewDecoder(resp.Body).Decode(&out) == nil && len(out.Predictions) > 0 && out.Predictions[0].BytesBase64Encoded != "" {
						if rawPNG, bErr := base64.StdEncoding.DecodeString(out.Predictions[0].BytesBase64Encoded); bErr == nil {
							if wErr := os.WriteFile(filePath, rawPNG, 0o600); wErr == nil {
								return filePath, fileName, "Google Imagen 3", nil
							}
						}
					}
				}
			}
		}
	}

	// 3. Generate detailed SVG artwork via active AI model & rasterize to PNG (only if a local SVG rasterizer exists)
	if strings.TrimSpace(preferredProvider) != "" && strings.ToLower(strings.TrimSpace(preferredProvider)) != "fallback" && hasLocalSVGRasterizer() {
		svgCtx, svgCancel := context.WithTimeout(ctx, 25*time.Second)
		svgPrompt := fmt.Sprintf(
			"Create an artistic standalone SVG (`<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 %d %d\" width=\"%d\" height=\"%d\">...</svg>`) illustrating: %s. Style: %s. Use rich layered shapes, gradients, lighting and geometric detail. Output ONLY the SVG XML.",
			wPx, hPx, wPx, hPx, strings.TrimSpace(prompt), style,
		)
		turnRes := RunTurn(svgCtx, TurnRequest{
			Provider:      preferredProvider,
			Permission:    "READ_ONLY",
			Prompt:        svgPrompt,
			QuickDirect:   true,
			AllowFallback: false,
		}, StreamCallbacks{})
		svgCancel()

		if turnRes.Error == nil {
			txt := turnRes.FullText
			startIdx := strings.Index(txt, "<svg")
			endIdx := strings.LastIndex(txt, "</svg>")
			if startIdx >= 0 && endIdx > startIdx {
				svgXML := txt[startIdx : endIdx+6]
				if isSafeStandaloneSVG(svgXML) {
					svgPath := filepath.Join(uploadsDir, fmt.Sprintf("milo_art_%d.svg", ts))
					if os.WriteFile(svgPath, []byte(svgXML), 0o600) == nil {
						defer os.Remove(svgPath)
						if rasterizeSVGToPNG(ctx, svgPath, filePath, uploadsDir, wPx, hPx) {
							prov := turnRes.ProviderUsed
							if prov == "" {
								prov = "AI Vector Renderer"
							}
							return filePath, fileName, prov + " (SVG→PNG)", nil
						}
					}
				}
			}
		}
	}

	// 4. Deterministic high-craft gradient raster fallback so non-image setups still receive a valid real PNG file
	img := renderFallbackArtPNG(wPx, hPx, prompt, style)
	f, fErr := os.Create(filePath)
	if fErr != nil {
		return "", "", "", fErr
	}
	defer f.Close()
	if err = png.Encode(f, img); err != nil {
		return "", "", "", err
	}
	return filePath, fileName, "Local Raster Synthesizer", nil
}

// isSafeStandaloneSVG rejects XML directives (<!DOCTYPE / <!ENTITY), scripts, foreignObject,
// CSS @import, and external URI references (file:, http:, https:, //) before passing SVG to native tools.
func isSafeStandaloneSVG(rawSVG string) bool {
	trimmed := strings.TrimSpace(rawSVG)
	if len(trimmed) == 0 || len(trimmed) > 512*1024 {
		return false
	}
	lowerRaw := strings.ToLower(trimmed)
	if strings.Contains(lowerRaw, "<!doctype") || strings.Contains(lowerRaw, "<!entity") || strings.Contains(lowerRaw, "@import") {
		return false
	}
	dec := xml.NewDecoder(strings.NewReader(trimmed))
	dec.Strict = true
	sawRoot := false
	for {
		tok, err := dec.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return false
		}
		switch t := tok.(type) {
		case xml.Directive:
			return false
		case xml.ProcInst:
			if strings.Contains(strings.ToLower(t.Target), "stylesheet") {
				return false
			}
		case xml.StartElement:
			tag := strings.ToLower(t.Name.Local)
			if !sawRoot {
				if tag != "svg" {
					return false
				}
				sawRoot = true
			}
			switch tag {
			case "script", "foreignobject", "iframe", "embed", "object", "audio", "video":
				return false
			}
			for _, attr := range t.Attr {
				aName := strings.ToLower(attr.Name.Local)
				aVal := strings.TrimSpace(attr.Value)
				aValLower := strings.ToLower(aVal)
				if strings.HasPrefix(aName, "on") {
					return false
				}
				if aName == "href" || aName == "src" || strings.HasSuffix(aName, ":href") {
					if aVal != "" && !strings.HasPrefix(aVal, "#") && !strings.HasPrefix(aValLower, "data:image/png;base64,") && !strings.HasPrefix(aValLower, "data:image/jpeg;base64,") {
						return false
					}
				}
				if strings.Contains(aValLower, "url(") {
					// Only allow local fragment references url(#gradId)
					for rem := aValLower; ; {
						idx := strings.Index(rem, "url(")
						if idx < 0 {
							break
						}
						inside := strings.TrimLeft(rem[idx+4:], " \t\r\n'\"")
						if !strings.HasPrefix(inside, "#") {
							return false
						}
						rem = rem[idx+4:]
					}
				}
				if strings.Contains(aValLower, "file:") || strings.Contains(aValLower, "javascript:") {
					return false
				}
			}
		}
	}
	return sawRoot
}

func hasLocalSVGRasterizer() bool {
	if runtime.GOOS == "darwin" {
		if _, err := exec.LookPath("qlmanage"); err == nil {
			return true
		}
	}
	for _, bin := range []string{"rsvg-convert", "resvg", "inkscape", "magick", "convert"} {
		if FindBinary(bin) != "" {
			return true
		}
	}
	return false
}

func rasterizeSVGToPNG(ctx context.Context, svgPath, dstPath, workDir string, wPx, hPx int) bool {
	rctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	if runtime.GOOS == "darwin" {
		if qlBin, err := exec.LookPath("qlmanage"); err == nil {
			qCmd := exec.CommandContext(rctx, qlBin, "-t", "-s", fmt.Sprintf("%d", maxInt(wPx, hPx)), "-o", workDir, svgPath)
			if qCmd.Run() == nil {
				qlOut := filepath.Join(workDir, filepath.Base(svgPath)+".png")
				if _, sErr := os.Stat(qlOut); sErr == nil && os.Rename(qlOut, dstPath) == nil {
					return true
				}
			}
		}
	}
	if bin := FindBinary("rsvg-convert"); bin != "" {
		cmd := exec.CommandContext(rctx, bin, "-w", fmt.Sprintf("%d", wPx), "-h", fmt.Sprintf("%d", hPx), "-o", dstPath, svgPath)
		if cmd.Run() == nil && fileSize(dstPath) > 0 {
			return true
		}
	}
	if bin := FindBinary("resvg"); bin != "" {
		cmd := exec.CommandContext(rctx, bin, "-w", fmt.Sprintf("%d", wPx), "-h", fmt.Sprintf("%d", hPx), svgPath, dstPath)
		if cmd.Run() == nil && fileSize(dstPath) > 0 {
			return true
		}
	}
	if bin := FindBinary("inkscape"); bin != "" {
		cmd := exec.CommandContext(rctx, bin, svgPath, "--export-type=png", fmt.Sprintf("--export-width=%d", wPx), fmt.Sprintf("--export-height=%d", hPx), "--export-filename="+dstPath)
		if cmd.Run() == nil && fileSize(dstPath) > 0 {
			return true
		}
	}
	for _, imBin := range []string{"magick", "convert"} {
		if bin := FindBinary(imBin); bin != "" {
			cmd := exec.CommandContext(rctx, bin, "-background", "none", "-resize", fmt.Sprintf("%dx%d", wPx, hPx), svgPath, dstPath)
			if cmd.Run() == nil && fileSize(dstPath) > 0 {
				return true
			}
		}
	}
	return false
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}

func renderFallbackArtPNG(w, h int, prompt, style string) *image.RGBA {
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	var seed uint32 = 2166136261
	for _, b := range []byte(prompt + "|" + style) {
		seed ^= uint32(b)
		seed *= 16777619
	}
	c1 := color.RGBA{R: uint8(30 + seed%80), G: uint8(40 + (seed>>8)%90), B: uint8(80 + (seed>>16)%120), A: 255}
	c2 := color.RGBA{R: uint8(120 + (seed>>4)%110), G: uint8(90 + (seed>>12)%110), B: uint8(130 + (seed>>20)%110), A: 255}
	cx, cy := float64(w)*0.52, float64(h)*0.46
	rad := math.Min(float64(w), float64(h)) * 0.28
	for y := 0; y < h; y++ {
		ty := float64(y) / float64(h)
		for x := 0; x < w; x++ {
			tx := float64(x) / float64(w)
			t := (tx*0.4 + ty*0.6)
			r := float64(c1.R)*(1-t) + float64(c2.R)*t
			g := float64(c1.G)*(1-t) + float64(c2.G)*t
			b := float64(c1.B)*(1-t) + float64(c2.B)*t
			dx, dy := float64(x)-cx, float64(y)-cy
			dist := math.Sqrt(dx*dx + dy*dy)
			glow := math.Exp(-dist / (rad * 1.15))
			r = math.Min(255, r+glow*95)
			g = math.Min(255, g+glow*85)
			b = math.Min(255, b+glow*110)
			if math.Abs(dist-rad) < 3.0 {
				r, g, b = 245, 246, 250
			}
			img.SetRGBA(x, y, color.RGBA{R: uint8(r), G: uint8(g), B: uint8(b), A: 255})
		}
	}
	return img
}
