package server

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/color"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"time"

	"milo.nexusai/daemon/internal/providers"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func makeTestPNGBytes(t *testing.T, w, h int) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			img.Set(x, y, color.RGBA{R: 40, G: 120, B: 220, A: 255})
		}
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestAttachmentUploadAbortAndOwnerIsolation(t *testing.T) {
	srv, ts := setupTestServer(t)
	tok := srv.Store.LocalAuthToken()
	defer ts.Close()

	// Start a chunked upload via WS RPC as dev:alice
	chunkParams, _ := json.Marshal(map[string]any{
		"uploadId":   "up_abort_test_1",
		"name":       "video.mp4",
		"kind":       "VIDEO",
		"offset":     0,
		"dataBase64": base64.StdEncoding.EncodeToString([]byte("partial-video-bytes")),
		"eof":        false,
	})
	res := srv.executeSyncRPCForClient("dev:alice", "", nil, nil, nil, proto.RpcEnvelope{ID: "c1", Method: "attachment.uploadChunk", Params: chunkParams})
	if res.Error != "" {
		t.Fatalf("uploadChunk failed: %s", res.Error)
	}
	partPath := filepath.Join(srv.Store.UploadsDir(), ".part_up_abort_test_1")
	if _, err := os.Stat(partPath); err != nil {
		t.Fatalf("expected partial upload file to exist: %v", err)
	}

	// Another client cannot abort alice's upload
	abortParams, _ := json.Marshal(map[string]any{"uploadId": "up_abort_test_1"})
	badRes := srv.executeSyncRPCForClient("dev:bob", "", nil, nil, nil, proto.RpcEnvelope{ID: "c2", Method: "attachment.uploadAbort", Params: abortParams})
	if badRes.Error == "" {
		t.Fatalf("expected bob to be rejected aborting alice's upload")
	}

	// Alice aborts cleanly
	okRes := srv.executeSyncRPCForClient("dev:alice", "", nil, nil, nil, proto.RpcEnvelope{ID: "c3", Method: "attachment.uploadAbort", Params: abortParams})
	if okRes.Error != "" {
		t.Fatalf("alice uploadAbort failed: %s", okRes.Error)
	}
	if _, err := os.Stat(partPath); !os.IsNotExist(err) {
		t.Fatalf("expected partial file removed after abort")
	}

	// Also verify HTTP DELETE /v1/attachments?uploadId=...
	req, _ := http.NewRequest(http.MethodDelete, ts.URL+"/v1/attachments?uploadId=up_abort_http_2", nil)
	req.Header.Set("Authorization", "Bearer "+tok)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on DELETE /v1/attachments, got %d", resp.StatusCode)
	}
}

