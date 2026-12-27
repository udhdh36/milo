package server

import (
	"bytes"
	"context"
	"crypto/ecdh"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/i18n"
	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/relay"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/tsnetembed"
	"milo.nexusai/daemon/internal/tunnel"
	"milo.nexusai/daemon/internal/ws"
)

const (
	MaxAttachmentBytes   int64 = 512 * 1024 * 1024
	maxSeenRelayDigests        = 65536
	maxTrackedRelayKeys        = 4096
)

type uploadSessionLock struct {
	mu       sync.Mutex
	owner    string
	lastUsed time.Time
}

type Server struct {
	Store            *store.Store
	Engine           *orchestrator.Engine
	Relay            *relay.Hub
	Tunnel           *tunnel.Manager
	EmbeddedTS       *tsnetembed.Engine
	privKey          *ecdh.PrivateKey
	pubB64           string
	startAt          time.Time
	relayMu          sync.Mutex
	relayCancel      context.CancelFunc
	relayStateMu     sync.Mutex
	seenRelayDigests map[[32]byte]struct{}
	seenRelayRing    [][32]byte
	seenRelayCursor  int
	relayS2CSeq      map[[32]byte]uint64
	projectOpMu      sync.Mutex
	attachSeq        atomic.Uint64
	uploadLocksMu    sync.Mutex
	uploadLocks      map[string]*uploadSessionLock
	clientsMu        sync.Mutex
	wsClients        map[*wsClient]struct{}
	relayPeers       map[*relayPeerSubscriber]struct{}
	pairRateMu       sync.Mutex
	pairFailTimes    map[string][]time.Time
	thumbFlightMu    sync.Mutex
	thumbFlights     map[string]*thumbFlight
}

func New(st *store.Store, eng *orchestrator.Engine, hub *relay.Hub) *Server {
	priv, pub, _ := crypto.LoadOrCreateX25519KeyPair(filepath.Join(st.DataDir(), "host_identity.json"))
	st.SetHostPublicKey(pub)
	tm := tunnel.NewManager(func(ts tunnel.TunnelState) {
		st.UpdateTunnelInfo(ts.Status, ts.PublicWSURL)
	})
	if customU := st.CustomTunnelURL(); customU != "" {
		_ = tm.SetCustomURL(customU)
	}
	tsEng := tsnetembed.NewEngine(func(snap tsnetembed.StatusSnapshot) {
		st.SetEmbeddedTailscaleEndpoints(snap.Endpoints)
	})
	s := &Server{
		Store:            st,
		Engine:           eng,
		Relay:            hub,
		Tunnel:           tm,
		EmbeddedTS:       tsEng,
		privKey:          priv,
		pubB64:           pub,
		startAt:          time.Now(),
		seenRelayDigests: make(map[[32]byte]struct{}, 256),
		relayS2CSeq:      make(map[[32]byte]uint64, 16),
		uploadLocks:      make(map[string]*uploadSessionLock),
		wsClients:        make(map[*wsClient]struct{}),
		relayPeers:       make(map[*relayPeerSubscriber]struct{}),
		pairFailTimes:    make(map[string][]time.Time),
	}
	if hub != nil {
		hi := st.HealthInfo()
		if ht := s.relayHostToken(hi.ServerID); ht != "" {
			hub.PinHostToken(hi.ServerID, ht)
		}
	}
	return s
}

// claimRelayPacketDigest rejects cross-session replay of captured AEAD relay packets
// even when static client X25519 keys derive deterministic nk-v2 session keys without extra RTT.
func (s *Server) claimRelayPacketDigest(dig [32]byte) bool {
	s.relayStateMu.Lock()
	defer s.relayStateMu.Unlock()
	if s.seenRelayDigests == nil {
		s.seenRelayDigests = make(map[[32]byte]struct{}, 256)
	}
	if _, dup := s.seenRelayDigests[dig]; dup {
		return false
	}
	if len(s.seenRelayRing) < maxSeenRelayDigests {
		s.seenRelayRing = append(s.seenRelayRing, dig)
	} else {
		evicted := s.seenRelayRing[s.seenRelayCursor]
		delete(s.seenRelayDigests, evicted)
		s.seenRelayRing[s.seenRelayCursor] = dig
		s.seenRelayCursor = (s.seenRelayCursor + 1) % maxSeenRelayDigests
	}
	s.seenRelayDigests[dig] = struct{}{}
	return true
}

// nextRelayS2CSeq guarantees strictly monotonic server-to-client nonces per s2cKey
// across peer reconnects and daemon restarts (seeded from positive 57-bit wall-clock epoch).
func (s *Server) nextRelayS2CSeq(s2cKey [32]byte) uint64 {
	s.relayStateMu.Lock()
	defer s.relayStateMu.Unlock()
	if s.relayS2CSeq == nil {
		s.relayS2CSeq = make(map[[32]byte]uint64, 16)
	}
	cur, ok := s.relayS2CSeq[s2cKey]
	if !ok {
		if len(s.relayS2CSeq) >= maxTrackedRelayKeys {
			for k := range s.relayS2CSeq {
				delete(s.relayS2CSeq, k)
				break
			}
		}
		cur = uint64(time.Now().UnixMilli()) << 16
	}
	next := cur + 1
	if minEpoch := (uint64(time.Now().UnixMilli()) << 16) + 1; next < minEpoch {
		next = minEpoch
	}
	s.relayS2CSeq[s2cKey] = next
	return next
}

func (s *Server) registerWSClient(cl *wsClient) {
	if cl == nil {
		return
	}
	s.clientsMu.Lock()
	s.wsClients[cl] = struct{}{}
	s.clientsMu.Unlock()
}

func (s *Server) unregisterWSClient(cl *wsClient) {
	if cl == nil {
		return
	}
	s.clientsMu.Lock()
	delete(s.wsClients, cl)
	s.clientsMu.Unlock()
}

func (s *Server) registerRelayPeer(p *relayPeerSubscriber) {
	if p == nil {
		return
	}
	s.clientsMu.Lock()
	s.relayPeers[p] = struct{}{}
	s.clientsMu.Unlock()
}

func (s *Server) unregisterRelayPeer(p *relayPeerSubscriber) {
	if p == nil {
		return
	}
	s.clientsMu.Lock()
	delete(s.relayPeers, p)
	s.clientsMu.Unlock()
}

func (s *Server) disconnectDeviceSessions(deviceID string) {
	clean := strings.TrimSpace(deviceID)
	if clean == "" {
		return
	}
	var dropWS []*wsClient
	var dropPeers []*relayPeerSubscriber
	s.clientsMu.Lock()
	for cl := range s.wsClients {
		if cl.getDeviceID() == clean {
			dropWS = append(dropWS, cl)
		}
	}
	for p := range s.relayPeers {
		if p.getDeviceID() == clean {
			dropPeers = append(dropPeers, p)
		}
	}
	s.clientsMu.Unlock()
	for _, cl := range dropWS {
		cl.close()
	}
	for _, p := range dropPeers {
		p.authorized.Store(false)
		p.close(s)
	}
}

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/health", s.handleHealth)
	mux.HandleFunc("/v1/host/info", s.handleHostInfo)
	mux.HandleFunc("/pair", s.handlePairLanding)
	mux.HandleFunc("/v1/pair/offer", s.handlePairOffer)
	mux.HandleFunc("/v1/pair/exchange", s.handlePairExchange)
	mux.HandleFunc("/v1/pair/status", s.handlePairStatus)
	mux.HandleFunc("/v1/attachments", s.handleAttachmentsUpload)
	mux.HandleFunc("/v1/attachments/", s.handleAttachmentFetch)
	s.registerOrchestratorRoutes(mux)
	mux.HandleFunc("/ws", s.handleWS)
	if s.Relay != nil {
		mux.HandleFunc("/v1/relay/host", s.Relay.HandleHostWS)
		mux.HandleFunc("/v1/relay/client", s.Relay.HandleClientWS)
	}
	return mux
}

func isLoopbackRemote(remoteAddr string) bool {
	host := strings.TrimSpace(remoteAddr)
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.Trim(host, "[]")
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

func hasForwardingHeaders(r *http.Request) bool {
	if r == nil {
		return false
	}
	for _, h := range []string{"CF-Connecting-IP", "Cf-Ray", "X-Forwarded-For", "X-Real-IP", "Forwarded"} {
		if strings.TrimSpace(r.Header.Get(h)) != "" {
			return true
		}
	}
	return false
}

func isTrustedLoopbackRequest(r *http.Request) bool {
	return r != nil && isLoopbackRemote(r.RemoteAddr) && !hasForwardingHeaders(r)
}

func isCrossSiteBrowserRequest(r *http.Request) bool {
	if r == nil {
		return false
	}
	if strings.TrimSpace(r.Header.Get("Origin")) != "" {
		return true
	}
	sfs := strings.ToLower(strings.TrimSpace(r.Header.Get("Sec-Fetch-Site")))
	return sfs == "cross-site" || sfs == "same-site"
}

func isSafeLoopbackHost(rawHost string) bool {
	h := strings.TrimSpace(rawHost)
	if h == "" {
		return false
	}
	if hostOnly, _, err := net.SplitHostPort(h); err == nil {
		h = hostOnly
	}
	h = strings.ToLower(strings.Trim(h, "[]"))
	if h == "localhost" {
		return true
	}
	ip := net.ParseIP(h)
	return ip != nil && ip.IsLoopback()
}

// isAuthorizedLoopbackRequest enforces anti-CSWSH/CSRF/DNS-rebinding AND local per-user secret token checks.
func (s *Server) isAuthorizedLoopbackRequest(r *http.Request) bool {
	if !isTrustedLoopbackRequest(r) {
		return false
	}
	if isCrossSiteBrowserRequest(r) || !isSafeLoopbackHost(r.Host) {
		return false
	}
	return s.Store.VerifyLocalAuthToken(extractBearerToken(r))
}

func clientRateLimitKey(r *http.Request) string {
	if r == nil {
		return "unknown"
	}
	// Forwarding headers are client-controlled. Only honor them when the TCP peer is a local
	// reverse proxy (cloudflared tunnel connects over loopback); direct LAN/Tailscale peers are
	// keyed strictly by their socket address so they cannot rotate fake IPs to evade limits.
	if !isLoopbackRemote(r.RemoteAddr) {
		host := strings.TrimSpace(r.RemoteAddr)
		if h, _, err := net.SplitHostPort(host); err == nil {
			host = h
		}
		return "ip:" + host
	}
	if cf := strings.TrimSpace(r.Header.Get("CF-Connecting-IP")); cf != "" {
		return "ip:" + cf
	}
	if xffs := r.Header.Values("X-Forwarded-For"); len(xffs) > 0 {
		for idx := len(xffs) - 1; idx >= 0; idx-- {
			parts := strings.Split(xffs[idx], ",")
			for pIdx := len(parts) - 1; pIdx >= 0; pIdx-- {
				if hop := strings.TrimSpace(parts[pIdx]); hop != "" {
					return "ip:" + hop
				}
			}
		}
	}
	host := strings.TrimSpace(r.RemoteAddr)
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	return "ip:" + host
}

const (
	pairRateWindow   = 60 * time.Second
	pairMaxFailInWin = 20
	// Global cap across all callers/transports so distributed or header-rotating guessing
	// cannot scale past ~60 guesses per minute against a code that expires in 10 minutes.
	pairGlobalKey        = "pair_global"
	pairGlobalMaxFailWin = 60
)

// pairAttemptBlocked reports whether a pairing attempt from key must be refused.
func (s *Server) pairAttemptBlocked(key string) bool {
	return s.isPairRateLimited(key) || s.isPairRateLimitedN(pairGlobalKey, pairGlobalMaxFailWin)
}

// notePairFailure records a failed pairing attempt for both the caller and the global budget.
func (s *Server) notePairFailure(key string) {
	s.recordPairFailure(key)
	s.recordPairFailure(pairGlobalKey)
}

func (s *Server) isPairRateLimited(key string) bool {
	return s.isPairRateLimitedN(key, pairMaxFailInWin)
}

func (s *Server) isPairRateLimitedN(key string, max int) bool {
	now := time.Now()
	cutoff := now.Add(-pairRateWindow)
	s.pairRateMu.Lock()
	defer s.pairRateMu.Unlock()
	ts := s.pairFailTimes[key]
	kept := ts[:0]
	for _, t := range ts {
		if t.After(cutoff) {
			kept = append(kept, t)
		}
	}
	if len(kept) == 0 {
		delete(s.pairFailTimes, key)
		return false
	}
	s.pairFailTimes[key] = kept
	return len(kept) >= max
}

func (s *Server) recordPairFailure(key string) {
	now := time.Now()
	cutoff := now.Add(-pairRateWindow)
	s.pairRateMu.Lock()
	defer s.pairRateMu.Unlock()
	if s.pairFailTimes == nil {
		s.pairFailTimes = make(map[string][]time.Time)
	}
	if len(s.pairFailTimes) > 512 {
		for k, list := range s.pairFailTimes {
			fresh := list[:0]
			for _, t := range list {
				if t.After(cutoff) {
					fresh = append(fresh, t)
				}
			}
			if len(fresh) == 0 {
				delete(s.pairFailTimes, k)
			} else {
				s.pairFailTimes[k] = fresh
			}
		}
	}
	ts := s.pairFailTimes[key]
	kept := ts[:0]
	for _, t := range ts {
		if t.After(cutoff) {
			kept = append(kept, t)
		}
	}
	s.pairFailTimes[key] = append(kept, now)
}

func (s *Server) relayHostToken(serverID string) string {
	if s.privKey == nil {
		return ""
	}
	h := sha256.New()
	_, _ = h.Write([]byte("milo-relay-host-auth-v1:"))
	_, _ = h.Write([]byte(serverID))
	_, _ = h.Write([]byte{0})
	_, _ = h.Write(s.privKey.Bytes())
	sum := h.Sum(nil)
	return hex.EncodeToString(sum[:24])
}

func extractBearerToken(r *http.Request) string {
	auth := strings.TrimSpace(r.Header.Get("Authorization"))
	if strings.HasPrefix(strings.ToLower(auth), "bearer ") {
		return strings.TrimSpace(auth[7:])
	}
	return strings.TrimSpace(r.URL.Query().Get("token"))
}

func sanitizeAttachmentFileName(name string) string {
	base := filepath.Base(strings.TrimSpace(name))
	if base == "" || base == "." || base == "/" {
		return "upload.bin"
	}
	ext := strings.ToLower(filepath.Ext(base))
	stem := strings.TrimSuffix(base, filepath.Ext(base))
	sanitizeSeg := func(in string) string {
		var sb strings.Builder
		for _, r := range in {
			if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '-' || r == '_' {
				sb.WriteRune(r)
			} else if r == '.' {
				sb.WriteByte('.')
			} else {
				sb.WriteByte('_')
			}
		}
		return strings.Trim(sb.String(), "._")
	}
	cleanStem := sanitizeSeg(stem)
	if cleanStem == "" {
		cleanStem = fmt.Sprintf("att_%d", time.Now().UnixNano()%1000000)
	}
	cleanExt := sanitizeSeg(strings.TrimPrefix(ext, "."))
	if cleanExt != "" {
		return cleanStem + "." + cleanExt
	}
	return cleanStem
}

func sanitizeUploadID(uploadID string) string {
	var sb strings.Builder
	for _, r := range strings.TrimSpace(uploadID) {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '-' || r == '_' {
			sb.WriteRune(r)
		}
	}
	out := sb.String()
	if len(out) > 64 {
		out = out[:64]
	}
	return out
}

func detectAttachmentMimeType(fileName string, header []byte) string {
	if len(header) >= 8 && bytes.Equal(header[:8], []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}) {
		return "image/png"
	}
	if len(header) >= 3 && header[0] == 0xFF && header[1] == 0xD8 && header[2] == 0xFF {
		return "image/jpeg"
	}
	if len(header) >= 6 && (bytes.HasPrefix(header, []byte("GIF87a")) || bytes.HasPrefix(header, []byte("GIF89a"))) {
		return "image/gif"
	}
	if len(header) >= 12 && bytes.Equal(header[:4], []byte("RIFF")) && bytes.Equal(header[8:12], []byte("WEBP")) {
		return "image/webp"
	}
	if len(header) >= 5 && bytes.HasPrefix(header, []byte("%PDF-")) {
		return "application/pdf"
	}
	if len(header) >= 12 && bytes.Equal(header[4:8], []byte("ftyp")) {
		brand := string(header[8:12])
		switch brand {
		case "qt  ":
			return "video/quicktime"
		case "heic", "heix", "mif1":
			return "image/heic"
		default:
			return "video/mp4"
		}
	}
	if len(header) >= 4 && bytes.Equal(header[:4], []byte{0x1A, 0x45, 0xDF, 0xA3}) {
		ext := strings.ToLower(filepath.Ext(fileName))
		if ext == ".mkv" {
			return "video/x-matroska"
		}
		return "video/webm"
	}
	switch strings.ToLower(filepath.Ext(fileName)) {
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".mov":
		return "video/quicktime"
	case ".webm":
		return "video/webm"
	case ".mkv":
		return "video/x-matroska"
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
	case ".md", ".markdown":
		return "text/markdown; charset=utf-8"
	case ".json":
		return "application/json"
	case ".csv":
		return "text/csv; charset=utf-8"
	case ".txt", ".log", ".swift", ".kt", ".go", ".py", ".ts", ".js", ".yaml", ".yml", ".xml":
		return "text/plain; charset=utf-8"
	case ".zip":
		return "application/zip"
	}
	if mt := mime.TypeByExtension(filepath.Ext(fileName)); mt != "" {
		return mt
	}
	if len(header) > 0 {
		return http.DetectContentType(header)
	}
	return "application/octet-stream"
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	hi := s.Store.HealthInfo()
	hostInfo := s.Store.HostInfo()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          true,
		"serverId":    hi.ServerID,
		"name":        hi.HostName,
		"osKind":      hostInfo.OSKind,
		"version":     hi.Version,
		"rev":         hi.Rev,
		"uptimeSec":   int64(time.Since(s.startAt).Seconds()),
		"goroutines":  runtime.NumGoroutine(),
		"subscribers": s.Store.SubscriberCount(),
		"sessions":    hi.Sessions,
		"bots":        hi.Bots,
		"projects":    hi.Projects,
	})
}

func (s *Server) handleHostInfo(w http.ResponseWriter, r *http.Request) {
	info := s.Store.HostInfo()
	if !s.isAuthorizedLoopbackRequest(r) && !s.Store.VerifyDeviceToken(extractBearerToken(r)) {
		info.PairingOfferURI = ""
		info.PairedDevices = nil
	}
	writeJSON(w, http.StatusOK, info)
}

func (s *Server) handlePairLanding(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	isEn := i18n.AcceptLanguageIsEnglish(r.Header.Get("Accept-Language")) || i18n.IsEnglish(s.Store.AppLanguage())
	if isEn {
		_, _ = w.Write([]byte(`<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Milo Mobile Pairing</title>
<style>
body{font-family:-apple-system,system-ui,sans-serif;background:#212121;color:#ececec;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:24px}
.card{max-width:420px;width:100%;background:#282828;border:1px solid #3a3a3a;border-radius:18px;padding:24px;box-sizing:border-box}
h1{font-size:20px;margin:0 0 16px}
.btn{display:block;width:100%;text-align:center;background:#ececec;color:#0d0d0d;text-decoration:none;font-weight:600;padding:12px 16px;border-radius:12px;border:0;font-size:15px;cursor:pointer;box-sizing:border-box}
.sub{background:#303030;color:#ececec;margin-top:10px}
code{display:block;word-break:break-all;background:#171717;padding:10px;border-radius:10px;font-size:12px;color:#b4b4b4;margin-top:14px}
</style>
</head>
<body>
<div class="card">
<h1>Connect to Milo Desktop Workspace</h1>
<a id="openBtn" class="btn" href="milo://pair">Open Milo App</a>
<button id="copyBtn" class="btn sub" type="button">Copy Pairing Link</button>
<code id="uriBox"></code>
</div>
<script>
(function(){
  var deep = "milo://pair" + (window.location.hash || window.location.search || "");
  document.getElementById("openBtn").href = deep;
  document.getElementById("uriBox").textContent = deep;
  document.getElementById("copyBtn").onclick = function(){
    if (navigator.clipboard) navigator.clipboard.writeText(deep);
    this.textContent = "Copied to clipboard";
  };
  if (window.location.hash && window.location.hash.indexOf("offer=") >= 0) {
    setTimeout(function(){ window.location.href = deep; }, 120);
  }
})();
</script>
</body>
</html>`))
		return
	}
	_, _ = w.Write([]byte(`<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Milo 手机配对</title>
<style>
body{font-family:-apple-system,system-ui,sans-serif;background:#212121;color:#ececec;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:24px}
.card{max-width:420px;width:100%;background:#282828;border:1px solid #3a3a3a;border-radius:18px;padding:24px;box-sizing:border-box}
h1{font-size:20px;margin:0 0 16px}
.btn{display:block;width:100%;text-align:center;background:#ececec;color:#0d0d0d;text-decoration:none;font-weight:600;padding:12px 16px;border-radius:12px;border:0;font-size:15px;cursor:pointer;box-sizing:border-box}
.sub{background:#303030;color:#ececec;margin-top:10px}
code{display:block;word-break:break-all;background:#171717;padding:10px;border-radius:10px;font-size:12px;color:#b4b4b4;margin-top:14px}
</style>
</head>
<body>
<div class="card">
<h1>连接 Milo 电脑工作区</h1>
<a id="openBtn" class="btn" href="milo://pair">打开 Milo App</a>
<button id="copyBtn" class="btn sub" type="button">复制配对链接</button>
<code id="uriBox"></code>
</div>
<script>
(function(){
  var deep = "milo://pair" + (window.location.hash || window.location.search || "");
  document.getElementById("openBtn").href = deep;
  document.getElementById("uriBox").textContent = deep;
  document.getElementById("copyBtn").onclick = function(){
    if (navigator.clipboard) navigator.clipboard.writeText(deep);
    this.textContent = "已复制到剪贴板";
  };
  if (window.location.hash && window.location.hash.indexOf("offer=") >= 0) {
    setTimeout(function(){ window.location.href = deep; }, 120);
  }
})();
</script>
</body>
</html>`))
}

func (s *Server) handlePairOffer(w http.ResponseWriter, r *http.Request) {
	if isCrossSiteBrowserRequest(r) {
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "forbidden cross-origin request"})
		return
	}
	if !s.isAuthorizedLoopbackRequest(r) && !s.Store.VerifyDeviceToken(extractBearerToken(r)) {
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "仅宿主机本机或已配对设备可读取配对邀请"})
		return
	}
	if r.Method == http.MethodPost {
		s.Store.RotateOffer()
	}
	offer, offerURI := s.Store.BuildPairingOffer(store.OfferTTL)
	info := s.Store.HostInfo()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                 true,
		"offerUri":           offerURI,
		"offer":              offer,
		"serverId":           info.ServerID,
		"endpoints":          info.Endpoints,
		"tailscaleEndpoints": info.TailscaleEndpoints,
		"tunnelUrl":          info.TunnelURL,
		"relayUrl":           info.RelayURL,
		"pubKey":             s.pubB64,
		"expiresAtUnix":      offer.ExpiresAtUnix,
	})
}

func (s *Server) uniqueAttachmentName(name string) string {
	seq := s.attachSeq.Add(1)
	return fmt.Sprintf("%d_%d_%s", time.Now().UnixMilli(), seq, sanitizeAttachmentFileName(name))
}

func (s *Server) pruneStalePartFiles(uploadsDir string) {
	entries, err := os.ReadDir(uploadsDir)
	if err != nil {
		return
	}
	cutoff := time.Now().Add(-1 * time.Hour)
	for _, e := range entries {
		if e.IsDir() || !strings.HasPrefix(e.Name(), ".part_") {
			continue
		}
		if info, iErr := e.Info(); iErr == nil && info.ModTime().Before(cutoff) {
			_ = os.Remove(filepath.Join(uploadsDir, e.Name()))
		}
	}
	s.uploadLocksMu.Lock()
	for id, ul := range s.uploadLocks {
		if ul.mu.TryLock() {
			stale := ul.lastUsed.Before(cutoff)
			ul.mu.Unlock()
			if stale {
				delete(s.uploadLocks, id)
			}
		}
	}
	s.uploadLocksMu.Unlock()
}

func (s *Server) getUploadSessionLock(safeID string) *uploadSessionLock {
	s.uploadLocksMu.Lock()
	defer s.uploadLocksMu.Unlock()
	if s.uploadLocks == nil {
		s.uploadLocks = make(map[string]*uploadSessionLock)
	}
	ul := s.uploadLocks[safeID]
	if ul == nil {
		ul = &uploadSessionLock{lastUsed: time.Now()}
		s.uploadLocks[safeID] = ul
	}
	return ul
}

func (s *Server) deleteUploadSessionLock(safeID string, ul *uploadSessionLock) {
	s.uploadLocksMu.Lock()
	if cur, ok := s.uploadLocks[safeID]; ok && cur == ul {
		delete(s.uploadLocks, safeID)
	}
	s.uploadLocksMu.Unlock()
}

func (s *Server) saveAttachmentBytes(name, kind string, data []byte) (string, string, error) {
	if int64(len(data)) > MaxAttachmentBytes {
		return "", "", fmt.Errorf("attachment exceeds 512MiB limit")
	}
	safe := s.uniqueAttachmentName(name)
	dest := filepath.Join(s.Store.UploadsDir(), safe)
	if err := os.WriteFile(dest, data, 0o600); err != nil {
		return "", "", err
	}
	_ = kind
	return safe, dest, nil
}

