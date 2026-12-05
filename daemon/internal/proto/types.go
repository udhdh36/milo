package proto

import "encoding/json"

// Wire constants for RPC methods and server push events.
const (
	EventSyncSnapshot = "sync.snapshot"
	EventSyncDelta    = "sync.delta"
	EventSyncBatch    = "sync.delta_batch"
	EventNotify       = "notify"
	EventPong         = "pong"
	EventRpcResult    = "rpc.result"
	EventBrowserFrame = "browser.frame"
	EventTurnPhase    = "turn.phase"
)

type PairedDevice struct {
	DeviceID          string `json:"deviceId"`
	DeviceName        string `json:"deviceName"`
	Platform          string `json:"platform,omitempty"`
	OSKind            string `json:"osKind,omitempty"`
	ClientPubKey      string `json:"clientPubKey,omitempty"`
	SafetyFingerprint string `json:"safetyFingerprint,omitempty"`
	Transport         string `json:"transport,omitempty"`
	RemoteAddr        string `json:"remoteAddr,omitempty"`
	Status            string `json:"status"` // APPROVED | PENDING | REVOKED
	ApprovalCode      string `json:"approvalCode,omitempty"`
	PairedAtMs        int64  `json:"pairedAtMs"`
	LastSeenAtMs      int64  `json:"lastSeenAtMs"`
}

type HostInfo struct {
	ServerID              string         `json:"serverId"`
	Name                  string         `json:"name"`
	Platform              string         `json:"platform"`
	OSKind                string         `json:"osKind"`
	ListenAddr            string         `json:"listenAddr"`
	Port                  int            `json:"port"`
	Endpoints             []string       `json:"endpoints"`
	RelayURL              string         `json:"relayUrl,omitempty"`
	RelayPublicKey        string         `json:"relayPublicKey,omitempty"`
	HostPublicKey         string         `json:"hostPublicKey,omitempty"`
	PairingOfferURI       string         `json:"pairingOfferUri,omitempty"`
	TailscaleEndpoints    []string       `json:"tailscaleEndpoints,omitempty"`
	TunnelURL             string         `json:"tunnelUrl,omitempty"`
	TunnelStatus          string         `json:"tunnelStatus,omitempty"`
	RequireDeviceApproval bool           `json:"requireDeviceApproval,omitempty"`
	PairedDevices         []PairedDevice `json:"pairedDevices,omitempty"`
	Version               string         `json:"version"`
}

type ConnectedHost struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Platform    string `json:"platform"`
	StatusLabel string `json:"statusLabel"`
	IsCurrent   bool   `json:"isCurrent"`
	OSKind      string `json:"osKind"`
	Endpoint    string `json:"endpoint,omitempty"`
	ServerID    string `json:"serverId,omitempty"`
}

type QuotaWindow struct {
	ID               string `json:"id"`
	Label            string `json:"label"`
	ShortLabel       string `json:"shortLabel,omitempty"`
	RemainingPercent int    `json:"remainingPercent"`
	ResetLabel       string `json:"resetLabel"`
}

type UsagePeriodMetrics struct {
	Tokens  int64   `json:"tokens"`
	CostUSD float64 `json:"costUsd,omitempty"`
}

type ProviderUsageStats struct {
	Today UsagePeriodMetrics `json:"today"`
	Week  UsagePeriodMetrics `json:"week"`
	Month UsagePeriodMetrics `json:"month"`
	Total UsagePeriodMetrics `json:"total"`
}

type ProviderUsageBucket struct {
	Date         string  `json:"date"` // YYYY-MM-DD (local time) or "archive"
	Provider     string  `json:"provider"`
	InputTokens  int64   `json:"inputTokens"`
	OutputTokens int64   `json:"outputTokens"`
	TotalTokens  int64   `json:"totalTokens"`
	CostUSD      float64 `json:"costUsd,omitempty"`
}

type OpenCodeModelConfig struct {
	ConfigPath      string   `json:"configPath,omitempty"`
	Model           string   `json:"model"`
	SmallModel      string   `json:"smallModel"`
	AvailableModels []string `json:"availableModels,omitempty"`
}

type ProviderAuthActionResult struct {
	OK       bool   `json:"ok"`
	Provider string `json:"provider"`
	Action   string `json:"action"`
	Started  bool   `json:"started"`
	AuthURL  string `json:"authUrl,omitempty"`
	Command  string `json:"command,omitempty"`
	Message  string `json:"message,omitempty"`
}

