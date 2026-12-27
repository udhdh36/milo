import os
import SwiftUI

private struct MiloPaletteCacheKey: Hashable, Sendable {
    let isDark: Bool
    let preset: ThemeColorPreset
    let customHex: String
}

private let miloPaletteResolveCache = OSAllocatedUnfairLock<[MiloPaletteCacheKey: MiloPalette]>(initialState: [:])

public struct MiloPalette: Sendable, Equatable {
    public let isDark: Bool
    public let bgPrimary: Color
    public let bgChat: Color
    public let bgChatHex: String
    public let bgRail: Color
    public let bgSidebar: Color
    public let bgSurface: Color
    public let bgElevated: Color
    public let bgHover: Color
    public let bgActive: Color
    public let composerBg: Color
    public let textPrimary: Color
    public let textSecondary: Color
    public let textMuted: Color
    public let border: Color
    public let borderStrong: Color
    public let accent: Color
    public let accentSoft: Color
    public let onAccent: Color
    public let heroAccent: Color
    public let accentHex: String
    public let userBubbleHex: String
    public let success: Color
    public let successSoft: Color
    public let successHex: String
    public let caution: Color
    public let cautionHex: String
    public let danger: Color
    public let dangerSoft: Color
    public let dangerHex: String
    public let onDanger: Color
    public let warning: Color
    public let warningSoft: Color
    public let diffAdded: Color
    public let diffRemoved: Color
    public let diffHunk: Color
    public let userBubble: Color
    public let userBubbleText: Color
    public let botBubbleIn: Color
    public let wechatBubbleOut: Color
    public let wechatBubbleOutText: Color
    public let codeBg: Color
    public let codeText: Color
    public let heroBg: Color
    public let segmentedTrack: Color
    public let segmentedActive: Color

    public static func forScheme(_ scheme: ColorScheme) -> MiloPalette {
        forDark(scheme == .dark)
    }

    public static func forDark(_ dark: Bool) -> MiloPalette {
        resolve(isDark: dark, preset: .OBSIDIAN, customHex: "#2563EB")
    }

    public static func resolveAccentHex(preset: ThemeColorPreset, customHex: String, isDark: Bool) -> String {
        switch preset {
        case .OBSIDIAN: return isDark ? "#ECECEC" : "#0D0D0D"
        case .OCEAN_BLUE: return isDark ? "#5B9BFF" : "#1A56DB"
        case .EMERALD: return isDark ? "#19C396" : "#0F8A68"
        case .TWILIGHT_PURPLE: return isDark ? "#8B7CFF" : "#5B46E5"
        case .WARM_AMBER: return isDark ? "#F59E0B" : "#B45309"
        case .CRIMSON_ROSE: return isDark ? "#FB4D70" : "#BE123C"
        case .MIST_SLATE: return isDark ? "#A3A3A3" : "#5D5D5D"
        case .CUSTOM: return MiloColorMath.ensureReadableAccentHex(rawHex: customHex, isDark: isDark)
        }
    }

    public static func resolve(
        isDark: Bool,
        preset: ThemeColorPreset = .OBSIDIAN,
        customHex: String = "#2563EB"
    ) -> MiloPalette {
        let key = MiloPaletteCacheKey(isDark: isDark, preset: preset, customHex: customHex)
        if let cached = miloPaletteResolveCache.withLock({ $0[key] }) {
            return cached
        }
        let resolved = computeResolvedPalette(isDark: isDark, preset: preset, customHex: customHex)
        miloPaletteResolveCache.withLock { cache in
            if cache.count >= 64 {
                cache.removeAll(keepingCapacity: true)
            }
            cache[key] = resolved
        }
        return resolved
    }

