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
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

var (
	semverExtractRe = regexp.MustCompile(`v?(\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.-]+)?)`)
	httpURLRe       = regexp.MustCompile(`https?://[^\s"'<>]+`)
)

// CleanSemverString extracts a clean version token from CLI `--version` lines
// such as "2.1.332 (Claude Code)" -> "2.1.332" or "codex-cli 0.171.0" -> "0.171.0".
func CleanSemverString(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" || strings.EqualFold(s, "installed") {
		return ""
	}
	if m := semverExtractRe.FindStringSubmatch(s); len(m) > 1 {
		return strings.TrimSpace(m[1])
	}
	return strings.TrimPrefix(s, "v")
}

// CompareSemver compares two semver-like strings a and b.
// Returns -1 if a < b, 0 if equal, 1 if a > b.
func CompareSemver(a, b string) int {
	ca := CleanSemverString(a)
	cb := CleanSemverString(b)
	if ca == cb {
		return 0
	}
	splitBasePre := func(v string) ([]int, string) {
		base, pre, _ := strings.Cut(v, "-")
		parts := strings.Split(base, ".")
		nums := make([]int, 0, len(parts))
		for _, p := range parts {
			n, _ := strconv.Atoi(p)
			nums = append(nums, n)
		}
		return nums, pre
	}
	na, pa := splitBasePre(ca)
	nb, pb := splitBasePre(cb)
	maxLen := len(na)
	if len(nb) > maxLen {
		maxLen = len(nb)
	}
	for i := 0; i < maxLen; i++ {
		va, vb := 0, 0
		if i < len(na) {
			va = na[i]
		}
		if i < len(nb) {
			vb = nb[i]
		}
		if va < vb {
			return -1
		}
		if va > vb {
			return 1
		}
	}
	// Release version > pre-release version of the same numeric core.
	if pa == "" && pb != "" {
		return 1
	}
	if pa != "" && pb == "" {
		return -1
	}
	if pa < pb {
		return -1
	}
	if pa > pb {
		return 1
	}
	return 0
}

func startOfLocalWeekTime(now time.Time) time.Time {
	y, m, d := now.Date()
	dayStart := time.Date(y, m, d, 0, 0, 0, 0, now.Location())
	offset := (int(dayStart.Weekday()) + 6) % 7
	return dayStart.AddDate(0, 0, -offset)
}

// MergeUsageStats combines two ProviderUsageStats by taking the higher metric per period
// so external DB stats (e.g. opencode.db) and Milo's local ledger never double-count or regress.
func MergeUsageStats(a, b proto.ProviderUsageStats) proto.ProviderUsageStats {
	mergeOne := func(x, y proto.UsagePeriodMetrics) proto.UsagePeriodMetrics {
		out := x
		if y.Tokens > out.Tokens {
			out.Tokens = y.Tokens
		}
		if y.CostUSD > out.CostUSD {
			out.CostUSD = y.CostUSD
		}
		return out
	}
	return proto.ProviderUsageStats{
		Today: mergeOne(a.Today, b.Today),
		Week:  mergeOne(a.Week, b.Week),
		Month: mergeOne(a.Month, b.Month),
		Total: mergeOne(a.Total, b.Total),
	}
}

