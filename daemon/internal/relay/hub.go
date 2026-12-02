package relay

import (
	"crypto/subtle"
	"encoding/json"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"milo.nexusai/daemon/internal/ws"
)

const (
	maxHostRooms      = 1024
	maxClientsPerRoom = 64
)

// clientPingInterval controls the WebSocket keepalive Ping cadence sent from the Relay Hub
// to connected mobile/desktop clients (must stay well below Android's 35s socket read timeout,
// Hub's 90s read timeout, and Nginx/Cloudflare 60–100s idle proxy timeouts).
var clientPingInterval = 15 * time.Second

// Hub implements a zero-knowledge E2EE WebSocket relay pairing host daemons and mobile/desktop
// clients across NAT boundaries indexed strictly by serverId (protected by hostToken).
// All device authorization happens end-to-end inside encrypted channels on the host daemon.
type hostRoom struct {
	serverID  string
	pubKey    string
	hostToken string
	conn      *ws.Conn
	clients   map[string]*clientPeer
}

type clientPeer struct {
	id   string
	conn *ws.Conn
	send chan []byte
	done chan struct{}
	once sync.Once
}

func (cp *clientPeer) enqueue(msg []byte) {
	select {
	case <-cp.done:
		return
	default:
	}
	select {
	case cp.send <- msg:
	default:
		// Slow/stalled unauthenticated relay client: close rather than stalling the entire host room.
		cp.close()
	}
}

func (cp *clientPeer) close() {
	cp.once.Do(func() {
		close(cp.done)
		_ = cp.conn.Close()
	})
}

type RelayControl struct {
	Type     string `json:"type"`
	TargetID string `json:"targetId,omitempty"`
	ServerID string `json:"serverId,omitempty"`
	PubKey   string `json:"pubKey,omitempty"`
	Payload  string `json:"payload,omitempty"` // opaque base64 ChaCha20-Poly1305 packet
}

type Hub struct {
	mu             sync.RWMutex
	hosts          map[string]*hostRoom // serverId -> room
	hostTokens     map[string]string    // active/pinned serverId -> secret hostToken
	pinnedHostToks map[string]string    // explicitly pre-pinned trusted serverId -> hostToken
	seq            atomic.Uint64
}

func NewHub() *Hub {
	return &Hub{
		hosts:          make(map[string]*hostRoom),
		hostTokens:     make(map[string]string),
		pinnedHostToks: make(map[string]string),
	}
}

// PinHostToken permanently reserves serverID for the given hostToken so unauthenticated
// callers cannot hijack the slot before the legitimate host connects.
func (h *Hub) PinHostToken(serverID, hostToken string) {
	serverID = strings.TrimSpace(serverID)
	hostToken = strings.TrimSpace(hostToken)
	if serverID == "" || hostToken == "" {
		return
	}
	h.mu.Lock()
	h.pinnedHostToks[serverID] = hostToken
	h.hostTokens[serverID] = hostToken
	h.mu.Unlock()
}

func ctEqual(a, b string) bool {
	if len(a) != len(b) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}

