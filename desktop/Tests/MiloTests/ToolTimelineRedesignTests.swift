import AppKit
import SwiftUI
import XCTest
@testable import MiloCore

final class ToolTimelineRedesignTests: XCTestCase {

    func testResolveStreamingAssistantIdNotHijackedByHistoricalBlankMessage() {
        let messages = [
            ChatMessage(id: "u_1", isUser: true, text: "之前的问题", timestamp: "11:20"),
            ChatMessage(id: "a_old_blank", isUser: false, text: "", timestamp: "11:20"),
            ChatMessage(id: "u_2", isUser: true, text: "可", timestamp: "11:31"),
            ChatMessage(
                id: "a_live",
                isUser: false,
                text: "开始。先确认 G4 会跳过 Flow 已经出好的镜头：",
                timestamp: "11:31"
            ),
        ]

        // Authoritative activeMessageId wins
        XCTAssertEqual(
            MiloProcessTraceHelper.resolveStreamingAssistantId(
                isRunning: true,
                activeMessageId: "a_live",
                messages: messages
            ),
            "a_live"
        )

        // Fallback without activeMessageId picks tail assistant message, NOT historical blank
        XCTAssertEqual(
            MiloProcessTraceHelper.resolveStreamingAssistantId(
                isRunning: true,
                activeMessageId: nil,
                messages: messages
            ),
            "a_live"
        )

        // Non-running session always returns nil
        XCTAssertNil(
            MiloProcessTraceHelper.resolveStreamingAssistantId(
                isRunning: false,
                activeMessageId: "a_live",
                messages: messages
            )
        )
    }

    func testBuildTimelineSegmentsInterleavesUnicodeTextAndLegacyFallback() {
        let part1 = "开始。先确认 G4 会跳过 Flow 🎬："
        let part2 = "\n接下来运行检查："
        let part3 = "\n全部完成！"
        let fullText = "  \n\(part1)\(part2)\(part3)"
        let off1 = part1.unicodeScalars.count
        let off2 = (part1 + part2).unicodeScalars.count

        let legacyStep = BotProcessStep(
            title: "读取文件",
            command: "",
            durationLabel: "0.2s",
            outputLog: "",
            uid: "legacy_1",
            status: "completed",
            toolKind: "read",
            afterTextOffset: nil
        )
        let mcp1 = BotProcessStep(
            title: "调用工具 · mcp__flow__list_shots",
            command: "",
            durationLabel: "1.2s",
            outputLog: "",
            uid: "mcp_1",
            status: "completed",
            toolKind: "mcp",
            toolName: "mcp__flow__list_shots",
            target: "list shots",
            durationMs: 1200,
            afterTextOffset: off1
        )
        let mcp2 = BotProcessStep(
            title: "调用工具 · mcp__flow__get_status",
            command: "",
            durationLabel: "0.8s",
            outputLog: "",
            uid: "mcp_2",
            status: "completed",
            toolKind: "mcp",
            toolName: "mcp__flow__get_status",
            target: "get status",
            durationMs: 800,
            afterTextOffset: off1
        )
        let shell1 = BotProcessStep(
            title: "终端命令",
            command: "swift test",
            durationLabel: "运行中",
            outputLog: "",
            uid: "sh_1",
            status: "running",
            toolKind: "shell",
            afterTextOffset: off2
        )

        let plan = MiloProcessTraceHelper.buildTimelineSegments(
            msgId: "msg_1",
            text: fullText,
            steps: [legacyStep, mcp1, mcp2, shell1]
        )

        XCTAssertTrue(plan.hasInlineTools)
        XCTAssertEqual(plan.legacyTopSteps.map(\.uid), ["legacy_1"])
        XCTAssertEqual(plan.segments.count, 5)

        if case .textChunk(_, let t0) = plan.segments[0] {
            XCTAssertEqual(t0, part1)
        } else {
            XCTFail("Expected textChunk at index 0")
        }
        if case .toolGroup(_, let g1) = plan.segments[1] {
            XCTAssertEqual(g1.map(\.uid), ["mcp_1", "mcp_2"])
        } else {
            XCTFail("Expected toolGroup at index 1")
        }
        if case .textChunk(_, let t2) = plan.segments[2] {
            XCTAssertEqual(t2, part2.trimmingCharacters(in: .whitespacesAndNewlines))
        } else {
            XCTFail("Expected textChunk at index 2")
        }
        if case .toolGroup(_, let g3) = plan.segments[3] {
            XCTAssertEqual(g3.map(\.uid), ["sh_1"])
        } else {
            XCTFail("Expected toolGroup at index 3")
        }
        if case .textChunk(_, let t4) = plan.segments[4] {
            XCTAssertEqual(t4, part3.trimmingCharacters(in: .whitespacesAndNewlines))
        } else {
            XCTFail("Expected textChunk at index 4")
        }
    }

