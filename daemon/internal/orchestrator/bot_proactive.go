package orchestrator

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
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

	defaultProactiveDailyLimit      = 2
	defaultProactiveQuietHours      = "22:30-08:30"
	defaultProactiveMinGapHours     = 4
	defaultProactiveIdleAfterChat   = 90
	maxProactiveHistoryEntries      = 120
	proactiveTopicCooldownDuration  = 7 * 24 * time.Hour
	proactiveDelightCooldown        = 7 * 24 * time.Hour
	proactiveIgnoreGraceWindow      = 6 * time.Hour
	proactiveBackoffSlowThreshold   = 2
	proactiveBackoffPauseThreshold  = 4
	proactiveHeartbeatIntervalMins  = 30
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
	MinGapHours      int      `json:"minGapHours"`                // 1..24 (default 4)
	IdleAfterChatMin int      `json:"idleAfterChatMin"`           // 0..720 (default 90)
	Sources          []string `json:"sources"`                    // team_intel, memory, workspace, web, macos_calendar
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
	LastSentAtMs       int64  `json:"lastSentAtMs,omitempty"`
	LastStatus         string `json:"lastStatus,omitempty"`
	ConsecutiveIgnored int    `json:"consecutiveIgnored,omitempty"`
	PausedByBackoff    bool   `json:"pausedByBackoff,omitempty"`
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
		MinGapHours:      defaultProactiveMinGapHours,
		IdleAfterChatMin: defaultProactiveIdleAfterChat,
		Sources:          normalizeProactiveSources(nil, disp),
		NotesMarkdown:    defaultProactiveNotesMarkdown(disp),
	}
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
	fmt.Fprintf(&sb, "min_gap_hours: %d\n", clampProactiveMinGap(cfg.MinGapHours))
	fmt.Fprintf(&sb, "idle_after_chat_min: %d\n", clampProactiveIdleMin(cfg.IdleAfterChatMin))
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
	changed := fileMissing && (strings.TrimSpace(bot.ProactiveMode) != "" || bot.ProactiveDailyLimit > 0 || strings.TrimSpace(bot.ProactiveScoutModel) != "" || strings.TrimSpace(bot.ProactiveScoutEffort) != "" || strings.TrimSpace(bot.ProactiveScoutPermission) != "" || bot.ProactiveScoutFastMode || strings.TrimSpace(bot.ProactiveQuietHours) != "")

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
	if changed {
		_ = e.saveProactiveConfigLocked(bot.ID, cfg)
		// Turning proactive back on or adjusting budget resets a previous backoff pause.
		if cfg.Mode != proactiveModeOff {
			st := e.loadProactiveStateLocked(bot.ID)
			if st.PausedByBackoff {
				st.PausedByBackoff = false
				st.ConsecutiveIgnored = 0
				e.saveProactiveStateLocked(bot.ID, st)
			}
		}
	}
	e.proactiveMu.Unlock()
}

