package orchestrator

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"runtime/debug"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/i18n"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

type botRunScope struct {
	topicID           *string
	sideChatID        *string
	primaryBubbleID   string
	activeBubbleIDs   map[string]string
	approvalBubbleIDs map[string]bool
}

type pendingTakeoverHandoff struct {
	filePath  string
	createdAt time.Time
}

type botTurnCheckpoint struct {
	Workdir  string
	TreeHash string
	SavedAt  time.Time
}

type approvalGateEntry struct {
	ch   chan struct{}
	refs int
}

type Engine struct {
	store *store.Store

	mu                 sync.Mutex
	memoryMu           sync.Mutex
	routineMu          sync.Mutex
	proactiveMu        sync.Mutex
	browserMu          sync.Mutex
	profileMu          sync.Mutex
	sessionCancels     map[string]context.CancelFunc
	asyncParentCancels map[string]map[string]context.CancelFunc
	activeChatRuns     map[string]string
	delegatedRuns      map[string]*delegatedRunState
	wakeupBarriers     map[string]*wakeupBarrier
	blackboards        map[string]*sessionBlackboard
	localHTTPBase      string
	orchSocketPath     string
	miloCLIBin         string
	botCancels         map[string]context.CancelFunc
	activeBotRuns      map[string]string
	activeBotScopes    map[string]botRunScope
	approvalWaiters    map[string]chan bool
	approvalGates      map[string]*approvalGateEntry
	scriptProcs             map[string]*runningScriptProc
	browserSessions         map[string]*botBrowserSession
	browserMgr              *browserHostManager
	pendingBrowserTakeovers map[string]*proto.BotTakeoverCard
	pendingHandoffFiles     map[string]pendingTakeoverHandoff
	lastBotCheckpoints      map[string]botTurnCheckpoint
	proactiveInFlight       map[string]bool
	proactiveScoutFn        proactiveScoutFunc
	proactiveWriterFn       proactiveWriterFunc
	memoryReflectorFn       memoryReflectorFunc
	schedulerStop           context.CancelFunc
	engineCtx               context.Context
	stopped                 bool
	startedAt               time.Time
	bgWG                    sync.WaitGroup
	lastSchedMinute         string
	lastSchedTick           time.Time
	// Post-turn usage refresh debounce & singleflight (per provider)
	usageRefreshMu       sync.Mutex
	usageRefreshInFlight map[string]bool
	usageRefreshLastAt   map[string]time.Time
	// Bot pre-turn disk/BM25 mtime caches (guarded by memoryMu)
	routingStatsCache map[string]cachedRoutingStats
	skillsCache       cachedSkillsSnapshot
	archiveCache      map[string]*cachedArchiveBM25
}

func New(st *store.Store) *Engine {
	bgCtx, bgCancel := context.WithCancel(context.Background())
	return &Engine{
		store:                   st,
		sessionCancels:          make(map[string]context.CancelFunc),
		asyncParentCancels:      make(map[string]map[string]context.CancelFunc),
		activeChatRuns:          make(map[string]string),
		delegatedRuns:           make(map[string]*delegatedRunState),
		wakeupBarriers:          make(map[string]*wakeupBarrier),
		blackboards:             make(map[string]*sessionBlackboard),
		botCancels:              make(map[string]context.CancelFunc),
		activeBotRuns:           make(map[string]string),
		activeBotScopes:         make(map[string]botRunScope),
		approvalWaiters:         make(map[string]chan bool),
		approvalGates:           make(map[string]*approvalGateEntry),
		scriptProcs:             make(map[string]*runningScriptProc),
		browserSessions:         make(map[string]*botBrowserSession),
		pendingBrowserTakeovers: make(map[string]*proto.BotTakeoverCard),
		pendingHandoffFiles:     make(map[string]pendingTakeoverHandoff),
		lastBotCheckpoints:      make(map[string]botTurnCheckpoint),
		proactiveInFlight:       make(map[string]bool),
		usageRefreshInFlight:    make(map[string]bool),
		usageRefreshLastAt:      make(map[string]time.Time),
		routingStatsCache:       make(map[string]cachedRoutingStats),
		archiveCache:            make(map[string]*cachedArchiveBM25),
		schedulerStop:           bgCancel,
		engineCtx:               bgCtx,
		startedAt:               time.Now(),
	}
}

func (e *Engine) Start(ctx context.Context) {
	e.SyncRuntimeSecrets()
	var initCatalog []proto.ModelOption
	e.store.Read(func(d *store.DiskState) {
		initCatalog = store.CloneModelCatalog(d.ModelCatalog)
	})
	if len(initCatalog) > 0 {
		healed, changed := providers.SanitizeModelCatalogChanged(initCatalog)
		if changed {
			e.store.MutateAndEmit("catalogHeal", func(d *store.DiskState) proto.DeltaPatch {
				d.ModelCatalog = healed
				return proto.DeltaPatch{ModelCatalog: healed}
			})
		}
		providers.SeedModelCatalogIfEmpty(healed)
	}
	e.recoverOrchStateOnStart()
	e.NormalizeLegacyCronLabels()
	e.HydrateProactiveTelemetry()
	sctx, cancel := context.WithCancel(ctx)
	e.mu.Lock()
	if e.schedulerStop != nil {
		e.schedulerStop()
	}
	e.stopped = false
	e.schedulerStop = cancel
	e.engineCtx = sctx
	e.mu.Unlock()
	// Run external CLI/quota probes asynchronously so /v1/health and /ws serve immediately on cold boot.
	go e.RefreshSubscriptions(sctx)
	go e.runSchedulerLoop(sctx)
	// Pre-warm persistent Chrome asynchronously after boot (skipped under `go test` or E2E harnesses) for Muse-speed first open.
	if flag.Lookup("test.v") == nil && os.Getenv("MILO_DISABLE_BROWSER_WARMUP") != "1" {
		go func() {
			t := time.NewTimer(1500 * time.Millisecond)
			defer t.Stop()
			select {
			case <-sctx.Done():
				return
			case <-t.C:
			}
			browserEnabled := false
			e.store.Read(func(d *store.DiskState) {
				browserEnabled = e.isPluginEnabled(d.Plugins, "pl_browser")
			})
			if browserEnabled {
				e.WarmBrowser(sctx)
			}
		}()
	}
}

func (e *Engine) SyncRuntimeSecrets() {
	raw := e.store.ProviderSecrets()
	converted := make(map[string]providers.SecretConfig, len(raw))
	for k, v := range raw {
		converted[k] = providers.SecretConfig{
			APIKey:       v.APIKey,
			BaseURL:      v.BaseURL,
			CustomModels: v.CustomModels,
			Enabled:      v.Enabled,
		}
	}
	providers.SetRuntimeSecrets(converted)
}

func (e *Engine) Stop() {
	e.mu.Lock()
	e.stopped = true
	if e.schedulerStop != nil {
		e.schedulerStop()
	}
	for _, fn := range e.sessionCancels {
		fn()
	}
	for _, byRun := range e.asyncParentCancels {
		for _, fn := range byRun {
			if fn != nil {
				fn()
			}
		}
	}
	e.asyncParentCancels = make(map[string]map[string]context.CancelFunc)
	for _, fn := range e.botCancels {
		fn()
	}
	for _, sp := range e.scriptProcs {
		if sp != nil {
			sp.mu.Lock()
			isRunning := sp.script.Status == "running"
			cmd := sp.cmd
			cancelFn := sp.cancel
			sp.cmd = nil
			sp.cancel = nil
			sp.mu.Unlock()
			if isRunning {
				if cmd != nil && cmd.Process != nil {
					terminateExecProcessGroup(cmd.Process)
				}
				if cancelFn != nil {
					cancelFn()
				}
			}
		}
	}
	for _, ch := range e.approvalWaiters {
		select {
		case ch <- false:
		default:
		}
	}
	e.mu.Unlock()

	e.browserMu.Lock()
	bm := e.browserMgr
	var handoffPaths []string
	for k, h := range e.pendingHandoffFiles {
		if h.filePath != "" {
			handoffPaths = append(handoffPaths, h.filePath)
		}
		delete(e.pendingHandoffFiles, k)
	}
	e.browserMu.Unlock()
	for _, p := range handoffPaths {
		_ = os.Remove(p)
	}
	if bm != nil {
		bm.Stop()
	}
	providers.CloseWarmAgyACPPool()
	e.bgWG.Wait()
	if e.store != nil {
		e.store.FlushNow()
	}
}

func (e *Engine) spawnBackground(fn func(ctx context.Context)) bool {
	if fn == nil {
		return false
	}
	e.mu.Lock()
	if e.stopped {
		e.mu.Unlock()
		return false
	}
	bgCtx := e.engineCtx
	if bgCtx == nil {
		bgCtx = context.Background()
	}
	e.bgWG.Add(1)
	e.mu.Unlock()
	go func() {
		defer e.bgWG.Done()
		fn(bgCtx)
	}()
	return true
}

func (e *Engine) registerAsyncParentCancel(parentID, runID string, cancel context.CancelFunc) {
	parentID = strings.TrimSpace(parentID)
	runID = strings.TrimSpace(runID)
	if parentID == "" || runID == "" || cancel == nil {
		return
	}
	e.mu.Lock()
	stopped := e.stopped
	if !stopped {
		if e.asyncParentCancels == nil {
			e.asyncParentCancels = make(map[string]map[string]context.CancelFunc)
		}
		if e.asyncParentCancels[parentID] == nil {
			e.asyncParentCancels[parentID] = make(map[string]context.CancelFunc)
		}
		e.asyncParentCancels[parentID][runID] = cancel
	}
	e.mu.Unlock()
	if stopped {
		cancel()
	}
}

func (e *Engine) unregisterAsyncParentCancel(parentID, runID string) {
	parentID = strings.TrimSpace(parentID)
	runID = strings.TrimSpace(runID)
	if parentID == "" || runID == "" {
		return
	}
	e.mu.Lock()
	if byRun := e.asyncParentCancels[parentID]; byRun != nil {
		delete(byRun, runID)
		if len(byRun) == 0 {
			delete(e.asyncParentCancels, parentID)
		}
	}
	e.mu.Unlock()
}

func (e *Engine) cancelAsyncParentRuns(parentID string) {
	parentID = strings.TrimSpace(parentID)
	if parentID == "" {
		return
	}
	var cancels []context.CancelFunc
	e.mu.Lock()
	if byRun := e.asyncParentCancels[parentID]; byRun != nil {
		for _, fn := range byRun {
			if fn != nil {
				cancels = append(cancels, fn)
			}
		}
		delete(e.asyncParentCancels, parentID)
	}
	e.mu.Unlock()
	for _, fn := range cancels {
		fn()
	}
}

func resolveRealOrParentPath(raw string) (string, bool) {
	clean := strings.TrimSpace(raw)
	if clean == "" {
		return "", false
	}
	abs, err := filepath.Abs(clean)
	if err != nil {
		return "", false
	}
	if realP, err := filepath.EvalSymlinks(abs); err == nil {
		return filepath.Clean(realP), true
	}
	parent := filepath.Dir(abs)
	if realParent, err := filepath.EvalSymlinks(parent); err == nil {
		return filepath.Clean(filepath.Join(realParent, filepath.Base(abs))), true
	}
	return filepath.Clean(abs), true
}

func clampWorkdirWithinConfiguredRoot(workdirOverride, configuredRoot string) string {
	overrideExpanded := gitops.ExpandHome(strings.TrimSpace(workdirOverride))
	rootTrim := strings.TrimSpace(configuredRoot)
	if rootTrim == "" {
		return overrideExpanded
	}
	rootExpanded := gitops.ExpandHome(rootTrim)
	if overrideExpanded == "" {
		return rootExpanded
	}
	realRoot, okRoot := resolveRealOrParentPath(rootExpanded)
	realOver, okOver := resolveRealOrParentPath(overrideExpanded)
	if !okRoot || !okOver {
		return rootExpanded
	}
	rel, err := filepath.Rel(realRoot, realOver)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
		return rootExpanded
	}
	return overrideExpanded
}

func strPtr(v string) *string { return &v }

var rawEffortLabels = map[string]string{
	"NONE":    "无思考",
	"MINIMAL": "极简",
	"LOW":     "低",
	"MEDIUM":  "中",
	"HIGH":    "高",
	"XHIGH":   "超高",
	"MAX":     "最高",
	"ULTRA":   "极限",
}

// LocalizedEffortLabel maps raw ReasoningEffort enum names (e.g. "MEDIUM", "XHIGH") to localized Chinese UI labels.
func LocalizedEffortLabel(effort, provider string) string {
	_ = provider
	trimmed := strings.TrimSpace(effort)
	if trimmed == "" {
		return "高"
	}
	upper := strings.ToUpper(trimmed)
	if lbl, ok := rawEffortLabels[upper]; ok {
		return lbl
	}
	return trimmed
}

func isRawEffortEnum(v string) bool {
	upper := strings.ToUpper(strings.TrimSpace(v))
	_, ok := rawEffortLabels[upper]
	return ok
}

func findCatalogOption(catalog []proto.ModelOption, prov, modelName string) *proto.ModelOption {
	for i := range catalog {
		m := &catalog[i]
		if (prov == "" || m.Provider == prov) &&
			(strings.EqualFold(m.Name, modelName) || (m.Slug != "" && strings.EqualFold(m.Slug, modelName))) {
			return m
		}
	}
	return nil
}

func sessionUsesManualEffort(catalog []proto.ModelOption, prov, modelName, effort string) bool {
	if opt := findCatalogOption(catalog, prov, modelName); opt != nil {
		if len(opt.SupportedEfforts) == 0 {
			return false
		}
		if strings.EqualFold(effort, "NONE") {
			for _, s := range opt.SupportedEfforts {
				if strings.EqualFold(s, "NONE") {
					return true
				}
			}
			return false
		}
	}
	return true
}

func formatSessionModelTag(prov, mod, effLbl string, manualEffort bool) string {
	if manualEffort && effLbl != "" {
		return fmt.Sprintf("%s · %s · 思考:%s", prov, mod, effLbl)
	}
	return fmt.Sprintf("%s · %s", prov, mod)
}

func normalizeSessionMessagesEffort(sess *proto.ChatSession) bool {
	changed := false
	for mi := range sess.Messages {
		m := &sess.Messages[mi]
		if m.IsUser {
			continue
		}
		prov := sess.ProviderName
		if m.ProviderName != nil && strings.TrimSpace(*m.ProviderName) != "" {
			prov = *m.ProviderName
		}
		if m.EffortLabel != nil && isRawEffortEnum(*m.EffortLabel) {
			loc := LocalizedEffortLabel(*m.EffortLabel, prov)
			if loc != *m.EffortLabel {
				m.EffortLabel = &loc
				changed = true
			}
		}
		if m.ModelTag != nil && strings.Contains(*m.ModelTag, "思考:") {
			parts := strings.Split(*m.ModelTag, "·")
			tagChanged := false
			for pi, part := range parts {
				p := strings.TrimSpace(part)
				parts[pi] = p
				if strings.HasPrefix(p, "思考:") {
					raw := strings.TrimSpace(strings.TrimPrefix(p, "思考:"))
					if isRawEffortEnum(raw) {
						parts[pi] = "思考:" + LocalizedEffortLabel(raw, prov)
						tagChanged = true
					}
				}
			}
			if tagChanged {
				rebuilt := strings.Join(parts, " · ")
				m.ModelTag = &rebuilt
				changed = true
			}
		}
	}
	return changed
}

func reconcileDiskModels(d *store.DiskState) (changedSessions []proto.ChatSession) {
	changedSessions, _ = reconcileDiskModelsDetailed(d)
	return changedSessions
}

func reconcileDiskModelsDetailed(d *store.DiskState) (changedSessions []proto.ChatSession, changedBots []proto.BotContact) {
	sessionDirty := make([]bool, len(d.Sessions))
	botDirty := make([]bool, len(d.Bots))
	for i := range d.Sessions {
		if normalizeSessionMessagesEffort(&d.Sessions[i]) {
			sessionDirty[i] = true
		}
	}

	if len(d.ModelCatalog) > 0 && len(d.ProviderSubscriptions) > 0 {
		authEnabled := make(map[string]bool, len(d.ProviderSubscriptions))
		var activeProviders []string
		for _, s := range d.ProviderSubscriptions {
			if s.Installed && s.IsEnabled {
				authEnabled[s.Provider] = true
				activeProviders = append(activeProviders, s.Provider)
			}
		}
		if len(activeProviders) > 0 {
			firstModelFor := func(prov string) string {
				for _, m := range d.ModelCatalog {
					if m.Provider == prov {
						return m.Name
					}
				}
				return ""
			}
			findCanonicalModel := func(prov, curModel string) (*proto.ModelOption, string) {
				if opt := findCatalogOption(d.ModelCatalog, prov, curModel); opt != nil {
					return opt, ""
				}
				if prov == "Antigravity" {
					if baseKey, extEff := providers.NormalizeLegacyAgyModel(curModel); baseKey != "" {
						if opt := findCatalogOption(d.ModelCatalog, prov, baseKey); opt != nil {
							return opt, extEff
						}
					}
				}
				return nil, ""
			}
			coerceEffStr := func(opt *proto.ModelOption, requested string) string {
				if opt == nil {
					if strings.TrimSpace(requested) == "" {
						return "HIGH"
					}
					return strings.ToUpper(strings.TrimSpace(requested))
				}
				res := providers.CoerceEffortForOption(opt, requested)
				if res == "" {
					return "NONE"
				}
				return res
			}
			reconcilePair := func(curProv, curModel, curEff string) (string, string, string, bool) {
				nextProv := curProv
				changed := false
				if !authEnabled[nextProv] {
					nextProv = activeProviders[0]
					changed = true
				}
				var matchedOpt *proto.ModelOption
				nextModel := curModel
				nextEff := curEff
				if !changed {
					var extEff string
					matchedOpt, extEff = findCanonicalModel(nextProv, nextModel)
					if matchedOpt != nil {
						if matchedOpt.Name != curModel {
							nextModel = matchedOpt.Name
							if extEff != "" {
								nextEff = extEff
							}
							changed = true
						}
					}
				}
				if changed || matchedOpt == nil {
					if matchedOpt == nil {
						if m := firstModelFor(nextProv); m != "" {
							nextModel = m
							matchedOpt = findCatalogOption(d.ModelCatalog, nextProv, m)
							changed = true
						}
					}
				}
				coercedEff := coerceEffStr(matchedOpt, nextEff)
				if coercedEff != "" && !strings.EqualFold(coercedEff, curEff) {
					nextEff = coercedEff
					changed = true
				}
				return nextProv, nextModel, nextEff, changed
			}

			for i := range d.Sessions {
				np, nm, ne, ch := reconcilePair(d.Sessions[i].ProviderName, d.Sessions[i].ModelName, d.Sessions[i].ReasoningEffort)
				if ch {
					if np != d.Sessions[i].ProviderName {
						d.Sessions[i].ProviderSessionID = ""
					}
					d.Sessions[i].ProviderName = np
					d.Sessions[i].ModelName = nm
					d.Sessions[i].ReasoningEffort = ne
					sessionDirty[i] = true
				}
			}
			for i := range d.Bots {
				np, nm, ne, ch := reconcilePair(d.Bots[i].ProviderName, d.Bots[i].Model, d.Bots[i].Effort)
				if ch {
					d.Bots[i].ProviderName = np
					d.Bots[i].Model = nm
					d.Bots[i].Effort = ne
					botDirty[i] = true
				}
				altProv := np
				for _, ap := range activeProviders {
					if ap != np {
						altProv = ap
						break
					}
				}
				if fm := firstModelFor(altProv); fm != "" && findCatalogOption(d.ModelCatalog, altProv, d.Bots[i].FallbackModel) == nil {
					d.Bots[i].FallbackModel = fm
					botDirty[i] = true
				}
			}
		}
	}

	for i, dirty := range sessionDirty {
		if dirty {
			changedSessions = append(changedSessions, d.Sessions[i])
		}
	}
	for i, dirty := range botDirty {
		if dirty {
			changedBots = append(changedBots, d.Bots[i])
		}
	}
	return changedSessions, changedBots
}

func (e *Engine) RefreshSubscriptions(ctx context.Context) []proto.ProviderSubscription {
	return e.refreshSubscriptions(ctx, false)
}

func (e *Engine) RefreshSubscriptionsForce(ctx context.Context) []proto.ProviderSubscription {
	providers.InvalidateSubscriptionCache()
	return e.refreshSubscriptions(ctx, true)
}

func (e *Engine) refreshSubscriptions(ctx context.Context, force bool) []proto.ProviderSubscription {
	var prevSubs []proto.ProviderSubscription
	e.store.Read(func(d *store.DiskState) {
		prevSubs = store.CloneProviderSubs(d.ProviderSubscriptions)
	})
	fresh, catalog := providers.ProbeSubscriptionsAndCatalogWithOptions(ctx, prevSubs, force)
	usageByProv := e.store.ProviderUsageStatsMap(time.Now())
	for i := range fresh {
		if st, ok := usageByProv[fresh[i].Provider]; ok {
			if fresh[i].UsageStats != nil {
				merged := providers.MergeUsageStats(*fresh[i].UsageStats, st)
				fresh[i].UsageStats = &merged
			} else {
				cp := st
				fresh[i].UsageStats = &cp
			}
		} else if fresh[i].UsageStats == nil && fresh[i].Authenticated && !fresh[i].HasQuotaWindow {
			zero := proto.ProviderUsageStats{}
			fresh[i].UsageStats = &zero
		}
	}

	var changedBots []proto.BotContact
	e.store.MutateAndEmit("subscriptionsUpdate", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = fresh
		d.ModelCatalog = catalog
		var changedSessions []proto.ChatSession
		changedSessions, changedBots = reconcileDiskModelsDetailed(d)
		d.Quota = providers.ComputeAggregateQuota(fresh, d.Quota)
		cpQuota := d.Quota

		return proto.DeltaPatch{
			ProviderSubscriptions: fresh,
			ModelCatalog:          catalog,
			Sessions:              changedSessions,
			Quota:                 &cpQuota,
		}
	})
	for _, b := range changedBots {
		botCopy := b
		e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
			return proto.DeltaPatch{Bot: &botCopy}
		})
	}
	return fresh
}

func (e *Engine) ToggleProviderSubscription(provider string, enabled *bool) ([]proto.ProviderSubscription, proto.QuotaSnapshot) {
	var outSubs []proto.ProviderSubscription
	var outQuota proto.QuotaSnapshot
	e.store.MutateAndEmit("subscriptionsUpdate", func(d *store.DiskState) proto.DeltaPatch {
		enabledCount := 0
		targetIdx := -1
		for i := range d.ProviderSubscriptions {
			if d.ProviderSubscriptions[i].IsEnabled {
				enabledCount++
			}
			if d.ProviderSubscriptions[i].Provider == provider {
				targetIdx = i
			}
		}
		if targetIdx >= 0 {
			next := !d.ProviderSubscriptions[targetIdx].IsEnabled
			if enabled != nil {
				next = *enabled
			}
			if next && !d.ProviderSubscriptions[targetIdx].Authenticated {
				// Cannot enable an unauthenticated / unconnected provider.
				next = false
			}
			if d.ProviderSubscriptions[targetIdx].IsEnabled && !next && enabledCount <= 1 {
				next = true
			}
			d.ProviderSubscriptions[targetIdx].IsEnabled = next
		}
		d.Quota = providers.ComputeAggregateQuota(d.ProviderSubscriptions, d.Quota)
		outSubs = append([]proto.ProviderSubscription(nil), d.ProviderSubscriptions...)
		outQuota = d.Quota
		cpQuota := outQuota
		return proto.DeltaPatch{
			ProviderSubscriptions: outSubs,
			Quota:                 &cpQuota,
		}
	})
	return outSubs, outQuota
}

func (e *Engine) CheckProviderCLIUpdate(ctx context.Context, provider string) (currentVer, latestVer, status string, subs []proto.ProviderSubscription, err error) {
	var prevSubs []proto.ProviderSubscription
	e.store.Read(func(d *store.DiskState) {
		prevSubs = store.CloneProviderSubs(d.ProviderSubscriptions)
	})
	var target *proto.ProviderSubscription
	for i := range prevSubs {
		if strings.EqualFold(prevSubs[i].Provider, provider) {
			cp := prevSubs[i]
			target = &cp
			break
		}
	}
	if target == nil {
		return "", "", "unchecked", prevSubs, fmt.Errorf("未找到提供商 %s", provider)
	}
	currentVer = providers.CleanSemverString(target.VersionLabel)
	latestVer, status, err = providers.CheckProviderCLIUpdate(ctx, target.Provider, currentVer, target.BinaryPath)
	if err != nil {
		return currentVer, latestVer, status, prevSubs, err
	}
	e.store.MutateAndEmit("subscriptionsUpdate", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.ProviderSubscriptions {
			if strings.EqualFold(d.ProviderSubscriptions[i].Provider, target.Provider) {
				d.ProviderSubscriptions[i].LatestVersion = latestVer
				d.ProviderSubscriptions[i].UpdateStatus = status
				break
			}
		}
		subs = append([]proto.ProviderSubscription(nil), d.ProviderSubscriptions...)
		return proto.DeltaPatch{ProviderSubscriptions: subs}
	})
	return currentVer, latestVer, status, subs, nil
}

func (e *Engine) UpdateProviderCLI(ctx context.Context, provider string) (prevVer, newVer, output string, subs []proto.ProviderSubscription, err error) {
	var prevSubs []proto.ProviderSubscription
	e.store.Read(func(d *store.DiskState) {
		prevSubs = store.CloneProviderSubs(d.ProviderSubscriptions)
	})
	binPath := ""
	canonProv := provider
	for _, s := range prevSubs {
		if strings.EqualFold(s.Provider, provider) {
			binPath = s.BinaryPath
			canonProv = s.Provider
			break
		}
	}
	prevVer, newVer, output, err = providers.UpdateProviderCLI(ctx, canonProv, binPath)
	if err != nil {
		return prevVer, newVer, output, prevSubs, err
	}
	subs = e.RefreshSubscriptionsForce(ctx)
	return prevVer, newVer, output, subs, nil
}

func (e *Engine) RunProviderAuthAction(ctx context.Context, provider, action string) (proto.ProviderAuthActionResult, error) {
	return providers.RunProviderAuthAction(ctx, provider, action, func() {
		e.mu.Lock()
		baseCtx := e.engineCtx
		e.mu.Unlock()
		if baseCtx == nil || baseCtx.Err() != nil {
			baseCtx = context.Background()
		}
		pctx, cancel := context.WithTimeout(baseCtx, 20*time.Second)
		defer cancel()
		e.RefreshSubscriptionsForce(pctx)
	})
}

func (e *Engine) GetOpenCodeConfig() (proto.OpenCodeModelConfig, error) {
	var catalog []proto.ModelOption
	e.store.Read(func(d *store.DiskState) {
		catalog = store.CloneModelCatalog(d.ModelCatalog)
	})
	home, _ := os.UserHomeDir()
	return providers.ReadOpenCodeModelConfig(home, catalog)
}

func (e *Engine) SetOpenCodeConfig(ctx context.Context, model, smallModel string) (proto.OpenCodeModelConfig, []proto.ProviderSubscription, error) {
	home, _ := os.UserHomeDir()
	cfg, err := providers.WriteOpenCodeModelConfig(home, model, smallModel)
	if err != nil {
		return proto.OpenCodeModelConfig{}, nil, err
	}
	subs := e.RefreshSubscriptionsForce(ctx)
	var catalog []proto.ModelOption
	e.store.Read(func(d *store.DiskState) {
		catalog = store.CloneModelCatalog(d.ModelCatalog)
	})
	freshCfg, _ := providers.ReadOpenCodeModelConfig(home, catalog)
	if freshCfg.ConfigPath != "" {
		cfg = freshCfg
	}
	return cfg, subs, nil
}

func recordRunTokenUsage(st *store.Store, res providers.TurnResult, fallbackProvider, fallbackModel, prompt, finalText string, isFast bool) {
	inTok := res.InputTokens
	outTok := res.OutputTokens
	if inTok+outTok <= 0 && len(finalText) > 0 {
		inTok = len(prompt) / 4
		outTok = len(finalText) / 4
		if inTok+outTok <= 0 {
			outTok = 1
		}
	}
	prov := strings.TrimSpace(res.ProviderUsed)
	if prov == "" {
		prov = strings.TrimSpace(fallbackProvider)
	}
	mdl := strings.TrimSpace(res.ModelUsed)
	if mdl == "" {
		mdl = strings.TrimSpace(fallbackModel)
	}
	st.RecordProviderUsage(prov, mdl, inTok, outTok, isFast, false)
}

const postTurnUsageCooldown = 45 * time.Second

// schedulePostTurnUsageRefresh debounces and scopes post-turn quota refresh strictly to the
// single provider that actually executed, with singleflight + 45s cooldown per provider.
func (e *Engine) schedulePostTurnUsageRefresh(provider string) {
	prov := strings.TrimSpace(provider)
	if prov == "" {
		return
	}
	e.mu.Lock()
	ctx := e.engineCtx
	e.mu.Unlock()
	if ctx == nil || ctx.Err() != nil {
		return
	}
	now := time.Now()
	e.usageRefreshMu.Lock()
	if e.usageRefreshInFlight == nil {
		e.usageRefreshInFlight = make(map[string]bool)
	}
	if e.usageRefreshLastAt == nil {
		e.usageRefreshLastAt = make(map[string]time.Time)
	}
	if e.usageRefreshInFlight[prov] || now.Sub(e.usageRefreshLastAt[prov]) < postTurnUsageCooldown {
		e.usageRefreshMu.Unlock()
		return
	}
	e.usageRefreshInFlight[prov] = true
	e.usageRefreshLastAt[prov] = now
	e.usageRefreshMu.Unlock()

	go func() {
		defer func() {
			e.usageRefreshMu.Lock()
			delete(e.usageRefreshInFlight, prov)
			e.usageRefreshMu.Unlock()
		}()
		t := time.NewTimer(3 * time.Second)
		defer t.Stop()
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		var prevSub proto.ProviderSubscription
		found := false
		e.store.Read(func(d *store.DiskState) {
			for _, sub := range d.ProviderSubscriptions {
				if strings.EqualFold(sub.Provider, prov) {
					prevSub = sub
					found = true
					break
				}
			}
		})
		if !found {
			return
		}
		pctx, cancel := context.WithTimeout(ctx, 12*time.Second)
		defer cancel()
		updated, changed := providers.ProbeSingleProviderUsage(pctx, prevSub.Provider, prevSub)
		if !changed {
			return
		}
		usageByProv := e.store.ProviderUsageStatsMap(time.Now())
		if st, ok := usageByProv[updated.Provider]; ok {
			if updated.UsageStats != nil {
				merged := providers.MergeUsageStats(*updated.UsageStats, st)
				updated.UsageStats = &merged
			} else {
				cp := st
				updated.UsageStats = &cp
			}
		}
		e.store.MutateAndEmit("subscriptionsUpdate", func(d *store.DiskState) proto.DeltaPatch {
			matched := false
			for i := range d.ProviderSubscriptions {
				if strings.EqualFold(d.ProviderSubscriptions[i].Provider, updated.Provider) {
					d.ProviderSubscriptions[i] = updated
					matched = true
					break
				}
			}
			if !matched {
				return proto.DeltaPatch{}
			}
			d.Quota = providers.ComputeAggregateQuota(d.ProviderSubscriptions, d.Quota)
			cpQuota := d.Quota
			outSubs := append([]proto.ProviderSubscription(nil), d.ProviderSubscriptions...)
			return proto.DeltaPatch{
				ProviderSubscriptions: outSubs,
				Quota:                 &cpQuota,
			}
		})
	}()
}

// ImportMissingSeeds imports non-legacy user entities if needed (ignores old demo fixtures).
func (e *Engine) ImportMissingSeeds(snap *proto.WorkspaceSyncSnapshot) {
	if snap == nil {
		return
	}
	isDemoProjectID := func(id string) bool {
		return id == "proj_nexus" || id == "proj_t3" || id == "proj_bot"
	}
	isDemoSessionID := func(id string) bool {
		return strings.HasPrefix(id, "sess_") && len(id) <= 16 && id != "sess_home" || strings.HasPrefix(id, "sa_seed_")
	}
	e.store.MutateAndEmit("seedImport", func(d *store.DiskState) proto.DeltaPatch {
		projSeen := map[string]bool{}
		for _, p := range d.Projects {
			projSeen[p.ID] = true
		}
		for _, p := range snap.Projects {
			if p.ID != "" && !projSeen[p.ID] && !isDemoProjectID(p.ID) {
				projSeen[p.ID] = true
				d.Projects = append(d.Projects, p)
			}
		}

		sessSeen := map[string]bool{}
		for _, s := range d.Sessions {
			sessSeen[s.ID] = true
		}
		for _, s := range snap.Sessions {
			if s.ID != "" && !sessSeen[s.ID] && !isDemoSessionID(s.ID) {
				sessSeen[s.ID] = true
				s.IsRunning = false
				s.ActiveMessageID = nil
				d.Sessions = append(d.Sessions, s)
			}
		}
		reconcileDiskModels(d)
		return proto.DeltaPatch{Kind: "seedImport"}
	})
}

func (e *Engine) isPluginEnabled(plugins []proto.PluginItem, id string) bool {
	for _, pl := range plugins {
		if pl.ID == id {
			return pl.IsEnabled
		}
	}
	return false
}

