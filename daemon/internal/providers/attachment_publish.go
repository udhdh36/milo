package providers

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync/atomic"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

const MaxPublishAttachmentBytes = 512 * 1024 * 1024

var publishAttachmentSeq uint64

// IsSensitiveAttachmentPath blocks secret / credential / key files from ever being published
// by a model into the remotely downloadable uploads directory.
func IsSensitiveAttachmentPath(rawPath string) bool {
	cleaned := filepath.Clean(strings.TrimSpace(rawPath))
	if cleaned == "" || cleaned == "." {
		return true
	}
	lowerPath := strings.ToLower(filepath.ToSlash(cleaned))
	base := strings.ToLower(filepath.Base(cleaned))

	// Block secret directories anywhere in path
	for _, seg := range []string{"/.ssh/", "/.aws/", "/.gnupg/", "/.kube/", "/.docker/", "/.config/gh/", "/.milo/"} {
		if strings.Contains(lowerPath, seg) {
			// Allow explicitly published files inside /.milo/uploads/ (excluding .part_ and .thumbs)
			if seg == "/.milo/" && strings.Contains(lowerPath, "/.milo/uploads/") && !strings.Contains(lowerPath, "/.milo/uploads/.") {
				continue
			}
			return true
		}
	}

	// Block exact credential / key / Milo persisted state filenames
	switch base {
	case ".env", ".netrc", ".npmrc", ".pypirc", ".git-credentials",
		"local_auth_token", "state.json", "state_v1.json", "secrets.json", "secrets.yaml", "secrets.yml",
		"workspace_state.json", "workspace_state.json.bak", "provider_secrets.json", "provider_secrets.json.bak",
		"host_identity.json", "host_credentials.json", "remote_hosts.json", "client_x25519.key",
		"tailscaled.state", "orch_state.json", "orchestrator_profiles.json", "cli_known_hosts.json",
		"credentials.json", "service-account.json", "service_account.json",
		"id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "authorized_keys", "known_hosts":
		return true
	}
	if strings.HasPrefix(base, ".env.") && !strings.HasSuffix(base, ".example") && !strings.HasSuffix(base, ".sample") && !strings.HasSuffix(base, ".template") {
		return true
	}
	if strings.HasPrefix(base, "id_rsa.") || strings.HasPrefix(base, "id_ed25519.") || strings.HasPrefix(base, "e2ee_") || strings.HasPrefix(base, "tailscaled.") {
		return true
	}

	// Block private key / keystore extensions
	switch strings.ToLower(filepath.Ext(base)) {
	case ".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".kdbx", ".ppk":
		return true
	}
	return false
}

