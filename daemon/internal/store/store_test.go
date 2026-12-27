package store

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

func TestStoreStateHashConsistency(t *testing.T) {
	s, err := New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}
	snap1 := s.Snapshot()
	if snap1.StateHash == "" {
		t.Fatal("expected non-empty initial StateHash")
	}
	s.MutateAndEmit("sessionUpsert", func(d *DiskState) proto.DeltaPatch {
		d.Sessions[0].Title = "Mutated Title"
		cp := d.Sessions[0]
		return proto.DeltaPatch{Session: &cp}
	})
	snap2 := s.Snapshot()
	if snap2.StateHash == snap1.StateHash {
		t.Fatalf("expected StateHash to update on session mutation, remained %s", snap1.StateHash)
	}
	if snap2.Rev != snap1.Rev+1 {
		t.Fatalf("expected Rev=%d got %d", snap1.Rev+1, snap2.Rev)
	}
}

func BenchmarkSnapshot(b *testing.B) {
	s, err := New(b.TempDir(), 18787, "")
	if err != nil {
		b.Fatal(err)
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		snap := s.Snapshot()
		if snap.StateHash == "" {
			b.Fatal("empty hash")
		}
	}
}

func BenchmarkBroadcastEnvelope0Subs(b *testing.B) {
	s, err := New(b.TempDir(), 18787, "")
	if err != nil {
		b.Fatal(err)
	}
	env := proto.RpcEnvelope{
		Type: proto.EventSyncDelta,
		Delta: &proto.DeltaPatch{
			Kind:       "messageChunk",
			SessionID:  "sess_home",
			TextAppend: "delta payload",
		},
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		s.BroadcastEnvelope(env)
	}
}

func BenchmarkMutateMessageChunk(b *testing.B) {
	s, err := New(b.TempDir(), 18787, "")
	if err != nil {
		b.Fatal(err)
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		s.MutateAndEmit("messageChunk", func(d *DiskState) proto.DeltaPatch {
			return proto.DeltaPatch{
				Kind:       "messageChunk",
				SessionID:  "sess_home",
				MessageID:  "m_1",
				TextAppend: "chunk ",
			}
		})
	}
}

