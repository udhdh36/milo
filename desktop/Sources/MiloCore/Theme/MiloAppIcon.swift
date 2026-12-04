import AppKit
import CoreGraphics
import Foundation
import SwiftUI

/// Visual appearance variants for the Milo brand mark and app icon.
public enum MiloIconAppearance: String, CaseIterable, Sendable {
    case light
    case dark
    case tinted
}

/// Native renderer for the Milo brand mark (matching the Android adaptive icon) and macOS squircle app icon.
public enum MiloAppIcon {
    /// Visual centroid of the 100×100 Grokbot silhouette (x ∈ [10, 90], y ∈ [11.75, 90]).
    public static let silhouetteCentroid = CGPoint(x: 50.0, y: 50.875)

    /// Enlarged proportion of the 100×100 silhouette inside a squircle frame (~75.2% width, ~73.6% height).
    public static let squircleMarkScale: CGFloat = 0.94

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

    private static func drawBackgroundGradient(
        in ctx: CGContext,
        rect: CGRect,
        colorSpace: CGColorSpace,
        isDark: Bool
    ) {
        let bgColors: CFArray = isDark
            ? ([
                CGColor(red: 0x22 / 255.0, green: 0x24 / 255.0, blue: 0x2E / 255.0, alpha: 1.0),
                CGColor(red: 0x11 / 255.0, green: 0x12 / 255.0, blue: 0x18 / 255.0, alpha: 1.0)
            ] as CFArray)
            : ([
                CGColor(red: 0.985, green: 0.988, blue: 0.996, alpha: 1.0),
                CGColor(red: 0.935, green: 0.942, blue: 0.965, alpha: 1.0)
            ] as CFArray)
        if let bgGrad = CGGradient(colorsSpace: colorSpace, colors: bgColors, locations: [0.0, 1.0]) {
            ctx.drawLinearGradient(
                bgGrad,
                start: CGPoint(x: rect.midX, y: rect.maxY),
                end: CGPoint(x: rect.midX, y: rect.minY),
                options: []
            )
        }
    }

