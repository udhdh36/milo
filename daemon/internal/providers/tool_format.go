package providers

import (
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

var homePathScrubRe = regexp.MustCompile(`/(?:Users|home)/[^/\s"']+`)

// IsSyntheticThoughtUsageStep reports whether step is a legacy synthetic token-count
// placeholder (such as `agy_thought_usage` / "模型内部深度思考 · 已消耗 N thought tokens")
// that does not represent a real tool execution or readable reasoning trace.
func IsSyntheticThoughtUsageStep(step proto.BotProcessStep) bool {
	uid := strings.TrimSpace(step.UID)
	if strings.EqualFold(uid, "agy_thought_usage") {
		return true
	}
	title := strings.TrimSpace(step.Title)
	cmd := strings.ToLower(strings.TrimSpace(step.Command))
	return (title == "模型内部深度思考" || strings.EqualFold(title, "Internal deep thinking")) &&
		strings.Contains(cmd, "thought tokens")
}

// ClassifyToolKind maps a tool name / step title / command into a canonical semantic category
// used by all clients (Android, macOS, Linux) for icons, grouping, and argument rendering.
func ClassifyToolKind(toolName, title, command string) string {
	n := strings.ToLower(strings.TrimSpace(toolName))
	rawTitle := strings.TrimSpace(title)
	if n == "" {
		if after, ok := strings.CutPrefix(rawTitle, "调用工具 · "); ok {
			n = strings.ToLower(strings.TrimSpace(after))
		} else if after, ok := strings.CutPrefix(rawTitle, "内置工具 · "); ok {
			n = strings.ToLower(strings.TrimSpace(after))
		}
	}
	t := strings.ToLower(rawTitle)
	c := strings.ToLower(strings.TrimSpace(command))

	if n == "todowrite" || n == "todo_write" || strings.Contains(t, "任务执行计划") || strings.Contains(t, "执行计划") {
		return "plan"
	}

	if isSubagentToolName(n) || strings.Contains(t, "子代理") || strings.Contains(t, "委派") {
		return "subagent"
	}

	if _, _, isMCP := ParseMCPToolParts(toolName); isMCP {
		return "mcp"
	}
	if _, _, isMCP := ParseMCPToolParts(strings.TrimPrefix(title, "调用工具 · ")); isMCP {
		return "mcp"
	}

	switch n {
	case "bash", "run_command", "run_shell", "shell", "terminal", "exec", "command_execution":
		return "shell"
	case "read", "read_file", "view_file", "view_file_outline", "view_code_item", "list_dir", "list_files", "ls":
		return "read"
	case "edit", "write", "multiedit", "notebookedit", "edit_file", "write_file", "write_to_file", "replace_file_content", "multi_replace_file_content", "file_change", "apply_patch":
		return "edit"
	case "grep", "glob", "grep_search", "find_by_name", "search_files", "search_code", "ripgrep", "find_files":
		return "search"
	case "websearch", "webfetch", "web_search", "web_fetch", "search_web", "fetch_url", "read_url_content", "browser_open", "browser_navigate":
		return "web"
	}

	if strings.Contains(n, "command") || strings.Contains(n, "shell") || strings.Contains(n, "terminal") || strings.Contains(n, "bash") ||
		strings.Contains(t, "终端命令") || strings.Contains(t, "执行命令") || strings.Contains(t, "命令执行") {
		return "shell"
	}
	if strings.Contains(n, "read_") || strings.Contains(n, "view_") || strings.Contains(n, "list_dir") ||
		strings.Contains(t, "读取文件") || strings.Contains(t, "查看文件") {
		return "read"
	}
	if strings.Contains(n, "write_") || strings.Contains(n, "edit_") || strings.Contains(n, "patch") || strings.Contains(n, "replace_file") ||
		strings.Contains(t, "文件变更") || strings.Contains(t, "编辑文件") || strings.Contains(t, "写入文件") {
		return "edit"
	}
	if strings.Contains(n, "grep") || strings.Contains(n, "glob") || strings.Contains(n, "find_") ||
		strings.Contains(t, "检索代码") || strings.Contains(t, "搜索文件") {
		return "search"
	}
	if strings.Contains(n, "web") || strings.Contains(n, "browser") || strings.Contains(n, "http_fetch") ||
		strings.Contains(t, "检索网页") || strings.Contains(t, "联网") || strings.Contains(t, "浏览器") {
		return "web"
	}
	if strings.HasPrefix(c, "run_command ") || strings.HasPrefix(c, "bash ") || strings.HasPrefix(c, "$ ") {
		return "shell"
	}
	return "tool"
}

func isSubagentToolName(lower string) bool {
	if lower == "" {
		return false
	}
	switch lower {
	case "agent", "task", "invoke_subagent", "delegate_subagent", "delegate_subagents",
		"wait_subagent", "subagent_status", "send_to_subagent", "cancel_subagent",
		"inspect_subagent_diff", "ask_teammate", "run_dag", "run_debate":
		return true
	}
	return strings.Contains(lower, "subagent")
}

// ParseMCPToolParts splits standard MCP tool identifiers like `mcp__flow__list_shots`
// or `mcp_milo_delegate_subagent` into a prettified server label and raw action name.
func ParseMCPToolParts(raw string) (serverPretty string, action string, ok bool) {
	s := strings.TrimSpace(raw)
	lower := strings.ToLower(s)
	if strings.HasPrefix(lower, "mcp__") {
		rest := s[5:]
		if idx := strings.Index(rest, "__"); idx > 0 {
			srv := strings.TrimSpace(rest[:idx])
			act := strings.TrimSpace(rest[idx+2:])
			if srv != "" && act != "" {
				return prettifyMCPServerName(srv), act, true
			}
		}
	}
	if strings.HasPrefix(lower, "mcp_") && !strings.HasPrefix(lower, "mcp__") {
		rest := s[4:]
		if idx := strings.IndexByte(rest, '_'); idx > 0 {
			srv := strings.TrimSpace(rest[:idx])
			act := strings.TrimSpace(rest[idx+1:])
			if srv != "" && act != "" {
				return prettifyMCPServerName(srv), act, true
			}
		}
	}
	return "", "", false
}

func prettifyMCPServerName(raw string) string {
	l := strings.ToLower(strings.TrimSpace(raw))
	switch l {
	case "milo":
		return "Milo"
	case "github":
		return "GitHub"
	case "t3-code", "t3_code":
		return "T3 Code"
	case "chrome-devtools", "chrome_devtools":
		return "Chrome DevTools"
	case "playwright":
		return "Playwright"
	case "filesystem":
		return "Filesystem"
	case "notion":
		return "Notion"
	case "linear":
		return "Linear"
	case "slack":
		return "Slack"
	case "figma":
		return "Figma"
	case "postgres", "postgresql":
		return "PostgreSQL"
	case "sqlite":
		return "SQLite"
	}
	parts := strings.FieldsFunc(raw, func(r rune) bool { return r == '-' || r == '_' || r == ' ' })
	for i, p := range parts {
		if len(p) == 0 {
			continue
		}
		if len(p) <= 2 {
			parts[i] = strings.ToUpper(p)
		} else {
			parts[i] = strings.ToUpper(p[:1]) + p[1:]
		}
	}
	res := strings.Join(parts, " ")
	if res == "" {
		return raw
	}
	return res
}

// InferStepStatus derives canonical step status ("running" | "completed" | "failed" | "blocked")
// from explicit status, legacy duration labels, and warning flags.
func InferStepStatus(explicitStatus, durationLabel, title string, isWarning bool) string {
	switch strings.ToLower(strings.TrimSpace(explicitStatus)) {
	case "running", "in_progress", "pending", "active":
		return "running"
	case "completed", "done", "success":
		if isWarning {
			return "failed"
		}
		return "completed"
	case "blocked", "rejected", "denied":
		return "blocked"
	case "failed", "error", "cancelled", "canceled":
		return "failed"
	}
	if strings.Contains(title, "已拦截") || strings.Contains(title, "已阻止") {
		return "blocked"
	}
	dl := strings.TrimSpace(durationLabel)
	dlLower := strings.ToLower(dl)
	switch dlLower {
	case "运行中", "执行中", "running", "in_progress", "pending":
		return "running"
	case "失败", "异常", "已中断", "未就绪", "failed", "error":
		return "failed"
	case "已拦截", "已拒绝", "blocked", "rejected":
		return "blocked"
	}
	if isWarning {
		return "failed"
	}
	if dl == "" {
		return "completed"
	}
	return "completed"
}

func scrubHomeShortPath(s string) string {
	s = strings.TrimSpace(s)
	if s == "" {
		return ""
	}
	s = homePathScrubRe.ReplaceAllString(s, "~")
	return s
}

func stringifyCompactArgVal(v any) string {
	switch val := v.(type) {
	case string:
		t := strings.TrimSpace(strings.ReplaceAll(strings.ReplaceAll(val, "\r", " "), "\n", " "))
		if t == "" {
			return ""
		}
		t = scrubHomeShortPath(t)
		return clipProcessLog(t, 44)
	case bool:
		if val {
			return "true"
		}
		return "false"
	case float64:
		if val == float64(int64(val)) {
			return fmt.Sprintf("%d", int64(val))
		}
		return fmt.Sprintf("%.2f", val)
	case int:
		return fmt.Sprintf("%d", val)
	case int64:
		return fmt.Sprintf("%d", val)
	case []any:
		if len(val) == 0 {
			return ""
		}
		if len(val) <= 3 {
			parts := make([]string, 0, len(val))
			for _, item := range val {
				if s := stringifyCompactArgVal(item); s != "" {
					parts = append(parts, s)
				}
			}
			if len(parts) > 0 {
				return clipProcessLog(strings.Join(parts, ", "), 44)
			}
		}
		return fmt.Sprintf("%d 项", len(val))
	case map[string]any:
		if len(val) == 0 {
			return ""
		}
		return fmt.Sprintf("{%d 字段}", len(val))
	default:
		return ""
	}
}

// ExtractToolTargetAndArgs extracts a clean single-line target and up to 3 concise key-value
// argument chips so non-shell tools render cleanly instead of raw JSON behind `$ `.
func ExtractToolTargetAndArgs(toolKind, toolName string, rawArgs json.RawMessage, params map[string]any) (string, []proto.ProcessStepArg) {
	if len(params) == 0 && len(rawArgs) > 0 {
		var m map[string]any
		if json.Unmarshal(rawArgs, &m) == nil {
			params = m
		}
	}

	pickStr := func(keys ...string) (string, string) {
		for _, k := range keys {
			if v, ok := params[k]; ok {
				if s := stringifyCompactArgVal(v); s != "" {
					return k, s
				}
			}
		}
		return "", ""
	}
	pickInt := func(keys ...string) (int, bool) {
		for _, k := range keys {
			if v, ok := params[k]; ok {
				switch n := v.(type) {
				case float64:
					return int(n), true
				case int:
					return n, true
				case int64:
					return int(n), true
				}
			}
		}
		return 0, false
	}

	switch toolKind {
	case "shell":
		_, cmd := pickStr("CommandLine", "command", "cmd")
		if cmd != "" {
			return clipProcessLog(cmd, 80), nil
		}
		return "", nil

	case "read":
		_, path := pickStr("file_path", "Path", "path", "target_file", "TargetFile", "AbsolutePath", "DirectoryPath", "SearchPath")
		var args []proto.ProcessStepArg
		startL, hasStart := pickInt("StartLine", "offset", "start_line")
		endL, hasEnd := pickInt("EndLine", "end_line")
		limitL, hasLimit := pickInt("limit")
		if hasStart && hasEnd && endL >= startL {
			args = append(args, proto.ProcessStepArg{Key: "lines", Value: fmt.Sprintf("%d–%d", startL, endL)})
		} else if hasStart && hasLimit && limitL > 0 {
			args = append(args, proto.ProcessStepArg{Key: "lines", Value: fmt.Sprintf("%d–%d", startL, startL+limitL-1)})
		} else if hasStart {
			args = append(args, proto.ProcessStepArg{Key: "from", Value: fmt.Sprintf("L%d", startL)})
		}
		return clipProcessLog(path, 72), args

	case "edit":
		_, path := pickStr("file_path", "Path", "path", "target_file", "TargetFile", "TargetPath")
		var args []proto.ProcessStepArg
		if _, desc := pickStr("description", "summary"); desc != "" {
			args = append(args, proto.ProcessStepArg{Key: "change", Value: desc})
		}
		return clipProcessLog(path, 72), args

	case "search":
		_, pat := pickStr("pattern", "Pattern", "query", "Query", "glob", "Glob")
		var args []proto.ProcessStepArg
		if _, p := pickStr("path", "Path", "SearchPath", "SearchDirectory"); p != "" {
			args = append(args, proto.ProcessStepArg{Key: "in", Value: p})
		}
		if _, g := pickStr("glob", "type"); g != "" && g != pat {
			args = append(args, proto.ProcessStepArg{Key: "filter", Value: g})
		}
		return clipProcessLog(pat, 64), args

	case "web":
		_, q := pickStr("query", "Query", "url", "Url", "URL")
		q = strings.TrimPrefix(strings.TrimPrefix(q, "https://"), "http://")
		return clipProcessLog(q, 72), nil

	case "subagent":
		_, tgt := pickStr("description", "title", "Title", "Role", "subagent_type", "name", "Name")
		var args []proto.ProcessStepArg
		if _, m := pickStr("model", "Model"); m != "" {
			args = append(args, proto.ProcessStepArg{Key: "model", Value: m})
		}
		if _, iso := pickStr("isolation", "Workspace"); iso != "" {
			args = append(args, proto.ProcessStepArg{Key: "mode", Value: iso})
		}
		return clipProcessLog(tgt, 64), args
	}

	// MCP and generic tools: clean target + up to 3 concise key-value args.
	target := ""
	usedKey := ""
	if _, act, isMCP := ParseMCPToolParts(toolName); isMCP {
		target = act
	} else {
		usedKey, target = pickStr("toolSummary", "title", "description", "path", "Path", "file_path", "url", "Url", "query", "Query", "name", "Name")
	}

	if len(params) == 0 {
		return clipProcessLog(target, 64), nil
	}

	skipKeys := map[string]bool{
		"toolSummary": true,
		"content":     true,
		"Content":     true,
		"prompt":      true,
		"Prompt":      true,
		"html":        true,
		"body":        true,
		"Body":        true,
		"new_string":  true,
		"old_string":  true,
		"Replacement": true,
		"Target":      true,
	}
	if usedKey != "" {
		skipKeys[usedKey] = true
	}

	keys := make([]string, 0, len(params))
	for k := range params {
		if skipKeys[k] {
			continue
		}
		keys = append(keys, k)
	}
	sort.Strings(keys)

	var args []proto.ProcessStepArg
	for _, k := range keys {
		if len(args) >= 3 {
			break
		}
		val := stringifyCompactArgVal(params[k])
		if val == "" {
			continue
		}
		args = append(args, proto.ProcessStepArg{Key: k, Value: val})
	}
	return clipProcessLog(target, 64), args
}

// SanitizeSingleLineStepTitle normalizes a raw tool/step title into a clean single-line
// headline (taking the first non-empty line, collapsing whitespace, and capping rune length).
// Prevents multi-line heredoc commands (e.g. `python3 << 'EOF'\n...`) from leaking embedded
// newlines into compact single-line UI headers across iOS, Android, macOS, and Linux.
func SanitizeSingleLineStepTitle(raw string, maxRunes int) string {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return ""
	}
	firstLine := ""
	for _, seg := range strings.FieldsFunc(trimmed, func(r rune) bool { return r == '\n' || r == '\r' }) {
		clean := strings.Join(strings.Fields(seg), " ")
		if clean != "" {
			firstLine = clean
			break
		}
	}
	if firstLine == "" {
		firstLine = strings.Join(strings.Fields(trimmed), " ")
	}
	if maxRunes > 0 {
		runes := []rune(firstLine)
		if len(runes) > maxRunes {
			return strings.TrimSpace(string(runes[:maxRunes-1])) + "…"
		}
	}
	return firstLine
}

