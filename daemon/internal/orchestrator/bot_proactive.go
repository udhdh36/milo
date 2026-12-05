package orchestrator

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

const (
	proactiveModeOff           = "OFF"
	proactiveModeImportantOnly = "IMPORTANT_ONLY"
	proactiveModeSmart         = "SMART"

	proactiveBucketCeoRadar    = "ceo_radar"
	proactiveBucketMemoryEcho  = "memory_echo"
	proactiveBucketSerendipity = "serendipity"
	proactiveBucketDelight     = "delight"

	defaultProactiveDailyLimit     = 2
	defaultProactiveQuietHours     = "22:30-08:30"
	defaultProactiveMinGapHours    = 4
	defaultProactiveIdleAfterChat  = 90
	maxProactiveHistoryEntries     = 120
	proactiveTopicCooldownDuration = 7 * 24 * time.Hour
	proactiveDelightCooldown       = 7 * 24 * time.Hour
	proactiveIgnoreGraceWindow     = 6 * time.Hour
	proactiveBackoffSlowThreshold  = 3
	proactiveBackoffPauseThreshold = 4
	proactiveHeartbeatIntervalMins = 15
	proactiveAutoCheckDebounce     = 12 * time.Minute
	proactiveScoutRetryBaseWindow  = 25 * time.Minute
)

var (
	proactiveURLRe       = regexp.MustCompile(`https?://[^\s\)\]"'<>]+`)
	proactiveCodeFenceRe = regexp.MustCompile("(?s)```(?:json)?\\s*(\\{.*?\\})\\s*```")
)

// ProactiveConfig models ~/.milo/bots/<botId>/PROACTIVE.md (Muse-inspired standing preference file).
type ProactiveConfig struct {
	Mode             string   `json:"mode"`                       // OFF | IMPORTANT_ONLY | SMART
	DailyLimit       int      `json:"dailyLimit"`                 // 1..12 (default 2)
	ScoutProvider    string   `json:"scoutProvider,omitempty"`    // "" = Auto Fast
	ScoutModel       string   `json:"scoutModel,omitempty"`       // "" = Auto Fast
	ScoutEffort      string   `json:"scoutEffort,omitempty"`      // "" = default (LOW)
	ScoutPermission  string   `json:"scoutPermission,omitempty"`  // READ_ONLY | APPROVAL | AUTO_EDIT | FULL_ACCESS
	ScoutFastMode    bool     `json:"scoutFastMode,omitempty"`
	QuietHours       string   `json:"quietHours"`                 // "HH:MM-HH:MM" or "OFF"
	MinGapHours      int      `json:"minGapHours"`                // 0 = auto from dailyLimit, 1..24 explicit
	IdleAfterChatMin int      `json:"idleAfterChatMin"`           // 0..720 (default auto from dailyLimit)
	Sources          []string `json:"sources"`                    // team_intel, memory, workspace, web, macos_calendar
	Focus            string   `json:"focus,omitempty"`            // Concise user-facing topics/focus synced to UI
	NotesMarkdown    string   `json:"notesMarkdown"`              // Natural-language likes/dislikes/tone rules
}

// ProactiveHistoryEntry records every proactive message sent for cooldown, rotation, budget & feedback tracking.
type ProactiveHistoryEntry struct {
	ID              string   `json:"id"`
	BubbleID        string   `json:"bubbleId"`
	BotID           string   `json:"botId"`
	ConvID          string   `json:"convId"`
	Kind            string   `json:"kind"` // ceo_radar | memory_echo | serendipity | delight
	TopicKey        string   `json:"topicKey"`
	Summary         string   `json:"summary"`
	UsefulnessScore int      `json:"usefulnessScore"`
	FunScore        int      `json:"funScore"`
	Evidence        []string `json:"evidence,omitempty"`
	CreatedAtMs     int64    `json:"createdAtMs"`
	Feedback        string   `json:"feedback,omitempty"` // "" | "replied" | "positive" | "negative"
	FeedbackAtMs    int64    `json:"feedbackAtMs,omitempty"`
}

// ProactiveState tracks runtime gating & last evaluation status in ~/.milo/bots/<botId>/proactive_state.json.
type ProactiveState struct {
	LastCheckAtMs      int64  `json:"lastCheckAtMs,omitempty"`
	LastAutoCheckAtMs  int64  `json:"lastAutoCheckAtMs,omitempty"`
	LastScoutRunAtMs   int64  `json:"lastScoutRunAtMs,omitempty"`
	LastSentAtMs       int64  `json:"lastSentAtMs,omitempty"`
	LastStatus         string `json:"lastStatus,omitempty"`
	ConsecutiveIgnored int    `json:"consecutiveIgnored,omitempty"`
	PausedByBackoff    bool   `json:"pausedByBackoff,omitempty"`
	BackoffResetAtMs   int64  `json:"backoffResetAtMs,omitempty"`
}

// ProactiveConfigView is the full payload returned by bot.proactive.get and proactive_config_get.
type ProactiveConfigView struct {
	BotID               string                  `json:"botId"`
	Config              ProactiveConfig         `json:"config"`
	TodaySent           int                     `json:"todaySent"`
	ConsecutiveIgnored  int                     `json:"consecutiveIgnored"`
	PausedByBackoff     bool                    `json:"pausedByBackoff"`
	LastStatus          string                  `json:"lastStatus"`
	LastSentAtMs        int64                   `json:"lastSentAtMs,omitempty"`
	LastCheckAtMs       int64                   `json:"lastCheckAtMs,omitempty"`
	EffectiveScoutModel string                  `json:"effectiveScoutModel"`
	RecentHistory       []ProactiveHistoryEntry `json:"recentHistory,omitempty"`
}

// ProactiveScoutProposal is the strict structured output from Stage 1 read-only Scout evaluation.
type ProactiveScoutProposal struct {
	ShouldSend      bool     `json:"should_send"`
	Bucket          string   `json:"bucket"` // ceo_radar | memory_echo | serendipity | delight
	TopicKey        string   `json:"topic_key"`
	UsefulnessScore int      `json:"usefulness_score"`
	FunScore        int      `json:"fun_score"`
	Evidence        []string `json:"evidence,omitempty"`
	Angle           string   `json:"angle"`
	Reason          string   `json:"reason,omitempty"`
}

// ProactiveTriggerResult reports the outcome of a single proactive pulse run.
type ProactiveTriggerResult struct {
	Sent        bool   `json:"sent"`
	Kind        string `json:"kind,omitempty"`
	BubbleID    string `json:"bubbleId,omitempty"`
	TopicKey    string `json:"topicKey,omitempty"`
	Status      string `json:"status"`
	ScoutModel  string `json:"scoutModel,omitempty"`
	WriterModel string `json:"writerModel,omitempty"`
}

// ProactiveUpdatePatch allows partial updates via RPC or Bot tools.
type ProactiveUpdatePatch struct {
	Mode             *string  `json:"mode,omitempty"`
	DailyLimit       *int     `json:"dailyLimit,omitempty"`
	ScoutProvider    *string  `json:"scoutProvider,omitempty"`
	ScoutModel       *string  `json:"scoutModel,omitempty"`
	ScoutEffort      *string  `json:"scoutEffort,omitempty"`
	ScoutPermission  *string  `json:"scoutPermission,omitempty"`
	ScoutFastMode    *bool    `json:"scoutFastMode,omitempty"`
	QuietHours       *string  `json:"quietHours,omitempty"`
	MinGapHours      *int     `json:"minGapHours,omitempty"`
	IdleAfterChatMin *int     `json:"idleAfterChatMin,omitempty"`
	Sources          []string `json:"sources,omitempty"`
	SourcesSet       bool     `json:"-"`
	Focus            *string  `json:"focus,omitempty"`
	NotesMarkdown    *string  `json:"notesMarkdown,omitempty"`
	AppendLike       string   `json:"appendLike,omitempty"`
	AppendDislike    string   `json:"appendDislike,omitempty"`
}

type proactiveScoutFunc func(ctx context.Context, bot proto.BotContact, cfg ProactiveConfig, allowedBuckets []string, teamBrief string, history []ProactiveHistoryEntry, force bool) (ProactiveScoutProposal, string, error)
type proactiveWriterFunc func(ctx context.Context, bot proto.BotContact, conv proto.BotConversation, cfg ProactiveConfig, proposal ProactiveScoutProposal, teamBrief string) (string, string, error)

// SetProactiveRunnersForTest injects deterministic Scout/Writer callbacks for unit tests.
func (e *Engine) SetProactiveRunnersForTest(scout proactiveScoutFunc, writer proactiveWriterFunc) {
	e.mu.Lock()
	e.proactiveScoutFn = scout
	e.proactiveWriterFn = writer
	e.mu.Unlock()
}

// ---------- Paths & Normalization ----------

func (e *Engine) botProactiveMDPath(botID string) string {
	safe := safeIdentifier(botID)
	if safe == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "bots", safe, "PROACTIVE.md")
}

func (e *Engine) botProactiveHistoryPath(botID string) string {
	safe := safeIdentifier(botID)
	if safe == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "bots", safe, "proactive_history.jsonl")
}

func (e *Engine) botProactiveStatePath(botID string) string {
	safe := safeIdentifier(botID)
	if safe == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "bots", safe, "proactive_state.json")
}

func normalizeProactiveMode(raw string, fallback string) string {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case proactiveModeOff, "DISABLED", "NONE", "关闭":
		return proactiveModeOff
	case proactiveModeImportantOnly, "IMPORTANT", "RADAR", "仅重要事项":
		return proactiveModeImportantOnly
	case proactiveModeSmart, "ON", "ENABLED", "FULL", "聪明伙伴":
		return proactiveModeSmart
	default:
		if fallback != "" {
			return fallback
		}
		return proactiveModeOff
	}
}

func clampProactiveDailyLimit(v int) int {
	if v <= 0 {
		return defaultProactiveDailyLimit
	}
	if v > 12 {
		return 12
	}
	return v
}

func clampProactiveMinGap(v int) int {
	if v <= 0 {
		return defaultProactiveMinGapHours
	}
	if v > 24 {
		return 24
	}
	return v
}

func clampProactiveIdleMin(v int) int {
	if v < 0 {
		return defaultProactiveIdleAfterChat
	}
	if v > 720 {
		return 720
	}
	return v
}

func normalizeQuietHours(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return defaultProactiveQuietHours
	}
	if strings.EqualFold(s, "OFF") || strings.EqualFold(s, "NONE") || s == "关闭" {
		return "OFF"
	}
	if _, _, ok := parseQuietHoursRange(s); ok {
		return s
	}
	return defaultProactiveQuietHours
}

func normalizeProactiveSources(raw []string, isDispatcher bool) []string {
	allowed := map[string]bool{
		"team_intel":     true,
		"memory":         true,
		"workspace":      true,
		"web":            true,
		"macos_calendar": true,
	}
	seen := make(map[string]bool)
	var out []string
	for _, s := range raw {
		k := strings.ToLower(strings.TrimSpace(s))
		if !allowed[k] || seen[k] {
			continue
		}
		if k == "team_intel" && !isDispatcher {
			continue
		}
		seen[k] = true
		out = append(out, k)
	}
	if len(out) == 0 {
		if isDispatcher {
			return []string{"team_intel", "memory", "workspace", "web"}
		}
		return []string{"memory", "workspace", "web"}
	}
	return out
}

