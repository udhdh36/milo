package orchestrator

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"os/exec"
	"regexp"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
)

// DAGNodeSpec defines one node in a declarative multi-stage agent DAG pipeline.
type DAGNodeSpec struct {
	ID                string         `json:"id"`
	Title             string         `json:"title,omitempty"`
	Role              string         `json:"role,omitempty"`
	Profile           string         `json:"profile,omitempty"`
	Provider          string         `json:"provider,omitempty"`
	Model             string         `json:"model,omitempty"`
	FallbackModel     string         `json:"fallbackModel,omitempty"`
	AutoFallback      bool           `json:"autoFallback,omitempty"`
	Prompt            string         `json:"prompt"`
	DependsOn         []string       `json:"dependsOn,omitempty"`
	WorkspaceFrom     string         `json:"workspaceFrom,omitempty"`
	Isolation         string         `json:"isolation,omitempty"`
	ReasoningEffort   string         `json:"reasoningEffort,omitempty"`
	OutputSchema      map[string]any `json:"outputSchema,omitempty"`
	VerifyCmd         string         `json:"verifyCmd,omitempty"`
	ContinueOnFailure bool           `json:"continueOnFailure,omitempty"`
}

// DAGRequest launches a native Go DAG pipeline under ParentSessionID.
type DAGRequest struct {
	ParentSessionID string        `json:"parentSessionId"`
	Name            string        `json:"name,omitempty"`
	Nodes           []DAGNodeSpec `json:"nodes"`
	MaxConcurrency  int           `json:"maxConcurrency,omitempty"` // default 4, max 6
	Wait            *bool         `json:"wait,omitempty"`           // default true
	Wakeup          string        `json:"wakeup,omitempty"`         // when wait=false, default "all_done"
	TimeoutSec      int           `json:"timeoutSec,omitempty"`
}

// DAGNodeResult reports the execution result of a single DAG node.
type DAGNodeResult struct {
	NodeID         string `json:"nodeId"`
	SubagentID     string `json:"subagentId,omitempty"`
	Title          string `json:"title"`
	Provider       string `json:"provider,omitempty"`
	Model          string `json:"model,omitempty"`
	Status         string `json:"status"` // COMPLETED | NEEDS_REVIEW | FAILED | SKIPPED
	DurationLabel  string `json:"durationLabel,omitempty"`
	Output         string `json:"output,omitempty"`
	ValidatedJSON  string `json:"validatedJson,omitempty"`
	WorktreePath   string `json:"worktreePath,omitempty"`
	WorktreeBranch string `json:"worktreeBranch,omitempty"`
	DiffAdded      int    `json:"diffAdded,omitempty"`
	DiffRemoved    int    `json:"diffRemoved,omitempty"`
	VerifyPassed   *bool  `json:"verifyPassed,omitempty"`
	VerifyOutput   string `json:"verifyOutput,omitempty"`
	Error          string `json:"error,omitempty"`
}

// DAGResult summarizes an entire native DAG pipeline run.
type DAGResult struct {
	DAGID           string          `json:"dagId"`
	ParentSessionID string          `json:"parentSessionId"`
	Name            string          `json:"name"`
	Status          string          `json:"status"` // RUNNING | COMPLETED | PARTIAL_FAILED | FAILED
	Nodes           []DAGNodeResult `json:"nodes"`
	SummaryMarkdown string          `json:"summaryMarkdown,omitempty"`
}

// ---------- Quota-Aware Routing ----------

