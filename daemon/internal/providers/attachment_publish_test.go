package providers

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestPublishAttachmentFromPathSandboxAndSecrets(t *testing.T) {
	workdir := t.TempDir()
	uploads := t.TempDir()
	outside := t.TempDir()

	// Valid PNG inside workspace
	pngBytes := []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13}
	validFile := filepath.Join(workdir, "chart.png")
	if err := os.WriteFile(validFile, pngBytes, 0o600); err != nil {
		t.Fatal(err)
	}
	att, dest, err := PublishAttachmentFromPath(workdir, uploads, "chart.png", "", "")
	if err != nil {
		t.Fatalf("expected valid workspace image to publish, got %v", err)
	}
	if att.Kind != "IMAGE" || att.RemotePath == nil || !strings.HasPrefix(*att.RemotePath, "/v1/attachments/") {
		t.Fatalf("unexpected published attachment: %+v", att)
	}
	if _, err := os.Stat(dest); err != nil {
		t.Fatalf("expected published file on disk: %v", err)
	}

	// Sensitive files inside workspace must be rejected
	for _, secretName := range []string{".env", ".env.production", "private.pem", "server.key", "id_rsa", "credentials.json"} {
		sp := filepath.Join(workdir, secretName)
		if err := os.WriteFile(sp, []byte("SECRET=123"), 0o600); err != nil {
			t.Fatal(err)
		}
		if _, _, err := PublishAttachmentFromPath(workdir, uploads, secretName, "", ""); err == nil {
			t.Fatalf("expected sensitive file %q to be blocked", secretName)
		}
	}

	// Outside file & symlink escape must be rejected
	outFile := filepath.Join(outside, "escape.txt")
	if err := os.WriteFile(outFile, []byte("outside"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, _, err := PublishAttachmentFromPath(workdir, uploads, outFile, "", ""); err == nil {
		t.Fatalf("expected outside file to be rejected")
	}
	symLink := filepath.Join(workdir, "sneaky.txt")
	if err := os.Symlink(outFile, symLink); err == nil {
		if _, _, err := PublishAttachmentFromPath(workdir, uploads, "sneaky.txt", "", ""); err == nil {
			t.Fatalf("expected symlink escape to be rejected")
		}
	}
}

func TestNormalizeMarkdownLocalMedia(t *testing.T) {
	workdir := t.TempDir()
	uploads := t.TempDir()
	imgPath := filepath.Join(workdir, "out.png")
	if err := os.WriteFile(imgPath, []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3, 4}, 0o600); err != nil {
		t.Fatal(err)
	}
	secretPath := filepath.Join(workdir, ".env")
	if err := os.WriteFile(secretPath, []byte("KEY=abc"), 0o600); err != nil {
		t.Fatal(err)
	}

	md := "看图：\n![结果图](./out.png)\n![别泄密](./.env)\n![外链](https://example.com/a.png)\n```md\n![代码里不替换](./out.png)\n```"
	rewritten, atts := NormalizeMarkdownLocalMedia(md, workdir, uploads)
	if len(atts) != 1 {
		t.Fatalf("expected exactly 1 published attachment, got %d (%+v)", len(atts), atts)
	}
	if !strings.Contains(rewritten, "![结果图](/v1/attachments/") {
		t.Fatalf("expected local image rewritten to /v1/attachments/, got:\n%s", rewritten)
	}
	if !strings.Contains(rewritten, "![别泄密](./.env)") {
		t.Fatalf("expected .env untouched, got:\n%s", rewritten)
	}
	if !strings.Contains(rewritten, "![外链](https://example.com/a.png)") {
		t.Fatalf("expected external URL untouched, got:\n%s", rewritten)
	}
	if !strings.Contains(rewritten, "```md\n![代码里不替换](./out.png)\n```") {
		t.Fatalf("expected code fence untouched, got:\n%s", rewritten)
	}
}

func TestExtractMCPAndACPMedia(t *testing.T) {
	uploads := t.TempDir()
	pngB64 := base64.StdEncoding.EncodeToString([]byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 5, 6, 7, 8})
	mcpJSON := `{"content":[{"type":"text","text":"done"},{"type":"image","mimeType":"image/png","data":"` + pngB64 + `"}]}`
	atts, summary := ExtractMCPContentMedia(mcpJSON, uploads)
	if len(atts) != 1 || atts[0].Kind != "IMAGE" {
		t.Fatalf("expected 1 MCP image attachment, got %+v", atts)
	}
	if strings.Contains(summary, pngB64) || !strings.Contains(summary, "/v1/attachments/") {
		t.Fatalf("expected compact summary without raw base64, got %q", summary)
	}

	acpRaw := json.RawMessage(`{"sessionUpdate":"agent_message_chunk","content":{"type":"image","mimeType":"image/png","data":"` + pngB64 + `"}}`)
	acpAtts := ParseAgyACPUpdateMedia(acpRaw, "", uploads)
	if len(acpAtts) != 1 || acpAtts[0].Kind != "IMAGE" {
		t.Fatalf("expected 1 ACP image attachment, got %+v", acpAtts)
	}
}

func TestAssistantHistoryNeverEmitsBinaryImageBlocks(t *testing.T) {
	uploads := t.TempDir()
	imgPath := filepath.Join(uploads, "a.png")
	if err := os.WriteFile(imgPath, []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3, 4}, 0o600); err != nil {
		t.Fatal(err)
	}
	rp := "/v1/attachments/a.png"
	atts := []proto.Attachment{{ID: "a1", Kind: "IMAGE", Name: "a.png", RemotePath: &rp, SizeBytes: 12}}

	oa := buildSingleOpenAIMessage(context.Background(), "assistant", "here you go", atts, uploads, true)
	if _, ok := oa["content"].(string); !ok {
		t.Fatalf("OpenAI assistant history must stay plain text string, got %T", oa["content"])
	}
	ant := buildSingleAnthropicMessage(context.Background(), "assistant", "here you go", atts, uploads, true)
	if _, ok := ant["content"].(string); !ok {
		t.Fatalf("Anthropic assistant history must stay plain text string, got %T", ant["content"])
	}
	gem := buildSingleGeminiContent("model", "here you go", atts, uploads, true)
	parts, _ := gem["parts"].([]map[string]any)
	for _, p := range parts {
		if _, hasInline := p["inlineData"]; hasInline {
			t.Fatalf("Gemini model history should not re-upload inlineData")
		}
	}
}