func (h *Hub) HandleHostWS(w http.ResponseWriter, r *http.Request) {
	serverID := strings.TrimSpace(r.URL.Query().Get("serverId"))
	pubKey := strings.TrimSpace(r.URL.Query().Get("pubKey"))
	hostToken := strings.TrimSpace(r.URL.Query().Get("hostToken"))
	if serverID == "" {
		http.Error(w, "missing serverId", http.StatusBadRequest)
		return
	}

	// Pre-check only without mutating hostTokens before Upgrade succeeds (prevents pre-upgrade squatting).
	h.mu.RLock()
	if pinnedTok := h.hostTokens[serverID]; pinnedTok != "" && !ctEqual(pinnedTok, hostToken) {
		h.mu.RUnlock()
		http.Error(w, "forbidden: hostToken mismatch", http.StatusForbidden)
		return
	}
	if existing, exists := h.hosts[serverID]; exists && existing != nil && hostToken == "" {
		h.mu.RUnlock()
		http.Error(w, "conflict: host slot already active", http.StatusConflict)
		return
	}
	h.mu.RUnlock()

	conn, err := ws.Upgrade(w, r)
	if err != nil {
		return
	}
	conn.SetReadTimeout(90 * time.Second)

	room := &hostRoom{
		serverID:  serverID,
		pubKey:    pubKey,
		hostToken: hostToken,
		conn:      conn,
		clients:   make(map[string]*clientPeer),
	}

	var replacedConn *ws.Conn
	h.mu.Lock()
	if pinnedTok := h.hostTokens[serverID]; pinnedTok != "" && !ctEqual(pinnedTok, hostToken) {
		h.mu.Unlock()
		_ = conn.Close()
		return
	}
	if existing, exists := h.hosts[serverID]; exists && existing != nil {
		if hostToken == "" || !ctEqual(existing.hostToken, hostToken) {
			h.mu.Unlock()
			_ = conn.Close()
			return
		}
		replacedConn = existing.conn
	} else if len(h.hosts) >= maxHostRooms {
		h.mu.Unlock()
		_ = conn.Close()
		return
	}
	if hostToken != "" && h.hostTokens[serverID] == "" {
		h.hostTokens[serverID] = hostToken
	}
	h.hosts[serverID] = room
	h.mu.Unlock()

	if replacedConn != nil {
		_ = replacedConn.Close()
	}

	defer func() {
		var toClose []*clientPeer
		h.mu.Lock()
		if cur, ok := h.hosts[serverID]; ok && cur == room {
			delete(h.hosts, serverID)
			// Release ephemeral hostToken on disconnect unless explicitly pre-pinned,
			// so unauthenticated squatters cannot permanently DoS a serverId.
			if h.pinnedHostToks[serverID] == "" {
				delete(h.hostTokens, serverID)
			}
		}
		for _, cl := range room.clients {
			toClose = append(toClose, cl)
		}
		room.clients = make(map[string]*clientPeer)
		h.mu.Unlock()

		// Perform blocking network closes strictly outside global lock.
		for _, c := range toClose {
			c.close()
		}
		_ = conn.Close()
	}()

	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		var ctrl RelayControl
		if json.Unmarshal(data, &ctrl) != nil {
			continue
		}
		if ctrl.Type == "relay.wake" {
			var targets []*clientPeer
			h.mu.RLock()
			if len(room.clients) > 0 {
				targets = make([]*clientPeer, 0, len(room.clients))
				for _, cl := range room.clients {
					targets = append(targets, cl)
				}
			}
			h.mu.RUnlock()
			for _, tc := range targets {
				tc.enqueue(data)
			}
			continue
		}
		h.mu.RLock()
		target := room.clients[ctrl.TargetID]
		h.mu.RUnlock()
		if target != nil {
			target.enqueue(data)
		}
	}
}

func (h *Hub) HandleClientWS(w http.ResponseWriter, r *http.Request) {
	conn, err := ws.Upgrade(w, r)
	if err != nil {
		return
	}
	conn.SetReadTimeout(90 * time.Second)
	serverID := strings.TrimSpace(r.URL.Query().Get("serverId"))

	h.mu.Lock()
	room := h.hosts[serverID]
	if room == nil {
		h.mu.Unlock()
		msg, _ := json.Marshal(RelayControl{Type: "relay.error", Payload: "host_offline"})
		_ = conn.WriteText(msg)
		_ = conn.Close()
		return
	}
	if len(room.clients) >= maxClientsPerRoom {
		h.mu.Unlock()
		msg, _ := json.Marshal(RelayControl{Type: "relay.error", Payload: "room_full"})
		_ = conn.WriteText(msg)
		_ = conn.Close()
		return
	}
	cid := "rc_" + strconv.FormatUint(h.seq.Add(1), 10)
	peer := &clientPeer{
		id:   cid,
		conn: conn,
		send: make(chan []byte, 128),
		done: make(chan struct{}),
	}
	room.clients[cid] = peer
	roomServerID := room.serverID
	roomPubKey := room.pubKey
	h.mu.Unlock()

	go func() {
		defer peer.close()
		pingEvery := clientPingInterval
		if pingEvery <= 0 {
			pingEvery = 15 * time.Second
		}
		pingTicker := time.NewTicker(pingEvery)
		defer pingTicker.Stop()
		for {
			select {
			case <-peer.done:
				return
			case out := <-peer.send:
				if err := conn.WriteText(out); err != nil {
					return
				}
			case <-pingTicker.C:
				if err := conn.WritePing([]byte("milo")); err != nil {
					return
				}
			}
		}
	}()

	readyMsg, _ := json.Marshal(RelayControl{
		Type:     "relay.ready",
		TargetID: cid,
		ServerID: roomServerID,
		PubKey:   roomPubKey,
	})
	peer.enqueue(readyMsg)

	defer func() {
		h.mu.Lock()
		delete(room.clients, cid)
		hostConn := room.conn
		h.mu.Unlock()
		peer.close()
		if hostConn != nil {
			if discMsg, mErr := json.Marshal(RelayControl{
				Type:     "relay.peer_disconnected",
				TargetID: cid,
			}); mErr == nil {
				_ = hostConn.WriteText(discMsg)
			}
		}
	}()

	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		var ctrl RelayControl
		if json.Unmarshal(data, &ctrl) != nil {
			continue
		}
		// Security: clients may ONLY forward encrypted E2EE envelopes ("relay.msg" / "relay.msg2"),
		// never control frames such as "relay.peer_disconnected" or "relay.ready".
		if ctrl.Type != "relay.msg" && ctrl.Type != "relay.msg2" {
			continue
		}
		ctrl.TargetID = cid
		out, _ := json.Marshal(ctrl)
		_ = room.conn.WriteText(out)
	}
}
