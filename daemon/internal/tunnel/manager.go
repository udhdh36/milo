package tunnel

import (
	"archive/tar"
	"bufio"
	"compress/gzip"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"
)

// TunnelState describes the active direct tunnel (Cloudflare Quick Tunnel or custom reverse proxy)
// modeled after T3 Code's T3 Connect architecture where client traffic reaches the host directly.
type TunnelState struct {
	Status               string `json:"status"` // stopped | starting | running | error
	Provider             string `json:"provider,omitempty"`
	PublicWSURL          string `json:"publicWsUrl,omitempty"`
	PublicHTTPURL        string `json:"publicHttpUrl,omitempty"`
	CloudflaredInstalled bool   `json:"cloudflaredInstalled"`
	Error                string `json:"error,omitempty"`
}

var tryCloudflareURLRe = regexp.MustCompile(`https://[a-zA-Z0-9-]+\.trycloudflare\.com`)

const maxCloudflaredDownloadBytes = 128 << 20 // 128 MiB safety cap

type Manager struct {
	opMu          sync.Mutex // serializes StartCloudflared / SetCustomURL / Stop lifecycle transitions
	mu            sync.RWMutex
	state         TunnelState
	cancel        context.CancelFunc
	cmd           *exec.Cmd
	procDone      chan struct{}
	onChange      func(TunnelState)
	lookPath      func(string) (string, error)
	findBinary    func() (string, error)
	ensureInstall func(context.Context) (string, error)
	runSeq        uint64
	emitSeq       uint64
	emitMu        sync.Mutex
	appliedSeq    uint64
}

func NewManager(onChange func(TunnelState)) *Manager {
	m := &Manager{
		state: TunnelState{
			Status: "stopped",
		},
		onChange:      onChange,
		lookPath:      exec.LookPath,
		ensureInstall: installCloudflaredBinary,
	}
	m.findBinary = m.findCloudflaredBinary
	if _, err := m.findBinary(); err == nil {
		m.state.CloudflaredInstalled = true
	}
	return m
}

func miloManagedCloudflaredPath() string {
	home, err := os.UserHomeDir()
	if err != nil || strings.TrimSpace(home) == "" {
		return ""
	}
	name := "cloudflared"
	if runtime.GOOS == "windows" {
		name = "cloudflared.exe"
	}
	return filepath.Join(home, ".milo", "bin", name)
}

func isExecutableFile(path string) bool {
	if strings.TrimSpace(path) == "" {
		return false
	}
	fi, err := os.Stat(path)
	if err != nil || fi.IsDir() {
		return false
	}
	if runtime.GOOS == "windows" {
		return true
	}
	return fi.Mode()&0o111 != 0
}

func (m *Manager) findCloudflaredBinary() (string, error) {
	if m.lookPath != nil {
		if p, err := m.lookPath("cloudflared"); err == nil && strings.TrimSpace(p) != "" {
			return p, nil
		}
	}
	candidates := []string{
		miloManagedCloudflaredPath(),
		"/opt/homebrew/bin/cloudflared",
		"/usr/local/bin/cloudflared",
		"/usr/bin/cloudflared",
	}
	for _, c := range candidates {
		if isExecutableFile(c) {
			return c, nil
		}
	}
	return "", errors.New("cloudflared not found")
}

func cloudflaredDownloadURL(goos, goarch string) (downloadURL string, isTgz bool, err error) {
	switch goos {
	case "darwin":
		switch goarch {
		case "arm64":
			return "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-darwin-arm64.tgz", true, nil
		case "amd64":
			return "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-darwin-amd64.tgz", true, nil
		}
	case "linux":
		switch goarch {
		case "arm64":
			return "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-arm64", false, nil
		case "amd64":
			return "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-linux-amd64", false, nil
		}
	}
	return "", false, fmt.Errorf("当前系统（%s/%s）暂不支持自动安装远程组件", goos, goarch)
}

