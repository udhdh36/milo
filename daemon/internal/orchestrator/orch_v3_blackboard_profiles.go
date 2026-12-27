package orchestrator

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

// BlackboardEntry represents a single shared finding or note visible across all subagents of a parent session.
type BlackboardEntry struct {
	Key         string `json:"key"`
	Value       string `json:"value"`
	Author      string `json:"author"`
	Version     int    `json:"version"`
	UpdatedAtMs int64  `json:"updatedAtMs"`
}

// FileClaim represents an advisory file write lock held by a running subagent to prevent parallel edit collisions.
type FileClaim struct {
	Path        string `json:"path"`
	OwnerID     string `json:"ownerId"`
	OwnerLabel  string `json:"ownerLabel,omitempty"`
	ClaimedAtMs int64  `json:"claimedAtMs"`
}

type sessionBlackboard struct {
	Entries map[string]BlackboardEntry
	Claims  map[string]FileClaim
}

// OrchestratorProfile is a named reusable subagent launch bundle (stored in ~/.milo/orchestrator_profiles.json).
type OrchestratorProfile struct {
	Name            string `json:"name"`
	Description     string `json:"description,omitempty"`
	Provider        string `json:"provider,omitempty"`
	Model           string `json:"model"`
	FallbackModel   string `json:"fallbackModel,omitempty"`
	ReasoningEffort string `json:"reasoningEffort,omitempty"`
	Isolation       string `json:"isolation,omitempty"` // local | read_only | worktree
	Role            string `json:"role,omitempty"`
	SystemHint      string `json:"systemHint,omitempty"`
	BuiltIn         bool   `json:"builtIn,omitempty"`
}

func (e *Engine) getOrCreateBlackboardLocked(parentID string) *sessionBlackboard {
	bb, ok := e.blackboards[parentID]
	if !ok || bb == nil {
		bb = &sessionBlackboard{
			Entries: make(map[string]BlackboardEntry),
			Claims:  make(map[string]FileClaim),
		}
		e.blackboards[parentID] = bb
	}
	return bb
}

// BlackboardPut writes or updates a shared note under parentSessionID, incrementing its version atomically.
func (e *Engine) BlackboardPut(parentSessionID, author, key, value string) (BlackboardEntry, error) {
	pid := strings.TrimSpace(parentSessionID)
	k := strings.TrimSpace(key)
	if pid == "" || k == "" {
		return BlackboardEntry{}, errors.New("parentSessionId and key are required")
	}
	if len(k) > 120 {
		return BlackboardEntry{}, errors.New("key is too long (max 120 chars)")
	}
	val := truncateRunes(value, 8000)
	auth := strings.TrimSpace(author)
	if auth == "" {
		auth = "parent"
	}

	e.mu.Lock()
	defer e.mu.Unlock()
	bb := e.getOrCreateBlackboardLocked(pid)
	prev := bb.Entries[k]
	if prev.Version == 0 && len(bb.Entries) >= 128 {
		return BlackboardEntry{}, errors.New("blackboard entry limit reached (max 128 keys per session)")
	}
	entry := BlackboardEntry{
		Key:         k,
		Value:       val,
		Author:      auth,
		Version:     prev.Version + 1,
		UpdatedAtMs: time.Now().UnixMilli(),
	}
	bb.Entries[k] = entry
	return entry, nil
}

// BlackboardGet reads one key from the parent session's shared blackboard.
func (e *Engine) BlackboardGet(parentSessionID, key string) (BlackboardEntry, bool) {
	pid := strings.TrimSpace(parentSessionID)
	k := strings.TrimSpace(key)
	e.mu.Lock()
	defer e.mu.Unlock()
	bb := e.blackboards[pid]
	if bb == nil {
		return BlackboardEntry{}, false
	}
	entry, ok := bb.Entries[k]
	return entry, ok
}

