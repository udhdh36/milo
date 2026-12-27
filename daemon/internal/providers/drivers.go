package providers

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

type SecretConfig struct {
	APIKey       string
	BaseURL      string
	CustomModels []string
	Enabled      *bool
}

// MiloMCPConfig describes the local Milo orchestrator stdio MCP server injected into root CLI sessions.
type MiloMCPConfig struct {
	Command string
	Args    []string
	Env     map[string]string
}

// ExternalMCPServer describes a user-configured stdio MCP server auto-discovered from
// ~/.milo/mcp_servers.json, ~/.claude.json, ~/.codex/config.toml, or ~/.cursor/mcp.json.
type ExternalMCPServer struct {
	Name    string            `json:"name"`
	Command string            `json:"command"`
	Args    []string          `json:"args,omitempty"`
	Env     map[string]string `json:"env,omitempty"`
}

// CustomToolSpec declares an engine-provided tool exposed identically across OpenAI, Anthropic,
// Gemini HTTP APIs, and the Milo Bot MCP server.
type CustomToolSpec struct {
	Name          string         `json:"name"`
	Description   string         `json:"description"`
	Parameters    map[string]any `json:"parameters"`
	IsMutating    bool           `json:"isMutating,omitempty"`
	RequiresShell bool           `json:"requiresShell,omitempty"`
}

type TurnRequest struct {
	BotID              string // Internal process isolation, including background turns without MCP.
	Provider           string
	Model              string
	ReasoningEffort    string
	Permission         string
	FastMode           bool
	PlanMode           bool
	SystemPrompt       string
	Prompt             string
	Messages           []proto.TurnMessage
	Workdir            string
	UploadsDir         string
	ProviderSessionID  string
	Attachments        []proto.Attachment
	AllowFallback      bool
	FallbackModel      string
	QuickDirect        bool
	MaxTokens          int
	MiloMCP            *MiloMCPConfig
	ExternalMCPServers []ExternalMCPServer
	CustomTools        []CustomToolSpec
	ExecuteCustomTool  func(ctx context.Context, name, rawArgs string) (output string, step proto.BotProcessStep, handled bool)
}

type StreamCallbacks struct {
	// OnModelConnected fires at most once per RunTurn as soon as the model/CLI
	// connection handshake succeeds (HTTP 200 OK or CLI session/init ready).
	OnModelConnected func()
	OnTextDelta      func(delta string)
	OnThinkingDelta  func(delta string)
	OnProcessStep    func(step proto.BotProcessStep)
	// OnAttachment reports a model-produced image, video, or file attachment published during this turn.
	OnAttachment   func(att proto.Attachment)
	OnSessionBound func(providerSessionID string)
	// OnSubagentEvent reports native subagents spawned/updated by an underlying CLI
	// (e.g. Antigravity invoke_subagent or Claude Code Agent/Task).
	OnSubagentEvent func(ev SubagentEvent)
	// OnPermissionRequest asks the user to approve a tool call in APPROVAL mode. It blocks until the
	// user decides (or ctx ends) and returns true only on explicit approval. Nil means no interactive
	// approval is available, in which case such tool calls are rejected.
	OnPermissionRequest func(ctx context.Context, r PermissionRequest) bool
}

// PermissionRequest describes a tool call awaiting user approval.
type PermissionRequest struct {
	ToolName string
	ToolKind string
	Title    string
	Detail   string
	Risk     string
}

type TurnResult struct {
	FullText          string
	ThinkingText      string
	ProviderSessionID string
	ProviderUsed      string
	ModelUsed         string
	DurationMs        int64
	Steps             []proto.BotProcessStep
	Attachments       []proto.Attachment
	InputTokens       int
	OutputTokens      int
	ThoughtTokens     int
	Error             error
}

// UpsertProcessStep merges a streaming process step update by UID or appends a new step.
func UpsertProcessStep(steps []proto.BotProcessStep, incoming proto.BotProcessStep) []proto.BotProcessStep {
	if incoming.UID != "" {
		for i := range steps {
			if steps[i].UID != incoming.UID {
				continue
			}
			if incoming.Title != "" {
				steps[i].Title = incoming.Title
			}
			if incoming.Command != "" && (!strings.HasPrefix(steps[i].Command, incoming.Command) || len(incoming.Command) > len(steps[i].Command)) {
				steps[i].Command = incoming.Command
			}
			if incoming.DurationLabel != "" {
				steps[i].DurationLabel = incoming.DurationLabel
			}
			if incoming.OutputLog != "" {
				steps[i].OutputLog = incoming.OutputLog
			}
			if incoming.IsWarning {
				steps[i].IsWarning = true
			}
			if incoming.Status != "" {
				steps[i].Status = incoming.Status
			} else if incoming.DurationLabel != "" {
				steps[i].Status = InferStepStatus("", incoming.DurationLabel, steps[i].Title, steps[i].IsWarning)
			}
			if incoming.ToolKind != "" && (steps[i].ToolKind == "" || steps[i].ToolKind == "tool" || incoming.ToolKind != "tool") {
				steps[i].ToolKind = incoming.ToolKind
			}
			if incoming.ToolName != "" {
				steps[i].ToolName = incoming.ToolName
			}
			if incoming.Target != "" {
				steps[i].Target = incoming.Target
			}
			if len(incoming.ArgsSummary) > 0 {
				args := make([]proto.ProcessStepArg, len(incoming.ArgsSummary))
				copy(args, incoming.ArgsSummary)
				steps[i].ArgsSummary = args
			}
			if steps[i].StartedAtMs == 0 && incoming.StartedAtMs > 0 {
				steps[i].StartedAtMs = incoming.StartedAtMs
			}
			if incoming.DurationMs > 0 {
				steps[i].DurationMs = incoming.DurationMs
			} else if steps[i].DurationMs == 0 && steps[i].StartedAtMs > 0 && steps[i].Status != "" && steps[i].Status != "running" {
				if elapsed := time.Now().UnixMilli() - steps[i].StartedAtMs; elapsed > 0 {
					steps[i].DurationMs = elapsed
				}
			}
			if steps[i].AfterTextOffset == nil && incoming.AfterTextOffset != nil {
				v := *incoming.AfterTextOffset
				steps[i].AfterTextOffset = &v
			}
			return steps
		}
	}
	return append(steps, incoming)
}

const maxStepOutputLogRunes = 12000

var antigravityBrainRootOverride string

func clipProcessLog(s string, maxRunes int) string {
	trimmed := strings.TrimSpace(s)
	if trimmed == "" || maxRunes <= 0 {
		return ""
	}
	runes := []rune(trimmed)
	if len(runes) <= maxRunes {
		return trimmed
	}
	return string(runes[:maxRunes]) + "…"
}

func clipStepOutputLog(s string) string {
	cleaned := cleanToolOutputBoilerplate(s)
	if cleaned == "" {
		return ""
	}
	runes := []rune(cleaned)
	if len(runes) <= maxStepOutputLogRunes {
		return cleaned
	}
	const headRunes = 7200
	const tailRunes = 4700
	omitted := len(runes) - headRunes - tailRunes
	if omitted <= 0 {
		return string(runes[:maxStepOutputLogRunes]) + "…"
	}
	return string(runes[:headRunes]) + fmt.Sprintf("\n… [中间已省略 %d 字符] …\n", omitted) + string(runes[len(runes)-tailRunes:])
}

func extractToolArgsPreview(raw json.RawMessage, params map[string]any) string {
	if len(params) == 0 && len(raw) > 0 {
		var m map[string]any
		if json.Unmarshal(raw, &m) == nil {
			params = m
		}
	}
	for _, k := range []string{"CommandLine", "command", "cmd", "Path", "path", "file_path", "target_file", "Pattern", "pattern", "Query", "query", "Url", "url", "toolSummary", "description"} {
		if v, ok := params[k]; ok {
			if str, ok := v.(string); ok && strings.TrimSpace(str) != "" {
				return clipProcessLog(str, 150)
			}
		}
	}
	if len(raw) > 0 {
		return clipProcessLog(string(raw), 150)
	}
	if len(params) > 0 {
		if b, err := json.Marshal(params); err == nil {
			return clipProcessLog(string(b), 150)
		}
	}
	return ""
}

func extractTextContent(raw json.RawMessage) string {
	return extractTextContentDepth(raw, 0)
}

func extractTextContentDepth(raw json.RawMessage, depth int) string {
	if depth >= 4 {
		return ""
	}
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 {
		return ""
	}
	var s string
	if json.Unmarshal(trimmed, &s) == nil {
		return strings.TrimSpace(s)
	}
	var parts []struct {
		Text    string `json:"text"`
		Content string `json:"content"`
	}
	if json.Unmarshal(trimmed, &parts) == nil {
		var sb strings.Builder
		for _, p := range parts {
			if p.Text != "" {
				if sb.Len() > 0 {
					sb.WriteByte('\n')
				}
				sb.WriteString(p.Text)
			} else if p.Content != "" {
				if sb.Len() > 0 {
					sb.WriteByte('\n')
				}
				sb.WriteString(p.Content)
			}
		}
		return strings.TrimSpace(sb.String())
	}
	var objMap map[string]json.RawMessage
	if json.Unmarshal(trimmed, &objMap) == nil && len(objMap) > 0 {
		for _, k := range []string{"output", "result", "text", "content", "error", "message"} {
			if field, ok := objMap[k]; ok {
				if inner := extractTextContentDepth(field, depth+1); inner != "" {
					return inner
				}
			}
		}
	}
	return strings.TrimSpace(string(trimmed))
}

func unescapeFileURIPath(rawURI string) string {
	u := strings.TrimSpace(rawURI)
	u = strings.TrimRight(u, ".,;)>\"'")
	if !strings.HasPrefix(u, "file://") {
		return ""
	}
	rest := strings.TrimPrefix(u, "file://")
	if strings.HasPrefix(rest, "localhost/") {
		rest = rest[len("localhost"):]
	}
	var out []byte
	for i := 0; i < len(rest); i++ {
		if rest[i] == '%' && i+2 < len(rest) {
			hi, ok1 := fromHexNibble(rest[i+1])
			lo, ok2 := fromHexNibble(rest[i+2])
			if ok1 && ok2 {
				out = append(out, (hi<<4)|lo)
				i += 2
				continue
			}
		}
		out = append(out, rest[i])
	}
	return string(out)
}

func fromHexNibble(b byte) (byte, bool) {
	switch {
	case b >= '0' && b <= '9':
		return b - '0', true
	case b >= 'a' && b <= 'f':
		return b - 'a' + 10, true
	case b >= 'A' && b <= 'F':
		return b - 'A' + 10, true
	default:
		return 0, false
	}
}

func tryReadAntigravityTruncatedLogFile(headerLine string) string {
	idx := strings.Index(headerLine, "file:///")
	if idx < 0 {
		return ""
	}
	token := headerLine[idx:]
	if sp := strings.IndexAny(token, " \t\r\n"); sp > 0 {
		token = token[:sp]
	}
	localPath := unescapeFileURIPath(token)
	if localPath == "" {
		return ""
	}
	cleanTarget := filepath.Clean(localPath)
	brainRoot := strings.TrimSpace(antigravityBrainRootOverride)
	if brainRoot == "" {
		home, err := os.UserHomeDir()
		if err != nil || home == "" {
			return ""
		}
		brainRoot = filepath.Join(home, ".gemini", "antigravity-cli", "brain")
	}
	resolvedRoot, err := filepath.EvalSymlinks(brainRoot)
	if err != nil || resolvedRoot == "" {
		return ""
	}
	resolvedTarget, err := filepath.EvalSymlinks(cleanTarget)
	if err != nil || resolvedTarget == "" {
		return ""
	}
	rel, err := filepath.Rel(resolvedRoot, resolvedTarget)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
		return ""
	}
	f, err := os.Open(resolvedTarget)
	if err != nil {
		return ""
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil || !st.Mode().IsRegular() || st.Size() <= 0 {
		return ""
	}
	const maxFullReadBytes = 64 * 1024
	const headReadBytes = 36 * 1024
	const tailReadBytes = 24 * 1024
	size := st.Size()
	if size <= maxFullReadBytes {
		buf := make([]byte, size)
		n, _ := f.Read(buf)
		if n <= 0 {
			return ""
		}
		return stripCommandHeaderLines(string(buf[:n]))
	}
	headBuf := make([]byte, headReadBytes)
	hn, _ := f.ReadAt(headBuf, 0)
	tailBuf := make([]byte, tailReadBytes)
	tn, _ := f.ReadAt(tailBuf, size-tailReadBytes)
	combined := strings.ToValidUTF8(string(headBuf[:hn]), "") +
		fmt.Sprintf("\n… [中间已省略 %d 字节] …\n", size-int64(hn)-int64(tn)) +
		strings.ToValidUTF8(string(tailBuf[:tn]), "")
	return stripCommandHeaderLines(combined)
}

func stripCommandHeaderLines(s string) string {
	trimmed := strings.TrimSpace(s)
	if trimmed == "" {
		return ""
	}
	lines := strings.Split(strings.ReplaceAll(trimmed, "\r\n", "\n"), "\n")
	i := 0
	for i < len(lines) {
		line := strings.TrimSpace(lines[i])
		if line == "" ||
			strings.HasPrefix(line, "Created At:") ||
			strings.HasPrefix(line, "Completed At:") ||
			strings.HasPrefix(line, "The tool's output was truncated due to being too long.") ||
			strings.HasPrefix(line, "You can find the full output in a file at file://") ||
			(strings.HasPrefix(line, ".gemini/antigravity-cli/brain/") && strings.Contains(line, "output")) ||
			line == "Here is a preview with the middle of the output truncated:" ||
			line == "Command exited with code 0." ||
			line == "Command output:" {
			i++
			continue
		}
		break
	}
	if i >= len(lines) {
		return trimmed
	}
	return strings.TrimSpace(strings.Join(lines[i:], "\n"))
}

func cleanToolOutputBoilerplate(s string) string {
	trimmed := strings.TrimSpace(s)
	if trimmed == "" {
		return ""
	}
	normalized := strings.ReplaceAll(trimmed, "\r\n", "\n")
	if strings.Contains(normalized, "The tool's output was truncated due to being too long.") &&
		strings.Contains(normalized, "file:///") {
		for _, ln := range strings.SplitN(normalized, "\n", 6) {
			if strings.Contains(ln, "file:///") {
				if resolved := tryReadAntigravityTruncatedLogFile(ln); resolved != "" {
					return resolved
				}
				break
			}
		}
	}
	return stripCommandHeaderLines(normalized)
}

func resolveExistingWorkdir(preferred string) string {
	p := strings.TrimSpace(preferred)
	if p == "~" || strings.HasPrefix(p, "~/") {
		if home, err := os.UserHomeDir(); err == nil && home != "" {
			if p == "~" {
				p = home
			} else {
				p = filepath.Join(home, p[2:])
			}
		}
	}
	if p != "" {
		if st, err := os.Stat(p); err == nil && st.IsDir() {
			return p
		}
		if err := os.MkdirAll(p, 0o755); err == nil {
			if st, err2 := os.Stat(p); err2 == nil && st.IsDir() {
				return p
			}
		}
	}
	if cwd, err := os.Getwd(); err == nil && cwd != "" && cwd != "/" {
		if st, err2 := os.Stat(cwd); err2 == nil && st.IsDir() {
			return cwd
		}
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		if st, err2 := os.Stat(home); err2 == nil && st.IsDir() {
			return home
		}
	}
	return os.TempDir()
}

var (
	secretsMu       sync.RWMutex
	runtimeSecrets  = map[string]SecretConfig{}
	secretsRevision atomic.Uint64
)

func currentSecretsRevision() uint64 {
	return secretsRevision.Load()
}

func SetRuntimeSecrets(m map[string]SecretConfig) {
	secretsMu.Lock()
	runtimeSecrets = make(map[string]SecretConfig, len(m))
	for k, v := range m {
		runtimeSecrets[k] = v
	}
	secretsMu.Unlock()
	secretsRevision.Add(1)
	InvalidateBinaryCache()
}

func getRuntimeSecret(provider string) SecretConfig {
	secretsMu.RLock()
	defer secretsMu.RUnlock()
	return runtimeSecrets[provider]
}

func effectiveAPIKey(provider string, envNames ...string) string {
	if s := strings.TrimSpace(getRuntimeSecret(provider).APIKey); s != "" {
		return s
	}
	for _, k := range envNames {
		if v := strings.TrimSpace(os.Getenv(k)); v != "" {
			return v
		}
	}
	return ""
}

// cappedSafeBuffer is a goroutine-safe io.Writer that retains up to max bytes
// and silently discards any overflow so child process stderr pipes never deadlock.
type cappedSafeBuffer struct {
	mu  sync.Mutex
	buf bytes.Buffer
	max int
}

func newCappedSafeBuffer(max int) *cappedSafeBuffer {
	if max <= 0 {
		max = 16 * 1024
	}
	return &cappedSafeBuffer{max: max}
}

func (b *cappedSafeBuffer) Write(p []byte) (int, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if rem := b.max - b.buf.Len(); rem > 0 {
		if len(p) <= rem {
			b.buf.Write(p)
		} else {
			b.buf.Write(p[:rem])
		}
	}
	return len(p), nil
}

func (b *cappedSafeBuffer) WriteString(s string) {
	_, _ = b.Write([]byte(s))
}

func (b *cappedSafeBuffer) String() string {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.buf.String()
}

func setEnvDedup(env []string, key, val string) []string {
	prefix := key + "="
	for i, kv := range env {
		if strings.HasPrefix(kv, prefix) {
			env[i] = prefix + val
			return env
		}
	}
	return append(env, prefix+val)
}

func sortedNvmBinDirs(home string) []string {
	if home == "" {
		return nil
	}
	dirs, err := filepath.Glob(filepath.Join(home, ".nvm", "versions", "node", "*", "bin"))
	if err != nil || len(dirs) == 0 {
		return nil
	}
	parseVer := func(dir string) [3]int {
		verDir := filepath.Base(filepath.Dir(dir))
		verDir = strings.TrimPrefix(strings.TrimPrefix(verDir, "v"), "V")
		parts := strings.Split(verDir, ".")
		var out [3]int
		for i := 0; i < len(parts) && i < 3; i++ {
			if n, pErr := strconv.Atoi(parts[i]); pErr == nil {
				out[i] = n
			}
		}
		return out
	}
	sort.Slice(dirs, func(i, j int) bool {
		a, b := parseVer(dirs[i]), parseVer(dirs[j])
		for k := 0; k < 3; k++ {
			if a[k] != b[k] {
				return a[k] > b[k]
			}
		}
		return dirs[i] > dirs[j]
	})
	return dirs
}

const (
	binEnvCacheTTL     = 60 * time.Second
	versionCacheTTL    = 10 * time.Minute
)

type cachedBinDirsEntry struct {
	dirs []string
	exp  time.Time
}

type cachedBinaryEntry struct {
	path string
	exp  time.Time
}

type cachedVersionEntry struct {
	ver   string
	mtime int64
	size  int64
	exp   time.Time
}

var (
	binCacheMu       sync.RWMutex
	binDirsCache     = map[string]cachedBinDirsEntry{}
	findBinaryCache  = map[string]cachedBinaryEntry{}
	mergedPathCache  = map[string]cachedBinaryEntry{}
	versionCacheMu   sync.RWMutex
	versionCache     = map[string]cachedVersionEntry{}
)

// InvalidateBinaryCache clears cached PATH/binary/version discovery entries (e.g. after CLI updates or config changes).
func InvalidateBinaryCache() {
	binCacheMu.Lock()
	clear(binDirsCache)
	clear(findBinaryCache)
	clear(mergedPathCache)
	binCacheMu.Unlock()

	versionCacheMu.Lock()
	clear(versionCache)
	versionCacheMu.Unlock()
}

func commonUserBinDirs(home string) []string {
	now := time.Now()
	binCacheMu.RLock()
	if ent, ok := binDirsCache[home]; ok && now.Before(ent.exp) {
		dirs := ent.dirs
		binCacheMu.RUnlock()
		return dirs
	}
	binCacheMu.RUnlock()

	dirs := []string{
		filepath.Join(home, ".local", "bin"),
		filepath.Join(home, ".opencode", "bin"),
		"/opt/homebrew/bin",
		"/opt/homebrew/sbin",
		"/usr/local/bin",
		"/usr/local/go/bin",
		filepath.Join(home, "go", "bin"),
		filepath.Join(home, ".bun", "bin"),
		filepath.Join(home, ".cargo", "bin"),
		filepath.Join(home, ".volta", "bin"),
		filepath.Join(home, ".npm-global", "bin"),
		filepath.Join(home, ".local", "share", "pnpm"),
		filepath.Join(home, ".yarn", "bin"),
		filepath.Join(home, ".config", "yarn", "global", "node_modules", ".bin"),
		filepath.Join(home, ".local", "share", "mise", "shims"),
		filepath.Join(home, ".asdf", "shims"),
		filepath.Join(home, ".local", "share", "fnm", "aliases", "default", "bin"),
		filepath.Join(home, ".fnm", "aliases", "default", "bin"),
		"/home/linuxbrew/.linuxbrew/bin",
		"/snap/bin",
		filepath.Join(home, ".nix-profile", "bin"),
		"/nix/var/nix/profiles/default/bin",
	}
	dirs = append(dirs, sortedNvmBinDirs(home)...)
	dirs = append(dirs, "/usr/bin", "/bin", "/usr/sbin", "/sbin")

	binCacheMu.Lock()
	if len(binDirsCache) > 32 {
		clear(binDirsCache)
	}
	binDirsCache[home] = cachedBinDirsEntry{dirs: dirs, exp: now.Add(binEnvCacheTTL)}
	binCacheMu.Unlock()
	return dirs
}

func mergedEnrichedPath(home, curPath string) string {
	key := home + "\x00" + curPath
	now := time.Now()
	binCacheMu.RLock()
	if ent, ok := mergedPathCache[key]; ok && now.Before(ent.exp) {
		p := ent.path
		binCacheMu.RUnlock()
		return p
	}
	binCacheMu.RUnlock()

	extraBins := commonUserBinDirs(home)
	seen := make(map[string]struct{}, len(extraBins)+16)
	merged := make([]string, 0, len(extraBins)+16)
	// Preserve caller's active PATH precedence (e.g. active nvm/venv/conda/custom shims) first,
	// then append enriched macOS/Linux user/system bin directories for systemd/GUI environments.
	for _, p := range strings.Split(curPath, string(os.PathListSeparator)) {
		if p != "" {
			if _, ok := seen[p]; !ok {
				seen[p] = struct{}{}
				merged = append(merged, p)
			}
		}
	}
	for _, p := range extraBins {
		if p != "" {
			if _, ok := seen[p]; !ok {
				seen[p] = struct{}{}
				merged = append(merged, p)
			}
		}
	}
	res := strings.Join(merged, string(os.PathListSeparator))
	binCacheMu.Lock()
	if len(mergedPathCache) > 64 {
		clear(mergedPathCache)
	}
	mergedPathCache[key] = cachedBinaryEntry{path: res, exp: now.Add(binEnvCacheTTL)}
	binCacheMu.Unlock()
	return res
}

// EnrichedEnv returns os.Environ() augmented with common macOS/Linux user bin paths
// and stripped of nested harness variables so child CLIs spawn cleanly.
// Deliberately does NOT inject provider API keys so user terminals, scripts, sandboxes,
// and unrelated subprocesses never receive stored API credentials.
func EnrichedEnv() []string {
	home, _ := os.UserHomeDir()
	raw := os.Environ()
	out := make([]string, 0, len(raw)+4)
	curPath := ""
	for _, kv := range raw {
		if strings.HasPrefix(kv, "CLAUDECODE=") || strings.HasPrefix(kv, "CLAUDE_CODE_ENTRYPOINT=") {
			continue
		}
		if strings.HasPrefix(kv, "PATH=") {
			curPath = strings.TrimPrefix(kv, "PATH=")
			continue
		}
		out = append(out, kv)
	}
	out = setEnvDedup(out, "PATH", mergedEnrichedPath(home, curPath))
	out = setEnvDedup(out, "NO_COLOR", "1")
	out = setEnvDedup(out, "TERM", "dumb")
	return out
}

// ProviderEnrichedEnv returns EnrichedEnv() plus ONLY the API key configured for the specified provider.
func ProviderEnrichedEnv(provider string) []string {
	out := EnrichedEnv()
	switch provider {
	case "Claude":
		if k := strings.TrimSpace(getRuntimeSecret("Claude").APIKey); k != "" {
			out = setEnvDedup(out, "ANTHROPIC_API_KEY", k)
		}
	case "ChatGPT":
		if k := strings.TrimSpace(getRuntimeSecret("ChatGPT").APIKey); k != "" {
			out = setEnvDedup(out, "OPENAI_API_KEY", k)
		}
	case "Antigravity":
		if k := strings.TrimSpace(getRuntimeSecret("Antigravity").APIKey); k != "" {
			out = setEnvDedup(out, "GEMINI_API_KEY", k)
		}
	case "DeepSeek":
		if k := strings.TrimSpace(getRuntimeSecret("DeepSeek").APIKey); k != "" {
			out = setEnvDedup(out, "DEEPSEEK_API_KEY", k)
		}
	case "OpenCode":
		if k := strings.TrimSpace(getRuntimeSecret("OpenCode").APIKey); k != "" {
			out = setEnvDedup(out, "OPENCODE_API_KEY", k)
		}
	}
	return out
}

func FindBinary(name string) string {
	if strings.TrimSpace(name) == "" {
		return ""
	}
	home, _ := os.UserHomeDir()
	pathEnv := os.Getenv("PATH")
	cacheKey := home + "\x00" + pathEnv + "\x00" + name
	now := time.Now()
	binCacheMu.RLock()
	if ent, ok := findBinaryCache[cacheKey]; ok && now.Before(ent.exp) {
		p := ent.path
		binCacheMu.RUnlock()
		return p
	}
	binCacheMu.RUnlock()

	found := ""
	for _, dir := range commonUserBinDirs(home) {
		if dir == "" {
			continue
		}
		c := filepath.Join(dir, name)
		if st, err := os.Stat(c); err == nil && !st.IsDir() && (st.Mode()&0o111) != 0 {
			found = c
			break
		}
	}
	if found == "" {
		if p, err := exec.LookPath(name); err == nil {
			found = p
		}
	}

	binCacheMu.Lock()
	if len(findBinaryCache) > 256 {
		clear(findBinaryCache)
	}
	findBinaryCache[cacheKey] = cachedBinaryEntry{path: found, exp: now.Add(binEnvCacheTTL)}
	binCacheMu.Unlock()
	return found
}

func probeVersion(ctx context.Context, bin string, args ...string) string {
	if bin == "" {
		return ""
	}
	var mtime, size int64
	if st, err := os.Stat(bin); err == nil {
		mtime = st.ModTime().UnixNano()
		size = st.Size()
	}
	cacheKey := bin + "\x00" + strings.Join(args, "\x00")
	now := time.Now()
	versionCacheMu.RLock()
	if ent, ok := versionCache[cacheKey]; ok && ent.mtime == mtime && ent.size == size && now.Before(ent.exp) {
		v := ent.ver
		versionCacheMu.RUnlock()
		return v
	}
	versionCacheMu.RUnlock()

	cctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, bin, args...)
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	out, err := cmd.CombinedOutput()
	res := "installed"
	if err == nil {
		line := strings.TrimSpace(strings.Split(string(out), "\n")[0])
		if len(line) > 36 {
			line = line[:36]
		}
		if line != "" {
			res = line
		}
	}
	versionCacheMu.Lock()
	if len(versionCache) > 64 {
		clear(versionCache)
	}
	versionCache[cacheKey] = cachedVersionEntry{
		ver:   res,
		mtime: mtime,
		size:  size,
		exp:   time.Now().Add(versionCacheTTL),
	}
	versionCacheMu.Unlock()
	return res
}

var (
	catalogMu     sync.RWMutex
	cachedCatalog []proto.ModelOption
	cachedAuthMap = map[string]bool{}
)

func strPtr(v string) *string { return &v }

func fileSize(path string) int64 {
	st, err := os.Stat(path)
	if err != nil || st.IsDir() {
		return 0
	}
	return st.Size()
}

func pathExists(path string) bool {
	_, err := os.Stat(path)
	return err == nil
}