func evaluateModelQuota(m proto.ModelOption, subByProv map[string]proto.ProviderSubscription) (status, detail string) {
	tag := strings.TrimSpace(m.Tag)
	tagLower := strings.ToLower(tag)
	if strings.Contains(tag, "0%") && (strings.Contains(tag, "额度") || strings.Contains(tagLower, "quota") || strings.Contains(tagLower, "limit")) {
		return "exhausted", tag
	}
	if sub, ok := subByProv[m.Provider]; ok {
		if sub.HasQuotaWindow {
			if sub.WindowRemainingPercent <= 0 {
				return "exhausted", fmt.Sprintf("%s 剩余 0%%", m.Provider)
			}
			if sub.WindowRemainingPercent <= 10 {
				return "low", fmt.Sprintf("%s 剩余 %d%%", m.Provider, sub.WindowRemainingPercent)
			}
		}
		for _, qw := range sub.QuotaWindows {
			lblLower := strings.ToLower(qw.Label + " " + qw.ShortLabel)
			nameLower := strings.ToLower(m.Name)
			// Match provider-wide window or model-family window (e.g. Claude on Antigravity).
			matchedFamily := (strings.Contains(lblLower, "claude") && strings.Contains(nameLower, "claude")) ||
				(strings.Contains(lblLower, "gemini") && strings.Contains(nameLower, "gemini"))
			if matchedFamily {
				if qw.RemainingPercent <= 0 {
					return "exhausted", fmt.Sprintf("%s 0%%", firstNonEmptyLocal(qw.ShortLabel, qw.Label))
				}
				if qw.RemainingPercent <= 10 {
					return "low", fmt.Sprintf("%s %d%%", firstNonEmptyLocal(qw.ShortLabel, qw.Label), qw.RemainingPercent)
				}
			}
		}
	}
	return "healthy", ""
}

func pickHealthyFallbackModel(models []OrchestratorModelInfo, excludeProv, excludeName, explicitFallback string) (OrchestratorModelInfo, bool) {
	if strings.TrimSpace(explicitFallback) != "" {
		if resolved, err := ResolveOrchestratorModel(models, "", explicitFallback); err == nil {
			if resolved.QuotaStatus != "exhausted" && !(strings.EqualFold(resolved.Provider, excludeProv) && strings.EqualFold(resolved.Name, excludeName)) {
				return resolved, true
			}
		}
	}
	// Prefer a different healthy model on the same provider first, then any other healthy enabled provider.
	for _, sameProv := range []bool{true, false} {
		for _, m := range models {
			if m.QuotaStatus == "exhausted" {
				continue
			}
			if strings.EqualFold(m.Provider, excludeProv) && strings.EqualFold(m.Name, excludeName) {
				continue
			}
			isSame := strings.EqualFold(m.Provider, excludeProv)
			if isSame != sameProv {
				continue
			}
			if strings.Contains(strings.ToLower(m.Name), "orchestrator") {
				continue
			}
			return m, true
		}
	}
	return OrchestratorModelInfo{}, false
}

// ---------- Lightweight Zero-Dependency JSON Schema Validator ----------

var jsonFenceRe = regexp.MustCompile("(?s)```(?:json)?\\s*\\n?(.*?)\\n?```")

func extractJSONPayload(raw string) (string, bool) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return "", false
	}
	if json.Valid([]byte(trimmed)) {
		return trimmed, true
	}
	if matches := jsonFenceRe.FindAllStringSubmatch(trimmed, -1); len(matches) > 0 {
		for i := len(matches) - 1; i >= 0; i-- {
			cand := strings.TrimSpace(matches[i][1])
			if cand != "" && json.Valid([]byte(cand)) {
				return cand, true
			}
		}
	}
	// Fallback: locate outermost {...} or [...]
	for _, pair := range [][2]byte{{'{', '}'}, {'[', ']'}} {
		start := strings.IndexByte(trimmed, pair[0])
		end := strings.LastIndexByte(trimmed, pair[1])
		if start >= 0 && end > start {
			cand := strings.TrimSpace(trimmed[start : end+1])
			if json.Valid([]byte(cand)) {
				return cand, true
			}
		}
	}
	return "", false
}

// ValidateJSONSchemaLite extracts JSON from raw model output and checks it against a subset of JSON Schema
// (type, required, properties, enum, items, minItems, minLength).
func ValidateJSONSchemaLite(rawOutput string, schema map[string]any) (string, error) {
	if len(schema) == 0 {
		return "", nil
	}
	jsonStr, ok := extractJSONPayload(rawOutput)
	if !ok {
		return "", errors.New("输出中未找到合法 JSON 对象或数组")
	}
	var val any
	if err := json.Unmarshal([]byte(jsonStr), &val); err != nil {
		return "", fmt.Errorf("JSON 解析失败：%v", err)
	}
	if err := validateSchemaValue("$", val, schema); err != nil {
		return "", err
	}
	return jsonStr, nil
}

