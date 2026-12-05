import CoreGraphics
import Foundation
import SwiftUI

// MARK: - SVG path parser

/// Minimal SVG path-data parser (M L H V C S Q T A Z, absolute + relative),
/// enough to render the Android app's vector icons and brand logos 1:1.
enum SVGPathParser {
    static func parse(_ d: String) -> CGPath {
        var scanner = Scanner(Array(d.utf8))
        let path = CGMutablePath()
        var current = CGPoint.zero
        var subpathStart = CGPoint.zero
        var lastControl: CGPoint? = nil      // for S/s
        var lastQuadControl: CGPoint? = nil  // for T/t
        var command: UInt8 = 0

        while true {
            scanner.skipSeparators()
            guard let c = scanner.peek() else { break }
            if Scanner.isCommand(c) {
                command = c
                scanner.advance()
            } else if command == 0 {
                break // malformed: number without a command
            }

            let relative = command >= 97 // lowercase
            let base = relative ? current : .zero
            func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: base.x + x, y: base.y + y) }

            switch command {
            case UInt8(ascii: "M"), UInt8(ascii: "m"):
                guard let x = scanner.number(), let y = scanner.number() else { return path }
                current = pt(x, y)
                subpathStart = current
                path.move(to: current)
                // Subsequent pairs are implicit line-tos.
                command = relative ? UInt8(ascii: "l") : UInt8(ascii: "L")
                lastControl = nil; lastQuadControl = nil

            case UInt8(ascii: "L"), UInt8(ascii: "l"):
                guard let x = scanner.number(), let y = scanner.number() else { return path }
                current = pt(x, y)
                path.addLine(to: current)
                lastControl = nil; lastQuadControl = nil

            case UInt8(ascii: "H"), UInt8(ascii: "h"):
                guard let x = scanner.number() else { return path }
                current = CGPoint(x: relative ? current.x + x : x, y: current.y)
                path.addLine(to: current)
                lastControl = nil; lastQuadControl = nil

            case UInt8(ascii: "V"), UInt8(ascii: "v"):
                guard let y = scanner.number() else { return path }
                current = CGPoint(x: current.x, y: relative ? current.y + y : y)
                path.addLine(to: current)
                lastControl = nil; lastQuadControl = nil

            case UInt8(ascii: "C"), UInt8(ascii: "c"):
                guard let x1 = scanner.number(), let y1 = scanner.number(),
                      let x2 = scanner.number(), let y2 = scanner.number(),
                      let x = scanner.number(), let y = scanner.number() else { return path }
                let c1 = pt(x1, y1), c2 = pt(x2, y2), end = pt(x, y)
                path.addCurve(to: end, control1: c1, control2: c2)
                lastControl = c2; lastQuadControl = nil
                current = end

            case UInt8(ascii: "S"), UInt8(ascii: "s"):
                guard let x2 = scanner.number(), let y2 = scanner.number(),
                      let x = scanner.number(), let y = scanner.number() else { return path }
                let c1 = lastControl.map { CGPoint(x: 2 * current.x - $0.x, y: 2 * current.y - $0.y) } ?? current
                let c2 = pt(x2, y2), end = pt(x, y)
                path.addCurve(to: end, control1: c1, control2: c2)
                lastControl = c2; lastQuadControl = nil
                current = end

            case UInt8(ascii: "Q"), UInt8(ascii: "q"):
                guard let x1 = scanner.number(), let y1 = scanner.number(),
                      let x = scanner.number(), let y = scanner.number() else { return path }
                let c = pt(x1, y1), end = pt(x, y)
                path.addQuadCurve(to: end, control: c)
                lastQuadControl = c; lastControl = nil
                current = end

            case UInt8(ascii: "T"), UInt8(ascii: "t"):
                guard let x = scanner.number(), let y = scanner.number() else { return path }
                let c = lastQuadControl.map { CGPoint(x: 2 * current.x - $0.x, y: 2 * current.y - $0.y) } ?? current
                let end = pt(x, y)
                path.addQuadCurve(to: end, control: c)
                lastQuadControl = c; lastControl = nil
                current = end

            case UInt8(ascii: "A"), UInt8(ascii: "a"):
                guard let rx = scanner.number(), let ry = scanner.number(), let rot = scanner.number(),
                      let large = scanner.flag(), let sweep = scanner.flag(),
                      let x = scanner.number(), let y = scanner.number() else { return path }
                let end = pt(x, y)
                addArc(to: path, from: current, to: end, rx: rx, ry: ry,
                       xAxisRotationDegrees: rot, largeArc: large, sweep: sweep)
                current = end
                lastControl = nil; lastQuadControl = nil

            case UInt8(ascii: "Z"), UInt8(ascii: "z"):
                path.closeSubpath()
                current = subpathStart
                lastControl = nil; lastQuadControl = nil
                command = 0 // a new command letter must follow

            default:
                return path
            }
        }
        return path
    }

    /// SVG elliptical arc (endpoint parameterization) approximated with cubic Béziers.
    private static func addArc(
        to path: CGMutablePath, from p0: CGPoint, to p1: CGPoint,
        rx rxIn: CGFloat, ry ryIn: CGFloat, xAxisRotationDegrees: CGFloat,
        largeArc: Bool, sweep: Bool
    ) {
        if p0 == p1 { return }
        var rx = abs(rxIn), ry = abs(ryIn)
        if rx == 0 || ry == 0 { path.addLine(to: p1); return }

        let phi = xAxisRotationDegrees * .pi / 180
        let cosPhi = cos(phi), sinPhi = sin(phi)
        let dx2 = (p0.x - p1.x) / 2, dy2 = (p0.y - p1.y) / 2
        let x1p = cosPhi * dx2 + sinPhi * dy2
        let y1p = -sinPhi * dx2 + cosPhi * dy2

        // Scale radii up if they are too small to span the endpoints.
        let lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if lambda > 1 { let s = sqrt(lambda); rx *= s; ry *= s }

        let num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        let den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        var coef = den == 0 ? 0 : sqrt(max(0, num / den))
        if largeArc == sweep { coef = -coef }
        let cxp = coef * (rx * y1p / ry)
        let cyp = coef * (-ry * x1p / rx)
        let cx = cosPhi * cxp - sinPhi * cyp + (p0.x + p1.x) / 2
        let cy = sinPhi * cxp + cosPhi * cyp + (p0.y + p1.y) / 2

        func angle(_ ux: CGFloat, _ uy: CGFloat, _ vx: CGFloat, _ vy: CGFloat) -> CGFloat {
            let len = sqrt(ux * ux + uy * uy) * sqrt(vx * vx + vy * vy)
            guard len > 1e-9 else { return 0 }
            let dot = ux * vx + uy * vy
            var a = acos(max(-1, min(1, dot / len)))
            if ux * vy - uy * vx < 0 { a = -a }
            return a
        }
        let theta1 = angle(1, 0, (x1p - cxp) / rx, (y1p - cyp) / ry)
        var dTheta = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
        if !sweep && dTheta > 0 { dTheta -= 2 * .pi }
        if sweep && dTheta < 0 { dTheta += 2 * .pi }

        let segments = max(1, Int(ceil(abs(dTheta) / (.pi / 2))))
        let delta = dTheta / CGFloat(segments)
        let t = 4.0 / 3.0 * tan(delta / 4)
        var theta = theta1
        for _ in 0..<segments {
            let cos1 = cos(theta), sin1 = sin(theta)
            let theta2 = theta + delta
            let cos2 = cos(theta2), sin2 = sin(theta2)
            func map(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
                CGPoint(x: cx + rx * x * cosPhi - ry * y * sinPhi,
                        y: cy + rx * x * sinPhi + ry * y * cosPhi)
            }
            let c1 = map(cos1 - t * sin1, sin1 + t * cos1)
            let c2 = map(cos2 + t * sin2, sin2 - t * cos2)
            let e = map(cos2, sin2)
            path.addCurve(to: e, control1: c1, control2: c2)
            theta = theta2
        }
    }

    fileprivate struct Scanner {
        let bytes: [UInt8]
        var i = 0
        init(_ bytes: [UInt8]) { self.bytes = bytes }

        func peek() -> UInt8? { i < bytes.count ? bytes[i] : nil }
        mutating func advance() { i += 1 }

        static func isCommand(_ c: UInt8) -> Bool {
            switch c {
            case UInt8(ascii: "M"), UInt8(ascii: "m"), UInt8(ascii: "L"), UInt8(ascii: "l"),
                 UInt8(ascii: "H"), UInt8(ascii: "h"), UInt8(ascii: "V"), UInt8(ascii: "v"),
                 UInt8(ascii: "C"), UInt8(ascii: "c"), UInt8(ascii: "S"), UInt8(ascii: "s"),
                 UInt8(ascii: "Q"), UInt8(ascii: "q"), UInt8(ascii: "T"), UInt8(ascii: "t"),
                 UInt8(ascii: "A"), UInt8(ascii: "a"), UInt8(ascii: "Z"), UInt8(ascii: "z"):
                return true
            default:
                return false
            }
        }

        mutating func skipSeparators() {
            while let c = peek(), c == 32 || c == 44 || c == 9 || c == 10 || c == 13 { advance() }
        }

        /// Arc flags are a single "0"/"1" and may be packed without separators ("011.5").
        mutating func flag() -> Bool? {
            skipSeparators()
            guard let c = peek() else { return nil }
            if c == UInt8(ascii: "0") { advance(); return false }
            if c == UInt8(ascii: "1") { advance(); return true }
            return nil
        }

        mutating func number() -> CGFloat? {
            skipSeparators()
            let start = i
            if let c = peek(), c == UInt8(ascii: "-") || c == UInt8(ascii: "+") { advance() }
            var sawDigit = false, sawDot = false
            while let c = peek() {
                if c >= 48 && c <= 57 { sawDigit = true; advance() }
                else if c == UInt8(ascii: ".") && !sawDot { sawDot = true; advance() }
                else { break }
            }
            if sawDigit, let c = peek(), c == UInt8(ascii: "e") || c == UInt8(ascii: "E") {
                advance()
                if let s = peek(), s == UInt8(ascii: "-") || s == UInt8(ascii: "+") { advance() }
                while let d = peek(), d >= 48 && d <= 57 { advance() }
            }
            guard sawDigit, let str = String(bytes: bytes[start..<i], encoding: .ascii),
                  let v = Double(str) else {
                i = start
                return nil
            }
            return CGFloat(v)
        }
    }
}

