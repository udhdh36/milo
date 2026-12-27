package orchestrator

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

const (
	maxHotMemoryBullets = 30
	maxHotMemoryRunes   = 2400
	maxUserProfileRunes = 3000
	maxArchiveEntries   = 600

	memSecStyle    = "偏好与沟通风格"
	memSecDecision = "长期目标与项目决策"
	memSecLessons  = "经验教训与避坑"
)

// ArchiveMemoryEntry represents a durable L2 archived memory item stored in
// ~/.milo/bots/<botId>/memory_archive.jsonl and indexed on demand with BM25.
type ArchiveMemoryEntry struct {
	ID             string   `json:"id"`
	Section        string   `json:"section"`
	Text           string   `json:"text"`
	Tags           []string `json:"tags,omitempty"`
	SourceConvID   string   `json:"sourceConvId,omitempty"`
	CreatedAtMs    int64    `json:"createdAtMs"`
	LastAccessedMs int64    `json:"lastAccessedMs"`
	AccessCount    int      `json:"accessCount"`
	Weight         float64  `json:"weight"`
}

// MemorySearchHit is returned by SearchBotMemories across L1 hot memory and L2 archive.
type MemorySearchHit struct {
	Tier    string  `json:"tier"` // "L1_HOT" | "L2_ARCHIVE"
	Section string  `json:"section"`
	Text    string  `json:"text"`
	Score   float64 `json:"score"`
}

// SkillDocument represents an L3 reusable procedural SOP stored in ~/.milo/skills/<slug>.md.
type SkillDocument struct {
	Slug          string   `json:"slug"`
	Name          string   `json:"name"`
	BotID         string   `json:"botId,omitempty"` // empty means shared across all bots
	Triggers      []string `json:"triggers,omitempty"`
	Summary       string   `json:"summary"`
	StepsMarkdown string   `json:"stepsMarkdown"`
	UpdatedAtMs   int64    `json:"updatedAtMs"`
}

// MemoryDiffOp describes one atomic evolution operation produced by the LLM Reflector.
type MemoryDiffOp struct {
	Action   string `json:"action"` // add | update | delete
	Section  string `json:"section,omitempty"`
	Content  string `json:"content,omitempty"`
	Replaces string `json:"replaces,omitempty"`
}

// MemoryReflectionPlan is the structured output of the async LLM Memory Reflector.
type MemoryReflectionPlan struct {
	Noop    bool           `json:"noop"`
	BotOps  []MemoryDiffOp `json:"bot_ops,omitempty"`
	UserOps []MemoryDiffOp `json:"user_ops,omitempty"`
}

type memoryReflectorFunc func(ctx context.Context, bot proto.BotContact, userProfileMD, userPrompt, assistantReply, reactionEmoji string) (MemoryReflectionPlan, error)

// SetMemoryReflectorForTest injects a deterministic reflector function for unit tests.
func (e *Engine) SetMemoryReflectorForTest(fn memoryReflectorFunc) {
	e.mu.Lock()
	e.memoryReflectorFn = fn
	e.mu.Unlock()
}

// ---------- Safe File Helpers ----------

func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), ".milo-tmp-*")
	if err != nil {
		return err
	}
	tmpPath := tmp.Name()
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpPath)
		return err
	}
	if err := tmp.Chmod(perm); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmpPath)
		return err
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmpPath)
		return err
	}
	if err := os.Rename(tmpPath, path); err != nil {
		_ = os.Remove(tmpPath)
		return err
	}
	return nil
}

func safeIdentifier(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" || s == "." || s == ".." || strings.ContainsAny(s, `/\`) || strings.Contains(s, "..") {
		return ""
	}
	return s
}

func sanitizeSkillSlug(raw string) string {
	s := strings.ToLower(strings.TrimSpace(raw))
	var b strings.Builder
	lastDash := false
	for _, r := range s {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
			lastDash = false
		} else if !lastDash && b.Len() > 0 {
			b.WriteByte('-')
			lastDash = true
		}
		if b.Len() >= 64 {
			break
		}
	}
	out := strings.Trim(b.String(), "-")
	if out == "" {
		out = fmt.Sprintf("skill-%d", time.Now().UnixMilli())
	}
	return out
}

// ---------- Structured Markdown Memory Parser & Serializer ----------

type memorySection struct {
	Heading string
	Items   []string
}

func normalizeMemorySectionName(raw string) string {
	s := strings.TrimSpace(strings.TrimLeft(raw, "#"))
	switch {
	case s == "":
		return memSecDecision
	case strings.Contains(s, "风格") || strings.Contains(s, "偏好") || strings.Contains(s, "语气") || strings.Contains(s, "沟通"):
		return memSecStyle
	case strings.Contains(s, "教训") || strings.Contains(s, "避坑") || strings.Contains(s, "错误") || strings.Contains(s, "反思"):
		return memSecLessons
	case strings.Contains(s, "目标") || strings.Contains(s, "决策") || strings.Contains(s, "项目") || strings.Contains(s, "约定") || strings.Contains(s, "准则"):
		return memSecDecision
	default:
		return s
	}
}

func parseMemoryMarkdown(md string) (title string, sections []memorySection) {
	title = "# MEMORY.md"
	normalized := strings.ReplaceAll(md, "\r\n", "\n")
	curIdx := -1
	ensureSection := func(heading string) int {
		h := strings.TrimSpace(heading)
		for i := range sections {
			if sections[i].Heading == h {
				return i
			}
		}
		sections = append(sections, memorySection{Heading: h})
		return len(sections) - 1
	}

	for _, rawLine := range strings.Split(normalized, "\n") {
		line := strings.TrimSpace(rawLine)
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "# ") {
			title = line
			continue
		}
		if strings.HasPrefix(line, "## ") {
			curIdx = ensureSection(strings.TrimSpace(strings.TrimPrefix(line, "## ")))
			continue
		}
		var item string
		switch {
		case strings.HasPrefix(line, "- "):
			item = strings.TrimSpace(strings.TrimPrefix(line, "- "))
		case strings.HasPrefix(line, "* "):
			item = strings.TrimSpace(strings.TrimPrefix(line, "* "))
		default:
			continue
		}
		if item == "" {
			continue
		}
		if curIdx < 0 {
			curIdx = ensureSection(memSecDecision)
		}
		dup := false
		for _, ex := range sections[curIdx].Items {
			if ex == item {
				dup = true
				break
			}
		}
		if !dup {
			sections[curIdx].Items = append(sections[curIdx].Items, item)
		}
	}
	return title, sections
}