func (e *Engine) buildChatSystemPrompt(sess proto.ChatSession, workdir string, plugins []proto.PluginItem, miloMCP *providers.MiloMCPConfig) string {
	var parts []string
	if sess.ProjectID == nil && sess.ParentSessionID == nil {
		parts = append(parts, "当前为未绑定特定代码仓库的独立对话：若用户提出的是通用问题、概念探讨或经验咨询，请直接回答，不要无故扫描本地目录或读取历史文件；仅当用户明确要求查看、运行或修改本机文件与命令时再调用工具。")
	}
	if sess.ParentSessionID == nil && miloMCP != nil {
		modelsSummary := formatCompactEnabledModelsSummary(e.ListOrchestratorModels())
		var sb strings.Builder
		sb.WriteString("[Milo v3 跨模型多代理编排引擎]\n")
		sb.WriteString("本会话已挂载 Milo v3 原生编排工具，可按需拉起已启用模型与提供商的真实子代理，并实时浮出在手机端与电脑端的悬浮子代理栏中：\n")
		if modelsSummary != "" {
			sb.WriteString("当前已启用模型：")
			sb.WriteString(modelsSummary)
			sb.WriteString("\n")
		}
		sb.WriteString("触发边界（必须严格遵守）：\n")
		sb.WriteString("- 默认由你直接独立回答，严禁擅自拉起子代理、辩论或 DAG。\n")
		sb.WriteString("- 仅当用户明确指令开启多代理/子代理、明确点名调用其他或多个模型、或明确要求「多模型并行 / 盲审辩论 / 交叉审查 / 第二意见」时，才调用编排工具。\n")
		sb.WriteString("- 若用户只是分享文章、想法、方案文本，或请你点评、总结、分析、提建议、挑毛病（即使正文里提到“并行 / 协同 / 分工 / 多模型 / 多智能体 / 多阶段 / 审查”等词），一律由你单模型直接回复，严禁误判为多代理指令。\n")
		sb.WriteString("工具选型指南（仅在满足上述明确触发条件时使用）：\n")
		sb.WriteString("1. 用户明确要求同时开启 2 个及以上指定模型（如 GPT-6.2-Sol + Hydrogen）：直接一次性调用 delegate_subagents（毫秒级真并发）；单个指定模型子代理用 delegate_subagent。耗时较长或用户说后台跑时设 wait=false，主会话立刻释放，全部完成后系统会自动聚合唤醒你汇总。\n")
		sb.WriteString("2. 用户明确要求多模型「对比辩论 / 互相挑刺 / 盲审 / 交叉审查 / 第二意见」：直接调用 run_debate（引擎自动盲审第 1 轮 → 匿名交叉挑刺第 2 轮 → 收敛结论）。\n")
		sb.WriteString("3. 用户明确要求多阶段跨模型流水线（调研 → 隔离 Worktree 实施 → 跨模型同 Worktree 审查）：直接调用 run_dag（支持 {{node.output}} 注入与 workspace_from 共享 Worktree 审查）。\n")
		sb.WriteString("4. 已有子代理追问/中途纠偏用 send_to_subagent（queue/steer/interrupt）；查编码改动用 inspect_subagent_diff；共享线索/防改冲突用 blackboard_* 与 claim_file；可配合 list_profiles / save_profile 与 auto_fallback=true 避开额度耗尽模型。\n")
		sb.WriteString("严格禁止：用户未明确要求多代理时，严禁擅自调用任何编排工具或内置 invoke_subagent；确实需要跨模型调用时，不要用内置 invoke_subagent 替代，不要声称无法指定模型，不要让用户输入 /swarm 或 /teamwork。")
		parts = append(parts, sb.String())
	}
	if e.isPluginEnabled(plugins, "pl_mcp_gh") {
		parts = append(parts, "GitHub 连接器已启用：可在工作区调用 gh / git 工具处理分支、PR 与 Issue。")
	}
	if e.isPluginEnabled(plugins, "pl_rag") && workdir != "" {
		readmePath := filepath.Join(workdir, "README.md")
		if st, sErr := os.Lstat(readmePath); sErr == nil && st.Mode().IsRegular() && st.Size() > 0 && st.Size() <= 256*1024 {
			if f, oErr := os.Open(readmePath); oErr == nil {
				raw, rErr := io.ReadAll(io.LimitReader(f, 256*1024))
				_ = f.Close()
				if rErr == nil && len(raw) > 0 {
					txt, _ := truncateUTF8Bytes(string(raw), 1500)
					parts = append(parts, "[工作区 README 摘要]\n"+txt)
				}
			}
		}
	}
	if e.isPluginEnabled(plugins, "pl_memory") {
		parts = append(parts, "长期记忆上下文同步已启用。")
	}
	parts = append(parts, "若需直接向用户发送图片、视频、PDF、压缩包或代码/数据文件（电脑端与手机端均可直接预览与下载保存），请调用 `send_attachment` 工具（传入工作区或附件目录路径）；如需直接生成图片发给用户，可调用 `generate_image`。")
	return strings.Join(parts, "\n")
}

func normalizeAttachmentsForStore(uploadsDir string, atts []proto.Attachment) []proto.Attachment {
	if len(atts) == 0 {
		return nil
	}
	out := make([]proto.Attachment, 0, len(atts))
	for _, a := range atts {
		var remotePath string
		if a.RemotePath != nil && strings.TrimSpace(*a.RemotePath) != "" {
			remotePath = strings.TrimSpace(*a.RemotePath)
		}
		uri := ""
		if a.URIString != nil {
			uri = strings.TrimSpace(*a.URIString)
		}
		if remotePath == "" {
			for _, cand := range []string{uri} {
				if strings.HasPrefix(cand, "/v1/attachments/") {
					remotePath = "/v1/attachments/" + filepath.Base(cand)
					break
				}
				if strings.Contains(cand, "/.milo/uploads/") || strings.Contains(cand, "/uploads/") {
					base := filepath.Base(cand)
					if base != "" && base != "." && base != ".." {
						remotePath = "/v1/attachments/" + base
						break
					}
				}
			}
		}
		lp := providers.ResolveAttachmentLocalPath(a, uploadsDir)
		if lp != "" {
			if remotePath == "" && uploadsDir != "" {
				if cleanDir := filepath.Clean(uploadsDir); strings.HasPrefix(filepath.Clean(lp), cleanDir+string(filepath.Separator)) {
					remotePath = "/v1/attachments/" + filepath.Base(lp)
				}
			}
			if st, err := os.Stat(lp); err == nil && !st.IsDir() {
				if a.SizeBytes <= 0 {
					a.SizeBytes = st.Size()
				}
				if a.MimeType == nil || strings.TrimSpace(*a.MimeType) == "" {
					mt := providers.DetectFileMimeType(lp, a.Name)
					a.MimeType = &mt
				}
			}
		}
		if remotePath != "" {
			rpCopy := remotePath
			a.RemotePath = &rpCopy
			if uri == "" || strings.HasPrefix(uri, "content://") || strings.HasPrefix(uri, "/data/") {
				uriCopy := remotePath
				a.URIString = &uriCopy
			}
		}
		out = append(out, a)
	}
	return out
}

func buildTurnHistoryMessages(msgs []proto.ChatMessage) []proto.TurnMessage {
	var out []proto.TurnMessage
	for _, m := range msgs {
		if strings.TrimSpace(m.Text) == "" && len(m.Attachments) == 0 {
			continue
		}
		role := "assistant"
		if m.IsUser {
			role = "user"
		}
		out = append(out, proto.TurnMessage{
			Role:        role,
			Text:        m.Text,
			Attachments: m.Attachments,
		})
	}
	return out
}

func buildBotTurnHistoryMessages(msgs []proto.BotChatBubble) []proto.TurnMessage {
	return buildBotTurnHistoryMessagesInConv(proto.BotConversation{}, msgs, nil)
}

// ---------- Chat Session Execution ----------

type ChatSendParams struct {
	// Only the edit/regenerate RPCs may replace history. Truncate and append in one store mutation.
	ReplaceFromID   string `json:"-"`
	RequireExisting bool   `json:"-"`

	SessionID            string             `json:"sessionId"`
	Session              *proto.ChatSession `json:"session,omitempty"`
	Text                 string             `json:"text"`
	UserMessageID        string             `json:"userMessageId,omitempty"`
	AssistantMsgID       string             `json:"assistantMessageId,omitempty"`
	Attachments          []proto.Attachment `json:"attachments,omitempty"`
	OverrideProviderName string             `json:"overrideProviderName,omitempty"`
	OverrideModelName    string             `json:"overrideModelName,omitempty"`
	IsolationMode        string             `json:"isolationMode,omitempty"`
	ForceMultiAgent      bool               `json:"forceMultiAgent,omitempty"`
	SuppressMultiAgent   bool               `json:"-"`
	Behavior             string             `json:"behavior,omitempty"` // auto | queue | steer | interrupt
	Mode                 string             `json:"mode,omitempty"`     // legacy alias for behavior
	WorktreeStrategy     string             `json:"worktreeStrategy,omitempty"`
	TargetBranch         string             `json:"targetBranch,omitempty"`
}

func shouldInvokeLegacyMultiAgent(sess proto.ChatSession, p ChatSendParams, effectiveText string) bool {
	if sess.ParentSessionID != nil {
		return false
	}
	if p.SuppressMultiAgent || strings.HasPrefix(effectiveText, "🔔 ") {
		return false
	}
	if p.Session != nil {
		return p.Session.MultiAgentMode
	}
	return sess.MultiAgentMode || p.ForceMultiAgent
}

func resolveChatMidTurnBehavior(wasRunning bool, behavior, mode, settingMode string) string {
	raw := strings.ToLower(strings.TrimSpace(behavior))
	if raw == "" {
		raw = strings.ToLower(strings.TrimSpace(mode))
	}
	if !wasRunning {
		if raw == "steer" {
			return "steer"
		}
		return "interrupt"
	}
	switch raw {
	case "steer":
		return "steer"
	case "interrupt":
		return "interrupt"
	case "queue":
		return "queue"
	case "", "auto", "send":
		if strings.EqualFold(strings.TrimSpace(settingMode), "STEER") {
			return "steer"
		}
		return "queue"
	default:
		return "queue"
	}
}

func (e *Engine) SendChat(ctx context.Context, p ChatSendParams) (proto.ChatSession, string) {
	sid := p.SessionID
	if sid == "" && p.Session != nil {
		sid = p.Session.ID
	}
	if sid == "" {
		sid = e.store.NextID("sess")
	}
	uID := p.UserMessageID
	if uID == "" {
		uID = e.store.NextID("msg_u")
	}
	aID := p.AssistantMsgID
	if aID == "" {
		aID = e.store.NextID("msg_a")
	}
	trimmed := strings.TrimSpace(p.Text)
	effectiveText := trimmed
	normAtts := normalizeAttachmentsForStore(e.store.UploadsDir(), p.Attachments)

	var updatedSess proto.ChatSession
	var projPath string
	var execSettings proto.ExecutionSettings
	var isMultiAgent bool
	var queuedOnly bool
	var wasRunning bool

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		execSettings = d.Settings
		idx := -1
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid {
				idx = i
				break
			}
		}
		if idx < 0 && (p.RequireExisting || p.ReplaceFromID != "" || (p.Session != nil && (p.Session.IsLocked || p.Session.IsArchived))) {
			return proto.DeltaPatch{}
		}
		if idx < 0 {
			if p.Session != nil {
				d.Sessions = append([]proto.ChatSession{*p.Session}, d.Sessions...)
			} else {
				defProv, defModel := pickDefaultEngine(d.ProviderSubscriptions, d.ModelCatalog)
				d.Sessions = append([]proto.ChatSession{{
					ID:              sid,
					Title:           "新对话",
					GroupLabel:      "今天",
					ModelName:       defModel,
					UpdatedAt:       "刚刚",
					UpdatedAtMs:     time.Now().UnixMilli(),
					ProviderName:    defProv,
					ReasoningEffort: "HIGH",
					Permission:      "AUTO_EDIT",
					SubagentStatus:  "COMPLETED",
				}}, d.Sessions...)
			}
			idx = 0
		}

		sess := d.Sessions[idx]
		if sess.IsLocked || sess.IsArchived {
			return proto.DeltaPatch{}
		}
		if p.ReplaceFromID != "" {
			index := -1
			for j, m := range sess.Messages {
				if m.ID == p.ReplaceFromID {
					index = j
					break
				}
			}
			if index < 0 || (trimmed == "" && len(normAtts) == 0) {
				return proto.DeltaPatch{}
			}
			if !sess.Messages[index].IsUser {
				if index == 0 || !sess.Messages[index-1].IsUser || sess.Messages[index-1].ID != uID {
					return proto.DeltaPatch{}
				}
			}
			sess.Messages = sess.Messages[:index:index]
			sess.ProviderSessionID = ""
		}
		wasRunning = sess.IsRunning
		behavior := resolveChatMidTurnBehavior(wasRunning, p.Behavior, p.Mode, d.Settings.MidTurnSendMode)
		if wasRunning && behavior == "queue" {
			queuedOnly = true
			qText := strings.TrimSpace(strings.TrimPrefix(trimmed, "[引导当前方向]"))
			if qText == "" {
				qText = trimmed
			}
			updatedQueued := false
			for qi := range sess.QueuedPrompts {
				if sess.QueuedPrompts[qi].BubbleID != nil && *sess.QueuedPrompts[qi].BubbleID == uID {
					sess.QueuedPrompts[qi].Text = qText
					if len(normAtts) > 0 {
						sess.QueuedPrompts[qi].Attachments = normAtts
					}
					updatedQueued = true
					break
				}
			}
			if !updatedQueued {
				qb := proto.BotQueuedPrompt{
					ID:          e.store.NextID("sqp"),
					Text:        qText,
					CreatedAt:   "刚刚",
					BubbleID:    &uID,
					Attachments: normAtts,
				}
				sess.QueuedPrompts = append(sess.QueuedPrompts, qb)
			}
			sess.DraftText = ""
			sess.StagedAttachments = nil
			sess.MessageSeq++
			d.Sessions[idx] = sess
			updatedSess = sess
			return proto.DeltaPatch{Session: &sess}
		}

		if behavior == "steer" && effectiveText != "" && !strings.HasPrefix(effectiveText, "[引导当前方向]") {
			effectiveText = "[引导当前方向] " + effectiveText
		}
		if wasRunning && behavior == "steer" && len(sess.Messages) > 0 {
			lastIdx := len(sess.Messages) - 1
			if !sess.Messages[lastIdx].IsUser {
				if strings.TrimSpace(sess.Messages[lastIdx].Text) == "" {
					sess.Messages[lastIdx].Text = "_（已根据新引导切换执行方向）_"
				} else {
					sess.Messages[lastIdx].Text += "\n\n_（已接收实时引导，切换推进方向）_"
				}
			}
		}

		if p.Session != nil && strings.TrimSpace(p.Session.ProviderName) != "" &&
			!strings.EqualFold(strings.TrimSpace(p.Session.ProviderName), strings.TrimSpace(sess.ProviderName)) {
			sess.ProviderName = p.Session.ProviderName
			sess.ProviderSessionID = ""
		}
		if strings.TrimSpace(p.OverrideProviderName) != "" &&
			!strings.EqualFold(strings.TrimSpace(p.OverrideProviderName), strings.TrimSpace(sess.ProviderName)) {
			sess.ProviderName = strings.TrimSpace(p.OverrideProviderName)
			sess.ProviderSessionID = ""
		}
		if p.OverrideModelName != "" {
			sess.ModelName = p.OverrideModelName
		}
		if p.Session != nil {
			sess.MultiAgentMode = p.Session.MultiAgentMode
		}
		if p.WorktreeStrategy != "" {
			sess.WorktreeStrategy = p.WorktreeStrategy
		}
		for mi := len(sess.Messages) - 1; mi >= 0; mi-- {
			m := sess.Messages[mi]
			if !m.IsUser && m.ProviderName != nil && strings.TrimSpace(*m.ProviderName) != "" {
				if !strings.EqualFold(strings.TrimSpace(*m.ProviderName), strings.TrimSpace(sess.ProviderName)) {
					sess.ProviderSessionID = ""
				}
				break
			}
		}
		hasUser := false
		for mi := range sess.Messages {
			if sess.Messages[mi].ID == uID {
				hasUser = true
				if len(normAtts) > 0 {
					sess.Messages[mi].Attachments = normAtts
				}
				break
			}
		}
		if !hasUser {
			if len(sess.Messages) == 0 && !sess.HasCustomTitle {
				rawTitle := effectiveText
				if rawTitle == "" && len(normAtts) > 0 {
					rawTitle = normAtts[0].Name
				}
				if rawTitle != "" {
					r := []rune(rawTitle)
					if len(r) > 18 {
						sess.Title = string(r[:18]) + "…"
					} else {
						sess.Title = rawTitle
					}
				}
			}
			sess.Messages = append(sess.Messages, proto.ChatMessage{
				ID:          uID,
				IsUser:      true,
				Text:        effectiveText,
				Timestamp:   "刚刚",
				Attachments: normAtts,
			})
		} else if !sess.HasCustomTitle && (sess.Title == "" || sess.Title == "新对话") && len(normAtts) > 0 && effectiveText == "" {
			r := []rune(normAtts[0].Name)
			if len(r) > 18 {
				sess.Title = string(r[:18]) + "…"
			} else {
				sess.Title = normAtts[0].Name
			}
		}

		hasAsst := false
		manualEff := sessionUsesManualEffort(d.ModelCatalog, sess.ProviderName, sess.ModelName, sess.ReasoningEffort)
		effCopy := LocalizedEffortLabel(sess.ReasoningEffort, sess.ProviderName)
		var effPtr *string
		if manualEff {
			effPtr = &effCopy
		}
		for mi := range sess.Messages {
			if sess.Messages[mi].ID == aID {
				hasAsst = true
				provCopy := sess.ProviderName
				modCopy := sess.ModelName
				tag := formatSessionModelTag(provCopy, modCopy, effCopy, manualEff)
				sess.Messages[mi].ProviderName = &provCopy
				sess.Messages[mi].ModelName = &modCopy
				sess.Messages[mi].EffortLabel = effPtr
				sess.Messages[mi].ModelTag = &tag
				break
			}
		}
		if !hasAsst {
			tag := formatSessionModelTag(sess.ProviderName, sess.ModelName, effCopy, manualEff)
			provCopy := sess.ProviderName
			modCopy := sess.ModelName
			sess.Messages = append(sess.Messages, proto.ChatMessage{
				ID:           aID,
				IsUser:       false,
				Text:         "",
				Timestamp:    "刚刚",
				ModelTag:     &tag,
				ProviderName: &provCopy,
				ModelName:    &modCopy,
				EffortLabel:  effPtr,
			})
		}

		activeMsgCopy := aID
		sess.IsRunning = true
		sess.ActiveMessageID = &activeMsgCopy
		sess.UpdatedAt = "进行中"
		sess.UpdatedAtMs = time.Now().UnixMilli()
		sess.DraftText = ""
		sess.StagedAttachments = nil
		sess.MessageSeq++
		if sess.ParentSessionID == nil && idx > 0 {
			copy(d.Sessions[1:idx+1], d.Sessions[0:idx])
			d.Sessions[0] = sess
		} else {
			d.Sessions[idx] = sess
		}
		updatedSess = sess

		if sess.ProjectID != nil {
			for _, pr := range d.Projects {
				if pr.ID == *sess.ProjectID {
					projPath = pr.WorkspacePath
					break
				}
			}
		}
		// Only invoke legacy 3-way multi-agent swarm when explicitly enabled on the session.
		// When a client passes a session payload (Android/macOS/Linux), trust the session's
		// explicit multiAgentMode toggle rather than legacy keyword-regex forceMultiAgent flags.
		isMultiAgent = shouldInvokeLegacyMultiAgent(sess, p, effectiveText)
		return proto.DeltaPatch{Session: &sess}
	})

	if updatedSess.ID == "" || queuedOnly {
		return updatedSess, ""
	}

	runID := e.store.NextID("crun")
	runCtx, cancel := context.WithCancel(context.Background())
	e.mu.Lock()
	if prev, ok := e.sessionCancels[sid]; ok {
		prev()
	}
	e.sessionCancels[sid] = cancel
	e.activeChatRuns[sid] = runID
	e.mu.Unlock()

	if isMultiAgent {
		go e.executeMultiAgentChat(runCtx, cancel, runID, sid, aID, effectiveText, updatedSess, projPath, p.IsolationMode, execSettings, normAtts)
	} else {
		go e.executeSingleChat(runCtx, cancel, runID, sid, aID, effectiveText, updatedSess, projPath, p.IsolationMode, p.TargetBranch, execSettings, normAtts)
	}
	return updatedSess, aID
}

func (e *Engine) RemoveChatQueuedPrompt(sid, promptID string) bool {
	removed := false
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid && !d.Sessions[i].IsLocked && !d.Sessions[i].IsArchived {
				qps := d.Sessions[i].QueuedPrompts
				filtered := qps[:0]
				for _, q := range qps {
					if q.ID == promptID {
						removed = true
						continue
					}
					filtered = append(filtered, q)
				}
				if removed {
					d.Sessions[i].QueuedPrompts = filtered
					d.Sessions[i].MessageSeq++
					cp := d.Sessions[i]
					return proto.DeltaPatch{Session: &cp}
				}
				break
			}
		}
		return proto.DeltaPatch{}
	})
	return removed
}

func (e *Engine) PromoteChatQueueToSteer(ctx context.Context, sid, promptID string) (proto.ChatSession, string, bool) {
	var target *proto.BotQueuedPrompt
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid && !d.Sessions[i].IsLocked && !d.Sessions[i].IsArchived {
				qps := d.Sessions[i].QueuedPrompts
				filtered := make([]proto.BotQueuedPrompt, 0, len(qps))
				for _, q := range qps {
					if q.ID == promptID && target == nil {
						cp := q
						target = &cp
						continue
					}
					filtered = append(filtered, q)
				}
				if target != nil {
					d.Sessions[i].QueuedPrompts = filtered
					d.Sessions[i].MessageSeq++
					cp := d.Sessions[i]
					return proto.DeltaPatch{Session: &cp}
				}
				break
			}
		}
		return proto.DeltaPatch{}
	})
	if target == nil {
		return proto.ChatSession{}, "", false
	}
	sess, asstID := e.SendChat(ctx, ChatSendParams{
		RequireExisting: true,
		SessionID:       sid,
		Text:            target.Text,
		Attachments:     target.Attachments,
		Behavior:        "steer",
	})
	return sess, asstID, sess.ID != ""
}

func (e *Engine) DrainNextChatQueuedPrompt(sid string) bool {
	var next *proto.BotQueuedPrompt
	var found bool
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid && !d.Sessions[i].IsLocked && !d.Sessions[i].IsArchived && !d.Sessions[i].IsRunning && len(d.Sessions[i].QueuedPrompts) > 0 {
				q := d.Sessions[i].QueuedPrompts[0]
				next = &q
				d.Sessions[i].QueuedPrompts = d.Sessions[i].QueuedPrompts[1:]
				d.Sessions[i].MessageSeq++
				cp := d.Sessions[i]
				found = true
				return proto.DeltaPatch{Session: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
	if !found || next == nil {
		return false
	}
	sent, _ := e.SendChat(context.Background(), ChatSendParams{
		RequireExisting: true,
		SessionID:       sid,
		Text:            next.Text,
		Attachments:     next.Attachments,
		Behavior:        "interrupt",
	})
	return sent.ID != ""
}

func (e *Engine) CompactChat(ctx context.Context, sid string) (int, string) {
	var target proto.ChatSession
	found := false
	e.store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == sid {
				target = store.CloneSession(s)
				found = true
				break
			}
		}
	})
	if !found || len(target.Messages) <= 2 || target.IsLocked || target.IsRunning {
		return 0, ""
	}
	cutoff := len(target.Messages) - 2
	older := target.Messages[:cutoff]
	cutoffMsgID := older[len(older)-1].ID

	var oldChars int
	var transcript strings.Builder
	for _, m := range older {
		oldChars += len(m.Text)
		role := "User"
		if !m.IsUser {
			role = "Assistant"
		}
		t := truncateUTF8WithSuffix(m.Text, 1200, "…")
		fmt.Fprintf(&transcript, "%s: %s\n", role, t)
	}

	res := providers.RunTurn(ctx, providers.TurnRequest{
		Provider:     target.ProviderName,
		Model:        target.ModelName,
		Permission:   "READ_ONLY",
		SystemPrompt: "请将以下历史对话压缩为精炼的结构化交接摘要（保留所有文件路径、关键决策、代码结论与待办约束，控制在 250 字以内）。",
		Prompt:       transcript.String(),
		QuickDirect:  true,
	}, providers.StreamCallbacks{})

	summaryBody := strings.TrimSpace(res.FullText)
	if summaryBody == "" {
		summaryBody = "已自动归并前 " + strconv.Itoa(len(older)) + " 条历史消息：\n" + truncateOneLine(transcript.String(), 280)
	}
	summaryText := fmt.Sprintf("### 上下文压缩摘要（已归并 %d 条早期消息）\n\n%s", len(older), summaryBody)
	savedTokens := (oldChars - len(summaryText)) / 3
	if savedTokens < 120 {
		savedTokens = len(older) * 180
	}

	applied := false
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid {
				if d.Sessions[i].IsRunning || d.Sessions[i].IsLocked || d.Sessions[i].MessageSeq != target.MessageSeq {
					return proto.DeltaPatch{}
				}
				// Re-locate cutoffMsgID in live messages so any messages added concurrently during
				// the summary LLM call are preserved instead of overwritten.
				cutIdx := -1
				for mi := range d.Sessions[i].Messages {
					if d.Sessions[i].Messages[mi].ID == cutoffMsgID {
						cutIdx = mi
						break
					}
				}
				if cutIdx < 0 {
					return proto.DeltaPatch{}
				}
				liveKept := append([]proto.ChatMessage(nil), d.Sessions[i].Messages[cutIdx+1:]...)
				summaryMsg := proto.ChatMessage{
					ID:        e.store.NextID("msg_compact"),
					IsUser:    false,
					Text:      summaryText,
					Timestamp: "刚刚",
				}
				d.Sessions[i].Messages = append([]proto.ChatMessage{summaryMsg}, liveKept...)
				d.Sessions[i].ProviderSessionID = ""
				d.Sessions[i].CompactedTokensSaved += savedTokens
				d.Sessions[i].UpdatedAt = "刚刚"
				d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
				d.Sessions[i].MessageSeq++
				applied = true
				cp := d.Sessions[i]
				return proto.DeltaPatch{Session: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
	if !applied {
		return 0, ""
	}
	return savedTokens, summaryText
}

func (e *Engine) StopChat(sessionID string) bool {
	e.cancelBarriersForParent(sessionID)
	e.cancelAsyncParentRuns(sessionID)
	e.releaseFileClaimsForSubagent(sessionID)
	e.mu.Lock()
	cancel, ok := e.sessionCancels[sessionID]
	delete(e.sessionCancels, sessionID)
	delete(e.activeChatRuns, sessionID)
	e.mu.Unlock()
	if cancel != nil {
		cancel()
	}

	changed := false
	var childIDsToCancel []string
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		var outSess *proto.ChatSession
		var stoppedChildren []proto.ChatSession
		for i := range d.Sessions {
			if d.Sessions[i].ID == sessionID {
				hadPendingApproval := false
				for mi := range d.Sessions[i].Messages {
					d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(d.Sessions[i].Messages[mi].ProcessSteps, true)
					if d.Sessions[i].Messages[mi].ApprovalCard != nil && d.Sessions[i].Messages[mi].ApprovalCard.Decision == "PENDING" {
						cpCard := *d.Sessions[i].Messages[mi].ApprovalCard
						cpCard.Decision = "REJECTED"
						d.Sessions[i].Messages[mi].ApprovalCard = &cpCard
						hadPendingApproval = true
					}
				}
				if d.Sessions[i].IsRunning || hadPendingApproval {
					d.Sessions[i].MessageSeq++
				}
				d.Sessions[i].IsRunning = false
				d.Sessions[i].ActiveMessageID = nil
				d.Sessions[i].UpdatedAt = "刚刚"
				d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
				if d.Sessions[i].ParentSessionID != nil && d.Sessions[i].SubagentStatus == "RUNNING" {
					d.Sessions[i].SubagentStatus = "COMPLETED"
					lbl := "已停止"
					d.Sessions[i].DurationLabel = &lbl
				}
				copyS := d.Sessions[i]
				outSess = &copyS
				changed = true
			} else if d.Sessions[i].ParentSessionID != nil && *d.Sessions[i].ParentSessionID == sessionID && d.Sessions[i].IsRunning && !d.Sessions[i].IsLocked {
				d.Sessions[i].MessageSeq++
				d.Sessions[i].IsRunning = false
				d.Sessions[i].ActiveMessageID = nil
				d.Sessions[i].UpdatedAt = "刚刚"
				d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
				for mi := range d.Sessions[i].Messages {
					d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(d.Sessions[i].Messages[mi].ProcessSteps, true)
					if d.Sessions[i].Messages[mi].ApprovalCard != nil && d.Sessions[i].Messages[mi].ApprovalCard.Decision == "PENDING" {
						cpCard := *d.Sessions[i].Messages[mi].ApprovalCard
						cpCard.Decision = "REJECTED"
						d.Sessions[i].Messages[mi].ApprovalCard = &cpCard
					}
				}
				d.Sessions[i].SubagentStatus = "COMPLETED"
				lbl := "已停止"
				d.Sessions[i].DurationLabel = &lbl
				childIDsToCancel = append(childIDsToCancel, d.Sessions[i].ID)
				stoppedChildren = append(stoppedChildren, d.Sessions[i])
				changed = true
			}
		}
		if outSess == nil && len(stoppedChildren) == 0 {
			return proto.DeltaPatch{}
		}
		return proto.DeltaPatch{Session: outSess, Sessions: stoppedChildren}
	})
	if len(childIDsToCancel) > 0 {
		var childCancels []context.CancelFunc
		e.mu.Lock()
		for _, cid := range childIDsToCancel {
			if cfn, ok2 := e.sessionCancels[cid]; ok2 {
				childCancels = append(childCancels, cfn)
				delete(e.sessionCancels, cid)
				delete(e.activeChatRuns, cid)
			}
		}
		e.mu.Unlock()
		for _, cfn := range childCancels {
			cfn()
		}
	}
	return ok || changed
}

func sanitizeStandaloneSessionDirName(id string) string {
	var sb strings.Builder
	for _, r := range strings.TrimSpace(id) {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			sb.WriteRune(r)
		} else {
			sb.WriteByte('_')
		}
		if sb.Len() >= 96 {
			break
		}
	}
	safe := strings.Trim(sb.String(), "._-")
	if safe == "" {
		return "default"
	}
	return safe
}

func (e *Engine) standaloneWorkspacesRoot() string {
	if e == nil || e.store == nil || strings.TrimSpace(e.store.DataDir()) == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "standalone_workspaces")
}

func (e *Engine) standaloneSessionWorkdir(sess proto.ChatSession, fallbackRoot string) string {
	baseDir := e.standaloneWorkspacesRoot()
	if baseDir == "" {
		return gitops.EnsureDirectoryExists(fallbackRoot)
	}
	rootID := strings.TrimSpace(sess.ID)
	if sess.ParentSessionID != nil && strings.TrimSpace(*sess.ParentSessionID) != "" {
		rootID = strings.TrimSpace(*sess.ParentSessionID)
	}
	dir := filepath.Join(baseDir, sanitizeStandaloneSessionDirName(rootID))
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return gitops.EnsureDirectoryExists(fallbackRoot)
	}
	return dir
}

// CleanupStandaloneWorkspace removes an unbound session's temporary workspace directory on deletion.
func (e *Engine) CleanupStandaloneWorkspace(sessionID string) {
	safeName := sanitizeStandaloneSessionDirName(sessionID)
	if safeName == "" || safeName == "default" {
		return
	}
	if baseDir := e.standaloneWorkspacesRoot(); baseDir != "" {
		_ = os.RemoveAll(filepath.Join(baseDir, safeName))
	}
}

func (e *Engine) resolveSessionWorkdir(ctx context.Context, sess proto.ChatSession, projPath, isoOverride, targetBranch string, settings proto.ExecutionSettings) (workdir string, wtBranch string) {
	if projPath == "" {
		return e.standaloneSessionWorkdir(sess, settings.DefaultProjectsRootPath), ""
	}
	iso := isoOverride
	if iso == "" {
		iso = settings.DefaultWorkspaceIsolation
	}
	// Reuse only a linked checkout of the current project, even for legacy session bindings.
	if iso == "WORKTREE" && strings.TrimSpace(sess.WorktreePath) != "" {
		wt := gitops.ExpandHome(sess.WorktreePath)
		if gitops.IsProjectWorktree(projPath, wt) {
			br := strings.TrimSpace(sess.WorktreeBranch)
			if br == "" {
				br = gitops.CurrentBranch(wt)
			}
			return wt, br
		}
	}
	// Fast path: existing project repo in shared-root mode avoids EnsureProjectRepo subprocesses.
	expandedProj := gitops.ExpandHome(projPath)
	if iso != "WORKTREE" && expandedProj != "" {
		if st, err := os.Stat(expandedProj); err == nil && st.IsDir() && gitops.IsGitRepo(expandedProj) {
			return expandedProj, ""
		}
	}
	resolvedRepo, _, _ := gitops.EnsureProjectRepo(ctx, projPath, settings.AutoInitGitOnCreate)
	if iso == "WORKTREE" && gitops.IsGitRepo(resolvedRepo) {
		wt, br, err := gitops.EnsureSessionWorktreeWithStrategy(
			ctx,
			resolvedRepo,
			filepath.Base(resolvedRepo),
			sess.ID,
			settings.WorktreeLocationMode,
			settings.DefaultBranchPrefix,
			sess.WorktreeStrategy,
			targetBranch,
			settings.AutoPullBeforeWorktree,
		)
		if err == nil && wt != "" {
			return wt, br
		}
	}
	// Only return a non-empty wtBranch when a dedicated git worktree was actually created,
	// so sess.WorktreePath NEVER records the main project root directory.
	return resolvedRepo, ""
}

// Late callbacks must not rebind a stopped, moved or superseded session.
func currentChatTurn(chat *proto.ChatSession, sid, assistantID string) bool {
	return chat.ID == sid && chat.IsRunning && chat.ActiveMessageID != nil && *chat.ActiveMessageID == assistantID
}

func (e *Engine) isActiveChatRun(sid, runID string) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.activeChatRuns[sid] == runID
}

