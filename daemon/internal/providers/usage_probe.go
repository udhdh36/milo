package providers

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

type usageProbeCacheEntry struct {
	updatedAt time.Time
	subs      []proto.ProviderSubscription
	catalog   []proto.ModelOption
}

var (
	usageCacheMu sync.Mutex
	usageCache   usageProbeCacheEntry
)

const usageCacheTTL = 20 * time.Second

// InvalidateSubscriptionCache clears cached CLI usage & model probes so the next refresh queries live state.
func InvalidateSubscriptionCache() {
	usageCacheMu.Lock()
	usageCache = usageProbeCacheEntry{}
	usageCacheMu.Unlock()
}

func formatResetCountdown(resetAt time.Time, now time.Time) string {
	if resetAt.IsZero() || resetAt.Unix() <= 0 {
		return ""
	}
	diff := resetAt.Sub(now)
	if diff <= 0 {
		return ""
	}
	if diff < time.Minute {
		secs := int(math.Ceil(diff.Seconds()))
		if secs >= 60 {
			return "1m"
		}
		if secs < 1 {
			return ""
		}
		return fmt.Sprintf("%ds", secs)
	}
	mins := int(diff.Minutes())
	if mins < 60 {
		return fmt.Sprintf("%dm", mins)
	}
	hours := mins / 60
	remMins := mins % 60
	if hours < 24 {
		if remMins == 0 {
			return fmt.Sprintf("%dh", hours)
		}
		return fmt.Sprintf("%dh %dm", hours, remMins)
	}
	days := hours / 24
	remHours := hours % 24
	if remHours == 0 {
		return fmt.Sprintf("%dd", days)
	}
	return fmt.Sprintf("%dd %dh", days, remHours)
}

func formatWindowSummaryPart(prefix string, pct int, countdown string) string {
	cd := strings.TrimSpace(countdown)
	if cd == "" {
		return fmt.Sprintf("%s %d%%", prefix, pct)
	}
	return fmt.Sprintf("%s %d%% (%s)", prefix, pct, cd)
}

// CompactPlanLabel strips redundant provider/brand prefixes from a subscription plan label
// so that UI rows displaying `[Logo] Provider  Tier` show only concise tier names like
// "Pro", "Plus", "Ultra", "Max 20x", "免费", or "API".
func CompactPlanLabel(provider, raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return ""
	}
	lower := strings.ToLower(s)
	switch lower {
	case "api key 按需", "api key on-demand":
		return "API"
	case "cli 已登录", "cli signed in", "codex cli", "gemini cli":
		return "CLI"
	case "本地 ollama", "local ollama":
		return "本地"
	case "byom 自定义", "custom byom":
		return "BYOM"
	case "opencode 免费", "opencode free":
		return "免费"
	}

	prefixes := []string{
		"google one ai ",
		"google ai ",
		"google ",
		"antigravity ",
		"chatgpt ",
		"openai ",
		"claude ",
		"anthropic ",
		"opencode ",
		"deepseek ",
		"codex ",
		"gemini ",
		"ollama ",
	}
	if p := strings.ToLower(strings.TrimSpace(provider)); p != "" {
		prefixes = append([]string{p + " "}, prefixes...)
	}
	for {
		trimmedLower := strings.ToLower(s)
		stripped := false
		for _, pref := range prefixes {
			if strings.HasPrefix(trimmedLower, pref) && len(s) > len(pref) {
				s = strings.TrimSpace(s[len(pref):])
				stripped = true
				break
			}
		}
		if !stripped {
			break
		}
	}
	if strings.EqualFold(s, strings.TrimSpace(provider)) {
		return ""
	}
	if strings.EqualFold(s, "free") {
		return "免费"
	}
	return s
}

func clampPercent(v float64) int {
	p := int(math.Round(v))
	if p < 0 {
		return 0
	}
	if p > 100 {
		return 100
	}
	return p
}

func formatTokenCompact(tokens int64) string {
	switch {
	case tokens >= 1_000_000:
		return fmt.Sprintf("%.2fM", float64(tokens)/1_000_000.0)
	case tokens >= 1_000:
		return fmt.Sprintf("%.1fK", float64(tokens)/1_000.0)
	default:
		return fmt.Sprintf("%d", tokens)
	}
}

func isWeeklyQuotaWindow(w proto.QuotaWindow) bool {
	id := strings.ToLower(strings.TrimSpace(w.ID))
	label := strings.ToLower(strings.TrimSpace(w.Label))
	shortLabel := strings.ToLower(strings.TrimSpace(w.ShortLabel))
	return strings.Contains(id, "weekly") ||
		strings.Contains(id, "7d") ||
		strings.Contains(id, "week") ||
		strings.Contains(label, "周") ||
		strings.Contains(label, "7 天") ||
		strings.Contains(label, "7天") ||
		strings.Contains(label, "week") ||
		strings.Contains(shortLabel, "周") ||
		strings.Contains(shortLabel, "7d")
}

// WeeklyQuotaWindow returns the primary weekly quota window for a subscription, if present.
func WeeklyQuotaWindow(sub proto.ProviderSubscription) (proto.QuotaWindow, bool) {
	for _, w := range sub.QuotaWindows {
		id := strings.ToLower(strings.TrimSpace(w.ID))
		if id == "weekly" || id == "gemini_weekly" {
			return w, true
		}
	}
	var fallback *proto.QuotaWindow
	for i := range sub.QuotaWindows {
		w := sub.QuotaWindows[i]
		if !isWeeklyQuotaWindow(w) {
			continue
		}
		if !strings.EqualFold(strings.TrimSpace(w.ID), "3p_weekly") {
			return w, true
		}
		if fallback == nil {
			copyW := w
			fallback = &copyW
		}
	}
	if fallback != nil {
		return *fallback, true
	}
	return proto.QuotaWindow{}, false
}

// WeeklyRemainingPercent returns the provider's weekly remaining quota percentage,
// falling back to WindowRemainingPercent when no explicit weekly window is reported.
func WeeklyRemainingPercent(sub proto.ProviderSubscription) int {
	if w, ok := WeeklyQuotaWindow(sub); ok {
		return clampPercent(float64(w.RemainingPercent))
	}
	return clampPercent(float64(sub.WindowRemainingPercent))
}

func primaryWindowResetLabel(sub proto.ProviderSubscription) string {
	if w, ok := WeeklyQuotaWindow(sub); ok {
		label := strings.TrimSpace(w.ResetLabel)
		if label != "" && label != "待刷新" && label != "即将重置" {
			return label
		}
	}
	bestReset := ""
	bestPct := 101
	for _, w := range sub.QuotaWindows {
		label := strings.TrimSpace(w.ResetLabel)
		if label == "" || label == "待刷新" || label == "即将重置" {
			continue
		}
		if w.RemainingPercent < bestPct || bestReset == "" {
			bestPct = w.RemainingPercent
			bestReset = label
		}
	}
	if bestReset != "" {
		return bestReset
	}
	return "实时窗口计量"
}

// ComputeAggregateQuota derives the summary QuotaSnapshot directly from probed provider states and recorded local usage counters.
func ComputeAggregateQuota(subs []proto.ProviderSubscription, prev proto.QuotaSnapshot) proto.QuotaSnapshot {
	enabledReady := 0
	authenticatedCount := 0
	var windowed []proto.ProviderSubscription
	for _, s := range subs {
		if s.Authenticated {
			authenticatedCount++
		}
		if s.IsEnabled && s.Authenticated {
			enabledReady++
			if s.HasQuotaWindow {
				windowed = append(windowed, s)
			}
		}
	}

	out := proto.QuotaSnapshot{
		FastRequestsRemaining: enabledReady,
		FastRequestsTotal:     authenticatedCount,
		TokensUsed:            prev.TokensUsed,
		TokenBalanceLabel:     formatTokenCompact(prev.TokensUsed),
		DrawingCredits:        prev.DrawingCredits,
	}

	switch {
	case len(windowed) == 1:
		w := windowed[0]
		out.RemainingPercent = WeeklyRemainingPercent(w)
		plan := strings.TrimSpace(w.PlanLabel)
		prov := strings.TrimSpace(w.Provider)
		switch {
		case plan != "" && prov != "" && !strings.HasPrefix(strings.ToLower(plan), strings.ToLower(prov)):
			out.PlanName = prov + " " + plan
		case plan != "":
			out.PlanName = plan
		case prov != "":
			out.PlanName = prov
		default:
			out.PlanName = "本机订阅通道"
		}
		out.ResetCountdown = primaryWindowResetLabel(w)
	case len(windowed) > 1:
		minPct := WeeklyRemainingPercent(windowed[0])
		for _, w := range windowed[1:] {
			if p := WeeklyRemainingPercent(w); p < minPct {
				minPct = p
			}
		}
		out.RemainingPercent = minPct
		out.PlanName = fmt.Sprintf("%d 个订阅", len(windowed))
		out.ResetCountdown = "各模型周余量"
	case enabledReady > 0:
		out.RemainingPercent = 100
		out.PlanName = "按需通道"
		out.ResetCountdown = "无固定时间窗上限"
	default:
		out.RemainingPercent = 0
		out.PlanName = "未登录订阅"
		out.ResetCountdown = "请先登录 CLI 或配置 API Key"
	}
	return out
}

type codexUsageResult struct {
	HasQuota     bool
	PlanLabel    string
	RemainingPct int
	ResetLabel   string
	Detail       string
	Windows      []proto.QuotaWindow
	Models       []proto.ModelOption
}

func startProcessGroupCmdWithStdin(ctx context.Context, bin string, args []string) (*exec.Cmd, io.WriteCloser, io.ReadCloser, func(), error) {
	cmd := exec.Command(bin, args...)
	cmd.Env = EnrichedEnv()
	configureProcAttr(&cmd.SysProcAttr)
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return nil, nil, nil, nil, err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return nil, nil, nil, nil, err
	}
	cmd.Stderr = nil
	if err := cmd.Start(); err != nil {
		return nil, nil, nil, nil, err
	}
	stopWatch := func() {}
	if ctx.Done() != nil {
		done := make(chan struct{})
		exited := make(chan struct{})
		go func(p *os.Process) {
			defer close(exited)
			select {
			case <-ctx.Done():
				terminateProcessGroup(p)
			case <-done:
			}
		}(cmd.Process)
		var once sync.Once
		stopWatch = func() {
			once.Do(func() {
				close(done)
				<-exited
			})
		}
	}
	return cmd, stdin, stdout, stopWatch, nil
}

func parseCodexPlanLabel(planType string) string {
	s := strings.TrimSpace(planType)
	switch strings.ToLower(s) {
	case "plus":
		return "Plus"
	case "pro":
		return "Pro"
	case "team":
		return "Team"
	case "enterprise":
		return "Enterprise"
	case "free":
		return "免费"
	case "":
		return "CLI"
	default:
		return strings.ToUpper(s[:1]) + s[1:]
	}
}

