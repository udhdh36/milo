import AppKit
import AVFoundation
import AVKit
import CryptoKit
import ImageIO
import PDFKit
import SwiftUI
import UniformTypeIdentifiers

public struct MiloInteractiveButtonStyle: ButtonStyle {
    public var scaleOnPress: CGFloat

    public init(scaleOnPress: CGFloat = 0.97) {
        self.scaleOnPress = scaleOnPress
    }

    public func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .contentShape(Rectangle())
            .opacity(configuration.isPressed ? 0.74 : 1.0)
            .scaleEffect(configuration.isPressed ? scaleOnPress : 1.0)
            .animation(MiloMotion.press, value: configuration.isPressed)
    }
}

public extension ButtonStyle where Self == MiloInteractiveButtonStyle {
    static var miloPlain: MiloInteractiveButtonStyle { MiloInteractiveButtonStyle(scaleOnPress: 0.97) }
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
        let offTrackFill = palette.isDark ? Color.white.opacity(0.14) : Color.black.opacity(0.10)
        let offThumbFill = palette.isDark ? Color(hex: "#D4D4D4") : Color.white
        Button(action: action) {
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule(style: .circular)
                    .fill(isOn ? palette.accent : offTrackFill)
                    .overlay(
                        Capsule(style: .circular)
                            .strokeBorder(isOn ? palette.accent.opacity(0.85) : palette.borderStrong, lineWidth: 1)
                    )
                Circle()
                    .fill(isOn ? palette.onAccent : offThumbFill)
                    .frame(width: 18, height: 18)
                    .padding(3)
                    .miloShadow(.subtle, isDark: palette.isDark)
            }
            .frame(width: 42, height: 24)
            .padding(1)
            .contentShape(Capsule(style: .circular))
            .animation(MiloMotion.snappySpring, value: isOn)
        }
        .buttonStyle(.miloPlain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(L("开关", "Toggle"))
        .accessibilityValue(isOn ? L("已开启", "On") : L("已关闭", "Off"))
        .accessibilityAddTraits(.isButton)
    }
}

public struct ActivityDotView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let activity: ActivityIndicatorState
    public var size: CGFloat = 8

    @State private var breathing = false

    public init(activity: ActivityIndicatorState, size: CGFloat = 8) {
        self.activity = activity
        self.size = size
    }

    public var body: some View {
        if activity == .RUNNING {
            let haloSize = max(12, size + 4)
            let dotSize = max(5.5, min(7.5, size * 0.85))
            ZStack {
                Circle()
                    .fill(palette.accent.opacity(breathing ? 0.16 : 0.06))
                    .frame(width: haloSize, height: haloSize)
                    .scaleEffect(breathing ? 1.0 : 0.78)
                Circle()
                    .fill(palette.accent.opacity(breathing ? 0.90 : 0.42))
                    .frame(width: dotSize, height: dotSize)
                    .scaleEffect(breathing ? 1.0 : 0.88)
            }
            .frame(width: haloSize, height: haloSize)
            .onAppear {
                guard !reduceMotion else {
                    breathing = true
                    return
                }
                breathing = false
                withAnimation(MiloMotion.ambientBreath) {
                    breathing = true
                }
            }
            .onDisappear {
                breathing = false
            }
        } else {
            let color: Color = switch activity {
            case .RUNNING, .COMPLETED_DOT: palette.textMuted.opacity(0.65)
            case .NEEDS_INPUT: palette.warning
            case .FAILED: palette.danger
            case .NONE: palette.textMuted.opacity(0.45)
            }
            Circle()
                .fill(color)
                .frame(width: min(size, 6.5), height: min(size, 6.5))
        }
    }
}