func TestAttachmentThumbHTTPAndRPC(t *testing.T) {
	srv, ts := setupTestServer(t)
	tok := srv.Store.LocalAuthToken()
	defer ts.Close()

	pngBytes := makeTestPNGBytes(t, 800, 600)
	fileName, _, err := srv.saveAttachmentBytes("big.png", "IMAGE", pngBytes)
	if err != nil {
		t.Fatal(err)
	}

	// Unauthenticated HTTP thumb must be rejected
	respUnauth, err := http.Get(ts.URL + "/v1/attachments/" + fileName + "/thumb")
	if err != nil {
		t.Fatal(err)
	}
	respUnauth.Body.Close()
	if respUnauth.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without auth, got %d", respUnauth.StatusCode)
	}

	// Cross-origin browser request must be rejected
	reqOrigin, _ := http.NewRequest(http.MethodGet, ts.URL+"/v1/attachments/"+fileName+"/thumb", nil)
	reqOrigin.Header.Set("Authorization", "Bearer "+tok)
	reqOrigin.Header.Set("Origin", "https://evil.example")
	respOrigin, err := http.DefaultClient.Do(reqOrigin)
	if err != nil {
		t.Fatal(err)
	}
	respOrigin.Body.Close()
	if respOrigin.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 on cross-origin thumb, got %d", respOrigin.StatusCode)
	}

	// Authorized HTTP thumb returns downscaled JPEG
	req, _ := http.NewRequest(http.MethodGet, ts.URL+"/v1/attachments/"+fileName+"/thumb?maxDim=200", nil)
	req.Header.Set("Authorization", "Bearer "+tok)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on authorized thumb, got %d", resp.StatusCode)
	}
	if ct := resp.Header.Get("Content-Type"); ct != "image/jpeg" {
		t.Fatalf("expected image/jpeg, got %q", ct)
	}

	// WS RPC attachment.thumb returns base64 JPEG with dimensions <= 200
	rpcParams, _ := json.Marshal(map[string]any{"fileName": fileName, "maxDim": 200})
	rpcRes := srv.executeSyncRPC(proto.RpcEnvelope{ID: "t1", Method: "attachment.thumb", Params: rpcParams})
	if rpcRes.Error != "" {
		t.Fatalf("attachment.thumb RPC failed: %s", rpcRes.Error)
	}
	var out struct {
		OK         bool   `json:"ok"`
		Width      int    `json:"width"`
		Height     int    `json:"height"`
		DataBase64 string `json:"dataBase64"`
	}
	if err := json.Unmarshal(rpcRes.Result, &out); err != nil || !out.OK || out.Width > 200 || out.Height > 200 || out.DataBase64 == "" {
		t.Fatalf("unexpected thumb RPC response: %s", string(rpcRes.Result))
	}

	// Legacy ?w=160 query parameter must also be respected (compat with older Android/Linux clients)
	reqW, _ := http.NewRequest(http.MethodGet, ts.URL+"/v1/attachments/"+fileName+"/thumb?w=160", nil)
	reqW.Header.Set("Authorization", "Bearer "+tok)
	respW, err := http.DefaultClient.Do(reqW)
	if err != nil {
		t.Fatal(err)
	}
	defer respW.Body.Close()
	if respW.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on ?w=160 thumb, got %d", respW.StatusCode)
	}
	if wHdr := respW.Header.Get("X-Milo-Thumb-Width"); wHdr != "160" {
		t.Fatalf("expected X-Milo-Thumb-Width=160 for ?w=160, got %q", wHdr)
	}
}

func TestPosterFrameScoringAndExifOrientation(t *testing.T) {
	// Pure black frame must be rejected as non-acceptable
	black := image.NewRGBA(image.Rect(0, 0, 120, 80))
	for y := 0; y < 80; y++ {
		for x := 0; x < 120; x++ {
			black.Set(x, y, color.RGBA{R: 2, G: 2, B: 2, A: 255})
		}
	}
	blackScore, blackOK := scorePosterFrame(black)
	if blackOK {
		t.Fatalf("expected pure black frame to be rejected, score=%v", blackScore)
	}

	// Textured mid-tone frame must be accepted with higher score than black
	rich := image.NewRGBA(image.Rect(0, 0, 120, 80))
	for y := 0; y < 80; y++ {
		for x := 0; x < 120; x++ {
			if (x/10+y/10)%2 == 0 {
				rich.Set(x, y, color.RGBA{R: 210, G: 150, B: 85, A: 255})
			} else {
				rich.Set(x, y, color.RGBA{R: 45, G: 70, B: 110, A: 255})
			}
		}
	}
	richScore, richOK := scorePosterFrame(rich)
	if !richOK || richScore <= blackScore {
		t.Fatalf("expected textured frame to be accepted with higher score: rich=(%v,%v) black=(%v,%v)", richScore, richOK, blackScore, blackOK)
	}

	// Candidate offsets for a 66s video should probe past dark fade-in intros
	offsets := candidateVideoPosterOffsets(66_000)
	if len(offsets) < 3 {
		t.Fatalf("expected multiple candidate offsets for 66s video, got %v", offsets)
	}

	// EXIF orientation 6 (rotate 90 CW) swaps width & height (120x80 -> 80x120)
	rot := applyExifOrientation(rich, 6)
	if rot.Bounds().Dx() != 80 || rot.Bounds().Dy() != 120 {
		t.Fatalf("expected rotated 80x120 bounds, got %dx%d", rot.Bounds().Dx(), rot.Bounds().Dy())
	}
}