// MARK: - Mobile icon rendering

extension MiloIcon {
    /// Parsed, unscaled 24x24 path (cached; parsing happens once per icon).
    public var path: Path { MiloIconCache.path(for: self) }

    /// Icons the Android drawable paints as filled dots/shapes instead of strokes.
    fileprivate var fillOnly: Bool {
        self == .MORE_DOTS || self == .MORE_VERTICAL || self == .STOP
    }

    /// Icons that have secondary filled dot/rect geometry.
    fileprivate var hasFillParts: Bool {
        fillOnly || self == .LIST_SECTIONS
    }
}

private enum MiloIconCache {
    static let paths: [MiloIcon: Path] = Dictionary(
        uniqueKeysWithValues: MiloIcon.allCases.map { ($0, Path(SVGPathParser.parse($0.svgPathData))) }
    )
    static func path(for icon: MiloIcon) -> Path { paths[icon] ?? Path() }
}

/// Stroke outline of a mobile icon, scaled from its 24x24 viewport into `rect`.
private struct MiloIconStrokeShape: Shape {
    let icon: MiloIcon
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 24
        return icon.path.applying(CGAffineTransform(translationX: rect.minX, y: rect.minY).scaledBy(x: s, y: s))
    }
}

/// Filled parts, mirroring the special cases in Android's `AppIconDrawable.draw`.
private struct MiloIconFillShape: Shape {
    let icon: MiloIcon
    func path(in rect: CGRect) -> Path {
        let w = rect.width, h = rect.height
        var p = Path()
        switch icon {
        case .MORE_DOTS:
            let r = w * 0.068
            for fx in [0.25, 0.50, 0.75] {
                p.addEllipse(in: CGRect(x: rect.minX + w * fx - r, y: rect.midY - r, width: r * 2, height: r * 2))
            }
        case .MORE_VERTICAL:
            let r = h * 0.068
            for fy in [0.24, 0.50, 0.76] {
                p.addEllipse(in: CGRect(x: rect.midX - r, y: rect.minY + h * fy - r, width: r * 2, height: r * 2))
            }
        case .STOP:
            let r = w * 0.12
            p.addRoundedRect(
                in: CGRect(x: rect.minX + w * 0.27, y: rect.minY + h * 0.27, width: w * 0.46, height: h * 0.46),
                cornerSize: CGSize(width: r, height: r)
            )
        case .LIST_SECTIONS:
            let r = w * 0.056
            for fy in [0.25, 0.50, 0.75] {
                p.addEllipse(in: CGRect(x: rect.minX + w * 0.16 - r, y: rect.minY + h * fy - r, width: r * 2, height: r * 2))
            }
        default:
            break
        }
        return p
    }
}

