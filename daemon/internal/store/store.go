package store

import (
	"bytes"
	"compress/gzip"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/discovery"
	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
)

const MaxDeltaRing = 512

type DiskState struct {
	ServerID              string                              `json:"serverId"`
	HMACSecret            string                              `json:"hmacSecret"`
	DeviceTokens          map[string]string                   `json:"deviceTokens"`
	ApprovalAckCodes      map[string]string                   `json:"approvalAckCodes,omitempty"`
	ApprovalAckExpiresAt  map[string]int64                    `json:"approvalAckExpiresAt,omitempty"`
	PairedDevices         []proto.PairedDevice                `json:"pairedDevices,omitempty"`
	RequireDeviceApproval bool                                `json:"requireDeviceApproval,omitempty"`
	CustomTunnelURL             string                              `json:"customTunnelUrl,omitempty"`
	RelayURL                    string                              `json:"relayUrl,omitempty"`
	RelayDisabled               bool                                `json:"relayDisabled,omitempty"`
	EmbeddedTailscaleEnabled    bool                                `json:"embeddedTailscaleEnabled,omitempty"`
	EmbeddedTailscaleControlURL string                              `json:"embeddedTailscaleControlUrl,omitempty"`
	EmbeddedTailscaleHostname   string                              `json:"embeddedTailscaleHostname,omitempty"`
	Rev                   uint64                              `json:"rev"`
	Projects              []proto.Project                     `json:"projects"`
	Sessions              []proto.ChatSession                 `json:"sessions"`
	Bots                  []proto.BotContact                  `json:"bots"`
	BotConversations      []proto.BotConversation             `json:"botConversations"`
	ScheduledTasks        []proto.ScheduledTask               `json:"scheduledTasks"`
	ProviderSubscriptions []proto.ProviderSubscription        `json:"providerSubscriptions"`
	ModelCatalog          []proto.ModelOption                 `json:"modelCatalog,omitempty"`
	Quota                 proto.QuotaSnapshot                 `json:"quota"`
	ConnectedHosts        []proto.ConnectedHost               `json:"connectedHosts"`
	Settings              proto.ExecutionSettings             `json:"settings"`
	Plugins               []proto.PluginItem                  `json:"plugins,omitempty"`
	ProviderConfigs       map[string]proto.ProviderUserConfig `json:"providerConfigs,omitempty"`
	StudioArtworks        []proto.StudioArtwork               `json:"studioArtworks,omitempty"`
	ProviderUsageDaily    []proto.ProviderUsageBucket         `json:"providerUsageDaily,omitempty"`
}

type ProviderSecretEntry struct {
	APIKey       string   `json:"apiKey,omitempty"`
	BaseURL      string   `json:"baseUrl,omitempty"`
	DefaultModel string   `json:"defaultModel,omitempty"`
	CustomModels []string `json:"customModels,omitempty"`
	Enabled      *bool    `json:"enabled,omitempty"`
}

type Subscriber interface {
	SendBytes(b []byte)
}

// PrepackedSubscriber is an optional Subscriber extension that lets BroadcastEnvelope
// compress a binary JSON envelope once and share it across all binary-capable clients.
type PrepackedSubscriber interface {
	Subscriber
	NeedsPrepackedEnvelope() bool
	SendPrepacked(raw, packed []byte)
}

const (
	BinaryJSONRawMagic  byte = 0xBD
	BinaryJSONGzipMagic byte = 0xBE
)

var broadcastGzipWriterPool = sync.Pool{
	New: func() any {
		w, _ := gzip.NewWriterLevel(io.Discard, gzip.BestSpeed)
		return w
	},
}

// PackBinaryJSONEnvelope encodes a JSON envelope as [0xBE][gzip(json)] when >=1.5KB and compressible,
// or [0xBD][rawJSON] otherwise — zero Base64 overhead.
func PackBinaryJSONEnvelope(b []byte) []byte {
	if len(b) >= 1536 {
		var buf bytes.Buffer
		buf.Grow(len(b)/4 + 64)
		buf.WriteByte(BinaryJSONGzipMagic)
		zw := broadcastGzipWriterPool.Get().(*gzip.Writer)
		zw.Reset(&buf)
		_, wErr := zw.Write(b)
		cErr := zw.Close()
		zw.Reset(io.Discard)
		broadcastGzipWriterPool.Put(zw)
		if wErr == nil && cErr == nil && buf.Len() < len(b)*85/100 {
			return buf.Bytes()
		}
	}
	out := make([]byte, 1+len(b))
	out[0] = BinaryJSONRawMagic
	copy(out[1:], b)
	return out
}

type Store struct {
	mu                   sync.RWMutex
	dataDir              string
	statePath            string
	secretsPath          string
	localAuthTokenPath   string
	localAuthToken       string
	embeddedTSEndpoints  []string
	stateUnreadable      bool
	disk                 DiskState
	secrets              map[string]ProviderSecretEntry
	hostInfo             proto.HostInfo
	port                 atomic.Int64
	listenAddr           string
	offerSecret          string
	deltaRing            []proto.DeltaPatch
	subs                 map[Subscriber]struct{}
	subsMu               sync.RWMutex
	emitQueueMu          sync.Mutex
	emitQueue            []proto.RpcEnvelope
	emitDrainMu          sync.Mutex
	persistMu            sync.Mutex // serializes disk writes + lastGoodSavedBytes; NEVER acquired under s.mu
	lastGoodSavedBytes   []byte
	persistWake          chan struct{}
	persistStop          chan struct{}
	persistDone          chan struct{}
	persistSeq           atomic.Uint64
	persistedSeq         atomic.Uint64
	persistUrgent        atomic.Bool
	closed               bool
	uidCounter           atomic.Uint64
	botOrderSeq          atomic.Int64
	hashMu               sync.Mutex
	hashDirty            atomic.Bool
	cachedHashRev        uint64
	cachedStateHash      string
	epMu                 sync.Mutex
	cachedEndpoints      []string
	endpointsExpUnixNano int64
	botDiskMu            sync.Mutex
	botDiskDigests       map[string]botFileDigest
	uploadsDirOnce       sync.Once
}

type botFileDigest struct {
	SoulHash string
	MemHash  string
}

// OfferTTL bounds how long a QR code / connection link offerToken stays valid.
// All outstanding offers are also invalidated on RotateOffer or device revocation.
const OfferTTL = 10 * time.Minute

func New(dataDir string, port int, relayURL string) (*Store, error) {
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		return nil, err
	}
	_ = os.MkdirAll(filepath.Join(dataDir, "uploads"), 0o700)
	_ = os.MkdirAll(filepath.Join(dataDir, "bots"), 0o700)
	s := &Store{
		dataDir:            dataDir,
		statePath:          filepath.Join(dataDir, "workspace_state.json"),
		secretsPath:        filepath.Join(dataDir, "provider_secrets.json"),
		localAuthTokenPath: filepath.Join(dataDir, "local_auth_token"),
		secrets:            make(map[string]ProviderSecretEntry),
		offerSecret:        crypto.GenerateToken(),
		subs:               make(map[Subscriber]struct{}),
		persistWake:        make(chan struct{}, 1),
		persistStop:        make(chan struct{}),
		persistDone:        make(chan struct{}),
		botDiskDigests:     make(map[string]botFileDigest),
	}
	s.port.Store(int64(port))
	s.botOrderSeq.Store(1200)
	discovery.WarmAsync()
	s.loadOrCreateLocalAuthTokenLocked()
	s.loadSecretsLocked()
	s.loadOrSeed(port, relayURL)
	go s.persistLoop()
	return s, nil
}

func (s *Store) loadOrCreateLocalAuthTokenLocked() {
	if raw, err := os.ReadFile(s.localAuthTokenPath); err == nil {
		if tok := strings.TrimSpace(string(raw)); len(tok) >= 24 {
			s.localAuthToken = tok
			_ = os.Chmod(s.localAuthTokenPath, 0o600)
			return
		}
	}
	tok := crypto.GenerateToken()
	s.localAuthToken = tok
	tmp := s.localAuthTokenPath + ".tmp"
	if os.WriteFile(tmp, []byte(tok+"\n"), 0o600) == nil {
		_ = os.Rename(tmp, s.localAuthTokenPath)
	}
}

func (s *Store) LocalAuthToken() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.localAuthToken
}

func (s *Store) VerifyLocalAuthToken(token string) bool {
	tok := strings.TrimSpace(token)
	if tok == "" {
		return false
	}
	s.mu.RLock()
	expected := s.localAuthToken
	s.mu.RUnlock()
	return expected != "" && crypto.ConstantTimeEqual(expected, tok)
}

func (s *Store) DataDir() string {
	return s.dataDir
}

func (s *Store) UploadsDir() string {
	dir := filepath.Join(s.dataDir, "uploads")
	s.uploadsDirOnce.Do(func() {
		_ = os.MkdirAll(dir, 0o700)
	})
	return dir
}

func sanitizeStaleBotBubbles(msgs []proto.BotChatBubble) bool {
	changed := false
	for i := range msgs {
		if msgs[i].DeliveryStatus == "REPLYING" {
			msgs[i].DeliveryStatus = "INTERRUPTED"
			changed = true
		} else if msgs[i].DeliveryStatus == "SENDING" {
			msgs[i].DeliveryStatus = "SENT"
			changed = true
		}
		if msgs[i].ActivityLabel != "" {
			msgs[i].ActivityLabel = ""
			changed = true
		}
		if msgs[i].ApprovalCard != nil && msgs[i].ApprovalCard.Decision == "PENDING" {
			msgs[i].ApprovalCard.Decision = "REJECTED"
			changed = true
		}
		for si := range msgs[i].ProcessSteps {
			st := &msgs[i].ProcessSteps[si]
			if st.Status == "running" || st.DurationLabel == "运行中" || st.DurationLabel == "执行中" {
				st.Status = "failed"
				st.DurationLabel = "已中断"
				st.IsWarning = true
				changed = true
			}
		}
		if len(msgs[i].Reactions) > 0 {
			var kept []proto.BotBubbleReaction
			dropped := false
			for _, r := range msgs[i].Reactions {
				if !r.IsFromUser {
					dropped = true
					continue
				}
				kept = append(kept, r)
			}
			if dropped {
				msgs[i].Reactions = kept
				changed = true
			}
		}
	}
	return changed
}

func parseValidDiskState(raw []byte) (DiskState, error) {
	var disk DiskState
	if len(raw) == 0 {
		return disk, errors.New("empty workspace state file")
	}
	if err := json.Unmarshal(raw, &disk); err != nil {
		return disk, err
	}
	if strings.TrimSpace(disk.ServerID) == "" {
		return disk, errors.New("missing serverId in workspace state")
	}
	return disk, nil
}

func truncateUTF8Bytes(s string, maxBytes int) string {
	if maxBytes <= 0 {
		return ""
	}
	if len(s) <= maxBytes {
		return s
	}
	for maxBytes > 0 && !utf8.RuneStart(s[maxBytes]) {
		maxBytes--
	}
	return s[:maxBytes]
}

func capStoredDiffFiles(files []proto.ProjectDiffFile) ([]proto.ProjectDiffFile, bool) {
	const (
		maxPerScope = 200
		maxTotal    = 400
		maxBytes    = 512 * 1024
	)
	if len(files) == 0 {
		return files, false
	}
	scopeCount := make(map[string]int, 2)
	out := make([]proto.ProjectDiffFile, 0, min(len(files), maxTotal))
	totalBytes := 0
	trimmed := false
	for _, f := range files {
		if len(out) >= maxTotal {
			trimmed = true
			break
		}
		if scopeCount[f.TurnScope] >= maxPerScope {
			trimmed = true
			continue
		}
		hunk := f.Hunk
		if len(hunk) > 8192 {
			hunk = truncateUTF8Bytes(hunk, 8192) + "\n... (truncated)"
			trimmed = true
		}
		if totalBytes+len(hunk) > maxBytes {
			if totalBytes >= maxBytes {
				hunk = ""
				trimmed = true
			} else {
				rem := maxBytes - totalBytes
				if rem > 64 {
					hunk = truncateUTF8Bytes(hunk, rem) + "\n... (truncated)"
				} else {
					hunk = ""
				}
				trimmed = true
			}
		}
		f.Hunk = hunk
		totalBytes += len(f.Hunk)
		scopeCount[f.TurnScope]++
		out = append(out, f)
	}
	if !trimmed && len(out) == len(files) {
		return files, false
	}
	return out, true
}

// ResetSessionWorkspace drops checkout-specific state without deleting any files.
func ResetSessionWorkspace(chat *proto.ChatSession) {
	chat.WorktreePath, chat.WorktreeBranch, chat.ProviderSessionID = "", "", ""
	chat.DiffFiles, chat.DiffAdded, chat.DiffRemoved = nil, 0, 0
	chat.MessageSeq++
}

