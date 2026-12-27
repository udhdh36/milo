package orchestrator

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"hash/crc64"
	"io"
	"math"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/ws"
)

const (
	defaultMobileViewportW  = 390
	defaultMobileViewportH  = 760
	defaultDesktopViewportW = 1280
	defaultDesktopViewportH = 840
	maxPreviewBase64Chars   = 88 * 1024 // ~66 KB raw JPEG cap for instant chat card poster
	binaryBrowserFrameMagic = byte(0xBF)
)

// BrowserTakeoverAttachParams configures a live interactive screencast subscription.
type BrowserTakeoverAttachParams struct {
	SessionID     string `json:"sessionId"`
	URL           string `json:"url,omitempty"`
	Mode          string `json:"mode,omitempty"`          // inline | fullscreen
	ViewportMode  string `json:"viewportMode,omitempty"`  // MOBILE | DESKTOP
	ControlMode   string `json:"controlMode,omitempty"`   // USER | BOT
	Width         int    `json:"width,omitempty"`
	Height        int    `json:"height,omitempty"`
	TransportHint string `json:"transportHint,omitempty"` // lan | fast | wan | low_bw (initial pacing hint)
	BinaryFrames  bool   `json:"binaryFrames,omitempty"`  // client supports 0xBF raw binary frames (WS & Relay)
}

// BrowserTakeoverInputParams represents a user touch/scroll/text/nav action inside the chat browser.
type BrowserTakeoverInputParams struct {
	SessionID  string  `json:"sessionId"`
	Action     string  `json:"action"` // touchStart | touchMove | touchEnd | touchCancel | mouseDown | mouseMove | mouseUp | tap | drag | scroll | text | paste | copySelection | key | navigate | back | forward | reload
	X          float64 `json:"x,omitempty"`
	Y          float64 `json:"y,omitempty"`
	X2         float64 `json:"x2,omitempty"`
	Y2         float64 `json:"y2,omitempty"`
	DeltaX     float64 `json:"deltaX,omitempty"`
	DeltaY     float64 `json:"deltaY,omitempty"`
	DurationMs int     `json:"durationMs,omitempty"`
	Steps      int     `json:"steps,omitempty"`
	Text       string  `json:"text,omitempty"`
	Key        string  `json:"key,omitempty"`
	Repeat     int     `json:"repeat,omitempty"`
	URL        string  `json:"url,omitempty"`
}

// BrowserFillCredentialsParams carries private login fields straight from the E2EE client
// into the browser DOM without ever passing through any LLM, log, or persistent state.
type BrowserFillCredentialsParams struct {
	SessionID  string `json:"sessionId"`
	Username   string `json:"username,omitempty"`
	Password   string `json:"password,omitempty"`
	OTP        string `json:"otp,omitempty"`
	AutoSubmit bool   `json:"autoSubmit,omitempty"`
}

// BrowserTakeoverState summarizes a live takeover tab for RPC responses.
type BrowserTakeoverState struct {
	SessionID         string `json:"sessionId"`
	PageURL           string `json:"pageUrl"`
	PageTitle         string `json:"pageTitle"`
	ViewportMode      string `json:"viewportMode"`
	ControlMode       string `json:"controlMode,omitempty"` // USER | BOT
	ViewportWidth     int    `json:"viewportWidth"`
	ViewportHeight    int    `json:"viewportHeight"`
	FocusedInputKind  string `json:"focusedInputKind,omitempty"`
	FocusedInputLabel string `json:"focusedInputLabel,omitempty"`
	HasPasswordField  bool   `json:"hasPasswordField,omitempty"`
	CanGoBack         bool   `json:"canGoBack,omitempty"`
	CanGoForward      bool   `json:"canGoForward,omitempty"`
	IsLoading         bool   `json:"isLoading,omitempty"`
	FrameBase64       string `json:"frameBase64,omitempty"`
	FrameWidth        int    `json:"frameWidth,omitempty"`
	FrameHeight       int    `json:"frameHeight,omitempty"`
	Seq               uint64 `json:"seq,omitempty"`
	SelectedText      string `json:"selectedText,omitempty"`
}

// cdpConn is a zero-dependency concurrent Chrome DevTools Protocol client built over internal/ws.
type cdpConn struct {
	conn   *ws.Conn
	nextID atomic.Int64

	mu      sync.Mutex
	pending map[int64]chan cdpCallResp
	closed  bool
	done    chan struct{}

	evMu      sync.RWMutex
	onEventFn func(method string, params json.RawMessage)
}

type cdpCallResp struct {
	result json.RawMessage
	err    error
}

type cdpWireMsg struct {
	ID     int64           `json:"id,omitempty"`
	Method string          `json:"method,omitempty"`
	Params json.RawMessage `json:"params,omitempty"`
	Result json.RawMessage `json:"result,omitempty"`
	Error  *struct {
		Code    int    `json:"code"`
		Message string `json:"message"`
	} `json:"error,omitempty"`
}

func dialCDP(wsURL string, timeout time.Duration, onEvent func(method string, params json.RawMessage)) (*cdpConn, error) {
	u, err := url.Parse(strings.TrimSpace(wsURL))
	if err != nil {
		return nil, fmt.Errorf("invalid cdp url: %w", err)
	}
	if !isLoopbackHostname(u.Hostname()) {
		return nil, fmt.Errorf("cdp endpoint must be localhost/127.0.0.1, got %q", u.Hostname())
	}
	c, err := ws.Dial(wsURL, "", nil, timeout)
	if err != nil {
		return nil, err
	}
	cc := &cdpConn{
		conn:      c,
		pending:   make(map[int64]chan cdpCallResp),
		done:      make(chan struct{}),
		onEventFn: onEvent,
	}
	go cc.readLoop()
	return cc, nil
}

func isLoopbackHostname(host string) bool {
	h := strings.ToLower(strings.TrimSpace(strings.Trim(host, "[]")))
	if h == "localhost" || h == "127.0.0.1" || h == "::1" {
		return true
	}
	if ip := net.ParseIP(h); ip != nil && ip.IsLoopback() {
		return true
	}
	return false
}

func (c *cdpConn) SetEventHandler(fn func(method string, params json.RawMessage)) {
	c.evMu.Lock()
	c.onEventFn = fn
	c.evMu.Unlock()
}

func (c *cdpConn) IsClosed() bool {
	select {
	case <-c.done:
		return true
	default:
		return false
	}
}

func (c *cdpConn) Close() error {
	c.mu.Lock()
	if c.closed {
		c.mu.Unlock()
		return nil
	}
	c.closed = true
	for id, ch := range c.pending {
		select {
		case ch <- cdpCallResp{err: errors.New("cdp connection closed")}:
		default:
		}
		delete(c.pending, id)
	}
	close(c.done)
	c.mu.Unlock()
	return c.conn.Close()
}

func (c *cdpConn) readLoop() {
	defer func() { _ = c.Close() }()
	for {
		_, payload, err := c.conn.ReadMessage()
		if err != nil {
			return
		}
		var msg cdpWireMsg
		if json.Unmarshal(payload, &msg) != nil {
			continue
		}
		if msg.ID != 0 {
			c.mu.Lock()
			ch := c.pending[msg.ID]
			delete(c.pending, msg.ID)
			c.mu.Unlock()
			if ch != nil {
				if msg.Error != nil {
					ch <- cdpCallResp{err: fmt.Errorf("cdp %d: %s", msg.Error.Code, msg.Error.Message)}
				} else {
					ch <- cdpCallResp{result: msg.Result}
				}
			}
			continue
		}
		if msg.Method != "" {
			c.evMu.RLock()
			fn := c.onEventFn
			c.evMu.RUnlock()
			if fn != nil {
				fn(msg.Method, msg.Params)
			}
		}
	}
}

func (c *cdpConn) Call(ctx context.Context, method string, params any) (json.RawMessage, error) {
	if c == nil || c.IsClosed() {
		return nil, errors.New("cdp connection closed")
	}
	id := c.nextID.Add(1)
	reqObj := map[string]any{
		"id":     id,
		"method": method,
	}
	if params != nil {
		reqObj["params"] = params
	}
	raw, err := json.Marshal(reqObj)
	if err != nil {
		return nil, err
	}
	ch := make(chan cdpCallResp, 1)
	c.mu.Lock()
	if c.closed {
		c.mu.Unlock()
		return nil, errors.New("cdp connection closed")
	}
	c.pending[id] = ch
	c.mu.Unlock()

	if err := c.conn.WriteText(raw); err != nil {
		c.mu.Lock()
		delete(c.pending, id)
		c.mu.Unlock()
		return nil, err
	}

	select {
	case resp := <-ch:
		return resp.result, resp.err
	case <-ctx.Done():
		c.mu.Lock()
		delete(c.pending, id)
		c.mu.Unlock()
		return nil, ctx.Err()
	case <-c.done:
		return nil, errors.New("cdp connection closed")
	}
}

type inFlightBrowserFrame struct {
	seq    uint64
	sentMs int64
}

type browserStreamSub struct {
	id               string
	mode             string // inline | fullscreen
	sendFn           func([]byte) bool
	sendBinaryFn     func([]byte) bool
	ewmaRttMs        atomic.Int64
	congestedUntilMs atomic.Int64

	flowMu        sync.Mutex
	closed        bool
	highestAckSeq uint64
	inFlight      []inFlightBrowserFrame
	sentRing      [16]inFlightBrowserFrame
	sentIdx       int
	lastSentMs    int64
	lastSentURL   string
	lastSentTitle string
	urlKeyCount   int
	pendingEv     *proto.BrowserFrameEvent
	pendingRaw    []byte
	paceTimer     *time.Timer
}

func (s *browserStreamSub) stop() {
	s.flowMu.Lock()
	s.closed = true
	s.pendingEv = nil
	s.pendingRaw = nil
	if s.paceTimer != nil {
		s.paceTimer.Stop()
		s.paceTimer = nil
	}
	s.flowMu.Unlock()
}

func (s *browserStreamSub) recordSentLocked(seq uint64, nowMs int64) {
	s.inFlight = append(s.inFlight, inFlightBrowserFrame{seq: seq, sentMs: nowMs})
	idx := s.sentIdx & 15
	s.sentRing[idx] = inFlightBrowserFrame{seq: seq, sentMs: nowMs}
	s.sentIdx++
	s.lastSentMs = nowMs
}

func (s *browserStreamSub) rollbackSentLocked(seq uint64) {
	for i := len(s.inFlight) - 1; i >= 0; i-- {
		if s.inFlight[i].seq == seq {
			s.inFlight = append(s.inFlight[:i], s.inFlight[i+1:]...)
			break
		}
	}
}

func (s *browserStreamSub) observeAckLocked(seq uint64, nowMs int64) int64 {
	var sent int64
	for i := 0; i < 16; i++ {
		if s.sentRing[i].seq == seq && s.sentRing[i].sentMs > 0 {
			sent = s.sentRing[i].sentMs
			break
		}
	}
	if seq > s.highestAckSeq {
		s.highestAckSeq = seq
	}
	if len(s.inFlight) > 0 {
		dst := s.inFlight[:0]
		for _, f := range s.inFlight {
			if f.seq > s.highestAckSeq {
				dst = append(dst, f)
			}
		}
		s.inFlight = dst
	}
	if sent <= 0 || nowMs < sent {
		return s.ewmaRttMs.Load()
	}
	sample := nowMs - sent
	if sample > 3000 {
		sample = 3000
	}
	prev := s.ewmaRttMs.Load()
	if prev <= 0 {
		s.ewmaRttMs.Store(sample)
		return sample
	}
	// Detect sudden RTT inflation (queueing / cellular handoff / proxy spike) and back off immediately.
	if sample > prev*2+55 && sample > 135 {
		s.congestedUntilMs.Store(nowMs + 1600)
	}
	var next int64
	if sample > prev*2 {
		// Fast-up EWMA so congestion is reflected within 1-2 frames instead of 8 frames.
		next = (prev + sample) / 2
	} else {
		next = (prev*3 + sample) / 4
	}
	if next < 1 {
		next = 1
	}
	s.ewmaRttMs.Store(next)
	return next
}

// windowBudgetLocked computes the exact unacknowledged frame cap and minimum inter-frame spacing:
// - High-RTT (>=175ms) or congested links: strictly 1 frame in flight (zero TCP bufferbloat; next frame launches on ACK).
// - WAN / Relay (85..174ms): 2 frames paced by max(16ms, rtt/3) (~25-35fps smoothness over cross-region WAN/Relay).
// - Tailscale / 5G / Wi-Fi (28..84ms): 3 frames paced by 10ms (~48-60fps with <50KB total in flight).
// - LAN / USB / Direct Fast (<28ms): 4 unpaced frames in flight for locked 60fps fluidity.
func (s *browserStreamSub) windowBudgetLocked(nowMs int64) (budget int, minPaceMs int64) {
	rtt := s.ewmaRttMs.Load()
	if nowMs < s.congestedUntilMs.Load() || rtt >= 175 {
		return 1, 0
	}
	if rtt >= 85 {
		pace := rtt / 3
		if pace < 16 {
			pace = 16
		}
		return 2, pace
	}
	if rtt >= 28 {
		return 3, 10
	}
	return 4, 0
}

func staleRecoverWindowMs(rttMs int64) int64 {
	w := rttMs*3 + 380
	if w < 850 {
		w = 850
	}
	if w > 2500 {
		w = 2500
	}
	return w
}

var (
	browserFrameCRC64Table = crc64.MakeTable(crc64.ECMA)
	globalBrowserFrameSeq  atomic.Uint64
)

// packBinaryBrowserFrame builds a zero-double-Base64 binary payload:
// [0xBF magic (1B)][metaLen uint32 BE (4B)][compact meta JSON][raw JPEG bytes].
func packBinaryBrowserFrame(ev *proto.BrowserFrameEvent, jpegBytes []byte) []byte {
	return packBinaryBrowserFrameCompact(ev, jpegBytes, false)
}

func packBinaryBrowserFrameCompact(ev *proto.BrowserFrameEvent, jpegBytes []byte, omitStaticNavStrings bool) []byte {
	if ev == nil || len(jpegBytes) == 0 {
		return nil
	}
	metaOnly := *ev
	metaOnly.Data = ""
	if omitStaticNavStrings {
		metaOnly.PageURL = ""
		metaOnly.PageTitle = ""
	}
	metaJSON, err := json.Marshal(&metaOnly)
	if err != nil {
		return nil
	}
	out := make([]byte, 5+len(metaJSON)+len(jpegBytes))
	out[0] = binaryBrowserFrameMagic
	binary.BigEndian.PutUint32(out[1:5], uint32(len(metaJSON)))
	copy(out[5:5+len(metaJSON)], metaJSON)
	copy(out[5+len(metaJSON):], jpegBytes)
	return out
}

type liveBrowserTab struct {
	sessionID        string
	targetID         string
	hostMgr          *browserHostManager
	cdp              *cdpConn
	x11Mode          bool
	x11Host          *x11DisplayHost
	x11WindowID      string
	x11Stream        *x11MJPEGStream
	x11PopupCDP      *cdpConn
	x11PopupTargetID string
	scrollRemX       float64
	scrollRemY       float64

	mu                sync.Mutex
	opMu              sync.Mutex // serializes navigation/action steps cleanly
	touchMu           sync.Mutex // ultra-fast lock exclusively for live touchStart/touchMove/touchEnd
	screencastMu      sync.Mutex // serializes Page.startScreencast/stopScreencast without holding mu
	mainFrameID       string
	frameContexts     map[int64]string // default executionContextId -> frameId for cross-origin iframes
	viewportMode      string           // MOBILE | DESKTOP
	controlMode       string           // USER | BOT
	viewportW         int
	viewportH         int
	cssOffsetX        float64
	cssOffsetY        float64
	cssVisualW        float64
	cssVisualH        float64
	currentURL        string
	currentTitle      string
	canGoBack         bool
	canGoForward      bool
	isLoading         bool
	focusedInputKind  string
	focusedInputLabel string
	hasPasswordField  bool
	latestFrame       *proto.BrowserFrameEvent
	latestRawJPEG     []byte
	screencastOn      bool
	screencastMode    string
	qualityTier       string // "lan" | "fast" | "wan" | "low_bw"
	lastTierSwitchMs  int64
	lastSentCRC       uint64
	lastSentB64Len    int
	lastSentMetaKey   string
	lastDedupPassMs   int64
	lastUsedAt        time.Time

	touchActive  bool
	touchStartX  float64
	touchStartY  float64
	touchMaxDist float64

	lastFramePubMs    atomic.Int64
	metaRefreshing    atomic.Bool
	metaRefreshQueued atomic.Bool
	navGen            atomic.Uint64
	settleMu          sync.Mutex
	settleTimer       *time.Timer

	subMu       sync.RWMutex
	subscribers map[string]*browserStreamSub
	frameSeq    atomic.Uint64
	eventCh     chan cdpRawEvent
	stopEvCh    chan struct{}
	stopOnce    sync.Once
}

type cdpRawEvent struct {
	method string
	params json.RawMessage
}

type inflightTabCreate struct {
	done chan struct{}
	tab  *liveBrowserTab
	err  error
}

type browserHostManager struct {
	profileDir           string
	allowLoopbackForTest bool

	mu             sync.Mutex
	cmd            *exec.Cmd
	cmdCancel      context.CancelFunc
	cmdExited      *atomic.Bool
	httpBase         string // e.g. http://127.0.0.1:41234
	externalMode     bool
	x11Mode          bool
	x11Host          *x11DisplayHost
	chromeBin        string
	effectiveProfile string
	nativeChromeVer  string
	browserWS        string
	tabs           map[string]*liveBrowserTab
	inflightTabs   map[string]*inflightTabCreate
	claimedTargets map[string]bool
	stopped        bool
	httpClient     *http.Client
}

func newBrowserHostManager(profileDir string) *browserHostManager {
	return &browserHostManager{
		profileDir:     profileDir,
		tabs:           make(map[string]*liveBrowserTab),
		inflightTabs:   make(map[string]*inflightTabCreate),
		claimedTargets: make(map[string]bool),
		httpClient:     &http.Client{Timeout: 4 * time.Second},
	}
}

func (m *browserHostManager) Stop() {
	m.mu.Lock()
	m.stopped = true
	tabs := make([]*liveBrowserTab, 0, len(m.tabs))
	for _, t := range m.tabs {
		tabs = append(tabs, t)
	}
	m.tabs = make(map[string]*liveBrowserTab)
	cmd := m.cmd
	cmdCancel := m.cmdCancel
	cmdExited := m.cmdExited
	browserWS := m.browserWS
	external := m.externalMode
	x11Host := m.x11Host
	m.cmd = nil
	m.cmdCancel = nil
	m.cmdExited = nil
	m.httpBase = ""
	m.browserWS = ""
	m.x11Mode = false
	m.x11Host = nil
	m.mu.Unlock()

	// Ask Chromium to close gracefully via CDP Browser.close so SQLite Cookies & LocalStorage flush to disk!
	if !external && cmd != nil && browserWS != "" {
		if bc, err := dialCDP(browserWS, 800*time.Millisecond, nil); err == nil {
			cctx, cancel := context.WithTimeout(context.Background(), 900*time.Millisecond)
			_, _ = bc.Call(cctx, "Browser.close", nil)
			cancel()
			_ = bc.Close()
		}
	}

	for _, t := range tabs {
		t.close()
	}

	if !external && cmd != nil && cmd.Process != nil {
		// Give Chromium up to 1.5s to flush profile SQLite WAL and exit cleanly before force-killing.
		if cmdExited != nil {
			deadline := time.Now().Add(1500 * time.Millisecond)
			for !cmdExited.Load() && time.Now().Before(deadline) {
				time.Sleep(25 * time.Millisecond)
			}
		}
		// Always sweep the entire process group (-pid) so GPU/Renderer helper children never leak.
		terminateExecProcessGroup(cmd.Process)
	}
	if cmdCancel != nil {
		cmdCancel()
	}
	if x11Host != nil {
		x11Host.stop()
	}
}