// ProbeOpenCodeUsageStats reads today/week/month/total token & cost metrics from OpenCode's
// local SQLite database (`~/.local/share/opencode/opencode.db`) in a single fast read-only query.
func ProbeOpenCodeUsageStats(ctx context.Context, bin string, now time.Time) (proto.ProviderUsageStats, bool) {
	home, _ := os.UserHomeDir()
	dbPath := filepath.Join(home, ".local", "share", "opencode", "opencode.db")
	if !pathExists(dbPath) {
		return proto.ProviderUsageStats{}, false
	}

	y, m, d := now.Date()
	todayMs := time.Date(y, m, d, 0, 0, 0, 0, now.Location()).UnixMilli()
	weekMs := startOfLocalWeekTime(now).UnixMilli()
	monthMs := time.Date(y, m, 1, 0, 0, 0, 0, now.Location()).UnixMilli()

	if sqliteBin := FindBinary("sqlite3"); sqliteBin != "" {
		tokExpr := `COALESCE(json_extract(data,'$.tokens.total'), COALESCE(json_extract(data,'$.tokens.input'),0)+COALESCE(json_extract(data,'$.tokens.output'),0)+COALESCE(json_extract(data,'$.tokens.reasoning'),0)+COALESCE(json_extract(data,'$.tokens.cache.read'),0)+COALESCE(json_extract(data,'$.tokens.cache.write'),0))`
		costExpr := `COALESCE(json_extract(data,'$.cost'),0.0)`
		query := fmt.Sprintf(
			`SELECT `+
				`COALESCE(SUM(CASE WHEN time_created >= %d THEN %s ELSE 0 END),0),`+
				`COALESCE(SUM(CASE WHEN time_created >= %d THEN %s ELSE 0.0 END),0.0),`+
				`COALESCE(SUM(CASE WHEN time_created >= %d THEN %s ELSE 0 END),0),`+
				`COALESCE(SUM(CASE WHEN time_created >= %d THEN %s ELSE 0.0 END),0.0),`+
				`COALESCE(SUM(CASE WHEN time_created >= %d THEN %s ELSE 0 END),0),`+
				`COALESCE(SUM(CASE WHEN time_created >= %d THEN %s ELSE 0.0 END),0.0),`+
				`COALESCE(SUM(%s),0),`+
				`COALESCE(SUM(%s),0.0) `+
				`FROM message WHERE json_extract(data,'$.tokens') IS NOT NULL;`,
			todayMs, tokExpr, todayMs, costExpr,
			weekMs, tokExpr, weekMs, costExpr,
			monthMs, tokExpr, monthMs, costExpr,
			tokExpr, costExpr,
		)
		qctx, cancel := context.WithTimeout(ctx, 3*time.Second)
		defer cancel()
		cmd := exec.CommandContext(qctx, sqliteBin, "-readonly", "-batch", "-noheader", "-list", "-separator", "|", dbPath, query)
		cmd.Env = EnrichedEnv()
		cmd.Stdin = nil
		if out, err := cmd.Output(); err == nil {
			line := strings.TrimSpace(string(out))
			if stats, ok := parseOpenCodeSQLiteRow(line); ok {
				return stats, true
			}
		}
	}

	// Fallback: parse `opencode stats` when sqlite3 binary is unavailable.
	if bin != "" {
		cctx, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
		cmd := exec.CommandContext(cctx, bin, "stats")
		cmd.Env = EnrichedEnv()
		cmd.Stdin = nil
		if out, err := cmd.CombinedOutput(); err == nil {
			if totalTok := parseOpenCodeStatsTotalTokens(string(out)); totalTok > 0 {
				return proto.ProviderUsageStats{
					Total: proto.UsagePeriodMetrics{Tokens: totalTok},
				}, true
			}
		}
	}
	return proto.ProviderUsageStats{}, false
}

func parseOpenCodeSQLiteRow(line string) (proto.ProviderUsageStats, bool) {
	parts := strings.Split(strings.TrimSpace(line), "|")
	if len(parts) < 8 {
		return proto.ProviderUsageStats{}, false
	}
	parseInt := func(s string) int64 {
		f, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
		if err != nil || f < 0 {
			return 0
		}
		return int64(f)
	}
	parseFloat := func(s string) float64 {
		f, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
		if err != nil || f < 0 {
			return 0
		}
		return f
	}
	return proto.ProviderUsageStats{
		Today: proto.UsagePeriodMetrics{Tokens: parseInt(parts[0]), CostUSD: parseFloat(parts[1])},
		Week:  proto.UsagePeriodMetrics{Tokens: parseInt(parts[2]), CostUSD: parseFloat(parts[3])},
		Month: proto.UsagePeriodMetrics{Tokens: parseInt(parts[4]), CostUSD: parseFloat(parts[5])},
		Total: proto.UsagePeriodMetrics{Tokens: parseInt(parts[6]), CostUSD: parseFloat(parts[7])},
	}, true
}