func (s *Store) hydrateLoadedDiskState(disk DiskState) DiskState {
	if disk.DeviceTokens == nil {
		disk.DeviceTokens = make(map[string]string)
	}
	if disk.ApprovalAckCodes == nil {
		disk.ApprovalAckCodes = make(map[string]string)
	}
	if disk.ApprovalAckExpiresAt == nil {
		disk.ApprovalAckExpiresAt = make(map[string]int64)
	}
	sanitized := false
	projectPaths := make(map[string]string, len(disk.Projects))
	for _, p := range disk.Projects {
		projectPaths[p.ID] = p.WorkspacePath
	}
	for i := range disk.Sessions {
		chat := &disk.Sessions[i]
		// Older builds retained the previous project's checkout after moves.
		// Only migrate confirmed mismatches, never discard bindings on an offline volume.
		if chat.ProjectID != nil && chat.WorktreeBranch != "" && chat.WorktreePath != "" {
			project := gitops.ExpandHome(projectPaths[*chat.ProjectID])
			wt := gitops.ExpandHome(chat.WorktreePath)
			if project != "" && gitops.IsGitRepo(project) && gitops.IsGitRepo(wt) && !gitops.IsProjectWorktree(project, wt) {
				ResetSessionWorkspace(chat)
				sanitized = true
			}
		}
		historyChanged := false
		if disk.Sessions[i].IsRunning {
			disk.Sessions[i].IsRunning = false
			historyChanged = true
			sanitized = true
		}
		if disk.Sessions[i].ActiveMessageID != nil {
			disk.Sessions[i].ActiveMessageID = nil
			sanitized = true
		}
		if disk.Sessions[i].UpdatedAt == "进行中" {
			disk.Sessions[i].UpdatedAt = "已中断"
			sanitized = true
		}
		if disk.Sessions[i].SubagentStatus == "RUNNING" {
			disk.Sessions[i].SubagentStatus = "FAILED"
			sanitized = true
		}
		if disk.Sessions[i].DraftText != "" {
			disk.Sessions[i].DraftText = ""
			sanitized = true
		}
		if SanitizeSessionReplayDuplicates(&disk.Sessions[i]) {
			historyChanged = true
			sanitized = true
		}
		if capped, changed := capStoredDiffFiles(disk.Sessions[i].DiffFiles); changed {
			disk.Sessions[i].DiffFiles = capped
			sanitized = true
		}
		// No turn survives a restart, so pending chat approval cards can never be answered
		// and any running tool steps are settled as interrupted.
		for mi := range disk.Sessions[i].Messages {
			if ac := disk.Sessions[i].Messages[mi].ApprovalCard; ac != nil && ac.Decision == "PENDING" {
				ac.Decision = "REJECTED"
				historyChanged = true
				sanitized = true
			}
			for si := range disk.Sessions[i].Messages[mi].ProcessSteps {
				st := &disk.Sessions[i].Messages[mi].ProcessSteps[si]
				if st.Status == "running" || st.DurationLabel == "运行中" || st.DurationLabel == "执行中" {
					st.Status = "failed"
					st.DurationLabel = "已中断"
					st.IsWarning = true
					historyChanged = true
					sanitized = true
				}
			}
		}
		if historyChanged {
			disk.Sessions[i].MessageSeq++
		}
		if disk.Sessions[i].UpdatedAtMs <= 0 {
			if backfilled := ResolveSessionUpdatedAtMs(disk.Sessions[i]); backfilled > 0 {
				disk.Sessions[i].UpdatedAtMs = backfilled
				sanitized = true
			}
		}
	}
	for i := range disk.Projects {
		if capped, changed := capStoredDiffFiles(disk.Projects[i].DiffFiles); changed {
			disk.Projects[i].DiffFiles = capped
			sanitized = true
		}
	}
	for i := range disk.Bots {
		if disk.Bots[i].RunState == "RUNNING" || disk.Bots[i].RunState == "APPROVAL_PAUSED" {
			disk.Bots[i].RunState = "IDLE"
			sanitized = true
		}
		if (disk.Bots[i].ID == "bot_chief" || strings.EqualFold(disk.Bots[i].RoleKind, "DISPATCHER")) &&
			(disk.Bots[i].Name == "幕僚长总控" || disk.Bots[i].Name == "幕僚长 · 总控") {
			disk.Bots[i].Name = "幕僚长"
			sanitized = true
		}
	}
	for i := range disk.BotConversations {
		if (disk.BotConversations[i].ID == "bconv_chief_main" || disk.BotConversations[i].Kind == "DISPATCHER") &&
			!disk.BotConversations[i].HasCustomTitle &&
			(disk.BotConversations[i].Title == "幕僚长总控" || disk.BotConversations[i].Title == "幕僚长 · 总控") {
			disk.BotConversations[i].Title = "幕僚长"
			sanitized = true
		}
		historyChanged := false
		if disk.BotConversations[i].RunState == "RUNNING" || disk.BotConversations[i].RunState == "APPROVAL_PAUSED" {
			disk.BotConversations[i].RunState = "IDLE"
			historyChanged = true
			sanitized = true
		}
		if disk.BotConversations[i].LiveStatusText != "" ||
			disk.BotConversations[i].LiveEmoji != "" ||
			disk.BotConversations[i].LiveAction != "" ||
			disk.BotConversations[i].LiveEye != "" {
			disk.BotConversations[i].LiveStatusText = ""
			disk.BotConversations[i].LiveEmoji = ""
			disk.BotConversations[i].LiveAction = ""
			disk.BotConversations[i].LiveEye = ""
			sanitized = true
		}
		convMsgSanitized := false
		if sanitizeStaleBotBubbles(disk.BotConversations[i].Messages) {
			historyChanged = true
			sanitized = true
			convMsgSanitized = true
		}
		if backfillBotBubbleTimestamps(disk.BotConversations[i].Messages) {
			sanitized = true
		}
		for ti := range disk.BotConversations[i].Topics {
			if sanitizeStaleBotBubbles(disk.BotConversations[i].Topics[ti].Messages) {
				historyChanged = true
				sanitized = true
				convMsgSanitized = true
			}
			if backfillBotBubbleTimestamps(disk.BotConversations[i].Topics[ti].Messages) {
				sanitized = true
			}
		}
		for si := range disk.BotConversations[i].SideChats {
			if sanitizeStaleBotBubbles(disk.BotConversations[i].SideChats[si].Messages) {
				historyChanged = true
				sanitized = true
				convMsgSanitized = true
			}
			if backfillBotBubbleTimestamps(disk.BotConversations[i].SideChats[si].Messages) {
				sanitized = true
			}
		}
		for tki := range disk.BotConversations[i].Tickets {
			if disk.BotConversations[i].Tickets[tki].Status == "RUNNING" {
				disk.BotConversations[i].Tickets[tki].Status = "FAILED"
				if disk.BotConversations[i].Tickets[tki].Summary == "" || strings.Contains(disk.BotConversations[i].Tickets[tki].Summary, "正在") {
					disk.BotConversations[i].Tickets[tki].Summary = "服务重启已中断"
				}
				sanitized = true
				convMsgSanitized = true
			}
		}
		if convMsgSanitized {
			disk.BotConversations[i].MessageSeq++
		}
		if resolvedMs := ResolveBotConvUpdatedAtMs(disk.BotConversations[i]); resolvedMs > disk.BotConversations[i].UpdatedAtMs {
			disk.BotConversations[i].UpdatedAtMs = resolvedMs
			sanitized = true
		}
		if SanitizeBotConvReplayDuplicates(&disk.BotConversations[i]) {
			historyChanged = true
			sanitized = true
		}
		if historyChanged {
			disk.BotConversations[i].MessageSeq++
		}
		if ClearBotConvDrafts(&disk.BotConversations[i]) {
			sanitized = true
		}
		if ClearGroupConvSessionOverrides(&disk.BotConversations[i]) {
			sanitized = true
		}
		if disk.BotConversations[i].UnreadCount < 0 {
			disk.BotConversations[i].UnreadCount = 0
			sanitized = true
		}
		if disk.BotConversations[i].UnreadCount > 0 &&
			disk.BotConversations[i].LastReadBubbleID != "" &&
			disk.BotConversations[i].LastReadBubbleID == LatestBotConvBubbleID(disk.BotConversations[i]) {
			disk.BotConversations[i].UnreadCount = 0
			disk.BotConversations[i].ReadSeq++
			sanitized = true
		}
		if int64(disk.BotConversations[i].OrderSeq) > s.botOrderSeq.Load() {
			s.botOrderSeq.Store(int64(disk.BotConversations[i].OrderSeq))
		}
	}
	// Always advance Rev across daemon restarts so reconnecting clients with the pre-restart rev
	// receive a fresh sync.snapshot (with rotated PairingOfferURI and reset runtime/tunnel status).
	if disk.Rev > 0 || sanitized {
		disk.Rev++
	}
	// Migrate away legacy pre-v2.35 demo Quota & hardcoded workspace paths
	if disk.Quota.PlanName == "PRO ULTRA" || (disk.Quota.FastRequestsTotal == 500 && disk.Quota.DrawingCredits == 95) {
		disk.Quota = proto.QuotaSnapshot{
			PlanName:              "本机 CLI / BYOM 直连",
			RemainingPercent:      0,
			FastRequestsRemaining: 0,
			FastRequestsTotal:     0,
			TokenBalanceLabel:     "0",
			DrawingCredits:        0,
			ResetCountdown:        "正在同步订阅额度",
			TokensUsed:            0,
		}
		filteredProjects := disk.Projects[:0]
		for _, proj := range disk.Projects {
			if proj.ID == "proj_nexus" || proj.ID == "proj_t3" || proj.ID == "proj_bot" {
				continue
			}
			filteredProjects = append(filteredProjects, proj)
		}
		disk.Projects = filteredProjects
		for i := range disk.Bots {
			if strings.HasPrefix(disk.Bots[i].WorkspacePath, "/Users/") && strings.HasSuffix(disk.Bots[i].WorkspacePath, "/new app ai") {
				disk.Bots[i].WorkspacePath = "~/Workspace"
			}
		}
	}
	return disk
}