public struct MiloLiveStreamingStatusView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let label: String
    public var fontSize: CGFloat = MiloTypography.sm

    @State private var pulse = false

    public init(label: String, fontSize: CGFloat = MiloTypography.sm) {
        self.label = label
        self.fontSize = fontSize
    }

    public var body: some View {
        HStack(spacing: 8) {
            ActivityDotView(activity: .RUNNING, size: 7)

            Text(MiloL10n.localize(label))
                .font(.system(size: max(MiloTypography.xs, fontSize), weight: .medium))
                .foregroundStyle(palette.textSecondary.opacity(reduceMotion ? 0.88 : (pulse ? 0.92 : 0.58)))
                .lineLimit(1)
        }
        .onAppear {
            guard !reduceMotion else {
                pulse = true
                return
            }
            pulse = false
            withAnimation(MiloMotion.ambientBreath) {
                pulse = true
            }
        }
        .onDisappear {
            pulse = false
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
            return cleanCmd.isEmpty ? L("终端命令执行", "Run Command") : L("终端命令 · \(cleanCmd)", "Command · \(cleanCmd)")
        }
        if title == "调用工具" {
            return cleanCmd.isEmpty ? L("调用工具", "Call Tool") : L("调用工具 · \(cleanCmd)", "Tool · \(cleanCmd)")
        }
        let kind = effectiveToolKind(step)
        let act = actionTitle(for: step)
        let rawTarget = kind == "shell" ? cleanCmd : targetText(for: step)
        let clippedTarget = rawTarget.count > 44 ? String(rawTarget.prefix(43)).trimmingCharacters(in: .whitespaces) + "…" : rawTarget
        guard !clippedTarget.isEmpty else { return act }
        if act.localizedCaseInsensitiveContains(clippedTarget) || clippedTarget.localizedCaseInsensitiveContains(act) {
            return act
        }
        if let sepRange = act.range(of: " · ", options: .backwards) {
            let prefix = String(act[..<sepRange.lowerBound]).trimmingCharacters(in: .whitespaces)
            let suffix = String(act[sepRange.upperBound...]).trimmingCharacters(in: .whitespaces)
            if !suffix.isEmpty, clippedTarget.localizedCaseInsensitiveContains(suffix) {
                return prefix.isEmpty ? clippedTarget : "\(prefix) · \(clippedTarget)"
            }
        }
        return "\(act) · \(clippedTarget)"
    }

    public static func resolveEffectiveProcessExpanded(
        isStreaming: Bool,
        displayedText: String,
        thinkingRaw: String,
        steps: [BotProcessStep],
        manuallyExpanded: Bool,
        manuallyCollapsedLive: Bool
    ) -> Bool {
        let hasThinking = !thinkingRaw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let hasSteps = !steps.isEmpty
        guard hasThinking || hasSteps else { return false }
        if manuallyCollapsedLive && !manuallyExpanded { return false }
        // Always collapsed by default (including while streaming/running tools);
        // expand strictly on explicit user click.
        return manuallyExpanded
    }

    public static func processHeaderPresentation(
        isStreaming: Bool,
        msgText: String,
        thinkingRaw: String,
        steps: [BotProcessStep],
        isExpanded: Bool = false
    ) -> HeaderPresentation {
        let trimmedText = msgText.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasStepWarning = steps.contains { $0.isWarning }
        let isFatalError = !isStreaming && hasStepWarning && (
            trimmedText.isEmpty ||
            trimmedText.hasPrefix("执行失败：") ||
            trimmedText.hasPrefix("执行异常：") ||
            trimmedText.hasPrefix("直连调用失败：") ||
            trimmedText.hasPrefix("子代理输出异常：") ||
            trimmedText.hasPrefix("Execution failed:") ||
            trimmedText.hasPrefix("Execution error:")
        )
        let trimmedThinking = thinkingRaw.trimmingCharacters(in: .whitespacesAndNewlines)

        let title: String
        if isStreaming {
            let explicitRunning = steps.filter {
                ["running", "in_progress", "pending", "active"].contains($0.status.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
            }
            if explicitRunning.count > 1 {
                title = summarizeToolGroup(steps, parentIsStreaming: true)
            } else if let active = explicitRunning.last {
                title = formatStreamingStepSummary(active)
            } else if let last = steps.last {
                title = formatStreamingStepSummary(last)
            } else if !trimmedThinking.isEmpty {
                if isExpanded {
                    title = L("思考中", "Thinking")
                } else {
                    let snippet = extractLatestThinkingSnippet(trimmedThinking)
                    title = snippet.isEmpty ? L("思考中", "Thinking") : L("思考 · \(snippet)", "Thinking · \(snippet)")
                }
            } else {
                title = L("思考中", "Thinking")
            }
        } else {
            let stepSummary = steps.isEmpty
                ? ""
                : summarizeToolGroup(steps, parentIsStreaming: false, maxBuckets: trimmedThinking.isEmpty ? 3 : 2)
            if !trimmedThinking.isEmpty && !stepSummary.isEmpty {
                title = "\(L("已思考", "Thought")) · \(stepSummary)"
            } else if !trimmedThinking.isEmpty {
                title = L("已思考", "Thought")
            } else if !stepSummary.isEmpty {
                title = stepSummary
            } else {
                title = L("执行过程", "Execution Trace")
            }
        }

        let rightMeta: String
        if isStreaming {
            rightMeta = steps.isEmpty ? "" : L("第 \(steps.count) 步", "Step \(steps.count)")
        } else if isFatalError {
            rightMeta = L("失败", "Failed")
        } else if !steps.isEmpty {
            let totalMs = steps.reduce(Int64(0)) { $0 + max(0, $1.durationMs) }
            if totalMs > 0 {
                rightMeta = formatDurationMsCompact(totalMs)
            } else if let last = steps.last {
                let dur = last.durationLabel.trimmingCharacters(in: .whitespacesAndNewlines)
                let lowerDur = dur.lowercased()
                if dur.isEmpty || dur == "失败" || dur == "异常" || dur == "未就绪" || dur == "运行中" || dur == "执行中"
                    || dur == "已完成" || dur == "完成" || dur == "已拦截" || dur == "已拒绝"
                    || lowerDur == "failed" || lowerDur == "error" || lowerDur == "running"
                    || lowerDur == "completed" || lowerDur == "done" || lowerDur == "blocked"
                    || lowerDur == "rejected" || lowerDur.hasPrefix("exit ") {
                    rightMeta = ""
                } else {
                    rightMeta = MiloL10n.localize(dur)
                }
            } else {
                rightMeta = ""
            }
        } else {
            rightMeta = ""
        }

        return HeaderPresentation(title: title, rightMeta: rightMeta, isFatalError: isFatalError)
    }

    public static func resolveStreamingAssistantId(
        isRunning: Bool,
        activeMessageId: String?,
        messages: [ChatMessage]
    ) -> String? {
        guard isRunning else { return nil }
        if let explicit = activeMessageId?.trimmingCharacters(in: .whitespacesAndNewlines),
           !explicit.isEmpty,
           messages.contains(where: { !$0.isUser && $0.id == explicit }) {
            return explicit
        }
        if let last = messages.last, !last.isUser {
            return last.id
        }
        return nil
    }

    public static func effectiveToolKind(_ step: BotProcessStep) -> String {
        let raw = step.toolKind.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !raw.isEmpty { return raw }
        let n = step.toolName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let t = step.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let c = step.command.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if n == "todowrite" || n == "todo_write" || t.contains("执行计划") { return "plan" }
        if ["agent", "task", "invoke_subagent", "delegate_subagent", "delegate_subagents"].contains(n)
            || n.contains("subagent") || t.contains("子代理") || t.contains("委派") {
            return "subagent"
        }
        if n.hasPrefix("mcp__") || n.hasPrefix("mcp_") || t.hasPrefix("调用工具 · mcp_") || t.hasPrefix("调用工具 · mcp__") {
            return "mcp"
        }
        if ["bash", "run_command", "run_shell", "shell", "terminal", "exec", "command_execution"].contains(n)
            || t.contains("终端命令") || t.contains("执行命令") || t.contains("命令执行")
            || c.hasPrefix("run_command ") || c.hasPrefix("bash ") {
            return "shell"
        }
        if ["read", "read_file", "view_file", "list_dir", "list_files", "ls"].contains(n)
            || t.contains("读取文件") || t.contains("查看文件") || c.hasPrefix("read_file ") {
            return "read"
        }
        if ["edit", "write", "multiedit", "notebookedit", "edit_file", "write_file", "file_change"].contains(n)
            || t.contains("文件变更") || t.contains("编辑文件") || t.contains("写入文件") {
            return "edit"
        }
        if ["grep", "glob", "grep_search", "find_by_name", "search_files", "search_code"].contains(n)
            || t.contains("检索代码") || t.contains("搜索文件") {
            return "search"
        }
        if ["websearch", "webfetch", "web_search", "web_fetch", "search_web", "fetch_url"].contains(n)
            || n.contains("browser") || t.contains("检索网页") || t.contains("联网") {
            return "web"
        }
        return "tool"
    }

    public static func effectiveStepStatus(_ step: BotProcessStep, parentIsStreaming: Bool) -> String {
        let explicit = step.status.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let resolved: String
        switch explicit {
        case "running", "in_progress", "pending", "active":
            resolved = "running"
        case "blocked", "rejected", "denied":
            resolved = "blocked"
        case "failed", "error", "cancelled", "canceled":
            resolved = "failed"
        case "completed", "done", "success":
            resolved = step.isWarning ? "failed" : "completed"
        default:
            let dl = step.durationLabel.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if step.title.contains("已拦截") || step.title.contains("已阻止") {
                resolved = "blocked"
            } else if ["运行中", "执行中", "running", "in_progress", "pending"].contains(dl) {
                resolved = "running"
            } else if ["失败", "异常", "已中断", "未就绪", "failed", "error"].contains(dl) {
                resolved = "failed"
            } else if ["已拦截", "已拒绝", "blocked", "rejected"].contains(dl) {
                resolved = "blocked"
            } else if step.isWarning {
                resolved = "failed"
            } else {
                resolved = "completed"
            }
        }
        if !parentIsStreaming && resolved == "running" {
            return step.isWarning ? "failed" : "completed"
        }
        return resolved
    }

    public static func iconForToolKind(_ kind: String) -> MiloIcon {
        switch kind {
        case "shell": return .CODE
        case "read": return .FILE
        case "edit": return .EDIT
        case "search": return .SEARCH
        case "web": return .GLOBE
        case "mcp": return .PLUGIN
        case "subagent": return .FORK
        case "plan": return .PLAN
        default: return .ZAP
        }
    }

    public static func actionTitle(for step: BotProcessStep) -> String {
        let kind = effectiveToolKind(step)
        let rawTitle = step.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let isGeneric = rawTitle.isEmpty
            || rawTitle.hasPrefix("调用工具 · ")
            || rawTitle.hasPrefix("内置工具 · ")
            || rawTitle == "调用工具"
            || rawTitle == "终端命令执行"
            || rawTitle == "命令执行"
            || rawTitle == "执行命令"
        if !isGeneric {
            return MiloL10n.localize(rawTitle)
        }
        switch kind {
        case "shell": return L("终端命令", "Command")
        case "read": return L("读取文件", "Read file")
        case "edit": return L("编辑文件", "Edit file")
        case "search": return L("检索代码", "Search")
        case "web": return L("联网检索", "Web search")
        case "subagent": return L("委派子代理", "Subagent")
        case "plan": return L("执行计划", "Plan")
        case "mcp":
            let base = step.toolName.isEmpty ? rawTitle.replacingOccurrences(of: "调用工具 · ", with: "") : step.toolName
            let srv = extractMcpServerLabel(base)
            return srv.isEmpty ? L("扩展工具", "Extension") : L("调用 \(srv)", "Call \(srv)")
        default:
            let clean = step.toolName.isEmpty
                ? rawTitle.replacingOccurrences(of: "调用工具 · ", with: "").replacingOccurrences(of: "内置工具 · ", with: "")
                : step.toolName
            return clean.isEmpty ? L("调用工具", "Tool") : L("调用 \(clean)", "Call \(clean)")
        }
    }

    private static func extractMcpServerLabel(_ raw: String) -> String {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = s.lowercased()
        let srv: String
        if lower.hasPrefix("mcp__") {
            let rest = String(s.dropFirst(5))
            srv = rest.components(separatedBy: "__").first ?? ""
        } else if lower.hasPrefix("mcp_") {
            let rest = String(s.dropFirst(4))
            srv = rest.split(separator: "_", maxSplits: 1).first.map(String.init) ?? ""
        } else {
            return ""
        }
        let parts = srv.split { $0 == "-" || $0 == "_" || $0 == " " }.map { part -> String in
            let str = String(part)
            return str.count <= 2 ? str.uppercased() : str.prefix(1).uppercased() + str.dropFirst()
        }
        return parts.joined(separator: " ")
    }

    public static func targetText(for step: BotProcessStep) -> String {
        let explicit = step.target.trimmingCharacters(in: .whitespacesAndNewlines)
        if !explicit.isEmpty { return explicit }
        let kind = effectiveToolKind(step)
        let cleaned = cleanCommandPreview(step.command, maxChars: 64)
        guard !cleaned.isEmpty else { return "" }
        let tool = step.toolName.trimmingCharacters(in: .whitespacesAndNewlines)
        if kind != "shell" && !tool.isEmpty {
            if cleaned.lowercased() == tool.lowercased() { return "" }
            if cleaned.lowercased().hasPrefix(tool.lowercased() + " ") {
                return String(cleaned.dropFirst(tool.count)).trimmingCharacters(in: .whitespaces)
            }
        }
        return cleaned
    }

    public static func formatDurationMsCompact(_ ms: Int64) -> String {
        guard ms > 0 else { return "" }
        if ms < 1000 { return "\(ms)ms" }
        if ms < 60_000 { return String(format: "%.1fs", Double(ms) / 1000.0) }
        let secs = ms / 1000
        return "\(secs / 60)m \(secs % 60)s"
    }

    public static func formatStepDuration(
        _ step: BotProcessStep,
        parentIsStreaming: Bool,
        nowWallMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
    ) -> String {
        let status = effectiveStepStatus(step, parentIsStreaming: parentIsStreaming)
        if status == "running" {
            let elapsed = step.startedAtMs > 0 ? max(0, (nowWallMs - step.startedAtMs) / 1000) : 0
            return elapsed >= 15
                ? L("仍在执行 · \(elapsed)s", "Still running · \(elapsed)s")
                : "\(elapsed)s"
        }
        if step.durationMs > 0 {
            return formatDurationMsCompact(step.durationMs)
        }
        let raw = step.durationLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = raw.lowercased()
        if raw.isEmpty || raw == "已完成" || raw == "完成" || raw == "运行中" || raw == "执行中"
            || lower == "completed" || lower == "done" || lower == "running" || lower == "exit 0" {
            return ""
        }
        return MiloL10n.localize(raw)
    }

    public static func summarizeToolGroup(
        _ steps: [BotProcessStep],
        parentIsStreaming: Bool,
        maxBuckets: Int = 3
    ) -> String {
        guard !steps.isEmpty else { return L("执行过程", "Steps") }
        let running = steps.filter { effectiveStepStatus($0, parentIsStreaming: parentIsStreaming) == "running" }
        if !running.isEmpty {
            if running.count > 1 {
                return L("\(running.count) 个工具并行运行中", "\(running.count) tools running")
            }
            let act = actionTitle(for: running.last!)
            return steps.count > 1
                ? L("正在\(act) · 第 \(steps.count) 步", "\(act) · Step \(steps.count)")
                : L("正在\(act)", "\(act)…")
        }
        if steps.count == 1, let st = steps.first {
            let act = actionTitle(for: st)
            let tgt = targetText(for: st)
            let clipped = tgt.count > 30 ? String(tgt.prefix(29)) + "…" : tgt
            if !clipped.isEmpty && !act.localizedCaseInsensitiveContains(clipped) {
                return "\(act) · \(clipped)"
            }
            return act
        }
        var order: [String] = []
        var counts: [String: Int] = [:]
        for st in steps {
            let kind = effectiveToolKind(st)
            let key = (kind == "mcp") ? ("mcp:" + actionTitle(for: st)) : kind
            if counts[key] == nil { order.append(key) }
            counts[key, default: 0] += 1
        }
        let parts = order.prefix(max(1, maxBuckets)).compactMap { k -> String? in
            let c = counts[k] ?? 0
            switch k {
            case "read": return L("读取 \(c) 个文件", "Read \(c) file\(c > 1 ? "s" : "")")
            case "edit": return L("编辑 \(c) 个文件", "Edited \(c) file\(c > 1 ? "s" : "")")
            case "shell": return L("运行 \(c) 条命令", "Ran \(c) cmd\(c > 1 ? "s" : "")")
            case "search": return L("检索 \(c) 次", "\(c) search\(c > 1 ? "es" : "")")
            case "web": return L("联网 \(c) 次", "\(c) web lookup\(c > 1 ? "s" : "")")
            case "subagent": return L("委派 \(c) 个子代理", "\(c) subagent\(c > 1 ? "s" : "")")
            case "plan": return L("更新计划", "Updated plan")
            default:
                if k.hasPrefix("mcp:") {
                    let lbl = String(k.dropFirst(4))
                    return c > 1 ? L("\(lbl) (\(c) 次)", "\(lbl) (\(c))") : lbl
                }
                return L("调用工具 \(c) 次", "\(c) tool call\(c > 1 ? "s" : "")")
            }
        }
        return parts.joined(separator: " · ")
    }

    public static func isSyntheticThoughtUsageStep(_ step: BotProcessStep) -> Bool {
        let uid = step.uid?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if uid.caseInsensitiveCompare("agy_thought_usage") == .orderedSame {
            return true
        }
        let title = step.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let cmd = step.command.trimmingCharacters(in: .whitespacesAndNewlines)
        return (title == "模型内部深度思考" || title.caseInsensitiveCompare("Internal deep thinking") == .orderedSame)
            && cmd.localizedCaseInsensitiveContains("thought tokens")
    }

    public static func visibleSteps(_ steps: [BotProcessStep]) -> [BotProcessStep] {
        guard steps.contains(where: isSyntheticThoughtUsageStep) else { return steps }
        return steps.filter { !isSyntheticThoughtUsageStep($0) }
    }

    public static func resolveBottomStreamingHint(
        isStreaming: Bool,
        displayedText: String,
        thinkingRaw: String,
        steps: [BotProcessStep],
        hasInlineTools: Bool
    ) -> String? {
        guard isStreaming else { return nil }
        let cleanSteps = visibleSteps(steps)
        let hasRunning = cleanSteps.contains { effectiveStepStatus($0, parentIsStreaming: true) == "running" }
        let trimmedText = displayedText.trimmingCharacters(in: .whitespacesAndNewlines)
        if hasRunning && (hasInlineTools || trimmedText.isEmpty) { return nil }
        if trimmedText.isEmpty {
            if !cleanSteps.isEmpty {
                return thinkingRaw.isEmpty
                    ? L("正在整理结果…", "Synthesizing output…")
                    : L("正在整理结果并思考…", "Reviewing output & thinking…")
            }
            // Top editorial status row already displays "思考中" / live thinking — avoid double-stacking.
            return nil
        }
        if hasInlineTools && !cleanSteps.isEmpty && !hasRunning {
            return thinkingRaw.isEmpty
                ? L("正在整理结果…", "Synthesizing…")
                : L("正在整理结果并继续思考…", "Processing results & thinking…")
        }
        // Active prose streaming itself is the cleanest indicator — zero bouncing footer.
        return nil
    }

    public enum TimelineSegment: Equatable, Identifiable, Sendable {
        case textChunk(id: String, text: String)
        case toolGroup(groupKey: String, steps: [BotProcessStep])

        public var id: String {
            switch self {
            case .textChunk(let id, _): return id
            case .toolGroup(let key, _): return key
            }
        }
    }

    public struct TimelinePlan: Equatable, Sendable {
        public let hasInlineTools: Bool
        public let legacyTopSteps: [BotProcessStep]
        public let segments: [TimelineSegment]
    }

    private static func isWhitespaceOrNewlineScalar(_ scalar: UnicodeScalar) -> Bool {
        CharacterSet.whitespacesAndNewlines.contains(scalar)
    }

    public static func buildTimelineSegments(
        msgId: String,
        text: String,
        steps: [BotProcessStep]
    ) -> TimelinePlan {
        let filteredSteps = visibleSteps(steps)
        let inlineSteps = filteredSteps.filter { $0.afterTextOffset != nil }
        let legacySteps = filteredSteps.filter { $0.afterTextOffset == nil }
        guard !inlineSteps.isEmpty else {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let segs: [TimelineSegment] = trimmed.isEmpty ? [] : [.textChunk(id: "\(msgId)#md_0", text: text)]
            return TimelinePlan(hasInlineTools: false, legacyTopSteps: legacySteps, segments: segs)
        }

        // Single-cursor O(L) pass over the zero-copy leading-trimmed scalar slice (eliminates O(K*L) offset scans).
        let leadTrimmedSlice = text.drop(while: { $0 == " " || $0 == "\t" || $0 == "\r" || $0 == "\n" })
        let scalars = leadTrimmedSlice.unicodeScalars
        var segments: [TimelineSegment] = []
        segments.reserveCapacity(inlineSteps.count + 2)
        var cursorOffset = 0
        var cursorIdx = scalars.startIndex
        var groupIdx = 0
        var chunkIdx = 0
        var pending: [BotProcessStep] = []

        func flushGroup() {
            guard !pending.isEmpty else { return }
            segments.append(.toolGroup(groupKey: "\(msgId)#tg_\(groupIdx)", steps: pending))
            groupIdx += 1
            pending.removeAll(keepingCapacity: true)
        }

        for st in inlineSteps {
            let off = max(cursorOffset, st.afterTextOffset ?? 0)
            let delta = off - cursorOffset
            if delta > 0 && cursorIdx < scalars.endIndex {
                let nextIdx = scalars.index(cursorIdx, offsetBy: delta, limitedBy: scalars.endIndex) ?? scalars.endIndex
                let slice = scalars[cursorIdx..<nextIdx]
                if slice.contains(where: { !isWhitespaceOrNewlineScalar($0) }) {
                    let trimmedBetween = String(slice).trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmedBetween.isEmpty {
                        flushGroup()
                        segments.append(.textChunk(id: "\(msgId)#md_\(chunkIdx)", text: trimmedBetween))
                        chunkIdx += 1
                    }
                }
                cursorIdx = nextIdx
                cursorOffset = off
            } else if off > cursorOffset {
                cursorOffset = off
            }
            pending.append(st)
        }
        flushGroup()

        if cursorIdx < scalars.endIndex {
            let tailSlice = scalars[cursorIdx..<scalars.endIndex]
            if tailSlice.contains(where: { !isWhitespaceOrNewlineScalar($0) }) {
                let trimmedTail = String(tailSlice).trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmedTail.isEmpty {
                    segments.append(.textChunk(id: "\(msgId)#md_\(chunkIdx)", text: trimmedTail))
                }
            }
        }

        // Absorb leading pre-text tool calls into the single unified top trace pill so two bars never stack.
        var topSteps = legacySteps
        if case .toolGroup(_, let leadingSteps) = segments.first {
            topSteps.append(contentsOf: leadingSteps)
            segments.removeFirst()
        }

        let hasMidTextInline = segments.contains { seg in
            if case .toolGroup = seg { return true }
            return false
        }
        let finalSegments: [TimelineSegment]
        if hasMidTextInline {
            finalSegments = segments
        } else {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            finalSegments = trimmed.isEmpty ? [] : [.textChunk(id: "\(msgId)#md_0", text: text)]
        }

        return TimelinePlan(hasInlineTools: hasMidTextInline, legacyTopSteps: topSteps, segments: finalSegments)
    }
}

