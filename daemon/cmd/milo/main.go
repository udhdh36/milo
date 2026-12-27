package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/ws"
)

var cliHTTPClient = &http.Client{Timeout: 15 * time.Second}

type cliWSConn struct {
	conn    *ws.Conn
	e2eeV2  bool
	c2sKey  [32]byte
	s2cKey  [32]byte
	sendSeq atomic.Uint64
	recvWin crypto.ReplayWindow
}

func resolveCLIDataDir(dataDir string) string {
	dir := strings.TrimSpace(dataDir)
	if dir == "" {
		dir = strings.TrimSpace(os.Getenv("MILO_DATA_DIR"))
	}
	if dir == "" {
		if home, err := os.UserHomeDir(); err == nil && home != "" {
			dir = filepath.Join(home, ".milo")
		}
	}
	return dir
}

func normalizeKnownHostKey(wsAddr string) string {
	trimmed := strings.ToLower(strings.TrimSpace(wsAddr))
	trimmed = strings.TrimPrefix(trimmed, "wss://")
	trimmed = strings.TrimPrefix(trimmed, "ws://")
	trimmed = strings.TrimPrefix(trimmed, "https://")
	trimmed = strings.TrimPrefix(trimmed, "http://")
	return strings.TrimRight(trimmed, "/")
}

func verifyOrPinCLIKnownHost(dataDir, wsAddr, gotHostPubKey, explicitExpectedPubKey string) error {
	got := strings.TrimSpace(gotHostPubKey)
	if got == "" {
		return fmt.Errorf("missing hostPubKey from remote daemon")
	}
	exp := strings.TrimSpace(explicitExpectedPubKey)
	if exp != "" {
		if !crypto.ConstantTimeEqual(got, exp) {
			return fmt.Errorf("remote hostPubKey mismatch: expected %q, got %q", exp, got)
		}
	}
	hostKey := normalizeKnownHostKey(wsAddr)
	dir := resolveCLIDataDir(dataDir)
	if hostKey == "" || dir == "" {
		return nil
	}
	khPath := filepath.Join(dir, "cli_known_hosts.json")
	known := map[string]string{}
	if raw, err := os.ReadFile(khPath); err == nil {
		_ = json.Unmarshal(raw, &known)
	}
	if pinned, ok := known[hostKey]; ok && strings.TrimSpace(pinned) != "" && exp == "" {
		if !crypto.ConstantTimeEqual(got, strings.TrimSpace(pinned)) {
			return fmt.Errorf("remote hostPubKey for %s changed from pinned key in %s (pass -host-pubkey to re-pin if intentional)", hostKey, khPath)
		}
		return nil
	}
	known[hostKey] = got
	if err := os.MkdirAll(dir, 0o700); err == nil {
		if b, mErr := json.MarshalIndent(known, "", "  "); mErr == nil {
			_ = os.WriteFile(khPath, b, 0o600)
		}
	}
	return nil
}

