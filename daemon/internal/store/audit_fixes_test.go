package store

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestRegisterOrRequestDeviceBlocksPubKeyHijack(t *testing.T) {
	st, err := New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	st.SetRequireDeviceApproval(true)

	// Victim registers and gets approved
	victimDev, _, approved := st.RegisterOrRequestDevice("mob_victim", "VictimPhone", "ios", "iOS", "PUB_KEY_VICTIM", "111-222", "DIRECT", "10.0.0.2")
	if approved {
		t.Fatalf("expected pending approval when RequireDeviceApproval=true")
	}
	_, victimTok, ok := st.ApprovePairedDevice(victimDev.DeviceID)
	if !ok || victimTok == "" {
		t.Fatalf("expected victim approval to succeed")
	}

	// Attacker supplies victim's DeviceID with a DIFFERENT ClientPubKey
	atkDev, atkTok, atkApproved := st.RegisterOrRequestDevice("mob_victim", "AttackerPhone", "android", "Android", "PUB_KEY_ATTACKER", "999-888", "DIRECT", "10.0.0.9")
	if atkApproved {
		t.Fatalf("pubkey-mismatch device MUST NOT bypass approval")
	}
	if atkTok != "" {
		t.Fatalf("pubkey-mismatch attacker MUST NOT receive victim's DeviceToken")
	}
	if atkDev.DeviceID == "mob_victim" {
		t.Fatalf("attacker should be isolated into a fresh deviceId, not overwrite mob_victim")
	}

	// Verify victim's ClientPubKey and token are intact
	if dev, ok := st.VerifyDeviceByPubKey("PUB_KEY_VICTIM"); !ok || dev.DeviceID != "mob_victim" {
		t.Fatalf("victim pubkey record was corrupted: ok=%v dev=%+v", ok, dev)
	}
	if _, ok := st.VerifyDeviceByPubKey("PUB_KEY_ATTACKER"); ok {
		t.Fatalf("attacker pubkey must NOT be approved")
	}
	if devID, ok := st.VerifyDeviceTokenDeviceID(victimTok); !ok || devID != "mob_victim" {
		t.Fatalf("victim token should remain valid for mob_victim")
	}
}

func TestCorruptedStateCreatesBackupBeforeSeeding(t *testing.T) {
	dir := t.TempDir()
	corruptContent := `{"rev": 42, "serverId": "srv_old", "sessions": [{"id": "s1"` // truncated JSON
	statePath := filepath.Join(dir, "workspace_state.json")
	if err := os.WriteFile(statePath, []byte(corruptContent), 0o600); err != nil {
		t.Fatal(err)
	}

	st, err := New(dir, 8787, "")
	if err != nil {
		t.Fatalf("store.New failed on corrupt state: %v", err)
	}
	if st.HealthInfo().ServerID == "" {
		t.Fatalf("expected fresh fallback serverId")
	}

	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	foundBak := false
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), "workspace_state.json.corrupt.") && strings.HasSuffix(e.Name(), ".bak") {
			raw, rErr := os.ReadFile(filepath.Join(dir, e.Name()))
			if rErr != nil {
				t.Fatal(rErr)
			}
			if string(raw) != corruptContent {
				t.Fatalf("backup content mismatch: got %q", string(raw))
			}
			foundBak = true
		}
	}
	if !foundBak {
		t.Fatalf("expected .corrupt.<ts>.bak backup file to be preserved on corrupted JSON")
	}
}

func TestApprovalAckCodesPersistAcrossRestart(t *testing.T) {
	dir := t.TempDir()
	st1, err := New(dir, 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	st1.SetRequireDeviceApproval(true)
	dev, _, approved := st1.RegisterOrRequestDevice("mob_persist", "Phone", "android", "Android", "PUB_PERSIST", "123-456", "DIRECT", "10.0.0.5")
	if approved {
		t.Fatalf("expected pending")
	}
	code := dev.ApprovalCode
	_, expectedTok, ok := st1.ApprovePairedDevice(dev.DeviceID)
	if !ok || expectedTok == "" {
		t.Fatalf("approve failed")
	}
	st1.FlushNow()

	// Simulate daemon restart by loading a fresh Store from disk
	st2, err := New(dir, 8787, "")
	if err != nil {
		t.Fatal(err)
	}
	status, gotDev, gotTok := st2.GetPendingDeviceStatus(dev.DeviceID, code)
	if status != "APPROVED" || gotDev == nil || gotTok != expectedTok {
		t.Fatalf("expected persisted approval token after restart, got status=%q tok=%q want=%q", status, gotTok, expectedTok)
	}
}

func TestMutateAndEmitSkipsRevOnEmptyPatch(t *testing.T) {
	st, err := New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	beforeRev := st.HealthInfo().Rev
	st.MutateAndEmit("noop", func(d *DiskState) proto.DeltaPatch {
		return proto.DeltaPatch{}
	})
	afterRev := st.HealthInfo().Rev
	if afterRev != beforeRev {
		t.Fatalf("expected empty DeltaPatch to not increment Rev: before=%d after=%d", beforeRev, afterRev)
	}
}
