import Foundation

public enum DockItemKind: String, Codable, Sendable, CaseIterable {
    case CORE_CHAT
    case CORE_BOT
    case CORE_PANEL
    case PINNED_FEATURE
    case PINNED_PROJECT
    case PINNED_PANEL_SECTION
}

public enum AppIconName: String, Codable, Sendable, CaseIterable {
    case CHAT, BOT, PANEL, DRAWING, FOLDER, VOICE, CODE, GLOBE
    case SPARKLE, ZAP, EDIT, SEARCH, PLUGIN, CHECK, PLAN, USERS
    case NEW_CHAT, SETTINGS, CLOCK, FORK, TRASH, USAGE, MINI_PROGRAM
}

public struct DockBarItem: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var icon: AppIconName
    public var kind: DockItemKind
    public var accentColor: String
    public var targetId: String
    public var badgeCount: Int?

    public init(
        id: String,
        title: String,
        icon: AppIconName,
        kind: DockItemKind,
        accentColor: String,
        targetId: String,
        badgeCount: Int? = nil
    ) {
        self.id = id
        self.title = title
        self.icon = icon
        self.kind = kind
        self.accentColor = accentColor
        self.targetId = targetId
        self.badgeCount = badgeCount
    }
}

public enum BotSubTab: String, Codable, Sendable, CaseIterable {
    case MESSAGES, CONTACTS
}

public enum BotRoleKind: String, Codable, Sendable, CaseIterable {
    case SPECIALIST, DISPATCHER
}

public enum BotRunState: String, Codable, Sendable, CaseIterable {
    case IDLE
    case SCHEDULED_WATCH
    case RUNNING
    case QUESTION_PENDING
    case APPROVAL_PAUSED
    case TAKEOVER_REQUIRED
}

public enum BotListFilter: String, Codable, Sendable, CaseIterable {
    case ALL, BY_HOST, ACTION_NEEDED, GROUPS
}

public enum BotConvKind: String, Codable, Sendable, CaseIterable {
    case DIRECT, DISPATCHER, GROUP
}

public enum GroupDiscussionMode: String, Codable, Sendable, CaseIterable {
    case MENTION_ONLY, PARALLEL, ROUNDTABLE, BLIND_REVIEW
}

public enum BotDeliveryStatus: String, Codable, Sendable, CaseIterable {
    case SENDING, SENT, READ, QUEUED, REPLYING, REPLIED, INTERRUPTED, FAILED

    public init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .uppercased()
        self = BotDeliveryStatus(rawValue: raw) ?? .REPLIED
    }
}

public enum BotReplyRhythm: String, Codable, Sendable, CaseIterable {
    case EFFICIENT, NATURAL

    public var label: String {
        switch self {
        case .EFFICIENT: return L("高效直出", "Efficient")
        case .NATURAL: return L("自然队友", "Natural Teammate")
        }
    }

    public var hint: String {
        switch self {
        case .EFFICIENT: return L("依赖实时在场状态与轻量表情反馈，正文直截了当给出结果", "Rely on live presence & light reactions, keeping replies direct and concise")
        case .NATURAL: return L("复杂任务先给一句自然短承接，段落更轻盈，贴近真人队友沟通节奏", "Start complex tasks with a brief acknowledgment and write in lighter, conversational paragraphs")
        }
    }

    public init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .uppercased()
        self = BotReplyRhythm(rawValue: raw) ?? .EFFICIENT
    }
}

public struct BotBubbleReaction: Identifiable, Codable, Equatable, Sendable {
    public var id: String { "\(actorId)_\(emoji)" }
    public var emoji: String
    public var actorId: String
    public var isFromUser: Bool
    public var createdAtMs: Int64

    public init(emoji: String, actorId: String, isFromUser: Bool, createdAtMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) {
        self.emoji = emoji
        self.actorId = actorId
        self.isFromUser = isFromUser
        self.createdAtMs = createdAtMs
    }

    enum CodingKeys: String, CodingKey { case emoji, actorId, isFromUser, createdAtMs }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        emoji = try c.decodeIfPresent(String.self, forKey: .emoji) ?? ""
        actorId = try c.decodeIfPresent(String.self, forKey: .actorId) ?? ""
        isFromUser = try c.decodeIfPresent(Bool.self, forKey: .isFromUser) ?? false
        createdAtMs = try c.decodeIfPresent(Int64.self, forKey: .createdAtMs) ?? 0
    }
}

public enum ApprovalDecision: String, Codable, Sendable, CaseIterable {
    case PENDING, APPROVED, REJECTED
}

public enum BotTicketStatus: String, Codable, Sendable, CaseIterable {
    case QUEUED, RUNNING, WAITING_ACCEPTANCE, DONE, FAILED

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        let raw = (try? container.decode(String.self))?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() ?? ""
        self = BotTicketStatus(rawValue: raw) ?? .QUEUED
    }
}

public struct ProcessStepArg: Codable, Equatable, Hashable, Sendable {
    public var key: String
    public var value: String

    public init(key: String, value: String) {
        self.key = key
        self.value = value
    }
}

public struct BotProcessStep: Identifiable, Codable, Equatable, Sendable {
    public var uid: String?
    public var id: String { uid ?? "\(title)_\(command)_\(durationLabel)" }
    public var title: String
    public var command: String
    public var durationLabel: String
    public var outputLog: String
    public var isWarning: Bool
    public var status: String
    public var toolKind: String
    public var toolName: String
    public var target: String
    public var argsSummary: [ProcessStepArg]
    public var startedAtMs: Int64
    public var durationMs: Int64
    public var afterTextOffset: Int?

    enum CodingKeys: String, CodingKey {
        case uid, title, command, durationLabel, outputLog, isWarning
        case status, toolKind, toolName, target, argsSummary, startedAtMs, durationMs, afterTextOffset
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        uid = try c.decodeIfPresent(String.self, forKey: .uid)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        command = try c.decodeIfPresent(String.self, forKey: .command) ?? ""
        durationLabel = try c.decodeIfPresent(String.self, forKey: .durationLabel) ?? ""
        outputLog = try c.decodeIfPresent(String.self, forKey: .outputLog) ?? ""
        isWarning = try c.decodeIfPresent(Bool.self, forKey: .isWarning) ?? false
        status = try c.decodeIfPresent(String.self, forKey: .status) ?? ""
        toolKind = try c.decodeIfPresent(String.self, forKey: .toolKind) ?? ""
        toolName = try c.decodeIfPresent(String.self, forKey: .toolName) ?? ""
        target = try c.decodeIfPresent(String.self, forKey: .target) ?? ""
        argsSummary = try c.decodeIfPresent([ProcessStepArg].self, forKey: .argsSummary) ?? []
        startedAtMs = try c.decodeIfPresent(Int64.self, forKey: .startedAtMs) ?? 0
        durationMs = try c.decodeIfPresent(Int64.self, forKey: .durationMs) ?? 0
        afterTextOffset = try c.decodeIfPresent(Int.self, forKey: .afterTextOffset)
    }

    public init(
        title: String,
        command: String,
        durationLabel: String,
        outputLog: String,
        isWarning: Bool = false,
        uid: String? = UUID().uuidString,
        status: String = "",
        toolKind: String = "",
        toolName: String = "",
        target: String = "",
        argsSummary: [ProcessStepArg] = [],
        startedAtMs: Int64 = 0,
        durationMs: Int64 = 0,
        afterTextOffset: Int? = nil
    ) {
        self.uid = uid
        self.title = title
        self.command = command
        self.durationLabel = durationLabel
        self.outputLog = outputLog
        self.isWarning = isWarning
        self.status = status
        self.toolKind = toolKind
        self.toolName = toolName
        self.target = target
        self.argsSummary = argsSummary
        self.startedAtMs = startedAtMs
        self.durationMs = durationMs
        self.afterTextOffset = afterTextOffset
    }

    public static func == (lhs: BotProcessStep, rhs: BotProcessStep) -> Bool {
        lhs.title == rhs.title &&
        lhs.command == rhs.command &&
        lhs.durationLabel == rhs.durationLabel &&
        lhs.outputLog == rhs.outputLog &&
        lhs.isWarning == rhs.isWarning &&
        lhs.status == rhs.status &&
        lhs.toolKind == rhs.toolKind &&
        lhs.toolName == rhs.toolName &&
        lhs.target == rhs.target &&
        lhs.argsSummary == rhs.argsSummary &&
        lhs.startedAtMs == rhs.startedAtMs &&
        lhs.durationMs == rhs.durationMs &&
        lhs.afterTextOffset == rhs.afterTextOffset
    }
}

public struct BotApprovalCard: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var hostName: String
    public var commandPreview: String
    public var riskLabel: String
    public var decision: ApprovalDecision

    public init(
        id: String,
        title: String,
        hostName: String,
        commandPreview: String,
        riskLabel: String,
        decision: ApprovalDecision
    ) {
        self.id = id
        self.title = title
        self.hostName = hostName
        self.commandPreview = commandPreview
        self.riskLabel = riskLabel
        self.decision = decision
    }
}

public struct BotQuestionCard: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var question: String
    public var options: [String]
    public var selectedOption: String?

    enum CodingKeys: String, CodingKey {
        case id, question, options, selectedOption
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        question = try c.decodeIfPresent(String.self, forKey: .question) ?? ""
        options = try c.decodeIfPresent([String].self, forKey: .options) ?? []
        selectedOption = try c.decodeIfPresent(String.self, forKey: .selectedOption)
    }

    public init(
        id: String,
        question: String,
        options: [String],
        selectedOption: String? = nil
    ) {
        self.id = id
        self.question = question
        self.options = options
        self.selectedOption = selectedOption
    }
}

public struct BotDiffFile: Identifiable, Codable, Equatable, Sendable {
    public var uid: String?
    public var id: String { uid ?? path }
    public var path: String
    public var additions: Int
    public var deletions: Int
    public var diffSnippet: String

    public init(path: String, additions: Int, deletions: Int, diffSnippet: String, uid: String? = UUID().uuidString) {
        self.uid = uid
        self.path = path
        self.additions = additions
        self.deletions = deletions
        self.diffSnippet = diffSnippet
    }

    public static func == (lhs: BotDiffFile, rhs: BotDiffFile) -> Bool {
        lhs.path == rhs.path &&
        lhs.additions == rhs.additions &&
        lhs.deletions == rhs.deletions &&
        lhs.diffSnippet == rhs.diffSnippet
    }
}

public struct BotRunDiffCard: Codable, Equatable, Sendable {
    public var summary: String
    public var files: [BotDiffFile]

    enum CodingKeys: String, CodingKey {
        case summary, files
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        summary = try c.decodeIfPresent(String.self, forKey: .summary) ?? ""
        files = try c.decodeIfPresent([BotDiffFile].self, forKey: .files) ?? []
    }

    public init(summary: String, files: [BotDiffFile]) {
        self.summary = summary
        self.files = files
    }
}

public struct BotTakeoverCard: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var hostName: String
    public var detail: String
    public var isResolved: Bool
    public var kind: String?
    public var sessionId: String?
    public var pageUrl: String?
    public var pageTitle: String?
    public var viewportMode: String?
    public var viewportWidth: Int?
    public var viewportHeight: Int?
    public var previewBase64: String?

    enum CodingKeys: String, CodingKey {
        case id, title, hostName, detail, isResolved
        case kind, sessionId, pageUrl, pageTitle, viewportMode, viewportWidth, viewportHeight, previewBase64
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        hostName = try c.decodeIfPresent(String.self, forKey: .hostName) ?? ""
        detail = try c.decodeIfPresent(String.self, forKey: .detail) ?? ""
        isResolved = try c.decodeIfPresent(Bool.self, forKey: .isResolved) ?? false
        kind = try c.decodeIfPresent(String.self, forKey: .kind)
        sessionId = try c.decodeIfPresent(String.self, forKey: .sessionId)
        pageUrl = try c.decodeIfPresent(String.self, forKey: .pageUrl)
        pageTitle = try c.decodeIfPresent(String.self, forKey: .pageTitle)
        viewportMode = try c.decodeIfPresent(String.self, forKey: .viewportMode)
        viewportWidth = try c.decodeIfPresent(Int.self, forKey: .viewportWidth)
        viewportHeight = try c.decodeIfPresent(Int.self, forKey: .viewportHeight)
        previewBase64 = try c.decodeIfPresent(String.self, forKey: .previewBase64)
    }

    public init(
        id: String,
        title: String,
        hostName: String,
        detail: String,
        isResolved: Bool,
        kind: String? = nil,
        sessionId: String? = nil,
        pageUrl: String? = nil,
        pageTitle: String? = nil,
        viewportMode: String? = nil,
        viewportWidth: Int? = nil,
        viewportHeight: Int? = nil,
        previewBase64: String? = nil
    ) {
        self.id = id
        self.title = title
        self.hostName = hostName
        self.detail = detail
        self.isResolved = isResolved
        self.kind = kind
        self.sessionId = sessionId
        self.pageUrl = pageUrl
        self.pageTitle = pageTitle
        self.viewportMode = viewportMode
        self.viewportWidth = viewportWidth
        self.viewportHeight = viewportHeight
        self.previewBase64 = previewBase64
    }
}

public let miloRefContextOpenTag = "<milo_ref_context>"
public let miloRefContextCloseTag = "</milo_ref_context>"

public func stripMiloRefContext(_ raw: String) -> String {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    let steerPrefix = "[引导当前任务] "
    let hasSteer = trimmed.hasPrefix(steerPrefix)
    let rest = hasSteer
        ? String(trimmed.dropFirst(steerPrefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
        : trimmed
    guard rest.hasPrefix(miloRefContextOpenTag),
          let closeRange = rest.range(of: miloRefContextCloseTag) else {
        return raw
    }
    let after = String(rest[closeRange.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
    if hasSteer && !after.isEmpty && !after.hasPrefix(steerPrefix) {
        return steerPrefix + after
    }
    return after
}

public func isMiloVersionAtLeast(_ raw: String?, _ minMajor: Int, _ minMinor: Int, _ minPatch: Int) -> Bool {
    guard var clean = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !clean.isEmpty else {
        return false
    }
    if clean.hasPrefix("v") || clean.hasPrefix("V") {
        clean.removeFirst()
    }
    let nums = clean.split(whereSeparator: { $0 == "." || $0 == "-" }).prefix(3).compactMap { Int($0) }
    guard nums.count == 3 else { return false }
    if nums[0] != minMajor { return nums[0] > minMajor }
    if nums[1] != minMinor { return nums[1] > minMinor }
    return nums[2] >= minPatch
}

public struct BotReplyQuote: Codable, Equatable, Sendable {
    public var bubbleId: String
    public var senderName: String
    public var excerpt: String

    public init(bubbleId: String, senderName: String, excerpt: String) {
        self.bubbleId = bubbleId
        self.senderName = senderName
        self.excerpt = excerpt
    }
}

public struct BotForwardRecord: Codable, Equatable, Sendable {
    public var title: String
    public var lines: [String]

    enum CodingKeys: String, CodingKey {
        case title, lines
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        lines = try c.decodeIfPresent([String].self, forKey: .lines) ?? []
    }

    public init(title: String, lines: [String]) {
        self.title = title
        self.lines = lines
    }
}

public enum AttachmentKind: String, Codable, Sendable, CaseIterable {
    case IMAGE, FILE, VIDEO, CAMERA_PHOTO

    public var localizedLabel: String {
        switch self {
        case .IMAGE: return L("图片", "Image")
        case .FILE: return L("文件", "File")
        case .VIDEO: return L("视频", "Video")
        case .CAMERA_PHOTO: return L("拍照", "Photo")
        }
    }
}

public enum AttachmentUploadStatus: String, Codable, Sendable, Equatable {
    case idle
    case preparing
    case uploading
    case uploaded
    case failed
}

public struct ComposerAttachment: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var kind: AttachmentKind
    public var name: String
    public var uriString: String?
    public var remotePath: String?
    public var mimeType: String?
    public var sizeBytes: Int64?

    // Local-only runtime upload progress state (excluded from wire CodingKeys so JSON stays 100% compatible).
    public var uploadStatus: AttachmentUploadStatus = .idle
    public var uploadProgress: Double = 0
    public var uploadedBytes: Int64 = 0
    public var uploadError: String? = nil
    public var uploadId: String? = nil

    private enum CodingKeys: String, CodingKey {
        case id, kind, name, uriString, remotePath, mimeType, sizeBytes
    }

    public init(
        id: String,
        kind: AttachmentKind,
        name: String,
        uriString: String? = nil,
        remotePath: String? = nil,
        mimeType: String? = nil,
        sizeBytes: Int64? = nil,
        uploadStatus: AttachmentUploadStatus = .idle,
        uploadProgress: Double = 0,
        uploadedBytes: Int64 = 0,
        uploadError: String? = nil,
        uploadId: String? = nil
    ) {
        self.id = id
        self.kind = kind
        self.name = name
        self.uriString = uriString
        self.remotePath = remotePath
        self.mimeType = mimeType
        self.sizeBytes = sizeBytes
        self.uploadStatus = uploadStatus
        self.uploadProgress = uploadProgress
        self.uploadedBytes = uploadedBytes
        self.uploadError = uploadError
        self.uploadId = uploadId
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decode(String.self, forKey: .id)
        self.kind = try c.decode(AttachmentKind.self, forKey: .kind)
        self.name = try c.decode(String.self, forKey: .name)
        self.uriString = try c.decodeIfPresent(String.self, forKey: .uriString)
        self.remotePath = try c.decodeIfPresent(String.self, forKey: .remotePath)
        self.mimeType = try c.decodeIfPresent(String.self, forKey: .mimeType)
        self.sizeBytes = try c.decodeIfPresent(Int64.self, forKey: .sizeBytes)
        let hasRemote = (self.remotePath?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false)
        self.uploadStatus = hasRemote ? .uploaded : .idle
        self.uploadProgress = hasRemote ? 1.0 : 0.0
        self.uploadedBytes = hasRemote ? (self.sizeBytes ?? 0) : 0
        self.uploadError = nil
        self.uploadId = nil
    }

    public var formattedSizeLabel: String? {
        guard let sizeBytes, sizeBytes > 0 else { return nil }
        return ByteCountFormatter.string(fromByteCount: sizeBytes, countStyle: .file)
    }

    public var formattedUploadProgressLabel: String? {
        switch uploadStatus {
        case .preparing:
            return L("准备中…", "Preparing…")
        case .uploading:
            let safeProgress = uploadProgress.isFinite ? min(max(uploadProgress, 0), 1) : 0
            let pct = Int((safeProgress * 100).rounded())
            if let total = sizeBytes, total > 0, uploadedBytes > 0 {
                let sentStr = ByteCountFormatter.string(fromByteCount: min(uploadedBytes, total), countStyle: .file)
                let totStr = ByteCountFormatter.string(fromByteCount: total, countStyle: .file)
                return "\(pct)% · \(sentStr)/\(totStr)"
            }
            return L("上传中 \(pct)%", "Uploading \(pct)%")
        case .uploaded:
            return L("已上传", "Uploaded")
        case .failed:
            return uploadError.map(MiloL10n.localize) ?? L("上传失败", "Upload failed")
        case .idle:
            return nil
        }
    }

    public var inferredFileExtension: String {
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let ext = (trimmedName as NSString).pathExtension.trimmingCharacters(in: .whitespacesAndNewlines)
        if !ext.isEmpty && ext.count <= 8 && ext.allSatisfy({ $0.isLetter || $0.isNumber }) {
            return ext.uppercased()
        }
        for candidate in [remotePath, uriString].compactMap({ $0 }) {
            let clean = candidate.split(separator: "?").first.map(String.init) ?? candidate
            let uExt = (clean as NSString).pathExtension.trimmingCharacters(in: .whitespacesAndNewlines)
            if !uExt.isEmpty && uExt.count <= 8 && uExt.allSatisfy({ $0.isLetter || $0.isNumber }) {
                return uExt.uppercased()
            }
        }
        if let mime = mimeType?.lowercased() {
            if mime.contains("pdf") { return "PDF" }
            if mime.contains("png") { return "PNG" }
            if mime.contains("jpeg") || mime.contains("jpg") { return "JPG" }
            if mime.contains("mp4") { return "MP4" }
            if mime.contains("quicktime") { return "MOV" }
            if mime.contains("zip") { return "ZIP" }
        }
        return kind == .VIDEO ? "VIDEO" : (kind == .IMAGE || kind == .CAMERA_PHOTO ? "IMG" : "FILE")
    }
}

public struct BotQueuedPrompt: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var text: String
    public var createdAt: String
    public var isLockedDispatched: Bool
    public var bubbleId: String?
    public var topicId: String?
    public var sideChatId: String?
    public var attachments: [ComposerAttachment]
    public var replyQuote: BotReplyQuote?

    enum CodingKeys: String, CodingKey {
        case id, text, createdAt, isLockedDispatched, bubbleId, topicId, sideChatId, attachments, replyQuote
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt) ?? "刚刚"
        isLockedDispatched = try c.decodeIfPresent(Bool.self, forKey: .isLockedDispatched) ?? false
        bubbleId = try c.decodeIfPresent(String.self, forKey: .bubbleId)
        topicId = try c.decodeIfPresent(String.self, forKey: .topicId)
        sideChatId = try c.decodeIfPresent(String.self, forKey: .sideChatId)
        attachments = try c.decodeIfPresent([ComposerAttachment].self, forKey: .attachments) ?? []
        replyQuote = try c.decodeIfPresent(BotReplyQuote.self, forKey: .replyQuote)
    }

    public init(
        id: String,
        text: String,
        createdAt: String,
        isLockedDispatched: Bool = false,
        bubbleId: String? = nil,
        topicId: String? = nil,
        sideChatId: String? = nil,
        attachments: [ComposerAttachment] = [],
        replyQuote: BotReplyQuote? = nil
    ) {
        self.id = id
        self.text = text
        self.createdAt = createdAt
        self.isLockedDispatched = isLockedDispatched
        self.bubbleId = bubbleId
        self.topicId = topicId
        self.sideChatId = sideChatId
        self.attachments = attachments
        self.replyQuote = replyQuote
    }
}

public struct BotTicketItem: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var engineName: String
    public var status: BotTicketStatus
    public var summary: String

    enum CodingKeys: String, CodingKey {
        case id, title, engineName, status, summary
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        engineName = try c.decodeIfPresent(String.self, forKey: .engineName) ?? ""
        status = try c.decodeIfPresent(BotTicketStatus.self, forKey: .status) ?? .QUEUED
        summary = try c.decodeIfPresent(String.self, forKey: .summary) ?? ""
    }

    public init(id: String, title: String, engineName: String, status: BotTicketStatus, summary: String) {
        self.id = id
        self.title = title
        self.engineName = engineName
        self.status = status
        self.summary = summary
    }
}