func parseReasoningEffortToken(raw string) (string, bool) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "none":
		return "NONE", true
	case "minimal":
		return "MINIMAL", true
	case "low":
		return "LOW", true
	case "medium":
		return "MEDIUM", true
	case "high":
		return "HIGH", true
	case "xhigh", "extra", "extra_high", "extra-high":
		return "XHIGH", true
	case "max":
		return "MAX", true
	case "ultra", "ultrathink":
		return "ULTRA", true
	default:
		return "", false
	}
}

func mapReasoningEffortToken(raw string) string {
	if tok, ok := parseReasoningEffortToken(raw); ok {
		return tok
	}
	return "HIGH"
}

func sortReasoningEfforts(in []string) []string {
	seen := make(map[string]bool, len(in))
	out := make([]string, 0, len(in))
	for _, raw := range in {
		if tok, ok := parseReasoningEffortToken(raw); ok && !seen[tok] {
			seen[tok] = true
			out = append(out, tok)
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		return effortRank(out[i]) < effortRank(out[j])
	})
	return out
}

// hasDefaultNoEffortFallback reports whether an unprobed offline fallback for (provider, slug, name)
// defaults to no selectable effort tiers when live CLI capability probing did not respond.
// IMPORTANT: This is ONLY used as a last-resort fallback when live probing is unavailable; it NEVER
// overrides or strips effort tiers actually reported by a live provider backend.
func hasDefaultNoEffortFallback(provider, slug, name string) bool {
	ls := strings.ToLower(strings.TrimSpace(slug))
	ln := strings.ToLower(strings.TrimSpace(name))
	if strings.Contains(ls, "orchestrator") || strings.Contains(ln, "orchestrator") {
		return true
	}
	if strings.Contains(ls, "gpt-oss-120b") || strings.Contains(ln, "gpt-oss 120b") {
		return true
	}
	if strings.EqualFold(provider, "Claude") && (strings.Contains(ls, "haiku-4-5") || strings.Contains(ls, "haiku-4.5") || ln == "claude haiku 4.5") {
		return true
	}
	return false
}

// FallbackSupportedEffortsForModel returns fallback (supportedEfforts, defaultEffort) ONLY when
// live CLI probing is unavailable or timed out before returning a model's option descriptors.
func FallbackSupportedEffortsForModel(provider, slug, name string) ([]string, string) {
	if hasDefaultNoEffortFallback(provider, slug, name) {
		return make([]string, 0), "NONE"
	}
	ls := strings.ToLower(strings.TrimSpace(slug))
	ln := strings.ToLower(strings.TrimSpace(name))
	has := func(sub string) bool {
		return strings.Contains(ls, sub) || strings.Contains(ln, sub)
	}
	switch strings.TrimSpace(provider) {
	case "Antigravity":
		switch {
		case has("neon"):
			return []string{"LOW", "MEDIUM", "HIGH", "XHIGH"}, "HIGH"
		case has("hydrogen"):
			return []string{"LOW", "MEDIUM", "HIGH", "XHIGH"}, "MEDIUM"
		case has("3.1-flash") || has("3.1 flash"):
			return []string{"NONE", "MINIMAL", "LOW", "MEDIUM", "HIGH"}, "LOW"
		case has("flash") || has("claude") || has("opus") || has("sonnet"):
			return []string{"LOW", "MEDIUM", "HIGH"}, "MEDIUM"
		default:
			return []string{"LOW", "MEDIUM", "HIGH"}, "HIGH"
		}
	case "Claude":
		switch {
		case has("opus-5") || has("opus 5") || has("fable"):
			return []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"}, "MEDIUM"
		case has("sonnet-5") || has("sonnet 5") || has("haiku-5") || has("haiku 5") || has("4-7") || has("4.7") || has("4-8") || has("4.8"):
			return []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"}, "HIGH"
		case has("sonnet-4-6") || has("sonnet 4.6"):
			return []string{"NONE", "LOW", "MEDIUM", "HIGH", "MAX"}, "HIGH"
		case has("4.6 sonnet"):
			return []string{"NONE", "LOW", "MEDIUM", "HIGH"}, "MEDIUM"
		case has("4.5 haiku"):
			return []string{"NONE", "LOW", "MEDIUM"}, "LOW"
		default:
			return []string{"LOW", "MEDIUM", "HIGH", "MAX"}, "HIGH"
		}
	case "ChatGPT":
		switch {
		case has("gpt-6") || has("gpt-5.6"):
			return []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX", "ULTRA"}, "MEDIUM"
		case has("gpt-5"):
			return []string{"LOW", "MEDIUM", "HIGH", "MAX"}, "HIGH"
		default:
			return []string{"LOW", "MEDIUM", "HIGH"}, "HIGH"
		}
	case "OpenCode":
		return []string{"NONE", "LOW", "MEDIUM", "HIGH"}, "MEDIUM"
	case "DeepSeek":
		if has("chat") || has("v3") {
			return []string{"NONE", "MEDIUM", "HIGH"}, "MEDIUM"
		}
		return []string{"MEDIUM", "HIGH", "MAX"}, "HIGH"
	default:
		return []string{"LOW", "MEDIUM", "HIGH"}, "MEDIUM"
	}
}

// isLegacyAgyPoisonedTunableModel identifies the narrow set of Antigravity tunable models that
// could have been saved with a corrupted empty SupportedEfforts slice by the pre-fix agy acp race.
// All other models across every provider that explicitly report non-nil empty SupportedEfforts ([])
// are trusted verbatim from the live backend.
func isLegacyAgyPoisonedTunableModel(provider, slug, name string) bool {
	if !strings.EqualFold(strings.TrimSpace(provider), "Antigravity") {
		return false
	}
	return !hasDefaultNoEffortFallback(provider, slug, name)
}

// SanitizeModelOption normalizes a ModelOption while 100% respecting real provider capabilities:
//  1. Never strips non-empty SupportedEfforts reported by any provider backend (even for Orchestrator/Haiku if backend offers tiers).
//  2. Preserves an explicit non-nil empty SupportedEfforts ([]) when the provider backend genuinely offers 0 effort options
//     (e.g. Orchestrator, Haiku 4.5, OpenCode models without variants, non-thinking Ollama models).
//  3. Heals nil / omitted slices via fallback and heals legacy pre-fix poisoned Antigravity tunable models.
func SanitizeModelOption(m proto.ModelOption) proto.ModelOption {
	if m.SupportedEfforts != nil && len(m.SupportedEfforts) == 0 {
		if !isLegacyAgyPoisonedTunableModel(m.Provider, m.Slug, m.Name) {
			m.SupportedEfforts = make([]string, 0)
			m.DefaultEffort = "NONE"
			return m
		}
	}
	cleaned := sortReasoningEfforts(m.SupportedEfforts)
	if len(cleaned) == 0 {
		fbEfforts, fbDef := FallbackSupportedEffortsForModel(m.Provider, m.Slug, m.Name)
		if len(fbEfforts) == 0 {
			m.SupportedEfforts = make([]string, 0)
			m.DefaultEffort = "NONE"
			return m
		}
		cleaned = append([]string(nil), fbEfforts...)
		if strings.TrimSpace(m.DefaultEffort) == "" || strings.EqualFold(m.DefaultEffort, "NONE") {
			m.DefaultEffort = fbDef
		}
	}
	m.SupportedEfforts = cleaned
	defTok, defOK := parseReasoningEffortToken(m.DefaultEffort)
	validDef := false
	if defOK {
		for _, e := range cleaned {
			if e == defTok {
				validDef = true
				break
			}
		}
	}
	if validDef {
		m.DefaultEffort = defTok
	} else {
		_, fbDef := FallbackSupportedEffortsForModel(m.Provider, m.Slug, m.Name)
		picked := ""
		for _, e := range cleaned {
			if e == fbDef {
				picked = fbDef
				break
			}
		}
		if picked == "" {
			picked = cleaned[len(cleaned)-1]
		}
		m.DefaultEffort = picked
	}
	return m
}

// SanitizeModelCatalog applies SanitizeModelOption across a full catalog slice without mutating the input backing array.
func SanitizeModelCatalog(in []proto.ModelOption) []proto.ModelOption {
	out, _ := SanitizeModelCatalogChanged(in)
	return out
}

// SanitizeModelCatalogChanged sanitizes in and reports whether any entry's SupportedEfforts or DefaultEffort changed.
func SanitizeModelCatalogChanged(in []proto.ModelOption) ([]proto.ModelOption, bool) {
	if in == nil {
		return nil, false
	}
	out := make([]proto.ModelOption, len(in))
	changed := false
	for i := range in {
		s := SanitizeModelOption(in[i])
		if s.DefaultEffort != in[i].DefaultEffort || len(s.SupportedEfforts) != len(in[i].SupportedEfforts) || (s.SupportedEfforts == nil) != (in[i].SupportedEfforts == nil) {
			changed = true
		} else {
			for j := range s.SupportedEfforts {
				if s.SupportedEfforts[j] != in[i].SupportedEfforts[j] {
					changed = true
					break
				}
			}
		}
		out[i] = s
	}
	return out, changed
}

func effortRank(e string) int {
	switch strings.ToUpper(strings.TrimSpace(e)) {
	case "NONE":
		return 0
	case "MINIMAL":
		return 1
	case "LOW":
		return 2
	case "MEDIUM":
		return 3
	case "HIGH":
		return 4
	case "XHIGH":
		return 5
	case "MAX":
		return 6
	case "ULTRA":
		return 7
	default:
		return 4
	}
}

// CoerceEffortForOption adjusts a requested effort token to one supported by opt.
// Returns "" when opt explicitly declares no tunable reasoning tiers (e.g. Orchestrator, GPT-OSS 120B, Haiku 4.5).
func CoerceEffortForOption(opt *proto.ModelOption, requested string) string {
	req := strings.ToUpper(strings.TrimSpace(requested))
	if opt == nil {
		if req == "" {
			return "HIGH"
		}
		return req
	}
	if len(opt.SupportedEfforts) == 0 {
		return ""
	}
	hasNone := false
	for _, s := range opt.SupportedEfforts {
		if strings.EqualFold(s, "NONE") {
			hasNone = true
		}
		if req != "" && strings.EqualFold(s, req) {
			return strings.ToUpper(s)
		}
	}
	if req == "" || (req == "NONE" && !hasNone) {
		if strings.TrimSpace(opt.DefaultEffort) != "" && !strings.EqualFold(opt.DefaultEffort, "NONE") {
			return strings.ToUpper(strings.TrimSpace(opt.DefaultEffort))
		}
		return strings.ToUpper(opt.SupportedEfforts[len(opt.SupportedEfforts)-1])
	}
	reqRank := effortRank(req)
	best := opt.SupportedEfforts[0]
	bestDist := 999
	for _, cand := range opt.SupportedEfforts {
		d := effortRank(cand) - reqRank
		if d < 0 {
			d = -d
		}
		if d < bestDist {
			bestDist = d
			best = cand
		}
	}
	return strings.ToUpper(best)
}

// NormalizeLegacyAgyModel strips legacy AGY effort suffixes (e.g. "gemini-4-neon-high" or "Gemini 4 Neon (Low)")
// into a base lookup key and extracted effort token while preserving canonical base models like "gpt-oss-120b-medium".
func NormalizeLegacyAgyModel(modelNameOrSlug string) (baseKey string, extractedEffort string) {
	trimmed := strings.TrimSpace(modelNameOrSlug)
	if trimmed == "" {
		return "", ""
	}
	lower := strings.ToLower(trimmed)
	if strings.Contains(lower, "gpt-oss-120b-medium") || strings.Contains(lower, "gpt-oss 120b") {
		return trimmed, ""
	}
	parenSuffixes := []struct {
		suffix string
		effort string
	}{
		{" (Low)", "LOW"},
		{" (Medium)", "MEDIUM"},
		{" (High)", "HIGH"},
		{" (XHigh)", "XHIGH"},
		{" (Extra)", "XHIGH"},
		{" (Max)", "MAX"},
	}
	for _, ps := range parenSuffixes {
		if len(trimmed) > len(ps.suffix) && strings.EqualFold(trimmed[len(trimmed)-len(ps.suffix):], ps.suffix) {
			return strings.TrimSpace(trimmed[:len(trimmed)-len(ps.suffix)]), ps.effort
		}
	}
	slugSuffixes := []struct {
		suffix string
		effort string
	}{
		{"-xhigh", "XHIGH"},
		{"-high", "HIGH"},
		{"-medium", "MEDIUM"},
		{"-low", "LOW"},
		{"-max", "MAX"},
	}
	for _, ss := range slugSuffixes {
		if len(lower) > len(ss.suffix) && strings.HasSuffix(lower, ss.suffix) {
			return trimmed[:len(trimmed)-len(ss.suffix)], ss.effort
		}
	}
	return trimmed, ""
}

func resolveCodexHomeDir(home string) string {
	if env := strings.TrimSpace(os.Getenv("CODEX_HOME")); env != "" {
		return env
	}
	return filepath.Join(home, ".codex")
}

func readCodexDefaultSlug(home string) string {
	raw, err := os.ReadFile(filepath.Join(resolveCodexHomeDir(home), "config.toml"))
	if err != nil {
		return ""
	}
	for _, line := range strings.Split(string(raw), "\n") {
		tr := strings.TrimSpace(line)
		if tr == "" || strings.HasPrefix(tr, "#") {
			continue
		}
		if strings.HasPrefix(tr, "[") {
			break
		}
		if strings.HasPrefix(tr, "model") {
			k, v, ok := strings.Cut(tr, "=")
			if ok && strings.TrimSpace(k) == "model" {
				val := strings.TrimSpace(v)
				val = strings.Trim(val, `"'`)
				return strings.TrimSpace(val)
			}
		}
	}
	return ""
}

func discoverCodexModels(home string, ok bool) []proto.ModelOption {
	defSlug := readCodexDefaultSlug(home)
	raw, err := os.ReadFile(filepath.Join(resolveCodexHomeDir(home), "models_cache.json"))
	if err == nil && len(raw) > 0 {
		var cache struct {
			Models []struct {
				Slug                     string `json:"slug"`
				DisplayName              string `json:"display_name"`
				Visibility               string `json:"visibility"`
				ContextWindow            int    `json:"context_window"`
				DefaultReasoningLevel    string `json:"default_reasoning_level"`
				SupportedReasoningLevels []struct {
					Effort string `json:"effort"`
				} `json:"supported_reasoning_levels"`
				AdditionalSpeedTiers []string `json:"additional_speed_tiers"`
			} `json:"models"`
		}
		if json.Unmarshal(raw, &cache) == nil && len(cache.Models) > 0 {
			var list []proto.ModelOption
			for _, m := range cache.Models {
				if m.Visibility != "" && m.Visibility != "list" {
					continue
				}
				if strings.TrimSpace(m.Slug) == "" {
					continue
				}
				effSeen := map[string]bool{}
				var efforts []string
				for _, rl := range m.SupportedReasoningLevels {
					if e, okTok := parseReasoningEffortToken(rl.Effort); okTok && !effSeen[e] {
						effSeen[e] = true
						efforts = append(efforts, e)
					}
				}
				efforts = sortReasoningEfforts(efforts)
				if len(efforts) == 0 {
					efforts, _ = FallbackSupportedEffortsForModel("ChatGPT", m.Slug, m.DisplayName)
				}
				defEff, defOK := parseReasoningEffortToken(m.DefaultReasoningLevel)
				if !defOK || !effSeen[defEff] {
					defEff = efforts[len(efforts)/2]
				}
				fast := false
				for _, tier := range m.AdditionalSpeedTiers {
					if strings.EqualFold(tier, "fast") {
						fast = true
						break
					}
				}
				ctxWin := m.ContextWindow
				if ctxWin <= 0 {
					ctxWin = 256_000
				}
				name := strings.TrimSpace(m.DisplayName)
				if name == "" {
					name = m.Slug
				}
				tag := "Codex CLI"
				if !ok {
					tag = "需先登录 codex"
				} else if m.Slug == defSlug {
					tag = "默认主力"
				} else if fast {
					tag = "支持极速"
				}
				var fastHint *string
				if fast {
					fastHint = strPtr("Codex Priority 优先算力通道，约 2x 响应速度")
				}
				opt := proto.ModelOption{
					Provider:            "ChatGPT",
					Slug:                m.Slug,
					Name:                name,
					Tag:                 tag,
					ContextWindowTokens: ctxWin,
					SupportedEfforts:    efforts,
					DefaultEffort:       defEff,
					SupportsFastMode:    fast,
					FastModeHint:        fastHint,
				}
				if m.Slug == defSlug {
					list = append([]proto.ModelOption{opt}, list...)
				} else {
					list = append(list, opt)
				}
			}
			if len(list) > 32 {
				list = list[:32]
			}
			if len(list) > 0 {
				return list
			}
		}
	}

	tag := "OpenAI API"
	if !ok {
		tag = "需先登录 codex"
	}
	return []proto.ModelOption{
		{
			Provider:            "ChatGPT",
			Slug:                "gpt-4.1",
			Name:                "GPT-4.1",
			Tag:                 tag,
			ContextWindowTokens: 256_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH"},
			DefaultEffort:       "MEDIUM",
		},
		{
			Provider:            "ChatGPT",
			Slug:                "o4-mini",
			Name:                "o4-mini",
			Tag:                 tag,
			ContextWindowTokens: 200_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH"},
			DefaultEffort:       "HIGH",
		},
	}
}

type t3ProviderCache struct {
	Models []struct {
		Slug         string `json:"slug"`
		Name         string `json:"name"`
		IsDefault    bool   `json:"isDefault"`
		Capabilities struct {
			OptionDescriptors []struct {
				ID                   string   `json:"id"`
				Type                 string   `json:"type"`
				CurrentValue         string   `json:"currentValue"`
				PromptInjectedValues []string `json:"promptInjectedValues"`
				Options              []struct {
					ID        string `json:"id"`
					Label     string `json:"label"`
					IsDefault bool   `json:"isDefault"`
				} `json:"options"`
			} `json:"optionDescriptors"`
		} `json:"capabilities"`
	} `json:"models"`
}

func readT3ProviderCache(home, cacheName string) (t3ProviderCache, bool) {
	var cache t3ProviderCache
	raw, err := os.ReadFile(filepath.Join(home, ".t3", "caches", cacheName))
	if err != nil || len(raw) == 0 {
		return cache, false
	}
	if json.Unmarshal(raw, &cache) != nil || len(cache.Models) == 0 {
		return cache, false
	}
	return cache, true
}

func appendUniqueEffort(list []string, seen map[string]bool, tok string) []string {
	if tok == "" || seen[tok] {
		return list
	}
	seen[tok] = true
	return append(list, tok)
}

