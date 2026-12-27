package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"
)

type mcpOrchestratorConfig struct {
	DaemonURL          string
	SocketPath         string
	AuthToken          string
	ParentSessionID    string
	AssistantMessageID string
	ChatWorkdir        string
	SubagentID         string
	BotID              string
	BotConvID          string
	BotWorkdir         string
	BotPerm            string
	BotBubbleID        string
	BotDepth           int
	BotAllowedTools    []string
	Role               string // "root" (default) | "worker" | "bot"
	HTTPClient         *http.Client
}

type mcpRPCRequest struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id,omitempty"`
	Method  string          `json:"method"`
	Params  json.RawMessage `json:"params,omitempty"`
}

func buildMCPHTTPClient(socketPath string) *http.Client {
	if strings.TrimSpace(socketPath) != "" {
		sock := strings.TrimSpace(socketPath)
		return &http.Client{
			Timeout: 25 * time.Minute,
			Transport: &http.Transport{
				DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
					return (&net.Dialer{Timeout: 5 * time.Second}).DialContext(ctx, "unix", sock)
				},
			},
		}
	}
	return &http.Client{Timeout: 25 * time.Minute}
}

func runMCPOrchestratorCommand(flagHost, flagToken, flagDataDir string) {
	rawHost := strings.TrimSpace(os.Getenv("MILO_DAEMON_URL"))
	if rawHost == "" {
		rawHost = strings.TrimSpace(flagHost)
	}
	httpBase, _, _, _ := resolveHostEndpoints(rawHost)
	sockPath := strings.TrimSpace(os.Getenv("MILO_ORCH_SOCKET"))
	if sockPath != "" {
		if _, err := os.Stat(sockPath); err != nil {
			sockPath = ""
		}
	}

	tok := strings.TrimSpace(flagToken)
	if tok == "" && (sockPath != "" || isLoopbackURL(httpBase)) {
		tok = loadLocalAuthToken(flagDataDir)
	}
	role := strings.ToLower(strings.TrimSpace(os.Getenv("MILO_MCP_ROLE")))
	if role != "worker" && role != "bot" {
		role = "root"
	}
	botDepth := 0
	if rawD := strings.TrimSpace(os.Getenv("MILO_BOT_DEPTH")); rawD != "" {
		_, _ = fmt.Sscanf(rawD, "%d", &botDepth)
	}
	var botAllowedTools []string
	if rawAllowed := strings.TrimSpace(os.Getenv("MILO_BOT_ALLOWED_TOOLS")); rawAllowed != "" {
		for _, item := range strings.Split(rawAllowed, ",") {
			if clean := strings.TrimSpace(item); clean != "" {
				botAllowedTools = append(botAllowedTools, clean)
			}
		}
	}
	cfg := mcpOrchestratorConfig{
		DaemonURL:          strings.TrimRight(httpBase, "/"),
		SocketPath:         sockPath,
		AuthToken:          tok,
		ParentSessionID:    strings.TrimSpace(os.Getenv("MILO_PARENT_SESSION_ID")),
		AssistantMessageID: strings.TrimSpace(os.Getenv("MILO_ASSISTANT_MESSAGE_ID")),
		ChatWorkdir:        strings.TrimSpace(os.Getenv("MILO_CHAT_WORKDIR")),
		SubagentID:         strings.TrimSpace(os.Getenv("MILO_SUBAGENT_ID")),
		BotID:              strings.TrimSpace(os.Getenv("MILO_BOT_ID")),
		BotConvID:          strings.TrimSpace(os.Getenv("MILO_BOT_CONV_ID")),
		BotWorkdir:         strings.TrimSpace(os.Getenv("MILO_BOT_WORKDIR")),
		BotPerm:            strings.TrimSpace(os.Getenv("MILO_BOT_PERM")),
		BotBubbleID:        strings.TrimSpace(os.Getenv("MILO_BOT_BUBBLE_ID")),
		BotDepth:           botDepth,
		BotAllowedTools:    botAllowedTools,
		Role:               role,
		HTTPClient:         buildMCPHTTPClient(sockPath),
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	serveMCPOrchestrator(ctx, os.Stdin, os.Stdout, cfg)
}

func serveMCPOrchestrator(parentCtx context.Context, r io.Reader, w io.Writer, cfg mcpOrchestratorConfig) {
	if cfg.HTTPClient == nil {
		cfg.HTTPClient = buildMCPHTTPClient(cfg.SocketPath)
	}
	if cfg.Role == "" {
		cfg.Role = "root"
	}
	ctx, cancel := context.WithCancel(parentCtx)
	defer cancel()

	var writeMu sync.Mutex
	writeObj := func(obj any) {
		b, err := json.Marshal(obj)
		if err != nil {
			return
		}
		writeMu.Lock()
		_, _ = w.Write(append(b, '\n'))
		writeMu.Unlock()
	}
	writeResult := func(id json.RawMessage, result any) {
		if len(bytes.TrimSpace(id)) == 0 {
			return
		}
		writeObj(map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"result":  result,
		})
	}
	writeError := func(id json.RawMessage, code int, msg string) {
		if len(bytes.TrimSpace(id)) == 0 {
			return
		}
		writeObj(map[string]any{
			"jsonrpc": "2.0",
			"id":      id,
			"error": map[string]any{
				"code":    code,
				"message": msg,
			},
		})
	}

	var wg sync.WaitGroup
	scanner := bufio.NewScanner(r)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := bytes.TrimSpace(scanner.Bytes())
		if len(line) == 0 {
			continue
		}
		var req mcpRPCRequest
		if err := json.Unmarshal(line, &req); err != nil {
			continue
		}
		idCopy := append(json.RawMessage(nil), bytes.TrimSpace(req.ID)...)
		isNotification := len(idCopy) == 0 || string(idCopy) == "null"

		switch req.Method {
		case "server/discover", "ping":
			if !isNotification {
				writeResult(idCopy, map[string]any{})
			}

		case "initialize":
			protoVer := "2024-11-05"
			var ip struct {
				ProtocolVersion string `json:"protocolVersion"`
			}
			if json.Unmarshal(req.Params, &ip) == nil && strings.TrimSpace(ip.ProtocolVersion) != "" {
				protoVer = strings.TrimSpace(ip.ProtocolVersion)
			}
			writeResult(idCopy, map[string]any{
				"protocolVersion": protoVer,
				"capabilities": map[string]any{
					"tools": map[string]any{},
				},
				"serverInfo": map[string]any{
					"name":    "milo-orchestrator",
					"version": "3.0.0",
				},
			})

		case "tools/list":
			var tools []map[string]any
			if cfg.Role == "bot" {
				tools = fetchMCPBotTools(ctx, cfg)
			} else {
				tools = mcpOrchestratorToolsForRole(cfg.Role)
			}
			writeResult(idCopy, map[string]any{
				"tools": tools,
			})

		case "tools/call":
			paramsCopy := append(json.RawMessage(nil), req.Params...)
			wg.Add(1)
			go func() {
				defer wg.Done()
				text, isErr := handleMCPToolCall(ctx, cfg, paramsCopy)
				writeResult(idCopy, map[string]any{
					"content": []map[string]any{
						{"type": "text", "text": text},
					},
					"isError": isErr,
				})
			}()

		default:
			if strings.HasPrefix(req.Method, "notifications/") || isNotification {
				continue
			}
			writeError(idCopy, -32601, "method not found: "+req.Method)
		}
	}

	cancel()
	done := make(chan struct{})
	go func() {
		wg.Wait()
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
	}
}