func parseCodexUsagePayloads(accountJSON, rateLimitsJSON []byte, now time.Time) codexUsageResult {
	var res codexUsageResult
	var planType string
	if len(accountJSON) > 0 {
		var acc struct {
			Account struct {
				PlanType string `json:"planType"`
			} `json:"account"`
		}
		if json.Unmarshal(accountJSON, &acc) == nil && acc.Account.PlanType != "" {
			planType = acc.Account.PlanType
		}
	}
	if len(rateLimitsJSON) == 0 {
		if planType != "" {
			res.PlanLabel = parseCodexPlanLabel(planType)
		}
		return res
	}
	var rl struct {
		RateLimits struct {
			PlanType string `json:"planType"`
			Primary  *struct {
				UsedPercent float64 `json:"usedPercent"`
				ResetsAt    int64   `json:"resetsAt"`
			} `json:"primary"`
			Secondary *struct {
				UsedPercent float64 `json:"usedPercent"`
				ResetsAt    int64   `json:"resetsAt"`
			} `json:"secondary"`
		} `json:"rateLimits"`
	}
	if json.Unmarshal(rateLimitsJSON, &rl) != nil {
		return res
	}
	if rl.RateLimits.PlanType != "" {
		planType = rl.RateLimits.PlanType
	}
	res.PlanLabel = parseCodexPlanLabel(planType)

	hasPrimary := rl.RateLimits.Primary != nil
	hasSecondary := rl.RateLimits.Secondary != nil
	if !hasPrimary && !hasSecondary {
		return res
	}
	res.HasQuota = true
	rem5h := 100
	var reset5h time.Time
	if hasPrimary {
		rem5h = clampPercent(100.0 - rl.RateLimits.Primary.UsedPercent)
		if rl.RateLimits.Primary.ResetsAt > 0 {
			reset5h = time.Unix(rl.RateLimits.Primary.ResetsAt, 0)
		}
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "5h",
			Label:            "5 小时",
			ShortLabel:       "5h",
			RemainingPercent: rem5h,
			ResetLabel:       formatResetCountdown(reset5h, now),
		})
	}
	remWeek := 100
	var resetWeek time.Time
	if hasSecondary {
		remWeek = clampPercent(100.0 - rl.RateLimits.Secondary.UsedPercent)
		if rl.RateLimits.Secondary.ResetsAt > 0 {
			resetWeek = time.Unix(rl.RateLimits.Secondary.ResetsAt, 0)
		}
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "weekly",
			Label:            "每周",
			ShortLabel:       "周",
			RemainingPercent: remWeek,
			ResetLabel:       formatResetCountdown(resetWeek, now),
		})
	}
	res.RemainingPct = rem5h
	if hasSecondary && (!hasPrimary || remWeek < rem5h) {
		res.RemainingPct = remWeek
	}
	switch {
	case hasPrimary && hasSecondary:
		res.ResetLabel = fmt.Sprintf("%s · 周余 %d%%", formatWindowSummaryPart("5h 余", rem5h, formatResetCountdown(reset5h, now)), remWeek)
	case hasPrimary:
		res.ResetLabel = formatWindowSummaryPart("5h 余", rem5h, formatResetCountdown(reset5h, now))
	default:
		res.ResetLabel = formatWindowSummaryPart("周余", remWeek, formatResetCountdown(resetWeek, now))
	}
	res.Detail = "Codex CLI 实时用量"
	return res
}

func readCodexCacheContextWindows(home string) map[string]int {
	out := map[string]int{}
	codexHome := strings.TrimSpace(os.Getenv("CODEX_HOME"))
	if codexHome == "" && home != "" {
		codexHome = filepath.Join(home, ".codex")
	}
	if codexHome == "" {
		return out
	}
	raw, err := os.ReadFile(filepath.Join(codexHome, "models_cache.json"))
	if err != nil || len(raw) == 0 {
		return out
	}
	var cache struct {
		Models []struct {
			Slug          string `json:"slug"`
			ContextWindow int    `json:"context_window"`
		} `json:"models"`
	}
	if json.Unmarshal(raw, &cache) != nil {
		return out
	}
	for _, m := range cache.Models {
		s := strings.ToLower(strings.TrimSpace(m.Slug))
		if s != "" && m.ContextWindow > 0 {
			out[s] = m.ContextWindow
		}
	}
	return out
}

func parseCodexLiveModelList(modelsJSON []byte) []proto.ModelOption {
	return parseCodexLiveModelListWithCache(modelsJSON, nil)
}

func parseCodexLiveModelListWithCache(modelsJSON []byte, cacheContextBySlug map[string]int) []proto.ModelOption {
	if len(modelsJSON) == 0 {
		return nil
	}
	var payload struct {
		Data []struct {
			ID                        string `json:"id"`
			Model                     string `json:"model"`
			DisplayName               string `json:"displayName"`
			Hidden                    bool   `json:"hidden"`
			IsDefault                 bool   `json:"isDefault"`
			ContextWindow             int    `json:"contextWindow"`
			ContextWindowSnake        int    `json:"context_window"`
			DefaultReasoningEffort    string `json:"defaultReasoningEffort"`
			SupportedReasoningEfforts []struct {
				ReasoningEffort string `json:"reasoningEffort"`
			} `json:"supportedReasoningEfforts"`
			AdditionalSpeedTiers []string `json:"additionalSpeedTiers"`
			ServiceTiers         []struct {
				ID   string `json:"id"`
				Name string `json:"name"`
			} `json:"serviceTiers"`
		} `json:"data"`
	}
	if json.Unmarshal(modelsJSON, &payload) != nil || len(payload.Data) == 0 {
		return nil
	}
	var out []proto.ModelOption
	seen := map[string]bool{}
	for _, m := range payload.Data {
		if m.Hidden {
			continue
		}
		slug := strings.TrimSpace(m.Model)
		if slug == "" {
			slug = strings.TrimSpace(m.ID)
		}
		if slug == "" || seen[slug] {
			continue
		}
		seen[slug] = true

		var rawEfforts []string
		for _, re := range m.SupportedReasoningEfforts {
			if tok, ok := parseReasoningEffortToken(re.ReasoningEffort); ok {
				rawEfforts = append(rawEfforts, tok)
			}
		}
		efforts := sortReasoningEfforts(rawEfforts)
		if len(efforts) == 0 {
			efforts, _ = FallbackSupportedEffortsForModel("ChatGPT", slug, m.DisplayName)
		}
		defEff, defOK := parseReasoningEffortToken(m.DefaultReasoningEffort)
		hasDef := false
		if defOK {
			for _, e := range efforts {
				if e == defEff {
					hasDef = true
					break
				}
			}
		}
		if !hasDef && len(efforts) > 0 {
			defEff = efforts[len(efforts)/2]
		}

		fast := false
		for _, t := range m.AdditionalSpeedTiers {
			if strings.EqualFold(t, "fast") {
				fast = true
				break
			}
		}
		if !fast {
			for _, st := range m.ServiceTiers {
				if strings.EqualFold(st.ID, "priority") || strings.EqualFold(st.Name, "fast") {
					fast = true
					break
				}
			}
		}
		ctxWin := m.ContextWindow
		if ctxWin <= 0 {
			ctxWin = m.ContextWindowSnake
		}
		if ctxWin <= 0 && len(cacheContextBySlug) > 0 {
			ctxWin = cacheContextBySlug[strings.ToLower(slug)]
		}
		if ctxWin <= 0 {
			ctxWin = 272_000
		}
		name := strings.TrimSpace(m.DisplayName)
		if name == "" {
			name = slug
		}
		tag := "Codex CLI"
		if m.IsDefault {
			tag = "默认主力"
		} else if fast {
			tag = "支持极速"
		}
		var fastHint *string
		if fast {
			fastHint = strPtr("Codex Priority 优先算力通道，约 2x 响应速度")
		}
		opt := SanitizeModelOption(proto.ModelOption{
			Provider:            "ChatGPT",
			Slug:                slug,
			Name:                name,
			Tag:                 tag,
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
			SupportsFastMode:    fast,
			FastModeHint:        fastHint,
		})
		if m.IsDefault {
			out = append([]proto.ModelOption{opt}, out...)
		} else {
			out = append(out, opt)
		}
	}
	if len(out) > 64 {
		out = out[:64]
	}
	return out
}

func probeCodexUsage(ctx context.Context, bin string) codexUsageResult {
	if bin == "" {
		return codexUsageResult{}
	}
	pctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	cmd, stdin, stdout, stopWatch, err := startProcessGroupCmdWithStdin(pctx, bin, []string{"app-server"})
	if err != nil {
		return codexUsageResult{}
	}
	defer func() {
		stopWatch()
		_ = stdin.Close()
		terminateProcessGroup(cmd.Process)
		_ = cmd.Wait()
	}()

	reqs := []string{
		`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo":{"name":"milo","version":"2.35.10"}}}`,
		`{"jsonrpc":"2.0","method":"initialized","params":{}}`,
		`{"jsonrpc":"2.0","id":2,"method":"account/read","params":{"refreshToken":false}}`,
		`{"jsonrpc":"2.0","id":3,"method":"account/rateLimits/read","params":{}}`,
		`{"jsonrpc":"2.0","id":4,"method":"model/list","params":{}}`,
	}
	for _, r := range reqs {
		_, _ = io.WriteString(stdin, r+"\n")
	}

	var mu sync.Mutex
	var accRaw, rlRaw, modelsRaw json.RawMessage
	var got2, got3, got4 bool
	done := make(chan struct{})
	go func() {
		defer close(done)
		sc := bufio.NewScanner(stdout)
		sc.Buffer(make([]byte, 32*1024), 1024*1024)
		for sc.Scan() {
			var env struct {
				ID     int             `json:"id"`
				Result json.RawMessage `json:"result"`
				Error  json.RawMessage `json:"error"`
			}
			if json.Unmarshal(sc.Bytes(), &env) == nil {
				mu.Lock()
				switch env.ID {
				case 2:
					got2 = true
					if len(env.Result) > 0 {
						accRaw = append([]byte(nil), env.Result...)
					}
				case 3:
					got3 = true
					if len(env.Result) > 0 {
						rlRaw = append([]byte(nil), env.Result...)
					}
				case 4:
					got4 = true
					if len(env.Result) > 0 {
						modelsRaw = append([]byte(nil), env.Result...)
					}
				}
				allReady := got2 && got3 && got4
				mu.Unlock()
				if allReady {
					return
				}
			}
		}
	}()

	select {
	case <-done:
	case <-pctx.Done():
	}
	mu.Lock()
	accCopy := append([]byte(nil), accRaw...)
	rlCopy := append([]byte(nil), rlRaw...)
	modelsCopy := append([]byte(nil), modelsRaw...)
	mu.Unlock()
	out := parseCodexUsagePayloads(accCopy, rlCopy, time.Now())
	home, _ := os.UserHomeDir()
	out.Models = parseCodexLiveModelListWithCache(modelsCopy, readCodexCacheContextWindows(home))
	return out
}

type agyUsageResult struct {
	HasQuota           bool
	RemainingPct       int
	ThirdPartyWeekPct  int
	HasThirdPartyQuota bool
	ResetLabel         string
	Windows            []proto.QuotaWindow
}

