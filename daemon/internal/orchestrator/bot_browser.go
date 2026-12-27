package orchestrator

import (
	"context"
	"encoding/json"
	"fmt"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

type botBrowserSession struct {
	CurrentURL     string
	LastTitle      string
	LastText       string
	LastLinks      []string
	LastScreenshot string
	UpdatedAt      time.Time
}

var (
	htmlTitleRe = regexp.MustCompile(`(?is)<title[^>]*>(.*?)</title>`)
	htmlLinkRe  = regexp.MustCompile(`(?is)<a[^>]+href=["'](https?://[^"'#]+)["'][^>]*>(.*?)</a>`)
	htmlCleanRe = regexp.MustCompile(`(?is)<script.*?</script>|<style.*?</style>|<noscript.*?</noscript>|<[^>]+>`)
)

func findLocalChromeBinary() string {
	if custom := strings.TrimSpace(os.Getenv("MILO_CHROME_BIN")); custom != "" {
		if st, err := os.Stat(custom); err == nil && !st.IsDir() {
			return custom
		}
	}
	candidates := []string{
		"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
		"/Applications/Chromium.app/Contents/MacOS/Chromium",
		"/Applications/Brave Browser.app/Contents/MacOS/Brave Browser",
		"/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
		"/usr/bin/google-chrome-stable",
		"/usr/bin/google-chrome",
		"/usr/bin/chromium",
		"/snap/bin/chromium",
		"/usr/bin/chromium-browser",
		"/usr/bin/brave-browser",
		"/usr/bin/microsoft-edge",
		"google-chrome-stable",
		"google-chrome",
		"chromium",
		"chromium-browser",
		"brave-browser",
		"microsoft-edge",
	}
	for _, c := range candidates {
		if strings.HasPrefix(c, "/") {
			if st, err := os.Stat(c); err == nil && !st.IsDir() {
				return c
			}
		} else if p := providers.FindBinary(c); p != "" {
			return p
		} else if p, err := exec.LookPath(c); err == nil && p != "" {
			return p
		}
	}
	return ""
}

func extractReadableWebSnapshot(rawHTML string) (title string, text string, links []string) {
	if m := htmlTitleRe.FindStringSubmatch(rawHTML); len(m) == 2 {
		title = strings.TrimSpace(strings.Join(strings.Fields(htmlCleanRe.ReplaceAllString(m[1], " ")), " "))
	}
	seenLinks := make(map[string]bool)
	for _, lm := range htmlLinkRe.FindAllStringSubmatch(rawHTML, 40) {
		if len(lm) != 3 {
			continue
		}
		href := strings.TrimSpace(lm[1])
		label := strings.TrimSpace(strings.Join(strings.Fields(htmlCleanRe.ReplaceAllString(lm[2], " ")), " "))
		if href == "" || seenLinks[href] {
			continue
		}
		seenLinks[href] = true
		if label != "" {
			links = append(links, fmt.Sprintf("[%s](%s)", truncateOneLine(label, 50), href))
		} else {
			links = append(links, href)
		}
		if len(links) >= 20 {
			break
		}
	}
	cleaned := htmlCleanRe.ReplaceAllString(rawHTML, " ")
	text = strings.Join(strings.Fields(cleaned), " ")
	text = truncateUTF8WithSuffix(text, 10000, "\n…（页面正文已截断）")
	return title, text, links
}

func (e *Engine) getOrCreateBrowserSession(botID string) *botBrowserSession {
	sid := normalizeBrowserSessionID(botID)
	e.browserMu.Lock()
	defer e.browserMu.Unlock()
	if e.browserSessions == nil {
		e.browserSessions = make(map[string]*botBrowserSession)
	}
	sess := e.browserSessions[sid]
	if sess == nil {
		sess = &botBrowserSession{}
		e.browserSessions[sid] = sess
	}
	return sess
}

func (e *Engine) peekBrowserManager() *browserHostManager {
	e.browserMu.Lock()
	defer e.browserMu.Unlock()
	return e.browserMgr
}

func (e *Engine) getBrowserManager() *browserHostManager {
	e.browserMu.Lock()
	defer e.browserMu.Unlock()
	if e.browserMgr != nil {
		return e.browserMgr
	}
	profileDir := filepath.Join(os.TempDir(), "milo_browser_profile")
	if e.store != nil && strings.TrimSpace(e.store.DataDir()) != "" {
		profileDir = filepath.Join(e.store.DataDir(), "browser_profile")
	}
	e.browserMgr = newBrowserHostManager(profileDir)
	return e.browserMgr
}

// WarmBrowser pre-boots the persistent Chrome daemon asynchronously so the very first
// webpage open or chat takeover card opens instantaneously (Muse-level speed).
func (e *Engine) WarmBrowser(ctx context.Context) {
	if findLocalChromeBinary() == "" && strings.TrimSpace(os.Getenv("MILO_BROWSER_CDP_URL")) == "" {
		return
	}
	mgr := e.getBrowserManager()
	wctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	mgr.mu.Lock()
	_ = mgr.ensureBrowserLocked(wctx)
	mgr.mu.Unlock()
}

func pendingBrowserTakeoverScopeKey(botID, convID, bubbleID string) string {
	sid := normalizeBrowserSessionID(botID)
	cid := strings.TrimSpace(convID)
	bid := strings.TrimSpace(bubbleID)
	if cid != "" && bid != "" {
		return sid + ":" + cid + ":" + bid
	}
	return sid
}

func (e *Engine) recordPendingBrowserTakeover(botID string, card *proto.BotTakeoverCard) {
	e.recordPendingBrowserTakeoverForScope(botID, "", "", card)
}

func (e *Engine) recordPendingBrowserTakeoverForScope(botID, convID, bubbleID string, card *proto.BotTakeoverCard) {
	if card == nil {
		return
	}
	key := pendingBrowserTakeoverScopeKey(botID, convID, bubbleID)
	cp := *card
	e.browserMu.Lock()
	if e.pendingBrowserTakeovers == nil {
		e.pendingBrowserTakeovers = make(map[string]*proto.BotTakeoverCard)
	}
	e.pendingBrowserTakeovers[key] = &cp
	e.browserMu.Unlock()
}

func (e *Engine) consumePendingBrowserTakeover(botID string) *proto.BotTakeoverCard {
	return e.consumePendingBrowserTakeoverForScope(botID, "", "")
}

func (e *Engine) consumePendingBrowserTakeoverForScope(botID, convID, bubbleID string) *proto.BotTakeoverCard {
	sid := normalizeBrowserSessionID(botID)
	cid := strings.TrimSpace(convID)
	scopedKey := pendingBrowserTakeoverScopeKey(botID, convID, bubbleID)
	e.browserMu.Lock()
	defer e.browserMu.Unlock()
	if e.pendingBrowserTakeovers == nil {
		return nil
	}
	if card, ok := e.pendingBrowserTakeovers[scopedKey]; ok {
		delete(e.pendingBrowserTakeovers, scopedKey)
		return card
	}
	// Conversation-scoped fallback: if a persistent MCP subprocess submitted a stale bubbleID from an
	// earlier resumed turn in the same (botID, convID), match and consume it instead of dropping the card.
	if cid != "" {
		convPrefix := sid + ":" + cid + ":"
		var matchedKey string
		for k := range e.pendingBrowserTakeovers {
			if strings.HasPrefix(k, convPrefix) {
				matchedKey = k
				break
			}
		}
		if matchedKey != "" {
			card := e.pendingBrowserTakeovers[matchedKey]
			delete(e.pendingBrowserTakeovers, matchedKey)
			return card
		}
	}
	if scopedKey != sid {
		if card, ok := e.pendingBrowserTakeovers[sid]; ok {
			delete(e.pendingBrowserTakeovers, sid)
			return card
		}
	}
	return nil
}

// CloseBrowserSession closes any live persistent CDP tab and clears in-memory browser session
// and pending takeover cards associated with botID (called on bot deletion).
func (e *Engine) CloseBrowserSession(botID string) {
	sid := normalizeBrowserSessionID(botID)
	if mgr := e.peekBrowserManager(); mgr != nil {
		cctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		mgr.closeSessionTab(cctx, sid)
		cancel()
	}
	e.browserMu.Lock()
	delete(e.browserSessions, sid)
	prefix := sid + ":"
	for k := range e.pendingBrowserTakeovers {
		if k == sid || strings.HasPrefix(k, prefix) {
			delete(e.pendingBrowserTakeovers, k)
		}
	}
	e.browserMu.Unlock()
}

func registrableSiteKey(rawURL string) string {
	parsed, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil || parsed.Hostname() == "" {
		return ""
	}
	host := strings.ToLower(strings.TrimSuffix(parsed.Hostname(), "."))
	parts := strings.Split(host, ".")
	if len(parts) <= 2 {
		return host
	}
	last2 := parts[len(parts)-2] + "." + parts[len(parts)-1]
	switch last2 {
	case "com.cn", "net.cn", "org.cn", "gov.cn", "co.uk", "co.jp", "com.hk", "com.tw":
		if len(parts) >= 3 {
			return parts[len(parts)-3] + "." + last2
		}
	}
	return last2
}

func urlsShareSite(a, b string) bool {
	if strings.TrimSpace(a) == "" || strings.TrimSpace(b) == "" {
		return false
	}
	if strings.EqualFold(strings.TrimSpace(a), strings.TrimSpace(b)) {
		return true
	}
	ka, kb := registrableSiteKey(a), registrableSiteKey(b)
	return ka != "" && ka == kb
}

// enrichTakeoverCardWithBrowser upgrades a generic <milo_takeover> card into a live portrait
// browser takeover card whenever the Bot has an active browser tab or specified a target URL.
func (e *Engine) enrichTakeoverCardWithBrowser(ctx context.Context, botID string, card *proto.BotTakeoverCard) *proto.BotTakeoverCard {
	return e.enrichTakeoverCardWithBrowserMode(ctx, botID, card, false)
}

func (e *Engine) enrichTakeoverCardWithBrowserMode(ctx context.Context, botID string, card *proto.BotTakeoverCard, forceNavigate bool) *proto.BotTakeoverCard {
	if card == nil {
		return nil
	}
	sid := normalizeBrowserSessionID(card.SessionID)
	if card.SessionID == "" {
		sid = normalizeBrowserSessionID(botID)
	}

	explicitURL := strings.TrimSpace(card.PageURL)
	targetURL := explicitURL
	if targetURL == "" {
		if u, _ := e.ActiveBrowserPageInfo(sid); u != "" {
			targetURL = u
		} else {
			sess := e.getOrCreateBrowserSession(sid)
			e.browserMu.Lock()
			targetURL = sess.CurrentURL
			e.browserMu.Unlock()
		}
	}
	if targetURL == "" && card.Kind != "BROWSER" {
		return card
	}

	cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		if targetURL != "" {
			card.Kind = "BROWSER"
			card.SessionID = sid
			card.PageURL = targetURL
			if card.ViewportMode == "" {
				card.ViewportMode = "MOBILE"
			}
			if card.ViewportWidth <= 0 {
				card.ViewportWidth = defaultMobileViewportW
			}
			if card.ViewportHeight <= 0 {
				card.ViewportHeight = defaultMobileViewportH
			}
		}
		return card
	}

	// Switch ownership to USER immediately when pushing a takeover card so concurrent Bot tools yield cleanly.
	tab.mu.Lock()
	tab.controlMode = "USER"
	cur := tab.currentURL
	curMode, curW, curH := tab.viewportMode, tab.viewportW, tab.viewportH
	tab.mu.Unlock()

	if curMode != "MOBILE" || curW <= 0 || curH <= 0 {
		_ = tab.applyViewport(cctx, "MOBILE", defaultMobileViewportW, defaultMobileViewportH)
	}
	if targetURL != "" {
		shouldNav := isBlankOrInitBrowserURL(cur)
		if !shouldNav && explicitURL != "" && cur != targetURL {
			// Preserve active same-site login redirects (e.g. mail.qq.com -> xui.ptlogin2.qq.com) unless forced.
			if forceNavigate || !urlsShareSite(cur, targetURL) {
				shouldNav = true
			}
		}
		if shouldNav {
			if norm, vErr := e.validateBrowserNavigationURL(cctx, targetURL); vErr == nil {
				_ = tab.navigateAndSettle(cctx, norm, false)
			}
		}
	}
	mctx, mcancel := context.WithTimeout(cctx, 900*time.Millisecond)
	tab.refreshPageMetadata(mctx)
	mcancel()
	pctx, pcancel := context.WithTimeout(cctx, 1500*time.Millisecond)
	poster := tab.captureCompactPoster(pctx)
	pcancel()
	st := tab.snapshotState(false, nil)

	card.Kind = "BROWSER"
	card.SessionID = sid
	if !isBlankOrInitBrowserURL(st.PageURL) {
		card.PageURL = st.PageURL
	} else if targetURL != "" {
		card.PageURL = targetURL
	}
	if st.PageTitle != "" {
		card.PageTitle = st.PageTitle
	}
	card.ViewportMode = st.ViewportMode
	card.ViewportWidth = st.ViewportWidth
	card.ViewportHeight = st.ViewportHeight
	if poster != "" {
		card.PreviewBase64 = poster
	}
	return card
}

