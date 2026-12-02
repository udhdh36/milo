package providers

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestMiloMCPConfigBuildersAndPermissions(t *testing.T) {
	cfg := &MiloMCPConfig{
		Command: "/Applications/Milo.app/Contents/MacOS/milo",
		Args:    []string{"mcp-orchestrator"},
		Env: map[string]string{
			"MILO_PARENT_SESSION_ID": "sess_1",
			"MILO_DAEMON_URL":        "http://127.0.0.1:8787",
			"MILO_DATA_DIR":          "/Users/demo/.milo",
		},
	}

	agy := buildAgyMCPServers(cfg)
	if len(agy) != 1 {
		t.Fatalf("expected 1 agy MCP server, got %d", len(agy))
	}
	rawAgy, _ := json.Marshal(agy[0])
	if !strings.Contains(string(rawAgy), `"name":"milo"`) || !strings.Contains(string(rawAgy), `"MILO_PARENT_SESSION_ID"`) {
		t.Fatalf("unexpected agy MCP server JSON: %s", string(rawAgy))
	}

	clJSON := buildClaudeMCPConfigJSON(cfg)
	if !strings.Contains(clJSON, `"mcpServers"`) || !strings.Contains(clJSON, `"mcp-orchestrator"`) {
		t.Fatalf("unexpected claude MCP config: %s", clJSON)
	}

	codexArgs := buildCodexMCPConfigArgs(cfg)
	joined := strings.Join(codexArgs, " ")
	if !strings.Contains(joined, `mcp_servers.milo.command=`) ||
		!strings.Contains(joined, `mcp_servers.milo.tools.delegate_subagent.approval_mode="approve"`) {
		t.Fatalf("unexpected codex MCP args: %s", joined)
	}

	// Milo's own orchestrator tools must be allowed across permission modes (milod enforces child ceilings).
	for _, perm := range []string{"READ_ONLY", "APPROVAL", "AUTO_EDIT", "FULL_ACCESS"} {
		allow, _, ask := decideAgyToolPermission(perm, perm == "READ_ONLY", "mcp_milo_delegate_subagent", "other")
		if !allow || ask {
			t.Errorf("perm=%s: expected mcp_milo_delegate_subagent allowed without prompt, got allow=%v ask=%v", perm, allow, ask)
		}
	}
	// Arbitrary third-party MCP tools must STILL obey READ_ONLY / APPROVAL restrictions!
	if allow, _, _ := decideAgyToolPermission("READ_ONLY", false, "mcp_other_dangerous_tool", "other"); allow {
		t.Fatal("non-milo MCP tool must remain blocked in READ_ONLY")
	}
	if allow, _, ask := decideAgyToolPermission("APPROVAL", false, "mcp_other_dangerous_tool", "other"); allow || !ask {
		t.Fatalf("non-milo MCP tool must still require approval in APPROVAL mode, got allow=%v ask=%v", allow, ask)
	}

	// Friendly step title formatting
	_, _, step := ParseAgyACPUpdate(json.RawMessage(`{"sessionUpdate":"tool_call","toolCallId":"tc_1","name":"mcp_milo_delegate_subagent","status":"in_progress","args":{"title":"GPT-6.2-Sol 调研","model":"gpt6.2sol"}}`))
	if step == nil || step.Title != "委派子代理 · GPT-6.2-Sol 调研" {
		t.Fatalf("unexpected formatted step: %+v", step)
	}
}