func extractCloudflaredFromTgz(r io.Reader, dstPath string) error {
	gzr, err := gzip.NewReader(r)
	if err != nil {
		return err
	}
	defer gzr.Close()

	tr := tar.NewReader(gzr)
	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			return err
		}
		if hdr.Typeflag != tar.TypeReg {
			continue
		}
		base := filepath.Base(hdr.Name)
		if base != "cloudflared" && base != "cloudflared.exe" {
			continue
		}
		f, err := os.OpenFile(dstPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o755)
		if err != nil {
			return err
		}
		written, copyErr := io.Copy(f, io.LimitReader(tr, maxCloudflaredDownloadBytes+1))
		closeErr := f.Close()
		if copyErr != nil {
			_ = os.Remove(dstPath)
			return copyErr
		}
		if written > maxCloudflaredDownloadBytes {
			_ = os.Remove(dstPath)
			return errors.New("cloudflared binary exceeds maximum allowed size")
		}
		if closeErr != nil {
			_ = os.Remove(dstPath)
			return closeErr
		}
		return os.Chmod(dstPath, 0o755)
	}
	return errors.New("压缩包中未找到 cloudflared 可执行文件")
}

func installCloudflaredBinary(ctx context.Context) (string, error) {
	dst := miloManagedCloudflaredPath()
	if dst == "" {
		return "", errors.New("无法定位用户目录")
	}
	if isExecutableFile(dst) {
		return dst, nil
	}
	dlURL, isTgz, err := cloudflaredDownloadURL(runtime.GOOS, runtime.GOARCH)
	if err != nil {
		return "", err
	}
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		return "", err
	}

	reqCtx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, dlURL, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("User-Agent", "Milo-Daemon/1.0")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("下载返回 HTTP %d", resp.StatusCode)
	}

	tmpPath := fmt.Sprintf("%s.tmp.%d", dst, time.Now().UnixNano())
	defer os.Remove(tmpPath)

	limited := io.LimitReader(resp.Body, maxCloudflaredDownloadBytes+1)
	if isTgz {
		if err := extractCloudflaredFromTgz(limited, tmpPath); err != nil {
			return "", err
		}
	} else {
		f, err := os.OpenFile(tmpPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o755)
		if err != nil {
			return "", err
		}
		written, copyErr := io.Copy(f, limited)
		closeErr := f.Close()
		if copyErr != nil {
			return "", copyErr
		}
		if written > maxCloudflaredDownloadBytes {
			return "", errors.New("cloudflared download exceeds maximum allowed size")
		}
		if closeErr != nil {
			return "", closeErr
		}
		if err := os.Chmod(tmpPath, 0o755); err != nil {
			return "", err
		}
	}
	if err := os.Rename(tmpPath, dst); err != nil {
		return "", err
	}
	return dst, nil
}

func (m *Manager) Status() TunnelState {
	m.mu.RLock()
	defer m.mu.RUnlock()
	return m.state
}

func (m *Manager) emitLocked() {
	m.emitSeq++
	seq := m.emitSeq
	st := m.state
	cb := m.onChange
	if cb != nil {
		go func(seq uint64, st TunnelState) {
			m.emitMu.Lock()
			defer m.emitMu.Unlock()
			if seq < m.appliedSeq {
				return
			}
			m.appliedSeq = seq
			cb(st)
		}(seq, st)
	}
}

// NormalizePublicWSURL converts http(s)/ws(s)/bare-host tunnel endpoints to canonical wss://.../ws and https://... forms.
func NormalizePublicWSURL(raw string) (wsURL string, httpURL string, err error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return "", "", nil
	}
	if !strings.Contains(trimmed, "://") {
		trimmed = "https://" + trimmed
	}
	u, pErr := url.Parse(trimmed)
	if pErr != nil || u.Host == "" {
		return "", "", fmt.Errorf("invalid tunnel url: %q", raw)
	}
	var schemeWS, schemeHTTP string
	switch strings.ToLower(u.Scheme) {
	case "https", "wss":
		schemeWS = "wss"
		schemeHTTP = "https"
	case "http", "ws":
		schemeWS = "ws"
		schemeHTTP = "http"
	default:
		return "", "", fmt.Errorf("unsupported tunnel url scheme %q", u.Scheme)
	}
	baseHTTP := schemeHTTP + "://" + u.Host
	wsPath := u.Path
	if wsPath == "" || wsPath == "/" {
		wsPath = "/ws"
	}
	return schemeWS + "://" + u.Host + wsPath, baseHTTP, nil
}

