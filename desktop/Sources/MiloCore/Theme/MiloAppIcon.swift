import AppKit
import CoreGraphics
import SwiftUI

/// Native renderer for the Milo brand mark (matching the Android launcher icon) and macOS squircle app icon.
public enum MiloAppIcon {
    private static func addSilhouettePaths(to path: CGMutablePath) {
        // Head superellipse
        path.move(to: CGPoint(x: 87.00, y: 55.00))
        path.addCurve(to: CGPoint(x: 86.73, y: 61.19), control1: CGPoint(x: 87.00, y: 57.06), control2: CGPoint(x: 86.91, y: 59.34))
        path.addCurve(to: CGPoint(x: 85.92, y: 66.08), control1: CGPoint(x: 86.55, y: 63.03), control2: CGPoint(x: 86.28, y: 64.53))
        path.addCurve(to: CGPoint(x: 84.59, y: 70.45), control1: CGPoint(x: 85.57, y: 67.62), control2: CGPoint(x: 85.12, y: 69.07))
        path.addCurve(to: CGPoint(x: 82.74, y: 74.40), control1: CGPoint(x: 84.06, y: 71.84), control2: CGPoint(x: 83.44, y: 73.16))
        path.addCurve(to: CGPoint(x: 80.38, y: 77.94), control1: CGPoint(x: 82.04, y: 75.65), control2: CGPoint(x: 81.25, y: 76.83))
        path.addCurve(to: CGPoint(x: 77.55, y: 81.06), control1: CGPoint(x: 79.52, y: 79.05), control2: CGPoint(x: 78.57, y: 80.09))
        path.addCurve(to: CGPoint(x: 74.25, y: 83.74), control1: CGPoint(x: 76.53, y: 82.03), control2: CGPoint(x: 75.43, y: 82.92))
        path.addCurve(to: CGPoint(x: 70.51, y: 85.97), control1: CGPoint(x: 73.08, y: 84.56), control2: CGPoint(x: 71.83, y: 85.30))
        path.addCurve(to: CGPoint(x: 66.34, y: 87.72), control1: CGPoint(x: 69.19, y: 86.63), control2: CGPoint(x: 67.80, y: 87.22))
        path.addCurve(to: CGPoint(x: 61.71, y: 88.98), control1: CGPoint(x: 64.87, y: 88.22), control2: CGPoint(x: 63.34, y: 88.64))
        path.addCurve(to: CGPoint(x: 56.54, y: 89.75), control1: CGPoint(x: 60.08, y: 89.32), control2: CGPoint(x: 58.49, y: 89.58))
        path.addCurve(to: CGPoint(x: 50.00, y: 90.00), control1: CGPoint(x: 54.59, y: 89.91), control2: CGPoint(x: 52.18, y: 90.00))
        path.addCurve(to: CGPoint(x: 43.46, y: 89.75), control1: CGPoint(x: 47.82, y: 90.00), control2: CGPoint(x: 45.41, y: 89.91))
        path.addCurve(to: CGPoint(x: 38.29, y: 88.98), control1: CGPoint(x: 41.51, y: 89.58), control2: CGPoint(x: 39.92, y: 89.32))
        path.addCurve(to: CGPoint(x: 33.66, y: 87.72), control1: CGPoint(x: 36.66, y: 88.64), control2: CGPoint(x: 35.13, y: 88.22))
        path.addCurve(to: CGPoint(x: 29.49, y: 85.97), control1: CGPoint(x: 32.20, y: 87.22), control2: CGPoint(x: 30.81, y: 86.63))
        path.addCurve(to: CGPoint(x: 25.75, y: 83.74), control1: CGPoint(x: 28.17, y: 85.30), control2: CGPoint(x: 26.92, y: 84.56))
        path.addCurve(to: CGPoint(x: 22.45, y: 81.06), control1: CGPoint(x: 24.57, y: 82.92), control2: CGPoint(x: 23.47, y: 82.03))
        path.addCurve(to: CGPoint(x: 19.62, y: 77.94), control1: CGPoint(x: 21.43, y: 80.09), control2: CGPoint(x: 20.48, y: 79.05))
        path.addCurve(to: CGPoint(x: 17.26, y: 74.40), control1: CGPoint(x: 18.75, y: 76.83), control2: CGPoint(x: 17.96, y: 75.65))
        path.addCurve(to: CGPoint(x: 15.41, y: 70.45), control1: CGPoint(x: 16.56, y: 73.16), control2: CGPoint(x: 15.94, y: 71.84))
        path.addCurve(to: CGPoint(x: 14.08, y: 66.08), control1: CGPoint(x: 14.88, y: 69.07), control2: CGPoint(x: 14.43, y: 67.62))
        path.addCurve(to: CGPoint(x: 13.27, y: 61.19), control1: CGPoint(x: 13.72, y: 64.53), control2: CGPoint(x: 13.45, y: 63.03))
        path.addCurve(to: CGPoint(x: 13.00, y: 55.00), control1: CGPoint(x: 13.09, y: 59.34), control2: CGPoint(x: 13.00, y: 57.06))
        path.addCurve(to: CGPoint(x: 13.27, y: 48.81), control1: CGPoint(x: 13.00, y: 52.94), control2: CGPoint(x: 13.09, y: 50.66))
        path.addCurve(to: CGPoint(x: 14.08, y: 43.92), control1: CGPoint(x: 13.45, y: 46.97), control2: CGPoint(x: 13.72, y: 45.47))
        path.addCurve(to: CGPoint(x: 15.41, y: 39.55), control1: CGPoint(x: 14.43, y: 42.38), control2: CGPoint(x: 14.88, y: 40.93))
        path.addCurve(to: CGPoint(x: 17.26, y: 35.60), control1: CGPoint(x: 15.94, y: 38.16), control2: CGPoint(x: 16.56, y: 36.84))
        path.addCurve(to: CGPoint(x: 19.62, y: 32.06), control1: CGPoint(x: 17.96, y: 34.35), control2: CGPoint(x: 18.75, y: 33.17))
        path.addCurve(to: CGPoint(x: 22.45, y: 28.94), control1: CGPoint(x: 20.48, y: 30.95), control2: CGPoint(x: 21.43, y: 29.91))
        path.addCurve(to: CGPoint(x: 25.75, y: 26.26), control1: CGPoint(x: 23.47, y: 27.97), control2: CGPoint(x: 24.57, y: 27.08))
        path.addCurve(to: CGPoint(x: 29.49, y: 24.03), control1: CGPoint(x: 26.92, y: 25.44), control2: CGPoint(x: 28.17, y: 24.70))
        path.addCurve(to: CGPoint(x: 33.66, y: 22.28), control1: CGPoint(x: 30.81, y: 23.37), control2: CGPoint(x: 32.20, y: 22.78))
        path.addCurve(to: CGPoint(x: 38.29, y: 21.02), control1: CGPoint(x: 35.13, y: 21.78), control2: CGPoint(x: 36.66, y: 21.36))
        path.addCurve(to: CGPoint(x: 43.46, y: 20.25), control1: CGPoint(x: 39.92, y: 20.68), control2: CGPoint(x: 41.51, y: 20.42))
        path.addCurve(to: CGPoint(x: 50.00, y: 20.00), control1: CGPoint(x: 45.41, y: 20.09), control2: CGPoint(x: 47.82, y: 20.00))
        path.addCurve(to: CGPoint(x: 56.54, y: 20.25), control1: CGPoint(x: 52.18, y: 20.00), control2: CGPoint(x: 54.59, y: 20.09))
        path.addCurve(to: CGPoint(x: 61.71, y: 21.02), control1: CGPoint(x: 58.49, y: 20.42), control2: CGPoint(x: 60.08, y: 20.68))
        path.addCurve(to: CGPoint(x: 66.34, y: 22.28), control1: CGPoint(x: 63.34, y: 21.36), control2: CGPoint(x: 64.87, y: 21.78))
        path.addCurve(to: CGPoint(x: 70.51, y: 24.03), control1: CGPoint(x: 67.80, y: 22.78), control2: CGPoint(x: 69.19, y: 23.37))
        path.addCurve(to: CGPoint(x: 74.25, y: 26.26), control1: CGPoint(x: 71.83, y: 24.70), control2: CGPoint(x: 73.08, y: 25.44))
        path.addCurve(to: CGPoint(x: 77.55, y: 28.94), control1: CGPoint(x: 75.43, y: 27.08), control2: CGPoint(x: 76.53, y: 27.97))
        path.addCurve(to: CGPoint(x: 80.38, y: 32.06), control1: CGPoint(x: 78.57, y: 29.91), control2: CGPoint(x: 79.52, y: 30.95))
        path.addCurve(to: CGPoint(x: 82.74, y: 35.60), control1: CGPoint(x: 81.25, y: 33.17), control2: CGPoint(x: 82.04, y: 34.35))
        path.addCurve(to: CGPoint(x: 84.59, y: 39.55), control1: CGPoint(x: 83.44, y: 36.84), control2: CGPoint(x: 84.06, y: 38.16))
        path.addCurve(to: CGPoint(x: 85.92, y: 43.92), control1: CGPoint(x: 85.12, y: 40.93), control2: CGPoint(x: 85.57, y: 42.38))
        path.addCurve(to: CGPoint(x: 86.73, y: 48.81), control1: CGPoint(x: 86.28, y: 45.47), control2: CGPoint(x: 86.55, y: 46.97))
        path.addCurve(to: CGPoint(x: 87.00, y: 55.00), control1: CGPoint(x: 86.91, y: 50.66), control2: CGPoint(x: 87.00, y: 52.94))
        path.closeSubpath()

        // Left pointed ear
        path.move(to: CGPoint(x: 18.00, y: 45.00))
        path.addCurve(to: CGPoint(x: 14.00, y: 14.00), control1: CGPoint(x: 13.00, y: 37.00), control2: CGPoint(x: 11.00, y: 23.00))
        path.addCurve(to: CGPoint(x: 19.00, y: 14.00), control1: CGPoint(x: 15.00, y: 11.00), control2: CGPoint(x: 17.00, y: 11.00))
        path.addCurve(to: CGPoint(x: 43.00, y: 27.00), control1: CGPoint(x: 25.00, y: 22.00), control2: CGPoint(x: 30.00, y: 21.00))
        path.addCurve(to: CGPoint(x: 18.00, y: 45.00), control1: CGPoint(x: 36.00, y: 36.00), control2: CGPoint(x: 25.00, y: 42.00))
        path.closeSubpath()

        // Right pointed ear
        path.move(to: CGPoint(x: 82.00, y: 45.00))
        path.addCurve(to: CGPoint(x: 57.00, y: 27.00), control1: CGPoint(x: 75.00, y: 42.00), control2: CGPoint(x: 64.00, y: 36.00))
        path.addCurve(to: CGPoint(x: 81.00, y: 14.00), control1: CGPoint(x: 70.00, y: 21.00), control2: CGPoint(x: 75.00, y: 22.00))
        path.addCurve(to: CGPoint(x: 86.00, y: 14.00), control1: CGPoint(x: 83.00, y: 11.00), control2: CGPoint(x: 85.00, y: 11.00))
        path.addCurve(to: CGPoint(x: 82.00, y: 45.00), control1: CGPoint(x: 89.00, y: 23.00), control2: CGPoint(x: 87.00, y: 37.00))
        path.closeSubpath()

        // Left & right cheek/wing tufts (rotated ±17° around their centers to match mobile emblem)
        for (cx, cy, deg) in [(20.0, 65.0, -17.0), (80.0, 65.0, 17.0)] {
            let sub = CGMutablePath()
            sub.addRoundedRect(in: CGRect(x: -10.0, y: -13.3, width: 20.0, height: 26.6), cornerWidth: 9.8, cornerHeight: 9.8)
            var tx = CGAffineTransform.identity
            tx = tx.translatedBy(x: cx, y: cy)
            tx = tx.rotated(by: CGFloat(deg * .pi / 180.0))
            path.addPath(sub, transform: tx)
        }
    }

