package orchestrator

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"math"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestBrowserCDPSecurityGuardrails(t *testing.T) {
	if _, err := dialCDP("ws://198.51.100.10:9222/devtools/browser/abc", 500*time.Millisecond, nil); err == nil {
		t.Fatalf("expected non-loopback CDP dial to be rejected")
	}

	st, err := store.New(t.TempDir(), 8787, "127.0.0.1")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	badURLs := []string{
		"file:///etc/passwd",
		"chrome://settings",
		"javascript:alert(1)",
		"data:text/html,<h1>hi</h1>",
		"http://169.254.169.254/latest/meta-data/",
		"http://127.0.0.1:8787/v1/health",
	}
	for _, u := range badURLs {
		if _, err := eng.validateBrowserNavigationURL(context.Background(), u); err == nil {
			t.Fatalf("expected validateBrowserNavigationURL to reject %q", u)
		}
	}
}

func TestPersistentBrowserLoginCookiesAndPortraitTakeover(t *testing.T) {
	if findLocalChromeBinary() == "" {
		t.Skip("no local Chrome/Chromium binary available for real CDP E2E test")
	}

	// Local mock web app with login form, session cookie, scrollable content, and horizontal slider.
	mux := http.NewServeMux()
	mux.HandleFunc("/login", func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			_ = r.ParseForm()
			if r.FormValue("username") == "alice@demo.local" && r.FormValue("password") == "SuperSecret!999" {
				http.SetCookie(w, &http.Cookie{
					Name:     "milo_auth",
					Value:    "logged_in_session_token",
					Path:     "/",
					HttpOnly: true,
					MaxAge:   3600,
				})
				http.Redirect(w, r, "/dashboard", http.StatusSeeOther)
				return
			}
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html>
<html>
<head><meta name="viewport" content="width=device-width, initial-scale=1"><title>Demo Portal Login</title></head>
<body style="font-family:sans-serif;padding:24px;min-height:1800px;background:#ffffff;">
  <h1>请登录 Demo 控制台</h1>
  <form method="POST" action="/login">
    <input id="user" name="username" type="email" placeholder="邮箱账号" style="display:block;width:100%;height:44px;margin-bottom:12px;" />
    <input id="pwd" name="password" type="password" placeholder="密码" style="display:block;width:100%;height:44px;margin-bottom:12px;" />
    <button id="submitBtn" type="submit" style="width:100%;height:48px;background:#111;color:#fff;">登录</button>
  </form>
  <div id="sliderBox" class="captcha-slider" role="slider" style="margin-top:24px;height:44px;background:#eee;position:relative;touch-action:none;">
    <div id="sliderState">0</div>
  </div>
  <script>
    let moved = 0;
    const sb = document.getElementById('sliderBox');
    sb.addEventListener('touchmove', (e) => {
      if (e.cancelable) e.preventDefault();
      if (e.touches && e.touches[0]) {
        moved = Math.round(e.touches[0].clientX);
        document.getElementById('sliderState').textContent = String(moved);
      }
    }, { passive: false });
  </script>
</body>
</html>`))
	})
	mux.HandleFunc("/dashboard", func(w http.ResponseWriter, r *http.Request) {
		c, err := r.Cookie("milo_auth")
		if err != nil || c.Value != "logged_in_session_token" {
			http.Redirect(w, r, "/login", http.StatusFound)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html>
<html>
<head><title>Demo Dashboard</title></head>
<body><h1>SECRET DASHBOARD OK</h1><p>Welcome back Alice!</p></body>
</html>`))
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()

	dataDir := t.TempDir()
	st, err := store.New(dataDir, 8787, "127.0.0.1")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()
	eng.getBrowserManager().allowLoopbackForTest = true

	ctx := context.Background()
	botID := "bot_demo_browser"

	if _, tabErr := eng.getBrowserManager().getOrCreateTab(ctx, botID); tabErr != nil {
		t.Fatalf("getOrCreateTab failed: %v", tabErr)
	}

	// 1. Bot opens /dashboard -> redirected to /login -> loginWallDetected MUST be true.
	openJSON, err := eng.BotBrowserOpen(ctx, botID, srv.URL+"/dashboard", false)
	if err != nil {
		t.Fatalf("BotBrowserOpen failed: %v", err)
	}
	var openRes struct {
		URL               string `json:"url"`
		Title             string `json:"title"`
		LoginWallDetected bool   `json:"loginWallDetected"`
	}
	if err := json.Unmarshal([]byte(openJSON), &openRes); err != nil {
		t.Fatalf("unmarshal openJSON: %v", err)
	}
	if !openRes.LoginWallDetected {
		t.Fatalf("expected loginWallDetected=true on login page, got %+v", openRes)
	}

	// 2. Bot requests portrait takeover card -> captures instant compact portrait poster.
	tStartCard := time.Now()
	_, err = eng.BotBrowserRequestTakeover(ctx, botID, "请登录 Demo 控制台", "填完账号密码后交还给我", "")
	if err != nil {
		t.Fatalf("BotBrowserRequestTakeover failed: %v", err)
	}
	card := eng.consumePendingBrowserTakeover(botID)
	if card == nil {
		t.Fatalf("expected pending browser takeover card")
	}
	if card.Kind != "BROWSER" || card.ViewportMode != "MOBILE" || card.ViewportWidth != 390 {
		t.Fatalf("unexpected takeover card viewport: %+v", card)
	}
	if card.PreviewBase64 == "" || len(card.PreviewBase64) > maxPreviewBase64Chars {
		t.Fatalf("expected compact previewBase64 poster, got len=%d", len(card.PreviewBase64))
	}
	t.Logf("Portrait takeover card + instant poster ready in %dms (poster=%d bytes b64)", time.Since(tStartCard).Milliseconds(), len(card.PreviewBase64))

	// 3. Phone attaches live fullscreen portrait stream (should be blazing fast on warm Chrome!).
	var pushedFrames atomic.Int32
	var lastSeq atomic.Uint64
	var mu sync.Mutex
	var lastFrame proto.BrowserFrameEvent

	tAttach := time.Now()
	stAttach, err := eng.AttachBrowserTakeover(ctx, "test_phone_1", BrowserTakeoverAttachParams{
		SessionID:    botID,
		Mode:         "fullscreen",
		ViewportMode: "MOBILE",
		Width:        390,
		Height:       780,
	}, func(raw []byte) bool {
		var env proto.RpcEnvelope
		if json.Unmarshal(raw, &env) == nil && env.Type == proto.EventBrowserFrame && env.BrowserFrame != nil {
			pushedFrames.Add(1)
			lastSeq.Store(env.BrowserFrame.Seq)
			mu.Lock()
			lastFrame = *env.BrowserFrame
			mu.Unlock()
			return true
		}
		return false
	})
	if err != nil {
		t.Fatalf("AttachBrowserTakeover failed: %v", err)
	}
	t.Logf("Warm fullscreen attach + first frame returned in %dms", time.Since(tAttach).Milliseconds())
	if stAttach.FrameBase64 == "" || !stAttach.HasPasswordField {
		t.Fatalf("expected immediate frame and HasPasswordField=true, got frameLen=%d hasPwd=%v", len(stAttach.FrameBase64), stAttach.HasPasswordField)
	}

	// 4. Test real horizontal slider touch drag BEFORE wheel scroll (100% stationary viewport under heavy CPU load),
	// then verify vertical scroll advances window.scrollY > 0 & PNG snapshot returns valid PNG bytes.
	tab := eng.getBrowserManager().tabs[botID]
	rectRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
		"expression":    `(() => { const r = document.getElementById('sliderBox').getBoundingClientRect(); return JSON.stringify({x: r.left + 12, y: r.top + r.height/2, w: r.width}); })()`,
		"returnByValue": true,
	})
	var rectWrap struct {
		Result struct {
			Value string `json:"value"`
		} `json:"result"`
	}
	var sr struct {
		X float64 `json:"x"`
		Y float64 `json:"y"`
		W float64 `json:"w"`
	}
	if json.Unmarshal(rectRaw, &rectWrap) == nil && json.Unmarshal([]byte(rectWrap.Result.Value), &sr) == nil && sr.W > 20 {
		if _, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{
			SessionID:  botID,
			Action:     "drag",
			X:          sr.X / 390.0,
			Y:          sr.Y / 780.0,
			X2:         (sr.X + sr.W*0.7) / 390.0,
			Y2:         sr.Y / 780.0,
			DurationMs: 120,
			Steps:      6,
		}); err != nil {
			t.Fatalf("drag input failed: %v", err)
		}
		sliderRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
			"expression":    `Number(document.getElementById('sliderState').textContent || '0')`,
			"returnByValue": true,
		})
		var sliderOut struct {
			Result struct {
				Value float64 `json:"value"`
			} `json:"result"`
		}
		if json.Unmarshal(sliderRaw, &sliderOut) != nil || sliderOut.Result.Value <= 50 {
			t.Fatalf("expected horizontal slider touch drag to move sliderState > 50, got %s", string(sliderRaw))
		}
	}

	if _, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{
		SessionID: botID,
		Action:    "scroll",
		X:         0.5,
		Y:         0.5,
		DeltaY:    400,
	}); err != nil {
		t.Fatalf("scroll input failed: %v", err)
	}
	var scrolledOK bool
	for i := 0; i < 8; i++ {
		time.Sleep(60 * time.Millisecond)
		scrollRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": "window.scrollY", "returnByValue": true})
		var scrollOut struct {
			Result struct {
				Value float64 `json:"value"`
			} `json:"result"`
		}
		if json.Unmarshal(scrollRaw, &scrollOut) == nil && scrollOut.Result.Value > 0 {
			scrolledOK = true
			break
		}
	}
	if !scrolledOK {
		t.Fatalf("expected vertical scroll to advance window.scrollY > 0")
	}

	// Ack any received frame and verify PNG snapshot returns valid PNG bytes.
	if seq := lastSeq.Load(); seq > 0 {
		eng.AckBrowserTakeoverFrame("test_phone_1", botID, seq)
	}
	pngB64, _, _, err := eng.SnapshotBrowserTakeoverPNG(ctx, botID)
	if err != nil || pngB64 == "" {
		t.Fatalf("SnapshotBrowserTakeoverPNG failed: %v", err)
	}
	pngBytes, decErr := base64.StdEncoding.DecodeString(pngB64)
	if decErr != nil || len(pngBytes) < 8 || string(pngBytes[:4]) != "\x89PNG" {
		t.Fatalf("invalid PNG header from SnapshotBrowserTakeoverPNG")
	}

	// 5. Switch to DESKTOP and back to MOBILE seamlessly.
	deskSt, err := eng.ResizeBrowserTakeover(ctx, botID, "DESKTOP", 1280, 840)
	if err != nil || deskSt.ViewportMode != "DESKTOP" || deskSt.ViewportWidth != 1280 {
		t.Fatalf("expected DESKTOP viewport after resize, got %+v err=%v", deskSt, err)
	}
	mobSt, err := eng.ResizeBrowserTakeover(ctx, botID, "MOBILE", 390, 780)
	if err != nil || mobSt.ViewportMode != "MOBILE" || mobSt.ViewportWidth != 390 {
		t.Fatalf("expected MOBILE viewport after resize back, got %+v err=%v", mobSt, err)
	}

	// 6. Zero-LLM Private Credential Fill + AutoSubmit -> logs into /dashboard!
	fillRes, err := eng.FillBrowserTakeoverCredentials(ctx, BrowserFillCredentialsParams{
		SessionID:  botID,
		Username:   "alice@demo.local",
		Password:   "SuperSecret!999",
		AutoSubmit: true,
	})
	if err != nil {
		t.Fatalf("FillBrowserTakeoverCredentials failed: %v", err)
	}
	fillResRaw, _ := json.Marshal(fillRes)
	if strings.Contains(string(fillResRaw), "SuperSecret!999") {
		t.Fatalf("SECURITY VIOLATION: password leaked into FillBrowserTakeoverCredentials response!")
	}
	if fillRes["filledUsername"] != true || fillRes["filledPassword"] != true || fillRes["submitted"] != true {
		t.Fatalf("expected username+password+submitted=true, got %+v", fillRes)
	}

	// Wait briefly for POST /login -> 303 /dashboard navigation to settle.
	var snapText string
	for i := 0; i < 15; i++ {
		snapJSON, sErr := eng.BotBrowserSnapshot(ctx, botID, "", false)
		if sErr == nil && strings.Contains(snapJSON, "SECRET DASHBOARD OK") {
			snapText = snapJSON
			break
		}
		time.Sleep(150 * time.Millisecond)
	}
	if !strings.Contains(snapText, "SECRET DASHBOARD OK") {
		t.Fatalf("expected BotBrowserSnapshot to see logged-in dashboard, got: %s", snapText)
	}

	// 7. Detach client & verify cookies survive even on a brand-new tab/session in the same persistent profile!
	eng.DetachBrowserTakeover("test_phone_1", botID)
	eng.StopBrowserScreencastForSession(botID)

	secondTabJSON, err := eng.BotBrowserOpen(ctx, "bot_second_session_same_profile", srv.URL+"/dashboard", false)
	if err != nil {
		t.Fatalf("second tab BotBrowserOpen failed: %v", err)
	}
	if !strings.Contains(secondTabJSON, "SECRET DASHBOARD OK") {
		t.Fatalf("expected persisted login cookie to carry over into second tab, got: %s", secondTabJSON)
	}

	// 8. Simulate full daemon restart (Stop Chrome completely -> fresh Engine using same dataDir) and verify cookie STILL persists on disk!
	eng.Stop()
	time.Sleep(250 * time.Millisecond)

	st2, err := store.New(dataDir, 8787, "127.0.0.1")
	if err != nil {
		t.Fatalf("store.New(restart): %v", err)
	}
	eng2 := New(st2)
	defer eng2.Stop()
	eng2.getBrowserManager().allowLoopbackForTest = true
	afterRestartJSON, err := eng2.BotBrowserOpen(ctx, botID, srv.URL+"/dashboard", false)
	if err != nil {
		t.Fatalf("BotBrowserOpen after restart failed: %v", err)
	}
	if !strings.Contains(afterRestartJSON, "SECRET DASHBOARD OK") {
		t.Fatalf("expected login cookie to survive full daemon & Chrome restart, got: %s", afterRestartJSON)
	}

	mu.Lock()
	_ = lastFrame
	mu.Unlock()
}

