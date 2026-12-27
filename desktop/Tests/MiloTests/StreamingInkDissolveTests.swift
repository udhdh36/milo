import SwiftUI
import XCTest
@testable import MiloCore

final class StreamingInkDissolveTests: XCTestCase {

    func testStreamingMarkdownStabilizerEliminatesMidStreamSyntaxFlash() {
        // 1. Unclosed bold, strikethrough, inline code auto-close cleanly
        XCTAssertEqual(
            MiloStreamingMarkdownStabilizer.stabilize("核心结论是 **流畅渲染"),
            "核心结论是 **流畅渲染**"
        )
        XCTAssertEqual(
            MiloStreamingMarkdownStabilizer.stabilize("调用 `MiloStreamingInk"),
            "调用 `MiloStreamingInk`"
        )
        XCTAssertEqual(
            MiloStreamingMarkdownStabilizer.stabilize("旧方案 ~~打字机"),
            "旧方案 ~~打字机~~"
        )

        // 2. Dangling openers right at the tail are suppressed until content arrives
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize("前文 **"), "前文 ")
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize("前文 *"), "前文 ")
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize("前文 `"), "前文 ")
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize("第一段\n``"), "第一段")
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize("第一段\n###"), "第一段")

        // 3. Incomplete link hides partial URL tail; incomplete image hides raw syntax
        XCTAssertEqual(
            MiloStreamingMarkdownStabilizer.stabilize("详见 [设计规范](https://example.com/docs/v2"),
            "详见 设计规范"
        )
        XCTAssertEqual(
            MiloStreamingMarkdownStabilizer.stabilize("附图 ![预览图](/v1/attachments/img_12"),
            "附图 "
        )

        // 4. Inside an unclosed fenced code block, raw code is preserved verbatim
        let openCode = "示例：\n```swift\nlet x = **notBold\nlet url = \"[a](http://x\""
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize(openCode), openCode)

        // 5. Complete Markdown stays untouched
        let complete = "已完成 **渲染升级** 与 `inkAlpha` 和 [文档](https://example.com)。"
        XCTAssertEqual(MiloStreamingMarkdownStabilizer.stabilize(complete), complete)
    }

    func testInkAlphaCurveIsSmoothMonotonicAndZeroOvershoot() {
        let dur = MiloStreamingInkTracker.defaultFadeDuration
        XCTAssertEqual(dur, 0.56, accuracy: 1e-6, "Claude-grade liquid ink dissolve should span 560ms")
        XCTAssertEqual(MiloStreamingInkTracker.inkAlpha(elapsed: -0.05, duration: dur), 0.0, accuracy: 1e-6)
        XCTAssertEqual(MiloStreamingInkTracker.inkAlpha(elapsed: 0.0, duration: dur), 0.0, accuracy: 1e-6)

        // Smoothstep S-curve: whisper-soft onset (< 0.05 at 10%), balanced midpoint (0.50 at 50%), gentle settle
        XCTAssertLessThan(MiloStreamingInkTracker.inkAlpha(elapsed: dur * 0.10, duration: dur), 0.05)
        XCTAssertEqual(MiloStreamingInkTracker.inkAlpha(elapsed: dur * 0.50, duration: dur), 0.50, accuracy: 1e-5)

        var prev = 0.0
        for step in 1...12 {
            let t = dur * Double(step) / 12.0
            let a = MiloStreamingInkTracker.inkAlpha(elapsed: t, duration: dur)
            XCTAssertGreaterThan(a, prev, "Ink curve must increase monotonically at t=\(t)")
            XCTAssertLessThanOrEqual(a, 1.0, "Quiet Luxury ink curve must never overshoot 1.0")
            prev = a
        }
        XCTAssertEqual(MiloStreamingInkTracker.inkAlpha(elapsed: dur, duration: dur), 1.0, accuracy: 1e-6)
        XCTAssertEqual(MiloStreamingInkTracker.inkAlpha(elapsed: dur + 1.0, duration: dur), 1.0, accuracy: 1e-6)
    }

    @MainActor
    func testInkTrackerWavesDissolveSmoothlyWithoutFlashAndRespectReduceMotion() {
        let tracker = MiloStreamingInkTracker(fadeDuration: 0.30)

        // Fresh stream chunk: Frame 0 starts at settled=0 with staggered micro-bands at alpha=0 (zero 1-frame flash!)
        let chunk1 = "优雅的墨水晕染 🚀"
        tracker.ingest(plainText: chunk1, now: 10.0, reduceMotion: false)
        XCTAssertEqual(tracker.settledCharCount, 0)
        XCTAssertTrue(tracker.hasActiveWaves(at: 10.0))
        XCTAssertGreaterThan(tracker.waves.count, 1)
        XCTAssertEqual(
            MiloStreamingInkTracker.inkAlpha(elapsed: 10.0 - tracker.waves[0].bornAt, duration: 0.30),
            0.0,
            accuracy: 1e-6
        )

        // Mid-fade + second chunk arrival: earlier waves keep progressing while new chunk starts at 0
        let chunk2 = chunk1 + "，丝滑呈现每一行文字。"
        tracker.ingest(plainText: chunk2, now: 10.08, reduceMotion: false)
        XCTAssertTrue(tracker.hasActiveWaves(at: 10.08))

        // Applying dissolve onto styled AttributedString preserves character count & emoji integrity
        var styled = AttributedString(chunk2)
        styled.foregroundColor = .primary
        if let r = styled.range(of: "墨水") {
            styled[r].backgroundColor = Color.gray.opacity(0.2)
        }
        let midFrame = tracker.applyInkDissolve(to: styled, baseColor: .primary, at: 10.12)
        XCTAssertEqual(String(midFrame.characters), chunk2)

        // After full fade + stagger duration, all waves settle cleanly -> 0% idle CPU!
        XCTAssertFalse(tracker.hasActiveWaves(at: 10.60))
        XCTAssertEqual(tracker.settledCharCount, chunk2.count)

        // Switching into an already long mid-stream message settles existing prefix immediately
        let midStreamTracker = MiloStreamingInkTracker(fadeDuration: 0.30)
        let longExisting = String(repeating: "已有正文内容。", count: 32)
        midStreamTracker.ingest(plainText: longExisting, now: 20.0, reduceMotion: false)
        XCTAssertFalse(midStreamTracker.hasActiveWaves(at: 20.0))
        XCTAssertEqual(midStreamTracker.settledCharCount, longExisting.count)
        midStreamTracker.ingest(plainText: longExisting + "新增尾句", now: 20.05, reduceMotion: false)
        XCTAssertTrue(midStreamTracker.hasActiveWaves(at: 20.05))
        XCTAssertEqual(midStreamTracker.waves.first?.startOffset, longExisting.count)

        // Reduce motion disables fade animations completely
        let rmTracker = MiloStreamingInkTracker(fadeDuration: 0.30)
        rmTracker.ingest(plainText: "即时展示", now: 30.0, reduceMotion: true)
        XCTAssertFalse(rmTracker.hasActiveWaves(at: 30.0))
        XCTAssertEqual(rmTracker.settledCharCount, 4)

        // Prefix shrink / correction never crashes or leaves stale waves
        tracker.ingest(plainText: "重置", now: 10.70, reduceMotion: false)
        XCTAssertLessThanOrEqual(tracker.settledCharCount, 2)
    }

    @MainActor
    func testStreamingMarkdownContentViewPreservesExactFittingHeightDuringLiveStreaming() {
        var acc = "第一段开篇内容。"
        let host = NSHostingView(
            rootView: MarkdownContentView(
                text: acc,
                isDark: false,
                selectionEnabled: true,
                isStreaming: true,
                streamId: "height-check-1"
            )
            .frame(width: 700, alignment: .topLeading)
            .fixedSize(horizontal: false, vertical: true)
            .environment(\.miloPalette, MiloPalette.forDark(false))
        )
        _ = host.fittingSize
        for step in 1...12 {
            let chunk = (1...3).map { p in
                "\n\n### 章节 \(step)-\(p)\n这是一段用于验证流式输出高度测量的长段落，包含多行中文与技术细节，确保流式晕染期间 NSHostingView 精确测量高度而绝不裁切。"
            }.joined()
            acc += chunk
            host.rootView = MarkdownContentView(
                text: acc,
                isDark: false,
                selectionEnabled: true,
                isStreaming: true,
                streamId: "height-check-1"
            )
            .frame(width: 700, alignment: .topLeading)
            .fixedSize(horizontal: false, vertical: true)
            .environment(\.miloPalette, MiloPalette.forDark(false))
        }
        let h = host.fittingSize.height
        XCTAssertGreaterThan(h, 1200, "Streaming MarkdownContentView must synchronously report full multiline height (got \(h))")
    }

    func testChatSendToTopStageMathAndZeroJitterSourceContracts() throws {
        // 1. Short user prompt reserves trailing canvas stage below it, then shrinks 1:1 to 0 as reply fills viewport
        let viewportH: CGFloat = 800
        let userH: CGFloat = 68
        let initialSpacer = MiloAnchoredStreamScrollMath.computeSendStageSpacerHeight(
            usableViewportHeight: viewportH,
            activeTurnHeight: userH,
            userRowHeight: userH
        )
        XCTAssertEqual(initialSpacer, 732, accuracy: 0.5)

        let midReplySpacer = MiloAnchoredStreamScrollMath.computeSendStageSpacerHeight(
            usableViewportHeight: viewportH,
            activeTurnHeight: 420,
            userRowHeight: userH
        )
        XCTAssertEqual(midReplySpacer, 380, accuracy: 0.5)

        let overflowSpacer = MiloAnchoredStreamScrollMath.computeSendStageSpacerHeight(
            usableViewportHeight: viewportH,
            activeTurnHeight: 950,
            userRowHeight: userH
        )
        XCTAssertEqual(overflowSpacer, 0, accuracy: 0.5)

        let targetY = MiloAnchoredStreamScrollMath.computeSendStageTargetY(
            userMinY: 1640,
            userRowHeight: userH,
            topAnchorLimit: 24,
            usableViewportHeight: viewportH
        )
        XCTAssertEqual(targetY, 1616, accuracy: 0.5)

        // 2. Ultra-long prompt (> 72% viewport) keeps 96pt bottom context peek so reply stays visible
        let tallUserH: CGFloat = 720
        let tallTargetY = MiloAnchoredStreamScrollMath.computeSendStageTargetY(
            userMinY: 1640,
            userRowHeight: tallUserH,
            topAnchorLimit: 24,
            usableViewportHeight: viewportH
        )
        XCTAssertEqual(tallTargetY, 1640 + 720 - 96 - 24, accuracy: 0.5)
        let tallSpacer = MiloAnchoredStreamScrollMath.computeSendStageSpacerHeight(
            usableViewportHeight: viewportH,
            activeTurnHeight: tallUserH + 100,
            userRowHeight: tallUserH
        )
        XCTAssertEqual(tallSpacer, viewportH - 96 - 100, accuracy: 0.5)

        // 3. Zero-jitter & Bot-exception source contracts
        let repoRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let chatSrc = try String(contentsOf: repoRoot.appendingPathComponent("desktop/Sources/MiloCore/Views/Chat/ChatWorkspaceView.swift"), encoding: .utf8)
        let botSrc = try String(contentsOf: repoRoot.appendingPathComponent("desktop/Sources/MiloCore/Views/Bot/BotWorkspaceView.swift"), encoding: .utf8)
        let mdSrc = try String(contentsOf: repoRoot.appendingPathComponent("desktop/Sources/MiloCore/Views/Components/MarkdownContentView.swift"), encoding: .utf8)

        XCTAssertTrue(chatSrc.contains("MiloPostStreamRevealModifier"), "Chat action bar must reserve constant slot height across stream finish")
        XCTAssertTrue(chatSrc.contains("let thinkingLineLimit: Int? = showFullThinking ? nil : 8"), "Reasoning box must keep constant line limit across reasoning finish")
        XCTAssertTrue(chatSrc.contains("chatSendStageUserRowId:"), "Chat must wire send-to-top stage")
        XCTAssertFalse(botSrc.contains("chatSendStageUserRowId"), "Bot workspace must NEVER use send-to-top stage")
        XCTAssertTrue(botSrc.contains("MiloStreamingInkTextView"), "Bot expanded thinking must use liquid ink dissolve")
        XCTAssertTrue(mdSrc.contains("lineSpacing: CGFloat = 5"), "AppKit inline link text must match SwiftUI 5pt lineSpacing")
        XCTAssertTrue(mdSrc.contains("(isStreaming && isTailUnit) || hasUnitActiveWaves"), "Earlier blocks with active ink waves must finish dissolving without snapping")
    }
}