func parseCompactNumber(raw string) int64 {
	s := strings.TrimSpace(strings.ReplaceAll(raw, ",", ""))
	if s == "" {
		return 0
	}
	mult := 1.0
	last := s[len(s)-1]
	switch last {
	case 'K', 'k':
		mult = 1_000
		s = s[:len(s)-1]
	case 'M', 'm':
		mult = 1_000_000
		s = s[:len(s)-1]
	case 'B', 'b':
		mult = 1_000_000_000
		s = s[:len(s)-1]
	}
	v, err := strconv.ParseFloat(strings.TrimSpace(s), 64)
	if err != nil || v < 0 {
		return 0
	}
	return int64(v * mult)
}

var (
	ocCacheReadRe  = regexp.MustCompile(`(?m)Cache Read\s+([0-9.,A-Za-z]+)`)
	ocCacheWriteRe = regexp.MustCompile(`(?m)Cache Write\s+([0-9.,A-Za-z]+)`)
)

func parseOpenCodeStatsTotalTokens(raw string) int64 {
	var total int64
	for _, re := range []*regexp.Regexp{ocInputRe, ocOutputRe, ocCacheReadRe, ocCacheWriteRe} {
		if m := re.FindStringSubmatch(raw); len(m) > 1 {
			total += parseCompactNumber(m[1])
		}
	}
	return total
}

type cliUpdateCacheEntry struct {
	checkedAt     time.Time
	latestVersion string
	status        string
}

var (
	cliUpdateCacheMu sync.Mutex
	cliUpdateCache   = map[string]cliUpdateCacheEntry{}
)

const cliUpdateCacheTTL = 15 * time.Minute

// CachedCLIUpdateInfo returns previously checked update metadata for a provider if still fresh.
func CachedCLIUpdateInfo(provider, currentVersion string) (string, string) {
	cliUpdateCacheMu.Lock()
	entry, ok := cliUpdateCache[provider]
	cliUpdateCacheMu.Unlock()
	if !ok || time.Since(entry.checkedAt) > cliUpdateCacheTTL {
		return "", "unchecked"
	}
	cur := CleanSemverString(currentVersion)
	if entry.latestVersion != "" && cur != "" {
		if CompareSemver(cur, entry.latestVersion) < 0 {
			return entry.latestVersion, "available"
		}
		return entry.latestVersion, "latest"
	}
	if entry.status == "" {
		return entry.latestVersion, "unchecked"
	}
	return entry.latestVersion, entry.status
}

func setCachedCLIUpdateInfo(provider, latest, status string) {
	cliUpdateCacheMu.Lock()
	cliUpdateCache[provider] = cliUpdateCacheEntry{
		checkedAt:     time.Now(),
		latestVersion: latest,
		status:        status,
	}
	cliUpdateCacheMu.Unlock()
}

// npmRegistryLatestURL allows tests to override the npm registry base URL.
var npmRegistryBaseURL = "https://registry.npmjs.org"