func TestSanitizeSessionReplayDuplicatesChainedAndShortSafety(t *testing.T) {
	t1 := strings.Repeat("这是第一轮关于 iOS 开发的完整详细介绍内容，说明证书和费用结构。", 2)
	t2 := strings.Repeat("这是第二轮针对苹果抽成政策和欧盟 DMA 规则的补充分析回答。", 2)
	t3 := strings.Repeat("这是第三轮进一步对比 App Store 审核流程与企业分发的说明。", 2)
	t4 := strings.Repeat("这是第四轮总结跨平台部署策略与合规注意要点的新增回复。", 2)

	th1 := strings.Repeat("First turn chain-of-thought reasoning trace analysis.", 2)
	th2 := strings.Repeat("Second turn fresh reasoning after resume policy shift.", 2)
	th3 := strings.Repeat("Third turn comparison thought trace details.", 2)

	dir := t.TempDir()
	disk := DiskState{
		ServerID:   "srv_test_sanitize",
		HMACSecret: "sec_12345",
		Rev:        10,
		Sessions: []proto.ChatSession{
			{
				ID:           "sess_chained",
				Title:        "Chained Replay",
				ProviderName: "Antigravity",
				ModelName:    "Gemini 4 Neon",
				Messages: []proto.ChatMessage{
					{ID: "u1", IsUser: true, Text: "Q1"},
					{
						ID: "a1", IsUser: false, Text: t1, ThinkingText: th1,
						ProcessSteps: []proto.BotProcessStep{
							{UID: "step_1", Title: "Read"},
							{UID: "agy_thought_usage", Title: "Usage"},
						},
					},
					{ID: "u2", IsUser: true, Text: "Q2"},
					{
						ID: "a2", IsUser: false, Text: t1 + t2, ThinkingText: th1 + th2,
						ProcessSteps: []proto.BotProcessStep{
							{UID: "step_1", Title: "Read"},
							{UID: "step_2", Title: "Bash"},
							{UID: "agy_thought_usage", Title: "Usage"},
						},
					},
					{ID: "u3", IsUser: true, Text: "Q3"},
					{
						ID: "a3", IsUser: false, Text: t1 + t2 + "\n" + t3, ThinkingText: th1 + th2 + th3,
						ProcessSteps: []proto.BotProcessStep{
							{UID: "step_1", Title: "Read"},
							{UID: "step_2", Title: "Bash"},
							{UID: "step_3", Title: "Grep"},
						},
					},
					{ID: "u4", IsUser: true, Text: "Q4"},
					{
						ID: "a4", IsUser: false, Text: t1 + t2 + "\n" + t3 + t4, ThinkingText: th1 + th2 + th3,
						ProcessSteps: []proto.BotProcessStep{
							{UID: "step_1", Title: "Read"},
							{UID: "step_2", Title: "Bash"},
							{UID: "step_3", Title: "Grep"},
						},
					},
				},
			},
			{
				ID:           "sess_short_ok",
				Title:        "Short Opening Safety",
				ProviderName: "ChatGPT",
				ModelName:    "GPT-6.2",
				Messages: []proto.ChatMessage{
					{ID: "su1", IsUser: true, Text: "Hi"},
					{ID: "sa1", IsUser: false, Text: "好的，没问题。"},
					{ID: "su2", IsUser: true, Text: "Again"},
					{ID: "sa2", IsUser: false, Text: "好的，没问题。下面继续展开第二个问题。"},
				},
			},
		},
	}
	raw, err := json.MarshalIndent(disk, "", "  ")
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), raw, 0o600); err != nil {
		t.Fatal(err)
	}

	s, err := New(dir, 18787, "")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}
	snap := s.Snapshot()
	if snap.Rev != 11 {
		t.Fatalf("expected sanitized Rev=11, got %d", snap.Rev)
	}
	if len(snap.Sessions) != 2 {
		t.Fatalf("expected 2 sessions, got %d", len(snap.Sessions))
	}
	chained := snap.Sessions[0]
	wantTexts := []string{t1, t2, t3, t4}
	asstIdx := 0
	for _, m := range chained.Messages {
		if m.IsUser {
			continue
		}
		if m.Text != wantTexts[asstIdx] {
			t.Fatalf("turn %d text mismatch:\ngot:  %q\nwant: %q", asstIdx+1, m.Text, wantTexts[asstIdx])
		}
		asstIdx++
	}
	if chained.Messages[3].ThinkingText != th2 {
		t.Fatalf("expected turn 2 thinking %q, got %q", th2, chained.Messages[3].ThinkingText)
	}
	if chained.Messages[5].ThinkingText != th3 {
		t.Fatalf("expected turn 3 thinking %q, got %q", th3, chained.Messages[5].ThinkingText)
	}
	if chained.Messages[7].ThinkingText != "" {
		t.Fatalf("expected turn 4 identical replayed thinking cleared, got %q", chained.Messages[7].ThinkingText)
	}
	if len(chained.Messages[3].ProcessSteps) != 2 || chained.Messages[3].ProcessSteps[0].UID != "step_2" || chained.Messages[3].ProcessSteps[1].UID != "agy_thought_usage" {
		t.Fatalf("expected turn 2 steps [step_2, agy_thought_usage], got %+v", chained.Messages[3].ProcessSteps)
	}
	if len(chained.Messages[5].ProcessSteps) != 1 || chained.Messages[5].ProcessSteps[0].UID != "step_3" {
		t.Fatalf("expected turn 3 step [step_3], got %+v", chained.Messages[5].ProcessSteps)
	}
	if len(chained.Messages[7].ProcessSteps) != 0 {
		t.Fatalf("expected turn 4 duplicate steps stripped, got %+v", chained.Messages[7].ProcessSteps)
	}

	shortSess := snap.Sessions[1]
	if shortSess.Messages[3].Text != "好的，没问题。下面继续展开第二个问题。" {
		t.Fatalf("expected short opening (<40 runes) untouched, got %q", shortSess.Messages[3].Text)
	}
	if SanitizeSessionReplayDuplicates(&shortSess) {
		t.Fatalf("expected SanitizeSessionReplayDuplicates false for short opening")
	}

	// Trailing whitespace after a <40-rune thinking opening must never fool trimmedLeading40Runes,
	// and a large 60-message / 510-step clean session must hit the O(M + S) fast path cleanly.
	paddedShort := proto.ChatSession{
		ID: "sess_short_padded_spaces",
		Messages: []proto.ChatMessage{
			{ID: "u1", IsUser: true, Text: "q1"},
			{ID: "a1", IsUser: false, Text: "短回复" + strings.Repeat(" ", 80), ThinkingText: "短思考" + strings.Repeat(" ", 80)},
			{ID: "u2", IsUser: true, Text: "q2"},
			{ID: "a2", IsUser: false, Text: "短回复 继续展开结论", ThinkingText: "短思考" + strings.Repeat(" ", 80)},
		},
	}
	if SanitizeSessionReplayDuplicates(&paddedShort) {
		t.Fatalf("expected false for <40-rune thinking padded with trailing spaces")
	}

	bigClean := proto.ChatSession{
		ID:       "sess_big_clean_fast",
		Messages: make([]proto.ChatMessage, 0, 60),
	}
	for turn := 0; turn < 30; turn++ {
		bigClean.Messages = append(bigClean.Messages, proto.ChatMessage{
			ID:     "u_" + strconv.Itoa(turn),
			IsUser: true,
			Text:   "Question",
		})
		steps := make([]proto.BotProcessStep, 17)
		for si := range steps {
			steps[si] = proto.BotProcessStep{
				UID:       "tu_" + strconv.Itoa(turn) + "_" + strconv.Itoa(si),
				Title:     "Read file",
				OutputLog: strings.Repeat("output line\n", 40),
			}
		}
		bigClean.Messages = append(bigClean.Messages, proto.ChatMessage{
			ID:           "a_" + strconv.Itoa(turn),
			IsUser:       false,
			Text:         "Turn " + strconv.Itoa(turn) + " " + strings.Repeat("x", 2000),
			ThinkingText: "Distinct turn-" + strconv.Itoa(turn) + " reasoning prefix exceeding forty runes easily: " + strings.Repeat("t", 3000),
			ProcessSteps: steps,
		})
	}
	if SanitizeSessionReplayDuplicates(&bigClean) {
		t.Fatalf("expected SanitizeSessionReplayDuplicates false for clean large session")
	}
}