func dialCLISession(wsAddr, wsPath string, loopback bool, bearerTok, expectedHostPubKey, dataDir string) (*cliWSConn, error) {
	dialPath := wsPath
	headers := map[string]string{}
	if loopback {
		if bearerTok != "" {
			headers["Authorization"] = "Bearer " + bearerTok
		}
	} else {
		if strings.Contains(dialPath, "?") {
			dialPath += "&e2ee=1"
		} else {
			dialPath += "?e2ee=1"
		}
		// On wss:// (TLS), Bearer header is already encrypted; on ws://, authenticate inside nk-v2 via pair.auth!
		if strings.HasPrefix(strings.ToLower(wsAddr), "wss://") && bearerTok != "" {
			headers["Authorization"] = "Bearer " + bearerTok
		}
	}
	conn, err := ws.Dial(wsAddr, dialPath, headers, 10*time.Second)
	if err != nil {
		return nil, err
	}
	cs := &cliWSConn{conn: conn}
	if !loopback {
		priv, pub, kErr := crypto.GenerateX25519KeyPair()
		if kErr != nil {
			_ = conn.Close()
			return nil, kErr
		}
		cNonce, nErr := crypto.GenerateRandomNonceB64(32)
		if nErr != nil || strings.TrimSpace(cNonce) == "" {
			_ = conn.Close()
			return nil, fmt.Errorf("failed to generate clientNonce")
		}
		upgParams, _ := json.Marshal(map[string]any{
			"clientPubKey": pub,
			"protocol":     "nk-v2",
			"clientNonce":  cNonce,
		})
		upgBytes, _ := json.Marshal(proto.RpcEnvelope{ID: "cli_upg", Method: "e2ee.upgrade", Params: upgParams})
		if wErr := conn.WriteText(upgBytes); wErr != nil {
			_ = conn.Close()
			return nil, wErr
		}
		var upgEnv proto.RpcEnvelope
		for {
			_, raw, rErr := conn.ReadMessage()
			if rErr != nil {
				_ = conn.Close()
				return nil, fmt.Errorf("e2ee.upgrade read failed: %w", rErr)
			}
			if json.Unmarshal(raw, &upgEnv) == nil && upgEnv.ID == "cli_upg" {
				break
			}
		}
		if upgEnv.OK == nil || !*upgEnv.OK {
			_ = conn.Close()
			return nil, fmt.Errorf("e2ee.upgrade rejected: %s", upgEnv.Error)
		}
		var upgRes struct {
			HostPubKey  string `json:"hostPubKey"`
			ServerID    string `json:"serverId"`
			ServerNonce string `json:"serverNonce"`
		}
		if json.Unmarshal(upgEnv.Result, &upgRes) != nil || strings.TrimSpace(upgRes.HostPubKey) == "" || strings.TrimSpace(upgRes.ServerNonce) == "" {
			_ = conn.Close()
			return nil, fmt.Errorf("invalid e2ee.upgrade response (missing hostPubKey or serverNonce)")
		}
		if vErr := verifyOrPinCLIKnownHost(dataDir, wsAddr, upgRes.HostPubKey, expectedHostPubKey); vErr != nil {
			_ = conn.Close()
			return nil, vErr
		}
		c2s, s2c, _, dErr := crypto.DeriveDirectionalSessionWithNonces(priv, upgRes.HostPubKey, upgRes.ServerID, cNonce, upgRes.ServerNonce)
		if dErr != nil {
			_ = conn.Close()
			return nil, dErr
		}
		cs.e2eeV2 = true
		cs.c2sKey = c2s
		cs.s2cKey = s2c
		if !strings.HasPrefix(strings.ToLower(wsAddr), "wss://") && bearerTok != "" {
			authEnv, aErr := cs.callRPC("cli_pair_auth", "pair.auth", map[string]string{"deviceToken": bearerTok})
			if aErr != nil {
				_ = conn.Close()
				return nil, aErr
			}
			_ = authEnv
		}
	}
	return cs, nil
}

func (cs *cliWSConn) Close() error {
	return cs.conn.Close()
}

func (cs *cliWSConn) WriteEnvelope(env proto.RpcEnvelope) error {
	plain, err := json.Marshal(env)
	if err != nil {
		return err
	}
	if !cs.e2eeV2 {
		return cs.conn.WriteText(plain)
	}
	seq := cs.sendSeq.Add(1)
	sealed, sErr := crypto.SealCounterFrameAppend(nil, cs.c2sKey[:], crypto.DirClientToServer, seq, plain)
	if sErr != nil {
		return sErr
	}
	box, _ := json.Marshal(map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(sealed)})
	return cs.conn.WriteText(box)
}