func discoverAgyModels(home, agyBin string, ok bool) []proto.ModelOption {
	tag := func(base string) string {
		if !ok {
			return "需先登录或配置 Gemini Key"
		}
		return base
	}
	if cache, okCache := readT3ProviderCache(home, "antigravity.json"); okCache {
		var out []proto.ModelOption
		for _, m := range cache.Models {
			slug := strings.TrimSpace(m.Slug)
			name := strings.TrimSpace(m.Name)
			if slug == "" || name == "" {
				continue
			}
			efforts := make([]string, 0)
			defEff := "NONE"
			foundTL := false
			for _, od := range m.Capabilities.OptionDescriptors {
				if od.ID != "thought_level" {
					continue
				}
				foundTL = true
				seen := map[string]bool{}
				for _, opt := range od.Options {
					if tok, okTok := parseReasoningEffortToken(opt.ID); okTok {
						efforts = appendUniqueEffort(efforts, seen, tok)
					}
				}
				efforts = sortReasoningEfforts(efforts)
				if len(efforts) > 0 {
					if curTok, okTok := parseReasoningEffortToken(od.CurrentValue); okTok && seen[curTok] {
						defEff = curTok
					} else {
						defEff = efforts[len(efforts)-1]
					}
				}
				break
			}
			if !foundTL {
				efforts, defEff = FallbackSupportedEffortsForModel("Antigravity", slug, name)
			} else if len(efforts) == 0 {
				efforts = make([]string, 0)
				defEff = "NONE"
			}
			out = append(out, SanitizeModelOption(proto.ModelOption{
				Provider:            "Antigravity",
				Slug:                slug,
				Name:                name,
				Tag:                 tag(agyTagForSlug(slug, m.IsDefault)),
				ContextWindowTokens: 1_000_000,
				SupportedEfforts:    efforts,
				DefaultEffort:       defEff,
			}))
		}
		if len(out) > 0 {
			return out
		}
	}

	return []proto.ModelOption{
		{
			Provider:            "Antigravity",
			Slug:                "gemini-4-neon",
			Name:                "Gemini 4 Neon",
			Tag:                 tag("默认主力"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH", "XHIGH"},
			DefaultEffort:       "HIGH",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-4-carbon",
			Name:                "Gemini 4 Carbon",
			Tag:                 tag("AGY CLI"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH"},
			DefaultEffort:       "HIGH",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-4-argon",
			Name:                "Gemini 4 Argon",
			Tag:                 tag("AGY CLI"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH"},
			DefaultEffort:       "HIGH",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-4-hydrogen",
			Name:                "Gemini 4 Hydrogen",
			Tag:                 tag("旗舰多模态"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH", "XHIGH"},
			DefaultEffort:       "MEDIUM",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-pro-orchestrator-neon",
			Name:                "Orchestrator (Neon)",
			Tag:                 tag("多智能体编排"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    make([]string, 0),
			DefaultEffort:       "NONE",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-pro-orchestrator",
			Name:                "Orchestrator (Carbon)",
			Tag:                 tag("多智能体编排"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    make([]string, 0),
			DefaultEffort:       "NONE",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-pro-orchestrator-argon",
			Name:                "Orchestrator (Argon)",
			Tag:                 tag("多智能体编排"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    make([]string, 0),
			DefaultEffort:       "NONE",
		},
		{
			Provider:            "Antigravity",
			Slug:                "gemini-3.8-flash",
			Name:                "Gemini 3.8 Flash",
			Tag:                 tag("高并发极速"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH"},
			DefaultEffort:       "MEDIUM",
		},
	}
}

func agyTagForSlug(slug string, isDefault bool) string {
	lower := strings.ToLower(slug)
	switch {
	case isDefault:
		return "默认主力"
	case strings.Contains(lower, "orchestrator"):
		return "多智能体编排"
	case strings.Contains(lower, "neon") || strings.Contains(lower, "hydrogen"):
		return "旗舰多模态"
	case strings.Contains(lower, "flash"):
		return "高并发极速"
	case strings.Contains(lower, "claude") || strings.Contains(lower, "gpt"):
		return "跨引擎路由"
	default:
		return "AGY CLI"
	}
}

func formatOpenCodeModelName(slug string) string {
	switch slug {
	case "opencode/deepseek-v4.1-flash-free":
		return "DeepSeek V4.1 Flash"
	case "opencode/mimo-v2.6-flash-free":
		return "MiMo V2.6 Flash"
	case "opencode/nemotron-3.5-super-vl-free":
		return "Nemotron 3.5 Super VL"
	case "opencode/nemotron-3.5-lightning-free":
		return "Nemotron 3.5 Lightning"
	case "opencode/hy4-flash-free":
		return "HY4 Flash"
	case "opencode/flint-40b-free":
		return "Flint 40B"
	case "opencode/beam-free":
		return "Beam"
	case "opencode/big-pickle":
		return "Big Pickle"
	}
	trimmed := slug
	if _, after, ok := strings.Cut(trimmed, "/"); ok {
		trimmed = after
	}
	trimmed = strings.TrimSuffix(trimmed, "-free")
	parts := strings.Split(trimmed, "-")
	for i, p := range parts {
		if p == "" {
			continue
		}
		if p == "vl" || p == "ai" {
			parts[i] = strings.ToUpper(p)
		} else if p[0] == 'v' && len(p) > 1 && p[1] >= '0' && p[1] <= '9' {
			parts[i] = "V" + p[1:]
		} else if p[0] >= 'a' && p[0] <= 'z' {
			parts[i] = strings.ToUpper(p[:1]) + p[1:]
		}
	}
	return strings.Join(parts, " ")
}

func openCodePriority(slug string) int {
	l := strings.ToLower(slug)
	switch {
	case strings.Contains(l, "deepseek"):
		return 0
	case strings.Contains(l, "mimo"):
		return 1
	case strings.Contains(l, "nemotron"):
		return 2
	default:
		return 3
	}
}

func parseOpenCodeVerboseModels(raw string) []proto.ModelOption {
	type ocVerboseObj struct {
		ID     string `json:"id"`
		Name   string `json:"name"`
		Status string `json:"status"`
		Limit  struct {
			Context int `json:"context"`
			Input   int `json:"input"`
		} `json:"limit"`
		Variants map[string]struct {
			ReasoningEffort string `json:"reasoningEffort"`
		} `json:"variants"`
	}

	var entries []struct {
		slug string
		obj  ocVerboseObj
	}
	seen := map[string]bool{}
	var curSlug string
	var buf strings.Builder
	flush := func() {
		if curSlug == "" || buf.Len() == 0 {
			return
		}
		var obj ocVerboseObj
		if json.Unmarshal([]byte(buf.String()), &obj) == nil {
			if obj.Status != "" && !strings.EqualFold(obj.Status, "active") && !strings.EqualFold(obj.Status, "beta") {
				return
			}
			if !seen[curSlug] {
				seen[curSlug] = true
				entries = append(entries, struct {
					slug string
					obj  ocVerboseObj
				}{slug: curSlug, obj: obj})
			}
		}
	}

	for _, rawLine := range strings.Split(raw, "\n") {
		trimmed := strings.TrimSpace(rawLine)
		if curSlug == "" {
			if trimmed != "" && strings.Contains(trimmed, "/") && !strings.HasPrefix(trimmed, "{") && !strings.ContainsAny(trimmed, " \t\x1b") {
				curSlug = trimmed
				buf.Reset()
			}
			continue
		}
		if buf.Len() == 0 && trimmed == "" {
			continue
		}
		if buf.Len() > 0 && !strings.HasPrefix(rawLine, " ") && !strings.HasPrefix(rawLine, "\t") && !strings.HasPrefix(trimmed, "{") && !strings.HasPrefix(trimmed, "}") && strings.Contains(trimmed, "/") && !strings.ContainsAny(trimmed, " \t\x1b") {
			flush()
			curSlug = trimmed
			buf.Reset()
			continue
		}
		buf.WriteString(rawLine)
		buf.WriteByte('\n')
		if strings.TrimRight(rawLine, "\r") == "}" {
			flush()
			curSlug = ""
			buf.Reset()
		}
	}
	flush()

	sort.SliceStable(entries, func(i, j int) bool {
		pi, pj := openCodePriority(entries[i].slug), openCodePriority(entries[j].slug)
		if pi != pj {
			return pi < pj
		}
		return entries[i].slug < entries[j].slug
	})

	out := make([]proto.ModelOption, 0, len(entries))
	for _, e := range entries {
		tag := "OpenCode"
		if strings.HasSuffix(strings.ToLower(e.slug), "-free") {
			tag = "免费直连"
		}
		name := strings.TrimSpace(e.obj.Name)
		if name == "" {
			name = formatOpenCodeModelName(e.slug)
		} else {
			name = strings.TrimSuffix(name, " Free")
			name = strings.TrimSuffix(name, " free")
			name = strings.TrimSpace(name)
		}
		ctxWin := e.obj.Limit.Context
		if ctxWin <= 0 {
			ctxWin = e.obj.Limit.Input
		}
		if ctxWin <= 0 {
			ctxWin = 128_000
		}
		var rawEfforts []string
		for k, v := range e.obj.Variants {
			cand := strings.TrimSpace(v.ReasoningEffort)
			if cand == "" {
				cand = k
			}
			if tok, okTok := parseReasoningEffortToken(cand); okTok {
				rawEfforts = append(rawEfforts, tok)
			}
		}
		efforts := sortReasoningEfforts(rawEfforts)
		defEff := "NONE"
		if len(efforts) > 0 {
			defEff = efforts[len(efforts)/2]
			for _, eff := range efforts {
				if eff == "MEDIUM" || eff == "HIGH" {
					defEff = eff
					break
				}
			}
		} else {
			efforts = make([]string, 0)
		}
		out = append(out, SanitizeModelOption(proto.ModelOption{
			Provider:            "OpenCode",
			Slug:                e.slug,
			Name:                name,
			Tag:                 tag,
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
		}))
	}
	return out
}

type openCodeConfigModelMeta struct {
	Name    string
	Context int
}

func readOpenCodeConfigModelMeta(home string) map[string]openCodeConfigModelMeta {
	out := map[string]openCodeConfigModelMeta{}
	if home == "" {
		return out
	}
	for _, fn := range []string{"opencode.jsonc", "opencode.json"} {
		raw, err := os.ReadFile(filepath.Join(home, ".config", "opencode", fn))
		if err != nil || len(raw) == 0 {
			continue
		}
		var cfg struct {
			Provider map[string]struct {
				Models map[string]struct {
					Name  string `json:"name"`
					Limit struct {
						Context int `json:"context"`
						Input   int `json:"input"`
					} `json:"limit"`
				} `json:"models"`
			} `json:"provider"`
		}
		if json.Unmarshal(raw, &cfg) != nil {
			continue
		}
		for provKey, provCfg := range cfg.Provider {
			for modelKey, mCfg := range provCfg.Models {
				full := strings.ToLower(strings.TrimSpace(provKey) + "/" + strings.TrimSpace(modelKey))
				ctx := mCfg.Limit.Context
				if ctx <= 0 {
					ctx = mCfg.Limit.Input
				}
				out[full] = openCodeConfigModelMeta{
					Name:    strings.TrimSpace(mCfg.Name),
					Context: ctx,
				}
			}
		}
		if len(out) > 0 {
			break
		}
	}
	return out
}

func discoverOpenCodeModels(ctx context.Context, bin string) ([]proto.ModelOption, bool) {
	if bin == "" {
		return nil, false
	}
	home, _ := os.UserHomeDir()
	cfgMeta := readOpenCodeConfigModelMeta(home)
	// Primary path: `opencode models --verbose` emits every real active model with exact limit.context and variants.
	cctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	cmd := exec.CommandContext(cctx, bin, "models", "--verbose")
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	out, err := cmd.Output()
	cancel()
	if err == nil && len(out) > 0 {
		if parsed := parseOpenCodeVerboseModels(string(out)); len(parsed) > 0 {
			for i := range parsed {
				if meta, okM := cfgMeta[strings.ToLower(parsed[i].Slug)]; okM {
					if meta.Name != "" {
						parsed[i].Name = meta.Name
					}
					if meta.Context > 0 {
						parsed[i].ContextWindowTokens = meta.Context
					}
				}
			}
			return parsed, true
		}
	}

	// Fallback path for opencode CLI versions without `--verbose` (e.g. opencode v2.4.x)
	var ocSlugs []string
	cctx2, cancel2 := context.WithTimeout(ctx, 8*time.Second)
	cmd2 := exec.CommandContext(cctx2, bin, "models")
	cmd2.Env = EnrichedEnv()
	cmd2.Stdin = nil
	out2, err2 := cmd2.Output()
	cancel2()
	if err2 == nil {
		seen := map[string]bool{}
		for _, rawLine := range strings.Split(string(out2), "\n") {
			line := strings.TrimSpace(rawLine)
			if line == "" || strings.ContainsAny(line, " \t\x1b") {
				continue
			}
			if strings.Contains(line, "/") && !seen[line] {
				seen[line] = true
				ocSlugs = append(ocSlugs, line)
			}
		}
	}
	sort.SliceStable(ocSlugs, func(i, j int) bool {
		pi, pj := openCodePriority(ocSlugs[i]), openCodePriority(ocSlugs[j])
		if pi != pj {
			return pi < pj
		}
		return ocSlugs[i] < ocSlugs[j]
	})
	var models []proto.ModelOption
	for _, slug := range ocSlugs {
		tag := "OpenCode"
		if strings.HasSuffix(slug, "-free") {
			tag = "免费直连"
		}
		name := formatOpenCodeModelName(slug)
		ctxWin := 200_000
		if meta, okM := cfgMeta[strings.ToLower(slug)]; okM {
			if meta.Name != "" {
				name = meta.Name
			}
			if meta.Context > 0 {
				ctxWin = meta.Context
			}
		}
		models = append(models, proto.ModelOption{
			Provider:            "OpenCode",
			Slug:                slug,
			Name:                name,
			Tag:                 tag,
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    make([]string, 0),
			DefaultEffort:       "NONE",
		})
	}
	if len(models) == 0 {
		// Binary is installed on host; if `opencode models` timed out under heavy cold-start CPU contention,
		// still expose OpenCode CLI as installed using its built-in free routing defaults until next refresh.
		models = []proto.ModelOption{
			{
				Provider:            "OpenCode",
				Slug:                "opencode/deepseek-v4.1-flash-free",
				Name:                "DeepSeek V4.1 Flash",
				Tag:                 "免费直连",
				ContextWindowTokens: 200_000,
				SupportedEfforts:    []string{"LOW", "HIGH", "MAX"},
				DefaultEffort:       "HIGH",
			},
			{
				Provider:            "OpenCode",
				Slug:                "opencode/big-pickle",
				Name:                "Big Pickle",
				Tag:                 "OpenCode",
				ContextWindowTokens: 200_000,
				SupportedEfforts:    make([]string, 0),
				DefaultEffort:       "NONE",
			},
		}
	}
	return models, true
}

func discoverDeepSeekModels(apiKey string) ([]proto.ModelOption, bool) {
	if apiKey != "" {
		return []proto.ModelOption{
			{
				Provider:            "DeepSeek",
				Slug:                "deepseek-reasoner",
				Name:                "DeepSeek Reasoner",
				Tag:                 "官方 API",
				ContextWindowTokens: 128_000,
				SupportedEfforts:    []string{"MEDIUM", "HIGH", "MAX"},
				DefaultEffort:       "HIGH",
			},
			{
				Provider:            "DeepSeek",
				Slug:                "deepseek-chat",
				Name:                "DeepSeek Chat",
				Tag:                 "官方 API",
				ContextWindowTokens: 128_000,
				SupportedEfforts:    []string{"NONE", "MEDIUM", "HIGH"},
				DefaultEffort:       "MEDIUM",
			},
		}, true
	}
	return []proto.ModelOption{
		{
			Provider:            "DeepSeek",
			Slug:                "deepseek-reasoner",
			Name:                "DeepSeek Reasoner",
			Tag:                 "需配置 API Key",
			ContextWindowTokens: 128_000,
			SupportedEfforts:    []string{"MEDIUM", "HIGH", "MAX"},
			DefaultEffort:       "HIGH",
		},
	}, false
}

func discoverClaudeModels(home string, ok bool) []proto.ModelOption {
	tag := func(base string) string {
		if !ok {
			return "需先登录或配置 API Key"
		}
		return base
	}
	if cache, okCache := readT3ProviderCache(home, "claudeAgent.json"); okCache {
		var out []proto.ModelOption
		for _, m := range cache.Models {
			slug := strings.TrimSpace(m.Slug)
			name := strings.TrimSpace(m.Name)
			if slug == "" || name == "" {
				continue
			}
			efforts := make([]string, 0)
			defEff := "NONE"
			supportsFast := false
			for _, od := range m.Capabilities.OptionDescriptors {
				switch od.ID {
				case "effort":
					injected := map[string]bool{}
					for _, piv := range od.PromptInjectedValues {
						injected[strings.ToLower(strings.TrimSpace(piv))] = true
					}
					seen := map[string]bool{}
					for _, opt := range od.Options {
						if injected[strings.ToLower(strings.TrimSpace(opt.ID))] {
							continue
						}
						tok, okTok := parseReasoningEffortToken(opt.ID)
						if !okTok {
							continue
						}
						efforts = appendUniqueEffort(efforts, seen, tok)
						if opt.IsDefault {
							defEff = tok
						}
					}
					efforts = sortReasoningEfforts(efforts)
					if len(efforts) > 0 && (defEff == "NONE" && !seen["NONE"]) {
						if curTok, okTok := parseReasoningEffortToken(od.CurrentValue); okTok && seen[curTok] {
							defEff = curTok
						} else {
							defEff = efforts[len(efforts)-1]
						}
					}
				case "fastMode":
					supportsFast = true
				}
			}
			if len(efforts) == 0 {
				efforts, defEff = FallbackSupportedEffortsForModel("Claude", slug, name)
			}
			baseTag := "Claude CLI"
			if m.IsDefault {
				baseTag = "旗舰深度"
			} else if supportsFast {
				baseTag = "支持极速"
			}
			var fastHint *string
			if supportsFast {
				fastHint = strPtr("Claude 极速输出通道")
			}
			out = append(out, SanitizeModelOption(proto.ModelOption{
				Provider:            "Claude",
				Slug:                slug,
				Name:                name,
				Tag:                 tag(baseTag),
				ContextWindowTokens: fallbackClaudeContextWindow(slug),
				SupportedEfforts:    efforts,
				DefaultEffort:       defEff,
				SupportsFastMode:    supportsFast,
				FastModeHint:        fastHint,
			}))
		}
		if len(out) > 0 {
			return out
		}
	}
	return []proto.ModelOption{
		{
			Provider:            "Claude",
			Slug:                "claude-opus-5-5",
			Name:                "Claude Opus 5.5",
			Tag:                 tag("默认主力"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"},
			DefaultEffort:       "HIGH",
			SupportsFastMode:    true,
			FastModeHint:        strPtr("Claude 极速输出通道"),
		},
		{
			Provider:            "Claude",
			Slug:                "claude-sonnet-5-5",
			Name:                "Claude Sonnet 5.5",
			Tag:                 tag("主力推荐"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"},
			DefaultEffort:       "HIGH",
		},
		{
			Provider:            "Claude",
			Slug:                "claude-fable-5-2",
			Name:                "Claude Fable 5.2",
			Tag:                 tag("支持极速"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"},
			DefaultEffort:       "HIGH",
			SupportsFastMode:    true,
			FastModeHint:        strPtr("Claude 极速输出通道"),
		},
		{
			Provider:            "Claude",
			Slug:                "claude-haiku-5-5",
			Name:                "Claude Haiku 5.5",
			Tag:                 tag("主力推荐"),
			ContextWindowTokens: 1_000_000,
			SupportedEfforts:    []string{"LOW", "MEDIUM", "HIGH", "XHIGH", "MAX"},
			DefaultEffort:       "HIGH",
		},
	}
}

// ProbeSubscriptions concurrently detects authenticated agent CLIs/API keys and returns subscription statuses.
func ProbeSubscriptions(ctx context.Context, prev []proto.ProviderSubscription) []proto.ProviderSubscription {
	subs, _ := ProbeSubscriptionsAndCatalog(ctx, prev)
	return subs
}

// ProbeModelCatalog probes and returns live model options across all host providers.
func ProbeModelCatalog(ctx context.Context) []proto.ModelOption {
	_, catalog := ProbeSubscriptionsAndCatalog(ctx, nil)
	return catalog
}

// CachedModelCatalog returns the last discovered model catalog without blocking on subprocesses.
func CachedModelCatalog() []proto.ModelOption {
	catalogMu.RLock()
	defer catalogMu.RUnlock()
	return append([]proto.ModelOption(nil), cachedCatalog...)
}

// SeedModelCatalogIfEmpty primes cachedCatalog from persisted disk state before the async probe completes.
func SeedModelCatalogIfEmpty(cat []proto.ModelOption) {
	if len(cat) == 0 {
		return
	}
	sanitized := SanitizeModelCatalog(cat)
	catalogMu.Lock()
	if len(cachedCatalog) == 0 {
		cachedCatalog = append([]proto.ModelOption(nil), sanitized...)
	}
	catalogMu.Unlock()
}

// ResolveModelOption returns the matching ModelOption in cachedCatalog for (provider, modelNameOrSlug).
func ResolveModelOption(provider, modelNameOrSlug string) *proto.ModelOption {
	catalogMu.RLock()
	cat := append([]proto.ModelOption(nil), cachedCatalog...)
	catalogMu.RUnlock()

	q := strings.TrimSpace(modelNameOrSlug)
	var firstForProv *proto.ModelOption
	var firstHealthyForProv *proto.ModelOption
	for i := range cat {
		m := &cat[i]
		if provider != "" && m.Provider != provider {
			continue
		}
		if firstForProv == nil {
			firstForProv = m
		}
		if firstHealthyForProv == nil && !strings.Contains(m.Tag, "周额度 0%") {
			firstHealthyForProv = m
		}
		if q != "" && (strings.EqualFold(m.Name, q) || strings.EqualFold(m.Slug, q)) {
			cp := *m
			return &cp
		}
	}
	if q != "" && (provider == "" || provider == "Antigravity") {
		if baseKey, _ := NormalizeLegacyAgyModel(q); baseKey != "" && !strings.EqualFold(baseKey, q) {
			for i := range cat {
				m := &cat[i]
				if provider != "" && m.Provider != provider {
					continue
				}
				if strings.EqualFold(m.Name, baseKey) || strings.EqualFold(m.Slug, baseKey) {
					cp := *m
					return &cp
				}
			}
		}
	}
	if firstHealthyForProv != nil {
		cp := *firstHealthyForProv
		return &cp
	}
	if firstForProv != nil {
		cp := *firstForProv
		return &cp
	}
	return nil
}

// ResolveModelSlug maps a UI model display name or legacy seed name to the real CLI slug and display name.
func ResolveModelSlug(provider, modelNameOrSlug string) (slug string, displayName string) {
	if opt := ResolveModelOption(provider, modelNameOrSlug); opt != nil {
		s := opt.Slug
		if s == "" {
			s = opt.Name
		}
		return s, opt.Name
	}

	q := strings.TrimSpace(modelNameOrSlug)
	lower := strings.ToLower(q)
	switch provider {
	case "Claude":
		if strings.HasPrefix(lower, "claude-") {
			return q, formatClaudeSlugDisplayName(q)
		}
		if strings.Contains(lower, "fable") {
			return "fable", "Claude Fable 5.2"
		}
		if strings.Contains(lower, "haiku") {
			if strings.Contains(lower, "4.5") || strings.Contains(lower, "4-5") {
				return "claude-haiku-4-5-20251001", "Claude Haiku 4.5"
			}
			return "haiku", "Claude Haiku 5.5"
		}
		if strings.Contains(lower, "opus") {
			return "opus", "Claude Opus 5.5"
		}
		if m := mapClaudeModel(q); m != "" {
			return m, q
		}
		return "sonnet", "Claude Sonnet 5.5"
	case "ChatGPT":
		if q != "" {
			return q, q
		}
		return "gpt-5.4", "GPT-5.4"
	case "Antigravity":
		if strings.Contains(lower, "flash") {
			return "gemini-3.8-flash", "Gemini 3.8 Flash"
		}
		if q != "" {
			baseKey, _ := NormalizeLegacyAgyModel(q)
			if baseKey != "" {
				return baseKey, baseKey
			}
			return q, q
		}
		return "gemini-4-neon", "Gemini 4 Neon"
	case "OpenCode":
		if strings.Contains(q, "/") {
			return q, formatOpenCodeModelName(q)
		}
		return "opencode/deepseek-v4.1-flash-free", "DeepSeek V4.1 Flash"
	case "DeepSeek":
		if strings.Contains(q, "/") {
			return q, formatOpenCodeModelName(q)
		}
		if strings.Contains(lower, "chat") || strings.Contains(lower, "v3") {
			return "deepseek-chat", "DeepSeek Chat"
		}
		return "deepseek-reasoner", "DeepSeek Reasoner"
	}
	return q, q
}

func parseOllamaShowMetadata(raw []byte, modelName string) (ctxWin int, efforts []string, defEff string) {
	ctxWin = 0
	efforts = make([]string, 0)
	defEff = "NONE"
	if len(raw) == 0 {
		return ctxWin, efforts, defEff
	}
	var payload struct {
		Capabilities []string       `json:"capabilities"`
		ModelInfo    map[string]any `json:"model_info"`
	}
	if json.Unmarshal(raw, &payload) != nil {
		return ctxWin, efforts, defEff
	}
	for k, v := range payload.ModelInfo {
		if strings.HasSuffix(strings.ToLower(k), ".context_length") || strings.EqualFold(k, "context_length") {
			switch num := v.(type) {
			case float64:
				if int(num) > ctxWin {
					ctxWin = int(num)
				}
			}
		}
	}
	supportsThinking := false
	for _, capStr := range payload.Capabilities {
		if strings.EqualFold(strings.TrimSpace(capStr), "thinking") {
			supportsThinking = true
			break
		}
	}
	if !supportsThinking {
		low := strings.ToLower(modelName)
		if strings.Contains(low, "deepseek-r1") || strings.Contains(low, "qwq") || strings.Contains(low, "qwen3") {
			supportsThinking = true
		}
	}
	if supportsThinking {
		efforts = []string{"LOW", "MEDIUM", "HIGH"}
		defEff = "MEDIUM"
	}
	return ctxWin, efforts, defEff
}

func probeOllamaModels(ctx context.Context, baseURL string) ([]proto.ModelOption, string, bool) {
	u := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if u == "" {
		u = strings.TrimRight(strings.TrimSpace(os.Getenv("OLLAMA_HOST")), "/")
	}
	if u == "" {
		u = "http://127.0.0.1:11434"
	} else if !strings.HasPrefix(u, "http://") && !strings.HasPrefix(u, "https://") {
		u = "http://" + u
	}
	cctx, cancel := context.WithTimeout(ctx, 450*time.Millisecond)
	defer cancel()
	req, reqErr := http.NewRequestWithContext(cctx, http.MethodGet, u+"/api/tags", nil)
	if reqErr != nil {
		return nil, u, false
	}
	ollamaClient := pooledHTTPClient(450*time.Millisecond, u+"/api/tags")
	resp, err := ollamaClient.Do(req)
	if err != nil {
		return nil, u, false
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return nil, u, false
	}
	var payload struct {
		Models []struct {
			Name string `json:"name"`
		} `json:"models"`
	}
	if json.NewDecoder(resp.Body).Decode(&payload) != nil || len(payload.Models) == 0 {
		return nil, u, false
	}
	var names []string
	for _, m := range payload.Models {
		if strings.TrimSpace(m.Name) != "" {
			names = append(names, strings.TrimSpace(m.Name))
		}
	}
	if len(names) == 0 {
		return nil, u, false
	}

	out := make([]proto.ModelOption, len(names))
	showCtx, showCancel := context.WithTimeout(ctx, 1500*time.Millisecond)
	defer showCancel()
	showClient := pooledHTTPClient(900*time.Millisecond, u+"/api/show")
	sem := make(chan struct{}, 6)
	var swg sync.WaitGroup
	for i, name := range names {
		swg.Add(1)
		go func(idx int, modelName string) {
			defer swg.Done()
			ctxWin := 128_000
			efforts := make([]string, 0)
			defEff := "NONE"
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
				body, _ := json.Marshal(map[string]string{"name": modelName})
				sreq, sErr := http.NewRequestWithContext(showCtx, http.MethodPost, u+"/api/show", bytes.NewReader(body))
				if sErr == nil {
					sreq.Header.Set("Content-Type", "application/json")
					if sresp, doErr := showClient.Do(sreq); doErr == nil {
						rawShow, _ := io.ReadAll(io.LimitReader(sresp.Body, 256*1024))
						_ = sresp.Body.Close()
						if sresp.StatusCode >= 200 && sresp.StatusCode < 300 {
							c, effs, def := parseOllamaShowMetadata(rawShow, modelName)
							if c > 0 {
								ctxWin = c
							}
							efforts = effs
							defEff = def
						}
					}
				}
			case <-showCtx.Done():
			}
			out[idx] = SanitizeModelOption(proto.ModelOption{
				Provider:            "Ollama",
				Slug:                modelName,
				Name:                modelName,
				Tag:                 "本地模型",
				ContextWindowTokens: ctxWin,
				SupportedEfforts:    efforts,
				DefaultEffort:       defEff,
			})
		}(i, name)
	}
	swg.Wait()
	return out, u, len(out) > 0
}

// ProbeSubscriptionsAndCatalog concurrently detects authenticated CLIs/API keys, live usage windows, local Ollama/Custom models and live model catalogs.
func ProbeSubscriptionsAndCatalog(ctx context.Context, prev []proto.ProviderSubscription) ([]proto.ProviderSubscription, []proto.ModelOption) {
	return ProbeSubscriptionsAndCatalogWithOptions(ctx, prev, false)
}

// ProbeSubscriptionsAndCatalogWithOptions probes subscriptions and real usage windows, bypassing the short TTL cache when force=true.
func ProbeSubscriptionsAndCatalogWithOptions(ctx context.Context, prev []proto.ProviderSubscription, force bool) ([]proto.ProviderSubscription, []proto.ModelOption) {
	prevInstalledEnabled := map[string]bool{}
	prevByProvider := map[string]proto.ProviderSubscription{}
	for _, s := range prev {
		prevByProvider[s.Provider] = s
		if s.Installed || s.Authenticated {
			prevInstalledEnabled[s.Provider] = s.IsEnabled
		}
	}

	if !force {
		usageCacheMu.Lock()
		cached := usageCache
		usageCacheMu.Unlock()
		if !cached.updatedAt.IsZero() && time.Since(cached.updatedAt) < usageCacheTTL && len(cached.subs) > 0 {
			subsCopy := append([]proto.ProviderSubscription(nil), cached.subs...)
			for i := range subsCopy {
				if prevOn, had := prevInstalledEnabled[subsCopy[i].Provider]; had && subsCopy[i].Authenticated {
					subsCopy[i].IsEnabled = prevOn
				}
			}
			catCopy := append([]proto.ModelOption(nil), cached.catalog...)
			return subsCopy, catCopy
		}
	}

	home, _ := os.UserHomeDir()
	providersOrder := []string{"Claude", "ChatGPT", "Antigravity", "OpenCode", "DeepSeek"}
	subsOut := make([]proto.ProviderSubscription, len(providersOrder))
	modelsOut := make([][]proto.ModelOption, len(providersOrder))
	authMap := make(map[string]bool, len(providersOrder)+2)

	var wg sync.WaitGroup
	for i, prov := range providersOrder {
		wg.Add(1)
		go func(idx int, provider string) {
			defer wg.Done()
			var sub proto.ProviderSubscription
			var models []proto.ModelOption

			switch provider {
			case "Claude":
				bin := FindBinary("claude")
				sec := getRuntimeSecret("Claude")
				hasKey := effectiveAPIKey("Claude", "ANTHROPIC_API_KEY") != ""
				authSt := probeClaudeAuthStatus(ctx, bin)
				ok := hasKey || authSt.LoggedIn
				label := "claude (未登录)"
				plan := "未登录"
				reset := "终端运行 claude auth login 或填入 API Key"
				detail := ""
				authMode := "Claude 账户"
				cliDisplay := "Claude Code"
				pct := 0
				hasQuota := false
				ver := ""
				if bin != "" {
					ver = CleanSemverString(probeVersion(ctx, bin, "--version"))
					if ver == "" {
						if prevSub, okPrev := prevByProvider["Claude"]; okPrev && prevSub.VersionLabel != "" && prevSub.VersionLabel != "installed" {
							ver = CleanSemverString(prevSub.VersionLabel)
						}
					}
				}
				var quotaWindows []proto.QuotaWindow
				if ok {
					pct = 100
					if authSt.LoggedIn && bin != "" {
						if ver != "" {
							label = fmt.Sprintf("claude (%s)", ver)
						} else {
							label = "claude (installed)"
						}
						plan = "CLI"
						if authSt.SubscriptionType != "" {
							plan = formatClaudePlanLabel(authSt.SubscriptionType, "")
						}
						reset = "本地 Claude CLI 已就绪"
						detail = plan
						cRes := probeClaudeUsage(ctx, home, ver)
						if cRes.PlanLabel != "" {
							plan = CompactPlanLabel("Claude", cRes.PlanLabel)
						}
						if cRes.HasQuota {
							hasQuota = true
							pct = cRes.RemainingPct
							reset = cRes.ResetLabel
							detail = cRes.Detail
							quotaWindows = cRes.Windows
						} else if prevSub, okPrev := prevByProvider["Claude"]; okPrev && prevSub.Authenticated && prevSub.HasQuotaWindow && len(prevSub.QuotaWindows) > 0 {
							hasQuota = true
							pct = prevSub.WindowRemainingPercent
							reset = prevSub.WindowResetLabel
							detail = prevSub.AuthDetail
							quotaWindows = prevSub.QuotaWindows
							if cRes.PlanLabel == "" && prevSub.PlanLabel != "" {
								plan = CompactPlanLabel("Claude", prevSub.PlanLabel)
							}
						}
					}
					if hasKey {
						if bin == "" || !authSt.LoggedIn {
							label = "Anthropic API 直连"
							plan = "API"
							authMode = "API Key"
							reset = "Anthropic 按需计量 · 无固定窗口上限"
							detail = "Anthropic API Key"
							pct = 100
							hasQuota = false
							quotaWindows = nil
						} else {
							detail = "已配 API Key · " + detail
						}
					}
				}
				enabled := false
				if ok {
					enabled = true
					if prevOn, had := prevInstalledEnabled["Claude"]; had {
						enabled = prevOn
					}
				}
				latestVer, updStatus := "", ""
				if bin != "" {
					latestVer, updStatus = CachedCLIUpdateInfo("Claude", ver)
				}
				sub = proto.ProviderSubscription{
					Provider:               "Claude",
					CLILabel:               label,
					PlanLabel:              plan,
					WindowRemainingPercent: pct,
					WindowResetLabel:       reset,
					QuotaWindows:           quotaWindows,
					IsEnabled:              enabled,
					Installed:              ok,
					Authenticated:          ok,
					HasQuotaWindow:         hasQuota,
					BinaryPath:             bin,
					VersionLabel:           ver,
					AuthDetail:             detail,
					HasAPIKey:              hasKey,
					BaseURL:                sec.BaseURL,
					AuthMode:               authMode,
					CLIDisplayName:         cliDisplay,
					LatestVersion:          latestVer,
					UpdateStatus:           updStatus,
				}
				if ok || bin != "" {
					models = probeClaudeLiveModels(ctx, bin, home, effectiveAPIKey("Claude", "ANTHROPIC_API_KEY"), sec.BaseURL, ok)
				}
				if len(models) == 0 {
					models = discoverClaudeModels(home, ok)
				}

			case "ChatGPT":
				bin := FindBinary("codex")
				sec := getRuntimeSecret("ChatGPT")
				hasKey := effectiveAPIKey("ChatGPT", "OPENAI_API_KEY") != ""
				codexHome := strings.TrimSpace(os.Getenv("CODEX_HOME"))
				if codexHome == "" {
					codexHome = filepath.Join(home, ".codex")
				}
				hasAuthFile := fileSize(filepath.Join(codexHome, "auth.json")) > 10
				if !hasAuthFile && bin != "" {
					hasAuthFile = probeCodexCLIAuthStatus(ctx, bin)
				}
				ok := hasKey || (bin != "" && hasAuthFile)
				label := "codex (未登录)"
				plan := "未登录"
				reset := "运行 codex login 或填入 OpenAI API Key"
				detail := ""
				authMode := "ChatGPT 账户"
				cliDisplay := "Codex CLI"
				pct := 0
				hasQuota := false
				ver := ""
				if bin != "" {
					ver = CleanSemverString(probeVersion(ctx, bin, "--version"))
					if ver == "" {
						if prevSub, okPrev := prevByProvider["ChatGPT"]; okPrev && prevSub.VersionLabel != "" && prevSub.VersionLabel != "installed" {
							ver = CleanSemverString(prevSub.VersionLabel)
						}
					}
				}
				var quotaWindows []proto.QuotaWindow
				var liveCodexModels []proto.ModelOption
				if ok {
					pct = 100
					if bin != "" && hasAuthFile {
						if ver != "" {
							label = fmt.Sprintf("codex (%s)", ver)
						} else {
							label = "codex (installed)"
						}
						plan = "CLI"
						reset = "本地 Codex 订阅直连"
						detail = "ChatGPT CLI"
						uRes := probeCodexUsage(ctx, bin)
						if len(uRes.Models) > 0 {
							liveCodexModels = uRes.Models
						}
						if uRes.PlanLabel != "" {
							plan = CompactPlanLabel("ChatGPT", uRes.PlanLabel)
						}
						if uRes.HasQuota {
							hasQuota = true
							pct = uRes.RemainingPct
							reset = uRes.ResetLabel
							detail = uRes.Detail
							quotaWindows = uRes.Windows
						} else if prevSub, okPrev := prevByProvider["ChatGPT"]; okPrev && prevSub.Authenticated && prevSub.HasQuotaWindow && len(prevSub.QuotaWindows) > 0 {
							hasQuota = true
							pct = prevSub.WindowRemainingPercent
							reset = prevSub.WindowResetLabel
							detail = prevSub.AuthDetail
							quotaWindows = prevSub.QuotaWindows
							if uRes.PlanLabel == "" && prevSub.PlanLabel != "" {
								plan = CompactPlanLabel("ChatGPT", prevSub.PlanLabel)
							}
						}
					}
					if hasKey {
						if bin == "" || !hasAuthFile {
							label = "OpenAI API 直连"
							plan = "API"
							authMode = "API Key"
							reset = "OpenAI 按需计量 · 无固定窗口上限"
							detail = "OpenAI API Key"
							pct = 100
							hasQuota = false
							quotaWindows = nil
						} else {
							detail = "已配 API Key · " + detail
						}
					}
				}
				enabled := false
				if ok {
					enabled = true
					if prevOn, had := prevInstalledEnabled["ChatGPT"]; had {
						enabled = prevOn
					}
				}
				latestVer, updStatus := "", ""
				if bin != "" {
					latestVer, updStatus = CachedCLIUpdateInfo("ChatGPT", ver)
				}
				sub = proto.ProviderSubscription{
					Provider:               "ChatGPT",
					CLILabel:               label,
					PlanLabel:              plan,
					WindowRemainingPercent: pct,
					WindowResetLabel:       reset,
					QuotaWindows:           quotaWindows,
					IsEnabled:              enabled,
					Installed:              ok,
					Authenticated:          ok,
					HasQuotaWindow:         hasQuota,
					BinaryPath:             bin,
					VersionLabel:           ver,
					AuthDetail:             detail,
					HasAPIKey:              hasKey,
					BaseURL:                sec.BaseURL,
					AuthMode:               authMode,
					CLIDisplayName:         cliDisplay,
					LatestVersion:          latestVer,
					UpdateStatus:           updStatus,
				}
				if len(liveCodexModels) > 0 {
					models = liveCodexModels
				} else {
					if hasKey && (bin == "" || !hasAuthFile) {
						models = probeOpenAIModelsAPI(ctx, effectiveAPIKey("ChatGPT", "OPENAI_API_KEY"), sec.BaseURL)
					}
					if len(models) == 0 {
						models = discoverCodexModels(home, ok)
					}
				}

			case "Antigravity":
				agyBin := FindBinary("agy")
				geminiBin := FindBinary("gemini")
				sec := getRuntimeSecret("Antigravity")
				hasKey := effectiveAPIKey("Antigravity", "GEMINI_API_KEY", "GOOGLE_API_KEY") != ""
				hasAgyAuth := pathExists(filepath.Join(home, ".gemini", "antigravity")) ||
					pathExists(filepath.Join(home, ".gemini", "antigravity-cli")) ||
					pathExists(filepath.Join(home, ".t3", "userdata", "providers", "antigravity")) ||
					fileSize(filepath.Join(home, ".gemini", "google_accounts.json")) > 5 ||
					fileSize(filepath.Join(home, ".gemini", "oauth_creds.json")) > 5
				hasGeminiAuth := fileSize(filepath.Join(home, ".gemini", "google_accounts.json")) > 5 ||
					fileSize(filepath.Join(home, ".gemini", "oauth_creds.json")) > 5
				ok := hasKey || (agyBin != "" && hasAgyAuth) || (geminiBin != "" && hasGeminiAuth)
				bin := agyBin
				cliDisplay := "agy CLI"
				if bin == "" {
					bin = geminiBin
					if geminiBin != "" {
						cliDisplay = "Gemini CLI"
					}
				}
				label := "Antigravity / Gemini (未登录)"
				plan := "未登录"
				reset := "登录 Antigravity / Gemini CLI 或填入 Gemini API Key"
				detail := ""
				authMode := "Google 账户"
				pct := 0
				hasQuota := false
				ver := ""
				if bin != "" {
					ver = CleanSemverString(probeVersion(ctx, bin, "--version"))
					if ver == "" {
						if prevSub, okPrev := prevByProvider["Antigravity"]; okPrev && prevSub.VersionLabel != "" && prevSub.VersionLabel != "installed" {
							ver = CleanSemverString(prevSub.VersionLabel)
						}
					}
				}
				var quotaWindows []proto.QuotaWindow
				var acpModels []proto.ModelOption
				var agyUsage agyUsageResult
				var gotAgyUsage bool

				if ok {
					pct = 100
					if agyBin != "" && hasAgyAuth {
						if ver != "" {
							label = fmt.Sprintf("agy (%s)", ver)
						} else {
							label = "agy (installed)"
						}
						plan = ""
						reset = "本地 Antigravity CLI"

						var agyWg sync.WaitGroup
						var acpInfo agyACPInfo
						agyWg.Add(2)
						go func() {
							defer agyWg.Done()
							agyUsage, gotAgyUsage = probeAgyUsage(ctx, agyBin)
						}()
						go func() {
							defer agyWg.Done()
							acpInfo = probeAgyACP(ctx, agyBin)
						}()
						agyWg.Wait()

						if acpInfo.TierName != "" {
							plan = CompactPlanLabel("Antigravity", acpInfo.TierName)
						}
						if gotAgyUsage && agyUsage.HasQuota {
							hasQuota = true
							pct = agyUsage.RemainingPct
							reset = agyUsage.ResetLabel
							quotaWindows = agyUsage.Windows
							detail = "Antigravity 实时用量"
						} else if prevSub, okPrev := prevByProvider["Antigravity"]; okPrev && prevSub.Authenticated && prevSub.HasQuotaWindow && len(prevSub.QuotaWindows) > 0 {
							hasQuota = true
							pct = prevSub.WindowRemainingPercent
							reset = prevSub.WindowResetLabel
							quotaWindows = prevSub.QuotaWindows
							detail = prevSub.AuthDetail
							if acpInfo.TierName == "" && prevSub.PlanLabel != "" {
								plan = CompactPlanLabel("Antigravity", prevSub.PlanLabel)
							}
						}
						if len(acpInfo.Models) > 0 {
							acpModels = acpInfo.Models
							if gotAgyUsage && agyUsage.HasThirdPartyQuota && agyUsage.ThirdPartyWeekPct == 0 {
								for mi := range acpModels {
									sl := strings.ToLower(acpModels[mi].Slug)
									if strings.Contains(sl, "claude") || strings.Contains(sl, "gpt") {
										acpModels[mi].Tag = "周额度 0%"
									}
								}
							}
						} else if !hasAgyAuth || ok {
							_ = agyBin
						}
					} else if geminiBin != "" && hasGeminiAuth {
						if ver != "" {
							label = fmt.Sprintf("gemini (%s)", ver)
						} else {
							label = "gemini (installed)"
						}
						plan = "CLI"
						reset = "本地 Gemini CLI 已就绪"
					}
					if hasKey {
						if ver == "" {
							label = "Gemini API 直连"
							plan = "API"
							authMode = "API Key"
							reset = "Gemini 按需计量 · 无固定窗口上限"
							detail = "Gemini API Key"
							hasQuota = false
							quotaWindows = nil
							pct = 100
						} else if detail == "" {
							detail = "Gemini API Key 已配置"
						}
					}
				}
				enabled := false
				if ok {
					enabled = true
					if prevOn, had := prevInstalledEnabled["Antigravity"]; had {
						enabled = prevOn
					}
				}
				latestVer, updStatus := "", ""
				if bin != "" {
					latestVer, updStatus = CachedCLIUpdateInfo("Antigravity", ver)
				}
				sub = proto.ProviderSubscription{
					Provider:               "Antigravity",
					CLILabel:               label,
					PlanLabel:              plan,
					WindowRemainingPercent: pct,
					WindowResetLabel:       reset,
					QuotaWindows:           quotaWindows,
					IsEnabled:              enabled,
					Installed:              ok,
					Authenticated:          ok,
					HasQuotaWindow:         hasQuota,
					BinaryPath:             bin,
					VersionLabel:           ver,
					AuthDetail:             detail,
					HasAPIKey:              hasKey,
					BaseURL:                sec.BaseURL,
					AuthMode:               authMode,
					CLIDisplayName:         cliDisplay,
					LatestVersion:          latestVer,
					UpdateStatus:           updStatus,
				}
				if len(acpModels) > 0 {
					models = acpModels
				} else {
					if hasKey && (agyBin == "" || !hasAgyAuth) {
						models = probeGeminiModelsAPI(ctx, effectiveAPIKey("Antigravity", "GEMINI_API_KEY", "GOOGLE_API_KEY"), sec.BaseURL)
					}
					if len(models) == 0 {
						models = discoverAgyModels(home, agyBin, ok)
					}
				}

			case "OpenCode":
				bin := FindBinary("opencode")
				var ok bool
				models, ok = discoverOpenCodeModels(ctx, bin)
				label := "opencode (未安装)"
				plan := "免费"
				reset := "安装 opencode CLI 后自动可用"
				detail := ""
				pct := 0
				hasQuota := false
				ver := ""
				var ocUsage *proto.ProviderUsageStats
				if bin != "" {
					ver = CleanSemverString(probeVersion(ctx, bin, "--version"))
				}
				if ok && bin != "" {
					pct = 100
					if ver != "" {
						label = fmt.Sprintf("opencode (%s)", ver)
					} else {
						label = "opencode (installed)"
					}
					plan = "免费"
					if stats, hasStats := ProbeOpenCodeUsageStats(ctx, bin, time.Now()); hasStats {
						cp := stats
						ocUsage = &cp
						reset = fmt.Sprintf("本月 %s Tokens", formatTokenCompact(stats.Month.Tokens))
					} else if stLabel := probeOpenCodeStats(ctx, bin); stLabel != "" {
						reset = stLabel
					} else {
						reset = "OpenCode 免费模型 · 按需可用"
					}
					detail = "本地 OpenCode CLI"
				}
				enabled := false
				if ok {
					enabled = true
					if prevOn, had := prevInstalledEnabled["OpenCode"]; had {
						enabled = prevOn
					}
				}
				latestVer, updStatus := "", ""
				if bin != "" {
					latestVer, updStatus = CachedCLIUpdateInfo("OpenCode", ver)
				}
				sub = proto.ProviderSubscription{
					Provider:               "OpenCode",
					CLILabel:               label,
					PlanLabel:              plan,
					WindowRemainingPercent: pct,
					WindowResetLabel:       reset,
					IsEnabled:              enabled,
					Installed:              ok,
					Authenticated:          ok,
					HasQuotaWindow:         hasQuota,
					BinaryPath:             bin,
					VersionLabel:           ver,
					AuthDetail:             detail,
					AuthMode:               "本地 CLI",
					CLIDisplayName:         "OpenCode",
					LatestVersion:          latestVer,
					UpdateStatus:           updStatus,
					UsageStats:             ocUsage,
				}

			case "DeepSeek":
				apiKey := effectiveAPIKey("DeepSeek", "DEEPSEEK_API_KEY")
				sec := getRuntimeSecret("DeepSeek")
				var ok bool
				if apiKey != "" {
					if liveDS := probeDeepSeekModelsAPI(ctx, apiKey, sec.BaseURL); len(liveDS) > 0 {
						models = liveDS
						ok = true
					}
				}
				if len(models) == 0 {
					models, ok = discoverDeepSeekModels(apiKey)
				}
				label := "DeepSeek API (未配置)"
				plan := "API"
				reset := "未连接 API"
				detail := ""
				balanceLabel := ""
				pct := 0
				hasQuota := false
				if ok && apiKey != "" {
					pct = 100
					label = "DeepSeek API 直连"
					plan = "API"
					avail, balLabel := probeDeepSeekBalance(ctx, apiKey)
					if balLabel != "" {
						reset = balLabel
						balanceLabel = strings.TrimSpace(strings.TrimPrefix(balLabel, "账户余额"))
						if !avail {
							pct = 0
						}
					} else {
						reset = "按需计量 · 无固定窗口上限"
					}
					detail = "DeepSeek HTTPS API"
				}
				enabled := false
				if ok {
					enabled = true
					if prevOn, had := prevInstalledEnabled["DeepSeek"]; had {
						enabled = prevOn
					}
				}
				sub = proto.ProviderSubscription{
					Provider:               "DeepSeek",
					CLILabel:               label,
					PlanLabel:              plan,
					WindowRemainingPercent: pct,
					WindowResetLabel:       reset,
					IsEnabled:              enabled,
					Installed:              ok,
					Authenticated:          ok,
					HasQuotaWindow:         hasQuota,
					AuthDetail:             detail,
					HasAPIKey:              apiKey != "",
					BaseURL:                sec.BaseURL,
					AuthMode:               "API Key",
					BalanceLabel:           balanceLabel,
				}
			}

			subsOut[idx] = sub
			modelsOut[idx] = models
		}(i, prov)
	}
	wg.Wait()

	var catalog []proto.ModelOption
	for _, sub := range subsOut {
		authMap[sub.Provider] = sub.Installed
	}
	for i := range subsOut {
		if subsOut[i].Installed {
			catalog = append(catalog, modelsOut[i]...)
		}
	}
	for i := range subsOut {
		if !subsOut[i].Installed {
			catalog = append(catalog, modelsOut[i]...)
		}
	}

	// Probe local Ollama / LM Studio & Custom OpenAI-compat models when reachable or configured
	ollamaSec := getRuntimeSecret("Ollama")
	if ollamaModels, ollamaURL, ok := probeOllamaModels(ctx, ollamaSec.BaseURL); ok {
		authMap["Ollama"] = true
		enabled := true
		if prevOn, had := prevInstalledEnabled["Ollama"]; had {
			enabled = prevOn
		}
		subsOut = append(subsOut, proto.ProviderSubscription{
			Provider:               "Ollama",
			CLILabel:               fmt.Sprintf("Ollama (%d 个本地模型)", len(ollamaModels)),
			PlanLabel:              "本地",
			WindowRemainingPercent: 100,
			WindowResetLabel:       ollamaURL + " · 本地无限制",
			IsEnabled:              enabled,
			Installed:              true,
			Authenticated:          true,
			HasQuotaWindow:         false,
			BaseURL:                ollamaURL,
			AuthMode:               "本地 Ollama",
			CLIDisplayName:         "Ollama",
		})
		catalog = append(catalog, ollamaModels...)
	}

	customSec := getRuntimeSecret("Custom")
	if strings.TrimSpace(customSec.BaseURL) != "" {
		authMap["Custom"] = true
		enabled := true
		if prevOn, had := prevInstalledEnabled["Custom"]; had {
			enabled = prevOn
		}
		cModels := customSec.CustomModels
		probedCustom, customCtxByID := probeCustomOpenAIModels(ctx, customSec.APIKey, customSec.BaseURL)
		if len(cModels) == 0 && len(probedCustom) > 0 {
			catalog = append(catalog, probedCustom...)
		} else {
			if len(cModels) == 0 {
				cModels = []string{"custom-model"}
			}
			for _, cm := range cModels {
				ctxWin := 128_000
				if c := customCtxByID[strings.ToLower(strings.TrimSpace(cm))]; c > 0 {
					ctxWin = c
				}
				catalog = append(catalog, proto.ModelOption{
					Provider:            "Custom",
					Slug:                cm,
					Name:                cm,
					Tag:                 "自定义端点",
					ContextWindowTokens: ctxWin,
					SupportedEfforts:    make([]string, 0),
					DefaultEffort:       "NONE",
				})
			}
		}
		subsOut = append(subsOut, proto.ProviderSubscription{
			Provider:               "Custom",
			CLILabel:               "Custom OpenAI API",
			PlanLabel:              "BYOM",
			WindowRemainingPercent: 100,
			WindowResetLabel:       customSec.BaseURL + " · 按需计量",
			IsEnabled:              enabled,
			Installed:              true,
			Authenticated:          true,
			HasQuotaWindow:         false,
			HasAPIKey:              strings.TrimSpace(customSec.APIKey) != "",
			BaseURL:                customSec.BaseURL,
			AuthMode:               "API Key",
		})
	}

	catalog = SanitizeModelCatalog(catalog)

	usageCacheMu.Lock()
	usageCache = usageProbeCacheEntry{
		updatedAt: time.Now(),
		subs:      append([]proto.ProviderSubscription(nil), subsOut...),
		catalog:   append([]proto.ModelOption(nil), catalog...),
	}
	usageCacheMu.Unlock()

	catalogMu.Lock()
	cachedCatalog = append([]proto.ModelOption(nil), catalog...)
	cachedAuthMap = authMap
	catalogMu.Unlock()

	return subsOut, catalog
}

// ProbeSingleProviderUsage refreshes real-time quota/balance/usage ONLY for the single
// provider that was actually used on a turn, avoiding spawning 15+ unrelated CLI/Keychain/ACP
// subprocesses across all providers after every turn.
func ProbeSingleProviderUsage(ctx context.Context, provider string, prev proto.ProviderSubscription) (proto.ProviderSubscription, bool) {
	p := strings.TrimSpace(provider)
	if p == "" {
		return prev, false
	}
	home, _ := os.UserHomeDir()
	updated := prev
	switch p {
	case "Claude":
		if !prev.Authenticated || prev.AuthMode == "API Key" {
			return prev, false
		}
		cRes := probeClaudeUsage(ctx, home, prev.VersionLabel)
		if cRes.PlanLabel != "" {
			updated.PlanLabel = CompactPlanLabel("Claude", cRes.PlanLabel)
		}
		if cRes.HasQuota {
			updated.HasQuotaWindow = true
			updated.WindowRemainingPercent = cRes.RemainingPct
			updated.WindowResetLabel = cRes.ResetLabel
			updated.AuthDetail = cRes.Detail
			if prev.HasAPIKey {
				updated.AuthDetail = "已配 API Key · " + cRes.Detail
			}
			updated.QuotaWindows = cRes.Windows
			return updated, true
		}
		return updated, cRes.PlanLabel != "" && updated.PlanLabel != prev.PlanLabel

	case "ChatGPT":
		bin := prev.BinaryPath
		if bin == "" {
			bin = FindBinary("codex")
		}
		if bin == "" || prev.AuthMode == "API Key" {
			return prev, false
		}
		uRes := probeCodexUsage(ctx, bin)
		if uRes.PlanLabel != "" {
			updated.PlanLabel = CompactPlanLabel("ChatGPT", uRes.PlanLabel)
		}
		if uRes.HasQuota {
			updated.HasQuotaWindow = true
			updated.WindowRemainingPercent = uRes.RemainingPct
			updated.WindowResetLabel = uRes.ResetLabel
			updated.AuthDetail = uRes.Detail
			if prev.HasAPIKey {
				updated.AuthDetail = "已配 API Key · " + uRes.Detail
			}
			updated.QuotaWindows = uRes.Windows
			return updated, true
		}
		return updated, uRes.PlanLabel != "" && updated.PlanLabel != prev.PlanLabel

	case "Antigravity":
		agyBin := FindBinary("agy")
		if agyBin == "" || prev.AuthMode == "API Key" {
			return prev, false
		}
		if agyUsage, ok := probeAgyUsage(ctx, agyBin); ok && agyUsage.HasQuota {
			updated.HasQuotaWindow = true
			updated.WindowRemainingPercent = agyUsage.RemainingPct
			updated.WindowResetLabel = agyUsage.ResetLabel
			updated.QuotaWindows = agyUsage.Windows
			updated.AuthDetail = "Antigravity 实时用量"
			return updated, true
		}
		return prev, false

	case "DeepSeek":
		apiKey := effectiveAPIKey("DeepSeek", "DEEPSEEK_API_KEY")
		if apiKey == "" {
			return prev, false
		}
		avail, balLabel := probeDeepSeekBalance(ctx, apiKey)
		if balLabel == "" {
			return prev, false
		}
		updated.WindowResetLabel = balLabel
		updated.BalanceLabel = strings.TrimSpace(strings.TrimPrefix(balLabel, "账户余额"))
		if avail {
			updated.WindowRemainingPercent = 100
		} else {
			updated.WindowRemainingPercent = 0
		}
		return updated, true

	case "OpenCode":
		bin := prev.BinaryPath
		if bin == "" {
			bin = FindBinary("opencode")
		}
		if bin == "" {
			return prev, false
		}
		if stats, hasStats := ProbeOpenCodeUsageStats(ctx, bin, time.Now()); hasStats {
			cp := stats
			updated.UsageStats = &cp
			updated.WindowResetLabel = fmt.Sprintf("本月 %s Tokens", formatTokenCompact(stats.Month.Tokens))
			return updated, true
		}
		if stLabel := probeOpenCodeStats(ctx, bin); stLabel != "" {
			updated.WindowResetLabel = stLabel
			return updated, true
		}
		return prev, false

	default:
		// Ollama / Custom / local endpoints have no remote quota windows to re-probe.
		return prev, false
	}
}

func startProcessGroupCmd(ctx context.Context, provider, bin string, args []string, workdir string, extraEnv ...string) (*exec.Cmd, io.ReadCloser, io.ReadCloser, func(), error) {
	cmd, stdin, stdout, stderr, doneFn, err := startProcessGroupCmdWithIO(ctx, provider, bin, args, workdir, false, extraEnv...)
	_ = stdin
	return cmd, stdout, stderr, doneFn, err
}

func startProcessGroupCmdWithIO(ctx context.Context, provider, bin string, args []string, workdir string, withStdin bool, extraEnv ...string) (*exec.Cmd, io.WriteCloser, io.ReadCloser, io.ReadCloser, func(), error) {
	cmd := exec.Command(bin, args...)
	if workdir != "" {
		if st, err := os.Stat(workdir); err == nil && st.IsDir() {
			cmd.Dir = workdir
		}
	}
	if provider != "" {
		cmd.Env = ProviderEnrichedEnv(provider)
	} else {
		cmd.Env = EnrichedEnv()
	}
	if len(extraEnv) > 0 {
		cmd.Env = append(cmd.Env, extraEnv...)
	}
	var stdin io.WriteCloser
	var err error
	if withStdin {
		stdin, err = cmd.StdinPipe()
		if err != nil {
			return nil, nil, nil, nil, func() {}, err
		}
	} else {
		cmd.Stdin = nil
	}
	configureProcAttr(&cmd.SysProcAttr)
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, nil, nil, nil, func() {}, err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return nil, nil, nil, nil, func() {}, err
	}
	if err := cmd.Start(); err != nil {
		return nil, nil, nil, nil, func() {}, err
	}

	// Kill entire process group cleanly when ctx is cancelled, and exit the watcher
	// immediately when the command finishes so no goroutines ever leak.
	procDone := make(chan struct{})
	var closeOnce sync.Once
	finishWatch := func() {
		closeOnce.Do(func() { close(procDone) })
	}
	if ctx.Done() != nil {
		go func(p *os.Process) {
			select {
			case <-ctx.Done():
				terminateProcessGroup(p)
			case <-procDone:
			}
		}(cmd.Process)
	}

	return cmd, stdin, stdout, stderr, finishWatch, nil
}

func resolveClaudeAPIModel(model string) string {
	m := strings.TrimSpace(mapClaudeModel(model))
	switch strings.ToLower(m) {
	case "", "sonnet":
		return "claude-sonnet-4-6"
	case "opus":
		return "claude-opus-4-6"
	case "haiku":
		return "claude-haiku-4-5"
	default:
		return m
	}
}

func resolveOpenAIAPIModel(model string) string {
	if m := strings.TrimSpace(mapCodexModel(model)); m != "" {
		return m
	}
	if raw := strings.TrimSpace(model); raw != "" {
		return raw
	}
	return "gpt-4.1"
}

func resolveDeepSeekAPIModel(model string) string {
	trimmed := strings.TrimSpace(model)
	if trimmed == "" {
		return "deepseek-reasoner"
	}
	slug, _ := ResolveModelSlug("DeepSeek", trimmed)
	if slug != "" && !strings.Contains(slug, "/") {
		return slug
	}
	lower := strings.ToLower(trimmed)
	if strings.Contains(lower, "chat") || strings.Contains(lower, "v3") {
		return "deepseek-chat"
	}
	if strings.Contains(lower, "reasoner") || strings.Contains(lower, "r1") || strings.Contains(lower, "r2") {
		return "deepseek-reasoner"
	}
	return trimmed
}

// wrapCallbacksForModelConnected guarantees OnModelConnected fires at most once per
// RunTurn as soon as the provider confirms connection (explicitly on HTTP 200 / handshake,
// or right before the first valid session bind / thinking / step / text signal).
func wrapCallbacksForModelConnected(cb StreamCallbacks) StreamCallbacks {
	if cb.OnModelConnected == nil {
		return cb
	}
	orig := cb
	var once sync.Once
	fire := func() {
		once.Do(orig.OnModelConnected)
	}
	wrapped := orig
	wrapped.OnModelConnected = fire
	wrapped.OnSessionBound = func(psid string) {
		fire()
		if orig.OnSessionBound != nil {
			orig.OnSessionBound(psid)
		}
	}
	wrapped.OnThinkingDelta = func(delta string) {
		if delta != "" {
			fire()
		}
		if orig.OnThinkingDelta != nil {
			orig.OnThinkingDelta(delta)
		}
	}
	wrapped.OnTextDelta = func(delta string) {
		if delta != "" {
			fire()
		}
		if orig.OnTextDelta != nil {
			orig.OnTextDelta(delta)
		}
	}
	wrapped.OnProcessStep = func(step proto.BotProcessStep) {
		if !step.IsWarning {
			fire()
		}
		if orig.OnProcessStep != nil {
			orig.OnProcessStep(step)
		}
	}
	return wrapped
}

// RunTurn executes a prompt using the selected real provider CLI/API and streams tokens & tool steps.
func RunTurn(ctx context.Context, req TurnRequest, cb StreamCallbacks) TurnResult {
	cb = wrapCallbacksForModelConnected(cb)
	start := time.Now()
	if strings.TrimSpace(req.Prompt) == "" && len(req.Attachments) > 0 {
		var names []string
		for _, a := range req.Attachments {
			names = append(names, a.Name)
		}
		req.Prompt = "请查看并分析这些附件：" + strings.Join(names, "、")
	}

	attempts := []string{req.Provider}
	if req.Provider == "" {
		attempts = buildAttemptOrder("")
	} else if req.AllowFallback {
		attempts = buildAttemptOrderWithFallback(req.Provider, req.FallbackModel)
	}

	var lastErr error
	for _, prov := range attempts {
		attemptReq := req
		if prov != req.Provider && req.Provider != "" {
			attemptReq.ProviderSessionID = ""
			attemptReq.Model = resolveFallbackModelForProvider(prov, req.FallbackModel)
		}
		var res TurnResult
		switch prov {
		case "Claude":
			clBase := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("Claude").BaseURL), "/")
			if clBase == "" {
				clBase = "https://api.anthropic.com"
			}
			clAPIModel := resolveClaudeAPIModel(attemptReq.Model)
			if k := effectiveAPIKey("Claude", "ANTHROPIC_API_KEY"); k != "" && (req.QuickDirect || FindBinary("claude") == "") {
				res = runOpenAICompatSSE(ctx, clBase+"/v1/messages", k, clAPIModel, attemptReq, cb, true)
			} else if bin := FindBinary("claude"); bin != "" {
				res = runClaude(ctx, bin, attemptReq, cb)
			} else if k := effectiveAPIKey("Claude", "ANTHROPIC_API_KEY"); k != "" {
				res = runOpenAICompatSSE(ctx, clBase+"/v1/messages", k, clAPIModel, attemptReq, cb, true)
			} else {
				lastErr = errors.New("Claude 未配置：请在 设置 -> 提供商与用量 登录 claude CLI 或填入 Anthropic API Key")
				continue
			}

		case "ChatGPT":
			oaBase := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("ChatGPT").BaseURL), "/")
			if oaBase == "" {
				oaBase = "https://api.openai.com/v1"
			}
			oaAPIModel := resolveOpenAIAPIModel(attemptReq.Model)
			if k := effectiveAPIKey("ChatGPT", "OPENAI_API_KEY"); k != "" && (req.QuickDirect || FindBinary("codex") == "") {
				res = runOpenAICompatSSE(ctx, oaBase+"/chat/completions", k, oaAPIModel, attemptReq, cb, false)
			} else if bin := FindBinary("codex"); bin != "" {
				res = runCodex(ctx, bin, attemptReq, cb)
			} else if k := effectiveAPIKey("ChatGPT", "OPENAI_API_KEY"); k != "" {
				res = runOpenAICompatSSE(ctx, oaBase+"/chat/completions", k, oaAPIModel, attemptReq, cb, false)
			} else {
				lastErr = errors.New("ChatGPT/Codex 未配置：请在 设置 -> 提供商与用量 登录 codex CLI 或填入 OpenAI API Key")
				continue
			}

		case "Antigravity":
			if k := effectiveAPIKey("Antigravity", "GEMINI_API_KEY", "GOOGLE_API_KEY"); k != "" && (req.QuickDirect || (FindBinary("agy") == "" && FindBinary("gemini") == "")) {
				slug, _ := ResolveModelSlug("Antigravity", attemptReq.Model)
				res = runGeminiHTTP(ctx, k, slug, attemptReq, cb)
			} else if agyBin := FindBinary("agy"); agyBin != "" {
				res = runAgy(ctx, agyBin, attemptReq, cb)
			} else if bin := FindBinary("gemini"); bin != "" {
				res = runGemini(ctx, bin, attemptReq, cb)
			} else if k := effectiveAPIKey("Antigravity", "GEMINI_API_KEY", "GOOGLE_API_KEY"); k != "" {
				slug, _ := ResolveModelSlug("Antigravity", attemptReq.Model)
				res = runGeminiHTTP(ctx, k, slug, attemptReq, cb)
			} else {
				lastErr = errors.New("Antigravity/Gemini 未配置：请登录 agy/gemini CLI 或填入 Gemini API Key")
				continue
			}

		case "OpenCode":
			if bin := FindBinary("opencode"); bin != "" {
				res = runOpenCode(ctx, bin, attemptReq, cb)
			} else {
				lastErr = errors.New("OpenCode CLI 未安装：请先安装 opencode CLI")
				continue
			}

		case "DeepSeek":
			if key := effectiveAPIKey("DeepSeek", "DEEPSEEK_API_KEY"); key != "" {
				dsBase := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("DeepSeek").BaseURL), "/")
				if dsBase == "" {
					dsBase = "https://api.deepseek.com"
				}
				model := resolveDeepSeekAPIModel(attemptReq.Model)
				res = runOpenAICompatSSE(ctx, dsBase+"/chat/completions", key, model, attemptReq, cb, false)
			} else {
				lastErr = errors.New("DeepSeek API 未配置：请在 设置 -> 提供商与用量 填入 DEEPSEEK_API_KEY")
				continue
			}

		case "Ollama":
			base := strings.TrimRight(strings.TrimSpace(getRuntimeSecret("Ollama").BaseURL), "/")
			if base == "" {
				base = "http://127.0.0.1:11434"
			}
			m := strings.TrimSpace(attemptReq.Model)
			if m == "" {
				m = "qwen2.5-coder"
			}
			res = runOpenAICompatSSE(ctx, base+"/v1/chat/completions", "", m, attemptReq, cb, false)

		case "Custom":
			sec := getRuntimeSecret("Custom")
			base := strings.TrimRight(strings.TrimSpace(sec.BaseURL), "/")
			if base == "" {
				lastErr = errors.New("Custom 端点未配置 BaseURL")
				continue
			}
			m := strings.TrimSpace(attemptReq.Model)
			if m == "" && len(sec.CustomModels) > 0 {
				m = sec.CustomModels[0]
			}
			res = runOpenAICompatSSE(ctx, base+"/chat/completions", sec.APIKey, m, attemptReq, cb, false)
		}

		res.DurationMs = time.Since(start).Milliseconds()
		if ctx.Err() != nil {
			res.Error = ctx.Err()
			return res
		}
		if res.Error == nil && strings.TrimSpace(res.FullText) != "" {
			if looksLikeAuthFailure(res.FullText) {
				lastErr = fmt.Errorf("%s 未登录或鉴权失败: %s", prov, strings.TrimSpace(res.FullText))
				continue
			}
			return res
		}
		if res.Error != nil {
			if !looksLikeAuthFailure(res.FullText) && (strings.TrimSpace(res.FullText) != "" || strings.TrimSpace(res.ThinkingText) != "" || len(res.Steps) > 0) {
				return res
			}
			lastErr = res.Error
		} else if strings.TrimSpace(res.FullText) == "" {
			lastErr = fmt.Errorf("%s 本轮没有返回任何文字内容，请重试", prov)
		}
	}

	if lastErr == nil {
		lastErr = errors.New("未找到可用的本地 CLI 或 API 通道，请在 设置 -> 提供商与用量 中配置")
	}
	return TurnResult{
		DurationMs: time.Since(start).Milliseconds(),
		Error:      lastErr,
	}
}

func looksLikeAuthFailure(s string) bool {
	trimmed := strings.TrimSpace(s)
	if trimmed == "" || len(trimmed) > 360 {
		return false
	}
	// Never misclassify Markdown/code explanations as CLI auth failures.
	if strings.Contains(trimmed, "```") || strings.Contains(trimmed, "\n#") || strings.Count(trimmed, "\n") > 5 {
		return false
	}
	lower := strings.ToLower(trimmed)
	// Unambiguous CLI fatal auth errors
	strictCues := []string{
		"please run /login",
		"authentication_error",
		"fatalauthenticationerror",
		"manual authorization is required",
		"run the gemini cli",
		"invalid bearer token",
	}
	for _, c := range strictCues {
		if strings.Contains(lower, c) {
			return true
		}
	}
	// Generic phrases only count when the entire output is a short CLI error line.
	if len(trimmed) > 180 || strings.Count(trimmed, "\n") > 2 {
		return false
	}
	genericCues := []string{
		"not logged in",
		"please login",
		"error authenticating",
		"invalid api key",
		"api key not found",
		"no api key",
	}
	looksLikeErrPrefix := strings.HasPrefix(lower, "error") ||
		strings.HasPrefix(lower, "invalid") ||
		strings.HasPrefix(lower, "not logged in") ||
		strings.HasPrefix(lower, "please login") ||
		strings.HasPrefix(lower, "authentication") ||
		strings.HasPrefix(lower, "unauthorized") ||
		strings.HasPrefix(lower, "api key") ||
		strings.HasPrefix(lower, "no api key")
	if !looksLikeErrPrefix {
		return false
	}
	for _, c := range genericCues {
		if strings.Contains(lower, c) {
			return true
		}
	}
	return false
}

func buildAttemptOrder(primary string) []string {
	return buildAttemptOrderWithFallback(primary, "")
}

func findCatalogProviderForModel(modelNameOrSlug string) string {
	q := strings.TrimSpace(modelNameOrSlug)
	if q == "" {
		return ""
	}
	catalogMu.RLock()
	cat := append([]proto.ModelOption(nil), cachedCatalog...)
	catalogMu.RUnlock()
	for _, m := range cat {
		if strings.EqualFold(m.Name, q) || strings.EqualFold(m.Slug, q) {
			return m.Provider
		}
	}
	return ""
}

func resolveFallbackModelForProvider(prov, fallbackModel string) string {
	fb := strings.TrimSpace(fallbackModel)
	if fb == "" {
		return ""
	}
	catalogMu.RLock()
	cat := append([]proto.ModelOption(nil), cachedCatalog...)
	catalogMu.RUnlock()
	for _, m := range cat {
		if m.Provider == prov && (strings.EqualFold(m.Name, fb) || strings.EqualFold(m.Slug, fb)) {
			if strings.Contains(m.Tag, "周额度 0%") {
				return ""
			}
			return fb
		}
	}
	// Never leak a model name belonging to another provider (e.g. "GPT-6.2-Sol") into a different provider.
	return ""
}

func buildAttemptOrderWithFallback(primary, fallbackModel string) []string {
	all := []string{"ChatGPT", "Antigravity", "OpenCode", "Claude", "DeepSeek"}
	catalogMu.RLock()
	hasProbed := len(cachedAuthMap) > 0
	authCopy := make(map[string]bool, len(cachedAuthMap))
	for k, v := range cachedAuthMap {
		authCopy[k] = v
	}
	catalogMu.RUnlock()

	var out []string
	seen := map[string]bool{}
	addIfEligible := func(p string) {
		if p == "" || seen[p] {
			return
		}
		if hasProbed {
			if ok, known := authCopy[p]; known && !ok {
				return
			}
		}
		seen[p] = true
		out = append(out, p)
	}
	addIfEligible(primary)
	if fbProv := findCatalogProviderForModel(fallbackModel); fbProv != "" && fbProv != primary {
		addIfEligible(fbProv)
	}
	for _, p := range all {
		addIfEligible(p)
	}
	if len(out) == 0 {
		out = append(out, primary)
		for _, p := range all {
			if p != primary {
				out = append(out, p)
			}
		}
	}
	return out
}

func mapClaudeModel(model string) string {
	if opt := ResolveModelOption("Claude", model); opt != nil && opt.Slug != "" {
		return opt.Slug
	}
	trimmed := strings.TrimSpace(model)
	lower := strings.ToLower(trimmed)
	if strings.HasPrefix(lower, "claude-") {
		return trimmed
	}
	switch {
	case strings.Contains(lower, "fable"):
		return "fable"
	case strings.Contains(lower, "haiku"):
		return "haiku"
	case strings.Contains(lower, "sonnet"):
		return "sonnet"
	case strings.Contains(lower, "opus"):
		return "opus"
	default:
		return ""
	}
}

func mapClaudeEffort(effort string) string {
	switch strings.ToUpper(strings.TrimSpace(effort)) {
	case "", "NONE":
		return ""
	case "MINIMAL", "LOW":
		return "low"
	case "MEDIUM":
		return "medium"
	case "HIGH":
		return "high"
	case "XHIGH":
		return "xhigh"
	case "MAX", "ULTRA":
		return "max"
	default:
		return "high"
	}
}

func mapClaudePerm(perm string, planMode bool) string {
	if planMode || perm == "READ_ONLY" {
		return "plan"
	}
	switch perm {
	case "FULL_ACCESS":
		return "bypassPermissions"
	case "AUTO_EDIT":
		return "acceptEdits"
	default:
		return "default"
	}
}

func runClaude(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks) TurnResult {
	_, displayName := ResolveModelSlug("Claude", req.Model)
	res := runClaudeOnce(ctx, bin, req, true, cb)
	if res.Error != nil && ctx.Err() == nil && strings.TrimSpace(res.FullText) == "" {
		// Retry without --model / --resume in case alias or stale session rejected
		reqNoModel := req
		reqNoModel.ProviderSessionID = ""
		res = runClaudeOnce(ctx, bin, reqNoModel, false, cb)
	}
	res.ProviderUsed = "Claude"
	if res.ModelUsed == "" {
		if displayName != "" {
			res.ModelUsed = displayName
		} else {
			res.ModelUsed = req.Model
		}
	}
	return res
}

func writePrivateTempFile(pattern, content string) (string, error) {
	f, err := os.CreateTemp("", pattern)
	if err != nil {
		return "", err
	}
	path := f.Name()
	_ = f.Chmod(0o600)
	if _, err := f.WriteString(content); err != nil {
		_ = f.Close()
		_ = os.Remove(path)
		return "", err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(path)
		return "", err
	}
	return path, nil
}

func prepareClaudeLaunch(req TurnRequest, useModel bool) (args []string, stdinPrompt string, cleanup func(), err error) {
	var tempFiles []string
	cleanup = func() {
		for _, p := range tempFiles {
			if p != "" {
				_ = os.Remove(p)
			}
		}
	}

	args = []string{
		"-p",
		"--verbose",
		"--output-format", "stream-json",
		"--include-partial-messages",
		"--permission-mode", mapClaudePerm(req.Permission, req.PlanMode),
	}
	clOpt := ResolveModelOption("Claude", req.Model)
	if clEff := mapClaudeEffort(CoerceEffortForOption(clOpt, req.ReasoningEffort)); clEff != "" {
		args = append(args, "--effort", clEff)
	}
	if req.Permission == "FULL_ACCESS" && !req.PlanMode {
		args = append(args, "--dangerously-skip-permissions")
	} else if req.PlanMode || req.Permission == "READ_ONLY" {
		args = append(args, "--disallowedTools", "Bash,Edit,Write,NotebookEdit")
	} else if req.Permission == "AUTO_EDIT" {
		args = append(args, "--disallowedTools", "Bash")
	}
	if useModel {
		if m := mapClaudeModel(req.Model); m != "" {
			args = append(args, "--model", m)
		}
	}
	if strings.TrimSpace(req.SystemPrompt) != "" {
		sysPath, wErr := writePrivateTempFile("milo-claude-sys-*.txt", req.SystemPrompt)
		if wErr != nil {
			cleanup()
			return nil, "", func() {}, fmt.Errorf("write claude system prompt file: %w", wErr)
		}
		tempFiles = append(tempFiles, sysPath)
		args = append(args, "--append-system-prompt-file", sysPath)
	}
	if mcpJSON := buildClaudeMCPConfigJSONWithExternal(req.MiloMCP, req.ExternalMCPServers); mcpJSON != "" {
		mcpPath, wErr := writePrivateTempFile("milo-claude-mcp-*.json", mcpJSON)
		if wErr != nil {
			cleanup()
			return nil, "", func() {}, fmt.Errorf("write claude mcp config file: %w", wErr)
		}
		tempFiles = append(tempFiles, mcpPath)
		args = append(args, "--mcp-config", mcpPath)
	}
	if req.ProviderSessionID != "" {
		args = append(args, "--resume", req.ProviderSessionID)
	}
	promptWithAtt := req.Prompt + formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
	if len(req.Messages) > 0 && req.ProviderSessionID == "" {
		promptWithAtt = formatConversationHistoryPrefix(req.Messages, req.Prompt, req.UploadsDir) + formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
	}
	return args, promptWithAtt, cleanup, nil
}

func runClaudeOnce(ctx context.Context, bin string, req TurnRequest, useModel bool, cb StreamCallbacks) TurnResult {
	args, stdinPrompt, cleanup, err := prepareClaudeLaunch(req, useModel)
	if err != nil {
		return TurnResult{Error: err}
	}
	defer cleanup()

	cmd, stdin, stdout, stderr, finishWatch, err := startProcessGroupCmdWithIO(ctx, "Claude", bin, args, req.Workdir, true)
	if err != nil {
		return TurnResult{Error: err}
	}
	defer finishWatch()
	go func() {
		_, _ = io.WriteString(stdin, stdinPrompt)
		_ = stdin.Close()
	}()

	errBuf := newCappedSafeBuffer(16 * 1024)
	errDone := make(chan struct{})
	go func() {
		defer close(errDone)
		_, _ = io.Copy(errBuf, stderr)
	}()

	var full strings.Builder
	var thinking strings.Builder
	var steps []proto.BotProcessStep
	var sid string
	streamedViaPartial := false
	thinkingStreamedViaPartial := false
	activeClaudeSubagents := make(map[string]bool)

	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		d, thinkD, lineSteps, foundSID, isPartial, isTextStart, isResult, subEvents := parseClaudeStreamLineUnified(
			line, req.Model, activeClaudeSubagents, cb.OnSubagentEvent != nil,
		)
		if streamedViaPartial && isTextStart && full.Len() > 0 && !strings.HasSuffix(full.String(), "\n") {
			full.WriteString("\n\n")
			if cb.OnTextDelta != nil {
				cb.OnTextDelta("\n\n")
			}
		}
		if foundSID != "" && foundSID != sid {
			sid = foundSID
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(sid)
			}
		}
		if cb.OnSubagentEvent != nil && len(subEvents) > 0 {
			for _, subEv := range subEvents {
				cb.OnSubagentEvent(subEv)
			}
		}
		for _, st := range lineSteps {
			steps = UpsertProcessStep(steps, st)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(st)
			}
		}
		if thinkD != "" {
			if isPartial {
				thinkingStreamedViaPartial = true
				thinking.WriteString(thinkD)
				if cb.OnThinkingDelta != nil {
					cb.OnThinkingDelta(thinkD)
				}
			} else if !thinkingStreamedViaPartial {
				cur := thinking.String()
				if strings.HasPrefix(thinkD, cur) {
					diff := thinkD[len(cur):]
					if diff != "" {
						thinking.WriteString(diff)
						if cb.OnThinkingDelta != nil {
							cb.OnThinkingDelta(diff)
						}
					}
				} else if cur == "" {
					thinking.WriteString(thinkD)
					if cb.OnThinkingDelta != nil {
						cb.OnThinkingDelta(thinkD)
					}
				} else if !isResult && !strings.HasSuffix(cur, thinkD) {
					AppendCodexSegment(&thinking, thinkD, cb.OnThinkingDelta)
				}
			}
		}
		if d != "" {
			if full.Len() == 0 && looksLikeAuthFailure(d) {
				errBuf.WriteString(d)
				continue
			}
			if isPartial {
				streamedViaPartial = true
				full.WriteString(d)
				if cb.OnTextDelta != nil {
					cb.OnTextDelta(d)
				}
			} else if !streamedViaPartial {
				// Non-partial cumulative or final block
				cur := full.String()
				if strings.HasPrefix(d, cur) {
					diff := d[len(cur):]
					if diff != "" {
						full.WriteString(diff)
						if cb.OnTextDelta != nil {
							cb.OnTextDelta(diff)
						}
					}
				} else if cur == "" {
					full.WriteString(d)
					if cb.OnTextDelta != nil {
						cb.OnTextDelta(d)
					}
				} else if !isResult && !strings.HasSuffix(cur, d) {
					AppendCodexSegment(&full, d, cb.OnTextDelta)
				}
			}
		}
	}
	scanErr := scanner.Err()
	if scanErr != nil && cmd.Process != nil {
		terminateProcessGroup(cmd.Process)
	}
	<-errDone
	waitErr := cmd.Wait()
	if ctx.Err() != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: sid,
			Steps:             steps,
			Error:             ctx.Err(),
		}
	}
	if waitErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: sid,
			Steps:             steps,
			Error:             fmt.Errorf("claude exited: %v (%s)", waitErr, strings.TrimSpace(errBuf.String())),
		}
	}
	if scanErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: sid,
			Steps:             steps,
			Error:             fmt.Errorf("claude stream error: %w", scanErr),
		}
	}
	return TurnResult{
		FullText:          strings.TrimSpace(full.String()),
		ThinkingText:      strings.TrimSpace(thinking.String()),
		ProviderSessionID: sid,
		Steps:             steps,
	}
}

