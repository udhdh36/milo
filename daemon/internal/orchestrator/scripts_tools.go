package orchestrator

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func lookupShell() (bin string, flag string) {
	if envShell := strings.TrimSpace(os.Getenv("SHELL")); envShell != "" {
		base := strings.ToLower(filepath.Base(envShell))
		if base == "bash" || base == "zsh" || base == "sh" || base == "dash" {
			if st, err := os.Stat(envShell); err == nil && !st.IsDir() && (st.Mode()&0o111) != 0 {
				return envShell, "-c"
			}
		}
	}
	for _, sh := range []string{"bash", "zsh", "sh"} {
		if p := providers.FindBinary(sh); p != "" {
			return p, "-c"
		}
		if p, err := exec.LookPath(sh); err == nil {
			return p, "-c"
		}
	}
	return "/bin/sh", "-c"
}

func truncateUTF8Bytes(s string, maxBytes int) (string, bool) {
	if maxBytes <= 0 || len(s) <= maxBytes {
		return s, false
	}
	cut := maxBytes
	for cut > 0 && !utf8.RuneStart(s[cut]) {
		cut--
	}
	return s[:cut], true
}

func truncateUTF8WithSuffix(s string, maxBytes int, suffix string) string {
	if t, truncated := truncateUTF8Bytes(s, maxBytes); truncated {
		return t + suffix
	}
	return s
}

type runningScriptProc struct {
	mu      sync.Mutex
	script  proto.WorkspaceScript
	workdir string
	cmd     *exec.Cmd
	cancel  context.CancelFunc
	logs    []string
}

func (e *Engine) DiscoverWorkspaceScripts(rawDir string) []proto.WorkspaceScript {
	scripts := make([]proto.WorkspaceScript, 0)
	dir := gitops.ExpandHome(rawDir)
	if dir == "" {
		return scripts
	}
	seen := map[string]bool{}
	addScript := func(id, name, command, icon string) {
		if id == "" || command == "" || seen[id] {
			return
		}
		seen[id] = true
		scripts = append(scripts, proto.WorkspaceScript{
			ID:        id,
			Name:      name,
			Command:   command,
			Icon:      icon,
			Category:  icon,
			Status:    "idle",
			IsRunning: false,
		})
	}

	// 1. .milo/scripts.json or paseo.json
	for _, cfgName := range []string{".milo/scripts.json", "paseo.json"} {
		cfgPath := filepath.Join(dir, cfgName)
		if raw, err := os.ReadFile(cfgPath); err == nil {
			var doc struct {
				Scripts []struct {
					ID      string `json:"id"`
					Name    string `json:"name"`
					Command string `json:"command"`
					Icon    string `json:"icon"`
				} `json:"scripts"`
			}
			if json.Unmarshal(raw, &doc) == nil {
				for idx, s := range doc.Scripts {
					id := s.ID
					if id == "" {
						id = fmt.Sprintf("cfg_%d", idx)
					}
					ic := s.Icon
					if ic == "" {
						ic = "play"
					}
					addScript(id, s.Name, s.Command, ic)
				}
			}
		}
	}

	// 2. package.json
	if raw, err := os.ReadFile(filepath.Join(dir, "package.json")); err == nil {
		var pkg struct {
			Scripts map[string]string `json:"scripts"`
		}
		if json.Unmarshal(raw, &pkg) == nil {
			pm := "npm run"
			if _, lErr := os.Stat(filepath.Join(dir, "pnpm-lock.yaml")); lErr == nil {
				pm = "pnpm"
			} else if _, bErr := os.Stat(filepath.Join(dir, "bun.lockb")); bErr == nil {
				pm = "bun run"
			}
			for _, k := range []string{"dev", "start", "build", "test", "lint"} {
				if _, ok := pkg.Scripts[k]; ok {
					addScript("npm_"+k, k, pm+" "+k, k)
				}
			}
		}
	}

	// 3. go.mod / Cargo.toml / Package.swift / gradlew heuristics
	if _, err := os.Stat(filepath.Join(dir, "go.mod")); err == nil {
		addScript("go_test", "go test", "go test ./...", "test")
		addScript("go_build", "go build", "go build ./...", "build")
	}
	if _, err := os.Stat(filepath.Join(dir, "Cargo.toml")); err == nil {
		addScript("cargo_test", "cargo test", "cargo test", "test")
		addScript("cargo_build", "cargo build", "cargo build", "build")
	}
	if _, err := os.Stat(filepath.Join(dir, "Package.swift")); err == nil {
		addScript("swift_test", "swift test", "swift test", "test")
		addScript("swift_build", "swift build", "swift build", "build")
	}
	if _, err := os.Stat(filepath.Join(dir, "gradlew")); err == nil {
		addScript("gradle_test", "gradle test", "./gradlew testDebugUnitTest", "test")
	}

	// Overlay live running status
	e.mu.Lock()
	for i := range scripts {
		key := dir + "::" + scripts[i].ID
		if proc, ok := e.scriptProcs[key]; ok {
			proc.mu.Lock()
			scripts[i].Status = proc.script.Status
			scripts[i].IsRunning = proc.script.Status == "running"
			scripts[i].PID = proc.script.PID
			scripts[i].RecentLogs = append([]string(nil), proc.logs...)
			scripts[i].LastOutput = strings.Join(proc.logs, "\n")
			proc.mu.Unlock()
		}
	}
	e.mu.Unlock()
	return scripts
}