public enum BotTimeFormat {
    private static let weekdayMap: [String: Int] = [
        "周日": 1, "星期日": 1,
        "周一": 2, "星期一": 2,
        "周二": 3, "星期二": 3,
        "周三": 4, "星期三": 4,
        "周四": 5, "星期四": 5,
        "周五": 6, "星期五": 6,
        "周六": 7, "星期六": 7
    ]

    private static let weekdayNamesZh = ["", "周日", "周一", "周二", "周三", "周四", "周五", "周六"]
    private static let weekdayNamesEn = ["", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]
    private static let monthNamesEn = ["", "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]

    public static func parseLabelToMillis(_ label: String, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Int64 {
        let trimmed = label.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || trimmed == "刚刚" || trimmed == "进行中" {
            return nowMs
        }
        let cal = Calendar.current
        let nowDate = Date(timeIntervalSince1970: TimeInterval(nowMs) / 1000.0)

        func parseTimePart(_ s: String) -> (Int, Int)? {
            let parts = s.split(separator: ":")
            guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]),
                  (0...23).contains(h), (0...59).contains(m) else { return nil }
            return (h, m)
        }

        if let (h, m) = parseTimePart(trimmed) {
            var comps = cal.dateComponents([.year, .month, .day], from: nowDate)
            comps.hour = h
            comps.minute = m
            comps.second = 0
            if let dt = cal.date(from: comps) {
                let adjusted = dt > nowDate ? (cal.date(byAdding: .day, value: -1, to: dt) ?? dt) : dt
                return Int64(adjusted.timeIntervalSince1970 * 1000)
            }
        }

        if trimmed.hasPrefix("昨天") {
            let rest = trimmed.dropFirst(2).trimmingCharacters(in: .whitespaces)
            let (h, m) = parseTimePart(rest) ?? (15, 0)
            if let yesterday = cal.date(byAdding: .day, value: -1, to: nowDate) {
                var comps = cal.dateComponents([.year, .month, .day], from: yesterday)
                comps.hour = h
                comps.minute = m
                comps.second = 0
                if let dt = cal.date(from: comps) {
                    return Int64(dt.timeIntervalSince1970 * 1000)
                }
            }
        }

        if trimmed.hasPrefix("前天") {
            let rest = trimmed.dropFirst(2).trimmingCharacters(in: .whitespaces)
            let (h, m) = parseTimePart(rest) ?? (15, 0)
            if let dayBefore = cal.date(byAdding: .day, value: -2, to: nowDate) {
                var comps = cal.dateComponents([.year, .month, .day], from: dayBefore)
                comps.hour = h
                comps.minute = m
                comps.second = 0
                if let dt = cal.date(from: comps) {
                    return Int64(dt.timeIntervalSince1970 * 1000)
                }
            }
        }

        if trimmed.hasSuffix("天前"),
           let days = Int(trimmed.dropLast(2).trimmingCharacters(in: .whitespaces)),
           days >= 0, days <= 365_000 {
            if let target = cal.date(byAdding: .day, value: -days, to: nowDate) {
                return Int64(target.timeIntervalSince1970 * 1000)
            }
        }

        for (prefix, targetWd) in weekdayMap where trimmed.hasPrefix(prefix) {
            let rest = trimmed.dropFirst(prefix.count).trimmingCharacters(in: .whitespaces)
            let (h, m) = parseTimePart(rest) ?? (14, 0)
            let curWd = cal.component(.weekday, from: nowDate)
            var diff = curWd - targetWd
            if diff <= 0 { diff += 7 }
            if let target = cal.date(byAdding: .day, value: -diff, to: nowDate) {
                var comps = cal.dateComponents([.year, .month, .day], from: target)
                comps.hour = h
                comps.minute = m
                comps.second = 0
                if let dt = cal.date(from: comps) {
                    return Int64(dt.timeIntervalSince1970 * 1000)
                }
            }
        }

        return nowMs
    }

    public static func needsSeparator(prevMs: Int64, currMs: Int64) -> Bool {
        if prevMs <= 0 || currMs <= 0 { return true }
        if currMs - prevMs >= 300_000 { return true }
        let cal = Calendar.current
        let d1 = Date(timeIntervalSince1970: TimeInterval(prevMs) / 1000.0)
        let d2 = Date(timeIntervalSince1970: TimeInterval(currMs) / 1000.0)
        return !cal.isDate(d1, inSameDayAs: d2)
    }