func buildAgyUsageResult(
	gemini5h int,
	hasGemini5h bool,
	gemini5hReset time.Time,
	geminiWeek int,
	hasGeminiWeek bool,
	geminiWeekReset time.Time,
	tpWeek int,
	hasTPWeek bool,
	tpWeekReset time.Time,
	now time.Time,
) agyUsageResult {
	res := agyUsageResult{
		HasQuota:           true,
		ThirdPartyWeekPct:  tpWeek,
		HasThirdPartyQuota: hasTPWeek,
	}
	if hasGemini5h {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "gemini_5h",
			Label:            "Gemini 5h",
			ShortLabel:       "5h",
			RemainingPercent: gemini5h,
			ResetLabel:       formatResetCountdown(gemini5hReset, now),
		})
	}
	if hasGeminiWeek {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "gemini_weekly",
			Label:            "Gemini 周",
			ShortLabel:       "周",
			RemainingPercent: geminiWeek,
			ResetLabel:       formatResetCountdown(geminiWeekReset, now),
		})
	}
	if hasTPWeek {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "3p_weekly",
			Label:            "Claude/GPT 周",
			ShortLabel:       "3P 周",
			RemainingPercent: tpWeek,
			ResetLabel:       formatResetCountdown(tpWeekReset, now),
		})
	}
	if hasGeminiWeek && hasGemini5h {
		res.RemainingPct = geminiWeek
		if gemini5h < geminiWeek {
			res.RemainingPct = gemini5h
		}
		resetRef := geminiWeekReset
		if gemini5h < geminiWeek && !gemini5hReset.IsZero() && gemini5hReset.Unix() > 0 {
			resetRef = gemini5hReset
		}
		base := fmt.Sprintf("%s · 5h 余 %d%%", formatWindowSummaryPart("Gemini 周余", geminiWeek, formatResetCountdown(resetRef, now)), gemini5h)
		if hasTPWeek {
			base += fmt.Sprintf(" · Claude/GPT 周余 %d%%", tpWeek)
		}
		res.ResetLabel = base
	} else if hasGeminiWeek {
		res.RemainingPct = geminiWeek
		res.ResetLabel = formatWindowSummaryPart("Gemini 周余", geminiWeek, formatResetCountdown(geminiWeekReset, now))
		if hasTPWeek {
			res.ResetLabel += fmt.Sprintf(" · Claude/GPT 周余 %d%%", tpWeek)
		}
	} else {
		res.RemainingPct = gemini5h
		res.ResetLabel = formatWindowSummaryPart("Gemini 5h 余", gemini5h, formatResetCountdown(gemini5hReset, now))
	}
	return res
}

func parseAgyUsageJSON(raw []byte, now time.Time) (agyUsageResult, bool) {
	var top struct {
		Response string `json:"response"`
		Command  *struct {
			Data *struct {
				Groups []struct {
					Name    string `json:"name"`
					Buckets []struct {
						Window            string  `json:"window"`
						RemainingFraction float64 `json:"remaining_fraction"`
						ResetTime         string  `json:"reset_time"`
						Disabled          bool    `json:"disabled"`
					} `json:"buckets"`
				} `json:"groups"`
			} `json:"data"`
		} `json:"command"`
	}
	// Strip any non-JSON preamble like "Fetching..." if stdout mixed lines
	idx := strings.IndexByte(string(raw), '{')
	if idx < 0 {
		return agyUsageResult{}, false
	}
	if json.Unmarshal(raw[idx:], &top) != nil {
		return agyUsageResult{}, false
	}
	if top.Command == nil || top.Command.Data == nil || len(top.Command.Data.Groups) == 0 {
		if strings.TrimSpace(top.Response) != "" {
			return parseAgyUsageTSV(top.Response, now)
		}
		return agyUsageResult{}, false
	}

	var gemini5h, geminiWeek int
	var hasGemini5h, hasGeminiWeek bool
	var geminiWeekReset, gemini5hReset, tpWeekReset time.Time
	var tpWeek int
	var hasTPWeek bool

	for _, g := range top.Command.Data.Groups {
		gn := strings.ToLower(g.Name)
		isGemini := strings.Contains(gn, "gemini")
		isTP := strings.Contains(gn, "claude") || strings.Contains(gn, "gpt")
		for _, b := range g.Buckets {
			if b.Disabled {
				continue
			}
			pct := clampPercent(b.RemainingFraction * 100.0)
			rt, _ := time.Parse(time.RFC3339, strings.TrimSpace(b.ResetTime))
			switch {
			case isGemini && b.Window == "weekly":
				geminiWeek = pct
				hasGeminiWeek = true
				geminiWeekReset = rt
			case isGemini && b.Window == "5h":
				gemini5h = pct
				hasGemini5h = true
				gemini5hReset = rt
			case isTP && b.Window == "weekly":
				tpWeek = pct
				hasTPWeek = true
				tpWeekReset = rt
			}
		}
	}

	if !hasGemini5h && !hasGeminiWeek {
		return agyUsageResult{}, false
	}
	return buildAgyUsageResult(
		gemini5h, hasGemini5h, gemini5hReset,
		geminiWeek, hasGeminiWeek, geminiWeekReset,
		tpWeek, hasTPWeek, tpWeekReset,
		now,
	), true
}

func parseAgyUsageTSV(raw string, now time.Time) (agyUsageResult, bool) {
	var gemini5h, geminiWeek, tpWeek int
	var hasGemini5h, hasGeminiWeek, hasTPWeek bool
	var gemini5hReset, geminiWeekReset, tpWeekReset time.Time

	for _, line := range strings.Split(raw, "\n") {
		cols := strings.Split(line, "\t")
		if len(cols) < 3 {
			continue
		}
		grp := strings.ToLower(strings.TrimSpace(cols[0]))
		bucket := strings.ToLower(strings.TrimSpace(cols[1]))
		val := strings.TrimSuffix(strings.TrimSpace(cols[2]), "%")
		if strings.EqualFold(val, "disabled") {
			continue
		}
		pct, err := strconv.Atoi(val)
		if err != nil {
			continue
		}
		var rt time.Time
		if len(cols) >= 4 {
			rt, _ = time.Parse(time.RFC3339, strings.TrimSpace(cols[3]))
		}
		if strings.Contains(grp, "gemini") {
			if strings.Contains(bucket, "week") {
				geminiWeek, hasGeminiWeek, geminiWeekReset = clampPercent(float64(pct)), true, rt
			} else if strings.Contains(bucket, "five") || strings.Contains(bucket, "5") {
				gemini5h, hasGemini5h, gemini5hReset = clampPercent(float64(pct)), true, rt
			}
		} else if strings.Contains(grp, "claude") || strings.Contains(grp, "gpt") {
			if strings.Contains(bucket, "week") {
				tpWeek, hasTPWeek, tpWeekReset = clampPercent(float64(pct)), true, rt
			}
		}
	}
	if !hasGemini5h && !hasGeminiWeek {
		return agyUsageResult{}, false
	}
	return buildAgyUsageResult(
		gemini5h, hasGemini5h, gemini5hReset,
		geminiWeek, hasGeminiWeek, geminiWeekReset,
		tpWeek, hasTPWeek, tpWeekReset,
		now,
	), true
}

func probeAgyUsage(ctx context.Context, agyBin string) (agyUsageResult, bool) {
	if agyBin == "" {
		return agyUsageResult{}, false
	}
	pctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	cmd, stdout, stderr, finishWatch, err := startProcessGroupCmd(pctx, "Antigravity", agyBin, []string{"-p", "/usage", "--output-format", "json", "--print-timeout", "10s"}, "")
	if err != nil {
		return agyUsageResult{}, false
	}
	go func() { _, _ = io.Copy(io.Discard, stderr) }()
	defer func() {
		finishWatch()
		terminateProcessGroup(cmd.Process)
		_ = cmd.Wait()
	}()
	raw, _ := io.ReadAll(io.LimitReader(stdout, 512*1024))
	if res, ok := parseAgyUsageJSON(raw, time.Now()); ok {
		return res, true
	}
	return parseAgyUsageTSV(string(raw), time.Now())
}

type agyACPInfo struct {
	TierName string
	Models   []proto.ModelOption
}

type acpConfigOptionValue struct {
	Value string `json:"value"`
	Name  string `json:"name"`
}

type acpConfigOption struct {
	ID           string                 `json:"id"`
	Name         string                 `json:"name"`
	Category     string                 `json:"category"`
	Type         string                 `json:"type"`
	CurrentValue string                 `json:"currentValue"`
	Options      []acpConfigOptionValue `json:"options"`
}

type acpAvailableModel struct {
	ModelID string `json:"modelId"`
	Name    string `json:"name"`
}

type acpSessionNewResult struct {
	SessionID string `json:"sessionId"`
	Models    *struct {
		CurrentModelID  string              `json:"currentModelId"`
		AvailableModels []acpAvailableModel `json:"availableModels"`
	} `json:"models"`
	ConfigOptions []acpConfigOption `json:"configOptions"`
	Meta          *struct {
		Antigravity *struct {
			Tier *struct {
				Name string `json:"name"`
			} `json:"tier"`
		} `json:"antigravity"`
	} `json:"_meta"`
}

type acpThoughtLevelSpec struct {
	Found        bool
	Options      []string
	CurrentValue string
}

func extractThoughtLevelSpec(configOpts []acpConfigOption) acpThoughtLevelSpec {
	if len(configOpts) == 0 {
		return acpThoughtLevelSpec{Found: false}
	}
	for _, co := range configOpts {
		if co.ID != "thought_level" {
			continue
		}
		var rawOpts []string
		for _, o := range co.Options {
			if tok, ok := parseReasoningEffortToken(o.Value); ok {
				rawOpts = append(rawOpts, tok)
			}
		}
		opts := sortReasoningEfforts(rawOpts)
		cur := ""
		if curTok, ok := parseReasoningEffortToken(co.CurrentValue); ok {
			cur = curTok
		}
		return acpThoughtLevelSpec{Found: true, Options: opts, CurrentValue: cur}
	}
	return acpThoughtLevelSpec{Found: true, Options: make([]string, 0)}
}

func normalizeAgyEfforts(spec acpThoughtLevelSpec) ([]string, string) {
	if len(spec.Options) == 0 {
		return make([]string, 0), "NONE"
	}
	efforts := sortReasoningEfforts(spec.Options)
	if len(efforts) == 0 {
		return make([]string, 0), "NONE"
	}
	seen := make(map[string]bool, len(efforts))
	for _, e := range efforts {
		seen[e] = true
	}
	defEff := spec.CurrentValue
	if curTok, ok := parseReasoningEffortToken(defEff); ok && seen[curTok] {
		defEff = curTok
	} else {
		defEff = efforts[len(efforts)-1]
	}
	return efforts, defEff
}