func renderMemoryMarkdown(title string, sections []memorySection) string {
	if strings.TrimSpace(title) == "" {
		title = "# MEMORY.md"
	}
	var sb strings.Builder
	sb.WriteString(title)
	sb.WriteString("\n")
	for _, sec := range sections {
		if len(sec.Items) == 0 {
			continue
		}
		sb.WriteString("\n## ")
		sb.WriteString(sec.Heading)
		sb.WriteString("\n")
		for _, item := range sec.Items {
			sb.WriteString("- ")
			sb.WriteString(item)
			sb.WriteString("\n")
		}
	}
	return strings.TrimRight(sb.String(), "\n") + "\n"
}

func normalizeCompareText(s string) string {
	var b strings.Builder
	for _, r := range strings.ToLower(strings.TrimSpace(s)) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func tokenJaccard(a, b string) float64 {
	ta := tokenizeForMemory(a)
	tb := tokenizeForMemory(b)
	if len(ta) == 0 || len(tb) == 0 {
		return 0
	}
	setA := make(map[string]bool, len(ta))
	for _, t := range ta {
		setA[t] = true
	}
	setB := make(map[string]bool, len(tb))
	for _, t := range tb {
		setB[t] = true
	}
	inter := 0
	for t := range setA {
		if setB[t] {
			inter++
		}
	}
	union := len(setA) + len(setB) - inter
	if union == 0 {
		return 0
	}
	return float64(inter) / float64(union)
}

func applyOpsToSections(sections []memorySection, ops []MemoryDiffOp, normalizeSec func(string) string) ([]memorySection, []ArchiveMemoryEntry, bool) {
	changed := false
	var archived []ArchiveMemoryEntry
	nowMs := time.Now().UnixMilli()

	findSection := func(heading string) int {
		for i := range sections {
			if sections[i].Heading == heading {
				return i
			}
		}
		sections = append(sections, memorySection{Heading: heading})
		return len(sections) - 1
	}

	for _, op := range ops {
		action := strings.ToLower(strings.TrimSpace(op.Action))
		content := strings.TrimSpace(strings.TrimLeft(op.Content, "-* "))
		replaces := strings.TrimSpace(strings.TrimLeft(op.Replaces, "-* "))
		secName := normalizeSec(op.Section)

		switch action {
		case "delete", "forget", "remove":
			target := content
			if target == "" {
				target = replaces
			}
			if target == "" {
				continue
			}
			normTarget := normalizeCompareText(target)
			for si := range sections {
				kept := make([]string, 0, len(sections[si].Items))
				for _, item := range sections[si].Items {
					normItem := normalizeCompareText(item)
					if normItem == normTarget ||
						(utf8.RuneCountInString(normTarget) >= 4 && strings.Contains(normItem, normTarget)) ||
						tokenJaccard(item, target) >= 0.68 {
						changed = true
						continue
					}
					kept = append(kept, item)
				}
				sections[si].Items = kept
			}

		case "update", "replace":
			if content == "" {
				continue
			}
			replaced := false
			normRep := normalizeCompareText(replaces)
			if normRep != "" {
				for si := range sections {
					for ii, item := range sections[si].Items {
						normItem := normalizeCompareText(item)
						if normItem == normRep ||
							(utf8.RuneCountInString(normRep) >= 4 && strings.Contains(normItem, normRep)) ||
							tokenJaccard(item, replaces) >= 0.55 {
							if sections[si].Items[ii] != content {
								archived = append(archived, ArchiveMemoryEntry{
									ID:             fmt.Sprintf("arc_%d_%d", nowMs, len(archived)),
									Section:        sections[si].Heading,
									Text:           sections[si].Items[ii],
									CreatedAtMs:    nowMs,
									LastAccessedMs: nowMs,
									Weight:         0.6,
								})
								sections[si].Items[ii] = content
								changed = true
							}
							replaced = true
							break
						}
					}
					if replaced {
						break
					}
				}
			}
			if !replaced {
				// Fall through to semantic-deduped add
				action = "add"
			}
		}

		if action == "add" || action == "upsert" {
			if content == "" {
				continue
			}
			// Check across all sections for exact or near-duplicate entry; update in place if found.
			normNew := normalizeCompareText(content)
			dupHandled := false
			for si := range sections {
				for ii, item := range sections[si].Items {
					if normalizeCompareText(item) == normNew || tokenJaccard(item, content) >= 0.78 {
						if utf8.RuneCountInString(content) > utf8.RuneCountInString(item) && sections[si].Items[ii] != content {
							sections[si].Items[ii] = content
							changed = true
						}
						dupHandled = true
						break
					}
				}
				if dupHandled {
					break
				}
			}
			if !dupHandled {
				idx := findSection(secName)
				// Prepend newest insights at the top of the section so they stay warm & visible.
				sections[idx].Items = append([]string{content}, sections[idx].Items...)
				changed = true
			}
		}
	}

	return sections, archived, changed
}

func enforceHotMemoryBudget(title string, sections []memorySection, maxBullets, maxRunes int) ([]memorySection, []ArchiveMemoryEntry) {
	var demoted []ArchiveMemoryEntry
	nowMs := time.Now().UnixMilli()

	countBullets := func() int {
		n := 0
		for _, s := range sections {
			n += len(s.Items)
		}
		return n
	}

	for countBullets() > maxBullets || utf8.RuneCountInString(renderMemoryMarkdown(title, sections)) > maxRunes {
		// Evict oldest (tail) item from the section with the most items.
		bestSec := -1
		bestLen := 0
		for i, s := range sections {
			if len(s.Items) > bestLen {
				bestLen = len(s.Items)
				bestSec = i
			}
		}
		if bestSec < 0 || bestLen == 0 {
			break
		}
		// Never empty everything if a single huge item remains; stop once total bullets <= 1.
		if countBullets() <= 1 {
			break
		}
		evicted := sections[bestSec].Items[bestLen-1]
		sections[bestSec].Items = sections[bestSec].Items[:bestLen-1]
		demoted = append(demoted, ArchiveMemoryEntry{
			ID:             fmt.Sprintf("arc_%d_%d", nowMs, len(demoted)),
			Section:        sections[bestSec].Heading,
			Text:           evicted,
			CreatedAtMs:    nowMs,
			LastAccessedMs: nowMs,
			Weight:         0.85,
		})
	}
	return sections, demoted
}

// ---------- L0: Cross-Bot Global User Profile (~/.milo/USER.md) ----------

func (e *Engine) userProfilePath() string {
	return filepath.Join(e.store.DataDir(), "USER.md")
}

// ReadUserProfileMD loads ~/.milo/USER.md (L0 cross-bot shared user profile).
func (e *Engine) ReadUserProfileMD() string {
	e.memoryMu.Lock()
	defer e.memoryMu.Unlock()
	raw, err := os.ReadFile(e.userProfilePath())
	if err != nil {
		return ""
	}
	txt := strings.TrimSpace(strings.ReplaceAll(string(raw), "\r\n", "\n"))
	return truncateUTF8WithSuffix(txt, maxUserProfileRunes*3, "")
}

func normalizeUserProfileSection(raw string) string {
	s := strings.TrimSpace(strings.TrimLeft(raw, "#"))
	switch {
	case s == "":
		return "基本信息与偏好"
	case strings.Contains(s, "技术") || strings.Contains(s, "工具") || strings.Contains(s, "工作") || strings.Contains(s, "工程"):
		return "技术栈与工作方式"
	case strings.Contains(s, "沟通") || strings.Contains(s, "雷区") || strings.Contains(s, "风格") || strings.Contains(s, "语气"):
		return "沟通偏好与雷区"
	default:
		return s
	}
}

// UpdateUserProfile applies structured add/update/delete/replace_all mutations to ~/.milo/USER.md.
func (e *Engine) UpdateUserProfile(ops []MemoryDiffOp) (string, bool, error) {
	if len(ops) == 0 {
		return e.ReadUserProfileMD(), false, nil
	}
	e.memoryMu.Lock()
	defer e.memoryMu.Unlock()

	path := e.userProfilePath()
	cur := ""
	if raw, err := os.ReadFile(path); err == nil {
		cur = string(raw)
	}
	title, sections := parseMemoryMarkdown(cur)
	if title == "# MEMORY.md" {
		title = "# USER.md"
	}
	sections, _, changed := applyOpsToSections(sections, ops, normalizeUserProfileSection)
	if !changed {
		return strings.TrimSpace(cur), false, nil
	}
	sections, _ = enforceHotMemoryBudget(title, sections, 32, maxUserProfileRunes)
	out := renderMemoryMarkdown(title, sections)
	if err := writeFileAtomic(path, []byte(out), 0o600); err != nil {
		return "", false, err
	}
	return out, true, nil
}

// ---------- L1 + L2: Bot Hot Memory & BM25 Archive ----------

func (e *Engine) botArchivePath(botID string) string {
	safe := safeIdentifier(botID)
	if safe == "" {
		return ""
	}
	return filepath.Join(e.store.DataDir(), "bots", safe, "memory_archive.jsonl")
}

type cachedArchiveBM25 struct {
	exists  bool
	mtime   int64
	size    int64
	entries []ArchiveMemoryEntry
	docTF   []map[string]int
	docLen  []float64
	df      map[string]int
	avgLen  float64
}

func buildArchiveBM25Index(entries []ArchiveMemoryEntry) *cachedArchiveBM25 {
	idx := &cachedArchiveBM25{
		entries: entries,
		docTF:   make([]map[string]int, len(entries)),
		docLen:  make([]float64, len(entries)),
		df:      make(map[string]int),
	}
	if len(entries) == 0 {
		idx.avgLen = 1
		return idx
	}
	totalLen := 0.0
	for i, it := range entries {
		toks := tokenizeForMemory(it.Section + " " + it.Text)
		idx.docLen[i] = float64(len(toks))
		totalLen += idx.docLen[i]
		tf := make(map[string]int, len(toks))
		for _, t := range toks {
			tf[t]++
		}
		idx.docTF[i] = tf
		for t := range tf {
			idx.df[t]++
		}
	}
	idx.avgLen = totalLen / float64(len(entries))
	if idx.avgLen < 1 {
		idx.avgLen = 1
	}
	return idx
}

func scoreArchiveBM25(query string, idx *cachedArchiveBM25) []float64 {
	if idx == nil || len(idx.entries) == 0 {
		return nil
	}
	qTokens := tokenizeForMemory(query)
	if len(qTokens) == 0 {
		return make([]float64, len(idx.entries))
	}
	qSet := make(map[string]struct{}, len(qTokens))
	for _, qt := range qTokens {
		qSet[qt] = struct{}{}
	}
	const k1 = 1.5
	const b = 0.75
	N := float64(len(idx.entries))
	avgLen := idx.avgLen
	scores := make([]float64, len(idx.entries))
	for i := range idx.entries {
		if idx.docLen[i] == 0 {
			continue
		}
		tf := idx.docTF[i]
		var s float64
		for qt := range qSet {
			f := float64(tf[qt])
			if f == 0 {
				continue
			}
			n := float64(idx.df[qt])
			idf := math.Log(1.0 + (N-n+0.5)/(n+0.5))
			denom := f + k1*(1.0-b+b*(idx.docLen[i]/avgLen))
			s += idf * ((f * (k1 + 1.0)) / denom)
		}
		scores[i] = s
	}
	return scores
}

func (e *Engine) loadArchiveBM25Locked(botID string) *cachedArchiveBM25 {
	p := e.botArchivePath(botID)
	if p == "" {
		return nil
	}
	var exists bool
	var mtime, size int64
	if st, sErr := os.Stat(p); sErr == nil && !st.IsDir() {
		exists = true
		mtime = st.ModTime().UnixNano()
		size = st.Size()
	}
	if e.archiveCache != nil {
		if c, ok := e.archiveCache[p]; ok && c.exists == exists && c.mtime == mtime && c.size == size {
			return c
		}
	}
	var entries []ArchiveMemoryEntry
	if exists {
		if f, err := os.Open(p); err == nil {
			sc := bufio.NewScanner(f)
			sc.Buffer(make([]byte, 8*1024), 512*1024)
			for sc.Scan() {
				line := strings.TrimSpace(sc.Text())
				if line == "" {
					continue
				}
				var item ArchiveMemoryEntry
				if json.Unmarshal([]byte(line), &item) == nil && strings.TrimSpace(item.Text) != "" {
					entries = append(entries, item)
				}
			}
			_ = f.Close()
		}
	}
	idx := buildArchiveBM25Index(entries)
	idx.exists = exists
	idx.mtime = mtime
	idx.size = size
	if e.archiveCache == nil {
		e.archiveCache = make(map[string]*cachedArchiveBM25)
	}
	e.archiveCache[p] = idx
	return idx
}

func (e *Engine) loadArchiveLocked(botID string) []ArchiveMemoryEntry {
	idx := e.loadArchiveBM25Locked(botID)
	if idx == nil || len(idx.entries) == 0 {
		return nil
	}
	out := make([]ArchiveMemoryEntry, len(idx.entries))
	copy(out, idx.entries)
	return out
}

func (e *Engine) saveArchiveLocked(botID string, entries []ArchiveMemoryEntry) error {
	p := e.botArchivePath(botID)
	if p == "" {
		return fmt.Errorf("invalid bot id")
	}
	if len(entries) > maxArchiveEntries {
		// Retain highest-value / most recent entries
		sort.SliceStable(entries, func(i, j int) bool {
			si := entries[i].Weight + float64(entries[i].AccessCount)*0.25 + float64(entries[i].LastAccessedMs)/1e14
			sj := entries[j].Weight + float64(entries[j].AccessCount)*0.25 + float64(entries[j].LastAccessedMs)/1e14
			return si > sj
		})
		entries = entries[:maxArchiveEntries]
	}
	var sb strings.Builder
	for _, it := range entries {
		b, err := json.Marshal(it)
		if err != nil {
			continue
		}
		sb.Write(b)
		sb.WriteByte('\n')
	}
	err := writeFileAtomic(p, []byte(sb.String()), 0o600)
	if e.archiveCache != nil {
		delete(e.archiveCache, p)
	}
	return err
}

func (e *Engine) appendArchiveEntries(botID string, items []ArchiveMemoryEntry) {
	if len(items) == 0 || safeIdentifier(botID) == "" {
		return
	}
	e.memoryMu.Lock()
	defer e.memoryMu.Unlock()
	existing := e.loadArchiveLocked(botID)
	seen := make(map[string]bool, len(existing))
	for _, ex := range existing {
		seen[normalizeCompareText(ex.Text)] = true
	}
	for _, it := range items {
		k := normalizeCompareText(it.Text)
		if k == "" || seen[k] {
			continue
		}
		seen[k] = true
		existing = append(existing, it)
	}
	_ = e.saveArchiveLocked(botID, existing)
}

// ApplyBotMemoryOps applies structured ADD / UPDATE / DELETE ops to a Bot's L1 MEMORY.md,
// automatically archives evicted/superseded entries to L2, syncs Bot.Memories & disk files.
func (e *Engine) ApplyBotMemoryOps(botID string, ops []MemoryDiffOp, updatedLabel string) (proto.BotContact, bool) {
	if safeIdentifier(botID) == "" || len(ops) == 0 {
		return proto.BotContact{}, false
	}
	if strings.TrimSpace(updatedLabel) == "" {
		updatedLabel = "刚刚自动进化"
	}
	var (
		updatedBot *proto.BotContact
		toArchive  []ArchiveMemoryEntry
		didChange  bool
	)

	e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Bots {
			if d.Bots[i].ID != botID {
				continue
			}
			b := d.Bots[i]
			title, sections := parseMemoryMarkdown(b.MemoryMarkdown)
			nextSections, superseded, changed := applyOpsToSections(sections, ops, normalizeMemorySectionName)
			if !changed {
				return proto.DeltaPatch{}
			}
			nextSections, demoted := enforceHotMemoryBudget(title, nextSections, maxHotMemoryBullets, maxHotMemoryRunes)
			toArchive = append(superseded, demoted...)
			b.MemoryMarkdown = renderMemoryMarkdown(title, nextSections)
			b.Memories = store.ExtractMemoryBullets(b.MemoryMarkdown)
			b.MemoryUpdatedAt = updatedLabel
			d.Bots[i] = b
			cp := b
			updatedBot = &cp
			didChange = true
			return proto.DeltaPatch{Bot: &cp}
		}
		return proto.DeltaPatch{}
	})

	// Also remove deleted items from L2 archive so "forget" truly forgets everywhere.
	var deleteTargets []string
	for _, op := range ops {
		act := strings.ToLower(strings.TrimSpace(op.Action))
		if act == "delete" || act == "forget" || act == "remove" {
			t := strings.TrimSpace(op.Content)
			if t == "" {
				t = strings.TrimSpace(op.Replaces)
			}
			if t != "" {
				deleteTargets = append(deleteTargets, t)
			}
		}
	}
	if len(deleteTargets) > 0 {
		e.memoryMu.Lock()
		arc := e.loadArchiveLocked(botID)
		if len(arc) > 0 {
			kept := make([]ArchiveMemoryEntry, 0, len(arc))
			arcChanged := false
			for _, it := range arc {
				drop := false
				for _, dt := range deleteTargets {
					nt := normalizeCompareText(dt)
					ni := normalizeCompareText(it.Text)
					if ni == nt || (utf8.RuneCountInString(nt) >= 4 && strings.Contains(ni, nt)) || tokenJaccard(it.Text, dt) >= 0.68 {
						drop = true
						arcChanged = true
						break
					}
				}
				if !drop {
					kept = append(kept, it)
				}
			}
			if arcChanged {
				_ = e.saveArchiveLocked(botID, kept)
				didChange = true
			}
		}
		e.memoryMu.Unlock()
	}

	if len(toArchive) > 0 {
		e.appendArchiveEntries(botID, toArchive)
	}
	if updatedBot != nil {
		e.store.SyncBotFiles(*updatedBot)
		return *updatedBot, didChange
	}
	return proto.BotContact{}, didChange
}