func mcpWorkerTools() []map[string]any {
	return []map[string]any{
		{
			"name":        "blackboard_put",
			"description": "Publish a shared finding, decision, or intermediate note to the parent session's shared blackboard so peer subagents can read it immediately.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"key":   map[string]any{"type": "string", "description": "Short key (e.g. 'root_cause', 'api_contract', 'news_summary')."},
					"value": map[string]any{"type": "string", "description": "Note content to share."},
				},
				"required": []string{"key", "value"},
			},
		},
		{
			"name":        "blackboard_get",
			"description": "Read a specific key from the parent session's shared blackboard.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"key": map[string]any{"type": "string", "description": "Key to read."},
				},
				"required": []string{"key"},
			},
		},
		{
			"name":        "blackboard_list",
			"description": "List all shared notes and currently claimed files on the parent session's blackboard.",
			"inputSchema": map[string]any{
				"type":       "object",
				"properties": map[string]any{},
			},
		},
		{
			"name":        "claim_file",
			"description": "Acquire an advisory write lock on a file path before editing it in parallel so peer coding subagents do not collide on the same file.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path": map[string]any{"type": "string", "description": "File path to claim."},
				},
				"required": []string{"path"},
			},
		},
		{
			"name":        "release_file",
			"description": "Release a previously claimed file path (or omit path to release all your claims).",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path": map[string]any{"type": "string", "description": "Optional file path to release."},
				},
			},
		},
	}
}

