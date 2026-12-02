import AppKit
import AVFoundation
import AVKit
import CryptoKit
import PDFKit
import SwiftUI
import UniformTypeIdentifiers

public struct MiloInteractiveButtonStyle: ButtonStyle {
    public var scaleOnPress: CGFloat

    public init(scaleOnPress: CGFloat = 0.98) {
        self.scaleOnPress = scaleOnPress
    }

    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.74 : 1.0)
            .scaleEffect(configuration.isPressed ? scaleOnPress : 1.0)
            .animation(.easeOut(duration: 0.06), value: configuration.isPressed)
    }
}

public extension ButtonStyle where Self == MiloInteractiveButtonStyle {
    static var miloPlain: MiloInteractiveButtonStyle { MiloInteractiveButtonStyle(scaleOnPress: 0.98) }
    static var miloRow: MiloInteractiveButtonStyle { MiloInteractiveButtonStyle(scaleOnPress: 1.0) }
}

public struct MiloSwitch: View {
    @Environment(\.miloPalette) private var palette
    public let isOn: Bool
    public let action: () -> Void

    public init(isOn: Bool, action: @escaping () -> Void) {
        self.isOn = isOn
        self.action = action
    }

    public var body: some View {
        Button(action: action) {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule()
                    .fill(isOn ? palette.accent : palette.bgElevated)
                    .overlay(
                        Capsule()
                            .strokeBorder(isOn ? palette.accent : palette.borderStrong, lineWidth: 1)
                    )
                Circle()
                    .fill(isOn ? palette.onAccent : Color.white)
                    .frame(width: 22, height: 22)
                    .padding(2)
                    .shadow(color: Color.black.opacity(0.22), radius: 2, y: 1)
            }
            .frame(width: 44, height: 26)
            .padding(1)
            .contentShape(Capsule())
            .animation(.spring(response: 0.22, dampingFraction: 0.84), value: isOn)
        }
        .buttonStyle(.miloPlain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("开关")
        .accessibilityValue(isOn ? "已开启" : "已关闭")
        .accessibilityAddTraits(.isButton)
    }
}

public struct ActivityDotView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let activity: ActivityIndicatorState
    public var size: CGFloat = 8

    @State private var rotationDegrees: Double = 0

    public init(activity: ActivityIndicatorState, size: CGFloat = 8) {
        self.activity = activity
        self.size = size
    }

    public var body: some View {
        let color: Color = switch activity {
        case .RUNNING, .COMPLETED_DOT: palette.accent
        case .NEEDS_INPUT: palette.warning
        case .FAILED: palette.danger
        case .NONE: palette.textMuted.opacity(0.45)
        }
        Circle()
            .fill(color)
            .frame(width: size, height: size)
            .overlay {
                if activity == .RUNNING {
                    ZStack {
                        Circle()
                            .stroke(palette.accentSoft, lineWidth: 3)
                            .frame(width: size + 4, height: size + 4)
                        Circle()
                            .trim(from: 0, to: 0.62)
                            .stroke(palette.accent, style: StrokeStyle(lineWidth: 1.5, lineCap: .round))
                            .frame(width: size + 4, height: size + 4)
                            .rotationEffect(.degrees(rotationDegrees))
                    }
                    .onAppear {
                        guard !reduceMotion else { return }
                        rotationDegrees = 0
                        withAnimation(.linear(duration: 1.05).repeatForever(autoreverses: false)) {
                            rotationDegrees = 360
                        }
                    }
                    .onDisappear {
                        rotationDegrees = 0
                    }
                }
            }
    }
}

public struct MiloLiveStreamingStatusView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let label: String
    public var fontSize: CGFloat = MiloTypography.sm

    public init(label: String, fontSize: CGFloat = MiloTypography.sm) {
        self.label = label
        self.fontSize = fontSize
    }

    public var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 24.0, paused: reduceMotion)) { context in
            let t = reduceMotion ? 0.0 : context.date.timeIntervalSinceReferenceDate
            let textOpacity = reduceMotion ? 0.90 : (0.66 + 0.34 * (0.5 + 0.5 * sin(t * 2.4)))
            HStack(spacing: 8) {
                HStack(spacing: 3.5) {
                    ForEach(0..<3, id: \.self) { idx in
                        let phase = (t * 2.8) - Double(idx) * 0.65
                        let wave = reduceMotion ? 0.5 : (0.5 + 0.5 * cos(phase))
                        Circle()
                            .fill(palette.accent.opacity(0.45 + 0.55 * wave))
                            .frame(width: 4.5, height: 4.5)
                            .offset(y: reduceMotion ? 0 : -1.8 * (wave - 0.4))
                    }
                }
                .frame(width: 21, height: 14)

                Text(label)
                    .font(.system(size: max(MiloTypography.xs, fontSize), weight: .medium))
                    .foregroundStyle(palette.textSecondary.opacity(textOpacity))
                    .lineLimit(1)
            }
        }
    }
}

public enum MiloProcessTraceHelper {
    public struct HeaderPresentation: Equatable, Sendable {
        public let title: String
        public let rightMeta: String
        public let isFatalError: Bool

        public init(title: String, rightMeta: String, isFatalError: Bool) {
            self.title = title
            self.rightMeta = rightMeta
            self.isFatalError = isFatalError
        }
    }

    public static func cleanCommandPreview(_ rawCommand: String, maxChars: Int = 68) -> String {
        var s = rawCommand
            .replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return "" }
        if s.hasPrefix("$ ") {
            s = String(s.dropFirst(2)).trimmingCharacters(in: .whitespaces)
        }
        s = s.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)

        let shellPrefix = #"(?i)^(?:env\s+(?:[A-Za-z_][A-Za-z0-9_]*=\S+\s+)*)?(?:/(?:usr/)?(?:local/)?bin/)?(?:zsh|bash|sh)\s+(?:-[A-Za-z]*c|-c)\s+"#
        for _ in 0..<2 {
            guard let range = s.range(of: shellPrefix, options: .regularExpression),
                  range.lowerBound == s.startIndex else {
                break
            }
            var inner = String(s[range.upperBound...]).trimmingCharacters(in: .whitespaces)
            if inner.count >= 2 &&
                ((inner.hasPrefix("'") && inner.hasSuffix("'")) ||
                 (inner.hasPrefix("\"") && inner.hasSuffix("\""))) {
                inner = String(inner.dropFirst().dropLast())
            } else if inner.hasPrefix("'") || inner.hasPrefix("\"") {
                inner = String(inner.dropFirst())
            }
            s = inner
                .replacingOccurrences(of: "'\\''", with: "'")
                .replacingOccurrences(of: "\\\"", with: "\"")
                .replacingOccurrences(of: "\\'", with: "'")
                .trimmingCharacters(in: .whitespaces)
        }

        s = s.replacingOccurrences(of: #"(?i)^run_command\s+"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\$\{?HOME\}?"#, with: "~", options: .regularExpression)
            .replacingOccurrences(of: #"/(?:Users|home)/[^/\s"']+"#, with: "~", options: .regularExpression)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)

        if maxChars >= 4 && s.count > maxChars {
            let prefix = String(s.prefix(maxChars - 1)).trimmingCharacters(in: .whitespaces)
            return prefix + "…"
        }
        return s
    }

    public static func extractLatestThinkingSnippet(_ thinkingRaw: String, maxChars: Int = 56) -> String {
        guard !thinkingRaw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return ""
        }
        let lines = thinkingRaw.components(separatedBy: .newlines)
        for line in lines.reversed() {
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty { continue }
            if trimmed.range(of: #"^(?:`{3,}.*|[-*_]{3,})$"#, options: .regularExpression) != nil {
                continue
            }
            var cleaned = trimmed
                .replacingOccurrences(of: #"^(?:>+\s*|#+\s*|[-*+]\s+|\d+[.)]\s+)"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: "**", with: "")
                .replacingOccurrences(of: "__", with: "")
                .replacingOccurrences(of: "`", with: "")
                .replacingOccurrences(of: "*", with: "")
                .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
                .trimmingCharacters(in: .whitespaces)
            if cleaned.isEmpty { continue }
            if maxChars >= 4 && cleaned.count > maxChars {
                cleaned = String(cleaned.prefix(maxChars - 1)).trimmingCharacters(in: .whitespaces) + "…"
            }
            return cleaned
        }
        return ""
    }

    public static func formatStreamingStepSummary(_ step: BotProcessStep) -> String {
        let title = step.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanCmd = cleanCommandPreview(step.command, maxChars: 46)
        if title == "终端命令执行" || title == "命令执行" || title == "执行命令" {
            return cleanCmd.isEmpty ? "终端命令执行" : "终端命令 · \(cleanCmd)"
        }
        if title == "调用工具" {
            return cleanCmd.isEmpty ? "调用工具" : "调用工具 · \(cleanCmd)"
        }
        guard !cleanCmd.isEmpty else { return title }
        if title.localizedCaseInsensitiveContains(cleanCmd) || cleanCmd.localizedCaseInsensitiveContains(title) {
            return title
        }
        return "\(title) · \(cleanCmd)"
    }

    public static func processHeaderPresentation(
        isStreaming: Bool,
        msgText: String,
        thinkingRaw: String,
        steps: [BotProcessStep]
    ) -> HeaderPresentation {
        let trimmedText = msgText.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasStepWarning = steps.contains { $0.isWarning }
        let isFatalError = !isStreaming && hasStepWarning && (
            trimmedText.isEmpty ||
            trimmedText.hasPrefix("执行失败：") ||
            trimmedText.hasPrefix("执行异常：") ||
            trimmedText.hasPrefix("直连调用失败：") ||
            trimmedText.hasPrefix("子代理输出异常：")
        )
        let trimmedThinking = thinkingRaw.trimmingCharacters(in: .whitespacesAndNewlines)

        let title: String
        if isStreaming {
            if let active = steps.last {
                title = formatStreamingStepSummary(active)
            } else if !trimmedThinking.isEmpty {
                let snippet = extractLatestThinkingSnippet(trimmedThinking)
                title = snippet.isEmpty ? "正在深度思考…" : "思考 · \(snippet)"
            } else {
                title = "正在分析上下文与规划…"
            }
        } else {
            var parts: [String] = []
            if !trimmedThinking.isEmpty {
                parts.append("已思考")
            }
            if !steps.isEmpty {
                parts.append("执行 \(steps.count) 步")
            }
            title = parts.isEmpty ? "执行过程" : parts.joined(separator: " · ")
        }

        let rightMeta: String
        if isStreaming {
            rightMeta = steps.isEmpty ? "" : "第 \(steps.count) 步"
        } else if isFatalError {
            rightMeta = "失败"
        } else if let last = steps.last {
            let dur = last.durationLabel.trimmingCharacters(in: .whitespacesAndNewlines)
            if dur.isEmpty || dur == "失败" || dur == "异常" || dur == "未就绪" || dur == "运行中" || dur == "已完成" || dur == "完成" || dur.lowercased().hasPrefix("exit ") {
                rightMeta = ""
            } else {
                rightMeta = dur
            }
        } else {
            rightMeta = ""
        }

        return HeaderPresentation(title: title, rightMeta: rightMeta, isFatalError: isFatalError)
    }
}

