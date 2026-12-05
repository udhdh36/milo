import Foundation
import SwiftUI

/// Pure formatter for subscription plan tiers, quota window labels, and compact reset countdowns.
/// Keeps UI consistent across new concise daemon payloads and legacy cached strings.
public enum MiloQuotaFormatter {
    private static let brandPrefixes: [String] = [
        "google one ai ",
        "google ai ",
        "google ",
        "antigravity ",
        "chatgpt ",
        "openai ",
        "claude ",
        "anthropic ",
        "opencode ",
        "deepseek ",
        "codex ",
        "gemini ",
        "ollama ",
    ]

    private static let regexSecReset = try! NSRegularExpression(pattern: #"^(\d+)\s*秒后重置$"#)
    private static let regexMinReset = try! NSRegularExpression(pattern: #"^(\d+)\s*分钟后重置$"#)
    private static let regexHourReset = try! NSRegularExpression(pattern: #"^(\d+)\s*小时后重置$"#)
    private static let regexHourMinReset = try! NSRegularExpression(pattern: #"^(\d+)\s*小时\s*(\d+)\s*分(?:钟)?后重置$"#)
    private static let regexDayReset = try! NSRegularExpression(pattern: #"^(\d+)\s*天后重置$"#)
    private static let regexDayHourReset = try! NSRegularExpression(pattern: #"^(\d+)\s*天\s*(\d+)\s*小时后重置$"#)

    public static func compactPlanTier(provider: String, rawPlan: String) -> String {
        var s = rawPlan.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return "" }
        if let sep = s.range(of: " · ") {
            let left = String(s[..<sep.lowerBound]).trimmingCharacters(in: .whitespaces)
            if !left.isEmpty { s = left }
        }
        switch s.lowercased() {
        case "api key 按需", "api key on-demand":
            return "API"
        case "cli 已登录", "cli signed in", "codex cli", "gemini cli":
            return "CLI"
        case "本地 ollama", "local ollama", "本地", "local":
            return L("本地", "Local")
        case "byom 自定义", "custom byom":
            return "BYOM"
        case "opencode 免费", "opencode free", "免费", "free":
            return L("免费", "Free")
        default:
            break
        }
        let provTrim = provider.trimmingCharacters(in: .whitespacesAndNewlines)
        var prefixes: [String] = []
        if !provTrim.isEmpty {
            prefixes.append(provTrim.lowercased() + " ")
        }
        prefixes.append(contentsOf: brandPrefixes)

        while true {
            let lower = s.lowercased()
            var stripped = false
            for pref in prefixes {
                if lower.hasPrefix(pref), s.count > pref.count {
                    s = String(s.dropFirst(pref.count)).trimmingCharacters(in: .whitespaces)
                    stripped = true
                    break
                }
            }
            if !stripped { break }
        }
        if !provTrim.isEmpty, s.caseInsensitiveCompare(provTrim) == .orderedSame {
            return ""
        }
        if s.lowercased() == "free" || s == "免费" {
            return L("免费", "Free")
        }
        return MiloL10n.localize(s)
    }

    public static func compactWindowLabel(windowId: String, rawLabel: String) -> String {
        switch windowId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "5h":
            return L("5 小时", "5h")
        case "weekly":
            return L("每周", "Weekly")
        case "opus_weekly":
            return L("Opus 周", "Opus Weekly")
        case "sonnet_weekly":
            return L("Sonnet 周", "Sonnet Weekly")
        case "gemini_5h":
            return "Gemini 5h"
        case "gemini_weekly":
            return L("Gemini 周", "Gemini Weekly")
        case "3p_weekly":
            return L("Claude/GPT 周", "Claude/GPT Weekly")
        case "3p_5h":
            return "Claude/GPT 5h"
        default:
            let trimmed = rawLabel.trimmingCharacters(in: .whitespacesAndNewlines)
            switch trimmed {
            case "5 小时余量", "5小时余量", "5 小时", "5h Remaining":
                return L("5 小时", "5h")
            case "周余量", "每周", "Weekly Remaining":
                return L("每周", "Weekly")
            case "Gemini 5 小时", "Gemini 5小时", "Gemini 5h":
                return "Gemini 5h"
            case "Gemini 周余量", "Gemini 周", "Gemini Weekly":
                return L("Gemini 周", "Gemini Weekly")
            case "Claude/GPT 周余量", "Claude/GPT 周", "Claude/GPT Weekly":
                return L("Claude/GPT 周", "Claude/GPT Weekly")
            case "Opus 周余量", "Opus 周", "Opus Weekly":
                return L("Opus 周", "Opus Weekly")
            case "Sonnet 周余量", "Sonnet 周", "Sonnet Weekly":
                return L("Sonnet 周", "Sonnet Weekly")
            default:
                var stripped = trimmed
                if stripped.hasSuffix("余量") {
                    stripped = String(stripped.dropLast(2)).trimmingCharacters(in: .whitespaces)
                } else if stripped.hasSuffix(" Remaining") {
                    stripped = String(stripped.dropLast(10)).trimmingCharacters(in: .whitespaces)
                }
                return MiloL10n.localize(stripped.isEmpty ? trimmed : stripped)
            }
        }
    }

    public static func compactResetCountdown(_ rawReset: String) -> String {
        let trimmed = rawReset.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        switch trimmed.lowercased() {
        case "即将重置", "resetting soon", "待刷新", "pending refresh":
            return ""
        default:
            break
        }
        if trimmed.lowercased().hasPrefix("resets in ") {
            return String(trimmed.dropFirst(10)).trimmingCharacters(in: .whitespaces)
        }
        let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
        if let m = regexSecReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])s"
        }
        if let m = regexMinReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])m"
        }
        if let m = regexHourReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])h"
        }
        if let m = regexHourMinReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed),
           let r2 = Range(m.range(at: 2), in: trimmed) {
            return "\(trimmed[r1])h \(trimmed[r2])m"
        }
        if let m = regexDayReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed) {
            return "\(trimmed[r1])d"
        }
        if let m = regexDayHourReset.firstMatch(in: trimmed, range: range),
           let r1 = Range(m.range(at: 1), in: trimmed),
           let r2 = Range(m.range(at: 2), in: trimmed) {
            return "\(trimmed[r1])d \(trimmed[r2])h"
        }
        return MiloL10n.localize(trimmed)
    }

    public static func compactTokens(_ tokens: Int64) -> String {
        let t = max(0, tokens)
        if t >= 1_000_000_000 {
            return String(format: "%.2fB", Double(t) / 1_000_000_000.0)
        }
        if t >= 1_000_000 {
            return String(format: "%.2fM", Double(t) / 1_000_000.0)
        }
        if t >= 1_000 {
            return String(format: "%.1fK", Double(t) / 1_000.0)
        }
        return "\(t)"
    }

    public static func compactCostUSD(_ cost: Double) -> String {
        if cost <= 0 { return "$0.00" }
        if cost < 0.01 { return String(format: "$%.3f", cost) }
        return String(format: "$%.2f", cost)
    }
}