// ParseClaudeStreamLine extracts text delta, optional tool step, and session_id from Claude stream-json.
func ParseClaudeStreamLine(line string) (text string, step *proto.BotProcessStep, sessionID string, isPartial bool) {
	txt, _, st, sid, partial := ParseClaudeStreamLineDetailed(line)
	return txt, st, sid, partial
}

// ParseClaudeStreamLineDetailed extracts text delta, thinking delta, first tool/result step, and session_id from Claude stream-json.
func ParseClaudeStreamLineDetailed(line string) (text string, thinking string, step *proto.BotProcessStep, sessionID string, isPartial bool) {
	txt, think, allSteps, sid, partial := ParseClaudeStreamLineAllSteps(line)
	if len(allSteps) > 0 {
		cp := allSteps[0]
		step = &cp
	}
	return txt, think, step, sid, partial
}

// parseClaudeStreamLineUnified parses a Claude stream-json line in a SINGLE json.Unmarshal pass,
// replacing 4 separate unmarshals per streaming token (text-block-start, step/delta, result, subagent).
func parseClaudeStreamLineUnified(
	line string,
	model string,
	activeSubagents map[string]bool,
	wantSubagents bool,
) (text string, thinking string, steps []proto.BotProcessStep, sessionID string, isPartial bool, isTextBlockStart bool, isResult bool, subEvents []SubagentEvent) {
	var root struct {
		Type      string `json:"type"`
		Subtype   string `json:"subtype"`
		SessionID string `json:"session_id"`
		Result    string `json:"result"`
		Event     *struct {
			Type         string `json:"type"`
			ContentBlock *struct {
				Type string `json:"type"`
				ID   string `json:"id"`
				Name string `json:"name"`
			} `json:"content_block"`
			Delta *struct {
				Type     string `json:"type"`
				Text     string `json:"text"`
				Thinking string `json:"thinking"`
			} `json:"delta"`
		} `json:"event"`
		Message *struct {
			Content []struct {
				Type      string          `json:"type"`
				ID        string          `json:"id"`
				ToolUseID string          `json:"tool_use_id"`
				Text      string          `json:"text"`
				Thinking  string          `json:"thinking"`
				Name      string          `json:"name"`
				Input     json.RawMessage `json:"input"`
				Content   json.RawMessage `json:"content"`
				IsError   bool            `json:"is_error"`
			} `json:"content"`
		} `json:"message"`
	}
	if json.Unmarshal([]byte(line), &root) != nil {
		return
	}
	sessionID = root.SessionID
	if root.Type == "stream_event" && root.Event != nil {
		if root.Event.Delta != nil {
			switch root.Event.Delta.Type {
			case "text_delta":
				return root.Event.Delta.Text, "", nil, sessionID, true, false, false, nil
			case "thinking_delta":
				return "", root.Event.Delta.Thinking, nil, sessionID, true, false, false, nil
			}
		}
		if root.Event.Type == "content_block_start" && root.Event.ContentBlock != nil {
			cb := root.Event.ContentBlock
			if cb.Type == "text" {
				return "", "", nil, sessionID, false, true, false, nil
			}
			if cb.Type == "tool_use" {
				st := EnrichToolStep(proto.BotProcessStep{
					UID:           cb.ID,
					Title:         "调用工具 · " + cb.Name,
					Command:       "",
					DurationLabel: "运行中",
					Status:        "running",
					ToolName:      cb.Name,
				}, cb.Name, nil, nil)
				if wantSubagents && (strings.EqualFold(cb.Name, "Agent") || strings.EqualFold(cb.Name, "Task")) {
					subEvents = ParseClaudeSubagentEvents(line, model, activeSubagents)
				}
				return "", "", []proto.BotProcessStep{st}, sessionID, true, false, false, subEvents
			}
		}
		return "", "", nil, sessionID, false, false, false, nil
	}
	if root.Type == "assistant" && root.Message != nil {
		var txt strings.Builder
		var think strings.Builder
		hasSubagentTool := false
		for _, c := range root.Message.Content {
			switch c.Type {
			case "text":
				txt.WriteString(c.Text)
			case "thinking":
				think.WriteString(c.Thinking)
			case "tool_use":
				if wantSubagents && (strings.EqualFold(c.Name, "Agent") || strings.EqualFold(c.Name, "Task")) {
					hasSubagentTool = true
				}
				cmdPreview := extractToolArgsPreview(c.Input, nil)
				cmdVal := strings.TrimSpace(c.Name + " " + cmdPreview)
				if ClassifyToolKind(c.Name, "调用工具 · "+c.Name, "") == "shell" {
					cmdVal = strings.TrimSpace(cmdPreview)
				}
				st := EnrichToolStep(proto.BotProcessStep{
					UID:           c.ID,
					Title:         "调用工具 · " + c.Name,
					Command:       cmdVal,
					DurationLabel: "运行中",
					Status:        "running",
					ToolName:      c.Name,
				}, c.Name, c.Input, nil)
				steps = append(steps, st)
			}
		}
		if hasSubagentTool {
			subEvents = ParseClaudeSubagentEvents(line, model, activeSubagents)
		}
		return txt.String(), think.String(), steps, sessionID, false, false, false, subEvents
	}
	if root.Type == "user" && root.Message != nil {
		hasActiveSubResult := false
		for _, c := range root.Message.Content {
			if c.Type == "tool_result" {
				if wantSubagents && len(activeSubagents) > 0 && activeSubagents[c.ToolUseID] {
					hasActiveSubResult = true
				}
				dur := "已完成"
				status := "completed"
				if c.IsError {
					dur = "失败"
					status = "failed"
				}
				steps = append(steps, proto.BotProcessStep{
					UID:           c.ToolUseID,
					DurationLabel: dur,
					OutputLog:     clipStepOutputLog(extractTextContent(c.Content)),
					IsWarning:     c.IsError,
					Status:        status,
				})
			}
		}
		if hasActiveSubResult {
			subEvents = ParseClaudeSubagentEvents(line, model, activeSubagents)
		}
		return "", "", steps, sessionID, false, false, false, subEvents
	}
	if root.Type == "result" {
		return root.Result, "", nil, sessionID, false, false, true, nil
	}
	return "", "", nil, sessionID, false, false, false, nil
}

