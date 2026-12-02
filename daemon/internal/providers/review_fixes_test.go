package providers

import (
	"context"
	"strings"
	"testing"
)

func TestDecideAgyToolPermission(t *testing.T) {
	cases := []struct {
		perm       string
		plan       bool
		name, kind string
		want       bool
		ask        bool
	}{
		{"FULL_ACCESS", false, "run_command", "execute", true, false},
		{"AUTO_EDIT", false, "", "execute", false, false},
		{"AUTO_EDIT", false, "run_command", "", false, false},
		{"AUTO_EDIT", false, "Run terminal command: rm -rf x", "", false, false},
		{"AUTO_EDIT", false, "write_to_file", "edit", true, false},
		{"AUTO_EDIT", false, "", "read", true, false},
		{"APPROVAL", false, "", "read", true, false},
		{"APPROVAL", false, "write_to_file", "edit", false, true},
		{"APPROVAL", false, "run_command", "execute", false, true},
		{"READ_ONLY", false, "view_file", "", true, false},
		{"READ_ONLY", false, "", "edit", false, false},
		{"FULL_ACCESS", true, "", "edit", false, false},
	}
	for _, c := range cases {
		got, reason, ask := decideAgyToolPermission(c.perm, c.plan, c.name, c.kind)
		if got != c.want || ask != c.ask {
			t.Errorf("%s plan=%v name=%q kind=%q: got allow=%v ask=%v want allow=%v ask=%v", c.perm, c.plan, c.name, c.kind, got, ask, c.want, c.ask)
		}
		if !got && reason == "" {
			t.Errorf("denials must carry a user-facing reason (%+v)", c)
		}
	}
}

func TestAutoEditBuiltInToolsCannotRunShell(t *testing.T) {
	w, sh, _ := builtInToolPolicy(TurnRequest{Permission: "AUTO_EDIT"})
	if !w || sh {
		t.Fatalf("AUTO_EDIT: want write=true shell=false, got %v %v", w, sh)
	}
	for _, spec := range builtInToolSpecsPolicy(w, sh) {
		if fn, _ := spec["function"].(map[string]any); fn != nil && fn["name"] == "run_shell" {
			t.Fatalf("run_shell must not be advertised in AUTO_EDIT")
		}
	}
	out, _ := executeBuiltInToolPolicy(context.Background(), t.TempDir(), "run_shell", `{"command":"echo pwned"}`, w, sh, StreamCallbacks{})
	if strings.Contains(out, "pwned") {
		t.Fatalf("run_shell executed in AUTO_EDIT: %q", out)
	}
	if _, sh, _ := builtInToolPolicy(TurnRequest{Permission: "FULL_ACCESS"}); !sh {
		t.Fatalf("FULL_ACCESS should allow shell")
	}
}

func TestApprovalModeBuiltInToolsAskUser(t *testing.T) {
	w, sh, ask := builtInToolPolicy(TurnRequest{Permission: "APPROVAL"})
	if !w || !sh || !ask {
		t.Fatalf("APPROVAL: want write/shell gated by approval, got %v %v %v", w, sh, ask)
	}
	dir := t.TempDir()
	// No callback: rejected.
	out, step := runBuiltInToolGated(context.Background(), dir, "run_shell", `{"command":"echo pwned"}`, w, sh, ask, StreamCallbacks{})
	if strings.Contains(out, "pwned") || !step.IsWarning {
		t.Fatalf("run_shell must be rejected without an approval callback: %q", out)
	}
	// User rejects.
	var asked PermissionRequest
	reject := StreamCallbacks{OnPermissionRequest: func(_ context.Context, r PermissionRequest) bool { asked = r; return false }}
	out, _ = runBuiltInToolGated(context.Background(), dir, "run_shell", `{"command":"echo pwned"}`, w, sh, ask, reject)
	if strings.Contains(out, "pwned") || asked.Detail != "echo pwned" || asked.Risk != "执行命令" {
		t.Fatalf("rejected call must not run; asked=%+v out=%q", asked, out)
	}
	// User approves.
	approve := StreamCallbacks{OnPermissionRequest: func(context.Context, PermissionRequest) bool { return true }}
	out, _ = runBuiltInToolGated(context.Background(), dir, "run_shell", `{"command":"echo approved"}`, w, sh, ask, approve)
	if !strings.Contains(out, "approved") {
		t.Fatalf("approved call should run, got %q", out)
	}
	// Reads never ask.
	called := false
	probe := StreamCallbacks{OnPermissionRequest: func(context.Context, PermissionRequest) bool { called = true; return false }}
	_, _ = runBuiltInToolGated(context.Background(), dir, "list_dir", `{}`, w, sh, ask, probe)
	if called {
		t.Fatalf("read-only tools must not prompt")
	}
}