func validateSchemaValue(path string, val any, schema map[string]any) error {
	if len(schema) == 0 {
		return nil
	}
	if enumRaw, ok := schema["enum"].([]any); ok && len(enumRaw) > 0 {
		matched := false
		for _, ev := range enumRaw {
			if fmt.Sprintf("%v", ev) == fmt.Sprintf("%v", val) {
				matched = true
				break
			}
		}
		if !matched {
			return fmt.Errorf("%s 的值 %v 不在允许的 enum 范围内", path, val)
		}
	}
	typ, _ := schema["type"].(string)
	switch typ {
	case "object":
		m, ok := val.(map[string]any)
		if !ok {
			return fmt.Errorf("%s 必须是 object", path)
		}
		if reqRaw, ok := schema["required"].([]any); ok {
			for _, r := range reqRaw {
				if key, ok2 := r.(string); ok2 {
					if _, exists := m[key]; !exists {
						return fmt.Errorf("%s 缺少必填字段 %q", path, key)
					}
				}
			}
		}
		if reqStrs, ok := schema["required"].([]string); ok {
			for _, key := range reqStrs {
				if _, exists := m[key]; !exists {
					return fmt.Errorf("%s 缺少必填字段 %q", path, key)
				}
			}
		}
		if props, ok := schema["properties"].(map[string]any); ok {
			for k, pSchemaRaw := range props {
				if v, exists := m[k]; exists {
					if pSchema, ok2 := pSchemaRaw.(map[string]any); ok2 {
						if err := validateSchemaValue(path+"."+k, v, pSchema); err != nil {
							return err
						}
					}
				}
			}
		}
	case "array":
		arr, ok := val.([]any)
		if !ok {
			return fmt.Errorf("%s 必须是 array", path)
		}
		if minItems, ok := schemaNumInt(schema["minItems"]); ok && len(arr) < minItems {
			return fmt.Errorf("%s 至少需要 %d 项，当前仅 %d 项", path, minItems, len(arr))
		}
		if itemSchema, ok := schema["items"].(map[string]any); ok {
			for i, item := range arr {
				if err := validateSchemaValue(fmt.Sprintf("%s[%d]", path, i), item, itemSchema); err != nil {
					return err
				}
			}
		}
	case "string":
		s, ok := val.(string)
		if !ok {
			return fmt.Errorf("%s 必须是 string", path)
		}
		if minLen, ok := schemaNumInt(schema["minLength"]); ok && len([]rune(s)) < minLen {
			return fmt.Errorf("%s 长度不能少于 %d", path, minLen)
		}
	case "number":
		if _, ok := val.(float64); !ok {
			return fmt.Errorf("%s 必须是 number", path)
		}
	case "integer":
		f, ok := val.(float64)
		if !ok || math.Trunc(f) != f {
			return fmt.Errorf("%s 必须是 integer", path)
		}
	case "boolean":
		if _, ok := val.(bool); !ok {
			return fmt.Errorf("%s 必须是 boolean", path)
		}
	}
	return nil
}

func schemaNumInt(v any) (int, bool) {
	switch n := v.(type) {
	case float64:
		return int(n), true
	case int:
		return n, true
	default:
		return 0, false
	}
}

// ---------- Native Go DAG Pipeline Engine ----------