type ProviderSubscription struct {
	Provider               string              `json:"provider"`
	CLILabel               string              `json:"cliLabel"`
	PlanLabel              string              `json:"planLabel"`
	WindowRemainingPercent int                 `json:"windowRemainingPercent"`
	WindowResetLabel       string              `json:"windowResetLabel"`
	QuotaWindows           []QuotaWindow       `json:"quotaWindows,omitempty"`
	IsEnabled              bool                `json:"isEnabled"`
	Installed              bool                `json:"installed"`
	Authenticated          bool                `json:"authenticated"`
	HasQuotaWindow         bool                `json:"hasQuotaWindow"`
	BinaryPath             string              `json:"binaryPath,omitempty"`
	VersionLabel           string              `json:"versionLabel,omitempty"`
	AuthDetail             string              `json:"authDetail,omitempty"`
	HasAPIKey              bool                `json:"hasApiKey,omitempty"`
	BaseURL                string              `json:"baseUrl,omitempty"`
	AuthMode               string              `json:"authMode,omitempty"`
	CLIDisplayName         string              `json:"cliDisplayName,omitempty"`
	LatestVersion          string              `json:"latestVersion,omitempty"`
	UpdateStatus           string              `json:"updateStatus,omitempty"` // unchecked | latest | available | manual
	UsageStats             *ProviderUsageStats `json:"usageStats,omitempty"`
	BalanceLabel           string              `json:"balanceLabel,omitempty"`
}

type ProviderUserConfig struct {
	Provider     string   `json:"provider"`
	APIKey       string   `json:"apiKey,omitempty"`
	HasAPIKey    bool     `json:"hasApiKey"`
	BaseURL      string   `json:"baseUrl,omitempty"`
	DefaultModel string   `json:"defaultModel,omitempty"`
	CustomModels []string `json:"customModels,omitempty"`
	Enabled      bool     `json:"enabled"`
}

type PluginItem struct {
	ID          string            `json:"id"`
	Name        string            `json:"name"`
	Description string            `json:"description"`
	Category    string            `json:"category"`
	IsEnabled   bool              `json:"isEnabled"`
	Config      map[string]string `json:"config,omitempty"`
}

type TurnMessage struct {
	Role        string       `json:"role"`
	Text        string       `json:"text"`
	Attachments []Attachment `json:"attachments,omitempty"`
}

type WorkspaceScript struct {
	ID         string   `json:"id"`
	Name       string   `json:"name"`
	Command    string   `json:"command"`
	Icon       string   `json:"icon"`
	Category   string   `json:"category,omitempty"`
	Status     string   `json:"status"` // idle | running | exited
	IsRunning  bool     `json:"isRunning"`
	PID        int      `json:"pid,omitempty"`
	Port       int      `json:"port,omitempty"`
	RecentLogs []string `json:"recentLogs,omitempty"`
	LastOutput string   `json:"lastOutput,omitempty"`
}

type GitStatusSummary struct {
	RepoDir         string   `json:"repoDir"`
	IsRepo          bool     `json:"isRepo"`
	Branch          string   `json:"branch"`
	Branches        []string `json:"branches"`
	DirtyCount      int      `json:"dirtyCount"`
	Ahead           int      `json:"ahead"`
	Behind          int      `json:"behind"`
	ActiveWorktrees int      `json:"activeWorktrees"`
}

type PullRequestSummary struct {
	Number      int    `json:"number"`
	Title       string `json:"title"`
	State       string `json:"state"`
	Branch      string `json:"branch"`
	HeadRefName string `json:"headRefName,omitempty"`
	URL         string `json:"url"`
	UpdatedAt   string `json:"updatedAt,omitempty"`
}

type IssueSummary struct {
	Number int      `json:"number"`
	Title  string   `json:"title"`
	State  string   `json:"state"`
	Labels []string `json:"labels,omitempty"`
	URL    string   `json:"url"`
}

type ModelOption struct {
	Provider            string   `json:"provider"`
	Slug                string   `json:"slug,omitempty"`
	Name                string   `json:"name"`
	Tag                 string   `json:"tag"`
	ContextWindowTokens int      `json:"contextWindowTokens"`
	SupportedEfforts    []string `json:"supportedEfforts"`
	DefaultEffort       string   `json:"defaultEffort"`
	SupportsFastMode    bool     `json:"supportsFastMode"`
	FastModeHint        *string  `json:"fastModeHint,omitempty"`
}

type QuotaSnapshot struct {
	PlanName              string `json:"planName"`
	RemainingPercent      int    `json:"remainingPercent"`
	FastRequestsRemaining int    `json:"fastRequestsRemaining"`
	FastRequestsTotal     int    `json:"fastRequestsTotal"`
	TokenBalanceLabel     string `json:"tokenBalanceLabel"`
	DrawingCredits        int    `json:"drawingCredits"`
	ResetCountdown        string `json:"resetCountdown"`
	TokensUsed            int64  `json:"tokensUsed,omitempty"`
}