func fetchNPMLatestVersion(ctx context.Context, pkg string) (string, error) {
	cctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	url := strings.TrimRight(npmRegistryBaseURL, "/") + "/" + pkg + "/latest"
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, url, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("Accept", "application/json")
	resp, err := pooledHTTPClient(5*time.Second, url).Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("registry status %d", resp.StatusCode)
	}
	var payload struct {
		Version string `json:"version"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 256*1024)).Decode(&payload); err != nil {
		return "", err
	}
	v := CleanSemverString(payload.Version)
	if v == "" {
		return "", errors.New("empty version from registry")
	}
	return v, nil
}

// CheckProviderCLIUpdate checks whether a newer version of the provider's CLI is available.
func CheckProviderCLIUpdate(ctx context.Context, provider, currentVersion, binaryPath string) (string, string, error) {
	cur := CleanSemverString(currentVersion)
	var npmPkg string
	switch provider {
	case "Claude":
		npmPkg = "@anthropic-ai/claude-code"
	case "ChatGPT":
		npmPkg = "@openai/codex"
	case "OpenCode":
		npmPkg = "opencode-ai"
	case "Antigravity":
		base := strings.ToLower(filepath.Base(binaryPath))
		if base == "gemini" {
			npmPkg = "@google/gemini-cli"
		} else if binaryPath != "" {
			// Standalone agy binary manages its own release feed via `agy update`.
			setCachedCLIUpdateInfo(provider, "", "manual")
			return "", "manual", nil
		} else {
			return "", "unchecked", errors.New("CLI not installed")
		}
	default:
		return "", "unchecked", errors.New("provider has no managed CLI")
	}

	latest, err := fetchNPMLatestVersion(ctx, npmPkg)
	if err != nil {
		return "", "unchecked", err
	}
	status := "latest"
	if cur != "" && CompareSemver(cur, latest) < 0 {
		status = "available"
	}
	setCachedCLIUpdateInfo(provider, latest, status)
	return latest, status, nil
}

func resolveSymlinkTarget(bin string) string {
	if bin == "" {
		return ""
	}
	if real, err := filepath.EvalSymlinks(bin); err == nil {
		return real
	}
	return bin
}

func runUpgradeCommand(ctx context.Context, bin string, args ...string) (string, error) {
	cctx, cancel := context.WithTimeout(ctx, 120*time.Second)
	defer cancel()
	cmd := exec.Command(bin, args...)
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	configureProcAttr(&cmd.SysProcAttr)
	var buf bytes.Buffer
	cmd.Stdout = &buf
	cmd.Stderr = &buf
	if err := cmd.Start(); err != nil {
		return "", err
	}
	done := make(chan error, 1)
	go func() {
		done <- cmd.Wait()
	}()
	select {
	case err := <-done:
		return strings.TrimSpace(buf.String()), err
	case <-cctx.Done():
		terminateProcessGroup(cmd.Process)
		<-done
		return strings.TrimSpace(buf.String()), cctx.Err()
	}
}

// UpdateProviderCLI performs a real CLI upgrade for the requested provider using its
// documented upgrade path (never arbitrary shell execution).
func UpdateProviderCLI(ctx context.Context, provider, binaryPath string) (prevVersion, newVersion, output string, err error) {
	bin := strings.TrimSpace(binaryPath)
	switch provider {
	case "Claude":
		if bin == "" {
			bin = FindBinary("claude")
		}
		if bin == "" {
			return "", "", "", errors.New("未检测到 claude CLI")
		}
		prevVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))
		realPath := resolveSymlinkTarget(bin)
		if strings.Contains(realPath, "node_modules") {
			if npm := FindBinary("npm"); npm != "" {
				output, err = runUpgradeCommand(ctx, npm, "install", "-g", "@anthropic-ai/claude-code@latest")
			} else {
				output, err = runUpgradeCommand(ctx, bin, "update")
			}
		} else {
			output, err = runUpgradeCommand(ctx, bin, "update")
		}
		InvalidateBinaryCache()
		newVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))

	case "ChatGPT":
		if bin == "" {
			bin = FindBinary("codex")
		}
		if bin == "" {
			return "", "", "", errors.New("未检测到 codex CLI")
		}
		prevVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))
		realPath := resolveSymlinkTarget(bin)
		if strings.Contains(realPath, "Cellar") || strings.Contains(realPath, "Caskroom") {
			if brew := FindBinary("brew"); brew != "" {
				output, err = runUpgradeCommand(ctx, brew, "upgrade", "codex")
			}
		}
		if output == "" && err == nil {
			if npm := FindBinary("npm"); npm != "" {
				output, err = runUpgradeCommand(ctx, npm, "install", "-g", "@openai/codex@latest")
			} else {
				return prevVersion, prevVersion, "", errors.New("未找到 npm 或 brew 以更新 codex")
			}
		}
		InvalidateBinaryCache()
		newVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))

	case "OpenCode":
		if bin == "" {
			bin = FindBinary("opencode")
		}
		if bin == "" {
			return "", "", "", errors.New("未检测到 opencode CLI")
		}
		prevVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))
		realPath := resolveSymlinkTarget(bin)
		if strings.Contains(realPath, "node_modules") {
			if npm := FindBinary("npm"); npm != "" {
				output, err = runUpgradeCommand(ctx, npm, "install", "-g", "opencode-ai@latest")
			} else {
				output, err = runUpgradeCommand(ctx, bin, "upgrade")
			}
		} else {
			output, err = runUpgradeCommand(ctx, bin, "upgrade")
		}
		InvalidateBinaryCache()
		newVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))

	case "Antigravity":
		if bin == "" {
			bin = FindBinary("agy")
			if bin == "" {
				bin = FindBinary("gemini")
			}
		}
		if bin == "" {
			return "", "", "", errors.New("未检测到 agy / gemini CLI")
		}
		prevVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))
		if strings.EqualFold(filepath.Base(bin), "gemini") {
			if npm := FindBinary("npm"); npm != "" {
				output, err = runUpgradeCommand(ctx, npm, "install", "-g", "@google/gemini-cli@latest")
			} else {
				return prevVersion, prevVersion, "", errors.New("未找到 npm 以更新 gemini CLI")
			}
		} else {
			output, err = runUpgradeCommand(ctx, bin, "update")
		}
		InvalidateBinaryCache()
		newVersion = CleanSemverString(probeVersion(ctx, bin, "--version"))

	default:
		return "", "", "", fmt.Errorf("提供商 %s 不支持自动更新 CLI", provider)
	}

	if err == nil {
		latest := newVersion
		if latest == "" {
			latest = prevVersion
		}
		setCachedCLIUpdateInfo(provider, latest, "latest")
		InvalidateSubscriptionCache()
	}
	if len(output) > 1200 {
		output = output[len(output)-1200:]
	}
	return prevVersion, newVersion, output, err
}

func launchAsyncAuthLogin(bin string, args []string, onComplete func()) (authURL string, started bool, err error) {
	cmd := exec.Command(bin, args...)
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	configureProcAttr(&cmd.SysProcAttr)

	pr, pw, pipeErr := os.Pipe()
	if pipeErr != nil {
		return "", false, pipeErr
	}
	cmd.Stdout = pw
	cmd.Stderr = pw
	if startErr := cmd.Start(); startErr != nil {
		_ = pr.Close()
		_ = pw.Close()
		return "", false, startErr
	}
	_ = pw.Close()

	urlCh := make(chan string, 1)
	go func() {
		defer pr.Close()
		sc := bufio.NewScanner(pr)
		sc.Buffer(make([]byte, 4096), 64*1024)
		sentURL := false
		for sc.Scan() {
			if !sentURL {
				if u := httpURLRe.FindString(sc.Text()); u != "" {
					sentURL = true
					urlCh <- u
				}
			}
		}
	}()

	go func() {
		timer := time.NewTimer(3 * time.Minute)
		defer timer.Stop()
		done := make(chan error, 1)
		go func() { done <- cmd.Wait() }()
		select {
		case <-done:
			InvalidateSubscriptionCache()
			if onComplete != nil {
				onComplete()
			}
		case <-timer.C:
			terminateProcessGroup(cmd.Process)
			<-done
		}
	}()

	select {
	case u := <-urlCh:
		return u, true, nil
	case <-time.After(2200 * time.Millisecond):
		return "", true, nil
	}
}

func openMacOSTerminalCommand(command string) bool {
	if runtime.GOOS != "darwin" {
		return false
	}
	osa, err := exec.LookPath("osascript")
	if err != nil {
		return false
	}
	escaped := strings.ReplaceAll(command, `\`, `\\`)
	escaped = strings.ReplaceAll(escaped, `"`, `\"`)
	script := fmt.Sprintf(`tell application "Terminal"
activate
do script "%s"
end tell`, escaped)
	cctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	return exec.CommandContext(cctx, osa, "-e", script).Run() == nil
}