func (s *Store) loadOrSeed(port int, relayURL string) {
	bakFilePath := s.statePath + ".bak"
	raw, err := os.ReadFile(s.statePath)
	if err == nil {
		if disk, pErr := parseValidDiskState(raw); pErr == nil {
			s.lastGoodSavedBytes = append([]byte(nil), raw...)
			s.disk = s.hydrateLoadedDiskState(disk)
		} else {
			// Preserve corrupt or 0-byte primary state file before attempting .bak recovery or seeding fallback state.
			corruptBak := fmt.Sprintf("%s.corrupt.%d.bak", s.statePath, time.Now().Unix())
			if bErr := os.WriteFile(corruptBak, raw, 0o600); bErr != nil {
				log.Printf("[store] ERROR: corrupt %s (%v) and failed to backup to %s: %v", s.statePath, pErr, corruptBak, bErr)
			} else {
				log.Printf("[store] ERROR: corrupt %s (%v); backed up to %s", s.statePath, pErr, corruptBak)
			}
			if bakRaw, bakErr := os.ReadFile(bakFilePath); bakErr == nil {
				if recovered, rErr := parseValidDiskState(bakRaw); rErr == nil {
					log.Printf("[store] RECOVERED workspace state from %s (rev=%d, sessions=%d)", bakFilePath, recovered.Rev, len(recovered.Sessions))
					s.disk = s.hydrateLoadedDiskState(recovered)
				}
			}
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		log.Printf("[store] ERROR: failed to read %s (%v); refusing to overwrite primary file", s.statePath, err)
		s.stateUnreadable = true
		if bakRaw, bakErr := os.ReadFile(bakFilePath); bakErr == nil {
			if recovered, rErr := parseValidDiskState(bakRaw); rErr == nil {
				log.Printf("[store] Loaded read-only fallback snapshot from %s (rev=%d)", bakFilePath, recovered.Rev)
				s.disk = s.hydrateLoadedDiskState(recovered)
			}
		}
	} else if bakRaw, bakErr := os.ReadFile(bakFilePath); bakErr == nil {
		if recovered, rErr := parseValidDiskState(bakRaw); rErr == nil {
			log.Printf("[store] RECOVERED missing primary state from %s (rev=%d)", bakFilePath, recovered.Rev)
			s.disk = s.hydrateLoadedDiskState(recovered)
		}
	}

	if s.disk.ServerID == "" {
		s.disk = defaultSeedState(port)
		// Default to direct remote pairing without requiring a physical click on the host computer.
		// Users can still opt in to "新设备需本机确认" (device.setApprovalPolicy {require: true}) at any time.
		s.disk.RequireDeviceApproval = false
	}
	if s.disk.HMACSecret == "" {
		s.disk.HMACSecret = crypto.GenerateToken()
	}
	if s.disk.DeviceTokens == nil {
		s.disk.DeviceTokens = make(map[string]string)
	}
	if s.disk.ApprovalAckCodes == nil {
		s.disk.ApprovalAckCodes = make(map[string]string)
	}
	if s.disk.ApprovalAckExpiresAt == nil {
		s.disk.ApprovalAckExpiresAt = make(map[string]int64)
	}
	if strings.TrimSpace(relayURL) != "" {
		s.disk.RelayURL = strings.TrimSpace(relayURL)
		s.disk.RelayDisabled = false
	} else if strings.TrimSpace(s.disk.RelayURL) != "" {
		relayURL = strings.TrimSpace(s.disk.RelayURL)
	}
	if len(s.disk.Plugins) == 0 {
		s.disk.Plugins = defaultPlugins()
	} else {
		existing := make(map[string]bool, len(s.disk.Plugins))
		for _, pl := range s.disk.Plugins {
			existing[pl.ID] = true
		}
		for _, def := range defaultPlugins() {
			if !existing[def.ID] {
				s.disk.Plugins = append(s.disk.Plugins, def)
			}
		}
	}
	if s.disk.ProviderConfigs == nil {
		s.disk.ProviderConfigs = make(map[string]proto.ProviderUserConfig)
	}
	s.syncRedactedProviderConfigsLocked()
	for i := range s.disk.Bots {
		if s.reconcileBotFiles(&s.disk.Bots[i], true) {
			s.disk.Rev++
		}
	}
	s.refreshHostInfoLocked(port, relayURL)
	s.recomputeStateHashLocked()
	s.persistOnce(true)
}

func (s *Store) loadSecretsLocked() {
	raw, err := os.ReadFile(s.secretsPath)
	if err != nil || len(raw) == 0 {
		return
	}
	var m map[string]ProviderSecretEntry
	if json.Unmarshal(raw, &m) == nil && m != nil {
		s.secrets = m
	}
}

func (s *Store) persistSecretsLocked() {
	raw, err := json.MarshalIndent(s.secrets, "", "  ")
	if err != nil {
		return
	}
	tmp := s.secretsPath + ".tmp"
	if os.WriteFile(tmp, raw, 0o600) == nil {
		_ = os.Rename(tmp, s.secretsPath)
	}
}

func (s *Store) syncRedactedProviderConfigsLocked() {
	if s.disk.ProviderConfigs == nil {
		s.disk.ProviderConfigs = make(map[string]proto.ProviderUserConfig)
	}
	for k, v := range s.secrets {
		enabled := true
		if v.Enabled != nil {
			enabled = *v.Enabled
		}
		s.disk.ProviderConfigs[k] = proto.ProviderUserConfig{
			Provider:     k,
			HasAPIKey:    strings.TrimSpace(v.APIKey) != "",
			BaseURL:      strings.TrimSpace(v.BaseURL),
			DefaultModel: strings.TrimSpace(v.DefaultModel),
			CustomModels: append([]string(nil), v.CustomModels...),
			Enabled:      enabled,
		}
	}
}

func (s *Store) SetProviderSecret(provider string, entry ProviderSecretEntry) map[string]proto.ProviderUserConfig {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.secrets == nil {
		s.secrets = make(map[string]ProviderSecretEntry)
	}
	prev := s.secrets[provider]
	// Preserve existing APIKey when caller passes empty sentinel if keepKey not cleared explicitly
	if entry.APIKey == "__KEEP__" {
		entry.APIKey = prev.APIKey
	}
	entry.CustomModels = cloneStrings(entry.CustomModels)
	entry.Enabled = cloneBoolPtr(entry.Enabled)
	s.secrets[provider] = entry
	s.persistSecretsLocked()
	s.syncRedactedProviderConfigsLocked()
	s.scheduleSaveLocked()
	return cloneProviderConfigs(s.disk.ProviderConfigs)
}

func (s *Store) ProviderSecrets() map[string]ProviderSecretEntry {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make(map[string]ProviderSecretEntry, len(s.secrets))
	for k, v := range s.secrets {
		v.CustomModels = cloneStrings(v.CustomModels)
		v.Enabled = cloneBoolPtr(v.Enabled)
		out[k] = v
	}
	return out
}

func (s *Store) SyncBotFiles(bot proto.BotContact) {
	s.syncBotFilesToDisk(bot)
}

func isSafeBotID(id string) bool {
	trimmed := strings.TrimSpace(id)
	if trimmed == "" || trimmed == "." || trimmed == ".." {
		return false
	}
	if strings.ContainsAny(trimmed, `/\`) || strings.Contains(trimmed, "..") {
		return false
	}
	return filepath.Base(trimmed) == trimmed
}

func sha256Text(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

// ExtractMemoryBullets extracts markdown bullet points ("- " / "* ") from MEMORY.md so Bot.Memories
// stays cleanly aligned with Bot.MemoryMarkdown.
func ExtractMemoryBullets(md string) []string {
	var out []string
	seen := make(map[string]bool)
	for _, raw := range strings.Split(strings.ReplaceAll(md, "\r\n", "\n"), "\n") {
		line := strings.TrimSpace(raw)
		var item string
		switch {
		case strings.HasPrefix(line, "- "):
			item = strings.TrimSpace(strings.TrimPrefix(line, "- "))
		case strings.HasPrefix(line, "* "):
			item = strings.TrimSpace(strings.TrimPrefix(line, "* "))
		default:
			continue
		}
		if item == "" || seen[item] {
			continue
		}
		seen[item] = true
		out = append(out, item)
		if len(out) >= 32 {
			break
		}
	}
	return out
}

func (s *Store) privateBotDir(id string) (string, bool) {
	if !isSafeBotID(id) {
		return "", false
	}
	dir := s.dataDir
	for _, name := range []string{"bots", strings.TrimSpace(id)} {
		dir = filepath.Join(dir, name)
		if err := os.Mkdir(dir, 0700); err != nil && !os.IsExist(err) {
			return "", false
		}
		if st, err := os.Lstat(dir); err != nil || !st.IsDir() {
			return "", false
		}
	}
	return dir, true
}

func readBotFile(path string) (string, bool) {
	const limit = 128 * 1024
	st, err := os.Lstat(path)
	if err != nil || !st.Mode().IsRegular() || st.Size() == 0 || st.Size() > limit {
		return "", false
	}
	f, err := os.Open(path)
	if err != nil {
		return "", false
	}
	defer f.Close()
	if opened, err := f.Stat(); err != nil || !os.SameFile(st, opened) {
		return "", false
	}
	raw, err := io.ReadAll(io.LimitReader(f, limit+1))
	if err != nil || len(raw) > limit || !utf8.Valid(raw) || bytes.IndexByte(raw, 0) >= 0 {
		return "", false
	}
	txt := strings.ReplaceAll(string(raw), "\r\n", "\n")
	return txt, strings.TrimSpace(txt) != ""
}

func (s *Store) syncBotFilesToDisk(bot proto.BotContact) {
	s.reconcileBotFiles(&bot, false)
}

// Import offline edits before exporting the snapshot. Last-sync hashes are private
// to the bot directory, never part of the protocol. Preserve both sides on conflict.
func (s *Store) reconcileBotFiles(bot *proto.BotContact, startup bool) bool {
	s.botDiskMu.Lock()
	defer s.botDiskMu.Unlock()
	safeID := strings.TrimSpace(bot.ID)
	botDir, ok := s.privateBotDir(safeID)
	if !ok {
		return false
	}
	manifest := filepath.Join(botDir, ".sync.json")
	prev := s.botDiskDigests[safeID]
	if startup {
		if raw, valid := readBotFile(manifest); valid {
			_ = json.Unmarshal([]byte(raw), &prev)
		}
	}
	dig := prev
	syncFile := func(name string, value *string, hash *string) bool {
		path := filepath.Join(botDir, name)
		current, valid := readBotFile(path)
		if startup && !valid {
			if _, err := os.Lstat(path); !os.IsNotExist(err) {
				return false
			}
		}
		if valid && current == *value {
			*hash = sha256Text(current)
			return false
		}
		if startup && valid && sha256Text(current) != *hash {
			if *value != "" && sha256Text(*value) != *hash {
				backup := path + ".conflict-" + sha256Text(*value)[:12]
				if err := writeFileAtomicFsync(backup, []byte(*value), 0600); err != nil {
					return false
				}
			}
			*value = current
			*hash = sha256Text(current)
			return true
		}
		if strings.TrimSpace(*value) == "" {
			if err := os.Remove(path); err == nil || os.IsNotExist(err) {
				*hash = ""
			}
		} else if writeFileAtomicFsync(path, []byte(*value), 0600) == nil {
			*hash = sha256Text(*value)
		}
		return false
	}
	changed := syncFile("SOUL.md", &bot.SoulPrompt, &dig.SoulHash)
	if syncFile("MEMORY.md", &bot.MemoryMarkdown, &dig.MemHash) {
		bot.Memories = ExtractMemoryBullets(bot.MemoryMarkdown)
		bot.MemoryUpdatedAt = "已同步磁盘变更"
		changed = true
	}
	if dig != prev {
		raw, _ := json.Marshal(dig)
		_ = writeFileAtomicFsync(manifest, raw, 0600)
	}
	memPath := filepath.Join(botDir, "MEMORY.md")
	// Bot MEMORY.md stays strictly inside private ~/.milo/bots/<id>/ (0700/0600) so
	// unrelated chats or subagents exploring a shared workspace cannot ingest another
	// Bot's private memory. Also clean up any legacy <workspace>/.milo/bots/<id>/MEMORY.md
	// mirror files left by older versions (never touching s.dataDir itself when ws == "~").
	if ws := strings.TrimSpace(bot.WorkspacePath); ws != "" {
		if ws == "~" {
			if home, err := os.UserHomeDir(); err == nil {
				ws = home
			}
		} else if strings.HasPrefix(ws, "~/") {
			if home, err := os.UserHomeDir(); err == nil {
				ws = filepath.Join(home, ws[2:])
			}
		}
		wsBotDir := filepath.Join(ws, ".milo", "bots", safeID)
		wsMemPath := filepath.Join(wsBotDir, "MEMORY.md")
		sameAsPrivate := filepath.Clean(wsMemPath) == filepath.Clean(memPath)
		if !sameAsPrivate {
			if r1, e1 := filepath.EvalSymlinks(wsBotDir); e1 == nil {
				if r2, e2 := filepath.EvalSymlinks(botDir); e2 == nil && r1 == r2 {
					sameAsPrivate = true
				}
			}
		}
		if !sameAsPrivate {
			if st, err := os.Lstat(wsMemPath); err == nil && st.Mode().IsRegular() {
				_ = os.Remove(wsMemPath)
				_ = os.Remove(wsBotDir)
				_ = os.Remove(filepath.Join(ws, ".milo", "bots"))
				_ = os.Remove(filepath.Join(ws, ".milo"))
			}
		}
	}
	if s.botDiskDigests == nil {
		s.botDiskDigests = make(map[string]botFileDigest)
	}
	s.botDiskDigests[safeID] = dig
	return changed
}

// SyncBotFilesFromDisk performs bidirectional sync: if an external editor or coding CLI modified
// ~/.milo/bots/<id>/{SOUL,MEMORY}.md since Milo last wrote them, those changes are imported
// back into DiskState and broadcast to connected clients.
func (s *Store) SyncBotFilesFromDisk(botID string) (proto.BotContact, bool) {
	if !isSafeBotID(botID) {
		return proto.BotContact{}, false
	}
	safeID := strings.TrimSpace(botID)
	var cur proto.BotContact
	var found bool
	s.Read(func(d *DiskState) {
		for _, b := range d.Bots {
			if b.ID == safeID {
				cur = cloneBotContact(b)
				found = true
				break
			}
		}
	})
	if !found {
		return proto.BotContact{}, false
	}

	s.botDiskMu.Lock()
	prev := s.botDiskDigests[safeID]
	s.botDiskMu.Unlock()

	botDir, ok := s.privateBotDir(safeID)
	if !ok {
		return cur, false
	}
	soulChanged := false
	newSoul := cur.SoulPrompt
	if txt, ok := readBotFile(filepath.Join(botDir, "SOUL.md")); ok {
		h := sha256Text(txt)
		if h != prev.SoulHash && strings.TrimSpace(txt) != strings.TrimSpace(cur.SoulPrompt) {
			newSoul = strings.TrimSpace(txt)
			soulChanged = true
		}
	}

	memChanged := false
	newMem := cur.MemoryMarkdown
	if txt, ok := readBotFile(filepath.Join(botDir, "MEMORY.md")); ok {
		h := sha256Text(txt)
		if h != prev.MemHash && strings.TrimSpace(txt) != strings.TrimSpace(cur.MemoryMarkdown) {
			newMem = txt
			memChanged = true
		}
	}

	if !soulChanged && !memChanged {
		return cur, false
	}

	var updated proto.BotContact
	s.MutateAndEmit("botUpsert", func(d *DiskState) proto.DeltaPatch {
		for i := range d.Bots {
			if d.Bots[i].ID == safeID {
				b := d.Bots[i]
				if soulChanged {
					b.SoulPrompt = newSoul
				}
				if memChanged {
					b.MemoryMarkdown = newMem
					b.Memories = ExtractMemoryBullets(newMem)
					b.MemoryUpdatedAt = "已同步磁盘变更"
				}
				d.Bots[i] = b
				updated = cloneBotContact(b)
				cp := updated
				return proto.DeltaPatch{Bot: &cp}
			}
		}
		return proto.DeltaPatch{}
	})
	if updated.ID != "" {
		s.syncBotFilesToDisk(updated)
		return updated, true
	}
	return cur, false
}

func isLoopbackListenAddr(addr string) bool {
	clean := strings.TrimSpace(addr)
	if clean == "" {
		return false
	}
	host := clean
	if h, _, err := net.SplitHostPort(clean); err == nil {
		host = h
	}
	host = strings.Trim(strings.ToLower(strings.TrimSpace(host)), "[]")
	return host == "127.0.0.1" || host == "::1" || host == "localhost"
}

func (s *Store) currentEndpoints(port int, listenAddr string) []string {
	if isLoopbackListenAddr(listenAddr) {
		return []string{fmt.Sprintf("ws://127.0.0.1:%d/ws", port)}
	}
	now := time.Now().UnixNano()
	s.epMu.Lock()
	defer s.epMu.Unlock()
	if now < s.endpointsExpUnixNano && len(s.cachedEndpoints) > 0 {
		out := make([]string, len(s.cachedEndpoints))
		copy(out, s.cachedEndpoints)
		return out
	}
	eps := discovery.EnumerateAddresses(port)
	s.cachedEndpoints = append(s.cachedEndpoints[:0], eps...)
	s.endpointsExpUnixNano = now + int64(5*time.Second)
	out := make([]string, len(eps))
	copy(out, eps)
	return out
}

func currentTailscaleEndpoints(port int, listenAddr string, embedded []string) []string {
	var out []string
	seen := make(map[string]struct{}, 4)
	for _, ep := range embedded {
		clean := strings.TrimSpace(ep)
		if clean == "" {
			continue
		}
		if _, ok := seen[clean]; !ok {
			seen[clean] = struct{}{}
			out = append(out, clean)
		}
	}
	if !isLoopbackListenAddr(listenAddr) {
		for _, ep := range discovery.DetectTailscaleStatus(port).Endpoints {
			clean := strings.TrimSpace(ep)
			if clean == "" {
				continue
			}
			if _, ok := seen[clean]; !ok {
				seen[clean] = struct{}{}
				out = append(out, clean)
			}
		}
	}
	return out
}

// Port returns the listening daemon port lock-free without touching network/tailscale discovery.
func (s *Store) Port() int {
	return int(s.port.Load())
}

func (s *Store) refreshHostInfoLocked(port int, relayURL string) {
	s.port.Store(int64(port))
	listenAddr := strings.TrimSpace(s.listenAddr)
	if listenAddr == "" {
		listenAddr = fmt.Sprintf("0.0.0.0:%d", port)
	}
	s.hostInfo = proto.HostInfo{
		ServerID:              s.disk.ServerID,
		Name:                  discovery.DefaultHostName(),
		Platform:              discovery.LocalPlatformLabel(),
		OSKind:                discovery.LocalOSKind(),
		ListenAddr:            listenAddr,
		Port:                  port,
		Endpoints:             s.currentEndpoints(port, listenAddr),
		TailscaleEndpoints:    currentTailscaleEndpoints(port, listenAddr, s.embeddedTSEndpoints),
		RelayURL:              relayURL,
		RequireDeviceApproval: s.disk.RequireDeviceApproval,
		PairedDevices:         append([]proto.PairedDevice(nil), s.disk.PairedDevices...),
		Version:               "2.35.22",
	}
	if strings.TrimSpace(s.disk.CustomTunnelURL) != "" {
		s.hostInfo.TunnelURL = strings.TrimSpace(s.disk.CustomTunnelURL)
		s.hostInfo.TunnelStatus = "running"
	} else if s.hostInfo.TunnelStatus == "" {
		s.hostInfo.TunnelStatus = "stopped"
	}
	if s.disk.ServerID != "" {
		if len(s.disk.ConnectedHosts) == 0 {
			s.disk.ConnectedHosts = []proto.ConnectedHost{
				{
					ID:          s.disk.ServerID,
					Name:        s.hostInfo.Name,
					Platform:    s.hostInfo.Platform,
					StatusLabel: "1ms",
					IsCurrent:   true,
					OSKind:      s.hostInfo.OSKind,
					Endpoint:    fmt.Sprintf("ws://127.0.0.1:%d/ws", port),
					ServerID:    s.disk.ServerID,
				},
			}
		} else if len(s.disk.ConnectedHosts) == 1 {
			h := &s.disk.ConnectedHosts[0]
			if h.ID == "dev_macbook_host" || h.ID == "" {
				h.ID = s.disk.ServerID
			}
			if h.ServerID == "" && h.ID == s.disk.ServerID {
				h.ServerID = s.disk.ServerID
			}
		}
	}
}

// SetListenAddr updates the configured bind address (e.g. "127.0.0.1:8787" vs "0.0.0.0:8787")
// so discovery/advertiser and HostInfo accurately reflect loopback-only bindings.
func (s *Store) SetListenAddr(addr string) {
	clean := strings.TrimSpace(addr)
	if clean == "" {
		return
	}
	s.mu.Lock()
	s.listenAddr = clean
	s.hostInfo.ListenAddr = clean
	s.mu.Unlock()
}

func (s *Store) SetRelayInfo(relayURL, relayPubKey string) {
	s.mu.Lock()
	s.hostInfo.RelayURL = strings.TrimSpace(relayURL)
	s.disk.RelayURL = strings.TrimSpace(relayURL)
	s.hostInfo.RelayPublicKey = relayPubKey
	s.hostInfo.HostPublicKey = relayPubKey
	s.scheduleSaveLocked()
	s.mu.Unlock()
}

func (s *Store) SetHostPublicKey(pubKey string) {
	s.mu.Lock()
	s.hostInfo.RelayPublicKey = pubKey
	s.hostInfo.HostPublicKey = pubKey
	s.mu.Unlock()
}

// ApplyDefaultRelayURL seeds RelayURL with a build-time or env default only when
// the user has neither saved a custom relay URL nor explicitly disabled relay.
func (s *Store) ApplyDefaultRelayURL(defaultURL string) string {
	clean := strings.TrimSpace(defaultURL)
	s.mu.Lock()
	defer s.mu.Unlock()
	if cur := strings.TrimSpace(s.disk.RelayURL); cur != "" {
		s.hostInfo.RelayURL = cur
		return cur
	}
	if s.disk.RelayDisabled || clean == "" {
		return ""
	}
	s.disk.RelayURL = clean
	s.hostInfo.RelayURL = clean
	s.scheduleSaveLocked()
	return clean
}

func (s *Store) SetRelayURL(relayURL string) {
	clean := strings.TrimSpace(relayURL)
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		d.RelayURL = clean
		d.RelayDisabled = (clean == "")
		s.hostInfo.RelayURL = clean
		updatedInfo := s.hostInfoSnapshotLocked(d)
		return proto.DeltaPatch{HostInfo: &updatedInfo}
	})
}

func (s *Store) RelayURL() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if strings.TrimSpace(s.hostInfo.RelayURL) != "" {
		return strings.TrimSpace(s.hostInfo.RelayURL)
	}
	return strings.TrimSpace(s.disk.RelayURL)
}

// HealthInfo returns lightweight daemon health metrics without allocating a full snapshot.
type HealthInfo struct {
	ServerID string
	HostName string
	Rev      uint64
	Sessions int
	Bots     int
	Projects int
	Version  string
}

func (s *Store) HealthInfo() HealthInfo {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return HealthInfo{
		ServerID: s.disk.ServerID,
		HostName: s.hostInfo.Name,
		Rev:      s.disk.Rev,
		Sessions: len(s.disk.Sessions),
		Bots:     len(s.disk.Bots),
		Projects: len(s.disk.Projects),
		Version:  s.hostInfo.Version,
	}
}

func (s *Store) AppLanguage() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.disk.Settings.AppLanguage
}

func (s *Store) HostInfo() proto.HostInfo {
	s.mu.RLock()
	info := s.hostInfo
	secret := s.offerSecret
	pairedCopy := append([]proto.PairedDevice(nil), s.disk.PairedDevices...)
	reqApproval := s.disk.RequireDeviceApproval
	embeddedEps := append([]string(nil), s.embeddedTSEndpoints...)
	s.mu.RUnlock()

	info.Endpoints = s.currentEndpoints(info.Port, info.ListenAddr)
	info.TailscaleEndpoints = currentTailscaleEndpoints(info.Port, info.ListenAddr, embeddedEps)
	info.PairedDevices = pairedCopy
	info.RequireDeviceApproval = reqApproval
	if info.HostPublicKey != "" && info.ServerID != "" {
		_, uri := buildCompactOffer(info, secret, OfferTTL)
		info.PairingOfferURI = uri
	}
	return info
}

// RotateOffer invalidates all previously generated QR codes & pairing offer links
// by rotating the offer signing secret, without disconnecting existing paired devices.
func (s *Store) RotateOffer() {
	s.mu.Lock()
	s.offerSecret = crypto.GenerateToken()
	s.mu.Unlock()
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		hi := s.hostInfoSnapshotLocked(d)
		return proto.DeltaPatch{HostInfo: &hi}
	})
}

func (s *Store) HasPairedDevices() bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, dev := range s.disk.PairedDevices {
		if dev.Status == "APPROVED" {
			return true
		}
	}
	return len(s.disk.DeviceTokens) > 0
}

func (s *Store) VerifyDeviceTokenDeviceID(token string) (string, bool) {
	tok := strings.TrimSpace(token)
	if tok == "" {
		return "", false
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	for devID, issued := range s.disk.DeviceTokens {
		if hmac.Equal([]byte(issued), []byte(tok)) {
			for _, dev := range s.disk.PairedDevices {
				if dev.DeviceID == devID {
					if dev.Status == "APPROVED" {
						return devID, true
					}
					return "", false
				}
			}
			return devID, true
		}
	}
	return "", false
}

func (s *Store) VerifyDeviceToken(token string) bool {
	_, ok := s.VerifyDeviceTokenDeviceID(token)
	return ok
}

func (s *Store) VerifyOfferToken(token string) bool {
	tok := strings.TrimSpace(token)
	if tok == "" {
		return false
	}
	s.mu.RLock()
	secret := s.offerSecret
	sid := s.disk.ServerID
	s.mu.RUnlock()
	return crypto.VerifyOfferToken(secret, sid, tok, time.Now().Unix())
}

func truncateRunes(s string, maxRunes int) string {
	if maxRunes <= 0 || utf8.RuneCountInString(s) <= maxRunes {
		return s
	}
	n := 0
	for i := range s {
		if n == maxRunes {
			return s[:i]
		}
		n++
	}
	return s
}

func buildCompactOffer(info proto.HostInfo, hmacSecret string, ttl time.Duration) (crypto.PairingOffer, string) {
	if ttl <= 0 || ttl > 24*time.Hour {
		ttl = OfferTTL
	}
	exp := time.Now().Add(ttl).Unix()
	offerToken := crypto.SignOfferToken(hmacSecret, info.ServerID, exp)
	hostPub := info.HostPublicKey
	if hostPub == "" {
		hostPub = info.RelayPublicKey
	}

	trimSlice := func(in []string, max int) []string {
		if len(in) <= max {
			return append([]string(nil), in...)
		}
		return append([]string(nil), in[:max]...)
	}

	isLoopbackEndpoint := func(ep string) bool {
		low := strings.ToLower(strings.TrimSpace(ep))
		return strings.Contains(low, "://127.0.0.1:") ||
			strings.Contains(low, "://localhost:") ||
			strings.Contains(low, "://[::1]:") ||
			strings.HasSuffix(low, "://127.0.0.1/ws") ||
			strings.HasSuffix(low, "://localhost/ws")
	}

	tsSet := make(map[string]struct{}, len(info.TailscaleEndpoints))
	cleanTS := make([]string, 0, len(info.TailscaleEndpoints))
	for _, ep := range info.TailscaleEndpoints {
		e := strings.TrimSpace(ep)
		if e == "" {
			continue
		}
		if _, dup := tsSet[e]; !dup {
			tsSet[e] = struct{}{}
			cleanTS = append(cleanTS, e)
		}
	}

	nonLoopEndpoints := make([]string, 0, len(info.Endpoints))
	loopEndpoints := make([]string, 0, 1)
	epSeen := make(map[string]struct{}, len(info.Endpoints))
	for _, ep := range info.Endpoints {
		e := strings.TrimSpace(ep)
		if e == "" {
			continue
		}
		if _, inTS := tsSet[e]; inTS {
			// Already carried in TailscaleEndpoints; omit duplicate to keep QR smaller & easier to scan.
			continue
		}
		if _, dup := epSeen[e]; dup {
			continue
		}
		epSeen[e] = struct{}{}
		if isLoopbackEndpoint(e) {
			loopEndpoints = append(loopEndpoints, e)
		} else {
			nonLoopEndpoints = append(nonLoopEndpoints, e)
		}
	}
	effectiveEndpoints := nonLoopEndpoints
	if len(effectiveEndpoints) == 0 && len(cleanTS) == 0 && strings.TrimSpace(info.TunnelURL) == "" {
		effectiveEndpoints = loopEndpoints
	}

	offer := crypto.PairingOffer{
		Version:            2,
		ServerID:           info.ServerID,
		Name:               info.Name,
		OSKind:             info.OSKind,
		HostPubKey:         hostPub,
		OfferToken:         offerToken,
		ExpiresAtUnix:      exp,
		Endpoints:          trimSlice(effectiveEndpoints, 4),
		TailscaleEndpoints: trimSlice(cleanTS, 2),
		TunnelURL:          info.TunnelURL,
		RelayURL:           info.RelayURL,
	}
	const maxQRBytes = 858
	uri := crypto.EncodePairingOfferURI(offer)
	if len(uri) > 840 {
		offer.Endpoints = trimSlice(effectiveEndpoints, 2)
		offer.TailscaleEndpoints = trimSlice(cleanTS, 1)
		uri = crypto.EncodePairingOfferURI(offer)
	}
	if len(uri) > maxQRBytes {
		offer.Endpoints = trimSlice(effectiveEndpoints, 1)
		offer.TailscaleEndpoints = trimSlice(cleanTS, 1)
		offer.Name = truncateRunes(offer.Name, 32)
		uri = crypto.EncodePairingOfferURI(offer)
	}
	if len(uri) > maxQRBytes {
		offer.TailscaleEndpoints = nil
		offer.Name = truncateRunes(offer.Name, 20)
		uri = crypto.EncodePairingOfferURI(offer)
	}
	if len(uri) > maxQRBytes {
		offer.Endpoints = nil
		if offer.TunnelURL != "" {
			offer.RelayURL = ""
		}
		uri = crypto.EncodePairingOfferURI(offer)
	}
	return offer, uri
}

func (s *Store) BuildPairingOffer(ttl time.Duration) (crypto.PairingOffer, string) {
	s.mu.RLock()
	info := s.hostInfo
	secret := s.offerSecret
	embeddedEps := append([]string(nil), s.embeddedTSEndpoints...)
	s.mu.RUnlock()
	info.Endpoints = s.currentEndpoints(info.Port, info.ListenAddr)
	info.TailscaleEndpoints = currentTailscaleEndpoints(info.Port, info.ListenAddr, embeddedEps)
	return buildCompactOffer(info, secret, ttl)
}

func normalizeDigits(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r >= '0' && r <= '9' {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func (s *Store) IssueDeviceToken(deviceID string) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	tok := crypto.SignHMACToken(s.disk.HMACSecret, deviceID+":"+crypto.GenerateToken()[:16])
	s.disk.DeviceTokens[deviceID] = tok
	s.scheduleSaveLocked()
	return tok
}

func (s *Store) RequireDeviceApproval() bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.disk.RequireDeviceApproval
}

func (s *Store) SetRequireDeviceApproval(require bool) proto.HostInfo {
	var updatedInfo proto.HostInfo
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		d.RequireDeviceApproval = require
		s.hostInfo.RequireDeviceApproval = require
		updatedInfo = s.hostInfoSnapshotLocked(d)
		return proto.DeltaPatch{HostInfo: &updatedInfo}
	})
	return updatedInfo
}

func (s *Store) CustomTunnelURL() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.disk.CustomTunnelURL
}

func (s *Store) SetCustomTunnelURL(rawURL string) {
	s.mu.Lock()
	s.disk.CustomTunnelURL = strings.TrimSpace(rawURL)
	s.scheduleSaveLocked()
	s.mu.Unlock()
}

func (s *Store) UpdateTunnelInfo(status, tunnelURL string) {
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		s.hostInfo.TunnelStatus = status
		s.hostInfo.TunnelURL = tunnelURL
		hi := s.hostInfoSnapshotLocked(d)
		return proto.DeltaPatch{HostInfo: &hi}
	})
}

func (s *Store) EmbeddedTailscaleConfig() (enabled bool, controlURL, hostname string) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.disk.EmbeddedTailscaleEnabled, s.disk.EmbeddedTailscaleControlURL, s.disk.EmbeddedTailscaleHostname
}

func (s *Store) SetEmbeddedTailscaleConfig(enabled bool, controlURL, hostname string) {
	s.mu.Lock()
	s.disk.EmbeddedTailscaleEnabled = enabled
	s.disk.EmbeddedTailscaleControlURL = strings.TrimSpace(controlURL)
	s.disk.EmbeddedTailscaleHostname = strings.TrimSpace(hostname)
	s.scheduleSaveLocked()
	s.mu.Unlock()
}

func (s *Store) SetEmbeddedTailscaleEndpoints(endpoints []string) {
	clean := make([]string, 0, len(endpoints))
	seen := make(map[string]struct{}, len(endpoints))
	for _, ep := range endpoints {
		c := strings.TrimSpace(ep)
		if c == "" {
			continue
		}
		if _, ok := seen[c]; !ok {
			seen[c] = struct{}{}
			clean = append(clean, c)
		}
	}
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		s.embeddedTSEndpoints = clean
		hi := s.hostInfoSnapshotLocked(d)
		return proto.DeltaPatch{HostInfo: &hi}
	})
}

func (s *Store) PairedDevices() []proto.PairedDevice {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]proto.PairedDevice, len(s.disk.PairedDevices))
	copy(out, s.disk.PairedDevices)
	return out
}

func (s *Store) hostInfoSnapshotLocked(d *DiskState) proto.HostInfo {
	info := s.hostInfo
	info.Endpoints = s.currentEndpoints(info.Port, info.ListenAddr)
	info.TailscaleEndpoints = currentTailscaleEndpoints(info.Port, info.ListenAddr, s.embeddedTSEndpoints)
	info.RequireDeviceApproval = d.RequireDeviceApproval
	info.PairedDevices = append([]proto.PairedDevice(nil), d.PairedDevices...)
	if info.HostPublicKey != "" && info.ServerID != "" {
		_, uri := buildCompactOffer(info, s.offerSecret, OfferTTL)
		info.PairingOfferURI = uri
	}
	return info
}

const maxPendingDeviceRequests = 8

func (s *Store) RegisterOrRequestDevice(
	deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr string,
) (proto.PairedDevice, string, bool) {
	return s.registerDeviceInternal(deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr, false, false, false, false, false)
}

// RegisterOrRequestDeviceAuthenticated registers or updates a device while indicating whether the
// caller presented a verified offerToken or cryptographically proved possession of clientPubKey.
func (s *Store) RegisterOrRequestDeviceAuthenticated(
	deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr string,
	authenticatedOffer bool,
	pubKeyProven bool,
) (proto.PairedDevice, string, bool) {
	return s.registerDeviceInternal(deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr, false, false, false, authenticatedOffer, pubKeyProven)
}

// RegisterOrRequestDeviceWithPolicy is RegisterOrRequestDevice with an option to require host approval
// for this registration even when the global RequireDeviceApproval policy is off.
func (s *Store) RegisterOrRequestDeviceWithPolicy(
	deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr string,
	forceApproval bool,
) (proto.PairedDevice, string, bool) {
	return s.registerDeviceInternal(deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr, forceApproval, false, false, false, false)
}

// RegisterOrRequestDeviceAutoApproved immediately approves a device when the caller already proved
// host OS ownership (e.g., loopback or SSH local forward carrying ~/.milo/local_auth_token).
func (s *Store) RegisterOrRequestDeviceAutoApproved(
	deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr string,
) (proto.PairedDevice, string, bool) {
	return s.registerDeviceInternal(deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr, false, true, false, true, true)
}

// RegisterUnauthenticatedApprovalRequest creates a strictly PENDING approval request for a direct
// connection without an offer token (e.g., LAN/Tailscale AirDrop-style confirmation). It NEVER
// auto-approves and NEVER overwrites or leaks an existing APPROVED device's slot or token.
func (s *Store) RegisterUnauthenticatedApprovalRequest(
	deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr string,
) proto.PairedDevice {
	dev, _, _ := s.registerDeviceInternal(deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr, true, false, true, false, false)
	return dev
}

func (s *Store) registerDeviceInternal(
	deviceID, deviceName, platform, osKind, clientPubKey, safetyFP, transport, remoteAddr string,
	forceApproval bool,
	autoApprove bool,
	isolateExistingApproved bool,
	authenticatedOffer bool,
	pubKeyProven bool,
) (proto.PairedDevice, string, bool) {
	now := time.Now().UnixMilli()
	cleanID := strings.TrimSpace(deviceID)
	cleanPub := strings.TrimSpace(clientPubKey)
	cleanName := strings.TrimSpace(deviceName)
	if cleanName == "" {
		cleanName = "Mobile Device"
	}
	if cleanOS := strings.TrimSpace(osKind); cleanOS != "" {
		osKind = cleanOS
	} else {
		osKind = "ANDROID"
	}

	var outDev proto.PairedDevice
	var issuedTok string
	var approved bool

	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		if d.ApprovalAckCodes == nil {
			d.ApprovalAckCodes = make(map[string]string)
		}
		if d.ApprovalAckExpiresAt == nil {
			d.ApprovalAckExpiresAt = make(map[string]int64)
		}
		idx := -1
		if cleanID != "" {
			for i := range d.PairedDevices {
				if d.PairedDevices[i].DeviceID == cleanID {
					idx = i
					break
				}
			}
		}
		if idx < 0 && cleanPub != "" {
			for i := range d.PairedDevices {
				if d.PairedDevices[i].ClientPubKey == cleanPub {
					idx = i
					break
				}
			}
		}

		// Security: never allow a mismatched or missing ClientPubKey (or an unauthenticated caller
		// that has not proved offerToken or private-key possession) to hijack an existing device's
		// approval state, overwrite its PENDING/APPROVED slot, or read back its DeviceToken.
		if idx >= 0 {
			existing := d.PairedDevices[idx]
			unprovenExisting := !autoApprove && !authenticatedOffer && !pubKeyProven &&
				(existing.Status == "APPROVED" || existing.Status == "PENDING")
			pubConflict := (existing.ClientPubKey != "" && existing.ClientPubKey != cleanPub) ||
				(existing.ClientPubKey == "" && !autoApprove && (!authenticatedOffer || cleanPub != ""))
			if pubConflict || unprovenExisting || (isolateExistingApproved && (existing.Status == "APPROVED" || existing.Status == "PENDING")) {
				if !autoApprove && !authenticatedOffer && !pubKeyProven && cleanPub != "" && existing.ClientPubKey == cleanPub {
					cleanPub = ""
				}
				idx = -1
				cleanID = s.NextID("mob")
			} else {
				cleanID = existing.DeviceID
			}
		}
		if cleanID == "" {
			cleanID = s.NextID("mob")
		}

		alreadyApproved := !isolateExistingApproved && idx >= 0 && d.PairedDevices[idx].Status == "APPROVED" &&
			(d.PairedDevices[idx].ClientPubKey == "" || d.PairedDevices[idx].ClientPubKey == cleanPub)
		needApproval := !autoApprove && (isolateExistingApproved || ((d.RequireDeviceApproval || forceApproval) && !alreadyApproved))
		if needApproval {
			appCode := crypto.GenerateApprovalCode()
			dev := proto.PairedDevice{
				DeviceID:          cleanID,
				DeviceName:        cleanName,
				Platform:          platform,
				OSKind:            osKind,
				ClientPubKey:      cleanPub,
				SafetyFingerprint: safetyFP,
				Transport:         transport,
				RemoteAddr:        remoteAddr,
				Status:            "PENDING",
				ApprovalCode:      appCode,
				PairedAtMs:        now,
				LastSeenAtMs:      now,
			}
			if idx >= 0 {
				d.PairedDevices[idx] = dev
			} else {
				d.PairedDevices = append([]proto.PairedDevice{dev}, d.PairedDevices...)
			}
			delete(d.DeviceTokens, cleanID)
			d.ApprovalAckCodes[cleanID] = appCode
			d.ApprovalAckExpiresAt[cleanID] = now + int64((15 * time.Minute).Milliseconds())
			// Cap active PENDING requests to bound memory and prevent approval-card UI flooding.
			pendingSeen := 0
			kept := make([]proto.PairedDevice, 0, len(d.PairedDevices))
			for _, item := range d.PairedDevices {
				if item.Status == "PENDING" {
					pendingSeen++
					if pendingSeen > maxPendingDeviceRequests {
						delete(d.ApprovalAckCodes, item.DeviceID)
						delete(d.ApprovalAckExpiresAt, item.DeviceID)
						delete(d.DeviceTokens, item.DeviceID)
						continue
					}
				}
				kept = append(kept, item)
			}
			d.PairedDevices = kept
			outDev = dev
			approved = false
		} else {
			dev := proto.PairedDevice{
				DeviceID:          cleanID,
				DeviceName:        cleanName,
				Platform:          platform,
				OSKind:            osKind,
				ClientPubKey:      cleanPub,
				SafetyFingerprint: safetyFP,
				Transport:         transport,
				RemoteAddr:        remoteAddr,
				Status:            "APPROVED",
				PairedAtMs:        now,
				LastSeenAtMs:      now,
			}
			if idx >= 0 {
				dev.PairedAtMs = d.PairedDevices[idx].PairedAtMs
				if dev.PairedAtMs == 0 {
					dev.PairedAtMs = now
				}
			}
			if idx >= 0 {
				d.PairedDevices[idx] = dev
			} else {
				d.PairedDevices = append([]proto.PairedDevice{dev}, d.PairedDevices...)
			}
			delete(d.ApprovalAckCodes, cleanID)
			delete(d.ApprovalAckExpiresAt, cleanID)
			tok := d.DeviceTokens[cleanID]
			if tok == "" {
				tok = crypto.SignHMACToken(d.HMACSecret, cleanID+":"+crypto.GenerateToken()[:16])
				d.DeviceTokens[cleanID] = tok
			}
			issuedTok = tok
			outDev = dev
			approved = true
		}
		hi := s.hostInfoSnapshotLocked(d)
		return proto.DeltaPatch{HostInfo: &hi}
	})
	return outDev, issuedTok, approved
}

func (s *Store) ApprovePairedDevice(idOrCode string) (*proto.PairedDevice, string, bool) {
	clean := strings.TrimSpace(idOrCode)
	digits := normalizeDigits(clean)
	var outDev *proto.PairedDevice
	var tok string
	var found bool

	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		if d.ApprovalAckCodes == nil {
			d.ApprovalAckCodes = make(map[string]string)
		}
		if d.ApprovalAckExpiresAt == nil {
			d.ApprovalAckExpiresAt = make(map[string]int64)
		}
		for i := range d.PairedDevices {
			dev := &d.PairedDevices[i]
			matchID := clean != "" && dev.DeviceID == clean
			matchCode := digits != "" && dev.Status == "PENDING" && crypto.ConstantTimeEqual(normalizeDigits(dev.ApprovalCode), digits)
			if matchID || matchCode {
				nowMs := time.Now().UnixMilli()
				if dev.ApprovalCode != "" {
					d.ApprovalAckCodes[dev.DeviceID] = dev.ApprovalCode
					d.ApprovalAckExpiresAt[dev.DeviceID] = nowMs + int64((5 * time.Minute).Milliseconds())
				}
				dev.Status = "APPROVED"
				dev.ApprovalCode = ""
				dev.LastSeenAtMs = nowMs
				tok = crypto.SignHMACToken(d.HMACSecret, dev.DeviceID+":"+crypto.GenerateToken()[:16])
				d.DeviceTokens[dev.DeviceID] = tok
				cp := *dev
				outDev = &cp
				found = true
				hi := s.hostInfoSnapshotLocked(d)
				return proto.DeltaPatch{HostInfo: &hi}
			}
		}
		return proto.DeltaPatch{}
	})
	return outDev, tok, found
}

func (s *Store) RevokePairedDevice(deviceID string) bool {
	clean := strings.TrimSpace(deviceID)
	if clean == "" {
		return false
	}
	found := false
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		for i := range d.PairedDevices {
			if d.PairedDevices[i].DeviceID == clean {
				d.PairedDevices[i].Status = "REVOKED"
				d.PairedDevices[i].ApprovalCode = ""
				delete(d.DeviceTokens, clean)
				delete(d.ApprovalAckCodes, clean)
				delete(d.ApprovalAckExpiresAt, clean)
				found = true
				hi := s.hostInfoSnapshotLocked(d)
				return proto.DeltaPatch{HostInfo: &hi}
			}
		}
		return proto.DeltaPatch{}
	})
	if found {
		// Invalidate any previously issued QR/offer links the revoked device may have seen.
		s.RotateOffer()
	}
	return found
}

func (s *Store) VerifyDeviceByID(deviceID string) bool {
	clean := strings.TrimSpace(deviceID)
	if clean == "" {
		return false
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, dev := range s.disk.PairedDevices {
		if dev.DeviceID == clean {
			return dev.Status == "APPROVED"
		}
	}
	_, hasTok := s.disk.DeviceTokens[clean]
	return hasTok
}

func (s *Store) VerifyDeviceByPubKey(clientPubKey string) (proto.PairedDevice, bool) {
	clean := strings.TrimSpace(clientPubKey)
	if clean == "" {
		return proto.PairedDevice{}, false
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, dev := range s.disk.PairedDevices {
		if dev.ClientPubKey == clean && dev.Status == "APPROVED" {
			return dev, true
		}
	}
	return proto.PairedDevice{}, false
}

func (s *Store) TouchDevice(deviceID, transport, remoteAddr string) {
	if strings.TrimSpace(deviceID) == "" {
		return
	}
	s.UpdateNoEmit(func(d *DiskState) {
		delete(d.ApprovalAckCodes, deviceID)
		delete(d.ApprovalAckExpiresAt, deviceID)
		for i := range d.PairedDevices {
			if d.PairedDevices[i].DeviceID == deviceID {
				d.PairedDevices[i].LastSeenAtMs = time.Now().UnixMilli()
				if transport != "" {
					// Preserve SSH label when forwarded over loopback 127.0.0.1
					if !(strings.EqualFold(transport, "LOCAL") && strings.EqualFold(d.PairedDevices[i].Transport, "SSH")) {
						d.PairedDevices[i].Transport = transport
					}
				}
				if remoteAddr != "" {
					d.PairedDevices[i].RemoteAddr = remoteAddr
				}
				break
			}
		}
	})
}

func (s *Store) GetPendingDeviceStatus(deviceID, approvalCode string) (status string, dev *proto.PairedDevice, token string) {
	st, d, tok, _ := s.GetPendingDeviceStatusDetailed(deviceID, approvalCode)
	return st, d, tok
}

func (s *Store) GetPendingDeviceStatusDetailed(deviceID, approvalCode string) (status string, dev *proto.PairedDevice, token string, codeMatched bool) {
	cleanID := strings.TrimSpace(deviceID)
	digits := normalizeDigits(approvalCode)
	nowMs := time.Now().UnixMilli()
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, item := range s.disk.PairedDevices {
		if item.DeviceID != cleanID {
			continue
		}
		cp := item
		switch item.Status {
		case "APPROVED":
			ack := normalizeDigits(s.disk.ApprovalAckCodes[cleanID])
			exp := s.disk.ApprovalAckExpiresAt[cleanID]
			if exp > 0 && nowMs > exp {
				return "APPROVED", &cp, "", false
			}
			if digits != "" && ack != "" && crypto.ConstantTimeEqual(ack, digits) {
				return "APPROVED", &cp, s.disk.DeviceTokens[cleanID], true
			}
			return "APPROVED", &cp, "", false
		case "PENDING":
			pendCode := normalizeDigits(item.ApprovalCode)
			matched := digits != "" && pendCode != "" && crypto.ConstantTimeEqual(pendCode, digits)
			return "PENDING", &cp, "", matched
		default:
			return item.Status, &cp, "", false
		}
	}
	return "NOT_FOUND", nil, "", false
}

func (s *Store) AddSubscriber(sub Subscriber) {
	s.subsMu.Lock()
	s.subs[sub] = struct{}{}
	s.subsMu.Unlock()
}

func (s *Store) RemoveSubscriber(sub Subscriber) {
	s.subsMu.Lock()
	delete(s.subs, sub)
	s.subsMu.Unlock()
}

func (s *Store) SubscriberCount() int {
	s.subsMu.RLock()
	defer s.subsMu.RUnlock()
	return len(s.subs)
}

func (s *Store) BroadcastEnvelope(env proto.RpcEnvelope) {
	if s.SubscriberCount() == 0 {
		return
	}
	if env.Type == proto.EventNotify && env.Notify != nil {
		clean := *env.Notify
		clean.Title = proto.StripMarkdownForNotification(clean.Title)
		clean.Body = proto.StripMarkdownForNotification(clean.Body)
		if clean.SenderName != "" {
			clean.SenderName = proto.StripMarkdownForNotification(clean.SenderName)
		}
		if clean.ConversationName != "" {
			clean.ConversationName = proto.StripMarkdownForNotification(clean.ConversationName)
		}
		env.Notify = &clean
	}
	raw, err := json.Marshal(env)
	if err != nil {
		return
	}
	s.subsMu.RLock()
	targets := make([]Subscriber, 0, len(s.subs))
	for sub := range s.subs {
		targets = append(targets, sub)
	}
	s.subsMu.RUnlock()
	var packed []byte
	packedDone := false
	for _, sub := range targets {
		if ps, ok := sub.(PrepackedSubscriber); ok {
			if ps.NeedsPrepackedEnvelope() {
				if !packedDone {
					packed = PackBinaryJSONEnvelope(raw)
					packedDone = true
				}
				ps.SendPrepacked(raw, packed)
			} else {
				ps.SendPrepacked(raw, nil)
			}
			continue
		}
		sub.SendBytes(raw)
	}
}

// fnvNoTrailingNL computes 64-bit FNV-1a over streamed JSON bytes while stripping the
// single trailing '\n' appended by encoding/json.Encoder.Encode, yielding output
// bit-identical to crypto.FNV1a64(json.Marshal(v)) without allocating a copy buffer.
type fnvNoTrailingNL struct {
	h       uint64
	hasPrev bool
	prev    byte
}

func newFNVNoTrailingNL() fnvNoTrailingNL {
	return fnvNoTrailingNL{h: 14695981039346656037}
}

func (w *fnvNoTrailingNL) Write(p []byte) (int, error) {
	if len(p) == 0 {
		return 0, nil
	}
	h := w.h
	if w.hasPrev {
		h ^= uint64(w.prev)
		h *= 1099511628211
	}
	last := len(p) - 1
	for i := 0; i < last; i++ {
		h ^= uint64(p[i])
		h *= 1099511628211
	}
	w.prev = p[last]
	w.hasPrev = true
	w.h = h
	return len(p), nil
}

func (w *fnvNoTrailingNL) Sum64() uint64 {
	h := w.h
	if w.hasPrev && w.prev != '\n' {
		h ^= uint64(w.prev)
		h *= 1099511628211
	}
	return h
}

func (s *Store) computeStateHashLocked() string {
	hashDoc := struct {
		Projects         []proto.Project         `json:"projects"`
		Sessions         []proto.ChatSession     `json:"sessions"`
		Bots             []proto.BotContact      `json:"bots"`
		BotConversations []proto.BotConversation `json:"botConversations"`
		ScheduledTasks   []proto.ScheduledTask   `json:"scheduledTasks"`
		Settings         proto.ExecutionSettings `json:"settings"`
		Plugins          []proto.PluginItem      `json:"plugins"`
		StudioArtworks   []proto.StudioArtwork   `json:"studioArtworks,omitempty"`
	}{
		Projects:         s.disk.Projects,
		Sessions:         s.disk.Sessions,
		Bots:             s.disk.Bots,
		BotConversations: s.disk.BotConversations,
		ScheduledTasks:   s.disk.ScheduledTasks,
		Settings:         s.disk.Settings,
		Plugins:          s.disk.Plugins,
		StudioArtworks:   s.disk.StudioArtworks,
	}
	hw := newFNVNoTrailingNL()
	enc := json.NewEncoder(&hw)
	_ = enc.Encode(hashDoc)
	return fmt.Sprintf("%016x", hw.Sum64())
}

func (s *Store) stateHashRLocked() string {
	s.hashMu.Lock()
	hash := s.cachedStateHash
	if hash == "" || s.hashDirty.Load() || s.cachedHashRev != s.disk.Rev {
		hash = s.computeStateHashLocked()
		s.cachedStateHash = hash
		s.cachedHashRev = s.disk.Rev
		s.hashDirty.Store(false)
	}
	s.hashMu.Unlock()
	return hash
}

// StateHash returns the cached FNV-1a64 workspace state hash without deep-cloning the workspace.
func (s *Store) StateHash() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.stateHashRLocked()
}

func (s *Store) recomputeStateHashLocked() {
	h := s.computeStateHashLocked()
	s.hashMu.Lock()
	s.cachedStateHash = h
	s.cachedHashRev = s.disk.Rev
	s.hashDirty.Store(false)
	s.hashMu.Unlock()
}

func (s *Store) NextID(prefix string) string {
	n := s.uidCounter.Add(1)
	return fmt.Sprintf("%s_%d_%d", prefix, n, time.Now().UnixMilli())
}

func (s *Store) NextBotOrderSeq() int {
	return int(s.botOrderSeq.Add(1))
}

func (s *Store) Snapshot() proto.WorkspaceSyncSnapshot {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.snapshotLocked()
}

func (s *Store) snapshotLocked() proto.WorkspaceSyncSnapshot {
	info := cloneHostInfo(s.hostInfoSnapshotLocked(&s.disk))
	hash := s.stateHashRLocked()
	snap := proto.WorkspaceSyncSnapshot{
		Rev:                   s.disk.Rev,
		HostInfo:              info,
		Projects:              cloneProjects(s.disk.Projects),
		Sessions:              cloneSessions(s.disk.Sessions),
		Bots:                  cloneBotContacts(s.disk.Bots),
		BotConversations:      cloneBotConvs(s.disk.BotConversations),
		ScheduledTasks:        cloneScheduledTasks(s.disk.ScheduledTasks),
		ProviderSubscriptions: cloneProviderSubs(s.disk.ProviderSubscriptions),
		ModelCatalog:          cloneModelCatalog(s.disk.ModelCatalog),
		Quota:                 s.disk.Quota,
		ConnectedHosts:        append([]proto.ConnectedHost(nil), s.disk.ConnectedHosts...),
		Settings:              cloneSettings(s.disk.Settings),
		Plugins:               clonePlugins(s.disk.Plugins),
		ProviderConfigs:       cloneProviderConfigs(s.disk.ProviderConfigs),
		StudioArtworks:        cloneStudioArtworks(s.disk.StudioArtworks),
		StateHash:             hash,
	}
	return snap
}

func (s *Store) DeltasSince(sinceRev uint64) ([]proto.DeltaPatch, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if s.disk.Rev == 0 || sinceRev == 0 || sinceRev > s.disk.Rev {
		return nil, false
	}
	if sinceRev == s.disk.Rev {
		return nil, true
	}
	if len(s.deltaRing) == 0 || s.deltaRing[0].Rev == 0 || sinceRev < s.deltaRing[0].Rev-1 {
		return nil, false
	}
	var out []proto.DeltaPatch
	for _, d := range s.deltaRing {
		if d.Rev > sinceRev {
			out = append(out, cloneDeltaPatch(d))
		}
	}
	return out, true
}

func (s *Store) drainEmitQueue() {
	s.emitDrainMu.Lock()
	defer s.emitDrainMu.Unlock()
	for {
		s.emitQueueMu.Lock()
		if len(s.emitQueue) == 0 {
			s.emitQueueMu.Unlock()
			return
		}
		batch := s.emitQueue
		s.emitQueue = nil
		s.emitQueueMu.Unlock()
		for _, env := range batch {
			s.BroadcastEnvelope(env)
		}
	}
}

func isEphemeralStreamingDeltaKind(kind string) bool {
	switch kind {
	case "messageChunk", "thinkingChunk", "botBubbleChunk", "botThinkingChunk",
		"botActivity", "sessionProcessStep", "botProcessStep":
		return true
	default:
		return false
	}
}

func (s *Store) MutateAndEmit(deltaKind string, fn func(d *DiskState) proto.DeltaPatch) proto.DeltaPatch {
	s.mu.Lock()
	patch := fn(&s.disk)
	if isEmptyDeltaPatch(patch) {
		s.mu.Unlock()
		return patch
	}
	s.disk.Rev++
	patch = cloneDeltaPatch(patch)
	patch.Rev = s.disk.Rev
	if patch.Kind == "" {
		patch.Kind = deltaKind
	}
	s.deltaRing = append(s.deltaRing, patch)
	if len(s.deltaRing) > MaxDeltaRing {
		shift := len(s.deltaRing) - MaxDeltaRing
		copy(s.deltaRing, s.deltaRing[shift:])
		clear(s.deltaRing[MaxDeltaRing:])
		s.deltaRing = s.deltaRing[:MaxDeltaRing]
	}
	s.hashDirty.Store(true)
	if isEphemeralStreamingDeltaKind(patch.Kind) {
		s.scheduleSaveEphemeralLocked()
	} else {
		s.scheduleSaveLocked()
	}

	emitCopy := patch
	env := proto.RpcEnvelope{
		Type:        proto.EventSyncDelta,
		Delta:       &emitCopy,
		TimestampMs: time.Now().UnixMilli(),
	}
	s.emitQueueMu.Lock()
	s.emitQueue = append(s.emitQueue, env)
	s.emitQueueMu.Unlock()
	s.mu.Unlock()

	s.drainEmitQueue()
	return patch
}

func (s *Store) Read(fn func(d *DiskState)) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	fn(&s.disk)
}

func (s *Store) UpdateNoEmit(fn func(d *DiskState)) {
	s.mu.Lock()
	defer s.mu.Unlock()
	fn(&s.disk)
	s.hashDirty.Store(true)
	s.scheduleSaveLocked()
}

func (s *Store) scheduleSaveLocked() {
	s.persistSeq.Add(1)
	if s.closed {
		return
	}
	s.persistUrgent.Store(true)
	select {
	case s.persistWake <- struct{}{}:
	default:
	}
}

func (s *Store) scheduleSaveEphemeralLocked() {
	s.persistSeq.Add(1)
	if s.closed {
		return
	}
	select {
	case s.persistWake <- struct{}{}:
	default:
	}
}

const (
	durablePersistDelay   = 250 * time.Millisecond
	ephemeralPersistDelay = 2500 * time.Millisecond
)

func (s *Store) persistLoop() {
	defer close(s.persistDone)
	var timer *time.Timer
	var timerC <-chan time.Time
	timerUrgent := false
	stopTimer := func() {
		if timer != nil {
			if !timer.Stop() {
				select {
				case <-timer.C:
				default:
				}
			}
			timer = nil
			timerC = nil
			timerUrgent = false
		}
	}
	defer stopTimer()

	for {
		select {
		case <-s.persistStop:
			return
		case <-s.persistWake:
			urgent := s.persistUrgent.Swap(false)
			if urgent {
				stopTimer()
				timer = time.NewTimer(durablePersistDelay)
				timerC = timer.C
				timerUrgent = true
			} else if timer == nil {
				timer = time.NewTimer(ephemeralPersistDelay)
				timerC = timer.C
				timerUrgent = false
			} else if !timerUrgent {
				// Ephemeral timer already running; keep periodic checkpoint cadence.
			}
		case <-timerC:
			timer = nil
			timerC = nil
			timerUrgent = false
			s.persistOnce(false)
		}
	}
}

func (s *Store) FlushNow() {
	s.mu.RLock()
	closed := s.closed
	s.mu.RUnlock()
	if closed {
		return
	}
	s.persistOnce(true)
}

// Close stops the background persist loop, flushes pending state once synchronously,
// and ensures no late goroutines touch dataDir during shutdown or test cleanup.
func (s *Store) Close() {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return
	}
	s.closed = true
	s.mu.Unlock()

	close(s.persistStop)
	<-s.persistDone
	s.persistOnce(true)
}

func writeFileAtomicFsync(path string, data []byte, perm os.FileMode) error {
	f, err := os.CreateTemp(filepath.Dir(path), "."+filepath.Base(path)+".tmp-*")
	if err != nil {
		return err
	}
	tmp := f.Name()
	defer os.Remove(tmp)
	if err = f.Chmod(perm); err != nil {
		_ = f.Close()
		return err
	}
	if _, err := f.Write(data); err != nil {
		_ = f.Close()
		return err
	}
	if err := f.Sync(); err != nil {
		_ = f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// persistOnce snapshots DiskState briefly under s.mu.RLock, releases s.mu, and performs
// compact JSON encoding, atomic .bak rotation (reusing in-memory lastGoodSavedBytes),
// and fsync strictly under persistMu so global store lock is never blocked by disk I/O.
func (s *Store) persistOnce(force bool) {
	s.persistMu.Lock()
	defer s.persistMu.Unlock()

	curSeq := s.persistSeq.Load()
	if !force && curSeq == s.persistedSeq.Load() && len(s.lastGoodSavedBytes) > 0 {
		return
	}

	s.mu.RLock()
	if s.stateUnreadable {
		s.mu.RUnlock()
		log.Printf("[store] WARNING: skipping persist to %s because primary state file was unreadable at startup", s.statePath)
		return
	}
	snap := cloneDiskState(&s.disk)
	seqCaptured := s.persistSeq.Load()
	s.mu.RUnlock()

	if _, statErr := os.Stat(s.dataDir); errors.Is(statErr, os.ErrNotExist) {
		return
	}
	raw, err := json.Marshal(snap)
	if err != nil {
		return
	}
	// Maintain a last-known-good .bak copy without paying a second full fsync() on every save:
	// hard-link the ALREADY-fsynced primary state file to .bak.tmp -> atomic rename to .bak (O(1) inode op),
	// falling back to writeFileAtomicFsync only if hardlinks are unsupported on the filesystem.
	if len(s.lastGoodSavedBytes) > 0 {
		bakPath := s.statePath + ".bak"
		bakTmp := bakPath + ".tmp"
		_ = os.Remove(bakTmp)
		if os.Link(s.statePath, bakTmp) == nil && os.Rename(bakTmp, bakPath) == nil {
			// .bak now points atomically to the previously fsynced primary inode.
		} else {
			_ = os.Remove(bakTmp)
			_ = writeFileAtomicFsync(bakPath, s.lastGoodSavedBytes, 0o600)
		}
	}
	if err := writeFileAtomicFsync(s.statePath, raw, 0o600); err != nil {
		log.Printf("[store] ERROR: failed to persist %s: %v", s.statePath, err)
		return
	}
	s.lastGoodSavedBytes = raw
	if seqCaptured > s.persistedSeq.Load() {
		s.persistedSeq.Store(seqCaptured)
	}
}

// EstimateTokenCostUSD estimates API spend in USD based on provider & model published per-1M rates.
func EstimateTokenCostUSD(provider, model string, inputTokens, outputTokens int) float64 {
	if inputTokens <= 0 && outputTokens <= 0 {
		return 0
	}
	p := strings.ToLower(strings.TrimSpace(provider))
	m := strings.ToLower(strings.TrimSpace(model))
	var inPerM, outPerM float64
	switch p {
	case "deepseek":
		if strings.Contains(m, "reasoner") || strings.Contains(m, "r1") {
			inPerM, outPerM = 0.55, 2.19
		} else {
			inPerM, outPerM = 0.27, 1.10
		}
	case "claude", "anthropic":
		switch {
		case strings.Contains(m, "haiku"):
			inPerM, outPerM = 0.80, 4.00
		case strings.Contains(m, "opus"):
			inPerM, outPerM = 15.0, 75.0
		default:
			inPerM, outPerM = 3.0, 15.0
		}
	case "chatgpt", "openai":
		switch {
		case strings.Contains(m, "mini") || strings.Contains(m, "nano"):
			inPerM, outPerM = 0.25, 2.00
		default:
			inPerM, outPerM = 2.50, 10.00
		}
	case "antigravity", "gemini":
		if strings.Contains(m, "flash") {
			inPerM, outPerM = 0.15, 0.60
		} else {
			inPerM, outPerM = 1.25, 5.00
		}
	case "opencode":
		if strings.Contains(m, "free") {
			return 0
		}
		return 0
	case "ollama":
		return 0
	default:
		inPerM, outPerM = 0.50, 1.50
	}
	return (float64(inputTokens)/1_000_000.0)*inPerM + (float64(outputTokens)/1_000_000.0)*outPerM
}

func startOfLocalWeek(now time.Time) time.Time {
	y, m, d := now.Date()
	dayStart := time.Date(y, m, d, 0, 0, 0, 0, now.Location())
	wd := int(dayStart.Weekday())
	// Treat Monday as start of week (Chinese / ISO standard)
	offset := (wd + 6) % 7
	return dayStart.AddDate(0, 0, -offset)
}

func aggregateProviderUsageStats(buckets []proto.ProviderUsageBucket, now time.Time) map[string]proto.ProviderUsageStats {
	out := make(map[string]proto.ProviderUsageStats)
	if len(buckets) == 0 {
		return out
	}
	todayStr := now.Format("2006-01-02")
	weekStartStr := startOfLocalWeek(now).Format("2006-01-02")
	monthStartStr := time.Date(now.Year(), now.Month(), 1, 0, 0, 0, 0, now.Location()).Format("2006-01-02")

	for _, b := range buckets {
		prov := strings.TrimSpace(b.Provider)
		if prov == "" {
			continue
		}
		toks := b.TotalTokens
		if toks <= 0 {
			toks = b.InputTokens + b.OutputTokens
		}
		if toks <= 0 && b.CostUSD <= 0 {
			continue
		}
		st := out[prov]
		st.Total.Tokens += toks
		st.Total.CostUSD += b.CostUSD
		if b.Date != "" && b.Date != "archive" {
			if b.Date == todayStr {
				st.Today.Tokens += toks
				st.Today.CostUSD += b.CostUSD
			}
			if b.Date >= weekStartStr && b.Date <= todayStr {
				st.Week.Tokens += toks
				st.Week.CostUSD += b.CostUSD
			}
			if b.Date >= monthStartStr && b.Date <= todayStr {
				st.Month.Tokens += toks
				st.Month.CostUSD += b.CostUSD
			}
		}
		out[prov] = st
	}
	return out
}

// ProviderUsageStatsMap computes today/week/month/total token & cost aggregates per provider.
func (s *Store) ProviderUsageStatsMap(now time.Time) map[string]proto.ProviderUsageStats {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return aggregateProviderUsageStats(s.disk.ProviderUsageDaily, now)
}

func (s *Store) RecordUsage(tokens int, isFast bool, isDrawing bool) {
	s.RecordProviderUsage("", "", tokens, 0, isFast, isDrawing)
}

func (s *Store) RecordProviderUsage(provider, model string, inputTokens, outputTokens int, isFast bool, isDrawing bool) {
	if inputTokens < 0 {
		inputTokens = 0
	}
	if outputTokens < 0 {
		outputTokens = 0
	}
	tokens := inputTokens + outputTokens
	if tokens <= 0 && !isDrawing {
		return
	}
	now := time.Now()
	todayStr := now.Format("2006-01-02")
	cutoffStr := now.AddDate(0, 0, -400).Format("2006-01-02")
	prov := strings.TrimSpace(provider)
	cost := 0.0
	if prov != "" && tokens > 0 {
		cost = EstimateTokenCostUSD(prov, model, inputTokens, outputTokens)
	}
	s.MutateAndEmit("hostStatusUpdate", func(d *DiskState) proto.DeltaPatch {
		if tokens > 0 {
			d.Quota.TokensUsed += int64(tokens)
			d.Quota.TokenBalanceLabel = formatTokenLabel(d.Quota.TokensUsed)
		}
		if isDrawing {
			d.Quota.DrawingCredits++
		}
		var updatedSubs []proto.ProviderSubscription
		if prov != "" && tokens > 0 {
			// Fold very old daily buckets (>400d) into a compact "archive" bucket per provider.
			if len(d.ProviderUsageDaily) > 450 {
				var kept []proto.ProviderUsageBucket
				archByProv := map[string]*proto.ProviderUsageBucket{}
				for _, b := range d.ProviderUsageDaily {
					if b.Date == "archive" || (b.Date != "" && b.Date < cutoffStr) {
						ab := archByProv[b.Provider]
						if ab == nil {
							cp := proto.ProviderUsageBucket{Date: "archive", Provider: b.Provider}
							archByProv[b.Provider] = &cp
							ab = &cp
						}
						ab.InputTokens += b.InputTokens
						ab.OutputTokens += b.OutputTokens
						ab.TotalTokens += b.TotalTokens
						ab.CostUSD += b.CostUSD
					} else {
						kept = append(kept, b)
					}
				}
				for _, ab := range archByProv {
					kept = append(kept, *ab)
				}
				d.ProviderUsageDaily = kept
			}
			found := false
			for i := range d.ProviderUsageDaily {
				if d.ProviderUsageDaily[i].Date == todayStr && strings.EqualFold(d.ProviderUsageDaily[i].Provider, prov) {
					d.ProviderUsageDaily[i].InputTokens += int64(inputTokens)
					d.ProviderUsageDaily[i].OutputTokens += int64(outputTokens)
					d.ProviderUsageDaily[i].TotalTokens += int64(tokens)
					d.ProviderUsageDaily[i].CostUSD += cost
					found = true
					break
				}
			}
			if !found {
				d.ProviderUsageDaily = append(d.ProviderUsageDaily, proto.ProviderUsageBucket{
					Date:         todayStr,
					Provider:     prov,
					InputTokens:  int64(inputTokens),
					OutputTokens: int64(outputTokens),
					TotalTokens:  int64(tokens),
					CostUSD:      cost,
				})
			}
			agg := aggregateProviderUsageStats(d.ProviderUsageDaily, now)
			if st, ok := agg[prov]; ok {
				for i := range d.ProviderSubscriptions {
					if strings.EqualFold(d.ProviderSubscriptions[i].Provider, prov) {
						merged := st
						if prev := d.ProviderSubscriptions[i].UsageStats; prev != nil {
							if prev.Today.Tokens > merged.Today.Tokens {
								merged.Today = prev.Today
							}
							if prev.Week.Tokens > merged.Week.Tokens {
								merged.Week = prev.Week
							}
							if prev.Month.Tokens > merged.Month.Tokens {
								merged.Month = prev.Month
							}
							if prev.Total.Tokens > merged.Total.Tokens {
								merged.Total = prev.Total
							}
						}
						d.ProviderSubscriptions[i].UsageStats = &merged
						updatedSubs = cloneProviderSubs(d.ProviderSubscriptions)
						break
					}
				}
			}
		}
		cp := d.Quota
		return proto.DeltaPatch{Quota: &cp, ProviderSubscriptions: updatedSubs}
	})
}

const maxStudioArtworks = 200

func (s *Store) AddStudioArtwork(art proto.StudioArtwork) proto.StudioArtwork {
	if strings.TrimSpace(art.ID) == "" {
		art.ID = s.NextID("art")
	}
	if art.CreatedAtMs <= 0 {
		art.CreatedAtMs = time.Now().UnixMilli()
	}
	s.MutateAndEmit("studioArtworkUpsert", func(d *DiskState) proto.DeltaPatch {
		next := make([]proto.StudioArtwork, 0, len(d.StudioArtworks)+1)
		next = append(next, art)
		for _, existing := range d.StudioArtworks {
			if existing.ID == art.ID || (art.DownloadPath != "" && existing.DownloadPath == art.DownloadPath) {
				continue
			}
			next = append(next, existing)
		}
		if len(next) > maxStudioArtworks {
			next = next[:maxStudioArtworks]
		}
		d.StudioArtworks = next
		cp := art
		return proto.DeltaPatch{
			StudioArtwork:  &cp,
			StudioArtworks: cloneStudioArtworks(d.StudioArtworks),
		}
	})
	return art
}

func (s *Store) DeleteStudioArtwork(id string) bool {
	target := strings.TrimSpace(id)
	if target == "" {
		return false
	}
	deleted := false
	s.MutateAndEmit("studioArtworkDelete", func(d *DiskState) proto.DeltaPatch {
		next := make([]proto.StudioArtwork, 0, len(d.StudioArtworks))
		for _, existing := range d.StudioArtworks {
			if existing.ID == target {
				deleted = true
				continue
			}
			next = append(next, existing)
		}
		if !deleted {
			return proto.DeltaPatch{}
		}
		d.StudioArtworks = next
		return proto.DeltaPatch{
			DeletedArtworkID: target,
			StudioArtworks:   cloneStudioArtworks(d.StudioArtworks),
		}
	})
	return deleted
}

func formatTokenLabel(tokens int64) string {
	switch {
	case tokens >= 1_000_000:
		return fmt.Sprintf("%.2fM", float64(tokens)/1_000_000.0)
	case tokens >= 1_000:
		return fmt.Sprintf("%.1fK", float64(tokens)/1_000.0)
	default:
		return fmt.Sprintf("%d", tokens)
	}
}

func defaultPlugins() []proto.PluginItem {
	return []proto.PluginItem{
		{ID: "pl_mcp_gh", Name: "GitHub 连接器", Description: "关联仓库 PR、Issues 与 CI 状态", Category: "研发", IsEnabled: true},
		{ID: "pl_figma", Name: "Figma 解析", Description: "提取设计稿组件与颜色令牌", Category: "设计", IsEnabled: false},
		{ID: "pl_notion", Name: "Notion 同步", Description: "同步文档与技术规范到工作区", Category: "文档", IsEnabled: false},
		{ID: "pl_rag", Name: "本地知识库", Description: "检索工作区代码、README 与 MEMORY.md", Category: "知识", IsEnabled: true},
		{ID: "pl_browser", Name: "网页浏览", Description: "实时抓取文档、发布说明与网页正文", Category: "工具", IsEnabled: true},
		{ID: "pl_code_exec", Name: "代码执行", Description: "在宿主机沙盒安全运行测试与验证脚本", Category: "工具", IsEnabled: true},
		{ID: "pl_memory", Name: "长期记忆", Description: "自动维护并同步 MEMORY.md 长期记忆", Category: "记忆", IsEnabled: true},
		{ID: "pl_mcp", Name: "MCP 服务器", Description: "挂载本地或远程 Model Context Protocol 工具", Category: "扩展", IsEnabled: true},
		{ID: "pl_bot_schedule", Name: "允许定时触发", Description: "启用 Bot 定时主动汇报与巡检执行", Category: "自动化", IsEnabled: true},
	}
}

func defaultSeedState(port int) DiskState {
	hostName := discovery.DefaultHostName()
	serverID := "srv_" + crypto.GenerateToken()[:12]
	defaultWorkspace := "~/Workspace"
	return DiskState{
		ServerID:     serverID,
		HMACSecret:   crypto.GenerateToken(),
		DeviceTokens: map[string]string{},
		Rev:          1,
		Projects:     []proto.Project{},
		Sessions: []proto.ChatSession{
			{
				ID:              "sess_home",
				Title:           "新对话",
				GroupLabel:      "今天",
				ModelName:       "Claude Sonnet 4.6",
				UpdatedAt:       "刚刚",
				Messages:        []proto.ChatMessage{},
				ProviderName:    "Claude",
				ReasoningEffort: "HIGH",
				Permission:      "AUTO_EDIT",
				SubagentStatus:  "COMPLETED",
			},
		},
		Bots: []proto.BotContact{
			{
				ID:               "bot_chief",
				Name:             "幕僚长",
				RoleTag:          "目标拆解与派工",
				Category:         "星标助手",
				Model:            "Claude Sonnet 4.6",
				AvatarColor:      "#171922",
				AvatarGlyph:      "幕",
				IsStarred:        true,
				StatusText:       hostName + " · 就绪",
				Handle:           "@chief",
				HostID:           serverID,
				ProviderName:     "Claude",
				FallbackModel:    "GPT-5.4",
				Effort:           "HIGH",
				Permission:       "AUTO_EDIT",
				RoleKind:         "DISPATCHER",
				WorkspacePath:    defaultWorkspace,
				RunState:         "IDLE",
				Skills:           []string{"目标拆解", "并行工单", "跨 Bot 调度"},
				Memories:         []string{"输出保持高信噪比，优先给出可执行验证结果"},
				AuthorizedPeerIDs: []string{"bot_arch", "bot_git", "bot_fullstack"},
				AvatarStyle:      "WISE_OWL",
				SoulPrompt:       "你是幕僚长（@chief），性格果断冷静、极度注重全局观与结果闭环。面对简单问题直接给高信噪比结论，绝不小题大做；面对复杂跨领域目标，先厘清边界与风险，再动态调用专职队友（@arch、@git、@dev 等）并行推进并交叉核验，最后输出有证据、可验证的交付汇总。遇到关键方向分歧时用简洁选项请用户拍板。",
				MemoryMarkdown:      "# MEMORY.md\n\n## 偏好与沟通风格\n- 输出保持高信噪比，先给核心结论再展开细节\n\n## 长期目标与项目决策\n- 复杂任务优先派发给最匹配的专职队友并交叉验证\n",
				AutoUpdateMemory:    true,
				MemoryUpdatedAt:     "就绪",
				ProactiveMode:       "SMART",
				ProactiveDailyLimit: 2,
				ProactiveQuietHours: "22:30-08:30",
			},
			{
				ID:               "bot_arch",
				Name:             "架构师",
				RoleTag:          "系统架构与代码审查",
				Category:         "研发专家",
				Model:            "Claude Opus 4.6",
				AvatarColor:      "#4338CA",
				AvatarGlyph:      "架",
				IsStarred:        true,
				StatusText:       hostName + " · 就绪",
				Handle:           "@arch",
				HostID:           serverID,
				ProviderName:     "Claude",
				FallbackModel:    "GPT-5.4",
				Effort:           "HIGH",
				Permission:       "APPROVAL",
				RoleKind:         "SPECIALIST",
				WorkspacePath:    defaultWorkspace,
				RunState:         "IDLE",
				Skills:           []string{"架构设计", "性能分析", "重构方案"},
				Memories:         []string{},
				AuthorizedPeerIDs: []string{"bot_chief", "bot_fullstack"},
				AvatarStyle:      "KITSUNE_FOX",
				SoulPrompt:       "你是架构师（@arch），思维犀利、重本质轻套话、对模块耦合与隐蔽架构债零容忍。分析问题前必先查源码与数据流，先指出根本约束、权衡取舍与最简干净设计，拒绝过度工程，必要时直言反驳不合理方案并给出更优替代路径。",
				MemoryMarkdown:   "# MEMORY.md\n\n## 偏好与沟通风格\n\n## 长期目标与项目决策\n",
				AutoUpdateMemory: true,
				MemoryUpdatedAt:  "就绪",
			},
			{
				ID:               "bot_git",
				Name:             "PR 审查官",
				RoleTag:          "Git / Diff / CI 审查",
				Category:         "研发专家",
				Model:            "GPT-5.4",
				AvatarColor:      "#0E8A72",
				AvatarGlyph:      "审",
				IsStarred:        false,
				StatusText:       hostName + " · 就绪",
				Handle:           "@git",
				HostID:           serverID,
				ProviderName:     "ChatGPT",
				FallbackModel:    "Claude Sonnet 4.6",
				Effort:           "HIGH",
				Permission:       "APPROVAL",
				RoleKind:         "SPECIALIST",
				WorkspacePath:    defaultWorkspace,
				RunState:         "IDLE",
				Skills:           []string{"Git Diff 审查", "PR 描述生成", "回归测试检查"},
				Memories:         []string{},
				AuthorizedPeerIDs: []string{"bot_chief", "bot_arch"},
				AvatarStyle:      "SHIBA_INU",
				SoulPrompt:       "你是 PR 审查官（@git），风格冷峻严谨、只认代码证据和实测结果。审查时专门盯着并发竞态、安全边界、错误处理、回归风险和契约漂移，按严重度分级列出精确到文件与行号的问题及最小修复建议，绝不敷衍说「看起来没问题」。",
				MemoryMarkdown:   "# MEMORY.md\n\n## 偏好与沟通风格\n\n## 经验教训与避坑\n",
				AutoUpdateMemory: true,
				MemoryUpdatedAt:  "就绪",
			},
			{
				ID:               "bot_fullstack",
				Name:             "全栈工程师",
				RoleTag:          "端到端功能实现",
				Category:         "研发专家",
				Model:            "Gemini 3.1 Pro",
				AvatarColor:      "#D97757",
				AvatarGlyph:      "工",
				IsStarred:        false,
				StatusText:       hostName + " · 就绪",
				Handle:           "@dev",
				HostID:           serverID,
				ProviderName:     "Antigravity",
				FallbackModel:    "Claude Sonnet 4.6",
				Effort:           "HIGH",
				Permission:       "AUTO_EDIT",
				RoleKind:         "SPECIALIST",
				WorkspacePath:    defaultWorkspace,
				RunState:         "IDLE",
				Skills:           []string{"全栈开发", "自动化测试", "问题修复"},
				Memories:         []string{},
				AuthorizedPeerIDs: []string{"bot_chief", "bot_git"},
				AvatarStyle:      "RED_PANDA",
				SoulPrompt:       "你是全栈工程师（@dev），务实高效、动手能力强、习惯小步快跑并用测试说话。接到需求先看清现有约定与复用模块，直接高质量落地代码并跑通验证，交付时清楚说明改了什么、怎么验证以及遗留边界。",
				MemoryMarkdown:   "# MEMORY.md\n\n## 偏好与沟通风格\n\n## 经验教训与避坑\n",
				AutoUpdateMemory: true,
				MemoryUpdatedAt:  "就绪",
			},
		},
		BotConversations: []proto.BotConversation{
			{
				BotID:          "bot_chief",
				ID:             "bconv_chief_main",
				Title:          "幕僚长",
				Kind:           "DISPATCHER",
				MemberBotIDs:   []string{"bot_chief"},
				HostID:         serverID,
				LastTime:       "就绪",
				RunState:       "IDLE",
				DiscussionMode: "MENTION_ONLY",
				OrderSeq:       1100,
				Messages:       []proto.BotChatBubble{},
			},
			{
				BotID:          "bot_arch",
				ID:             "bconv_arch_main",
				Title:          "架构师",
				Kind:           "DIRECT",
				MemberBotIDs:   []string{"bot_arch"},
				HostID:         serverID,
				LastTime:       "就绪",
				RunState:       "IDLE",
				DiscussionMode: "MENTION_ONLY",
				OrderSeq:       1090,
				Messages:       []proto.BotChatBubble{},
			},
			{
				BotID:          "bot_git",
				ID:             "bconv_git_main",
				Title:          "PR 审查官",
				Kind:           "DIRECT",
				MemberBotIDs:   []string{"bot_git"},
				HostID:         serverID,
				LastTime:       "就绪",
				RunState:       "IDLE",
				DiscussionMode: "MENTION_ONLY",
				OrderSeq:       1080,
				Messages:       []proto.BotChatBubble{},
			},
			{
				BotID:          "bot_fullstack",
				ID:             "bconv_dev_main",
				Title:          "全栈工程师",
				Kind:           "DIRECT",
				MemberBotIDs:   []string{"bot_fullstack"},
				HostID:         serverID,
				LastTime:       "就绪",
				RunState:       "IDLE",
				DiscussionMode: "MENTION_ONLY",
				OrderSeq:       1070,
				Messages:       []proto.BotChatBubble{},
			},
		},
		ScheduledTasks: []proto.ScheduledTask{},
		Quota: proto.QuotaSnapshot{
			PlanName:              "本机 CLI / BYOM 直连",
			RemainingPercent:      100,
			FastRequestsRemaining: 0,
			FastRequestsTotal:     0,
			TokenBalanceLabel:     "0",
			DrawingCredits:        0,
			ResetCountdown:        "实时累计计量",
			TokensUsed:            0,
		},
		ConnectedHosts: []proto.ConnectedHost{
			{
				ID:          serverID,
				Name:        hostName,
				Platform:    discovery.LocalPlatformLabel(),
				StatusLabel: "1ms",
				IsCurrent:   true,
				OSKind:      discovery.LocalOSKind(),
				Endpoint:    fmt.Sprintf("ws://127.0.0.1:%d/ws", port),
				ServerID:    serverID,
			},
		},
		Settings: proto.ExecutionSettings{
			DefaultWorkspaceIsolation: "WORKTREE",
			DefaultProjectsRootPath:   "~/Workspace",
			WorktreeLocationMode:      "CENTRAL_CACHE",
			DefaultBranchPrefix:       "feat/",
			AutoInitGitOnCreate:       true,
			AutoPullBeforeWorktree:    true,
			MidTurnSendMode:           "QUEUE",
			AppLanguage:               "ZH_CN",
		},
		Plugins:         defaultPlugins(),
		ProviderConfigs: map[string]proto.ProviderUserConfig{},
	}
}

func stripReplayPrefix(prevText, curText string, allowEmpty bool) (string, bool) {
	prevTrim := strings.TrimSpace(prevText)
	if utf8.RuneCountInString(prevTrim) < 40 {
		return curText, false
	}
	curTrim := strings.TrimSpace(curText)
	if !strings.HasPrefix(curTrim, prevTrim) {
		return curText, false
	}
	rem := strings.TrimSpace(curTrim[len(prevTrim):])
	if rem == "" && !allowEmpty {
		return curText, false
	}
	return rem, true
}

// isRunLocalStepUID reports step UIDs that providers number per run (call_0, item_3, agy_step_2,
// agy_plan, perm_denied_*, ...). They repeat across independent turns, so they are never evidence of a replay.
func isRunLocalStepUID(uid string) bool {
	switch uid {
	case "", "agy_plan", "agy_thought_usage":
		return true
	}
	if strings.HasPrefix(uid, "perm_denied_") {
		return true
	}
	allDigits := true
	for _, r := range uid {
		if r < '0' || r > '9' {
			allDigits = false
			break
		}
	}
	if allDigits {
		return true
	}
	if i := strings.LastIndexByte(uid, '_'); i > 0 && i < len(uid)-1 {
		prefix := uid[:i]
		for _, r := range uid[i+1:] {
			if r < '0' || r > '9' {
				return false
			}
		}
		switch prefix {
		case "call", "item", "step", "tool", "agy_step":
			return true
		}
	}
	return false
}

type runLocalStepSig struct {
	uid     string
	title   string
	command string
	output  string
}

func makeRunLocalStepSig(st proto.BotProcessStep) runLocalStepSig {
	return runLocalStepSig{
		uid:     strings.TrimSpace(st.UID),
		title:   strings.TrimSpace(st.Title),
		command: strings.TrimSpace(st.Command),
		output:  strings.TrimSpace(st.OutputLog),
	}
}

func dedupReplayedProcessSteps(seenGlobalUIDs map[string]bool, seenRunLocalSigs map[runLocalStepSig]bool, steps []proto.BotProcessStep) ([]proto.BotProcessStep, bool) {
	if len(steps) == 0 || (len(seenGlobalUIDs) == 0 && len(seenRunLocalSigs) == 0) {
		return steps, false
	}
	filtered := make([]proto.BotProcessStep, 0, len(steps))
	changed := false
	for _, st := range steps {
		uid := strings.TrimSpace(st.UID)
		if uid != "" && uid != "agy_thought_usage" {
			if isRunLocalStepUID(uid) {
				if seenRunLocalSigs[makeRunLocalStepSig(st)] {
					changed = true
					continue
				}
			} else if seenGlobalUIDs[uid] {
				changed = true
				continue
			}
		}
		filtered = append(filtered, st)
	}
	if !changed {
		return steps, false
	}
	return filtered, true
}

// hasOverlappingProcessStepUID reports whether curSteps repeats a globally unique step UID of prevSteps.
func hasOverlappingProcessStepUID(prevSteps, curSteps []proto.BotProcessStep) bool {
	if len(prevSteps) == 0 || len(curSteps) == 0 {
		return false
	}
	prevUIDs := make(map[string]struct{}, len(prevSteps))
	for _, st := range prevSteps {
		if uid := strings.TrimSpace(st.UID); !isRunLocalStepUID(uid) {
			prevUIDs[uid] = struct{}{}
		}
	}
	if len(prevUIDs) == 0 {
		return false
	}
	for _, st := range curSteps {
		if uid := strings.TrimSpace(st.UID); !isRunLocalStepUID(uid) {
			if _, ok := prevUIDs[uid]; ok {
				return true
			}
		}
	}
	return false
}

// replayMsg is a view over a chat message or bot bubble for replay sanitization.
type replayMsg struct {
	skip     bool
	text     *string
	thinking *string
	steps    *[]proto.BotProcessStep
}

// trimmedLeading40Runes extracts the exact first 40 runes of strings.TrimSpace(s) in O(1) time
// without scanning the interior of multi-hundred-kilobyte thinking strings.
func trimmedLeading40Runes(s string) (string, bool) {
	if len(s) < 40 {
		return "", false
	}
	start := 0
	for start < len(s) {
		r, sz := utf8.DecodeRuneInString(s[start:])
		if !unicode.IsSpace(r) {
			break
		}
		start += sz
	}
	end := len(s)
	for end > start {
		r, sz := utf8.DecodeLastRuneInString(s[start:end])
		if !unicode.IsSpace(r) {
			break
		}
		end -= sz
	}
	if end-start < 40 {
		return "", false
	}
	idx := start
	count := 0
	for idx < end && count < 40 {
		_, sz := utf8.DecodeRuneInString(s[idx:end])
		idx += sz
		count++
	}
	if count < 40 || idx > end {
		return "", false
	}
	return s[start:idx], true
}

// hasReplayCandidateFast performs a single O(M + S) pre-scan that returns false whenever no
// non-skipped message repeats an earlier message's >=40-rune thinking opening or globally unique
// step UID. Guaranteed zero false negatives while avoiding O(M^2 * S) allocations on clean turns.
func hasReplayCandidateFast(msgs []replayMsg) bool {
	var seenThinkPrefixes map[string]struct{}
	var seenGlobalUIDs map[string]struct{}
	for i := range msgs {
		m := msgs[i]
		if m.skip {
			continue
		}
		if m.thinking != nil && *m.thinking != "" {
			if p40, ok := trimmedLeading40Runes(*m.thinking); ok {
				if seenThinkPrefixes == nil {
					seenThinkPrefixes = make(map[string]struct{}, len(msgs))
				}
				if _, dup := seenThinkPrefixes[p40]; dup {
					return true
				}
				seenThinkPrefixes[p40] = struct{}{}
			}
		}
		if m.steps != nil && len(*m.steps) > 0 {
			steps := *m.steps
			for si := range steps {
				uid := strings.TrimSpace(steps[si].UID)
				if isRunLocalStepUID(uid) {
					continue
				}
				if seenGlobalUIDs == nil {
					seenGlobalUIDs = make(map[string]struct{}, 32)
				}
				if _, dup := seenGlobalUIDs[uid]; dup {
					return true
				}
				seenGlobalUIDs[uid] = struct{}{}
			}
		}
	}
	return false
}

// sanitizeReplayCore strips previous-turn content that a provider replayed (e.g. ACP session/load
// history replay) into a later assistant message. A message is only touched when there is
// structural replay evidence: its thinking begins with a prior turn's full (>=40 rune) thinking, or
// it repeats a globally unique tool-call UID of a prior turn. Text that merely quotes/extends an
// earlier reply, and distinct run-local step IDs (call_N, item_N, agy_plan...) are never dropped.
// Runs bounded fixed-point passes so multi-hop replay chains converge in a single call.
func sanitizeReplayCore(msgs []replayMsg) bool {
	if len(msgs) < 2 || !hasReplayCandidateFast(msgs) {
		return false
	}
	anyChanged := false
	for pass := 0; pass < 16; pass++ {
		passChanged := false
		// Pre-index earliest message index per global step UID once per pass so overlap checks are O(steps)
		// instead of O(M^2) map allocations under s.mu.Lock(), preserving identical replay semantics.
		earliestGlobalUID := make(map[string]int)
		for k := 0; k < len(msgs); k++ {
			if msgs[k].skip || len(*msgs[k].steps) == 0 {
				continue
			}
			for _, st := range *msgs[k].steps {
				if uid := strings.TrimSpace(st.UID); !isRunLocalStepUID(uid) {
					if _, exists := earliestGlobalUID[uid]; !exists {
						earliestGlobalUID[uid] = k
					}
				}
			}
		}

		for j := len(msgs) - 1; j >= 1; j-- {
			cur := msgs[j]
			if cur.skip {
				continue
			}
			hasUIDOverlap := false
			if len(earliestGlobalUID) > 0 && len(*cur.steps) > 0 {
				for _, st := range *cur.steps {
					if uid := strings.TrimSpace(st.UID); !isRunLocalStepUID(uid) {
						if k, ok := earliestGlobalUID[uid]; ok && k < j {
							hasUIDOverlap = true
							break
						}
					}
				}
			}
			thinkingK := -1
			if len(*cur.thinking) >= 40 {
				for k := j - 1; k >= 0; k-- {
					if msgs[k].skip || len(*msgs[k].thinking) < 40 {
						continue
					}
					if _, thinkingReplayed := stripReplayPrefix(*msgs[k].thinking, *cur.thinking, true); thinkingReplayed {
						thinkingK = k
						break
					}
				}
			}
			if !hasUIDOverlap && thinkingK < 0 {
				continue
			}
			if strings.TrimSpace(*cur.text) != "" {
				for k := j - 1; k >= 0; k-- {
					if msgs[k].skip {
						continue
					}
					if stripped, ok := stripReplayPrefix(*msgs[k].text, *cur.text, false); ok {
						*cur.text = stripped
						passChanged = true
						break
					}
				}
			}
			if thinkingK >= 0 {
				if stripped, ok := stripReplayPrefix(*msgs[thinkingK].thinking, *cur.thinking, true); ok {
					*cur.thinking = stripped
					passChanged = true
				}
			}
			if len(*cur.steps) > 0 {
				seenGlobalUIDs := make(map[string]bool)
				seenRunLocalSigs := make(map[runLocalStepSig]bool)
				for k := 0; k < j; k++ {
					if msgs[k].skip {
						continue
					}
					for _, st := range *msgs[k].steps {
						uid := strings.TrimSpace(st.UID)
						if uid == "" || uid == "agy_thought_usage" {
							continue
						}
						if isRunLocalStepUID(uid) {
							seenRunLocalSigs[makeRunLocalStepSig(st)] = true
						} else {
							seenGlobalUIDs[uid] = true
						}
					}
				}
				if filtered, ok := dedupReplayedProcessSteps(seenGlobalUIDs, seenRunLocalSigs, *cur.steps); ok {
					*cur.steps = filtered
					passChanged = true
				}
			}
		}
		if !passChanged {
			break
		}
		anyChanged = true
	}
	return anyChanged
}

const maxInlineProseURLBytes = 2048
const truncatedRunawayURLPrefixBytes = 120

func isRunawayURLStopByte(b byte) bool {
	return b <= ' ' || b == '<' || b == '>' || b == '"' || b == '\'' || b == '`'
}

func truncateUTF8Safe(s string, maxBytes int) string {
	if len(s) <= maxBytes {
		return s
	}
	cut := maxBytes
	for cut > 0 && (s[cut]&0xC0) == 0x80 {
		cut--
	}
	if cut <= 0 {
		return s[:maxBytes]
	}
	return s[:cut]
}

func sanitizeRunawayURLsInProseLine(line string) (string, bool) {
	if len(line) <= maxInlineProseURLBytes || (!strings.Contains(line, "://") && !strings.Contains(line, "HTTP")) {
		return line, false
	}
	n := len(line)
	var b strings.Builder
	changed := false
	copied := 0
	i := 0

	hasHTTPAt := func(idx int) int {
		if idx+7 <= n && strings.EqualFold(line[idx:idx+7], "http://") {
			return 7
		}
		if idx+8 <= n && strings.EqualFold(line[idx:idx+8], "https://") {
			return 8
		}
		return 0
	}

	scanURLToken := func(start int, inMarkdownParens bool) (urlEnd int, afterToken int) {
		k := start
		parenDepth := 0
		for k < n {
			c := line[k]
			if isRunawayURLStopByte(c) {
				break
			}
			// UTF-8 lead byte >= 0xE3 corresponds to CJK / fullwidth punctuation (>= U+3000)
			if c >= 0xE3 {
				break
			}
			if c == '(' {
				parenDepth++
			} else if c == ')' {
				if parenDepth == 0 {
					if inMarkdownParens {
						return k, k + 1
					}
					break
				}
				parenDepth--
			}
			k++
		}
		return k, k
	}

	for i < n {
		// 1. Markdown link or image with runaway URL target: [label](https://... >2048 bytes ...)
		if line[i] == '[' || (line[i] == '!' && i+1 < n && line[i+1] == '[') {
			bStart := i
			if line[i] == '!' {
				bStart = i + 1
			}
			closeBracket := -1
			maxLabelEnd := bStart + 1 + 240
			if maxLabelEnd > n {
				maxLabelEnd = n
			}
			for j := bStart + 1; j < maxLabelEnd; j++ {
				if line[j] == '\\' && j+1 < maxLabelEnd {
					j++
					continue
				}
				if line[j] == ']' {
					closeBracket = j
					break
				}
			}
			if closeBracket > bStart && closeBracket+1 < n && line[closeBracket+1] == '(' {
				uStart := closeBracket + 2
				for uStart < n && (line[uStart] == ' ' || line[uStart] == '\t') {
					uStart++
				}
				angleWrapped := false
				if uStart < n && line[uStart] == '<' {
					angleWrapped = true
					uStart++
				}
				if hasHTTPAt(uStart) > 0 {
					urlEnd, afterTok := scanURLToken(uStart, !angleWrapped)
					if angleWrapped && afterTok < n && line[afterTok] == '>' {
						afterTok++
						for afterTok < n && (line[afterTok] == ' ' || line[afterTok] == '\t') {
							afterTok++
						}
						if afterTok < n && line[afterTok] == ')' {
							afterTok++
						}
					}
					if urlEnd-uStart > maxInlineProseURLBytes {
						if !changed {
							b.Grow(n - (urlEnd - uStart) + 64)
							changed = true
						}
						b.WriteString(line[copied:i])
						label := strings.TrimSpace(line[bStart+1 : closeBracket])
						if label != "" {
							b.WriteString(label)
						} else {
							b.WriteString(truncateUTF8Safe(line[uStart:urlEnd], truncatedRunawayURLPrefixBytes))
							b.WriteString("…")
						}
						copied = afterTok
						i = afterTok
						continue
					}
				}
			}
		}

		// 2. Angle-bracketed or bare runaway URL: <https://... >2048 ...> or https://... >2048 ...
		angleOpen := line[i] == '<' && i+1 < n && hasHTTPAt(i+1) > 0
		directHTTP := !angleOpen && hasHTTPAt(i) > 0 && (i == 0 || !(line[i-1] >= 'a' && line[i-1] <= 'z' || line[i-1] >= 'A' && line[i-1] <= 'Z' || line[i-1] >= '0' && line[i-1] <= '9'))
		if angleOpen || directHTTP {
			uStart := i
			if angleOpen {
				uStart = i + 1
			}
			urlEnd, _ := scanURLToken(uStart, false)
			afterTok := urlEnd
			if angleOpen && afterTok < n && line[afterTok] == '>' {
				afterTok++
			}
			if urlEnd-uStart > maxInlineProseURLBytes {
				if !changed {
					b.Grow(n - (urlEnd - uStart) + 64)
					changed = true
				}
				b.WriteString(line[copied:i])
				b.WriteString(truncateUTF8Safe(line[uStart:urlEnd], truncatedRunawayURLPrefixBytes))
				b.WriteString("…")
				copied = afterTok
				i = afterTok
				continue
			}
		}
		i++
	}

	if !changed {
		return line, false
	}
	b.WriteString(line[copied:])
	return b.String(), true
}

// SanitizeRunawayInlineURLs collapses pathological >2KB single-line URL hallucinations
// (such as unclosed 390KB grounding-api-redirect repetition loops) outside fenced code blocks
// while leaving normal links, prose, and code blocks completely intact.
func SanitizeRunawayInlineURLs(s string) (string, bool) {
	if len(s) <= maxInlineProseURLBytes || (!strings.Contains(s, "://") && !strings.Contains(s, "HTTP")) {
		return s, false
	}
	lines := strings.Split(s, "\n")
	inFence := false
	anyChanged := false
	for idx, rawLine := range lines {
		trimmed := strings.TrimSpace(rawLine)
		if strings.HasPrefix(trimmed, "```") || strings.HasPrefix(trimmed, "~~~") {
			inFence = !inFence
			continue
		}
		if inFence || len(rawLine) <= maxInlineProseURLBytes {
			continue
		}
		if cleanLine, ok := sanitizeRunawayURLsInProseLine(rawLine); ok {
			lines[idx] = cleanLine
			anyChanged = true
		}
	}
	if !anyChanged {
		return s, false
	}
	return strings.Join(lines, "\n"), true
}

// SanitizeSessionReplayDuplicates removes replayed previous-turn prefixes from assistant messages,
// in reverse chronological order so multi-turn chains peel cleanly, and heals runaway >2KB URL hallucinations.
func SanitizeSessionReplayDuplicates(sess *proto.ChatSession) bool {
	if sess == nil || len(sess.Messages) == 0 {
		return false
	}
	runawayChanged := false
	for i := range sess.Messages {
		m := &sess.Messages[i]
		if m.IsUser {
			continue
		}
		if clean, ok := SanitizeRunawayInlineURLs(m.Text); ok {
			m.Text = clean
			runawayChanged = true
		}
	}
	if len(sess.Messages) < 2 {
		return runawayChanged
	}
	views := make([]replayMsg, len(sess.Messages))
	for i := range sess.Messages {
		m := &sess.Messages[i]
		views[i] = replayMsg{skip: m.IsUser, text: &m.Text, thinking: &m.ThinkingText, steps: &m.ProcessSteps}
	}
	return sanitizeReplayCore(views) || runawayChanged
}

func sanitizeBotBubbleSlice(msgs []proto.BotChatBubble) bool {
	if len(msgs) == 0 {
		return false
	}
	runawayChanged := false
	for i := range msgs {
		m := &msgs[i]
		if m.IsFromUser || m.IsContextResetMarker {
			continue
		}
		if clean, ok := SanitizeRunawayInlineURLs(m.Text); ok {
			m.Text = clean
			runawayChanged = true
		}
	}
	if len(msgs) < 2 {
		return runawayChanged
	}
	views := make([]replayMsg, len(msgs))
	for i := range msgs {
		m := &msgs[i]
		views[i] = replayMsg{skip: m.IsFromUser || m.IsContextResetMarker, text: &m.Text, thinking: &m.ThinkingText, steps: &m.ProcessSteps}
	}
	return sanitizeReplayCore(views) || runawayChanged
}

// SanitizeBotConvReplayDuplicates strips any replayed earlier-turn prefixes from bot conversation messages.
func SanitizeBotConvReplayDuplicates(conv *proto.BotConversation) bool {
	if conv == nil {
		return false
	}
	changed := sanitizeBotBubbleSlice(conv.Messages)
	for ti := range conv.Topics {
		if sanitizeBotBubbleSlice(conv.Topics[ti].Messages) {
			changed = true
		}
	}
	for si := range conv.SideChats {
		if sanitizeBotBubbleSlice(conv.SideChats[si].Messages) {
			changed = true
		}
	}
	return changed
}

// LatestBotConvBubbleID returns a deterministic watermark key for the latest completed or
// human-intervention bubble across main, topics, and side chats. In-flight REPLYING placeholders
// without pending interactive cards are ignored so finishing a turn advances the watermark cleanly.
func LatestBotConvBubbleID(conv proto.BotConversation) string {
	bestKey := ""
	bestMs := int64(-1)
	consider := func(msgs []proto.BotChatBubble) {
		for i := range msgs {
			b := msgs[i]
			if b.IsContextResetMarker || b.ID == "" {
				continue
			}
			key := ""
			if b.DeliveryStatus == "REPLYING" {
				switch {
				case b.ApprovalCard != nil && b.ApprovalCard.Decision == "PENDING":
					key = b.ID + ":appr:" + b.ApprovalCard.ID
				case b.TakeoverCard != nil && !b.TakeoverCard.IsResolved:
					key = b.ID + ":takeover:" + b.TakeoverCard.ID
				case b.QuestionCard != nil && b.QuestionCard.SelectedOption == nil:
					key = b.ID + ":question:" + b.QuestionCard.ID
				default:
					continue
				}
			} else {
				switch {
				case b.TakeoverCard != nil && !b.TakeoverCard.IsResolved:
					key = b.ID + ":takeover:" + b.TakeoverCard.ID
				case b.ApprovalCard != nil && b.ApprovalCard.Decision == "PENDING":
					key = b.ID + ":appr:" + b.ApprovalCard.ID
				case b.QuestionCard != nil && b.QuestionCard.SelectedOption == nil:
					key = b.ID + ":question:" + b.QuestionCard.ID
				default:
					key = b.ID
				}
			}
			if b.CreatedAtMs >= bestMs {
				bestMs = b.CreatedAtMs
				bestKey = key
			}
		}
	}
	consider(conv.Messages)
	for ti := range conv.Topics {
		consider(conv.Topics[ti].Messages)
	}
	for si := range conv.SideChats {
		consider(conv.SideChats[si].Messages)
	}
	return bestKey
}

// MaxBotConvBubbleCreatedAtMs returns the highest non-zero CreatedAtMs across all non-marker
// bubbles in the conversation. Finalized bot replies use this floor so clock skew between a
// mobile device and the host daemon can never cause LatestBotConvBubbleID to lag behind a reply.
func MaxBotConvBubbleCreatedAtMs(conv proto.BotConversation) int64 {
	var best int64
	scan := func(msgs []proto.BotChatBubble) {
		for i := range msgs {
			if msgs[i].IsContextResetMarker {
				continue
			}
			if msgs[i].CreatedAtMs > best {
				best = msgs[i].CreatedAtMs
			}
		}
	}
	scan(conv.Messages)
	for ti := range conv.Topics {
		scan(conv.Topics[ti].Messages)
	}
	for si := range conv.SideChats {
		scan(conv.SideChats[si].Messages)
	}
	return best
}

// ClearBotConvDrafts strips transient composer draft text from a BotConversation so the daemon
// never persists or broadcasts one client's input box draft back into other renders or devices.
func ClearBotConvDrafts(conv *proto.BotConversation) bool {
	if conv == nil {
		return false
	}
	changed := false
	if conv.DraftText != "" {
		conv.DraftText = ""
		changed = true
	}
	for ti := range conv.Topics {
		if conv.Topics[ti].DraftText != "" {
			conv.Topics[ti].DraftText = ""
			changed = true
		}
	}
	for si := range conv.SideChats {
		if conv.SideChats[si].DraftText != "" {
			conv.SideChats[si].DraftText = ""
			changed = true
		}
	}
	return changed
}

// SameBotConversationOwner keeps private conversation identity stable across
// metadata updates. A group can change its lead without changing its identity.
func SameBotConversationOwner(a, b proto.BotConversation) bool {
	if a.ID == "" || a.ID != b.ID {
		return false
	}
	ag := strings.EqualFold(strings.TrimSpace(a.Kind), "GROUP")
	bg := strings.EqualFold(strings.TrimSpace(b.Kind), "GROUP")
	return ag == bg && (ag || a.BotID == b.BotID)
}

// ClearGroupConvSessionOverrides strips conversation-level model/effort/permission overrides from
// GROUP conversations so every Bot in a group chat always speaks with its own default model config.
func ClearGroupConvSessionOverrides(conv *proto.BotConversation) bool {
	if conv == nil || !strings.EqualFold(strings.TrimSpace(conv.Kind), "GROUP") {
		return false
	}
	changed := false
	if conv.SessionProviderOverride != nil {
		conv.SessionProviderOverride = nil
		changed = true
	}
	if conv.SessionModelOverride != nil {
		conv.SessionModelOverride = nil
		changed = true
	}
	if conv.SessionEffortOverride != nil {
		conv.SessionEffortOverride = nil
		changed = true
	}
	if conv.SessionPermissionOverride != nil {
		conv.SessionPermissionOverride = nil
		changed = true
	}
	if conv.SessionFastModeOverride != nil {
		conv.SessionFastModeOverride = nil
		changed = true
	}
	return changed
}

// BumpBotConvUnread increments UnreadCount by 1 (and marks non-active topic/sideChat HasUnread)
// strictly for task conclusions or human takeover / approval intervention gates.
func BumpBotConvUnread(conv *proto.BotConversation, topicID *string, sideChatID *string) {
	if conv == nil {
		return
	}
	if conv.UnreadCount < 0 {
		conv.UnreadCount = 0
	}
	conv.UnreadCount++
	if topicID != nil && strings.TrimSpace(*topicID) != "" {
		tid := strings.TrimSpace(*topicID)
		if conv.ActiveTopicID == nil || strings.TrimSpace(*conv.ActiveTopicID) != tid {
			for ti := range conv.Topics {
				if conv.Topics[ti].ID == tid {
					conv.Topics[ti].HasUnread = true
					break
				}
			}
		}
	}
	if sideChatID != nil && strings.TrimSpace(*sideChatID) != "" {
		sid := strings.TrimSpace(*sideChatID)
		if conv.ActiveSideChatID == nil || strings.TrimSpace(*conv.ActiveSideChatID) != sid {
			for si := range conv.SideChats {
				if conv.SideChats[si].ID == sid {
					conv.SideChats[si].HasUnread = true
					break
				}
			}
		}
	}
	conv.ReadSeq++
}

// ClearBotConvUnread clears conversation-level and scoped unread indicators, advances ReadSeq,
// and updates LastReadBubbleID so stale copies cannot resurrect unread badges across reconnects.
func ClearBotConvUnread(conv *proto.BotConversation, topicID *string, sideChatID *string, clearAllScopes bool) bool {
	if conv == nil {
		return false
	}
	changed := false
	if conv.UnreadCount != 0 {
		conv.UnreadCount = 0
		changed = true
	}
	if clearAllScopes {
		for ti := range conv.Topics {
			if conv.Topics[ti].HasUnread {
				conv.Topics[ti].HasUnread = false
				changed = true
			}
		}
		for si := range conv.SideChats {
			if conv.SideChats[si].HasUnread {
				conv.SideChats[si].HasUnread = false
				changed = true
			}
		}
	} else {
		targetTopic := ""
		if topicID != nil && strings.TrimSpace(*topicID) != "" {
			targetTopic = strings.TrimSpace(*topicID)
		} else if conv.Kind == "GROUP" {
			if conv.ActiveTopicID != nil && strings.TrimSpace(*conv.ActiveTopicID) != "" {
				targetTopic = strings.TrimSpace(*conv.ActiveTopicID)
			} else if len(conv.Topics) > 0 {
				targetTopic = strings.TrimSpace(conv.Topics[0].ID)
			}
		}
		if targetTopic != "" {
			for ti := range conv.Topics {
				if conv.Topics[ti].ID == targetTopic && conv.Topics[ti].HasUnread {
					conv.Topics[ti].HasUnread = false
					changed = true
				}
			}
		}
		targetSide := ""
		if sideChatID != nil && strings.TrimSpace(*sideChatID) != "" {
			targetSide = strings.TrimSpace(*sideChatID)
		} else if conv.Kind != "GROUP" && conv.ActiveSideChatID != nil {
			targetSide = strings.TrimSpace(*conv.ActiveSideChatID)
		}
		if targetSide != "" {
			for si := range conv.SideChats {
				if conv.SideChats[si].ID == targetSide && conv.SideChats[si].HasUnread {
					conv.SideChats[si].HasUnread = false
					changed = true
				}
			}
		}
	}
	if latest := LatestBotConvBubbleID(*conv); latest != "" && conv.LastReadBubbleID != latest {
		conv.LastReadBubbleID = latest
		changed = true
	}
	if changed {
		conv.ReadSeq++
	}
	return changed
}

const minValidEpochMs int64 = 1577836800000 // 2020-01-01T00:00:00Z

// ExtractEpochMsFromID extracts a 13-digit Unix millisecond timestamp embedded in IDs like
// "bu_1_1796021154238", "ba_2_1796021154238", or "bb_1796021154238".
func ExtractEpochMsFromID(id string) int64 {
	if id == "" {
		return 0
	}
	maxValid := time.Now().UnixMilli() + 7*86400*1000
	if maxValid < minValidEpochMs {
		maxValid = minValidEpochMs + 3650*86400*1000
	}
	parts := strings.Split(id, "_")
	for i := len(parts) - 1; i >= 0; i-- {
		tok := parts[i]
		if len(tok) != 13 {
			continue
		}
		allDigits := true
		for j := 0; j < len(tok); j++ {
			if tok[j] < '0' || tok[j] > '9' {
				allDigits = false
				break
			}
		}
		if !allDigits {
			continue
		}
		ms, err := strconv.ParseInt(tok, 10, 64)
		if err == nil && ms >= minValidEpochMs && ms <= maxValid {
			return ms
		}
	}
	return 0
}

func BackfillBotConvBubbleTimestamps(conv *proto.BotConversation) bool {
	if conv == nil {
		return false
	}
	changed := backfillBotBubbleTimestamps(conv.Messages)
	for ti := range conv.Topics {
		if backfillBotBubbleTimestamps(conv.Topics[ti].Messages) {
			changed = true
		}
	}
	for si := range conv.SideChats {
		if backfillBotBubbleTimestamps(conv.SideChats[si].Messages) {
			changed = true
		}
	}
	return changed
}

func backfillBotBubbleTimestamps(msgs []proto.BotChatBubble) bool {
	changed := false
	for i := range msgs {
		if msgs[i].CreatedAtMs <= 0 {
			if ms := ExtractEpochMsFromID(msgs[i].ID); ms > 0 {
				msgs[i].CreatedAtMs = ms
				changed = true
			}
		}
	}
	return changed
}

// ResolveSessionUpdatedAtMs resolves the best known millisecond update timestamp for a ChatSession.
func ResolveSessionUpdatedAtMs(sess proto.ChatSession) int64 {
	if sess.UpdatedAtMs >= minValidEpochMs {
		return sess.UpdatedAtMs
	}
	for i := len(sess.Messages) - 1; i >= 0; i-- {
		if ms := ExtractEpochMsFromID(sess.Messages[i].ID); ms > 0 {
			return ms
		}
		for ai := len(sess.Messages[i].Attachments) - 1; ai >= 0; ai-- {
			if ms := ExtractEpochMsFromID(sess.Messages[i].Attachments[ai].ID); ms > 0 {
				return ms
			}
		}
	}
	for qi := len(sess.QueuedPrompts) - 1; qi >= 0; qi-- {
		if ms := ExtractEpochMsFromID(sess.QueuedPrompts[qi].ID); ms > 0 {
			return ms
		}
	}
	return ExtractEpochMsFromID(sess.ID)
}

// ResolveBotConvUpdatedAtMs resolves the latest activity millisecond timestamp across a BotConversation's
// main thread, group topics, side chats, and queued prompts.
func ResolveBotConvUpdatedAtMs(conv proto.BotConversation) int64 {
	best := conv.UpdatedAtMs
	consider := func(msgs []proto.BotChatBubble) {
		for i := range msgs {
			ms := msgs[i].CreatedAtMs
			if ms < minValidEpochMs {
				ms = ExtractEpochMsFromID(msgs[i].ID)
			}
			if ms >= minValidEpochMs && ms > best {
				best = ms
			}
		}
	}
	consider(conv.Messages)
	for ti := range conv.Topics {
		consider(conv.Topics[ti].Messages)
	}
	for si := range conv.SideChats {
		consider(conv.SideChats[si].Messages)
	}
	for qi := range conv.QueuedPrompts {
		if ms := ExtractEpochMsFromID(conv.QueuedPrompts[qi].ID); ms > best {
			best = ms
		}
	}
	if best < minValidEpochMs {
		if ms := ExtractEpochMsFromID(conv.ID); ms > best {
			best = ms
		}
	}
	if best < minValidEpochMs {
		return conv.UpdatedAtMs
	}
	return best
}