    func testSummarizeToolGroupAndBottomStreamingHint() {
        let runningMcp = BotProcessStep(
            title: "调用工具 · mcp__flow__list_shots",
            command: "",
            durationLabel: "运行中",
            outputLog: "",
            uid: "t1",
            status: "running",
            toolKind: "mcp",
            toolName: "mcp__flow__list_shots",
            target: "list shots",
            afterTextOffset: 10
        )
        let doneRead = BotProcessStep(
            title: "调用工具 · Read",
            command: "",
            durationLabel: "0.3s",
            outputLog: "",
            uid: "t2",
            status: "completed",
            toolKind: "read",
            toolName: "Read",
            target: "~/src/App.swift",
            durationMs: 300,
            afterTextOffset: 10
        )

        // While an inline tool is running, bottom hint is nil (inline tool card is live indicator)
        XCTAssertNil(
            MiloProcessTraceHelper.resolveBottomStreamingHint(
                isStreaming: true,
                displayedText: "开始检查：",
                thinkingRaw: "",
                steps: [doneRead, runningMcp],
                hasInlineTools: true
            )
        )

        // After tools settle while streaming continues, bottom status hint is shown
        var settledMcp = runningMcp
        settledMcp.status = "completed"
        let hint = MiloProcessTraceHelper.resolveBottomStreamingHint(
            isStreaming: true,
            displayedText: "开始检查：",
            thinkingRaw: "",
            steps: [doneRead, settledMcp],
            hasInlineTools: true
        )
        XCTAssertNotNil(hint)
        XCTAssertFalse(hint?.isEmpty ?? true)

        let summary = MiloProcessTraceHelper.summarizeToolGroup([doneRead, settledMcp], parentIsStreaming: false)
        XCTAssertTrue(summary.contains("Flow"), "Expected Flow in semantic summary, got \(summary)")
    }

    func testLeadingPreTextToolsMergeIntoSingleUnifiedTopTraceBar() {
        let answer = "根据目前的全球区服订阅追踪数据，土耳其区最便宜。"
        let webSteps = (1...6).map { idx in
            BotProcessStep(
                title: "联网检索",
                command: "web_search query\(idx)",
                durationLabel: "4.4s",
                outputLog: "",
                uid: "web_\(idx)",
                status: "completed",
                toolKind: "web",
                toolName: "web_search",
                target: "Google AI Ultra price \(idx)",
                durationMs: idx == 6 ? 4600 : 4400,
                afterTextOffset: 0
            )
        }

        let plan = MiloProcessTraceHelper.buildTimelineSegments(
            msgId: "m_unified",
            text: answer,
            steps: webSteps
        )
        XCTAssertFalse(plan.hasInlineTools)
        XCTAssertEqual(plan.legacyTopSteps.count, 6)
        XCTAssertEqual(plan.segments.count, 1)
        if case .textChunk(_, let body) = plan.segments[0] {
            XCTAssertEqual(body, answer)
        } else {
            XCTFail("Expected single textChunk after leading tools absorb into top trace")
        }

        let header = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: false,
            msgText: answer,
            thinkingRaw: "先对比各国 Apple App Store 定价与汇率。",
            steps: plan.legacyTopSteps
        )
        XCTAssertEqual(header.title, "已思考 · 联网 6 次")
        XCTAssertEqual(header.rightMeta, "26.6s")
        XCTAssertFalse(header.isFatalError)