func (s *Server) saveAttachmentReader(name, kind string, r io.Reader) (fileName, localPath, mimeType string, sizeBytes int64, err error) {
	uploadsDir := s.Store.UploadsDir()
	safe := s.uniqueAttachmentName(name)
	dest := filepath.Join(uploadsDir, safe)
	tmp, tErr := os.CreateTemp(uploadsDir, ".upload_*")
	if tErr != nil {
		return "", "", "", 0, tErr
	}
	tmpPath := tmp.Name()
	cleanupTmp := true
	defer func() {
		if cleanupTmp {
			_ = tmp.Close()
			_ = os.Remove(tmpPath)
		}
	}()

	var sniff [512]byte
	sniffLen := 0
	buf := make([]byte, 64*1024)
	limited := io.LimitReader(r, MaxAttachmentBytes+1)
	for {
		n, rErr := limited.Read(buf)
		if n > 0 {
			if sniffLen < len(sniff) {
				cp := copy(sniff[sniffLen:], buf[:n])
				sniffLen += cp
			}
			sizeBytes += int64(n)
			if sizeBytes > MaxAttachmentBytes {
				return "", "", "", 0, fmt.Errorf("attachment exceeds 512MiB limit")
			}
			if _, wErr := tmp.Write(buf[:n]); wErr != nil {
				return "", "", "", 0, wErr
			}
		}
		if rErr == io.EOF {
			break
		}
		if rErr != nil {
			return "", "", "", 0, rErr
		}
	}
	if sizeBytes == 0 {
		return "", "", "", 0, fmt.Errorf("empty attachment payload")
	}
	if cErr := tmp.Close(); cErr != nil {
		return "", "", "", 0, cErr
	}
	_ = os.Chmod(tmpPath, 0o600)
	if rErr := os.Rename(tmpPath, dest); rErr != nil {
		return "", "", "", 0, rErr
	}
	cleanupTmp = false
	_ = kind
	return safe, dest, detectAttachmentMimeType(safe, sniff[:sniffLen]), sizeBytes, nil
}

func (s *Server) appendAttachmentChunk(owner, uploadID, name, kind string, offset int64, chunk []byte, eof bool) (fileName, localPath, mimeType string, totalBytes int64, done bool, err error) {
	safeID := sanitizeUploadID(uploadID)
	if safeID == "" {
		return "", "", "", 0, false, fmt.Errorf("invalid uploadId")
	}
	if offset < 0 || int64(len(chunk)) > 8*1024*1024 {
		return "", "", "", 0, false, fmt.Errorf("invalid chunk offset or size")
	}
	uploadsDir := s.Store.UploadsDir()
	partPath := filepath.Join(uploadsDir, ".part_"+safeID)

	if offset == 0 {
		s.pruneStalePartFiles(uploadsDir)
	}
	ul := s.getUploadSessionLock(safeID)
	ul.mu.Lock()
	defer ul.mu.Unlock()

	if offset == 0 {
		if ul.owner != "" && owner != "" && ul.owner != owner {
			if st, sErr := os.Stat(partPath); sErr == nil && time.Since(st.ModTime()) < time.Hour {
				return "", "", "", 0, false, fmt.Errorf("uploadId already in use by another client")
			}
		}
		ul.owner = owner
		_ = os.Remove(partPath)
	} else if ul.owner != "" && owner != "" && ul.owner != owner {
		return "", "", "", 0, false, fmt.Errorf("uploadId belongs to another client")
	}
	ul.lastUsed = time.Now()

	var curSize int64
	if st, sErr := os.Stat(partPath); sErr == nil {
		curSize = st.Size()
	} else if offset != 0 {
		return "", "", "", 0, false, fmt.Errorf("upload session not found for offset %d", offset)
	}
	if offset != curSize {
		return "", "", "", curSize, false, fmt.Errorf("offset mismatch: got %d, expected %d", offset, curSize)
	}
	if curSize+int64(len(chunk)) > MaxAttachmentBytes {
		_ = os.Remove(partPath)
		s.deleteUploadSessionLock(safeID, ul)
		return "", "", "", curSize, false, fmt.Errorf("attachment exceeds 512MiB limit")
	}

	f, oErr := os.OpenFile(partPath, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if oErr != nil {
		return "", "", "", curSize, false, oErr
	}
	if len(chunk) > 0 {
		if _, wErr := f.Write(chunk); wErr != nil {
			_ = f.Close()
			return "", "", "", curSize, false, wErr
		}
	}
	if cErr := f.Close(); cErr != nil {
		return "", "", "", curSize, false, cErr
	}
	newSize := curSize + int64(len(chunk))
	if !eof {
		return "", "", "", newSize, false, nil
	}
	if newSize == 0 {
		_ = os.Remove(partPath)
		s.deleteUploadSessionLock(safeID, ul)
		return "", "", "", 0, false, fmt.Errorf("empty attachment payload")
	}

	safe := s.uniqueAttachmentName(name)
	dest := filepath.Join(uploadsDir, safe)
	if rErr := os.Rename(partPath, dest); rErr != nil {
		return "", "", "", newSize, false, rErr
	}
	s.deleteUploadSessionLock(safeID, ul)
	var sniff [512]byte
	sniffLen := 0
	if rf, rfErr := os.Open(dest); rfErr == nil {
		sniffLen, _ = rf.Read(sniff[:])
		_ = rf.Close()
	}
	_ = kind
	return safe, dest, detectAttachmentMimeType(safe, sniff[:sniffLen]), newSize, true, nil
}

func (s *Server) abortAttachmentUpload(owner, uploadID string) (bool, error) {
	safeID := sanitizeUploadID(uploadID)
	if safeID == "" {
		return false, fmt.Errorf("invalid uploadId")
	}
	uploadsDir := s.Store.UploadsDir()
	partPath := filepath.Join(uploadsDir, ".part_"+safeID)
	ul := s.getUploadSessionLock(safeID)
	ul.mu.Lock()
	defer ul.mu.Unlock()
	if ul.owner != "" && owner != "" && ul.owner != owner {
		return false, fmt.Errorf("uploadId belongs to another client")
	}
	existed := false
	if _, err := os.Stat(partPath); err == nil {
		existed = true
	}
	_ = os.Remove(partPath)
	s.deleteUploadSessionLock(safeID, ul)
	return existed, nil
}

func isActiveWebContentAttachment(fileName, contentType string) bool {
	ext := strings.ToLower(filepath.Ext(fileName))
	switch ext {
	case ".html", ".htm", ".xhtml", ".svg", ".svgz", ".xml", ".js", ".mjs", ".cjs", ".swf", ".mhtml":
		return true
	}
	ct := strings.ToLower(contentType)
	return strings.Contains(ct, "html") ||
		strings.Contains(ct, "svg") ||
		strings.Contains(ct, "javascript") ||
		strings.Contains(ct, "ecmascript") ||
		strings.Contains(ct, "xml")
}

func isSafeInlineAttachment(fileName, contentType string) bool {
	if isActiveWebContentAttachment(fileName, contentType) {
		return false
	}
	ct := strings.ToLower(strings.TrimSpace(strings.Split(contentType, ";")[0]))
	switch ct {
	case "image/png", "image/jpeg", "image/webp", "image/gif", "image/heic":
		return true
	}
	return strings.HasPrefix(ct, "audio/") || strings.HasPrefix(ct, "video/")
}

func (s *Server) handleAttachmentsUpload(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost && r.Method != http.MethodDelete {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if isCrossSiteBrowserRequest(r) {
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "forbidden cross-origin request"})
		return
	}
	owner := ""
	if s.isAuthorizedLoopbackRequest(r) {
		owner = "loopback"
	} else if devID, ok := s.Store.VerifyDeviceTokenDeviceID(extractBearerToken(r)); ok {
		owner = "dev:" + devID
	} else {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"ok": false, "error": "unauthorized"})
		return
	}
	if r.Method == http.MethodDelete {
		uploadID := strings.TrimSpace(r.URL.Query().Get("uploadId"))
		aborted, err := s.abortAttachmentUpload(owner, uploadID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "aborted": aborted})
		return
	}
	ct := r.Header.Get("Content-Type")
	isRawMode := strings.EqualFold(strings.TrimSpace(r.Header.Get("X-Milo-Upload-Mode")), "raw")
	hasQueryName := strings.TrimSpace(r.URL.Query().Get("name")) != ""
	if strings.Contains(ct, "application/json") && !isRawMode && !hasQueryName {
		var req struct {
			Name       string `json:"name"`
			Kind       string `json:"kind"`
			DataBase64 string `json:"dataBase64"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 45*1024*1024)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		dec, dErr := base64.StdEncoding.DecodeString(req.DataBase64)
		if dErr != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid base64"})
			return
		}
		fileName, localPath, err := s.saveAttachmentBytes(req.Name, req.Kind, dec)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		sniffEnd := len(dec)
		if sniffEnd > 512 {
			sniffEnd = 512
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":           true,
			"fileName":     fileName,
			"localPath":    localPath,
			"downloadPath": "/v1/attachments/" + fileName,
			"sizeBytes":    int64(len(dec)),
			"mimeType":     detectAttachmentMimeType(fileName, dec[:sniffEnd]),
		})
		return
	}

	name := r.URL.Query().Get("name")
	kind := r.URL.Query().Get("kind")
	uploadID := strings.TrimSpace(r.URL.Query().Get("uploadId"))
	if uploadID != "" {
		offset, oErr := strconv.ParseInt(strings.TrimSpace(r.URL.Query().Get("offset")), 10, 64)
		if oErr != nil || offset < 0 {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "invalid offset"})
			return
		}
		eofQ := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("eof")))
		eof := eofQ == "1" || eofQ == "true"
		chunk, err := io.ReadAll(io.LimitReader(r.Body, 8*1024*1024+1))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		if int64(len(chunk)) > 8*1024*1024 {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": "chunk exceeds 8MiB limit"})
			return
		}
		fileName, localPath, mimeType, totalBytes, done, err := s.appendAttachmentChunk(owner, uploadID, name, kind, offset, chunk, eof)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		if !done {
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":        true,
				"done":      false,
				"sizeBytes": totalBytes,
			})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":           true,
			"done":         true,
			"fileName":     fileName,
			"localPath":    localPath,
			"downloadPath": "/v1/attachments/" + fileName,
			"sizeBytes":    totalBytes,
			"mimeType":     mimeType,
		})
		return
	}

	fileName, localPath, mimeType, sizeBytes, err := s.saveAttachmentReader(name, kind, r.Body)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":           true,
		"fileName":     fileName,
		"localPath":    localPath,
		"downloadPath": "/v1/attachments/" + fileName,
		"sizeBytes":    sizeBytes,
		"mimeType":     mimeType,
	})
}

func (s *Server) handleAttachmentFetch(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if isCrossSiteBrowserRequest(r) {
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "forbidden cross-origin request"})
		return
	}
	if !s.isAuthorizedLoopbackRequest(r) && !s.Store.VerifyDeviceToken(extractBearerToken(r)) {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"ok": false, "error": "unauthorized"})
		return
	}
	relTail := strings.TrimPrefix(r.URL.Path, "/v1/attachments/")
	if strings.HasSuffix(relTail, "/thumb") {
		thumbName := strings.TrimSuffix(relTail, "/thumb")
		if strings.Contains(thumbName, "/") {
			http.NotFound(w, r)
			return
		}
		s.serveAttachmentThumbHTTP(w, r, thumbName)
		return
	}
	fullReal, err := s.resolveSafeUploadFile(relTail)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	var sniff [512]byte
	sniffLen := 0
	if f, oErr := os.Open(fullReal); oErr == nil {
		sniffLen, _ = f.Read(sniff[:])
		_ = f.Close()
	}
	baseName := filepath.Base(fullReal)
	ct := detectAttachmentMimeType(baseName, sniff[:sniffLen])
	if ct != "" {
		w.Header().Set("Content-Type", ct)
	}
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; sandbox")
	if !isSafeInlineAttachment(baseName, ct) {
		w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q", sanitizeAttachmentFileName(baseName)))
	}
	http.ServeFile(w, r, fullReal)
}

func (s *Server) computeSafetyFingerprint(clientPubKey, serverID string) string {
	if strings.TrimSpace(clientPubKey) == "" {
		return ""
	}
	_, _, code, _, err := crypto.DeriveDirectionalSessionAsHost(s.privKey, clientPubKey, serverID)
	if err != nil {
		return ""
	}
	return crypto.FormatSafetyCode(code)
}

func (s *Server) handlePairExchange(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if isCrossSiteBrowserRequest(r) {
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "forbidden cross-origin request"})
		return
	}
	rlKey := "pair:" + clientRateLimitKey(r)
	if s.pairAttemptBlocked(rlKey) {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"ok": false, "error": "尝试过于频繁，请稍后再试"})
		return
	}
	var req struct {
		OfferToken   string `json:"offerToken"`
		ClientPubKey string `json:"clientPubKey"`
		DeviceName   string `json:"deviceName"`
		Platform     string `json:"platform"`
		OSKind       string `json:"osKind"`
		DeviceID     string `json:"deviceId"`
		Transport    string `json:"transport"`
	}
	if json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&req) != nil {
		http.Error(w, "invalid json", http.StatusBadRequest)
		return
	}

	trustedLoopback := s.isAuthorizedLoopbackRequest(r)
	offerTok := strings.TrimSpace(req.OfferToken)
	offerOK := offerTok != "" && s.Store.VerifyOfferToken(offerTok)
	if !trustedLoopback && offerTok != "" && !offerOK {
		s.notePairFailure(rlKey)
		writeJSON(w, http.StatusUnauthorized, map[string]any{"ok": false, "error": "连接链接已过期，请在电脑端刷新二维码"})
		return
	}

	info := s.Store.HostInfo()
	safetyFP := s.computeSafetyFingerprint(req.ClientPubKey, info.ServerID)
	transport := strings.TrimSpace(req.Transport)
	if transport == "" {
		if trustedLoopback {
			transport = "SSH"
		} else {
			transport = "DIRECT"
		}
	}

	var dev proto.PairedDevice
	var token string
	var approved bool
	switch {
	case trustedLoopback:
		// Caller already proved host OS user ownership via ~/.milo/local_auth_token (local app or SSH tunnel).
		dev, token, approved = s.Store.RegisterOrRequestDeviceAutoApproved(
			req.DeviceID, req.DeviceName, req.Platform, req.OSKind,
			req.ClientPubKey, safetyFP, transport, r.RemoteAddr,
		)
	case offerOK:
		dev, token, approved = s.Store.RegisterOrRequestDeviceAuthenticated(
			req.DeviceID, req.DeviceName, req.Platform, req.OSKind,
			req.ClientPubKey, safetyFP, transport, r.RemoteAddr,
			true, false,
		)
	case !s.Store.RequireDeviceApproval():
		// Direct remote connection when host approval gate is off (default): rate-limited, immediate approval.
		s.notePairFailure(rlKey)
		dev, token, approved = s.Store.RegisterOrRequestDeviceAuthenticated(
			req.DeviceID, req.DeviceName, req.Platform, req.OSKind,
			req.ClientPubKey, safetyFP, transport, r.RemoteAddr,
			false, false,
		)
	default:
		// Host approval gate is explicitly enabled: tokenless requests stay PENDING and isolated from approved devices.
		s.notePairFailure(rlKey)
		dev = s.Store.RegisterUnauthenticatedApprovalRequest(
			req.DeviceID, req.DeviceName, req.Platform, req.OSKind,
			req.ClientPubKey, safetyFP, transport, r.RemoteAddr,
		)
		approved = false
	}

	if !approved {
		lang := s.Store.AppLanguage()
		s.Store.BroadcastEnvelope(proto.RpcEnvelope{
			Type: proto.EventNotify,
			Notify: &proto.NotifyEvent{
				Kind:             "deviceApprovalRequired",
				Title:            i18n.T(lang, "新设备请求连接", "New Device Pairing Request"),
				Body:             fmt.Sprintf(i18n.T(lang, "%s 请求连接，请在电脑端点击「允许」", "%s wants to connect. Click \"Allow\" on your computer."), dev.DeviceName),
				TargetID:         dev.DeviceID,
				TargetType:       "device",
				SenderID:         dev.DeviceID,
				SenderName:       dev.DeviceName,
				ConversationName: dev.DeviceName,
			},
			TimestampMs: time.Now().UnixMilli(),
		})
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":                false,
			"pendingApproval":   true,
			"deviceId":          dev.DeviceID,
			"approvalCode":      dev.ApprovalCode,
			"serverId":          info.ServerID,
			"hostName":          info.Name,
			"osKind":            info.OSKind,
			"hostPubKey":        s.pubB64,
			"safetyFingerprint": safetyFP,
			"error":             i18n.T(lang, "请在电脑上点击「允许」确认连接", "Click \"Allow\" on your computer to confirm connection"),
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                 true,
		"deviceId":           dev.DeviceID,
		"deviceToken":        token,
		"serverId":           info.ServerID,
		"hostName":           info.Name,
		"osKind":             info.OSKind,
		"endpoints":          info.Endpoints,
		"tailscaleEndpoints": info.TailscaleEndpoints,
		"tunnelUrl":          info.TunnelURL,
		"relayUrl":           info.RelayURL,
		"hostPubKey":         s.pubB64,
		"safetyFingerprint":  safetyFP,
	})
}

func (s *Server) handlePairStatus(w http.ResponseWriter, r *http.Request) {
	if isCrossSiteBrowserRequest(r) {
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "forbidden cross-origin request"})
		return
	}
	rlKey := "pair_status:" + clientRateLimitKey(r)
	if s.pairAttemptBlocked(rlKey) {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"ok": false, "error": "尝试过于频繁，请稍后再试"})
		return
	}
	deviceID := strings.TrimSpace(r.URL.Query().Get("deviceId"))
	approvalCode := strings.TrimSpace(r.URL.Query().Get("approvalCode"))
	status, dev, tok, codeMatched := s.Store.GetPendingDeviceStatusDetailed(deviceID, approvalCode)
	if status == "APPROVED" && tok != "" && dev != nil {
		info := s.Store.HostInfo()
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":                 true,
			"status":             "APPROVED",
			"deviceId":           dev.DeviceID,
			"deviceToken":        tok,
			"serverId":           info.ServerID,
			"hostName":           info.Name,
			"osKind":             info.OSKind,
			"endpoints":          info.Endpoints,
			"tailscaleEndpoints": info.TailscaleEndpoints,
			"tunnelUrl":          info.TunnelURL,
			"relayUrl":           info.RelayURL,
			"hostPubKey":         s.pubB64,
			"safetyFingerprint":  dev.SafetyFingerprint,
		})
		return
	}
	if status == "NOT_FOUND" || !codeMatched {
		s.notePairFailure(rlKey)
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     false,
		"status": status,
	})
}

func isAsyncLongRPC(method string) bool {
	switch method {
	case "terminal.exec",
		"bench.run",
		"sandbox.eval",
		"subscriptions.refresh",
		"models.refresh",
		"provider.configure",
		"provider.diagnose",
		"provider.checkUpdate",
		"provider.updateCli",
		"provider.authAction",
		"provider.opencodeConfig.get",
		"provider.opencodeConfig.set",
		"git.status", "git.branches", "git.checkout", "git.commit", "git.push",
		"git.pr.list", "git.prs", "git.pr.create",
		"git.issues.list", "git.issues",
		"project.create", "project.update", "project.diffRefresh",
		"workspace.scripts.list", "workspace.scripts.start", "workspace.scripts.stop",
		"studio.generateImage",
		"llm.quick",
		"chat.compact",
		"http.proxy",
		"tunnel.status", "tunnel.start", "tunnel.stop", "tunnel.configure",
		"tailscale.status", "tailscale.start", "tailscale.stop", "tailscale.logout",
		"attachment.upload", "attachment.uploadChunk", "attachment.uploadAbort",
		"attachment.fetch", "attachment.fetchChunk", "attachment.thumb":
		return true
	default:
		return false
	}
}

// isBrowserOrderedRPC routes interactive browser takeover lifecycle & input commands into a
// dedicated per-connection FIFO lane (browserCh) so:
//  1. hello / session.upsert / botConv.upsert / git.status never delay taps, keys, or scrolls;
//  2. attach -> resize -> input -> setControl -> detach execute strictly in wire order (detach can
//     never overtake a subsequent attach!).
func isBrowserOrderedRPC(method string) bool {
	switch method {
	case "browser.takeover.attach",
		"browser.takeover.detach",
		"browser.takeover.resize",
		"browser.takeover.setControl",
		"browser.takeover.input",
		"browser.takeover.fillCredentials",
		"browser.takeover.stop":
		return true
	default:
		return false
	}
}

func isBrowserAsyncRPC(method string) bool {
	return method == "browser.takeover.snapshot" || method == "bot.openBrowserTakeover"
}

type wsRekeySpec struct {
	hasE2EE         bool
	nkV2            bool
	binaryFrames    bool
	binaryEnvelopes bool
	e2eeKey         [32]byte
	s2cKey          [32]byte
	initSendSeq     uint64
}

type wsOutMsg struct {
	raw        []byte       // unsealed JSON payload (sealed in writeLoop under current outbound cipher)
	packed     []byte       // optional pre-packed [0xBE][gzip] / [0xBD][raw] shared across BroadcastEnvelope clients
	rekeyAfter *wsRekeySpec // if non-nil, atomically install new outbound E2EE keys right after writing raw
}

type wsClient struct {
	conn             *ws.Conn
	srv              *Server
	send             chan wsOutMsg
	latestBrowserBin atomic.Pointer[[]byte]
	browserFrameWake chan struct{}
	rpcCh            chan proto.RpcEnvelope
	browserCh        chan proto.RpcEnvelope
	asyncSem         chan struct{}
	done             chan struct{}
	once             sync.Once
	subOnce          sync.Once
	requireAuth       bool
	requireE2EE       bool
	remoteAddr        string
	detectedTransport string
	remoteRateKey     string
	devMu            sync.RWMutex
	deviceID         string
	callerID         string
	pendingPubKey    string
	safetyCode       string
	// Lock-free outbound capability flags queried by BroadcastEnvelope and browser streaming.
	wantBinaryFrames    atomic.Bool
	wantBinaryEnvelopes atomic.Bool
	// Read-side E2EE state (guarded by e2eeMu; mutated by handleE2EEUpgradeSync on read goroutine).
	e2eeMu  sync.RWMutex
	hasE2EE bool
	nkV2    bool
	e2eeKey [32]byte
	c2sKey  [32]byte
	recvWin crypto.ReplayWindow
	// Write-side E2EE state (owned EXCLUSIVELY by writeLoop — zero mutex contention on send path).
	wHasE2EE         bool
	wNKv2            bool
	wBinaryFrames    bool
	wBinaryEnvelopes bool
	wE2EEKey         [32]byte
	wS2CKey          [32]byte
	wSendSeq         uint64
}

func (c *wsClient) setPendingPubKey(pubKey, safety string) {
	c.devMu.Lock()
	c.pendingPubKey = strings.TrimSpace(pubKey)
	c.safetyCode = safety
	c.devMu.Unlock()
}

func (c *wsClient) getPendingPubKey() (string, string) {
	c.devMu.RLock()
	defer c.devMu.RUnlock()
	return c.pendingPubKey, c.safetyCode
}

func (c *wsClient) setDeviceID(id string) {
	id = strings.TrimSpace(id)
	if id == "" {
		return
	}
	c.devMu.Lock()
	c.deviceID = id
	c.callerID = "dev:" + id
	c.devMu.Unlock()
}

func (c *wsClient) getDeviceID() string {
	c.devMu.RLock()
	defer c.devMu.RUnlock()
	return c.deviceID
}

func (c *wsClient) getCallerID() string {
	c.devMu.RLock()
	defer c.devMu.RUnlock()
	return c.callerID
}

func (c *wsClient) ensureSubscribed() {
	c.subOnce.Do(func() {
		if c != nil && c.srv != nil {
			c.srv.Store.AddSubscriber(c)
		}
	})
}

var e2eeSealScratchPool = sync.Pool{
	New: func() any {
		b := make([]byte, 0, 8192)
		return &b
	},
}

const (
	binaryJSONRawMagic  byte = store.BinaryJSONRawMagic
	binaryJSONGzipMagic byte = store.BinaryJSONGzipMagic
)

// packBinaryJSONEnvelope encodes a JSON envelope as [0xBE][gzip(json)] when >=1.5KB and compressible
// (shrinking 1.5MB sync.snapshot down to ~100KB), or [0xBD][rawJSON] otherwise — zero Base64 overhead.
func packBinaryJSONEnvelope(b []byte) []byte {
	return store.PackBinaryJSONEnvelope(b)
}

func (c *wsClient) enqueueOut(out wsOutMsg, block bool) {
	if block {
		select {
		case c.send <- out:
		case <-c.done:
		default:
			tm := time.NewTimer(2 * time.Second)
			select {
			case c.send <- out:
			case <-c.done:
			case <-tm.C:
			}
			tm.Stop()
		}
		return
	}
	select {
	case c.send <- out:
	case <-c.done:
	default:
		// Never silently drop terminal completion/delta frames; close slow client so reconnect triggers clean snapshot recovery.
		go c.close()
	}
}

func (c *wsClient) NeedsPrepackedEnvelope() bool {
	return c.wantBinaryEnvelopes.Load()
}

func (c *wsClient) SendPrepacked(raw, packed []byte) {
	c.enqueueOut(wsOutMsg{raw: raw, packed: packed}, false)
}

func (c *wsClient) SendBytes(b []byte) {
	c.enqueueOut(wsOutMsg{raw: b}, false)
}

func (c *wsClient) streamSubID() string {
	return fmt.Sprintf("ws:%p", c)
}

// TrySendBestEffort enqueues high-frequency live browser frames only when the outbound queue has
// generous headroom, never disconnecting slow clients and never burning nkV2 sequence counters.
func (c *wsClient) TrySendBestEffort(b []byte) bool {
	select {
	case <-c.done:
		return false
	default:
	}
	if len(c.send) >= 48 {
		return false
	}
	select {
	case c.send <- wsOutMsg{raw: b}:
		return true
	case <-c.done:
		return false
	default:
		return false
	}
}

// TrySendBestEffortBinary stages a raw binary browser frame into a 1-slot latest-only lane and wakes
// writeLoop to seal & transmit it right as the socket is ready — zero stale frame queueing, zero
// wasted AEAD sequence numbers, and zero Head-of-Line blocking ahead of control/RPC replies.
func (c *wsClient) TrySendBestEffortBinary(plain []byte) bool {
	if len(plain) == 0 {
		return false
	}
	select {
	case <-c.done:
		return false
	default:
	}
	if len(c.send) >= 64 || c.browserFrameWake == nil {
		return false
	}
	if !c.wantBinaryFrames.Load() {
		return false
	}
	cp := append([]byte(nil), plain...)
	c.latestBrowserBin.Store(&cp)
	select {
	case c.browserFrameWake <- struct{}{}:
	default:
	}
	return true
}

func (c *wsClient) binarySendFunc() func([]byte) bool {
	if !c.wantBinaryFrames.Load() {
		return nil
	}
	return c.TrySendBestEffortBinary
}

// coalesceQueuedScrollRPC merges back-to-back queued fire-and-forget "scroll", "touchMove", "mouseMove",
// or "text" inputs for the same browser session so high-RTT TCP bursts never starve subsequent taps or keys.
func coalesceQueuedScrollRPC(ch chan proto.RpcEnvelope, first proto.RpcEnvelope) (proto.RpcEnvelope, *proto.RpcEnvelope) {
	if ch == nil || first.Method != "browser.takeover.input" || first.ID != "" {
		return first, nil
	}
	var p1 orchestrator.BrowserTakeoverInputParams
	if json.Unmarshal(first.Params, &p1) != nil {
		return first, nil
	}
	act1 := strings.ToLower(strings.TrimSpace(p1.Action))
	if act1 != "scroll" && act1 != "touchmove" && act1 != "mousemove" && act1 != "text" {
		return first, nil
	}
	merged := false
	for i := 0; i < 48; i++ {
		select {
		case next := <-ch:
			if next.Method == "browser.takeover.input" && next.ID == "" {
				var p2 orchestrator.BrowserTakeoverInputParams
				if json.Unmarshal(next.Params, &p2) == nil &&
					strings.ToLower(strings.TrimSpace(p2.Action)) == act1 &&
					p2.SessionID == p1.SessionID {
					switch act1 {
					case "scroll":
						p1.DeltaX += p2.DeltaX
						p1.DeltaY += p2.DeltaY
						if p2.X != 0 || p2.Y != 0 {
							p1.X = p2.X
							p1.Y = p2.Y
						}
					case "text":
						p1.Text += p2.Text
					default:
						p1.X = p2.X
						p1.Y = p2.Y
					}
					merged = true
					continue
				}
			}
			if merged {
				first.Params = mustJSON(p1)
			}
			return first, &next
		default:
			if merged {
				first.Params = mustJSON(p1)
			}
			return first, nil
		}
	}
	if merged {
		first.Params = mustJSON(p1)
	}
	return first, nil
}

func (c *wsClient) enqueueRPC(env proto.RpcEnvelope) {
	// Zero-queue fast bypass for browser frame ACKs so frame credits & RTT tracking never wait behind input RPCs.
	if env.Method == "browser.takeover.ack" && c.srv != nil && c.srv.Engine != nil {
		var p struct {
			SessionID string `json:"sessionId"`
			Seq       uint64 `json:"seq"`
		}
		if json.Unmarshal(env.Params, &p) == nil {
			c.srv.Engine.AckBrowserTakeoverFrame(c.streamSubID(), p.SessionID, p.Seq)
		}
		if env.ID != "" {
			okTrue := true
			if raw, err := json.Marshal(proto.RpcEnvelope{
				ID:     env.ID,
				Type:   proto.EventRpcResult,
				OK:     &okTrue,
				Result: mustJSON(map[string]any{"ok": true}),
			}); err == nil {
				c.SendBytes(raw)
			}
		}
		return
	}
	if isBrowserOrderedRPC(env.Method) {
		if c.browserCh != nil {
			select {
			case c.browserCh <- env:
				return
			case <-c.done:
				return
			default:
				if env.ID == "" {
					return
				}
				tm := time.NewTimer(2 * time.Second)
				defer tm.Stop()
				select {
				case c.browserCh <- env:
				case <-c.done:
				case <-tm.C:
					c.sendRPCBusyError(env.ID)
				}
				return
			}
		}
	}
	if isBrowserAsyncRPC(env.Method) || isAsyncLongRPC(env.Method) {
		go func() {
			if c.asyncSem != nil {
				select {
				case c.asyncSem <- struct{}{}:
					defer func() { <-c.asyncSem }()
				case <-c.done:
					return
				}
			}
			c.srv.dispatchRPC(c, env)
		}()
		return
	}
	if c.rpcCh == nil {
		go c.srv.dispatchRPC(c, env)
		return
	}
	select {
	case c.rpcCh <- env:
	case <-c.done:
	default:
		if env.ID == "" {
			return
		}
		tm := time.NewTimer(2 * time.Second)
		defer tm.Stop()
		select {
		case c.rpcCh <- env:
		case <-c.done:
		case <-tm.C:
			c.sendRPCBusyError(env.ID)
		}
	}
}

func (c *wsClient) sendRPCBusyError(reqID string) {
	if reqID == "" {
		return
	}
	okFalse := false
	if raw, err := json.Marshal(proto.RpcEnvelope{
		ID:    reqID,
		Type:  proto.EventRpcResult,
		OK:    &okFalse,
		Error: "rpc queue busy",
	}); err == nil {
		c.SendBytes(raw)
	}
}

func (c *wsClient) browserLoop() {
	var carry *proto.RpcEnvelope
	for {
		var env proto.RpcEnvelope
		if carry != nil {
			env = *carry
			carry = nil
		} else {
			select {
			case <-c.done:
				return
			case env = <-c.browserCh:
			}
		}
		merged, next := coalesceQueuedScrollRPC(c.browserCh, env)
		carry = next
		c.srv.dispatchRPC(c, merged)
	}
}

func (c *wsClient) rpcLoop() {
	var carry *proto.RpcEnvelope
	for {
		var env proto.RpcEnvelope
		if carry != nil {
			env = *carry
			carry = nil
		} else {
			select {
			case <-c.done:
				return
			case env = <-c.rpcCh:
			}
		}
		merged, next := coalesceQueuedScrollRPC(c.rpcCh, env)
		carry = next
		c.srv.dispatchRPC(c, merged)
	}
}

func (c *wsClient) close() {
	c.once.Do(func() {
		close(c.done)
		if c.srv != nil && c.srv.Engine != nil {
			c.srv.Engine.DetachBrowserClientEverywhere(c.streamSubID())
		}
		c.srv.unregisterWSClient(c)
		c.srv.Store.RemoveSubscriber(c)
		_ = c.conn.Close()
	})
}

func (c *wsClient) writeLoop() {
	defer c.close()
	pingTicker := time.NewTicker(12 * time.Second)
	defer pingTicker.Stop()

	sealAndWriteMsg := func(msg wsOutMsg) bool {
		if len(msg.raw) > 0 {
			var err error
			if !c.wHasE2EE {
				err = c.conn.WriteText(msg.raw)
			} else if c.wNKv2 && c.wBinaryEnvelopes {
				packed := msg.packed
				if len(packed) == 0 {
					packed = store.PackBinaryJSONEnvelope(msg.raw)
				}
				c.wSendSeq++
				sp := e2eeSealScratchPool.Get().(*[]byte)
				sealed, sErr := crypto.SealCounterFrameAppend((*sp)[:0], c.wS2CKey[:], crypto.DirServerToClient, c.wSendSeq, packed)
				if sErr == nil {
					err = c.conn.WriteBinary(sealed)
				}
				if cap(sealed) <= 256*1024 {
					*sp = sealed[:0]
				} else {
					*sp = make([]byte, 0, 8192)
				}
				e2eeSealScratchPool.Put(sp)
			} else {
				sp := e2eeSealScratchPool.Get().(*[]byte)
				var sealed []byte
				var sErr error
				var prefix string
				if c.wNKv2 {
					c.wSendSeq++
					sealed, sErr = crypto.SealCounterFrameAppend((*sp)[:0], c.wS2CKey[:], crypto.DirServerToClient, c.wSendSeq, msg.raw)
					prefix = `{"e2ee2":"`
				} else {
					sealed, sErr = crypto.SealWithRandomNonceAppend((*sp)[:0], c.wE2EEKey[:], nil, msg.raw)
					prefix = `{"e2ee":"`
				}
				if sErr == nil {
					encLen := base64.StdEncoding.EncodedLen(len(sealed))
					wrapper := make([]byte, len(prefix)+encLen+2)
					copy(wrapper[:len(prefix)], prefix)
					base64.StdEncoding.Encode(wrapper[len(prefix):len(prefix)+encLen], sealed)
					copy(wrapper[len(prefix)+encLen:], `"}`)
					err = c.conn.WriteText(wrapper)
				}
				if cap(sealed) <= 256*1024 {
					*sp = sealed[:0]
				} else {
					*sp = make([]byte, 0, 8192)
				}
				e2eeSealScratchPool.Put(sp)
			}
			if err != nil {
				return false
			}
		}
		if rk := msg.rekeyAfter; rk != nil {
			c.wHasE2EE = rk.hasE2EE
			c.wNKv2 = rk.nkV2
			c.wBinaryFrames = rk.binaryFrames
			c.wBinaryEnvelopes = rk.binaryEnvelopes
			c.wE2EEKey = rk.e2eeKey
			c.wS2CKey = rk.s2cKey
			c.wSendSeq = rk.initSendSeq
		}
		return true
	}

	for {
		// Priority drain: always flush RPC replies, rekeys, & sync deltas ahead of best-effort browser frames.
		select {
		case <-c.done:
			return
		case msg := <-c.send:
			if !sealAndWriteMsg(msg) {
				return
			}
			continue
		default:
		}

		select {
		case <-c.done:
			return
		case msg := <-c.send:
			if !sealAndWriteMsg(msg) {
				return
			}
		case <-c.browserFrameWake:
			ptr := c.latestBrowserBin.Swap(nil)
			if ptr == nil || len(*ptr) == 0 {
				continue
			}
			if len(c.send) > 0 {
				// An earlier-sequenced control packet or rekey is queued; flush c.send first.
				c.latestBrowserBin.CompareAndSwap(nil, ptr)
				select {
				case c.browserFrameWake <- struct{}{}:
				default:
				}
				continue
			}
			if !c.wHasE2EE || !c.wNKv2 || !c.wBinaryFrames {
				continue
			}
			c.wSendSeq++
			sp := e2eeSealScratchPool.Get().(*[]byte)
			sealed, sErr := crypto.SealCounterFrameAppend((*sp)[:0], c.wS2CKey[:], crypto.DirServerToClient, c.wSendSeq, *ptr)
			var wErr error
			if sErr == nil {
				wErr = c.conn.WriteBinary(sealed)
			}
			if cap(sealed) <= 256*1024 {
				*sp = sealed[:0]
			} else {
				*sp = make([]byte, 0, 8192)
			}
			e2eeSealScratchPool.Put(sp)
			if wErr != nil {
				return
			}
		case <-pingTicker.C:
			if err := c.conn.WritePing([]byte("milo")); err != nil {
				return
			}
		}
	}
}

