package store

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/proto"
)

type prepackedCaptureSub struct {
	mu      sync.Mutex
	need    bool
	raws    [][]byte
	packeds [][]byte
}

func (s *prepackedCaptureSub) SendBytes(b []byte) {
	s.mu.Lock()
	s.raws = append(s.raws, append([]byte(nil), b...))
	s.mu.Unlock()
}

func (s *prepackedCaptureSub) NeedsPrepackedEnvelope() bool { return s.need }

func (s *prepackedCaptureSub) SendPrepacked(raw, packed []byte) {
	s.mu.Lock()
	s.raws = append(s.raws, raw)
	s.packeds = append(s.packeds, packed)
	s.mu.Unlock()
}

func TestStoreStreamingStateHashParityAndCaching(t *testing.T) {
	st, err := New(t.TempDir(), 9876, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	if st.Port() != 9876 {
		t.Fatalf("Port() = %d, want 9876", st.Port())
	}

	// Reference hash computed via full json.Marshal + crypto.FNV1a64 must match bit-for-bit.
	computeRef := func() string {
		var h string
		st.Read(func(d *DiskState) {
			doc := struct {
				Projects         []proto.Project         `json:"projects"`
				Sessions         []proto.ChatSession     `json:"sessions"`
				Bots             []proto.BotContact      `json:"bots"`
				BotConversations []proto.BotConversation `json:"botConversations"`
				ScheduledTasks   []proto.ScheduledTask   `json:"scheduledTasks"`
				Settings         proto.ExecutionSettings `json:"settings"`
				Plugins          []proto.PluginItem      `json:"plugins"`
				StudioArtworks   []proto.StudioArtwork   `json:"studioArtworks,omitempty"`
			}{
				Projects:         d.Projects,
				Sessions:         d.Sessions,
				Bots:             d.Bots,
				BotConversations: d.BotConversations,
				ScheduledTasks:   d.ScheduledTasks,
				Settings:         d.Settings,
				Plugins:          d.Plugins,
				StudioArtworks:   d.StudioArtworks,
			}
			raw, _ := json.Marshal(doc)
			h = fmt.Sprintf("%016x", crypto.FNV1a64(raw))
		})
		return h
	}

	h1 := st.StateHash()
	if ref := computeRef(); h1 != ref {
		t.Fatalf("StateHash mismatch: got %s, want %s", h1, ref)
	}
	if h2 := st.StateHash(); h2 != h1 {
		t.Fatalf("cached StateHash drifted: %s vs %s", h2, h1)
	}

	st.MutateAndEmit("sessionUpsert", func(d *DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID:    "sess_hash_1",
			Title: "测试哈希一致性",
			Messages: []proto.ChatMessage{
				{ID: "m1", IsUser: true, Text: "hello\nworld & <tags>"},
			},
		}
		d.Sessions = append(d.Sessions, sess)
		cp := CloneSession(sess)
		return proto.DeltaPatch{Session: &cp}
	})

	h3 := st.StateHash()
	if h3 == h1 {
		t.Fatalf("StateHash did not change after MutateAndEmit")
	}
	if ref := computeRef(); h3 != ref {
		t.Fatalf("mutated StateHash mismatch: got %s, want %s", h3, ref)
	}
}

func TestStoreAsyncPersistFlushNowCompactAndBackupRecovery(t *testing.T) {
	dir := t.TempDir()
	st, err := New(dir, 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	st.MutateAndEmit("sessionUpsert", func(d *DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{ID: "sess_persist_1", Title: "Durable Session"}
		d.Sessions = append(d.Sessions, sess)
		cp := CloneSession(sess)
		return proto.DeltaPatch{Session: &cp}
	})
	st.FlushNow()

	// Compact JSON (no multiline indentation) must be written.
	raw, err := os.ReadFile(filepath.Join(dir, "workspace_state.json"))
	if err != nil {
		t.Fatal(err)
	}
	if bytes.Contains(raw, []byte("\n  \"serverId\"")) {
		t.Fatalf("expected compact json.Marshal output, got indented JSON")
	}

	// Second mutation + Close writes prior good bytes to .bak without re-reading disk.
	st.MutateAndEmit("sessionUpsert", func(d *DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{ID: "sess_persist_2", Title: "Second Session"}
		d.Sessions = append(d.Sessions, sess)
		cp := CloneSession(sess)
		return proto.DeltaPatch{Session: &cp}
	})
	st.Close()

	// Corrupt primary file; reload must recover sess_persist_1 from .bak!
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), []byte("{corrupt"), 0o600); err != nil {
		t.Fatal(err)
	}
	st2, err := New(dir, 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st2.Close()

	found := false
	st2.Read(func(d *DiskState) {
		for _, s := range d.Sessions {
			if s.ID == "sess_persist_1" {
				found = true
			}
		}
	})
	if !found {
		t.Fatalf("expected .bak recovery to preserve sess_persist_1")
	}
}