// ---------- Hybrid CJK + Latin BM25 Retriever ----------

func isCJK(r rune) bool {
	return unicode.Is(unicode.Han, r) || unicode.Is(unicode.Hiragana, r) || unicode.Is(unicode.Katakana, r) || unicode.Is(unicode.Hangul, r)
}

func tokenizeForMemory(text string) []string {
	var tokens []string
	var latinBuf strings.Builder
	var cjkRun []rune

	flushLatin := func() {
		if latinBuf.Len() >= 2 {
			tokens = append(tokens, latinBuf.String())
		}
		latinBuf.Reset()
	}
	flushCJK := func() {
		if len(cjkRun) == 1 {
			tokens = append(tokens, string(cjkRun[0]))
		} else if len(cjkRun) >= 2 {
			for i := 0; i < len(cjkRun); i++ {
				tokens = append(tokens, string(cjkRun[i]))
				if i+1 < len(cjkRun) {
					tokens = append(tokens, string(cjkRun[i:i+2]))
				}
			}
		}
		cjkRun = cjkRun[:0]
	}

	for _, r := range strings.ToLower(text) {
		switch {
		case isCJK(r):
			flushLatin()
			cjkRun = append(cjkRun, r)
		case unicode.IsLetter(r) || unicode.IsDigit(r) || r == '_' || r == '-':
			flushCJK()
			latinBuf.WriteRune(r)
		default:
			flushLatin()
			flushCJK()
		}
	}
	flushLatin()
	flushCJK()
	return tokens
}