func (cs *cliWSConn) ReadEnvelope() (proto.RpcEnvelope, error) {
	for {
		op, raw, err := cs.conn.ReadMessage()
		if err != nil {
			return proto.RpcEnvelope{}, err
		}
		if cs.e2eeV2 {
			if op == ws.OpBinary {
				plain, oErr := crypto.OpenCounterFrame(cs.s2cKey[:], crypto.DirServerToClient, &cs.recvWin, raw)
				if oErr != nil {
					return proto.RpcEnvelope{}, oErr
				}
				raw = plain
			} else {
				var box struct {
					E2EE2 string `json:"e2ee2"`
				}
				if json.Unmarshal(raw, &box) != nil || box.E2EE2 == "" {
					continue
				}
				pkt, dErr := base64.StdEncoding.DecodeString(box.E2EE2)
				if dErr != nil {
					return proto.RpcEnvelope{}, dErr
				}
				plain, oErr := crypto.OpenCounterFrame(cs.s2cKey[:], crypto.DirServerToClient, &cs.recvWin, pkt)
				if oErr != nil {
					return proto.RpcEnvelope{}, oErr
				}
				raw = plain
			}
		}
		var env proto.RpcEnvelope
		if json.Unmarshal(raw, &env) == nil {
			return env, nil
		}
	}
}

func (cs *cliWSConn) callRPC(id, method string, params any) (proto.RpcEnvelope, error) {
	pBytes, _ := json.Marshal(params)
	if wErr := cs.WriteEnvelope(proto.RpcEnvelope{ID: id, Method: method, Params: pBytes}); wErr != nil {
		return proto.RpcEnvelope{}, fmt.Errorf("rpc write failed (%s): %w", method, wErr)
	}
	for {
		re, rErr := cs.ReadEnvelope()
		if rErr != nil {
			return proto.RpcEnvelope{}, fmt.Errorf("rpc read failed (%s): %w", method, rErr)
		}
		if re.ID == id {
			if (re.OK != nil && !*re.OK) || re.Error != "" {
				errText := re.Error
				if errText == "" {
					errText = "rpc returned ok=false"
				}
				return re, fmt.Errorf("rpc %s failed: %s", method, errText)
			}
			return re, nil
		}
	}
}

func resolveHostEndpoints(rawHost string) (httpBase string, wsAddr string, wsPath string, port int) {
	trimmed := strings.TrimSpace(rawHost)
	if trimmed == "" {
		trimmed = "127.0.0.1:8787"
	}
	trimmed = strings.TrimRight(trimmed, "/")
	wsPath = "/ws"
	port = 8787

	switch {
	case strings.HasPrefix(trimmed, "https://"), strings.HasPrefix(trimmed, "http://"),
		strings.HasPrefix(trimmed, "wss://"), strings.HasPrefix(trimmed, "ws://"):
		u, err := url.Parse(trimmed)
		if err == nil && u.Host != "" {
			isTLS := u.Scheme == "https" || u.Scheme == "wss"
			basePath := strings.TrimRight(u.Path, "/")
			if strings.HasSuffix(basePath, "/ws") {
				wsPath = basePath
				basePath = strings.TrimSuffix(basePath, "/ws")
			} else if basePath != "" {
				wsPath = basePath + "/ws"
			}
			if isTLS {
				httpBase = "https://" + u.Host + basePath
				wsAddr = "wss://" + u.Host
			} else {
				httpBase = "http://" + u.Host + basePath
				wsAddr = "ws://" + u.Host
			}
			if pStr := u.Port(); pStr != "" {
				if p, pErr := strconv.Atoi(pStr); pErr == nil && p > 0 {
					port = p
				}
			} else if isTLS {
				port = 443
			} else {
				port = 80
			}
			return httpBase, wsAddr, wsPath, port
		}
	}

	httpBase = "http://" + trimmed
	wsAddr = trimmed
	if _, portStr, err := net.SplitHostPort(trimmed); err == nil {
		if p, pErr := strconv.Atoi(portStr); pErr == nil && p > 0 {
			port = p
		}
	}
	return httpBase, wsAddr, wsPath, port
}

func doHTTPRequest(method, targetURL string, body io.Reader, headers map[string]string) ([]byte, int, error) {
	req, err := http.NewRequest(method, targetURL, body)
	if err != nil {
		return nil, 0, err
	}
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := cliHTTPClient.Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	b, rErr := io.ReadAll(resp.Body)
	if rErr != nil {
		return nil, resp.StatusCode, rErr
	}
	return b, resp.StatusCode, nil
}