func isTailscaleIP(ip net.IP) bool {
	if ip == nil {
		return false
	}
	if ip4 := ip.To4(); ip4 != nil {
		return ip4[0] == 100 && ip4[1] >= 64 && ip4[1] <= 127
	}
	ip16 := ip.To16()
	return len(ip16) == 16 &&
		ip16[0] == 0xfd && ip16[1] == 0x7a &&
		ip16[2] == 0x11 && ip16[3] == 0x5c &&
		ip16[4] == 0xa1 && ip16[5] == 0xe0
}

func extractIPFromAddrString(raw string) net.IP {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return nil
	}
	host := trimmed
	if h, _, err := net.SplitHostPort(trimmed); err == nil {
		host = h
	}
	host = strings.Trim(host, "[]")
	if idx := strings.IndexByte(host, '%'); idx >= 0 {
		host = host[:idx]
	}
	return net.ParseIP(host)
}

func classifyWSRequestTransport(r *http.Request) string {
	if r == nil {
		return "LAN"
	}
	remoteIP := extractIPFromAddrString(r.RemoteAddr)
	var localIP net.IP
	if la, ok := r.Context().Value(http.LocalAddrContextKey).(net.Addr); ok && la != nil {
		localIP = extractIPFromAddrString(la.String())
	}
	if strings.TrimSpace(r.Header.Get("Cf-Connecting-Ip")) != "" ||
		strings.TrimSpace(r.Header.Get("Cf-Ray")) != "" ||
		((remoteIP == nil || remoteIP.IsLoopback()) && strings.TrimSpace(r.Header.Get("X-Forwarded-For")) != "") {
		return "TUNNEL"
	}
	if isTailscaleIP(remoteIP) || isTailscaleIP(localIP) {
		return "TAILSCALE"
	}
	if remoteIP != nil && remoteIP.IsLoopback() {
		return "LOCAL"
	}
	if remoteIP != nil && (remoteIP.IsPrivate() || remoteIP.IsLinkLocalUnicast()) {
		return "LAN"
	}
	if remoteIP != nil {
		return "TUNNEL"
	}
	return "LAN"
}

func (s *Server) handleWS(w http.ResponseWriter, r *http.Request) {
	if isCrossSiteBrowserRequest(r) {
		http.Error(w, "forbidden cross-origin websocket", http.StatusForbidden)
		return
	}
	trustedLoopback := s.isAuthorizedLoopbackRequest(r)
	authedDeviceID := ""
	callerID := "loopback"
	wantE2EE := r.URL.Query().Get("e2ee") == "1"
	rateKey := clientRateLimitKey(r)
	if !trustedLoopback {
		tok := extractBearerToken(r)
		if tok != "" {
			if devID, tokOK := s.Store.VerifyDeviceTokenDeviceID(tok); tokOK {
				authedDeviceID = devID
				callerID = "dev:" + devID
			} else {
				http.Error(w, "unauthorized: invalid device token", http.StatusUnauthorized)
				return
			}
		} else if wantE2EE && strings.TrimSpace(r.URL.Query().Get("offerToken")) == "" {
			// Pre-auth E2EE upgrade mode: client verifies hostPubKey via nk-v2 BEFORE sending
			// deviceToken (pair.auth) or offerToken (pair.exchange) inside the encrypted channel.
			callerID = "unauth:" + rateKey
		} else {
			http.Error(w, "unauthorized: valid device token or local auth token required (complete /v1/pair/exchange first)", http.StatusUnauthorized)
			return
		}
	}
	conn, err := ws.Upgrade(w, r)
	if err != nil {
		return
	}
	conn.SetReadTimeout(90 * time.Second)
	cl := &wsClient{
		conn:             conn,
		srv:              s,
		send:             make(chan wsOutMsg, 512),
		browserFrameWake: make(chan struct{}, 1),
		rpcCh:            make(chan proto.RpcEnvelope, 128),
		browserCh:        make(chan proto.RpcEnvelope, 256),
		asyncSem:         make(chan struct{}, 8),
		done:             make(chan struct{}),
		requireAuth:       !trustedLoopback,
		requireE2EE:       wantE2EE,
		remoteAddr:        r.RemoteAddr,
		detectedTransport: classifyWSRequestTransport(r),
		remoteRateKey:     rateKey,
		deviceID:          authedDeviceID,
		callerID:          callerID,
	}
	s.registerWSClient(cl)
	go cl.writeLoop()
	go cl.rpcLoop()
	go cl.browserLoop()

	// Only direct unproxied loopback connections without ?e2ee=1 receive an immediate unencrypted snapshot;
	// remote/tunnel/proxied or ?e2ee=1 clients receive state and subscribe only after upgrade/RPC.
	if !wantE2EE && trustedLoopback {
		cl.ensureSubscribed()
		snap := s.Store.Snapshot()
		if b, mErr := json.Marshal(proto.RpcEnvelope{
			Type:        proto.EventSyncSnapshot,
			Snapshot:    &snap,
			TimestampMs: time.Now().UnixMilli(),
		}); mErr == nil {
			cl.SendBytes(b)
		}
	}

	defer cl.close()
	for {
		op, raw, err := conn.ReadMessage()
		if err != nil {
			return
		}
		// Unwrap E2EE envelope if active: once upgraded, BOTH v1 and v2 MUST reject plaintext frames.
		cl.e2eeMu.RLock()
		e2eeActive := cl.hasE2EE
		isNKv2 := cl.nkV2
		e2eeKey := cl.e2eeKey
		c2sKey := cl.c2sKey
		cl.e2eeMu.RUnlock()
		if !e2eeActive && op == ws.OpBinary {
			return
		}
		if e2eeActive {
			if op == ws.OpBinary {
				if !isNKv2 {
					return
				}
				plain, oErr := crypto.OpenCounterFrame(c2sKey[:], crypto.DirClientToServer, &cl.recvWin, raw)
				if oErr != nil {
					return
				}
				raw = plain
			} else {
				var box struct {
					E2EE  string `json:"e2ee"`
					E2EE2 string `json:"e2ee2"`
				}
				if json.Unmarshal(raw, &box) != nil {
					if isNKv2 {
						return
					}
					continue
				}
				if isNKv2 {
					if box.E2EE2 == "" {
						return
					}
					pkt, dErr := base64.StdEncoding.DecodeString(box.E2EE2)
					if dErr != nil {
						return
					}
					plain, oErr := crypto.OpenCounterFrame(c2sKey[:], crypto.DirClientToServer, &cl.recvWin, pkt)
					if oErr != nil {
						return
					}
					raw = plain
				} else {
					if box.E2EE == "" {
						continue
					}
					pkt, dErr := base64.StdEncoding.DecodeString(box.E2EE)
					if dErr != nil {
						continue
					}
					plain, oErr := crypto.OpenChaCha20Poly1305(e2eeKey[:], nil, pkt)
					if oErr != nil {
						continue
					}
					raw = plain
				}
			}
			// Delay auto-TouchDevice until after unmarshaling env so an encrypted pair.status
			// poll does not clear ApprovalAckCodes before GetPendingDeviceStatusDetailed runs.
		}

		var env proto.RpcEnvelope
		if json.Unmarshal(raw, &env) != nil {
			continue
		}
		// First AEAD-authenticated C2S frame cryptographically proves possession of clientPubKey's private key.
		if e2eeActive && cl.getDeviceID() == "" && env.Method != "pair.status" {
			if pendPub, _ := cl.getPendingPubKey(); pendPub != "" {
				if dev, ok := s.Store.VerifyDeviceByPubKey(pendPub); ok {
					cl.setDeviceID(dev.DeviceID)
					s.Store.TouchDevice(dev.DeviceID, cl.detectedTransport, cl.remoteAddr)
				}
			}
		}
		if env.Method == "ping" || env.Type == "ping" {
			pong, _ := json.Marshal(proto.RpcEnvelope{
				ID:          env.ID,
				Type:        proto.EventPong,
				TimestampMs: time.Now().UnixMilli(),
			})
			cl.SendBytes(pong)
			continue
		}
		if env.Method == "e2ee.upgrade" {
			s.handleE2EEUpgradeSync(cl, env)
			continue
		}
		if cl.requireE2EE && !e2eeActive {
			okFalse := false
			errResp, _ := json.Marshal(proto.RpcEnvelope{
				ID:    env.ID,
				Type:  proto.EventRpcResult,
				OK:    &okFalse,
				Error: "e2ee.upgrade required before RPC",
			})
			cl.SendBytes(errResp)
			return
		}
		cl.enqueueRPC(env)
	}
}

type relayPeerSubscriber struct {
	targetID         string
	srv              *Server
	devMu            sync.RWMutex
	deviceID         string
	shared           [32]byte
	c2sKey           [32]byte
	s2cKey           [32]byte
	nkV2             bool
	binaryFrames     atomic.Bool
	sendSeq          atomic.Uint64
	recvWin          crypto.ReplayWindow
	pubKey           [32]byte
	cliPubB64        string
	safetyCode       string
	authorized       atomic.Bool
	subOnce          sync.Once
	resyncNeeded     atomic.Bool
	resyncCh         chan struct{}
	writeFn          func(msgType, targetID string, sealed []byte) error
	send             chan []byte
	latestBrowserBin atomic.Pointer[[]byte]
	browserFrameWake chan struct{}
	rpcCh            chan proto.RpcEnvelope
	browserCh        chan proto.RpcEnvelope
	asyncSem         chan struct{}
	done             chan struct{}
	once             sync.Once
}

func (p *relayPeerSubscriber) setDeviceID(id string) {
	id = strings.TrimSpace(id)
	if id == "" {
		return
	}
	p.devMu.Lock()
	p.deviceID = id
	p.devMu.Unlock()
}

func (p *relayPeerSubscriber) getDeviceID() string {
	p.devMu.RLock()
	defer p.devMu.RUnlock()
	return p.deviceID
}

func (p *relayPeerSubscriber) getCallerID() string {
	if id := p.getDeviceID(); id != "" {
		return "dev:" + id
	}
	return "relay:" + p.targetID
}

func (p *relayPeerSubscriber) ensureSubscribed(srv *Server) {
	p.subOnce.Do(func() {
		srv.Store.AddSubscriber(p)
	})
}

func (p *relayPeerSubscriber) isClosed() bool {
	select {
	case <-p.done:
		return true
	default:
		return false
	}
}

func (p *relayPeerSubscriber) SendBytes(b []byte) {
	select {
	case <-p.done:
		return
	default:
	}
	select {
	case p.send <- b:
	default:
		// Channel saturated: flag snapshot resync so terminal/final state transitions are never silently lost.
		p.resyncNeeded.Store(true)
		select {
		case p.resyncCh <- struct{}{}:
		default:
		}
	}
}

func (p *relayPeerSubscriber) streamSubID() string {
	return fmt.Sprintf("relay:%s:%p", p.targetID, p)
}

func (p *relayPeerSubscriber) TrySendBestEffort(b []byte) bool {
	select {
	case <-p.done:
		return false
	default:
	}
	if len(p.send) >= 48 {
		return false
	}
	select {
	case p.send <- b:
		return true
	case <-p.done:
		return false
	default:
		return false
	}
}

func (p *relayPeerSubscriber) TrySendBestEffortBinary(plain []byte) bool {
	if len(plain) == 0 || !p.nkV2 || !p.binaryFrames.Load() || p.browserFrameWake == nil {
		return false
	}
	select {
	case <-p.done:
		return false
	default:
	}
	if len(p.send) >= 64 {
		return false
	}
	cp := append([]byte(nil), plain...)
	p.latestBrowserBin.Store(&cp)
	select {
	case p.browserFrameWake <- struct{}{}:
	default:
	}
	return true
}

func (p *relayPeerSubscriber) enqueueRPC(srv *Server, env proto.RpcEnvelope) {
	// Zero-queue fast bypass for browser frame ACKs over Relay too.
	if env.Method == "browser.takeover.ack" && p.authorized.Load() && srv != nil && srv.Engine != nil {
		var ap struct {
			SessionID string `json:"sessionId"`
			Seq       uint64 `json:"seq"`
		}
		if json.Unmarshal(env.Params, &ap) == nil {
			srv.Engine.AckBrowserTakeoverFrame(p.streamSubID(), ap.SessionID, ap.Seq)
		}
		if env.ID != "" {
			okTrue := true
			if resBytes, err := json.Marshal(proto.RpcEnvelope{
				ID:     env.ID,
				Type:   proto.EventRpcResult,
				OK:     &okTrue,
				Result: mustJSON(map[string]any{"ok": true}),
			}); err == nil {
				p.SendBytes(resBytes)
			}
		}
		return
	}
	if isBrowserOrderedRPC(env.Method) && p.browserCh != nil {
		select {
		case p.browserCh <- env:
			return
		case <-p.done:
			return
		default:
			if env.ID == "" {
				return
			}
			tm := time.NewTimer(2 * time.Second)
			defer tm.Stop()
			select {
			case p.browserCh <- env:
			case <-p.done:
			case <-tm.C:
				p.sendRPCBusyError(env.ID)
			}
			return
		}
	}
	if isBrowserAsyncRPC(env.Method) || isAsyncLongRPC(env.Method) {
		go func() {
			if p.asyncSem != nil {
				select {
				case p.asyncSem <- struct{}{}:
					defer func() { <-p.asyncSem }()
				case <-p.done:
					return
				}
			}
			resEnv := srv.executeRelayPeerRPC(p, env)
			if env.ID != "" || resEnv.Type != proto.EventRpcResult {
				resBytes, _ := json.Marshal(resEnv)
				p.SendBytes(resBytes)
			}
		}()
		return
	}
	if p.rpcCh == nil {
		go func() {
			resEnv := srv.executeRelayPeerRPC(p, env)
			if env.ID != "" || resEnv.Type != proto.EventRpcResult {
				resBytes, _ := json.Marshal(resEnv)
				p.SendBytes(resBytes)
			}
		}()
		return
	}
	select {
	case p.rpcCh <- env:
	case <-p.done:
	default:
		if env.ID == "" {
			return
		}
		tm := time.NewTimer(2 * time.Second)
		defer tm.Stop()
		select {
		case p.rpcCh <- env:
		case <-p.done:
		case <-tm.C:
			p.sendRPCBusyError(env.ID)
		}
	}
}

func (p *relayPeerSubscriber) sendRPCBusyError(reqID string) {
	if reqID == "" {
		return
	}
	okFalse := false
	if resBytes, err := json.Marshal(proto.RpcEnvelope{
		ID:    reqID,
		Type:  proto.EventRpcResult,
		OK:    &okFalse,
		Error: "rpc queue busy",
	}); err == nil {
		p.SendBytes(resBytes)
	}
}

func (p *relayPeerSubscriber) sealAndWrite(plain []byte) error {
	var sealed []byte
	var err error
	msgType := "relay.msg"
	if p.nkV2 {
		var seq uint64
		if p.srv != nil {
			seq = p.srv.nextRelayS2CSeq(p.s2cKey)
		} else {
			seq = p.sendSeq.Add(1)
		}
		sealed, err = crypto.SealCounterFrameAppend(nil, p.s2cKey[:], crypto.DirServerToClient, seq, plain)
		msgType = "relay.msg2"
	} else {
		sealed, err = crypto.SealWithRandomNonce(p.shared[:], nil, plain)
	}
	if err != nil {
		return err
	}
	return p.writeFn(msgType, p.targetID, sealed)
}