// SanitizePublishedFileName keeps safe ASCII/Unicode-clean basename characters for attachment URLs.
func SanitizePublishedFileName(name string) string {
	base := filepath.Base(strings.TrimSpace(name))
	if base == "" || base == "." || base == ".." {
		base = "attachment.bin"
	}
	var sb strings.Builder
	for _, r := range base {
		switch {
		case (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '-' || r == '_' || r == '.':
			sb.WriteRune(r)
		default:
			sb.WriteByte('_')
		}
	}
	safe := strings.Trim(sb.String(), "._")
	if safe == "" {
		safe = "attachment.bin"
	}
	if len(safe) > 120 {
		ext := filepath.Ext(safe)
		if len(ext) > 16 {
			ext = ""
		}
		safe = safe[:120-len(ext)] + ext
	}
	return safe
}

func uniquePublishedFileName(name string) string {
	seq := atomic.AddUint64(&publishAttachmentSeq, 1)
	return fmt.Sprintf("%d_%d_%s", time.Now().UnixMilli(), seq, SanitizePublishedFileName(name))
}

func extensionForMime(mimeType string) string {
	mt := strings.ToLower(strings.TrimSpace(strings.Split(mimeType, ";")[0]))
	switch mt {
	case "image/png":
		return ".png"
	case "image/jpeg", "image/jpg":
		return ".jpg"
	case "image/webp":
		return ".webp"
	case "image/gif":
		return ".gif"
	case "image/heic":
		return ".heic"
	case "image/svg+xml":
		return ".svg"
	case "video/mp4":
		return ".mp4"
	case "video/quicktime":
		return ".mov"
	case "video/webm":
		return ".webm"
	case "video/x-matroska":
		return ".mkv"
	case "audio/mpeg":
		return ".mp3"
	case "audio/wav", "audio/x-wav":
		return ".wav"
	case "audio/mp4", "audio/x-m4a":
		return ".m4a"
	case "audio/ogg":
		return ".ogg"
	case "application/pdf":
		return ".pdf"
	case "application/json":
		return ".json"
	case "text/markdown":
		return ".md"
	case "text/csv":
		return ".csv"
	case "text/plain":
		return ".txt"
	case "application/zip":
		return ".zip"
	default:
		return ".bin"
	}
}

// InferAttachmentKind normalizes attachment kind to IMAGE, VIDEO, or FILE.
func InferAttachmentKind(explicitKind, fileName, mimeType string) string {
	k := strings.ToUpper(strings.TrimSpace(explicitKind))
	if k == "IMAGE" || k == "CAMERA_PHOTO" || k == "VIDEO" || k == "FILE" {
		if k == "CAMERA_PHOTO" {
			return "IMAGE"
		}
		// Still promote obvious image/video if explicitKind was generic FILE
		if k != "FILE" {
			return k
		}
	}
	mt := strings.ToLower(strings.TrimSpace(strings.Split(mimeType, ";")[0]))
	if strings.HasPrefix(mt, "image/") {
		return "IMAGE"
	}
	if strings.HasPrefix(mt, "video/") {
		return "VIDEO"
	}
	switch strings.ToLower(filepath.Ext(fileName)) {
	case ".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic", ".heif", ".bmp", ".tiff", ".avif":
		return "IMAGE"
	case ".mp4", ".mov", ".m4v", ".webm", ".mkv", ".avi", ".3gp":
		return "VIDEO"
	}
	return "FILE"
}

func isInsideUploadsDir(uploadsDir, candidate string) (string, bool) {
	if strings.TrimSpace(uploadsDir) == "" || strings.TrimSpace(candidate) == "" {
		return "", false
	}
	upAbs, err := filepath.Abs(uploadsDir)
	if err != nil {
		return "", false
	}
	upReal, err := resolveSymlinkAware(upAbs)
	if err != nil {
		return "", false
	}
	candAbs, err := filepath.Abs(candidate)
	if err != nil {
		return "", false
	}
	candReal, err := resolveSymlinkAware(candAbs)
	if err != nil {
		return "", false
	}
	rel, err := filepath.Rel(upReal, candReal)
	if err != nil || rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
		return "", false
	}
	// Reject internal hidden/temp files (.part_*, .thumbs/*)
	if strings.HasPrefix(rel, ".") || strings.Contains(filepath.ToSlash(rel), "/.") {
		return "", false
	}
	return candReal, true
}

// Check both the requested name and the resolved target. Only discount the
// managed workspace prefix itself, never private directories within a project.
func sensitiveWorkspaceFile(root, path string) bool {
	if !filepath.IsAbs(path) {
		path = filepath.Join(root, path)
	}
	path = filepath.Clean(path)
	rel, err := filepath.Rel(root, path)
	if err != nil || !filepath.IsLocal(rel) {
		return true
	}
	// Keep the leading separator so a first-level .ssh or .milo is checked too.
	if strings.Contains("/"+strings.ToLower(filepath.ToSlash(rel)), "/.milo/") || IsSensitiveAttachmentPath(string(filepath.Separator)+rel) {
		return true
	}
	parent := filepath.Dir(root)
	container := filepath.Dir(parent)
	if filepath.Base(container) == "worktrees" && filepath.Base(filepath.Dir(container)) == ".milo" {
		// .milo/worktrees/<project>/<session>
		return IsSensitiveAttachmentPath(filepath.Join(filepath.Dir(filepath.Dir(container)), filepath.Base(parent), filepath.Base(root), rel))
	}
	if filepath.Base(parent) == "standalone_workspaces" && filepath.Base(container) == ".milo" {
		return IsSensitiveAttachmentPath(filepath.Join(filepath.Dir(container), filepath.Base(root), rel))
	}
	return IsSensitiveAttachmentPath(path)
}