func isLoopbackURL(raw string) bool {
	u, err := url.Parse(raw)
	if err != nil {
		return false
	}
	h := strings.ToLower(strings.Trim(u.Hostname(), "[]"))
	if h == "localhost" {
		return true
	}
	ip := net.ParseIP(h)
	return ip != nil && ip.IsLoopback()
}

func loadLocalAuthToken(dataDir string) string {
	dir := resolveCLIDataDir(dataDir)
	if dir == "" {
		return ""
	}
	raw, err := os.ReadFile(filepath.Join(dir, "local_auth_token"))
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(raw))
}

func main() {
	host := flag.String("host", "127.0.0.1:8787", "milod host:port or http(s)/ws(s) URL")
	token := flag.String("token", os.Getenv("MILO_TOKEN"), "paired device bearer token")
	hostPubKey := flag.String("host-pubkey", os.Getenv("MILO_HOST_PUBKEY"), "expected remote daemon X25519 hostPubKey (pins/verifies remote E2EE identity)")
	dataDir := flag.String("data", "", "milod state directory for local_auth_token (defaults to ~/.milo)")
	flag.Usage = func() {
		printUsage()
		fmt.Fprintln(os.Stderr, "\nFlags:")
		flag.PrintDefaults()
	}
	flag.Parse()

	args := flag.Args()
	if len(args) == 0 {
		printUsage()
		return
	}

	httpBase, wsAddr, wsPath, hostPort := resolveHostEndpoints(*host)
	headers := map[string]string{}
	effectiveTok := strings.TrimSpace(*token)
	if effectiveTok == "" && isLoopbackURL(httpBase) {
		effectiveTok = loadLocalAuthToken(*dataDir)
	}
	if effectiveTok != "" {
		headers["Authorization"] = "Bearer " + effectiveTok
	}

	switch args[0] {
	case "help", "-h", "--help":
		printUsage()
		return

	case "mcp-orchestrator":
		runMCPOrchestratorCommand(*host, *token, *dataDir)
		return

	case "status":
		b, status, err := doHTTPRequest(http.MethodGet, httpBase+"/v1/health", nil, headers)
		if err != nil {
			fmt.Fprintf(os.Stderr, "milod unreachable at %s: %v\n", httpBase, err)
			os.Exit(1)
		}
		if status >= 400 {
			fmt.Fprintf(os.Stderr, "status failed (HTTP %d): %s\n", status, strings.TrimSpace(string(b)))
			os.Exit(1)
		}
		fmt.Println(strings.TrimSpace(string(b)))

	case "qr":
		renderPairQRCommand(httpBase, headers, len(args) > 1 && args[1] == "--rotate")

	case "pair":
		if len(args) >= 2 && args[1] == "--exchange" {
			offerTok := ""
			if len(args) >= 3 {
				offerTok = args[2]
			}
			if !isLoopbackURL(httpBase) && strings.HasPrefix(strings.ToLower(httpBase), "http://") {
				cs, dErr := dialCLISession(wsAddr, wsPath, false, "", *hostPubKey, *dataDir)
				if dErr != nil {
					fmt.Fprintf(os.Stderr, "exchange ws error: %v\n", dErr)
					os.Exit(1)
				}
				defer cs.Close()
				re, cErr := cs.callRPC("cli_pair_ex", "pair.exchange", map[string]string{
					"offerToken": offerTok,
					"deviceName": "milo-cli",
					"platform":   "CLI",
				})
				if cErr != nil && len(re.Result) == 0 {
					fmt.Fprintf(os.Stderr, "exchange rejected: %v\n", cErr)
					os.Exit(1)
				}
				out := strings.TrimSpace(string(re.Result))
				if out != "" {
					fmt.Println(out)
				}
				var parsed struct {
					OK              bool `json:"ok"`
					PendingApproval bool `json:"pendingApproval"`
				}
				if json.Unmarshal(re.Result, &parsed) == nil && !parsed.OK && !parsed.PendingApproval {
					os.Exit(1)
				}
				return
			}
			body, _ := json.Marshal(map[string]string{
				"offerToken": offerTok,
				"deviceName": "milo-cli",
			})
			exHeaders := map[string]string{"Content-Type": "application/json"}
			for k, v := range headers {
				exHeaders[k] = v
			}
			b, status, err := doHTTPRequest(http.MethodPost, httpBase+"/v1/pair/exchange", bytes.NewReader(body), exHeaders)
			if err != nil {
				fmt.Fprintf(os.Stderr, "exchange error: %v\n", err)
				os.Exit(1)
			}
			if status >= 400 {
				fmt.Fprintf(os.Stderr, "exchange rejected (HTTP %d): %s\n", status, strings.TrimSpace(string(b)))
				os.Exit(1)
			}
			fmt.Println(strings.TrimSpace(string(b)))
			var parsed struct {
				OK              bool   `json:"ok"`
				PendingApproval bool   `json:"pendingApproval"`
				HostPubKey      string `json:"hostPubKey"`
			}
			if json.Unmarshal(b, &parsed) == nil {
				if !isLoopbackURL(httpBase) && strings.TrimSpace(parsed.HostPubKey) != "" {
					if vErr := verifyOrPinCLIKnownHost(*dataDir, wsAddr, parsed.HostPubKey, *hostPubKey); vErr != nil {
						fmt.Fprintf(os.Stderr, "hostPubKey verification failed: %v\n", vErr)
						os.Exit(1)
					}
				}
				if !parsed.OK && !parsed.PendingApproval {
					os.Exit(1)
				}
			}
			return
		}
		hasQR := false
		rotate := false
		for _, a := range args[1:] {
			switch a {
			case "--qr":
				hasQR = true
			case "--rotate":
				rotate = true
			}
		}
		if hasQR {
			renderPairQRCommand(httpBase, headers, rotate)
			return
		}
		method := http.MethodGet
		if rotate {
			method = http.MethodPost
		}
		b, status, err := doHTTPRequest(method, httpBase+"/v1/pair/offer", nil, headers)
		if err != nil {
			fmt.Fprintf(os.Stderr, "error: %v\n", err)
			os.Exit(1)
		}
		if status >= 400 {
			fmt.Fprintf(os.Stderr, "pair request failed (HTTP %d): %s\n", status, strings.TrimSpace(string(b)))
			os.Exit(1)
		}
		fmt.Println(strings.TrimSpace(string(b)))

	case "discover":
		hosts := discovery.ProbeLAN(hostPort, 700*time.Millisecond)
		if hosts == nil {
			hosts = []discovery.ProbeResponse{}
		}
		b, _ := json.MarshalIndent(hosts, "", "  ")
		fmt.Println(string(b))

	case "sessions", "projects", "schedules", "bots", "hosts", "bench", "scripts", "worktrees", "exec", "device", "tunnel":
		cs, err := dialCLISession(wsAddr, wsPath, isLoopbackURL(httpBase), effectiveTok, *hostPubKey, *dataDir)
		if err != nil {
			fmt.Fprintf(os.Stderr, "ws connect failed: %v\n", err)
			os.Exit(1)
		}
		defer cs.Close()

		callRPC := func(id, method string, params any) proto.RpcEnvelope {
			re, cErr := cs.callRPC(id, method, params)
			if cErr != nil {
				fmt.Fprintln(os.Stderr, cErr.Error())
				if len(re.Result) > 0 && string(re.Result) != "null" {
					fmt.Fprintln(os.Stderr, string(re.Result))
				}
				os.Exit(1)
			}
			return re
		}

		switch args[0] {
		case "sessions":
			re := callRPC("cli_hello", "hello", map[string]any{})
			if re.Snapshot != nil {
				for _, s := range re.Snapshot.Sessions {
					fmt.Printf("%-20s  %-22s  running=%-5v  %s (%d msgs)\n", s.ID, s.ModelName, s.IsRunning, s.Title, len(s.Messages))
				}
			}
		case "projects":
			re := callRPC("cli_hello", "hello", map[string]any{})
			if re.Snapshot != nil {
				for _, p := range re.Snapshot.Projects {
					fmt.Printf("%-18s  %-16s  branch=%-12s  %s\n", p.ID, p.Name, p.Branch, p.WorkspacePath)
				}
			}
		case "schedules":
			re := callRPC("cli_hello", "hello", map[string]any{})
			if re.Snapshot != nil {
				for _, t := range re.Snapshot.ScheduledTasks {
					fmt.Printf("%-18s  enabled=%-5v  %-10s  %s (%s)\n", t.ID, t.IsEnabled, t.Cadence, t.Title, t.TimeLabel)
				}
			}
		case "bots":
			re := callRPC("cli_hello", "hello", map[string]any{})
			if re.Snapshot != nil {
				for _, b := range re.Snapshot.Bots {
					fmt.Printf("%-16s  %-10s  %-8s  %-18s  %s\n", b.ID, b.Handle, b.RunState, b.Model, b.Name)
				}
			}
		case "hosts":
			re := callRPC("cli_hello", "hello", map[string]any{})
			if re.Snapshot != nil {
				for _, h := range re.Snapshot.ConnectedHosts {
					fmt.Printf("%-20s  %-14s  %-8s  current=%v  %s\n", h.ID, h.Name, h.StatusLabel, h.IsCurrent, h.Endpoint)
				}
			}
		case "bench":
			re := callRPC("cli_bench", "bench.run", map[string]any{})
			fmt.Println(string(re.Result))
		case "scripts":
			params := map[string]any{}
			if len(args) > 1 {
				params["workdir"] = args[1]
			}
			re := callRPC("cli_scripts", "workspace.scripts.list", params)
			res := strings.TrimSpace(string(re.Result))
			if res == "" || res == "null" {
				res = "[]"
			}
			fmt.Println(res)
		case "worktrees":
			params := map[string]any{}
			if len(args) > 1 {
				params["workdir"] = args[1]
			}
			re := callRPC("cli_wt", "git.status", params)
			fmt.Println(string(re.Result))
		case "exec":
			if len(args) < 2 {
				fmt.Fprintln(os.Stderr, "usage: milo exec <command...>")
				os.Exit(1)
			}
			cmdStr := strings.Join(args[1:], " ")
			re := callRPC("cli_exec", "terminal.exec", map[string]any{"command": cmdStr})
			fmt.Println(string(re.Result))
		case "device":
			sub := "ls"
			if len(args) > 1 {
				sub = args[1]
			}
			switch sub {
			case "approve":
				if len(args) < 3 {
					fmt.Fprintln(os.Stderr, "usage: milo device approve <deviceId|approvalCode>")
					os.Exit(1)
				}
				re := callRPC("cli_dev_app", "device.approve", map[string]any{"deviceIdOrCode": args[2]})
				fmt.Println(string(re.Result))
			case "revoke":
				if len(args) < 3 {
					fmt.Fprintln(os.Stderr, "usage: milo device revoke <deviceId>")
					os.Exit(1)
				}
				re := callRPC("cli_dev_rev", "device.revoke", map[string]any{"deviceId": args[2]})
				fmt.Println(string(re.Result))
			case "policy":
				if len(args) < 3 {
					fmt.Fprintln(os.Stderr, "usage: milo device policy <on|off>")
					os.Exit(1)
				}
				req := strings.EqualFold(args[2], "on") || strings.EqualFold(args[2], "true")
				re := callRPC("cli_dev_pol", "device.setApprovalPolicy", map[string]any{"require": req})
				fmt.Println(string(re.Result))
			case "ls", "list":
				re := callRPC("cli_dev_ls", "device.list", map[string]any{})
				fmt.Println(string(re.Result))
			default:
				fmt.Fprintf(os.Stderr, "unknown device subcommand: %s\n", sub)
				os.Exit(1)
			}
		case "tunnel":
			sub := "status"
			if len(args) > 1 {
				sub = args[1]
			}
			switch sub {
			case "start":
				re := callRPC("cli_tun_start", "tunnel.start", map[string]any{})
				fmt.Println(string(re.Result))
			case "stop":
				re := callRPC("cli_tun_stop", "tunnel.stop", map[string]any{})
				fmt.Println(string(re.Result))
			case "url":
				if len(args) < 3 {
					fmt.Fprintln(os.Stderr, "usage: milo tunnel url <wss://...>")
					os.Exit(1)
				}
				re := callRPC("cli_tun_cfg", "tunnel.configure", map[string]any{"tunnelUrl": args[2]})
				fmt.Println(string(re.Result))
			case "status":
				re := callRPC("cli_tun_st", "tunnel.status", map[string]any{})
				fmt.Println(string(re.Result))
			default:
				fmt.Fprintf(os.Stderr, "unknown tunnel subcommand: %s\n", sub)
				os.Exit(1)
			}
		}

	case "send":
		if len(args) < 3 {
			fmt.Fprintln(os.Stderr, "usage: milo send <sessionId> <prompt...>")
			os.Exit(1)
		}
		sid := args[1]
		prompt := strings.Join(args[2:], " ")
		cs, err := dialCLISession(wsAddr, wsPath, isLoopbackURL(httpBase), effectiveTok, *hostPubKey, *dataDir)
		if err != nil {
			fmt.Fprintf(os.Stderr, "ws connect failed: %v\n", err)
			os.Exit(1)
		}
		defer cs.Close()

		// Subscribe before dispatching chat.send so early chunks on remote/E2EE sessions are never missed.
		_, _ = cs.callRPC("cli_send_hello", "hello", map[string]any{"compactSnapshot": true})

		params, _ := json.Marshal(map[string]any{"sessionId": sid, "text": prompt})
		if wErr := cs.WriteEnvelope(proto.RpcEnvelope{ID: "cli_send", Method: "chat.send", Params: params}); wErr != nil {
			fmt.Fprintf(os.Stderr, "send write failed: %v\n", wErr)
			os.Exit(1)
		}

		sawDelta := false
		handleDelta := func(d *proto.DeltaPatch) bool {
			if d == nil {
				return false
			}
			if d.Kind == "messageChunk" && d.SessionID == sid {
				if d.TextAppend != "" {
					sawDelta = true
					fmt.Print(d.TextAppend)
				}
			} else if d.Kind == "sessionUpsert" && d.Session != nil && d.Session.ID == sid && !d.Session.IsRunning {
				if !sawDelta && len(d.Session.Messages) > 0 {
					last := d.Session.Messages[len(d.Session.Messages)-1]
					if !last.IsUser && strings.TrimSpace(last.Text) != "" {
						fmt.Print(last.Text)
					}
				}
				fmt.Println()
				return true
			}
			return false
		}

		for {
			ev, err := cs.ReadEnvelope()
			if err != nil {
				fmt.Fprintf(os.Stderr, "ws stream closed before completion: %v\n", err)
				os.Exit(1)
			}
			if ev.ID == "cli_send" && ev.Type == proto.EventRpcResult {
				if (ev.OK != nil && !*ev.OK) || ev.Error != "" {
					errText := ev.Error
					if errText == "" {
						errText = "chat.send failed"
					}
					fmt.Fprintf(os.Stderr, "chat.send error: %s\n", errText)
					os.Exit(1)
				}
				var sendRes struct {
					SessionID string `json:"sessionId"`
				}
				if json.Unmarshal(ev.Result, &sendRes) == nil && strings.TrimSpace(sendRes.SessionID) != "" {
					sid = strings.TrimSpace(sendRes.SessionID)
				}
				continue
			}
			if ev.Type == proto.EventSyncDelta && ev.Delta != nil {
				if handleDelta(ev.Delta) {
					break
				}
			} else if ev.Type == proto.EventSyncBatch && len(ev.Deltas) > 0 {
				done := false
				for i := range ev.Deltas {
					if handleDelta(&ev.Deltas[i]) {
						done = true
						break
					}
				}
				if done {
					break
				}
			}
		}

	default:
		fmt.Fprintf(os.Stderr, "unknown command: %s\n\n", args[0])
		printUsage()
		os.Exit(1)
	}
}