func (p *relayPeerSubscriber) rpcLoop(srv *Server) {
	var carry *proto.RpcEnvelope
	for {
		var reqEnv proto.RpcEnvelope
		if carry != nil {
			reqEnv = *carry
			carry = nil
		} else {
			select {
			case <-p.done:
				return
			case reqEnv = <-p.rpcCh:
			}
		}
		merged, next := coalesceQueuedScrollRPC(p.rpcCh, reqEnv)
		carry = next
		resEnv := srv.executeRelayPeerRPC(p, merged)
		if merged.ID != "" || resEnv.Type != proto.EventRpcResult {
			resBytes, _ := json.Marshal(resEnv)
			p.SendBytes(resBytes)
		}
	}
}

func (p *relayPeerSubscriber) browserLoop(srv *Server) {
	var carry *proto.RpcEnvelope
	for {
		var reqEnv proto.RpcEnvelope
		if carry != nil {
			reqEnv = *carry
			carry = nil
		} else {
			select {
			case <-p.done:
				return
			case reqEnv = <-p.browserCh:
			}
		}
		merged, next := coalesceQueuedScrollRPC(p.browserCh, reqEnv)
		carry = next
		resEnv := srv.executeRelayPeerRPC(p, merged)
		if merged.ID != "" || resEnv.Type != proto.EventRpcResult {
			resBytes, _ := json.Marshal(resEnv)
			p.SendBytes(resBytes)
		}
	}
}

func (p *relayPeerSubscriber) run(srv *Server) {
	defer p.close(srv)
	go p.rpcLoop(srv)
	if p.browserCh != nil {
		go p.browserLoop(srv)
	}
	for {
		// Priority drain: flush control/RPC/sync payloads ahead of best-effort browser frames.
		select {
		case <-p.done:
			return
		case plain := <-p.send:
			if wErr := p.sealAndWrite(plain); wErr != nil {
				return
			}
			continue
		default:
		}

		select {
		case <-p.done:
			return
		case <-p.resyncCh:
			if p.resyncNeeded.Swap(false) && p.authorized.Load() {
				snap := srv.Store.Snapshot()
				if rawSnap, err := json.Marshal(proto.RpcEnvelope{
					Type:        proto.EventSyncSnapshot,
					Snapshot:    &snap,
					TimestampMs: time.Now().UnixMilli(),
				}); err == nil {
					if wErr := p.sealAndWrite(rawSnap); wErr != nil {
						return
					}
				}
			}
		case plain := <-p.send:
			if wErr := p.sealAndWrite(plain); wErr != nil {
				return
			}
		case <-p.browserFrameWake:
			ptr := p.latestBrowserBin.Swap(nil)
			if ptr == nil || len(*ptr) == 0 {
				continue
			}
			if wErr := p.sealAndWrite(*ptr); wErr != nil {
				return
			}
		}
	}
}

func (p *relayPeerSubscriber) close(srv *Server) {
	p.once.Do(func() {
		close(p.done)
		if srv != nil && srv.Engine != nil {
			srv.Engine.DetachBrowserClientEverywhere(p.streamSubID())
		}
		srv.unregisterRelayPeer(p)
		srv.Store.RemoveSubscriber(p)
	})
}

func (s *Server) StopRelayClient() {
	s.relayMu.Lock()
	if s.relayCancel != nil {
		s.relayCancel()
		s.relayCancel = nil
	}
	s.relayMu.Unlock()
}

// StartRelayClient maintains a host-side connection to the Relay Hub with live bi-directional
// E2EE streaming (snapshots, deltas, notifications) across NAT boundaries.
func (s *Server) StartRelayClient(ctx context.Context, relayAddr, relayPath string) {
	rctx, cancel := context.WithCancel(ctx)
	s.relayMu.Lock()
	if s.relayCancel != nil {
		s.relayCancel()
	}
	s.relayCancel = cancel
	s.relayMu.Unlock()

	go func() {
		backoff := 150 * time.Millisecond
		for {
			if rctx.Err() != nil {
				return
			}
			info := s.Store.HostInfo()
			q := url.Values{}
			q.Set("serverId", info.ServerID)
			q.Set("pubKey", s.pubB64)
			if ht := s.relayHostToken(info.ServerID); ht != "" {
				q.Set("hostToken", ht)
			}
			fullPath := relayPath + "?" + q.Encode()
			conn, err := ws.Dial(relayAddr, fullPath, nil, 5*time.Second)
			if err != nil {
				select {
				case <-rctx.Done():
					return
				case <-time.After(backoff):
					if backoff < 3*time.Second {
						backoff *= 2
						if backoff > 3*time.Second {
							backoff = 3 * time.Second
						}
					}
					continue
				}
			}
			conn.SetReadTimeout(45 * time.Second)
			backoff = 150 * time.Millisecond

			var writeMu sync.Mutex
			writeRelayMsg := func(msgType, targetID string, sealed []byte) error {
				outCtrl, _ := json.Marshal(relay.RelayControl{
					Type:     msgType,
					TargetID: targetID,
					Payload:  base64.StdEncoding.EncodeToString(sealed),
				})
				writeMu.Lock()
				defer writeMu.Unlock()
				return conn.WriteText(outCtrl)
			}

			peers := make(map[string]*relayPeerSubscriber, 8)
			pctx, cancelPing := context.WithCancel(rctx)
			go func(c *ws.Conn) {
				tk := time.NewTicker(15 * time.Second)
				defer tk.Stop()
				for {
					select {
					case <-pctx.Done():
						_ = c.Close()
						return
					case <-tk.C:
						writeMu.Lock()
						wErr := c.WritePing(nil)
						writeMu.Unlock()
						if wErr != nil {
							return
						}
					}
				}
			}(conn)

			for {
				_, raw, err := conn.ReadMessage()
				if err != nil {
					break
				}
				var ctrl relay.RelayControl
				if json.Unmarshal(raw, &ctrl) != nil {
					continue
				}
				if ctrl.Type == "relay.peer_disconnected" {
					if peer, ok := peers[ctrl.TargetID]; ok {
						delete(peers, ctrl.TargetID)
						peer.close(s)
					}
					continue
				}
				if ctrl.Payload == "" {
					continue
				}
				isV2 := ctrl.Type == "relay.msg2"
				minPkt := 32 + 28
				if isV2 {
					minPkt = 32 + 24
				}
				pkt, dErr := base64.StdEncoding.DecodeString(ctrl.Payload)
				if dErr != nil || len(pkt) < minPkt {
					continue
				}
				var cliPub [32]byte
				copy(cliPub[:], pkt[:32])
				peer := peers[ctrl.TargetID]
				var env proto.RpcEnvelope
				if peer != nil && !peer.isClosed() && peer.pubKey == cliPub && peer.nkV2 == isV2 {
					var plain []byte
					var oErr error
					if isV2 {
						plain, oErr = crypto.OpenCounterFrame(peer.c2sKey[:], crypto.DirClientToServer, &peer.recvWin, pkt[32:])
					} else {
						plain, oErr = crypto.OpenChaCha20Poly1305(peer.shared[:], nil, pkt[32:])
					}
					if oErr != nil {
						continue
					}
					if !s.claimRelayPacketDigest(sha256.Sum256(pkt)) {
						continue
					}
					if json.Unmarshal(plain, &env) != nil {
						continue
					}
				} else {
					cliPubB64 := base64.StdEncoding.EncodeToString(pkt[:32])
					var candC2S, candS2C, candShared [32]byte
					var candRecvWin crypto.ReplayWindow
					var candSafety string
					var plain []byte
					var oErr error
					if isV2 {
						c2s, s2c, fp, _, kErr := crypto.DeriveDirectionalSessionAsHost(s.privKey, cliPubB64, info.ServerID)
						if kErr != nil {
							continue
						}
						candC2S, candS2C = c2s, s2c
						candSafety = crypto.FormatSafetyCode(fp)
						plain, oErr = crypto.OpenCounterFrame(candC2S[:], crypto.DirClientToServer, &candRecvWin, pkt[32:])
					} else {
						derived, kErr := crypto.DeriveSharedKey(s.privKey, cliPubB64, info.ServerID)
						if kErr != nil {
							continue
						}
						candShared = derived
						candSafety = s.computeSafetyFingerprint(cliPubB64, info.ServerID)
						plain, oErr = crypto.OpenChaCha20Poly1305(candShared[:], nil, pkt[32:])
					}
					if oErr != nil {
						// Forged or corrupted packet header: do NOT close an existing peer or allocate goroutines.
						continue
					}
					if json.Unmarshal(plain, &env) != nil {
						continue
					}
					_, pubAuth := s.Store.VerifyDeviceByPubKey(cliPubB64)
					isPreAuth := env.Method == "pair.auth" || env.Method == "pair.exchange" || env.Method == "pair.status" || env.Method == "ping"
					// Never let an unapproved key tear down an active authorized peer on the same targetID.
					if peer != nil && !peer.isClosed() && peer.authorized.Load() && !pubAuth {
						continue
					}
					if !pubAuth && !isPreAuth {
						// Reject unauthenticated non-pairing RPCs statelessly (zero goroutines / zero peer map allocation)
						// while still delivering an encrypted "unauthorized" reply when this targetID has no active peer.
						if (peer == nil || peer.isClosed()) && env.ID != "" && s.claimRelayPacketDigest(sha256.Sum256(pkt)) {
							okFalse := false
							unauthPlain, mErr := json.Marshal(proto.RpcEnvelope{
								ID:    env.ID,
								Type:  proto.EventRpcResult,
								OK:    &okFalse,
								Error: "unauthorized: pair or approve device first",
							})
							if mErr == nil {
								if isV2 {
									seq := s.nextRelayS2CSeq(candS2C)
									if sealed, sErr := crypto.SealCounterFrameAppend(nil, candS2C[:], crypto.DirServerToClient, seq, unauthPlain); sErr == nil {
										_ = writeRelayMsg("relay.msg2", ctrl.TargetID, sealed)
									}
								} else if sealed, sErr := crypto.SealWithRandomNonce(candShared[:], nil, unauthPlain); sErr == nil {
									_ = writeRelayMsg("relay.msg", ctrl.TargetID, sealed)
								}
							}
						}
						continue
					}
					if peer == nil && len(peers) >= 64 {
						evicted := false
						for tid, existingPeer := range peers {
							if existingPeer == nil || existingPeer.isClosed() {
								delete(peers, tid)
								evicted = true
								break
							}
						}
						if !evicted {
							for tid, existingPeer := range peers {
								if !existingPeer.authorized.Load() {
									existingPeer.close(s)
									delete(peers, tid)
									evicted = true
									break
								}
							}
						}
						if !evicted && !pubAuth {
							continue
						}
					}
					if !s.claimRelayPacketDigest(sha256.Sum256(pkt)) {
						continue
					}
					if peer != nil {
						peer.close(s)
					}
					peer = &relayPeerSubscriber{
						targetID:         ctrl.TargetID,
						srv:              s,
						pubKey:           cliPub,
						cliPubB64:        cliPubB64,
						nkV2:             isV2,
						c2sKey:           candC2S,
						s2cKey:           candS2C,
						shared:           candShared,
						recvWin:          candRecvWin,
						safetyCode:       candSafety,
						resyncCh:         make(chan struct{}, 1),
						writeFn:          writeRelayMsg,
						send:             make(chan []byte, 512),
						browserFrameWake: make(chan struct{}, 1),
						rpcCh:            make(chan proto.RpcEnvelope, 128),
						browserCh:        make(chan proto.RpcEnvelope, 256),
						asyncSem:         make(chan struct{}, 8),
						done:             make(chan struct{}),
					}
					peers[ctrl.TargetID] = peer
					s.registerRelayPeer(peer)
					go peer.run(s)
				}
				// Authorization: only after AEAD succeeds (proving private-key possession) and
				// excluding pair.status (which consumes ApprovalAckCodes itself on token handoff).
				if !peer.authorized.Load() && env.Method != "pair.status" {
					if dev, pubAuth := s.Store.VerifyDeviceByPubKey(peer.cliPubB64); pubAuth {
						peer.setDeviceID(dev.DeviceID)
						peer.authorized.Store(true)
						s.Store.TouchDevice(dev.DeviceID, "RELAY", "")
						peer.ensureSubscribed(s)
					}
				}
				peer.enqueueRPC(s, env)
			}
			for _, peer := range peers {
				peer.close(s)
			}
			cancelPing()
			_ = conn.Close()
		}
	}()
}

func (s *Server) executeRelayPeerRPC(p *relayPeerSubscriber, env proto.RpcEnvelope) proto.RpcEnvelope {
	okTrue := true
	okFalse := false
	switch env.Method {
	case "ping":
		return proto.RpcEnvelope{ID: env.ID, Type: proto.EventPong, TimestampMs: time.Now().UnixMilli()}
	case "pair.exchange":
		var req struct {
			OfferToken string `json:"offerToken"`
			DeviceName string `json:"deviceName"`
			Platform   string `json:"platform"`
			OSKind     string `json:"osKind"`
			DeviceID   string `json:"deviceId"`
		}
		_ = json.Unmarshal(env.Params, &req)
		rlKey := "pair_relay:" + p.getCallerID()
		if s.pairAttemptBlocked(rlKey) {
			return proto.RpcEnvelope{ID: env.ID, Type: proto.EventRpcResult, OK: &okFalse, Error: "尝试过于频繁，请稍后再试"}
		}
		offerTok := strings.TrimSpace(req.OfferToken)
		tokenOK := offerTok != "" && s.Store.VerifyOfferToken(offerTok)
		if offerTok != "" && !tokenOK {
			s.notePairFailure(rlKey)
			return proto.RpcEnvelope{ID: env.ID, Type: proto.EventRpcResult, OK: &okFalse, Error: "连接链接已过期，请在电脑端刷新二维码"}
		}
		if !tokenOK {
			s.notePairFailure(rlKey)
		}
		// Relay AEAD has already cryptographically proved possession of p.cliPubB64's private key:
		// RegisterOrRequestDeviceAuthenticated isolates any mismatched/empty-pubkey existing slot while
		// allowing the same verified public key to retrieve its token once approved on the host.
		dev, tok, approved := s.Store.RegisterOrRequestDeviceAuthenticated(
			req.DeviceID, req.DeviceName, req.Platform, req.OSKind,
			p.cliPubB64, p.safetyCode, "RELAY", "relay",
			tokenOK, true,
		)
		info := s.Store.HostInfo()
		if !approved {
			lang := s.Store.AppLanguage()
			s.Store.BroadcastEnvelope(proto.RpcEnvelope{
				Type: proto.EventNotify,
				Notify: &proto.NotifyEvent{
					Kind:             "deviceApprovalRequired",
					Title:            i18n.T(lang, "新设备请求通过远程中继连接", "New Device Relay Pairing Request"),
					Body:             fmt.Sprintf(i18n.T(lang, "%s 请求连接，请在电脑端点击「允许」", "%s wants to connect. Click \"Allow\" on your computer."), dev.DeviceName),
					TargetID:         dev.DeviceID,
					TargetType:       "device",
					SenderID:         dev.DeviceID,
					SenderName:       dev.DeviceName,
					ConversationName: dev.DeviceName,
				},
				TimestampMs: time.Now().UnixMilli(),
			})
			return proto.RpcEnvelope{
				ID:    env.ID,
				Type:  proto.EventRpcResult,
				OK:    &okFalse,
				Error: i18n.T(lang, "请在电脑端点击「允许」确认连接，允许后重试即可", "Click \"Allow\" on your computer to confirm, then retry"),
				Result: mustJSON(map[string]any{
					"ok":                false,
					"pendingApproval":   true,
					"deviceId":          dev.DeviceID,
					"approvalCode":      dev.ApprovalCode,
					"serverId":          info.ServerID,
					"hostName":          info.Name,
					"osKind":            info.OSKind,
					"hostPubKey":        s.pubB64,
					"safetyFingerprint": p.safetyCode,
				}),
			}
		}
		p.setDeviceID(dev.DeviceID)
		p.authorized.Store(true)
		p.ensureSubscribed(s)
		return proto.RpcEnvelope{
			ID:   env.ID,
			Type: proto.EventRpcResult,
			OK:   &okTrue,
			Result: mustJSON(map[string]any{
				"ok":                 true,
				"deviceId":           dev.DeviceID,
				"deviceToken":        tok,
				"serverId":           info.ServerID,
				"hostName":           info.Name,
				"osKind":             info.OSKind,
				"endpoints":          info.Endpoints,
				"tailscaleEndpoints": info.TailscaleEndpoints,
				"tunnelUrl":          info.TunnelURL,
				"relayUrl":           info.RelayURL,
				"hostPubKey":         s.pubB64,
				"safetyFingerprint":  p.safetyCode,
			}),
		}

	case "pair.status":
		rlKey := "pair_status_relay:" + p.getCallerID()
		if s.pairAttemptBlocked(rlKey) {
			return proto.RpcEnvelope{ID: env.ID, Type: proto.EventRpcResult, OK: &okFalse, Error: "尝试过于频繁，请稍后再试"}
		}
		var req struct {
			DeviceID     string `json:"deviceId"`
			ApprovalCode string `json:"approvalCode"`
		}
		_ = json.Unmarshal(env.Params, &req)
		status, dev, tok, codeMatched := s.Store.GetPendingDeviceStatusDetailed(
			strings.TrimSpace(req.DeviceID), strings.TrimSpace(req.ApprovalCode),
		)
		if status == "APPROVED" && tok != "" && dev != nil {
			p.setDeviceID(dev.DeviceID)
			p.authorized.Store(true)
			s.Store.TouchDevice(dev.DeviceID, "RELAY", "")
			p.ensureSubscribed(s)
			info := s.Store.HostInfo()
			return proto.RpcEnvelope{
				ID:   env.ID,
				Type: proto.EventRpcResult,
				OK:   &okTrue,
				Result: mustJSON(map[string]any{
					"ok":                 true,
					"status":             "APPROVED",
					"deviceId":           dev.DeviceID,
					"deviceToken":        tok,
					"serverId":           info.ServerID,
					"hostName":           info.Name,
					"osKind":             info.OSKind,
					"endpoints":          info.Endpoints,
					"tailscaleEndpoints": info.TailscaleEndpoints,
					"tunnelUrl":          info.TunnelURL,
					"relayUrl":           info.RelayURL,
					"hostPubKey":         s.pubB64,
					"safetyFingerprint":  dev.SafetyFingerprint,
				}),
			}
		}
		if status == "NOT_FOUND" || !codeMatched {
			s.notePairFailure(rlKey)
		}
		return proto.RpcEnvelope{
			ID:   env.ID,
			Type: proto.EventRpcResult,
			OK:   &okTrue,
			Result: mustJSON(map[string]any{
				"ok":     false,
				"status": status,
			}),
		}

	case "pair.auth":
		var req struct {
			DeviceToken string `json:"deviceToken"`
		}
		_ = json.Unmarshal(env.Params, &req)
		if req.DeviceToken != "" {
			if devID, ok := s.Store.VerifyDeviceTokenDeviceID(req.DeviceToken); ok {
				p.setDeviceID(devID)
				p.authorized.Store(true)
				p.ensureSubscribed(s)
				s.Store.TouchDevice(devID, "RELAY", "relay")
				info := s.Store.HostInfo()
				return proto.RpcEnvelope{
					ID:   env.ID,
					Type: proto.EventRpcResult,
					OK:   &okTrue,
					Result: mustJSON(map[string]any{
						"ok":                true,
						"deviceId":          devID,
						"serverId":          info.ServerID,
						"hostName":          info.Name,
						"osKind":            info.OSKind,
						"transport":         "RELAY",
						"safetyFingerprint": p.safetyCode,
					}),
				}
			}
		}
		if dev, ok := s.Store.VerifyDeviceByPubKey(p.cliPubB64); ok {
			p.setDeviceID(dev.DeviceID)
			p.authorized.Store(true)
			p.ensureSubscribed(s)
			s.Store.TouchDevice(dev.DeviceID, "RELAY", "relay")
			info := s.Store.HostInfo()
			return proto.RpcEnvelope{
				ID:   env.ID,
				Type: proto.EventRpcResult,
				OK:   &okTrue,
				Result: mustJSON(map[string]any{
					"ok":                true,
					"deviceId":          dev.DeviceID,
					"serverId":          info.ServerID,
					"hostName":          info.Name,
					"osKind":            info.OSKind,
					"transport":         "RELAY",
					"safetyFingerprint": p.safetyCode,
				}),
			}
		}
		return proto.RpcEnvelope{ID: env.ID, Type: proto.EventRpcResult, OK: &okFalse, Error: "unauthorized: invalid device token or key"}
	}

	if !p.authorized.Load() {
		return proto.RpcEnvelope{
			ID:    env.ID,
			Type:  proto.EventRpcResult,
			OK:    &okFalse,
			Error: "unauthorized: pair or approve device first",
		}
	}
	if devID := p.getDeviceID(); devID != "" && !s.Store.VerifyDeviceByID(devID) {
		p.authorized.Store(false)
		p.close(s)
		return proto.RpcEnvelope{
			ID:    env.ID,
			Type:  proto.EventRpcResult,
			OK:    &okFalse,
			Error: "unauthorized: device access revoked",
		}
	}
	var relayBinSend func([]byte) bool
	if p.nkV2 {
		if env.Method == "browser.takeover.attach" {
			var ap orchestrator.BrowserTakeoverAttachParams
			if json.Unmarshal(env.Params, &ap) == nil && ap.BinaryFrames {
				p.binaryFrames.Store(true)
			}
		}
		if p.binaryFrames.Load() {
			relayBinSend = p.TrySendBestEffortBinary
		}
	}
	return s.executeSyncRPCForClient(p.getCallerID(), p.streamSubID(), p.setDeviceID, p.TrySendBestEffort, relayBinSend, env)
}

func (s *Server) handleE2EEUpgradeSync(cl *wsClient, env proto.RpcEnvelope) {
	var p struct {
		ClientPubKey    string `json:"clientPubKey"`
		Protocol        string `json:"protocol"`
		ClientNonce     string `json:"clientNonce"`
		BinaryFrames    bool   `json:"binaryFrames"`
		BinaryEnvelopes bool   `json:"binaryEnvelopes"`
	}
	if json.Unmarshal(env.Params, &p) == nil && p.ClientPubKey != "" {
		cl.e2eeMu.RLock()
		alreadyE2EE := cl.hasE2EE
		alreadyNKv2 := cl.nkV2
		cl.e2eeMu.RUnlock()
		if alreadyE2EE && alreadyNKv2 {
			if !strings.EqualFold(strings.TrimSpace(p.Protocol), "nk-v2") {
				okFalse := false
				resp, _ := json.Marshal(proto.RpcEnvelope{
					ID:    env.ID,
					Type:  proto.EventRpcResult,
					OK:    &okFalse,
					Error: "e2ee downgrade from nk-v2 is forbidden",
				})
				cl.SendBytes(resp)
				return
			}
		}
		info := s.Store.HostInfo()
		if strings.EqualFold(strings.TrimSpace(p.Protocol), "nk-v2") {
			clientNonce := strings.TrimSpace(p.ClientNonce)
			serverNonce := ""
			var c2s, s2c [32]byte
			var safetyCode uint32
			var initSendSeq uint64
			var err error
			if clientNonce != "" {
				serverNonce, err = crypto.GenerateRandomNonceB64(32)
				if err == nil {
					c2s, s2c, safetyCode, _, err = crypto.DeriveDirectionalSessionAsHostWithNonces(s.privKey, p.ClientPubKey, info.ServerID, clientNonce, serverNonce)
				}
			} else {
				c2s, s2c, safetyCode, _, err = crypto.DeriveDirectionalSessionAsHost(s.privKey, p.ClientPubKey, info.ServerID)
				if err == nil {
					if firstSeq := s.nextRelayS2CSeq(s2c); firstSeq > 0 {
						initSendSeq = firstSeq - 1
					}
				}
			}
			if err == nil {
				ok := true
				safetyStr := crypto.FormatSafetyCode(safetyCode)
				cl.setPendingPubKey(p.ClientPubKey, safetyStr)
				resMap := map[string]any{
					"hostPubKey":      s.pubB64,
					"serverId":        info.ServerID,
					"protocol":        "nk-v2",
					"safetyCode":      safetyStr,
					"transport":       cl.detectedTransport,
					"binaryFrames":    p.BinaryFrames,
					"binaryEnvelopes": p.BinaryEnvelopes,
				}
				if serverNonce != "" {
					resMap["serverNonce"] = serverNonce
				}
				resp, _ := json.Marshal(proto.RpcEnvelope{
					ID:     env.ID,
					Type:   proto.EventRpcResult,
					OK:     &ok,
					Result: mustJSON(resMap),
				})
				// Enqueue the reply + in-band rekey atomically as a single wsOutMsg so writeLoop
				// seals and sends the reply under the PRIOR cipher state, then immediately switches
				// to the new session keys and resets wSendSeq with zero interleaving possible.
				cl.enqueueOut(wsOutMsg{
					raw: resp,
					rekeyAfter: &wsRekeySpec{
						hasE2EE:         true,
						nkV2:            true,
						binaryFrames:    p.BinaryFrames,
						binaryEnvelopes: p.BinaryEnvelopes,
						s2cKey:          s2c,
						initSendSeq:     initSendSeq,
					},
				}, true)
				cl.e2eeMu.Lock()
				cl.c2sKey = c2s
				cl.nkV2 = true
				cl.hasE2EE = true
				cl.recvWin = crypto.ReplayWindow{}
				cl.e2eeMu.Unlock()
				cl.wantBinaryFrames.Store(p.BinaryFrames)
				cl.wantBinaryEnvelopes.Store(p.BinaryEnvelopes)
				return
			}
		} else if shared, err := crypto.DeriveSharedKey(s.privKey, p.ClientPubKey, info.ServerID); err == nil {
			ok := true
			cl.setPendingPubKey(p.ClientPubKey, s.computeSafetyFingerprint(p.ClientPubKey, info.ServerID))
			resp, _ := json.Marshal(proto.RpcEnvelope{
				ID:     env.ID,
				Type:   proto.EventRpcResult,
				OK:     &ok,
				Result: mustJSON(map[string]string{"hostPubKey": s.pubB64, "serverId": info.ServerID}),
			})
			cl.enqueueOut(wsOutMsg{
				raw: resp,
				rekeyAfter: &wsRekeySpec{
					hasE2EE: true,
					nkV2:    false,
					e2eeKey: shared,
				},
			}, true)
			cl.e2eeMu.Lock()
			cl.e2eeKey = shared
			cl.nkV2 = false
			cl.hasE2EE = true
			cl.recvWin = crypto.ReplayWindow{}
			cl.e2eeMu.Unlock()
			cl.wantBinaryFrames.Store(false)
			cl.wantBinaryEnvelopes.Store(false)
			return
		}
	}
	okFalse := false
	resp, _ := json.Marshal(proto.RpcEnvelope{
		ID:    env.ID,
		Type:  proto.EventRpcResult,
		OK:    &okFalse,
		Error: "invalid clientPubKey",
	})
	cl.SendBytes(resp)
}