func (e *Engine) executeSingleChat(
	ctx context.Context,
	cancel context.CancelFunc,
	runID, sid, aID, prompt string,
	sess proto.ChatSession,
	projPath, isoOverride, targetBranch string,
	settings proto.ExecutionSettings,
	attachments []proto.Attachment,
) {
	defer func() {
		if r := recover(); r != nil {
			log.Printf("[orchestrator] PANIC recovered in executeSingleChat(sid=%s): %v\n%s", sid, r, string(debug.Stack()))
			e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
				for i := range d.Sessions {
					if d.Sessions[i].ID == sid {
						d.Sessions[i].IsRunning = false
						d.Sessions[i].ActiveMessageID = nil
						d.Sessions[i].UpdatedAt = "出错"
						for mi := range d.Sessions[i].Messages {
							if d.Sessions[i].Messages[mi].ID == aID {
								d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(d.Sessions[i].Messages[mi].ProcessSteps, true)
								if strings.TrimSpace(d.Sessions[i].Messages[mi].Text) == "" {
									d.Sessions[i].Messages[mi].Text = fmt.Sprintf("_（执行异常已自动恢复：%v）_", r)
								}
							}
						}
						cp := d.Sessions[i]
						return proto.DeltaPatch{Session: &cp}
					}
				}
				return proto.DeltaPatch{}
			})
		}
		cancel()
		e.mu.Lock()
		if e.activeChatRuns[sid] == runID {
			delete(e.sessionCancels, sid)
			delete(e.activeChatRuns, sid)
		}
		e.mu.Unlock()
	}()

	workdir, wtBranch := e.resolveSessionWorkdir(ctx, sess, projPath, isoOverride, targetBranch, settings)
	if wtBranch != "" && sess.WorktreePath != workdir {
		e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Sessions {
				if ctx.Err() == nil && currentChatTurn(&d.Sessions[i], sid, aID) {
					d.Sessions[i].WorktreePath = workdir
					d.Sessions[i].WorktreeBranch = wtBranch
					cp := d.Sessions[i]
					return proto.DeltaPatch{Session: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
	}

	readOnly := sess.PlanMode || sess.Permission == "READ_ONLY"
	preTree, _ := gitops.CaptureTurnCheckpointWithMode(ctx, workdir, sid, readOnly)
	coal := newSessionDeltaCoalescer(e.store, sid, aID)
	thinkCoal := newSessionThinkingCoalescer(e.store, sid, aID)
	var activePlugins []proto.PluginItem
	var chatHistory []proto.TurnMessage
	e.store.Read(func(d *store.DiskState) {
		activePlugins = append([]proto.PluginItem(nil), d.Plugins...)
		for _, s := range d.Sessions {
			if s.ID == sid {
				chatHistory = buildTurnHistoryMessages(s.Messages)
				break
			}
		}
	})
	miloMCP := e.miloMCPConfigForSessionWithTurn(sess, aID, workdir)
	sysCtx := e.buildChatSystemPrompt(sess, workdir, activePlugins, miloMCP)

	var stepsMu sync.Mutex
	var steps []proto.BotProcessStep
	var attsMu sync.Mutex
	var turnAttachments []proto.Attachment
	recordAttachment := func(att proto.Attachment) {
		attsMu.Lock()
		turnAttachments = providers.DeduplicateAttachments(turnAttachments, att)
		attsMu.Unlock()
		emitSessionAttachment(e.store, sid, aID, att)
	}
	chatCustomTools := []providers.CustomToolSpec{
		{
			Name:        "generate_image",
			Description: "Generate a PNG artwork or diagram image and deliver it directly to the user in this chat.",
			Parameters: map[string]any{
				"type": "object",
				"properties": map[string]any{
					"prompt": map[string]any{"type": "string", "description": "Detailed visual prompt"},
					"style":  map[string]any{"type": "string", "description": "Optional visual style"},
					"ratio":  map[string]any{"type": "string", "description": "1:1 | 16:9 | 9:16"},
				},
				"required": []string{"prompt"},
			},
		},
	}
	subTracker := newNativeSubagentTracker(e, sid, runID, sess)
	res := providers.RunTurn(ctx, providers.TurnRequest{
		Provider:          sess.ProviderName,
		Model:             sess.ModelName,
		ReasoningEffort:   sess.ReasoningEffort,
		Permission:        sess.Permission,
		FastMode:          sess.FastMode,
		PlanMode:          sess.PlanMode,
		SystemPrompt:      sysCtx,
		Prompt:            prompt,
		Messages:          chatHistory,
		Workdir:           workdir,
		UploadsDir:        e.store.UploadsDir(),
		ProviderSessionID: sess.ProviderSessionID,
		Attachments:       attachments,
		MiloMCP:           miloMCP,
		CustomTools:       chatCustomTools,
		ExecuteCustomTool: func(tctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			if name != "generate_image" {
				return "", proto.BotProcessStep{}, false
			}
			t0 := time.Now()
			var args map[string]any
			_ = json.Unmarshal([]byte(rawArgs), &args)
			pStr, _ := args["prompt"].(string)
			styleStr, _ := args["style"].(string)
			ratioStr, _ := args["ratio"].(string)
			if strings.TrimSpace(styleStr) == "" {
				styleStr = "clean minimalist studio"
			}
			if strings.TrimSpace(ratioStr) == "" {
				ratioStr = "1:1"
			}
			resMap, att, err := e.GenerateAndAttachChatImage(tctx, sid, aID, pStr, styleStr, ratioStr)
			if err != nil {
				st := proto.BotProcessStep{
					Title:         "生成配图",
					Command:       truncateOneLine(pStr, 80),
					DurationLabel: fmt.Sprintf("%dms", time.Since(t0).Milliseconds()),
					OutputLog:     err.Error(),
					IsWarning:     true,
				}
				return "Error: " + err.Error(), st, true
			}
			if att.ID != "" {
				attsMu.Lock()
				turnAttachments = providers.DeduplicateAttachments(turnAttachments, att)
				attsMu.Unlock()
			}
			b, _ := json.MarshalIndent(resMap, "", "  ")
			st := proto.BotProcessStep{
				Title:         "生成配图",
				Command:       truncateOneLine(pStr, 80),
				DurationLabel: fmt.Sprintf("%dms", time.Since(t0).Milliseconds()),
				OutputLog:     fmt.Sprintf("已生成并发送图片：%s", att.Name),
			}
			return string(b), st, true
		},
	}, providers.StreamCallbacks{
		OnModelConnected: func() {
			if e.isActiveChatRun(sid, runID) {
				emitSessionModelConnected(e.store, sid, aID)
			}
		},
		OnTextDelta: func(delta string) {
			coal.Append(delta)
		},
		OnThinkingDelta: func(delta string) {
			thinkCoal.Append(delta)
		},
		OnProcessStep: func(st proto.BotProcessStep) {
			coal.Flush()
			stepsMu.Lock()
			steps = providers.UpsertProcessStep(steps, st)
			stepsMu.Unlock()
			emitSessionProcessStep(e.store, sid, aID, st)
		},
		OnAttachment: recordAttachment,
		OnSessionBound: func(psid string) {
			e.store.UpdateNoEmit(func(d *store.DiskState) {
				for i := range d.Sessions {
					if ctx.Err() == nil && currentChatTurn(&d.Sessions[i], sid, aID) && d.Sessions[i].ProviderName == sess.ProviderName {
						d.Sessions[i].ProviderSessionID = psid
					}
				}
			})
		},
		OnSubagentEvent: func(ev providers.SubagentEvent) {
			subTracker.HandleEvent(ev)
		},
		OnPermissionRequest: func(pctx context.Context, r providers.PermissionRequest) bool {
			// Flush streamed text first so the card appears after what the model already said.
			thinkCoal.Flush()
			coal.Flush()
			return e.requestChatApproval(pctx, sid, aID, r)
		},
	})
	thinkCoal.CloseAndFlush()
	coal.CloseAndFlush()
	subTracker.Finalize(ctx.Err() != nil)

	if !e.isActiveChatRun(sid, runID) {
		return
	}

	finalText := res.FullText
	if res.Error != nil {
		if ctx.Err() != nil {
			if strings.TrimSpace(finalText) == "" {
				finalText = "_（已停止生成）_"
			}
		} else {
			finalText = formatTurnStreamFailure(finalText, res.Error, "执行失败：")
		}
	}
	finalText, mdAtts := providers.NormalizeMarkdownLocalMedia(finalText, workdir, e.store.UploadsDir())
	attsMu.Lock()
	finalAttachments := providers.DeduplicateAttachments(turnAttachments, res.Attachments...)
	finalAttachments = providers.DeduplicateAttachments(finalAttachments, mdAtts...)
	attsMu.Unlock()

	recordRunTokenUsage(e.store, res, sess.ProviderName, sess.ModelName, prompt, finalText, sess.FastMode)
	usedProv := res.ProviderUsed
	if usedProv == "" {
		usedProv = sess.ProviderName
	}
	e.schedulePostTurnUsageRefresh(usedProv)

	isRepo := gitops.IsGitRepo(workdir)
	var diffFiles []proto.ProjectDiffFile
	var addN, delN int
	if !readOnly && isRepo {
		diffFiles, addN, delN = gitops.ComputeDualDiffs(context.Background(), workdir, preTree)
	}

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		var outSess *proto.ChatSession
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid {
				if !d.Sessions[i].IsRunning {
					return proto.DeltaPatch{}
				}
				targetMsgIdx := -1
				for mi := range d.Sessions[i].Messages {
					if d.Sessions[i].Messages[mi].ID == aID {
						targetMsgIdx = mi
						break
					}
				}
				if targetMsgIdx < 0 {
					return proto.DeltaPatch{}
				}
				// Ensure a concurrent steer/restart hasn't appended a newer assistant turn.
				for mi := targetMsgIdx + 1; mi < len(d.Sessions[i].Messages); mi++ {
					if !d.Sessions[i].Messages[mi].IsUser {
						return proto.DeltaPatch{}
					}
				}
				d.Sessions[i].IsRunning = false
				d.Sessions[i].ActiveMessageID = nil
				d.Sessions[i].HasUnreadCompletion = true
				d.Sessions[i].UpdatedAt = "刚刚"
				d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
				if !readOnly {
					d.Sessions[i].DiffAdded = addN
					d.Sessions[i].DiffRemoved = delN
					if isRepo {
						d.Sessions[i].DiffFiles = diffFiles
					}
				}
				if d.Sessions[i].ProviderName == sess.ProviderName && res.ProviderSessionID != "" && (res.ProviderUsed == "" || res.ProviderUsed == sess.ProviderName) {
					d.Sessions[i].ProviderSessionID = res.ProviderSessionID
				} else if res.ProviderUsed != "" && res.ProviderUsed != sess.ProviderName {
					d.Sessions[i].ProviderSessionID = ""
				}
				if d.Sessions[i].ParentSessionID != nil {
					d.Sessions[i].SubagentStatus = "COMPLETED"
					dur := fmt.Sprintf("%.1fs", float64(res.DurationMs)/1000.0)
					d.Sessions[i].DurationLabel = &dur
				}
				for mi := range d.Sessions[i].Messages {
					if d.Sessions[i].Messages[mi].ID == aID {
						d.Sessions[i].Messages[mi].Text = finalText
						if strings.TrimSpace(res.ThinkingText) != "" {
							d.Sessions[i].Messages[mi].ThinkingText = res.ThinkingText
						}
						if len(steps) > 0 {
							mergedSteps := append([]proto.BotProcessStep(nil), d.Sessions[i].Messages[mi].ProcessSteps...)
							for _, st := range steps {
								mergedSteps = providers.UpsertProcessStep(mergedSteps, st)
							}
							d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(mergedSteps, ctx.Err() != nil)
						} else if len(d.Sessions[i].Messages[mi].ProcessSteps) > 0 {
							d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(d.Sessions[i].Messages[mi].ProcessSteps, ctx.Err() != nil)
						}
						if len(finalAttachments) > 0 {
							d.Sessions[i].Messages[mi].Attachments = providers.DeduplicateAttachments(d.Sessions[i].Messages[mi].Attachments, finalAttachments...)
						}
						effProv := res.ProviderUsed
						if effProv == "" {
							effProv = d.Sessions[i].ProviderName
						}
						effMod := res.ModelUsed
						if effMod == "" {
							effMod = d.Sessions[i].ModelName
						}
						manualEff := sessionUsesManualEffort(d.ModelCatalog, effProv, effMod, d.Sessions[i].ReasoningEffort)
						effLbl := LocalizedEffortLabel(d.Sessions[i].ReasoningEffort, effProv)
						d.Sessions[i].Messages[mi].ProviderName = &effProv
						d.Sessions[i].Messages[mi].ModelName = &effMod
						if manualEff {
							d.Sessions[i].Messages[mi].EffortLabel = &effLbl
						} else {
							d.Sessions[i].Messages[mi].EffortLabel = nil
						}
						tag := formatSessionModelTag(effProv, effMod, effLbl, manualEff)
						d.Sessions[i].Messages[mi].ModelTag = &tag
					}
				}
				store.SanitizeSessionReplayDuplicates(&d.Sessions[i])
				d.Sessions[i].MessageSeq++
				cp := d.Sessions[i]
				outSess = &cp
				break
			}
		}
		var outProj *proto.Project
		if !readOnly && sess.ProjectID != nil && isRepo {
			for pi := range d.Projects {
				if d.Projects[pi].ID == *sess.ProjectID {
					d.Projects[pi].DiffFiles = diffFiles
					prCp := d.Projects[pi]
					outProj = &prCp
					break
				}
			}
		}
		return proto.DeltaPatch{Session: outSess, Project: outProj}
	})

	notifySess := sess
	var notifyProjectID string
	if sess.ProjectID != nil {
		notifyProjectID = *sess.ProjectID
	}
	notifyTitle := strings.TrimSpace(notifySess.Title)
	e.store.Read(func(d *store.DiskState) {
		for _, latest := range d.Sessions {
			if latest.ID == sid {
				if strings.TrimSpace(latest.Title) != "" {
					notifyTitle = strings.TrimSpace(latest.Title)
				}
				if latest.ProjectID != nil {
					notifyProjectID = *latest.ProjectID
				}
				break
			}
		}
	})
	notifyBody := proto.FormatNotificationText(finalText, 90)
	if notifyBody == "" && len(finalAttachments) > 0 {
		notifyBody = i18n.T(e.store.AppLanguage(), "[附件]", "[Attachment]")
	}
	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:             "task_complete",
			Title:            proto.StripMarkdownForNotification(notifyTitle),
			Body:             notifyBody,
			TargetID:         sid,
			TargetType:       "session",
			SenderID:         sid,
			SenderName:       proto.StripMarkdownForNotification(notifyTitle),
			ConversationName: proto.StripMarkdownForNotification(notifyTitle),
			BubbleID:         aID,
			ProjectID:        notifyProjectID,
		},
		TimestampMs: time.Now().UnixMilli(),
	})

	e.DrainNextChatQueuedPrompt(sid)
}

type multiAgentSpec struct {
	title        string
	role         string
	iso          string
	useWT        bool
	prov         string
	model        string
	perm         string
	systemPrompt string
	prompt       string
}

func buildMultiAgentPriorHistory(msgs []proto.ChatMessage, parentAsstID, goal string) []proto.TurnMessage {
	endIdx := len(msgs)
	if strings.TrimSpace(parentAsstID) != "" {
		for i, m := range msgs {
			if m.ID == parentAsstID {
				endIdx = i
				break
			}
		}
	}
	var out []proto.TurnMessage
	for _, m := range msgs[:endIdx] {
		trimmed := strings.TrimSpace(m.Text)
		if trimmed == "" && len(m.Attachments) == 0 {
			continue
		}
		if !m.IsUser && trimmed == "_（已根据新引导切换执行方向）_" {
			continue
		}
		role := "assistant"
		if m.IsUser {
			role = "user"
		}
		out = append(out, proto.TurnMessage{
			Role:        role,
			Text:        m.Text,
			Attachments: m.Attachments,
		})
	}
	trimmedGoal := strings.TrimSpace(goal)
	if len(out) > 0 && out[len(out)-1].Role == "user" && strings.TrimSpace(out[len(out)-1].Text) == trimmedGoal {
		out = out[:len(out)-1]
	}
	if len(out) > 15 {
		out = out[len(out)-15:]
	}
	return out
}

func buildMultiAgentSpecs(parentSess proto.ChatSession, projPath, goal, p1, m1, p2, m2, p3, m3 string) []multiAgentSpec {
	isCodeProject := parentSess.ProjectID != nil || strings.TrimSpace(projPath) != ""
	if isCodeProject {
		sys := "你是 Milo 多代理协作子代理。必须严格结合前序对话上下文与用户当前请求，在当前绑定项目工作区内完成分析与实施；若当前输入为简短追问或引导（如 [引导当前方向]），必须承接前序对话主题继续推进，严禁将其他助手/Bot 或无关目录的任务混入回复。"
		return []multiAgentSpec{
			{
				title:        "上下文与结构调研",
				role:         "只读调研",
				iso:          "只读沙箱",
				useWT:        false,
				prov:         p2,
				model:        m2,
				perm:         "READ_ONLY",
				systemPrompt: sys,
				prompt:       fmt.Sprintf("请结合前序对话上下文，在只读模式下调研并梳理以下任务相关的工程结构、依赖约束与潜在风险（用简洁要点输出）：\n%s", goal),
			},
			{
				title:        "方案设计与隔离实施",
				role:         "代码实施",
				iso:          "独立 Worktree",
				useWT:        true,
				prov:         p1,
				model:        m1,
				perm:         parentSess.Permission,
				systemPrompt: sys,
				prompt:       fmt.Sprintf("请结合前序对话上下文，针对以下任务给出具体实施步骤、关键改动点与验证方式：\n%s", goal),
			},
			{
				title:        "独立审查与交叉核验",
				role:         "交叉审查",
				iso:          "验证沙箱",
				useWT:        false,
				prov:         p3,
				model:        m3,
				perm:         "READ_ONLY",
				systemPrompt: sys,
				prompt:       fmt.Sprintf("请结合前序对话上下文，从独立审查者角度检查以下任务的边界条件、并发安全、异常处理与回归风险：\n%s", goal),
			},
		}
	}

	sys := "你是 Milo 多代理协作子代理。当前为未绑定特定代码仓库的独立对话，必须严格基于前序对话上下文与用户当前请求作答。若当前输入是简短追问或引导（例如 [引导当前方向]），必须承接前序对话主题；除非用户明确要求查看或执行本机文件/命令，严禁扫描本地目录、无关项目、其他 Bot 的记忆文件或后台进程来猜测任务。"
	return []multiAgentSpec{
		{
			title:        "上下文与背景分析",
			role:         "只读调研",
			iso:          "只读沙箱",
			useWT:        false,
			prov:         p2,
			model:        m2,
			perm:         "READ_ONLY",
			systemPrompt: sys,
			prompt:       fmt.Sprintf("请结合前序对话上下文，梳理以下主题的背景脉络、核心要点与关键约束（如未明确要求查看本机文件，请直接基于对话内容作答，不要扫描本地目录）：\n%s", goal),
		},
		{
			title:        "方案设计与核心产出",
			role:         "方案设计",
			iso:          "独立沙箱",
			useWT:        false,
			prov:         p1,
			model:        m1,
			perm:         parentSess.Permission,
			systemPrompt: sys,
			prompt:       fmt.Sprintf("请结合前序对话上下文，针对以下目标给出具体可落地的方案设计与核心产出（如未明确要求操作本机文件，请直接作答，不要扫描无关目录）：\n%s", goal),
		},
		{
			title:        "独立审查与交叉核验",
			role:         "交叉审查",
			iso:          "验证沙箱",
			useWT:        false,
			prov:         p3,
			model:        m3,
			perm:         "READ_ONLY",
			systemPrompt: sys,
			prompt:       fmt.Sprintf("请结合前序对话上下文，从独立审查者角度核验以下目标的逻辑漏洞、边界条件、潜在风险与替代思路（如未明确要求检查本机代码，不要扫描无关目录）：\n%s", goal),
		},
	}
}

func (e *Engine) executeMultiAgentChat(
	ctx context.Context,
	cancel context.CancelFunc,
	runID, parentID, parentAsstID, goal string,
	parentSess proto.ChatSession,
	projPath, isoOverride string,
	settings proto.ExecutionSettings,
	attachments []proto.Attachment,
) {
	defer func() {
		cancel()
		e.mu.Lock()
		if e.activeChatRuns[parentID] == runID {
			delete(e.sessionCancels, parentID)
			delete(e.activeChatRuns, parentID)
		}
		e.mu.Unlock()
	}()

	var maSubs []proto.ProviderSubscription
	var maCatalog []proto.ModelOption
	var priorMsgs []proto.TurnMessage
	e.store.Read(func(d *store.DiskState) {
		maSubs = store.CloneProviderSubs(d.ProviderSubscriptions)
		maCatalog = store.CloneModelCatalog(d.ModelCatalog)
		for _, s := range d.Sessions {
			if s.ID == parentID {
				priorMsgs = buildMultiAgentPriorHistory(s.Messages, parentAsstID, goal)
				break
			}
		}
	})
	p1, m1 := pickWorkerEngineFromState("Claude", maSubs, maCatalog, 0)
	p2, m2 := pickWorkerEngineFromState("ChatGPT", maSubs, maCatalog, 1)
	p3, m3 := pickWorkerEngineFromState("Antigravity", maSubs, maCatalog, 2)

	specs := buildMultiAgentSpecs(parentSess, projPath, goal, p1, m1, p2, m2, p3, m3)

	childIDs := make([]string, len(specs))
	childMsgIDs := make([]string, len(specs))
	for i := range specs {
		childIDs[i] = e.store.NextID("sa")
		childMsgIDs[i] = e.store.NextID("sa_a")
	}

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		var children []proto.ChatSession
		for i, sp := range specs {
			role := sp.role
			iso := sp.iso
			pid := parentID
			children = append(children, proto.ChatSession{
				ID:                childIDs[i],
				Title:             sp.title,
				ProjectID:         parentSess.ProjectID,
				GroupLabel:        parentSess.GroupLabel,
				ModelName:         sp.model,
				UpdatedAt:         "进行中",
				UpdatedAtMs:       time.Now().UnixMilli(),
				ProviderName:      sp.prov,
				ReasoningEffort:   "HIGH",
				Permission:        sp.perm,
				ParentSessionID:   &pid,
				SubagentStatus:    "RUNNING",
				SubagentRoleBadge: &role,
				IsolationBadge:    &iso,
				IsRunning:         true,
				HasCustomTitle:    true,
				Messages: []proto.ChatMessage{
					{ID: e.store.NextID("sa_u"), IsUser: true, Text: sp.prompt, Timestamp: "刚刚"},
					{ID: childMsgIDs[i], IsUser: false, Text: "", Timestamp: "刚刚", ProviderName: &sp.prov, ModelName: &sp.model, EffortLabel: strPtr(LocalizedEffortLabel("HIGH", sp.prov))},
				},
			})
		}
		for i := range children {
			c := children[i]
			d.Sessions = append([]proto.ChatSession{c}, d.Sessions...)
		}
		// Clear stale parent providerSessionId as soon as a multi-agent turn begins so
		// any subsequent single-agent turn (even after interruption/steer) rebuilds full
		// history instead of resuming a pre-multi-agent provider thread.
		for si := range d.Sessions {
			if d.Sessions[si].ID == parentID {
				d.Sessions[si].ProviderSessionID = ""
				break
			}
		}
		return proto.DeltaPatch{Kind: "subagentsSpawned", Sessions: children}
	})

	parentWorkdir, _ := e.resolveSessionWorkdir(ctx, parentSess, projPath, "LOCAL", "", settings)

	results := make([]providers.TurnResult, len(specs))
	var parentConnectedOnce sync.Once
	var wg sync.WaitGroup
	for i, sp := range specs {
		wg.Add(1)
		go func(idx int, s multiAgentSpec) {
			defer wg.Done()
			cid := childIDs[idx]
			mid := childMsgIDs[idx]
			subIso := "LOCAL"
			if s.useWT {
				subIso = "WORKTREE"
			}
			pidCopy := parentID
			workdir, wtBr := e.resolveSessionWorkdir(ctx, proto.ChatSession{
				ID:              cid,
				ProjectID:       parentSess.ProjectID,
				ParentSessionID: &pidCopy,
			}, projPath, subIso, "", settings)
			preTree, _ := gitops.CaptureTurnCheckpointWithMode(ctx, workdir, cid, s.perm == "READ_ONLY")

			emitSessionProcessStep(e.store, parentID, parentAsstID, proto.BotProcessStep{
				UID:           "sa_" + cid,
				Title:         "子代理 · " + s.title,
				Command:       s.model + " (" + s.iso + ")",
				DurationLabel: "运行中",
			})

			coal := newSessionDeltaCoalescer(e.store, cid, mid)
			thinkCoal := newSessionThinkingCoalescer(e.store, cid, mid)
			var subStepsMu sync.Mutex
			var subSteps []proto.BotProcessStep
			subMessages := make([]proto.TurnMessage, 0, len(priorMsgs)+1)
			subMessages = append(subMessages, priorMsgs...)
			subMessages = append(subMessages, proto.TurnMessage{
				Role:        "user",
				Text:        s.prompt,
				Attachments: attachments,
			})
			res := providers.RunTurn(ctx, providers.TurnRequest{
				Provider:        s.prov,
				Model:           s.model,
				ReasoningEffort: "HIGH",
				Permission:      s.perm,
				SystemPrompt:    s.systemPrompt,
				Prompt:          s.prompt,
				Messages:        subMessages,
				Workdir:         workdir,
				UploadsDir:      e.store.UploadsDir(),
				Attachments:     attachments,
			}, providers.StreamCallbacks{
				OnModelConnected: func() {
					if e.isActiveChatRun(parentID, runID) {
						emitSessionModelConnected(e.store, cid, mid)
						parentConnectedOnce.Do(func() {
							emitSessionModelConnected(e.store, parentID, parentAsstID)
						})
					}
				},
				OnTextDelta:     func(delta string) { coal.Append(delta) },
				OnThinkingDelta: func(delta string) { thinkCoal.Append(delta) },
				OnProcessStep: func(st proto.BotProcessStep) {
					coal.Flush()
					subStepsMu.Lock()
					subSteps = providers.UpsertProcessStep(subSteps, st)
					subStepsMu.Unlock()
					emitSessionProcessStep(e.store, cid, mid, st)
				},
			})
			thinkCoal.CloseAndFlush()
			coal.CloseAndFlush()
			results[idx] = res

			if !e.isActiveChatRun(parentID, runID) || ctx.Err() != nil {
				return
			}

			var diffFiles []proto.ProjectDiffFile
			var addN, delN int
			if s.perm != "READ_ONLY" {
				diffFiles, addN, delN = gitops.ComputeDualDiffs(context.Background(), workdir, preTree)
			}
			dur := fmt.Sprintf("%.1fs", float64(res.DurationMs)/1000.0)
			finalText := res.FullText
			stepWarn := false
			if res.Error != nil {
				finalText = formatTurnStreamFailure(finalText, res.Error, "子代理输出异常：")
				stepWarn = true
			}
			emitSessionProcessStep(e.store, parentID, parentAsstID, proto.BotProcessStep{
				UID:           "sa_" + cid,
				Title:         "子代理 · " + s.title,
				Command:       s.model + " (" + s.iso + ")",
				DurationLabel: dur,
				OutputLog:     truncateOneLine(finalText, 120),
				IsWarning:     stepWarn,
			})
			e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
				if !e.isActiveChatRun(parentID, runID) {
					return proto.DeltaPatch{}
				}
				for si := range d.Sessions {
					if d.Sessions[si].ID == cid && d.Sessions[si].IsRunning {
						d.Sessions[si].MessageSeq++
						d.Sessions[si].IsRunning = false
						d.Sessions[si].ActiveMessageID = nil
						d.Sessions[si].WorktreePath = workdir
						d.Sessions[si].WorktreeBranch = wtBr
						d.Sessions[si].DiffAdded = addN
						d.Sessions[si].DiffRemoved = delN
						d.Sessions[si].DiffFiles = diffFiles
						d.Sessions[si].SubagentStatus = "NEEDS_REVIEW"
						if res.Error != nil {
							d.Sessions[si].SubagentStatus = "FAILED"
						}
						d.Sessions[si].HasUnreadCompletion = true
						d.Sessions[si].DurationLabel = &dur
						d.Sessions[si].UpdatedAt = "刚刚"
						d.Sessions[si].UpdatedAtMs = time.Now().UnixMilli()
						for mi := range d.Sessions[si].Messages {
							if d.Sessions[si].Messages[mi].ID == mid {
								d.Sessions[si].Messages[mi].Text = finalText
								if res.ThinkingText != "" && len(res.ThinkingText) >= len(d.Sessions[si].Messages[mi].ThinkingText) {
									d.Sessions[si].Messages[mi].ThinkingText = res.ThinkingText
								}
								subStepsMu.Lock()
								stepsCopy := append([]proto.BotProcessStep(nil), subSteps...)
								subStepsMu.Unlock()
								if len(stepsCopy) > 0 {
									merged := append([]proto.BotProcessStep(nil), d.Sessions[si].Messages[mi].ProcessSteps...)
									for _, st := range stepsCopy {
										merged = providers.UpsertProcessStep(merged, st)
									}
									d.Sessions[si].Messages[mi].ProcessSteps = merged
								}
							}
						}
						cp := d.Sessions[si]
						return proto.DeltaPatch{Session: &cp}
					}
				}
				return proto.DeltaPatch{}
			})
		}(i, sp)
	}
	wg.Wait()

	if !e.isActiveChatRun(parentID, runID) || ctx.Err() != nil {
		return
	}

	var synthInput strings.Builder
	fmt.Fprintf(&synthInput, "原始目标：%s\n\n", goal)
	for i, sp := range specs {
		body := results[i].FullText
		if body == "" && results[i].Error != nil {
			body = results[i].Error.Error()
		}
		fmt.Fprintf(&synthInput, "## 子代理 %d · %s (%s)\n%s\n\n", i+1, sp.title, sp.model, body)
	}
	synthPrompt := synthInput.String()
	synthMessages := make([]proto.TurnMessage, 0, len(priorMsgs)+1)
	synthMessages = append(synthMessages, priorMsgs...)
	synthMessages = append(synthMessages, proto.TurnMessage{
		Role: "user",
		Text: synthPrompt,
	})
	coal := newSessionDeltaCoalescer(e.store, parentID, parentAsstID)
	thinkCoal := newSessionThinkingCoalescer(e.store, parentID, parentAsstID)
	synthRes := providers.RunTurn(ctx, providers.TurnRequest{
		Provider:     parentSess.ProviderName,
		Model:        parentSess.ModelName,
		Permission:   "READ_ONLY",
		SystemPrompt: "你是协调者主代理，请紧扣前序对话上下文与用户原始目标，综合 3 个子代理的完整输出，提炼出清晰的执行总结、冲突点与最终建议。若个别子代理偏离前序对话主题、误扫到无关本机文件或其他助手/Bot 的任务，请直接忽略该跑题内容，严禁将其混入最终回复。",
		Prompt:       synthPrompt,
		Messages:     synthMessages,
		Workdir:      parentWorkdir,
		UploadsDir:   e.store.UploadsDir(),
		QuickDirect:  true,
	}, providers.StreamCallbacks{
		OnModelConnected: func() {
			if e.isActiveChatRun(parentID, runID) {
				parentConnectedOnce.Do(func() {
					emitSessionModelConnected(e.store, parentID, parentAsstID)
				})
			}
		},
		OnTextDelta:     func(d string) { coal.Append(d) },
		OnThinkingDelta: func(d string) { thinkCoal.Append(d) },
		OnProcessStep: func(st proto.BotProcessStep) {
			coal.Flush()
			emitSessionProcessStep(e.store, parentID, parentAsstID, st)
		},
	})
	thinkCoal.CloseAndFlush()
	coal.CloseAndFlush()

	if !e.isActiveChatRun(parentID, runID) || ctx.Err() != nil {
		return
	}

	finalParent := strings.TrimSpace(synthRes.FullText)
	if finalParent == "" {
		var sb strings.Builder
		fmt.Fprintf(&sb, "已完成 **%d 个子代理** 对 **%s** 的并行协作：\n\n", len(specs), truncateOneLine(goal, 32))
		for i, sp := range specs {
			summary := results[i].FullText
			if summary == "" && results[i].Error != nil {
				summary = results[i].Error.Error()
			}
			fmt.Fprintf(&sb, "%d. **%s**（`%s` · `%.1fs`）：\n%s\n\n", i+1, sp.title, sp.model, float64(results[i].DurationMs)/1000.0, summary)
		}
		finalParent = sb.String()
	}

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == parentID {
				d.Sessions[i].IsRunning = false
				d.Sessions[i].ActiveMessageID = nil
				d.Sessions[i].HasUnreadCompletion = true
				d.Sessions[i].UpdatedAt = "刚刚"
				d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
				// Clear providerSessionId after multi-agent synthesis so the next single-agent
				// turn rebuilds full conversation history (including this multi-agent answer)
				// instead of resuming a stale pre-multi-agent provider thread.
				d.Sessions[i].ProviderSessionID = ""
				for mi := range d.Sessions[i].Messages {
					if d.Sessions[i].Messages[mi].ID == parentAsstID {
						d.Sessions[i].Messages[mi].Text = finalParent
					}
				}
				d.Sessions[i].MessageSeq++
				cp := d.Sessions[i]
				return proto.DeltaPatch{Session: &cp}
			}
		}
		return proto.DeltaPatch{}
	})

	e.DrainNextChatQueuedPrompt(parentID)
}

// ---------- Bot / Group / Dispatcher Execution ----------

type BotSendParams struct {
	// Internal sends pin the scope captured at scheduling/queue time. A nil
	// side chat here means main, even if the UI has since switched chats.
	pinnedScope    bool
	expectedBotID  string
	ConversationID string                 `json:"conversationId"`
	Conversation   *proto.BotConversation `json:"conversation,omitempty"`
	Text           string                 `json:"text"`
	UserBubbleID   string                 `json:"userBubbleId,omitempty"`
	BotBubbleID    string                 `json:"botBubbleId,omitempty"`
	TopicID        *string                `json:"topicId,omitempty"`
	SideChatID     *string                `json:"sideChatId,omitempty"`
	MiniProgramTag *string                `json:"miniProgramTag,omitempty"`
	AsSteer        bool                   `json:"asSteer,omitempty"`
	Attachments    []proto.Attachment     `json:"attachments,omitempty"`
	ReplyQuote     *proto.BotReplyQuote   `json:"replyQuote,omitempty"`
	// ForceMainScope routes background deliveries (e.g., scheduled routines) strictly to main Messages
	// without mutating the user's currently open ActiveSideChatID / ActiveTopicID.
	ForceMainScope bool `json:"-"`
}