func TestLiveTouchStreamingSameTabBlankLinksControlToggleAndStopTask(t *testing.T) {
	if findLocalChromeBinary() == "" {
		t.Skip("no local Chrome/Chromium binary available for real CDP E2E test")
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html>
<html>
<head><meta name="viewport" content="width=device-width, initial-scale=1"><title>Muse Touch Lab</title></head>
<body style="margin:0;height:2800px;font-family:sans-serif;padding:16px;">
  <input id="q" type="email" placeholder="Email" style="display:block;width:340px;height:44px;margin-bottom:12px;" />
  <button id="btn" onclick="window.btnClicks=(window.btnClicks||0)+1" style="display:block;width:340px;height:44px;margin-bottom:12px;">TapMe</button>
  <a id="blankLink" href="/opened" target="_blank" style="display:block;width:340px;height:44px;line-height:44px;background:#2B7FFF;color:#fff;text-align:center;margin-bottom:12px;">Open In Tab</a>
  <div id="innerList" style="height:180px;overflow-y:auto;border:1px solid #999;">
    <div style="height:900px;padding:12px;">Scrollable inner list</div>
  </div>
</body>
</html>`))
	})
	mux.HandleFunc("/opened", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html><html><head><title>Opened Target</title></head><body><h1>SAME_TAB_OK</h1></body></html>`))
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()

	st, err := store.New(t.TempDir(), 8787, "127.0.0.1")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	defer eng.Stop()
	eng.getBrowserManager().allowLoopbackForTest = true

	ctx := context.Background()
	sid := "bot_muse_touch"
	if _, err := eng.AttachBrowserTakeover(ctx, "phone_muse", BrowserTakeoverAttachParams{
		SessionID:    sid,
		URL:          srv.URL + "/",
		Mode:         "fullscreen",
		ViewportMode: "MOBILE",
		Width:        390,
		Height:       760,
	}, func([]byte) bool { return true }); err != nil {
		t.Fatalf("AttachBrowserTakeover: %v", err)
	}
	time.Sleep(350 * time.Millisecond)

	tab := eng.getBrowserManager().tabs[sid]
	if tab == nil {
		t.Fatalf("expected active tab for %s", sid)
	}

	evalRect := func(id string) (float64, float64) {
		raw, err := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
			"expression":    `(() => { const r = document.getElementById('` + id + `').getBoundingClientRect(); return JSON.stringify({x: r.left+r.width/2, y: r.top+r.height/2}); })()`,
			"returnByValue": true,
		})
		if err != nil {
			t.Fatalf("evalRect(%s): %v", id, err)
		}
		var wrap struct {
			Result struct {
				Value string `json:"value"`
			} `json:"result"`
		}
		var pt struct {
			X float64 `json:"x"`
			Y float64 `json:"y"`
		}
		_ = json.Unmarshal(raw, &wrap)
		_ = json.Unmarshal([]byte(wrap.Result.Value), &pt)
		return pt.X / 390.0, pt.Y / 760.0
	}

	// 1. Live native touchStart -> touchEnd tap focuses <input id="q"> and reports FocusedInputKind="email"!
	qx, qy := evalRect("q")
	if _, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: qx, Y: qy}); err != nil {
		t.Fatalf("touchStart input: %v", err)
	}
	tapRes, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: qx, Y: qy})
	if err != nil {
		t.Fatalf("touchEnd input: %v", err)
	}
	if tapRes.FocusedInputKind != "email" {
		t.Fatalf("expected FocusedInputKind=email after native touch tap, got %+v", tapRes)
	}

	// 2. Live native touch tap clicks <button id="btn">!
	bx, by := evalRect("btn")
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: bx, Y: by})
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: bx, Y: by})
	time.Sleep(60 * time.Millisecond)
	clickRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": "window.btnClicks || 0", "returnByValue": true})
	if !strings.Contains(string(clickRaw), ":1") {
		t.Fatalf("expected button click count 1 after native touch tap, got %s", string(clickRaw))
	}

	// 3. Live native touch drag scrolls inner overflow-y:auto container!
	ix, iy := evalRect("innerList")
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: ix, Y: iy + 0.06})
	for step := 1; step <= 6; step++ {
		_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{
			SessionID: sid, Action: "touchMove", X: ix, Y: iy + 0.06 - float64(step)*0.025,
		})
		time.Sleep(14 * time.Millisecond)
	}
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: ix, Y: iy - 0.09})
	time.Sleep(150 * time.Millisecond)
	innerTopRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": "document.getElementById('innerList').scrollTop", "returnByValue": true})
	var numWrap struct {
		Result struct {
			Value float64 `json:"value"`
		} `json:"result"`
	}
	if json.Unmarshal(innerTopRaw, &numWrap) != nil || numWrap.Result.Value <= 20 {
		t.Fatalf("expected inner container scrollTop > 20 via native touch stream, got %s", string(innerTopRaw))
	}

	// 4. Live native touch flick scrolls window with native Chrome momentum!
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: 0.5, Y: 0.80})
	for step := 1; step <= 5; step++ {
		_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{
			SessionID: sid, Action: "touchMove", X: 0.5, Y: 0.80 - float64(step)*0.08,
		})
		time.Sleep(14 * time.Millisecond)
	}
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: 0.5, Y: 0.40})
	time.Sleep(220 * time.Millisecond)
	winYRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": "window.scrollY", "returnByValue": true})
	if json.Unmarshal(winYRaw, &numWrap) != nil || numWrap.Result.Value <= 100 {
		t.Fatalf("expected window.scrollY > 100 via native touch flick, got %s", string(winYRaw))
	}

	// 5. Cancel residual fling momentum from step 4, scroll back to top, & tap target="_blank" link -> navigates inside the SAME active tab!
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: 0.5, Y: 0.5})
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: 0.5, Y: 0.5})
	time.Sleep(60 * time.Millisecond)
	_, _ = tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": "window.scrollTo(0, 0)"})
	time.Sleep(120 * time.Millisecond)
	lx, ly := evalRect("blankLink")
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: lx, Y: ly})
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: lx, Y: ly})
	var sameTabOK bool
	for i := 0; i < 15; i++ {
		time.Sleep(80 * time.Millisecond)
		if u, _ := eng.ActiveBrowserPageInfo(sid); strings.HasSuffix(u, "/opened") {
			sameTabOK = true
			break
		}
	}
	if !sameTabOK {
		u, _ := eng.ActiveBrowserPageInfo(sid)
		t.Fatalf("expected target=_blank link to navigate in same tab to /opened, got %q", u)
	}

	// 6. Toggle Muse control mode (交回 BOT <-> 接管 USER) and verify StopBrowserTakeoverTask closes tab cleanly!
	botCtrl, err := eng.SetBrowserTakeoverControl(ctx, sid, "BOT", "", "")
	if err != nil || botCtrl.ControlMode != "BOT" {
		t.Fatalf("expected ControlMode=BOT after hand back, got %+v err=%v", botCtrl, err)
	}
	userCtrl, err := eng.SetBrowserTakeoverControl(ctx, sid, "USER", "", "")
	if err != nil || userCtrl.ControlMode != "USER" {
		t.Fatalf("expected ControlMode=USER after takeover, got %+v err=%v", userCtrl, err)
	}
	eng.StopBrowserTakeoverTask(ctx, sid, "", "")
	eng.getBrowserManager().mu.Lock()
	_, stillExists := eng.getBrowserManager().tabs[sid]
	eng.getBrowserManager().mu.Unlock()
	if stillExists {
		t.Fatalf("expected StopBrowserTakeoverTask to close and remove tab %q", sid)
	}
}

