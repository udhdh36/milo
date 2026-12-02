package store

import (
	"fmt"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/proto"
)

// Run-local step IDs (agy_plan, call_N, item_N) repeat across independent turns and must never be
// treated as replay evidence: a reply that intentionally repeats the previous answer stays intact.
func TestReplaySanitizerIgnoresRunLocalStepIDs(t *testing.T) {
	long := strings.Repeat("这是第一轮的完整回答内容。", 6)
	sess := proto.ChatSession{Messages: []proto.ChatMessage{
		{IsUser: true, Text: "q1"},
		{Text: long, ProcessSteps: []proto.BotProcessStep{{UID: "agy_plan"}, {UID: "call_0"}}},
		{IsUser: true, Text: "原样再输出一遍再补充"},
		{Text: long + "\n总结：以上。", ProcessSteps: []proto.BotProcessStep{{UID: "agy_plan"}, {UID: "call_0"}, {UID: "item_1"}}},
	}}
	if SanitizeSessionReplayDuplicates(&sess) {
		t.Fatalf("sanitizer modified a legitimate turn: text=%q steps=%d", sess.Messages[3].Text, len(sess.Messages[3].ProcessSteps))
	}
	codex := proto.ChatSession{Messages: []proto.ChatMessage{
		{IsUser: true, Text: "a"},
		{Text: "r1", ProcessSteps: []proto.BotProcessStep{{UID: "item_0"}, {UID: "item_1"}}},
		{IsUser: true, Text: "b"},
		{Text: "r2", ProcessSteps: []proto.BotProcessStep{{UID: "item_0"}, {UID: "item_1"}}},
	}}
	SanitizeSessionReplayDuplicates(&codex)
	if len(codex.Messages[3].ProcessSteps) != 2 {
		t.Fatalf("codex turn-2 steps were dropped: %+v", codex.Messages[3].ProcessSteps)
	}
}

// Globally unique tool IDs that reappear are still treated as a replay.
func TestReplaySanitizerStillStripsUniqueIDReplay(t *testing.T) {
	long := strings.Repeat("第一轮回答正文内容很长很长。", 5)
	sess := proto.ChatSession{Messages: []proto.ChatMessage{
		{IsUser: true, Text: "q1"},
		{Text: long, ProcessSteps: []proto.BotProcessStep{{UID: "toolu_01AbCdEf"}}},
		{IsUser: true, Text: "q2"},
		{Text: long + "第二轮新内容", ProcessSteps: []proto.BotProcessStep{{UID: "toolu_01AbCdEf"}, {UID: "toolu_02XyZ"}}},
	}}
	if !SanitizeSessionReplayDuplicates(&sess) {
		t.Fatalf("expected replay to be stripped")
	}
	if sess.Messages[3].Text != "第二轮新内容" || len(sess.Messages[3].ProcessSteps) != 1 {
		t.Fatalf("unexpected result text=%q steps=%+v", sess.Messages[3].Text, sess.Messages[3].ProcessSteps)
	}
}

func TestOfferTokenExpiresAndInvalidatesOnRotateAndRevoke(t *testing.T) {
	st, err := New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	st.SetHostPublicKey("dGVzdC1wdWJrZXktMzItYnl0ZXM=")
	offer, uri := st.BuildPairingOffer(OfferTTL)
	if offer.OfferToken == "" || !strings.HasPrefix(uri, "milo://pair#offer=") {
		t.Fatalf("expected valid pairing offer, got %+v uri=%q", offer, uri)
	}
	if !st.VerifyOfferToken(offer.OfferToken) {
		t.Fatalf("fresh offer token should verify")
	}

	// An expired offer token signed with the current offerSecret must be rejected.
	st.mu.RLock()
	sec := st.offerSecret
	sid := st.disk.ServerID
	st.mu.RUnlock()
	expiredTok := crypto.SignOfferToken(sec, sid, time.Now().Add(-time.Second).Unix())
	if st.VerifyOfferToken(expiredTok) {
		t.Fatalf("expired offer token must not verify")
	}

	// Explicit RotateOffer invalidates prior offer tokens immediately.
	st.RotateOffer()
	if st.VerifyOfferToken(offer.OfferToken) {
		t.Fatalf("old offer token must fail after RotateOffer")
	}

	// Fresh offer after rotate succeeds, then revoking a paired device invalidates it too.
	offer2, _ := st.BuildPairingOffer(OfferTTL)
	if !st.VerifyOfferToken(offer2.OfferToken) {
		t.Fatalf("rotated offer token should verify")
	}
	st.SetRequireDeviceApproval(false)
	dev, _, ok := st.RegisterOrRequestDevice("dev_x", "Phone", "Android", "ANDROID", "pubX", "fp", "DIRECT", "")
	if !ok {
		t.Fatalf("expected approval with policy off")
	}
	if !st.RevokePairedDevice(dev.DeviceID) {
		t.Fatalf("revoke failed")
	}
	if st.VerifyOfferToken(offer2.OfferToken) {
		t.Fatalf("offer token must invalidate on RevokePairedDevice")
	}
	if got := st.HostInfo().PairingOfferURI; got == "" || got == uri {
		t.Fatalf("hostInfo should expose a fresh pairing offer URI, got %q", got)
	}
}