// BotBrowserRequestTakeover prepares a live portrait (mobile viewport) browser card for the
// current page (or navigates to rawURL first) and returns it so it pushes directly into the chat bubble.
func (e *Engine) BotBrowserRequestTakeover(ctx context.Context, botID, title, detail, rawURL string) (string, error) {
	return e.BotBrowserRequestTakeoverForScope(ctx, botID, "", "", title, detail, rawURL)
}

func (e *Engine) BotBrowserRequestTakeoverForScope(ctx context.Context, botID, convID, bubbleID, title, detail, rawURL string) (string, error) {
	sid := normalizeBrowserSessionID(botID)
	t := strings.TrimSpace(title)
	if t == "" {
		t = "请登录网页后交还 Bot"
	}
	d := strings.TrimSpace(detail)
	if d == "" {
		d = "已在竖屏浏览器打开目标页面，请在聊天卡片内完成登录或验证后点击「登好了，交给 Bot 继续」。"
	}

	var normURL string
	if strings.TrimSpace(rawURL) != "" {
		var err error
		normURL, err = e.validateBrowserNavigationURL(ctx, rawURL)
		if err != nil {
			return "", err
		}
	}

	cardID := fmt.Sprintf("tc_%d", time.Now().UnixMilli())
	if e.store != nil {
		cardID = e.store.NextID("tc")
	}
	card := &proto.BotTakeoverCard{
		ID:             cardID,
		Title:          t,
		HostName:       discovery.DefaultHostName(),
		Detail:         d,
		Kind:           "BROWSER",
		SessionID:      sid,
		PageURL:        normURL,
		ViewportMode:   "MOBILE",
		ViewportWidth:  defaultMobileViewportW,
		ViewportHeight: defaultMobileViewportH,
	}
	card = e.enrichTakeoverCardWithBrowser(ctx, sid, card)
	e.recordPendingBrowserTakeoverForScope(sid, convID, bubbleID, card)

	outObj := map[string]any{
		"ok":           true,
		"sessionId":    card.SessionID,
		"pageUrl":      card.PageURL,
		"pageTitle":    card.PageTitle,
		"viewportMode": card.ViewportMode,
		"hasPreview":   card.PreviewBase64 != "",
		"message":      "已向用户聊天框推送竖屏实时网页接管卡片。请简明告知用户直接在卡片内完成登录/验证，等待用户点击交还后再继续。",
	}
	b, _ := json.MarshalIndent(outObj, "", "  ")
	return string(b), nil
}