public struct MiloSurfaceCard<Content: View>: View {
    @Environment(\.miloPalette) private var palette
    public var padding: CGFloat = 16
    public var radius: CGFloat = 16
    @ViewBuilder public let content: () -> Content

    public init(padding: CGFloat = 16, radius: CGFloat = 16, @ViewBuilder content: @escaping () -> Content) {
        self.padding = padding
        self.radius = radius
        self.content = content
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        content()
            .padding(padding)
            .clipShape(shape)
            .background(
                shape
                    .fill(palette.bgSurface)
                    .shadow(color: Color.black.opacity(palette.isDark ? 0.22 : 0.04), radius: 8, y: 2)
            )
            .overlay(
                shape.stroke(palette.border, lineWidth: 1)
            )
    }
}

public struct MiloIconButton: View {
    @Environment(\.miloPalette) private var palette
    public let icon: MiloIcon
    public var size: CGFloat = 16
    public var isActive: Bool = false
    public var isDisabled: Bool = false
    public var helpText: String = ""
    public let action: () -> Void

    @State private var hovering = false

    public init(
        icon: MiloIcon,
        size: CGFloat = 16,
        isActive: Bool = false,
        isDisabled: Bool = false,
        helpText: String = "",
        action: @escaping () -> Void
    ) {
        self.icon = icon
        self.size = size
        self.isActive = isActive
        self.isDisabled = isDisabled
        self.helpText = helpText
        self.action = action
    }

    public var body: some View {
        let btn = Button(action: action) {
            MiloIconView(icon, size: max(13, size))
                .foregroundStyle(
                    isDisabled
                        ? palette.textMuted.opacity(0.45)
                        : (isActive ? palette.accent : (hovering ? palette.textPrimary : palette.textSecondary))
                )
                .frame(width: 34, height: 34)
                .background(
                    (isActive ? palette.accentSoft : (!isDisabled && hovering ? palette.bgHover : Color.clear)),
                    in: RoundedRectangle(cornerRadius: 9, style: .continuous)
                )
                .contentShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
        }
        .buttonStyle(.miloPlain)
        .disabled(isDisabled)
        .onHover { hovering = $0 }

        if helpText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            btn
        } else {
            btn.help(helpText)
        }
    }
}

public struct MiloPillButton: View {
    @Environment(\.miloPalette) private var palette
    public let title: String
    public var icon: MiloIcon? = nil
    public var isActive: Bool = false
    public let action: () -> Void

    @State private var hovering = false

    public init(title: String, icon: MiloIcon? = nil, isActive: Bool = false, action: @escaping () -> Void) {
        self.title = title
        self.icon = icon
        self.isActive = isActive
        self.action = action
    }

    public var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon {
                    MiloIconView(icon, size: 14)
                }
                Text(title)
                    .font(.system(size: MiloTypography.sm, weight: .medium))
                    .lineLimit(1)
            }
            .foregroundStyle(isActive ? palette.bgSurface : (hovering ? palette.textPrimary : palette.textSecondary))
            .padding(.horizontal, 12)
            .frame(height: 32)
            .background(
                (isActive ? palette.textPrimary : palette.bgElevated),
                in: Capsule()
            )
            .overlay(
                Capsule()
                    .strokeBorder(isActive ? palette.textPrimary : (hovering ? palette.borderStrong : palette.border), lineWidth: 1)
            )
            .padding(0.5)
            .contentShape(Capsule())
        }
        .buttonStyle(.miloPlain)
        .onHover { hovering = $0 }
    }
}

// MARK: - Sheet & Popover Chrome

public struct MiloSheetChromeModifier: ViewModifier {
    @Environment(\.miloPalette) private var palette

    public func body(content: Content) -> some View {
        content
            .background(palette.bgSurface)
            .preferredColorScheme(palette.isDark ? .dark : .light)
    }
}

public struct MiloPopoverChromeModifier: ViewModifier {
    @Environment(\.miloPalette) private var palette

    public func body(content: Content) -> some View {
        content
            .background(palette.bgSurface)
            .preferredColorScheme(palette.isDark ? .dark : .light)
    }
}

public extension View {
    func miloSheetChrome() -> some View {
        modifier(MiloSheetChromeModifier())
    }

    func miloPopoverChrome() -> some View {
        modifier(MiloPopoverChromeModifier())
    }
}

// MARK: - Attachment Resolver, Cache, Thumbnail & Lightbox

private let miloVideoExtensions: Set<String> = ["mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp", "mpeg", "mpg"]
private let miloImageExtensions: Set<String> = ["png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif"]
private let miloTextExtensions: Set<String> = [
    "txt", "md", "markdown", "json", "yaml", "yml", "xml", "csv", "tsv", "log",
    "swift", "go", "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "rs",
    "c", "cc", "cpp", "h", "hpp", "sh", "zsh", "bash", "sql", "html", "css", "toml", "ini", "env"
]

@MainActor
public final class MiloAttachmentResolver {
    public static let shared = MiloAttachmentResolver()

    private weak var daemonClient: MiloDaemonClient?
    private var downloadTasks: [String: Task<URL?, Never>] = [:]
    private var videoThumbTasks: [String: Task<(NSImage?, String?), Never>] = [:]
    private var videoDurationCache: [String: String] = [:]

    private init() {}

    public func configure(client: MiloDaemonClient) {
        self.daemonClient = client
    }

    public nonisolated static func attachmentKind(for url: URL, fallbackMime: String? = nil) -> AttachmentKind {
        let ext = url.pathExtension.lowercased()
        if miloVideoExtensions.contains(ext) { return .VIDEO }
        if miloImageExtensions.contains(ext) { return .IMAGE }
        if let ut = UTType(filenameExtension: ext) {
            if ut.conforms(to: .movie) || ut.conforms(to: .video) { return .VIDEO }
            if ut.conforms(to: .image) { return .IMAGE }
        }
        if let mime = fallbackMime?.lowercased() {
            if mime.hasPrefix("video/") { return .VIDEO }
            if mime.hasPrefix("image/") { return .IMAGE }
        }
        return .FILE
    }

    public nonisolated static func mimeType(for url: URL) -> String? {
        let ext = url.pathExtension.lowercased()
        guard !ext.isEmpty else { return nil }
        return UTType(filenameExtension: ext)?.preferredMIMEType
    }

    public nonisolated static func fileSize(for url: URL) -> Int64? {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let n = attrs[.size] as? NSNumber else {
            return nil
        }
        return n.int64Value
    }

    public nonisolated static func isVideo(_ attachment: ComposerAttachment, resolvedURL: URL? = nil) -> Bool {
        if attachment.kind == .VIDEO { return true }
        if let mime = attachment.mimeType?.lowercased(), mime.hasPrefix("video/") { return true }
        if let ext = resolvedURL?.pathExtension.lowercased(), !ext.isEmpty, miloVideoExtensions.contains(ext) {
            return true
        }
        let nameExt = (attachment.name as NSString).pathExtension.lowercased()
        if miloVideoExtensions.contains(nameExt) { return true }
        if let rp = attachment.remotePath {
            let rpClean = rp.split(separator: "?").first.map(String.init) ?? rp
            if miloVideoExtensions.contains((rpClean as NSString).pathExtension.lowercased()) { return true }
        }
        return false
    }

    public nonisolated static func isImage(_ attachment: ComposerAttachment, resolvedURL: URL? = nil) -> Bool {
        if attachment.kind == .IMAGE || attachment.kind == .CAMERA_PHOTO { return true }
        if let mime = attachment.mimeType?.lowercased(), mime.hasPrefix("image/") { return true }
        if let ext = resolvedURL?.pathExtension.lowercased(), !ext.isEmpty, miloImageExtensions.contains(ext) {
            return true
        }
        let nameExt = (attachment.name as NSString).pathExtension.lowercased()
        if miloImageExtensions.contains(nameExt) { return true }
        if let rp = attachment.remotePath {
            let rpClean = rp.split(separator: "?").first.map(String.init) ?? rp
            if miloImageExtensions.contains((rpClean as NSString).pathExtension.lowercased()) { return true }
        }
        return false
    }

    public nonisolated static func isAudio(_ attachment: ComposerAttachment, resolvedURL: URL? = nil) -> Bool {
        if let mime = attachment.mimeType?.lowercased(), mime.hasPrefix("audio/") { return true }
        let audioExts: Set<String> = ["mp3", "m4a", "wav", "ogg", "aac", "flac", "opus", "aiff"]
        if let ext = resolvedURL?.pathExtension.lowercased(), !ext.isEmpty, audioExts.contains(ext) {
            return true
        }
        let nameExt = (attachment.name as NSString).pathExtension.lowercased()
        if audioExts.contains(nameExt) { return true }
        if let rp = attachment.remotePath {
            let rpClean = rp.split(separator: "?").first.map(String.init) ?? rp
            if audioExts.contains((rpClean as NSString).pathExtension.lowercased()) { return true }
        }
        return false
    }

    @MainActor
    public static func saveAttachmentAs(url: URL, suggestedName: String) {
        let panel = NSSavePanel()
        panel.canCreateDirectories = true
        let cleanName = suggestedName.trimmingCharacters(in: .whitespacesAndNewlines)
        panel.nameFieldStringValue = cleanName.isEmpty ? url.lastPathComponent : cleanName
        guard panel.runModal() == .OK, let dest = panel.url else { return }
        let fm = FileManager.default
        if fm.fileExists(atPath: dest.path) {
            try? fm.removeItem(at: dest)
        }
        try? fm.copyItem(at: url, to: dest)
    }