func isValidQuickTunnelURL(match string) bool {
	u, err := url.Parse(strings.TrimSpace(match))
	if err != nil || u.Host == "" {
		return false
	}
	h := strings.ToLower(u.Hostname())
	if h == "api.trycloudflare.com" || h == "update.trycloudflare.com" {
		return false
	}
	return strings.HasSuffix(h, ".trycloudflare.com")
}

// SetCustomURL configures an externally managed reverse tunnel (e.g. Cloudflare Named Tunnel,
// Caddy, Tailscale Funnel, or SSH remote port forward) as the direct mobile public URL.
func (m *Manager) SetCustomURL(rawURL string) error {
	trimmed := strings.TrimSpace(rawURL)
	if trimmed == "" {
		m.Stop()
		return nil
	}
	wsU, httpU, err := NormalizePublicWSURL(trimmed)
	if err != nil {
		return err
	}

	m.opMu.Lock()
	defer m.opMu.Unlock()

	m.stopProcessOnly()

	m.mu.Lock()
	m.state.Status = "running"
	m.state.Provider = "custom"
	m.state.PublicWSURL = wsU
	m.state.PublicHTTPURL = httpU
	m.state.Error = ""
	m.emitLocked()
	m.mu.Unlock()
	return nil
}

// StartCloudflared launches an outbound Cloudflare Quick Tunnel targeting localPort.
// If cloudflared is not yet installed locally, it automatically downloads the official
// binary into ~/.milo/bin/cloudflared in the background so non-technical users need zero CLI setup.
func (m *Manager) StartCloudflared(ctx context.Context, localPort int) error {
	m.opMu.Lock()
	defer m.opMu.Unlock()

	m.stopProcessOnly()

	if m.findBinary != nil {
		if binPath, err := m.findBinary(); err == nil {
			return m.launchCloudflaredLocked(ctx, binPath, localPort)
		}
	}

	if m.ensureInstall == nil {
		m.mu.Lock()
		m.state.CloudflaredInstalled = false
		m.state.Status = "error"
		m.state.Error = "未安装远程连接组件，请检查网络或配置自定义地址"
		m.emitLocked()
		m.mu.Unlock()
		return errors.New("cloudflared not found")
	}

	tctx, cancel := context.WithCancel(ctx)
	m.mu.Lock()
	m.runSeq++
	seq := m.runSeq
	m.cancel = cancel
	m.state.CloudflaredInstalled = false
	m.state.Status = "starting"
	m.state.Provider = "cloudflared"
	m.state.PublicWSURL = ""
	m.state.PublicHTTPURL = ""
	m.state.Error = ""
	m.emitLocked()
	m.mu.Unlock()

	go m.installAndLaunch(tctx, seq, localPort)
	return nil
}

func (m *Manager) installAndLaunch(ctx context.Context, seq uint64, localPort int) {
	binPath, err := m.ensureInstall(ctx)

	m.opMu.Lock()
	defer m.opMu.Unlock()

	m.mu.RLock()
	stale := m.runSeq != seq || ctx.Err() != nil
	m.mu.RUnlock()
	if stale {
		return
	}

	if err != nil {
		m.mu.Lock()
		if m.runSeq == seq {
			m.cancel = nil
			m.state.CloudflaredInstalled = false
			m.state.Status = "error"
			m.state.Error = "远程组件准备失败，请检查网络后重试"
			m.emitLocked()
		}
		m.mu.Unlock()
		return
	}

	_ = m.launchCloudflaredLocked(ctx, binPath, localPort)
}