/// Renders one icon from the Android app's icon set, inheriting `.foregroundStyle`.
public struct MiloIconView: View {
    public let icon: MiloIcon
    public var size: CGFloat
    public var lineWidth: CGFloat?

    public init(_ icon: MiloIcon, size: CGFloat = 16, lineWidth: CGFloat? = nil) {
        self.icon = icon
        self.size = size
        self.lineWidth = lineWidth
    }

    public var body: some View {
        // Android draws ~1.85dp strokes on ~22dp icons -> ~0.085 of the icon size.
        let lw = lineWidth ?? max(1.3, size * 0.085)
        ZStack {
            if !icon.fillOnly {
                MiloIconStrokeShape(icon: icon)
                    .stroke(style: StrokeStyle(lineWidth: lw, lineCap: .round, lineJoin: .round))
            }
            if icon.hasFillParts {
                MiloIconFillShape(icon: icon).fill()
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

// MARK: - Brand & host-OS logos (fitted fill paths, like Android's logo drawables)

private struct CachedLogoPath: @unchecked Sendable {
    let path: Path
    let bounds: CGRect

    init(_ path: Path) {
        self.path = path
        self.bounds = path.boundingRect
    }
}

private enum MiloLogoCache {
    static let claude = CachedLogoPath(Path(SVGPathParser.parse(MiloBrandPathData.claude)))
    static let chatGPT = CachedLogoPath(Path(SVGPathParser.parse(MiloBrandPathData.chatGPT)))
    static let antigravity = CachedLogoPath(Path(SVGPathParser.parse(MiloBrandPathData.antigravity)))
    static let deepSeek = CachedLogoPath(Path(SVGPathParser.parse(MiloBrandPathData.deepSeek)))
    static let apple = CachedLogoPath(Path(SVGPathParser.parse(MiloBrandPathData.apple)))
    static let windows = CachedLogoPath(Path(SVGPathParser.parse(MiloBrandPathData.windows)))
    static let ollama: CachedLogoPath = {
        let p = CGMutablePath()
        p.addRoundedRect(in: CGRect(x: 4, y: 6, width: 16, height: 14), cornerWidth: 7, cornerHeight: 7)
        p.addEllipse(in: CGRect(x: 5.5, y: 2.5, width: 4, height: 5.5))
        p.addEllipse(in: CGRect(x: 14.5, y: 2.5, width: 4, height: 5.5))
        p.addEllipse(in: CGRect(x: 8.2, y: 11.2, width: 2.2, height: 2.2))
        p.addEllipse(in: CGRect(x: 13.6, y: 11.2, width: 2.2, height: 2.2))
        return CachedLogoPath(Path(p))
    }()
    static let openCode: CachedLogoPath = {
        let p = CGMutablePath()
        p.addRect(CGRect(x: 3, y: 3, width: 18, height: 18))
        p.addRect(CGRect(x: 6.5, y: 6.5, width: 11, height: 11))
        p.addRect(CGRect(x: 9.2, y: 9.2, width: 5.6, height: 5.6))
        return CachedLogoPath(Path(p))
    }()
    static let customProvider: CachedLogoPath = {
        let p = CGMutablePath()
        p.move(to: CGPoint(x: 12, y: 2))
        p.addLine(to: CGPoint(x: 21, y: 7))
        p.addLine(to: CGPoint(x: 21, y: 17))
        p.addLine(to: CGPoint(x: 12, y: 22))
        p.addLine(to: CGPoint(x: 3, y: 17))
        p.addLine(to: CGPoint(x: 3, y: 7))
        p.closeSubpath()
        p.addEllipse(in: CGRect(x: 9, y: 9, width: 6, height: 6))
        return CachedLogoPath(Path(p))
    }()
    static let tux: CachedLogoPath = {
        // Ported from Android `HostOsLogoDrawable.buildLinuxTuxPath()` (even-odd fill).
        let p = CGMutablePath()
        func c(_ a: CGFloat, _ b: CGFloat, _ c1: CGFloat, _ d: CGFloat, _ e: CGFloat, _ f: CGFloat) {
            p.addCurve(to: CGPoint(x: e, y: f), control1: CGPoint(x: a, y: b), control2: CGPoint(x: c1, y: d))
        }
        p.move(to: CGPoint(x: 12.0, y: 1.8))
        c(8.9, 1.8, 7.6, 4.1, 7.8, 7.0)
        c(6.5, 9.2, 4.3, 12.8, 4.0, 15.6)
        c(3.8, 16.9, 4.7, 17.5, 5.7, 16.7)
        c(6.4, 16.1, 7.0, 14.9, 7.4, 14.1)
        c(7.4, 16.3, 7.6, 18.0, 7.0, 19.3)
        c(5.7, 19.7, 4.9, 20.6, 5.2, 21.5)
        c(5.5, 22.3, 8.2, 22.3, 9.9, 21.5)
        c(10.8, 21.2, 13.2, 21.2, 14.1, 21.5)
        c(15.8, 22.3, 18.5, 22.3, 18.8, 21.5)
        c(19.1, 20.6, 18.3, 19.7, 17.0, 19.3)
        c(16.4, 18.0, 16.6, 16.3, 16.6, 14.1)
        c(17.0, 14.9, 17.6, 16.1, 18.3, 16.7)
        c(19.3, 17.5, 20.2, 16.9, 20.0, 15.6)
        c(19.7, 12.8, 17.5, 9.2, 16.2, 7.0)
        c(16.4, 4.1, 15.1, 1.8, 12.0, 1.8)
        p.closeSubpath()
        p.addEllipse(in: CGRect(x: 8.3, y: 10.7, width: 7.4, height: 8.5))
        p.addEllipse(in: CGRect(x: 9.0, y: 4.5, width: 2.6, height: 2.8))
        p.addEllipse(in: CGRect(x: 12.4, y: 4.5, width: 2.6, height: 2.8))
        p.addEllipse(in: CGRect(x: 10.6 - 0.58, y: 6.0 - 0.58, width: 1.16, height: 1.16))
        p.addEllipse(in: CGRect(x: 13.4 - 0.58, y: 6.0 - 0.58, width: 1.16, height: 1.16))
        p.move(to: CGPoint(x: 9.7, y: 8.2))
        p.addQuadCurve(to: CGPoint(x: 14.3, y: 8.2), control: CGPoint(x: 12.0, y: 7.1))
        p.addQuadCurve(to: CGPoint(x: 9.7, y: 8.2), control: CGPoint(x: 12.0, y: 9.9))
        p.closeSubpath()
        return CachedLogoPath(Path(p))
    }()
}

/// Scales an arbitrary logo path to fit `rect` (centered, with a small inset), as Android does.
private struct FittedLogoShape: Shape {
    let source: CachedLogoPath
    var insetFraction: CGFloat = 0.04

    func path(in rect: CGRect) -> Path {
        let b = source.bounds
        guard b.width > 0, b.height > 0 else { return Path() }
        let inset = min(rect.width, rect.height) * insetFraction
        let availW = max(1, rect.width - inset * 2), availH = max(1, rect.height - inset * 2)
        let s = min(availW / b.width, availH / b.height)
        let dx = rect.minX + (rect.width - b.width * s) / 2 - b.minX * s
        let dy = rect.minY + (rect.height - b.height * s) / 2 - b.minY * s
        return source.path.applying(CGAffineTransform(translationX: dx, y: dy).scaledBy(x: s, y: s))
    }
}

/// Provider brand marks, identical to the Android app (`ProviderLogoDrawable`).
public struct ProviderLogoView: View {
    @Environment(\.miloPalette) private var palette
    public let provider: String
    public var size: CGFloat = 16
    public var onDarkSurface: Bool = false

    public init(provider: String, size: CGFloat = 16, onDarkSurface: Bool = false) {
        self.provider = provider
        self.size = size
        self.onDarkSurface = onDarkSurface
    }

    public var body: some View {
        let monochromeTint = onDarkSurface ? Color.white.opacity(0.94) : palette.textPrimary
        Group {
            switch provider {
            case "Claude":
                FittedLogoShape(source: MiloLogoCache.claude).fill(Color(hex: "#D97757"))
            case "ChatGPT":
                FittedLogoShape(source: MiloLogoCache.chatGPT).fill(monochromeTint)
            case "Antigravity":
                FittedLogoShape(source: MiloLogoCache.antigravity).fill(
                    LinearGradient(
                        colors: [Color(hex: "#34A853"), Color(hex: "#4285F4"), Color(hex: "#EA4335"), Color(hex: "#FBBC05")],
                        startPoint: .bottomLeading,
                        endPoint: .topTrailing
                    )
                )
            case "OpenCode":
                FittedLogoShape(source: MiloLogoCache.openCode).fill(monochromeTint, style: FillStyle(eoFill: true))
            case "Ollama":
                FittedLogoShape(source: MiloLogoCache.ollama).fill(Color(hex: "#0F766E"), style: FillStyle(eoFill: true))
            case "DeepSeek":
                FittedLogoShape(source: MiloLogoCache.deepSeek).fill(Color(hex: "#4D6BFE"))
            case "Custom":
                FittedLogoShape(source: MiloLogoCache.customProvider).fill(Color(hex: "#6D28D9"), style: FillStyle(eoFill: true))
            default:
                FittedLogoShape(source: MiloLogoCache.customProvider).fill(monochromeTint, style: FillStyle(eoFill: true))
            }
        }
        .frame(width: size, height: size)
        .accessibilityLabel(provider)
    }
}

/// Host OS logos (Apple / Tux / Windows), identical to Android's `HostOsLogoDrawable`.
/// Uses the inherited foreground style as the tint.
public struct HostOsIconView: View {
    public let os: HostOsKind
    public var size: CGFloat = 15

    public init(os: HostOsKind, size: CGFloat = 15) {
        self.os = os
        self.size = size
    }

    public var body: some View {
        Group {
            switch os {
            case .MACOS:
                FittedLogoShape(source: MiloLogoCache.apple, insetFraction: 0.05).fill()
            case .LINUX:
                FittedLogoShape(source: MiloLogoCache.tux, insetFraction: 0.05).fill(style: FillStyle(eoFill: true))
            case .WINDOWS:
                FittedLogoShape(source: MiloLogoCache.windows, insetFraction: 0.05).fill()
            }
        }
        .frame(width: size, height: size)
    }
}

public extension AttachmentKind {
    var miloIcon: MiloIcon {
        switch self {
        case .IMAGE: return .IMAGE
        case .FILE: return .FILE
        case .VIDEO: return .VIDEO
        case .CAMERA_PHOTO: return .CAMERA
        }
    }
}