    /// Resolves any readable local file path, `~/.milo/uploads/<name>` (only on loopback host), or namespaced cached remote copy synchronously.
    public func localFileURL(for pathOrUri: String?) -> URL? {
        guard let raw = pathOrUri?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty else {
            return nil
        }
        if raw.hasPrefix("data:") {
            return nil
        }
        let fm = FileManager.default
        if raw.hasPrefix("file://") {
            if let url = URL(string: raw), url.isFileURL, fm.fileExists(atPath: url.path) {
                return url
            }
            let stripped = String(raw.dropFirst("file://".count))
            let decoded = stripped.removingPercentEncoding ?? stripped
            if !decoded.isEmpty, fm.fileExists(atPath: decoded) {
                return URL(fileURLWithPath: decoded)
            }
        } else if !raw.contains("://") && !raw.hasPrefix("/v1/attachments/") {
            let expanded = (raw as NSString).expandingTildeInPath
            if fm.fileExists(atPath: expanded) {
                return URL(fileURLWithPath: expanded)
            }
        }

        let noQuery = raw.split(separator: "?").first.map(String.init) ?? raw
        let candidateName: String = {
            if noQuery.contains("://"), let u = URL(string: noQuery) {
                return u.lastPathComponent
            }
            return URL(fileURLWithPath: noQuery).lastPathComponent
        }()
        guard !candidateName.isEmpty,
              candidateName != ".",
              candidateName != "..",
              !candidateName.hasPrefix(".part_") else {
            return nil
        }

        let isLoopback = daemonClient?.isConnectedToLoopbackHost ?? true
        if isLoopback {
            let uploadsURL = fm.homeDirectoryForCurrentUser
                .appendingPathComponent(".milo", isDirectory: true)
                .appendingPathComponent("uploads", isDirectory: true)
                .appendingPathComponent(candidateName)
            if fm.fileExists(atPath: uploadsURL.path) {
                return uploadsURL
            }
        }

        if let cachesDir = fm.urls(for: .cachesDirectory, in: .userDomainMask).first {
            let ns = daemonClient?.currentCacheNamespace ?? "local"
            let namespacedCached = cachesDir
                .appendingPathComponent("Milo", isDirectory: true)
                .appendingPathComponent("RemoteAttachments", isDirectory: true)
                .appendingPathComponent(ns, isDirectory: true)
                .appendingPathComponent(candidateName)
            if fm.fileExists(atPath: namespacedCached.path) {
                return namespacedCached
            }
        }
        return nil
    }

    public func localFileURL(for attachment: ComposerAttachment) -> URL? {
        localFileURL(for: attachment.uriString) ?? localFileURL(for: attachment.remotePath)
    }

    public func resolveOrDownload(
        attachment: ComposerAttachment,
        onProgress: (@Sendable (Int64, Int64) -> Void)? = nil
    ) async -> URL? {
        if let local = localFileURL(for: attachment) {
            let sz = Self.fileSize(for: local) ?? attachment.sizeBytes ?? 0
            if sz > 0 { onProgress?(sz, sz) }
            return local
        }

        let candidates = [attachment.remotePath, attachment.uriString]
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        for cand in candidates {
            if let remoteURL = URL(string: cand),
               let scheme = remoteURL.scheme?.lowercased(),
               (scheme == "http" || scheme == "https"),
               !cand.contains("/v1/attachments/") {
                if let downloaded = await downloadPublicHTTPURL(remoteURL) {
                    let sz = Self.fileSize(for: downloaded) ?? 0
                    if sz > 0 { onProgress?(sz, sz) }
                    return downloaded
                }
            }
            if let client = daemonClient {
                let dedupKey = cand
                if onProgress == nil, let existing = downloadTasks[dedupKey] {
                    if let res = await existing.value { return res }
                } else {
                    let task = Task<URL?, Never> { [client] in
                        await client.downloadAttachmentToCache(
                            remotePathOrName: cand,
                            preferredName: attachment.name,
                            onProgress: onProgress
                        )
                    }
                    if onProgress == nil {
                        downloadTasks[dedupKey] = task
                    }
                    let res = await task.value
                    if onProgress == nil {
                        downloadTasks.removeValue(forKey: dedupKey)
                    }
                    if let res { return res }
                }
            }
        }
        return nil
    }

    /// Deterministic SHA-256 hex digest suitable for cross-launch cache filenames (never process-salted `hashValue`).
    public nonisolated static func deterministicCacheKey(for input: String) -> String {
        let digest = SHA256.hash(data: Data(input.utf8))
        return digest.prefix(16).map { String(format: "%02x", $0) }.joined()
    }

    public nonisolated static func isBlockedPublicDownloadHost(_ host: String?) -> Bool {
        guard let raw = host?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !raw.isEmpty else {
            return true
        }
        let clean = raw.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if clean == "localhost" || clean.hasSuffix(".localhost") || clean.hasSuffix(".local") {
            return true
        }
        // Block decimal/hex single-integer IPv4 representations (e.g. 2130706433 or 0x7f000001)
        if clean.allSatisfy(\.isNumber) || clean.hasPrefix("0x") {
            return true
        }
        var addr4 = in_addr()
        if inet_pton(AF_INET, clean, &addr4) == 1 {
            let ip = UInt32(bigEndian: addr4.s_addr)
            let a = (ip >> 24) & 0xFF
            let b = (ip >> 16) & 0xFF
            if a == 0 || a == 10 || a == 127 { return true }
            if a == 169 && b == 254 { return true }
            if a == 172 && (16...31).contains(b) { return true }
            if a == 192 && b == 168 { return true }
            if a == 100 && (64...127).contains(b) { return true }
            if a >= 224 { return true }
            return false
        }
        var addr6 = in6_addr()
        if inet_pton(AF_INET6, clean, &addr6) == 1 {
            let bytes = withUnsafeBytes(of: addr6) { Array($0) }
            if bytes.count == 16 {
                let allZeroExceptLast = bytes[0..<15].allSatisfy { $0 == 0 }
                if allZeroExceptLast && (bytes[15] == 0 || bytes[15] == 1) { return true } // :: or ::1
                if (bytes[0] & 0xFE) == 0xFC { return true } // fc00::/7 ULA
                if bytes[0] == 0xFE && (bytes[1] & 0xC0) == 0x80 { return true } // fe80::/10 link-local
                if bytes[0] == 0xFF { return true } // multicast
                // IPv4-mapped ::ffff:a.b.c.d
                if bytes[0..<10].allSatisfy({ $0 == 0 }) && bytes[10] == 0xFF && bytes[11] == 0xFF {
                    let v4 = "\(bytes[12]).\(bytes[13]).\(bytes[14]).\(bytes[15])"
                    return isBlockedPublicDownloadHost(v4)
                }
                // NAT64 64:ff9b::/96 & 64:ff9b:1::/48
                if bytes[0] == 0x00 && bytes[1] == 0x64 && bytes[2] == 0xFF && bytes[3] == 0x9B {
                    let isWellKnown = bytes[4..<12].allSatisfy { $0 == 0 }
                    let isLocalUse = bytes[4] == 0x00 && bytes[5] == 0x01
                    if isWellKnown || isLocalUse {
                        let v4 = "\(bytes[12]).\(bytes[13]).\(bytes[14]).\(bytes[15])"
                        return isBlockedPublicDownloadHost(v4)
                    }
                }
                // 6to4 2002::/16
                if bytes[0] == 0x20 && bytes[1] == 0x02 {
                    let v4 = "\(bytes[2]).\(bytes[3]).\(bytes[4]).\(bytes[5])"
                    return isBlockedPublicDownloadHost(v4)
                }
            }
            return false
        }
        return false
    }