// RunProviderAuthAction executes account switch, re-login, or logout for CLI providers.
func RunProviderAuthAction(ctx context.Context, provider, action string, onComplete func()) (proto.ProviderAuthActionResult, error) {
	act := strings.ToLower(strings.TrimSpace(action))
	if act == "" {
		act = "relogin"
	}
	res := proto.ProviderAuthActionResult{
		Provider: provider,
		Action:   act,
	}

	switch provider {
	case "Claude":
		bin := FindBinary("claude")
		if bin == "" {
			return res, errors.New("本机未安装 Claude Code CLI")
		}
		if act == "logout" || act == "switch" {
			lctx, cancel := context.WithTimeout(ctx, 6*time.Second)
			cmd := exec.CommandContext(lctx, bin, "auth", "logout")
			cmd.Env = EnrichedEnv()
			_, _ = cmd.CombinedOutput()
			cancel()
			InvalidateSubscriptionCache()
			if act == "logout" {
				res.OK = true
				res.Message = "已退出 Claude 账户"
				if onComplete != nil {
					onComplete()
				}
				return res, nil
			}
		}
		authURL, started, err := launchAsyncAuthLogin(bin, []string{"auth", "login"}, onComplete)
		if err != nil {
			return res, err
		}
		res.OK = true
		res.Started = started
		res.AuthURL = authURL
		res.Command = "claude auth login"
		if act == "switch" {
			res.Message = "已发起切换 Claude 账户，请在浏览器完成登录"
		} else {
			res.Message = "已发起 Claude 重新登录，请在浏览器完成授权"
		}
		return res, nil

	case "ChatGPT":
		bin := FindBinary("codex")
		if bin == "" {
			return res, errors.New("本机未安装 Codex CLI")
		}
		if act == "logout" || act == "switch" {
			lctx, cancel := context.WithTimeout(ctx, 6*time.Second)
			cmd := exec.CommandContext(lctx, bin, "logout")
			cmd.Env = EnrichedEnv()
			_, _ = cmd.CombinedOutput()
			cancel()
			InvalidateSubscriptionCache()
			if act == "logout" {
				res.OK = true
				res.Message = "已退出 ChatGPT 账户"
				if onComplete != nil {
					onComplete()
				}
				return res, nil
			}
		}
		authURL, started, err := launchAsyncAuthLogin(bin, []string{"login"}, onComplete)
		if err != nil {
			return res, err
		}
		res.OK = true
		res.Started = started
		res.AuthURL = authURL
		res.Command = "codex login"
		if act == "switch" {
			res.Message = "已发起切换 ChatGPT 账户，请在浏览器完成登录"
		} else {
			res.Message = "已发起 ChatGPT 重新登录，请在浏览器完成授权"
		}
		return res, nil

	case "Antigravity":
		agyBin := FindBinary("agy")
		geminiBin := FindBinary("gemini")
		if agyBin != "" {
			cmdStr := `agy -i "/login"`
			if act == "switch" {
				cmdStr = `agy -i "/logout"`
			}
			opened := openMacOSTerminalCommand(cmdStr)
			res.OK = true
			res.Started = opened
			res.Command = cmdStr
			if opened {
				res.Message = "已在宿主机终端打开 Antigravity 账户登录流程"
			} else {
				res.Message = fmt.Sprintf("请在宿主机终端执行 %s 完成 Google 账户操作", cmdStr)
			}
			return res, nil
		}
		if geminiBin != "" {
			cmdStr := "gemini"
			opened := openMacOSTerminalCommand(cmdStr)
			res.OK = true
			res.Started = opened
			res.Command = cmdStr
			res.Message = "请在宿主机终端完成 Gemini Google 账户登录"
			return res, nil
		}
		return res, errors.New("本机未安装 agy 或 gemini CLI")

	default:
		return res, fmt.Errorf("提供商 %s 不支持账户登录操作", provider)
	}
}