func validateAndNormalizeDAGNodes(nodes []DAGNodeSpec) ([]DAGNodeSpec, error) {
	if len(nodes) == 0 {
		return nil, errors.New("DAG nodes must not be empty")
	}
	if len(nodes) > 12 {
		return nil, errors.New("DAG supports at most 12 nodes")
	}
	norm := make([]DAGNodeSpec, len(nodes))
	byID := make(map[string]int, len(nodes))
	for i, n := range nodes {
		n.ID = strings.TrimSpace(n.ID)
		if n.ID == "" {
			return nil, fmt.Errorf("node #%d missing id", i+1)
		}
		if _, dup := byID[n.ID]; dup {
			return nil, fmt.Errorf("duplicate DAG node id %q", n.ID)
		}
		if strings.TrimSpace(n.Prompt) == "" {
			return nil, fmt.Errorf("node %q missing prompt", n.ID)
		}
		byID[n.ID] = i
		norm[i] = n
	}

	// Normalize dependencies & implicit WorkspaceFrom dependency, then run Kahn's cycle check.
	inDegree := make(map[string]int, len(norm))
	adj := make(map[string][]string, len(norm))
	for i := range norm {
		seenDep := map[string]bool{}
		var cleanDeps []string
		addDep := func(dep string) error {
			d := strings.TrimSpace(dep)
			if d == "" {
				return nil
			}
			if d == norm[i].ID {
				return fmt.Errorf("DAG node %q cannot depend on itself", norm[i].ID)
			}
			if _, ok := byID[d]; !ok {
				return fmt.Errorf("DAG node %q references unknown dependency %q", norm[i].ID, d)
			}
			if !seenDep[d] {
				seenDep[d] = true
				cleanDeps = append(cleanDeps, d)
			}
			return nil
		}
		for _, dep := range norm[i].DependsOn {
			if err := addDep(dep); err != nil {
				return nil, err
			}
		}
		if norm[i].WorkspaceFrom != "" {
			if err := addDep(norm[i].WorkspaceFrom); err != nil {
				return nil, err
			}
		}
		norm[i].DependsOn = cleanDeps
		inDegree[norm[i].ID] = len(cleanDeps)
		for _, dep := range cleanDeps {
			adj[dep] = append(adj[dep], norm[i].ID)
		}
	}

	queue := make([]string, 0, len(norm))
	for _, n := range norm {
		if inDegree[n.ID] == 0 {
			queue = append(queue, n.ID)
		}
	}
	visited := 0
	for len(queue) > 0 {
		cur := queue[0]
		queue = queue[1:]
		visited++
		for _, nxt := range adj[cur] {
			inDegree[nxt]--
			if inDegree[nxt] == 0 {
				queue = append(queue, nxt)
			}
		}
	}
	if visited != len(norm) {
		return nil, errors.New("DAG contains a circular dependency")
	}
	return norm, nil
}

func interpolateDAGPrompt(tmpl string, completed map[string]DAGNodeResult) string {
	out := tmpl
	for id, res := range completed {
		diffSummary := fmt.Sprintf("+%d -%d", res.DiffAdded, res.DiffRemoved)
		out = strings.ReplaceAll(out, "{{"+id+".output}}", res.Output)
		out = strings.ReplaceAll(out, "{{"+id+".json}}", firstNonEmptyLocal(res.ValidatedJSON, res.Output))
		out = strings.ReplaceAll(out, "{{"+id+".status}}", res.Status)
		out = strings.ReplaceAll(out, "{{"+id+".branch}}", res.WorktreeBranch)
		out = strings.ReplaceAll(out, "{{"+id+".diff}}", diffSummary)
		if res.VerifyOutput != "" {
			out = strings.ReplaceAll(out, "{{"+id+".verify}}", res.VerifyOutput)
		}
	}
	return out
}

type cappedVerifyBuffer struct {
	buf bytes.Buffer
	max int
}

func (c *cappedVerifyBuffer) Write(p []byte) (int, error) {
	origLen := len(p)
	rem := c.max - c.buf.Len()
	if rem > 0 {
		if len(p) > rem {
			p = p[:rem]
		}
		_, _ = c.buf.Write(p)
	}
	return origLen, nil
}