/// Embedded-text quota pill bar matching Milo's minimal floating-label style:
/// rounded proportional fill bar containing left label, optional compact reset countdown,
/// and right-aligned tabular percentage inside the bar for clean full-width alignment.
public struct MiloQuotaWindowBar: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let label: String
    public let resetLabel: String
    public let remainingPercent: Int
    public var isEnabled: Bool = true
    public var height: CGFloat = 38

    public init(
        label: String,
        resetLabel: String = "",
        remainingPercent: Int,
        isEnabled: Bool = true,
        height: CGFloat = 38
    ) {
        self.label = label
        self.resetLabel = resetLabel
        self.remainingPercent = remainingPercent
        self.isEnabled = isEnabled
        self.height = height
    }

    private var clampedPct: Int {
        max(0, min(100, remainingPercent))
    }

    private var fillFraction: Double {
        isEnabled ? Double(clampedPct) / 100.0 : 0.0
    }

    private var trackColor: Color {
        palette.isDark ? Color.white.opacity(0.055) : Color.black.opacity(0.045)
    }

    private var fillColor: Color {
        if !isEnabled {
            return palette.textMuted.opacity(palette.isDark ? 0.12 : 0.09)
        }
        if clampedPct <= 20 {
            return palette.danger.opacity(palette.isDark ? 0.24 : 0.16)
        }
        if clampedPct <= 45 {
            return palette.warning.opacity(palette.isDark ? 0.24 : 0.17)
        }
        return palette.isDark ? Color.white.opacity(0.105) : Color.black.opacity(0.085)
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: MiloRadius.md, style: .circular)
        HStack(spacing: 8) {
            Text(label)
                .font(.system(size: MiloTypography.sm, weight: .medium))
                .foregroundStyle(isEnabled ? palette.textPrimary : palette.textMuted)
                .lineLimit(1)
                .truncationMode(.tail)

            Spacer(minLength: 6)

            if !resetLabel.isEmpty {
                Text(resetLabel)
                    .font(.system(size: MiloTypography.xs, weight: .regular).monospacedDigit())
                    .foregroundStyle(isEnabled ? palette.textSecondary.opacity(0.85) : palette.textMuted.opacity(0.7))
                    .lineLimit(1)
            }

            Text("\(clampedPct)%")
                .font(.system(size: MiloTypography.sm, weight: .semibold).monospacedDigit())
                .foregroundStyle(
                    !isEnabled
                        ? palette.textMuted
                        : (clampedPct <= 20 ? palette.danger : palette.textPrimary)
                )
                .frame(minWidth: 42, alignment: .trailing)
        }
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity)
        .frame(height: height)
        .background {
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    trackColor
                    if fillFraction > 0 {
                        let fillW = min(geo.size.width, max(10, geo.size.width * fillFraction))
                        RoundedRectangle(cornerRadius: fillFraction >= 0.995 ? MiloRadius.md : MiloRadius.sm, style: .circular)
                            .fill(fillColor)
                            .frame(width: fillW, height: geo.size.height)
                            .animation(reduceMotion ? nil : MiloMotion.standard, value: clampedPct)
                    }
                }
            }
        }
        .clipShape(shape)
    }
}