// BotBrowserOpen navigates the persistent Chrome tab to a validated public URL (preserving cookies
// and login sessions across turns!), falling back to SSRF-safe HTTP fetch if Chrome is unavailable.
func (e *Engine) BotBrowserOpen(ctx context.Context, botID, rawURL string, takeScreenshot bool) (string, error) {
	u, err := e.validateBrowserNavigationURL(ctx, rawURL)
	if err != nil {
		return "", err
	}
	sid := normalizeBrowserSessionID(botID)

	var title, text, engineUsed, screenshotRel string
	var links, interactiveElems, loginReasons []string
	var loginWall bool
	finalURL := u

	mgr := e.getBrowserManager()
	cctx, cancel := context.WithTimeout(ctx, 22*time.Second)
	defer cancel()
	if tab, tabErr := mgr.getOrCreateTab(cctx, sid); tabErr == nil {
		if tab.hasActiveUserTakeover() {
			return "", fmt.Errorf("用户正在实时网页卡片中手动操作/登录，请等待用户点击「登好了，交给 Bot 继续」交还控制权后再操作")
		}
		tab.mu.Lock()
		tab.controlMode = "BOT"
		tab.mu.Unlock()
		if navErr := tab.navigateAndSettle(cctx, u, true); navErr == nil {
			if snap, sErr := tab.extractDOMSnapshot(cctx); sErr == nil {
				finalURL = snap.URL
				if finalURL == "" {
					finalURL = u
				}
				title = snap.Title
				text = truncateUTF8WithSuffix(snap.Text, 10000, "\n…（页面正文已截断）")
				links = snap.Links
				interactiveElems = snap.InteractiveElements
				loginWall = snap.LoginWallDetected
				loginReasons = snap.LoginWallReasons
				engineUsed = "Persistent Chrome CDP (Session Cookies Preserved)"
				if takeScreenshot {
					if pngB64, pErr := tab.capturePNG(cctx); pErr == nil && pngB64 != "" {
						screenshotRel = e.saveBase64PNGToUploads(pngB64)
					}
				}
			}
		}
	}

	if engineUsed == "" {
		rawHTML, fErr := providers.FetchWebRawHTML(ctx, u)
		if fErr != nil {
			return "", fErr
		}
		title, text, links = extractReadableWebSnapshot(rawHTML)
		engineUsed = "HTTP Safe Fetch"
	}

	sess := e.getOrCreateBrowserSession(sid)
	e.browserMu.Lock()
	sess.CurrentURL = finalURL
	sess.LastTitle = title
	sess.LastText = text
	sess.LastLinks = links
	if screenshotRel != "" {
		sess.LastScreenshot = screenshotRel
	}
	sess.UpdatedAt = time.Now()
	e.browserMu.Unlock()

	outObj := map[string]any{
		"url":                 finalURL,
		"engine":              engineUsed,
		"title":               title,
		"text":                text,
		"links":               links,
		"interactiveElements": interactiveElems,
		"screenshot":          screenshotRel,
		"loginWallDetected":   loginWall,
	}
	if loginWall {
		outObj["loginWallReasons"] = loginReasons
		outObj["nextStepHint"] = "检测到登录/验证码/扫码墙，请立即调用 browser_request_takeover 将竖屏实时网页推送到用户聊天框中让用户完成登录。"
	}
	b, _ := json.MarshalIndent(outObj, "", "  ")
	return string(b), nil
}