func mcpOrchestratorToolsForRole(role string) []map[string]any {
	if role == "worker" {
		return mcpWorkerTools()
	}
	rootTools := []map[string]any{
		{
			"name":        "list_models",
			"description": "List all enabled AI providers and models in Milo along with live quota health (healthy / low / exhausted).",
			"inputSchema": map[string]any{
				"type":       "object",
				"properties": map[string]any{},
			},
		},
		{
			"name":        "list_profiles",
			"description": "List reusable named Agent Profiles (built-in + custom from ~/.milo/orchestrator_profiles.json) such as reviewer, researcher, implementer, fast.",
			"inputSchema": map[string]any{
				"type":       "object",
				"properties": map[string]any{},
			},
		},
		{
			"name":        "save_profile",
			"description": "Save or update a reusable named Agent Profile in ~/.milo/orchestrator_profiles.json.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"name":             map[string]any{"type": "string"},
					"model":            map[string]any{"type": "string"},
					"provider":         map[string]any{"type": "string"},
					"fallback_model":   map[string]any{"type": "string"},
					"reasoning_effort": map[string]any{"type": "string"},
					"isolation":        map[string]any{"type": "string", "enum": []string{"local", "read_only", "worktree"}},
					"role":             map[string]any{"type": "string"},
					"description":      map[string]any{"type": "string"},
					"system_hint":      map[string]any{"type": "string"},
				},
				"required": []string{"name", "model"},
			},
		},
		{
			"name":        "delegate_subagent",
			"description": "Spawn a real Milo subagent running ANY enabled model/provider (e.g. GPT-6.2-Sol, Gemini 4 Hydrogen) or named profile. ONLY call when the user explicitly requests a subagent or another model; do NOT auto-trigger for ordinary questions, essays, or discussions. Supports sync wait (default) OR async background mode (wait=false) with automatic parent wakeup on completion, quota-aware fallback, and JSON Schema enforcement.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"model":            map[string]any{"type": "string", "description": "Model name, slug, or shorthand (e.g. 'GPT-6.2-Sol', 'gpt6.2sol', 'Gemini 4 Hydrogen', 'hydrogen'). Optional if profile is given."},
					"profile":          map[string]any{"type": "string", "description": "Optional named profile (e.g. 'reviewer', 'researcher', 'implementer', 'fast')."},
					"prompt":           map[string]any{"type": "string", "description": "Self-contained task brief for the subagent."},
					"title":            map[string]any{"type": "string", "description": "Short display title on the floating subagent pill."},
					"role":             map[string]any{"type": "string", "description": "Optional role badge."},
					"provider":         map[string]any{"type": "string", "description": "Optional provider name."},
					"fallback_model":   map[string]any{"type": "string", "description": "Optional fallback model if primary quota is exhausted or fails."},
					"auto_fallback":    map[string]any{"type": "boolean", "description": "Auto-switch to a healthy enabled model if primary fails or has 0% quota."},
					"reasoning_effort": map[string]any{"type": "string", "description": "LOW, MEDIUM, HIGH, XHIGH, MAX."},
					"isolation":        map[string]any{"type": "string", "enum": []string{"local", "read_only", "worktree"}},
					"output_schema":    map[string]any{"type": "object", "description": "Optional JSON Schema enforced with automatic validation & 1-shot repair."},
					"wait":             map[string]any{"type": "boolean", "description": "Default true (wait and return output). Set false for long background tasks: returns immediately and auto-wakes this parent session when finished."},
					"wakeup":           map[string]any{"type": "string", "enum": []string{"all_done", "any_done", "none"}, "description": "When wait=false: auto-wakeup policy (default all_done)."},
					"timeout_sec":      map[string]any{"type": "integer"},
				},
				"required": []string{"prompt"},
			},
		},
		{
			"name":        "delegate_subagents",
			"description": "Spawn MULTIPLE Milo subagents truly concurrently in one call (up to 8 models). ONLY call when the user explicitly asks to run multiple models/subagents in parallel; never auto-trigger for ordinary prompts or pasted articles. Set wait=false for heavy background tasks so the parent stays responsive and auto-wakes ONCE when the whole batch finishes (WakeupBarrier).",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"label": map[string]any{"type": "string", "description": "Optional label for this batch shown on wakeup notification."},
					"tasks": map[string]any{
						"type": "array",
						"items": map[string]any{
							"type": "object",
							"properties": map[string]any{
								"model":            map[string]any{"type": "string"},
								"profile":          map[string]any{"type": "string"},
								"prompt":           map[string]any{"type": "string"},
								"title":            map[string]any{"type": "string"},
								"role":             map[string]any{"type": "string"},
								"provider":         map[string]any{"type": "string"},
								"fallback_model":   map[string]any{"type": "string"},
								"auto_fallback":    map[string]any{"type": "boolean"},
								"reasoning_effort": map[string]any{"type": "string"},
								"isolation":        map[string]any{"type": "string", "enum": []string{"local", "read_only", "worktree"}},
								"output_schema":    map[string]any{"type": "object"},
							},
							"required": []string{"prompt"},
						},
					},
					"wait":        map[string]any{"type": "boolean", "description": "Default true. Set false to run in background with ONE aggregated parent wakeup when all finish."},
					"wakeup":      map[string]any{"type": "string", "enum": []string{"all_done", "any_done", "none"}},
					"timeout_sec": map[string]any{"type": "integer"},
				},
				"required": []string{"tasks"},
			},
		},
		{
			"name":        "send_to_subagent",
			"description": "Send a multi-turn follow-up prompt or mid-turn course correction ('steer' / 'interrupt' / 'queue') to an existing subagent, preserving its full conversation history and ProviderSessionID.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"subagent_id": map[string]any{"type": "string"},
					"message":     map[string]any{"type": "string"},
					"mode":        map[string]any{"type": "string", "enum": []string{"queue", "steer", "interrupt"}, "description": "queue (wait for current turn), steer (interrupt and redirect), interrupt (stop and start new turn)."},
					"wait":        map[string]any{"type": "boolean"},
					"wakeup":      map[string]any{"type": "string", "enum": []string{"all_done", "any_done", "none"}},
					"timeout_sec": map[string]any{"type": "integer"},
				},
				"required": []string{"subagent_id", "message"},
			},
		},
		{
			"name":        "inspect_subagent_diff",
			"description": "Read the real git diff summary, changed files, and hunks from a subagent's worktree/workspace for automated cross-model verification.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"subagent_id": map[string]any{"type": "string"},
				},
				"required": []string{"subagent_id"},
			},
		},
		{
			"name":        "run_debate",
			"description": "Run a native engine-driven cross-model blind debate (Round 1 blind independent answers -> Round 2+ anonymous cross-critique on each subagent's session -> optional judge verdict). ONLY call when the user explicitly asks for a multi-model debate, blind review, or cross-model critique — never auto-trigger just because the user asked you to review or critique their essay/idea.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"topic":       map[string]any{"type": "string", "description": "Question, architecture decision, or research topic to debate."},
					"models":      map[string]any{"type": "array", "items": map[string]any{"type": "string"}, "description": "2 to 4 models (e.g. ['GPT-6.2-Sol', 'Gemini 4 Hydrogen']). Defaults to 2 contrasting enabled providers."},
					"rounds":      map[string]any{"type": "integer", "description": "Number of rounds (default 2, max 3)."},
					"judge_model": map[string]any{"type": "string", "description": "Optional independent judge model for final verdict."},
					"isolation":   map[string]any{"type": "string", "enum": []string{"read_only", "local"}},
					"wait":        map[string]any{"type": "boolean", "description": "Default true. Set false to run asynchronously and wake parent with full debate transcript."},
					"wakeup":      map[string]any{"type": "string", "enum": []string{"all_done", "none"}},
					"timeout_sec": map[string]any{"type": "integer"},
				},
				"required": []string{"topic"},
			},
		},
		{
			"name":        "run_dag",
			"description": "Execute a native Go multi-stage dependency graph (DAG) of cross-model subagents. ONLY call when the user explicitly requests a multi-stage multi-agent pipeline; never auto-trigger for normal single-agent tasks or discussions. Supports {{node_id.output}} / {{node_id.json}} interpolation, workspace_from (share an implementer's git worktree with a read-only cross-model reviewer!), output_schema validation, quota-aware fallback, and async wakeup.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"name":            map[string]any{"type": "string", "description": "Human-readable DAG name."},
					"max_concurrency": map[string]any{"type": "integer", "description": "Max concurrent nodes (default 4, max 6)."},
					"nodes": map[string]any{
						"type": "array",
						"items": map[string]any{
							"type": "object",
							"properties": map[string]any{
								"id":                  map[string]any{"type": "string"},
								"title":               map[string]any{"type": "string"},
								"role":                map[string]any{"type": "string"},
								"profile":             map[string]any{"type": "string"},
								"provider":            map[string]any{"type": "string"},
								"model":               map[string]any{"type": "string"},
								"fallback_model":      map[string]any{"type": "string"},
								"auto_fallback":       map[string]any{"type": "boolean"},
								"prompt":              map[string]any{"type": "string", "description": "Supports {{upstream_id.output}}, {{upstream_id.json}}, {{upstream_id.branch}}, {{upstream_id.diff}}."},
								"depends_on":          map[string]any{"type": "array", "items": map[string]any{"type": "string"}},
								"workspace_from":      map[string]any{"type": "string", "description": "Upstream node ID whose Worktree this node shares (ideal for cross-model code review!)."},
								"isolation":           map[string]any{"type": "string", "enum": []string{"local", "read_only", "worktree"}},
								"reasoning_effort":    map[string]any{"type": "string"},
								"output_schema":       map[string]any{"type": "object"},
								"verify_cmd":          map[string]any{"type": "string", "description": "Optional verification command (only executed in FULL_ACCESS mode)."},
								"continue_on_failure": map[string]any{"type": "boolean"},
							},
							"required": []string{"id", "prompt"},
						},
					},
					"wait":        map[string]any{"type": "boolean", "description": "Default true. Set false to run whole DAG in background and wake parent on completion."},
					"wakeup":      map[string]any{"type": "string", "enum": []string{"all_done", "none"}},
					"timeout_sec": map[string]any{"type": "integer"},
				},
				"required": []string{"nodes"},
			},
		},
		{
			"name":        "subagent_status",
			"description": "Check the current status and partial/final output of a delegated subagent by subagent_id.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"subagent_id": map[string]any{"type": "string"},
				},
				"required": []string{"subagent_id"},
			},
		},
		{
			"name":        "wait_subagent",
			"description": "Wait for a background (wait=false) delegated subagent to finish and return its output.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"subagent_id": map[string]any{"type": "string"},
					"timeout_sec": map[string]any{"type": "integer"},
				},
				"required": []string{"subagent_id"},
			},
		},
		{
			"name":        "cancel_subagent",
			"description": "Stop a running delegated subagent by subagent_id.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"subagent_id": map[string]any{"type": "string"},
				},
				"required": []string{"subagent_id"},
			},
		},
		{
			"name":        "send_attachment",
			"description": "Send an image, video, PDF, or file from the current workspace or uploads directory directly to the user in chat (previewable and downloadable on desktop and mobile).",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"path":         map[string]any{"type": "string", "description": "Relative or absolute path inside the workspace or uploads directory."},
					"display_name": map[string]any{"type": "string", "description": "Optional friendly filename shown to the user."},
					"kind":         map[string]any{"type": "string", "description": "Optional kind hint: IMAGE | VIDEO | FILE."},
				},
				"required": []string{"path"},
			},
		},
		{
			"name":        "generate_image",
			"description": "Generate an image/illustration via configured image provider and automatically deliver it to the user in chat.",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"prompt": map[string]any{"type": "string", "description": "Detailed visual prompt."},
					"style":  map[string]any{"type": "string", "description": "Optional visual style."},
					"ratio":  map[string]any{"type": "string", "description": "1:1 | 16:9 | 9:16"},
				},
				"required": []string{"prompt"},
			},
		},
	}
	return append(rootTools, mcpWorkerTools()...)
}