type Attachment struct {
	ID         string  `json:"id"`
	Kind       string  `json:"kind"`
	Name       string  `json:"name"`
	URIString  *string `json:"uriString,omitempty"`
	RemotePath *string `json:"remotePath,omitempty"`
	MimeType   *string `json:"mimeType,omitempty"`
	SizeBytes  int64   `json:"sizeBytes,omitempty"`
}

type StudioArtwork struct {
	ID           string `json:"id"`
	Prompt       string `json:"prompt"`
	Style        string `json:"style"`
	Ratio        string `json:"ratio"`
	FileName     string `json:"fileName"`
	DownloadPath string `json:"downloadPath"`
	LocalPath    string `json:"localPath,omitempty"`
	ProviderUsed string `json:"providerUsed,omitempty"`
	CreatedAtMs  int64  `json:"createdAtMs"`
}

type ProjectDiffFile struct {
	UID       string `json:"uid,omitempty"`
	Path      string `json:"path"`
	Status    string `json:"status"`
	Additions int    `json:"additions"`
	Deletions int    `json:"deletions"`
	TurnScope string `json:"turnScope"`
	Hunk      string `json:"hunk"`
}

type Project struct {
	ID            string            `json:"id"`
	Name          string            `json:"name"`
	Branch        string            `json:"branch"`
	Subtitle      string            `json:"subtitle"`
	AccentColor   string            `json:"accentColor"`
	IsPinned      bool              `json:"isPinned"`
	WorkspacePath string            `json:"workspacePath"`
	DiffFiles     []ProjectDiffFile `json:"diffFiles"`
	SectionName   *string           `json:"sectionName,omitempty"`
}

type ChatMessage struct {
	ID           string           `json:"id"`
	IsUser       bool             `json:"isUser"`
	Text         string           `json:"text"`
	Timestamp    string           `json:"timestamp"`
	CodeSnippet  *string          `json:"codeSnippet,omitempty"`
	CodeLanguage *string          `json:"codeLanguage,omitempty"`
	ModelTag     *string          `json:"modelTag,omitempty"`
	Attachments  []Attachment     `json:"attachments"`
	ProviderName *string          `json:"providerName,omitempty"`
	ModelName    *string          `json:"modelName,omitempty"`
	EffortLabel  *string          `json:"effortLabel,omitempty"`
	ThinkingText string           `json:"thinkingText,omitempty"`
	ProcessSteps []BotProcessStep `json:"processSteps,omitempty"`
	ApprovalCard *BotApprovalCard `json:"approvalCard,omitempty"`
	RunDiffCard  *BotRunDiffCard  `json:"runDiffCard,omitempty"`
}

type ChatSession struct {
	ID                   string            `json:"id"`
	Title                string            `json:"title"`
	ProjectID            *string           `json:"projectId,omitempty"`
	GroupLabel           string            `json:"groupLabel"`
	ModelName            string            `json:"modelName"`
	UpdatedAt            string            `json:"updatedAt"`
	UpdatedAtMs          int64             `json:"updatedAtMs,omitempty"`
	Messages             []ChatMessage     `json:"messages"`
	ProviderName         string            `json:"providerName"`
	ReasoningEffort      string            `json:"reasoningEffort"`
	Permission           string            `json:"permission"`
	FastMode             bool              `json:"fastMode"`
	PlanMode             bool              `json:"planMode"`
	MultiAgentMode       bool              `json:"multiAgentMode"`
	ForkedFromLabel      *string           `json:"forkedFromLabel,omitempty"`
	CompactedTokensSaved int               `json:"compactedTokensSaved"`
	IsPinned             bool              `json:"isPinned"`
	IsArchived           bool              `json:"isArchived"`
	IsLocked             bool              `json:"isLocked"`
	IsRunning            bool              `json:"isRunning"`
	ActiveMessageID      *string           `json:"activeMessageId,omitempty"`
	HasUnreadCompletion  bool              `json:"hasUnreadCompletion"`
	ParentSessionID      *string           `json:"parentSessionId,omitempty"`
	SubagentStatus       string            `json:"subagentStatus"`
	SubagentRoleBadge    *string           `json:"subagentRoleBadge,omitempty"`
	IsolationBadge       *string           `json:"isolationBadge,omitempty"`
	DiffAdded            int               `json:"diffAdded"`
	DiffRemoved          int               `json:"diffRemoved"`
	DurationLabel        *string           `json:"durationLabel,omitempty"`
	DraftText            string            `json:"draftText"`
	StagedAttachments    []Attachment      `json:"stagedAttachments"`
	HasCustomTitle       bool              `json:"hasCustomTitle"`
	MessageSeq           int               `json:"messageSeq"`
	SectionName          *string           `json:"sectionName,omitempty"`
	ProviderSessionID    string            `json:"providerSessionId,omitempty"`
	WorktreePath         string            `json:"worktreePath,omitempty"`
	WorktreeBranch       string            `json:"worktreeBranch,omitempty"`
	WorktreeStrategy     string            `json:"worktreeStrategy,omitempty"`
	QueuedPrompts        []BotQueuedPrompt `json:"queuedPrompts,omitempty"`
	DiffFiles            []ProjectDiffFile `json:"diffFiles,omitempty"`
}