    public nonisolated static func isBlockedPublicDownloadHostResolved(_ host: String?) -> Bool {
        if isBlockedPublicDownloadHost(host) { return true }
        guard let clean = host?.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "[]")),
              !clean.isEmpty else { return true }
        var hints = addrinfo()
        hints.ai_socktype = SOCK_STREAM
        hints.ai_family = AF_UNSPEC
        var resPtr: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(clean, nil, &hints, &resPtr) == 0, let first = resPtr else {
            return false
        }
        defer { freeaddrinfo(first) }
        var cur: UnsafeMutablePointer<addrinfo>? = first
        while let info = cur {
            if info.pointee.ai_family == AF_INET, let sa = info.pointee.ai_addr {
                let sin = sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee }
                var buf = [UInt8](repeating: 0, count: Int(INET_ADDRSTRLEN))
                var addrCopy = sin.sin_addr
                let ok = buf.withUnsafeMutableBufferPointer { ptr -> Bool in
                    guard let base = ptr.baseAddress else { return false }
                    return inet_ntop(AF_INET, &addrCopy, UnsafeMutableRawPointer(base).assumingMemoryBound(to: CChar.self), socklen_t(INET_ADDRSTRLEN)) != nil
                }
                if ok {
                    let len = buf.firstIndex(of: 0) ?? buf.count
                    let ipStr = String(decoding: buf.prefix(len), as: UTF8.self)
                    if isBlockedPublicDownloadHost(ipStr) { return true }
                }
            } else if info.pointee.ai_family == AF_INET6, let sa = info.pointee.ai_addr {
                let sin6 = sa.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { $0.pointee }
                var buf = [UInt8](repeating: 0, count: Int(INET6_ADDRSTRLEN))
                var addrCopy = sin6.sin6_addr
                let ok = buf.withUnsafeMutableBufferPointer { ptr -> Bool in
                    guard let base = ptr.baseAddress else { return false }
                    return inet_ntop(AF_INET6, &addrCopy, UnsafeMutableRawPointer(base).assumingMemoryBound(to: CChar.self), socklen_t(INET6_ADDRSTRLEN)) != nil
                }
                if ok {
                    let len = buf.firstIndex(of: 0) ?? buf.count
                    let ipStr = String(decoding: buf.prefix(len), as: UTF8.self)
                    if isBlockedPublicDownloadHost(ipStr) { return true }
                }
            }
            cur = info.pointee.ai_next
        }
        return false
    }

    public nonisolated static func isDangerousExecutableURL(_ url: URL) -> Bool {
        let ext = url.pathExtension.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let blocked: Set<String> = [
            "app", "command", "sh", "zsh", "bash", "csh", "ksh", "fish",
            "pkg", "mpkg", "dmg", "workflow", "scpt", "scptd", "applescript",
            "tool", "action", "jar", "jnlp", "exe", "bat", "cmd", "msi",
            "mobileconfig", "inetloc", "webloc", "terminal"
        ]
        return blocked.contains(ext)
    }

    public static func openAttachmentSafely(_ url: URL) {
        if isDangerousExecutableURL(url) {
            NSWorkspace.shared.activateFileViewerSelecting([url])
        } else {
            NSWorkspace.shared.open(url)
        }
    }

    private func downloadPublicHTTPURL(_ url: URL) async -> URL? {
        guard let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https" else { return nil }
        guard !Self.isBlockedPublicDownloadHost(url.host) else { return nil }
        let fm = FileManager.default
        guard let cachesDir = fm.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        let cacheFolder = cachesDir
            .appendingPathComponent("Milo", isDirectory: true)
            .appendingPathComponent("WebAttachments", isDirectory: true)
        try? fm.createDirectory(at: cacheFolder, withIntermediateDirectories: true)
        let rawExt = url.pathExtension.lowercased()
        let safeExt = rawExt.isEmpty || rawExt.count > 10 || rawExt.contains(where: { !$0.isLetter && !$0.isNumber }) ? "bin" : rawExt
        let safeHash = Self.deterministicCacheKey(for: url.absoluteString)
        let target = cacheFolder.appendingPathComponent("web_\(safeHash).\(safeExt)")
        if fm.fileExists(atPath: target.path) {
            return target
        }
        let taskKey = url.absoluteString
        if let inFlight = downloadTasks[taskKey] {
            return await inFlight.value
        }
        let task = Task<URL?, Never> {
            let blockedResolved = await Task.detached(priority: .utility) {
                Self.isBlockedPublicDownloadHostResolved(url.host)
            }.value
            guard !blockedResolved else { return nil }
            var req = URLRequest(url: url)
            req.timeoutInterval = 30.0
            req.httpShouldHandleCookies = false
            guard let (tmp, resp) = try? await MiloSafePublicURLSession.shared.download(for: req),
                  let http = resp as? HTTPURLResponse,
                  (200..<300).contains(http.statusCode) else {
                return nil
            }
            // Reject redirects to private/internal targets and oversized (>50 MiB) remote files.
            if let finalHost = http.url?.host, Self.isBlockedPublicDownloadHostResolved(finalHost) {
                try? fm.removeItem(at: tmp)
                return nil
            }
            let maxDownloadBytes: Int64 = 50 * 1024 * 1024
            if let attrs = try? fm.attributesOfItem(atPath: tmp.path),
               let size = (attrs[.size] as? NSNumber)?.int64Value,
               size > maxDownloadBytes {
                try? fm.removeItem(at: tmp)
                return nil
            }
            if fm.fileExists(atPath: target.path) {
                try? fm.removeItem(at: tmp)
                return target
            }
            do {
                try fm.moveItem(at: tmp, to: target)
                return target
            } catch {
                try? fm.removeItem(at: tmp)
                return fm.fileExists(atPath: target.path) ? target : nil
            }
        }
        downloadTasks[taskKey] = task
        let out = await task.value
        downloadTasks.removeValue(forKey: taskKey)
        return out
    }

    public func loadMediaThumbnail(for attachment: ComposerAttachment) async -> (image: NSImage?, duration: String?, localURL: URL?) {
        if let raw = attachment.uriString, raw.hasPrefix("data:image/") {
            if let hit = MiloImageCache.shared.cachedImage(forKey: raw) {
                return (hit, nil, nil)
            }
            let decoded: NSImage? = await Task.detached(priority: .userInitiated) {
                guard let commaIdx = raw.firstIndex(of: ",") else { return nil }
                let b64 = String(raw[raw.index(after: commaIdx)...])
                guard let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters) else { return nil }
                return NSImage(data: data)
            }.value
            if let decoded {
                MiloImageCache.shared.storeImage(decoded, forKey: raw)
            }
            return (decoded, nil, nil)
        }
        // Fast path for remote attachments: fetch lightweight JPEG thumb (+ video duration) from daemon
        // without downloading a 200 MB video just to draw its preview card.
        if localFileURL(for: attachment) == nil,
           let client = daemonClient,
           let remoteCand = [attachment.remotePath, attachment.uriString]
               .compactMap({ $0?.trimmingCharacters(in: .whitespacesAndNewlines) })
               .first(where: { $0.contains("/v1/attachments/") }) {
            let thumbCacheKey = "remote_thumb::\(client.currentCacheNamespace)::\(remoteCand)"
            if let hit = MiloImageCache.shared.cachedImage(forKey: thumbCacheKey) {
                return (hit, videoDurationCache[thumbCacheKey], nil)
            }
            if let fetched = await client.fetchAttachmentThumb(remotePathOrName: remoteCand, maxDim: 480),
               let img = NSImage(data: fetched.imageData) {
                MiloImageCache.shared.storeImage(img, forKey: thumbCacheKey)
                let durStr = fetched.durationMs > 0 ? Self.formatDuration(Double(fetched.durationMs) / 1000.0) : nil
                if let durStr {
                    videoDurationCache[thumbCacheKey] = durStr
                }
                return (img, durStr, nil)
            }
        }
        guard let url = await resolveOrDownload(attachment: attachment) else {
            return (nil, nil, nil)
        }
        if Self.isVideo(attachment, resolvedURL: url) {
            let cacheKey = "video_thumb::\(url.path)"
            if let hit = MiloImageCache.shared.cachedImage(forKey: cacheKey) {
                return (hit, videoDurationCache[url.path], url)
            }
            if let inFlight = videoThumbTasks[url.path] {
                let (img, dur) = await inFlight.value
                return (img, dur, url)
            }
            let task = Task<(NSImage?, String?), Never> {
                let asset = AVURLAsset(url: url)
                let durSec: Double = await {
                    if let d = try? await asset.load(.duration) {
                        let s = CMTimeGetSeconds(d)
                        return (s.isFinite && s > 0) ? s : 0
                    }
                    return 0
                }()
                let durStr: String? = durSec > 0 ? Self.formatDuration(durSec) : nil
                let gen = AVAssetImageGenerator(asset: asset)
                gen.appliesPreferredTrackTransform = true
                gen.maximumSize = CGSize(width: 640, height: 640)
                let targetTime = CMTime(seconds: min(0.5, max(0.0, durSec * 0.1)), preferredTimescale: 600)
                var cgImage = try? await gen.image(at: targetTime).image
                if cgImage == nil {
                    cgImage = try? await gen.image(at: .zero).image
                }
                let nsImg = cgImage.map { NSImage(cgImage: $0, size: .zero) }
                return (nsImg, durStr)
            }
            videoThumbTasks[url.path] = task
            let (img, dur) = await task.value
            videoThumbTasks.removeValue(forKey: url.path)
            if let img {
                MiloImageCache.shared.storeImage(img, forKey: cacheKey)
            }
            if let dur {
                videoDurationCache[url.path] = dur
            }
            return (img, dur, url)
        }
        if Self.isImage(attachment, resolvedURL: url) {
            let cacheKey = url.path
            if let hit = MiloImageCache.shared.cachedImage(forKey: cacheKey) {
                return (hit, nil, url)
            }
            let img = await Task.detached(priority: .userInitiated) {
                NSImage(contentsOf: url)
            }.value
            if let img {
                MiloImageCache.shared.storeImage(img, forKey: cacheKey)
            }
            return (img, nil, url)
        }
        return (nil, nil, url)
    }

    private static func formatDuration(_ totalSeconds: Double) -> String {
        let secs = max(0, Int(totalSeconds.rounded()))
        let h = secs / 3600
        let m = (secs % 3600) / 60
        let s = secs % 60
        if h > 0 {
            return String(format: "%d:%02d:%02d", h, m, s)
        }
        return String(format: "%d:%02d", m, s)
    }
}

@MainActor
public final class MiloImageCache {
    public static let shared = MiloImageCache()
    private let cache: NSCache<NSString, NSImage> = {
        let c = NSCache<NSString, NSImage>()
        c.countLimit = 120
        return c
    }()

    private init() {}

    public func cachedImage(forKey key: String) -> NSImage? {
        cache.object(forKey: key as NSString)
    }

    public func storeImage(_ image: NSImage, forKey key: String) {
        cache.setObject(image, forKey: key as NSString)
    }

    public func clearAll() {
        cache.removeAllObjects()
    }

    /// Memory-only lookup safe to call synchronously inside SwiftUI `body` (zero disk I/O or decoding).
    public func memoryCachedImage(for pathOrUri: String) -> NSImage? {
        let clean = pathOrUri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        if let hit = cache.object(forKey: clean as NSString) {
            return hit
        }
        if clean.hasPrefix("file://"), let url = URL(string: clean) {
            if let hit = cache.object(forKey: url.path as NSString) {
                return hit
            }
            if let hit = cache.object(forKey: "video_thumb::\(url.path)" as NSString) {
                return hit
            }
        } else if clean.hasPrefix("/") {
            if let hit = cache.object(forKey: "video_thumb::\(clean)" as NSString) {
                return hit
            }
        }
        return nil
    }