func mcpDaemonRequest(ctx context.Context, cfg mcpOrchestratorConfig, method, path string, payload any) ([]byte, int, error) {
	var bodyReader io.Reader
	if payload != nil {
		b, err := json.Marshal(payload)
		if err != nil {
			return nil, 0, err
		}
		bodyReader = bytes.NewReader(b)
	}
	base := cfg.DaemonURL
	if cfg.SocketPath != "" {
		base = "http://milo.local"
	}
	req, err := http.NewRequestWithContext(ctx, method, base+path, bodyReader)
	if err != nil {
		return nil, 0, err
	}
	if payload != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if cfg.AuthToken != "" {
		req.Header.Set("Authorization", "Bearer "+cfg.AuthToken)
	}
	resp, err := cfg.HTTPClient.Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4*1024*1024))
	return raw, resp.StatusCode, err
}

func firstStringArg(args map[string]any, keys ...string) string {
	for _, k := range keys {
		if v, ok := args[k]; ok {
			if s, ok2 := v.(string); ok2 && strings.TrimSpace(s) != "" {
				return strings.TrimSpace(s)
			}
		}
	}
	return ""
}

func optionalBoolArg(args map[string]any, keys ...string) *bool {
	for _, k := range keys {
		if v, ok := args[k]; ok {
			if b, ok2 := v.(bool); ok2 {
				return &b
			}
		}
	}
	return nil
}

func optionalIntArg(args map[string]any, keys ...string) int {
	for _, k := range keys {
		if v, ok := args[k]; ok {
			switch n := v.(type) {
			case float64:
				return int(n)
			case int:
				return n
			}
		}
	}
	return 0
}

func stringSliceArg(args map[string]any, keys ...string) []string {
	for _, k := range keys {
		if raw, ok := args[k].([]any); ok {
			out := make([]string, 0, len(raw))
			for _, it := range raw {
				if s, ok2 := it.(string); ok2 && strings.TrimSpace(s) != "" {
					out = append(out, strings.TrimSpace(s))
				}
			}
			return out
		}
	}
	return nil
}

func mapArg(args map[string]any, keys ...string) map[string]any {
	for _, k := range keys {
		if m, ok := args[k].(map[string]any); ok && len(m) > 0 {
			return m
		}
	}
	return nil
}

type mcpSubagentEnvelope struct {
	OK       bool   `json:"ok"`
	Error    string `json:"error"`
	Subagent struct {
		SubagentID      string `json:"subagentId"`
		Title           string `json:"title"`
		Role            string `json:"role"`
		Provider        string `json:"provider"`
		Model           string `json:"model"`
		Status          string `json:"status"`
		DurationLabel   string `json:"durationLabel"`
		Output          string `json:"output"`
		ValidatedJSON   string `json:"validatedJson"`
		Error           string `json:"error"`
		DiffAdded       int    `json:"diffAdded"`
		DiffRemoved     int    `json:"diffRemoved"`
		WorktreeBranch  string `json:"worktreeBranch"`
		FallbackUsed    string `json:"fallbackUsed"`
		WakeupBarrierID string `json:"wakeupBarrierId"`
		TimedOutWaiting bool   `json:"timedOutWaiting"`
	} `json:"subagent"`
}