        // Hybrid turn: leading offset-0 tool absorbs into top trace while mid-text tool stays inline
        let intro = "我已查完定价，现在运行脚本核对汇率："
        let outro = "\n核对完毕。"
        let midBash = BotProcessStep(
            title: "终端命令",
            command: "python3 fx.py",
            durationLabel: "0.5s",
            outputLog: "ok",
            uid: "sh_mid",
            status: "completed",
            toolKind: "shell",
            durationMs: 500,
            afterTextOffset: intro.unicodeScalars.count
        )
        let hybridPlan = MiloProcessTraceHelper.buildTimelineSegments(
            msgId: "m_hybrid",
            text: intro + outro,
            steps: [webSteps[0], midBash]
        )
        XCTAssertTrue(hybridPlan.hasInlineTools)
        XCTAssertEqual(hybridPlan.legacyTopSteps.map(\.uid), ["web_1"])
        XCTAssertEqual(hybridPlan.segments.count, 3)
        if case .toolGroup(_, let inlineSteps) = hybridPlan.segments[1] {
            XCTAssertEqual(inlineSteps.map(\.uid), ["sh_mid"])
        } else {
            XCTFail("Expected mid-text tool group at index 1")
        }

        // Running leading step suppresses duplicate bottom streaming hint
        var runningLeading = webSteps[0]
        runningLeading.status = "running"
        runningLeading.durationLabel = "运行中"
        runningLeading.durationMs = 0
        XCTAssertNil(
            MiloProcessTraceHelper.resolveBottomStreamingHint(
                isStreaming: true,
                displayedText: "",
                thinkingRaw: "思考中",
                steps: [runningLeading],
                hasInlineTools: false
            )
        )
    }

    func testBotProcessStepCodableRoundTripAndLegacyDecode() throws {
        // Legacy JSON without new fields must decode cleanly
        let legacyJSON = #"{"uid":"old_1","title":"执行命令","command":"ls","durationLabel":"0.1s","outputLog":"ok","isWarning":false}"#
        let legacyDecoded = try JSONDecoder().decode(BotProcessStep.self, from: Data(legacyJSON.utf8))
        XCTAssertEqual(legacyDecoded.uid, "old_1")
        XCTAssertEqual(legacyDecoded.status, "")
        XCTAssertEqual(legacyDecoded.toolKind, "")
        XCTAssertNil(legacyDecoded.afterTextOffset)
        XCTAssertTrue(legacyDecoded.argsSummary.isEmpty)

        // Rich new step round-trips cleanly
        let rich = BotProcessStep(
            title: "调用 Flow",
            command: "mcp__flow__list_shots",
            durationLabel: "1.5s",
            outputLog: "done",
            isWarning: false,
            uid: "new_1",
            status: "completed",
            toolKind: "mcp",
            toolName: "mcp__flow__list_shots",
            target: "list shots",
            argsSummary: [ProcessStepArg(key: "project", value: "demo")],
            startedAtMs: 1733184000000,
            durationMs: 1500,
            afterTextOffset: 18
        )
        let encoded = try JSONEncoder().encode(rich)
        let back = try JSONDecoder().decode(BotProcessStep.self, from: encoded)
        XCTAssertEqual(back.status, "completed")
        XCTAssertEqual(back.toolKind, "mcp")
        XCTAssertEqual(back.toolName, "mcp__flow__list_shots")
        XCTAssertEqual(back.target, "list shots")
        XCTAssertEqual(back.argsSummary, [ProcessStepArg(key: "project", value: "demo")])
        XCTAssertEqual(back.startedAtMs, 1733184000000)
        XCTAssertEqual(back.durationMs, 1500)
        XCTAssertEqual(back.afterTextOffset, 18)
    }

    func testSyntheticThoughtUsageStepsFilteredFromTimeline() {
        let reply = "确实，谷歌最狠的就是全套生态绑一起。"
        let syntheticEnd = BotProcessStep(
            title: "模型内部深度思考",
            command: "已消耗 90 thought tokens",
            durationLabel: "已完成",
            outputLog: "",
            isWarning: false,
            uid: "agy_thought_usage",
            status: "completed",
            afterTextOffset: reply.unicodeScalars.count
        )
        let syntheticNoUid = BotProcessStep(
            title: "模型内部深度思考",
            command: "已消耗 110 thought tokens",
            durationLabel: "已完成",
            outputLog: "",
            isWarning: false,
            uid: nil,
            afterTextOffset: nil
        )
        let cleanPlan = MiloProcessTraceHelper.buildTimelineSegments(
            msgId: "m_agy_clean",
            text: reply,
            steps: [syntheticEnd, syntheticNoUid]
        )
        XCTAssertFalse(cleanPlan.hasInlineTools)
        XCTAssertTrue(cleanPlan.legacyTopSteps.isEmpty)
        XCTAssertEqual(cleanPlan.segments.count, 1)

        let realStep = BotProcessStep(
            title: "联网检索",
            command: "web_search gemini",
            durationLabel: "1.2s",
            outputLog: "",
            isWarning: false,
            uid: "web_real_1",
            status: "completed",
            toolKind: "web",
            toolName: "web_search",
            afterTextOffset: 0
        )
        let mixedPlan = MiloProcessTraceHelper.buildTimelineSegments(
            msgId: "m_agy_mixed",
            text: reply,
            steps: [realStep, syntheticEnd]
        )
        XCTAssertFalse(mixedPlan.hasInlineTools)
        XCTAssertEqual(mixedPlan.legacyTopSteps.map(\.uid), ["web_real_1"])
        XCTAssertEqual(mixedPlan.segments.count, 1)
    }

    @MainActor
    func testTraceCardsRenderFullWidthImmediatelyWithoutShortToLongPillJump() throws {
        // 1. Live SwiftUI layout check: collapsed inline tool card fills the full container width
        //    regardless of whether the title is short or long.
        let shortStep = BotProcessStep(
            title: "读取",
            command: "",
            durationLabel: "0.1s",
            outputLog: "",
            uid: "s_short",
            status: "completed",
            toolKind: "read",
            durationMs: 100
        )
        let longStep = BotProcessStep(
            title: "调用工具 · mcp__flow__generate_full_storyboard_and_export_render_bundle",
            command: "mcp__flow__generate_full_storyboard_and_export_render_bundle --project=demo_2026_q4",
            durationLabel: "4.2s",
            outputLog: "",
            uid: "s_long",
            status: "completed",
            toolKind: "mcp",
            toolName: "mcp__flow__generate_full_storyboard_and_export_render_bundle",
            target: "generate full storyboard and export render bundle",
            durationMs: 4200
        )

        func measureCardWidth(steps: [BotProcessStep], containerWidth: CGFloat = 640) -> CGFloat {
            final class Box { var width: CGFloat = 0 }
            let box = Box()
            let view = VStack(alignment: .leading, spacing: 0) {
                MiloInlineToolGroupCardView(
                    groupKey: "g_test",
                    steps: steps,
                    parentIsStreaming: false,
                    isExpanded: false,
                    selectionEnabled: false,
                    onToggle: {}
                )
                .background(
                    GeometryReader { geo in
                        Color.clear
                            .onAppear { box.width = geo.size.width }
                            .onChange(of: geo.size.width) { _, w in box.width = w }
                    }
                )
            }
            .frame(width: containerWidth, alignment: .leading)
            .environment(\.miloPalette, MiloPalette.forDark(false))

            let win = NSWindow(
                contentRect: NSRect(x: 0, y: 0, width: containerWidth, height: 120),
                styleMask: [.titled],
                backing: .buffered,
                defer: false
            )
            let host = NSHostingView(rootView: view)
            host.frame = NSRect(x: 0, y: 0, width: containerWidth, height: 120)
            win.contentView = host
            host.layoutSubtreeIfNeeded()
            RunLoop.main.run(until: Date().addingTimeInterval(0.05))
            return box.width
        }

        let shortWidth = measureCardWidth(steps: [shortStep])
        let longWidth = measureCardWidth(steps: [longStep])
        XCTAssertEqual(shortWidth, 640, accuracy: 2)
        XCTAssertEqual(longWidth, 640, accuracy: 2)

        // 2. Source structural gate: both ChatProcessTraceCardView and MiloInlineToolGroupCardView
        //    render as unified full-width rounded bars/cards (never shrink-wrapped Capsule pills).
        let pkgRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let chatSrc = try String(
            contentsOf: pkgRoot.appendingPathComponent("Sources/MiloCore/Views/Chat/ChatWorkspaceView.swift"),
            encoding: .utf8
        )
        let sharedSrc = try String(
            contentsOf: pkgRoot.appendingPathComponent("Sources/MiloCore/Views/Components/SharedControls.swift"),
            encoding: .utf8
        )

        let traceBlockStart = try XCTUnwrap(chatSrc.range(of: "private struct ChatProcessTraceCardView: View"))
        let traceBlockEnd = try XCTUnwrap(chatSrc.range(of: "private struct GhostMsgIconButton: View"))
        let traceBlock = String(chatSrc[traceBlockStart.lowerBound..<traceBlockEnd.lowerBound])
        XCTAssertTrue(traceBlock.contains(".frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)"))
        XCTAssertTrue(traceBlock.contains("Spacer(minLength: 8)"))
        XCTAssertFalse(traceBlock.contains("in: Capsule()"))

        let inlineBlockStart = try XCTUnwrap(sharedSrc.range(of: "public struct MiloInlineToolGroupCardView: View"))
        let inlineBlockEnd = try XCTUnwrap(sharedSrc.range(of: "public struct MiloSurfaceCard"))
        let inlineBlock = String(sharedSrc[inlineBlockStart.lowerBound..<inlineBlockEnd.lowerBound])
        XCTAssertTrue(inlineBlock.contains(".frame(maxWidth: .infinity, minHeight: 34, alignment: .leading)"))
        XCTAssertTrue(inlineBlock.contains("Spacer(minLength: 8)"))
        XCTAssertFalse(inlineBlock.contains("in: Capsule()"))
    }

    @MainActor
    func testCorruptedToolKindRecoveryAndClaudeBashCommandCleaning() {
        XCTAssertEqual(MiloProcessTraceHelper.cleanCommandPreview("Bash"), "")
        XCTAssertEqual(MiloProcessTraceHelper.cleanCommandPreview("Bash timeout 20 ssh macbook-pro"), "timeout 20 ssh macbook-pro")
        XCTAssertEqual(MiloProcessTraceHelper.cleanCommandPreview("bash qa/scripts/run_qa_suite.sh"), "bash qa/scripts/run_qa_suite.sh")

        var steps: [BotProcessStep] = [
            BotProcessStep(
                title: "调用工具 · Bash",
                command: "ls -la",
                durationLabel: "运行中",
                outputLog: "",
                uid: "u_sh",
                status: "running",
                toolKind: "shell",
                toolName: "Bash"
            )
        ]
        AppStore.upsertProcessStep(
            &steps,
            step: BotProcessStep(
                title: "",
                command: "",
                durationLabel: "已完成",
                outputLog: "ok",
                uid: "u_sh",
                status: "completed",
                toolKind: "tool"
            )
        )
        XCTAssertEqual(steps[0].toolKind, "shell")

        let legacyCorrupted = BotProcessStep(
            title: "调用工具 · Read",
            command: "",
            durationLabel: "已完成",
            outputLog: "",
            uid: "u_rd",
            status: "completed",
            toolKind: "tool"
        )
        XCTAssertEqual(MiloProcessTraceHelper.effectiveToolKind(legacyCorrupted), "read")

        let heredoc = (["python3 << 'EOF'"] + (1...20).map { "print(\($0))" } + ["EOF"]).joined(separator: "\n")
        let heredocStep = BotProcessStep(
            title: heredoc,
            command: heredoc,
            durationLabel: "运行中",
            outputLog: "",
            uid: "hd_mac",
            status: "running",
            toolKind: "shell"
        )
        let resolved = MiloProcessTraceHelper.actionTitle(for: heredocStep)
        XCTAssertEqual(resolved, "python3 << 'EOF'")
        XCTAssertFalse(resolved.contains("\n"))
    }

    func testDesktopAccordionMathAndZeroSnapDisclosureInvariants() throws {
        // 1. Sub-point Retina pixel alignment (@2x = 0.5pt steps) & exact endpoints
        XCTAssertEqual(MiloAccordionMath.pixelAlignedHeight(naturalHeight: 200, fraction: 0, displayScale: 2), 0)
        XCTAssertEqual(MiloAccordionMath.pixelAlignedHeight(naturalHeight: 200, fraction: 1, displayScale: 2), 200)
        XCTAssertEqual(MiloAccordionMath.pixelAlignedHeight(naturalHeight: 100, fraction: 0.505, displayScale: 2), 50.5, accuracy: 0.001)
        XCTAssertEqual(MiloAccordionMath.contentOffsetY(for: 0, maxTravel: 6, displayScale: 2), 0)
        XCTAssertEqual(MiloAccordionMath.contentOffsetY(for: 1, maxTravel: 6, displayScale: 2), 0)
        XCTAssertLessThan(MiloAccordionMath.contentOffsetY(for: 0.2, maxTravel: 6, displayScale: 2), -3.0)

        // 2. Source gates verifying smooth accordion reveal on Chat, Bot, and Inline tool cards
        let pkgRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let sharedSrc = try String(contentsOf: pkgRoot.appendingPathComponent("Sources/MiloCore/Views/Components/SharedControls.swift"), encoding: .utf8)
        let chatSrc = try String(contentsOf: pkgRoot.appendingPathComponent("Sources/MiloCore/Views/Chat/ChatWorkspaceView.swift"), encoding: .utf8)
        let botSrc = try String(contentsOf: pkgRoot.appendingPathComponent("Sources/MiloCore/Views/Bot/BotWorkspaceView.swift"), encoding: .utf8)

        XCTAssertTrue(sharedSrc.contains("MiloDesktopAccordionRevealLayout: Layout, Animatable"))
        XCTAssertTrue(sharedSrc.contains("completionCriteria: .removed"))
        XCTAssertTrue(sharedSrc.contains("accordionContentRevision("))
        XCTAssertTrue(sharedSrc.contains("needsReconcileOnAppear"))
        XCTAssertTrue(chatSrc.contains("MiloAccordionReveal(isExpanded: effectiveExpanded"))
        XCTAssertTrue(chatSrc.contains("accordionContentRevision("))
        XCTAssertTrue(botSrc.contains("MiloAccordionReveal(isExpanded: bubble.isProcessExpanded"))
        XCTAssertTrue(botSrc.contains("accordionContentRevision("))

        // 3. Content revision invalidates cached accordion height when step status/output/live flips at constant count
        let runningStep = BotProcessStep(
            title: "终端命令",
            command: "python3 train.py",
            durationLabel: "运行中",
            outputLog: "",
            uid: "sh_rev_1",
            status: "running",
            toolKind: "shell",
            durationMs: 0
        )
        let completedStep = BotProcessStep(
            title: "终端命令",
            command: "python3 train.py",
            durationLabel: "2.1s",
            outputLog: "epoch 1/1 done\nloss=0.04",
            uid: "sh_rev_1",
            status: "completed",
            toolKind: "shell",
            durationMs: 2100
        )
        let revLive = MiloProcessTraceHelper.accordionContentRevision(steps: [runningStep], isLive: true)
        let revSameCountDone = MiloProcessTraceHelper.accordionContentRevision(steps: [completedStep], isLive: true)
        let revSettled = MiloProcessTraceHelper.accordionContentRevision(steps: [completedStep], isLive: false)
        XCTAssertNotEqual(revLive, revSameCountDone)
        XCTAssertNotEqual(revSameCountDone, revSettled)
    }

    func testExpandableStepOutputAndFullExecutionLogReportParity() {
        XCTAssertFalse(MiloExpandableStepOutputView.isTruncatedInline("line1\nline2\nline3"))
        XCTAssertTrue(MiloExpandableStepOutputView.isTruncatedInline("line1\nline2\nline3\nline4"))
        XCTAssertTrue(MiloExpandableStepOutputView.isTruncatedInline(String(repeating: "x", count: 220)))

        let longOut = (1...25).map { "12-24 10:14:\(String(format: "%02d", $0)) charge=\(6100 + $0)" }.joined(separator: "\n")
        let step = BotProcessStep(
            title: "终端命令执行",
            command: "adb shell dumpsys batterystats",
            durationLabel: "1.8s",
            outputLog: longOut,
            uid: "sh_adb_1",
            status: "completed",
            toolKind: "shell",
            durationMs: 1800
        )
        let report = MiloExecutionLogPopoverButton.buildFullLogReport(steps: [step], thinkingText: "核对电池日志完整记录")
        XCTAssertTrue(report.contains("核对电池日志完整记录"))
        XCTAssertTrue(report.contains("$ adb shell dumpsys batterystats"))
        XCTAssertTrue(report.contains("charge=6125"))
    }
}