// BotBrowserSnapshot inspects the live persistent tab (catching any user login completed via takeover!)
// or opens optionalURL first when supplied.
func (e *Engine) BotBrowserSnapshot(ctx context.Context, botID, optionalURL string, screenshot bool) (string, error) {
	if strings.TrimSpace(optionalURL) != "" {
		return e.BotBrowserOpen(ctx, botID, optionalURL, screenshot)
	}
	sid := normalizeBrowserSessionID(botID)

	mgr := e.getBrowserManager()
	mgr.mu.Lock()
	existingTab := mgr.tabs[sid]
	mgr.mu.Unlock()
	if existingTab != nil && !existingTab.cdp.IsClosed() {
		cctx, cancel := context.WithTimeout(ctx, 12*time.Second)
		defer cancel()
		if snap, err := existingTab.extractDOMSnapshot(cctx); err == nil && !isBlankOrInitBrowserURL(snap.URL) {
			var shotRel string
			if screenshot {
				if pngB64, pErr := existingTab.capturePNG(cctx); pErr == nil && pngB64 != "" {
					shotRel = e.saveBase64PNGToUploads(pngB64)
				}
			}
			sess := e.getOrCreateBrowserSession(sid)
			e.browserMu.Lock()
			sess.CurrentURL = snap.URL
			sess.LastTitle = snap.Title
			sess.LastText = truncateUTF8WithSuffix(snap.Text, 10000, "\n…（页面正文已截断）")
			sess.LastLinks = snap.Links
			if shotRel != "" {
				sess.LastScreenshot = shotRel
			}
			sess.UpdatedAt = time.Now()
			e.browserMu.Unlock()

			outObj := map[string]any{
				"url":                 snap.URL,
				"title":               snap.Title,
				"text":                sess.LastText,
				"links":               snap.Links,
				"interactiveElements": snap.InteractiveElements,
				"screenshot":          shotRel,
				"loginWallDetected":   snap.LoginWallDetected,
			}
			if snap.LoginWallDetected {
				outObj["loginWallReasons"] = snap.LoginWallReasons
				outObj["nextStepHint"] = "页面仍处于登录/验证状态，可调用 browser_request_takeover 推送竖屏登录卡片给用户。"
			}
			b, _ := json.MarshalIndent(outObj, "", "  ")
			return string(b), nil
		}
	}

	sess := e.getOrCreateBrowserSession(sid)
	e.browserMu.Lock()
	curURL := sess.CurrentURL
	title := sess.LastTitle
	text := sess.LastText
	links := append([]string(nil), sess.LastLinks...)
	shot := sess.LastScreenshot
	e.browserMu.Unlock()
	if curURL == "" {
		return "", fmt.Errorf("当前没有打开的网页，请先调用 browser_open(url)")
	}
	if screenshot && shot == "" {
		return e.BotBrowserOpen(ctx, sid, curURL, true)
	}
	outObj := map[string]any{
		"url":        curURL,
		"title":      title,
		"text":       text,
		"links":      links,
		"screenshot": shot,
	}
	b, _ := json.MarshalIndent(outObj, "", "  ")
	return string(b), nil
}

