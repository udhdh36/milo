import AppKit
import Foundation
import Observation
import os
import Security

@MainActor
public enum MiloDesktopHaptics {
    public enum Cue: String, Equatable, Sendable {
        case reasoningToAnswer
        case turnComplete
        case reaction
    }

    // One physical cue per batch, even if the first token, final snapshot and
    // a reaction arrive together. Navigation and row reuse never enter here.
    static func preferredCue(in cues: [Cue]) -> Cue? {
        if cues.contains(.reasoningToAnswer) { return .reasoningToAnswer }
        if cues.contains(.turnComplete) { return .turnComplete }
        return cues.first
    }

    static func hasNewBotReaction(previous: [BotChatBubble], current: [BotChatBubble]) -> Bool {
        let reacted = current.filter { $0.reactions.contains { !$0.isFromUser && !$0.emoji.isEmpty } }
        guard !reacted.isEmpty else { return false }
        var oldById: [String: [BotBubbleReaction]] = [:]
        for bubble in previous { oldById[bubble.id] = bubble.reactions }
        return reacted.contains { bubble in
            guard let old = oldById[bubble.id] else { return false }
            return bubble.reactions.contains { reaction in
                !reaction.isFromUser && !reaction.emoji.isEmpty && !old.contains {
                    !$0.isFromUser && $0.actorId == reaction.actorId && $0.emoji == reaction.emoji
                }
            }
        }
    }

    public static var isEnabled: Bool = true
    /// Optional test observer capturing emitted macOS Force Touch haptic cues.
    public static var onEmitForTesting: ((Cue) -> Void)?

    public static func emit(_ cue: Cue) {
        guard isEnabled else { return }
        onEmitForTesting?(cue)
        guard NSApp != nil, NSApp.isActive else { return }
        switch cue {
        case .reasoningToAnswer:
            NSHapticFeedbackManager.defaultPerformer.perform(.levelChange, performanceTime: .now)
        case .turnComplete:
            NSHapticFeedbackManager.defaultPerformer.perform(.generic, performanceTime: .now)
        case .reaction:
            NSHapticFeedbackManager.defaultPerformer.perform(.alignment, performanceTime: .now)
        }
    }
}

public struct StudioArtworkItem: Identifiable, Equatable, Sendable {
    public let id: String
    public var prompt: String
    public var styleLabel: String
    public var aspectLabel: String
    public var accentHex: String
    public var createdAt: String
    public var localImagePath: String?
    public var downloadPath: String?
    public var providerUsed: String?
    public var createdAtMs: Int64

    public init(
        id: String,
        prompt: String,
        styleLabel: String,
        aspectLabel: String,
        accentHex: String,
        createdAt: String,
        localImagePath: String? = nil,
        downloadPath: String? = nil,
        providerUsed: String? = nil,
        createdAtMs: Int64 = 0
    ) {
        self.id = id
        self.prompt = prompt
        self.styleLabel = styleLabel
        self.aspectLabel = aspectLabel
        self.accentHex = accentHex
        self.createdAt = createdAt
        self.localImagePath = localImagePath
        self.downloadPath = downloadPath
        self.providerUsed = providerUsed
        self.createdAtMs = createdAtMs
    }
}

public struct StudioSketchStroke: Identifiable, Equatable, Sendable {
    public let id: String
    public var colorHex: String
    public var lineWidth: Double
    public var points: [CGPoint]

    public init(id: String, colorHex: String, lineWidth: Double, points: [CGPoint]) {
        self.id = id
        self.colorHex = colorHex
        self.lineWidth = lineWidth
        self.points = points
    }
}

public extension Notification.Name {
    /// Posted by chat approval cards; userInfo: "cardId" (String), "approve" (Bool).
    static let miloResolveChatApproval = Notification.Name("MiloResolveChatApproval")
}

@MainActor
@Observable
public final class AppStore {
    public var state: AppState {
        didSet {
            if !suppressStateDidSetDerivedWork {
                invalidateDerivedStateCaches()
                syncDerivedThemeAndLanguage()
            }
        }
    }
    @ObservationIgnored private var suppressStateDidSetDerivedWork: Bool = false
    public private(set) var systemIsDark: Bool = false {
        didSet {
            syncDerivedThemeAndLanguage()
        }
    }
    public private(set) var hasSyncedSystemDark: Bool = false
    public private(set) var resolvedIsDark: Bool = false
    public var effectiveIsDark: Bool { resolvedIsDark }
    public private(set) var systemLanguage: ResolvedLanguage = .zhCN {
        didSet {
            syncDerivedThemeAndLanguage()
        }
    }
    public private(set) var resolvedLanguage: ResolvedLanguage = .zhCN
    public var effectiveLanguage: ResolvedLanguage { resolvedLanguage }
    public private(set) var resolvedPalette: MiloPalette = .forDark(false)
    @ObservationIgnored nonisolated(unsafe) private var chatApprovalObserver: NSObjectProtocol?
    @ObservationIgnored private var systemAppearanceMonitor: MiloSystemAppearanceMonitor?
    @ObservationIgnored private var subagentsByParentCache: [String: [ChatSession]]? = nil
    @ObservationIgnored private var scheduledTasksBySessionCache: [String: [ScheduledTaskItem]]? = nil
    @ObservationIgnored private var botsByIdCache: [String: BotContact]? = nil
    @ObservationIgnored private var messageTokenCache: [String: CachedMessageTokens] = [:]

    private struct CachedMessageTokens {
        let text: String
        let codeSnippet: String?
        let attachCount: Int
        let useNative: Bool
        let tokens: Int
    }

    private func invalidateDerivedStateCaches() {
        subagentsByParentCache = nil
        scheduledTasksBySessionCache = nil
        botsByIdCache = nil
    }

    private func syncDerivedThemeAndLanguage() {
        let nextDark: Bool = switch state.themeMode {
        case .DARK: true
        case .LIGHT: false
        case .SYSTEM: systemIsDark
        }
        if resolvedIsDark != nextDark {
            resolvedIsDark = nextDark
        }
        let nextLang = state.appLanguage.resolve(system: systemLanguage)
        if resolvedLanguage != nextLang {
            resolvedLanguage = nextLang
        }
        let nextPalette = MiloPalette.resolve(
            isDark: nextDark,
            preset: state.themeColorPreset,
            customHex: state.customThemeColorHex
        )
        if resolvedPalette != nextPalette {
            resolvedPalette = nextPalette
        }
    }
    public var toasts: [ToastItem] = []
    public private(set) var isAppActive: Bool = true
    public private(set) var pendingComposerInject: ComposerQuoteInject?

    // Transient UI-only state (excluded from Codable persistence)
    public var botNavStack: [BotNavEntry] = []
    public var panelNavResetSeq: Int = 0
    public var chatSearchFocusRequestSeq: Int = 0
    public var emptyGreetingRefreshSeq: Int = 0
    public var chatEntryScrollSeq: Int = 0
    public var botEntryScrollSeq: Int = 0
    public var showCreateProjectSheet: Bool = false
    public var createProjectMoveSessionId: String? = nil
    public var botScopeAttachments: [String: [ComposerAttachment]] = [:]
    public var scheduleSheetOpen: Bool = false
    public var scheduleSheetTask: ScheduledTaskItem? = nil
    public var scheduleSheetDefaultSessionId: String? = nil
    public var studioStrings: [String: String] = [:]
    public var studioFlags: [String: Bool] = [:]
    public var studioNumbers: [String: Int] = [:]
    public var studioArtworks: [StudioArtworkItem] = []
    public var sketchStrokes: [StudioSketchStroke] = []
    public var recentSearches: [String] = []
    public var pendingPanelPreviewTileId: String? = nil
    public var pendingInChatSearchQuery: String? = nil
    public var pendingInChatSearchSessionId: String? = nil
    private var explicitlyViewingArchivedSessionId: String? = nil
    public private(set) var isDaemonConnected: Bool = false
    public private(set) var liveOfferExpiresAtUnix: Int64 = 0
    public private(set) var liveModelCatalog: [ModelOption] = [] {
        didSet {
            modelOptionLookupCache = nil
        }
    }
    private var modelOptionLookupCache: (byProviderAndKey: [String: ModelOption], byKey: [String: ModelOption])? = nil
    public var modelCatalog: [ModelOption] {
        liveModelCatalog.isEmpty ? SeedData.modelCatalog : liveModelCatalog
    }
    public var availableProviders: [String] {
        var list = SeedData.providers
        for p in modelCatalog.map(\.provider) where !list.contains(p) {
            list.append(p)
        }
        return list
    }
    public var providerConfigs: [String: ProviderUserConfig] = [:]
    public var workspaceScripts: [String: [WorkspaceScript]] = [:]
    public var gitStatuses: [String: GitStatusSummary] = [:]
    public var pullRequestsByProject: [String: [PullRequestSummary]] = [:]
    public var issuesByProject: [String: [IssueSummary]] = [:]
    public private(set) var liveRelayURL: String = ""
    public private(set) var livePairingOfferURI: String = ""
    public private(set) var liveSafetyCode: String? = nil
    public private(set) var livePairedDevices: [WirePairedDevice] = []
    public private(set) var requireDeviceApproval: Bool = false
    public private(set) var liveTunnelURL: String = ""
    public private(set) var liveTunnelStatus: String = "stopped"
    public private(set) var liveTailscaleEndpoints: [String] = []
    public private(set) var embeddedTailscaleStatus = MiloDaemonClient.EmbeddedTailscaleStatusPayload()
    public private(set) var liveHostLANEndpoints: [String] = []
    public var pendingDeepLinkOfferURI: String? = nil
    public var pendingDeepLinkOfferPayload: WirePairingOfferPayload? = nil
    public var globalLightboxAttachment: ComposerAttachment? = nil

    private let inMemory: Bool
    private let storageURLOverride: URL?
    private let liveDaemonURL: URL?
    internal let daemonClient = MiloDaemonClient()
    private var activeAttachmentUploadTasks: [String: Task<Void, Never>] = [:]
    private var activeAttachmentUploadIDs: [String: String] = [:]
    private var hostEndpoints: [String: String] = [:]
    private var hostTokens: [String: String] = [:]
    private var hostPubKeys: [String: String] = [:]
    private var localHostId: String? = nil
    private var selectedRemoteHostId: String? = nil
    private var workspaceConnectionGeneration = 0
    private var loadedWorkspaceHostId: String? = nil
    private var activeConnectedURLString: String? = nil
    private var disconnectNoticeTask: Task<Void, Never>? = nil
    private var hasNotifiedConnectionFailure: Bool = false
    private var suppressDisconnectToastUntilConnected: Bool = false
    internal var disconnectToastGraceNanoseconds: UInt64 = 3_500_000_000
    private struct CachedAttachmentUpload: Sendable {
        let localPath: String
        let downloadPath: String
        let sizeBytes: Int64
        let mimeType: String
    }

    private var attachmentUploadCache: [String: CachedAttachmentUpload] = [:]
    private var sessionIndexCacheRev: Int = -1
    private var sessionIndexById: [String: Int] = [:]
    private var uidSeq: Int = 100
    private var botOrderCursor: Int = 1000
    private var injectSeq: Int = 0
    private var pendingNotificationTarget: NotificationNavigationTarget? = nil
    private var pendingNotificationTargetAt: Date = .distantPast
    private var pendingReplyFinishers: [String: @MainActor () -> Void] = [:]
    private var pendingReplyTasks: [String: Task<Void, Never>] = [:]
    private var pendingPersistTask: Task<Void, Never>?
    private let steerPrefix = "[引导当前方向] "
    private let legacySteerPrefix = "[引导当前任务] "
    private static let savedLocalServerIdKey = "com.nexusai.milo.desktop.localServerId"
    private static let persistQueue = DispatchQueue(label: "com.milo.desktop.persist", qos: .utility)

    private func stripSteerPrefix(_ raw: String) -> (isSteer: Bool, body: String) {
        if raw.hasPrefix(steerPrefix) {
            return (true, String(raw.dropFirst(steerPrefix.count)))
        }
        if raw.hasPrefix(legacySteerPrefix) {
            return (true, String(raw.dropFirst(legacySteerPrefix.count)))
        }
        return (false, raw)
    }

    public private(set) var sessionBackStack: [String] = []
    public private(set) var sessionForwardStack: [String] = []

    public var canGoBackSession: Bool {
        sessionBackStack.contains { id in state.sessions.contains { $0.id == id && !$0.isArchived } }
    }

    public var canGoForwardSession: Bool {
        sessionForwardStack.contains { id in state.sessions.contains { $0.id == id && !$0.isArchived } }
    }

    public init(inMemory: Bool = false, storageURLOverride: URL? = nil, liveDaemonURL: URL? = nil, localDataDir: URL? = nil) {
        self.inMemory = inMemory
        self.storageURLOverride = storageURLOverride
        self.liveDaemonURL = liveDaemonURL
        if let explicitPort = liveDaemonURL?.port, MiloDaemonClient.isLoopbackHost(liveDaemonURL?.host) {
            self.daemonClient.setLocalSupervisedPort(explicitPort)
        } else {
            self.daemonClient.setLocalSupervisedPort(MiloDaemonSupervisor.shared.currentPort())
        }
        if let localDataDir {
            self.daemonClient.setLocalDataDir(localDataDir)
        }
        if inMemory && liveDaemonURL == nil {
            SeedData.modelCatalog = SeedData.defaultModelCatalog
        }
        let initial = Self.loadInitialState(inMemory: inMemory, storageURLOverride: storageURLOverride, liveDaemonURL: liveDaemonURL)
        self.state = Self.syncBotBadge(in: initial)
        self.systemLanguage = inMemory ? .zhCN : AppLanguage.detectSystemLanguage()
        MiloL10n.setCurrent(self.state.appLanguage.resolve(system: self.systemLanguage))
        self.botOrderCursor = max(1000, initial.botConversations.map(\.orderSeq).max() ?? 1000)
        if !inMemory {
            let liveSystemDark = MiloSystemAppearanceMonitor.detectSystemDarkMode()
            self.systemIsDark = liveSystemDark
            self.hasSyncedSystemDark = true
            self.reconcilePersistedThemeWithSystem(liveSystemDark)
            let monitor = MiloSystemAppearanceMonitor { [weak self] isDark in
                self?.syncSystemDarkMode(isDark)
            }
            self.systemAppearanceMonitor = monitor
            monitor.start()
            self.syncApplicationAppearance()
            self.localHostId = UserDefaults.standard.string(forKey: Self.savedLocalServerIdKey)
            Self.loadSavedHostCredentials(endpoints: &self.hostEndpoints, tokens: &self.hostTokens, pubKeys: &self.hostPubKeys)
            self.loadBotReadWatermarks()
            self.reconcileLoadedBotConversations()
            self.recentSearches = UserDefaults.standard.stringArray(forKey: Self.recentSearchesKey) ?? []
            Task.detached(priority: .utility) { [weak self] in
                let bytes = Self.computeLocalCacheBytes()
                await MainActor.run {
                    guard let self, self.state.localCacheBytes != bytes else { return }
                    self.commit({ $0.localCacheBytes = bytes }, persist: false, syncBadge: false)
                }
            }
        }
        self.syncDerivedThemeAndLanguage()
        if !inMemory || liveDaemonURL != nil {
            MiloAttachmentResolver.shared.configure(client: daemonClient)
            startLiveRuntime(explicitURL: liveDaemonURL)
        }
        chatApprovalObserver = NotificationCenter.default.addObserver(
            forName: .miloResolveChatApproval, object: nil, queue: .main
        ) { [weak self] note in
            guard let cardId = note.userInfo?["cardId"] as? String,
                  let approve = note.userInfo?["approve"] as? Bool else { return }
            MainActor.assumeIsolated {
                self?.resolveChatApproval(cardId: cardId, approve: approve)
            }
        }
        MiloDesktopHaptics.isEnabled = state.hapticsEnabled
    }

    deinit {
        if let observer = chatApprovalObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        daemonClient.invalidate()
    }

    /// Answers a pending chat approval card (daemon blocks the turn until this arrives).
    /// The daemon pushes the updated card decision back through the normal session delta.
    public func resolveChatApproval(cardId: String, approve: Bool) {
        struct Params: Encodable, Sendable {
            let cardId: String
            let approve: Bool
        }
        daemonClient.fireRPC(method: "chat.resolveApproval", params: Params(cardId: cardId, approve: approve))
    }

    // MARK: - Persistence & Helpers

    private var effectiveStorageURL: URL? {
        storageURLOverride ?? Self.storageURL
    }

    private static var storageURL: URL? {
        guard let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            return nil
        }
        return appSupport.appendingPathComponent("MiloDesktop", isDirectory: true).appendingPathComponent("state_v1.json")
    }

    private static let hostCredsKeychainService = "com.nexusai.milo.desktop.hosts"
    private static let hostCredsKeychainAccount = "host_credentials_v2"

    private static var hostCredentialsURL: URL? {
        guard let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            return nil
        }
        return appSupport.appendingPathComponent("MiloDesktop", isDirectory: true).appendingPathComponent("host_credentials.json")
    }

    private static func readKeychainCredentialsData() -> Data? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: hostCredsKeychainService,
            kSecAttrAccount as String: hostCredsKeychainAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else { return nil }
        return data
    }

    @discardableResult
    private static func writeKeychainCredentialsData(_ data: Data) -> Bool {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: hostCredsKeychainService,
            kSecAttrAccount as String: hostCredsKeychainAccount
        ]
        let attrs: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        let updateStatus = SecItemUpdate(query as CFDictionary, attrs as CFDictionary)
        if updateStatus == errSecSuccess {
            return true
        }
        var addQuery = query
        for (k, v) in attrs { addQuery[k] = v }
        return SecItemAdd(addQuery as CFDictionary, nil) == errSecSuccess
    }

    private static func loadSavedHostCredentials(
        endpoints: inout [String: String],
        tokens: inout [String: String],
        pubKeys: inout [String: String]
    ) {
        if let kcData = readKeychainCredentialsData(),
           let raw = try? JSONDecoder().decode([String: [String: String]].self, from: kcData) {
            if let ep = raw["endpoints"] { endpoints.merge(ep) { _, new in new } }
            if let tok = raw["tokens"] { tokens.merge(tok) { _, new in new } }
            if let pk = raw["pubKeys"] { pubKeys.merge(pk) { _, new in new } }
        }
        // One-time migration from legacy plaintext host_credentials.json into macOS Keychain, then delete plaintext file.
        if let legacyURL = hostCredentialsURL,
           FileManager.default.fileExists(atPath: legacyURL.path),
           let data = try? Data(contentsOf: legacyURL),
           let raw = try? JSONDecoder().decode([String: [String: String]].self, from: data) {
            if let ep = raw["endpoints"] { endpoints.merge(ep) { old, _ in old } }
            if let tok = raw["tokens"] { tokens.merge(tok) { old, _ in old } }
            if let pk = raw["pubKeys"] { pubKeys.merge(pk) { old, _ in old } }
            let migrated: [String: [String: String]] = ["endpoints": endpoints, "tokens": tokens, "pubKeys": pubKeys]
            if let encoded = try? JSONEncoder().encode(migrated), writeKeychainCredentialsData(encoded) {
                try? FileManager.default.removeItem(at: legacyURL)
            }
        }
    }

    private func saveHostCredentials() {
        guard !inMemory else { return }
        let payload: [String: [String: String]] = [
            "endpoints": hostEndpoints,
            "tokens": hostTokens,
            "pubKeys": hostPubKeys
        ]
        if let data = try? JSONEncoder().encode(payload) {
            if Self.writeKeychainCredentialsData(data), let legacyURL = Self.hostCredentialsURL {
                try? FileManager.default.removeItem(at: legacyURL)
            }
        }
    }

    public nonisolated static func cacheDirectoryURL() -> URL? {
        guard let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            return nil
        }
        return appSupport.appendingPathComponent("MiloDesktop", isDirectory: true).appendingPathComponent("cache", isDirectory: true)
    }

    /// Transient local cache directories safe to clear. Never includes daemon's permanent `~/.milo/uploads`.
    public nonisolated static func transientCacheDirectoryURLs() -> [URL] {
        var dirs: [URL] = []
        if let appCache = cacheDirectoryURL() {
            dirs.append(appCache)
        }
        if let cachesRoot = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
            let miloCaches = cachesRoot.appendingPathComponent("Milo", isDirectory: true)
            for sub in ["RemoteAttachments", "PastedMedia", "WebAttachments", "MarkdownMedia"] {
                dirs.append(miloCaches.appendingPathComponent(sub, isDirectory: true))
            }
        }
        return dirs
    }

    public nonisolated static func computeLocalCacheBytes(directories: [URL]? = nil) -> Int {
        var total = 0
        let fm = FileManager.default
        let targets = directories ?? transientCacheDirectoryURLs()
        for dir in targets {
            guard fm.fileExists(atPath: dir.path) else { continue }
            if let enumerator = fm.enumerator(
                at: dir,
                includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
                options: [.skipsHiddenFiles]
            ) {
                for case let item as URL in enumerator {
                    if let vals = try? item.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                       vals.isRegularFile == true,
                       let size = vals.fileSize {
                        total += size
                    }
                }
            }
        }
        return total
    }

    private static func loadInitialState(inMemory: Bool, storageURLOverride: URL? = nil, liveDaemonURL: URL? = nil) -> AppState {
        let isTestFixture = inMemory && liveDaemonURL == nil
        let fallback = isTestFixture ? SeedData.createInitialState() : SeedData.createProductionInitialState()
        guard !inMemory, let url = storageURLOverride ?? storageURL, let data = try? Data(contentsOf: url) else {
            return fallback
        }
        let decoder = JSONDecoder()
        if let decoded = try? decoder.decode(AppState.self, from: data) {
            return sanitizeRestoredState(decoded)
        }
        // Preserve corrupt snapshot for forensics before falling back
        let corruptURL = url.deletingLastPathComponent().appendingPathComponent("state_v1.corrupt.json")
        try? data.write(to: corruptURL, options: .atomic)
        return fallback
    }

    private static func sanitizeRestoredState(_ state: AppState) -> AppState {
        var restored = state
        restored.activeMiniProgram = nil
        restored.searchModalOpen = false
        restored.pairHostModalOpen = false
        restored.settingsOpen = false
        restored.settingsEditingProjectId = nil
        restored.pendingBotJumpBubbleId = nil
        restored.botSearchQuery = ""

        if !restored.providerSubscriptions.isEmpty,
           !restored.providerSubscriptions.contains(where: \.isEnabled) {
            restored.providerSubscriptions[0].isEnabled = true
        }
        if restored.quota.planName == "PRO ULTRA" || (restored.quota.fastRequestsTotal == 500 && restored.quota.drawingCredits == 95) {
            restored.quota = SeedData.createProductionInitialState().quota
        }
        if !restored.connectedDevices.isEmpty,
           !restored.connectedDevices.contains(where: \.isCurrent) {
            restored.connectedDevices[0].isCurrent = true
        }

        for i in restored.sessions.indices {
            sanitizeSessionReplayDuplicates(&restored.sessions[i])
            if restored.sessions[i].isRunning {
                restored.sessions[i].isRunning = false
                restored.sessions[i].activeMessageId = nil
                if restored.sessions[i].parentSessionId != nil && restored.sessions[i].subagentStatus == .RUNNING {
                    restored.sessions[i].subagentStatus = .COMPLETED
                    restored.sessions[i].durationLabel = "已中断"
                }
            }
        }
        for i in restored.bots.indices where restored.bots[i].runState == .RUNNING {
            let fallback: BotRunState = restored.bots[i].cronLabel != nil ? .SCHEDULED_WATCH : .IDLE
            restored.bots[i].runState = fallback
        }
        for i in restored.botConversations.indices where restored.botConversations[i].runState == .RUNNING {
            let bot = restored.bots.first { $0.id == restored.botConversations[i].botId }
            restored.botConversations[i].runState = bot?.cronLabel != nil ? .SCHEDULED_WATCH : .IDLE
        }

        if !restored.sessions.contains(where: { $0.id == restored.activeSessionId && !$0.isArchived }) {
            restored.activeSessionId = restored.sessions.first { !$0.isArchived && $0.parentSessionId == nil }?.id
                ?? restored.sessions.first { !$0.isArchived }?.id
                ?? ""
        }
        if let aid = restored.activeBotConversationId,
           !restored.botConversations.contains(where: { $0.id == aid }) {
            restored.activeBotConversationId = restored.botConversations.first?.id
        }
        if restored.dockItems.isEmpty {
            restored.dockItems = SeedData.createProductionInitialState().dockItems
        }
        let existingProjectTiles = restored.pinnableTiles.filter { $0.kind == .PROJECT }
        let existingFeatureByTarget = Dictionary(
            restored.pinnableTiles.filter { $0.kind == .FEATURE }.map { ($0.targetId, $0) },
            uniquingKeysWith: { first, _ in first }
        )
        let defaultFeatureTargets = Set(SeedData.defaultFeatureTiles.map(\.targetId))
        let extraFeatureTiles = restored.pinnableTiles.filter { $0.kind == .FEATURE && !defaultFeatureTargets.contains($0.targetId) }
        restored.pinnableTiles = SeedData.defaultFeatureTiles.map { def in
            existingFeatureByTarget[def.targetId] ?? def
        } + extraFeatureTiles + existingProjectTiles
        if !restored.dockItems.contains(where: { $0.id == restored.activeDockId }) {
            restored.activeDockId = SeedData.coreChatId
        }
        if let vp = restored.viewingProjectId,
           !restored.projects.contains(where: { $0.id == vp }) {
            restored.viewingProjectId = nil
            if restored.chatSubPage == .PROJECT_OVERVIEW {
                restored.chatSubPage = .CHAT
            }
        }
        return restored
    }

    private nonisolated static func writeSnapshot(_ snapshot: AppState, to url: URL) {
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            let encoder = JSONEncoder()
            let data = try encoder.encode(snapshot)
            try data.write(to: url, options: .atomic)
        } catch {
            // Best effort desktop state persistence
        }
    }

    private func schedulePersistState() {
        guard !inMemory, let url = effectiveStorageURL else { return }
        pendingPersistTask?.cancel()
        pendingPersistTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled, let self else { return }
            let snapshot = self.state
            self.pendingPersistTask = nil
            Self.persistQueue.async {
                Self.writeSnapshot(snapshot, to: url)
            }
        }
    }

    public func flushPersistenceNow() {
        pendingPersistTask?.cancel()
        pendingPersistTask = nil
        guard !inMemory, let url = effectiveStorageURL else { return }
        let snapshot = state
        Self.persistQueue.sync {
            Self.writeSnapshot(snapshot, to: url)
        }
    }

    private func nextUid(_ prefix: String) -> String {
        uidSeq += 1
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        return "\(prefix)_\(uidSeq)_\(ts)"
    }

    private func nextBotOrderSeq() -> Int {
        botOrderCursor += 1
        return botOrderCursor
    }

    public static func visibleUnreadBotCount(in s: AppState) -> Int {
        let curHost = s.connectedDevices.first { $0.isCurrent }?.id ?? s.connectedDevices.first?.id ?? ""
        return s.botConversations
            .filter { conv in
                guard !conv.isMuted else { return false }
                if s.showOtherDevices { return true }
                return conv.hostId == curHost
                    || (conv.kind == .GROUP && conv.memberBotIds.contains { bid in s.bots.first { $0.id == bid }?.hostId == curHost })
            }
            .reduce(0) { $0 + max(0, $1.unreadCount) }
    }

    private static func syncBotBadge(in s: AppState) -> AppState {
        let unreadTotal = visibleUnreadBotCount(in: s)
        var copy = s
        if let idx = copy.dockItems.firstIndex(where: { $0.id == SeedData.coreBotId }),
           copy.dockItems[idx].badgeCount != unreadTotal {
            copy.dockItems[idx].badgeCount = unreadTotal
        }
        return copy
    }

    private func commit(
        _ mutate: (inout AppState) -> Void,
        persist: Bool = true,
        syncBadge: Bool = true,
        skipDerivedInvalidation: Bool = false
    ) {
        var next = state
        mutate(&next)
        if skipDerivedInvalidation {
            suppressStateDidSetDerivedWork = true
            state = syncBadge ? Self.syncBotBadge(in: next) : next
            suppressStateDidSetDerivedWork = false
        } else {
            state = syncBadge ? Self.syncBotBadge(in: next) : next
        }
        if persist {
            schedulePersistState()
        }
    }

    public func setAppActive(_ active: Bool) {
        let wasActive = isAppActive
        isAppActive = active
        if !active {
            disconnectNoticeTask?.cancel()
            disconnectNoticeTask = nil
        } else {
            if !wasActive {
                disconnectNoticeTask?.cancel()
                disconnectNoticeTask = nil
                hasNotifiedConnectionFailure = false
                if !isDaemonConnected && !suppressDisconnectToastUntilConnected && (!inMemory || liveDaemonURL != nil) {
                    scheduleDisconnectFailureNotice()
                }
            }
            markActiveVisibleTargetsReadIfNeeded()
        }
    }

    public func showToast(_ message: String) {
        let localized = MiloL10n.localize(message)
        let item = ToastItem(id: nextUid("toast"), message: localized)
        let deduped = toasts.filter { $0.navigationTarget != nil || $0.message != localized }
        toasts = Array(deduped.suffix(2)) + [item]
        let toastId = item.id
        Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(2.8))
            self?.dismissToast(toastId)
        }
    }

    private func formatNotConnectedToast() -> String {
        if let remoteId = selectedRemoteHostId,
           let name = state.connectedDevices.first(where: { $0.id == remoteId })?.name.trimmingCharacters(in: .whitespacesAndNewlines),
           !name.isEmpty {
            return L("未连接到「\(name)」", "Not connected to \"\(name)\"")
        }
        return L("未连接到本地守护进程", "Not connected to local daemon")
    }

    private func emitConnectionFailureToastOnce() {
        guard !isDaemonConnected,
              !suppressDisconnectToastUntilConnected,
              !hasNotifiedConnectionFailure,
              isAppActive else { return }
        hasNotifiedConnectionFailure = true
        showToast(formatNotConnectedToast())
    }

    private func scheduleDisconnectFailureNotice() {
        guard disconnectNoticeTask == nil else { return }
        let grace = disconnectToastGraceNanoseconds
        disconnectNoticeTask = Task { @MainActor [weak self] in
            if grace > 0 {
                try? await Task.sleep(nanoseconds: grace)
            }
            guard !Task.isCancelled, let self else { return }
            self.disconnectNoticeTask = nil
            self.emitConnectionFailureToastOnce()
        }
    }

    /// Handles daemon/remote connection transitions: silent on connect (no "已连接" toast),
    /// and emits a single warning toast if connection remains unavailable past the grace window.
    internal func handleDaemonConnectionStateChange(
        connected: Bool,
        hostInfo: WireHostInfo?,
        allowFailureNoticeInTests: Bool = false
    ) {
        isDaemonConnected = connected
        if let hostInfo {
            applyHostInfo(hostInfo)
        } else if let sc = daemonClient.currentSafetyCode {
            liveSafetyCode = sc
        }
        if connected {
            disconnectNoticeTask?.cancel()
            disconnectNoticeTask = nil
            hasNotifiedConnectionFailure = false
            suppressDisconnectToastUntilConnected = false
            flushPendingBotMarkReads()
        } else if !suppressDisconnectToastUntilConnected,
                  !hasNotifiedConnectionFailure,
                  (allowFailureNoticeInTests || !inMemory || liveDaemonURL != nil) {
            scheduleDisconnectFailureNotice()
        }
    }

    public func showNotificationToast(
        message: String,
        senderTitle: String,
        detailBody: String,
        avatarStyle: BotAvatarStyle? = nil,
        avatarColor: String? = nil,
        fallbackGlyph: String? = nil,
        target: NotificationNavigationTarget? = nil
    ) {
        let item = ToastItem(
            id: nextUid("toast"),
            message: MiloL10n.localize(message),
            senderTitle: senderTitle,
            detailBody: detailBody,
            avatarStyle: avatarStyle,
            avatarColor: avatarColor,
            fallbackGlyph: fallbackGlyph,
            navigationTarget: target
        )
        toasts = Array(toasts.suffix(2)) + [item]
        let toastId = item.id
        Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(4.2))
            self?.dismissToast(toastId)
        }
    }

    public func dismissToast(_ id: String) {
        toasts.removeAll { $0.id == id }
    }

    public func resetDemoData() {
        cancelAllPendingReplies()
        let savedLang = state.appLanguage
        let isTestFixture = inMemory && liveDaemonURL == nil
        SeedData.modelCatalog = liveModelCatalog.isEmpty ? SeedData.defaultModelCatalog : liveModelCatalog
        var seed = isTestFixture ? SeedData.createInitialState() : SeedData.createProductionInitialState()
        seed.appLanguage = savedLang
        state = Self.syncBotBadge(in: seed)
        MiloL10n.setCurrent(effectiveLanguage)
        syncApplicationAppearance()
        botOrderCursor = max(1000, seed.botConversations.map(\.orderSeq).max() ?? 1000)
        sessionBackStack.removeAll()
        sessionForwardStack.removeAll()
        flushPersistenceNow()
        showToast(isTestFixture ? L("已恢复默认演示数据", "Restored default demo data") : L("已重置为干净工作区", "Workspace reset to clean state"))
    }

    public func flushPendingSimulatedReplies() {
        let keys = Array(pendingReplyFinishers.keys)
        for key in keys {
            pendingReplyTasks[key]?.cancel()
            pendingReplyTasks.removeValue(forKey: key)
            if let finisher = pendingReplyFinishers.removeValue(forKey: key) {
                finisher()
            }
        }
    }

    private func cancelAllPendingReplies() {
        for task in pendingReplyTasks.values { task.cancel() }
        pendingReplyTasks.removeAll()
        pendingReplyFinishers.removeAll()
    }

    // MARK: - Formatting & Model Helpers

    public func formatTokenCount(_ tokens: Int) -> String {
        if tokens >= 1_000_000 {
            let tenths = (tokens / 100_000) % 10
            return tenths == 0 ? "\(tokens / 1_000_000)M" : "\(tokens / 1_000_000).\(tenths)M"
        }
        if tokens >= 10_000 {
            return "\(tokens / 1000)K"
        }
        if tokens >= 1000 {
            let tenths = (tokens / 100) % 10
            return tenths == 0 ? "\(tokens / 1000)K" : "\(tokens / 1000).\(tenths)K"
        }
        return "\(tokens)"
    }

    private func resolvedModelOptionLookup() -> (byProviderAndKey: [String: ModelOption], byKey: [String: ModelOption]) {
        if let cached = modelOptionLookupCache {
            return cached
        }
        let catalog = modelCatalog
        var byProviderAndKey: [String: ModelOption] = [:]
        var byKey: [String: ModelOption] = [:]
        byProviderAndKey.reserveCapacity(catalog.count * 2)
        byKey.reserveCapacity(catalog.count * 2)
        for opt in catalog {
            let pnKey = opt.provider + "\u{0}" + opt.name
            if byProviderAndKey[pnKey] == nil { byProviderAndKey[pnKey] = opt }
            if byKey[opt.name] == nil { byKey[opt.name] = opt }
            if let slug = opt.slug, !slug.isEmpty {
                let psKey = opt.provider + "\u{0}" + slug
                if byProviderAndKey[psKey] == nil { byProviderAndKey[psKey] = opt }
                if byKey[slug] == nil { byKey[slug] = opt }
            }
        }
        let built = (byProviderAndKey: byProviderAndKey, byKey: byKey)
        modelOptionLookupCache = built
        return built
    }

    public func modelOptionFor(providerName: String, modelName: String) -> ModelOption? {
        let lookup = resolvedModelOptionLookup()
        return lookup.byProviderAndKey[providerName + "\u{0}" + modelName] ?? lookup.byKey[modelName]
    }

    public func modelSupportsManualEffort(providerName: String, modelName: String) -> Bool {
        guard let opt = modelOptionFor(providerName: providerName, modelName: modelName) else {
            return true
        }
        return !opt.supportedEfforts.isEmpty
    }

    public func coerceEffortForModel(
        providerName: String,
        modelName: String,
        requested: ReasoningEffort
    ) -> ReasoningEffort {
        guard let opt = modelOptionFor(providerName: providerName, modelName: modelName) else {
            return requested
        }
        if opt.supportedEfforts.isEmpty {
            return .NONE
        }
        if opt.supportedEfforts.contains(requested) {
            return requested
        }
        if requested == .NONE {
            return opt.supportedEfforts.contains(opt.defaultEffort)
                ? opt.defaultEffort
                : (opt.supportedEfforts.last ?? opt.defaultEffort)
        }
        let reqIdx = SeedData.effortMeta(requested).levelIndex
        return opt.supportedEfforts.min { a, b in
            let diffA = abs(SeedData.effortMeta(a).levelIndex - reqIdx)
            let diffB = abs(SeedData.effortMeta(b).levelIndex - reqIdx)
            if diffA != diffB { return diffA < diffB }
            if a == opt.defaultEffort { return true }
            if b == opt.defaultEffort { return false }
            return SeedData.effortMeta(a).levelIndex < SeedData.effortMeta(b).levelIndex
        } ?? opt.defaultEffort
    }

    public func resolveEffortForModelSwitch(
        providerName: String,
        modelName: String,
        fromProvider: String? = nil,
        fromModel: String? = nil,
        currentEffort: ReasoningEffort? = nil
    ) -> ReasoningEffort {
        if let fromProvider, let fromModel, let currentEffort,
           fromProvider == providerName, fromModel == modelName {
            return coerceEffortForModel(providerName: providerName, modelName: modelName, requested: currentEffort)
        }
        guard let opt = modelOptionFor(providerName: providerName, modelName: modelName) else {
            return currentEffort ?? .HIGH
        }
        if opt.supportedEfforts.isEmpty {
            return .NONE
        }
        return coerceEffortForModel(providerName: opt.provider, modelName: opt.name, requested: opt.defaultEffort)
    }

    public func normalizeLegacyModelName(providerName: String, modelName: String) -> (name: String, hintedEffort: ReasoningEffort?) {
        let trimmed = modelName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard providerName == "Antigravity" else { return (trimmed, nil) }
        if modelCatalog.contains(where: { $0.provider == providerName && ($0.name == trimmed || $0.slug == trimmed) }) {
            return (trimmed, nil)
        }
        let suffixMap: [(String, ReasoningEffort)] = [
            (" (Extra High)", .XHIGH),
            (" (XHigh)", .XHIGH),
            (" (High)", .HIGH),
            (" (Medium)", .MEDIUM),
            (" (Low)", .LOW),
        ]
        for (suffix, eff) in suffixMap where trimmed.hasSuffix(suffix) {
            let base = String(trimmed.dropLast(suffix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
            if modelCatalog.contains(where: { $0.provider == providerName && $0.name == base }) {
                return (base, eff)
            }
            return (base, eff)
        }
        return (trimmed, nil)
    }

    public func formattedEffortLabel(provider: String, model: String, effort: ReasoningEffort) -> String {
        guard modelSupportsManualEffort(providerName: provider, modelName: model) else {
            return ""
        }
        let resolved = coerceEffortForModel(providerName: provider, modelName: model, requested: effort)
        return SeedData.effortLabel(for: resolved, provider: provider)
    }

    public func formattedModelTag(
        provider: String,
        model: String,
        effort: ReasoningEffort,
        fastMode: Bool = false,
        planMode: Bool = false
    ) -> String {
        let effortText = formattedEffortLabel(provider: provider, model: model, effort: effort)
        let fastSuffix = fastMode ? " · Fast" : ""
        let planSuffix = planMode ? L(" · 计划", " · Plan") : ""
        if effortText.isEmpty {
            return "\(provider) · \(model)\(fastSuffix)\(planSuffix)"
        }
        return L("\(provider) · \(model) · 思考 · \(effortText)\(fastSuffix)\(planSuffix)",
                 "\(provider) · \(model) · Thinking · \(effortText)\(fastSuffix)\(planSuffix)")
    }

    private func nextRunLabel(for cadence: TaskRepeatCadence, timeLabel: String) -> String {
        switch cadence {
        case .DAILY: return L("明天 \(timeLabel)", "Tomorrow \(timeLabel)")
        case .WEEKDAYS: return L("下个工作日 \(timeLabel)", "Next weekday \(timeLabel)")
        case .WEEKLY: return L("下周一 \(timeLabel)", "Next Mon \(timeLabel)")
        case .FOUR_HOURS: return L("4 小时后", "In 4h")
        case .ONCE: return L("定时 \(timeLabel)", "Scheduled \(timeLabel)")
        }
    }

    // MARK: - Cross-view Quote Injection

    public func requestComposerQuote(target: QuoteTarget, text: String) {
        injectSeq += 1
        pendingComposerInject = ComposerQuoteInject(seq: injectSeq, target: target, text: text)
    }

    public func clearComposerInject(_ seq: Int) {
        if pendingComposerInject?.seq == seq {
            pendingComposerInject = nil
        }
    }

    // MARK: - Queries / Selectors

    public func activeSession() -> ChatSession? {
        state.sessions.first { $0.id == state.activeSessionId }
            ?? state.sessions.first { !$0.isArchived && $0.parentSessionId == nil }
            ?? state.sessions.first { !$0.isArchived }
    }

    private func reconcileViewedArchive(in s: inout AppState) {
        guard let id = explicitlyViewingArchivedSessionId else { return }
        let viewed = s.sessions.first { $0.id == id && $0.id == s.activeSessionId }
        if viewed?.isArchived == true { return }
        if let viewed, viewed.projectId == nil, viewed.parentSessionId == nil {
            s.lastStandaloneSessionId = viewed.id
        }
        explicitlyViewingArchivedSessionId = nil
    }

    public func rootStandaloneSession() -> ChatSession? {
        state.sessions.first { $0.id == state.lastStandaloneSessionId && !$0.isArchived && $0.parentSessionId == nil }
            ?? state.sessions.first { $0.projectId == nil && !$0.isArchived && $0.parentSessionId == nil }
            ?? state.sessions.first { !$0.isArchived && $0.parentSessionId == nil }
            ?? activeSession()
    }

    private func subagentsIndex() -> [String: [ChatSession]] {
        if let cached = subagentsByParentCache {
            return cached
        }
        var index: [String: [ChatSession]] = [:]
        for sess in state.sessions where !sess.isArchived {
            if let pid = sess.parentSessionId {
                index[pid, default: []].append(sess)
            }
        }
        subagentsByParentCache = index
        return index
    }

    public func subagentsForParent(_ parentSessionId: String) -> [ChatSession] {
        subagentsIndex()[parentSessionId] ?? []
    }

    public func parentSessionFor(_ session: ChatSession?) -> ChatSession? {
        guard let parentId = session?.parentSessionId else { return nil }
        return state.sessions.first { $0.id == parentId && !$0.isArchived }
    }

    public func countFinishedSubagents(_ rows: [ChatSession]) -> Int {
        rows.filter { $0.subagentStatus == .COMPLETED || $0.subagentStatus == .FAILED }.count
    }

    private func activityPriority(_ state: ActivityIndicatorState) -> Int {
        switch state {
        case .NONE: return 0
        case .COMPLETED_DOT: return 1
        case .NEEDS_INPUT: return 2
        case .FAILED: return 3
        case .RUNNING: return 4
        }
    }

    private func prioritizeActivity(_ list: [ActivityIndicatorState]) -> ActivityIndicatorState {
        list.max { activityPriority($0) < activityPriority($1) } ?? .NONE
    }

    public func isSessionActivelyViewed(_ sessionId: String) -> Bool {
        guard state.activeDockId == SeedData.coreChatId,
              state.chatSubPage == .CHAT,
              state.viewingProjectId == nil else {
            return false
        }
        if state.activeSessionId == sessionId { return true }
        let active = state.sessions.first { $0.id == state.activeSessionId && !$0.isArchived }
        return active?.parentSessionId == sessionId
    }

    public func sessionActivityState(_ session: ChatSession) -> ActivityIndicatorState {
        let activelyViewed = isSessionActivelyViewed(session.id)
        var states: [ActivityIndicatorState] = []
        if session.isRunning {
            states.append(.RUNNING)
        } else if !activelyViewed && session.hasUnreadCompletion {
            states.append(.COMPLETED_DOT)
        }
        if session.parentSessionId != nil {
            switch session.subagentStatus {
            case .RUNNING:
                states.append(.RUNNING)
            case .NEEDS_INPUT:
                states.append(.NEEDS_INPUT)
            case .FAILED:
                if !activelyViewed && session.hasUnreadCompletion {
                    states.append(.FAILED)
                }
            case .NEEDS_REVIEW:
                if !activelyViewed {
                    states.append(.COMPLETED_DOT)
                }
            case .COMPLETED:
                break
            }
        }
        for child in subagentsForParent(session.id) {
            if child.isRunning || child.subagentStatus == .RUNNING {
                states.append(.RUNNING)
            } else if child.subagentStatus == .NEEDS_INPUT {
                states.append(.NEEDS_INPUT)
            } else if child.subagentStatus == .FAILED {
                if !activelyViewed && child.hasUnreadCompletion {
                    states.append(.FAILED)
                }
            } else if !activelyViewed && (child.hasUnreadCompletion || child.subagentStatus == .NEEDS_REVIEW) {
                states.append(.COMPLETED_DOT)
            }
        }
        return prioritizeActivity(states)
    }

    public func projectActivityState(_ projectId: String) -> ActivityIndicatorState {
        let projectSessions = state.sessions.filter { $0.projectId == projectId && !$0.isArchived && $0.parentSessionId == nil }
        return prioritizeActivity(projectSessions.map { sessionActivityState($0) })
    }

    public func allProjectsActivityState() -> ActivityIndicatorState {
        prioritizeActivity(state.projects.map { projectActivityState($0.id) })
    }

    public func isSessionOrChildRunning(_ session: ChatSession) -> Bool {
        session.isRunning
            || subagentsForParent(session.id).contains { $0.isRunning || $0.subagentStatus == .RUNNING }
    }

    public func displaySessionUpdatedAt(
        _ session: ChatSession,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
    ) -> String {
        BotTimeFormat.formatSessionSidebarTime(
            session,
            isRunning: isSessionOrChildRunning(session),
            nowMs: nowMs
        )
    }

    public func displayBotConversationLastTime(
        _ conv: BotConversation,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
    ) -> String {
        BotTimeFormat.formatBotConversationTime(conv, nowMs: nowMs)
    }

    public func currentSessionModelConfig(sessionIdOverride: String? = nil) -> SessionModelConfig {
        if sessionIdOverride == nil && state.chatSubPage == .PROJECT_OVERVIEW && state.viewingProjectId != nil {
            return SessionModelConfig(
                providerName: state.defaultProviderName,
                modelName: state.defaultModelName,
                reasoningEffort: state.defaultReasoningEffort,
                permission: state.defaultModelPermission,
                fastMode: state.defaultFastMode,
                planMode: state.defaultPlanMode,
                multiAgentMode: state.defaultMultiAgentMode
            )
        }
        let target: ChatSession? = if let sid = sessionIdOverride {
            state.sessions.first { $0.id == sid }
        } else {
            activeSession()
        }
        guard let target else {
            return SessionModelConfig(
                providerName: state.defaultProviderName,
                modelName: state.defaultModelName,
                reasoningEffort: state.defaultReasoningEffort,
                permission: state.defaultModelPermission,
                fastMode: state.defaultFastMode,
                planMode: state.defaultPlanMode,
                multiAgentMode: state.defaultMultiAgentMode
            )
        }
        return SessionModelConfig(
            providerName: target.providerName,
            modelName: target.modelName,
            reasoningEffort: target.reasoningEffort,
            permission: target.permission,
            fastMode: target.fastMode,
            planMode: target.planMode,
            multiAgentMode: target.multiAgentMode
        )
    }

    public func getSessionIsolationMode(_ sessionId: String) -> WorkspaceIsolationMode {
        state.sessionIsolationOverrides[sessionId] ?? state.defaultWorkspaceIsolation
    }

    public func setSessionIsolationMode(_ sessionId: String, mode: WorkspaceIsolationMode) {
        commit { s in
            s.sessionIsolationOverrides[sessionId] = mode
        }
    }

    private var useNativeTokenEstimator: Bool {
        !inMemory || liveDaemonURL != nil || isDaemonConnected
    }

    private func estimateMessageTokensMemoized(_ msg: ChatMessage, useNative: Bool) -> Int {
        if let cached = messageTokenCache[msg.id],
           cached.useNative == useNative,
           cached.attachCount == msg.attachments.count,
           cached.text == msg.text,
           cached.codeSnippet == msg.codeSnippet {
            return cached.tokens
        }
        let tokens: Int
        if useNative {
            let textTok = NativeComputeKernel.estimateTokens(msg.text)
            let codeTok = msg.codeSnippet.map { NativeComputeKernel.estimateTokens($0) } ?? 0
            tokens = textTok + codeTok + msg.attachments.count * 1200 + 64
        } else {
            tokens = msg.text.count * 6 + (msg.codeSnippet?.count ?? 0) * 8 + msg.attachments.count * 1200 + 1650
        }
        if messageTokenCache.count >= 2048 {
            messageTokenCache.removeAll(keepingCapacity: true)
        }
        messageTokenCache[msg.id] = CachedMessageTokens(
            text: msg.text,
            codeSnippet: msg.codeSnippet,
            attachCount: msg.attachments.count,
            useNative: useNative,
            tokens: tokens
        )
        return tokens
    }

    public func computeContextBreakdown(
        session: ChatSession,
        draftText: String = "",
        stagedAttachmentCount: Int = 0
    ) -> ContextWindowBreakdown {
        let opt = modelOptionFor(providerName: session.providerName, modelName: session.modelName)
        let maxTokens = opt?.contextWindowTokens ?? 200_000
        let systemAndProjectTokens = session.projectId != nil ? 14_400 : 2_600
        let subagentOverhead = subagentsForParent(session.id).count * 850
        let useNative = useNativeTokenEstimator
        var rawHistory = subagentOverhead
        for msg in session.messages {
            rawHistory += estimateMessageTokensMemoized(msg, useNative: useNative)
        }
        let minHistory = session.messages.isEmpty ? 0 : (useNative ? 120 : 600)
        let historyTokens = max(minHistory, rawHistory - session.compactedTokensSaved)
        let trimmed = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
        let textTokens = trimmed.isEmpty ? 0 : (useNative ? NativeComputeKernel.estimateTokens(trimmed) : max(4, trimmed.count * 2))
        let draftTokens = textTokens + max(0, stagedAttachmentCount) * 1200
        let usedTokens = min(maxTokens, systemAndProjectTokens + historyTokens + draftTokens)
        return ContextWindowBreakdown(
            systemAndProjectTokens: systemAndProjectTokens,
            historyTokens: historyTokens,
            draftTokens: draftTokens,
            usedTokens: usedTokens,
            maxTokens: maxTokens
        )
    }

    public func computeActiveContextBreakdown(
        draftText: String = "",
        stagedAttachmentCount: Int = 0,
        targetSessionId: String? = nil
    ) -> ContextWindowBreakdown {
        if targetSessionId == nil && state.chatSubPage == .PROJECT_OVERVIEW,
           let projId = state.viewingProjectId {
            let opt = modelOptionFor(providerName: state.defaultProviderName, modelName: state.defaultModelName)
            let maxTokens = opt?.contextWindowTokens ?? 200_000
            let systemAndProjectTokens = 14_400
            let attCount = stagedAttachmentCount > 0
                ? stagedAttachmentCount
                : (state.projectAttachments[projId]?.count ?? 0)
            let trimmed = draftText.trimmingCharacters(in: .whitespacesAndNewlines)
            let textTokens = trimmed.isEmpty ? 0 : (useNativeTokenEstimator ? NativeComputeKernel.estimateTokens(trimmed) : max(4, trimmed.count * 2))
            let draftTokens = textTokens + attCount * 1200
            return ContextWindowBreakdown(
                systemAndProjectTokens: systemAndProjectTokens,
                historyTokens: 0,
                draftTokens: draftTokens,
                usedTokens: min(maxTokens, systemAndProjectTokens + draftTokens),
                maxTokens: maxTokens
            )
        }
        let target = targetSessionId.flatMap { id in state.sessions.first { $0.id == id } } ?? activeSession()
        guard let target else {
            return ContextWindowBreakdown(systemAndProjectTokens: 2600, historyTokens: 0, draftTokens: 0, usedTokens: 2600, maxTokens: 200_000)
        }
        return computeContextBreakdown(session: target, draftText: draftText, stagedAttachmentCount: stagedAttachmentCount)
    }

    public func isProviderEnabled(_ provider: String) -> Bool {
        state.providerSubscriptions.first { $0.provider == provider }?.isEnabled ?? true
    }

    public func isProviderConfigured(_ provider: String) -> Bool {
        if let cfg = providerConfigs[provider],
           cfg.hasApiKey
            || !cfg.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            || !cfg.customModels.isEmpty {
            return true
        }
        return state.providerSubscriptions.contains { sub in
            sub.provider == provider
                && (sub.authenticated
                    || sub.hasApiKey
                    || !sub.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
    }

    /// Configured & enabled providers shown in the model selector popover (1:1 parity with Android & Linux).
    public func configuredProvidersForSelector(including activeProvider: String? = nil) -> [String] {
        var all = availableProviders
        for p in state.providerSubscriptions.map(\.provider) where !all.contains(p) {
            all.append(p)
        }
        let configured = all.filter { isProviderConfigured($0) }
        var result: [String]
        if configured.isEmpty {
            let enabledDefaults = SeedData.providers.filter { isProviderEnabled($0) }
            result = enabledDefaults.isEmpty ? SeedData.providers : enabledDefaults
        } else {
            let enabledConfigured = configured.filter { isProviderEnabled($0) }
            result = enabledConfigured.isEmpty ? configured : enabledConfigured
        }
        if let active = activeProvider?.trimmingCharacters(in: .whitespacesAndNewlines),
           !active.isEmpty,
           !result.contains(active),
           all.contains(active) {
            result.append(active)
        }
        return result
    }

    public func botById(_ botId: String) -> BotContact? {
        if botsByIdCache == nil {
            var map: [String: BotContact] = [:]
            map.reserveCapacity(state.bots.count)
            for b in state.bots where map[b.id] == nil {
                map[b.id] = b
            }
            botsByIdCache = map
        }
        return botsByIdCache?[botId]
    }

    public func hostById(_ hostId: String) -> ConnectedDevice? {
        state.connectedDevices.first { $0.id == hostId } ?? state.connectedDevices.first
    }

    public func hostByIdExact(_ hostId: String) -> ConnectedDevice? {
        state.connectedDevices.first { $0.id == hostId }
    }

    public func currentHostId() -> String {
        state.connectedDevices.first { $0.isCurrent }?.id ?? state.connectedDevices.first?.id ?? ""
    }

    public func conversationDisplayName(_ conv: BotConversation) -> String {
        let primary = state.bots.first { $0.id == conv.botId }
        if conv.kind == .GROUP {
            let clean = conv.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return clean.isEmpty ? "\(primary?.name ?? "多联系人") 协同群" : clean
        }
        let multiForSame = state.botConversations.filter { $0.kind != .GROUP && $0.botId == conv.botId }.count > 1
        if (conv.hasCustomTitle || multiForSame) && !conv.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return conv.title
        }
        if let name = primary?.name, !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return name
        }
        if !conv.hasCustomTitle && (conv.title == "幕僚长总控" || conv.title == "幕僚长 · 总控") {
            return "幕僚长"
        }
        return conv.title
    }

    private func activeMessages(of conv: BotConversation) -> [BotChatBubble] {
        if conv.kind == .GROUP, let tid = conv.activeTopicId {
            return conv.topics.first { $0.id == tid }?.messages ?? conv.messages
        }
        if conv.kind != .GROUP, let sid = conv.activeSideChatId {
            return conv.sideChats.first { $0.id == sid }?.messages ?? conv.messages
        }
        return conv.messages
    }

    private func updateActiveMessages(
        of conv: BotConversation,
        transform: ([BotChatBubble]) -> [BotChatBubble]
    ) -> BotConversation {
        var copy = conv
        if copy.kind == .GROUP, let tid = copy.activeTopicId,
           let idx = copy.topics.firstIndex(where: { $0.id == tid }) {
            copy.topics[idx].messages = transform(copy.topics[idx].messages)
        } else if copy.kind != .GROUP, let sid = copy.activeSideChatId,
                  let idx = copy.sideChats.firstIndex(where: { $0.id == sid }) {
            copy.sideChats[idx].messages = transform(copy.sideChats[idx].messages)
        } else {
            copy.messages = transform(copy.messages)
        }
        return copy
    }

    public func activeBotMessages(_ conv: BotConversation) -> [BotChatBubble] {
        activeMessages(of: conv)
    }

    public func currentBotDraft(_ conv: BotConversation) -> String {
        if conv.kind == .GROUP, let tid = conv.activeTopicId {
            return conv.topics.first { $0.id == tid }?.draftText ?? conv.draftText
        }
        if conv.kind != .GROUP, let sid = conv.activeSideChatId {
            return conv.sideChats.first { $0.id == sid }?.draftText ?? conv.draftText
        }
        return conv.draftText
    }

    public func botPreviewText(_ conv: BotConversation) -> String {
        var msgs = activeMessages(of: conv).filter { !$0.isContextResetMarker }
        if msgs.isEmpty {
            let mainMsgs = conv.messages.filter { !$0.isContextResetMarker }
            if !mainMsgs.isEmpty {
                msgs = mainMsgs
            } else if conv.kind == .GROUP {
                msgs = conv.topics.reversed().first(where: { $0.messages.contains { !$0.isContextResetMarker } })?.messages.filter { !$0.isContextResetMarker } ?? []
            } else {
                msgs = conv.sideChats.reversed().first(where: { $0.messages.contains { !$0.isContextResetMarker } })?.messages.filter { !$0.isContextResetMarker } ?? []
            }
        }
        guard let last = msgs.last else { return "开始对话" }
        if last.deliveryStatus == .REPLYING && last.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if let act = last.activityLabel, !act.isEmpty { return act }
            if let prev = msgs.dropLast().last {
                let prevText = botBubblePreviewText(prev, maxChars: 240)
                if !prevText.isEmpty { return prevText }
            }
            return "正在输入…"
        }
        if let fw = last.forwardRecord { return "[聊天记录] \(fw.title)" }
        if let app = last.approvalCard, app.decision == .PENDING { return app.title }
        if let tk = last.takeoverCard, !tk.isResolved { return tk.title }
        if let q = last.questionCard, q.selectedOption == nil { return q.question }
        return botBubblePreviewText(last, maxChars: 240)
    }

    public func botBubblePreviewText(_ bubble: BotChatBubble, maxChars: Int = 240) -> String {
        if let fw = bubble.forwardRecord { return "[聊天记录] \(fw.title)" }
        let stripped = stripMiloRefContext(bubble.text)
        let prefixWindow = max(maxChars * 3, 4_096)
        let boundedPrefix = stripped.count > prefixWindow ? String(stripped.prefix(prefixWindow)) : stripped
        let plain = sanitizeRunawayMarkdownURLs(boundedPrefix)
            .replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: "`", with: "")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if !plain.isEmpty {
            return plain.count > maxChars ? String(plain.prefix(maxChars)) : plain
        }
        return botBubblePlainText(bubble)
    }

    public func botBubbleSenderName(conv: BotConversation, bubble: BotChatBubble) -> String {
        if bubble.isFromUser { return "我" }
        let b = bubble.speakerBotId.flatMap { botById($0) } ?? botById(conv.botId)
        return b?.name ?? "助手"
    }

    public func botBubblePlainText(_ bubble: BotChatBubble) -> String {
        if let fw = bubble.forwardRecord { return "[聊天记录] \(fw.title)" }
        let plain = NotificationTextSanitizer.stripMarkdownForNotification(sanitizeRunawayMarkdownURLs(stripMiloRefContext(bubble.text)))
        if !plain.isEmpty { return plain }
        if let app = bubble.approvalCard { return "[审批] \(app.title)" }
        if let q = bubble.questionCard { return "[待确认] \(q.question)" }
        if let tk = bubble.takeoverCard { return "[需接管] \(tk.title)" }
        if let diff = bubble.runDiffCard { return "[代码变更] \(diff.summary)" }
        if !bubble.attachments.isEmpty {
            return bubble.attachments.map { "[\($0.kind.localizedLabel)] \($0.name)" }.joined(separator: "、")
        }
        return "消息"
    }

    public func botForwardRecordTitle(_ conv: BotConversation) -> String {
        conv.kind == .GROUP
            ? "群聊「\(conversationDisplayName(conv))」的聊天记录"
            : "我和\(conversationDisplayName(conv))的聊天记录"
    }

    @discardableResult
    private static func clearGroupSessionOverrides(_ conv: inout BotConversation) -> Bool {
        guard conv.kind == .GROUP else { return false }
        var changed = false
        if conv.sessionProviderOverride != nil {
            conv.sessionProviderOverride = nil
            changed = true
        }
        if conv.sessionModelOverride != nil {
            conv.sessionModelOverride = nil
            changed = true
        }
        if conv.sessionEffortOverride != nil {
            conv.sessionEffortOverride = nil
            changed = true
        }
        if conv.sessionPermissionOverride != nil {
            conv.sessionPermissionOverride = nil
            changed = true
        }
        if conv.sessionFastModeOverride != nil {
            conv.sessionFastModeOverride = nil
            changed = true
        }
        return changed
    }

    public func currentBotConversationModelConfig(_ conversationId: String) -> SessionModelConfig {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }) else {
            return currentSessionModelConfig()
        }
        let bot = botById(conv.botId)
        let allowOverride = conv.kind != .GROUP
        let model = (allowOverride ? conv.sessionModelOverride : nil) ?? bot?.model ?? state.defaultModelName
        let provider = (allowOverride ? conv.sessionProviderOverride : nil)
            ?? modelOptionFor(providerName: bot?.providerName ?? state.defaultProviderName, modelName: model)?.provider
            ?? bot?.providerName
            ?? state.defaultProviderName
        let effort = coerceEffortForModel(
            providerName: provider,
            modelName: model,
            requested: (allowOverride ? conv.sessionEffortOverride : nil) ?? bot?.effort ?? state.defaultReasoningEffort
        )
        let permission = (allowOverride ? conv.sessionPermissionOverride : nil) ?? bot?.permission ?? .APPROVAL
        let fastMode = (allowOverride ? conv.sessionFastModeOverride : nil) ?? bot?.fastMode ?? false
        return SessionModelConfig(
            providerName: provider,
            modelName: model,
            reasoningEffort: effort,
            permission: permission,
            fastMode: fastMode,
            planMode: false,
            multiAgentMode: false
        )
    }

    private func bubbleMatchesHistoryQuery(_ bubble: BotChatBubble, q: String, previewText: String, senderName: String, extras: [String?]) -> Bool {
        if bubble.text.lowercased().contains(q)
            || previewText.lowercased().contains(q)
            || senderName.lowercased().contains(q) {
            return true
        }
        if extras.compactMap({ $0 }).contains(where: { $0.lowercased().contains(q) }) {
            return true
        }
        if bubble.attachments.contains(where: { $0.name.lowercased().contains(q) }) {
            return true
        }
        if let app = bubble.approvalCard,
           app.title.lowercased().contains(q) || app.commandPreview.lowercased().contains(q) || app.riskLabel.lowercased().contains(q) {
            return true
        }
        if let qCard = bubble.questionCard,
           qCard.question.lowercased().contains(q) || qCard.options.contains(where: { $0.lowercased().contains(q) }) {
            return true
        }
        if let tk = bubble.takeoverCard,
           tk.title.lowercased().contains(q) || tk.detail.lowercased().contains(q) {
            return true
        }
        if let diff = bubble.runDiffCard,
           diff.summary.lowercased().contains(q) || diff.files.contains(where: { $0.path.lowercased().contains(q) || $0.diffSnippet.lowercased().contains(q) }) {
            return true
        }
        if let fw = bubble.forwardRecord,
           fw.title.lowercased().contains(q) || fw.lines.contains(where: { $0.lowercased().contains(q) }) {
            return true
        }
        if bubble.processSteps.contains(where: { $0.title.lowercased().contains(q) || $0.command.lowercased().contains(q) }) {
            return true
        }
        return false
    }

    public func sortedBotConversations(
        filter: BotListFilter? = nil,
        query: String? = nil
    ) -> [BotConversation] {
        let activeFilter = filter ?? state.botListFilter
        let q = (query ?? state.botSearchQuery).trimmingCharacters(in: .whitespacesAndNewlines)
        let curHost = currentHostId()

        let filtered = state.botConversations.filter { conv in
            let deviceMatch = state.showOtherDevices
                || conv.hostId == curHost
                || (conv.kind == .GROUP && conv.memberBotIds.contains { botById($0)?.hostId == curHost })
            guard deviceMatch else { return false }

            let filterMatch: Bool = switch activeFilter {
            case .ALL, .BY_HOST: true
            case .ACTION_NEEDED:
                conv.runState != .IDLE
                    || conv.unreadCount > 0
            case .GROUPS:
                conv.kind == .GROUP
            }
            guard filterMatch else { return false }

            if q.isEmpty { return true }
            let primary = botById(conv.botId)
            let hostName = hostByIdExact(conv.hostId)?.name ?? ""
            let memberNames = conv.memberBotIds.compactMap { botById($0)?.name }.joined(separator: " ")
            let draft = currentBotDraft(conv)
            return FuzzyMatcher.score(query: q, candidate: conv.title) > 0
                || (primary != nil && (
                    FuzzyMatcher.score(query: q, candidate: primary!.name) > 0
                    || FuzzyMatcher.score(query: q, candidate: primary!.handle) > 0
                    || FuzzyMatcher.score(query: q, candidate: primary!.roleTag) > 0
                ))
                || (!hostName.isEmpty && FuzzyMatcher.score(query: q, candidate: hostName) > 0)
                || (!memberNames.isEmpty && FuzzyMatcher.score(query: q, candidate: memberNames) > 0)
                || (!draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && FuzzyMatcher.score(query: q, candidate: draft) > 0)
                || FuzzyMatcher.score(query: q, candidate: botPreviewText(conv)) > 0
        }

        func stateTier(_ st: BotRunState) -> Int {
            switch st {
            case .APPROVAL_PAUSED, .TAKEOVER_REQUIRED, .QUESTION_PENDING: return 4
            case .RUNNING: return 3
            case .SCHEDULED_WATCH: return 2
            case .IDLE: return 1
            }
        }

        return filtered.sorted { a, b in
            if activeFilter == .BY_HOST && a.hostId != b.hostId {
                if a.hostId == curHost { return true }
                if b.hostId == curHost { return false }
                let nameA = hostByIdExact(a.hostId)?.name ?? a.hostId
                let nameB = hostByIdExact(b.hostId)?.name ?? b.hostId
                if nameA != nameB { return nameA < nameB }
                return a.hostId < b.hostId
            }
            if a.isPinned != b.isPinned { return a.isPinned }
            let tierA = stateTier(a.runState)
            let tierB = stateTier(b.runState)
            if tierA != tierB { return tierA > tierB }
            let unreadA = a.unreadCount > 0
            let unreadB = b.unreadCount > 0
            if unreadA != unreadB { return unreadA }
            if a.queuedPrompts.count != b.queuedPrompts.count {
                return a.queuedPrompts.count > b.queuedPrompts.count
            }
            return a.orderSeq > b.orderSeq
        }
    }

    public func filteredBotContacts(query: String? = nil) -> [BotContact] {
        let q = (query ?? state.botSearchQuery).trimmingCharacters(in: .whitespacesAndNewlines)
        let curHost = currentHostId()
        let list = state.bots.filter { state.showOtherDevices || $0.hostId == curHost }
        if q.isEmpty {
            return list.sorted {
                let k1 = PinyinIndexer.sortKey($0.name)
                let k2 = PinyinIndexer.sortKey($1.name)
                return k1 == k2 ? $0.name < $1.name : k1 < k2
            }
        }
        return list.compactMap { bot -> (BotContact, Int)? in
            let hostName = hostByIdExact(bot.hostId)?.name ?? ""
            let best = max(
                FuzzyMatcher.score(query: q, candidate: bot.name),
                FuzzyMatcher.score(query: q, candidate: bot.handle),
                FuzzyMatcher.score(query: q, candidate: bot.roleTag),
                FuzzyMatcher.score(query: q, candidate: bot.skills.joined(separator: " ")),
                hostName.isEmpty ? 0 : FuzzyMatcher.score(query: q, candidate: hostName)
            )
            return best > 0 ? (bot, best) : nil
        }
        .sorted { $0.1 != $1.1 ? $0.1 > $1.1 : PinyinIndexer.sortKey($0.0.name) < PinyinIndexer.sortKey($1.0.name) }
        .map(\.0)
    }

    public func conversationsForBot(_ botId: String) -> [BotConversation] {
        state.botConversations
            .filter { $0.botId == botId || ($0.kind == .GROUP && $0.memberBotIds.contains(botId)) }
            .sorted { $0.orderSeq > $1.orderSeq }
    }

    public func queryBotChatHistory(
        botId: String,
        query: String = "",
        filter: BotHistoryFilter = .ALL,
        scopeConversationId: String? = nil,
        scopeBucketId: String? = nil,
        onlyMainBucket: Bool = false
    ) -> [BotChatHistoryItem] {
        guard let bot = botById(botId) else { return [] }
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        var items: [(item: BotChatHistoryItem, seq: Int, idx: Int)] = []

        for conv in conversationsForBot(botId) {
            if let sid = scopeConversationId, conv.id != sid { continue }
            let convTitle = conversationDisplayName(conv)
            let isGroup = conv.kind == .GROUP
            let buckets: [(id: String?, title: String?, msgs: [BotChatBubble])]
            if isGroup && !conv.topics.isEmpty {
                buckets = conv.topics.map { ($0.id, $0.title, $0.messages) }
            } else if !isGroup {
                buckets = [(nil, "主聊", conv.messages)] + conv.sideChats.map { ($0.id, $0.title, $0.messages) }
            } else {
                buckets = [(nil, nil, conv.messages)]
            }

            for bucket in buckets {
                if !isGroup && onlyMainBucket && bucket.id != nil { continue }
                if let bId = scopeBucketId, bucket.id != bId { continue }
                for (idx, bubble) in bucket.msgs.enumerated() {
                    if bubble.isContextResetMarker { continue }
                    if filter == .MEDIA && !bubble.attachments.contains(where: { $0.kind == .IMAGE || $0.kind == .CAMERA_PHOTO || $0.kind == .VIDEO }) { continue }
                    if filter == .FILES && !bubble.attachments.contains(where: { $0.kind == .FILE }) { continue }
                    if filter == .CODE && bubble.runDiffCard == nil && !bubble.text.contains("```") && bubble.processSteps.isEmpty { continue }
                    if isGroup {
                        let rel = bubble.speakerBotId == botId
                            || (bubble.isFromUser && (bubble.text.contains("@\(bot.name)") || bubble.text.lowercased().contains(bot.handle.lowercased())))
                        if !rel { continue }
                    }
                    let speaker = bubble.isFromUser ? nil : (bubble.speakerBotId.flatMap { botById($0) } ?? botById(conv.botId))
                    let senderName = bubble.isFromUser ? "我" : (speaker?.name ?? bot.name)
                    let previewText = botBubblePlainText(bubble)
                    if !q.isEmpty && !bubbleMatchesHistoryQuery(bubble, q: q, previewText: previewText, senderName: senderName, extras: [convTitle, bucket.title]) {
                        continue
                    }
                    items.append((
                        BotChatHistoryItem(
                            conversationId: conv.id,
                            conversationTitle: convTitle,
                            isGroupConversation: isGroup,
                            topicId: bucket.id,
                            topicTitle: bucket.title,
                            bubble: bubble,
                            senderName: senderName,
                            speakerBot: speaker,
                            previewText: previewText
                        ),
                        conv.orderSeq,
                        idx
                    ))
                }
            }
        }
        return items.sorted {
            if $0.item.bubble.createdAtMs != $1.item.bubble.createdAtMs {
                return $0.item.bubble.createdAtMs > $1.item.bubble.createdAtMs
            }
            if $0.seq != $1.seq { return $0.seq > $1.seq }
            return $0.idx > $1.idx
        }.map(\.item)
    }

    public func queryGroupChatHistory(
        conversationId: String,
        query: String = "",
        filter: BotHistoryFilter = .ALL,
        topicId: String? = nil
    ) -> [BotChatHistoryItem] {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId && $0.kind == .GROUP }) else { return [] }
        let convTitle = conversationDisplayName(conv)
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let buckets: [(id: String?, title: String?, msgs: [BotChatBubble])] = conv.topics.isEmpty
            ? [(nil, nil, conv.messages)]
            : conv.topics.filter { topicId == nil || $0.id == topicId }.map { ($0.id, $0.title, $0.messages) }

        var items: [(item: BotChatHistoryItem, idx: Int)] = []
        for bucket in buckets {
            for (idx, bubble) in bucket.msgs.enumerated() {
                if bubble.isContextResetMarker { continue }
                if filter == .MEDIA && !bubble.attachments.contains(where: { $0.kind == .IMAGE || $0.kind == .CAMERA_PHOTO || $0.kind == .VIDEO }) { continue }
                if filter == .FILES && !bubble.attachments.contains(where: { $0.kind == .FILE }) { continue }
                if filter == .CODE && bubble.runDiffCard == nil && !bubble.text.contains("```") && bubble.processSteps.isEmpty { continue }
                let speaker = bubble.isFromUser ? nil : (bubble.speakerBotId.flatMap { botById($0) } ?? botById(conv.botId))
                let senderName = bubble.isFromUser ? "我" : (speaker?.name ?? "助手")
                let previewText = botBubblePlainText(bubble)
                if !q.isEmpty && !bubbleMatchesHistoryQuery(bubble, q: q, previewText: previewText, senderName: senderName, extras: [bucket.title]) {
                    continue
                }
                items.append((
                    BotChatHistoryItem(
                        conversationId: conv.id,
                        conversationTitle: convTitle,
                        isGroupConversation: true,
                        topicId: bucket.id,
                        topicTitle: bucket.title,
                        bubble: bubble,
                        senderName: senderName,
                        speakerBot: speaker,
                        previewText: previewText
                    ),
                    idx
                ))
            }
        }
        return items.sorted {
            if $0.item.bubble.createdAtMs != $1.item.bubble.createdAtMs {
                return $0.item.bubble.createdAtMs > $1.item.bubble.createdAtMs
            }
            return $0.idx > $1.idx
        }.map(\.item)
    }

    private static let recentSearchesKey = "milo_desktop_recent_searches_v1"
    private static let maxRecentSearches = 8
    private static let maxStudioArtworks = 200
    public static let dedicatedTabFeatureTargets: Set<String> = [
        "feat_projects",
        "feat_chief",
        "feat_scheduled_tasks",
        "feat_miniprograms"
    ]
    private static let studioArtPaletteHex = [
        "#3B82F6", "#8B5CF6", "#10B981", "#F59E0B", "#EC4899", "#06B6D4"
    ]

    public func recordRecentSearch(_ raw: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        var next = recentSearches.filter { $0.caseInsensitiveCompare(trimmed) != .orderedSame }
        next.insert(trimmed, at: 0)
        if next.count > Self.maxRecentSearches {
            next = Array(next.prefix(Self.maxRecentSearches))
        }
        recentSearches = next
        if !inMemory {
            UserDefaults.standard.set(next, forKey: Self.recentSearchesKey)
        }
    }

    public func removeRecentSearch(_ raw: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let next = recentSearches.filter { $0.caseInsensitiveCompare(trimmed) != .orderedSame }
        recentSearches = next
        if !inMemory {
            UserDefaults.standard.set(next, forKey: Self.recentSearchesKey)
        }
    }

    public func clearRecentSearches() {
        recentSearches = []
        if !inMemory {
            UserDefaults.standard.removeObject(forKey: Self.recentSearchesKey)
        }
    }

    public func setPendingInChatSearch(sessionId: String, query: String) {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            pendingInChatSearchQuery = nil
            pendingInChatSearchSessionId = nil
            return
        }
        pendingInChatSearchSessionId = sessionId
        pendingInChatSearchQuery = trimmed
    }

    public func consumePendingInChatSearchQuery(forSessionId sessionId: String? = nil) -> String? {
        guard let q = pendingInChatSearchQuery?.trimmingCharacters(in: .whitespacesAndNewlines), !q.isEmpty else {
            pendingInChatSearchQuery = nil
            pendingInChatSearchSessionId = nil
            return nil
        }
        if let targetSid = pendingInChatSearchSessionId, let sid = sessionId, targetSid != sid {
            if !state.sessions.contains(where: { $0.id == targetSid }) {
                pendingInChatSearchQuery = nil
                pendingInChatSearchSessionId = nil
            }
            return nil
        }
        pendingInChatSearchQuery = nil
        pendingInChatSearchSessionId = nil
        return q
    }

    public func recordStudioArtworkLocal(_ item: StudioArtworkItem) {
        let normId = item.id.trimmingCharacters(in: .whitespacesAndNewlines)
        let normDl = (item.downloadPath ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let normLocal = (item.localImagePath ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        var next = studioArtworks.filter { existing in
            if !normId.isEmpty && existing.id == normId { return false }
            if !normDl.isEmpty && (existing.downloadPath ?? "").trimmingCharacters(in: .whitespacesAndNewlines) == normDl { return false }
            if !normLocal.isEmpty && (existing.localImagePath ?? "").trimmingCharacters(in: .whitespacesAndNewlines) == normLocal { return false }
            return true
        }
        next.insert(item, at: 0)
        if next.count > Self.maxStudioArtworks {
            next = Array(next.prefix(Self.maxStudioArtworks))
        }
        studioArtworks = next
    }

    private func studioArtworkItem(from wire: WireStudioArtwork, existing: StudioArtworkItem?, fallbackIndex: Int) -> StudioArtworkItem {
        let dl = wire.downloadPath.trimmingCharacters(in: .whitespacesAndNewlines)
        let lp = (wire.localPath ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedLocal: String? = {
            if let existingPath = existing?.localImagePath, !existingPath.isEmpty, FileManager.default.fileExists(atPath: existingPath) {
                return existingPath
            }
            if !lp.isEmpty { return lp }
            return existing?.localImagePath
        }()
        let accent = existing?.accentHex ?? Self.studioArtPaletteHex[fallbackIndex % Self.studioArtPaletteHex.count]
        let createdLabel: String = {
            if wire.createdAtMs > 0 {
                return BotTimeFormat.separatorLabel(timestampMs: wire.createdAtMs, fallback: "刚刚")
            }
            return existing?.createdAt ?? "刚刚"
        }()
        return StudioArtworkItem(
            id: wire.id.isEmpty ? "art_\(wire.createdAtMs)_\(fallbackIndex)" : wire.id,
            prompt: wire.prompt.isEmpty ? wire.fileName : wire.prompt,
            styleLabel: wire.style.isEmpty ? L("默认", "Default") : wire.style,
            aspectLabel: wire.ratio.isEmpty ? "1:1" : wire.ratio,
            accentHex: accent,
            createdAt: createdLabel,
            localImagePath: resolvedLocal,
            downloadPath: dl.isEmpty ? existing?.downloadPath : dl,
            providerUsed: (wire.providerUsed?.isEmpty == false) ? wire.providerUsed : existing?.providerUsed,
            createdAtMs: wire.createdAtMs > 0 ? wire.createdAtMs : (existing?.createdAtMs ?? 0)
        )
    }

    internal func replaceRemoteStudioArtworks(_ list: [WireStudioArtwork]) {
        let existingById = Dictionary(uniqueKeysWithValues: studioArtworks.map { ($0.id, $0) })
        let existingByDl = Dictionary(
            studioArtworks.compactMap { item -> (String, StudioArtworkItem)? in
                let dl = (item.downloadPath ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                return dl.isEmpty ? nil : (dl, item)
            },
            uniquingKeysWith: { first, _ in first }
        )
        var mapped: [StudioArtworkItem] = []
        var seen = Set<String>()
        for (idx, w) in list.enumerated() {
            let dl = w.downloadPath.trimmingCharacters(in: .whitespacesAndNewlines)
            let key = !dl.isEmpty ? dl : w.id
            if !key.isEmpty && !seen.insert(key).inserted { continue }
            let existing = existingById[w.id] ?? (!dl.isEmpty ? existingByDl[dl] : nil)
            mapped.append(studioArtworkItem(from: w, existing: existing, fallbackIndex: idx))
        }
        mapped.sort { $0.createdAtMs > $1.createdAtMs }
        if mapped.count > Self.maxStudioArtworks {
            mapped = Array(mapped.prefix(Self.maxStudioArtworks))
        }
        studioArtworks = mapped
    }

    internal func mergeRemoteStudioArtwork(_ wire: WireStudioArtwork) {
        let dl = wire.downloadPath.trimmingCharacters(in: .whitespacesAndNewlines)
        let existing = studioArtworks.first { item in
            item.id == wire.id || (!dl.isEmpty && (item.downloadPath ?? "").trimmingCharacters(in: .whitespacesAndNewlines) == dl)
        }
        let item = studioArtworkItem(from: wire, existing: existing, fallbackIndex: studioArtworks.count)
        recordStudioArtworkLocal(item)
    }

    public func openFeatureTile(_ tile: PinnableTile) {
        if tile.kind == .PROJECT {
            openProjectOverview(tile.targetId, fromProjectsHub: false)
            return
        }
        switch tile.targetId {
        case "feat_projects":
            openProjectsHub()
            return
        case "feat_scheduled_tasks":
            openScheduledTasks()
            return
        case "feat_miniprograms":
            commit { s in
                s.activeDockId = SeedData.corePanelId
                s.activePanelSection = PanelSection.miniPrograms.rawValue
            }
            return
        case "feat_chief":
            if !openChiefConversation() {
                showToast(L("未找到幕僚长会话，请先在 Bot 页面创建", "Chief of Staff chat not found — create one in Bot first"))
            }
            return
        default:
            break
        }
        let dockId = "dock_\(tile.targetId)"
        if state.dockItems.contains(where: { $0.id == dockId }) {
            selectDockItem(dockId)
        } else {
            commit { s in
                s.activeDockId = SeedData.corePanelId
                s.activePanelSection = PanelSection.workspaces.rawValue
            }
            pendingPanelPreviewTileId = tile.targetId
        }
    }

    public func openDrawingStudioWithPrompt(_ prompt: String) {
        let clean = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        if !clean.isEmpty {
            studioStrings["ai_prompt"] = clean
        }
        let drawingTile = state.pinnableTiles.first { $0.kind == .FEATURE && $0.targetId == "feat_drawing" }
            ?? SeedData.defaultFeatureTiles.first { $0.targetId == "feat_drawing" }
        if let tile = drawingTile {
            openFeatureTile(tile)
        }
    }

    // MARK: - Unified 9-Category Global Search

    private static func isImageAttachment(_ att: ComposerAttachment) -> Bool {
        if att.kind == .IMAGE || att.kind == .CAMERA_PHOTO { return true }
        let mime = (att.mimeType ?? "").lowercased()
        if mime.hasPrefix("image/") { return true }
        let ext = URL(fileURLWithPath: att.name).pathExtension.lowercased()
        return ["png", "jpg", "jpeg", "webp", "gif", "heic", "heif", "bmp", "svg"].contains(ext)
    }

    private static func fileExtensionBadge(for name: String, kind: AttachmentKind? = nil, mime: String? = nil) -> String {
        let ext = URL(fileURLWithPath: name).pathExtension.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if !ext.isEmpty && ext.count <= 6 { return ext }
        if kind == .VIDEO || (mime ?? "").lowercased().hasPrefix("video/") { return "VIDEO" }
        if (mime ?? "").lowercased().hasPrefix("audio/") { return "AUDIO" }
        return "FILE"
    }

    private static func normalizedMediaDedupKey(remotePath: String?, localPath: String?, fallbackId: String) -> String {
        let rp = (remotePath ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !rp.isEmpty { return "remote:\(rp.lowercased())" }
        let lp = (localPath ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !lp.isEmpty { return "local:\(lp.lowercased())" }
        return "id:\(fallbackId)"
    }

    private static func searchSnippet(in rawText: String, query: String, radius: Int = 26) -> String {
        let clean = rawText
            .replacingOccurrences(of: "\r\n", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return "" }
        guard !query.isEmpty, let range = clean.range(of: query, options: [.caseInsensitive, .diacriticInsensitive]) else {
            return clean.count > 72 ? String(clean.prefix(72)) + "…" : clean
        }
        let startOffset = max(0, clean.distance(from: clean.startIndex, to: range.lowerBound) - radius)
        let startIdx = clean.index(clean.startIndex, offsetBy: startOffset)
        let remaining = clean.distance(from: startIdx, to: clean.endIndex)
        let endIdx = clean.index(startIdx, offsetBy: min(remaining, 84))
        var snippet = String(clean[startIdx..<endIdx]).trimmingCharacters(in: .whitespacesAndNewlines)
        if startOffset > 0 { snippet = "…" + snippet }
        if endIdx < clean.endIndex { snippet += "…" }
        return snippet
    }

    private static func pinyinInitials(for text: String) -> String {
        guard !text.isEmpty, text.count <= 48 else { return "" }
        guard text.unicodeScalars.contains(where: { (0x4E00...0x9FFF).contains($0.value) }) else { return "" }
        guard let latin = text.applyingTransform(.toLatin, reverse: false)?
            .applyingTransform(.stripDiacritics, reverse: false)?
            .lowercased() else { return "" }
        var out = ""
        for token in latin.split(whereSeparator: { !$0.isLetter && !$0.isNumber }) {
            if let first = token.first {
                out.append(first)
            }
        }
        return out
    }

    private static func matchesSearchQuery(_ q: String, candidate: String, allowFuzzy: Bool = false) -> Bool {
        guard !q.isEmpty else { return true }
        guard !candidate.isEmpty else { return false }
        if candidate.range(of: q, options: [.caseInsensitive, .diacriticInsensitive]) != nil {
            return true
        }
        if allowFuzzy {
            if q.count <= 24 && candidate.count <= 64 && FuzzyMatcher.score(query: q, candidate: candidate) > 0 {
                return true
            }
            if q.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }) {
                let initials = pinyinInitials(for: candidate)
                if !initials.isEmpty && initials.contains(q.lowercased()) {
                    return true
                }
            }
        }
        return false
    }

    private func searchBotConversationTitle(_ conv: BotConversation) -> String {
        let trimmed = conv.title.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        if let bot = state.bots.first(where: { $0.id == conv.botId }) {
            return bot.name
        }
        return L("Bot 对话", "Bot Chat")
    }

    private static func cadenceSearchText(_ cadence: TaskRepeatCadence) -> String {
        switch cadence {
        case .DAILY: return "每天 daily"
        case .WEEKDAYS: return "工作日 weekdays"
        case .WEEKLY: return "每周 weekly"
        case .FOUR_HOURS: return "每 4 小时 4 hours"
        case .ONCE: return "单次 once"
        }
    }

    public func searchWorkspace(
        query: String,
        category: SearchCategory = .ALL,
        filters: SearchFilterOptions = SearchFilterOptions()
    ) -> WorkspaceSearchResult {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let curHost = currentHostId()
        let taskSessionIds = Set(state.scheduledTasks.map(\.sessionId))
        let botById = Dictionary(uniqueKeysWithValues: state.bots.map { ($0.id, $0) })

        // 1. CHATS
        var sessions: [ChatSession] = []
        var sessionSnippets: [String: String] = [:]
        if category == .ALL || category == .CHATS {
            for sess in state.sessions {
                let isEmptyPlaceholder = sess.messages.isEmpty && sess.draftText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                if isEmptyPlaceholder && taskSessionIds.contains(sess.id) { continue }
                if sess.parentSessionId != nil { continue }
                if sess.isArchived && !filters.includeArchivedChats { continue }
                if isEmptyPlaceholder && sess.title == "新对话" { continue }

                if q.isEmpty {
                    sessions.append(sess)
                    if let last = sess.messages.last(where: { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) {
                        sessionSnippets[sess.id] = Self.searchSnippet(in: last.text, query: "")
                    }
                    continue
                }

                let titleHit = Self.matchesSearchQuery(q, candidate: sess.title, allowFuzzy: true)
                let draftHit = Self.matchesSearchQuery(q, candidate: sess.draftText, allowFuzzy: false)
                var bodySnippet: String? = nil
                for msg in sess.messages.reversed() {
                    if Self.matchesSearchQuery(q, candidate: msg.text, allowFuzzy: false) {
                        bodySnippet = Self.searchSnippet(in: msg.text, query: q)
                        break
                    }
                    if let code = msg.codeSnippet, Self.matchesSearchQuery(q, candidate: code, allowFuzzy: false) {
                        bodySnippet = Self.searchSnippet(in: code, query: q)
                        break
                    }
                    if let att = msg.attachments.first(where: { Self.matchesSearchQuery(q, candidate: $0.name, allowFuzzy: true) }) {
                        bodySnippet = L("附件：\(att.name)", "Attachment: \(att.name)")
                        break
                    }
                }
                if titleHit || draftHit || bodySnippet != nil {
                    sessions.append(sess)
                    if let snip = bodySnippet {
                        sessionSnippets[sess.id] = snip
                    } else if draftHit {
                        sessionSnippets[sess.id] = Self.searchSnippet(in: sess.draftText, query: q)
                    } else if let last = sess.messages.last(where: { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) {
                        sessionSnippets[sess.id] = Self.searchSnippet(in: last.text, query: "")
                    }
                }
            }
            sessions.sort { lhs, rhs in
                if lhs.isPinned != rhs.isPinned { return lhs.isPinned }
                if lhs.isArchived != rhs.isArchived { return !lhs.isArchived }
                return false
            }
        }

        // 2. BOTS (contacts + conversation messages across main, group topics, and direct sideChats)
        var bots: [BotContact] = []
        var botMessages: [SearchBotMessageHit] = []
        if category == .ALL || category == .BOTS {
            if filters.botScope != .MESSAGES_ONLY {
                bots = state.bots.filter { bot in
                    (state.showOtherDevices || bot.hostId == curHost) && (
                        q.isEmpty
                            || Self.matchesSearchQuery(q, candidate: bot.name, allowFuzzy: true)
                            || Self.matchesSearchQuery(q, candidate: bot.handle, allowFuzzy: true)
                            || Self.matchesSearchQuery(q, candidate: bot.roleTag, allowFuzzy: true)
                            || Self.matchesSearchQuery(q, candidate: bot.skills.joined(separator: " "), allowFuzzy: false)
                    )
                }
            }
            if filters.botScope != .CONTACTS_ONLY {
                let visibleConvs = state.botConversations.filter { state.showOtherDevices || $0.hostId == curHost }
                for conv in visibleConvs {
                    let convTitle = searchBotConversationTitle(conv)
                    let isGroup = conv.kind == .GROUP
                    func scanBubbles(
                        _ bubbles: [BotChatBubble],
                        topicId: String?,
                        topicTitle: String?,
                        sideChatId: String?,
                        sideChatTitle: String?
                    ) {
                        for bubble in bubbles {
                            if bubble.isContextResetMarker { continue }
                            let speakerBot = bubble.speakerBotId.flatMap { botById[$0] } ?? (!isGroup ? botById[conv.botId] : nil)
                            let senderName = bubble.isFromUser ? L("我", "Me") : (speakerBot?.name ?? convTitle)
                            let forwardCombined = bubble.forwardRecord.map { rec in
                                ([rec.title] + rec.lines).joined(separator: " ")
                            } ?? ""
                            let attNames = bubble.attachments.map(\.name).joined(separator: " ")

                            var matchedText: String? = nil
                            if q.isEmpty {
                                if !bubble.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                    matchedText = Self.searchSnippet(in: bubble.text, query: "")
                                }
                            } else if Self.matchesSearchQuery(q, candidate: bubble.text, allowFuzzy: false) {
                                matchedText = Self.searchSnippet(in: bubble.text, query: q)
                            } else if !forwardCombined.isEmpty && Self.matchesSearchQuery(q, candidate: forwardCombined, allowFuzzy: false) {
                                matchedText = Self.searchSnippet(in: forwardCombined, query: q)
                            } else if !attNames.isEmpty && Self.matchesSearchQuery(q, candidate: attNames, allowFuzzy: true) {
                                matchedText = L("附件：\(attNames)", "Attachment: \(attNames)")
                            } else if let tt = topicTitle, Self.matchesSearchQuery(q, candidate: tt, allowFuzzy: true), !bubble.text.isEmpty {
                                matchedText = Self.searchSnippet(in: bubble.text, query: "")
                            } else if let st = sideChatTitle, Self.matchesSearchQuery(q, candidate: st, allowFuzzy: true), !bubble.text.isEmpty {
                                matchedText = Self.searchSnippet(in: bubble.text, query: "")
                            } else if Self.matchesSearchQuery(q, candidate: senderName, allowFuzzy: true) && !bubble.text.isEmpty {
                                matchedText = Self.searchSnippet(in: bubble.text, query: "")
                            }

                            if let snippet = matchedText, !snippet.isEmpty {
                                botMessages.append(SearchBotMessageHit(
                                    id: "bm_\(conv.id)_\(topicId ?? sideChatId ?? "main")_\(bubble.id)",
                                    conversationId: conv.id,
                                    conversationTitle: convTitle,
                                    isGroup: isGroup,
                                    topicId: topicId,
                                    topicTitle: topicTitle,
                                    sideChatId: sideChatId,
                                    sideChatTitle: sideChatTitle,
                                    bubbleId: bubble.id,
                                    senderName: senderName,
                                    speakerBot: bubble.isFromUser ? nil : speakerBot,
                                    snippet: snippet,
                                    timestamp: bubble.timestamp,
                                    createdAtMs: bubble.createdAtMs
                                ))
                            }
                        }
                    }

                    scanBubbles(conv.messages, topicId: nil, topicTitle: nil, sideChatId: nil, sideChatTitle: nil)
                    for topic in conv.topics {
                        scanBubbles(topic.messages, topicId: topic.id, topicTitle: topic.title, sideChatId: nil, sideChatTitle: nil)
                    }
                    for side in conv.sideChats {
                        scanBubbles(side.messages, topicId: nil, topicTitle: nil, sideChatId: side.id, sideChatTitle: side.title)
                    }
                }
                botMessages.sort { $0.createdAtMs > $1.createdAtMs }
                if botMessages.count > 40 {
                    botMessages = Array(botMessages.prefix(40))
                }
            }
        }

        // 3. IMAGES (studioArtworks + chat & Bot image attachments, deduplicated cleanly)
        var images: [SearchImageHit] = []
        if category == .ALL || category == .IMAGES {
            var seenImgKeys = Set<String>()
            if filters.imageScope != .CONVERSATION_ONLY {
                for art in studioArtworks {
                    let hay = [art.prompt, art.styleLabel, art.aspectLabel, art.providerUsed ?? "", art.localImagePath ?? ""].joined(separator: " ")
                    if q.isEmpty || Self.matchesSearchQuery(q, candidate: hay, allowFuzzy: true) {
                        let key = Self.normalizedMediaDedupKey(remotePath: art.downloadPath, localPath: art.localImagePath, fallbackId: art.id)
                        if seenImgKeys.insert(key).inserted {
                            let fileName = (art.localImagePath.map { URL(fileURLWithPath: $0).lastPathComponent } ?? "")
                            images.append(SearchImageHit(
                                id: "img_art_\(art.id)",
                                title: art.prompt.isEmpty ? L("AI 绘画作品", "AI Artwork") : art.prompt,
                                subtitle: "\(art.styleLabel) · \(art.aspectLabel)",
                                source: .STUDIO_ARTWORK,
                                fileName: fileName.isEmpty ? "artwork_\(art.id).png" : fileName,
                                localPath: art.localImagePath,
                                remotePath: art.downloadPath,
                                createdAtMs: art.createdAtMs
                            ))
                        }
                    }
                }
            }
            if filters.imageScope != .STUDIO_ONLY {
                for sess in state.sessions {
                    if sess.parentSessionId != nil { continue }
                    if sess.isArchived && !filters.includeArchivedChats { continue }
                    for (mIdx, msg) in sess.messages.enumerated() {
                        for att in msg.attachments where Self.isImageAttachment(att) {
                            let hay = "\(att.name) \(sess.title) \(msg.text)"
                            if q.isEmpty || Self.matchesSearchQuery(q, candidate: att.name, allowFuzzy: true)
                                || Self.matchesSearchQuery(q, candidate: sess.title, allowFuzzy: true)
                                || Self.matchesSearchQuery(q, candidate: hay, allowFuzzy: false) {
                                let key = Self.normalizedMediaDedupKey(remotePath: att.remotePath, localPath: att.uriString, fallbackId: "\(sess.id)_\(msg.id)_\(att.id)")
                                if seenImgKeys.insert(key).inserted {
                                    images.append(SearchImageHit(
                                        id: "img_chat_\(sess.id)_\(msg.id)_\(att.id)",
                                        title: att.name.isEmpty ? L("聊天图片", "Chat Image") : att.name,
                                        subtitle: sess.title,
                                        source: .CHAT_ATTACHMENT,
                                        fileName: att.name,
                                        localPath: att.uriString,
                                        remotePath: att.remotePath,
                                        sessionId: sess.id,
                                        createdAtMs: BotTimeFormat.parseLabelToMillis(msg.timestamp) + Int64(mIdx)
                                    ))
                                }
                            }
                        }
                    }
                }
                let visibleConvs = state.botConversations.filter { state.showOtherDevices || $0.hostId == curHost }
                for conv in visibleConvs {
                    let convTitle = searchBotConversationTitle(conv)
                    func scanImgBubbles(_ bubbles: [BotChatBubble], topicId: String?) {
                        for bubble in bubbles {
                            for att in bubble.attachments where Self.isImageAttachment(att) {
                                let hay = "\(att.name) \(convTitle) \(bubble.text)"
                                if q.isEmpty || Self.matchesSearchQuery(q, candidate: att.name, allowFuzzy: true)
                                    || Self.matchesSearchQuery(q, candidate: convTitle, allowFuzzy: true)
                                    || Self.matchesSearchQuery(q, candidate: hay, allowFuzzy: false) {
                                    let key = Self.normalizedMediaDedupKey(remotePath: att.remotePath, localPath: att.uriString, fallbackId: "\(conv.id)_\(bubble.id)_\(att.id)")
                                    if seenImgKeys.insert(key).inserted {
                                        images.append(SearchImageHit(
                                            id: "img_bot_\(conv.id)_\(bubble.id)_\(att.id)",
                                            title: att.name.isEmpty ? L("Bot 图片", "Bot Image") : att.name,
                                            subtitle: convTitle,
                                            source: .BOT_ATTACHMENT,
                                            fileName: att.name,
                                            localPath: att.uriString,
                                            remotePath: att.remotePath,
                                            botConversationId: conv.id,
                                            botTopicId: topicId,
                                            botBubbleId: bubble.id,
                                            createdAtMs: bubble.createdAtMs
                                        ))
                                    }
                                }
                            }
                        }
                    }
                    scanImgBubbles(conv.messages, topicId: nil)
                    for topic in conv.topics { scanImgBubbles(topic.messages, topicId: topic.id) }
                    for side in conv.sideChats { scanImgBubbles(side.messages, topicId: side.id) }
                }
            }
            images.sort { $0.createdAtMs > $1.createdAtMs }
        }

        // 4. DOCUMENTS (non-image chat & Bot attachments + runDiffCard files)
        var documents: [SearchDocumentHit] = []
        if category == .ALL || category == .DOCUMENTS {
            var seenDocKeys = Set<String>()
            for sess in state.sessions {
                if sess.parentSessionId != nil { continue }
                if sess.isArchived && !filters.includeArchivedChats { continue }
                for (mIdx, msg) in sess.messages.enumerated() {
                    let msgMs = BotTimeFormat.parseLabelToMillis(msg.timestamp) + Int64(mIdx)
                    for att in msg.attachments where !Self.isImageAttachment(att) {
                        if q.isEmpty || Self.matchesSearchQuery(q, candidate: att.name, allowFuzzy: true)
                            || Self.matchesSearchQuery(q, candidate: sess.title, allowFuzzy: true)
                            || Self.matchesSearchQuery(q, candidate: att.mimeType ?? "", allowFuzzy: false) {
                            let key = Self.normalizedMediaDedupKey(remotePath: att.remotePath, localPath: att.uriString, fallbackId: "doc_chat_\(sess.id)_\(msg.id)_\(att.id)")
                            if seenDocKeys.insert(key).inserted {
                                documents.append(SearchDocumentHit(
                                    id: "doc_chat_\(sess.id)_\(msg.id)_\(att.id)",
                                    title: att.name,
                                    subtitle: sess.title,
                                    extensionBadge: Self.fileExtensionBadge(for: att.name, kind: att.kind, mime: att.mimeType),
                                    localPath: att.uriString,
                                    remotePath: att.remotePath,
                                    sessionId: sess.id,
                                    createdAtMs: msgMs
                                ))
                            }
                        }
                    }
                    if let diff = msg.runDiffCard {
                        for df in diff.files {
                            let fileName = URL(fileURLWithPath: df.path).lastPathComponent
                            if q.isEmpty || Self.matchesSearchQuery(q, candidate: df.path, allowFuzzy: true)
                                || Self.matchesSearchQuery(q, candidate: fileName, allowFuzzy: true)
                                || Self.matchesSearchQuery(q, candidate: df.diffSnippet, allowFuzzy: false) {
                                let key = "diff:\(sess.id):\(df.path.lowercased())"
                                if seenDocKeys.insert(key).inserted {
                                    documents.append(SearchDocumentHit(
                                        id: "doc_diff_chat_\(sess.id)_\(msg.id)_\(df.path)",
                                        title: fileName.isEmpty ? df.path : fileName,
                                        subtitle: "\(sess.title) · +\(df.additions) -\(df.deletions)",
                                        extensionBadge: Self.fileExtensionBadge(for: df.path),
                                        diffPath: df.path,
                                        sessionId: sess.id,
                                        createdAtMs: msgMs
                                    ))
                                }
                            }
                        }
                    }
                }
            }
            let visibleConvs = state.botConversations.filter { state.showOtherDevices || $0.hostId == curHost }
            for conv in visibleConvs {
                let convTitle = searchBotConversationTitle(conv)
                func scanDocBubbles(_ bubbles: [BotChatBubble], topicId: String?) {
                    for bubble in bubbles {
                        for att in bubble.attachments where !Self.isImageAttachment(att) {
                            if q.isEmpty || Self.matchesSearchQuery(q, candidate: att.name, allowFuzzy: true)
                                || Self.matchesSearchQuery(q, candidate: convTitle, allowFuzzy: true)
                                || Self.matchesSearchQuery(q, candidate: att.mimeType ?? "", allowFuzzy: false) {
                                let key = Self.normalizedMediaDedupKey(remotePath: att.remotePath, localPath: att.uriString, fallbackId: "doc_bot_\(conv.id)_\(bubble.id)_\(att.id)")
                                if seenDocKeys.insert(key).inserted {
                                    documents.append(SearchDocumentHit(
                                        id: "doc_bot_\(conv.id)_\(bubble.id)_\(att.id)",
                                        title: att.name,
                                        subtitle: convTitle,
                                        extensionBadge: Self.fileExtensionBadge(for: att.name, kind: att.kind, mime: att.mimeType),
                                        localPath: att.uriString,
                                        remotePath: att.remotePath,
                                        botConversationId: conv.id,
                                        botTopicId: topicId,
                                        botBubbleId: bubble.id,
                                        createdAtMs: bubble.createdAtMs
                                    ))
                                }
                            }
                        }
                        if let diff = bubble.runDiffCard {
                            for df in diff.files {
                                let fileName = URL(fileURLWithPath: df.path).lastPathComponent
                                if q.isEmpty || Self.matchesSearchQuery(q, candidate: df.path, allowFuzzy: true)
                                    || Self.matchesSearchQuery(q, candidate: fileName, allowFuzzy: true)
                                    || Self.matchesSearchQuery(q, candidate: df.diffSnippet, allowFuzzy: false) {
                                    let key = "diff_bot:\(conv.id):\(df.path.lowercased())"
                                    if seenDocKeys.insert(key).inserted {
                                        documents.append(SearchDocumentHit(
                                            id: "doc_diff_bot_\(conv.id)_\(bubble.id)_\(df.path)",
                                            title: fileName.isEmpty ? df.path : fileName,
                                            subtitle: "\(convTitle) · +\(df.additions) -\(df.deletions)",
                                            extensionBadge: Self.fileExtensionBadge(for: df.path),
                                            diffPath: df.path,
                                            botConversationId: conv.id,
                                            botTopicId: topicId,
                                            botBubbleId: bubble.id,
                                            createdAtMs: bubble.createdAtMs
                                        ))
                                    }
                                }
                            }
                        }
                    }
                }
                scanDocBubbles(conv.messages, topicId: nil)
                for topic in conv.topics { scanDocBubbles(topic.messages, topicId: topic.id) }
                for side in conv.sideChats { scanDocBubbles(side.messages, topicId: side.id) }
            }
            documents.sort { $0.createdAtMs > $1.createdAtMs }
        }

        // 5. PROJECTS
        let projects: [ProjectItem] = (category == .ALL || category == .PROJECTS)
            ? state.projects.filter { p in
                q.isEmpty
                    || Self.matchesSearchQuery(q, candidate: p.name, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: p.subtitle, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: p.branch, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: p.workspacePath, allowFuzzy: false)
            }.sorted { $0.isPinned && !$1.isPinned }
            : []

        // 6. TASKS
        let tasks: [ScheduledTaskItem] = (category == .ALL || category == .TASKS)
            ? state.scheduledTasks.filter { t in
                q.isEmpty
                    || Self.matchesSearchQuery(q, candidate: t.title, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: t.prompt, allowFuzzy: false)
                    || Self.matchesSearchQuery(q, candidate: Self.cadenceSearchText(t.cadence), allowFuzzy: false)
                    || Self.matchesSearchQuery(q, candidate: t.timeLabel, allowFuzzy: false)
                    || Self.matchesSearchQuery(q, candidate: t.modelName, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: t.nextRunLabel, allowFuzzy: false)
            }
            : []

        // 7. MINI_PROGRAMS
        let miniPrograms: [MiniProgramItem] = (category == .ALL || category == .MINI_PROGRAMS)
            ? state.miniPrograms.filter { mp in
                q.isEmpty
                    || Self.matchesSearchQuery(q, candidate: mp.name, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: localizedMiniProgramName(mp), allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: mp.category, allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: localizedMiniProgramCategory(mp.category), allowFuzzy: true)
                    || Self.matchesSearchQuery(q, candidate: mp.summary, allowFuzzy: false)
                    || Self.matchesSearchQuery(q, candidate: localizedMiniProgramSummary(mp), allowFuzzy: false)
            }
            : []

        // 8. TOOLS (studio features excluding the 4 items with dedicated tabs + plugins)
        var tools: [SearchToolHit] = []
        if category == .ALL || category == .TOOLS {
            if filters.toolScope != .ENABLED_PLUGINS_ONLY {
                let featureTiles = state.pinnableTiles.filter { tile in
                    tile.kind == .FEATURE && !Self.dedicatedTabFeatureTargets.contains(tile.targetId)
                }
                for tile in featureTiles {
                    let locTitle = localizedPanelTileTitle(tile)
                    if q.isEmpty
                        || Self.matchesSearchQuery(q, candidate: tile.title, allowFuzzy: true)
                        || Self.matchesSearchQuery(q, candidate: locTitle, allowFuzzy: true)
                        || Self.matchesSearchQuery(q, candidate: tile.subtitle, allowFuzzy: false)
                        || Self.matchesSearchQuery(q, candidate: tile.badge, allowFuzzy: true) {
                        tools.append(SearchToolHit(
                            id: "tool_studio_\(tile.targetId)",
                            kind: .STUDIO,
                            title: locTitle,
                            subtitle: MiloL10n.localize(tile.subtitle),
                            badge: L("工具", "Studio"),
                            icon: tile.icon,
                            accentHex: tile.accentColor,
                            tile: tile,
                            plugin: nil
                        ))
                    }
                }
            }
            if filters.toolScope != .STUDIOS_ONLY {
                for pl in state.plugins {
                    if filters.toolScope == .ENABLED_PLUGINS_ONLY && !pl.isEnabled { continue }
                    let locName = localizedPluginName(pl)
                    let locCat = localizedPluginCategory(pl.category)
                    let locDesc = localizedPluginDescription(pl)
                    if q.isEmpty
                        || Self.matchesSearchQuery(q, candidate: pl.name, allowFuzzy: true)
                        || Self.matchesSearchQuery(q, candidate: locName, allowFuzzy: true)
                        || Self.matchesSearchQuery(q, candidate: pl.category, allowFuzzy: true)
                        || Self.matchesSearchQuery(q, candidate: locCat, allowFuzzy: true)
                        || Self.matchesSearchQuery(q, candidate: pl.description, allowFuzzy: false)
                        || Self.matchesSearchQuery(q, candidate: locDesc, allowFuzzy: false) {
                        tools.append(SearchToolHit(
                            id: "tool_plugin_\(pl.id)",
                            kind: .PLUGIN,
                            title: locName,
                            subtitle: locDesc,
                            badge: pl.isEnabled ? L("已启用", "Enabled") : L("插件", "Plugin"),
                            icon: .PLUGIN,
                            accentHex: pl.accentColor,
                            tile: nil,
                            plugin: pl
                        ))
                    }
                }
            }
        }

        return WorkspaceSearchResult(
            projects: projects,
            scheduledTasks: tasks,
            sessions: sessions,
            sessionSnippets: sessionSnippets,
            bots: bots,
            botMessages: botMessages,
            images: images,
            documents: documents,
            miniPrograms: miniPrograms,
            tools: tools
        )
    }

    public func recentMediaAndFiles(limit: Int = 8) -> [RecentMediaCardItem] {
        let imgRes = searchWorkspace(query: "", category: .IMAGES)
        let docRes = searchWorkspace(query: "", category: .DOCUMENTS)
        var cards: [RecentMediaCardItem] = []
        for img in imgRes.images.prefix(limit) {
            cards.append(RecentMediaCardItem(
                id: "rm_\(img.id)",
                title: img.title,
                subtitle: img.subtitle,
                isImage: true,
                badge: img.source.label,
                localPath: img.localPath,
                remotePath: img.remotePath,
                createdAtMs: img.createdAtMs,
                imageHit: img,
                documentHit: nil
            ))
        }
        for doc in docRes.documents.prefix(limit) {
            cards.append(RecentMediaCardItem(
                id: "rm_\(doc.id)",
                title: doc.title,
                subtitle: doc.subtitle,
                isImage: false,
                badge: doc.extensionBadge,
                localPath: doc.localPath,
                remotePath: doc.remotePath,
                createdAtMs: doc.createdAtMs,
                imageHit: nil,
                documentHit: doc
            ))
        }
        cards.sort { $0.createdAtMs > $1.createdAtMs }
        return Array(cards.prefix(limit))
    }

    public func archivedSessions() -> [ChatSession] {
        state.sessions.filter { sess in
            sess.isArchived && (sess.parentSessionId == nil || !state.sessions.contains { $0.id == sess.parentSessionId && $0.isArchived })
        }
    }

    public func boundSessionForTask(_ task: ScheduledTaskItem) -> ChatSession? {
        state.sessions.first { $0.id == task.sessionId && !$0.isArchived }
    }

    public func scheduledTasksForSession(_ sessionId: String) -> [ScheduledTaskItem] {
        if scheduledTasksBySessionCache == nil {
            var map: [String: [ScheduledTaskItem]] = [:]
            for t in state.scheduledTasks {
                map[t.sessionId, default: []].append(t)
            }
            scheduledTasksBySessionCache = map
        }
        return scheduledTasksBySessionCache?[sessionId] ?? []
    }

    public func isTilePinned(_ tile: PinnableTile) -> Bool {
        state.dockItems.contains { $0.id == "dock_\(tile.targetId)" }
    }

    public func canDeleteBot(_ botId: String) -> Bool {
        botId != "bot_chief" && state.bots.count > 1 && state.bots.contains { $0.id == botId }
    }

    public func localCacheSizeLabel() -> String {
        if state.localCacheBytes <= 0 { return "0 MB" }
        if state.localCacheBytes < 1_048_576 {
            return "\(max(1, state.localCacheBytes / 1024)) KB"
        }
        return String(format: "%.1f MB", Double(state.localCacheBytes) / 1_048_576.0)
    }

    // MARK: - Shell Navigation

    public func toggleSidebar() { commit { $0.sidebarOpen.toggle() } }
    public func setSidebarOpen(_ open: Bool) { commit { $0.sidebarOpen = open } }

    public func toggleRightPane(_ tab: RightInspectorTab? = nil) {
        commit { s in
            if let tab, !s.rightPaneOpen || s.rightInspectorTab != tab {
                s.rightPaneOpen = true
                s.rightInspectorTab = tab
            } else {
                s.rightPaneOpen.toggle()
            }
        }
    }

    public func setRightPaneOpen(_ open: Bool, tab: RightInspectorTab? = nil) {
        commit { s in
            s.rightPaneOpen = open
            if let tab { s.rightInspectorTab = tab }
        }
    }

    public func setRightInspectorTab(_ tab: RightInspectorTab) {
        commit { s in
            s.rightInspectorTab = tab
            s.rightPaneOpen = true
        }
    }

    private func dismissCompetingSheets(in s: inout AppState) {
        showCreateProjectSheet = false
        createProjectMoveSessionId = nil
        scheduleSheetOpen = false
        scheduleSheetTask = nil
        scheduleSheetDefaultSessionId = nil
        s.settingsOpen = false
        s.settingsSubRoute = .NONE
        s.settingsEditingProjectId = nil
        s.searchModalOpen = false
        s.pairHostModalOpen = false
        s.activeMiniProgram = nil
    }

    public func openCreateProjectSheet(moveSessionId: String? = nil) {
        commit { s in
            dismissCompetingSheets(in: &s)
        }
        createProjectMoveSessionId = moveSessionId
        showCreateProjectSheet = true
    }

    public func openScheduleSheet(task: ScheduledTaskItem? = nil, defaultSessionId: String? = nil) {
        commit { s in
            dismissCompetingSheets(in: &s)
        }
        scheduleSheetTask = task
        scheduleSheetDefaultSessionId = defaultSessionId
        scheduleSheetOpen = true
    }

    public func openSettings(_ category: SettingsCategory = .APPEARANCE) {
        commit { s in
            dismissCompetingSheets(in: &s)
            s.settingsOpen = true
            s.settingsCategory = category
            s.settingsSubRoute = .NONE
            s.settingsEditingProjectId = nil
        }
    }

    public func closeSettings() {
        commit { s in
            s.settingsOpen = false
            s.settingsSubRoute = .NONE
            s.settingsEditingProjectId = nil
        }
        markActiveVisibleTargetsReadIfNeeded()
    }

    public func setSettingsCategory(_ category: SettingsCategory) {
        commit { s in
            s.settingsCategory = category
            s.settingsSubRoute = .NONE
            s.settingsEditingProjectId = nil
        }
    }

    public func openSettingsSubRoute(_ subRoute: SettingsSubRoute) {
        commit { s in
            switch subRoute {
            case .WORKTREE_LOCATION, .PROJECT_DETAIL:
                s.settingsCategory = .PROJECT_MANAGEMENT
            case .DEFAULT_MODEL, .DEFAULT_PERMISSION:
                s.settingsCategory = .EXECUTION
            case .ARCHIVED_SESSIONS:
                s.settingsCategory = .DATA_STORAGE
            case .NONE:
                break
            }
            s.settingsSubRoute = subRoute
            if subRoute != .PROJECT_DETAIL {
                s.settingsEditingProjectId = nil
            }
        }
    }

    @discardableResult
    public func popSettingsSubRoute() -> Bool {
        guard state.settingsSubRoute != .NONE || state.settingsEditingProjectId != nil else { return false }
        commit { s in
            s.settingsSubRoute = .NONE
            s.settingsEditingProjectId = nil
        }
        return true
    }

    public func openSettingsProjectDetail(_ projectId: String) {
        commit { s in
            dismissCompetingSheets(in: &s)
            s.settingsOpen = true
            s.settingsCategory = .PROJECT_MANAGEMENT
            s.settingsSubRoute = .PROJECT_DETAIL
            s.settingsEditingProjectId = projectId
        }
    }

    public func setSearchModalOpen(_ open: Bool) {
        commit { s in
            if open {
                dismissCompetingSheets(in: &s)
            }
            s.searchModalOpen = open
        }
        if !open {
            markActiveVisibleTargetsReadIfNeeded()
        }
    }

    public func setPairHostModalOpen(_ open: Bool) {
        commit { s in
            if open {
                dismissCompetingSheets(in: &s)
            }
            s.pairHostModalOpen = open
        }
        if !open {
            markActiveVisibleTargetsReadIfNeeded()
        }
    }

    public func setActivePanelSection(_ section: String) {
        let normalized = PanelSection(rawSection: section)
        panelNavResetSeq += 1
        commit { s in
            s.activePanelSection = normalized.rawValue
            let inPanel = s.activeDockId == SeedData.corePanelId
                || s.activeDockId == "dock_feat_miniprograms"
                || s.dockItems.contains { $0.id == s.activeDockId && $0.kind == .PINNED_PANEL_SECTION }
            if inPanel {
                let pinnedDockId = "dock_panel_\(normalized.rawValue)"
                if s.dockItems.contains(where: { $0.id == pinnedDockId }) {
                    s.activeDockId = pinnedDockId
                } else if normalized == .miniPrograms,
                          s.dockItems.contains(where: { $0.id == "dock_feat_miniprograms" }) {
                    s.activeDockId = "dock_feat_miniprograms"
                } else {
                    s.activeDockId = SeedData.corePanelId
                }
            }
        }
    }

    public func openPanelSection(_ section: PanelSection) {
        panelNavResetSeq += 1
        commit { s in
            s.activeMiniProgram = nil
            s.activePanelSection = section.rawValue
            let pinnedDockId = "dock_panel_\(section.rawValue)"
            if s.dockItems.contains(where: { $0.id == pinnedDockId }) {
                s.activeDockId = pinnedDockId
            } else {
                s.activeDockId = SeedData.corePanelId
            }
        }
    }

    public func reorderDockItem(fromId: String, toId: String) {
        guard fromId != toId else { return }
        commit { s in
            let coreKinds: Set<DockItemKind> = [.CORE_CHAT, .CORE_BOT, .CORE_PANEL]
            guard let fromIdx = s.dockItems.firstIndex(where: { $0.id == fromId && !coreKinds.contains($0.kind) }),
                  let toIdx = s.dockItems.firstIndex(where: { $0.id == toId && !coreKinds.contains($0.kind) }) else {
                return
            }
            let item = s.dockItems.remove(at: fromIdx)
            s.dockItems.insert(item, at: toIdx)
        }
    }

    public func selectDockItem(_ dockId: String) {
        guard let item = state.dockItems.first(where: { $0.id == dockId }) else { return }
        markActiveVisibleTargetsReadIfNeeded()
        if item.kind == .PINNED_PROJECT {
            openProjectOverview(item.targetId, fromProjectsHub: false, dockIdOverride: dockId)
            return
        }
        if item.kind == .PINNED_FEATURE {
            switch item.targetId {
            case "feat_projects":
                openProjectsHub()
                return
            case "feat_scheduled_tasks":
                openScheduledTasks()
                return
            case "feat_chief":
                _ = openChiefConversation()
                return
            default:
                break
            }
        }
        if dockId == SeedData.corePanelId || item.kind == .PINNED_PANEL_SECTION || item.targetId == "feat_miniprograms" {
            panelNavResetSeq += 1
        }
        if dockId == SeedData.coreChatId
            && (state.activeDockId != SeedData.coreChatId || state.chatSubPage != .CHAT || state.viewingProjectId != nil) {
            emptyGreetingRefreshSeq += 1
        }
        let firstVisibleBotConvId: String? = (dockId == SeedData.coreBotId)
            ? sortedBotConversations(filter: .ALL, query: "").first?.id
            : nil
        var activeBotMarkRead: (id: String, topicId: String?, sideChatId: String?)? = nil
        commit { s in
            s.activeDockId = dockId
            s.activeMiniProgram = nil
            if item.kind == .PINNED_PANEL_SECTION {
                s.activePanelSection = PanelSection(rawSection: item.targetId).rawValue
            } else if item.kind == .PINNED_FEATURE && item.targetId == "feat_miniprograms" {
                s.activePanelSection = PanelSection.miniPrograms.rawValue
            } else if dockId == SeedData.corePanelId {
                s.activePanelSection = "ALL"
            } else if dockId == SeedData.coreChatId {
                s.chatSubPage = .CHAT
                s.viewingProjectId = nil
            } else if dockId == SeedData.coreBotId {
                let visibleList = s.botConversations.filter { conv in
                    s.showOtherDevices
                        || conv.hostId == (s.connectedDevices.first(where: \.isCurrent)?.id ?? s.connectedDevices.first?.id ?? "")
                        || (conv.kind == .GROUP && conv.memberBotIds.contains { bid in
                            s.bots.first(where: { $0.id == bid })?.hostId == (s.connectedDevices.first(where: \.isCurrent)?.id ?? s.connectedDevices.first?.id ?? "")
                        })
                }
                if s.activeBotConversationId == nil || !visibleList.contains(where: { $0.id == s.activeBotConversationId }) {
                    s.activeBotConversationId = firstVisibleBotConvId ?? s.botConversations.first?.id
                }
                if s.botViewMode == .CHAT,
                   let activeBotId = s.activeBotConversationId,
                   let bi = s.botConversations.firstIndex(where: { $0.id == activeBotId }) {
                    var cleared = false
                    if s.botConversations[bi].unreadCount > 0 {
                        s.botConversations[bi].unreadCount = 0
                        cleared = true
                    }
                    var clearedTopic: String? = nil
                    var clearedSide: String? = nil
                    if s.botConversations[bi].kind == .GROUP,
                       let tid = s.botConversations[bi].activeTopicId,
                       let ti = s.botConversations[bi].topics.firstIndex(where: { $0.id == tid }) {
                        if s.botConversations[bi].topics[ti].hasUnread { cleared = true }
                        s.botConversations[bi].topics[ti].hasUnread = false
                        clearedTopic = tid
                    } else if let sid = s.botConversations[bi].activeSideChatId,
                              let si = s.botConversations[bi].sideChats.firstIndex(where: { $0.id == sid }) {
                        if s.botConversations[bi].sideChats[si].hasUnread { cleared = true }
                        s.botConversations[bi].sideChats[si].hasUnread = false
                        clearedSide = sid
                    }
                    let latestId = Self.latestBotConvBubbleId(s.botConversations[bi])
                    let advanced = !latestId.isEmpty && s.botConversations[bi].lastReadBubbleId != latestId
                    if !latestId.isEmpty {
                        s.botConversations[bi].lastReadBubbleId = latestId
                    }
                    if cleared || advanced {
                        activeBotMarkRead = (activeBotId, clearedTopic, clearedSide)
                    }
                }
            }
        }
        if let mr = activeBotMarkRead,
           let conv = state.botConversations.first(where: { $0.id == mr.id }) {
            recordBotConvReadWatermark(conv, topicId: mr.topicId, sideChatId: mr.sideChatId, pendingMarkRead: true)
            sendBotConvMarkRead(mr.id, topicId: mr.topicId, sideChatId: mr.sideChatId)
        }
    }

    public func openProjectsHub() {
        commit { s in
            s.activeDockId = SeedData.coreChatId
            s.chatSubPage = .PROJECTS_HUB
            s.viewingProjectId = nil
            s.returnToProjectsHubOnBack = true
        }
    }

    public func openScheduledTasks() {
        commit { s in
            s.activeDockId = SeedData.coreChatId
            s.chatSubPage = .SCHEDULED_TASKS
            s.viewingProjectId = nil
            s.returnToProjectsHubOnBack = false
        }
    }

    public func openProjectOverview(_ projectId: String, fromProjectsHub: Bool? = nil, dockIdOverride: String? = nil) {
        guard state.projects.contains(where: { $0.id == projectId }) else { return }
        let fromHub = fromProjectsHub ?? (state.chatSubPage == .PROJECTS_HUB)
        commit { s in
            let pinnedDockId = "dock_\(projectId)"
            if let dockIdOverride, s.dockItems.contains(where: { $0.id == dockIdOverride }) {
                s.activeDockId = dockIdOverride
            } else if s.dockItems.contains(where: { $0.id == pinnedDockId && $0.kind == .PINNED_PROJECT }),
                      s.activeDockId == pinnedDockId {
                s.activeDockId = pinnedDockId
            } else {
                s.activeDockId = SeedData.coreChatId
            }
            s.chatSubPage = .PROJECT_OVERVIEW
            s.viewingProjectId = projectId
            s.returnToProjectsHubOnBack = fromHub
        }
    }

    public func selectSession(_ sessionId: String, allowArchived: Bool = false) {
        selectSessionInternal(sessionId, recordHistory: true, allowArchived: allowArchived)
    }

    private func selectSessionInternal(_ sessionId: String, recordHistory: Bool, allowArchived: Bool = false) {
        guard let target = state.sessions.first(where: { $0.id == sessionId && (allowArchived || !$0.isArchived) }) else { return }
        let previousId = state.activeSessionId
        if recordHistory && !previousId.isEmpty && previousId != target.id {
            if sessionBackStack.last != previousId {
                sessionBackStack.append(previousId)
                if sessionBackStack.count > 30 {
                    sessionBackStack.removeFirst(sessionBackStack.count - 30)
                }
            }
            sessionForwardStack.removeAll()
        }
        var markedRead = false
        if (pendingInChatSearchQuery ?? "").isEmpty {
            chatEntryScrollSeq += 1
        }
        commit { s in
            s.activeDockId = SeedData.coreChatId
            s.chatSubPage = .CHAT
            s.viewingProjectId = nil
            s.activeSessionId = target.id
            explicitlyViewingArchivedSessionId = target.isArchived ? target.id : nil
            if target.projectId == nil && target.parentSessionId == nil && !target.isArchived {
                s.lastStandaloneSessionId = target.id
            }
            if let idx = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                let clearReview = s.sessions[idx].parentSessionId != nil && s.sessions[idx].subagentStatus == .NEEDS_REVIEW
                if s.sessions[idx].hasUnreadCompletion || clearReview {
                    markedRead = true
                }
                s.sessions[idx].hasUnreadCompletion = false
                if clearReview {
                    s.sessions[idx].subagentStatus = .COMPLETED
                }
            }
            if target.parentSessionId == nil {
                for i in s.sessions.indices where s.sessions[i].parentSessionId == sessionId
                    && !s.sessions[i].isArchived
                    && s.sessions[i].subagentStatus == .FAILED
                    && s.sessions[i].hasUnreadCompletion {
                    s.sessions[i].hasUnreadCompletion = false
                    markedRead = true
                }
            }
        }
        if markedRead && daemonClient.isConnected {
            struct MarkReadParams: Encodable, Sendable { let sessionId: String }
            daemonClient.fireRPC(method: "session.markRead", params: MarkReadParams(sessionId: sessionId))
        }
        MiloSystemNotificationCenter.shared.removeDeliveredWithPrefix("session:\(target.id)")
    }

    public func goBackSession() {
        while let prev = sessionBackStack.popLast() {
            if state.sessions.contains(where: { $0.id == prev && !$0.isArchived }) {
                let current = state.activeSessionId
                if !current.isEmpty && current != prev && sessionForwardStack.last != current {
                    sessionForwardStack.append(current)
                }
                selectSessionInternal(prev, recordHistory: false)
                return
            }
        }
    }

    public func goForwardSession() {
        while let next = sessionForwardStack.popLast() {
            if state.sessions.contains(where: { $0.id == next && !$0.isArchived }) {
                let current = state.activeSessionId
                if !current.isEmpty && current != next && sessionBackStack.last != current {
                    sessionBackStack.append(current)
                }
                selectSessionInternal(next, recordHistory: false)
                return
            }
        }
    }

    @discardableResult
    public func navigateBackWithinChatTab() -> Bool {
        if state.chatSubPage == .CHAT {
            let cur = activeSession()
            if let parent = parentSessionFor(cur) {
                selectSession(parent.id)
                return true
            }
            if let pid = cur?.projectId, state.projects.contains(where: { $0.id == pid }) {
                openProjectOverview(pid, fromProjectsHub: state.returnToProjectsHubOnBack)
                return true
            }
            return false
        }
        if state.chatSubPage == .PROJECT_OVERVIEW && state.returnToProjectsHubOnBack {
            openProjectsHub()
            return true
        }
        if let root = rootStandaloneSession() {
            selectSession(root.id)
        }
        return true
    }

    // MARK: - Daemon Sync Helpers

    private func syncSessionToDaemon(_ sessionId: String) {
        guard daemonClient.isConnected,
              let sess = state.sessions.first(where: { $0.id == sessionId }) else { return }
        daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: sess))
    }

    private func syncSessionsToDaemon<S: Sequence>(_ sessionIds: S) where S.Element == String {
        guard daemonClient.isConnected else { return }
        let idSet = Set(sessionIds)
        guard !idSet.isEmpty else { return }
        for sess in state.sessions where idSet.contains(sess.id) {
            daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: sess))
        }
    }

    private func syncProjectToDaemon(_ projectId: String) {
        guard daemonClient.isConnected,
              let proj = state.projects.first(where: { $0.id == projectId }) else { return }
        daemonClient.fireRPC(method: "project.update", params: WireProject(domain: proj))
    }

    private func syncScheduledTaskToDaemon(_ taskId: String) {
        guard daemonClient.isConnected,
              let task = state.scheduledTasks.first(where: { $0.id == taskId }) else { return }
        daemonClient.fireRPC(method: "schedule.upsert", params: WireScheduledTask(domain: task))
    }

    private func syncBotToDaemon(_ botId: String) {
        guard daemonClient.isConnected,
              let bot = state.bots.first(where: { $0.id == botId }) else { return }
        daemonClient.fireRPC(method: "bot.upsert", params: WireBotContact(domain: bot))
    }

    private func syncBotConversationToDaemon(_ conversationId: String) {
        guard daemonClient.isConnected,
              let conv = state.botConversations.first(where: { $0.id == conversationId }) else { return }
        daemonClient.fireRPC(method: "botConv.upsert", params: WireBotConversation(domain: conv))
    }

    internal struct BotConvReadWatermark: Codable, Equatable {
        var lastReadBubbleId: String = ""
        var seenReadSeq: Int64 = 0
        var pendingMarkRead: Bool = false
        var readScopeIds: [String] = []
    }

    private struct BotMarkReadRPCParams: Encodable, Sendable, Equatable {
        let conversationId: String
        let topicId: String?
        let sideChatId: String?
        let clearAllScopes: Bool
    }

    private struct BotSetUnreadRPCParams: Encodable, Sendable {
        let conversationId: String
        let unreadCount: Int
    }

    private var botReadWatermarksByHost: [String: [String: BotConvReadWatermark]] = [:]
    private var pendingBotMarkReads: [String: BotMarkReadRPCParams] = [:]

    private var activeWatermarkHostKey: String {
        let sid = (loadedWorkspaceHostId ?? selectedRemoteHostId ?? localHostId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return sid.isEmpty ? "local" : sid
    }

    internal var botReadWatermarks: [String: BotConvReadWatermark] {
        get { botReadWatermarksByHost[activeWatermarkHostKey] ?? [:] }
        set { botReadWatermarksByHost[activeWatermarkHostKey] = newValue }
    }

    private var botReadWatermarksURL: URL? {
        guard !inMemory, let base = effectiveStorageURL?.deletingLastPathComponent() else { return nil }
        return base.appendingPathComponent("bot_read_watermarks_v1.json")
    }

    private func loadBotReadWatermarks() {
        guard let url = botReadWatermarksURL,
              let data = try? Data(contentsOf: url) else {
            return
        }
        if let multiHost = try? JSONDecoder().decode([String: [String: BotConvReadWatermark]].self, from: data) {
            botReadWatermarksByHost = multiHost
        } else if let legacyFlat = try? JSONDecoder().decode([String: BotConvReadWatermark].self, from: data) {
            let hostKey = (localHostId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            botReadWatermarksByHost = [hostKey.isEmpty ? "local" : hostKey: legacyFlat]
        }
    }

    private func persistBotReadWatermarks() {
        guard let url = botReadWatermarksURL else { return }
        let snapshot = botReadWatermarksByHost
        Self.persistQueue.async {
            do {
                try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                let data = try JSONEncoder().encode(snapshot)
                try data.write(to: url, options: .atomic)
            } catch {
                // Best effort persistence
            }
        }
    }

    private func reconcileLoadedBotConversations() {
        guard !state.botConversations.isEmpty else { return }
        var markReads: [BotMarkReadRPCParams] = []
        commit { s in
            for i in s.botConversations.indices {
                s.botConversations[i] = reconcileIncomingBotConversation(
                    s.botConversations[i],
                    in: s,
                    markReadOut: &markReads
                )
            }
        }
    }

    internal static func latestBotConvBubbleId(_ conv: BotConversation) -> String {
        var bestKey = ""
        var bestMs = Int64.min
        func consider(_ msgs: [BotChatBubble]) {
            for b in msgs {
                if b.isContextResetMarker || b.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    continue
                }
                let key: String
                if b.deliveryStatus == .REPLYING {
                    if let ac = b.approvalCard, ac.decision == .PENDING {
                        key = "\(b.id):appr:\(ac.id)"
                    } else if let tc = b.takeoverCard, !tc.isResolved {
                        key = "\(b.id):takeover:\(tc.id)"
                    } else if let qc = b.questionCard, qc.selectedOption == nil {
                        key = "\(b.id):question:\(qc.id)"
                    } else {
                        continue
                    }
                } else {
                    if let tc = b.takeoverCard, !tc.isResolved {
                        key = "\(b.id):takeover:\(tc.id)"
                    } else if let ac = b.approvalCard, ac.decision == .PENDING {
                        key = "\(b.id):appr:\(ac.id)"
                    } else if let qc = b.questionCard, qc.selectedOption == nil {
                        key = "\(b.id):question:\(qc.id)"
                    } else {
                        key = b.id
                    }
                }
                if b.createdAtMs >= bestMs {
                    bestMs = b.createdAtMs
                    bestKey = key
                }
            }
        }
        consider(conv.messages)
        for t in conv.topics { consider(t.messages) }
        for sc in conv.sideChats { consider(sc.messages) }
        return bestKey
    }

    private static func preservingBotConvDrafts(_ incoming: BotConversation, existing: BotConversation?) -> BotConversation {
        var copy = incoming
        copy.draftText = existing?.draftText ?? ""
        func mergeBubbles(_ incomingBubbles: [BotChatBubble], existingBubbles: [BotChatBubble]?) -> [BotChatBubble] {
            guard let existingBubbles, !existingBubbles.isEmpty, !incomingBubbles.isEmpty else { return incomingBubbles }
            let prevById = Dictionary(uniqueKeysWithValues: existingBubbles.map { ($0.id, $0) })
            return incomingBubbles.map { bubble in
                guard let prev = prevById[bubble.id] else { return bubble }
                let keepCreated = (!bubble.isFromUser
                    && bubble.deliveryStatus == .REPLYING
                    && prev.deliveryStatus == .REPLYING
                    && prev.createdAtMs > 0)
                    || (bubble.createdAtMs <= 0 && prev.createdAtMs > 0)
                let nextCreated = keepCreated ? prev.createdAtMs : bubble.createdAtMs
                let nextExpanded = prev.isProcessExpanded
                guard nextCreated != bubble.createdAtMs || nextExpanded != bubble.isProcessExpanded else { return bubble }
                var next = bubble
                next.createdAtMs = nextCreated
                next.isProcessExpanded = nextExpanded
                return next
            }
        }
        copy.messages = mergeBubbles(copy.messages, existingBubbles: existing?.messages)
        if !copy.topics.isEmpty {
            let existingTopics = Dictionary(uniqueKeysWithValues: (existing?.topics ?? []).map { ($0.id, $0) })
            for ti in copy.topics.indices {
                let prev = existingTopics[copy.topics[ti].id]
                copy.topics[ti].draftText = prev?.draftText ?? ""
                copy.topics[ti].messages = mergeBubbles(copy.topics[ti].messages, existingBubbles: prev?.messages)
            }
        }
        if !copy.sideChats.isEmpty {
            let existingSides = Dictionary(uniqueKeysWithValues: (existing?.sideChats ?? []).map { ($0.id, $0) })
            for si in copy.sideChats.indices {
                let prev = existingSides[copy.sideChats[si].id]
                copy.sideChats[si].draftText = prev?.draftText ?? ""
                copy.sideChats[si].messages = mergeBubbles(copy.sideChats[si].messages, existingBubbles: prev?.messages)
            }
        }
        let embeddedMs = BotTimeFormat.resolveBotConversationUpdatedAtMs(copy)
        let curUpdated = copy.updatedAtMs ?? 0
        if curUpdated > 0 && curUpdated >= embeddedMs {
            copy.updatedAtMs = curUpdated
        } else if embeddedMs > 0 {
            copy.updatedAtMs = embeddedMs
        } else if let prevUpdated = existing?.updatedAtMs, prevUpdated > 0, copy.lastTime != "就绪" {
            copy.updatedAtMs = prevUpdated
        }
        return copy
    }

    nonisolated internal static func activelyViewedBotConversationId(in s: AppState, isAppActive: Bool = true) -> String? {
        guard isAppActive,
              s.activeMiniProgram == nil,
              !s.settingsOpen,
              !s.searchModalOpen,
              !s.pairHostModalOpen else {
            return nil
        }
        if s.activeDockId == SeedData.coreBotId && s.botViewMode == .CHAT {
            return s.activeBotConversationId
        }
        if let activeItem = s.dockItems.first(where: { $0.id == s.activeDockId }),
           activeItem.kind == .PINNED_FEATURE,
           activeItem.targetId == "feat_chief" || activeItem.targetId == "bot_chief" || activeItem.targetId == "bconv_chief" || activeItem.targetId == "bconv_chief_main" {
            return s.botConversations.first(where: { $0.kind == .DISPATCHER })?.id
        }
        return nil
    }

    nonisolated internal static func isBotConversationActivelyViewed(in s: AppState, _ conversationId: String, isAppActive: Bool = true) -> Bool {
        activelyViewedBotConversationId(in: s, isAppActive: isAppActive) == conversationId
    }

    nonisolated internal static func isBotConversationScopeActivelyViewed(
        in s: AppState,
        _ conversationId: String,
        topicId: String = "",
        sideChatId: String = "",
        isAppActive: Bool = true
    ) -> Bool {
        guard isBotConversationActivelyViewed(in: s, conversationId, isAppActive: isAppActive) else {
            return false
        }
        guard let conv = s.botConversations.first(where: { $0.id == conversationId }) else {
            return true
        }
        if conv.kind == .GROUP {
            if topicId.isEmpty { return true }
            let activeTopic = conv.activeTopicId ?? conv.topics.first?.id ?? ""
            return activeTopic.isEmpty || activeTopic == topicId
        }
        let activeSide = conv.activeSideChatId ?? ""
        return activeSide == sideChatId
    }

    nonisolated internal static func isSessionActivelyViewed(in s: AppState, _ sessionId: String, isAppActive: Bool = true) -> Bool {
        isAppActive
            && !sessionId.isEmpty
            && s.activeDockId == SeedData.coreChatId
            && s.chatSubPage == .CHAT
            && s.viewingProjectId == nil
            && s.activeSessionId == sessionId
            && s.activeMiniProgram == nil
            && !s.settingsOpen
            && !s.searchModalOpen
            && !s.pairHostModalOpen
    }

    @discardableResult
    public func markActiveVisibleTargetsReadIfNeeded() -> Bool {
        var clearedAny = false
        if let activeConvId = Self.activelyViewedBotConversationId(in: state, isAppActive: isAppActive) {
            var cleared = false
            var watermarkAdvanced = false
            var topicIdToSync: String? = nil
            var sideIdToSync: String? = nil
            commit { s in
                guard let i = s.botConversations.firstIndex(where: { $0.id == activeConvId }) else { return }
                if s.botConversations[i].unreadCount > 0 {
                    s.botConversations[i].unreadCount = 0
                    cleared = true
                }
                if s.botConversations[i].kind == .GROUP {
                    let targetIdx: Int? = {
                        if let activeTid = s.botConversations[i].activeTopicId,
                           let idx = s.botConversations[i].topics.firstIndex(where: { $0.id == activeTid }) {
                            return idx
                        }
                        return s.botConversations[i].topics.isEmpty ? nil : 0
                    }()
                    if let ti = targetIdx {
                        topicIdToSync = s.botConversations[i].topics[ti].id
                        if s.botConversations[i].topics[ti].hasUnread {
                            s.botConversations[i].topics[ti].hasUnread = false
                            cleared = true
                        }
                    }
                } else {
                    sideIdToSync = s.botConversations[i].activeSideChatId
                    if let activeSid = sideIdToSync,
                       let si = s.botConversations[i].sideChats.firstIndex(where: { $0.id == activeSid }),
                       s.botConversations[i].sideChats[si].hasUnread {
                        s.botConversations[i].sideChats[si].hasUnread = false
                        cleared = true
                    }
                }
                let latestId = Self.latestBotConvBubbleId(s.botConversations[i])
                if !latestId.isEmpty {
                    if s.botConversations[i].lastReadBubbleId != latestId
                        || botReadWatermarks[activeConvId]?.lastReadBubbleId != latestId {
                        watermarkAdvanced = true
                    }
                    s.botConversations[i].lastReadBubbleId = latestId
                }
            }
            if cleared || watermarkAdvanced,
               let conv = state.botConversations.first(where: { $0.id == activeConvId }) {
                recordBotConvReadWatermark(
                    conv,
                    topicId: topicIdToSync,
                    sideChatId: sideIdToSync,
                    pendingMarkRead: true
                )
                sendBotConvMarkRead(activeConvId, topicId: topicIdToSync, sideChatId: sideIdToSync)
                MiloSystemNotificationCenter.shared.removeDelivered(
                    identifier: Self.buildNotificationIdentifier(
                        targetType: "bot",
                        targetId: activeConvId,
                        topicId: conv.kind == .GROUP ? (topicIdToSync ?? "") : "",
                        sideChatId: conv.kind != .GROUP ? (sideIdToSync ?? "") : ""
                    )
                )
                if cleared { clearedAny = true }
            }
        }
        let activeSessId = state.activeSessionId
        if Self.isSessionActivelyViewed(in: state, activeSessId, isAppActive: isAppActive),
           let sIdx = state.sessions.firstIndex(where: { $0.id == activeSessId }),
           !state.sessions[sIdx].isRunning && state.sessions[sIdx].hasUnreadCompletion {
            commit { s in
                if let idx = s.sessions.firstIndex(where: { $0.id == activeSessId }) {
                    s.sessions[idx].hasUnreadCompletion = false
                }
            }
            if daemonClient.isConnected {
                struct MarkReadParams: Encodable, Sendable { let sessionId: String }
                daemonClient.fireRPC(method: "session.markRead", params: MarkReadParams(sessionId: activeSessId))
            }
            MiloSystemNotificationCenter.shared.removeDelivered(
                identifier: Self.buildNotificationIdentifier(targetType: "session", targetId: activeSessId)
            )
            clearedAny = true
        }
        return clearedAny
    }

    private func recordBotConvReadWatermark(
        _ conv: BotConversation,
        topicId: String? = nil,
        sideChatId: String? = nil,
        clearAllScopes: Bool = false,
        pendingMarkRead: Bool = true
    ) {
        let latestId = Self.latestBotConvBubbleId(conv)
        let prev = botReadWatermarks[conv.id]
        var scopeSet = Set(prev?.readScopeIds ?? [])
        if clearAllScopes {
            scopeSet = ["*"]
        } else if !scopeSet.contains("*") {
            if let tid = topicId, !tid.isEmpty { scopeSet.insert("topic:\(tid)") }
            if let sid = sideChatId, !sid.isEmpty { scopeSet.insert("side:\(sid)") }
        }
        let nextBubbleId = !latestId.isEmpty ? latestId : (prev?.lastReadBubbleId ?? "")
        let keepPending = (prev?.pendingMarkRead == true)
            && (latestId.isEmpty || prev?.lastReadBubbleId == nextBubbleId)
        botReadWatermarks[conv.id] = BotConvReadWatermark(
            lastReadBubbleId: nextBubbleId,
            seenReadSeq: max(prev?.seenReadSeq ?? 0, conv.readSeq),
            pendingMarkRead: pendingMarkRead || keepPending,
            readScopeIds: Array(scopeSet).sorted()
        )
        persistBotReadWatermarks()
    }

    private func clearBotConvReadWatermark(_ conversationId: String) {
        pendingBotMarkReads.removeValue(forKey: conversationId)
        if botReadWatermarks.removeValue(forKey: conversationId) != nil {
            persistBotReadWatermarks()
        }
    }

    private func sendBotConvMarkRead(
        _ conversationId: String,
        topicId: String? = nil,
        sideChatId: String? = nil,
        clearAllScopes: Bool = false
    ) {
        let params = BotMarkReadRPCParams(
            conversationId: conversationId,
            topicId: topicId,
            sideChatId: sideChatId,
            clearAllScopes: clearAllScopes
        )
        if daemonClient.isConnected {
            pendingBotMarkReads.removeValue(forKey: conversationId)
            daemonClient.fireRPC(method: "botConv.markRead", params: params)
        } else {
            pendingBotMarkReads[conversationId] = params
        }
    }

    private func sendBotConvSetUnread(_ conversationId: String, unreadCount: Int) {
        pendingBotMarkReads.removeValue(forKey: conversationId)
        guard daemonClient.isConnected else { return }
        daemonClient.fireRPC(
            method: "botConv.setUnread",
            params: BotSetUnreadRPCParams(conversationId: conversationId, unreadCount: unreadCount)
        )
    }

    private func flushPendingBotMarkReads() {
        guard daemonClient.isConnected, !pendingBotMarkReads.isEmpty else { return }
        let items = Array(pendingBotMarkReads.values)
        pendingBotMarkReads.removeAll()
        for item in items {
            daemonClient.fireRPC(method: "botConv.markRead", params: item)
        }
    }

    private static func sanitizeBotBubbleListRunawayURLs(_ msgs: inout [BotChatBubble]) {
        for idx in msgs.indices where !msgs[idx].isFromUser && !msgs[idx].isContextResetMarker && msgs[idx].text.utf8.count > 2_048 {
            let cleaned = sanitizeRunawayMarkdownURLs(msgs[idx].text)
            if cleaned != msgs[idx].text {
                msgs[idx].text = cleaned
            }
        }
    }

    private func reconcileIncomingBotConversation(
        _ incoming: BotConversation,
        in s: AppState,
        markReadOut: inout [BotMarkReadRPCParams]
    ) -> BotConversation {
        let rawIncomingUnread = max(0, incoming.unreadCount)
        let rawUnreadTopicIds = Set(incoming.topics.filter(\.hasUnread).map(\.id))
        let rawUnreadSideIds = Set(incoming.sideChats.filter(\.hasUnread).map(\.id))
        var dom = incoming
        Self.sanitizeBotBubbleListRunawayURLs(&dom.messages)
        for ti in dom.topics.indices {
            Self.sanitizeBotBubbleListRunawayURLs(&dom.topics[ti].messages)
        }
        for si in dom.sideChats.indices {
            Self.sanitizeBotBubbleListRunawayURLs(&dom.sideChats[si].messages)
        }
        if dom.unreadCount < 0 { dom.unreadCount = 0 }
        let latestId = Self.latestBotConvBubbleId(dom)
        var shouldSyncMarkRead = false
        var syncTopicId: String? = nil
        var syncSideChatId: String? = nil
        var syncClearAllScopes = false
        var clearedFg = false
        var suppressedSelf = false

        // 1. Actively viewed Bot conversation in foreground must never show unread badge.
        if Self.isBotConversationActivelyViewed(in: s, dom.id, isAppActive: isAppActive) {
            if dom.unreadCount > 0 {
                dom.unreadCount = 0
                clearedFg = true
            }
            if dom.kind == .GROUP {
                let targetIdx: Int? = {
                    if let tid = dom.activeTopicId,
                       let idx = dom.topics.firstIndex(where: { $0.id == tid }) {
                        return idx
                    }
                    return dom.topics.isEmpty ? nil : 0
                }()
                if let ti = targetIdx, dom.topics[ti].hasUnread {
                    dom.topics[ti].hasUnread = false
                    syncTopicId = dom.topics[ti].id
                    clearedFg = true
                }
            } else if let sid = dom.activeSideChatId,
                      let si = dom.sideChats.firstIndex(where: { $0.id == sid }),
                      dom.sideChats[si].hasUnread {
                dom.sideChats[si].hasUnread = false
                syncSideChatId = sid
                clearedFg = true
            }
            let fgTopicId = dom.kind == .GROUP ? (syncTopicId ?? dom.activeTopicId ?? dom.topics.first?.id) : nil
            let fgSideId = dom.kind != .GROUP ? dom.activeSideChatId : nil
            if clearedFg {
                if !latestId.isEmpty { dom.lastReadBubbleId = latestId }
                recordBotConvReadWatermark(
                    dom,
                    topicId: fgTopicId,
                    sideChatId: fgSideId,
                    pendingMarkRead: true
                )
                shouldSyncMarkRead = true
                MiloSystemNotificationCenter.shared.removeDelivered(
                    identifier: Self.buildNotificationIdentifier(
                        targetType: "bot",
                        targetId: dom.id,
                        topicId: fgTopicId ?? "",
                        sideChatId: fgSideId ?? ""
                    )
                )
            } else if !latestId.isEmpty && botReadWatermarks[dom.id]?.lastReadBubbleId != latestId {
                dom.lastReadBubbleId = latestId
                recordBotConvReadWatermark(
                    dom,
                    topicId: fgTopicId,
                    sideChatId: fgSideId,
                    pendingMarkRead: false
                )
            }
        }

        // 2. Self-inconsistent stale snapshot where lastReadBubbleId already matches latest bubble.
        if dom.unreadCount > 0 && !dom.lastReadBubbleId.isEmpty && dom.lastReadBubbleId == latestId {
            dom.unreadCount = 0
            suppressedSelf = true
            shouldSyncMarkRead = true
        }

        // 3. Persistent local read watermark blocks stale unread resurrection across reconnects & restarts.
        if let wm = botReadWatermarks[dom.id], !clearedFg {
            let noNewBubble = latestId.isEmpty || latestId == wm.lastReadBubbleId
            let explicitRemoteManualUnread =
                dom.unreadCount > 0
                && dom.readSeq > wm.seenReadSeq
                && dom.lastReadBubbleId.isEmpty
                && !wm.pendingMarkRead

            if explicitRemoteManualUnread {
                clearBotConvReadWatermark(dom.id)
            } else {
                let scopes = Set(wm.readScopeIds)
                let clearAll = scopes.contains("*")
                var suppressedStale = false
                if dom.unreadCount > 0 && noNewBubble
                    && (wm.pendingMarkRead || dom.readSeq <= wm.seenReadSeq || !dom.lastReadBubbleId.isEmpty) {
                    dom.unreadCount = 0
                    suppressedStale = true
                }
                if noNewBubble && (wm.pendingMarkRead || dom.readSeq <= wm.seenReadSeq) {
                    for ti in dom.topics.indices where dom.topics[ti].hasUnread && (clearAll || scopes.contains("topic:\(dom.topics[ti].id)")) {
                        dom.topics[ti].hasUnread = false
                        suppressedStale = true
                    }
                    for si in dom.sideChats.indices where dom.sideChats[si].hasUnread && (clearAll || scopes.contains("side:\(dom.sideChats[si].id)")) {
                        dom.sideChats[si].hasUnread = false
                        suppressedStale = true
                    }
                }
                if suppressedStale {
                    if !latestId.isEmpty { dom.lastReadBubbleId = latestId }
                    shouldSyncMarkRead = true
                    if clearAll { syncClearAllScopes = true }
                } else if !suppressedSelf
                    && rawIncomingUnread == 0
                    && dom.readSeq >= wm.seenReadSeq
                    && rawUnreadTopicIds.allSatisfy({ !clearAll && !scopes.contains("topic:\($0)") })
                    && rawUnreadSideIds.allSatisfy({ !clearAll && !scopes.contains("side:\($0)") }) {
                    let nextSeq = max(wm.seenReadSeq, dom.readSeq)
                    if wm.pendingMarkRead || nextSeq != wm.seenReadSeq {
                        var updatedWm = wm
                        updatedWm.seenReadSeq = nextSeq
                        updatedWm.pendingMarkRead = false
                        botReadWatermarks[dom.id] = updatedWm
                        persistBotReadWatermarks()
                    }
                }
            }
        }

        if shouldSyncMarkRead {
            markReadOut.append(
                BotMarkReadRPCParams(
                    conversationId: dom.id,
                    topicId: syncTopicId,
                    sideChatId: syncSideChatId,
                    clearAllScopes: syncClearAllScopes
                )
            )
        }
        return dom
    }

    // MARK: - Sessions & Chat

    @discardableResult
    public func createSession(projectId: String?, title: String? = nil) -> ChatSession {
        let project = projectId.flatMap { pid in state.projects.first { $0.id == pid } }
        let sessionId = nextUid("sess")
        let custom = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let isExplicit = !custom.isEmpty && custom != "新对话"
        let resolvedTitle = !custom.isEmpty ? custom : (project != nil ? "\(project!.name) 新会话" : "新对话")
        let effort = coerceEffortForModel(
            providerName: state.defaultProviderName,
            modelName: state.defaultModelName,
            requested: state.defaultReasoningEffort
        )
        let fast = state.defaultFastMode && (modelOptionFor(providerName: state.defaultProviderName, modelName: state.defaultModelName)?.supportsFastMode ?? false)

        let created = ChatSession(
            id: sessionId,
            title: resolvedTitle,
            projectId: project?.id,
            groupLabel: project?.name ?? "今天",
            modelName: state.defaultModelName,
            updatedAt: "刚刚",
            messages: [],
            providerName: state.defaultProviderName,
            reasoningEffort: effort,
            permission: state.defaultModelPermission,
            fastMode: fast,
            planMode: state.defaultPlanMode,
            multiAgentMode: state.defaultMultiAgentMode,
            hasCustomTitle: isExplicit
        )
        let previousId = state.activeSessionId
        if !previousId.isEmpty && previousId != sessionId {
            if sessionBackStack.last != previousId {
                sessionBackStack.append(previousId)
                if sessionBackStack.count > 30 {
                    sessionBackStack.removeFirst(sessionBackStack.count - 30)
                }
            }
            sessionForwardStack.removeAll()
        }
        commit { s in
            s.activeDockId = SeedData.coreChatId
            s.chatSubPage = .CHAT
            s.viewingProjectId = nil
            s.activeSessionId = sessionId
            if project == nil { s.lastStandaloneSessionId = sessionId }
            s.sessions.insert(created, at: 0)
        }
        syncSessionToDaemon(created.id)
        return created
    }

    private func isUntouchedBlankSession(_ s: ChatSession, scheduledTasks: [ScheduledTaskItem]) -> Bool {
        !s.isArchived
            && s.parentSessionId == nil
            && s.messages.isEmpty
            && s.draftText.isEmpty
            && s.stagedAttachments.isEmpty
            && !scheduledTasks.contains { $0.sessionId == s.id }
    }

    @discardableResult
    private func syncUntouchedBlankSessionsToDefaults(into s: inout AppState) -> [ChatSession] {
        let finalEffort = coerceEffortForModel(
            providerName: s.defaultProviderName,
            modelName: s.defaultModelName,
            requested: s.defaultReasoningEffort
        )
        let finalFast = s.defaultFastMode
            && (modelOptionFor(providerName: s.defaultProviderName, modelName: s.defaultModelName)?.supportsFastMode ?? false)
        var changedSessions: [ChatSession] = []
        for i in s.sessions.indices {
            let cur = s.sessions[i]
            guard isUntouchedBlankSession(cur, scheduledTasks: s.scheduledTasks) else { continue }
            if cur.providerName != s.defaultProviderName
                || cur.modelName != s.defaultModelName
                || cur.reasoningEffort != finalEffort
                || cur.permission != s.defaultModelPermission
                || cur.fastMode != finalFast {
                s.sessions[i].providerName = s.defaultProviderName
                s.sessions[i].modelName = s.defaultModelName
                s.sessions[i].reasoningEffort = finalEffort
                s.sessions[i].permission = s.defaultModelPermission
                s.sessions[i].fastMode = finalFast
                changedSessions.append(s.sessions[i])
            }
        }
        return changedSessions
    }

    public func bumpEmptyGreetingRefresh() {
        emptyGreetingRefreshSeq += 1
    }

    @discardableResult
    public func openOrReuseBlankStandaloneSession() -> ChatSession {
        emptyGreetingRefreshSeq += 1
        if let existing = state.sessions.first(where: { sess in
            sess.projectId == nil
                && !sess.isArchived
                && sess.parentSessionId == nil
                && sess.messages.isEmpty
                && !state.scheduledTasks.contains { $0.sessionId == sess.id }
        }) {
            var syncedList: [ChatSession] = []
            commit { s in
                syncedList = syncUntouchedBlankSessionsToDefaults(into: &s)
            }
            if daemonClient.isConnected {
                for sess in syncedList {
                    daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: sess))
                }
            }
            selectSession(existing.id)
            return state.sessions.first { $0.id == existing.id } ?? existing
        }
        return createSession(projectId: nil, title: "新对话")
    }

    @discardableResult
    public func openOrReuseBlankProjectSession(_ projectId: String) -> ChatSession {
        emptyGreetingRefreshSeq += 1
        if let existing = state.sessions.first(where: { sess in
            sess.projectId == projectId
                && !sess.isArchived
                && sess.parentSessionId == nil
                && sess.messages.isEmpty
                && !state.scheduledTasks.contains { $0.sessionId == sess.id }
        }) {
            var syncedList: [ChatSession] = []
            commit { s in
                syncedList = syncUntouchedBlankSessionsToDefaults(into: &s)
            }
            if daemonClient.isConnected {
                for sess in syncedList {
                    daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: sess))
                }
            }
            selectSession(existing.id)
            return state.sessions.first { $0.id == existing.id } ?? existing
        }
        return createSession(projectId: projectId, title: "新对话")
    }

    @discardableResult
    public func toggleSessionPinned(_ sessionId: String) -> Bool {
        guard let idx = state.sessions.firstIndex(where: { $0.id == sessionId }),
              state.sessions[idx].parentSessionId == nil else { return false }
        let next = !state.sessions[idx].isPinned
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[i].isPinned = next
            }
        }
        syncSessionToDaemon(sessionId)
        return next
    }

    @discardableResult
    public func toggleSessionUnread(_ sessionId: String) -> Bool {
        guard let idx = state.sessions.firstIndex(where: { $0.id == sessionId }) else { return false }
        let next = !state.sessions[idx].hasUnreadCompletion
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[i].hasUnreadCompletion = next
            }
        }
        syncSessionToDaemon(sessionId)
        return next
    }

    public static let defaultSessionSectionName = "聊天"

    public func effectiveSessionSection(_ session: ChatSession) -> String {
        let trimmed = session.sectionName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? Self.defaultSessionSectionName : trimmed
    }

    public func sessionSectionNames() -> [String] {
        var result: [String] = [Self.defaultSessionSectionName]
        for custom in state.customSessionSections ?? [] {
            let clean = custom.trimmingCharacters(in: .whitespacesAndNewlines)
            if !clean.isEmpty && !result.contains(clean) {
                result.append(clean)
            }
        }
        for sess in state.sessions where sess.projectId == nil && !sess.isArchived && sess.parentSessionId == nil {
            let sec = effectiveSessionSection(sess)
            if !result.contains(sec) {
                result.append(sec)
            }
        }
        return result
    }

    @discardableResult
    public func setSessionSection(_ sessionId: String, sectionName: String?) -> Bool {
        guard state.sessions.contains(where: { $0.id == sessionId }) else { return false }
        let clean = sectionName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let stored: String? = (clean.isEmpty || clean == Self.defaultSessionSectionName) ? nil : clean
        commit { s in
            if let stored {
                var sections = s.customSessionSections ?? []
                if !sections.contains(stored) {
                    sections.append(stored)
                }
                s.customSessionSections = sections
            }
            if let i = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[i].sectionName = stored
                if s.sessions[i].projectId == nil {
                    s.sessions[i].groupLabel = stored ?? "今天"
                }
            }
        }
        syncSessionToDaemon(sessionId)
        return true
    }

    @discardableResult
    public func createSessionSection(_ name: String, assignSessionId: String? = nil) -> String? {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        commit { s in
            if clean != Self.defaultSessionSectionName {
                var sections = s.customSessionSections ?? []
                if !sections.contains(clean) {
                    sections.append(clean)
                }
                s.customSessionSections = sections
            }
            if let sid = assignSessionId, let i = s.sessions.firstIndex(where: { $0.id == sid }) {
                let stored = clean == Self.defaultSessionSectionName ? nil : clean
                s.sessions[i].sectionName = stored
                if s.sessions[i].projectId == nil {
                    s.sessions[i].groupLabel = stored ?? "今天"
                }
            }
        }
        if let sid = assignSessionId {
            syncSessionToDaemon(sid)
        }
        return clean
    }

    public func exportSessionMarkdown(_ sessionId: String) -> String {
        guard let sess = state.sessions.first(where: { $0.id == sessionId }) else { return "" }
        let projectName = sess.projectId.flatMap { pid in state.projects.first { $0.id == pid }?.name }
        var lines: [String] = ["# \(sess.title)", ""]
        if let projectName {
            lines.append("- 项目：\(projectName)")
        }
        lines.append("- 模型：\(sess.providerName) · \(sess.modelName)")
        lines.append("- 更新：\(sess.updatedAt)")
        lines.append("")
        if sess.messages.isEmpty {
            lines.append("_（暂无对话消息）_")
        } else {
            for msg in sess.messages {
                lines.append("### \(msg.isUser ? "User" : sess.modelName) (\(msg.timestamp))")
                lines.append("")
                lines.append(msg.text)
                if let snippet = msg.codeSnippet, !snippet.isEmpty {
                    lines.append("")
                    lines.append("```")
                    lines.append(snippet)
                    lines.append("```")
                }
                lines.append("")
            }
        }
        return lines.joined(separator: "\n")
    }

    @discardableResult
    public func renameSession(_ sessionId: String, newTitle: String) -> Bool {
        let clean = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, state.sessions.contains(where: { $0.id == sessionId }) else { return false }
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[i].title = clean
                s.sessions[i].updatedAt = "刚刚"
                s.sessions[i].hasCustomTitle = true
            }
        }
        syncSessionToDaemon(sessionId)
        NotificationCenter.default.post(name: Self.sessionRenamedNotification, object: nil, userInfo: ["sessionId": sessionId, "title": clean])
        return true
    }

    public static let sessionDeletedNotification = Notification.Name("MiloSessionDeletedNotification")
    public static let sessionRenamedNotification = Notification.Name("MiloSessionRenamedNotification")

    @discardableResult
    public func toggleSessionLocked(_ sessionId: String) -> Bool {
        guard let idx = state.sessions.firstIndex(where: { $0.id == sessionId }) else { return false }
        let next = !state.sessions[idx].isLocked
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[i].isLocked = next
            }
        }
        syncSessionToDaemon(sessionId)
        return next
    }

    @discardableResult
    public func moveSessionToProject(_ sessionId: String, targetProjectId: String?) -> Bool {
        guard let old = state.sessions.first(where: { $0.id == sessionId }) else { return false }
        let targetProj = targetProjectId.flatMap { pid in state.projects.first { $0.id == pid } }
        let detached = old.parentSessionId != nil && targetProj?.id != old.projectId
        let parentTitle = detached ? (state.sessions.first { $0.id == old.parentSessionId }?.title ?? "父代理") : nil
        var affectedIds: [String] = [sessionId]

        commit { s in
            for i in s.sessions.indices {
                guard s.sessions[i].id == sessionId || (!detached && s.sessions[i].parentSessionId == sessionId) else { continue }
                if s.sessions[i].projectId != targetProj?.id {
                    s.sessions[i].providerSessionId = nil
                    s.sessions[i].diffFiles = []
                    s.sessions[i].diffAdded = 0
                    s.sessions[i].diffRemoved = 0
                }
                if s.sessions[i].id == sessionId {
                    s.sessions[i].projectId = targetProj?.id
                    s.sessions[i].groupLabel = targetProj?.name ?? "今天"
                    if detached {
                        s.sessions[i].parentSessionId = nil
                        s.sessions[i].forkedFromLabel = s.sessions[i].forkedFromLabel ?? "分离自 · \(parentTitle ?? "父代理")"
                    }
                } else {
                    s.sessions[i].projectId = targetProj?.id
                    s.sessions[i].groupLabel = targetProj?.name ?? "今天"
                    affectedIds.append(s.sessions[i].id)
                }
            }
        }
        syncSessionsToDaemon(affectedIds)
        return true
    }

    @discardableResult
    public func toggleSessionArchived(_ sessionId: String) -> Bool {
        guard let old = state.sessions.first(where: { $0.id == sessionId }) else { return false }
        let nextArchived = !old.isArchived
        let orphanOnRestore = !nextArchived
            && old.parentSessionId != nil
            && !state.sessions.contains { $0.id == old.parentSessionId && !$0.isArchived }
        let parentName = orphanOnRestore ? (state.sessions.first { $0.id == old.parentSessionId }?.title ?? "父代理") : nil

        var targetIds: Set<String> = [sessionId]
        if old.parentSessionId == nil {
            for child in state.sessions where child.parentSessionId == sessionId {
                targetIds.insert(child.id)
            }
        }
        var runningStopIds: [String] = []
        if nextArchived {
            for tid in targetIds {
                if state.sessions.first(where: { $0.id == tid })?.isRunning == true {
                    runningStopIds.append(tid)
                }
                pendingReplyTasks[tid]?.cancel()
                pendingReplyTasks.removeValue(forKey: tid)
                pendingReplyFinishers.removeValue(forKey: tid)
            }
            sessionBackStack.removeAll { targetIds.contains($0) }
            sessionForwardStack.removeAll { targetIds.contains($0) }
        }

        commit { s in
            for i in s.sessions.indices {
                if s.sessions[i].id == sessionId {
                    s.sessions[i].isArchived = nextArchived
                    if nextArchived {
                        s.sessions[i].isRunning = false
                        s.sessions[i].activeMessageId = nil
                        s.sessions[i].isPinned = false
                        s.sessions[i].hasUnreadCompletion = false
                    }
                    if orphanOnRestore {
                        s.sessions[i].parentSessionId = nil
                        s.sessions[i].forkedFromLabel = s.sessions[i].forkedFromLabel ?? "分离自 · \(parentName ?? "父代理")"
                    }
                } else if old.parentSessionId == nil && s.sessions[i].parentSessionId == sessionId {
                    s.sessions[i].isArchived = nextArchived
                    if nextArchived {
                        s.sessions[i].isRunning = false
                        s.sessions[i].activeMessageId = nil
                        s.sessions[i].isPinned = false
                        s.sessions[i].hasUnreadCompletion = false
                    }
                }
            }
            reconcileViewedArchive(in: &s)
            if nextArchived && targetIds.contains(s.activeSessionId) {
                let parent = old.parentSessionId.flatMap { pid in s.sessions.first { $0.id == pid && !$0.isArchived } }
                let fallback = parent ?? s.sessions.first { !$0.isArchived && $0.parentSessionId == nil } ?? s.sessions.first { !$0.isArchived }
                s.activeSessionId = fallback?.id ?? ""
            }
            if nextArchived && targetIds.contains(s.lastStandaloneSessionId) {
                s.lastStandaloneSessionId = s.sessions.first { !$0.isArchived && $0.projectId == nil && $0.parentSessionId == nil }?.id ?? s.activeSessionId
            }
        }
        if daemonClient.isConnected {
            struct StopParams: Encodable, Sendable { let sessionId: String }
            for sid in runningStopIds {
                daemonClient.fireRPC(method: "chat.stop", params: StopParams(sessionId: sid))
            }
        }
        syncSessionsToDaemon(targetIds)
        return nextArchived
    }

    @discardableResult
    public func deleteSession(_ sessionId: String) -> Bool {
        guard let target = state.sessions.first(where: { $0.id == sessionId }), !target.isLocked else { return false }
        var deletedIds: Set<String> = [sessionId]
        for x in state.sessions where x.parentSessionId == sessionId && !x.isLocked {
            deletedIds.insert(x.id)
        }
        for did in deletedIds {
            pendingReplyTasks[did]?.cancel()
            pendingReplyTasks.removeValue(forKey: did)
            pendingReplyFinishers.removeValue(forKey: did)
        }
        sessionBackStack.removeAll { deletedIds.contains($0) }
        sessionForwardStack.removeAll { deletedIds.contains($0) }

        var affectedTaskIds: [String] = []
        var orphanedLockedIds: [String] = []
        commit { s in
            for did in deletedIds {
                s.sessionIsolationOverrides.removeValue(forKey: did)
            }
            s.sessions = s.sessions.filter { !deletedIds.contains($0.id) }.map { x in
                var copy = x
                if copy.parentSessionId == sessionId {
                    copy.parentSessionId = nil
                    orphanedLockedIds.append(copy.id)
                }
                return copy
            }
            for i in s.scheduledTasks.indices where deletedIds.contains(s.scheduledTasks[i].sessionId) {
                s.scheduledTasks[i].isEnabled = false
                s.scheduledTasks[i].nextRunLabel = "原对话已删除"
                affectedTaskIds.append(s.scheduledTasks[i].id)
            }
            if deletedIds.contains(s.activeSessionId) {
                let parent = target.parentSessionId.flatMap { pid in s.sessions.first { $0.id == pid && !$0.isArchived } }
                s.activeSessionId = parent?.id ?? s.sessions.first { !$0.isArchived && $0.parentSessionId == nil }?.id ?? s.sessions.first { !$0.isArchived }?.id ?? ""
            }
            if deletedIds.contains(s.lastStandaloneSessionId) {
                s.lastStandaloneSessionId = s.sessions.first { !$0.isArchived && $0.projectId == nil && $0.parentSessionId == nil }?.id ?? s.activeSessionId
            }
        }
        if daemonClient.isConnected {
            struct DelSessionParams: Encodable, Sendable { let sessionId: String }
            daemonClient.fireRPC(method: "session.delete", params: DelSessionParams(sessionId: sessionId))
            syncSessionsToDaemon(orphanedLockedIds)
            for tid in affectedTaskIds {
                syncScheduledTaskToDaemon(tid)
            }
        }
        for did in deletedIds {
            NotificationCenter.default.post(name: Self.sessionDeletedNotification, object: nil, userInfo: ["sessionId": did])
        }
        return true
    }

    public func setActiveSessionModelConfig(
        providerName: String,
        modelName: String,
        effort: ReasoningEffort,
        permission: ModelPermission? = nil,
        targetSessionId: String? = nil,
        fastMode: Bool? = nil,
        planMode: Bool? = nil,
        multiAgentMode: Bool? = nil
    ) {
        let cur = currentSessionModelConfig(sessionIdOverride: targetSessionId)
        let finalEffort = coerceEffortForModel(providerName: providerName, modelName: modelName, requested: effort)
        let opt = modelOptionFor(providerName: providerName, modelName: modelName)
        let finalFast = (fastMode ?? cur.fastMode) && (opt?.supportsFastMode ?? false)
        let finalPerm = permission ?? cur.permission
        let finalPlan = planMode ?? cur.planMode
        let finalMulti = multiAgentMode ?? cur.multiAgentMode
        let rawResolvedId: String? = targetSessionId
            ?? (state.chatSubPage == .PROJECT_OVERVIEW && state.viewingProjectId != nil ? nil : state.activeSessionId)
        let resolvedId: String? = rawResolvedId.flatMap { $0.isEmpty ? nil : $0 }

        var syncedSession: ChatSession?
        var updatedGlobalDefaults = false
        commit { s in
            if resolvedId == nil {
                s.defaultProviderName = providerName
                s.defaultModelName = modelName
                s.defaultReasoningEffort = finalEffort
                s.defaultModelPermission = finalPerm
                s.defaultFastMode = finalFast
                s.defaultPlanMode = finalPlan
                s.defaultMultiAgentMode = finalMulti
                s.hasUserExplicitDefaultModel = true
                s.hasUserExplicitDefaultPermission = true
                updatedGlobalDefaults = true
            } else if let rid = resolvedId, let i = s.sessions.firstIndex(where: { $0.id == rid }) {
                s.sessions[i].providerName = providerName
                s.sessions[i].modelName = modelName
                s.sessions[i].reasoningEffort = finalEffort
                s.sessions[i].permission = finalPerm
                s.sessions[i].fastMode = finalFast
                s.sessions[i].planMode = finalPlan
                s.sessions[i].multiAgentMode = finalMulti
                syncedSession = s.sessions[i]
            }
        }
        if updatedGlobalDefaults {
            syncExecutionSettingsToDaemon()
        }
        if let syncedSession, daemonClient.isConnected {
            daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: syncedSession))
        }
    }

    private func isSubagentSessionTarget(_ targetSessionId: String?) -> Bool {
        let rawResolvedId: String? = targetSessionId
            ?? (state.chatSubPage == .PROJECT_OVERVIEW && state.viewingProjectId != nil ? nil : state.activeSessionId)
        let resolvedId = rawResolvedId.flatMap { $0.isEmpty ? nil : $0 }
        return resolvedId.flatMap { rid in state.sessions.first(where: { $0.id == rid }) }?.parentSessionId != nil
    }

    @discardableResult
    public func toggleSessionPlanMode(targetSessionId: String? = nil) -> Bool {
        let cur = currentSessionModelConfig(sessionIdOverride: targetSessionId)
        let next = !cur.planMode
        if !isSubagentSessionTarget(targetSessionId) {
            commit { s in s.defaultPlanMode = next }
        }
        setActiveSessionModelConfig(
            providerName: cur.providerName,
            modelName: cur.modelName,
            effort: cur.reasoningEffort,
            permission: cur.permission,
            targetSessionId: targetSessionId,
            fastMode: cur.fastMode,
            planMode: next,
            multiAgentMode: cur.multiAgentMode
        )
        return next
    }

    @discardableResult
    public func toggleSessionMultiAgentMode(targetSessionId: String? = nil) -> Bool {
        let cur = currentSessionModelConfig(sessionIdOverride: targetSessionId)
        let next = !cur.multiAgentMode
        setActiveSessionModelConfig(
            providerName: cur.providerName,
            modelName: cur.modelName,
            effort: cur.reasoningEffort,
            permission: cur.permission,
            targetSessionId: targetSessionId,
            fastMode: cur.fastMode,
            planMode: cur.planMode,
            multiAgentMode: next
        )
        return next
    }

    public func updateComposerDraftText(sessionId: String?, viewingProjId: String?, text: String) {
        if let pid = viewingProjId {
            let existing = state.projectDrafts[pid] ?? ""
            guard existing != text else { return }
            commit { s in
                if text.isEmpty { s.projectDrafts.removeValue(forKey: pid) }
                else { s.projectDrafts[pid] = text }
            }
            return
        }
        guard let sid = sessionId,
              let idx = state.sessions.firstIndex(where: { $0.id == sid }),
              state.sessions[idx].draftText != text else {
            return
        }
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sid }) {
                s.sessions[i].draftText = text
            }
        }
    }

    public func updateComposerAttachments(sessionId: String?, viewingProjId: String?, attachments: [ComposerAttachment]) {
        let oldList: [ComposerAttachment]
        if let pid = viewingProjId {
            oldList = state.projectAttachments[pid] ?? []
        } else if let sid = sessionId {
            oldList = state.sessions.first(where: { $0.id == sid })?.stagedAttachments ?? []
        } else {
            return
        }
        let nextIDs = Set(attachments.map(\.id))
        for old in oldList where !nextIDs.contains(old.id) {
            cancelStagedAttachmentUpload(attachmentId: old.id)
        }
        if let pid = viewingProjId {
            commit { s in
                if attachments.isEmpty { s.projectAttachments.removeValue(forKey: pid) }
                else { s.projectAttachments[pid] = attachments }
            }
            for att in attachments where att.uploadStatus == .idle && (att.remotePath?.isEmpty ?? true) {
                startPreUploadIfNeeded(for: att, sessionId: nil, viewingProjId: pid, botScopeKey: nil)
            }
            return
        }
        guard let sid = sessionId else { return }
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sid }) {
                s.sessions[i].stagedAttachments = attachments
            }
        }
        for att in attachments where att.uploadStatus == .idle && (att.remotePath?.isEmpty ?? true) {
            startPreUploadIfNeeded(for: att, sessionId: sid, viewingProjId: nil, botScopeKey: nil)
        }
    }

    @discardableResult
    public func compactActiveSessionContext(sessionId: String? = nil) -> Int {
        let sid = sessionId ?? state.activeSessionId
        guard let session = state.sessions.first(where: { $0.id == sid }),
              !session.isLocked, !session.messages.isEmpty else { return 0 }
        let before = computeContextBreakdown(session: session)
        let targetHistory = max(600, Int(Double(before.historyTokens) * 0.35))
        let deltaSaved = max(0, before.historyTokens - targetHistory)
        guard deltaSaved > 0 else { return 0 }
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == sid }) {
                s.sessions[i].compactedTokensSaved += deltaSaved
            }
        }
        if daemonClient.isConnected {
            Task { @MainActor [weak self] in
                guard let self else { return }
                if let res = await self.daemonClient.compactChatSession(sessionId: sid), res.savedTokens > 0 {
                    self.commit { s in
                        if let i = s.sessions.firstIndex(where: { $0.id == sid }) {
                            s.sessions[i].compactedTokensSaved = max(s.sessions[i].compactedTokensSaved, res.savedTokens)
                        }
                    }
                }
            }
        }
        return deltaSaved
    }

    @discardableResult
    public func clearSessionMessages(sessionId: String? = nil) -> Bool {
        let sid = sessionId ?? state.activeSessionId
        guard let session = state.sessions.first(where: { $0.id == sid }), !session.isLocked else { return false }
        let removedSubIds = state.sessions.filter { $0.parentSessionId == sid && !$0.isLocked }.map(\.id)
        if session.messages.isEmpty && session.queuedPrompts.isEmpty && removedSubIds.isEmpty && !session.isRunning { return false }
        pendingReplyTasks[sid]?.cancel()
        pendingReplyTasks.removeValue(forKey: sid)
        pendingReplyFinishers.removeValue(forKey: sid)
        commit { s in
            s.sessions = s.sessions.filter { !($0.parentSessionId == sid && !$0.isLocked) }
            if let i = s.sessions.firstIndex(where: { $0.id == sid }) {
                s.sessions[i].messages = []
                s.sessions[i].providerSessionId = nil
                s.sessions[i].queuedPrompts = []
                s.sessions[i].compactedTokensSaved = 0
                s.sessions[i].updatedAt = "刚刚"
                s.sessions[i].isRunning = false
                s.sessions[i].activeMessageId = nil
                s.sessions[i].hasUnreadCompletion = false
                if !daemonClient.isConnected { s.sessions[i].messageSeq += 1 }
            }
        }
        if daemonClient.isConnected {
            struct ClearParams: Encodable, Sendable { let sessionId: String }
            daemonClient.fireRPC(method: "chat.clear", params: ClearParams(sessionId: sid))
            for subId in removedSubIds {
                daemonClient.fireRPC(method: "session.delete", params: ClearParams(sessionId: subId))
            }
        }
        return true
    }

    @discardableResult
    public func stopSessionGeneration(_ sessionId: String) -> Bool {
        guard let target = state.sessions.first(where: { $0.id == sessionId }) else { return false }
        pendingReplyTasks[sessionId]?.cancel()
        pendingReplyTasks.removeValue(forKey: sessionId)
        pendingReplyFinishers.removeValue(forKey: sessionId)
        commit { s in
            for i in s.sessions.indices {
                if s.sessions[i].id == sessionId {
                    s.sessions[i].isRunning = false
                    s.sessions[i].activeMessageId = nil
                    s.sessions[i].hasUnreadCompletion = false
                    s.sessions[i].updatedAt = "刚刚"
                    if s.sessions[i].parentSessionId != nil && s.sessions[i].subagentStatus == .RUNNING {
                        s.sessions[i].subagentStatus = .COMPLETED
                        s.sessions[i].durationLabel = "已停止"
                    }
                } else if target.parentSessionId == nil && s.sessions[i].parentSessionId == sessionId && s.sessions[i].subagentStatus == .RUNNING {
                    s.sessions[i].isRunning = false
                    s.sessions[i].activeMessageId = nil
                    s.sessions[i].subagentStatus = .COMPLETED
                    s.sessions[i].durationLabel = "已停止"
                    s.sessions[i].updatedAt = "刚刚"
                }
            }
        }
        if daemonClient.isConnected {
            struct ChatStopParams: Encodable, Sendable { let sessionId: String }
            daemonClient.fireRPC(method: "chat.stop", params: ChatStopParams(sessionId: sessionId))
        }
        return true
    }

    private func buildAssistantReply(
        prompt: String,
        provider: String,
        model: String,
        effort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Bool,
        planMode: Bool,
        attachments: [ComposerAttachment],
        projectName: String?
    ) -> ChatMessage {
        let effortLabel = formattedEffortLabel(provider: provider, model: model, effort: effort)
        let scopeBadge = projectName != nil ? "`\(projectName!)`" : "当前会话"
        let attachBullets = attachments.isEmpty ? "" : "\n\n**已载入附件**\n" + attachments.map { a in
            let k = a.kind == .IMAGE ? "图片" : a.kind == .VIDEO ? "视频" : a.kind == .CAMERA_PHOTO ? "拍照" : "文件"
            return "- **\(k)**：`\(a.name)`"
        }.joined(separator: "\n")
        let goalLabel = !prompt.isEmpty ? prompt : (!attachments.isEmpty ? attachments.map(\.name).joined(separator: "、") : "当前任务")

        let replyText: String
        if planMode {
            replyText = [
                "### 计划模式 · 分步执行方案",
                "",
                "目标：**\(goalLabel)**（作用域：\(scopeBadge)）",
                "",
                "1. **边界核对**：检索现有模块状态、依赖约束与权限边界（`\(SeedData.permissionMeta(permission).label)`）。",
                "2. **拆解实施**：按最小改动原则拆分节点，并行校验核心路径与异常处理。",
                "3. **验收收尾**：执行单元测试、静态检查并输出可验证结果。\(attachBullets)"
            ].joined(separator: "\n")
        } else if !attachments.isEmpty && prompt.isEmpty {
            replyText = "已通过宿主机订阅通道接收附件。\(attachBullets)\n\n> 告诉我你想对这些文件执行的下一步分析、审查或改造方向。"
        } else if prompt.contains("画") || prompt.contains("图") || prompt.contains("UI") {
            replyText = [
                "可以按以下方式快速调整界面与创作工作流：\(attachBullets)",
                "",
                "- 进入 **「面板」**，将 **「绘画」** 卡片直接固定到左侧导航栏。",
                "- 在任意回复底部点击 **「从此处分叉」** 即可新建独立分支，或展开右侧 **「变更审查」** 核对文件 Diff。"
            ].joined(separator: "\n")
        } else {
            replyText = [
                "已完成 **\(goalLabel)** 的上下文梳理（\(scopeBadge) · `\(state.defaultWorkspaceIsolation == .WORKTREE ? "Git Worktree" : "本地分支")`）：\(attachBullets)",
                "",
                "- **订阅通道**：经宿主机 `\(provider)` CLI 订阅直连，当前权限设为 `\(SeedData.permissionMeta(permission).label)`。",
                "- **后续指令**：可直接继续追问细节，或输入 `/` 调用 `/plan`、`/compact`、`/fork` 等快捷命令。"
            ].joined(separator: "\n")
        }

        return ChatMessage(
            id: nextUid("msg_a"),
            isUser: false,
            text: replyText,
            timestamp: "刚刚",
            modelTag: formattedModelTag(provider: provider, model: model, effort: effort, fastMode: fastMode, planMode: planMode),
            providerName: provider,
            modelName: model,
            effortLabel: effortLabel
        )
    }

    private func pickWorkerEngine(
        preferredProvider: String,
        preferredModel: String,
        fallbackProvider: String,
        fallbackModel: String
    ) -> (String, String) {
        let enabled = Set(state.providerSubscriptions.filter(\.isEnabled).map(\.provider))
        if enabled.contains(preferredProvider) {
            return (preferredProvider, preferredModel)
        }
        return (fallbackProvider, fallbackModel)
    }

    private func parseClockTimeLabel(from trimmed: String) -> String {
        if let regex = try? NSRegularExpression(pattern: #"([01]?\d|2[0-3])[:：]([0-5]\d)"#),
           let m = regex.firstMatch(in: trimmed, range: NSRange(trimmed.startIndex..., in: trimmed)),
           let hRange = Range(m.range(at: 1), in: trimmed),
           let mRange = Range(m.range(at: 2), in: trimmed),
           let hour = Int(trimmed[hRange]),
           let minute = Int(trimmed[mRange]) {
            return String(format: "%02d:%02d", hour, minute)
        }
        let isPM = trimmed.contains("下午") || trimmed.contains("晚上") || trimmed.contains("傍晚") || trimmed.contains("晚")
        if let regex = try? NSRegularExpression(pattern: #"([01]?\d|2[0-3])\s*点(?:\s*(半)|(?:\s*([0-5]?\d)\s*分?))?"#),
           let m = regex.firstMatch(in: trimmed, range: NSRange(trimmed.startIndex..., in: trimmed)),
           let hRange = Range(m.range(at: 1), in: trimmed),
           var hour = Int(trimmed[hRange]) {
            var minute = 0
            if m.range(at: 2).location != NSNotFound {
                minute = 30
            } else if let minRange = Range(m.range(at: 3), in: trimmed), let parsedMin = Int(trimmed[minRange]) {
                minute = parsedMin
            }
            if isPM && hour >= 1 && hour <= 11 {
                hour += 12
            }
            return String(format: "%02d:%02d", min(23, max(0, hour)), min(59, max(0, minute)))
        }
        let cnNumerals: [(String, Int)] = [
            ("十二", 12), ("十一", 11), ("十", 10),
            ("九", 9), ("八", 8), ("七", 7), ("六", 6), ("五", 5), ("四", 4), ("三", 3), ("二", 2), ("两", 2), ("一", 1)
        ]
        for (word, val) in cnNumerals where trimmed.contains("\(word)点") {
            let hour = (isPM && val >= 1 && val <= 11) ? val + 12 : val
            let minute = trimmed.contains("\(word)点半") ? 30 : 0
            return String(format: "%02d:%02d", hour, minute)
        }
        if trimmed.contains("晚") { return "18:00" }
        if trimmed.contains("早") { return "08:30" }
        return "09:00"
    }

    private func parseScheduledTaskIntent(_ prompt: String) -> (title: String, cadence: TaskRepeatCadence, timeLabel: String)? {
        if prompt.hasPrefix("⏱ [定时任务：") { return nil }
        let trimmed = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasSuffix("?") || trimmed.hasSuffix("？") { return nil }
        let questionCues = ["怎么", "如何", "为什么", "是什么", "哪里", "多少", "代码", "架构", "实现", "原理", "报错", "修复"]
        let imperativeCues = ["创建", "新建", "帮我建", "帮我定", "设置一个", "安排一个", "开启定时"]
        if questionCues.contains(where: { trimmed.lowercased().contains($0) })
            && !imperativeCues.contains(where: { trimmed.contains($0) }) {
            return nil
        }
        let hasCue = trimmed.contains("定时任务")
            || ((trimmed.contains("每天") || trimmed.contains("每日") || trimmed.contains("每周") || trimmed.contains("工作日"))
                && (trimmed.contains("提醒") || trimmed.contains("推送") || trimmed.contains("汇总") || trimmed.contains("巡检") || trimmed.contains("简报") || trimmed.contains("总结")))
            || trimmed.contains("每4小时")
            || trimmed.contains("每 4 小时")
        guard hasCue else { return nil }

        let cadence: TaskRepeatCadence
        if trimmed.contains("工作日") { cadence = .WEEKDAYS }
        else if trimmed.contains("每周") || trimmed.contains("每星期") { cadence = .WEEKLY }
        else if trimmed.contains("每4小时") || trimmed.contains("每 4 小时") { cadence = .FOUR_HOURS }
        else if trimmed.contains("每天") || trimmed.contains("每日") { cadence = .DAILY }
        else { cadence = .ONCE }

        let timeLabel = parseClockTimeLabel(from: trimmed)
        let cleanTitle = trimmed.count > 16 ? String(trimmed.prefix(16)) + "…" : trimmed
        return (cleanTitle, cadence, timeLabel)
    }

    public var isActiveWorkspaceReadyForSend: Bool {
        if (!inMemory || liveDaemonURL != nil) && !daemonClient.isConnected {
            return false
        }
        return workspaceConnectionGeneration == 0
            || (isDaemonConnected && loadedWorkspaceHostId == (selectedRemoteHostId ?? localHostId))
    }

    @discardableResult
    public func sendChatMessage(
        _ text: String,
        attachments: [ComposerAttachment] = [],
        overrideModelName: String? = nil,
        targetSessionId: String? = nil,
        behavior: String = "auto"
    ) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !attachments.isEmpty else { return false }
        if hasFailedAttachments(attachments) {
            showToast(L("有附件上传失败，请点击重试或移除后再发送", "Some attachments failed to upload. Retry or remove them before sending."))
            return false
        }
        if hasUploadingAttachments(attachments) {
            showToast(L("附件正在上传中，请等待上传完成后再发送", "Attachments are still uploading. Wait for them to finish before sending."))
            return false
        }
        if !isActiveWorkspaceReadyForSend {
            showToast(L("未连接到电脑，未发送，已保留内容和附件", "Not connected to host; not sent — draft and attachments preserved"))
            return false
        }
        let sid = targetSessionId ?? activeSession()?.id ?? state.activeSessionId
        guard let sessionSnapshot = state.sessions.first(where: { $0.id == sid }),
              !sessionSnapshot.isLocked, !sessionSnapshot.isArchived else { return false }
        if sessionSnapshot.isRunning && !daemonClient.isConnected {
            showToast(L("未连接到电脑，未发送，已保留内容和附件", "Not connected to host; not sent — draft and attachments preserved"))
            return false
        }

        let userMsg = ChatMessage(
            id: nextUid("msg_u"),
            isUser: true,
            text: behavior == "steer" && !trimmed.isEmpty ? "\(steerPrefix)\(trimmed)" : trimmed,
            timestamp: "刚刚",
            attachments: attachments
        )
        let isFirst = sessionSnapshot.messages.isEmpty
        let rawTitle = !trimmed.isEmpty ? trimmed : (attachments.first?.name ?? "新对话")
        let autoTitle = rawTitle.count > 18 ? String(rawTitle.prefix(18)) + "…" : rawTitle

        if daemonClient.isConnected {
            let asstId = nextUid("msg_a")
            let effModel = overrideModelName ?? sessionSnapshot.modelName
            let effortText = formattedEffortLabel(provider: sessionSnapshot.providerName, model: effModel, effort: sessionSnapshot.reasoningEffort)
            let rawBehavior = behavior.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            let effectiveBehavior: String = if !sessionSnapshot.isRunning {
                rawBehavior == "steer" ? "steer" : "interrupt"
            } else if rawBehavior == "steer" || rawBehavior == "queue" || rawBehavior == "interrupt" {
                rawBehavior
            } else {
                state.midTurnSendMode == .STEER ? "steer" : "queue"
            }
            let isMidTurnQueue = sessionSnapshot.isRunning && effectiveBehavior == "queue"
            let cleanSteerText = stripSteerPrefix(trimmed).body.trimmingCharacters(in: .whitespacesAndNewlines)
            let steerUserMsg = ChatMessage(
                id: userMsg.id,
                isUser: true,
                text: (effectiveBehavior == "steer" && !cleanSteerText.isEmpty) ? "\(steerPrefix)\(cleanSteerText)" : trimmed,
                timestamp: userMsg.timestamp,
                attachments: userMsg.attachments
            )
            var updatedSessionCopy: ChatSession?
            commit { s in
                if let idx = s.sessions.firstIndex(where: { $0.id == sid }) {
                    if isFirst && !s.sessions[idx].hasCustomTitle {
                        s.sessions[idx].title = autoTitle
                    }
                    if let overrideModelName {
                        s.sessions[idx].modelName = overrideModelName
                    }
                    if isMidTurnQueue {
                        s.sessions[idx].queuedPrompts.append(BotQueuedPrompt(
                            id: nextUid("sqp"),
                            text: cleanSteerText,
                            createdAt: "刚刚",
                            isLockedDispatched: false,
                            bubbleId: userMsg.id,
                            attachments: attachments
                        ))
                    } else {
                        if sessionSnapshot.isRunning && effectiveBehavior == "steer",
                           let lastIdx = s.sessions[idx].messages.indices.last,
                           !s.sessions[idx].messages[lastIdx].isUser {
                            if s.sessions[idx].messages[lastIdx].text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                s.sessions[idx].messages[lastIdx].text = "_（已根据新引导切换执行方向）_"
                            } else {
                                s.sessions[idx].messages[lastIdx].text += "\n\n_（已接收实时引导，切换推进方向）_"
                            }
                        }
                        let asstPlaceholder = ChatMessage(
                            id: asstId,
                            isUser: false,
                            text: "",
                            timestamp: "刚刚",
                            modelTag: formattedModelTag(provider: sessionSnapshot.providerName, model: effModel, effort: sessionSnapshot.reasoningEffort),
                            attachments: [],
                            providerName: sessionSnapshot.providerName,
                            modelName: effModel,
                            effortLabel: effortText
                        )
                        s.sessions[idx].messages.append(contentsOf: [steerUserMsg, asstPlaceholder])
                        s.sessions[idx].isRunning = true
                        s.sessions[idx].activeMessageId = asstId
                        s.sessions[idx].updatedAt = "进行中"
                    }
                    s.sessions[idx].draftText = ""
                    s.sessions[idx].stagedAttachments = []
                    updatedSessionCopy = s.sessions[idx]
                }
            }
            if updatedSessionCopy != nil {
                let iso = state.sessionIsolationOverrides[sid]?.rawValue ?? state.defaultWorkspaceIsolation.rawValue
                Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                    guard let self, self.workspaceConnectionGeneration == workspace else { return }
                    let resolvedAttachments = await self.uploadAttachmentsIfNeeded(attachments)
                    guard self.workspaceConnectionGeneration == workspace else { return }
                    guard let latestSession = self.applyUploadedAttachments(
                        sessionId: sid,
                        messageId: steerUserMsg.id,
                        uploaded: resolvedAttachments
                    ), latestSession.messages.contains(where: { $0.id == steerUserMsg.id })
                        || latestSession.queuedPrompts.contains(where: { $0.bubbleId == steerUserMsg.id }) else {
                        return
                    }
                    struct ChatSendParams: Encodable, Sendable {
                        let sessionId: String
                        let session: WireChatSession
                        let text: String
                        let userMessageId: String
                        let assistantMessageId: String
                        let attachments: [WireAttachment]
                        let overrideModelName: String?
                        let isolationMode: String
                        let forceMultiAgent: Bool
                        let behavior: String
                    }
                    self.daemonClient.fireRPC(method: "chat.send", params: ChatSendParams(
                        sessionId: sid,
                        session: WireChatSession(domain: latestSession),
                        text: cleanSteerText,
                        userMessageId: steerUserMsg.id,
                        assistantMessageId: isMidTurnQueue ? "" : asstId,
                        attachments: resolvedAttachments.map(WireAttachment.fromDomain),
                        overrideModelName: overrideModelName,
                        isolationMode: iso,
                        forceMultiAgent: latestSession.multiAgentMode,
                        behavior: effectiveBehavior
                    ))
                }
            }
            return true
        }

        // Production runtime: preserve draft & attachments when daemon is disconnected.
        if !inMemory || liveDaemonURL != nil {
            showToast(L("未连接到电脑，未发送，已保留内容和附件", "Not connected to host; not sent — draft and attachments preserved"))
            return false
        }

        commit { s in
            if let idx = s.sessions.firstIndex(where: { $0.id == sid }) {
                if isFirst && !s.sessions[idx].hasCustomTitle {
                    s.sessions[idx].title = autoTitle
                }
                s.sessions[idx].messages.append(userMsg)
                s.sessions[idx].draftText = ""
                s.sessions[idx].stagedAttachments = []
                s.sessions[idx].updatedAt = "刚刚"
                s.sessions[idx].isRunning = true
                if !daemonClient.isConnected { s.sessions[idx].messageSeq += 1 }
            }
        }

        let finisher: @MainActor () -> Void = { [weak self] in
            guard let self else { return }
            self.completeChatMessageSimulation(
                sessionId: sid,
                trimmed: trimmed,
                attachments: attachments,
                overrideModelName: overrideModelName
            )
        }

        pendingReplyTasks[sid]?.cancel()
        pendingReplyFinishers[sid] = finisher
        pendingReplyTasks[sid] = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(160))
            guard !Task.isCancelled, let self else { return }
            if let run = self.pendingReplyFinishers.removeValue(forKey: sid) {
                self.pendingReplyTasks.removeValue(forKey: sid)
                run()
            }
        }
        return true
    }

    private func completeChatMessageSimulation(
        sessionId: String,
        trimmed: String,
        attachments: [ComposerAttachment],
        overrideModelName: String?
    ) {
        guard !daemonClient.isConnected else { return }
        guard let session = state.sessions.first(where: { $0.id == sessionId }) else { return }
        if session.isLocked || session.isArchived {
            commit { s in
                if let i = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                    s.sessions[i].isRunning = false
                }
            }
            return
        }

        var effectiveProvider = session.providerName
        var effectiveModel = session.modelName
        if let ov = overrideModelName {
            effectiveProvider = modelCatalog.first { $0.name == ov || $0.slug == ov }?.provider ?? session.providerName
            effectiveModel = ov
        } else if !state.providerSubscriptions.contains(where: { $0.provider == session.providerName && $0.isEnabled }) {
            let fallbackProv = state.providerSubscriptions.first { $0.isEnabled }?.provider ?? session.providerName
            let fallbackModel = modelCatalog.first { $0.provider == fallbackProv }?.name ?? session.modelName
            effectiveProvider = fallbackProv
            effectiveModel = fallbackModel
        }

        let effectiveEffort = coerceEffortForModel(providerName: effectiveProvider, modelName: effectiveModel, requested: session.reasoningEffort)
        let projectName = session.projectId.flatMap { pid in state.projects.first { $0.id == pid }?.name }
        let parsedSchedule = (!trimmed.isEmpty && session.parentSessionId == nil) ? parseScheduledTaskIntent(trimmed) : nil
        let useMultiAgent = parsedSchedule == nil && session.parentSessionId == nil && session.multiAgentMode

        commit { s in
            var spawnedChildren: [ChatSession] = []
            let replyMsg: ChatMessage

            if let sch = parsedSchedule {
                let createdTask = ScheduledTaskItem(
                    id: nextUid("task"),
                    sessionId: session.id,
                    title: sch.title,
                    prompt: trimmed,
                    cadence: sch.cadence,
                    timeLabel: sch.timeLabel,
                    modelName: effectiveModel,
                    isEnabled: true,
                    nextRunLabel: nextRunLabel(for: sch.cadence, timeLabel: sch.timeLabel)
                )
                s.scheduledTasks.insert(createdTask, at: 0)
                let scopeLabel = projectName != nil ? "项目 `\(projectName!)`" : "独立会话"
                replyMsg = ChatMessage(
                    id: nextUid("msg_a"),
                    isUser: false,
                    text: "### 已创建定时任务「\(createdTask.title)」\n\n- **归属**：\(scopeLabel)\n- **下次触发**：\(createdTask.nextRunLabel)",
                    timestamp: "刚刚",
                    modelTag: "\(effectiveProvider) · \(effectiveModel)",
                    providerName: effectiveProvider,
                    modelName: effectiveModel,
                    effortLabel: formattedEffortLabel(provider: effectiveProvider, model: effectiveModel, effort: effectiveEffort)
                )
            } else if useMultiAgent {
                let goalLabel = !trimmed.isEmpty ? trimmed : (attachments.isEmpty ? "当前任务" : attachments.map(\.name).joined(separator: "、"))
                let shortGoal = goalLabel.count > 26 ? String(goalLabel.prefix(26)) + "…" : goalLabel
                let (rProv, rMod) = pickWorkerEngine(preferredProvider: "Claude", preferredModel: "Claude 4.6 Sonnet", fallbackProvider: effectiveProvider, fallbackModel: effectiveModel)
                let (iProv, iMod) = pickWorkerEngine(preferredProvider: "ChatGPT", preferredModel: "GPT-5.4 Pro", fallbackProvider: effectiveProvider, fallbackModel: effectiveModel)
                let (vProv, vMod) = pickWorkerEngine(preferredProvider: "Antigravity", preferredModel: "Gemini 3.1 Pro", fallbackProvider: effectiveProvider, fallbackModel: effectiveModel)

                spawnedChildren = [
                    ChatSession(
                        id: nextUid("sa"),
                        title: "上下文与结构调研",
                        projectId: session.projectId,
                        groupLabel: session.groupLabel,
                        modelName: rMod,
                        updatedAt: "刚刚",
                        messages: [
                            ChatMessage(id: nextUid("sa_u"), isUser: true, text: "在只读沙箱梳理「\(shortGoal)」的关联模块与边界约束。", timestamp: "刚刚"),
                            ChatMessage(id: nextUid("sa_a"), isUser: false, text: "### 只读调研结论\n\n- 已完成 **\(shortGoal)** 上下文检索与边界锁定，无跨层循环依赖。", timestamp: "刚刚", providerName: rProv, modelName: rMod, effortLabel: "中")
                        ],
                        providerName: rProv,
                        reasoningEffort: .MEDIUM,
                        permission: .READ_ONLY,
                        fastMode: false,
                        planMode: false,
                        multiAgentMode: false,
                        parentSessionId: session.id,
                        subagentStatus: .COMPLETED,
                        subagentRoleBadge: "只读调研",
                        isolationBadge: "只读沙箱",
                        durationLabel: "4.2s",
                        hasCustomTitle: true,
                        messageSeq: 2
                    ),
                    ChatSession(
                        id: nextUid("sa"),
                        title: "方案起草与隔离实施",
                        projectId: session.projectId,
                        groupLabel: session.groupLabel,
                        modelName: iMod,
                        updatedAt: "刚刚",
                        messages: [
                            ChatMessage(id: nextUid("sa_u"), isUser: true, text: "在隔离 Worktree 内起草「\(shortGoal)」核心改动草案。", timestamp: "刚刚"),
                            ChatMessage(id: nextUid("sa_a"), isUser: false, text: "### 方案与隔离改动（`wt/agent-2`）\n\n- 完成 **\(shortGoal)** 主流程拆解与最小侵入改造（`+64 -19`）。", timestamp: "刚刚", providerName: iProv, modelName: iMod, effortLabel: "高")
                        ],
                        providerName: iProv,
                        reasoningEffort: .HIGH,
                        permission: session.permission,
                        fastMode: false,
                        planMode: false,
                        multiAgentMode: false,
                        parentSessionId: session.id,
                        subagentStatus: .NEEDS_REVIEW,
                        subagentRoleBadge: "代码实施",
                        isolationBadge: "wt/agent-2",
                        diffAdded: 64,
                        diffRemoved: 19,
                        durationLabel: "9.6s",
                        hasCustomTitle: true,
                        messageSeq: 2
                    ),
                    ChatSession(
                        id: nextUid("sa"),
                        title: "独立审查与交叉核验",
                        projectId: session.projectId,
                        groupLabel: session.groupLabel,
                        modelName: vMod,
                        updatedAt: "刚刚",
                        messages: [
                            ChatMessage(id: nextUid("sa_u"), isUser: true, text: "从独立视角审查「\(shortGoal)」的改动完备性与深浅色兼容。", timestamp: "刚刚"),
                            ChatMessage(id: nextUid("sa_a"), isUser: false, text: "### 独立交叉审查意见\n\n- 已复核边界情形与排版规范，未发现阻断项。", timestamp: "刚刚", providerName: vProv, modelName: vMod, effortLabel: "高")
                        ],
                        providerName: vProv,
                        reasoningEffort: .HIGH,
                        permission: .READ_ONLY,
                        fastMode: false,
                        planMode: false,
                        multiAgentMode: false,
                        parentSessionId: session.id,
                        subagentStatus: .COMPLETED,
                        subagentRoleBadge: "交叉审查",
                        isolationBadge: "验证沙箱",
                        durationLabel: "5.4s",
                        hasCustomTitle: true,
                        messageSeq: 2
                    )
                ]

                replyMsg = ChatMessage(
                    id: nextUid("msg_a"),
                    isUser: false,
                    text: [
                        "已分派 **\(spawnedChildren.count) 个子代理**协同推进 **\(goalLabel)**：",
                        "",
                        "1. **\(spawnedChildren[0].title)**（`\(spawnedChildren[0].modelName)`）：只读调研完成。",
                        "2. **\(spawnedChildren[1].title)**（`\(spawnedChildren[1].modelName)` · `+64 -19`）：在隔离 Worktree 产出改动方案。",
                        "3. **\(spawnedChildren[2].title)**（`\(spawnedChildren[2].modelName)`）：独立边界验证通过。",
                        "",
                        "> 点击底部 **子代理胶囊** 或展开右侧检查器即可切入查看。"
                    ].joined(separator: "\n"),
                    timestamp: "刚刚",
                    providerName: effectiveProvider,
                    modelName: effectiveModel,
                    effortLabel: formattedEffortLabel(provider: effectiveProvider, model: effectiveModel, effort: effectiveEffort)
                )
            } else {
                replyMsg = buildAssistantReply(
                    prompt: trimmed,
                    provider: effectiveProvider,
                    model: effectiveModel,
                    effort: effectiveEffort,
                    permission: session.permission,
                    fastMode: session.fastMode,
                    planMode: session.planMode,
                    attachments: attachments,
                    projectName: projectName
                )
            }

            guard let curIdx = s.sessions.firstIndex(where: { $0.id == sessionId }) else { return }
            var updated = s.sessions[curIdx]
            updated.isRunning = false
            updated.hasUnreadCompletion = (updated.id != s.activeSessionId)
            updated.updatedAt = "刚刚"
            if updated.parentSessionId != nil {
                updated.subagentStatus = .COMPLETED
                updated.durationLabel = "已完成"
            }
            updated.messages.append(replyMsg)
            if !daemonClient.isConnected { updated.messageSeq += 1 }

            if updated.parentSessionId == nil {
                let existingChildren = s.sessions.filter { $0.parentSessionId == updated.id }
                let others = s.sessions.filter { $0.id != updated.id && $0.parentSessionId != updated.id }
                s.sessions = [updated] + spawnedChildren + existingChildren + others
            } else {
                s.sessions[curIdx] = updated
            }
        }
    }

    public static func fullCopyText(for msg: ChatMessage) -> String {
        guard let rawSnippet = msg.codeSnippet,
              !rawSnippet.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return msg.text
        }
        let lang = msg.codeLanguage?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let fenced = "```\(lang)\n\(rawSnippet)\n```"
        if msg.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return fenced
        }
        return "\(msg.text)\n\n\(fenced)"
    }

    public static func hasValidPrecedingUserPrompt(in messages: [ChatMessage], forAssistantAt idx: Int) -> Bool {
        guard idx > 0, idx < messages.count, !messages[idx].isUser else { return false }
        guard let prevUser = messages.prefix(idx).last(where: { $0.isUser }) else { return false }
        return !prevUser.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !prevUser.attachments.isEmpty
    }

    public func canRegenerateAssistantMessage(_ session: ChatSession, assistantMessageId: String? = nil) -> Bool {
        guard !session.isLocked, !session.isArchived, !session.messages.isEmpty else { return false }
        let targetIdx: Int? = if let mid = assistantMessageId {
            session.messages.firstIndex { $0.id == mid && !$0.isUser }
        } else {
            session.messages.lastIndex { !$0.isUser }
        }
        guard let idx = targetIdx else { return false }
        return Self.hasValidPrecedingUserPrompt(in: session.messages, forAssistantAt: idx)
    }

    @discardableResult
    public func regenerateAssistantMessage(_ sessionId: String, assistantMessageId: String? = nil) -> Bool {
        guard let session = state.sessions.first(where: { $0.id == sessionId }),
              !session.isLocked, !session.isArchived, !session.messages.isEmpty else { return false }
        let targetIdx: Int? = if let mid = assistantMessageId {
            session.messages.firstIndex { $0.id == mid && !$0.isUser }
        } else {
            session.messages.lastIndex { !$0.isUser }
        }
        guard let idx = targetIdx,
              Self.hasValidPrecedingUserPrompt(in: session.messages, forAssistantAt: idx) else { return false }
        if !inMemory || liveDaemonURL != nil {
            guard daemonClient.isConnected,
                  workspaceConnectionGeneration == 0 || (isDaemonConnected && loadedWorkspaceHostId == (selectedRemoteHostId ?? localHostId)) else {
                showToast(L("请先连接当前电脑", "Connect to the active host first"))
                return false
            }
        }
        if daemonClient.isConnected {
            let asstId = session.messages[idx].id
            Task { @MainActor [weak self] in
                guard let self else { return }
                let res = await self.daemonClient.regenerateChat(sessionId: sessionId, assistantMessageId: asstId)
                if !res.ok {
                    let detail = res.error?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    self.showToast(
                        detail.isEmpty
                            ? L("重新生成失败，已保留原回复", "Regenerate failed; original reply preserved")
                            : L("重新生成失败：\(detail)", "Regenerate failed: \(detail)")
                    )
                }
            }
            return true
        }
        let prevUser = session.messages.prefix(idx).last { $0.isUser }
        let eff = coerceEffortForModel(providerName: session.providerName, modelName: session.modelName, requested: session.reasoningEffort)
        let projName = session.projectId.flatMap { pid in state.projects.first { $0.id == pid }?.name }
        let fresh = buildAssistantReply(
            prompt: prevUser?.text ?? "",
            provider: session.providerName,
            model: session.modelName,
            effort: eff,
            permission: session.permission,
            fastMode: session.fastMode,
            planMode: session.planMode,
            attachments: prevUser?.attachments ?? [],
            projectName: projName
        )
        commit { s in
            if let si = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[si].updatedAt = "刚刚"
                if !daemonClient.isConnected { s.sessions[si].messageSeq += 1 }
                s.sessions[si].messages[idx] = fresh
            }
        }
        return true
    }

    @discardableResult
    public func editAndResendUserMessage(_ sessionId: String, userMessageId: String, newText: String) -> Bool {
        let clean = newText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let session = state.sessions.first(where: { $0.id == sessionId }),
              !session.isLocked, !session.isArchived,
              let msgIdx = session.messages.firstIndex(where: { $0.id == userMessageId && $0.isUser }) else { return false }
        let origAttachments = session.messages[msgIdx].attachments
        guard !clean.isEmpty || !origAttachments.isEmpty else { return false }
        if (!inMemory || liveDaemonURL != nil) || workspaceConnectionGeneration > 0 {
            guard daemonClient.isConnected,
                  workspaceConnectionGeneration == 0 || (isDaemonConnected && loadedWorkspaceHostId == (selectedRemoteHostId ?? localHostId)) else {
                showToast(L("请先连接当前电脑", "Connect to the active host first"))
                return false
            }
        }

        pendingReplyTasks[sessionId]?.cancel()
        pendingReplyTasks.removeValue(forKey: sessionId)
        pendingReplyFinishers.removeValue(forKey: sessionId)
        if daemonClient.isConnected {
            let userMsgId = nextUid("msg_u")
            let asstMsgId = nextUid("msg_a")
            Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                guard let self, self.workspaceConnectionGeneration == workspace else { return }
                let uploaded = await self.uploadAttachmentsIfNeeded(origAttachments)
                guard self.workspaceConnectionGeneration == workspace,
                      !uploaded.contains(where: { $0.uploadStatus == .failed }) else { return }
                let ok = await self.daemonClient.editResendChat(
                    sessionId: sessionId, userMessageId: userMessageId, newText: clean,
                    newUserMessageId: userMsgId, assistantMessageId: asstMsgId, attachments: uploaded
                )
                if !ok && self.workspaceConnectionGeneration == workspace {
                    self.showToast(L("未能确认重发，请检查对话", "Resend unconfirmed. Check the conversation."))
                }
            }
            return true
        }
        commit { s in
            if let si = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[si].isRunning = false
                s.sessions[si].messages = Array(s.sessions[si].messages.prefix(msgIdx))
                if !daemonClient.isConnected { s.sessions[si].messageSeq += 1 }
            }
        }
        sendChatMessage(clean, attachments: origAttachments, targetSessionId: sessionId)
        return true
    }

    @discardableResult
    public func deleteChatMessage(_ sessionId: String, messageId: String) -> Bool {
        guard let si = state.sessions.firstIndex(where: { $0.id == sessionId }),
              !state.sessions[si].isLocked, !state.sessions[si].isArchived, !state.sessions[si].isRunning else { return false }
        let before = state.sessions[si].messages.count
        let kept = state.sessions[si].messages.filter { $0.id != messageId }
        guard kept.count != before else { return false }
        commit { s in
            if let idx = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[idx].messages = kept
                s.sessions[idx].updatedAt = "刚刚"
                if !daemonClient.isConnected { s.sessions[idx].messageSeq += 1 }
            }
        }
        syncSessionToDaemon(sessionId)
        return true
    }

    @discardableResult
    public func forkSessionFromMessage(
        sourceSessionId: String,
        upToMessageId: String?,
        targetProjectId: String?
    ) -> ChatSession {
        let source = state.sessions.first { $0.id == sourceSessionId } ?? activeSession() ?? SeedData.createInitialState().sessions[0]
        let sliceEnd: Int = if let mid = upToMessageId, let idx = source.messages.firstIndex(where: { $0.id == mid }) {
            idx + 1
        } else {
            source.messages.count
        }
        let sliced = source.messages.prefix(sliceEnd).enumerated().map { idx, m in
            var copy = m
            copy.id = nextUid("msg_f_\(idx)")
            return copy
        }
        let sourceProjName = source.projectId.flatMap { pid in state.projects.first { $0.id == pid }?.name }
        let targetProj = targetProjectId.flatMap { pid in state.projects.first { $0.id == pid } }
        let baseTitle = source.title.replacingOccurrences(of: " · 分叉", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
        let shortTitle = baseTitle.count > 15 ? String(baseTitle.prefix(15)) + "…" : baseTitle
        let forked = ChatSession(
            id: nextUid("sess_fork"),
            title: "\(shortTitle) · 分叉",
            projectId: targetProj?.id,
            groupLabel: targetProj?.name ?? "今天",
            modelName: source.modelName,
            updatedAt: "刚刚",
            messages: sliced,
            providerName: source.providerName,
            reasoningEffort: source.reasoningEffort,
            permission: source.permission,
            fastMode: source.fastMode,
            planMode: source.planMode,
            multiAgentMode: source.multiAgentMode,
            forkedFromLabel: "分叉自 \(sourceProjName ?? "独立会话")",
            hasCustomTitle: true,
            messageSeq: sliced.count
        )
        commit { s in
            s.activeDockId = SeedData.coreChatId
            s.chatSubPage = .CHAT
            s.viewingProjectId = nil
            s.activeSessionId = forked.id
            if targetProj == nil { s.lastStandaloneSessionId = forked.id }
            s.sessions.insert(forked, at: 0)
        }
        if daemonClient.isConnected {
            daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: forked))
        }
        return forked
    }

    @discardableResult
    public func forkSessionToNewProject(
        sourceSessionId: String,
        upToMessageId: String?,
        newProjectName: String,
        subtitle: String = "由会话分叉创建"
    ) -> (project: ProjectItem, session: ChatSession) {
        let project = createProjectRecordOnly(name: newProjectName, subtitle: subtitle)
        let session = forkSessionFromMessage(sourceSessionId: sourceSessionId, upToMessageId: upToMessageId, targetProjectId: project.id)
        return (project, session)
    }

    // MARK: - Subagents

    @discardableResult
    public func openConversationLink(_ rawTarget: String) -> Bool {
        var convId = rawTarget.trimmingCharacters(in: .whitespacesAndNewlines)
        if convId.lowercased().hasPrefix("conversation://") {
            convId = String(convId.dropFirst("conversation://".count))
        }
        convId = convId.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if let q = convId.firstIndex(of: "?") { convId = String(convId[..<q]) }
        if let h = convId.firstIndex(of: "#") { convId = String(convId[..<h]) }
        guard !convId.isEmpty else { return false }

        let match = state.sessions.first(where: { !$0.isArchived && ($0.providerSessionId == convId || $0.id == convId) })
            ?? state.sessions.first(where: { $0.providerSessionId == convId || $0.id == convId })
        guard let target = match else { return false }

        if target.isArchived {
            _ = toggleSessionArchived(target.id)
        }
        selectDockItem(SeedData.coreChatId)
        selectSession(target.id)
        return true
    }

    @discardableResult
    public func detachSubagent(_ subagentId: String) -> Bool {
        guard let sub = state.sessions.first(where: { $0.id == subagentId && $0.parentSessionId != nil }) else { return false }
        let parentTitle = state.sessions.first { $0.id == sub.parentSessionId }?.title ?? "父代理"
        commit { s in
            if let i = s.sessions.firstIndex(where: { $0.id == subagentId }) {
                s.sessions[i].parentSessionId = nil
                s.sessions[i].forkedFromLabel = "分离自 · \(parentTitle)"
                s.sessions[i].updatedAt = "刚刚"
            }
        }
        syncSessionToDaemon(subagentId)
        return true
    }

    @discardableResult
    public func archiveSubagent(_ subagentId: String) -> Bool {
        toggleSessionArchived(subagentId)
    }

    @discardableResult
    public func archiveFinishedSubagents(parentSessionId: String) -> Int {
        let finishedIds = Set(state.sessions.filter {
            $0.parentSessionId == parentSessionId && !$0.isArchived && ($0.subagentStatus == .COMPLETED || $0.subagentStatus == .FAILED)
        }.map(\.id))
        guard !finishedIds.isEmpty else { return 0 }
        commit { s in
            if finishedIds.contains(s.activeSessionId) {
                s.activeSessionId = parentSessionId
            }
            for i in s.sessions.indices where finishedIds.contains(s.sessions[i].id) {
                s.sessions[i].isArchived = true
                s.sessions[i].isPinned = false
                s.sessions[i].hasUnreadCompletion = false
            }
        }
        syncSessionsToDaemon(finishedIds)
        return finishedIds.count
    }

    // MARK: - Slash Commands

    public func matchSlashCommands(_ rawInput: String) -> [SlashCommandMeta] {
        let trimmed = rawInput.trimmingCharacters(in: .whitespaces)
        guard trimmed.hasPrefix("/") else { return [] }
        let after = String(trimmed.dropFirst())
        guard !after.contains(" ") && !after.contains("\n") else { return [] }
        if after.isEmpty { return SeedData.slashCommands }
        let lowerAfter = after.lowercased()
        return SeedData.slashCommands.compactMap { cmd -> (SlashCommandMeta, Int)? in
            let name = String(cmd.command.dropFirst())
            let prefixBonus = (name.lowercased().hasPrefix(lowerAfter) || cmd.title.lowercased().hasPrefix(lowerAfter)) ? 10_000 : 0
            let fuzzy = FuzzyMatcher.score(query: after, candidate: "\(name) \(cmd.title) \(cmd.keywords)")
            return (prefixBonus > 0 || fuzzy > 0) ? (cmd, prefixBonus + fuzzy) : nil
        }
        .sorted { $0.1 > $1.1 }
        .map(\.0)
    }

    public func executeSlashCommand(
        _ rawInput: String,
        targetSessionId: String? = nil,
        viewingProjectOverride: String? = nil,
        attachments: [ComposerAttachment] = []
    ) -> (commandId: SlashCommandId, feedback: String?, openModelSheet: Bool, openScheduleDialog: Bool)? {
        let trimmed = rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("/") else { return nil }
        let parts = trimmed.split(maxSplits: 1, omittingEmptySubsequences: false) { $0 == " " || $0 == "\n" }
        let token = String(parts[0]).lowercased()
        let argText = parts.count > 1 ? String(parts[1]).trimmingCharacters(in: .whitespacesAndNewlines) : ""
        guard let meta = SeedData.slashCommands.first(where: { $0.command == token }) else { return nil }
        let resolvedSessionId = targetSessionId ?? (viewingProjectOverride == nil ? activeSession()?.id : nil)

        switch meta.id {
        case .PLAN:
            if !argText.isEmpty || !attachments.isEmpty {
                let cur = currentSessionModelConfig(sessionIdOverride: resolvedSessionId)
                setActiveSessionModelConfig(providerName: cur.providerName, modelName: cur.modelName, effort: cur.reasoningEffort, permission: cur.permission, targetSessionId: resolvedSessionId, fastMode: cur.fastMode, planMode: true, multiAgentMode: cur.multiAgentMode)
                if let pid = viewingProjectOverride {
                    startNewChatInProject(pid, firstMessageText: argText, attachments: attachments)
                } else if let sid = resolvedSessionId {
                    sendChatMessage(argText, attachments: attachments, targetSessionId: sid)
                }
                return (meta.id, nil, false, false)
            }
            let next = toggleSessionPlanMode(targetSessionId: resolvedSessionId)
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            return (meta.id, next ? "已开启计划模式（Plan Mode）" : "已切换回正常执行模式", false, false)

        case .AGENTS:
            if !argText.isEmpty || !attachments.isEmpty {
                let cur = currentSessionModelConfig(sessionIdOverride: resolvedSessionId)
                setActiveSessionModelConfig(providerName: cur.providerName, modelName: cur.modelName, effort: cur.reasoningEffort, permission: cur.permission, targetSessionId: resolvedSessionId, fastMode: cur.fastMode, planMode: cur.planMode, multiAgentMode: true)
                if let pid = viewingProjectOverride {
                    startNewChatInProject(pid, firstMessageText: argText, attachments: attachments)
                } else if let sid = resolvedSessionId {
                    sendChatMessage(argText, attachments: attachments, targetSessionId: sid)
                }
                return (meta.id, nil, false, false)
            }
            let next = toggleSessionMultiAgentMode(targetSessionId: resolvedSessionId)
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            return (meta.id, next ? "已开启多 Agent 协同模式" : "已切换回单 Agent 模式", false, false)

        case .COMPACT:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            guard let sid = resolvedSessionId else {
                return (meta.id, "先发起对话后即可压缩上下文", false, false)
            }
            let saved = compactActiveSessionContext(sessionId: sid)
            return (meta.id, saved > 0 ? "已压缩上下文，节省约 \(formatTokenCount(saved)) tokens" : "当前上下文已经足够精简", false, false)

        case .NEW:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            let projId = viewingProjectOverride ?? activeSession()?.projectId
            let created = createSession(projectId: projId)
            if !argText.isEmpty || !attachments.isEmpty {
                sendChatMessage(argText, attachments: attachments, targetSessionId: created.id)
            }
            return (meta.id, (argText.isEmpty && attachments.isEmpty) ? "已新建对话" : nil, false, false)

        case .MODEL:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            if !argText.isEmpty {
                let best = modelCatalog
                    .filter { isProviderEnabled($0.provider) }
                    .map { opt -> (ModelOption, Int) in
                        let s = max(
                            FuzzyMatcher.score(query: argText, candidate: opt.name),
                            FuzzyMatcher.score(query: argText, candidate: "\(opt.provider) \(opt.name)")
                        )
                        return (opt, s)
                    }
                    .filter { $0.1 > 0 }
                    .max { $0.1 < $1.1 }?.0
                if let best {
                    let cur = currentSessionModelConfig(sessionIdOverride: resolvedSessionId)
                    setActiveSessionModelConfig(
                        providerName: best.provider,
                        modelName: best.name,
                        effort: resolveEffortForModelSwitch(
                            providerName: best.provider,
                            modelName: best.name,
                            fromProvider: cur.providerName,
                            fromModel: cur.modelName,
                            currentEffort: cur.reasoningEffort
                        ),
                        permission: cur.permission,
                        targetSessionId: resolvedSessionId,
                        fastMode: cur.fastMode && best.supportsFastMode,
                        planMode: cur.planMode,
                        multiAgentMode: cur.multiAgentMode
                    )
                    return (meta.id, "已切换模型至 \(best.provider) · \(best.name)", false, false)
                }
            }
            return (meta.id, nil, true, false)

        case .FAST:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            let cur = currentSessionModelConfig(sessionIdOverride: resolvedSessionId)
            guard let opt = modelOptionFor(providerName: cur.providerName, modelName: cur.modelName), opt.supportsFastMode else {
                if !argText.isEmpty || !attachments.isEmpty {
                    if let pid = viewingProjectOverride {
                        startNewChatInProject(pid, firstMessageText: argText, attachments: attachments)
                    } else if let sid = resolvedSessionId {
                        sendChatMessage(argText, attachments: attachments, targetSessionId: sid)
                    }
                }
                return (meta.id, "\(cur.modelName) 暂不支持 Fast 模式", false, false)
            }
            if !argText.isEmpty || !attachments.isEmpty {
                setActiveSessionModelConfig(providerName: cur.providerName, modelName: cur.modelName, effort: cur.reasoningEffort, permission: cur.permission, targetSessionId: resolvedSessionId, fastMode: true, planMode: cur.planMode, multiAgentMode: cur.multiAgentMode)
                if let pid = viewingProjectOverride {
                    startNewChatInProject(pid, firstMessageText: argText, attachments: attachments)
                } else if let sid = resolvedSessionId {
                    sendChatMessage(argText, attachments: attachments, targetSessionId: sid)
                }
                return (meta.id, nil, false, false)
            }
            let nextFast = !cur.fastMode
            setActiveSessionModelConfig(providerName: cur.providerName, modelName: cur.modelName, effort: cur.reasoningEffort, permission: cur.permission, targetSessionId: resolvedSessionId, fastMode: nextFast, planMode: cur.planMode, multiAgentMode: cur.multiAgentMode)
            return (meta.id, nextFast ? "已开启 Fast 极速通道" : "已关闭 Fast 模式", false, false)

        case .SCHEDULE:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            if !argText.isEmpty {
                let task = createScheduledTask(title: "", prompt: argText, cadence: .DAILY, timeLabel: parseClockTimeLabel(from: argText), targetSessionId: resolvedSessionId)
                return (meta.id, "已创建定时任务「\(task.title)」· \(task.nextRunLabel)", false, false)
            }
            return (meta.id, nil, false, true)

        case .FORK:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            if viewingProjectOverride == nil,
               let srcId = resolvedSessionId,
               let src = state.sessions.first(where: { $0.id == srcId && !$0.isArchived }) {
                let forked = forkSessionFromMessage(sourceSessionId: src.id, upToMessageId: src.messages.last?.id, targetProjectId: src.projectId)
                if !argText.isEmpty || !attachments.isEmpty {
                    sendChatMessage(argText, attachments: attachments, targetSessionId: forked.id)
                    return (meta.id, nil, false, false)
                }
                return (meta.id, "已从当前节点分叉出新分支", false, false)
            }
            return (meta.id, "请进入具体会话后再分叉", false, false)

        case .CLEAR:
            updateComposerDraftText(sessionId: resolvedSessionId, viewingProjId: viewingProjectOverride, text: "")
            if viewingProjectOverride == nil, let sid = resolvedSessionId {
                let cleared = clearSessionMessages(sessionId: sid)
                return (meta.id, cleared ? "已清空当前对话记录" : "当前对话已为空", false, false)
            }
            return (meta.id, "当前暂无可清空记录", false, false)
        }
    }

    // MARK: - Projects CRUD

    public func buildDefaultProjectPath(_ projectName: String) -> String {
        let slug = projectName.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .replacingOccurrences(of: " ", with: "-")
        let cleanSlug = slug.isEmpty ? "project-\(state.projects.count + 1)" : slug
        var root = state.defaultProjectsRootPath.trimmingCharacters(in: .whitespacesAndNewlines)
        while root.count > 1 && root.hasSuffix("/") { root.removeLast() }
        if root.isEmpty { root = "~/Workspace" }
        return "\(root)/\(cleanSlug)"
    }

    @discardableResult
    public func createProjectRecordOnly(name: String, subtitle: String = "", workspacePath: String? = nil) -> ProjectItem {
        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedName = cleanName.isEmpty ? "project-\(state.projects.count + 1)" : cleanName
        let cleanSub = subtitle.trimmingCharacters(in: .whitespacesAndNewlines)
        let palette = ["#1F6F58", "#4338CA", "#2B6CB0", "#BE185D", "#B45309"]
        let accent = palette[state.projects.count % palette.count]
        let defaultBranch = "main"
        var customPath = workspacePath?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        while customPath.count > 1 && customPath.hasSuffix("/") { customPath.removeLast() }
        let resolvedPath = customPath.isEmpty ? buildDefaultProjectPath(resolvedName) : customPath
        let proj = ProjectItem(
            id: nextUid("proj"),
            name: resolvedName,
            branch: defaultBranch,
            subtitle: cleanSub.isEmpty ? "原生桌面工程" : cleanSub,
            accentColor: accent,
            isPinned: false,
            workspacePath: resolvedPath
        )
        let tile = PinnableTile(
            id: "tile_\(proj.id)",
            title: proj.name,
            subtitle: cleanSub.isEmpty ? "项目快捷入口 · \(proj.branch)" : cleanSub,
            badge: "项目",
            icon: .FOLDER,
            accentColor: proj.accentColor,
            kind: .PROJECT,
            targetId: proj.id
        )
        commit { s in
            s.projects.insert(proj, at: 0)
            s.pinnableTiles.append(tile)
        }
        if daemonClient.isConnected {
            daemonClient.fireRPC(method: "project.create", params: WireProject(domain: proj))
        }
        return proj
    }

    @discardableResult
    public func createProject(name: String, subtitle: String = "", fromProjectsHub: Bool? = nil) -> ProjectItem {
        let project = createProjectRecordOnly(name: name, subtitle: subtitle)
        let shouldOpenOverview = fromProjectsHub ?? (state.chatSubPage == .PROJECTS_HUB)
        if shouldOpenOverview {
            openProjectOverview(project.id, fromProjectsHub: true)
        }
        return project
    }

    @discardableResult
    public func startNewChatInProject(
        _ projectId: String,
        firstMessageText: String,
        attachments: [ComposerAttachment] = []
    ) -> ChatSession? {
        let trimmed = firstMessageText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !attachments.isEmpty else { return nil }
        if hasFailedAttachments(attachments) {
            showToast(L("有附件上传失败，请点击重试或移除后再发送", "Some attachments failed to upload. Retry or remove them before sending."))
            return nil
        }
        if hasUploadingAttachments(attachments) {
            showToast(L("附件正在上传中，请等待上传完成后再发送", "Attachments are still uploading. Wait for them to finish before sending."))
            return nil
        }
        if !isActiveWorkspaceReadyForSend {
            showToast(L("未连接到电脑，未发送，已保留内容和附件", "Not connected to host; not sent — draft and attachments preserved"))
            return nil
        }
        commit { s in
            s.projectDrafts.removeValue(forKey: projectId)
            s.projectAttachments.removeValue(forKey: projectId)
        }
        createSession(projectId: projectId)
        _ = sendChatMessage(trimmed, attachments: attachments)
        return activeSession()
    }

    @discardableResult
    public func toggleProjectPinned(_ projectId: String) -> Bool {
        guard let idx = state.projects.firstIndex(where: { $0.id == projectId }) else { return false }
        let next = !state.projects[idx].isPinned
        commit { s in
            if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                s.projects[i].isPinned = next
            }
        }
        syncProjectToDaemon(projectId)
        return next
    }

    public static let defaultProjectSectionName = "项目"

    public func effectiveProjectSection(_ project: ProjectItem) -> String {
        let trimmed = project.sectionName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? Self.defaultProjectSectionName : trimmed
    }

    public func projectSectionNames() -> [String] {
        var result: [String] = [Self.defaultProjectSectionName]
        for custom in state.customProjectSections ?? [] {
            let clean = custom.trimmingCharacters(in: .whitespacesAndNewlines)
            if !clean.isEmpty && !result.contains(clean) {
                result.append(clean)
            }
        }
        for proj in state.projects {
            let sec = effectiveProjectSection(proj)
            if !result.contains(sec) {
                result.append(sec)
            }
        }
        return result
    }

    @discardableResult
    public func setProjectSection(_ projectId: String, sectionName: String?) -> Bool {
        guard state.projects.contains(where: { $0.id == projectId }) else { return false }
        let clean = sectionName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let stored: String? = (clean.isEmpty || clean == Self.defaultProjectSectionName) ? nil : clean
        commit { s in
            if let stored {
                var sections = s.customProjectSections ?? []
                if !sections.contains(stored) {
                    sections.append(stored)
                }
                s.customProjectSections = sections
            }
            if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                s.projects[i].sectionName = stored
            }
        }
        syncProjectToDaemon(projectId)
        return true
    }

    @discardableResult
    public func createProjectSection(_ name: String, assignProjectId: String? = nil) -> String? {
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        commit { s in
            if clean != Self.defaultProjectSectionName {
                var sections = s.customProjectSections ?? []
                if !sections.contains(clean) {
                    sections.append(clean)
                }
                s.customProjectSections = sections
            }
            if let pid = assignProjectId, let i = s.projects.firstIndex(where: { $0.id == pid }) {
                s.projects[i].sectionName = clean == Self.defaultProjectSectionName ? nil : clean
            }
        }
        if let pid = assignProjectId {
            syncProjectToDaemon(pid)
        }
        return clean
    }

    @discardableResult
    public func archiveProjectSessions(_ projectId: String) -> Int {
        guard state.projects.contains(where: { $0.id == projectId }) else { return 0 }
        let rootTargets = state.sessions.filter {
            $0.projectId == projectId && !$0.isArchived && $0.parentSessionId == nil
        }
        guard !rootTargets.isEmpty else { return 0 }
        let rootIds = Set(rootTargets.map(\.id))
        var allArchivedIds = Set<String>()
        for sess in state.sessions where (sess.projectId == projectId && !sess.isArchived) || (sess.parentSessionId != nil && rootIds.contains(sess.parentSessionId!)) {
            allArchivedIds.insert(sess.id)
        }
        for aid in allArchivedIds {
            pendingReplyTasks[aid]?.cancel()
            pendingReplyTasks.removeValue(forKey: aid)
            pendingReplyFinishers.removeValue(forKey: aid)
        }
        sessionBackStack.removeAll { allArchivedIds.contains($0) }
        sessionForwardStack.removeAll { allArchivedIds.contains($0) }

        commit { s in
            var activeWasArchived = false
            for i in s.sessions.indices {
                if allArchivedIds.contains(s.sessions[i].id) {
                    if s.sessions[i].id == s.activeSessionId {
                        activeWasArchived = true
                    }
                    s.sessions[i].isArchived = true
                    s.sessions[i].isRunning = false
                }
            }
            if activeWasArchived {
                s.activeSessionId = s.sessions.first { !$0.isArchived && $0.parentSessionId == nil }?.id
                    ?? s.sessions.first { !$0.isArchived }?.id
                    ?? ""
            }
        }
        syncSessionsToDaemon(allArchivedIds)
        return rootTargets.count
    }

    public func updateProjectDetails(_ projectId: String, name: String, subtitle: String) {
        guard let old = state.projects.first(where: { $0.id == projectId }) else { return }
        let newName = name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? old.name : name.trimmingCharacters(in: .whitespacesAndNewlines)
        let newSub = subtitle.trimmingCharacters(in: .whitespacesAndNewlines)
        var renamedSessionIds: [String] = []
        commit { s in
            if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                s.projects[i].name = newName
                s.projects[i].subtitle = newSub
            }
            for i in s.sessions.indices where s.sessions[i].projectId == projectId {
                s.sessions[i].groupLabel = newName
                renamedSessionIds.append(s.sessions[i].id)
            }
            for i in s.pinnableTiles.indices where s.pinnableTiles[i].kind == .PROJECT && s.pinnableTiles[i].targetId == projectId {
                s.pinnableTiles[i].title = newName
                s.pinnableTiles[i].subtitle = newSub.isEmpty ? "项目快捷入口 · \(old.branch)" : newSub
            }
            for i in s.dockItems.indices where s.dockItems[i].kind == .PINNED_PROJECT && s.dockItems[i].targetId == projectId {
                s.dockItems[i].title = newName
            }
        }
        syncProjectToDaemon(projectId)
        syncSessionsToDaemon(renamedSessionIds)
    }

    public func updateProjectAllSettings(
        _ projectId: String,
        name: String,
        subtitle: String,
        workspacePath: String,
        branch: String
    ) {
        guard let old = state.projects.first(where: { $0.id == projectId }) else { return }
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let newName = trimmedName.isEmpty ? old.name : trimmedName
        let newSub = subtitle.trimmingCharacters(in: .whitespacesAndNewlines)
        var trimmedPath = workspacePath.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmedPath.count > 1 && trimmedPath.hasSuffix("/") { trimmedPath.removeLast() }
        let resolvedPath = trimmedPath.isEmpty ? buildDefaultProjectPath(newName) : trimmedPath
        let trimmedBranch = branch.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedBranch = trimmedBranch.isEmpty ? old.branch : trimmedBranch
        var renamedSessionIds: [String] = []
        commit { s in
            if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                s.projects[i].name = newName
                s.projects[i].subtitle = newSub
                s.projects[i].workspacePath = resolvedPath
                s.projects[i].branch = resolvedBranch
            }
            for i in s.sessions.indices where s.sessions[i].projectId == projectId && s.sessions[i].groupLabel != newName {
                s.sessions[i].groupLabel = newName
                renamedSessionIds.append(s.sessions[i].id)
            }
            for i in s.pinnableTiles.indices where s.pinnableTiles[i].kind == .PROJECT && s.pinnableTiles[i].targetId == projectId {
                s.pinnableTiles[i].title = newName
                s.pinnableTiles[i].subtitle = newSub.isEmpty ? "项目快捷入口 · \(resolvedBranch)" : newSub
            }
            for i in s.dockItems.indices where s.dockItems[i].kind == .PINNED_PROJECT && s.dockItems[i].targetId == projectId {
                s.dockItems[i].title = newName
            }
        }
        syncProjectToDaemon(projectId)
        if !renamedSessionIds.isEmpty {
            syncSessionsToDaemon(renamedSessionIds)
        }
    }

    @discardableResult
    public func updateProjectWorkspacePath(_ projectId: String, newPath: String) -> Bool {
        guard let old = state.projects.first(where: { $0.id == projectId }) else { return false }
        var trimmed = newPath.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.count > 1 && trimmed.hasSuffix("/") { trimmed.removeLast() }
        let resolved = trimmed.isEmpty ? buildDefaultProjectPath(old.name) : trimmed
        commit { s in
            if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                s.projects[i].workspacePath = resolved
            }
        }
        syncProjectToDaemon(projectId)
        return true
    }

    @discardableResult
    public func updateProjectBranch(_ projectId: String, newBranch: String) -> Bool {
        let clean = newBranch.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, state.projects.contains(where: { $0.id == projectId }) else { return false }
        commit { s in
            if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                s.projects[i].branch = clean
            }
            for i in s.pinnableTiles.indices where s.pinnableTiles[i].kind == .PROJECT && s.pinnableTiles[i].targetId == projectId {
                if s.pinnableTiles[i].subtitle.hasPrefix("项目快捷入口 · ") {
                    s.pinnableTiles[i].subtitle = "项目快捷入口 · \(clean)"
                }
            }
        }
        syncProjectToDaemon(projectId)
        return true
    }

    @discardableResult
    public func deleteProject(_ projectId: String, deleteInnerSessions: Bool = false) -> Bool {
        guard state.projects.contains(where: { $0.id == projectId }) else { return false }
        var purgedIds = Set<String>()
        if deleteInnerSessions {
            for sess in state.sessions where sess.projectId == projectId && !sess.isLocked {
                purgedIds.insert(sess.id)
            }
            for pid in purgedIds {
                pendingReplyTasks[pid]?.cancel()
                pendingReplyTasks.removeValue(forKey: pid)
                pendingReplyFinishers.removeValue(forKey: pid)
            }
            sessionBackStack.removeAll { purgedIds.contains($0) }
            sessionForwardStack.removeAll { purgedIds.contains($0) }
        }

        commit { s in
            for pid in purgedIds {
                s.sessionIsolationOverrides.removeValue(forKey: pid)
            }
            s.sessions = s.sessions.filter { !purgedIds.contains($0.id) }.map { sess in
                var copy = sess
                if copy.projectId == projectId {
                    copy.projectId = nil
                    copy.groupLabel = "今天"
                    if deleteInnerSessions && copy.parentSessionId != nil { copy.parentSessionId = nil }
                }
                return copy
            }
            for i in s.scheduledTasks.indices where purgedIds.contains(s.scheduledTasks[i].sessionId) {
                s.scheduledTasks[i].isEnabled = false
                s.scheduledTasks[i].nextRunLabel = "原对话已删除"
            }
            for i in s.botConversations.indices where s.botConversations[i].projectId == projectId {
                s.botConversations[i].projectId = nil
            }
            s.projects.removeAll { $0.id == projectId }
            s.pinnableTiles.removeAll { $0.kind == .PROJECT && $0.targetId == projectId }
            s.dockItems.removeAll { $0.kind == .PINNED_PROJECT && $0.targetId == projectId }
            if s.activeDockId == "dock_\(projectId)" { s.activeDockId = SeedData.coreChatId }
            s.projectDrafts.removeValue(forKey: projectId)
            s.projectAttachments.removeValue(forKey: projectId)
            if s.viewingProjectId == projectId {
                s.viewingProjectId = nil
                s.chatSubPage = s.returnToProjectsHubOnBack ? .PROJECTS_HUB : .CHAT
            }
            if purgedIds.contains(s.activeSessionId) {
                s.activeSessionId = s.sessions.first { !$0.isArchived && $0.parentSessionId == nil }?.id ?? s.sessions.first { !$0.isArchived }?.id ?? ""
            }
            if purgedIds.contains(s.lastStandaloneSessionId) {
                s.lastStandaloneSessionId = s.sessions.first { !$0.isArchived && $0.projectId == nil && $0.parentSessionId == nil }?.id ?? s.activeSessionId
            }
            if s.settingsEditingProjectId == projectId {
                s.settingsEditingProjectId = nil
                if s.settingsSubRoute == .PROJECT_DETAIL {
                    s.settingsSubRoute = .NONE
                }
            }
        }
        for pid in purgedIds {
            NotificationCenter.default.post(name: Self.sessionDeletedNotification, object: nil, userInfo: ["sessionId": pid])
        }
        if daemonClient.isConnected {
            struct DelProjParams: Encodable, Sendable { let projectId: String; let deleteInnerSessions: Bool }
            daemonClient.fireRPC(method: "project.delete", params: DelProjParams(projectId: projectId, deleteInnerSessions: deleteInnerSessions))
        }
        return true
    }

    // MARK: - Scheduled Tasks

    @discardableResult
    public func createScheduledTask(
        title: String,
        prompt: String,
        cadence: TaskRepeatCadence,
        timeLabel: String,
        targetSessionId: String? = nil
    ) -> ScheduledTaskItem {
        let cleanPrompt = prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "梳理当前工作区今日进展与待办事项。"
            : prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanTitle = !trimmedTitle.isEmpty ? trimmedTitle : (cleanPrompt.count > 14 ? String(cleanPrompt.prefix(14)) + "…" : cleanPrompt)
        let cleanTime = timeLabel.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "08:30" : timeLabel.trimmingCharacters(in: .whitespacesAndNewlines)

        var resolvedSession = targetSessionId.flatMap { tid in
            state.sessions.first { $0.id == tid && !$0.isArchived && $0.parentSessionId == nil }
        }
        var extraSession: ChatSession?
        if resolvedSession == nil {
            let coercedEffort = coerceEffortForModel(providerName: state.defaultProviderName, modelName: state.defaultModelName, requested: state.defaultReasoningEffort)
            let newSess = ChatSession(
                id: nextUid("sess"),
                title: cleanTitle,
                projectId: nil,
                groupLabel: "今天",
                modelName: state.defaultModelName,
                updatedAt: "刚刚",
                messages: [],
                providerName: state.defaultProviderName,
                reasoningEffort: coercedEffort,
                permission: state.defaultModelPermission,
                fastMode: state.defaultFastMode,
                planMode: state.defaultPlanMode,
                multiAgentMode: state.defaultMultiAgentMode,
                hasCustomTitle: true
            )
            extraSession = newSess
            resolvedSession = newSess
        }

        let item = ScheduledTaskItem(
            id: nextUid("task"),
            sessionId: resolvedSession!.id,
            title: cleanTitle,
            prompt: cleanPrompt,
            cadence: cadence,
            timeLabel: cleanTime,
            modelName: resolvedSession!.modelName,
            isEnabled: true,
            nextRunLabel: nextRunLabel(for: cadence, timeLabel: cleanTime)
        )
        commit { s in
            if let extraSession { s.sessions.insert(extraSession, at: 0) }
            s.scheduledTasks.insert(item, at: 0)
        }
        if daemonClient.isConnected {
            if let extraSession {
                daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: extraSession))
            }
            daemonClient.fireRPC(method: "schedule.upsert", params: WireScheduledTask(domain: item))
        }
        return item
    }

    @discardableResult
    public func updateScheduledTask(
        taskId: String,
        title: String,
        prompt: String,
        cadence: TaskRepeatCadence,
        timeLabel: String,
        targetSessionId: String? = nil
    ) -> Bool {
        guard let old = state.scheduledTasks.first(where: { $0.id == taskId }) else { return false }
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? old.title : title.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanPrompt = prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? old.prompt : prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanTime = timeLabel.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? old.timeLabel : timeLabel.trimmingCharacters(in: .whitespacesAndNewlines)

        var resolvedSession: ChatSession? = (targetSessionId != nil && targetSessionId != "__new__")
            ? state.sessions.first { $0.id == targetSessionId && !$0.isArchived && $0.parentSessionId == nil }
            : nil
        var extraSession: ChatSession?
        if targetSessionId == "__new__" {
            let coercedEffort = coerceEffortForModel(providerName: state.defaultProviderName, modelName: state.defaultModelName, requested: state.defaultReasoningEffort)
            let ns = ChatSession(
                id: nextUid("sess"),
                title: cleanTitle,
                projectId: nil,
                groupLabel: "今天",
                modelName: state.defaultModelName,
                updatedAt: "刚刚",
                messages: [],
                providerName: state.defaultProviderName,
                reasoningEffort: coercedEffort,
                permission: state.defaultModelPermission,
                fastMode: state.defaultFastMode,
                planMode: state.defaultPlanMode,
                multiAgentMode: state.defaultMultiAgentMode,
                hasCustomTitle: true
            )
            extraSession = ns
            resolvedSession = ns
        }

        commit { s in
            if let extraSession { s.sessions.insert(extraSession, at: 0) }
            if let i = s.scheduledTasks.firstIndex(where: { $0.id == taskId }) {
                s.scheduledTasks[i].sessionId = resolvedSession?.id ?? old.sessionId
                s.scheduledTasks[i].modelName = resolvedSession?.modelName ?? old.modelName
                s.scheduledTasks[i].title = cleanTitle
                s.scheduledTasks[i].prompt = cleanPrompt
                s.scheduledTasks[i].cadence = cadence
                s.scheduledTasks[i].timeLabel = cleanTime
                s.scheduledTasks[i].nextRunLabel = old.isEnabled ? nextRunLabel(for: cadence, timeLabel: cleanTime) : "已暂停"
            }
        }
        if let extraSession {
            syncSessionToDaemon(extraSession.id)
        }
        syncScheduledTaskToDaemon(taskId)
        return true
    }

    @discardableResult
    public func toggleScheduledTask(_ taskId: String) -> Bool {
        guard let old = state.scheduledTasks.first(where: { $0.id == taskId }) else { return false }
        let nextEnabled = !old.isEnabled
        var recreatedSession: ChatSession?
        var unarchivedSessionId: String?
        if nextEnabled && !state.sessions.contains(where: { $0.id == old.sessionId }) {
            let coercedEffort = coerceEffortForModel(providerName: state.defaultProviderName, modelName: state.defaultModelName, requested: state.defaultReasoningEffort)
            recreatedSession = ChatSession(
                id: nextUid("sess"),
                title: old.title,
                projectId: nil,
                groupLabel: "今天",
                modelName: state.defaultModelName,
                updatedAt: "刚刚",
                messages: [],
                providerName: state.defaultProviderName,
                reasoningEffort: coercedEffort,
                permission: state.defaultModelPermission,
                fastMode: state.defaultFastMode,
                planMode: state.defaultPlanMode,
                multiAgentMode: state.defaultMultiAgentMode,
                hasCustomTitle: true
            )
        }
        commit { s in
            if let recreatedSession {
                s.sessions.insert(recreatedSession, at: 0)
            } else if nextEnabled, let si = s.sessions.firstIndex(where: { $0.id == old.sessionId && $0.isArchived }) {
                s.sessions[si].isArchived = false
                unarchivedSessionId = s.sessions[si].id
            }
            if let i = s.scheduledTasks.firstIndex(where: { $0.id == taskId }) {
                s.scheduledTasks[i].isEnabled = nextEnabled
                if let recreatedSession {
                    s.scheduledTasks[i].sessionId = recreatedSession.id
                    s.scheduledTasks[i].modelName = recreatedSession.modelName
                }
                s.scheduledTasks[i].nextRunLabel = nextEnabled ? nextRunLabel(for: old.cadence, timeLabel: old.timeLabel) : "已暂停"
            }
        }
        if let recreatedSession {
            syncSessionToDaemon(recreatedSession.id)
        } else if let unarchivedSessionId {
            syncSessionToDaemon(unarchivedSessionId)
        }
        syncScheduledTaskToDaemon(taskId)
        return nextEnabled
    }

    @discardableResult
    public func deleteScheduledTask(_ taskId: String) -> Bool {
        let count = state.scheduledTasks.count
        commit { $0.scheduledTasks.removeAll { $0.id == taskId } }
        let removed = state.scheduledTasks.count < count
        if removed && daemonClient.isConnected {
            struct DelTaskParams: Encodable, Sendable { let taskId: String }
            daemonClient.fireRPC(method: "schedule.delete", params: DelTaskParams(taskId: taskId))
        }
        return removed
    }

    @discardableResult
    public func runScheduledTaskNow(_ taskId: String) -> ChatSession? {
        guard let task = state.scheduledTasks.first(where: { $0.id == taskId }) else { return nil }
        let isOnce = task.cadence == .ONCE
        if let existing = state.sessions.first(where: { $0.id == task.sessionId }) {
            let preservedTitle = existing.title
            if existing.isArchived {
                commit { s in
                    if let idx = s.sessions.firstIndex(where: { $0.id == existing.id }) {
                        s.sessions[idx].isArchived = false
                    }
                }
            }
            selectSession(existing.id)
            var updatedTask: ScheduledTaskItem?
            commit { s in
                if let i = s.scheduledTasks.firstIndex(where: { $0.id == taskId }) {
                    if isOnce { s.scheduledTasks[i].isEnabled = false }
                    s.scheduledTasks[i].nextRunLabel = isOnce ? "单次已完成" : (s.scheduledTasks[i].isEnabled ? nextRunLabel(for: task.cadence, timeLabel: task.timeLabel) : "已暂停")
                    s.scheduledTasks[i].lastRunLabel = "刚刚 · 已执行"
                    updatedTask = s.scheduledTasks[i]
                }
            }
            if let updatedTask, daemonClient.isConnected {
                daemonClient.fireRPC(method: "schedule.upsert", params: WireScheduledTask(domain: updatedTask))
            }
            sendChatMessage("⏱ [定时任务：\(task.title)] \(task.prompt)", overrideModelName: task.modelName)
            if !preservedTitle.isEmpty { renameSession(existing.id, newTitle: preservedTitle) }
            return state.sessions.first { $0.id == existing.id }
        }
        let fresh = createSession(projectId: nil, title: task.title)
        var updatedTask: ScheduledTaskItem?
        commit { s in
            if let i = s.scheduledTasks.firstIndex(where: { $0.id == taskId }) {
                s.scheduledTasks[i].sessionId = fresh.id
                s.scheduledTasks[i].isEnabled = !isOnce && s.scheduledTasks[i].isEnabled
                s.scheduledTasks[i].nextRunLabel = isOnce ? "单次已完成" : (s.scheduledTasks[i].isEnabled ? nextRunLabel(for: task.cadence, timeLabel: task.timeLabel) : "已暂停")
                s.scheduledTasks[i].lastRunLabel = "刚刚 · 已重建会话并执行"
                updatedTask = s.scheduledTasks[i]
            }
        }
        if daemonClient.isConnected {
            daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: fresh))
            if let updatedTask {
                daemonClient.fireRPC(method: "schedule.upsert", params: WireScheduledTask(domain: updatedTask))
            }
        }
        sendChatMessage("⏱ [定时任务：\(task.title)] \(task.prompt)", overrideModelName: task.modelName)
        renameSession(fresh.id, newTitle: task.title)
        return state.sessions.first { $0.id == fresh.id }
    }

    // MARK: - Bot & Group Workflows

    public func selectBotSubTab(_ subTab: BotSubTab) {
        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.activeBotSubTab = subTab
        }
    }

    public func setBotListFilter(_ filter: BotListFilter) {
        commit { $0.botListFilter = filter }
    }

    public func setBotSearchQuery(_ query: String) {
        commit { $0.botSearchQuery = query }
    }

    public func openBotConversation(
        _ conversationId: String,
        targetTopicId: String? = nil,
        highlightBubbleId: String? = nil,
        targetSideChatId: String? = nil,
        forceScope: Bool = false
    ) {
        guard state.botConversations.contains(where: { $0.id == conversationId }) else { return }
        if let prevViewed = Self.activelyViewedBotConversationId(in: state, isAppActive: isAppActive),
           prevViewed != conversationId {
            markActiveVisibleTargetsReadIfNeeded()
        }
        botNavStack.removeAll()
        if highlightBubbleId == nil {
            botEntryScrollSeq += 1
        }
        var clearedUnread = false
        var scopeChanged = false
        var watermarkAdvanced = false
        var activeTopicToClear: String? = nil
        var activeSideToClear: String? = nil
        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.activeBotConversationId = conversationId
            s.botViewMode = .CHAT
            s.pendingBotJumpBubbleId = highlightBubbleId
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                if s.botConversations[i].unreadCount > 0 { clearedUnread = true }
                s.botConversations[i].unreadCount = 0
                if s.botConversations[i].kind == .GROUP, let tid = targetTopicId, !tid.isEmpty,
                   s.botConversations[i].topics.contains(where: { $0.id == tid }) {
                    if s.botConversations[i].activeTopicId != tid { scopeChanged = true }
                    s.botConversations[i].activeTopicId = tid
                } else if s.botConversations[i].kind != .GROUP && (forceScope || targetSideChatId != nil || highlightBubbleId != nil) {
                    let requestedSide: String?
                    if let sid = targetSideChatId, !sid.isEmpty {
                        requestedSide = sid
                    } else if let tid = targetTopicId, !tid.isEmpty {
                        requestedSide = tid
                    } else {
                        requestedSide = nil
                    }
                    let nextSide: String? = (requestedSide != nil && s.botConversations[i].sideChats.contains(where: { $0.id == requestedSide })) ? requestedSide : nil
                    if s.botConversations[i].activeSideChatId != nextSide { scopeChanged = true }
                    s.botConversations[i].activeSideChatId = nextSide
                }
                if s.botConversations[i].kind == .GROUP, let activeTid = s.botConversations[i].activeTopicId,
                   let tIdx = s.botConversations[i].topics.firstIndex(where: { $0.id == activeTid }) {
                    if s.botConversations[i].topics[tIdx].hasUnread { clearedUnread = true }
                    s.botConversations[i].topics[tIdx].hasUnread = false
                    activeTopicToClear = activeTid
                } else if let activeSid = s.botConversations[i].activeSideChatId,
                          let scIdx = s.botConversations[i].sideChats.firstIndex(where: { $0.id == activeSid }) {
                    if s.botConversations[i].sideChats[scIdx].hasUnread { clearedUnread = true }
                    s.botConversations[i].sideChats[scIdx].hasUnread = false
                    activeSideToClear = activeSid
                }
                let latestId = Self.latestBotConvBubbleId(s.botConversations[i])
                if !latestId.isEmpty && s.botConversations[i].lastReadBubbleId != latestId {
                    s.botConversations[i].lastReadBubbleId = latestId
                    watermarkAdvanced = true
                }
            }
        }
        if let conv = state.botConversations.first(where: { $0.id == conversationId }) {
            recordBotConvReadWatermark(
                conv,
                topicId: activeTopicToClear,
                sideChatId: activeSideToClear,
                pendingMarkRead: clearedUnread || watermarkAdvanced
            )
            let notifId = Self.buildNotificationIdentifier(
                targetType: "bot",
                targetId: conversationId,
                topicId: conv.kind == .GROUP ? (conv.activeTopicId ?? "") : "",
                sideChatId: conv.kind != .GROUP ? (conv.activeSideChatId ?? "") : ""
            )
            MiloSystemNotificationCenter.shared.removeDelivered(identifier: notifId)
        }
        if scopeChanged {
            syncBotConversationToDaemon(conversationId)
        }
        if clearedUnread || watermarkAdvanced {
            sendBotConvMarkRead(conversationId, topicId: activeTopicToClear, sideChatId: activeSideToClear)
        }
    }

    public func clearPendingBotJump() {
        if state.pendingBotJumpBubbleId != nil {
            commit { $0.pendingBotJumpBubbleId = nil }
        }
    }

    public func openBotProfile(_ botId: String, pushHistory: Bool = true) {
        guard state.bots.contains(where: { $0.id == botId }) else { return }
        markActiveVisibleTargetsReadIfNeeded()
        if pushHistory && state.botViewMode == .GROUP_PROFILE, let gid = state.viewingGroupProfileConvId {
            botNavStack.append(.groupProfile(conversationId: gid))
        } else if pushHistory && state.botViewMode == .PROFILE, let prevBot = state.viewingBotProfileId, prevBot != botId {
            botNavStack.append(.botProfile(botId: prevBot))
        } else if !pushHistory {
            botNavStack.removeAll()
        }
        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.botViewMode = .PROFILE
            s.viewingBotProfileId = botId
            s.viewingGroupProfileConvId = nil
        }
    }

    public func openBotGroupProfile(_ conversationId: String, pushHistory: Bool = false) {
        guard state.botConversations.contains(where: { $0.id == conversationId && $0.kind == .GROUP }) else { return }
        markActiveVisibleTargetsReadIfNeeded()
        if !pushHistory {
            botNavStack.removeAll()
        }
        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.botViewMode = .GROUP_PROFILE
            s.viewingGroupProfileConvId = conversationId
            s.viewingBotProfileId = nil
        }
    }

    public func openCreateBotPage() {
        markActiveVisibleTargetsReadIfNeeded()
        botNavStack.removeAll()
        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.botViewMode = .CREATE_BOT
        }
    }

    public func openCreateGroupPage() {
        markActiveVisibleTargetsReadIfNeeded()
        botNavStack.removeAll()
        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.botViewMode = .CREATE_GROUP
        }
    }

    public func backToBotChat(toRoot: Bool = false) {
        if toRoot {
            botNavStack.removeAll()
            commit { $0.botViewMode = .CHAT }
            markActiveVisibleTargetsReadIfNeeded()
            return
        }
        while let prev = botNavStack.popLast() {
            switch prev {
            case .chat(let cid):
                commit { s in
                    s.botViewMode = .CHAT
                    if s.botConversations.contains(where: { $0.id == cid }) {
                        s.activeBotConversationId = cid
                    }
                }
                markActiveVisibleTargetsReadIfNeeded()
                return
            case .botProfile(let bid):
                if state.bots.contains(where: { $0.id == bid }) {
                    commit { s in
                        s.botViewMode = .PROFILE
                        s.viewingBotProfileId = bid
                        s.viewingGroupProfileConvId = nil
                    }
                    return
                }
            case .groupProfile(let gid):
                if state.botConversations.contains(where: { $0.id == gid && $0.kind == .GROUP }) {
                    commit { s in
                        s.botViewMode = .GROUP_PROFILE
                        s.viewingGroupProfileConvId = gid
                        s.viewingBotProfileId = nil
                    }
                    return
                }
            case .createBot:
                commit { $0.botViewMode = .CREATE_BOT }
                return
            case .createGroup:
                commit { $0.botViewMode = .CREATE_GROUP }
                return
            case .contacts:
                commit { s in
                    s.activeBotSubTab = .CONTACTS
                    s.botViewMode = .CHAT
                }
                markActiveVisibleTargetsReadIfNeeded()
                return
            }
        }
        commit { $0.botViewMode = .CHAT }
        markActiveVisibleTargetsReadIfNeeded()
    }

    public func openBotChat(_ botId: String) {
        if let conv = ensurePrimaryBotConversation(botId) {
            openBotConversation(conv.id)
        }
    }

    public func resolveChiefBotId() -> String? {
        if let chief = state.bots.first(where: { $0.id == "bot_chief" }) { return chief.id }
        if let disp = state.bots.first(where: { $0.roleKind == .DISPATCHER }) { return disp.id }
        return nil
    }

    public func resolveChiefBot() -> BotContact? {
        guard let chiefId = resolveChiefBotId() else { return nil }
        return state.bots.first(where: { $0.id == chiefId })
    }

    public func chiefAvatarStyleAndColor() -> (style: BotAvatarStyle, color: String) {
        if let chief = resolveChiefBot() {
            return (chief.avatarStyle, chief.avatarColor)
        }
        return (.WISE_OWL, "#171922")
    }

    public func chiefConversationId() -> String? {
        guard let chiefId = resolveChiefBotId() else { return nil }
        if let disp = state.botConversations.first(where: { $0.kind == .DISPATCHER && $0.botId == chiefId }) {
            return disp.id
        }
        return state.botConversations.first(where: { $0.kind != .GROUP && $0.botId == chiefId })?.id
    }

    public func chiefUnreadCount() -> Int {
        guard let cid = chiefConversationId(),
              let conv = state.botConversations.first(where: { $0.id == cid }),
              !conv.isMuted else {
            return 0
        }
        return max(0, conv.unreadCount)
    }

    public func chiefRunState() -> BotRunState {
        guard let chiefId = resolveChiefBotId() else { return .IDLE }
        if let cid = chiefConversationId(),
           let conv = state.botConversations.first(where: { $0.id == cid }),
           conv.runState != .IDLE {
            return conv.runState
        }
        return state.bots.first(where: { $0.id == chiefId })?.runState ?? .IDLE
    }

    @discardableResult
    public func openChiefConversation() -> Bool {
        guard let chiefId = resolveChiefBotId() else { return false }
        if let cid = chiefConversationId() {
            openBotConversation(cid)
            return true
        }
        if let conv = ensurePrimaryBotConversation(chiefId) {
            openBotConversation(conv.id)
            return true
        }
        return false
    }

    public func openBotMainOrSideChat(_ botId: String, sideChatId: String?) {
        guard let conv = ensurePrimaryBotConversation(botId) else { return }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conv.id }) {
                if let scId = sideChatId, s.botConversations[i].sideChats.contains(where: { $0.id == scId }) {
                    s.botConversations[i].activeSideChatId = scId
                } else {
                    s.botConversations[i].activeSideChatId = nil
                }
            }
        }
        openBotConversation(conv.id)
    }

    @discardableResult
    public func ensurePrimaryBotConversation(_ botId: String) -> BotConversation? {
        if let existing = state.botConversations.first(where: { $0.kind != .GROUP && $0.botId == botId }) {
            return existing
        }
        guard let bot = botById(botId) else { return nil }
        let hostName = hostById(bot.hostId)?.name ?? "宿主机"
        let created = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [
                BotChatBubble(
                    id: nextUid("bc_auto"),
                    isFromUser: false,
                    text: "我是 \(bot.name)（\(hostName) · \(bot.model)），有什么需要处理的？",
                    timestamp: "刚刚",
                    speakerBotId: bot.id,
                    engineBadge: bot.model
                )
            ],
            id: nextUid("bconv"),
            title: bot.name,
            kind: bot.roleKind == .DISPATCHER ? .DISPATCHER : .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            runState: bot.cronLabel != nil ? .SCHEDULED_WATCH : .IDLE,
            orderSeq: nextBotOrderSeq(),
            soulPrompt: bot.soulPrompt,
            hasCustomTitle: false
        )
        commit { $0.botConversations.insert(created, at: 0) }
        syncBotConversationToDaemon(created.id)
        return created
    }

    @discardableResult
    public func createBot(
        name: String,
        roleTag: String,
        model: String,
        roleKind: BotRoleKind = .SPECIALIST,
        hostId: String? = nil,
        providerName: String? = nil,
        permission: ModelPermission = .APPROVAL,
        cronLabel: String? = nil,
        soulPrompt: String = "",
        avatarStyle: BotAvatarStyle = .KITSUNE_FOX,
        avatarColor: String? = nil,
        effort: ReasoningEffort = .HIGH,
        fastMode: Bool = false,
        autoUpdateMemory: Bool = true
    ) -> BotContact {
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanName = !trimmedName.isEmpty ? trimmedName : (roleKind == .DISPATCHER ? "幕僚长 #\(state.bots.count + 1)" : "专属队友 #\(state.bots.count + 1)")
        let trimmedRole = roleTag.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanRole = !trimmedRole.isEmpty ? trimmedRole : (roleKind == .DISPATCHER ? "目标拆解与派工" : "自定义助手")
        let trimmedSoul = soulPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanSoul = !trimmedSoul.isEmpty ? trimmedSoul : "围绕「\(cleanRole)」提供高信噪比的专业协助与执行反馈。"

        let resolvedProvider = providerName ?? modelCatalog.first { $0.name == model || $0.slug == model }?.provider ?? "Claude"
        let resolvedOpt = modelOptionFor(providerName: resolvedProvider, modelName: model)
        let resolvedEffort = coerceEffortForModel(providerName: resolvedProvider, modelName: model, requested: effort)
        let resolvedFast = fastMode && (resolvedOpt?.supportsFastMode ?? false)
        let chosenColor = avatarColor ?? (roleKind == .DISPATCHER ? "#171922" : "#7357FF")
        let resolvedHost = hostById(hostId ?? currentHostId())
        let botId = nextUid("bot")
        let rawSlug = cleanName.lowercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        let handleSlug = rawSlug.isEmpty ? "bot\(state.bots.count + 1)" : String(rawSlug.prefix(10))

        let cleanCron = cronLabel?.trimmingCharacters(in: .whitespacesAndNewlines)
        let finalCron = (cleanCron?.isEmpty ?? true) ? nil : cleanCron

        let bot = BotContact(
            id: botId,
            name: cleanName,
            roleTag: cleanRole,
            category: roleKind == .DISPATCHER ? "星标助手" : "效率与创作",
            model: model,
            avatarColor: chosenColor,
            avatarGlyph: String(cleanName.prefix(1)),
            isStarred: roleKind == .DISPATCHER,
            statusText: "\(resolvedHost?.name ?? "Mac") · 刚刚就绪",
            handle: "@\(handleSlug)",
            hostId: resolvedHost?.id ?? currentHostId(),
            providerName: resolvedProvider,
            fallbackModel: "GPT-5.4 Pro",
            effort: resolvedEffort,
            permission: permission,
            roleKind: roleKind,
            workspacePath: "~/Workspace/new-app-ai",
            runState: finalCron != nil ? .SCHEDULED_WATCH : .IDLE,
            skills: roleKind == .DISPATCHER ? ["目标拆解", "并行工单", "多引擎汇总"] : ["代码与文档分析", "宿主机 CLI 执行"],
            memories: ["输出保持高信噪比，避免空泛总结"],
            cronLabel: finalCron,
            avatarStyle: avatarStyle,
            soulPrompt: cleanSoul,
            fastMode: resolvedFast,
            memoryMarkdown: SeedData.buildSeedMemoryMarkdown(roleTag: cleanRole, workspacePath: "~/Workspace/new-app-ai", notes: ["输出保持高信噪比，避免空泛总结"]),
            autoUpdateMemory: autoUpdateMemory
        )

        let conv = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [
                BotChatBubble(
                    id: nextUid("bc_init"),
                    isFromUser: false,
                    text: "你好，我是「\(cleanName)」（\(cleanRole) · \(model)）。职责定义：\(cleanSoul)",
                    timestamp: "刚刚",
                    speakerBotId: bot.id,
                    engineBadge: model
                )
            ],
            id: nextUid("bconv"),
            title: cleanName,
            kind: roleKind == .DISPATCHER ? .DISPATCHER : .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            runState: bot.runState,
            orderSeq: nextBotOrderSeq(),
            soulPrompt: cleanSoul,
            hasCustomTitle: false
        )

        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.activeBotSubTab = .MESSAGES
            s.activeBotConversationId = conv.id
            s.botViewMode = .CHAT
            s.bots.insert(bot, at: 0)
            s.botConversations.insert(conv, at: 0)
        }
        syncBotToDaemon(bot.id)
        syncBotConversationToDaemon(conv.id)
        return bot
    }

    @discardableResult
    public func createBotGroup(title: String, memberBotIds: [String], mode: GroupDiscussionMode = .PARALLEL) -> BotConversation {
        var validMembers: [String] = []
        for id in memberBotIds where state.bots.contains(where: { $0.id == id }) && !validMembers.contains(id) {
            validMembers.append(id)
        }
        if validMembers.isEmpty {
            validMembers = Array(state.bots.prefix(3).map(\.id))
        }
        let leadId = validMembers[0]
        let leadBot = botById(leadId)
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedTitle = !clean.isEmpty ? clean : validMembers.prefix(2).compactMap { botById($0)?.name }.joined(separator: " · ") + " 协同群"
        let topicId = nextUid("topic")

        let group = BotConversation(
            botId: leadId,
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [],
            id: nextUid("bconv_grp"),
            title: resolvedTitle,
            kind: .GROUP,
            memberBotIds: validMembers,
            hostId: leadBot?.hostId ?? "dev_macbook_host",
            discussionMode: mode,
            topics: [
                BotGroupTopic(
                    id: topicId,
                    title: "全部讨论",
                    messages: [
                        BotChatBubble(
                            id: nextUid("bg_init"),
                            isFromUser: false,
                            text: "已创建协同群「\(resolvedTitle)」（模式：**\(SeedData.groupDiscussionMeta(mode).label)**）。发送消息或输入 `@` 点名队友即可开始协作。",
                            timestamp: "刚刚",
                            speakerBotId: leadId,
                            engineBadge: leadBot?.model ?? "Claude 4.6 Opus"
                        )
                    ]
                )
            ],
            activeTopicId: topicId,
            orderSeq: nextBotOrderSeq(),
            hasCustomTitle: true
        )

        commit { s in
            s.activeDockId = SeedData.coreBotId
            s.activeBotSubTab = .MESSAGES
            s.activeBotConversationId = group.id
            s.botViewMode = .CHAT
            s.botConversations.insert(group, at: 0)
        }
        syncBotConversationToDaemon(group.id)
        return group
    }

    public func setGroupDiscussionMode(_ conversationId: String, mode: GroupDiscussionMode) {
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId && $0.kind == .GROUP }) {
                s.botConversations[i].discussionMode = mode
            }
        }
        syncBotConversationToDaemon(conversationId)
    }

    @discardableResult
    public func updateGroupMembers(_ conversationId: String, memberBotIds: [String]) -> Bool {
        var valid: [String] = []
        for id in memberBotIds where state.bots.contains(where: { $0.id == id }) && !valid.contains(id) {
            valid.append(id)
        }
        guard !valid.isEmpty else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId && $0.kind == .GROUP }) {
                s.botConversations[i].memberBotIds = valid
                if !valid.contains(s.botConversations[i].botId) {
                    s.botConversations[i].botId = valid[0]
                }
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    public func selectGroupTopic(_ conversationId: String, topicId: String) {
        var scopeChanged = false
        var clearedUnread = false
        var watermarkAdvanced = false
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId && $0.kind == .GROUP }),
               let ti = s.botConversations[i].topics.firstIndex(where: { $0.id == topicId }) {
                if s.botConversations[i].activeTopicId != topicId {
                    scopeChanged = true
                }
                if s.botConversations[i].topics[ti].hasUnread || s.botConversations[i].unreadCount > 0 {
                    clearedUnread = true
                }
                s.botConversations[i].activeTopicId = topicId
                s.botConversations[i].topics[ti].hasUnread = false
                s.botConversations[i].unreadCount = 0
                let latestId = Self.latestBotConvBubbleId(s.botConversations[i])
                if !latestId.isEmpty {
                    if s.botConversations[i].lastReadBubbleId != latestId
                        || botReadWatermarks[conversationId]?.lastReadBubbleId != latestId {
                        watermarkAdvanced = true
                    }
                    s.botConversations[i].lastReadBubbleId = latestId
                }
            }
        }
        if let conv = state.botConversations.first(where: { $0.id == conversationId }) {
            recordBotConvReadWatermark(conv, topicId: topicId, pendingMarkRead: clearedUnread || watermarkAdvanced)
        }
        if scopeChanged { syncBotConversationToDaemon(conversationId) }
        if clearedUnread || watermarkAdvanced { sendBotConvMarkRead(conversationId, topicId: topicId) }
        MiloSystemNotificationCenter.shared.removeDelivered(
            identifier: Self.buildNotificationIdentifier(targetType: "bot", targetId: conversationId, topicId: topicId)
        )
    }

    @discardableResult
    public func createGroupTopic(_ conversationId: String, title: String) -> BotGroupTopic? {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId && $0.kind == .GROUP }) else { return nil }
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let finalTitle = clean.isEmpty ? "话题 #\(conv.topics.count + 1)" : clean
        let leadId = conv.memberBotIds.first ?? conv.botId
        let topic = BotGroupTopic(
            id: nextUid("topic"),
            title: finalTitle,
            messages: [
                BotChatBubble(
                    id: nextUid("bt_init"),
                    isFromUser: false,
                    text: "已开启群内话题 **#\(finalTitle)**（沿用当前群组成员，上下文与草稿独立保存）。",
                    timestamp: "刚刚",
                    speakerBotId: leadId,
                    engineBadge: botById(leadId)?.model ?? "Claude 4.6 Opus"
                )
            ]
        )
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].topics.append(topic)
                s.botConversations[i].activeTopicId = topic.id
            }
        }
        syncBotConversationToDaemon(conversationId)
        return topic
    }

    @discardableResult
    public func renameGroupTopic(_ conversationId: String, topicId: String, newTitle: String) -> Bool {
        let clean = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty,
              let conv = state.botConversations.first(where: { $0.id == conversationId }),
              conv.topics.contains(where: { $0.id == topicId }) else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }),
               let ti = s.botConversations[i].topics.firstIndex(where: { $0.id == topicId }) {
                s.botConversations[i].topics[ti].title = clean
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    @discardableResult
    public func deleteGroupTopic(_ conversationId: String, topicId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId && $0.kind == .GROUP }),
              conv.topics.count > 1 else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].topics.removeAll { $0.id == topicId }
                if s.botConversations[i].activeTopicId == topicId {
                    s.botConversations[i].activeTopicId = s.botConversations[i].topics.first?.id
                }
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    public func selectBotSideChat(_ conversationId: String, sideChatId: String?) {
        var scopeChanged = false
        var clearedUnread = false
        var watermarkAdvanced = false
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId && $0.kind != .GROUP }) {
                if let sid = sideChatId, let scIdx = s.botConversations[i].sideChats.firstIndex(where: { $0.id == sid }) {
                    if s.botConversations[i].activeSideChatId != sid {
                        scopeChanged = true
                    }
                    if s.botConversations[i].sideChats[scIdx].hasUnread || s.botConversations[i].unreadCount > 0 {
                        clearedUnread = true
                    }
                    s.botConversations[i].activeSideChatId = sid
                    s.botConversations[i].sideChats[scIdx].hasUnread = false
                    s.botConversations[i].unreadCount = 0
                } else {
                    if s.botConversations[i].activeSideChatId != nil {
                        scopeChanged = true
                    }
                    if s.botConversations[i].unreadCount > 0 {
                        clearedUnread = true
                    }
                    s.botConversations[i].activeSideChatId = nil
                    s.botConversations[i].unreadCount = 0
                }
                let latestId = Self.latestBotConvBubbleId(s.botConversations[i])
                if !latestId.isEmpty {
                    if s.botConversations[i].lastReadBubbleId != latestId
                        || botReadWatermarks[conversationId]?.lastReadBubbleId != latestId {
                        watermarkAdvanced = true
                    }
                    s.botConversations[i].lastReadBubbleId = latestId
                }
            }
        }
        if let conv = state.botConversations.first(where: { $0.id == conversationId }), clearedUnread || watermarkAdvanced {
            recordBotConvReadWatermark(conv, sideChatId: sideChatId, pendingMarkRead: true)
        }
        if scopeChanged { syncBotConversationToDaemon(conversationId) }
        if clearedUnread || watermarkAdvanced { sendBotConvMarkRead(conversationId, sideChatId: sideChatId) }
        MiloSystemNotificationCenter.shared.removeDelivered(
            identifier: Self.buildNotificationIdentifier(targetType: "bot", targetId: conversationId, sideChatId: sideChatId ?? "")
        )
    }

    @discardableResult
    public func createBotSideChat(_ conversationId: String, title: String, soulPrompt: String = "") -> BotSideChat? {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId && $0.kind != .GROUP }) else { return nil }
        let clean = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let finalTitle = clean.isEmpty ? "旁聊 #\(conv.sideChats.count + 1)" : clean
        let modelName = conv.sessionModelOverride ?? botById(conv.botId)?.model ?? "Claude 4.6 Opus"
        let side = BotSideChat(
            id: nextUid("side"),
            title: finalTitle,
            messages: [
                BotChatBubble(
                    id: nextUid("bs_init"),
                    isFromUser: false,
                    text: "已开启旁聊 **#\(finalTitle)**（独立临时上下文，不计入主聊记忆）。",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: modelName
                )
            ],
            soulPrompt: soulPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
        )
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].sideChats.append(side)
                s.botConversations[i].activeSideChatId = side.id
            }
        }
        syncBotConversationToDaemon(conversationId)
        return side
    }

    @discardableResult
    public func createBotSideChatForBot(_ botId: String, title: String = "", soulPrompt: String = "") -> BotSideChat? {
        guard let conv = ensurePrimaryBotConversation(botId) else { return nil }
        let side = createBotSideChat(conv.id, title: title, soulPrompt: soulPrompt)
        openBotConversation(conv.id)
        return side
    }

    @discardableResult
    public func renameBotSideChat(_ conversationId: String, sideChatId: String, newTitle: String) -> Bool {
        let clean = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty,
              let conv = state.botConversations.first(where: { $0.id == conversationId }),
              conv.sideChats.contains(where: { $0.id == sideChatId }) else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }),
               let si = s.botConversations[i].sideChats.firstIndex(where: { $0.id == sideChatId }) {
                s.botConversations[i].sideChats[si].title = clean
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    @discardableResult
    public func deleteBotSideChat(_ conversationId: String, sideChatId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              conv.sideChats.contains(where: { $0.id == sideChatId }) else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].sideChats.removeAll { $0.id == sideChatId }
                s.botConversations[i].queuedPrompts.removeAll { $0.sideChatId == sideChatId }
                if s.botConversations[i].activeSideChatId == sideChatId {
                    s.botConversations[i].activeSideChatId = s.botConversations[i].sideChats.first?.id
                }
                reconcileBotConversationRunState(in: &s, conversationIndex: i)
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    @discardableResult
    public func moveBotSideChat(_ conversationId: String, sideChatId: String, delta: Int) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let idx = conv.sideChats.firstIndex(where: { $0.id == sideChatId }) else { return false }
        let target = min(conv.sideChats.count - 1, max(0, idx + delta))
        guard target != idx else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                let item = s.botConversations[i].sideChats.remove(at: idx)
                s.botConversations[i].sideChats.insert(item, at: target)
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    @discardableResult
    public func startNewConversationWithBot(_ botId: String, title: String? = nil) -> BotConversation? {
        guard let bot = botById(botId) else { return nil }
        let existingCount = state.botConversations.filter { $0.kind != .GROUP && $0.botId == botId }.count
        let cleanTitle = title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let resolvedTitle = cleanTitle.isEmpty ? "\(bot.name) · 新会话 #\(existingCount + 1)" : cleanTitle
        let hostName = hostById(bot.hostId)?.name ?? "宿主机"
        let created = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [
                BotChatBubble(
                    id: nextUid("bc_new"),
                    isFromUser: false,
                    text: "已为 **\(bot.name)**（\(hostName) · \(bot.model)）开启独立新会话。",
                    timestamp: "刚刚",
                    speakerBotId: bot.id,
                    engineBadge: bot.model
                )
            ],
            id: nextUid("bconv"),
            title: resolvedTitle,
            kind: bot.roleKind == .DISPATCHER ? .DISPATCHER : .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            runState: bot.cronLabel != nil ? .SCHEDULED_WATCH : .IDLE,
            orderSeq: nextBotOrderSeq(),
            soulPrompt: bot.soulPrompt,
            hasCustomTitle: !cleanTitle.isEmpty
        )
        commit { $0.botConversations.insert(created, at: 0) }
        syncBotConversationToDaemon(created.id)
        openBotConversation(created.id)
        return created
    }

    @discardableResult
    public func clearBotConversationModelOverride(_ conversationId: String) -> Bool {
        guard state.botConversations.contains(where: { $0.id == conversationId }) else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].sessionProviderOverride = nil
                s.botConversations[i].sessionModelOverride = nil
                s.botConversations[i].sessionEffortOverride = nil
                s.botConversations[i].sessionPermissionOverride = nil
                s.botConversations[i].sessionFastModeOverride = nil
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    @discardableResult
    public func setBotConversationModelConfig(
        conversationId: String,
        providerName: String,
        modelName: String,
        effort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Bool
    ) -> SessionModelConfig {
        if let existing = state.botConversations.first(where: { $0.id == conversationId }),
           existing.kind == .GROUP {
            var cleared = false
            commit { s in
                if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                    cleared = Self.clearGroupSessionOverrides(&s.botConversations[i])
                }
            }
            if cleared {
                syncBotConversationToDaemon(conversationId)
            }
            return currentBotConversationModelConfig(conversationId)
        }
        let matched = modelOptionFor(providerName: providerName, modelName: modelName)
        let resolvedProv = matched?.provider ?? providerName
        let resolvedEffort = coerceEffortForModel(providerName: resolvedProv, modelName: modelName, requested: effort)
        let resolvedFast = fastMode && (matched?.supportsFastMode ?? false)
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].sessionProviderOverride = resolvedProv
                s.botConversations[i].sessionModelOverride = modelName
                s.botConversations[i].sessionEffortOverride = resolvedEffort
                s.botConversations[i].sessionPermissionOverride = permission
                s.botConversations[i].sessionFastModeOverride = resolvedFast
            }
        }
        syncBotConversationToDaemon(conversationId)
        return currentBotConversationModelConfig(conversationId)
    }

    public func currentBotScopeAttachments(scopeKey: String) -> [ComposerAttachment] {
        botScopeAttachments[scopeKey] ?? []
    }

    public func setBotScopeAttachments(_ items: [ComposerAttachment], scopeKey: String) {
        let oldList = botScopeAttachments[scopeKey] ?? []
        let nextIDs = Set(items.map(\.id))
        for old in oldList where !nextIDs.contains(old.id) {
            cancelStagedAttachmentUpload(attachmentId: old.id)
        }
        if items.isEmpty {
            botScopeAttachments.removeValue(forKey: scopeKey)
        } else {
            botScopeAttachments[scopeKey] = items
            for att in items where att.uploadStatus == .idle && (att.remotePath?.isEmpty ?? true) {
                startPreUploadIfNeeded(for: att, sessionId: nil, viewingProjId: nil, botScopeKey: scopeKey)
            }
        }
    }

    public func updateBotConversationDraft(
        _ conversationId: String,
        draft: String,
        explicitTopicId: String? = nil,
        explicitSideChatId: String? = nil,
        useExplicitScope: Bool = false
    ) {
        guard let idx = state.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
        let conv = state.botConversations[idx]
        let targetTopicId = useExplicitScope ? explicitTopicId : conv.activeTopicId
        let targetSideChatId = useExplicitScope ? explicitSideChatId : conv.activeSideChatId
        let existingDraft: String
        if conv.kind == .GROUP, let tid = targetTopicId,
           let topic = conv.topics.first(where: { $0.id == tid }) {
            existingDraft = topic.draftText
        } else if conv.kind != .GROUP, let sid = targetSideChatId,
                  let side = conv.sideChats.first(where: { $0.id == sid }) {
            existingDraft = side.draftText
        } else {
            existingDraft = conv.draftText
        }
        guard existingDraft != draft else { return }

        commit { s in
            guard let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let resolvedTopicId = useExplicitScope ? explicitTopicId : s.botConversations[i].activeTopicId
            let resolvedSideChatId = useExplicitScope ? explicitSideChatId : s.botConversations[i].activeSideChatId
            if s.botConversations[i].kind == .GROUP, let tid = resolvedTopicId,
               let ti = s.botConversations[i].topics.firstIndex(where: { $0.id == tid }) {
                s.botConversations[i].topics[ti].draftText = draft
            } else if s.botConversations[i].kind != .GROUP, let sid = resolvedSideChatId,
                      let si = s.botConversations[i].sideChats.firstIndex(where: { $0.id == sid }) {
                s.botConversations[i].sideChats[si].draftText = draft
            } else {
                s.botConversations[i].draftText = draft
            }
        }
    }

    @discardableResult
    public func toggleBotConversationPinned(_ conversationId: String) -> Bool {
        guard let i = state.botConversations.firstIndex(where: { $0.id == conversationId }) else { return false }
        let next = !state.botConversations[i].isPinned
        commit { $0.botConversations[i].isPinned = next }
        syncBotConversationToDaemon(conversationId)
        return next
    }

    @discardableResult
    public func toggleBotConversationMuted(_ conversationId: String) -> Bool {
        guard let i = state.botConversations.firstIndex(where: { $0.id == conversationId }) else { return false }
        let next = !state.botConversations[i].isMuted
        commit { $0.botConversations[i].isMuted = next }
        syncBotConversationToDaemon(conversationId)
        return next
    }

    @discardableResult
    public func toggleBotConversationUnread(_ conversationId: String) -> Bool {
        guard let i = state.botConversations.firstIndex(where: { $0.id == conversationId }) else { return false }
        let next = state.botConversations[i].unreadCount > 0 ? 0 : 1
        commit { s in
            guard let idx = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            s.botConversations[idx].unreadCount = next
            if next == 0 {
                for ti in s.botConversations[idx].topics.indices {
                    s.botConversations[idx].topics[ti].hasUnread = false
                }
                for si in s.botConversations[idx].sideChats.indices {
                    s.botConversations[idx].sideChats[si].hasUnread = false
                }
                let latestId = Self.latestBotConvBubbleId(s.botConversations[idx])
                if !latestId.isEmpty {
                    s.botConversations[idx].lastReadBubbleId = latestId
                }
            } else {
                s.botConversations[idx].lastReadBubbleId = ""
            }
        }
        if next == 0 {
            if let conv = state.botConversations.first(where: { $0.id == conversationId }) {
                recordBotConvReadWatermark(conv, clearAllScopes: true, pendingMarkRead: true)
            }
            sendBotConvMarkRead(conversationId, clearAllScopes: true)
        } else {
            clearBotConvReadWatermark(conversationId)
            sendBotConvSetUnread(conversationId, unreadCount: next)
        }
        return next > 0
    }

    @discardableResult
    public func renameBotConversation(_ conversationId: String, newTitle: String) -> Bool {
        let clean = newTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].title = clean
                s.botConversations[i].hasCustomTitle = true
            }
        }
        syncBotConversationToDaemon(conversationId)
        return true
    }

    public func resetBotConversationContext(_ conversationId: String) {
        commit { s in
            guard let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let marker = BotChatBubble(
                id: nextUid("b_reset"),
                isFromUser: false,
                text: "已重置引擎上下文（/reset）· 界面历史记录与人设保留",
                timestamp: "刚刚",
                isContextResetMarker: true
            )
            var updated = updateActiveMessages(of: s.botConversations[i]) { $0 + [marker] }
            updated.lastTime = "刚刚"
            updated.orderSeq = nextBotOrderSeq()
            s.botConversations[i] = updated
        }
        syncBotConversationToDaemon(conversationId)
    }

    @discardableResult
    public func stopBotConversationRun(_ conversationId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              conv.runState == .RUNNING || conv.runState == .APPROVAL_PAUSED else { return false }
        commit { s in
            guard let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            var c = s.botConversations[i]
            c.runState = .IDLE
            c.liveStatusText = nil
            c.liveEmoji = nil
            c.liveAction = nil
            c.liveEye = nil
            c.lastTime = "刚刚"
            if !daemonClient.isConnected { c.messageSeq += 1 }
            c.tickets = c.tickets.map { t in
                var tc = t
                if tc.status == .RUNNING {
                    tc.status = .DONE
                    tc.summary = "已手动停止"
                }
                return tc
            }
            func rejectPending(_ messages: inout [BotChatBubble]) {
                for i in messages.indices where messages[i].approvalCard?.decision == .PENDING {
                    messages[i].approvalCard?.decision = .REJECTED
                }
            }
            rejectPending(&c.messages)
            for i in c.topics.indices { rejectPending(&c.topics[i].messages) }
            for i in c.sideChats.indices { rejectPending(&c.sideChats[i].messages) }
            c = updateActiveMessages(of: c) { msgs in
                var list = msgs.map { b in
                    var bc = b
                    if bc.reactions.contains(where: { !$0.isFromUser }) {
                        bc.reactions = bc.reactions.filter { $0.isFromUser }
                    }
                    return bc
                }
                if let lastReal = list.lastIndex(where: { !$0.isContextResetMarker }), !list[lastReal].isFromUser {
                    list[lastReal].deliveryStatus = .INTERRUPTED
                }
                list.append(BotChatBubble(
                    id: nextUid("b_stop"),
                    isFromUser: false,
                    text: "已停止生成",
                    timestamp: "刚刚",
                    isContextResetMarker: true
                ))
                return list
            }
            s.botConversations[i] = c
            for bi in s.bots.indices where s.bots[bi].runState == .RUNNING || s.bots[bi].runState == .APPROVAL_PAUSED {
                let bid = s.bots[bi].id
                if bid == c.botId || (c.kind == .GROUP && c.memberBotIds.contains(bid)) {
                    let busyElsewhere = s.botConversations.contains { o in
                        o.id != c.id && (o.runState == .RUNNING || o.runState == .APPROVAL_PAUSED) && (o.botId == bid || (o.kind == .GROUP && o.memberBotIds.contains(bid)))
                    }
                    if !busyElsewhere {
                        s.bots[bi].runState = s.bots[bi].cronLabel != nil ? .SCHEDULED_WATCH : .IDLE
                        let hName = s.connectedDevices.first { $0.id == s.bots[bi].hostId }?.name ?? "宿主机"
                        s.bots[bi].statusText = "\(hName) · 已停止"
                    }
                }
            }
        }
        if daemonClient.isConnected {
            struct BotStopParams: Encodable, Sendable { let conversationId: String }
            daemonClient.fireRPC(method: "bot.stop", params: BotStopParams(conversationId: conversationId))
        }
        return true
    }

    // MARK: - Memory Markdown Helpers

    private func extractMemoryBullets(_ markdown: String) -> [String] {
        var seen = Set<String>()
        var out: [String] = []
        for raw in markdown.components(separatedBy: "\n") {
            let t = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if t.hasPrefix("- ") || t.hasPrefix("* ") {
                let val = String(t.dropFirst(2)).trimmingCharacters(in: .whitespacesAndNewlines)
                if !val.isEmpty && !seen.contains(val) {
                    seen.insert(val)
                    out.append(val)
                }
            }
        }
        return out
    }

    private func mergeBulletIntoMemoryMd(_ existingMd: String, bulletText: String) -> String? {
        let normalized = existingMd.replacingOccurrences(of: "\r\n", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        let bulletLine = "- \(bulletText)"
        let lines = normalized.isEmpty ? [String]() : normalized.components(separatedBy: "\n")
        if lines.contains(where: { $0.trimmingCharacters(in: .whitespacesAndNewlines) == bulletLine }) { return nil }
        let header = "## 近期自动沉淀"
        guard let hIdx = lines.firstIndex(where: { $0.trimmingCharacters(in: .whitespacesAndNewlines) == header }) else {
            return (normalized.isEmpty ? "# MEMORY.md\n\n" : "\(normalized)\n\n") + "\(header)\n\(bulletLine)"
        }
        let after = Array(lines.dropFirst(hIdx + 1))
        let nextHeading = after.firstIndex { $0.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("## ") }
        let sec = nextHeading.map { Array(after.prefix($0)) } ?? after
        let tail = nextHeading.map { Array(after.dropFirst($0)) } ?? []
        var kept: [String] = [bulletLine]
        for l in sec {
            let tl = l.trimmingCharacters(in: .whitespacesAndNewlines)
            if !tl.isEmpty && !kept.contains(tl) { kept.append(tl) }
            if kept.count >= 6 { break }
        }
        var res = Array(lines.prefix(hIdx + 1)) + kept
        if !tail.isEmpty { res.append(""); res.append(contentsOf: tail) }
        return res.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func autoDistillBots(_ bots: [BotContact], botIds: [String], rawText: String) -> [BotContact] {
        let stripped = rawText
            .replacingOccurrences(of: steerPrefix, with: "")
            .replacingOccurrences(of: legacySteerPrefix, with: "")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard stripped.count >= 2 && !stripped.hasPrefix("/") else { return bots }
        let insight = stripped.count > 68 ? String(stripped.prefix(68)) + "…" : stripped
        let targetSet = Set(botIds)
        return bots.map { b in
            guard targetSet.contains(b.id), b.autoUpdateMemory,
                  let updatedMd = mergeBulletIntoMemoryMd(b.memoryMarkdown, bulletText: insight) else {
                return b
            }
            var copy = b
            copy.memoryMarkdown = updatedMd
            copy.memories = extractMemoryBullets(updatedMd)
            copy.memoryUpdatedAt = "刚刚自动更新"
            return copy
        }
    }

    public func remoteHostSupportsNativeBotQuoteContext() -> Bool {
        isMiloVersionAtLeast(daemonClient.currentHostInfo?.version, 2, 35, 14)
    }

    private func isOutOfBandBotBubble(_ b: BotChatBubble) -> Bool {
        if let pk = b.proactiveKind, !pk.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return true
        }
        let id = b.id.trimmingCharacters(in: .whitespacesAndNewlines)
        if id.hasPrefix("ba_pr") || id.hasPrefix("ba_rt") || id.hasPrefix("ba_tk") || id.hasPrefix("ba_btk") || id.hasPrefix("bu_fw") {
            return true
        }
        return b.forwardRecord != nil
    }

    private func isProactiveNegativeReplyOption(_ text: String) -> Bool {
        let lower = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return lower.contains("少推这类") || lower.contains("少发这类") ||
            lower.contains("别推这类") || lower.contains("不感兴趣") ||
            lower.contains("less like this")
    }

    private func cleanupOrphanedReplyingBubbles(_ msgs: [BotChatBubble], keepBubbleId: String? = nil) -> [BotChatBubble] {
        msgs.compactMap { b in
            guard !b.isFromUser && b.id != keepBubbleId && b.deliveryStatus == .REPLYING else {
                return b
            }
            let hasContent = !b.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                !(b.thinkingText?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true) ||
                !b.processSteps.isEmpty ||
                !b.attachments.isEmpty ||
                b.approvalCard != nil ||
                b.questionCard != nil ||
                b.takeoverCard != nil ||
                b.runDiffCard != nil
            if !hasContent {
                return nil
            }
            var copy = b
            copy.deliveryStatus = .INTERRUPTED
            copy.activityLabel = nil
            return copy
        }
    }

    internal func formatBotBubbleBodyForModel(_ b: BotChatBubble) -> String {
        var body = stripMiloRefContext(b.text).trimmingCharacters(in: .whitespacesAndNewlines)
        if let fw = b.forwardRecord, !fw.lines.isEmpty {
            let title = fw.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "聊天记录" : fw.title.trimmingCharacters(in: .whitespacesAndNewlines)
            let linesText = fw.lines.prefix(30).compactMap { l -> String? in
                let t = l.trimmingCharacters(in: .whitespacesAndNewlines)
                return t.isEmpty ? nil : "- \(t)"
            }.joined(separator: "\n")
            let suffix = fw.lines.count > 30 ? "\n…（共 \(fw.lines.count) 条）" : ""
            let fwBlock = String("[转发聊天记录 · \(title)]\n\(linesText)\(suffix)".prefix(1800))
            body = (body.isEmpty || body == "[聊天记录] \(title)") ? fwBlock : "\(body)\n\n\(fwBlock)"
        }
        if !b.isFromUser, let qc = b.questionCard, !qc.question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            let opts = qc.options.isEmpty ? "" : "（选项：\(qc.options.joined(separator: " / "))）"
            let chosen = (qc.selectedOption?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap { $0.isEmpty ? nil : "，用户已选：\($0)" } ?? ""
            let qLine = "[附确认问题：\(qc.question.trimmingCharacters(in: .whitespacesAndNewlines))\(opts)\(chosen)]"
            body = body.isEmpty ? qLine : "\(body)\n\(qLine)"
        }
        if body.isEmpty && !b.attachments.isEmpty {
            let names = b.attachments.map(\.name).filter { !$0.isEmpty }
            if !names.isEmpty {
                body = "[附件：\(names.joined(separator: "、"))]"
            }
        }
        return body
    }

    internal func formatBotQuoteBlockForModel(_ rq: BotReplyQuote, in conv: BotConversation, scopeMsgs: [BotChatBubble]) -> String {
        let target = scopeMsgs.last(where: { $0.id == rq.bubbleId }) ?? findBotBubble(in: conv, bubbleId: rq.bubbleId)
        let rawSender = rq.senderName.trimmingCharacters(in: .whitespacesAndNewlines)
        let sender: String = {
            if rawSender == "我" || rawSender.lowercased() == "me" { return "用户" }
            if !rawSender.isEmpty { return rawSender }
            if let t = target {
                if t.isFromUser { return "用户" }
                return botBubbleSenderName(conv: conv, bubble: t)
            }
            return ""
        }()
        let originTag: String = {
            guard let t = target else { return "" }
            if let pk = t.proactiveKind, !pk.isEmpty {
                let badge = localizedProactiveKindBadge(pk) ?? "主动消息"
                return "（主动消息 · \(badge)）"
            }
            if t.id.hasPrefix("ba_pr") { return "（主动消息）" }
            if t.id.hasPrefix("ba_rt") { return "（定时巡检消息）" }
            return ""
        }()
        let quotedText: String = {
            guard let t = target else { return rq.excerpt.trimmingCharacters(in: .whitespacesAndNewlines) }
            let full = String(formatBotBubbleBodyForModel(t).prefix(2400))
            let exc = rq.excerpt.trimmingCharacters(in: .whitespacesAndNewlines)
            let normFull = full.replacingOccurrences(of: "**", with: "").replacingOccurrences(of: "`", with: "")
            let normExc = exc.trimmingCharacters(in: CharacterSet(charactersIn: "….")).replacingOccurrences(of: "**", with: "").replacingOccurrences(of: "`", with: "")
            if !normExc.isEmpty && !normFull.contains(normExc) {
                return full.isEmpty ? exc : "\(full)\n[引用焦点：\(exc)]"
            }
            return full
        }()
        if quotedText.isEmpty && sender.isEmpty { return "" }
        var lines: [String] = []
        lines.append(sender.isEmpty ? "[引用回复原文\(originTag)]" : "[引用回复 \(sender)\(originTag) 的原文]")
        if !quotedText.isEmpty {
            for line in quotedText.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
                lines.append("> \(line)")
            }
        }
        return lines.joined(separator: "\n")
    }

    internal func buildLegacyRemoteRefContextEnvelope(
        userText: String,
        conv: BotConversation,
        scopeMsgs: [BotChatBubble],
        excludeUserBubbleId: String? = nil,
        excludeBotBubbleId: String? = nil,
        replyQuote: BotReplyQuote? = nil
    ) -> String {
        let cleanUser = stripMiloRefContext(userText).trimmingCharacters(in: .whitespacesAndNewlines)
        var blocks: [String] = []
        var endIdx = scopeMsgs.count
        if let uid = excludeUserBubbleId, let found = scopeMsgs.lastIndex(where: { $0.id == uid }) {
            endIdx = found
        }
        let quotedId = replyQuote?.bubbleId.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var oob: [BotChatBubble] = []
        for i in stride(from: endIdx - 1, through: 0, by: -1) {
            let b = scopeMsgs[i]
            if b.id == excludeUserBubbleId || b.id == excludeBotBubbleId { continue }
            if b.isContextResetMarker { break }
            if !b.isFromUser && !isOutOfBandBotBubble(b) && b.deliveryStatus == .REPLIED { break }
            if isOutOfBandBotBubble(b) || b.isFromUser {
                if !quotedId.isEmpty && b.id == quotedId { continue }
                oob.append(b)
                if oob.count >= 8 { break }
            }
        }
        if !oob.isEmpty {
            oob.reverse()
            let botName = state.bots.first(where: { $0.id == conv.botId })?.name ?? (conv.title.isEmpty ? "助手" : conv.title)
            var out: [String] = [
                "[会话增量上下文同步：以下消息是在上一轮已完成会话之后新增的主动消息、转发记录或尚未完成的提问，当前会话历史尚未包含其原文，请结合这些原文回应用户]"
            ]
            var hasEntry = false
            for b in oob {
                var body = String(formatBotBubbleBodyForModel(b).prefix(2000))
                if b.isFromUser, let brq = b.replyQuote, brq.bubbleId != quotedId {
                    let qb = formatBotQuoteBlockForModel(brq, in: conv, scopeMsgs: scopeMsgs)
                    if !qb.isEmpty {
                        body = String("\(qb)\n\n\(body)".prefix(2400))
                    }
                }
                guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                hasEntry = true
                if b.isFromUser && (b.forwardRecord != nil || b.id.hasPrefix("bu_fw")) {
                    out.append("- 用户刚才转发进对话的记录：")
                } else if b.isFromUser {
                    out.append("- 用户上一条尚未执行完的消息：")
                } else if (b.proactiveKind?.isEmpty == false) || b.id.hasPrefix("ba_pr") {
                    let badge = localizedProactiveKindBadge(b.proactiveKind) ?? "主动消息"
                    out.append("- 你（\(botName)）刚才主动发给用户的消息（\(badge)）：")
                } else if b.id.hasPrefix("ba_rt") {
                    out.append("- 你（\(botName)）刚才发送给用户的定时巡检提醒：")
                } else {
                    out.append("- 你（\(botName)）刚才发送的系统消息：")
                }
                for line in body.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
                    out.append("  > \(line)")
                }
            }
            if hasEntry {
                blocks.append(out.joined(separator: "\n"))
            }
        }
        if let rq = replyQuote {
            let qb = formatBotQuoteBlockForModel(rq, in: conv, scopeMsgs: scopeMsgs)
            if !qb.isEmpty {
                blocks.append(qb)
            }
        }
        if blocks.isEmpty { return cleanUser }
        let header = "\(miloRefContextOpenTag)\n\(blocks.joined(separator: "\n\n"))\n\(miloRefContextCloseTag)"
        return cleanUser.isEmpty ? header : "\(header)\n\(cleanUser)"
    }

    public func findBotBubble(in conv: BotConversation, bubbleId: String) -> BotChatBubble? {
        let bid = bubbleId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !bid.isEmpty else { return nil }
        if let found = activeMessages(of: conv).last(where: { $0.id == bid }) { return found }
        if let found = conv.messages.last(where: { $0.id == bid }) { return found }
        for tp in conv.topics {
            if let found = tp.messages.last(where: { $0.id == bid }) { return found }
        }
        for sc in conv.sideChats {
            if let found = sc.messages.last(where: { $0.id == bid }) { return found }
        }
        return nil
    }

    private func appendBotReplies(
        in s: AppState,
        conv: BotConversation,
        trimmed: String,
        effectivePrompt: String,
        attachSummary: String,
        attachments: [ComposerAttachment],
        miniProgramTag: String?,
        asSteer: Bool,
        replyQuote: BotReplyQuote?
    ) -> (replies: [BotChatBubble], newTickets: [BotTicketItem]?) {
        let bot = s.bots.first { $0.id == conv.botId }
        let resolvedQuotedExcerpt: String = {
            guard let rq = replyQuote else { return "" }
            if let target = findBotBubble(in: conv, bubbleId: rq.bubbleId) {
                let fullPlain = botBubblePlainText(target)
                if !fullPlain.isEmpty && fullPlain != "消息" {
                    return String(fullPlain.prefix(80))
                }
            }
            return String(rq.excerpt.prefix(80))
        }()
        let quoteHint = replyQuote != nil ? "关于你引用的「\(replyQuote!.senderName)：\(resolvedQuotedExcerpt)」，" : ""

        if conv.kind == .GROUP {
            let members = conv.memberBotIds.compactMap { bid in s.bots.first { $0.id == bid } }
            let mentionAll = effectivePrompt.contains("@全体成员") || effectivePrompt.contains("@全体")
            let mentioned = mentionAll ? members : members.filter {
                effectivePrompt.contains("@\($0.name)") || effectivePrompt.lowercased().contains($0.handle.lowercased())
            }
            var replies: [BotChatBubble] = []

            switch conv.discussionMode {
            case .MENTION_ONLY:
                if mentioned.isEmpty && miniProgramTag == nil { return ([], nil) }
                let targets = !mentioned.isEmpty ? mentioned : Array(members.prefix(1))
                for m in targets {
                    replies.append(BotChatBubble(
                        id: nextUid("ba"),
                        isFromUser: false,
                        text: "\(quoteHint)收到点名，针对 **\(effectivePrompt)** 从 `\(m.roleTag)` 视角补充建议如下。",
                        timestamp: "刚刚",
                        speakerBotId: m.id,
                        engineBadge: m.model
                    ))
                }
            case .PARALLEL:
                let targets = !mentioned.isEmpty ? mentioned : members
                for m in targets {
                    replies.append(BotChatBubble(
                        id: nextUid("ba"),
                        isFromUser: false,
                        text: "**[\(m.roleTag)]** \(quoteHint)独立结论：围绕 **\(effectivePrompt)**，建议优先确保 `\(m.skills.first ?? m.roleTag)` 边界稳定。",
                        timestamp: "刚刚",
                        speakerBotId: m.id,
                        engineBadge: m.model
                    ))
                }
            case .ROUNDTABLE:
                for (idx, m) in members.enumerated() {
                    let prevName = idx > 0 ? members[idx - 1].name : nil
                    let prefix = prevName != nil ? "承接 **@\(prevName!)** 的意见，" : "首轮切入：\(quoteHint)"
                    replies.append(BotChatBubble(
                        id: nextUid("ba"),
                        isFromUser: false,
                        text: "\(prefix)针对 **\(effectivePrompt)**，`\(m.name)` 认为应落地 `\(m.skills.first ?? m.roleTag)`。",
                        timestamp: "刚刚",
                        speakerBotId: m.id,
                        engineBadge: m.model
                    ))
                }
                if members.count >= 2, let lead = members.first {
                    replies.append(BotChatBubble(
                        id: nextUid("ba_sum"),
                        isFromUser: false,
                        text: "**[圆桌共识收口]** 已串联 \(members.count) 位成员意见：先对齐核心数据边界，再推进交互与回归验证。",
                        timestamp: "刚刚",
                        speakerBotId: lead.id,
                        engineBadge: lead.model
                    ))
                }
            case .BLIND_REVIEW:
                for m in members {
                    replies.append(BotChatBubble(
                        id: nextUid("ba"),
                        isFromUser: false,
                        text: "**[独立盲评 · 首轮]** \(quoteHint)未参考其他成员输出，对 **\(effectivePrompt)** 给出独立评估：边界清晰，可执行。",
                        timestamp: "刚刚",
                        speakerBotId: m.id,
                        engineBadge: m.model
                    ))
                }
                if members.count >= 2, let lead = members.first {
                    replies.append(BotChatBubble(
                        id: nextUid("ba_sum"),
                        isFromUser: false,
                        text: "**[盲评交叉汇总]** \(members.count) 份独立审阅结论一致通过，无阻塞性分歧。",
                        timestamp: "刚刚",
                        speakerBotId: lead.id,
                        engineBadge: lead.model
                    ))
                }
            }
            return (replies, nil)
        }

        if conv.kind == .DISPATCHER {
            let leadModel = conv.sessionModelOverride ?? bot?.model ?? "Claude 4.6 Opus"
            let t1 = BotTicketItem(id: nextUid("tk"), title: "拆解与方案核对：\(String(effectivePrompt.prefix(12)))", engineName: "Claude Code", status: .DONE, summary: "已完成上下文检索")
            let t2 = BotTicketItem(id: nextUid("tk"), title: "实施并运行静态验证", engineName: "Codex", status: .WAITING_ACCEPTANCE, summary: "已产出可验收成果")
            let reply = BotChatBubble(
                id: nextUid("ba"),
                isFromUser: false,
                text: "\(quoteHint)已将目标 **「\(effectivePrompt)」** 拆解为新工单并委派本机 CLI：\n\n- **工单 #1**（Claude Code）：已完成边界梳理\n- **工单 #2**（Codex）：已产出候选方案",
                timestamp: "刚刚",
                speakerBotId: conv.botId,
                engineBadge: leadModel,
                processSteps: [
                    BotProcessStep(title: "幕僚长工单拆解与派发", command: "dispatcher split --engines claude,codex", durationLabel: "0.9s", outputLog: "Dispatched 2 tickets under \(bot?.workspacePath ?? "~/Workspace")")
                ]
            )
            return ([reply], [t1, t2] + conv.tickets)
        }

        let activeModel = conv.sessionModelOverride ?? bot?.model ?? "默认模型"
        let hostName = s.connectedDevices.first { $0.id == conv.hostId }?.name ?? "宿主机"
        let replyText: String
        if let mpTag = miniProgramTag {
            replyText = "\(quoteHint)已接收小程序「\(mpTag)」回传结果，正在基于 **\(activeModel)** 延续当前上下文处理。"
        } else if asSteer {
            replyText = "\(quoteHint)已按你的实时引导 **「\(effectivePrompt)」** 修正当前执行方向，继续在 `\(hostName)` 推进。"
        } else if !attachments.isEmpty && trimmed.isEmpty {
            replyText = "\(quoteHint)已接收附件 \(attachSummary)，`\(bot?.name ?? "Bot")`（`\(activeModel)`）已纳入上下文等待下一步指令。"
        } else {
            replyText = "\(quoteHint)收到：**\(effectivePrompt)**。`\(bot?.name ?? "Bot")` 已在 `\(hostName)` 按 `\(bot?.roleTag ?? "默认职责")`（`\(activeModel)`）完成整理。"
        }

        return ([
            BotChatBubble(
                id: nextUid("ba"),
                isFromUser: false,
                text: replyText,
                timestamp: "刚刚",
                speakerBotId: conv.botId,
                engineBadge: activeModel,
                processSteps: [
                    BotProcessStep(
                        title: "宿主机上下文执行",
                        command: "\((bot?.providerName ?? "claude").lowercased()) run --cwd \(bot?.workspacePath ?? ".")",
                        durationLabel: "0.7s",
                        outputLog: "Exit 0 · context synced cleanly"
                    )
                ]
            )
        ], nil)
    }

    @discardableResult
    public func sendBotConversationMessage(
        _ conversationId: String,
        text: String,
        miniProgramTag: String? = nil,
        asSteer: Bool = false,
        attachments: [ComposerAttachment] = [],
        replyQuote: BotReplyQuote? = nil
    ) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !attachments.isEmpty else { return false }
        if hasFailedAttachments(attachments) {
            showToast(L("有附件上传失败，请点击重试或移除后再发送", "Some attachments failed to upload. Retry or remove them before sending."))
            return false
        }
        if hasUploadingAttachments(attachments) {
            showToast(L("附件正在上传中，请等待上传完成后再发送", "Attachments are still uploading. Wait for them to finish before sending."))
            return false
        }
        if !isActiveWorkspaceReadyForSend || ((!inMemory || liveDaemonURL != nil) && !daemonClient.isConnected) {
            showToast(L("未连接到电脑，未发送，已保留内容和附件", "Not connected to host; not sent — draft and attachments preserved"))
            return false
        }
        if attachments.isEmpty && trimmed.lowercased() == "/reset" {
            updateBotConversationDraft(conversationId, draft: "")
            resetBotConversationContext(conversationId)
            return true
        }
        if attachments.isEmpty && trimmed.lowercased() == "/stop" {
            updateBotConversationDraft(conversationId, draft: "")
            _ = stopBotConversationRun(conversationId)
            return true
        }
        guard state.botConversations.contains(where: { $0.id == conversationId }) else { return false }

        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let conv = s.botConversations[ci]
            let attachSummary = attachments.map { "\($0.kind.localizedLabel)「\($0.name)」" }.joined(separator: "、")
            let effectivePrompt = trimmed.isEmpty ? attachSummary : trimmed

            if conv.kind != .GROUP && conv.runState == .RUNNING && !asSteer && miniProgramTag == nil {
                let qbId = nextUid("bu_q")
                let pinReactions: [BotBubbleReaction] = conv.botId.isEmpty ? [] : [
                    BotBubbleReaction(emoji: "📌", actorId: conv.botId, isFromUser: false)
                ]
                let queuedBubble = BotChatBubble(
                    id: qbId,
                    isFromUser: true,
                    text: trimmed,
                    timestamp: "刚刚",
                    deliveryStatus: .QUEUED,
                    reactions: pinReactions,
                    attachments: attachments,
                    replyQuote: replyQuote
                )
                let queuedItem = BotQueuedPrompt(
                    id: nextUid("qp"),
                    text: effectivePrompt,
                    createdAt: "刚刚",
                    isLockedDispatched: false,
                    bubbleId: qbId,
                    topicId: conv.kind == .GROUP ? conv.activeTopicId : nil,
                    sideChatId: conv.kind != .GROUP ? conv.activeSideChatId : nil,
                    attachments: attachments,
                    replyQuote: replyQuote
                )
                var cleared = conv
                if let sid = cleared.activeSideChatId, let sci = cleared.sideChats.firstIndex(where: { $0.id == sid }) {
                    cleared.sideChats[sci].draftText = ""
                } else {
                    cleared.draftText = ""
                }
                cleared.queuedPrompts.append(queuedItem)
                cleared.lastTime = "刚刚"
                cleared.orderSeq = nextBotOrderSeq()
                if !daemonClient.isConnected { cleared.messageSeq += 1 }
                s.botConversations[ci] = updateActiveMessages(of: cleared) { $0 + [queuedBubble] }
                let updatedQueuedConv = s.botConversations[ci]
                if daemonClient.isConnected {
                    Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                        guard let self, self.workspaceConnectionGeneration == workspace else { return }
                        let resolved = await self.uploadAttachmentsIfNeeded(attachments)
                        guard self.workspaceConnectionGeneration == workspace else { return }
                        let latestConv = self.applyUploadedAttachments(
                            conversationId: conversationId,
                            bubbleId: qbId,
                            uploaded: resolved
                        ) ?? updatedQueuedConv
                        struct BotQueueSendParams: Encodable, Sendable {
                            let conversationId: String
                            let conversation: WireBotConversation
                            let text: String
                            let userBubbleId: String
                            let topicId: String?
                            let sideChatId: String?
                            let attachments: [WireAttachment]
                            let replyQuote: BotReplyQuote?
                        }
                        let queuedWireText = self.remoteHostSupportsNativeBotQuoteContext()
                            ? trimmed
                            : self.buildLegacyRemoteRefContextEnvelope(
                                userText: trimmed,
                                conv: latestConv,
                                scopeMsgs: self.activeMessages(of: latestConv),
                                excludeUserBubbleId: qbId,
                                replyQuote: replyQuote
                            )
                        self.daemonClient.fireRPC(method: "bot.send", params: BotQueueSendParams(
                            conversationId: conversationId,
                            conversation: WireBotConversation(domain: latestConv),
                            text: queuedWireText,
                            userBubbleId: qbId,
                            topicId: latestConv.kind == .GROUP ? latestConv.activeTopicId : nil,
                            sideChatId: latestConv.kind != .GROUP ? latestConv.activeSideChatId : nil,
                            attachments: resolved.map(WireAttachment.fromDomain),
                            replyQuote: replyQuote
                        ))
                    }
                }
                return
            }

            let userBubble = BotChatBubble(
                id: nextUid("bu"),
                isFromUser: true,
                text: asSteer && !trimmed.isEmpty ? "\(steerPrefix)\(trimmed)" : trimmed,
                timestamp: "刚刚",
                miniProgramTag: miniProgramTag,
                deliveryStatus: daemonClient.isConnected ? .SENT : .REPLIED,
                attachments: attachments,
                replyQuote: replyQuote
            )

            if daemonClient.isConnected {
                let bot = s.bots.first { $0.id == conv.botId }
                let botBubbleId = nextUid("ba")
                let botModel = conv.sessionModelOverride ?? bot?.model ?? "Claude 4.6 Opus"
                let placeholder = BotChatBubble(
                    id: botBubbleId,
                    isFromUser: false,
                    text: "",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: botModel,
                    deliveryStatus: .REPLYING
                )
                var base = conv
                Self.clearGroupSessionOverrides(&base)
                if base.kind == .GROUP, let tid = base.activeTopicId, let ti = base.topics.firstIndex(where: { $0.id == tid }) {
                    base.topics[ti].draftText = ""
                } else if base.kind != .GROUP, let sid = base.activeSideChatId, let si = base.sideChats.firstIndex(where: { $0.id == sid }) {
                    base.sideChats[si].draftText = ""
                } else {
                    base.draftText = ""
                }
                base.runState = .RUNNING
                base.liveStatusText = base.kind == .GROUP ? nil : "已读"
                base.liveEmoji = base.kind == .GROUP ? nil : "👀"
                base.liveAction = base.kind == .GROUP ? nil : "perk_up"
                base.liveEye = nil
                base.lastTime = "刚刚"
                base.unreadCount = 0
                base.orderSeq = nextBotOrderSeq()
                let updatedConv = updateActiveMessages(of: base) { msgs in
                    let cleaned = self.cleanupOrphanedReplyingBubbles(msgs)
                    return base.kind == .GROUP ? (cleaned + [userBubble]) : (cleaned + [userBubble, placeholder])
                }
                s.botConversations[ci] = updatedConv
                recordBotConvReadWatermark(
                    updatedConv,
                    topicId: updatedConv.kind == .GROUP ? updatedConv.activeTopicId : nil,
                    sideChatId: updatedConv.kind != .GROUP ? updatedConv.activeSideChatId : nil,
                    pendingMarkRead: false
                )
                Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                    guard let self, self.workspaceConnectionGeneration == workspace else { return }
                    let resolved = await self.uploadAttachmentsIfNeeded(attachments)
                    guard self.workspaceConnectionGeneration == workspace else { return }
                    let latestConv = self.applyUploadedAttachments(
                        conversationId: conversationId,
                        bubbleId: userBubble.id,
                        uploaded: resolved
                    ) ?? updatedConv
                    struct BotSendParams: Encodable, Sendable {
                        let conversationId: String
                        let conversation: WireBotConversation
                        let text: String
                        let userBubbleId: String
                        let botBubbleId: String
                        let topicId: String?
                        let sideChatId: String?
                        let miniProgramTag: String?
                        let asSteer: Bool
                        let attachments: [WireAttachment]
                        let replyQuote: BotReplyQuote?
                    }
                    let wireSendText = self.remoteHostSupportsNativeBotQuoteContext()
                        ? trimmed
                        : self.buildLegacyRemoteRefContextEnvelope(
                            userText: trimmed,
                            conv: latestConv,
                            scopeMsgs: self.activeMessages(of: latestConv),
                            excludeUserBubbleId: userBubble.id,
                            excludeBotBubbleId: botBubbleId,
                            replyQuote: replyQuote
                        )
                    self.daemonClient.fireRPC(method: "bot.send", params: BotSendParams(
                        conversationId: conversationId,
                        conversation: WireBotConversation(domain: latestConv),
                        text: wireSendText,
                        userBubbleId: userBubble.id,
                        botBubbleId: botBubbleId,
                        topicId: latestConv.kind == .GROUP ? latestConv.activeTopicId : nil,
                        sideChatId: latestConv.kind != .GROUP ? latestConv.activeSideChatId : nil,
                        miniProgramTag: miniProgramTag,
                        asSteer: asSteer,
                        attachments: resolved.map(WireAttachment.fromDomain),
                        replyQuote: replyQuote
                    ))
                }
                return
            }

            if !inMemory || liveDaemonURL != nil {
                var base = conv
                Self.clearGroupSessionOverrides(&base)
                if base.kind == .GROUP, let tid = base.activeTopicId, let ti = base.topics.firstIndex(where: { $0.id == tid }) {
                    base.topics[ti].draftText = ""
                } else if base.kind != .GROUP, let sid = base.activeSideChatId, let si = base.sideChats.firstIndex(where: { $0.id == sid }) {
                    base.sideChats[si].draftText = ""
                } else {
                    base.draftText = ""
                }
                base.runState = .IDLE
                base.lastTime = "未连接"
                let notice = BotChatBubble(
                    id: nextUid("ba_err"),
                    isFromUser: false,
                    text: "**守护进程未连接**：请在右上角或 `设置 -> 宿主机` 连接本机或远端 `milod` 后再下发指令。",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: "离线",
                    deliveryStatus: .FAILED
                )
                s.botConversations[ci] = updateActiveMessages(of: base) { $0 + [userBubble, notice] }
                return
            }

            let (replies, newTickets) = appendBotReplies(
                in: s,
                conv: conv,
                trimmed: trimmed,
                effectivePrompt: effectivePrompt,
                attachSummary: attachSummary,
                attachments: attachments,
                miniProgramTag: miniProgramTag,
                asSteer: asSteer,
                replyQuote: replyQuote
            )

            var base = conv
            if base.kind == .GROUP, let tid = base.activeTopicId, let ti = base.topics.firstIndex(where: { $0.id == tid }) {
                base.topics[ti].draftText = ""
            } else if base.kind != .GROUP, let sid = base.activeSideChatId, let si = base.sideChats.firstIndex(where: { $0.id == sid }) {
                base.sideChats[si].draftText = ""
            } else {
                base.draftText = ""
            }
            if let newTickets { base.tickets = newTickets }
            base.lastTime = "刚刚"
            base.unreadCount = 0
            base.orderSeq = nextBotOrderSeq()
            s.botConversations[ci] = updateActiveMessages(of: base) { $0 + [userBubble] + replies }

            if !trimmed.isEmpty {
                if conv.kind == .GROUP {
                    let members = conv.memberBotIds.compactMap { id in s.bots.first { $0.id == id } }
                    let mentionAll = trimmed.contains("@全体成员") || trimmed.contains("@全体")
                    let mentioned = mentionAll ? members : members.filter { trimmed.contains("@\($0.name)") || trimmed.lowercased().contains($0.handle.lowercased()) }
                    let targetIds = !mentioned.isEmpty ? mentioned.map(\.id) : (conv.discussionMode != .MENTION_ONLY ? [conv.botId] : [])
                    if !targetIds.isEmpty { s.bots = autoDistillBots(s.bots, botIds: targetIds, rawText: trimmed) }
                } else if conv.activeSideChatId == nil {
                    s.bots = autoDistillBots(s.bots, botIds: [conv.botId], rawText: trimmed)
                }
            }
        }
        return true
    }

    @discardableResult
    public func resendFailedBotBubble(_ conversationId: String, bubbleId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let failed = activeMessages(of: conv).first(where: { $0.id == bubbleId }),
              failed.isFromUser, failed.deliveryStatus == .FAILED else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i] = updateActiveMessages(of: s.botConversations[i]) { $0.filter { $0.id != bubbleId } }
            }
        }
        let stripped = stripSteerPrefix(stripMiloRefContext(failed.text))
        let isSteer = stripped.isSteer
        let body = stripped.body
        sendBotConversationMessage(conversationId, text: body, miniProgramTag: failed.miniProgramTag, asSteer: isSteer, attachments: failed.attachments, replyQuote: failed.replyQuote)
        return true
    }

    @discardableResult
    public func retryBotReply(_ conversationId: String, bubbleId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }) else { return false }
        let msgs = activeMessages(of: conv)
        guard let idx = msgs.firstIndex(where: { $0.id == bubbleId }) else { return false }
        let target = msgs[idx]
        guard !target.isFromUser, (target.deliveryStatus == .INTERRUPTED || target.deliveryStatus == .FAILED) else { return false }
        guard let prompt = msgs.prefix(idx).last(where: { $0.isFromUser && !$0.isContextResetMarker }) else { return false }
        let stripped = stripSteerPrefix(stripMiloRefContext(prompt.text))
        let isSteer = stripped.isSteer
        let body = stripped.body.trimmingCharacters(in: .whitespacesAndNewlines)
        let attachSummary = prompt.attachments.map { "\($0.kind.localizedLabel)「\($0.name)」" }.joined(separator: "、")
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            if daemonClient.isConnected {
                let bot = s.bots.first { $0.id == conv.botId }
                let botBubbleId = nextUid("ba")
                let botModel = conv.sessionModelOverride ?? bot?.model ?? "Claude 4.6 Sonnet"
                let placeholder = BotChatBubble(
                    id: botBubbleId,
                    isFromUser: false,
                    text: "",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: botModel,
                    deliveryStatus: .REPLYING
                )
                var base = s.botConversations[ci]
                Self.clearGroupSessionOverrides(&base)
                base.runState = .RUNNING
                base.lastTime = "刚刚"
                base.orderSeq = nextBotOrderSeq()
                let updatedConv = updateActiveMessages(of: base) { msgs in
                    let filtered = msgs.filter { $0.id != bubbleId }
                    return base.kind == .GROUP ? filtered : (filtered + [placeholder])
                }
                s.botConversations[ci] = updatedConv
                let promptAttachments = prompt.attachments
                let promptBubbleId = prompt.id
                let promptMiniProgram = prompt.miniProgramTag
                let promptQuote = prompt.replyQuote
                Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                    guard let self, self.workspaceConnectionGeneration == workspace else { return }
                    let uploaded = await self.uploadAttachmentsIfNeeded(promptAttachments)
                    guard self.workspaceConnectionGeneration == workspace else { return }
                    let latestConv = self.applyUploadedAttachments(
                        conversationId: conversationId,
                        bubbleId: promptBubbleId,
                        uploaded: uploaded
                    ) ?? updatedConv
                    struct BotRetryParams: Encodable, Sendable {
                        let conversationId: String
                        let conversation: WireBotConversation
                        let text: String
                        let userBubbleId: String
                        let botBubbleId: String
                        let topicId: String?
                        let sideChatId: String?
                        let miniProgramTag: String?
                        let asSteer: Bool
                        let attachments: [WireAttachment]
                        let replyQuote: BotReplyQuote?
                    }
                    let wireRetryText = self.remoteHostSupportsNativeBotQuoteContext()
                        ? body
                        : self.buildLegacyRemoteRefContextEnvelope(
                            userText: body,
                            conv: latestConv,
                            scopeMsgs: self.activeMessages(of: latestConv),
                            excludeUserBubbleId: promptBubbleId,
                            excludeBotBubbleId: botBubbleId,
                            replyQuote: promptQuote
                        )
                    self.daemonClient.fireRPC(method: "bot.send", params: BotRetryParams(
                        conversationId: conversationId,
                        conversation: WireBotConversation(domain: latestConv),
                        text: wireRetryText,
                        userBubbleId: promptBubbleId,
                        botBubbleId: botBubbleId,
                        topicId: latestConv.kind == .GROUP ? latestConv.activeTopicId : nil,
                        sideChatId: latestConv.kind != .GROUP ? latestConv.activeSideChatId : nil,
                        miniProgramTag: promptMiniProgram,
                        asSteer: isSteer,
                        attachments: uploaded.map(WireAttachment.fromDomain),
                        replyQuote: promptQuote
                    ))
                }
                return
            }
            if !inMemory || liveDaemonURL != nil {
                var base = s.botConversations[ci]
                base.runState = .IDLE
                base.lastTime = "未连接"
                let notice = BotChatBubble(
                    id: nextUid("ba_err"),
                    isFromUser: false,
                    text: "**守护进程未连接**：请在右上角或 `设置 -> 宿主机` 连接本机或远端 `milod` 后再下发指令。",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: "离线",
                    deliveryStatus: .FAILED
                )
                s.botConversations[ci] = updateActiveMessages(of: base) { $0.filter { $0.id != bubbleId } + [notice] }
                return
            }

            let (replies, newTickets) = appendBotReplies(
                in: s,
                conv: s.botConversations[ci],
                trimmed: body,
                effectivePrompt: body.isEmpty ? attachSummary : body,
                attachSummary: attachSummary,
                attachments: prompt.attachments,
                miniProgramTag: prompt.miniProgramTag,
                asSteer: isSteer,
                replyQuote: prompt.replyQuote
            )
            var c = s.botConversations[ci]
            if let newTickets { c.tickets = newTickets }
            c.lastTime = "刚刚"
            c.orderSeq = nextBotOrderSeq()
            s.botConversations[ci] = updateActiveMessages(of: c) { $0.filter { $0.id != bubbleId } + replies }
            reconcileBotConversationRunState(in: &s, conversationIndex: ci)
        }
        return true
    }

    public func toggleProcessExpanded(_ conversationId: String, bubbleId: String) {
        commit { s in
            if let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[ci] = updateActiveMessages(of: s.botConversations[ci]) { msgs in
                    msgs.map { m in
                        var copy = m
                        if copy.id == bubbleId { copy.isProcessExpanded.toggle() }
                        return copy
                    }
                }
            }
        }
    }

    @discardableResult
    public func resolveBotApproval(_ conversationId: String, bubbleId: String, approve: Bool) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let msg = activeMessages(of: conv).first(where: { $0.id == bubbleId }),
              let card = msg.approvalCard, card.decision == .PENDING else { return false }
        if daemonClient.isConnected {
            commit { s in
                guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
                var updated = s.botConversations[ci]
                updated.runState = approve ? .RUNNING : .IDLE
                updated.lastTime = "刚刚"
                updated.orderSeq = nextBotOrderSeq()
                updated = updateActiveMessages(of: updated) { msgs in
                    msgs.map { m in
                        var copy = m
                        if copy.id == bubbleId { copy.approvalCard?.decision = approve ? .APPROVED : .REJECTED }
                        return copy
                    }
                }
                s.botConversations[ci] = updated
            }
            struct ApprParams: Encodable, Sendable {
                let conversationId: String
                let bubbleId: String
                let approve: Bool
            }
            daemonClient.fireRPC(method: "bot.resolveApproval", params: ApprParams(conversationId: conversationId, bubbleId: bubbleId, approve: approve))
            return true
        }
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let bot = s.bots.first { $0.id == conv.botId }
            let reply = BotChatBubble(
                id: nextUid("ba_appr"),
                isFromUser: false,
                text: approve
                    ? "已通过审批「\(card.title)」，命令已在 `\(card.hostName)` 上执行完成（退出码 `0`）。"
                    : "已驳回审批「\(card.title)」，任务安全中止，工作区未作更改。",
                timestamp: "刚刚",
                speakerBotId: conv.botId,
                engineBadge: bot?.model ?? "Claude 4.6 Opus"
            )
            var updated = s.botConversations[ci]
            updated.runState = .IDLE
            updated.lastTime = "刚刚"
            updated.orderSeq = nextBotOrderSeq()
            updated = updateActiveMessages(of: updated) { msgs in
                msgs.map { m in
                    var copy = m
                    if copy.id == bubbleId {
                        copy.approvalCard?.decision = approve ? .APPROVED : .REJECTED
                    }
                    return copy
                } + [reply]
            }
            s.botConversations[ci] = updated
            if let bi = s.bots.firstIndex(where: { $0.id == conv.botId }) {
                s.bots[bi].runState = .IDLE
                let hName = s.connectedDevices.first { $0.id == s.bots[bi].hostId }?.name ?? "Mac"
                s.bots[bi].statusText = "\(hName) · 在线"
            }
        }
        return true
    }

    @discardableResult
    public func answerBotQuestion(_ conversationId: String, bubbleId: String, option: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let targetBubble = activeMessages(of: conv).first(where: { $0.id == bubbleId }),
              let card = targetBubble.questionCard,
              card.selectedOption == nil else { return false }
        let isLive = daemonClient.isConnected
        let nativeQuoteSupported = remoteHostSupportsNativeBotQuoteContext()
        var syncedConvForLegacy: BotConversation?
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let bot = s.bots.first { $0.id == conv.botId }
            var updated = s.botConversations[ci]
            if updated.runState == .QUESTION_PENDING { updated.runState = .IDLE }
            updated.lastTime = "刚刚"
            updated.orderSeq = nextBotOrderSeq()
            if isLive && !nativeQuoteSupported {
                updated.messageSeq += 1
            }
            updated = updateActiveMessages(of: updated) { msgs in
                let mapped = msgs.map { m in
                    var copy = m
                    if copy.id == bubbleId { copy.questionCard?.selectedOption = option }
                    return copy
                }
                if isLive {
                    return mapped
                }
                let reply = BotChatBubble(
                    id: nextUid("ba_q"),
                    isFromUser: false,
                    text: "已确认选择：**\(option)**，已同步写入该 Bot 偏好并应用到当前管线。",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: bot?.model ?? "Claude 4.6 Opus"
                )
                return mapped + [reply]
            }
            s.botConversations[ci] = updated
            syncedConvForLegacy = updated
            if let bi = s.bots.firstIndex(where: { $0.id == conv.botId }), conv.runState == .QUESTION_PENDING {
                s.bots[bi].runState = .IDLE
                let hName = s.connectedDevices.first { $0.id == s.bots[bi].hostId }?.name ?? "Mac"
                s.bots[bi].statusText = "\(hName) · 在线"
            }
            if conv.activeSideChatId == nil {
                s.bots = autoDistillBots(s.bots, botIds: [conv.botId], rawText: "确认偏好：\(option)")
            }
        }
        if isLive {
            if nativeQuoteSupported {
                struct AnswerParams: Encodable, Sendable {
                    let conversationId: String
                    let bubbleId: String
                    let option: String
                }
                daemonClient.fireRPC(method: "bot.answerQuestion", params: AnswerParams(conversationId: conversationId, bubbleId: bubbleId, option: option))
            } else {
                if let latestConv = syncedConvForLegacy {
                    daemonClient.fireRPC(method: "botConv.upsert", params: WireBotConversation(domain: latestConv))
                }
                let cleanOpt = option.trimmingCharacters(in: .whitespacesAndNewlines)
                if !cleanOpt.isEmpty {
                    let speakerName = botBubbleSenderName(conv: conv, bubble: targetBubble)
                    let excerpt = String(botBubblePlainText(targetBubble).prefix(56))
                    let replyText = isProactiveNegativeReplyOption(cleanOpt)
                        ? "我选择：「\(cleanOpt)」。"
                        : "我确认选择：「\(cleanOpt)」，请按此方案继续推进。"
                    let wasBusy = conv.kind != .GROUP && conv.runState == .RUNNING
                    sendBotConversationMessage(
                        conversationId,
                        text: replyText,
                        asSteer: wasBusy,
                        replyQuote: BotReplyQuote(bubbleId: targetBubble.id, senderName: speakerName, excerpt: excerpt)
                    )
                }
            }
        }
        return true
    }

    @discardableResult
    public func resolveBotTakeover(_ conversationId: String, bubbleId: String, handoffValue: String? = nil) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let tk = activeMessages(of: conv).first(where: { $0.id == bubbleId })?.takeoverCard,
              !tk.isResolved else { return false }
        let isLive = daemonClient.isConnected
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let bot = s.bots.first { $0.id == conv.botId }
            var updated = s.botConversations[ci]
            updated.runState = .IDLE
            updated.lastTime = "刚刚"
            updated.orderSeq = nextBotOrderSeq()
            updated = updateActiveMessages(of: updated) { msgs in
                let mapped = msgs.map { m in
                    var copy = m
                    if copy.id == bubbleId { copy.takeoverCard?.isResolved = true }
                    return copy
                }
                if isLive {
                    return mapped
                }
                let reply = BotChatBubble(
                    id: nextUid("ba_tk"),
                    isFromUser: false,
                    text: "人工接管完成，已交还控制权给 **\(bot?.name ?? "Bot")**，`\(tk.hostName)` 巡检链路恢复绿灯。",
                    timestamp: "刚刚",
                    speakerBotId: conv.botId,
                    engineBadge: bot?.model ?? "Gemini 3.1 Pro"
                )
                return mapped + [reply]
            }
            s.botConversations[ci] = updated
            if let bi = s.bots.firstIndex(where: { $0.id == conv.botId }) {
                s.bots[bi].runState = .IDLE
                let hName = s.connectedDevices.first { $0.id == s.bots[bi].hostId }?.name ?? "NAS"
                s.bots[bi].statusText = "\(hName) · 恢复巡检"
            }
        }
        if isLive {
            struct TakeoverParams: Encodable, Sendable {
                let conversationId: String
                let bubbleId: String
                let handoffValue: String?
            }
            let cleanHandoff = handoffValue?.trimmingCharacters(in: .whitespacesAndNewlines)
            daemonClient.fireRPC(
                method: "bot.resolveTakeover",
                params: TakeoverParams(
                    conversationId: conversationId,
                    bubbleId: bubbleId,
                    handoffValue: (cleanHandoff?.isEmpty == false) ? cleanHandoff : nil
                )
            )
        }
        return true
    }

    @discardableResult
    public func dismissBotTakeover(_ conversationId: String, bubbleId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let tk = activeMessages(of: conv).first(where: { $0.id == bubbleId })?.takeoverCard,
              !tk.isResolved else { return false }
        let isLive = daemonClient.isConnected
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            var updated = s.botConversations[ci]
            if updated.runState == .TAKEOVER_REQUIRED {
                updated.runState = .IDLE
            }
            updated = updateActiveMessages(of: updated) { msgs in
                msgs.map { m in
                    var copy = m
                    if copy.id == bubbleId { copy.takeoverCard?.isResolved = true }
                    return copy
                }
            }
            s.botConversations[ci] = updated
        }
        if isLive {
            struct DismissParams: Encodable, Sendable { let conversationId: String; let bubbleId: String }
            daemonClient.fireRPC(method: "bot.dismissTakeover", params: DismissParams(conversationId: conversationId, bubbleId: bubbleId))
        }
        return true
    }

    @discardableResult
    public func acceptDispatcherTicket(_ conversationId: String, ticketId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let ticket = conv.tickets.first(where: { $0.id == ticketId }),
              ticket.status != .DONE else { return false }
        commit { s in
            if let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                if let ti = s.botConversations[ci].tickets.firstIndex(where: { $0.id == ticketId }) {
                    s.botConversations[ci].tickets[ti].status = .DONE
                }
                let stillWorking = s.botConversations[ci].tickets.contains { $0.status == .RUNNING || $0.status == .WAITING_ACCEPTANCE }
                if !stillWorking { s.botConversations[ci].runState = .IDLE }
            }
        }
        if daemonClient.isConnected {
            struct TicketParams: Encodable, Sendable { let conversationId: String; let ticketId: String }
            daemonClient.fireRPC(method: "bot.acceptTicket", params: TicketParams(conversationId: conversationId, ticketId: ticketId))
        }
        return true
    }

    // MARK: - Queued Prompts

    @discardableResult
    public func moveQueuedPrompt(_ conversationId: String, promptId: String, delta: Int) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let idx = conv.queuedPrompts.firstIndex(where: { $0.id == promptId }),
              !conv.queuedPrompts[idx].isLockedDispatched else { return false }
        let target = min(conv.queuedPrompts.count - 1, max(0, idx + delta))
        guard target != idx, !conv.queuedPrompts[target].isLockedDispatched else { return false }
        commit { s in
            if let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                let item = s.botConversations[ci].queuedPrompts.remove(at: idx)
                s.botConversations[ci].queuedPrompts.insert(item, at: target)
                if !daemonClient.isConnected { s.botConversations[ci].messageSeq += 1 }
            }
        }
        if daemonClient.isConnected {
            struct QueueReorderParams: Encodable, Sendable {
                let conversationId: String
                let queueId: String
                let direction: Int
            }
            daemonClient.fireRPC(method: "bot.queueReorder", params: QueueReorderParams(conversationId: conversationId, queueId: promptId, direction: delta < 0 ? -1 : 1))
        } else {
            syncBotConversationToDaemon(conversationId)
        }
        return true
    }

    @discardableResult
    public func editQueuedPrompt(_ conversationId: String, promptId: String, newText: String) -> Bool {
        let clean = newText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty,
              let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let item = conv.queuedPrompts.first(where: { $0.id == promptId }),
              !item.isLockedDispatched else { return false }
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            if let qi = s.botConversations[ci].queuedPrompts.firstIndex(where: { $0.id == promptId }) {
                s.botConversations[ci].queuedPrompts[qi].text = clean
            }
            if let bid = item.bubbleId {
                if let tpId = item.topicId, let ti = s.botConversations[ci].topics.firstIndex(where: { $0.id == tpId }),
                   let mi = s.botConversations[ci].topics[ti].messages.firstIndex(where: { $0.id == bid }) {
                    s.botConversations[ci].topics[ti].messages[mi].text = clean
                } else if let scId = item.sideChatId, let sci = s.botConversations[ci].sideChats.firstIndex(where: { $0.id == scId }),
                   let mi = s.botConversations[ci].sideChats[sci].messages.firstIndex(where: { $0.id == bid }) {
                    s.botConversations[ci].sideChats[sci].messages[mi].text = clean
                } else if let mi = s.botConversations[ci].messages.firstIndex(where: { $0.id == bid }) {
                    s.botConversations[ci].messages[mi].text = clean
                }
            }
            if !daemonClient.isConnected { s.botConversations[ci].messageSeq += 1 }
        }
        if daemonClient.isConnected {
            struct QueueEditParams: Encodable, Sendable {
                let conversationId: String
                let queueId: String
                let newText: String
            }
            daemonClient.fireRPC(method: "bot.queueEdit", params: QueueEditParams(conversationId: conversationId, queueId: promptId, newText: clean))
        } else {
            syncBotConversationToDaemon(conversationId)
        }
        return true
    }

    @discardableResult
    public func cancelQueuedPrompt(_ conversationId: String, promptId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }),
              let item = conv.queuedPrompts.first(where: { $0.id == promptId }),
              !item.isLockedDispatched else { return false }
        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            s.botConversations[ci].queuedPrompts.removeAll { $0.id == promptId }
            if let bid = item.bubbleId {
                if let tpId = item.topicId, let ti = s.botConversations[ci].topics.firstIndex(where: { $0.id == tpId }) {
                    s.botConversations[ci].topics[ti].messages.removeAll { $0.id == bid }
                } else if let scId = item.sideChatId, let sci = s.botConversations[ci].sideChats.firstIndex(where: { $0.id == scId }) {
                    s.botConversations[ci].sideChats[sci].messages.removeAll { $0.id == bid }
                } else {
                    s.botConversations[ci].messages.removeAll { $0.id == bid }
                }
            }
            if !daemonClient.isConnected { s.botConversations[ci].messageSeq += 1 }
        }
        if daemonClient.isConnected {
            struct QueueCancelParams: Encodable, Sendable {
                let conversationId: String
                let queueId: String
            }
            daemonClient.fireRPC(method: "bot.queueCancel", params: QueueCancelParams(conversationId: conversationId, queueId: promptId))
        } else {
            syncBotConversationToDaemon(conversationId)
        }
        return true
    }

    @discardableResult
    public func dispatchNextQueuedPrompt(_ conversationId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }) else { return false }
        let currentSideId = conv.activeSideChatId
        guard let nextItem = conv.queuedPrompts.first(where: { !$0.isLockedDispatched && $0.sideChatId == currentSideId })
                ?? conv.queuedPrompts.first(where: { !$0.isLockedDispatched }) else { return false }

        if daemonClient.isConnected {
            if conv.runState == .RUNNING || conv.runState == .APPROVAL_PAUSED {
                _ = cancelQueuedPrompt(conversationId, promptId: nextItem.id)
                sendBotConversationMessage(
                    conversationId,
                    text: nextItem.text,
                    asSteer: true,
                    attachments: nextItem.attachments,
                    replyQuote: nextItem.replyQuote
                )
                return true
            }
            struct DispatchParams: Encodable, Sendable { let conversationId: String }
            daemonClient.fireRPC(method: "bot.dispatchQueued", params: DispatchParams(conversationId: conversationId))
            return true
        }

        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let c0 = s.botConversations[ci]
            let trimmed = nextItem.text.trimmingCharacters(in: .whitespacesAndNewlines)
            let attachSummary = nextItem.attachments.map { "\($0.kind.localizedLabel)「\($0.name)」" }.joined(separator: "、")
            let userBubble = BotChatBubble(
                id: nextItem.bubbleId ?? nextUid("bu"),
                isFromUser: true,
                text: trimmed,
                timestamp: "刚刚",
                attachments: nextItem.attachments,
                replyQuote: nextItem.replyQuote
            )
            if daemonClient.isConnected || !inMemory || liveDaemonURL != nil {
                var base = c0
                base.queuedPrompts.removeAll { $0.id == nextItem.id }
                if daemonClient.isConnected {
                    let bot = s.bots.first { $0.id == c0.botId }
                    let botBubbleId = nextUid("ba")
                    let placeholder = BotChatBubble(
                        id: botBubbleId,
                        isFromUser: false,
                        text: "",
                        timestamp: "刚刚",
                        speakerBotId: c0.botId,
                        engineBadge: c0.sessionModelOverride ?? bot?.model ?? "Claude 4.6 Sonnet",
                        deliveryStatus: .REPLYING
                    )
                    base.runState = .RUNNING
                    base.lastTime = "刚刚"
                    base.orderSeq = nextBotOrderSeq()
                    if let scId = nextItem.sideChatId, let sci = base.sideChats.firstIndex(where: { $0.id == scId }) {
                        base.sideChats[sci].messages.removeAll { $0.id == nextItem.bubbleId }
                        base.sideChats[sci].messages.append(contentsOf: [userBubble, placeholder])
                    } else {
                        base.messages.removeAll { $0.id == nextItem.bubbleId }
                        base.messages.append(contentsOf: [userBubble, placeholder])
                    }
                    s.botConversations[ci] = base
                    let queuedAttachments = nextItem.attachments
                    let userBubbleId = userBubble.id
                    let queuedQuote = nextItem.replyQuote
                    Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                        guard let self, self.workspaceConnectionGeneration == workspace else { return }
                        let uploaded = await self.uploadAttachmentsIfNeeded(queuedAttachments)
                        guard self.workspaceConnectionGeneration == workspace else { return }
                        let latestConv = self.applyUploadedAttachments(
                            conversationId: conversationId,
                            bubbleId: userBubbleId,
                            uploaded: uploaded
                        ) ?? base
                        struct BotDrainParams: Encodable, Sendable {
                            let conversationId: String
                            let conversation: WireBotConversation
                            let text: String
                            let userBubbleId: String
                            let botBubbleId: String
                            let attachments: [WireAttachment]
                            let replyQuote: BotReplyQuote?
                        }
                        self.daemonClient.fireRPC(method: "bot.send", params: BotDrainParams(
                            conversationId: conversationId,
                            conversation: WireBotConversation(domain: latestConv),
                            text: trimmed,
                            userBubbleId: userBubbleId,
                            botBubbleId: botBubbleId,
                            attachments: uploaded.map(WireAttachment.fromDomain),
                            replyQuote: queuedQuote
                        ))
                    }
                } else {
                    base.runState = .IDLE
                    base.lastTime = "未连接"
                    let notice = BotChatBubble(
                        id: nextUid("ba_err"),
                        isFromUser: false,
                        text: "**守护进程未连接**：请在右上角或 `设置 -> 宿主机` 连接本机或远端 `milod` 后再下发指令。",
                        timestamp: "刚刚",
                        speakerBotId: c0.botId,
                        engineBadge: "离线",
                        deliveryStatus: .FAILED
                    )
                    s.botConversations[ci] = updateActiveMessages(of: base) { $0.filter { $0.id != nextItem.bubbleId } + [userBubble, notice] }
                }
                return
            }

            let (replies, newTickets) = appendBotReplies(
                in: s,
                conv: c0,
                trimmed: trimmed,
                effectivePrompt: trimmed.isEmpty ? attachSummary : trimmed,
                attachSummary: attachSummary,
                attachments: nextItem.attachments,
                miniProgramTag: nil,
                asSteer: false,
                replyQuote: nextItem.replyQuote
            )
            var updated = c0
            if let newTickets { updated.tickets = newTickets }
            updated.queuedPrompts.removeAll { $0.id == nextItem.id }
            let hasUnlocked = updated.queuedPrompts.contains { !$0.isLockedDispatched }
            if !hasUnlocked {
                let bot = s.bots.first { $0.id == c0.botId }
                updated.runState = bot?.cronLabel != nil ? .SCHEDULED_WATCH : .IDLE
            }
            updated.lastTime = "刚刚"
            updated.orderSeq = nextBotOrderSeq()
            if let scId = nextItem.sideChatId, let sci = updated.sideChats.firstIndex(where: { $0.id == scId }) {
                if c0.activeSideChatId != scId { updated.sideChats[sci].hasUnread = true }
                updated.sideChats[sci].messages.removeAll { $0.id == nextItem.bubbleId }
                updated.sideChats[sci].messages.append(contentsOf: [userBubble] + replies)
            } else {
                updated.messages.removeAll { $0.id == nextItem.bubbleId }
                updated.messages.append(contentsOf: [userBubble] + replies)
            }
            s.botConversations[ci] = updated
            if nextItem.sideChatId == nil && !trimmed.isEmpty {
                s.bots = autoDistillBots(s.bots, botIds: [c0.botId], rawText: trimmed)
            }
        }
        return true
    }

    // MARK: - Multi-Select Forward & Delete

    @discardableResult
    public func forwardBotBubbles(
        sourceConversationId: String,
        bubbleIds: [String],
        targetConversationIds: [String],
        merged: Bool,
        leaveMessage: String = ""
    ) -> Int {
        guard let source = state.botConversations.first(where: { $0.id == sourceConversationId }) else { return 0 }
        let idSet = Set(bubbleIds)
        let picked = activeMessages(of: source).filter { idSet.contains($0.id) && !$0.isContextResetMarker }
        guard !picked.isEmpty else { return 0 }
        let targetIds = Array(Set(targetConversationIds)).filter { tid in state.botConversations.contains { $0.id == tid } }
        guard !targetIds.isEmpty else { return 0 }
        let note = leaveMessage.trimmingCharacters(in: .whitespacesAndNewlines)
        let record: BotForwardRecord? = (merged && picked.count > 1)
            ? BotForwardRecord(
                title: botForwardRecordTitle(source),
                lines: picked.map { "\(botBubbleSenderName(conv: source, bubble: $0))：\(botBubblePlainText($0))" }
            )
            : nil

        commit { s in
            let targetSet = Set(targetIds)
            for i in s.botConversations.indices where targetSet.contains(s.botConversations[i].id) {
                var appended: [BotChatBubble] = if let record {
                    [BotChatBubble(id: nextUid("bu_fw"), isFromUser: true, text: "[聊天记录] \(record.title)", timestamp: "刚刚", forwardRecord: record)]
                } else {
                    picked.map { b in
                        let body = (b.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && b.attachments.isEmpty && b.forwardRecord == nil)
                            ? botBubblePlainText(b)
                            : b.text
                        return BotChatBubble(id: nextUid("bu_fw"), isFromUser: true, text: body, timestamp: "刚刚", attachments: b.attachments, forwardRecord: b.forwardRecord)
                    }
                }
                if !note.isEmpty {
                    appended.append(BotChatBubble(id: nextUid("bu"), isFromUser: true, text: note, timestamp: "刚刚"))
                }
                if s.botConversations[i].kind == .GROUP {
                    s.botConversations[i] = updateActiveMessages(of: s.botConversations[i]) { $0 + appended }
                } else {
                    s.botConversations[i].messages.append(contentsOf: appended)
                }
                s.botConversations[i].lastTime = "刚刚"
                s.botConversations[i].orderSeq = nextBotOrderSeq()
            }
        }
        for tid in targetIds {
            syncBotConversationToDaemon(tid)
        }
        return targetIds.count
    }

    private func reconcileBotConversationRunState(in s: inout AppState, conversationIndex ci: Int) {
        let conv = s.botConversations[ci]
        let allBuckets: [[BotChatBubble]] = if conv.kind == .GROUP {
            [conv.messages] + conv.topics.map(\.messages)
        } else {
            [conv.messages] + conv.sideChats.map(\.messages)
        }
        let allBubbles = allBuckets.flatMap { $0 }
        let hasPendingApproval = allBubbles.contains { $0.approvalCard?.decision == .PENDING }
        let hasPendingTakeover = allBubbles.contains { $0.takeoverCard != nil && !($0.takeoverCard?.isResolved ?? true) }
        let hasPendingQuestion = allBubbles.contains { $0.questionCard != nil && $0.questionCard?.selectedOption == nil }
        let hasUnlockedQueue = conv.queuedPrompts.contains { !$0.isLockedDispatched }
        let bot = s.bots.first { $0.id == conv.botId }
        let baseState: BotRunState = (bot?.cronLabel != nil) ? .SCHEDULED_WATCH : .IDLE

        let nextState: BotRunState = if hasPendingApproval {
            .APPROVAL_PAUSED
        } else if hasPendingTakeover {
            .TAKEOVER_REQUIRED
        } else if hasPendingQuestion {
            .QUESTION_PENDING
        } else if hasUnlockedQueue && conv.runState == .RUNNING {
            .RUNNING
        } else if conv.runState == .RUNNING {
            baseState
        } else if conv.runState == .APPROVAL_PAUSED || conv.runState == .TAKEOVER_REQUIRED || conv.runState == .QUESTION_PENDING {
            baseState
        } else {
            conv.runState
        }

        s.botConversations[ci].runState = nextState
        if conv.kind != .GROUP, let bi = s.bots.firstIndex(where: { $0.id == conv.botId }) {
            let relatedStates = s.botConversations.filter { $0.kind != .GROUP && $0.botId == conv.botId }.map(\.runState)
            let botState: BotRunState = if relatedStates.contains(.APPROVAL_PAUSED) {
                .APPROVAL_PAUSED
            } else if relatedStates.contains(.TAKEOVER_REQUIRED) {
                .TAKEOVER_REQUIRED
            } else if relatedStates.contains(.QUESTION_PENDING) {
                .QUESTION_PENDING
            } else if relatedStates.contains(.RUNNING) {
                .RUNNING
            } else {
                s.bots[bi].cronLabel != nil ? .SCHEDULED_WATCH : .IDLE
            }
            s.bots[bi].runState = botState
            let hName = s.connectedDevices.first { $0.id == s.bots[bi].hostId }?.name ?? "宿主机"
            if botState == .IDLE || botState == .SCHEDULED_WATCH {
                s.bots[bi].statusText = "\(hName) · \(botState == .SCHEDULED_WATCH ? "值守中" : "在线")"
            }
        }
    }

    @discardableResult
    public func deleteBotBubbles(_ conversationId: String, bubbleIds: [String]) -> Int {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }) else { return 0 }
        let idSet = Set(bubbleIds)
        let before = activeMessages(of: conv).count
        let after = activeMessages(of: conv).filter { !idSet.contains($0.id) }.count
        let removed = before - after
        guard removed > 0 else { return 0 }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) {
                s.botConversations[i].queuedPrompts.removeAll { $0.bubbleId != nil && idSet.contains($0.bubbleId!) }
                s.botConversations[i] = updateActiveMessages(of: s.botConversations[i]) { $0.filter { !idSet.contains($0.id) } }
                if !daemonClient.isConnected { s.botConversations[i].messageSeq += 1 }
                reconcileBotConversationRunState(in: &s, conversationIndex: i)
            }
        }
        syncBotConversationToDaemon(conversationId)
        if conv.kind != .GROUP {
            syncBotToDaemon(conv.botId)
        }
        return removed
    }

    // MARK: - Bot Profile & Memory

    @discardableResult
    public func renameBot(_ botId: String, newName: String) -> Bool {
        let clean = newName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, let old = botById(botId) else { return false }
        var updatedConvIds: [String] = []
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].name = clean
                s.bots[i].avatarGlyph = String(clean.prefix(1))
            }
            for i in s.botConversations.indices where s.botConversations[i].kind != .GROUP && s.botConversations[i].botId == botId && !s.botConversations[i].hasCustomTitle {
                let oldTitle = s.botConversations[i].title
                if oldTitle == old.name || oldTitle.isEmpty {
                    s.botConversations[i].title = clean
                    updatedConvIds.append(s.botConversations[i].id)
                } else if oldTitle.hasPrefix(old.name + " · ") {
                    s.botConversations[i].title = clean + String(oldTitle.dropFirst(old.name.count))
                    updatedConvIds.append(s.botConversations[i].id)
                }
            }
        }
        syncBotToDaemon(botId)
        for cid in updatedConvIds { syncBotConversationToDaemon(cid) }
        return true
    }

    @discardableResult
    public func updateBotRoleTag(_ botId: String, roleTag: String) -> Bool {
        let clean = roleTag.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, state.bots.contains(where: { $0.id == botId }) else { return false }
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].roleTag = clean
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func addBotMemory(_ botId: String, bullet: String) -> Bool {
        let clean = bullet.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, let old = botById(botId) else { return false }
        let updatedMd = mergeBulletIntoMemoryMd(old.memoryMarkdown, bulletText: clean)
            ?? (old.memoryMarkdown + "\n- \(clean)")
        let parsed = extractMemoryBullets(updatedMd)
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].memoryMarkdown = updatedMd
                s.bots[i].memories = parsed
                s.bots[i].memoryUpdatedAt = "刚刚手动添加"
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func removeBotMemory(_ botId: String, bullet: String) -> Bool {
        let clean = bullet.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty, let old = botById(botId) else { return false }
        let filteredLines = old.memoryMarkdown.components(separatedBy: "\n").filter { line in
            let t = line.trimmingCharacters(in: .whitespacesAndNewlines)
            return t != "- \(clean)" && t != "* \(clean)"
        }
        let updatedMd = filteredLines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        let parsed = extractMemoryBullets(updatedMd)
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].memoryMarkdown = updatedMd
                s.bots[i].memories = parsed
                s.bots[i].memoryUpdatedAt = "刚刚手动移除"
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func updateBotAvatar(_ botId: String, avatarStyle: BotAvatarStyle, avatarColor: String) -> Bool {
        guard state.bots.contains(where: { $0.id == botId }) else { return false }
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].avatarStyle = avatarStyle
                s.bots[i].avatarColor = avatarColor
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func updateBotSoulPrompt(_ botId: String, soulPrompt: String) -> Bool {
        guard state.bots.contains(where: { $0.id == botId }) else { return false }
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].soulPrompt = soulPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func updateBotMemoryMarkdown(_ botId: String, markdown: String) -> Bool {
        guard state.bots.contains(where: { $0.id == botId }) else { return false }
        let clean = markdown.replacingOccurrences(of: "\r\n", with: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        let parsed = extractMemoryBullets(clean)
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].memoryMarkdown = clean
                s.bots[i].memories = parsed
                s.bots[i].memoryUpdatedAt = "刚刚手动保存"
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func setBotAutoUpdateMemory(_ botId: String, enabled: Bool) -> Bool {
        guard let old = botById(botId), old.autoUpdateMemory != enabled else { return false }
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].autoUpdateMemory = enabled
                s.bots[i].memoryUpdatedAt = enabled ? "对话自动同步" : "仅手动维护"
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func setBotReplyRhythm(_ botId: String, rhythm: BotReplyRhythm) -> Bool {
        guard let old = botById(botId), old.replyRhythm != rhythm else { return false }
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].replyRhythm = rhythm
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func toggleBotBubbleReaction(_ conversationId: String, bubbleId: String, emoji: String) -> Bool {
        let cleanEmoji = emoji.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanEmoji.isEmpty else { return false }
        var targetTopicId: String?
        var targetSideId: String?
        var found = false
        var added = false
        var reactedBotId: String?
        var reactedExcerpt: String = ""
        var inSideChat = false

        commit { s in
            guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            let conv = s.botConversations[ci]
            targetTopicId = conv.kind == .GROUP ? conv.activeTopicId : nil
            targetSideId = conv.kind != .GROUP ? conv.activeSideChatId : nil
            inSideChat = targetSideId != nil
            s.botConversations[ci] = updateActiveMessages(of: conv) { msgs in
                msgs.map { b in
                    guard b.id == bubbleId else { return b }
                    found = true
                    var copy = b
                    if let idx = copy.reactions.firstIndex(where: { $0.isFromUser && $0.emoji == cleanEmoji }) {
                        copy.reactions.remove(at: idx)
                        added = false
                    } else {
                        copy.reactions.append(BotBubbleReaction(emoji: cleanEmoji, actorId: "user", isFromUser: true))
                        added = true
                    }
                    if !copy.isFromUser {
                        reactedBotId = copy.speakerBotId ?? conv.botId
                        reactedExcerpt = String(copy.text.replacingOccurrences(of: "\n", with: " ").prefix(64))
                    }
                    return copy
                }
            }
            if found && added && !inSideChat && !daemonClient.isConnected,
               let botId = reactedBotId, !reactedExcerpt.isEmpty,
               let bi = s.bots.firstIndex(where: { $0.id == botId }),
               s.bots[bi].autoUpdateMemory {
                let cue: String? = switch cleanEmoji {
                case "👍", "❤️", "🔥", "🎉", "✅":
                    "用户对这类回复给出了正向反馈（\(cleanEmoji)）：\(reactedExcerpt)"
                case "🤔", "👎", "😕":
                    "用户对这类回复表达了疑问/待改进（\(cleanEmoji)）：\(reactedExcerpt)"
                default:
                    nil
                }
                if let cue, !s.bots[bi].memories.contains(cue) {
                    s.bots[bi].memories.insert(cue, at: 0)
                    if s.bots[bi].memories.count > 24 { s.bots[bi].memories = Array(s.bots[bi].memories.prefix(24)) }
                    if !s.bots[bi].memoryMarkdown.contains(cue) {
                        s.bots[bi].memoryMarkdown = s.bots[bi].memoryMarkdown.trimmingCharacters(in: .newlines) + "\n- \(cue)\n"
                    }
                    s.bots[bi].memoryUpdatedAt = "刚刚"
                }
            }
        }
        guard found else { return false }
        if daemonClient.isConnected {
            struct BotReactParams: Encodable, Sendable {
                let conversationId: String
                let bubbleId: String
                let emoji: String
                let topicId: String?
                let sideChatId: String?
            }
            daemonClient.fireRPC(method: "bot.react", params: BotReactParams(
                conversationId: conversationId,
                bubbleId: bubbleId,
                emoji: cleanEmoji,
                topicId: targetTopicId,
                sideChatId: targetSideId
            ))
        }
        return true
    }

    @discardableResult
    public func distillSideChatBubbleToMemory(_ botId: String, rawText: String) -> Bool {
        guard let old = botById(botId) else { return false }
        let stripped = rawText
            .replacingOccurrences(of: steerPrefix, with: "")
            .replacingOccurrences(of: legacySteerPrefix, with: "")
            .replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: "`", with: "")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard stripped.count >= 2 else { return false }
        let insight = stripped.count > 80 ? String(stripped.prefix(80)) + "…" : stripped
        guard let updatedMd = mergeBulletIntoMemoryMd(old.memoryMarkdown, bulletText: insight) else { return false }
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].memoryMarkdown = updatedMd
                s.bots[i].memories = extractMemoryBullets(updatedMd)
                s.bots[i].memoryUpdatedAt = "刚刚从旁聊提炼"
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func toggleBotStarred(_ botId: String) -> Bool {
        guard let i = state.bots.firstIndex(where: { $0.id == botId }) else { return false }
        let next = !state.bots[i].isStarred
        commit { $0.bots[i].isStarred = next }
        syncBotToDaemon(botId)
        return next
    }

    @discardableResult
    public func updateBotWorkspacePath(_ botId: String, workspacePath: String) -> Bool {
        guard state.bots.contains(where: { $0.id == botId }) else { return false }
        let trimmed = workspacePath.trimmingCharacters(in: .whitespacesAndNewlines)
        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].workspacePath = trimmed.isEmpty ? "~/Workspace/new-app-ai" : trimmed
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    @discardableResult
    public func updateBotProfileConfig(
        _ botId: String,
        hostId: String? = nil,
        model: String? = nil,
        effort: ReasoningEffort? = nil,
        permission: ModelPermission? = nil,
        cronLabel: String?? = nil,
        providerName: String? = nil,
        fastMode: Bool? = nil
    ) -> Bool {
        guard let old = botById(botId) else { return false }
        let nextHost = hostId ?? old.hostId
        let nextModel = model ?? old.model
        let matched = modelOptionFor(providerName: providerName ?? old.providerName, modelName: nextModel)
        let nextProv = matched?.provider ?? providerName ?? old.providerName
        let nextEffort = coerceEffortForModel(providerName: nextProv, modelName: nextModel, requested: effort ?? old.effort)
        let nextFast = (fastMode ?? old.fastMode) && (matched?.supportsFastMode ?? false)
        let nextCron: String? = if let cronLabel {
            (cronLabel?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true) ? nil : cronLabel?.trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            old.cronLabel
        }
        let nextRunState: BotRunState = (old.runState == .IDLE || old.runState == .SCHEDULED_WATCH)
            ? (nextCron != nil ? .SCHEDULED_WATCH : .IDLE)
            : old.runState
        let hostName = hostById(nextHost)?.name ?? "宿主机"
        var updatedConvIds: [String] = []

        commit { s in
            if let i = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[i].hostId = nextHost
                s.bots[i].model = nextModel
                s.bots[i].providerName = nextProv
                s.bots[i].effort = nextEffort
                s.bots[i].permission = permission ?? old.permission
                s.bots[i].fastMode = nextFast
                s.bots[i].cronLabel = nextCron
                s.bots[i].runState = nextRunState
                s.bots[i].statusText = "\(hostName) · \(nextRunState == .SCHEDULED_WATCH ? "值守中" : "空闲")"
            }
            if cronLabel != nil {
                for ci in s.botConversations.indices where s.botConversations[ci].kind != .GROUP && s.botConversations[ci].botId == botId && (s.botConversations[ci].runState == .IDLE || s.botConversations[ci].runState == .SCHEDULED_WATCH) {
                    s.botConversations[ci].runState = nextRunState
                    updatedConvIds.append(s.botConversations[ci].id)
                }
            }
        }
        syncBotToDaemon(botId)
        for cid in updatedConvIds { syncBotConversationToDaemon(cid) }
        return true
    }

    @discardableResult
    public func updateBotProactiveConfig(
        _ botId: String,
        mode: BotProactiveMode? = nil,
        dailyLimit: Int? = nil,
        scoutProvider: String? = nil,
        scoutModel: String? = nil,
        scoutEffort: ReasoningEffort? = nil,
        scoutPermission: ModelPermission? = nil,
        scoutFastMode: Bool? = nil,
        quietHours: String? = nil,
        focus: String? = nil
    ) -> Bool {
        guard botById(botId) != nil else { return false }
        commit { s in
            guard let i = s.bots.firstIndex(where: { $0.id == botId }) else { return }
            if let mode { s.bots[i].proactiveMode = mode }
            if let dailyLimit { s.bots[i].proactiveDailyLimit = min(12, max(1, dailyLimit)) }
            if let scoutModel {
                let cleanMod = scoutModel.trimmingCharacters(in: .whitespacesAndNewlines)
                s.bots[i].proactiveScoutModel = cleanMod
                if cleanMod.isEmpty {
                    s.bots[i].proactiveScoutProvider = ""
                } else if let scoutProvider {
                    s.bots[i].proactiveScoutProvider = scoutProvider.trimmingCharacters(in: .whitespacesAndNewlines)
                }
            } else if let scoutProvider {
                s.bots[i].proactiveScoutProvider = scoutProvider.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if let scoutEffort { s.bots[i].proactiveScoutEffort = scoutEffort }
            if let scoutPermission { s.bots[i].proactiveScoutPermission = scoutPermission }
            if let scoutFastMode { s.bots[i].proactiveScoutFastMode = scoutFastMode }
            if let quietHours {
                let cleanQuiet = quietHours.trimmingCharacters(in: .whitespacesAndNewlines)
                s.bots[i].proactiveQuietHours = cleanQuiet.isEmpty ? "22:30-08:30" : cleanQuiet
            }
            if let focus {
                s.bots[i].proactiveFocus = focus.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            if s.bots[i].proactiveMode != .OFF {
                let oldSt = s.bots[i].proactiveLastStatus.trimmingCharacters(in: .whitespacesAndNewlines)
                if oldSt.hasPrefix("跳过：") || oldSt.hasPrefix("静默：") || oldSt.contains("休眠") || oldSt.hasPrefix("侦察阶段失败") || oldSt.hasPrefix("成稿失败") {
                    s.bots[i].proactiveLastStatus = "已就绪 · 等待下次检查"
                }
            }
        }
        syncBotToDaemon(botId)
        return true
    }

    public func triggerBotProactivePulse(_ botId: String) {
        struct TriggerParams: Encodable {
            let botId: String
            let force: Bool
        }
        daemonClient.fireRPC(method: "bot.proactive.trigger", params: TriggerParams(botId: botId, force: true))
        showToast(L("正在生成试发消息，稍后推送到对话", "Generating preview message…"))
    }

    @discardableResult
    public func clearBotConversationMessages(_ conversationId: String) -> Bool {
        guard let conv = state.botConversations.first(where: { $0.id == conversationId }) else { return false }
        commit { s in
            guard let i = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
            var c = updateActiveMessages(of: s.botConversations[i]) { _ in [] }
            if c.kind == .GROUP {
                c.queuedPrompts = []
                if let tid = c.activeTopicId, let ti = c.topics.firstIndex(where: { $0.id == tid }) {
                    c.topics[ti].hasUnread = false
                }
            } else if let sid = c.activeSideChatId {
                c.queuedPrompts.removeAll { $0.sideChatId == sid }
                if let si = c.sideChats.firstIndex(where: { $0.id == sid }) {
                    c.sideChats[si].hasUnread = false
                }
            } else {
                c.queuedPrompts.removeAll { $0.sideChatId == nil }
            }
            c.unreadCount = 0
            c.lastTime = "刚刚"
            s.botConversations[i] = c
            reconcileBotConversationRunState(in: &s, conversationIndex: i)
        }
        if let latest = state.botConversations.first(where: { $0.id == conversationId }) {
            recordBotConvReadWatermark(latest, clearAllScopes: true, pendingMarkRead: true)
        }
        syncBotConversationToDaemon(conversationId)
        sendBotConvMarkRead(conversationId, clearAllScopes: true)
        if conv.kind != .GROUP { syncBotToDaemon(conv.botId) }
        return true
    }

    @discardableResult
    public func clearBotChatHistory(_ botId: String) -> Bool {
        guard let bot = botById(botId) else { return false }
        let fallback: BotRunState = bot.cronLabel != nil ? .SCHEDULED_WATCH : .IDLE
        var clearedConvIds: [String] = []
        commit { s in
            if let bi = s.bots.firstIndex(where: { $0.id == botId }) {
                s.bots[bi].runState = fallback
                let hName = s.connectedDevices.first { $0.id == s.bots[bi].hostId }?.name ?? "宿主机"
                s.bots[bi].statusText = "\(hName) · 在线"
            }
            for i in s.botConversations.indices where s.botConversations[i].kind != .GROUP && s.botConversations[i].botId == botId {
                s.botConversations[i].messages = []
                for si in s.botConversations[i].sideChats.indices {
                    s.botConversations[i].sideChats[si].messages = []
                    s.botConversations[i].sideChats[si].hasUnread = false
                }
                s.botConversations[i].queuedPrompts = []
                s.botConversations[i].runState = fallback
                s.botConversations[i].unreadCount = 0
                s.botConversations[i].lastTime = "刚刚"
                clearedConvIds.append(s.botConversations[i].id)
            }
        }
        syncBotToDaemon(botId)
        for cid in clearedConvIds {
            if let latest = state.botConversations.first(where: { $0.id == cid }) {
                recordBotConvReadWatermark(latest, clearAllScopes: true, pendingMarkRead: true)
            }
            syncBotConversationToDaemon(cid)
            sendBotConvMarkRead(cid, clearAllScopes: true)
        }
        return true
    }

    @discardableResult
    public func clearGroupChatHistory(_ conversationId: String) -> Bool {
        guard state.botConversations.contains(where: { $0.id == conversationId && $0.kind == .GROUP }) else { return false }
        commit { s in
            if let i = s.botConversations.firstIndex(where: { $0.id == conversationId && $0.kind == .GROUP }) {
                s.botConversations[i].messages = []
                for ti in s.botConversations[i].topics.indices {
                    s.botConversations[i].topics[ti].messages = []
                    s.botConversations[i].topics[ti].hasUnread = false
                }
                s.botConversations[i].queuedPrompts = []
                s.botConversations[i].runState = .IDLE
                s.botConversations[i].unreadCount = 0
                s.botConversations[i].lastTime = "刚刚"
            }
        }
        if let latest = state.botConversations.first(where: { $0.id == conversationId }) {
            recordBotConvReadWatermark(latest, clearAllScopes: true, pendingMarkRead: true)
        }
        syncBotConversationToDaemon(conversationId)
        sendBotConvMarkRead(conversationId, clearAllScopes: true)
        return true
    }

    @discardableResult
    public func deleteBot(_ botId: String) -> Bool {
        guard canDeleteBot(botId) else { return false }
        botNavStack.removeAll { entry in
            if case .botProfile(let bid) = entry { return bid == botId }
            return false
        }
        var deletedConvIds: [String] = []
        var updatedGroupIds: [String] = []
        var updatedPeerBotIds: [String] = []
        commit { s in
            s.bots.removeAll { $0.id == botId }
            for bi in s.bots.indices {
                if s.bots[bi].authorizedPeerIds.contains(botId) {
                    s.bots[bi].authorizedPeerIds.removeAll { $0 == botId }
                    updatedPeerBotIds.append(s.bots[bi].id)
                }
            }
            s.botConversations = s.botConversations.compactMap { c in
                if c.kind != .GROUP && c.botId == botId {
                    deletedConvIds.append(c.id)
                    return nil
                }
                if c.kind == .GROUP && c.memberBotIds.contains(botId) {
                    var copy = c
                    copy.memberBotIds.removeAll { $0 == botId }
                    if copy.memberBotIds.isEmpty {
                        deletedConvIds.append(c.id)
                        return nil
                    }
                    if copy.botId == botId { copy.botId = copy.memberBotIds[0] }
                    updatedGroupIds.append(copy.id)
                    return copy
                }
                return c
            }
            if s.viewingBotProfileId == botId {
                s.botViewMode = .CHAT
                s.viewingBotProfileId = nil
            }
            if let vgid = s.viewingGroupProfileConvId,
               !s.botConversations.contains(where: { $0.id == vgid }) {
                s.botViewMode = .CHAT
                s.viewingGroupProfileConvId = nil
            }
            if !s.botConversations.contains(where: { $0.id == s.activeBotConversationId }) {
                s.activeBotConversationId = s.botConversations.first?.id
            }
        }
        if daemonClient.isConnected {
            struct DelBotParams: Encodable, Sendable { let botId: String }
            struct DelConvParams: Encodable, Sendable { let conversationId: String }
            daemonClient.fireRPC(method: "bot.delete", params: DelBotParams(botId: botId))
            for cid in deletedConvIds {
                daemonClient.fireRPC(method: "botConv.delete", params: DelConvParams(conversationId: cid))
            }
            for gid in updatedGroupIds { syncBotConversationToDaemon(gid) }
            for pid in updatedPeerBotIds { syncBotToDaemon(pid) }
        }
        botNavStack.removeAll { entry in
            if case .groupProfile(let gid) = entry {
                return !state.botConversations.contains(where: { $0.id == gid })
            }
            return false
        }
        return true
    }

    @discardableResult
    public func deleteBotConversation(_ conversationId: String) -> Bool {
        guard state.botConversations.contains(where: { $0.id == conversationId }) else { return false }
        botNavStack.removeAll { entry in
            if case .groupProfile(let gid) = entry { return gid == conversationId }
            return false
        }
        commit { s in
            s.botConversations.removeAll { $0.id == conversationId }
            if s.viewingGroupProfileConvId == conversationId {
                s.botViewMode = .CHAT
                s.viewingGroupProfileConvId = nil
            }
            if s.activeBotConversationId == conversationId {
                s.activeBotConversationId = s.botConversations.first?.id
            }
        }
        clearBotConvReadWatermark(conversationId)
        if daemonClient.isConnected {
            struct DelConvParams: Encodable, Sendable { let conversationId: String }
            daemonClient.fireRPC(method: "botConv.delete", params: DelConvParams(conversationId: conversationId))
        }
        return true
    }

    // MARK: - Panel, Dock, Mini-Programs, Plugins

    @discardableResult
    public func pinTileToDock(_ tile: PinnableTile, insertIndex: Int? = nil) -> Bool {
        let dockKind: DockItemKind = tile.kind == .PROJECT ? .PINNED_PROJECT : .PINNED_FEATURE
        let dockId = "dock_\(tile.targetId)"
        let exists = state.dockItems.contains { $0.id == dockId }
        if !exists && state.dockItems.count >= SeedData.maxDockItems {
            return false
        }
        let newItem = DockBarItem(
            id: dockId,
            title: tile.title,
            icon: tile.icon,
            kind: dockKind,
            accentColor: tile.accentColor,
            targetId: tile.targetId
        )
        commit { s in
            var filtered = s.dockItems.filter { $0.id != dockId }
            let targetIdx = min(filtered.count, max(0, insertIndex ?? filtered.count))
            filtered.insert(newItem, at: targetIdx)
            s.dockItems = filtered
        }
        return true
    }

    public func panelSectionDockId(_ section: PanelSection) -> String {
        "dock_panel_\(section.rawValue)"
    }

    public func isPanelSectionPinned(_ section: PanelSection) -> Bool {
        state.dockItems.contains { $0.kind == .PINNED_PANEL_SECTION && $0.targetId == section.rawValue }
    }

    @discardableResult
    public func pinPanelSectionToDock(_ section: PanelSection, insertIndex: Int? = nil) -> Bool {
        let dockId = panelSectionDockId(section)
        let exists = state.dockItems.contains { $0.id == dockId }
        if !exists && state.dockItems.count >= SeedData.maxDockItems {
            return false
        }
        let newItem = DockBarItem(
            id: dockId,
            title: section.sidebarTitle,
            icon: section.appIconName,
            kind: .PINNED_PANEL_SECTION,
            accentColor: section.accentHex,
            targetId: section.rawValue
        )
        commit { s in
            var filtered = s.dockItems.filter { $0.id != dockId }
            let targetIdx = min(filtered.count, max(0, insertIndex ?? filtered.count))
            filtered.insert(newItem, at: targetIdx)
            s.dockItems = filtered
        }
        return true
    }

    @discardableResult
    public func unpinPanelSection(_ section: PanelSection) -> Bool {
        unpinDockItem(panelSectionDockId(section))
    }

    @discardableResult
    public func handleRailDropPayload(_ payload: String) -> String? {
        if payload.hasPrefix("panel:") {
            let raw = String(payload.dropFirst(6))
            let sec = PanelSection(rawSection: raw)
            if isPanelSectionPinned(sec) {
                return "「\(sec.sidebarTitle)」已在左侧导航栏"
            }
            if pinPanelSectionToDock(sec) {
                return "已固定「\(sec.sidebarTitle)」到左侧导航栏"
            }
            return "导航栏已满 \(SeedData.maxDockItems) 项，请先右键取消固定一项"
        }
        if payload.hasPrefix("tile:") {
            let tileId = String(payload.dropFirst(5))
            if let tile = state.pinnableTiles.first(where: { $0.id == tileId }) {
                if isTilePinned(tile) {
                    return "「\(tile.title)」已在左侧导航栏"
                }
                if pinTileToDock(tile) {
                    return "已固定「\(tile.title)」到左侧导航栏"
                }
                return "导航栏已满 \(SeedData.maxDockItems) 项，请先右键取消固定一项"
            }
        }
        if payload.hasPrefix("project:") {
            let projId = String(payload.dropFirst(8))
            if let tile = state.pinnableTiles.first(where: { $0.kind == .PROJECT && $0.targetId == projId }) {
                if isTilePinned(tile) {
                    return "「\(tile.title)」已在左侧导航栏"
                }
                if pinTileToDock(tile) {
                    return "已固定项目「\(tile.title)」到左侧导航栏"
                }
                return "导航栏已满 \(SeedData.maxDockItems) 项，请先右键取消固定一项"
            }
        }
        return nil
    }

    @discardableResult
    public func unpinDockItem(_ dockId: String) -> Bool {
        guard let item = state.dockItems.first(where: { $0.id == dockId }),
              item.kind != .CORE_CHAT && item.kind != .CORE_BOT && item.kind != .CORE_PANEL else { return false }
        commit { s in
            s.dockItems.removeAll { $0.id == dockId }
            if s.activeDockId == dockId { s.activeDockId = SeedData.corePanelId }
        }
        return true
    }

    public func setMiniProgramScheme(_ scheme: MiniProgramScheme) { commit { $0.miniProgramScheme = scheme } }
    public func openMiniProgram(_ item: MiniProgramItem) {
        commit { s in
            dismissCompetingSheets(in: &s)
            s.activeMiniProgram = item
        }
    }
    public func closeMiniProgram() {
        commit { $0.activeMiniProgram = nil }
        markActiveVisibleTargetsReadIfNeeded()
    }

    public func togglePlugin(_ pluginId: String) {
        var nextState = false
        commit { s in
            if let i = s.plugins.firstIndex(where: { $0.id == pluginId }) {
                s.plugins[i].isEnabled.toggle()
                nextState = s.plugins[i].isEnabled
            }
        }
        if daemonClient.isConnected {
            struct ToggleParams: Encodable, Sendable { let pluginId: String; let enabled: Bool }
            daemonClient.fireRPC(method: "plugins.toggle", params: ToggleParams(pluginId: pluginId, enabled: nextState))
        }
    }

    private func syncExecutionSettingsToDaemon() {
        guard daemonClient.isConnected else { return }
        let wire = WireExecutionSettings(
            defaultWorkspaceIsolation: state.defaultWorkspaceIsolation.rawValue,
            defaultProjectsRootPath: state.defaultProjectsRootPath,
            worktreeLocationMode: state.worktreeLocationMode.rawValue,
            defaultBranchPrefix: state.defaultBranchPrefix,
            autoInitGitOnCreate: state.autoInitGitOnCreate,
            autoPullBeforeWorktree: state.autoPullBeforeWorktree,
            midTurnSendMode: state.midTurnSendMode.rawValue,
            defaultProviderName: state.hasUserExplicitDefaultModel ? state.defaultProviderName : nil,
            defaultModelName: state.hasUserExplicitDefaultModel ? state.defaultModelName : nil,
            defaultReasoningEffort: state.hasUserExplicitDefaultModel ? state.defaultReasoningEffort.rawValue : nil,
            defaultModelPermission: state.hasUserExplicitDefaultPermission ? state.defaultModelPermission.rawValue : nil,
            defaultFastMode: state.hasUserExplicitDefaultModel ? state.defaultFastMode : nil,
            appLanguage: effectiveLanguage.rawValue
        )
        daemonClient.fireRPC(method: "settings.update", params: wire)
    }

    // MARK: - Hosts, Subscriptions & Settings

    @discardableResult
    public func selectHostDevice(_ deviceId: String) -> Bool {
        guard let targetDev = state.connectedDevices.first(where: { $0.id == deviceId }) else { return false }
        commit { s in
            for i in s.connectedDevices.indices {
                s.connectedDevices[i].isCurrent = (s.connectedDevices[i].id == deviceId)
            }
        }
        let isRemoteTarget = hostEndpoints[deviceId] != nil
            && deviceId != localHostId
            && deviceId != "dev_macbook_host"
            && deviceId != "local_host"
            && !targetDev.statusLabel.contains("本机")
        if !inMemory || liveDaemonURL != nil {
            if isRemoteTarget,
               let endpoint = hostEndpoints[deviceId],
               let url = Self.normalizeWSURL(from: endpoint) {
                connectWorkspace(at: url, remoteHostId: deviceId)
            } else {
                let localURL = liveDaemonURL ?? MiloDaemonSupervisor.shared.baseWSURL()
                connectWorkspace(at: localURL, remoteHostId: nil)
            }
        } else {
            selectedRemoteHostId = isRemoteTarget ? deviceId : nil
            pendingBotMarkReads.removeAll()
        }
        return true
    }

    private func connectWorkspace(at url: URL, remoteHostId: String?) {
        workspaceConnectionGeneration += 1
        disconnectNoticeTask?.cancel()
        disconnectNoticeTask = nil
        hasNotifiedConnectionFailure = false
        suppressDisconnectToastUntilConnected = false
        daemonClient.stop()
        configureWorkspaceCallbacks()
        isDaemonConnected = false
        selectedRemoteHostId = remoteHostId
        pendingBotMarkReads.removeAll()
        pendingInChatSearchQuery = nil
        pendingInChatSearchSessionId = nil
        explicitlyViewingArchivedSessionId = nil
        livePairingOfferURI = ""
        liveOfferExpiresAtUnix = 0
        applyHostInfo(.emptyFallback)
        attachmentUploadCache.removeAll()
        daemonClient.setAuthToken(remoteHostId.flatMap { hostTokens[$0] })
        daemonClient.setExpectedHostPubKey(remoteHostId.flatMap { hostPubKeys[$0] })
        activeConnectedURLString = url.absoluteString
        daemonClient.start(wsURL: url)
    }

    @discardableResult
    public func addHostDevice(
        name: String,
        endpoint: String,
        osKind: HostOsKind? = nil,
        authToken: String? = nil,
        hostPubKey: String? = nil,
        autoConnect: Bool = true,
        serverId: String? = nil
    ) -> ConnectedDevice {
        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedName = cleanName.isEmpty ? "Host-\(state.connectedDevices.count + 1)" : cleanName
        let lower = resolvedName.lowercased()
        let isMacName = lower.contains("macbook") || lower.contains("imac") || lower.contains("macos")
            || lower.contains("apple") || lower.range(of: #"\bmac\b"#, options: .regularExpression) != nil
        let resolvedOs: HostOsKind = osKind ?? (
            lower.contains("win") ? .WINDOWS
            : (lower.contains("linux") || lower.contains("ubuntu") || lower.contains("debian")) ? .LINUX
            : isMacName ? .MACOS
            : .LINUX
        )
        let platformLabel = resolvedOs == .MACOS ? "macOS" : resolvedOs == .WINDOWS ? "Windows" : "Linux"
        let cleanEndpoint = endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasLatency = cleanEndpoint.range(of: #"^\d+\s*ms$"#, options: [.regularExpression, .caseInsensitive]) != nil
        let statusLabel = hasLatency ? cleanEndpoint.replacingOccurrences(of: " ", with: "").lowercased() : ""
        let normalizedURL = Self.normalizeWSURL(from: cleanEndpoint)
        let device = ConnectedDevice(
            id: serverId ?? nextUid("host"),
            name: resolvedName,
            platform: platformLabel,
            statusLabel: statusLabel,
            isCurrent: true,
            osKind: resolvedOs
        )
        if let normalizedURL {
            hostEndpoints[device.id] = normalizedURL.absoluteString
        }
        if let authToken, !authToken.isEmpty {
            hostTokens[device.id] = authToken
        }
        if let hostPubKey, !hostPubKey.isEmpty {
            hostPubKeys[device.id] = hostPubKey
        }
        saveHostCredentials()
        commit { s in
            s.connectedDevices.removeAll { $0.id == device.id }
            for i in s.connectedDevices.indices { s.connectedDevices[i].isCurrent = false }
            s.connectedDevices.insert(device, at: 0)
        }
        if autoConnect, let normalizedURL, !hasLatency {
            if !inMemory || liveDaemonURL != nil {
                connectWorkspace(at: normalizedURL, remoteHostId: device.id)
            } else {
                selectedRemoteHostId = device.id
                pendingBotMarkReads.removeAll()
            }
        }
        return device
    }

    @discardableResult
    public func signOutOtherDevices() -> Int {
        let removedIds = Set(state.connectedDevices.filter { !$0.isCurrent && $0.id != localHostId }.map(\.id))
        if !removedIds.isEmpty {
            for id in removedIds {
                hostEndpoints.removeValue(forKey: id)
                hostTokens.removeValue(forKey: id)
                hostPubKeys.removeValue(forKey: id)
            }
            saveHostCredentials()
            commit { $0.connectedDevices.removeAll { removedIds.contains($0.id) } }
        }
        return removedIds.count
    }

    @discardableResult
    public func toggleProviderSubscription(_ provider: String) -> Bool {
        guard let i = state.providerSubscriptions.firstIndex(where: { $0.provider == provider }) else { return false }
        if !state.providerSubscriptions[i].isEnabled && !state.providerSubscriptions[i].authenticated {
            return false
        }
        if state.providerSubscriptions[i].isEnabled && state.providerSubscriptions.filter(\.isEnabled).count <= 1 {
            return true
        }
        let next = !state.providerSubscriptions[i].isEnabled
        commit { $0.providerSubscriptions[i].isEnabled = next }
        if daemonClient.isConnected {
            struct Params: Encodable, Sendable { let provider: String; let enabled: Bool }
            daemonClient.fireRPC(method: "subscriptions.toggle", params: Params(provider: provider, enabled: next))
        }
        return next
    }

    @discardableResult
    public func refreshHostSubscriptions() -> Int {
        commit { _ in }
        if daemonClient.isConnected {
            struct EmptyParams: Encodable, Sendable {}
            daemonClient.fireRPC(method: "subscriptions.refresh", params: EmptyParams())
        }
        return state.providerSubscriptions.filter(\.isEnabled).count
    }

    /// Reconciles persisted theme mode against the current OS appearance on cold start.
    /// If the OS switched dark/light while the app was closed, system takes highest priority
    /// and automatically restores `.SYSTEM`.
    private func reconcilePersistedThemeWithSystem(_ liveSystemDark: Bool) {
        if state.themeMode == .SYSTEM {
            state.themeOverrideSystemIsDark = nil
            return
        }
        if let baseline = state.themeOverrideSystemIsDark {
            if baseline != liveSystemDark {
                state.themeMode = .SYSTEM
                state.themeOverrideSystemIsDark = nil
                schedulePersistState()
            }
        } else {
            // Legacy persisted manual theme from before baseline tracking: preserve once,
            // anchor to current OS appearance so the next OS switch immediately reclaims to .SYSTEM.
            state.themeOverrideSystemIsDark = liveSystemDark
        }
    }

    public func syncSystemDarkMode(_ isDark: Bool) {
        let osTransitioned = hasSyncedSystemDark && systemIsDark != isDark
        let baselineDiverged = state.themeMode != .SYSTEM
            && state.themeOverrideSystemIsDark != nil
            && state.themeOverrideSystemIsDark != isDark
        let shouldReclaimToSystem = state.themeMode != .SYSTEM && (osTransitioned || baselineDiverged)

        let didChangeSystem = systemIsDark != isDark
        hasSyncedSystemDark = true
        if didChangeSystem {
            systemIsDark = isDark
        }

        if shouldReclaimToSystem {
            commit {
                $0.themeMode = .SYSTEM
                $0.themeOverrideSystemIsDark = nil
            }
            syncApplicationAppearance(refreshMonitor: false)
        } else if didChangeSystem, !inMemory {
            syncWindowAppearances()
            MiloAppIcon.syncRuntimeDockIcon(isDark: effectiveIsDark)
        }
    }

    public func syncWindowAppearances() {
        guard !inMemory else { return }
        let pal = MiloPalette.resolve(
            isDark: effectiveIsDark,
            preset: state.themeColorPreset,
            customHex: state.customThemeColorHex
        )
        let targetAppearance = NSAppearance(named: pal.isDark ? .darkAqua : .aqua)
        if let app = NSApp {
            for win in app.windows where win.isVisible || win.title == "Milo" {
                win.appearance = targetAppearance
            }
        }
        MiloSessionWindowManager.shared.syncAppearance(palette: pal)
    }

    public func syncApplicationAppearance(refreshMonitor: Bool = true) {
        guard !inMemory else { return }
        // Always leave NSApp.appearance == nil so NSApp.effectiveAppearance and its KVO observer
        // continuously reflect the true OS appearance (Light / Dark / Auto) even during a temporary
        // manual override. Per-window and SwiftUI appearance handles the effective palette.
        if let app = NSApp, app.appearance != nil {
            app.appearance = nil
        }
        if refreshMonitor {
            systemAppearanceMonitor?.refreshNow(force: false)
            syncSystemDarkMode(MiloSystemAppearanceMonitor.detectSystemDarkMode())
        }
        syncWindowAppearances()
        MiloAppIcon.syncRuntimeDockIcon(isDark: effectiveIsDark)
    }

    public func refreshSystemAppearanceIfLive() {
        guard !inMemory else { return }
        syncApplicationAppearance(refreshMonitor: true)
    }

    public func toggleDarkMode(currentlyDark: Bool? = nil) {
        let isDark = currentlyDark ?? effectiveIsDark
        let targetDark = !isDark
        if hasSyncedSystemDark && targetDark == systemIsDark {
            setThemeMode(.SYSTEM)
        } else {
            setThemeMode(targetDark ? .DARK : .LIGHT)
        }
    }

    public func setThemeMode(_ mode: ThemeMode) {
        if !inMemory {
            let liveDark = MiloSystemAppearanceMonitor.detectSystemDarkMode()
            systemIsDark = liveDark
            hasSyncedSystemDark = true
        }
        commit {
            $0.themeMode = mode
            $0.themeOverrideSystemIsDark = (mode == .SYSTEM) ? nil : (hasSyncedSystemDark ? systemIsDark : nil)
        }
        syncApplicationAppearance(refreshMonitor: false)
    }

    public func syncSystemLanguage(_ lang: ResolvedLanguage? = nil) {
        let detected = lang ?? AppLanguage.detectSystemLanguage()
        if systemLanguage != detected {
            systemLanguage = detected
        }
        MiloL10n.setCurrent(effectiveLanguage)
    }

    public func setAppLanguage(_ language: AppLanguage) {
        if language == .SYSTEM && !inMemory {
            systemLanguage = AppLanguage.detectSystemLanguage()
        }
        let resolved = language.resolve(system: systemLanguage)
        MiloL10n.setCurrent(resolved)
        commit { $0.appLanguage = language }
        syncExecutionSettingsToDaemon()
    }
    public func setThemeColorPreset(_ preset: ThemeColorPreset) { commit { $0.themeColorPreset = preset } }
    public func setCustomThemeColorHex(_ rawHex: String) {
        let normalized = MiloColorMath.normalizeHex(rawHex) ?? "#2563EB"
        commit {
            $0.customThemeColorHex = normalized
            $0.themeColorPreset = .CUSTOM
        }
    }
    public func setChatFontScale(_ scale: ChatFontScale) { commit { $0.chatFontScale = scale } }
    public func setCodeWordWrap(_ enabled: Bool) { commit { $0.codeWordWrap = enabled } }
    public func setDefaultWorkspaceIsolation(_ mode: WorkspaceIsolationMode) {
        commit { $0.defaultWorkspaceIsolation = mode }
        syncExecutionSettingsToDaemon()
    }

    public func setDefaultProjectsRootPath(_ path: String) {
        let clean = path.trimmingCharacters(in: .whitespacesAndNewlines)
        commit { $0.defaultProjectsRootPath = clean.isEmpty ? "~/Workspace" : clean }
        syncExecutionSettingsToDaemon()
    }

    public func setWorktreeLocationMode(_ mode: WorktreeLocationMode) {
        commit { $0.worktreeLocationMode = mode }
        syncExecutionSettingsToDaemon()
    }
    public func setDefaultBranchPrefix(_ prefix: String) {
        let clean = prefix.trimmingCharacters(in: .whitespacesAndNewlines)
        commit { $0.defaultBranchPrefix = clean.isEmpty ? "feat/" : clean }
        syncExecutionSettingsToDaemon()
    }
    public func setAutoInitGitOnCreate(_ enabled: Bool) {
        commit { $0.autoInitGitOnCreate = enabled }
        syncExecutionSettingsToDaemon()
    }
    public func setAutoPullBeforeWorktree(_ enabled: Bool) {
        commit { $0.autoPullBeforeWorktree = enabled }
        syncExecutionSettingsToDaemon()
    }

    public func setMidTurnSendMode(_ mode: MidTurnSendMode) {
        guard state.midTurnSendMode != mode else { return }
        commit { $0.midTurnSendMode = mode }
        syncExecutionSettingsToDaemon()
    }

    @discardableResult
    public func removeSessionQueuedPrompt(sessionId: String, promptId: String) -> Bool {
        changeChatQueue(sessionId: sessionId, promptId: promptId, promote: false)
    }

    @discardableResult
    public func promoteSessionQueuedPromptToSteer(sessionId: String, promptId: String) -> Bool {
        changeChatQueue(sessionId: sessionId, promptId: promptId, promote: true)
    }

    private func changeChatQueue(sessionId: String, promptId: String, promote: Bool) -> Bool {
        guard let session = state.sessions.first(where: { $0.id == sessionId }),
              !session.isLocked, !session.isArchived,
              let item = session.queuedPrompts.first(where: { $0.id == promptId }) else { return false }
        guard isActiveWorkspaceReadyForSend else {
            showToast(L("未连接电脑，队列未更改，请重新连接", "Reconnect to the computer to change the queue."))
            return false
        }
        if daemonClient.isConnected {
            Task { @MainActor [weak self, workspace = workspaceConnectionGeneration] in
                guard let self, self.workspaceConnectionGeneration == workspace else { return }
                let ok = await self.daemonClient.changeChatQueue(sessionId: sessionId, promptId: promptId, promote: promote)
                if !ok && self.workspaceConnectionGeneration == workspace {
                    self.showToast(L("未能确认操作，请检查最新队列", "Action unconfirmed. Check the latest queue."))
                }
            }
            return true
        }
        // In-memory previews have no daemon to publish a session update.
        guard inMemory && liveDaemonURL == nil else { return false }
        commit { s in
            if let idx = s.sessions.firstIndex(where: { $0.id == sessionId }) {
                s.sessions[idx].queuedPrompts.removeAll { $0.id == promptId }
            }
        }
        return !promote || sendChatMessage(item.text, attachments: item.attachments, targetSessionId: sessionId, behavior: "steer")
    }

    public func setDefaultPermission(_ permission: ModelPermission) {
        var syncedList: [ChatSession] = []
        commit { s in
            s.defaultModelPermission = permission
            s.hasUserExplicitDefaultPermission = true
            syncedList = syncUntouchedBlankSessionsToDefaults(into: &s)
        }
        if daemonClient.isConnected {
            for sess in syncedList {
                daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: sess))
            }
        }
        syncExecutionSettingsToDaemon()
    }

    public func setDefaultModelSelection(providerName: String, modelName: String, effort: ReasoningEffort? = nil, fastMode: Bool? = nil) {
        let cleanProv = providerName.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanModel = modelName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanProv.isEmpty, !cleanModel.isEmpty else { return }
        let opt = modelOptionFor(providerName: cleanProv, modelName: cleanModel) ?? ModelOption(
            provider: cleanProv,
            name: cleanModel,
            tag: "",
            contextWindowTokens: 128_000,
            supportedEfforts: [.LOW, .MEDIUM, .HIGH],
            defaultEffort: effort ?? .HIGH,
            supportsFastMode: false
        )
        let requestedEffort = effort ?? (opt.provider == state.defaultProviderName && opt.name == state.defaultModelName ? state.defaultReasoningEffort : opt.defaultEffort)
        let nextEffort = coerceEffortForModel(providerName: opt.provider, modelName: opt.name, requested: requestedEffort)
        let nextFast = (fastMode ?? state.defaultFastMode) && opt.supportsFastMode
        var syncedList: [ChatSession] = []
        commit { s in
            s.defaultProviderName = opt.provider
            s.defaultModelName = opt.name
            s.defaultReasoningEffort = nextEffort
            s.defaultFastMode = nextFast
            s.hasUserExplicitDefaultModel = true
            syncedList = syncUntouchedBlankSessionsToDefaults(into: &s)
        }
        if daemonClient.isConnected {
            for sess in syncedList {
                daemonClient.fireRPC(method: "session.upsert", params: WireChatSession(domain: sess))
            }
        }
        syncExecutionSettingsToDaemon()
    }

    public func setHapticsEnabled(_ enabled: Bool) {
        MiloDesktopHaptics.isEnabled = enabled
        commit { $0.hapticsEnabled = enabled }
    }
    public func setHapticConnectStyle(_ style: HapticConnectStyle) {
        commit { $0.hapticConnectStyle = style }
    }
    public func setNotifyOnApprovalRequired(_ enabled: Bool) { commit { $0.notifyOnApprovalRequired = enabled } }
    public func setNotifyOnTaskComplete(_ enabled: Bool) { commit { $0.notifyOnTaskComplete = enabled } }
    public func setKeepBackgroundStreamAlive(_ enabled: Bool) { commit { $0.keepBackgroundStreamAlive = enabled } }
    public func setShowOtherDevices(_ enabled: Bool) { commit { $0.showOtherDevices = enabled } }

    @discardableResult
    public func clearMobileLocalCache(directoriesOverride: [URL]? = nil) -> Bool {
        var clearedAny = state.localCacheBytes > 0
        if !inMemory || directoriesOverride != nil {
            let fm = FileManager.default
            let targets = directoriesOverride ?? Self.transientCacheDirectoryURLs()
            for dir in targets {
                // Safety invariant: NEVER delete daemon's permanent attachment store (~/.milo/uploads).
                if dir.standardizedFileURL.path.hasSuffix("/.milo/uploads") { continue }
                if fm.fileExists(atPath: dir.path),
                   let items = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) {
                    for item in items {
                        if (try? fm.removeItem(at: item)) != nil {
                            clearedAny = true
                        }
                    }
                }
            }
            attachmentUploadCache.removeAll()
            MiloImageCache.shared.clearAll()
        }
        guard clearedAny else { return false }
        let remaining = (inMemory && directoriesOverride == nil) ? 0 : Self.computeLocalCacheBytes(directories: directoriesOverride)
        commit { $0.localCacheBytes = remaining }
        return true
    }

    public func refreshLocalCacheBytes() {
        guard !inMemory else { return }
        Task.detached(priority: .utility) { [weak self] in
            let bytes = Self.computeLocalCacheBytes()
            await MainActor.run {
                guard let self, bytes != self.state.localCacheBytes else { return }
                self.commit({ $0.localCacheBytes = bytes }, persist: false, syncBadge: false)
            }
        }
    }

    // MARK: - Live Daemon Runtime & Incremental Sync

    public func stopLiveRuntime() {
        disconnectNoticeTask?.cancel()
        disconnectNoticeTask = nil
        suppressDisconnectToastUntilConnected = true
        daemonClient.stop()
        isDaemonConnected = false
    }

    public func refreshPairingOffer(rotate: Bool = false) async -> WirePairInfo? {
        let source = activeConnectedURLString
        let info = await daemonClient.fetchPairInfo(rotate: rotate)
        guard source == activeConnectedURLString else { return nil }
        if let info {
            if let uri = info.offerUri, !uri.isEmpty {
                livePairingOfferURI = uri
            }
            if !info.endpoints.isEmpty {
                liveHostLANEndpoints = info.endpoints
            }
            if let ts = info.tailscaleEndpoints {
                liveTailscaleEndpoints = ts
            }
            if let tu = info.tunnelUrl {
                liveTunnelURL = tu
            }
            if let ru = info.relayUrl {
                liveRelayURL = ru
            }
            if let exp = info.expiresAtUnix, exp > 0 {
                liveOfferExpiresAtUnix = exp
            } else if let uri = info.offerUri,
                      let decoded = MiloDaemonClient.decodePairingOfferURI(uri, rejectExpired: false),
                      let exp = decoded.exp, exp > 0 {
                liveOfferExpiresAtUnix = exp
            }
        }
        return info
    }

    private func applyHostInfo(_ info: WireHostInfo) {
        if let uri = info.pairingOfferUri, !uri.isEmpty {
            livePairingOfferURI = uri
            if let decoded = MiloDaemonClient.decodePairingOfferURI(uri, rejectExpired: false),
               let exp = decoded.exp, exp > 0 {
                liveOfferExpiresAtUnix = exp
            }
        }
        liveRelayURL = info.relayUrl ?? ""
        liveHostLANEndpoints = info.endpoints
        liveTailscaleEndpoints = info.tailscaleEndpoints
        liveTunnelURL = info.tunnelUrl ?? ""
        liveTunnelStatus = info.tunnelStatus ?? (liveTunnelURL.isEmpty ? "stopped" : "running")
        requireDeviceApproval = info.requireDeviceApproval
        livePairedDevices = info.pairedDevices
        liveSafetyCode = daemonClient.currentSafetyCode
        if selectedRemoteHostId == nil, !info.serverId.isEmpty, hostEndpoints[info.serverId] == nil {
            localHostId = info.serverId
            if !inMemory {
                UserDefaults.standard.set(info.serverId, forKey: Self.savedLocalServerIdKey)
            }
        }
    }

    public func evalLiveSandbox(language: String, code: String) async -> (output: String, elapsedMs: Int64, error: String)? {
        guard daemonClient.isConnected else { return nil }
        return await daemonClient.evalSandbox(language: language, code: code)
    }

    private func configureWorkspaceCallbacks() {
        let generation = workspaceConnectionGeneration
        daemonClient.configure(
            onSnapshot: { [weak self] snap in
                Task { @MainActor [weak self] in
                    guard let self, self.workspaceConnectionGeneration == generation else { return }
                    self.applyRemoteSnapshot(snap)
                }
            },
            onDelta: { [weak self] delta in
                Task { @MainActor [weak self] in
                    guard let self, self.workspaceConnectionGeneration == generation else { return }
                    self.applyRemoteDeltas([delta])
                }
            },
            onDeltaBatch: { [weak self] batch in
                Task { @MainActor [weak self] in
                    guard let self, self.workspaceConnectionGeneration == generation else { return }
                    self.applyRemoteDeltas(batch)
                }
            },
            onNotify: { [weak self] note in
                Task { @MainActor [weak self] in
                    guard let self, self.workspaceConnectionGeneration == generation else { return }
                    self.handleRemoteNotify(note)
                }
            },
            onConnectionChanged: { [weak self] connected, hostInfo in
                Task { @MainActor [weak self] in
                    guard let self, self.workspaceConnectionGeneration == generation else { return }
                    self.handleDaemonConnectionStateChange(connected: connected, hostInfo: hostInfo)
                }
            },
            seedProvider: { nil }
        )
    }

    private func startLiveRuntime(explicitURL: URL?) {
        configureWorkspaceCallbacks()
        if let explicitURL {
            activeConnectedURLString = explicitURL.absoluteString
            daemonClient.start(wsURL: explicitURL)
        } else {
            Task.detached { [weak self] in
                _ = await MiloDaemonSupervisor.shared.ensureRunning(port: 8787)
                guard let self else { return }
                let wsURL = MiloDaemonSupervisor.shared.baseWSURL(port: 8787)
                await MainActor.run {
                    guard self.selectedRemoteHostId == nil else { return }
                    self.activeConnectedURLString = wsURL.absoluteString
                    self.daemonClient.start(wsURL: wsURL)
                }
            }
        }
    }

    private func buildWireSnapshot() -> WireWorkspaceSnapshot {
        WireWorkspaceSnapshot(
            rev: 0,
            stateHash: "",
            hostInfo: WireHostInfo.emptyFallback,
            projects: state.projects.map(WireProject.init(domain:)),
            sessions: state.sessions.map(WireChatSession.init(domain:)),
            bots: state.bots.map(WireBotContact.init(domain:)),
            botConversations: state.botConversations.map(WireBotConversation.init(domain:)),
            scheduledTasks: state.scheduledTasks.map(WireScheduledTask.init(domain:)),
            providerSubscriptions: [],
            quota: state.quota,
            connectedHosts: state.connectedDevices.map(WireConnectedHost.fromDomain),
            settings: WireExecutionSettings(
                defaultWorkspaceIsolation: state.defaultWorkspaceIsolation.rawValue,
                defaultProjectsRootPath: state.defaultProjectsRootPath,
                worktreeLocationMode: state.worktreeLocationMode.rawValue,
                defaultBranchPrefix: state.defaultBranchPrefix,
                autoInitGitOnCreate: state.autoInitGitOnCreate,
                autoPullBeforeWorktree: state.autoPullBeforeWorktree
            )
        )
    }

    private func sessionIndex(for sessionId: String) -> Int? {
        if sessionIndexCacheRev != state.sessions.count {
            var map: [String: Int] = [:]
            map.reserveCapacity(state.sessions.count)
            for (idx, sess) in state.sessions.enumerated() {
                map[sess.id] = idx
            }
            sessionIndexById = map
            sessionIndexCacheRev = state.sessions.count
        }
        if let idx = sessionIndexById[sessionId], idx < state.sessions.count, state.sessions[idx].id == sessionId {
            return idx
        }
        if let found = state.sessions.firstIndex(where: { $0.id == sessionId }) {
            sessionIndexById[sessionId] = found
            return found
        }
        return nil
    }

    private func applyLiveModelCatalog(_ incoming: [ModelOption], into s: inout AppState) {
        guard !incoming.isEmpty else { return }
        var mergedCatalog = incoming.map { $0.sanitized() }
        for cfg in providerConfigs.values {
            for customName in cfg.customModels {
                let clean = customName.trimmingCharacters(in: .whitespacesAndNewlines)
                if !clean.isEmpty && !mergedCatalog.contains(where: { $0.provider == cfg.provider && $0.name == clean }) {
                    mergedCatalog.append(
                        ModelOption(
                            provider: cfg.provider,
                            name: clean,
                            tag: "自定义",
                            contextWindowTokens: 128_000,
                            supportedEfforts: [.LOW, .MEDIUM, .HIGH],
                            defaultEffort: .HIGH,
                            supportsFastMode: false
                        )
                    )
                }
            }
        }
        liveModelCatalog = mergedCatalog
        SeedData.modelCatalog = mergedCatalog

        let defNorm = normalizeLegacyModelName(providerName: s.defaultProviderName, modelName: s.defaultModelName)
        if defNorm.name != s.defaultModelName {
            s.defaultModelName = defNorm.name
        }
        if let hinted = defNorm.hintedEffort {
            s.defaultReasoningEffort = hinted
        }
        s.defaultReasoningEffort = coerceEffortForModel(
            providerName: s.defaultProviderName,
            modelName: s.defaultModelName,
            requested: s.defaultReasoningEffort
        )

        for idx in s.sessions.indices {
            let norm = normalizeLegacyModelName(providerName: s.sessions[idx].providerName, modelName: s.sessions[idx].modelName)
            if norm.name != s.sessions[idx].modelName {
                s.sessions[idx].modelName = norm.name
            }
            if let hinted = norm.hintedEffort {
                s.sessions[idx].reasoningEffort = hinted
            }
            s.sessions[idx].reasoningEffort = coerceEffortForModel(
                providerName: s.sessions[idx].providerName,
                modelName: s.sessions[idx].modelName,
                requested: s.sessions[idx].reasoningEffort
            )
        }

        for idx in s.bots.indices {
            let norm = normalizeLegacyModelName(providerName: s.bots[idx].providerName, modelName: s.bots[idx].model)
            if norm.name != s.bots[idx].model {
                s.bots[idx].model = norm.name
            }
            if let hinted = norm.hintedEffort {
                s.bots[idx].effort = hinted
            }
            s.bots[idx].effort = coerceEffortForModel(
                providerName: s.bots[idx].providerName,
                modelName: s.bots[idx].model,
                requested: s.bots[idx].effort
            )
        }

        let enabledProviders = Set(s.providerSubscriptions.filter(\.isEnabled).map(\.provider))
        let fallbackOpt = mergedCatalog.first { enabledProviders.isEmpty || enabledProviders.contains($0.provider) } ?? mergedCatalog.first
        guard let fb = fallbackOpt else { return }

        let defProviderEnabled = enabledProviders.isEmpty || enabledProviders.contains(s.defaultProviderName)
        let defValid = mergedCatalog.contains { $0.provider == s.defaultProviderName && $0.name == s.defaultModelName } && defProviderEnabled
        if !defValid {
            let provModels = mergedCatalog.filter { $0.provider == s.defaultProviderName }
            if s.hasUserExplicitDefaultModel && defProviderEnabled && provModels.isEmpty {
                // Keep user's explicit default choice when live catalog hasn't populated this provider yet
            } else {
                let provMatch = provModels.first { enabledProviders.isEmpty || enabledProviders.contains($0.provider) }
                let chosen: ModelOption? = (s.hasUserExplicitDefaultModel && defProviderEnabled) ? provMatch : (provMatch ?? fb)
                if let chosen {
                    s.defaultProviderName = chosen.provider
                    s.defaultModelName = chosen.name
                    s.defaultReasoningEffort = resolveEffortForModelSwitch(providerName: chosen.provider, modelName: chosen.name)
                    s.defaultFastMode = s.defaultFastMode && chosen.supportsFastMode
                }
            }
        }

        for idx in s.sessions.indices {
            let sp = s.sessions[idx].providerName
            let sm = s.sessions[idx].modelName
            let sProvEnabled = enabledProviders.isEmpty || enabledProviders.contains(sp)
            let valid = mergedCatalog.contains { $0.provider == sp && $0.name == sm } && sProvEnabled
            if !valid {
                let provModels = mergedCatalog.filter { $0.provider == sp }
                let preserveExplicit = s.hasUserExplicitDefaultModel && sp == s.defaultProviderName && sProvEnabled && provModels.isEmpty
                if !preserveExplicit {
                    let provMatch = provModels.first { enabledProviders.isEmpty || enabledProviders.contains($0.provider) }
                    let chosen = provMatch ?? fb
                    s.sessions[idx].providerName = chosen.provider
                    s.sessions[idx].modelName = chosen.name
                    s.sessions[idx].reasoningEffort = coerceEffortForModel(providerName: chosen.provider, modelName: chosen.name, requested: s.sessions[idx].reasoningEffort)
                    s.sessions[idx].fastMode = s.sessions[idx].fastMode && chosen.supportsFastMode
                }
            }
        }

        for idx in s.bots.indices {
            let bp = s.bots[idx].providerName
            let bm = s.bots[idx].model
            let valid = mergedCatalog.contains { $0.provider == bp && $0.name == bm }
                && (enabledProviders.isEmpty || enabledProviders.contains(bp))
            if !valid {
                let provMatch = mergedCatalog.first { $0.provider == bp && (enabledProviders.isEmpty || enabledProviders.contains($0.provider)) }
                let chosen = provMatch ?? fb
                s.bots[idx].providerName = chosen.provider
                s.bots[idx].model = chosen.name
                s.bots[idx].effort = coerceEffortForModel(providerName: chosen.provider, modelName: chosen.name, requested: s.bots[idx].effort)
                s.bots[idx].fastMode = s.bots[idx].fastMode && chosen.supportsFastMode
            }
        }

        for idx in s.botConversations.indices {
            if s.botConversations[idx].kind == .GROUP {
                Self.clearGroupSessionOverrides(&s.botConversations[idx])
                continue
            }
            let bot = s.bots.first { $0.id == s.botConversations[idx].botId }
            if let rawOverride = s.botConversations[idx].sessionModelOverride {
                let baseProv = s.botConversations[idx].sessionProviderOverride ?? bot?.providerName ?? s.defaultProviderName
                let norm = normalizeLegacyModelName(providerName: baseProv, modelName: rawOverride)
                s.botConversations[idx].sessionModelOverride = norm.name
                if let hinted = norm.hintedEffort, s.botConversations[idx].sessionEffortOverride == nil {
                    s.botConversations[idx].sessionEffortOverride = hinted
                }
            }
            if let curEff = s.botConversations[idx].sessionEffortOverride {
                let effModel = s.botConversations[idx].sessionModelOverride ?? bot?.model ?? s.defaultModelName
                let effProv = s.botConversations[idx].sessionProviderOverride
                    ?? modelOptionFor(providerName: bot?.providerName ?? s.defaultProviderName, modelName: effModel)?.provider
                    ?? bot?.providerName
                    ?? s.defaultProviderName
                s.botConversations[idx].sessionEffortOverride = coerceEffortForModel(
                    providerName: effProv,
                    modelName: effModel,
                    requested: curEff
                )
            }
        }
    }

    private func applyRemoteSettings(_ st: WireExecutionSettings, into s: inout AppState) {
        if let iso = WorkspaceIsolationMode(rawValue: st.defaultWorkspaceIsolation) {
            s.defaultWorkspaceIsolation = iso
        }
        if !st.defaultProjectsRootPath.isEmpty {
            s.defaultProjectsRootPath = st.defaultProjectsRootPath
        }
        if let wm = WorktreeLocationMode(rawValue: st.worktreeLocationMode) {
            s.worktreeLocationMode = wm
        }
        if !st.defaultBranchPrefix.isEmpty {
            s.defaultBranchPrefix = st.defaultBranchPrefix
        }
        s.autoInitGitOnCreate = st.autoInitGitOnCreate
        s.autoPullBeforeWorktree = st.autoPullBeforeWorktree
        if let modeRaw = st.midTurnSendMode,
           let mode = MidTurnSendMode(rawValue: modeRaw.uppercased()) {
            s.midTurnSendMode = mode
        }
        let remoteProv = st.defaultProviderName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let remoteModel = st.defaultModelName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !remoteProv.isEmpty && !remoteModel.isEmpty {
            s.defaultProviderName = remoteProv
            s.defaultModelName = remoteModel
            s.hasUserExplicitDefaultModel = true
        }
        if let effRaw = st.defaultReasoningEffort?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased(),
           !effRaw.isEmpty,
           let eff = ReasoningEffort(rawValue: effRaw) {
            s.defaultReasoningEffort = coerceEffortForModel(
                providerName: s.defaultProviderName,
                modelName: s.defaultModelName,
                requested: eff
            )
        }
        if let permRaw = st.defaultModelPermission?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased(),
           !permRaw.isEmpty,
           let perm = ModelPermission(rawValue: permRaw) {
            s.defaultModelPermission = perm
            s.hasUserExplicitDefaultPermission = true
        }
        if let fast = st.defaultFastMode {
            s.defaultFastMode = fast
        }
    }

    private static func syncProjectPinnableTiles(in s: inout AppState) {
        let projectById = Dictionary(uniqueKeysWithValues: s.projects.map { ($0.id, $0) })
        // Remove tiles & dock items for projects that no longer exist
        s.pinnableTiles.removeAll { tile in
            tile.kind == .PROJECT && projectById[tile.targetId] == nil
        }
        s.dockItems.removeAll { item in
            item.kind == .PINNED_PROJECT && projectById[item.targetId] == nil
        }
        if s.activeDockId.hasPrefix("dock_"),
           !s.dockItems.contains(where: { $0.id == s.activeDockId }) {
            s.activeDockId = SeedData.coreChatId
        }
        // Update existing project tiles & dock titles, and insert missing tiles for remote projects
        var existingProjectTileIds = Set<String>()
        for i in s.pinnableTiles.indices where s.pinnableTiles[i].kind == .PROJECT {
            let pid = s.pinnableTiles[i].targetId
            existingProjectTileIds.insert(pid)
            if let proj = projectById[pid] {
                s.pinnableTiles[i].title = proj.name
                let cleanSub = proj.subtitle.trimmingCharacters(in: .whitespacesAndNewlines)
                s.pinnableTiles[i].subtitle = cleanSub.isEmpty ? "项目快捷入口 · \(proj.branch)" : cleanSub
                s.pinnableTiles[i].accentColor = proj.accentColor
            }
        }
        for i in s.dockItems.indices where s.dockItems[i].kind == .PINNED_PROJECT {
            if let proj = projectById[s.dockItems[i].targetId] {
                s.dockItems[i].title = proj.name
                s.dockItems[i].accentColor = proj.accentColor
            }
        }
        for proj in s.projects where !existingProjectTileIds.contains(proj.id) {
            let cleanSub = proj.subtitle.trimmingCharacters(in: .whitespacesAndNewlines)
            let tile = PinnableTile(
                id: "tile_\(proj.id)",
                title: proj.name,
                subtitle: cleanSub.isEmpty ? "项目快捷入口 · \(proj.branch)" : cleanSub,
                badge: "项目",
                icon: .FOLDER,
                accentColor: proj.accentColor,
                kind: .PROJECT,
                targetId: proj.id
            )
            s.pinnableTiles.append(tile)
        }
    }

    internal func applyRemoteSnapshot(_ snap: WireWorkspaceSnapshot) {
        isDaemonConnected = true
        disconnectNoticeTask?.cancel()
        disconnectNoticeTask = nil
        hasNotifiedConnectionFailure = false
        suppressDisconnectToastUntilConnected = false
        let previousWorkspaceHostId = loadedWorkspaceHostId
        let sameWorkspace = previousWorkspaceHostId == nil || previousWorkspaceHostId == snap.hostInfo.serverId
        if !snap.hostInfo.serverId.isEmpty { loadedWorkspaceHostId = snap.hostInfo.serverId }
        if !sameWorkspace {
            workspaceScripts.removeAll()
            gitStatuses.removeAll()
            pullRequestsByProject.removeAll()
            issuesByProject.removeAll()
            pendingBotMarkReads.removeAll()
        }
        if previousWorkspaceHostId == nil,
           selectedRemoteHostId == nil,
           !snap.hostInfo.serverId.isEmpty,
           snap.hostInfo.serverId != "local",
           hostEndpoints[snap.hostInfo.serverId] == nil,
           let localBucket = botReadWatermarksByHost.removeValue(forKey: "local"),
           !localBucket.isEmpty {
            var merged = botReadWatermarksByHost[snap.hostInfo.serverId] ?? [:]
            for (cid, wm) in localBucket where merged[cid] == nil {
                merged[cid] = wm
            }
            botReadWatermarksByHost[snap.hostInfo.serverId] = merged
            persistBotReadWatermarks()
        }
        applyHostInfo(snap.hostInfo)
        if let cfgs = snap.providerConfigs {
            providerConfigs = cfgs
        } else if !sameWorkspace {
            providerConfigs = [:]
        }
        let hosts = workspaceDevices(from: snap.connectedHosts, serverId: snap.hostInfo.serverId)
        let domainCatalog = snap.modelCatalog.map { $0.toDomain() }
        var markReadSessionIds: [String] = []
        var markReadBotParams: [BotMarkReadRPCParams] = []
        commit { s in
            s.projects = snap.projects.map { $0.toDomain() }
            Self.syncProjectPinnableTiles(in: &s)
            if snap.rev > 0 || !snap.sessions.isEmpty {
                let existingById = Dictionary(uniqueKeysWithValues: s.sessions.map { ($0.id, $0) })
                s.sessions = snap.sessions.map { ws in
                    var d = ws.toDomain()
                    if sameWorkspace, let local = existingById[d.id] {
                        d = Self.preservingSessionAttachments(d, existing: local)
                        d.draftText = local.draftText
                        if d.stagedAttachments.isEmpty && !local.stagedAttachments.isEmpty {
                            d.stagedAttachments = local.stagedAttachments
                        }
                    } else {
                        d.draftText = ""
                    }
                    Self.sanitizeSessionReplayDuplicates(&d)
                    return d
                }
                reconcileViewedArchive(in: &s)
                let activeAllowed = s.sessions.contains(where: {
                    $0.id == s.activeSessionId && (!$0.isArchived || $0.id == self.explicitlyViewingArchivedSessionId)
                })
                if !activeAllowed {
                    let activeParentId = s.sessions.first(where: { $0.id == s.activeSessionId })?.parentSessionId
                    let fallback = activeParentId.flatMap { pid in s.sessions.first { $0.id == pid && !$0.isArchived } }
                        ?? s.sessions.first { !$0.isArchived && $0.parentSessionId == nil }
                        ?? s.sessions.first { !$0.isArchived }
                        ?? s.sessions.first
                    if let fallback {
                        s.activeSessionId = fallback.id
                    }
                    explicitlyViewingArchivedSessionId = nil
                }
                if s.activeDockId == SeedData.coreChatId && s.chatSubPage == .CHAT && s.viewingProjectId == nil {
                    let activeId = s.activeSessionId
                    var activeChanged = false
                    if let idx = s.sessions.firstIndex(where: { $0.id == activeId && !$0.isArchived }) {
                        let clearReview = s.sessions[idx].parentSessionId != nil && s.sessions[idx].subagentStatus == .NEEDS_REVIEW
                        if s.sessions[idx].hasUnreadCompletion || clearReview {
                            s.sessions[idx].hasUnreadCompletion = false
                            if clearReview { s.sessions[idx].subagentStatus = .COMPLETED }
                            activeChanged = true
                        }
                        if s.sessions[idx].parentSessionId == nil {
                            for ci in s.sessions.indices where s.sessions[ci].parentSessionId == activeId
                                && !s.sessions[ci].isArchived
                                && s.sessions[ci].subagentStatus == .FAILED
                                && s.sessions[ci].hasUnreadCompletion {
                                s.sessions[ci].hasUnreadCompletion = false
                                activeChanged = true
                            }
                        }
                    }
                    if activeChanged {
                        markReadSessionIds.append(activeId)
                    }
                }
            }
            if snap.rev > 0 || !snap.bots.isEmpty {
                s.bots = snap.bots.map { $0.toDomain() }
            }
            if snap.rev > 0 || !snap.botConversations.isEmpty {
                let existingConvById = Dictionary(uniqueKeysWithValues: s.botConversations.map { ($0.id, $0) })
                s.botConversations = snap.botConversations.map { wbc in
                    let existing = sameWorkspace ? existingConvById[wbc.id] : nil
                    var preserved = Self.preservingBotConvAttachments(
                        wbc.toDomain(),
                        existing: existing
                    )
                    preserved = Self.preservingBotConvDrafts(preserved, existing: existing)
                    return self.reconcileIncomingBotConversation(preserved, in: s, markReadOut: &markReadBotParams)
                }
            }
            s.scheduledTasks = snap.scheduledTasks.map { $0.toDomain() }
            if let pls = snap.plugins, !pls.isEmpty {
                s.plugins = pls
            }
            if !snap.providerSubscriptions.isEmpty {
                s.providerSubscriptions = snap.providerSubscriptions.map { $0.toDomain() }
            }
            applyRemoteSettings(snap.settings, into: &s)
            if !domainCatalog.isEmpty {
                applyLiveModelCatalog(domainCatalog, into: &s)
            }
            _ = syncUntouchedBlankSessionsToDefaults(into: &s)
            s.quota = snap.quota
            if let hosts {
                s.connectedDevices = hosts
            }
        }
        if let remoteArts = snap.studioArtworks {
            replaceRemoteStudioArtworks(remoteArts)
        } else if !sameWorkspace {
            studioArtworks = []
        }
        if !markReadSessionIds.isEmpty && daemonClient.isConnected {
            struct MarkReadParams: Encodable, Sendable { let sessionId: String }
            for sid in markReadSessionIds {
                daemonClient.fireRPC(method: "session.markRead", params: MarkReadParams(sessionId: sid))
            }
        }
        for mr in markReadBotParams {
            sendBotConvMarkRead(
                mr.conversationId,
                topicId: mr.topicId,
                sideChatId: mr.sideChatId,
                clearAllScopes: mr.clearAllScopes
            )
        }
        flushPendingBotMarkReads()
        if (snap.settings.defaultModelName?.isEmpty ?? true)
            && snap.settings.defaultModelPermission == nil
            && (state.hasUserExplicitDefaultModel || state.hasUserExplicitDefaultPermission) {
            syncExecutionSettingsToDaemon()
        }
        sessionIndexCacheRev = -1
        tryFulfillPendingNotificationTarget()
    }

    private func workspaceDevices(
        from hosts: [WireConnectedHost],
        serverId: String,
        currentDevices: [ConnectedDevice]? = nil
    ) -> [ConnectedDevice]? {
        let sourceDevices = currentDevices ?? state.connectedDevices
        if let previousId = selectedRemoteHostId {
            // Older desktop builds used a generated ID when saving a remote computer.
            guard !serverId.isEmpty, previousId != serverId, serverId != localHostId else { return nil }
            selectedRemoteHostId = serverId
            if let ep = hostEndpoints.removeValue(forKey: previousId) {
                hostEndpoints[serverId] = ep
            }
            if let tok = hostTokens.removeValue(forKey: previousId) {
                hostTokens[serverId] = tok
            }
            if let pk = hostPubKeys.removeValue(forKey: previousId) {
                hostPubKeys[serverId] = pk
            }
            if let prevWm = botReadWatermarksByHost.removeValue(forKey: previousId), !prevWm.isEmpty {
                var merged = botReadWatermarksByHost[serverId] ?? [:]
                for (cid, wm) in prevWm where merged[cid] == nil {
                    merged[cid] = wm
                }
                botReadWatermarksByHost[serverId] = merged
                persistBotReadWatermarks()
            }
            saveHostCredentials()
            return sourceDevices.compactMap { dev in
                if dev.id == previousId {
                    var updated = dev
                    updated.id = serverId
                    return updated
                }
                return dev.id == serverId ? nil : dev
            }
        }
        guard loadedWorkspaceHostId == nil || localHostId == nil || loadedWorkspaceHostId == localHostId else {
            return nil
        }
        guard var local = hosts.first(where: { $0.id == localHostId })?.toDomain() else { return nil }
        local.isCurrent = true
        return [local] + sourceDevices.compactMap { dev in
            guard dev.id != local.id,
                  (hostEndpoints[dev.id] != nil || hostTokens[dev.id] != nil || hostPubKeys[dev.id] != nil) else {
                return nil
            }
            var saved = dev
            saved.isCurrent = false
            return saved
        }
    }

    private static func isRunLocalStepUID(_ uid: String) -> Bool {
        if uid.isEmpty || uid == "agy_thought_usage" || uid == "agy_plan" {
            return true
        }
        for prefix in ["call_", "item_", "tool_", "step_", "fc_"] where uid.hasPrefix(prefix) {
            let suffix = uid.dropFirst(prefix.count)
            if !suffix.isEmpty && suffix.count <= 4 && suffix.allSatisfy(\.isNumber) {
                return true
            }
        }
        return false
    }

    static func sanitizeSessionReplayDuplicates(_ sess: inout ChatSession) {
        for idx in sess.messages.indices where !sess.messages[idx].isUser && sess.messages[idx].text.utf8.count > 2_048 {
            let cleaned = sanitizeRunawayMarkdownURLs(sess.messages[idx].text)
            if cleaned != sess.messages[idx].text {
                sess.messages[idx].text = cleaned
            }
        }
        guard sess.messages.count >= 2 else { return }

        struct PriorTurn {
            let rawText: String
            let peeledText: String
            let rawThink: String
            let peeledThink: String
        }

        func runLocalStepSig(_ st: BotProcessStep) -> String {
            let uid = (st.uid ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let title = st.title.trimmingCharacters(in: .whitespacesAndNewlines)
            let cmd = st.command.trimmingCharacters(in: .whitespacesAndNewlines)
            return "\(uid)\u{0000}\(title)\u{0000}\(cmd)"
        }

        func prefix40Key(_ s: String) -> String? {
            guard s.count >= 40 else { return nil }
            return String(s.prefix(40))
        }

        var priors: [PriorTurn] = []
        priors.reserveCapacity(sess.messages.count / 2 + 1)
        var thinkOwnersByPrefix40: [String: [Int]] = [:]
        var globalUIDOwners: [String: [Int]] = [:]
        var seenGlobalUIDs: Set<String> = []
        var seenRunLocalSigs: Set<String> = []

        for j in 0..<sess.messages.count {
            if sess.messages[j].isUser { continue }

            let rawTrim = sess.messages[j].text.trimmingCharacters(in: .whitespacesAndNewlines)
            let rawThinkTrim = (sess.messages[j].thinkingText ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            var curTrim = rawTrim
            var curThinkTrim = rawThinkTrim
            var replayedTurn = false

            var curGlobalUIDs: [String] = []
            var matchedPriors: Set<Int> = []
            if !sess.messages[j].processSteps.isEmpty {
                for st in sess.messages[j].processSteps {
                    let uid = (st.uid ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    if !isRunLocalStepUID(uid) {
                        curGlobalUIDs.append(uid)
                        if let owners = globalUIDOwners[uid] {
                            replayedTurn = true
                            for pos in owners {
                                matchedPriors.insert(pos)
                            }
                        }
                    }
                }
            }

            if !priors.isEmpty {
                for _ in 0..<64 {
                    if let key = prefix40Key(curThinkTrim), let owners = thinkOwnersByPrefix40[key] {
                        for pos in owners {
                            let pt = priors[pos]
                            if (pt.rawThink.count >= 40 && curThinkTrim.hasPrefix(pt.rawThink))
                                || (pt.peeledThink.count >= 40 && curThinkTrim.hasPrefix(pt.peeledThink)) {
                                matchedPriors.insert(pos)
                                replayedTurn = true
                            }
                        }
                    }
                    guard !matchedPriors.isEmpty else { break }

                    var peeledAny = false
                    let sortedPositions = matchedPriors.sorted(by: >)

                    if !curTrim.isEmpty {
                        outerText: for pos in sortedPositions {
                            let pt = priors[pos]
                            let candidates = pt.rawText == pt.peeledText ? [pt.rawText] : [pt.rawText, pt.peeledText]
                            for prevTrim in candidates {
                                if prevTrim.count >= 40 && curTrim.hasPrefix(prevTrim) {
                                    let rem = String(curTrim.dropFirst(prevTrim.count)).trimmingCharacters(in: .whitespacesAndNewlines)
                                    if !rem.isEmpty && rem != sess.messages[j].text {
                                        sess.messages[j].text = rem
                                        curTrim = rem
                                        peeledAny = true
                                        break outerText
                                    }
                                }
                            }
                        }
                    }

                    if !curThinkTrim.isEmpty, let key = prefix40Key(curThinkTrim), let owners = thinkOwnersByPrefix40[key] {
                        outerThink: for pos in owners.reversed() {
                            let pt = priors[pos]
                            let candidates = pt.rawThink == pt.peeledThink ? [pt.rawThink] : [pt.rawThink, pt.peeledThink]
                            for prevThink in candidates {
                                if prevThink.count >= 40 && curThinkTrim.hasPrefix(prevThink) {
                                    replayedTurn = true
                                    let remThink = String(curThinkTrim.dropFirst(prevThink.count)).trimmingCharacters(in: .whitespacesAndNewlines)
                                    let nextVal: String? = remThink.isEmpty ? nil : remThink
                                    if sess.messages[j].thinkingText != nextVal {
                                        sess.messages[j].thinkingText = nextVal
                                        curThinkTrim = remThink
                                        peeledAny = true
                                    }
                                    break outerThink
                                }
                            }
                        }
                    }

                    if !peeledAny { break }
                }
            }

            if replayedTurn && !sess.messages[j].processSteps.isEmpty && (!seenGlobalUIDs.isEmpty || !seenRunLocalSigs.isEmpty) {
                let filtered = sess.messages[j].processSteps.filter { st in
                    let uid = (st.uid ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    if uid.isEmpty || uid == "agy_thought_usage" {
                        return true
                    }
                    if isRunLocalStepUID(uid) {
                        return !seenRunLocalSigs.contains(runLocalStepSig(st))
                    }
                    return !seenGlobalUIDs.contains(uid)
                }
                if filtered.count != sess.messages[j].processSteps.count {
                    sess.messages[j].processSteps = filtered
                }
            }

            let priorPos = priors.count
            priors.append(PriorTurn(
                rawText: rawTrim,
                peeledText: curTrim,
                rawThink: rawThinkTrim,
                peeledThink: curThinkTrim
            ))
            if let k1 = prefix40Key(rawThinkTrim) {
                thinkOwnersByPrefix40[k1, default: []].append(priorPos)
            }
            if curThinkTrim != rawThinkTrim, let k2 = prefix40Key(curThinkTrim) {
                if thinkOwnersByPrefix40[k2]?.last != priorPos {
                    thinkOwnersByPrefix40[k2, default: []].append(priorPos)
                }
            }
            for uid in curGlobalUIDs {
                globalUIDOwners[uid, default: []].append(priorPos)
            }
            for st in sess.messages[j].processSteps {
                let uid = (st.uid ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                if !uid.isEmpty && uid != "agy_thought_usage" {
                    if isRunLocalStepUID(uid) {
                        seenRunLocalSigs.insert(runLocalStepSig(st))
                    } else {
                        seenGlobalUIDs.insert(uid)
                    }
                }
            }
        }
    }

    static func upsertProcessStep(_ steps: inout [BotProcessStep], step: BotProcessStep) {
        if let uid = step.uid, !uid.isEmpty, let i = steps.firstIndex(where: { $0.uid == uid }) {
            if !step.title.isEmpty { steps[i].title = step.title }
            if !step.command.isEmpty && (!steps[i].command.hasPrefix(step.command) || step.command.count > steps[i].command.count) {
                steps[i].command = step.command
            }
            if !step.durationLabel.isEmpty { steps[i].durationLabel = step.durationLabel }
            if !step.outputLog.isEmpty { steps[i].outputLog = step.outputLog }
            if step.isWarning { steps[i].isWarning = true }
            if !step.status.isEmpty { steps[i].status = step.status }
            if !step.toolKind.isEmpty && (steps[i].toolKind.isEmpty || steps[i].toolKind == "tool" || step.toolKind != "tool") {
                steps[i].toolKind = step.toolKind
            }
            if !step.toolName.isEmpty { steps[i].toolName = step.toolName }
            if !step.target.isEmpty { steps[i].target = step.target }
            if !step.argsSummary.isEmpty { steps[i].argsSummary = step.argsSummary }
            if steps[i].startedAtMs == 0 && step.startedAtMs > 0 { steps[i].startedAtMs = step.startedAtMs }
            if step.durationMs > 0 { steps[i].durationMs = step.durationMs }
            if steps[i].afterTextOffset == nil, let off = step.afterTextOffset {
                steps[i].afterTextOffset = off
            }
            return
        }
        steps.append(step)
    }

    private func mutateBotBubbleInPlace(
        in conv: inout BotConversation,
        topicId: String?,
        sideChatId: String?,
        bubbleId: String,
        mutate: (inout BotChatBubble) -> Void
    ) {
        func applyTo(_ msgs: inout [BotChatBubble]) -> Bool {
            if let last = msgs.indices.last, msgs[last].id == bubbleId {
                mutate(&msgs[last])
                return true
            }
            if let idx = msgs.lastIndex(where: { $0.id == bubbleId }) {
                mutate(&msgs[idx])
                return true
            }
            return false
        }
        if let sid = sideChatId, !sid.isEmpty,
           let idx = conv.sideChats.firstIndex(where: { $0.id == sid }),
           applyTo(&conv.sideChats[idx].messages) {
            return
        }
        if let tid = topicId, !tid.isEmpty,
           let idx = conv.topics.firstIndex(where: { $0.id == tid }),
           applyTo(&conv.topics[idx].messages) {
            return
        }
        if applyTo(&conv.messages) {
            return
        }
        for idx in conv.sideChats.indices {
            if applyTo(&conv.sideChats[idx].messages) {
                return
            }
        }
        for idx in conv.topics.indices {
            if applyTo(&conv.topics[idx].messages) {
                return
            }
        }
    }

    private func sessionIndex(for sessionId: String, in sessions: [ChatSession]) -> Int? {
        if sessionIndexCacheRev == sessions.count,
           let idx = sessionIndexById[sessionId],
           idx < sessions.count,
           sessions[idx].id == sessionId {
            return idx
        }
        var map: [String: Int] = [:]
        map.reserveCapacity(sessions.count)
        for (i, sess) in sessions.enumerated() {
            map[sess.id] = i
        }
        sessionIndexById = map
        sessionIndexCacheRev = sessions.count
        return map[sessionId]
    }

    private static func isPureStreamingChunkDelta(_ delta: WireDeltaPatch) -> Bool {
        delta.kind == "messageChunk"
            || delta.kind == "thinkingChunk"
            || delta.kind == "botThinkingChunk"
            || delta.kind == "botBubbleChunk"
    }

    func applyRemoteDelta(_ delta: WireDeltaPatch) {
        applyRemoteDeltas([delta])
    }

    func applyRemoteDeltas(_ deltas: [WireDeltaPatch]) {
        guard !deltas.isEmpty else { return }
        let allPureStreaming = deltas.allSatisfy(Self.isPureStreamingChunkDelta)
        var markReadSessionIds: [String] = []
        var markReadBotParams: [BotMarkReadRPCParams] = []
        var latestProviderConfigs: [String: ProviderUserConfig]? = nil
        var pendingArtworksList: [WireStudioArtwork]? = nil
        var pendingMergedArtworks: [WireStudioArtwork] = []
        var pendingDeletedArtworkIds: [String] = []
        var latestHostInfo: WireHostInfo? = nil
        var pendingDesktopHapticCues: [MiloDesktopHaptics.Cue] = []

        let appActiveNow = isAppActive
        commit({ s in
            let isChatForeground = s.activeDockId == SeedData.coreChatId && s.chatSubPage == .CHAT && s.viewingProjectId == nil
            func isActivelyViewedIn(_ state: AppState, _ sid: String) -> Bool {
                guard isChatForeground else { return false }
                if state.activeSessionId == sid { return true }
                let active = state.sessions.first { $0.id == state.activeSessionId && !$0.isArchived }
                return active?.parentSessionId == sid
            }
            func isActivelyViewedBotIn(_ state: AppState, _ cid: String) -> Bool {
                Self.isBotConversationActivelyViewed(in: state, cid, isAppActive: appActiveNow)
            }
            func isInterruptedStopText(_ text: String) -> Bool {
                let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
                return t == "_（已停止生成）_" || t == "_（已中断生成）_" || t == "_(Generation stopped)_" || t == "_(Interrupted)_"
            }
            @MainActor
            func applyIncomingSession(_ ws: WireChatSession) {
                var dom = ws.toDomain()
                if let idx = s.sessions.firstIndex(where: { $0.id == dom.id }) {
                    let prevSess = s.sessions[idx]
                    dom = Self.preservingSessionAttachments(dom, existing: prevSess)
                    dom.draftText = prevSess.draftText
                    if dom.stagedAttachments.isEmpty && !prevSess.stagedAttachments.isEmpty {
                        dom.stagedAttachments = prevSess.stagedAttachments
                    }
                    Self.sanitizeSessionReplayDuplicates(&dom)
                    let viewed = isActivelyViewedIn(s, dom.id)
                    let parentViewed = dom.parentSessionId.map { isActivelyViewedIn(s, $0) } ?? false
                    let clearReview = viewed && dom.id == s.activeSessionId && dom.parentSessionId != nil && dom.subagentStatus == .NEEDS_REVIEW
                    let clearUnread = dom.hasUnreadCompletion && (viewed || (parentViewed && dom.subagentStatus == .FAILED))
                    if clearUnread || clearReview {
                        if clearUnread { dom.hasUnreadCompletion = false }
                        if clearReview { dom.subagentStatus = .COMPLETED }
                        markReadSessionIds.append(dom.id)
                    }
                    if viewed && prevSess.isRunning && !dom.isRunning,
                       let tail = dom.messages.last(where: { !$0.isUser }),
                       !isInterruptedStopText(tail.text) {
                        let hadReasoning = !(tail.thinkingText ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            || tail.processSteps.contains(where: { !$0.isWarning })
                        let hasAnswer = !tail.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        if hadReasoning || hasAnswer {
                            pendingDesktopHapticCues.append(.turnComplete)
                        }
                    }
                    s.sessions[idx] = dom
                } else {
                    dom.draftText = ""
                    Self.sanitizeSessionReplayDuplicates(&dom)
                    let viewed = isActivelyViewedIn(s, dom.id)
                    let parentViewed = dom.parentSessionId.map { isActivelyViewedIn(s, $0) } ?? false
                    let clearReview = viewed && dom.id == s.activeSessionId && dom.parentSessionId != nil && dom.subagentStatus == .NEEDS_REVIEW
                    let clearUnread = dom.hasUnreadCompletion && (viewed || (parentViewed && dom.subagentStatus == .FAILED))
                    if clearUnread || clearReview {
                        if clearUnread { dom.hasUnreadCompletion = false }
                        if clearReview { dom.subagentStatus = .COMPLETED }
                        markReadSessionIds.append(dom.id)
                    }
                    s.sessions.insert(dom, at: 0)
                }
            }

            for delta in deltas {
                if delta.kind == "messageChunk",
                   let sid = delta.sessionId,
                   let mid = delta.messageId,
                   let chunkText = delta.textReplace ?? delta.textAppend,
                   delta.textReplace != nil || !chunkText.isEmpty,
                   let si = sessionIndex(for: sid, in: s.sessions) {
                    let targetIdx: Int? = if let last = s.sessions[si].messages.indices.last, s.sessions[si].messages[last].id == mid {
                        last
                    } else {
                        s.sessions[si].messages.lastIndex(where: { $0.id == mid })
                    }
                    if let mi = targetIdx {
                        let wasEmptyAnswer = s.sessions[si].messages[mi].text.allSatisfy(\.isWhitespace)
                        let hadReasoning = !(s.sessions[si].messages[mi].thinkingText ?? "").allSatisfy(\.isWhitespace)
                            || s.sessions[si].messages[mi].processSteps.contains(where: { !$0.isWarning })
                        if let replacement = delta.textReplace {
                            s.sessions[si].messages[mi].text = replacement
                        } else {
                            s.sessions[si].messages[mi].text += chunkText
                        }
                        s.sessions[si].updatedAt = "进行中"
                        if wasEmptyAnswer && hadReasoning
                            && !chunkText.allSatisfy(\.isWhitespace)
                            && isActivelyViewedIn(s, sid) {
                            pendingDesktopHapticCues.append(.reasoningToAnswer)
                        }
                    }
                    continue
                }

                if delta.kind == "thinkingChunk",
                   let sid = delta.sessionId,
                   let mid = delta.messageId,
                   let chunkText = delta.textReplace ?? delta.textAppend,
                   delta.textReplace != nil || !chunkText.isEmpty,
                   let si = sessionIndex(for: sid, in: s.sessions) {
                    if let last = s.sessions[si].messages.indices.last, s.sessions[si].messages[last].id == mid {
                        s.sessions[si].messages[last].thinkingText = delta.textReplace ?? ((s.sessions[si].messages[last].thinkingText ?? "") + chunkText)
                        s.sessions[si].updatedAt = "进行中"
                    } else if let mi = s.sessions[si].messages.lastIndex(where: { $0.id == mid }) {
                        s.sessions[si].messages[mi].thinkingText = delta.textReplace ?? ((s.sessions[si].messages[mi].thinkingText ?? "") + chunkText)
                        s.sessions[si].updatedAt = "进行中"
                    }
                    continue
                }

                if delta.kind == "sessionProcessStep",
                   let sid = delta.sessionId,
                   let mid = delta.messageId,
                   let step = delta.processStep,
                   let si = sessionIndex(for: sid, in: s.sessions) {
                    if let last = s.sessions[si].messages.indices.last, s.sessions[si].messages[last].id == mid {
                        Self.upsertProcessStep(&s.sessions[si].messages[last].processSteps, step: step)
                        s.sessions[si].updatedAt = "进行中"
                    } else if let mi = s.sessions[si].messages.lastIndex(where: { $0.id == mid }) {
                        Self.upsertProcessStep(&s.sessions[si].messages[mi].processSteps, step: step)
                        s.sessions[si].updatedAt = "进行中"
                    }
                    continue
                }

                if delta.kind == "sessionAttachment",
                   let sid = delta.sessionId,
                   let mid = delta.messageId,
                   let wireAtt = delta.attachment,
                   let si = sessionIndex(for: sid, in: s.sessions) {
                    let domainAtt = wireAtt.toDomain()
                    if let mi = s.sessions[si].messages.lastIndex(where: { $0.id == mid }) {
                        let exists = s.sessions[si].messages[mi].attachments.contains {
                            $0.id == domainAtt.id || ($0.remotePath != nil && $0.remotePath == domainAtt.remotePath)
                        }
                        if !exists {
                            s.sessions[si].messages[mi].attachments.append(domainAtt)
                        }
                        s.sessions[si].updatedAt = "进行中"
                    }
                    continue
                }

                if delta.kind == "botThinkingChunk",
                   let cid = delta.botConvId,
                   let bid = delta.bubbleId,
                   let chunkText = delta.textReplace ?? delta.textAppend,
                   delta.textReplace != nil || !chunkText.isEmpty {
                    if let ci = s.botConversations.firstIndex(where: { $0.id == cid }) {
                        mutateBotBubbleInPlace(in: &s.botConversations[ci], topicId: delta.topicId, sideChatId: delta.sideChatId, bubbleId: bid) { bubble in
                            bubble.thinkingText = delta.textReplace ?? ((bubble.thinkingText ?? "") + chunkText)
                        }
                    }
                    continue
                }

                if delta.kind == "botActivity",
                   let cid = delta.botConvId {
                    if let ci = s.botConversations.firstIndex(where: { $0.id == cid }) {
                        if let liveStatus = delta.liveStatusText {
                            s.botConversations[ci].liveStatusText = liveStatus.isEmpty ? nil : liveStatus
                        }
                        if let liveEmoji = delta.liveEmoji {
                            s.botConversations[ci].liveEmoji = liveEmoji.isEmpty ? nil : liveEmoji
                        }
                        if let liveAction = delta.liveAction {
                            s.botConversations[ci].liveAction = liveAction.isEmpty ? nil : liveAction
                        }
                        if let liveEye = delta.liveEye {
                            s.botConversations[ci].liveEye = liveEye.isEmpty ? nil : liveEye
                        }
                        if let bid = delta.bubbleId, !bid.isEmpty {
                            let act = delta.activityLabel ?? ""
                            mutateBotBubbleInPlace(in: &s.botConversations[ci], topicId: delta.topicId, sideChatId: delta.sideChatId, bubbleId: bid) { bubble in
                                bubble.activityLabel = act.isEmpty ? nil : act
                            }
                        }
                    }
                    continue
                }

                if delta.kind == "botBubbleChunk",
                   let cid = delta.botConvId,
                   let bid = delta.bubbleId,
                   let chunkText = delta.textReplace ?? delta.textAppend,
                   delta.textReplace != nil || !chunkText.isEmpty {
                    if let ci = s.botConversations.firstIndex(where: { $0.id == cid }) {
                        let viewedBot = !s.botConversations[ci].isMuted && Self.isBotConversationScopeActivelyViewed(
                            in: s, cid, topicId: delta.topicId ?? "", sideChatId: delta.sideChatId ?? "", isAppActive: appActiveNow
                        )
                        let hasChunkContent = !chunkText.allSatisfy(\.isWhitespace)
                        var transitionedFromReasoning = false
                        mutateBotBubbleInPlace(in: &s.botConversations[ci], topicId: delta.topicId, sideChatId: delta.sideChatId, bubbleId: bid) { bubble in
                            let wasEmptyAnswer = bubble.text.allSatisfy(\.isWhitespace)
                            let hadReasoning = !(bubble.thinkingText ?? "").allSatisfy(\.isWhitespace)
                                || bubble.processSteps.contains(where: { !$0.isWarning })
                            if let replacement = delta.textReplace {
                                bubble.text = replacement
                            } else {
                                bubble.text += chunkText
                            }
                            if bubble.activityLabel != nil { bubble.activityLabel = nil }
                            if viewedBot && wasEmptyAnswer && hadReasoning && hasChunkContent {
                                transitionedFromReasoning = true
                            }
                        }
                        if transitionedFromReasoning {
                            pendingDesktopHapticCues.append(.reasoningToAnswer)
                        }
                    }
                    continue
                }

                if delta.kind == "botProcessStep",
                   let cid = delta.botConvId,
                   let bid = delta.bubbleId,
                   let step = delta.processStep {
                    if let ci = s.botConversations.firstIndex(where: { $0.id == cid }) {
                        mutateBotBubbleInPlace(in: &s.botConversations[ci], topicId: delta.topicId, sideChatId: delta.sideChatId, bubbleId: bid) { bubble in
                            Self.upsertProcessStep(&bubble.processSteps, step: step)
                        }
                    }
                    continue
                }

                if delta.kind == "botBubbleAttachment",
                   let cid = delta.botConvId,
                   let bid = delta.bubbleId,
                   let wireAtt = delta.attachment {
                    let domainAtt = wireAtt.toDomain()
                    if let ci = s.botConversations.firstIndex(where: { $0.id == cid }) {
                        mutateBotBubbleInPlace(in: &s.botConversations[ci], topicId: delta.topicId, sideChatId: delta.sideChatId, bubbleId: bid) { bubble in
                            let exists = bubble.attachments.contains {
                                $0.id == domainAtt.id || ($0.remotePath != nil && $0.remotePath == domainAtt.remotePath)
                            }
                            if !exists {
                                bubble.attachments.append(domainAtt)
                            }
                        }
                    }
                    continue
                }

                if let cfgs = delta.providerConfigs {
                    latestProviderConfigs = cfgs
                }
                if let pls = delta.plugins, !pls.isEmpty {
                    s.plugins = pls
                }
                if let st = delta.settings {
                    applyRemoteSettings(st, into: &s)
                    _ = syncUntouchedBlankSessionsToDefaults(into: &s)
                }
                var hadSessionUpdate = false
                if let ws = delta.session {
                    applyIncomingSession(ws)
                    hadSessionUpdate = true
                    sessionIndexCacheRev = -1
                }
                if let list = delta.sessions, !list.isEmpty {
                    for ws in list {
                        applyIncomingSession(ws)
                    }
                    hadSessionUpdate = true
                    sessionIndexCacheRev = -1
                }
                if hadSessionUpdate {
                    reconcileViewedArchive(in: &s)
                    let activeAllowed = s.sessions.contains(where: {
                        $0.id == s.activeSessionId && (!$0.isArchived || $0.id == self.explicitlyViewingArchivedSessionId)
                    })
                    if !activeAllowed {
                        let activeParentId = s.sessions.first(where: { $0.id == s.activeSessionId })?.parentSessionId
                        let fallback = activeParentId.flatMap { pid in s.sessions.first { $0.id == pid && !$0.isArchived } }
                            ?? s.sessions.first { !$0.isArchived && $0.parentSessionId == nil }
                            ?? s.sessions.first { !$0.isArchived }
                            ?? s.sessions.first
                        if let fallback {
                            s.activeSessionId = fallback.id
                        }
                        explicitlyViewingArchivedSessionId = nil
                    }
                }
                if let delSid = delta.deletedSessionId, !delSid.isEmpty {
                    s.sessions.removeAll { $0.id == delSid || ($0.parentSessionId == delSid && !$0.isLocked) }
                    for i in s.sessions.indices where s.sessions[i].parentSessionId == delSid {
                        s.sessions[i].parentSessionId = nil
                    }
                    if s.activeSessionId == delSid || !s.sessions.contains(where: { $0.id == s.activeSessionId }) {
                        s.activeSessionId = s.sessions.first { !$0.isArchived && $0.parentSessionId == nil }?.id
                            ?? s.sessions.first?.id
                            ?? ""
                    }
                    sessionIndexCacheRev = -1
                }
                if let wp = delta.project {
                    let dom = wp.toDomain()
                    if let idx = s.projects.firstIndex(where: { $0.id == dom.id }) {
                        s.projects[idx] = dom
                    } else {
                        s.projects.insert(dom, at: 0)
                    }
                    Self.syncProjectPinnableTiles(in: &s)
                }
                if let delPid = delta.deletedProjectId, !delPid.isEmpty {
                    s.projects.removeAll { $0.id == delPid }
                    s.projectDrafts.removeValue(forKey: delPid)
                    s.projectAttachments.removeValue(forKey: delPid)
                    s.pinnableTiles.removeAll { $0.kind == .PROJECT && $0.targetId == delPid }
                    s.dockItems.removeAll { $0.kind == .PINNED_PROJECT && $0.targetId == delPid }
                    if s.activeDockId == "dock_\(delPid)" { s.activeDockId = SeedData.coreChatId }
                    if s.viewingProjectId == delPid {
                        s.viewingProjectId = nil
                        if s.chatSubPage == .PROJECT_OVERVIEW { s.chatSubPage = .CHAT }
                    }
                    if s.settingsEditingProjectId == delPid {
                        s.settingsEditingProjectId = nil
                    }
                }
                if let wb = delta.bot {
                    let dom = wb.toDomain()
                    if let idx = s.bots.firstIndex(where: { $0.id == dom.id }) {
                        s.bots[idx] = dom
                    } else {
                        s.bots.insert(dom, at: 0)
                    }
                }
                if let delBid = delta.deletedBotId, !delBid.isEmpty {
                    s.bots.removeAll { $0.id == delBid }
                    if s.viewingBotProfileId == delBid {
                        s.viewingBotProfileId = nil
                        if s.botViewMode == .PROFILE { s.botViewMode = .CHAT }
                    }
                }
                if let wbc = delta.botConv {
                    var dom = wbc.toDomain()
                    if let idx = s.botConversations.firstIndex(where: { $0.id == dom.id }) {
                        let prev = s.botConversations[idx]
                        dom = Self.preservingBotConvAttachments(dom, existing: prev)
                        dom = Self.preservingLiveBotBubbleTimestamps(dom, existing: prev)
                        dom = Self.preservingBotConvDrafts(dom, existing: prev)
                        dom = self.reconcileIncomingBotConversation(dom, in: s, markReadOut: &markReadBotParams)
                        if !dom.isMuted && isActivelyViewedBotIn(s, dom.id),
                           dom.activeTopicId == prev.activeTopicId, dom.activeSideChatId == prev.activeSideChatId {
                            let before = self.activeMessages(of: prev)
                            let after = self.activeMessages(of: dom)
                            if MiloDesktopHaptics.hasNewBotReaction(previous: before, current: after) {
                                pendingDesktopHapticCues.append(.reaction)
                            }
                            if prev.runState == .RUNNING && dom.runState != .RUNNING {
                                let replyingIds = Set(before.filter { !$0.isFromUser && $0.deliveryStatus == .REPLYING }.map(\.id))
                                if after.contains(where: { replyingIds.contains($0.id) && $0.deliveryStatus == .REPLIED && !isInterruptedStopText($0.text) }) {
                                    pendingDesktopHapticCues.append(.turnComplete)
                                }
                            }
                        }
                        s.botConversations[idx] = dom
                    } else {
                        dom = Self.preservingBotConvDrafts(dom, existing: nil)
                        dom = self.reconcileIncomingBotConversation(dom, in: s, markReadOut: &markReadBotParams)
                        s.botConversations.insert(dom, at: 0)
                    }
                }
                if let delCid = delta.deletedBotConvId, !delCid.isEmpty {
                    s.botConversations.removeAll { $0.id == delCid }
                    self.clearBotConvReadWatermark(delCid)
                    if s.activeBotConversationId == delCid {
                        s.activeBotConversationId = s.botConversations.first?.id
                    }
                }
                if let wt = delta.scheduledTask {
                    let dom = wt.toDomain()
                    if let idx = s.scheduledTasks.firstIndex(where: { $0.id == dom.id }) {
                        s.scheduledTasks[idx] = dom
                    } else {
                        s.scheduledTasks.insert(dom, at: 0)
                    }
                }
                if let delTid = delta.deletedTaskId, !delTid.isEmpty {
                    s.scheduledTasks.removeAll { $0.id == delTid }
                }
                if let subs = delta.providerSubscriptions {
                    s.providerSubscriptions = subs.map { $0.toDomain() }
                }
                if let mc = delta.modelCatalog, !mc.isEmpty {
                    applyLiveModelCatalog(mc.map { $0.toDomain() }, into: &s)
                }
                if selectedRemoteHostId == nil,
                   (loadedWorkspaceHostId == nil || localHostId == nil || loadedWorkspaceHostId == localHostId),
                   let hosts = delta.connectedHosts,
                   let devices = workspaceDevices(from: hosts, serverId: "", currentDevices: s.connectedDevices) {
                    s.connectedDevices = devices
                }
                if let q = delta.quota {
                    s.quota = q
                }
                if let remoteArts = delta.studioArtworks {
                    pendingArtworksList = remoteArts
                }
                if let art = delta.studioArtwork {
                    pendingMergedArtworks.append(art)
                }
                if let delArtId = delta.deletedArtworkId, !delArtId.isEmpty {
                    pendingDeletedArtworkIds.append(delArtId)
                }
                if let hi = delta.hostInfo {
                    latestHostInfo = hi
                }
            }
        }, persist: !allPureStreaming, syncBadge: !allPureStreaming, skipDerivedInvalidation: allPureStreaming)

        if let cue = MiloDesktopHaptics.preferredCue(in: pendingDesktopHapticCues) {
            MiloDesktopHaptics.emit(cue)
        }

        guard !allPureStreaming else { return }

        if let cfgs = latestProviderConfigs {
            providerConfigs = cfgs
        }
        if let remoteArts = pendingArtworksList {
            replaceRemoteStudioArtworks(remoteArts)
        }
        for art in pendingMergedArtworks {
            mergeRemoteStudioArtwork(art)
        }
        if !pendingDeletedArtworkIds.isEmpty {
            let delSet = Set(pendingDeletedArtworkIds)
            studioArtworks.removeAll { delSet.contains($0.id) }
        }
        if !markReadSessionIds.isEmpty && daemonClient.isConnected {
            struct MarkReadParams: Encodable, Sendable { let sessionId: String }
            for sid in markReadSessionIds {
                daemonClient.fireRPC(method: "session.markRead", params: MarkReadParams(sessionId: sid))
            }
        }
        for mr in markReadBotParams {
            sendBotConvMarkRead(
                mr.conversationId,
                topicId: mr.topicId,
                sideChatId: mr.sideChatId,
                clearAllScopes: mr.clearAllScopes
            )
        }
        flushPendingBotMarkReads()
        if let hi = latestHostInfo {
            applyHostInfo(hi)
        }
        tryFulfillPendingNotificationTarget()
    }

    internal static func inferNotificationTargetType(
        explicitType: String,
        kind: String,
        targetId: String,
        isGroup: Bool = false,
        topicId: String = "",
        sideChatId: String = "",
        in s: AppState
    ) -> String {
        let lower = explicitType.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if lower == "bot" || lower == "session" || lower == "device" {
            return lower
        }
        if kind == "deviceApprovalRequired" {
            return "device"
        }
        if isGroup || !topicId.isEmpty || !sideChatId.isEmpty
            || kind == "routine_alert" || kind == "proactive_spark" || kind == "proactive_status" {
            return "bot"
        }
        if !targetId.isEmpty {
            if s.botConversations.contains(where: { $0.id == targetId }) || targetId.hasPrefix("bconv_") {
                return "bot"
            }
            if s.sessions.contains(where: { $0.id == targetId }) {
                return "session"
            }
            return "session"
        }
        return ""
    }

    internal static func buildNotificationIdentifier(
        targetType: String,
        targetId: String,
        topicId: String = "",
        sideChatId: String = ""
    ) -> String {
        switch targetType {
        case "device":
            return "device:\(targetId.isEmpty ? "approval" : targetId)"
        case "bot":
            if !topicId.isEmpty {
                return "bot:\(targetId):topic:\(topicId)"
            }
            if !sideChatId.isEmpty {
                return "bot:\(targetId):side:\(sideChatId)"
            }
            return "bot:\(targetId):main"
        case "session":
            return "session:\(targetId)"
        default:
            return "milo:\(targetId.isEmpty ? "general" : targetId)"
        }
    }

    private static func stripRedundantSenderPrefix(_ body: String, senderName: String) -> String {
        let cleanSender = senderName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanSender.isEmpty else { return body }
        for sep in [": ", "：", ":"] {
            let prefix = cleanSender + sep
            if body.hasPrefix(prefix) {
                return String(body.dropFirst(prefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        return body
    }

    private static func matchesBotNotification(_ conv: BotConversation, senderId: String, kind: String) -> Bool {
        if conv.kind == .GROUP {
            return kind != "proactive_spark" && kind != "proactive_status" && kind != "routine_alert"
        }
        return senderId.isEmpty || senderId == conv.botId
    }

    @discardableResult
    public func openNotificationTarget(_ target: NotificationNavigationTarget) -> Bool {
        guard target.isNavigable else { return false }
        let resolvedType = Self.inferNotificationTargetType(
            explicitType: target.targetType,
            kind: target.kind,
            targetId: target.targetId,
            topicId: target.topicId,
            sideChatId: target.sideChatId,
            in: state
        )
        if resolvedType == "device" {
            pendingNotificationTarget = nil
            openSettings(.HOSTS)
            MiloSystemNotificationCenter.shared.removeDeliveredWithPrefix("device:")
            return true
        }
        if resolvedType == "bot" {
            // A sender may have several chats. Wait for the exact target at cold start.
            guard let conv = state.botConversations.first(where: { $0.id == target.targetId }) else {
                if pendingNotificationTarget != target {
                    pendingNotificationTarget = target
                    pendingNotificationTargetAt = Date()
                }
                return false
            }
            pendingNotificationTarget = nil
            guard Self.matchesBotNotification(conv, senderId: target.senderId, kind: target.kind) else { return false }
            commit { s in dismissCompetingSheets(in: &s) }
            openBotConversation(
                conv.id,
                targetTopicId: conv.kind == .GROUP && !target.topicId.isEmpty ? target.topicId : nil,
                highlightBubbleId: target.bubbleId.isEmpty ? nil : target.bubbleId,
                targetSideChatId: conv.kind != .GROUP && !target.sideChatId.isEmpty ? target.sideChatId : nil,
                forceScope: true
            )
            return true
        }
        if resolvedType == "session" {
            guard let sess = state.sessions.first(where: { $0.id == target.targetId }) else {
                pendingNotificationTarget = target
                pendingNotificationTargetAt = Date()
                return false
            }
            pendingNotificationTarget = nil
            commit { s in dismissCompetingSheets(in: &s) }
            selectSession(sess.id, allowArchived: true)
            MiloSystemNotificationCenter.shared.removeDeliveredWithPrefix("session:\(sess.id)")
            return true
        }
        return false
    }

    private func tryFulfillPendingNotificationTarget() {
        guard let pending = pendingNotificationTarget else { return }
        if Date().timeIntervalSince(pendingNotificationTargetAt) > 15 {
            pendingNotificationTarget = nil
            return
        }
        _ = openNotificationTarget(pending)
    }

    func handleRemoteNotify(_ note: WireNotifyEvent) {
        let noteTargetType = note.targetType ?? ""
        let noteSenderId = note.senderId ?? ""
        let noteSenderName = note.senderName ?? ""
        let noteSenderAvatarStyle = note.senderAvatarStyle ?? ""
        let noteSenderAvatarColor = note.senderAvatarColor ?? ""
        let noteConversationName = note.conversationName ?? ""
        let noteTopicId = note.topicId ?? ""
        let noteSideChatId = note.sideChatId ?? ""
        let noteBubbleId = note.bubbleId ?? ""
        let noteIsGroup = note.isGroup ?? false

        let toastText = NotificationTextSanitizer.formatToastMessage(title: note.title, body: note.body)
        let targetType = Self.inferNotificationTargetType(
            explicitType: noteTargetType,
            kind: note.kind,
            targetId: note.targetId,
            isGroup: noteIsGroup,
            topicId: noteTopicId,
            sideChatId: noteSideChatId,
            in: state
        )

        let matchedConv: BotConversation? = (targetType == "bot")
            ? state.botConversations.first(where: { $0.id == note.targetId })
            : nil
        if let matchedConv,
           !Self.matchesBotNotification(matchedConv, senderId: noteSenderId, kind: note.kind) { return }
        let matchedSession: ChatSession? = (targetType == "session" && !note.targetId.isEmpty)
            ? state.sessions.first(where: { $0.id == note.targetId })
            : nil

        let isImmediateSystemAlert = note.kind == "deviceApprovalRequired" || note.kind == "proactive_status"
        if !isImmediateSystemAlert {
            if matchedConv?.isMuted == true {
                return
            }
            if isAppActive {
                if targetType == "bot" {
                    let convId = matchedConv?.id ?? note.targetId
                    if !convId.isEmpty && Self.isBotConversationScopeActivelyViewed(
                        in: state,
                        convId,
                        topicId: noteTopicId,
                        sideChatId: noteSideChatId
                    ) {
                        return
                    }
                } else if targetType == "session" {
                    if !note.targetId.isEmpty && Self.isSessionActivelyViewed(in: state, note.targetId) {
                        return
                    }
                }
            }
            let allowed: Bool
            if note.kind == "approval_required" {
                allowed = state.notifyOnApprovalRequired
            } else if note.kind == "task_complete" || note.kind == "routine_alert" || note.kind == "proactive_spark" || note.kind == "subagent_complete" {
                allowed = state.notifyOnTaskComplete
            } else {
                allowed = false
            }
            if !allowed { return }
        }

        let cleanTitle = NotificationTextSanitizer.stripMarkdownForNotification(note.title)
        let cleanBody = NotificationTextSanitizer.stripMarkdownForNotification(note.body)
        let cleanWireSender = NotificationTextSanitizer.stripMarkdownForNotification(noteSenderName)
        let cleanWireConv = NotificationTextSanitizer.stripMarkdownForNotification(noteConversationName)

        let isGroup = noteIsGroup || matchedConv?.kind == .GROUP
        let speakerBot: BotContact? = {
            if !noteSenderId.isEmpty, let b = state.bots.first(where: { $0.id == noteSenderId }) {
                return b
            }
            if let conv = matchedConv, conv.kind != .GROUP {
                return state.bots.first(where: { $0.id == conv.botId })
            }
            return nil
        }()

        let resolvedTargetId: String = {
            if targetType == "bot" { return matchedConv?.id ?? note.targetId }
            return note.targetId
        }()
        let resolvedSenderId: String = !noteSenderId.isEmpty ? noteSenderId : (speakerBot?.id ?? "")

        let avatarStyle: BotAvatarStyle? = {
            if !noteSenderAvatarStyle.isEmpty, let parsed = BotAvatarStyle(rawValue: noteSenderAvatarStyle) {
                return parsed
            }
            return speakerBot?.avatarStyle
        }()
        let avatarColor: String? = !noteSenderAvatarColor.isEmpty ? noteSenderAvatarColor : speakerBot?.avatarColor

        let senderName: String
        let groupName: String
        let osTitle: String
        let osSubtitle: String
        let inAppTitle: String
        let displayBody: String
        let fallbackGlyph: String?

        switch targetType {
        case "bot":
            senderName = !cleanWireSender.isEmpty ? cleanWireSender : (speakerBot?.name ?? (!isGroup ? (matchedConv?.title ?? "") : ""))
            groupName = !cleanWireConv.isEmpty ? cleanWireConv : (isGroup ? (matchedConv?.title ?? "") : "")
            if isGroup {
                let strippedBody = Self.stripRedundantSenderPrefix(cleanBody, senderName: senderName)
                let finalBody = strippedBody.isEmpty ? cleanTitle : strippedBody
                osTitle = !groupName.isEmpty ? groupName : (!senderName.isEmpty ? senderName : cleanTitle)
                osSubtitle = (!senderName.isEmpty && senderName != osTitle) ? senderName : ""
                inAppTitle = (!groupName.isEmpty && !senderName.isEmpty && senderName != groupName)
                    ? "\(groupName) · \(senderName)"
                    : osTitle
                displayBody = finalBody
            } else {
                osTitle = !senderName.isEmpty ? senderName : (!cleanTitle.isEmpty ? cleanTitle : "Bot")
                if note.kind == "approval_required" {
                    osSubtitle = L("需要审批", "Approval required")
                } else if note.kind == "routine_alert" {
                    osSubtitle = L("定时提醒", "Routine alert")
                } else if note.kind == "proactive_spark" {
                    if let sep = cleanTitle.range(of: " · ") {
                        let tail = String(cleanTitle[sep.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
                        osSubtitle = tail.isEmpty ? L("主动消息", "Proactive") : MiloL10n.localize(tail)
                    } else {
                        osSubtitle = L("主动消息", "Proactive")
                    }
                } else {
                    osSubtitle = ""
                }
                inAppTitle = osSubtitle.isEmpty ? osTitle : "\(osTitle) · \(osSubtitle)"
                displayBody = cleanBody.isEmpty ? cleanTitle : cleanBody
            }
            fallbackGlyph = avatarStyle == nil ? String(osTitle.prefix(1)).uppercased() : nil
        case "session":
            senderName = !cleanWireSender.isEmpty ? cleanWireSender
                : (!cleanWireConv.isEmpty ? cleanWireConv : (matchedSession?.title ?? cleanTitle))
            groupName = ""
            osTitle = senderName.isEmpty ? L("会话", "Chat") : senderName
            if note.kind == "approval_required" {
                osSubtitle = L("需要审批", "Approval required")
            } else if note.kind == "subagent_complete" {
                osSubtitle = L("子代理已完成", "Subagent finished")
            } else {
                osSubtitle = ""
            }
            inAppTitle = osSubtitle.isEmpty ? osTitle : "\(osTitle) · \(osSubtitle)"
            displayBody = cleanBody.isEmpty ? cleanTitle : cleanBody
            fallbackGlyph = String(osTitle.prefix(1)).uppercased()
        case "device":
            senderName = !cleanWireSender.isEmpty ? cleanWireSender : cleanTitle
            groupName = ""
            osTitle = senderName.isEmpty ? L("新设备请求连接", "New device request") : senderName
            osSubtitle = L("设备连接审批", "Device pairing approval")
            inAppTitle = osTitle
            displayBody = cleanBody.isEmpty ? osSubtitle : cleanBody
            fallbackGlyph = "⌘"
        default:
            senderName = cleanTitle
            groupName = ""
            osTitle = cleanTitle.isEmpty ? "Milo" : cleanTitle
            osSubtitle = ""
            inAppTitle = osTitle
            displayBody = cleanBody.isEmpty ? cleanTitle : cleanBody
            fallbackGlyph = "M"
        }

        let navTarget = NotificationNavigationTarget(
            targetType: targetType,
            targetId: resolvedTargetId,
            topicId: noteTopicId,
            sideChatId: noteSideChatId,
            bubbleId: noteBubbleId,
            senderId: resolvedSenderId,
            kind: note.kind
        )
        let notifId = Self.buildNotificationIdentifier(
            targetType: targetType,
            targetId: resolvedTargetId,
            topicId: noteTopicId,
            sideChatId: noteSideChatId
        )

        if isAppActive {
            showNotificationToast(
                message: toastText,
                senderTitle: inAppTitle,
                detailBody: displayBody,
                avatarStyle: avatarStyle,
                avatarColor: avatarColor,
                fallbackGlyph: fallbackGlyph,
                target: navTarget.isNavigable ? navTarget : nil
            )
        } else {
            MiloSystemNotificationCenter.shared.post(
                identifier: notifId,
                title: osTitle,
                subtitle: osSubtitle,
                body: displayBody,
                target: navTarget
            )
        }
    }

    nonisolated internal static func normalizeWSURL(from raw: String) -> URL? {
        var sanitized = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while sanitized.count >= 2,
              ((sanitized.hasPrefix("\"") && sanitized.hasSuffix("\""))
               || (sanitized.hasPrefix("'") && sanitized.hasSuffix("'"))
               || (sanitized.hasPrefix("“") && sanitized.hasSuffix("”"))) {
            sanitized.removeFirst()
            sanitized.removeLast()
            sanitized = sanitized.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        sanitized = sanitized
            .replacingOccurrences(of: "：", with: ":")
            .replacingOccurrences(of: "。", with: ".")
            .replacingOccurrences(of: "．", with: ".")
            .replacingOccurrences(of: "／", with: "/")
            .replacingOccurrences(of: "［", with: "[")
            .replacingOccurrences(of: "］", with: "]")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !sanitized.isEmpty else { return nil }

        func isValidSingleLabel(_ host: String) -> Bool {
            guard !host.isEmpty, host.count <= 63,
                  !host.contains("."), !host.contains(":"), !host.contains("/"),
                  !host.hasPrefix("-"), !host.hasSuffix("-") else { return false }
            var hasLetter = false
            for scalar in host.unicodeScalars {
                let v = scalar.value
                if (65...90).contains(v) || (97...122).contains(v) {
                    hasLetter = true
                } else if (48...57).contains(v) || v == 45 {
                    continue
                } else {
                    return false
                }
            }
            return hasLetter
        }

        func isPrivateOrTailscale(_ rawHost: String) -> Bool {
            let h = rawHost.trimmingCharacters(in: CharacterSet(charactersIn: "[]")).lowercased()
            if h == "localhost" || h == "127.0.0.1" || h == "::1" || isValidSingleLabel(h) { return true }
            if h.hasSuffix(".local") || h.hasSuffix(".lan") || h.hasSuffix(".ts.net") || h.hasSuffix(".tailscale.net") {
                return true
            }
            let parts = h.split(separator: ".").compactMap { Int($0) }
            if parts.count == 4, parts.allSatisfy({ (0...255).contains($0) }) {
                if parts[0] == 10 || parts[0] == 127 { return true }
                if parts[0] == 192 && parts[1] == 168 { return true }
                if parts[0] == 172 && (16...31).contains(parts[1]) { return true }
                if parts[0] == 100 && (64...127).contains(parts[1]) { return true }
            }
            if h.contains(":") && (h.hasPrefix("fd") || h.hasPrefix("fc") || h.hasPrefix("fe80:")) {
                return true
            }
            return false
        }

        let lower = sanitized.lowercased()
        if lower.hasPrefix("ws://") || lower.hasPrefix("wss://") || lower.hasPrefix("http://") || lower.hasPrefix("https://") {
            let schemePrefix: String
            let rest: Substring
            if lower.hasPrefix("wss://") {
                schemePrefix = "wss://"
                rest = sanitized.dropFirst(6)
            } else if lower.hasPrefix("https://") {
                schemePrefix = "wss://"
                rest = sanitized.dropFirst(8)
            } else if lower.hasPrefix("ws://") {
                schemePrefix = "ws://"
                rest = sanitized.dropFirst(5)
            } else {
                schemePrefix = "ws://"
                rest = sanitized.dropFirst(7)
            }
            guard var comps = URLComponents(string: schemePrefix + rest), let host = comps.host, !host.isEmpty else {
                return nil
            }
            if comps.path.contains("/v1/relay/host") {
                comps.path = comps.path.replacingOccurrences(of: "/v1/relay/host", with: "/v1/relay/client")
            }
            if comps.scheme == "ws", comps.port == nil, !comps.path.lowercased().contains("/v1/relay/"), isPrivateOrTailscale(host) {
                comps.port = 8787
            }
            if comps.path.isEmpty || comps.path == "/" {
                comps.path = "/ws"
            }
            return comps.url
        }

        var hostPortRaw = sanitized
        while hostPortRaw.hasSuffix("/") { hostPortRaw.removeLast() }
        if hostPortRaw.lowercased().hasSuffix("/ws") {
            hostPortRaw = String(hostPortRaw.dropLast(3))
        }
        guard !hostPortRaw.isEmpty else { return nil }
        let colonCount = hostPortRaw.filter { $0 == ":" }.count
        if hostPortRaw.contains(".") || colonCount > 0 || hostPortRaw.lowercased() == "localhost" || isValidSingleLabel(hostPortRaw) {
            let withPort: String
            if hostPortRaw.hasPrefix("[") {
                withPort = hostPortRaw.contains("]:") ? hostPortRaw : "\(hostPortRaw):8787"
            } else if colonCount > 1 {
                withPort = "[\(hostPortRaw)]:8787"
            } else if colonCount == 1 {
                withPort = hostPortRaw
            } else {
                withPort = "\(hostPortRaw):8787"
            }
            return URL(string: "ws://\(withPort)/ws")
        }
        return nil
    }

    // MARK: - Production Host, Git, Script, Attachment & Studio Helpers

    private static func resolveLocalAttachmentFileURL(from rawUri: String?) -> URL? {
        guard let raw = rawUri?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
            return nil
        }
        if raw.hasPrefix("file://") {
            if let url = URL(string: raw), url.isFileURL, FileManager.default.fileExists(atPath: url.path) {
                return url
            }
            let stripped = String(raw.dropFirst("file://".count))
            let decoded = stripped.removingPercentEncoding ?? stripped
            if !decoded.isEmpty, FileManager.default.fileExists(atPath: decoded) {
                return URL(fileURLWithPath: decoded)
            }
        }
        if raw.hasPrefix("/") && !raw.hasPrefix("/v1/attachments/"),
           FileManager.default.fileExists(atPath: raw) {
            return URL(fileURLWithPath: raw)
        }
        let expanded = (raw as NSString).expandingTildeInPath
        if !expanded.contains("://") && FileManager.default.fileExists(atPath: expanded) {
            return URL(fileURLWithPath: expanded)
        }
        return nil
    }

    private static func isReadableLocalAttachmentURI(_ uriString: String?) -> Bool {
        resolveLocalAttachmentFileURL(from: uriString) != nil
    }

    private static func mergePreservedAttachmentMetadata(
        incoming: [ComposerAttachment],
        existingById: [String: ComposerAttachment]
    ) -> [ComposerAttachment] {
        incoming.map { att in
            var copy = att
            if copy.remotePath == nil,
               let raw = copy.uriString,
               (raw.contains("/v1/attachments/") || raw.contains("/.milo/uploads/")) {
                copy.remotePath = raw
            }
            if let prev = existingById[att.id] {
                if !isReadableLocalAttachmentURI(copy.uriString), isReadableLocalAttachmentURI(prev.uriString) {
                    copy.uriString = prev.uriString
                }
                if copy.remotePath == nil { copy.remotePath = prev.remotePath }
                if copy.mimeType == nil { copy.mimeType = prev.mimeType }
                if copy.sizeBytes == nil { copy.sizeBytes = prev.sizeBytes }
            }
            return copy
        }
    }

    private static func preservingSessionAttachments(_ incoming: ChatSession, existing: ChatSession?) -> ChatSession {
        guard let existing else { return incoming }
        var out = incoming
        var byId: [String: ComposerAttachment] = [:]
        for m in existing.messages {
            for a in m.attachments { byId[a.id] = a }
        }
        for a in existing.stagedAttachments { byId[a.id] = a }
        guard !byId.isEmpty else { return out }
        out.messages = out.messages.map { m in
            guard !m.attachments.isEmpty else { return m }
            var copy = m
            copy.attachments = mergePreservedAttachmentMetadata(incoming: m.attachments, existingById: byId)
            return copy
        }
        if !out.stagedAttachments.isEmpty {
            out.stagedAttachments = mergePreservedAttachmentMetadata(incoming: out.stagedAttachments, existingById: byId)
        }
        return out
    }

    private static func preservingLiveBotBubbleTimestamps(_ incoming: BotConversation, existing: BotConversation?) -> BotConversation {
        guard let existing else { return incoming }
        func mergeList(_ next: [BotChatBubble], prev: [BotChatBubble]?) -> [BotChatBubble] {
            guard let prev, !prev.isEmpty, !next.isEmpty else { return next }
            let byId = Dictionary(uniqueKeysWithValues: prev.map { ($0.id, $0) })
            return next.map { b in
                guard !b.isFromUser, b.deliveryStatus == .REPLYING,
                      let p = byId[b.id], p.deliveryStatus == .REPLYING, p.createdAtMs > 0 else {
                    return b
                }
                var copy = b
                copy.createdAtMs = p.createdAtMs
                return copy
            }
        }
        var out = incoming
        out.messages = mergeList(incoming.messages, prev: existing.messages)
        out.topics = incoming.topics.map { t in
            var tc = t
            tc.messages = mergeList(t.messages, prev: existing.topics.first(where: { $0.id == t.id })?.messages)
            return tc
        }
        out.sideChats = incoming.sideChats.map { sc in
            var scc = sc
            scc.messages = mergeList(sc.messages, prev: existing.sideChats.first(where: { $0.id == sc.id })?.messages)
            return scc
        }
        return out
    }

    private static func preservingBotConvAttachments(_ incoming: BotConversation, existing: BotConversation?) -> BotConversation {
        guard let existing else { return incoming }
        var out = incoming
        var byId: [String: ComposerAttachment] = [:]
        for b in existing.messages { for a in b.attachments { byId[a.id] = a } }
        for t in existing.topics { for b in t.messages { for a in b.attachments { byId[a.id] = a } } }
        for sc in existing.sideChats { for b in sc.messages { for a in b.attachments { byId[a.id] = a } } }
        guard !byId.isEmpty else { return out }
        out.messages = out.messages.map { b in
            guard !b.attachments.isEmpty else { return b }
            var c = b
            c.attachments = mergePreservedAttachmentMetadata(incoming: b.attachments, existingById: byId)
            return c
        }
        out.topics = out.topics.map { t in
            var tc = t
            tc.messages = t.messages.map { b in
                guard !b.attachments.isEmpty else { return b }
                var c = b
                c.attachments = mergePreservedAttachmentMetadata(incoming: b.attachments, existingById: byId)
                return c
            }
            return tc
        }
        out.sideChats = out.sideChats.map { sc in
            var scCopy = sc
            scCopy.messages = sc.messages.map { b in
                guard !b.attachments.isEmpty else { return b }
                var c = b
                c.attachments = mergePreservedAttachmentMetadata(incoming: b.attachments, existingById: byId)
                return c
            }
            return scCopy
        }
        return out
    }

    @MainActor
    private func applyUploadedAttachments(
        sessionId: String,
        messageId: String,
        uploaded: [ComposerAttachment]
    ) -> ChatSession? {
        if !uploaded.isEmpty {
            commit { s in
                guard let idx = s.sessions.firstIndex(where: { $0.id == sessionId }) else { return }
                if let mi = s.sessions[idx].messages.firstIndex(where: { $0.id == messageId }) {
                    s.sessions[idx].messages[mi].attachments = uploaded
                }
                if let qi = s.sessions[idx].queuedPrompts.firstIndex(where: { $0.bubbleId == messageId }) {
                    s.sessions[idx].queuedPrompts[qi].attachments = uploaded
                }
            }
        }
        return state.sessions.first(where: { $0.id == sessionId })
    }

    @MainActor
    private func applyUploadedAttachments(
        conversationId: String,
        bubbleId: String,
        uploaded: [ComposerAttachment]
    ) -> BotConversation? {
        if !uploaded.isEmpty {
            commit { s in
                guard let ci = s.botConversations.firstIndex(where: { $0.id == conversationId }) else { return }
                s.botConversations[ci] = updateActiveMessages(of: s.botConversations[ci]) { list in
                    list.map { b in
                        guard b.id == bubbleId else { return b }
                        var copy = b
                        copy.attachments = uploaded
                        return copy
                    }
                }
                for ti in s.botConversations[ci].topics.indices {
                    if let bi = s.botConversations[ci].topics[ti].messages.firstIndex(where: { $0.id == bubbleId }) {
                        s.botConversations[ci].topics[ti].messages[bi].attachments = uploaded
                    }
                }
                for sci in s.botConversations[ci].sideChats.indices {
                    if let bi = s.botConversations[ci].sideChats[sci].messages.firstIndex(where: { $0.id == bubbleId }) {
                        s.botConversations[ci].sideChats[sci].messages[bi].attachments = uploaded
                    }
                }
            }
        }
        return state.botConversations.first(where: { $0.id == conversationId })
    }

    public func hasUploadingAttachments(_ list: [ComposerAttachment]) -> Bool {
        list.contains { $0.uploadStatus == .preparing || $0.uploadStatus == .uploading }
    }

    public func hasFailedAttachments(_ list: [ComposerAttachment]) -> Bool {
        list.contains { $0.uploadStatus == .failed }
    }

    public func attachmentUploadSummaryLabel(_ list: [ComposerAttachment]) -> String? {
        let uploading = list.filter { $0.uploadStatus == .preparing || $0.uploadStatus == .uploading }
        if !uploading.isEmpty {
            let avg = uploading.reduce(0.0) { $0 + min(max($1.uploadProgress, 0), 1) } / Double(uploading.count)
            let pct = Int((avg * 100).rounded())
            return "上传中 \(pct)%"
        }
        if hasFailedAttachments(list) {
            return "有附件上传失败"
        }
        return nil
    }

    public func cancelStagedAttachmentUpload(attachmentId: String) {
        if let task = activeAttachmentUploadTasks.removeValue(forKey: attachmentId) {
            task.cancel()
        }
        if let uid = activeAttachmentUploadIDs.removeValue(forKey: attachmentId) {
            daemonClient.cancelAttachmentUpload(uploadID: uid)
        }
    }

    public func retryStagedAttachmentUpload(
        attachmentId: String,
        sessionId: String?,
        viewingProjId: String?,
        botScopeKey: String?
    ) {
        let target: ComposerAttachment?
        if let botScopeKey {
            target = botScopeAttachments[botScopeKey]?.first(where: { $0.id == attachmentId })
        } else if let viewingProjId {
            target = state.projectAttachments[viewingProjId]?.first(where: { $0.id == attachmentId })
        } else if let sessionId {
            target = state.sessions.first(where: { $0.id == sessionId })?.stagedAttachments.first(where: { $0.id == attachmentId })
        } else {
            target = nil
        }
        guard var att = target else { return }
        att.uploadStatus = .idle
        att.uploadProgress = 0
        att.uploadedBytes = 0
        att.uploadError = nil
        mutateStagedAttachment(attachmentId: attachmentId, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
            cur = att
        }
        startPreUploadIfNeeded(for: att, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey)
    }

    private func mutateStagedAttachment(
        attachmentId: String,
        sessionId: String?,
        viewingProjId: String?,
        botScopeKey: String?,
        transform: (inout ComposerAttachment) -> Void
    ) {
        if let botScopeKey {
            guard var list = botScopeAttachments[botScopeKey],
                  let idx = list.firstIndex(where: { $0.id == attachmentId }) else { return }
            transform(&list[idx])
            botScopeAttachments[botScopeKey] = list
            return
        }
        if let viewingProjId {
            commit { s in
                guard var list = s.projectAttachments[viewingProjId],
                      let idx = list.firstIndex(where: { $0.id == attachmentId }) else { return }
                transform(&list[idx])
                s.projectAttachments[viewingProjId] = list
            }
            return
        }
        if let sessionId {
            commit { s in
                guard let si = s.sessions.firstIndex(where: { $0.id == sessionId }),
                      let idx = s.sessions[si].stagedAttachments.firstIndex(where: { $0.id == attachmentId }) else { return }
                transform(&s.sessions[si].stagedAttachments[idx])
            }
        }
    }

    public func startPreUploadIfNeeded(
        for attachment: ComposerAttachment,
        sessionId: String?,
        viewingProjId: String?,
        botScopeKey: String?
    ) {
        guard (attachment.remotePath?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true) else {
            mutateStagedAttachment(attachmentId: attachment.id, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                cur.uploadStatus = .uploaded
                cur.uploadProgress = 1.0
                cur.uploadError = nil
            }
            return
        }
        guard activeAttachmentUploadTasks[attachment.id] == nil else { return }
        guard let fileURL = Self.resolveLocalAttachmentFileURL(from: attachment.uriString ?? attachment.remotePath) else {
            return
        }

        let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path)
        let fileSize = (attrs?[.size] as? NSNumber)?.int64Value ?? attachment.sizeBytes ?? 0
        if fileSize > MiloDaemonClient.maxAttachmentBytes {
            mutateStagedAttachment(attachmentId: attachment.id, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                cur.uploadStatus = .failed
                cur.uploadProgress = 0
                cur.uploadError = L("超过 512 MB 上限", "Exceeds 512 MB limit")
            }
            showToast(L("附件「\(attachment.name)」超过 512 MB 上限", "Attachment \"\(attachment.name)\" exceeds the 512 MB limit"))
            return
        }
        guard daemonClient.isConnected else {
            if !inMemory || liveDaemonURL != nil {
                mutateStagedAttachment(attachmentId: attachment.id, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                    cur.uploadStatus = .failed
                    cur.uploadProgress = 0
                    cur.uploadError = L("未连接宿主机", "Host disconnected")
                }
            }
            return
        }

        let hostKey = activeConnectedURLString ?? "local"
        let mtimeSec = Int64(((attrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0) * 1000)
        let cacheKey = "\(hostKey)::\(fileURL.path)::\(fileSize)::\(mtimeSec)"
        if let cached = attachmentUploadCache[cacheKey] {
            mutateStagedAttachment(attachmentId: attachment.id, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                cur.uriString = cached.localPath
                cur.remotePath = cached.downloadPath
                if cached.sizeBytes > 0 { cur.sizeBytes = cached.sizeBytes }
                if !cached.mimeType.isEmpty { cur.mimeType = cached.mimeType }
                cur.uploadStatus = .uploaded
                cur.uploadProgress = 1.0
                cur.uploadedBytes = cached.sizeBytes
                cur.uploadError = nil
            }
            return
        }

        let uploadID = "up_\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        activeAttachmentUploadIDs[attachment.id] = uploadID
        mutateStagedAttachment(attachmentId: attachment.id, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
            cur.uploadStatus = .uploading
            cur.uploadProgress = 0.02
            cur.uploadedBytes = 0
            cur.uploadError = nil
            cur.uploadId = uploadID
            if cur.sizeBytes == nil && fileSize > 0 { cur.sizeBytes = fileSize }
        }

        let attID = attachment.id
        let attName = attachment.name
        let attKind = attachment.kind.rawValue
        let workspace = workspaceConnectionGeneration
        let task = Task { @MainActor [weak self] in
            guard let self else { return }
            let lastEmit = OSAllocatedUnfairLock<Date>(initialState: .distantPast)
            let outcome = await self.daemonClient.uploadAttachmentWithProgress(
                fileURL: fileURL,
                name: attName,
                kind: attKind,
                uploadID: uploadID
            ) { [weak self] sent, total in
                let now = Date()
                let shouldEmit = lastEmit.withLock { prev -> Bool in
                    if sent >= total || now.timeIntervalSince(prev) >= 0.08 {
                        prev = now
                        return true
                    }
                    return false
                }
                guard shouldEmit else { return }
                let ratio = total > 0 ? min(1.0, max(0.02, Double(sent) / Double(total))) : 0.05
                Task { @MainActor [weak self] in
                    guard let self, self.workspaceConnectionGeneration == workspace,
                          self.activeAttachmentUploadIDs[attID] == uploadID else { return }
                    self.mutateStagedAttachment(attachmentId: attID, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                        guard cur.uploadStatus == .uploading || cur.uploadStatus == .preparing else { return }
                        cur.uploadProgress = ratio
                        cur.uploadedBytes = sent
                        if total > 0 && cur.sizeBytes == nil { cur.sizeBytes = total }
                    }
                }
            }
            guard self.activeAttachmentUploadIDs[attID] == uploadID else { return }
            self.activeAttachmentUploadTasks.removeValue(forKey: attID)
            self.activeAttachmentUploadIDs.removeValue(forKey: attID)
            guard self.workspaceConnectionGeneration == workspace else { return }
            switch outcome {
            case .success(let up):
                self.attachmentUploadCache[cacheKey] = CachedAttachmentUpload(
                    localPath: up.localPath,
                    downloadPath: up.downloadPath,
                    sizeBytes: up.sizeBytes,
                    mimeType: up.mimeType
                )
                self.mutateStagedAttachment(attachmentId: attID, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                    cur.uriString = up.localPath
                    cur.remotePath = up.downloadPath
                    if up.sizeBytes > 0 { cur.sizeBytes = up.sizeBytes }
                    if !up.mimeType.isEmpty { cur.mimeType = up.mimeType }
                    cur.uploadStatus = .uploaded
                    cur.uploadProgress = 1.0
                    cur.uploadedBytes = up.sizeBytes
                    cur.uploadError = nil
                }
            case .cancelled:
                break
            case .failure(let reason):
                self.mutateStagedAttachment(attachmentId: attID, sessionId: sessionId, viewingProjId: viewingProjId, botScopeKey: botScopeKey) { cur in
                    cur.uploadStatus = .failed
                    cur.uploadProgress = 0
                    cur.uploadError = reason
                }
                self.showToast(L("附件「\(attName)」上传失败：\(reason)", "Failed to upload \"\(attName)\": \(reason)"))
            }
        }
        activeAttachmentUploadTasks[attID] = task
    }

    public func uploadAttachmentsIfNeeded(_ attachments: [ComposerAttachment]) async -> [ComposerAttachment] {
        let workspace = workspaceConnectionGeneration
        var out: [ComposerAttachment] = []
        for att in attachments {
            guard workspaceConnectionGeneration == workspace else { return attachments }
            var enriched = att
            if let rp = enriched.remotePath?.trimmingCharacters(in: .whitespacesAndNewlines),
               !rp.isEmpty,
               rp.contains("/v1/attachments/") {
                enriched.uploadStatus = .uploaded
                enriched.uploadProgress = 1.0
                out.append(enriched)
                continue
            }
            guard let fileURL = Self.resolveLocalAttachmentFileURL(from: att.uriString ?? att.remotePath) else {
                out.append(enriched)
                continue
            }
            if enriched.sizeBytes == nil {
                enriched.sizeBytes = MiloAttachmentResolver.fileSize(for: fileURL)
            }
            if enriched.mimeType == nil {
                enriched.mimeType = MiloAttachmentResolver.mimeType(for: fileURL)
            }
            guard daemonClient.isConnected else {
                out.append(enriched)
                continue
            }
            let hostKey = activeConnectedURLString ?? "local"
            let attrs = try? FileManager.default.attributesOfItem(atPath: fileURL.path)
            let sizeVal = (attrs?[.size] as? NSNumber)?.int64Value ?? -1
            let mtimeSec = Int64(((attrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0) * 1000)
            let cacheKey = "\(hostKey)::\(fileURL.path)::\(sizeVal)::\(mtimeSec)"
            if let cached = attachmentUploadCache[cacheKey] {
                var copy = enriched
                copy.uriString = cached.localPath
                copy.remotePath = cached.downloadPath
                if copy.sizeBytes == nil && cached.sizeBytes > 0 { copy.sizeBytes = cached.sizeBytes }
                if (copy.mimeType?.isEmpty ?? true) && !cached.mimeType.isEmpty { copy.mimeType = cached.mimeType }
                copy.uploadStatus = .uploaded
                copy.uploadProgress = 1.0
                out.append(copy)
                continue
            }
            let uid = "up_\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
            switch await daemonClient.uploadAttachmentWithProgress(
                fileURL: fileURL,
                name: enriched.name,
                kind: enriched.kind.rawValue,
                uploadID: uid,
                onProgress: { _, _ in }
            ) {
            case .success(let up):
                let entry = CachedAttachmentUpload(
                    localPath: up.localPath,
                    downloadPath: up.downloadPath,
                    sizeBytes: up.sizeBytes,
                    mimeType: up.mimeType
                )
                attachmentUploadCache[cacheKey] = entry
                var copy = enriched
                copy.uriString = up.localPath
                copy.remotePath = up.downloadPath
                if up.sizeBytes > 0 { copy.sizeBytes = up.sizeBytes }
                if !up.mimeType.isEmpty { copy.mimeType = up.mimeType }
                copy.uploadStatus = .uploaded
                copy.uploadProgress = 1.0
                out.append(copy)
            case .cancelled:
                out.append(enriched)
            case .failure(let reason):
                showToast(L("附件「\(enriched.name)」上传失败：\(reason)", "Failed to upload \"\(enriched.name)\": \(reason)"))
                enriched.uploadStatus = .failed
                enriched.uploadError = reason
                out.append(enriched)
            }
        }
        return out
    }

    public func handleIncomingDeepLink(_ url: URL) {
        guard url.scheme?.lowercased() == "milo" else { return }
        // Only `milo://pair` carries pairing offers; ignore internal routes like `milo://notify/...`.
        guard url.host?.lowercased() == "pair" else { return }
        let raw = url.absoluteString
        guard let decoded = MiloDaemonClient.decodePairingOfferURI(raw, rejectExpired: false) else {
            showToast(L("无效的配对链接", "Invalid pairing link"))
            return
        }
        if decoded.isExpired {
            showToast(L("该配对链接已过期，请重新生成二维码", "Pairing link expired. Generate a new QR code."))
            return
        }
        pendingDeepLinkOfferURI = raw
        pendingDeepLinkOfferPayload = decoded
    }

    public func cancelPendingDeepLinkPair() {
        pendingDeepLinkOfferURI = nil
        pendingDeepLinkOfferPayload = nil
    }

    public func confirmPendingDeepLinkPair() {
        guard let uri = pendingDeepLinkOfferURI else { return }
        pendingDeepLinkOfferURI = nil
        pendingDeepLinkOfferPayload = nil
        Task { @MainActor [weak self] in
            guard let self else { return }
            let res = await self.pairWithRemoteHost(endpoint: uri)
            self.showToast(res.message)
        }
    }

    public func pairWithRemoteHost(endpoint: String, customName: String = "") async -> (ok: Bool, message: String) {
        let input = endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        let offer: WirePairingOfferPayload?
        let candidates: [String]
        if MiloDaemonClient.isPairingOfferInput(input) {
            guard let decoded = MiloDaemonClient.decodePairingOfferURI(input, rejectExpired: false) else {
                return (false, L("无效的连接链接", "Invalid pairing link"))
            }
            guard !decoded.isExpired else {
                return (false, L("连接链接已过期，请在目标电脑刷新二维码", "Pairing link expired. Refresh the QR code on the target computer."))
            }
            let cleanOt = (decoded.ot ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanPk = (decoded.pk ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !cleanOt.isEmpty && cleanPk.isEmpty {
                return (false, L("连接链接缺少目标电脑公钥（Fail-Closed）", "Pairing link missing target computer public key (Fail-Closed)"))
            }
            offer = decoded
            var rawList: [String] = []
            rawList.append(contentsOf: decoded.ep ?? [])
            rawList.append(contentsOf: decoded.ts ?? [])
            if let tu = decoded.tu?.trimmingCharacters(in: .whitespacesAndNewlines), !tu.isEmpty {
                rawList.append(tu)
            }
            if let ru = decoded.ru?.trimmingCharacters(in: .whitespacesAndNewlines), !ru.isEmpty {
                if let relayClientURL = MiloDaemonClient.buildRelayClientWSURL(rawRelayURL: ru, serverId: decoded.sid ?? "") {
                    rawList.append(relayClientURL.absoluteString)
                } else {
                    rawList.append(ru)
                }
            }
            var seenCandidates = Set<String>()
            candidates = rawList.filter { item in
                let key = item.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !key.isEmpty else { return false }
                return seenCandidates.insert(key).inserted
            }
        } else {
            offer = nil
            guard Self.normalizeWSURL(from: input) != nil else { return (false, L("无效主机地址", "Invalid host address")) }
            candidates = [input]
        }

        let localName = Host.current().localizedName ?? "Milo-Desktop"
        var lastError = L("目标电脑不可达，请检查地址与网络", "Target computer unreachable. Check address and network.")

        struct CandidateEndpoint: Sendable {
            let index: Int
            let wsURL: URL
            let httpBase: URL
        }
        let parsedCandidates: [CandidateEndpoint] = candidates.enumerated().compactMap { idx, candidate in
            guard let wsURL = Self.normalizeWSURL(from: candidate),
                  var components = URLComponents(url: wsURL, resolvingAgainstBaseURL: false),
                  components.host?.isEmpty == false else { return nil }
            components.scheme = wsURL.scheme == "wss" ? "https" : "http"
            components.path = ""
            components.query = nil
            guard let httpBase = components.url else { return nil }
            return CandidateEndpoint(index: idx, wsURL: wsURL, httpBase: httpBase)
        }

        // Parallelize candidate reachability probing when multiple endpoints exist (LAN + Tailscale + Tunnel)
        // so unreachable LAN IPs don't stall pairing for 15–20s sequentially. Skip direct HTTP probes for Relay WS URLs.
        let orderedCandidates: [CandidateEndpoint]
        if parsedCandidates.count > 1 {
            let client = self.daemonClient
            let reachable: [CandidateEndpoint] = await withTaskGroup(of: (CandidateEndpoint, Bool).self) { group in
                for ep in parsedCandidates where !MiloDaemonClient.isRelayWSURL(ep.wsURL) {
                    group.addTask {
                        let ok = await client.probeHealth(baseHTTP: ep.httpBase, timeoutSeconds: 2.0)
                        return (ep, ok)
                    }
                }
                var hits: [CandidateEndpoint] = []
                for await (ep, ok) in group {
                    if ok {
                        hits.append(ep)
                    }
                }
                return hits.sorted { $0.index < $1.index }
            }
            if !reachable.isEmpty {
                let hitIndices = Set(reachable.map(\.index))
                orderedCandidates = reachable + parsedCandidates.filter { !hitIndices.contains($0.index) }
            } else {
                orderedCandidates = parsedCandidates
            }
        } else {
            orderedCandidates = parsedCandidates
        }

        for ep in orderedCandidates {
            guard !Task.isCancelled else { return (false, L("已取消连接", "Connection cancelled")) }
            let wsURL = ep.wsURL
            let httpBase = ep.httpBase
            guard let exchange = await daemonClient.exchangePairOffer(
                baseHTTP: httpBase,
                wsURL: wsURL,
                offerToken: offer?.ot ?? "",
                deviceName: localName,
                expectedHostPubKey: offer?.pk,
                expectedServerId: offer?.sid
            ) else { continue }
            if exchange.isSecurityFailure == true {
                return (false, exchange.error ?? L("目标电脑安全校验失败（Fail-Closed）", "Host security verification failed (Fail-Closed)"))
            }
            var result = exchange
            if exchange.pendingApproval == true {
                let approval = await waitForHostApproval(
                    exchange,
                    at: httpBase,
                    wsURL: wsURL,
                    expectedHostPubKey: offer?.pk ?? exchange.hostPubKey,
                    expectedServerId: offer?.sid ?? exchange.serverId
                )
                guard let approved = approval.result else { return (false, approval.message) }
                result = approved
            }
            guard !Task.isCancelled else { return (false, L("已取消连接", "Connection cancelled")) }
            if result.isSecurityFailure == true {
                return (false, result.error ?? L("目标电脑安全校验失败（Fail-Closed）", "Host security verification failed (Fail-Closed)"))
            }
            guard result.ok == true else {
                lastError = result.error ?? lastError
                continue
            }
            guard let hostKey = result.hostPubKey, !hostKey.isEmpty,
                  let token = result.deviceToken, !token.isEmpty,
                  let serverId = result.serverId, !serverId.isEmpty else {
                return (false, L("目标电脑未返回完整的连接凭据", "Target computer did not return complete pairing credentials"))
            }
            if let expected = offer?.pk, !expected.isEmpty, expected != hostKey {
                return (false, L("目标电脑公钥与连接链接不匹配", "Target computer public key does not match pairing link"))
            }
            if let expectedSid = offer?.sid, !expectedSid.isEmpty, expectedSid != serverId {
                return (false, L("目标电脑标识与连接链接不匹配", "Target computer serverId does not match pairing link"))
            }
            guard serverId != localHostId else { return (false, L("这是当前 Mac，无需添加", "This is the current Mac — no need to add")) }
            let name = customName.trimmingCharacters(in: .whitespacesAndNewlines)
            let dev = addHostDevice(
                name: name.isEmpty ? (result.hostName ?? offer?.n ?? httpBase.host ?? L("远程电脑", "Remote Computer")) : name,
                endpoint: wsURL.absoluteString,
                osKind: HostOsKind(rawValue: result.osKind ?? offer?.os ?? "MACOS") ?? .MACOS,
                authToken: token,
                hostPubKey: hostKey,
                serverId: serverId
            )
            return (true, L("正在连接「\(dev.name)」…", "Connecting to \"\(dev.name)\"…"))
        }
        return (false, lastError)
    }

    private func waitForHostApproval(
        _ exchange: MiloDaemonClient.PairExchangeResult,
        at httpBase: URL,
        wsURL: URL,
        expectedHostPubKey: String?,
        expectedServerId: String?
    ) async -> (result: MiloDaemonClient.PairExchangeResult?, message: String) {
        guard let deviceId = exchange.deviceId, let approvalCode = exchange.approvalCode else {
            return (nil, L("目标电脑未返回审批信息", "Target computer did not return approval details"))
        }
        showToast(L("请在目标电脑上点击「允许」…", "Click \"Allow\" on the target computer…"))
        let deadline = ContinuousClock.now + .seconds(35)
        while ContinuousClock.now < deadline {
            do {
                try await Task.sleep(for: .milliseconds(800))
            } catch {
                return (nil, L("已取消连接", "Connection cancelled"))
            }
            guard let status = await daemonClient.pollPairApprovalStatus(
                baseHTTP: httpBase,
                wsURL: wsURL,
                deviceId: deviceId,
                approvalCode: approvalCode,
                expectedHostPubKey: expectedHostPubKey,
                expectedServerId: expectedServerId
            ) else { continue }
            if status.isSecurityFailure == true {
                return (nil, status.error ?? L("目标电脑安全校验失败（Fail-Closed）", "Host security verification failed (Fail-Closed)"))
            }
            if status.ok == true { return (status, "") }
            if status.status == "REVOKED" || status.status == "REJECTED" || status.status == "NOT_FOUND" {
                return (nil, L("目标电脑已拒绝或撤销此连接请求", "Connection request declined or revoked by target computer"))
            }
        }
        return (nil, L("等待目标电脑确认超时，请重试", "Timed out waiting for host confirmation. Please retry."))
    }

    public func approvePairedDevice(idOrCode: String) async -> Bool {
        guard daemonClient.isConnected else { return false }
        return await daemonClient.approvePairedDevice(idOrCode: idOrCode)
    }

    public func revokePairedDevice(deviceId: String) async -> Bool {
        guard daemonClient.isConnected else { return false }
        return await daemonClient.revokePairedDevice(deviceId: deviceId)
    }

    public func setRequireDeviceApproval(_ require: Bool) async -> Bool {
        guard daemonClient.isConnected else { return false }
        return await daemonClient.setRequireDeviceApproval(require)
    }

    public func startQuickTunnel() async -> (ok: Bool, status: String, publicWsUrl: String, error: String) {
        guard daemonClient.isConnected else { return (false, "error", "", "守护进程未连接") }
        return await daemonClient.startQuickTunnel()
    }

    public func stopTunnel() async -> Bool {
        guard daemonClient.isConnected else { return false }
        return await daemonClient.stopTunnel()
    }

    public func configureCustomTunnel(tunnelUrl: String) async -> (ok: Bool, publicWsUrl: String, error: String) {
        guard daemonClient.isConnected else { return (false, "", "守护进程未连接") }
        return await daemonClient.configureCustomTunnel(tunnelUrl: tunnelUrl)
    }

    public func refreshEmbeddedTailscaleStatus() async {
        guard daemonClient.isConnected else { return }
        if let st = await daemonClient.fetchEmbeddedTailscaleStatus() {
            embeddedTailscaleStatus = st
        }
    }

    public func startEmbeddedTailscale(
        controlUrl: String = "",
        authKey: String = "",
        hostname: String = "",
        interactive: Bool = true
    ) async -> (ok: Bool, status: MiloDaemonClient.EmbeddedTailscaleStatusPayload?, error: String) {
        guard daemonClient.isConnected else {
            return (false, nil, L("守护进程未连接", "Daemon disconnected"))
        }
        let res = await daemonClient.startEmbeddedTailscale(
            controlUrl: controlUrl,
            authKey: authKey,
            hostname: hostname,
            interactive: interactive
        )
        if let st = res.status {
            embeddedTailscaleStatus = st
        }
        return res
    }

    public func stopEmbeddedTailscale() async -> Bool {
        guard daemonClient.isConnected else { return false }
        if let st = await daemonClient.stopEmbeddedTailscale() {
            embeddedTailscaleStatus = st
            return true
        }
        return false
    }

    public func logoutEmbeddedTailscale() async -> Bool {
        guard daemonClient.isConnected else { return false }
        if let st = await daemonClient.logoutEmbeddedTailscale() {
            embeddedTailscaleStatus = st
            return true
        }
        return false
    }

    public func configureProvider(provider: String, apiKey: String?, baseUrl: String?, defaultModel: String?, customModels: [String], clearApiKey: Bool = false) async -> Bool {
        let res = await configureProviderDetailed(provider: provider, apiKey: apiKey, baseUrl: baseUrl, defaultModel: defaultModel, customModels: customModels, clearApiKey: clearApiKey)
        return res.ok
    }

    public func configureProviderDetailed(provider: String, apiKey: String?, baseUrl: String?, defaultModel: String?, customModels: [String], clearApiKey: Bool = false, enabled: Bool? = nil) async -> (ok: Bool, error: String?) {
        guard daemonClient.isConnected else { return (false, L("守护进程未连接", "Daemon disconnected")) }
        let res = await daemonClient.configureProviderDetailed(provider: provider, apiKey: apiKey, baseUrl: baseUrl, defaultModel: defaultModel, customModels: customModels, clearApiKey: clearApiKey, enabled: enabled)
        if res.ok { _ = refreshHostSubscriptions() }
        return res
    }

    public func checkProviderUpdate(provider: String) async -> ProviderUpdateCheckResult {
        guard daemonClient.isConnected else {
            return ProviderUpdateCheckResult(ok: false, provider: provider, currentVersion: "", latestVersion: "", updateStatus: "unchecked", error: L("守护进程未连接", "Daemon disconnected"))
        }
        let res = await daemonClient.checkProviderUpdate(provider: provider)
        if res.ok, let idx = state.providerSubscriptions.firstIndex(where: { $0.provider == provider }) {
            commit {
                $0.providerSubscriptions[idx].latestVersion = res.latestVersion
                $0.providerSubscriptions[idx].updateStatus = res.updateStatus
            }
        }
        return res
    }

    public func updateProviderCLI(provider: String) async -> (ok: Bool, previousVersion: String, currentVersion: String, error: String?) {
        guard daemonClient.isConnected else { return (false, "", "", L("守护进程未连接", "Daemon disconnected")) }
        let res = await daemonClient.updateProviderCLI(provider: provider)
        if res.ok { _ = refreshHostSubscriptions() }
        return res
    }

    public func runProviderAuthAction(provider: String, action: String) async -> ProviderAuthActionResult {
        guard daemonClient.isConnected else {
            return ProviderAuthActionResult(ok: false, provider: provider, action: action, started: false, authUrl: "", command: "", message: "", error: L("守护进程未连接", "Daemon disconnected"))
        }
        return await daemonClient.runProviderAuthAction(provider: provider, action: action)
    }

    public func fetchOpenCodeConfig() async -> OpenCodeModelConfig? {
        guard daemonClient.isConnected else { return nil }
        return await daemonClient.fetchOpenCodeConfig()
    }

    public func saveOpenCodeConfig(model: String, smallModel: String) async -> (ok: Bool, config: OpenCodeModelConfig?, error: String?) {
        guard daemonClient.isConnected else { return (false, nil, L("守护进程未连接", "Daemon disconnected")) }
        let res = await daemonClient.saveOpenCodeConfig(model: model, smallModel: smallModel)
        if res.ok { _ = refreshHostSubscriptions() }
        return res
    }

    public func configureRelay(relayUrl: String) async -> Bool {
        let clean = relayUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        liveRelayURL = clean
        guard daemonClient.isConnected else { return false }
        let ok = await daemonClient.configureRelay(relayUrl: clean)
        if ok {
            _ = await refreshPairingOffer(rotate: false)
        }
        return ok
    }

    public func execTerminal(projectId: String? = nil, sessionId: String? = nil, command: String) async -> (output: String, elapsedMs: Int64, exitCode: Int, error: String)? {
        guard daemonClient.isConnected else { return nil }
        let workdir = projectId.flatMap { pid in state.projects.first(where: { $0.id == pid })?.workspacePath }
        return await daemonClient.execTerminal(projectId: projectId, sessionId: sessionId, workdir: workdir, command: command)
    }

    public func refreshWorkspaceScripts(projectId: String) async {
        guard daemonClient.isConnected else { return }
        let workdir = state.projects.first(where: { $0.id == projectId })?.workspacePath
        let list = await daemonClient.listWorkspaceScripts(projectId: projectId, workdir: workdir)
        workspaceScripts[projectId] = list
    }

    public func startWorkspaceScript(projectId: String, scriptId: String) async -> (ok: Bool, pid: Int, error: String?) {
        guard daemonClient.isConnected else { return (false, 0, "守护进程未连接") }
        let res = await daemonClient.startWorkspaceScript(projectId: projectId, scriptId: scriptId)
        await refreshWorkspaceScripts(projectId: projectId)
        return res
    }

    public func stopWorkspaceScript(projectId: String, scriptId: String) async -> Bool {
        guard daemonClient.isConnected else { return false }
        let ok = await daemonClient.stopWorkspaceScript(projectId: projectId, scriptId: scriptId)
        await refreshWorkspaceScripts(projectId: projectId)
        return ok
    }

    public func refreshGitStatus(projectId: String) async {
        guard daemonClient.isConnected else { return }
        let workdir = state.projects.first(where: { $0.id == projectId })?.workspacePath
        if let st = await daemonClient.fetchGitStatus(projectId: projectId, workdir: workdir) {
            gitStatuses[projectId] = st
            commit { s in
                if let i = s.projects.firstIndex(where: { $0.id == projectId }) {
                    s.projects[i].branch = st.branch
                }
            }
        }
    }

    public func checkoutGitBranch(projectId: String, branch: String, create: Bool = false) async -> (ok: Bool, branch: String, error: String?) {
        guard daemonClient.isConnected else { return (false, branch, "守护进程未连接") }
        let workdir = state.projects.first(where: { $0.id == projectId })?.workspacePath
        let res = await daemonClient.checkoutGitBranch(projectId: projectId, branch: branch, create: create, workdir: workdir)
        if res.ok {
            await refreshGitStatus(projectId: projectId)
        }
        return res
    }

    public func commitGitChanges(projectId: String, message: String, push: Bool = false) async -> (ok: Bool, output: String, error: String?) {
        guard daemonClient.isConnected else { return (false, "", "守护进程未连接") }
        let workdir = state.projects.first(where: { $0.id == projectId })?.workspacePath
        let res = await daemonClient.commitGitChanges(projectId: projectId, message: message, push: push, workdir: workdir)
        if res.ok {
            await refreshGitStatus(projectId: projectId)
        }
        return res
    }

    public func fetchPullRequests(projectId: String) async {
        guard daemonClient.isConnected else { return }
        pullRequestsByProject[projectId] = await daemonClient.listPullRequests(projectId: projectId)
    }

    public func createPullRequest(projectId: String, title: String, body: String, base: String = "") async -> (ok: Bool, url: String, error: String?) {
        guard daemonClient.isConnected else { return (false, "", "守护进程未连接") }
        let res = await daemonClient.createPullRequest(projectId: projectId, title: title, body: body, base: base)
        if res.ok { await fetchPullRequests(projectId: projectId) }
        return res
    }

    public func fetchIssues(projectId: String) async {
        guard daemonClient.isConnected else { return }
        issuesByProject[projectId] = await daemonClient.listIssues(projectId: projectId)
    }

    public func mergeSubagentWorktree(_ subagentId: String) async -> (ok: Bool, summary: String, error: String?) {
        guard daemonClient.isConnected else { return (false, "", "守护进程未连接") }
        return await daemonClient.mergeSubagentWorktree(subagentSessionId: subagentId)
    }

    public func generateStudioImage(prompt: String, style: String, ratio: String, providerName: String = "") async -> (localPath: String, downloadPath: String, providerUsed: String, error: String)? {
        guard daemonClient.isConnected else { return nil }
        return await daemonClient.generateStudioImage(prompt: prompt, style: style, ratio: ratio, providerName: providerName)
    }

    public func runQuickLLM(task: String, input: String, targetLang: String = "", providerName: String = "", modelName: String = "") async -> (text: String, providerUsed: String, error: String)? {
        guard daemonClient.isConnected else { return nil }
        return await daemonClient.runQuickLLM(task: task, input: input, targetLang: targetLang, providerName: providerName, modelName: modelName)
    }

    public var isCurrentHostConnected: Bool { isDaemonConnected }

    public var hostLANEndpoints: [String] {
        if !liveHostLANEndpoints.isEmpty { return liveHostLANEndpoints }
        return daemonClient.currentHostInfo?.endpoints ?? []
    }

    public func executeHTTPProxy(method: String, url: String, headers: [String: String] = [:], body: String = "") async -> (status: Int, body: String, elapsedMs: Int64, error: String)? {
        if daemonClient.isConnected, let res = await daemonClient.executeHTTPProxy(method: method, url: url, headers: headers, body: body) {
            return res
        }
        guard let target = URL(string: url),
              let scheme = target.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            return (0, "", 0, "仅允许 http:// 或 https:// 地址")
        }
        let blockedHost = await Task.detached(priority: .utility) {
            MiloAttachmentResolver.isBlockedPublicDownloadHostResolved(target.host)
        }.value
        guard !blockedHost else {
            return (0, "", 0, "已拦截对本机或内网私有地址的请求")
        }
        var req = URLRequest(url: target)
        req.httpMethod = method
        req.timeoutInterval = 15
        req.httpShouldHandleCookies = false
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        if !body.isEmpty && method != "GET" && method != "HEAD" {
            req.httpBody = body.data(using: .utf8)
        }
        let start = Date()
        do {
            let (data, resp) = try await MiloSafePublicURLSession.shared.data(for: req)
            let ms = Int64(Date().timeIntervalSince(start) * 1000)
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 200
            let capped = data.count > 1_048_576 ? data.prefix(1_048_576) : data[...]
            let txt = String(data: capped, encoding: .utf8) ?? "<binary \(data.count) bytes>"
            return (code, txt, ms, "")
        } catch {
            let ms = Int64(Date().timeIntervalSince(start) * 1000)
            return (0, "", ms, error.localizedDescription)
        }
    }
}

private extension WireHostInfo {
    static var emptyFallback: WireHostInfo {
        let json = #"{"serverId":"","name":"","platform":"","osKind":"MACOS","listenAddr":"","port":8787,"endpoints":[]}"#
        return (try? JSONDecoder().decode(WireHostInfo.self, from: Data(json.utf8)))!
    }
}