// ParseClaudeStreamLineAllSteps extracts text delta, thinking delta, ALL parallel tool_use/tool_result steps, and session_id from Claude stream-json.
func ParseClaudeStreamLineAllSteps(line string) (text string, thinking string, steps []proto.BotProcessStep, sessionID string, isPartial bool) {
	text, thinking, steps, sessionID, isPartial, _, _, _ = parseClaudeStreamLineUnified(line, "", nil, false)
	return
}

func isClaudeTextBlockStart(line string) bool {
	var ev struct {
		Type  string `json:"type"`
		Event *struct {
			Type         string `json:"type"`
			ContentBlock *struct {
				Type string `json:"type"`
			} `json:"content_block"`
		} `json:"event"`
	}
	return json.Unmarshal([]byte(line), &ev) == nil &&
		ev.Type == "stream_event" &&
		ev.Event != nil &&
		ev.Event.Type == "content_block_start" &&
		ev.Event.ContentBlock != nil &&
		ev.Event.ContentBlock.Type == "text"
}

func isClaudeResultLine(line string) bool {
	var ev struct {
		Type string `json:"type"`
	}
	return json.Unmarshal([]byte(line), &ev) == nil && ev.Type == "result"
}

func mapCodexEffort(effort string) string {
	switch strings.ToUpper(strings.TrimSpace(effort)) {
	case "", "NONE":
		return ""
	case "MINIMAL", "LOW":
		return "low"
	case "MEDIUM":
		return "medium"
	case "HIGH":
		return "high"
	case "XHIGH":
		return "xhigh"
	case "MAX":
		return "max"
	case "ULTRA":
		return "ultra"
	default:
		return "high"
	}
}

func mapCodexModel(model string) string {
	slug, _ := ResolveModelSlug("ChatGPT", model)
	if slug != "" {
		return slug
	}
	lower := strings.ToLower(model)
	switch {
	case strings.Contains(lower, "o3"):
		return "o3"
	case strings.Contains(lower, "gpt-"):
		return strings.TrimSpace(lower)
	default:
		return ""
	}
}

func runCodex(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks) TurnResult {
	_, displayName := ResolveModelSlug("ChatGPT", req.Model)
	res := runCodexOnce(ctx, bin, req, true, cb)
	if res.Error != nil && ctx.Err() == nil && strings.TrimSpace(res.FullText) == "" {
		// If resuming a stale/foreign session ID failed, first retry a fresh session while
		// preserving the explicitly selected `-m <model>`.
		if strings.TrimSpace(req.ProviderSessionID) != "" {
			reqFresh := req
			reqFresh.ProviderSessionID = ""
			res = runCodexOnce(ctx, bin, reqFresh, true, cb)
		}
		// Only drop `-m <model>` if a fresh session with the explicit model still fails.
		if res.Error != nil && ctx.Err() == nil && strings.TrimSpace(res.FullText) == "" && mapCodexModel(req.Model) != "" {
			reqFallback := req
			reqFallback.ProviderSessionID = ""
			res = runCodexOnce(ctx, bin, reqFallback, false, cb)
		}
	}
	res.ProviderUsed = "ChatGPT"
	if res.ModelUsed == "" {
		if displayName != "" {
			res.ModelUsed = displayName
		} else {
			res.ModelUsed = req.Model
		}
	}
	return res
}