func renderPairQRCommand(httpBase string, headers map[string]string, rotate bool) {
	method := http.MethodGet
	if rotate {
		method = http.MethodPost
	}
	b, status, err := doHTTPRequest(method, httpBase+"/v1/pair/offer", nil, headers)
	if err != nil {
		fmt.Fprintf(os.Stderr, "error: %v\n", err)
		os.Exit(1)
	}
	if status >= 400 {
		fmt.Fprintf(os.Stderr, "offer request failed (HTTP %d): %s\n", status, strings.TrimSpace(string(b)))
		os.Exit(1)
	}
	var doc struct {
		OK                 bool     `json:"ok"`
		OfferURI           string   `json:"offerUri"`
		ServerID           string   `json:"serverId"`
		Endpoints          []string `json:"endpoints"`
		TailscaleEndpoints []string `json:"tailscaleEndpoints"`
		TunnelURL          string   `json:"tunnelUrl"`
		RelayURL           string   `json:"relayUrl"`
		Error              string   `json:"error"`
	}
	if err := json.Unmarshal(b, &doc); err != nil {
		fmt.Fprintf(os.Stderr, "decode offer error: %v\n", err)
		os.Exit(1)
	}
	if !doc.OK || doc.OfferURI == "" {
		fmt.Fprintf(os.Stderr, "offer rejected: %s\n", doc.Error)
		os.Exit(1)
	}
	if qr, qErr := crypto.RenderTerminalQR(doc.OfferURI); qErr == nil {
		fmt.Print(qr)
	} else {
		fmt.Fprintf(os.Stderr, "warning: failed to render terminal QR (offer len=%d): %v\n", len(doc.OfferURI), qErr)
	}
	fmt.Printf("\nMilo Pairing Offer (%s)\n", doc.ServerID)
	fmt.Printf("  Offer URI : %s\n", doc.OfferURI)
	if len(doc.Endpoints) > 0 {
		fmt.Printf("  LAN       : %s\n", strings.Join(doc.Endpoints, ", "))
	}
	if len(doc.TailscaleEndpoints) > 0 {
		fmt.Printf("  Tailscale : %s\n", strings.Join(doc.TailscaleEndpoints, ", "))
	}
	if doc.TunnelURL != "" {
		fmt.Printf("  Tunnel    : %s\n", doc.TunnelURL)
	}
	if doc.RelayURL != "" {
		fmt.Printf("  Relay     : %s\n", doc.RelayURL)
	}
}