// EnrichToolStep normalizes a BotProcessStep with structured ToolKind, ToolName, Status,
// Target, ArgsSummary, and StartedAtMs while remaining fully backward-compatible with legacy fields.
func EnrichToolStep(step proto.BotProcessStep, toolName string, rawArgs json.RawMessage, params map[string]any) proto.BotProcessStep {
	if strings.ContainsAny(step.Title, "\r\n") {
		if strings.TrimSpace(step.Command) == "" {
			step.Command = strings.TrimSpace(step.Title)
		}
		step.Title = SanitizeSingleLineStepTitle(step.Title, 120)
	}
	if strings.TrimSpace(step.ToolName) == "" {
		step.ToolName = strings.TrimSpace(toolName)
	}
	effTool := step.ToolName
	curKind := strings.TrimSpace(step.ToolKind)
	if curKind == "" || strings.EqualFold(curKind, "tool") {
		step.ToolKind = ClassifyToolKind(effTool, step.Title, step.Command)
	}
	step.Status = InferStepStatus(step.Status, step.DurationLabel, step.Title, step.IsWarning)

	// Upgrade raw MCP titles (`mcp__flow__list_shots` -> `调用 Flow`) while keeping Milo MCP titles intact.
	if effTool != "" {
		if miloTitle := formatMiloMCPToolTitle(normalizeMiloMCPName(effTool), rawArgs); miloTitle != "" {
			if step.Title == "" || strings.HasPrefix(step.Title, "调用工具 · ") {
				step.Title = miloTitle
			}
		} else if srv, _, isMCP := ParseMCPToolParts(effTool); isMCP {
			if step.Title == "" || strings.HasPrefix(step.Title, "调用工具 · ") {
				step.Title = "调用 " + srv
			}
		}
	}
	step.Title = SanitizeSingleLineStepTitle(step.Title, 120)

	if len(rawArgs) > 0 || len(params) > 0 || step.ToolKind == "mcp" {
		tgt, args := ExtractToolTargetAndArgs(step.ToolKind, effTool, rawArgs, params)
		if step.Target == "" && tgt != "" {
			step.Target = tgt
		}
		if len(step.ArgsSummary) == 0 && len(args) > 0 {
			step.ArgsSummary = args
		}
	}

	if step.StartedAtMs == 0 && step.Status == "running" {
		step.StartedAtMs = time.Now().UnixMilli()
	}
	return step
}

func normalizeMiloMCPName(name string) string {
	lower := strings.ToLower(strings.TrimSpace(name))
	if strings.HasPrefix(lower, "mcp__milo__") {
		return "mcp_milo_" + lower[len("mcp__milo__"):]
	}
	return lower
}

// FormatDurationMsShort formats a measured millisecond duration for compact UI pills.
func FormatDurationMsShort(ms int64) string {
	if ms <= 0 {
		return ""
	}
	if ms < 1000 {
		return fmt.Sprintf("%dms", ms)
	}
	if ms < 60_000 {
		return fmt.Sprintf("%.1fs", float64(ms)/1000.0)
	}
	secs := ms / 1000
	return fmt.Sprintf("%dm %ds", secs/60, secs%60)
}