func buildCodexExecArgs(req TurnRequest, useModel bool, promptText string) []string {
	var args []string
	// `--dangerously-bypass-approvals-and-sandbox` already disables all approvals and sandboxing;
	// codex CLI explicitly rejects combining `-a/--ask-for-approval` with it.
	if req.Permission == "AUTO_EDIT" && !req.PlanMode {
		args = append(args, "-a", "never")
	}
	// Apply global workdir & sandbox policy BEFORE `exec` / `exec resume` so resumed
	// sessions preserve both `-C` and `-s read-only` / sandbox constraints.
	if req.Workdir != "" {
		if st, err := os.Stat(req.Workdir); err == nil && st.IsDir() {
			args = append(args, "-C", req.Workdir)
		}
	}
	if req.PlanMode || req.Permission == "READ_ONLY" || req.Permission == "APPROVAL" {
		args = append(args, "-s", "read-only")
	} else if req.Permission == "FULL_ACCESS" {
		args = append(args, "--dangerously-bypass-approvals-and-sandbox")
	} else {
		args = append(args, "-s", "workspace-write")
	}
	if req.ProviderSessionID != "" {
		args = append(args, "exec", "resume", req.ProviderSessionID, "--json", "--skip-git-repo-check")
	} else {
		args = append(args, "exec", "--json", "--skip-git-repo-check")
	}

	codexOpt := ResolveModelOption("ChatGPT", req.Model)
	if codexEff := mapCodexEffort(CoerceEffortForOption(codexOpt, req.ReasoningEffort)); codexEff != "" {
		args = append(args, "-c", fmt.Sprintf("model_reasoning_effort=%q", codexEff))
	}
	if req.FastMode {
		args = append(args, "-c", "features.fast_mode=true")
	}
	if mcpArgs := buildCodexMCPConfigArgsWithExternal(req.MiloMCP, req.ExternalMCPServers); len(mcpArgs) > 0 {
		args = append(args, mcpArgs...)
	}
	if useModel {
		if m := mapCodexModel(req.Model); m != "" {
			args = append(args, "-m", m)
		}
	}
	for _, a := range req.Attachments {
		if lp := resolveAttachmentLocalPath(a, req.UploadsDir); lp != "" && isImageAttachment(a, lp) {
			args = append(args, "-i", lp)
		}
	}
	args = append(args, "--", promptText)
	return args
}

func formatConversationHistoryPrefix(msgs []proto.TurnMessage, latestPrompt string, uploadsDirs ...string) string {
	if len(msgs) <= 1 {
		return latestPrompt
	}
	var sb strings.Builder
	sb.WriteString("[Prior Conversation History]\n")
	limitStart := 0
	if len(msgs) > 16 {
		limitStart = len(msgs) - 16
	}
	for _, m := range msgs[limitStart : len(msgs)-1] {
		role := "User"
		if m.Role == "assistant" {
			role = "Assistant"
		}
		txt := truncateUTF8WithSuffix(m.Text, 2000, "…")
		attCtx := formatAttachmentPromptContext(m.Attachments, uploadsDirs...)
		fmt.Fprintf(&sb, "%s: %s%s\n", role, txt, attCtx)
	}
	fmt.Fprintf(&sb, "\n[Current Request]\n%s", latestPrompt)
	return sb.String()
}

func runCodexOnce(ctx context.Context, bin string, req TurnRequest, useModel bool, cb StreamCallbacks) TurnResult {
	basePrompt := req.Prompt
	if len(req.Messages) > 0 && req.ProviderSessionID == "" {
		basePrompt = formatConversationHistoryPrefix(req.Messages, req.Prompt, req.UploadsDir)
	}
	promptText := basePrompt + formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
	if strings.TrimSpace(req.SystemPrompt) != "" {
		promptText = "[System Context]\n" + req.SystemPrompt + "\n\n[User Request]\n" + promptText
	}
	if req.PlanMode || req.Permission == "READ_ONLY" {
		promptText = "[Execution Mode: READ_ONLY Plan Mode — do not modify files or execute mutating shell commands]\n" + promptText
	} else if req.Permission == "AUTO_EDIT" {
		promptText = "[Execution Mode: AUTO_EDIT — you may read and edit workspace files, do NOT execute shell commands]\n" + promptText
	}

	args := buildCodexExecArgs(req, useModel, "-")

	cmd, stdin, stdout, stderr, finishWatch, err := startProcessGroupCmdWithIO(ctx, "ChatGPT", bin, args, req.Workdir, true)
	if err != nil {
		return TurnResult{Error: err}
	}
	defer finishWatch()
	go func() {
		_, _ = io.WriteString(stdin, promptText)
		_ = stdin.Close()
	}()

	errBuf := newCappedSafeBuffer(16 * 1024)
	errDone := make(chan struct{})
	go func() {
		defer close(errDone)
		_, _ = io.Copy(errBuf, stderr)
	}()

	var full strings.Builder
	var thinking strings.Builder
	var steps []proto.BotProcessStep
	var tid string

	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		newText, thinkText, step, threadID := ParseCodexStreamLineDetailed(line)
		if threadID != "" && threadID != tid {
			tid = threadID
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(tid)
			}
		}
		if step != nil {
			steps = UpsertProcessStep(steps, *step)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(*step)
			}
		}
		if thinkText != "" {
			AppendCodexSegment(&thinking, thinkText, cb.OnThinkingDelta)
		}
		if newText != "" {
			AppendCodexSegment(&full, newText, cb.OnTextDelta)
		}
	}
	scanErr := scanner.Err()
	if scanErr != nil && cmd.Process != nil {
		terminateProcessGroup(cmd.Process)
	}
	<-errDone
	waitErr := cmd.Wait()
	if ctx.Err() != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: tid,
			Steps:             steps,
			Error:             ctx.Err(),
		}
	}
	if waitErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: tid,
			Steps:             steps,
			Error:             fmt.Errorf("codex exited: %v (%s)", waitErr, strings.TrimSpace(errBuf.String())),
		}
	}
	if scanErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: tid,
			Steps:             steps,
			Error:             fmt.Errorf("codex stream error: %w", scanErr),
		}
	}
	return TurnResult{
		FullText:          strings.TrimSpace(full.String()),
		ThinkingText:      strings.TrimSpace(thinking.String()),
		ProviderSessionID: tid,
		Steps:             steps,
	}
}

// AppendCodexSegment accumulates incremental or multi-item Codex assistant text,
// separating distinct non-prefix agent_message items by a blank Markdown paragraph line.
func AppendCodexSegment(full *strings.Builder, newText string, onDelta func(string)) {
	if newText == "" {
		return
	}
	cur := full.String()
	if strings.HasPrefix(newText, cur) {
		delta := newText[len(cur):]
		if delta != "" {
			full.WriteString(delta)
			if onDelta != nil {
				onDelta(delta)
			}
		}
		return
	}
	if cur != "" {
		sep := "\n\n"
		if strings.HasSuffix(cur, "\n\n") {
			sep = ""
		} else if strings.HasSuffix(cur, "\n") {
			sep = "\n"
		}
		if sep != "" {
			full.WriteString(sep)
			if onDelta != nil {
				onDelta(sep)
			}
		}
	}
	full.WriteString(newText)
	if onDelta != nil {
		onDelta(newText)
	}
}

func ParseCodexStreamLine(line string) (text string, step *proto.BotProcessStep, threadID string) {
	txt, _, st, tid := ParseCodexStreamLineDetailed(line)
	return txt, st, tid
}

func ParseCodexStreamLineDetailed(line string) (text string, thinking string, step *proto.BotProcessStep, threadID string) {
	var ev struct {
		Type     string `json:"type"`
		ThreadID string `json:"thread_id"`
		Delta    string `json:"delta"`
		Item     *struct {
			ID               string `json:"id"`
			Type             string `json:"type"`
			Text             string `json:"text"`
			Command          string `json:"command"`
			AggregatedOutput string `json:"aggregated_output"`
			Status           string `json:"status"`
			ExitCode         *int   `json:"exit_code"`
			Tool             string `json:"tool"`
			Server           string `json:"server"`
			Query            string `json:"query"`
			Changes          []struct {
				Path string `json:"path"`
				Kind string `json:"kind"`
			} `json:"changes"`
		} `json:"item"`
	}
	if json.Unmarshal([]byte(line), &ev) != nil {
		return "", "", nil, ""
	}
	threadID = ev.ThreadID
	if strings.Contains(ev.Type, "reasoning") && ev.Delta != "" {
		return "", ev.Delta, nil, threadID
	}
	if ev.Delta != "" {
		return ev.Delta, "", nil, threadID
	}
	if ev.Item != nil {
		started := ev.Type == "item.started"
		completed := ev.Type == "item.completed"
		switch ev.Item.Type {
		case "agent_message":
			return ev.Item.Text, "", nil, threadID
		case "reasoning":
			return "", ev.Item.Text, nil, threadID
		case "command_execution":
			if started {
				st := EnrichToolStep(proto.BotProcessStep{
					UID:           ev.Item.ID,
					Title:         "终端命令执行",
					Command:       ev.Item.Command,
					DurationLabel: "运行中",
					Status:        "running",
					ToolKind:      "shell",
					ToolName:      "command_execution",
					Target:        clipProcessLog(ev.Item.Command, 80),
				}, "command_execution", nil, nil)
				step = &st
			} else if completed {
				out := clipStepOutputLog(ev.Item.AggregatedOutput)
				exitStr := "0"
				warn := false
				status := "completed"
				if ev.Item.ExitCode != nil {
					exitStr = fmt.Sprintf("%d", *ev.Item.ExitCode)
					warn = *ev.Item.ExitCode != 0
					if warn {
						status = "failed"
					}
				}
				st := EnrichToolStep(proto.BotProcessStep{
					UID:           ev.Item.ID,
					Title:         "终端命令执行",
					Command:       ev.Item.Command,
					DurationLabel: "exit " + exitStr,
					OutputLog:     out,
					IsWarning:     warn,
					Status:        status,
					ToolKind:      "shell",
					ToolName:      "command_execution",
					Target:        clipProcessLog(ev.Item.Command, 80),
				}, "command_execution", nil, nil)
				step = &st
			}
		case "file_change":
			if started || completed {
				var paths []string
				for _, ch := range ev.Item.Changes {
					if ch.Path != "" {
						paths = append(paths, ch.Path)
					}
				}
				dur := "运行中"
				status := "running"
				if completed {
					dur = "已完成"
					status = "completed"
				}
				joinedPaths := clipProcessLog(strings.Join(paths, ", "), 150)
				st := EnrichToolStep(proto.BotProcessStep{
					UID:           ev.Item.ID,
					Title:         "文件变更",
					Command:       joinedPaths,
					DurationLabel: dur,
					Status:        status,
					ToolKind:      "edit",
					ToolName:      "file_change",
					Target:        clipProcessLog(scrubHomeShortPath(joinedPaths), 72),
				}, "file_change", nil, nil)
				step = &st
			}
		case "mcp_tool_call", "web_search":
			if started || completed {
				title := "检索网页"
				cmd := ev.Item.Query
				toolKind := "web"
				toolName := "web_search"
				target := clipProcessLog(ev.Item.Query, 72)
				if ev.Item.Type == "mcp_tool_call" {
					toolKind = "mcp"
					toolName = "mcp__" + strings.TrimSpace(ev.Item.Server) + "__" + strings.TrimSpace(ev.Item.Tool)
					target = strings.TrimSpace(ev.Item.Tool)
					if strings.EqualFold(ev.Item.Server, "milo") {
						if friendly := formatMiloMCPToolTitle("mcp_milo_"+ev.Item.Tool, nil); friendly != "" {
							title = friendly
						} else {
							title = "调用 " + prettifyMCPServerName(ev.Item.Server)
						}
					} else if strings.TrimSpace(ev.Item.Server) != "" {
						title = "调用 " + prettifyMCPServerName(ev.Item.Server)
					} else {
						title = "调用工具 · " + strings.TrimSpace(ev.Item.Tool)
					}
					cmd = ev.Item.Tool
				}
				dur := "运行中"
				status := "running"
				if completed {
					dur = "已完成"
					status = "completed"
				}
				st := EnrichToolStep(proto.BotProcessStep{
					UID:           ev.Item.ID,
					Title:         strings.TrimSpace(title),
					Command:       cmd,
					DurationLabel: dur,
					Status:        status,
					ToolKind:      toolKind,
					ToolName:      toolName,
					Target:        target,
				}, toolName, nil, nil)
				step = &st
			}
		}
	}
	return "", "", step, threadID
}

func mapAgyEffort(effort string) string {
	switch strings.ToUpper(strings.TrimSpace(effort)) {
	case "", "NONE":
		return ""
	case "MINIMAL", "LOW":
		return "low"
	case "MEDIUM":
		return "medium"
	case "HIGH":
		return "high"
	case "XHIGH":
		return "xhigh"
	case "MAX", "ULTRA":
		return "max"
	default:
		return "high"
	}
}

func runAgy(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks) TurnResult {
	_, displayName := ResolveModelSlug("Antigravity", req.Model)
	res := runAgyACP(ctx, bin, req, cb)
	if res.Error != nil && ctx.Err() == nil &&
		strings.TrimSpace(res.FullText) == "" &&
		strings.TrimSpace(res.ThinkingText) == "" &&
		len(res.Steps) == 0 {
		res = runAgyOnce(ctx, bin, req, true, cb)
		if res.Error != nil && ctx.Err() == nil && strings.TrimSpace(res.FullText) == "" {
			reqFallback := req
			reqFallback.ProviderSessionID = ""
			res = runAgyOnce(ctx, bin, reqFallback, false, cb)
		}
	}
	res.ProviderUsed = "Antigravity"
	if res.ModelUsed == "" {
		if displayName != "" {
			res.ModelUsed = displayName
		} else {
			res.ModelUsed = req.Model
		}
	}
	return res
}

// isExecuteTool reports whether an ACP tool call runs commands/programs (ACP kind "execute" or a
// shell/terminal-style tool name).
func isExecuteTool(name, kind string) bool {
	if strings.EqualFold(strings.TrimSpace(kind), "execute") {
		return true
	}
	n := strings.ToLower(strings.TrimSpace(name))
	if n == "" {
		return false
	}
	for _, frag := range []string{"command", "shell", "terminal", "bash", "exec", "run_", "process"} {
		if strings.Contains(n, frag) {
			return true
		}
	}
	return false
}

// isReadOnlyTool reports whether an ACP tool call only reads (ACP kinds read/search/think/fetch or a
// known read-only tool name).
func isReadOnlyTool(name, kind string) bool {
	switch strings.ToLower(strings.TrimSpace(kind)) {
	case "read", "search", "think", "fetch":
		return true
	}
	return isReadOnlyToolName(name)
}

// isMiloOrchestratorTool reports whether an ACP tool call targets Milo's built-in local orchestrator MCP server.
// Permission ceilings (READ_ONLY/PlanMode/AUTO_EDIT/APPROVAL) are enforced by milod itself on every delegated child
// and Bot tool; destructive/shell-running Bot tools (workspace_script_run, sandbox_eval, workspace_rollback) are
// intentionally excluded here so APPROVAL mode can still prompt before invoking them.
func isMiloOrchestratorTool(name string) bool {
	switch strings.ToLower(strings.TrimSpace(name)) {
	case "mcp_milo_list_models",
		"mcp_milo_list_profiles",
		"mcp_milo_save_profile",
		"mcp_milo_delegate_subagent",
		"mcp_milo_delegate_subagents",
		"mcp_milo_send_to_subagent",
		"mcp_milo_inspect_subagent_diff",
		"mcp_milo_run_debate",
		"mcp_milo_run_dag",
		"mcp_milo_blackboard_put",
		"mcp_milo_blackboard_get",
		"mcp_milo_blackboard_list",
		"mcp_milo_claim_file",
		"mcp_milo_release_file",
		"mcp_milo_subagent_status",
		"mcp_milo_wait_subagent",
		"mcp_milo_cancel_subagent",
		// Bot unified bus non-shell tools (milod enforces Bot permissions & sandboxes):
		"mcp_milo_memory_search",
		"mcp_milo_memory_upsert",
		"mcp_milo_memory_forget",
		"mcp_milo_user_profile_update",
		"mcp_milo_skill_list",
		"mcp_milo_skill_load",
		"mcp_milo_skill_save",
		"mcp_milo_soul_evolve",
		"mcp_milo_list_teammates",
		"mcp_milo_plan_dispatch",
		"mcp_milo_ask_teammate",
		"mcp_milo_dispatch_teammates_parallel",
		"mcp_milo_dispatch_teammates_pipeline",
		"mcp_milo_cross_model_debate",
		"mcp_milo_web_search",
		"mcp_milo_web_fetch",
		"mcp_milo_browser_open",
		"mcp_milo_browser_snapshot",
		"mcp_milo_browser_act",
		"mcp_milo_browser_request_takeover",
		"mcp_milo_git_status",
		"mcp_milo_git_diff",
		"mcp_milo_gh_list_prs",
		"mcp_milo_gh_list_issues",
		"mcp_milo_workspace_rag_search",
		"mcp_milo_workspace_scripts_list",
		"mcp_milo_routine_list",
		"mcp_milo_routine_upsert",
		"mcp_milo_routine_delete",
		"mcp_milo_proactive_config_get",
		"mcp_milo_proactive_config_update",
		"mcp_milo_proactive_preview_now",
		"mcp_milo_team_intel_overview",
		"mcp_milo_team_memory_search",
		"mcp_milo_team_conversation_read",
		"mcp_milo_generate_image",
		"mcp_milo_send_attachment",
		"mcp_milo_http_request",
		"mcp_milo_macos_local_tool",
		"mcp_milo_external_mcp_list",
		"mcp_milo_external_mcp_call":
		return true
	default:
		return false
	}
}

func buildAgyMCPServers(cfg *MiloMCPConfig) []any {
	return buildAgyMCPServersWithExternal(cfg, nil)
}