func (e *Engine) StartWorkspaceScript(ctx context.Context, workdir, scriptID, commandOverride string) (proto.WorkspaceScript, error) {
	dir := gitops.ExpandHome(workdir)
	var target proto.WorkspaceScript
	for _, s := range e.DiscoverWorkspaceScripts(dir) {
		if s.ID == scriptID {
			target = s
			break
		}
	}
	if target.ID == "" {
		target = proto.WorkspaceScript{
			ID:      scriptID,
			Name:    scriptID,
			Command: commandOverride,
			Icon:    "play",
		}
	}
	if strings.TrimSpace(commandOverride) != "" {
		target.Command = commandOverride
	}
	if strings.TrimSpace(target.Command) == "" {
		return target, fmt.Errorf("未找到脚本命令: %s", scriptID)
	}

	key := dir + "::" + target.ID
	e.StopWorkspaceScript(dir, target.ID)

	runCtx, cancel := context.WithCancel(context.Background())
	shBin, shFlag := lookupShell()
	cmd := exec.CommandContext(runCtx, shBin, shFlag, target.Command)
	if st, err := os.Stat(dir); err == nil && st.IsDir() {
		cmd.Dir = dir
	}
	cmd.Env = providers.EnrichedEnv()
	configureExecProcAttr(cmd)
	stdout, _ := cmd.StdoutPipe()
	stderr, _ := cmd.StderrPipe()
	if err := cmd.Start(); err != nil {
		cancel()
		return target, err
	}

	target.Status = "running"
	target.IsRunning = true
	if target.Category == "" {
		target.Category = target.Icon
	}
	target.PID = cmd.Process.Pid
	target.RecentLogs = []string{"$ " + target.Command}
	target.LastOutput = "$ " + target.Command
	rec := &runningScriptProc{
		script:  target,
		workdir: dir,
		cmd:     cmd,
		cancel:  cancel,
		logs:    []string{"$ " + target.Command},
	}
	e.mu.Lock()
	e.scriptProcs[key] = rec
	e.mu.Unlock()

	appendLog := func(r io.Reader) {
		if r == nil {
			return
		}
		br := bufio.NewReaderSize(r, 64*1024)
		for {
			line, rErr := br.ReadString('\n')
			if len(line) > 0 {
				trimmed := strings.TrimRight(line, "\r\n")
				trimmed = truncateUTF8WithSuffix(trimmed, 4096, "…")
				rec.mu.Lock()
				rec.logs = append(rec.logs, trimmed)
				if len(rec.logs) > 80 {
					rec.logs = rec.logs[len(rec.logs)-80:]
				}
				rec.mu.Unlock()
			}
			if rErr != nil {
				return
			}
		}
	}
	var logWg sync.WaitGroup
	logWg.Add(2)
	go func() { defer logWg.Done(); appendLog(stdout) }()
	go func() { defer logWg.Done(); appendLog(stderr) }()
	go func() {
		logWg.Wait()
		err := cmd.Wait()
		cancel()
		rec.mu.Lock()
		rec.script.Status = "exited"
		rec.script.IsRunning = false
		rec.script.PID = 0
		rec.cmd = nil
		rec.cancel = nil
		if err != nil {
			rec.logs = append(rec.logs, fmt.Sprintf("[exited: %v]", err))
		} else {
			rec.logs = append(rec.logs, "[exited: 0]")
		}
		rec.script.LastOutput = strings.Join(rec.logs, "\n")
		rec.mu.Unlock()
	}()

	return target, nil
}

