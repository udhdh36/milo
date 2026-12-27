package orchestrator

import (
	"fmt"
	"math"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestFindScopedBotBubblePtrInPlace(t *testing.T) {
	tpID := "tp_1"
	scID := "sc_1"

	// Main messages
	conv := proto.BotConversation{
		ID:   "bc_1",
		Kind: "DIRECT",
		Messages: []proto.BotChatBubble{
			{ID: "b1", Text: "first"},
			{ID: "b2", Text: "second"},
		},
		SideChats: []proto.BotSideChat{
			{ID: scID, Messages: []proto.BotChatBubble{{ID: "sb1", Text: "side"}}},
		},
	}
	if p := findScopedBotBubblePtr(&conv, nil, nil, "b2"); p == nil {
		t.Fatal("expected main bubble b2")
	} else {
		p.Text += "!"
	}
	if conv.Messages[1].Text != "second!" {
		t.Fatalf("expected in-place main mutation, got %q", conv.Messages[1].Text)
	}
	if p := findScopedBotBubblePtr(&conv, nil, &scID, "sb1"); p == nil {
		t.Fatal("expected side chat bubble sb1")
	} else {
		p.ThinkingText += "ok"
	}
	if conv.SideChats[0].Messages[0].ThinkingText != "ok" {
		t.Fatalf("expected in-place side chat mutation")
	}

	// Group topic
	grp := proto.BotConversation{
		ID:   "bc_grp",
		Kind: "GROUP",
		Topics: []proto.BotGroupTopic{
			{ID: tpID, Messages: []proto.BotChatBubble{{ID: "tb1", Text: "topic"}}},
		},
	}
	if p := findScopedBotBubblePtr(&grp, &tpID, nil, "tb1"); p == nil {
		t.Fatal("expected topic bubble tb1")
	} else {
		p.Text += "_updated"
	}
	if grp.Topics[0].Messages[0].Text != "topic_updated" {
		t.Fatalf("expected in-place topic mutation")
	}
}

func TestArchiveBM25CacheParityAndInvalidation(t *testing.T) {
	st, err := store.New(t.TempDir(), 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	eng := New(st)

	entries := []ArchiveMemoryEntry{
		{ID: "1", Section: "项目决策", Text: "Go daemon 使用零外部依赖标准库架构", Weight: 1.0},
		{ID: "2", Section: "避坑指南", Text: "WebSocket E2EE 升级必须保证发送序号严格递增", Weight: 0.9},
		{ID: "3", Section: "偏好", Text: "回复简洁明了优先给可执行结论", Weight: 0.8},
	}
	eng.appendArchiveEntries("bot_bm25", entries)

	docs := make([]string, len(entries))
	for i, it := range entries {
		docs[i] = it.Section + " " + it.Text
	}
	query := "WebSocket E2EE 发送序号"
	refScores := bm25ScoreDocs(query, docs)

	eng.memoryMu.Lock()
	idx1 := eng.loadArchiveBM25Locked("bot_bm25")
	idx2 := eng.loadArchiveBM25Locked("bot_bm25")
	cachedScores := scoreArchiveBM25(query, idx2)
	eng.memoryMu.Unlock()

	if idx1 != idx2 {
		t.Fatalf("expected second loadArchiveBM25Locked call to return cached BM25 index pointer")
	}
	if len(cachedScores) != len(refScores) {
		t.Fatalf("score len mismatch: %d vs %d", len(cachedScores), len(refScores))
	}
	for i := range refScores {
		if math.Abs(cachedScores[i]-refScores[i]) > 1e-9 {
			t.Fatalf("BM25 score[%d] mismatch: cached=%v ref=%v", i, cachedScores[i], refScores[i])
		}
	}

	// Appending a new entry must invalidate the cache cleanly.
	eng.appendArchiveEntries("bot_bm25", []ArchiveMemoryEntry{
		{ID: "4", Section: "新决策", Text: "SQLite WAL 模式开启并发读优化", Weight: 1.0},
	})
	recalled := eng.RecallRelevantArchiveMemories("bot_bm25", "SQLite WAL 并发读", 3)
	if len(recalled) == 0 || recalled[0] != "SQLite WAL 模式开启并发读优化" {
		t.Fatalf("expected newly appended entry after cache invalidation, got %+v", recalled)
	}
}

func TestRecommendTeammatesWithPrecomputedCardsParity(t *testing.T) {
	st, err := store.New(t.TempDir(), 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	eng := New(st)

	snap := st.Snapshot()
	if len(snap.Bots) < 2 {
		t.Skip("seed state has fewer than 2 bots")
	}
	caller := snap.Bots[0]
	prompt := "请帮我修复 Go daemon 的 WebSocket 并发 bug 并补充单元测试"

	cards := eng.BuildTeammateCapabilityCards(caller, snap)
	r1 := eng.RecommendTeammatesForTask(caller, prompt, snap)
	r2 := eng.RecommendTeammatesForTaskWithCards(caller, prompt, snap, cards)

	if r1.Topology != r2.Topology || len(r1.Candidates) != len(r2.Candidates) {
		t.Fatalf("RecommendTeammatesForTaskWithCards diverged: %+v vs %+v", r1, r2)
	}
	for i := range r1.Candidates {
		if r1.Candidates[i].Card.ID != r2.Candidates[i].Card.ID || fmt.Sprintf("%.3f", r1.Candidates[i].Score) != fmt.Sprintf("%.3f", r2.Candidates[i].Score) {
			t.Fatalf("candidate[%d] mismatch: %+v vs %+v", i, r1.Candidates[i], r2.Candidates[i])
		}
	}
}

func TestSessionDeltaCoalescerLeadingEdgeZeroTTFT(t *testing.T) {
	st, err := store.New(t.TempDir(), 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	st.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID:       "sess_ttft",
			Title:    "TTFT Test",
			Messages: []proto.ChatMessage{{ID: "m_asst", IsUser: false, Text: ""}},
		}
		d.Sessions = append(d.Sessions, sess)
		cp := store.CloneSession(sess)
		return proto.DeltaPatch{Session: &cp}
	})

	c := newSessionDeltaCoalescer(st, "sess_ttft", "m_asst")
	defer c.CloseAndFlush()

	// Leading-edge first token must flush synchronously (0ms TTFT) without waiting for the 14ms timer.
	c.Append("Hello")
	var gotFirst string
	st.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == "sess_ttft" && len(s.Messages) > 0 {
				gotFirst = s.Messages[0].Text
			}
		}
	})
	if gotFirst != "Hello" {
		t.Fatalf("expected immediate 0ms leading-edge flush of first token, got %q", gotFirst)
	}

	// Immediate burst tokens inside the 14ms window coalesce and flush cleanly on Flush().
	c.Append(" ")
	c.Append("world!")
	c.Flush()
	var gotFinal string
	st.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == "sess_ttft" && len(s.Messages) > 0 {
				gotFinal = s.Messages[0].Text
			}
		}
	})
	if gotFinal != "Hello world!" {
		t.Fatalf("expected coalesced text %q, got %q", "Hello world!", gotFinal)
	}
}