func TestStoreDeltaRingClearsEvictedSlots(t *testing.T) {
	st, err := New(t.TempDir(), 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	for i := 0; i < MaxDeltaRing+40; i++ {
		idx := i
		st.MutateAndEmit("messageChunk", func(d *DiskState) proto.DeltaPatch {
			return proto.DeltaPatch{
				Kind:       "messageChunk",
				SessionID:  "s1",
				MessageID:  "m1",
				TextAppend: fmt.Sprintf("chunk_%d", idx),
			}
		})
	}
	st.mu.RLock()
	ringLen := len(st.deltaRing)
	ringCap := cap(st.deltaRing)
	tail := st.deltaRing[ringLen:ringCap]
	leaked := false
	for _, slot := range tail {
		if slot.SessionID != "" || slot.TextAppend != "" || slot.Session != nil {
			leaked = true
			break
		}
	}
	st.mu.RUnlock()
	if ringLen != MaxDeltaRing {
		t.Fatalf("deltaRing len = %d, want %d", ringLen, MaxDeltaRing)
	}
	if leaked {
		t.Fatalf("deltaRing retained non-zero elements past length in backing array")
	}
}

func TestBroadcastEnvelopeSinglePrepack(t *testing.T) {
	st, err := New(t.TempDir(), 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	subBin1 := &prepackedCaptureSub{need: true}
	subBin2 := &prepackedCaptureSub{need: true}
	subPlain := &prepackedCaptureSub{need: false}
	st.AddSubscriber(subBin1)
	st.AddSubscriber(subBin2)
	st.AddSubscriber(subPlain)

	bigText := strings.Repeat("hello-milo-stream-compression ", 120)
	st.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventSyncDelta,
		Delta: &proto.DeltaPatch{
			Kind:       "messageChunk",
			SessionID:  "s1",
			MessageID:  "m1",
			TextAppend: bigText,
		},
	})

	if len(subBin1.packeds) != 1 || len(subBin2.packeds) != 1 || len(subPlain.packeds) != 1 {
		t.Fatalf("expected 1 broadcast per subscriber")
	}
	if subBin1.packeds[0][0] != BinaryJSONGzipMagic {
		t.Fatalf("expected 0xBE gzip prepacked magic, got 0x%x", subBin1.packeds[0][0])
	}
	// Both binary-envelope subscribers must share the exact same prepacked backing slice (single GZIP pass!).
	if &subBin1.packeds[0][0] != &subBin2.packeds[0][0] {
		t.Fatalf("expected subBin1 and subBin2 to share a single pre-compressed buffer")
	}
	if subPlain.packeds[0] != nil {
		t.Fatalf("expected plain subscriber to receive nil packed slice")
	}
}

func BenchmarkStateHashCached(b *testing.B) {
	st, err := New(b.TempDir(), 8787, "")
	if err != nil {
		b.Fatal(err)
	}
	defer st.Close()
	_ = st.StateHash()
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if st.StateHash() == "" {
			b.Fatal("empty hash")
		}
	}
}

func BenchmarkStateHashUncached(b *testing.B) {
	st, err := New(b.TempDir(), 8787, "")
	if err != nil {
		b.Fatal(err)
	}
	defer st.Close()
	st.UpdateNoEmit(func(d *DiskState) {
		for i := 0; i < 20; i++ {
			d.Sessions = append(d.Sessions, proto.ChatSession{
				ID:    fmt.Sprintf("s_%d", i),
				Title: "Session benchmark",
				Messages: []proto.ChatMessage{
					{ID: "u1", IsUser: true, Text: strings.Repeat("prompt ", 40)},
					{ID: "a1", IsUser: false, Text: strings.Repeat("response ", 100)},
				},
			})
		}
	})
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		st.hashDirty.Store(true)
		if st.StateHash() == "" {
			b.Fatal("empty hash")
		}
	}
}

func TestStoreEphemeralStreamingDeltasAvoidUrgentPersistStorm(t *testing.T) {
	st, err := New(t.TempDir(), 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	st.FlushNow()

	for _, kind := range []string{"botActivity", "sessionProcessStep", "botProcessStep"} {
		k := kind
		st.MutateAndEmit(k, func(d *DiskState) proto.DeltaPatch {
			return proto.DeltaPatch{Kind: k}
		})
		if st.persistUrgent.Load() {
			t.Fatalf("ephemeral streaming delta %q must not trigger urgent 250ms full-workspace persist", k)
		}
	}
}
