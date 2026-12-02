package providers

import "testing"

// FuzzStreamParsers validates Claude & Codex NDJSON stream line parsers on arbitrary inputs.
func FuzzStreamParsers(f *testing.F) {
	f.Add(`{"type":"stream_event","session_id":"s1","event":{"type":"text_delta","delta":{"type":"text_delta","text":"hi"}}}`)
	f.Add(`{"type":"item.completed","thread_id":"t1","item":{"type":"command_execution","command":"ls","exit_code":0}}`)
	f.Add(`{"type":"assistant","message":{"content":[{"type":"tool_use","name":"Read","input":{}}]}}`)
	f.Add(`{bad json`)

	f.Fuzz(func(t *testing.T, line string) {
		_, _, _, _ = ParseClaudeStreamLine(line)
		_, _, _ = ParseCodexStreamLine(line)
		_ = looksLikeAuthFailure(line)
	})
}
