package tsnetembed

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tsnet"
)

type Config struct {
	StateDir    string       `json:"stateDir"`
	Hostname    string       `json:"hostname"`
	ControlURL  string       `json:"controlUrl,omitempty"`
	AuthKey     string       `json:"authKey,omitempty"`
	ListenPort  int          `json:"listenPort,omitempty"`
	Ephemeral   bool         `json:"ephemeral,omitempty"`
	HTTPHandler http.Handler `json:"-"`
}

type PeerInfo struct {
	ID       string   `json:"id"`
	HostName string   `json:"hostName"`
	DNSName  string   `json:"dnsName,omitempty"`
	OS       string   `json:"os,omitempty"`
	Online   bool     `json:"online"`
	Active   bool     `json:"active"`
	IPs      []string `json:"ips,omitempty"`
	CurAddr  string   `json:"curAddr,omitempty"`
	Relay    string   `json:"relay,omitempty"`
}

type StatusSnapshot struct {
	Enabled      bool       `json:"enabled"`
	Running      bool       `json:"running"`
	BackendState string     `json:"backendState"`
	SelfIP       string     `json:"selfIp,omitempty"`
	TailscaleIPs []string   `json:"tailscaleIps,omitempty"`
	DNSName      string     `json:"dnsName,omitempty"`
	TailnetName  string     `json:"tailnetName,omitempty"`
	LoginName    string     `json:"loginName,omitempty"`
	Hostname     string     `json:"hostname,omitempty"`
	ControlURL   string     `json:"controlUrl,omitempty"`
	AuthURL      string     `json:"authUrl,omitempty"`
	Endpoints    []string   `json:"endpoints,omitempty"`
	Peers        []PeerInfo `json:"peers,omitempty"`
	Error        string     `json:"error,omitempty"`
}

type LocalBridgeInfo struct {
	Status    StatusSnapshot `json:"status"`
	SocksAddr string         `json:"socksAddr,omitempty"`
	SocksUser string         `json:"socksUser,omitempty"`
	SocksPass string         `json:"socksPass,omitempty"`
}

type Engine struct {
	opMu sync.Mutex

	mu         sync.RWMutex
	srv        *tsnet.Server
	lc         *local.Client
	cfg        Config
	socksAddr  string
	socksUser  string
	socksPass  string
	authURL    string
	lastErr    string
	cachedSnap StatusSnapshot

	watchCancel context.CancelFunc
	watchDone   chan struct{}
	httpSrv     *http.Server
	tsListener  net.Listener
	onChange    func(StatusSnapshot)
	emitSeq     uint64
	emitMu      sync.Mutex
	appliedSeq  uint64
}

func NewEngine(onChange func(StatusSnapshot)) *Engine {
	return &Engine{
		onChange: onChange,
		cachedSnap: StatusSnapshot{
			Enabled:      false,
			Running:      false,
			BackendState: "Stopped",
		},
	}
}