// PublishAttachmentFromPath validates that rawPath resides inside workdir or uploadsDir,
// rejects sensitive files / symlinks escaping root / oversized files, copies into uploadsDir
// if needed, and returns a normalized proto.Attachment ready for client rendering & download.
func PublishAttachmentFromPath(workdir, uploadsDir, rawPath, displayName, explicitKind string) (proto.Attachment, string, error) {
	if strings.TrimSpace(uploadsDir) == "" {
		return proto.Attachment{}, "", fmt.Errorf("uploads directory is not configured")
	}
	if err := os.MkdirAll(uploadsDir, 0o700); err != nil {
		return proto.Attachment{}, "", err
	}
	p := strings.TrimSpace(rawPath)
	if p == "" {
		return proto.Attachment{}, "", fmt.Errorf("path is required")
	}
	if strings.HasPrefix(strings.ToLower(p), "file://") {
		if u, uErr := url.Parse(p); uErr == nil && u.Path != "" {
			p = u.Path
		}
	}
	// Accept relative /v1/attachments/<fileName> directly
	if strings.HasPrefix(p, "/v1/attachments/") {
		base := filepath.Base(strings.SplitN(strings.TrimPrefix(p, "/v1/attachments/"), "?", 2)[0])
		p = filepath.Join(uploadsDir, base)
	}

	var resolvedPath string
	alreadyInUploads := false
	if upPath, ok := isInsideUploadsDir(uploadsDir, p); ok {
		resolvedPath = upPath
		alreadyInUploads = true
	} else {
		base, real, err := resolveWorkspaceRoot(workdir)
		if err != nil {
			return proto.Attachment{}, "", err
		}
		safePath, err := resolveSafeWorkdirPathWithBase(base, real, p)
		if err != nil {
			return proto.Attachment{}, "", fmt.Errorf("仅允许发送当前工作区或附件目录内的文件：%w", err)
		}
		if sensitiveWorkspaceFile(real, safePath) || sensitiveWorkspaceFile(base, p) {
			return proto.Attachment{}, "", fmt.Errorf("出于安全限制，禁止对外发送敏感凭证或密钥文件：%s", filepath.Base(safePath))
		}
		resolvedPath = safePath
	}

	st, err := os.Lstat(resolvedPath)
	if err != nil {
		return proto.Attachment{}, "", fmt.Errorf("无法读取文件：%w", err)
	}
	if st.IsDir() || !st.Mode().IsRegular() {
		return proto.Attachment{}, "", fmt.Errorf("只能发送常规文件（不支持目录或特殊设备文件）")
	}
	if st.Size() <= 0 {
		return proto.Attachment{}, "", fmt.Errorf("文件内容为空，无法发送")
	}
	if st.Size() > MaxPublishAttachmentBytes {
		return proto.Attachment{}, "", fmt.Errorf("文件大小超过 512 MiB 上限")
	}

	labelName := strings.TrimSpace(displayName)
	if labelName == "" {
		labelName = filepath.Base(resolvedPath)
	}

	destPath := resolvedPath
	fileName := filepath.Base(resolvedPath)
	if !alreadyInUploads {
		fileName = uniquePublishedFileName(labelName)
		destPath = filepath.Join(uploadsDir, fileName)
		srcF, oErr := os.Open(resolvedPath)
		if oErr != nil {
			return proto.Attachment{}, "", oErr
		}
		tmpF, tErr := os.CreateTemp(uploadsDir, ".pub_*")
		if tErr != nil {
			_ = srcF.Close()
			return proto.Attachment{}, "", tErr
		}
		tmpPath := tmpF.Name()
		cleanup := true
		defer func() {
			if cleanup {
				_ = os.Remove(tmpPath)
			}
		}()
		n, cErr := io.Copy(tmpF, io.LimitReader(srcF, MaxPublishAttachmentBytes+1))
		_ = srcF.Close()
		closeErr := tmpF.Close()
		if cErr != nil {
			return proto.Attachment{}, "", cErr
		}
		if closeErr != nil {
			return proto.Attachment{}, "", closeErr
		}
		if n > MaxPublishAttachmentBytes {
			return proto.Attachment{}, "", fmt.Errorf("文件大小超过 512 MiB 上限")
		}
		_ = os.Chmod(tmpPath, 0o600)
		if rErr := os.Rename(tmpPath, destPath); rErr != nil {
			return proto.Attachment{}, "", rErr
		}
		cleanup = false
	}

	mimeType := DetectFileMimeType(destPath, labelName)
	kind := InferAttachmentKind(explicitKind, labelName, mimeType)
	dlPath := "/v1/attachments/" + fileName
	uriCopy := dlPath
	remoteCopy := dlPath
	mimeCopy := mimeType
	att := proto.Attachment{
		ID:         fmt.Sprintf("att_%d_%d", time.Now().UnixMilli(), atomic.AddUint64(&publishAttachmentSeq, 1)),
		Kind:       kind,
		Name:       labelName,
		URIString:  &uriCopy,
		RemotePath: &remoteCopy,
		MimeType:   &mimeCopy,
		SizeBytes:  st.Size(),
	}
	return att, destPath, nil
}