func bm25ScoreDocs(query string, docs []string) []float64 {
	qTokens := tokenizeForMemory(query)
	if len(qTokens) == 0 || len(docs) == 0 {
		return make([]float64, len(docs))
	}
	qSet := make(map[string]bool, len(qTokens))
	for _, qt := range qTokens {
		qSet[qt] = true
	}

	N := float64(len(docs))
	docTF := make([]map[string]int, len(docs))
	docLen := make([]float64, len(docs))
	df := make(map[string]int)
	totalLen := 0.0

	for i, d := range docs {
		toks := tokenizeForMemory(d)
		docLen[i] = float64(len(toks))
		totalLen += docLen[i]
		tf := make(map[string]int, len(toks))
		for _, t := range toks {
			tf[t]++
		}
		docTF[i] = tf
		for t := range tf {
			if qSet[t] {
				df[t]++
			}
		}
	}
	avgLen := totalLen / N
	if avgLen < 1 {
		avgLen = 1
	}

	const k1 = 1.5
	const b = 0.75
	scores := make([]float64, len(docs))
	for i := range docs {
		if docLen[i] == 0 {
			continue
		}
		var s float64
		for qt := range qSet {
			f := float64(docTF[i][qt])
			if f == 0 {
				continue
			}
			n := float64(df[qt])
			idf := math.Log(1.0 + (N-n+0.5)/(n+0.5))
			denom := f + k1*(1.0-b+b*(docLen[i]/avgLen))
			s += idf * ((f * (k1 + 1.0)) / denom)
		}
		scores[i] = s
	}
	return scores
}

