import CMiloNative
import CoreGraphics
import Foundation
@testable import MiloCore
import SwiftUI
import XCTest

final class MiloTests: XCTestCase {

    @MainActor
    func testInitialSeedStateParity() {
        let store = AppStore(inMemory: true)
        XCTAssertEqual(store.state.dockItems.count, 3)
        XCTAssertEqual(store.state.projects.count, 3)
        XCTAssertEqual(store.state.sessions.count, 14)
        XCTAssertEqual(store.state.bots.count, 8)
        XCTAssertEqual(store.state.botConversations.count, 8)
        XCTAssertEqual(store.state.miniPrograms.count, 8)
        XCTAssertEqual(store.state.plugins.count, 9)
        XCTAssertEqual(store.state.scheduledTasks.count, 3)
        XCTAssertEqual(store.state.connectedDevices.count, 3)
        XCTAssertEqual(store.state.providerSubscriptions.count, 4)
    }

    @MainActor
    func testChatSendPlanMultiAgentSubagentsDetachAndArchive() {
        let store = AppStore(inMemory: true)
        let session = store.createSession(projectId: nil, title: "性能测试")
        XCTAssertEqual(store.activeSession()?.id, session.id)

        // Execute /plan with argument
        let planRes = store.executeSlashCommand("/plan 重构桌面三栏状态流", targetSessionId: session.id)
        XCTAssertEqual(planRes?.commandId, .PLAN)
        store.flushPendingSimulatedReplies()

        let afterPlan = store.state.sessions.first { $0.id == session.id }!
        XCTAssertTrue(afterPlan.planMode)
        XCTAssertEqual(afterPlan.messages.count, 2)
        XCTAssertTrue(afterPlan.messages.last?.text.contains("计划模式") ?? false)

        // Ordinary essay/discussion mentioning collaboration/parallel/multi-model keywords must NOT spawn subagents
        store.sendChatMessage("这是一篇关于并行协同、分工与多模型交叉评审的想法，不要开多agent，请直接点评", targetSessionId: session.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.subagentsForParent(session.id).count, 0)

        // Trigger /agents multi-agent spawn explicitly and ensure it does not leak to a fresh session
        let agentsRes = store.executeSlashCommand("/agents 并行排查字体渲染与并发瓶颈", targetSessionId: session.id)
        XCTAssertEqual(agentsRes?.commandId, .AGENTS)
        store.flushPendingSimulatedReplies()

        let subs = store.subagentsForParent(session.id)
        XCTAssertEqual(subs.count, 3)

        let freshSession = store.createSession(projectId: nil, title: "新建普通会话")
        XCTAssertFalse(freshSession.multiAgentMode)
        store.selectSession(session.id)

        // Detach one subagent into top-level session
        XCTAssertTrue(store.detachSubagent(subs[1].id))
        XCTAssertEqual(store.subagentsForParent(session.id).count, 2)

        // Archive finished remaining subagents
        let archivedCount = store.archiveFinishedSubagents(parentSessionId: session.id)
        XCTAssertEqual(archivedCount, 2)
        XCTAssertEqual(store.subagentsForParent(session.id).count, 0)
    }

    @MainActor
    func testForkSessionAndContextCompact() {
        let store = AppStore(inMemory: true)
        let source = store.state.sessions.first { $0.id == "sess_1" }!
        let forkSame = store.forkSessionFromMessage(
            sourceSessionId: source.id,
            upToMessageId: source.messages.first?.id,
            targetProjectId: source.projectId
        )
        XCTAssertEqual(forkSame.projectId, source.projectId)
        XCTAssertEqual(forkSame.messages.count, 1)

        let forkNew = store.forkSessionToNewProject(
            sourceSessionId: source.id,
            upToMessageId: nil,
            newProjectName: "desktop-perf-fork"
        )
        XCTAssertEqual(forkNew.project.name, "desktop-perf-fork")
        XCTAssertEqual(forkNew.session.projectId, forkNew.project.id)

        let saved = store.compactActiveSessionContext(sessionId: source.id)
        XCTAssertGreaterThan(saved, 0)
    }

    @MainActor
    func testProjectInlineChatAndScheduledTaskExecution() {
        let store = AppStore(inMemory: true)
        let created = store.startNewChatInProject("proj_nexus", firstMessageText: "检查 Swift 6 并发警告")
        store.flushPendingSimulatedReplies()
        XCTAssertNotNil(created)
        let reloaded = store.state.sessions.first { $0.id == created!.id }!
        XCTAssertEqual(reloaded.projectId, "proj_nexus")
        XCTAssertEqual(reloaded.messages.count, 2)

        let task = store.createScheduledTask(
            title: "编译回归巡检",
            prompt: "运行 swift test 并输出失败用例",
            cadence: .DAILY,
            timeLabel: "08:30",
            targetSessionId: reloaded.id
        )
        let runSess = store.runScheduledTaskNow(task.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(runSess?.id, reloaded.id)
        let refreshedSess = store.state.sessions.first { $0.id == reloaded.id }!
        XCTAssertEqual(refreshedSess.messages.count, 4)
    }

    @MainActor
    func testBotWorkflowsApprovalsQuestionsTakeoverTicketsSideChatMemoryAndGroupModes() {
        let store = AppStore(inMemory: true)

        // Approval
        XCTAssertTrue(store.resolveBotApproval("bconv_git_pr", bubbleId: "bgit_1", approve: true))
        XCTAssertEqual(store.state.botConversations.first { $0.id == "bconv_git_pr" }?.runState, .IDLE)

        // Question
        XCTAssertTrue(store.answerBotQuestion("bconv_arch_perf", bubbleId: "bc3", option: "零过冲贴合 (damping 0.98)"))
        XCTAssertEqual(store.state.botConversations.first { $0.id == "bconv_arch_perf" }?.runState, .IDLE)

        // Takeover
        XCTAssertTrue(store.resolveBotTakeover("bconv_ops_nas", bubbleId: "bops_1"))
        XCTAssertEqual(store.state.botConversations.first { $0.id == "bconv_ops_nas" }?.runState, .IDLE)

        // Dispatcher ticket acceptance
        XCTAssertTrue(store.acceptDispatcherTicket("bconv_chief_main", ticketId: "tk_2"))
        XCTAssertEqual(
            store.state.botConversations.first { $0.id == "bconv_chief_main" }?.tickets.first { $0.id == "tk_2" }?.status,
            .DONE
        )

        // Side chat isolation + memory distillation
        let side = store.createBotSideChat("bconv_ui_design", title: "实验对比", soulPrompt: "只输出结论")
        XCTAssertNotNil(side)
        XCTAssertTrue(store.distillSideChatBubbleToMemory("bot_ui", rawText: "桌面端最小字号严格保持在 13pt 以上"))
        XCTAssertTrue(store.botById("bot_ui")?.memoryMarkdown.contains("13pt") ?? false)

        // Group 4 modes
        let group = store.createBotGroup(title: "测试协同群", memberBotIds: ["bot_arch", "bot_ui", "bot_git"], mode: .MENTION_ONLY)
        let beforeMention = store.activeBotMessages(group).count
        store.sendBotConversationMessage(group.id, text: "未点名记录一下")
        let afterUnmentioned = store.activeBotMessages(store.state.botConversations.first { $0.id == group.id }!).count
        XCTAssertEqual(afterUnmentioned, beforeMention + 1)

        store.setGroupDiscussionMode(group.id, mode: .ROUNDTABLE)
        store.sendBotConversationMessage(group.id, text: "圆桌讨论桌面端流畅度")
        let afterRoundtable = store.activeBotMessages(store.state.botConversations.first { $0.id == group.id }!).count
        // 1 user + 3 members + 1 consensus summary = +5
        XCTAssertEqual(afterRoundtable, afterUnmentioned + 5)

        // Multi-select merged forward
        let msgs = store.activeBotMessages(store.state.botConversations.first { $0.id == group.id }!)
        let forwardedTargets = store.forwardBotBubbles(
            sourceConversationId: group.id,
            bubbleIds: Array(msgs.prefix(2).map(\.id)),
            targetConversationIds: ["bconv_pm_spec"],
            merged: true,
            leaveMessage: "请收下会议纪要"
        )
        XCTAssertEqual(forwardedTargets, 1)
        let pmMsgs = store.state.botConversations.first { $0.id == "bconv_pm_spec" }!.messages
        XCTAssertNotNil(pmMsgs.dropLast().last?.forwardRecord)
    }

    @MainActor
    func testDockPinLimitAndSettings() {
        let store = AppStore(inMemory: true)
        XCTAssertEqual(store.state.dockItems.count, 3)

        // Pin 5 items -> reaches max 8 (3 core + 5 custom)
        for tile in store.state.pinnableTiles.prefix(5) {
            XCTAssertTrue(store.pinTileToDock(tile))
        }
        XCTAssertEqual(store.state.dockItems.count, SeedData.maxDockItems)

        // 6th custom item should be rejected cleanly
        XCTAssertFalse(store.pinTileToDock(store.state.pinnableTiles[5]))

        // Unpin works for custom item, refuses core item
        XCTAssertFalse(store.unpinDockItem(SeedData.coreChatId))
        XCTAssertTrue(store.unpinDockItem("dock_\(store.state.pinnableTiles[0].targetId)"))
        XCTAssertEqual(store.state.dockItems.count, SeedData.maxDockItems - 1)

        // Theme, plugins & quote injection
        store.toggleDarkMode()
        XCTAssertEqual(store.state.themeMode, .DARK)
        store.togglePlugin("pl_notion")
        XCTAssertTrue(store.state.plugins.first { $0.id == "pl_notion" }?.isEnabled ?? false)
        store.requestComposerQuote(target: .CHAT, text: "引用Diff")
        XCTAssertEqual(store.pendingComposerInject?.text, "引用Diff")
    }

    func testAll50BotAvatarsAndTextUtilities() {
        XCTAssertEqual(BotAvatarStyle.allCases.count, 50)
        XCTAssertEqual(SeedData.botAvatarStyles.count, 50)
        let uniqueStyles = Set(SeedData.botAvatarStyles.map(\.style))
        XCTAssertEqual(uniqueStyles.count, 50)

        XCTAssertEqual(PinyinIndexer.initialBucket("幕僚长"), "M")
        XCTAssertEqual(PinyinIndexer.initialBucket("视觉设计导师"), "S")
        XCTAssertEqual(PinyinIndexer.initialBucket("AlphaBot"), "A")
        XCTAssertGreaterThan(
            FuzzyMatcher.score(query: "opus", candidate: "Claude 4.6 Opus"),
            FuzzyMatcher.score(query: "opus", candidate: "output status")
        )
    }

    @MainActor
    func testRootViewInstantiatesCleanlyAcrossModes() {
        let store = AppStore(inMemory: true)
        let root = MiloRootView(store: store)
        XCTAssertNotNil(root.body)

        store.selectDockItem(SeedData.coreBotId)
        XCTAssertEqual(store.state.activeDockId, SeedData.coreBotId)

        store.selectDockItem(SeedData.corePanelId)
        XCTAssertEqual(store.state.activeDockId, SeedData.corePanelId)
    }

    func testTypographyNoTinyTextGate() throws {
        // Static typography gate verifying "不要有那么多小字" across all Swift sources
        XCTAssertGreaterThanOrEqual(MiloTypography.xs, 13.0)
        XCTAssertGreaterThanOrEqual(MiloTypography.sm, 13.0)
        XCTAssertGreaterThanOrEqual(MiloTypography.base, 14.0)
        XCTAssertGreaterThanOrEqual(MiloTypography.mono, 13.0)
        XCTAssertGreaterThanOrEqual(MiloTypography.chat(.COMPACT), 13.0)

        let testFileURL = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFileURL.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let sourcesDir = desktopRoot.appendingPathComponent("Sources")

        let fm = FileManager.default
        guard let enumerator = fm.enumerator(at: sourcesDir, includingPropertiesForKeys: nil) else {
            XCTFail("Cannot enumerate Sources directory")
            return
        }

        let forbiddenFontStyles = [".caption2", ".caption", ".footnote"]
        let sizeRegex = try NSRegularExpression(pattern: #"\.system\(\s*size:\s*([0-9]+(?:\.[0-9]+)?)"#)

        for case let fileURL as URL in enumerator where fileURL.pathExtension == "swift" {
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            for forbidden in forbiddenFontStyles {
                XCTAssertFalse(
                    content.contains(forbidden),
                    "Forbidden small font style \(forbidden) found in \(fileURL.lastPathComponent)"
                )
            }
            let nsRange = NSRange(content.startIndex..<content.endIndex, in: content)
            for match in sizeRegex.matches(in: content, range: nsRange) {
                if let range = Range(match.range(at: 1), in: content),
                   let sizeVal = Double(content[range]) {
                    XCTAssertGreaterThanOrEqual(
                        sizeVal,
                        13.0,
                        "Font size \(sizeVal) < 13pt found in \(fileURL.lastPathComponent)"
                    )
                }
            }
        }
    }

    func testNoRawPlainButtonStyleGate() throws {
        // Ensure every interactive control uses .miloPlain / .miloRow with full-bounds hit testing
        let testFileURL = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFileURL.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let sourcesDir = desktopRoot.appendingPathComponent("Sources")

        guard let enumerator = FileManager.default.enumerator(at: sourcesDir, includingPropertiesForKeys: nil) else {
            XCTFail("Cannot enumerate Sources directory")
            return
        }

        for case let fileURL as URL in enumerator where fileURL.pathExtension == "swift" {
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            XCTAssertFalse(
                content.contains(".buttonStyle(.plain)"),
                "Raw .buttonStyle(.plain) found in \(fileURL.lastPathComponent); use .miloPlain or .miloRow for reliable hit testing"
            )
        }
    }

    @MainActor
    func testAppIconGenerationAndSessionHistory() throws {
        let png = try XCTUnwrap(MiloAppIcon.makePNGData(pixelSize: 512, includeSquircleBackground: true))
        XCTAssertGreaterThan(png.count, 500)
        // PNG magic bytes: 0x89 P N G
        XCTAssertEqual(Array(png.prefix(4)), [0x89, 0x50, 0x4E, 0x47])

        let darkPng = try XCTUnwrap(MiloAppIcon.makePNGData(pixelSize: 512, includeSquircleBackground: true, isDark: true))
        XCTAssertGreaterThan(darkPng.count, 500)
        XCTAssertNotEqual(png, darkPng, "Dark mode app icon must differ from light mode app icon")

        let store = AppStore(inMemory: true)
        let first = store.state.activeSessionId
        let created = store.createSession(projectId: nil, title: "历史导航测试")
        XCTAssertEqual(store.state.activeSessionId, created.id)
        XCTAssertTrue(store.canGoBackSession)

        store.goBackSession()
        XCTAssertEqual(store.state.activeSessionId, first)
        XCTAssertTrue(store.canGoForwardSession)

        store.goForwardSession()
        XCTAssertEqual(store.state.activeSessionId, created.id)
    }

    @MainActor
    func testAppIconEnlargedMarkDarkModeAndComposerBundle() throws {
        func luma(_ rep: NSBitmapImageRep, x: Int, y: Int) -> CGFloat {
            guard let c = rep.colorAt(x: x, y: y)?.usingColorSpace(.deviceRGB) else { return -1 }
            return 0.2126 * c.redComponent + 0.7152 * c.greenComponent + 0.0722 * c.blueComponent
        }
        func alpha(_ rep: NSBitmapImageRep, x: Int, y: Int) -> CGFloat {
            rep.colorAt(x: x, y: y)?.usingColorSpace(.deviceRGB)?.alphaComponent ?? -1
        }

        let lightImg = MiloAppIcon.makeFullBleedEmblemImage(pixelSize: 256, isDark: false)
        let lightRep = try XCTUnwrap(lightImg.representations.first as? NSBitmapImageRep)
        let darkImg = MiloAppIcon.makeFullBleedEmblemImage(pixelSize: 256, isDark: true)
        let darkRep = try XCTUnwrap(darkImg.representations.first as? NSBitmapImageRep)

        // Background above head (128, 25): bright porcelain in light mode, deep obsidian in dark mode
        XCTAssertGreaterThan(luma(lightRep, x: 128, y: 25), 0.90)
        XCTAssertLessThan(luma(darkRep, x: 128, y: 25), 0.18)

        // Owl body lower center (128, 179): obsidian in light mode, porcelain in dark mode
        XCTAssertLessThan(luma(lightRep, x: 128, y: 179), 0.18)
        XCTAssertGreaterThan(luma(darkRep, x: 128, y: 179), 0.80)

        // Left & right twin capsule eyes (106, 126) and (150, 126): white in light mode, dark obsidian in dark mode
        XCTAssertGreaterThan(luma(lightRep, x: 106, y: 126), 0.92)
        XCTAssertGreaterThan(luma(lightRep, x: 150, y: 126), 0.92)
        XCTAssertLessThan(luma(darkRep, x: 106, y: 126), 0.16)
        XCTAssertLessThan(luma(darkRep, x: 150, y: 126), 0.16)

        // Enlarged center silhouette span on 256x256 full-bleed mark layer: must span >= 72% of width
        let markLightPNG = try XCTUnwrap(MiloAppIcon.makeMarkLayerPNGData(pixelSize: 256, appearance: .light))
        let markLightRep = try XCTUnwrap(NSBitmapImageRep(data: markLightPNG))
        var minX = 256
        var maxX = -1
        for y in 0..<256 {
            for x in 0..<256 where alpha(markLightRep, x: x, y: y) > 0.5 {
                if x < minX { minX = x }
                if x > maxX { maxX = x }
            }
        }
        let widthRatio = CGFloat(maxX - minX + 1) / 256.0
        XCTAssertGreaterThan(widthRatio, 0.72, "Enlarged center owl silhouette should span >72% of squircle width")
        XCTAssertLessThan(widthRatio, 0.82, "Center owl silhouette must preserve clean breathing margin")

        // Tinted/Clear monochrome layer: opaque body, transparent eye cutouts, transparent corners
        let tintedPNG = try XCTUnwrap(MiloAppIcon.makeMarkLayerPNGData(pixelSize: 256, appearance: .tinted))
        let tintedRep = try XCTUnwrap(NSBitmapImageRep(data: tintedPNG))
        XCTAssertLessThan(alpha(tintedRep, x: 8, y: 8), 0.02)
        XCTAssertGreaterThan(alpha(tintedRep, x: 128, y: 179), 0.95)
        XCTAssertLessThan(alpha(tintedRep, x: 106, y: 126), 0.05, "Tinted icon eyes must be transparent cutouts")
        XCTAssertLessThan(alpha(tintedRep, x: 150, y: 126), 0.05, "Tinted icon eyes must be transparent cutouts")

        // Icon Composer .icon bundle export for macOS Liquid Glass Light/Dark/Tinted Assets.car
        let tmpBundle = FileManager.default.temporaryDirectory
            .appendingPathComponent("MiloAppIconTest-\(UUID().uuidString).icon", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tmpBundle) }
        try MiloAppIcon.exportIconComposerBundle(to: tmpBundle, pixelSize: 256)
        let manifestText = try String(contentsOf: tmpBundle.appendingPathComponent("icon.json"), encoding: .utf8)
        XCTAssertTrue(manifestText.contains("\"appearance\" : \"dark\"") || manifestText.contains("\"appearance\":\"dark\""))
        XCTAssertTrue(manifestText.contains("\"appearance\" : \"tinted\"") || manifestText.contains("\"appearance\":\"tinted\""))
        for file in ["milo-mark-light.png", "milo-mark-dark.png", "milo-mark-tinted.png"] {
            XCTAssertTrue(FileManager.default.fileExists(atPath: tmpBundle.appendingPathComponent("Assets/\(file)").path))
        }
    }

    @MainActor
    func testMobileIconParityAndNoSFSymbolLeakGate() throws {
        // 1. All 59 Android AppIcon cases from UiKit.kt must exist in MiloIcon and parse cleanly
        let expectedMobileIcons = [
            "CHAT", "BOT", "PANEL", "SIDEBAR", "NEW_CHAT", "SEND_UP", "PLUS", "SEARCH",
            "VOICE", "MIC", "FOLDER", "SPARKLE", "DRAWING", "CODE", "GLOBE", "PIN",
            "UNPIN", "MINI_PROGRAM", "PLUGIN", "BACK", "ARROW_LEFT", "MORE_DOTS",
            "MORE_VERTICAL", "CLOSE_CIRCLE", "THEME_TOGGLE", "CHECK", "CHEVRON_UP",
            "CHEVRON_DOWN", "CHEVRON_RIGHT", "UNLINK", "USERS", "COPY", "FORK", "EDIT",
            "FOLDER_INPUT", "FOLDER_OUTPUT", "ARCHIVE", "LOCK", "TRASH", "SHARE",
            "REPLY", "FORWARD", "MULTI_SELECT", "SELECT_TEXT", "STOP", "ZAP", "CLOCK",
            "PLAY", "PAUSE", "SETTINGS", "USAGE", "DEVICES", "IMAGE", "FILE", "VIDEO",
            "CAMERA", "PLAN", "CLOSE", "REFRESH"
        ]
        XCTAssertEqual(expectedMobileIcons.count, 59)
        for name in expectedMobileIcons {
            let icon = try XCTUnwrap(MiloIcon(rawValue: name), "Missing mobile icon \(name)")
            XCTAssertFalse(icon.svgPathData.isEmpty, "Empty SVG path for \(name)")
        }

        for icon in MiloIcon.allCases where icon != .MORE_DOTS && icon != .MORE_VERTICAL && icon != .STOP {
            let bounds = icon.path.boundingRect
            XCTAssertGreaterThan(bounds.width + bounds.height, 0, "Parsed path for \(icon) is empty")
            let cgBounds = icon.path.cgPath.boundingBoxOfPath
            XCTAssertGreaterThanOrEqual(cgBounds.minX, 1.5, "\(icon) minX (\(cgBounds.minX)) clips left stroke edge")
            XCTAssertGreaterThanOrEqual(cgBounds.minY, 1.5, "\(icon) minY (\(cgBounds.minY)) clips top stroke edge")
            XCTAssertLessThanOrEqual(cgBounds.maxX, 22.5, "\(icon) maxX (\(cgBounds.maxX)) clips right stroke edge")
            XCTAssertLessThanOrEqual(cgBounds.maxY, 22.5, "\(icon) maxY (\(cgBounds.maxY)) clips bottom stroke edge")
        }

        // 2. Every AppIconName in seed data maps 1:1 to its matching MiloIcon (especially BOT -> .BOT, never '@')
        for appIconName in AppIconName.allCases {
            XCTAssertEqual(appIconName.miloIcon.rawValue, appIconName.rawValue)
        }
        let store = AppStore(inMemory: true)
        XCTAssertEqual(store.state.dockItems.first { $0.id == SeedData.coreChatId }?.icon.miloIcon, .CHAT)
        XCTAssertEqual(store.state.dockItems.first { $0.id == SeedData.coreBotId }?.icon.miloIcon, .BOT)
        XCTAssertEqual(store.state.dockItems.first { $0.id == SeedData.corePanelId }?.icon.miloIcon, .PANEL)

        // 3. Static gate: zero SF Symbol leaks (Image(systemName: or systemName:) anywhere in Sources/
        let testFileURL = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFileURL.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let sourcesDir = desktopRoot.appendingPathComponent("Sources")

        guard let enumerator = FileManager.default.enumerator(at: sourcesDir, includingPropertiesForKeys: nil) else {
            XCTFail("Cannot enumerate Sources directory")
            return
        }
        for case let fileURL as URL in enumerator where fileURL.pathExtension == "swift" {
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            XCTAssertFalse(
                content.contains("Image(systemName:"),
                "SF Symbol Image(systemName:) found in \(fileURL.lastPathComponent); use MiloIconView instead"
            )
            XCTAssertFalse(
                content.contains("systemName:"),
                "SF Symbol systemName: found in \(fileURL.lastPathComponent); use MiloIcon instead"
            )
        }

        if let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
            let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
            func savePNG<V: View>(_ name: String, width: CGFloat, height: CGFloat, @ViewBuilder _ view: () -> V) {
                let r = ImageRenderer(content: view().frame(width: width, height: height))
                r.scale = 2
                if let ns = r.nsImage, let tiff = ns.tiffRepresentation,
                   let rep = NSBitmapImageRep(data: tiff),
                   let png = rep.representation(using: .png, properties: [:]) {
                    try? png.write(to: outURL.appendingPathComponent(name))
                }
            }
            let darkStore = AppStore(inMemory: true)
            darkStore.toggleDarkMode()
            savePNG("final_chat_dark.png", width: 1340, height: 860) {
                MiloRootView(store: darkStore)
                    .safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
            }
            let lightStore = AppStore(inMemory: true)
            savePNG("final_popover_light.png", width: 450, height: 390) {
                VStack(spacing: 14) {
                    ModelSelectorPopoverView(
                        config: lightStore.currentSessionModelConfig(),
                        store: lightStore,
                        onApply: { _, _, _, _, _ in },
                        onClose: {}
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(Color.black.opacity(0.08), lineWidth: 1))
                    .shadow(color: Color.black.opacity(0.10), radius: 14, y: 6)

                    MiloModelTriggerPill(config: lightStore.currentSessionModelConfig()) {}
                }
                .padding(24)
                .background(Color(hex: "#F4F5F8"))
                .environment(\.miloPalette, MiloPalette.forDark(false))
            }
            savePNG("final_popover_dark.png", width: 450, height: 390) {
                VStack(spacing: 14) {
                    ModelSelectorPopoverView(
                        config: darkStore.currentSessionModelConfig(),
                        store: darkStore,
                        onApply: { _, _, _, _, _ in },
                        onClose: {}
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(Color.white.opacity(0.12), lineWidth: 1))
                    .shadow(color: Color.black.opacity(0.35), radius: 14, y: 6)

                    MiloModelTriggerPill(config: darkStore.currentSessionModelConfig()) {}
                }
                .padding(24)
                .background(MiloPalette.forDark(true).bgChat)
                .environment(\.miloPalette, MiloPalette.forDark(true))
            }
            let botStore = AppStore(inMemory: true)
            botStore.toggleDarkMode()
            botStore.selectDockItem(SeedData.coreBotId)
            savePNG("final_bot_dark.png", width: 1340, height: 860) {
                MiloRootView(store: botStore)
                    .safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
            }
            savePNG("final_icon_sheet.png", width: 760, height: 420) {
                VStack(alignment: .leading, spacing: 16) {
                    HStack(spacing: 18) {
                        ForEach(["Claude", "ChatGPT", "Antigravity", "DeepSeek"], id: \.self) { p in
                            ProviderLogoView(provider: p, size: 26)
                        }
                        ForEach(HostOsKind.allCases, id: \.self) { os in
                            HostOsIconView(os: os, size: 24).foregroundStyle(.white)
                        }
                    }
                    LazyVGrid(columns: Array(repeating: GridItem(.fixed(44), spacing: 8), count: 13), spacing: 12) {
                        ForEach(MiloIcon.allCases, id: \.rawValue) { ic in
                            MiloIconView(ic, size: 22).foregroundStyle(.white)
                        }
                    }
                }
                .padding(24)
                .background(Color(hex: "#141418"))
                .environment(\.miloPalette, MiloPalette.forDark(true))
            }
        }
    }