func cloneStrPtrLocal(p *string) *string {
	if p == nil {
		return nil
	}
	v := *p
	return &v
}

func cloneBoolPtrLocal(p *bool) *bool {
	if p == nil {
		return nil
	}
	v := *p
	return &v
}

func inferProviderFromCatalogForModel(catalog []proto.ModelOption, currentProv, model string) string {
	m := strings.TrimSpace(model)
	if m == "" {
		return strings.TrimSpace(currentProv)
	}
	cur := strings.TrimSpace(currentProv)
	if cur != "" && findCatalogOption(catalog, cur, m) != nil {
		return cur
	}
	for _, opt := range catalog {
		if strings.EqualFold(opt.Name, m) || strings.EqualFold(opt.Slug, m) {
			return opt.Provider
		}
	}
	return cur
}

func resolveBotDefaultEngine(
	bot proto.BotContact,
	subs []proto.ProviderSubscription,
	catalog []proto.ModelOption,
) (prov, model, eff, perm string, fast bool) {
	prov = strings.TrimSpace(bot.ProviderName)
	model = strings.TrimSpace(bot.Model)
	if model != "" {
		prov = inferProviderFromCatalogForModel(catalog, prov, model)
	}
	eff = strings.TrimSpace(bot.Effort)
	perm = strings.TrimSpace(bot.Permission)
	fast = bot.FastMode
	if prov == "" || model == "" {
		defP, defM := pickDefaultEngine(subs, catalog)
		if prov == "" {
			prov = defP
		}
		if model == "" {
			model = defM
		}
	}
	return prov, model, eff, perm, fast
}

func EffectiveBotConvProvider(bot proto.BotContact, conv proto.BotConversation, catalog []proto.ModelOption) string {
	if strings.EqualFold(strings.TrimSpace(conv.Kind), "GROUP") {
		return inferProviderFromCatalogForModel(catalog, bot.ProviderName, bot.Model)
	}
	if conv.SessionProviderOverride != nil && strings.TrimSpace(*conv.SessionProviderOverride) != "" {
		return strings.TrimSpace(*conv.SessionProviderOverride)
	}
	prov := strings.TrimSpace(bot.ProviderName)
	if conv.SessionModelOverride != nil && strings.TrimSpace(*conv.SessionModelOverride) != "" {
		return inferProviderFromCatalogForModel(catalog, prov, *conv.SessionModelOverride)
	}
	return prov
}

func resolveBotConvEngine(
	bot proto.BotContact,
	conv proto.BotConversation,
	subs []proto.ProviderSubscription,
	catalog []proto.ModelOption,
) (prov, model, eff, perm string, fast bool) {
	if strings.EqualFold(strings.TrimSpace(conv.Kind), "GROUP") {
		return resolveBotDefaultEngine(bot, subs, catalog)
	}
	prov = strings.TrimSpace(bot.ProviderName)
	hasExplicitProv := conv.SessionProviderOverride != nil && strings.TrimSpace(*conv.SessionProviderOverride) != ""
	if hasExplicitProv {
		prov = strings.TrimSpace(*conv.SessionProviderOverride)
	}
	model = strings.TrimSpace(bot.Model)
	hasExplicitModel := conv.SessionModelOverride != nil && strings.TrimSpace(*conv.SessionModelOverride) != ""
	if hasExplicitModel {
		model = strings.TrimSpace(*conv.SessionModelOverride)
		if !hasExplicitProv {
			prov = inferProviderFromCatalogForModel(catalog, prov, model)
		}
	}
	eff = strings.TrimSpace(bot.Effort)
	if conv.SessionEffortOverride != nil && strings.TrimSpace(*conv.SessionEffortOverride) != "" {
		eff = strings.TrimSpace(*conv.SessionEffortOverride)
	}
	perm = strings.TrimSpace(bot.Permission)
	if conv.SessionPermissionOverride != nil && strings.TrimSpace(*conv.SessionPermissionOverride) != "" {
		perm = strings.TrimSpace(*conv.SessionPermissionOverride)
	}
	fast = bot.FastMode
	if conv.SessionFastModeOverride != nil {
		fast = *conv.SessionFastModeOverride
	}
	if prov == "" || model == "" {
		defP, defM := pickDefaultEngine(subs, catalog)
		if prov == "" {
			prov = defP
		}
		if model == "" {
			model = defM
		}
	}
	return prov, model, eff, perm, fast
}

func clearBotConvProviderSessions(c *proto.BotConversation) {
	c.ProviderSessionID = ""
	for si := range c.SideChats {
		c.SideChats[si].ProviderSessionID = ""
	}
}

func (e *Engine) SendBotMessage(ctx context.Context, p BotSendParams) (proto.BotConversation, string) {
	cid := p.ConversationID
	if strings.TrimSpace(cid) == "" || (p.Conversation != nil && p.Conversation.ID != cid) {
		return proto.BotConversation{}, ""
	}
	uID := p.UserBubbleID
	if uID == "" {
		uID = e.store.NextID("bu")
	}
	bID := p.BotBubbleID
	if bID == "" {
		bID = e.store.NextID("ba")
	}
	trimmed, _ := stripMiloRefContext(strings.TrimSpace(p.Text))
	normAtts := normalizeAttachmentsForStore(e.store.UploadsDir(), p.Attachments)
	nowMs := time.Now().UnixMilli()

	var convSnap proto.BotConversation
	var leadBot proto.BotContact
	var members []proto.BotContact
	var queuedOnly bool
	var origTopicID *string
	var origSideID *string
	effectiveReplyQuote := p.ReplyQuote

	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		idx := -1
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == cid {
				idx = i
				break
			}
		}
		if idx < 0 && p.Conversation != nil {
			created := store.CloneBotConv(*p.Conversation)
			clearBotConvProviderSessions(&created)
			d.BotConversations = append([]proto.BotConversation{created}, d.BotConversations...)
			idx = 0
		}
		if idx < 0 {
			return proto.DeltaPatch{}
		}

		c := d.BotConversations[idx]
		if p.Conversation != nil && !store.SameBotConversationOwner(c, *p.Conversation) {
			return proto.DeltaPatch{}
		}
		if p.expectedBotID != "" && !isBotReportTarget(c, p.expectedBotID) {
			return proto.DeltaPatch{}
		}
		botByID := make(map[string]proto.BotContact, len(d.Bots))
		for _, b := range d.Bots {
			botByID[b.ID] = b
			if b.ID == c.BotID {
				leadBot = b
			}
		}
		if p.expectedBotID != "" && leadBot.ID == "" {
			return proto.DeltaPatch{}
		}
		seenMember := make(map[string]bool, len(c.MemberBotIDs))
		for _, mid := range c.MemberBotIDs {
			if seenMember[mid] {
				continue
			}
			if b, ok := botByID[mid]; ok {
				seenMember[mid] = true
				members = append(members, b)
			}
		}
		if strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
			store.ClearGroupConvSessionOverrides(&c)
		} else if p.Conversation != nil {
			prevProv := EffectiveBotConvProvider(leadBot, c, d.ModelCatalog)
			if p.Conversation.SessionProviderOverride != nil && strings.TrimSpace(*p.Conversation.SessionProviderOverride) != "" {
				c.SessionProviderOverride = cloneStrPtrLocal(p.Conversation.SessionProviderOverride)
			}
			if p.Conversation.SessionModelOverride != nil && strings.TrimSpace(*p.Conversation.SessionModelOverride) != "" {
				c.SessionModelOverride = cloneStrPtrLocal(p.Conversation.SessionModelOverride)
				if p.Conversation.SessionProviderOverride == nil || strings.TrimSpace(*p.Conversation.SessionProviderOverride) == "" {
					if inferred := inferProviderFromCatalogForModel(d.ModelCatalog, prevProv, *p.Conversation.SessionModelOverride); inferred != "" {
						inferredCopy := inferred
						c.SessionProviderOverride = &inferredCopy
					}
				}
			}
			if p.Conversation.SessionEffortOverride != nil && strings.TrimSpace(*p.Conversation.SessionEffortOverride) != "" {
				c.SessionEffortOverride = cloneStrPtrLocal(p.Conversation.SessionEffortOverride)
			}
			if p.Conversation.SessionPermissionOverride != nil && strings.TrimSpace(*p.Conversation.SessionPermissionOverride) != "" {
				c.SessionPermissionOverride = cloneStrPtrLocal(p.Conversation.SessionPermissionOverride)
			}
			if p.Conversation.SessionFastModeOverride != nil {
				c.SessionFastModeOverride = cloneBoolPtrLocal(p.Conversation.SessionFastModeOverride)
			}
			nextProv := EffectiveBotConvProvider(leadBot, c, d.ModelCatalog)
			if prevProv != "" && nextProv != "" && !strings.EqualFold(prevProv, nextProv) {
				clearBotConvProviderSessions(&c)
			}
		}
		// Adopt any newly created Topics / SideChats sent on `p.Conversation` when `bot.send` races
		// ahead of `botConv.upsert`, preventing scoped messages from falling back into main `c.Messages`.
		if p.Conversation != nil {
			if strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") && len(p.Conversation.Topics) > 0 {
				existingTopics := make(map[string]struct{}, len(c.Topics))
				for _, tp := range c.Topics {
					existingTopics[tp.ID] = struct{}{}
				}
				for _, incomingTP := range p.Conversation.Topics {
					if incomingTP.ID == "" {
						continue
					}
					if _, exists := existingTopics[incomingTP.ID]; !exists {
						existingTopics[incomingTP.ID] = struct{}{}
						c.Topics = append(c.Topics, proto.BotGroupTopic{
							ID:       incomingTP.ID,
							Title:    incomingTP.Title,
							Messages: []proto.BotChatBubble{},
						})
					}
				}
			} else if !strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") && len(p.Conversation.SideChats) > 0 {
				existingSides := make(map[string]struct{}, len(c.SideChats))
				for _, sc := range c.SideChats {
					existingSides[sc.ID] = struct{}{}
				}
				for _, incomingSC := range p.Conversation.SideChats {
					if incomingSC.ID == "" {
						continue
					}
					if _, exists := existingSides[incomingSC.ID]; !exists {
						existingSides[incomingSC.ID] = struct{}{}
						c.SideChats = append(c.SideChats, proto.BotSideChat{
							ID:         incomingSC.ID,
							Title:      incomingSC.Title,
							SoulPrompt: incomingSC.SoulPrompt,
							Messages:   []proto.BotChatBubble{},
						})
					}
				}
			}
		}
		if p.ForceMainScope || p.pinnedScope {
			origTopicID = cloneStrPtrLocal(p.TopicID)
			origSideID = cloneStrPtrLocal(p.SideChatID)
		} else {
			if p.TopicID != nil && strings.TrimSpace(*p.TopicID) != "" {
				tid := strings.TrimSpace(*p.TopicID)
				origTopicID = &tid
				if strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
					for ti := range c.Topics {
						if c.Topics[ti].ID == tid {
							c.ActiveTopicID = cloneStrPtrLocal(&tid)
							break
						}
					}
				}
			} else if p.Conversation != nil && strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
				if p.Conversation.ActiveTopicID != nil && strings.TrimSpace(*p.Conversation.ActiveTopicID) != "" {
					tid := strings.TrimSpace(*p.Conversation.ActiveTopicID)
					for ti := range c.Topics {
						if c.Topics[ti].ID == tid {
							origTopicID = &tid
							c.ActiveTopicID = cloneStrPtrLocal(&tid)
							break
						}
					}
				} else {
					origTopicID = cloneStrPtrLocal(c.ActiveTopicID)
				}
			} else {
				origTopicID = cloneStrPtrLocal(c.ActiveTopicID)
			}
			if p.SideChatID != nil {
				if sid := strings.TrimSpace(*p.SideChatID); sid != "" {
					origSideID = &sid
					if !strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
						for si := range c.SideChats {
							if c.SideChats[si].ID == sid {
								c.ActiveSideChatID = cloneStrPtrLocal(&sid)
								break
							}
						}
					}
				} else {
					origSideID = nil
					if !strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
						c.ActiveSideChatID = nil
					}
				}
			} else if p.Conversation != nil && !strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
				if p.Conversation.ActiveSideChatID == nil || strings.TrimSpace(*p.Conversation.ActiveSideChatID) == "" {
					origSideID = nil
					c.ActiveSideChatID = nil
				} else {
					sid := strings.TrimSpace(*p.Conversation.ActiveSideChatID)
					for si := range c.SideChats {
						if c.SideChats[si].ID == sid {
							origSideID = &sid
							c.ActiveSideChatID = cloneStrPtrLocal(&sid)
							break
						}
					}
				}
			} else {
				origSideID = cloneStrPtrLocal(c.ActiveSideChatID)
			}
		}

		if c.Kind != "GROUP" && (c.RunState == "RUNNING" || c.RunState == "APPROVAL_PAUSED") && !p.AsSteer && p.MiniProgramTag == nil {
			queuedOnly = true
			updatedQ := false
			for qi := range c.QueuedPrompts {
				if c.QueuedPrompts[qi].BubbleID != nil && *c.QueuedPrompts[qi].BubbleID == uID {
					c.QueuedPrompts[qi].Text = trimmed
					if len(normAtts) > 0 {
						c.QueuedPrompts[qi].Attachments = normAtts
					}
					if p.ReplyQuote != nil {
						c.QueuedPrompts[qi].ReplyQuote = p.ReplyQuote
					}
					updatedQ = true
					break
				}
			}
			if !updatedQ {
				qb := proto.BotQueuedPrompt{
					ID:          e.store.NextID("qp"),
					Text:        trimmed,
					CreatedAt:   "刚刚",
					BubbleID:    &uID,
					SideChatID:  cloneStrPtrLocal(origSideID),
					TopicID:     cloneStrPtrLocal(origTopicID),
					Attachments: normAtts,
					ReplyQuote:  p.ReplyQuote,
				}
				c.QueuedPrompts = append(c.QueuedPrompts, qb)
			}
			if containsScopedBubble(c, origTopicID, origSideID, uID) {
				c = mapScopedBotBubbles(c, origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.ID == uID {
						if len(normAtts) > 0 {
							b.Attachments = normAtts
						}
						if p.ReplyQuote != nil && b.ReplyQuote == nil {
							b.ReplyQuote = p.ReplyQuote
						} else if effectiveReplyQuote == nil && b.ReplyQuote != nil {
							effectiveReplyQuote = b.ReplyQuote
						}
						if c.BotID != "" {
							b.Reactions = upsertAutoBotReaction(b.Reactions, c.BotID, "📌", nowMs)
						}
					}
					return b
				})
			} else {
				var initReactions []proto.BotBubbleReaction
				if c.BotID != "" {
					initReactions = upsertAutoBotReaction(nil, c.BotID, "📌", nowMs)
				}
				c = appendScopedBotBubble(c, origTopicID, origSideID, proto.BotChatBubble{
					ID:             uID,
					IsFromUser:     true,
					Text:           trimmed,
					Timestamp:      "刚刚",
					DeliveryStatus: "QUEUED",
					Reactions:      initReactions,
					Attachments:    normAtts,
					ReplyQuote:     p.ReplyQuote,
					CreatedAtMs:    nowMs,
				})
			}
			c.LastTime = "刚刚"
			c.UpdatedAtMs = nowMs
			c.OrderSeq = e.store.NextBotOrderSeq()
			c.MessageSeq++
			store.ClearBotConvDrafts(&c)
			store.ClearBotConvUnread(&c, origTopicID, origSideID, false)
			c.MessageSeq++
			d.BotConversations[idx] = c
			convSnap = store.CloneBotConv(c)
			return proto.DeltaPatch{BotConv: &c}
		}

		// When preempting an existing active turn (steer / mini-program / concurrent group send),
		// settle any previous REPLYING bubbles, running steps, pending approval cards, and running tickets
		// so they never linger as zombies under the new run.
		if c.RunState == "RUNNING" || c.RunState == "APPROVAL_PAUSED" {
			settleInterruptedBotBubbles(&c, bID, true, "已被新消息中断")
		}

		userText := trimmed
		if p.AsSteer && trimmed != "" {
			userText = "[引导当前任务] " + trimmed
		}
		if !containsScopedBubble(c, origTopicID, origSideID, uID) {
			c = appendScopedBotBubble(c, origTopicID, origSideID, proto.BotChatBubble{
				ID:             uID,
				IsFromUser:     true,
				Text:           userText,
				Timestamp:      "刚刚",
				MiniProgramTag: p.MiniProgramTag,
				DeliveryStatus: "SENT",
				Attachments:    normAtts,
				ReplyQuote:     p.ReplyQuote,
				CreatedAtMs:    nowMs,
			})
		} else {
			c = mapScopedBotBubbles(c, origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
				if b.ID == uID {
					if cleanExisting, emb := stripMiloRefContext(b.Text); emb != "" {
						b.Text = cleanExisting
					}
					if len(normAtts) > 0 {
						b.Attachments = normAtts
					}
					if p.ReplyQuote != nil && b.ReplyQuote == nil {
						b.ReplyQuote = p.ReplyQuote
					} else if effectiveReplyQuote == nil && b.ReplyQuote != nil {
						effectiveReplyQuote = b.ReplyQuote
					}
					if b.DeliveryStatus == "" || b.DeliveryStatus == "SENDING" {
						b.DeliveryStatus = "SENT"
					}
				}
				return b
			})
		}

		// Clean up any orphaned earlier REPLYING placeholder (e.g. when steering or superseding a hung turn)
		// so stale "正在梳理思路… 2366s" bubbles never linger permanently in the timeline.
		var emptyOrphanIDs []string
		c = mapScopedBotBubbles(c, origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
			if !b.IsFromUser && b.ID != bID && b.DeliveryStatus == "REPLYING" {
				if strings.TrimSpace(b.Text) == "" &&
					strings.TrimSpace(b.ThinkingText) == "" &&
					len(b.ProcessSteps) == 0 &&
					len(b.Attachments) == 0 &&
					b.ApprovalCard == nil &&
					b.QuestionCard == nil &&
					b.TakeoverCard == nil &&
					b.RunDiffCard == nil {
					emptyOrphanIDs = append(emptyOrphanIDs, b.ID)
				} else {
					b.DeliveryStatus = "INTERRUPTED"
					b.ActivityLabel = ""
				}
			}
			return b
		})
		for _, oid := range emptyOrphanIDs {
			c = removeScopedBubble(c, origTopicID, origSideID, oid)
		}

		c.RunState = "RUNNING"
		if c.Kind != "GROUP" {
			setBotLiveExpression(&c, "已读", BotExpression{Emoji: "👀", Action: "perk_up"})
			// Pre-create the replying Bot bubble atomically alongside the user bubble so clients
			// never experience a delete-then-reinsert flash while git checkpoint capture runs.
			if bID != "" && !containsScopedBubble(c, origTopicID, origSideID, bID) {
				spkID := leadBot.ID
				if spkID == "" {
					spkID = c.BotID
				}
				var spkPtr *string
				if spkID != "" {
					sCopy := spkID
					spkPtr = &sCopy
				}
				engModel := strings.TrimSpace(leadBot.Model)
				if c.SessionModelOverride != nil && strings.TrimSpace(*c.SessionModelOverride) != "" {
					engModel = strings.TrimSpace(*c.SessionModelOverride)
				}
				var engPtr *string
				if engModel != "" {
					eCopy := engModel
					engPtr = &eCopy
				}
				c = appendScopedBotBubble(c, origTopicID, origSideID, proto.BotChatBubble{
					ID:             bID,
					IsFromUser:     false,
					Text:           "",
					Timestamp:      "刚刚",
					SpeakerBotID:   spkPtr,
					EngineBadge:    engPtr,
					DeliveryStatus: "REPLYING",
					CreatedAtMs:    nowMs,
				})
			}
		}
		c.LastTime = "刚刚"
		c.UpdatedAtMs = nowMs
		c.OrderSeq = e.store.NextBotOrderSeq()
		c.MessageSeq++
		store.ClearBotConvDrafts(&c)
		store.ClearBotConvUnread(&c, origTopicID, origSideID, false)
		c.MessageSeq++
		d.BotConversations[idx] = c
		botDelta := syncBotContactsForConv(d, c)
		convSnap = store.CloneBotConv(c)
		return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
	})

	if !isBotScheduledPrompt(trimmed) && convSnap.ID != "" && origSideID == nil && !strings.EqualFold(convSnap.Kind, "GROUP") && trimmed != "" {
		replyBotID := leadBot.ID
		if replyBotID == "" {
			replyBotID = convSnap.BotID
		}
		if replyBotID != "" {
			quotedID := ""
			if effectiveReplyQuote != nil {
				quotedID = effectiveReplyQuote.BubbleID
			}
			go e.RecordProactiveUserReply(replyBotID, convSnap.ID, trimmed, quotedID)
		}
	}

	if queuedOnly || convSnap.ID == "" {
		return convSnap, ""
	}

	runID := e.store.NextID("brun")
	runCtx, cancel := context.WithCancel(context.Background())
	e.mu.Lock()
	// Always cancel any prior active run for this conversation before replacing its cancel func.
	if prevCancel, ok := e.botCancels[cid]; ok {
		prevCancel()
	}
	if prevScope, ok := e.activeBotScopes[cid]; ok {
		for bid := range prevScope.approvalBubbleIDs {
			if ch, hasW := e.approvalWaiters[bid]; hasW {
				delete(e.approvalWaiters, bid)
				select {
				case ch <- false:
				default:
				}
			}
		}
	}
	initActiveBubbles := make(map[string]string, 1)
	if leadBot.ID != "" && bID != "" {
		initActiveBubbles[leadBot.ID] = bID
	}
	e.botCancels[cid] = cancel
	e.activeBotRuns[cid] = runID
	e.activeBotScopes[cid] = botRunScope{
		topicID:           cloneStrPtrLocal(origTopicID),
		sideChatID:        cloneStrPtrLocal(origSideID),
		primaryBubbleID:   bID,
		activeBubbleIDs:   initActiveBubbles,
		approvalBubbleIDs: make(map[string]bool),
	}
	e.mu.Unlock()

	go e.executeBotTurn(runCtx, cancel, runID, convSnap, leadBot, members, trimmed, uID, bID, normAtts, origTopicID, origSideID, effectiveReplyQuote)
	return convSnap, bID
}

func (e *Engine) StopBotRun(convID string) bool {
	e.mu.Lock()
	cancel, ok := e.botCancels[convID]
	scope, hasScope := e.activeBotScopes[convID]
	delete(e.botCancels, convID)
	delete(e.activeBotRuns, convID)
	delete(e.activeBotScopes, convID)
	var apprChans []chan bool
	if hasScope {
		for bid := range scope.approvalBubbleIDs {
			if ch, hasW := e.approvalWaiters[bid]; hasW {
				apprChans = append(apprChans, ch)
				delete(e.approvalWaiters, bid)
			}
		}
	}
	e.mu.Unlock()
	for _, apprCh := range apprChans {
		select {
		case apprCh <- false:
		default:
		}
	}
	if cancel != nil {
		cancel()
	}
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				c.RunState = "IDLE"
				clearBotLiveExpression(&c)
				stopNowMs := time.Now().UnixMilli()
				c.LastTime = "刚刚"
				c.UpdatedAtMs = stopNowMs
				targetTopic := c.ActiveTopicID
				targetSide := c.ActiveSideChatID
				if hasScope {
					targetTopic = scope.topicID
					targetSide = scope.sideChatID
				}
				settleInterruptedBotBubbles(&c, "", true, "已停止")
				c = appendScopedBotBubble(c, targetTopic, targetSide, proto.BotChatBubble{
					ID:                   e.store.NextID("b_stop"),
					IsFromUser:           false,
					Text:                 "已停止生成",
					Timestamp:            "刚刚",
					DeliveryStatus:       "INTERRUPTED",
					IsContextResetMarker: true,
					CreatedAtMs:          stopNowMs,
				})
				c.MessageSeq++
				store.ClearBotConvUnread(&c, targetTopic, targetSide, false)
				c.MessageSeq++
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
	return ok
}

func (e *Engine) AnswerQuestion(convID, bubbleID, option string) bool {
	var okFound bool
	var foundTopicID, foundSideID *string
	var replyQuote *proto.BotReplyQuote
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				botByID := make(map[string]proto.BotContact, len(d.Bots))
				for _, bt := range d.Bots {
					botByID[bt.ID] = bt
				}
				c, foundTopicID, foundSideID = mapAllBotBubbles(c, bubbleID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.QuestionCard != nil && (b.QuestionCard.SelectedOption == nil || strings.TrimSpace(*b.QuestionCard.SelectedOption) == "") {
						opt := option
						b.QuestionCard.SelectedOption = &opt
						okFound = true
					}
					replyQuote = &proto.BotReplyQuote{
						BubbleID:   b.ID,
						SenderName: resolveBotBubbleSenderName(b, c, botByID),
						Excerpt:    buildReplyQuoteExcerptFromBubble(b),
					}
					return b
				})
				if !okFound {
					return proto.DeltaPatch{}
				}
				if c.RunState == "QUESTION_PENDING" {
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
				}
				c.MessageSeq++
				store.ClearBotConvUnread(&c, foundTopicID, foundSideID, false)
				c.MessageSeq++
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
	if okFound && strings.TrimSpace(option) != "" {
		cleanOpt := strings.TrimSpace(option)
		replyText := "我确认选择：「" + cleanOpt + "」，请按此方案继续推进。"
		if isProactiveNegativeReplyCue(cleanOpt) {
			replyText = "我选择：「" + cleanOpt + "」。"
		}
		e.SendBotMessage(context.Background(), BotSendParams{
			ConversationID: convID,
			pinnedScope:    true,
			TopicID:        foundTopicID,
			SideChatID:     foundSideID,
			Text:           replyText,
			ReplyQuote:     replyQuote,
		})
	}
	return okFound
}

func (e *Engine) ResolveTakeover(convID, bubbleID string) bool {
	return e.ResolveTakeoverWithHandoff(convID, bubbleID, false, "")
}

func (e *Engine) ResolveTakeoverWithOptions(convID, bubbleID string, keepStream bool) bool {
	return e.ResolveTakeoverWithHandoff(convID, bubbleID, keepStream, "")
}

func (e *Engine) storePendingTakeoverHandoff(convID, rawSecret string) string {
	val := strings.TrimSpace(rawSecret)
	if convID == "" || val == "" || e.store == nil {
		return ""
	}
	if len(val) > 64*1024 {
		val = val[:64*1024]
	}
	baseDir := strings.TrimSpace(e.store.DataDir())
	if baseDir == "" {
		baseDir = os.TempDir()
	}
	handoffDir := filepath.Join(baseDir, "handoff")
	if err := os.MkdirAll(handoffDir, 0o700); err != nil {
		return ""
	}
	fpath := filepath.Join(handoffDir, e.store.NextID("tk_handoff")+".secret")
	if err := os.WriteFile(fpath, []byte(val), 0o600); err != nil {
		return ""
	}
	now := time.Now()
	var stalePaths []string
	e.browserMu.Lock()
	if e.pendingHandoffFiles == nil {
		e.pendingHandoffFiles = make(map[string]pendingTakeoverHandoff)
	}
	if prev, ok := e.pendingHandoffFiles[convID]; ok && prev.filePath != "" {
		stalePaths = append(stalePaths, prev.filePath)
	}
	for k, item := range e.pendingHandoffFiles {
		if now.Sub(item.createdAt) > 15*time.Minute {
			if item.filePath != "" {
				stalePaths = append(stalePaths, item.filePath)
			}
			delete(e.pendingHandoffFiles, k)
		}
	}
	e.pendingHandoffFiles[convID] = pendingTakeoverHandoff{
		filePath:  fpath,
		createdAt: now,
	}
	e.browserMu.Unlock()
	for _, p := range stalePaths {
		_ = os.Remove(p)
	}
	return fpath
}

func (e *Engine) consumePendingTakeoverHandoff(convID string) string {
	if convID == "" {
		return ""
	}
	e.browserMu.Lock()
	item, ok := e.pendingHandoffFiles[convID]
	if ok {
		delete(e.pendingHandoffFiles, convID)
	}
	e.browserMu.Unlock()
	if !ok || item.filePath == "" {
		return ""
	}
	if time.Since(item.createdAt) > 15*time.Minute {
		_ = os.Remove(item.filePath)
		return ""
	}
	return item.filePath
}

func (e *Engine) ResolveTakeoverWithHandoff(convID, bubbleID string, keepStream bool, handoffValue string) bool {
	var okFound bool
	var cardTitle string
	var browserSessionID string
	var isBrowserCard bool
	var foundTopicID, foundSideID *string
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				c, foundTopicID, foundSideID = mapAllBotBubbles(c, bubbleID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.TakeoverCard != nil {
						if b.TakeoverCard.IsResolved {
							return b
						}
						b.TakeoverCard.IsResolved = true
						cardTitle = b.TakeoverCard.Title
						if b.TakeoverCard.SessionID != "" || b.TakeoverCard.Kind == "BROWSER" || b.TakeoverCard.PageURL != "" {
							isBrowserCard = true
							browserSessionID = b.TakeoverCard.SessionID
						}
						// Drop poster bytes once resolved so persisted state stays compact.
						b.TakeoverCard.PreviewBase64 = ""
						okFound = true
					}
					return b
				})
				if isBrowserCard && browserSessionID == "" {
					browserSessionID = c.BotID
				}
				if okFound {
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
					c.MessageSeq++
					store.ClearBotConvUnread(&c, foundTopicID, foundSideID, false)
					c.MessageSeq++
					d.BotConversations[i] = c
					botDelta := syncBotContactsForConv(d, c)
					return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
				}
			}
		}
		return proto.DeltaPatch{}
	})
	if okFound {
		var livePageNote string
		if isBrowserCard && browserSessionID != "" {
			if mgr := e.peekBrowserManager(); mgr != nil {
				sid := normalizeBrowserSessionID(browserSessionID)
				mgr.mu.Lock()
				tab := mgr.tabs[sid]
				mgr.mu.Unlock()
				if tab != nil {
					tab.mu.Lock()
					tab.controlMode = "BOT"
					tab.mu.Unlock()
					tab.publishMetadataOnlyIfSubscribed()
				}
			}
			if !keepStream {
				e.StopBrowserScreencastForSession(browserSessionID)
			}
			if pURL, pTitle := e.ActiveBrowserPageInfo(browserSessionID); pURL != "" && pURL != "about:blank" {
				if pTitle != "" {
					livePageNote = fmt.Sprintf("（当前页面：「%s」 %s，登录态已保留在持久化浏览器中，请先调用 browser_snapshot 获取最新页面内容再继续）", truncateOneLine(pTitle, 50), pURL)
				} else {
					livePageNote = fmt.Sprintf("（当前页面：%s，登录态已保留在持久化浏览器中，请先调用 browser_snapshot 获取最新页面内容再继续）", pURL)
				}
			}
		}
		handoffFile := e.storePendingTakeoverHandoff(convID, handoffValue)
		note := "我已接管并完成人工确认"
		if handoffFile != "" {
			note = "我已在本机浏览器完成确认并安全回传凭证"
		}
		if cardTitle != "" {
			note += "（" + cardTitle + "）"
		}
		if livePageNote != "" {
			note += livePageNote
		}
		e.SendBotMessage(context.Background(), BotSendParams{
			ConversationID: convID,
			pinnedScope:    true,
			TopicID:        foundTopicID,
			SideChatID:     foundSideID,
			Text:           note + "，请继续执行后续步骤。",
		})
	}
	return okFound
}

// StopBrowserTaskForConversation halts any active Bot turn for convID and dismisses unresolved browser takeover cards.
func (e *Engine) StopBrowserTaskForConversation(convID, bubbleID string) bool {
	if strings.TrimSpace(convID) == "" {
		return false
	}
	e.mu.Lock()
	cancelFn := e.botCancels[convID]
	scope, hasScope := e.activeBotScopes[convID]
	delete(e.botCancels, convID)
	delete(e.activeBotRuns, convID)
	delete(e.activeBotScopes, convID)
	var apprChans []chan bool
	if hasScope {
		for bid := range scope.approvalBubbleIDs {
			if ch, hasW := e.approvalWaiters[bid]; hasW {
				apprChans = append(apprChans, ch)
				delete(e.approvalWaiters, bid)
			}
		}
	}
	e.mu.Unlock()
	for _, apprCh := range apprChans {
		select {
		case apprCh <- false:
		default:
		}
	}
	if cancelFn != nil {
		cancelFn()
	}

	var updated bool
	var stopSessions []string
	seenSess := map[string]bool{}
	addStopSess := func(sid string) {
		sid = strings.TrimSpace(sid)
		if sid != "" && !seenSess[sid] {
			seenSess[sid] = true
			stopSessions = append(stopSessions, sid)
		}
	}
	cleanBubbleID := strings.TrimSpace(bubbleID)
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				var foundTopicID, foundSideID *string
				resolveTakeoverCard := func(b *proto.BotChatBubble, matchAnyBrowser bool) {
					if b.TakeoverCard == nil || b.TakeoverCard.IsResolved {
						return
					}
					isBrowser := b.TakeoverCard.SessionID != "" || b.TakeoverCard.Kind == "BROWSER" || b.TakeoverCard.PageURL != ""
					if matchAnyBrowser && !isBrowser {
						return
					}
					b.TakeoverCard.IsResolved = true
					b.TakeoverCard.PreviewBase64 = ""
					if isBrowser {
						sid := b.TakeoverCard.SessionID
						if sid == "" {
							sid = c.BotID
						}
						addStopSess(sid)
					}
					updated = true
				}
				if cleanBubbleID != "" {
					c, foundTopicID, foundSideID = mapAllBotBubbles(c, cleanBubbleID, func(b proto.BotChatBubble) proto.BotChatBubble {
						resolveTakeoverCard(&b, false)
						return b
					})
				} else {
					for mi := range c.Messages {
						resolveTakeoverCard(&c.Messages[mi], true)
					}
					for ti := range c.Topics {
						for mi := range c.Topics[ti].Messages {
							resolveTakeoverCard(&c.Topics[ti].Messages[mi], true)
						}
					}
					for si := range c.SideChats {
						for mi := range c.SideChats[si].Messages {
							resolveTakeoverCard(&c.SideChats[si].Messages[mi], true)
						}
					}
				}
				if settleInterruptedBotBubbles(&c, "", true, "已停止") {
					updated = true
				}
				if c.RunState == "TAKEOVER_REQUIRED" || c.RunState == "RUNNING" || c.RunState == "APPROVAL_PAUSED" {
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
					updated = true
				}
				if updated {
					c.MessageSeq++
					store.ClearBotConvUnread(&c, foundTopicID, foundSideID, false)
					d.BotConversations[i] = c
					botDelta := syncBotContactsForConv(d, c)
					return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
				}
			}
		}
		return proto.DeltaPatch{}
	})
	for _, sid := range stopSessions {
		e.StopBrowserScreencastForSession(sid)
	}
	return updated
}

