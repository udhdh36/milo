package store

import (
	"fmt"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestStudioArtworkPersistenceDedupCapAndDelete(t *testing.T) {
	dir := t.TempDir()
	s, err := New(dir, 18787, "")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}

	snap0 := s.Snapshot()
	if len(snap0.StudioArtworks) != 0 {
		t.Fatalf("expected 0 initial artworks, got %d", len(snap0.StudioArtworks))
	}

	revBefore := snap0.Rev
	s.AddStudioArtwork(proto.StudioArtwork{
		ID:           "art_1",
		Prompt:       "赛博朋克雨夜猫",
		Style:        "电影感",
		Ratio:        "16:9",
		FileName:     "cyber_cat.png",
		DownloadPath: "/v1/attachments/cyber_cat.png",
		LocalPath:    "/tmp/cyber_cat.png",
		ProviderUsed: "Antigravity",
		CreatedAtMs:  1000,
	})

	snap1 := s.Snapshot()
	if len(snap1.StudioArtworks) != 1 {
		t.Fatalf("expected 1 artwork after add, got %d", len(snap1.StudioArtworks))
	}
	if snap1.StateHash == snap0.StateHash {
		t.Fatalf("expected StateHash to change after AddStudioArtwork")
	}
	if snap1.StudioArtworks[0].Prompt != "赛博朋克雨夜猫" {
		t.Fatalf("unexpected artwork prompt: %q", snap1.StudioArtworks[0].Prompt)
	}

	deltas, ok := s.DeltasSince(revBefore)
	if !ok || len(deltas) == 0 {
		t.Fatalf("expected studioArtwork delta after AddStudioArtwork, ok=%v len=%d", ok, len(deltas))
	}
	lastDelta := deltas[len(deltas)-1]
	if lastDelta.Kind != "studioArtworkUpsert" || lastDelta.StudioArtwork == nil || lastDelta.StudioArtwork.ID != "art_1" {
		t.Fatalf("unexpected delta: kind=%q artwork=%+v", lastDelta.Kind, lastDelta.StudioArtwork)
	}

	// Duplicate DownloadPath replaces existing entry cleanly
	s.AddStudioArtwork(proto.StudioArtwork{
		ID:           "art_1_updated",
		Prompt:       "赛博朋克雨夜猫 v2",
		Style:        "油画",
		Ratio:        "16:9",
		FileName:     "cyber_cat.png",
		DownloadPath: "/v1/attachments/cyber_cat.png",
		CreatedAtMs:  2000,
	})
	snap2 := s.Snapshot()
	if len(snap2.StudioArtworks) != 1 || snap2.StudioArtworks[0].ID != "art_1_updated" {
		t.Fatalf("expected downloadPath dedup to keep 1 updated entry, got %+v", snap2.StudioArtworks)
	}

	// Persist across disk reload (flush debounced save timer before reopening)
	s.FlushNow()
	reloaded, err := New(dir, 18787, "")
	if err != nil {
		t.Fatalf("reload store failed: %v", err)
	}
	defer reloaded.FlushNow()
	reSnap := reloaded.Snapshot()
	if len(reSnap.StudioArtworks) != 1 || reSnap.StudioArtworks[0].Prompt != "赛博朋克雨夜猫 v2" {
		t.Fatalf("expected reloaded artwork to match persisted data, got %+v", reSnap.StudioArtworks)
	}

	// Delete emits studioArtworkDeleted and persists
	revBeforeDel := reSnap.Rev
	if !reloaded.DeleteStudioArtwork("art_1_updated") {
		t.Fatalf("expected DeleteStudioArtwork to return true")
	}
	if reloaded.DeleteStudioArtwork("art_1_updated") {
		t.Fatalf("expected second DeleteStudioArtwork to return false")
	}
	if got := len(reloaded.Snapshot().StudioArtworks); got != 0 {
		t.Fatalf("expected 0 artworks after delete, got %d", got)
	}
	delDeltas, ok := reloaded.DeltasSince(revBeforeDel)
	if !ok || len(delDeltas) == 0 || delDeltas[len(delDeltas)-1].DeletedArtworkID != "art_1_updated" {
		t.Fatalf("expected DeletedArtworkID delta, got %+v", delDeltas)
	}

	// Cap at 200 artworks (newest first)
	for i := 0; i < 215; i++ {
		reloaded.AddStudioArtwork(proto.StudioArtwork{
			ID:           fmt.Sprintf("art_cap_%d", i),
			Prompt:       fmt.Sprintf("Prompt %d", i),
			FileName:     fmt.Sprintf("img_%d.png", i),
			DownloadPath: fmt.Sprintf("/v1/attachments/img_%d.png", i),
			CreatedAtMs:  int64(3000 + i),
		})
	}
	capSnap := reloaded.Snapshot()
	if len(capSnap.StudioArtworks) != 200 {
		t.Fatalf("expected cap at 200 artworks, got %d", len(capSnap.StudioArtworks))
	}
	if capSnap.StudioArtworks[0].ID != "art_cap_214" {
		t.Fatalf("expected newest artwork first (art_cap_214), got %q", capSnap.StudioArtworks[0].ID)
	}
}