    public static func separatorLabel(timestampMs: Int64, fallback: String, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> String {
        guard timestampMs > 0 else { return MiloL10n.localize(fallback) }
        let cal = Calendar.current
        let date = Date(timeIntervalSince1970: TimeInterval(timestampMs) / 1000.0)
        let now = Date(timeIntervalSince1970: TimeInterval(nowMs) / 1000.0)

        let h = cal.component(.hour, from: date)
        let m = cal.component(.minute, from: date)
        let hm = String(format: "%02d:%02d", h, m)

        if cal.isDate(date, inSameDayAs: now) {
            return hm
        }
        if let yesterday = cal.date(byAdding: .day, value: -1, to: now),
           cal.isDate(date, inSameDayAs: yesterday) {
            return L("昨天 \(hm)", "Yesterday \(hm)")
        }
        let startOfDate = cal.startOfDay(for: date)
        let startOfNow = cal.startOfDay(for: now)
        let dayDiff = cal.dateComponents([.day], from: startOfDate, to: startOfNow).day ?? 999
        if dayDiff > 1 && dayDiff < 7 {
            let wd = cal.component(.weekday, from: date)
            let names = MiloL10n.isEnglish ? weekdayNamesEn : weekdayNamesZh
            let name = (1...7).contains(wd) ? names[wd] : ""
            if !name.isEmpty { return "\(name) \(hm)" }
        }
        let yDate = cal.component(.year, from: date)
        let yNow = cal.component(.year, from: now)
        let mo = cal.component(.month, from: date)
        let d = cal.component(.day, from: date)
        if MiloL10n.isEnglish {
            let moName = (1...12).contains(mo) ? monthNamesEn[mo] : "\(mo)"
            if yDate == yNow {
                return "\(moName) \(d), \(hm)"
            }
            return "\(moName) \(d), \(yDate) \(hm)"
        }
        if yDate == yNow {
            return "\(mo)月\(d)日 \(hm)"
        }
        return "\(yDate)年\(mo)月\(d)日 \(hm)"
    }

    private static let minValidEpochMs: Int64 = 1_577_836_800_000 // 2020-01-01T00:00:00Z
    private static let maxFutureSlackMs: Int64 = 7 * 86_400_000
    private static let oneMinuteMs: Int64 = 60_000
    private static let oneHourMs: Int64 = 3_600_000

    public static func isValidEpochMs(_ ms: Int64, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Bool {
        let upper = max(nowMs, minValidEpochMs) + maxFutureSlackMs
        return ms >= minValidEpochMs && ms <= upper
    }

    public static func extractEpochMsFromId(_ id: String, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Int64 {
        guard !id.isEmpty else { return 0 }
        let parts = id.split(separator: "_")
        for token in parts.reversed() {
            if token.count == 13 && token.allSatisfy({ $0 >= "0" && $0 <= "9" }),
               let parsed = Int64(token),
               isValidEpochMs(parsed, nowMs: nowMs) {
                return parsed
            }
        }
        return 0
    }

    private static let formatterLock = NSLock()
    private nonisolated(unsafe) static let isoFormatterFractional: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private nonisolated(unsafe) static let isoFormatterStandard: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        return f
    }()
    private static let posixDateFormats = [
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd",
    ]
    private nonisolated(unsafe) static var posixFormattersByTZ: [String: [DateFormatter]] = [:]

    private static func posixFormatters(for calendar: Calendar) -> [DateFormatter] {
        let key = "\(calendar.identifier)|\(calendar.timeZone.identifier)"
        if let cached = posixFormattersByTZ[key] {
            return cached
        }
        let locale = Locale(identifier: "en_US_POSIX")
        let built: [DateFormatter] = posixDateFormats.map { fmt in
            let df = DateFormatter()
            df.calendar = calendar
            df.timeZone = calendar.timeZone
            df.locale = locale
            df.dateFormat = fmt
            return df
        }
        if posixFormattersByTZ.count >= 8 {
            posixFormattersByTZ.removeAll(keepingCapacity: true)
        }
        posixFormattersByTZ[key] = built
        return built
    }

    public static func parseRawTimestampMs(
        _ raw: String,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> Int64 {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let first = trimmed.first, first >= "0" && first <= "9" else { return 0 }
        let byteCount = trimmed.utf8.count
        if byteCount == 13 && trimmed.utf8.allSatisfy({ $0 >= 0x30 && $0 <= 0x39 }),
           let ms = Int64(trimmed), isValidEpochMs(ms, nowMs: nowMs) {
            return ms
        }
        if byteCount == 10 && trimmed.utf8.allSatisfy({ $0 >= 0x30 && $0 <= 0x39 }),
           let sec = Int64(trimmed) {
            let ms = sec * 1000
            if isValidEpochMs(ms, nowMs: nowMs) { return ms }
        }
        // Skip expensive DateFormatter parsing for bare HH:mm or non-date strings.
        guard trimmed.utf8.contains(0x2D) || trimmed.utf8.contains(0x2F) else { return 0 }
        formatterLock.lock()
        defer { formatterLock.unlock() }
        func safeEpochMs(from dt: Date) -> Int64? {
            let secs = dt.timeIntervalSince1970
            guard secs.isFinite, secs >= 0, secs < 4_102_444_800.0 else { return nil }
            return Int64(secs * 1000.0)
        }
        if trimmed.utf8.contains(0x54) || trimmed.utf8.last == 0x5A {
            if let dt = isoFormatterFractional.date(from: trimmed), let ms = safeEpochMs(from: dt) {
                if isValidEpochMs(ms, nowMs: nowMs) { return ms }
            }
            if let dt = isoFormatterStandard.date(from: trimmed), let ms = safeEpochMs(from: dt) {
                if isValidEpochMs(ms, nowMs: nowMs) { return ms }
            }
        }
        for df in posixFormatters(for: calendar) {
            if let dt = df.date(from: trimmed), let ms = safeEpochMs(from: dt) {
                if isValidEpochMs(ms, nowMs: nowMs) { return ms }
            }
        }
        return 0
    }

    public static func formatEpochForSidebar(
        _ tsMs: Int64,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> String {
        let diffMs = nowMs - tsMs
        if diffMs >= -2 * oneMinuteMs && diffMs < oneMinuteMs {
            return L("刚刚", "Just now")
        }
        if diffMs >= oneMinuteMs && diffMs < oneHourMs {
            let mins = max(1, diffMs / oneMinuteMs)
            return L("\(mins)分钟前", "\(mins)m ago")
        }
        let date = Date(timeIntervalSince1970: TimeInterval(tsMs) / 1000.0)
        let now = Date(timeIntervalSince1970: TimeInterval(nowMs) / 1000.0)
        let h = calendar.component(.hour, from: date)
        let m = calendar.component(.minute, from: date)
        let hhmm = String(format: "%02d:%02d", h, m)
        let startTs = calendar.startOfDay(for: date)
        let startNow = calendar.startOfDay(for: now)
        let dayDiff = calendar.dateComponents([.day], from: startTs, to: startNow).day ?? 0
        let yTs = calendar.component(.year, from: date)
        let yNow = calendar.component(.year, from: now)
        let mo = calendar.component(.month, from: date)
        let d = calendar.component(.day, from: date)
        if MiloL10n.isEnglish {
            let mon = (1...12).contains(mo) ? monthNamesEn[mo] : "\(mo)"
            if dayDiff <= 0 && yTs == yNow && calendar.isDate(date, inSameDayAs: now) { return hhmm }
            if dayDiff == 1 { return "Yesterday \(hhmm)" }
            if yTs == yNow { return "\(mon) \(d)" }
            return "\(yTs)/\(mo)/\(d)"
        }
        if dayDiff <= 0 && yTs == yNow && calendar.isDate(date, inSameDayAs: now) { return hhmm }
        if dayDiff == 1 { return "昨天 \(hhmm)" }
        if yTs == yNow { return "\(mo)月\(d)日" }
        return "\(yTs)/\(mo)/\(d)"
    }

    public static func resolveSessionUpdatedAtMs(
        _ session: ChatSession,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> Int64 {
        if let ms = session.updatedAtMs, isValidEpochMs(ms, nowMs: nowMs) {
            return ms
        }
        for msg in session.messages.reversed() {
            let fromMsgId = extractEpochMsFromId(msg.id, nowMs: nowMs)
            if fromMsgId > 0 { return fromMsgId }
            let fromMsgTs = parseRawTimestampMs(msg.timestamp, nowMs: nowMs, calendar: calendar)
            if fromMsgTs > 0 { return fromMsgTs }
            for att in msg.attachments.reversed() {
                let fromAttId = extractEpochMsFromId(att.id, nowMs: nowMs)
                if fromAttId > 0 { return fromAttId }
            }
        }
        for q in session.queuedPrompts.reversed() {
            let fromQId = extractEpochMsFromId(q.id, nowMs: nowMs)
            if fromQId > 0 { return fromQId }
            let fromQTs = parseRawTimestampMs(q.createdAt, nowMs: nowMs, calendar: calendar)
            if fromQTs > 0 { return fromQTs }
        }
        let fromUpdated = parseRawTimestampMs(session.updatedAt, nowMs: nowMs, calendar: calendar)
        if fromUpdated > 0 { return fromUpdated }
        let fromSessId = extractEpochMsFromId(session.id, nowMs: nowMs)
        if fromSessId > 0 { return fromSessId }
        return 0
    }

    public static func formatSessionSidebarTime(
        _ session: ChatSession,
        isRunning: Bool,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> String {
        if isRunning { return L("进行中", "Running") }
        let rawUpdated = session.updatedAt.trimmingCharacters(in: .whitespacesAndNewlines)
        if rawUpdated == "已中断" || rawUpdated == "未连接" || rawUpdated == "出错" {
            return MiloL10n.localize(rawUpdated)
        }
        let resolvedMs = resolveSessionUpdatedAtMs(session, nowMs: nowMs, calendar: calendar)
        if resolvedMs > 0 {
            return formatEpochForSidebar(resolvedMs, nowMs: nowMs, calendar: calendar)
        }
        let cleanUpdated = (rawUpdated == "进行中" || rawUpdated == "Running") ? "" : rawUpdated
        let lastMsgTs = (session.messages.last?.timestamp.trimmingCharacters(in: .whitespacesAndNewlines))
            .flatMap { ($0 == "进行中" || $0 == "Running") ? nil : $0 } ?? ""
        let candidate: String = {
            if cleanUpdated.isEmpty {
                return lastMsgTs.isEmpty ? L("刚刚", "Just now") : lastMsgTs
            }
            if cleanUpdated == "刚刚" && !lastMsgTs.isEmpty && lastMsgTs != "刚刚" {
                return lastMsgTs
            }
            return cleanUpdated
        }()
        let cleanCandidate = candidate.hasPrefix("今天 ") ? String(candidate.dropFirst(3)).trimmingCharacters(in: .whitespaces) : candidate
        let parts = cleanCandidate.split(separator: ":")
        if parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]), (0...23).contains(h), (0...59).contains(m) {
            return String(format: "%02d:%02d", h, m)
        }
        return MiloL10n.localize(cleanCandidate)
    }

    public static func resolveBotBubbleCreatedAtMs(
        _ bubble: BotChatBubble,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> Int64 {
        if isValidEpochMs(bubble.createdAtMs, nowMs: nowMs) {
            return bubble.createdAtMs
        }
        let fromId = extractEpochMsFromId(bubble.id, nowMs: nowMs)
        if fromId > 0 { return fromId }
        let fromRawTs = parseRawTimestampMs(bubble.timestamp, nowMs: nowMs, calendar: calendar)
        if fromRawTs > 0 { return fromRawTs }
        for att in bubble.attachments.reversed() {
            let fromAttId = extractEpochMsFromId(att.id, nowMs: nowMs)
            if fromAttId > 0 { return fromAttId }
        }
        return 0
    }

    public static func resolveBotConversationUpdatedAtMs(
        _ conv: BotConversation,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> Int64 {
        if let u = conv.updatedAtMs, isValidEpochMs(u, nowMs: nowMs) {
            return u
        }
        var best: Int64 = 0
        func scanLatest(_ bubbles: [BotChatBubble]) {
            for b in bubbles.reversed() {
                let ms = resolveBotBubbleCreatedAtMs(b, nowMs: nowMs, calendar: calendar)
                if ms > 0 {
                    if ms > best { best = ms }
                    return
                }
            }
        }
        scanLatest(conv.messages)
        for t in conv.topics { scanLatest(t.messages) }
        for s in conv.sideChats { scanLatest(s.messages) }
        for q in conv.queuedPrompts.reversed() {
            let fromId = extractEpochMsFromId(q.id, nowMs: nowMs)
            let qMs = fromId > 0 ? fromId : parseRawTimestampMs(q.createdAt, nowMs: nowMs, calendar: calendar)
            if qMs > 0 {
                if qMs > best { best = qMs }
                break
            }
        }
        if best > 0 { return best }
        let fromLastTime = parseRawTimestampMs(conv.lastTime, nowMs: nowMs, calendar: calendar)
        if fromLastTime > 0 { return fromLastTime }
        let fromConvId = extractEpochMsFromId(conv.id, nowMs: nowMs)
        if fromConvId > 0 { return fromConvId }
        return 0
    }

    public static func formatBotConversationTime(
        _ conv: BotConversation,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> String {
        let rawLast = conv.lastTime.trimmingCharacters(in: .whitespacesAndNewlines)
        if rawLast == "未连接" {
            return MiloL10n.localize(rawLast)
        }
        let hasAnyActivity = !conv.messages.isEmpty
            || conv.topics.contains(where: { !$0.messages.isEmpty })
            || conv.sideChats.contains(where: { !$0.messages.isEmpty })
            || !conv.queuedPrompts.isEmpty
        if !hasAnyActivity && (conv.updatedAtMs ?? 0) <= 0 && rawLast == "就绪" {
            return MiloL10n.localize(rawLast)
        }
        let resolvedMs = resolveBotConversationUpdatedAtMs(conv, nowMs: nowMs, calendar: calendar)
        if resolvedMs > 0 {
            return formatEpochForSidebar(resolvedMs, nowMs: nowMs, calendar: calendar)
        }
        let clean = rawLast.isEmpty ? L("刚刚", "Just now") : (rawLast.hasPrefix("今天 ") ? String(rawLast.dropFirst(3)).trimmingCharacters(in: .whitespaces) : rawLast)
        let parts = clean.split(separator: ":")
        if parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]), (0...23).contains(h), (0...59).contains(m) {
            return String(format: "%02d:%02d", h, m)
        }
        return MiloL10n.localize(clean)
    }

    public static func formatBubbleDisplayTime(
        _ bubble: BotChatBubble,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> String {
        let ms = resolveBotBubbleCreatedAtMs(bubble, nowMs: nowMs, calendar: calendar)
        if ms > 0 {
            return formatEpochForSidebar(ms, nowMs: nowMs, calendar: calendar)
        }
        return MiloL10n.localize(bubble.timestamp)
    }

    public static func formatStudioArtworkTime(
        _ art: StudioArtworkItem,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        calendar: Calendar = .current
    ) -> String {
        if isValidEpochMs(art.createdAtMs, nowMs: nowMs) {
            return formatEpochForSidebar(art.createdAtMs, nowMs: nowMs, calendar: calendar)
        }
        let fromId = extractEpochMsFromId(art.id, nowMs: nowMs)
        if fromId > 0 {
            return formatEpochForSidebar(fromId, nowMs: nowMs, calendar: calendar)
        }
        return MiloL10n.localize(art.createdAt)
    }
}

public struct BotChatBubble: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var isFromUser: Bool
    public var text: String
    public var timestamp: String
    public var miniProgramTag: String?
    public var speakerBotId: String?
    public var engineBadge: String?
    public var deliveryStatus: BotDeliveryStatus
    public var thinkingText: String?
    public var activityLabel: String?
    public var reactions: [BotBubbleReaction]
    public var processSteps: [BotProcessStep]
    public var isProcessExpanded: Bool
    public var approvalCard: BotApprovalCard?
    public var questionCard: BotQuestionCard?
    public var runDiffCard: BotRunDiffCard?
    public var takeoverCard: BotTakeoverCard?
    public var isContextResetMarker: Bool
    public var attachments: [ComposerAttachment]
    public var replyQuote: BotReplyQuote?
    public var forwardRecord: BotForwardRecord?
    public var proactiveKind: String?
    public var createdAtMs: Int64

    enum CodingKeys: String, CodingKey {
        case id, isFromUser, text, timestamp, miniProgramTag, speakerBotId, engineBadge, deliveryStatus
        case thinkingText, activityLabel, reactions, processSteps, isProcessExpanded
        case approvalCard, questionCard, runDiffCard, takeoverCard
        case isContextResetMarker, attachments, replyQuote, forwardRecord, proactiveKind, createdAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        isFromUser = try c.decodeIfPresent(Bool.self, forKey: .isFromUser) ?? false
        text = try c.decodeIfPresent(String.self, forKey: .text) ?? ""
        timestamp = try c.decodeIfPresent(String.self, forKey: .timestamp) ?? "刚刚"
        miniProgramTag = try c.decodeIfPresent(String.self, forKey: .miniProgramTag)
        speakerBotId = try c.decodeIfPresent(String.self, forKey: .speakerBotId)
        engineBadge = try c.decodeIfPresent(String.self, forKey: .engineBadge)
        deliveryStatus = try c.decodeIfPresent(BotDeliveryStatus.self, forKey: .deliveryStatus) ?? .REPLIED
        thinkingText = try c.decodeIfPresent(String.self, forKey: .thinkingText)
        activityLabel = try c.decodeIfPresent(String.self, forKey: .activityLabel)
        reactions = try c.decodeIfPresent([BotBubbleReaction].self, forKey: .reactions) ?? []
        processSteps = try c.decodeIfPresent([BotProcessStep].self, forKey: .processSteps) ?? []
        isProcessExpanded = try c.decodeIfPresent(Bool.self, forKey: .isProcessExpanded) ?? false
        approvalCard = try c.decodeIfPresent(BotApprovalCard.self, forKey: .approvalCard)
        questionCard = try c.decodeIfPresent(BotQuestionCard.self, forKey: .questionCard)
        runDiffCard = try c.decodeIfPresent(BotRunDiffCard.self, forKey: .runDiffCard)
        takeoverCard = try c.decodeIfPresent(BotTakeoverCard.self, forKey: .takeoverCard)
        isContextResetMarker = try c.decodeIfPresent(Bool.self, forKey: .isContextResetMarker) ?? false
        attachments = try c.decodeIfPresent([ComposerAttachment].self, forKey: .attachments) ?? []
        replyQuote = try c.decodeIfPresent(BotReplyQuote.self, forKey: .replyQuote)
        forwardRecord = try c.decodeIfPresent(BotForwardRecord.self, forKey: .forwardRecord)
        proactiveKind = try c.decodeIfPresent(String.self, forKey: .proactiveKind)
        let rawCreated = try c.decodeIfPresent(Int64.self, forKey: .createdAtMs) ?? 0
        if rawCreated > 0 {
            createdAtMs = rawCreated
        } else {
            let fromId = BotTimeFormat.extractEpochMsFromId(id)
            createdAtMs = fromId > 0 ? fromId : BotTimeFormat.parseLabelToMillis(timestamp)
        }
    }

    public init(
        id: String,
        isFromUser: Bool,
        text: String,
        timestamp: String,
        miniProgramTag: String? = nil,
        speakerBotId: String? = nil,
        engineBadge: String? = nil,
        deliveryStatus: BotDeliveryStatus = .REPLIED,
        thinkingText: String? = nil,
        activityLabel: String? = nil,
        reactions: [BotBubbleReaction] = [],
        processSteps: [BotProcessStep] = [],
        isProcessExpanded: Bool = false,
        approvalCard: BotApprovalCard? = nil,
        questionCard: BotQuestionCard? = nil,
        runDiffCard: BotRunDiffCard? = nil,
        takeoverCard: BotTakeoverCard? = nil,
        isContextResetMarker: Bool = false,
        attachments: [ComposerAttachment] = [],
        replyQuote: BotReplyQuote? = nil,
        forwardRecord: BotForwardRecord? = nil,
        proactiveKind: String? = nil,
        createdAtMs: Int64? = nil
    ) {
        self.id = id
        self.isFromUser = isFromUser
        self.text = text
        self.timestamp = timestamp
        self.miniProgramTag = miniProgramTag
        self.speakerBotId = speakerBotId
        self.engineBadge = engineBadge
        self.deliveryStatus = deliveryStatus
        self.thinkingText = thinkingText
        self.activityLabel = activityLabel
        self.reactions = reactions
        self.processSteps = processSteps
        self.isProcessExpanded = isProcessExpanded
        self.approvalCard = approvalCard
        self.questionCard = questionCard
        self.runDiffCard = runDiffCard
        self.takeoverCard = takeoverCard
        self.isContextResetMarker = isContextResetMarker
        self.attachments = attachments
        self.replyQuote = replyQuote
        self.forwardRecord = forwardRecord
        self.proactiveKind = proactiveKind
        if let explicitMs = createdAtMs, explicitMs > 0 {
            self.createdAtMs = explicitMs
        } else {
            let fromId = BotTimeFormat.extractEpochMsFromId(id)
            self.createdAtMs = fromId > 0 ? fromId : BotTimeFormat.parseLabelToMillis(timestamp)
        }
    }
}

public struct BotGroupTopic: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var messages: [BotChatBubble]
    public var draftText: String
    public var hasUnread: Bool

    public init(
        id: String,
        title: String,
        messages: [BotChatBubble],
        draftText: String = "",
        hasUnread: Bool = false
    ) {
        self.id = id
        self.title = title
        self.messages = messages
        self.draftText = draftText
        self.hasUnread = hasUnread
    }
}

public struct BotSideChat: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var messages: [BotChatBubble]
    public var draftText: String
    public var soulPrompt: String
    public var hasUnread: Bool

    public init(
        id: String,
        title: String,
        messages: [BotChatBubble],
        draftText: String = "",
        soulPrompt: String = "",
        hasUnread: Bool = false
    ) {
        self.id = id
        self.title = title
        self.messages = messages
        self.draftText = draftText
        self.soulPrompt = soulPrompt
        self.hasUnread = hasUnread
    }
}

public enum MiniProgramScheme: String, Codable, Sendable, CaseIterable {
    case DUAL_ACTIVE, SCHEME_1_BOT_PULL, SCHEME_2_PANEL_FIXED
}

public enum MidTurnSendMode: String, Codable, Sendable, CaseIterable {
    case QUEUE, STEER

    public var label: String {
        switch self {
        case .QUEUE: return L("加入队列", "Queue")
        case .STEER: return L("实时引导", "Steer")
        }
    }

    public var hint: String {
        switch self {
        case .QUEUE: return L("等待当前回复完成后，按顺序自动执行下一条消息", "Wait for the current turn to finish, then run queued messages in order")
        case .STEER: return L("立即介入当前执行中的任务，结合新指令调整推进方向", "Interject immediately into the running task to steer its direction")
        }
    }
}

public enum ReasoningEffort: String, Codable, Sendable, CaseIterable {
    case NONE, MINIMAL, LOW, MEDIUM, HIGH, XHIGH, MAX, ULTRA

    public init(from decoder: Decoder) throws {
        let raw = try decoder.singleValueContainer().decode(String.self)
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .uppercased()
        guard let matched = ReasoningEffort(rawValue: raw) else {
            throw DecodingError.dataCorrupted(
                .init(codingPath: decoder.codingPath, debugDescription: "Unsupported ReasoningEffort: \(raw)")
            )
        }
        self = matched
    }
}

public enum ModelPermission: String, Codable, Sendable, CaseIterable {
    case READ_ONLY, APPROVAL, AUTO_EDIT, FULL_ACCESS
}

public struct SessionModelConfig: Codable, Equatable, Sendable {
    public var providerName: String
    public var modelName: String
    public var reasoningEffort: ReasoningEffort
    public var permission: ModelPermission
    public var fastMode: Bool
    public var planMode: Bool
    public var multiAgentMode: Bool

    public init(
        providerName: String,
        modelName: String,
        reasoningEffort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Bool,
        planMode: Bool,
        multiAgentMode: Bool
    ) {
        self.providerName = providerName
        self.modelName = modelName
        self.reasoningEffort = reasoningEffort
        self.permission = permission
        self.fastMode = fastMode
        self.planMode = planMode
        self.multiAgentMode = multiAgentMode
    }
}

public struct ModelOption: Identifiable, Codable, Equatable, Sendable {
    public var id: String { "\(provider)::\(slug ?? name)" }
    public var provider: String
    public var slug: String?
    public var name: String
    public var tag: String
    public var contextWindowTokens: Int
    public var supportedEfforts: [ReasoningEffort]
    public var defaultEffort: ReasoningEffort
    public var supportsFastMode: Bool
    public var fastModeHint: String?

    public init(
        provider: String,
        slug: String? = nil,
        name: String,
        tag: String,
        contextWindowTokens: Int,
        supportedEfforts: [ReasoningEffort],
        defaultEffort: ReasoningEffort,
        supportsFastMode: Bool,
        fastModeHint: String? = nil
    ) {
        self.provider = provider
        self.slug = slug
        self.name = name
        self.tag = tag
        self.contextWindowTokens = contextWindowTokens
        self.supportedEfforts = supportedEfforts
        self.defaultEffort = defaultEffort
        self.supportsFastMode = supportsFastMode
        self.fastModeHint = fastModeHint
    }

    private static func effortSortRank(_ e: ReasoningEffort) -> Int {
        switch e {
        case .NONE: return 0
        case .MINIMAL: return 1
        case .LOW: return 2
        case .MEDIUM: return 3
        case .HIGH: return 4
        case .XHIGH: return 5
        case .MAX: return 6
        case .ULTRA: return 7
        }
    }

    public static func isLegacyAgyPoisonedTunableModel(provider: String, slug: String?, name: String) -> Bool {
        guard provider.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare("Antigravity") == .orderedSame else {
            return false
        }
        return !hasDefaultNoEffortFallback(provider: provider, slug: slug, name: name)
    }

    public static func hasDefaultNoEffortFallback(provider: String, slug: String?, name: String) -> Bool {
        let ls = (slug ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let ln = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if ls.contains("orchestrator") || ln.contains("orchestrator") { return true }
        if ls.contains("gpt-oss-120b") || ln.contains("gpt-oss 120b") { return true }
        if provider.caseInsensitiveCompare("Claude") == .orderedSame &&
            (ls.contains("haiku-4-5") || ls.contains("haiku-4.5") || ln == "claude haiku 4.5") {
            return true
        }
        return false
    }

    public static func fallbackSupportedEfforts(
        provider: String,
        slug: String?,
        name: String
    ) -> (efforts: [ReasoningEffort], defaultEffort: ReasoningEffort) {
        if hasDefaultNoEffortFallback(provider: provider, slug: slug, name: name) {
            return ([], .NONE)
        }
        let ls = (slug ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let ln = name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        func has(_ sub: String) -> Bool { ls.contains(sub) || ln.contains(sub) }
        switch provider.trimmingCharacters(in: .whitespacesAndNewlines) {
        case "Antigravity":
            if has("neon") { return ([.LOW, .MEDIUM, .HIGH, .XHIGH], .HIGH) }
            if has("hydrogen") { return ([.LOW, .MEDIUM, .HIGH, .XHIGH], .MEDIUM) }
            if has("3.1-flash") || has("3.1 flash") { return ([.NONE, .MINIMAL, .LOW, .MEDIUM, .HIGH], .LOW) }
            if has("flash") || has("claude") || has("opus") || has("sonnet") { return ([.LOW, .MEDIUM, .HIGH], .MEDIUM) }
            return ([.LOW, .MEDIUM, .HIGH], .HIGH)
        case "Claude":
            if has("opus-5") || has("opus 5") || has("fable") { return ([.LOW, .MEDIUM, .HIGH, .XHIGH, .MAX], .MEDIUM) }
            if has("sonnet-5") || has("sonnet 5") || has("haiku-5") || has("haiku 5") || has("4-7") || has("4.7") || has("4-8") || has("4.8") {
                return ([.LOW, .MEDIUM, .HIGH, .XHIGH, .MAX], .HIGH)
            }
            if has("sonnet-4-6") || has("sonnet 4.6") { return ([.NONE, .LOW, .MEDIUM, .HIGH, .MAX], .HIGH) }
            if has("4.6 sonnet") { return ([.NONE, .LOW, .MEDIUM, .HIGH], .MEDIUM) }
            if has("4.5 haiku") { return ([.NONE, .LOW, .MEDIUM], .LOW) }
            return ([.LOW, .MEDIUM, .HIGH, .MAX], .HIGH)
        case "ChatGPT":
            if has("gpt-6") || has("gpt-5.6") { return ([.LOW, .MEDIUM, .HIGH, .XHIGH, .MAX, .ULTRA], .MEDIUM) }
            if has("gpt-5") { return ([.LOW, .MEDIUM, .HIGH, .MAX], .HIGH) }
            return ([.LOW, .MEDIUM, .HIGH], .HIGH)
        case "OpenCode":
            return ([.NONE, .LOW, .MEDIUM, .HIGH], .MEDIUM)
        case "DeepSeek":
            if has("chat") || has("v3") { return ([.NONE, .MEDIUM, .HIGH], .MEDIUM) }
            return ([.MEDIUM, .HIGH, .MAX], .HIGH)
        default:
            return ([.LOW, .MEDIUM, .HIGH], .MEDIUM)
        }
    }

    public func sanitized(preserveExplicitEmpty: Bool = true) -> ModelOption {
        var copy = self
        var seen = Set<ReasoningEffort>()
        var cleaned: [ReasoningEffort] = []
        for ef in supportedEfforts where seen.insert(ef).inserted {
            cleaned.append(ef)
        }
        cleaned.sort { Self.effortSortRank($0) < Self.effortSortRank($1) }
        let fb = Self.fallbackSupportedEfforts(provider: provider, slug: slug, name: name)
        if cleaned.isEmpty {
            if preserveExplicitEmpty && !Self.isLegacyAgyPoisonedTunableModel(provider: provider, slug: slug, name: name) {
                copy.supportedEfforts = []
                copy.defaultEffort = .NONE
                return copy
            }
            if fb.efforts.isEmpty {
                copy.supportedEfforts = []
                copy.defaultEffort = .NONE
                return copy
            }
            cleaned = fb.efforts
        }
        let resolvedDefault: ReasoningEffort
        if cleaned.contains(defaultEffort) {
            resolvedDefault = defaultEffort
        } else if cleaned.contains(fb.defaultEffort) {
            resolvedDefault = fb.defaultEffort
        } else {
            resolvedDefault = cleaned.last ?? .HIGH
        }
        copy.supportedEfforts = cleaned
        copy.defaultEffort = resolvedDefault
        return copy
    }
}

public struct ContextWindowBreakdown: Codable, Equatable, Sendable {
    public var systemAndProjectTokens: Int
    public var historyTokens: Int
    public var draftTokens: Int
    public var usedTokens: Int
    public var maxTokens: Int

    public var remainingTokens: Int { max(0, maxTokens - usedTokens) }
    public var usageFraction: Double {
        guard maxTokens > 0 else { return 0 }
        return min(1.0, max(0.0, Double(usedTokens) / Double(maxTokens)))
    }
    public var usagePercent: Int { Int(round(usageFraction * 100.0)) }

    public init(
        systemAndProjectTokens: Int,
        historyTokens: Int,
        draftTokens: Int,
        usedTokens: Int,
        maxTokens: Int
    ) {
        self.systemAndProjectTokens = systemAndProjectTokens
        self.historyTokens = historyTokens
        self.draftTokens = draftTokens
        self.usedTokens = usedTokens
        self.maxTokens = maxTokens
    }
}

public enum ProjectDiffStatus: String, Codable, Sendable, CaseIterable {
    case modified, added, deleted
}

public enum ProjectDiffTurnScope: String, Codable, Sendable, CaseIterable {
    case last_turn, branch
}

public struct ProjectDiffFile: Identifiable, Codable, Equatable, Sendable {
    public var uid: String?
    public var id: String { uid ?? "\(path)_\(turnScope.rawValue)" }
    public var path: String
    public var status: ProjectDiffStatus
    public var additions: Int
    public var deletions: Int
    public var turnScope: ProjectDiffTurnScope
    public var hunk: String

    public init(
        path: String,
        status: ProjectDiffStatus,
        additions: Int,
        deletions: Int,
        turnScope: ProjectDiffTurnScope,
        hunk: String,
        uid: String? = UUID().uuidString
    ) {
        self.uid = uid
        self.path = path
        self.status = status
        self.additions = additions
        self.deletions = deletions
        self.turnScope = turnScope
        self.hunk = hunk
    }

    public static func == (lhs: ProjectDiffFile, rhs: ProjectDiffFile) -> Bool {
        lhs.path == rhs.path &&
        lhs.status == rhs.status &&
        lhs.additions == rhs.additions &&
        lhs.deletions == rhs.deletions &&
        lhs.turnScope == rhs.turnScope &&
        lhs.hunk == rhs.hunk
    }
}

public struct ProjectItem: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var branch: String
    public var subtitle: String
    public var accentColor: String
    public var isPinned: Bool
    public var workspacePath: String
    public var diffFiles: [ProjectDiffFile]
    public var sectionName: String?

    public init(
        id: String,
        name: String,
        branch: String,
        subtitle: String,
        accentColor: String,
        isPinned: Bool,
        workspacePath: String,
        diffFiles: [ProjectDiffFile] = [],
        sectionName: String? = nil
    ) {
        self.id = id
        self.name = name
        self.branch = branch
        self.subtitle = subtitle
        self.accentColor = accentColor
        self.isPinned = isPinned
        self.workspacePath = workspacePath
        self.diffFiles = diffFiles
        self.sectionName = sectionName
    }
}

public enum WorktreeLocationMode: String, Codable, Sendable, CaseIterable {
    case CENTRAL_CACHE, SIBLING_DIR, REPO_HIDDEN
}

public enum ChatSubPage: String, Codable, Sendable, CaseIterable {
    case CHAT, PROJECTS_HUB, PROJECT_OVERVIEW, SCHEDULED_TASKS
}

public enum SettingsCategory: String, Codable, Sendable, CaseIterable {
    case LANGUAGE, APPEARANCE, NOTIFICATIONS, INTERACTION
    case HOSTS, SUBSCRIPTIONS, PROJECT_MANAGEMENT, EXECUTION
    case DATA_STORAGE, ABOUT
}

public enum SettingsSubRoute: String, Codable, Sendable, CaseIterable {
    case NONE
    case WORKTREE_LOCATION
    case PROJECT_DETAIL
    case DEFAULT_MODEL
    case DEFAULT_PERMISSION
    case ARCHIVED_SESSIONS
}

public enum HapticConnectStyle: String, Codable, Sendable, CaseIterable {
    case MAGNETIC, WARM_PULSE, CHARGE_LOCK

    public var label: String {
        switch self {
        case .MAGNETIC: return L("磁吸", "Magnetic")
        case .WARM_PULSE: return L("温润", "Warm")
        case .CHARGE_LOCK: return L("蓄力", "Surge")
        }
    }
}

public enum ThemeMode: String, Codable, Sendable, CaseIterable {
    case SYSTEM, LIGHT, DARK
}

public enum ThemeColorPreset: String, Codable, Sendable, CaseIterable {
    case OBSIDIAN
    case OCEAN_BLUE
    case EMERALD
    case TWILIGHT_PURPLE
    case WARM_AMBER
    case CRIMSON_ROSE
    case MIST_SLATE
    case CUSTOM

    public var label: String {
        switch self {
        case .OBSIDIAN: return L("曜石黑", "Obsidian")
        case .OCEAN_BLUE: return L("深海蓝", "Ocean Blue")
        case .EMERALD: return L("松石绿", "Emerald")
        case .TWILIGHT_PURPLE: return L("暮光紫", "Twilight")
        case .WARM_AMBER: return L("琥珀橙", "Amber")
        case .CRIMSON_ROSE: return L("绯红", "Crimson")
        case .MIST_SLATE: return L("雾岩灰", "Mist Slate")
        case .CUSTOM: return L("自定义", "Custom")
        }
    }

    public func swatchHex(isDark: Bool, customHex: String) -> String {
        switch self {
        case .OBSIDIAN: return isDark ? "#2F2F2F" : "#171717"
        case .OCEAN_BLUE: return isDark ? "#2563EB" : "#1A56DB"
        case .EMERALD: return isDark ? "#109872" : "#0F8A68"
        case .TWILIGHT_PURPLE: return isDark ? "#6350EC" : "#5B46E5"
        case .WARM_AMBER: return isDark ? "#C25E0E" : "#B45309"
        case .CRIMSON_ROSE: return isDark ? "#CA1B46" : "#BE123C"
        case .MIST_SLATE: return isDark ? "#3A3A3A" : "#E8E8E8"
        case .CUSTOM: return MiloColorMath.normalizeHex(customHex) ?? "#2563EB"
        }
    }
}

public enum MiloColorMath {
    public static func parseHexRGB(_ raw: String) -> (r: Int, g: Int, b: Int)? {
        let clean = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "#", with: "")
        guard clean.count == 6, let value = Int(clean, radix: 16) else { return nil }
        return ((value >> 16) & 0xFF, (value >> 8) & 0xFF, value & 0xFF)
    }

    public static func normalizeHex(_ raw: String) -> String? {
        guard let rgb = parseHexRGB(raw) else { return nil }
        return String(format: "#%02X%02X%02X", rgb.r, rgb.g, rgb.b)
    }

    public static func relativeLuminance(hex: String) -> Double {
        guard let rgb = parseHexRGB(hex) else { return 0.5 }
        func linearize(_ channel: Int) -> Double {
            let v = Double(channel) / 255.0
            return v <= 0.03928 ? (v / 12.92) : pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linearize(rgb.r) + 0.7152 * linearize(rgb.g) + 0.0722 * linearize(rgb.b)
    }

    public static func contrastingInkHex(fillHex: String) -> String {
        relativeLuminance(hex: fillHex) > 0.42 ? "#0D0D0D" : "#FFFFFF"
    }

    public static func bubbleNeedsContrastOutline(bubbleHex: String, canvasHex: String) -> Bool {
        abs(relativeLuminance(hex: bubbleHex) - relativeLuminance(hex: canvasHex)) < 0.06
    }

    public static func ensureReadableAccentHex(rawHex: String, isDark: Bool) -> String {
        let normalized = normalizeHex(rawHex) ?? (isDark ? "#ECECEC" : "#0D0D0D")
        guard let rgb = parseHexRGB(normalized) else {
            return isDark ? "#ECECEC" : "#0D0D0D"
        }
        let lum = relativeLuminance(hex: normalized)
        if isDark {
            if lum >= 0.22 { return normalized }
            for step in 1...20 {
                let t = Double(step) / 20.0
                let nr = Int((Double(rgb.r) + (236.0 - Double(rgb.r)) * t).rounded()).clamped(to: 0...255)
                let ng = Int((Double(rgb.g) + (236.0 - Double(rgb.g)) * t).rounded()).clamped(to: 0...255)
                let nb = Int((Double(rgb.b) + (236.0 - Double(rgb.b)) * t).rounded()).clamped(to: 0...255)
                let cand = String(format: "#%02X%02X%02X", nr, ng, nb)
                if relativeLuminance(hex: cand) >= 0.24 { return cand }
            }
            return "#ECECEC"
        } else {
            if lum <= 0.36 { return normalized }
            for step in 1...20 {
                let t = Double(step) / 20.0
                let nr = Int((Double(rgb.r) + (13.0 - Double(rgb.r)) * t).rounded()).clamped(to: 0...255)
                let ng = Int((Double(rgb.g) + (13.0 - Double(rgb.g)) * t).rounded()).clamped(to: 0...255)
                let nb = Int((Double(rgb.b) + (13.0 - Double(rgb.b)) * t).rounded()).clamped(to: 0...255)
                let cand = String(format: "#%02X%02X%02X", nr, ng, nb)
                if relativeLuminance(hex: cand) <= 0.34 { return cand }
            }
            return "#0D0D0D"
        }
    }
}

private extension Comparable {
    func clamped(to range: ClosedRange<Self>) -> Self {
        min(max(self, range.lowerBound), range.upperBound)
    }
}

public enum ChatFontScale: String, Codable, Sendable, CaseIterable {
    case COMPACT, STANDARD, LARGE
}

public enum WorkspaceIsolationMode: String, Codable, Sendable, CaseIterable {
    case LOCAL, WORKTREE
}

public struct QuotaWindowItem: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var label: String
    public var shortLabel: String
    public var remainingPercent: Int
    public var resetLabel: String

    enum CodingKeys: String, CodingKey {
        case id, label, shortLabel, remainingPercent, resetLabel
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        shortLabel = try c.decodeIfPresent(String.self, forKey: .shortLabel) ?? ""
        remainingPercent = try c.decodeIfPresent(Int.self, forKey: .remainingPercent) ?? 100
        resetLabel = try c.decodeIfPresent(String.self, forKey: .resetLabel) ?? ""
    }

    public init(
        id: String,
        label: String,
        shortLabel: String = "",
        remainingPercent: Int,
        resetLabel: String = ""
    ) {
        self.id = id
        self.label = label
        self.shortLabel = shortLabel
        self.remainingPercent = remainingPercent
        self.resetLabel = resetLabel
    }
}

public enum UsageStatsPeriod: String, CaseIterable, Codable, Sendable {
    case today
    case week
    case month
    case total

    public var label: String {
        switch self {
        case .today: return L("今日", "Today")
        case .week: return L("本周", "This Week")
        case .month: return L("本月", "This Month")
        case .total: return L("累计", "All Time")
        }
    }
}

public struct UsagePeriodMetrics: Codable, Equatable, Sendable {
    public var tokens: Int64
    public var costUsd: Double

    public init(tokens: Int64 = 0, costUsd: Double = 0) {
        self.tokens = tokens
        self.costUsd = costUsd
    }

    enum CodingKeys: String, CodingKey { case tokens, costUsd }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        tokens = try c.decodeIfPresent(Int64.self, forKey: .tokens) ?? 0
        costUsd = try c.decodeIfPresent(Double.self, forKey: .costUsd) ?? 0
    }
}

public struct ProviderUsageStats: Codable, Equatable, Sendable {
    public var today: UsagePeriodMetrics
    public var week: UsagePeriodMetrics
    public var month: UsagePeriodMetrics
    public var total: UsagePeriodMetrics

    public init(
        today: UsagePeriodMetrics = UsagePeriodMetrics(),
        week: UsagePeriodMetrics = UsagePeriodMetrics(),
        month: UsagePeriodMetrics = UsagePeriodMetrics(),
        total: UsagePeriodMetrics = UsagePeriodMetrics()
    ) {
        self.today = today
        self.week = week
        self.month = month
        self.total = total
    }

    public func metrics(for period: UsageStatsPeriod) -> UsagePeriodMetrics {
        switch period {
        case .today: return today
        case .week: return week
        case .month: return month
        case .total: return total
        }
    }

    enum CodingKeys: String, CodingKey { case today, week, month, total }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        today = try c.decodeIfPresent(UsagePeriodMetrics.self, forKey: .today) ?? UsagePeriodMetrics()
        week = try c.decodeIfPresent(UsagePeriodMetrics.self, forKey: .week) ?? UsagePeriodMetrics()
        month = try c.decodeIfPresent(UsagePeriodMetrics.self, forKey: .month) ?? UsagePeriodMetrics()
        total = try c.decodeIfPresent(UsagePeriodMetrics.self, forKey: .total) ?? UsagePeriodMetrics()
    }
}

public struct OpenCodeModelConfig: Codable, Equatable, Sendable {
    public var configPath: String
    public var model: String
    public var smallModel: String
    public var availableModels: [String]

