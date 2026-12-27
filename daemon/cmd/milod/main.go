package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/relay"
	"milo.nexusai/daemon/internal/server"
	"milo.nexusai/daemon/internal/store"
)

func main() {
	os.Exit(run())
}

func readExistingPidAndPort(pidFile string) (int, int) {
	raw, err := os.ReadFile(pidFile)
	if err != nil {
		return 0, 0
	}
	lines := strings.Split(strings.TrimSpace(string(raw)), "\n")
	if len(lines) == 0 {
		return 0, 0
	}
	pid, err := strconv.Atoi(strings.TrimSpace(lines[0]))
	if err != nil {
		return 0, 0
	}
	port := 0
	if len(lines) > 1 {
		if p, pErr := strconv.Atoi(strings.TrimSpace(lines[1])); pErr == nil && p > 0 {
			port = p
		}
	}
	return pid, port
}

func readExistingPid(pidFile string) int {
	pid, _ := readExistingPidAndPort(pidFile)
	return pid
}

func isLiveMilodOnPort(port int) bool {
	if port <= 0 {
		return false
	}
	// Never route loopback health checks through HTTP_PROXY/ALL_PROXY on Linux/desktop hosts.
	cl := &http.Client{
		Timeout:   350 * time.Millisecond,
		Transport: &http.Transport{Proxy: nil},
	}
	resp, err := cl.Get(fmt.Sprintf("http://127.0.0.1:%d/v1/health", port))
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return false
	}
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	return strings.Contains(string(body), `"serverId"`)
}

func removeOwnedPidFile(pidFile string, myPID int) {
	if readExistingPid(pidFile) == myPID {
		_ = os.Remove(pidFile)
	}
}

// defaultRelayURL can be injected at build time via:
//   go build -ldflags "-X main.defaultRelayURL=wss://relay.example.com/v1/relay/host"
// so test/team builds automatically connect to a managed zero-knowledge Relay Hub out of the box.
var defaultRelayURL = ""