func parseAgyACPModels(res acpSessionNewResult, perModelTL map[string]acpThoughtLevelSpec) agyACPInfo {
	var info agyACPInfo
	if res.Meta != nil && res.Meta.Antigravity != nil && res.Meta.Antigravity.Tier != nil {
		info.TierName = strings.TrimSpace(res.Meta.Antigravity.Tier.Name)
	}

	availEffortsByBase := map[string][]string{}
	availSeenByBase := map[string]map[string]bool{}
	if res.Models != nil {
		for _, am := range res.Models.AvailableModels {
			baseSlug, extEff := NormalizeLegacyAgyModel(am.ModelID)
			if baseSlug == "" || extEff == "" {
				continue
			}
			key := strings.ToLower(baseSlug)
			if availSeenByBase[key] == nil {
				availSeenByBase[key] = map[string]bool{}
			}
			if !availSeenByBase[key][extEff] {
				availSeenByBase[key][extEff] = true
				availEffortsByBase[key] = append(availEffortsByBase[key], extEff)
			}
		}
		for key, list := range availEffortsByBase {
			availEffortsByBase[key] = sortReasoningEfforts(list)
		}
	}

	var modelOpt *acpConfigOption
	var initTL *acpThoughtLevelSpec
	for i := range res.ConfigOptions {
		switch res.ConfigOptions[i].ID {
		case "model":
			modelOpt = &res.ConfigOptions[i]
		case "thought_level":
			spec := extractThoughtLevelSpec(res.ConfigOptions)
			initTL = &spec
		}
	}

	if modelOpt != nil && len(modelOpt.Options) > 0 {
		seen := map[string]bool{}
		for _, m := range modelOpt.Options {
			slug := strings.TrimSpace(m.Value)
			name := strings.TrimSpace(m.Name)
			if slug == "" || name == "" || seen[slug] {
				continue
			}
			seen[slug] = true

			var efforts []string
			var defEff string
			if spec, ok := perModelTL[slug]; ok && spec.Found {
				// 100% trust live ACP per-model thought_level options:
				// if non-empty, use those exact tiers; if empty, preserve [] unless session/new availableModels explicitly lists tiers for this base slug.
				efforts, defEff = normalizeAgyEfforts(spec)
				if len(efforts) == 0 {
					if fb := availEffortsByBase[strings.ToLower(slug)]; len(fb) > 0 {
						efforts = append([]string(nil), fb...)
						defEff = efforts[len(efforts)-1]
					}
				}
			} else if slug == modelOpt.CurrentValue && initTL != nil && initTL.Found {
				efforts, defEff = normalizeAgyEfforts(*initTL)
			} else if fb := availEffortsByBase[strings.ToLower(slug)]; len(fb) > 0 {
				efforts = append([]string(nil), fb...)
				defEff = efforts[len(efforts)-1]
			} else {
				efforts, defEff = FallbackSupportedEffortsForModel("Antigravity", slug, name)
			}

			info.Models = append(info.Models, SanitizeModelOption(proto.ModelOption{
				Provider:            "Antigravity",
				Slug:                slug,
				Name:                name,
				Tag:                 agyTagForSlug(slug, slug == modelOpt.CurrentValue),
				ContextWindowTokens: agyContextWindowForSlug(slug),
				SupportedEfforts:    efforts,
				DefaultEffort:       defEff,
			}))
		}
		return info
	}

	if res.Models == nil {
		return info
	}
	curBase, curDefEff := NormalizeLegacyAgyModel(res.Models.CurrentModelID)
	type legacyGroup struct {
		slug    string
		name    string
		efforts []string
		seenEff map[string]bool
	}
	var order []string
	groups := map[string]*legacyGroup{}
	for _, m := range res.Models.AvailableModels {
		rawSlug := strings.TrimSpace(m.ModelID)
		rawName := strings.TrimSpace(m.Name)
		if rawSlug == "" || rawName == "" {
			continue
		}
		baseSlug, extEff := NormalizeLegacyAgyModel(rawSlug)
		baseName, _ := NormalizeLegacyAgyModel(rawName)
		if baseSlug == "" {
			baseSlug = rawSlug
		}
		if baseName == "" {
			baseName = rawName
		}
		g, ok := groups[baseSlug]
		if !ok {
			g = &legacyGroup{slug: baseSlug, name: baseName, seenEff: map[string]bool{}}
			groups[baseSlug] = g
			order = append(order, baseSlug)
		}
		if extEff != "" && !g.seenEff[extEff] {
			g.seenEff[extEff] = true
			g.efforts = append(g.efforts, extEff)
		}
	}
	for _, baseSlug := range order {
		g := groups[baseSlug]
		efforts := make([]string, 0)
		defEff := "NONE"
		if len(g.efforts) > 0 {
			efforts = sortReasoningEfforts(g.efforts)
			defEff = efforts[len(efforts)-1]
			if strings.EqualFold(baseSlug, curBase) && curDefEff != "" && g.seenEff[curDefEff] {
				defEff = curDefEff
			}
		} else {
			efforts, defEff = FallbackSupportedEffortsForModel("Antigravity", g.slug, g.name)
		}
		info.Models = append(info.Models, SanitizeModelOption(proto.ModelOption{
			Provider:            "Antigravity",
			Slug:                g.slug,
			Name:                g.name,
			Tag:                 agyTagForSlug(g.slug, strings.EqualFold(g.slug, curBase)),
			ContextWindowTokens: agyContextWindowForSlug(g.slug),
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
		}))
	}
	return info
}

// probeAgyACP queries `agy acp` for the live canonical model catalog and per-model thought_level
// options. `session/set_config_option` calls MUST be sent strictly one at a time on the shared
// sessionId; pipelining them concurrently races on `session.model` inside `agy acp` and causes
// tunable models (e.g. Gemini 4 Carbon, Claude Opus 5.5) to read Orchestrator's empty thought_level.
func probeAgyACP(ctx context.Context, agyBin string) agyACPInfo {
	if agyBin == "" {
		return agyACPInfo{}
	}
	pctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	cmd, stdin, stdout, stopWatch, err := startProcessGroupCmdWithStdin(pctx, agyBin, []string{"acp"})
	if err != nil {
		return agyACPInfo{}
	}
	defer func() {
		stopWatch()
		_ = stdin.Close()
		terminateProcessGroup(cmd.Process)
		_ = cmd.Wait()
	}()

	cwd, _ := os.Getwd()
	if cwd == "" || cwd == "/" {
		if home, hErr := os.UserHomeDir(); hErr == nil && home != "" {
			cwd = home
		} else {
			cwd = "/tmp"
		}
	}
	_, _ = io.WriteString(stdin, `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,"clientInfo":{"name":"milo","version":"2.35.10"}}}`+"\n")
	req2, _ := json.Marshal(map[string]any{
		"jsonrpc": "2.0",
		"id":      2,
		"method":  "session/new",
		"params":  map[string]any{"cwd": cwd, "mcpServers": []any{}},
	})
	_, _ = io.WriteString(stdin, string(req2)+"\n")

	linesCh := make(chan []byte, 64)
	go func() {
		defer close(linesCh)
		sc := bufio.NewScanner(stdout)
		sc.Buffer(make([]byte, 64*1024), 2*1024*1024)
		for sc.Scan() {
			cp := append([]byte(nil), sc.Bytes()...)
			select {
			case linesCh <- cp:
			case <-pctx.Done():
				return
			}
		}
	}()

	var newRes *acpSessionNewResult
	var queueSlugs []string
	activeReqID := 0
	activeSlug := ""
	nextID := 100
	perModelTL := map[string]acpThoughtLevelSpec{}

	sendNextModelProbe := func() bool {
		if newRes == nil || len(queueSlugs) == 0 {
			return false
		}
		slug := queueSlugs[0]
		queueSlugs = queueSlugs[1:]
		activeReqID = nextID
		activeSlug = slug
		nextID++
		req, _ := json.Marshal(map[string]any{
			"jsonrpc": "2.0",
			"id":      activeReqID,
			"method":  "session/set_config_option",
			"params": map[string]any{
				"sessionId": newRes.SessionID,
				"configId":  "model",
				"value":     slug,
			},
		})
		_, _ = io.WriteString(stdin, string(req)+"\n")
		return true
	}

	sendSessionClose := func() {
		if newRes != nil && newRes.SessionID != "" {
			closeReq, _ := json.Marshal(map[string]any{
				"jsonrpc": "2.0",
				"id":      999,
				"method":  "session/close",
				"params":  map[string]any{"sessionId": newRes.SessionID},
			})
			_, _ = io.WriteString(stdin, string(closeReq)+"\n")
		}
	}

	for {
		select {
		case <-pctx.Done():
			if newRes == nil {
				return agyACPInfo{}
			}
			return parseAgyACPModels(*newRes, perModelTL)
		case raw, ok := <-linesCh:
			if !ok {
				if newRes == nil {
					return agyACPInfo{}
				}
				return parseAgyACPModels(*newRes, perModelTL)
			}
			var env struct {
				ID     int             `json:"id"`
				Result json.RawMessage `json:"result"`
			}
			if json.Unmarshal(raw, &env) != nil || len(env.Result) == 0 {
				continue
			}
			if env.ID == 2 && newRes == nil {
				var parsed acpSessionNewResult
				if json.Unmarshal(env.Result, &parsed) != nil {
					return agyACPInfo{}
				}
				newRes = &parsed
				var modelOpt *acpConfigOption
				for i := range parsed.ConfigOptions {
					if parsed.ConfigOptions[i].ID == "model" {
						modelOpt = &parsed.ConfigOptions[i]
						break
					}
				}
				if modelOpt != nil && len(modelOpt.Options) > 0 {
					initSpec := extractThoughtLevelSpec(parsed.ConfigOptions)
					if modelOpt.CurrentValue != "" {
						perModelTL[modelOpt.CurrentValue] = initSpec
					}
					seenQueued := map[string]bool{}
					for _, opt := range modelOpt.Options {
						slug := strings.TrimSpace(opt.Value)
						if slug == "" || slug == modelOpt.CurrentValue || seenQueued[slug] {
							continue
						}
						seenQueued[slug] = true
						queueSlugs = append(queueSlugs, slug)
					}
				}
				if !sendNextModelProbe() {
					sendSessionClose()
					return parseAgyACPModels(parsed, perModelTL)
				}
			} else if activeReqID != 0 && env.ID == activeReqID {
				slug := activeSlug
				activeReqID = 0
				activeSlug = ""
				var cfgRes struct {
					ConfigOptions []acpConfigOption `json:"configOptions"`
				}
				if json.Unmarshal(env.Result, &cfgRes) == nil {
					if spec := extractThoughtLevelSpec(cfgRes.ConfigOptions); spec.Found {
						perModelTL[slug] = spec
					}
				}
				if !sendNextModelProbe() {
					sendSessionClose()
					return parseAgyACPModels(*newRes, perModelTL)
				}
			}
		}
	}
}

type claudeAuthProbe struct {
	LoggedIn         bool
	SubscriptionType string
	AuthMethod       string
}

func probeCodexCLIAuthStatus(ctx context.Context, bin string) bool {
	if bin == "" {
		return false
	}
	cctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, bin, "login", "status")
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	out, err := cmd.CombinedOutput()
	if err != nil {
		return false
	}
	low := strings.ToLower(string(out))
	return strings.Contains(low, "logged in") && !strings.Contains(low, "not logged in")
}