    /// Asynchronous off-main-thread image decode + memory cache store.
    public func loadImageAsync(for pathOrUri: String) async -> NSImage? {
        let clean = pathOrUri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        if let hit = memoryCachedImage(for: clean) {
            return hit
        }
        if clean.hasPrefix("data:image/") {
            let decoded: NSImage? = await Task.detached(priority: .userInitiated) {
                guard let commaIdx = clean.firstIndex(of: ",") else { return nil }
                let b64 = String(clean[clean.index(after: commaIdx)...])
                guard let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters) else { return nil }
                return NSImage(data: data)
            }.value
            if let decoded {
                cache.setObject(decoded, forKey: clean as NSString)
            }
            return decoded
        }
        guard let url = MiloAttachmentResolver.shared.localFileURL(for: clean) else {
            return nil
        }
        let ext = url.pathExtension.lowercased()
        if miloVideoExtensions.contains(ext) {
            return cache.object(forKey: "video_thumb::\(url.path)" as NSString)
        }
        if let hit = cache.object(forKey: url.path as NSString) {
            return hit
        }
        let path = url.path
        let decoded: NSImage? = await Task.detached(priority: .userInitiated) {
            NSImage(contentsOfFile: path)
        }.value
        if let decoded {
            cache.setObject(decoded, forKey: clean as NSString)
            cache.setObject(decoded, forKey: path as NSString)
        }
        return decoded
    }

    public func image(for pathOrUri: String) -> NSImage? {
        let clean = pathOrUri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        if let hit = cache.object(forKey: clean as NSString) {
            return hit
        }
        if clean.hasPrefix("data:image/"),
           let commaIdx = clean.firstIndex(of: ",") {
            let b64 = String(clean[clean.index(after: commaIdx)...])
            if let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters),
               let img = NSImage(data: data) {
                cache.setObject(img, forKey: clean as NSString)
                return img
            }
            return nil
        }
        guard let url = MiloAttachmentResolver.shared.localFileURL(for: clean) else {
            return nil
        }
        let ext = url.pathExtension.lowercased()
        if miloVideoExtensions.contains(ext) {
            return cache.object(forKey: "video_thumb::\(url.path)" as NSString)
        }
        if let hit = cache.object(forKey: url.path as NSString) {
            return hit
        }
        guard let img = NSImage(contentsOfFile: url.path) else {
            return nil
        }
        cache.setObject(img, forKey: clean as NSString)
        cache.setObject(img, forKey: url.path as NSString)
        return img
    }
}

public struct CachedAttachmentImageView: View {
    @Environment(\.miloPalette) private var palette
    public let attachment: ComposerAttachment
    public var maxWidth: CGFloat = 240
    public var maxHeight: CGFloat = 156
    public var cornerRadius: CGFloat = 12
    public var compactThumbnail: Bool = false
    public var onTap: (() -> Void)? = nil

    @State private var loadedImage: NSImage? = nil
    @State private var videoDuration: String? = nil
    @State private var isLoading: Bool = false
    @State private var loadFailed: Bool = false
    @State private var retryNonce: Int = 0

    public init(
        attachment: ComposerAttachment,
        maxWidth: CGFloat = 240,
        maxHeight: CGFloat = 156,
        cornerRadius: CGFloat = 12,
        compactThumbnail: Bool = false,
        onTap: (() -> Void)? = nil
    ) {
        self.attachment = attachment
        self.maxWidth = maxWidth
        self.maxHeight = maxHeight
        self.cornerRadius = cornerRadius
        self.compactThumbnail = compactThumbnail
        self.onTap = onTap
    }

    private var taskKey: String {
        "\(attachment.id)|\(attachment.uriString ?? "")|\(attachment.remotePath ?? "")|\(attachment.kind.rawValue)|\(retryNonce)"
    }

    private var isCompactMode: Bool {
        compactThumbnail || maxWidth <= 44 || maxHeight <= 44
    }

    public var body: some View {
        let fastImage = loadedImage
            ?? MiloImageCache.shared.memoryCachedImage(for: attachment.uriString ?? "")
            ?? MiloImageCache.shared.memoryCachedImage(for: attachment.remotePath ?? "")
        let isVideo = MiloAttachmentResolver.isVideo(attachment)
        let isImage = MiloAttachmentResolver.isImage(attachment)

        let card = Group {
            if let fastImage {
                ZStack {
                    Image(nsImage: fastImage)
                        .resizable()
                        .scaledToFill()
                        .frame(
                            width: isCompactMode ? maxWidth : nil,
                            height: isCompactMode ? maxHeight : nil
                        )
                        .frame(maxWidth: maxWidth, maxHeight: maxHeight)
                        .clipped()

                    if isVideo && !isCompactMode {
                        Circle()
                            .fill(Color.black.opacity(0.56))
                            .frame(width: 40, height: 40)
                            .overlay(
                                MiloIconView(.PLAY, size: 18)
                                    .foregroundStyle(Color.white)
                                    .offset(x: 1)
                            )
                    }

                    if isVideo && !isCompactMode, let videoDuration, !videoDuration.isEmpty {
                        VStack {
                            Spacer()
                            HStack {
                                Spacer()
                                Text(videoDuration)
                                    .font(.system(size: MiloTypography.xs, weight: .semibold, design: .monospaced))
                                    .foregroundStyle(Color.white)
                                    .padding(.horizontal, 7)
                                    .padding(.vertical, 3)
                                    .background(Color.black.opacity(0.68), in: Capsule())
                                    .padding(7)
                            }
                        }
                    }
                }
                .frame(
                    width: isCompactMode ? maxWidth : nil,
                    height: isCompactMode ? maxHeight : nil
                )
                .frame(maxWidth: maxWidth, maxHeight: maxHeight)
                .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .strokeBorder(palette.border, lineWidth: isCompactMode ? 0.5 : 1)
                )
            } else if isCompactMode {
                ZStack {
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(palette.accent.opacity(0.14))
                    MiloIconView(
                        isVideo ? .VIDEO : (isImage ? .IMAGE : .FILE),
                        size: max(12, min(maxWidth, maxHeight) * 0.6)
                    )
                    .foregroundStyle(palette.accent)
                }
                .frame(width: maxWidth, height: maxHeight)
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .strokeBorder(palette.border, lineWidth: 0.5)
                )
            } else {
                HStack(spacing: 10) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(palette.accent.opacity(0.14))
                            .frame(width: 34, height: 34)
                        MiloIconView(
                            isVideo ? .VIDEO : (isImage ? .IMAGE : .FILE),
                            size: 17
                        )
                        .foregroundStyle(palette.accent)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(attachment.name)
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(palette.textPrimary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                        HStack(spacing: 6) {
                            Text(isVideo ? "视频" : (isImage ? "图片" : attachment.inferredFileExtension))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.accent)
                            if let sizeLabel = attachment.formattedSizeLabel {
                                Text("· \(sizeLabel)")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                            if isLoading {
                                Text("· 加载中…")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textSecondary)
                            } else if loadFailed && (isImage || isVideo) {
                                Text("· 加载失败")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.danger)
                            }
                        }
                        .lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    if loadFailed && (isImage || isVideo) {
                        Button {
                            retryNonce += 1
                        } label: {
                            MiloIconView(.REFRESH, size: 14)
                                .foregroundStyle(palette.accent)
                                .frame(width: 24, height: 24)
                        }
                        .buttonStyle(.miloPlain)
                        .help("重试加载预览")
                    }
                }
                .padding(.horizontal, 11)
                .padding(.vertical, 8)
                .frame(minWidth: 160, maxWidth: max(maxWidth, 240))
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .strokeBorder(loadFailed ? palette.danger.opacity(0.6) : palette.border, lineWidth: 1)
                )
            }
        }
        .task(id: taskKey) {
            if loadedImage != nil {
                loadedImage = nil
                videoDuration = nil
            }
            loadFailed = false
            guard isImage || isVideo else { return }
            let cachedHit = MiloImageCache.shared.memoryCachedImage(for: attachment.uriString ?? "")
                ?? MiloImageCache.shared.memoryCachedImage(for: attachment.remotePath ?? "")
            if let cachedHit, !isVideo {
                loadedImage = cachedHit
                return
            }
            isLoading = true
            let res = await MiloAttachmentResolver.shared.loadMediaThumbnail(for: attachment)
            if let img = res.image {
                loadedImage = img
            } else {
                loadFailed = true
            }
            if let dur = res.duration {
                videoDuration = dur
            }
            isLoading = false
        }

        if let onTap {
            Button(action: onTap) { card }
                .buttonStyle(.miloPlain)
        } else {
            card
        }
    }
}

private struct MiloPDFPreviewView: NSViewRepresentable {
    let document: PDFDocument

    func makeNSView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.displayMode = .singlePageContinuous
        view.displayDirection = .vertical
        view.document = document
        return view
    }

    func updateNSView(_ nsView: PDFView, context: Context) {
        if nsView.document !== document {
            nsView.document = document
        }
    }
}

public struct AttachmentLightboxSheet: View {
    @Environment(\.miloPalette) private var palette
    public let attachment: ComposerAttachment
    public let onClose: () -> Void

    @State private var resolvedURL: URL? = nil
    @State private var loadedImage: NSImage? = nil
    @State private var videoPlayer: AVPlayer? = nil
    @State private var pdfDocument: PDFDocument? = nil
    @State private var textPreview: String? = nil
    @State private var isLoading: Bool = true
    @State private var loadError: String? = nil
    @State private var downloadProgress: Double = 0
    @State private var downloadedBytes: Int64 = 0
    @State private var expectedBytes: Int64 = 0
    @State private var reloadNonce: Int = 0
    @State private var isZoomed: Bool = false

    public init(attachment: ComposerAttachment, onClose: @escaping () -> Void) {
        self.attachment = attachment
        self.onClose = onClose
    }

    private var taskKey: String {
        "\(attachment.id)|\(attachment.uriString ?? "")|\(attachment.remotePath ?? "")|\(reloadNonce)"
    }

    public var body: some View {
        let isVideo = MiloAttachmentResolver.isVideo(attachment, resolvedURL: resolvedURL)
        let isImage = MiloAttachmentResolver.isImage(attachment, resolvedURL: resolvedURL)
        let isAudio = MiloAttachmentResolver.isAudio(attachment, resolvedURL: resolvedURL)

        VStack(spacing: 14) {
            HStack(spacing: 10) {
                MiloIconView(isVideo ? .VIDEO : (isImage ? .IMAGE : .FILE), size: 17)
                    .foregroundStyle(palette.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(attachment.name)
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    HStack(spacing: 8) {
                        Text(attachment.kind.localizedLabel)
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                        if let sizeLabel = attachment.formattedSizeLabel
                            ?? resolvedURL.flatMap({ MiloAttachmentResolver.fileSize(for: $0) }).map({ ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) }) {
                            Text("· \(sizeLabel)")
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textMuted)
                        }
                        if let mime = attachment.mimeType, !mime.isEmpty {
                            Text("· \(mime)")
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                        }
                    }
                }
                Spacer()
                if loadedImage != nil && !isVideo {
                    MiloPillButton(title: isZoomed ? "适应窗口" : "放大 2x", icon: .SEARCH) {
                        isZoomed.toggle()
                    }
                }
                if let resolvedURL {
                    MiloPillButton(title: "另存为…", icon: .FOLDER_OUTPUT) {
                        MiloAttachmentResolver.saveAttachmentAs(url: resolvedURL, suggestedName: attachment.name)
                    }
                    MiloPillButton(title: "在 Finder 中显示", icon: .FOLDER) {
                        NSWorkspace.shared.activateFileViewerSelecting([resolvedURL])
                    }
                    MiloPillButton(title: "默认应用打开", icon: .SHARE_UP) {
                        MiloAttachmentResolver.openAttachmentSafely(resolvedURL)
                    }
                }
                MiloPillButton(title: "关闭", icon: .CLOSE, action: onClose)
            }
            Divider().overlay(palette.border)