// PublishAttachmentBytes writes raw model-generated media/file bytes into uploadsDir atomically
// and returns a normalized proto.Attachment.
func PublishAttachmentBytes(uploadsDir, fileName, mimeType, explicitKind string, data []byte) (proto.Attachment, string, error) {
	if strings.TrimSpace(uploadsDir) == "" {
		return proto.Attachment{}, "", fmt.Errorf("uploads directory is not configured")
	}
	if len(data) == 0 {
		return proto.Attachment{}, "", fmt.Errorf("empty attachment payload")
	}
	if int64(len(data)) > MaxPublishAttachmentBytes {
		return proto.Attachment{}, "", fmt.Errorf("attachment exceeds 512 MiB limit")
	}
	if err := os.MkdirAll(uploadsDir, 0o700); err != nil {
		return proto.Attachment{}, "", err
	}
	display := strings.TrimSpace(fileName)
	if display == "" {
		display = "model_output" + extensionForMime(mimeType)
	} else if filepath.Ext(display) == "" && strings.TrimSpace(mimeType) != "" {
		display += extensionForMime(mimeType)
	}
	storedName := uniquePublishedFileName(display)
	destPath := filepath.Join(uploadsDir, storedName)
	tmpF, err := os.CreateTemp(uploadsDir, ".pub_*")
	if err != nil {
		return proto.Attachment{}, "", err
	}
	tmpPath := tmpF.Name()
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.Remove(tmpPath)
		}
	}()
	if _, err := tmpF.Write(data); err != nil {
		_ = tmpF.Close()
		return proto.Attachment{}, "", err
	}
	if err := tmpF.Close(); err != nil {
		return proto.Attachment{}, "", err
	}
	_ = os.Chmod(tmpPath, 0o600)
	if err := os.Rename(tmpPath, destPath); err != nil {
		return proto.Attachment{}, "", err
	}
	cleanup = false

	detectedMime := strings.TrimSpace(mimeType)
	if detectedMime == "" || detectedMime == "application/octet-stream" {
		detectedMime = DetectFileMimeType(destPath, display)
	}
	kind := InferAttachmentKind(explicitKind, display, detectedMime)
	dlPath := "/v1/attachments/" + storedName
	uriCopy := dlPath
	remoteCopy := dlPath
	mimeCopy := detectedMime
	att := proto.Attachment{
		ID:         fmt.Sprintf("att_%d_%d", time.Now().UnixMilli(), atomic.AddUint64(&publishAttachmentSeq, 1)),
		Kind:       kind,
		Name:       display,
		URIString:  &uriCopy,
		RemotePath: &remoteCopy,
		MimeType:   &mimeCopy,
		SizeBytes:  int64(len(data)),
	}
	return att, destPath, nil
}