type ProcessStepArg struct {
	Key   string `json:"key"`
	Value string `json:"value"`
}

type BotProcessStep struct {
	UID             string           `json:"uid,omitempty"`
	Title           string           `json:"title"`
	Command         string           `json:"command"`
	DurationLabel   string           `json:"durationLabel"`
	OutputLog       string           `json:"outputLog"`
	IsWarning       bool             `json:"isWarning"`
	Status          string           `json:"status,omitempty"`          // running | completed | failed | blocked
	ToolKind        string           `json:"toolKind,omitempty"`        // shell | read | edit | search | web | mcp | subagent | plan | tool
	ToolName        string           `json:"toolName,omitempty"`        // raw tool identifier (e.g. Bash, Read, mcp__flow__list)
	Target          string           `json:"target,omitempty"`          // clean primary target (path, query, action)
	ArgsSummary     []ProcessStepArg `json:"argsSummary,omitempty"`     // up to 3 concise key-value args for non-shell tools
	StartedAtMs     int64            `json:"startedAtMs,omitempty"`     // unix ms when tool started
	DurationMs      int64            `json:"durationMs,omitempty"`      // measured elapsed ms upon finish
	AfterTextOffset *int             `json:"afterTextOffset,omitempty"` // unicode rune offset in msg.Text where step started (nil = legacy top)
}

type BotApprovalCard struct {
	ID             string `json:"id"`
	Title          string `json:"title"`
	HostName       string `json:"hostName"`
	CommandPreview string `json:"commandPreview"`
	RiskLabel      string `json:"riskLabel"`
	Decision       string `json:"decision"`
}

type BotQuestionCard struct {
	ID             string   `json:"id"`
	Question       string   `json:"question"`
	Options        []string `json:"options"`
	SelectedOption *string  `json:"selectedOption,omitempty"`
}

type BotDiffFile struct {
	UID         string `json:"uid,omitempty"`
	Path        string `json:"path"`
	Additions   int    `json:"additions"`
	Deletions   int    `json:"deletions"`
	DiffSnippet string `json:"diffSnippet"`
}

type BotRunDiffCard struct {
	Summary string        `json:"summary"`
	Files   []BotDiffFile `json:"files"`
}

type BotTakeoverCard struct {
	ID             string `json:"id"`
	Title          string `json:"title"`
	HostName       string `json:"hostName"`
	Detail         string `json:"detail"`
	IsResolved     bool   `json:"isResolved"`
	Kind           string `json:"kind,omitempty"`           // BROWSER | GENERAL
	SessionID      string `json:"sessionId,omitempty"`      // persistent browser session id
	PageURL        string `json:"pageUrl,omitempty"`        // live webpage URL
	PageTitle      string `json:"pageTitle,omitempty"`      // live webpage title
	ViewportMode   string `json:"viewportMode,omitempty"`   // MOBILE | DESKTOP
	ViewportWidth  int    `json:"viewportWidth,omitempty"`  // CSS viewport width (default 390)
	ViewportHeight int    `json:"viewportHeight,omitempty"` // CSS viewport height (default 760)
	PreviewBase64  string `json:"previewBase64,omitempty"`  // instant 0ms poster JPEG (base64, cleared when resolved)
}

type BotReplyQuote struct {
	BubbleID   string `json:"bubbleId"`
	SenderName string `json:"senderName"`
	Excerpt    string `json:"excerpt"`
}

type BotForwardRecord struct {
	Title string   `json:"title"`
	Lines []string `json:"lines"`
}

type BotBubbleReaction struct {
	Emoji       string `json:"emoji"`
	ActorID     string `json:"actorId"`
	IsFromUser  bool   `json:"isFromUser"`
	CreatedAtMs int64  `json:"createdAtMs"`
}