            Group {
                if let player = videoPlayer, (isVideo || isAudio) {
                    VideoPlayer(player: player)
                        .frame(maxWidth: 760, minHeight: isAudio ? 96 : 360, maxHeight: isAudio ? 140 : 480)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(palette.border, lineWidth: 1)
                        )
                } else if let loadedImage, !isVideo {
                    if isZoomed {
                        let naturalW = max(1, loadedImage.size.width)
                        let naturalH = max(1, loadedImage.size.height)
                        let fitScale = min(760.0 / naturalW, 500.0 / naturalH, 1.0)
                        let zoomedW = naturalW * fitScale * 2.0
                        let zoomedH = naturalH * fitScale * 2.0
                        ScrollView([.horizontal, .vertical]) {
                            Image(nsImage: loadedImage)
                                .resizable()
                                .aspectRatio(contentMode: .fit)
                                .frame(width: zoomedW, height: zoomedH)
                                .padding(8)
                        }
                        .frame(maxWidth: 760, maxHeight: 500)
                        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    } else {
                        Image(nsImage: loadedImage)
                            .resizable()
                            .scaledToFit()
                            .frame(maxWidth: 760, maxHeight: 500)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                } else if let pdfDocument {
                    MiloPDFPreviewView(document: pdfDocument)
                        .frame(maxWidth: 760, minHeight: 420, maxHeight: 500)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(palette.border, lineWidth: 1)
                        )
                } else if let textPreview {
                    ScrollView([.vertical, .horizontal]) {
                        Text(textPreview)
                            .font(.system(size: MiloTypography.mono, design: .monospaced))
                            .foregroundStyle(palette.textPrimary)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(14)
                    }
                    .frame(maxWidth: 760, minHeight: 340, maxHeight: 500)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .stroke(palette.border, lineWidth: 1)
                    )
                } else {
                    VStack(spacing: 12) {
                        MiloIconView(isVideo ? .VIDEO : (isImage ? .IMAGE : .FILE), size: 38)
                            .foregroundStyle(loadError != nil ? palette.danger : palette.accent)
                        Text(attachment.name)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        let pathText = resolvedURL?.path ?? attachment.uriString ?? attachment.remotePath ?? ""
                        if isLoading {
                            VStack(spacing: 8) {
                                if expectedBytes > 0 {
                                    let pct = Int((min(max(downloadProgress, 0), 1) * 100).rounded())
                                    let sentStr = ByteCountFormatter.string(fromByteCount: downloadedBytes, countStyle: .file)
                                    let totStr = ByteCountFormatter.string(fromByteCount: expectedBytes, countStyle: .file)
                                    Text("正在下载 \(pct)% · \(sentStr) / \(totStr)")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                    ProgressView(value: min(max(downloadProgress, 0), 1))
                                        .frame(width: 240)
                                } else {
                                    Text("正在从宿主机获取或解析文件…")
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                    ProgressView()
                                        .controlSize(.small)
                                }
                            }
                        } else if let loadError {
                            Text(loadError)
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.danger)
                            MiloPillButton(title: "重试下载", icon: .REFRESH) {
                                reloadNonce += 1
                            }
                        } else {
                            Text(pathText.isEmpty ? "本地附件（\(attachment.kind.localizedLabel)）" : pathText)
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textMuted)
                                .textSelection(.enabled)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 24)
                            if let resolvedURL {
                                HStack(spacing: 10) {
                                    MiloPillButton(title: "另存为…", icon: .FOLDER_OUTPUT) {
                                        MiloAttachmentResolver.saveAttachmentAs(url: resolvedURL, suggestedName: attachment.name)
                                    }
                                    MiloPillButton(title: "用默认应用打开", icon: .SHARE_UP) {
                                        MiloAttachmentResolver.openAttachmentSafely(resolvedURL)
                                    }
                                    MiloPillButton(title: "在 Finder 中显示", icon: .FOLDER) {
                                        NSWorkspace.shared.activateFileViewerSelecting([resolvedURL])
                                    }
                                }
                                .padding(.top, 4)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 260)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                }
            }
        }
        .padding(20)
        .frame(width: 820)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            onClose()
            return .handled
        }
        .task(id: taskKey) {
            videoPlayer?.pause()
            videoPlayer = nil
            resolvedURL = nil
            loadedImage = nil
            pdfDocument = nil
            textPreview = nil
            loadError = nil
            downloadProgress = 0
            downloadedBytes = 0
            expectedBytes = attachment.sizeBytes ?? 0
            isZoomed = false
            isLoading = true
            if let raw = attachment.uriString, raw.hasPrefix("data:image/") {
                let decoded: NSImage? = await Task.detached(priority: .userInitiated) {
                    guard let commaIdx = raw.firstIndex(of: ",") else { return nil }
                    let b64 = String(raw[raw.index(after: commaIdx)...])
                    guard let data = Data(base64Encoded: b64, options: .ignoreUnknownCharacters) else { return nil }
                    return NSImage(data: data)
                }.value
                if let decoded {
                    loadedImage = decoded
                    isLoading = false
                    return
                }
            }
            let fastImg = MiloImageCache.shared.memoryCachedImage(for: attachment.uriString ?? "")
                ?? MiloImageCache.shared.memoryCachedImage(for: attachment.remotePath ?? "")
            if fastImg != nil && !isVideo {
                loadedImage = fastImg
            }
            let url = await MiloAttachmentResolver.shared.resolveOrDownload(attachment: attachment) { sent, total in
                Task { @MainActor in
                    downloadedBytes = sent
                    let effTotal = total > 0 ? total : (attachment.sizeBytes ?? 0)
                    expectedBytes = effTotal
                    if effTotal > 0 {
                        downloadProgress = min(1.0, Double(sent) / Double(effTotal))
                    }
                }
            }
            resolvedURL = url
            if let url {
                if MiloAttachmentResolver.isVideo(attachment, resolvedURL: url) || MiloAttachmentResolver.isAudio(attachment, resolvedURL: url) {
                    let avPlayer = AVPlayer(url: url)
                    videoPlayer = avPlayer
                } else if MiloAttachmentResolver.isImage(attachment, resolvedURL: url) {
                    if loadedImage == nil {
                        let img = await Task.detached(priority: .userInitiated) { NSImage(contentsOf: url) }.value
                        loadedImage = img
                    }
                } else if url.pathExtension.lowercased() == "pdf" {
                    let pdfData = await Task.detached(priority: .userInitiated) { try? Data(contentsOf: url) }.value
                    pdfDocument = pdfData.flatMap { PDFDocument(data: $0) }
                } else if miloTextExtensions.contains(url.pathExtension.lowercased())
                    || (attachment.mimeType?.hasPrefix("text/") == true)
                    || (attachment.mimeType?.contains("json") == true) {
                    let txt: String? = await Task.detached(priority: .userInitiated) {
                        guard let fh = try? FileHandle(forReadingFrom: url) else { return nil }
                        defer { try? fh.close() }
                        guard let data = try? fh.read(upToCount: 256 * 1024) else { return nil }
                        return String(data: data, encoding: .utf8)
                    }.value
                    textPreview = txt
                }
            } else if loadedImage == nil {
                loadError = "文件下载失败，请检查与宿主机的连接后重试"
            }
            isLoading = false
        }
        .onDisappear {
            videoPlayer?.pause()
            videoPlayer = nil
        }
    }
}

/// Shared composer staged attachment pill showing live upload progress, completion check, failure/retry, and cancel.
public struct MiloStagedAttachmentPillView: View {
    @Environment(\.miloPalette) private var palette
    public let attachment: ComposerAttachment
    public let canRemove: Bool
    public let onPreview: () -> Void
    public let onRetry: (() -> Void)?
    public let onRemove: () -> Void

    public init(
        attachment: ComposerAttachment,
        canRemove: Bool = true,
        onPreview: @escaping () -> Void,
        onRetry: (() -> Void)? = nil,
        onRemove: @escaping () -> Void
    ) {
        self.attachment = attachment
        self.canRemove = canRemove
        self.onPreview = onPreview
        self.onRetry = onRetry
        self.onRemove = onRemove
    }

    public var body: some View {
        let isFailed = attachment.uploadStatus == .failed
        let isUploading = attachment.uploadStatus == .uploading || attachment.uploadStatus == .preparing
        let isUploaded = attachment.uploadStatus == .uploaded

        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 6) {
                ZStack {
                    CachedAttachmentImageView(
                        attachment: attachment,
                        maxWidth: 22,
                        maxHeight: 22,
                        cornerRadius: 4,
                        compactThumbnail: true
                    )
                    .frame(width: 22, height: 22)
                    .clipped()
                    .opacity(isUploading ? 0.55 : 1.0)

                    if isUploading {
                        Circle()
                            .trim(from: 0, to: max(0.12, CGFloat(min(max(attachment.uploadProgress, 0), 1))))
                            .stroke(palette.accent, style: StrokeStyle(lineWidth: 2, lineCap: .round))
                            .rotationEffect(.degrees(-90))
                            .frame(width: 16, height: 16)
                    } else if isUploaded {
                        Circle()
                            .fill(palette.accent)
                            .frame(width: 12, height: 12)
                            .overlay(
                                MiloIconView(.CHECK, size: 8)
                                    .foregroundStyle(palette.onAccent)
                            )
                            .offset(x: 8, y: 8)
                    }
                }
                .frame(width: 22, height: 22)

                Button(action: onPreview) {
                    HStack(spacing: 5) {
                        Text(attachment.name)
                            .font(.system(size: MiloTypography.sm, weight: .medium))
                            .foregroundStyle(isFailed ? palette.danger : palette.textPrimary)
                            .lineLimit(1)
                        if let statusText = attachment.formattedUploadProgressLabel {
                            Text(statusText)
                                .font(.system(size: MiloTypography.xs, weight: isFailed ? .semibold : .regular))
                                .foregroundStyle(isFailed ? palette.danger : (isUploaded ? palette.textSecondary : palette.accent))
                                .lineLimit(1)
                        } else if let sizeLabel = attachment.formattedSizeLabel {
                            Text(sizeLabel)
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                        }
                    }
                }
                .buttonStyle(.miloPlain)

                if isFailed, let onRetry {
                    Button(action: onRetry) {
                        MiloIconView(.REFRESH, size: 13)
                            .foregroundStyle(palette.danger)
                            .frame(width: 20, height: 20)
                    }
                    .buttonStyle(.miloPlain)
                    .help("重试上传")
                }

                if canRemove {
                    Button(action: onRemove) {
                        MiloIconView(.CLOSE, size: 13)
                            .foregroundStyle(palette.textMuted)
                            .frame(width: 20, height: 20)
                    }
                    .buttonStyle(.miloPlain)
                    .help(isUploading ? "取消上传并移除" : "移除附件")
                }
            }
            .padding(.horizontal, 10)
            .frame(height: 30)

