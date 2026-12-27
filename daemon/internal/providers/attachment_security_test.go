package providers

import (
	"os"
	"path/filepath"
	"testing"
)

func TestSensitiveAttachmentPathsBlocked(t *testing.T) {
	sensitiveNames := []string{
		"workspace_state.json",
		"workspace_state.json.bak",
		"provider_secrets.json",
		"host_identity.json",
		"host_credentials.json",
		"remote_hosts.json",
		"client_x25519.key",
		"state_v1.json",
		"tailscaled.state",
		"tailscaled.sock",
		"orch_state.json",
		"orchestrator_profiles.json",
		"cli_known_hosts.json",
		"local_auth_token",
	}
	for _, name := range sensitiveNames {
		p := filepath.Join("/tmp/fake_app_dir", name)
		if !IsSensitiveAttachmentPath(p) {
			t.Fatalf("expected %q to be classified as sensitive attachment path", p)
		}
	}

	// Even if a sensitive filename sits inside an allowed workdir, isPathWithinRoots must block it.
	ws := t.TempDir()
	secretFile := filepath.Join(ws, "provider_secrets.json")
	if err := os.WriteFile(secretFile, []byte(`{"openai":"sk-test"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, ok := isPathWithinRoots(secretFile, []string{ws}); ok {
		t.Fatalf("isPathWithinRoots must reject sensitive Milo state file %q even inside workdir", secretFile)
	}

	normalImg := filepath.Join(ws, "chart.png")
	if err := os.WriteFile(normalImg, []byte("PNG"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, ok := isPathWithinRoots(normalImg, []string{ws}); !ok {
		t.Fatalf("expected normal workspace image %q to be allowed", normalImg)
	}
}

func TestSafeStandaloneSVGSanitizer(t *testing.T) {
	validSVG := `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100"><rect width="80" height="80" fill="#336699"/><circle cx="50" cy="50" r="20" href="#local"/></svg>`
	if !isSafeStandaloneSVG(validSVG) {
		t.Fatalf("expected clean standalone vector SVG to pass sanitizer")
	}

	unsafeCases := []struct {
		name string
		raw  string
	}{
		{
			name: "DOCTYPE XXE",
			raw:  `<!DOCTYPE svg [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><svg xmlns="http://www.w3.org/2000/svg"><text>&xxe;</text></svg>`,
		},
		{
			name: "script tag",
			raw:  `<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>`,
		},
		{
			name: "foreignObject",
			raw:  `<svg xmlns="http://www.w3.org/2000/svg"><foreignObject><body xmlns="http://www.w3.org/1999/xhtml"><iframe src="http://169.254.169.254"/></body></foreignObject></svg>`,
		},
		{
			name: "event handler attribute",
			raw:  `<svg xmlns="http://www.w3.org/2000/svg" onload="fetch('http://127.0.0.1:8787')"><rect width="10" height="10"/></svg>`,
		},
		{
			name: "external image href",
			raw:  `<svg xmlns="http://www.w3.org/2000/svg"><image href="https://evil.example/track.png" width="10" height="10"/></svg>`,
		},
		{
			name: "local file xlink:href",
			raw:  `<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><image xlink:href="file:///etc/hosts" width="10" height="10"/></svg>`,
		},
	}
	for _, tc := range unsafeCases {
		if isSafeStandaloneSVG(tc.raw) {
			t.Fatalf("expected unsafe SVG (%s) to be rejected by isSafeStandaloneSVG", tc.name)
		}
	}
}