func TestBuildCompactOfferDeduplicatesTailscaleAndOmitsLoopback(t *testing.T) {
	info := proto.HostInfo{
		ServerID:      "srv_test_qr_compact",
		Name:          "Demo Mac",
		OSKind:        "MACOS",
		HostPublicKey: "dGVzdC1wdWJrZXktMzItYnl0ZXM=",
		Endpoints: []string{
			"ws://192.168.1.41:8787/ws",
			"ws://100.64.0.68:8787/ws",
			"ws://127.0.0.1:8787/ws",
		},
		TailscaleEndpoints: []string{
			"ws://100.64.0.68:8787/ws",
		},
	}
	offer, uri := buildCompactOffer(info, "test-secret", 10*time.Minute)
	if len(offer.Endpoints) != 1 || offer.Endpoints[0] != "ws://192.168.1.41:8787/ws" {
		t.Fatalf("expected only deduplicated LAN endpoint, got %v", offer.Endpoints)
	}
	if len(offer.TailscaleEndpoints) != 1 || offer.TailscaleEndpoints[0] != "ws://100.64.0.68:8787/ws" {
		t.Fatalf("expected Tailscale endpoint preserved, got %v", offer.TailscaleEndpoints)
	}
	if strings.Contains(uri, "127.0.0.1") {
		t.Fatalf("expected loopback omitted from offer URI: %s", uri)
	}

	// Loopback-only fallback must still keep 127.0.0.1 when no other reachable address exists.
	loopOnly := proto.HostInfo{
		ServerID:      "srv_loop",
		Name:          "Loop Host",
		HostPublicKey: "dGVzdC1wdWJrZXktMzItYnl0ZXM=",
		Endpoints:     []string{"ws://127.0.0.1:8787/ws"},
	}
	offerLoop, _ := buildCompactOffer(loopOnly, "test-secret", 10*time.Minute)
	if len(offerLoop.Endpoints) != 1 || offerLoop.Endpoints[0] != "ws://127.0.0.1:8787/ws" {
		t.Fatalf("expected loopback fallback when no LAN/TS/Tunnel exists, got %v", offerLoop.Endpoints)
	}
}