// DismissTakeover closes a takeover card and stops live screencasting without sending a
// "login completed" continuation prompt to the Bot (used when user cancels or dismisses an unused card).
func (e *Engine) DismissTakeover(convID, bubbleID string) bool {
	var okFound bool
	var browserSessionID string
	var isBrowserCard bool
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				var foundTopicID, foundSideID *string
				var matchedCard bool
				c, foundTopicID, foundSideID = mapAllBotBubbles(c, bubbleID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.TakeoverCard != nil {
						matchedCard = true
						b.TakeoverCard.IsResolved = true
						b.TakeoverCard.PreviewBase64 = ""
						if b.TakeoverCard.SessionID != "" || b.TakeoverCard.Kind == "BROWSER" || b.TakeoverCard.PageURL != "" {
							isBrowserCard = true
							browserSessionID = b.TakeoverCard.SessionID
						}
					}
					return b
				})
				if !matchedCard && c.RunState != "TAKEOVER_REQUIRED" {
					return proto.DeltaPatch{}
				}
				if isBrowserCard && browserSessionID == "" {
					browserSessionID = c.BotID
				}
				if c.RunState == "TAKEOVER_REQUIRED" {
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
				}
				c.MessageSeq++
				store.ClearBotConvUnread(&c, foundTopicID, foundSideID, false)
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				okFound = true
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
	if okFound && isBrowserCard && browserSessionID != "" {
		e.StopBrowserScreencastForSession(browserSessionID)
	}
	return okFound
}

func (e *Engine) AcceptTicket(convID, ticketID string) bool {
	var found bool
	var tk proto.BotTicketItem
	var leadBot proto.BotContact
	var convSnap proto.BotConversation
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				for ti := range c.Tickets {
					if c.Tickets[ti].ID == ticketID {
						c.Tickets[ti].Status = "RUNNING"
						c.Tickets[ti].Summary = "正在执行验收"
						tk = c.Tickets[ti]
						found = true
					}
				}
				if !found {
					return proto.DeltaPatch{}
				}
				for _, b := range d.Bots {
					if b.ID == c.BotID {
						leadBot = b
						break
					}
				}
				c.MessageSeq++
				d.BotConversations[i] = c
				convSnap = store.CloneBotConv(c)
				return proto.DeltaPatch{BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
	if !found {
		return false
	}
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
		defer cancel()
		var subs []proto.ProviderSubscription
		var catalog []proto.ModelOption
		e.store.Read(func(d *store.DiskState) {
			subs = store.CloneProviderSubs(d.ProviderSubscriptions)
			catalog = store.CloneModelCatalog(d.ModelCatalog)
		})
		prov, model, _, _, _ := resolveBotConvEngine(leadBot, convSnap, subs, catalog)
		res := providers.RunTurn(ctx, providers.TurnRequest{
			BotID:        leadBot.ID,
			Provider:     prov,
			Model:        model,
			Permission:   "READ_ONLY",
			SystemPrompt: leadBot.SoulPrompt,
			Prompt:       fmt.Sprintf("请对已验收工单「%s」（引擎：%s，摘要：%s）输出简要交付验收确认。", tk.Title, tk.EngineName, tk.Summary),
			Workdir:      gitops.EnsureDirectoryExists(leadBot.WorkspacePath),
			QuickDirect:  true,
		}, providers.StreamCallbacks{})
		summary := truncateOneLine(res.FullText, 64)
		if summary == "" {
			summary = "已验收完成"
		}
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if store.SameBotConversationOwner(d.BotConversations[i], convSnap) {
					c := d.BotConversations[i]
					for ti := range c.Tickets {
						if c.Tickets[ti].ID == ticketID {
							c.Tickets[ti].Status = "DONE"
							c.Tickets[ti].Summary = summary
						}
					}
					if res.FullText != "" {
						botID := leadBot.ID
						mod := leadBot.Model
						tkNowMs := time.Now().UnixMilli()
						if floorMs := store.MaxBotConvBubbleCreatedAtMs(c); floorMs > tkNowMs {
							tkNowMs = floorMs
						}
						c = appendScopedBotBubble(c, nil, nil, proto.BotChatBubble{
							ID:             e.store.NextID("ba_tk"),
							IsFromUser:     false,
							Text:           fmt.Sprintf("**[工单已验收 · %s]**\n\n%s", tk.Title, res.FullText),
							Timestamp:      "刚刚",
							SpeakerBotID:   &botID,
							EngineBadge:    &mod,
							DeliveryStatus: "REPLIED",
							CreatedAtMs:    tkNowMs,
						})
						c.LastTime = "刚刚"
						c.UpdatedAtMs = tkNowMs
						c.OrderSeq = e.store.NextBotOrderSeq()
					}
					c.MessageSeq++
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
			}
			return proto.DeltaPatch{}
		})
	}()
	return true
}

func (e *Engine) ResolveApproval(convID, bubbleID string, approve bool) bool {
	e.mu.Lock()
	ch := e.approvalWaiters[bubbleID]
	delete(e.approvalWaiters, bubbleID)
	hasRemainingApprovals := false
	if sc, ok := e.activeBotScopes[convID]; ok {
		if sc.approvalBubbleIDs != nil {
			delete(sc.approvalBubbleIDs, bubbleID)
			hasRemainingApprovals = len(sc.approvalBubbleIDs) > 0
		}
		e.activeBotScopes[convID] = sc
	}
	e.mu.Unlock()

	decision := "REJECTED"
	if approve && ch != nil {
		decision = "APPROVED"
	}
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				var foundTopicID, foundSideID *string
				c, foundTopicID, foundSideID = mapAllBotBubbles(c, bubbleID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.ApprovalCard != nil {
						b.ApprovalCard.Decision = decision
					}
					return b
				})
				// Keep RUNNING while an active waiter goroutine resumes (or APPROVAL_PAUSED if another
				// parallel group Bot is still awaiting approval); only reset to IDLE if stale.
				if hasRemainingApprovals {
					c.RunState = "APPROVAL_PAUSED"
				} else if ch == nil {
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
				} else if approve {
					c.RunState = "RUNNING"
					setBotLiveExpression(&c, "正在执行…", BotExpression{Emoji: "⚡", Action: "salute_nod"})
				} else {
					c.RunState = "RUNNING"
					setBotLiveExpression(&c, "已拒绝该操作，正在继续…", BotExpression{Emoji: "😅", Action: "awkward_sweat", Eye: "chevron_squeeze"})
				}
				c.MessageSeq++
				store.ClearBotConvUnread(&c, foundTopicID, foundSideID, false)
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	if ch != nil {
		select {
		case ch <- approve:
		default:
		}
		return true
	}
	// No active waiter goroutine; drain any queued prompt now if rejected or expired.
	e.DrainNextQueuedPrompt(convID)
	return !approve
}

// acquireApprovalGate serializes concurrent approval prompts targeting the same bubbleID
// (e.g. parallel tool calls or parallel teammate dispatch sharing one assistant bubble) so
// approvalWaiters[bubbleID] and bubble.ApprovalCard are never silently overwritten.
func (e *Engine) acquireApprovalGate(ctx context.Context, key string) (func(), bool) {
	e.mu.Lock()
	if e.approvalGates == nil {
		e.approvalGates = make(map[string]*approvalGateEntry)
	}
	entry := e.approvalGates[key]
	if entry == nil {
		entry = &approvalGateEntry{ch: make(chan struct{}, 1)}
		e.approvalGates[key] = entry
	}
	entry.refs++
	gateCh := entry.ch
	e.mu.Unlock()

	releaseRef := func() {
		e.mu.Lock()
		entry.refs--
		if entry.refs <= 0 && e.approvalGates[key] == entry {
			delete(e.approvalGates, key)
		}
		e.mu.Unlock()
	}

	select {
	case gateCh <- struct{}{}:
		return func() {
			<-gateCh
			releaseRef()
		}, true
	case <-ctx.Done():
		releaseRef()
		return nil, false
	}
}

// requestBotApproval attaches a live tool-level BotApprovalCard directly to the active bot bubble
// (ONLY invoked when a Bot is explicitly in APPROVAL mode and requests a mutating tool/command).
// Users in FULL_ACCESS / AUTO_EDIT never see approval interruptions.
func (e *Engine) requestBotApproval(
	ctx context.Context,
	convID string,
	topicID, sideID *string,
	bubbleID, botName string,
	r providers.PermissionRequest,
) bool {
	if convID == "" || bubbleID == "" {
		return false
	}
	releaseGate, ok := e.acquireApprovalGate(ctx, bubbleID)
	if !ok {
		return false
	}
	defer releaseGate()
	if ctx.Err() != nil {
		return false
	}
	cardID := e.store.NextID("bappr")
	ch := make(chan bool, 1)
	e.mu.Lock()
	e.approvalWaiters[bubbleID] = ch
	sc := e.activeBotScopes[convID]
	if sc.approvalBubbleIDs == nil {
		sc.approvalBubbleIDs = make(map[string]bool)
	}
	sc.approvalBubbleIDs[bubbleID] = true
	e.activeBotScopes[convID] = sc
	e.mu.Unlock()
	defer func() {
		e.mu.Lock()
		if e.approvalWaiters[bubbleID] == ch {
			delete(e.approvalWaiters, bubbleID)
		}
		if cur, ok := e.activeBotScopes[convID]; ok && cur.approvalBubbleIDs != nil {
			delete(cur.approvalBubbleIDs, bubbleID)
			e.activeBotScopes[convID] = cur
		}
		e.mu.Unlock()
	}()

	title := strings.TrimSpace(r.Title)
	if title == "" {
		title = "允许执行此工具操作"
	}
	risk := strings.TrimSpace(r.Risk)
	if risk == "" {
		risk = "修改文件或执行命令"
	}
	preview := strings.TrimSpace(r.Detail)
	if preview == "" {
		preview = strings.TrimSpace(r.ToolName)
	}
	card := proto.BotApprovalCard{
		ID:             cardID,
		Title:          title,
		HostName:       discovery.DefaultHostName(),
		CommandPreview: truncateOneLine(preview, 120),
		RiskLabel:      risk,
		Decision:       "PENDING",
	}

	var (
		notifySenderID    string
		notifySenderName  = strings.TrimSpace(botName)
		notifyAvatarStyle string
		notifyAvatarColor string
		notifyConvName    string
		notifyIsGroup     bool
	)
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				notifyIsGroup = c.Kind == "GROUP"
				notifyConvName = strings.TrimSpace(c.Title)
				var speakerID string
				c.RunState = "APPROVAL_PAUSED"
				setBotLiveExpression(&c, "等待你确认", BotExpression{Emoji: "✋", Action: "head_tilt_curious", Eye: "wide_surprise"})
				c = mapScopedBotBubbles(c, topicID, sideID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.ID == bubbleID {
						cp := card
						b.ApprovalCard = &cp
						if b.SpeakerBotID != nil && strings.TrimSpace(*b.SpeakerBotID) != "" {
							speakerID = strings.TrimSpace(*b.SpeakerBotID)
						}
					}
					return b
				})
				if speakerID == "" {
					speakerID = strings.TrimSpace(c.BotID)
				}
				var matchedBot *proto.BotContact
				for bi := range d.Bots {
					if speakerID != "" && d.Bots[bi].ID == speakerID {
						matchedBot = &d.Bots[bi]
						break
					}
				}
				if matchedBot == nil && notifySenderName != "" {
					for bi := range d.Bots {
						if strings.EqualFold(strings.TrimSpace(d.Bots[bi].Name), notifySenderName) {
							matchedBot = &d.Bots[bi]
							break
						}
					}
				}
				if matchedBot != nil {
					notifySenderID = matchedBot.ID
					if notifySenderName == "" {
						notifySenderName = matchedBot.Name
					}
					notifyAvatarStyle = matchedBot.AvatarStyle
					notifyAvatarColor = matchedBot.AvatarColor
					if !notifyIsGroup && notifyConvName == "" {
						notifyConvName = matchedBot.Name
					}
				}
				if notifyConvName == "" {
					notifyConvName = notifySenderName
				}
				c.MessageSeq++
				store.BumpBotConvUnread(&c, topicID, sideID)
				c.MessageSeq++
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	var notifyTopicID, notifySideID string
	if topicID != nil {
		notifyTopicID = strings.TrimSpace(*topicID)
	}
	if sideID != nil {
		notifySideID = strings.TrimSpace(*sideID)
	}
	lang := e.store.AppLanguage()
	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:              "approval_required",
			Title:             proto.StripMarkdownForNotification(notifySenderName + i18n.T(lang, " 等待审批", " awaiting approval")),
			Body:              proto.StripMarkdownForNotification(title) + " · " + proto.FormatNotificationText(preview, 70),
			TargetID:          convID,
			TargetType:        "bot",
			SenderID:          notifySenderID,
			SenderName:        proto.StripMarkdownForNotification(notifySenderName),
			SenderAvatarStyle: notifyAvatarStyle,
			SenderAvatarColor: notifyAvatarColor,
			ConversationName:  proto.StripMarkdownForNotification(notifyConvName),
			TopicID:           notifyTopicID,
			SideChatID:        notifySideID,
			BubbleID:          bubbleID,
			IsGroup:           notifyIsGroup,
		},
		TimestampMs: time.Now().UnixMilli(),
	})

	timer := time.NewTimer(10 * time.Minute)
	defer timer.Stop()
	approved := false
	select {
	case approved = <-ch:
	case <-ctx.Done():
	case <-timer.C:
	}

	if approved {
		card.Decision = "APPROVED"
	} else {
		card.Decision = "REJECTED"
	}
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				c = mapScopedBotBubbles(c, topicID, sideID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.ID == bubbleID && b.ApprovalCard != nil && b.ApprovalCard.ID == card.ID {
						cp := card
						b.ApprovalCard = &cp
					}
					return b
				})
				c.MessageSeq++
				d.BotConversations[i] = c
				return proto.DeltaPatch{BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})
	return approved
}

// ResolveBotToolContext looks up live Bot/Conversation/Plugin state for CLI MCP tool calls.
func (e *Engine) ResolveBotToolContext(botID, convID, workdirOverride, permOverride string) (BotToolContext, error) {
	return e.ResolveBotToolContextWithMeta(botID, convID, workdirOverride, permOverride, "", 0)
}

// ResolveBotToolContextWithMeta resolves and clamps CLI MCP Bot tool context against server-stored permissions.
func (e *Engine) ResolveBotToolContextWithMeta(botID, convID, workdirOverride, permOverride, bubbleID string, depth int) (BotToolContext, error) {
	return e.ResolveBotToolContextWithAllowed(botID, convID, workdirOverride, permOverride, bubbleID, depth, nil)
}

// ResolveBotToolContextWithAllowed resolves CLI MCP Bot tool context with an optional allowed-tools whitelist (e.g. Proactive Scout).
func (e *Engine) ResolveBotToolContextWithAllowed(botID, convID, workdirOverride, permOverride, bubbleID string, depth int, allowedTools []string) (BotToolContext, error) {
	snap := e.store.Snapshot()
	var bot proto.BotContact
	for _, b := range snap.Bots {
		if b.ID == botID {
			bot = b
			break
		}
	}
	if bot.ID == "" {
		return BotToolContext{}, fmt.Errorf("未找到 Bot: %s", botID)
	}
	var conv proto.BotConversation
	for _, c := range snap.BotConversations {
		if c.ID == convID {
			conv = c
			break
		}
	}
	// A delegated teammate intentionally operates in the caller's conversation.
	// A root MCP binding must belong to the Bot that created it.
	if convID != "" && (conv.ID == "" || (depth <= 0 && !strings.EqualFold(strings.TrimSpace(conv.Kind), "GROUP") && conv.BotID != bot.ID)) {
		return BotToolContext{}, fmt.Errorf("Bot 会话不存在或归属不匹配")
	}
	botDefaultWD := gitops.EnsureDirectoryExists(bot.WorkspacePath)
	wd := strings.TrimSpace(workdirOverride)
	if wd == "" {
		wd = botDefaultWD
	} else if strings.TrimSpace(bot.WorkspacePath) != "" {
		wd = clampWorkdirWithinConfiguredRoot(wd, botDefaultWD)
	} else {
		wd = gitops.ExpandHome(wd)
	}
	// Compute server-authoritative permission ceiling for this Bot/Conversation; never allow
	// a CLI MCP request parameter to escalate above the configured permission!
	configuredPerm := normalizeBotPermission(bot.Permission)
	if !strings.EqualFold(strings.TrimSpace(conv.Kind), "GROUP") && conv.SessionPermissionOverride != nil && strings.TrimSpace(*conv.SessionPermissionOverride) != "" {
		configuredPerm = normalizeBotPermission(*conv.SessionPermissionOverride)
	}
	if configuredPerm == "" {
		configuredPerm = "AUTO_EDIT"
	}
	reqPerm := normalizeBotPermission(permOverride)
	perm := configuredPerm
	if reqPerm != "" {
		perm = clampPermissionCeiling(reqPerm, configuredPerm)
	}
	if depth < 0 {
		depth = 0
	}
	var topicID, sideID *string
	effectiveBubbleID := strings.TrimSpace(bubbleID)
	if conv.ID != "" {
		var liveScopeBubbleID string
		e.mu.Lock()
		if sc, ok := e.activeBotScopes[conv.ID]; ok && bubbleID != "" {
			topicID = cloneStrPtrLocal(sc.topicID)
			sideID = cloneStrPtrLocal(sc.sideChatID)
			if sc.activeBubbleIDs != nil && bot.ID != "" {
				liveScopeBubbleID = sc.activeBubbleIDs[bot.ID]
			}
			if liveScopeBubbleID == "" {
				liveScopeBubbleID = sc.primaryBubbleID
			}
		} else if bubbleID != "" {
			topicID = cloneStrPtrLocal(conv.ActiveTopicID)
			sideID = cloneStrPtrLocal(conv.ActiveSideChatID)
		}
		e.mu.Unlock()
		if liveScopeBubbleID != "" && effectiveBubbleID != liveScopeBubbleID &&
			(effectiveBubbleID == "" || !convBubbleIsReplying(conv, topicID, sideID, effectiveBubbleID)) {
			effectiveBubbleID = liveScopeBubbleID
		}
	}
	var cleanAllowed []string
	for _, raw := range allowedTools {
		if name := strings.TrimSpace(raw); name != "" {
			cleanAllowed = append(cleanAllowed, name)
		}
	}
	return BotToolContext{
		Bot:          bot,
		Conv:         conv,
		TopicID:      topicID,
		SideChatID:   sideID,
		BubbleID:     effectiveBubbleID,
		Workdir:      wd,
		Permission:   perm,
		Plugins:      snap.Plugins,
		Depth:        depth,
		ViaMCP:       true,
		AllowedTools: cleanAllowed,
	}, nil
}

func convBubbleIsReplying(conv proto.BotConversation, topicID, sideID *string, bubbleID string) bool {
	if bubbleID == "" {
		return false
	}
	b := findScopedBotBubblePtr(&conv, topicID, sideID, bubbleID)
	return b != nil && strings.EqualFold(strings.TrimSpace(b.DeliveryStatus), "REPLYING")
}

func (e *Engine) isActiveBotRun(convID, runID string) bool {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.activeBotRuns[convID] == runID
}

var (
	questionTagRe = regexp.MustCompile(`(?s)<milo_question>\s*(\{.*?\})\s*</milo_question>`)
	takeoverTagRe = regexp.MustCompile(`(?s)<milo_takeover>\s*(\{.*?\})\s*</milo_takeover>`)
)

func extractInteractiveTags(raw string) (cleaned string, qCard *proto.BotQuestionCard, tCard *proto.BotTakeoverCard) {
	cleaned, _, _ = StripMoodTags(raw)
	if m := questionTagRe.FindStringSubmatch(cleaned); len(m) == 2 {
		var q struct {
			Question string   `json:"question"`
			Options  []string `json:"options"`
		}
		if json.Unmarshal([]byte(m[1]), &q) == nil && q.Question != "" {
			qCard = &proto.BotQuestionCard{
				ID:       fmt.Sprintf("qc_%d", time.Now().UnixMilli()),
				Question: q.Question,
				Options:  q.Options,
			}
			cleaned = strings.TrimSpace(strings.Replace(cleaned, m[0], "", 1))
		}
	}
	if m := takeoverTagRe.FindStringSubmatch(cleaned); len(m) == 2 {
		var tk struct {
			Title  string `json:"title"`
			Detail string `json:"detail"`
			URL    string `json:"url"`
		}
		if json.Unmarshal([]byte(m[1]), &tk) == nil && tk.Title != "" {
			tCard = &proto.BotTakeoverCard{
				ID:       fmt.Sprintf("tc_%d", time.Now().UnixMilli()),
				Title:    tk.Title,
				HostName: discovery.DefaultHostName(),
				Detail:   tk.Detail,
				PageURL:  strings.TrimSpace(tk.URL),
			}
			if tCard.PageURL != "" {
				tCard.Kind = "BROWSER"
				tCard.ViewportMode = "MOBILE"
				tCard.ViewportWidth = defaultMobileViewportW
				tCard.ViewportHeight = defaultMobileViewportH
			}
			cleaned = strings.TrimSpace(strings.Replace(cleaned, m[0], "", 1))
		}
	}
	return cleaned, qCard, tCard
}