    @MainActor
    func testProjectContextMenuSectionsAndArchiveChats() throws {
        let store = AppStore(inMemory: true)
        let proj = try XCTUnwrap(store.state.projects.dropFirst().first ?? store.state.projects.first)

        let entries = MiloProjectMenuBuilder.entries(
            for: proj,
            store: store,
            onEditProject: {},
            onCreateSection: {},
            onRemoveProject: {}
        )
        XCTAssertEqual(
            entries.map(\.id),
            [
                "open_overview", "dock_pin", "div_0",
                "pin", "edit", "div_1", "sections", "finder",
                "div_2", "archive_chats", "div_3", "remove_project"
            ]
        )

        // Verify project sections creation & assignment
        XCTAssertEqual(store.projectSectionNames(), ["项目"])
        let sec = store.createProjectSection("核心研发", assignProjectId: proj.id)
        XCTAssertEqual(sec, "核心研发")
        XCTAssertEqual(store.projectSectionNames(), ["项目", "核心研发"])
        let updatedProj = try XCTUnwrap(store.state.projects.first { $0.id == proj.id })
        XCTAssertEqual(store.effectiveProjectSection(updatedProj), "核心研发")

        // Verify archiving all active chats inside a project
        let activeBefore = store.state.sessions.filter { $0.projectId == "proj_nexus" && !$0.isArchived && $0.parentSessionId == nil }.count
        XCTAssertGreaterThan(activeBefore, 0)
        let archivedCount = store.archiveProjectSessions("proj_nexus")
        XCTAssertEqual(archivedCount, activeBefore)
        let activeAfter = store.state.sessions.filter { $0.projectId == "proj_nexus" && !$0.isArchived && $0.parentSessionId == nil }.count
        XCTAssertEqual(activeAfter, 0)

        // Verify backward-compatible decoding of legacy JSON without sectionName / customProjectSections
        let rawData = try JSONEncoder().encode(store.state)
        var jsonObj = try XCTUnwrap(JSONSerialization.jsonObject(with: rawData) as? [String: Any])
        jsonObj.removeValue(forKey: "customProjectSections")
        if var projArr = jsonObj["projects"] as? [[String: Any]] {
            for i in projArr.indices {
                projArr[i].removeValue(forKey: "sectionName")
            }
            jsonObj["projects"] = projArr
        }
        let legacyData = try JSONSerialization.data(withJSONObject: jsonObj)
        let decodedLegacy = try JSONDecoder().decode(AppState.self, from: legacyData)
        XCTAssertEqual(decodedLegacy.projects.count, store.state.projects.count)

        if let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
            let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
            let snapStore = AppStore(inMemory: true)
            snapStore.toggleDarkMode()
            if let lastProj = snapStore.state.projects.last {
                _ = snapStore.archiveProjectSessions(lastProj.id) // Demonstrate "暂无聊天" state like Codex
            }
            let targetProj = snapStore.state.projects.first { !$0.isPinned } ?? snapStore.state.projects[0]
            let mainEntries = MiloProjectMenuBuilder.entries(
                for: targetProj,
                store: snapStore,
                onEditProject: {},
                onCreateSection: {},
                onRemoveProject: {}
            )
            let subEntries = MiloProjectMenuBuilder.sectionSubmenuEntries(
                for: targetProj,
                store: snapStore,
                isDocked: false,
                onCreateSection: {}
            )

            let preview = ZStack(alignment: .topLeading) {
                HStack(spacing: 0) {
                    ActivityRailView(store: snapStore)
                    SidebarView(store: snapStore, onCreateProject: {}, onCreateBotOrGroup: { _ in })
                    Spacer()
                }
                .safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
                .background(MiloPalette.forDark(true).bgChat)

                HStack(alignment: .top, spacing: 4) {
                    MiloContextMenuCardView(
                        entries: mainEntries,
                        width: 204,
                        activeSubmenuId: "sections"
                    )
                    .shadow(color: Color.black.opacity(0.45), radius: 16, y: 8)

                    MiloContextMenuCardView(
                        entries: subEntries,
                        width: 188
                    )
                    .padding(.top, 72)
                    .shadow(color: Color.black.opacity(0.45), radius: 16, y: 8)
                }
                .offset(x: 182, y: 176)
            }
            .frame(width: 720, height: 640)
            .environment(\.miloPalette, MiloPalette.forDark(true))

            let r = ImageRenderer(content: preview)
            r.scale = 2
            if let ns = r.nsImage, let tiff = ns.tiffRepresentation,
               let rep = NSBitmapImageRep(data: tiff),
               let png = rep.representation(using: .png, properties: [:]) {
                try? png.write(to: outURL.appendingPathComponent("final_project_context_menu.png"))
            }
        }
    }

    @MainActor
    func testSessionContextMenuHoverCardAndSubmenus() throws {
        let store = AppStore(inMemory: true)
        let sess = try XCTUnwrap(store.state.sessions.first { $0.projectId != nil && !$0.isArchived && $0.parentSessionId == nil })

        let entries = MiloSessionMenuBuilder.entries(
            for: sess,
            store: store,
            onStartRename: {},
            onCreateProjectAndMove: {},
            onCreateSessionSection: {},
            onOpenAdvancedForkSheet: {},
            onDeleteForever: {}
        )
        XCTAssertEqual(
            entries.map(\.id),
            [
                "rename", "pin", "unread", "project", "section",
                "div_1", "branch",
                "div_2", "share", "copy",
                "div_3", "open_window",
                "div_4", "lock", "archive", "delete_forever"
            ]
        )

        // Toggle unread state ("U")
        let initialUnread = sess.hasUnreadCompletion
        let afterToggle = store.toggleSessionUnread(sess.id)
        XCTAssertEqual(afterToggle, !initialUnread)
        XCTAssertEqual(store.state.sessions.first { $0.id == sess.id }?.hasUnreadCompletion, !initialUnread)

        // Create custom chat section: preserves folder membership (projectId) on project sessions!
        let originalProjId = sess.projectId
        let sec = store.createSessionSection("深度调研", assignSessionId: sess.id)
        XCTAssertEqual(sec, "深度调研")
        let keptFolderSess = try XCTUnwrap(store.state.sessions.first { $0.id == sess.id })
        XCTAssertEqual(keptFolderSess.projectId, originalProjId)
        XCTAssertEqual(store.effectiveSessionSection(keptFolderSess), "深度调研")

        // Export Markdown transcript ("分享" & "复制 > 复制完整对话")
        let markdown = store.exportSessionMarkdown(sess.id)
        XCTAssertTrue(markdown.contains("# \(sess.title)"))

        // Detached window message send ("在新窗口中打开 W") does not hijack activeSessionId
        let otherSess = store.createSession(projectId: nil, title: "主窗口会话")
        XCTAssertEqual(store.state.activeSessionId, otherSess.id)
        let msgCountBefore = store.state.sessions.first { $0.id == sess.id }?.messages.count ?? 0
        store.sendChatMessage("来自独立窗口的消息", targetSessionId: sess.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.state.activeSessionId, otherSess.id)
        let msgCountAfter = store.state.sessions.first { $0.id == sess.id }?.messages.count ?? 0
        XCTAssertEqual(msgCountAfter, msgCountBefore + 2)

        // Live NSWindow hit-test verification: every folder row hits ONLY folder menu, every session row hits ONLY session menu
        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1200, height: 900),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.contentView = host
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.06))
        host.layoutSubtreeIfNeeded()

        let anchorRects = MiloRightClickRouter.shared.debugAnchorRects(in: win)
        let folderAnchors = anchorRects.filter { $0.tag.hasPrefix("folder:") }
        let sessionAnchors = anchorRects.filter { $0.tag.hasPrefix("session:") }
        XCTAssertGreaterThanOrEqual(folderAnchors.count, 3)
        XCTAssertGreaterThanOrEqual(sessionAnchors.count, 5)

        for (tag, rect) in anchorRects {
            XCTAssertLessThanOrEqual(rect.height, 40.0, "Row anchor \(tag) leaked height \(rect.height)")
            let midPt = NSPoint(x: rect.midX, y: rect.midY)
            let hit = try XCTUnwrap(MiloRightClickRouter.shared.hitTestAnchor(in: win, at: midPt))
            XCTAssertEqual(hit.tag, tag, "Right-clicking \(tag) at \(midPt) wrongly hit \(hit.tag)")
            if tag.hasPrefix("folder:") {
                XCTAssertEqual(
                    hit.entries.map(\.id),
                    [
                        "open_overview", "dock_pin", "div_0",
                        "pin", "edit", "div_1", "sections", "finder",
                        "div_2", "archive_chats", "div_3", "remove_project"
                    ]
                )
            } else if tag.hasPrefix("session:") {
                XCTAssertEqual(
                    hit.entries.map(\.id),
                    [
                        "rename", "pin", "unread", "project", "section",
                        "div_1", "branch",
                        "div_2", "share", "copy",
                        "div_3", "open_window",
                        "div_4", "lock", "archive", "delete_forever"
                    ]
                )
            }
        }

        if let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
            let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
            let snapStore = AppStore(inMemory: true)
            snapStore.toggleDarkMode()
            let sampleSess = try XCTUnwrap(snapStore.state.sessions.first { !$0.isPinned && !$0.isArchived && $0.projectId != nil })
            let sampleEntries = MiloSessionMenuBuilder.entries(
                for: sampleSess,
                store: snapStore,
                onStartRename: {},
                onCreateProjectAndMove: {},
                onCreateSessionSection: {},
                onOpenAdvancedForkSheet: {},
                onDeleteForever: {}
            )
            let copyChildren = MiloSessionMenuBuilder.copySubmenuEntries(for: sampleSess, store: snapStore)
            let branchChildren = MiloSessionMenuBuilder.branchSubmenuEntries(
                for: sampleSess,
                store: snapStore,
                onOpenAdvancedForkSheet: {}
            )

            let sheet = HStack(alignment: .top, spacing: 18) {
                MiloContextMenuCardView(
                    entries: sampleEntries,
                    width: 214,
                    activeSubmenuId: "copy"
                )
                .shadow(color: Color.black.opacity(0.45), radius: 16, y: 8)

                VStack(alignment: .leading, spacing: 16) {
                    MiloSessionHoverCardView(
                        title: "建立 AI 原生通信网络文档 (2)",
                        subtitle: "new-app-ai",
                        updatedAt: "4 周前"
                    )
                    .shadow(color: Color.black.opacity(0.40), radius: 14, y: 6)

                    MiloContextMenuCardView(entries: branchChildren, width: 218)
                        .shadow(color: Color.black.opacity(0.45), radius: 16, y: 8)

                    MiloContextMenuCardView(entries: copyChildren, width: 218)
                        .shadow(color: Color.black.opacity(0.45), radius: 16, y: 8)
                }
            }
            .padding(28)
            .background(Color(hex: "#141416"))
            .environment(\.miloPalette, MiloPalette.forDark(true))

            let r = ImageRenderer(content: sheet)
            r.scale = 2
            if let ns = r.nsImage, let tiff = ns.tiffRepresentation,
               let rep = NSBitmapImageRep(data: tiff),
               let png = rep.representation(using: .png, properties: [:]) {
                try? png.write(to: outURL.appendingPathComponent("final_session_context_menu.png"))
            }
        }
    }

    @MainActor
    func testAll50BotAvatarZooGeometriesAndDarkPorcelainRendering() throws {
        XCTAssertEqual(BotAvatarStyle.allCases.count, 50)
        for style in BotAvatarStyle.allCases {
            let pair = BotAvatarZooGeometry.paths(for: style)
            XCTAssertFalse(pair.bodyPath.isEmpty, "\(style) bodyPath should not be empty")
            XCTAssertFalse(pair.eyesPath.isEmpty, "\(style) eyesPath should not be empty")

            let bodyBox = pair.bodyCGPath.boundingBoxOfPath
            XCTAssertGreaterThan(bodyBox.width, 25, "\(style) body width too small: \(bodyBox)")
            XCTAssertGreaterThan(bodyBox.height, 25, "\(style) body height too small: \(bodyBox)")
            XCTAssertGreaterThanOrEqual(bodyBox.minX, -2.0, "\(style) minX out of bounds: \(bodyBox)")
            XCTAssertLessThanOrEqual(bodyBox.maxX, 102.0, "\(style) maxX out of bounds: \(bodyBox)")
            XCTAssertGreaterThanOrEqual(bodyBox.minY, -2.0, "\(style) minY out of bounds: \(bodyBox)")
            XCTAssertLessThanOrEqual(bodyBox.maxY, 102.0, "\(style) maxY out of bounds: \(bodyBox)")

            let eyesBox = pair.eyesCGPath.boundingBoxOfPath
            XCTAssertGreaterThan(eyesBox.width, 14, "\(style) eyes width too small: \(eyesBox)")
            XCTAssertGreaterThan(eyesBox.height, 10, "\(style) eyes height too small: \(eyesBox)")
        }

        func bitmap(for view: some View) throws -> NSBitmapImageRep {
            let r = ImageRenderer(content: view)
            r.scale = 2.0
            let ns = try XCTUnwrap(r.nsImage)
            let tiff = try XCTUnwrap(ns.tiffRepresentation)
            return try XCTUnwrap(NSBitmapImageRep(data: tiff))
        }

        // Verify borderless silhouette (transparent corner) and dark-mode porcelain fallback for #171922
        let owlDark = try bitmap(
            for: BotAvatarView(style: .WISE_OWL, color: "#171922", size: 64)
                .environment(\.miloPalette, MiloPalette.forDark(true))
        )
        let cornerDark = try XCTUnwrap(owlDark.colorAt(x: 2, y: 2))
        XCTAssertLessThan(cornerDark.alphaComponent, 0.05, "Avatar corner should be transparent (borderless), not a square box")
        let foreheadDark = try XCTUnwrap(owlDark.colorAt(x: 64, y: 40))
        XCTAssertGreaterThan(foreheadDark.alphaComponent, 0.95)
        XCTAssertGreaterThan(foreheadDark.redComponent, 0.72, "Dark mode #171922 should use porcelain fallback")

        let owlLight = try bitmap(
            for: BotAvatarView(style: .WISE_OWL, color: "#171922", size: 64)
                .environment(\.miloPalette, MiloPalette.forDark(false))
        )
        let foreheadLight = try XCTUnwrap(owlLight.colorAt(x: 64, y: 40))
        XCTAssertGreaterThan(foreheadLight.alphaComponent, 0.95)
        XCTAssertLessThan(foreheadLight.redComponent, 0.35, "Light mode #171922 should stay deep slate")

        // Verify mirrored ears union cleanly without overlap holes on Kitsune Fox
        let foxBmp = try bitmap(
            for: BotAvatarView(style: .KITSUNE_FOX, color: "#7357FF", size: 64)
                .environment(\.miloPalette, MiloPalette.forDark(false))
        )
        let foxCenter = try XCTUnwrap(foxBmp.colorAt(x: 64, y: 64))
        XCTAssertGreaterThan(foxCenter.alphaComponent, 0.95)

        if let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
            let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
            try? FileManager.default.createDirectory(at: outURL, withIntermediateDirectories: true)
            let sheet = AvatarPickerSheet(selectedStyle: .WISE_OWL, selectedColor: "#171922", onSelect: { _, _ in }, onClose: {})
                .environment(\.miloPalette, MiloPalette.forDark(true))
            let win = NSWindow(
                contentRect: NSRect(x: 0, y: 0, width: 620, height: 640),
                styleMask: [.titled],
                backing: .buffered,
                defer: false
            )
            win.appearance = NSAppearance(named: .darkAqua)
            let host = NSHostingView(rootView: sheet)
            win.contentView = host
            host.frame = NSRect(x: 0, y: 0, width: 620, height: 640)
            host.layoutSubtreeIfNeeded()
            RunLoop.main.run(until: Date().addingTimeInterval(0.06))
            host.layoutSubtreeIfNeeded()
            if let rep = host.bitmapImageRepForCachingDisplay(in: host.bounds) {
                host.cacheDisplay(in: host.bounds, to: rep)
                if let png = rep.representation(using: .png, properties: [:]) {
                    try? png.write(to: outURL.appendingPathComponent("avatar_picker_dark.png"))
                }
            }
        }
    }

    @MainActor
    func testBotWorkspaceAndProfileRenderCleanlyInLightAndDark() throws {
        let store = AppStore(inMemory: true)
        store.selectDockItem(SeedData.coreBotId)

        let directConv = try XCTUnwrap(store.state.botConversations.first { $0.kind == .DISPATCHER })
        let groupConv = try XCTUnwrap(store.state.botConversations.first { $0.kind == .GROUP })

        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1280, height: 840),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.contentView = host

        func pumpAndCapture(name: String? = nil) throws {
            win.appearance = NSAppearance(named: store.state.themeMode == .DARK ? .darkAqua : .aqua)
            host.frame = NSRect(x: 0, y: 0, width: 1280, height: 840)
            host.layoutSubtreeIfNeeded()
            RunLoop.main.run(until: Date().addingTimeInterval(0.06))
            host.layoutSubtreeIfNeeded()
            if let name, let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
                let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
                try? FileManager.default.createDirectory(at: outURL, withIntermediateDirectories: true)
                let rep = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
                host.cacheDisplay(in: host.bounds, to: rep)
                XCTAssertGreaterThan(rep.pixelsWide, 1000)
                if let png = rep.representation(using: .png, properties: [:]) {
                    try? png.write(to: outURL.appendingPathComponent(name))
                }
            }
        }

        // 1. Light mode Direct/Dispatcher + verify botconv right-click hit-testing
        store.setThemeMode(.LIGHT)
        store.selectBotSubTab(.MESSAGES)
        store.openBotConversation(directConv.id)
        try pumpAndCapture(name: "bot_chat_light.png")

        let convAnchors = MiloRightClickRouter.shared.debugAnchorRects(in: win).filter { $0.tag.hasPrefix("botconv:") }
        XCTAssertGreaterThanOrEqual(convAnchors.count, 4)
        for (tag, rect) in convAnchors {
            XCTAssertLessThanOrEqual(rect.height, 80.0)
            let hit = try XCTUnwrap(MiloRightClickRouter.shared.hitTestAnchor(in: win, at: NSPoint(x: rect.midX, y: rect.midY)))
            XCTAssertEqual(hit.tag, tag)
        }

        // 2. Dark mode Group chat
        store.setThemeMode(.DARK)
        store.openBotConversation(groupConv.id)
        try pumpAndCapture(name: "bot_group_dark.png")

        // 3. Contacts subtab + BotProfileView + verify botcontact right-click hit-testing
        store.selectBotSubTab(.CONTACTS)
        store.openBotProfile("bot_chief")
        try pumpAndCapture(name: "bot_profile_dark.png")

        let contactAnchors = MiloRightClickRouter.shared.debugAnchorRects(in: win).filter { $0.tag.hasPrefix("botcontact:") }
        XCTAssertGreaterThanOrEqual(contactAnchors.count, 4)
        for (tag, rect) in contactAnchors {
            XCTAssertLessThanOrEqual(rect.height, 80.0)
            let hit = try XCTUnwrap(MiloRightClickRouter.shared.hitTestAnchor(in: win, at: NSPoint(x: rect.midX, y: rect.midY)))
            XCTAssertEqual(hit.tag, tag)
        }

        // 4. Light mode GroupProfileView & Create forms
        store.setThemeMode(.LIGHT)
        store.openBotGroupProfile(groupConv.id)
        try pumpAndCapture(name: "bot_group_profile_light.png")

        store.openCreateBotPage()
        try pumpAndCapture(name: "bot_create_light.png")

        store.openCreateGroupPage()
        try pumpAndCapture()
    }

    @MainActor
    func testContextMenuStaysOpenAfterRightClickAndIgnoresOpeningEvent() throws {
        defer { MiloContextMenuController.shared.dismiss() }

        let anchorPt = NSPoint(x: 240, y: 520)
        let rightDown = try XCTUnwrap(
            NSEvent.mouseEvent(
                with: .rightMouseDown,
                location: anchorPt,
                modifierFlags: [],
                timestamp: 100.0,
                windowNumber: 0,
                context: nil,
                eventNumber: 1,
                clickCount: 1,
                pressure: 1.0
            )
        )

        let entries: [MiloContextMenuEntry] = [
            .item(id: "rename", title: "重命名", icon: .EDIT, shortcutHint: "R", shortcutKey: "r") {},
            .item(id: "pin", title: "置顶", icon: .PIN, shortcutHint: "P", shortcutKey: "p") {},
            .divider(id: "div_1"),
            .item(id: "archive", title: "归档", icon: .ARCHIVE, shortcutHint: "A", shortcutKey: "a") {}
        ]

        MiloContextMenuController.shared.show(
            entries: entries,
            at: anchorPt,
            palette: MiloPalette.forDark(true),
            triggerEvent: rightDown
        )

        // Pump run loop past deferred monitor installation
        RunLoop.main.run(until: Date().addingTimeInterval(0.08))

        XCTAssertTrue(MiloContextMenuController.shared.isShowing)
        let frame = try XCTUnwrap(MiloContextMenuController.shared.mainPanelFrameForTesting)
        XCTAssertGreaterThanOrEqual(frame.width, 200)
        XCTAssertGreaterThanOrEqual(frame.height, 100)

        // Same-timestamp rightMouseDown must not dismiss the menu
        XCTAssertFalse(
            MiloContextMenuController.shared.shouldDismiss(for: rightDown, mouseLocation: anchorPt)
        )

        // Later click at the exact opening top-left boundary (where frame.maxY == anchorPt.y) must stay inside
        let boundaryClick = try XCTUnwrap(
            NSEvent.mouseEvent(
                with: .leftMouseDown,
                location: anchorPt,
                modifierFlags: [],
                timestamp: 100.2,
                windowNumber: 0,
                context: nil,
                eventNumber: 2,
                clickCount: 1,
                pressure: 1.0
            )
        )
        XCTAssertFalse(
            MiloContextMenuController.shared.shouldDismiss(for: boundaryClick, mouseLocation: anchorPt)
        )

        // Later click clearly outside the panel must dismiss
        let outsidePt = NSPoint(x: frame.minX - 60, y: frame.midY)
        let outsideClick = try XCTUnwrap(
            NSEvent.mouseEvent(
                with: .leftMouseDown,
                location: outsidePt,
                modifierFlags: [],
                timestamp: 100.5,
                windowNumber: 0,
                context: nil,
                eventNumber: 3,
                clickCount: 1,
                pressure: 1.0
            )
        )
        XCTAssertTrue(
            MiloContextMenuController.shared.shouldDismiss(for: outsideClick, mouseLocation: outsidePt)
        )

        MiloContextMenuController.shared.dismiss()
        XCTAssertFalse(MiloContextMenuController.shared.isShowing)
    }

    @MainActor
    func testPanelDashboardSectionsAndLightDarkRendering() throws {
        XCTAssertEqual(PanelSection(rawSection: "overview"), .overview)
        XCTAssertEqual(PanelSection(rawSection: "ALL"), .overview)
        XCTAssertEqual(PanelSection(rawSection: "QUOTA"), .quota)
        XCTAssertEqual(PanelSection(rawSection: "WORKSPACES"), .workspaces)
        XCTAssertEqual(PanelSection(rawSection: "MINIPROGRAMS"), .miniPrograms)
        XCTAssertEqual(PanelSection(rawSection: "PLUGINS"), .plugins)

        let store = AppStore(inMemory: true)
        store.selectDockItem(SeedData.corePanelId)
        XCTAssertEqual(PanelSection(rawSection: store.state.activePanelSection), .overview)

        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1340, height: 860),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.contentView = host

        func pumpAndCapture(name: String, width: CGFloat = 1340, height: CGFloat = 860) throws {
            win.appearance = NSAppearance(named: store.state.themeMode == .DARK ? .darkAqua : .aqua)
            host.frame = NSRect(x: 0, y: 0, width: width, height: height)
            host.layoutSubtreeIfNeeded()
            RunLoop.main.run(until: Date().addingTimeInterval(0.06))
            host.layoutSubtreeIfNeeded()

            let rep = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
            host.cacheDisplay(in: host.bounds, to: rep)
            XCTAssertGreaterThanOrEqual(rep.pixelsWide, Int(width))
            if let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
                let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
                try? FileManager.default.createDirectory(at: outURL, withIntermediateDirectories: true)
                if let png = rep.representation(using: .png, properties: [:]) {
                    try? png.write(to: outURL.appendingPathComponent(name))
                }
            }
        }

        // Overview (Light, Dark, Narrow Light)
        store.setThemeMode(.LIGHT)
        try pumpAndCapture(name: "panel_overview_light.png")

        try pumpAndCapture(name: "panel_overview_narrow_light.png", width: 1020, height: 720)

        store.setThemeMode(.DARK)
        try pumpAndCapture(name: "panel_overview_dark.png")

        // Quota (Light)
        store.setThemeMode(.LIGHT)
        store.setActivePanelSection(PanelSection.quota.rawValue)
        try pumpAndCapture(name: "panel_quota_light.png")

        // Workspaces (Dark, with 1 pinned studio)
        store.setThemeMode(.DARK)
        _ = store.pinTileToDock(store.state.pinnableTiles[0])
        store.setActivePanelSection(PanelSection.workspaces.rawValue)
        try pumpAndCapture(name: "panel_workspaces_dark.png")

        // Mini-Programs (Light)
        store.setThemeMode(.LIGHT)
        store.setActivePanelSection(PanelSection.miniPrograms.rawValue)
        try pumpAndCapture(name: "panel_miniprograms_light.png")

        // Plugins (Dark)
        store.setThemeMode(.DARK)
        store.setActivePanelSection(PanelSection.plugins.rawValue)
        try pumpAndCapture(name: "panel_plugins_dark.png")
    }

    @MainActor
    func testPanelSectionsDragPinNavigationAndUnpin() throws {
        let store = AppStore(inMemory: true)
        store.selectDockItem(SeedData.corePanelId)
        XCTAssertEqual(store.state.dockItems.count, 3)

        // Drop all 5 panel sections onto the far-left rail
        for sec in PanelSection.allCases {
            let msg = store.handleRailDropPayload("panel:\(sec.rawValue)")
            XCTAssertNotNil(msg)
            XCTAssertTrue(store.isPanelSectionPinned(sec))
        }
        XCTAssertEqual(store.state.dockItems.count, SeedData.maxDockItems)

        // Re-dropping an already pinned section should not duplicate
        _ = store.handleRailDropPayload("panel:MINIPROGRAMS")
        XCTAssertEqual(store.state.dockItems.count, SeedData.maxDockItems)

        // Selecting each pinned dock item activates that item and switches activePanelSection
        for sec in PanelSection.allCases {
            let dockId = store.panelSectionDockId(sec)
            store.selectDockItem(dockId)
            XCTAssertEqual(store.state.activeDockId, dockId)
            XCTAssertEqual(PanelSection(rawSection: store.state.activePanelSection), sec)
        }

        // Switching section via sidebar syncs activeDockId to the pinned rail shortcut
        store.setActivePanelSection(PanelSection.miniPrograms.rawValue)
        XCTAssertEqual(store.state.activeDockId, store.panelSectionDockId(.miniPrograms))

        // Unpinning the active pinned section falls back cleanly to corePanelId
        XCTAssertTrue(store.unpinPanelSection(.miniPrograms))
        XCTAssertFalse(store.isPanelSectionPinned(.miniPrograms))
        XCTAssertEqual(store.state.activeDockId, SeedData.corePanelId)

        // Render light-mode snapshot with pinned panel sections on the left rail
        store.setThemeMode(.LIGHT)
        store.setActivePanelSection(PanelSection.quota.rawValue)
        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1340, height: 860),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        win.appearance = NSAppearance(named: .aqua)
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.contentView = host
        host.frame = NSRect(x: 0, y: 0, width: 1340, height: 860)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.06))
        host.layoutSubtreeIfNeeded()

        let rep = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
        host.cacheDisplay(in: host.bounds, to: rep)
        XCTAssertGreaterThanOrEqual(rep.pixelsWide, 1340)
        if let snapDir = ProcessInfo.processInfo.environment["MILO_SNAP_DIR"] {
            let outURL = URL(fileURLWithPath: snapDir, isDirectory: true)
            try? FileManager.default.createDirectory(at: outURL, withIntermediateDirectories: true)
            if let png = rep.representation(using: .png, properties: [:]) {
                try? png.write(to: outURL.appendingPathComponent("panel_pinned_sections_light.png"))
            }
        }
    }

    @MainActor
    func testPersistenceCorruptionRecoveryAndSanitization() throws {
        let fm = FileManager.default
        let tempDir = fm.temporaryDirectory.appendingPathComponent("milo_persist_\(UUID().uuidString)", isDirectory: true)
        try fm.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: tempDir) }

        let primaryURL = tempDir.appendingPathComponent("state_v1.json")
        try Data("{corrupt-json".utf8).write(to: primaryURL, options: .atomic)

        let recoveredStore = AppStore(inMemory: false, storageURLOverride: primaryURL)
        let backupURL = tempDir.appendingPathComponent("state_v1.corrupt.json")
        XCTAssertTrue(fm.fileExists(atPath: backupURL.path))
        XCTAssertFalse(recoveredStore.state.sessions.isEmpty)
        XCTAssertFalse(recoveredStore.state.activeSessionId.isEmpty)

        var badState = SeedData.createInitialState()
        badState.activeSessionId = "missing_sess"
        badState.activeBotConversationId = "missing_conv"
        badState.activeDockId = "missing_dock"
        let encodedBad = try JSONEncoder().encode(badState)
        let sanitizedURL = tempDir.appendingPathComponent("sanitized_state.json")
        try encodedBad.write(to: sanitizedURL, options: .atomic)

        let sanitizedStore = AppStore(inMemory: false, storageURLOverride: sanitizedURL)
        XCTAssertTrue(sanitizedStore.state.sessions.contains(where: { $0.id == sanitizedStore.state.activeSessionId }))
        XCTAssertTrue(sanitizedStore.state.botConversations.contains(where: { $0.id == sanitizedStore.state.activeBotConversationId }))
        XCTAssertTrue(sanitizedStore.state.dockItems.contains(where: { $0.id == sanitizedStore.state.activeDockId }))
    }

    @MainActor
    func testSlashCommandsAndScheduledTaskParsing() {
        let store = AppStore(inMemory: true)
        let s = store.createSession(projectId: nil, title: "Slash 测试")

        let planToggle = store.executeSlashCommand("/plan", targetSessionId: s.id)
        XCTAssertEqual(planToggle?.commandId, .PLAN)
        XCTAssertTrue(store.state.sessions.first { $0.id == s.id }?.planMode ?? false)

        let agentsToggle = store.executeSlashCommand("/agents", targetSessionId: s.id)
        XCTAssertEqual(agentsToggle?.commandId, .AGENTS)
        XCTAssertTrue(store.state.sessions.first { $0.id == s.id }?.multiAgentMode ?? false)

        let modelRes = store.executeSlashCommand("/model gpt", targetSessionId: s.id)
        XCTAssertEqual(modelRes?.commandId, .MODEL)
        XCTAssertEqual(modelRes?.openModelSheet, false)
        XCTAssertEqual(store.state.sessions.first { $0.id == s.id }?.providerName, "ChatGPT")

        let fastRes = store.executeSlashCommand("/fast", targetSessionId: s.id)
        XCTAssertEqual(fastRes?.commandId, .FAST)
        XCTAssertTrue(store.state.sessions.first { $0.id == s.id }?.fastMode ?? false)

        store.sendChatMessage("请分析一下架构方案", targetSessionId: s.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.state.sessions.first { $0.id == s.id }?.messages.count, 2)

        let compactRes = store.executeSlashCommand("/compact", targetSessionId: s.id)
        XCTAssertEqual(compactRes?.commandId, .COMPACT)

        let forkRes = store.executeSlashCommand("/fork", targetSessionId: s.id)
        XCTAssertEqual(forkRes?.commandId, .FORK)
        XCTAssertNotEqual(store.state.activeSessionId, s.id)

        let clearRes = store.executeSlashCommand("/clear", targetSessionId: s.id)
        XCTAssertEqual(clearRes?.commandId, .CLEAR)
        XCTAssertEqual(store.state.sessions.first { $0.id == s.id }?.messages.count, 0)

        let schedOpen = store.executeSlashCommand("/schedule", targetSessionId: s.id)
        XCTAssertEqual(schedOpen?.openScheduleDialog, true)

        let newRes = store.executeSlashCommand("/new", targetSessionId: s.id)
        XCTAssertEqual(newRes?.commandId, .NEW)

        // Technical question mentioning schedule words must NOT auto-create a scheduled task
        let taskSession = store.createSession(projectId: nil, title: "任务意图判定")
        let tasksBefore = store.state.scheduledTasks.count
        store.sendChatMessage("cron 表达式怎么写？每天早上都会触发吗？", targetSessionId: taskSession.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.state.scheduledTasks.count, tasksBefore)

        // Explicit Chinese schedule creation request with Chinese numeral clock time
        store.sendChatMessage("请帮我创建一个定时任务：每天早上九点半汇总构建报告", targetSessionId: taskSession.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.state.scheduledTasks.count, tasksBefore + 1)
        XCTAssertTrue(store.state.scheduledTasks.first?.nextRunLabel.contains("09:30") ?? false)
    }

    @MainActor
    func testSessionLockArchiveDeleteAndBackForwardHistory() throws {
        let store = AppStore(inMemory: true)
        let s1 = store.createSession(projectId: nil, title: "S1")
        store.sendChatMessage("第一条消息", targetSessionId: s1.id)
        store.flushPendingSimulatedReplies()
        let initialCount = try XCTUnwrap(store.state.sessions.first { $0.id == s1.id }?.messages.count)
        let firstUserMsgId = try XCTUnwrap(store.state.sessions.first { $0.id == s1.id }?.messages.first(where: \.isUser)?.id)

        // Locking prevents sending and editing
        XCTAssertTrue(store.toggleSessionLocked(s1.id))
        store.sendChatMessage("锁定后不应发送", targetSessionId: s1.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.state.sessions.first { $0.id == s1.id }?.messages.count, initialCount)
        XCTAssertFalse(store.editAndResendUserMessage(s1.id, userMessageId: firstUserMsgId, newText: "修改内容"))

        // Unlocking restores normal send
        XCTAssertFalse(store.toggleSessionLocked(s1.id))
        store.sendChatMessage("解锁后正常发送", targetSessionId: s1.id)
        store.flushPendingSimulatedReplies()
        XCTAssertEqual(store.state.sessions.first { $0.id == s1.id }?.messages.count, initialCount + 2)

        // Back / Forward navigation skips deleted and archived sessions
        let s2 = store.createSession(projectId: nil, title: "S2")
        let s3 = store.createSession(projectId: nil, title: "S3")
        store.selectSession(s1.id)
        store.selectSession(s2.id)
        store.selectSession(s3.id)

        store.goBackSession()
        XCTAssertEqual(store.state.activeSessionId, s2.id)
        store.goForwardSession()
        XCTAssertEqual(store.state.activeSessionId, s3.id)

        XCTAssertTrue(store.deleteSession(s2.id))
        store.goBackSession()
        XCTAssertEqual(store.state.activeSessionId, s1.id)
    }

    @MainActor
    func testBotParityNavStackMemoryAndTimeFormat() throws {
        let store = AppStore(inMemory: true)
        let group = try XCTUnwrap(store.state.botConversations.first { $0.kind == .GROUP && !$0.memberBotIds.isEmpty })
        let memberId = try XCTUnwrap(group.memberBotIds.first)

        // Multi-level Bot navigation stack: Group -> GroupProfile -> Member BotProfile -> Back -> GroupProfile -> Back -> Chat
        store.openBotConversation(group.id)
        store.openBotGroupProfile(group.id)
        XCTAssertEqual(store.state.botViewMode, .GROUP_PROFILE)

        store.openBotProfile(memberId, pushHistory: true)
        XCTAssertEqual(store.state.botViewMode, .PROFILE)
        XCTAssertEqual(store.state.viewingBotProfileId, memberId)

        store.backToBotChat()
        XCTAssertEqual(store.state.botViewMode, .GROUP_PROFILE)
        XCTAssertEqual(store.state.viewingGroupProfileConvId, group.id)

        store.backToBotChat()
        XCTAssertEqual(store.state.botViewMode, .CHAT)

        // Role tag, MEMORY add/remove, new conversation, model override clear & side-chat reorder
        XCTAssertTrue(store.updateBotRoleTag(memberId, roleTag: "首席系统架构官"))
        XCTAssertEqual(store.botById(memberId)?.roleTag, "首席系统架构官")

        XCTAssertTrue(store.addBotMemory(memberId, bullet: "统一使用 MiloTypography 规范"))
        XCTAssertTrue(store.botById(memberId)?.memories.contains("统一使用 MiloTypography 规范") ?? false)
        XCTAssertTrue(store.removeBotMemory(memberId, bullet: "统一使用 MiloTypography 规范"))
        XCTAssertFalse(store.botById(memberId)?.memories.contains("统一使用 MiloTypography 规范") ?? true)

        let newConv = try XCTUnwrap(store.startNewConversationWithBot(memberId, title: "专项排障"))
        _ = store.setBotConversationModelConfig(
            conversationId: newConv.id,
            providerName: "ChatGPT",
            modelName: "GPT-5.4 Pro",
            effort: .HIGH,
            permission: .FULL_ACCESS,
            fastMode: false
        )
        XCTAssertEqual(store.state.botConversations.first { $0.id == newConv.id }?.sessionModelOverride, "GPT-5.4 Pro")
        XCTAssertTrue(store.clearBotConversationModelOverride(newConv.id))
        XCTAssertNil(store.state.botConversations.first { $0.id == newConv.id }?.sessionModelOverride)

        // Group chat must never persist composer model overrides; each member responds with its own default model.
        _ = store.setBotConversationModelConfig(
            conversationId: group.id,
            providerName: "ChatGPT",
            modelName: "GPT-5.4 Pro",
            effort: .HIGH,
            permission: .FULL_ACCESS,
            fastMode: true
        )
        let groupAfterOverride = try XCTUnwrap(store.state.botConversations.first { $0.id == group.id })
        XCTAssertNil(groupAfterOverride.sessionProviderOverride)
        XCTAssertNil(groupAfterOverride.sessionModelOverride)
        XCTAssertNil(groupAfterOverride.sessionEffortOverride)
        XCTAssertNil(groupAfterOverride.sessionPermissionOverride)
        XCTAssertNil(groupAfterOverride.sessionFastModeOverride)
        let beforeGroupCount = store.activeBotMessages(groupAfterOverride).count
        store.sendBotConversationMessage(group.id, text: "@全体 请按各自默认模型核对方案")
        let updatedGroup = try XCTUnwrap(store.state.botConversations.first { $0.id == group.id })
        let newGroupReplies = store.activeBotMessages(updatedGroup).dropFirst(beforeGroupCount).filter { !$0.isFromUser }
        XCTAssertFalse(newGroupReplies.isEmpty)
        for reply in newGroupReplies {
            let speaker = try XCTUnwrap(reply.speakerBotId.flatMap { store.botById($0) })
            XCTAssertEqual(reply.engineBadge, speaker.model)
        }

        let sc1 = try XCTUnwrap(store.createBotSideChat(newConv.id, title: "旁聊甲"))
        let sc2 = try XCTUnwrap(store.createBotSideChat(newConv.id, title: "旁聊乙"))
        XCTAssertTrue(store.moveBotSideChat(newConv.id, sideChatId: sc2.id, delta: -1))
        let reordered = store.state.botConversations.first { $0.id == newConv.id }?.sideChats.map(\.id)
        XCTAssertEqual(reordered, [sc2.id, sc1.id])

        // BotTimeFormat spacing thresholds (>= 300s triggers separator; same-day < 300s hides it)
        let baseMs: Int64 = 1_764_385_200_000
        XCTAssertFalse(BotTimeFormat.needsSeparator(prevMs: baseMs, currMs: baseMs + 60_000))
        XCTAssertTrue(BotTimeFormat.needsSeparator(prevMs: baseMs, currMs: baseMs + 310_000))
        XCTAssertFalse(BotTimeFormat.separatorLabel(timestampMs: baseMs, fallback: "刚刚", nowMs: baseMs).isEmpty)
    }

    @MainActor
    func testMarkdownInspectorTablesChecklistsAndHighlighting() {
        let md = [
            "## 架构核对\r",
            "- [ ] 检查持久化锁\r",
            "- [x] 升级字号系统\r",
            "> 注意 Swift 6 并发边界\r",
            "| 模块 | 状态 |\r",
            "| --- | --- |\r",
            "| Core | 正常 |\r",
            "---\r",
            "```swift\r",
            "let ok = true\r",
            "```"
        ].joined(separator: "\n")

        let kinds = MiloMarkdownInspector.blockKinds(for: md)
        XCTAssertTrue(kinds.contains(.heading))
        XCTAssertTrue(kinds.contains(.checklist))
        XCTAssertTrue(kinds.contains(.quote))
        XCTAssertTrue(kinds.contains(.table))
        XCTAssertTrue(kinds.contains(.divider))
        XCTAssertTrue(kinds.contains(.code))

        let hitCount = MiloMarkdownInspector.countHighlights(in: "Hello 🚀 Swift 和 swift 并发", query: "swift")
        XCTAssertEqual(hitCount, 2)
    }

    @MainActor
    func testFuzzyMatcherPinyinCacheAndTokenFormatting() {
        let exactish = FuzzyMatcher.score(query: "arch", candidate: "arch_service")
        let scattered = FuzzyMatcher.score(query: "arch", candidate: "a_long_random_chain_here")
        XCTAssertGreaterThan(exactish, scattered)

        let k1 = PinyinIndexer.sortKey("架构师")
        let k2 = PinyinIndexer.sortKey("架构师")
        XCTAssertFalse(k1.isEmpty)
        XCTAssertEqual(k1, k2)

        let store = AppStore(inMemory: true)
        XCTAssertEqual(store.formatTokenCount(1500), "1.5K")
        XCTAssertEqual(store.formatTokenCount(9900), "9.9K")
        XCTAssertEqual(store.formatTokenCount(12000), "12K")
    }

    @MainActor
    func testCleanProductionInitialStateHasZeroDemoPollution() {
        let prod = SeedData.createProductionInitialState()
        XCTAssertTrue(prod.projects.isEmpty, "Production initial state must not pre-populate demo projects")
        XCTAssertEqual(prod.sessions.count, 1)
        XCTAssertEqual(prod.sessions[0].title, "新对话")
        XCTAssertTrue(prod.sessions[0].messages.isEmpty)
        XCTAssertEqual(prod.quota.tokenBalanceLabel, "0")
        XCTAssertEqual(prod.quota.drawingCredits, 0)
        XCTAssertEqual(prod.localCacheBytes, 0)
        XCTAssertTrue(prod.scheduledTasks.isEmpty)
        XCTAssertTrue(prod.botConversations.allSatisfy { $0.messages.isEmpty && $0.unreadCount == 0 })
        XCTAssertEqual(prod.dockItems.first { $0.id == SeedData.coreBotId }?.badgeCount ?? -1, 0)
        for b in prod.bots {
            XCTAssertFalse(b.workspacePath.hasPrefix("/Users/"))
        }
    }

    func testReasoningTraceCommandCleaningThinkingSnippetsAndHeader() {
        XCTAssertEqual(
            MiloProcessTraceHelper.cleanCommandPreview("/bin/zsh -lc 'go clean -cache'"),
            "go clean -cache"
        )
        XCTAssertEqual(
            MiloProcessTraceHelper.cleanCommandPreview("bash -c \"ls -la /Users/demo/Documents\""),
            "ls -la ~/Documents"
        )
        XCTAssertEqual(
            MiloProcessTraceHelper.cleanCommandPreview("run_command git status -sb"),
            "git status -sb"
        )

        let snippet = MiloProcessTraceHelper.extractLatestThinkingSnippet("## 第一步\n先检查 **缓存** 目录 `~/Library`\n\n```\n---")
        XCTAssertEqual(snippet, "先检查 缓存 目录 ~/Library")

        let step1 = BotProcessStep(
            title: "终端命令执行",
            command: "/bin/zsh -lc 'uv cache clean'",
            durationLabel: "运行中",
            outputLog: "",
            isWarning: false,
            uid: "st_1"
        )
        let step2 = BotProcessStep(
            title: "终端命令执行",
            command: "/bin/zsh -lc 'npm cache clean --force'",
            durationLabel: "exit 0",
            outputLog: "",
            isWarning: false,
            uid: "st_2"
        )

        let waitHeader = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: true,
            msgText: "",
            thinkingRaw: "",
            steps: []
        )
        XCTAssertEqual(waitHeader.title, "思考中")
        XCTAssertEqual(waitHeader.rightMeta, "")

        let thinkHeader = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: true,
            msgText: "",
            thinkingRaw: "先统计 Homebrew 与 uv 缓存占用",
            steps: [],
            isExpanded: false
        )
        XCTAssertEqual(thinkHeader.title, "思考 · 先统计 Homebrew 与 uv 缓存占用")
        XCTAssertEqual(thinkHeader.rightMeta, "")

        let thinkExpandedHeader = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: true,
            msgText: "",
            thinkingRaw: "先统计 Homebrew 与 uv 缓存占用",
            steps: [],
            isExpanded: true
        )
        XCTAssertEqual(thinkExpandedHeader.title, "思考中")

        XCTAssertFalse(
            MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: true, displayedText: "", thinkingRaw: "", steps: [],
                manuallyExpanded: false, manuallyCollapsedLive: false
            )
        )
        XCTAssertFalse(
            MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: true, displayedText: "", thinkingRaw: "先分析", steps: [],
                manuallyExpanded: false, manuallyCollapsedLive: false
            )
        )
        XCTAssertFalse(
            MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: true, displayedText: "", thinkingRaw: "先分析", steps: [step1, step2],
                manuallyExpanded: false, manuallyCollapsedLive: false
            )
        )
        XCTAssertFalse(
            MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: true, displayedText: "正文已开始", thinkingRaw: "先分析", steps: [],
                manuallyExpanded: false, manuallyCollapsedLive: false
            )
        )
        XCTAssertTrue(
            MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: true, displayedText: "", thinkingRaw: "先分析", steps: [step1, step2],
                manuallyExpanded: true, manuallyCollapsedLive: false
            )
        )
        XCTAssertTrue(
            MiloProcessTraceHelper.resolveEffectiveProcessExpanded(
                isStreaming: false, displayedText: "正文已开始", thinkingRaw: "先分析", steps: [],
                manuallyExpanded: true, manuallyCollapsedLive: false
            )
        )
        XCTAssertNil(
            MiloProcessTraceHelper.resolveBottomStreamingHint(
                isStreaming: true, displayedText: "", thinkingRaw: "", steps: [], hasInlineTools: false
            )
        )
        XCTAssertNil(
            MiloProcessTraceHelper.resolveBottomStreamingHint(
                isStreaming: true, displayedText: "正文流式输出中", thinkingRaw: "思路", steps: [], hasInlineTools: false
            )
        )

        // Pairing offer URI filter must reject internal milo://notify deep links
        XCTAssertFalse(MiloDaemonClient.isPairingOfferInput("milo://notify/bot/x_agent?kind=bot_reply"))
        XCTAssertNil(MiloDaemonClient.decodePairingOfferURI("milo://notify/bot/x_agent?kind=bot_reply", rejectExpired: false))
        XCTAssertTrue(MiloDaemonClient.isPairingOfferInput("milo://pair#offer=abc"))

        let stepHeader = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: true,
            msgText: "",
            thinkingRaw: "先统计",
            steps: [step1, step2]
        )
        XCTAssertEqual(stepHeader.title, "终端命令 · npm cache clean --force")
        XCTAssertEqual(stepHeader.rightMeta, "第 2 步")

        let doneExitZero = MiloProcessTraceHelper.processHeaderPresentation(
            isStreaming: false,
            msgText: "已完成缓存清理。",
            thinkingRaw: "先统计",
            steps: [step1, step2]
        )
        XCTAssertFalse(doneExitZero.isFatalError)
        XCTAssertEqual(doneExitZero.title, "已思考 · 运行 2 条命令")
        XCTAssertEqual(doneExitZero.rightMeta, "")
    }

    @MainActor
    func testDefaultModelAndPermissionIsolationAndBlankSessionReuse() {
        let store = AppStore(inMemory: true)
        store.setDefaultModelSelection(providerName: "ChatGPT", modelName: "GPT-5.4 Pro", effort: .MAX, fastMode: true)
        store.setDefaultPermission(.FULL_ACCESS)
        XCTAssertEqual(store.state.defaultProviderName, "ChatGPT")
        XCTAssertEqual(store.state.defaultModelName, "GPT-5.4 Pro")
        XCTAssertEqual(store.state.defaultModelPermission, .FULL_ACCESS)

        // Modifying a specific session must not pollute global defaults
        let existing = store.createSession(projectId: nil, title: "历史对话")
        store.setActiveSessionModelConfig(
            providerName: "Claude",
            modelName: "Claude 4.6 Opus",
            effort: .LOW,
            permission: .READ_ONLY,
            targetSessionId: existing.id,
            planMode: true
        )
        XCTAssertEqual(store.state.defaultProviderName, "ChatGPT")
        XCTAssertEqual(store.state.defaultModelName, "GPT-5.4 Pro")
        XCTAssertEqual(store.state.defaultModelPermission, .FULL_ACCESS)

        // Reusing an untouched blank standalone session picks up updated system defaults
        let blank = store.createSession(projectId: nil, title: "新对话")
        store.setDefaultModelSelection(providerName: "Antigravity", modelName: "Gemini 3.1 Pro", effort: .HIGH, fastMode: false)
        store.setDefaultPermission(.APPROVAL)
        let reused = store.openOrReuseBlankStandaloneSession()
        XCTAssertEqual(reused.id, blank.id)
        XCTAssertEqual(reused.providerName, "Antigravity")
        XCTAssertEqual(reused.modelName, "Gemini 3.1 Pro")
        XCTAssertEqual(reused.permission, .APPROVAL)
    }

    @MainActor
    func testAttachmentMetadataSyncPreservationResolverAndMarkdownMedia() throws {
        // 1. WireAttachment backward/forward Codable round-trip + size/ext helpers
        let legacyJSON = #"{"id":"att_legacy","kind":"FILE","name":"report.pdf","uriString":"/v1/attachments/report.pdf"}"#
        let decodedLegacy = try JSONDecoder().decode(WireAttachment.self, from: Data(legacyJSON.utf8)).toDomain()
        XCTAssertEqual(decodedLegacy.id, "att_legacy")
        XCTAssertNil(decodedLegacy.remotePath)
        XCTAssertEqual(decodedLegacy.inferredFileExtension, "PDF")

        let modern = ComposerAttachment(
            id: "att_mod",
            kind: .VIDEO,
            name: "demo clip.mp4",
            uriString: "/tmp/demo clip.mp4",
            remotePath: "/v1/attachments/demo_clip.mp4",
            mimeType: "video/mp4",
            sizeBytes: 2 * 1024 * 1024
        )
        let roundTripped = try JSONDecoder().decode(
            WireAttachment.self,
            from: JSONEncoder().encode(WireAttachment.fromDomain(modern))
        ).toDomain()
        XCTAssertEqual(roundTripped, modern)
        XCTAssertNotNil(roundTripped.formattedSizeLabel)

        // 2. MiloAttachmentResolver resolves percent-encoded file:// URLs with spaces & CJK
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("milo_att_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let localFile = tmpDir.appendingPathComponent("测试 截图.png")
        try Data([0x89, 0x50, 0x4E, 0x47]).write(to: localFile)

        let resolvedLocal = MiloAttachmentResolver.shared.localFileURL(for: localFile.absoluteString)
        XCTAssertEqual(resolvedLocal?.path, localFile.path)

        // 3. AppStore preserves readable local file:// uriString when delta sync returns /v1/attachments/...
        let store = AppStore(inMemory: true)
        let sess = store.createSession(projectId: nil, title: "附件同步测试")
        let localAtt = ComposerAttachment(
            id: "att_sync_1",
            kind: .IMAGE,
            name: "测试 截图.png",
            uriString: localFile.absoluteString,
            remotePath: "/v1/attachments/test_shot.png",
            mimeType: "image/png",
            sizeBytes: 4
        )
        store.sendChatMessage("查看图片", attachments: [localAtt], targetSessionId: sess.id)
        let msgId = store.state.sessions.first { $0.id == sess.id }!.messages.first!.id

        let deltaDict: [String: Any] = [
            "rev": 500,
            "kind": "session",
            "session": [
                "id": sess.id,
                "title": "附件同步测试",
                "providerName": sess.providerName,
                "modelName": sess.modelName,
                "reasoningEffort": sess.reasoningEffort.rawValue,
                "messages": [
                    [
                        "id": msgId,
                        "isUser": true,
                        "text": "查看图片",
                        "timestamp": "刚刚",
                        "attachments": [
                            [
                                "id": "att_sync_1",
                                "kind": "IMAGE",
                                "name": "测试 截图.png",
                                "uriString": "/v1/attachments/test_shot.png"
                            ]
                        ]
                    ]
                ]
            ]
        ]
        let deltaData = try JSONSerialization.data(withJSONObject: deltaDict)
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: deltaData))
        let syncedAtt = store.state.sessions.first { $0.id == sess.id }!.messages.first!.attachments.first!
        XCTAssertEqual(syncedAtt.uriString, localFile.absoluteString)
        XCTAssertEqual(syncedAtt.remotePath, "/v1/attachments/test_shot.png")

        // 4. Markdown parser splits inline/standalone ![alt](url) into .media blocks
        let md = "第一段文字 ![架构图](/v1/attachments/arch.png) 后续说明\n\n![演示](/v1/attachments/clip.mp4)"
        let kinds = MiloMarkdownInspector.blockKinds(for: md)
        XCTAssertEqual(kinds, [.paragraph, .media, .paragraph, .media])
    }

    @MainActor
    func testNativeSubagentWireRoundTripAndConversationLinkNavigation() throws {
        let store = AppStore(inMemory: true)
        let parent = store.createSession(projectId: nil, title: "原生多代理父会话")
        let convUuid = "ad67f343-b068-4554-bcd2-154692279edc"

        let deltaDict: [String: Any] = [
            "rev": 901,
            "kind": "subagentsSpawned",
            "sessions": [
                [
                    "id": "sa_native_mac_1",
                    "title": "中文新闻调研 Neon",
                    "groupLabel": "今天",
                    "providerName": "Antigravity",
                    "modelName": "Gemini 4 Neon",
                    "updatedAt": "进行中",
                    "parentSessionId": parent.id,
                    "subagentStatus": "RUNNING",
                    "subagentRoleBadge": "中文新闻调研 Neon",
                    "isolationBadge": "并行子代理",
                    "isRunning": true,
                    "providerSessionId": convUuid,
                    "messages": []
                ]
            ]
        ]
        let deltaData = try JSONSerialization.data(withJSONObject: deltaDict)
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: deltaData))

        let subs = store.subagentsForParent(parent.id)
        XCTAssertEqual(subs.count, 1)
        XCTAssertEqual(subs.first?.providerSessionId, convUuid)
        XCTAssertEqual(subs.first?.subagentStatus, .RUNNING)

        XCTAssertTrue(store.openConversationLink("conversation://\(convUuid)"))
        XCTAssertEqual(store.activeSession()?.id, "sa_native_mac_1")
    }

    @MainActor
    func testFailedSubagentRedDotClearsOnViewAndStaysClearedAfterSwitchAway() throws {
        let store = AppStore(inMemory: true)
        let other = store.createSession(projectId: nil, title: "其他会话")
        let parent = store.createSession(projectId: nil, title: "含失败子代理的父会话")
        store.selectSession(other.id)

        let deltaDict: [String: Any] = [
            "rev": 950,
            "kind": "sessionUpsert",
            "session": [
                "id": "sa_failed_mac_1",
                "title": "盲审 · GPT-6.2-Sol",
                "groupLabel": "今天",
                "providerName": "ChatGPT",
                "modelName": "GPT-6.2-Sol",
                "updatedAt": "出错",
                "parentSessionId": parent.id,
                "subagentStatus": "FAILED",
                "isRunning": false,
                "hasUnreadCompletion": true,
                "messages": []
            ]
        ]
        let deltaData = try JSONSerialization.data(withJSONObject: deltaDict)
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: deltaData))

        // Unread FAILED child shows red dot while parent is not viewed
        let parentBefore = try XCTUnwrap(store.state.sessions.first { $0.id == parent.id })
        XCTAssertEqual(store.sessionActivityState(parentBefore), .FAILED)

        // Opening parent clears unread flag on FAILED child and removes red dot while preserving FAILED status
        store.selectSession(parent.id)
        let childViewed = try XCTUnwrap(store.state.sessions.first { $0.id == "sa_failed_mac_1" })
        XCTAssertFalse(childViewed.hasUnreadCompletion)
        XCTAssertEqual(childViewed.subagentStatus, .FAILED)
        let parentViewed = try XCTUnwrap(store.state.sessions.first { $0.id == parent.id })
        XCTAssertEqual(store.sessionActivityState(parentViewed), .NONE)

        // Switching away must NOT bring the red dot back
        store.selectSession(other.id)
        let parentAfterSwitch = try XCTUnwrap(store.state.sessions.first { $0.id == parent.id })
        XCTAssertEqual(store.sessionActivityState(parentAfterSwitch), .NONE)

        // Remote archive delta for currently active session falls back cleanly to an unarchived session
        store.selectSession(parent.id)
        let archiveDeltaDict: [String: Any] = [
            "rev": 951,
            "kind": "sessionUpsert",
            "session": [
                "id": parent.id,
                "title": parent.title,
                "groupLabel": "今天",
                "providerName": parent.providerName,
                "modelName": parent.modelName,
                "updatedAt": "刚刚",
                "isArchived": true,
                "subagentStatus": "COMPLETED",
                "messages": []
            ]
        ]
        let archiveDeltaData = try JSONSerialization.data(withJSONObject: archiveDeltaDict)
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: archiveDeltaData))
        XCTAssertNotEqual(store.state.activeSessionId, parent.id)
    }

    @MainActor
    func testPanelNewPinnableTilesRoutingAndLegacyMigration() throws {
        let store = AppStore(inMemory: true)
        let featureTargets = Set(store.state.pinnableTiles.filter { $0.kind == .FEATURE }.map(\.targetId))
        XCTAssertTrue(featureTargets.contains("feat_projects"))
        XCTAssertTrue(featureTargets.contains("feat_chief"))
        XCTAssertTrue(featureTargets.contains("feat_scheduled_tasks"))
        XCTAssertTrue(featureTargets.contains("feat_miniprograms"))
        XCTAssertTrue(featureTargets.contains("feat_drawing"))
        XCTAssertTrue(featureTargets.contains("feat_voice"))
        XCTAssertTrue(featureTargets.contains("feat_sandbox"))
        XCTAssertTrue(featureTargets.contains("feat_research"))
        XCTAssertFalse(store.state.miniPrograms.contains { $0.id == "mp_bench" })

        let projectsTile = try XCTUnwrap(store.state.pinnableTiles.first { $0.targetId == "feat_projects" })
        let chiefTile = try XCTUnwrap(store.state.pinnableTiles.first { $0.targetId == "feat_chief" })
        let tasksTile = try XCTUnwrap(store.state.pinnableTiles.first { $0.targetId == "feat_scheduled_tasks" })
        let mpTile = try XCTUnwrap(store.state.pinnableTiles.first { $0.targetId == "feat_miniprograms" })

        XCTAssertTrue(store.pinTileToDock(projectsTile))
        XCTAssertTrue(store.pinTileToDock(chiefTile))
        XCTAssertTrue(store.pinTileToDock(tasksTile))
        XCTAssertTrue(store.pinTileToDock(mpTile))

        store.selectDockItem("dock_feat_projects")
        XCTAssertEqual(store.state.activeDockId, SeedData.coreChatId)
        XCTAssertEqual(store.state.chatSubPage, .PROJECTS_HUB)

        store.selectDockItem("dock_feat_scheduled_tasks")
        XCTAssertEqual(store.state.activeDockId, SeedData.coreChatId)
        XCTAssertEqual(store.state.chatSubPage, .SCHEDULED_TASKS)

        store.selectDockItem("dock_feat_miniprograms")
        XCTAssertEqual(store.state.activeDockId, "dock_feat_miniprograms")
        XCTAssertEqual(PanelSection(rawSection: store.state.activePanelSection), .miniPrograms)

        store.selectDockItem("dock_feat_chief")
        XCTAssertEqual(store.state.activeDockId, SeedData.coreBotId)
        XCTAssertEqual(store.state.activeBotConversationId, store.chiefConversationId())

        // Legacy persisted JSON with only old 4 feature tiles and deprecated modelBenchmarkTool key
        // must decode cleanly and backfill the 4 new feature tiles.
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("milo_legacy_panel_\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let stateURL = tmpDir.appendingPathComponent("state_v1.json")

        var legacyState = SeedData.createInitialState()
        legacyState.pinnableTiles = legacyState.pinnableTiles.filter {
            $0.kind == .PROJECT || ["feat_drawing", "feat_voice", "feat_sandbox", "feat_research"].contains($0.targetId)
        }
        let encoded = try JSONEncoder().encode(legacyState)
        var obj = try XCTUnwrap(try JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        obj["modelBenchmarkTool"] = [
            "id": "mp_bench",
            "name": "模型测速",
            "category": "性能",
            "summary": "首字延迟横向对比",
            "icon": "GLOBE",
            "accentColor": "#B45309"
        ]
        try JSONSerialization.data(withJSONObject: obj).write(to: stateURL)

        let migrated = AppStore(inMemory: false, storageURLOverride: stateURL)
        let migratedTargets = Set(migrated.state.pinnableTiles.filter { $0.kind == .FEATURE }.map(\.targetId))
        XCTAssertTrue(migratedTargets.contains("feat_projects"))
        XCTAssertTrue(migratedTargets.contains("feat_chief"))
        XCTAssertTrue(migratedTargets.contains("feat_scheduled_tasks"))
        XCTAssertTrue(migratedTargets.contains("feat_miniprograms"))
    }

    @MainActor
    func testChiefAvatarResolutionAndPanelTileCleanlinessGate() throws {
        let store = AppStore(inMemory: true)
        let initial = store.chiefAvatarStyleAndColor()
        let chief = try XCTUnwrap(store.resolveChiefBot())
        XCTAssertEqual(initial.style, chief.avatarStyle)
        XCTAssertEqual(initial.color, chief.avatarColor)

        XCTAssertTrue(store.updateBotAvatar(chief.id, avatarStyle: .SHIBA_INU, avatarColor: "#E68A15"))
        let updated = store.chiefAvatarStyleAndColor()
        XCTAssertEqual(updated.style, .SHIBA_INU)
        XCTAssertEqual(updated.color, "#E68A15")

        // Fallback when bot list is empty
        var emptyState = store.state
        emptyState.bots = []
        let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("milo_chief_fallback_\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let stateURL = tmpDir.appendingPathComponent("state.json")
        try JSONEncoder().encode(emptyState).write(to: stateURL)
        let emptyStore = AppStore(inMemory: false, storageURLOverride: stateURL)
        let fallback = emptyStore.chiefAvatarStyleAndColor()
        XCTAssertEqual(fallback.style, .WISE_OWL)
        XCTAssertEqual(fallback.color, "#171922")

        // Static source gate: Panel tiles omit subtitles and Chief shortcuts render BotAvatarView
        let testFileURL = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFileURL.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let panelSrc = try String(contentsOf: desktopRoot.appendingPathComponent("Sources/MiloCore/Views/Panel/PanelAndStudiosView.swift"), encoding: .utf8)
        let railSrc = try String(contentsOf: desktopRoot.appendingPathComponent("Sources/MiloCore/Views/Sidebar/ActivityRailView.swift"), encoding: .utf8)
        let sidebarSrc = try String(contentsOf: desktopRoot.appendingPathComponent("Sources/MiloCore/Views/Sidebar/SidebarView.swift"), encoding: .utf8)

        XCTAssertFalse(panelSrc.contains("localizedPanelTileSubtitle"), "Panel tile cards should not render subtitles")
        XCTAssertFalse(panelSrc.contains("subtitleOverride"), "Panel tile cards should not take subtitleOverride")
        XCTAssertTrue(panelSrc.contains("BotAvatarView("), "Panel Chief tiles and dock slots should render Chief's BotAvatarView")
        XCTAssertTrue(railSrc.contains("BotAvatarView("), "ActivityRailView should render Chief's BotAvatarView when pinned")
        XCTAssertTrue(sidebarSrc.contains("BotAvatarView("), "SidebarPinnedStudioRow should render Chief's BotAvatarView when pinned")
        XCTAssertFalse(panelSrc.contains("项订阅均值"), "ObsidianQuotaHeroCard must not display averaged subscription text")
        XCTAssertFalse(panelSrc.contains("多订阅综合均值"), "ObsidianQuotaHeroCard must not display combined average text")
        XCTAssertFalse(panelSrc.contains("总览可用额度"), "ObsidianQuotaHeroCard must stay minimal with weekly model rows only")
        XCTAssertTrue(panelSrc.contains("resolveWeeklyRemainingPercent("), "ObsidianQuotaHeroCard must display weekly model quotas")

        let claude = ProviderSubscriptionState(
            provider: "Claude",
            cliLabel: "claude",
            planLabel: "Claude Pro",
            windowRemainingPercent: 45,
            windowResetLabel: "5h 余 45%",
            isEnabled: true,
            authenticated: true,
            hasQuotaWindow: true,
            quotaWindows: [
                QuotaWindowItem(id: "5h", label: "5 小时余量", shortLabel: "5h", remainingPercent: 45, resetLabel: "2 小时后重置"),
                QuotaWindowItem(id: "weekly", label: "周余量", shortLabel: "周", remainingPercent: 89, resetLabel: "5 天后重置"),
            ]
        )
        XCTAssertEqual(resolveWeeklyRemainingPercent(claude), 89)

        let agy = ProviderSubscriptionState(
            provider: "Antigravity",
            cliLabel: "agy",
            planLabel: "Google AI Ultra",
            windowRemainingPercent: 40,
            windowResetLabel: "",
            isEnabled: true,
            authenticated: true,
            hasQuotaWindow: true,
            quotaWindows: [
                QuotaWindowItem(id: "gemini_5h", label: "Gemini 5 小时", shortLabel: "5h", remainingPercent: 40, resetLabel: ""),
                QuotaWindowItem(id: "gemini_weekly", label: "Gemini 周余量", shortLabel: "周", remainingPercent: 72, resetLabel: ""),
                QuotaWindowItem(id: "3p_weekly", label: "Claude/GPT 周余量", shortLabel: "3P 周", remainingPercent: 18, resetLabel: ""),
            ]
        )
        XCTAssertEqual(resolveWeeklyRemainingPercent(agy), 72)
    }

    func testAttachmentPosterScoringAndLightboxGalleryRequest() throws {
        // Candidate poster timestamps avoid 0.0s fade-from-black intros for long videos
        let longCandidates = MiloAttachmentResolver.candidateVideoPosterSeconds(durationSeconds: 30.0)
        XCTAssertTrue(longCandidates.count >= 4)
        XCTAssertTrue(longCandidates.allSatisfy { $0 >= 0.0 && $0 < 30.0 })
        XCTAssertGreaterThan(longCandidates[0], 0.5)
        XCTAssertEqual(longCandidates.last, 0.0)

        let shortCandidates = MiloAttachmentResolver.candidateVideoPosterSeconds(durationSeconds: 0.4)
        XCTAssertFalse(shortCandidates.isEmpty)

        // Helper to render synthetic CGImage (solid black vs high-contrast stripes)
        func makeImage(pattern: (Int, Int) -> (UInt8, UInt8, UInt8)) throws -> CGImage {
            let w = 48
            let h = 32
            var bytes = [UInt8](repeating: 255, count: w * h * 4)
            for y in 0..<h {
                for x in 0..<w {
                    let (r, g, b) = pattern(x, y)
                    let idx = (y * w + x) * 4
                    bytes[idx] = r
                    bytes[idx + 1] = g
                    bytes[idx + 2] = b
                    bytes[idx + 3] = 255
                }
            }
            let cs = CGColorSpaceCreateDeviceRGB()
            let ctx = try XCTUnwrap(CGContext(
                data: &bytes,
                width: w,
                height: h,
                bitsPerComponent: 8,
                bytesPerRow: w * 4,
                space: cs,
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
            ))
            return try XCTUnwrap(ctx.makeImage())
        }

        let blackImg = try makeImage { _, _ in (2, 2, 2) }
        let blackEval = MiloAttachmentResolver.scorePosterCGImage(blackImg)
        XCTAssertFalse(blackEval.acceptable, "Pure black frame must be rejected as video poster")

        let uniformGray = try makeImage { _, _ in (128, 128, 128) }
        let grayEval = MiloAttachmentResolver.scorePosterCGImage(uniformGray)
        XCTAssertFalse(grayEval.acceptable, "Uniform flat frame must be rejected as video poster")

        let texturedImg = try makeImage { x, y in
            if (x / 6 + y / 4) % 2 == 0 {
                return (220, 140, 60)
            } else {
                return (35, 70, 140)
            }
        }
        let texEval = MiloAttachmentResolver.scorePosterCGImage(texturedImg)
        XCTAssertTrue(texEval.acceptable, "Textured high-contrast frame must be accepted as video poster")
        XCTAssertGreaterThan(texEval.score, blackEval.score)

        // AttachmentLightboxRequest clamps out-of-range initialIndex safely
        let a1 = ComposerAttachment(id: "att_1", kind: .IMAGE, name: "one.png")
        let a2 = ComposerAttachment(id: "att_2", kind: .VIDEO, name: "two.mp4")
        let reqHigh = AttachmentLightboxRequest(attachments: [a1, a2], initialIndex: 99)
        XCTAssertEqual(reqHigh.initialIndex, 1)
        XCTAssertEqual(reqHigh.attachments.count, 2)

        let reqNeg = AttachmentLightboxRequest(attachments: [a1, a2], initialIndex: -5)
        XCTAssertEqual(reqNeg.initialIndex, 0)

        let reqEmpty = AttachmentLightboxRequest(attachments: [], initialIndex: 3)
        XCTAssertEqual(reqEmpty.initialIndex, 0)
    }

    func testBorderlessRailAndDepthBlurSidebarParityGate() throws {
        let pkgRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let viewsDir = pkgRoot.appendingPathComponent("Sources/MiloCore/Views")

        let railSrc = try String(contentsOf: viewsDir.appendingPathComponent("Sidebar/ActivityRailView.swift"), encoding: .utf8)
        XCTAssertTrue(railSrc.contains("borderlessActivePillFill"), "ActivityRailView must render borderless soft active pills")
        XCTAssertFalse(railSrc.contains("matchedGeometryEffect(id: \"miloRailActivePill\""), "ActivityRailView must snap active pill directly without gliding trail")
        XCTAssertFalse(railSrc.contains(".animation(MiloMotion.snappySpring, value: state.activeDockId)"), "ActivityRailView must not spring-glide dock active selection")
        XCTAssertTrue(railSrc.contains(".buttonStyle(.miloDock)"), "ActivityRailView navigation items must use direct zero-trail .miloDock style")
        XCTAssertFalse(railSrc.contains("isActive && !palette.isDark ? palette.border"), "Active rail pill must remain borderless")

        let rootSrc = try String(contentsOf: viewsDir.appendingPathComponent("MiloRootView.swift"), encoding: .utf8)
        XCTAssertTrue(rootSrc.contains("SidebarDepthBlurModifier"), "MiloRootView must use crisp depth sidebar reveal modifier")
        XCTAssertTrue(rootSrc.contains(".transition(.miloDepthBlurSidebar)"), "SidebarView must transition with depth reveal")
        XCTAssertFalse(rootSrc.contains(".blur(radius:"), "MiloRootView must never apply raw .blur(radius:) over sidebar text")

        let sidebarSrc = try String(contentsOf: viewsDir.appendingPathComponent("Sidebar/SidebarView.swift"), encoding: .utf8)
        XCTAssertTrue(sidebarSrc.contains(".ultraThinMaterial"), "SidebarView must render translucent frosted material backdrop")
    }

    @MainActor
    func testGlobalSearchNineCategoriesArtworkSyncAndPanelEntry() throws {
        let store = AppStore(inMemory: true)
        MiloL10n.setCurrent(.zhCN)

        // 1. Exact 9 categories: 图像 (not 绘画) + separated 任务 / 小程序 / 工具
        XCTAssertEqual(
            SearchCategory.allCases.map(\.label),
            ["全部", "聊天", "Bot", "图像", "文档", "项目", "任务", "小程序", "工具"]
        )

        // 2. Non-overlapping Tools tab excludes dedicated-tab features
        let toolsOnly = store.searchWorkspace(query: "", category: .TOOLS)
        let studioTargets = Set(toolsOnly.tools.compactMap { $0.tile?.targetId })
        XCTAssertFalse(studioTargets.contains("feat_projects"))
        XCTAssertFalse(studioTargets.contains("feat_chief"))
        XCTAssertFalse(studioTargets.contains("feat_scheduled_tasks"))
        XCTAssertFalse(studioTargets.contains("feat_miniprograms"))
        XCTAssertTrue(studioTargets.contains("feat_drawing"))
        XCTAssertTrue(toolsOnly.tools.contains { $0.kind == .PLUGIN })

        // 3. Wire decoding & store sync for studioArtworks (snapshot + delta upsert + delete)
        let artworkJson = """
        {"rev":10,"kind":"studioArtwork","studioArtwork":{"id":"art_mac_1","prompt":"瓷白极简建筑","style":"建筑摄影","ratio":"16:9","fileName":"porcelain.png","downloadPath":"/v1/attachments/porcelain.png","createdAtMs":5000}}
        """.data(using: .utf8)!
        let delta = try JSONDecoder().decode(WireDeltaPatch.self, from: artworkJson)
        store.applyRemoteDelta(delta)
        XCTAssertEqual(store.studioArtworks.count, 1)
        XCTAssertEqual(store.studioArtworks.first?.id, "art_mac_1")

        // Attach same downloadPath to a chat session + PDF + diff file and verify dedup + document hits
        let testSession = ChatSession(
            id: "sess_mac_search",
            title: "桌面检索联调",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Claude 4.6 Opus",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(
                    id: "m_mac_1",
                    isUser: true,
                    text: "请对比瓷白极简建筑渲染和规范文档",
                    timestamp: "刚刚",
                    attachments: [
                        ComposerAttachment(id: "att_img", kind: .IMAGE, name: "porcelain.png", remotePath: "/v1/attachments/porcelain.png"),
                        ComposerAttachment(id: "att_pdf", kind: .FILE, name: "design_spec.pdf", mimeType: "application/pdf")
                    ],
                    runDiffCard: BotRunDiffCard(
                        summary: "search upgrade",
                        files: [BotDiffFile(path: "Sources/MiloCore/SearchEngine.swift", additions: 18, deletions: 2, diffSnippet: "+func searchWorkspace()")]
                    )
                )
            ],
            providerName: "Claude",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        store.state.sessions.insert(testSession, at: 0)

        let imgAll = store.searchWorkspace(query: "瓷白极简建筑", category: .IMAGES)
        XCTAssertEqual(imgAll.images.count, 1, "Duplicate remotePath between studioArtwork and chat image must deduplicate to AI 绘画")
        XCTAssertEqual(imgAll.images.first?.source, .STUDIO_ARTWORK)

        let imgConvOnly = store.searchWorkspace(
            query: "瓷白极简建筑",
            category: .IMAGES,
            filters: SearchFilterOptions(imageScope: .CONVERSATION_ONLY)
        )
        XCTAssertEqual(imgConvOnly.images.count, 1)
        XCTAssertEqual(imgConvOnly.images.first?.source, .CHAT_ATTACHMENT)

        let docPdf = store.searchWorkspace(query: "design_spec.pdf", category: .DOCUMENTS)
        XCTAssertEqual(docPdf.documents.count, 1)
        XCTAssertEqual(docPdf.documents.first?.extensionBadge, "PDF")

        let docDiff = store.searchWorkspace(query: "SearchEngine.swift", category: .DOCUMENTS)
        XCTAssertEqual(docDiff.documents.count, 1)

        // 4. Bot topic & sideChat message search + recentSearches + drawing prompt handoff
        if var firstConv = store.state.botConversations.first {
            firstConv.topics.append(
                BotGroupTopic(
                    id: "tp_mac_search",
                    title: "压测专题",
                    messages: [BotChatBubble(id: "bb_mac_tp", isFromUser: false, text: "全栈搜索延迟 4.2ms", timestamp: "刚刚", createdAtMs: 7000)]
                )
            )
            firstConv.sideChats.append(
                BotSideChat(
                    id: "sc_mac_search",
                    title: "支线讨论",
                    messages: [BotChatBubble(id: "bb_mac_sc", isFromUser: false, text: "支线回归用例全绿", timestamp: "刚刚", createdAtMs: 7500)]
                )
            )
            store.state.botConversations[0] = firstConv
            let botTopic = store.searchWorkspace(query: "4.2ms", category: .BOTS)
            XCTAssertTrue(botTopic.botMessages.contains { $0.topicId == "tp_mac_search" && $0.bubbleId == "bb_mac_tp" })
            let botSide = store.searchWorkspace(query: "回归用例全绿", category: .BOTS)
            XCTAssertTrue(botSide.botMessages.contains { $0.sideChatId == "sc_mac_search" && $0.bubbleId == "bb_mac_sc" })
        }

        // Delete artwork delta removes it cleanly
        let delJson = """
        {"rev":11,"kind":"studioArtworkDeleted","deletedArtworkId":"art_mac_1"}
        """.data(using: .utf8)!
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: delJson))
        XCTAssertTrue(store.studioArtworks.isEmpty)

        // Recent searches dedup & cap at 8
        for i in 0..<10 { store.recordRecentSearch("term_\(i)") }
        XCTAssertEqual(store.recentSearches.count, 8)
        XCTAssertEqual(store.recentSearches.first, "term_9")
        store.recordRecentSearch("TERM_4")
        XCTAssertEqual(store.recentSearches.first, "TERM_4")
        XCTAssertEqual(store.recentSearches.count, 8)
        store.removeRecentSearch("term_4")
        XCTAssertFalse(store.recentSearches.contains { $0.caseInsensitiveCompare("term_4") == .orderedSame })
        store.clearRecentSearches()
        XCTAssertTrue(store.recentSearches.isEmpty)

        // Drawing CTA handoff sets prompt and opens drawing studio preview
        store.openDrawingStudioWithPrompt("水墨竹林")
        XCTAssertEqual(store.studioStrings["ai_prompt"], "水墨竹林")
        XCTAssertTrue(
            store.pendingPanelPreviewTileId == "feat_drawing" || store.state.activeDockId == "dock_feat_drawing"
        )
    }

    func testQuotaFormatterCompactLabelsAndNeverResettingSoon() {
        defer { MiloL10n.setCurrent(.zhCN) }

        MiloL10n.setCurrent(.zhCN)
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "Claude", rawPlan: "Claude Pro"), "Pro")
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "Claude", rawPlan: "Claude Max 20x"), "Max 20x")
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "ChatGPT", rawPlan: "ChatGPT Plus"), "Plus")
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "Antigravity", rawPlan: "Google AI Ultra"), "Ultra")
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "Antigravity", rawPlan: "Antigravity"), "")
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "OpenCode", rawPlan: "OpenCode 免费"), "免费")
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "DeepSeek", rawPlan: "API Key 按需"), "API")

        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "5h", rawLabel: "5 小时余量"), "5 小时")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "weekly", rawLabel: "周余量"), "每周")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "gemini_5h", rawLabel: "Gemini 5 小时"), "Gemini 5h")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "gemini_weekly", rawLabel: "Gemini 周余量"), "Gemini 周")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "3p_weekly", rawLabel: "Claude/GPT 周余量"), "Claude/GPT 周")

        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("即将重置"), "")
        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("Resetting soon"), "")
        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("待刷新"), "")
        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("9 小时 2 分后重置"), "9h 2m")
        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("6 天 16 小时后重置"), "6d 16h")
        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("42s"), "42s")
        XCTAssertEqual(MiloQuotaFormatter.compactResetCountdown("Resets in 4d 14h"), "4d 14h")

        MiloL10n.setCurrent(.en)
        XCTAssertEqual(MiloQuotaFormatter.compactPlanTier(provider: "OpenCode", rawPlan: "OpenCode 免费"), "Free")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "5h", rawLabel: "5 小时"), "5h")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "weekly", rawLabel: "每周"), "Weekly")
        XCTAssertEqual(MiloQuotaFormatter.compactWindowLabel(windowId: "3p_weekly", rawLabel: "Claude/GPT 周"), "Claude/GPT Weekly")
    }

    func testDynamicSessionAndBotTimeFormattingPreventsStaleJustNow() throws {
        defer { MiloL10n.setCurrent(.zhCN) }
        MiloL10n.setCurrent(.zhCN)

        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(identifier: "Asia/Shanghai")!

        func ms(_ y: Int, _ m: Int, _ d: Int, _ h: Int, _ min: Int, _ s: Int = 0) -> Int64 {
            let comps = DateComponents(calendar: cal, timeZone: cal.timeZone, year: y, month: m, day: d, hour: h, minute: min, second: s)
            return Int64(cal.date(from: comps)!.timeIntervalSince1970 * 1000)
        }

        let nowMs = ms(2026, 12, 4, 3, 40, 0)
        let yesterday1100 = ms(2026, 12, 3, 11, 0, 0)
        let today0115 = ms(2026, 12, 4, 1, 15, 0)
        let dec01 = ms(2026, 12, 1, 19, 30, 0)

        XCTAssertEqual(BotTimeFormat.formatEpochForSidebar(nowMs - 20_000, nowMs: nowMs, calendar: cal), "刚刚")
        XCTAssertEqual(BotTimeFormat.formatEpochForSidebar(nowMs - 15 * 60_000, nowMs: nowMs, calendar: cal), "15分钟前")
        XCTAssertEqual(BotTimeFormat.formatEpochForSidebar(today0115, nowMs: nowMs, calendar: cal), "01:15")
        XCTAssertEqual(BotTimeFormat.formatEpochForSidebar(yesterday1100, nowMs: nowMs, calendar: cal), "昨天 11:00")
        XCTAssertEqual(BotTimeFormat.formatEpochForSidebar(dec01, nowMs: nowMs, calendar: cal), "12月1日")

        let wireJSON = """
        {
          "id": "bconv_chief",
          "botId": "bot_chief",
          "unreadCount": 0,
          "lastTime": "刚刚",
          "kind": "DIRECT",
          "memberBotIds": ["bot_chief"],
          "hostId": "local_host",
          "messages": [
            {
              "id": "ba_1_\(yesterday1100)",
              "isFromUser": false,
              "text": "妥妥的！已经定好上午11:00",
              "timestamp": "刚刚",
              "deliveryStatus": "REPLIED",
              "createdAtMs": 0
            }
          ]
        }
        """
        let wireConv = try JSONDecoder().decode(WireBotConversation.self, from: Data(wireJSON.utf8))
        let domConv = wireConv.toDomain()
        XCTAssertEqual(domConv.messages.first?.createdAtMs, yesterday1100)
        XCTAssertEqual(BotTimeFormat.formatBotConversationTime(domConv, nowMs: nowMs, calendar: cal), "昨天 11:00")

        let readyConv = BotConversation(
            botId: "bot_arch",
            unreadCount: 0,
            lastTime: "就绪",
            messages: [],
            id: "bconv_arch",
            title: "架构师",
            kind: .DIRECT,
            memberBotIds: ["bot_arch"],
            hostId: "local_host"
        )
        XCTAssertEqual(BotTimeFormat.formatBotConversationTime(readyConv, nowMs: nowMs, calendar: cal), "就绪")

        let sess = ChatSession(
            id: "sess_1",
            title: "重构测试",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Claude 4.6 Opus",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(id: "msg_a_1_\(dec01)", isUser: false, text: "done", timestamp: "刚刚")
            ],
            providerName: "Claude",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        XCTAssertEqual(BotTimeFormat.formatSessionSidebarTime(sess, isRunning: false, nowMs: nowMs, calendar: cal), "12月1日")
        XCTAssertEqual(BotTimeFormat.formatSessionSidebarTime(sess, isRunning: true, nowMs: nowMs, calendar: cal), "进行中")
    }

    func testTahoeStrokeSafetyAndUiQualityRegressionGates() throws {
        let pkgRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let sourcesDir = pkgRoot.appendingPathComponent("Sources/MiloCore")
        let fm = FileManager.default
        let enumerator = fm.enumerator(at: sourcesDir, includingPropertiesForKeys: nil)

        var bareCapsuleViolations: [String] = []
        var continuousStyleViolations: [String] = []
        var aquaProminentViolations: [String] = []

        while let url = enumerator?.nextObject() as? URL {
            guard url.pathExtension == "swift" else { continue }
            let src = try String(contentsOf: url, encoding: .utf8)
            let rel = url.path.replacingOccurrences(of: sourcesDir.path + "/", with: "")
            if src.contains("Capsule()") {
                bareCapsuleViolations.append(rel)
            }
            if src.contains("style: .continuous") {
                continuousStyleViolations.append(rel)
            }
            if src.contains(".buttonStyle(.borderedProminent)") {
                aquaProminentViolations.append(rel)
            }
        }

        XCTAssertTrue(
            bareCapsuleViolations.isEmpty,
            "macOS Tahoe stroke safety: use Capsule(style: .circular) instead of bare Capsule() in: \(bareCapsuleViolations)"
        )
        XCTAssertTrue(
            continuousStyleViolations.isEmpty,
            "macOS Tahoe stroke safety: use style: .circular instead of style: .continuous in: \(continuousStyleViolations)"
        )
        XCTAssertTrue(
            aquaProminentViolations.isEmpty,
            "Quiet Luxury UI gate: avoid native Aqua .buttonStyle(.borderedProminent) in: \(aquaProminentViolations)"
        )

        // Streaming summary must deduplicate overlapping ` · ` command prefix
        let dupStep = BotProcessStep(
            title: "运行单元测试 · go test -race",
            command: "go test -race ./internal/server ./internal/orchestrator",
            durationLabel: "运行中",
            outputLog: "",
            isWarning: false,
            uid: "st_dup"
        )
        let summary = MiloProcessTraceHelper.formatStreamingStepSummary(dupStep)
        XCTAssertTrue(summary.hasPrefix("运行单元测试 · go test -race"))
        XCTAssertFalse(summary.contains("go test -race · go test -race"), "Must not duplicate command prefix: \(summary)")
    }

    @MainActor
    func testProviderUsageStatsWireRoundTripFormattingAndUnauthenticatedToggleGuard() throws {
        // 1. WireProviderSubscription decodes all new usageStats / version / authMode fields cleanly
        let json = """
        {
          "provider": "DeepSeek",
          "cliLabel": "DeepSeek API 直连",
          "planLabel": "API",
          "windowRemainingPercent": 100,
          "windowResetLabel": "按需计量",
          "isEnabled": true,
          "installed": true,
          "authenticated": true,
          "hasQuotaWindow": false,
          "hasApiKey": true,
          "authMode": "API Key",
          "balanceLabel": "¥18.50",
          "usageStats": {
            "today": {"tokens": 42000, "costUsd": 0.03},
            "week": {"tokens": 850000, "costUsd": 0.48},
            "month": {"tokens": 12840000, "costUsd": 3.26},
            "total": {"tokens": 25000000, "costUsd": 7.12}
          }
        }
        """.data(using: .utf8)!
        let wire = try JSONDecoder().decode(WireProviderSubscription.self, from: json)
        let domain = wire.toDomain()
        XCTAssertEqual(domain.authMode, "API Key")
        XCTAssertEqual(domain.balanceLabel, "¥18.50")
        XCTAssertEqual(domain.usageStats?.month.tokens, 12_840_000)
        XCTAssertEqual(domain.usageStats?.month.costUsd ?? 0, 3.26, accuracy: 0.001)

        // 2. Compact token & cost formatters match reference layout
        XCTAssertEqual(MiloQuotaFormatter.compactTokens(0), "0")
        XCTAssertEqual(MiloQuotaFormatter.compactTokens(2_360_000), "2.36M")
        XCTAssertEqual(MiloQuotaFormatter.compactTokens(12_840_000), "12.84M")
        XCTAssertEqual(MiloQuotaFormatter.compactCostUSD(3.26), "$3.26")
        XCTAssertEqual(MiloQuotaFormatter.compactCostUSD(0), "$0.00")

        // 3. New Lucide icons all resolve valid SVG paths
        for ic: MiloIcon in [.USER, .SLIDERS, .KEY, .SWITCH_HORIZONTAL, .LOG_IN] {
            XCTAssertFalse(ic.svgPathData.isEmpty, "Missing SVG path for \(ic)")
            XCTAssertGreaterThan(ic.path.boundingRect.width + ic.path.boundingRect.height, 0)
        }

        // 4. Unauthenticated provider cannot be toggled ON
        let store = AppStore(inMemory: true)
        store.state.providerSubscriptions.append(
            ProviderSubscriptionState(
                provider: "DeepSeekTest",
                cliLabel: "DeepSeek API",
                planLabel: "API",
                windowRemainingPercent: 0,
                windowResetLabel: "未连接 API",
                isEnabled: false,
                authenticated: false,
                hasQuotaWindow: false
            )
        )
        XCTAssertFalse(store.toggleProviderSubscription("DeepSeekTest"))
        XCTAssertFalse(store.state.providerSubscriptions.first(where: { $0.provider == "DeepSeekTest" })?.isEnabled ?? true)
    }

    @MainActor
    func testTurnPhaseEnvelopeDecodeAndDesktopHapticsGuard() throws {
        let json = """
        {
          "type": "turn.phase",
          "turnPhase": {
            "targetType": "session",
            "phase": "connected",
            "sessionId": "sess_1",
            "messageId": "a_1"
          },
          "timestampMs": 1733350000000
        }
        """
        let env = try JSONDecoder().decode(WireRpcEnvelope.self, from: Data(json.utf8))
        XCTAssertEqual(env.type, "turn.phase")
        XCTAssertEqual(env.turnPhase?.targetType, "session")
        XCTAssertEqual(env.turnPhase?.phase, "connected")
        XCTAssertEqual(env.turnPhase?.sessionId, "sess_1")
        XCTAssertEqual(env.turnPhase?.messageId, "a_1")

        let store = AppStore(inMemory: true)
        store.setHapticsEnabled(false)
        XCTAssertFalse(MiloDesktopHaptics.isEnabled)
        store.setHapticsEnabled(true)
        XCTAssertTrue(MiloDesktopHaptics.isEnabled)

        var emittedDesktopCues: [MiloDesktopHaptics.Cue] = []
        MiloDesktopHaptics.onEmitForTesting = { emittedDesktopCues.append($0) }
        defer { MiloDesktopHaptics.onEmitForTesting = nil }

        let sess = store.createSession(projectId: nil, title: "桌面推理震动")
        store.selectSession(sess.id)
        let startPatch: [String: Any] = [
            "rev": 1001,
            "kind": "session",
            "session": [
                "id": sess.id,
                "title": sess.title,
                "providerName": "OpenAI",
                "modelName": "GPT-5.4",
                "reasoningEffort": "HIGH",
                "isRunning": true,
                "activeMessageId": "a_haptic_1",
                "messages": [
                    ["id": "u_haptic_1", "isUser": true, "text": "分析架构", "timestamp": "18:00"],
                    ["id": "a_haptic_1", "isUser": false, "text": "", "thinkingText": "正在分析核心瓶颈…", "timestamp": "18:00"]
                ]
            ]
        ]
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: startPatch)))
        XCTAssertTrue(emittedDesktopCues.isEmpty)

        // First answer chunk after reasoning emits reasoningToAnswer once
        let firstAnsPatch: [String: Any] = [
            "rev": 1002,
            "kind": "messageChunk",
            "sessionId": sess.id,
            "messageId": "a_haptic_1",
            "textAppend": "结论如下："
        ]
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: firstAnsPatch)))
        let secondAnsPatch: [String: Any] = [
            "rev": 1003,
            "kind": "messageChunk",
            "sessionId": sess.id,
            "messageId": "a_haptic_1",
            "textAppend": "继续补充细节"
        ]
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: secondAnsPatch)))
        XCTAssertEqual(emittedDesktopCues, [.reasoningToAnswer])

        // Session settlement emits turnComplete
        let donePatch: [String: Any] = [
            "rev": 1004,
            "kind": "session",
            "session": [
                "id": sess.id,
                "title": sess.title,
                "providerName": "OpenAI",
                "modelName": "GPT-5.4",
                "reasoningEffort": "HIGH",
                "isRunning": false,
                "messages": [
                    ["id": "u_haptic_1", "isUser": true, "text": "分析架构", "timestamp": "18:00"],
                    ["id": "a_haptic_1", "isUser": false, "text": "结论如下：继续补充细节", "thinkingText": "正在分析核心瓶颈…", "timestamp": "18:00"]
                ]
            ]
        ]
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: donePatch)))
        XCTAssertEqual(emittedDesktopCues, [.reasoningToAnswer, .turnComplete])

        // Disabled haptics emits nothing
        emittedDesktopCues.removeAll()
        store.setHapticsEnabled(false)
        MiloDesktopHaptics.emit(.reasoningToAnswer)
        MiloDesktopHaptics.emit(.turnComplete)
        XCTAssertTrue(emittedDesktopCues.isEmpty)
        store.setHapticsEnabled(true)
    }

    func testQuotaWindowBarEmbedsPercentageInsidePillAndOmitsEmptyResetDash() throws {
        let testFileURL = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFileURL.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let barFile = desktopRoot
            .appendingPathComponent("Sources")
            .appendingPathComponent("MiloCore")
            .appendingPathComponent("Views")
            .appendingPathComponent("Components")
            .appendingPathComponent("MiloQuotaWindowBar.swift")
        let source = try String(contentsOf: barFile, encoding: .utf8)

        guard let pctRange = source.range(of: #"Text("\(clampedPct)%")"#),
              let clipRange = source.range(of: ".clipShape(shape)") else {
            XCTFail("Expected percentage text and clipShape in MiloQuotaWindowBar.swift")
            return
        }
        XCTAssertLessThan(
            pctRange.lowerBound,
            clipRange.lowerBound,
            "Percentage text must stay inside the clipped quota pill bar rather than outside"
        )
        XCTAssertTrue(source.contains("if !resetLabel.isEmpty"), "Reset countdown must be omitted when empty")
        XCTAssertFalse(source.contains(#"resetLabel.isEmpty ? "—""#), "Empty reset countdown must not display an em-dash")
        XCTAssertTrue(source.contains("clampedPct <= 20"), "Danger threshold must match 20% across quota surfaces")
        XCTAssertTrue(source.contains("clampedPct <= 45"), "Warning threshold must match 45% across quota surfaces")
    }

    func testUnifiedDesignSystemTokensAndMotionGate() throws {
        // 1. Semantic palette tokens & exact Design System v2.0 hexes
        let light = MiloPalette.resolve(isDark: false)
        let dark = MiloPalette.resolve(isDark: true)

        XCTAssertEqual(light.successHex, "#0F8A68")
        XCTAssertEqual(dark.successHex, "#19C396")
        XCTAssertEqual(light.dangerHex, "#E53935")
        XCTAssertEqual(dark.dangerHex, "#FF5147")
        XCTAssertEqual(light.cautionHex, "#EA580C")
        XCTAssertEqual(dark.cautionHex, "#FB923C")
        _ = (
            light.success, light.successSoft, light.caution, light.onDanger,
            light.diffAdded, light.diffRemoved, light.diffHunk,
            dark.success, dark.successSoft, dark.caution, dark.onDanger,
            dark.diffAdded, dark.diffRemoved, dark.diffHunk
        )

        // 2. Unified 5-step MiloRadius scale & Typography floor
        XCTAssertEqual(MiloRadius.xs, 6)
        XCTAssertEqual(MiloRadius.sm, 8)
        XCTAssertEqual(MiloRadius.md, 10)
        XCTAssertEqual(MiloRadius.lg, 14)
        XCTAssertEqual(MiloRadius.xl, 18)
        XCTAssertGreaterThanOrEqual(MiloTypography.xs, 13.0)
        XCTAssertEqual(MiloTypography.hero, 26.0)

        // 3. Unified MiloMotion tokens compile and resolve cleanly
        let motionTokens: [Animation] = [
            MiloMotion.press,
            MiloMotion.hover,
            MiloMotion.quick,
            MiloMotion.standard,
            MiloMotion.greeting,
            MiloMotion.snappySpring,
            MiloMotion.panelSpring,
            MiloMotion.reactionPop,
            MiloMotion.ambientBreath,
        ]
        XCTAssertEqual(motionTokens.count, 9)

        // 4. Static audit across Sources/MiloCore/Views/ — zero scattered greens, Tailwind grays/indigo, or continuous corners
        let testFileURL = URL(fileURLWithPath: #filePath)
        let viewsDir = testFileURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views")

        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: viewsDir,
            includingPropertiesForKeys: [.isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            XCTFail("Failed to enumerate \(viewsDir.path)")
            return
        }

        let forbiddenLiterals = [
            "#10B981", "#22C55E", "#16A34A", "#4ADE80", "#34D399",
            "#D4D4D8", "#6366F1", "#FB923C", "#EA580C",
            "style: .continuous",
        ]
        var violations: [String] = []
        var scannedCount = 0

        for case let fileURL as URL in enumerator where fileURL.pathExtension == "swift" {
            scannedCount += 1
            let content = try String(contentsOf: fileURL, encoding: .utf8)
            let relPath = fileURL.path.replacingOccurrences(of: viewsDir.path + "/", with: "")
            for needle in forbiddenLiterals {
                if content.localizedCaseInsensitiveContains(needle) {
                    violations.append("\(relPath) contains forbidden literal '\(needle)'")
                }
            }
        }

        XCTAssertGreaterThan(scannedCount, 10, "Expected to scan all SwiftUI view files")
        XCTAssertTrue(
            violations.isEmpty,
            "Design System v2.0 violations found in Sources/MiloCore/Views/:\n\(violations.joined(separator: "\n"))"
        )
    }

    @MainActor
    func testModelSelectorBoxingMetricsHeightSpringAndConfiguredProviders() throws {
        // 1. Deterministic framed model-list heights and provider slot geometry
        XCTAssertEqual(ModelSelectorLayoutMetrics.naturalListHeight(modelCount: 0), 54)
        XCTAssertEqual(ModelSelectorLayoutMetrics.naturalListHeight(modelCount: 1), 54)
        XCTAssertEqual(ModelSelectorLayoutMetrics.naturalListHeight(modelCount: 4), 219)
        XCTAssertEqual(ModelSelectorLayoutMetrics.naturalListHeight(modelCount: 5), 274)
        XCTAssertEqual(ModelSelectorLayoutMetrics.targetListHeight(modelCount: 1), 54)
        XCTAssertEqual(ModelSelectorLayoutMetrics.targetListHeight(modelCount: 4), 219)
        XCTAssertEqual(ModelSelectorLayoutMetrics.targetListHeight(modelCount: 10), 274)
        XCTAssertEqual(ModelSelectorLayoutMetrics.targetListHeight(modelCount: 8, maxHeight: ModelSelectorLayoutMetrics.maxVisibleScoutListHeight), 219)

        let slot4 = ModelSelectorLayoutMetrics.providerSlotWidth(providerCount: 4)
        let slot6 = ModelSelectorLayoutMetrics.providerSlotWidth(providerCount: 6)
        XCTAssertEqual(slot4, slot6, "More than 4 providers must keep exact 4-column viewport width")
        XCTAssertGreaterThan(ModelSelectorLayoutMetrics.providerSlotWidth(providerCount: 2), slot4)

        // 2. Critically damped 120Hz height spring converges smoothly with zero overshoot in both directions
        func verifySpring(from start: CGFloat, to target: CGFloat) {
            var pos = start
            var vel: CGFloat = 0
            var settled = false
            let growing = target > start
            for _ in 0..<120 {
                let next = ModelSelectorHeightSpring.stepPhysics(position: pos, velocity: vel, target: target, dt: 1.0 / 120.0)
                if growing {
                    XCTAssertLessThanOrEqual(next.position, target + 0.5, "Height spring must not overshoot target when growing")
                } else {
                    XCTAssertGreaterThanOrEqual(next.position, target - 0.5, "Height spring must not undershoot target when shrinking")
                }
                pos = next.position
                vel = next.velocity
                if next.settled {
                    settled = true
                    break
                }
            }
            XCTAssertTrue(settled, "Height spring must settle within 1s")
            XCTAssertEqual(pos, target, accuracy: 0.01)
        }
        verifySpring(from: 54, to: 274)
        verifySpring(from: 274, to: 54)

        // Reduced-motion mode must snap immediately without waiting on frames
        let spring = ModelSelectorHeightSpring(initialHeight: 54)
        spring.animate(to: 219, reducedMotion: true)
        XCTAssertEqual(spring.currentHeight, 219)
        spring.stop()

        // 3. Configured provider selector filtering matches Android & Linux
        let store = AppStore(inMemory: true)
        for i in store.state.providerSubscriptions.indices {
            store.state.providerSubscriptions[i].authenticated = false
            store.state.providerSubscriptions[i].isEnabled = true
        }
        store.providerConfigs = [:]
        XCTAssertEqual(store.configuredProvidersForSelector(), SeedData.providers)

        store.providerConfigs["Antigravity"] = ProviderUserConfig(provider: "Antigravity", hasApiKey: true)
        store.providerConfigs["ChatGPT"] = ProviderUserConfig(provider: "ChatGPT", hasApiKey: true)
        XCTAssertEqual(store.configuredProvidersForSelector(), ["ChatGPT", "Antigravity"])

        // 4. Popover & Scout popover instantiate cleanly and lock boxed chrome & spring invariants in source
        let pop = ModelSelectorPopoverView(config: store.currentSessionModelConfig(), store: store, onApply: { _, _, _, _, _ in }, onClose: {})
        XCTAssertNotNil(pop.body)
        let scoutPop = ScoutModelSelectorPopoverView(
            store: store,
            currentScoutProvider: "",
            currentScoutModel: "",
            currentScoutEffort: .LOW,
            currentScoutPermission: .READ_ONLY,
            currentScoutFastMode: false,
            fallbackProvider: "Antigravity",
            onApply: { _, _, _, _, _ in },
            onClose: {}
        )
        XCTAssertNotNil(scoutPop.body)

        let composerURL = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views/Chat/ComposerAndPopovers.swift")
        let composerSrc = try String(contentsOf: composerURL, encoding: .utf8)
        XCTAssertTrue(composerSrc.contains("MiloPopoverSegmentedTrackBackground"))
        XCTAssertTrue(composerSrc.contains("ModelSelectorHeightSpring"))
        XCTAssertTrue(composerSrc.contains("popoverSegmentedTrack"))
        XCTAssertTrue(composerSrc.contains("matchedGeometryEffect(id: \"provider_active\""))
    }

    @MainActor
    func testSettingsMultiLevelAndroidParityAndSubRouteUnwinding() {
        let store = AppStore(inMemory: true)
        defer { store.setAppLanguage(.ZH_CN) }

        // 1. All 10 Android Level-1/Level-2 categories & 5 Level-3 sub-routes exist
        XCTAssertEqual(SettingsCategory.allCases.count, 10)
        XCTAssertTrue(SettingsCategory.allCases.contains(.LANGUAGE))
        XCTAssertEqual(SettingsSubRoute.allCases.count, 6)

        // 2. Level-3 routing sets the right Level-2 parent category and unwinds cleanly
        store.openSettings(.PROJECT_MANAGEMENT)
        store.openSettingsSubRoute(.WORKTREE_LOCATION)
        XCTAssertEqual(store.state.settingsCategory, .PROJECT_MANAGEMENT)
        XCTAssertEqual(store.state.settingsSubRoute, .WORKTREE_LOCATION)
        XCTAssertTrue(store.popSettingsSubRoute())
        XCTAssertEqual(store.state.settingsSubRoute, .NONE)

        store.openSettingsSubRoute(.DEFAULT_MODEL)
        XCTAssertEqual(store.state.settingsCategory, .EXECUTION)
        XCTAssertEqual(store.state.settingsSubRoute, .DEFAULT_MODEL)
        store.openSettingsSubRoute(.DEFAULT_PERMISSION)
        XCTAssertEqual(store.state.settingsCategory, .EXECUTION)
        XCTAssertEqual(store.state.settingsSubRoute, .DEFAULT_PERMISSION)
        store.openSettingsSubRoute(.ARCHIVED_SESSIONS)
        XCTAssertEqual(store.state.settingsCategory, .DATA_STORAGE)
        XCTAssertEqual(store.state.settingsSubRoute, .ARCHIVED_SESSIONS)

        // 3. Project detail drill-down and delete unwinds back to Projects Level-2
        let created = store.createProjectRecordOnly(name: "ParityProj", subtitle: "Android parity")
        store.openSettingsProjectDetail(created.id)
        XCTAssertEqual(store.state.settingsCategory, .PROJECT_MANAGEMENT)
        XCTAssertEqual(store.state.settingsSubRoute, .PROJECT_DETAIL)
        XCTAssertEqual(store.state.settingsEditingProjectId, created.id)
        XCTAssertTrue(store.deleteProject(created.id))
        XCTAssertNil(store.state.settingsEditingProjectId)
        XCTAssertEqual(store.state.settingsSubRoute, .NONE)

        // 4. Android-exact labels & REVIEW_FIXES.md permission hints
        store.setAppLanguage(.ZH_CN)
        XCTAssertEqual(HapticConnectStyle.MAGNETIC.label, "磁吸")
        XCTAssertEqual(HapticConnectStyle.WARM_PULSE.label, "温润")
        XCTAssertEqual(HapticConnectStyle.CHARGE_LOCK.label, "蓄力")
        store.setHapticConnectStyle(.CHARGE_LOCK)
        XCTAssertEqual(store.state.hapticConnectStyle, .CHARGE_LOCK)
        XCTAssertEqual(SeedData.worktreeLocationMeta(.CENTRAL_CACHE).label, "独立缓存目录")
        XCTAssertEqual(SeedData.worktreeLocationMeta(.SIBLING_DIR).label, "项目同级目录")
        XCTAssertEqual(SeedData.worktreeLocationMeta(.REPO_HIDDEN).label, "仓库内子目录")
        XCTAssertEqual(SeedData.permissionMeta(.AUTO_EDIT).hint, "仅读改文件，不执行命令")
    }

    func testBotAvatarMotionAndTimelineScheduleStability() throws {
        XCTAssertEqual(BotAvatarAction.allCases.count, 54)
        for action in BotAvatarAction.allCases {
            var maxDelta: CGFloat = 0
            for step in 0..<16 {
                let t = action.naturalCycleSec * (Double(step) / 16.0)
                let pose = BotAvatarMotionEngine.evaluate(action: action, tSec: t, globalClockSec: t)
                maxDelta = max(maxDelta, pose.maxDeltaFromNeutral)
            }
            XCTAssertGreaterThan(maxDelta, 0.25, "Action \(action.wireKey) produced static pose")
        }

        let testFile = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFile.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let avatarSrc = try String(contentsOf: desktopRoot.appendingPathComponent("Sources/MiloCore/Views/Components/BotAvatarView.swift"), encoding: .utf8)
        XCTAssertFalse(avatarSrc.contains(".periodic(from: .now"), "BotAvatarView must not recreate .periodic(from: .now) schedules on every body render")
        XCTAssertTrue(avatarSrc.contains("motion.hasActiveOneShot"), "keepTimelineAwake must settle burst mode cleanly for .aliveIdle mascots")
    }

    @MainActor
    func testChiefRenameNormalizationAndCreateFormsParity() throws {
        let store = AppStore(inMemory: true)
        store.setAppLanguage(.ZH_CN)

        // 1. Demo & initial SeedData chief bot is named "幕僚长" (never "幕僚长 · 总控" or "幕僚长总控")
        let seededChief = try XCTUnwrap(SeedData.createInitialState().bots.first(where: { $0.id == "bot_chief" }))
        XCTAssertEqual(seededChief.name, "幕僚长")
        let initialChief = try XCTUnwrap(SeedData.createProductionInitialState().bots.first(where: { $0.id == "bot_chief" }))
        XCTAssertEqual(initialChief.name, "幕僚长")

        // 2. conversationDisplayName normalizes legacy non-custom "幕僚长总控" / "幕僚长 · 总控" -> "幕僚长"
        let legacyConv = BotConversation(
            botId: "bot_nonexistent_legacy",
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [],
            id: "bconv_legacy_chief",
            title: "幕僚长总控",
            kind: .DISPATCHER,
            memberBotIds: ["bot_nonexistent_legacy"],
            hostId: "local_host",
            hasCustomTitle: false
        )
        XCTAssertEqual(store.conversationDisplayName(legacyConv), "幕僚长")
        let legacyDotConv = BotConversation(
            botId: "bot_nonexistent_legacy",
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [],
            id: "bconv_legacy_dot",
            title: "幕僚长 · 总控",
            kind: .DISPATCHER,
            memberBotIds: ["bot_nonexistent_legacy"],
            hostId: "local_host",
            hasCustomTitle: false
        )
        XCTAssertEqual(store.conversationDisplayName(legacyDotConv), "幕僚长")
        let customConv = BotConversation(
            botId: "bot_chief",
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [],
            id: "bconv_custom_chief",
            title: "自定义总控室",
            kind: .DISPATCHER,
            memberBotIds: ["bot_chief"],
            hostId: "local_host",
            hasCustomTitle: true
        )
        XCTAssertEqual(store.conversationDisplayName(customConv), "自定义总控室")

        // 3. Static gate: zero "幕僚长总控" or "幕僚长 · 总控" in macOS Views
        let testFile = URL(fileURLWithPath: #filePath)
        let desktopRoot = testFile.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let viewsRoot = desktopRoot.appendingPathComponent("Sources/MiloCore/Views")
        let fm = FileManager.default
        if let enumerator = fm.enumerator(at: viewsRoot, includingPropertiesForKeys: nil) {
            for case let url as URL in enumerator where url.pathExtension == "swift" {
                let src = try String(contentsOf: url, encoding: .utf8)
                XCTAssertFalse(src.contains("幕僚长总控"), "macOS view \(url.lastPathComponent) must not contain 幕僚长总控")
                XCTAssertFalse(src.contains("幕僚长 · 总控"), "macOS view \(url.lastPathComponent) must not contain 幕僚长 · 总控")
            }
        }
    }

    @MainActor
    func testCrossPlatformCrashFixesRegressionSuite() async throws {
        // 1. ComposerAttachment NaN/Infinity uploadProgress must not trap Int(...)
        var att = ComposerAttachment(id: "a1", kind: .FILE, name: "test.bin", uploadStatus: .uploading, uploadProgress: .nan)
        XCTAssertNotNil(att.formattedUploadProgressLabel)
        att.uploadProgress = .infinity
        XCTAssertNotNil(att.formattedUploadProgressLabel)
        att.uploadProgress = -.infinity
        XCTAssertNotNil(att.formattedUploadProgressLabel)

        // 2. BotTimeFormat extreme year must return 0 without Int64 overflow trap
        XCTAssertEqual(BotTimeFormat.parseRawTimestampMs("300000000-01-01"), 0)
        XCTAssertEqual(BotTimeFormat.parseRawTimestampMs("999999999-01-01T00:00:00Z"), 0)

        // 3. MacMiniProgramSafety JSON formatter rejects -1e500 (-Infinity) with Swift Error instead of ObjC NSInvalidArgumentException
        XCTAssertThrowsError(try MacMiniProgramSafety.formatJSONData(Data("{\"a\": -1e500}".utf8), minify: false))
        let minified = try MacMiniProgramSafety.formatJSONData(Data("{\"b\":2,\"a\":1}".utf8), minify: true)
        XCTAssertEqual(minified, "{\"a\":1,\"b\":2}")

        // 4. MacMiniProgramSafety Regex evaluator aborts catastrophic ReDoS off main thread
        let okMatch = await MacMiniProgramSafety.evaluateRegex(pattern: "\\d+", sample: "x12y34", ignoreCase: false, timeoutMs: 500)
        XCTAssertTrue(okMatch.contains("12") && okMatch.contains("34"))
        let t0 = CFAbsoluteTimeGetCurrent()
        let redos = await MacMiniProgramSafety.evaluateRegex(pattern: "(a+)+$", sample: String(repeating: "a", count: 32) + "!", ignoreCase: false, timeoutMs: 250)
        XCTAssertLessThan(CFAbsoluteTimeGetCurrent() - t0, 2.0)
        XCTAssertFalse(redos.isEmpty)

        // 5. CMiloNative C ABI null / overflow safety
        milo_sha256(nil, 0, nil)
        milo_hmac_sha256(nil, 0, nil, 0, nil)
        var out32 = [UInt8](repeating: 0, count: 32)
        milo_hkdf_sha256(nil, 0, nil, 0, nil, 0, &out32)
        let key32 = [UInt8](repeating: 1, count: 32)
        let nonce12 = [UInt8](repeating: 2, count: 12)
        let pktBuf = [UInt8](repeating: 0, count: 64)
        var outBuf = [UInt8](repeating: 0, count: 64)
        XCTAssertEqual(milo_chacha20_poly1305_seal(key32, nonce12, nil, 8, nil, 0, &outBuf), 0)
        XCTAssertEqual(milo_chacha20_poly1305_seal(key32, nonce12, nil, 0, nil, 8, &outBuf), 0)
        XCTAssertEqual(milo_chacha20_poly1305_open(key32, nil, 8, pktBuf, 32, &outBuf), -1)
        XCTAssertEqual(milo_chacha20_poly1305_open(key32, nil, 0, pktBuf, 32, nil), -1)
    }

    func testTactilePressedShadingFeedbackAcrossDesktopViewsGate() throws {
        let testFileURL = URL(fileURLWithPath: #filePath)
        let viewsDir = testFileURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views")

        let sharedSrc = try String(contentsOf: viewsDir.appendingPathComponent("Components/SharedControls.swift"), encoding: .utf8)
        XCTAssertTrue(sharedSrc.contains("public enum MiloPressHighlightShape"), "MiloInteractiveButtonStyle must support explicit pressed highlight shapes")
        XCTAssertTrue(sharedSrc.contains("public struct MiloInteractiveButtonStyle: PrimitiveButtonStyle"), "MiloInteractiveButtonStyle must use PrimitiveButtonStyle for instant onset and committed click hold")
        XCTAssertTrue(sharedSrc.contains("@Environment(\\.miloPalette) private var palette"), "MiloInteractiveButtonStyle must read palette for theme-aware neutral press shading")
        XCTAssertTrue(sharedSrc.contains("private var pressedShadeColor: Color"), "MiloInteractiveButtonStyle must render pure-neutral pressed shading")
        XCTAssertTrue(sharedSrc.contains("handleCommittedClick()"), "Quick clicks must briefly latch press shading before smoothly easing out")
        XCTAssertTrue(sharedSrc.contains("fadeOutShade(duration: 0.16)"), "Desktop pointer release dissolve must stay crisp at 160ms")
        XCTAssertTrue(sharedSrc.contains("static func miloRow(cornerRadius: CGFloat"), "MiloInteractiveButtonStyle must expose rounded row press shading")
        XCTAssertTrue(sharedSrc.contains("static func miloCard(cornerRadius: CGFloat"), "MiloInteractiveButtonStyle must expose card press shading")

        let sidebarSrc = try String(contentsOf: viewsDir.appendingPathComponent("Sidebar/SidebarView.swift"), encoding: .utf8)
        XCTAssertTrue(sidebarSrc.contains(".buttonStyle(.miloRow(cornerRadius: 10))"), "Bot conversation & contact rows must render full-row 10pt pressed shading")
        XCTAssertTrue(sidebarSrc.contains(".buttonStyle(.miloRow(cornerRadius: MiloRadius.md))"), "Sidebar thread/project/panel rows must render full-row rounded pressed shading")

        let panelSrc = try String(contentsOf: viewsDir.appendingPathComponent("Panel/PanelAndStudiosView.swift"), encoding: .utf8)
        XCTAssertTrue(panelSrc.contains(".buttonStyle(.miloCard(cornerRadius: MiloRadius.lg))"), "Panel feature/workspace/mini-app cards must render MiloRadius.lg pressed shading")

        let settingsSrc = try String(contentsOf: viewsDir.appendingPathComponent("Modals/SettingsModalView.swift"), encoding: .utf8)
        XCTAssertTrue(settingsSrc.contains(".buttonStyle(.miloRow(cornerRadius: 0))"), "Settings card rows must fill edge-to-edge pressed shading clipped by MiloSurfaceCard")
        XCTAssertTrue(settingsSrc.contains(".buttonStyle(.miloRow(cornerRadius: MiloRadius.md))"), "Settings sidebar navigation items must render rounded pressed shading")

        let railSrc = try String(contentsOf: viewsDir.appendingPathComponent("Sidebar/ActivityRailView.swift"), encoding: .utf8)
        XCTAssertTrue(railSrc.contains(".buttonStyle(.miloPlain(cornerRadius: 12))"), "Activity rail buttons must render 12pt rounded pressed shading")
    }

    func testVirtualizedScrollViewportVerticalShrinkPreservesBottomVisibilityGate() throws {
        let testFileURL = URL(fileURLWithPath: #filePath)
        let scrollSrcURL = testFileURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views/Components/MiloVirtualizedScrollView.swift")
        let scrollSrc = try String(contentsOf: scrollSrcURL, encoding: .utf8)

        XCTAssertTrue(
            scrollSrc.contains("let prevViewportHeight = lastViewportSize.height")
                && scrollSrc.contains("let viewportShrankVertically = prevViewportHeight > 1 && (prevViewportHeight - size.height) > 0.5")
                && scrollSrc.contains("if isStreamingPinEnabled && !viewportShrankVertically"),
            "MiloVirtualizedScrollView must keep the bottom visible via scrollToBottom when multi-line composer growth shrinks the viewport height while pinned to bottom"
        )
    }

    func testNormalizeWSURLHandlesTailscaleIPv6MagicDNSShortNameAndFullWidthIME() {
        XCTAssertEqual(AppStore.normalizeWSURL(from: "100.88.1.2：8787")?.absoluteString, "ws://100.88.1.2:8787/ws")
        XCTAssertEqual(AppStore.normalizeWSURL(from: "fd7a:115c:a1e0::1234")?.absoluteString, "ws://[fd7a:115c:a1e0::1234]:8787/ws")
        XCTAssertEqual(AppStore.normalizeWSURL(from: "[fd7a:115c:a1e0::1234]")?.absoluteString, "ws://[fd7a:115c:a1e0::1234]:8787/ws")
        XCTAssertEqual(AppStore.normalizeWSURL(from: "macbook-pro")?.absoluteString, "ws://macbook-pro:8787/ws")
        XCTAssertEqual(AppStore.normalizeWSURL(from: "http://100.88.1.2")?.absoluteString, "ws://100.88.1.2:8787/ws")
        XCTAssertEqual(AppStore.normalizeWSURL(from: "https://demo.trycloudflare.com")?.absoluteString, "wss://demo.trycloudflare.com/ws")
        XCTAssertNil(AppStore.normalizeWSURL(from: "9787111213826"))
    }
}