func TestBotMemoryNeverMirroredIntoWorkspaceAndCleansLegacyMirror(t *testing.T) {
	dataDir := t.TempDir()
	wsDir := t.TempDir()
	botID := "bot_colab_test"

	// Seed a legacy workspace mirror file from an older daemon version.
	legacyDir := filepath.Join(wsDir, ".milo", "bots", botID)
	if err := os.MkdirAll(legacyDir, 0o755); err != nil {
		t.Fatal(err)
	}
	legacyMemPath := filepath.Join(legacyDir, "MEMORY.md")
	if err := os.WriteFile(legacyMemPath, []byte("# MEMORY.md\n- colab_grabber.py legacy mirror\n"), 0o644); err != nil {
		t.Fatal(err)
	}

	s, err := New(dataDir, 18787, "")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}
	bot := proto.BotContact{
		ID:             botID,
		Name:           "colab抢机专员",
		WorkspacePath:  wsDir,
		SoulPrompt:     "负责抢 Colab GPU",
		MemoryMarkdown: "# MEMORY.md\n- colab_grabber.py private secret memory\n",
	}
	s.MutateAndEmit("botUpsert", func(d *DiskState) proto.DeltaPatch {
		d.Bots = append(d.Bots, bot)
		cp := bot
		return proto.DeltaPatch{Bot: &cp}
	})
	s.SyncBotFiles(bot)

	// 1. Private store ~/.milo/bots/<id>/MEMORY.md MUST exist with the bot's memory.
	privMemPath := filepath.Join(dataDir, "bots", botID, "MEMORY.md")
	rawPriv, err := os.ReadFile(privMemPath)
	if err != nil {
		t.Fatalf("expected private bot MEMORY.md at %s: %v", privMemPath, err)
	}
	if !strings.Contains(string(rawPriv), "colab_grabber.py private secret memory") {
		t.Fatalf("unexpected private MEMORY.md content: %q", string(rawPriv))
	}

	// 2. Shared workspace legacy mirror MUST have been cleaned up and NOT recreated.
	if _, err := os.Stat(legacyMemPath); err == nil {
		t.Fatalf("SECURITY VIOLATION: bot MEMORY.md still present in shared workspace: %s", legacyMemPath)
	}

	// 3. External edit to private ~/.milo/bots/<id>/MEMORY.md syncs back cleanly;
	//    a rogue file in <workspace>/.milo/bots/<id>/MEMORY.md is ignored.
	_ = os.MkdirAll(legacyDir, 0o755)
	_ = os.WriteFile(legacyMemPath, []byte("# MEMORY.md\n- rogue workspace override\n"), 0o644)
	if _, synced := s.SyncBotFilesFromDisk(botID); synced {
		t.Fatalf("expected SyncBotFilesFromDisk to ignore shared workspace mirror")
	}
	updatedMem := "# MEMORY.md\n- updated via private file\n"
	if err := os.WriteFile(privMemPath, []byte(updatedMem), 0o600); err != nil {
		t.Fatal(err)
	}
	refreshed, synced := s.SyncBotFilesFromDisk(botID)
	if !synced || !strings.Contains(refreshed.MemoryMarkdown, "updated via private file") {
		t.Fatalf("expected SyncBotFilesFromDisk to import private MEMORY.md change, synced=%v mem=%q", synced, refreshed.MemoryMarkdown)
	}
}

type captureSubscriber struct {
	frames [][]byte
}

func (c *captureSubscriber) SendBytes(b []byte) {
	cp := make([]byte, len(b))
	copy(cp, b)
	c.frames = append(c.frames, cp)
}