// ExtractMCPContentMedia parses MCP tool result JSON for binary image/audio/resource blobs,
// publishes them into uploadsDir, and returns a clean compact summary safe for LLM context.
func ExtractMCPContentMedia(rawJSON, uploadsDir string) ([]proto.Attachment, string) {
	trimmed := strings.TrimSpace(rawJSON)
	if trimmed == "" || !strings.HasPrefix(trimmed, "{") {
		return nil, rawJSON
	}
	var payload struct {
		Content []struct {
			Type     string `json:"type"`
			Text     string `json:"text"`
			Data     string `json:"data"`
			MimeType string `json:"mimeType"`
			URI      string `json:"uri"`
			Name     string `json:"name"`
			Resource *struct {
				URI      string `json:"uri"`
				MimeType string `json:"mimeType"`
				Blob     string `json:"blob"`
				Text     string `json:"text"`
			} `json:"resource"`
		} `json:"content"`
	}
	if json.Unmarshal([]byte(trimmed), &payload) != nil || len(payload.Content) == 0 {
		return nil, rawJSON
	}
	var atts []proto.Attachment
	var summaryParts []string
	hasMedia := false
	for idx, item := range payload.Content {
		switch strings.ToLower(strings.TrimSpace(item.Type)) {
		case "text":
			if strings.TrimSpace(item.Text) != "" {
				summaryParts = append(summaryParts, item.Text)
			}
		case "image", "audio":
			rawB64 := strings.TrimSpace(item.Data)
			if rawB64 == "" {
				continue
			}
			dec, err := base64.StdEncoding.DecodeString(rawB64)
			if err != nil || len(dec) == 0 {
				continue
			}
			mt := strings.TrimSpace(item.MimeType)
			if mt == "" {
				if strings.EqualFold(item.Type, "image") {
					mt = "image/png"
				} else {
					mt = "audio/mpeg"
				}
			}
			name := strings.TrimSpace(item.Name)
			if name == "" {
				name = fmt.Sprintf("mcp_%s_%d%s", strings.ToLower(item.Type), idx+1, extensionForMime(mt))
			}
			if att, _, pErr := PublishAttachmentBytes(uploadsDir, name, mt, "", dec); pErr == nil {
				hasMedia = true
				atts = append(atts, att)
				rp := ""
				if att.RemotePath != nil {
					rp = *att.RemotePath
				}
				summaryParts = append(summaryParts, fmt.Sprintf("[已自动附加媒体: %s (%s)]", att.Name, rp))
			}
		case "resource":
			if item.Resource != nil && strings.TrimSpace(item.Resource.Blob) != "" {
				dec, err := base64.StdEncoding.DecodeString(strings.TrimSpace(item.Resource.Blob))
				if err == nil && len(dec) > 0 {
					name := filepath.Base(item.Resource.URI)
					if name == "" || name == "." || name == "/" {
						name = fmt.Sprintf("mcp_resource_%d%s", idx+1, extensionForMime(item.Resource.MimeType))
					}
					if att, _, pErr := PublishAttachmentBytes(uploadsDir, name, item.Resource.MimeType, "", dec); pErr == nil {
						hasMedia = true
						atts = append(atts, att)
						rp := ""
						if att.RemotePath != nil {
							rp = *att.RemotePath
						}
						summaryParts = append(summaryParts, fmt.Sprintf("[已自动附加资源: %s (%s)]", att.Name, rp))
					}
				}
			} else if item.Resource != nil && strings.TrimSpace(item.Resource.Text) != "" {
				summaryParts = append(summaryParts, item.Resource.Text)
			}
		}
	}
	if !hasMedia {
		return nil, rawJSON
	}
	return atts, strings.Join(summaryParts, "\n")
}