func formatSubagentResponse(raw []byte, status int) (string, bool) {
	var env mcpSubagentEnvelope
	if err := json.Unmarshal(raw, &env); err != nil {
		if status >= 400 {
			return fmt.Sprintf("HTTP %d: %s", status, strings.TrimSpace(string(raw))), true
		}
		return strings.TrimSpace(string(raw)), false
	}
	if !env.OK || status >= 400 {
		msg := strings.TrimSpace(env.Error)
		if msg == "" {
			msg = strings.TrimSpace(string(raw))
		}
		return msg, true
	}
	sa := env.Subagent
	var sb strings.Builder
	fmt.Fprintf(&sb, "subagent_id: %s\n", sa.SubagentID)
	fmt.Fprintf(&sb, "title: %s\n", sa.Title)
	fmt.Fprintf(&sb, "provider: %s\n", sa.Provider)
	fmt.Fprintf(&sb, "model: %s\n", sa.Model)
	fmt.Fprintf(&sb, "status: %s\n", sa.Status)
	if sa.DurationLabel != "" {
		fmt.Fprintf(&sb, "duration: %s\n", sa.DurationLabel)
	}
	if sa.WorktreeBranch != "" {
		fmt.Fprintf(&sb, "worktree_branch: %s\n", sa.WorktreeBranch)
	}
	if sa.DiffAdded > 0 || sa.DiffRemoved > 0 {
		fmt.Fprintf(&sb, "diff: +%d -%d\n", sa.DiffAdded, sa.DiffRemoved)
	}
	if sa.FallbackUsed != "" {
		fmt.Fprintf(&sb, "fallback: %s\n", sa.FallbackUsed)
	}
	if sa.WakeupBarrierID != "" {
		fmt.Fprintf(&sb, "async_wakeup: armed (barrier %s — you may end your turn now; Milo will auto-wake this session when done)\n", sa.WakeupBarrierID)
	}
	if sa.TimedOutWaiting {
		sb.WriteString("note: Subagent is still running (wait timeout reached); call wait_subagent or subagent_status later.\n")
	}
	if sa.Error != "" {
		fmt.Fprintf(&sb, "error: %s\n", sa.Error)
	}
	if strings.TrimSpace(sa.ValidatedJSON) != "" {
		sb.WriteString("\n--- Validated JSON ---\n")
		sb.WriteString(strings.TrimSpace(sa.ValidatedJSON))
	} else if strings.TrimSpace(sa.Output) != "" {
		sb.WriteString("\n--- Subagent Output ---\n")
		sb.WriteString(strings.TrimSpace(sa.Output))
	}
	return sb.String(), sa.Status == "FAILED" && strings.TrimSpace(sa.Output) == ""
}

func formatSubagentsBatchResponse(raw []byte, status int) (string, bool) {
	var env struct {
		OK        bool   `json:"ok"`
		Error     string `json:"error"`
		Subagents []struct {
			SubagentID      string `json:"subagentId"`
			Title           string `json:"title"`
			Provider        string `json:"provider"`
			Model           string `json:"model"`
			Status          string `json:"status"`
			DurationLabel   string `json:"durationLabel"`
			Output          string `json:"output"`
			ValidatedJSON   string `json:"validatedJson"`
			Error           string `json:"error"`
			DiffAdded       int    `json:"diffAdded"`
			DiffRemoved     int    `json:"diffRemoved"`
			WorktreeBranch  string `json:"worktreeBranch"`
			FallbackUsed    string `json:"fallbackUsed"`
			WakeupBarrierID string `json:"wakeupBarrierId"`
			TimedOutWaiting bool   `json:"timedOutWaiting"`
		} `json:"subagents"`
	}
	if err := json.Unmarshal(raw, &env); err != nil {
		if status >= 400 {
			return fmt.Sprintf("HTTP %d: %s", status, strings.TrimSpace(string(raw))), true
		}
		return strings.TrimSpace(string(raw)), false
	}
	if !env.OK || status >= 400 {
		msg := strings.TrimSpace(env.Error)
		if msg == "" {
			msg = strings.TrimSpace(string(raw))
		}
		return msg, true
	}
	var sb strings.Builder
	runningCount := 0
	barrierID := ""
	for _, sa := range env.Subagents {
		if sa.Status == "RUNNING" {
			runningCount++
		}
		if sa.WakeupBarrierID != "" {
			barrierID = sa.WakeupBarrierID
		}
	}
	if runningCount > 0 {
		fmt.Fprintf(&sb, "Launched %d parallel subagents (%d running in background):\n", len(env.Subagents), runningCount)
		if barrierID != "" {
			fmt.Fprintf(&sb, "async_wakeup: armed (barrier %s — you can end your turn now; Milo will auto-wake this session once ALL finish)\n", barrierID)
		}
	} else {
		fmt.Fprintf(&sb, "Completed %d parallel subagents:\n", len(env.Subagents))
	}
	allFailed := len(env.Subagents) > 0
	for i, sa := range env.Subagents {
		if sa.Status != "FAILED" || strings.TrimSpace(sa.Output) != "" {
			allFailed = false
		}
		fmt.Fprintf(&sb, "\n=== Subagent %d: %s (%s / %s) ===\n", i+1, sa.Title, sa.Provider, sa.Model)
		fmt.Fprintf(&sb, "subagent_id: %s | status: %s", sa.SubagentID, sa.Status)
		if sa.DurationLabel != "" {
			fmt.Fprintf(&sb, " | duration: %s", sa.DurationLabel)
		}
		if sa.WorktreeBranch != "" {
			fmt.Fprintf(&sb, " | branch: %s", sa.WorktreeBranch)
		}
		if sa.DiffAdded > 0 || sa.DiffRemoved > 0 {
			fmt.Fprintf(&sb, " | diff: +%d -%d", sa.DiffAdded, sa.DiffRemoved)
		}
		sb.WriteByte('\n')
		if sa.FallbackUsed != "" {
			fmt.Fprintf(&sb, "fallback: %s\n", sa.FallbackUsed)
		}
		if sa.Error != "" {
			fmt.Fprintf(&sb, "error: %s\n", sa.Error)
		}
		if strings.TrimSpace(sa.ValidatedJSON) != "" {
			sb.WriteString(strings.TrimSpace(sa.ValidatedJSON))
			sb.WriteByte('\n')
		} else if strings.TrimSpace(sa.Output) != "" {
			sb.WriteString(strings.TrimSpace(sa.Output))
			sb.WriteByte('\n')
		}
	}
	return sb.String(), allFailed
}

func buildDelegatePayloadFromArgs(parentID string, args map[string]any) map[string]any {
	payload := map[string]any{
		"parentSessionId": parentID,
		"title":           firstStringArg(args, "title"),
		"role":            firstStringArg(args, "role"),
		"profile":         firstStringArg(args, "profile"),
		"provider":        firstStringArg(args, "provider"),
		"model":           firstStringArg(args, "model"),
		"fallbackModel":   firstStringArg(args, "fallback_model", "fallbackModel"),
		"prompt":          firstStringArg(args, "prompt"),
		"reasoningEffort": firstStringArg(args, "reasoning_effort", "reasoningEffort"),
		"isolation":       firstStringArg(args, "isolation"),
		"wakeup":          firstStringArg(args, "wakeup"),
	}
	if af := optionalBoolArg(args, "auto_fallback", "autoFallback"); af != nil {
		payload["autoFallback"] = *af
	}
	if sc := mapArg(args, "output_schema", "outputSchema"); sc != nil {
		payload["outputSchema"] = sc
	}
	if w := optionalBoolArg(args, "wait"); w != nil {
		payload["wait"] = *w
	}
	if ts := optionalIntArg(args, "timeout_sec", "timeoutSec"); ts > 0 {
		payload["timeoutSec"] = ts
	}
	return payload
}