    public init(configPath: String = "", model: String = "", smallModel: String = "", availableModels: [String] = []) {
        self.configPath = configPath
        self.model = model
        self.smallModel = smallModel
        self.availableModels = availableModels
    }
}

public struct ProviderUpdateCheckResult: Sendable {
    public var ok: Bool
    public var provider: String
    public var currentVersion: String
    public var latestVersion: String
    public var updateStatus: String
    public var error: String?
}

public struct ProviderAuthActionResult: Sendable {
    public var ok: Bool
    public var provider: String
    public var action: String
    public var started: Bool
    public var authUrl: String
    public var command: String
    public var message: String
    public var error: String?
}

public struct ProviderSubscriptionState: Identifiable, Codable, Equatable, Sendable {
    public var id: String { provider }
    public var provider: String
    public var cliLabel: String
    public var planLabel: String
    public var windowRemainingPercent: Int
    public var windowResetLabel: String
    public var quotaWindows: [QuotaWindowItem]
    public var isEnabled: Bool
    public var authenticated: Bool
    public var hasQuotaWindow: Bool
    public var versionLabel: String
    public var authDetail: String
    public var hasApiKey: Bool
    public var baseUrl: String
    public var authMode: String
    public var cliDisplayName: String
    public var latestVersion: String
    public var updateStatus: String
    public var usageStats: ProviderUsageStats?
    public var balanceLabel: String

    enum CodingKeys: String, CodingKey {
        case provider, cliLabel, planLabel, windowRemainingPercent, windowResetLabel, quotaWindows, isEnabled
        case authenticated, hasQuotaWindow, versionLabel, authDetail, hasApiKey, baseUrl
        case authMode, cliDisplayName, latestVersion, updateStatus, usageStats, balanceLabel
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        provider = try c.decode(String.self, forKey: .provider)
        cliLabel = try c.decode(String.self, forKey: .cliLabel)
        planLabel = try c.decode(String.self, forKey: .planLabel)
        windowRemainingPercent = try c.decode(Int.self, forKey: .windowRemainingPercent)
        windowResetLabel = try c.decode(String.self, forKey: .windowResetLabel)
        quotaWindows = try c.decodeIfPresent([QuotaWindowItem].self, forKey: .quotaWindows) ?? []
        isEnabled = try c.decode(Bool.self, forKey: .isEnabled)
        authenticated = try c.decodeIfPresent(Bool.self, forKey: .authenticated) ?? true
        hasQuotaWindow = try c.decodeIfPresent(Bool.self, forKey: .hasQuotaWindow) ?? false
        versionLabel = try c.decodeIfPresent(String.self, forKey: .versionLabel) ?? ""
        authDetail = try c.decodeIfPresent(String.self, forKey: .authDetail) ?? ""
        hasApiKey = try c.decodeIfPresent(Bool.self, forKey: .hasApiKey) ?? false
        baseUrl = try c.decodeIfPresent(String.self, forKey: .baseUrl) ?? ""
        authMode = try c.decodeIfPresent(String.self, forKey: .authMode) ?? ""
        cliDisplayName = try c.decodeIfPresent(String.self, forKey: .cliDisplayName) ?? ""
        latestVersion = try c.decodeIfPresent(String.self, forKey: .latestVersion) ?? ""
        updateStatus = try c.decodeIfPresent(String.self, forKey: .updateStatus) ?? ""
        usageStats = try c.decodeIfPresent(ProviderUsageStats.self, forKey: .usageStats)
        balanceLabel = try c.decodeIfPresent(String.self, forKey: .balanceLabel) ?? ""
    }