func runDAGVerifyCommand(ctx context.Context, workdir, cmdLine string) (bool, string) {
	cctx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, "/bin/sh", "-c", cmdLine)
	cmd.Env = providers.EnrichedEnv()
	if workdir != "" {
		cmd.Dir = workdir
	}
	configureExecProcAttr(cmd)
	cmd.WaitDelay = 2 * time.Second
	buf := &cappedVerifyBuffer{max: 64 * 1024}
	cmd.Stdout = buf
	cmd.Stderr = buf
	err := cmd.Run()
	out := truncateRunes(buf.buf.String(), 4000)
	if err != nil {
		if out == "" {
			out = err.Error()
		}
		return false, out
	}
	return true, out
}

// RunDAG executes a validated dependency graph of cross-model subagents concurrently inside milod,
// supporting upstream output interpolation, shared worktree review, schema validation, and async parent wakeup.
func (e *Engine) RunDAG(ctx context.Context, req DAGRequest) (DAGResult, error) {
	parentID := strings.TrimSpace(req.ParentSessionID)
	if parentID == "" {
		return DAGResult{}, errors.New("parentSessionId is required")
	}
	parentSess, ok := e.lookupSession(parentID)
	if !ok {
		return DAGResult{}, fmt.Errorf("parent session %q not found", parentID)
	}
	if parentSess.ParentSessionID != nil {
		return DAGResult{}, errors.New("nested DAG execution from a child subagent is not allowed")
	}
	nodes, err := validateAndNormalizeDAGNodes(req.Nodes)
	if err != nil {
		return DAGResult{}, err
	}

	dagName := strings.TrimSpace(req.Name)
	if dagName == "" {
		dagName = fmt.Sprintf("多阶段编排 (%d 节点)", len(nodes))
	}
	maxConc := req.MaxConcurrency
	if maxConc <= 0 {
		maxConc = 4
	}
	if maxConc > 6 {
		maxConc = 6
	}
	dagID := e.store.NextID("dag")
	wait := true
	if req.Wait != nil {
		wait = *req.Wait
	}
	wakeupMode := normalizeWakeupMode(req.Wakeup, wait)

	executeDAGFn := func(runCtx context.Context) DAGResult {
		var mu sync.Mutex
		doneMap := make(map[string]DAGNodeResult, len(nodes))
		started := make(map[string]bool, len(nodes))
		sem := make(chan struct{}, maxConc)
		notifyCh := make(chan struct{}, len(nodes)+1)
		var wg sync.WaitGroup

		canRunNodeLocked := func(n DAGNodeSpec) (ready bool, blockedByFailure bool, failedDep string) {
			for _, dep := range n.DependsOn {
				res, ok := doneMap[dep]
				if !ok {
					return false, false, ""
				}
				if (res.Status == "FAILED" || res.Status == "SKIPPED") && !n.ContinueOnFailure {
					return true, true, dep
				}
			}
			return true, false, ""
		}

		for {
			mu.Lock()
			if len(doneMap) == len(nodes) {
				mu.Unlock()
				break
			}
			var launchList []DAGNodeSpec
			for _, n := range nodes {
				if started[n.ID] {
					continue
				}
				ready, blocked, failedDep := canRunNodeLocked(n)
				if !ready {
					continue
				}
				started[n.ID] = true
				if blocked {
					doneMap[n.ID] = DAGNodeResult{
						NodeID: n.ID,
						Title:  firstNonEmptyLocal(n.Title, n.ID),
						Model:  n.Model,
						Status: "SKIPPED",
						Error:  fmt.Sprintf("前置节点 %q 失败，已跳过", failedDep),
					}
					select {
					case notifyCh <- struct{}{}:
					default:
					}
					continue
				}
				launchList = append(launchList, n)
			}
			mu.Unlock()

			for _, node := range launchList {
				wg.Add(1)
				go func(n DAGNodeSpec) {
					defer wg.Done()
					defer func() {
						select {
						case notifyCh <- struct{}{}:
						default:
						}
					}()

					select {
					case sem <- struct{}{}:
						defer func() { <-sem }()
					case <-runCtx.Done():
						mu.Lock()
						doneMap[n.ID] = DAGNodeResult{NodeID: n.ID, Title: firstNonEmptyLocal(n.Title, n.ID), Status: "FAILED", Error: "cancelled"}
						mu.Unlock()
						return
					}

					mu.Lock()
					snapCompleted := make(map[string]DAGNodeResult, len(doneMap))
					for k, v := range doneMap {
						snapCompleted[k] = v
					}
					mu.Unlock()

					effPrompt := interpolateDAGPrompt(n.Prompt, snapCompleted)
					var wsPathOverride, wsBranchOverride string
					if n.WorkspaceFrom != "" {
						if up, ok := snapCompleted[n.WorkspaceFrom]; ok && up.WorktreePath != "" {
							wsPathOverride = up.WorktreePath
							wsBranchOverride = up.WorktreeBranch
						}
					}

					iso := strings.TrimSpace(n.Isolation)
					if iso == "" && n.WorkspaceFrom != "" {
						iso = "read_only"
					}
					waitTrue := true
					res, dErr := e.DelegateSubagent(runCtx, DelegateSubagentRequest{
						ParentSessionID:         parentID,
						Title:                   firstNonEmptyLocal(n.Title, n.ID),
						Role:                    firstNonEmptyLocal(n.Role, "DAG · "+n.ID),
						Profile:                 n.Profile,
						Provider:                n.Provider,
						Model:                   n.Model,
						FallbackModel:           n.FallbackModel,
						AutoFallback:            n.AutoFallback,
						Prompt:                  effPrompt,
						ReasoningEffort:         n.ReasoningEffort,
						Isolation:               iso,
						OutputSchema:            n.OutputSchema,
						WorkspacePathOverride:   wsPathOverride,
						WorkspaceBranchOverride: wsBranchOverride,
						SkipBarrier:             true,
						Wait:                    &waitTrue,
						TimeoutSec:              req.TimeoutSec,
					})
					nr := DAGNodeResult{
						NodeID:         n.ID,
						Title:          firstNonEmptyLocal(n.Title, n.ID),
						SubagentID:     res.SubagentID,
						Provider:       res.Provider,
						Model:          res.Model,
						Status:         res.Status,
						DurationLabel:  res.DurationLabel,
						Output:         res.Output,
						ValidatedJSON:  res.ValidatedJSON,
						WorktreePath:   res.WorktreePath,
						WorktreeBranch: res.WorktreeBranch,
						DiffAdded:      res.DiffAdded,
						DiffRemoved:    res.DiffRemoved,
						Error:          res.Error,
					}
					if dErr != nil {
						nr.Status = "FAILED"
						nr.Error = dErr.Error()
					} else if strings.EqualFold(nr.Status, "FAILED") || strings.EqualFold(nr.Status, "CANCELLED") || strings.EqualFold(nr.Status, "INTERRUPTED") || strings.TrimSpace(nr.Error) != "" {
						nr.Status = "FAILED"
						if strings.TrimSpace(nr.Error) == "" {
							nr.Error = "subagent did not complete"
						}
					}

					// Optional verify_cmd gate — strictly gated to FULL_ACCESS (never violates REVIEW_FIXES.md).
					if strings.TrimSpace(n.VerifyCmd) != "" && nr.Status != "FAILED" {
						if parentSess.Permission == "FULL_ACCESS" && !parentSess.PlanMode {
							vDir := firstNonEmptyLocal(nr.WorktreePath, wsPathOverride)
							passed, vOut := runDAGVerifyCommand(runCtx, vDir, n.VerifyCmd)
							nr.VerifyPassed = &passed
							nr.VerifyOutput = vOut
							if !passed {
								nr.Status = "FAILED"
								nr.Error = "verify_cmd failed: " + truncateOneLine(vOut, 180)
							}
						} else {
							nr.VerifyOutput = fmt.Sprintf("已跳过 verify_cmd（当前权限模式 %s 不允许自动执行命令，需切换到完全访问 FULL_ACCESS）", parentSess.Permission)
						}
					}

					mu.Lock()
					doneMap[n.ID] = nr
					mu.Unlock()
				}(node)
			}

			select {
			case <-notifyCh:
			case <-runCtx.Done():
				wg.Wait()
				break
			}
		}
		wg.Wait()

		ordered := make([]DAGNodeResult, 0, len(nodes))
		var subsForWakeup []DelegateSubagentResult
		failedCount := 0
		for _, n := range nodes {
			nr := doneMap[n.ID]
			if nr.Status == "FAILED" {
				failedCount++
			}
			ordered = append(ordered, nr)
			if nr.SubagentID != "" {
				subsForWakeup = append(subsForWakeup, DelegateSubagentResult{
					SubagentID:      nr.SubagentID,
					ParentSessionID: parentID,
					Title:           nr.Title,
					Provider:        nr.Provider,
					Model:           nr.Model,
					Status:          nr.Status,
					DurationLabel:   nr.DurationLabel,
					Output:          nr.Output,
					Error:           nr.Error,
					DiffAdded:       nr.DiffAdded,
					DiffRemoved:     nr.DiffRemoved,
					WorktreeBranch:  nr.WorktreeBranch,
				})
			}
		}

		overall := "COMPLETED"
		if failedCount == len(ordered) {
			overall = "FAILED"
		} else if failedCount > 0 {
			overall = "PARTIAL_FAILED"
		}
		out := DAGResult{
			DAGID:           dagID,
			ParentSessionID: parentID,
			Name:            dagName,
			Status:          overall,
			Nodes:           ordered,
		}
		out.SummaryMarkdown = formatDAGSummaryMarkdown(out)
		if !wait && wakeupMode != WakeupNone && runCtx.Err() == nil {
			e.triggerDirectAsyncWakeup(parentID, "DAG 编排 · "+dagName, out.SummaryMarkdown, subsForWakeup)
		}
		return out
	}

	if !wait {
		started := e.spawnBackground(func(bgCtx context.Context) {
			asyncCtx, cancel := context.WithCancel(bgCtx)
			e.registerAsyncParentCancel(parentID, dagID, cancel)
			defer func() {
				e.unregisterAsyncParentCancel(parentID, dagID)
				cancel()
			}()
			executeDAGFn(asyncCtx)
		})
		if !started {
			return DAGResult{}, fmt.Errorf("engine is stopping")
		}
		return DAGResult{
			DAGID:           dagID,
			ParentSessionID: parentID,
			Name:            dagName,
			Status:          "RUNNING",
			SummaryMarkdown: fmt.Sprintf("已在后台启动 DAG「%s」（共 %d 个节点），完成后将自动唤醒主会话汇总。", dagName, len(nodes)),
		}, nil
	}
	return executeDAGFn(ctx), nil
}

