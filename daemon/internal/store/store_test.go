package store

import (
	"encoding/json"
	"os"
	"path/filepath"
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