func (m *Manager) launchCloudflaredLocked(ctx context.Context, binPath string, localPort int) error {
	tctx, cancel := context.WithCancel(ctx)
	target := fmt.Sprintf("http://127.0.0.1:%d", localPort)
	cmd := exec.CommandContext(tctx, binPath, "tunnel", "--no-autoupdate", "--url", target)
	configureTunnelProcAttr(cmd)

	pr, pw := io.Pipe()
	cmd.Stdout = pw
	cmd.Stderr = pw

	if err := cmd.Start(); err != nil {
		cancel()
		_ = pw.Close()
		_ = pr.Close()
		m.mu.Lock()
		m.state.CloudflaredInstalled = true
		m.state.Status = "error"
		m.state.Error = err.Error()
		m.emitLocked()
		m.mu.Unlock()
		return err
	}

	done := make(chan struct{})
	m.mu.Lock()
	m.runSeq++
	m.cancel = cancel
	m.cmd = cmd
	m.procDone = done
	m.state.CloudflaredInstalled = true
	m.state.Status = "starting"
	m.state.Provider = "cloudflared"
	m.state.PublicWSURL = ""
	m.state.PublicHTTPURL = ""
	m.state.Error = ""
	m.emitLocked()
	m.mu.Unlock()

	go m.watchOutput(tctx, cmd, done, pr, pw)
	return nil
}

func (m *Manager) watchOutput(ctx context.Context, cmd *exec.Cmd, done chan struct{}, pr *io.PipeReader, pw *io.PipeWriter) {
	defer pr.Close()
	go func() {
		_ = cmd.Wait()
		close(done)
		_ = pw.Close()
		m.mu.Lock()
		if m.cmd == cmd {
			m.cmd = nil
			m.cancel = nil
			m.procDone = nil
			if m.state.Provider == "cloudflared" && ctx.Err() == nil && m.state.Status != "stopped" {
				if m.state.PublicWSURL == "" {
					m.state.Status = "error"
					if m.state.Error == "" {
						m.state.Error = "cloudflared exited before publishing tunnel URL"
					}
				} else {
					m.state.Status = "stopped"
					m.state.PublicWSURL = ""
					m.state.PublicHTTPURL = ""
				}
				m.emitLocked()
			}
		}
		m.mu.Unlock()
	}()

	scanner := bufio.NewScanner(pr)
	scanner.Buffer(make([]byte, 4096), 64*1024)
	for scanner.Scan() {
		line := scanner.Text()
		if match := tryCloudflareURLRe.FindString(line); match != "" && isValidQuickTunnelURL(match) {
			wsU, httpU, err := NormalizePublicWSURL(match)
			if err == nil {
				m.mu.Lock()
				if m.cmd == cmd && m.state.PublicWSURL == "" {
					m.state.Status = "running"
					m.state.Provider = "cloudflared"
					m.state.PublicWSURL = wsU
					m.state.PublicHTTPURL = httpU
					m.state.Error = ""
					m.emitLocked()
				}
				m.mu.Unlock()
			}
		}
	}
}

// FeedLineForTest exposes cloudflared log line parsing for unit tests.
func (m *Manager) FeedLineForTest(line string) bool {
	match := tryCloudflareURLRe.FindString(line)
	if match == "" || !isValidQuickTunnelURL(match) {
		return false
	}
	wsU, httpU, err := NormalizePublicWSURL(match)
	if err != nil {
		return false
	}
	m.mu.Lock()
	m.state.Status = "running"
	m.state.Provider = "cloudflared"
	m.state.PublicWSURL = wsU
	m.state.PublicHTTPURL = httpU
	m.state.Error = ""
	m.emitLocked()
	m.mu.Unlock()
	return true
}

func (m *Manager) stopProcessOnly() {
	m.mu.Lock()
	m.runSeq++
	cancel := m.cancel
	cmd := m.cmd
	done := m.procDone
	m.cancel = nil
	m.cmd = nil
	m.procDone = nil
	m.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	if cmd != nil && cmd.Process != nil {
		terminateTunnelProcess(cmd.Process, done)
		if done != nil {
			select {
			case <-done:
			case <-time.After(600 * time.Millisecond):
			}
		}
	}
}

func (m *Manager) Stop() {
	m.opMu.Lock()
	defer m.opMu.Unlock()

	m.stopProcessOnly()
	m.mu.Lock()
	m.state.Status = "stopped"
	m.state.Provider = ""
	m.state.PublicWSURL = ""
	m.state.PublicHTTPURL = ""
	m.state.Error = ""
	m.emitLocked()
	m.mu.Unlock()
}