    private static func computeResolvedPalette(
        isDark: Bool,
        preset: ThemeColorPreset,
        customHex: String
    ) -> MiloPalette {
        let bubbleHex = preset.swatchHex(isDark: isDark, customHex: customHex)
        let bubbleInkHex = MiloColorMath.contrastingInkHex(fillHex: bubbleHex)
        let resolvedAccentHex = resolveAccentHex(preset: preset, customHex: customHex, isDark: isDark)
        let resolvedOnAccentHex = MiloColorMath.contrastingInkHex(fillHex: resolvedAccentHex)
        let resolvedHeroAccentHex = resolveAccentHex(preset: preset, customHex: customHex, isDark: true)

        let accentColor = Color(hex: resolvedAccentHex)
        let bubbleColor = Color(hex: bubbleHex)
        let bubbleTextColor = Color(hex: bubbleInkHex)

        if isDark {
            let successColor = Color(hex: "#19C396")
            let dangerColor = Color(hex: "#FF5147")
            let cautionColor = Color(hex: "#FB923C")
            let warningColor = Color(hex: "#F59E0B")
            let heroAccentColor = Color(hex: resolvedHeroAccentHex)
            return MiloPalette(
                isDark: true,
                bgPrimary: Color(hex: "#181818"),
                bgChat: Color(hex: "#212121"),
                bgChatHex: "#212121",
                bgRail: Color(hex: "#171717"),
                bgSidebar: Color(hex: "#171717"),
                bgSurface: Color(hex: "#282828"),
                bgElevated: Color(hex: "#2F2F2F"),
                bgHover: Color.white.opacity(0.06),
                bgActive: Color.white.opacity(0.10),
                composerBg: Color(hex: "#303030"),
                textPrimary: Color(hex: "#ECECEC"),
                textSecondary: Color(hex: "#B4B4B4"),
                textMuted: Color(hex: "#8E8E8E"),
                border: Color.white.opacity(0.08),
                borderStrong: Color.white.opacity(0.14),
                accent: accentColor,
                accentSoft: accentColor.opacity(0.16),
                onAccent: Color(hex: resolvedOnAccentHex),
                heroAccent: heroAccentColor,
                accentHex: resolvedAccentHex,
                userBubbleHex: bubbleHex,
                success: successColor,
                successSoft: successColor.opacity(0.16),
                successHex: "#19C396",
                caution: cautionColor,
                cautionHex: "#FB923C",
                danger: dangerColor,
                dangerSoft: dangerColor.opacity(0.16),
                dangerHex: "#FF5147",
                onDanger: Color(hex: "#FFFFFF"),
                warning: warningColor,
                warningSoft: warningColor.opacity(0.16),
                diffAdded: successColor,
                diffRemoved: dangerColor,
                diffHunk: heroAccentColor.opacity(0.82),
                userBubble: bubbleColor,
                userBubbleText: bubbleTextColor,
                botBubbleIn: Color(hex: "#2A2A2A"),
                wechatBubbleOut: bubbleColor,
                wechatBubbleOutText: bubbleTextColor,
                codeBg: Color(hex: "#171717"),
                codeText: Color(hex: "#ECECEC"),
                heroBg: Color(hex: "#171717"),
                segmentedTrack: Color(hex: "#282828"),
                segmentedActive: Color(hex: "#3A3A3A")
            )
        }
        let successColor = Color(hex: "#0F8A68")
        let dangerColor = Color(hex: "#E53935")
        let cautionColor = Color(hex: "#EA580C")
        let warningColor = Color(hex: "#D97706")
        let heroAccentColor = Color(hex: resolvedHeroAccentHex)
        return MiloPalette(
            isDark: false,
            bgPrimary: Color(hex: "#F4F4F4"),
            bgChat: Color(hex: "#F9F9F9"),
            bgChatHex: "#F9F9F9",
            bgRail: Color(hex: "#F3F3F3"),
            bgSidebar: Color(hex: "#F3F3F3"),
            bgSurface: Color(hex: "#FFFFFF"),
            bgElevated: Color(hex: "#EFEFEF"),
            bgHover: Color(hex: "#0D0D0D").opacity(0.045),
            bgActive: Color(hex: "#0D0D0D").opacity(0.075),
            composerBg: Color(hex: "#FFFFFF"),
            textPrimary: Color(hex: "#0D0D0D"),
            textSecondary: Color(hex: "#5D5D5D"),
            textMuted: Color(hex: "#868686"),
            border: Color.black.opacity(0.06),
            borderStrong: Color.black.opacity(0.11),
            accent: accentColor,
            accentSoft: accentColor.opacity(0.11),
            onAccent: Color(hex: resolvedOnAccentHex),
            heroAccent: heroAccentColor,
            accentHex: resolvedAccentHex,
            userBubbleHex: bubbleHex,
            success: successColor,
            successSoft: successColor.opacity(0.11),
            successHex: "#0F8A68",
            caution: cautionColor,
            cautionHex: "#EA580C",
            danger: dangerColor,
            dangerSoft: dangerColor.opacity(0.11),
            dangerHex: "#E53935",
            onDanger: Color(hex: "#FFFFFF"),
            warning: warningColor,
            warningSoft: warningColor.opacity(0.11),
            diffAdded: successColor,
            diffRemoved: dangerColor,
            diffHunk: heroAccentColor.opacity(0.82),
            userBubble: bubbleColor,
            userBubbleText: bubbleTextColor,
            botBubbleIn: Color(hex: "#F3F3F3"),
            wechatBubbleOut: bubbleColor,
            wechatBubbleOutText: bubbleTextColor,
            codeBg: Color(hex: "#171717"),
            codeText: Color(hex: "#ECECEC"),
            heroBg: Color(hex: "#171717"),
            segmentedTrack: Color(hex: "#EDEDED"),
            segmentedActive: Color(hex: "#FFFFFF")
        )
    }
}

public enum MiloRadius {
    public static let xs: CGFloat = 6
    public static let sm: CGFloat = 8
    public static let md: CGFloat = 10
    public static let lg: CGFloat = 14
    public static let xl: CGFloat = 18
}