// SearchBotMemories performs hybrid BM25 retrieval across L1 MEMORY.md and L2 archive.
func (e *Engine) SearchBotMemories(botID, query string, topK int) []MemorySearchHit {
	if topK <= 0 {
		topK = 8
	}
	var bot proto.BotContact
	e.store.Read(func(d *store.DiskState) {
		for _, b := range d.Bots {
			if b.ID == botID {
				bot = store.CloneBotContact(b)
				break
			}
		}
	})
	type candidate struct {
		tier    string
		section string
		text    string
		arcIdx  int
		weight  float64
	}
	var cands []candidate
	_, secs := parseMemoryMarkdown(bot.MemoryMarkdown)
	for _, s := range secs {
		for _, item := range s.Items {
			cands = append(cands, candidate{
				tier:    "L1_HOT",
				section: s.Heading,
				text:    item,
				arcIdx:  -1,
				weight:  1.15,
			})
		}
	}

	e.memoryMu.Lock()
	arc := e.loadArchiveLocked(botID)
	e.memoryMu.Unlock()
	for i, it := range arc {
		w := it.Weight
		if w <= 0 {
			w = 0.8
		}
		cands = append(cands, candidate{
			tier:    "L2_ARCHIVE",
			section: it.Section,
			text:    it.Text,
			arcIdx:  i,
			weight:  w,
		})
	}
	if len(cands) == 0 {
		return nil
	}

	docs := make([]string, len(cands))
	for i, c := range cands {
		docs[i] = c.section + " " + c.text
	}
	scores := bm25ScoreDocs(query, docs)
	var hits []MemorySearchHit
	touchedArchive := make(map[int]bool)
	for i, c := range cands {
		sc := scores[i] * c.weight
		if sc <= 0.05 {
			continue
		}
		hits = append(hits, MemorySearchHit{
			Tier:    c.tier,
			Section: c.section,
			Text:    c.text,
			Score:   math.Round(sc*1000) / 1000,
		})
		if c.arcIdx >= 0 {
			touchedArchive[c.arcIdx] = true
		}
	}
	sort.Slice(hits, func(i, j int) bool { return hits[i].Score > hits[j].Score })
	if len(hits) > topK {
		hits = hits[:topK]
	}

	if len(touchedArchive) > 0 && len(arc) > 0 {
		nowMs := time.Now().UnixMilli()
		e.memoryMu.Lock()
		fresh := e.loadArchiveLocked(botID)
		changed := false
		for idx := range touchedArchive {
			if idx >= 0 && idx < len(fresh) {
				fresh[idx].AccessCount++
				fresh[idx].LastAccessedMs = nowMs
				changed = true
			}
		}
		if changed {
			_ = e.saveArchiveLocked(botID, fresh)
		}
		e.memoryMu.Unlock()
	}
	return hits
}