// TestTouchAndMouseCoordinatesStayExactAcrossCOOPNavAndResize guards against the Chromium 158
// headless DPR-mismatch bug (where overriding deviceScaleFactor != native display scale caused
// 2x2 tiled frames and halved/doubled touch & mouse coordinates after COOP/cross-process navigations).
func TestTouchAndMouseCoordinatesStayExactAcrossCOOPNavAndResize(t *testing.T) {
	if findLocalChromeBinary() == "" {
		t.Skip("no local Chrome/Chromium binary available for real CDP E2E test")
	}

	mux1 := http.NewServeMux()
	mux2 := http.NewServeMux()

	var srv2URL string
	mux1.HandleFunc("/chooser", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html>
<html>
<head><meta name="viewport" content="width=device-width, initial-scale=1"><title>Step 1 Chooser</title></head>
<body style="margin:0;padding:0;background:#fff;">
  <a id="acct" href="` + srv2URL + `/consent" style="position:fixed;left:40px;top:240px;width:300px;height:64px;display:block;background:#eef;">Choose Account</a>
</body>
</html>`))
	})
	mux2.HandleFunc("/consent", func(w http.ResponseWriter, r *http.Request) {
		// Cross-Origin-Opener-Policy forces a BrowsingInstance + RenderFrameHost process swap,
		// mirroring Google OAuth's accountchooser -> consent transition.
		w.Header().Set("Cross-Origin-Opener-Policy", "same-origin")
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html>
<html>
<head><meta name="viewport" content="width=device-width, initial-scale=1"><title>Step 2 Consent</title></head>
<body style="margin:0;padding:0;height:1400px;background:#fff;">
  <button id="continueBtn" style="position:fixed;left:200px;top:450px;width:140px;height:56px;">Continue</button>
  <script>
    window.__hits = [];
    window.addEventListener('touchstart', (e) => {
      if (e.touches && e.touches[0]) {
        window.__hits.push({type:'touch', x:e.touches[0].clientX, y:e.touches[0].clientY});
      }
    }, true);
    window.addEventListener('mousedown', (e) => {
      window.__hits.push({type:'mouse', x:e.clientX, y:e.clientY});
    }, true);
    document.getElementById('continueBtn').addEventListener('click', () => {
      window.__continueClicked = (window.__continueClicked || 0) + 1;
    });
  </script>
</body>
</html>`))
	})

	srv1 := httptest.NewServer(mux1)
	defer srv1.Close()
	srv2 := httptest.NewServer(mux2)
	defer srv2.Close()
	srv2URL = srv2.URL

	st, err := store.New(t.TempDir(), 8787, "127.0.0.1")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	defer eng.Stop()
	eng.getBrowserManager().allowLoopbackForTest = true

	ctx := context.Background()
	sid := "bot_coop_coord"

	var frameMu sync.Mutex
	var badFrameDims []string

	// 1. Open Step 1 at 390x760 then attach fullscreen and resize to 390x703 (exact phone flow).
	if _, err := eng.BotBrowserOpen(ctx, sid, srv1.URL+"/chooser", false); err != nil {
		t.Fatalf("BotBrowserOpen: %v", err)
	}
	if _, err := eng.AttachBrowserTakeover(ctx, "phone_coop", BrowserTakeoverAttachParams{
		SessionID:    sid,
		Mode:         "fullscreen",
		ViewportMode: "MOBILE",
		Width:        390,
		Height:       703,
	}, func(raw []byte) bool {
		var env proto.RpcEnvelope
		if json.Unmarshal(raw, &env) == nil && env.Type == proto.EventBrowserFrame && env.BrowserFrame != nil {
			bf := env.BrowserFrame
			eng.AckBrowserTakeoverFrame("phone_coop", sid, bf.Seq)
			if bf.ViewportMode == "MOBILE" && (bf.Width > bf.ViewportWidth+4 || bf.Height > bf.ViewportHeight+4) {
				frameMu.Lock()
				badFrameDims = append(badFrameDims, strings.TrimSpace(string(raw[:min(120, len(raw))])))
				frameMu.Unlock()
			}
		}
		return true
	}); err != nil {
		t.Fatalf("AttachBrowserTakeover: %v", err)
	}
	time.Sleep(200 * time.Millisecond)

	// 2. Tap account link at (190, 272) to navigate cross-origin with COOP swap!
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: 190.0 / 390.0, Y: 272.0 / 703.0})
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: 190.0 / 390.0, Y: 272.0 / 703.0})

	// Wait for /consent to load & also trigger PNG snapshot (captureScreenshot) mid/post-load.
	var onConsent bool
	for i := 0; i < 20; i++ {
		time.Sleep(80 * time.Millisecond)
		if u, _ := eng.ActiveBrowserPageInfo(sid); strings.HasSuffix(u, "/consent") {
			onConsent = true
			break
		}
	}
	if !onConsent {
		u, _ := eng.ActiveBrowserPageInfo(sid)
		t.Fatalf("expected tap on /chooser to navigate to /consent, got %q", u)
	}
	if _, _, _, err := eng.SnapshotBrowserTakeoverPNG(ctx, sid); err != nil {
		t.Fatalf("SnapshotBrowserTakeoverPNG after COOP nav: %v", err)
	}
	time.Sleep(150 * time.Millisecond)

	// 3. Tap Continue button at exact center (270, 478) in MOBILE 390x703 viewport!
	targetX, targetY := 270.0, 478.0
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: targetX / 390.0, Y: targetY / 703.0})
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: targetX / 390.0, Y: targetY / 703.0})
	time.Sleep(120 * time.Millisecond)

	tab := eng.getBrowserManager().tabs[sid]
	rawHit, err := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
		"expression":    `JSON.stringify({hits: window.__hits || [], clicked: window.__continueClicked || 0, dpr: window.devicePixelRatio, iw: window.innerWidth, ih: window.innerHeight})`,
		"returnByValue": true,
	})
	if err != nil {
		t.Fatalf("eval hits: %v", err)
	}
	var evalWrap struct {
		Result struct {
			Value string `json:"value"`
		} `json:"result"`
	}
	var report struct {
		Hits []struct {
			Type string  `json:"type"`
			X    float64 `json:"x"`
			Y    float64 `json:"y"`
		} `json:"hits"`
		Clicked int     `json:"clicked"`
		DPR     float64 `json:"dpr"`
		IW      int     `json:"iw"`
		IH      int     `json:"ih"`
	}
	if err := json.Unmarshal(rawHit, &evalWrap); err != nil || json.Unmarshal([]byte(evalWrap.Result.Value), &report) != nil {
		t.Fatalf("parse hit report failed: %s", string(rawHit))
	}
	if report.Clicked != 1 {
		t.Fatalf("expected Continue button click=1 after COOP nav, got report=%+v (half-coord bug if touch missed!)", report)
	}
	if len(report.Hits) == 0 || math.Abs(report.Hits[0].X-targetX) > 3 || math.Abs(report.Hits[0].Y-targetY) > 3 {
		t.Fatalf("expected MOBILE touch hit within ±3px of (%.1f, %.1f), got %+v", targetX, targetY, report)
	}
	if runtime.GOOS == "linux" {
		if math.Abs(report.DPR-1.0) > 0.1 {
			t.Fatalf("expected native 1x DPR on Linux milod-managed Chrome, got dpr=%v", report.DPR)
		}
	} else if report.DPR < 1.5 {
		t.Fatalf("expected native 2x Retina DPR on milod-managed Chrome, got dpr=%v", report.DPR)
	}

	frameMu.Lock()
	badCount := len(badFrameDims)
	frameMu.Unlock()
	if badCount > 0 {
		t.Fatalf("detected %d corrupted oversized screencast metadata frames (2x2 tile bug!)", badCount)
	}

	// 4. Switch to DESKTOP (1280x840) and verify mouse click at (900, 500) ALSO lands 1:1 exact!
	if _, err := eng.ResizeBrowserTakeover(ctx, sid, "DESKTOP", 1280, 840); err != nil {
		t.Fatalf("ResizeBrowserTakeover DESKTOP: %v", err)
	}
	time.Sleep(250 * time.Millisecond)
	_, _ = tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": `window.__hits = [];`, "returnByValue": true})
	deskX, deskY := 900.0, 500.0
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchStart", X: deskX / 1280.0, Y: deskY / 840.0})
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "touchEnd", X: deskX / 1280.0, Y: deskY / 840.0})
	time.Sleep(100 * time.Millisecond)
	rawDesk, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
		"expression":    `JSON.stringify(window.__hits || [])`,
		"returnByValue": true,
	})
	_ = json.Unmarshal(rawDesk, &evalWrap)
	var deskHits []struct {
		Type string  `json:"type"`
		X    float64 `json:"x"`
		Y    float64 `json:"y"`
	}
	_ = json.Unmarshal([]byte(evalWrap.Result.Value), &deskHits)
	if len(deskHits) == 0 || math.Abs(deskHits[0].X-deskX) > 3 || math.Abs(deskHits[0].Y-deskY) > 3 {
		t.Fatalf("expected DESKTOP mouse hit within ±3px of (%.1f, %.1f), got %+v", deskX, deskY, deskHits)
	}
}