func printUsage() {
	fmt.Println("Milo CLI — Production Host Orchestration (v2.35.22)")
	fmt.Println("Usage: milo [-host <host:port|url>] [-token <bearer>] <command> [args...]")
	fmt.Println("  milo status                             Show live milod status & endpoints")
	fmt.Println("  milo qr [--rotate]                      Display terminal QR code + #offer= link")
	fmt.Println("  milo pair [--qr|--offer|--rotate|--exchange <code>]")
	fmt.Println("  milo device [ls|approve|revoke|policy]  Manage paired mobile devices & approval")
	fmt.Println("  milo tunnel [status|start|stop|url]     Manage T3-style Cloudflare/custom tunnel")
	fmt.Println("  milo discover                           Discover LAN/local milod hosts via UDP")
	fmt.Println("  milo projects                           List workspace projects")
	fmt.Println("  milo sessions                           List workspace sessions")
	fmt.Println("  milo schedules                          List scheduled tasks")
	fmt.Println("  milo bots                               List AI coworkers")
	fmt.Println("  milo hosts                              List paired host nodes")
	fmt.Println("  milo scripts [dir]                      List & inspect workspace scripts")
	fmt.Println("  milo worktrees [dir]                    Show repo & worktree status")
	fmt.Println("  milo exec <cmd...>                      Execute command in host workspace")
	fmt.Println("  milo bench                              Run live provider latency benchmark")
	fmt.Println("  milo send <sid> <prompt...>             Stream real AI response from milod")
	fmt.Println("  milo help                               Show this help message")
}