// RecallRelevantArchiveMemories returns top-K L2 archived memories relevant to the current user prompt.
// Uses an mtime-cached pre-tokenized BM25 index to avoid re-reading JSONL and re-tokenizing on every turn.
func (e *Engine) RecallRelevantArchiveMemories(botID, prompt string, topK int) []string {
	if strings.TrimSpace(prompt) == "" || safeIdentifier(botID) == "" {
		return nil
	}
	if topK <= 0 {
		topK = 5
	}
	e.memoryMu.Lock()
	idx := e.loadArchiveBM25Locked(botID)
	if idx == nil || len(idx.entries) == 0 {
		e.memoryMu.Unlock()
		return nil
	}
	scores := scoreArchiveBM25(prompt, idx)
	type scored struct {
		text  string
		score float64
	}
	var ranked []scored
	for i, s := range scores {
		if s > 0.25 {
			w := idx.entries[i].Weight
			if w <= 0 {
				w = 0.8
			}
			ranked = append(ranked, scored{text: idx.entries[i].Text, score: s * w})
		}
	}
	e.memoryMu.Unlock()
	if len(ranked) == 0 {
		return nil
	}
	sort.Slice(ranked, func(i, j int) bool { return ranked[i].score > ranked[j].score })
	if len(ranked) > topK {
		ranked = ranked[:topK]
	}
	out := make([]string, 0, len(ranked))
	for _, r := range ranked {
		out = append(out, r.text)
	}
	return out
}

// ---------- L3: Procedural Skills (~/.milo/skills/<slug>.md) ----------

func (e *Engine) skillsDir() string {
	return filepath.Join(e.store.DataDir(), "skills")
}

func serializeSkillMarkdown(sk SkillDocument) string {
	var sb strings.Builder
	sb.WriteString("---\n")
	fmt.Fprintf(&sb, "slug: %s\n", sk.Slug)
	fmt.Fprintf(&sb, "name: %s\n", strings.ReplaceAll(sk.Name, "\n", " "))
	if sk.BotID != "" {
		fmt.Fprintf(&sb, "botId: %s\n", sk.BotID)
	}
	if len(sk.Triggers) > 0 {
		fmt.Fprintf(&sb, "triggers: %s\n", strings.Join(sk.Triggers, ", "))
	}
	if sk.Summary != "" {
		fmt.Fprintf(&sb, "summary: %s\n", strings.ReplaceAll(sk.Summary, "\n", " "))
	}
	fmt.Fprintf(&sb, "updatedAtMs: %d\n", sk.UpdatedAtMs)
	sb.WriteString("---\n\n")
	sb.WriteString(strings.TrimSpace(sk.StepsMarkdown))
	sb.WriteString("\n")
	return sb.String()
}

func parseSkillMarkdown(slug, raw string) SkillDocument {
	sk := SkillDocument{Slug: slug}
	norm := strings.ReplaceAll(raw, "\r\n", "\n")
	if strings.HasPrefix(norm, "---\n") {
		if end := strings.Index(norm[4:], "\n---"); end >= 0 {
			header := norm[4 : 4+end]
			body := strings.TrimSpace(norm[4+end+4:])
			sk.StepsMarkdown = body
			for _, line := range strings.Split(header, "\n") {
				k, v, ok := strings.Cut(line, ":")
				if !ok {
					continue
				}
				k = strings.TrimSpace(k)
				v = strings.TrimSpace(v)
				switch k {
				case "slug":
					if v != "" {
						sk.Slug = v
					}
				case "name":
					sk.Name = v
				case "botId":
					sk.BotID = v
				case "summary":
					sk.Summary = v
				case "triggers":
					for _, t := range strings.Split(v, ",") {
						if tt := strings.TrimSpace(t); tt != "" {
							sk.Triggers = append(sk.Triggers, tt)
						}
					}
				}
			}
			if sk.Name == "" {
				sk.Name = sk.Slug
			}
			return sk
		}
	}
	sk.Name = slug
	sk.StepsMarkdown = strings.TrimSpace(norm)
	return sk
}

type cachedSkillFileSig struct {
	name  string
	mtime int64
	size  int64
}

type cachedSkillsSnapshot struct {
	dir     string
	loaded  bool
	sigs    []cachedSkillFileSig
	allDocs []SkillDocument
}

func skillFileSigsEqual(a, b []cachedSkillFileSig) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

// ListSkills returns all saved procedural skills visible to botID (global + bot-owned),
// mtime-cached per file so repeated bot turns & capability card builds avoid re-reading every .md file.
func (e *Engine) ListSkills(botID string) []SkillDocument {
	e.memoryMu.Lock()
	defer e.memoryMu.Unlock()
	dir := e.skillsDir()
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	sigs := make([]cachedSkillFileSig, 0, len(entries))
	for _, de := range entries {
		if de.IsDir() || !strings.HasSuffix(de.Name(), ".md") {
			continue
		}
		info, iErr := de.Info()
		if iErr != nil {
			continue
		}
		sigs = append(sigs, cachedSkillFileSig{
			name:  de.Name(),
			mtime: info.ModTime().UnixNano(),
			size:  info.Size(),
		})
	}

	var allDocs []SkillDocument
	if e.skillsCache.loaded && e.skillsCache.dir == dir && skillFileSigsEqual(e.skillsCache.sigs, sigs) {
		allDocs = e.skillsCache.allDocs
	} else {
		allDocs = make([]SkillDocument, 0, len(sigs))
		for _, sig := range sigs {
			raw, rErr := os.ReadFile(filepath.Join(dir, sig.name))
			if rErr != nil {
				continue
			}
			slug := strings.TrimSuffix(sig.name, ".md")
			allDocs = append(allDocs, parseSkillMarkdown(slug, string(raw)))
		}
		sort.Slice(allDocs, func(i, j int) bool { return allDocs[i].Slug < allDocs[j].Slug })
		e.skillsCache = cachedSkillsSnapshot{
			dir:     dir,
			loaded:  true,
			sigs:    sigs,
			allDocs: allDocs,
		}
	}

	var out []SkillDocument
	for _, sk := range allDocs {
		if botID == "" || sk.BotID == "" || sk.BotID == botID {
			out = append(out, sk)
		}
	}
	return out
}

// LoadSkill loads a skill by exact slug or display name.
func (e *Engine) LoadSkill(botID, slugOrName string) (*SkillDocument, bool) {
	q := strings.ToLower(strings.TrimSpace(slugOrName))
	if q == "" {
		return nil, false
	}
	for _, sk := range e.ListSkills(botID) {
		if strings.ToLower(sk.Slug) == q || strings.ToLower(sk.Name) == q {
			cp := sk
			return &cp, true
		}
	}
	return nil, false
}