func formatDAGSummaryMarkdown(res DAGResult) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "## DAG 编排执行报告：%s（状态：%s）\n", res.Name, res.Status)
	for i, n := range res.Nodes {
		fmt.Fprintf(&sb, "\n### %d. [%s] %s (%s / %s · %s", i+1, n.NodeID, n.Title, n.Provider, n.Model, n.Status)
		if n.DurationLabel != "" {
			fmt.Fprintf(&sb, " · %s", n.DurationLabel)
		}
		if n.WorktreeBranch != "" {
			fmt.Fprintf(&sb, " · 分支 %s", n.WorktreeBranch)
		}
		if n.DiffAdded > 0 || n.DiffRemoved > 0 {
			fmt.Fprintf(&sb, " · +%d -%d", n.DiffAdded, n.DiffRemoved)
		}
		sb.WriteString(")\n")
		if n.Error != "" {
			fmt.Fprintf(&sb, "错误：%s\n", n.Error)
		}
		if n.VerifyOutput != "" {
			vTag := "验证输出"
			if n.VerifyPassed != nil {
				if *n.VerifyPassed {
					vTag = "验证通过"
				} else {
					vTag = "验证失败"
				}
			}
			fmt.Fprintf(&sb, "%s：%s\n", vTag, truncateRunes(n.VerifyOutput, 1000))
		}
		if strings.TrimSpace(n.Output) != "" {
			sb.WriteString(truncateRunes(n.Output, 4500))
			sb.WriteByte('\n')
		}
	}
	return sb.String()
}