// BotBrowserAct executes interactive DOM actions directly inside the persistent CDP Chrome tab
// (zero Node/Playwright dependency, ~40ms RTT, cookies preserved across every call).
func (e *Engine) BotBrowserAct(ctx context.Context, botID, action, selector, text, targetURL string) (string, error) {
	sid := normalizeBrowserSessionID(botID)
	act := strings.ToLower(strings.TrimSpace(action))

	switch act {
	case "navigate", "open", "goto":
		if strings.TrimSpace(targetURL) == "" {
			return "", fmt.Errorf("navigate 需要提供 url")
		}
		return e.BotBrowserOpen(ctx, sid, targetURL, false)
	case "screenshot":
		return e.BotBrowserSnapshot(ctx, sid, targetURL, true)
	case "takeover", "login":
		return e.BotBrowserRequestTakeover(ctx, sid, "请完成网页登录", text, targetURL)
	}

	cctx, cancel := context.WithTimeout(ctx, 18*time.Second)
	defer cancel()
	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return "", err
	}
	if tab.hasActiveUserTakeover() {
		return "", fmt.Errorf("用户正在实时网页卡片中手动操作/登录，请等待用户点击「登好了，交给 Bot 继续」交还控制权后再操作")
	}
	tab.mu.Lock()
	tab.controlMode = "BOT"
	tab.mu.Unlock()
	if strings.TrimSpace(targetURL) != "" {
		normURL, vErr := e.validateBrowserNavigationURL(cctx, targetURL)
		if vErr != nil {
			return "", vErr
		}
		if nErr := tab.navigateAndSettle(cctx, normURL, true); nErr != nil {
			return "", nErr
		}
	} else {
		tab.mu.Lock()
		cur := tab.currentURL
		tab.mu.Unlock()
		if isBlankOrInitBrowserURL(cur) {
			return "", fmt.Errorf("当前无活动页面，请先 browser_open(url)")
		}
	}

	snap, err := tab.actSelector(cctx, act, selector, text)
	if err != nil {
		return "", err
	}

	sess := e.getOrCreateBrowserSession(sid)
	e.browserMu.Lock()
	if snap.URL != "" {
		sess.CurrentURL = snap.URL
	}
	sess.LastTitle = snap.Title
	sess.LastText = truncateUTF8WithSuffix(snap.Text, 10000, "\n…（页面正文已截断）")
	sess.LastLinks = snap.Links
	sess.UpdatedAt = time.Now()
	e.browserMu.Unlock()

	outObj := map[string]any{
		"url":                 snap.URL,
		"title":               snap.Title,
		"text":                sess.LastText,
		"links":               snap.Links,
		"interactiveElements": snap.InteractiveElements,
		"loginWallDetected":   snap.LoginWallDetected,
	}
	if snap.LoginWallDetected {
		outObj["loginWallReasons"] = snap.LoginWallReasons
		outObj["nextStepHint"] = "检测到登录/验证墙，请调用 browser_request_takeover 将竖屏网页推送到用户聊天框中人工登录。"
	}
	b, _ := json.MarshalIndent(outObj, "", "  ")
	return string(b), nil
}

// --- Live Takeover Streaming RPC Helpers (used by server/http.go) ---

func (e *Engine) AttachBrowserTakeover(
	ctx context.Context,
	clientID string,
	params BrowserTakeoverAttachParams,
	sendFn func([]byte) bool,
) (BrowserTakeoverState, error) {
	return e.AttachBrowserTakeoverStream(ctx, clientID, params, sendFn, nil)
}

