package relay

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/ws"
)

func TestHubConcurrentClientsAndRouting(t *testing.T) {
	hub := NewHub()
	hub.PinHostToken("srv_r1", "ht_secret_1")
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/relay/host", hub.HandleHostWS)
	mux.HandleFunc("/v1/relay/client", hub.HandleClientWS)
	hs := httptest.NewServer(mux)
	defer hs.Close()

	addr := strings.TrimPrefix(hs.URL, "http://")
	hostConn, err := ws.Dial(addr, "/v1/relay/host?serverId=srv_r1&hostToken=ht_secret_1&pubKey=pk1", nil, 3*time.Second)
	if err != nil {
		t.Fatalf("host dial: %v", err)
	}
	defer hostConn.Close()

	// Host echoes any incoming relay packet back to its TargetID.
	go func() {
		for {
			_, raw, rErr := hostConn.ReadMessage()
			if rErr != nil {
				return
			}
			var ctrl RelayControl
			if json.Unmarshal(raw, &ctrl) == nil && ctrl.TargetID != "" && (ctrl.Type == "relay.msg" || ctrl.Type == "relay.msg2") {
				ctrl.Payload = "echo:" + ctrl.Payload
				out, _ := json.Marshal(ctrl)
				_ = hostConn.WriteText(out)
			}
		}
	}()

	const clients = 8
	var wg sync.WaitGroup
	errs := make(chan error, clients)
	for i := 0; i < clients; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			c, cErr := ws.Dial(addr, "/v1/relay/client?serverId=srv_r1", nil, 3*time.Second)
			if cErr != nil {
				errs <- cErr
				return
			}
			defer c.Close()

			_, readyRaw, rErr := c.ReadMessage()
			if rErr != nil {
				errs <- rErr
				return
			}
			var ready RelayControl
			if err := json.Unmarshal(readyRaw, &ready); err != nil || ready.Type != "relay.ready" || ready.ServerID != "srv_r1" || ready.PubKey != "pk1" {
				errs <- fmt.Errorf("unexpected ready frame: %s (err=%v)", string(readyRaw), err)
				return
			}

			// Spoofed control frame from client must be silently ignored by Hub.
			spoof, _ := json.Marshal(RelayControl{Type: "relay.peer_disconnected", TargetID: ready.TargetID})
			if wErr := c.WriteText(spoof); wErr != nil {
				errs <- wErr
				return
			}

			msg, _ := json.Marshal(RelayControl{Type: "relay.msg2", Payload: "ping"})
			if wErr := c.WriteText(msg); wErr != nil {
				errs <- wErr
				return
			}
			_, echoRaw, eErr := c.ReadMessage()
			if eErr != nil {
				errs <- eErr
				return
			}
			var echoed RelayControl
			if err := json.Unmarshal(echoRaw, &echoed); err != nil || echoed.Payload != "echo:ping" {
				errs <- fmt.Errorf("unexpected echoed frame: %s (err=%v)", string(echoRaw), err)
				return
			}
		}(i)
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		if err != nil {
			t.Fatalf("relay error: %v", err)
		}
	}
}

func TestHubClientKeepalivePingSurvivesIdleReadTimeout(t *testing.T) {
	orig := clientPingInterval
	clientPingInterval = 40 * time.Millisecond
	t.Cleanup(func() { clientPingInterval = orig })

	hub := NewHub()
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/relay/host", hub.HandleHostWS)
	mux.HandleFunc("/v1/relay/client", hub.HandleClientWS)
	hs := httptest.NewServer(mux)
	defer hs.Close()

	addr := strings.TrimPrefix(hs.URL, "http://")
	hostConn, err := ws.Dial(addr, "/v1/relay/host?serverId=srv_ka&hostToken=ht_ka&pubKey=pk_ka", nil, 3*time.Second)
	if err != nil {
		t.Fatalf("host dial: %v", err)
	}
	defer hostConn.Close()

	c, err := ws.Dial(addr, "/v1/relay/client?serverId=srv_ka", nil, 3*time.Second)
	if err != nil {
		t.Fatalf("client dial: %v", err)
	}
	defer c.Close()

	// Consume initial relay.ready
	if _, _, err := c.ReadMessage(); err != nil {
		t.Fatalf("read ready: %v", err)
	}

	// Set a short read timeout (120ms) on client; because Hub pings every 40ms,
	// ReadMessage must stay alive for >260ms until the host sends a text frame.
	c.SetReadTimeout(120 * time.Millisecond)
	done := make(chan error, 1)
	go func() {
		_, raw, rErr := c.ReadMessage()
		if rErr != nil {
			done <- rErr
			return
		}
		if !strings.Contains(string(raw), "after-idle") {
			done <- fmt.Errorf("unexpected payload: %s", string(raw))
			return
		}
		done <- nil
	}()

	time.Sleep(260 * time.Millisecond)
	wake, _ := json.Marshal(RelayControl{Type: "relay.wake", Payload: "after-idle"})
	if err := hostConn.WriteText(wake); err != nil {
		t.Fatalf("host wake write: %v", err)
	}

	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("expected idle relay client to survive via Hub keepalive pings, got: %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for post-idle relay message")
	}
}