type BotChatBubble struct {
	ID                   string              `json:"id"`
	IsFromUser           bool                `json:"isFromUser"`
	Text                 string              `json:"text"`
	Timestamp            string              `json:"timestamp"`
	MiniProgramTag       *string             `json:"miniProgramTag,omitempty"`
	SpeakerBotID         *string             `json:"speakerBotId,omitempty"`
	EngineBadge          *string             `json:"engineBadge,omitempty"`
	DeliveryStatus       string              `json:"deliveryStatus"`
	ThinkingText         string              `json:"thinkingText,omitempty"`
	ActivityLabel        string              `json:"activityLabel,omitempty"`
	Reactions            []BotBubbleReaction `json:"reactions,omitempty"`
	ProcessSteps         []BotProcessStep    `json:"processSteps"`
	IsProcessExpanded    bool                `json:"isProcessExpanded"`
	ApprovalCard         *BotApprovalCard    `json:"approvalCard,omitempty"`
	QuestionCard         *BotQuestionCard    `json:"questionCard,omitempty"`
	RunDiffCard          *BotRunDiffCard     `json:"runDiffCard,omitempty"`
	TakeoverCard         *BotTakeoverCard    `json:"takeoverCard,omitempty"`
	IsContextResetMarker bool                `json:"isContextResetMarker"`
	Attachments          []Attachment        `json:"attachments"`
	ReplyQuote           *BotReplyQuote      `json:"replyQuote,omitempty"`
	ForwardRecord        *BotForwardRecord   `json:"forwardRecord,omitempty"`
	ProactiveKind        string              `json:"proactiveKind,omitempty"` // ceo_radar | memory_echo | serendipity | delight
	CreatedAtMs          int64               `json:"createdAtMs"`
}

type BotGroupTopic struct {
	ID        string          `json:"id"`
	Title     string          `json:"title"`
	Messages  []BotChatBubble `json:"messages"`
	DraftText string          `json:"draftText"`
	HasUnread bool            `json:"hasUnread"`
}

type BotSideChat struct {
	ID                string          `json:"id"`
	Title             string          `json:"title"`
	Messages          []BotChatBubble `json:"messages"`
	DraftText         string          `json:"draftText"`
	SoulPrompt        string          `json:"soulPrompt"`
	HasUnread         bool            `json:"hasUnread"`
	ProviderSessionID string          `json:"providerSessionId,omitempty"`
}

type BotQueuedPrompt struct {
	ID                 string         `json:"id"`
	Text               string         `json:"text"`
	CreatedAt          string         `json:"createdAt"`
	IsLockedDispatched bool           `json:"isLockedDispatched"`
	BubbleID           *string        `json:"bubbleId,omitempty"`
	SideChatID         *string        `json:"sideChatId,omitempty"`
	TopicID            *string        `json:"topicId,omitempty"`
	Attachments        []Attachment   `json:"attachments"`
	ReplyQuote         *BotReplyQuote `json:"replyQuote,omitempty"`
}

type BotTicketItem struct {
	ID         string `json:"id"`
	Title      string `json:"title"`
	EngineName string `json:"engineName"`
	Status     string `json:"status"`
	Summary    string `json:"summary"`
}

type BotContact struct {
	ID                string   `json:"id"`
	Name              string   `json:"name"`
	RoleTag           string   `json:"roleTag"`
	Category          string   `json:"category"`
	Model             string   `json:"model"`
	AvatarColor       string   `json:"avatarColor"`
	AvatarGlyph       string   `json:"avatarGlyph"`
	IsStarred         bool     `json:"isStarred"`
	StatusText        string   `json:"statusText"`
	Handle            string   `json:"handle"`
	HostID            string   `json:"hostId"`
	ProviderName      string   `json:"providerName"`
	FallbackModel     string   `json:"fallbackModel"`
	Effort            string   `json:"effort"`
	Permission        string   `json:"permission"`
	RoleKind          string   `json:"roleKind"`
	WorkspacePath     string   `json:"workspacePath"`
	RunState          string   `json:"runState"`
	Skills            []string `json:"skills"`
	Memories          []string `json:"memories"`
	CronLabel         *string  `json:"cronLabel,omitempty"`
	AuthorizedPeerIDs []string `json:"authorizedPeerIds"`
	AvatarStyle       string   `json:"avatarStyle"`
	SoulPrompt        string   `json:"soulPrompt"`
	FastMode          bool     `json:"fastMode"`
	MemoryMarkdown         string   `json:"memoryMarkdown"`
	AutoUpdateMemory       bool     `json:"autoUpdateMemory"`
	MemoryUpdatedAt        string   `json:"memoryUpdatedAt"`
	ReplyRhythm            string   `json:"replyRhythm,omitempty"` // EFFICIENT | NATURAL
	ProactiveMode            string   `json:"proactiveMode,omitempty"`            // OFF | IMPORTANT_ONLY | SMART
	ProactiveDailyLimit      int      `json:"proactiveDailyLimit,omitempty"`      // 0 = default (2), 1..12
	ProactiveScoutProvider   string   `json:"proactiveScoutProvider,omitempty"`   // "" = Auto Fast
	ProactiveScoutModel      string   `json:"proactiveScoutModel,omitempty"`      // "" = Auto Fast
	ProactiveScoutEffort     string   `json:"proactiveScoutEffort,omitempty"`     // "" = default (LOW), NONE|MINIMAL|LOW|MEDIUM|HIGH|XHIGH|MAX|ULTRA
	ProactiveScoutPermission string   `json:"proactiveScoutPermission,omitempty"` // "" = default (READ_ONLY), READ_ONLY|APPROVAL|AUTO_EDIT|FULL_ACCESS
	ProactiveScoutFastMode   bool     `json:"proactiveScoutFastMode,omitempty"`
	ProactiveQuietHours      string   `json:"proactiveQuietHours,omitempty"`      // "" = 22:30-08:30 | OFF
	ProactiveFocus           string   `json:"proactiveFocus,omitempty"`           // User-authored topics/focus for proactive messages
	ProactiveTodaySent       int      `json:"proactiveTodaySent,omitempty"`       // Server-owned live count sent today
	ProactiveLastSentAtMs    int64    `json:"proactiveLastSentAtMs,omitempty"`    // Server-owned timestamp of last proactive message
	ProactiveLastStatus      string   `json:"proactiveLastStatus,omitempty"`      // Server-owned last pulse status/reason
}