// StripJSONCComments removes // line comments and /* */ block comments outside JSON string literals.
func StripJSONCComments(raw []byte) []byte {
	out := make([]byte, 0, len(raw))
	inStr := false
	esc := false
	n := len(raw)
	for i := 0; i < n; i++ {
		c := raw[i]
		if inStr {
			out = append(out, c)
			if esc {
				esc = false
			} else if c == '\\' {
				esc = true
			} else if c == '"' {
				inStr = false
			}
			continue
		}
		if c == '"' {
			inStr = true
			out = append(out, c)
			continue
		}
		if c == '/' && i+1 < n {
			next := raw[i+1]
			if next == '/' {
				i += 2
				for i < n && raw[i] != '\n' {
					i++
				}
				if i < n {
					out = append(out, '\n')
				}
				continue
			}
			if next == '*' {
				i += 2
				for i+1 < n && !(raw[i] == '*' && raw[i+1] == '/') {
					i++
				}
				i++ // skip '/'
				continue
			}
		}
		out = append(out, c)
	}
	return out
}

func openCodeConfigPath(home string) string {
	dir := filepath.Join(home, ".config", "opencode")
	jsonc := filepath.Join(dir, "opencode.jsonc")
	jsonPlain := filepath.Join(dir, "opencode.json")
	if pathExists(jsonc) {
		return jsonc
	}
	if pathExists(jsonPlain) {
		return jsonPlain
	}
	return jsonc
}