func (s *Server) dispatchRPC(cl *wsClient, env proto.RpcEnvelope) {
	if cl.requireAuth {
		devID := cl.getDeviceID()
		if devID == "" {
			if env.Method != "pair.auth" && env.Method != "pair.exchange" && env.Method != "pair.status" && env.Method != "ping" {
				okFalse := false
				if raw, err := json.Marshal(proto.RpcEnvelope{
					ID:    env.ID,
					Type:  proto.EventRpcResult,
					OK:    &okFalse,
					Error: "unauthorized: pair or approve device first",
				}); err == nil {
					cl.SendBytes(raw)
				}
				return
			}
		} else if !s.Store.VerifyDeviceByID(devID) {
			cl.close()
			return
		}
	}
	callerKey := cl.getCallerID()
	if cl.requireAuth && cl.getDeviceID() == "" && cl.remoteRateKey != "" {
		callerKey = cl.remoteRateKey
	}
	if env.Method == "pair.exchange" {
		pendPub, _ := cl.getPendingPubKey()
		var rawMap map[string]any
		if json.Unmarshal(env.Params, &rawMap) == nil {
			if rawMap == nil {
				rawMap = map[string]any{}
			}
			if pendPub != "" {
				if cp, _ := rawMap["clientPubKey"].(string); strings.TrimSpace(cp) == "" {
					rawMap["clientPubKey"] = pendPub
				}
				rawMap["_wsHandshakedPub"] = pendPub
			} else {
				delete(rawMap, "_wsHandshakedPub")
			}
			env.Params = mustJSON(rawMap)
		}
	}
	resEnv := s.executeSyncRPCForClient(callerKey, cl.streamSubID(), func(devID string) {
		cl.setDeviceID(devID)
		s.Store.TouchDevice(devID, cl.detectedTransport, cl.remoteAddr)
	}, cl.TrySendBestEffort, cl.binarySendFunc(), env)
	if !cl.requireAuth || cl.getDeviceID() != "" {
		cl.ensureSubscribed()
	}
	// Skip writing unused rpc.result replies for fire-and-forget transient RPCs (scroll/ack/mouseMove)
	// so they never waste downlink bandwidth or E2EE CPU competing with live video frames.
	if env.ID == "" && resEnv.Type == proto.EventRpcResult {
		return
	}
	if raw, err := json.Marshal(resEnv); err == nil {
		cl.SendBytes(raw)
	}
}

func (s *Server) executeSyncRPC(env proto.RpcEnvelope) proto.RpcEnvelope {
	return s.executeSyncRPCForCaller("", nil, env)
}

func (s *Server) executeSyncRPCForCaller(callerID string, onDeviceAuth func(string), env proto.RpcEnvelope) proto.RpcEnvelope {
	return s.executeSyncRPCForClient(callerID, callerID, onDeviceAuth, nil, nil, env)
}