func TestBroadcastEnvelopeSanitizesNotifyMarkdown(t *testing.T) {
	s, err := New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}
	sub := &captureSubscriber{}
	s.AddSubscriber(sub)
	defer s.RemoveSubscriber(sub)

	origNotify := &proto.NotifyEvent{
		Kind:     "task_complete",
		Title:    "**幕僚长** 已回复",
		Body:     "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：\n\n### 📋 全员进度",
		TargetID: "bconv_1",
	}
	s.BroadcastEnvelope(proto.RpcEnvelope{
		Type:   proto.EventNotify,
		Notify: origNotify,
	})

	if len(sub.frames) != 1 {
		t.Fatalf("expected 1 broadcast frame, got %d", len(sub.frames))
	}
	var decoded proto.RpcEnvelope
	if err := json.Unmarshal(sub.frames[0], &decoded); err != nil {
		t.Fatalf("unmarshal frame: %v", err)
	}
	if decoded.Notify == nil {
		t.Fatalf("expected notify payload")
	}
	if decoded.Notify.Title != "幕僚长 已回复" {
		t.Fatalf("unexpected sanitized title: %q", decoded.Notify.Title)
	}
	wantBody := "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 全员进度"
	if decoded.Notify.Body != wantBody {
		t.Fatalf("unexpected sanitized body:\n got: %q\nwant: %q", decoded.Notify.Body, wantBody)
	}
	// Ensure BroadcastEnvelope does not mutate caller's pointer.
	if origNotify.Title != "**幕僚长** 已回复" {
		t.Fatalf("BroadcastEnvelope mutated caller NotifyEvent pointer")
	}
}

func TestBroadcastNotifySanitizesSenderAndPreservesRoutingMetadata(t *testing.T) {
	s, err := New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("New store: %v", err)
	}
	sub := &captureSubscriber{}
	s.AddSubscriber(sub)
	defer s.RemoveSubscriber(sub)

	origNotify := &proto.NotifyEvent{
		Kind:              "task_complete",
		Title:             "**研发组** · **小狐狸**",
		Body:              "**小狐狸**: 已完成 [部署报告](https://example.com/r)",
		TargetID:          "bconv_group_1",
		TargetType:        "bot",
		SenderID:          "bot_fox",
		SenderName:        "**小狐狸**",
		SenderAvatarStyle: "KITSUNE_FOX",
		SenderAvatarColor: "#EA580C",
		ConversationName:  "## **研发组**",
		TopicID:           "topic_release",
		SideChatID:        "",
		BubbleID:          "bb_99",
		ProjectID:         "proj_1",
		IsGroup:           true,
	}
	s.BroadcastEnvelope(proto.RpcEnvelope{
		Type:   proto.EventNotify,
		Notify: origNotify,
	})

	if len(sub.frames) != 1 {
		t.Fatalf("expected 1 broadcast frame, got %d", len(sub.frames))
	}
	var decoded proto.RpcEnvelope
	if err := json.Unmarshal(sub.frames[0], &decoded); err != nil {
		t.Fatalf("unmarshal frame: %v", err)
	}
	n := decoded.Notify
	if n == nil {
		t.Fatalf("expected decoded notify payload")
	}
	if n.SenderName != "小狐狸" || n.ConversationName != "研发组" {
		t.Fatalf("expected sanitized sender/conversation names, got sender=%q conv=%q", n.SenderName, n.ConversationName)
	}
	if n.TargetType != "bot" || n.TargetID != "bconv_group_1" || n.SenderID != "bot_fox" ||
		n.SenderAvatarStyle != "KITSUNE_FOX" || n.SenderAvatarColor != "#EA580C" ||
		n.TopicID != "topic_release" || n.BubbleID != "bb_99" || n.ProjectID != "proj_1" || !n.IsGroup {
		t.Fatalf("routing/avatar metadata lost during broadcast: %+v", n)
	}
	if origNotify.SenderName != "**小狐狸**" || origNotify.ConversationName != "## **研发组**" {
		t.Fatalf("BroadcastEnvelope mutated caller NotifyEvent sender/conversation fields")
	}
}