func TestUnauthenticatedApprovalCannotHijackOrFlood(t *testing.T) {
	st, err := New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	// Approve a legitimate device (e.g., via SSH local_auth_token auto-approve).
	approvedDev, origTok, ok := st.RegisterOrRequestDeviceAutoApproved("mob_legit", "MyPhone", "Android", "ANDROID", "pubLegit", "111-222", "SSH", "127.0.0.1:9999")
	if !ok || origTok == "" {
		t.Fatalf("expected auto-approved device with token")
	}

	// Unauthenticated direct request spoofing both deviceId AND clientPubKey must NEVER hijack or wipe the approved device.
	spoofDev := st.RegisterUnauthenticatedApprovalRequest(approvedDev.DeviceID, "Attacker", "Android", "ANDROID", "pubLegit", "111-222", "DIRECT", "10.0.0.99:5555")
	if spoofDev.Status != "PENDING" {
		t.Fatalf("unauthenticated request must always be PENDING, got %q", spoofDev.Status)
	}
	if spoofDev.DeviceID == approvedDev.DeviceID {
		t.Fatalf("unauthenticated request must be isolated from existing APPROVED deviceId")
	}
	if !st.VerifyDeviceToken(origTok) {
		t.Fatalf("existing APPROVED device token was wiped by unauthenticated request")
	}

	// Flooding unauthenticated requests must stay bounded at maxPendingDeviceRequests.
	for i := 0; i < maxPendingDeviceRequests+6; i++ {
		st.RegisterUnauthenticatedApprovalRequest("", fmt.Sprintf("Flood-%d", i), "Android", "ANDROID", fmt.Sprintf("pubFlood%d", i), "000-000", "DIRECT", "10.0.0.99:5555")
	}
	pendingCount := 0
	for _, d := range st.PairedDevices() {
		if d.Status == "PENDING" {
			pendingCount++
		}
	}
	if pendingCount > maxPendingDeviceRequests {
		t.Fatalf("pending queue exceeded cap %d: got %d", maxPendingDeviceRequests, pendingCount)
	}
}

func TestForcedApprovalPolicy(t *testing.T) {
	st, err := New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	_, tok, approved := st.RegisterOrRequestDeviceWithPolicy("dev_r", "Phone", "Android", "ANDROID", "pubR", "fp", "RELAY", "relay", true)
	if approved || tok != "" {
		t.Fatalf("forced approval must leave device pending without token")
	}
}

func TestFreshInstallAllowsDirectPairingAndOptInApprovalEnforcesPending(t *testing.T) {
	st, err := New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	if st.RequireDeviceApproval() {
		t.Fatalf("fresh installs must default to RequireDeviceApproval=false for direct remote pairing")
	}
	_, tok, approved := st.RegisterOrRequestDevice("dev_new", "Phone", "Android", "ANDROID", "pubN", "fp", "DIRECT", "")
	if !approved || tok == "" {
		t.Fatalf("new device should auto-approve on fresh install when approval gate is off")
	}

	// Enabling opt-in approval gate must put subsequent new devices into PENDING without issuing a token.
	st.SetRequireDeviceApproval(true)
	_, pendTok, pendApproved := st.RegisterOrRequestDevice("dev_optin", "Phone-2", "Android", "ANDROID", "pubOptIn", "fp2", "DIRECT", "")
	if pendApproved || pendTok != "" {
		t.Fatalf("new device must wait for approval when RequireDeviceApproval=true")
	}
}