            if isUploading {
                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Rectangle().fill(palette.border.opacity(0.6))
                        Rectangle()
                            .fill(palette.accent)
                            .frame(width: max(8, geo.size.width * CGFloat(min(max(attachment.uploadProgress, 0.04), 1.0))))
                    }
                }
                .frame(height: 2)
            }
        }
        .background(isFailed ? palette.danger.opacity(0.08) : palette.bgElevated, in: RoundedRectangle(cornerRadius: 15, style: .continuous))
        .clipShape(RoundedRectangle(cornerRadius: 15, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 15, style: .continuous)
                .strokeBorder(isFailed ? palette.danger.opacity(0.65) : palette.border, lineWidth: 1)
        )
    }
}

// MARK: - Scroll Activity Tracker & Hardware-Backed Smooth Scrolling

@MainActor
public final class MiloScrollActivityTracker {
    public static let shared = MiloScrollActivityTracker()

    public private(set) var isScrolling: Bool = false
    public private(set) var isUserLiveScrolling: Bool = false

    private final class WeakScrollEntry {
        weak var scrollView: NSScrollView?
        let tokens: [NSObjectProtocol]

        init(scrollView: NSScrollView, tokens: [NSObjectProtocol]) {
            self.scrollView = scrollView
            self.tokens = tokens
        }
    }

    private final class WeakWindowEntry {
        weak var window: NSWindow?

        init(window: NSWindow) {
            self.window = window
        }
    }

    private var isInstalled = false
    private var localMonitor: Any?
    private var resignActiveToken: NSObjectProtocol?
    private var observedScrollViews: [ObjectIdentifier: WeakScrollEntry] = [:]
    private var disabledWindows: [ObjectIdentifier: WeakWindowEntry] = [:]
    private var stateObservers: [UUID: @MainActor (Bool) -> Void] = [:]
    private var settleTimer: DispatchSourceTimer?
    private var lastWheelTimestamp: TimeInterval = 0

    private init() {}

    @discardableResult
    public func addScrollStateObserver(_ handler: @escaping @MainActor (Bool) -> Void) -> UUID {
        let id = UUID()
        stateObservers[id] = handler
        return id
    }

    public func removeScrollStateObserver(_ id: UUID) {
        stateObservers.removeValue(forKey: id)
    }

    public func ensureInstalled() {
        guard !isInstalled else { return }
        isInstalled = true
        localMonitor = NSEvent.addLocalMonitorForEvents(matching: [.scrollWheel, .mouseMoved]) { event in
            MainActor.assumeIsolated {
                if event.type == .mouseMoved && !Self.shared.isScrolling {
                    return
                }
                Self.shared.handleEvent(event)
            }
            return event
        }
        resignActiveToken = NotificationCenter.default.addObserver(
            forName: NSApplication.didResignActiveNotification,
            object: nil,
            queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                Self.shared.clearScrollState()
            }
        }
    }

    public func observeScrollView(_ scrollView: NSScrollView) {
        ensureInstalled()
        let key = ObjectIdentifier(scrollView)
        if let existing = observedScrollViews[key], existing.scrollView === scrollView {
            return
        }
        if let stale = observedScrollViews.removeValue(forKey: key) {
            for token in stale.tokens {
                NotificationCenter.default.removeObserver(token)
            }
        }
        // Prune deallocated scroll views lazily
        let deadKeys = observedScrollViews.compactMap { entryKey, entry in
            entry.scrollView == nil ? entryKey : nil
        }
        for dk in deadKeys {
            if let dead = observedScrollViews.removeValue(forKey: dk) {
                for token in dead.tokens {
                    NotificationCenter.default.removeObserver(token)
                }
            }
        }

        let startToken = NotificationCenter.default.addObserver(
            forName: NSScrollView.willStartLiveScrollNotification,
            object: scrollView,
            queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                Self.shared.markLiveScrollStarted()
            }
        }
        let liveToken = NotificationCenter.default.addObserver(
            forName: NSScrollView.didLiveScrollNotification,
            object: scrollView,
            queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                Self.shared.markLiveScrollTick()
            }
        }
        let endToken = NotificationCenter.default.addObserver(
            forName: NSScrollView.didEndLiveScrollNotification,
            object: scrollView,
            queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                Self.shared.markLiveScrollEnded()
            }
        }
        observedScrollViews[key] = WeakScrollEntry(scrollView: scrollView, tokens: [startToken, liveToken, endToken])
    }

    private func markLiveScrollStarted() {
        isUserLiveScrolling = true
        lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
        setScrolling(true)
    }

    private func markLiveScrollTick() {
        lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
        setScrolling(true)
    }

    private func markLiveScrollEnded() {
        isUserLiveScrolling = false
        lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
        setScrolling(true)
    }

    private func handleEvent(_ event: NSEvent) {
        switch event.type {
        case .scrollWheel:
            let phase = event.phase
            let momentum = event.momentumPhase
            if phase == .began || phase == .changed {
                isUserLiveScrolling = true
                lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
                setScrolling(true)
            } else if momentum == .began || momentum == .changed {
                isUserLiveScrolling = false
                lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
                setScrolling(true)
            } else if momentum == .ended || momentum == .cancelled {
                clearScrollState()
            } else if phase == .ended || phase == .cancelled {
                isUserLiveScrolling = false
                lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
                setScrolling(true)
            } else if abs(event.scrollingDeltaX) + abs(event.scrollingDeltaY) > 0.1 {
                lastWheelTimestamp = ProcessInfo.processInfo.systemUptime
                setScrolling(true)
            }
        case .mouseMoved:
            guard isScrolling, !isUserLiveScrolling else { return }
            if ProcessInfo.processInfo.systemUptime - lastWheelTimestamp > 0.14 {
                clearScrollState()
            }
        default:
            break
        }
    }

    private func setScrolling(_ active: Bool) {
        guard isScrolling != active else { return }
        isScrolling = active
        if active {
            pauseObservedWindowsCursorRects()
            startSettleTimerIfNeeded()
        } else {
            stopSettleTimer()
            restoreObservedWindowsCursorRects()
        }
        for observer in stateObservers.values {
            observer(active)
        }
    }

    private func startSettleTimerIfNeeded() {
        guard settleTimer == nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: .main)
        timer.schedule(deadline: .now() + .milliseconds(60), repeating: .milliseconds(60), leeway: .milliseconds(15))
        timer.setEventHandler { [weak self] in
            MainActor.assumeIsolated {
                self?.checkSettleTimer()
            }
        }
        settleTimer = timer
        timer.resume()
    }

    private func stopSettleTimer() {
        settleTimer?.cancel()
        settleTimer = nil
    }

    private func checkSettleTimer() {
        guard isScrolling else {
            stopSettleTimer()
            return
        }
        let elapsed = ProcessInfo.processInfo.systemUptime - lastWheelTimestamp
        if isUserLiveScrolling {
            // Hard fallback timeout if didEndLiveScrollNotification was missed (e.g. window closed or gesture interrupted).
            if elapsed >= 2.0 {
                clearScrollState()
            }
            return
        }
        if elapsed >= 0.18 {
            clearScrollState()
        }
    }

    private func clearScrollState() {
        isUserLiveScrolling = false
        setScrolling(false)
    }

    private func pauseObservedWindowsCursorRects() {
        for entry in observedScrollViews.values {
            guard let window = entry.scrollView?.window else { continue }
            let wid = ObjectIdentifier(window)
            guard disabledWindows[wid] == nil, window.areCursorRectsEnabled else { continue }
            window.disableCursorRects()
            disabledWindows[wid] = WeakWindowEntry(window: window)
        }
    }

    private func restoreObservedWindowsCursorRects() {
        guard !disabledWindows.isEmpty else { return }
        let entries = disabledWindows.values
        disabledWindows.removeAll()
        for entry in entries {
            guard let window = entry.window else { continue }
            window.enableCursorRects()
            window.resetCursorRects()
        }
    }
}

private final class MiloScrollTunerNSView: NSView {
    private weak var tunedScrollView: NSScrollView?
    nonisolated(unsafe) private var boundsObserver: NSObjectProtocol?
    private var lastReportedNearBottom: Bool?
    var onNearBottomChange: (@MainActor (Bool) -> Void)?

    deinit {
        if let boundsObserver {
            NotificationCenter.default.removeObserver(boundsObserver)
        }
    }

    override func hitTest(_ point: NSPoint) -> NSView? {
        nil
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        if window == nil {
            if let obs = boundsObserver {
                NotificationCenter.default.removeObserver(obs)
                boundsObserver = nil
            }
            return
        }
        scheduleTuneIfNeeded()
    }

    override func layout() {
        super.layout()
        scheduleTuneIfNeeded()
    }

    override func setFrameSize(_ newSize: NSSize) {
        super.setFrameSize(newSize)
        if newSize.width > 0 && newSize.height > 0 {
            scheduleTuneIfNeeded()
        }
    }

    fileprivate func scheduleTuneIfNeeded() {
        guard window != nil else { return }
        if tunedScrollView != nil {
            evaluateNearBottom()
            return
        }
        if !tuneTargetScrollViewIfReady() {
            DispatchQueue.main.async { [weak self] in
                _ = self?.tuneTargetScrollViewIfReady()
            }
        }
    }