// SaveSkill writes a procedural skill SOP to ~/.milo/skills/<slug>.md and mirrors the skill name
// onto BotContact.Skills so it surfaces immediately in existing client UI/search without UI changes.
func (e *Engine) SaveSkill(botID, name, summary string, triggers []string, stepsMarkdown string, global bool) (SkillDocument, error) {
	cleanName := strings.TrimSpace(name)
	cleanSteps := strings.TrimSpace(stepsMarkdown)
	if cleanName == "" || cleanSteps == "" {
		return SkillDocument{}, fmt.Errorf("skill name and stepsMarkdown are required")
	}
	slug := sanitizeSkillSlug(cleanName)
	owner := strings.TrimSpace(botID)
	if global {
		owner = ""
	}
	sk := SkillDocument{
		Slug:          slug,
		Name:          cleanName,
		BotID:         owner,
		Triggers:      triggers,
		Summary:       strings.TrimSpace(summary),
		StepsMarkdown: cleanSteps,
		UpdatedAtMs:   time.Now().UnixMilli(),
	}
	e.memoryMu.Lock()
	err := writeFileAtomic(filepath.Join(e.skillsDir(), slug+".md"), []byte(serializeSkillMarkdown(sk)), 0o600)
	e.skillsCache.loaded = false
	e.memoryMu.Unlock()
	if err != nil {
		return SkillDocument{}, err
	}

	if safeIdentifier(botID) != "" {
		e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Bots {
				if d.Bots[i].ID == botID {
					exists := false
					for _, s := range d.Bots[i].Skills {
						if strings.EqualFold(strings.TrimSpace(s), cleanName) {
							exists = true
							break
						}
					}
					if !exists {
						d.Bots[i].Skills = append(d.Bots[i].Skills, cleanName)
						cp := d.Bots[i]
						return proto.DeltaPatch{Bot: &cp}
					}
					break
				}
			}
			return proto.DeltaPatch{}
		})
	}
	return sk, nil
}

// MatchRelevantSkills finds up to maxN saved procedural skills triggered by the user prompt.
func (e *Engine) MatchRelevantSkills(botID, prompt string, maxN int) []SkillDocument {
	if strings.TrimSpace(prompt) == "" {
		return nil
	}
	if maxN <= 0 {
		maxN = 2
	}
	all := e.ListSkills(botID)
	if len(all) == 0 {
		return nil
	}
	lowerPrompt := strings.ToLower(prompt)
	docs := make([]string, len(all))
	for i, sk := range all {
		docs[i] = sk.Name + " " + sk.Summary + " " + strings.Join(sk.Triggers, " ")
	}
	bm25 := bm25ScoreDocs(prompt, docs)
	type scored struct {
		sk    SkillDocument
		score float64
	}
	var matched []scored
	for i, sk := range all {
		sc := bm25[i]
		if strings.Contains(lowerPrompt, strings.ToLower(sk.Name)) {
			sc += 5.0
		}
		for _, tr := range sk.Triggers {
			if tr != "" && strings.Contains(lowerPrompt, strings.ToLower(tr)) {
				sc += 4.0
			}
		}
		if sc >= 1.2 {
			matched = append(matched, scored{sk: sk, score: sc})
		}
	}
	sort.Slice(matched, func(i, j int) bool { return matched[i].score > matched[j].score })
	if len(matched) > maxN {
		matched = matched[:maxN]
	}
	out := make([]SkillDocument, 0, len(matched))
	for _, m := range matched {
		out = append(out, m.sk)
	}
	return out
}