func (e *Engine) executeBotTurn(
	ctx context.Context,
	cancel context.CancelFunc,
	runID string,
	conv proto.BotConversation,
	leadBot proto.BotContact,
	members []proto.BotContact,
	prompt string,
	uID string,
	bID string,
	attachments []proto.Attachment,
	origTopicID *string,
	origSideID *string,
	replyQuote *proto.BotReplyQuote,
) {
	defer func() {
		if r := recover(); r != nil {
			log.Printf("[orchestrator] PANIC recovered in executeBotTurn(conv=%s): %v\n%s", conv.ID, r, string(debug.Stack()))
			e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
				for i := range d.BotConversations {
					if store.SameBotConversationOwner(d.BotConversations[i], conv) {
						c := d.BotConversations[i]
						c.RunState = "IDLE"
						clearBotLiveExpression(&c)
						settleInterruptedBotBubbles(&c, "", true, "执行异常中断")
						c.MessageSeq++
						d.BotConversations[i] = c
						botDelta := syncBotContactsForConv(d, c)
						return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
					}
				}
				return proto.DeltaPatch{}
			})
		}
		cancel()
		e.mu.Lock()
		if e.activeBotRuns[conv.ID] == runID {
			delete(e.botCancels, conv.ID)
			delete(e.activeBotRuns, conv.ID)
			delete(e.activeBotScopes, conv.ID)
		}
		e.mu.Unlock()
	}()

	handoffSecretPath := e.consumePendingTakeoverHandoff(conv.ID)
	if handoffSecretPath != "" {
		defer func() { _ = os.Remove(handoffSecretPath) }()
		prompt = prompt + "\n\n[系统安全凭证交接：用户已通过端到端加密通道从本机浏览器回传本次授权/登录所需的密钥、回调链接或凭证，内容已保存在本机只读临时文件 `" + handoffSecretPath + "` 中（当前回合结束后自动销毁）。请直接通过文件读取或命令行工具读取该文件完成后续配置与验证，严禁在回复正文中明文打印完整密钥。]"
	}

	if strings.EqualFold(strings.TrimSpace(conv.Kind), "GROUP") {
		e.executeGroupTurn(ctx, runID, conv, members, prompt, uID, attachments, origTopicID, origSideID, replyQuote)
		return
	}

	// Bidirectional sync of SOUL.md / MEMORY.md from disk before assembling prompt.
	if leadBot.ID != "" {
		if refreshed, ok := e.store.SyncBotFilesFromDisk(leadBot.ID); ok {
			leadBot = refreshed
		}
	}

	snapNow := e.store.Snapshot()
	prov, model, eff, perm, fast := resolveBotConvEngine(leadBot, conv, snapNow.ProviderSubscriptions, snapNow.ModelCatalog)

	if !e.isActiveBotRun(conv.ID, runID) || ctx.Err() != nil {
		return
	}

	inSideChat := origSideID != nil && *origSideID != ""
	activeSideID := ""
	activeSideSoul := ""
	activeProviderSessionID := conv.ProviderSessionID
	if inSideChat {
		activeSideID = *origSideID
		for _, sc := range conv.SideChats {
			if sc.ID == activeSideID {
				activeSideSoul = sc.SoulPrompt
				activeProviderSessionID = sc.ProviderSessionID
				break
			}
		}
	}
	// If the last replied Bot bubble came from a different provider in the catalog, drop any
	// stale ProviderSessionID from that earlier provider before invoking the new provider CLI.
	if activeProviderSessionID != "" && prov != "" {
		rawScope := scopedBubbles(conv, origTopicID, origSideID)
		for bi := len(rawScope) - 1; bi >= 0; bi-- {
			b := rawScope[bi]
			if b.IsFromUser || b.ID == bID || b.EngineBadge == nil || strings.TrimSpace(*b.EngineBadge) == "" {
				continue
			}
			badge := strings.TrimSpace(*b.EngineBadge)
			if findCatalogOption(snapNow.ModelCatalog, prov, badge) == nil {
				if prevBadgeProv := inferProviderFromCatalogForModel(snapNow.ModelCatalog, "", badge); prevBadgeProv != "" && !strings.EqualFold(prevBadgeProv, prov) {
					activeProviderSessionID = ""
				}
			}
			break
		}
	}

	workdir := gitops.EnsureDirectoryExists(leadBot.WorkspacePath)
	preTree, _ := gitops.CaptureTurnCheckpointWithMode(ctx, workdir, conv.ID, perm == "READ_ONLY")
	if preTree != "" {
		e.mu.Lock()
		e.lastBotCheckpoints[conv.ID] = botTurnCheckpoint{
			Workdir:  workdir,
			TreeHash: preTree,
			SavedAt:  time.Now(),
		}
		e.mu.Unlock()
	}

	toolCtx := BotToolContext{
		Bot:        leadBot,
		Conv:       conv,
		TopicID:    origTopicID,
		SideChatID: origSideID,
		BubbleID:   bID,
		Workdir:    workdir,
		Permission: perm,
		Plugins:    snapNow.Plugins,
		Depth:      0,
	}
	botByID := make(map[string]proto.BotContact, len(snapNow.Bots))
	for _, bt := range snapNow.Bots {
		botByID[bt.ID] = bt
	}
	rawScope := scopedBubbles(conv, origTopicID, origSideID)
	effectiveQuote := replyQuote
	userTurnText := prompt
	if uID != "" {
		if uBub, ok := findBotBubbleInConv(conv, rawScope, uID); ok {
			if effectiveQuote == nil && uBub.ReplyQuote != nil {
				effectiveQuote = uBub.ReplyQuote
			}
			if strings.TrimSpace(uBub.Text) != "" {
				userTurnText = uBub.Text
			}
		}
	}
	turnPrompt := formatPromptWithReplyQuote(userTurnText, effectiveQuote, conv, rawScope, botByID)

	customTools, toolNames := e.BuildBotToolSpecs(toolCtx)
	authPeers := e.ListAuthorizedTeammates(leadBot, snapNow)
	teammateCards := e.BuildTeammateCapabilityCards(leadBot, snapNow)
	var routingHint *RoutingRecommendation
	var teamIntelBrief string
	if strings.EqualFold(strings.TrimSpace(leadBot.RoleKind), "DISPATCHER") || conv.Kind == "DISPATCHER" {
		rec := e.RecommendTeammatesForTaskWithCards(leadBot, turnPrompt, snapNow, teammateCards)
		routingHint = &rec
		if !inSideChat {
			teamIntelBrief = e.BuildTeamIntelBrief(leadBot, snapNow, 1400)
		}
	}
	memEnabled := e.isPluginEnabled(snapNow.Plugins, "pl_memory")
	var recalled []string
	if !inSideChat && memEnabled {
		recalled = e.RecallRelevantArchiveMemories(leadBot.ID, turnPrompt, 5)
	}
	matchedSkills := e.MatchRelevantSkills(leadBot.ID, turnPrompt, 2)
	sysPrompt := BuildBotSystemContext(BotPromptContext{
		Bot:                  leadBot,
		Conv:                 conv,
		SideChatSoul:         activeSideSoul,
		InSideChat:           inSideChat,
		IsGroup:              false,
		AuthorizedPeers:      authPeers,
		TeammateCards:        teammateCards,
		RoutingHint:          routingHint,
		Plugins:              snapNow.Plugins,
		Workdir:              workdir,
		GitBranch:            gitops.CurrentBranch(workdir),
		EffectivePermission:  perm,
		UserProfileMD:        e.ReadUserProfileMD(),
		RecalledMemories:     recalled,
		TeamIntelBrief:       teamIntelBrief,
		BackgroundReport:     isBotScheduledPrompt(prompt),
		MatchedSkills:        matchedSkills,
		AvailableToolNames:   toolNames,
		EnabledModelsSummary: formatCompactEnabledModelsSummary(e.ListOrchestratorModels()),
		MemoryEnabled:        memEnabled,
		Now:                  time.Now(),
	})

	botIDPtr := &leadBot.ID
	if leadBot.ID == "" {
		botIDPtr = &conv.BotID
	}
	actorBotID := *botIDPtr
	engPtr := &model

	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		if !e.isActiveBotRun(conv.ID, runID) {
			return proto.DeltaPatch{}
		}
		for i := range d.BotConversations {
			if store.SameBotConversationOwner(d.BotConversations[i], conv) {
				c := d.BotConversations[i]
				c.RunState = "RUNNING"
				if c.LiveStatusText == "" {
					setBotLiveExpression(&c, "已读", BotExpression{Emoji: "👀", Action: "perk_up"})
				} else if c.LiveEmoji == "" && c.LiveAction == "" {
					c.LiveEmoji = "👀"
					c.LiveAction = "perk_up"
				}
				if uID != "" {
					c = mapScopedBotBubbles(c, origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
						if b.ID == uID && b.DeliveryStatus != "FAILED" {
							b.DeliveryStatus = "READ"
						}
						return b
					})
				}
				if !containsScopedBubble(c, origTopicID, origSideID, bID) {
					c = appendScopedBotBubble(c, origTopicID, origSideID, proto.BotChatBubble{
						ID:             bID,
						IsFromUser:     false,
						Text:           "",
						Timestamp:      "刚刚",
						SpeakerBotID:   botIDPtr,
						EngineBadge:    engPtr,
						DeliveryStatus: "REPLYING",
						CreatedAtMs:    time.Now().UnixMilli(),
					})
				}
				c.MessageSeq++
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	isActive := func() bool { return e.isActiveBotRun(conv.ID, runID) }
	coal := newBotDeltaCoalescer(e.store, conv.ID, origTopicID, origSideID, bID, isActive)
	thinkCoal := newBotThinkingCoalescer(e.store, conv.ID, origTopicID, origSideID, bID, isActive)
	exprTracker := newBotStreamExpressionTracker()
	var stepsMu sync.Mutex
	var steps []proto.BotProcessStep
	var presenceMu sync.Mutex
	hasText := false
	inToolPhase := false
	hasStepActivity := false
	thinkingMarked := false
	markedEyes := false
	turnDone := false

	longWaitTimer := time.AfterFunc(1200*time.Millisecond, func() {
		presenceMu.Lock()
		if turnDone || hasText || ctx.Err() != nil {
			presenceMu.Unlock()
			return
		}
		needEyes := !markedEyes && uID != "" && actorBotID != ""
		if needEyes {
			markedEyes = true
		}
		needActivity := !hasStepActivity && !thinkingMarked
		if needActivity {
			thinkingMarked = true
		}
		presenceMu.Unlock()
		if !e.isActiveBotRun(conv.ID, runID) {
			return
		}
		if needEyes {
			e.updateUserBubblePresence(conv.ID, origTopicID, origSideID, uID, "READ", actorBotID, "👀", "", nil)
		}
		if needActivity {
			thinkExpr := BotExpression{Emoji: "🤔", Action: "ponder_gaze"}
			emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bID, "正在梳理思路…", "正在思考…", &thinkExpr)
		}
	})
	defer func() {
		presenceMu.Lock()
		turnDone = true
		presenceMu.Unlock()
		longWaitTimer.Stop()
	}()

	historyMsgs := buildBotTurnHistoryMessagesInConv(conv, rawScope, botByID)
	modelPrompt := turnPrompt
	if activeProviderSessionID != "" {
		modelPrompt = formatResumedCLIOutOfBandContext(turnPrompt, effectiveQuote, conv, rawScope, uID, bID, leadBot, botByID)
	}
	botMCP := e.miloBotMCPConfigWithScope(leadBot, conv, workdir, perm, bID, 0)
	extMCP := e.externalMCPServersForPerm(snapNow.Plugins, perm, true)
	var botAttsMu sync.Mutex
	var botTurnAttachments []proto.Attachment
	res := providers.RunTurn(ctx, providers.TurnRequest{
		BotID:              leadBot.ID,
		Provider:           prov,
		Model:              model,
		ReasoningEffort:    eff,
		Permission:         perm,
		FastMode:           fast,
		SystemPrompt:       sysPrompt,
		Prompt:             modelPrompt,
		Messages:           historyMsgs,
		Workdir:            workdir,
		UploadsDir:         e.store.UploadsDir(),
		ProviderSessionID:  activeProviderSessionID,
		Attachments:        attachments,
		AllowFallback:      false,
		MiloMCP:            botMCP,
		ExternalMCPServers: extMCP,
		CustomTools:        customTools,
		ExecuteCustomTool: func(tctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			return e.ExecuteBotTool(tctx, toolCtx, name, rawArgs)
		},
	}, providers.StreamCallbacks{
		OnModelConnected: func() {
			if e.isActiveBotRun(conv.ID, runID) {
				emitBotModelConnected(e.store, conv.ID, origTopicID, origSideID, bID)
			}
		},
		OnAttachment: func(att proto.Attachment) {
			if !e.isActiveBotRun(conv.ID, runID) {
				return
			}
			botAttsMu.Lock()
			botTurnAttachments = providers.DeduplicateAttachments(botTurnAttachments, att)
			botAttsMu.Unlock()
			emitBotBubbleAttachment(e.store, conv.ID, origTopicID, origSideID, bID, att)
		},
		OnTextDelta: func(delta string) {
			if !e.isActiveBotRun(conv.ID, runID) {
				return
			}
			cleanDelta, newExpr := exprTracker.ProcessChunk(delta)
			if cleanDelta != "" || newExpr != nil {
				presenceMu.Lock()
				enteringText := !hasText || inToolPhase
				if cleanDelta != "" || newExpr != nil {
					hasText = true
					inToolPhase = false
				}
				presenceMu.Unlock()
				if enteringText {
					longWaitTimer.Stop()
					emitExpr := BotExpression{Emoji: "⌨️", Action: "typing_groove"}
					if newExpr != nil {
						emitExpr = *newExpr
					} else if prev, ok := exprTracker.LastExpression(); ok {
						emitExpr = prev
					}
					emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bID, "", "正在输入…", &emitExpr)
				} else if newExpr != nil {
					emitBotExpressionOnly(e.store, conv.ID, *newExpr)
				}
			}
			if cleanDelta != "" {
				coal.Append(cleanDelta)
			}
		},
		OnThinkingDelta: func(delta string) {
			if !e.isActiveBotRun(conv.ID, runID) {
				return
			}
			if delta != "" {
				presenceMu.Lock()
				shouldEmitThink := (!hasText || inToolPhase) && !hasStepActivity && !thinkingMarked
				if shouldEmitThink {
					thinkingMarked = true
				}
				presenceMu.Unlock()
				if shouldEmitThink {
					thinkExpr := BotExpression{Emoji: "🧠", Action: "eyes_dart_analyze"}
					emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bID, "正在思考…", "正在思考…", &thinkExpr)
				}
			}
			thinkCoal.Append(delta)
		},
		OnProcessStep: func(st proto.BotProcessStep) {
			if !e.isActiveBotRun(conv.ID, runID) {
				return
			}
			stepsMu.Lock()
			steps = providers.UpsertProcessStep(steps, st)
			stepsMu.Unlock()
			emitBotProcessStep(e.store, conv.ID, origTopicID, origSideID, bID, st)
			humanPhrase, stepExpr := ClassifyBotProcessExpression(st)
			presenceMu.Lock()
			hasStepActivity = true
			inToolPhase = true
			thinkingMarked = false
			needEyes := !markedEyes && uID != "" && actorBotID != ""
			if needEyes {
				markedEyes = true
			}
			presenceMu.Unlock()
			exprTracker.ResetParagraphForToolResume()
			if needEyes {
				e.updateUserBubblePresence(conv.ID, origTopicID, origSideID, uID, "READ", actorBotID, "👀", "", nil)
			}
			emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bID, humanPhrase, humanPhrase, &stepExpr)
		},
		OnSessionBound: func(psid string) {
			e.store.UpdateNoEmit(func(d *store.DiskState) {
				for i := range d.BotConversations {
					if store.SameBotConversationOwner(d.BotConversations[i], conv) {
						if inSideChat {
							for si := range d.BotConversations[i].SideChats {
								if d.BotConversations[i].SideChats[si].ID == activeSideID {
									d.BotConversations[i].SideChats[si].ProviderSessionID = psid
								}
							}
						} else {
							d.BotConversations[i].ProviderSessionID = psid
						}
					}
				}
			})
		},
		OnPermissionRequest: func(pctx context.Context, r providers.PermissionRequest) bool {
			thinkCoal.Flush()
			coal.Flush()
			return e.requestBotApproval(pctx, conv.ID, origTopicID, origSideID, bID, leadBot.Name, r)
		},
	})
	presenceMu.Lock()
	turnDone = true
	presenceMu.Unlock()
	longWaitTimer.Stop()
	if rem := exprTracker.Flush(); rem != "" {
		coal.Append(rem)
	}
	thinkCoal.CloseAndFlush()
	coal.CloseAndFlush()

	if !e.isActiveBotRun(conv.ID, runID) {
		return
	}

	rawFinal := res.FullText
	status := "REPLIED"
	if res.Error != nil {
		if ctx.Err() != nil {
			status = "INTERRUPTED"
			if strings.TrimSpace(rawFinal) == "" {
				rawFinal = "_（已中断生成）_"
			}
		} else {
			status = "FAILED"
			rawFinal = formatTurnStreamFailure(rawFinal, res.Error, "执行失败：")
		}
	}

	finalText, qCard, tCard := extractInteractiveTags(rawFinal)
	finalText, botMdAtts := providers.NormalizeMarkdownLocalMedia(finalText, workdir, e.store.UploadsDir())
	botAttsMu.Lock()
	finalBotAttachments := providers.DeduplicateAttachments(botTurnAttachments, res.Attachments...)
	finalBotAttachments = providers.DeduplicateAttachments(finalBotAttachments, botMdAtts...)
	botAttsMu.Unlock()
	if pendingTk := e.consumePendingBrowserTakeoverForScope(leadBot.ID, conv.ID, bID); pendingTk != nil {
		if tCard == nil {
			tCard = pendingTk
		} else if tCard.PreviewBase64 == "" {
			tCard.Kind = "BROWSER"
			if tCard.SessionID == "" {
				tCard.SessionID = pendingTk.SessionID
			}
			if tCard.PageURL == "" {
				tCard.PageURL = pendingTk.PageURL
			}
			if tCard.PageTitle == "" {
				tCard.PageTitle = pendingTk.PageTitle
			}
			tCard.ViewportMode = pendingTk.ViewportMode
			tCard.ViewportWidth = pendingTk.ViewportWidth
			tCard.ViewportHeight = pendingTk.ViewportHeight
			tCard.PreviewBase64 = pendingTk.PreviewBase64
		}
	} else if tCard != nil {
		tCard = e.enrichTakeoverCardWithBrowser(ctx, leadBot.ID, tCard)
	}
	nextRunState := "IDLE"
	nextLiveStatus := ""
	var nextLiveExpr BotExpression
	if qCard != nil {
		nextRunState = "QUESTION_PENDING"
		nextLiveStatus = "等待你选择"
		nextLiveExpr = BotExpression{Emoji: "❓", Action: "head_tilt_curious"}
	} else if tCard != nil {
		nextRunState = "TAKEOVER_REQUIRED"
		nextLiveStatus = "等待你接管"
		nextLiveExpr = BotExpression{Emoji: "🤝", Action: "wait_peek"}
	}

	recordRunTokenUsage(e.store, res, leadBot.ProviderName, leadBot.Model, prompt, finalText, fast)
	usedBotProv := res.ProviderUsed
	if usedBotProv == "" {
		usedBotProv = prov
	}
	e.schedulePostTurnUsageRefresh(usedBotProv)

	var diffFiles []proto.ProjectDiffFile
	var addN, delN int
	if perm != "READ_ONLY" {
		diffFiles, addN, delN = gitops.ComputeDualDiffs(context.Background(), workdir, preTree)
	}
	var runDiff *proto.BotRunDiffCard
	if len(diffFiles) > 0 && (addN > 0 || delN > 0) {
		runDiff = &proto.BotRunDiffCard{
			Summary: fmt.Sprintf("工作区改动 +%d -%d (%d 个文件)", addN, delN, len(diffFiles)),
			Files:   gitops.ToBotDiffFiles(diffFiles),
		}
	}

	stepsMu.Lock()
	finalSteps := append([]proto.BotProcessStep(nil), steps...)
	stepsMu.Unlock()

	nowDoneMs := time.Now().UnixMilli()
	shouldNotifyUnread := nextRunState == "TAKEOVER_REQUIRED" ||
		(status == "REPLIED" && (strings.TrimSpace(finalText) != "" || len(finalBotAttachments) > 0))
	replyRemoved := false
	published := e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		if !e.isActiveBotRun(conv.ID, runID) {
			return proto.DeltaPatch{}
		}
		for i := range d.BotConversations {
			if store.SameBotConversationOwner(d.BotConversations[i], conv) {
				c := d.BotConversations[i]
				if !containsScopedBubble(c, origTopicID, origSideID, bID) {
					// The original side chat or bubble was removed during inference.
					// Release the run without publishing an unread or notification.
					replyRemoved = true
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
				c.RunState = nextRunState
				if nextRunState == "IDLE" {
					clearBotLiveExpression(&c)
				} else {
					setBotLiveExpression(&c, nextLiveStatus, nextLiveExpr)
				}
				c.LastTime = "刚刚"
				finalBubbleMs := nowDoneMs
				if floorMs := store.MaxBotConvBubbleCreatedAtMs(c); floorMs > finalBubbleMs {
					finalBubbleMs = floorMs
				}
				c.UpdatedAtMs = finalBubbleMs
				c = mapScopedBotBubbles(c, origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
					if b.ID == bID {
						b.Text = finalText
						b.DeliveryStatus = status
						b.ActivityLabel = ""
						if finalBubbleMs > b.CreatedAtMs {
							b.CreatedAtMs = finalBubbleMs
						}
						if strings.TrimSpace(res.ThinkingText) != "" {
							b.ThinkingText = res.ThinkingText
						}
						if res.ModelUsed != "" {
							mUsed := res.ModelUsed
							b.EngineBadge = &mUsed
						}
						if len(finalSteps) > 0 {
							mergedSteps := append([]proto.BotProcessStep(nil), b.ProcessSteps...)
							for _, st := range finalSteps {
								mergedSteps = providers.UpsertProcessStep(mergedSteps, st)
							}
							b.ProcessSteps = settleRunningSteps(mergedSteps, ctx.Err() != nil)
						} else if len(b.ProcessSteps) > 0 {
							b.ProcessSteps = settleRunningSteps(b.ProcessSteps, ctx.Err() != nil)
						}
						if len(finalBotAttachments) > 0 {
							b.Attachments = providers.DeduplicateAttachments(b.Attachments, finalBotAttachments...)
						}
						if runDiff != nil {
							b.RunDiffCard = runDiff
						}
						if qCard != nil {
							b.QuestionCard = qCard
						}
						if tCard != nil {
							b.TakeoverCard = tCard
						}
					} else if uID != "" && b.ID == uID {
						if b.DeliveryStatus == "SENT" || b.DeliveryStatus == "SENDING" {
							b.DeliveryStatus = "READ"
						}
						if len(b.Reactions) > 0 {
							b.Reactions = clearAutoBotReactions(b.Reactions, "")
						}
					}
					return b
				})
				store.SanitizeBotConvReplayDuplicates(&c)
				if shouldNotifyUnread {
					store.BumpBotConvUnread(&c, origTopicID, origSideID)
				}
				c.MessageSeq++
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	if published.BotConv == nil {
		return
	}
	if replyRemoved {
		e.DrainNextQueuedPrompt(conv.ID)
		return
	}
	// Async semantic LLM memory reflection into MEMORY.md + USER.md (never from Side Chats!)
	if !inSideChat && !isBotScheduledPrompt(prompt) && leadBot.AutoUpdateMemory && e.isPluginEnabled(snapNow.Plugins, "pl_memory") && status == "REPLIED" && strings.TrimSpace(prompt) != "" {
		bIDForReflect, pForReflect, fForReflect := leadBot.ID, prompt, finalText
		e.spawnBackground(func(_ context.Context) {
			e.reflectBotTurn(bIDForReflect, pForReflect, fForReflect)
		})
	}

	if shouldNotifyUnread {
		lang := e.store.AppLanguage()
		notifyKind := "task_complete"
		notifyTitle := leadBot.Name + i18n.T(lang, " 已回复", " replied")
		if nextRunState == "TAKEOVER_REQUIRED" {
			notifyKind = "approval_required"
			notifyTitle = leadBot.Name + i18n.T(lang, " 需要你接管", " needs your takeover")
		}
		var notifyTopicID, notifySideID string
		if origTopicID != nil {
			notifyTopicID = strings.TrimSpace(*origTopicID)
		}
		if origSideID != nil {
			notifySideID = strings.TrimSpace(*origSideID)
		}
		notifyBody := proto.FormatNotificationText(finalText, 90)
		if notifyBody == "" && len(finalBotAttachments) > 0 {
			notifyBody = i18n.T(lang, "[附件]", "[Attachment]")
		}
		e.store.BroadcastEnvelope(proto.RpcEnvelope{
			Type: proto.EventNotify,
			Notify: &proto.NotifyEvent{
				Kind:              notifyKind,
				Title:             proto.StripMarkdownForNotification(notifyTitle),
				Body:              notifyBody,
				TargetID:          conv.ID,
				TargetType:        "bot",
				SenderID:          leadBot.ID,
				SenderName:        proto.StripMarkdownForNotification(leadBot.Name),
				SenderAvatarStyle: leadBot.AvatarStyle,
				SenderAvatarColor: leadBot.AvatarColor,
				ConversationName:  proto.StripMarkdownForNotification(leadBot.Name),
				TopicID:           notifyTopicID,
				SideChatID:        notifySideID,
				BubbleID:          bID,
				IsGroup:           false,
			},
			TimestampMs: nowDoneMs,
		})
	}

	e.DrainNextQueuedPrompt(conv.ID)
}

func (e *Engine) executeGroupTurn(
	ctx context.Context,
	runID string,
	conv proto.BotConversation,
	members []proto.BotContact,
	prompt string,
	uID string,
	attachments []proto.Attachment,
	origTopicID *string,
	origSideID *string,
	replyQuote *proto.BotReplyQuote,
) {
	defer func() {
		if r := recover(); r != nil {
			log.Printf("[orchestrator] PANIC recovered in executeGroupTurn(conv=%s): %v\n%s", conv.ID, r, string(debug.Stack()))
			e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
				for i := range d.BotConversations {
					if d.BotConversations[i].ID == conv.ID {
						c := d.BotConversations[i]
						c.RunState = "IDLE"
						clearBotLiveExpression(&c)
						settleInterruptedBotBubbles(&c, "", true, "执行异常中断")
						c.MessageSeq++
						d.BotConversations[i] = c
						botDelta := syncBotContactsForConv(d, c)
						return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
					}
				}
				return proto.DeltaPatch{}
			})
		}
	}()
	if len(members) == 0 {
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == conv.ID {
					c := d.BotConversations[i]
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
					c.MessageSeq++
					d.BotConversations[i] = c
					botDelta := syncBotContactsForConv(d, c)
					cp := store.CloneBotConv(c)
					return proto.DeltaPatch{Bot: botDelta, BotConv: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
		e.DrainNextQueuedPrompt(conv.ID)
		return
	}
	mentionAll := strings.Contains(prompt, "@全体")
	lowerPrompt := strings.ToLower(prompt)
	var mentioned []proto.BotContact
	for _, m := range members {
		nameHit := strings.TrimSpace(m.Name) != "" && strings.Contains(prompt, "@"+strings.TrimSpace(m.Name))
		handleHit := matchesBotHandleMention(lowerPrompt, m.Handle)
		if mentionAll || nameHit || handleHit {
			mentioned = append(mentioned, m)
		}
	}

	targets := members
	switch conv.DiscussionMode {
	case "MENTION_ONLY":
		if len(mentioned) == 0 {
			e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
				for i := range d.BotConversations {
					if d.BotConversations[i].ID == conv.ID {
						c := d.BotConversations[i]
						c.RunState = "IDLE"
						clearBotLiveExpression(&c)
						c.MessageSeq++
						d.BotConversations[i] = c
						botDelta := syncBotContactsForConv(d, c)
						cp := store.CloneBotConv(c)
						return proto.DeltaPatch{Bot: botDelta, BotConv: &cp}
					}
				}
				return proto.DeltaPatch{}
			})
			e.DrainNextQueuedPrompt(conv.ID)
			return
		}
		targets = mentioned
	case "PARALLEL":
		if len(mentioned) > 0 {
			targets = mentioned
		}
	}

	initialGroupStatus := ""
	if len(targets) == 1 {
		initialGroupStatus = targets[0].Name + " 已读"
	} else if len(targets) == 2 {
		initialGroupStatus = targets[0].Name + "、" + targets[1].Name + " 正在思考…"
	} else if len(targets) > 2 {
		initialGroupStatus = fmt.Sprintf("%d 位队友正在思考…", len(targets))
	}
	e.updateUserBubblePresence(conv.ID, origTopicID, origSideID, uID, "READ", "", "", "", &initialGroupStatus)
	if len(targets) == 1 {
		emitBotExpressionOnly(e.store, conv.ID, BotExpression{Emoji: "👀", Action: "perk_up"})
	} else {
		emitBotExpressionOnly(e.store, conv.ID, BotExpression{Emoji: "🤝", Action: "dispatch_conduct"})
	}

	snapNow := e.store.Snapshot()
	botByID := make(map[string]proto.BotContact, len(snapNow.Bots))
	for _, b := range snapNow.Bots {
		botByID[b.ID] = b
	}
	memEnabled := e.isPluginEnabled(snapNow.Plugins, "pl_memory")
	scopedRawBubbles := scopedBubbles(conv, origTopicID, origSideID)
	groupQuote := replyQuote
	groupUserText := prompt
	if uID != "" {
		if uBub, ok := findBotBubbleInConv(conv, scopedRawBubbles, uID); ok {
			if groupQuote == nil && uBub.ReplyQuote != nil {
				groupQuote = uBub.ReplyQuote
			}
			if strings.TrimSpace(uBub.Text) != "" {
				groupUserText = uBub.Text
			}
		}
	}
	turnPrompt := formatPromptWithReplyQuote(groupUserText, groupQuote, conv, scopedRawBubbles, botByID)
	modelsSummary := formatCompactEnabledModelsSummary(e.ListOrchestratorModels())

	var groupOutcomeMu sync.Mutex
	groupHasConclusion := false
	groupHasTakeover := false
	groupHasQuestion := false
	var lastSpeakerBot *proto.BotContact
	var lastSpeakerBubbleID string
	var lastSpeakerText string
	var takeoverSpeakerBot *proto.BotContact
	var takeoverBubbleID string
	var takeoverText string
	isActive := func() bool { return e.isActiveBotRun(conv.ID, runID) }

	runOne := func(m proto.BotContact, pText string) string {
		if ctx.Err() != nil || !e.isActiveBotRun(conv.ID, runID) {
			return ""
		}
		if refreshed, ok := e.store.SyncBotFilesFromDisk(m.ID); ok {
			m = refreshed
		} else if latest, ok := botByID[m.ID]; ok {
			m = latest
		}
		prov, model, eff, perm, fast := resolveBotDefaultEngine(m, snapNow.ProviderSubscriptions, snapNow.ModelCatalog)
		bid := e.store.NextID("ba")
		mID := m.ID
		eng := model
		e.mu.Lock()
		if sc, ok := e.activeBotScopes[conv.ID]; ok {
			if sc.activeBubbleIDs == nil {
				sc.activeBubbleIDs = make(map[string]string)
			}
			sc.activeBubbleIDs[mID] = bid
			sc.primaryBubbleID = bid
			e.activeBotScopes[conv.ID] = sc
		}
		e.mu.Unlock()
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			if !e.isActiveBotRun(conv.ID, runID) {
				return proto.DeltaPatch{}
			}
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == conv.ID {
					c := appendScopedBotBubble(d.BotConversations[i], origTopicID, origSideID, proto.BotChatBubble{
						ID:             bid,
						IsFromUser:     false,
						Text:           "",
						Timestamp:      "刚刚",
						SpeakerBotID:   &mID,
						EngineBadge:    &eng,
						DeliveryStatus: "REPLYING",
						CreatedAtMs:    time.Now().UnixMilli(),
					})
					if conv.DiscussionMode == "ROUNDTABLE" || len(targets) == 1 {
						setBotLiveExpression(&c, m.Name+" 已读", BotExpression{Emoji: "👀", Action: "perk_up"})
					}
					c.MessageSeq++
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
			}
			return proto.DeltaPatch{}
		})
		coal := newBotDeltaCoalescer(e.store, conv.ID, origTopicID, origSideID, bid, isActive)
		thinkCoal := newBotThinkingCoalescer(e.store, conv.ID, origTopicID, origSideID, bid, isActive)
		memberExprTracker := newBotStreamExpressionTracker()
		var stepsMu sync.Mutex
		var steps []proto.BotProcessStep
		var memberMu sync.Mutex
		memberHasText := false
		memberInTool := false
		memberThinkMarked := false

		workdir := gitops.EnsureDirectoryExists(m.WorkspacePath)
		toolCtx := BotToolContext{
			Bot:        m,
			Conv:       conv,
			TopicID:    origTopicID,
			SideChatID: origSideID,
			BubbleID:   bid,
			Workdir:    workdir,
			Permission: perm,
			Plugins:    snapNow.Plugins,
			Depth:      0,
		}
		customTools, toolNames := e.BuildBotToolSpecs(toolCtx)
		var recalled []string
		if memEnabled {
			recalled = e.RecallRelevantArchiveMemories(m.ID, pText, 4)
		}
		groupCards := e.BuildTeammateCapabilityCards(m, snapNow)
		var groupRoutingHint *RoutingRecommendation
		var groupTeamIntel string
		if strings.EqualFold(strings.TrimSpace(m.RoleKind), "DISPATCHER") {
			rec := e.RecommendTeammatesForTaskWithCards(m, pText, snapNow, groupCards)
			groupRoutingHint = &rec
			groupTeamIntel = e.BuildTeamIntelBrief(m, snapNow, 1200)
		}
		sysPrompt := BuildBotSystemContext(BotPromptContext{
			Bot:                  m,
			Conv:                 conv,
			IsGroup:              true,
			GroupMembers:         members,
			AuthorizedPeers:      e.ListAuthorizedTeammates(m, snapNow),
			TeammateCards:        groupCards,
			RoutingHint:          groupRoutingHint,
			Plugins:              snapNow.Plugins,
			Workdir:              workdir,
			GitBranch:            gitops.CurrentBranch(workdir),
			EffectivePermission:  perm,
			UserProfileMD:        e.ReadUserProfileMD(),
			RecalledMemories:     recalled,
			TeamIntelBrief:       groupTeamIntel,
			MatchedSkills:        e.MatchRelevantSkills(m.ID, pText, 2),
			AvailableToolNames:   toolNames,
			EnabledModelsSummary: modelsSummary,
			MemoryEnabled:        memEnabled,
			Now:                  time.Now(),
		})
		historyMsgs := buildBotTurnHistoryMessagesForBotInConv(conv, scopedRawBubbles, m.ID, botByID, true)
		var grpAttsMu sync.Mutex
		var grpTurnAttachments []proto.Attachment

		res := providers.RunTurn(ctx, providers.TurnRequest{
			BotID:              m.ID,
			Provider:           prov,
			Model:              model,
			ReasoningEffort:    eff,
			Permission:         perm,
			FastMode:           fast,
			SystemPrompt:       sysPrompt,
			Prompt:             pText,
			Messages:           historyMsgs,
			Workdir:            workdir,
			UploadsDir:         e.store.UploadsDir(),
			Attachments:        attachments,
			AllowFallback:      false,
			MiloMCP:            e.miloBotMCPConfigWithScope(m, conv, workdir, perm, bid, 0),
			ExternalMCPServers: e.externalMCPServersForPerm(snapNow.Plugins, perm, true),
			CustomTools:        customTools,
			ExecuteCustomTool: func(tctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
				return e.ExecuteBotTool(tctx, toolCtx, name, rawArgs)
			},
		}, providers.StreamCallbacks{
			OnModelConnected: func() {
				if e.isActiveBotRun(conv.ID, runID) {
					emitBotModelConnected(e.store, conv.ID, origTopicID, origSideID, bid)
				}
			},
			OnAttachment: func(att proto.Attachment) {
				if !e.isActiveBotRun(conv.ID, runID) {
					return
				}
				grpAttsMu.Lock()
				grpTurnAttachments = providers.DeduplicateAttachments(grpTurnAttachments, att)
				grpAttsMu.Unlock()
				emitBotBubbleAttachment(e.store, conv.ID, origTopicID, origSideID, bid, att)
			},
			OnTextDelta: func(d string) {
				if !e.isActiveBotRun(conv.ID, runID) {
					return
				}
				cleanDelta, newExpr := memberExprTracker.ProcessChunk(d)
				if cleanDelta != "" || newExpr != nil {
					memberMu.Lock()
					entering := !memberHasText || memberInTool
					memberHasText = true
					memberInTool = false
					memberMu.Unlock()
					if entering {
						emitExpr := BotExpression{Emoji: "⌨️", Action: "typing_groove"}
						if newExpr != nil {
							emitExpr = *newExpr
						} else if prev, ok := memberExprTracker.LastExpression(); ok {
							emitExpr = prev
						}
						emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bid, "", m.Name+" 正在输入…", &emitExpr)
					} else if newExpr != nil {
						emitBotExpressionOnly(e.store, conv.ID, *newExpr)
					}
				}
				if cleanDelta != "" {
					coal.Append(cleanDelta)
				}
			},
			OnThinkingDelta: func(d string) {
				if !e.isActiveBotRun(conv.ID, runID) {
					return
				}
				if d != "" {
					memberMu.Lock()
					shouldMark := (!memberHasText || memberInTool) && !memberThinkMarked
					if shouldMark {
						memberThinkMarked = true
					}
					memberMu.Unlock()
					if shouldMark {
						thinkExpr := BotExpression{Emoji: "🧠", Action: "eyes_dart_analyze"}
						emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bid, "正在思考…", m.Name+" 正在思考…", &thinkExpr)
					}
				}
				thinkCoal.Append(d)
			},
			OnProcessStep: func(st proto.BotProcessStep) {
				if !e.isActiveBotRun(conv.ID, runID) {
					return
				}
				stepsMu.Lock()
				steps = providers.UpsertProcessStep(steps, st)
				stepsMu.Unlock()
				emitBotProcessStep(e.store, conv.ID, origTopicID, origSideID, bid, st)
				phrase, stepExpr := ClassifyBotProcessExpression(st)
				memberMu.Lock()
				memberInTool = true
				memberThinkMarked = false
				memberMu.Unlock()
				memberExprTracker.ResetParagraphForToolResume()
				emitBotActivityWithExpr(e.store, conv.ID, origTopicID, origSideID, bid, phrase, m.Name+" "+phrase, &stepExpr)
			},
			OnPermissionRequest: func(pctx context.Context, r providers.PermissionRequest) bool {
				thinkCoal.Flush()
				coal.Flush()
				return e.requestBotApproval(pctx, conv.ID, origTopicID, origSideID, bid, m.Name, r)
			},
		})
		if rem := memberExprTracker.Flush(); rem != "" {
			coal.Append(rem)
		}
		thinkCoal.CloseAndFlush()
		coal.CloseAndFlush()
		if !e.isActiveBotRun(conv.ID, runID) {
			return ""
		}
		out := res.FullText
		status := "REPLIED"
		if ctx.Err() != nil {
			status = "INTERRUPTED"
			if strings.TrimSpace(out) == "" {
				out = "_（已中断生成）_"
			}
		} else if res.Error != nil {
			status = "FAILED"
			out = formatTurnStreamFailure(out, res.Error, "")
		}
		cleanedOut, qCard, tCard := extractInteractiveTags(out)
		cleanedOut, grpMdAtts := providers.NormalizeMarkdownLocalMedia(cleanedOut, workdir, e.store.UploadsDir())
		grpAttsMu.Lock()
		finalGrpAttachments := providers.DeduplicateAttachments(grpTurnAttachments, res.Attachments...)
		finalGrpAttachments = providers.DeduplicateAttachments(finalGrpAttachments, grpMdAtts...)
		grpAttsMu.Unlock()
		if pendingTk := e.consumePendingBrowserTakeoverForScope(m.ID, conv.ID, bid); pendingTk != nil {
			if tCard == nil {
				tCard = pendingTk
			} else if tCard.PreviewBase64 == "" {
				tCard.Kind = "BROWSER"
				if tCard.SessionID == "" {
					tCard.SessionID = pendingTk.SessionID
				}
				if tCard.PageURL == "" {
					tCard.PageURL = pendingTk.PageURL
				}
				if tCard.PageTitle == "" {
					tCard.PageTitle = pendingTk.PageTitle
				}
				tCard.ViewportMode = pendingTk.ViewportMode
				tCard.ViewportWidth = pendingTk.ViewportWidth
				tCard.ViewportHeight = pendingTk.ViewportHeight
				tCard.PreviewBase64 = pendingTk.PreviewBase64
			}
		} else if tCard != nil {
			tCard = e.enrichTakeoverCardWithBrowser(ctx, m.ID, tCard)
		}
		stepsMu.Lock()
		finalSteps := append([]proto.BotProcessStep(nil), steps...)
		stepsMu.Unlock()
		recordRunTokenUsage(e.store, res, prov, model, pText, cleanedOut, fast)
		grpDoneMs := time.Now().UnixMilli()
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			if !e.isActiveBotRun(conv.ID, runID) {
				return proto.DeltaPatch{}
			}
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == conv.ID {
					finalGrpMs := grpDoneMs
					if floorMs := store.MaxBotConvBubbleCreatedAtMs(d.BotConversations[i]); floorMs > finalGrpMs {
						finalGrpMs = floorMs
					}
					c := mapScopedBotBubbles(d.BotConversations[i], origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
						if b.ID == bid {
							b.Text = cleanedOut
							b.DeliveryStatus = status
							b.ActivityLabel = ""
							if finalGrpMs > b.CreatedAtMs {
								b.CreatedAtMs = finalGrpMs
							}
							if strings.TrimSpace(res.ThinkingText) != "" {
								b.ThinkingText = res.ThinkingText
							}
							if strings.TrimSpace(res.ModelUsed) != "" {
								mUsed := strings.TrimSpace(res.ModelUsed)
								b.EngineBadge = &mUsed
							}
							if len(finalSteps) > 0 {
								mergedSteps := append([]proto.BotProcessStep(nil), b.ProcessSteps...)
								for _, st := range finalSteps {
									mergedSteps = providers.UpsertProcessStep(mergedSteps, st)
								}
								b.ProcessSteps = settleRunningSteps(mergedSteps, ctx.Err() != nil)
							} else if len(b.ProcessSteps) > 0 {
								b.ProcessSteps = settleRunningSteps(b.ProcessSteps, ctx.Err() != nil)
							}
							if len(finalGrpAttachments) > 0 {
								b.Attachments = providers.DeduplicateAttachments(b.Attachments, finalGrpAttachments...)
							}
							if qCard != nil {
								b.QuestionCard = qCard
							}
							if tCard != nil {
								b.TakeoverCard = tCard
							}
						}
						return b
					})
					c.LastTime = "刚刚"
					c.UpdatedAtMs = finalGrpMs
					c.MessageSeq++
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
			}
			return proto.DeltaPatch{}
		})
		if status == "REPLIED" && (strings.TrimSpace(cleanedOut) != "" || len(finalGrpAttachments) > 0) {
			groupOutcomeMu.Lock()
			groupHasConclusion = true
			botCopy := m
			lastSpeakerBot = &botCopy
			lastSpeakerBubbleID = bid
			lastSpeakerText = cleanedOut
			if strings.TrimSpace(lastSpeakerText) == "" && len(finalGrpAttachments) > 0 {
				lastSpeakerText = i18n.T(e.store.AppLanguage(), "[附件]", "[Attachment]")
			}
			groupOutcomeMu.Unlock()
		}
		if qCard != nil {
			groupOutcomeMu.Lock()
			groupHasQuestion = true
			if lastSpeakerBot == nil {
				botCopy := m
				lastSpeakerBot = &botCopy
				lastSpeakerBubbleID = bid
				lastSpeakerText = cleanedOut
				if strings.TrimSpace(lastSpeakerText) == "" {
					lastSpeakerText = qCard.Question
				}
			}
			groupOutcomeMu.Unlock()
		}
		if tCard != nil {
			groupOutcomeMu.Lock()
			groupHasTakeover = true
			botCopy := m
			takeoverSpeakerBot = &botCopy
			takeoverBubbleID = bid
			takeoverText = cleanedOut
			if strings.TrimSpace(takeoverText) == "" {
				takeoverText = tCard.Title
			}
			groupOutcomeMu.Unlock()
		}
		if status == "REPLIED" && m.AutoUpdateMemory && memEnabled {
			mIDForReflect, pForReflect, outForReflect := m.ID, pText, cleanedOut
			e.spawnBackground(func(_ context.Context) {
				e.reflectBotTurn(mIDForReflect, pForReflect, outForReflect)
			})
		}
		return cleanedOut
	}

	var combinedAnswers []string
	if conv.DiscussionMode == "ROUNDTABLE" {
		var prior strings.Builder
		for idx, m := range targets {
			if ctx.Err() != nil || !e.isActiveBotRun(conv.ID, runID) {
				return
			}
			pText := turnPrompt
			if idx > 0 {
				pText = fmt.Sprintf("前序成员讨论：\n%s\n\n请接力回应：%s", prior.String(), turnPrompt)
			}
			ans := runOne(m, pText)
			combinedAnswers = append(combinedAnswers, ans)
			fmt.Fprintf(&prior, "- %s (%s): %s\n", m.Name, m.Handle, truncateOneLine(ans, 600))
		}
	} else {
		var wg sync.WaitGroup
		var mu sync.Mutex
		var blindNotes []string
		for _, m := range targets {
			wg.Add(1)
			go func(bot proto.BotContact) {
				defer wg.Done()
				ans := runOne(bot, turnPrompt)
				if ans == "" && (ctx.Err() != nil || !e.isActiveBotRun(conv.ID, runID)) {
					return
				}
				mu.Lock()
				blindNotes = append(blindNotes, fmt.Sprintf("%s (%s): %s", bot.Name, bot.Handle, truncateOneLine(ans, 600)))
				combinedAnswers = append(combinedAnswers, ans)
				mu.Unlock()
			}(m)
		}
		wg.Wait()
		if ctx.Err() != nil || !e.isActiveBotRun(conv.ID, runID) {
			return
		}
		if conv.DiscussionMode == "BLIND_REVIEW" && len(targets) >= 2 {
			runOne(targets[0], fmt.Sprintf("盲评结果已汇总：\n%s\n\n请输出最终交叉复核与分歧收敛建议。", strings.Join(blindNotes, "\n")))
		}
	}

	if ctx.Err() != nil || !e.isActiveBotRun(conv.ID, runID) {
		return
	}

	// Peer @handle autonomous handoff (up to 3 hops among authorized group members with loop guard)
	if len(targets) == 1 && len(combinedAnswers) == 1 {
		visited := map[string]bool{targets[0].ID: true}
		curLead := targets[0]
		curAns := combinedAnswers[0]
		for hop := 0; hop < 3; hop++ {
			if ctx.Err() != nil || !e.isActiveBotRun(conv.ID, runID) {
				break
			}
			ansLower := strings.ToLower(curAns)
			var nextPeer *proto.BotContact
			for i := range members {
				peer := members[i]
				if visited[peer.ID] || peer.Handle == "" {
					continue
				}
				allowed := len(curLead.AuthorizedPeerIDs) == 0
				for _, pid := range curLead.AuthorizedPeerIDs {
					if pid == peer.ID {
						allowed = true
						break
					}
				}
				if allowed && matchesBotHandleMention(ansLower, peer.Handle) {
					pCopy := peer
					nextPeer = &pCopy
					break
				}
			}
			if nextPeer == nil {
				break
			}
			visited[nextPeer.ID] = true
			curAns = runOne(*nextPeer, fmt.Sprintf("@%s (%s) 向你交接：\n%s\n\n原始需求：%s", curLead.Name, curLead.Handle, truncateOneLine(curAns, 800), turnPrompt))
			curLead = *nextPeer
		}
	}

	if !e.isActiveBotRun(conv.ID, runID) {
		return
	}

	groupOutcomeMu.Lock()
	shouldBumpGroupUnread := groupHasConclusion || groupHasTakeover || groupHasQuestion
	needGroupTakeover := groupHasTakeover
	needGroupQuestion := groupHasQuestion
	notifySpeaker := lastSpeakerBot
	notifyBubbleID := lastSpeakerBubbleID
	notifyRawText := lastSpeakerText
	if needGroupTakeover && takeoverSpeakerBot != nil {
		notifySpeaker = takeoverSpeakerBot
		notifyBubbleID = takeoverBubbleID
		notifyRawText = takeoverText
	}
	groupOutcomeMu.Unlock()
	if notifySpeaker != nil {
		e.schedulePostTurnUsageRefresh(notifySpeaker.ProviderName)
	}

	var latestGroupTitle = strings.TrimSpace(conv.Title)
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		if !e.isActiveBotRun(conv.ID, runID) {
			return proto.DeltaPatch{}
		}
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == conv.ID {
				c := d.BotConversations[i]
				if strings.TrimSpace(c.Title) != "" {
					latestGroupTitle = strings.TrimSpace(c.Title)
				}
				if needGroupTakeover {
					c.RunState = "TAKEOVER_REQUIRED"
					setBotLiveExpression(&c, "等待你接管", BotExpression{Emoji: "🤝", Action: "wait_peek"})
				} else if needGroupQuestion {
					c.RunState = "QUESTION_PENDING"
					setBotLiveExpression(&c, "等待你选择", BotExpression{Emoji: "❓", Action: "head_tilt_curious"})
				} else {
					c.RunState = "IDLE"
					clearBotLiveExpression(&c)
				}
				if uID != "" {
					c = mapScopedBotBubbles(c, origTopicID, origSideID, func(b proto.BotChatBubble) proto.BotChatBubble {
						if b.ID == uID && len(b.Reactions) > 0 {
							b.Reactions = clearAutoBotReactions(b.Reactions, "")
						}
						return b
					})
				}
				if shouldBumpGroupUnread {
					store.BumpBotConvUnread(&c, origTopicID, origSideID)
				}
				c.MessageSeq++
				d.BotConversations[i] = c
				botDelta := syncBotContactsForConv(d, c)
				return proto.DeltaPatch{Bot: botDelta, BotConv: &c}
			}
		}
		return proto.DeltaPatch{}
	})

	if shouldBumpGroupUnread && notifySpeaker != nil {
		lang := e.store.AppLanguage()
		notifyKind := "task_complete"
		groupTitle := latestGroupTitle
		if groupTitle == "" {
			groupTitle = notifySpeaker.Name
		}
		notifyTitle := groupTitle
		if needGroupTakeover {
			notifyKind = "approval_required"
			notifyTitle = notifySpeaker.Name + i18n.T(lang, " 需要你接管", " needs your takeover")
		}
		var notifyTopicID, notifySideID string
		if origTopicID != nil {
			notifyTopicID = strings.TrimSpace(*origTopicID)
		}
		if origSideID != nil {
			notifySideID = strings.TrimSpace(*origSideID)
		}
		bodyPreview := proto.FormatNotificationText(notifyRawText, 90)
		if !needGroupTakeover && notifySpeaker.Name != "" && bodyPreview != "" {
			bodyPreview = notifySpeaker.Name + i18n.T(lang, "：", ": ") + bodyPreview
		}
		e.store.BroadcastEnvelope(proto.RpcEnvelope{
			Type: proto.EventNotify,
			Notify: &proto.NotifyEvent{
				Kind:              notifyKind,
				Title:             proto.StripMarkdownForNotification(notifyTitle),
				Body:              bodyPreview,
				TargetID:          conv.ID,
				TargetType:        "bot",
				SenderID:          notifySpeaker.ID,
				SenderName:        proto.StripMarkdownForNotification(notifySpeaker.Name),
				SenderAvatarStyle: notifySpeaker.AvatarStyle,
				SenderAvatarColor: notifySpeaker.AvatarColor,
				ConversationName:  proto.StripMarkdownForNotification(groupTitle),
				TopicID:           notifyTopicID,
				SideChatID:        notifySideID,
				BubbleID:          notifyBubbleID,
				IsGroup:           true,
			},
			TimestampMs: time.Now().UnixMilli(),
		})
	}

	e.DrainNextQueuedPrompt(conv.ID)
}