func probeClaudeAuthStatus(ctx context.Context, bin string) claudeAuthProbe {
	if bin == "" {
		return claudeAuthProbe{}
	}
	cctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, bin, "auth", "status")
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	out, _ := cmd.CombinedOutput()
	s := string(out)
	if idx := strings.IndexByte(s, '{'); idx >= 0 {
		var st struct {
			LoggedIn         bool   `json:"loggedIn"`
			SubscriptionType string `json:"subscriptionType"`
			AuthMethod       string `json:"authMethod"`
		}
		if json.Unmarshal([]byte(s[idx:]), &st) == nil {
			return claudeAuthProbe{
				LoggedIn:         st.LoggedIn,
				SubscriptionType: strings.TrimSpace(st.SubscriptionType),
				AuthMethod:       strings.TrimSpace(st.AuthMethod),
			}
		}
	}
	// Fallback for headless Linux / slow cold start: inspect local OAuth credentials directly.
	if home, hErr := os.UserHomeDir(); hErr == nil && home != "" {
		if creds := readClaudeOAuthCredentials(ctx, home); creds.AccessToken != "" {
			return claudeAuthProbe{
				LoggedIn:         true,
				SubscriptionType: creds.SubscriptionType,
				AuthMethod:       "oauth",
			}
		}
	}
	return claudeAuthProbe{}
}

type claudeUsageResult struct {
	HasQuota     bool
	RemainingPct int
	ResetLabel   string
	PlanLabel    string
	Detail       string
	Windows      []proto.QuotaWindow
}

type claudeOAuthCreds struct {
	AccessToken      string
	SubscriptionType string
	RateLimitTier    string
	ExpiresAtMs      int64
}

func formatClaudePlanLabel(subType, rateLimitTier string) string {
	s := strings.ToLower(strings.TrimSpace(subType))
	tier := strings.ToLower(strings.TrimSpace(rateLimitTier))
	switch {
	case strings.Contains(tier, "20x"):
		return "Max 20x"
	case strings.Contains(tier, "5x"):
		return "Max 5x"
	case s == "max" || strings.Contains(s, "max"):
		return "Max"
	case s == "pro" || strings.Contains(s, "pro"):
		return "Pro"
	case s == "team" || strings.Contains(s, "team"):
		return "Team"
	case s == "enterprise" || strings.Contains(s, "enterprise"):
		return "Enterprise"
	case s != "":
		return strings.ToUpper(s[:1]) + s[1:]
	default:
		return ""
	}
}

func parseClaudeCredentialsJSON(raw []byte) claudeOAuthCreds {
	var wrapper struct {
		ClaudeAiOauth struct {
			AccessToken      string `json:"accessToken"`
			SubscriptionType string `json:"subscriptionType"`
			RateLimitTier    string `json:"rateLimitTier"`
			ExpiresAt        int64  `json:"expiresAt"`
		} `json:"claudeAiOauth"`
	}
	if json.Unmarshal(raw, &wrapper) != nil {
		return claudeOAuthCreds{}
	}
	return claudeOAuthCreds{
		AccessToken:      strings.TrimSpace(wrapper.ClaudeAiOauth.AccessToken),
		SubscriptionType: strings.TrimSpace(wrapper.ClaudeAiOauth.SubscriptionType),
		RateLimitTier:    strings.TrimSpace(wrapper.ClaudeAiOauth.RateLimitTier),
		ExpiresAtMs:      wrapper.ClaudeAiOauth.ExpiresAt,
	}
}

type claudeOAuthCacheEntry struct {
	key   string
	creds claudeOAuthCreds
	exp   time.Time
}

var (
	claudeOAuthCacheMu sync.Mutex
	claudeOAuthCache   claudeOAuthCacheEntry
)

func readClaudeOAuthCredentials(ctx context.Context, home string) claudeOAuthCreds {
	cfgDir := strings.TrimSpace(os.Getenv("CLAUDE_CONFIG_DIR"))
	var paths []string
	if cfgDir != "" {
		paths = append(paths,
			filepath.Join(cfgDir, ".credentials.json"),
			filepath.Join(cfgDir, "credentials.json"),
		)
	}
	paths = append(paths,
		filepath.Join(home, ".claude", ".credentials.json"),
		filepath.Join(home, ".claude", "credentials.json"),
	)
	for _, p := range paths {
		b, err := os.ReadFile(p)
		if err != nil || len(b) == 0 {
			continue
		}
		if creds := parseClaudeCredentialsJSON(b); creds.AccessToken != "" || creds.SubscriptionType != "" {
			return creds
		}
	}

	// Cache Keychain / secret-tool subprocess lookups for 60s to avoid repeated OS credential spawns.
	cacheKey := fmt.Sprintf("%s\x00%s\x00%d", home, cfgDir, currentSecretsRevision())
	now := time.Now()
	claudeOAuthCacheMu.Lock()
	if claudeOAuthCache.key == cacheKey && now.Before(claudeOAuthCache.exp) {
		cached := claudeOAuthCache.creds
		claudeOAuthCacheMu.Unlock()
		return cached
	}
	claudeOAuthCacheMu.Unlock()

	var found claudeOAuthCreds
	if runtime.GOOS == "darwin" {
		if secBin, err := exec.LookPath("security"); err == nil {
			kctx, cancel := context.WithTimeout(ctx, 1500*time.Millisecond)
			defer cancel()
			cmd := exec.CommandContext(kctx, secBin, "find-generic-password", "-s", "Claude Code-credentials", "-w")
			if out, kErr := cmd.Output(); kErr == nil && len(out) > 0 {
				if creds := parseClaudeCredentialsJSON(out); creds.AccessToken != "" || creds.SubscriptionType != "" {
					found = creds
				}
			}
		}
	} else if runtime.GOOS == "linux" {
		dbusAddr := strings.TrimSpace(os.Getenv("DBUS_SESSION_BUS_ADDRESS"))
		if dbusAddr != "" && dbusAddr != "/dev/null" {
			if stBin := FindBinary("secret-tool"); stBin != "" {
				kctx, cancel := context.WithTimeout(ctx, 1500*time.Millisecond)
				defer cancel()
				cmd := exec.CommandContext(kctx, stBin, "lookup", "service", "Claude Code-credentials")
				if out, kErr := cmd.Output(); kErr == nil && len(out) > 0 {
					if creds := parseClaudeCredentialsJSON(out); creds.AccessToken != "" || creds.SubscriptionType != "" {
						found = creds
					}
				}
			}
		}
	}

	claudeOAuthCacheMu.Lock()
	claudeOAuthCache = claudeOAuthCacheEntry{
		key:   cacheKey,
		creds: found,
		exp:   time.Now().Add(60 * time.Second),
	}
	claudeOAuthCacheMu.Unlock()
	return found
}

func parseClaudeResetTime(raw string) time.Time {
	s := strings.TrimSpace(raw)
	if s == "" {
		return time.Time{}
	}
	if t, err := time.Parse(time.RFC3339Nano, s); err == nil {
		return t
	}
	if t, err := time.Parse(time.RFC3339, s); err == nil {
		return t
	}
	return time.Time{}
}

func parseClaudeUsagePayload(raw []byte, now time.Time, fromCache bool) claudeUsageResult {
	type windowObj struct {
		Utilization *float64 `json:"utilization"`
		ResetsAt    string   `json:"resets_at"`
	}
	var payload struct {
		FiveHour        *windowObj `json:"five_hour"`
		SevenDay        *windowObj `json:"seven_day"`
		SevenDayOpus    *windowObj `json:"seven_day_opus"`
		SevenDaySonnet  *windowObj `json:"seven_day_sonnet"`
	}
	if json.Unmarshal(raw, &payload) != nil {
		return claudeUsageResult{}
	}
	var res claudeUsageResult
	calcWindow := func(w *windowObj) (int, time.Time, bool) {
		if w == nil || w.Utilization == nil {
			return 100, time.Time{}, false
		}
		resetAt := parseClaudeResetTime(w.ResetsAt)
		used := *w.Utilization
		if fromCache && !resetAt.IsZero() && !resetAt.After(now) {
			// Cached window already rolled over; treat as refreshed.
			used = 0
			resetAt = time.Time{}
		}
		return clampPercent(100.0 - used), resetAt, true
	}

	rem5h, reset5h, has5h := calcWindow(payload.FiveHour)
	if has5h {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "5h",
			Label:            "5 小时",
			ShortLabel:       "5h",
			RemainingPercent: rem5h,
			ResetLabel:       formatResetCountdown(reset5h, now),
		})
	}
	remWeek, resetWeek, hasWeek := calcWindow(payload.SevenDay)
	if hasWeek {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "weekly",
			Label:            "每周",
			ShortLabel:       "周",
			RemainingPercent: remWeek,
			ResetLabel:       formatResetCountdown(resetWeek, now),
		})
	}
	if remOpus, resetOpus, hasOpus := calcWindow(payload.SevenDayOpus); hasOpus {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "opus_weekly",
			Label:            "Opus 周",
			ShortLabel:       "Opus",
			RemainingPercent: remOpus,
			ResetLabel:       formatResetCountdown(resetOpus, now),
		})
	}
	if remSonnet, resetSonnet, hasSonnet := calcWindow(payload.SevenDaySonnet); hasSonnet {
		res.Windows = append(res.Windows, proto.QuotaWindow{
			ID:               "sonnet_weekly",
			Label:            "Sonnet 周",
			ShortLabel:       "Sonnet",
			RemainingPercent: remSonnet,
			ResetLabel:       formatResetCountdown(resetSonnet, now),
		})
	}
	if len(res.Windows) == 0 {
		return claudeUsageResult{}
	}
	res.HasQuota = true
	minPct := res.Windows[0].RemainingPercent
	for _, w := range res.Windows[1:] {
		if w.RemainingPercent < minPct {
			minPct = w.RemainingPercent
		}
	}
	res.RemainingPct = minPct
	switch {
	case has5h && hasWeek:
		res.ResetLabel = fmt.Sprintf("%s · 周余 %d%%", formatWindowSummaryPart("5h 余", rem5h, formatResetCountdown(reset5h, now)), remWeek)
	case has5h:
		res.ResetLabel = formatWindowSummaryPart("5h 余", rem5h, formatResetCountdown(reset5h, now))
	case hasWeek:
		res.ResetLabel = formatWindowSummaryPart("周余", remWeek, formatResetCountdown(resetWeek, now))
	default:
		res.ResetLabel = formatWindowSummaryPart(res.Windows[0].ShortLabel+" 余", res.Windows[0].RemainingPercent, res.Windows[0].ResetLabel)
	}
	if fromCache {
		res.Detail = "Claude CLI 缓存用量"
	} else {
		res.Detail = "Claude CLI 实时用量"
	}
	return res
}

func probeClaudeCachedUsage(home string, now time.Time) claudeUsageResult {
	b, err := os.ReadFile(filepath.Join(home, ".claude.json"))
	if err != nil || len(b) == 0 {
		return claudeUsageResult{}
	}
	var root struct {
		CachedUsageUtilization struct {
			FetchedAtMs int64           `json:"fetchedAtMs"`
			Utilization json.RawMessage `json:"utilization"`
		} `json:"cachedUsageUtilization"`
	}
	if json.Unmarshal(b, &root) != nil || len(root.CachedUsageUtilization.Utilization) == 0 {
		return claudeUsageResult{}
	}
	if root.CachedUsageUtilization.FetchedAtMs > 0 {
		age := now.Sub(time.UnixMilli(root.CachedUsageUtilization.FetchedAtMs))
		if age > 48*time.Hour {
			return claudeUsageResult{}
		}
	}
	return parseClaudeUsagePayload(root.CachedUsageUtilization.Utilization, now, true)
}