type BotConversation struct {
	BotID                     string            `json:"botId"`
	UnreadCount               int               `json:"unreadCount"`
	LastTime                  string            `json:"lastTime"`
	UpdatedAtMs               int64             `json:"updatedAtMs,omitempty"`
	Messages                  []BotChatBubble   `json:"messages"`
	ID                        string            `json:"id"`
	Title                     string            `json:"title"`
	Kind                      string            `json:"kind"`
	MemberBotIDs              []string          `json:"memberBotIds"`
	HostID                    string            `json:"hostId"`
	ProjectID                 *string           `json:"projectId,omitempty"`
	IsPinned                  bool              `json:"isPinned"`
	IsMuted                   bool              `json:"isMuted"`
	RunState                  string            `json:"runState"`
	LiveStatusText            string            `json:"liveStatusText,omitempty"`
	LiveEmoji                 string            `json:"liveEmoji,omitempty"`
	LiveAction                string            `json:"liveAction,omitempty"`
	LiveEye                   string            `json:"liveEye,omitempty"`
	DiscussionMode            string            `json:"discussionMode"`
	Topics                    []BotGroupTopic   `json:"topics"`
	ActiveTopicID             *string           `json:"activeTopicId,omitempty"`
	Tickets                   []BotTicketItem   `json:"tickets"`
	QueuedPrompts             []BotQueuedPrompt `json:"queuedPrompts"`
	DraftText                 string            `json:"draftText"`
	SessionModelOverride      *string           `json:"sessionModelOverride,omitempty"`
	SessionEffortOverride     *string           `json:"sessionEffortOverride,omitempty"`
	OrderSeq                  int               `json:"orderSeq"`
	SoulPrompt                string            `json:"soulPrompt"`
	HasCustomTitle            bool              `json:"hasCustomTitle"`
	SideChats                 []BotSideChat     `json:"sideChats"`
	ActiveSideChatID          *string           `json:"activeSideChatId,omitempty"`
	SessionProviderOverride   *string           `json:"sessionProviderOverride,omitempty"`
	SessionPermissionOverride *string           `json:"sessionPermissionOverride,omitempty"`
	SessionFastModeOverride   *bool             `json:"sessionFastModeOverride,omitempty"`
	ProviderSessionID         string            `json:"providerSessionId,omitempty"`
	ReadSeq                   int64             `json:"readSeq,omitempty"`
	LastReadBubbleID          string            `json:"lastReadBubbleId,omitempty"`
	MessageSeq                int64             `json:"messageSeq,omitempty"`
}

type ScheduledTask struct {
	ID           string  `json:"id"`
	SessionID    string  `json:"sessionId"`
	Title        string  `json:"title"`
	Prompt       string  `json:"prompt"`
	Cadence      string  `json:"cadence"`
	TimeLabel    string  `json:"timeLabel"`
	ModelName    string  `json:"modelName"`
	IsEnabled    bool    `json:"isEnabled"`
	NextRunLabel string  `json:"nextRunLabel"`
	LastRunLabel *string `json:"lastRunLabel,omitempty"`
}

type ExecutionSettings struct {
	DefaultWorkspaceIsolation string `json:"defaultWorkspaceIsolation"`
	DefaultProjectsRootPath   string `json:"defaultProjectsRootPath"`
	WorktreeLocationMode      string `json:"worktreeLocationMode"`
	DefaultBranchPrefix       string `json:"defaultBranchPrefix"`
	AutoInitGitOnCreate       bool   `json:"autoInitGitOnCreate"`
	AutoPullBeforeWorktree    bool   `json:"autoPullBeforeWorktree"`
	MidTurnSendMode           string `json:"midTurnSendMode,omitempty"` // QUEUE | STEER
	DefaultProviderName       string `json:"defaultProviderName,omitempty"`
	DefaultModelName          string `json:"defaultModelName,omitempty"`
	DefaultReasoningEffort    string `json:"defaultReasoningEffort,omitempty"`
	DefaultModelPermission    string `json:"defaultModelPermission,omitempty"`
	DefaultFastMode           *bool  `json:"defaultFastMode,omitempty"`
	AppLanguage               string `json:"appLanguage,omitempty"` // SYSTEM | ZH_CN | EN
}

