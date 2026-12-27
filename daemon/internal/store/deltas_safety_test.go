package store

import (
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestDeltasSinceHandlesZeroRevRingEntryWithoutUnderflow(t *testing.T) {
	dir := t.TempDir()
	s, err := New(dir, 18787, "")
	if err != nil {
		t.Fatalf("New store failed: %v", err)
	}
	s.mu.Lock()
	s.disk.Rev = 5
	s.deltaRing = []proto.DeltaPatch{{Rev: 0, Kind: "noop"}}
	s.mu.Unlock()

	if deltas, ok := s.DeltasSince(3); ok || len(deltas) != 0 {
		t.Fatalf("expected (nil, false) when deltaRing[0].Rev == 0, got (%d, %v)", len(deltas), ok)
	}
}