    public static func drawBrandMark(in ctx: CGContext, size: CGFloat, includeSquircleBackground: Bool) {
        let colorSpace = CGColorSpaceCreateDeviceRGB()

        if includeSquircleBackground {
            let inset = size * 0.092
            let sqRect = CGRect(x: inset, y: inset, width: size - inset * 2, height: size - inset * 2)
            let corner = sqRect.width * 0.225
            let sqPath = CGPath(roundedRect: sqRect, cornerWidth: corner, cornerHeight: corner, transform: nil)

            // Soft macOS dock shadow (drawn in unflipped bottom-up CGContext: negative Y offset is downward)
            ctx.saveGState()
            ctx.setShadow(
                offset: CGSize(width: 0, height: -size * 0.018),
                blur: size * 0.036,
                color: CGColor(red: 0, green: 0, blue: 0, alpha: 0.26)
            )
            ctx.addPath(sqPath)
            ctx.setFillColor(CGColor(red: 0.969, green: 0.973, blue: 0.984, alpha: 1.0))
            ctx.fillPath()
            ctx.restoreGState()

            // Subtle porcelain gradient matching Android ic_launcher_background #F7F8FB
            ctx.saveGState()
            ctx.addPath(sqPath)
            ctx.clip()
            let bgColors = [
                CGColor(red: 0.985, green: 0.988, blue: 0.996, alpha: 1.0),
                CGColor(red: 0.935, green: 0.942, blue: 0.965, alpha: 1.0)
            ] as CFArray
            if let bgGrad = CGGradient(colorsSpace: colorSpace, colors: bgColors, locations: [0.0, 1.0]) {
                ctx.drawLinearGradient(
                    bgGrad,
                    start: CGPoint(x: sqRect.midX, y: sqRect.maxY),
                    end: CGPoint(x: sqRect.midX, y: sqRect.minY),
                    options: []
                )
            }
            ctx.restoreGState()

            // Crisp hairline border
            ctx.saveGState()
            ctx.addPath(sqPath)
            ctx.setStrokeColor(CGColor(red: 0, green: 0, blue: 0, alpha: 0.09))
            ctx.setLineWidth(max(1.0, size * 0.008))
            ctx.strokePath()
            ctx.restoreGState()
        }

        // Flip coordinates inside container so SVG top-left coordinates render ears pointing UP
        ctx.saveGState()
        ctx.translateBy(x: 0, y: size)
        ctx.scaleBy(x: 1, y: -1)

        // Android 108x108 viewport + group scale 0.66 & translate(21, 21) -> mapped into squircle area
        let contentBox: CGRect = includeSquircleBackground
            ? CGRect(x: size * 0.092, y: size * 0.092, width: size * 0.816, height: size * 0.816)
            : CGRect(x: 0, y: 0, width: size, height: size)

        let viewportScale = contentBox.width / 108.0
        ctx.translateBy(x: contentBox.minX + 21.0 * viewportScale, y: contentBox.minY + 21.0 * viewportScale)
        let groupScale = viewportScale * 0.66
        ctx.scaleBy(x: groupScale, y: groupScale)

        let bodyPath = CGMutablePath()
        addSilhouettePaths(to: bodyPath)

        ctx.saveGState()
        ctx.addPath(bodyPath)
        ctx.clip()

        let gradColors = [
            CGColor(red: 0x3B / 255.0, green: 0x3D / 255.0, blue: 0x45 / 255.0, alpha: 1.0),
            CGColor(red: 0x17 / 255.0, green: 0x19 / 255.0, blue: 0x22 / 255.0, alpha: 1.0),
            CGColor(red: 0x14 / 255.0, green: 0x16 / 255.0, blue: 0x1F / 255.0, alpha: 1.0)
        ] as CFArray
        if let bodyGrad = CGGradient(colorsSpace: colorSpace, colors: gradColors, locations: [0.0, 0.62, 1.0]) {
            ctx.drawRadialGradient(
                bodyGrad,
                startCenter: CGPoint(x: 36.0, y: 28.0),
                startRadius: 0.0,
                endCenter: CGPoint(x: 36.0, y: 28.0),
                endRadius: 64.0,
                options: [.drawsAfterEndLocation]
            )
        }
        ctx.restoreGState()

        // Signature upright Grokbot twin white capsule eyes
        ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        let leftEye = CGPath(roundedRect: CGRect(x: 36.95, y: 40.75, width: 7.60, height: 18.50), cornerWidth: 3.80, cornerHeight: 3.80, transform: nil)
        let rightEye = CGPath(roundedRect: CGRect(x: 55.45, y: 40.75, width: 7.60, height: 18.50), cornerWidth: 3.80, cornerHeight: 3.80, transform: nil)
        ctx.addPath(leftEye)
        ctx.addPath(rightEye)
        ctx.fillPath()

        ctx.restoreGState()
    }

