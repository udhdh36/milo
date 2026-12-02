import SwiftUI

public struct MiloPalette: Sendable {
    public let isDark: Bool
    public let bgPrimary: Color
    public let bgChat: Color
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
    public let danger: Color
    public let dangerSoft: Color
    public let warning: Color
    public let warningSoft: Color
    public let userBubble: Color
    public let userBubbleText: Color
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
        case .OBSIDIAN: return isDark ? "#E4E7EF" : "#181920"
        case .OCEAN_BLUE: return isDark ? "#5B9BFF" : "#1A56DB"
        case .EMERALD: return isDark ? "#19C396" : "#0F8A68"
        case .TWILIGHT_PURPLE: return isDark ? "#8B7CFF" : "#5B46E5"
        case .WARM_AMBER: return isDark ? "#F59E0B" : "#B45309"
        case .CRIMSON_ROSE: return isDark ? "#FB4D70" : "#BE123C"
        case .MIST_SLATE: return isDark ? "#94A3B8" : "#475569"
        case .CUSTOM: return MiloColorMath.ensureReadableAccentHex(rawHex: customHex, isDark: isDark)
        }
    }

    public static func resolve(
        isDark: Bool,
        preset: ThemeColorPreset = .OBSIDIAN,
        customHex: String = "#2563EB"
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
            return MiloPalette(
                isDark: true,
                bgPrimary: Color(hex: "#0B0B0E"),
                bgChat: Color(hex: "#0E0E11"),
                bgRail: Color(hex: "#17171C"),
                bgSidebar: Color(hex: "#17171C"),
                bgSurface: Color(hex: "#1C1C22"),
                bgElevated: Color(hex: "#202028"),
                bgHover: Color.white.opacity(0.06),
                bgActive: Color.white.opacity(0.10),
                composerBg: Color(hex: "#1B1C24"),
                textPrimary: Color(hex: "#F4F4F7"),
                textSecondary: Color(hex: "#A6ABB8"),
                textMuted: Color(hex: "#848998"),
                border: Color.white.opacity(0.08),
                borderStrong: Color.white.opacity(0.13),
                accent: accentColor,
                accentSoft: accentColor.opacity(0.16),
                onAccent: Color(hex: resolvedOnAccentHex),
                heroAccent: Color(hex: resolvedHeroAccentHex),
                accentHex: resolvedAccentHex,
                userBubbleHex: bubbleHex,
                danger: Color(hex: "#FF5147"),
                dangerSoft: Color(hex: "#FF5147").opacity(0.16),
                warning: Color(hex: "#F59E0B"),
                warningSoft: Color(hex: "#F59E0B").opacity(0.16),
                userBubble: bubbleColor,
                userBubbleText: bubbleTextColor,
                wechatBubbleOut: bubbleColor,
                wechatBubbleOutText: bubbleTextColor,
                codeBg: Color(hex: "#111216"),
                codeText: Color(hex: "#D9E1EB"),
                heroBg: Color(hex: "#181820"),
                segmentedTrack: Color(hex: "#1C1D25"),
                segmentedActive: Color(hex: "#2B2C37")
            )
        }
        return MiloPalette(
            isDark: false,
            bgPrimary: Color(hex: "#F5F5F7"),
            bgChat: Color(hex: "#FFFFFF"),
            bgRail: Color(hex: "#F6F6F8"),
            bgSidebar: Color(hex: "#F6F6F8"),
            bgSurface: Color(hex: "#FFFFFF"),
            bgElevated: Color(hex: "#F1F2F6"),
            bgHover: Color(hex: "#0F0F12").opacity(0.045),
            bgActive: Color(hex: "#0F0F12").opacity(0.075),
            composerBg: Color(hex: "#FFFFFF"),
            textPrimary: Color(hex: "#111216"),
            textSecondary: Color(hex: "#525665"),
            textMuted: Color(hex: "#858A99"),
            border: Color.black.opacity(0.07),
            borderStrong: Color.black.opacity(0.11),
            accent: accentColor,
            accentSoft: accentColor.opacity(0.11),
            onAccent: Color(hex: resolvedOnAccentHex),
            heroAccent: Color(hex: resolvedHeroAccentHex),
            accentHex: resolvedAccentHex,
            userBubbleHex: bubbleHex,
            danger: Color(hex: "#E53935"),
            dangerSoft: Color(hex: "#E53935").opacity(0.11),
            warning: Color(hex: "#D97706"),
            warningSoft: Color(hex: "#D97706").opacity(0.11),
            userBubble: bubbleColor,
            userBubbleText: bubbleTextColor,
            wechatBubbleOut: bubbleColor,
            wechatBubbleOutText: bubbleTextColor,
            codeBg: Color(hex: "#14151A"),
            codeText: Color(hex: "#E6EAF0"),
            heroBg: Color(hex: "#141418"),
            segmentedTrack: Color(hex: "#EDEEF2"),
            segmentedActive: Color(hex: "#FFFFFF")
        )
    }
}

public enum MiloTypography {
    public static let xs: CGFloat = 13.0
    public static let sm: CGFloat = 13.5
    public static let base: CGFloat = 14.5
    public static let lg: CGFloat = 17.0
    public static let xl: CGFloat = 22.0
    public static let hero: CGFloat = 28.0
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
    public let name: AppIconName
    public var size: CGFloat = 16
    public var color: Color = .primary

    public init(name: AppIconName, size: CGFloat = 16, color: Color = .primary) {
        self.name = name
        self.size = size
        self.color = color
    }

    public var body: some View {
        MiloIconView(name.miloIcon, size: max(13, size))
            .foregroundStyle(color)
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
        }
        .frame(width: size, height: size)
    }
}