func (e *Engine) AttachBrowserTakeoverStream(
	ctx context.Context,
	clientID string,
	params BrowserTakeoverAttachParams,
	sendFn func([]byte) bool,
	sendBinaryFn func([]byte) bool,
) (BrowserTakeoverState, error) {
	sid := normalizeBrowserSessionID(params.SessionID)
	cctx, cancel := context.WithTimeout(ctx, 18*time.Second)
	defer cancel()

	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return BrowserTakeoverState{}, err
	}

	vpMode := strings.ToUpper(strings.TrimSpace(params.ViewportMode))
	if vpMode != "DESKTOP" && vpMode != "MOBILE" {
		vpMode = "MOBILE"
	}
	vpW, vpH := params.Width, params.Height
	tab.mu.Lock()
	curMode, curW, curH, curURL := tab.viewportMode, tab.viewportW, tab.viewportH, tab.currentURL
	tab.mu.Unlock()
	if vpW <= 0 {
		if vpMode == "DESKTOP" {
			vpW = defaultDesktopViewportW
		} else {
			vpW = defaultMobileViewportW
		}
	}
	if vpH <= 0 {
		if vpMode == "DESKTOP" {
			vpH = defaultDesktopViewportH
		} else {
			vpH = defaultMobileViewportH
		}
	}
	if curMode != vpMode || curW != vpW || curH != vpH {
		_ = tab.applyViewport(cctx, vpMode, vpW, vpH)
	} else if tab.x11Mode {
		mgr.stageX11TabWindow(cctx, tab, vpW, vpH)
	}

	// Apply explicit controlMode or automatically grant USER control on fullscreen takeover
	// (fixing the bug where BotBrowserOpen left tab.controlMode=="BOT" during user takeover).
	reqCtrl := strings.ToUpper(strings.TrimSpace(params.ControlMode))
	isFullscreen := strings.EqualFold(strings.TrimSpace(params.Mode), "fullscreen")
	tab.mu.Lock()
	if reqCtrl == "BOT" || reqCtrl == "USER" {
		tab.controlMode = reqCtrl
	} else if isFullscreen || tab.controlMode == "" {
		tab.controlMode = "USER"
	}
	tab.mu.Unlock()

	// CRITICAL: Only navigate to params.URL when the persistent tab has NO live page open yet
	// (curURL == "" || curURL == "about:blank"). Never clobber/reload an already-open Bot login page,
	// OAuth redirect (e.g. mail.qq.com -> xui.ptlogin2.qq.com), or user in-page state on attach/reconnect!
	needInitialNav := ""
	if target := strings.TrimSpace(params.URL); target != "" && isBlankOrInitBrowserURL(curURL) {
		if norm, vErr := e.validateBrowserNavigationURL(cctx, target); vErr == nil {
			needInitialNav = norm
			// Pre-populate currentURL & isLoading BEFORE attachSubscriber so the initial frame & snapshot
			// never emit an empty pageUrl (which previously tricked mobile clients into showing Start Screen on first open!).
			tab.mu.Lock()
			tab.currentURL = needInitialNav
			tab.isLoading = true
			tab.mu.Unlock()
		}
	}

	tab.attachSubscriber(cctx, clientID, params.Mode, params.TransportHint, sendFn, sendBinaryFn)
	if needInitialNav != "" {
		if sendBinaryFn != nil {
			tab.startAsyncNavigate(needInitialNav)
		} else {
			_ = tab.navigateAndSettle(cctx, needInitialNav, false)
		}
	} else {
		mctx, mcancel := context.WithTimeout(cctx, 250*time.Millisecond)
		tab.refreshPageMetadata(mctx)
		mcancel()
		tab.triggerAsyncMetadataRefresh(160 * time.Millisecond)
	}

	if sendBinaryFn != nil {
		// Binary stream clients receive frames with zero Base64 overhead via OpBinary / relay.msg2;
		// replay latest raw JPEG immediately (as well as Base64 fallback) so static pages paint in <5ms on first open!
		tab.mu.Lock()
		lf := tab.latestFrame
		lraw := tab.latestRawJPEG
		tab.lastSentB64Len = 0
		tab.lastSentCRC = 0
		tab.lastSentMetaKey = ""
		tab.mu.Unlock()
		if needInitialNav == "" && lf != nil && (len(lraw) > 0 || lf.Data != "") && time.Now().UnixMilli()-lf.TimestampMs < 4000 {
			if len(lraw) > 0 {
				rawCopy := append([]byte(nil), lraw...)
				w, h := lf.Width, lf.Height
				go tab.publishRawJPEGBytes(rawCopy, w, h)
			} else {
				go tab.publishFrameBytes(lf.Data, lf.Width, lf.Height)
			}
		} else {
			go func() {
				ictx, icancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
				defer icancel()
				tab.pushImmediateFrameIfSubscribed(ictx)
			}()
			tab.scheduleSettleFrame(120 * time.Millisecond)
		}
		tab.nudgeX11StreamFrames(80*time.Millisecond, 260*time.Millisecond)
		return tab.snapshotState(false, nil), nil
	}
	st := tab.snapshotState(true, cctx)
	return st, nil
}

func (e *Engine) DetachBrowserTakeover(clientID, sessionID string) {
	mgr := e.peekBrowserManager()
	if mgr == nil {
		return
	}
	sid := normalizeBrowserSessionID(sessionID)
	mgr.mu.Lock()
	tab := mgr.tabs[sid]
	mgr.mu.Unlock()
	if tab != nil {
		tab.detachSubscriber(clientID)
	}
}

func (e *Engine) DetachBrowserClientEverywhere(clientID string) {
	mgr := e.peekBrowserManager()
	if mgr == nil {
		return
	}
	mgr.DetachClientEverywhere(clientID)
}

func (e *Engine) AckBrowserTakeoverFrame(clientID, sessionID string, seq uint64) {
	mgr := e.peekBrowserManager()
	if mgr == nil {
		return
	}
	sid := normalizeBrowserSessionID(sessionID)
	mgr.mu.Lock()
	tab := mgr.tabs[sid]
	mgr.mu.Unlock()
	if tab != nil {
		tab.ackFrame(clientID, seq)
	}
}