// ReadOpenCodeModelConfig reads ~/.config/opencode/opencode.jsonc (or .json) and returns
// the primary/small model plus available OpenCode model slugs.
func ReadOpenCodeModelConfig(home string, catalog []proto.ModelOption) (proto.OpenCodeModelConfig, error) {
	if strings.TrimSpace(home) == "" {
		home, _ = os.UserHomeDir()
	}
	cfgPath := openCodeConfigPath(home)
	cfg := proto.OpenCodeModelConfig{
		ConfigPath: cfgPath,
	}
	if raw, err := os.ReadFile(cfgPath); err == nil && len(raw) > 0 {
		clean := StripJSONCComments(raw)
		var m map[string]any
		if json.Unmarshal(clean, &m) == nil {
			if v, ok := m["model"].(string); ok {
				cfg.Model = strings.TrimSpace(v)
			}
			if v, ok := m["small_model"].(string); ok {
				cfg.SmallModel = strings.TrimSpace(v)
			}
		}
	}
	seen := map[string]bool{}
	addModel := func(slug string) {
		s := strings.TrimSpace(slug)
		if s == "" || seen[s] {
			return
		}
		seen[s] = true
		cfg.AvailableModels = append(cfg.AvailableModels, s)
	}
	for _, opt := range catalog {
		if strings.EqualFold(opt.Provider, "OpenCode") {
			if strings.TrimSpace(opt.Slug) != "" {
				addModel(opt.Slug)
			} else {
				addModel(opt.Name)
			}
		}
	}
	addModel(cfg.Model)
	addModel(cfg.SmallModel)
	return cfg, nil
}

// WriteOpenCodeModelConfig atomically updates `model` and `small_model` in OpenCode's config file
// while preserving any other fields in the file.
func WriteOpenCodeModelConfig(home, model, smallModel string) (proto.OpenCodeModelConfig, error) {
	if strings.TrimSpace(home) == "" {
		home, _ = os.UserHomeDir()
	}
	cfgPath := openCodeConfigPath(home)
	if err := os.MkdirAll(filepath.Dir(cfgPath), 0o755); err != nil {
		return proto.OpenCodeModelConfig{}, err
	}
	doc := map[string]any{
		"$schema": "https://opencode.ai/config.json",
	}
	if raw, err := os.ReadFile(cfgPath); err == nil && len(raw) > 0 {
		clean := StripJSONCComments(raw)
		var existing map[string]any
		if json.Unmarshal(clean, &existing) == nil && existing != nil {
			doc = existing
		}
	}
	m := strings.TrimSpace(model)
	sm := strings.TrimSpace(smallModel)
	if m != "" {
		doc["model"] = m
	} else {
		delete(doc, "model")
	}
	if sm != "" {
		doc["small_model"] = sm
	} else {
		delete(doc, "small_model")
	}
	encoded, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return proto.OpenCodeModelConfig{}, err
	}
	encoded = append(encoded, '\n')
	tmp := cfgPath + ".tmp"
	if err := os.WriteFile(tmp, encoded, 0o600); err != nil {
		return proto.OpenCodeModelConfig{}, err
	}
	if err := os.Rename(tmp, cfgPath); err != nil {
		_ = os.Remove(tmp)
		return proto.OpenCodeModelConfig{}, err
	}
	InvalidateSubscriptionCache()
	return proto.OpenCodeModelConfig{
		ConfigPath: cfgPath,
		Model:      m,
		SmallModel: sm,
	}, nil
}