public struct MiloToolTimelineStepRow: View {
    @Environment(\.miloPalette) private var palette
    public let step: BotProcessStep
    public let isLast: Bool
    public let isLiveGroup: Bool
    public let parentIsStreaming: Bool
    public let isFatalError: Bool
    public let nowMs: Int64
    public let selectionEnabled: Bool

    public init(
        step: BotProcessStep,
        isLast: Bool,
        isLiveGroup: Bool,
        parentIsStreaming: Bool,
        isFatalError: Bool = false,
        nowMs: Int64,
        selectionEnabled: Bool
    ) {
        self.step = step
        self.isLast = isLast
        self.isLiveGroup = isLiveGroup
        self.parentIsStreaming = parentIsStreaming
        self.isFatalError = isFatalError
        self.nowMs = nowMs
        self.selectionEnabled = selectionEnabled
    }

    public var body: some View {
        let status = MiloProcessTraceHelper.effectiveStepStatus(step, parentIsStreaming: parentIsStreaming)
        let isRunning = status == "running"
        let isFailed = status == "failed"
        let isBlocked = status == "blocked"
        let kind = MiloProcessTraceHelper.effectiveToolKind(step)
        let mutedCompleted = isLiveGroup && !isRunning && !isFailed && !isBlocked
        let action = MiloProcessTraceHelper.actionTitle(for: step)
        let target = MiloProcessTraceHelper.targetText(for: step)
        let showInlineTarget = !target.isEmpty && kind != "shell" && !action.localizedCaseInsensitiveContains(target)
        let rawDur = MiloProcessTraceHelper.formatStepDuration(step, parentIsStreaming: parentIsStreaming, nowWallMs: nowMs)
        let durText: String = {
            if isFailed && !isFatalError && (rawDur == "失败" || rawDur.lowercased() == "failed") {
                return L("未命中", "No match")
            }
            return rawDur
        }()
        let showDetails = isRunning || !isLiveGroup || isFailed || isBlocked
        let showDanger = isFailed && (isFatalError || !step.isWarning || step.status.lowercased() == "failed" || step.status.lowercased() == "error")

        HStack(alignment: .top, spacing: 8) {
            VStack(spacing: 3) {
                if isRunning {
                    ActivityDotView(activity: .RUNNING)
                        .frame(width: 14, height: 14)
                } else if showDanger {
                    ActivityDotView(activity: .FAILED)
                        .frame(width: 14, height: 14)
                } else if isBlocked || isFailed {
                    Circle()
                        .fill(palette.warning)
                        .frame(width: 7, height: 7)
                        .frame(width: 14, height: 14)
                } else {
                    MiloIconView(.CHECK, size: 12)
                        .foregroundStyle(palette.success)
                        .frame(width: 14, height: 14)
                }
                if !isLast {
                    Rectangle()
                        .fill(palette.border)
                        .frame(width: 1)
                        .frame(minHeight: 12, maxHeight: .infinity)
                }
            }
            .padding(.top, 2)

            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 6) {
                    MiloIconView(MiloProcessTraceHelper.iconForToolKind(kind), size: 13)
                        .foregroundStyle(mutedCompleted ? palette.textMuted : palette.textSecondary)
                    Text(action)
                        .font(.system(size: MiloTypography.xs, weight: mutedCompleted ? .regular : .medium))
                        .foregroundStyle(
                            showDanger
                                ? palette.danger
                                : (isBlocked ? palette.warning : ((isFailed || mutedCompleted) ? palette.textSecondary : palette.textPrimary))
                        )
                        .lineLimit(1)
                        .layoutPriority(1)
                    if showInlineTarget {
                        Text(target)
                            .font(.system(size: MiloTypography.xs, design: .monospaced))
                            .foregroundStyle(palette.textMuted)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                    Spacer(minLength: 6)
                    if !durText.isEmpty {
                        Text(durText)
                            .font(.system(size: MiloTypography.xs, weight: isRunning ? .medium : .regular))
                            .monospacedDigit()
                            .foregroundStyle(
                                showDanger
                                    ? palette.danger
                                    : ((isFailed || isBlocked) ? palette.warning : (isRunning ? palette.textPrimary : palette.textMuted))
                            )
                    }
                }

                if showDetails {
                    if kind == "shell" {
                        let cmd = MiloProcessTraceHelper.cleanCommandPreview(step.command.isEmpty ? target : step.command, maxChars: 140)
                        if !cmd.isEmpty {
                            Text("$ \(cmd)")
                                .font(.system(size: MiloTypography.mono, design: .monospaced))
                                .foregroundStyle(palette.codeText)
                                .lineLimit(2)
                                .padding(.horizontal, 8)
                                .padding(.vertical, 5)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(palette.codeBg, in: RoundedRectangle(cornerRadius: 7, style: .circular))
                        }
                    } else if !step.argsSummary.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(Array(step.argsSummary.prefix(3).enumerated()), id: \.offset) { _, arg in
                                    HStack(spacing: 4) {
                                        Text(arg.key)
                                            .font(.system(size: MiloTypography.xs))
                                            .foregroundStyle(palette.textMuted)
                                        Text(arg.value)
                                            .font(.system(size: MiloTypography.xs, design: .monospaced))
                                            .foregroundStyle(palette.textPrimary)
                                            .lineLimit(1)
                                    }
                                    .padding(.horizontal, 7)
                                    .padding(.vertical, 3)
                                    .background(palette.bgSurface, in: RoundedRectangle(cornerRadius: 6, style: .circular))
                                    .overlay(RoundedRectangle(cornerRadius: 6, style: .circular).stroke(palette.border, lineWidth: 1))
                                }
                            }
                        }
                    }