    private static func makeBitmapRep(pixelSize: Int, includeSquircleBackground: Bool) -> NSBitmapImageRep? {
        guard let rep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: pixelSize,
            pixelsHigh: pixelSize,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        ) else {
            return nil
        }

        guard let nsCtx = NSGraphicsContext(bitmapImageRep: rep) else { return nil }
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = nsCtx
        let cg = nsCtx.cgContext
        cg.clear(CGRect(x: 0, y: 0, width: pixelSize, height: pixelSize))
        drawBrandMark(in: cg, size: CGFloat(pixelSize), includeSquircleBackground: includeSquircleBackground)
        NSGraphicsContext.restoreGraphicsState()
        return rep
    }

    public static func makePNGData(pixelSize: Int, includeSquircleBackground: Bool = true) -> Data? {
        makeBitmapRep(pixelSize: pixelSize, includeSquircleBackground: includeSquircleBackground)?
            .representation(using: .png, properties: [:])
    }

    public static func makeAppIconImage(pixelSize: Int = 512) -> NSImage {
        let img = NSImage(size: NSSize(width: pixelSize, height: pixelSize))
        if let rep = makeBitmapRep(pixelSize: pixelSize, includeSquircleBackground: true) {
            img.addRepresentation(rep)
        }
        return img
    }
}

public struct MiloBrandEmblemView: View {
    @Environment(\.colorScheme) private var colorScheme
    public var size: CGFloat = 52
    public var framed: Bool = false

    @MainActor
    private static let cachedEmblem: NSImage = MiloAppIcon.makeAppIconImage(pixelSize: 256)

    public init(size: CGFloat = 52, framed: Bool = false) {
        self.size = size
        self.framed = framed
    }

    public var body: some View {
        let radius = framed ? size * 0.225 : size * 0.225
        Image(nsImage: Self.cachedEmblem)
            .resizable()
            .interpolation(.high)
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .stroke(
                        colorScheme == .dark ? Color.white.opacity(0.18) : Color.black.opacity(0.08),
                        lineWidth: 1
                    )
            )
            .shadow(
                color: colorScheme == .dark ? Color.white.opacity(0.10) : Color.black.opacity(0.08),
                radius: framed ? 6 : 4,
                y: 2
            )
    }
}