func defaultProactiveNotesMarkdown(isDispatcher bool) string {
	if isDispatcher {
		return "## 喜欢收到的内容\n" +
			"- 跨 Bot 发现的方案冲突、漏掉的避坑经验或未闭环推进建议\n" +
			"- 结合我近期关注方向挖到的高信息量开源项目、反直觉技巧或有趣跨界洞察\n\n" +
			"## 尽量少发 / 雷区\n" +
			"- 严禁纯寒暄、泛泛鸡汤或老掉牙冷知识\n" +
			"- 没查到真凭实据的新增量一律保持静默\n"
	}
	return "## 喜欢收到的内容\n" +
		"- 与我近期目标相关的高信噪比发现、进展提醒或有趣灵感\n\n" +
		"## 尽量少发 / 雷区\n" +
		"- 严禁纯寒暄、泛泛鸡汤或无依据的猜测\n"
}

func normalizeProactiveScoutEffort(raw string) string {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case "NONE", "MINIMAL", "LOW", "MEDIUM", "HIGH", "XHIGH", "MAX", "ULTRA":
		return strings.ToUpper(strings.TrimSpace(raw))
	default:
		return "LOW"
	}
}

func normalizeProactiveScoutPermission(raw string) string {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case "READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS":
		return strings.ToUpper(strings.TrimSpace(raw))
	default:
		return "READ_ONLY"
	}
}

func defaultProactiveConfigForBot(bot proto.BotContact) ProactiveConfig {
	disp := isDispatcherBot(bot)
	defaultMode := proactiveModeOff
	if disp || bot.ID == "bot_chief" {
		defaultMode = proactiveModeSmart
	}
	mode := normalizeProactiveMode(bot.ProactiveMode, defaultMode)
	return ProactiveConfig{
		Mode:             mode,
		DailyLimit:       clampProactiveDailyLimit(bot.ProactiveDailyLimit),
		ScoutProvider:    strings.TrimSpace(bot.ProactiveScoutProvider),
		ScoutModel:       strings.TrimSpace(bot.ProactiveScoutModel),
		ScoutEffort:      normalizeProactiveScoutEffort(bot.ProactiveScoutEffort),
		ScoutPermission:  normalizeProactiveScoutPermission(bot.ProactiveScoutPermission),
		ScoutFastMode:    bot.ProactiveScoutFastMode,
		QuietHours:       normalizeQuietHours(bot.ProactiveQuietHours),
		MinGapHours:      0,
		IdleAfterChatMin: defaultProactiveIdleAfterChat,
		Sources:          normalizeProactiveSources(nil, disp),
		Focus:            normalizeProactiveFocus(bot.ProactiveFocus),
		NotesMarkdown:    defaultProactiveNotesMarkdown(disp),
	}
}

func normalizeProactiveFocus(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return ""
	}
	lines := strings.Split(strings.ReplaceAll(s, "\r\n", "\n"), "\n")
	var parts []string
	for _, ln := range lines {
		if t := strings.TrimSpace(ln); t != "" {
			parts = append(parts, t)
		}
	}
	return truncateRunes(strings.Join(parts, "；"), 360)
}

func proactiveKindLabel(kind string) string {
	switch strings.ToLower(strings.TrimSpace(kind)) {
	case proactiveBucketCeoRadar:
		return "全局雷达"
	case proactiveBucketMemoryEcho:
		return "记忆回响"
	case proactiveBucketSerendipity:
		return "灵感火花"
	case proactiveBucketDelight:
		return "小彩蛋"
	default:
		return "主动消息"
	}
}

// ---------- PROACTIVE.md Parser & Serializer ----------

func serializeProactiveMarkdown(cfg ProactiveConfig) string {
	var sb strings.Builder
	sb.WriteString("---\n")
	fmt.Fprintf(&sb, "mode: %s\n", cfg.Mode)
	fmt.Fprintf(&sb, "daily_limit: %d\n", clampProactiveDailyLimit(cfg.DailyLimit))
	if strings.TrimSpace(cfg.ScoutProvider) != "" {
		fmt.Fprintf(&sb, "scout_provider: %s\n", strings.ReplaceAll(strings.TrimSpace(cfg.ScoutProvider), "\n", " "))
	}
	if strings.TrimSpace(cfg.ScoutModel) != "" {
		fmt.Fprintf(&sb, "scout_model: %s\n", strings.ReplaceAll(strings.TrimSpace(cfg.ScoutModel), "\n", " "))
	}
	fmt.Fprintf(&sb, "scout_effort: %s\n", normalizeProactiveScoutEffort(cfg.ScoutEffort))
	fmt.Fprintf(&sb, "scout_permission: %s\n", normalizeProactiveScoutPermission(cfg.ScoutPermission))
	if cfg.ScoutFastMode {
		sb.WriteString("scout_fast_mode: true\n")
	}
	fmt.Fprintf(&sb, "quiet_hours: %s\n", normalizeQuietHours(cfg.QuietHours))
	if cfg.MinGapHours > 0 && cfg.MinGapHours != defaultProactiveMinGapHours {
		fmt.Fprintf(&sb, "min_gap_hours: %d\n", clampProactiveMinGap(cfg.MinGapHours))
	}
	if cfg.IdleAfterChatMin != defaultProactiveIdleAfterChat {
		fmt.Fprintf(&sb, "idle_after_chat_min: %d\n", clampProactiveIdleMin(cfg.IdleAfterChatMin))
	}
	if focus := normalizeProactiveFocus(cfg.Focus); focus != "" {
		fmt.Fprintf(&sb, "focus: %s\n", strings.ReplaceAll(focus, "\n", " "))
	}
	fmt.Fprintf(&sb, "sources: %s\n", strings.Join(cfg.Sources, ", "))
	sb.WriteString("---\n\n")
	sb.WriteString(strings.TrimSpace(cfg.NotesMarkdown))
	sb.WriteString("\n")
	return sb.String()
}

func parseProactiveMarkdown(raw string, base ProactiveConfig, isDispatcher bool) ProactiveConfig {
	cfg := base
	norm := strings.ReplaceAll(raw, "\r\n", "\n")
	if strings.HasPrefix(norm, "---\n") {
		if end := strings.Index(norm[4:], "\n---"); end >= 0 {
			header := norm[4 : 4+end]
			body := strings.TrimSpace(norm[4+end+4:])
			if body != "" {
				cfg.NotesMarkdown = body
			}
			for _, line := range strings.Split(header, "\n") {
				k, v, ok := strings.Cut(line, ":")
				if !ok {
					continue
				}
				k = strings.ToLower(strings.TrimSpace(k))
				v = strings.TrimSpace(v)
				switch k {
				case "mode":
					cfg.Mode = normalizeProactiveMode(v, cfg.Mode)
				case "daily_limit", "daily_budget":
					if n, err := strconv.Atoi(v); err == nil && n > 0 {
						cfg.DailyLimit = clampProactiveDailyLimit(n)
					}
				case "scout_provider":
					cfg.ScoutProvider = v
				case "scout_model":
					cfg.ScoutModel = v
				case "scout_effort":
					cfg.ScoutEffort = normalizeProactiveScoutEffort(v)
				case "scout_permission":
					cfg.ScoutPermission = normalizeProactiveScoutPermission(v)
				case "scout_fast_mode":
					cfg.ScoutFastMode = strings.EqualFold(v, "true") || v == "1" || strings.EqualFold(v, "yes")
				case "quiet_hours":
					cfg.QuietHours = normalizeQuietHours(v)
				case "min_gap_hours":
					if n, err := strconv.Atoi(v); err == nil && n > 0 {
						cfg.MinGapHours = clampProactiveMinGap(n)
					}
				case "idle_after_chat_min":
					if n, err := strconv.Atoi(v); err == nil && n >= 0 {
						cfg.IdleAfterChatMin = clampProactiveIdleMin(n)
					}
				case "focus":
					cfg.Focus = normalizeProactiveFocus(v)
				case "sources":
					v = strings.Trim(v, "[]")
					var parts []string
					for _, s := range strings.Split(v, ",") {
						if t := strings.TrimSpace(s); t != "" {
							parts = append(parts, t)
						}
					}
					cfg.Sources = normalizeProactiveSources(parts, isDispatcher)
				}
			}
			return cfg
		}
	}
	if strings.TrimSpace(norm) != "" {
		cfg.NotesMarkdown = strings.TrimSpace(norm)
	}
	return cfg
}

func (e *Engine) loadProactiveConfigLocked(bot proto.BotContact) ProactiveConfig {
	base := defaultProactiveConfigForBot(bot)
	p := e.botProactiveMDPath(bot.ID)
	if p == "" {
		return base
	}
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) == 0 {
		return base
	}
	return parseProactiveMarkdown(string(raw), base, isDispatcherBot(bot))
}

func (e *Engine) saveProactiveConfigLocked(botID string, cfg ProactiveConfig) error {
	p := e.botProactiveMDPath(botID)
	if p == "" {
		return fmt.Errorf("invalid botId")
	}
	return writeFileAtomic(p, []byte(serializeProactiveMarkdown(cfg)), 0o600)
}

func (e *Engine) loadProactiveHistoryLocked(botID string) []ProactiveHistoryEntry {
	p := e.botProactiveHistoryPath(botID)
	if p == "" {
		return nil
	}
	f, err := os.Open(p)
	if err != nil {
		return nil
	}
	defer f.Close()
	var out []ProactiveHistoryEntry
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 0, 16*1024), 256*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" {
			continue
		}
		var entry ProactiveHistoryEntry
		if json.Unmarshal([]byte(line), &entry) == nil && entry.ID != "" {
			out = append(out, entry)
		}
	}
	return out
}

func (e *Engine) saveProactiveHistoryLocked(botID string, list []ProactiveHistoryEntry) error {
	p := e.botProactiveHistoryPath(botID)
	if p == "" {
		return fmt.Errorf("invalid botId")
	}
	if len(list) > maxProactiveHistoryEntries {
		list = list[len(list)-maxProactiveHistoryEntries:]
	}
	var sb strings.Builder
	for _, it := range list {
		b, err := json.Marshal(it)
		if err != nil {
			continue
		}
		sb.Write(b)
		sb.WriteByte('\n')
	}
	return writeFileAtomic(p, []byte(sb.String()), 0o600)
}

func (e *Engine) loadProactiveStateLocked(botID string) ProactiveState {
	p := e.botProactiveStatePath(botID)
	if p == "" {
		return ProactiveState{}
	}
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) == 0 {
		return ProactiveState{}
	}
	var st ProactiveState
	_ = json.Unmarshal(raw, &st)
	return st
}

func (e *Engine) saveProactiveStateLocked(botID string, st ProactiveState) {
	p := e.botProactiveStatePath(botID)
	if p == "" {
		return
	}
	if raw, err := json.MarshalIndent(st, "", "  "); err == nil {
		_ = writeFileAtomic(p, raw, 0o600)
	}
}

// ---------- Public Config Read/Write & Contact Mirroring ----------

func (e *Engine) findBotInSnap(snap proto.WorkspaceSyncSnapshot, botID string) (proto.BotContact, bool) {
	for _, b := range snap.Bots {
		if b.ID == botID {
			return b, true
		}
	}
	return proto.BotContact{}, false
}

func latestProactiveHistoryMs(hist []ProactiveHistoryEntry) int64 {
	var maxMs int64
	for _, it := range hist {
		if it.CreatedAtMs > maxMs {
			maxMs = it.CreatedAtMs
		}
	}
	return maxMs
}

func (e *Engine) resetProactiveBackoffLocked(botID string) {
	hist := e.loadProactiveHistoryLocked(botID)
	st := e.loadProactiveStateLocked(botID)
	latestMs := latestProactiveHistoryMs(hist)
	changed := false
	if st.PausedByBackoff {
		st.PausedByBackoff = false
		changed = true
	}
	if st.ConsecutiveIgnored != 0 {
		st.ConsecutiveIgnored = 0
		changed = true
	}
	if latestMs > st.BackoffResetAtMs {
		st.BackoffResetAtMs = latestMs
		changed = true
	}
	if changed {
		e.saveProactiveStateLocked(botID, st)
	}
}