// ParseAgyACPUpdateMedia extracts non-text media/resource blocks (image/audio/resource/resource_link)
// from an Antigravity ACP session/update payload and publishes them to uploadsDir.
func ParseAgyACPUpdateMedia(raw json.RawMessage, workdir, uploadsDir string) []proto.Attachment {
	if len(raw) == 0 || strings.TrimSpace(uploadsDir) == "" {
		return nil
	}
	var u struct {
		SessionUpdate string          `json:"sessionUpdate"`
		Content       json.RawMessage `json:"content"`
	}
	if json.Unmarshal(raw, &u) != nil {
		return nil
	}
	if u.SessionUpdate != "agent_message_chunk" && u.SessionUpdate != "tool_call_update" {
		return nil
	}
	type acpMediaBlock struct {
		Type     string `json:"type"`
		Data     string `json:"data"`
		MimeType string `json:"mimeType"`
		URI      string `json:"uri"`
		Name     string `json:"name"`
		Resource *struct {
			URI      string `json:"uri"`
			MimeType string `json:"mimeType"`
			Blob     string `json:"blob"`
		} `json:"resource"`
	}
	var blocks []acpMediaBlock
	trimmed := bytesTrimSpace(u.Content)
	if len(trimmed) == 0 {
		return nil
	}
	if trimmed[0] == '[' {
		_ = json.Unmarshal(trimmed, &blocks)
	} else if trimmed[0] == '{' {
		var single acpMediaBlock
		if json.Unmarshal(trimmed, &single) == nil {
			blocks = []acpMediaBlock{single}
		}
	}
	var out []proto.Attachment
	for idx, b := range blocks {
		switch strings.ToLower(strings.TrimSpace(b.Type)) {
		case "image", "audio":
			if strings.TrimSpace(b.Data) != "" {
				if dec, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b.Data)); err == nil && len(dec) > 0 {
					mt := strings.TrimSpace(b.MimeType)
					if mt == "" && strings.EqualFold(b.Type, "image") {
						mt = "image/png"
					}
					name := strings.TrimSpace(b.Name)
					if name == "" {
						name = fmt.Sprintf("acp_%s_%d%s", strings.ToLower(b.Type), idx+1, extensionForMime(mt))
					}
					if att, _, err := PublishAttachmentBytes(uploadsDir, name, mt, "", dec); err == nil {
						out = append(out, att)
					}
				}
			} else if strings.TrimSpace(b.URI) != "" {
				if att, _, err := PublishAttachmentFromPath(workdir, uploadsDir, b.URI, b.Name, ""); err == nil {
					out = append(out, att)
				}
			}
		case "resource", "resource_link":
			if b.Resource != nil && strings.TrimSpace(b.Resource.Blob) != "" {
				if dec, err := base64.StdEncoding.DecodeString(strings.TrimSpace(b.Resource.Blob)); err == nil && len(dec) > 0 {
					name := filepath.Base(b.Resource.URI)
					if name == "" || name == "." || name == "/" {
						name = fmt.Sprintf("acp_resource_%d%s", idx+1, extensionForMime(b.Resource.MimeType))
					}
					if att, _, err := PublishAttachmentBytes(uploadsDir, name, b.Resource.MimeType, "", dec); err == nil {
						out = append(out, att)
					}
				}
			} else if uri := strings.TrimSpace(b.URI); uri != "" && (strings.HasPrefix(uri, "file://") || strings.HasPrefix(uri, "/") || strings.HasPrefix(uri, "./")) {
				if att, _, err := PublishAttachmentFromPath(workdir, uploadsDir, uri, b.Name, ""); err == nil {
					out = append(out, att)
				}
			}
		}
	}
	return out
}

func bytesTrimSpace(b []byte) []byte {
	return []byte(strings.TrimSpace(string(b)))
}

var markdownLocalMediaRe = regexp.MustCompile(`!\[([^\]]*)\]\(([^)\n]+)\)`)