func (e *Engine) ResizeBrowserTakeover(ctx context.Context, sessionID, viewportMode string, width, height int) (BrowserTakeoverState, error) {
	sid := normalizeBrowserSessionID(sessionID)
	cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return BrowserTakeoverState{}, err
	}
	tab.mu.Lock()
	prevMode := tab.viewportMode
	curURL := tab.currentURL
	tab.mu.Unlock()
	if err := tab.applyViewport(cctx, viewportMode, width, height); err != nil {
		return BrowserTakeoverState{}, err
	}
	tab.mu.Lock()
	nextMode := tab.viewportMode
	isX11 := tab.x11Mode
	vpW, vpH := tab.viewportW, tab.viewportH
	tab.mu.Unlock()
	if isX11 {
		mgr.stageX11TabWindow(cctx, tab, vpW, vpH)
		tab.nudgeX11StreamFrames(60*time.Millisecond, 200*time.Millisecond)
	}
	// Reload cleanly when flipping MOBILE <-> DESKTOP in headless emulation mode so responsive login pages switch layout.
	// In X11 graphical window mode, resizing the live X11 window triggers native CSS media-query relayout in place without losing form inputs.
	if !isX11 && prevMode != nextMode && !isBlankOrInitBrowserURL(curURL) {
		_, _ = tab.cdp.Call(cctx, "Page.reload", map[string]any{"ignoreCache": false})
		deadline := time.Now().Add(1500 * time.Millisecond)
		select {
		case <-cctx.Done():
		case <-time.After(45 * time.Millisecond):
		}
		for time.Now().Before(deadline) && cctx.Err() == nil {
			rawRS, rErr := tab.cdp.Call(cctx, "Runtime.evaluate", map[string]any{
				"expression":    `document.readyState`,
				"returnByValue": true,
			})
			if rErr == nil {
				var rs struct {
					Result struct {
						Value string `json:"value"`
					} `json:"result"`
				}
				if json.Unmarshal(rawRS, &rs) == nil && (rs.Result.Value == "interactive" || rs.Result.Value == "complete") {
					break
				}
			}
			select {
			case <-cctx.Done():
			case <-time.After(45 * time.Millisecond):
			}
		}
	}
	tab.triggerAsyncMetadataRefresh(160 * time.Millisecond)
	tab.scheduleSettleFrame(220 * time.Millisecond)
	return tab.snapshotState(!tab.hasBinarySubscribers(), cctx), nil
}

func (e *Engine) HandleBrowserTakeoverInput(ctx context.Context, params BrowserTakeoverInputParams) (BrowserTakeoverState, error) {
	sid := normalizeBrowserSessionID(params.SessionID)
	cctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	act := strings.ToLower(strings.TrimSpace(params.Action))
	if act == "navigate" || act == "goto" {
		normURL, vErr := e.validateBrowserNavigationURL(cctx, params.URL)
		if vErr != nil {
			return BrowserTakeoverState{}, vErr
		}
		params.URL = normURL
	}
	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return BrowserTakeoverState{}, err
	}
	return tab.handleInput(cctx, params, func(raw string) (string, error) {
		return e.validateBrowserNavigationURL(cctx, raw)
	})
}

func (e *Engine) FillBrowserTakeoverCredentials(ctx context.Context, params BrowserFillCredentialsParams) (map[string]any, error) {
	sid := normalizeBrowserSessionID(params.SessionID)
	cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return nil, err
	}
	return tab.fillCredentials(cctx, params)
}

func (e *Engine) SnapshotBrowserTakeoverPNG(ctx context.Context, sessionID string) (pngBase64, pageURL, pageTitle string, err error) {
	sid := normalizeBrowserSessionID(sessionID)
	cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return "", "", "", err
	}
	b64, err := tab.capturePNG(cctx)
	if err != nil {
		return "", "", "", err
	}
	tab.mu.Lock()
	pageURL = tab.currentURL
	pageTitle = tab.currentTitle
	tab.mu.Unlock()
	return b64, pageURL, pageTitle, nil
}

func (e *Engine) SetBrowserTakeoverControl(
	ctx context.Context,
	sessionID string,
	controlMode string,
	convID string,
	bubbleID string,
) (BrowserTakeoverState, error) {
	return e.SetBrowserTakeoverControlWithHandoff(ctx, sessionID, controlMode, convID, bubbleID, "")
}

func (e *Engine) SetBrowserTakeoverControlWithHandoff(
	ctx context.Context,
	sessionID string,
	controlMode string,
	convID string,
	bubbleID string,
	handoffValue string,
) (BrowserTakeoverState, error) {
	sid := normalizeBrowserSessionID(sessionID)
	mode := strings.ToUpper(strings.TrimSpace(controlMode))
	if mode != "BOT" {
		mode = "USER"
	}
	cctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()

	mgr := e.getBrowserManager()
	tab, err := mgr.getOrCreateTab(cctx, sid)
	if err != nil {
		return BrowserTakeoverState{}, err
	}
	tab.mu.Lock()
	tab.controlMode = mode
	tab.mu.Unlock()

	if mode == "BOT" && strings.TrimSpace(convID) != "" && strings.TrimSpace(bubbleID) != "" {
		// Hand control back to Bot while keeping live screencast alive so user can watch the Bot work!
		e.ResolveTakeoverWithHandoff(convID, bubbleID, true, handoffValue)
	}
	tab.publishMetadataOnlyIfSubscribed()
	tab.triggerAsyncMetadataRefresh(120 * time.Millisecond)
	tab.scheduleSettleFrame(200 * time.Millisecond)
	return tab.snapshotState(!tab.hasBinarySubscribers(), cctx), nil
}