// BlackboardList returns all shared notes and active file claims for a parent session.
func (e *Engine) BlackboardList(parentSessionID string) ([]BlackboardEntry, []FileClaim) {
	pid := strings.TrimSpace(parentSessionID)
	e.mu.Lock()
	defer e.mu.Unlock()
	bb := e.blackboards[pid]
	if bb == nil {
		return nil, nil
	}
	entries := make([]BlackboardEntry, 0, len(bb.Entries))
	for _, en := range bb.Entries {
		entries = append(entries, en)
	}
	sort.Slice(entries, func(i, j int) bool { return entries[i].Key < entries[j].Key })

	claims := make([]FileClaim, 0, len(bb.Claims))
	for _, cl := range bb.Claims {
		claims = append(claims, cl)
	}
	sort.Slice(claims, func(i, j int) bool { return claims[i].Path < claims[j].Path })
	return entries, claims
}

func normalizeClaimPath(raw string) string {
	p := strings.TrimSpace(raw)
	if p == "" {
		return ""
	}
	return filepath.Clean(p)
}

// ClaimFile acquires an advisory file lock for ownerID within parentSessionID's shared blackboard.
// Returns (claim, conflictOwner, acquired, err).
func (e *Engine) ClaimFile(parentSessionID, ownerID, ownerLabel, rawPath string) (FileClaim, *FileClaim, bool, error) {
	pid := strings.TrimSpace(parentSessionID)
	oid := strings.TrimSpace(ownerID)
	p := normalizeClaimPath(rawPath)
	if pid == "" || oid == "" || p == "" {
		return FileClaim{}, nil, false, errors.New("parentSessionId, ownerId, and path are required")
	}

	e.mu.Lock()
	defer e.mu.Unlock()
	bb := e.getOrCreateBlackboardLocked(pid)
	if existing, ok := bb.Claims[p]; ok && existing.OwnerID != oid {
		cp := existing
		return FileClaim{}, &cp, false, nil
	}
	cl := FileClaim{
		Path:        p,
		OwnerID:     oid,
		OwnerLabel:  strings.TrimSpace(ownerLabel),
		ClaimedAtMs: time.Now().UnixMilli(),
	}
	bb.Claims[p] = cl
	return cl, nil, true, nil
}

// ReleaseFile releases one advisory file lock held by ownerID (or all locks held by ownerID if rawPath is empty).
func (e *Engine) ReleaseFile(parentSessionID, ownerID, rawPath string) int {
	pid := strings.TrimSpace(parentSessionID)
	oid := strings.TrimSpace(ownerID)
	p := normalizeClaimPath(rawPath)
	e.mu.Lock()
	defer e.mu.Unlock()
	bb := e.blackboards[pid]
	if bb == nil {
		return 0
	}
	released := 0
	if p != "" {
		if existing, ok := bb.Claims[p]; ok && (oid == "" || existing.OwnerID == oid) {
			delete(bb.Claims, p)
			released++
		}
		return released
	}
	for k, existing := range bb.Claims {
		if existing.OwnerID == oid {
			delete(bb.Claims, k)
			released++
		}
	}
	return released
}