    public init(
        provider: String,
        cliLabel: String,
        planLabel: String,
        windowRemainingPercent: Int,
        windowResetLabel: String,
        isEnabled: Bool,
        authenticated: Bool = true,
        hasQuotaWindow: Bool = false,
        versionLabel: String = "",
        authDetail: String = "",
        quotaWindows: [QuotaWindowItem] = [],
        hasApiKey: Bool = false,
        baseUrl: String = "",
        authMode: String = "",
        cliDisplayName: String = "",
        latestVersion: String = "",
        updateStatus: String = "",
        usageStats: ProviderUsageStats? = nil,
        balanceLabel: String = ""
    ) {
        self.provider = provider
        self.cliLabel = cliLabel
        self.planLabel = planLabel
        self.windowRemainingPercent = windowRemainingPercent
        self.windowResetLabel = windowResetLabel
        self.isEnabled = isEnabled
        self.authenticated = authenticated
        self.hasQuotaWindow = hasQuotaWindow
        self.versionLabel = versionLabel
        self.authDetail = authDetail
        self.quotaWindows = quotaWindows
        self.hasApiKey = hasApiKey
        self.baseUrl = baseUrl
        self.authMode = authMode
        self.cliDisplayName = cliDisplayName
        self.latestVersion = latestVersion
        self.updateStatus = updateStatus
        self.usageStats = usageStats
        self.balanceLabel = balanceLabel
    }
}

public enum SearchCategory: String, Codable, Sendable, CaseIterable {
    case ALL, CHATS, BOTS, IMAGES, DOCUMENTS, PROJECTS, TASKS, MINI_PROGRAMS, TOOLS

    public var label: String {
        switch self {
        case .ALL: return L("全部", "All")
        case .CHATS: return L("聊天", "Chats")
        case .BOTS: return L("Bot", "Bots")
        case .IMAGES: return L("图像", "Images")
        case .DOCUMENTS: return L("文档", "Documents")
        case .PROJECTS: return L("项目", "Projects")
        case .TASKS: return L("任务", "Tasks")
        case .MINI_PROGRAMS: return L("小程序", "Mini Apps")
        case .TOOLS: return L("工具", "Tools")
        }
    }
}

public enum TaskRepeatCadence: String, Codable, Sendable, CaseIterable {
    case DAILY, WEEKDAYS, WEEKLY, FOUR_HOURS, ONCE
}

public struct ScheduledTaskItem: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var sessionId: String
    public var title: String
    public var prompt: String
    public var cadence: TaskRepeatCadence
    public var timeLabel: String
    public var modelName: String
    public var isEnabled: Bool
    public var nextRunLabel: String
    public var lastRunLabel: String?

    public init(
        id: String,
        sessionId: String,
        title: String,
        prompt: String,
        cadence: TaskRepeatCadence,
        timeLabel: String,
        modelName: String,
        isEnabled: Bool,
        nextRunLabel: String,
        lastRunLabel: String? = nil
    ) {
        self.id = id
        self.sessionId = sessionId
        self.title = title
        self.prompt = prompt
        self.cadence = cadence
        self.timeLabel = timeLabel
        self.modelName = modelName
        self.isEnabled = isEnabled
        self.nextRunLabel = nextRunLabel
        self.lastRunLabel = lastRunLabel
    }
}

public enum SlashCommandId: String, Codable, Sendable, CaseIterable {
    case PLAN, AGENTS, COMPACT, NEW, MODEL, FAST, SCHEDULE, FORK, CLEAR
}

public struct SlashCommandMeta: Identifiable, Codable, Equatable, Sendable {
    public var id: SlashCommandId
    public var command: String
    public var title: String
    public var icon: AppIconName
    public var keywords: String

    public init(id: SlashCommandId, command: String, title: String, icon: AppIconName, keywords: String) {
        self.id = id
        self.command = command
        self.title = title
        self.icon = icon
        self.keywords = keywords
    }
}

public enum ActivityIndicatorState: String, Codable, Sendable, CaseIterable {
    case NONE, COMPLETED_DOT, NEEDS_INPUT, FAILED, RUNNING
}

public enum SubAgentStatus: String, Codable, Sendable, CaseIterable {
    case RUNNING, NEEDS_INPUT, NEEDS_REVIEW, COMPLETED, FAILED

    public var isFinished: Bool {
        self == .COMPLETED || self == .FAILED
    }

    public func toActivityState() -> ActivityIndicatorState {
        switch self {
        case .RUNNING: return .RUNNING
        case .NEEDS_INPUT: return .NEEDS_INPUT
        case .NEEDS_REVIEW: return .COMPLETED_DOT
        case .FAILED: return .FAILED
        case .COMPLETED: return .NONE
        }
    }
}

public struct ChatMessage: Identifiable, Codable, Equatable, Sendable {
    public var isUsablePrompt: Bool {
        isUser && (!text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachments.isEmpty)
    }

    public var id: String
    public var isUser: Bool
    public var text: String
    public var timestamp: String
    public var codeSnippet: String?
    public var codeLanguage: String?
    public var modelTag: String?
    public var attachments: [ComposerAttachment]
    public var providerName: String?
    public var modelName: String?
    public var effortLabel: String?
    public var thinkingText: String?
    public var processSteps: [BotProcessStep]
    public var approvalCard: BotApprovalCard?
    public var runDiffCard: BotRunDiffCard?

    enum CodingKeys: String, CodingKey {
        case id, isUser, text, timestamp, codeSnippet, codeLanguage, modelTag, attachments, providerName, modelName, effortLabel
        case thinkingText, processSteps, approvalCard, runDiffCard
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        isUser = try c.decode(Bool.self, forKey: .isUser)
        text = try c.decode(String.self, forKey: .text)
        timestamp = try c.decode(String.self, forKey: .timestamp)
        codeSnippet = try c.decodeIfPresent(String.self, forKey: .codeSnippet)
        codeLanguage = try c.decodeIfPresent(String.self, forKey: .codeLanguage)
        modelTag = try c.decodeIfPresent(String.self, forKey: .modelTag)
        attachments = try c.decodeIfPresent([ComposerAttachment].self, forKey: .attachments) ?? []
        providerName = try c.decodeIfPresent(String.self, forKey: .providerName)
        modelName = try c.decodeIfPresent(String.self, forKey: .modelName)
        effortLabel = try c.decodeIfPresent(String.self, forKey: .effortLabel)
        thinkingText = try c.decodeIfPresent(String.self, forKey: .thinkingText)
        processSteps = try c.decodeIfPresent([BotProcessStep].self, forKey: .processSteps) ?? []
        approvalCard = try c.decodeIfPresent(BotApprovalCard.self, forKey: .approvalCard)
        runDiffCard = try c.decodeIfPresent(BotRunDiffCard.self, forKey: .runDiffCard)
    }

    public init(
        id: String,
        isUser: Bool,
        text: String,
        timestamp: String,
        codeSnippet: String? = nil,
        codeLanguage: String? = nil,
        modelTag: String? = nil,
        attachments: [ComposerAttachment] = [],
        providerName: String? = nil,
        modelName: String? = nil,
        effortLabel: String? = nil,
        thinkingText: String? = nil,
        processSteps: [BotProcessStep] = [],
        approvalCard: BotApprovalCard? = nil,
        runDiffCard: BotRunDiffCard? = nil
    ) {
        self.id = id
        self.isUser = isUser
        self.text = text
        self.timestamp = timestamp
        self.codeSnippet = codeSnippet
        self.codeLanguage = codeLanguage
        self.modelTag = modelTag
        self.attachments = attachments
        self.providerName = providerName
        self.modelName = modelName
        self.effortLabel = effortLabel
        self.thinkingText = thinkingText
        self.processSteps = processSteps
        self.approvalCard = approvalCard
        self.runDiffCard = runDiffCard
    }
}

public struct ChatSession: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var projectId: String?
    public var groupLabel: String
    public var modelName: String
    public var updatedAt: String
    public var messages: [ChatMessage]
    public var providerName: String
    public var reasoningEffort: ReasoningEffort
    public var permission: ModelPermission
    public var fastMode: Bool
    public var planMode: Bool
    public var multiAgentMode: Bool
    public var forkedFromLabel: String?
    public var compactedTokensSaved: Int
    public var isPinned: Bool
    public var isArchived: Bool
    public var isLocked: Bool
    public var isRunning: Bool
    public var activeMessageId: String?
    public var hasUnreadCompletion: Bool
    public var parentSessionId: String?
    public var subagentStatus: SubAgentStatus
    public var subagentRoleBadge: String?
    public var isolationBadge: String?
    public var diffAdded: Int
    public var diffRemoved: Int
    public var durationLabel: String?
    public var draftText: String
    public var stagedAttachments: [ComposerAttachment]
    public var hasCustomTitle: Bool
    public var messageSeq: Int
    public var sectionName: String?
    public var worktreeStrategy: String?
    public var queuedPrompts: [BotQueuedPrompt]
    public var diffFiles: [ProjectDiffFile]
    public var providerSessionId: String?
    public var updatedAtMs: Int64?

    enum CodingKeys: String, CodingKey {
        case id, title, projectId, groupLabel, modelName, updatedAt, messages, providerName, reasoningEffort, permission
        case fastMode, planMode, multiAgentMode, forkedFromLabel, compactedTokensSaved, isPinned, isArchived, isLocked
        case isRunning, activeMessageId, hasUnreadCompletion, parentSessionId, subagentStatus, subagentRoleBadge, isolationBadge
        case diffAdded, diffRemoved, durationLabel, draftText, stagedAttachments, hasCustomTitle, messageSeq, sectionName
        case worktreeStrategy, queuedPrompts, diffFiles, providerSessionId, updatedAtMs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        title = try c.decode(String.self, forKey: .title)
        projectId = try c.decodeIfPresent(String.self, forKey: .projectId)
        groupLabel = try c.decode(String.self, forKey: .groupLabel)
        modelName = try c.decode(String.self, forKey: .modelName)
        updatedAt = try c.decode(String.self, forKey: .updatedAt)
        messages = try c.decodeIfPresent([ChatMessage].self, forKey: .messages) ?? []
        providerName = try c.decode(String.self, forKey: .providerName)
        reasoningEffort = try c.decode(ReasoningEffort.self, forKey: .reasoningEffort)
        permission = try c.decode(ModelPermission.self, forKey: .permission)
        fastMode = try c.decode(Bool.self, forKey: .fastMode)
        planMode = try c.decode(Bool.self, forKey: .planMode)
        multiAgentMode = try c.decode(Bool.self, forKey: .multiAgentMode)
        forkedFromLabel = try c.decodeIfPresent(String.self, forKey: .forkedFromLabel)
        compactedTokensSaved = try c.decode(Int.self, forKey: .compactedTokensSaved)
        isPinned = try c.decode(Bool.self, forKey: .isPinned)
        isArchived = try c.decode(Bool.self, forKey: .isArchived)
        isLocked = try c.decode(Bool.self, forKey: .isLocked)
        isRunning = try c.decode(Bool.self, forKey: .isRunning)
        activeMessageId = try c.decodeIfPresent(String.self, forKey: .activeMessageId)
        hasUnreadCompletion = try c.decode(Bool.self, forKey: .hasUnreadCompletion)
        parentSessionId = try c.decodeIfPresent(String.self, forKey: .parentSessionId)
        subagentStatus = try c.decode(SubAgentStatus.self, forKey: .subagentStatus)
        subagentRoleBadge = try c.decodeIfPresent(String.self, forKey: .subagentRoleBadge)
        isolationBadge = try c.decodeIfPresent(String.self, forKey: .isolationBadge)
        diffAdded = try c.decode(Int.self, forKey: .diffAdded)
        diffRemoved = try c.decode(Int.self, forKey: .diffRemoved)
        durationLabel = try c.decodeIfPresent(String.self, forKey: .durationLabel)
        draftText = try c.decode(String.self, forKey: .draftText)
        stagedAttachments = try c.decodeIfPresent([ComposerAttachment].self, forKey: .stagedAttachments) ?? []
        hasCustomTitle = try c.decode(Bool.self, forKey: .hasCustomTitle)
        messageSeq = try c.decode(Int.self, forKey: .messageSeq)
        sectionName = try c.decodeIfPresent(String.self, forKey: .sectionName)
        worktreeStrategy = try c.decodeIfPresent(String.self, forKey: .worktreeStrategy)
        queuedPrompts = try c.decodeIfPresent([BotQueuedPrompt].self, forKey: .queuedPrompts) ?? []
        diffFiles = try c.decodeIfPresent([ProjectDiffFile].self, forKey: .diffFiles) ?? []
        providerSessionId = try c.decodeIfPresent(String.self, forKey: .providerSessionId)
        updatedAtMs = try c.decodeIfPresent(Int64.self, forKey: .updatedAtMs)
    }

    public init(
        id: String,
        title: String,
        projectId: String?,
        groupLabel: String,
        modelName: String,
        updatedAt: String,
        messages: [ChatMessage],
        providerName: String,
        reasoningEffort: ReasoningEffort,
        permission: ModelPermission,
        fastMode: Bool,
        planMode: Bool,
        multiAgentMode: Bool,
        forkedFromLabel: String? = nil,
        compactedTokensSaved: Int = 0,
        isPinned: Bool = false,
        isArchived: Bool = false,
        isLocked: Bool = false,
        isRunning: Bool = false,
        activeMessageId: String? = nil,
        hasUnreadCompletion: Bool = false,
        parentSessionId: String? = nil,
        subagentStatus: SubAgentStatus = .COMPLETED,
        subagentRoleBadge: String? = nil,
        isolationBadge: String? = nil,
        diffAdded: Int = 0,
        diffRemoved: Int = 0,
        durationLabel: String? = nil,
        draftText: String = "",
        stagedAttachments: [ComposerAttachment] = [],
        hasCustomTitle: Bool = false,
        messageSeq: Int = 0,
        sectionName: String? = nil,
        worktreeStrategy: String? = nil,
        queuedPrompts: [BotQueuedPrompt] = [],
        diffFiles: [ProjectDiffFile] = [],
        providerSessionId: String? = nil,
        updatedAtMs: Int64? = nil
    ) {
        self.id = id
        self.title = title
        self.projectId = projectId
        self.groupLabel = groupLabel
        self.modelName = modelName
        self.updatedAt = updatedAt
        self.messages = messages
        self.providerName = providerName
        self.reasoningEffort = reasoningEffort
        self.permission = permission
        self.fastMode = fastMode
        self.planMode = planMode
        self.multiAgentMode = multiAgentMode
        self.forkedFromLabel = forkedFromLabel
        self.compactedTokensSaved = compactedTokensSaved
        self.isPinned = isPinned
        self.isArchived = isArchived
        self.isLocked = isLocked
        self.isRunning = isRunning
        self.activeMessageId = activeMessageId
        self.hasUnreadCompletion = hasUnreadCompletion
        self.parentSessionId = parentSessionId
        self.subagentStatus = subagentStatus
        self.subagentRoleBadge = subagentRoleBadge
        self.isolationBadge = isolationBadge
        self.diffAdded = diffAdded
        self.diffRemoved = diffRemoved
        self.durationLabel = durationLabel
        self.draftText = draftText
        self.stagedAttachments = stagedAttachments
        self.hasCustomTitle = hasCustomTitle
        self.messageSeq = messageSeq
        self.sectionName = sectionName
        self.worktreeStrategy = worktreeStrategy
        self.queuedPrompts = queuedPrompts
        self.diffFiles = diffFiles
        self.providerSessionId = providerSessionId
        self.updatedAtMs = updatedAtMs
    }
}

public enum BotAvatarCategory: String, Codable, Sendable, CaseIterable {
    case WOODLAND, OCEAN, SKY, SAVANNA, CRITTER
}

public enum BotAvatarStyle: String, Codable, Sendable, CaseIterable {
    case KITSUNE_FOX, MOCHI_BUNNY, SHIBA_INU, NEKO_CAT, BAMBOO_PANDA
    case RED_PANDA, RACCOON_BANDIT, TEDDY_BEAR, KOALA_NAP, CHIPMUNK_PUFF
    case PENGUIN_PIP, BABY_SEAL, SEA_OTTER, ORCA_WHALE, NARWHAL_STAR
    case AXOLOTL_GILL, PUFFER_ROUND, OCTO_TAKOYAKI, JELLY_FLOAT, DOLPHIN_WAVE
    case WISE_OWL, DUCKLING_QUACK, COCKATIEL_CREST, SWAN_CROWN, TOUCAN_TROPIC
    case KIWI_BERRY, BAT_ECHO, HUMMING_ZIP, FLAMINGO_PINK, CROW_SHADOW
    case CAPYBARA_ZEN, CORGI_LOAF, LOP_LAMB, HIGHLAND_CALF, PIGLET_BOOP
    case GIRAFFE_SPOT, LION_MANE, ELEPHANT_TRUNK, FENNEC_RADAR, DEER_FAWN
    case FROG_RIBBIT, CHAMELEON_CURL, TURTLE_SHELL, HONEY_BEE, LADYBUG_DOT
    case SNAIL_COZY, BABY_DINO, TRICERA_HORN, BABY_DRAGON, UNICORN_PUFF
}

public struct BotAvatarMeta: Identifiable, Codable, Equatable, Sendable {
    public var id: BotAvatarStyle { style }
    public var style: BotAvatarStyle
    public var label: String
    public var category: BotAvatarCategory
    public var defaultColor: String

    public init(style: BotAvatarStyle, label: String, category: BotAvatarCategory, defaultColor: String) {
        self.style = style
        self.label = label
        self.category = category
        self.defaultColor = defaultColor
    }
}

public enum BotProactiveMode: String, Codable, Equatable, Sendable, CaseIterable {
    case OFF
    case IMPORTANT_ONLY
    case SMART

    public var label: String {
        switch self {
        case .OFF: return L("关闭", "Off")
        case .IMPORTANT_ONLY: return L("仅重要", "Important")
        case .SMART: return L("智能推荐", "Smart")
        }
    }

    public var hint: String {
        switch self {
        case .OFF: return L("不主动发言，仅在提问时回复", "Only replies when you message")
        case .IMPORTANT_ONLY: return L("仅在发现进展冲突、风险或待办时提醒", "Alerts only for blockers, risks, or follow-ups")
        case .SMART: return L("结合记忆、进展与检索，主动分享有用内容", "Shares timely insights from memory, workspace & web")
        }
    }
}