func probeClaudeUsage(ctx context.Context, home, version string) claudeUsageResult {
	creds := readClaudeOAuthCredentials(ctx, home)
	plan := formatClaudePlanLabel(creds.SubscriptionType, creds.RateLimitTier)
	now := time.Now()
	if creds.AccessToken != "" {
		uctx, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
		req, err := http.NewRequestWithContext(uctx, http.MethodGet, "https://api.anthropic.com/api/oauth/usage", nil)
		if err == nil {
			uaVer := strings.TrimSpace(version)
			if uaVer == "" || uaVer == "installed" {
				uaVer = "2.1.0"
			}
			req.Header.Set("Authorization", "Bearer "+creds.AccessToken)
			req.Header.Set("anthropic-beta", "oauth-2025-04-20")
			req.Header.Set("User-Agent", "claude-code/"+uaVer)
			req.Header.Set("Accept", "application/json")
			client := pooledHTTPClient(5*time.Second, "https://api.anthropic.com/api/oauth/usage")
			if resp, rErr := client.Do(req); rErr == nil {
				defer resp.Body.Close()
				if resp.StatusCode >= 200 && resp.StatusCode < 300 {
					body, _ := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
					if parsed := parseClaudeUsagePayload(body, now, false); parsed.HasQuota {
						parsed.PlanLabel = plan
						return parsed
					}
				}
			}
		}
	}
	if cached := probeClaudeCachedUsage(home, now); cached.HasQuota {
		cached.PlanLabel = plan
		return cached
	}
	return claudeUsageResult{PlanLabel: plan}
}

func probeDeepSeekBalance(ctx context.Context, apiKey string) (bool, string) {
	if strings.TrimSpace(apiKey) == "" {
		return false, ""
	}
	sec := getRuntimeSecret("DeepSeek")
	base := strings.TrimRight(strings.TrimSpace(sec.BaseURL), "/")
	if base == "" {
		base = "https://api.deepseek.com"
	}
	cctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	req, reqErr := http.NewRequestWithContext(cctx, http.MethodGet, base+"/user/balance", nil)
	if reqErr != nil {
		return false, ""
	}
	req.Header.Set("Authorization", "Bearer "+strings.TrimSpace(apiKey))
	resp, err := pooledHTTPClient(3*time.Second, base+"/user/balance").Do(req)
	if err != nil {
		return false, ""
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return false, ""
	}
	var payload struct {
		IsAvailable  bool `json:"is_available"`
		BalanceInfos []struct {
			Currency     string `json:"currency"`
			TotalBalance string `json:"total_balance"`
		} `json:"balance_infos"`
	}
	if json.NewDecoder(resp.Body).Decode(&payload) != nil {
		return false, ""
	}
	if len(payload.BalanceInfos) > 0 {
		bi := payload.BalanceInfos[0]
		sym := "¥"
		if strings.EqualFold(bi.Currency, "USD") {
			sym = "$"
		}
		return payload.IsAvailable, fmt.Sprintf("账户余额 %s%s", sym, bi.TotalBalance)
	}
	return payload.IsAvailable, "API 余额可用"
}

var (
	ocInputRe  = regexp.MustCompile(`(?m)Input\s+([0-9.,A-Za-z]+)`)
	ocOutputRe = regexp.MustCompile(`(?m)Output\s+([0-9.,A-Za-z]+)`)
)

func probeOpenCodeStats(ctx context.Context, bin string) string {
	if bin == "" {
		return ""
	}
	home, _ := os.UserHomeDir()
	dbPath := filepath.Join(home, ".local", "share", "opencode", "opencode.db")
	if !pathExists(dbPath) {
		return ""
	}
	cctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	cmd := exec.CommandContext(cctx, bin, "stats")
	cmd.Env = EnrichedEnv()
	cmd.Stdin = nil
	out, err := cmd.CombinedOutput()
	if err != nil {
		return ""
	}
	s := string(out)
	inM := ocInputRe.FindStringSubmatch(s)
	outM := ocOutputRe.FindStringSubmatch(s)
	if len(inM) > 1 || len(outM) > 1 {
		inVal := "0"
		outVal := "0"
		if len(inM) > 1 {
			inVal = inM[1]
		}
		if len(outM) > 1 {
			outVal = outM[1]
		}
		return fmt.Sprintf("OpenCode 免费按需 · 输入 %s / 输出 %s", inVal, outVal)
	}
	return ""
}

func agyContextWindowForSlug(slug string) int {
	ls := strings.ToLower(strings.TrimSpace(slug))
	if strings.Contains(ls, "gpt-oss") {
		return 128_000
	}
	return 1_000_000
}

type anthropicAPIModel struct {
	ID                       string
	DisplayName              string
	MaxInputTokens           int
	MaxOutputTokens          int
	SupportedEfforts         []string
	ThinkingEnabledSupported bool
}

type claudeCLIModelEntry struct {
	Value                 string   `json:"value"`
	ResolvedModel         string   `json:"resolvedModel"`
	DisplayName           string   `json:"displayName"`
	Description           string   `json:"description"`
	Overflow              bool     `json:"overflow"`
	SupportsEffort        bool     `json:"supportsEffort"`
	SupportedEffortLevels []string `json:"supportedEffortLevels"`
	SupportsFastMode      bool     `json:"supportsFastMode"`
	SupportsThinkingOff   bool     `json:"supportsThinkingOff"`
}

func hasAnyDigit(s string) bool {
	for _, ch := range s {
		if ch >= '0' && ch <= '9' {
			return true
		}
	}
	return false
}

func normalizeClaudeDisplayName(displayName, resolvedModel string) string {
	name := strings.TrimSpace(displayName)
	slugName := formatClaudeSlugDisplayName(resolvedModel)
	if name == "" || strings.HasPrefix(strings.ToLower(name), "default") || (!hasAnyDigit(name) && hasAnyDigit(slugName)) {
		name = slugName
	}
	if name != "" && !strings.HasPrefix(strings.ToLower(name), "claude") {
		name = "Claude " + name
	}
	return name
}

func formatClaudeSlugDisplayName(slug string) string {
	s := strings.TrimSpace(slug)
	if idx := strings.IndexByte(s, '['); idx > 0 {
		s = s[:idx]
	}
	parts := strings.Split(s, "-")
	var out []string
	for i, p := range parts {
		if p == "" {
			continue
		}
		// Drop trailing 8-digit date suffix (e.g. 20251001)
		if i == len(parts)-1 && len(p) == 8 {
			allDigits := true
			for _, ch := range p {
				if ch < '0' || ch > '9' {
					allDigits = false
					break
				}
			}
			if allDigits {
				continue
			}
		}
		if len(p) > 0 && p[0] >= 'a' && p[0] <= 'z' {
			out = append(out, strings.ToUpper(p[:1])+p[1:])
		} else {
			out = append(out, p)
		}
	}
	// Join adjacent numeric version segments with '.' (e.g. ["Claude", "Opus", "5", "5"] -> "Claude Opus 5.5")
	var merged []string
	for i := 0; i < len(out); i++ {
		if i+1 < len(out) && isAllDigitsStr(out[i]) && isAllDigitsStr(out[i+1]) {
			merged = append(merged, out[i]+"."+out[i+1])
			i++
		} else {
			merged = append(merged, out[i])
		}
	}
	return strings.Join(merged, " ")
}

func isAllDigitsStr(s string) bool {
	if s == "" {
		return false
	}
	for _, ch := range s {
		if ch < '0' || ch > '9' {
			return false
		}
	}
	return true
}

func stripClaudeBracketSuffix(slug string) string {
	s := strings.TrimSpace(slug)
	if idx := strings.IndexByte(s, '['); idx > 0 {
		return strings.TrimSpace(s[:idx])
	}
	return s
}

func parseAnthropicModelsResponse(raw []byte) []anthropicAPIModel {
	if len(raw) == 0 {
		return nil
	}
	var payload struct {
		Data []struct {
			ID             string `json:"id"`
			DisplayName    string `json:"display_name"`
			MaxInputTokens int    `json:"max_input_tokens"`
			MaxTokens      int    `json:"max_tokens"`
			Capabilities   *struct {
				Effort *struct {
					Supported bool `json:"supported"`
					Low       *struct {
						Supported bool `json:"supported"`
					} `json:"low"`
					Medium *struct {
						Supported bool `json:"supported"`
					} `json:"medium"`
					High *struct {
						Supported bool `json:"supported"`
					} `json:"high"`
					XHigh *struct {
						Supported bool `json:"supported"`
					} `json:"xhigh"`
					Max *struct {
						Supported bool `json:"supported"`
					} `json:"max"`
				} `json:"effort"`
				Thinking *struct {
					Types *struct {
						Enabled *struct {
							Supported bool `json:"supported"`
						} `json:"enabled"`
					} `json:"types"`
				} `json:"thinking"`
			} `json:"capabilities"`
		} `json:"data"`
	}
	if json.Unmarshal(raw, &payload) != nil || len(payload.Data) == 0 {
		return nil
	}
	out := make([]anthropicAPIModel, 0, len(payload.Data))
	for _, item := range payload.Data {
		id := strings.TrimSpace(item.ID)
		if id == "" {
			continue
		}
		efforts := make([]string, 0)
		thinkingEnabled := false
		if item.Capabilities != nil {
			if item.Capabilities.Effort != nil && item.Capabilities.Effort.Supported {
				if item.Capabilities.Effort.Low != nil && item.Capabilities.Effort.Low.Supported {
					efforts = append(efforts, "LOW")
				}
				if item.Capabilities.Effort.Medium != nil && item.Capabilities.Effort.Medium.Supported {
					efforts = append(efforts, "MEDIUM")
				}
				if item.Capabilities.Effort.High != nil && item.Capabilities.Effort.High.Supported {
					efforts = append(efforts, "HIGH")
				}
				if item.Capabilities.Effort.XHigh != nil && item.Capabilities.Effort.XHigh.Supported {
					efforts = append(efforts, "XHIGH")
				}
				if item.Capabilities.Effort.Max != nil && item.Capabilities.Effort.Max.Supported {
					efforts = append(efforts, "MAX")
				}
			}
			if item.Capabilities.Thinking != nil && item.Capabilities.Thinking.Types != nil && item.Capabilities.Thinking.Types.Enabled != nil {
				thinkingEnabled = item.Capabilities.Thinking.Types.Enabled.Supported
			}
		}
		out = append(out, anthropicAPIModel{
			ID:                       id,
			DisplayName:              strings.TrimSpace(item.DisplayName),
			MaxInputTokens:           item.MaxInputTokens,
			MaxOutputTokens:          item.MaxTokens,
			SupportedEfforts:         efforts,
			ThinkingEnabledSupported: thinkingEnabled,
		})
	}
	return out
}

func probeAnthropicModelsAPI(ctx context.Context, home, apiKey, baseURL string) []anthropicAPIModel {
	base := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if base == "" {
		base = "https://api.anthropic.com"
	}
	endpoint := base + "/v1/models?limit=100"
	if strings.HasSuffix(base, "/v1") {
		endpoint = base + "/models?limit=100"
	}

	key := strings.TrimSpace(apiKey)
	var oauthToken string
	if key == "" && home != "" {
		creds := readClaudeOAuthCredentials(ctx, home)
		oauthToken = strings.TrimSpace(creds.AccessToken)
	}
	if key == "" && oauthToken == "" {
		return nil
	}

	cctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil
	}
	req.Header.Set("anthropic-version", "2023-06-01")
	req.Header.Set("Accept", "application/json")
	if key != "" {
		req.Header.Set("x-api-key", key)
	} else {
		req.Header.Set("Authorization", "Bearer "+oauthToken)
		req.Header.Set("anthropic-beta", "oauth-2025-04-20")
	}

	client := pooledHTTPClient(5*time.Second, endpoint)
	resp, err := client.Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil
	}
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 512*1024))
	return parseAnthropicModelsResponse(body)
}