// SanitizeHostname normalizes any human device name (e.g. "Shanzhi's Pixel 9 Pro")
// into a valid RFC-1123 DNS label suitable for Tailscale MagicDNS.
func SanitizeHostname(raw string) string {
	s := strings.ToLower(strings.TrimSpace(raw))
	var b strings.Builder
	prevDash := false
	for _, r := range s {
		switch {
		case (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9'):
			b.WriteRune(r)
			prevDash = false
		default:
			if !prevDash && b.Len() > 0 {
				b.WriteByte('-')
				prevDash = true
			}
		}
	}
	clean := strings.Trim(b.String(), "-")
	if clean == "" {
		clean = "device"
	}
	if !strings.HasPrefix(clean, "milo-") && clean != "milo" {
		clean = "milo-" + clean
	}
	if len(clean) > 63 {
		clean = strings.TrimRight(clean[:63], "-")
	}
	if clean == "" {
		return "milo-device"
	}
	return clean
}

func normalizeControlURL(raw string) string {
	u := strings.TrimSpace(raw)
	if u == "" {
		return ""
	}
	if !strings.HasPrefix(strings.ToLower(u), "http://") && !strings.HasPrefix(strings.ToLower(u), "https://") {
		u = "https://" + u
	}
	return strings.TrimRight(u, "/")
}

func (e *Engine) emitChange(snap StatusSnapshot) {
	if e.onChange == nil {
		return
	}
	e.mu.Lock()
	e.emitSeq++
	seq := e.emitSeq
	e.mu.Unlock()
	go func(seq uint64, s StatusSnapshot) {
		e.emitMu.Lock()
		defer e.emitMu.Unlock()
		if seq < e.appliedSeq {
			return
		}
		e.appliedSeq = seq
		e.onChange(s)
	}(seq, snap)
}

// Start initializes or reuses the userspace tsnet node and its authenticated loopback SOCKS5 bridge.
func (e *Engine) Start(cfg Config) (LocalBridgeInfo, error) {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	return e.startLocked(cfg, false)
}

func (e *Engine) startLocked(cfg Config, forceRestart bool) (LocalBridgeInfo, error) {
	stateDir := strings.TrimSpace(cfg.StateDir)
	if stateDir == "" {
		return LocalBridgeInfo{}, errors.New("stateDir is required for embedded Tailscale")
	}
	hostname := SanitizeHostname(cfg.Hostname)
	controlURL := normalizeControlURL(cfg.ControlURL)
	authKey := strings.TrimSpace(cfg.AuthKey)

	e.mu.RLock()
	existingSrv := e.srv
	sameConfig := existingSrv != nil &&
		e.cfg.StateDir == stateDir &&
		e.cfg.Hostname == hostname &&
		e.cfg.ControlURL == controlURL &&
		e.cfg.ListenPort == cfg.ListenPort
	e.mu.RUnlock()

	if sameConfig && !forceRestart && authKey == "" {
		snap := e.refreshStatusNow()
		return e.bridgeInfoWithStatus(snap), nil
	}

	e.stopLocked(false)

	if err := os.MkdirAll(stateDir, 0o700); err != nil {
		errSnap := StatusSnapshot{
			Enabled:      false,
			Running:      false,
			BackendState: "Error",
			Hostname:     hostname,
			ControlURL:   controlURL,
			Error:        err.Error(),
		}
		e.mu.Lock()
		e.lastErr = err.Error()
		e.cachedSnap = errSnap
		e.mu.Unlock()
		return LocalBridgeInfo{Status: errSnap}, err
	}

	srv := &tsnet.Server{
		Dir:        stateDir,
		Hostname:   hostname,
		ControlURL: controlURL,
		AuthKey:    authKey,
		Ephemeral:  cfg.Ephemeral,
		UserLogf:   func(string, ...any) {},
		Logf:       func(string, ...any) {},
	}

	if err := srv.Start(); err != nil {
		_ = srv.Close()
		errSnap := StatusSnapshot{
			Enabled:      false,
			Running:      false,
			BackendState: "Error",
			Hostname:     hostname,
			ControlURL:   controlURL,
			Error:        err.Error(),
		}
		e.mu.Lock()
		e.lastErr = err.Error()
		e.cachedSnap = errSnap
		e.mu.Unlock()
		e.emitChange(errSnap)
		return LocalBridgeInfo{Status: errSnap}, err
	}

	lc, err := srv.LocalClient()
	if err != nil {
		_ = srv.Close()
		return LocalBridgeInfo{}, err
	}

	socksAddr, proxyCred, _, err := srv.Loopback()
	if err != nil {
		_ = srv.Close()
		return LocalBridgeInfo{}, err
	}

	watchCtx, watchCancel := context.WithCancel(context.Background())
	watchDone := make(chan struct{})

	normCfg := cfg
	normCfg.StateDir = stateDir
	normCfg.Hostname = hostname
	normCfg.ControlURL = controlURL

	initialSnap := StatusSnapshot{
		Enabled:      true,
		Running:      false,
		BackendState: "Starting",
		Hostname:     hostname,
		ControlURL:   controlURL,
	}

	e.mu.Lock()
	e.srv = srv
	e.lc = lc
	e.cfg = normCfg
	e.socksAddr = socksAddr
	e.socksUser = "tsnet"
	e.socksPass = proxyCred
	e.authURL = ""
	e.lastErr = ""
	e.watchCancel = watchCancel
	e.watchDone = watchDone
	e.cachedSnap = initialSnap
	e.mu.Unlock()

	go e.watchLoop(watchCtx, watchDone, srv, lc, normCfg)

	snap := e.refreshStatusNow()
	e.emitChange(snap)
	return e.bridgeInfoWithStatus(snap), nil
}

// StartInteractiveLogin starts the userspace Tailscale node (if not already running) and waits
// briefly for either an already-authenticated Running session or a fresh interactive Web AuthURL.
func (e *Engine) StartInteractiveLogin(cfg Config) (LocalBridgeInfo, error) {
	e.opMu.Lock()
	defer e.opMu.Unlock()

	e.mu.RLock()
	wasAlreadyStarted := e.srv != nil &&
		e.cfg.StateDir == strings.TrimSpace(cfg.StateDir) &&
		e.cfg.ControlURL == normalizeControlURL(cfg.ControlURL)
	e.mu.RUnlock()

	bridge, err := e.startLocked(cfg, false)
	if err != nil {
		return bridge, err
	}
	if bridge.Status.Running || bridge.Status.AuthURL != "" {
		return bridge, nil
	}

	e.mu.RLock()
	lc := e.lc
	e.mu.RUnlock()
	if lc == nil {
		return bridge, nil
	}

	// If the server was already running from an earlier call without an AuthURL, explicitly kick login.
	triggeredLogin := false
	if wasAlreadyStarted && strings.TrimSpace(cfg.AuthKey) == "" {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		_ = lc.StartLoginInteractive(ctx)
		cancel()
		triggeredLogin = true
	}

	deadline := time.Now().Add(6500 * time.Millisecond)
	startTime := time.Now()
	for time.Now().Before(deadline) {
		snap := e.refreshStatusNow()
		if snap.Running || snap.AuthURL != "" {
			e.emitChange(snap)
			return e.bridgeInfoWithStatus(snap), nil
		}
		if !triggeredLogin && strings.TrimSpace(cfg.AuthKey) == "" && time.Since(startTime) >= 1200*time.Millisecond {
			if snap.BackendState == "NeedsLogin" || snap.BackendState == "Stopped" || snap.BackendState == "NoState" {
				ctx, cancel := context.WithTimeout(context.Background(), 2500*time.Millisecond)
				_ = lc.StartLoginInteractive(ctx)
				cancel()
				triggeredLogin = true
			}
		}
		time.Sleep(180 * time.Millisecond)
	}

	finalSnap := e.refreshStatusNow()
	e.emitChange(finalSnap)
	return e.bridgeInfoWithStatus(finalSnap), nil
}

func (e *Engine) watchLoop(
	ctx context.Context,
	done chan struct{},
	srv *tsnet.Server,
	lc *local.Client,
	cfg Config,
) {
	defer close(done)
	maybeStartInboundHTTP := func(snap StatusSnapshot) {
		e.ensureInboundHTTP(srv, cfg, snap)
	}

	for ctx.Err() == nil {
		watcher, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState|ipn.NotifyNoPrivateKeys)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			select {
			case <-ctx.Done():
				return
			case <-time.After(800 * time.Millisecond):
				continue
			}
		}
		for ctx.Err() == nil {
			n, nErr := watcher.Next()
			if nErr != nil {
				_ = watcher.Close()
				break
			}
			changed := false
			if n.BrowseToURL != nil {
				u := strings.TrimSpace(*n.BrowseToURL)
				e.mu.Lock()
				if e.srv == srv && e.authURL != u {
					e.authURL = u
					changed = true
				}
				e.mu.Unlock()
			}
			if n.ErrMessage != nil && strings.TrimSpace(*n.ErrMessage) != "" {
				msg := strings.TrimSpace(*n.ErrMessage)
				e.mu.Lock()
				if e.srv == srv {
					e.lastErr = msg
					changed = true
				}
				e.mu.Unlock()
			}
			if n.State != nil || n.LoginFinished != nil || n.SelfChange != nil || changed {
				snap := e.refreshStatusNow()
				maybeStartInboundHTTP(snap)
				e.emitChange(snap)
			}
		}
		_ = watcher.Close()
	}
}

