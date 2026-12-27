import AppKit
import Foundation
import SwiftUI
import XCTest
@testable import MiloCore

@MainActor
final class PerformanceOptimizationTests: XCTestCase {

    // MARK: - 1. MiloPalette Equatable & Cached Resolution

    func testMiloPaletteEquatableAndCachedResolution() {
        let lightA = MiloPalette.resolve(isDark: false, preset: .OBSIDIAN)
        let lightB = MiloPalette.resolve(isDark: false, preset: .OBSIDIAN)
        let darkObsidian = MiloPalette.resolve(isDark: true, preset: .OBSIDIAN)
        let lightBlue = MiloPalette.resolve(isDark: false, preset: .OCEAN_BLUE)
        let custom1 = MiloPalette.resolve(isDark: true, preset: .CUSTOM, customHex: "#2563EB")
        let custom2 = MiloPalette.resolve(isDark: true, preset: .CUSTOM, customHex: "#2563EB")
        let custom3 = MiloPalette.resolve(isDark: true, preset: .CUSTOM, customHex: "#D97706")

        XCTAssertEqual(lightA, lightB)
        XCTAssertNotEqual(lightA, darkObsidian)
        XCTAssertNotEqual(lightA, lightBlue)
        XCTAssertEqual(custom1, custom2)
        XCTAssertNotEqual(custom1, custom3)

        // Verify AppStore keeps derived resolvedPalette / resolvedIsDark / resolvedLanguage synchronized.
        let store = AppStore(inMemory: true)
        store.setThemeMode(.DARK)
        XCTAssertTrue(store.resolvedIsDark)
        XCTAssertEqual(store.resolvedPalette, MiloPalette.resolve(isDark: true, preset: store.state.themeColorPreset, customHex: store.state.customThemeColorHex))

        store.setThemeMode(.LIGHT)
        XCTAssertFalse(store.resolvedIsDark)
        XCTAssertEqual(store.resolvedPalette, MiloPalette.resolve(isDark: false, preset: store.state.themeColorPreset, customHex: store.state.customThemeColorHex))
    }

    // MARK: - 2. autolinkBareURLs UTF-8 Fast-Path & Cached containsLinks Parity

    func testAutolinkBareURLsUTF8FastPathAndEdgeCases() {
        // Fast-path: no "://", no "www." -> returns exact string unchanged.
        let plain = "这是一段普通中文与 English 文本，没有链接、只有标点 (test) 和 `code`。"
        XCTAssertEqual(autolinkBareURLs(plain), plain)

        // Bare http, https, and www links.
        XCTAssertEqual(
            autolinkBareURLs("Visit https://example.com/docs/v2 now."),
            "Visit [https://example.com/docs/v2](https://example.com/docs/v2) now."
        )
        XCTAssertEqual(
            autolinkBareURLs("Local http://localhost:8080/api?a=1&b=2!"),
            "Local [http://localhost:8080/api?a=1&b=2](http://localhost:8080/api?a=1&b=2)!"
        )
        XCTAssertEqual(
            autolinkBareURLs("See www.example.org/guide, please."),
            "See [www.example.org/guide](https://www.example.org/guide), please."
        )

        // Balanced parentheses vs trailing unmatched closing paren.
        XCTAssertEqual(
            autolinkBareURLs("Wiki (https://en.wikipedia.org/wiki/Swift_(programming_language)) ok"),
            "Wiki ([https://en.wikipedia.org/wiki/Swift_(programming_language)](https://en.wikipedia.org/wiki/Swift_(programming_language))) ok"
        )

        // Existing Markdown links and inline code spans stay untouched; `<https://...>` autolinks normalize to explicit links.
        let existingMd = "Click [Milo](https://milo.dev) or <https://milo.dev/docs> or `https://milo.dev/code`."
        XCTAssertEqual(
            autolinkBareURLs(existingMd),
            "Click [Milo](https://milo.dev) or [https://milo.dev/docs](https://milo.dev/docs) or `https://milo.dev/code`."
        )

        // CJK / fullwidth punctuation boundary before URL + CJK characters right after URL must stop cleanly.
        XCTAssertEqual(
            autolinkBareURLs("访问：https://example.com/zh查看详情"),
            "访问：[https://example.com/zh](https://example.com/zh)查看详情"
        )
        // Letter immediately preceding URL must NOT autolink (matches original `!prev.isLetter` boundary).
        XCTAssertEqual(autolinkBareURLs("打开https://example.com/zh查看详情"), "打开https://example.com/zh查看详情")
        XCTAssertEqual(autolinkBareURLs("foohttps://example.com/zh"), "foohttps://example.com/zh")

        // Cached MiloMarkdownInspector.containsLinks parity across repeated calls.
        for _ in 0..<3 {
            XCTAssertFalse(MiloMarkdownInspector.containsLinks(plain))
            XCTAssertTrue(MiloMarkdownInspector.containsLinks("Visit https://example.com today"))
            XCTAssertTrue(MiloMarkdownInspector.containsLinks("Check [Docs](https://example.com)"))
            XCTAssertFalse(MiloMarkdownInspector.containsLinks("Code `https://example.com` only"))
            XCTAssertTrue(MiloMarkdownInspector.containsLinks("Site www.swift.org works"))
        }
    }