func (e *Engine) StopWorkspaceScript(workdir, scriptID string) bool {
	dir := gitops.ExpandHome(workdir)
	key := dir + "::" + scriptID
	e.mu.Lock()
	rec, ok := e.scriptProcs[key]
	if ok {
		delete(e.scriptProcs, key)
	}
	e.mu.Unlock()
	if rec != nil {
		rec.mu.Lock()
		isRunning := rec.script.Status == "running"
		cancelFn := rec.cancel
		cmd := rec.cmd
		rec.cmd = nil
		rec.cancel = nil
		rec.script.Status = "exited"
		rec.script.IsRunning = false
		rec.script.PID = 0
		rec.mu.Unlock()
		if isRunning {
			if cancelFn != nil {
				// Cancelling runCtx invokes cmd.Cancel synchronously before cmd.Wait reaps the child.
				cancelFn()
			} else if cmd != nil && cmd.Process != nil {
				terminateExecProcessGroup(cmd.Process)
			}
		}
		return isRunning
	}
	return false
}

func (e *Engine) ExecTerminalCommand(ctx context.Context, workdir, command string, timeoutSec int) (string, int64, int, error) {
	if timeoutSec <= 0 {
		timeoutSec = 20
	} else if timeoutSec > 60 {
		timeoutSec = 60
	}
	t0 := time.Now()
	cctx, cancel := context.WithTimeout(ctx, time.Duration(timeoutSec)*time.Second)
	defer cancel()

	dir := gitops.ExpandHome(workdir)
	shBin, shFlag := lookupShell()
	cmd := exec.CommandContext(cctx, shBin, shFlag, command)
	if st, err := os.Stat(dir); err == nil && st.IsDir() {
		cmd.Dir = dir
	}
	cmd.Env = providers.EnrichedEnv()
	configureExecProcAttr(cmd)
	cmd.WaitDelay = 2 * time.Second
	out, err := cmd.CombinedOutput()
	exitCode := 0
	if err != nil {
		if ee, ok := err.(*exec.ExitError); ok {
			exitCode = ee.ExitCode()
		} else {
			exitCode = 1
		}
	}
	txt := strings.TrimSpace(string(out))
	txt = truncateUTF8WithSuffix(txt, 32000, "\n... (truncated)")
	return txt, time.Since(t0).Milliseconds(), exitCode, err
}