// WorkspaceSyncSnapshot holds domain state synchronized across desktop & mobile clients.
// Per-device UI state (themeMode, dockItems, activeDockId, sidebarOpen, etc.) is intentionally excluded.
type WorkspaceSyncSnapshot struct {
	Rev                   uint64                        `json:"rev"`
	StateHash             string                        `json:"stateHash"`
	HostInfo              HostInfo                      `json:"hostInfo"`
	Projects              []Project                     `json:"projects"`
	Sessions              []ChatSession                 `json:"sessions"`
	Bots                  []BotContact                  `json:"bots"`
	BotConversations      []BotConversation             `json:"botConversations"`
	ScheduledTasks        []ScheduledTask               `json:"scheduledTasks"`
	ProviderSubscriptions []ProviderSubscription        `json:"providerSubscriptions"`
	ModelCatalog          []ModelOption                 `json:"modelCatalog"`
	Quota                 QuotaSnapshot                 `json:"quota"`
	ConnectedHosts        []ConnectedHost               `json:"connectedHosts"`
	Settings              ExecutionSettings             `json:"settings"`
	Plugins               []PluginItem                  `json:"plugins,omitempty"`
	ProviderConfigs       map[string]ProviderUserConfig `json:"providerConfigs,omitempty"`
	StudioArtworks        []StudioArtwork               `json:"studioArtworks,omitempty"`
}

type DeltaPatch struct {
	Rev                   uint64                        `json:"rev"`
	Kind                  string                        `json:"kind"`
	Session               *ChatSession                  `json:"session,omitempty"`
	Sessions              []ChatSession                 `json:"sessions,omitempty"`
	DeletedSessionID      string                        `json:"deletedSessionId,omitempty"`
	SessionID             string                        `json:"sessionId,omitempty"`
	MessageID             string                        `json:"messageId,omitempty"`
	TextAppend            string                        `json:"textAppend,omitempty"`
	TextReplace           *string                       `json:"textReplace,omitempty"`
	IsRunning             *bool                         `json:"isRunning,omitempty"`
	Project               *Project                      `json:"project,omitempty"`
	DeletedProjectID      string                        `json:"deletedProjectId,omitempty"`
	Bot                   *BotContact                   `json:"bot,omitempty"`
	DeletedBotID          string                        `json:"deletedBotId,omitempty"`
	BotConv               *BotConversation              `json:"botConv,omitempty"`
	DeletedBotConvID      string                        `json:"deletedBotConvId,omitempty"`
	BotConvID             string                        `json:"botConvId,omitempty"`
	TopicID               string                        `json:"topicId,omitempty"`
	SideChatID            string                        `json:"sideChatId,omitempty"`
	BubbleID              string                        `json:"bubbleId,omitempty"`
	ActivityLabel         string                        `json:"activityLabel,omitempty"`
	LiveStatusText        *string                       `json:"liveStatusText,omitempty"`
	LiveEmoji             *string                       `json:"liveEmoji,omitempty"`
	LiveAction            *string                       `json:"liveAction,omitempty"`
	LiveEye               *string                       `json:"liveEye,omitempty"`
	ProcessStep           *BotProcessStep               `json:"processStep,omitempty"`
	Attachment            *Attachment                   `json:"attachment,omitempty"`
	ScheduledTask         *ScheduledTask                `json:"scheduledTask,omitempty"`
	DeletedTaskID         string                        `json:"deletedTaskId,omitempty"`
	ProviderSubscriptions []ProviderSubscription        `json:"providerSubscriptions,omitempty"`
	ModelCatalog          []ModelOption                 `json:"modelCatalog,omitempty"`
	ConnectedHosts        []ConnectedHost               `json:"connectedHosts,omitempty"`
	Quota                 *QuotaSnapshot                `json:"quota,omitempty"`
	Plugins               []PluginItem                  `json:"plugins,omitempty"`
	Settings              *ExecutionSettings            `json:"settings,omitempty"`
	ProviderConfigs       map[string]ProviderUserConfig `json:"providerConfigs,omitempty"`
	HostInfo              *HostInfo                     `json:"hostInfo,omitempty"`
	StudioArtwork         *StudioArtwork                `json:"studioArtwork,omitempty"`
	StudioArtworks        []StudioArtwork               `json:"studioArtworks,omitempty"`
	DeletedArtworkID      string                        `json:"deletedArtworkId,omitempty"`
}