func (e *Engine) StopBrowserTakeoverTask(ctx context.Context, sessionID, convID, bubbleID string) {
	sid := normalizeBrowserSessionID(sessionID)
	if mgr := e.peekBrowserManager(); mgr != nil {
		mgr.closeSessionTab(ctx, sid)
	}
	if strings.TrimSpace(convID) != "" {
		e.StopBrowserTaskForConversation(convID, bubbleID)
	}
}

func (e *Engine) StopBrowserScreencastForSession(sessionID string) {
	mgr := e.peekBrowserManager()
	if mgr == nil {
		return
	}
	sid := normalizeBrowserSessionID(sessionID)
	mgr.mu.Lock()
	tab := mgr.tabs[sid]
	mgr.mu.Unlock()
	if tab == nil {
		return
	}
	tab.subMu.Lock()
	for _, s := range tab.subscribers {
		s.stop()
	}
	tab.subscribers = make(map[string]*browserStreamSub)
	tab.subMu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
	defer cancel()
	tab.syncScreencast(ctx)
}

func (e *Engine) ActiveBrowserPageInfo(sessionID string) (pageURL, pageTitle string) {
	mgr := e.peekBrowserManager()
	if mgr == nil {
		return "", ""
	}
	sid := normalizeBrowserSessionID(sessionID)
	mgr.mu.Lock()
	tab := mgr.tabs[sid]
	mgr.mu.Unlock()
	if tab == nil || tab.cdp.IsClosed() {
		return "", ""
	}
	tab.mu.Lock()
	pageURL = tab.currentURL
	pageTitle = tab.currentTitle
	tab.mu.Unlock()
	if isBlankOrInitBrowserURL(pageURL) {
		return "", ""
	}
	return pageURL, pageTitle
}

// PushProactiveBrowserTakeoverCard lets the user proactively open a live portrait browser card
// inside any Bot chat (e.g. to pre-log into a website before asking the Bot to work on it).
func (e *Engine) PushProactiveBrowserTakeoverCard(ctx context.Context, convID, rawURL, title, detail string) (proto.BotChatBubble, error) {
	snap := e.store.Snapshot()
	var targetConv *proto.BotConversation
	for i := range snap.BotConversations {
		if snap.BotConversations[i].ID == convID {
			c := snap.BotConversations[i]
			targetConv = &c
			break
		}
	}
	if targetConv == nil {
		return proto.BotChatBubble{}, fmt.Errorf("未找到 Bot 对话: %s", convID)
	}
	sid := normalizeBrowserSessionID(targetConv.BotID)
	t := strings.TrimSpace(title)
	if t == "" {
		t = "竖屏实时浏览器 · 网页登录"
	}
	d := strings.TrimSpace(detail)
	if d == "" {
		d = "登录完成后状态会长期保留在这台宿主机上，点击「登好了，交给 Bot 继续」即可让 Bot 复用登录态。"
	}
	var normURL string
	if strings.TrimSpace(rawURL) != "" {
		var err error
		normURL, err = e.validateBrowserNavigationURL(ctx, rawURL)
		if err != nil {
			return proto.BotChatBubble{}, err
		}
	}

	card := &proto.BotTakeoverCard{
		ID:             e.store.NextID("tc"),
		Title:          t,
		HostName:       discovery.DefaultHostName(),
		Detail:         d,
		Kind:           "BROWSER",
		SessionID:      sid,
		PageURL:        normURL,
		ViewportMode:   "MOBILE",
		ViewportWidth:  defaultMobileViewportW,
		ViewportHeight: defaultMobileViewportH,
	}
	card = e.enrichTakeoverCardWithBrowserMode(ctx, sid, card, normURL != "")

	nowMs := time.Now().UnixMilli()
	speakerID := targetConv.BotID
	bubble := proto.BotChatBubble{
		ID:             e.store.NextID("bb"),
		IsFromUser:     false,
		Text:           "已为你打开竖屏实时网页，直接在下方卡片中登录即可，登录态会自动保存。",
		Timestamp:      time.Now().Format("15:04"),
		SpeakerBotID:   &speakerID,
		DeliveryStatus: "REPLIED",
		TakeoverCard:   card,
		CreatedAtMs:    nowMs,
	}

	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				bubbleMs := nowMs
				if floorMs := store.MaxBotConvBubbleCreatedAtMs(c); floorMs > bubbleMs {
					bubbleMs = floorMs
				}
				bubble.CreatedAtMs = bubbleMs
				c.Messages = append(c.Messages, bubble)
				c.LastTime = "刚刚"
				c.UpdatedAtMs = bubbleMs
				c.OrderSeq = e.store.NextBotOrderSeq()
				c.MessageSeq++
				c.RunState = "TAKEOVER_REQUIRED"
				setBotLiveExpression(&c, "等待你接管", BotExpression{Emoji: "🤝", Action: "wait_peek"})
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
	return bubble, nil
}
