package gitops

import "testing"

func FuzzParseUnifiedDiff(f *testing.F) {
	f.Add("diff --git a/a.go b/a.go\n--- a/a.go\n+++ b/a.go\n@@ -1 +1 @@\n-old\n+new\n")
	f.Fuzz(func(t *testing.T, raw string) {
		files, addN, delN := ParseUnifiedDiff(raw, "last_turn")
		if addN < 0 || delN < 0 {
			t.Fatalf("negative line counts add=%d del=%d", addN, delN)
		}
		_ = files
	})
}