    // MARK: - 3. MiloVirtualizedScrollView >128-Row Prewarm Termination & Height Cache Preservation

    func testVirtualizedScrollViewOver128RowsPrewarmTerminatesAndPreservesHeightCache() throws {
        let scope = "perf_test_over128_\(UUID().uuidString)"
        let rowCount = 160 // > maxCachedHostCount (128)
        let items: [MiloVirtualRowItem] = (0..<rowCount).map { idx in
            let text = "Row \(idx): verifying prewarm termination past 128 rows without 8ms spin."
            return MiloVirtualRowItem(
                id: "row_\(idx)",
                revisionKey: idx,
                estimatedHeight: 54,
                canRasterizeWhileScrolling: true,
                prefersImageRenderer: true
            ) {
                AnyView(
                    Text(text)
                        .font(.system(size: MiloTypography.base))
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, 8)
                )
            }
        }

        let palette = MiloPalette.forDark(true)
        let scroll = MiloVirtualizedScrollView(
            scopeKey: scope,
            items: items,
            maxContentWidth: 760,
            horizontalPadding: 20,
            topPadding: 16,
            bottomPadding: 16,
            rowSpacing: 10
        )
        .frame(width: 820, height: 640)
        .environment(\.miloPalette, palette)
        .preferredColorScheme(.dark)