type NotifyEvent struct {
	Kind              string `json:"kind"`
	Title             string `json:"title"`
	Body              string `json:"body"`
	TargetID          string `json:"targetId"`
	TargetType        string `json:"targetType,omitempty"`        // "bot" | "session" | "device"
	SenderID          string `json:"senderId,omitempty"`          // Bot ID (for bot/group) or Session/Device ID
	SenderName        string `json:"senderName,omitempty"`        // Display name of actual sender
	SenderAvatarStyle string `json:"senderAvatarStyle,omitempty"` // Bot avatarStyle enum key
	SenderAvatarColor string `json:"senderAvatarColor,omitempty"` // Bot avatarColor hex
	ConversationName  string `json:"conversationName,omitempty"`  // Group title / Bot name / Chat session title
	TopicID           string `json:"topicId,omitempty"`           // Scoped group topic ID
	SideChatID        string `json:"sideChatId,omitempty"`        // Scoped bot side-chat ID
	BubbleID          string `json:"bubbleId,omitempty"`          // Message/bubble ID for jump/highlight
	ProjectID         string `json:"projectId,omitempty"`         // Project ID if chat session belongs to a project
	IsGroup           bool   `json:"isGroup,omitempty"`           // True when notification comes from a Bot group chat
}

type BrowserFrameEvent struct {
	SessionID         string `json:"sessionId"`
	Seq               uint64 `json:"seq"`
	Data              string `json:"data"`
	Width             int    `json:"width"`
	Height            int    `json:"height"`
	ViewportWidth     int    `json:"viewportWidth"`
	ViewportHeight    int    `json:"viewportHeight"`
	ViewportMode      string `json:"viewportMode"`
	ControlMode       string `json:"controlMode,omitempty"` // USER | BOT
	PageURL           string `json:"pageUrl,omitempty"`
	PageTitle         string `json:"pageTitle,omitempty"`
	FocusedInputKind  string `json:"focusedInputKind,omitempty"`
	FocusedInputLabel string `json:"focusedInputLabel,omitempty"`
	HasPasswordField  bool   `json:"hasPasswordField,omitempty"`
	CanGoBack         bool   `json:"canGoBack,omitempty"`
	CanGoForward      bool   `json:"canGoForward,omitempty"`
	IsLoading         bool   `json:"isLoading,omitempty"`
	TimestampMs       int64  `json:"timestampMs"`
}

// TurnPhaseEvent is a transient, zero-persistence lifecycle signal pushed over WS
// (e.g. phase="connected" once a provider stream/session handshake succeeds) without
// bumping store rev or touching messageSeq.
type TurnPhaseEvent struct {
	TargetType string `json:"targetType"` // "session" | "bot"
	Phase      string `json:"phase"`      // "connected"
	SessionID  string `json:"sessionId,omitempty"`
	MessageID  string `json:"messageId,omitempty"`
	BotConvID  string `json:"botConvId,omitempty"`
	TopicID    string `json:"topicId,omitempty"`
	SideChatID string `json:"sideChatId,omitempty"`
	BubbleID   string `json:"bubbleId,omitempty"`
}

type RpcEnvelope struct {
	ID           string                 `json:"id,omitempty"`
	Type         string                 `json:"type,omitempty"`
	Method       string                 `json:"method,omitempty"`
	Params       json.RawMessage        `json:"params,omitempty"`
	OK           *bool                  `json:"ok,omitempty"`
	Error        string                 `json:"error,omitempty"`
	Result       json.RawMessage        `json:"result,omitempty"`
	Delta        *DeltaPatch            `json:"delta,omitempty"`
	Deltas       []DeltaPatch           `json:"deltas,omitempty"`
	Notify       *NotifyEvent           `json:"notify,omitempty"`
	BrowserFrame *BrowserFrameEvent     `json:"browserFrame,omitempty"`
	TurnPhase    *TurnPhaseEvent        `json:"turnPhase,omitempty"`
	Snapshot     *WorkspaceSyncSnapshot `json:"snapshot,omitempty"`
	TimestampMs  int64                  `json:"timestampMs,omitempty"`
}

// MarshalJSON guarantees sync.delta_batch always emits an explicit "deltas":[]
// array even when the client is already caught up (len(Deltas) == 0), so clients
// never misinterpret an omitted field as a malformed/ignored catch-up response.
func (e RpcEnvelope) MarshalJSON() ([]byte, error) {
	type alias RpcEnvelope
	if e.Type == EventSyncBatch && len(e.Deltas) == 0 {
		type emptyBatchEnvelope struct {
			alias
			Deltas []DeltaPatch `json:"deltas"`
		}
		return json.Marshal(emptyBatchEnvelope{
			alias:  alias(e),
			Deltas: []DeltaPatch{},
		})
	}
	return json.Marshal(alias(e))
}