func (s *Server) executeSyncRPCForClient(callerID, streamSubID string, onDeviceAuth func(string), bestEffortSend func([]byte) bool, bestEffortBinarySend func([]byte) bool, env proto.RpcEnvelope) proto.RpcEnvelope {
	okTrue := true
	okFalse := false
	reply := func(res any, errMsg string) proto.RpcEnvelope {
		var raw json.RawMessage
		if res != nil {
			raw = mustJSON(res)
		}
		if errMsg != "" {
			return proto.RpcEnvelope{ID: env.ID, Type: proto.EventRpcResult, OK: &okFalse, Error: errMsg, Result: raw}
		}
		return proto.RpcEnvelope{ID: env.ID, Type: proto.EventRpcResult, OK: &okTrue, Result: raw}
	}

	ctx := context.Background()
	switch env.Method {
	case "hello":
		var p struct {
			LastRev         uint64                      `json:"lastRev"`
			StateHash       string                      `json:"stateHash,omitempty"`
			SeedImport      *proto.WorkspaceSyncSnapshot `json:"seedImport,omitempty"`
			CompactSnapshot bool                        `json:"compactSnapshot,omitempty"`
		}
		_ = json.Unmarshal(env.Params, &p)
		if p.SeedImport != nil {
			s.Engine.ImportMissingSeeds(p.SeedImport)
		}
		if p.LastRev > 0 {
			if deltas, ok := s.Store.DeltasSince(p.LastRev); ok {
				stateMismatch := false
				if len(deltas) == 0 && strings.TrimSpace(p.StateHash) != "" {
					stateMismatch = s.Store.StateHash() != p.StateHash
				}
				if !stateMismatch {
					return proto.RpcEnvelope{
						ID:          env.ID,
						Type:        proto.EventSyncBatch,
						OK:          &okTrue,
						Deltas:      deltas,
						TimestampMs: time.Now().UnixMilli(),
					}
				}
			}
		}
		snap := s.Store.Snapshot()
		if p.CompactSnapshot {
			for i := range snap.Projects {
				snap.Projects[i].DiffFiles = nil
			}
			for i := range snap.Sessions {
				snap.Sessions[i].DiffFiles = nil
			}
		}
		return proto.RpcEnvelope{
			ID:          env.ID,
			Type:        proto.EventSyncSnapshot,
			OK:          &okTrue,
			Snapshot:    &snap,
			TimestampMs: time.Now().UnixMilli(),
		}

	case "chat.send":
		var p orchestrator.ChatSendParams
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		sess, asstID := s.Engine.SendChat(ctx, p)
		if sess.ID == "" {
			return reply(nil, "session is locked or archived")
		}
		return reply(map[string]any{"sessionId": sess.ID, "assistantMessageId": asstID}, "")

	case "chat.steer":
		var p struct {
			SessionID string             `json:"sessionId"`
			Prompt    string             `json:"prompt"`
			Text      string             `json:"text"`
			Atts      []proto.Attachment `json:"attachments,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		msgText := p.Prompt
		if strings.TrimSpace(msgText) == "" {
			msgText = p.Text
		}
		sess, asstID := s.Engine.SendChat(ctx, orchestrator.ChatSendParams{
			SessionID:   p.SessionID,
			Text:        msgText,
			Attachments: p.Atts,
			Behavior:    "steer",
		})
		if sess.ID == "" {
			return reply(nil, "session is locked or archived")
		}
		return reply(map[string]any{"sessionId": sess.ID, "assistantMessageId": asstID}, "")

	case "chat.queueRemove":
		var p struct {
			SessionID string `json:"sessionId"`
			PromptID  string `json:"promptId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(map[string]any{"removed": s.Engine.RemoveChatQueuedPrompt(p.SessionID, p.PromptID)}, "")

	case "chat.queuePromoteSteer":
		var p struct {
			SessionID string `json:"sessionId"`
			PromptID  string `json:"promptId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		sess, asstID, ok := s.Engine.PromoteChatQueueToSteer(ctx, p.SessionID, p.PromptID)
		return reply(map[string]any{"promoted": ok, "sessionId": sess.ID, "assistantMessageId": asstID}, "")

	case "chat.stop":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(map[string]any{"stopped": s.Engine.StopChat(p.SessionID)}, "")

	case "chat.regenerate":
		var p struct {
			SessionID          string `json:"sessionId"`
			AssistantMessageID string `json:"assistantMessageId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		current := s.chatForMutation(p.SessionID, true)
		if current == nil || current.IsLocked || current.IsArchived {
			return reply(nil, "session not editable")
		}
		target := -1
		for j := len(current.Messages) - 1; j >= 0; j-- {
			m := current.Messages[j]
			if !m.IsUser && (p.AssistantMessageID == "" || m.ID == p.AssistantMessageID) {
				target = j
				break
			}
		}
		if target < 1 || current.Messages[target].ID == "" {
			return reply(nil, "no user prompt for regeneration")
		}
		prompt := current.Messages[target-1]
		if !prompt.IsUser || prompt.ID == "" || (strings.TrimSpace(prompt.Text) == "" && len(prompt.Attachments) == 0) {
			return reply(nil, "no user prompt for regeneration")
		}
		if current.IsRunning {
			s.Engine.StopChat(p.SessionID)
		}
		_, asstID := s.Engine.SendChat(ctx, orchestrator.ChatSendParams{
			SessionID: p.SessionID, Text: prompt.Text, Attachments: prompt.Attachments,
			UserMessageID: prompt.ID, AssistantMsgID: current.Messages[target].ID,
			ReplaceFromID: current.Messages[target].ID, Behavior: "interrupt",
		})
		if asstID == "" {
			return reply(nil, "session changed during regeneration")
		}
		return reply(map[string]any{"assistantMessageId": asstID}, "")

	case "chat.editResend":
		var p struct {
			SessionID          string             `json:"sessionId"`
			UserMessageID      string             `json:"userMessageId"`
			NewText            string             `json:"newText"`
			NewUserMessageID   string             `json:"newUserMessageId,omitempty"`
			AssistantMessageID string             `json:"assistantMessageId,omitempty"`
			Attachments        []proto.Attachment `json:"attachments,omitempty"`
		}
		_ = json.Unmarshal(env.Params, &p)
		current := s.chatForMutation(p.SessionID, true)
		if current == nil || current.IsLocked || current.IsArchived || p.UserMessageID == "" {
			return reply(nil, "session not editable")
		}
		for _, m := range current.Messages {
			if m.ID != p.UserMessageID || !m.IsUser {
				continue
			}
			if len(p.Attachments) == 0 {
				p.Attachments = m.Attachments
			}
			if strings.TrimSpace(p.NewText) == "" && len(p.Attachments) == 0 {
				return reply(nil, "empty prompt")
			}
			if current.IsRunning {
				s.Engine.StopChat(p.SessionID)
			}
			sess, asstID := s.Engine.SendChat(ctx, orchestrator.ChatSendParams{
				SessionID: p.SessionID, Text: p.NewText, UserMessageID: p.NewUserMessageID, AssistantMsgID: p.AssistantMessageID,
				Attachments: p.Attachments, Behavior: "interrupt", ReplaceFromID: p.UserMessageID,
			})
			if asstID == "" {
				return reply(nil, "session changed during edit")
			}
			return reply(map[string]any{"sessionId": sess.ID, "assistantMessageId": asstID}, "")
		}
		return reply(nil, "target user message not found")

	case "chat.fork":
		var p struct {
			SourceSessionID string  `json:"sourceSessionId"`
			UpToMessageID   *string `json:"upToMessageId"`
			TargetProjectID *string `json:"targetProjectId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		var forked proto.ChatSession
		s.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for _, src := range d.Sessions {
				if src.ID == p.SourceSessionID {
					cut := len(src.Messages)
					if p.UpToMessageID != nil {
						for idx, m := range src.Messages {
							if m.ID == *p.UpToMessageID {
								cut = idx + 1
								break
							}
						}
					}
					sliced := append([]proto.ChatMessage(nil), src.Messages[:cut]...)
					lbl := "分叉自 · " + src.Title
					projID := p.TargetProjectID
					if projID == nil {
						projID = src.ProjectID
					}
					forked = proto.ChatSession{
						ID:              s.Store.NextID("sess_fork"),
						Title:           src.Title + " · 分叉",
						ProjectID:       projID,
						GroupLabel:      src.GroupLabel,
						ModelName:       src.ModelName,
						UpdatedAt:       "刚刚",
						UpdatedAtMs:     time.Now().UnixMilli(),
						Messages:        sliced,
						ProviderName:    src.ProviderName,
						ReasoningEffort: src.ReasoningEffort,
						Permission:      src.Permission,
						FastMode:        src.FastMode,
						PlanMode:        src.PlanMode,
						MultiAgentMode:  src.MultiAgentMode,
						ForkedFromLabel: &lbl,
						SubagentStatus:  "COMPLETED",
						HasCustomTitle:  true,
					}
					d.Sessions = append([]proto.ChatSession{forked}, d.Sessions...)
					cp := store.CloneSession(forked)
					forked = cp
					return proto.DeltaPatch{Session: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		return reply(forked, "")

	case "chat.compact":
		var p struct {
			SessionID string `json:"sessionId"`
			Saved     int    `json:"saved"`
		}
		_ = json.Unmarshal(env.Params, &p)
		saved, summary := s.Engine.CompactChat(ctx, p.SessionID)
		if saved == 0 && p.Saved > 0 {
			s.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
				for i := range d.Sessions {
					if d.Sessions[i].ID == p.SessionID && !d.Sessions[i].IsLocked && !d.Sessions[i].IsRunning {
						d.Sessions[i].CompactedTokensSaved += p.Saved
						saved = p.Saved
						cp := d.Sessions[i]
						return proto.DeltaPatch{Session: &cp}
					}
				}
				return proto.DeltaPatch{}
			})
		}
		return reply(map[string]any{"ok": true, "savedTokens": saved, "summary": summary}, "")

	case "chat.clear":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		if current := s.chatForMutation(p.SessionID, false); current == nil || current.IsLocked {
			return reply(nil, "session not editable")
		}
		s.Engine.StopChat(p.SessionID)
		cleared := false
		s.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Sessions {
				if d.Sessions[i].ID == p.SessionID && !d.Sessions[i].IsLocked {
					cleared = true
					d.Sessions[i].QueuedPrompts = nil
					d.Sessions[i].HasUnreadCompletion = false
					d.Sessions[i].Messages = []proto.ChatMessage{}
					d.Sessions[i].CompactedTokensSaved = 0
					d.Sessions[i].ProviderSessionID = ""
					d.Sessions[i].MessageSeq++
					cp := d.Sessions[i]
					return proto.DeltaPatch{Session: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		if !cleared {
			return reply(nil, "session not editable")
		}
		return reply(map[string]any{"ok": true}, "")

	case "session.upsert":
		var sess proto.ChatSession
		if err := json.Unmarshal(env.Params, &sess); err != nil {
			return reply(nil, err.Error())
		}
		// Composer drafts are strictly local per-device UI state; never store or echo stale drafts.
		sess.DraftText = ""
		store.SanitizeSessionReplayDuplicates(&sess)
		stoppedByUpsert := false
		freshBeforeStop := false
		if prev := s.chatForMutation(sess.ID, false); prev != nil {
			freshBeforeStop = sess.MessageSeq == prev.MessageSeq
			if prev.IsRunning && (sess.IsArchived || (freshBeforeStop && (sess.IsLocked || !strPtrEqual(sess.ProjectID, prev.ProjectID)))) {
				s.Engine.StopChat(sess.ID)
				stoppedByUpsert = true
				sess.Messages = nil
			}
		}
		s.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Sessions {
				if d.Sessions[i].ID == sess.ID {
					existing := d.Sessions[i]
					// Only the daemon advances messageSeq. Even a larger version can be
					// stale (older clients counted streamed chunks as durable revisions).
					stale := sess.MessageSeq != existing.MessageSeq && !(stoppedByUpsert && freshBeforeStop && !existing.IsRunning)
					sess.MessageSeq = existing.MessageSeq
					sess.IsRunning = existing.IsRunning
					sess.ActiveMessageID = existing.ActiveMessageID
					sess.QueuedPrompts = existing.QueuedPrompts
					sess.ProviderSessionID = existing.ProviderSessionID
					sess.WorktreePath, sess.WorktreeBranch = existing.WorktreePath, existing.WorktreeBranch
					sess.DiffFiles, sess.DiffAdded, sess.DiffRemoved = existing.DiffFiles, existing.DiffAdded, existing.DiffRemoved
					if sess.UpdatedAtMs == 0 || stale {
						sess.UpdatedAtMs = existing.UpdatedAtMs
					}
					if stale {
						if !strPtrEqual(sess.ProjectID, existing.ProjectID) {
							sess.GroupLabel = existing.GroupLabel
						}
						sess.ProjectID, sess.ParentSessionID = existing.ProjectID, existing.ParentSessionID
						sess.HasUnreadCompletion, sess.SubagentStatus = existing.HasUnreadCompletion, existing.SubagentStatus
						sess.CompactedTokensSaved = existing.CompactedTokensSaved
						sess.IsLocked = existing.IsLocked
					}
					// Pin, rename and lock requests are metadata-only even if a legacy
					// client's locally incremented revision happens to match ours.
					metadataOnly := sess.IsPinned != existing.IsPinned || sess.Title != existing.Title ||
						sess.IsLocked != existing.IsLocked || sess.IsArchived != existing.IsArchived ||
						!strPtrEqual(sess.ProjectID, existing.ProjectID)
					if stale || metadataOnly || existing.IsRunning || existing.IsLocked || sess.Messages == nil {
						sess.Messages = existing.Messages
					} else if !chatMessagesEqual(sess.Messages, existing.Messages) {
						sess.MessageSeq++
						sess.ProviderSessionID = ""
					}
					if !strings.EqualFold(strings.TrimSpace(sess.ProviderName), strings.TrimSpace(existing.ProviderName)) {
						sess.ProviderSessionID = ""
					}
					if !strPtrEqual(sess.ProjectID, existing.ProjectID) {
						store.ResetSessionWorkspace(&sess)
					} else if sess.IsLocked != existing.IsLocked {
						sess.MessageSeq++
					}
					if sess.IsArchived {
						sess.HasUnreadCompletion = false
						sess.IsPinned = false
					}
					d.Sessions[i] = sess
					cp := store.CloneSession(sess)
					sess = cp
					return proto.DeltaPatch{Session: &cp}
				}
			}
			if sess.IsArchived {
				sess.HasUnreadCompletion = false
				sess.IsPinned = false
			}
			d.Sessions = append([]proto.ChatSession{sess}, d.Sessions...)
			cp := store.CloneSession(sess)
			sess = cp
			return proto.DeltaPatch{Session: &cp}
		})
		return reply(sess, "")

	case "session.markRead":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		if p.SessionID == "" {
			return reply(map[string]any{"ok": false}, "")
		}
		changed := false
		s.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			var updated []proto.ChatSession
			for i := range d.Sessions {
				if d.Sessions[i].ID == p.SessionID {
					clearReview := d.Sessions[i].ParentSessionID != nil && d.Sessions[i].SubagentStatus == "NEEDS_REVIEW"
					if d.Sessions[i].HasUnreadCompletion || clearReview {
						d.Sessions[i].HasUnreadCompletion = false
						if clearReview {
							d.Sessions[i].SubagentStatus = "COMPLETED"
						}
						d.Sessions[i].MessageSeq++
						updated = append(updated, d.Sessions[i])
					}
				} else if d.Sessions[i].ParentSessionID != nil &&
					*d.Sessions[i].ParentSessionID == p.SessionID &&
					!d.Sessions[i].IsArchived &&
					d.Sessions[i].SubagentStatus == "FAILED" &&
					d.Sessions[i].HasUnreadCompletion {
					d.Sessions[i].HasUnreadCompletion = false
					d.Sessions[i].MessageSeq++
					updated = append(updated, d.Sessions[i])
				}
			}
			if len(updated) == 0 {
				return proto.DeltaPatch{}
			}
			changed = true
			if len(updated) == 1 {
				cp := updated[0]
				return proto.DeltaPatch{Session: &cp}
			}
			return proto.DeltaPatch{Sessions: updated}
		})
		return reply(map[string]any{"ok": true, "changed": changed}, "")

	case "session.delete":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		if current := s.chatForMutation(p.SessionID, false); current == nil || current.IsLocked {
			return reply(nil, "session not deletable")
		}
		var childSessionIDs []string
		s.Store.Read(func(d *store.DiskState) {
			for _, x := range d.Sessions {
				if !x.IsLocked && x.ParentSessionID != nil && *x.ParentSessionID == p.SessionID {
					childSessionIDs = append(childSessionIDs, x.ID)
				}
			}
		})
		s.Engine.StopChat(p.SessionID)
		for _, cid := range childSessionIDs {
			s.Engine.StopChat(cid)
		}
		var worktreesToRemove []struct {
			projPath string
			wtPath   string
		}
		var deletedChildIDs []string
		deleted := false
		var disabledTasks []proto.ScheduledTask
		s.Store.MutateAndEmit("sessionDelete", func(d *store.DiskState) proto.DeltaPatch {
			var detached []proto.ChatSession
			for _, sess := range d.Sessions {
				if sess.ID == p.SessionID && !sess.IsLocked {
					deleted = true
					break
				}
			}
			if !deleted {
				return proto.DeltaPatch{}
			}
			projPathMap := map[string]string{}
			for _, pr := range d.Projects {
				projPathMap[pr.ID] = pr.WorkspacePath
			}
			purged := map[string]bool{p.SessionID: true}
			out := make([]proto.ChatSession, 0, len(d.Sessions))
			for _, x := range d.Sessions {
				isParent := x.ID == p.SessionID
				isChild := x.ParentSessionID != nil && *x.ParentSessionID == p.SessionID
				if isChild && x.IsLocked {
					x.ParentSessionID = nil
					x.MessageSeq++
					detached = append(detached, x)
					out = append(out, x)
					continue
				}
				if !isParent && !isChild {
					out = append(out, x)
					continue
				}
				if isChild {
					purged[x.ID] = true
					deletedChildIDs = append(deletedChildIDs, x.ID)
				}
				if x.WorktreePath != "" && x.ProjectID != nil {
					if pp := projPathMap[*x.ProjectID]; pp != "" && x.WorktreePath != pp {
						worktreesToRemove = append(worktreesToRemove, struct {
							projPath string
							wtPath   string
						}{pp, x.WorktreePath})
					}
				}
			}
			d.Sessions = out
			for ti := range d.ScheduledTasks {
				if purged[d.ScheduledTasks[ti].SessionID] && d.ScheduledTasks[ti].IsEnabled {
					d.ScheduledTasks[ti].IsEnabled = false
					d.ScheduledTasks[ti].NextRunLabel = "原对话已删除"
					disabledTasks = append(disabledTasks, d.ScheduledTasks[ti])
				}
			}
			return proto.DeltaPatch{DeletedSessionID: p.SessionID, Sessions: detached}
		})
		if !deleted {
			return reply(nil, "session not deletable")
		}
		for _, cid := range deletedChildIDs {
			cidCopy := cid
			s.Store.MutateAndEmit("sessionDelete", func(d *store.DiskState) proto.DeltaPatch {
				return proto.DeltaPatch{DeletedSessionID: cidCopy}
			})
		}
		for _, tk := range disabledTasks {
			tkCopy := tk
			s.Store.MutateAndEmit("scheduleUpsert", func(d *store.DiskState) proto.DeltaPatch {
				return proto.DeltaPatch{ScheduledTask: &tkCopy}
			})
		}
		for _, wtr := range worktreesToRemove {
			_ = gitops.RemoveSessionWorktree(ctx, wtr.projPath, wtr.wtPath)
		}
		s.Engine.CleanupStandaloneWorkspace(p.SessionID)
		for _, cid := range deletedChildIDs {
			s.Engine.CleanupStandaloneWorkspace(cid)
		}
		return reply(map[string]any{"deleted": true}, "")

	case "session.mergeSubagent":
		var p struct {
			SessionID  string `json:"sessionId"`
			SubagentID string `json:"subagentId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		targetID := strings.TrimSpace(p.SubagentID)
		if targetID == "" {
			targetID = strings.TrimSpace(p.SessionID)
		}
		out, err := s.Engine.MergeSubagentWorktree(ctx, targetID)
		if err != nil {
			return reply(map[string]any{"output": out, "summary": out}, err.Error())
		}
		return reply(map[string]any{"ok": true, "output": out, "summary": out}, "")

	case "project.create", "project.update":
		var proj proto.Project
		if err := json.Unmarshal(env.Params, &proj); err != nil {
			return reply(nil, err.Error())
		}
		if proj.ID == "" {
			proj.ID = s.Store.NextID("proj")
		}
		s.projectOpMu.Lock()
		var autoInit bool
		var prevWorkspace string
		s.Store.Read(func(d *store.DiskState) {
			autoInit = d.Settings.AutoInitGitOnCreate
			for _, existing := range d.Projects {
				if existing.ID == proj.ID {
					prevWorkspace = existing.WorkspacePath
					if strings.TrimSpace(proj.WorkspacePath) == "" {
						proj.WorkspacePath = existing.WorkspacePath
					}
					break
				}
			}
		})
		resolvedPath, branch, _ := gitops.EnsureProjectRepo(ctx, proj.WorkspacePath, autoInit && (env.Method == "project.create" || prevWorkspace == ""))
		proj.WorkspacePath = resolvedPath
		if branch != "" && (env.Method == "project.create" || strings.TrimSpace(proj.Branch) == "") {
			proj.Branch = branch
		}
		diffs, _, _ := gitops.ComputeDualDiffs(ctx, resolvedPath, "")
		proj.DiffFiles = diffs
		if prevWorkspace != proj.WorkspacePath {
			s.stopProjectChats(proj.ID)
		}
		var savedProj proto.Project
		s.Store.MutateAndEmit("projectUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Projects {
				if d.Projects[i].ID == proj.ID {
					existing := d.Projects[i]
					if proj.SectionName == nil && existing.SectionName != nil && env.Method == "project.update" {
						// Preserve sectionName unless caller explicitly cleared or changed it; if caller sent "", treat "" as clear.
						var rawMap map[string]json.RawMessage
						if json.Unmarshal(env.Params, &rawMap) == nil {
							if _, hasSec := rawMap["sectionName"]; !hasSec {
								secCopy := *existing.SectionName
								proj.SectionName = &secCopy
							}
						}
					}
					if len(proj.DiffFiles) == 0 && len(existing.DiffFiles) > 0 && existing.WorkspacePath == proj.WorkspacePath {
						proj.DiffFiles = existing.DiffFiles
					}
					var changed []proto.ChatSession
					if existing.WorkspacePath != proj.WorkspacePath {
						for j := range d.Sessions {
							x := &d.Sessions[j]
							if x.ProjectID != nil && *x.ProjectID == proj.ID {
								store.ResetSessionWorkspace(x)
								changed = append(changed, *x)
							}
						}
					}
					d.Projects[i] = proj
					cp := store.CloneProject(proj)
					savedProj = cp
					return proto.DeltaPatch{Project: &cp, Sessions: changed}
				}
			}
			d.Projects = append([]proto.Project{proj}, d.Projects...)
			cp := store.CloneProject(proj)
			savedProj = cp
			return proto.DeltaPatch{Project: &cp}
		})
		s.projectOpMu.Unlock()
		return reply(savedProj, "")

	case "project.delete":
		var p struct {
			ProjectID           string `json:"projectId"`
			DeleteInnerSessions bool   `json:"deleteInnerSessions"`
		}
		_ = json.Unmarshal(env.Params, &p)
		s.stopProjectChats(p.ProjectID)
		var deletedSessionIDs []string
		var worktreesToRemove []struct {
			projPath string
			wtPath   string
		}
		var disabledTasks []proto.ScheduledTask
		s.Store.MutateAndEmit("projectDelete", func(d *store.DiskState) proto.DeltaPatch {
			projPath := ""
			out := make([]proto.Project, 0, len(d.Projects))
			for _, pr := range d.Projects {
				if pr.ID != p.ProjectID {
					out = append(out, pr)
				} else {
					projPath = pr.WorkspacePath
				}
			}
			d.Projects = out
			purged := map[string]bool{}
			nextSessions := make([]proto.ChatSession, 0, len(d.Sessions))
			if p.DeleteInnerSessions {
				for _, x := range d.Sessions {
					if x.ProjectID != nil && *x.ProjectID == p.ProjectID && !x.IsLocked {
						purged[x.ID] = true
					}
				}
			}
			var updatedSessions []proto.ChatSession
			for _, sess := range d.Sessions {
				if purged[sess.ID] {
					deletedSessionIDs = append(deletedSessionIDs, sess.ID)
					if projPath != "" && sess.WorktreePath != "" && sess.WorktreePath != projPath {
						worktreesToRemove = append(worktreesToRemove, struct {
							projPath string
							wtPath   string
						}{projPath, sess.WorktreePath})
					}
					continue
				}
				changed := false
				if sess.ParentSessionID != nil && purged[*sess.ParentSessionID] {
					sess.ParentSessionID = nil
					changed = true
				}
				if sess.ProjectID != nil && *sess.ProjectID == p.ProjectID {
					sess.ProjectID = nil
					store.ResetSessionWorkspace(&sess)
					sess.GroupLabel = "今天"
					changed = true
				} else if changed {
					sess.MessageSeq++
				}
				if changed {
					updatedSessions = append(updatedSessions, sess)
				}
				nextSessions = append(nextSessions, sess)
			}
			d.Sessions = nextSessions
			if len(purged) > 0 {
				for ti := range d.ScheduledTasks {
					if purged[d.ScheduledTasks[ti].SessionID] {
						d.ScheduledTasks[ti].IsEnabled = false
						d.ScheduledTasks[ti].NextRunLabel = "原对话已删除"
						disabledTasks = append(disabledTasks, d.ScheduledTasks[ti])
					}
				}
			}
			return proto.DeltaPatch{DeletedProjectID: p.ProjectID, Sessions: updatedSessions}
		})
		for _, dsid := range deletedSessionIDs {
			s.Engine.StopChat(dsid)
			sidCopy := dsid
			s.Store.MutateAndEmit("sessionDelete", func(d *store.DiskState) proto.DeltaPatch {
				return proto.DeltaPatch{DeletedSessionID: sidCopy}
			})
		}
		for _, tk := range disabledTasks {
			tkCopy := tk
			s.Store.MutateAndEmit("scheduleUpsert", func(d *store.DiskState) proto.DeltaPatch {
				return proto.DeltaPatch{ScheduledTask: &tkCopy}
			})
		}
		for _, wtr := range worktreesToRemove {
			_ = gitops.RemoveSessionWorktree(ctx, wtr.projPath, wtr.wtPath)
		}
		for _, dsid := range deletedSessionIDs {
			s.Engine.CleanupStandaloneWorkspace(dsid)
		}
		return reply(map[string]any{"deleted": true}, "")

	case "project.diffRefresh":
		var p struct {
			ProjectID string `json:"projectId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		var projPath string
		s.Store.Read(func(d *store.DiskState) {
			for _, pr := range d.Projects {
				if pr.ID == p.ProjectID {
					projPath = gitops.ExpandHome(pr.WorkspacePath)
					break
				}
			}
		})
		if projPath == "" {
			return reply(nil, "")
		}
		// Run expensive git diff & branch probes OUTSIDE Store.mu write lock.
		diffs, _, _ := gitops.ComputeDualDiffs(ctx, projPath, "")
		br := gitops.CurrentBranch(projPath)
		var outProj *proto.Project
		s.Store.MutateAndEmit("projectUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Projects {
				if d.Projects[i].ID == p.ProjectID {
					d.Projects[i].DiffFiles = diffs
					if br != "" {
						d.Projects[i].Branch = br
					}
					cp := d.Projects[i]
					outProj = &cp
					return proto.DeltaPatch{Project: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		return reply(outProj, "")

	case "bot.send":
		var p orchestrator.BotSendParams
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		conv, bid := s.Engine.SendBotMessage(ctx, p)
		if conv.ID == "" {
			return reply(nil, "Bot 会话不存在或归属不匹配")
		}
		return reply(map[string]any{"conversationId": conv.ID, "bubbleId": bid}, "")

	case "bot.stop":
		var p struct {
			ConversationID string `json:"conversationId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(map[string]any{"stopped": s.Engine.StopBotRun(p.ConversationID)}, "")

	case "chat.resolveApproval":
		var p struct {
			SessionID string `json:"sessionId"`
			CardID    string `json:"cardId"`
			Approve   bool   `json:"approve"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		if !s.Engine.ResolveChatApproval(p.CardID, p.Approve) {
			return reply(nil, "该审批已失效（已处理、已超时或对话已停止）")
		}
		return reply(map[string]any{"ok": true}, "")

	case "bot.resolveApproval":
		var p struct {
			ConversationID string `json:"conversationId"`
			BubbleID       string `json:"bubbleId"`
			Approve        bool   `json:"approve"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(map[string]any{"ok": s.Engine.ResolveApproval(p.ConversationID, p.BubbleID, p.Approve)}, "")

	case "bot.answerQuestion":
		var p struct {
			ConversationID string `json:"conversationId"`
			BubbleID       string `json:"bubbleId"`
			Option         string `json:"option"`
		}
		_ = json.Unmarshal(env.Params, &p)
		ok := s.Engine.AnswerQuestion(p.ConversationID, p.BubbleID, p.Option)
		return reply(map[string]any{"ok": ok}, "")

	case "bot.resolveTakeover":
		var p struct {
			ConversationID string `json:"conversationId"`
			BubbleID       string `json:"bubbleId"`
			HandoffValue   string `json:"handoffValue,omitempty"`
		}
		_ = json.Unmarshal(env.Params, &p)
		ok := s.Engine.ResolveTakeoverWithHandoff(p.ConversationID, p.BubbleID, false, p.HandoffValue)
		return reply(map[string]any{"ok": ok}, "")

	case "bot.dismissTakeover":
		var p struct {
			ConversationID string `json:"conversationId"`
			BubbleID       string `json:"bubbleId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		ok := s.Engine.DismissTakeover(p.ConversationID, p.BubbleID)
		return reply(map[string]any{"ok": ok}, "")

	case "bot.openBrowserTakeover":
		var p struct {
			ConversationID string `json:"conversationId"`
			URL            string `json:"url"`
			Title          string `json:"title"`
			Detail         string `json:"detail"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		bubble, err := s.Engine.PushProactiveBrowserTakeoverCard(ctx, p.ConversationID, p.URL, p.Title, p.Detail)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(map[string]any{"ok": true, "bubble": bubble}, "")

	case "browser.takeover.attach":
		var p orchestrator.BrowserTakeoverAttachParams
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		sendFn := bestEffortSend
		if sendFn == nil {
			sendFn = func([]byte) bool { return false }
		}
		subID := streamSubID
		if subID == "" {
			subID = callerID
		}
		st, err := s.Engine.AttachBrowserTakeoverStream(ctx, subID, p, sendFn, bestEffortBinarySend)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(st, "")

	case "browser.takeover.detach":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		subID := streamSubID
		if subID == "" {
			subID = callerID
		}
		if p.SessionID == "" {
			s.Engine.DetachBrowserClientEverywhere(subID)
		} else {
			s.Engine.DetachBrowserTakeover(subID, p.SessionID)
		}
		return reply(map[string]any{"ok": true}, "")

	case "browser.takeover.ack":
		var p struct {
			SessionID string `json:"sessionId"`
			Seq       uint64 `json:"seq"`
		}
		_ = json.Unmarshal(env.Params, &p)
		subID := streamSubID
		if subID == "" {
			subID = callerID
		}
		s.Engine.AckBrowserTakeoverFrame(subID, p.SessionID, p.Seq)
		return reply(map[string]any{"ok": true}, "")

	case "browser.takeover.resize":
		var p struct {
			SessionID    string `json:"sessionId"`
			ViewportMode string `json:"viewportMode"`
			Width        int    `json:"width"`
			Height       int    `json:"height"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		st, err := s.Engine.ResizeBrowserTakeover(ctx, p.SessionID, p.ViewportMode, p.Width, p.Height)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(st, "")

	case "browser.takeover.input":
		var p orchestrator.BrowserTakeoverInputParams
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		st, err := s.Engine.HandleBrowserTakeoverInput(ctx, p)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(st, "")

	case "browser.takeover.fillCredentials":
		var p orchestrator.BrowserFillCredentialsParams
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		res, err := s.Engine.FillBrowserTakeoverCredentials(ctx, p)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(res, "")

	case "browser.takeover.snapshot":
		var p struct {
			SessionID string `json:"sessionId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		pngB64, pURL, pTitle, err := s.Engine.SnapshotBrowserTakeoverPNG(ctx, p.SessionID)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(map[string]any{
			"ok":        true,
			"pngBase64": pngB64,
			"pageUrl":   pURL,
			"pageTitle": pTitle,
		}, "")

	case "browser.takeover.setControl":
		var p struct {
			SessionID      string `json:"sessionId"`
			ControlMode    string `json:"controlMode"`
			ConversationID string `json:"conversationId"`
			BubbleID       string `json:"bubbleId"`
			HandoffValue   string `json:"handoffValue,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		st, err := s.Engine.SetBrowserTakeoverControlWithHandoff(ctx, p.SessionID, p.ControlMode, p.ConversationID, p.BubbleID, p.HandoffValue)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(st, "")

	case "browser.takeover.stop":
		var p struct {
			SessionID      string `json:"sessionId"`
			ConversationID string `json:"conversationId"`
			BubbleID       string `json:"bubbleId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		s.Engine.StopBrowserTakeoverTask(ctx, p.SessionID, p.ConversationID, p.BubbleID)
		return reply(map[string]any{"ok": true}, "")

	case "bot.acceptTicket":
		var p struct {
			ConversationID string `json:"conversationId"`
			TicketID       string `json:"ticketId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		ok := s.Engine.AcceptTicket(p.ConversationID, p.TicketID)
		return reply(map[string]any{"ok": ok}, "")

	case "bot.dispatchQueued":
		var p struct {
			ConversationID string `json:"conversationId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(map[string]any{"ok": s.Engine.DrainNextQueuedPrompt(p.ConversationID)}, "")

	case "bot.queueCancel":
		var p struct {
			ConversationID string `json:"conversationId"`
			QueueID        string `json:"queueId"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		removed := false
		s.Store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == p.ConversationID {
					c := d.BotConversations[i]
					nextQ := make([]proto.BotQueuedPrompt, 0, len(c.QueuedPrompts))
					var targetBubbleID string
					for _, q := range c.QueuedPrompts {
						if q.ID == p.QueueID && !q.IsLockedDispatched {
							removed = true
							if q.BubbleID != nil {
								targetBubbleID = *q.BubbleID
							}
							continue
						}
						nextQ = append(nextQ, q)
					}
					if !removed {
						return proto.DeltaPatch{}
					}
					if targetBubbleID != "" {
						filterBubbles := func(in []proto.BotChatBubble) []proto.BotChatBubble {
							out := make([]proto.BotChatBubble, 0, len(in))
							for _, b := range in {
								if b.ID == targetBubbleID {
									continue
								}
								out = append(out, b)
							}
							return out
						}
						c.Messages = filterBubbles(c.Messages)
						for ti := range c.Topics {
							c.Topics[ti].Messages = filterBubbles(c.Topics[ti].Messages)
						}
						for si := range c.SideChats {
							c.SideChats[si].Messages = filterBubbles(c.SideChats[si].Messages)
						}
					}
					c.QueuedPrompts = nextQ
					c.MessageSeq++
					d.BotConversations[i] = c
					cp := store.CloneBotConv(c)
					return proto.DeltaPatch{BotConv: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		return reply(map[string]any{"ok": removed, "removed": removed}, "")

	case "bot.queueEdit":
		var p struct {
			ConversationID string `json:"conversationId"`
			QueueID        string `json:"queueId"`
			NewText        string `json:"newText"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		trimmed := strings.TrimSpace(p.NewText)
		if trimmed == "" {
			return reply(map[string]any{"ok": false}, "")
		}
		updated := false
		s.Store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == p.ConversationID {
					c := d.BotConversations[i]
					var targetBubbleID string
					for qi := range c.QueuedPrompts {
						if c.QueuedPrompts[qi].ID == p.QueueID && !c.QueuedPrompts[qi].IsLockedDispatched {
							c.QueuedPrompts[qi].Text = trimmed
							if c.QueuedPrompts[qi].BubbleID != nil {
								targetBubbleID = *c.QueuedPrompts[qi].BubbleID
							}
							updated = true
							break
						}
					}
					if !updated {
						return proto.DeltaPatch{}
					}
					if targetBubbleID != "" {
						patchBubbles := func(in []proto.BotChatBubble) {
							for bi := range in {
								if in[bi].ID == targetBubbleID {
									in[bi].Text = trimmed
								}
							}
						}
						patchBubbles(c.Messages)
						for ti := range c.Topics {
							patchBubbles(c.Topics[ti].Messages)
						}
						for si := range c.SideChats {
							patchBubbles(c.SideChats[si].Messages)
						}
					}
					c.MessageSeq++
					d.BotConversations[i] = c
					cp := store.CloneBotConv(c)
					return proto.DeltaPatch{BotConv: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		return reply(map[string]any{"ok": updated, "updated": updated}, "")

	case "bot.queueReorder":
		var p struct {
			ConversationID string `json:"conversationId"`
			QueueID        string `json:"queueId"`
			Direction      int    `json:"direction"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		reordered := false
		s.Store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == p.ConversationID {
					c := d.BotConversations[i]
					idx := -1
					for qi := range c.QueuedPrompts {
						if c.QueuedPrompts[qi].ID == p.QueueID {
							idx = qi
							break
						}
					}
					if idx < 0 || c.QueuedPrompts[idx].IsLockedDispatched {
						return proto.DeltaPatch{}
					}
					delta := -1
					if p.Direction >= 0 {
						delta = 1
					}
					dst := idx + delta
					if dst < 0 || dst >= len(c.QueuedPrompts) || c.QueuedPrompts[dst].IsLockedDispatched {
						return proto.DeltaPatch{}
					}
					qCopy := append([]proto.BotQueuedPrompt(nil), c.QueuedPrompts...)
					qCopy[idx], qCopy[dst] = qCopy[dst], qCopy[idx]
					c.QueuedPrompts = qCopy
					c.MessageSeq++
					d.BotConversations[i] = c
					reordered = true
					cp := store.CloneBotConv(c)
					return proto.DeltaPatch{BotConv: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		return reply(map[string]any{"ok": reordered, "reordered": reordered}, "")

	case "bot.react":
		var p struct {
			ConversationID string  `json:"conversationId"`
			BubbleID       string  `json:"bubbleId"`
			Emoji          string  `json:"emoji"`
			TopicID        *string `json:"topicId,omitempty"`
			SideChatID     *string `json:"sideChatId,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		conv, ok := s.Engine.ToggleBotBubbleReaction(p.ConversationID, p.BubbleID, p.Emoji, p.TopicID, p.SideChatID)
		return reply(map[string]any{"ok": ok, "conversationId": conv.ID}, "")

	case "bot.upsert":
		var bot proto.BotContact
		if err := json.Unmarshal(env.Params, &bot); err != nil {
			return reply(nil, err.Error())
		}
		if bot.CronLabel != nil {
			cleaned := orchestrator.HumanizeCronLabel(*bot.CronLabel)
			if cleaned == "" {
				bot.CronLabel = nil
			} else {
				bot.CronLabel = &cleaned
			}
		}
		var rawBotFields map[string]json.RawMessage
		_ = json.Unmarshal(env.Params, &rawBotFields)
		var savedBot proto.BotContact
		s.Store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Bots {
				if d.Bots[i].ID == bot.ID {
					prev := d.Bots[i]
					prevProv := strings.TrimSpace(prev.ProviderName)
					nextProv := strings.TrimSpace(bot.ProviderName)
					// Preserve proactive fields when older clients send bot.upsert without them.
					if _, has := rawBotFields["proactiveMode"]; !has && bot.ProactiveMode == "" {
						bot.ProactiveMode = prev.ProactiveMode
					}
					if _, has := rawBotFields["proactiveDailyLimit"]; !has && bot.ProactiveDailyLimit == 0 {
						bot.ProactiveDailyLimit = prev.ProactiveDailyLimit
					}
					if _, has := rawBotFields["proactiveScoutProvider"]; !has && bot.ProactiveScoutProvider == "" {
						bot.ProactiveScoutProvider = prev.ProactiveScoutProvider
					}
					if _, has := rawBotFields["proactiveScoutModel"]; !has && bot.ProactiveScoutModel == "" {
						bot.ProactiveScoutModel = prev.ProactiveScoutModel
					}
					if _, has := rawBotFields["proactiveScoutEffort"]; !has && bot.ProactiveScoutEffort == "" {
						bot.ProactiveScoutEffort = prev.ProactiveScoutEffort
					}
					if _, has := rawBotFields["proactiveScoutPermission"]; !has && bot.ProactiveScoutPermission == "" {
						bot.ProactiveScoutPermission = prev.ProactiveScoutPermission
					}
					if _, has := rawBotFields["proactiveScoutFastMode"]; !has && !bot.ProactiveScoutFastMode {
						bot.ProactiveScoutFastMode = prev.ProactiveScoutFastMode
					}
					if _, has := rawBotFields["proactiveQuietHours"]; !has && bot.ProactiveQuietHours == "" {
						bot.ProactiveQuietHours = prev.ProactiveQuietHours
					}
					if _, has := rawBotFields["proactiveFocus"]; !has && bot.ProactiveFocus == "" {
						bot.ProactiveFocus = prev.ProactiveFocus
					}
					// Telemetry fields are server-owned; clients never overwrite them via bot.upsert.
					bot.ProactiveTodaySent = prev.ProactiveTodaySent
					bot.ProactiveLastSentAtMs = prev.ProactiveLastSentAtMs
					bot.ProactiveLastStatus = prev.ProactiveLastStatus
					d.Bots[i] = bot
					if prevProv != "" && nextProv != "" && !strings.EqualFold(prevProv, nextProv) {
						for ci := range d.BotConversations {
							bc := &d.BotConversations[ci]
							if bc.BotID == bot.ID && (bc.SessionProviderOverride == nil || strings.TrimSpace(*bc.SessionProviderOverride) == "") {
								bc.ProviderSessionID = ""
								for si := range bc.SideChats {
									bc.SideChats[si].ProviderSessionID = ""
								}
							}
						}
					}
					cp := store.CloneBotContact(bot)
					savedBot = cp
					return proto.DeltaPatch{Bot: &cp}
				}
			}
			d.Bots = append([]proto.BotContact{bot}, d.Bots...)
			cp := store.CloneBotContact(bot)
			savedBot = cp
			return proto.DeltaPatch{Bot: &cp}
		})
		s.Store.SyncBotFiles(savedBot)
		s.Engine.SyncBotCronToggle(savedBot)
		s.Engine.SyncBotProactiveFromContact(savedBot)
		return reply(savedBot, "")

	case "bot.proactive.get":
		var p struct {
			BotID string `json:"botId"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		view, err := s.Engine.GetBotProactiveConfigView(strings.TrimSpace(p.BotID))
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(view, "")

	case "bot.proactive.update":
		var p struct {
			BotID            string   `json:"botId"`
			Mode             *string  `json:"mode,omitempty"`
			DailyLimit       *int     `json:"dailyLimit,omitempty"`
			ScoutProvider    *string  `json:"scoutProvider,omitempty"`
			ScoutModel       *string  `json:"scoutModel,omitempty"`
			ScoutEffort      *string  `json:"scoutEffort,omitempty"`
			ScoutPermission  *string  `json:"scoutPermission,omitempty"`
			ScoutFastMode    *bool    `json:"scoutFastMode,omitempty"`
			QuietHours       *string  `json:"quietHours,omitempty"`
			MinGapHours      *int     `json:"minGapHours,omitempty"`
			IdleAfterChatMin *int     `json:"idleAfterChatMin,omitempty"`
			Sources          []string `json:"sources,omitempty"`
			Focus            *string  `json:"focus,omitempty"`
			NotesMarkdown    *string  `json:"notesMarkdown,omitempty"`
			AppendLike       string   `json:"appendLike,omitempty"`
			AppendDislike    string   `json:"appendDislike,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		var rawMap map[string]json.RawMessage
		_ = json.Unmarshal(env.Params, &rawMap)
		_, sourcesSet := rawMap["sources"]
		view, err := s.Engine.UpdateBotProactiveConfig(strings.TrimSpace(p.BotID), orchestrator.ProactiveUpdatePatch{
			Mode:             p.Mode,
			DailyLimit:       p.DailyLimit,
			ScoutProvider:    p.ScoutProvider,
			ScoutModel:       p.ScoutModel,
			ScoutEffort:      p.ScoutEffort,
			ScoutPermission:  p.ScoutPermission,
			ScoutFastMode:    p.ScoutFastMode,
			QuietHours:       p.QuietHours,
			MinGapHours:      p.MinGapHours,
			IdleAfterChatMin: p.IdleAfterChatMin,
			Sources:          p.Sources,
			SourcesSet:       sourcesSet,
			Focus:            p.Focus,
			NotesMarkdown:    p.NotesMarkdown,
			AppendLike:       p.AppendLike,
			AppendDislike:    p.AppendDislike,
		})
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(view, "")

	case "bot.proactive.trigger":
		var p struct {
			BotID string `json:"botId"`
			Force *bool  `json:"force,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		botID := strings.TrimSpace(p.BotID)
		if botID == "" {
			return reply(nil, "botId is required")
		}
		force := true
		if p.Force != nil {
			force = *p.Force
		}
		started := s.Engine.LaunchBotProactiveAsync(botID, force)
		return reply(map[string]any{"started": started, "botId": botID}, "")

	case "bot.delete":
		var p struct {
			BotID string `json:"botId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		s.Engine.DeleteBotCascade(p.BotID)
		return reply(map[string]any{"deleted": true}, "")

	case "botConv.upsert":
		var conv proto.BotConversation
		if err := json.Unmarshal(env.Params, &conv); err != nil {
			return reply(nil, err.Error())
		}
		if strings.TrimSpace(conv.ID) == "" {
			return reply(nil, "Bot 会话 ID 不能为空")
		}
		// Provider resume handles are issued by the daemon. A cached client
		// copy must not attach a different bot's model session to this chat.
		conv.ProviderSessionID = ""
		for i := range conv.SideChats {
			conv.SideChats[i].ProviderSessionID = ""
		}
		// Composer drafts are strictly local per-device UI state; never store or echo stale drafts.
		store.ClearBotConvDrafts(&conv)
		// Group chats never use conversation-level model/permission overrides; each member uses its own default model.
		store.ClearGroupConvSessionOverrides(&conv)
		store.SanitizeBotConvReplayDuplicates(&conv)
		store.BackfillBotConvBubbleTimestamps(&conv)
		if conv.UnreadCount < 0 {
			conv.UnreadCount = 0
		}
		preserveBubbleTakeoverFields := func(prevSlice, nextSlice []proto.BotChatBubble) {
			if len(prevSlice) == 0 || len(nextSlice) == 0 {
				return
			}
			prevByID := make(map[string]proto.BotChatBubble, len(prevSlice))
			for _, b := range prevSlice {
				if b.ID != "" {
					prevByID[b.ID] = b
				}
			}
			for i := range nextSlice {
				prev, ok := prevByID[nextSlice[i].ID]
				if !ok {
					if nextSlice[i].CreatedAtMs <= 0 {
						nextSlice[i].CreatedAtMs = store.ExtractEpochMsFromID(nextSlice[i].ID)
					}
					continue
				}
				if nextSlice[i].CreatedAtMs <= 0 && prev.CreatedAtMs > 0 {
					nextSlice[i].CreatedAtMs = prev.CreatedAtMs
				} else if nextSlice[i].CreatedAtMs <= 0 {
					nextSlice[i].CreatedAtMs = store.ExtractEpochMsFromID(nextSlice[i].ID)
				}
				if prev.TakeoverCard == nil || nextSlice[i].TakeoverCard == nil {
					continue
				}
				tc := nextSlice[i].TakeoverCard
				ptc := prev.TakeoverCard
				if tc.Kind == "" {
					tc.Kind = ptc.Kind
				}
				if tc.SessionID == "" {
					tc.SessionID = ptc.SessionID
				}
				if tc.PageURL == "" {
					tc.PageURL = ptc.PageURL
				}
				if tc.PageTitle == "" {
					tc.PageTitle = ptc.PageTitle
				}
				if tc.ViewportMode == "" {
					tc.ViewportMode = ptc.ViewportMode
				}
				if tc.ViewportWidth == 0 {
					tc.ViewportWidth = ptc.ViewportWidth
				}
				if tc.ViewportHeight == 0 {
					tc.ViewportHeight = ptc.ViewportHeight
				}
				if !tc.IsResolved && tc.PreviewBase64 == "" {
					tc.PreviewBase64 = ptc.PreviewBase64
				}
			}
		}
		var savedConv proto.BotConversation
		s.Store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == conv.ID {
					existing := d.BotConversations[i]
					if !store.SameBotConversationOwner(existing, conv) {
						return proto.DeltaPatch{}
					}
					var leadBot proto.BotContact
					for _, b := range d.Bots {
						if b.ID == conv.BotID || b.ID == existing.BotID {
							leadBot = b
							break
						}
					}
					prevProv := orchestrator.EffectiveBotConvProvider(leadBot, existing, d.ModelCatalog)
					nextProv := orchestrator.EffectiveBotConvProvider(leadBot, conv, d.ModelCatalog)
					providerChanged := prevProv != "" && nextProv != "" && !strings.EqualFold(prevProv, nextProv)
					if providerChanged {
						conv.ProviderSessionID = ""
					} else {
						conv.ProviderSessionID = existing.ProviderSessionID
					}
					existingSideByID := make(map[string]proto.BotSideChat, len(existing.SideChats))
					for _, sc := range existing.SideChats {
						existingSideByID[sc.ID] = sc
					}
					existingTopicByID := make(map[string]proto.BotGroupTopic, len(existing.Topics))
					for _, tp := range existing.Topics {
						existingTopicByID[tp.ID] = tp
					}
					isActive := existing.RunState == "RUNNING" ||
						existing.RunState == "APPROVAL_PAUSED" ||
						existing.RunState == "TAKEOVER_REQUIRED" ||
						existing.RunState == "QUESTION_PENDING"
					preserveHistory := conv.MessageSeq != existing.MessageSeq ||
						conv.IsPinned != existing.IsPinned || conv.IsMuted != existing.IsMuted
					// Scope deletion is a history edit too. A partial, stale list must not
					// be interpreted as deleting a whole topic or a side conversation.
					if preserveHistory {
						conv.Topics = append([]proto.BotGroupTopic(nil), existing.Topics...)
						conv.SideChats = append([]proto.BotSideChat(nil), existing.SideChats...)
						conv.ActiveTopicID, conv.ActiveSideChatID = existing.ActiveTopicID, existing.ActiveSideChatID
						conv.LastTime, conv.OrderSeq = existing.LastTime, existing.OrderSeq
					} else if isActive {
						for _, sc := range conv.SideChats {
							delete(existingSideByID, sc.ID)
						}
						for _, sc := range existing.SideChats {
							if _, missing := existingSideByID[sc.ID]; missing {
								conv.SideChats = append(conv.SideChats, sc)
							}
							existingSideByID[sc.ID] = sc
						}
						for _, tp := range conv.Topics {
							delete(existingTopicByID, tp.ID)
						}
						for _, tp := range existing.Topics {
							if _, missing := existingTopicByID[tp.ID]; missing {
								conv.Topics = append(conv.Topics, tp)
							}
							existingTopicByID[tp.ID] = tp
						}
					}
					preserveRead := preserveHistory || conv.ReadSeq < existing.ReadSeq
					if preserveRead {
						conv.ReadSeq, conv.UnreadCount, conv.LastReadBubbleID = existing.ReadSeq, existing.UnreadCount, existing.LastReadBubbleID
					}
					staleReadCopy := conv.ReadSeq <= existing.ReadSeq
					clearedReadViaUpsert := false

					for si := range conv.SideChats {
						if prevSC, ok := existingSideByID[conv.SideChats[si].ID]; ok {
							if providerChanged || (!isActive && !preserveHistory && len(prevSC.Messages) > 0 && len(conv.SideChats[si].Messages) == 0) {
								conv.SideChats[si].ProviderSessionID = ""
							} else {
								conv.SideChats[si].ProviderSessionID = prevSC.ProviderSessionID
							}
							if isActive || preserveHistory {
								conv.SideChats[si].Messages = prevSC.Messages
							} else {
								preserveBubbleTakeoverFields(prevSC.Messages, conv.SideChats[si].Messages)
							}
							if preserveRead {
								conv.SideChats[si].HasUnread = prevSC.HasUnread
							} else if !prevSC.HasUnread && conv.SideChats[si].HasUnread && staleReadCopy {
								conv.SideChats[si].HasUnread = false
							} else if prevSC.HasUnread && !conv.SideChats[si].HasUnread {
								clearedReadViaUpsert = true
							}
						}
					}
					conv.RunState = existing.RunState
					conv.LiveStatusText = existing.LiveStatusText
					conv.LiveEmoji, conv.LiveAction, conv.LiveEye = existing.LiveEmoji, existing.LiveAction, existing.LiveEye
					if isActive || preserveHistory {
						conv.Messages = existing.Messages
						conv.QueuedPrompts = existing.QueuedPrompts
						conv.Tickets = existing.Tickets
						conv.MessageSeq = existing.MessageSeq
					} else {
						preserveBubbleTakeoverFields(existing.Messages, conv.Messages)
						if len(existing.QueuedPrompts) > 0 && len(conv.QueuedPrompts) > 0 {
							prevTopicByQID := make(map[string]*string, len(existing.QueuedPrompts))
							for _, pq := range existing.QueuedPrompts {
								if pq.ID != "" && pq.TopicID != nil {
									cpT := *pq.TopicID
									prevTopicByQID[pq.ID] = &cpT
								}
							}
							for qi := range conv.QueuedPrompts {
								if conv.QueuedPrompts[qi].TopicID == nil {
									if tp := prevTopicByQID[conv.QueuedPrompts[qi].ID]; tp != nil {
										cpT := *tp
										conv.QueuedPrompts[qi].TopicID = &cpT
									}
								}
							}
						}
					}
					for ti := range conv.Topics {
						if prevTP, ok := existingTopicByID[conv.Topics[ti].ID]; ok {
							if isActive || preserveHistory {
								conv.Topics[ti].Messages = prevTP.Messages
							} else {
								preserveBubbleTakeoverFields(prevTP.Messages, conv.Topics[ti].Messages)
							}
							if preserveRead {
								conv.Topics[ti].HasUnread = prevTP.HasUnread
							} else if !prevTP.HasUnread && conv.Topics[ti].HasUnread && staleReadCopy {
								conv.Topics[ti].HasUnread = false
							} else if prevTP.HasUnread && !conv.Topics[ti].HasUnread {
								clearedReadViaUpsert = true
							}
						}
					}
					if !preserveHistory {
						msgsChanged := !botBubblesEqual(conv.Messages, existing.Messages) ||
							!botQueuedPromptsEqual(conv.QueuedPrompts, existing.QueuedPrompts) ||
							!botTopicsEqual(conv.Topics, existing.Topics) ||
							!botSideChatsEqual(conv.SideChats, existing.SideChats)
						if len(existing.Messages) > 0 && len(conv.Messages) == 0 {
							conv.ProviderSessionID = ""
						}
						if msgsChanged {
							conv.MessageSeq = existing.MessageSeq + 1
						}
					}
					if conv.UnreadCount == 0 && existing.UnreadCount > 0 {
						clearedReadViaUpsert = true
					} else if conv.UnreadCount > existing.UnreadCount && staleReadCopy {
						// Never let a stale client copy resurrect unreadCount after another device read it.
						conv.UnreadCount = existing.UnreadCount
					}
					if conv.ReadSeq < existing.ReadSeq {
						conv.ReadSeq = existing.ReadSeq
					}
					if clearedReadViaUpsert {
						if conv.ReadSeq <= existing.ReadSeq {
							conv.ReadSeq = existing.ReadSeq + 1
						}
						if latest := store.LatestBotConvBubbleID(conv); latest != "" {
							conv.LastReadBubbleID = latest
						}
					} else if conv.LastReadBubbleID == "" && existing.LastReadBubbleID != "" && conv.UnreadCount == 0 {
						conv.LastReadBubbleID = existing.LastReadBubbleID
					}
					if isActive || preserveHistory {
						if existing.UpdatedAtMs > conv.UpdatedAtMs {
							conv.UpdatedAtMs = existing.UpdatedAtMs
						}
					} else {
						hasAnyBubbles := len(conv.Messages) > 0
						for ti := range conv.Topics {
							if len(conv.Topics[ti].Messages) > 0 {
								hasAnyBubbles = true
								break
							}
						}
						for si := range conv.SideChats {
							if len(conv.SideChats[si].Messages) > 0 {
								hasAnyBubbles = true
								break
							}
						}
						if !hasAnyBubbles && conv.LastTime == "就绪" {
							conv.UpdatedAtMs = 0
						} else {
							if resolved := store.ResolveBotConvUpdatedAtMs(conv); resolved > conv.UpdatedAtMs {
								conv.UpdatedAtMs = resolved
							}
							if conv.UpdatedAtMs <= 0 && existing.UpdatedAtMs > 0 && hasAnyBubbles {
								conv.UpdatedAtMs = existing.UpdatedAtMs
							}
						}
					}
					d.BotConversations[i] = conv
					cp := store.CloneBotConv(conv)
					savedConv = cp
					return proto.DeltaPatch{BotConv: &cp}
				}
			}
			if resolved := store.ResolveBotConvUpdatedAtMs(conv); resolved > conv.UpdatedAtMs {
				conv.UpdatedAtMs = resolved
			}
			d.BotConversations = append([]proto.BotConversation{conv}, d.BotConversations...)
			cp := store.CloneBotConv(conv)
			savedConv = cp
			return proto.DeltaPatch{BotConv: &cp}
		})
		if savedConv.ID == "" {
			return reply(nil, "Bot 会话归属不匹配")
		}
		return reply(savedConv, "")

	case "botConv.markRead":
		var p struct {
			ConversationID string  `json:"conversationId"`
			TopicID        *string `json:"topicId,omitempty"`
			SideChatID     *string `json:"sideChatId,omitempty"`
			ClearAllScopes bool    `json:"clearAllScopes,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		if strings.TrimSpace(p.ConversationID) == "" {
			return reply(map[string]any{"ok": false}, "")
		}
		changed := false
		s.Store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == p.ConversationID {
					c := d.BotConversations[i]
					if store.ClearBotConvUnread(&c, p.TopicID, p.SideChatID, p.ClearAllScopes) {
						d.BotConversations[i] = c
						changed = true
						cp := c
						return proto.DeltaPatch{BotConv: &cp}
					}
					return proto.DeltaPatch{}
				}
			}
			return proto.DeltaPatch{}
		})
		go s.Engine.RecordProactiveConvRead(p.ConversationID)
		return reply(map[string]any{"ok": true, "changed": changed}, "")

	case "botConv.setUnread":
		var p struct {
			ConversationID string `json:"conversationId"`
			UnreadCount    int    `json:"unreadCount"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		if strings.TrimSpace(p.ConversationID) == "" {
			return reply(map[string]any{"ok": false}, "")
		}
		changed := false
		s.Store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == p.ConversationID {
					c := d.BotConversations[i]
					if p.UnreadCount <= 0 {
						if store.ClearBotConvUnread(&c, nil, nil, true) {
							d.BotConversations[i] = c
							changed = true
							cp := c
							return proto.DeltaPatch{BotConv: &cp}
						}
						return proto.DeltaPatch{}
					}
					if c.UnreadCount != p.UnreadCount || c.LastReadBubbleID != "" {
						c.UnreadCount = p.UnreadCount
						c.LastReadBubbleID = ""
						c.ReadSeq++
						d.BotConversations[i] = c
						changed = true
						cp := c
						return proto.DeltaPatch{BotConv: &cp}
					}
					return proto.DeltaPatch{}
				}
			}
			return proto.DeltaPatch{}
		})
		return reply(map[string]any{"ok": true, "changed": changed}, "")

	case "botConv.delete":
		var p struct {
			ConversationID string `json:"conversationId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		s.Engine.StopBotRun(p.ConversationID)
		s.Store.MutateAndEmit("botConvDelete", func(d *store.DiskState) proto.DeltaPatch {
			out := make([]proto.BotConversation, 0, len(d.BotConversations))
			for _, c := range d.BotConversations {
				if c.ID != p.ConversationID {
					out = append(out, c)
				}
			}
			d.BotConversations = out
			return proto.DeltaPatch{DeletedBotConvID: p.ConversationID}
		})
		return reply(map[string]any{"deleted": true}, "")

	case "schedule.upsert":
		var task proto.ScheduledTask
		if err := json.Unmarshal(env.Params, &task); err != nil {
			return reply(nil, err.Error())
		}
		s.Store.MutateAndEmit("scheduleUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.ScheduledTasks {
				if d.ScheduledTasks[i].ID == task.ID {
					d.ScheduledTasks[i] = task
					return proto.DeltaPatch{ScheduledTask: &task}
				}
			}
			d.ScheduledTasks = append([]proto.ScheduledTask{task}, d.ScheduledTasks...)
			return proto.DeltaPatch{ScheduledTask: &task}
		})
		return reply(task, "")

	case "schedule.delete":
		var p struct {
			TaskID string `json:"taskId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		s.Store.MutateAndEmit("scheduleDelete", func(d *store.DiskState) proto.DeltaPatch {
			out := make([]proto.ScheduledTask, 0, len(d.ScheduledTasks))
			for _, t := range d.ScheduledTasks {
				if t.ID != p.TaskID {
					out = append(out, t)
				}
			}
			d.ScheduledTasks = out
			return proto.DeltaPatch{DeletedTaskID: p.TaskID}
		})
		return reply(map[string]any{"deleted": true}, "")

	case "schedule.runNow":
		var p struct {
			TaskID string `json:"taskId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(map[string]any{"started": s.Engine.RunScheduledTaskNow(p.TaskID)}, "")

	case "subscriptions.refresh":
		subs := s.Engine.RefreshSubscriptionsForce(ctx)
		return reply(subs, "")

	case "models.refresh":
		subs := s.Engine.RefreshSubscriptionsForce(ctx)
		var modelCatalog []proto.ModelOption
		var quota proto.QuotaSnapshot
		s.Store.Read(func(d *store.DiskState) {
			modelCatalog = store.CloneModelCatalog(d.ModelCatalog)
			quota = d.Quota
		})
		return reply(map[string]any{
			"subscriptions": subs,
			"modelCatalog":  modelCatalog,
			"quota":         quota,
		}, "")

	case "subscriptions.toggle":
		var p struct {
			Provider string `json:"provider"`
			Enabled  *bool  `json:"enabled,omitempty"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		subs, q := s.Engine.ToggleProviderSubscription(p.Provider, p.Enabled)
		return reply(map[string]any{"subscriptions": subs, "quota": q}, "")

	case "host.add":
		var h proto.ConnectedHost
		if err := json.Unmarshal(env.Params, &h); err != nil {
			return reply(nil, err.Error())
		}
		if h.ID == "" {
			h.ID = s.Store.NextID("host")
		}
		s.Store.MutateAndEmit("hostStatusUpdate", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.ConnectedHosts {
				d.ConnectedHosts[i].IsCurrent = false
			}
			h.IsCurrent = true
			d.ConnectedHosts = append([]proto.ConnectedHost{h}, d.ConnectedHosts...)
			return proto.DeltaPatch{ConnectedHosts: d.ConnectedHosts}
		})
		return reply(h, "")

	case "bench.run":
		return reply(s.Engine.RunBenchmark(ctx), "")

	case "sandbox.eval":
		var p struct {
			Language string `json:"language"`
			Code     string `json:"code"`
		}
		_ = json.Unmarshal(env.Params, &p)
		out, ms, err := s.Engine.EvalSandbox(ctx, p.Language, p.Code)
		errStr := ""
		if err != nil {
			errStr = err.Error()
		}
		return reply(map[string]any{"output": out, "elapsedMs": ms, "error": errStr}, "")

	case "settings.update":
		var settings proto.ExecutionSettings
		if err := json.Unmarshal(env.Params, &settings); err != nil {
			return reply(nil, err.Error())
		}
		switch strings.ToUpper(strings.TrimSpace(settings.MidTurnSendMode)) {
		case "STEER":
			settings.MidTurnSendMode = "STEER"
		default:
			settings.MidTurnSendMode = "QUEUE"
		}
		s.Store.MutateAndEmit("settingsUpdate", func(d *store.DiskState) proto.DeltaPatch {
			if prov := strings.TrimSpace(settings.DefaultProviderName); prov != "" {
				settings.DefaultProviderName = prov
			} else {
				settings.DefaultProviderName = d.Settings.DefaultProviderName
			}
			if mdl := strings.TrimSpace(settings.DefaultModelName); mdl != "" {
				settings.DefaultModelName = mdl
			} else {
				settings.DefaultModelName = d.Settings.DefaultModelName
			}
			if eff := strings.ToUpper(strings.TrimSpace(settings.DefaultReasoningEffort)); eff != "" {
				settings.DefaultReasoningEffort = eff
			} else {
				settings.DefaultReasoningEffort = d.Settings.DefaultReasoningEffort
			}
			if perm := strings.ToUpper(strings.TrimSpace(settings.DefaultModelPermission)); perm != "" {
				settings.DefaultModelPermission = perm
			} else {
				settings.DefaultModelPermission = d.Settings.DefaultModelPermission
			}
			if settings.DefaultFastMode == nil && d.Settings.DefaultFastMode != nil {
				v := *d.Settings.DefaultFastMode
				settings.DefaultFastMode = &v
			}
			if normLang := i18n.Normalize(settings.AppLanguage); normLang != "" {
				settings.AppLanguage = normLang
			} else {
				settings.AppLanguage = d.Settings.AppLanguage
			}
			d.Settings = settings
			return proto.DeltaPatch{Settings: &settings}
		})
		return reply(settings, "")

	case "plugins.toggle", "plugins.upsert":
		var p struct {
			PluginID  string            `json:"pluginId"`
			ID        string            `json:"id"`
			IsEnabled *bool             `json:"isEnabled,omitempty"`
			Enabled   *bool             `json:"enabled,omitempty"`
			Config    map[string]string `json:"config,omitempty"`
		}
		_ = json.Unmarshal(env.Params, &p)
		pid := strings.TrimSpace(p.PluginID)
		if pid == "" {
			pid = strings.TrimSpace(p.ID)
		}
		enabledPtr := p.IsEnabled
		if enabledPtr == nil {
			enabledPtr = p.Enabled
		}
		var outPlugins []proto.PluginItem
		s.Store.MutateAndEmit("pluginsUpdate", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Plugins {
				if d.Plugins[i].ID == pid {
					if enabledPtr != nil {
						d.Plugins[i].IsEnabled = *enabledPtr
					} else {
						d.Plugins[i].IsEnabled = !d.Plugins[i].IsEnabled
					}
					if p.Config != nil {
						d.Plugins[i].Config = p.Config
					}
				}
			}
			outPlugins = append([]proto.PluginItem(nil), d.Plugins...)
			return proto.DeltaPatch{Plugins: outPlugins}
		})
		return reply(outPlugins, "")

	case "provider.configure":
		var p struct {
			Provider     string    `json:"provider"`
			APIKey       *string   `json:"apiKey"`
			ClearAPIKey  bool      `json:"clearApiKey"`
			BaseURL      *string   `json:"baseUrl"`
			DefaultModel *string   `json:"defaultModel"`
			CustomModels *[]string `json:"customModels"`
			Enabled      *bool     `json:"enabled"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		if strings.TrimSpace(p.Provider) == "" {
			return reply(nil, "missing provider")
		}
		prev := s.Store.ProviderSecrets()[p.Provider]
		apiKeyVal := "__KEEP__"
		if p.ClearAPIKey {
			apiKeyVal = ""
		} else if p.APIKey != nil {
			trimmed := strings.TrimSpace(*p.APIKey)
			if trimmed != "" && trimmed != "__KEEP__" {
				apiKeyVal = trimmed
			}
		}
		baseURL := prev.BaseURL
		if p.BaseURL != nil {
			baseURL = strings.TrimSpace(*p.BaseURL)
		}
		defaultModel := prev.DefaultModel
		if p.DefaultModel != nil {
			defaultModel = strings.TrimSpace(*p.DefaultModel)
		}
		customModels := prev.CustomModels
		if p.CustomModels != nil {
			customModels = *p.CustomModels
		}
		enabledVal := prev.Enabled
		if p.Enabled != nil {
			enabledVal = p.Enabled
		}
		cfgs := s.Store.SetProviderSecret(p.Provider, store.ProviderSecretEntry{
			APIKey:       apiKeyVal,
			BaseURL:      baseURL,
			DefaultModel: defaultModel,
			CustomModels: customModels,
			Enabled:      enabledVal,
		})
		s.Engine.SyncRuntimeSecrets()
		subs := s.Engine.RefreshSubscriptionsForce(ctx)
		if p.Enabled != nil {
			subs, _ = s.Engine.ToggleProviderSubscription(p.Provider, p.Enabled)
		}
		s.Store.MutateAndEmit("subscriptionsUpdate", func(d *store.DiskState) proto.DeltaPatch {
			return proto.DeltaPatch{ProviderConfigs: cfgs}
		})
		var modelCatalog []proto.ModelOption
		var quota proto.QuotaSnapshot
		s.Store.Read(func(d *store.DiskState) {
			modelCatalog = store.CloneModelCatalog(d.ModelCatalog)
			quota = d.Quota
		})
		return reply(map[string]any{"ok": true, "subscriptions": subs, "modelCatalog": modelCatalog, "providerConfigs": cfgs, "quota": quota}, "")

	case "provider.diagnose":
		subs := s.Engine.RefreshSubscriptionsForce(ctx)
		var modelCatalog []proto.ModelOption
		var providerConfigs map[string]proto.ProviderUserConfig
		var quota proto.QuotaSnapshot
		s.Store.Read(func(d *store.DiskState) {
			modelCatalog = store.CloneModelCatalog(d.ModelCatalog)
			providerConfigs = store.CloneProviderConfigs(d.ProviderConfigs)
			quota = d.Quota
		})
		return reply(map[string]any{"subscriptions": subs, "modelCatalog": modelCatalog, "providerConfigs": providerConfigs, "quota": quota}, "")

	case "provider.checkUpdate":
		var p struct {
			Provider string `json:"provider"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		prov := strings.TrimSpace(p.Provider)
		if prov == "" {
			return reply(nil, "missing provider")
		}
		curVer, latestVer, status, subs, err := s.Engine.CheckProviderCLIUpdate(ctx, prov)
		if err != nil {
			return reply(map[string]any{
				"ok":             false,
				"provider":       prov,
				"currentVersion": curVer,
				"latestVersion":  latestVer,
				"updateStatus":   status,
				"subscriptions":  subs,
			}, err.Error())
		}
		return reply(map[string]any{
			"ok":             true,
			"provider":       prov,
			"currentVersion": curVer,
			"latestVersion":  latestVer,
			"updateStatus":   status,
			"subscriptions":  subs,
		}, "")

	case "provider.updateCli":
		var p struct {
			Provider string `json:"provider"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		prov := strings.TrimSpace(p.Provider)
		if prov == "" {
			return reply(nil, "missing provider")
		}
		prevVer, newVer, output, subs, err := s.Engine.UpdateProviderCLI(ctx, prov)
		if err != nil {
			return reply(map[string]any{
				"ok":              false,
				"provider":        prov,
				"previousVersion": prevVer,
				"currentVersion":  newVer,
				"output":          output,
				"subscriptions":   subs,
			}, err.Error())
		}
		var modelCatalog []proto.ModelOption
		s.Store.Read(func(d *store.DiskState) {
			modelCatalog = store.CloneModelCatalog(d.ModelCatalog)
		})
		return reply(map[string]any{
			"ok":              true,
			"provider":        prov,
			"previousVersion": prevVer,
			"currentVersion":  newVer,
			"output":          output,
			"subscriptions":   subs,
			"modelCatalog":    modelCatalog,
		}, "")

	case "provider.authAction":
		var p struct {
			Provider string `json:"provider"`
			Action   string `json:"action"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		prov := strings.TrimSpace(p.Provider)
		if prov == "" {
			return reply(nil, "missing provider")
		}
		res, err := s.Engine.RunProviderAuthAction(ctx, prov, p.Action)
		if err != nil {
			return reply(res, err.Error())
		}
		return reply(res, "")

	case "provider.opencodeConfig.get":
		cfg, err := s.Engine.GetOpenCodeConfig()
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(map[string]any{
			"ok":              true,
			"configPath":      cfg.ConfigPath,
			"model":           cfg.Model,
			"smallModel":      cfg.SmallModel,
			"availableModels": cfg.AvailableModels,
		}, "")

	case "provider.opencodeConfig.set":
		var p struct {
			Model      string `json:"model"`
			SmallModel string `json:"smallModel"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		cfg, subs, err := s.Engine.SetOpenCodeConfig(ctx, p.Model, p.SmallModel)
		if err != nil {
			return reply(nil, err.Error())
		}
		var modelCatalog []proto.ModelOption
		s.Store.Read(func(d *store.DiskState) {
			modelCatalog = store.CloneModelCatalog(d.ModelCatalog)
		})
		return reply(map[string]any{
			"ok":              true,
			"configPath":      cfg.ConfigPath,
			"model":           cfg.Model,
			"smallModel":      cfg.SmallModel,
			"availableModels": cfg.AvailableModels,
			"subscriptions":   subs,
			"modelCatalog":    modelCatalog,
		}, "")

	case "relay.configure":
		var p struct {
			RelayURL string `json:"relayUrl"`
		}
		_ = json.Unmarshal(env.Params, &p)
		u := strings.TrimSpace(p.RelayURL)
		s.Store.SetRelayURL(u)
		if u == "" {
			s.StopRelayClient()
		} else {
			addr := u
			path := "/v1/relay/host"
			lowU := strings.ToLower(u)
			if strings.HasPrefix(lowU, "ws://") || strings.HasPrefix(lowU, "wss://") ||
				strings.HasPrefix(lowU, "http://") || strings.HasPrefix(lowU, "https://") {
				if parsed, pErr := url.Parse(u); pErr == nil && parsed.Path != "" && parsed.Path != "/" {
					clean := strings.TrimRight(parsed.Path, "/")
					if strings.HasSuffix(clean, "/v1/relay/client") {
						path = strings.TrimSuffix(clean, "/client") + "/host"
					} else if strings.HasSuffix(clean, "/v1/relay") {
						path = clean + "/host"
					} else {
						path = clean
					}
				}
			}
			s.StartRelayClient(context.Background(), addr, path)
		}
		return reply(map[string]any{"ok": true, "relayUrl": u}, "")

	case "attachment.upload":
		var p struct {
			Name       string `json:"name"`
			Kind       string `json:"kind"`
			DataBase64 string `json:"dataBase64"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		raw, err := base64.StdEncoding.DecodeString(p.DataBase64)
		if err != nil {
			return reply(nil, "invalid base64 attachment payload")
		}
		fileName, localPath, err := s.saveAttachmentBytes(p.Name, p.Kind, raw)
		if err != nil {
			return reply(nil, err.Error())
		}
		sniffEnd := len(raw)
		if sniffEnd > 512 {
			sniffEnd = 512
		}
		return reply(map[string]any{
			"ok":           true,
			"fileName":     fileName,
			"localPath":    localPath,
			"downloadPath": "/v1/attachments/" + fileName,
			"sizeBytes":    int64(len(raw)),
			"mimeType":     detectAttachmentMimeType(fileName, raw[:sniffEnd]),
		}, "")

	case "attachment.uploadChunk":
		var p struct {
			UploadID   string `json:"uploadId"`
			Name       string `json:"name"`
			Kind       string `json:"kind"`
			Offset     int64  `json:"offset"`
			DataBase64 string `json:"dataBase64"`
			EOF        bool   `json:"eof"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		chunk, err := base64.StdEncoding.DecodeString(p.DataBase64)
		if err != nil {
			return reply(nil, "invalid base64 chunk")
		}
		if len(chunk) > 4*1024*1024 {
			return reply(nil, "chunk exceeds 4MiB WS limit")
		}
		fileName, localPath, mimeType, totalBytes, done, err := s.appendAttachmentChunk(callerID, p.UploadID, p.Name, p.Kind, p.Offset, chunk, p.EOF)
		if err != nil {
			return reply(nil, err.Error())
		}
		if !done {
			return reply(map[string]any{
				"ok":        true,
				"done":      false,
				"sizeBytes": totalBytes,
			}, "")
		}
		return reply(map[string]any{
			"ok":           true,
			"done":         true,
			"fileName":     fileName,
			"localPath":    localPath,
			"downloadPath": "/v1/attachments/" + fileName,
			"sizeBytes":    totalBytes,
			"mimeType":     mimeType,
		}, "")

	case "attachment.uploadAbort":
		var p struct {
			UploadID string `json:"uploadId"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		aborted, err := s.abortAttachmentUpload(callerID, p.UploadID)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(map[string]any{"ok": true, "aborted": aborted}, "")

	case "attachment.thumb":
		res, errMsg := s.handleAttachmentThumbRPC(ctx, env.Params)
		return reply(res, errMsg)

	case "attachment.fetch":
		var p struct {
			FileName string `json:"fileName"`
			Path     string `json:"path"`
		}
		_ = json.Unmarshal(env.Params, &p)
		rawName := strings.TrimSpace(p.FileName)
		if rawName == "" {
			rawName = strings.TrimSpace(p.Path)
		}
		targetReal, fErr := s.resolveSafeUploadFile(rawName)
		if fErr != nil {
			return reply(nil, fErr.Error())
		}
		if st, sErr := os.Stat(targetReal); sErr != nil {
			return reply(nil, sErr.Error())
		} else if st.IsDir() {
			return reply(nil, "target is directory")
		} else if st.Size() > 22*1024*1024 {
			return reply(nil, "attachment exceeds 22MiB WS RPC limit; use attachment.fetchChunk or HTTP /v1/attachments")
		}
		data, err := os.ReadFile(targetReal)
		if err != nil {
			return reply(nil, err.Error())
		}
		sniffEnd := len(data)
		if sniffEnd > 512 {
			sniffEnd = 512
		}
		return reply(map[string]any{
			"ok":         true,
			"fileName":   filepath.Base(targetReal),
			"mimeType":   detectAttachmentMimeType(filepath.Base(targetReal), data[:sniffEnd]),
			"sizeBytes":  int64(len(data)),
			"dataBase64": base64.StdEncoding.EncodeToString(data),
		}, "")

	case "attachment.fetchChunk":
		var p struct {
			FileName string `json:"fileName"`
			Path     string `json:"path"`
			Offset   int64  `json:"offset"`
			Length   int64  `json:"length"`
		}
		_ = json.Unmarshal(env.Params, &p)
		rawName := strings.TrimSpace(p.FileName)
		if rawName == "" {
			rawName = strings.TrimSpace(p.Path)
		}
		targetReal, fErr := s.resolveSafeUploadFile(rawName)
		if fErr != nil {
			return reply(nil, fErr.Error())
		}
		st, sErr := os.Stat(targetReal)
		if sErr != nil {
			return reply(nil, sErr.Error())
		}
		if st.IsDir() {
			return reply(nil, "target is directory")
		}
		totalBytes := st.Size()
		offset := p.Offset
		if offset < 0 {
			offset = 0
		}
		if offset > totalBytes {
			return reply(nil, "offset past EOF")
		}
		length := p.Length
		if length <= 0 {
			length = 1572864
		}
		if length > 2097152 {
			length = 2097152
		}
		f, oErr := os.Open(targetReal)
		if oErr != nil {
			return reply(nil, oErr.Error())
		}
		defer f.Close()
		var sniff [512]byte
		sniffLen, _ := f.ReadAt(sniff[:], 0)
		toRead := length
		if offset+toRead > totalBytes {
			toRead = totalBytes - offset
		}
		buf := make([]byte, toRead)
		n, rErr := f.ReadAt(buf, offset)
		if rErr != nil && rErr != io.EOF {
			return reply(nil, rErr.Error())
		}
		buf = buf[:n]
		eof := offset+int64(n) >= totalBytes
		return reply(map[string]any{
			"ok":         true,
			"fileName":   filepath.Base(targetReal),
			"mimeType":   detectAttachmentMimeType(filepath.Base(targetReal), sniff[:sniffLen]),
			"totalBytes": totalBytes,
			"offset":     offset,
			"eof":        eof,
			"dataBase64": base64.StdEncoding.EncodeToString(buf),
		}, "")

	case "git.status", "git.branches":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
		}
		_ = json.Unmarshal(env.Params, &p)
		dir := s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir)
		return reply(gitops.InspectRepoStatus(ctx, dir), "")

	case "git.checkout":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
			Branch    string `json:"branch"`
			Create    bool   `json:"create"`
		}
		_ = json.Unmarshal(env.Params, &p)
		dir := s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir)
		br, err := gitops.CheckoutBranch(ctx, dir, p.Branch, p.Create)
		if err != nil {
			return reply(nil, err.Error())
		}
		if p.ProjectID != "" {
			s.Engine.RefreshProjectDiffs(p.ProjectID)
		}
		return reply(map[string]any{"ok": true, "branch": br}, "")

	case "git.commit":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
			Message   string `json:"message"`
			Push      bool   `json:"push"`
		}
		_ = json.Unmarshal(env.Params, &p)
		dir := s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir)
		out, err := gitops.CommitAll(ctx, dir, p.Message, p.Push)
		if err != nil {
			return reply(map[string]any{"output": out}, err.Error())
		}
		if p.ProjectID != "" {
			s.Engine.RefreshProjectDiffs(p.ProjectID)
		}
		return reply(map[string]any{"ok": true, "output": out}, "")

	case "git.push":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
		}
		_ = json.Unmarshal(env.Params, &p)
		dir := s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir)
		out, err := gitops.PushCurrentBranch(ctx, dir)
		if err != nil {
			return reply(map[string]any{"output": out}, err.Error())
		}
		if p.ProjectID != "" {
			s.Engine.RefreshProjectDiffs(p.ProjectID)
		}
		return reply(map[string]any{"ok": true, "output": out}, "")

	case "git.pr.list", "git.prs":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
		}
		_ = json.Unmarshal(env.Params, &p)
		prs, err := gitops.ListPullRequests(ctx, s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir))
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(prs, "")

	case "git.pr.create":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
			Title     string `json:"title"`
			Body      string `json:"body"`
			Base      string `json:"base"`
		}
		_ = json.Unmarshal(env.Params, &p)
		pr, err := gitops.CreatePullRequest(ctx, s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir), p.Title, p.Body, p.Base)
		if err != nil {
			return reply(nil, err.Error())
		}
		out := map[string]any{
			"ok": true,
			"pr": pr,
		}
		if pr != nil {
			out["number"] = pr.Number
			out["title"] = pr.Title
			out["state"] = pr.State
			out["headRefName"] = pr.Branch
			out["branch"] = pr.Branch
			out["url"] = pr.URL
			out["author"] = ""
			out["updatedAt"] = pr.UpdatedAt
		}
		return reply(out, "")

	case "git.issues.list", "git.issues":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
		}
		_ = json.Unmarshal(env.Params, &p)
		issues, err := gitops.ListIssues(ctx, s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir))
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(issues, "")

	case "workspace.scripts.list":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(s.Engine.DiscoverWorkspaceScripts(s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir)), "")

	case "workspace.scripts.start":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
			ScriptID  string `json:"scriptId"`
			Command   string `json:"command"`
		}
		_ = json.Unmarshal(env.Params, &p)
		res, err := s.Engine.StartWorkspaceScript(ctx, s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir), p.ScriptID, p.Command)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(map[string]any{
			"ok":         true,
			"id":         res.ID,
			"name":       res.Name,
			"command":    res.Command,
			"category":   res.Icon,
			"icon":       res.Icon,
			"status":     res.Status,
			"isRunning":  res.Status == "running",
			"pid":        res.PID,
			"port":       res.Port,
			"recentLogs": res.RecentLogs,
			"lastOutput": strings.Join(res.RecentLogs, "\n"),
			"script":     res,
		}, "")

	case "workspace.scripts.stop":
		var p struct {
			ProjectID string `json:"projectId"`
			Workdir   string `json:"workdir"`
			ScriptID  string `json:"scriptId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		stopped := s.Engine.StopWorkspaceScript(s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir), p.ScriptID)
		return reply(map[string]any{"ok": stopped, "stopped": stopped}, "")

	case "terminal.exec":
		var p struct {
			ProjectID  string `json:"projectId"`
			Workdir    string `json:"workdir"`
			Command    string `json:"command"`
			TimeoutSec int    `json:"timeoutSec"`
		}
		_ = json.Unmarshal(env.Params, &p)
		out, ms, code, err := s.Engine.ExecTerminalCommand(ctx, s.resolveProjectWorkdirParam(p.ProjectID, p.Workdir), p.Command, p.TimeoutSec)
		errStr := ""
		if err != nil {
			errStr = err.Error()
		}
		return reply(map[string]any{"output": out, "elapsedMs": ms, "exitCode": code, "error": errStr}, "")

	case "studio.generateImage":
		var p struct {
			Prompt       string `json:"prompt"`
			Style        string `json:"style"`
			Ratio        string `json:"ratio"`
			ProviderName string `json:"providerName"`
		}
		_ = json.Unmarshal(env.Params, &p)
		res, err := s.Engine.GenerateStudioImage(ctx, p.Prompt, p.Style, p.Ratio, p.ProviderName)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(res, "")

	case "studio.artwork.delete":
		var p struct {
			ID string `json:"id"`
		}
		_ = json.Unmarshal(env.Params, &p)
		ok := s.Store.DeleteStudioArtwork(p.ID)
		return reply(map[string]any{"ok": ok, "deleted": ok}, "")

	case "llm.quick":
		var p struct {
			Task         string `json:"task"`
			Input        string `json:"input"`
			TargetLang   string `json:"targetLang"`
			ProviderName string `json:"providerName"`
			ModelName    string `json:"modelName"`
		}
		_ = json.Unmarshal(env.Params, &p)
		txt, provUsed, err := s.Engine.RunQuickLLM(ctx, p.Task, p.Input, p.TargetLang, p.ProviderName, p.ModelName)
		if err != nil {
			return reply(nil, err.Error())
		}
		return reply(map[string]any{"ok": true, "text": txt, "providerUsed": provUsed}, "")

	case "http.proxy":
		var p struct {
			Method  string            `json:"method"`
			URL     string            `json:"url"`
			Headers map[string]string `json:"headers"`
			Body    string            `json:"body"`
		}
		_ = json.Unmarshal(env.Params, &p)
		return reply(s.Engine.ExecuteHTTPProxy(ctx, p.Method, p.URL, p.Headers, p.Body), "")

	case "pair.auth":
		var p struct {
			DeviceToken string `json:"deviceToken"`
		}
		_ = json.Unmarshal(env.Params, &p)
		if strings.TrimSpace(p.DeviceToken) != "" {
			if devID, ok := s.Store.VerifyDeviceTokenDeviceID(p.DeviceToken); ok {
				if onDeviceAuth != nil {
					onDeviceAuth(devID)
				}
				info := s.Store.HostInfo()
				return reply(map[string]any{
					"ok":       true,
					"deviceId": devID,
					"serverId": info.ServerID,
					"hostName": info.Name,
					"osKind":   info.OSKind,
				}, "")
			}
		}
		return reply(nil, "unauthorized: invalid device token")

	case "pair.offer":
		var p struct {
			Rotate bool `json:"rotate"`
			TTLSec int  `json:"ttlSec"`
		}
		_ = json.Unmarshal(env.Params, &p)
		if p.Rotate {
			s.Store.RotateOffer()
		}
		ttl := store.OfferTTL
		if p.TTLSec > 0 {
			ttl = time.Duration(p.TTLSec) * time.Second
			if ttl > store.OfferTTL {
				ttl = store.OfferTTL
			}
		}
		offer, uri := s.Store.BuildPairingOffer(ttl)
		info := s.Store.HostInfo()
		return reply(map[string]any{
			"ok":                 true,
			"offerUri":           uri,
			"offer":              offer,
			"serverId":           info.ServerID,
			"pubKey":             s.pubB64,
			"endpoints":          info.Endpoints,
			"tailscaleEndpoints": info.TailscaleEndpoints,
			"tunnelUrl":          info.TunnelURL,
			"relayUrl":           info.RelayURL,
			"expiresAtUnix":      offer.ExpiresAtUnix,
		}, "")

	case "pair.exchange":
		rlKey := "pair_rpc:" + callerID
		if s.pairAttemptBlocked(rlKey) {
			return reply(nil, "尝试过于频繁，请稍后再试")
		}
		var p struct {
			OfferToken      string `json:"offerToken"`
			ClientPubKey    string `json:"clientPubKey"`
			DeviceName      string `json:"deviceName"`
			Platform        string `json:"platform"`
			OSKind          string `json:"osKind"`
			DeviceID        string `json:"deviceId"`
			Transport       string `json:"transport"`
			WSHandshakedPub string `json:"_wsHandshakedPub"`
		}
		_ = json.Unmarshal(env.Params, &p)
		offerTok := strings.TrimSpace(p.OfferToken)
		offerOK := offerTok != "" && s.Store.VerifyOfferToken(offerTok)
		if offerTok != "" && !offerOK {
			s.notePairFailure(rlKey)
			return reply(nil, "连接链接已过期，请在电脑端刷新二维码")
		}
		info := s.Store.HostInfo()
		safetyFP := s.computeSafetyFingerprint(p.ClientPubKey, info.ServerID)
		pubKeyProven := strings.TrimSpace(p.WSHandshakedPub) != "" &&
			strings.TrimSpace(p.ClientPubKey) == strings.TrimSpace(p.WSHandshakedPub)
		var dev proto.PairedDevice
		var tok string
		var approved bool
		if offerOK || !s.Store.RequireDeviceApproval() {
			if !offerOK {
				s.notePairFailure(rlKey)
			}
			dev, tok, approved = s.Store.RegisterOrRequestDeviceAuthenticated(
				p.DeviceID, p.DeviceName, p.Platform, p.OSKind,
				p.ClientPubKey, safetyFP, p.Transport, "",
				offerOK, pubKeyProven,
			)
		} else {
			s.notePairFailure(rlKey)
			dev = s.Store.RegisterUnauthenticatedApprovalRequest(
				p.DeviceID, p.DeviceName, p.Platform, p.OSKind,
				p.ClientPubKey, safetyFP, p.Transport, "",
			)
			approved = false
		}
		if !approved {
			lang := s.Store.AppLanguage()
			s.Store.BroadcastEnvelope(proto.RpcEnvelope{
				Type: proto.EventNotify,
				Notify: &proto.NotifyEvent{
					Kind:             "deviceApprovalRequired",
					Title:            i18n.T(lang, "新设备请求连接", "New Device Pairing Request"),
					Body:             fmt.Sprintf(i18n.T(lang, "%s 请求连接，请在电脑端点击「允许」", "%s wants to connect. Click \"Allow\" on your computer."), dev.DeviceName),
					TargetID:         dev.DeviceID,
					TargetType:       "device",
					SenderID:         dev.DeviceID,
					SenderName:       dev.DeviceName,
					ConversationName: dev.DeviceName,
				},
				TimestampMs: time.Now().UnixMilli(),
			})
			return reply(map[string]any{
				"ok":                false,
				"pendingApproval":   true,
				"deviceId":          dev.DeviceID,
				"approvalCode":      dev.ApprovalCode,
				"serverId":          info.ServerID,
				"hostName":          info.Name,
				"osKind":            info.OSKind,
				"hostPubKey":        s.pubB64,
				"safetyFingerprint": safetyFP,
			}, "")
		}
		if onDeviceAuth != nil {
			onDeviceAuth(dev.DeviceID)
		}
		return reply(map[string]any{
			"ok":                 true,
			"deviceId":           dev.DeviceID,
			"deviceToken":        tok,
			"serverId":           info.ServerID,
			"hostName":           info.Name,
			"osKind":             info.OSKind,
			"endpoints":          info.Endpoints,
			"tailscaleEndpoints": info.TailscaleEndpoints,
			"tunnelUrl":          info.TunnelURL,
			"relayUrl":           info.RelayURL,
			"hostPubKey":         s.pubB64,
			"safetyFingerprint":  safetyFP,
		}, "")

	case "pair.status":
		rlKey := "pair_status_rpc:" + callerID
		if s.pairAttemptBlocked(rlKey) {
			return reply(nil, "尝试过于频繁，请稍后再试")
		}
		var p struct {
			DeviceID     string `json:"deviceId"`
			ApprovalCode string `json:"approvalCode"`
		}
		_ = json.Unmarshal(env.Params, &p)
		status, dev, tok, codeMatched := s.Store.GetPendingDeviceStatusDetailed(
			strings.TrimSpace(p.DeviceID), strings.TrimSpace(p.ApprovalCode),
		)
		if status == "APPROVED" && tok != "" && dev != nil {
			if onDeviceAuth != nil {
				onDeviceAuth(dev.DeviceID)
			}
			info := s.Store.HostInfo()
			return reply(map[string]any{
				"ok":                 true,
				"status":             "APPROVED",
				"deviceId":           dev.DeviceID,
				"deviceToken":        tok,
				"serverId":           info.ServerID,
				"hostName":           info.Name,
				"osKind":             info.OSKind,
				"endpoints":          info.Endpoints,
				"tailscaleEndpoints": info.TailscaleEndpoints,
				"tunnelUrl":          info.TunnelURL,
				"relayUrl":           info.RelayURL,
				"hostPubKey":         s.pubB64,
				"safetyFingerprint":  dev.SafetyFingerprint,
			}, "")
		}
		if status == "NOT_FOUND" || !codeMatched {
			s.notePairFailure(rlKey)
		}
		return reply(map[string]any{
			"ok":     false,
			"status": status,
		}, "")

	case "device.list":
		return reply(map[string]any{
			"requireDeviceApproval": s.Store.RequireDeviceApproval(),
			"devices":               s.Store.PairedDevices(),
		}, "")

	case "device.approve":
		var p struct {
			DeviceIDOrCode string `json:"deviceIdOrCode"`
			DeviceID       string `json:"deviceId"`
			ApprovalCode   string `json:"approvalCode"`
		}
		_ = json.Unmarshal(env.Params, &p)
		key := p.DeviceIDOrCode
		if key == "" {
			key = p.DeviceID
		}
		if key == "" {
			key = p.ApprovalCode
		}
		dev, _, ok := s.Store.ApprovePairedDevice(key)
		if !ok {
			return reply(nil, "device or approval code not found")
		}
		return reply(map[string]any{"ok": true, "device": dev}, "")

	case "device.revoke":
		var p struct {
			DeviceID string `json:"deviceId"`
		}
		_ = json.Unmarshal(env.Params, &p)
		s.disconnectDeviceSessions(p.DeviceID)
		if !s.Store.RevokePairedDevice(p.DeviceID) {
			return reply(nil, "device not found")
		}
		s.disconnectDeviceSessions(p.DeviceID)
		return reply(map[string]any{"ok": true, "deviceId": p.DeviceID}, "")

	case "device.setApprovalPolicy":
		var p struct {
			Require               *bool `json:"require"`
			RequireDeviceApproval *bool `json:"requireDeviceApproval"`
		}
		if err := json.Unmarshal(env.Params, &p); err != nil {
			return reply(nil, err.Error())
		}
		reqVal := false
		if p.Require != nil {
			reqVal = *p.Require
		} else if p.RequireDeviceApproval != nil {
			reqVal = *p.RequireDeviceApproval
		}
		hi := s.Store.SetRequireDeviceApproval(reqVal)
		return reply(map[string]any{"ok": true, "requireDeviceApproval": hi.RequireDeviceApproval, "hostInfo": hi}, "")

	case "tunnel.status":
		return reply(map[string]any{
			"tunnel":            s.Tunnel.Status(),
			"tailscale":         discovery.DetectTailscaleStatus(s.Store.Port()),
			"embeddedTailscale": s.EmbeddedTS.CachedStatus(),
		}, "")

	case "tunnel.start":
		if err := s.Tunnel.StartCloudflared(context.Background(), s.Store.Port()); err != nil {
			return reply(s.Tunnel.Status(), err.Error())
		}
		return reply(s.Tunnel.Status(), "")

	case "tunnel.stop":
		s.Tunnel.Stop()
		s.Store.SetCustomTunnelURL("")
		return reply(s.Tunnel.Status(), "")

	case "tunnel.configure":
		var p struct {
			TunnelURL string `json:"tunnelUrl"`
		}
		_ = json.Unmarshal(env.Params, &p)
		if err := s.Tunnel.SetCustomURL(p.TunnelURL); err != nil {
			return reply(nil, err.Error())
		}
		s.Store.SetCustomTunnelURL(p.TunnelURL)
		return reply(s.Tunnel.Status(), "")

	case "tailscale.status":
		return reply(map[string]any{
			"system":   discovery.DetectTailscaleStatus(s.Store.Port()),
			"embedded": s.EmbeddedTS.Status(),
		}, "")

	case "tailscale.start":
		var p struct {
			ControlURL  string `json:"controlUrl"`
			AuthKey     string `json:"authKey"`
			Hostname    string `json:"hostname"`
			Interactive *bool  `json:"interactive"`
		}
		_ = json.Unmarshal(env.Params, &p)
		interactive := true
		if p.Interactive != nil {
			interactive = *p.Interactive
		} else if strings.TrimSpace(p.AuthKey) != "" {
			interactive = false
		}
		snap, err := s.StartEmbeddedTailscale(p.ControlURL, p.AuthKey, p.Hostname, interactive)
		if err != nil {
			return reply(snap, err.Error())
		}
		return reply(snap, "")

	case "tailscale.stop":
		snap := s.StopEmbeddedTailscale(true)
		return reply(snap, "")

	case "tailscale.logout":
		snap := s.LogoutEmbeddedTailscale()
		return reply(snap, "")

	default:
		return reply(nil, "unknown method: "+env.Method)
	}
}

func (s *Server) resolveProjectWorkdirParam(projectID, workdir string) string {
	if strings.TrimSpace(workdir) != "" {
		return gitops.ExpandHome(workdir)
	}
	var matchedPath, firstExisting, firstPath, defRoot string
	s.Store.Read(func(d *store.DiskState) {
		if projectID != "" {
			for _, p := range d.Projects {
				if p.ID == projectID {
					matchedPath = gitops.ExpandHome(p.WorkspacePath)
					return
				}
			}
		}
		for i, p := range d.Projects {
			wp := gitops.ExpandHome(p.WorkspacePath)
			if i == 0 {
				firstPath = wp
			}
			if firstExisting == "" && wp != "" {
				if st, err := os.Stat(wp); err == nil && st.IsDir() {
					firstExisting = wp
				}
			}
		}
		defRoot = gitops.ExpandHome(d.Settings.DefaultProjectsRootPath)
	})
	if matchedPath != "" {
		return matchedPath
	}
	if firstExisting != "" {
		return firstExisting
	}
	if firstPath != "" {
		return firstPath
	}
	if defRoot != "" {
		if st, err := os.Stat(defRoot); err == nil && st.IsDir() {
			return defRoot
		}
	}
	if wd, err := os.Getwd(); err == nil && wd != "" && wd != "/" {
		return wd
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		return home
	}
	return defRoot
}

func mustJSON(v any) json.RawMessage {
	b, _ := json.Marshal(v)
	return b
}

// Take a stable snapshot before canceling a run. The mutation checks the target again under the write lock.
func (s *Server) chatForMutation(id string, includeHistory bool) *proto.ChatSession {
	var snap *proto.ChatSession
	s.Store.Read(func(d *store.DiskState) {
		for _, chat := range d.Sessions {
			if chat.ID == id {
				cp := proto.ChatSession{IsLocked: chat.IsLocked, IsArchived: chat.IsArchived, IsRunning: chat.IsRunning, MessageSeq: chat.MessageSeq, ProjectID: chat.ProjectID}
				if includeHistory {
					cp = store.CloneSession(chat)
				}
				snap = &cp
				break
			}
		}
	})
	return snap
}

func (s *Server) stopProjectChats(id string) {
	var active []string
	s.Store.Read(func(d *store.DiskState) {
		for _, x := range d.Sessions {
			if x.ProjectID != nil && *x.ProjectID == id && x.IsRunning {
				active = append(active, x.ID)
			}
		}
	})
	for _, sid := range active {
		s.Engine.StopChat(sid)
	}
}