public func proactiveEffectiveTodaySent(count: Int, lastSentAtMs: Int64, now: Date = Date()) -> Int {
    guard count > 0, lastSentAtMs > 0 else { return 0 }
    let sentDate = Date(timeIntervalSince1970: Double(lastSentAtMs) / 1000.0)
    return Calendar.current.isDate(sentDate, inSameDayAs: now) ? count : 0
}

public func proactiveEstimatedGapLabel(dailyLimit: Int, quietHours: String) -> String {
    let limit = min(12, max(1, dailyLimit))
    var activeMin = 24 * 60
    let trimmed = quietHours.trimmingCharacters(in: .whitespacesAndNewlines)
    if !trimmed.isEmpty, trimmed.caseInsensitiveCompare("OFF") != .orderedSame,
       trimmed.caseInsensitiveCompare("NONE") != .orderedSame, trimmed != "关闭" {
        let parts = trimmed.split(separator: "-")
        if parts.count == 2 {
            func parseHM(_ s: Substring) -> Int? {
                let p = s.trimmingCharacters(in: .whitespaces).split(separator: ":")
                guard p.count == 2, let h = Int(p[0]), let m = Int(p[1]),
                      (0...23).contains(h), (0...59).contains(m) else { return nil }
                return h * 60 + m
            }
            if let sm = parseHM(parts[0]), let em = parseHM(parts[1]), sm != em {
                let quiet = sm < em ? (em - sm) : (24 * 60 - sm + em)
                activeMin = max(120, 24 * 60 - quiet)
            }
        }
    }
    let gapMin = min(360, max(30, Int(Double(activeMin) / Double(limit) * 0.65)))
    if gapMin < 60 {
        return L("约每 \(gapMin) 分钟", "~\(gapMin)m min gap")
    }
    let h = gapMin / 60
    let m = gapMin % 60
    if m == 0 {
        return L("约每 \(h) 小时", "~\(h)h min gap")
    }
    return L("约每 \(h) 小时 \(m) 分", "~\(h)h \(m)m gap")
}

public func localizedProactiveKindBadge(_ raw: String?) -> String? {
    switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "ceo_radar": return L("全局雷达", "CEO Radar")
    case "memory_echo": return L("记忆回响", "Memory Echo")
    case "serendipity": return L("灵感火花", "Spark")
    case "delight": return L("小彩蛋", "Delight")
    default: return nil
    }
}

public struct BotContact: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var roleTag: String
    public var category: String
    public var model: String
    public var avatarColor: String
    public var avatarGlyph: String
    public var isStarred: Bool
    public var statusText: String
    public var handle: String
    public var hostId: String
    public var providerName: String
    public var fallbackModel: String
    public var effort: ReasoningEffort
    public var permission: ModelPermission
    public var roleKind: BotRoleKind
    public var workspacePath: String
    public var runState: BotRunState
    public var skills: [String]
    public var memories: [String]
    public var cronLabel: String?
    public var authorizedPeerIds: [String]
    public var avatarStyle: BotAvatarStyle
    public var soulPrompt: String
    public var fastMode: Bool
    public var memoryMarkdown: String
    public var autoUpdateMemory: Bool
    public var memoryUpdatedAt: String
    public var replyRhythm: BotReplyRhythm
    public var proactiveMode: BotProactiveMode
    public var proactiveDailyLimit: Int
    public var proactiveScoutProvider: String
    public var proactiveScoutModel: String
    public var proactiveScoutEffort: ReasoningEffort
    public var proactiveScoutPermission: ModelPermission
    public var proactiveScoutFastMode: Bool
    public var proactiveQuietHours: String
    public var proactiveFocus: String
    public var proactiveTodaySent: Int
    public var proactiveLastSentAtMs: Int64
    public var proactiveLastStatus: String

    enum CodingKeys: String, CodingKey {
        case id, name, roleTag, category, model, avatarColor, avatarGlyph, isStarred, statusText, handle, hostId
        case providerName, fallbackModel, effort, permission, roleKind, workspacePath, runState, skills, memories
        case cronLabel, authorizedPeerIds, avatarStyle, soulPrompt, fastMode, memoryMarkdown, autoUpdateMemory
        case memoryUpdatedAt, replyRhythm
        case proactiveMode, proactiveDailyLimit, proactiveScoutProvider, proactiveScoutModel
        case proactiveScoutEffort, proactiveScoutPermission, proactiveScoutFastMode, proactiveQuietHours
        case proactiveFocus, proactiveTodaySent, proactiveLastSentAtMs, proactiveLastStatus
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        roleTag = try c.decodeIfPresent(String.self, forKey: .roleTag) ?? ""
        category = try c.decodeIfPresent(String.self, forKey: .category) ?? ""
        model = try c.decodeIfPresent(String.self, forKey: .model) ?? "Claude 4.6 Opus"
        avatarColor = try c.decodeIfPresent(String.self, forKey: .avatarColor) ?? "#171922"
        avatarGlyph = try c.decodeIfPresent(String.self, forKey: .avatarGlyph) ?? "M"
        isStarred = try c.decodeIfPresent(Bool.self, forKey: .isStarred) ?? false
        statusText = try c.decodeIfPresent(String.self, forKey: .statusText) ?? "在线"
        handle = try c.decodeIfPresent(String.self, forKey: .handle) ?? "@bot"
        hostId = try c.decodeIfPresent(String.self, forKey: .hostId) ?? "dev_macbook_host"
        providerName = try c.decodeIfPresent(String.self, forKey: .providerName) ?? "Claude"
        fallbackModel = try c.decodeIfPresent(String.self, forKey: .fallbackModel) ?? "GPT-5.4 Pro"
        effort = try c.decodeIfPresent(ReasoningEffort.self, forKey: .effort) ?? .HIGH
        permission = try c.decodeIfPresent(ModelPermission.self, forKey: .permission) ?? .AUTO_EDIT
        roleKind = try c.decodeIfPresent(BotRoleKind.self, forKey: .roleKind) ?? .SPECIALIST
        workspacePath = try c.decodeIfPresent(String.self, forKey: .workspacePath) ?? "~/Workspace"
        runState = try c.decodeIfPresent(BotRunState.self, forKey: .runState) ?? .IDLE
        skills = try c.decodeIfPresent([String].self, forKey: .skills) ?? []
        memories = try c.decodeIfPresent([String].self, forKey: .memories) ?? []
        cronLabel = try c.decodeIfPresent(String.self, forKey: .cronLabel)
        authorizedPeerIds = try c.decodeIfPresent([String].self, forKey: .authorizedPeerIds) ?? []
        avatarStyle = try c.decodeIfPresent(BotAvatarStyle.self, forKey: .avatarStyle) ?? .WISE_OWL
        soulPrompt = try c.decodeIfPresent(String.self, forKey: .soulPrompt) ?? ""
        fastMode = try c.decodeIfPresent(Bool.self, forKey: .fastMode) ?? false
        memoryMarkdown = try c.decodeIfPresent(String.self, forKey: .memoryMarkdown) ?? ""
        autoUpdateMemory = try c.decodeIfPresent(Bool.self, forKey: .autoUpdateMemory) ?? true
        memoryUpdatedAt = try c.decodeIfPresent(String.self, forKey: .memoryUpdatedAt) ?? "对话自动同步"
        replyRhythm = try c.decodeIfPresent(BotReplyRhythm.self, forKey: .replyRhythm) ?? .EFFICIENT
        let defaultProactive: BotProactiveMode = (roleKind == .DISPATCHER || id == "bot_chief") ? .SMART : .OFF
        if let rawPM = try c.decodeIfPresent(String.self, forKey: .proactiveMode), !rawPM.isEmpty,
           let parsedPM = BotProactiveMode(rawValue: rawPM.uppercased()) {
            proactiveMode = parsedPM
        } else {
            proactiveMode = defaultProactive
        }
        let rawLimit = try c.decodeIfPresent(Int.self, forKey: .proactiveDailyLimit) ?? 0
        proactiveDailyLimit = rawLimit > 0 ? min(12, max(1, rawLimit)) : 2
        proactiveScoutProvider = try c.decodeIfPresent(String.self, forKey: .proactiveScoutProvider) ?? ""
        proactiveScoutModel = try c.decodeIfPresent(String.self, forKey: .proactiveScoutModel) ?? ""
        if let rawSE = try c.decodeIfPresent(String.self, forKey: .proactiveScoutEffort),
           let parsedSE = ReasoningEffort(rawValue: rawSE.uppercased()) {
            proactiveScoutEffort = parsedSE
        } else {
            proactiveScoutEffort = .LOW
        }
        if let rawSP = try c.decodeIfPresent(String.self, forKey: .proactiveScoutPermission),
           let parsedSP = ModelPermission(rawValue: rawSP.uppercased()) {
            proactiveScoutPermission = parsedSP
        } else {
            proactiveScoutPermission = .READ_ONLY
        }
        proactiveScoutFastMode = try c.decodeIfPresent(Bool.self, forKey: .proactiveScoutFastMode) ?? false
        let rawQuiet = try c.decodeIfPresent(String.self, forKey: .proactiveQuietHours) ?? ""
        proactiveQuietHours = rawQuiet.isEmpty ? "22:30-08:30" : rawQuiet
        proactiveFocus = try c.decodeIfPresent(String.self, forKey: .proactiveFocus) ?? ""
        proactiveTodaySent = try c.decodeIfPresent(Int.self, forKey: .proactiveTodaySent) ?? 0
        proactiveLastSentAtMs = try c.decodeIfPresent(Int64.self, forKey: .proactiveLastSentAtMs) ?? 0
        proactiveLastStatus = try c.decodeIfPresent(String.self, forKey: .proactiveLastStatus) ?? ""
    }

    public init(
        id: String,
        name: String,
        roleTag: String,
        category: String,
        model: String,
        avatarColor: String,
        avatarGlyph: String,
        isStarred: Bool,
        statusText: String,
        handle: String,
        hostId: String,
        providerName: String,
        fallbackModel: String,
        effort: ReasoningEffort,
        permission: ModelPermission,
        roleKind: BotRoleKind,
        workspacePath: String,
        runState: BotRunState,
        skills: [String],
        memories: [String],
        cronLabel: String? = nil,
        authorizedPeerIds: [String] = [],
        avatarStyle: BotAvatarStyle,
        soulPrompt: String,
        fastMode: Bool = false,
        memoryMarkdown: String,
        autoUpdateMemory: Bool = true,
        memoryUpdatedAt: String = "对话自动同步",
        replyRhythm: BotReplyRhythm = .EFFICIENT,
        proactiveMode: BotProactiveMode? = nil,
        proactiveDailyLimit: Int = 2,
        proactiveScoutProvider: String = "",
        proactiveScoutModel: String = "",
        proactiveScoutEffort: ReasoningEffort = .LOW,
        proactiveScoutPermission: ModelPermission = .READ_ONLY,
        proactiveScoutFastMode: Bool = false,
        proactiveQuietHours: String = "22:30-08:30",
        proactiveFocus: String = "",
        proactiveTodaySent: Int = 0,
        proactiveLastSentAtMs: Int64 = 0,
        proactiveLastStatus: String = ""
    ) {
        self.id = id
        self.name = name
        self.roleTag = roleTag
        self.category = category
        self.model = model
        self.avatarColor = avatarColor
        self.avatarGlyph = avatarGlyph
        self.isStarred = isStarred
        self.statusText = statusText
        self.handle = handle
        self.hostId = hostId
        self.providerName = providerName
        self.fallbackModel = fallbackModel
        self.effort = effort
        self.permission = permission
        self.roleKind = roleKind
        self.workspacePath = workspacePath
        self.runState = runState
        self.skills = skills
        self.memories = memories
        self.cronLabel = cronLabel
        self.authorizedPeerIds = authorizedPeerIds
        self.avatarStyle = avatarStyle
        self.soulPrompt = soulPrompt
        self.fastMode = fastMode
        self.memoryMarkdown = memoryMarkdown
        self.autoUpdateMemory = autoUpdateMemory
        self.memoryUpdatedAt = memoryUpdatedAt
        self.replyRhythm = replyRhythm
        self.proactiveMode = proactiveMode ?? ((roleKind == .DISPATCHER || id == "bot_chief") ? .SMART : .OFF)
        self.proactiveDailyLimit = proactiveDailyLimit > 0 ? min(12, max(1, proactiveDailyLimit)) : 2
        self.proactiveScoutProvider = proactiveScoutProvider
        self.proactiveScoutModel = proactiveScoutModel
        self.proactiveScoutEffort = proactiveScoutEffort
        self.proactiveScoutPermission = proactiveScoutPermission
        self.proactiveScoutFastMode = proactiveScoutFastMode
        self.proactiveQuietHours = proactiveQuietHours.isEmpty ? "22:30-08:30" : proactiveQuietHours
        self.proactiveFocus = proactiveFocus
        self.proactiveTodaySent = proactiveTodaySent
        self.proactiveLastSentAtMs = proactiveLastSentAtMs
        self.proactiveLastStatus = proactiveLastStatus
    }
}

public enum BotHistoryFilter: String, Codable, Sendable, CaseIterable {
    case ALL, MEDIA, FILES, CODE
}

public struct BotChatHistoryItem: Identifiable, Equatable, Sendable {
    public var id: String { "\(conversationId)_\(topicId ?? "main")_\(bubble.id)" }
    public var conversationId: String
    public var conversationTitle: String
    public var isGroupConversation: Bool
    public var topicId: String?
    public var topicTitle: String?
    public var bubble: BotChatBubble
    public var senderName: String
    public var speakerBot: BotContact?
    public var previewText: String

    public init(
        conversationId: String,
        conversationTitle: String,
        isGroupConversation: Bool,
        topicId: String? = nil,
        topicTitle: String? = nil,
        bubble: BotChatBubble,
        senderName: String,
        speakerBot: BotContact? = nil,
        previewText: String
    ) {
        self.conversationId = conversationId
        self.conversationTitle = conversationTitle
        self.isGroupConversation = isGroupConversation
        self.topicId = topicId
        self.topicTitle = topicTitle
        self.bubble = bubble
        self.senderName = senderName
        self.speakerBot = speakerBot
        self.previewText = previewText
    }
}

public struct BotConversation: Identifiable, Codable, Equatable, Sendable {
    public var botId: String
    public var unreadCount: Int
    public var lastTime: String
    public var messages: [BotChatBubble]
    public var id: String
    public var title: String
    public var kind: BotConvKind
    public var memberBotIds: [String]
    public var hostId: String
    public var projectId: String?
    public var isPinned: Bool
    public var isMuted: Bool
    public var runState: BotRunState
    public var liveStatusText: String?
    public var liveEmoji: String?
    public var liveAction: String?
    public var liveEye: String?
    public var discussionMode: GroupDiscussionMode
    public var topics: [BotGroupTopic]
    public var activeTopicId: String?
    public var tickets: [BotTicketItem]
    public var queuedPrompts: [BotQueuedPrompt]
    public var draftText: String
    public var sessionModelOverride: String?
    public var sessionEffortOverride: ReasoningEffort?
    public var orderSeq: Int
    public var soulPrompt: String
    public var hasCustomTitle: Bool
    public var sideChats: [BotSideChat]
    public var activeSideChatId: String?
    public var sessionProviderOverride: String?
    public var sessionPermissionOverride: ModelPermission?
    public var sessionFastModeOverride: Bool?
    public var readSeq: Int64
    public var lastReadBubbleId: String
    public var messageSeq: Int64
    public var updatedAtMs: Int64?

    enum CodingKeys: String, CodingKey {
        case botId, unreadCount, lastTime, updatedAtMs, messages, id, title, kind, memberBotIds, hostId, projectId
        case isPinned, isMuted, runState, liveStatusText, liveEmoji, liveAction, liveEye, discussionMode, topics, activeTopicId, tickets
        case queuedPrompts, draftText, sessionModelOverride, sessionEffortOverride, orderSeq, soulPrompt
        case hasCustomTitle, sideChats, activeSideChatId, sessionProviderOverride, sessionPermissionOverride
        case sessionFastModeOverride, readSeq, lastReadBubbleId, messageSeq
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        botId = try c.decodeIfPresent(String.self, forKey: .botId) ?? ""
        unreadCount = try c.decodeIfPresent(Int.self, forKey: .unreadCount) ?? 0
        lastTime = try c.decodeIfPresent(String.self, forKey: .lastTime) ?? "刚刚"
        messages = try c.decodeIfPresent([BotChatBubble].self, forKey: .messages) ?? []
        id = try c.decode(String.self, forKey: .id)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        kind = try c.decodeIfPresent(BotConvKind.self, forKey: .kind) ?? .DIRECT
        memberBotIds = try c.decodeIfPresent([String].self, forKey: .memberBotIds) ?? []
        hostId = try c.decodeIfPresent(String.self, forKey: .hostId) ?? "dev_macbook_host"
        projectId = try c.decodeIfPresent(String.self, forKey: .projectId)
        isPinned = try c.decodeIfPresent(Bool.self, forKey: .isPinned) ?? false
        isMuted = try c.decodeIfPresent(Bool.self, forKey: .isMuted) ?? false
        runState = try c.decodeIfPresent(BotRunState.self, forKey: .runState) ?? .IDLE
        liveStatusText = try c.decodeIfPresent(String.self, forKey: .liveStatusText)
        liveEmoji = try c.decodeIfPresent(String.self, forKey: .liveEmoji)
        liveAction = try c.decodeIfPresent(String.self, forKey: .liveAction)
        liveEye = try c.decodeIfPresent(String.self, forKey: .liveEye)
        discussionMode = try c.decodeIfPresent(GroupDiscussionMode.self, forKey: .discussionMode) ?? .MENTION_ONLY
        topics = try c.decodeIfPresent([BotGroupTopic].self, forKey: .topics) ?? []
        activeTopicId = try c.decodeIfPresent(String.self, forKey: .activeTopicId)
        tickets = try c.decodeIfPresent([BotTicketItem].self, forKey: .tickets) ?? []
        queuedPrompts = try c.decodeIfPresent([BotQueuedPrompt].self, forKey: .queuedPrompts) ?? []
        draftText = try c.decodeIfPresent(String.self, forKey: .draftText) ?? ""
        sessionModelOverride = try c.decodeIfPresent(String.self, forKey: .sessionModelOverride)
        sessionEffortOverride = try c.decodeIfPresent(ReasoningEffort.self, forKey: .sessionEffortOverride)
        orderSeq = try c.decodeIfPresent(Int.self, forKey: .orderSeq) ?? 500
        soulPrompt = try c.decodeIfPresent(String.self, forKey: .soulPrompt) ?? ""
        hasCustomTitle = try c.decodeIfPresent(Bool.self, forKey: .hasCustomTitle) ?? false
        sideChats = try c.decodeIfPresent([BotSideChat].self, forKey: .sideChats) ?? []
        activeSideChatId = try c.decodeIfPresent(String.self, forKey: .activeSideChatId)
        sessionProviderOverride = try c.decodeIfPresent(String.self, forKey: .sessionProviderOverride)
        sessionPermissionOverride = try c.decodeIfPresent(ModelPermission.self, forKey: .sessionPermissionOverride)
        sessionFastModeOverride = try c.decodeIfPresent(Bool.self, forKey: .sessionFastModeOverride)
        readSeq = try c.decodeIfPresent(Int64.self, forKey: .readSeq) ?? 0
        lastReadBubbleId = try c.decodeIfPresent(String.self, forKey: .lastReadBubbleId) ?? ""
        messageSeq = try c.decodeIfPresent(Int64.self, forKey: .messageSeq) ?? 0
        updatedAtMs = try c.decodeIfPresent(Int64.self, forKey: .updatedAtMs)
    }