public enum MiloMotion {
    public static let press: Animation = .easeOut(duration: 0.08)
    public static let hover: Animation = .easeOut(duration: 0.12)
    public static let quick: Animation = .easeOut(duration: 0.16)
    public static let standard: Animation = .easeOut(duration: 0.18)
    public static let greeting: Animation = .easeOut(duration: 0.24)
    public static let snappySpring: Animation = .spring(response: 0.24, dampingFraction: 0.88)
    public static let accordionSpring: Animation = .spring(response: 0.34, dampingFraction: 0.98)
    public static let accordionOpacityIn: Animation = .timingCurve(0.22, 1.0, 0.36, 1.0, duration: 0.22)
    public static let accordionOpacityOut: Animation = .timingCurve(0.32, 0.0, 0.72, 1.0, duration: 0.22)
    public static let panelSpring: Animation = .spring(response: 0.28, dampingFraction: 0.92)
    public static let reactionPop: Animation = .spring(response: 0.24, dampingFraction: 0.72)
    public static let ambientBreath: Animation = .easeInOut(duration: 1.2).repeatForever(autoreverses: true)
}

public enum MiloShadow: Sendable {
    case subtle
    case card
    case floating
    case popover
}

public extension View {
    @ViewBuilder
    func miloShadow(_ level: MiloShadow, isDark: Bool) -> some View {
        switch level {
        case .subtle:
            self.shadow(color: Color.black.opacity(isDark ? 0.26 : 0.05), radius: 2, y: 1)
        case .card:
            self.shadow(color: Color.black.opacity(isDark ? 0.26 : 0.05), radius: 8, y: 2)
        case .floating:
            self.shadow(color: Color.black.opacity(isDark ? 0.30 : 0.06), radius: 10, y: 4)
        case .popover:
            self.shadow(color: Color.black.opacity(isDark ? 0.38 : 0.08), radius: 14, y: 5)
        }
    }
}

public enum MiloTypography {
    public static let xs: CGFloat = 13.0
    public static let sm: CGFloat = 13.5
    public static let base: CGFloat = 14.5
    public static let lg: CGFloat = 17.0
    public static let xl: CGFloat = 22.0
    public static let hero: CGFloat = 26.0
    public static let mono: CGFloat = 13.5

    public static func chat(_ scale: ChatFontScale) -> CGFloat {
        switch scale {
        case .COMPACT: return 14.5
        case .STANDARD: return 15.5
        case .LARGE: return 17.5
        }
    }
}

private struct MiloPaletteEnvironmentKey: EnvironmentKey {
    static let defaultValue: MiloPalette = .forDark(false)
}

public extension EnvironmentValues {
    var miloPalette: MiloPalette {
        get { self[MiloPaletteEnvironmentKey.self] }
        set { self[MiloPaletteEnvironmentKey.self] = newValue }
    }
}

/// Renders an `AppIconName` (seed data icons: dock, slash commands, tiles, mini programs)
/// with the Android app's own vector icon of the same name.
public struct AppIconView: View {
    @Environment(\.miloPalette) private var palette
    public let name: AppIconName
    public var size: CGFloat = 16
    public var color: Color? = nil

    public init(name: AppIconName, size: CGFloat = 16, color: Color? = nil) {
        self.name = name
        self.size = size
        self.color = color
    }

    public var body: some View {
        MiloIconView(name.miloIcon, size: max(13, size))
            .foregroundStyle(color ?? palette.textPrimary)
    }
}

public extension AppIconName {
    /// Every `AppIconName` case shares its name with the Android `AppIcon` it came from.
    var miloIcon: MiloIcon {
        MiloIcon(rawValue: rawValue) ?? .SPARKLE
    }
}

public struct ContextRingGaugeView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    public let fraction: Double
    public var size: CGFloat = 18
    public var warningThreshold: Double = 0.65
    public var dangerThreshold: Double = 0.88

    public init(fraction: Double, size: CGFloat = 18, warningThreshold: Double = 0.65, dangerThreshold: Double = 0.88) {
        self.fraction = fraction
        self.size = size
        self.warningThreshold = warningThreshold
        self.dangerThreshold = dangerThreshold
    }

    public var body: some View {
        let clamped = min(1.0, max(0.0, fraction))
        let ringColor = clamped >= dangerThreshold ? palette.danger : clamped >= warningThreshold ? palette.warning : palette.accent
        ZStack {
            Circle()
                .stroke(palette.borderStrong, lineWidth: 2.2)
            Circle()
                .trim(from: 0, to: clamped > 0 ? max(0.08, clamped) : 0)
                .stroke(ringColor, style: StrokeStyle(lineWidth: 2.3, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(reduceMotion ? nil : MiloMotion.standard, value: clamped)
        }
        .frame(width: size, height: size)
    }
}