func TestOrchestratorSendAttachmentAndRegenerateClearsAttachments(t *testing.T) {
	srv, ts := setupTestServer(t)
	tok := srv.Store.LocalAuthToken()
	defer ts.Close()

	workdir := t.TempDir()
	pngPath := filepath.Join(workdir, "diagram.png")
	if err := os.WriteFile(pngPath, makeTestPNGBytes(t, 64, 64), 0o600); err != nil {
		t.Fatal(err)
	}

	sessID := "sess_attach_test"
	asstID := "asst_attach_test"
	upsertSession(t, srv, proto.ChatSession{
		ID:           sessID,
		Title:        "Attach Test",
		ProviderName: "Antigravity",
		ModelName:    "Gemini 3.1 Pro",
		Messages: []proto.ChatMessage{
			{ID: "u1", IsUser: true, Text: "draw something"},
			{ID: asstID, IsUser: false, Text: "working..."},
		},
	})

	body, _ := json.Marshal(map[string]any{
		"sessionId":   sessID,
		"messageId":   asstID,
		"workdir":     workdir,
		"path":        "diagram.png",
		"displayName": "架构图.png",
	})
	req, _ := http.NewRequest(http.MethodPost, ts.URL+"/v1/orchestrator/chat/send-attachment", bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+tok)
	req.Header.Set("Content-Type", "application/json")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on send-attachment, got %d", resp.StatusCode)
	}

	sNow := sessionByID(srv, sessID)
	if len(sNow.Messages) != 2 || len(sNow.Messages[1].Attachments) != 1 {
		t.Fatalf("expected 1 assistant attachment, got %+v", sNow.Messages)
	}
	att := sNow.Messages[1].Attachments[0]
	if att.Kind != "IMAGE" || att.Name != "架构图.png" || att.RemotePath == nil || !strings.HasPrefix(*att.RemotePath, "/v1/attachments/") {
		t.Fatalf("unexpected attached metadata: %+v", att)
	}

	// chat.regenerate must clear prior assistant attachments before starting new generation
	regenParams, _ := json.Marshal(map[string]any{"sessionId": sessID, "assistantMessageId": asstID})
	// Use a valid prompt and a local provider so the real replacement path is exercised.
	mock := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		_, _ = io.WriteString(w, "data: {\"choices\":[{\"delta\":{\"content\":\"new answer\"}}]}\n\ndata: [DONE]\n\n")
	}))
	defer mock.Close()
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{"Custom": {APIKey: "test", BaseURL: mock.URL}})
	defer providers.SetRuntimeSecrets(nil)
	sNow.ProviderName, sNow.ModelName, sNow.Permission = "Custom", "test-model", "READ_ONLY"
	upsertSession(t, srv, sNow)
	rRes := srv.executeSyncRPC(proto.RpcEnvelope{ID: "r1", Method: "chat.regenerate", Params: regenParams})
	if rRes.Error != "" {
		t.Fatalf("chat.regenerate failed: %s", rRes.Error)
	}
	sAfter := sessionByID(srv, sessID)
	for deadline := time.Now().Add(5 * time.Second); sAfter.IsRunning && time.Now().Before(deadline); {
		time.Sleep(10 * time.Millisecond)
		sAfter = sessionByID(srv, sessID)
	}
	if len(sAfter.Messages) != 2 || sAfter.Messages[1].Text != "new answer" {
		t.Fatalf("regeneration failed: %+v", sAfter.Messages)
	}
	if len(sAfter.Messages[1].Attachments) != 0 {
		t.Fatalf("expected chat.regenerate to clear old assistant attachments, got %+v", sAfter.Messages[1].Attachments)
	}
}