        let host = NSHostingView(rootView: scroll)
        host.frame = NSRect(x: 0, y: 0, width: 820, height: 640)
        let win = NSWindow(
            contentRect: NSRect(x: -10000, y: -10000, width: 820, height: 640),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        win.isReleasedWhenClosed = false
        defer {
            win.contentView = nil
            win.orderOut(nil)
        }
        win.contentView = host
        host.layoutSubtreeIfNeeded()

        func findVirtualDoc(in view: NSView) -> MiloVirtualDocumentNSView? {
            if let doc = view as? MiloVirtualDocumentNSView { return doc }
            for sub in view.subviews {
                if let found = findVirtualDoc(in: sub) { return found }
            }
            return nil
        }

        let deadline = Date().addingTimeInterval(5.0)
        while Date() < deadline {
            RunLoop.main.run(until: Date().addingTimeInterval(0.015))
            if let doc = findVirtualDoc(in: host),
               doc.debugRowCount == rowCount,
               doc.debugWarmedRowCount == 128,
               !doc.debugIsPrewarmTimerActive {
                break
            }
        }

        let docView = try XCTUnwrap(findVirtualDoc(in: host))
        XCTAssertEqual(docView.debugRowCount, rowCount)
        XCTAssertEqual(docView.debugWarmedRowCount, 128, "Prewarm window must fill all 128 reachable rows")
        XCTAssertFalse(docView.debugIsPrewarmTimerActive, "Prewarm timer must terminate cleanly once the 128-row window is warm")

        // Re-triggering prewarm check must NOT resurrect an infinite 8ms timer spin.
        docView.debugTriggerPrewarmCheck()
        XCTAssertFalse(docView.debugIsPrewarmTimerActive, "Re-checking prewarm when 128-row window is warm must not restart timer")

        // Verify height cache is preserved (not wiped) when a mounted row emits .miloVirtualRowContentResized.
        let colWidth: CGFloat = max(120, min(760, 820 - 40))
        MiloVirtualRowHeightCache.shared.setHeight(99.5, scope: scope, rowId: "row_0", revisionKey: 0, width: colWidth)
        XCTAssertEqual(
            MiloVirtualRowHeightCache.shared.height(scope: scope, rowId: "row_0", revisionKey: 0, width: colWidth),
            99.5
        )
        NotificationCenter.default.post(name: .miloVirtualRowContentResized, object: nil)
        RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        let postHeight = MiloVirtualRowHeightCache.shared.height(scope: scope, rowId: "row_0", revisionKey: 0, width: colWidth)
        XCTAssertNotNil(postHeight, "remeasureMountedLiveRows must preserve/update cached row heights instead of wiping MiloVirtualRowHeightCache")

        // Exercise streaming tail fast-path (same row IDs & count, only tail revisionKey/text updated).
        var updatedItems = items
        let lastIdx = rowCount - 1
        updatedItems[lastIdx] = MiloVirtualRowItem(
            id: "row_\(lastIdx)",
            revisionKey: 99_999,
            estimatedHeight: 80,
            canRasterizeWhileScrolling: false,
            prefersImageRenderer: false
        ) {
            AnyView(
                Text("Streaming tail line 1\nStreaming tail line 2\nStreaming tail line 3")
                    .font(.system(size: MiloTypography.base))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, 8)
            )
        }
        host.rootView = MiloVirtualizedScrollView(
            scopeKey: scope,
            items: updatedItems,
            maxContentWidth: 760,
            horizontalPadding: 20,
            topPadding: 16,
            bottomPadding: 16,
            rowSpacing: 10
        )
        .frame(width: 820, height: 640)
        .environment(\.miloPalette, palette)
        .preferredColorScheme(.dark)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.03))
        XCTAssertEqual(docView.debugRowCount, rowCount)
        XCTAssertGreaterThan(docView.frame.height, 4_000)
    }

    // MARK: - 4. NativeComputeKernel Zero-Copy Token Estimation & Per-Message Memoization

    func testNativeComputeKernelZeroCopyTokensAndContextMemoization() {
        XCTAssertEqual(NativeComputeKernel.estimateTokens(""), 0)
        XCTAssertGreaterThan(NativeComputeKernel.estimateTokens("Hello world, Swift 6!"), 0)
        XCTAssertGreaterThan(NativeComputeKernel.estimateTokens("你好世界，这是一个性能回归测试。"), 5)
        XCTAssertGreaterThan(NativeComputeKernel.estimateTokens("🚀🔥✨ emoji test"), 2)

        // Bridged NSString can exercise non-contiguous UTF-8 storage fallback; must match native String exactly.
        let sample = "Swift 6 zero-copy UTF-8 token counting · 中文与 ASCII 混合验证 12345"
        let bridged = (NSString(string: sample) as String)
        XCTAssertEqual(
            NativeComputeKernel.estimateTokens(sample),
            NativeComputeKernel.estimateTokens(bridged)
        )

        // Verify per-message token memoization in AppStore.computeActiveContextBreakdown stays exact across streaming updates.
        let store = AppStore(inMemory: true)
        let session = store.openOrReuseBlankStandaloneSession()
        let sid = session.id

        let m1 = ChatMessage(id: "tok_m1", isUser: true, text: String(repeating: "Alpha beta gamma. ", count: 20), timestamp: "10:00")
        let m2 = ChatMessage(id: "tok_m2", isUser: false, text: "Initial reply chunk.", timestamp: "10:00")
        if let idx = store.state.sessions.firstIndex(where: { $0.id == sid }) {
            store.state.sessions[idx].messages = [m1, m2]
        }

        let b1 = store.computeActiveContextBreakdown(draftText: "", stagedAttachmentCount: 0, targetSessionId: sid)
        let b2 = store.computeActiveContextBreakdown(draftText: "", stagedAttachmentCount: 0, targetSessionId: sid)
        XCTAssertEqual(b1.historyTokens, b2.historyTokens)
        XCTAssertGreaterThan(b1.historyTokens, 20)

        // Mutate only the tail message (simulating streaming) -> historyTokens MUST increase cleanly.
        if let idx = store.state.sessions.firstIndex(where: { $0.id == sid }) {
            store.state.sessions[idx].messages[1].text += String(repeating: " Extra streamed tokens for memo invalidation.", count: 15)
        }
        let b3 = store.computeActiveContextBreakdown(draftText: "", stagedAttachmentCount: 0, targetSessionId: sid)
        XCTAssertGreaterThan(b3.historyTokens, b2.historyTokens)

        // Compare against a fresh uncached AppStore with identical messages to prove exact cache parity.
        let freshStore = AppStore(inMemory: true)
        let freshSess = freshStore.openOrReuseBlankStandaloneSession()
        if let src = store.state.sessions.first(where: { $0.id == sid }),
           let dstIdx = freshStore.state.sessions.firstIndex(where: { $0.id == freshSess.id }) {
            freshStore.state.sessions[dstIdx].messages = src.messages
            freshStore.state.sessions[dstIdx].modelName = src.modelName
            freshStore.state.sessions[dstIdx].providerName = src.providerName
        }
        let bFresh = freshStore.computeActiveContextBreakdown(draftText: "", stagedAttachmentCount: 0, targetSessionId: freshSess.id)
        XCTAssertEqual(b3.historyTokens, bFresh.historyTokens)
        XCTAssertEqual(b3.usedTokens, bFresh.usedTokens)
    }

    // MARK: - 5. O(M) sanitizeSessionReplayDuplicates Parity & Scale

    func testSanitizeSessionReplayDuplicatesLinearTimeParityAndScale() {
        let th1 = String(repeating: "分析核心架构与并发安全边界条件，梳理状态同步链路。", count: 3)
        let th2 = String(repeating: "第二轮检查存储层与虚拟列表重放去重逻辑。", count: 3)
        let th3 = String(repeating: "第三轮验证最终回归测试与性能门禁。", count: 3)
        let ans1 = String(repeating: "第一轮完整回复内容。", count: 4)
        let ans2 = String(repeating: "第二轮增量回复内容。", count: 4)
        let ans3 = String(repeating: "第三轮最终回复内容。", count: 4)

        // Chained whitespace-separated replay + global UID overlap + run-local step preservation.
        var sess = ChatSession(
            id: "sess_linear_replay",
            title: "Linear Replay Parity",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Gemini 4 Neon",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(id: "u1", isUser: true, text: "Q1", timestamp: "10:00"),
                ChatMessage(
                    id: "a1",
                    isUser: false,
                    text: ans1,
                    timestamp: "10:00",
                    thinkingText: th1,
                    processSteps: [
                        BotProcessStep(title: "Read", command: "read A", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "global_step_1"),
                        BotProcessStep(title: "Run", command: "ls", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "call_0"),
                    ]
                ),
                ChatMessage(id: "u2", isUser: true, text: "Q2", timestamp: "10:01"),
                ChatMessage(
                    id: "a2",
                    isUser: false,
                    text: ans1 + "\n\n" + ans2,
                    timestamp: "10:01",
                    thinkingText: th1 + "\n" + th2,
                    processSteps: [
                        BotProcessStep(title: "Read", command: "read A", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "global_step_1"),
                        BotProcessStep(title: "Edit", command: "edit B", durationLabel: "0.2s", outputLog: "ok", isWarning: false, uid: "global_step_2"),
                        BotProcessStep(title: "Run", command: "swift test", durationLabel: "0.2s", outputLog: "ok", isWarning: false, uid: "call_0"),
                    ]
                ),
                ChatMessage(id: "u3", isUser: true, text: "Q3", timestamp: "10:02"),
                ChatMessage(
                    id: "a3",
                    isUser: false,
                    text: ans1 + "\n\n" + ans2 + "\n" + ans3,
                    timestamp: "10:02",
                    thinkingText: th1 + "\n" + th2 + " " + th3,
                    processSteps: [
                        BotProcessStep(title: "Read", command: "read A", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "global_step_1"),
                        BotProcessStep(title: "Edit", command: "edit B", durationLabel: "0.2s", outputLog: "ok", isWarning: false, uid: "global_step_2"),
                        BotProcessStep(title: "Verify", command: "verify C", durationLabel: "0.3s", outputLog: "ok", isWarning: false, uid: "global_step_3"),
                    ]
                ),
            ],
            providerName: "Antigravity",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )

        AppStore.sanitizeSessionReplayDuplicates(&sess)
        XCTAssertEqual(sess.messages[1].text, ans1)
        XCTAssertEqual(sess.messages[3].text, ans2)
        XCTAssertEqual(sess.messages[5].text, ans3)
        XCTAssertEqual(sess.messages[1].thinkingText, th1)
        XCTAssertEqual(sess.messages[3].thinkingText, th2)
        XCTAssertEqual(sess.messages[5].thinkingText, th3)
        XCTAssertEqual(sess.messages[3].processSteps.compactMap(\.uid), ["global_step_2", "call_0"])
        XCTAssertEqual(sess.messages[5].processSteps.compactMap(\.uid), ["global_step_3"])

        // Scale sanity check: 240 messages (120 turns) must complete in well under 100ms in O(M).
        var bigMessages: [ChatMessage] = []
        bigMessages.reserveCapacity(240)
        for i in 0..<120 {
            bigMessages.append(ChatMessage(id: "bu_\(i)", isUser: true, text: "Turn \(i)", timestamp: "10:00"))
            let uniqueThought = String(repeating: "Turn \(i) unique reasoning segment content here. ", count: 3)
            let uniqueAnswer = String(repeating: "Turn \(i) answer payload for linear scaling test. ", count: 3)
            bigMessages.append(
                ChatMessage(
                    id: "ba_\(i)",
                    isUser: false,
                    text: uniqueAnswer,
                    timestamp: "10:00",
                    thinkingText: uniqueThought,
                    processSteps: [
                        BotProcessStep(title: "Step \(i)", command: "cmd \(i)", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "g_\(i)")
                    ]
                )
            )
        }
        var bigSess = sess
        bigSess.id = "sess_linear_big"
        bigSess.messages = bigMessages
        let t0 = CFAbsoluteTimeGetCurrent()
        AppStore.sanitizeSessionReplayDuplicates(&bigSess)
        let elapsedMs = (CFAbsoluteTimeGetCurrent() - t0) * 1000.0
        XCTAssertLessThan(elapsedMs, 100.0, "O(M) sanitizeSessionReplayDuplicates on 240 messages must stay fast (got \(elapsedMs)ms)")
        XCTAssertEqual(bigSess.messages.count, 240)
    }

    // MARK: - 6. Timeline Single-Cursor, MiloL10n ASCII Fast-Path, BotTimeFormat & Batched Delta Commit

    func testTimelineSingleCursorAndAuxiliaryPerfInvariants() throws {
        // O(L) single-cursor buildTimelineSegments with Unicode/emoji, whitespace gaps, and clamped offsets.
        let text = "   你好🚀世界   后续正文内容结束"
        let steps = [
            BotProcessStep(title: "Init", command: "init", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "s0", afterTextOffset: 0),
            BotProcessStep(title: "Search", command: "rg", durationLabel: "0.2s", outputLog: "", isWarning: false, uid: "s1", afterTextOffset: 5),
            BotProcessStep(title: "WhitespaceGap", command: "ls", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "s2", afterTextOffset: 8),
            BotProcessStep(title: "Clamped", command: "done", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "s3", afterTextOffset: 9999),
        ]
        let plan = MiloProcessTraceHelper.buildTimelineSegments(msgId: "m_tl", text: text, steps: steps)
        XCTAssertTrue(plan.hasInlineTools)
        XCTAssertEqual(plan.legacyTopSteps.map(\.uid), ["s0"])
        XCTAssertEqual(plan.segments.count, 4) // md_0 ("你好🚀世界"), tg_1 ([s1, s2]), md_1 ("后续正文内容结束"), tg_2 ([s3])
        if case .textChunk(_, let firstChunk) = plan.segments[0] {
            XCTAssertEqual(firstChunk, "你好🚀世界")
        } else {
            XCTFail("Expected leading text chunk after leading tool absorbed")
        }
        if case .toolGroup(_, let midGroup) = plan.segments[1] {
            XCTAssertEqual(midGroup.map(\.uid), ["s1", "s2"])
        } else {
            XCTFail("Expected merged whitespace-gap tool group")
        }
        if case .textChunk(_, let secondChunk) = plan.segments[2] {
            XCTAssertEqual(secondChunk, "后续正文内容结束")
        } else {
            XCTFail("Expected second text chunk")
        }

        // MiloL10n ASCII fast-path returns pure ASCII unchanged while localizing CJK in English mode.
        let prevLang = MiloL10n.current
        defer { MiloL10n.setCurrent(prevLang) }
        MiloL10n.setCurrent(.en)
        let asciiStr = "Plain ASCII title 12345 (no CJK)"
        XCTAssertEqual(MiloL10n.localize(asciiStr), asciiStr)
        XCTAssertEqual(MiloL10n.localize("今天"), "Today")

        // BotTimeFormat cached formatter + updatedAtMs short-circuit.
        let isoMs = BotTimeFormat.parseRawTimestampMs("2026-12-04T10:30:00Z")
        XCTAssertGreaterThan(isoMs, 1_700_000_000_000)
        XCTAssertEqual(BotTimeFormat.parseRawTimestampMs("2026-12-04T10:30:00Z"), isoMs)
        XCTAssertEqual(BotTimeFormat.parseRawTimestampMs("刚刚"), 0)

        let validRecentMs = Int64(Date().timeIntervalSince1970 * 1000) - 60_000
        let convData = Data(#"{"id":"bc_short","botId":"bot_1","title":"Test","updatedAtMs":\#(validRecentMs)}"#.utf8)
        let convWithValidUpdatedAt = try JSONDecoder().decode(BotConversation.self, from: convData)
        XCTAssertEqual(BotTimeFormat.resolveBotConversationUpdatedAtMs(convWithValidUpdatedAt), validRecentMs)

        // Batched applyRemoteDeltas updates streaming chunks cleanly in a single pass.
        let store = AppStore(inMemory: true)
        let session = store.openOrReuseBlankStandaloneSession()
        if let idx = store.state.sessions.firstIndex(where: { $0.id == session.id }) {
            store.state.sessions[idx].messages = [
                ChatMessage(id: "u_batch", isUser: true, text: "Ping", timestamp: "10:00"),
                ChatMessage(id: "a_batch", isUser: false, text: "", timestamp: "10:00"),
            ]
            store.state.sessions[idx].isRunning = true
            store.state.sessions[idx].activeMessageId = "a_batch"
        }
        let rawPatches: [[String: Any]] = [
            ["rev": 1001, "kind": "messageChunk", "sessionId": session.id, "messageId": "a_batch", "textAppend": "Hello "],
            ["rev": 1002, "kind": "messageChunk", "sessionId": session.id, "messageId": "a_batch", "textAppend": "batched "],
            ["rev": 1003, "kind": "messageChunk", "sessionId": session.id, "messageId": "a_batch", "textAppend": "world!"],
        ]
        let decodedPatches: [WireDeltaPatch] = try rawPatches.map { dict in
            let data = try JSONSerialization.data(withJSONObject: dict)
            return try JSONDecoder().decode(WireDeltaPatch.self, from: data)
        }
        store.applyRemoteDeltas(decodedPatches)
        let updatedText = store.state.sessions.first(where: { $0.id == session.id })?.messages.last?.text
        XCTAssertEqual(updatedText, "Hello batched world!")
    }

    func testZeroBase64BinaryBrowserFrameEventPreservesRawJpegPayload() throws {
        let metaJson = Data(#"{"sessionId":"bot_5","seq":42,"width":390,"height":760,"viewportWidth":390,"viewportHeight":760,"viewportMode":"MOBILE","controlMode":"USER","pageUrl":"https://app.monid.ai/access/api-keys"}"#.utf8)
        var ev = try JSONDecoder().decode(WireBrowserFrameEvent.self, from: metaJson)
        let rawJpeg = Data([0xFF, 0xD8, 0xFF, 0xE0, 0xAA, 0xBB, 0xFF, 0xD9])
        ev.rawJpegData = rawJpeg
        XCTAssertEqual(ev.sessionId, "bot_5")
        XCTAssertEqual(ev.seq, 42)
        XCTAssertNil(ev.data)
        XCTAssertEqual(ev.rawJpegData, rawJpeg)
    }

    func testRunaway390KBUnclosedGroundingURLAndSingleLineVirtualChunkingStayBounded() {
        let runawayLoop = String(repeating: "FnB", count: 131_000)
        let corrupted = "参考来源：[Alpha](https://example.com/report) ｜ [TIKR](https://vertexaisearch.cloud.google.com/grounding-api-redirect/AUZIYQGFLG-"
            + runawayLoop
            + "\n\n截至台北时间 **2026-12-23 21:18**，核心指标保持稳健。"

        let autolinked = autolinkBareURLs(corrupted)
        XCTAssertFalse(autolinked.contains("FnBFnBFnB"))
        XCTAssertTrue(autolinked.contains("[Alpha](https://example.com/report)"))
        XCTAssertTrue(autolinked.contains("TIKR"))

        let unbroken30k = String(repeating: "天地玄黄宇宙洪荒日月盈昃", count: 2_500)
        let virtualChunks = MiloMarkdownInspector.splitLongMarkdownForVirtualization(unbroken30k)
        XCTAssertGreaterThanOrEqual(virtualChunks.count, 25)
        for chunk in virtualChunks {
            XCTAssertLessThanOrEqual(chunk.count, 1_150)
        }

        let store = AppStore(inMemory: true)
        let bubble = BotChatBubble(
            id: "ba_mac_runaway",
            isFromUser: false,
            text: corrupted,
            timestamp: "21:18"
        )
        let preview = store.botBubblePreviewText(bubble, maxChars: 240)
        XCTAssertLessThanOrEqual(preview.count, 240)
        XCTAssertFalse(preview.contains("FnBFnBFnB"))
    }
}