func (m *browserHostManager) DetachClientEverywhere(clientID string) {
	if clientID == "" {
		return
	}
	m.mu.Lock()
	tabs := make([]*liveBrowserTab, 0, len(m.tabs))
	for _, t := range m.tabs {
		tabs = append(tabs, t)
	}
	m.mu.Unlock()
	for _, t := range tabs {
		t.detachSubscriber(clientID)
	}
}

func (m *browserHostManager) isAliveLocked() bool {
	if m.httpBase == "" {
		return false
	}
	if m.x11Mode && (m.x11Host == nil || !m.x11Host.isAlive()) {
		return false
	}
	if !m.externalMode && m.cmdExited != nil && m.cmdExited.Load() {
		return false
	}
	ctx, cancel := context.WithTimeout(context.Background(), 700*time.Millisecond)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, m.httpBase+"/json/version", nil)
	if err != nil {
		return false
	}
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return false
	}
	var ver struct {
		Browser string `json:"Browser"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&ver)
	_ = resp.Body.Close()
	if ver.Browser != "" && m.nativeChromeVer == "" {
		if idx := strings.Index(ver.Browser, "/"); idx >= 0 {
			m.nativeChromeVer = strings.TrimSpace(ver.Browser[idx+1:])
		}
	}
	return resp.StatusCode == http.StatusOK
}

// ensureBrowserLocked starts or attaches to a persistent local Chrome/Chromium instance with a durable profile.
func (m *browserHostManager) ensureBrowserLocked(ctx context.Context) error {
	if m.stopped {
		return errors.New("browser manager stopped")
	}
	if m.isAliveLocked() {
		return nil
	}
	// Cleanup any dead previous child before restarting.
	if m.cmd != nil && m.cmd.Process != nil {
		terminateExecProcessGroup(m.cmd.Process)
		m.cmd = nil
	}
	if m.cmdCancel != nil {
		m.cmdCancel()
		m.cmdCancel = nil
	}
	m.httpBase = ""
	m.browserWS = ""
	m.externalMode = false

	// Optional: allow attaching to a user's existing localhost Chrome (e.g. MILO_BROWSER_CDP_URL=http://127.0.0.1:9222).
	if ext := strings.TrimSpace(os.Getenv("MILO_BROWSER_CDP_URL")); ext != "" {
		if u, uErr := url.Parse(ext); uErr == nil && (u.Scheme == "http" || u.Scheme == "https") && isLoopbackHostname(u.Hostname()) {
			cand := strings.TrimRight(ext, "/")
			probeCtx, cancel := context.WithTimeout(ctx, 1200*time.Millisecond)
			req, _ := http.NewRequestWithContext(probeCtx, http.MethodGet, cand+"/json/version", nil)
			resp, rErr := m.httpClient.Do(req)
			cancel()
			if rErr == nil {
				var ver struct {
					WebSocketDebuggerURL string `json:"webSocketDebuggerUrl"`
				}
				_ = json.NewDecoder(resp.Body).Decode(&ver)
				_ = resp.Body.Close()
				if resp.StatusCode == http.StatusOK && ver.WebSocketDebuggerURL != "" {
					m.httpBase = cand
					m.browserWS = ver.WebSocketDebuggerURL
					m.externalMode = true
					return nil
				}
			}
		}
	}

	chromeBin := findLocalChromeBinary()
	if chromeBin == "" {
		return errors.New("未找到本机 Chrome/Chromium 浏览器，请在宿主机安装 google-chrome 或 chromium")
	}
	effectiveProfileDir := resolveEffectiveChromeProfileDir(chromeBin, m.profileDir)
	if effectiveProfileDir == "" {
		return errors.New("browser profile directory is empty")
	}
	if err := os.MkdirAll(effectiveProfileDir, 0o700); err != nil {
		return fmt.Errorf("create browser profile dir: %w", err)
	}

	forceNoSandbox := runtime.GOOS == "linux" && os.Geteuid() == 0
	if canUseLinuxX11GraphicalBrowser(m.allowLoopbackForTest) {
		xErr := m.launchX11GraphicalChromeProcessLocked(ctx, chromeBin, effectiveProfileDir, forceNoSandbox)
		if xErr != nil && !forceNoSandbox && ctx.Err() == nil {
			xErr = m.launchX11GraphicalChromeProcessLocked(ctx, chromeBin, effectiveProfileDir, true)
		}
		if xErr == nil {
			m.x11Mode = true
			_ = m.isAliveLocked()
			return nil
		}
		if m.x11Host != nil {
			m.x11Host.stop()
			m.x11Host = nil
		}
	}
	m.x11Mode = false
	if err := m.launchHeadlessChromeProcessLocked(ctx, chromeBin, effectiveProfileDir, forceNoSandbox); err != nil {
		// Ubuntu 23.10/24.04+ AppArmor unprivileged userns restriction or container environments can cause
		// sandboxed Chromium to exit immediately; automatically retry once with --no-sandbox on Linux.
		if runtime.GOOS == "linux" && !forceNoSandbox && ctx.Err() == nil {
			if rErr := m.launchHeadlessChromeProcessLocked(ctx, chromeBin, effectiveProfileDir, true); rErr != nil {
				return rErr
			}
			_ = m.isAliveLocked()
			return nil
		}
		return err
	}
	_ = m.isAliveLocked()
	return nil
}

// resolveEffectiveChromeProfileDir ensures Ubuntu Snap Chromium (/snap/bin/chromium) never fails due
// to Snap AppArmor blocking hidden dot-directories under $HOME (such as ~/.milo/browser_profile).
func resolveEffectiveChromeProfileDir(chromeBin, configuredDir string) string {
	home, _ := os.UserHomeDir()
	return resolveEffectiveChromeProfileDirForOS(runtime.GOOS, home, chromeBin, configuredDir)
}

func resolveEffectiveChromeProfileDirForOS(goos, home, chromeBin, configuredDir string) string {
	dir := strings.TrimSpace(configuredDir)
	if dir == "" || goos != "linux" {
		return dir
	}
	lowerBin := strings.ToLower(chromeBin)
	isSnap := strings.Contains(lowerBin, "/snap/")
	if !isSnap {
		if target, err := os.Readlink(chromeBin); err == nil && strings.Contains(strings.ToLower(target), "snap") {
			isSnap = true
		}
	}
	if !isSnap && strings.HasPrefix(chromeBin, "/") {
		// Ubuntu's /usr/bin/chromium-browser is a small #!/bin/sh wrapper script that execs /snap/bin/chromium.
		if st, err := os.Stat(chromeBin); err == nil && !st.IsDir() && st.Size() > 0 && st.Size() <= 8192 {
			if raw, rErr := os.ReadFile(chromeBin); rErr == nil {
				head := strings.ToLower(string(raw))
				if strings.HasPrefix(head, "#!") && strings.Contains(head, "snap") {
					isSnap = true
				}
			}
		}
	}
	if !isSnap || home == "" {
		return dir
	}
	rel, rErr := filepath.Rel(home, dir)
	if rErr != nil || strings.HasPrefix(rel, "..") {
		return dir
	}
	// Snap home plug rejects top-level hidden dot-directories in $HOME (~/.milo/...), whereas
	// ~/snap/chromium/common/... is persistently writable inside the Snap sandbox.
	firstSeg := strings.SplitN(filepath.ToSlash(rel), "/", 2)[0]
	if strings.HasPrefix(firstSeg, ".") {
		return filepath.Join(home, "snap", "chromium", "common", "milo_browser_profile")
	}
	return dir
}

func buildHeadlessChromeEnv() []string {
	return buildHeadlessChromeEnvForOS(runtime.GOOS, os.Environ())
}

func buildHeadlessChromeEnvForOS(goos string, rawEnv []string) []string {
	if goos != "linux" {
		return rawEnv
	}
	// Under Ubuntu systemd --user or headless SSH, stale DISPLAY/WAYLAND_DISPLAY or desktop D-Bus
	// activation (org.freedesktop.secrets / gnome-keyring / xdg-desktop-portal) causes 25-second UI
	// thread freezes whenever a page contains <input type="password"> (e.g. QQ / GitHub / Google login).
	out := make([]string, 0, len(rawEnv)+2)
	for _, kv := range rawEnv {
		if strings.HasPrefix(kv, "DISPLAY=") ||
			strings.HasPrefix(kv, "WAYLAND_DISPLAY=") ||
			strings.HasPrefix(kv, "DBUS_SESSION_BUS_ADDRESS=") ||
			strings.HasPrefix(kv, "DBUS_SYSTEM_BUS_ADDRESS=") {
			continue
		}
		out = append(out, kv)
	}
	out = append(out, "DBUS_SESSION_BUS_ADDRESS=/dev/null")
	return out
}

func (m *browserHostManager) launchHeadlessChromeProcessLocked(
	ctx context.Context,
	chromeBin string,
	effectiveProfileDir string,
	noSandbox bool,
) error {
	// Remove stale crash locks before booting our own dedicated persistent profile.
	for _, lockName := range []string{"SingletonLock", "SingletonCookie", "SingletonSocket", "DevToolsActivePort"} {
		_ = os.Remove(filepath.Join(effectiveProfileDir, lockName))
	}
	sanitizeChromeProfileCleanExit(effectiveProfileDir)

	// On Linux headless Chrome (software CPU compositing without Metal GPU),
	// 1x native DSF cuts per-frame software rasterization & downscaling load by 75% (4x fewer pixels)
	// while preserving nativeDSF == inheritedDSF (deviceScaleFactor=0) across COOP navigations.
	nativeDSFFlag := "--force-device-scale-factor=2"
	if runtime.GOOS == "linux" {
		nativeDSFFlag = "--force-device-scale-factor=1"
	}
	args := []string{
		"--headless=new",
		"--remote-debugging-port=0",
		"--remote-debugging-address=127.0.0.1",
		"--user-data-dir=" + effectiveProfileDir,
		"--no-first-run",
		"--no-default-browser-check",
		"--no-session-restore",
		"--disable-session-crashed-bubble",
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
		"--hide-scrollbars",
		"--disable-smooth-scrolling",
		"--overscroll-history-navigation=0",
		"--disable-pull-to-refresh-effect",
		"--disable-ipc-flooding-protection",
		"--touch-events=enabled",
		"--password-store=basic",
		"--use-mock-keychain",
		"--disable-blink-features=AutomationControlled",
		nativeDSFFlag,
		fmt.Sprintf("--window-size=%d,%d", defaultMobileViewportW, defaultMobileViewportH),
	}
	if runtime.GOOS == "linux" {
		args = append(args,
			"--disable-gpu",
			"--ozone-platform=headless",
			"--disable-dbus",
			"--disable-dev-shm-usage",
		)
		if noSandbox {
			args = append(args, "--no-sandbox", "--disable-setuid-sandbox")
		}
	}
	args = append(args, "about:blank")

	procCtx, procCancel := context.WithCancel(context.Background())
	cmd := exec.CommandContext(procCtx, chromeBin, args...)
	cmd.Env = buildHeadlessChromeEnv()
	configureExecProcAttr(cmd)
	stderrPipe, err := cmd.StderrPipe()
	if err != nil {
		procCancel()
		return err
	}
	cmd.Stdout = io.Discard
	if err := cmd.Start(); err != nil {
		procCancel()
		return fmt.Errorf("start chrome: %w", err)
	}

	wsCh := make(chan string, 1)
	var stderrMu sync.Mutex
	var stderrTail []string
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
	// Reap child process in background so it never zombies and mark exited atomically.
	exited := &atomic.Bool{}
	exitCh := make(chan struct{})
	go func(c *exec.Cmd, flag *atomic.Bool, done chan struct{}) {
		_ = c.Wait()
		flag.Store(true)
		close(done)
	}(cmd, exited, exitCh)

	bootTimeout := 12 * time.Second
	deadline := time.NewTimer(bootTimeout)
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
			// Give stderr scanner a brief moment in case DevTools URL flushed right before exit, else fail fast.
			select {
			case wsURL := <-wsCh:
				detectedWS = wsURL
			default:
				procCancel()
				return formatBootErr("本地持久化 Chrome 进程提前退出")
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
			return formatBootErr("启动本地持久化 Chrome 超时")
		}
	}

	parsedWS, err := url.Parse(detectedWS)
	if err != nil || parsedWS.Port() == "" {
		terminateExecProcessGroup(cmd.Process)
		procCancel()
		return fmt.Errorf("invalid chrome devtools url: %s", detectedWS)
	}
	m.cmd = cmd
	m.cmdCancel = procCancel
	m.cmdExited = exited
	m.browserWS = detectedWS
	m.httpBase = "http://127.0.0.1:" + parsedWS.Port()
	m.externalMode = false
	return nil
}

func normalizeBrowserSessionID(sessionID string) string {
	s := strings.TrimSpace(sessionID)
	if s == "" {
		return "default"
	}
	return s
}

func (m *browserHostManager) getOrCreateTab(ctx context.Context, sessionID string) (*liveBrowserTab, error) {
	sid := normalizeBrowserSessionID(sessionID)
	for attempt := 0; attempt < 2; attempt++ {
		m.mu.Lock()
		if m.stopped {
			m.mu.Unlock()
			return nil, errors.New("browser manager stopped")
		}
		if existing := m.tabs[sid]; existing != nil && !existing.cdp.IsClosed() {
			existing.mu.Lock()
			existing.lastUsedAt = time.Now()
			existing.mu.Unlock()
			m.mu.Unlock()
			return existing, nil
		}
		if inf := m.inflightTabs[sid]; inf != nil {
			m.mu.Unlock()
			select {
			case <-inf.done:
				if inf.err == nil && inf.tab != nil && !inf.tab.cdp.IsClosed() {
					return inf.tab, nil
				}
				if inf.err != nil && attempt == 1 {
					return nil, inf.err
				}
				continue
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		}
		inf := &inflightTabCreate{done: make(chan struct{})}
		m.inflightTabs[sid] = inf
		if err := m.ensureBrowserLocked(ctx); err != nil {
			delete(m.inflightTabs, sid)
			inf.err = err
			close(inf.done)
			m.mu.Unlock()
			return nil, err
		}
		httpBase := m.httpBase
		m.mu.Unlock()

		// Use an independent bounded creation context so one caller's short timeout never aborts
		// tab creation mid-flight for other concurrent attach/resize/input callers.
		createCtx, createCancel := context.WithTimeout(context.Background(), 14*time.Second)
		tab, createErr := m.createTabInstance(createCtx, sid, httpBase)
		createCancel()

		m.mu.Lock()
		delete(m.inflightTabs, sid)
		if createErr == nil && m.stopped {
			m.mu.Unlock()
			tab.close()
			createErr = errors.New("browser manager stopped")
			m.mu.Lock()
		}
		if createErr == nil && tab != nil {
			if old := m.tabs[sid]; old != nil && old != tab {
				go old.close()
			}
			m.tabs[sid] = tab
			inf.tab = tab
		} else {
			inf.err = createErr
		}
		close(inf.done)
		m.mu.Unlock()

		if createErr != nil {
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			return nil, createErr
		}
		return tab, nil
	}
	return nil, errors.New("创建持久化浏览器标签页失败")
}

func (m *browserHostManager) createTabInstance(ctx context.Context, sid, httpBase string) (*liveBrowserTab, error) {
	m.mu.Lock()
	useX11 := m.x11Mode && m.x11Host != nil && m.x11Host.isAlive()
	x11Host := m.x11Host
	chromeVer := m.nativeChromeVer
	m.mu.Unlock()

	var (
		targetID string
		pageWS   string
		x11WID   string
		err      error
	)
	openTarget := func(base string) (string, string, string, error) {
		if useX11 {
			return m.openNewX11AppWindowTarget(ctx, sid, base)
		}
		tid, wsURL, oErr := m.openNewTabTarget(ctx, base)
		return tid, wsURL, "", oErr
	}

	targetID, pageWS, x11WID, err = openTarget(httpBase)
	if err != nil {
		// One retry after browser liveness check in case Chromium crashed right before target creation.
		m.mu.Lock()
		if rErr := m.ensureBrowserLocked(ctx); rErr != nil {
			m.mu.Unlock()
			return nil, err
		}
		httpBase = m.httpBase
		useX11 = m.x11Mode && m.x11Host != nil && m.x11Host.isAlive()
		x11Host = m.x11Host
		chromeVer = m.nativeChromeVer
		m.mu.Unlock()
		targetID, pageWS, x11WID, err = openTarget(httpBase)
		if err != nil {
			return nil, err
		}
	}
	defer func() {
		m.mu.Lock()
		delete(m.claimedTargets, targetID)
		m.mu.Unlock()
	}()

	tab := &liveBrowserTab{
		sessionID:     sid,
		targetID:      targetID,
		hostMgr:       m,
		x11Mode:       useX11,
		x11Host:       x11Host,
		x11WindowID:   x11WID,
		mainFrameID:   targetID,
		frameContexts: make(map[int64]string),
		viewportMode:  "MOBILE",
		controlMode:   "USER",
		viewportW:     defaultMobileViewportW,
		viewportH:     defaultMobileViewportH,
		lastUsedAt:    time.Now(),
		subscribers:   make(map[string]*browserStreamSub),
		eventCh:       make(chan cdpRawEvent, 128),
		stopEvCh:      make(chan struct{}),
	}
	_ = chromeVer
	cdp, err := dialCDP(pageWS, 5*time.Second, func(method string, params json.RawMessage) {
		select {
		case tab.eventCh <- cdpRawEvent{method: method, params: params}:
		default:
			// Drop screencast frame if event pump is momentarily congested, but still ACK Chrome's
			// compositor asynchronously so Page.screencastFrame never stalls forever.
			if method == "Page.screencastFrame" {
				var sf struct {
					SessionID int `json:"sessionId"`
				}
				if json.Unmarshal(params, &sf) == nil {
					go func(sid int) {
						if tab.cdp == nil || tab.cdp.IsClosed() {
							return
						}
						ackCtx, cancel := context.WithTimeout(context.Background(), 800*time.Millisecond)
						_, _ = tab.cdp.Call(ackCtx, "Page.screencastFrameAck", map[string]any{"sessionId": sid})
						cancel()
					}(sf.SessionID)
				}
			}
		}
	})
	if err != nil {
		return nil, fmt.Errorf("connect tab cdp: %w", err)
	}
	tab.cdp = cdp
	go tab.eventLoop()

	initCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	_, _ = cdp.Call(initCtx, "Page.enable", nil)
	_, _ = cdp.Call(initCtx, "Runtime.enable", nil)
	_, _ = cdp.Call(initCtx, "Network.enable", nil)
	_, _ = cdp.Call(initCtx, "Page.bringToFront", nil)
	_, _ = cdp.Call(initCtx, "Emulation.setFocusEmulationEnabled", map[string]any{"enabled": true})
	if !useX11 {
		// Route target="_blank" / window.open links into the SAME active tab in headless single-tab mode,
		// and track capture-phase click + TouchEvent.preventDefault counters so headless Linux/Ozone
		// touch-to-click synthesis drops can fall back cleanly without ever double-clicking.
		// (In X11 graphical mode, Page.windowOpen handles target="_blank" and OAuth popups in the browser process without mutating JS globals.)
		_, _ = cdp.Call(initCtx, "Page.addScriptToEvaluateOnNewDocument", map[string]any{
			"source": `(() => {
				window.__miloClickSeq = 0;
				window.__miloTouchPDSeq = 0;
				document.addEventListener('click', function() {
					window.__miloClickSeq = (window.__miloClickSeq || 0) + 1;
				}, true);
				if (typeof TouchEvent !== 'undefined' && TouchEvent.prototype && !TouchEvent.prototype.__miloPDWrapped) {
					const _origPD = TouchEvent.prototype.preventDefault;
					Object.defineProperty(TouchEvent.prototype, '__miloPDWrapped', { value: true });
					TouchEvent.prototype.preventDefault = function() {
						window.__miloTouchPDSeq = (window.__miloTouchPDSeq || 0) + 1;
						return _origPD.apply(this, arguments);
					};
				}
				const _lockOverscroll = () => {
					try {
						if (document.documentElement) document.documentElement.style.overscrollBehaviorX = 'none';
						if (document.body) document.body.style.overscrollBehaviorX = 'none';
					} catch (_) {}
				};
				_lockOverscroll();
				document.addEventListener('DOMContentLoaded', _lockOverscroll, { once: true });
				const _origOpen = window.open;
				window.open = function(u) {
					if (typeof u === 'string' && /^https?:/i.test(u)) {
						try { location.href = u; return window; } catch (_) {}
					}
					return _origOpen ? _origOpen.apply(this, arguments) : null;
				};
				document.addEventListener('click', function(e) {
					const a = e.target && e.target.closest ? e.target.closest('a[target]') : null;
					if (a && a.target && a.target !== '_self' && a.href && /^https?:/i.test(a.href)) {
						a.setAttribute('target', '_self');
					}
				}, true);
			})();`,
		})
	}
	_ = tab.applyViewport(initCtx, "MOBILE", defaultMobileViewportW, defaultMobileViewportH)
	return tab, nil
}

func (m *browserHostManager) closeSessionTab(ctx context.Context, sessionID string) {
	sid := normalizeBrowserSessionID(sessionID)
	m.mu.Lock()
	tab := m.tabs[sid]
	delete(m.tabs, sid)
	httpBase := m.httpBase
	m.mu.Unlock()
	if tab == nil {
		return
	}
	targetID := tab.targetID
	tab.close()
	if httpBase != "" && targetID != "" {
		cctx, cancel := context.WithTimeout(ctx, 1500*time.Millisecond)
		defer cancel()
		if req, err := http.NewRequestWithContext(cctx, http.MethodGet, httpBase+"/json/close/"+targetID, nil); err == nil {
			if resp, err := m.httpClient.Do(req); err == nil {
				_ = resp.Body.Close()
			}
		}
	}
}

func (m *browserHostManager) openNewTabTarget(ctx context.Context, httpBase string) (string, string, error) {
	// First check if Chrome already has an unused about:blank page target we can claim (prevents leaking blank tabs).
	if req, err := http.NewRequestWithContext(ctx, http.MethodGet, httpBase+"/json/list", nil); err == nil {
		if resp, err := m.httpClient.Do(req); err == nil {
			var list []struct {
				ID                   string `json:"id"`
				Type                 string `json:"type"`
				URL                  string `json:"url"`
				WebSocketDebuggerURL string `json:"webSocketDebuggerUrl"`
			}
			if resp.StatusCode == http.StatusOK && json.NewDecoder(resp.Body).Decode(&list) == nil {
				m.mu.Lock()
				claimed := make(map[string]bool, len(m.tabs)+len(m.claimedTargets))
				for _, t := range m.tabs {
					if t != nil && t.targetID != "" {
						claimed[t.targetID] = true
					}
				}
				for id := range m.claimedTargets {
					claimed[id] = true
				}
				for _, item := range list {
					if item.Type == "page" && item.URL == "about:blank" && item.WebSocketDebuggerURL != "" && !claimed[item.ID] {
						m.claimedTargets[item.ID] = true
						m.mu.Unlock()
						_ = resp.Body.Close()
						return item.ID, item.WebSocketDebuggerURL, nil
					}
				}
				m.mu.Unlock()
			}
			_ = resp.Body.Close()
		}
	}

	// Chrome >=111 accepts PUT /json/new?about:blank; older accepts GET /json/new?about:blank.
	methods := []string{http.MethodPut, http.MethodGet}
	var lastErr error
	for _, meth := range methods {
		req, err := http.NewRequestWithContext(ctx, meth, httpBase+"/json/new?about:blank", nil)
		if err != nil {
			lastErr = err
			continue
		}
		resp, err := m.httpClient.Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		var out struct {
			ID                   string `json:"id"`
			WebSocketDebuggerURL string `json:"webSocketDebuggerUrl"`
		}
		decErr := json.NewDecoder(resp.Body).Decode(&out)
		_ = resp.Body.Close()
		if resp.StatusCode == http.StatusOK && decErr == nil && out.WebSocketDebuggerURL != "" {
			m.mu.Lock()
			m.claimedTargets[out.ID] = true
			m.mu.Unlock()
			return out.ID, out.WebSocketDebuggerURL, nil
		}
		lastErr = fmt.Errorf("chrome /json/new (%s) status=%d", meth, resp.StatusCode)
	}
	return "", "", lastErr
}

func (t *liveBrowserTab) close() {
	t.stopOnce.Do(func() {
		t.settleMu.Lock()
		if t.settleTimer != nil {
			t.settleTimer.Stop()
			t.settleTimer = nil
		}
		t.settleMu.Unlock()
		t.screencastMu.Lock()
		if t.x11Stream != nil {
			t.x11Stream.stop()
			t.x11Stream = nil
		}
		t.screencastMu.Unlock()
		t.subMu.Lock()
		for _, s := range t.subscribers {
			s.stop()
		}
		t.subscribers = make(map[string]*browserStreamSub)
		t.subMu.Unlock()
		close(t.stopEvCh)
		t.mu.Lock()
		pCDP := t.x11PopupCDP
		t.x11PopupCDP = nil
		t.x11PopupTargetID = ""
		t.mu.Unlock()
		if pCDP != nil {
			_ = pCDP.Close()
		}
		if t.cdp != nil {
			if !t.x11Mode {
				ctx, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
				_, _ = t.cdp.Call(ctx, "Page.stopScreencast", nil)
				cancel()
			}
			_ = t.cdp.Close()
		}
	})
}

func (t *liveBrowserTab) isMainFrameEvent(raw json.RawMessage) bool {
	var p struct {
		FrameID string `json:"frameId"`
	}
	if json.Unmarshal(raw, &p) != nil || p.FrameID == "" {
		return true
	}
	t.mu.Lock()
	mf := t.mainFrameID
	t.mu.Unlock()
	return mf == "" || p.FrameID == mf
}

func (t *liveBrowserTab) triggerAsyncMetadataRefresh(settleDelay time.Duration) {
	t.metaRefreshQueued.Store(true)
	if !t.metaRefreshing.CompareAndSwap(false, true) {
		return
	}
	go func() {
		defer t.metaRefreshing.Store(false)
		for t.metaRefreshQueued.Swap(false) {
			if t.cdp == nil || t.cdp.IsClosed() {
				return
			}
			ctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
			t.refreshPageMetadata(ctx)
			cancel()
			t.publishMetadataOnlyIfSubscribed()
		}
		if settleDelay > 0 {
			t.scheduleSettleFrame(settleDelay)
		}
	}()
}

func (t *liveBrowserTab) eventLoop() {
	for {
		select {
		case <-t.stopEvCh:
			return
		case ev := <-t.eventCh:
			switch ev.method {
			case "Page.screencastFrame":
				t.handleScreencastFrame(ev.params)
			case "Page.frameStartedLoading":
				if t.isMainFrameEvent(ev.params) {
					t.mu.Lock()
					wasLoading := t.isLoading
					t.isLoading = true
					t.mu.Unlock()
					if !wasLoading {
						t.publishMetadataOnlyIfSubscribed()
					}
				}
			case "Page.frameNavigated":
				var p struct {
					Frame struct {
						ID       string `json:"id"`
						ParentID string `json:"parentId"`
						URL      string `json:"url"`
					} `json:"frame"`
				}
				if json.Unmarshal(ev.params, &p) == nil && p.Frame.ParentID == "" && p.Frame.URL != "" && !strings.HasPrefix(p.Frame.URL, "data:text/html,") {
					t.mu.Lock()
					if p.Frame.ID != "" {
						t.mainFrameID = p.Frame.ID
					}
					t.currentURL = p.Frame.URL
					t.isLoading = true
					t.mu.Unlock()
					t.publishMetadataOnlyIfSubscribed()
				}
			case "Page.navigatedWithinDocument":
				var p struct {
					FrameID string `json:"frameId"`
					URL     string `json:"url"`
				}
				if json.Unmarshal(ev.params, &p) == nil && p.URL != "" {
					t.mu.Lock()
					isMain := t.mainFrameID == "" || p.FrameID == "" || p.FrameID == t.mainFrameID
					if isMain {
						t.currentURL = p.URL
					}
					t.mu.Unlock()
					if isMain {
						t.publishMetadataOnlyIfSubscribed()
					}
				}
			case "Page.domContentEventFired":
				t.triggerAsyncMetadataRefresh(0)
			case "Page.loadEventFired":
				t.mu.Lock()
				t.isLoading = false
				t.mu.Unlock()
				t.triggerAsyncMetadataRefresh(240 * time.Millisecond)
			case "Page.frameStoppedLoading":
				if t.isMainFrameEvent(ev.params) {
					t.mu.Lock()
					t.isLoading = false
					t.mu.Unlock()
					t.triggerAsyncMetadataRefresh(260 * time.Millisecond)
					t.nudgeX11StreamFrames(40*time.Millisecond, 220*time.Millisecond)
				}
			case "Page.windowOpen":
				var p struct {
					URL            string   `json:"url"`
					WindowName     string   `json:"windowName"`
					WindowFeatures []string `json:"windowFeatures"`
				}
				if json.Unmarshal(ev.params, &p) == nil && (strings.HasPrefix(p.URL, "http://") || strings.HasPrefix(p.URL, "https://")) {
					isPopup := false
					for _, f := range p.WindowFeatures {
						fl := strings.ToLower(strings.TrimSpace(f))
						if strings.HasPrefix(fl, "width") || strings.HasPrefix(fl, "height") || strings.HasPrefix(fl, "popup") {
							isPopup = true
							break
						}
					}
					if t.x11Mode && !isPopup {
						go t.adoptX11BlankTargetNavigation(p.URL)
					} else if t.x11Mode && isPopup && t.x11Host != nil {
						go func() {
							for _, d := range []time.Duration{140 * time.Millisecond, 420 * time.Millisecond} {
								time.Sleep(d)
								t.mu.Lock()
								vw, vh, wid := t.viewportW, t.viewportH, t.x11WindowID
								t.mu.Unlock()
								cctx, cancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
								t.x11Host.clampPopupWindows(cctx, wid, nil, vw, vh)
								t.attachX11PopupTarget(cctx)
								cancel()
							}
						}()
					}
				}
			case "Runtime.executionContextCreated":
				var ec struct {
					Context struct {
						ID      int64 `json:"id"`
						AuxData struct {
							IsDefault bool   `json:"isDefault"`
							FrameID   string `json:"frameId"`
						} `json:"auxData"`
					} `json:"context"`
				}
				if json.Unmarshal(ev.params, &ec) == nil && ec.Context.ID > 0 && ec.Context.AuxData.IsDefault {
					t.mu.Lock()
					if t.frameContexts == nil {
						t.frameContexts = make(map[int64]string)
					}
					t.frameContexts[ec.Context.ID] = ec.Context.AuxData.FrameID
					t.mu.Unlock()
				}
			case "Runtime.executionContextDestroyed":
				var ed struct {
					ExecutionContextID int64 `json:"executionContextId"`
				}
				if json.Unmarshal(ev.params, &ed) == nil && ed.ExecutionContextID > 0 {
					t.mu.Lock()
					delete(t.frameContexts, ed.ExecutionContextID)
					t.mu.Unlock()
				}
			case "Runtime.executionContextsCleared":
				t.mu.Lock()
				t.frameContexts = make(map[int64]string)
				t.mu.Unlock()
			}
		}
	}
}

func (t *liveBrowserTab) handleScreencastFrame(raw json.RawMessage) {
	var p struct {
		Data      string `json:"data"`
		SessionID int    `json:"sessionId"`
		Metadata  struct {
			OffsetTop       float64 `json:"offsetTop"`
			PageScaleFactor float64 `json:"pageScaleFactor"`
			DeviceWidth     float64 `json:"deviceWidth"`
			DeviceHeight    float64 `json:"deviceHeight"`
		} `json:"metadata"`
	}
	if json.Unmarshal(raw, &p) != nil || p.Data == "" {
		return
	}
	// Ack Chrome immediately so compositor never stalls.
	go func(sid int) {
		ctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
		defer cancel()
		_, _ = t.cdp.Call(ctx, "Page.screencastFrameAck", map[string]any{"sessionId": sid})
	}(p.SessionID)

	if p.Metadata.DeviceWidth > 0 && p.Metadata.DeviceHeight > 0 {
		scale := p.Metadata.PageScaleFactor
		if scale <= 0 {
			scale = 1.0
		}
		t.mu.Lock()
		t.cssVisualW = p.Metadata.DeviceWidth / scale
		t.cssVisualH = p.Metadata.DeviceHeight / scale
		t.mu.Unlock()
	}

	w := int(math.Round(p.Metadata.DeviceWidth))
	h := int(math.Round(p.Metadata.DeviceHeight))
	t.publishFrameBytes(p.Data, w, h)
}

func (t *liveBrowserTab) sendEventToSubscriber(
	sub *browserStreamSub,
	ev *proto.BrowserFrameEvent,
	rawJPEG []byte,
	omitNavStrings bool,
	cachedTextWire *[]byte,
) bool {
	if sub.sendBinaryFn != nil {
		if len(rawJPEG) == 0 && ev.Data != "" {
			if dec, err := base64.StdEncoding.DecodeString(ev.Data); err == nil {
				rawJPEG = dec
			}
		}
		if len(rawJPEG) > 0 {
			if bin := packBinaryBrowserFrameCompact(ev, rawJPEG, omitNavStrings); len(bin) > 0 {
				if sub.sendBinaryFn(bin) {
					return true
				}
				return false
			}
		}
	}
	if cachedTextWire != nil && len(*cachedTextWire) == 0 {
		if w, err := json.Marshal(proto.RpcEnvelope{
			Type:         proto.EventBrowserFrame,
			BrowserFrame: ev,
			TimestampMs:  ev.TimestampMs,
		}); err == nil {
			*cachedTextWire = w
		}
	}
	var textBytes []byte
	if cachedTextWire != nil {
		textBytes = *cachedTextWire
	} else {
		textBytes, _ = json.Marshal(proto.RpcEnvelope{
			Type:         proto.EventBrowserFrame,
			BrowserFrame: ev,
			TimestampMs:  ev.TimestampMs,
		})
	}
	if len(textBytes) > 0 && sub.sendFn != nil {
		return sub.sendFn(textBytes)
	}
	return false
}

func (t *liveBrowserTab) armSubPaceTimerLocked(sub *browserStreamSub, delayMs int64) {
	if sub.closed || sub.pendingEv == nil {
		return
	}
	if delayMs < 8 {
		delayMs = 8
	}
	if sub.paceTimer != nil {
		sub.paceTimer.Stop()
	}
	sub.paceTimer = time.AfterFunc(time.Duration(delayMs)*time.Millisecond, func() {
		nowMs := time.Now().UnixMilli()
		sub.flowMu.Lock()
		if sub.closed || sub.pendingEv == nil {
			sub.flowMu.Unlock()
			return
		}
		budget, minPace := sub.windowBudgetLocked(nowMs)
		canSend := len(sub.inFlight) == 0 || (len(sub.inFlight) < budget && nowMs-sub.lastSentMs >= minPace)
		if !canSend {
			if len(sub.inFlight) < budget && minPace > 0 {
				rem := minPace - (nowMs - sub.lastSentMs)
				t.armSubPaceTimerLocked(sub, rem)
			}
			sub.flowMu.Unlock()
			return
		}
		ev := sub.pendingEv
		raw := sub.pendingRaw
		sub.pendingEv = nil
		sub.pendingRaw = nil
		omitNav := sub.highestAckSeq > 0 && sub.urlKeyCount < 24 && sub.lastSentURL == ev.PageURL && sub.lastSentTitle == ev.PageTitle
		if omitNav {
			sub.urlKeyCount++
		} else {
			sub.lastSentURL = ev.PageURL
			sub.lastSentTitle = ev.PageTitle
			sub.urlKeyCount = 0
		}
		sub.recordSentLocked(ev.Seq, nowMs)
		sub.flowMu.Unlock()

		if !t.sendEventToSubscriber(sub, ev, raw, omitNav, nil) {
			sub.flowMu.Lock()
			sub.rollbackSentLocked(ev.Seq)
			if !sub.closed && sub.pendingEv == nil {
				sub.pendingEv = ev
				sub.pendingRaw = raw
			}
			sub.flowMu.Unlock()
		}
	})
}

func (t *liveBrowserTab) publishFrameBytes(b64Data string, imgW, imgH int) {
	t.publishFrameInternal(nil, b64Data, imgW, imgH)
}

func (t *liveBrowserTab) publishRawJPEGBytes(rawJPEG []byte, imgW, imgH int) {
	if len(rawJPEG) == 0 {
		return
	}
	t.publishFrameInternal(rawJPEG, "", imgW, imgH)
}

func (t *liveBrowserTab) publishFrameInternal(rawJPEG []byte, b64Data string, imgW, imgH int) {
	nowMs := time.Now().UnixMilli()
	t.lastFramePubMs.Store(nowMs)
	var frameCRC uint64
	var frameKeyLen int
	if len(rawJPEG) > 0 {
		frameCRC = crc64.Checksum(rawJPEG, browserFrameCRC64Table)
		frameKeyLen = len(rawJPEG)
	} else {
		frameCRC = crc64.Checksum([]byte(b64Data), browserFrameCRC64Table)
		frameKeyLen = len(b64Data)
	}
	t.mu.Lock()
	if imgW <= 0 {
		imgW = t.viewportW
	}
	if imgH <= 0 {
		imgH = t.viewportH
	}
	ctrlMode := t.controlMode
	if ctrlMode == "" {
		ctrlMode = "USER"
	}
	metaKey := fmt.Sprintf("%s|%s|%s|%d|%d|%t", t.currentURL, t.focusedInputKind, ctrlMode, imgW, imgH, t.isLoading)
	if frameKeyLen == t.lastSentB64Len &&
		frameCRC == t.lastSentCRC &&
		metaKey == t.lastSentMetaKey &&
		nowMs-t.lastDedupPassMs < 1500 {
		t.lastUsedAt = time.Now()
		t.mu.Unlock()
		return
	}
	t.lastSentB64Len = frameKeyLen
	t.lastSentCRC = frameCRC
	t.lastSentMetaKey = metaKey
	t.lastDedupPassMs = nowMs
	seq := globalBrowserFrameSeq.Add(1)
	t.frameSeq.Store(seq)
	ev := &proto.BrowserFrameEvent{
		SessionID:         t.sessionID,
		Seq:               seq,
		Data:              b64Data,
		Width:             imgW,
		Height:            imgH,
		ViewportWidth:     t.viewportW,
		ViewportHeight:    t.viewportH,
		ViewportMode:      t.viewportMode,
		ControlMode:       ctrlMode,
		PageURL:           sanitizeWireBrowserURL(t.currentURL),
		PageTitle:         sanitizeWireBrowserTitle(t.currentTitle),
		FocusedInputKind:  t.focusedInputKind,
		FocusedInputLabel: t.focusedInputLabel,
		HasPasswordField:  t.hasPasswordField,
		CanGoBack:         t.canGoBack,
		CanGoForward:      t.canGoForward,
		IsLoading:         t.isLoading,
		TimestampMs:       nowMs,
	}
	t.latestFrame = ev
	t.latestRawJPEG = rawJPEG
	t.lastUsedAt = time.Now()
	t.mu.Unlock()

	t.subMu.RLock()
	subs := make([]*browserStreamSub, 0, len(t.subscribers))
	needTextB64 := false
	for _, s := range t.subscribers {
		subs = append(subs, s)
		if s.sendBinaryFn == nil {
			needTextB64 = true
		}
	}
	t.subMu.RUnlock()
	if len(subs) == 0 {
		return
	}
	if needTextB64 && ev.Data == "" && len(rawJPEG) > 0 {
		enc := base64.StdEncoding.EncodeToString(rawJPEG)
		ev.Data = enc
	}

	decodedJPEG := rawJPEG
	jpegDecoded := len(rawJPEG) > 0
	var cachedTextWire []byte
	recoveredCongestion := false

	for _, sub := range subs {
		rtt := sub.ewmaRttMs.Load()
		recoverMs := staleRecoverWindowMs(rtt)

		sub.flowMu.Lock()
		if sub.closed {
			sub.flowMu.Unlock()
			continue
		}
		// Sequence-exact lost-ACK recovery: evict ONLY genuinely expired unacked frames and clamp
		// congestion window to 1 so delayed ACKs can never trigger a bufferbloat cascade.
		if len(sub.inFlight) > 0 && nowMs-sub.inFlight[0].sentMs >= recoverMs {
			dst := sub.inFlight[:0]
			for _, f := range sub.inFlight {
				if nowMs-f.sentMs < recoverMs {
					dst = append(dst, f)
				}
			}
			sub.inFlight = dst
			sub.congestedUntilMs.Store(nowMs + 2000)
			recoveredCongestion = true
		}

		budget, minPace := sub.windowBudgetLocked(nowMs)
		canSend := len(sub.inFlight) == 0 || (len(sub.inFlight) < budget && nowMs-sub.lastSentMs >= minPace)
		if !canSend {
			if sub.sendBinaryFn != nil && !jpegDecoded && ev.Data != "" {
				jpegDecoded = true
				if raw, err := base64.StdEncoding.DecodeString(ev.Data); err == nil {
					decodedJPEG = raw
				}
			}
			sub.pendingEv = ev
			sub.pendingRaw = decodedJPEG
			if len(sub.inFlight) < budget && minPace > 0 {
				t.armSubPaceTimerLocked(sub, minPace-(nowMs-sub.lastSentMs))
			}
			sub.flowMu.Unlock()
			continue
		}

		sub.pendingEv = nil
		sub.pendingRaw = nil
		if sub.paceTimer != nil {
			sub.paceTimer.Stop()
		}
		omitNav := sub.highestAckSeq > 0 && sub.urlKeyCount < 24 && sub.lastSentURL == ev.PageURL && sub.lastSentTitle == ev.PageTitle
		if omitNav {
			sub.urlKeyCount++
		} else {
			sub.lastSentURL = ev.PageURL
			sub.lastSentTitle = ev.PageTitle
			sub.urlKeyCount = 0
		}
		sub.recordSentLocked(seq, nowMs)
		sub.flowMu.Unlock()

		if sub.sendBinaryFn != nil && !jpegDecoded {
			jpegDecoded = true
			if raw, err := base64.StdEncoding.DecodeString(ev.Data); err == nil {
				decodedJPEG = raw
			}
		}
		if !t.sendEventToSubscriber(sub, ev, decodedJPEG, omitNav, &cachedTextWire) {
			sub.flowMu.Lock()
			sub.rollbackSentLocked(seq)
			if !sub.closed && sub.pendingEv == nil {
				sub.pendingEv = ev
				sub.pendingRaw = decodedJPEG
			}
			sub.flowMu.Unlock()
		}
	}

	if recoveredCongestion {
		t.maybeAdaptQualityTier(nowMs)
	}
}

func (t *liveBrowserTab) ackFrame(clientID string, seq uint64) {
	t.subMu.RLock()
	sub := t.subscribers[clientID]
	t.subMu.RUnlock()
	if sub == nil {
		return
	}
	nowMs := time.Now().UnixMilli()

	sub.flowMu.Lock()
	if sub.closed {
		sub.flowMu.Unlock()
		return
	}
	_ = sub.observeAckLocked(seq, nowMs)
	budget, minPace := sub.windowBudgetLocked(nowMs)
	var flushEv *proto.BrowserFrameEvent
	var flushRaw []byte
	var omitNav bool
	if sub.pendingEv != nil && len(sub.inFlight) < budget {
		if len(sub.inFlight) == 0 || nowMs-sub.lastSentMs >= minPace {
			flushEv = sub.pendingEv
			flushRaw = sub.pendingRaw
			sub.pendingEv = nil
			sub.pendingRaw = nil
			if sub.paceTimer != nil {
				sub.paceTimer.Stop()
			}
			omitNav = sub.highestAckSeq > 0 && sub.urlKeyCount < 24 && sub.lastSentURL == flushEv.PageURL && sub.lastSentTitle == flushEv.PageTitle
			if omitNav {
				sub.urlKeyCount++
			} else {
				sub.lastSentURL = flushEv.PageURL
				sub.lastSentTitle = flushEv.PageTitle
				sub.urlKeyCount = 0
			}
			sub.recordSentLocked(flushEv.Seq, nowMs)
		} else if minPace > 0 {
			t.armSubPaceTimerLocked(sub, minPace-(nowMs-sub.lastSentMs))
		}
	}
	sub.flowMu.Unlock()

	if flushEv != nil {
		if !t.sendEventToSubscriber(sub, flushEv, flushRaw, omitNav, nil) {
			sub.flowMu.Lock()
			sub.rollbackSentLocked(flushEv.Seq)
			if !sub.closed && sub.pendingEv == nil {
				sub.pendingEv = flushEv
				sub.pendingRaw = flushRaw
			}
			sub.flowMu.Unlock()
		}
	}
	t.maybeAdaptQualityTier(nowMs)
}

func qualityTierRank(tier string) int {
	switch tier {
	case "lan":
		return 0
	case "fast":
		return 1
	case "wan":
		return 2
	case "low_bw":
		return 3
	default:
		return 1
	}
}

func (t *liveBrowserTab) desiredQualityTierLocked(nowMs int64) string {
	var maxRtt int64
	anyCongested := false
	t.subMu.RLock()
	for _, s := range t.subscribers {
		if r := s.ewmaRttMs.Load(); r > maxRtt {
			maxRtt = r
		}
		if nowMs < s.congestedUntilMs.Load() {
			anyCongested = true
		}
	}
	t.subMu.RUnlock()

	if anyCongested || maxRtt >= 220 {
		return "low_bw"
	}
	cur := t.qualityTier
	// Hysteresis when upgrading to higher quality so borderline RTT never flaps.
	switch cur {
	case "low_bw":
		if maxRtt >= 180 {
			return "low_bw"
		}
	case "wan":
		if maxRtt >= 85 && maxRtt < 220 {
			return "wan"
		}
	case "fast":
		if maxRtt >= 26 && maxRtt < 105 {
			return "fast"
		}
	}
	switch {
	case maxRtt >= 105:
		return "wan"
	case maxRtt >= 36:
		return "fast"
	default:
		return "lan"
	}
}

func (t *liveBrowserTab) maybeAdaptQualityTier(nowMs int64) {
	t.mu.Lock()
	if !t.screencastOn {
		t.mu.Unlock()
		return
	}
	nextTier := t.desiredQualityTierLocked(nowMs)
	curTier := t.qualityTier
	if curTier == "" {
		curTier = "fast"
	}
	if nextTier == curTier {
		t.mu.Unlock()
		return
	}
	// Downshift fast (400ms) when RTT rises or congestion strikes; upshift briskly (900ms) once RTT drops.
	cooldownMs := int64(900)
	if qualityTierRank(nextTier) > qualityTierRank(curTier) {
		cooldownMs = 400
	}
	if nowMs-t.lastTierSwitchMs < cooldownMs {
		t.mu.Unlock()
		return
	}
	t.qualityTier = nextTier
	t.lastTierSwitchMs = nowMs
	t.mu.Unlock()

	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 1500*time.Millisecond)
		defer cancel()
		t.syncScreencast(ctx)
	}()
}

// scheduleSettleFrame triggers a single capture ONLY if Chrome's compositor did not already push
// a screencast frame within delay (avoiding Page.captureScreenshot stalls during active scrolling/typing).
func (t *liveBrowserTab) scheduleSettleFrame(delay time.Duration) {
	if !t.hasSubscribers() {
		return
	}
	t.mu.Lock()
	scActive := t.screencastOn
	t.mu.Unlock()
	if scActive {
		minDelay := 260 * time.Millisecond
		if runtime.GOOS == "linux" {
			// Headless Chrome on Linux uses CPU software compositing; let Page.screencastFrame deliver
			// normal paints first instead of hammering Page.captureScreenshot after every keystroke.
			minDelay = 420 * time.Millisecond
		}
		if delay < minDelay {
			delay = minDelay
		}
	}
	triggeredAt := time.Now().UnixMilli()
	t.settleMu.Lock()
	if t.settleTimer != nil {
		t.settleTimer.Stop()
	}
	t.settleTimer = time.AfterFunc(delay, func() {
		if t.cdp == nil || t.cdp.IsClosed() || !t.hasSubscribers() {
			return
		}
		if t.lastFramePubMs.Load() > triggeredAt+15 {
			return // Screencast already painted fresh frames!
		}
		fctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
		defer cancel()
		t.pushImmediateFrameIfSubscribed(fctx)
	})
	t.settleMu.Unlock()
}

func (t *liveBrowserTab) applyViewport(ctx context.Context, mode string, w, h int) error {
	mode = strings.ToUpper(strings.TrimSpace(mode))
	if mode != "DESKTOP" {
		mode = "MOBILE"
	}
	if mode == "DESKTOP" {
		if w <= 0 {
			w = defaultDesktopViewportW
		}
		if h <= 0 {
			h = defaultDesktopViewportH
		}
	} else {
		if w <= 0 {
			w = defaultMobileViewportW
		}
		if h <= 0 {
			h = defaultMobileViewportH
		}
	}
	w = clampInt(w, 320, 1920)
	h = clampInt(h, 460, 2200)

	if t.x11Mode && t.x11Host != nil && t.x11Host.isAlive() {
		w = clampInt(w, 320, x11ScreenMaxW)
		h = clampInt(h, 460, x11ScreenMaxH)
		if t.cdp != nil && !t.cdp.IsClosed() {
			_, _ = t.cdp.Call(ctx, "Page.bringToFront", nil)
		}
		if t.x11WindowID != "" {
			t.x11Host.focusAndFitWindow(t.x11WindowID, w, h)
		}
		t.mu.Lock()
		prevW, prevH := t.viewportW, t.viewportH
		prevMode := t.viewportMode
		wasScreencast := t.screencastOn
		t.viewportMode = mode
		t.viewportW = w
		t.viewportH = h
		t.cssOffsetX = 0
		t.cssOffsetY = 0
		t.cssVisualW = float64(w)
		t.cssVisualH = float64(h)
		t.mu.Unlock()
		if (prevMode != mode || prevW != w || prevH != h) && wasScreencast {
			t.syncScreencast(ctx)
		}
		return nil
	}

	isMobile := mode == "MOBILE"
	// CRITICAL: pass deviceScaleFactor=0 so Chromium inherits its native display scale factor
	// (--force-device-scale-factor=2 on milod-managed Chrome, or host native DPR on external CDP).
	// Overriding deviceScaleFactor to a value != Chrome's native DSF triggers a Chromium 158 headless
	// compositor/input bug on cross-process navigations (e.g. Google OAuth COOP swaps) where
	// screencast frames tile 2x2 and all subsequent Input.dispatchTouchEvent/MouseEvent coords
	// get scaled by (nativeDSF / overrideDSF), i.e. (x/2, y/2).
	_, err := t.cdp.Call(ctx, "Emulation.setDeviceMetricsOverride", map[string]any{
		"width":             w,
		"height":            h,
		"deviceScaleFactor": 0,
		"mobile":            isMobile,
	})
	if err != nil {
		return err
	}
	_, _ = t.cdp.Call(ctx, "Emulation.setTouchEmulationEnabled", map[string]any{
		"enabled":        isMobile,
		"maxTouchPoints": 5,
	})
	// Preserve Chrome's genuine major/full version & Client Hints; never spoof outdated fake Chrome/131 UAs.

	t.mu.Lock()
	prevMode := t.viewportMode
	wasScreencast := t.screencastOn
	t.viewportMode = mode
	t.viewportW = w
	t.viewportH = h
	t.mu.Unlock()
	if prevMode != mode && wasScreencast {
		t.syncScreencast(ctx)
	}
	return nil
}

// syncScreencast serializes Page.stopScreencast / Page.startScreencast via screencastMu WITHOUT holding
// t.mu across CDP round-trips, so live touch/key/mouse inputs and frame metadata never stall on tier switches.
func (t *liveBrowserTab) syncScreencast(ctx context.Context) {
	if t.cdp == nil || t.cdp.IsClosed() {
		return
	}
	t.screencastMu.Lock()
	defer t.screencastMu.Unlock()

	desired := ""
	t.subMu.RLock()
	for _, s := range t.subscribers {
		if s.mode == "fullscreen" {
			desired = "fullscreen"
			break
		}
		desired = "inline"
	}
	t.subMu.RUnlock()

	t.mu.Lock()
	vpMode := t.viewportMode
	vpW, vpH := t.viewportW, t.viewportH
	tier := t.qualityTier
	wasOn := t.screencastOn
	curModeKey := t.screencastMode
	useX11 := t.x11Mode && t.x11Host != nil && t.x11Host.isAlive()
	x11WID := t.x11WindowID
	t.mu.Unlock()

	if desired == "" {
		if t.x11Stream != nil {
			t.x11Stream.stop()
			t.x11Stream = nil
		}
		if wasOn {
			if !useX11 {
				_, _ = t.cdp.Call(ctx, "Page.stopScreencast", nil)
			}
			t.mu.Lock()
			t.screencastOn = false
			t.screencastMode = ""
			t.mu.Unlock()
		}
		return
	}
	if vpMode != "DESKTOP" {
		vpMode = "MOBILE"
	}
	switch tier {
	case "lan", "fast", "wan", "low_bw":
	default:
		tier = "fast"
	}
	desiredKey := fmt.Sprintf("%s:%s:%s:%dx%d", desired, vpMode, tier, vpW, vpH)
	if wasOn && curModeKey == desiredKey && (!useX11 || t.x11Stream != nil) {
		if useX11 && t.x11Stream != nil {
			if x11WID != "" {
				_ = t.x11Stream.nativeBindWindow(x11WID, vpW, vpH)
			}
			_ = t.x11Stream.requestImmediateFrame()
		}
		return
	}
	if useX11 {
		if x11WID != "" {
			t.x11Host.focusAndFitWindow(x11WID, vpW, vpH)
		}
		fps, qscale, maxW, maxH := 48, 6, vpW, vpH
		if desired == "inline" {
			switch tier {
			case "lan":
				fps, qscale, maxW, maxH = 30, 6, 360, 740
			case "fast":
				fps, qscale, maxW, maxH = 24, 8, 340, 700
			case "wan":
				fps, qscale, maxW, maxH = 15, 11, 310, 640
			case "low_bw":
				fps, qscale, maxW, maxH = 10, 14, 280, 580
			}
		} else {
			switch tier {
			case "lan":
				fps, qscale = 60, 5
			case "fast":
				fps, qscale = 48, 6
			case "wan":
				fps, qscale = 30, 9
			case "low_bw":
				fps, qscale = 18, 13
			}
			if vpMode == "DESKTOP" {
				switch tier {
				case "lan":
					maxW, maxH = 1200, 840
				case "fast":
					maxW, maxH = 1024, 760
				case "wan":
					maxW, maxH = 820, 600
				case "low_bw":
					maxW, maxH = 680, 500
				}
			}
		}
		// Zero-restart live reconfiguration when the native XDamage+XShm+TurboJPEG bridge is running!
		if t.x11Stream != nil && t.x11Stream.reconfigure(desiredKey, vpW, vpH, maxW, maxH, fps, qscale) {
			if x11WID != "" {
				_ = t.x11Stream.nativeBindWindow(x11WID, vpW, vpH)
			}
			_ = t.x11Stream.requestImmediateFrame()
			t.mu.Lock()
			t.screencastOn = true
			t.screencastMode = desiredKey
			t.mu.Unlock()
			return
		}
		if t.x11Stream != nil {
			t.x11Stream.stop()
			t.x11Stream = nil
		}
		if st, err := startX11MJPEGStream(t.x11Host, desiredKey, vpW, vpH, maxW, maxH, fps, qscale, func(rawJPG []byte, fw, fh int) {
			t.publishRawJPEGBytes(rawJPG, fw, fh)
		}); err == nil {
			if x11WID != "" {
				_ = st.nativeBindWindow(x11WID, vpW, vpH)
			}
			t.mu.Lock()
			t.x11Stream = st
			t.screencastOn = true
			t.screencastMode = desiredKey
			t.mu.Unlock()
		}
		return
	}
	if wasOn {
		_, _ = t.cdp.Call(ctx, "Page.stopScreencast", nil)
	}

	// 4-tier stability-first screencast ladder: trades slight JPEG sharpness on high-RTT/WAN links
	// so every frame fits comfortably inside TCP cwnd (4-14KB) with zero head-of-line stalls.
	// Fullscreen ALWAYS uses everyNthFrame=1 so single-frame dirty paints (typing 1 character, caret focus,
	// button press) are never dropped by Chrome's compositor; ACK flow control paces multi-frame bursts.
	params := map[string]any{
		"format":        "jpeg",
		"quality":       38,
		"maxWidth":      340,
		"maxHeight":     700,
		"everyNthFrame": 1,
	}
	if desired == "inline" {
		switch tier {
		case "lan":
			params["quality"] = 42
			params["maxWidth"] = 360
			params["maxHeight"] = 740
			params["everyNthFrame"] = 1
		case "fast":
			params["quality"] = 36
			params["maxWidth"] = 330
			params["maxHeight"] = 680
			params["everyNthFrame"] = 1
		case "wan":
			params["quality"] = 30
			params["maxWidth"] = 300
			params["maxHeight"] = 620
			params["everyNthFrame"] = 2
		case "low_bw":
			params["quality"] = 26
			params["maxWidth"] = 270
			params["maxHeight"] = 560
			params["everyNthFrame"] = 2
		}
	} else if vpMode == "DESKTOP" {
		switch tier {
		case "lan":
			params["quality"] = 66
			params["maxWidth"] = 1120
			params["maxHeight"] = 840
			params["everyNthFrame"] = 1
		case "fast":
			params["quality"] = 56
			params["maxWidth"] = 960
			params["maxHeight"] = 720
			params["everyNthFrame"] = 1
		case "wan":
			params["quality"] = 42
			params["maxWidth"] = 780
			params["maxHeight"] = 580
			params["everyNthFrame"] = 1
		case "low_bw":
			params["quality"] = 32
			params["maxWidth"] = 640
			params["maxHeight"] = 480
			params["everyNthFrame"] = 1
		}
	} else {
		switch tier {
		case "lan":
			params["quality"] = 68
			params["maxWidth"] = 520
			params["maxHeight"] = 1080
			params["everyNthFrame"] = 1
		case "fast":
			params["quality"] = 56
			params["maxWidth"] = 440
			params["maxHeight"] = 920
			params["everyNthFrame"] = 1
		case "wan":
			params["quality"] = 42
			params["maxWidth"] = 370
			params["maxHeight"] = 780
			params["everyNthFrame"] = 1
		case "low_bw":
			params["quality"] = 32
			params["maxWidth"] = 330
			params["maxHeight"] = 700
			params["everyNthFrame"] = 1
		}
	}
	if _, err := t.cdp.Call(ctx, "Page.startScreencast", params); err == nil {
		t.mu.Lock()
		t.screencastOn = true
		t.screencastMode = desiredKey
		t.mu.Unlock()
	}
}

func (t *liveBrowserTab) attachSubscriber(ctx context.Context, clientID, mode, transportHint string, sendFn func([]byte) bool, sendBinaryFn func([]byte) bool) {
	if strings.ToLower(strings.TrimSpace(mode)) == "fullscreen" {
		mode = "fullscreen"
	} else {
		mode = "inline"
	}
	sub := &browserStreamSub{
		id:           clientID,
		mode:         mode,
		sendFn:       sendFn,
		sendBinaryFn: sendBinaryFn,
	}
	hint := strings.ToLower(strings.TrimSpace(transportHint))
	initTier := ""
	switch hint {
	case "lan":
		sub.ewmaRttMs.Store(12)
		initTier = "lan"
	case "fast":
		sub.ewmaRttMs.Store(45)
		initTier = "fast"
	case "wan":
		sub.ewmaRttMs.Store(115)
		initTier = "wan"
	case "low_bw":
		sub.ewmaRttMs.Store(260)
		initTier = "low_bw"
	default:
		sub.ewmaRttMs.Store(45)
	}
	t.subMu.Lock()
	if prev := t.subscribers[clientID]; prev != nil {
		prev.stop()
		if hint == "" {
			if prevRtt := prev.ewmaRttMs.Load(); prevRtt > 0 {
				sub.ewmaRttMs.Store(prevRtt)
			}
		}
	}
	t.subscribers[clientID] = sub
	t.subMu.Unlock()

	t.mu.Lock()
	if initTier != "" {
		t.qualityTier = initTier
	} else if t.qualityTier == "" {
		t.qualityTier = t.desiredQualityTierLocked(time.Now().UnixMilli())
	}
	// Reset dedup cache when a subscriber attaches so its first live compositor frame is never skipped.
	t.lastSentB64Len = 0
	t.lastSentCRC = 0
	t.lastSentMetaKey = ""
	t.mu.Unlock()

	if t.cdp != nil && !t.cdp.IsClosed() {
		_, _ = t.cdp.Call(ctx, "Page.bringToFront", nil)
		if t.x11Mode && t.x11Host != nil {
			t.mu.Lock()
			w, h := t.viewportW, t.viewportH
			wid := t.x11WindowID
			mgr := t.hostMgr
			t.mu.Unlock()
			if mgr != nil {
				mgr.stageX11TabWindow(ctx, t, w, h)
			} else if wid != "" {
				t.x11Host.focusAndFitWindow(wid, w, h)
			}
		} else if mode == "fullscreen" {
			_, _ = t.cdp.Call(ctx, "Emulation.setFocusEmulationEnabled", map[string]any{"enabled": true})
		}
	}

	t.syncScreencast(ctx)
	t.nudgeX11StreamFrames(90*time.Millisecond, 260*time.Millisecond, 650*time.Millisecond)
}

func (t *liveBrowserTab) nudgeX11StreamFrames(delays ...time.Duration) {
	if t == nil || !t.x11Mode {
		return
	}
	t.mu.Lock()
	xst := t.x11Stream
	t.mu.Unlock()
	if xst != nil {
		_ = xst.requestImmediateFrame()
	}
	for _, d := range delays {
		delay := d
		go func() {
			time.Sleep(delay)
			t.mu.Lock()
			cur := t.x11Stream
			t.mu.Unlock()
			if cur != nil {
				_ = cur.requestImmediateFrame()
			}
		}()
	}
}

// adoptX11BlankTargetNavigation intercepts target="_blank" / new-tab window.open navigations in X11 --app mode,
// navigates the active chromeless --app window directly to targetURL, closes the redundant background tab,
// and keeps the chromeless --app window staged at (0,0) with zero 85px omnibox chrome.
func (t *liveBrowserTab) checkTabPublicURL(ctx context.Context, rawURL string) (string, error) {
	u := strings.TrimSpace(rawURL)
	if u == "" {
		return "", errors.New("empty url")
	}
	parsed, err := url.Parse(u)
	if err != nil || parsed.Host == "" {
		return "", fmt.Errorf("invalid url: %q", rawURL)
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "http" && scheme != "https" {
		return "", fmt.Errorf("禁止访问非 http/https 协议: %s", parsed.Scheme)
	}
	if t != nil && t.hostMgr != nil && t.hostMgr.allowLoopbackForTest && isLoopbackHostname(parsed.Hostname()) {
		return u, nil
	}
	if _, err := providers.ValidatePublicFetchURL(ctx, u); err != nil {
		return "", err
	}
	return u, nil
}

func (t *liveBrowserTab) adoptX11BlankTargetNavigation(targetURL string) {
	if t == nil || strings.TrimSpace(targetURL) == "" {
		return
	}
	vctx, vcancel := context.WithTimeout(context.Background(), 3*time.Second)
	safeURL, vErr := t.checkTabPublicURL(vctx, targetURL)
	vcancel()
	if vErr != nil {
		return
	}
	t.startAsyncNavigate(safeURL)
	mgr := t.hostMgr
	if mgr == nil {
		return
	}
	for _, d := range []time.Duration{60 * time.Millisecond, 220 * time.Millisecond, 520 * time.Millisecond} {
		time.Sleep(d)
		if t.cdp == nil || t.cdp.IsClosed() {
			return
		}
		mgr.mu.Lock()
		httpBase := mgr.httpBase
		claimed := make(map[string]bool, len(mgr.tabs)+len(mgr.claimedTargets))
		for _, ot := range mgr.tabs {
			if ot != nil && ot.targetID != "" {
				claimed[ot.targetID] = true
			}
		}
		for cid := range mgr.claimedTargets {
			claimed[cid] = true
		}
		mgr.mu.Unlock()
		if httpBase != "" {
			lctx, lcancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
			if req, err := http.NewRequestWithContext(lctx, http.MethodGet, httpBase+"/json/list", nil); err == nil {
				if resp, dErr := mgr.httpClient.Do(req); dErr == nil {
					var list []struct {
						ID    string `json:"id"`
						Type  string `json:"type"`
						Title string `json:"title"`
						URL   string `json:"url"`
					}
					_ = json.NewDecoder(resp.Body).Decode(&list)
					_ = resp.Body.Close()
					for _, item := range list {
						if item.Type != "page" || item.ID == "" || item.ID == t.targetID || claimed[item.ID] {
							continue
						}
						if isInitBrowserTitle(item.Title) || strings.HasPrefix(item.URL, "data:text/html,") {
							continue
						}
						if item.URL == targetURL || strings.HasPrefix(item.URL, targetURL) {
							if creq, cErr := http.NewRequestWithContext(lctx, http.MethodGet, httpBase+"/json/close/"+item.ID, nil); cErr == nil {
								if cresp, rErr := mgr.httpClient.Do(creq); rErr == nil {
									_ = cresp.Body.Close()
								}
							}
						}
					}
				}
			}
			lcancel()
		}
		t.mu.Lock()
		vw, vh := t.viewportW, t.viewportH
		t.mu.Unlock()
		sctx, scancel := context.WithTimeout(context.Background(), 600*time.Millisecond)
		mgr.stageX11TabWindow(sctx, t, vw, vh)
		scancel()
	}
}

func (t *liveBrowserTab) detachSubscriber(clientID string) {
	t.subMu.Lock()
	if old := t.subscribers[clientID]; old != nil {
		old.stop()
	}
	delete(t.subscribers, clientID)
	t.subMu.Unlock()

	ctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
	defer cancel()
	t.syncScreencast(ctx)
}

func (t *liveBrowserTab) captureCompactPoster(ctx context.Context) string {
	for _, q := range []int{50, 36, 25} {
		if b64, err := t.captureJPEG(ctx, q); err == nil && b64 != "" {
			if len(b64) <= maxPreviewBase64Chars {
				return b64
			}
		}
	}
	return ""
}

func (t *liveBrowserTab) hasSubscribers() bool {
	t.subMu.RLock()
	n := len(t.subscribers)
	t.subMu.RUnlock()
	return n > 0
}

func (t *liveBrowserTab) hasBinarySubscribers() bool {
	t.subMu.RLock()
	defer t.subMu.RUnlock()
	for _, s := range t.subscribers {
		if s.sendBinaryFn != nil {
			return true
		}
	}
	return false
}

func (t *liveBrowserTab) captureJPEG(ctx context.Context, quality int) (string, error) {
	if t.x11Mode && t.x11Host != nil && t.x11Host.isAlive() {
		t.mu.Lock()
		w, h := t.viewportW, t.viewportH
		wid := t.x11WindowID
		t.mu.Unlock()
		if wid != "" && !t.hasSubscribers() {
			t.x11Host.focusAndFitWindow(wid, w, h)
		}
		if raw, err := t.x11Host.grabSingleFrame(ctx, w, h, "jpeg", quality); err == nil && len(raw) > 0 {
			return base64.StdEncoding.EncodeToString(raw), nil
		}
	}
	res, err := t.cdp.Call(ctx, "Page.captureScreenshot", map[string]any{
		"format":           "jpeg",
		"quality":          clampInt(quality, 24, 90),
		"fromSurface":      true,
		"optimizeForSpeed": true,
	})
	if err != nil {
		return "", err
	}
	var out struct {
		Data string `json:"data"`
	}
	if err := json.Unmarshal(res, &out); err != nil {
		return "", err
	}
	return out.Data, nil
}

func (t *liveBrowserTab) capturePNG(ctx context.Context) (string, error) {
	if t.x11Mode && t.x11Host != nil && t.x11Host.isAlive() {
		t.mu.Lock()
		w, h := t.viewportW, t.viewportH
		t.mu.Unlock()
		if raw, err := t.x11Host.grabSingleFrame(ctx, w, h, "png", 90); err == nil && len(raw) > 0 {
			return base64.StdEncoding.EncodeToString(raw), nil
		}
	}
	res, err := t.cdp.Call(ctx, "Page.captureScreenshot", map[string]any{
		"format":      "png",
		"fromSurface": true,
	})
	if err != nil {
		return "", err
	}
	var out struct {
		Data string `json:"data"`
	}
	if err := json.Unmarshal(res, &out); err != nil {
		return "", err
	}
	return out.Data, nil
}

func (t *liveBrowserTab) pushImmediateFrameIfSubscribed(ctx context.Context) {
	if !t.hasSubscribers() {
		return
	}
	t.mu.Lock()
	q := 46
	switch t.qualityTier {
	case "wan":
		q = 34
	case "low_bw":
		q = 28
	case "fast":
		q = 40
	}
	w, h := t.viewportW, t.viewportH
	t.mu.Unlock()
	if b64, err := t.captureJPEG(ctx, q); err == nil && b64 != "" {
		t.publishFrameBytes(b64, w, h)
	}
}

// publishMetadataOnlyIfSubscribed pushes a lightweight ~180-byte metadata-only envelope (Seq=0, Data="")
// so navigation/loading/focus updates reach the client chrome bar immediately WITHOUT re-sending JPEG
// image bytes or stealing in-flight video frame credits.
func (t *liveBrowserTab) publishMetadataOnlyIfSubscribed() {
	t.subMu.RLock()
	if len(t.subscribers) == 0 {
		t.subMu.RUnlock()
		return
	}
	subs := make([]*browserStreamSub, 0, len(t.subscribers))
	for _, s := range t.subscribers {
		subs = append(subs, s)
	}
	t.subMu.RUnlock()

	nowMs := time.Now().UnixMilli()
	t.mu.Lock()
	ctrlMode := t.controlMode
	if ctrlMode == "" {
		ctrlMode = "USER"
	}
	metaEv := &proto.BrowserFrameEvent{
		SessionID:         t.sessionID,
		Seq:               0,
		Width:             t.viewportW,
		Height:            t.viewportH,
		ViewportWidth:     t.viewportW,
		ViewportHeight:    t.viewportH,
		ViewportMode:      t.viewportMode,
		ControlMode:       ctrlMode,
		PageURL:           sanitizeWireBrowserURL(t.currentURL),
		PageTitle:         sanitizeWireBrowserTitle(t.currentTitle),
		FocusedInputKind:  t.focusedInputKind,
		FocusedInputLabel: t.focusedInputLabel,
		HasPasswordField:  t.hasPasswordField,
		CanGoBack:         t.canGoBack,
		CanGoForward:      t.canGoForward,
		IsLoading:         t.isLoading,
		TimestampMs:       nowMs,
	}
	t.mu.Unlock()

	wire, err := json.Marshal(proto.RpcEnvelope{
		Type:         proto.EventBrowserFrame,
		BrowserFrame: metaEv,
		TimestampMs:  nowMs,
	})
	if err != nil || len(wire) == 0 {
		return
	}
	for _, sub := range subs {
		if sub.sendFn != nil {
			_ = sub.sendFn(wire)
		}
	}
}

func (t *liveBrowserTab) subframeContextIDs() []int64 {
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.frameContexts) == 0 {
		return nil
	}
	mf := t.mainFrameID
	out := make([]int64, 0, len(t.frameContexts))
	for cid, fid := range t.frameContexts {
		if cid > 0 && fid != "" && fid != mf {
			out = append(out, cid)
			if len(out) >= 4 {
				break
			}
		}
	}
	return out
}

const deepFocusJS = `(() => {
	const inspectDoc = (doc, depth) => {
		if (!doc || depth > 5) return "";
		let ae = doc.activeElement;
		while (ae && ae.shadowRoot && ae.shadowRoot.activeElement) {
			ae = ae.shadowRoot.activeElement;
		}
		if (!ae) return "";
		const tag = (ae.tagName || "").toUpperCase();
		if (tag === "IFRAME" || tag === "FRAME") {
			try {
				if (ae.contentDocument) {
					const inner = inspectDoc(ae.contentDocument, depth + 1);
					if (inner) return inner;
					return "";
				}
			} catch (_) {}
			return "iframe";
		}
		if (tag === "INPUT") {
			const tp = (ae.type || "text").toLowerCase();
			if (!["hidden","checkbox","radio","submit","button","reset","file","image","range"].includes(tp)) {
				return tp;
			}
		} else if (tag === "TEXTAREA" || ae.isContentEditable) {
			return "text";
		}
		return "";
	};
	return inspectDoc(document, 0);
})()`

func (t *liveBrowserTab) refreshFocusedInputFast(ctx context.Context) string {
	fctx, cancel := context.WithTimeout(ctx, 250*time.Millisecond)
	defer cancel()
	raw, err := t.cdp.Call(fctx, "Runtime.evaluate", map[string]any{
		"expression":    deepFocusJS,
		"returnByValue": true,
	})
	if err != nil {
		return ""
	}
	var evalResp struct {
		Result struct {
			Value string `json:"value"`
		} `json:"result"`
	}
	if json.Unmarshal(raw, &evalResp) != nil {
		return ""
	}
	fKind := evalResp.Result.Value
	if fKind == "iframe" {
		for _, cid := range t.subframeContextIDs() {
			if fctx.Err() != nil {
				break
			}
			sRaw, sErr := t.cdp.Call(fctx, "Runtime.evaluate", map[string]any{
				"expression":    deepFocusJS,
				"contextId":     cid,
				"returnByValue": true,
			})
			if sErr != nil {
				continue
			}
			var subResp struct {
				Result struct {
					Value string `json:"value"`
				} `json:"result"`
			}
			if json.Unmarshal(sRaw, &subResp) == nil && subResp.Result.Value != "" && subResp.Result.Value != "iframe" {
				fKind = subResp.Result.Value
				break
			}
		}
	}
	t.mu.Lock()
	t.focusedInputKind = fKind
	t.mu.Unlock()
	return fKind
}

// tapTargetMayFocusInput reports whether the DOM element at CSS coordinates (x, y) is an <input>,
// <textarea>, contentEditable, <label>, or <iframe> that could receive text focus from a tap.
func (t *liveBrowserTab) tapTargetMayFocusInput(ctx context.Context, x, y float64) bool {
	if t.cdp == nil || t.cdp.IsClosed() || x < 0 || y < 0 {
		return false
	}
	expr := fmt.Sprintf(`(() => {
		let el = document.elementFromPoint(%.1f, %.1f);
		while (el && el.shadowRoot && el.shadowRoot.elementFromPoint) {
			const inner = el.shadowRoot.elementFromPoint(%.1f, %.1f);
			if (!inner || inner === el) break;
			el = inner;
		}
		if (!el) return false;
		const tag = (el.tagName || "").toUpperCase();
		if (tag === "IFRAME" || tag === "FRAME" || tag === "TEXTAREA" || tag === "LABEL") return true;
		if (tag === "INPUT") {
			const tp = (el.type || "text").toLowerCase();
			return !["hidden","checkbox","radio","submit","button","reset","file","image","range"].includes(tp);
		}
		if (el.isContentEditable) return true;
		if (el.closest && el.closest("label,input,textarea,[contenteditable='true'],[contenteditable='']")) return true;
		return false;
	})()`, x, y, x, y)
	pctx, cancel := context.WithTimeout(ctx, 35*time.Millisecond)
	raw, err := t.cdp.Call(pctx, "Runtime.evaluate", map[string]any{
		"expression":    expr,
		"returnByValue": true,
	})
	cancel()
	if err != nil {
		return false
	}
	var resp struct {
		Result struct {
			Value bool `json:"value"`
		} `json:"result"`
	}
	return json.Unmarshal(raw, &resp) == nil && resp.Result.Value
}

// refreshFocusedInputAfterTapAt performs an immediate (~1.5ms) activeElement probe.
// - If an input is already focused, returns immediately.
// - If the tapped point (x, y) is NOT an input/label/iframe (e.g. a button, link, or checkbox), returns
//   immediately in ~2ms instead of sleeping 117ms, and schedules a non-blocking +45ms background check
//   in case a JS click handler opens a modal input asynchronously.
// - Only when (x, y) actually hit an input/label/iframe does it wait brief settle ticks for Blink focus.
func (t *liveBrowserTab) refreshFocusedInputAfterTapAt(ctx context.Context, x, y float64) {
	fctx, cancel := context.WithTimeout(ctx, 45*time.Millisecond)
	fk := t.refreshFocusedInputFast(fctx)
	cancel()
	if fk != "" {
		t.publishMetadataOnlyIfSubscribed()
		return
	}
	if !t.tapTargetMayFocusInput(ctx, x, y) {
		go func() {
			time.Sleep(45 * time.Millisecond)
			if t.cdp == nil || t.cdp.IsClosed() {
				return
			}
			bctx, bcancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
			got := t.refreshFocusedInputFast(bctx)
			bcancel()
			if got != "" {
				t.publishMetadataOnlyIfSubscribed()
			}
		}()
		return
	}
	for _, d := range []time.Duration{8 * time.Millisecond, 18 * time.Millisecond, 32 * time.Millisecond} {
		select {
		case <-ctx.Done():
			return
		case <-time.After(d):
		}
		if fk := t.refreshFocusedInputFast(ctx); fk != "" {
			t.publishMetadataOnlyIfSubscribed()
			return
		}
	}
}

func (t *liveBrowserTab) refreshFocusedInputAfterTap(ctx context.Context) {
	t.refreshFocusedInputAfterTapAt(ctx, -1, -1)
}

func (t *liveBrowserTab) refreshPageMetadata(ctx context.Context) {
	const metaJS = `(() => {
		const inspectFocus = (doc, depth) => {
			if (!doc || depth > 5) return { kind: "", label: "" };
			let ae = doc.activeElement;
			while (ae && ae.shadowRoot && ae.shadowRoot.activeElement) {
				ae = ae.shadowRoot.activeElement;
			}
			if (!ae) return { kind: "", label: "" };
			const tag = (ae.tagName || "").toUpperCase();
			if (tag === "IFRAME" || tag === "FRAME") {
				try {
					if (ae.contentDocument) {
						return inspectFocus(ae.contentDocument, depth + 1);
					}
				} catch (_) {}
				return { kind: "iframe", label: "" };
			}
			if (tag === "INPUT") {
				const tp = (ae.type || "text").toLowerCase();
				if (!["hidden","checkbox","radio","submit","button","reset","file","image","range"].includes(tp)) {
					return { kind: tp, label: ae.placeholder || ae.getAttribute("aria-label") || ae.name || "" };
				}
			} else if (tag === "TEXTAREA" || ae.isContentEditable) {
				return { kind: "text", label: ae.placeholder || ae.getAttribute("aria-label") || "" };
			}
			return { kind: "", label: "" };
		};
		const scanHasPwd = (root, depth) => {
			if (!root || depth > 4) return false;
			try {
				for (const el of root.querySelectorAll('input[type="password"]')) {
					const r = el.getBoundingClientRect();
					if (r.width > 0 && r.height > 0) return true;
				}
				for (const host of root.querySelectorAll('*')) {
					if (host.shadowRoot && scanHasPwd(host.shadowRoot, depth + 1)) return true;
				}
				if (root.querySelectorAll) {
					for (const ifr of root.querySelectorAll('iframe, frame')) {
						try {
							if (ifr.contentDocument && scanHasPwd(ifr.contentDocument, depth + 1)) return true;
						} catch (_) {}
					}
				}
			} catch (_) {}
			return false;
		};
		const f = inspectFocus(document, 0);
		const hasPwd = scanHasPwd(document, 0);
		return JSON.stringify({
			url: location.href || "",
			title: document.title || "",
			focusedInputKind: f.kind,
			focusedInputLabel: (f.label || "").slice(0, 60),
			hasPasswordField: hasPwd
		});
	})()`

	raw, err := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
		"expression":    metaJS,
		"returnByValue": true,
	})
	if err == nil {
		var evalResp struct {
			Result struct {
				Value string `json:"value"`
			} `json:"result"`
		}
		if json.Unmarshal(raw, &evalResp) == nil && evalResp.Result.Value != "" {
			var meta struct {
				URL               string `json:"url"`
				Title             string `json:"title"`
				FocusedInputKind  string `json:"focusedInputKind"`
				FocusedInputLabel string `json:"focusedInputLabel"`
				HasPasswordField  bool   `json:"hasPasswordField"`
			}
			if json.Unmarshal([]byte(evalResp.Result.Value), &meta) == nil {
				if !meta.HasPasswordField || meta.FocusedInputKind == "iframe" {
					for _, cid := range t.subframeContextIDs() {
						if ctx.Err() != nil {
							break
						}
						sRaw, sErr := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
							"expression":    metaJS,
							"contextId":     cid,
							"returnByValue": true,
						})
						if sErr != nil {
							continue
						}
						var subEval struct {
							Result struct {
								Value string `json:"value"`
							} `json:"result"`
						}
						if json.Unmarshal(sRaw, &subEval) != nil || subEval.Result.Value == "" {
							continue
						}
						var subMeta struct {
							FocusedInputKind  string `json:"focusedInputKind"`
							FocusedInputLabel string `json:"focusedInputLabel"`
							HasPasswordField  bool   `json:"hasPasswordField"`
						}
						if json.Unmarshal([]byte(subEval.Result.Value), &subMeta) == nil {
							if subMeta.HasPasswordField {
								meta.HasPasswordField = true
							}
							if meta.FocusedInputKind == "iframe" && subMeta.FocusedInputKind != "" && subMeta.FocusedInputKind != "iframe" {
								meta.FocusedInputKind = subMeta.FocusedInputKind
								meta.FocusedInputLabel = subMeta.FocusedInputLabel
							}
						}
					}
				}
				t.mu.Lock()
				if meta.URL != "" && meta.URL != "about:blank" && !strings.HasPrefix(meta.URL, "data:text/html,") {
					t.currentURL = meta.URL
				}
				if meta.Title != "" && !strings.HasPrefix(meta.Title, "milo-init-boot") && !strings.HasPrefix(meta.Title, "milo-win-") {
					t.currentTitle = meta.Title
				}
				t.focusedInputKind = meta.FocusedInputKind
				t.focusedInputLabel = meta.FocusedInputLabel
				t.hasPasswordField = meta.HasPasswordField
				t.mu.Unlock()
			}
		}
	}

	if hRaw, hErr := t.cdp.Call(ctx, "Page.getNavigationHistory", nil); hErr == nil {
		var hist struct {
			CurrentIndex int               `json:"currentIndex"`
			Entries      []json.RawMessage `json:"entries"`
		}
		if json.Unmarshal(hRaw, &hist) == nil {
			t.mu.Lock()
			t.canGoBack = hist.CurrentIndex > 0
			t.canGoForward = hist.CurrentIndex >= 0 && hist.CurrentIndex < len(hist.Entries)-1
			t.mu.Unlock()
		}
	}
}

func (t *liveBrowserTab) snapshotState(includeFrame bool, ctx context.Context) BrowserTakeoverState {
	t.mu.Lock()
	ctrlMode := t.controlMode
	if ctrlMode == "" {
		ctrlMode = "USER"
	}
	st := BrowserTakeoverState{
		SessionID:         t.sessionID,
		PageURL:           sanitizeWireBrowserURL(t.currentURL),
		PageTitle:         sanitizeWireBrowserTitle(t.currentTitle),
		ViewportMode:      t.viewportMode,
		ControlMode:       ctrlMode,
		ViewportWidth:     t.viewportW,
		ViewportHeight:    t.viewportH,
		FocusedInputKind:  t.focusedInputKind,
		FocusedInputLabel: t.focusedInputLabel,
		HasPasswordField:  t.hasPasswordField,
		CanGoBack:         t.canGoBack,
		CanGoForward:      t.canGoForward,
		IsLoading:         t.isLoading,
	}
	lf := t.latestFrame
	lraw := t.latestRawJPEG
	t.mu.Unlock()

	if includeFrame {
		if lf != nil && (lf.Data != "" || len(lraw) > 0) && time.Now().UnixMilli()-lf.TimestampMs < 1500 {
			b64 := lf.Data
			if b64 == "" && len(lraw) > 0 {
				b64 = base64.StdEncoding.EncodeToString(lraw)
			}
			st.FrameBase64 = b64
			st.FrameWidth = lf.Width
			st.FrameHeight = lf.Height
			st.Seq = lf.Seq
		} else if ctx != nil {
			if b64, err := t.captureJPEG(ctx, 64); err == nil && b64 != "" {
				st.FrameBase64 = b64
				st.FrameWidth = st.ViewportWidth
				st.FrameHeight = st.ViewportHeight
				st.Seq = globalBrowserFrameSeq.Add(1)
				t.frameSeq.Store(st.Seq)
				t.mu.Lock()
				t.latestFrame = &proto.BrowserFrameEvent{
					SessionID:         t.sessionID,
					Seq:               st.Seq,
					Data:              b64,
					Width:             st.FrameWidth,
					Height:            st.FrameHeight,
					ViewportWidth:     st.ViewportWidth,
					ViewportHeight:    st.ViewportHeight,
					ViewportMode:      st.ViewportMode,
					ControlMode:       st.ControlMode,
					PageURL:           st.PageURL,
					PageTitle:         st.PageTitle,
					FocusedInputKind:  st.FocusedInputKind,
					FocusedInputLabel: st.FocusedInputLabel,
					HasPasswordField:  st.HasPasswordField,
					CanGoBack:         st.CanGoBack,
					CanGoForward:      st.CanGoForward,
					IsLoading:         st.IsLoading,
					TimestampMs:       time.Now().UnixMilli(),
				}
				t.mu.Unlock()
			}
		}
	}
	return st
}

// startAsyncNavigate dispatches Page.navigate in the background guarded by navGen so interactive
// RPCs (attach / navigate / goto) return in <5ms instead of blocking on slow remote HTTP TTFB.
func (t *liveBrowserTab) startAsyncNavigate(normURL string) {
	gen := t.navGen.Add(1)
	t.mu.Lock()
	t.isLoading = true
	t.currentURL = normURL
	t.mu.Unlock()
	t.publishMetadataOnlyIfSubscribed()

	go func() {
		t.opMu.Lock()
		defer t.opMu.Unlock()
		if t.navGen.Load() != gen || t.cdp == nil || t.cdp.IsClosed() {
			return
		}
		nctx, cancel := context.WithTimeout(context.Background(), 16*time.Second)
		_, err := t.cdp.Call(nctx, "Page.navigate", map[string]any{"url": normURL})
		cancel()
		if err != nil && t.navGen.Load() == gen {
			t.mu.Lock()
			t.isLoading = false
			t.mu.Unlock()
			t.publishMetadataOnlyIfSubscribed()
			return
		}
		t.nudgeX11StreamFrames(60*time.Millisecond, 220*time.Millisecond, 550*time.Millisecond)
		t.triggerAsyncMetadataRefresh(260 * time.Millisecond)
	}()
}

// navigateAndSettle navigates the persistent tab and waits briefly for initial render.
func (t *liveBrowserTab) navigateAndSettle(ctx context.Context, rawURL string, waitLoad bool) error {
	t.navGen.Add(1)
	t.opMu.Lock()
	defer t.opMu.Unlock()

	t.mu.Lock()
	t.isLoading = true
	t.currentURL = rawURL
	t.mu.Unlock()

	if _, err := t.cdp.Call(ctx, "Page.navigate", map[string]any{"url": rawURL}); err != nil {
		return err
	}
	if !waitLoad {
		// Fast non-blocking path for live interactive takeover: wait just enough for first paint, then stream!
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(180 * time.Millisecond):
		}
		t.refreshPageMetadata(ctx)
		return nil
	}

	// Wait up to 4.5s for DOM ready + paint settle without stalling slow ad/analytics trackers.
	deadline := time.Now().Add(4500 * time.Millisecond)
	for time.Now().Before(deadline) {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(120 * time.Millisecond):
		}
		res, err := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
			"expression":    `document.readyState`,
			"returnByValue": true,
		})
		if err == nil {
			var rs struct {
				Result struct {
					Value string `json:"value"`
				} `json:"result"`
			}
			if json.Unmarshal(res, &rs) == nil && (rs.Result.Value == "interactive" || rs.Result.Value == "complete") {
				if rs.Result.Value == "complete" {
					break
				}
				// Give SPA frameworks a brief settle window after DOM interactive.
				select {
				case <-ctx.Done():
				case <-time.After(350 * time.Millisecond):
				}
				break
			}
		}
	}
	t.mu.Lock()
	t.isLoading = false
	t.mu.Unlock()
	t.refreshPageMetadata(ctx)
	return nil
}

type pageDOMSnapshot struct {
	URL                 string   `json:"url"`
	Title               string   `json:"title"`
	Text                string   `json:"text"`
	Links               []string `json:"links"`
	InteractiveElements []string `json:"interactiveElements"`
	LoginWallDetected   bool     `json:"loginWallDetected"`
	LoginWallReasons    []string `json:"loginWallReasons,omitempty"`
}

func (t *liveBrowserTab) extractDOMSnapshot(ctx context.Context) (pageDOMSnapshot, error) {
	const extractJS = `(() => {
		const url = location.href || "";
		const title = document.title || "";
		const text = ((document.body && document.body.innerText) ? document.body.innerText : "").replace(/\s+\n/g, "\n").trim().slice(0, 9500);
		const links = [];
		const seenLinks = new Set();
		for (const a of document.querySelectorAll('a[href]')) {
			const href = a.href || "";
			if (!/^https?:\/\//i.test(href) || seenLinks.has(href)) continue;
			seenLinks.add(href);
			const lbl = (a.innerText || a.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().slice(0, 50);
			links.push(lbl ? ('[' + lbl + '](' + href + ')') : href);
			if (links.length >= 20) break;
		}
		const elems = [];
		const nodes = document.querySelectorAll('button, a[href], input, textarea, select, [role="button"]');
		for (const el of nodes) {
			const r = el.getBoundingClientRect();
			if (r.width < 4 || r.height < 4) continue;
			const tag = el.tagName.toLowerCase();
			let sel = tag;
			if (el.id && /^[A-Za-z_][A-Za-z0-9_-]*$/.test(el.id)) sel = '#' + el.id;
			else if (el.getAttribute('name')) sel = tag + '[name="' + el.getAttribute('name').replace(/"/g, '\\"') + '"]';
			else if (el.getAttribute('type')) sel = tag + '[type="' + el.getAttribute('type') + '"]';
			const elType = (el.getAttribute('type') || '').toLowerCase();
			const autoComp = (el.getAttribute('autocomplete') || '').toLowerCase();
			const isSensitiveInput = elType === 'password' || /(password|one-time-code|cc-number|cc-csc)/i.test(autoComp);
			const safeVal = isSensitiveInput ? '' : (el.value || '');
			const lbl = (el.innerText || el.placeholder || el.getAttribute('aria-label') || safeVal).replace(/\s+/g, ' ').trim().slice(0, 44);
			elems.push(sel + (lbl ? (' -> ' + lbl) : ''));
			if (elems.length >= 25) break;
		}
		const reasons = [];
		for (const p of document.querySelectorAll('input[type="password"]')) {
			const r = p.getBoundingClientRect();
			if (r.width > 0 && r.height > 0) { reasons.push("检测到密码输入框"); break; }
		}
		for (const ifr of document.querySelectorAll('iframe, frame')) {
			const r = ifr.getBoundingClientRect();
			if (r.width < 40 || r.height < 40) continue;
			const src = (ifr.getAttribute('src') || ifr.src || '') + ' ' + (ifr.id || '') + ' ' + (ifr.name || '');
			if (/(ptlogin|login|signin|oauth|passport|sso|captcha|tcaptcha|geetest|recaptcha|hcaptcha|turnstile|verify)/i.test(src)) {
				reasons.push("检测到内嵌登录/安全验证框");
				break;
			}
			try {
				if (ifr.contentDocument && ifr.contentDocument.querySelector('input[type="password"]')) {
					reasons.push("检测到内嵌密码输入框");
					break;
				}
			} catch (_) {}
		}
		if (/\/(login|signin|sign-in|auth|oauth|passport|sso|verify|ptlogin)/i.test(url)) {
			reasons.push("当前处于登录/认证路径");
		}
		if (/(扫码登录|微信登录|短信验证码|验证码|请登录|Sign in|Log in|Two-Factor|2FA|CAPTCHA|Verify you are human)/i.test(text.slice(0, 2000))) {
			reasons.push("页面包含登录/扫码/人机验证提示");
		}
		return JSON.stringify({
			url, title, text, links,
			interactiveElements: elems,
			loginWallDetected: reasons.length > 0,
			loginWallReasons: reasons
		});
	})()`

	raw, err := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
		"expression":    extractJS,
		"returnByValue": true,
	})
	if err != nil {
		return pageDOMSnapshot{}, err
	}
	var evalResp struct {
		Result struct {
			Value string `json:"value"`
		} `json:"result"`
	}
	if err := json.Unmarshal(raw, &evalResp); err != nil || evalResp.Result.Value == "" {
		return pageDOMSnapshot{}, errors.New("empty dom snapshot")
	}
	var snap pageDOMSnapshot
	if err := json.Unmarshal([]byte(evalResp.Result.Value), &snap); err != nil {
		return pageDOMSnapshot{}, err
	}
	if !isBlankOrInitBrowserURL(snap.URL) {
		if _, vErr := t.checkTabPublicURL(ctx, snap.URL); vErr != nil {
			_, _ = t.cdp.Call(ctx, "Page.navigate", map[string]any{"url": "about:blank"})
			t.mu.Lock()
			t.currentURL = "about:blank"
			t.currentTitle = ""
			t.mu.Unlock()
			return pageDOMSnapshot{}, fmt.Errorf("已拦截受限内网/本地重定向地址: %w", vErr)
		}
	}
	t.mu.Lock()
	if !isBlankOrInitBrowserURL(snap.URL) {
		t.currentURL = snap.URL
	}
	if snap.Title != "" && !isInitBrowserTitle(snap.Title) {
		t.currentTitle = snap.Title
	}
	t.mu.Unlock()
	return snap, nil
}

func (t *liveBrowserTab) refreshVisualViewportFast(ctx context.Context) {
	if t.cdp == nil || t.cdp.IsClosed() {
		return
	}
	mctx, cancel := context.WithTimeout(ctx, 45*time.Millisecond)
	raw, err := t.cdp.Call(mctx, "Page.getLayoutMetrics", nil)
	cancel()
	if err != nil {
		return
	}
	var lm struct {
		CSSVisualViewport struct {
			OffsetX     float64 `json:"offsetX"`
			OffsetY     float64 `json:"offsetY"`
			ClientWidth float64 `json:"clientWidth"`
			ClientHeight float64 `json:"clientHeight"`
		} `json:"cssVisualViewport"`
	}
	if json.Unmarshal(raw, &lm) == nil && lm.CSSVisualViewport.ClientWidth > 0 && lm.CSSVisualViewport.ClientHeight > 0 {
		t.mu.Lock()
		t.cssOffsetX = lm.CSSVisualViewport.OffsetX
		t.cssOffsetY = lm.CSSVisualViewport.OffsetY
		t.cssVisualW = lm.CSSVisualViewport.ClientWidth
		t.cssVisualH = lm.CSSVisualViewport.ClientHeight
		t.mu.Unlock()
	}
}

func (t *liveBrowserTab) mapNormalizedToCSS(nx, ny float64) (float64, float64) {
	if nx < 0 {
		nx = 0
	} else if nx > 1 {
		nx = 1
	}
	if ny < 0 {
		ny = 0
	} else if ny > 1 {
		ny = 1
	}
	t.mu.Lock()
	ox, oy := t.cssOffsetX, t.cssOffsetY
	cw, ch := t.cssVisualW, t.cssVisualH
	if cw <= 0 {
		cw = float64(t.viewportW)
	}
	if ch <= 0 {
		ch = float64(t.viewportH)
	}
	t.mu.Unlock()
	return ox + nx*cw, oy + ny*ch
}

// resetDanglingPointerLocked clears any wedged active touch point or pressed mouse button on Chromium
// before starting a discrete tap/drag, preventing a single dropped touchEnd packet from poisoning all future taps.
func (t *liveBrowserTab) resetDanglingPointerLocked(ctx context.Context, mode string) {
	if !t.touchActive {
		return
	}
	t.touchActive = false
	rctx, cancel := context.WithTimeout(ctx, 60*time.Millisecond)
	defer cancel()
	if mode == "MOBILE" {
		_, _ = t.cdp.Call(rctx, "Input.dispatchTouchEvent", map[string]any{
			"type":        "touchCancel",
			"touchPoints": []map[string]any{},
		})
	} else {
		_, _ = t.cdp.Call(rctx, "Input.dispatchMouseEvent", map[string]any{
			"type":       "mouseReleased",
			"x":          t.touchStartX,
			"y":          t.touchStartY,
			"button":     "left",
			"buttons":    0,
			"clickCount": 1,
		})
	}
}

type tapClickProbeState struct {
	valid      bool
	clickSeq   int64
	touchPDSeq int64
	url        string
	skipMouse  bool
}

func (t *liveBrowserTab) preTapClickProbe(ctx context.Context, x, y float64) tapClickProbeState {
	if t.cdp == nil || t.cdp.IsClosed() {
		return tapClickProbeState{}
	}
	pctx, cancel := context.WithTimeout(ctx, 40*time.Millisecond)
	defer cancel()
	expr := fmt.Sprintf(`(() => {
		const el = document.elementFromPoint(%f, %f);
		const tag = el && el.tagName ? el.tagName.toUpperCase() : "";
		let disabled = false;
		try { disabled = !!(el && (el.matches(':disabled') || (el.closest && el.closest(':disabled')))); } catch (_) {}
		return {
			c: window.__miloClickSeq || 0,
			pd: window.__miloTouchPDSeq || 0,
			u: location.href || "",
			skip: tag === "IFRAME" || tag === "FRAME" || disabled
		};
	})()`, x, y)
	raw, err := t.cdp.Call(pctx, "Runtime.evaluate", map[string]any{
		"expression":    expr,
		"returnByValue": true,
	})
	if err != nil {
		return tapClickProbeState{}
	}
	var resp struct {
		Result struct {
			Value struct {
				C    int64  `json:"c"`
				PD   int64  `json:"pd"`
				U    string `json:"u"`
				Skip bool   `json:"skip"`
			} `json:"value"`
		} `json:"result"`
	}
	if json.Unmarshal(raw, &resp) != nil {
		return tapClickProbeState{}
	}
	return tapClickProbeState{
		valid:      true,
		clickSeq:   resp.Result.Value.C,
		touchPDSeq: resp.Result.Value.PD,
		url:        resp.Result.Value.U,
		skipMouse:  resp.Result.Value.Skip,
	}
}

// ensureTapClickSynthesized verifies that a MOBILE touchStart+touchEnd tap actually synthesized a DOM click
// (unless touchstart/touchend called preventDefault(), navigated the document, or targeted an iframe/disabled control).
// On headless Linux/Ozone builds where GestureTap -> click synthesis is occasionally dropped, this dispatches
// a single hardware-equivalent mouse click at (x, y) with zero double-click risk.
func (t *liveBrowserTab) ensureTapClickSynthesized(ctx context.Context, pre tapClickProbeState, x, y float64) {
	if !pre.valid || pre.skipMouse || t.cdp == nil || t.cdp.IsClosed() {
		return
	}
	pctx, cancel := context.WithTimeout(ctx, 45*time.Millisecond)
	raw, err := t.cdp.Call(pctx, "Runtime.evaluate", map[string]any{
		"expression":    `({ c: window.__miloClickSeq || 0, pd: window.__miloTouchPDSeq || 0, u: location.href || "" })`,
		"returnByValue": true,
	})
	cancel()
	if err != nil {
		return
	}
	var post struct {
		Result struct {
			Value struct {
				C  int64  `json:"c"`
				PD int64  `json:"pd"`
				U  string `json:"u"`
			} `json:"value"`
		} `json:"result"`
	}
	if json.Unmarshal(raw, &post) != nil {
		return
	}
	if post.Result.Value.C > pre.clickSeq || post.Result.Value.PD > pre.touchPDSeq || post.Result.Value.U != pre.url {
		return
	}
	t.touchMu.Lock()
	_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y})
	_, err = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mousePressed", "x": x, "y": y, "button": "left", "buttons": 1, "clickCount": 1})
	if err == nil {
		time.Sleep(2 * time.Millisecond)
		_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseReleased", "x": x, "y": y, "button": "left", "buttons": 0, "clickCount": 1})
	}
	t.touchMu.Unlock()
}

func (t *liveBrowserTab) handleInput(ctx context.Context, p BrowserTakeoverInputParams, validateNavURL func(string) (string, error)) (BrowserTakeoverState, error) {
	t.mu.Lock()
	mode := t.viewportMode
	vw := float64(t.viewportW)
	vh := float64(t.viewportH)
	useX11 := t.x11Mode && t.x11Host != nil && t.x11Host.isAlive()
	t.mu.Unlock()

	if useX11 {
		if st, handled, err := t.handleX11Input(ctx, p, vw, vh); handled {
			return st, err
		}
	}

	act := strings.ToLower(strings.TrimSpace(p.Action))

	// Refresh live CSS visual viewport on discrete pointer starts/taps so non-mobile-meta (980px)
	// and custom-width (e.g. width=750) pages map [0..1] taps 1:1 onto the exact rendered pixel.
	switch act {
	case "tap", "click", "touchstart", "mousedown", "drag":
		t.refreshVisualViewportFast(ctx)
	}

	// Fast-path: live native touch streaming (1:1 finger tracking, native Chrome momentum fling,
	// inner scroll containers, live sliders, and zero-lag taps) serialized by touchMu without blocking on nav/screenshots.
	switch act {
	case "touchstart":
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		t.touchMu.Lock()
		t.resetDanglingPointerLocked(ctx, mode)
		t.touchActive = true
		t.touchStartX = x
		t.touchStartY = y
		t.touchMaxDist = 0
		var err error
		if mode == "MOBILE" {
			_, err = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
				"type": "touchStart",
				"touchPoints": []map[string]any{{
					"x": x, "y": y, "radiusX": 8, "radiusY": 8, "force": 1, "id": 1,
				}},
			})
		} else {
			_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y})
			_, err = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mousePressed", "x": x, "y": y, "button": "left", "buttons": 1, "clickCount": 1})
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		return t.snapshotState(false, nil), nil

	case "touchmove":
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		t.touchMu.Lock()
		if !t.touchActive {
			t.touchMu.Unlock()
			return t.snapshotState(false, nil), nil
		}
		dist := math.Hypot(x-t.touchStartX, y-t.touchStartY)
		if dist > t.touchMaxDist {
			t.touchMaxDist = dist
		}
		var err error
		if mode == "MOBILE" {
			_, err = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
				"type": "touchMove",
				"touchPoints": []map[string]any{{
					"x": x, "y": y, "radiusX": 8, "radiusY": 8, "force": 1, "id": 1,
				}},
			})
		} else {
			_, err = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y, "button": "left", "buttons": 1})
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		return t.snapshotState(false, nil), nil

	case "touchend":
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		t.touchMu.Lock()
		if !t.touchActive {
			t.touchMu.Unlock()
			return t.snapshotState(false, nil), nil
		}
		dist := math.Hypot(x-t.touchStartX, y-t.touchStartY)
		if dist > t.touchMaxDist {
			t.touchMaxDist = dist
		}
		wasTap := t.touchMaxDist < 14.0
		t.touchActive = false
		t.touchMu.Unlock()

		var pre tapClickProbeState
		if wasTap && mode == "MOBILE" {
			pre = t.preTapClickProbe(ctx, x, y)
		}
		t.touchMu.Lock()
		var err error
		if mode == "MOBILE" {
			_, err = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
				"type":        "touchEnd",
				"touchPoints": []map[string]any{},
			})
		} else {
			_, err = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseReleased", "x": x, "y": y, "button": "left", "buttons": 0, "clickCount": 1})
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		if wasTap {
			if mode == "MOBILE" {
				t.ensureTapClickSynthesized(ctx, pre, x, y)
			}
			t.refreshFocusedInputAfterTapAt(ctx, x, y)
			t.triggerAsyncMetadataRefresh(200 * time.Millisecond)
		} else {
			t.scheduleSettleFrame(260 * time.Millisecond)
		}
		return t.snapshotState(false, nil), nil

	case "touchcancel":
		t.touchMu.Lock()
		wasActive := t.touchActive
		t.touchActive = false
		if wasActive {
			if mode == "MOBILE" {
				_, _ = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
					"type":        "touchCancel",
					"touchPoints": []map[string]any{},
				})
			} else {
				_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseReleased", "x": t.touchStartX, "y": t.touchStartY, "button": "left", "buttons": 0, "clickCount": 1})
			}
		}
		t.touchMu.Unlock()
		return t.snapshotState(false, nil), nil

	case "scroll":
		// Ultra-fast 60Hz inertial scroll path (mouseWheel works on both main page and inner overflow
		// containers under (x,y) with zero touch-slop and zero opMu contention).
		nx, ny := p.X, p.Y
		if nx == 0 && ny == 0 {
			nx, ny = 0.5, 0.5
		}
		x, y := t.mapNormalizedToCSS(nx, ny)
		t.touchMu.Lock()
		_, err := t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
			"type":   "mouseWheel",
			"x":      x,
			"y":      y,
			"deltaX": p.DeltaX,
			"deltaY": p.DeltaY,
		})
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		t.scheduleSettleFrame(280 * time.Millisecond)
		return t.snapshotState(false, nil), nil

	case "tap", "click":
		// Fast-path atomic tap (~9ms total instead of 76ms blocking opMu!).
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		var pre tapClickProbeState
		if mode == "MOBILE" {
			pre = t.preTapClickProbe(ctx, x, y)
		}
		t.touchMu.Lock()
		t.resetDanglingPointerLocked(ctx, mode)
		var err error
		if mode == "MOBILE" {
			_, err = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
				"type": "touchStart",
				"touchPoints": []map[string]any{{
					"x": x, "y": y, "radiusX": 8, "radiusY": 8, "force": 1, "id": 1,
				}},
			})
			if err == nil {
				time.Sleep(2 * time.Millisecond)
				_, err = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
					"type":        "touchEnd",
					"touchPoints": []map[string]any{},
				})
			}
		} else {
			_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y})
			_, err = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mousePressed", "x": x, "y": y, "button": "left", "buttons": 1, "clickCount": 1})
			if err == nil {
				time.Sleep(2 * time.Millisecond)
				_, err = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseReleased", "x": x, "y": y, "button": "left", "buttons": 0, "clickCount": 1})
			}
		}
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		if mode == "MOBILE" {
			t.ensureTapClickSynthesized(ctx, pre, x, y)
		}
		t.refreshFocusedInputAfterTapAt(ctx, x, y)
		t.triggerAsyncMetadataRefresh(200 * time.Millisecond)
		return t.snapshotState(false, nil), nil

	case "mousedown":
		// Mouse left-button drag path for Muse's 👆 text-selection / precision-drag mode.
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		t.touchMu.Lock()
		t.resetDanglingPointerLocked(ctx, "DESKTOP")
		t.touchActive = true
		t.touchStartX = x
		t.touchStartY = y
		t.touchMaxDist = 0
		_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y})
		_, err := t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mousePressed", "x": x, "y": y, "button": "left", "buttons": 1, "clickCount": 1})
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		return t.snapshotState(false, nil), nil

	case "mousemove":
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		t.touchMu.Lock()
		if !t.touchActive {
			t.touchMu.Unlock()
			return t.snapshotState(false, nil), nil
		}
		dist := math.Hypot(x-t.touchStartX, y-t.touchStartY)
		if dist > t.touchMaxDist {
			t.touchMaxDist = dist
		}
		_, err := t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x, "y": y, "button": "left", "buttons": 1})
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		return t.snapshotState(false, nil), nil

	case "mouseup":
		x, y := t.mapNormalizedToCSS(p.X, p.Y)
		t.touchMu.Lock()
		if !t.touchActive {
			t.touchMu.Unlock()
			return t.snapshotState(false, nil), nil
		}
		wasTap := t.touchMaxDist < 10.0
		t.touchActive = false
		_, err := t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseReleased", "x": x, "y": y, "button": "left", "buttons": 0, "clickCount": 1})
		t.touchMu.Unlock()
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		if wasTap {
			t.refreshFocusedInputAfterTapAt(ctx, x, y)
			t.triggerAsyncMetadataRefresh(180 * time.Millisecond)
		} else {
			t.scheduleSettleFrame(280 * time.Millisecond)
		}
		return t.snapshotState(false, nil), nil

	case "text", "type", "paste":
		if p.Text != "" {
			t.touchMu.Lock()
			_, err := t.cdp.Call(ctx, "Input.insertText", map[string]any{"text": p.Text})
			t.touchMu.Unlock()
			if err != nil {
				return BrowserTakeoverState{}, err
			}
			if act == "paste" {
				t.triggerAsyncMetadataRefresh(120 * time.Millisecond)
			}
			t.scheduleSettleFrame(260 * time.Millisecond)
		}
		return t.snapshotState(false, nil), nil

	case "key":
		count := p.Repeat
		if count <= 0 {
			count = 1
		}
		if count > 64 {
			count = 64
		}
		t.touchMu.Lock()
		var keyErr error
		for i := 0; i < count; i++ {
			if err := t.dispatchNamedKey(ctx, p.Key); err != nil {
				keyErr = err
				break
			}
		}
		t.touchMu.Unlock()
		if keyErr != nil {
			return BrowserTakeoverState{}, keyErr
		}
		if strings.EqualFold(strings.TrimSpace(p.Key), "enter") || strings.EqualFold(strings.TrimSpace(p.Key), "tab") {
			t.triggerAsyncMetadataRefresh(120 * time.Millisecond)
		}
		t.scheduleSettleFrame(260 * time.Millisecond)
		return t.snapshotState(false, nil), nil

	case "copyselection", "copy":
		const copyJS = `(() => {
			try {
				let txt = "";
				const sel = window.getSelection ? window.getSelection() : null;
				if (sel && sel.toString) txt = sel.toString();
				if (!txt) {
					let ae = document.activeElement;
					while (ae && ae.shadowRoot && ae.shadowRoot.activeElement) {
						ae = ae.shadowRoot.activeElement;
					}
					if (ae && typeof ae.value === "string" && typeof ae.selectionStart === "number" && typeof ae.selectionEnd === "number" && ae.selectionEnd > ae.selectionStart) {
						txt = ae.value.slice(ae.selectionStart, ae.selectionEnd);
					}
				}
				return txt || "";
			} catch (_) { return ""; }
		})()`
		rawSel, err := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
			"expression":    copyJS,
			"returnByValue": true,
		})
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		var evalResp struct {
			Result struct {
				Value string `json:"value"`
			} `json:"result"`
		}
		_ = json.Unmarshal(rawSel, &evalResp)
		st := t.snapshotState(false, nil)
		st.SelectedText = evalResp.Result.Value
		return st, nil

	case "navigate", "goto":
		normURL, err := validateNavURL(p.URL)
		if err != nil {
			return BrowserTakeoverState{}, err
		}
		t.startAsyncNavigate(normURL)
		return t.snapshotState(false, nil), nil
	}

	t.opMu.Lock()
	defer t.opMu.Unlock()

	switch act {
	case "drag":
		x1, y1 := t.mapNormalizedToCSS(p.X, p.Y)
		x2, y2 := t.mapNormalizedToCSS(p.X2, p.Y2)
		t.touchMu.Lock()
		t.resetDanglingPointerLocked(ctx, mode)
		t.touchMu.Unlock()
		steps := clampInt(p.Steps, 4, 24)
		if p.Steps == 0 {
			steps = 10
		}
		durMs := clampInt(p.DurationMs, 60, 1200)
		if p.DurationMs == 0 {
			durMs = 200
		}
		stepDelay := time.Duration(durMs/steps) * time.Millisecond

		if mode == "MOBILE" {
			_, _ = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
				"type": "touchStart",
				"touchPoints": []map[string]any{{
					"x": x1, "y": y1, "radiusX": 8, "radiusY": 8, "force": 1, "id": 1,
				}},
			})
			for i := 1; i <= steps; i++ {
				f := float64(i) / float64(steps)
				cx := x1 + (x2-x1)*f
				cy := y1 + (y2-y1)*f
				_, _ = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
					"type": "touchMove",
					"touchPoints": []map[string]any{{
						"x": cx, "y": cy, "radiusX": 8, "radiusY": 8, "force": 1, "id": 1,
					}},
				})
				time.Sleep(stepDelay)
			}
			_, _ = t.cdp.Call(ctx, "Input.dispatchTouchEvent", map[string]any{
				"type":        "touchEnd",
				"touchPoints": []map[string]any{},
			})
		} else {
			_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": x1, "y": y1})
			_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mousePressed", "x": x1, "y": y1, "button": "left", "clickCount": 1})
			for i := 1; i <= steps; i++ {
				f := float64(i) / float64(steps)
				cx := x1 + (x2-x1)*f
				cy := y1 + (y2-y1)*f
				_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseMoved", "x": cx, "y": cy, "buttons": 1})
				time.Sleep(stepDelay)
			}
			_, _ = t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{"type": "mouseReleased", "x": x2, "y": y2, "button": "left", "clickCount": 1})
		}
		t.scheduleSettleFrame(260 * time.Millisecond)

	case "back":
		if hRaw, err := t.cdp.Call(ctx, "Page.getNavigationHistory", nil); err == nil {
			var hist struct {
				CurrentIndex int `json:"currentIndex"`
				Entries      []struct {
					ID int `json:"id"`
				} `json:"entries"`
			}
			if json.Unmarshal(hRaw, &hist) == nil && hist.CurrentIndex > 0 && hist.CurrentIndex <= len(hist.Entries) {
				_, _ = t.cdp.Call(ctx, "Page.navigateToHistoryEntry", map[string]any{
					"entryId": hist.Entries[hist.CurrentIndex-1].ID,
				})
				t.scheduleSettleFrame(180 * time.Millisecond)
			}
		}

	case "forward":
		if hRaw, err := t.cdp.Call(ctx, "Page.getNavigationHistory", nil); err == nil {
			var hist struct {
				CurrentIndex int `json:"currentIndex"`
				Entries      []struct {
					ID int `json:"id"`
				} `json:"entries"`
			}
			if json.Unmarshal(hRaw, &hist) == nil && hist.CurrentIndex >= 0 && hist.CurrentIndex < len(hist.Entries)-1 {
				_, _ = t.cdp.Call(ctx, "Page.navigateToHistoryEntry", map[string]any{
					"entryId": hist.Entries[hist.CurrentIndex+1].ID,
				})
				t.scheduleSettleFrame(180 * time.Millisecond)
			}
		}

	case "reload":
		_, _ = t.cdp.Call(ctx, "Page.reload", map[string]any{"ignoreCache": false})
		t.scheduleSettleFrame(200 * time.Millisecond)

	default:
		return BrowserTakeoverState{}, fmt.Errorf("不支持的交互动作: %q", p.Action)
	}

	return t.snapshotState(false, nil), nil
}

func (t *liveBrowserTab) dispatchNamedKey(ctx context.Context, keyName string) error {
	return dispatchNamedKeyOnCDP(ctx, t.cdp, keyName)
}

func dispatchNamedKeyOnCDP(ctx context.Context, cdp *cdpConn, keyName string) error {
	if cdp == nil || cdp.IsClosed() {
		return errors.New("cdp closed")
	}
	type keySpec struct {
		key  string
		code string
		vk   int
		text string
	}
	specs := map[string]keySpec{
		"enter":      {key: "Enter", code: "Enter", vk: 13, text: "\r"},
		"return":     {key: "Enter", code: "Enter", vk: 13, text: "\r"},
		"backspace":  {key: "Backspace", code: "Backspace", vk: 8},
		"delete":     {key: "Delete", code: "Delete", vk: 46},
		"tab":        {key: "Tab", code: "Tab", vk: 9},
		"escape":     {key: "Escape", code: "Escape", vk: 27},
		"arrowup":    {key: "ArrowUp", code: "ArrowUp", vk: 38},
		"arrowdown":  {key: "ArrowDown", code: "ArrowDown", vk: 40},
		"arrowleft":  {key: "ArrowLeft", code: "ArrowLeft", vk: 37},
		"arrowright": {key: "ArrowRight", code: "ArrowRight", vk: 39},
		"space":      {key: " ", code: "Space", vk: 32, text: " "},
	}
	sp, ok := specs[strings.ToLower(strings.TrimSpace(keyName))]
	if !ok {
		if len([]rune(keyName)) == 1 {
			_, err := cdp.Call(ctx, "Input.insertText", map[string]any{"text": keyName})
			return err
		}
		return fmt.Errorf("unsupported key: %q", keyName)
	}
	down := map[string]any{
		"type":                  "keyDown",
		"key":                   sp.key,
		"code":                  sp.code,
		"windowsVirtualKeyCode": sp.vk,
		"nativeVirtualKeyCode":  sp.vk,
	}
	if sp.text != "" {
		down["text"] = sp.text
		down["unmodifiedText"] = sp.text
	}
	if _, err := cdp.Call(ctx, "Input.dispatchKeyEvent", down); err != nil {
		return err
	}
	_, err := cdp.Call(ctx, "Input.dispatchKeyEvent", map[string]any{
		"type":                  "keyUp",
		"key":                   sp.key,
		"code":                  sp.code,
		"windowsVirtualKeyCode": sp.vk,
		"nativeVirtualKeyCode":  sp.vk,
	})
	return err
}

// fillCredentials injects sensitive login values straight into DOM inputs in memory.
// Values are NEVER logged, NEVER persisted, and NEVER returned to any LLM.
func (t *liveBrowserTab) fillCredentials(ctx context.Context, p BrowserFillCredentialsParams) (map[string]any, error) {
	t.opMu.Lock()
	defer t.opMu.Unlock()

	payloadJSON, err := json.Marshal(struct {
		Username   string `json:"u"`
		Password   string `json:"p"`
		OTP        string `json:"o"`
		AutoSubmit bool   `json:"s"`
	}{
		Username:   p.Username,
		Password:   p.Password,
		OTP:        p.OTP,
		AutoSubmit: p.AutoSubmit,
	})
	if err != nil {
		return nil, err
	}

	expr := fmt.Sprintf(`((cfg) => {
		const setVal = (el, val) => {
			if (!el) return false;
			const win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
			const desc = Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value');
			el.focus();
			if (desc && desc.set) desc.set.call(el, val); else el.value = val;
			el.dispatchEvent(new win.Event('input', { bubbles: true }));
			el.dispatchEvent(new win.Event('change', { bubbles: true }));
			return true;
		};
		const isVisible = (el) => {
			if (!el || el.disabled || el.readOnly) return false;
			const win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
			const r = el.getBoundingClientRect();
			const st = win.getComputedStyle(el);
			return r.width > 4 && r.height > 4 && st.visibility !== 'hidden' && st.display !== 'none';
		};
		const collectInputs = (root, out, depth) => {
			if (!root || depth > 4) return;
			try {
				for (const el of root.querySelectorAll('input')) {
					if (isVisible(el)) out.push(el);
				}
				for (const host of root.querySelectorAll('*')) {
					if (host.shadowRoot) collectInputs(host.shadowRoot, out, depth + 1);
				}
				for (const ifr of root.querySelectorAll('iframe, frame')) {
					try {
						if (ifr.contentDocument) collectInputs(ifr.contentDocument, out, depth + 1);
					} catch (_) {}
				}
			} catch (_) {}
		};
		const inputs = [];
		collectInputs(document, inputs, 0);
		let pwdEl = inputs.find(i => (i.type || '').toLowerCase() === 'password');
		let userEl = null;
		if (cfg.u) {
			const userCands = inputs.filter(i => {
				const tp = (i.type || 'text').toLowerCase();
				return ['text', 'email', 'tel'].includes(tp);
			});
			userEl = userCands.find(i => {
				const h = ((i.autocomplete || '') + ' ' + (i.name || '') + ' ' + (i.id || '') + ' ' + (i.placeholder || '')).toLowerCase();
				return /user|email|mail|phone|mobile|tel|account|login|uin|账号|手机|邮箱|用户名|QQ/i.test(h);
			});
			if (!userEl && pwdEl) {
				const idx = inputs.indexOf(pwdEl);
				for (let k = idx - 1; k >= 0; k--) {
					const tp = (inputs[k].type || 'text').toLowerCase();
					if (['text', 'email', 'tel'].includes(tp)) { userEl = inputs[k]; break; }
				}
			}
			if (!userEl && userCands.length > 0) userEl = userCands[0];
		}
		let otpEl = null;
		if (cfg.o) {
			let ae = document.activeElement;
			while (ae && ae.shadowRoot && ae.shadowRoot.activeElement) ae = ae.shadowRoot.activeElement;
			if (ae && ae.tagName === 'INPUT' && isVisible(ae) && (ae.type || '').toLowerCase() !== 'password') {
				otpEl = ae;
			}
			if (!otpEl) {
				otpEl = inputs.find(i => {
					const h = ((i.autocomplete || '') + ' ' + (i.name || '') + ' ' + (i.id || '') + ' ' + (i.placeholder || '')).toLowerCase();
					return /one-time-code|otp|totp|verify|code|sms|captcha|验证|动态码|口令/.test(h);
				});
			}
			if (!otpEl && inputs.length === 1) otpEl = inputs[0];
		}
		const filledUser = cfg.u ? setVal(userEl, cfg.u) : false;
		const filledPwd = cfg.p ? setVal(pwdEl, cfg.p) : false;
		const filledOtp = cfg.o ? setVal(otpEl, cfg.o) : false;
		let submitted = false;
		if (cfg.s && (filledUser || filledPwd || filledOtp)) {
			const anchor = pwdEl || otpEl || userEl;
			const ownerDoc = (anchor && anchor.ownerDocument) || document;
			const root = (anchor && anchor.form) || ownerDoc;
			let btn = root.querySelector('button[type="submit"], input[type="submit"], #login_button');
			if (!btn) {
				const btns = Array.from(root.querySelectorAll('button, [role="button"], input[type="button"], a.btn')).filter(isVisible);
				btn = btns.find(b => /登录|登錄|授权|sign in|log in|continue|submit|下一步|确认|验证/i.test((b.innerText || b.value || '').trim()));
			}
			if (btn) { btn.click(); submitted = true; }
		}
		return JSON.stringify({ filledUsername: filledUser, filledPassword: filledPwd, filledOtp: filledOtp, submitted });
	})(%s)`, string(payloadJSON))

	// Zero payloadJSON buffer after building expression.
	for i := range payloadJSON {
		payloadJSON[i] = 0
	}

	evalFill := func(contextID int64) (map[string]any, error) {
		args := map[string]any{
			"expression":    expr,
			"returnByValue": true,
		}
		if contextID > 0 {
			args["contextId"] = contextID
		}
		raw, cErr := t.cdp.Call(ctx, "Runtime.evaluate", args)
		if cErr != nil {
			return nil, cErr
		}
		var evalResp struct {
			Result struct {
				Value string `json:"value"`
			} `json:"result"`
		}
		out := map[string]any{"ok": true}
		if json.Unmarshal(raw, &evalResp) == nil && evalResp.Result.Value != "" {
			_ = json.Unmarshal([]byte(evalResp.Result.Value), &out)
			out["ok"] = true
		}
		return out, nil
	}

	anyFilled := func(m map[string]any) bool {
		if m == nil {
			return false
		}
		u, _ := m["filledUsername"].(bool)
		pw, _ := m["filledPassword"].(bool)
		o, _ := m["filledOtp"].(bool)
		return u || pw || o
	}
	wantAny := p.Username != "" || p.Password != "" || p.OTP != ""
	var resMap map[string]any
	var lastErr error
attemptLoop:
	for attempt := 0; attempt < 10; attempt++ {
		if attempt > 0 {
			select {
			case <-ctx.Done():
				break attemptLoop
			case <-time.After(100 * time.Millisecond):
			}
		}
		m, cErr := evalFill(0)
		if cErr == nil {
			resMap = m
			lastErr = nil
			if !anyFilled(resMap) {
				for _, cid := range t.subframeContextIDs() {
					if subMap, sErr := evalFill(cid); sErr == nil && anyFilled(subMap) {
						resMap = subMap
						break
					}
				}
			}
			if !wantAny || anyFilled(resMap) {
				break
			}
		} else {
			lastErr = cErr
		}
	}
	if resMap == nil && lastErr != nil {
		return nil, errors.New("凭据注入失败，请点击网页输入框手动尝试")
	}
	t.triggerAsyncMetadataRefresh(120 * time.Millisecond)
	t.scheduleSettleFrame(220 * time.Millisecond)
	return resMap, nil
}

// actSelector performs Bot-driven DOM actions directly in the persistent tab (no Node/Playwright required).
func (t *liveBrowserTab) actSelector(ctx context.Context, action, selector, text string) (pageDOMSnapshot, error) {
	t.opMu.Lock()
	defer t.opMu.Unlock()

	act := strings.ToLower(strings.TrimSpace(action))
	switch act {
	case "click":
		selJSON, _ := json.Marshal(selector)
		expr := fmt.Sprintf(`((sel) => {
			const el = document.querySelector(sel);
			if (!el) return "NOT_FOUND";
			el.scrollIntoView({ block: 'center', inline: 'center' });
			el.click();
			return "OK";
		})(%s)`, string(selJSON))
		raw, err := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": expr, "returnByValue": true})
		if err != nil {
			return pageDOMSnapshot{}, err
		}
		var out struct {
			Result struct {
				Value string `json:"value"`
			} `json:"result"`
		}
		if json.Unmarshal(raw, &out) == nil && out.Result.Value == "NOT_FOUND" {
			return pageDOMSnapshot{}, fmt.Errorf("未找到元素 selector=%q", selector)
		}
		time.Sleep(350 * time.Millisecond)

	case "fill", "type":
		selJSON, _ := json.Marshal(selector)
		valJSON, _ := json.Marshal(text)
		expr := fmt.Sprintf(`((sel, val) => {
			const el = document.querySelector(sel);
			if (!el) return "NOT_FOUND";
			el.scrollIntoView({ block: 'center', inline: 'center' });
			el.focus();
			const proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
			const desc = Object.getOwnPropertyDescriptor(proto, 'value');
			if (desc && desc.set) desc.set.call(el, val); else el.value = val;
			el.dispatchEvent(new Event('input', { bubbles: true }));
			el.dispatchEvent(new Event('change', { bubbles: true }));
			return "OK";
		})(%s, %s)`, string(selJSON), string(valJSON))
		raw, err := t.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": expr, "returnByValue": true})
		if err != nil {
			return pageDOMSnapshot{}, err
		}
		var out struct {
			Result struct {
				Value string `json:"value"`
			} `json:"result"`
		}
		if json.Unmarshal(raw, &out) == nil && out.Result.Value == "NOT_FOUND" {
			return pageDOMSnapshot{}, fmt.Errorf("未找到输入框 selector=%q", selector)
		}
		time.Sleep(200 * time.Millisecond)

	case "press", "key":
		if err := t.dispatchNamedKey(ctx, text); err != nil {
			return pageDOMSnapshot{}, err
		}
		time.Sleep(250 * time.Millisecond)

	case "scroll":
		t.mu.Lock()
		vw, vh := float64(t.viewportW), float64(t.viewportH)
		t.mu.Unlock()
		_, err := t.cdp.Call(ctx, "Input.dispatchMouseEvent", map[string]any{
			"type":   "mouseWheel",
			"x":      vw * 0.5,
			"y":      vh * 0.5,
			"deltaX": 0,
			"deltaY": 620,
		})
		if err != nil {
			return pageDOMSnapshot{}, err
		}
		time.Sleep(180 * time.Millisecond)

	case "back":
		if hRaw, err := t.cdp.Call(ctx, "Page.getNavigationHistory", nil); err == nil {
			var hist struct {
				CurrentIndex int `json:"currentIndex"`
				Entries      []struct {
					ID int `json:"id"`
				} `json:"entries"`
			}
			if json.Unmarshal(hRaw, &hist) == nil && hist.CurrentIndex > 0 && hist.CurrentIndex <= len(hist.Entries) {
				_, _ = t.cdp.Call(ctx, "Page.navigateToHistoryEntry", map[string]any{
					"entryId": hist.Entries[hist.CurrentIndex-1].ID,
				})
				time.Sleep(300 * time.Millisecond)
			}
		}

	case "reload":
		_, _ = t.cdp.Call(ctx, "Page.reload", map[string]any{"ignoreCache": false})
		time.Sleep(350 * time.Millisecond)

	default:
		return pageDOMSnapshot{}, fmt.Errorf("不支持的 browser_act action=%q", action)
	}

	t.refreshPageMetadata(ctx)
	return t.extractDOMSnapshot(ctx)
}

func clampInt(v, lo, hi int) int {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

func (t *liveBrowserTab) hasActiveUserTakeover() bool {
	if t == nil {
		return false
	}
	t.mu.Lock()
	userMode := t.controlMode == "USER"
	t.mu.Unlock()
	if !userMode {
		return false
	}
	t.subMu.RLock()
	hasFullscreen := false
	for _, s := range t.subscribers {
		if s != nil && s.mode == "fullscreen" {
			hasFullscreen = true
			break
		}
	}
	t.subMu.RUnlock()
	return hasFullscreen
}

// validateBrowserNavigationURL restricts navigation strictly to http(s) public URLs
// (blocking file://, chrome://, javascript:, data:, and private SSRF ranges unless explicitly allowed in tests).
func (e *Engine) validateBrowserNavigationURL(ctx context.Context, rawURL string) (string, error) {
	u := strings.TrimSpace(rawURL)
	if u == "" {
		return "", fmt.Errorf("url 不能为空")
	}
	lower := strings.ToLower(u)
	if !strings.HasPrefix(lower, "http://") && !strings.HasPrefix(lower, "https://") {
		if strings.Contains(u, "://") {
			return "", fmt.Errorf("仅支持 http/https 网页链接")
		}
		u = "https://" + u
	}
	parsed, err := url.Parse(u)
	if err != nil || parsed.Host == "" {
		return "", fmt.Errorf("无效网址: %q", rawURL)
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "http" && scheme != "https" {
		return "", fmt.Errorf("禁止访问非 http/https 协议: %s", parsed.Scheme)
	}
	if mgr := e.peekBrowserManager(); mgr != nil && mgr.allowLoopbackForTest && isLoopbackHostname(parsed.Hostname()) {
		return u, nil
	}
	if _, err := providers.ValidatePublicFetchURL(ctx, u); err != nil {
		return "", err
	}
	return u, nil
}

// saveBase64PNGToUploads decodes a PNG screenshot into UploadsDir and returns its authenticated attachment path.
func (e *Engine) saveBase64PNGToUploads(b64 string) string {
	if b64 == "" || e.store == nil {
		return ""
	}
	raw, err := base64.StdEncoding.DecodeString(b64)
	if err != nil || len(raw) == 0 {
		return ""
	}
	fname := e.store.NextID("browser") + ".png"
	shotPath := filepath.Join(e.store.UploadsDir(), fname)
	if err := os.WriteFile(shotPath, raw, 0o600); err != nil {
		return ""
	}
	return "/v1/attachments/" + fname
}

// capPreviewBase64 ensures inline takeover card posters stay compact for 0ms chat delivery.
func capPreviewBase64(b64 string) string {
	if len(b64) <= maxPreviewBase64Chars {
		return b64
	}
	return ""
}