func fallbackClaudeContextWindow(slug string) int {
	ls := strings.ToLower(strings.TrimSpace(slug))
	if strings.Contains(ls, "[1m]") {
		return 1_000_000
	}
	if strings.Contains(ls, "-5") || strings.Contains(ls, "fable") || strings.Contains(ls, "4-7") || strings.Contains(ls, "4.7") || strings.Contains(ls, "4-8") || strings.Contains(ls, "4.8") {
		return 1_000_000
	}
	return 200_000
}

func mergeClaudeLiveModels(
	cliModels []claudeCLIModelEntry,
	cliCtxBySlug map[string]int,
	apiModels []anthropicAPIModel,
	defaultSlug string,
	authenticated bool,
) []proto.ModelOption {
	apiByID := make(map[string]anthropicAPIModel, len(apiModels))
	for _, am := range apiModels {
		apiByID[strings.ToLower(am.ID)] = am
	}

	lookupAPI := func(slug string) (anthropicAPIModel, bool) {
		base := strings.ToLower(stripClaudeBracketSuffix(slug))
		if am, ok := apiByID[base]; ok {
			return am, true
		}
		for k, am := range apiByID {
			if strings.HasPrefix(k, base+"-") || strings.HasPrefix(base, k+"-") {
				return am, true
			}
		}
		return anthropicAPIModel{}, false
	}

	tagFor := func(base string) string {
		if !authenticated {
			return "需先登录或配置 API Key"
		}
		return base
	}

	var out []proto.ModelOption
	seen := map[string]bool{}

	if len(cliModels) > 0 {
		if defaultSlug == "" {
			for _, cm := range cliModels {
				if strings.EqualFold(strings.TrimSpace(cm.Value), "default") {
					defaultSlug = strings.TrimSpace(cm.ResolvedModel)
					break
				}
			}
		}
		for _, cm := range cliModels {
			val := strings.TrimSpace(cm.Value)
			if strings.EqualFold(val, "default") {
				continue
			}
			slug := strings.TrimSpace(cm.ResolvedModel)
			if slug == "" {
				slug = val
			}
			if strings.Contains(strings.ToLower(val), "[1m]") && !strings.Contains(strings.ToLower(slug), "[1m]") {
				slug = val
			}
			key := strings.ToLower(stripClaudeBracketSuffix(slug))
			if key == "" || seen[key] {
				continue
			}
			seen[key] = true

			am, hasAPI := lookupAPI(slug)
			name := normalizeClaudeDisplayName(cm.DisplayName, slug)
			if hasAPI && am.DisplayName != "" {
				name = am.DisplayName
			}

			efforts := make([]string, 0, len(cm.SupportedEffortLevels))
			if len(cm.SupportedEffortLevels) > 0 {
				efforts = sortReasoningEfforts(cm.SupportedEffortLevels)
			} else if cm.SupportsEffort && hasAPI && len(am.SupportedEfforts) > 0 {
				efforts = sortReasoningEfforts(am.SupportedEfforts)
			}

			defEff := "NONE"
			if len(efforts) > 0 {
				defEff = "HIGH"
				hasHigh := false
				for _, e := range efforts {
					if e == "HIGH" {
						hasHigh = true
						break
					}
				}
				if !hasHigh {
					defEff = efforts[len(efforts)-1]
				}
			}

			ctxWin := 0
			if c := cliCtxBySlug[strings.ToLower(slug)]; c > 0 {
				ctxWin = c
			} else if c := cliCtxBySlug[key]; c > 0 {
				ctxWin = c
			} else if strings.Contains(strings.ToLower(val), "[1m]") {
				ctxWin = 1_000_000
			} else if hasAPI && am.MaxInputTokens > 0 {
				ctxWin = am.MaxInputTokens
			} else {
				ctxWin = fallbackClaudeContextWindow(slug)
			}

			isDef := defaultSlug != "" && strings.EqualFold(stripClaudeBracketSuffix(defaultSlug), key)
			baseTag := "主力推荐"
			switch {
			case isDef:
				baseTag = "默认主力"
			case cm.SupportsFastMode:
				baseTag = "支持极速"
			case cm.Overflow:
				baseTag = "历史版本"
			}
			var fastHint *string
			if cm.SupportsFastMode {
				fastHint = strPtr("Claude 极速输出通道")
			}

			opt := SanitizeModelOption(proto.ModelOption{
				Provider:            "Claude",
				Slug:                slug,
				Name:                name,
				Tag:                 tagFor(baseTag),
				ContextWindowTokens: ctxWin,
				SupportedEfforts:    efforts,
				DefaultEffort:       defEff,
				SupportsFastMode:    cm.SupportsFastMode,
				FastModeHint:        fastHint,
			})
			if isDef {
				out = append([]proto.ModelOption{opt}, out...)
			} else {
				out = append(out, opt)
			}
		}
		return out
	}

	// API-key-only or CLI-unavailable path: build dynamically from Anthropic /v1/models
	for i, am := range apiModels {
		key := strings.ToLower(am.ID)
		if key == "" || seen[key] {
			continue
		}
		seen[key] = true
		name := normalizeClaudeDisplayName(am.DisplayName, am.ID)
		efforts := make([]string, 0, len(am.SupportedEfforts))
		if len(am.SupportedEfforts) > 0 {
			efforts = sortReasoningEfforts(am.SupportedEfforts)
		}
		defEff := "NONE"
		if len(efforts) > 0 {
			defEff = "HIGH"
			hasHigh := false
			for _, e := range efforts {
				if e == "HIGH" {
					hasHigh = true
					break
				}
			}
			if !hasHigh {
				defEff = efforts[len(efforts)-1]
			}
		}
		ctxWin := am.MaxInputTokens
		if ctxWin <= 0 {
			ctxWin = fallbackClaudeContextWindow(am.ID)
		}
		baseTag := "Anthropic API"
		if i == 0 {
			baseTag = "默认主力"
		}
		out = append(out, SanitizeModelOption(proto.ModelOption{
			Provider:            "Claude",
			Slug:                am.ID,
			Name:                name,
			Tag:                 tagFor(baseTag),
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
		}))
	}
	return out
}

// probeClaudeLiveModels queries BOTH the live `claude` CLI control protocol (`initialize` + selective
// `set_model`/`get_context_usage`) and Anthropic's `/v1/models` endpoint concurrently so the model count,
// effort tiers, Fast lane support, and exact context windows (1M vs 200K) always match the real backend.
func probeClaudeLiveModels(ctx context.Context, claudeBin, home, apiKey, baseURL string, authenticated bool) []proto.ModelOption {
	apiCh := make(chan []anthropicAPIModel, 1)
	go func() {
		apiCh <- probeAnthropicModelsAPI(ctx, home, apiKey, baseURL)
	}()

	var cliModels []claudeCLIModelEntry
	cliCtxBySlug := map[string]int{}
	defaultSlug := ""

	if claudeBin != "" {
		pctx, cancel := context.WithTimeout(ctx, 12*time.Second)
		cmd, stdin, stdout, stopWatch, err := startProcessGroupCmdWithStdin(pctx, claudeBin, []string{
			"--print",
			"--verbose",
			"--input-format", "stream-json",
			"--output-format", "stream-json",
			"--permission-mode", "default",
			"--strict-mcp-config",
			"--mcp-config", `{"mcpServers":{}}`,
			"--disable-slash-commands",
		})
		if err == nil {
			linesCh := make(chan []byte, 64)
			go func() {
				defer close(linesCh)
				sc := bufio.NewScanner(stdout)
				sc.Buffer(make([]byte, 64*1024), 4*1024*1024)
				for sc.Scan() {
					cp := append([]byte(nil), sc.Bytes()...)
					select {
					case linesCh <- cp:
					case <-pctx.Done():
						return
					}
				}
			}()

			sendCtrl := func(reqID string, payload map[string]any, wait time.Duration) (json.RawMessage, bool) {
				reqBytes, mErr := json.Marshal(map[string]any{
					"type":       "control_request",
					"request_id": reqID,
					"request":    payload,
				})
				if mErr != nil {
					return nil, false
				}
				if _, wErr := io.WriteString(stdin, string(reqBytes)+"\n"); wErr != nil {
					return nil, false
				}
				timer := time.NewTimer(wait)
				defer timer.Stop()
				for {
					select {
					case <-pctx.Done():
						return nil, false
					case <-timer.C:
						return nil, false
					case raw, ok := <-linesCh:
						if !ok {
							return nil, false
						}
						var env struct {
							Type     string `json:"type"`
							Response struct {
								Subtype   string          `json:"subtype"`
								RequestID string          `json:"request_id"`
								Response  json.RawMessage `json:"response"`
							} `json:"response"`
						}
						if json.Unmarshal(raw, &env) != nil || env.Type != "control_response" || env.Response.RequestID != reqID {
							continue
						}
						if env.Response.Subtype != "success" {
							return nil, false
						}
						return env.Response.Response, true
					}
				}
			}

			if initRaw, okInit := sendCtrl("milo_init", map[string]any{"subtype": "initialize"}, 6*time.Second); okInit {
				var initResp struct {
					Models []claudeCLIModelEntry `json:"models"`
				}
				if json.Unmarshal(initRaw, &initResp) == nil && len(initResp.Models) > 0 {
					cliModels = initResp.Models
					for _, cm := range cliModels {
						if strings.EqualFold(strings.TrimSpace(cm.Value), "default") {
							defaultSlug = strings.TrimSpace(cm.ResolvedModel)
							break
						}
					}
				}
			}

			// Wait briefly for parallel Anthropic /v1/models response before deciding which models need live CLI context verification.
			var apiModels []anthropicAPIModel
			select {
			case apiModels = <-apiCh:
			case <-time.After(3500 * time.Millisecond):
			case <-pctx.Done():
			}

			apiByID := map[string]anthropicAPIModel{}
			for _, am := range apiModels {
				apiByID[strings.ToLower(am.ID)] = am
			}

			// Selectively verify exact CLI rawMaxTokens ONLY for models whose context window is ambiguous
			// (e.g. legacy 4.6 models where API reports 1M beta ceiling while Pro CLI sessions default to 200K,
			// or primary models when api.anthropic.com was unreachable). Bounded to max 4 probes to keep refresh fast.
			if len(cliModels) > 0 && pctx.Err() == nil {
				probed := 0
				for idx, cm := range cliModels {
					if probed >= 4 || pctx.Err() != nil {
						break
					}
					val := strings.TrimSpace(cm.Value)
					if val == "" || strings.EqualFold(val, "default") || strings.Contains(strings.ToLower(val), "[1m]") {
						continue
					}
					slug := strings.TrimSpace(cm.ResolvedModel)
					if slug == "" {
						slug = val
					}
					key := strings.ToLower(stripClaudeBracketSuffix(slug))
					am, hasAPI := apiByID[key]
					needsVerify := false
					if hasAPI {
						// Legacy opt-in 1M models (e.g. Opus 4.6 / Sonnet 4.6) expose thinking.types.enabled=true
						// and max_input_tokens=1M in API while Pro CLI defaults to 200K.
						if am.MaxInputTokens >= 1_000_000 && am.ThinkingEnabledSupported {
							needsVerify = true
						}
					} else if !cm.Overflow {
						// No API metadata (custom proxy / Bedrock / offline): verify primary CLI models live.
						needsVerify = true
					}
					if !needsVerify {
						continue
					}
					probed++
					if _, okSet := sendCtrl(fmt.Sprintf("milo_sm_%d", idx), map[string]any{"subtype": "set_model", "model": val}, 2500*time.Millisecond); !okSet {
						continue
					}
					if cuRaw, okCU := sendCtrl(fmt.Sprintf("milo_cu_%d", idx), map[string]any{"subtype": "get_context_usage"}, 2500*time.Millisecond); okCU {
						var cu struct {
							RawMaxTokens int `json:"rawMaxTokens"`
							MaxTokens    int `json:"maxTokens"`
						}
						if json.Unmarshal(cuRaw, &cu) == nil {
							toks := cu.RawMaxTokens
							if toks <= 0 {
								toks = cu.MaxTokens
							}
							if toks > 0 {
								cliCtxBySlug[key] = toks
								cliCtxBySlug[strings.ToLower(slug)] = toks
							}
						}
					}
				}
			}

			stopWatch()
			_ = stdin.Close()
			terminateProcessGroup(cmd.Process)
			_ = cmd.Wait()
			cancel()
			return mergeClaudeLiveModels(cliModels, cliCtxBySlug, apiModels, defaultSlug, authenticated)
		}
		cancel()
	}

	var apiModels []anthropicAPIModel
	select {
	case apiModels = <-apiCh:
	case <-ctx.Done():
	}
	return mergeClaudeLiveModels(nil, nil, apiModels, "", authenticated)
}