func (e *Engine) mirrorProactiveTelemetry(botID string, todaySent int, lastSentAtMs int64, lastStatus string) {
	if safeIdentifier(botID) == "" {
		return
	}
	e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Bots {
			if d.Bots[i].ID == botID {
				changed := false
				if d.Bots[i].ProactiveTodaySent != todaySent {
					d.Bots[i].ProactiveTodaySent = todaySent
					changed = true
				}
				if d.Bots[i].ProactiveLastSentAtMs != lastSentAtMs {
					d.Bots[i].ProactiveLastSentAtMs = lastSentAtMs
					changed = true
				}
				if d.Bots[i].ProactiveLastStatus != lastStatus {
					d.Bots[i].ProactiveLastStatus = lastStatus
					changed = true
				}
				if !changed {
					return proto.DeltaPatch{}
				}
				cp := store.CloneBotContact(d.Bots[i])
				return proto.DeltaPatch{Bot: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
}

// HydrateProactiveTelemetry loads persisted proactive focus/counters/status onto BotContacts on boot.
func (e *Engine) HydrateProactiveTelemetry() {
	var bots []proto.BotContact
	e.store.Read(func(d *store.DiskState) {
		bots = make([]proto.BotContact, len(d.Bots))
		for i, b := range d.Bots {
			bots[i] = store.CloneBotContact(b)
		}
	})
	now := time.Now()
	for _, bot := range bots {
		if safeIdentifier(bot.ID) == "" {
			continue
		}
		e.proactiveMu.Lock()
		cfg := e.loadProactiveConfigLocked(bot)
		hist := e.loadProactiveHistoryLocked(bot.ID)
		st := e.loadProactiveStateLocked(bot.ID)
		e.proactiveMu.Unlock()

		todaySent := countProactiveSentToday(hist, now)
		lastSentMs := st.LastSentAtMs
		if lm := latestProactiveHistoryMs(hist); lm > lastSentMs {
			lastSentMs = lm
		}
		focus := normalizeProactiveFocus(cfg.Focus)
		lastStatus := st.LastStatus

		e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Bots {
				if d.Bots[i].ID == bot.ID {
					changed := false
					if d.Bots[i].ProactiveFocus == "" && focus != "" {
						d.Bots[i].ProactiveFocus = focus
						changed = true
					}
					if d.Bots[i].ProactiveTodaySent != todaySent {
						d.Bots[i].ProactiveTodaySent = todaySent
						changed = true
					}
					if d.Bots[i].ProactiveLastSentAtMs != lastSentMs {
						d.Bots[i].ProactiveLastSentAtMs = lastSentMs
						changed = true
					}
					if d.Bots[i].ProactiveLastStatus != lastStatus {
						d.Bots[i].ProactiveLastStatus = lastStatus
						changed = true
					}
					if !changed {
						return proto.DeltaPatch{}
					}
					cp := store.CloneBotContact(d.Bots[i])
					return proto.DeltaPatch{Bot: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
	}
}

// SyncBotProactiveFromContact mirrors Bot profile card edits (bot.upsert) into PROACTIVE.md
// while preserving natural-language preferences and allowed sources.
func (e *Engine) SyncBotProactiveFromContact(bot proto.BotContact) {
	if safeIdentifier(bot.ID) == "" {
		return
	}
	e.proactiveMu.Lock()
	fileMissing := false
	if p := e.botProactiveMDPath(bot.ID); p != "" {
		if _, err := os.Stat(p); os.IsNotExist(err) {
			fileMissing = true
		}
	}
	cfg := e.loadProactiveConfigLocked(bot)
	changed := fileMissing && (strings.TrimSpace(bot.ProactiveMode) != "" || bot.ProactiveDailyLimit > 0 || strings.TrimSpace(bot.ProactiveScoutModel) != "" || strings.TrimSpace(bot.ProactiveScoutEffort) != "" || strings.TrimSpace(bot.ProactiveScoutPermission) != "" || bot.ProactiveScoutFastMode || strings.TrimSpace(bot.ProactiveQuietHours) != "" || strings.TrimSpace(bot.ProactiveFocus) != "")

	if strings.TrimSpace(bot.ProactiveMode) != "" {
		nextMode := normalizeProactiveMode(bot.ProactiveMode, cfg.Mode)
		if nextMode != cfg.Mode {
			cfg.Mode = nextMode
			changed = true
		}
	}
	if bot.ProactiveDailyLimit > 0 {
		nextLimit := clampProactiveDailyLimit(bot.ProactiveDailyLimit)
		if nextLimit != cfg.DailyLimit {
			cfg.DailyLimit = nextLimit
			changed = true
		}
	}
	nextProv := strings.TrimSpace(bot.ProactiveScoutProvider)
	nextMod := strings.TrimSpace(bot.ProactiveScoutModel)
	if nextProv != cfg.ScoutProvider || nextMod != cfg.ScoutModel {
		cfg.ScoutProvider = nextProv
		cfg.ScoutModel = nextMod
		changed = true
	}
	if strings.TrimSpace(bot.ProactiveScoutEffort) != "" {
		nextEff := normalizeProactiveScoutEffort(bot.ProactiveScoutEffort)
		if nextEff != cfg.ScoutEffort {
			cfg.ScoutEffort = nextEff
			changed = true
		}
	}
	if strings.TrimSpace(bot.ProactiveScoutPermission) != "" {
		nextPerm := normalizeProactiveScoutPermission(bot.ProactiveScoutPermission)
		if nextPerm != cfg.ScoutPermission {
			cfg.ScoutPermission = nextPerm
			changed = true
		}
	}
	if bot.ProactiveScoutFastMode != cfg.ScoutFastMode {
		cfg.ScoutFastMode = bot.ProactiveScoutFastMode
		changed = true
	}
	if strings.TrimSpace(bot.ProactiveQuietHours) != "" {
		nextQuiet := normalizeQuietHours(bot.ProactiveQuietHours)
		if nextQuiet != cfg.QuietHours {
			cfg.QuietHours = nextQuiet
			changed = true
		}
	}
	nextFocus := normalizeProactiveFocus(bot.ProactiveFocus)
	if nextFocus != cfg.Focus {
		cfg.Focus = nextFocus
		changed = true
	}
	if changed {
		_ = e.saveProactiveConfigLocked(bot.ID, cfg)
		// Turning proactive back on or adjusting budget/focus clears previous backoff pause & history watermark.
		if cfg.Mode != proactiveModeOff {
			e.resetProactiveBackoffLocked(bot.ID)
		}
	}
	e.proactiveMu.Unlock()
}

// GetBotProactiveConfigView returns the full proactive configuration, live counters, and recent history.
func (e *Engine) GetBotProactiveConfigView(botID string) (ProactiveConfigView, error) {
	var bot proto.BotContact
	var ok bool
	var partialSnap proto.WorkspaceSyncSnapshot
	e.store.Read(func(d *store.DiskState) {
		for _, b := range d.Bots {
			if b.ID == botID {
				bot = store.CloneBotContact(b)
				ok = true
				break
			}
		}
		if ok {
			partialSnap.ProviderSubscriptions = store.CloneProviderSubs(d.ProviderSubscriptions)
			partialSnap.ModelCatalog = store.CloneModelCatalog(d.ModelCatalog)
		}
	})
	if !ok {
		return ProactiveConfigView{}, fmt.Errorf("bot not found: %s", botID)
	}
	now := time.Now()
	e.proactiveMu.Lock()
	cfg := e.loadProactiveConfigLocked(bot)
	hist := e.loadProactiveHistoryLocked(bot.ID)
	st := e.loadProactiveStateLocked(bot.ID)
	e.proactiveMu.Unlock()

	_, scoutMod, _, _, _ := e.resolveProactiveScoutEngine(bot, cfg, partialSnap)
	todaySent := countProactiveSentToday(hist, now)
	ignored := countConsecutiveIgnoredSince(hist, st.BackoffResetAtMs, now)
	if st.PausedByBackoff && ignored < proactiveBackoffPauseThreshold {
		ignored = st.ConsecutiveIgnored
	}
	recent := hist
	if len(recent) > 10 {
		recent = recent[len(recent)-10:]
	}
	return ProactiveConfigView{
		BotID:               bot.ID,
		Config:              cfg,
		TodaySent:           todaySent,
		ConsecutiveIgnored:  ignored,
		PausedByBackoff:     st.PausedByBackoff,
		LastStatus:          st.LastStatus,
		LastSentAtMs:        st.LastSentAtMs,
		LastCheckAtMs:       st.LastCheckAtMs,
		EffectiveScoutModel: scoutMod,
		RecentHistory:       recent,
	}, nil
}

// UpdateBotProactiveConfig updates PROACTIVE.md and mirrors profile-level fields onto BotContact.
func (e *Engine) UpdateBotProactiveConfig(botID string, patch ProactiveUpdatePatch) (ProactiveConfigView, error) {
	var bot proto.BotContact
	var ok bool
	e.store.Read(func(d *store.DiskState) {
		for _, b := range d.Bots {
			if b.ID == botID {
				bot = store.CloneBotContact(b)
				ok = true
				break
			}
		}
	})
	if !ok {
		return ProactiveConfigView{}, fmt.Errorf("bot not found: %s", botID)
	}
	disp := isDispatcherBot(bot)

	e.proactiveMu.Lock()
	cfg := e.loadProactiveConfigLocked(bot)
	positiveUpdate := false
	if patch.Mode != nil {
		cfg.Mode = normalizeProactiveMode(*patch.Mode, cfg.Mode)
		if cfg.Mode != proactiveModeOff {
			positiveUpdate = true
		}
	}
	if patch.DailyLimit != nil {
		cfg.DailyLimit = clampProactiveDailyLimit(*patch.DailyLimit)
		positiveUpdate = true
	}
	if patch.ScoutProvider != nil {
		cfg.ScoutProvider = strings.TrimSpace(*patch.ScoutProvider)
		positiveUpdate = true
	}
	if patch.ScoutModel != nil {
		cfg.ScoutModel = strings.TrimSpace(*patch.ScoutModel)
		if cfg.ScoutModel == "" {
			cfg.ScoutProvider = ""
		}
		positiveUpdate = true
	}
	if patch.ScoutEffort != nil {
		cfg.ScoutEffort = normalizeProactiveScoutEffort(*patch.ScoutEffort)
		positiveUpdate = true
	}
	if patch.ScoutPermission != nil {
		cfg.ScoutPermission = normalizeProactiveScoutPermission(*patch.ScoutPermission)
		positiveUpdate = true
	}
	if patch.ScoutFastMode != nil {
		cfg.ScoutFastMode = *patch.ScoutFastMode
		positiveUpdate = true
	}
	if patch.QuietHours != nil {
		cfg.QuietHours = normalizeQuietHours(*patch.QuietHours)
		positiveUpdate = true
	}
	if patch.MinGapHours != nil {
		cfg.MinGapHours = clampProactiveMinGap(*patch.MinGapHours)
		positiveUpdate = true
	}
	if patch.IdleAfterChatMin != nil {
		cfg.IdleAfterChatMin = clampProactiveIdleMin(*patch.IdleAfterChatMin)
		positiveUpdate = true
	}
	if patch.SourcesSet || len(patch.Sources) > 0 {
		cfg.Sources = normalizeProactiveSources(patch.Sources, disp)
		positiveUpdate = true
	}
	if patch.Focus != nil {
		cfg.Focus = normalizeProactiveFocus(*patch.Focus)
		positiveUpdate = true
	}
	if patch.NotesMarkdown != nil {
		cleanNotes := strings.TrimSpace(*patch.NotesMarkdown)
		if cleanNotes != "" {
			cfg.NotesMarkdown = cleanNotes
			positiveUpdate = true
		}
	}
	if like := strings.TrimSpace(patch.AppendLike); like != "" {
		cfg.NotesMarkdown = appendProactiveNoteBullet(cfg.NotesMarkdown, "喜欢收到的内容", like)
		positiveUpdate = true
	}
	if dislike := strings.TrimSpace(patch.AppendDislike); dislike != "" {
		cfg.NotesMarkdown = appendProactiveNoteBullet(cfg.NotesMarkdown, "尽量少发 / 雷区", dislike)
	}

	err := e.saveProactiveConfigLocked(bot.ID, cfg)
	if err == nil && cfg.Mode != proactiveModeOff && positiveUpdate {
		e.resetProactiveBackoffLocked(bot.ID)
	}
	e.proactiveMu.Unlock()
	if err != nil {
		return ProactiveConfigView{}, err
	}

	// Mirror key fields onto BotContact so all clients stay live-synced via botUpsert delta.
	e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Bots {
			if d.Bots[i].ID == bot.ID {
				d.Bots[i].ProactiveMode = cfg.Mode
				d.Bots[i].ProactiveDailyLimit = cfg.DailyLimit
				d.Bots[i].ProactiveScoutProvider = cfg.ScoutProvider
				d.Bots[i].ProactiveScoutModel = cfg.ScoutModel
				d.Bots[i].ProactiveScoutEffort = normalizeProactiveScoutEffort(cfg.ScoutEffort)
				d.Bots[i].ProactiveScoutPermission = normalizeProactiveScoutPermission(cfg.ScoutPermission)
				d.Bots[i].ProactiveScoutFastMode = cfg.ScoutFastMode
				d.Bots[i].ProactiveQuietHours = cfg.QuietHours
				d.Bots[i].ProactiveFocus = cfg.Focus
				cp := store.CloneBotContact(d.Bots[i])
				return proto.DeltaPatch{Bot: &cp}
			}
		}
		return proto.DeltaPatch{}
	})

	return e.GetBotProactiveConfigView(bot.ID)
}

func appendProactiveNoteBullet(notesMD, heading, bullet string) string {
	clean := truncateOneLine(bullet, 120)
	if clean == "" {
		return notesMD
	}
	_, secs := parseMemoryMarkdown("# PROACTIVE_NOTES\n\n" + notesMD)
	idx := -1
	for i := range secs {
		if secs[i].Heading == heading {
			idx = i
			break
		}
	}
	if idx < 0 {
		secs = append(secs, memorySection{Heading: heading})
		idx = len(secs) - 1
	}
	for _, existing := range secs[idx].Items {
		if strings.EqualFold(existing, clean) || tokenJaccard(existing, clean) >= 0.72 {
			return notesMD
		}
	}
	secs[idx].Items = append(secs[idx].Items, clean)
	if len(secs[idx].Items) > 12 {
		secs[idx].Items = secs[idx].Items[len(secs[idx].Items)-12:]
	}
	var sb strings.Builder
	for i, s := range secs {
		if len(s.Items) == 0 {
			continue
		}
		if i > 0 && sb.Len() > 0 {
			sb.WriteString("\n")
		}
		fmt.Fprintf(&sb, "## %s\n", s.Heading)
		for _, it := range s.Items {
			fmt.Fprintf(&sb, "- %s\n", it)
		}
	}
	return strings.TrimSpace(sb.String())
}

// ---------- Stage 0: Zero-Cost Hard Gating ----------

func parseQuietHoursRange(spec string) (startMin, endMin int, ok bool) {
	s := strings.TrimSpace(spec)
	if s == "" || strings.EqualFold(s, "OFF") || strings.EqualFold(s, "NONE") || s == "关闭" {
		return 0, 0, false
	}
	parts := strings.Split(s, "-")
	if len(parts) != 2 {
		return 0, 0, false
	}
	parseHM := func(raw string) (int, bool) {
		p := strings.Split(strings.TrimSpace(raw), ":")
		if len(p) != 2 {
			return 0, false
		}
		h, err1 := strconv.Atoi(strings.TrimSpace(p[0]))
		m, err2 := strconv.Atoi(strings.TrimSpace(p[1]))
		if err1 != nil || err2 != nil || h < 0 || h > 23 || m < 0 || m > 59 {
			return 0, false
		}
		return h*60 + m, true
	}
	sm, ok1 := parseHM(parts[0])
	em, ok2 := parseHM(parts[1])
	if !ok1 || !ok2 {
		return 0, 0, false
	}
	return sm, em, true
}

func activeMinutesForQuietHours(spec string) int {
	sm, em, ok := parseQuietHoursRange(spec)
	if !ok || sm == em {
		return 24 * 60
	}
	var quiet int
	if sm < em {
		quiet = em - sm
	} else {
		quiet = (24*60 - sm) + em
	}
	active := 24*60 - quiet
	if active < 120 {
		return 120
	}
	return active
}

// computeAutoProactiveMinGap scales spacing cleanly to the user's daily target and waking window
// so setting e.g. 8/day or 12/day is genuinely achievable without clumping.
func computeAutoProactiveMinGap(dailyLimit int, quietHours string) time.Duration {
	limit := clampProactiveDailyLimit(dailyLimit)
	activeMin := activeMinutesForQuietHours(quietHours)
	// Use 0.65x of even spacing so quiet ticks, busy chats, or skipped scout rounds still hit target.
	gapMin := int(float64(activeMin) / float64(limit) * 0.65)
	if gapMin < 30 {
		gapMin = 30
	}
	if gapMin > 360 {
		gapMin = 360
	}
	return time.Duration(gapMin) * time.Minute
}

func effectiveProactiveMinGap(cfg ProactiveConfig) time.Duration {
	autoGap := computeAutoProactiveMinGap(cfg.DailyLimit, cfg.QuietHours)
	if cfg.MinGapHours <= 0 || cfg.MinGapHours == defaultProactiveMinGapHours {
		return autoGap
	}
	explicit := time.Duration(clampProactiveMinGap(cfg.MinGapHours)) * time.Hour
	// Never let a stale explicit min_gap_hours make the user's dailyLimit mathematically unreachable.
	maxFeasible := time.Duration(activeMinutesForQuietHours(cfg.QuietHours)/clampProactiveDailyLimit(cfg.DailyLimit)) * time.Minute
	if maxFeasible < 30*time.Minute {
		maxFeasible = 30 * time.Minute
	}
	if explicit > maxFeasible {
		return autoGap
	}
	return explicit
}

func effectiveProactiveIdleWindow(cfg ProactiveConfig) time.Duration {
	if cfg.IdleAfterChatMin == 0 {
		return 0
	}
	limit := clampProactiveDailyLimit(cfg.DailyLimit)
	var autoIdle time.Duration
	switch {
	case limit >= 8:
		autoIdle = 15 * time.Minute
	case limit >= 5:
		autoIdle = 20 * time.Minute
	case limit >= 3:
		autoIdle = 30 * time.Minute
	default:
		autoIdle = 45 * time.Minute
	}
	if cfg.IdleAfterChatMin < 0 || cfg.IdleAfterChatMin == defaultProactiveIdleAfterChat {
		return autoIdle
	}
	explicit := time.Duration(clampProactiveIdleMin(cfg.IdleAfterChatMin)) * time.Minute
	maxCap := effectiveProactiveMinGap(cfg) / 2
	if maxCap < 15*time.Minute {
		maxCap = 15 * time.Minute
	}
	if explicit > maxCap {
		return autoIdle
	}
	return explicit
}

func formatProactiveGapShort(d time.Duration) string {
	mins := int(d.Round(time.Minute).Minutes())
	if mins < 60 {
		return fmt.Sprintf("%d 分钟", mins)
	}
	h := mins / 60
	m := mins % 60
	if m == 0 {
		return fmt.Sprintf("%d 小时", h)
	}
	return fmt.Sprintf("%d 小时 %d 分", h, m)
}

func isWithinQuietHours(spec string, now time.Time) bool {
	sm, em, ok := parseQuietHoursRange(spec)
	if !ok || sm == em {
		return false
	}
	cur := now.Hour()*60 + now.Minute()
	if sm < em {
		return cur >= sm && cur < em
	}
	// Overnight wrap e.g. 22:30 - 08:30
	return cur >= sm || cur < em
}

func countProactiveSentToday(hist []ProactiveHistoryEntry, now time.Time) int {
	y, m, d := now.Date()
	loc := now.Location()
	startOfDay := time.Date(y, m, d, 0, 0, 0, 0, loc).UnixMilli()
	count := 0
	for _, it := range hist {
		if it.CreatedAtMs >= startOfDay {
			count++
		}
	}
	return count
}

func countConsecutiveIgnored(hist []ProactiveHistoryEntry, now time.Time) int {
	return countConsecutiveIgnoredSince(hist, 0, now)
}

func countConsecutiveIgnoredSince(hist []ProactiveHistoryEntry, resetAtMs int64, now time.Time) int {
	ignored := 0
	for i := len(hist) - 1; i >= 0; i-- {
		it := hist[i]
		if resetAtMs > 0 && it.CreatedAtMs <= resetAtMs {
			break
		}
		if it.Feedback == "replied" || it.Feedback == "positive" {
			break
		}
		if it.Feedback == "negative" {
			ignored++
			continue
		}
		// Unreacted message counts as ignored once the grace window has elapsed.
		if now.Sub(time.UnixMilli(it.CreatedAtMs)) >= proactiveIgnoreGraceWindow {
			ignored++
		}
	}
	return ignored
}

func lastUserInteractionMs(conv proto.BotConversation) int64 {
	var maxMs int64
	for _, m := range conv.Messages {
		if m.IsFromUser && m.CreatedAtMs > maxMs {
			maxMs = m.CreatedAtMs
		}
	}
	return maxMs
}

func isTopicRecentlyCovered(hist []ProactiveHistoryEntry, topicKey string, now time.Time, window time.Duration) bool {
	tk := strings.ToLower(strings.TrimSpace(topicKey))
	if tk == "" {
		return false
	}
	cutoff := now.Add(-window).UnixMilli()
	for _, it := range hist {
		if it.CreatedAtMs < cutoff {
			continue
		}
		prev := strings.ToLower(strings.TrimSpace(it.TopicKey))
		if prev == "" {
			continue
		}
		if prev == tk || tokenJaccard(prev, tk) >= 0.62 {
			return true
		}
	}
	return false
}

func wasDelightSentRecently(hist []ProactiveHistoryEntry, now time.Time) bool {
	cutoff := now.Add(-proactiveDelightCooldown).UnixMilli()
	for _, it := range hist {
		if it.Kind == proactiveBucketDelight && it.CreatedAtMs >= cutoff {
			return true
		}
	}
	return false
}

func selectAllowedProactiveBuckets(cfg ProactiveConfig, hist []ProactiveHistoryEntry, now time.Time, force bool) []string {
	var base []string
	if cfg.Mode == proactiveModeImportantOnly {
		base = []string{proactiveBucketCeoRadar, proactiveBucketMemoryEcho}
	} else {
		base = []string{proactiveBucketCeoRadar, proactiveBucketMemoryEcho, proactiveBucketSerendipity}
		if force || !wasDelightSentRecently(hist, now) {
			base = append(base, proactiveBucketDelight)
		}
	}
	if len(hist) == 0 || force {
		return base
	}
	lastKind := hist[len(hist)-1].Kind
	filtered := make([]string, 0, len(base))
	for _, b := range base {
		if b != lastKind {
			filtered = append(filtered, b)
		}
	}
	if len(filtered) == 0 {
		return base
	}
	return filtered
}

func normalizeProactiveBucket(raw string, allowed []string) (string, bool) {
	norm := strings.ToLower(strings.TrimSpace(raw))
	switch norm {
	case "radar", "ceo", "progress", "alert", "workspace", "全局雷达":
		norm = proactiveBucketCeoRadar
	case "memory", "echo", "followup", "follow_up", "记忆回响":
		norm = proactiveBucketMemoryEcho
	case "spark", "web", "discovery", "news", "insight", "灵感火花":
		norm = proactiveBucketSerendipity
	case "fun", "milestone", "easter_egg", "小彩蛋":
		norm = proactiveBucketDelight
	}
	for _, b := range allowed {
		if b == norm {
			return norm, true
		}
	}
	return norm, false
}

func evaluateProactiveGate(
	cfg ProactiveConfig,
	conv proto.BotConversation,
	hist []ProactiveHistoryEntry,
	st ProactiveState,
	now time.Time,
	force bool,
) (allow bool, reason string) {
	if conv.ID == "" {
		return false, "未找到主对话"
	}
	if !isBotConvReadyForScheduledRun(conv.RunState) {
		return false, "对话正在运行中"
	}
	if force {
		return true, "手动触发"
	}
	if cfg.Mode == proactiveModeOff {
		return false, "已关闭主动消息"
	}
	if conv.IsMuted {
		return false, "会话已静音"
	}
	if isWithinQuietHours(cfg.QuietHours, now) {
		return false, "免打扰时段 (" + cfg.QuietHours + ")"
	}

	ignored := countConsecutiveIgnoredSince(hist, st.BackoffResetAtMs, now)
	if st.PausedByBackoff || ignored >= proactiveBackoffPauseThreshold {
		return false, fmt.Sprintf("连续 %d 条未读未互动，已自动静默休眠（打开对话或回复自动恢复）", ignored)
	}

	effDailyLimit := clampProactiveDailyLimit(cfg.DailyLimit)
	effMinGap := effectiveProactiveMinGap(cfg)
	if ignored >= proactiveBackoffSlowThreshold {
		// Gently widen spacing by 1.5x (never crush dailyLimit to 1 or force a 24h cliff).
		effMinGap = effMinGap * 3 / 2
		if effMinGap > 4*time.Hour {
			effMinGap = 4 * time.Hour
		}
	}

	todaySent := countProactiveSentToday(hist, now)
	if todaySent >= effDailyLimit {
		return false, fmt.Sprintf("今日已达上限 (%d/%d)", todaySent, effDailyLimit)
	}
	if len(hist) > 0 {
		lastSent := time.UnixMilli(hist[len(hist)-1].CreatedAtMs)
		if now.Sub(lastSent) < effMinGap {
			return false, "距上次主动消息不足 " + formatProactiveGapShort(effMinGap)
		}
	}
	if idleWin := effectiveProactiveIdleWindow(cfg); idleWin > 0 {
		if lastUser := lastUserInteractionMs(conv); lastUser > 0 {
			if now.Sub(time.UnixMilli(lastUser)) < idleWin {
				return false, fmt.Sprintf("刚刚聊过（<%d 分钟）", int(idleWin.Minutes()))
			}
		}
	}
	return true, "放行"
}

// ---------- Scout Model Selection ----------

func isFastLightweightModelName(name, tag string) bool {
	s := strings.ToLower(name + " " + tag)
	for _, kw := range []string{"flash", "haiku", "mini", "nano", "lite", "carbon", "astra", "spark", "fast", "轻量", "极速", "高速"} {
		if strings.Contains(s, kw) {
			return true
		}
	}
	return false
}

func (e *Engine) resolveProactiveScoutEngine(bot proto.BotContact, cfg ProactiveConfig, snap proto.WorkspaceSyncSnapshot) (prov, model, eff, perm string, fast bool) {
	eff = normalizeProactiveScoutEffort(cfg.ScoutEffort)
	perm = normalizeProactiveScoutPermission(cfg.ScoutPermission)
	fast = cfg.ScoutFastMode

	// 1. User explicitly chose a Scout model in Bot Profile card or PROACTIVE.md.
	if strings.TrimSpace(cfg.ScoutModel) != "" {
		explicitModel := strings.TrimSpace(cfg.ScoutModel)
		explicitProv := strings.TrimSpace(cfg.ScoutProvider)
		if explicitProv == "" {
			for _, m := range snap.ModelCatalog {
				if strings.EqualFold(m.Name, explicitModel) || strings.EqualFold(m.Slug, explicitModel) {
					explicitProv = m.Provider
					explicitModel = m.Name
					break
				}
			}
		}
		if explicitProv == "" {
			explicitProv = bot.ProviderName
		}
		return explicitProv, explicitModel, eff, perm, fast
	}

	// 2. Auto Fast: pick an enabled, ACTUALLY authenticated (or API-key configured) lightweight model.
	liveProv := make(map[string]bool)
	for _, sub := range snap.ProviderSubscriptions {
		ready := sub.Authenticated || sub.HasAPIKey || (strings.EqualFold(sub.Provider, "Ollama") && sub.Installed)
		if sub.IsEnabled && ready {
			liveProv[strings.ToLower(strings.TrimSpace(sub.Provider))] = true
		}
	}
	// Prefer a fast model from the Bot's own provider first, then any ready provider.
	for pass := 0; pass < 2; pass++ {
		for _, m := range snap.ModelCatalog {
			if !liveProv[strings.ToLower(strings.TrimSpace(m.Provider))] {
				continue
			}
			if pass == 0 && !strings.EqualFold(m.Provider, bot.ProviderName) {
				continue
			}
			if isFastLightweightModelName(m.Name, m.Tag) {
				return m.Provider, m.Name, eff, perm, fast
			}
		}
	}

	// 3. Fallback to Bot's own engine with resolved Scout effort/permission/fast mode.
	p, m, _, _, _ := resolveBotConvEngine(bot, proto.BotConversation{}, snap.ProviderSubscriptions, snap.ModelCatalog)
	return p, m, eff, perm, fast
}

// ---------- Scheduler Tick & Execution ----------

func proactiveSchedulePluginEnabled(plugins []proto.PluginItem) bool {
	for _, pl := range plugins {
		if pl.ID == "pl_bot_schedule" {
			return pl.IsEnabled
		}
	}
	// Missing plugin entry in legacy state.json defaults to enabled so explicit proactive settings work.
	return true
}

func (e *Engine) tickBotProactivePulse(prevTick, now time.Time, snap proto.WorkspaceSyncSnapshot) {
	if !proactiveSchedulePluginEnabled(snap.Plugins) {
		return
	}
	onBeat := now.Minute()%proactiveHeartbeatIntervalMins == 0
	wakeCatchup := !prevTick.IsZero() && now.Sub(prevTick) >= proactiveHeartbeatIntervalMins*time.Minute
	if !onBeat && !wakeCatchup {
		return
	}

	for _, bot := range snap.Bots {
		e.proactiveMu.Lock()
		cfg := e.loadProactiveConfigLocked(bot)
		st := e.loadProactiveStateLocked(bot.ID)
		e.proactiveMu.Unlock()

		if cfg.Mode == proactiveModeOff {
			continue
		}
		// Prevent firing more than once within 12 minutes on automatic ticks (manual previews do not block auto ticks).
		if st.LastAutoCheckAtMs > 0 && now.Sub(time.UnixMilli(st.LastAutoCheckAtMs)) < proactiveAutoCheckDebounce {
			continue
		}
		// If Scout recently ran without sending, back off retries briefly so we don't spam the LLM every 15m.
		if st.LastScoutRunAtMs > 0 && st.LastScoutRunAtMs > st.LastSentAtMs {
			retryGap := proactiveScoutRetryBaseWindow
			if halfGap := effectiveProactiveMinGap(cfg) / 2; halfGap < retryGap {
				retryGap = halfGap
			}
			if retryGap < 15*time.Minute {
				retryGap = 15 * time.Minute
			}
			if now.Sub(time.UnixMilli(st.LastScoutRunAtMs)) < retryGap {
				continue
			}
		}
		e.LaunchBotProactiveAsync(bot.ID, false)
	}
}

// LaunchBotProactiveAsync dispatches a background proactive pulse bound to the Engine's
// lifecycle context and WaitGroup so Engine.Stop() cancels and drains in-flight runs cleanly.
func (e *Engine) LaunchBotProactiveAsync(botID string, force bool) bool {
	e.mu.Lock()
	if e.stopped {
		e.mu.Unlock()
		return false
	}
	runCtx := e.engineCtx
	if runCtx == nil {
		runCtx = context.Background()
	}
	e.bgWG.Add(1)
	e.mu.Unlock()

	go func() {
		defer e.bgWG.Done()
		_, _ = e.RunBotProactivePulse(runCtx, botID, force)
	}()
	return true
}

// TriggerBotProactiveNow runs an explicit proactive pulse (typically triggered from Bot Profile card
// "试发一条" or via proactive_preview_now tool), bypassing Stage 0 quiet hours / cooldowns when force=true.
func (e *Engine) TriggerBotProactiveNow(ctx context.Context, botID string, force bool) (ProactiveTriggerResult, error) {
	return e.RunBotProactivePulse(ctx, botID, force)
}

func (e *Engine) findMainConvForBot(snap proto.WorkspaceSyncSnapshot, botID string) proto.BotConversation {
	for _, c := range snap.BotConversations {
		if c.BotID == botID && !strings.EqualFold(c.Kind, "GROUP") {
			return c
		}
	}
	return proto.BotConversation{}
}

func hasSource(sources []string, target string) bool {
	for _, s := range sources {
		if strings.EqualFold(strings.TrimSpace(s), target) {
			return true
		}
	}
	return false
}

func extractProactiveProposalJSON(raw string) (ProactiveScoutProposal, bool) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return ProactiveScoutProposal{}, false
	}
	// 1. Direct JSON object
	var direct ProactiveScoutProposal
	if strings.HasPrefix(trimmed, "{") && json.Unmarshal([]byte(trimmed), &direct) == nil {
		return direct, true
	}
	// 2. Fenced ```json { ... } ``` blocks (prefer the last valid block)
	if matches := proactiveCodeFenceRe.FindAllStringSubmatch(trimmed, -1); len(matches) > 0 {
		for i := len(matches) - 1; i >= 0; i-- {
			var p ProactiveScoutProposal
			if len(matches[i]) >= 2 && json.Unmarshal([]byte(strings.TrimSpace(matches[i][1])), &p) == nil {
				return p, true
			}
		}
	}
	// 3. Scan balanced top-level JSON objects from last to first (handles prose containing braces).
	var candidates []string
	depth := 0
	inStr := false
	esc := false
	start := -1
	for i := 0; i < len(trimmed); i++ {
		ch := trimmed[i]
		if inStr {
			if esc {
				esc = false
				continue
			}
			if ch == '\\' {
				esc = true
				continue
			}
			if ch == '"' {
				inStr = false
			}
			continue
		}
		switch ch {
		case '"':
			inStr = true
		case '{':
			if depth == 0 {
				start = i
			}
			depth++
		case '}':
			if depth > 0 {
				depth--
				if depth == 0 && start >= 0 {
					candidates = append(candidates, trimmed[start:i+1])
					start = -1
				}
			}
		}
	}
	for i := len(candidates) - 1; i >= 0; i-- {
		var p ProactiveScoutProposal
		if json.Unmarshal([]byte(candidates[i]), &p) == nil {
			if p.ShouldSend || strings.TrimSpace(p.Reason) != "" || strings.TrimSpace(p.Angle) != "" || strings.TrimSpace(p.Bucket) != "" {
				return p, true
			}
		}
	}
	return ProactiveScoutProposal{}, false
}

func buildProactiveWorkspaceBrief(ctx context.Context, workdir string) string {
	dir := strings.TrimSpace(workdir)
	if dir == "" {
		return ""
	}
	wctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	st := gitops.InspectRepoStatus(wctx, dir)
	if !st.IsRepo {
		return ""
	}
	var sb strings.Builder
	fmt.Fprintf(&sb, "- 仓库目录：%s（分支：%s，未提交改动：%d，领先远端：%d，落后远端：%d）\n",
		filepath.Base(st.RepoDir), st.Branch, st.DirtyCount, st.Ahead, st.Behind)
	cmd := exec.CommandContext(wctx, "git", "-C", st.RepoDir, "log", "-n", "4", "--pretty=format:%h %s (%cr)")
	if out, err := cmd.Output(); err == nil {
		lines := strings.Split(strings.TrimSpace(string(out)), "\n")
		if len(lines) > 0 && strings.TrimSpace(lines[0]) != "" {
			sb.WriteString("- 最近提交：\n")
			for _, ln := range lines {
				if t := strings.TrimSpace(ln); t != "" {
					fmt.Fprintf(&sb, "  * %s\n", truncateOneLine(t, 100))
				}
			}
		}
	}
	return strings.TrimSpace(sb.String())
}

func buildProactiveSessionsBrief(snap proto.WorkspaceSyncSnapshot, limit int) string {
	if len(snap.Sessions) == 0 || limit <= 0 {
		return ""
	}
	type sessItem struct {
		title   string
		updated int64
		snippet string
	}
	var items []sessItem
	for _, s := range snap.Sessions {
		if s.IsArchived || s.ParentSessionID != nil {
			continue
		}
		var lastUser string
		for i := len(s.Messages) - 1; i >= 0; i-- {
			if s.Messages[i].IsUser && strings.TrimSpace(s.Messages[i].Text) != "" {
				lastUser = truncateOneLine(s.Messages[i].Text, 80)
				break
			}
		}
		if strings.TrimSpace(s.Title) == "" && lastUser == "" {
			continue
		}
		items = append(items, sessItem{
			title:   strings.TrimSpace(s.Title),
			updated: s.UpdatedAtMs,
			snippet: lastUser,
		})
	}
	if len(items) == 0 {
		return ""
	}
	sort.Slice(items, func(i, j int) bool { return items[i].updated > items[j].updated })
	if len(items) > limit {
		items = items[:limit]
	}
	var sb strings.Builder
	for _, it := range items {
		if it.snippet != "" {
			fmt.Fprintf(&sb, "- 「%s」最近提问：%s\n", it.title, it.snippet)
		} else {
			fmt.Fprintf(&sb, "- 「%s」\n", it.title)
		}
	}
	return strings.TrimSpace(sb.String())
}

func proactiveTimeOfDayLabel(now time.Time) string {
	h := now.Hour()
	switch {
	case h >= 5 && h < 9:
		return "清晨"
	case h >= 9 && h < 12:
		return "上午"
	case h >= 12 && h < 14:
		return "中午"
	case h >= 14 && h < 18:
		return "下午"
	case h >= 18 && h < 22:
		return "傍晚/晚间"
	default:
		return "深夜"
	}
}

// RunBotProactivePulse executes the full Stage 0 -> Stage 1 (Scout) -> Stage 2 (Writer) pipeline.
func (e *Engine) RunBotProactivePulse(ctx context.Context, botID string, force bool) (ProactiveTriggerResult, error) {
	if safeIdentifier(botID) == "" {
		return ProactiveTriggerResult{Status: "无效的 Bot ID"}, fmt.Errorf("invalid botId")
	}
	if ctx != nil && ctx.Err() != nil {
		return ProactiveTriggerResult{Status: "已停止"}, ctx.Err()
	}

	e.proactiveMu.Lock()
	if e.proactiveInFlight == nil {
		e.proactiveInFlight = make(map[string]bool)
	}
	if e.proactiveInFlight[botID] {
		e.proactiveMu.Unlock()
		return ProactiveTriggerResult{Status: "主动消息正在生成中"}, nil
	}
	e.proactiveInFlight[botID] = true
	e.proactiveMu.Unlock()
	defer func() {
		e.proactiveMu.Lock()
		delete(e.proactiveInFlight, botID)
		e.proactiveMu.Unlock()
	}()

	now := time.Now()
	snap := e.store.Snapshot()
	bot, ok := e.findBotInSnap(snap, botID)
	if !ok {
		return ProactiveTriggerResult{Status: "未找到 Bot"}, fmt.Errorf("bot not found: %s", botID)
	}
	conv := e.findMainConvForBot(snap, bot.ID)

	e.proactiveMu.Lock()
	cfg := e.loadProactiveConfigLocked(bot)
	hist := e.loadProactiveHistoryLocked(bot.ID)
	st := e.loadProactiveStateLocked(bot.ID)
	if force {
		e.resetProactiveBackoffLocked(bot.ID)
		st = e.loadProactiveStateLocked(bot.ID)
	}
	e.proactiveMu.Unlock()

	allow, gateReason := evaluateProactiveGate(cfg, conv, hist, st, now, force)
	recordState := func(status string, sent bool, ranScout bool, ignored int, curHist []ProactiveHistoryEntry) {
		if ctx != nil && ctx.Err() != nil {
			return
		}
		e.proactiveMu.Lock()
		cur := e.loadProactiveStateLocked(bot.ID)
		cur.LastCheckAtMs = now.UnixMilli()
		if !force {
			cur.LastAutoCheckAtMs = now.UnixMilli()
		}
		if ranScout {
			cur.LastScoutRunAtMs = now.UnixMilli()
		}
		cur.LastStatus = status
		cur.ConsecutiveIgnored = ignored
		if ignored >= proactiveBackoffPauseThreshold && !force {
			cur.PausedByBackoff = true
		}
		if sent {
			cur.LastSentAtMs = now.UnixMilli()
			cur.PausedByBackoff = false
		}
		e.saveProactiveStateLocked(bot.ID, cur)
		lastSentMs := cur.LastSentAtMs
		e.proactiveMu.Unlock()

		todayCnt := countProactiveSentToday(curHist, now)
		if lm := latestProactiveHistoryMs(curHist); lm > lastSentMs {
			lastSentMs = lm
		}
		e.mirrorProactiveTelemetry(bot.ID, todayCnt, lastSentMs, status)
	}

	notifyManualFailure := func(status string) {
		if !force || (ctx != nil && ctx.Err() != nil) {
			return
		}
		e.store.BroadcastEnvelope(proto.RpcEnvelope{
			Type: proto.EventNotify,
			Notify: &proto.NotifyEvent{
				Kind:              "proactive_status",
				Title:             proto.StripMarkdownForNotification(bot.Name + " · 主动消息"),
				Body:              proto.FormatNotificationText(status, 90),
				TargetID:          conv.ID,
				TargetType:        "bot",
				SenderID:          bot.ID,
				SenderName:        proto.StripMarkdownForNotification(bot.Name),
				SenderAvatarStyle: bot.AvatarStyle,
				SenderAvatarColor: bot.AvatarColor,
				ConversationName:  proto.StripMarkdownForNotification(bot.Name),
				IsGroup:           false,
			},
			TimestampMs: time.Now().UnixMilli(),
		})
	}

	ignoredCount := countConsecutiveIgnoredSince(hist, st.BackoffResetAtMs, now)
	if !allow {
		recordState("跳过："+gateReason, false, false, ignoredCount, hist)
		notifyManualFailure(gateReason)
		return ProactiveTriggerResult{Sent: false, Status: gateReason}, nil
	}

	allowedBuckets := selectAllowedProactiveBuckets(cfg, hist, now, force)
	teamBrief := ""
	if isDispatcherBot(bot) && hasSource(cfg.Sources, "team_intel") {
		teamBrief = e.BuildTeamIntelBrief(bot, snap, 1800)
	}

	// Stage 1: Scout Evaluation
	proposal, scoutModelUsed, err := e.runProactiveScout(ctx, bot, conv, cfg, allowedBuckets, teamBrief, hist, snap, now, force)
	if err != nil {
		status := "侦察阶段失败：" + truncateOneLine(err.Error(), 80)
		recordState(status, false, true, ignoredCount, hist)
		notifyManualFailure(status)
		return ProactiveTriggerResult{Sent: false, Status: status, ScoutModel: scoutModelUsed}, err
	}

	// Deterministic Stage 1 Hard Gates
	if !proposal.ShouldSend {
		msg := "静默：暂无高价值话题"
		if strings.TrimSpace(proposal.Reason) != "" {
			msg = "静默：" + truncateOneLine(proposal.Reason, 70)
		}
		recordState(msg, false, true, ignoredCount, hist)
		notifyManualFailure(msg)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	normBucket, bucketAllowed := normalizeProactiveBucket(proposal.Bucket, allowedBuckets)
	if bucketAllowed {
		proposal.Bucket = normBucket
	} else if len(allowedBuckets) > 0 && (force || strings.TrimSpace(proposal.Angle) != "") {
		proposal.Bucket = allowedBuckets[0]
	} else {
		msg := "静默：选题类别不在当前允许范围 (" + proposal.Bucket + ")"
		recordState(msg, false, true, ignoredCount, hist)
		notifyManualFailure(msg)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	// If model set should_send=true with a substantive angle but omitted numeric score fields, treat as passing default.
	if proposal.UsefulnessScore == 0 && proposal.FunScore == 0 && strings.TrimSpace(proposal.Angle) != "" {
		proposal.UsefulnessScore = 6
	}
	minScore := 6
	if force {
		minScore = 4
	}
	if proposal.UsefulnessScore < minScore && proposal.FunScore < minScore {
		msg := fmt.Sprintf("静默：价值分未达标（实用=%d / 趣味=%d，需>=%d）", proposal.UsefulnessScore, proposal.FunScore, minScore)
		recordState(msg, false, true, ignoredCount, hist)
		notifyManualFailure(msg)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	if !force && isTopicRecentlyCovered(hist, proposal.TopicKey, now, proactiveTopicCooldownDuration) {
		msg := "静默：近 7 天已聊过同类话题 (" + truncateOneLine(proposal.TopicKey, 36) + ")"
		recordState(msg, false, true, ignoredCount, hist)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	if proposal.Bucket == proactiveBucketSerendipity && len(proposal.Evidence) == 0 && !force {
		if urls := proactiveURLRe.FindAllString(proposal.Angle, 3); len(urls) > 0 {
			proposal.Evidence = urls
		} else {
			msg := "静默：灵感火花缺少真实查证依据，已拦截防幻觉"
			recordState(msg, false, true, ignoredCount, hist)
			return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
		}
	}

	// Stage 2: Writer Composes Natural Message
	rawDraft, writerModelUsed, err := e.runProactiveWriter(ctx, bot, conv, cfg, proposal, teamBrief, snap, now)
	if err != nil || strings.TrimSpace(rawDraft) == "" {
		status := "成稿阶段未产出内容"
		if err != nil {
			status = "成稿失败：" + truncateOneLine(err.Error(), 80)
		}
		recordState(status, false, true, ignoredCount, hist)
		notifyManualFailure(status)
		return ProactiveTriggerResult{Sent: false, Status: status, ScoutModel: scoutModelUsed, WriterModel: writerModelUsed}, err
	}

	cleanedText, qCard, _ := extractInteractiveTags(rawDraft)
	cleanedText = strings.TrimSpace(cleanedText)
	if cleanedText == "" || strings.Contains(cleanedText, "[SILENT_OK]") {
		recordState("静默：成稿阶段主动放弃发送", false, true, ignoredCount, hist)
		notifyManualFailure("成稿阶段未找到足够具体的内容")
		return ProactiveTriggerResult{Sent: false, Status: "静默：成稿阶段主动放弃发送", ScoutModel: scoutModelUsed, WriterModel: writerModelUsed}, nil
	}

	nowMs := time.Now().UnixMilli()
	bubbleID := e.store.NextID("ba_pr")
	botIDCopy := bot.ID
	modCopy := writerModelUsed
	if modCopy == "" {
		modCopy = bot.Model
	}

	// Always append to main conversation messages (NEVER pollute an active SideChat sandbox).
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == conv.ID {
				c := d.BotConversations[i]
				c.Messages = append(c.Messages, proto.BotChatBubble{
					ID:             bubbleID,
					IsFromUser:     false,
					Text:           cleanedText,
					Timestamp:      "刚刚",
					SpeakerBotID:   &botIDCopy,
					EngineBadge:    &modCopy,
					DeliveryStatus: "REPLIED",
					QuestionCard:   qCard,
					ProactiveKind:  proposal.Bucket,
					CreatedAtMs:    nowMs,
				})
				c.LastTime = "刚刚"
				c.UpdatedAtMs = nowMs
				c.OrderSeq = e.store.NextBotOrderSeq()
				c.MessageSeq++
				store.BumpBotConvUnread(&c, nil, nil)
				d.BotConversations[i] = c
				return proto.DeltaPatch{BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	entry := ProactiveHistoryEntry{
		ID:              e.store.NextID("pr"),
		BubbleID:        bubbleID,
		BotID:           bot.ID,
		ConvID:          conv.ID,
		Kind:            proposal.Bucket,
		TopicKey:        truncateOneLine(proposal.TopicKey, 80),
		Summary:         truncateOneLine(cleanedText, 120),
		UsefulnessScore: proposal.UsefulnessScore,
		FunScore:        proposal.FunScore,
		Evidence:        proposal.Evidence,
		CreatedAtMs:     nowMs,
	}
	e.proactiveMu.Lock()
	latestHist := append(e.loadProactiveHistoryLocked(bot.ID), entry)
	_ = e.saveProactiveHistoryLocked(bot.ID, latestHist)
	e.proactiveMu.Unlock()

	sentStatus := "已发送 · " + proactiveKindLabel(proposal.Bucket)
	recordState(sentStatus, true, true, ignoredCount, latestHist)

	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:              "proactive_spark",
			Title:             proto.StripMarkdownForNotification(bot.Name + " · " + proactiveKindLabel(proposal.Bucket)),
			Body:              proto.FormatNotificationText(cleanedText, 90),
			TargetID:          conv.ID,
			TargetType:        "bot",
			SenderID:          bot.ID,
			SenderName:        proto.StripMarkdownForNotification(bot.Name),
			SenderAvatarStyle: bot.AvatarStyle,
			SenderAvatarColor: bot.AvatarColor,
			ConversationName:  proto.StripMarkdownForNotification(bot.Name),
			BubbleID:          bubbleID,
			IsGroup:           false,
		},
		TimestampMs: nowMs,
	})

	return ProactiveTriggerResult{
		Sent:        true,
		Kind:        proposal.Bucket,
		BubbleID:    bubbleID,
		TopicKey:    entry.TopicKey,
		Status:      sentStatus,
		ScoutModel:  scoutModelUsed,
		WriterModel: writerModelUsed,
	}, nil
}

func (e *Engine) buildProactiveScoutToolSpecs(tctx BotToolContext, sources []string) []providers.CustomToolSpec {
	perm := normalizeProactiveScoutPermission(tctx.Permission)
	tctx.Permission = perm
	allSpecs, _ := e.BuildBotToolSpecs(tctx)
	allowedNames := map[string]bool{}
	if hasSource(sources, "team_intel") && isDispatcherBot(tctx.Bot) {
		allowedNames["team_intel_overview"] = true
		allowedNames["team_memory_search"] = true
		allowedNames["team_conversation_read"] = true
	}
	if hasSource(sources, "memory") {
		allowedNames["memory_search"] = true
		if perm != "READ_ONLY" {
			allowedNames["memory_save"] = true
		}
	}
	if hasSource(sources, "workspace") {
		allowedNames["git_status"] = true
		allowedNames["gh_list_prs"] = true
		allowedNames["gh_list_issues"] = true
		allowedNames["workspace_rag_search"] = true
		if perm == "AUTO_EDIT" || perm == "APPROVAL" || perm == "FULL_ACCESS" {
			allowedNames["workspace_write_file"] = true
		}
		if perm == "APPROVAL" || perm == "FULL_ACCESS" {
			allowedNames["run_shell"] = true
		}
	}
	if hasSource(sources, "web") {
		allowedNames["web_search"] = true
	}
	if hasSource(sources, "macos_calendar") && runtime.GOOS == "darwin" {
		allowedNames["macos_local_tool"] = true
	}
	var out []providers.CustomToolSpec
	for _, s := range allSpecs {
		if !allowedNames[s.Name] {
			continue
		}
		if perm == "READ_ONLY" && (s.IsMutating || s.RequiresShell) {
			continue
		}
		if perm == "AUTO_EDIT" && s.RequiresShell {
			continue
		}
		out = append(out, s)
	}
	return out
}

func (e *Engine) runProactiveScout(
	ctx context.Context,
	bot proto.BotContact,
	conv proto.BotConversation,
	cfg ProactiveConfig,
	allowedBuckets []string,
	teamBrief string,
	hist []ProactiveHistoryEntry,
	snap proto.WorkspaceSyncSnapshot,
	now time.Time,
	force bool,
) (ProactiveScoutProposal, string, error) {
	e.mu.Lock()
	hook := e.proactiveScoutFn
	e.mu.Unlock()
	if hook != nil {
		return hook(ctx, bot, cfg, allowedBuckets, teamBrief, hist, force)
	}

	prov, model, eff, perm, fast := e.resolveProactiveScoutEngine(bot, cfg, snap)
	workdir := gitops.EnsureDirectoryExists(bot.WorkspacePath)
	toolCtx := BotToolContext{
		Bot:        bot,
		Conv:       conv,
		Workdir:    workdir,
		Permission: perm,
		Plugins:    snap.Plugins,
		Depth:      0,
	}
	scoutTools := e.buildProactiveScoutToolSpecs(toolCtx, cfg.Sources)
	todaySent := countProactiveSentToday(hist, now)
	dailyLimit := clampProactiveDailyLimit(cfg.DailyLimit)

	var sb strings.Builder
	roleLabel := strings.TrimSpace(bot.RoleTag)
	if roleLabel == "" {
		if isDispatcherBot(bot) {
			roleLabel = "CEO 总控助手"
		} else {
			roleLabel = "AI 协作助手"
		}
	}
	fmt.Fprintf(&sb, "你是「%s」（%s）的后台情报侦察员。当前时间：%s（%s）。今日主动消息进度：%d / %d 条。\n",
		bot.Name, roleLabel, now.Format("2006-01-02 15:04 (Mon)"), proactiveTimeOfDayLabel(now), todaySent, dailyLimit)
	sb.WriteString("你的职责：基于用户关注方向、工作区进展、长期记忆、团队动态或实时检索，找到一条**具体、真实、对用户当下有帮助或有启发**的主动消息切入点。\n")
	sb.WriteString("守则：\n")
	if force {
		sb.WriteString("1. 本次是用户手动点击「试发一条」，请务必基于真实上下文或调用一次 web_search 产出一个具体且有价值的切入点，设置 should_send=true（仍须完全基于真实事实，禁止编造）。\n")
	} else if dailyLimit >= 4 {
		sb.WriteString(fmt.Sprintf("1. 用户主动设置了较高频次（每天 %d 条，今日已发 %d 条），期待定时收到有干货、能推动进展或带来新启发的消息。只要能结合真实上下文或 web_search 找到与近 7 天不重复的新切入点，就积极输出 should_send=true；仅在确实完全无新角度时返回 should_send=false。\n", dailyLimit, todaySent))
	} else {
		sb.WriteString("1. 保持高信噪比：有具体线索、未闭环推进点或真凭实据的新鲜发现时输出 should_send=true；若完全没有新内容再输出 should_send=false。\n")
	}
	sb.WriteString("2. 绝不编造新闻、项目、链接或事实。若选 serendipity（灵感火花），先调用 web_search 查证真实新鲜来源，并在 evidence 中填写真实标题或 URL；如果当前环境无法联网搜索，改选 ceo_radar 或 memory_echo 并基于已有真实上下文切入。\n")
	sb.WriteString("3. 本轮允许选择的类别（bucket 必须取其一）：" + strings.Join(allowedBuckets, " | ") + "\n")
	sb.WriteString("   - ceo_radar：项目/工作区改动与风险提醒、跨 Bot 进展汇总、未收尾任务的下一步建议\n")
	sb.WriteString("   - memory_echo：从记忆/近期对话中翻出用户之前提过但没收尾的想法，给出具体推进建议或补充思路\n")
	sb.WriteString("   - serendipity：结合用户关注方向与技术栈，通过 web_search 挖一个新鲜实用的开源工具、技术动态或反直觉洞察\n")
	sb.WriteString("   - delight：结合近期进展的轻量阶段性复盘或让人会心一笑的小启发\n")

	if focus := normalizeProactiveFocus(cfg.Focus); focus != "" {
		fmt.Fprintf(&sb, "\n[用户明确指定的主动关注方向（最高优先级）]\n%s\n", focus)
	}
	if sp := strings.TrimSpace(bot.SoulPrompt); sp != "" {
		fmt.Fprintf(&sb, "\n[助手定位 SOUL.md]\n%s\n", truncateRunes(sp, 500))
	}
	if up := strings.TrimSpace(e.ReadUserProfileMD()); up != "" {
		fmt.Fprintf(&sb, "\n[全局用户画像 USER.md]\n%s\n", truncateRunes(up, 800))
	}
	if mm := strings.TrimSpace(bot.MemoryMarkdown); mm != "" {
		fmt.Fprintf(&sb, "\n[%s 长期记忆 MEMORY.md]\n%s\n", bot.Name, truncateRunes(mm, 800))
	}
	if teamBrief != "" {
		fmt.Fprintf(&sb, "\n[团队动态与跨助手记忆雷达]\n%s\n", teamBrief)
	} else if hasSource(cfg.Sources, "workspace") || hasSource(cfg.Sources, "memory") {
		if sessBrief := buildProactiveSessionsBrief(snap, 4); sessBrief != "" {
			fmt.Fprintf(&sb, "\n[用户近期活跃对话]\n%s\n", sessBrief)
		}
	}
	if hasSource(cfg.Sources, "workspace") {
		if wsBrief := buildProactiveWorkspaceBrief(ctx, workdir); wsBrief != "" {
			fmt.Fprintf(&sb, "\n[绑定工作区最新 Git 动态]\n%s\n", wsBrief)
		}
	}
	if strings.TrimSpace(cfg.NotesMarkdown) != "" {
		fmt.Fprintf(&sb, "\n[主动消息偏好与雷区 PROACTIVE.md]\n%s\n", truncateRunes(cfg.NotesMarkdown, 600))
	}
	// Recent main-chat snippets for context continuity.
	if len(conv.Messages) > 0 {
		start := len(conv.Messages) - 8
		if start < 0 {
			start = 0
		}
		fmt.Fprintf(&sb, "\n[%s 近期主对话摘要]\n", bot.Name)
		for _, m := range conv.Messages[start:] {
			if m.IsContextResetMarker || strings.TrimSpace(m.Text) == "" {
				continue
			}
			who := bot.Name
			if m.IsFromUser {
				who = "用户"
			}
			fmt.Fprintf(&sb, "- %s: %s\n", who, truncateOneLine(m.Text, 90))
		}
	}
	// Last 7-day history for topic deduplication.
	cutoff := now.Add(-proactiveTopicCooldownDuration).UnixMilli()
	var recentTopics []string
	for _, it := range hist {
		if it.CreatedAtMs >= cutoff {
			recentTopics = append(recentTopics, fmt.Sprintf("[%s] %s (%s)", it.Kind, it.TopicKey, it.Feedback))
		}
	}
	if len(recentTopics) > 0 {
		fmt.Fprintf(&sb, "\n[近 7 天已发主动话题（避免重复）]\n- %s\n", strings.Join(recentTopics, "\n- "))
	}

	sb.WriteString("\n最后请**只输出一段合法 JSON**（不要输出多余解释）：\n")
	sb.WriteString(`{"should_send": true, "bucket": "ceo_radar|memory_echo|serendipity|delight", "topic_key": "简短主题去重键", "usefulness_score": 1-10, "fun_score": 1-10, "evidence": ["查证依据或URL"], "angle": "准备给用户讲的核心发现与切入角度（100-260字）", "reason": "判断理由"}`)

	promptStr := sb.String()
	runScoutTurn := func(pProv, pModel, pEff, pPerm string, pFast bool, fallbackModel string) providers.TurnResult {
		sctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
		defer cancel()
		return providers.RunTurn(sctx, providers.TurnRequest{
			Provider:           pProv,
			Model:              pModel,
			ReasoningEffort:    pEff,
			Permission:         pPerm,
			FastMode:           pFast,
			SystemPrompt:       "你是高效的情报侦察与选题引擎。需要核实时可调用工具，最终只返回一段合法 JSON 对象。",
			Prompt:             promptStr,
			Workdir:            workdir,
			UploadsDir:         e.store.UploadsDir(),
			AllowFallback:      true,
			FallbackModel:      fallbackModel,
			MiloMCP:            e.miloBotMCPConfig(bot, conv, workdir, pPerm),
			ExternalMCPServers: e.externalMCPServersIfEnabled(snap.Plugins),
			CustomTools:        scoutTools,
			ExecuteCustomTool: func(tctx2 context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
				return e.ExecuteBotTool(tctx2, toolCtx, name, rawArgs)
			},
		}, providers.StreamCallbacks{})
	}

	res := runScoutTurn(prov, model, eff, perm, fast, bot.Model)
	// If the chosen lightweight Scout model errored out, automatically retry once using the Bot's own primary engine.
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" && (ctx == nil || ctx.Err() == nil) {
		pProv, pMod, pEff, _, pFast := resolveBotConvEngine(bot, conv, snap.ProviderSubscriptions, snap.ModelCatalog)
		if !strings.EqualFold(pProv, prov) || !strings.EqualFold(pMod, model) {
			retryRes := runScoutTurn(pProv, pMod, pEff, perm, pFast, bot.FallbackModel)
			if retryRes.Error == nil || strings.TrimSpace(retryRes.FullText) != "" {
				res = retryRes
				model = pMod
			}
		}
	}

	usedMod := model
	if res.ModelUsed != "" {
		usedMod = res.ModelUsed
	}
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" {
		return ProactiveScoutProposal{}, usedMod, res.Error
	}
	prop, parsed := extractProactiveProposalJSON(res.FullText)
	if !parsed {
		return ProactiveScoutProposal{ShouldSend: false, Reason: "侦察结果格式无法解析"}, usedMod, nil
	}
	return prop, usedMod, nil
}

func (e *Engine) runProactiveWriter(
	ctx context.Context,
	bot proto.BotContact,
	conv proto.BotConversation,
	cfg ProactiveConfig,
	proposal ProactiveScoutProposal,
	teamBrief string,
	snap proto.WorkspaceSyncSnapshot,
	now time.Time,
) (string, string, error) {
	e.mu.Lock()
	hook := e.proactiveWriterFn
	e.mu.Unlock()
	if hook != nil {
		return hook(ctx, bot, conv, cfg, proposal, teamBrief)
	}

	prov, model, eff, perm, fast := resolveBotConvEngine(bot, conv, snap.ProviderSubscriptions, snap.ModelCatalog)
	workdir := gitops.EnsureDirectoryExists(bot.WorkspacePath)
	sysPrompt := BuildBotSystemContext(BotPromptContext{
		Bot:                 bot,
		Conv:                conv,
		Workdir:             workdir,
		GitBranch:           gitops.CurrentBranch(workdir),
		EffectivePermission: perm,
		UserProfileMD:       e.ReadUserProfileMD(),
		TeamIntelBrief:      teamBrief,
		MemoryEnabled:       e.isPluginEnabled(snap.Plugins, "pl_memory"),
		Now:                 now,
	})

	personaDesc := "你作为用户专属搭档「" + bot.Name + "」"
	if isDispatcherBot(bot) {
		personaDesc = "你作为幕僚长「" + bot.Name + "」"
	} else if rt := strings.TrimSpace(bot.RoleTag); rt != "" {
		personaDesc = fmt.Sprintf("你作为「%s」（%s）", bot.Name, rt)
	}

	var wb strings.Builder
	fmt.Fprintf(&wb, "[主动消息成稿 · 类别：%s (%s) · %s]\n", proactiveKindLabel(proposal.Bucket), proposal.Bucket, proactiveTimeOfDayLabel(now))
	fmt.Fprintf(&wb, "核心选题：%s\n", proposal.TopicKey)
	fmt.Fprintf(&wb, "切入角度与素材：%s\n", proposal.Angle)
	if len(proposal.Evidence) > 0 {
		fmt.Fprintf(&wb, "已核实依据：\n- %s\n", strings.Join(proposal.Evidence, "\n- "))
	}
	if focus := normalizeProactiveFocus(cfg.Focus); focus != "" {
		fmt.Fprintf(&wb, "用户关注方向：%s\n", focus)
	}
	if strings.TrimSpace(cfg.NotesMarkdown) != "" {
		fmt.Fprintf(&wb, "\n用户偏好参考：\n%s\n", truncateRunes(cfg.NotesMarkdown, 450))
	}
	wb.WriteString("\n写作要求：\n")
	fmt.Fprintf(&wb, "1. 用%s自然、敏锐、直接给干货的口吻，像高段位搭档随手发来一条消息（3–6 句话，直奔重点、有具体信息量、不啰嗦）。\n", personaDesc)
	wb.WriteString("2. **严禁**加上「⏱ 主动巡检提醒」「早安！」「尊敬的用户」等机器人模板开头。\n")
	wb.WriteString("3. 给出明确的上下文/依据或可执行建议，有核实链接就自然附上。\n")
	wb.WriteString("4. 如适合给用户一个零摩擦的下一步，可在末尾附一行 `<milo_question>{\"question\":\"要怎么处理这条？\",\"options\":[\"展开聊聊\",\"帮我推进\",\"以后少推这类\"]}</milo_question>`（选项按实际语境精简为 2-3 个短语）。\n")

	wctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
	defer cancel()
	res := providers.RunTurn(wctx, providers.TurnRequest{
		Provider:        prov,
		Model:           model,
		ReasoningEffort: eff,
		Permission:      "READ_ONLY",
		FastMode:        fast,
		SystemPrompt:    sysPrompt,
		Prompt:          wb.String(),
		Workdir:         workdir,
		UploadsDir:      e.store.UploadsDir(),
		AllowFallback:   true,
		FallbackModel:   bot.FallbackModel,
	}, providers.StreamCallbacks{})

	usedMod := model
	if res.ModelUsed != "" {
		usedMod = res.ModelUsed
	}
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" {
		return "", usedMod, res.Error
	}
	return res.FullText, usedMod, nil
}

// ---------- Adaptive Feedback Loop (Reactions, Replies & Reads) ----------

// RecordProactiveReaction feeds user emoji reactions on a proactive bubble back into PROACTIVE.md
// and resets or increments adaptive backoff accordingly.
func (e *Engine) RecordProactiveReaction(botID, bubbleID, emoji string) {
	if safeIdentifier(botID) == "" || strings.TrimSpace(bubbleID) == "" {
		return
	}
	var sentiment string
	switch strings.TrimSpace(emoji) {
	case "👍", "❤️", "🔥", "🎉", "✅":
		sentiment = "positive"
	case "👎", "😕", "🤔":
		sentiment = "negative"
	default:
		return
	}

	e.proactiveMu.Lock()
	hist := e.loadProactiveHistoryLocked(botID)
	var matched *ProactiveHistoryEntry
	nowMs := time.Now().UnixMilli()
	for i := len(hist) - 1; i >= 0; i-- {
		if hist[i].BubbleID == bubbleID {
			hist[i].Feedback = sentiment
			hist[i].FeedbackAtMs = nowMs
			cp := hist[i]
			matched = &cp
			break
		}
	}
	if matched != nil {
		_ = e.saveProactiveHistoryLocked(botID, hist)
		if sentiment == "positive" {
			e.resetProactiveBackoffLocked(botID)
		}
	}
	e.proactiveMu.Unlock()

	if matched == nil {
		return
	}
	note := fmt.Sprintf("[%s] %s", proactiveKindLabel(matched.Kind), matched.TopicKey)
	if sentiment == "positive" {
		_, _ = e.UpdateBotProactiveConfig(botID, ProactiveUpdatePatch{AppendLike: note})
	} else {
		_, _ = e.UpdateBotProactiveConfig(botID, ProactiveUpdatePatch{AppendDislike: note})
	}
}

// RecordProactiveConvRead clears unread-based backoff when the user actively opens and reads the Bot's conversation.
func (e *Engine) RecordProactiveConvRead(convID string) {
	cid := strings.TrimSpace(convID)
	if cid == "" {
		return
	}
	var botID string
	e.store.Read(func(d *store.DiskState) {
		for _, c := range d.BotConversations {
			if c.ID == cid && !strings.EqualFold(c.Kind, "GROUP") {
				botID = c.BotID
				break
			}
		}
	})
	if safeIdentifier(botID) == "" {
		return
	}
	e.proactiveMu.Lock()
	e.resetProactiveBackoffLocked(botID)
	e.proactiveMu.Unlock()
}

// RecordProactiveUserReply is invoked whenever the user sends a message in a Bot's main conversation.
// It clears any backoff pause, marks an unanswered proactive bubble as replied, and captures
// explicit "少推这类" opt-out signals automatically.
func (e *Engine) RecordProactiveUserReply(botID, convID, replyText string) {
	if safeIdentifier(botID) == "" || strings.TrimSpace(convID) == "" {
		return
	}
	now := time.Now()
	nowMs := now.UnixMilli()
	lower := strings.ToLower(strings.TrimSpace(replyText))
	isNegativeCue := strings.Contains(lower, "少推这类") || strings.Contains(lower, "少发这类") ||
		strings.Contains(lower, "别推这类") || strings.Contains(lower, "不感兴趣") ||
		strings.Contains(lower, "less like this")

	e.proactiveMu.Lock()
	hist := e.loadProactiveHistoryLocked(botID)
	var negativeTopic *ProactiveHistoryEntry
	if len(hist) > 0 {
		last := &hist[len(hist)-1]
		if last.ConvID == convID && last.Feedback == "" {
			if isNegativeCue {
				last.Feedback = "negative"
				cp := *last
				negativeTopic = &cp
			} else {
				last.Feedback = "replied"
			}
			last.FeedbackAtMs = nowMs
			_ = e.saveProactiveHistoryLocked(botID, hist)
		}
	}
	if !isNegativeCue {
		e.resetProactiveBackoffLocked(botID)
	}
	e.proactiveMu.Unlock()

	if negativeTopic != nil {
		note := fmt.Sprintf("[%s] %s", proactiveKindLabel(negativeTopic.Kind), negativeTopic.TopicKey)
		_, _ = e.UpdateBotProactiveConfig(botID, ProactiveUpdatePatch{AppendDislike: note})
	}
}