func TestLegacyStateBackfillsMissingDefaultPlugins(t *testing.T) {
	dir := t.TempDir()
	// Simulate an older state.json saved before pl_bot_schedule was introduced, with pl_rag explicitly disabled.
	legacy := DiskState{
		ServerID: "srv_legacy",
		Rev:      5,
		Plugins: []proto.PluginItem{
			{ID: "pl_rag", Name: "本地知识库", IsEnabled: false},
			{ID: "pl_memory", Name: "长期记忆", IsEnabled: true},
		},
	}
	raw, err := json.Marshal(legacy)
	if err != nil {
		t.Fatalf("marshal legacy state: %v", err)
	}
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), raw, 0o600); err != nil {
		t.Fatalf("write legacy workspace_state.json: %v", err)
	}

	s, err := New(dir, 0, "")
	if err != nil {
		t.Fatalf("New store: %v", err)
	}
	snap := s.Snapshot()
	var foundSchedule, foundRag bool
	for _, pl := range snap.Plugins {
		if pl.ID == "pl_bot_schedule" {
			foundSchedule = true
			if !pl.IsEnabled {
				t.Fatalf("expected backfilled pl_bot_schedule to be enabled")
			}
		}
		if pl.ID == "pl_rag" {
			foundRag = true
			if pl.IsEnabled {
				t.Fatalf("expected user's explicit disabled pl_rag preference to be preserved")
			}
		}
	}
	if !foundSchedule || !foundRag {
		t.Fatalf("missing expected plugins after backfill: schedule=%v rag=%v plugins=%+v", foundSchedule, foundRag, snap.Plugins)
	}
}

func TestRecordProviderUsagePeriodAggregation(t *testing.T) {
	dir := t.TempDir()
	s, err := New(dir, 0, "")
	if err != nil {
		t.Fatalf("New store: %v", err)
	}
	s.MutateAndEmit("seedSubs", func(d *DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "DeepSeek", PlanLabel: "API", Authenticated: true, IsEnabled: true},
		}
		return proto.DeltaPatch{ProviderSubscriptions: d.ProviderSubscriptions}
	})
	s.RecordProviderUsage("DeepSeek", "deepseek-chat", 1_000_000, 500_000, false, false)

	statsMap := s.ProviderUsageStatsMap(time.Now())
	ds, ok := statsMap["DeepSeek"]
	if !ok {
		t.Fatalf("expected DeepSeek usage stats")
	}
	if ds.Today.Tokens != 1_500_000 || ds.Week.Tokens != 1_500_000 || ds.Month.Tokens != 1_500_000 || ds.Total.Tokens != 1_500_000 {
		t.Fatalf("unexpected DeepSeek token buckets: %+v", ds)
	}
	if ds.Today.CostUSD <= 0 {
		t.Fatalf("expected positive USD cost for DeepSeek, got %+v", ds)
	}
	snap := s.Snapshot()
	if len(snap.ProviderSubscriptions) != 1 || snap.ProviderSubscriptions[0].UsageStats == nil {
		t.Fatalf("expected live UsageStats propagated onto ProviderSubscription: %+v", snap.ProviderSubscriptions)
	}
	if snap.ProviderSubscriptions[0].UsageStats.Month.Tokens != 1_500_000 {
		t.Fatalf("expected subscription month tokens 1500000, got %+v", snap.ProviderSubscriptions[0].UsageStats)
	}
}