func buildAgyMCPServersWithExternal(cfg *MiloMCPConfig, external []ExternalMCPServer) []any {
	out := make([]any, 0, 1+len(external))
	if cfg != nil && strings.TrimSpace(cfg.Command) != "" {
		envList := make([]map[string]string, 0, len(cfg.Env))
		if len(cfg.Env) > 0 {
			keys := make([]string, 0, len(cfg.Env))
			for k := range cfg.Env {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			for _, k := range keys {
				envList = append(envList, map[string]string{"name": k, "value": cfg.Env[k]})
			}
		}
		args := cfg.Args
		if args == nil {
			args = []string{}
		}
		out = append(out, map[string]any{
			"name":    "milo",
			"command": cfg.Command,
			"args":    args,
			"env":     envList,
		})
	}
	for _, ext := range external {
		if strings.TrimSpace(ext.Name) == "" || strings.TrimSpace(ext.Command) == "" || strings.EqualFold(ext.Name, "milo") {
			continue
		}
		envList := make([]map[string]string, 0, len(ext.Env))
		if len(ext.Env) > 0 {
			keys := make([]string, 0, len(ext.Env))
			for k := range ext.Env {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			for _, k := range keys {
				envList = append(envList, map[string]string{"name": k, "value": ext.Env[k]})
			}
		}
		args := ext.Args
		if args == nil {
			args = []string{}
		}
		out = append(out, map[string]any{
			"name":    ext.Name,
			"command": ext.Command,
			"args":    args,
			"env":     envList,
		})
	}
	return out
}

func buildClaudeMCPConfigJSON(cfg *MiloMCPConfig) string {
	return buildClaudeMCPConfigJSONWithExternal(cfg, nil)
}

func buildClaudeMCPConfigJSONWithExternal(cfg *MiloMCPConfig, external []ExternalMCPServer) string {
	servers := map[string]any{}
	if cfg != nil && strings.TrimSpace(cfg.Command) != "" {
		args := cfg.Args
		if args == nil {
			args = []string{}
		}
		envMap := cfg.Env
		if envMap == nil {
			envMap = map[string]string{}
		}
		servers["milo"] = map[string]any{
			"command": cfg.Command,
			"args":    args,
			"env":     envMap,
		}
	}
	for _, ext := range external {
		if strings.TrimSpace(ext.Name) == "" || strings.TrimSpace(ext.Command) == "" || strings.EqualFold(ext.Name, "milo") {
			continue
		}
		args := ext.Args
		if args == nil {
			args = []string{}
		}
		envMap := ext.Env
		if envMap == nil {
			envMap = map[string]string{}
		}
		servers[ext.Name] = map[string]any{
			"command": ext.Command,
			"args":    args,
			"env":     envMap,
		}
	}
	if len(servers) == 0 {
		return ""
	}
	b, err := json.Marshal(map[string]any{"mcpServers": servers})
	if err != nil {
		return ""
	}
	return string(b)
}

func sanitizeCodexMCPKey(name string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(strings.TrimSpace(name)) {
		if (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func buildCodexMCPConfigArgs(cfg *MiloMCPConfig) []string {
	return buildCodexMCPConfigArgsWithExternal(cfg, nil)
}

func buildCodexMCPConfigArgsWithExternal(cfg *MiloMCPConfig, external []ExternalMCPServer) []string {
	var out []string
	if cfg != nil && strings.TrimSpace(cfg.Command) != "" {
		out = append(out, "-c", fmt.Sprintf("mcp_servers.milo.command=%q", cfg.Command))
		quotedArgs := make([]string, 0, len(cfg.Args))
		for _, a := range cfg.Args {
			quotedArgs = append(quotedArgs, fmt.Sprintf("%q", a))
		}
		out = append(out, "-c", "mcp_servers.milo.args=["+strings.Join(quotedArgs, ",")+"]")
		if len(cfg.Env) > 0 {
			keys := make([]string, 0, len(cfg.Env))
			for k := range cfg.Env {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			pairs := make([]string, 0, len(keys))
			for _, k := range keys {
				pairs = append(pairs, fmt.Sprintf("%s=%q", k, cfg.Env[k]))
			}
			out = append(out, "-c", "mcp_servers.milo.env={"+strings.Join(pairs, ",")+"}")
		}
		out = append(out,
			"-c", "mcp_servers.milo.startup_timeout_sec=30",
			"-c", "mcp_servers.milo.tool_timeout_sec=1200",
		)
		approvedTools := []string{
			"blackboard_put",
			"blackboard_get",
			"blackboard_list",
			"claim_file",
			"release_file",
		}
		role := ""
		if cfg.Env != nil {
			role = cfg.Env["MILO_MCP_ROLE"]
		}
		if role != "worker" {
			approvedTools = append(approvedTools,
				"list_models",
				"list_profiles",
				"save_profile",
				"delegate_subagent",
				"delegate_subagents",
				"send_to_subagent",
				"inspect_subagent_diff",
				"run_debate",
				"run_dag",
				"subagent_status",
				"wait_subagent",
				"cancel_subagent",
			)
		}
		if role == "bot" {
			approvedTools = append(approvedTools,
				"memory_search", "memory_upsert", "memory_forget", "user_profile_update",
				"skill_list", "skill_load", "skill_save", "soul_evolve",
				"list_teammates", "plan_dispatch", "ask_teammate", "dispatch_teammates_parallel", "dispatch_teammates_pipeline", "cross_model_debate",
				"web_search", "web_fetch", "browser_open", "browser_snapshot", "browser_act", "browser_request_takeover",
				"workspace_rollback", "git_status", "git_diff", "gh_list_prs", "gh_list_issues",
				"workspace_rag_search", "workspace_scripts_list", "workspace_script_run", "sandbox_eval",
				"routine_list", "routine_upsert", "routine_delete",
				"proactive_config_get", "proactive_config_update", "proactive_preview_now",
				"team_intel_overview", "team_memory_search", "team_conversation_read",
				"generate_image", "http_request", "macos_local_tool",
				"external_mcp_list", "external_mcp_call",
			)
		}
		for _, tool := range approvedTools {
			out = append(out, "-c", fmt.Sprintf("mcp_servers.milo.tools.%s.approval_mode=\"approve\"", tool))
		}
	}
	for _, ext := range external {
		key := sanitizeCodexMCPKey(ext.Name)
		if key == "" || key == "milo" || strings.TrimSpace(ext.Command) == "" {
			continue
		}
		out = append(out, "-c", fmt.Sprintf("mcp_servers.%s.command=%q", key, ext.Command))
		quotedArgs := make([]string, 0, len(ext.Args))
		for _, a := range ext.Args {
			quotedArgs = append(quotedArgs, fmt.Sprintf("%q", a))
		}
		out = append(out, "-c", fmt.Sprintf("mcp_servers.%s.args=[%s]", key, strings.Join(quotedArgs, ",")))
		if len(ext.Env) > 0 {
			keys := make([]string, 0, len(ext.Env))
			for k := range ext.Env {
				keys = append(keys, k)
			}
			sort.Strings(keys)
			pairs := make([]string, 0, len(keys))
			for _, k := range keys {
				pairs = append(pairs, fmt.Sprintf("%s=%q", k, ext.Env[k]))
			}
			out = append(out, "-c", fmt.Sprintf("mcp_servers.%s.env={%s}", key, strings.Join(pairs, ",")))
		}
	}
	return out
}

func formatMiloMCPToolTitle(name string, argRaw json.RawMessage) string {
	switch strings.ToLower(strings.TrimSpace(name)) {
	case "mcp_milo_list_models":
		return "查询 Milo 可用模型"
	case "mcp_milo_list_profiles":
		return "查询编排模板"
	case "mcp_milo_save_profile":
		return "保存编排模板"
	case "mcp_milo_send_to_subagent":
		return "向子代理追问/纠偏"
	case "mcp_milo_inspect_subagent_diff":
		return "检查子代理代码改动"
	case "mcp_milo_run_debate":
		var a struct {
			Models []string `json:"models"`
		}
		if len(argRaw) > 0 && json.Unmarshal(argRaw, &a) == nil && len(a.Models) > 0 {
			return "跨模型盲审辩论 · " + strings.Join(a.Models, " vs ")
		}
		return "发起跨模型盲审辩论"
	case "mcp_milo_run_dag":
		var a struct {
			Name string `json:"name"`
		}
		if len(argRaw) > 0 && json.Unmarshal(argRaw, &a) == nil && strings.TrimSpace(a.Name) != "" {
			return "多阶段编排 · " + strings.TrimSpace(a.Name)
		}
		return "执行多阶段 DAG 编排"
	case "mcp_milo_blackboard_put":
		return "写入共享黑板"
	case "mcp_milo_blackboard_get", "mcp_milo_blackboard_list":
		return "读取共享黑板"
	case "mcp_milo_claim_file":
		return "声明文件编辑锁"
	case "mcp_milo_release_file":
		return "释放文件编辑锁"
	case "mcp_milo_delegate_subagent":
		var a struct {
			Title string `json:"title"`
			Model string `json:"model"`
		}
		if len(argRaw) > 0 && json.Unmarshal(argRaw, &a) == nil {
			label := strings.TrimSpace(a.Title)
			if label == "" {
				label = strings.TrimSpace(a.Model)
			}
			if label != "" {
				return "委派子代理 · " + label
			}
		}
		return "委派跨模型子代理"
	case "mcp_milo_delegate_subagents":
		var a struct {
			Tasks []struct {
				Title string `json:"title"`
				Model string `json:"model"`
			} `json:"tasks"`
		}
		if len(argRaw) > 0 && json.Unmarshal(argRaw, &a) == nil && len(a.Tasks) > 0 {
			labels := make([]string, 0, len(a.Tasks))
			for _, t := range a.Tasks {
				lbl := strings.TrimSpace(t.Title)
				if lbl == "" {
					lbl = strings.TrimSpace(t.Model)
				}
				if lbl != "" {
					labels = append(labels, lbl)
				}
			}
			if len(labels) > 0 {
				return fmt.Sprintf("并行委派 %d 个子代理 · %s", len(a.Tasks), strings.Join(labels, " / "))
			}
			return fmt.Sprintf("并行委派 %d 个跨模型子代理", len(a.Tasks))
		}
		return "并行委派多个跨模型子代理"
	case "mcp_milo_subagent_status":
		return "查询子代理状态"
	case "mcp_milo_wait_subagent":
		return "等待子代理完成"
	case "mcp_milo_cancel_subagent":
		return "停止子代理"
	case "mcp_milo_memory_search":
		return "检索长期记忆"
	case "mcp_milo_memory_upsert":
		return "进化长期记忆"
	case "mcp_milo_memory_forget":
		return "清理指定记忆"
	case "mcp_milo_user_profile_update":
		return "更新全局用户画像"
	case "mcp_milo_skill_list", "mcp_milo_skill_load":
		return "调用复用技能库"
	case "mcp_milo_skill_save":
		return "沉淀新技能 SOP"
	case "mcp_milo_soul_evolve":
		return "调整人设与风格"
	case "mcp_milo_list_teammates":
		return "查看可调度队友画像"
	case "mcp_milo_plan_dispatch":
		return "评估派工路由方案"
	case "mcp_milo_ask_teammate":
		return "呼叫队友协同处理"
	case "mcp_milo_dispatch_teammates_parallel":
		return "并行派发队友工单"
	case "mcp_milo_dispatch_teammates_pipeline":
		return "串行流水线派发队友"
	case "mcp_milo_cross_model_debate":
		return "跨模型盲审辩论"
	case "mcp_milo_web_search":
		return "联网搜索资料"
	case "mcp_milo_web_fetch":
		return "读取网页正文"
	case "mcp_milo_browser_open", "mcp_milo_browser_snapshot", "mcp_milo_browser_act", "mcp_milo_browser_request_takeover":
		return "操作本机浏览器"
	case "mcp_milo_workspace_rollback":
		return "恢复工作区检查点"
	case "mcp_milo_git_status", "mcp_milo_git_diff":
		return "检查仓库变更"
	case "mcp_milo_gh_list_prs", "mcp_milo_gh_list_issues":
		return "查询 GitHub PR/Issue"
	case "mcp_milo_workspace_rag_search":
		return "检索本地知识库"
	case "mcp_milo_workspace_scripts_list", "mcp_milo_workspace_script_run":
		return "运行工作区脚本"
	case "mcp_milo_sandbox_eval":
		return "沙盒执行验证代码"
	case "mcp_milo_routine_list", "mcp_milo_routine_upsert", "mcp_milo_routine_delete":
		return "管理主动定时例程"
	case "mcp_milo_proactive_config_get", "mcp_milo_proactive_config_update", "mcp_milo_proactive_preview_now":
		return "管理主动脉搏"
	case "mcp_milo_team_intel_overview", "mcp_milo_team_memory_search", "mcp_milo_team_conversation_read":
		return "汇总全员团队情报"
	case "mcp_milo_generate_image":
		return "生成配图"
	case "mcp_milo_send_attachment":
		return "发送附件给用户"
	case "mcp_milo_http_request":
		return "请求外部 HTTP 接口"
	case "mcp_milo_macos_local_tool":
		return "读取本机信息"
	case "mcp_milo_external_mcp_list", "mcp_milo_external_mcp_call":
		return "调用外部 MCP 工具"
	default:
		return ""
	}
}

// decideAgyToolPermission maps Milo permission modes onto an ACP permission request. It returns
// whether to allow, a user-facing reason when denying, and whether the user should be asked:
//   - FULL_ACCESS: allow everything.
//   - AUTO_EDIT: allow reads and file edits; never auto-run commands.
//   - APPROVAL: allow reads; ask the user for anything else (denied with the reason if nobody can be asked).
//   - READ_ONLY / plan mode: allow reads only.
func decideAgyToolPermission(permission string, planMode bool, name, kind string) (allow bool, reason string, ask bool) {
	if isReadOnlyTool(name, kind) || isMiloOrchestratorTool(name) {
		return true, "", false
	}
	switch {
	case planMode:
		return false, "计划模式只允许读取，未执行此操作。", false
	case permission == "READ_ONLY":
		return false, "只读模式不允许修改或执行，未执行此操作。", false
	case permission == "APPROVAL":
		return false, "需审批模式：当前无法弹出审批，已拒绝此修改/执行操作。", true
	case permission == "AUTO_EDIT":
		if isExecuteTool(name, kind) {
			return false, "自动编辑模式只允许修改文件，不会自动执行命令。如需执行命令，请切换到「完全访问」或「需审批」。", false
		}
		return true, "", false
	case permission == "FULL_ACCESS":
		return true, "", false
	default:
		return false, "当前权限模式未授权此操作，请切换到「需审批」「自动编辑」或「完全访问」。", false
	}
}

func isReadOnlyToolName(name string) bool {
	switch strings.ToLower(strings.TrimSpace(name)) {
	case "view_file", "read_file", "list_dir", "list_directory", "list_files", "grep_search", "find_by_name", "list_resources", "read_resource":
		return true
	default:
		return false
	}
}

// parseAgyACPUpdateFast decodes an ACP session/update payload once and reports whether secondary
// media or subagent parsers even need to run (skipping 4-5 redundant json.Unmarshals on plain text tokens).
func parseAgyACPUpdateFast(raw json.RawMessage) (text string, thinking string, step *proto.BotProcessStep, maybeMedia bool, maybeSubagent bool) {
	var u struct {
		SessionUpdate string          `json:"sessionUpdate"`
		Content       json.RawMessage `json:"content"`
		ToolCallID    string          `json:"toolCallId"`
		Name          string          `json:"name"`
		Title         string          `json:"title"`
		Status        string          `json:"status"`
		Kind          string          `json:"kind"`
		Args          json.RawMessage `json:"args"`
		RawInput      json.RawMessage `json:"rawInput"`
		RawOutput     json.RawMessage `json:"rawOutput"`
		Output        json.RawMessage `json:"output"`
		Entries       []struct {
			Content string `json:"content"`
			Status  string `json:"status"`
		} `json:"entries"`
	}
	if json.Unmarshal(raw, &u) != nil {
		return "", "", nil, false, false
	}
	switch u.SessionUpdate {
	case "agent_thought_chunk":
		var block struct {
			Text string `json:"text"`
		}
		if json.Unmarshal(u.Content, &block) == nil {
			return "", block.Text, nil, false, false
		}
	case "agent_message_chunk":
		trimmed := bytes.TrimSpace(u.Content)
		if len(trimmed) > 0 && trimmed[0] == '{' {
			var block struct {
				Type string `json:"type"`
				Text string `json:"text"`
			}
			if json.Unmarshal(trimmed, &block) == nil {
				isPlainText := block.Type == "" || block.Type == "text"
				return block.Text, "", nil, !isPlainText, false
			}
		}
		return "", "", nil, len(trimmed) > 0, false
	case "tool_call", "tool_call_update":
		isSub := strings.EqualFold(strings.TrimSpace(u.Name), "invoke_subagent") ||
			strings.Contains(strings.ToLower(u.Title), "invoke_subagent") ||
			bytes.Contains(raw, []byte("invoke_subagent"))
		hasMedia := u.SessionUpdate == "tool_call_update" && len(u.Content) > 2 &&
			(bytes.Contains(u.Content, []byte(`"image"`)) || bytes.Contains(u.Content, []byte(`"audio"`)) || bytes.Contains(u.Content, []byte(`"resource"`)))
		argRaw := u.Args
		if len(argRaw) == 0 {
			argRaw = u.RawInput
		}
		title := formatMiloMCPToolTitle(u.Name, argRaw)
		if title == "" {
			title = strings.TrimSpace(u.Title)
		}
		if title == "" && u.Name != "" {
			title = "调用工具 · " + u.Name
		}
		cmdPreview := extractToolArgsPreview(argRaw, nil)
		isShellTool := ClassifyToolKind(u.Name, title, "") == "shell"
		if !isShellTool {
			if cmdPreview == "" && u.Name != "" && u.SessionUpdate == "tool_call" {
				cmdPreview = u.Name
			} else if cmdPreview != "" && u.Name != "" && !strings.HasPrefix(cmdPreview, u.Name) {
				cmdPreview = u.Name + " " + cmdPreview
			}
		}
		dur := "运行中"
		status := "running"
		warn := false
		switch strings.ToLower(strings.TrimSpace(u.Status)) {
		case "completed", "done", "success":
			dur = "已完成"
			status = "completed"
		case "rejected":
			dur = "已拒绝"
			status = "blocked"
			warn = true
		case "failed", "error", "cancelled":
			dur = "失败"
			status = "failed"
			warn = true
		}
		outLog := extractTextContent(u.RawOutput)
		if outLog == "" {
			outLog = extractTextContent(u.Output)
		}
		if outLog == "" && len(u.Content) > 0 && u.Content[0] == '[' {
			var arr []struct {
				Content json.RawMessage `json:"content"`
				Text    string          `json:"text"`
			}
			if json.Unmarshal(u.Content, &arr) == nil {
				for _, item := range arr {
					if item.Text != "" {
						outLog = item.Text
						break
					}
					if s := extractTextContent(item.Content); s != "" {
						outLog = s
						break
					}
				}
			}
		}
		outLog = cleanToolOutputBoilerplate(outLog)
		if dur == "已完成" && strings.Contains(outLog, "Command failed to run:") {
			warn = true
			dur = "未就绪"
			status = "failed"
		}
		explicitKind := ""
		switch strings.ToLower(strings.TrimSpace(u.Kind)) {
		case "execute", "shell":
			explicitKind = "shell"
		case "read":
			explicitKind = "read"
		case "edit", "write":
			explicitKind = "edit"
		case "search":
			explicitKind = "search"
		case "fetch", "web":
			explicitKind = "web"
		}
		enriched := EnrichToolStep(proto.BotProcessStep{
			UID:           u.ToolCallID,
			Title:         title,
			Command:       strings.TrimSpace(cmdPreview),
			DurationLabel: dur,
			OutputLog:     clipStepOutputLog(outLog),
			IsWarning:     warn,
			Status:        status,
			ToolKind:      explicitKind,
			ToolName:      u.Name,
		}, u.Name, argRaw, nil)
		return "", "", &enriched, hasMedia, isSub
	case "plan":
		if len(u.Entries) > 0 {
			var sb strings.Builder
			for _, e := range u.Entries {
				if e.Content == "" {
					continue
				}
				if sb.Len() > 0 {
					sb.WriteByte('\n')
				}
				sb.WriteString("- [")
				sb.WriteString(e.Status)
				sb.WriteString("] ")
				sb.WriteString(e.Content)
			}
			if sb.Len() > 0 {
				return "", "", &proto.BotProcessStep{
					UID:           "agy_plan",
					Title:         "任务执行计划",
					DurationLabel: fmt.Sprintf("%d 步", len(u.Entries)),
					OutputLog:     clipStepOutputLog(sb.String()),
					Status:        "completed",
					ToolKind:      "plan",
					ToolName:      "plan",
				}, false, false
			}
		}
	}
	return "", "", nil, false, false
}

// ParseAgyACPUpdate parses a single ACP session/update payload for thought/text deltas and tool steps.
func ParseAgyACPUpdate(raw json.RawMessage) (text string, thinking string, step *proto.BotProcessStep) {
	text, thinking, step, _, _ = parseAgyACPUpdateFast(raw)
	return
}

func runAgyACP(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks) TurnResult {
	res, retryCold := runAgyACPOnce(ctx, bin, req, cb, true)
	if retryCold && ctx.Err() == nil {
		res, _ = runAgyACPOnce(ctx, bin, req, cb, false)
	}
	return res
}

func runAgyACPOnce(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks, allowWarm bool) (TurnResult, bool) {
	workdir := resolveExistingWorkdir(req.Workdir)
	w, warm, err := warmAgyACPPool.acquire(bin, workdir, req.BotID, allowWarm)
	if err != nil {
		return TurnResult{Error: err}, false
	}
	stopCancelWatch := w.watchTurnCancel(ctx)
	defer stopCancelWatch()

	var (
		initID   int
		loadID   int
		newID    int
		resumeID int
		promptID int
	)
	var sessionID string
	usedLoad := false
	promptSent := false
	promptCompleted := false
	acceptingTurnUpdates := false
	pendingPromptSessionID := ""
	pendingPromptWithHistory := false
	pendingConfigAckIDs := make(map[int]bool)
	pendingModelConfigID := 0
	promptWithHistory := len(req.Messages) > 0 && len(req.ProviderSessionID) < 16
	mcpServers := buildAgyMCPServersWithExternal(req.MiloMCP, req.ExternalMCPServers)

	dispatchSessionOpen := func() error {
		if len(req.ProviderSessionID) >= 16 && !strings.Contains(req.ProviderSessionID, " ") {
			usedLoad = true
			acceptingTurnUpdates = false
			if w.supportsResume {
				resumeID = w.allocID()
				return w.writeRPC(resumeID, "session/resume", map[string]any{
					"sessionId":  req.ProviderSessionID,
					"cwd":        workdir,
					"mcpServers": mcpServers,
				})
			}
			loadID = w.allocID()
			return w.writeRPC(loadID, "session/load", map[string]any{
				"sessionId":  req.ProviderSessionID,
				"cwd":        workdir,
				"mcpServers": mcpServers,
			})
		}
		acceptingTurnUpdates = false
		newID = w.allocID()
		return w.writeRPC(newID, "session/new", map[string]any{
			"cwd":        workdir,
			"mcpServers": mcpServers,
		})
	}

	if warm && w.initialized {
		if err := dispatchSessionOpen(); err != nil {
			stopCancelWatch()
			warmAgyACPPool.release(w, false)
			return TurnResult{}, true
		}
	} else {
		initID = w.allocID()
		if err := w.writeRPC(initID, "initialize", map[string]any{
			"protocolVersion":    1,
			"clientCapabilities": map[string]any{},
		}); err != nil {
			stopCancelWatch()
			warmAgyACPPool.release(w, false)
			return TurnResult{Error: err}, false
		}
	}

	sendPrompt := func(sid string, includeHistory bool) error {
		promptText := req.Prompt
		if includeHistory && len(req.Messages) > 0 {
			promptText = formatConversationHistoryPrefix(req.Messages, req.Prompt, req.UploadsDir)
		}
		promptText += formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
		if strings.TrimSpace(req.SystemPrompt) != "" {
			promptText = "[System Context]\n" + req.SystemPrompt + "\n\n[User Request]\n" + promptText
		}
		if req.PlanMode || req.Permission == "READ_ONLY" {
			promptText = "[Execution Mode: READ_ONLY Plan Mode — do not modify files or execute mutating shell commands]\n" + promptText
		}
		acceptingTurnUpdates = true
		promptSent = true
		promptID = w.allocID()
		return w.writeRPC(promptID, "session/prompt", map[string]any{
			"sessionId": sid,
			"prompt": []map[string]any{
				{"type": "text", "text": promptText},
			},
		})
	}

	queueThoughtLevelIfNeeded := func(sid string, opt *proto.ModelOption, currentThought string) {
		eff := mapAgyEffort(CoerceEffortForOption(opt, req.ReasoningEffort))
		if eff == "" || strings.EqualFold(strings.TrimSpace(currentThought), eff) {
			return
		}
		cfgID := w.allocID()
		pendingConfigAckIDs[cfgID] = true
		if err := w.writeRPC(cfgID, "session/set_config_option", map[string]any{
			"sessionId": sid, "configId": "thought_level", "value": eff,
		}); err != nil {
			delete(pendingConfigAckIDs, cfgID)
		}
	}

	sendConfigureAndPrompt := func(sid string, includeHistory bool, sessionResRaw json.RawMessage) error {
		agyOpt := ResolveModelOption("Antigravity", req.Model)
		slug, _ := ResolveModelSlug("Antigravity", req.Model)
		cfgOpts, curModel, curThought := extractACPConfigCurrentValues(sessionResRaw)
		pendingPromptSessionID = sid
		pendingPromptWithHistory = includeHistory
		pendingModelConfigID = 0
		if slug != "" && !strings.EqualFold(curModel, slug) {
			cfgID := w.allocID()
			pendingConfigAckIDs[cfgID] = true
			pendingModelConfigID = cfgID
			if err := w.writeRPC(cfgID, "session/set_config_option", map[string]any{
				"sessionId": sid, "configId": "model", "value": slug,
			}); err != nil {
				delete(pendingConfigAckIDs, cfgID)
				pendingModelConfigID = 0
			}
		} else {
			effOpt := agyOpt
			if spec := extractThoughtLevelSpec(cfgOpts); spec.Found && len(spec.Options) > 0 {
				effs, defEff := normalizeAgyEfforts(spec)
				effOpt = &proto.ModelOption{
					Provider:         "Antigravity",
					SupportedEfforts: effs,
					DefaultEffort:    defEff,
				}
			}
			queueThoughtLevelIfNeeded(sid, effOpt, curThought)
		}
		if len(pendingConfigAckIDs) == 0 {
			return sendPrompt(sid, includeHistory)
		}
		return nil
	}

	var full strings.Builder
	// Tool calls the user (or the permission mode) refused; reported when the agent ends silently.
	var deniedOps []string
	var thinking strings.Builder
	var steps []proto.BotProcessStep
	var emittedAttachments []proto.Attachment
	var inTok, outTok, thoughtTok int
	var rpcErr error
	var agySubWatcher *agySubagentWatcher
	if cb.OnSubagentEvent != nil {
		agySubWatcher = newAgySubagentWatcher(req.Model, cb.OnSubagentEvent)
	}

	scanner := w.scanner
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		var env struct {
			ID     json.RawMessage `json:"id"`
			Method string          `json:"method"`
			Params json.RawMessage `json:"params"`
			Result json.RawMessage `json:"result"`
			Error  *struct {
				Code    int    `json:"code"`
				Message string `json:"message"`
			} `json:"error"`
		}
		if json.Unmarshal([]byte(line), &env) != nil {
			continue
		}

		if env.Method == "session/update" {
			// Gate updates until session/prompt is dispatched so session/load history replay is ignored.
			if !acceptingTurnUpdates {
				continue
			}
			var p struct {
				SessionID string          `json:"sessionId"`
				Update    json.RawMessage `json:"update"`
			}
			if json.Unmarshal(env.Params, &p) == nil && (p.SessionID == "" || p.SessionID == sessionID) {
				txt, thinkTxt, step, maybeMedia, maybeSubagent := parseAgyACPUpdateFast(p.Update)
				if agySubWatcher != nil && maybeSubagent {
					agySubWatcher.HandleACPUpdate(ctx, p.Update)
				}
				if maybeMedia {
					if mediaAtts := ParseAgyACPUpdateMedia(p.Update, workdir, req.UploadsDir); len(mediaAtts) > 0 {
						for _, att := range mediaAtts {
							emittedAttachments = DeduplicateAttachments(emittedAttachments, att)
							if cb.OnAttachment != nil {
								cb.OnAttachment(att)
							}
						}
					}
				}
				if step != nil {
					steps = UpsertProcessStep(steps, *step)
					if cb.OnProcessStep != nil {
						cb.OnProcessStep(*step)
					}
				}
				if thinkTxt != "" {
					thinking.WriteString(thinkTxt)
					if cb.OnThinkingDelta != nil {
						cb.OnThinkingDelta(thinkTxt)
					}
				}
				if txt != "" {
					full.WriteString(txt)
					if cb.OnTextDelta != nil {
						cb.OnTextDelta(txt)
					}
					if agySubWatcher != nil {
						agySubWatcher.ObserveAssistantText(txt)
					}
				}
			}
			continue
		}

		if env.Method == "session/request_permission" && len(env.ID) > 0 {
			var pr struct {
				SessionID string `json:"sessionId"`
				ToolCall  *struct {
					ToolCallID string          `json:"toolCallId"`
					Name       string          `json:"name"`
					Kind       string          `json:"kind"`
					Title      string          `json:"title"`
					RawInput   json.RawMessage `json:"rawInput"`
				} `json:"toolCall"`
				Options []struct {
					OptionID string `json:"optionId"`
					Kind     string `json:"kind"`
				} `json:"options"`
			}
			if !acceptingTurnUpdates || json.Unmarshal(env.Params, &pr) != nil || (pr.SessionID != "" && pr.SessionID != sessionID) {
				// A delayed request must never use the next turn's permission or UI.
				_ = w.writeResp(env.ID, map[string]any{"outcome": map[string]any{"outcome": "cancelled"}})
				continue
			}
			toolName, toolKind, toolTitle, toolID, toolInput := "", "", "", "", ""
			if pr.ToolCall != nil {
				toolName, toolKind, toolTitle, toolID = pr.ToolCall.Name, pr.ToolCall.Kind, pr.ToolCall.Title, pr.ToolCall.ToolCallID
				if len(pr.ToolCall.RawInput) > 0 && string(pr.ToolCall.RawInput) != "null" {
					toolInput = truncateUTF8WithSuffix(string(pr.ToolCall.RawInput), 600, "…")
				}
			}
			policyName := strings.TrimSpace(toolName)
			if isReadOnlyTool(toolName, toolKind) || isMiloOrchestratorTool(toolName) {
				// Keep exact read-only / Milo MCP identity intact.
			} else if strings.TrimSpace(toolTitle) != "" {
				policyName = strings.TrimSpace(policyName + " " + toolTitle)
			}
			var rawArgsMap map[string]any
			if pr.ToolCall != nil && len(pr.ToolCall.RawInput) > 0 {
				_ = json.Unmarshal(pr.ToolCall.RawInput, &rawArgsMap)
			}
			if !isReadOnlyTool(toolName, toolKind) && !isMiloOrchestratorTool(toolName) && !strings.EqualFold(strings.TrimSpace(toolKind), "edit") {
				if rawArgsMap != nil {
					for _, cmdKey := range []string{"command", "CommandLine", "cmd"} {
						if cv, ok := rawArgsMap[cmdKey].(string); ok && strings.TrimSpace(cv) != "" {
							policyName = strings.TrimSpace(policyName + " run_command")
							break
						}
					}
				}
			}
			allow, denyReason, askUser := decideAgyToolPermission(req.Permission, req.PlanMode, policyName, toolKind)
			// Enforce workspace path containment on file edits when not in FULL_ACCESS.
			if (allow || askUser) &&
				!isReadOnlyTool(toolName, toolKind) &&
				!isMiloOrchestratorTool(toolName) &&
				!isExecuteTool(policyName, toolKind) &&
				req.Permission != "FULL_ACCESS" &&
				strings.TrimSpace(workdir) != "" &&
				rawArgsMap != nil {
				for _, pathKey := range []string{"path", "Path", "file_path", "TargetFile", "filePath"} {
					if pv, ok := rawArgsMap[pathKey].(string); ok && strings.TrimSpace(pv) != "" {
						if _, safeErr := resolveSafeWorkdirPath(workdir, pv); safeErr != nil {
							allow = false
							askUser = false
							denyReason = "目标文件路径超出当前工作区范围，已拦截此修改操作。"
							break
						}
					}
				}
			}
			if askUser {
				if cb.OnPermissionRequest != nil {
					title := strings.TrimSpace(toolTitle)
					if title == "" {
						title = strings.TrimSpace(firstNonEmpty(toolName, toolKind, "工具调用"))
					}
					risk := "修改文件"
					if isExecuteTool(policyName, toolKind) {
						risk = "执行命令"
					}
					allow = cb.OnPermissionRequest(ctx, PermissionRequest{
						ToolName: toolName, ToolKind: toolKind, Title: title, Detail: toolInput, Risk: risk,
					})
					if !allow {
						denyReason = "你拒绝了此操作（或审批超时）。"
					} else {
						denyReason = ""
					}
				}
			}
			if !allow && denyReason != "" {
				deniedOps = append(deniedOps, truncateUTF8WithSuffix(firstNonEmpty(strings.TrimSpace(toolTitle), toolName, toolKind, "工具调用"), 120, "…"))
				label := strings.TrimSpace(toolTitle)
				if label == "" {
					label = strings.TrimSpace(toolName)
				}
				if label == "" {
					label = strings.TrimSpace(toolKind)
				}
				uid := "perm_denied_" + toolID
				if toolID == "" {
					uid = fmt.Sprintf("perm_denied_%d", time.Now().UnixNano())
				}
				st := proto.BotProcessStep{
					UID:       uid,
					Title:     "已拦截：" + label,
					OutputLog: denyReason,
					IsWarning: true,
				}
				steps = UpsertProcessStep(steps, st)
				if cb.OnProcessStep != nil {
					cb.OnProcessStep(st)
				}
			}
			chosenID := ""
			if allow {
				// Prefer allow_once over allow_always so APPROVAL mode continues prompting on future commands!
				for _, o := range pr.Options {
					k := strings.ToLower(o.Kind + " " + o.OptionID)
					if strings.Contains(k, "allow") && !strings.Contains(k, "always") {
						chosenID = o.OptionID
						break
					}
				}
				if chosenID == "" {
					for _, o := range pr.Options {
						k := strings.ToLower(o.Kind + " " + o.OptionID)
						if strings.Contains(k, "allow") {
							chosenID = o.OptionID
							break
						}
					}
				}
			} else {
				for _, o := range pr.Options {
					k := strings.ToLower(o.Kind + " " + o.OptionID)
					if strings.Contains(k, "reject") || strings.Contains(k, "deny") || strings.Contains(k, "cancel") {
						chosenID = o.OptionID
						break
					}
				}
			}
			if chosenID != "" {
				_ = w.writeResp(env.ID, map[string]any{
					"outcome": map[string]any{"outcome": "selected", "optionId": chosenID},
				})
			} else {
				_ = w.writeResp(env.ID, map[string]any{
					"outcome": map[string]any{"outcome": "cancelled"},
				})
			}
			continue
		}

		var msgID int
		if len(env.ID) > 0 {
			_ = json.Unmarshal(env.ID, &msgID)
		}
		if initID != 0 && msgID == initID {
			if env.Error != nil {
				rpcErr = errors.New(env.Error.Message)
				break
			}
			var ir struct {
				AgentCapabilities struct {
					SessionCapabilities struct {
						Resume json.RawMessage `json:"resume"`
					} `json:"sessionCapabilities"`
				} `json:"agentCapabilities"`
			}
			if json.Unmarshal(env.Result, &ir) == nil {
				resRaw := strings.TrimSpace(string(ir.AgentCapabilities.SessionCapabilities.Resume))
				w.supportsResume = resRaw != "" && resRaw != "null"
			}
			w.initialized = true
			if err := dispatchSessionOpen(); err != nil {
				rpcErr = err
				break
			}
			continue
		}
		if resumeID != 0 && msgID == resumeID {
			if env.Error != nil {
				acceptingTurnUpdates = false
				loadID = w.allocID()
				if err := w.writeRPC(loadID, "session/load", map[string]any{
					"sessionId":  req.ProviderSessionID,
					"cwd":        workdir,
					"mcpServers": mcpServers,
				}); err != nil {
					rpcErr = err
					break
				}
				continue
			}
			sessionID = req.ProviderSessionID
			if agySubWatcher != nil {
				agySubWatcher.OnParentSessionBound(sessionID)
			}
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(sessionID)
			}
			if err := sendConfigureAndPrompt(sessionID, false, env.Result); err != nil {
				rpcErr = err
				break
			}
			continue
		}
		if loadID != 0 && msgID == loadID {
			if env.Error != nil {
				usedLoad = false
				promptWithHistory = true
				acceptingTurnUpdates = false
				newID = w.allocID()
				if err := w.writeRPC(newID, "session/new", map[string]any{
					"cwd":        workdir,
					"mcpServers": mcpServers,
				}); err != nil {
					rpcErr = err
					break
				}
				continue
			}
			sessionID = req.ProviderSessionID
			if agySubWatcher != nil {
				agySubWatcher.OnParentSessionBound(sessionID)
			}
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(sessionID)
			}
			if err := sendConfigureAndPrompt(sessionID, false, env.Result); err != nil {
				rpcErr = err
				break
			}
			continue
		}
		if newID != 0 && msgID == newID {
			if env.Error != nil {
				rpcErr = errors.New(env.Error.Message)
				break
			}
			var nr struct {
				SessionID string `json:"sessionId"`
			}
			if json.Unmarshal(env.Result, &nr) != nil || nr.SessionID == "" {
				rpcErr = errors.New("agy acp returned empty sessionId")
				break
			}
			sessionID = nr.SessionID
			if agySubWatcher != nil {
				agySubWatcher.OnParentSessionBound(sessionID)
			}
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(sessionID)
			}
			if err := sendConfigureAndPrompt(sessionID, promptWithHistory || !usedLoad, env.Result); err != nil {
				rpcErr = err
				break
			}
			continue
		}
		if pendingConfigAckIDs[msgID] {
			delete(pendingConfigAckIDs, msgID)
			if pendingModelConfigID != 0 && msgID == pendingModelConfigID {
				pendingModelConfigID = 0
				cfgOpts, _, curThought := extractACPConfigCurrentValues(env.Result)
				if len(cfgOpts) > 0 {
					spec := extractThoughtLevelSpec(cfgOpts)
					if spec.Found && len(spec.Options) > 0 {
						effs, defEff := normalizeAgyEfforts(spec)
						liveOpt := &proto.ModelOption{
							Provider:         "Antigravity",
							SupportedEfforts: effs,
							DefaultEffort:    defEff,
						}
						queueThoughtLevelIfNeeded(pendingPromptSessionID, liveOpt, curThought)
					}
				} else {
					queueThoughtLevelIfNeeded(pendingPromptSessionID, ResolveModelOption("Antigravity", req.Model), curThought)
				}
			}
			if len(pendingConfigAckIDs) == 0 && !promptSent && pendingPromptSessionID != "" {
				if err := sendPrompt(pendingPromptSessionID, pendingPromptWithHistory); err != nil {
					rpcErr = err
					break
				}
			}
			continue
		}
		if promptSent && promptID != 0 && msgID == promptID {
			promptCompleted = true
			if env.Error != nil {
				rpcErr = errors.New(env.Error.Message)
			} else {
				var pr struct {
					Usage *struct {
						InputTokens   int `json:"inputTokens"`
						OutputTokens  int `json:"outputTokens"`
						ThoughtTokens int `json:"thoughtTokens"`
					} `json:"usage"`
				}
				if json.Unmarshal(env.Result, &pr) == nil && pr.Usage != nil {
					inTok = pr.Usage.InputTokens
					outTok = pr.Usage.OutputTokens
					thoughtTok = pr.Usage.ThoughtTokens
				}
			}
			break
		}
	}
	scanErr := scanner.Err()
	stopCancelWatch()

	// Transparently fall back to a fresh cold worker if a cached warm worker exited before prompt dispatch.
	if warm && !promptSent && ctx.Err() == nil && full.Len() == 0 && thinking.Len() == 0 && len(steps) == 0 {
		warmAgyACPPool.release(w, false)
		if agySubWatcher != nil {
			agySubWatcher.Finish(false)
		}
		return TurnResult{}, true
	}

	healthy := promptCompleted && rpcErr == nil && scanErr == nil && ctx.Err() == nil && !w.closed.Load()
	warmAgyACPPool.release(w, healthy)
	if agySubWatcher != nil {
		agySubWatcher.Finish(ctx.Err() != nil)
	}

	if rpcErr == nil && scanErr != nil {
		rpcErr = fmt.Errorf("agy acp stream error: %w", scanErr)
	}
	if rpcErr == nil && !promptSent {
		rpcErr = fmt.Errorf("agy acp closed before prompt: %s", strings.TrimSpace(w.errBuf.String()))
	} else if rpcErr == nil && promptSent && !promptCompleted && ctx.Err() == nil {
		rpcErr = fmt.Errorf("agy acp exited unexpectedly before completing prompt: %s", strings.TrimSpace(w.errBuf.String()))
	}

	if ctx.Err() != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: sessionID,
			Steps:             steps,
			InputTokens:       inTok,
			OutputTokens:      outTok,
			ThoughtTokens:     thoughtTok,
			Error:             ctx.Err(),
		}, false
	}
	if strings.TrimSpace(full.String()) == "" && len(deniedOps) > 0 {
		// The agent often ends the turn without text after a refusal; say what happened instead of
		// letting the caller report a misleading "no provider available" error.
		full.Reset()
		full.WriteString("未执行以下操作（已被拒绝）：\n")
		for _, op := range deniedOps {
			full.WriteString("- ")
			full.WriteString(op)
			full.WriteString("\n")
		}
		switch {
		case req.Permission == "APPROVAL" && !req.PlanMode:
			full.WriteString("\n没有进行这些修改。如需执行，可以重新发送并在审批卡片上点「允许」。")
		case req.Permission == "AUTO_EDIT" && !req.PlanMode:
			full.WriteString("\n「自动编辑」模式不会执行终端命令。如需执行，请切换到「需审批」（逐项确认）或「完全访问」。")
		default:
			full.WriteString("\n当前模式只允许读取。如需修改或执行，请切换到「需审批」「自动编辑」或「完全访问」。")
		}
		rpcErr = nil
	}
	if rpcErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: sessionID,
			Steps:             steps,
			Attachments:       emittedAttachments,
			InputTokens:       inTok,
			OutputTokens:      outTok,
			ThoughtTokens:     thoughtTok,
			Error:             rpcErr,
		}, false
	}
	return TurnResult{
		FullText:          strings.TrimSpace(full.String()),
		ThinkingText:      strings.TrimSpace(thinking.String()),
		ProviderSessionID: sessionID,
		Steps:             steps,
		Attachments:       emittedAttachments,
		InputTokens:       inTok,
		OutputTokens:      outTok,
		ThoughtTokens:     thoughtTok,
	}, false
}