    private static func drawSilhouetteMark(
        in ctx: CGContext,
        contentBox: CGRect,
        canvasSize: CGFloat,
        markScale: CGFloat,
        colorSpace: CGColorSpace,
        appearance: MiloIconAppearance
    ) {
        // Flip coordinates so SVG top-left coordinates render ears pointing UP
        ctx.saveGState()
        ctx.translateBy(x: 0, y: canvasSize)
        ctx.scaleBy(x: 1, y: -1)

        // Mirror contentBox Y into flipped coordinates
        let flippedBox = CGRect(
            x: contentBox.minX,
            y: canvasSize - contentBox.maxY,
            width: contentBox.width,
            height: contentBox.height
        )
        let groupScale = flippedBox.width * markScale / 100.0
        ctx.translateBy(
            x: flippedBox.midX - silhouetteCentroid.x * groupScale,
            y: flippedBox.midY - silhouetteCentroid.y * groupScale
        )
        ctx.scaleBy(x: groupScale, y: groupScale)

        let bodyPath = CGMutablePath()
        addSilhouettePaths(to: bodyPath)

        switch appearance {
        case .light:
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

            ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
            addTwinCapsuleEyes(to: ctx)
            ctx.fillPath()

        case .dark:
            ctx.saveGState()
            ctx.addPath(bodyPath)
            ctx.clip()
            let gradColors = [
                CGColor(red: 1.0, green: 1.0, blue: 1.0, alpha: 1.0),
                CGColor(red: 0xED / 255.0, green: 0xEF / 255.0, blue: 0xF5 / 255.0, alpha: 1.0),
                CGColor(red: 0xCB / 255.0, green: 0xD0 / 255.0, blue: 0xDC / 255.0, alpha: 1.0)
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

            ctx.setFillColor(CGColor(red: 0x15 / 255.0, green: 0x17 / 255.0, blue: 0x1E / 255.0, alpha: 1.0))
            addTwinCapsuleEyes(to: ctx)
            ctx.fillPath()

        case .tinted:
            // Pure white silhouette with transparent cutout eyes for Liquid Glass tinted/clear appearances.
            ctx.saveGState()
            ctx.addPath(bodyPath)
            ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
            ctx.fillPath()

            ctx.setBlendMode(.clear)
            addTwinCapsuleEyes(to: ctx)
            ctx.fillPath()
            ctx.restoreGState()
        }

        ctx.restoreGState()
    }

    private static func addTwinCapsuleEyes(to ctx: CGContext) {
        let leftEye = CGPath(roundedRect: CGRect(x: 36.95, y: 40.75, width: 7.60, height: 18.50), cornerWidth: 3.80, cornerHeight: 3.80, transform: nil)
        let rightEye = CGPath(roundedRect: CGRect(x: 55.45, y: 40.75, width: 7.60, height: 18.50), cornerWidth: 3.80, cornerHeight: 3.80, transform: nil)
        ctx.addPath(leftEye)
        ctx.addPath(rightEye)
    }

    /// Draws the Milo app icon (macOS squircle with drop shadow when `includeSquircleBackground` is true,
    /// or full-bleed mark when false), adapting cleanly to Light and Dark mode.
    public static func drawBrandMark(
        in ctx: CGContext,
        size: CGFloat,
        includeSquircleBackground: Bool,
        isDark: Bool = false
    ) {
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
                color: CGColor(red: 0, green: 0, blue: 0, alpha: isDark ? 0.42 : 0.26)
            )
            ctx.addPath(sqPath)
            ctx.setFillColor(
                isDark
                    ? CGColor(red: 0x16 / 255.0, green: 0x17 / 255.0, blue: 0x1E / 255.0, alpha: 1.0)
                    : CGColor(red: 0.969, green: 0.973, blue: 0.984, alpha: 1.0)
            )
            ctx.fillPath()
            ctx.restoreGState()

            // Porcelain Light or Obsidian Dark gradient fill
            ctx.saveGState()
            ctx.addPath(sqPath)
            ctx.clip()
            drawBackgroundGradient(in: ctx, rect: sqRect, colorSpace: colorSpace, isDark: isDark)
            ctx.restoreGState()

            // Crisp hairline rim border
            ctx.saveGState()
            ctx.addPath(sqPath)
            ctx.setStrokeColor(
                isDark
                    ? CGColor(red: 1, green: 1, blue: 1, alpha: 0.14)
                    : CGColor(red: 0, green: 0, blue: 0, alpha: 0.09)
            )
            ctx.setLineWidth(max(1.0, size * 0.008))
            ctx.strokePath()
            ctx.restoreGState()

            drawSilhouetteMark(
                in: ctx,
                contentBox: sqRect,
                canvasSize: size,
                markScale: squircleMarkScale,
                colorSpace: colorSpace,
                appearance: isDark ? .dark : .light
            )
        } else {
            let fullRect = CGRect(x: 0, y: 0, width: size, height: size)
            drawSilhouetteMark(
                in: ctx,
                contentBox: fullRect,
                canvasSize: size,
                markScale: squircleMarkScale,
                colorSpace: colorSpace,
                appearance: isDark ? .dark : .light
            )
        }
    }

    /// Draws a full-bleed background + enlarged centered silhouette (no outer Dock shadow inset),
    /// ideal for in-app SwiftUI emblems (`MiloBrandEmblemView`) that apply their own squircle clip and shadow.
    public static func drawFullBleedEmblem(in ctx: CGContext, size: CGFloat, isDark: Bool) {
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let fullRect = CGRect(x: 0, y: 0, width: size, height: size)
        drawBackgroundGradient(in: ctx, rect: fullRect, colorSpace: colorSpace, isDark: isDark)
        drawSilhouetteMark(
            in: ctx,
            contentBox: fullRect,
            canvasSize: size,
            markScale: squircleMarkScale,
            colorSpace: colorSpace,
            appearance: isDark ? .dark : .light
        )
    }

    /// Draws only the enlarged centered silhouette on a transparent full-bleed canvas for Icon Composer layers.
    public static func drawMarkLayer(in ctx: CGContext, size: CGFloat, appearance: MiloIconAppearance) {
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let fullRect = CGRect(x: 0, y: 0, width: size, height: size)
        drawSilhouetteMark(
            in: ctx,
            contentBox: fullRect,
            canvasSize: size,
            markScale: squircleMarkScale,
            colorSpace: colorSpace,
            appearance: appearance
        )
    }

    private static func makeBitmapRep(pixelSize: Int, draw: (CGContext, CGFloat) -> Void) -> NSBitmapImageRep? {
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
        draw(cg, CGFloat(pixelSize))
        NSGraphicsContext.restoreGraphicsState()
        return rep
    }

    public static func makePNGData(
        pixelSize: Int,
        includeSquircleBackground: Bool = true,
        isDark: Bool = false
    ) -> Data? {
        makeBitmapRep(pixelSize: pixelSize) { cg, size in
            drawBrandMark(in: cg, size: size, includeSquircleBackground: includeSquircleBackground, isDark: isDark)
        }?.representation(using: .png, properties: [:])
    }

    public static func makeMarkLayerPNGData(pixelSize: Int, appearance: MiloIconAppearance) -> Data? {
        makeBitmapRep(pixelSize: pixelSize) { cg, size in
            drawMarkLayer(in: cg, size: size, appearance: appearance)
        }?.representation(using: .png, properties: [:])
    }

    public static func makeAppIconImage(pixelSize: Int = 512, isDark: Bool = false) -> NSImage {
        let img = NSImage(size: NSSize(width: pixelSize, height: pixelSize))
        if let rep = makeBitmapRep(pixelSize: pixelSize, draw: { cg, size in
            drawBrandMark(in: cg, size: size, includeSquircleBackground: true, isDark: isDark)
        }) {
            img.addRepresentation(rep)
        }
        return img
    }

    public static func makeFullBleedEmblemImage(pixelSize: Int = 256, isDark: Bool = false) -> NSImage {
        let img = NSImage(size: NSSize(width: pixelSize, height: pixelSize))
        if let rep = makeBitmapRep(pixelSize: pixelSize, draw: { cg, size in
            drawFullBleedEmblem(in: cg, size: size, isDark: isDark)
        }) {
            img.addRepresentation(rep)
        }
        return img
    }

    /// Exports an Apple Icon Composer `.icon` bundle with Porcelain Light, Obsidian Dark, and Tinted/Clear layers
    /// suitable for compilation via `xcrun actool` into macOS `Assets.car` + fallback `AppIcon.icns`.
    public static func exportIconComposerBundle(to bundleURL: URL, pixelSize: Int = 1024) throws {
        let fm = FileManager.default
        if fm.fileExists(atPath: bundleURL.path) {
            try fm.removeItem(at: bundleURL)
        }
        let assetsURL = bundleURL.appendingPathComponent("Assets", isDirectory: true)
        try fm.createDirectory(at: assetsURL, withIntermediateDirectories: true)

        let layerSpecs: [(String, MiloIconAppearance)] = [
            ("milo-mark-light.png", .light),
            ("milo-mark-dark.png", .dark),
            ("milo-mark-tinted.png", .tinted)
        ]
        for (filename, appearance) in layerSpecs {
            guard let data = makeMarkLayerPNGData(pixelSize: pixelSize, appearance: appearance) else {
                throw NSError(
                    domain: "MiloAppIcon",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: "Failed to render icon layer \(filename)"]
                )
            }
            try data.write(to: assetsURL.appendingPathComponent(filename), options: .atomic)
        }

        let manifest: [String: Any] = [
            "fill-specializations": [
                [
                    "value": [
                        "linear-gradient": [
                            "srgb:0.98500,0.98800,0.99600,1.00000",
                            "srgb:0.93500,0.94200,0.96500,1.00000"
                        ]
                    ]
                ],
                [
                    "appearance": "dark",
                    "value": [
                        "linear-gradient": [
                            "srgb:0.13333,0.14118,0.18039,1.00000",
                            "srgb:0.06667,0.07059,0.09412,1.00000"
                        ]
                    ]
                ]
            ],
            "groups": [
                [
                    "layers": [
                        [
                            "image-name": "milo-mark-light.png",
                            "name": "milo-mark-light",
                            "hidden-specializations": [
                                ["value": false],
                                ["appearance": "dark", "value": true],
                                ["appearance": "tinted", "value": true]
                            ]
                        ],
                        [
                            "image-name": "milo-mark-dark.png",
                            "name": "milo-mark-dark",
                            "hidden-specializations": [
                                ["value": true],
                                ["appearance": "dark", "value": false]
                            ]
                        ],
                        [
                            "image-name": "milo-mark-tinted.png",
                            "name": "milo-mark-tinted",
                            "hidden-specializations": [
                                ["value": true],
                                ["appearance": "tinted", "value": false]
                            ]
                        ]
                    ],
                    "shadow": [
                        "kind": "neutral",
                        "opacity": 0.35
                    ]
                ]
            ],
            "supported-platforms": [
                "squares": ["macOS"]
            ]
        ]

        let jsonData = try JSONSerialization.data(withJSONObject: manifest, options: [.prettyPrinted, .sortedKeys])
        try jsonData.write(to: bundleURL.appendingPathComponent("icon.json"), options: .atomic)
    }

    /// Synchronizes the runtime macOS Dock icon.
    /// - On macOS 26+ when running from a bundled `.app` containing compiled `Assets.car`, leaves `applicationIconImage`
    ///   unset so macOS natively renders Light / Dark / Clear / Tinted Liquid Glass icons from `Assets.car`.
    /// - Otherwise (unbundled `swift run` or macOS 14–15), dynamically updates `applicationIconImage` for Light/Dark mode.
    @MainActor
    public static func syncRuntimeDockIcon(isDark: Bool) {
        guard let app = NSApp else { return }
        if #available(macOS 26.0, *),
           Bundle.main.bundleURL.pathExtension == "app",
           Bundle.main.url(forResource: "Assets", withExtension: "car") != nil {
            if app.applicationIconImage != nil {
                app.applicationIconImage = nil
            }
            return
        }
        app.applicationIconImage = makeAppIconImage(pixelSize: 512, isDark: isDark)
    }
}

public struct MiloBrandEmblemView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.colorScheme) private var colorScheme
    public var size: CGFloat = 52
    public var framed: Bool = false

    @MainActor
    private static let cachedLightEmblem: NSImage = MiloAppIcon.makeFullBleedEmblemImage(pixelSize: 256, isDark: false)
    @MainActor
    private static let cachedDarkEmblem: NSImage = MiloAppIcon.makeFullBleedEmblemImage(pixelSize: 256, isDark: true)

    public init(size: CGFloat = 52, framed: Bool = false) {
        self.size = size
        self.framed = framed
    }

    private var isDark: Bool {
        palette.isDark || colorScheme == .dark
    }

    public var body: some View {
        let radius = size * 0.225
        let emblem = isDark ? Self.cachedDarkEmblem : Self.cachedLightEmblem
        Image(nsImage: emblem)
            .resizable()
            .interpolation(.high)
            .frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .stroke(
                        isDark ? Color.white.opacity(0.16) : Color.black.opacity(0.09),
                        lineWidth: 1
                    )
            )
            .shadow(
                color: isDark ? Color.black.opacity(0.38) : Color.black.opacity(0.10),
                radius: framed ? 6 : 4,
                y: 2
            )
    }
}