                    if !step.outputLog.isEmpty && (!isLiveGroup || isFailed || isBlocked) {
                        if selectionEnabled {
                            Text(step.outputLog.trimmingCharacters(in: .whitespacesAndNewlines))
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(showDanger ? palette.danger : palette.textSecondary)
                                .lineLimit(3)
                                .textSelection(.enabled)
                        } else {
                            Text(step.outputLog.trimmingCharacters(in: .whitespacesAndNewlines))
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(showDanger ? palette.danger : palette.textSecondary)
                                .lineLimit(3)
                        }
                    }
                }
            }
        }
    }
}

public struct MiloInlineToolGroupCardView: View {
    @Environment(\.miloPalette) private var palette
    public let groupKey: String
    public let steps: [BotProcessStep]
    public let parentIsStreaming: Bool
    public let isExpanded: Bool
    public let selectionEnabled: Bool
    public let onToggle: () -> Void

    public init(
        groupKey: String,
        steps: [BotProcessStep],
        parentIsStreaming: Bool,
        isExpanded: Bool,
        selectionEnabled: Bool,
        onToggle: @escaping () -> Void
    ) {
        self.groupKey = groupKey
        self.steps = steps
        self.parentIsStreaming = parentIsStreaming
        self.isExpanded = isExpanded
        self.selectionEnabled = selectionEnabled
        self.onToggle = onToggle
    }

    private var isLive: Bool {
        parentIsStreaming && steps.contains {
            MiloProcessTraceHelper.effectiveStepStatus($0, parentIsStreaming: true) == "running"
        }
    }

    private var hasIssue: Bool {
        !isLive && steps.contains {
            let st = MiloProcessTraceHelper.effectiveStepStatus($0, parentIsStreaming: false)
            return st == "failed" || st == "blocked"
        }
    }