    @discardableResult
    private func tuneTargetScrollViewIfReady() -> Bool {
        guard let target = enclosingScrollView ?? findMatchingScrollViewInWindow() else {
            return false
        }
        tunedScrollView = target
        target.drawsBackground = false
        target.wantsLayer = true
        target.contentView.wantsLayer = true
        MiloScrollActivityTracker.shared.observeScrollView(target)

        if onNearBottomChange != nil, boundsObserver == nil {
            let clipView = target.contentView
            clipView.postsBoundsChangedNotifications = true
            boundsObserver = NotificationCenter.default.addObserver(
                forName: NSView.boundsDidChangeNotification,
                object: clipView,
                queue: .main
            ) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.evaluateNearBottom()
                }
            }
            evaluateNearBottom()
        }
        return true
    }

    private func evaluateNearBottom() {
        guard let onNearBottomChange, let sv = tunedScrollView else { return }
        let clipView = sv.contentView
        let clipBounds = clipView.bounds
        let docFrame = sv.documentView?.frame ?? .zero
        let isNear: Bool
        if docFrame.height <= clipBounds.height + 8.0 {
            isNear = true
        } else if clipView.isFlipped {
            isNear = clipBounds.maxY >= docFrame.maxY - 64.0
        } else {
            isNear = clipBounds.minY <= docFrame.minY + 64.0
        }
        if lastReportedNearBottom != isNear {
            lastReportedNearBottom = isNear
            onNearBottomChange(isNear)
        }
    }

    private func findMatchingScrollViewInWindow() -> NSScrollView? {
        guard let rootView = window?.contentView, bounds.width > 0, bounds.height > 0 else {
            return nil
        }
        let selfRect = convert(bounds, to: nil)
        var bestMatch: NSScrollView?
        var bestDelta = CGFloat.greatestFiniteMagnitude

        func scan(_ view: NSView) {
            if let sv = view as? NSScrollView {
                let svRect = sv.convert(sv.bounds, to: nil)
                let delta = abs(svRect.minX - selfRect.minX)
                    + abs(svRect.minY - selfRect.minY)
                    + abs(svRect.width - selfRect.width)
                    + abs(svRect.height - selfRect.height)
                if delta < 32.0 && delta < bestDelta {
                    bestDelta = delta
                    bestMatch = sv
                }
            }
            for sub in view.subviews {
                scan(sub)
            }
        }
        scan(rootView)
        return bestMatch
    }
}

private struct MiloScrollTunerRepresentable: NSViewRepresentable {
    var onNearBottomChange: (@MainActor (Bool) -> Void)?

    func makeNSView(context: Context) -> MiloScrollTunerNSView {
        let view = MiloScrollTunerNSView()
        view.wantsLayer = false
        view.onNearBottomChange = onNearBottomChange
        return view
    }

    func updateNSView(_ nsView: MiloScrollTunerNSView, context: Context) {
        nsView.onNearBottomChange = onNearBottomChange
        nsView.scheduleTuneIfNeeded()
    }

    func sizeThatFits(_ proposal: ProposedViewSize, nsView: MiloScrollTunerNSView, context: Context) -> CGSize {
        CGSize(width: proposal.width ?? 0, height: proposal.height ?? 0)
    }
}

public extension View {
    func miloSmoothScroll(onNearBottomChange: (@MainActor (Bool) -> Void)? = nil) -> some View {
        background(MiloScrollTunerRepresentable(onNearBottomChange: onNearBottomChange))
    }
}

public final class MiloSafePublicURLSession: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private static let delegateInstance = MiloSafePublicURLSession()
    public static let shared: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.httpCookieAcceptPolicy = .never
        cfg.urlCredentialStorage = nil
        cfg.timeoutIntervalForRequest = 20.0
        cfg.timeoutIntervalForResource = 45.0
        return URLSession(configuration: cfg, delegate: delegateInstance, delegateQueue: nil)
    }()

    public func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        guard let nextURL = request.url,
              let scheme = nextURL.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            completionHandler(nil)
            return
        }
        if let origScheme = task.originalRequest?.url?.scheme?.lowercased(),
           origScheme == "https", scheme != "https" {
            completionHandler(nil)
            return
        }
        if MiloAttachmentResolver.isBlockedPublicDownloadHostResolved(nextURL.host) {
            completionHandler(nil)
            return
        }
        var stripped = request
        stripped.httpShouldHandleCookies = false
        if let origHost = task.originalRequest?.url?.host?.lowercased(),
           let nextHost = nextURL.host?.lowercased(),
           origHost != nextHost {
            stripped.setValue(nil, forHTTPHeaderField: "Authorization")
            stripped.setValue(nil, forHTTPHeaderField: "Cookie")
        }
        completionHandler(stripped)
    }
}

public enum MiloSafeURLRouter {
    /// Normalizes a raw markdown/user link string into a safe routable URL (or nil if unsafe/empty).
    public nonisolated static func normalizeLinkURL(_ raw: String) -> URL? {
        var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.hasPrefix("<"), trimmed.hasSuffix(">"), trimmed.count >= 2 {
            trimmed = String(trimmed.dropFirst().dropLast()).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard !trimmed.isEmpty else { return nil }

        let lower = trimmed.lowercased()
        if lower.hasPrefix("javascript:") || lower.hasPrefix("vbscript:") || lower.hasPrefix("data:") {
            return nil
        }
        // Relative or daemon attachment URL -> custom internal scheme so Lightbox opens with auth.
        if trimmed.hasPrefix("/v1/attachments/") || lower.contains("/v1/attachments/") {
            if let range = trimmed.range(of: "/v1/attachments/") {
                let relPath = String(trimmed[range.lowerBound...])
                let encoded = relPath.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? relPath
                return URL(string: "milo-attachment://open?path=\(encoded)")
            }
        }
        if lower.hasPrefix("https://") || lower.hasPrefix("http://")
            || lower.hasPrefix("mailto:") || lower.hasPrefix("conversation://")
            || lower.hasPrefix("milo://") || lower.hasPrefix("milo-attachment://") {
            if let u = URL(string: trimmed) { return u }
            if let enc = trimmed.addingPercentEncoding(withAllowedCharacters: .urlFragmentAllowed),
               let u = URL(string: enc) {
                return u
            }
            return nil
        }
        if lower.hasPrefix("file://") {
            if let u = URL(string: trimmed) { return u }
            let pathPart = String(trimmed.dropFirst("file://".count))
            return URL(fileURLWithPath: pathPart)
        }
        // Absolute macOS / Unix local file path
        if trimmed.hasPrefix("/") || trimmed.hasPrefix("~/") {
            let expanded = (trimmed as NSString).expandingTildeInPath
            return URL(fileURLWithPath: expanded)
        }
        // Schemeless web domain (e.g. www.example.com or docs.swift.org/guide)
        if isLikelySchemelessWebDomain(trimmed) {
            let candidate = "https://" + trimmed
            if let u = URL(string: candidate) { return u }
            if let enc = candidate.addingPercentEncoding(withAllowedCharacters: .urlFragmentAllowed),
               let u = URL(string: enc) {
                return u
            }
        }
        return nil
    }

    private nonisolated static func isLikelySchemelessWebDomain(_ s: String) -> Bool {
        let lower = s.lowercased()
        if lower.hasPrefix("www.") { return true }
        guard !s.contains(" "), !s.contains("\\") else { return false }
        let hostPart = String(s.split(separator: "/").first ?? Substring(s))
            .split(separator: "?").first.map(String.init) ?? s
        let labels = hostPart.split(separator: ".")
        guard labels.count >= 2, let tld = labels.last?.lowercased() else { return false }
        // Exclude source code filenames like AppStore.swift, Main.kt, index.ts
        let commonWebTLDs: Set<String> = [
            "com", "org", "net", "io", "ai", "dev", "app", "co", "cn", "edu", "gov",
            "me", "tv", "cc", "xyz", "info", "biz", "uk", "jp", "de", "fr", "kr",
            "hk", "tw", "sg", "au", "ca", "eu", "gg", "so", "to", "sh", "cloud", "tech", "site", "online"
        ]
        return commonWebTLDs.contains(tld) && labels.allSatisfy { !$0.isEmpty && $0.allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" } }
    }

    @MainActor
    @discardableResult
    public static func handle(_ url: URL, store: AppStore? = nil) -> OpenURLAction.Result {
        let effectiveURL = normalizeLinkURL(url.absoluteString) ?? url
        let scheme = effectiveURL.scheme?.lowercased() ?? ""
        switch scheme {
        case "conversation":
            if store?.openConversationLink(effectiveURL.absoluteString) == true {
                return .handled
            }
            store?.showToast("未找到对应的子代理会话")
            return .handled
        case "milo":
            store?.handleIncomingDeepLink(effectiveURL)
            return .handled
        case "milo-attachment":
            let comps = URLComponents(url: effectiveURL, resolvingAgainstBaseURL: false)
            let relPath = comps?.queryItems?.first(where: { $0.name == "path" })?.value ?? ""
            let clean = relPath.split(separator: "?").first.map(String.init) ?? relPath
            let baseName = (clean as NSString).lastPathComponent
            let ext = (baseName as NSString).pathExtension.lowercased()
            let kind: AttachmentKind = miloVideoExtensions.contains(ext) ? .VIDEO : (miloImageExtensions.contains(ext) ? .IMAGE : .FILE)
            let att = ComposerAttachment(
                id: "link_att_\(MiloAttachmentResolver.deterministicCacheKey(for: relPath))",
                kind: kind,
                name: baseName.isEmpty ? "attachment" : baseName,
                uriString: relPath,
                remotePath: relPath
            )
            store?.globalLightboxAttachment = att
            return .handled
        case "https", "http", "mailto":
            NSWorkspace.shared.open(effectiveURL)
            return .handled
        case "file":
            let fileURL = effectiveURL.standardizedFileURL
            if FileManager.default.fileExists(atPath: fileURL.path) {
                NSWorkspace.shared.activateFileViewerSelecting([fileURL])
            } else {
                store?.showToast("本地文件不存在：\(fileURL.lastPathComponent)")
            }
            return .handled
        default:
            store?.showToast("已拦截不安全的链接协议：\(scheme.isEmpty ? "unknown" : scheme)")
            return .discarded
        }
    }
}