func TestHydrateClearsStaleGroupSessionOverridesButKeepsDirectOverrides(t *testing.T) {
	dir := t.TempDir()
	ovrProv := "Antigravity"
	ovrModel := "Gemini 4 Hydrogen"
	ovrEff := "HIGH"
	ovrPerm := "FULL_ACCESS"
	ovrFast := true
	legacy := DiskState{
		ServerID: "srv_grp_ovr",
		Rev:      3,
		BotConversations: []proto.BotConversation{
			{
				ID:                        "bconv_grp",
				BotID:                     "bot_a",
				Kind:                      "GROUP",
				MemberBotIDs:              []string{"bot_a", "bot_b"},
				SessionProviderOverride:   &ovrProv,
				SessionModelOverride:      &ovrModel,
				SessionEffortOverride:     &ovrEff,
				SessionPermissionOverride: &ovrPerm,
				SessionFastModeOverride:   &ovrFast,
			},
			{
				ID:                      "bconv_direct",
				BotID:                   "bot_a",
				Kind:                    "DIRECT",
				SessionProviderOverride: &ovrProv,
				SessionModelOverride:    &ovrModel,
			},
		},
	}
	raw, err := json.Marshal(legacy)
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), raw, 0o600); err != nil {
		t.Fatalf("write state: %v", err)
	}

	s, err := New(dir, 0, "")
	if err != nil {
		t.Fatalf("New store: %v", err)
	}
	byID := map[string]proto.BotConversation{}
	for _, c := range s.Snapshot().BotConversations {
		byID[c.ID] = c
	}
	grp := byID["bconv_grp"]
	if grp.SessionProviderOverride != nil || grp.SessionModelOverride != nil ||
		grp.SessionEffortOverride != nil || grp.SessionPermissionOverride != nil ||
		grp.SessionFastModeOverride != nil {
		t.Fatalf("expected GROUP session overrides cleared on hydrate, got %+v", grp)
	}
	dirConv := byID["bconv_direct"]
	if dirConv.SessionModelOverride == nil || *dirConv.SessionModelOverride != ovrModel {
		t.Fatalf("expected DIRECT session model override preserved, got %+v", dirConv.SessionModelOverride)
	}
}

func TestChiefSeedAndLegacyTitleMigration(t *testing.T) {
	// 1. Fresh store seeds bconv_chief_main and bot_chief with "幕僚长" (never "幕僚长总控")
	freshDir := t.TempDir()
	fresh, err := New(freshDir, 0, "")
	if err != nil {
		t.Fatalf("New fresh store: %v", err)
	}
	snap := fresh.Snapshot()
	var chiefBot *proto.BotContact
	for i := range snap.Bots {
		if snap.Bots[i].ID == "bot_chief" {
			chiefBot = &snap.Bots[i]
			break
		}
	}
	if chiefBot == nil || chiefBot.Name != "幕僚长" {
		t.Fatalf("expected seeded bot_chief name 幕僚长, got %+v", chiefBot)
	}
	var chiefConv *proto.BotConversation
	for i := range snap.BotConversations {
		if snap.BotConversations[i].ID == "bconv_chief_main" {
			chiefConv = &snap.BotConversations[i]
			break
		}
	}
	if chiefConv == nil || chiefConv.Title != "幕僚长" {
		t.Fatalf("expected seeded bconv_chief_main title 幕僚长, got %+v", chiefConv)
	}

	// 2. Hydrating legacy disk state migrates non-custom "幕僚长总控" / "幕僚长 · 总控" -> "幕僚长"
	//    while preserving user-customized titles (HasCustomTitle: true).
	legacyDir := t.TempDir()
	legacy := DiskState{
		ServerID: "srv_chief_mig",
		Rev:      5,
		Bots: []proto.BotContact{
			{
				ID:       "bot_chief",
				Name:     "幕僚长总控",
				RoleKind: "DISPATCHER",
			},
			{
				ID:       "bot_chief_2",
				Name:     "幕僚长 · 总控",
				RoleKind: "DISPATCHER",
			},
		},
		BotConversations: []proto.BotConversation{
			{
				ID:             "bconv_chief_main",
				BotID:          "bot_chief",
				Title:          "幕僚长总控",
				Kind:           "DISPATCHER",
				HasCustomTitle: false,
			},
			{
				ID:             "bconv_chief_custom",
				BotID:          "bot_chief",
				Title:          "幕僚长总控",
				Kind:           "DISPATCHER",
				HasCustomTitle: true,
			},
		},
	}
	raw, err := json.Marshal(legacy)
	if err != nil {
		t.Fatalf("marshal legacy state: %v", err)
	}
	if err := os.WriteFile(filepath.Join(legacyDir, "workspace_state.json"), raw, 0o600); err != nil {
		t.Fatalf("write legacy state: %v", err)
	}

	migrated, err := New(legacyDir, 0, "")
	if err != nil {
		t.Fatalf("New migrated store: %v", err)
	}
	msnap := migrated.Snapshot()
	if msnap.Rev <= legacy.Rev {
		t.Fatalf("expected migration to bump Rev above %d, got %d", legacy.Rev, msnap.Rev)
	}
	botByID := map[string]proto.BotContact{}
	for _, b := range msnap.Bots {
		botByID[b.ID] = b
	}
	if botByID["bot_chief"].Name != "幕僚长" {
		t.Fatalf("expected bot_chief migrated to 幕僚长, got %q", botByID["bot_chief"].Name)
	}
	if botByID["bot_chief_2"].Name != "幕僚长" {
		t.Fatalf("expected bot_chief_2 migrated to 幕僚长, got %q", botByID["bot_chief_2"].Name)
	}
	convByID := map[string]proto.BotConversation{}
	for _, c := range msnap.BotConversations {
		convByID[c.ID] = c
	}
	if convByID["bconv_chief_main"].Title != "幕僚长" {
		t.Fatalf("expected non-custom bconv_chief_main migrated to 幕僚长, got %q", convByID["bconv_chief_main"].Title)
	}
	if convByID["bconv_chief_custom"].Title != "幕僚长总控" {
		t.Fatalf("expected custom-titled conversation preserved, got %q", convByID["bconv_chief_custom"].Title)
	}
}