    public var body: some View {
        TimelineView(.periodic(from: .now, by: isLive ? 1.0 : 3600.0)) { context in
            let nowMs = Int64(context.date.timeIntervalSince1970 * 1000)
            let summary = MiloProcessTraceHelper.summarizeToolGroup(steps, parentIsStreaming: parentIsStreaming)
            let headerDur = headerDurationText(nowMs: nowMs)
            let cardShape = RoundedRectangle(cornerRadius: 12, style: .circular)

            VStack(alignment: .leading, spacing: 0) {
                Button(action: onToggle) {
                    HStack(spacing: 8) {
                        if isLive {
                            ActivityDotView(activity: .RUNNING)
                        } else if hasIssue {
                            ActivityDotView(activity: .FAILED)
                        } else {
                            ActivityDotView(activity: .COMPLETED_DOT)
                        }
                        Text(summary)
                            .font(.system(size: MiloTypography.xs, weight: .medium))
                            .foregroundStyle(
                                hasIssue
                                    ? palette.warning
                                    : ((isLive || isExpanded) ? palette.textPrimary : palette.textSecondary)
                            )
                            .lineLimit(1)
                            .truncationMode(.tail)
                        Spacer(minLength: 8)
                        if !headerDur.isEmpty {
                            Text(headerDur)
                                .font(.system(size: MiloTypography.xs, weight: isLive ? .medium : .regular))
                                .monospacedDigit()
                                .foregroundStyle(isLive ? palette.textPrimary : palette.textMuted)
                                .fixedSize(horizontal: true, vertical: false)
                        }
                        MiloIconView(.CHEVRON_DOWN, size: 12)
                            .foregroundStyle(palette.textMuted)
                            .rotationEffect(.degrees(isExpanded ? 180 : 0))
                    }
                    .padding(.horizontal, 12)
                    .frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.miloPlain)

                if isExpanded {
                    let hiddenEarlyCount = (isLive && steps.count > 3) ? (steps.count - 3) : 0
                    let visibleSteps = hiddenEarlyCount > 0 ? Array(steps.suffix(3)) : steps

                    Rectangle()
                        .fill(palette.border)
                        .frame(height: 1)
                        .padding(.horizontal, 12)

                    VStack(alignment: .leading, spacing: 8) {
                        if hiddenEarlyCount > 0 {
                            Text(L("已完成前 \(hiddenEarlyCount) 步", "Completed earlier \(hiddenEarlyCount) steps"))
                                .font(.system(size: MiloTypography.xs))
                                .foregroundStyle(palette.textMuted)
                                .padding(.leading, 22)
                        }

                        ForEach(Array(visibleSteps.enumerated()), id: \.offset) { idx, st in
                            MiloToolTimelineStepRow(
                                step: st,
                                isLast: idx == visibleSteps.count - 1,
                                isLiveGroup: isLive,
                                parentIsStreaming: parentIsStreaming,
                                isFatalError: hasIssue,
                                nowMs: nowMs,
                                selectionEnabled: selectionEnabled
                            )
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(isExpanded ? palette.bgElevated.opacity(0.45) : Color.clear, in: cardShape)
            .overlay(
                cardShape.stroke(
                    hasIssue
                        ? palette.warning.opacity(0.36)
                        : (isExpanded ? palette.border.opacity(0.72) : Color.clear),
                    lineWidth: 1
                )
            )
        }
    }

    private func headerDurationText(nowMs: Int64) -> String {
        if isLive {
            let earliest = steps.compactMap { $0.startedAtMs > 0 ? $0.startedAtMs : nil }.min() ?? 0
            let sec = earliest > 0 ? max(0, (nowMs - earliest) / 1000) : 0
            return sec >= 15
                ? L("仍在执行 · \(sec)s", "Still running · \(sec)s")
                : "\(sec)s"
        }
        let totalMs = steps.reduce(Int64(0)) { $0 + max(0, $1.durationMs) }
        if totalMs > 0 {
            return MiloProcessTraceHelper.formatDurationMsCompact(totalMs)
        }
        if let last = steps.last {
            return MiloProcessTraceHelper.formatStepDuration(last, parentIsStreaming: false, nowWallMs: nowMs)
        }
        return ""
    }
}

public struct MiloSurfaceCard<Content: View>: View {
    @Environment(\.miloPalette) private var palette
    public var padding: CGFloat = 16
    public var radius: CGFloat = MiloRadius.lg
    @ViewBuilder public let content: () -> Content

    public init(padding: CGFloat = 16, radius: CGFloat = MiloRadius.lg, @ViewBuilder content: @escaping () -> Content) {
        self.padding = padding
        self.radius = radius
        self.content = content
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .circular)
        content()
            .padding(padding)
            .clipShape(shape)
            .background(
                shape
                    .fill(palette.bgSurface)
                    .miloShadow(.card, isDark: palette.isDark)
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
                    in: RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular)
                )
                .contentShape(RoundedRectangle(cornerRadius: MiloRadius.sm, style: .circular))
                .animation(MiloMotion.hover, value: hovering)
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
            .foregroundStyle(isActive ? palette.onAccent : (hovering ? palette.textPrimary : palette.textSecondary))
            .padding(.horizontal, 12)
            .frame(height: 32)
            .background(
                (isActive ? palette.accent : palette.bgElevated),
                in: Capsule(style: .circular)
            )
            .overlay(
                Capsule(style: .circular)
                    .strokeBorder(isActive ? palette.accent : (hovering ? palette.borderStrong : palette.border), lineWidth: 1)
            )
            .padding(0.5)
            .contentShape(Capsule(style: .circular))
            .animation(MiloMotion.hover, value: hovering)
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
            .foregroundStyle(palette.textPrimary)
            .background(palette.bgSurface)
            .presentationBackground(palette.bgSurface)
            .preferredColorScheme(palette.isDark ? .dark : .light)
    }
}

public struct MiloPopoverChromeModifier: ViewModifier {
    @Environment(\.miloPalette) private var palette

    public func body(content: Content) -> some View {
        content
            .foregroundStyle(palette.textPrimary)
            .background(palette.bgSurface)
            .presentationBackground(palette.bgSurface)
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

/// Hairline separator using the active Milo palette border instead of system gray `Divider()`.
public struct MiloDivider: View {
    @Environment(\.miloPalette) private var palette
    public var height: CGFloat = 1

    public init(height: CGFloat = 1) {
        self.height = height
    }

    public var body: some View {
        Rectangle()
            .fill(palette.border)
            .frame(height: height)
    }
}

/// Invisible AppKit drag handle placed behind custom 50pt page topbars so dragging any empty
/// topbar area smoothly drags the window (buttons layered above still receive clicks normally).
public struct MiloWindowDragArea: NSViewRepresentable {
    public init() {}

    public func makeNSView(context: Context) -> NSView {
        MiloWindowDragNSView()
    }

    public func updateNSView(_ nsView: NSView, context: Context) {}

    private final class MiloWindowDragNSView: NSView {
        override var mouseDownCanMoveWindow: Bool { true }
        override func mouseDown(with event: NSEvent) {
            window?.performDrag(with: event)
        }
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
            // Reject redirects to private/internal targets (off MainActor so DNS never stalls UI) and oversized (>50 MiB) remote files.
            if let finalHost = http.url?.host {
                let finalBlocked = await Task.detached(priority: .utility) {
                    Self.isBlockedPublicDownloadHostResolved(finalHost)
                }.value
                if finalBlocked {
                    try? fm.removeItem(at: tmp)
                    return nil
                }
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
                return MiloImageCache.decodeDownsampledImage(from: data, maxPixelDimension: 1200)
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
            if let fetched = await client.fetchAttachmentThumb(remotePathOrName: remoteCand, maxDim: 480) {
                let img = await Task.detached(priority: .userInitiated) {
                    MiloImageCache.decodeDownsampledImage(from: fetched.imageData, maxPixelDimension: 960)
                }.value
                if let img {
                    MiloImageCache.shared.storeImage(img, forKey: thumbCacheKey)
                    let durStr = fetched.durationMs > 0 ? Self.formatDuration(Double(fetched.durationMs) / 1000.0) : nil
                    if let durStr {
                        videoDurationCache[thumbCacheKey] = durStr
                    }
                    return (img, durStr, nil)
                }
            }
        }
        guard let url = await resolveOrDownload(attachment: attachment) else {
            return (nil, nil, nil)
        }
        if Self.isVideo(attachment, resolvedURL: url) {
            let cacheKey = "video_thumb_v2::\(url.path)"
            if let hit = MiloImageCache.shared.cachedImage(forKey: cacheKey) {
                return (hit, videoDurationCache[url.path], url)
            }
            if let inFlight = videoThumbTasks[url.path] {
                let (img, dur) = await inFlight.value
                return (img, dur, url)
            }
            let task = Task.detached(priority: .userInitiated) { () -> (NSImage?, String?) in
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
                gen.requestedTimeToleranceBefore = CMTime(seconds: 0.4, preferredTimescale: 600)
                gen.requestedTimeToleranceAfter = CMTime(seconds: 0.4, preferredTimescale: 600)
                let candidates = Self.candidateVideoPosterSeconds(durationSeconds: durSec)
                var bestCG: CGImage? = nil
                var bestScore: Double = -1
                for sec in candidates {
                    let t = CMTime(seconds: max(0.0, sec), preferredTimescale: 600)
                    guard let cg = try? await gen.image(at: t).image else { continue }
                    let eval = Self.scorePosterCGImage(cg)
                    if bestCG == nil || eval.score > bestScore {
                        bestCG = cg
                        bestScore = eval.score
                    }
                    if eval.acceptable {
                        break
                    }
                }
                if bestCG == nil {
                    bestCG = try? await gen.image(at: .zero).image
                }
                let nsImg = bestCG.map { NSImage(cgImage: $0, size: .zero) }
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
                MiloImageCache.decodeDownsampledImage(from: url, maxPixelDimension: 1600)
            }.value
            if let img {
                MiloImageCache.shared.storeImage(img, forKey: cacheKey)
            }
            return (img, nil, url)
        }
        return (nil, nil, url)
    }

    public nonisolated static func candidateVideoPosterSeconds(durationSeconds: Double) -> [Double] {
        guard durationSeconds.isFinite && durationSeconds > 0 else {
            return [1.5, 3.5, 0.5, 0.0]
        }
        if durationSeconds <= 1.2 {
            return [max(0.0, durationSeconds * 0.35), 0.0]
        }
        let maxSec = max(0.0, durationSeconds - 0.15)
        let raw: [Double] = [
            min(1.5, durationSeconds * 0.12),
            min(4.0, durationSeconds * 0.22),
            min(10.0, durationSeconds * 0.38),
            durationSeconds * 0.55,
            0.5,
            0.0,
        ]
        var out: [Double] = []
        for s in raw {
            let clamped = min(max(0.0, s), maxSec)
            if !out.contains(where: { abs($0 - clamped) < 0.08 }) {
                out.append(clamped)
            }
        }
        return out
    }

    public nonisolated static func scorePosterCGImage(_ cgImage: CGImage) -> (score: Double, acceptable: Bool) {
        let sampleW = 24
        let sampleH = 24
        var rgba = [UInt8](repeating: 0, count: sampleW * sampleH * 4)
        guard let cs = CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(
                data: &rgba,
                width: sampleW,
                height: sampleH,
                bitsPerComponent: 8,
                bytesPerRow: sampleW * 4,
                space: cs,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
              ) else {
            return (0, false)
        }
        ctx.interpolationQuality = .low
        ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: sampleW, height: sampleH))
        var sum = 0.0
        var sumSq = 0.0
        let count = Double(sampleW * sampleH)
        for i in stride(from: 0, to: rgba.count, by: 4) {
            let luma = Double(rgba[i]) * 0.299 + Double(rgba[i + 1]) * 0.587 + Double(rgba[i + 2]) * 0.114
            sum += luma
            sumSq += luma * luma
        }
        let mean = sum / count
        let variance = max(0.0, sumSq / count - mean * mean)
        let std = sqrt(variance)
        let midTone = min(mean, 255.0 - mean)
        let score = std + midTone * 0.35
        let acceptable = mean >= 22.0 && mean <= 242.0 && std >= 10.0
        return (score, acceptable)
    }

    private nonisolated static func formatDuration(_ totalSeconds: Double) -> String {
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
        c.totalCostLimit = 96 * 1024 * 1024 // 96 MiB decoded pixel budget
        return c
    }()

    private init() {}

    private static func estimatedCostBytes(for image: NSImage) -> Int {
        if let rep = image.representations.first, rep.pixelsWide > 0, rep.pixelsHigh > 0 {
            return max(1024, rep.pixelsWide * rep.pixelsHigh * 4)
        }
        let w = max(1, Int((image.size.width * 2).rounded()))
        let h = max(1, Int((image.size.height * 2).rounded()))
        return max(1024, w * h * 4)
    }

    /// Downsamples large raster images at decode time using ImageIO so multi-megapixel photos do not
    /// bloat memory when rendered as thumbnails/chat cards; preserves animated GIFs and vector formats.
    public nonisolated static func decodeDownsampledImage(
        from url: URL,
        maxPixelDimension: CGFloat = 1600
    ) -> NSImage? {
        let ext = url.pathExtension.lowercased()
        if ext == "gif" || ext == "svg" || ext == "pdf" || ext == "icns" {
            return NSImage(contentsOf: url)
        }
        let sourceOpts: [CFString: Any] = [kCGImageSourceShouldCache: false]
        guard let source = CGImageSourceCreateWithURL(url as CFURL, sourceOpts as CFDictionary) else {
            return NSImage(contentsOf: url)
        }
        if CGImageSourceGetCount(source) > 1 {
            return NSImage(contentsOf: url)
        }
        let maxPx = max(64, Int(maxPixelDimension.rounded()))
        let thumbOpts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPx,
        ]
        guard let cgImg = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOpts as CFDictionary) else {
            return NSImage(contentsOf: url)
        }
        return NSImage(cgImage: cgImg, size: NSSize(width: cgImg.width, height: cgImg.height))
    }