func parseRelayPath(relayAddr string) string {
	path := "/v1/relay/host"
	low := strings.ToLower(strings.TrimSpace(relayAddr))
	if strings.HasPrefix(low, "ws://") || strings.HasPrefix(low, "wss://") ||
		strings.HasPrefix(low, "http://") || strings.HasPrefix(low, "https://") {
		if parsed, err := url.Parse(relayAddr); err == nil && parsed.Path != "" && parsed.Path != "/" {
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
	return path
}

func newRelayOnlyHandler() http.Handler {
	hub := relay.NewHub()
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/relay/host", hub.HandleHostWS)
	mux.HandleFunc("/v1/relay/client", hub.HandleClientWS)
	mux.HandleFunc("/v1/health", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true,"mode":"relay-only","version":"2.35.22"}`))
	})
	return mux
}

func listenTCPDualStack(addr string) (net.Listener, error) {
	trimmed := strings.TrimSpace(addr)
	if h, port, err := net.SplitHostPort(trimmed); err == nil && h == "0.0.0.0" && port != "" {
		// Upgrade 0.0.0.0:<port> wildcard bind to dual-stack :<port> (IPV6_V6ONLY=0) so Tailscale IPv6
		// ([fd7a:115c:a1e0::/48]) and MagicDNS AAAA records on IPv6-first cellular networks connect directly.
		if ln, dualErr := net.Listen("tcp", ":"+port); dualErr == nil {
			return ln, nil
		}
	}
	return net.Listen("tcp", trimmed)
}

func runRelayOnly(addr string) int {
	ln, err := listenTCPDualStack(addr)
	if err != nil {
		log.Printf("relay-only listen %s failed: %v", addr, err)
		return 1
	}

	ctx, cancel := signal.NotifyContext(context.Background(), shutdownSignals()...)
	defer cancel()

	httpSrv := &http.Server{
		Handler:           newRelayOnlyHandler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
	}

	log.Printf("milod relay-only hub v2.35.22 listening on %s", ln.Addr().String())

	shutdownDone := make(chan struct{})
	go func() {
		defer close(shutdownDone)
		<-ctx.Done()
		shCtx, shCancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer shCancel()
		_ = httpSrv.Shutdown(shCtx)
	}()

	serveErr := httpSrv.Serve(ln)
	exitCode := 0
	if serveErr != nil && serveErr != http.ErrServerClosed {
		log.Printf("relay-only serve failed: %v", serveErr)
		exitCode = 1
		cancel()
	}
	<-shutdownDone
	return exitCode
}

func run() int {
	home, _ := os.UserHomeDir()
	defaultData := filepath.Join(home, ".milo")

	addr := flag.String("addr", "0.0.0.0:8787", "listen address host:port")
	dataDir := flag.String("data", defaultData, "state directory")
	relayTarget := flag.String("relay", "", "optional upstream relay host:port for NAT traversal")
	enableRelay := flag.Bool("enable-relay", true, "expose /v1/relay/{host,client} hub endpoints")
	relayOnly := flag.Bool("relay-only", false, "run minimal zero-knowledge E2EE relay hub only (no daemon/store/shell)")
	flag.Parse()

	if *relayOnly {
		return runRelayOnly(*addr)
	}

	if err := os.MkdirAll(*dataDir, 0o700); err != nil {
		log.Printf("failed to create state dir %s: %v", *dataDir, err)
		return 1
	}

	myPID := os.Getpid()
	pidFile := filepath.Join(*dataDir, "milod.pid")
	if existingPID, existingPort := readExistingPidAndPort(pidFile); existingPID > 0 && existingPID != myPID && isProcessAlive(existingPID) {
		if existingPort == 0 || isLiveMilodOnPort(existingPort) {
			log.Printf("another milod instance (pid=%d) is already active for state dir %s; refusing to clobber pidfile/state (pass a separate -data directory)", existingPID, *dataDir)
			return 1
		}
		_ = os.Remove(pidFile)
	}

	ln, err := listenTCPDualStack(*addr)
	if err != nil {
		log.Printf("listen %s failed: %v", *addr, err)
		return 1
	}
	actualPort := ln.Addr().(*net.TCPAddr).Port

	st, err := store.New(*dataDir, actualPort, *relayTarget)
	if err != nil {
		_ = ln.Close()
		log.Printf("failed to init store: %v", err)
		return 1
	}
	if strings.TrimSpace(*relayTarget) == "" {
		fallbackRelay := strings.TrimSpace(os.Getenv("MILO_DEFAULT_RELAY"))
		if fallbackRelay == "" {
			fallbackRelay = strings.TrimSpace(defaultRelayURL)
		}
		if fallbackRelay != "" {
			st.ApplyDefaultRelayURL(fallbackRelay)
		}
	}
	// Record actual listen address before starting discovery so loopback daemons skip Bonjour dns-sd & LAN UDP.
	st.SetListenAddr(ln.Addr().String())

	eng := orchestrator.New(st)
	var hub *relay.Hub
	if *enableRelay {
		hub = relay.NewHub()
	}
	srv := server.New(st, eng, hub)

	ctx, cancel := signal.NotifyContext(context.Background(), shutdownSignals()...)
	defer cancel()

	eng.Start(ctx)
	info := st.HostInfo()
	adv := discovery.StartAdvertiser(ctx, info)
	defer adv.Stop()

	effectiveRelay := strings.TrimSpace(*relayTarget)
	if effectiveRelay == "" {
		effectiveRelay = strings.TrimSpace(info.RelayURL)
	}
	if effectiveRelay != "" {
		srv.StartRelayClient(ctx, effectiveRelay, parseRelayPath(effectiveRelay))
	}
	defer srv.StopRelayClient()
	srv.AutoStartEmbeddedTailscaleAsync()

	if err := os.WriteFile(pidFile, []byte(fmt.Sprintf("%d\n%d\n", myPID, actualPort)), 0o600); err == nil {
		defer removeOwnedPidFile(pidFile, myPID)
	}

	httpSrv := &http.Server{
		Handler:           srv.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       120 * time.Second,
	}

	// Start sub-ms owner-only Unix Domain Socket bus (~/.milo/orch.sock) for local MCP orchestrator RPCs.
	var udsSrv *http.Server
	var udsPath string
	sockCand := filepath.Join(*dataDir, "orch.sock")
	_ = os.Remove(sockCand)
	if uln, uErr := net.Listen("unix", sockCand); uErr == nil {
		_ = os.Chmod(sockCand, 0o600)
		udsPath = sockCand
		eng.SetOrchSocketPath(udsPath)
		udsSrv = &http.Server{
			Handler:           srv.OrchestratorUDSHandler(),
			ReadHeaderTimeout: 10 * time.Second,
		}
		go func() {
			_ = udsSrv.Serve(uln)
		}()
		defer func() {
			_ = os.Remove(udsPath)
		}()
	}

	log.Printf("milod v%s listening on %s (serverId=%s endpoints=%v)",
		info.Version, ln.Addr().String(), info.ServerID, info.Endpoints)

	shutdownDone := make(chan struct{})
	go func() {
		defer close(shutdownDone)
		<-ctx.Done()
		shCtx, shCancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer shCancel()
		if udsSrv != nil {
			_ = udsSrv.Shutdown(shCtx)
		}
		_ = httpSrv.Shutdown(shCtx)
	}()

	serveErr := httpSrv.Serve(ln)
	exitCode := 0
	if serveErr != nil && serveErr != http.ErrServerClosed {
		log.Printf("serve failed: %v", serveErr)
		exitCode = 1
		cancel()
	}
	// Wait for graceful httpSrv.Shutdown to drain in-flight requests before tearing down state.
	<-shutdownDone

	if srv.Tunnel != nil {
		srv.Tunnel.Stop()
	}
	if srv.EmbeddedTS != nil {
		srv.StopEmbeddedTailscale(false)
	}
	srv.StopRelayClient()
	eng.Stop()
	st.Close()
	return exitCode
}