func (e *Engine) bridgeInfoWithStatus(snap StatusSnapshot) LocalBridgeInfo {
	e.mu.RLock()
	defer e.mu.RUnlock()
	return LocalBridgeInfo{
		Status:    snap,
		SocksAddr: e.socksAddr,
		SocksUser: e.socksUser,
		SocksPass: e.socksPass,
	}
}

// BridgeInfo returns the latest cached status together with in-process SOCKS5 credentials.
func (e *Engine) BridgeInfo() LocalBridgeInfo {
	snap := e.Status()
	return e.bridgeInfoWithStatus(snap)
}

// Status returns the current userspace Tailscale status (safe for frequent UI & RPC polling).
func (e *Engine) Status() StatusSnapshot {
	e.mu.RLock()
	lc := e.lc
	cached := e.cachedSnap
	e.mu.RUnlock()
	if lc == nil {
		return cached
	}
	return e.refreshStatusNow()
}

// CachedStatus returns the most recently observed StatusSnapshot lock-free of any LocalAPI round-trip
// (safe to read inside hot Store/discovery paths without blocking).
func (e *Engine) CachedStatus() StatusSnapshot {
	e.mu.RLock()
	defer e.mu.RUnlock()
	return cloneStatusSnapshot(e.cachedSnap)
}