    public nonisolated static func decodeDownsampledImage(
        from data: Data,
        maxPixelDimension: CGFloat = 1600
    ) -> NSImage? {
        let sourceOpts: [CFString: Any] = [kCGImageSourceShouldCache: false]
        guard let source = CGImageSourceCreateWithData(data as CFData, sourceOpts as CFDictionary) else {
            return NSImage(data: data)
        }
        if CGImageSourceGetCount(source) > 1 {
            return NSImage(data: data)
        }
        let maxPx = max(64, Int(maxPixelDimension.rounded()))
        let thumbOpts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPx,
        ]
        guard let cgImg = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOpts as CFDictionary) else {
            return NSImage(data: data)
        }
        return NSImage(cgImage: cgImg, size: NSSize(width: cgImg.width, height: cgImg.height))
    }

    public func cachedImage(forKey key: String) -> NSImage? {
        cache.object(forKey: key as NSString)
    }

    public func storeImage(_ image: NSImage, forKey key: String) {
        cache.setObject(image, forKey: key as NSString, cost: Self.estimatedCostBytes(for: image))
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
            if let hit = cache.object(forKey: "video_thumb_v2::\(url.path)" as NSString) {
                return hit
            }
        } else if clean.hasPrefix("/") {
            if let hit = cache.object(forKey: "video_thumb_v2::\(clean)" as NSString) {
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
                return Self.decodeDownsampledImage(from: data, maxPixelDimension: 1200)
            }.value
            if let decoded {
                let cost = Self.estimatedCostBytes(for: decoded)
                cache.setObject(decoded, forKey: clean as NSString, cost: cost)
            }
            return decoded
        }
        guard let url = MiloAttachmentResolver.shared.localFileURL(for: clean) else {
            return nil
        }
        let ext = url.pathExtension.lowercased()
        if miloVideoExtensions.contains(ext) {
            return cache.object(forKey: "video_thumb_v2::\(url.path)" as NSString)
        }
        if let hit = cache.object(forKey: url.path as NSString) {
            return hit
        }
        let path = url.path
        let decoded: NSImage? = await Task.detached(priority: .userInitiated) {
            Self.decodeDownsampledImage(from: url, maxPixelDimension: 1600)
        }.value
        if let decoded {
            let cost = Self.estimatedCostBytes(for: decoded)
            cache.setObject(decoded, forKey: clean as NSString, cost: cost)
            cache.setObject(decoded, forKey: path as NSString, cost: cost)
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
               let img = Self.decodeDownsampledImage(from: data, maxPixelDimension: 1200) {
                cache.setObject(img, forKey: clean as NSString, cost: Self.estimatedCostBytes(for: img))
                return img
            }
            return nil
        }
        guard let url = MiloAttachmentResolver.shared.localFileURL(for: clean) else {
            return nil
        }
        let ext = url.pathExtension.lowercased()
        if miloVideoExtensions.contains(ext) {
            return cache.object(forKey: "video_thumb_v2::\(url.path)" as NSString)
        }
        if let hit = cache.object(forKey: url.path as NSString) {
            return hit
        }
        guard let img = Self.decodeDownsampledImage(from: url, maxPixelDimension: 1600) else {
            return nil
        }
        let cost = Self.estimatedCostBytes(for: img)
        cache.setObject(img, forKey: clean as NSString, cost: cost)
        cache.setObject(img, forKey: url.path as NSString, cost: cost)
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
                    Group {
                        if isCompactMode {
                            Image(nsImage: fastImage)
                                .resizable()
                                .scaledToFill()
                                .frame(width: maxWidth, height: maxHeight)
                                .clipped()
                        } else {
                            Image(nsImage: fastImage)
                                .resizable()
                                .scaledToFit()
                                .frame(maxWidth: maxWidth, maxHeight: maxHeight)
                        }
                    }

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
                                    .background(Color.black.opacity(0.68), in: Capsule(style: .circular))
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
                .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .circular)
                        .strokeBorder(palette.border, lineWidth: isCompactMode ? 0.5 : 1)
                )
            } else if isCompactMode {
                ZStack {
                    RoundedRectangle(cornerRadius: cornerRadius, style: .circular)
                        .fill(palette.accent.opacity(0.14))
                    MiloIconView(
                        isVideo ? .VIDEO : (isImage ? .IMAGE : .FILE),
                        size: max(12, min(maxWidth, maxHeight) * 0.6)
                    )
                    .foregroundStyle(palette.accent)
                }
                .frame(width: maxWidth, height: maxHeight)
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .circular)
                        .strokeBorder(palette.border, lineWidth: 0.5)
                )
            } else {
                HStack(spacing: 10) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 8, style: .circular)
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
                            Text(isVideo ? L("视频", "Video") : (isImage ? L("图片", "Image") : attachment.inferredFileExtension))
                                .font(.system(size: MiloTypography.xs, weight: .semibold))
                                .foregroundStyle(palette.accent)
                            if let sizeLabel = attachment.formattedSizeLabel {
                                Text("· \(sizeLabel)")
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textMuted)
                            }
                            if isLoading {
                                Text(L("· 加载中…", "· Loading…"))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textSecondary)
                            } else if loadFailed && (isImage || isVideo) {
                                Text(L("· 加载失败", "· Failed"))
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
                        .help(L("重试加载预览", "Retry preview"))
                    }
                }
                .padding(.horizontal, 11)
                .padding(.vertical, 8)
                .frame(minWidth: 160, maxWidth: max(maxWidth, 240))
                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: cornerRadius, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .circular)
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
                NotificationCenter.default.post(name: .miloVirtualRowContentResized, object: nil)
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

public struct AttachmentLightboxRequest: Identifiable, Sendable, Equatable {
    public let id: String
    public let attachments: [ComposerAttachment]
    public let initialIndex: Int

    public init(attachments: [ComposerAttachment], initialIndex: Int = 0) {
        let safeList = attachments
        let clamped = safeList.isEmpty ? 0 : min(max(0, initialIndex), safeList.count - 1)
        self.attachments = safeList
        self.initialIndex = clamped
        self.id = "\(safeList.map(\.id).joined(separator: ","))#\(clamped)"
    }

    public init(attachment: ComposerAttachment) {
        self.init(attachments: [attachment], initialIndex: 0)
    }
}

public struct AttachmentLightboxSheet: View {
    @Environment(\.miloPalette) private var palette
    public let attachments: [ComposerAttachment]
    public let initialIndex: Int
    public let onClose: () -> Void

    @State private var currentIndex: Int
    @State private var resolvedURL: URL? = nil
    @State private var loadedImage: NSImage? = nil
    @State private var videoPlayer: AVPlayer? = nil
    @State private var pdfDocument: PDFDocument? = nil
    @State private var textPreview: String? = nil
    @State private var textTruncated: Bool = false
    @State private var wrapTextLines: Bool = true
    @State private var copiedFeedback: Bool = false
    @State private var isLoading: Bool = true
    @State private var loadError: String? = nil
    @State private var downloadProgress: Double = 0
    @State private var downloadedBytes: Int64 = 0
    @State private var expectedBytes: Int64 = 0
    @State private var reloadNonce: Int = 0
    @State private var zoomScale: CGFloat = 1.0
    @State private var panOffset: CGSize = .zero
    @GestureState private var pinchDelta: CGFloat = 1.0
    @GestureState private var dragDelta: CGSize = .zero

    public init(attachments: [ComposerAttachment], initialIndex: Int = 0, onClose: @escaping () -> Void) {
        self.attachments = attachments
        let clamped = attachments.isEmpty ? 0 : min(max(0, initialIndex), attachments.count - 1)
        self.initialIndex = clamped
        self._currentIndex = State(initialValue: clamped)
        self.onClose = onClose
    }

    public init(attachment: ComposerAttachment, onClose: @escaping () -> Void) {
        self.init(attachments: [attachment], initialIndex: 0, onClose: onClose)
    }