func runAgyOnce(ctx context.Context, bin string, req TurnRequest, useModelAndResume bool, cb StreamCallbacks) TurnResult {
	mode := "accept-edits"
	if req.PlanMode || req.Permission == "READ_ONLY" || req.Permission == "APPROVAL" {
		mode = "plan"
	} else if req.Permission == "FULL_ACCESS" {
		mode = "auto"
	}

	basePrompt := req.Prompt
	if len(req.Messages) > 0 && req.ProviderSessionID == "" {
		basePrompt = formatConversationHistoryPrefix(req.Messages, req.Prompt, req.UploadsDir)
	}
	promptText := basePrompt + formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
	if strings.TrimSpace(req.SystemPrompt) != "" {
		promptText = "[System Context]\n" + req.SystemPrompt + "\n\n[User Request]\n" + promptText
	}
	if req.PlanMode || req.Permission == "READ_ONLY" {
		promptText = "[Execution Mode: READ_ONLY Plan Mode — do not modify files or execute mutating shell commands]\n" + promptText
	} else if req.Permission == "AUTO_EDIT" {
		promptText = "[Execution Mode: AUTO_EDIT — you may read and edit workspace files, do NOT execute shell commands]\n" + promptText
	}
	promptText = truncateUTF8TailBytes(promptText, 128*1024)

	// Pass prompt via stdin instead of -p argv so secrets/prompts are not exposed in `ps`.
	args := []string{"-p", "--input-format", "text", "--output-format", "stream-json", "--mode", mode}
	// AUTO_EDIT relies on agy's own "accept-edits" mode; only FULL_ACCESS may auto-approve commands.
	if req.Permission == "FULL_ACCESS" && !req.PlanMode {
		args = append(args, "--dangerously-skip-permissions")
	}
	if useModelAndResume {
		agyOpt := ResolveModelOption("Antigravity", req.Model)
		slug, _ := ResolveModelSlug("Antigravity", req.Model)
		if slug != "" {
			args = append(args, "--model", slug)
		}
		if eff := mapAgyEffort(CoerceEffortForOption(agyOpt, req.ReasoningEffort)); eff != "" {
			args = append(args, "--effort", eff)
		}
		if len(req.ProviderSessionID) >= 16 && !strings.Contains(req.ProviderSessionID, " ") {
			args = append(args, "--resume", req.ProviderSessionID)
		}
	}

	cmd, stdin, stdout, stderr, finishWatch, err := startProcessGroupCmdWithIO(ctx, "Antigravity", bin, args, req.Workdir, true)
	if err != nil {
		return TurnResult{Error: err}
	}
	defer finishWatch()
	go func() {
		_, _ = io.WriteString(stdin, promptText)
		_ = stdin.Close()
	}()
	errBuf := newCappedSafeBuffer(16 * 1024)
	errDone := make(chan struct{})
	go func() {
		defer close(errDone)
		_, _ = io.Copy(errBuf, stderr)
	}()

	var full strings.Builder
	var thinking strings.Builder
	var steps []proto.BotProcessStep
	var convID string
	var thoughtTok int

	resumed := useModelAndResume && len(req.ProviderSessionID) >= 16 && !strings.Contains(req.ProviderSessionID, " ")
	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		if resumed && isAgyUserInputLine(line) && (full.Len() > 0 || thinking.Len() > 0 || len(steps) > 0) {
			full.Reset()
			thinking.Reset()
			steps = nil
			thoughtTok = 0
		}
		txt, thinkTxt, step, lineThoughtTok, foundID, isFinal := ParseAgyStreamLineDetailed(line)
		if lineThoughtTok > 0 {
			thoughtTok += lineThoughtTok
		}
		if foundID != "" && foundID != convID {
			convID = foundID
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(convID)
			}
		}
		if step != nil {
			steps = UpsertProcessStep(steps, *step)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(*step)
			}
		}
		if thinkTxt != "" {
			thinking.WriteString(thinkTxt)
			if cb.OnThinkingDelta != nil {
				cb.OnThinkingDelta(thinkTxt)
			}
		}
		if txt != "" {
			if !isFinal {
				full.WriteString(txt)
				if cb.OnTextDelta != nil {
					cb.OnTextDelta(txt)
				}
			} else if strings.TrimSpace(full.String()) == "" {
				full.WriteString(txt)
				if cb.OnTextDelta != nil {
					cb.OnTextDelta(txt)
				}
			}
		}
	}
	scanErr := scanner.Err()
	if scanErr != nil && cmd.Process != nil {
		terminateProcessGroup(cmd.Process)
	}
	<-errDone
	waitErr := cmd.Wait()
	if ctx.Err() != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: convID,
			Steps:             steps,
			ThoughtTokens:     thoughtTok,
			Error:             ctx.Err(),
		}
	}
	if waitErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: convID,
			Steps:             steps,
			ThoughtTokens:     thoughtTok,
			Error:             fmt.Errorf("agy exited: %v (%s)", waitErr, strings.TrimSpace(errBuf.String())),
		}
	}
	if scanErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ThinkingText:      strings.TrimSpace(thinking.String()),
			ProviderSessionID: convID,
			Steps:             steps,
			ThoughtTokens:     thoughtTok,
			Error:             fmt.Errorf("agy stream error: %w", scanErr),
		}
	}
	return TurnResult{
		FullText:          strings.TrimSpace(full.String()),
		ThinkingText:      strings.TrimSpace(thinking.String()),
		ProviderSessionID: convID,
		Steps:             steps,
		ThoughtTokens:     thoughtTok,
	}
}

// ParseAgyStreamLine parses NDJSON events emitted by `agy -p --output-format stream-json`.
func ParseAgyStreamLine(line string) (text string, step *proto.BotProcessStep, conversationID string, isFinal bool) {
	txt, _, st, _, cid, final := ParseAgyStreamLineDetailed(line)
	return txt, st, cid, final
}

func isAgyUserInputLine(line string) bool {
	var ev struct {
		StepUpdate *struct {
			StepType string `json:"step_type"`
		} `json:"step_update"`
	}
	return json.Unmarshal([]byte(line), &ev) == nil && ev.StepUpdate != nil && ev.StepUpdate.StepType == "user_input"
}

// ParseAgyStreamLineDetailed parses NDJSON events emitted by `agy -p --output-format stream-json`,
// including thought deltas, tool parameters, errors, and thinking token counts.
func ParseAgyStreamLineDetailed(line string) (text string, thinking string, step *proto.BotProcessStep, thoughtTokens int, conversationID string, isFinal bool) {
	var ev struct {
		Event          string `json:"event"`
		ConversationID string `json:"conversation_id"`
		StepUpdate     *struct {
			ConversationID  string  `json:"conversation_id"`
			StepIndex       int     `json:"step_index"`
			State           string  `json:"state"`
			StepType        string  `json:"step_type"`
			TextDelta       string  `json:"text_delta"`
			ThoughtDelta    string  `json:"thought_delta"`
			DurationSeconds float64 `json:"duration_seconds"`
			ToolName        string  `json:"tool_name"`
			Command         string  `json:"command"`
			Usage           *struct {
				ThinkingTokens int `json:"thinking_tokens"`
			} `json:"usage"`
			ToolInfo *struct {
				Name       string         `json:"name"`
				Parameters map[string]any `json:"parameters"`
				Error      *struct {
					Message string `json:"message"`
				} `json:"error"`
			} `json:"tool_info"`
		} `json:"step_update"`
		Result *struct {
			ConversationID string `json:"conversation_id"`
			Status         string `json:"status"`
			Response       string `json:"response"`
			Error          string `json:"error"`
			Usage          *struct {
				ThinkingTokens int `json:"thinking_tokens"`
			} `json:"usage"`
		} `json:"result"`
	}
	if json.Unmarshal([]byte(line), &ev) != nil {
		return "", "", nil, 0, "", false
	}
	conversationID = ev.ConversationID
	if ev.StepUpdate != nil {
		su := ev.StepUpdate
		if conversationID == "" {
			conversationID = su.ConversationID
		}
		if su.Usage != nil {
			thoughtTokens = su.Usage.ThinkingTokens
		}
		switch su.StepType {
		case "agent_response":
			return su.TextDelta, su.ThoughtDelta, nil, thoughtTokens, conversationID, false
		case "agent_thought", "thinking":
			return "", su.ThoughtDelta + su.TextDelta, nil, thoughtTokens, conversationID, false
		case "user_input", "":
			return "", su.ThoughtDelta, nil, thoughtTokens, conversationID, false
		default:
			if su.ToolName != "" || su.Command != "" || su.ToolInfo != nil {
				toolName := su.ToolName
				if toolName == "" && su.ToolInfo != nil {
					toolName = su.ToolInfo.Name
				}
				cmdStr := strings.TrimSpace(su.Command)
				if cmdStr == "" && su.ToolInfo != nil {
					cmdStr = extractToolArgsPreview(nil, su.ToolInfo.Parameters)
				}
				if toolName != "" && !strings.HasPrefix(cmdStr, toolName) {
					cmdStr = strings.TrimSpace(toolName + " " + cmdStr)
				}
				dur := su.State
				status := "running"
				var durMs int64
				warn := false
				switch strings.ToUpper(strings.TrimSpace(su.State)) {
				case "ACTIVE", "RUNNING":
					dur = "运行中"
					status = "running"
				case "DONE":
					status = "completed"
					if su.DurationSeconds > 0 {
						dur = fmt.Sprintf("%.2fs", su.DurationSeconds)
						durMs = int64(su.DurationSeconds * 1000)
					} else {
						dur = "已完成"
					}
				case "ERROR", "FAILED":
					dur = "失败"
					status = "failed"
					warn = true
				}
				outLog := su.TextDelta
				if su.ToolInfo != nil && su.ToolInfo.Error != nil && su.ToolInfo.Error.Message != "" {
					outLog = clipProcessLog(su.ToolInfo.Error.Message, 240)
					warn = true
					status = "failed"
				}
				uid := ""
				if su.StepIndex > 0 {
					uid = fmt.Sprintf("agy_step_%d", su.StepIndex)
				}
				var params map[string]any
				if su.ToolInfo != nil {
					params = su.ToolInfo.Parameters
				}
				enriched := EnrichToolStep(proto.BotProcessStep{
					UID:           uid,
					Title:         "调用工具 · " + toolName,
					Command:       cmdStr,
					DurationLabel: dur,
					OutputLog:     outLog,
					IsWarning:     warn,
					Status:        status,
					ToolName:      toolName,
					DurationMs:    durMs,
				}, toolName, nil, params)
				step = &enriched
				return "", su.ThoughtDelta, step, thoughtTokens, conversationID, false
			}
		}
	}
	if ev.Result != nil {
		if conversationID == "" {
			conversationID = ev.Result.ConversationID
		}
		if ev.Result.Usage != nil && thoughtTokens == 0 {
			thoughtTokens = ev.Result.Usage.ThinkingTokens
		}
		if ev.Result.Response != "" {
			return ev.Result.Response, "", nil, thoughtTokens, conversationID, true
		}
		return "", "", nil, thoughtTokens, conversationID, true
	}
	return "", "", nil, 0, conversationID, false
}

func runGemini(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks) TurnResult {
	approval := "auto_edit"
	if req.PlanMode || req.Permission == "READ_ONLY" {
		approval = "plan"
	} else if req.Permission == "FULL_ACCESS" {
		approval = "yolo"
	} else if req.Permission == "APPROVAL" {
		approval = "default"
	}

	basePrompt := req.Prompt
	if len(req.Messages) > 0 && req.ProviderSessionID == "" {
		basePrompt = formatConversationHistoryPrefix(req.Messages, req.Prompt, req.UploadsDir)
	}
	promptText := basePrompt + formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
	if strings.TrimSpace(req.SystemPrompt) != "" {
		promptText = "[System Context]\n" + req.SystemPrompt + "\n\n" + promptText
	}
	// Linux enforces MAX_ARG_STRLEN = 128 KiB (including NUL) per argv element; stay well below to avoid E2BIG.
	promptText = truncateUTF8TailBytes(promptText, 96*1024)
	args := []string{"-p", promptText, "-o", "stream-json", "--approval-mode", approval}
	if slug, _ := ResolveModelSlug("Antigravity", req.Model); slug != "" && !strings.HasPrefix(slug, "gemini-4") {
		args = append(args, "-m", slug)
	}
	if req.ProviderSessionID != "" {
		args = append(args, "-r", req.ProviderSessionID)
	}
	cmd, stdout, stderr, finishWatch, err := startProcessGroupCmd(ctx, "Antigravity", bin, args, req.Workdir)
	if err != nil {
		return TurnResult{Error: err}
	}
	defer finishWatch()
	errBuf := newCappedSafeBuffer(16 * 1024)
	errDone := make(chan struct{})
	go func() {
		defer close(errDone)
		_, _ = io.Copy(errBuf, stderr)
	}()

	var full strings.Builder
	var steps []proto.BotProcessStep
	var sid string
	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		var ev struct {
			Type       string          `json:"type"`
			Role       string          `json:"role"`
			Content    string          `json:"content"`
			Delta      bool            `json:"delta"`
			SessionID  string          `json:"session_id"`
			ToolName   string          `json:"tool_name"`
			ToolID     string          `json:"tool_id"`
			Parameters json.RawMessage `json:"parameters"`
			Output     json.RawMessage `json:"output"`
			Status     string          `json:"status"`
		}
		if json.Unmarshal([]byte(line), &ev) != nil {
			continue
		}
		if ev.SessionID != "" && ev.SessionID != sid {
			sid = ev.SessionID
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(sid)
			}
		}
		if ev.Type == "tool_use" && strings.TrimSpace(ev.ToolName) != "" {
			cmdPreview := extractToolArgsPreview(ev.Parameters, nil)
			st := EnrichToolStep(proto.BotProcessStep{
				UID:           firstNonEmpty(ev.ToolID, fmt.Sprintf("gem_%d", len(steps)+1)),
				Title:         "调用工具 · " + ev.ToolName,
				Command:       strings.TrimSpace(ev.ToolName + " " + cmdPreview),
				DurationLabel: "运行中",
				Status:        "running",
				ToolName:      ev.ToolName,
			}, ev.ToolName, ev.Parameters, nil)
			steps = UpsertProcessStep(steps, st)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(st)
			}
			continue
		}
		if ev.Type == "tool_result" && strings.TrimSpace(ev.ToolID) != "" {
			isErr := strings.EqualFold(strings.TrimSpace(ev.Status), "error") || strings.EqualFold(strings.TrimSpace(ev.Status), "failed")
			dur, status := "已完成", "completed"
			if isErr {
				dur, status = "失败", "failed"
			}
			st := proto.BotProcessStep{
				UID:           ev.ToolID,
				DurationLabel: dur,
				OutputLog:     clipStepOutputLog(extractTextContent(ev.Output)),
				IsWarning:     isErr,
				Status:        status,
			}
			steps = UpsertProcessStep(steps, st)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(st)
			}
			continue
		}
		if ev.Type == "message" && ev.Role == "assistant" && ev.Content != "" {
			if ev.Delta {
				full.WriteString(ev.Content)
				if cb.OnTextDelta != nil {
					cb.OnTextDelta(ev.Content)
				}
			} else {
				cur := full.String()
				if strings.HasPrefix(ev.Content, cur) {
					d := ev.Content[len(cur):]
					if d != "" {
						full.WriteString(d)
						if cb.OnTextDelta != nil {
							cb.OnTextDelta(d)
						}
					}
				} else if cur == "" {
					full.WriteString(ev.Content)
					if cb.OnTextDelta != nil {
						cb.OnTextDelta(ev.Content)
					}
				}
			}
		}
	}
	scanErr := scanner.Err()
	if scanErr != nil && cmd.Process != nil {
		terminateProcessGroup(cmd.Process)
	}
	<-errDone
	waitErr := cmd.Wait()
	if ctx.Err() != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ProviderSessionID: sid,
			ProviderUsed:      "Antigravity",
			ModelUsed:         req.Model,
			Steps:             steps,
			Error:             ctx.Err(),
		}
	}
	if waitErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ProviderSessionID: sid,
			ProviderUsed:      "Antigravity",
			ModelUsed:         req.Model,
			Steps:             steps,
			Error:             fmt.Errorf("gemini exited: %v (%s)", waitErr, strings.TrimSpace(errBuf.String())),
		}
	}
	if scanErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ProviderSessionID: sid,
			ProviderUsed:      "Antigravity",
			ModelUsed:         req.Model,
			Steps:             steps,
			Error:             fmt.Errorf("gemini stream error: %w", scanErr),
		}
	}
	return TurnResult{
		FullText:          strings.TrimSpace(full.String()),
		ProviderSessionID: sid,
		ProviderUsed:      "Antigravity",
		ModelUsed:         req.Model,
		Steps:             steps,
	}
}

func mapOpenCodeVariant(effort string) string {
	switch strings.ToUpper(strings.TrimSpace(effort)) {
	case "", "NONE":
		return ""
	case "MINIMAL":
		return "minimal"
	case "LOW":
		return "low"
	case "MEDIUM":
		return "medium"
	case "HIGH", "XHIGH":
		return "high"
	case "MAX", "ULTRA":
		return "max"
	default:
		return ""
	}
}

func runOpenCode(ctx context.Context, bin string, req TurnRequest, cb StreamCallbacks) TurnResult {
	slug, displayName := ResolveModelSlug("OpenCode", req.Model)
	if slug == "" || !strings.Contains(slug, "/") {
		slug = "opencode/deepseek-v4.1-flash-free"
		displayName = "DeepSeek V4.1 Flash"
	}
	res := runOpenCodeOnce(ctx, bin, req, slug, cb)
	if res.Error != nil && ctx.Err() == nil && req.ProviderSessionID != "" && strings.TrimSpace(res.FullText) == "" {
		reqFresh := req
		reqFresh.ProviderSessionID = ""
		res = runOpenCodeOnce(ctx, bin, reqFresh, slug, cb)
	}
	res.ProviderUsed = "OpenCode"
	if res.ModelUsed == "" {
		if displayName != "" {
			res.ModelUsed = displayName
		} else {
			res.ModelUsed = req.Model
		}
	}
	return res
}

func runOpenCodeOnce(ctx context.Context, bin string, req TurnRequest, modelSlug string, cb StreamCallbacks) TurnResult {
	args := []string{"run", "--format", "json"}
	if modelSlug != "" {
		args = append(args, "-m", modelSlug)
	}
	if req.Workdir != "" {
		if st, err := os.Stat(req.Workdir); err == nil && st.IsDir() {
			args = append(args, "--dir", req.Workdir)
		}
	}
	if req.ProviderSessionID != "" {
		args = append(args, "-s", req.ProviderSessionID)
	}
	if req.PlanMode || req.Permission == "READ_ONLY" {
		args = append(args, "--agent", "plan")
	} else if req.Permission == "FULL_ACCESS" {
		args = append(args, "--auto")
	}
	ocOpt := ResolveModelOption("OpenCode", req.Model)
	if variant := mapOpenCodeVariant(CoerceEffortForOption(ocOpt, req.ReasoningEffort)); variant != "" {
		args = append(args, "--variant", variant)
	}
	promptText := req.Prompt
	if len(req.Messages) > 0 && req.ProviderSessionID == "" {
		promptText = formatConversationHistoryPrefix(req.Messages, req.Prompt, req.UploadsDir)
	}
	promptText += formatAttachmentPromptContext(req.Attachments, req.UploadsDir)
	if strings.TrimSpace(req.SystemPrompt) != "" {
		promptText = "[System Context]\n" + req.SystemPrompt + "\n\n[User Request]\n" + promptText
	}
	if req.PlanMode || req.Permission == "READ_ONLY" {
		promptText = "[Execution Mode: READ_ONLY Plan Mode — do not modify files or run mutating commands]\n" + promptText
	}
	// Linux enforces MAX_ARG_STRLEN = 128 KiB (including NUL) per argv element; stay well below to avoid E2BIG.
	promptText = truncateUTF8TailBytes(promptText, 96*1024)
	args = append(args, "--", promptText)

	var ocExtraEnv []string
	if req.PlanMode || req.Permission == "READ_ONLY" {
		ocExtraEnv = append(ocExtraEnv, `OPENCODE_PERMISSION={"bash":"deny","edit":"deny"}`)
	} else if req.Permission == "AUTO_EDIT" {
		ocExtraEnv = append(ocExtraEnv, `OPENCODE_PERMISSION={"bash":"deny","edit":"allow"}`)
	} else if req.Permission == "APPROVAL" {
		ocExtraEnv = append(ocExtraEnv, `OPENCODE_PERMISSION={"bash":"deny","edit":"deny"}`)
	}
	cmd, stdout, stderr, finishWatch, err := startProcessGroupCmd(ctx, "OpenCode", bin, args, req.Workdir, ocExtraEnv...)
	if err != nil {
		return TurnResult{Error: err}
	}
	defer finishWatch()
	errBuf := newCappedSafeBuffer(16 * 1024)
	errDone := make(chan struct{})
	go func() {
		defer close(errDone)
		_, _ = io.Copy(errBuf, stderr)
	}()

	var full strings.Builder
	var steps []proto.BotProcessStep
	var sid string
	scanner := bufio.NewScanner(stdout)
	scanner.Buffer(make([]byte, 64*1024), 4*1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if line == "" {
			continue
		}
		var ev struct {
			Type      string `json:"type"`
			SessionID string `json:"sessionID"`
			Part      *struct {
				Type   string          `json:"type"`
				ID     string          `json:"id"`
				CallID string          `json:"callID"`
				Tool   string          `json:"tool"`
				Text   string          `json:"text"`
				State  *struct {
					Status string          `json:"status"`
					Input  json.RawMessage `json:"input"`
					Output json.RawMessage `json:"output"`
					Error  string          `json:"error"`
				} `json:"state"`
			} `json:"part"`
		}
		if json.Unmarshal([]byte(line), &ev) != nil {
			continue
		}
		if ev.SessionID != "" && ev.SessionID != sid {
			sid = ev.SessionID
			if cb.OnSessionBound != nil {
				cb.OnSessionBound(sid)
			}
		}
		if (ev.Type == "tool_use" || ev.Type == "tool") && ev.Part != nil && strings.TrimSpace(ev.Part.Tool) != "" {
			uid := firstNonEmpty(ev.Part.CallID, ev.Part.ID, fmt.Sprintf("oc_%d", len(steps)+1))
			var rawIn, rawOut json.RawMessage
			dur, status, warn := "运行中", "running", false
			errTxt := ""
			if ev.Part.State != nil {
				rawIn = ev.Part.State.Input
				rawOut = ev.Part.State.Output
				errTxt = strings.TrimSpace(ev.Part.State.Error)
				switch strings.ToLower(strings.TrimSpace(ev.Part.State.Status)) {
				case "completed", "done", "success":
					dur, status = "已完成", "completed"
				case "error", "failed":
					dur, status, warn = "失败", "failed", true
				}
			}
			outLog := extractTextContent(rawOut)
			if outLog == "" {
				outLog = errTxt
			}
			cmdPreview := extractToolArgsPreview(rawIn, nil)
			st := EnrichToolStep(proto.BotProcessStep{
				UID:           uid,
				Title:         "调用工具 · " + ev.Part.Tool,
				Command:       strings.TrimSpace(ev.Part.Tool + " " + cmdPreview),
				DurationLabel: dur,
				OutputLog:     clipStepOutputLog(outLog),
				IsWarning:     warn,
				Status:        status,
				ToolName:      ev.Part.Tool,
			}, ev.Part.Tool, rawIn, nil)
			steps = UpsertProcessStep(steps, st)
			if cb.OnProcessStep != nil {
				cb.OnProcessStep(st)
			}
			continue
		}
		if ev.Type == "text" && ev.Part != nil && ev.Part.Text != "" {
			full.WriteString(ev.Part.Text)
			if cb.OnTextDelta != nil {
				cb.OnTextDelta(ev.Part.Text)
			}
		}
	}
	scanErr := scanner.Err()
	if scanErr != nil && cmd.Process != nil {
		terminateProcessGroup(cmd.Process)
	}
	<-errDone
	waitErr := cmd.Wait()
	if ctx.Err() != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ProviderSessionID: sid,
			ProviderUsed:      "OpenCode",
			Steps:             steps,
			Error:             ctx.Err(),
		}
	}
	if waitErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ProviderSessionID: sid,
			ProviderUsed:      "OpenCode",
			Steps:             steps,
			Error:             fmt.Errorf("opencode exited: %v (%s)", waitErr, strings.TrimSpace(errBuf.String())),
		}
	}
	if scanErr != nil {
		return TurnResult{
			FullText:          strings.TrimSpace(full.String()),
			ProviderSessionID: sid,
			ProviderUsed:      "OpenCode",
			Steps:             steps,
			Error:             fmt.Errorf("opencode stream error: %w", scanErr),
		}
	}
	return TurnResult{
		FullText:          strings.TrimSpace(full.String()),
		ProviderSessionID: sid,
		ProviderUsed:      "OpenCode",
		Steps:             steps,
	}
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}