// RunQuickLLM executes direct single-shot utility turns for Mini-Programs & Deep Research.
func (e *Engine) RunQuickLLM(ctx context.Context, task, input, targetLang, providerName, modelName string) (string, string, error) {
	snap := e.store.Snapshot()
	if providerName == "" {
		providerName, modelName = pickDefaultEngine(snap.ProviderSubscriptions, snap.ModelCatalog)
	}
	var sysPrompt string
	var prompt string
	switch task {
	case "translate":
		if targetLang == "" {
			targetLang = "英文"
		}
		sysPrompt = "你是一个精准、地道的技术与商业文档翻译润色专家，只输出翻译或润色后的正文结果，不要多余寒暄。"
		prompt = fmt.Sprintf("请将以下内容翻译或润色为【%s】，保留原有技术术语与 Markdown 结构：\n\n%s", targetLang, input)
	case "prompt_optimize":
		sysPrompt = "你是一个顶级 Prompt 工程师，擅长将简短需求重写为结构清晰、带角色设定、约束条件与输出格式的高质量系统提示词。"
		prompt = fmt.Sprintf("请优化并升级以下提示词：\n\n%s", input)
	case "research":
		sysPrompt = "你是一名深度研究分析师，请结合检索到的真实网页线索与工程知识，输出结构化调研报告（含核心结论、方案对比表格与可执行建议）。"
		var webEvidence strings.Builder
		if e.isPluginEnabled(snap.Plugins, "pl_browser") {
			searchURL := "https://html.duckduckgo.com/html/?q=" + url.QueryEscape(input)
			if snippet, err := providers.FetchWebSnippet(ctx, searchURL); err == nil && strings.TrimSpace(snippet) != "" {
				snippet, _ = truncateUTF8Bytes(snippet, 4000)
				fmt.Fprintf(&webEvidence, "\n\n[实时联网检索摘要]\n%s", snippet)
			}
		}
		prompt = fmt.Sprintf("深度研究主题：%s%s", input, webEvidence.String())
	default:
		prompt = input
	}

	res := providers.RunTurn(ctx, providers.TurnRequest{
		Provider:      providerName,
		Model:         modelName,
		Permission:    "READ_ONLY",
		SystemPrompt:  sysPrompt,
		Prompt:        prompt,
		QuickDirect:   true,
		AllowFallback: true,
	}, providers.StreamCallbacks{})
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" {
		return "", res.ProviderUsed, res.Error
	}
	recordRunTokenUsage(e.store, res, providerName, modelName, prompt, res.FullText, false)
	return res.FullText, res.ProviderUsed, nil
}

// GenerateStudioImage synthesizes a real PNG artwork via provider image API or LLM SVG->PNG rasterization.
func (e *Engine) GenerateStudioImage(ctx context.Context, prompt, style, ratio, providerName string) (map[string]any, error) {
	filePath, fileName, provUsed, err := providers.GenerateImageFromProvider(ctx, e.store.UploadsDir(), prompt, style, ratio, providerName)
	if err != nil {
		return nil, err
	}
	e.store.RecordUsage(400, false, true)
	downloadPath := "/v1/attachments/" + fileName
	artwork := e.store.AddStudioArtwork(proto.StudioArtwork{
		Prompt:       strings.TrimSpace(prompt),
		Style:        strings.TrimSpace(style),
		Ratio:        strings.TrimSpace(ratio),
		FileName:     fileName,
		DownloadPath: downloadPath,
		LocalPath:    filePath,
		ProviderUsed: provUsed,
		CreatedAtMs:  time.Now().UnixMilli(),
	})
	raw, rErr := os.ReadFile(filePath)
	b64 := ""
	if rErr == nil && len(raw) <= 6*1024*1024 {
		b64 = base64.StdEncoding.EncodeToString(raw)
	}
	return map[string]any{
		"ok":           true,
		"fileName":     fileName,
		"localPath":    filePath,
		"downloadPath": downloadPath,
		"providerUsed": provUsed,
		"dataBase64":   b64,
		"artwork":      artwork,
	}, nil
}