func (e *Engine) releaseFileClaimsForSubagent(subagentID string) {
	oid := strings.TrimSpace(subagentID)
	if oid == "" {
		return
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	for _, bb := range e.blackboards {
		if bb == nil {
			continue
		}
		for k, cl := range bb.Claims {
			if cl.OwnerID == oid {
				delete(bb.Claims, k)
			}
		}
	}
}

// ---------- Named Agent Profiles ----------

func (e *Engine) profilesPath() string {
	return filepath.Join(e.store.DataDir(), "orchestrator_profiles.json")
}

func defaultBuiltInProfiles(models []OrchestratorModelInfo) []OrchestratorProfile {
	// Dynamically bind built-in profiles to the host's actual healthy enabled models.
	pick := func(hints ...string) (string, string) {
		for _, h := range hints {
			if m, err := ResolveOrchestratorModel(models, "", h); err == nil && m.QuotaStatus != "exhausted" {
				return m.Provider, m.Name
			}
		}
		for _, m := range models {
			if m.QuotaStatus != "exhausted" {
				return m.Provider, m.Name
			}
		}
		if len(models) > 0 {
			return models[0].Provider, models[0].Name
		}
		return "", ""
	}
	p1, m1 := pick("GPT-6.2-Sol", "Gemini 4 Neon", "DeepSeek V4.1 Flash")
	p2, m2 := pick("Gemini 4 Hydrogen", "Gemini 4 Neon", "GPT-6.2-Sol")
	p3, m3 := pick("Gemini 4 Carbon", "GPT-6.2-Astra", "DeepSeek V4.1 Flash")

	var out []OrchestratorProfile
	if m1 != "" {
		out = append(out, OrchestratorProfile{
			Name:            "reviewer",
			Description:     "毒舌独立代码/方案审查员（只读沙箱，优先跨模型视角）",
			Provider:        p1,
			Model:           m1,
			FallbackModel:   m2,
			ReasoningEffort: "HIGH",
			Isolation:       "read_only",
			Role:            "交叉审查",
			SystemHint:      "请以极其严格、挑剔的独立审查者视角寻找边界漏洞、竞态、安全隐患与更优解，不要客套。",
			BuiltIn:         true,
		})
	}
	if m2 != "" {
		out = append(out, OrchestratorProfile{
			Name:            "researcher",
			Description:     "旗舰多模态深度调研专家（只读沙箱，输出结构化证据）",
			Provider:        p2,
			Model:           m2,
			FallbackModel:   m1,
			ReasoningEffort: "HIGH",
			Isolation:       "read_only",
			Role:            "深度调研",
			SystemHint:      "请以严谨调研员身份收集事实依据、权衡利弊，并明确区分已验证事实与推测。",
			BuiltIn:         true,
		})
	}
	if m1 != "" {
		out = append(out, OrchestratorProfile{
			Name:            "implementer",
			Description:     "独立 Git Worktree 隔离编码实施专家",
			Provider:        p1,
			Model:           m1,
			FallbackModel:   m2,
			ReasoningEffort: "HIGH",
			Isolation:       "worktree",
			Role:            "隔离实施",
			SystemHint:      "请在隔离 Worktree 内完成最小且完备的代码改动，并说明验证方法与改动文件清单。",
			BuiltIn:         true,
		})
	}
	if m3 != "" {
		out = append(out, OrchestratorProfile{
			Name:            "fast",
			Description:     "高速轻量模型，适合快速检索、摘要与对照验证",
			Provider:        p3,
			Model:           m3,
			FallbackModel:   m1,
			ReasoningEffort: "LOW",
			Isolation:       "read_only",
			Role:            "高速检索",
			BuiltIn:         true,
		})
	}
	return out
}

func (e *Engine) loadCustomProfilesLocked() []OrchestratorProfile {
	raw, err := os.ReadFile(e.profilesPath())
	if err != nil {
		return nil
	}
	var list []OrchestratorProfile
	if json.Unmarshal(raw, &list) != nil {
		return nil
	}
	return list
}

func (e *Engine) saveCustomProfilesLocked(list []OrchestratorProfile) error {
	raw, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	target := e.profilesPath()
	dir := filepath.Dir(target)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	f, err := os.CreateTemp(dir, "orchestrator_profiles.*.tmp")
	if err != nil {
		return err
	}
	tmp := f.Name()
	_ = f.Chmod(0o600)
	if _, wErr := f.Write(raw); wErr != nil {
		_ = f.Close()
		_ = os.Remove(tmp)
		return wErr
	}
	if cErr := f.Close(); cErr != nil {
		_ = os.Remove(tmp)
		return cErr
	}
	if rErr := os.Rename(tmp, target); rErr != nil {
		_ = os.Remove(tmp)
		return rErr
	}
	return nil
}

// ListProfiles returns merged custom profiles (stored in ~/.milo/orchestrator_profiles.json) + dynamic built-in defaults.
func (e *Engine) ListProfiles() []OrchestratorProfile {
	models := e.ListOrchestratorModels()
	e.profileMu.Lock()
	custom := e.loadCustomProfilesLocked()
	e.profileMu.Unlock()
	builtIn := defaultBuiltInProfiles(models)

	byName := make(map[string]OrchestratorProfile, len(builtIn)+len(custom))
	order := make([]string, 0, len(builtIn)+len(custom))
	for _, p := range custom {
		key := strings.ToLower(strings.TrimSpace(p.Name))
		if key == "" {
			continue
		}
		p.BuiltIn = false
		if _, ok := byName[key]; !ok {
			order = append(order, key)
		}
		byName[key] = p
	}
	for _, p := range builtIn {
		key := strings.ToLower(strings.TrimSpace(p.Name))
		if _, exists := byName[key]; !exists {
			order = append(order, key)
			byName[key] = p
		}
	}
	out := make([]OrchestratorProfile, 0, len(order))
	for _, k := range order {
		out = append(out, byName[k])
	}
	return out
}

// UpsertProfile saves or updates a named user profile in ~/.milo/orchestrator_profiles.json.
func (e *Engine) UpsertProfile(p OrchestratorProfile) (OrchestratorProfile, error) {
	p.Name = strings.TrimSpace(p.Name)
	p.Model = strings.TrimSpace(p.Model)
	if p.Name == "" || p.Model == "" {
		return OrchestratorProfile{}, errors.New("profile name and model are required")
	}
	p.BuiltIn = false
	e.profileMu.Lock()
	defer e.profileMu.Unlock()
	custom := e.loadCustomProfilesLocked()
	updated := false
	for i := range custom {
		if strings.EqualFold(custom[i].Name, p.Name) {
			custom[i] = p
			updated = true
			break
		}
	}
	if !updated {
		custom = append(custom, p)
	}
	if err := e.saveCustomProfilesLocked(custom); err != nil {
		return OrchestratorProfile{}, err
	}
	return p, nil
}

// DeleteProfile removes a custom profile by name.
func (e *Engine) DeleteProfile(name string) bool {
	target := strings.TrimSpace(name)
	if target == "" {
		return false
	}
	e.profileMu.Lock()
	defer e.profileMu.Unlock()
	custom := e.loadCustomProfilesLocked()
	filtered := custom[:0]
	removed := false
	for _, p := range custom {
		if strings.EqualFold(p.Name, target) {
			removed = true
			continue
		}
		filtered = append(filtered, p)
	}
	if !removed {
		return false
	}
	_ = e.saveCustomProfilesLocked(filtered)
	return true
}

func (e *Engine) resolveProfileByName(name string) *OrchestratorProfile {
	q := strings.TrimSpace(name)
	if q == "" {
		return nil
	}
	for _, p := range e.ListProfiles() {
		if strings.EqualFold(p.Name, q) {
			cp := p
			return &cp
		}
	}
	return nil
}

// ListOrchestratorHosts returns local and configured remote hosts from Milo's workspace state.
func (e *Engine) ListOrchestratorHosts() []proto.ConnectedHost {
	snap := e.store.Snapshot()
	if len(snap.ConnectedHosts) > 0 {
		return append([]proto.ConnectedHost(nil), snap.ConnectedHosts...)
	}
	hi := e.store.HostInfo()
	return []proto.ConnectedHost{
		{
			ID:          "local",
			Name:        hi.Name,
			Platform:    hi.Platform,
			StatusLabel: "在线（本机）",
			IsCurrent:   true,
			OSKind:      hi.OSKind,
			Endpoint:    fmt.Sprintf("http://127.0.0.1:%d", hi.Port),
			ServerID:    hi.ServerID,
		},
	}
}