    public init(
        botId: String,
        unreadCount: Int,
        lastTime: String,
        messages: [BotChatBubble],
        id: String,
        title: String,
        kind: BotConvKind,
        memberBotIds: [String],
        hostId: String,
        projectId: String? = nil,
        isPinned: Bool = false,
        isMuted: Bool = false,
        runState: BotRunState = .IDLE,
        liveStatusText: String? = nil,
        liveEmoji: String? = nil,
        liveAction: String? = nil,
        liveEye: String? = nil,
        discussionMode: GroupDiscussionMode = .MENTION_ONLY,
        topics: [BotGroupTopic] = [],
        activeTopicId: String? = nil,
        tickets: [BotTicketItem] = [],
        queuedPrompts: [BotQueuedPrompt] = [],
        draftText: String = "",
        sessionModelOverride: String? = nil,
        sessionEffortOverride: ReasoningEffort? = nil,
        orderSeq: Int = 500,
        soulPrompt: String = "",
        hasCustomTitle: Bool = false,
        sideChats: [BotSideChat] = [],
        activeSideChatId: String? = nil,
        sessionProviderOverride: String? = nil,
        sessionPermissionOverride: ModelPermission? = nil,
        sessionFastModeOverride: Bool? = nil,
        readSeq: Int64 = 0,
        lastReadBubbleId: String = "",
        messageSeq: Int64 = 0,
        updatedAtMs: Int64? = nil
    ) {
        self.botId = botId
        self.unreadCount = unreadCount
        self.lastTime = lastTime
        self.messages = messages
        self.id = id
        self.title = title
        self.kind = kind
        self.memberBotIds = memberBotIds
        self.hostId = hostId
        self.projectId = projectId
        self.isPinned = isPinned
        self.isMuted = isMuted
        self.runState = runState
        self.liveStatusText = liveStatusText
        self.liveEmoji = liveEmoji
        self.liveAction = liveAction
        self.liveEye = liveEye
        self.discussionMode = discussionMode
        self.topics = topics
        self.activeTopicId = activeTopicId
        self.tickets = tickets
        self.queuedPrompts = queuedPrompts
        self.draftText = draftText
        self.sessionModelOverride = sessionModelOverride
        self.sessionEffortOverride = sessionEffortOverride
        self.orderSeq = orderSeq
        self.soulPrompt = soulPrompt
        self.hasCustomTitle = hasCustomTitle
        self.sideChats = sideChats
        self.activeSideChatId = activeSideChatId
        self.sessionProviderOverride = sessionProviderOverride
        self.sessionPermissionOverride = sessionPermissionOverride
        self.sessionFastModeOverride = sessionFastModeOverride
        self.readSeq = readSeq
        self.lastReadBubbleId = lastReadBubbleId
        self.messageSeq = messageSeq
        self.updatedAtMs = updatedAtMs
    }
}

public struct QuotaSnapshot: Codable, Equatable, Sendable {
    public var planName: String
    public var remainingPercent: Int
    public var fastRequestsRemaining: Int
    public var fastRequestsTotal: Int
    public var tokenBalanceLabel: String
    public var drawingCredits: Int
    public var resetCountdown: String
    public var tokensUsed: Int64

    enum CodingKeys: String, CodingKey {
        case planName, remainingPercent, fastRequestsRemaining, fastRequestsTotal
        case tokenBalanceLabel, drawingCredits, resetCountdown, tokensUsed
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        planName = try c.decode(String.self, forKey: .planName)
        remainingPercent = try c.decode(Int.self, forKey: .remainingPercent)
        fastRequestsRemaining = try c.decode(Int.self, forKey: .fastRequestsRemaining)
        fastRequestsTotal = try c.decode(Int.self, forKey: .fastRequestsTotal)
        tokenBalanceLabel = try c.decode(String.self, forKey: .tokenBalanceLabel)
        drawingCredits = try c.decode(Int.self, forKey: .drawingCredits)
        resetCountdown = try c.decode(String.self, forKey: .resetCountdown)
        tokensUsed = try c.decodeIfPresent(Int64.self, forKey: .tokensUsed) ?? 0
    }

    public init(
        planName: String,
        remainingPercent: Int,
        fastRequestsRemaining: Int,
        fastRequestsTotal: Int,
        tokenBalanceLabel: String,
        drawingCredits: Int,
        resetCountdown: String,
        tokensUsed: Int64 = 0
    ) {
        self.planName = planName
        self.remainingPercent = remainingPercent
        self.fastRequestsRemaining = fastRequestsRemaining
        self.fastRequestsTotal = fastRequestsTotal
        self.tokenBalanceLabel = tokenBalanceLabel
        self.drawingCredits = drawingCredits
        self.resetCountdown = resetCountdown
        self.tokensUsed = tokensUsed
    }
}

public struct ProviderUserConfig: Codable, Equatable, Sendable {
    public var provider: String
    public var baseUrl: String
    public var defaultModel: String
    public var customModels: [String]
    public var hasApiKey: Bool

    enum CodingKeys: String, CodingKey {
        case provider, baseUrl, defaultModel, customModels, hasApiKey
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        provider = try c.decodeIfPresent(String.self, forKey: .provider) ?? ""
        baseUrl = try c.decodeIfPresent(String.self, forKey: .baseUrl) ?? ""
        defaultModel = try c.decodeIfPresent(String.self, forKey: .defaultModel) ?? ""
        customModels = try c.decodeIfPresent([String].self, forKey: .customModels) ?? []
        hasApiKey = try c.decodeIfPresent(Bool.self, forKey: .hasApiKey) ?? false
    }

    public init(provider: String, baseUrl: String = "", defaultModel: String = "", customModels: [String] = [], hasApiKey: Bool = false) {
        self.provider = provider
        self.baseUrl = baseUrl
        self.defaultModel = defaultModel
        self.customModels = customModels
        self.hasApiKey = hasApiKey
    }
}

public struct WorkspaceScript: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var command: String
    public var category: String
    public var isRunning: Bool
    public var pid: Int
    public var lastOutput: String

    enum CodingKeys: String, CodingKey {
        case id, name, command, category, icon, isRunning, status, pid, lastOutput, recentLogs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        command = try c.decodeIfPresent(String.self, forKey: .command) ?? ""
        let cat = try c.decodeIfPresent(String.self, forKey: .category)
        let ico = try c.decodeIfPresent(String.self, forKey: .icon)
        category = (cat?.isEmpty == false ? cat : ico) ?? "dev"
        let runningFlag = try c.decodeIfPresent(Bool.self, forKey: .isRunning)
        let statusStr = (try c.decodeIfPresent(String.self, forKey: .status) ?? "").lowercased()
        isRunning = runningFlag ?? (statusStr == "running")
        pid = try c.decodeIfPresent(Int.self, forKey: .pid) ?? 0
        let outStr = try c.decodeIfPresent(String.self, forKey: .lastOutput)
        let logs = try c.decodeIfPresent([String].self, forKey: .recentLogs) ?? []
        lastOutput = (outStr?.isEmpty == false ? outStr : (logs.isEmpty ? "" : logs.joined(separator: "\n"))) ?? ""
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(name, forKey: .name)
        try c.encode(command, forKey: .command)
        try c.encode(category, forKey: .category)
        try c.encode(isRunning, forKey: .isRunning)
        try c.encode(pid, forKey: .pid)
        try c.encode(lastOutput, forKey: .lastOutput)
    }

    public init(id: String, name: String, command: String, category: String = "dev", isRunning: Bool = false, pid: Int = 0, lastOutput: String = "") {
        self.id = id
        self.name = name
        self.command = command
        self.category = category
        self.isRunning = isRunning
        self.pid = pid
        self.lastOutput = lastOutput
    }
}

public struct GitStatusSummary: Codable, Equatable, Sendable {
    public var branch: String
    public var ahead: Int
    public var behind: Int
    public var dirtyCount: Int
    public var branches: [String]
    public var hasGhCli: Bool

    enum CodingKeys: String, CodingKey {
        case branch, ahead, behind, dirtyCount, branches, hasGhCli
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        branch = try c.decodeIfPresent(String.self, forKey: .branch) ?? "main"
        ahead = try c.decodeIfPresent(Int.self, forKey: .ahead) ?? 0
        behind = try c.decodeIfPresent(Int.self, forKey: .behind) ?? 0
        dirtyCount = try c.decodeIfPresent(Int.self, forKey: .dirtyCount) ?? 0
        branches = try c.decodeIfPresent([String].self, forKey: .branches) ?? []
        hasGhCli = try c.decodeIfPresent(Bool.self, forKey: .hasGhCli) ?? false
    }

    public init(branch: String = "main", ahead: Int = 0, behind: Int = 0, dirtyCount: Int = 0, branches: [String] = [], hasGhCli: Bool = false) {
        self.branch = branch
        self.ahead = ahead
        self.behind = behind
        self.dirtyCount = dirtyCount
        self.branches = branches
        self.hasGhCli = hasGhCli
    }
}

public struct PullRequestSummary: Identifiable, Codable, Equatable, Sendable {
    public var id: Int { number }
    public var number: Int
    public var title: String
    public var state: String
    public var headRefName: String
    public var url: String
    public var author: String

    enum CodingKeys: String, CodingKey {
        case number, title, state, headRefName, branch, url, author
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        number = try c.decodeIfPresent(Int.self, forKey: .number) ?? 0
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        state = try c.decodeIfPresent(String.self, forKey: .state) ?? "OPEN"
        let head = try c.decodeIfPresent(String.self, forKey: .headRefName)
        let br = try c.decodeIfPresent(String.self, forKey: .branch)
        headRefName = (head?.isEmpty == false ? head : br) ?? ""
        url = try c.decodeIfPresent(String.self, forKey: .url) ?? ""
        author = try c.decodeIfPresent(String.self, forKey: .author) ?? ""
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(number, forKey: .number)
        try c.encode(title, forKey: .title)
        try c.encode(state, forKey: .state)
        try c.encode(headRefName, forKey: .headRefName)
        try c.encode(url, forKey: .url)
        try c.encode(author, forKey: .author)
    }
}

public struct IssueSummary: Identifiable, Codable, Equatable, Sendable {
    public var id: Int { number }
    public var number: Int
    public var title: String
    public var state: String
    public var url: String

    enum CodingKeys: String, CodingKey {
        case number, title, state, url
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        number = try c.decodeIfPresent(Int.self, forKey: .number) ?? 0
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        state = try c.decodeIfPresent(String.self, forKey: .state) ?? "OPEN"
        url = try c.decodeIfPresent(String.self, forKey: .url) ?? ""
    }
}

public enum HostOsKind: String, Codable, Sendable, CaseIterable {
    case MACOS, LINUX, WINDOWS
}

public struct ConnectedDevice: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var platform: String
    public var statusLabel: String
    public var isCurrent: Bool
    public var osKind: HostOsKind

    public init(id: String, name: String, platform: String, statusLabel: String, isCurrent: Bool, osKind: HostOsKind) {
        self.id = id
        self.name = name
        self.platform = platform
        self.statusLabel = statusLabel
        self.isCurrent = isCurrent
        self.osKind = osKind
    }
}

public enum PinnableKind: String, Codable, Sendable, CaseIterable {
    case FEATURE, PROJECT
}

public struct PinnableTile: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var subtitle: String
    public var badge: String
    public var icon: AppIconName
    public var accentColor: String
    public var kind: PinnableKind
    public var targetId: String

    public init(
        id: String,
        title: String,
        subtitle: String,
        badge: String,
        icon: AppIconName,
        accentColor: String,
        kind: PinnableKind,
        targetId: String
    ) {
        self.id = id
        self.title = title
        self.subtitle = subtitle
        self.badge = badge
        self.icon = icon
        self.accentColor = accentColor
        self.kind = kind
        self.targetId = targetId
    }
}

public struct MiniProgramItem: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var category: String
    public var summary: String
    public var icon: AppIconName
    public var accentColor: String

    public init(id: String, name: String, category: String, summary: String, icon: AppIconName, accentColor: String) {
        self.id = id
        self.name = name
        self.category = category
        self.summary = summary
        self.icon = icon
        self.accentColor = accentColor
    }
}

public struct PluginExtension: Identifiable, Codable, Equatable, Sendable {
    public var id: String
    public var name: String
    public var description: String
    public var category: String
    public var isEnabled: Bool
    public var accentColor: String

    enum CodingKeys: String, CodingKey {
        case id, name, description, category, isEnabled, accentColor
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(String.self, forKey: .id) ?? ""
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? ""
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        category = try c.decodeIfPresent(String.self, forKey: .category) ?? "通用"
        isEnabled = try c.decodeIfPresent(Bool.self, forKey: .isEnabled) ?? false
        accentColor = try c.decodeIfPresent(String.self, forKey: .accentColor) ?? "#4F46E5"
    }

    public init(id: String, name: String, description: String, category: String, isEnabled: Bool, accentColor: String) {
        self.id = id
        self.name = name
        self.description = description
        self.category = category
        self.isEnabled = isEnabled
        self.accentColor = accentColor
    }
}

public enum SearchImageSource: String, Equatable, Sendable {
    case STUDIO_ARTWORK
    case CHAT_ATTACHMENT
    case BOT_ATTACHMENT

    public var label: String {
        switch self {
        case .STUDIO_ARTWORK: return L("AI 绘画", "AI Drawing")
        case .CHAT_ATTACHMENT: return L("聊天图片", "Chat Image")
        case .BOT_ATTACHMENT: return L("Bot 图片", "Bot Image")
        }
    }
}

public enum SearchImageScopeFilter: String, Equatable, Sendable, CaseIterable {
    case ALL, STUDIO_ONLY, CONVERSATION_ONLY
}

public enum SearchBotScopeFilter: String, Equatable, Sendable, CaseIterable {
    case ALL, CONTACTS_ONLY, MESSAGES_ONLY
}

public enum SearchToolScopeFilter: String, Equatable, Sendable, CaseIterable {
    case ALL, STUDIOS_ONLY, ENABLED_PLUGINS_ONLY
}

public struct SearchFilterOptions: Equatable, Sendable {
    public var includeArchivedChats: Bool
    public var imageScope: SearchImageScopeFilter
    public var botScope: SearchBotScopeFilter
    public var toolScope: SearchToolScopeFilter

    public init(
        includeArchivedChats: Bool = true,
        imageScope: SearchImageScopeFilter = .ALL,
        botScope: SearchBotScopeFilter = .ALL,
        toolScope: SearchToolScopeFilter = .ALL
    ) {
        self.includeArchivedChats = includeArchivedChats
        self.imageScope = imageScope
        self.botScope = botScope
        self.toolScope = toolScope
    }

    public func hasActiveFilter(for category: SearchCategory) -> Bool {
        switch category {
        case .ALL, .CHATS: return !includeArchivedChats
        case .BOTS: return botScope != .ALL
        case .IMAGES: return imageScope != .ALL
        case .TOOLS: return toolScope != .ALL
        default: return false
        }
    }
}

public struct SearchImageHit: Identifiable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var subtitle: String
    public var source: SearchImageSource
    public var fileName: String
    public var localPath: String?
    public var remotePath: String?
    public var sessionId: String?
    public var botConversationId: String?
    public var botTopicId: String?
    public var botBubbleId: String?
    public var createdAtMs: Int64

    public init(
        id: String,
        title: String,
        subtitle: String,
        source: SearchImageSource,
        fileName: String,
        localPath: String? = nil,
        remotePath: String? = nil,
        sessionId: String? = nil,
        botConversationId: String? = nil,
        botTopicId: String? = nil,
        botBubbleId: String? = nil,
        createdAtMs: Int64 = 0
    ) {
        self.id = id
        self.title = title
        self.subtitle = subtitle
        self.source = source
        self.fileName = fileName
        self.localPath = localPath
        self.remotePath = remotePath
        self.sessionId = sessionId
        self.botConversationId = botConversationId
        self.botTopicId = botTopicId
        self.botBubbleId = botBubbleId
        self.createdAtMs = createdAtMs
    }
}

public struct SearchDocumentHit: Identifiable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var subtitle: String
    public var extensionBadge: String
    public var localPath: String?
    public var remotePath: String?
    public var diffPath: String?
    public var sessionId: String?
    public var botConversationId: String?
    public var botTopicId: String?
    public var botBubbleId: String?
    public var createdAtMs: Int64

    public init(
        id: String,
        title: String,
        subtitle: String,
        extensionBadge: String,
        localPath: String? = nil,
        remotePath: String? = nil,
        diffPath: String? = nil,
        sessionId: String? = nil,
        botConversationId: String? = nil,
        botTopicId: String? = nil,
        botBubbleId: String? = nil,
        createdAtMs: Int64 = 0
    ) {
        self.id = id
        self.title = title
        self.subtitle = subtitle
        self.extensionBadge = extensionBadge
        self.localPath = localPath
        self.remotePath = remotePath
        self.diffPath = diffPath
        self.sessionId = sessionId
        self.botConversationId = botConversationId
        self.botTopicId = botTopicId
        self.botBubbleId = botBubbleId
        self.createdAtMs = createdAtMs
    }
}

public struct SearchBotMessageHit: Identifiable, Equatable, Sendable {
    public var id: String
    public var conversationId: String
    public var conversationTitle: String
    public var isGroup: Bool
    public var topicId: String?
    public var topicTitle: String?
    public var sideChatId: String?
    public var sideChatTitle: String?
    public var bubbleId: String
    public var senderName: String
    public var speakerBot: BotContact?
    public var snippet: String
    public var timestamp: String
    public var createdAtMs: Int64