// NormalizeMarkdownLocalMedia scans assistant Markdown outside fenced code blocks for
// `![alt](localPath)` referencing existing non-sensitive files inside workdir or uploadsDir,
// publishes them to uploadsDir, rewrites targets to `/v1/attachments/<fileName>`, and returns
// the published attachments for message metadata.
func NormalizeMarkdownLocalMedia(text, workdir, uploadsDir string) (string, []proto.Attachment) {
	if strings.TrimSpace(text) == "" || !strings.Contains(text, "![") || strings.TrimSpace(uploadsDir) == "" {
		return text, nil
	}
	lines := strings.Split(text, "\n")
	inFence := false
	var atts []proto.Attachment
	seenPath := map[string]string{}
	changed := false

	for i, line := range lines {
		trimmed := strings.TrimSpace(line)
		if strings.HasPrefix(trimmed, "```") {
			inFence = !inFence
			continue
		}
		if inFence || !strings.Contains(line, "![") {
			continue
		}
		newLine := markdownLocalMediaRe.ReplaceAllStringFunc(line, func(match string) string {
			sub := markdownLocalMediaRe.FindStringSubmatch(match)
			if len(sub) < 3 {
				return match
			}
			alt := sub[1]
			rawTarget := strings.TrimSpace(sub[2])
			target := rawTarget
			if strings.HasPrefix(target, "<") && strings.Contains(target, ">") {
				target = strings.TrimSpace(target[1:strings.Index(target, ">")])
			} else if qIdx := strings.Index(target, " \""); qIdx > 0 && strings.HasSuffix(target, "\"") {
				target = strings.TrimSpace(target[:qIdx])
			}
			lower := strings.ToLower(target)
			// Leave external web URLs and data URIs untouched
			if strings.HasPrefix(lower, "http://") || strings.HasPrefix(lower, "https://") || strings.HasPrefix(lower, "data:") {
				return match
			}
			if dl, ok := seenPath[target]; ok {
				return fmt.Sprintf("![%s](%s)", alt, dl)
			}
			att, _, err := PublishAttachmentFromPath(workdir, uploadsDir, target, strings.TrimSpace(alt), "")
			if err != nil || att.RemotePath == nil || *att.RemotePath == "" {
				return match
			}
			seenPath[target] = *att.RemotePath
			atts = DeduplicateAttachments(atts, att)
			if *att.RemotePath != rawTarget {
				changed = true
			}
			return fmt.Sprintf("![%s](%s)", alt, *att.RemotePath)
		})
		lines[i] = newLine
	}
	if !changed {
		return text, atts
	}
	return strings.Join(lines, "\n"), atts
}

// DeduplicateAttachments appends incoming attachments while avoiding duplicate ID or RemotePath.
func DeduplicateAttachments(existing []proto.Attachment, incoming ...proto.Attachment) []proto.Attachment {
	out := make([]proto.Attachment, 0, len(existing)+len(incoming))
	seenID := make(map[string]struct{}, len(existing)+len(incoming))
	seenRemote := make(map[string]struct{}, len(existing)+len(incoming))
	addOne := func(a proto.Attachment) {
		if a.ID != "" {
			if _, dup := seenID[a.ID]; dup {
				return
			}
		}
		rp := ""
		if a.RemotePath != nil {
			rp = strings.TrimSpace(*a.RemotePath)
		}
		if rp != "" {
			if _, dup := seenRemote[rp]; dup {
				return
			}
		}
		if a.ID != "" {
			seenID[a.ID] = struct{}{}
		}
		if rp != "" {
			seenRemote[rp] = struct{}{}
		}
		out = append(out, a)
	}
	for _, a := range existing {
		addOne(a)
	}
	for _, a := range incoming {
		addOne(a)
	}
	return out
}

// FormatAssistantAttachmentHistoryContext returns a concise text-only summary of attachments
// previously delivered by the assistant so multi-turn APIs (OpenAI/Anthropic) never receive
// illegal binary image blocks on role="assistant".
func FormatAssistantAttachmentHistoryContext(atts []proto.Attachment) string {
	if len(atts) == 0 {
		return ""
	}
	var sb strings.Builder
	sb.WriteString("\n\n[已发送给用户的附件]\n")
	for _, a := range atts {
		name := strings.TrimSpace(a.Name)
		if name == "" {
			name = "attachment"
		}
		kind := strings.TrimSpace(a.Kind)
		if kind == "" {
			kind = "FILE"
		}
		sb.WriteString("- ")
		sb.WriteString(name)
		sb.WriteString(" (")
		sb.WriteString(kind)
		if a.SizeBytes > 0 {
			sb.WriteString(fmt.Sprintf(", %d bytes", a.SizeBytes))
		}
		sb.WriteString(")")
		if a.RemotePath != nil && strings.TrimSpace(*a.RemotePath) != "" {
			sb.WriteString(": ")
			sb.WriteString(strings.TrimSpace(*a.RemotePath))
		}
		sb.WriteByte('\n')
	}
	return sb.String()
}
