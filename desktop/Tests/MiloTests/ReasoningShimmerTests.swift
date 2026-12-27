import CoreGraphics
import SwiftUI
import XCTest
@testable import MiloCore

final class ReasoningShimmerTests: XCTestCase {

    func testMacShimmerMathMatchesAndroidAndiOSTimingAndNeutralStops() {
        XCTAssertEqual(MiloShimmerMath.periodSeconds, 2.8, accuracy: 1e-9)
        XCTAssertEqual(MiloShimmerMath.orbitalPeriodSeconds, 2.4, accuracy: 1e-9)

        let light = MiloShimmerMath.shimmerHexTriplet(isDark: false)
        XCTAssertEqual(light.base, "#747474")
        XCTAssertEqual(light.mid, "#505050")
        XCTAssertEqual(light.highlight, "#232323")

        let dark = MiloShimmerMath.shimmerHexTriplet(isDark: true)
        XCTAssertEqual(dark.base, "#9F9F9F")
        XCTAssertEqual(dark.mid, "#BABABA")
        XCTAssertEqual(dark.highlight, "#DCDCDC")

        var prev = -CGFloat.greatestFiniteMagnitude
        for step in 0..<8 {
            let t = MiloShimmerMath.periodSeconds * Double(step) / 8.0
            let sweep = MiloShimmerMath.sweepGeometry(timeSeconds: t, textWidth: 200)
            XCTAssertGreaterThan(sweep.offsetX, prev)
            prev = sweep.offsetX
        }
    }

    @MainActor
    func testMacShimmerTitlePixelSweepLeftToRightInLightAndDarkModes() throws {
        func sampleLeftRightInkLuma(isDark: Bool, timeSeconds: Double) throws -> (left: Double, right: Double, leftInk: Int, rightInk: Int) {
            let palette = MiloPalette.forDark(isDark)
            let bgRgb: Double = isDark ? (33.0 / 255.0) : (249.0 / 255.0)
            let view = ZStack(alignment: .leading) {
                palette.bgChat
                MiloShimmerTitle(
                    text: "正在整理结果并思考推理过程",
                    isShimmering: true,
                    fontSize: 15,
                    fontWeight: .semibold,
                    fixedTimeSeconds: timeSeconds
                )
                .environment(\.miloPalette, palette)
                .padding(.horizontal, 8)
            }
            .frame(width: 240, height: 34)

            let renderer = ImageRenderer(content: view)
            renderer.scale = 2.0
            guard let cgImage = renderer.cgImage else {
                XCTFail("ImageRenderer failed to produce CGImage")
                return (0, 0, 0, 0)
            }

            let w = cgImage.width
            let h = cgImage.height
            let bytesPerRow = w * 4
            var rgba = [UInt8](repeating: 0, count: h * bytesPerRow)
            let cs = CGColorSpaceCreateDeviceRGB()
            guard let ctx = CGContext(
                data: &rgba,
                width: w,
                height: h,
                bitsPerComponent: 8,
                bytesPerRow: bytesPerRow,
                space: cs,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ) else {
                XCTFail("Failed to create CGContext")
                return (0, 0, 0, 0)
            }
            ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: w, height: h))

            let leftMaxX = Int(Double(w) * 0.35)
            let rightMinX = Int(Double(w) * 0.60)
            var leftSum = 0.0
            var leftCount = 0
            var rightSum = 0.0
            var rightCount = 0

            for y in 0..<h {
                for x in 0..<w {
                    let idx = y * bytesPerRow + x * 4
                    let r = Double(rgba[idx]) / 255.0
                    let g = Double(rgba[idx + 1]) / 255.0
                    let b = Double(rgba[idx + 2]) / 255.0
                    let luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                    if abs(luma - bgRgb) > 0.18 {
                        if x < leftMaxX {
                            leftSum += luma
                            leftCount += 1
                        } else if x >= rightMinX {
                            rightSum += luma
                            rightCount += 1
                        }
                    }
                }
            }
            return (
                left: leftCount > 0 ? leftSum / Double(leftCount) : -1,
                right: rightCount > 0 ? rightSum / Double(rightCount) : -1,
                leftInk: leftCount,
                rightInk: rightCount
            )
        }

        let lightEarly = try sampleLeftRightInkLuma(isDark: false, timeSeconds: 0.65)
        XCTAssertGreaterThan(lightEarly.leftInk, 100)
        XCTAssertGreaterThan(lightEarly.rightInk, 100)
        XCTAssertLessThan(lightEarly.left, lightEarly.right - 0.04)

        let lightLate = try sampleLeftRightInkLuma(isDark: false, timeSeconds: 1.70)
        XCTAssertLessThan(lightLate.right, lightLate.left - 0.04)

        let darkEarly = try sampleLeftRightInkLuma(isDark: true, timeSeconds: 0.65)
        XCTAssertGreaterThan(darkEarly.leftInk, 100)
        XCTAssertGreaterThan(darkEarly.rightInk, 100)
        XCTAssertGreaterThan(darkEarly.left, darkEarly.right + 0.03)

        let darkLate = try sampleLeftRightInkLuma(isDark: true, timeSeconds: 1.70)
        XCTAssertGreaterThan(darkLate.right, darkLate.left + 0.03)
    }

    func testMacReasoningAndLiveStatusViewsUseMiloShimmerTitle() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let sharedSrc = try String(
            contentsOf: root.appendingPathComponent("Sources/MiloCore/Views/Components/SharedControls.swift"),
            encoding: .utf8
        )
        let chatSrc = try String(
            contentsOf: root.appendingPathComponent("Sources/MiloCore/Views/Chat/ChatWorkspaceView.swift"),
            encoding: .utf8
        )
        let botSrc = try String(
            contentsOf: root.appendingPathComponent("Sources/MiloCore/Views/Bot/BotWorkspaceView.swift"),
            encoding: .utf8
        )

        XCTAssertTrue(sharedSrc.contains("public struct MiloShimmerTitle: View"))
        XCTAssertTrue(chatSrc.contains("MiloShimmerTitle(\n                            text: traceHeader.title"))
        XCTAssertTrue(botSrc.contains("MiloShimmerTitle(\n                            text: primaryLabel"))
    }
}