    private var activeAttachment: ComposerAttachment {
        guard !attachments.isEmpty else {
            return ComposerAttachment(id: "empty", kind: .FILE, name: L("附件", "Attachment"))
        }
        let clamped = min(max(0, currentIndex), attachments.count - 1)
        return attachments[clamped]
    }

    private var taskKey: String {
        let att = activeAttachment
        return "\(currentIndex)|\(att.id)|\(att.uriString ?? "")|\(att.remotePath ?? "")|\(reloadNonce)"
    }

    private func goPrevious() {
        guard currentIndex > 0 else { return }
        currentIndex -= 1
    }

    private func goNext() {
        guard currentIndex + 1 < attachments.count else { return }
        currentIndex += 1
    }

    private func resetZoomAndPan() {
        withAnimation(MiloMotion.standard) {
            zoomScale = 1.0
            panOffset = .zero
        }
    }

    private func adjustZoom(by delta: CGFloat) {
        let next = min(max(zoomScale + delta, 0.5), 5.0)
        withAnimation(MiloMotion.quick) {
            zoomScale = next
            if next <= 1.02 {
                panOffset = .zero
            }
        }
    }

    public var body: some View {
        let att = activeAttachment
        let isVideo = MiloAttachmentResolver.isVideo(att, resolvedURL: resolvedURL)
        let isImage = MiloAttachmentResolver.isImage(att, resolvedURL: resolvedURL)
        let isAudio = MiloAttachmentResolver.isAudio(att, resolvedURL: resolvedURL)
        let effectiveZoom = min(max(zoomScale * pinchDelta, 0.5), 5.0)
        let effectiveOffset = CGSize(
            width: effectiveZoom > 1.02 ? panOffset.width + dragDelta.width : 0,
            height: effectiveZoom > 1.02 ? panOffset.height + dragDelta.height : 0
        )

        VStack(spacing: 12) {
            // Top header bar
            HStack(spacing: 10) {
                MiloIconView(isVideo ? .VIDEO : (isImage ? .IMAGE : (isAudio ? .VOICE : .FILE)), size: 17)
                    .foregroundStyle(palette.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(att.name)
                        .font(.system(size: MiloTypography.lg, weight: .semibold))
                        .foregroundStyle(palette.textPrimary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    HStack(spacing: 8) {
                        Text(att.kind.localizedLabel)
                            .font(.system(size: MiloTypography.sm))
                            .foregroundStyle(palette.textSecondary)
                        if let sizeLabel = att.formattedSizeLabel
                            ?? resolvedURL.flatMap({ MiloAttachmentResolver.fileSize(for: $0) }).map({ ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) }) {
                            Text("· \(sizeLabel)")
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textMuted)
                        }
                        if let mime = att.mimeType, !mime.isEmpty {
                            Text("· \(mime)")
                                .font(.system(size: MiloTypography.xs, design: .monospaced))
                                .foregroundStyle(palette.textMuted)
                                .lineLimit(1)
                        }
                    }
                }
                Spacer(minLength: 8)
                if attachments.count > 1 {
                    HStack(spacing: 4) {
                        Button(action: goPrevious) {
                            MiloIconView(.BACK, size: 14)
                                .foregroundStyle(currentIndex > 0 ? palette.textPrimary : palette.textMuted)
                                .frame(width: 28, height: 28)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                        .disabled(currentIndex <= 0)
                        .help(L("上一项 (←)", "Previous (←)"))

                        Text("\(currentIndex + 1) / \(attachments.count)")
                            .font(.system(size: MiloTypography.xs, weight: .semibold, design: .monospaced))
                            .foregroundStyle(palette.textSecondary)
                            .padding(.horizontal, 8)

                        Button(action: goNext) {
                            MiloIconView(.CHEVRON_RIGHT, size: 14)
                                .foregroundStyle(currentIndex + 1 < attachments.count ? palette.textPrimary : palette.textMuted)
                                .frame(width: 28, height: 28)
                                .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 8, style: .circular))
                        }
                        .buttonStyle(.miloPlain)
                        .disabled(currentIndex + 1 >= attachments.count)
                        .help(L("下一项 (→)", "Next (→)"))
                    }
                }
                MiloPillButton(title: L("关闭", "Close"), icon: .CLOSE, action: onClose)
            }

            // Secondary toolbar: Zoom / Text tools / File actions
            HStack(spacing: 8) {
                if loadedImage != nil && !isVideo {
                    HStack(spacing: 6) {
                        MiloPillButton(title: "-", icon: nil) { adjustZoom(by: -0.5) }
                        Text("\(Int((effectiveZoom * 100).rounded()))%")
                            .font(.system(size: MiloTypography.xs, weight: .semibold, design: .monospaced))
                            .foregroundStyle(palette.textSecondary)
                            .frame(minWidth: 46)
                        MiloPillButton(title: "+", icon: nil) { adjustZoom(by: 0.5) }
                        if abs(zoomScale - 1.0) > 0.04 {
                            MiloPillButton(title: L("适应窗口", "Fit"), icon: .SEARCH) { resetZoomAndPan() }
                        }
                    }
                } else if let textPreview {
                    MiloPillButton(
                        title: copiedFeedback ? L("已复制", "Copied") : L("复制内容", "Copy"),
                        icon: copiedFeedback ? .CHECK : .COPY
                    ) {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(textPreview, forType: .string)
                        copiedFeedback = true
                        Task { @MainActor in
                            try? await Task.sleep(for: .seconds(1.6))
                            copiedFeedback = false
                        }
                    }
                    MiloPillButton(
                        title: wrapTextLines ? L("自动换行：开", "Wrap: On") : L("自动换行：关", "Wrap: Off"),
                        icon: .CODE
                    ) {
                        wrapTextLines.toggle()
                    }
                }
                Spacer(minLength: 4)
                if let resolvedURL {
                    MiloPillButton(title: L("另存为…", "Save As…"), icon: .FOLDER_OUTPUT) {
                        MiloAttachmentResolver.saveAttachmentAs(url: resolvedURL, suggestedName: att.name)
                    }
                    MiloPillButton(title: L("在 Finder 中显示", "Show in Finder"), icon: .FOLDER) {
                        NSWorkspace.shared.activateFileViewerSelecting([resolvedURL])
                    }
                    MiloPillButton(title: L("默认应用打开", "Open Externally"), icon: .SHARE_UP) {
                        MiloAttachmentResolver.openAttachmentSafely(resolvedURL)
                    }
                }
            }

            Divider().overlay(palette.border)