// ExecuteHTTPProxy executes real HTTP requests for the API Testing Mini-Program (mp_api).
func (e *Engine) ExecuteHTTPProxy(ctx context.Context, method, rawURL string, headers map[string]string, body string) map[string]any {
	t0 := time.Now()
	m := strings.ToUpper(strings.TrimSpace(method))
	if m == "" {
		m = http.MethodGet
	}
	u := strings.TrimSpace(rawURL)
	if !strings.HasPrefix(u, "http://") && !strings.HasPrefix(u, "https://") {
		u = "https://" + u
	}
	var bodyReader io.Reader
	if body != "" && m != http.MethodGet && m != http.MethodHead {
		bodyReader = strings.NewReader(body)
	}
	cctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	if _, vErr := providers.ValidatePublicFetchURL(cctx, u); vErr != nil {
		return map[string]any{"ok": false, "error": vErr.Error(), "elapsedMs": time.Since(t0).Milliseconds()}
	}
	req, err := http.NewRequestWithContext(cctx, m, u, bodyReader)
	if err != nil {
		return map[string]any{"ok": false, "error": err.Error(), "elapsedMs": time.Since(t0).Milliseconds()}
	}
	for k, v := range headers {
		if strings.TrimSpace(k) != "" {
			req.Header.Set(k, v)
		}
	}
	resp, err := providers.SafePublicHTTPClient(15 * time.Second).Do(req)
	if err != nil {
		return map[string]any{"ok": false, "error": err.Error(), "elapsedMs": time.Since(t0).Milliseconds()}
	}
	defer resp.Body.Close()
	rawResp, _ := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	respHeaders := map[string]string{}
	for k, vals := range resp.Header {
		if len(vals) > 0 {
			respHeaders[k] = strings.Join(vals, ", ")
		}
	}
	return map[string]any{
		"ok":         resp.StatusCode < 400,
		"statusCode": resp.StatusCode,
		"status":     resp.Status,
		"elapsedMs":  time.Since(t0).Milliseconds(),
		"headers":    respHeaders,
		"body":       string(rawResp),
	}
}

func (e *Engine) MergeSubagentWorktree(ctx context.Context, subagentID string) (string, error) {
	snap := e.store.Snapshot()
	var sub, parent proto.ChatSession
	var foundSub, foundParent bool
	for _, s := range snap.Sessions {
		if s.ID == subagentID {
			sub = s
			foundSub = true
			break
		}
	}
	if !foundSub {
		return "", fmt.Errorf("未找到子代理会话: %s", subagentID)
	}
	targetDir := ""
	if sub.ParentSessionID != nil {
		for _, s := range snap.Sessions {
			if s.ID == *sub.ParentSessionID {
				parent = s
				foundParent = true
				break
			}
		}
	}
	if foundParent && parent.WorktreePath != "" {
		targetDir = parent.WorktreePath
	} else if sub.ProjectID != nil {
		for _, p := range snap.Projects {
			if p.ID == *sub.ProjectID {
				targetDir = p.WorkspacePath
				break
			}
		}
	}
	if targetDir == "" {
		targetDir = gitops.ExpandHome(snap.Settings.DefaultProjectsRootPath)
	}
	out, err := gitops.MergeWorktreeBranch(ctx, targetDir, sub.WorktreePath, sub.WorktreeBranch)
	if err != nil {
		return out, err
	}
	if sub.ProjectID != nil {
		e.RefreshProjectDiffs(*sub.ProjectID)
	}
	return out, nil
}

func (e *Engine) RefreshProjectDiffs(projectID string) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	e.store.MutateAndEmit("projectUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Projects {
			if d.Projects[i].ID == projectID {
				dir := gitops.ExpandHome(d.Projects[i].WorkspacePath)
				diffs, _, _ := gitops.ComputeDualDiffs(ctx, dir, "")
				d.Projects[i].DiffFiles = diffs
				if br := gitops.CurrentBranch(dir); br != "" {
					d.Projects[i].Branch = br
				}
				cp := d.Projects[i]
				return proto.DeltaPatch{Project: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
}

// Keep unused bytes import satisfied if any
var _ = bytes.Buffer{}