func (e *Engine) DrainNextQueuedPrompt(convID string) bool {
	var next *proto.BotQueuedPrompt
	var owner string
	var found bool
	e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				c := d.BotConversations[i]
				if c.RunState == "RUNNING" || c.RunState == "APPROVAL_PAUSED" || c.RunState == "TAKEOVER_REQUIRED" || c.RunState == "QUESTION_PENDING" {
					return proto.DeltaPatch{}
				}
				for qi, q := range c.QueuedPrompts {
					if !q.IsLockedDispatched {
						cpQ := q
						if c.Kind != "GROUP" {
							owner = c.BotID
						}
						next = &cpQ
						c.QueuedPrompts = append(c.QueuedPrompts[:qi], c.QueuedPrompts[qi+1:]...)
						if q.BubbleID != nil {
							c = removeScopedBubble(c, q.TopicID, q.SideChatID, *q.BubbleID)
						}
						c.MessageSeq++
						d.BotConversations[i] = c
						found = true
						return proto.DeltaPatch{BotConv: &c}
					}
				}
			}
		}
		return proto.DeltaPatch{}
	})
	if !found || next == nil {
		return false
	}
	e.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: convID,
		pinnedScope:    true,
		expectedBotID:  owner,
		TopicID:        next.TopicID,
		SideChatID:     next.SideChatID,
		Text:           next.Text,
		Attachments:    next.Attachments,
		ReplyQuote:     next.ReplyQuote,
	})
	return true
}

// ---------- Scheduler ----------

func (e *Engine) runSchedulerLoop(ctx context.Context) {
	ticker := time.NewTicker(15 * time.Second)
	defer ticker.Stop()
	lastUsageRefresh := time.Now()
	for {
		select {
		case <-ctx.Done():
			return
		case now := <-ticker.C:
			e.tickSchedules(now)
			if now.Sub(lastUsageRefresh) >= 2*time.Minute {
				lastUsageRefresh = now
				go func() {
					pctx, cancel := context.WithTimeout(ctx, 16*time.Second)
					defer cancel()
					e.RefreshSubscriptionsForce(pctx)
				}()
			}
		}
	}
}

var (
	reHMToken     = regexp.MustCompile(`(?:^|[^\d:])(\d{1,2}):(\d{2})(?:[^\d:]|$)`)
	reYMDDate     = regexp.MustCompile(`(\d{4})[-/](\d{1,2})[-/](\d{1,2})`)
	reMDDate      = regexp.MustCompile(`(?:^|[^\d])(\d{1,2})[-/月](\d{1,2})日?(?:[^\d:]|$)`)
)

func extractHM(label string) (int, int, bool) {
	m := reHMToken.FindStringSubmatch(strings.TrimSpace(label))
	if len(m) != 3 {
		return 0, 0, false
	}
	h, err1 := strconv.Atoi(m[1])
	min, err2 := strconv.Atoi(m[2])
	if err1 != nil || err2 != nil || h < 0 || h > 23 || min < 0 || min > 59 {
		return 0, 0, false
	}
	return h, min, true
}

func matchHM(label string, now time.Time) bool {
	h, m, ok := extractHM(label)
	return ok && h == now.Hour() && m == now.Minute()
}

var weekdayWordBoundariesRe = map[time.Weekday]*regexp.Regexp{
	time.Monday:    regexp.MustCompile(`(?i)\b(monday|mon)\b`),
	time.Tuesday:   regexp.MustCompile(`(?i)\b(tuesday|tue|tues)\b`),
	time.Wednesday: regexp.MustCompile(`(?i)\b(wednesday|wed)\b`),
	time.Thursday:  regexp.MustCompile(`(?i)\b(thursday|thu|thur|thurs)\b`),
	time.Friday:    regexp.MustCompile(`(?i)\b(friday|fri)\b`),
	time.Saturday:  regexp.MustCompile(`(?i)\b(saturday|sat)\b`),
	time.Sunday:    regexp.MustCompile(`(?i)\b(sunday|sun)\b`),
}

func extractWeekday(label string) (time.Weekday, bool) {
	switch {
	case strings.Contains(label, "周一") || strings.Contains(label, "星期一") || weekdayWordBoundariesRe[time.Monday].MatchString(label):
		return time.Monday, true
	case strings.Contains(label, "周二") || strings.Contains(label, "星期二") || weekdayWordBoundariesRe[time.Tuesday].MatchString(label):
		return time.Tuesday, true
	case strings.Contains(label, "周三") || strings.Contains(label, "星期三") || weekdayWordBoundariesRe[time.Wednesday].MatchString(label):
		return time.Wednesday, true
	case strings.Contains(label, "周四") || strings.Contains(label, "星期四") || weekdayWordBoundariesRe[time.Thursday].MatchString(label):
		return time.Thursday, true
	case strings.Contains(label, "周五") || strings.Contains(label, "星期五") || weekdayWordBoundariesRe[time.Friday].MatchString(label):
		return time.Friday, true
	case strings.Contains(label, "周六") || strings.Contains(label, "星期六") || weekdayWordBoundariesRe[time.Saturday].MatchString(label):
		return time.Saturday, true
	case strings.Contains(label, "周日") || strings.Contains(label, "周天") || strings.Contains(label, "星期日") || strings.Contains(label, "星期天") || weekdayWordBoundariesRe[time.Sunday].MatchString(label):
		return time.Sunday, true
	}
	return time.Monday, false
}

func extractExplicitDate(label string, nowYear int) (int, time.Month, int, bool) {
	if m := reYMDDate.FindStringSubmatch(label); len(m) == 4 {
		y, err1 := strconv.Atoi(m[1])
		mo, err2 := strconv.Atoi(m[2])
		d, err3 := strconv.Atoi(m[3])
		if err1 == nil && err2 == nil && err3 == nil && mo >= 1 && mo <= 12 && d >= 1 && d <= 31 {
			return y, time.Month(mo), d, true
		}
	}
	if m := reMDDate.FindStringSubmatch(label); len(m) == 3 {
		mo, err1 := strconv.Atoi(m[1])
		d, err2 := strconv.Atoi(m[2])
		if err1 == nil && err2 == nil && mo >= 1 && mo <= 12 && d >= 1 && d <= 31 {
			return nowYear, time.Month(mo), d, true
		}
	}
	return 0, 0, 0, false
}

func normalizeScheduledCadence(raw string) string {
	s := strings.TrimSpace(raw)
	switch strings.ToUpper(s) {
	case "DAILY", "每天", "每日", "EVERYDAY":
		return "DAILY"
	case "WEEKDAYS", "WEEKDAY", "工作日", "每个工作日":
		return "WEEKDAYS"
	case "WEEKLY", "每周":
		return "WEEKLY"
	case "HOURLY", "每小时":
		return "HOURLY"
	case "FOUR_HOURS", "4HOURS", "EVERY_4_HOURS", "每4小时", "每 4 小时":
		return "FOUR_HOURS"
	case "ONCE", "单次", "仅一次", "一次":
		return "ONCE"
	default:
		return strings.ToUpper(s)
	}
}

func isScheduledTaskDue(t proto.ScheduledTask, now time.Time) bool {
	if !t.IsEnabled {
		return false
	}
	wd := now.Weekday()
	switch normalizeScheduledCadence(t.Cadence) {
	case "DAILY":
		return matchHM(t.TimeLabel, now)
	case "WEEKDAYS":
		return wd >= time.Monday && wd <= time.Friday && matchHM(t.TimeLabel, now)
	case "WEEKLY":
		targetWD, ok := extractWeekday(t.TimeLabel)
		if !ok {
			targetWD, ok = extractWeekday(t.NextRunLabel)
		}
		if !ok {
			targetWD = time.Monday
		}
		return wd == targetWD && matchHM(t.TimeLabel, now)
	case "HOURLY":
		if _, m, ok := extractHM(t.TimeLabel); ok {
			return now.Minute() == m
		}
		return now.Minute() == 0
	case "FOUR_HOURS":
		if h, m, ok := extractHM(t.TimeLabel); ok {
			return now.Hour()%4 == h%4 && now.Minute() == m
		}
		return now.Hour()%4 == 0 && now.Minute() == 0
	case "ONCE":
		if y, mo, d, ok := extractExplicitDate(t.TimeLabel, now.Year()); ok {
			if now.Year() != y || now.Month() != mo || now.Day() != d {
				return false
			}
		} else if y, mo, d, ok := extractExplicitDate(t.NextRunLabel, now.Year()); ok {
			if now.Year() != y || now.Month() != mo || now.Day() != d {
				return false
			}
		}
		return matchHM(t.TimeLabel, now)
	default:
		if len(strings.Fields(t.TimeLabel)) == 5 {
			return matchCron5Field(t.TimeLabel, now)
		}
		if len(strings.Fields(t.Cadence)) == 5 {
			return matchCron5Field(t.Cadence, now)
		}
		return false
	}
}

func (e *Engine) tickSchedules(now time.Time) {
	key := now.Format("2006-01-02 15:04")
	e.mu.Lock()
	if e.lastSchedMinute == key {
		e.mu.Unlock()
		return
	}
	prevTick := e.lastSchedTick
	e.lastSchedMinute = key
	e.lastSchedTick = now
	e.mu.Unlock()

	snap := e.store.Snapshot()
	if now.Minute() == 0 {
		go func(projs []proto.Project) {
			pctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			for _, p := range projs {
				_, _ = gitops.PruneCheckpoints(pctx, p.WorkspacePath, 64)
			}
		}(snap.Projects)
	}
	for _, t := range snap.ScheduledTasks {
		if isScheduledTaskDue(t, now) {
			e.RunScheduledTaskNow(t.ID)
		}
	}

	// Execute custom Bot routines (with silent-unless-actionable & wake catch-up) and legacy CronLabels.
	e.tickBotRoutines(prevTick, now, snap)
	// Execute CEO / Bot Proactive Pulse (Muse-inspired useful & interesting outreach with strict gating).
	e.tickBotProactivePulse(prevTick, now, snap)
}

func matchBotCronLabel(label string, now time.Time) bool {
	if len(strings.Fields(label)) == 5 {
		return matchCron5Field(label, now)
	}
	wd := now.Weekday()
	switch {
	case strings.Contains(label, "工作日"):
		return wd >= time.Monday && wd <= time.Friday && matchHM(label, now)
	case strings.Contains(label, "4 小时") || strings.Contains(label, "每4小时"):
		if h, m, ok := extractHM(label); ok {
			return now.Hour()%4 == h%4 && now.Minute() == m
		}
		return now.Hour()%4 == 0 && now.Minute() == 0
	default:
		if targetWD, hasWD := extractWeekday(label); hasWD {
			return wd == targetWD && matchHM(label, now)
		}
		return matchHM(label, now)
	}
}

func matchCron5Field(expr string, now time.Time) bool {
	fields := strings.Fields(expr)
	if len(fields) != 5 {
		return false
	}
	vals := [5]int{now.Minute(), now.Hour(), now.Day(), int(now.Month()), int(now.Weekday())}
	for i, f := range fields {
		if !matchCronToken(f, vals[i], i == 4) {
			return false
		}
	}
	return true
}

func matchCronToken(token string, val int, isDow bool) bool {
	matchRangeStep := func(lo, hi, step int) bool {
		if step <= 0 {
			return false
		}
		if isDow {
			// Cron day-of-week accepts both 0 and 7 as Sunday.
			candidates := []int{val}
			if val == 0 {
				candidates = append(candidates, 7)
			}
			for _, v := range candidates {
				if v >= lo && v <= hi && (v-lo)%step == 0 {
					return true
				}
			}
			if lo == 7 && hi <= 6 {
				// Wrap-around e.g. 7-2 means Sun..Tue
				if val == 0 || val <= hi {
					offset := val
					if offset%step == 0 {
						return true
					}
				}
			}
			return false
		}
		return val >= lo && val <= hi && (val-lo)%step == 0
	}

	for _, part := range strings.Split(token, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		if part == "*" {
			return true
		}
		step := 1
		base := part
		if b, sStr, hasStep := strings.Cut(part, "/"); hasStep {
			s, err := strconv.Atoi(strings.TrimSpace(sStr))
			if err != nil || s <= 0 {
				continue
			}
			step = s
			base = strings.TrimSpace(b)
		}
		if base == "*" {
			if val%step == 0 {
				return true
			}
			continue
		}
		if a, b, ok := strings.Cut(base, "-"); ok {
			lo, err1 := strconv.Atoi(strings.TrimSpace(a))
			hi, err2 := strconv.Atoi(strings.TrimSpace(b))
			if err1 == nil && err2 == nil && matchRangeStep(lo, hi, step) {
				return true
			}
			continue
		}
		n, err := strconv.Atoi(base)
		if err != nil {
			continue
		}
		if strings.Contains(part, "/") {
			// Standard cron a/s means starting at a every s units
			if isDow && n == 7 {
				n = 0
			}
			if val >= n && (val-n)%step == 0 {
				return true
			}
			continue
		}
		if n == val || (isDow && n == 7 && val == 0) {
			return true
		}
	}
	return false
}

func inferProviderForModel(modelName string, catalog []proto.ModelOption) string {
	trimmed := strings.TrimSpace(modelName)
	if trimmed == "" {
		return ""
	}
	for _, m := range catalog {
		if m.Name == trimmed {
			return m.Provider
		}
	}
	lower := strings.ToLower(trimmed)
	for _, m := range catalog {
		if strings.ToLower(m.Name) == lower {
			return m.Provider
		}
	}
	switch {
	case strings.Contains(lower, "claude"):
		return "Claude"
	case strings.Contains(lower, "gpt") || strings.HasPrefix(lower, "o1") || strings.HasPrefix(lower, "o3") || strings.HasPrefix(lower, "o4") || strings.Contains(lower, "codex"):
		return "ChatGPT"
	case strings.Contains(lower, "deepseek"):
		return "DeepSeek"
	case strings.Contains(lower, "gemini"):
		return "Antigravity"
	case strings.Contains(lower, "opencode"):
		return "OpenCode"
	default:
		return ""
	}
}

func (e *Engine) RunScheduledTaskNow(taskID string) bool {
	var targetTask *proto.ScheduledTask
	var resolvedProvider string
	var sessionExists bool
	e.store.MutateAndEmit("scheduleUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.ScheduledTasks {
			if d.ScheduledTasks[i].ID == taskID {
				sid := d.ScheduledTasks[i].SessionID
				for _, s := range d.Sessions {
					if s.ID == sid {
						if s.IsLocked || s.IsArchived {
							return proto.DeltaPatch{}
						}
						sessionExists = true
						break
					}
				}
				if !sessionExists {
					d.ScheduledTasks[i].IsEnabled = false
					d.ScheduledTasks[i].NextRunLabel = "关联会话已删除"
					cp := d.ScheduledTasks[i]
					return proto.DeltaPatch{ScheduledTask: &cp}
				}
				if normalizeScheduledCadence(d.ScheduledTasks[i].Cadence) == "ONCE" {
					d.ScheduledTasks[i].IsEnabled = false
					d.ScheduledTasks[i].NextRunLabel = "单次已完成"
				}
				last := "刚刚 · 已执行"
				d.ScheduledTasks[i].LastRunLabel = &last
				resolvedProvider = inferProviderForModel(d.ScheduledTasks[i].ModelName, d.ModelCatalog)
				cp := d.ScheduledTasks[i]
				targetTask = &cp
				return proto.DeltaPatch{ScheduledTask: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
	if targetTask == nil || !sessionExists {
		return false
	}
	sent, _ := e.SendChat(context.Background(), ChatSendParams{
		RequireExisting:      true,
		SessionID:            targetTask.SessionID,
		Text:                 fmt.Sprintf("⏱ [定时任务：%s] %s", targetTask.Title, targetTask.Prompt),
		OverrideProviderName: resolvedProvider,
		OverrideModelName:    targetTask.ModelName,
	})
	return sent.ID != ""
}

// ---------- Benchmark & Sandbox Helpers ----------

type BenchResult struct {
	Model     string `json:"model"`
	Provider  string `json:"provider"`
	LatencyMs int64  `json:"latencyMs"`
	Available bool   `json:"available"`
	Detail    string `json:"detail,omitempty"`
}

func (e *Engine) RunBenchmark(ctx context.Context) []BenchResult {
	var benchCatalog []proto.ModelOption
	var benchSubs []proto.ProviderSubscription
	e.store.Read(func(d *store.DiskState) {
		benchCatalog = store.CloneModelCatalog(d.ModelCatalog)
		benchSubs = store.CloneProviderSubs(d.ProviderSubscriptions)
	})
	firstModel := func(prov, fallback string) string {
		for _, m := range benchCatalog {
			if m.Provider == prov {
				return m.Name
			}
		}
		return fallback
	}
	type spec struct {
		provider string
		model    string
	}
	specs := []spec{
		{"Claude", firstModel("Claude", "Claude Sonnet 4.6")},
		{"ChatGPT", firstModel("ChatGPT", "GPT-5.4")},
		{"Antigravity", firstModel("Antigravity", "Gemini 3.1 Pro")},
		{"OpenCode", firstModel("OpenCode", "DeepSeek V4.1 Flash")},
		{"DeepSeek", firstModel("DeepSeek", "DeepSeek Reasoner")},
	}
	for _, s := range benchSubs {
		if s.Provider == "Ollama" || s.Provider == "Custom" {
			specs = append(specs, spec{s.Provider, firstModel(s.Provider, s.Provider)})
		}
	}
	out := make([]BenchResult, len(specs))
	var wg sync.WaitGroup
	for i, sp := range specs {
		wg.Add(1)
		go func(idx int, s spec) {
			defer wg.Done()
			ms, ok, detail := providers.PingProviderQuick(ctx, s.provider, s.model)
			out[idx] = BenchResult{
				Model:     s.model,
				Provider:  s.provider,
				LatencyMs: ms,
				Available: ok,
				Detail:    detail,
			}
		}(i, sp)
	}
	wg.Wait()
	return out
}

func (e *Engine) EvalSandbox(ctx context.Context, lang, code string) (string, int64, error) {
	t0 := time.Now()
	cctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()

	var cmd *exec.Cmd
	var tmpDir string
	switch strings.ToLower(strings.TrimSpace(lang)) {
	case "python", "py", "python3":
		pyBin := providers.FindBinary("python3")
		if pyBin == "" {
			pyBin = "python3"
		}
		cmd = exec.CommandContext(cctx, pyBin, "-c", code)
	case "js", "javascript", "node", "nodejs":
		nodeBin := providers.FindBinary("node")
		if nodeBin == "" {
			nodeBin = "node"
		}
		cmd = exec.CommandContext(cctx, nodeBin, "-e", code)
	case "go", "golang":
		tmpDir, _ = os.MkdirTemp("", "milo-go-sb-*")
		defer os.RemoveAll(tmpDir)
		src := filepath.Join(tmpDir, "main.go")
		_ = os.WriteFile(src, []byte(code), 0o600)
		goBin := providers.FindBinary("go")
		if goBin == "" {
			goBin = "go"
		}
		cmd = exec.CommandContext(cctx, goBin, "run", src)
	case "bash", "sh", "zsh", "shell":
		sh, shFlag := lookupShell()
		cmd = exec.CommandContext(cctx, sh, shFlag, code)
	case "swift":
		tmpDir, _ = os.MkdirTemp("", "milo-sandbox-*")
		defer os.RemoveAll(tmpDir)
		src := filepath.Join(tmpDir, "main.swift")
		_ = os.WriteFile(src, []byte(code), 0o600)
		swiftBin := providers.FindBinary("swift")
		if swiftBin == "" {
			swiftBin = "swift"
		}
		cmd = exec.CommandContext(cctx, swiftBin, src)
	default:
		if runtime.GOOS == "darwin" {
			tmpDir, _ = os.MkdirTemp("", "milo-sandbox-*")
			defer os.RemoveAll(tmpDir)
			src := filepath.Join(tmpDir, "main.swift")
			_ = os.WriteFile(src, []byte(code), 0o600)
			swiftBin := providers.FindBinary("swift")
			if swiftBin == "" {
				swiftBin = "swift"
			}
			cmd = exec.CommandContext(cctx, swiftBin, src)
		} else if pyBin := providers.FindBinary("python3"); pyBin != "" {
			cmd = exec.CommandContext(cctx, pyBin, "-c", code)
		} else {
			sh, shFlag := lookupShell()
			cmd = exec.CommandContext(cctx, sh, shFlag, code)
		}
	}
	cmd.Env = providers.EnrichedEnv()
	configureExecProcAttr(cmd)
	out, err := cmd.CombinedOutput()
	ms := time.Since(t0).Milliseconds()
	return strings.TrimSpace(string(out)), ms, err
}

// ---------- Delta Coalescers (serialized flush + close fence) ----------

type sessionDeltaCoalescer struct {
	store      *store.Store
	sid        string
	mid        string
	isThinking bool
	flushMu    sync.Mutex
	mu         sync.Mutex
	closed     bool
	buf        strings.Builder
	timer      *time.Timer
	lastFlush  time.Time
}

func newSessionDeltaCoalescer(st *store.Store, sid, mid string) *sessionDeltaCoalescer {
	return &sessionDeltaCoalescer{store: st, sid: sid, mid: mid}
}

func newSessionThinkingCoalescer(st *store.Store, sid, mid string) *sessionDeltaCoalescer {
	return &sessionDeltaCoalescer{store: st, sid: sid, mid: mid, isThinking: true}
}

func (c *sessionDeltaCoalescer) Append(delta string) {
	if delta == "" {
		return
	}
	delay := 14 * time.Millisecond
	if c.isThinking {
		delay = 16 * time.Millisecond
	}
	flushNow := false
	c.mu.Lock()
	if c.closed {
		c.mu.Unlock()
		return
	}
	c.buf.WriteString(delta)
	if c.timer == nil {
		// Leading-edge 0ms TTFT flush when idle >= window (first token or post-tool resume);
		// subsequent bursts coalesce at 14-16ms (~60-71Hz, matching 60/120Hz displays cleanly).
		if c.lastFlush.IsZero() || time.Since(c.lastFlush) >= delay {
			flushNow = true
		} else {
			c.timer = time.AfterFunc(delay, c.Flush)
		}
	}
	c.mu.Unlock()
	if flushNow {
		c.Flush()
	}
}

func (c *sessionDeltaCoalescer) Flush() {
	c.flushInternal(false)
}

func (c *sessionDeltaCoalescer) CloseAndFlush() {
	c.flushInternal(true)
}

func (c *sessionDeltaCoalescer) flushInternal(closing bool) {
	c.flushMu.Lock()
	defer c.flushMu.Unlock()

	c.mu.Lock()
	if !closing && c.closed {
		c.mu.Unlock()
		return
	}
	if closing {
		c.closed = true
	}
	if c.timer != nil {
		c.timer.Stop()
		c.timer = nil
	}
	chunk := c.buf.String()
	c.buf.Reset()
	if chunk != "" {
		c.lastFlush = time.Now()
	}
	c.mu.Unlock()

	if chunk == "" {
		return
	}
	kind := "messageChunk"
	if c.isThinking {
		kind = "thinkingChunk"
	}
	c.store.MutateAndEmit(kind, func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == c.sid {
				msgs := d.Sessions[i].Messages
				for mi := len(msgs) - 1; mi >= 0; mi-- {
					if msgs[mi].ID == c.mid {
						if c.isThinking {
							msgs[mi].ThinkingText += chunk
						} else {
							msgs[mi].Text += chunk
						}
						break
					}
				}
				break
			}
		}
		return proto.DeltaPatch{
			Kind:       kind,
			SessionID:  c.sid,
			MessageID:  c.mid,
			TextAppend: chunk,
		}
	})
}

func settleRunningSteps(steps []proto.BotProcessStep, cancelled bool) []proto.BotProcessStep {
	if len(steps) == 0 {
		return steps
	}
	nowMs := time.Now().UnixMilli()
	for i := range steps {
		st := &steps[i]
		status := providers.InferStepStatus(st.Status, st.DurationLabel, st.Title, st.IsWarning)
		if status == "running" {
			if cancelled {
				st.Status = "failed"
				st.DurationLabel = "已停止"
				st.IsWarning = true
			} else {
				st.Status = "completed"
				if st.DurationLabel == "运行中" || st.DurationLabel == "执行中" || st.DurationLabel == "" {
					st.DurationLabel = "已完成"
				}
			}
			if st.DurationMs == 0 && st.StartedAtMs > 0 {
				if el := nowMs - st.StartedAtMs; el > 0 {
					st.DurationMs = el
				}
			}
		} else if st.Status == "" {
			st.Status = status
		}
	}
	return steps
}

func emitSessionProcessStep(st *store.Store, sid, mid string, step proto.BotProcessStep) {
	if providers.IsSyntheticThoughtUsageStep(step) {
		return
	}
	nowMs := time.Now().UnixMilli()
	st.MutateAndEmit("sessionProcessStep", func(d *store.DiskState) proto.DeltaPatch {
		stCp := step
		emitted := stCp
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid {
				msgs := d.Sessions[i].Messages
				for mi := len(msgs) - 1; mi >= 0; mi-- {
					if msgs[mi].ID == mid {
						msg := &msgs[mi]
						existingIdx := -1
						if stCp.UID != "" {
							for si := range msg.ProcessSteps {
								if msg.ProcessSteps[si].UID == stCp.UID {
									existingIdx = si
									break
								}
							}
						}
						if existingIdx < 0 {
							if stCp.Status == "" || stCp.ToolKind == "" {
								stCp = providers.EnrichToolStep(stCp, stCp.ToolName, nil, nil)
							}
							if stCp.AfterTextOffset == nil {
								trimmedLead := strings.TrimLeft(msg.Text, " \t\r\n")
								off := utf8.RuneCountInString(trimmedLead)
								stCp.AfterTextOffset = &off
							}
							if stCp.StartedAtMs == 0 && stCp.Status == "running" {
								stCp.StartedAtMs = nowMs
							}
						} else if stCp.ToolName != "" || stCp.Title != "" || stCp.Command != "" {
							if stCp.Status == "" || stCp.ToolKind == "" {
								effName := stCp.ToolName
								if effName == "" {
									effName = msg.ProcessSteps[existingIdx].ToolName
								}
								stCp = providers.EnrichToolStep(stCp, effName, nil, nil)
							}
						}
						msg.ProcessSteps = providers.UpsertProcessStep(msg.ProcessSteps, stCp)
						if existingIdx >= 0 && existingIdx < len(msg.ProcessSteps) {
							emitted = msg.ProcessSteps[existingIdx]
						} else if len(msg.ProcessSteps) > 0 {
							emitted = msg.ProcessSteps[len(msg.ProcessSteps)-1]
						}
						break
					}
				}
				break
			}
		}
		return proto.DeltaPatch{
			Kind:        "sessionProcessStep",
			SessionID:   sid,
			MessageID:   mid,
			ProcessStep: &emitted,
		}
	})
}

func emitSessionAttachment(st *store.Store, sid, mid string, att proto.Attachment) {
	if strings.TrimSpace(sid) == "" || strings.TrimSpace(mid) == "" {
		return
	}
	attCp := att
	st.MutateAndEmit("sessionAttachment", func(d *store.DiskState) proto.DeltaPatch {
		found := false
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid && !d.Sessions[i].IsLocked && !d.Sessions[i].IsArchived {
				msgs := d.Sessions[i].Messages
				for mi := len(msgs) - 1; mi >= 0; mi-- {
					if msgs[mi].ID == mid {
						before := len(msgs[mi].Attachments)
						msgs[mi].Attachments = providers.DeduplicateAttachments(msgs[mi].Attachments, attCp)
						if len(msgs[mi].Attachments) > before {
							found = true
						}
						break
					}
				}
				break
			}
		}
		if !found {
			return proto.DeltaPatch{}
		}
		return proto.DeltaPatch{
			Kind:       "sessionAttachment",
			SessionID:  sid,
			MessageID:  mid,
			Attachment: &attCp,
		}
	})
}