    public init(
        id: String,
        conversationId: String,
        conversationTitle: String,
        isGroup: Bool,
        topicId: String? = nil,
        topicTitle: String? = nil,
        sideChatId: String? = nil,
        sideChatTitle: String? = nil,
        bubbleId: String,
        senderName: String,
        speakerBot: BotContact? = nil,
        snippet: String,
        timestamp: String,
        createdAtMs: Int64 = 0
    ) {
        self.id = id
        self.conversationId = conversationId
        self.conversationTitle = conversationTitle
        self.isGroup = isGroup
        self.topicId = topicId
        self.topicTitle = topicTitle
        self.sideChatId = sideChatId
        self.sideChatTitle = sideChatTitle
        self.bubbleId = bubbleId
        self.senderName = senderName
        self.speakerBot = speakerBot
        self.snippet = snippet
        self.timestamp = timestamp
        self.createdAtMs = createdAtMs
    }
}

public enum SearchToolKind: String, Equatable, Sendable {
    case STUDIO
    case PLUGIN
}

public struct SearchToolHit: Identifiable, Equatable, Sendable {
    public var id: String
    public var kind: SearchToolKind
    public var title: String
    public var subtitle: String
    public var badge: String
    public var icon: AppIconName
    public var accentHex: String
    public var tile: PinnableTile?
    public var plugin: PluginExtension?

    public init(
        id: String,
        kind: SearchToolKind,
        title: String,
        subtitle: String,
        badge: String,
        icon: AppIconName,
        accentHex: String,
        tile: PinnableTile? = nil,
        plugin: PluginExtension? = nil
    ) {
        self.id = id
        self.kind = kind
        self.title = title
        self.subtitle = subtitle
        self.badge = badge
        self.icon = icon
        self.accentHex = accentHex
        self.tile = tile
        self.plugin = plugin
    }
}

public struct WorkspaceSearchResult: Equatable, Sendable {
    public var projects: [ProjectItem]
    public var scheduledTasks: [ScheduledTaskItem]
    public var sessions: [ChatSession]
    public var sessionSnippets: [String: String]
    public var bots: [BotContact]
    public var botMessages: [SearchBotMessageHit]
    public var images: [SearchImageHit]
    public var documents: [SearchDocumentHit]
    public var miniPrograms: [MiniProgramItem]
    public var tools: [SearchToolHit]

    public var isEmpty: Bool {
        projects.isEmpty && scheduledTasks.isEmpty && sessions.isEmpty &&
        bots.isEmpty && botMessages.isEmpty && images.isEmpty &&
        documents.isEmpty && miniPrograms.isEmpty && tools.isEmpty
    }

    public init(
        projects: [ProjectItem] = [],
        scheduledTasks: [ScheduledTaskItem] = [],
        sessions: [ChatSession] = [],
        sessionSnippets: [String: String] = [:],
        bots: [BotContact] = [],
        botMessages: [SearchBotMessageHit] = [],
        images: [SearchImageHit] = [],
        documents: [SearchDocumentHit] = [],
        miniPrograms: [MiniProgramItem] = [],
        tools: [SearchToolHit] = []
    ) {
        self.projects = projects
        self.scheduledTasks = scheduledTasks
        self.sessions = sessions
        self.sessionSnippets = sessionSnippets
        self.bots = bots
        self.botMessages = botMessages
        self.images = images
        self.documents = documents
        self.miniPrograms = miniPrograms
        self.tools = tools
    }
}

public struct RecentMediaCardItem: Identifiable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var subtitle: String
    public var isImage: Bool
    public var badge: String
    public var localPath: String?
    public var remotePath: String?
    public var createdAtMs: Int64
    public var imageHit: SearchImageHit?
    public var documentHit: SearchDocumentHit?

    public init(
        id: String,
        title: String,
        subtitle: String,
        isImage: Bool,
        badge: String,
        localPath: String? = nil,
        remotePath: String? = nil,
        createdAtMs: Int64 = 0,
        imageHit: SearchImageHit? = nil,
        documentHit: SearchDocumentHit? = nil
    ) {
        self.id = id
        self.title = title
        self.subtitle = subtitle
        self.isImage = isImage
        self.badge = badge
        self.localPath = localPath
        self.remotePath = remotePath
        self.createdAtMs = createdAtMs
        self.imageHit = imageHit
        self.documentHit = documentHit
    }
}

public enum RightInspectorTab: String, Codable, Sendable, CaseIterable {
    case DIFF, AGENTS, INFO
}

public enum BotViewMode: String, Codable, Sendable, CaseIterable {
    case CHAT, PROFILE, GROUP_PROFILE, CREATE_BOT, CREATE_GROUP
}

public enum BotNavEntry: Equatable, Sendable {
    case chat(conversationId: String)
    case botProfile(botId: String)
    case groupProfile(conversationId: String)
    case createBot
    case createGroup
    case contacts
}

public struct NotificationNavigationTarget: Equatable, Sendable {
    public var targetType: String // "bot" | "session" | "device" | ""
    public var targetId: String
    public var topicId: String
    public var sideChatId: String
    public var bubbleId: String
    public var senderId: String
    public var kind: String

    public init(
        targetType: String = "",
        targetId: String = "",
        topicId: String = "",
        sideChatId: String = "",
        bubbleId: String = "",
        senderId: String = "",
        kind: String = ""
    ) {
        self.targetType = targetType
        self.targetId = targetId
        self.topicId = topicId
        self.sideChatId = sideChatId
        self.bubbleId = bubbleId
        self.senderId = senderId
        self.kind = kind
    }

    public var isNavigable: Bool {
        !targetId.isEmpty || targetType == "device" || kind == "deviceApprovalRequired"
    }
}

public struct ToastItem: Identifiable, Equatable, Sendable {
    public var id: String
    public var message: String
    public var senderTitle: String?
    public var detailBody: String?
    public var avatarStyle: BotAvatarStyle?
    public var avatarColor: String?
    public var fallbackGlyph: String?
    public var navigationTarget: NotificationNavigationTarget?

    public init(
        id: String,
        message: String,
        senderTitle: String? = nil,
        detailBody: String? = nil,
        avatarStyle: BotAvatarStyle? = nil,
        avatarColor: String? = nil,
        fallbackGlyph: String? = nil,
        navigationTarget: NotificationNavigationTarget? = nil
    ) {
        self.id = id
        self.message = message
        self.senderTitle = senderTitle
        self.detailBody = detailBody
        self.avatarStyle = avatarStyle
        self.avatarColor = avatarColor
        self.fallbackGlyph = fallbackGlyph
        self.navigationTarget = navigationTarget
    }
}

public enum QuoteTarget: String, Codable, Sendable {
    case CHAT, BOT
}

public struct ComposerQuoteInject: Equatable, Sendable {
    public var seq: Int
    public var target: QuoteTarget
    public var text: String

    public init(seq: Int, target: QuoteTarget, text: String) {
        self.seq = seq
        self.target = target
        self.text = text
    }
}

public struct AppState: Codable, Equatable, Sendable {
    public var activeDockId: String
    public var chatSubPage: ChatSubPage
    public var activeSessionId: String
    public var lastStandaloneSessionId: String
    public var viewingProjectId: String?
    public var returnToProjectsHubOnBack: Bool

    public var activeBotSubTab: BotSubTab
    public var activeBotConversationId: String?
    public var botViewMode: BotViewMode
    public var viewingBotProfileId: String?
    public var viewingGroupProfileConvId: String?
    public var botListFilter: BotListFilter
    public var botSearchQuery: String
    public var showOtherDevices: Bool
    public var pendingBotJumpBubbleId: String?

    public var themeMode: ThemeMode
    public var chatFontScale: ChatFontScale
    public var codeWordWrap: Bool
    public var defaultWorkspaceIsolation: WorkspaceIsolationMode
    public var sessionIsolationOverrides: [String: WorkspaceIsolationMode]
    public var defaultProjectsRootPath: String
    public var worktreeLocationMode: WorktreeLocationMode
    public var defaultBranchPrefix: String
    public var autoInitGitOnCreate: Bool
    public var autoPullBeforeWorktree: Bool
    public var hapticsEnabled: Bool
    public var notifyOnApprovalRequired: Bool
    public var notifyOnTaskComplete: Bool
    public var keepBackgroundStreamAlive: Bool
    public var localCacheBytes: Int

    public var defaultProviderName: String
    public var defaultModelName: String
    public var defaultReasoningEffort: ReasoningEffort
    public var defaultModelPermission: ModelPermission
    public var defaultFastMode: Bool
    public var defaultPlanMode: Bool
    public var defaultMultiAgentMode: Bool

    public var miniProgramScheme: MiniProgramScheme
    public var activeMiniProgram: MiniProgramItem?

    public var dockItems: [DockBarItem]
    public var projects: [ProjectItem]
    public var sessions: [ChatSession]
    public var bots: [BotContact]
    public var botConversations: [BotConversation]
    public var quota: QuotaSnapshot
    public var connectedDevices: [ConnectedDevice]
    public var providerSubscriptions: [ProviderSubscriptionState]
    public var pinnableTiles: [PinnableTile]
    public var miniPrograms: [MiniProgramItem]
    public var plugins: [PluginExtension]
    public var scheduledTasks: [ScheduledTaskItem]
    public var projectDrafts: [String: String]
    public var projectAttachments: [String: [ComposerAttachment]]

    public var sidebarOpen: Bool
    public var rightPaneOpen: Bool
    public var rightInspectorTab: RightInspectorTab
    public var settingsOpen: Bool
    public var settingsCategory: SettingsCategory
    public var settingsEditingProjectId: String?
    public var searchModalOpen: Bool
    public var pairHostModalOpen: Bool
    public var activePanelSection: String
    public var customProjectSections: [String]?
    public var customSessionSections: [String]?
    public var midTurnSendModeStorage: MidTurnSendMode?
    public var midTurnSendMode: MidTurnSendMode {
        get { midTurnSendModeStorage ?? .QUEUE }
        set { midTurnSendModeStorage = newValue }
    }
    public var hasUserExplicitDefaultModelStorage: Bool?
    public var hasUserExplicitDefaultModel: Bool {
        get {
            hasUserExplicitDefaultModelStorage
                ?? (defaultProviderName != "Claude" || (defaultModelName != "Claude 4.6 Opus" && defaultModelName != "Claude 4.6 Sonnet"))
        }
        set { hasUserExplicitDefaultModelStorage = newValue }
    }
    public var hasUserExplicitDefaultPermissionStorage: Bool?
    public var hasUserExplicitDefaultPermission: Bool {
        get { hasUserExplicitDefaultPermissionStorage ?? (defaultModelPermission != .AUTO_EDIT) }
        set { hasUserExplicitDefaultPermissionStorage = newValue }
    }
    public var themeColorPresetStorage: ThemeColorPreset?
    public var themeColorPreset: ThemeColorPreset {
        get { themeColorPresetStorage ?? .OBSIDIAN }
        set { themeColorPresetStorage = newValue }
    }
    public var customThemeColorHexStorage: String?
    public var customThemeColorHex: String {
        get { customThemeColorHexStorage ?? "#2563EB" }
        set { customThemeColorHexStorage = newValue }
    }
    public var appLanguageStorage: AppLanguage?
    public var appLanguage: AppLanguage {
        get { appLanguageStorage ?? .ZH_CN }
        set { appLanguageStorage = newValue }
    }
    public var hapticConnectStyleStorage: HapticConnectStyle?
    public var hapticConnectStyle: HapticConnectStyle {
        get { hapticConnectStyleStorage ?? .MAGNETIC }
        set { hapticConnectStyleStorage = newValue }
    }
    public var settingsSubRouteStorage: SettingsSubRoute?
    public var settingsSubRoute: SettingsSubRoute {
        get { settingsSubRouteStorage ?? .NONE }
        set { settingsSubRouteStorage = newValue }
    }
    /// OS dark-mode state captured when the user explicitly chose a manual `.LIGHT`/`.DARK` override.
    /// When the OS transitions away from this baseline (live, backgrounded, or across restart),
    /// system appearance takes highest priority and automatically restores `.SYSTEM`.
    public var themeOverrideSystemIsDark: Bool? = nil

    public init(
        activeDockId: String,
        chatSubPage: ChatSubPage,
        activeSessionId: String,
        lastStandaloneSessionId: String,
        viewingProjectId: String? = nil,
        returnToProjectsHubOnBack: Bool = false,
        activeBotSubTab: BotSubTab = .MESSAGES,
        activeBotConversationId: String? = nil,
        botViewMode: BotViewMode = .CHAT,
        viewingBotProfileId: String? = nil,
        viewingGroupProfileConvId: String? = nil,
        botListFilter: BotListFilter = .ALL,
        botSearchQuery: String = "",
        showOtherDevices: Bool = false,
        pendingBotJumpBubbleId: String? = nil,
        themeMode: ThemeMode = .LIGHT,
        chatFontScale: ChatFontScale = .STANDARD,
        codeWordWrap: Bool = true,
        defaultWorkspaceIsolation: WorkspaceIsolationMode = .WORKTREE,
        sessionIsolationOverrides: [String: WorkspaceIsolationMode] = [:],
        defaultProjectsRootPath: String = "~/Workspace",
        worktreeLocationMode: WorktreeLocationMode = .CENTRAL_CACHE,
        defaultBranchPrefix: String = "feat/",
        autoInitGitOnCreate: Bool = true,
        autoPullBeforeWorktree: Bool = true,
        hapticsEnabled: Bool = true,
        notifyOnApprovalRequired: Bool = true,
        notifyOnTaskComplete: Bool = true,
        keepBackgroundStreamAlive: Bool = true,
        localCacheBytes: Int = 17_616_076,
        defaultProviderName: String = "Claude",
        defaultModelName: String = "Claude 4.6 Opus",
        defaultReasoningEffort: ReasoningEffort = .HIGH,
        defaultModelPermission: ModelPermission = .AUTO_EDIT,
        defaultFastMode: Bool = false,
        defaultPlanMode: Bool = false,
        defaultMultiAgentMode: Bool = false,
        miniProgramScheme: MiniProgramScheme = .DUAL_ACTIVE,
        activeMiniProgram: MiniProgramItem? = nil,
        dockItems: [DockBarItem],
        projects: [ProjectItem],
        sessions: [ChatSession],
        bots: [BotContact],
        botConversations: [BotConversation],
        quota: QuotaSnapshot,
        connectedDevices: [ConnectedDevice],
        providerSubscriptions: [ProviderSubscriptionState],
        pinnableTiles: [PinnableTile],
        miniPrograms: [MiniProgramItem],
        plugins: [PluginExtension],
        scheduledTasks: [ScheduledTaskItem],
        projectDrafts: [String: String] = [:],
        projectAttachments: [String: [ComposerAttachment]] = [:],
        sidebarOpen: Bool = true,
        rightPaneOpen: Bool = false,
        rightInspectorTab: RightInspectorTab = .DIFF,
        settingsOpen: Bool = false,
        settingsCategory: SettingsCategory = .APPEARANCE,
        settingsEditingProjectId: String? = nil,
        searchModalOpen: Bool = false,
        pairHostModalOpen: Bool = false,
        activePanelSection: String = "ALL",
        customProjectSections: [String]? = nil,
        customSessionSections: [String]? = nil,
        midTurnSendMode: MidTurnSendMode = .QUEUE,
        appLanguage: AppLanguage? = nil,
        themeOverrideSystemIsDark: Bool? = nil
    ) {
        self.activeDockId = activeDockId
        self.chatSubPage = chatSubPage
        self.activeSessionId = activeSessionId
        self.lastStandaloneSessionId = lastStandaloneSessionId
        self.viewingProjectId = viewingProjectId
        self.returnToProjectsHubOnBack = returnToProjectsHubOnBack
        self.activeBotSubTab = activeBotSubTab
        self.activeBotConversationId = activeBotConversationId
        self.botViewMode = botViewMode
        self.viewingBotProfileId = viewingBotProfileId
        self.viewingGroupProfileConvId = viewingGroupProfileConvId
        self.botListFilter = botListFilter
        self.botSearchQuery = botSearchQuery
        self.showOtherDevices = showOtherDevices
        self.pendingBotJumpBubbleId = pendingBotJumpBubbleId
        self.themeMode = themeMode
        self.chatFontScale = chatFontScale
        self.codeWordWrap = codeWordWrap
        self.defaultWorkspaceIsolation = defaultWorkspaceIsolation
        self.sessionIsolationOverrides = sessionIsolationOverrides
        self.defaultProjectsRootPath = defaultProjectsRootPath
        self.worktreeLocationMode = worktreeLocationMode
        self.defaultBranchPrefix = defaultBranchPrefix
        self.autoInitGitOnCreate = autoInitGitOnCreate
        self.autoPullBeforeWorktree = autoPullBeforeWorktree
        self.hapticsEnabled = hapticsEnabled
        self.notifyOnApprovalRequired = notifyOnApprovalRequired
        self.notifyOnTaskComplete = notifyOnTaskComplete
        self.keepBackgroundStreamAlive = keepBackgroundStreamAlive
        self.localCacheBytes = localCacheBytes
        self.defaultProviderName = defaultProviderName
        self.defaultModelName = defaultModelName
        self.defaultReasoningEffort = defaultReasoningEffort
        self.defaultModelPermission = defaultModelPermission
        self.defaultFastMode = defaultFastMode
        self.defaultPlanMode = defaultPlanMode
        self.defaultMultiAgentMode = defaultMultiAgentMode
        self.miniProgramScheme = miniProgramScheme
        self.activeMiniProgram = activeMiniProgram
        self.dockItems = dockItems
        self.projects = projects
        self.sessions = sessions
        self.bots = bots
        self.botConversations = botConversations
        self.quota = quota
        self.connectedDevices = connectedDevices
        self.providerSubscriptions = providerSubscriptions
        self.pinnableTiles = pinnableTiles
        self.miniPrograms = miniPrograms
        self.plugins = plugins
        self.scheduledTasks = scheduledTasks
        self.projectDrafts = projectDrafts
        self.projectAttachments = projectAttachments
        self.sidebarOpen = sidebarOpen
        self.rightPaneOpen = rightPaneOpen
        self.rightInspectorTab = rightInspectorTab
        self.settingsOpen = settingsOpen
        self.settingsCategory = settingsCategory
        self.settingsEditingProjectId = settingsEditingProjectId
        self.searchModalOpen = searchModalOpen
        self.pairHostModalOpen = pairHostModalOpen
        self.activePanelSection = activePanelSection
        self.customProjectSections = customProjectSections
        self.customSessionSections = customSessionSections
        self.midTurnSendModeStorage = midTurnSendMode
        self.appLanguageStorage = appLanguage
        self.themeOverrideSystemIsDark = themeOverrideSystemIsDark
    }
}