func handleMCPToolCall(ctx context.Context, cfg mcpOrchestratorConfig, rawParams json.RawMessage) (string, bool) {
	var params struct {
		Name      string         `json:"name"`
		Arguments map[string]any `json:"arguments"`
	}
	if err := json.Unmarshal(rawParams, &params); err != nil {
		return "invalid tool call parameters: " + err.Error(), true
	}
	if params.Arguments == nil {
		params.Arguments = map[string]any{}
	}

	// Enforce worker role boundary on the client side as well (defense-in-depth).
	if cfg.Role == "worker" {
		switch params.Name {
		case "blackboard_put", "blackboard_get", "blackboard_list", "claim_file", "release_file":
		default:
			return "tool not permitted for worker subagent: " + params.Name, true
		}
	}

	if cfg.Role == "bot" {
		return callMCPBotTool(ctx, cfg, params.Name, params.Arguments)
	}

	switch params.Name {
	case "list_models":
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/models", nil)
		if err != nil {
			return "failed to query Milo models: " + err.Error(), true
		}
		var resp struct {
			OK     bool   `json:"ok"`
			Error  string `json:"error"`
			Models []struct {
				Provider      string `json:"provider"`
				Name          string `json:"name"`
				Slug          string `json:"slug"`
				Tag           string `json:"tag"`
				QuotaStatus   string `json:"quotaStatus"`
				QuotaDetail   string `json:"quotaDetail"`
				DefaultEffort string `json:"defaultEffort"`
			} `json:"models"`
		}
		if json.Unmarshal(raw, &resp) != nil || !resp.OK || status >= 400 {
			if resp.Error != "" {
				return resp.Error, true
			}
			return fmt.Sprintf("HTTP %d: %s", status, strings.TrimSpace(string(raw))), true
		}
		if len(resp.Models) == 0 {
			return "No enabled models are currently available in Milo.", false
		}
		var sb strings.Builder
		sb.WriteString("Enabled models available for delegation:\n")
		for _, m := range resp.Models {
			fmt.Fprintf(&sb, "- %s | %s (slug: %s)", m.Provider, m.Name, m.Slug)
			if m.QuotaStatus != "" && m.QuotaStatus != "healthy" {
				fmt.Fprintf(&sb, " [QUOTA: %s %s]", m.QuotaStatus, m.QuotaDetail)
			} else if m.Tag != "" {
				fmt.Fprintf(&sb, " [%s]", m.Tag)
			}
			sb.WriteByte('\n')
		}
		return sb.String(), false

	case "list_profiles":
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/profiles", nil)
		if err != nil {
			return "failed to list profiles: " + err.Error(), true
		}
		if status >= 400 {
			return fmt.Sprintf("HTTP %d: %s", status, strings.TrimSpace(string(raw))), true
		}
		return strings.TrimSpace(string(raw)), false

	case "save_profile":
		payload := map[string]any{
			"name":            firstStringArg(params.Arguments, "name"),
			"model":           firstStringArg(params.Arguments, "model"),
			"provider":        firstStringArg(params.Arguments, "provider"),
			"fallbackModel":   firstStringArg(params.Arguments, "fallback_model", "fallbackModel"),
			"reasoningEffort": firstStringArg(params.Arguments, "reasoning_effort", "reasoningEffort"),
			"isolation":       firstStringArg(params.Arguments, "isolation"),
			"role":            firstStringArg(params.Arguments, "role"),
			"description":     firstStringArg(params.Arguments, "description"),
			"systemHint":      firstStringArg(params.Arguments, "system_hint", "systemHint"),
			"parentSessionId": cfg.ParentSessionID,
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/profiles", payload)
		if err != nil {
			return "failed to save profile: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "delegate_subagent":
		if cfg.ParentSessionID == "" {
			return "MILO_PARENT_SESSION_ID is not set; cannot delegate subagent", true
		}
		payload := buildDelegatePayloadFromArgs(cfg.ParentSessionID, params.Arguments)
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/delegate", payload)
		if err != nil {
			return "failed to delegate subagent: " + err.Error(), true
		}
		return formatSubagentResponse(raw, status)

	case "delegate_subagents":
		if cfg.ParentSessionID == "" {
			return "MILO_PARENT_SESSION_ID is not set; cannot delegate subagents", true
		}
		rawTasks, _ := params.Arguments["tasks"].([]any)
		if len(rawTasks) == 0 {
			return "tasks array is required and must contain at least 1 subagent task", true
		}
		tasks := make([]map[string]any, 0, len(rawTasks))
		for _, item := range rawTasks {
			if m, ok := item.(map[string]any); ok {
				tasks = append(tasks, buildDelegatePayloadFromArgs(cfg.ParentSessionID, m))
			}
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"label":           firstStringArg(params.Arguments, "label"),
			"tasks":           tasks,
			"wakeup":          firstStringArg(params.Arguments, "wakeup"),
		}
		if w := optionalBoolArg(params.Arguments, "wait"); w != nil {
			payload["wait"] = *w
		}
		if ts := optionalIntArg(params.Arguments, "timeout_sec", "timeoutSec"); ts > 0 {
			payload["timeoutSec"] = ts
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/delegate/batch", payload)
		if err != nil {
			return "failed to delegate subagents: " + err.Error(), true
		}
		return formatSubagentsBatchResponse(raw, status)

	case "send_to_subagent":
		subID := firstStringArg(params.Arguments, "subagent_id", "subagentId", "id")
		msg := firstStringArg(params.Arguments, "message", "prompt")
		if subID == "" || msg == "" {
			return "subagent_id and message are required", true
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"subagentId":      subID,
			"message":         msg,
			"mode":            firstStringArg(params.Arguments, "mode"),
			"wakeup":          firstStringArg(params.Arguments, "wakeup"),
		}
		if w := optionalBoolArg(params.Arguments, "wait"); w != nil {
			payload["wait"] = *w
		}
		if ts := optionalIntArg(params.Arguments, "timeout_sec", "timeoutSec"); ts > 0 {
			payload["timeoutSec"] = ts
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/subagent/send", payload)
		if err != nil {
			return "failed to send to subagent: " + err.Error(), true
		}
		return formatSubagentResponse(raw, status)

	case "inspect_subagent_diff":
		subID := firstStringArg(params.Arguments, "subagent_id", "subagentId", "id")
		if subID == "" {
			return "subagent_id is required", true
		}
		q := url.Values{}
		q.Set("parentSessionId", cfg.ParentSessionID)
		q.Set("id", subID)
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/subagent/diff?"+q.Encode(), nil)
		if err != nil {
			return "failed to inspect subagent diff: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "run_debate":
		if cfg.ParentSessionID == "" {
			return "MILO_PARENT_SESSION_ID is not set", true
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"topic":           firstStringArg(params.Arguments, "topic", "prompt"),
			"models":          stringSliceArg(params.Arguments, "models"),
			"rounds":          optionalIntArg(params.Arguments, "rounds"),
			"judgeModel":      firstStringArg(params.Arguments, "judge_model", "judgeModel"),
			"isolation":       firstStringArg(params.Arguments, "isolation"),
			"wakeup":          firstStringArg(params.Arguments, "wakeup"),
		}
		if w := optionalBoolArg(params.Arguments, "wait"); w != nil {
			payload["wait"] = *w
		}
		if ts := optionalIntArg(params.Arguments, "timeout_sec", "timeoutSec"); ts > 0 {
			payload["timeoutSec"] = ts
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/debate", payload)
		if err != nil {
			return "failed to run debate: " + err.Error(), true
		}
		var env struct {
			OK     bool   `json:"ok"`
			Error  string `json:"error"`
			Debate struct {
				DebateID        string `json:"debateId"`
				Status          string `json:"status"`
				SummaryMarkdown string `json:"summaryMarkdown"`
			} `json:"debate"`
		}
		if json.Unmarshal(raw, &env) == nil && env.OK && status < 400 {
			if env.Debate.SummaryMarkdown != "" {
				return env.Debate.SummaryMarkdown, false
			}
			return strings.TrimSpace(string(raw)), false
		}
		if env.Error != "" {
			return env.Error, true
		}
		return strings.TrimSpace(string(raw)), true

	case "run_dag":
		if cfg.ParentSessionID == "" {
			return "MILO_PARENT_SESSION_ID is not set", true
		}
		rawNodes, _ := params.Arguments["nodes"].([]any)
		if len(rawNodes) == 0 {
			return "nodes array is required", true
		}
		nodes := make([]map[string]any, 0, len(rawNodes))
		for _, item := range rawNodes {
			m, ok := item.(map[string]any)
			if !ok {
				continue
			}
			nm := map[string]any{
				"id":              firstStringArg(m, "id"),
				"title":           firstStringArg(m, "title"),
				"role":            firstStringArg(m, "role"),
				"profile":         firstStringArg(m, "profile"),
				"provider":        firstStringArg(m, "provider"),
				"model":           firstStringArg(m, "model"),
				"fallbackModel":   firstStringArg(m, "fallback_model", "fallbackModel"),
				"prompt":          firstStringArg(m, "prompt"),
				"dependsOn":       stringSliceArg(m, "depends_on", "dependsOn"),
				"workspaceFrom":   firstStringArg(m, "workspace_from", "workspaceFrom"),
				"isolation":       firstStringArg(m, "isolation"),
				"reasoningEffort": firstStringArg(m, "reasoning_effort", "reasoningEffort"),
				"verifyCmd":       firstStringArg(m, "verify_cmd", "verifyCmd"),
			}
			if af := optionalBoolArg(m, "auto_fallback", "autoFallback"); af != nil {
				nm["autoFallback"] = *af
			}
			if cf := optionalBoolArg(m, "continue_on_failure", "continueOnFailure"); cf != nil {
				nm["continueOnFailure"] = *cf
			}
			if sc := mapArg(m, "output_schema", "outputSchema"); sc != nil {
				nm["outputSchema"] = sc
			}
			nodes = append(nodes, nm)
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"name":            firstStringArg(params.Arguments, "name"),
			"maxConcurrency":  optionalIntArg(params.Arguments, "max_concurrency", "maxConcurrency"),
			"nodes":           nodes,
			"wakeup":          firstStringArg(params.Arguments, "wakeup"),
		}
		if w := optionalBoolArg(params.Arguments, "wait"); w != nil {
			payload["wait"] = *w
		}
		if ts := optionalIntArg(params.Arguments, "timeout_sec", "timeoutSec"); ts > 0 {
			payload["timeoutSec"] = ts
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/dag", payload)
		if err != nil {
			return "failed to run DAG: " + err.Error(), true
		}
		var env struct {
			OK    bool   `json:"ok"`
			Error string `json:"error"`
			DAG   struct {
				DAGID           string `json:"dagId"`
				Status          string `json:"status"`
				SummaryMarkdown string `json:"summaryMarkdown"`
			} `json:"dag"`
		}
		if json.Unmarshal(raw, &env) == nil && env.OK && status < 400 {
			if env.DAG.SummaryMarkdown != "" {
				return env.DAG.SummaryMarkdown, env.DAG.Status == "FAILED"
			}
			return strings.TrimSpace(string(raw)), false
		}
		if env.Error != "" {
			return env.Error, true
		}
		return strings.TrimSpace(string(raw)), true

	case "blackboard_put":
		author := cfg.SubagentID
		if author == "" {
			author = "parent"
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"author":          author,
			"key":             firstStringArg(params.Arguments, "key"),
			"value":           firstStringArg(params.Arguments, "value"),
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/blackboard", payload)
		if err != nil {
			return "failed to write blackboard: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "blackboard_get":
		q := url.Values{}
		q.Set("parentSessionId", cfg.ParentSessionID)
		q.Set("key", firstStringArg(params.Arguments, "key"))
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/blackboard?"+q.Encode(), nil)
		if err != nil {
			return "failed to read blackboard: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "blackboard_list":
		q := url.Values{}
		q.Set("parentSessionId", cfg.ParentSessionID)
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/blackboard?"+q.Encode(), nil)
		if err != nil {
			return "failed to list blackboard: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "claim_file", "release_file":
		action := "claim"
		if params.Name == "release_file" {
			action = "release"
		}
		owner := cfg.SubagentID
		if owner == "" {
			owner = cfg.ParentSessionID
		}
		payload := map[string]any{
			"action":          action,
			"parentSessionId": cfg.ParentSessionID,
			"ownerId":         owner,
			"path":            firstStringArg(params.Arguments, "path"),
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/claim", payload)
		if err != nil {
			return "file claim request failed: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "subagent_status":
		subID := firstStringArg(params.Arguments, "subagent_id", "subagentId", "id")
		if subID == "" {
			return "subagent_id is required", true
		}
		q := url.Values{}
		q.Set("parentSessionId", cfg.ParentSessionID)
		q.Set("id", subID)
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/subagent?"+q.Encode(), nil)
		if err != nil {
			return "failed to get subagent status: " + err.Error(), true
		}
		return formatSubagentResponse(raw, status)

	case "wait_subagent":
		subID := firstStringArg(params.Arguments, "subagent_id", "subagentId", "id")
		if subID == "" {
			return "subagent_id is required", true
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"subagentId":      subID,
		}
		if ts := optionalIntArg(params.Arguments, "timeout_sec", "timeoutSec"); ts > 0 {
			payload["timeoutSec"] = ts
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/subagent/wait", payload)
		if err != nil {
			return "failed to wait for subagent: " + err.Error(), true
		}
		return formatSubagentResponse(raw, status)

	case "cancel_subagent":
		subID := firstStringArg(params.Arguments, "subagent_id", "subagentId", "id")
		if subID == "" {
			return "subagent_id is required", true
		}
		payload := map[string]any{
			"parentSessionId": cfg.ParentSessionID,
			"subagentId":      subID,
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/subagent/cancel", payload)
		if err != nil {
			return "failed to cancel subagent: " + err.Error(), true
		}
		return formatSubagentResponse(raw, status)

	case "send_attachment":
		rawPath := firstStringArg(params.Arguments, "path", "file_path", "filePath")
		if rawPath == "" {
			return "path is required", true
		}
		payload := map[string]any{
			"sessionId":   cfg.ParentSessionID,
			"messageId":   cfg.AssistantMessageID,
			"workdir":     cfg.ChatWorkdir,
			"path":        rawPath,
			"displayName": firstStringArg(params.Arguments, "display_name", "displayName", "name"),
			"kind":        firstStringArg(params.Arguments, "kind"),
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/chat/send-attachment", payload)
		if err != nil {
			return "failed to send attachment: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	case "generate_image":
		promptStr := firstStringArg(params.Arguments, "prompt")
		if promptStr == "" {
			return "prompt is required", true
		}
		payload := map[string]any{
			"sessionId": cfg.ParentSessionID,
			"messageId": cfg.AssistantMessageID,
			"prompt":    promptStr,
			"style":     firstStringArg(params.Arguments, "style"),
			"ratio":     firstStringArg(params.Arguments, "ratio"),
		}
		raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/chat/generate-image", payload)
		if err != nil {
			return "failed to generate image: " + err.Error(), true
		}
		return strings.TrimSpace(string(raw)), status >= 400

	default:
		return "unknown tool: " + params.Name, true
	}
}

func fetchMCPBotTools(ctx context.Context, cfg mcpOrchestratorConfig) []map[string]any {
	q := url.Values{}
	if cfg.BotID != "" {
		q.Set("botId", cfg.BotID)
	}
	if cfg.BotConvID != "" {
		q.Set("convId", cfg.BotConvID)
	}
	if cfg.BotWorkdir != "" {
		q.Set("workdir", cfg.BotWorkdir)
	}
	if cfg.BotPerm != "" {
		q.Set("perm", cfg.BotPerm)
	}
	if cfg.BotBubbleID != "" {
		q.Set("bubbleId", cfg.BotBubbleID)
	}
	if cfg.BotDepth > 0 {
		q.Set("depth", fmt.Sprintf("%d", cfg.BotDepth))
	}
	if len(cfg.BotAllowedTools) > 0 {
		q.Set("allowedTools", strings.Join(cfg.BotAllowedTools, ","))
	}
	raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodGet, "/v1/orchestrator/bot/tools?"+q.Encode(), nil)
	if err != nil || status >= 400 {
		return nil
	}
	var resp struct {
		OK    bool `json:"ok"`
		Tools []struct {
			Name        string         `json:"name"`
			Description string         `json:"description"`
			Parameters  map[string]any `json:"parameters"`
		} `json:"tools"`
	}
	if json.Unmarshal(raw, &resp) != nil || !resp.OK {
		return nil
	}
	out := make([]map[string]any, 0, len(resp.Tools))
	for _, t := range resp.Tools {
		schema := t.Parameters
		if schema == nil {
			schema = map[string]any{"type": "object", "properties": map[string]any{}}
		}
		out = append(out, map[string]any{
			"name":        t.Name,
			"description": t.Description,
			"inputSchema": schema,
		})
	}
	return out
}

func callMCPBotTool(ctx context.Context, cfg mcpOrchestratorConfig, toolName string, args map[string]any) (string, bool) {
	if args == nil {
		args = map[string]any{}
	}
	payload := map[string]any{
		"botId":     cfg.BotID,
		"convId":    cfg.BotConvID,
		"workdir":   cfg.BotWorkdir,
		"perm":      cfg.BotPerm,
		"bubbleId":  cfg.BotBubbleID,
		"depth":     cfg.BotDepth,
		"name":      toolName,
		"arguments": args,
	}
	if len(cfg.BotAllowedTools) > 0 {
		payload["allowedTools"] = cfg.BotAllowedTools
	}
	raw, status, err := mcpDaemonRequest(ctx, cfg, http.MethodPost, "/v1/orchestrator/bot/tools/call", payload)
	if err != nil {
		return "bot tool transport error: " + err.Error(), true
	}
	var resp struct {
		OK        bool   `json:"ok"`
		Output    string `json:"output"`
		Error     string `json:"error"`
		IsWarning bool   `json:"isWarning"`
	}
	if json.Unmarshal(raw, &resp) != nil {
		if status >= 400 {
			return fmt.Sprintf("http %d: %s", status, string(raw)), true
		}
		return string(raw), false
	}
	if resp.Error != "" && resp.Output == "" {
		return resp.Error, true
	}
	return resp.Output, resp.IsWarning || !resp.OK
}