// PublishAndAttachToChat validates and publishes a local workspace/upload file and attaches it
// to the target assistant message of sessionID in real time (used by CLI MCP send_attachment).
func (e *Engine) PublishAndAttachToChat(sessionID, messageID, workdirOverride, rawPath, displayName, explicitKind string) (proto.Attachment, error) {
	sid := strings.TrimSpace(sessionID)
	if sid == "" {
		return proto.Attachment{}, fmt.Errorf("sessionId is required")
	}
	var sess *proto.ChatSession
	var projWorkdir string
	e.store.Read(func(d *store.DiskState) {
		for i := range d.Sessions {
			if d.Sessions[i].ID == sid {
				cp := store.CloneSession(d.Sessions[i])
				sess = &cp
				if sess.ProjectID != nil {
					for _, p := range d.Projects {
						if p.ID == *sess.ProjectID && strings.TrimSpace(p.WorkspacePath) != "" {
							projWorkdir = p.WorkspacePath
							break
						}
					}
				}
				break
			}
		}
	})
	if sess == nil {
		return proto.Attachment{}, fmt.Errorf("session not found: %s", sid)
	}
	if sess.IsLocked || sess.IsArchived {
		return proto.Attachment{}, fmt.Errorf("session not editable: %s", sid)
	}
	configuredRoot := strings.TrimSpace(sess.WorktreePath)
	if configuredRoot == "" {
		configuredRoot = strings.TrimSpace(projWorkdir)
	}
	workdir := strings.TrimSpace(workdirOverride)
	if workdir == "" {
		workdir = configuredRoot
	} else if configuredRoot != "" {
		workdir = clampWorkdirWithinConfiguredRoot(workdir, configuredRoot)
	} else {
		workdir = gitops.ExpandHome(workdir)
	}
	targetMsgID := strings.TrimSpace(messageID)
	if targetMsgID == "" {
		for mi := len(sess.Messages) - 1; mi >= 0; mi-- {
			if !sess.Messages[mi].IsUser {
				targetMsgID = sess.Messages[mi].ID
				break
			}
		}
	}
	att, _, err := providers.PublishAttachmentFromPath(workdir, e.store.UploadsDir(), rawPath, displayName, explicitKind)
	if err != nil {
		return proto.Attachment{}, err
	}
	if targetMsgID != "" {
		emitSessionAttachment(e.store, sid, targetMsgID, att)
	}
	return att, nil
}

// GenerateAndAttachChatImage generates an image via configured image provider and attaches it
// to the active assistant message of sessionID in real time.
func (e *Engine) GenerateAndAttachChatImage(ctx context.Context, sessionID, messageID, prompt, style, ratio string) (map[string]any, proto.Attachment, error) {
	sid := strings.TrimSpace(sessionID)
	prefProvider := ""
	targetMsgID := strings.TrimSpace(messageID)
	e.store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == sid {
				prefProvider = s.ProviderName
				if targetMsgID == "" {
					for mi := len(s.Messages) - 1; mi >= 0; mi-- {
						if !s.Messages[mi].IsUser {
							targetMsgID = s.Messages[mi].ID
							break
						}
					}
				}
				break
			}
		}
	})
	resMap, err := e.GenerateStudioImage(ctx, prompt, style, ratio, prefProvider)
	if err != nil {
		return nil, proto.Attachment{}, err
	}
	delete(resMap, "dataBase64")
	var att proto.Attachment
	if lp, _ := resMap["localPath"].(string); strings.TrimSpace(lp) != "" {
		dispName, _ := resMap["fileName"].(string)
		if published, _, pErr := providers.PublishAttachmentFromPath("", e.store.UploadsDir(), lp, dispName, "IMAGE"); pErr == nil {
			att = published
			if sid != "" && targetMsgID != "" {
				emitSessionAttachment(e.store, sid, targetMsgID, att)
			}
			resMap["attachment"] = att
		}
	}
	return resMap, att, nil
}

type botDeltaCoalescer struct {
	store      *store.Store
	convID     string
	topicID    *string
	sideID     *string
	bid        string
	isThinking bool
	isActive   func() bool
	flushMu    sync.Mutex
	mu         sync.Mutex
	closed     bool
	buf        strings.Builder
	timer      *time.Timer
	lastFlush  time.Time
}

func newBotDeltaCoalescer(st *store.Store, convID string, topicID, sideID *string, bid string, isActive func() bool) *botDeltaCoalescer {
	return &botDeltaCoalescer{store: st, convID: convID, topicID: topicID, sideID: sideID, bid: bid, isActive: isActive}
}

func newBotThinkingCoalescer(st *store.Store, convID string, topicID, sideID *string, bid string, isActive func() bool) *botDeltaCoalescer {
	return &botDeltaCoalescer{store: st, convID: convID, topicID: topicID, sideID: sideID, bid: bid, isThinking: true, isActive: isActive}
}

func (c *botDeltaCoalescer) Append(delta string) {
	if delta == "" {
		return
	}
	delay := 14 * time.Millisecond
	if c.isThinking {
		delay = 16 * time.Millisecond
	}
	flushNow := false
	c.mu.Lock()
	if c.closed {
		c.mu.Unlock()
		return
	}
	c.buf.WriteString(delta)
	if c.timer == nil {
		if c.lastFlush.IsZero() || time.Since(c.lastFlush) >= delay {
			flushNow = true
		} else {
			c.timer = time.AfterFunc(delay, c.Flush)
		}
	}
	c.mu.Unlock()
	if flushNow {
		c.Flush()
	}
}

func (c *botDeltaCoalescer) Flush() {
	c.flushInternal(false)
}

func (c *botDeltaCoalescer) CloseAndFlush() {
	c.flushInternal(true)
}

func (c *botDeltaCoalescer) flushInternal(closing bool) {
	c.flushMu.Lock()
	defer c.flushMu.Unlock()

	c.mu.Lock()
	if !closing && c.closed {
		c.mu.Unlock()
		return
	}
	if closing {
		c.closed = true
	}
	if c.timer != nil {
		c.timer.Stop()
		c.timer = nil
	}
	chunk := c.buf.String()
	c.buf.Reset()
	if chunk != "" {
		c.lastFlush = time.Now()
	}
	c.mu.Unlock()

	if chunk == "" {
		return
	}
	if c.isActive != nil && !c.isActive() {
		return
	}
	topicStr := ""
	if c.topicID != nil {
		topicStr = *c.topicID
	}
	sideStr := ""
	if c.sideID != nil {
		sideStr = *c.sideID
	}
	kind := "botBubbleChunk"
	if c.isThinking {
		kind = "botThinkingChunk"
	}
	c.store.MutateAndEmit(kind, func(d *store.DiskState) proto.DeltaPatch {
		if c.isActive != nil && !c.isActive() {
			return proto.DeltaPatch{}
		}
		found := false
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == c.convID {
				if b := findScopedBotBubblePtr(&d.BotConversations[i], c.topicID, c.sideID, c.bid); b != nil {
					if c.isThinking {
						b.ThinkingText += chunk
					} else {
						b.Text += chunk
					}
					found = true
				}
				break
			}
		}
		if !found {
			return proto.DeltaPatch{}
		}
		return proto.DeltaPatch{
			Kind:       kind,
			BotConvID:  c.convID,
			TopicID:    topicStr,
			SideChatID: sideStr,
			BubbleID:   c.bid,
			TextAppend: chunk,
		}
	})
}

func formatTurnStreamFailure(partial string, err error, emptyPrefix string) string {
	trimmed := strings.TrimSpace(partial)
	if trimmed == "" {
		return fmt.Sprintf("%s%v", emptyPrefix, err)
	}
	return fmt.Sprintf("%s\n\n> 生成中断：%v", trimmed, err)
}

func emitSessionModelConnected(st *store.Store, sid, mid string) {
	if st == nil || sid == "" || mid == "" {
		return
	}
	st.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventTurnPhase,
		TurnPhase: &proto.TurnPhaseEvent{
			TargetType: "session",
			Phase:      "connected",
			SessionID:  sid,
			MessageID:  mid,
		},
		TimestampMs: time.Now().UnixMilli(),
	})
}

func emitBotModelConnected(st *store.Store, convID string, topicID, sideID *string, bid string) {
	if st == nil || convID == "" || bid == "" {
		return
	}
	topicStr := ""
	if topicID != nil {
		topicStr = *topicID
	}
	sideStr := ""
	if sideID != nil {
		sideStr = *sideID
	}
	st.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventTurnPhase,
		TurnPhase: &proto.TurnPhaseEvent{
			TargetType: "bot",
			Phase:      "connected",
			BotConvID:  convID,
			TopicID:    topicStr,
			SideChatID: sideStr,
			BubbleID:   bid,
		},
		TimestampMs: time.Now().UnixMilli(),
	})
}

func emitBotProcessStep(st *store.Store, convID string, topicID, sideID *string, bid string, step proto.BotProcessStep) {
	if providers.IsSyntheticThoughtUsageStep(step) {
		return
	}
	topicStr := ""
	if topicID != nil {
		topicStr = *topicID
	}
	sideStr := ""
	if sideID != nil {
		sideStr = *sideID
	}
	nowMs := time.Now().UnixMilli()
	st.MutateAndEmit("botProcessStep", func(d *store.DiskState) proto.DeltaPatch {
		stCp := step
		emitted := stCp
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				if b := findScopedBotBubblePtr(&d.BotConversations[i], topicID, sideID, bid); b != nil {
					existingIdx := -1
					if stCp.UID != "" {
						for si := range b.ProcessSteps {
							if b.ProcessSteps[si].UID == stCp.UID {
								existingIdx = si
								break
							}
						}
					}
					if existingIdx < 0 {
						if stCp.Status == "" || stCp.ToolKind == "" {
							stCp = providers.EnrichToolStep(stCp, stCp.ToolName, nil, nil)
						}
						if stCp.AfterTextOffset == nil {
							trimmedLead := strings.TrimLeft(b.Text, " \t\r\n")
							off := utf8.RuneCountInString(trimmedLead)
							stCp.AfterTextOffset = &off
						}
						if stCp.StartedAtMs == 0 && stCp.Status == "running" {
							stCp.StartedAtMs = nowMs
						}
					} else if stCp.ToolName != "" || stCp.Title != "" || stCp.Command != "" {
						if stCp.Status == "" || stCp.ToolKind == "" {
							effName := stCp.ToolName
							if effName == "" {
								effName = b.ProcessSteps[existingIdx].ToolName
							}
							stCp = providers.EnrichToolStep(stCp, effName, nil, nil)
						}
					}
					b.ProcessSteps = providers.UpsertProcessStep(b.ProcessSteps, stCp)
					if existingIdx >= 0 && existingIdx < len(b.ProcessSteps) {
						emitted = b.ProcessSteps[existingIdx]
					} else if len(b.ProcessSteps) > 0 {
						emitted = b.ProcessSteps[len(b.ProcessSteps)-1]
					}
				}
				break
			}
		}
		return proto.DeltaPatch{
			Kind:        "botProcessStep",
			BotConvID:   convID,
			TopicID:     topicStr,
			SideChatID:  sideStr,
			BubbleID:    bid,
			ProcessStep: &emitted,
		}
	})
}

func emitBotBubbleAttachment(st *store.Store, convID string, topicID, sideID *string, bid string, att proto.Attachment) {
	if strings.TrimSpace(convID) == "" || strings.TrimSpace(bid) == "" {
		return
	}
	attCp := att
	topicStr := ""
	if topicID != nil {
		topicStr = *topicID
	}
	sideStr := ""
	if sideID != nil {
		sideStr = *sideID
	}
	st.MutateAndEmit("botBubbleAttachment", func(d *store.DiskState) proto.DeltaPatch {
		found := false
		for i := range d.BotConversations {
			if d.BotConversations[i].ID == convID {
				if b := findScopedBotBubblePtr(&d.BotConversations[i], topicID, sideID, bid); b != nil {
					before := len(b.Attachments)
					b.Attachments = providers.DeduplicateAttachments(b.Attachments, attCp)
					if len(b.Attachments) > before {
						found = true
					}
				}
				break
			}
		}
		if !found {
			return proto.DeltaPatch{}
		}
		return proto.DeltaPatch{
			Kind:       "botBubbleAttachment",
			BotConvID:  convID,
			TopicID:    topicStr,
			SideChatID: sideStr,
			BubbleID:   bid,
			Attachment: &attCp,
		}
	})
}

// findScopedBotBubblePtr locates the target bubble in-place via backward scan (O(1) for the
// active tail streaming bubble) with zero BotConversation value copying.
func findScopedBotBubblePtr(c *proto.BotConversation, topicID, sideChatID *string, bid string) *proto.BotChatBubble {
	if c == nil || bid == "" {
		return nil
	}
	var msgs []proto.BotChatBubble
	if c.Kind == "GROUP" && topicID != nil && *topicID != "" {
		for i := range c.Topics {
			if c.Topics[i].ID == *topicID {
				msgs = c.Topics[i].Messages
				break
			}
		}
	} else if c.Kind != "GROUP" && sideChatID != nil && *sideChatID != "" {
		for i := range c.SideChats {
			if c.SideChats[i].ID == *sideChatID {
				msgs = c.SideChats[i].Messages
				break
			}
		}
	}
	if msgs == nil {
		msgs = c.Messages
	}
	for j := len(msgs) - 1; j >= 0; j-- {
		if msgs[j].ID == bid {
			return &msgs[j]
		}
	}
	return nil
}

func mapScopedBotBubbles(c proto.BotConversation, topicID, sideChatID *string, fn func(proto.BotChatBubble) proto.BotChatBubble) proto.BotConversation {
	if c.Kind == "GROUP" && topicID != nil && *topicID != "" {
		for i := range c.Topics {
			if c.Topics[i].ID == *topicID {
				for j := range c.Topics[i].Messages {
					c.Topics[i].Messages[j] = fn(c.Topics[i].Messages[j])
				}
				return c
			}
		}
	}
	if c.Kind != "GROUP" && sideChatID != nil && *sideChatID != "" {
		for i := range c.SideChats {
			if c.SideChats[i].ID == *sideChatID {
				for j := range c.SideChats[i].Messages {
					c.SideChats[i].Messages[j] = fn(c.SideChats[i].Messages[j])
				}
				return c
			}
		}
	}
	for j := range c.Messages {
		c.Messages[j] = fn(c.Messages[j])
	}
	return c
}

func scopedBubbles(c proto.BotConversation, topicID, sideChatID *string) []proto.BotChatBubble {
	if c.Kind == "GROUP" && topicID != nil && *topicID != "" {
		for _, t := range c.Topics {
			if t.ID == *topicID {
				return t.Messages
			}
		}
	}
	if c.Kind != "GROUP" && sideChatID != nil && *sideChatID != "" {
		for _, s := range c.SideChats {
			if s.ID == *sideChatID {
				return s.Messages
			}
		}
	}
	return c.Messages
}

func containsScopedBubble(c proto.BotConversation, topicID, sideChatID *string, id string) bool {
	for _, b := range scopedBubbles(c, topicID, sideChatID) {
		if b.ID == id {
			return true
		}
	}
	return false
}

func appendScopedBotBubble(c proto.BotConversation, topicID, sideChatID *string, b proto.BotChatBubble) proto.BotConversation {
	if c.Kind == "GROUP" && topicID != nil && *topicID != "" {
		for i := range c.Topics {
			if c.Topics[i].ID == *topicID {
				c.Topics[i].Messages = append(c.Topics[i].Messages, b)
				return c
			}
		}
	}
	if c.Kind != "GROUP" && sideChatID != nil && *sideChatID != "" {
		for i := range c.SideChats {
			if c.SideChats[i].ID == *sideChatID {
				c.SideChats[i].Messages = append(c.SideChats[i].Messages, b)
				return c
			}
		}
	}
	c.Messages = append(c.Messages, b)
	return c
}

func removeScopedBubble(c proto.BotConversation, topicID, sideChatID *string, bubbleID string) proto.BotConversation {
	filter := func(in []proto.BotChatBubble) []proto.BotChatBubble {
		out := make([]proto.BotChatBubble, 0, len(in))
		for _, b := range in {
			if b.ID != bubbleID {
				out = append(out, b)
			}
		}
		return out
	}
	if c.Kind == "GROUP" && topicID != nil && *topicID != "" {
		for i := range c.Topics {
			if c.Topics[i].ID == *topicID {
				c.Topics[i].Messages = filter(c.Topics[i].Messages)
				return c
			}
		}
	}
	if c.Kind != "GROUP" && sideChatID != nil && *sideChatID != "" {
		for i := range c.SideChats {
			if c.SideChats[i].ID == *sideChatID {
				c.SideChats[i].Messages = filter(c.SideChats[i].Messages)
				return c
			}
		}
	}
	c.Messages = filter(c.Messages)
	return c
}

func mapAllBotBubbles(c proto.BotConversation, bubbleID string, fn func(proto.BotChatBubble) proto.BotChatBubble) (proto.BotConversation, *string, *string) {
	for j := range c.Messages {
		if c.Messages[j].ID == bubbleID {
			c.Messages[j] = fn(c.Messages[j])
			return c, nil, nil
		}
	}
	for i := range c.SideChats {
		for j := range c.SideChats[i].Messages {
			if c.SideChats[i].Messages[j].ID == bubbleID {
				c.SideChats[i].Messages[j] = fn(c.SideChats[i].Messages[j])
				sid := c.SideChats[i].ID
				return c, nil, &sid
			}
		}
	}
	for i := range c.Topics {
		for j := range c.Topics[i].Messages {
			if c.Topics[i].Messages[j].ID == bubbleID {
				c.Topics[i].Messages[j] = fn(c.Topics[i].Messages[j])
				tid := c.Topics[i].ID
				return c, &tid, nil
			}
		}
	}
	return c, nil, nil
}

func settleInterruptedBotBubbleList(msgs []proto.BotChatBubble, excludeBubbleID string) bool {
	changed := false
	for i := range msgs {
		b := &msgs[i]
		if excludeBubbleID != "" && b.ID == excludeBubbleID {
			continue
		}
		if b.DeliveryStatus == "REPLYING" {
			b.DeliveryStatus = "INTERRUPTED"
			changed = true
		}
		if b.ActivityLabel != "" {
			b.ActivityLabel = ""
			changed = true
		}
		if b.ApprovalCard != nil && b.ApprovalCard.Decision == "PENDING" {
			b.ApprovalCard.Decision = "REJECTED"
			changed = true
		}
		if len(b.ProcessSteps) > 0 {
			for si := range b.ProcessSteps {
				st := providers.InferStepStatus(b.ProcessSteps[si].Status, b.ProcessSteps[si].DurationLabel, b.ProcessSteps[si].Title, b.ProcessSteps[si].IsWarning)
				if st == "running" {
					b.ProcessSteps = settleRunningSteps(b.ProcessSteps, true)
					changed = true
					break
				}
			}
		}
		if len(b.Reactions) > 0 && b.DeliveryStatus != "QUEUED" {
			cleaned := clearAutoBotReactions(b.Reactions, "")
			if len(cleaned) != len(b.Reactions) {
				b.Reactions = cleaned
				changed = true
			}
		}
	}
	return changed
}

func settleInterruptedBotBubbles(c *proto.BotConversation, excludeBubbleID string, settleTickets bool, ticketReason string) bool {
	changed := settleInterruptedBotBubbleList(c.Messages, excludeBubbleID)
	for ti := range c.Topics {
		if settleInterruptedBotBubbleList(c.Topics[ti].Messages, excludeBubbleID) {
			changed = true
		}
	}
	for si := range c.SideChats {
		if settleInterruptedBotBubbleList(c.SideChats[si].Messages, excludeBubbleID) {
			changed = true
		}
	}
	if settleTickets {
		for tki := range c.Tickets {
			if c.Tickets[tki].Status == "RUNNING" {
				c.Tickets[tki].Status = "FAILED"
				if ticketReason != "" {
					c.Tickets[tki].Summary = ticketReason
				}
				changed = true
			}
		}
	}
	return changed
}

func botRunStatePriority(state string) int {
	switch strings.ToUpper(strings.TrimSpace(state)) {
	case "APPROVAL_PAUSED":
		return 4
	case "TAKEOVER_REQUIRED":
		return 3
	case "QUESTION_PENDING":
		return 2
	case "RUNNING":
		return 1
	default:
		return 0
	}
}

func computeLiveBotRunState(convs []proto.BotConversation, botID string) string {
	best := "IDLE"
	bestPrio := 0
	for _, c := range convs {
		matches := c.BotID == botID
		if !matches {
			for _, mid := range c.MemberBotIDs {
				if mid == botID {
					matches = true
					break
				}
			}
		}
		if !matches {
			continue
		}
		if p := botRunStatePriority(c.RunState); p > bestPrio {
			bestPrio = p
			best = c.RunState
		}
	}
	return best
}

func syncBotContactRunState(d *store.DiskState, botID string) *proto.BotContact {
	botID = strings.TrimSpace(botID)
	if botID == "" {
		return nil
	}
	nextState := computeLiveBotRunState(d.BotConversations, botID)
	for bi := range d.Bots {
		if d.Bots[bi].ID == botID {
			if d.Bots[bi].RunState != nextState {
				d.Bots[bi].RunState = nextState
				cp := d.Bots[bi]
				return &cp
			}
			return nil
		}
	}
	return nil
}

func syncBotContactsForConv(d *store.DiskState, c proto.BotConversation) *proto.BotContact {
	seen := map[string]bool{}
	var primary *proto.BotContact
	if strings.TrimSpace(c.BotID) != "" {
		seen[c.BotID] = true
		primary = syncBotContactRunState(d, c.BotID)
	}
	for _, mid := range c.MemberBotIDs {
		if mid != "" && !seen[mid] {
			seen[mid] = true
			res := syncBotContactRunState(d, mid)
			if primary == nil && res != nil {
				primary = res
			}
		}
	}
	return primary
}

// DeleteBotCascade stops any active runs involving botID, closes its browser session, deletes the bot
// and its direct non-group conversations, removes it from group MemberBotIDs (transferring lead or
// deleting empty groups) and peer AuthorizedPeerIDs, emits individual sync deltas so every client
// converges immediately, and cleans up ~/.milo/bots/<safeID>/ on disk.
func (e *Engine) DeleteBotCascade(botID string) {
	botID = strings.TrimSpace(botID)
	if botID == "" {
		return
	}

	var activeConvIDs []string
	var directConvIDs []string
	var emptyGroupIDs []string
	var updatedGroupIDs []string
	var updatedPeerIDs []string

	e.store.Read(func(d *store.DiskState) {
		for _, c := range d.BotConversations {
			involves := c.BotID == botID
			if !involves {
				for _, mid := range c.MemberBotIDs {
					if mid == botID {
						involves = true
						break
					}
				}
			}
			if !involves {
				continue
			}
			if c.RunState == "RUNNING" || c.RunState == "APPROVAL_PAUSED" {
				activeConvIDs = append(activeConvIDs, c.ID)
			} else {
				e.mu.Lock()
				_, hasCancel := e.botCancels[c.ID]
				e.mu.Unlock()
				if hasCancel {
					activeConvIDs = append(activeConvIDs, c.ID)
				}
			}
			if !strings.EqualFold(strings.TrimSpace(c.Kind), "GROUP") {
				if c.BotID == botID {
					directConvIDs = append(directConvIDs, c.ID)
				}
			} else {
				rem := 0
				for _, mid := range c.MemberBotIDs {
					if mid != botID {
						rem++
					}
				}
				if rem == 0 {
					emptyGroupIDs = append(emptyGroupIDs, c.ID)
				} else {
					updatedGroupIDs = append(updatedGroupIDs, c.ID)
				}
			}
		}
		for _, b := range d.Bots {
			if b.ID == botID {
				continue
			}
			for _, pid := range b.AuthorizedPeerIDs {
				if pid == botID {
					updatedPeerIDs = append(updatedPeerIDs, b.ID)
					break
				}
			}
		}
	})

	for _, cid := range activeConvIDs {
		e.StopBotRun(cid)
	}
	e.CloseBrowserSession(botID)

	// 1. Delete the Bot contact itself.
	e.store.MutateAndEmit("botDelete", func(d *store.DiskState) proto.DeltaPatch {
		out := make([]proto.BotContact, 0, len(d.Bots))
		for _, b := range d.Bots {
			if b.ID != botID {
				out = append(out, b)
			}
		}
		d.Bots = out
		return proto.DeltaPatch{DeletedBotID: botID}
	})

	// 2. Delete direct conversations & empty groups that belonged solely to this Bot.
	for _, cid := range append(directConvIDs, emptyGroupIDs...) {
		targetCID := cid
		e.store.MutateAndEmit("botConvDelete", func(d *store.DiskState) proto.DeltaPatch {
			removed := false
			out := make([]proto.BotConversation, 0, len(d.BotConversations))
			for _, c := range d.BotConversations {
				if c.ID == targetCID {
					removed = true
					continue
				}
				out = append(out, c)
			}
			if !removed {
				return proto.DeltaPatch{}
			}
			d.BotConversations = out
			return proto.DeltaPatch{DeletedBotConvID: targetCID}
		})
	}

	// 3. Remove deleted Bot from remaining group conversations (transferring lead BotID if needed).
	for _, gid := range updatedGroupIDs {
		targetGID := gid
		e.store.MutateAndEmit("botConvUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.BotConversations {
				if d.BotConversations[i].ID == targetGID {
					c := d.BotConversations[i]
					nextMembers := make([]string, 0, len(c.MemberBotIDs))
					changed := false
					for _, mid := range c.MemberBotIDs {
						if mid == botID {
							changed = true
							continue
						}
						nextMembers = append(nextMembers, mid)
					}
					if c.BotID == botID {
						changed = true
						if len(nextMembers) > 0 {
							c.BotID = nextMembers[0]
						} else {
							c.BotID = ""
						}
					}
					if !changed {
						return proto.DeltaPatch{}
					}
					c.MemberBotIDs = nextMembers
					c.MessageSeq++
					d.BotConversations[i] = c
					return proto.DeltaPatch{BotConv: &c}
				}
			}
			return proto.DeltaPatch{}
		})
	}

	// 4. Strip deleted Bot from peers' AuthorizedPeerIDs.
	for _, pid := range updatedPeerIDs {
		targetPID := pid
		e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for bi := range d.Bots {
				if d.Bots[bi].ID == targetPID {
					nextAuth := make([]string, 0, len(d.Bots[bi].AuthorizedPeerIDs))
					changed := false
					for _, ap := range d.Bots[bi].AuthorizedPeerIDs {
						if ap == botID {
							changed = true
							continue
						}
						nextAuth = append(nextAuth, ap)
					}
					if !changed {
						return proto.DeltaPatch{}
					}
					d.Bots[bi].AuthorizedPeerIDs = nextAuth
					cp := d.Bots[bi]
					return proto.DeltaPatch{Bot: &cp}
				}
			}
			return proto.DeltaPatch{}
		})
	}

	// 5. Remove ~/.milo/bots/<safeID>/ on disk and invalidate in-memory caches.
	if safe := safeIdentifier(botID); safe != "" && e.store != nil && strings.TrimSpace(e.store.DataDir()) != "" {
		botDir := filepath.Join(e.store.DataDir(), "bots", safe)
		_ = os.RemoveAll(botDir)
		e.memoryMu.Lock()
		delete(e.archiveCache, filepath.Join(botDir, "memory_archive.jsonl"))
		delete(e.routingStatsCache, filepath.Join(botDir, "routing_stats.json"))
		e.memoryMu.Unlock()
	}
}

// ---------- Helpers ----------

func pickDefaultEngine(subs []proto.ProviderSubscription, catalog []proto.ModelOption) (string, string) {
	firstModel := func(prov string) string {
		for _, m := range catalog {
			if m.Provider == prov {
				return m.Name
			}
		}
		return ""
	}
	for _, s := range subs {
		if s.Installed && s.IsEnabled {
			if m := firstModel(s.Provider); m != "" {
				return s.Provider, m
			}
		}
	}
	if len(catalog) > 0 {
		return catalog[0].Provider, catalog[0].Name
	}
	return "Claude", "Claude Sonnet 4.6"
}

func pickWorkerEngineFromState(preferredProv string, subs []proto.ProviderSubscription, catalog []proto.ModelOption, fallbackSlot int) (string, string) {
	auth := make(map[string]bool, len(subs))
	var enabledList []string
	for _, s := range subs {
		if s.Installed && s.IsEnabled {
			auth[s.Provider] = true
			enabledList = append(enabledList, s.Provider)
		}
	}
	firstModel := func(prov string) string {
		for _, m := range catalog {
			if m.Provider == prov {
				return m.Name
			}
		}
		return ""
	}
	if auth[preferredProv] {
		if m := firstModel(preferredProv); m != "" {
			return preferredProv, m
		}
	}
	if len(enabledList) > 0 {
		p := enabledList[fallbackSlot%len(enabledList)]
		if m := firstModel(p); m != "" {
			return p, m
		}
	}
	return pickDefaultEngine(subs, catalog)
}

func truncateOneLine(s string, maxRunes int) string {
	s = strings.ReplaceAll(s, "\r\n", " ")
	s = strings.ReplaceAll(s, "\n", " ")
	s = strings.TrimSpace(s)
	r := []rune(s)
	if len(r) > maxRunes {
		return string(r[:maxRunes]) + "…"
	}
	return s
}

func ParseJSONInt(v string, def int) int {
	n, err := strconv.Atoi(v)
	if err != nil {
		return def
	}
	return n
}

// Keep unused imports clean if needed
var _ = json.Marshal

// ChatApprovalTimeout bounds how long a chat turn waits for the user to answer an approval card.
const ChatApprovalTimeout = 10 * time.Minute

// requestChatApproval shows a PENDING approval card on the assistant message and blocks until the
// user approves/rejects it (chat.resolveApproval), the turn is stopped, or the request times out.
func (e *Engine) requestChatApproval(ctx context.Context, sid, aID string, r providers.PermissionRequest) bool {
	if strings.TrimSpace(sid) == "" || strings.TrimSpace(aID) == "" {
		return false
	}
	releaseGate, ok := e.acquireApprovalGate(ctx, "chat:"+sid+":"+aID)
	if !ok {
		return false
	}
	defer releaseGate()
	if ctx.Err() != nil {
		return false
	}

	cardID := e.store.NextID("cappr")
	key := "chat:" + cardID
	ch := make(chan bool, 1)
	e.mu.Lock()
	e.approvalWaiters[key] = ch
	e.mu.Unlock()
	defer func() {
		e.mu.Lock()
		delete(e.approvalWaiters, key)
		e.mu.Unlock()
	}()

	card := proto.BotApprovalCard{
		ID:             cardID,
		Title:          r.Title,
		HostName:       discovery.DefaultHostName(),
		CommandPreview: r.Detail,
		RiskLabel:      r.Risk,
		Decision:       "PENDING",
	}
	e.setChatApprovalCard(sid, aID, card)

	lang := e.store.AppLanguage()
	sessTitle := i18n.T(lang, "会话", "Chat")
	var sessProjectID string
	e.store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == sid {
				if strings.TrimSpace(s.Title) != "" {
					sessTitle = strings.TrimSpace(s.Title)
				}
				if s.ProjectID != nil {
					sessProjectID = strings.TrimSpace(*s.ProjectID)
				}
				break
			}
		}
	})
	approvalTitle := strings.TrimSpace(r.Title)
	if approvalTitle == "" {
		approvalTitle = i18n.T(lang, "允许执行此工具操作", "Approve tool action")
	}
	approvalPreview := strings.TrimSpace(r.Detail)
	if approvalPreview == "" {
		approvalPreview = strings.TrimSpace(r.ToolName)
	}
	approvalBody := proto.StripMarkdownForNotification(approvalTitle)
	if approvalPreview != "" {
		approvalBody += " · " + proto.FormatNotificationText(approvalPreview, 70)
	}
	e.store.BroadcastEnvelope(proto.RpcEnvelope{
		Type: proto.EventNotify,
		Notify: &proto.NotifyEvent{
			Kind:             "approval_required",
			Title:            proto.StripMarkdownForNotification(sessTitle + i18n.T(lang, " 等待审批", " awaiting approval")),
			Body:             approvalBody,
			TargetID:         sid,
			TargetType:       "session",
			SenderID:         sid,
			SenderName:       proto.StripMarkdownForNotification(sessTitle),
			ConversationName: proto.StripMarkdownForNotification(sessTitle),
			BubbleID:         aID,
			ProjectID:        sessProjectID,
		},
		TimestampMs: time.Now().UnixMilli(),
	})

	approved := false
	timer := time.NewTimer(ChatApprovalTimeout)
	defer timer.Stop()
	select {
	case v := <-ch:
		approved = v
	case <-ctx.Done():
	case <-timer.C:
	}
	card.Decision = "REJECTED"
	if approved {
		card.Decision = "APPROVED"
	}
	e.setChatApprovalCard(sid, aID, card)
	return approved
}

func (e *Engine) setChatApprovalCard(sid, aID string, card proto.BotApprovalCard) {
	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID != sid {
				continue
			}
			for mi := range d.Sessions[i].Messages {
				if d.Sessions[i].Messages[mi].ID == aID {
					cur := d.Sessions[i].Messages[mi].ApprovalCard
					if card.Decision != "PENDING" && cur != nil {
						if cur.ID != card.ID {
							return proto.DeltaPatch{}
						}
						if cur.Decision == card.Decision {
							return proto.DeltaPatch{}
						}
					}
					c := card
					d.Sessions[i].Messages[mi].ApprovalCard = &c
					d.Sessions[i].MessageSeq++
					cp := d.Sessions[i]
					return proto.DeltaPatch{Session: &cp}
				}
			}
		}
		return proto.DeltaPatch{}
	})
}

// ResolveChatApproval delivers the user's decision for a pending chat approval card. It returns false
// when no turn is waiting on that card (already decided, timed out, or daemon restarted).
func (e *Engine) ResolveChatApproval(cardID string, approve bool) bool {
	e.mu.Lock()
	ch := e.approvalWaiters["chat:"+strings.TrimSpace(cardID)]
	e.mu.Unlock()
	if ch == nil {
		return false
	}
	select {
	case ch <- approve:
	default:
	}
	return true
}