// GetBotProactiveConfigView returns the full proactive configuration, live counters, and recent history.
func (e *Engine) GetBotProactiveConfigView(botID string) (ProactiveConfigView, error) {
	snap := e.store.Snapshot()
	bot, ok := e.findBotInSnap(snap, botID)
	if !ok {
		return ProactiveConfigView{}, fmt.Errorf("bot not found: %s", botID)
	}
	now := time.Now()
	e.proactiveMu.Lock()
	cfg := e.loadProactiveConfigLocked(bot)
	hist := e.loadProactiveHistoryLocked(bot.ID)
	st := e.loadProactiveStateLocked(bot.ID)
	e.proactiveMu.Unlock()

	_, scoutMod, _, _, _ := e.resolveProactiveScoutEngine(bot, cfg, snap)
	todaySent := countProactiveSentToday(hist, now)
	ignored := countConsecutiveIgnored(hist, now)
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
	snap := e.store.Snapshot()
	bot, ok := e.findBotInSnap(snap, botID)
	if !ok {
		return ProactiveConfigView{}, fmt.Errorf("bot not found: %s", botID)
	}
	disp := isDispatcherBot(bot)

	e.proactiveMu.Lock()
	cfg := e.loadProactiveConfigLocked(bot)
	if patch.Mode != nil {
		cfg.Mode = normalizeProactiveMode(*patch.Mode, cfg.Mode)
	}
	if patch.DailyLimit != nil {
		cfg.DailyLimit = clampProactiveDailyLimit(*patch.DailyLimit)
	}
	if patch.ScoutProvider != nil {
		cfg.ScoutProvider = strings.TrimSpace(*patch.ScoutProvider)
	}
	if patch.ScoutModel != nil {
		cfg.ScoutModel = strings.TrimSpace(*patch.ScoutModel)
		if cfg.ScoutModel == "" {
			cfg.ScoutProvider = ""
		}
	}
	if patch.ScoutEffort != nil {
		cfg.ScoutEffort = normalizeProactiveScoutEffort(*patch.ScoutEffort)
	}
	if patch.ScoutPermission != nil {
		cfg.ScoutPermission = normalizeProactiveScoutPermission(*patch.ScoutPermission)
	}
	if patch.ScoutFastMode != nil {
		cfg.ScoutFastMode = *patch.ScoutFastMode
	}
	if patch.QuietHours != nil {
		cfg.QuietHours = normalizeQuietHours(*patch.QuietHours)
	}
	if patch.MinGapHours != nil {
		cfg.MinGapHours = clampProactiveMinGap(*patch.MinGapHours)
	}
	if patch.IdleAfterChatMin != nil {
		cfg.IdleAfterChatMin = clampProactiveIdleMin(*patch.IdleAfterChatMin)
	}
	if patch.SourcesSet || len(patch.Sources) > 0 {
		cfg.Sources = normalizeProactiveSources(patch.Sources, disp)
	}
	if patch.NotesMarkdown != nil {
		cleanNotes := strings.TrimSpace(*patch.NotesMarkdown)
		if cleanNotes != "" {
			cfg.NotesMarkdown = cleanNotes
		}
	}
	if like := strings.TrimSpace(patch.AppendLike); like != "" {
		cfg.NotesMarkdown = appendProactiveNoteBullet(cfg.NotesMarkdown, "喜欢收到的内容", like)
	}
	if dislike := strings.TrimSpace(patch.AppendDislike); dislike != "" {
		cfg.NotesMarkdown = appendProactiveNoteBullet(cfg.NotesMarkdown, "尽量少发 / 雷区", dislike)
	}

	err := e.saveProactiveConfigLocked(bot.ID, cfg)
	if err == nil && cfg.Mode != proactiveModeOff {
		st := e.loadProactiveStateLocked(bot.ID)
		if st.PausedByBackoff {
			st.PausedByBackoff = false
			st.ConsecutiveIgnored = 0
			e.saveProactiveStateLocked(bot.ID, st)
		}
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
	ignored := 0
	for i := len(hist) - 1; i >= 0; i-- {
		it := hist[i]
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
		return false, "已关闭主动脉搏"
	}
	if conv.IsMuted {
		return false, "会话已静音"
	}
	if isWithinQuietHours(cfg.QuietHours, now) {
		return false, "当前处于免打扰时段 (" + cfg.QuietHours + ")"
	}

	ignored := countConsecutiveIgnored(hist, now)
	if st.PausedByBackoff || ignored >= proactiveBackoffPauseThreshold {
		return false, fmt.Sprintf("连续 %d 条未互动，已自动静默休眠（下次对话自动恢复）", ignored)
	}

	effDailyLimit := clampProactiveDailyLimit(cfg.DailyLimit)
	effMinGap := time.Duration(clampProactiveMinGap(cfg.MinGapHours)) * time.Hour
	if ignored >= proactiveBackoffSlowThreshold {
		if effDailyLimit > 1 {
			effDailyLimit = 1
		}
		if effMinGap < 24*time.Hour {
			effMinGap = 24 * time.Hour
		}
	}

	todaySent := countProactiveSentToday(hist, now)
	if todaySent >= effDailyLimit {
		return false, fmt.Sprintf("今日主动配额已满 (%d/%d)", todaySent, effDailyLimit)
	}
	if len(hist) > 0 {
		lastSent := time.UnixMilli(hist[len(hist)-1].CreatedAtMs)
		if now.Sub(lastSent) < effMinGap {
			return false, fmt.Sprintf("距上次主动消息不足 %d 小时", int(effMinGap.Hours()))
		}
	}
	if idleMin := clampProactiveIdleMin(cfg.IdleAfterChatMin); idleMin > 0 {
		if lastUser := lastUserInteractionMs(conv); lastUser > 0 {
			if now.Sub(time.UnixMilli(lastUser)) < time.Duration(idleMin)*time.Minute {
				return false, fmt.Sprintf("用户刚刚互动过（<%d分钟）", idleMin)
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

	// 2. Auto Fast: pick an enabled, authenticated lightweight model if available.
	liveProv := make(map[string]bool)
	for _, sub := range snap.ProviderSubscriptions {
		if sub.IsEnabled && (sub.Installed || sub.Authenticated || sub.HasAPIKey) {
			liveProv[strings.ToLower(strings.TrimSpace(sub.Provider))] = true
		}
	}
	// Prefer a fast model from the Bot's own provider first, then any live provider.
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

func (e *Engine) tickBotProactivePulse(prevTick, now time.Time, snap proto.WorkspaceSyncSnapshot) {
	if !e.isPluginEnabled(snap.Plugins, "pl_bot_schedule") {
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
		// Prevent firing more than once within 25 minutes on automatic ticks.
		if st.LastCheckAtMs > 0 && now.Sub(time.UnixMilli(st.LastCheckAtMs)) < 25*time.Minute {
			continue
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
		return ProactiveTriggerResult{Status: "主动脉搏已在执行中"}, nil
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
	e.proactiveMu.Unlock()

	allow, gateReason := evaluateProactiveGate(cfg, conv, hist, st, now, force)
	recordState := func(status string, sent bool, ignored int) {
		if ctx != nil && ctx.Err() != nil {
			return
		}
		e.proactiveMu.Lock()
		cur := e.loadProactiveStateLocked(bot.ID)
		cur.LastCheckAtMs = now.UnixMilli()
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
		e.proactiveMu.Unlock()
	}

	ignoredCount := countConsecutiveIgnored(hist, now)
	if !allow {
		recordState("跳过："+gateReason, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: gateReason}, nil
	}

	allowedBuckets := selectAllowedProactiveBuckets(cfg, hist, now, force)
	teamBrief := ""
	if isDispatcherBot(bot) && hasSource(cfg.Sources, "team_intel") {
		teamBrief = e.BuildTeamIntelBrief(bot, snap, 1800)
	}

	// Stage 1: Read-Only Scout Evaluation
	proposal, scoutModelUsed, err := e.runProactiveScout(ctx, bot, conv, cfg, allowedBuckets, teamBrief, hist, snap, now, force)
	if err != nil {
		status := "侦察阶段失败：" + truncateOneLine(err.Error(), 80)
		recordState(status, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: status, ScoutModel: scoutModelUsed}, err
	}

	// Deterministic Stage 1 Hard Gates
	proposal.Bucket = strings.ToLower(strings.TrimSpace(proposal.Bucket))
	if !proposal.ShouldSend {
		msg := "静默：暂无高价值话题"
		if strings.TrimSpace(proposal.Reason) != "" {
			msg = "静默：" + truncateOneLine(proposal.Reason, 70)
		}
		recordState(msg, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	bucketAllowed := false
	for _, b := range allowedBuckets {
		if b == proposal.Bucket {
			bucketAllowed = true
			break
		}
	}
	if !bucketAllowed {
		if len(allowedBuckets) > 0 && force {
			proposal.Bucket = allowedBuckets[0]
		} else {
			msg := "静默：选题类别不在当前允许范围 (" + proposal.Bucket + ")"
			recordState(msg, false, ignoredCount)
			return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
		}
	}
	minScore := 7
	if force {
		minScore = 5
	}
	if proposal.UsefulnessScore < minScore && proposal.FunScore < minScore {
		msg := fmt.Sprintf("静默：价值分未达标（实用=%d / 趣味=%d，需>=%d）", proposal.UsefulnessScore, proposal.FunScore, minScore)
		recordState(msg, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	if !force && isTopicRecentlyCovered(hist, proposal.TopicKey, now, proactiveTopicCooldownDuration) {
		msg := "静默：近 7 天已聊过同类话题 (" + truncateOneLine(proposal.TopicKey, 36) + ")"
		recordState(msg, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}
	if proposal.Bucket == proactiveBucketSerendipity && len(proposal.Evidence) == 0 && !force {
		msg := "静默：灵感火花缺少真实查证依据，已拦截防幻觉"
		recordState(msg, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: msg, ScoutModel: scoutModelUsed}, nil
	}

	// Stage 2: CEO Writer Composes Natural Message
	rawDraft, writerModelUsed, err := e.runProactiveWriter(ctx, bot, conv, cfg, proposal, teamBrief, snap, now)
	if err != nil || strings.TrimSpace(rawDraft) == "" {
		status := "成稿阶段未产出内容"
		if err != nil {
			status = "成稿失败：" + truncateOneLine(err.Error(), 80)
		}
		recordState(status, false, ignoredCount)
		return ProactiveTriggerResult{Sent: false, Status: status, ScoutModel: scoutModelUsed, WriterModel: writerModelUsed}, err
	}

	cleanedText, qCard, _ := extractInteractiveTags(rawDraft)
	cleanedText = strings.TrimSpace(cleanedText)
	if cleanedText == "" || strings.Contains(cleanedText, "[SILENT_OK]") {
		recordState("静默：成稿阶段主动放弃发送", false, ignoredCount)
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

	recordState("已发送 · "+proactiveKindLabel(proposal.Bucket), true, ignoredCount)

	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:     "proactive_spark",
			Title:    proto.StripMarkdownForNotification(bot.Name + " · " + proactiveKindLabel(proposal.Bucket)),
			Body:     proto.FormatNotificationText(cleanedText, 90),
			TargetID: conv.ID,
		},
		TimestampMs: nowMs,
	})

	return ProactiveTriggerResult{
		Sent:        true,
		Kind:        proposal.Bucket,
		BubbleID:    bubbleID,
		TopicKey:    entry.TopicKey,
		Status:      "已发送 · " + proactiveKindLabel(proposal.Bucket),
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

	var sb strings.Builder
	fmt.Fprintf(&sb, "你是「%s」的后台只读情报侦察员（Stage 1 Scout）。当前时间：%s。\n", bot.Name, now.Format("2006-01-02 15:04 (Mon)"))
	sb.WriteString("你的职责：结合全局团队情报、长期记忆与允许的只读工具，判断现在是否有一条**真正有用或真正有趣**、值得主动发给用户的消息。\n")
	sb.WriteString("严格守则：\n")
	sb.WriteString("1. 宁缺毋滥！没有高价值发现或新鲜增量时，直接输出 {\"should_send\": false, \"reason\": \"...\"}。\n")
	sb.WriteString("2. 绝不编造新闻、项目、链接或事实。若选 serendipity（灵感火花），必须先用 web_search 查证真实新鲜来源并在 evidence 中填写真实标题/URL。\n")
	sb.WriteString("3. 本轮允许选择的类别（bucket 必须取其一）：" + strings.Join(allowedBuckets, " | ") + "\n")
	sb.WriteString("   - ceo_radar：跨 Bot 冲突预警、未闭环项目/PR 提醒、整合多线发现给决策建议\n")
	sb.WriteString("   - memory_echo：从全员记忆/对话捞出 3–14 天前用户随口提过但没收尾的念头并补查进展\n")
	sb.WriteString("   - serendipity：结合用户技术栈/兴趣，联网挖一个真正新鲜、反直觉、有来源依据的开源工具/洞察/趣闻\n")
	sb.WriteString("   - delight：低频轻量里程碑复盘或趣味小彩蛋\n")
	if force {
		sb.WriteString("4. 注意：本次是用户手动点击「试发一条」，请尽量基于真实上下文或一次 web_search 找到一个最有质量、最贴合用户胃口的切入点（仍须严格基于真实事实，禁止编造）。\n")
	}

	if up := strings.TrimSpace(e.ReadUserProfileMD()); up != "" {
		fmt.Fprintf(&sb, "\n[全局用户画像 USER.md]\n%s\n", truncateRunes(up, 900))
	}
	if mm := strings.TrimSpace(bot.MemoryMarkdown); mm != "" {
		fmt.Fprintf(&sb, "\n[幕僚长自身 MEMORY.md]\n%s\n", truncateRunes(mm, 900))
	}
	if teamBrief != "" {
		fmt.Fprintf(&sb, "\n[CEO 全域团队动态与记忆雷达]\n%s\n", teamBrief)
	}
	if strings.TrimSpace(cfg.NotesMarkdown) != "" {
		fmt.Fprintf(&sb, "\n[用户主动消息偏好 PROACTIVE.md]\n%s\n", truncateRunes(cfg.NotesMarkdown, 700))
	}
	// Recent main-chat snippets for context continuity.
	if len(conv.Messages) > 0 {
		start := len(conv.Messages) - 8
		if start < 0 {
			start = 0
		}
		sb.WriteString("\n[幕僚长近期主对话摘要]\n")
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
		fmt.Fprintf(&sb, "\n[近 7 天已发主动话题（禁止重复）]\n- %s\n", strings.Join(recentTopics, "\n- "))
	}

	sb.WriteString("\n最后请**只输出一段合法 JSON**（不要 Markdown 代码块以外多余解释）：\n")
	sb.WriteString(`{"should_send": true/false, "bucket": "ceo_radar|memory_echo|serendipity|delight", "topic_key": "简短主题去重键", "usefulness_score": 1-10, "fun_score": 1-10, "evidence": ["查证依据或URL"], "angle": "准备给用户讲的核心发现与切入角度（100-260字）", "reason": "判断理由"}`)

	sctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
	defer cancel()
	res := providers.RunTurn(sctx, providers.TurnRequest{
		Provider:        prov,
		Model:           model,
		ReasoningEffort: eff,
		Permission:      perm,
		FastMode:        fast,
		SystemPrompt:    "你是严格的情报侦察与选题打分引擎。必要时调用允许的侦察工具核实事实，最终只返回合法 JSON 对象。",
		Prompt:          sb.String(),
		Workdir:         workdir,
		UploadsDir:      e.store.UploadsDir(),
		AllowFallback:   false,
		CustomTools:     scoutTools,
		ExecuteCustomTool: func(tctx2 context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			return e.ExecuteBotTool(tctx2, toolCtx, name, rawArgs)
		},
	}, providers.StreamCallbacks{})

	usedMod := model
	if res.ModelUsed != "" {
		usedMod = res.ModelUsed
	}
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" {
		return ProactiveScoutProposal{}, usedMod, res.Error
	}
	raw := strings.TrimSpace(res.FullText)
	if m := jsonBlockRe.FindString(raw); m != "" {
		raw = m
	}
	var prop ProactiveScoutProposal
	if err := json.Unmarshal([]byte(raw), &prop); err != nil {
		return ProactiveScoutProposal{ShouldSend: false, Reason: "Scout JSON 解析失败"}, usedMod, nil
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

	var wb strings.Builder
	fmt.Fprintf(&wb, "[主动脉搏成稿指令 · 类别：%s (%s)]\n", proactiveKindLabel(proposal.Bucket), proposal.Bucket)
	fmt.Fprintf(&wb, "核心选题：%s\n", proposal.TopicKey)
	fmt.Fprintf(&wb, "切入角度与素材：%s\n", proposal.Angle)
	if len(proposal.Evidence) > 0 {
		fmt.Fprintf(&wb, "已核实依据：\n- %s\n", strings.Join(proposal.Evidence, "\n- "))
	}
	if strings.TrimSpace(cfg.NotesMarkdown) != "" {
		fmt.Fprintf(&wb, "\n用户偏好参考：\n%s\n", truncateRunes(cfg.NotesMarkdown, 500))
	}
	wb.WriteString("\n写作要求：\n")
	wb.WriteString("1. 用你作为幕僚长（CEO 总控）自然、敏锐、偶尔带点克制幽默的口吻，像高段位搭档随手发来一条微信消息（3–6 句话，信息密度高、不啰嗦）。\n")
	wb.WriteString("2. **严禁**加上「⏱ 主动巡检提醒」「早安！」「尊敬的用户」等机器人模板开头。\n")
	wb.WriteString("3. 如果有核实过的链接或具体队友/项目线索，自然融入正文，不要硬凑。\n")
	wb.WriteString("4. 如适合给用户一个零摩擦的下一步，可在末尾附一行 `<milo_question>{\"question\":\"要怎么处理这条？\",\"options\":[\"展开聊聊\",\"帮我推进\",\"以后少推这类\"]}</milo_question>`（选项按实际语境精简为 2-3 个短语）。\n")
	wb.WriteString("5. 如果审视素材后觉得其实不够有价值或像水字数，直接仅回复 `[SILENT_OK]`。\n")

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
		AllowFallback:   false,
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

// ---------- Adaptive Feedback Loop (Reactions & Replies) ----------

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
			st := e.loadProactiveStateLocked(botID)
			st.PausedByBackoff = false
			st.ConsecutiveIgnored = 0
			e.saveProactiveStateLocked(botID, st)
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

// RecordProactiveUserReply is invoked whenever the user sends a message in a Bot's main conversation.
// It clears any backoff pause, marks an unanswered recent proactive bubble as replied, and captures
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
	st := e.loadProactiveStateLocked(botID)
	if st.PausedByBackoff || st.ConsecutiveIgnored > 0 {
		st.PausedByBackoff = false
		st.ConsecutiveIgnored = 0
		e.saveProactiveStateLocked(botID, st)
	}
	hist := e.loadProactiveHistoryLocked(botID)
	var negativeTopic *ProactiveHistoryEntry
	if len(hist) > 0 {
		last := &hist[len(hist)-1]
		if last.ConvID == convID && last.Feedback == "" && now.Sub(time.UnixMilli(last.CreatedAtMs)) <= 24*time.Hour {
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
	e.proactiveMu.Unlock()

	if negativeTopic != nil {
		note := fmt.Sprintf("[%s] %s", proactiveKindLabel(negativeTopic.Kind), negativeTopic.TopicKey)
		_, _ = e.UpdateBotProactiveConfig(botID, ProactiveUpdatePatch{AppendDislike: note})
	}
}