            // Main content stage
            Group {
                if let player = videoPlayer, (isVideo || isAudio) {
                    VStack(spacing: 8) {
                        if isAudio {
                            HStack(spacing: 12) {
                                MiloIconView(.VOICE, size: 22)
                                    .foregroundStyle(palette.accent)
                                Text(att.name)
                                    .font(.system(size: MiloTypography.base, weight: .semibold))
                                    .foregroundStyle(palette.textPrimary)
                                    .lineLimit(1)
                                    .truncationMode(.middle)
                                Spacer()
                            }
                            .padding(.horizontal, 14)
                            .padding(.top, 10)
                        }
                        VideoPlayer(player: player)
                            .frame(maxWidth: 880, minHeight: isAudio ? 92 : 420, maxHeight: isAudio ? 136 : 540)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                    }
                    .background(Color.black.opacity(isAudio ? 0.08 : 0.92), in: RoundedRectangle(cornerRadius: 12, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .stroke(palette.border, lineWidth: 1)
                    )
                } else if let loadedImage, !isVideo {
                    GeometryReader { geo in
                        ZStack {
                            RoundedRectangle(cornerRadius: 12, style: .circular)
                                .fill(palette.bgElevated)
                            Image(nsImage: loadedImage)
                                .resizable()
                                .aspectRatio(contentMode: .fit)
                                .frame(width: geo.size.width - 16, height: geo.size.height - 16)
                                .scaleEffect(effectiveZoom)
                                .offset(effectiveOffset)
                                .gesture(
                                    MagnificationGesture()
                                        .updating($pinchDelta) { value, state, _ in
                                            state = value
                                        }
                                        .onEnded { value in
                                            let next = min(max(zoomScale * value, 0.5), 5.0)
                                            zoomScale = next
                                            if next <= 1.02 {
                                                panOffset = .zero
                                            }
                                        }
                                )
                                .simultaneousGesture(
                                    DragGesture()
                                        .updating($dragDelta) { value, state, _ in
                                            if zoomScale > 1.02 {
                                                state = value.translation
                                            }
                                        }
                                        .onEnded { value in
                                            if zoomScale > 1.02 {
                                                panOffset = CGSize(
                                                    width: panOffset.width + value.translation.width,
                                                    height: panOffset.height + value.translation.height
                                                )
                                            }
                                        }
                                )
                                .onTapGesture(count: 2) {
                                    withAnimation(MiloMotion.standard) {
                                        if zoomScale > 1.15 {
                                            zoomScale = 1.0
                                            panOffset = .zero
                                        } else {
                                            zoomScale = 2.2
                                        }
                                    }
                                }
                        }
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .circular)
                                .stroke(palette.border, lineWidth: 1)
                        )
                    }
                    .frame(maxWidth: 880, minHeight: 380, maxHeight: 540)
                } else if let pdfDocument {
                    MiloPDFPreviewView(document: pdfDocument)
                        .frame(maxWidth: 880, minHeight: 440, maxHeight: 540)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .circular))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .circular)
                                .stroke(palette.border, lineWidth: 1)
                        )
                } else if let textPreview {
                    VStack(spacing: 0) {
                        if textTruncated {
                            HStack(spacing: 8) {
                                MiloIconView(.FILE, size: 14)
                                    .foregroundStyle(palette.textSecondary)
                                Text(L("文件较大，当前仅预览前 256 KB，可另存为或用默认应用查看完整内容", "Large file; previewing first 256 KB. Save As or Open Externally to view all."))
                                    .font(.system(size: MiloTypography.xs))
                                    .foregroundStyle(palette.textSecondary)
                                Spacer()
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .background(palette.bgSurface)
                            Divider().overlay(palette.border)
                        }
                        ScrollView(wrapTextLines ? [.vertical] : [.vertical, .horizontal]) {
                            Text(textPreview)
                                .font(.system(size: MiloTypography.mono, design: .monospaced))
                                .foregroundStyle(palette.textPrimary)
                                .textSelection(.enabled)
                                .fixedSize(horizontal: !wrapTextLines, vertical: true)
                                .frame(maxWidth: wrapTextLines ? .infinity : nil, alignment: .leading)
                                .padding(14)
                        }
                    }
                    .frame(maxWidth: 880, minHeight: 380, maxHeight: 540)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .circular)
                            .stroke(palette.border, lineWidth: 1)
                    )
                } else {
                    VStack(spacing: 12) {
                        MiloIconView(isVideo ? .VIDEO : (isImage ? .IMAGE : (isAudio ? .VOICE : .FILE)), size: 38)
                            .foregroundStyle(loadError != nil ? palette.danger : palette.accent)
                        Text(att.name)
                            .font(.system(size: MiloTypography.base, weight: .semibold))
                            .foregroundStyle(palette.textPrimary)
                        let pathText = resolvedURL?.path ?? att.uriString ?? att.remotePath ?? ""
                        if isLoading {
                            VStack(spacing: 8) {
                                if expectedBytes > 0 {
                                    let pct = Int((min(max(downloadProgress, 0), 1) * 100).rounded())
                                    let sentStr = ByteCountFormatter.string(fromByteCount: downloadedBytes, countStyle: .file)
                                    let totStr = ByteCountFormatter.string(fromByteCount: expectedBytes, countStyle: .file)
                                    Text(L("正在下载 \(pct)% · \(sentStr) / \(totStr)", "Downloading \(pct)% · \(sentStr) / \(totStr)"))
                                        .font(.system(size: MiloTypography.sm))
                                        .foregroundStyle(palette.textSecondary)
                                    ProgressView(value: min(max(downloadProgress, 0), 1))
                                        .frame(width: 240)
                                } else {
                                    Text(L("正在从宿主机获取或解析文件…", "Fetching or parsing file from host…"))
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
                            MiloPillButton(title: L("重试下载", "Retry Download"), icon: .REFRESH) {
                                reloadNonce += 1
                            }
                        } else {
                            Text(pathText.isEmpty ? L("本地附件（\(att.kind.localizedLabel)）", "Local Attachment (\(att.kind.localizedLabel))") : pathText)
                                .font(.system(size: MiloTypography.sm))
                                .foregroundStyle(palette.textMuted)
                                .textSelection(.enabled)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 24)
                            if let resolvedURL {
                                HStack(spacing: 10) {
                                    MiloPillButton(title: L("另存为…", "Save As…"), icon: .FOLDER_OUTPUT) {
                                        MiloAttachmentResolver.saveAttachmentAs(url: resolvedURL, suggestedName: att.name)
                                    }
                                    MiloPillButton(title: L("用默认应用打开", "Open Externally"), icon: .SHARE_UP) {
                                        MiloAttachmentResolver.openAttachmentSafely(resolvedURL)
                                    }
                                    MiloPillButton(title: L("在 Finder 中显示", "Show in Finder"), icon: .FOLDER) {
                                        NSWorkspace.shared.activateFileViewerSelecting([resolvedURL])
                                    }
                                }
                                .padding(.top, 4)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 280)
                    .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: 12, style: .circular))
                }
            }

            // Compact gallery filmstrip when browsing multiple attachments
            if attachments.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(Array(attachments.enumerated()), id: \.element.id) { idx, item in
                            Button {
                                currentIndex = idx
                            } label: {
                                CachedAttachmentImageView(
                                    attachment: item,
                                    maxWidth: 44,
                                    maxHeight: 44,
                                    cornerRadius: 8,
                                    compactThumbnail: true
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: 8, style: .circular)
                                        .strokeBorder(idx == currentIndex ? palette.accent : Color.clear, lineWidth: 2)
                                )
                            }
                            .buttonStyle(.miloPlain)
                            .help(item.name)
                        }
                    }
                    .padding(.vertical, 2)
                }
                .frame(maxWidth: 880)
            }
        }
        .padding(20)
        .frame(width: 920)
        .miloSheetChrome()
        .onKeyPress(.escape) {
            onClose()
            return .handled
        }
        .onKeyPress(.leftArrow) {
            if attachments.count > 1 {
                goPrevious()
                return .handled
            }
            return .ignored
        }
        .onKeyPress(.rightArrow) {
            if attachments.count > 1 {
                goNext()
                return .handled
            }
            return .ignored
        }
        .onKeyPress(.space) {
            if let player = videoPlayer {
                if player.timeControlStatus == .playing {
                    player.pause()
                } else {
                    player.play()
                }
                return .handled
            }
            return .ignored
        }
        .task(id: taskKey) {
            let cur = activeAttachment
            videoPlayer?.pause()
            videoPlayer = nil
            resolvedURL = nil
            loadedImage = nil
            pdfDocument = nil
            textPreview = nil
            textTruncated = false
            copiedFeedback = false
            loadError = nil
            downloadProgress = 0
            downloadedBytes = 0
            expectedBytes = cur.sizeBytes ?? 0
            zoomScale = 1.0
            panOffset = .zero
            isLoading = true
            let curIsVideo = MiloAttachmentResolver.isVideo(cur)
            if let raw = cur.uriString, raw.hasPrefix("data:image/") {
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
            let fastImg = MiloImageCache.shared.memoryCachedImage(for: cur.uriString ?? "")
                ?? MiloImageCache.shared.memoryCachedImage(for: cur.remotePath ?? "")
            if fastImg != nil && !curIsVideo {
                loadedImage = fastImg
            }
            let url = await MiloAttachmentResolver.shared.resolveOrDownload(attachment: cur) { sent, total in
                Task { @MainActor in
                    downloadedBytes = sent
                    let effTotal = total > 0 ? total : (cur.sizeBytes ?? 0)
                    expectedBytes = effTotal
                    if effTotal > 0 {
                        downloadProgress = min(1.0, Double(sent) / Double(effTotal))
                    }
                }
            }
            if Task.isCancelled { return }
            resolvedURL = url
            if let url {
                if MiloAttachmentResolver.isVideo(cur, resolvedURL: url) || MiloAttachmentResolver.isAudio(cur, resolvedURL: url) {
                    let avPlayer = AVPlayer(url: url)
                    videoPlayer = avPlayer
                    avPlayer.play()
                } else if MiloAttachmentResolver.isImage(cur, resolvedURL: url) {
                    let img = await Task.detached(priority: .userInitiated) { NSImage(contentsOf: url) }.value
                    if let img {
                        loadedImage = img
                    }
                } else if url.pathExtension.lowercased() == "pdf" {
                    let pdfData = await Task.detached(priority: .userInitiated) { try? Data(contentsOf: url) }.value
                    pdfDocument = pdfData.flatMap { PDFDocument(data: $0) }
                } else if miloTextExtensions.contains(url.pathExtension.lowercased())
                    || (cur.mimeType?.hasPrefix("text/") == true)
                    || (cur.mimeType?.contains("json") == true) {
                    let fileSize = MiloAttachmentResolver.fileSize(for: url) ?? 0
                    textTruncated = fileSize > 256 * 1024
                    let txt: String? = await Task.detached(priority: .userInitiated) {
                        guard let fh = try? FileHandle(forReadingFrom: url) else { return nil }
                        defer { try? fh.close() }
                        guard let data = try? fh.read(upToCount: 256 * 1024) else { return nil }
                        return String(data: data, encoding: .utf8)
                    }.value
                    textPreview = txt
                }
            } else if loadedImage == nil {
                loadError = L("文件下载失败，请检查与宿主机的连接后重试", "Failed to download file. Check host connection and retry.")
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
                    .help(L("重试上传", "Retry upload"))
                }

                if canRemove {
                    Button(action: onRemove) {
                        MiloIconView(.CLOSE, size: 13)
                            .foregroundStyle(palette.textMuted)
                            .frame(width: 20, height: 20)
                    }
                    .buttonStyle(.miloPlain)
                    .help(isUploading ? L("取消上传并移除", "Cancel upload & remove") : L("移除附件", "Remove attachment"))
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
        .background(isFailed ? palette.danger.opacity(0.08) : palette.bgElevated, in: RoundedRectangle(cornerRadius: 15, style: .circular))
        .clipShape(RoundedRectangle(cornerRadius: 15, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: 15, style: .circular)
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
            store?.showToast(L("未找到对应的子代理会话", "Referenced subagent thread not found"))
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
                store?.showToast(L("本地文件不存在：\(fileURL.lastPathComponent)", "Local file not found: \(fileURL.lastPathComponent)"))
            }
            return .handled
        default:
            store?.showToast(L("已拦截不安全的链接协议：\(scheme.isEmpty ? "unknown" : scheme)", "Blocked unsafe link scheme: \(scheme.isEmpty ? "unknown" : scheme)"))
            return .discarded
        }
    }
}