func cloneStatusSnapshot(in StatusSnapshot) StatusSnapshot {
	out := in
	if len(in.TailscaleIPs) > 0 {
		out.TailscaleIPs = append([]string(nil), in.TailscaleIPs...)
	}
	if len(in.Endpoints) > 0 {
		out.Endpoints = append([]string(nil), in.Endpoints...)
	}
	if len(in.Peers) > 0 {
		out.Peers = make([]PeerInfo, len(in.Peers))
		for i, p := range in.Peers {
			cp := p
			if len(p.IPs) > 0 {
				cp.IPs = append([]string(nil), p.IPs...)
			}
			out.Peers[i] = cp
		}
	}
	return out
}

func (e *Engine) ensureInboundHTTP(srv *tsnet.Server, cfg Config, snap StatusSnapshot) bool {
	if !snap.Running || cfg.ListenPort <= 0 || cfg.HTTPHandler == nil || srv == nil {
		return false
	}
	e.mu.RLock()
	already := e.tsListener != nil
	sameSrv := e.srv == srv
	e.mu.RUnlock()
	if !sameSrv {
		return false
	}
	if already {
		return true
	}
	ln, err := srv.Listen("tcp", fmt.Sprintf(":%d", cfg.ListenPort))
	if err != nil {
		e.mu.Lock()
		if e.srv == srv {
			e.lastErr = err.Error()
		}
		e.mu.Unlock()
		return false
	}
	hs := &http.Server{
		Handler:           cfg.HTTPHandler,
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	e.mu.Lock()
	if e.srv != srv || e.tsListener != nil {
		alreadyNow := e.srv == srv && e.tsListener != nil
		e.mu.Unlock()
		_ = ln.Close()
		return alreadyNow
	}
	e.tsListener = ln
	e.httpSrv = hs
	e.mu.Unlock()

	go func() {
		_ = hs.Serve(ln)
	}()
	return true
}

func (e *Engine) refreshStatusNow() StatusSnapshot {
	e.mu.RLock()
	srv := e.srv
	lc := e.lc
	cfg := e.cfg
	notifiedAuthURL := e.authURL
	lastErr := e.lastErr
	prev := e.cachedSnap
	e.mu.RUnlock()

	if srv == nil || lc == nil {
		return prev
	}

	ctx, cancel := context.WithTimeout(context.Background(), 1500*time.Millisecond)
	st, err := lc.Status(ctx)
	cancel()
	if err != nil || st == nil {
		return prev
	}

	snap := buildStatusFromIPN(st, cfg, notifiedAuthURL, lastErr)
	if snap.Running && cfg.ListenPort > 0 && cfg.HTTPHandler != nil {
		if !e.ensureInboundHTTP(srv, cfg, snap) {
			snap.Endpoints = nil
		}
	}
	e.mu.Lock()
	if e.srv == srv {
		if snap.Running && (cfg.HTTPHandler == nil || e.tsListener != nil) {
			e.authURL = ""
			e.lastErr = ""
			snap.AuthURL = ""
			snap.Error = ""
		}
		e.cachedSnap = snap
	}
	e.mu.Unlock()
	return cloneStatusSnapshot(snap)
}

func buildStatusFromIPN(st *ipnstate.Status, cfg Config, fallbackAuthURL, lastErr string) StatusSnapshot {
	backendState := strings.TrimSpace(st.BackendState)
	if backendState == "" {
		backendState = "Starting"
	}

	var ips []string
	var selfIPv4 string
	var selfIPv6 string
	for _, ip := range st.TailscaleIPs {
		if !ip.IsValid() {
			continue
		}
		s := ip.String()
		ips = append(ips, s)
		if ip.Is4() && selfIPv4 == "" {
			selfIPv4 = s
		} else if ip.Is6() && selfIPv6 == "" {
			selfIPv6 = s
		}
	}
	if len(ips) == 0 && st.Self != nil {
		for _, ip := range st.Self.TailscaleIPs {
			if !ip.IsValid() {
				continue
			}
			s := ip.String()
			ips = append(ips, s)
			if ip.Is4() && selfIPv4 == "" {
				selfIPv4 = s
			} else if ip.Is6() && selfIPv6 == "" {
				selfIPv6 = s
			}
		}
	}
	selfIP := selfIPv4
	if selfIP == "" {
		selfIP = selfIPv6
	}

	var dnsName string
	var loginName string
	if st.Self != nil {
		dnsName = strings.TrimSuffix(strings.TrimSpace(st.Self.DNSName), ".")
		if prof, ok := st.User[st.Self.UserID]; ok {
			loginName = strings.TrimSpace(prof.LoginName)
			if loginName == "" {
				loginName = strings.TrimSpace(prof.DisplayName)
			}
		}
	}
	var tailnetName string
	if st.CurrentTailnet != nil {
		tailnetName = strings.TrimSpace(st.CurrentTailnet.Name)
		if tailnetName == "" {
			tailnetName = strings.TrimSuffix(strings.TrimSpace(st.CurrentTailnet.MagicDNSSuffix), ".")
		}
	}

	running := strings.EqualFold(backendState, "Running") && len(ips) > 0
	authURL := strings.TrimSpace(st.AuthURL)
	if authURL == "" && !running {
		authURL = strings.TrimSpace(fallbackAuthURL)
	}

	var endpoints []string
	if running && cfg.ListenPort > 0 {
		for _, ipStr := range ips {
			if strings.Contains(ipStr, ":") {
				endpoints = append(endpoints, fmt.Sprintf("ws://[%s]:%d/ws", ipStr, cfg.ListenPort))
			} else {
				endpoints = append(endpoints, fmt.Sprintf("ws://%s:%d/ws", ipStr, cfg.ListenPort))
			}
		}
		if dnsName != "" {
			endpoints = append(endpoints, fmt.Sprintf("ws://%s:%d/ws", dnsName, cfg.ListenPort))
		}
	}

	peers := make([]PeerInfo, 0, len(st.Peer))
	for _, ps := range st.Peer {
		if ps == nil {
			continue
		}
		var peerIPs []string
		for _, pip := range ps.TailscaleIPs {
			if pip.IsValid() {
				peerIPs = append(peerIPs, pip.String())
			}
		}
		if len(peerIPs) == 0 {
			continue
		}
		pDNS := strings.TrimSuffix(strings.TrimSpace(ps.DNSName), ".")
		pHost := strings.TrimSpace(ps.HostName)
		if pHost == "" && pDNS != "" {
			pHost = strings.Split(pDNS, ".")[0]
		}
		peers = append(peers, PeerInfo{
			ID:       string(ps.ID),
			HostName: pHost,
			DNSName:  pDNS,
			OS:       strings.TrimSpace(ps.OS),
			Online:   ps.Online,
			Active:   ps.Active,
			IPs:      peerIPs,
			CurAddr:  strings.TrimSpace(ps.CurAddr),
			Relay:    strings.TrimSpace(ps.Relay),
		})
	}
	sort.Slice(peers, func(i, j int) bool {
		if peers[i].Online != peers[j].Online {
			return peers[i].Online
		}
		return strings.ToLower(peers[i].HostName) < strings.ToLower(peers[j].HostName)
	})

	return StatusSnapshot{
		Enabled:      true,
		Running:      running,
		BackendState: backendState,
		SelfIP:       selfIP,
		TailscaleIPs: ips,
		DNSName:      dnsName,
		TailnetName:  tailnetName,
		LoginName:    loginName,
		Hostname:     cfg.Hostname,
		ControlURL:   cfg.ControlURL,
		AuthURL:      authURL,
		Endpoints:    endpoints,
		Peers:        peers,
		Error:        lastErr,
	}
}

func (e *Engine) Stop() StatusSnapshot {
	e.opMu.Lock()
	defer e.opMu.Unlock()
	return e.stopLocked(true)
}

func (e *Engine) stopLocked(emit bool) StatusSnapshot {
	e.mu.Lock()
	srv := e.srv
	watchCancel := e.watchCancel
	watchDone := e.watchDone
	hs := e.httpSrv
	ln := e.tsListener
	hostname := e.cfg.Hostname
	controlURL := e.cfg.ControlURL

	e.srv = nil
	e.lc = nil
	e.socksAddr = ""
	e.socksUser = ""
	e.socksPass = ""
	e.authURL = ""
	e.lastErr = ""
	e.watchCancel = nil
	e.watchDone = nil
	e.httpSrv = nil
	e.tsListener = nil
	stoppedSnap := StatusSnapshot{
		Enabled:      false,
		Running:      false,
		BackendState: "Stopped",
		Hostname:     hostname,
		ControlURL:   controlURL,
	}
	e.cachedSnap = stoppedSnap
	e.mu.Unlock()

	if watchCancel != nil {
		watchCancel()
	}
	if hs != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 1500*time.Millisecond)
		_ = hs.Shutdown(ctx)
		cancel()
	}
	if ln != nil {
		_ = ln.Close()
	}
	if srv != nil {
		_ = srv.Close()
	}
	if watchDone != nil {
		select {
		case <-watchDone:
		case <-time.After(1500 * time.Millisecond):
		}
	}
	if emit {
		e.emitChange(stoppedSnap)
	}
	return stoppedSnap
}

// Logout logs out of the tailnet and wipes persisted node state so a fresh account can be linked.
func (e *Engine) Logout(explicitStateDir string) StatusSnapshot {
	e.opMu.Lock()
	defer e.opMu.Unlock()

	e.mu.RLock()
	lc := e.lc
	dir := strings.TrimSpace(explicitStateDir)
	if dir == "" {
		dir = e.cfg.StateDir
	}
	e.mu.RUnlock()

	if lc != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 3500*time.Millisecond)
		_ = lc.Logout(ctx)
		cancel()
	}

	snap := e.stopLocked(false)
	if dir != "" {
		_ = os.Remove(filepath.Join(dir, "tailscaled.state"))
	}
	e.emitChange(snap)
	return snap
}