func TestMouseDragSelectionCopyAndPasteAndFastScroll(t *testing.T) {
	if findLocalChromeBinary() == "" {
		t.Skip("no local Chrome/Chromium binary available for real CDP E2E test")
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html>
<html>
<head><meta name="viewport" content="width=device-width, initial-scale=1"><title>Muse Clipboard Lab</title></head>
<body style="margin:0;padding:20px;height:2600px;font-family:sans-serif;">
  <h2 id="headline" style="margin:0 0 16px 0;font-size:20px;">OracleCloudFreeTier</h2>
  <input id="addr" type="text" placeholder="Address" style="display:block;width:320px;height:44px;margin-bottom:16px;" />
  <div id="innerBox" style="height:180px;overflow-y:auto;border:1px solid #999;">
    <div style="height:900px;padding:10px;">Scrollable inner list</div>
  </div>
</body>
</html>`))
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()

	st, err := store.New(t.TempDir(), 8787, "127.0.0.1")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	defer eng.Stop()
	eng.getBrowserManager().allowLoopbackForTest = true

	ctx := context.Background()
	sid := "bot_muse_clip"
	if _, err := eng.AttachBrowserTakeover(ctx, "phone_clip", BrowserTakeoverAttachParams{
		SessionID:    sid,
		URL:          srv.URL + "/",
		Mode:         "fullscreen",
		ViewportMode: "MOBILE",
		Width:        390,
		Height:       703,
	}, func([]byte) bool { return true }); err != nil {
		t.Fatalf("AttachBrowserTakeover: %v", err)
	}
	time.Sleep(250 * time.Millisecond)

	tab := eng.getBrowserManager().tabs[sid]

	// 1. Copy when nothing selected returns empty SelectedText.
	emptyCopy, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "copySelection"})
	if err != nil || emptyCopy.SelectedText != "" {
		t.Fatalf("expected empty SelectedText before selection, got %q err=%v", emptyCopy.SelectedText, err)
	}

	// 2. Mouse drag across headline selects text -> copySelection extracts it!
	rawRect, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{
		"expression":    `(() => { const r = document.getElementById('headline').getBoundingClientRect(); const ri = document.getElementById('addr').getBoundingClientRect(); const rb = document.getElementById('innerBox').getBoundingClientRect(); return JSON.stringify({hx1:r.left+2, hx2:r.left+210, hy:r.top+r.height/2, ix:ri.left+40, iy:ri.top+ri.height/2, bx:rb.left+80, by:rb.top+80}); })()`,
		"returnByValue": true,
	})
	var wrap struct {
		Result struct {
			Value string `json:"value"`
		} `json:"result"`
	}
	var rc struct {
		HX1 float64 `json:"hx1"`
		HX2 float64 `json:"hx2"`
		HY  float64 `json:"hy"`
		IX  float64 `json:"ix"`
		IY  float64 `json:"iy"`
		BX  float64 `json:"bx"`
		BY  float64 `json:"by"`
	}
	_ = json.Unmarshal(rawRect, &wrap)
	_ = json.Unmarshal([]byte(wrap.Result.Value), &rc)

	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "mouseDown", X: rc.HX1 / 390.0, Y: rc.HY / 703.0})
	for step := 1; step <= 6; step++ {
		cx := rc.HX1 + (rc.HX2-rc.HX1)*float64(step)/6.0
		_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "mouseMove", X: cx / 390.0, Y: rc.HY / 703.0})
	}
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "mouseUp", X: rc.HX2 / 390.0, Y: rc.HY / 703.0})

	copied, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "copySelection"})
	if err != nil || !strings.Contains(copied.SelectedText, "Oracle") {
		t.Fatalf("expected copySelection to return dragged headline text containing 'Oracle', got %q err=%v", copied.SelectedText, err)
	}

	// 3. Tap <input id="addr"> and paste clipboard text directly into it!
	_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "tap", X: rc.IX / 390.0, Y: rc.IY / 703.0})
	if _, err := eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "paste", Text: "MiloPaste2026"}); err != nil {
		t.Fatalf("paste failed: %v", err)
	}
	valRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": `document.getElementById('addr').value`, "returnByValue": true})
	if !strings.Contains(string(valRaw), "MiloPaste2026") {
		t.Fatalf("expected pasted text inside #addr input, got %s", string(valRaw))
	}

	// 4. Fast-path mouseWheel scroll scrolls BOTH inner overflow-y box AND main page!
	for i := 0; i < 4; i++ {
		_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "scroll", X: rc.BX / 390.0, Y: rc.BY / 703.0, DeltaY: 50})
	}
	time.Sleep(100 * time.Millisecond)
	boxRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": `document.getElementById('innerBox').scrollTop`, "returnByValue": true})
	var numWrap struct {
		Result struct {
			Value float64 `json:"value"`
		} `json:"result"`
	}
	if json.Unmarshal(boxRaw, &numWrap) != nil || numWrap.Result.Value < 100 {
		t.Fatalf("expected fast-path scroll to advance #innerBox scrollTop >= 100, got %s", string(boxRaw))
	}
	for i := 0; i < 4; i++ {
		_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{SessionID: sid, Action: "scroll", X: 0.5, Y: 0.85, DeltaY: 80})
	}
	time.Sleep(100 * time.Millisecond)
	winRaw, _ := tab.cdp.Call(ctx, "Runtime.evaluate", map[string]any{"expression": `window.scrollY`, "returnByValue": true})
	if json.Unmarshal(winRaw, &numWrap) != nil || numWrap.Result.Value < 150 {
		t.Fatalf("expected fast-path scroll to advance window.scrollY >= 150, got %s", string(winRaw))
	}
}

func TestBinaryFramePackAndAdaptiveRTTWindow(t *testing.T) {
	ev := &proto.BrowserFrameEvent{
		SessionID:      "bot_lowlat",
		Seq:            42,
		Data:           "should_be_stripped_in_binary_meta",
		Width:          640,
		Height:         1200,
		ViewportWidth:  390,
		ViewportHeight: 760,
		ViewportMode:   "MOBILE",
		ControlMode:    "USER",
		PageURL:        "https://example.com",
		PageTitle:      "Example",
		TimestampMs:    1700000000000,
	}
	jpegBytes := []byte{0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0xFF, 0xD9}
	pkt := packBinaryBrowserFrame(ev, jpegBytes)
	if len(pkt) <= 5+len(jpegBytes) {
		t.Fatalf("expected packed binary frame, got len=%d", len(pkt))
	}
	if pkt[0] != binaryBrowserFrameMagic {
		t.Fatalf("expected magic 0x%x, got 0x%x", binaryBrowserFrameMagic, pkt[0])
	}
	metaLen := int(binary.BigEndian.Uint32(pkt[1:5]))
	if 5+metaLen+len(jpegBytes) != len(pkt) {
		t.Fatalf("unexpected binary frame length: metaLen=%d jpeg=%d total=%d", metaLen, len(jpegBytes), len(pkt))
	}
	var decoded proto.BrowserFrameEvent
	if err := json.Unmarshal(pkt[5:5+metaLen], &decoded); err != nil {
		t.Fatalf("unmarshal binary frame meta: %v", err)
	}
	if decoded.Data != "" {
		t.Fatalf("expected binary frame meta.Data to be empty, got %q", decoded.Data)
	}
	if decoded.SessionID != "bot_lowlat" || decoded.Seq != 42 || decoded.PageTitle != "Example" {
		t.Fatalf("unexpected decoded meta: %+v", decoded)
	}
	if !bytes.Equal(pkt[5+metaLen:], jpegBytes) {
		t.Fatalf("trailing JPEG payload corrupted")
	}

	// Compact binary packing strips redundant static URL/title bytes on subsequent frames.
	pktCompact := packBinaryBrowserFrameCompact(ev, jpegBytes, true)
	if len(pktCompact) >= len(pkt) {
		t.Fatalf("expected compact binary frame (%d) to be smaller than full meta frame (%d)", len(pktCompact), len(pkt))
	}

	// Sequence-exact RTT-adaptive credit window & pacing prevent TCP bufferbloat on WAN/Relay links.
	sub := &browserStreamSub{}
	sub.ewmaRttMs.Store(14)
	if bud, pace := sub.windowBudgetLocked(1000); bud != 2 || pace != 0 {
		t.Fatalf("expected 14ms LAN budget=2 pace=0, got bud=%d pace=%d", bud, pace)
	}
	sub.ewmaRttMs.Store(80)
	if bud, pace := sub.windowBudgetLocked(1000); bud != 2 || pace != 40 {
		t.Fatalf("expected 80ms regional budget=2 pace=40ms, got bud=%d pace=%d", bud, pace)
	}
	sub.ewmaRttMs.Store(260)
	if bud, pace := sub.windowBudgetLocked(1000); bud != 1 || pace != 0 {
		t.Fatalf("expected 260ms high-RTT WAN budget=1, got bud=%d pace=%d", bud, pace)
	}
	if got := staleRecoverWindowMs(10); got < 800 {
		t.Fatalf("expected safe >=800ms minimum stale recovery window (prevents premature re-send spiral), got %d", got)
	}
	if got := staleRecoverWindowMs(900); got != 2500 {
		t.Fatalf("expected capped 2500ms WAN stale recovery window, got %d", got)
	}

	// EWMA RTT + sequence-exact unacked pruning: late ACKs for evicted frames NEVER subtract newer in-flight slots.
	sub2 := &browserStreamSub{}
	sub2.recordSentLocked(10, 1000)
	if rtt := sub2.observeAckLocked(10, 1260); rtt != 260 {
		t.Fatalf("expected first RTT sample 260ms, got %d", rtt)
	}
	if len(sub2.inFlight) != 0 {
		t.Fatalf("expected inFlight=0 after ACK(10), got %d", len(sub2.inFlight))
	}
	// Simulate timeout eviction of seq=11 followed by new frame seq=12 in flight, then delayed ACK(11) arriving:
	sub2.recordSentLocked(11, 1300)
	sub2.inFlight = sub2.inFlight[:0] // seq=11 evicted on timeout
	sub2.recordSentLocked(12, 2200)   // seq=12 currently in flight
	_ = sub2.observeAckLocked(11, 2250)
	if len(sub2.inFlight) != 1 || sub2.inFlight[0].seq != 12 {
		t.Fatalf("expected late ACK(11) NOT to evict newer in-flight seq=12, got %+v", sub2.inFlight)
	}
	// Unknown seq preserves current EWMA cleanly.
	curRtt := sub2.ewmaRttMs.Load()
	if rtt := sub2.observeAckLocked(999, 2500); rtt != curRtt {
		t.Fatalf("expected unknown seq to preserve EWMA %dms, got %d", curRtt, rtt)
	}
}

func TestUbuntuHeadlessChromeEnvSnapProfileAndSameSiteRedirect(t *testing.T) {
	rawEnv := []string{
		"PATH=/usr/local/bin:/usr/bin:/bin",
		"HOME=/home/ubuntu",
		"DISPLAY=:0",
		"WAYLAND_DISPLAY=wayland-0",
		"DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus",
		"DBUS_SYSTEM_BUS_ADDRESS=unix:path=/var/run/dbus/system_bus_socket",
		"LANG=C.UTF-8",
	}
	linuxEnv := buildHeadlessChromeEnvForOS("linux", rawEnv)
	joined := "\n" + strings.Join(linuxEnv, "\n") + "\n"
	if strings.Contains(joined, "\nDISPLAY=") || strings.Contains(joined, "\nWAYLAND_DISPLAY=") {
		t.Fatalf("expected Linux headless Chrome env to strip DISPLAY/WAYLAND_DISPLAY, got %v", linuxEnv)
	}
	if strings.Contains(joined, "unix:path=/run/user/1000/bus") || !strings.Contains(joined, "\nDBUS_SESSION_BUS_ADDRESS=/dev/null\n") {
		t.Fatalf("expected Linux headless Chrome env to isolate DBUS_SESSION_BUS_ADDRESS=/dev/null, got %v", linuxEnv)
	}

	// Snap Chromium redirects hidden dot-directory ~/.milo/browser_profile to ~/snap/chromium/common/milo_browser_profile.
	snapDir := resolveEffectiveChromeProfileDirForOS("linux", "/home/ubuntu", "/snap/bin/chromium", "/home/ubuntu/.milo/browser_profile")
	if snapDir != "/home/ubuntu/snap/chromium/common/milo_browser_profile" {
		t.Fatalf("expected Snap Chromium profile dir redirect, got %q", snapDir)
	}
	debDir := resolveEffectiveChromeProfileDirForOS("linux", "/home/ubuntu", "/usr/bin/google-chrome-stable", "/home/ubuntu/.milo/browser_profile")
	if debDir != "/home/ubuntu/.milo/browser_profile" {
		t.Fatalf("expected non-Snap Chrome to preserve ~/.milo/browser_profile, got %q", debDir)
	}
	// Ubuntu /usr/bin/chromium-browser shell wrapper invoking /snap/bin/chromium must also redirect.
	wrapper := filepath.Join(t.TempDir(), "chromium-browser")
	_ = os.WriteFile(wrapper, []byte("#!/bin/sh\nexec /snap/bin/chromium \"$@\"\n"), 0o755)
	wrapDir := resolveEffectiveChromeProfileDirForOS("linux", "/home/ubuntu", wrapper, "/home/ubuntu/.milo/browser_profile")
	if wrapDir != "/home/ubuntu/snap/chromium/common/milo_browser_profile" {
		t.Fatalf("expected Snap wrapper script to redirect profile dir, got %q", wrapDir)
	}

	// Same-site SSO redirect preservation (e.g. mail.qq.com -> xui.ptlogin2.qq.com).
	if !urlsShareSite("https://xui.ptlogin2.qq.com/cgi-bin/xlogin?appid=522005705", "https://mail.qq.com") {
		t.Fatalf("expected xui.ptlogin2.qq.com and mail.qq.com to share registrable site")
	}
	if !urlsShareSite("https://accounts.google.co.uk/signin", "https://mail.google.co.uk") {
		t.Fatalf("expected co.uk subdomains to share registrable site")
	}
	if urlsShareSite("https://phishing.example.com", "https://mail.qq.com") {
		t.Fatalf("expected unrelated domains not to share site")
	}
}

func TestConcurrentGetOrCreateTabSingleflightRedirectPreserveAndMonotonicSeq(t *testing.T) {
	if findLocalChromeBinary() == "" {
		t.Skip("no local Chrome/Chromium binary available for real CDP E2E test")
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/sso/login", http.StatusFound)
	})
	mux.HandleFunc("/sso/login", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		_, _ = w.Write([]byte(`<!doctype html><html><head><title>QQ SSO Login</title></head><body><input id="u" type="text"/><input id="p" type="password"/></body></html>`))
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()

	st, err := store.New(t.TempDir(), 8787, "127.0.0.1")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	defer eng.Stop()
	eng.getBrowserManager().allowLoopbackForTest = true

	ctx := context.Background()
	sid := "bot_singleflight_race"

	// 1. Hammer cold session concurrently with Attach + Resize + Input to verify singleflight never orphans subscribers.
	var wg sync.WaitGroup
	var framesReceived atomic.Int32
	wg.Add(3)
	go func() {
		defer wg.Done()
		_, _ = eng.AttachBrowserTakeoverStream(ctx, "client_race_1", BrowserTakeoverAttachParams{
			SessionID:    sid,
			URL:          srv.URL + "/",
			Mode:         "fullscreen",
			ViewportMode: "MOBILE",
			Width:        390,
			Height:       760,
		}, func([]byte) bool {
			framesReceived.Add(1)
			return true
		}, nil)
	}()
	go func() {
		defer wg.Done()
		_, _ = eng.ResizeBrowserTakeover(ctx, sid, "MOBILE", 390, 720)
	}()
	go func() {
		defer wg.Done()
		_, _ = eng.HandleBrowserTakeoverInput(ctx, BrowserTakeoverInputParams{
			SessionID: sid,
			Action:    "scroll",
			X:         0.5,
			Y:         0.5,
			DeltaY:    20,
		})
	}()
	wg.Wait()

	// Wait for redirect / -> /sso/login to settle.
	var redirectedURL string
	for i := 0; i < 20; i++ {
		mgr := eng.getBrowserManager()
		mgr.mu.Lock()
		tab := mgr.tabs[sid]
		mgr.mu.Unlock()
		if tab != nil {
			tab.mu.Lock()
			u := tab.currentURL
			tab.mu.Unlock()
			tab.subMu.RLock()
			subCount := len(tab.subscribers)
			tab.subMu.RUnlock()
			if strings.HasSuffix(u, "/sso/login") && subCount == 1 {
				redirectedURL = u
				break
			}
		}
		time.Sleep(100 * time.Millisecond)
	}
	if !strings.HasSuffix(redirectedURL, "/sso/login") {
		t.Fatalf("expected singleflight tab with subscriber preserved and redirected to /sso/login, got %q", redirectedURL)
	}

	// 2. Simulate Bot leaving tab in BOT controlMode on /sso/login, then user opening takeover card with original URL "/":
	//    AttachBrowserTakeoverStream MUST flip controlMode -> USER and MUST NOT clobber /sso/login!
	mgr := eng.getBrowserManager()
	mgr.mu.Lock()
	tab1 := mgr.tabs[sid]
	mgr.mu.Unlock()
	tab1.mu.Lock()
	tab1.controlMode = "BOT"
	tab1.mu.Unlock()

	stAttach, err := eng.AttachBrowserTakeoverStream(ctx, "client_race_1", BrowserTakeoverAttachParams{
		SessionID:    sid,
		URL:          srv.URL + "/",
		Mode:         "fullscreen",
		ViewportMode: "MOBILE",
		Width:        390,
		Height:       760,
	}, func([]byte) bool { return true }, nil)
	if err != nil {
		t.Fatalf("re-attach fullscreen failed: %v", err)
	}
	if stAttach.ControlMode != "USER" {
		t.Fatalf("expected fullscreen attach to switch ControlMode=USER, got %q", stAttach.ControlMode)
	}
	if !strings.HasSuffix(stAttach.PageURL, "/sso/login") {
		t.Fatalf("expected attach NOT to clobber live redirected URL /sso/login, got %q", stAttach.PageURL)
	}
	seqBeforeClose := stAttach.Seq

	// 3. Close session tab and reopen: global monotonic frameSeq MUST advance past seqBeforeClose!
	eng.getBrowserManager().closeSessionTab(ctx, sid)
	stReopen, err := eng.AttachBrowserTakeoverStream(ctx, "client_race_1", BrowserTakeoverAttachParams{
		SessionID:    sid,
		URL:          srv.URL + "/sso/login",
		Mode:         "fullscreen",
		ViewportMode: "MOBILE",
		Width:        390,
		Height:       760,
	}, func([]byte) bool { return true }, nil)
	if err != nil {
		t.Fatalf("reopen after close failed: %v", err)
	}
	if stReopen.Seq <= seqBeforeClose {
		t.Fatalf("expected monotonic frame seq across tab recreation (%d > %d)", stReopen.Seq, seqBeforeClose)
	}
}