func probeOpenAIModelsAPI(ctx context.Context, apiKey, baseURL string) []proto.ModelOption {
	key := strings.TrimSpace(apiKey)
	if key == "" {
		return nil
	}
	base := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if base == "" {
		base = "https://api.openai.com/v1"
	}
	endpoint := base + "/models"
	cctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil
	}
	req.Header.Set("Authorization", "Bearer "+key)
	resp, err := pooledHTTPClient(4*time.Second, endpoint).Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil
	}
	var payload struct {
		Data []struct {
			ID            string `json:"id"`
			ContextLength int    `json:"context_length"`
			MaxInput      int    `json:"max_input_tokens"`
		} `json:"data"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 512*1024)).Decode(&payload) != nil {
		return nil
	}
	var out []proto.ModelOption
	seen := map[string]bool{}
	for _, m := range payload.Data {
		id := strings.TrimSpace(m.ID)
		low := strings.ToLower(id)
		if id == "" || seen[low] {
			continue
		}
		// Keep chat/reasoning families (gpt-4/5/6, o1/o3/o4, codex) and skip embeddings/tts/whisper/dall-e/realtime/audio/moderation/transcribe
		if !(strings.HasPrefix(low, "gpt-4") || strings.HasPrefix(low, "gpt-5") || strings.HasPrefix(low, "gpt-6") || strings.HasPrefix(low, "o1") || strings.HasPrefix(low, "o3") || strings.HasPrefix(low, "o4") || strings.Contains(low, "codex")) {
			continue
		}
		if strings.Contains(low, "audio") || strings.Contains(low, "realtime") || strings.Contains(low, "transcribe") || strings.Contains(low, "tts") || strings.Contains(low, "search") || strings.Contains(low, "image") || strings.Contains(low, "instruct") {
			continue
		}
		seen[low] = true
		ctxWin := m.ContextLength
		if ctxWin <= 0 {
			ctxWin = m.MaxInput
		}
		if ctxWin <= 0 {
			switch {
			case strings.HasPrefix(low, "gpt-4.1"):
				ctxWin = 1_047_576
			case strings.HasPrefix(low, "gpt-5") || strings.HasPrefix(low, "gpt-6"):
				ctxWin = 400_000
			case strings.HasPrefix(low, "o3") || strings.HasPrefix(low, "o4"):
				ctxWin = 200_000
			default:
				ctxWin = 128_000
			}
		}
		efforts, defEff := FallbackSupportedEffortsForModel("ChatGPT", id, id)
		out = append(out, SanitizeModelOption(proto.ModelOption{
			Provider:            "ChatGPT",
			Slug:                id,
			Name:                id,
			Tag:                 "OpenAI API",
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
		}))
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].Slug > out[j].Slug })
	if len(out) > 24 {
		out = out[:24]
	}
	return out
}

func probeGeminiModelsAPI(ctx context.Context, apiKey, baseURL string) []proto.ModelOption {
	key := strings.TrimSpace(apiKey)
	if key == "" {
		return nil
	}
	base := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if base == "" {
		base = "https://generativelanguage.googleapis.com"
	}
	endpoint := base + "/v1beta/models?pageSize=100"
	cctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil
	}
	req.Header.Set("x-goog-api-key", key)
	resp, err := pooledHTTPClient(4*time.Second, endpoint).Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil
	}
	var payload struct {
		Models []struct {
			Name                       string   `json:"name"`
			DisplayName                string   `json:"displayName"`
			InputTokenLimit            int      `json:"inputTokenLimit"`
			SupportedGenerationMethods []string `json:"supportedGenerationMethods"`
			Thinking                   bool     `json:"thinking"`
		} `json:"models"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 512*1024)).Decode(&payload) != nil {
		return nil
	}
	var out []proto.ModelOption
	seen := map[string]bool{}
	for _, m := range payload.Models {
		canGen := false
		for _, meth := range m.SupportedGenerationMethods {
			if meth == "generateContent" {
				canGen = true
				break
			}
		}
		if !canGen {
			continue
		}
		slug := strings.TrimPrefix(strings.TrimSpace(m.Name), "models/")
		low := strings.ToLower(slug)
		if !strings.HasPrefix(low, "gemini-") || strings.Contains(low, "embedding") || strings.Contains(low, "tts") || strings.Contains(low, "image") || strings.Contains(low, "live") {
			continue
		}
		if seen[low] {
			continue
		}
		seen[low] = true
		name := strings.TrimSpace(m.DisplayName)
		if name == "" {
			name = slug
		}
		ctxWin := m.InputTokenLimit
		if ctxWin <= 0 {
			ctxWin = 1_000_000
		}
		efforts := make([]string, 0)
		defEff := "NONE"
		if m.Thinking || strings.Contains(low, "2.5") || strings.Contains(low, "3.") || strings.Contains(low, "4") {
			efforts, defEff = FallbackSupportedEffortsForModel("Antigravity", slug, name)
		}
		out = append(out, SanitizeModelOption(proto.ModelOption{
			Provider:            "Antigravity",
			Slug:                slug,
			Name:                name,
			Tag:                 "Gemini API",
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
		}))
	}
	if len(out) > 24 {
		out = out[:24]
	}
	return out
}

func probeDeepSeekModelsAPI(ctx context.Context, apiKey, baseURL string) []proto.ModelOption {
	key := strings.TrimSpace(apiKey)
	if key == "" {
		return nil
	}
	base := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if base == "" {
		base = "https://api.deepseek.com"
	}
	endpoint := base + "/models"
	cctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil
	}
	req.Header.Set("Authorization", "Bearer "+key)
	resp, err := pooledHTTPClient(3*time.Second, endpoint).Do(req)
	if err != nil {
		return nil
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil
	}
	var payload struct {
		Data []struct {
			ID            string `json:"id"`
			ContextLength int    `json:"context_length"`
		} `json:"data"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 128*1024)).Decode(&payload) != nil || len(payload.Data) == 0 {
		return nil
	}
	var out []proto.ModelOption
	seen := map[string]bool{}
	for _, m := range payload.Data {
		id := strings.TrimSpace(m.ID)
		if id == "" || seen[strings.ToLower(id)] {
			continue
		}
		seen[strings.ToLower(id)] = true
		ctxWin := m.ContextLength
		if ctxWin <= 0 {
			ctxWin = 128_000
		}
		name := id
		if strings.EqualFold(id, "deepseek-reasoner") {
			name = "DeepSeek Reasoner"
		} else if strings.EqualFold(id, "deepseek-chat") {
			name = "DeepSeek Chat"
		}
		efforts, defEff := FallbackSupportedEffortsForModel("DeepSeek", id, name)
		out = append(out, SanitizeModelOption(proto.ModelOption{
			Provider:            "DeepSeek",
			Slug:                id,
			Name:                name,
			Tag:                 "官方 API",
			ContextWindowTokens: ctxWin,
			SupportedEfforts:    efforts,
			DefaultEffort:       defEff,
		}))
	}
	return out
}

func probeCustomOpenAIModels(ctx context.Context, apiKey, baseURL string) ([]proto.ModelOption, map[string]int) {
	base := strings.TrimRight(strings.TrimSpace(baseURL), "/")
	if base == "" {
		return nil, nil
	}
	endpoint := base + "/models"
	if !strings.HasSuffix(base, "/v1") && !strings.Contains(base, "/v1/") {
		endpoint = base + "/v1/models"
	}
	cctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(cctx, http.MethodGet, endpoint, nil)
	if err != nil {
		return nil, nil
	}
	if key := strings.TrimSpace(apiKey); key != "" {
		req.Header.Set("Authorization", "Bearer "+key)
	}
	client := pooledHTTPClient(2*time.Second, endpoint)
	resp, err := client.Do(req)
	if err != nil {
		return nil, nil
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, nil
	}
	var payload struct {
		Data []struct {
			ID            string `json:"id"`
			ContextLength int    `json:"context_length"`
			MaxModelLen   int    `json:"max_model_len"`
			MaxInput      int    `json:"max_input_tokens"`
		} `json:"data"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 256*1024)).Decode(&payload) != nil || len(payload.Data) == 0 {
		return nil, nil
	}
	ctxByID := make(map[string]int, len(payload.Data))
	var out []proto.ModelOption
	seen := map[string]bool{}
	for _, m := range payload.Data {
		id := strings.TrimSpace(m.ID)
		if id == "" || seen[strings.ToLower(id)] {
			continue
		}
		seen[strings.ToLower(id)] = true
		ctxWin := m.ContextLength
		if ctxWin <= 0 {
			ctxWin = m.MaxModelLen
		}
		if ctxWin <= 0 {
			ctxWin = m.MaxInput
		}
		if ctxWin > 0 {
			ctxByID[strings.ToLower(id)] = ctxWin
		}
		effCtx := ctxWin
		if effCtx <= 0 {
			effCtx = 128_000
		}
		out = append(out, proto.ModelOption{
			Provider:            "Custom",
			Slug:                id,
			Name:                id,
			Tag:                 "自定义端点",
			ContextWindowTokens: effCtx,
			SupportedEfforts:    make([]string, 0),
			DefaultEffort:       "NONE",
		})
	}
	if len(out) > 32 {
		out = out[:32]
	}
	return out, ctxByID
}