func TestSanitizeRunawayInlineURLsHeals390KBUnclosedGroundingRedirectAndPreservesCodeFences(t *testing.T) {
	runawayLoop := strings.Repeat("FnB", 131_000) // 393,000 bytes
	rawMsg := "参考来源：[Alpha](https://example.com/report) ｜ [TIKR](https://vertexaisearch.cloud.google.com/grounding-api-redirect/AUZIYQGFLG-" +
		runawayLoop + "\n\n截至台北时间 **2026-12-23 21:18**，核心指标保持稳健。\n```bash\ncurl \"https://internal.example.com/" +
		strings.Repeat("a", 3000) + "\"\n```"

	cleaned, changed := SanitizeRunawayInlineURLs(rawMsg)
	if !changed {
		t.Fatalf("expected runaway 393KB grounding URL to be sanitized")
	}
	if strings.Contains(cleaned, "FnBFnBFnB") {
		t.Fatalf("expected runaway FnB loop removed, still present (len=%d)", len(cleaned))
	}
	if !strings.Contains(cleaned, "[Alpha](https://example.com/report) ｜ TIKR\n\n截至台北时间 **2026-12-23 21:18**") {
		t.Fatalf("expected normal link, collapsed TIKR label, and trailing prose preserved, got: %q", cleaned[:min(len(cleaned), 240)])
	}
	if !strings.Contains(cleaned, strings.Repeat("a", 3000)) {
		t.Fatalf("expected fenced code block >2KB URL preserved verbatim")
	}

	// Verify Store hydrate heals a 1-message BotConversation and increments MessageSeq so connected phones resync.
	dir := t.TempDir()
	legacy := DiskState{
		ServerID: "srv_runaway_heal",
		BotConversations: []proto.BotConversation{
			{
				ID:         "bconv_xtan",
				BotID:      "bot_xtan",
				Kind:       "DIRECT",
				MessageSeq: 41,
				Messages: []proto.BotChatBubble{
					{
						ID:             "ba_130_runaway",
						IsFromUser:     false,
						Text:           rawMsg,
						DeliveryStatus: "REPLIED",
						CreatedAtMs:    1798031900832,
					},
				},
			},
		},
	}
	rawBytes, err := json.Marshal(legacy)
	if err != nil {
		t.Fatalf("marshal: %v", err)
	}
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), rawBytes, 0o600); err != nil {
		t.Fatalf("write: %v", err)
	}
	s, err := New(dir, 0, "")
	if err != nil {
		t.Fatalf("New store: %v", err)
	}
	snap := s.Snapshot()
	if len(snap.BotConversations) != 1 {
		t.Fatalf("expected 1 bot conversation, got %d", len(snap.BotConversations))
	}
	healed := snap.BotConversations[0]
	if healed.MessageSeq != 42 {
		t.Fatalf("expected MessageSeq bumped from 41 to 42 on runaway URL heal, got %d", healed.MessageSeq)
	}
	if strings.Contains(healed.Messages[0].Text, "FnBFnBFnB") {
		t.Fatalf("expected hydrated BotConversation bubble healed on startup")
	}
}