// EvolveBotSoul updates a Bot's SOUL.md (mode: "append" | "replace") and persists it to disk & UI.
func (e *Engine) EvolveBotSoul(botID, mode, content string) (proto.BotContact, error) {
	clean := strings.TrimSpace(content)
	if safeIdentifier(botID) == "" || clean == "" {
		return proto.BotContact{}, fmt.Errorf("botId and content are required")
	}
	var updated *proto.BotContact
	e.store.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Bots {
			if d.Bots[i].ID == botID {
				b := d.Bots[i]
				if strings.EqualFold(strings.TrimSpace(mode), "replace") {
					b.SoulPrompt = clean
				} else {
					base := strings.TrimSpace(b.SoulPrompt)
					if base == "" {
						b.SoulPrompt = clean
					} else if !strings.Contains(base, clean) {
						b.SoulPrompt = base + "\n- " + clean
					}
				}
				d.Bots[i] = b
				cp := b
				updated = &cp
				return proto.DeltaPatch{Bot: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
	if updated == nil {
		return proto.BotContact{}, fmt.Errorf("bot not found: %s", botID)
	}
	e.store.SyncBotFiles(*updated)
	return *updated, nil
}

// ---------- Async LLM Reflector & Consolidator ----------

var trivialChitChatSet = map[string]bool{
	"你好": true, "您好": true, "嗨": true, "在吗": true, "在不在": true, "早上好": true, "晚安": true,
	"谢谢": true, "感谢": true, "多谢": true, "好的": true, "好": true, "收到": true, "明白": true,
	"嗯": true, "哦": true, "ok": true, "okay": true, "hi": true, "hello": true, "hey": true,
	"thanks": true, "thx": true, "yes": true, "no": true, "got it": true, "sure": true,
}

func isTrivialChitChat(prompt string) bool {
	p := strings.ToLower(strings.TrimSpace(strings.TrimRight(prompt, "！!。.~～?？")))
	if p == "" {
		return true
	}
	if trivialChitChatSet[p] {
		return true
	}
	return utf8.RuneCountInString(p) <= 3
}

var jsonBlockRe = regexp.MustCompile(`(?s)\{.*\}`)

func (e *Engine) hasLiveReflectorProvider(snap proto.WorkspaceSyncSnapshot, preferred string) (string, string, bool) {
	if preferred != "" {
		for _, sub := range snap.ProviderSubscriptions {
			if strings.EqualFold(sub.Provider, preferred) && sub.IsEnabled && (sub.Installed || sub.Authenticated || sub.HasAPIKey) {
				_, mod := pickWorkerEngineFromState(sub.Provider, snap.ProviderSubscriptions, snap.ModelCatalog, 0)
				return sub.Provider, mod, true
			}
		}
	}
	for _, sub := range snap.ProviderSubscriptions {
		if sub.IsEnabled && (sub.Installed || sub.Authenticated || sub.HasAPIKey) {
			_, mod := pickWorkerEngineFromState(sub.Provider, snap.ProviderSubscriptions, snap.ModelCatalog, 0)
			return sub.Provider, mod, true
		}
	}
	return "", "", false
}

func (e *Engine) invokeLLMReflector(ctx context.Context, bot proto.BotContact, userProfileMD, userPrompt, assistantReply, reactionEmoji string) (MemoryReflectionPlan, error) {
	e.mu.Lock()
	hook := e.memoryReflectorFn
	e.mu.Unlock()
	if hook != nil {
		return hook(ctx, bot, userProfileMD, userPrompt, assistantReply, reactionEmoji)
	}

	var subSnap proto.WorkspaceSyncSnapshot
	e.store.Read(func(d *store.DiskState) {
		subSnap.ProviderSubscriptions = store.CloneProviderSubs(d.ProviderSubscriptions)
		subSnap.ModelCatalog = store.CloneModelCatalog(d.ModelCatalog)
	})
	prov, mod, ok := e.hasLiveReflectorProvider(subSnap, bot.ProviderName)
	if !ok {
		return MemoryReflectionPlan{Noop: true}, fmt.Errorf("no live provider configured")
	}

	var promptSB strings.Builder
	promptSB.WriteString("你是长期记忆进化提炼器。请判断以下交互中是否包含**值得跨会话长期保留**的高价值信息（用户长期偏好、沟通风格纠正、项目架构决策、技术栈约定、明确踩坑教训）。\n")
	promptSB.WriteString("严格原则：\n")
	promptSB.WriteString("1. 普通问答、一次性代码修改细节、寒暄一律返回 {\"noop\": true}，绝不记流水账！\n")
	promptSB.WriteString("2. 若新偏好/决定与已有记忆冲突，必须用 action=\"update\" 并在 replaces 填写被替代旧条目关键词，实现记忆进化。\n")
	promptSB.WriteString("3. 用户明确要求忘掉某事时，用 action=\"delete\"。\n")
	promptSB.WriteString("4. 仅属于当前 Bot 职能的写入 bot_ops（section 限：偏好与沟通风格 / 长期目标与项目决策 / 经验教训与避坑）；适用于所有 Bot 的全局个人偏好写入 user_ops（section 限：基本信息与偏好 / 技术栈与工作方式 / 沟通偏好与雷区）。\n")
	promptSB.WriteString("5. 每条 content 简明扼要（15–60 字），只输出纯 JSON，不要任何解释文字。\n\n")
	fmt.Fprintf(&promptSB, "[当前 Bot] %s (%s)\n", bot.Name, bot.RoleTag)
	if strings.TrimSpace(userProfileMD) != "" {
		fmt.Fprintf(&promptSB, "[现有全局 USER.md]\n%s\n\n", truncateUTF8WithSuffix(userProfileMD, 1200, "…"))
	}
	if strings.TrimSpace(bot.MemoryMarkdown) != "" {
		fmt.Fprintf(&promptSB, "[现有 Bot MEMORY.md]\n%s\n\n", truncateUTF8WithSuffix(bot.MemoryMarkdown, 1800, "…"))
	}
	if reactionEmoji != "" {
		fmt.Fprintf(&promptSB, "[用户表情反馈] 对方给 Bot 的回复点了 %s\n", reactionEmoji)
	}
	if strings.TrimSpace(userPrompt) != "" {
		fmt.Fprintf(&promptSB, "[用户消息] %s\n", truncateUTF8WithSuffix(userPrompt, 800, "…"))
	}
	if strings.TrimSpace(assistantReply) != "" {
		fmt.Fprintf(&promptSB, "[Bot 回复] %s\n", truncateUTF8WithSuffix(assistantReply, 1000, "…"))
	}
	promptSB.WriteString("\n请输出 JSON：{\"noop\": bool, \"bot_ops\": [{\"action\":\"add|update|delete\",\"section\":\"...\",\"content\":\"...\",\"replaces\":\"...\"}], \"user_ops\": [...]}")

	rctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	res := providers.RunTurn(rctx, providers.TurnRequest{
		BotID:         bot.ID,
		Provider:      prov,
		Model:         mod,
		Permission:    "READ_ONLY",
		SystemPrompt:  "你是严格的 JSON 记忆提炼器，只返回合法 JSON 对象，不输出 Markdown 代码块以外的废话。",
		Prompt:        promptSB.String(),
		QuickDirect:   true,
		MaxTokens:     700,
		AllowFallback: false,
	}, providers.StreamCallbacks{})
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" {
		return MemoryReflectionPlan{Noop: true}, res.Error
	}
	raw := strings.TrimSpace(res.FullText)
	if m := jsonBlockRe.FindString(raw); m != "" {
		raw = m
	}
	var plan MemoryReflectionPlan
	if err := json.Unmarshal([]byte(raw), &plan); err != nil {
		return MemoryReflectionPlan{Noop: true}, err
	}
	return plan, nil
}

// reflectBotTurn replaces mechanical string truncation with true LLM-driven semantic memory evolution.
func (e *Engine) reflectBotTurn(botID, userPrompt, assistantReply string) {
	if safeIdentifier(botID) == "" || isTrivialChitChat(userPrompt) {
		return
	}
	var bot proto.BotContact
	e.store.Read(func(d *store.DiskState) {
		for _, b := range d.Bots {
			if b.ID == botID {
				bot = store.CloneBotContact(b)
				break
			}
		}
	})
	if bot.ID == "" || !bot.AutoUpdateMemory {
		return
	}
	userMD := e.ReadUserProfileMD()
	rctx := e.engineCtx
	if rctx == nil {
		rctx = context.Background()
	}
	plan, err := e.invokeLLMReflector(rctx, bot, userMD, userPrompt, assistantReply, "")
	if err != nil || plan.Noop {
		return
	}
	if len(plan.BotOps) > 0 {
		e.ApplyBotMemoryOps(botID, plan.BotOps, "刚刚自动进化")
	}
	if len(plan.UserOps) > 0 {
		_, _, _ = e.UpdateUserProfile(plan.UserOps)
	}
}
