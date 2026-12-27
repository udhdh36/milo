import AppKit
import Darwin
import Foundation
import QuartzCore
import SwiftUI
import XCTest
@testable import MiloCore

@MainActor
final class MiloQualityAuditTests: XCTestCase {

    func testMacVisualAuditAndPerformanceBenchmarks() async throws {
        // 1. Measure Markdown incremental/full parse latency across simulated 500-line streaming increments
        var streamLines: [String] = ["# Streaming Engineering Report\n", "| Module | Status | Latency |\n", "| --- | --- | --- |\n"]
        for i in 1...120 {
            streamLines.append("| `module_\(i)` | OK | \(i)ms |\n")
        }
        streamLines.append("\n```swift\n")
        for i in 1...120 {
            streamLines.append("let step\(i) = await executor.run(taskId: \"t_\(i)\")\n")
        }
        streamLines.append("```\n\n")
        for i in 1...80 {
            streamLines.append("- [x] Verified invariant #\(i) with **deterministic** regression check and `inline_code_\(i)`.\n")
        }
        let fullMarkdown = streamLines.joined()

        let mdT0 = CFAbsoluteTimeGetCurrent()
        var blockCount = 0
        let chunks = 25
        for k in 1...chunks {
            let prefixLen = (fullMarkdown.count * k) / chunks
            let prefix = String(fullMarkdown.prefix(prefixLen))
            blockCount = MiloMarkdownInspector.blockKinds(for: prefix).count
        }
        let mdElapsedMs = (CFAbsoluteTimeGetCurrent() - mdT0) * 1000.0
        XCTAssertGreaterThan(blockCount, 50)
        print(String(format: "[BENCH] markdown_25_step_stream_500lines_ms=%.2f", mdElapsedMs))

        // 2. Measure AppState JSON snapshot encoding latency
        let benchStore = AppStore(inMemory: true)
        let encT0 = CFAbsoluteTimeGetCurrent()
        let encoded = try JSONEncoder().encode(benchStore.state)
        let encMs = (CFAbsoluteTimeGetCurrent() - encT0) * 1000.0
        XCTAssertGreaterThan(encoded.count, 1000)
        print(String(format: "[BENCH] app_state_encode_bytes=%d ms=%.2f", encoded.count, encMs))

        // 3. Measure milod cold-boot HTTP readiness latency if binary exists
        let packageRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let daemonBin = packageRoot.appendingPathComponent("daemon/bin/milod")
        if FileManager.default.isExecutableFile(atPath: daemonBin.path) {
            let port = pickFreeTCPPort()
            let tmpData = FileManager.default.temporaryDirectory.appendingPathComponent("milo-boot-bench-\(UUID().uuidString)", isDirectory: true)
            try FileManager.default.createDirectory(at: tmpData, withIntermediateDirectories: true)
            let proc = Process()
            proc.executableURL = daemonBin
            proc.arguments = ["-addr", "127.0.0.1:\(port)", "-data", tmpData.path]
            var env = ProcessInfo.processInfo.environment
            env["MILO_DISABLE_BROWSER_WARMUP"] = "1"
            proc.environment = env
            proc.standardOutput = FileHandle.nullDevice
            proc.standardError = FileHandle.nullDevice
            let spawnT0 = CFAbsoluteTimeGetCurrent()
            try proc.run()
            defer {
                if proc.isRunning { proc.terminate() }
                proc.waitUntilExit()
                try? FileManager.default.removeItem(at: tmpData)
            }
            let healthURL = URL(string: "http://127.0.0.1:\(port)/v1/health")!
            var readyMs: Double = -1
            for _ in 0..<200 {
                if let (_, resp) = try? await URLSession.shared.data(from: healthURL),
                   let http = resp as? HTTPURLResponse, http.statusCode == 200 {
                    readyMs = (CFAbsoluteTimeGetCurrent() - spawnT0) * 1000.0
                    break
                }
                try await Task.sleep(nanoseconds: 50_000_000)
            }
            XCTAssertGreaterThan(readyMs, 0)
            print(String(format: "[BENCH] milod_cold_boot_http_ready_ms=%.1f", readyMs))
        }

        // 4. Optional high-res Retina screenshot capture across Light & Dark workspaces when MILO_AUDIT_DIR is set
        guard let auditDirPath = ProcessInfo.processInfo.environment["MILO_AUDIT_DIR"], !auditDirPath.isEmpty else {
            return
        }
        let outURL = URL(fileURLWithPath: auditDirPath, isDirectory: true)
        try FileManager.default.createDirectory(at: outURL, withIntermediateDirectories: true)

        func savePNG<V: View>(_ name: String, width: CGFloat, height: CGFloat, isDark: Bool, @ViewBuilder _ view: () -> V) {
            let palette = MiloPalette.forDark(isDark)
            let hosted = view()
                .frame(width: width, height: height)
                .foregroundStyle(palette.textPrimary)
                .background(palette.bgChat)
                .environment(\.miloPalette, palette)
                .preferredColorScheme(isDark ? .dark : .light)
            let hosting = NSHostingView(rootView: hosted)
            hosting.frame = NSRect(x: 0, y: 0, width: width, height: height)
            let win = NSWindow(
                contentRect: NSRect(x: -10000, y: -10000, width: width, height: height),
                styleMask: [.borderless],
                backing: .buffered,
                defer: false
            )
            win.isReleasedWhenClosed = false
            defer {
                win.contentView = nil
                win.orderOut(nil)
            }
            win.appearance = NSAppearance(named: isDark ? .darkAqua : .aqua)
            win.backgroundColor = NSColor(palette.bgChat)
            win.contentView = hosting
            win.displayIfNeeded()
            hosting.layoutSubtreeIfNeeded()
            RunLoop.main.run(until: Date().addingTimeInterval(0.08))
            win.displayIfNeeded()
            hosting.layoutSubtreeIfNeeded()

            let bounds = hosting.bounds
            guard let rep = hosting.bitmapImageRepForCachingDisplay(in: bounds) else { return }
            hosting.cacheDisplay(in: bounds, to: rep)
            if let png = rep.representation(using: .png, properties: [:]) {
                try? png.write(to: outURL.appendingPathComponent(name))
            }
            win.orderOut(nil)
        }

        // Helper to build a rich streaming + process-trace + queued-prompts store
        func makeRichChatStore(dark: Bool) -> AppStore {
            let s = AppStore(inMemory: true)
            if dark && s.state.themeMode != .DARK { s.toggleDarkMode() }
            let sid = s.createSession(projectId: "proj_nexus", title: "质量审查与过程流").id
            s.applyRemoteDelta(
                try! JSONDecoder().decode(
                    WireDeltaPatch.self,
                    from: Data("""
                    {
                        "rev": 500,
                        "kind": "session",
                        "session": {
                            "id": "\(sid)",
                            "title": "质量审查与过程流",
                            "projectId": "proj_nexus",
                            "providerName": "Antigravity",
                            "modelName": "Gemini 4 Neon",
                            "reasoningEffort": "HIGH",
                            "isRunning": true,
                            "messages": [
                                {
                                    "id": "u_audit_1",
                                    "isUser": true,
                                    "text": "检查会话流式思考链渲染与队列引导协同状态，给出排查报告。",
                                    "timestamp": "13:40"
                                },
                                {
                                    "id": "a_audit_1",
                                    "isUser": false,
                                    "text": "已完成服务端流式事件归并核对：\\n\\n1. 思考链 `thinkingChunk` 需与 `messageChunk` 一并按帧节流合并。\\n2. 重连时须校正 `isRunning` 与残留占位状态。\\n\\n```go\\nfunc upserted() bool { return true }\\n```",
                                    "timestamp": "13:40",
                                    "providerName": "Antigravity",
                                    "modelName": "Gemini 4 Neon",
                                    "effortLabel": "HIGH",
                                    "thinkingText": "第一步：核对 daemon/internal/server/http.go 中 wsClient 通道满载退避逻辑；\\n第二步：检查 Client 端断线重连后是否会保留孤立的 isRunning 状态。",
                                    "processSteps": [
                                        {
                                            "uid": "st_1",
                                            "title": "读取文件 · engine.go",
                                            "command": "read_file daemon/internal/orchestrator/engine.go",
                                            "durationLabel": "0.1s",
                                            "outputLog": "Verified RefreshSubscriptions startup order",
                                            "isWarning": false
                                        },
                                        {
                                            "uid": "st_2",
                                            "title": "运行单元测试 · go test -race",
                                            "command": "go test -race ./internal/server ./internal/orchestrator",
                                            "durationLabel": "运行中",
                                            "outputLog": "",
                                            "isWarning": false
                                        }
                                    ]
                                }
                            ],
                            "queuedPrompts": [
                                { "id": "q_1", "text": "结束后顺便跑一遍 Swift 与 Android 回归测试", "createdAt": "13:41" },
                                { "id": "q_2", "text": "导出最终对比报告到 AUDIT.md", "createdAt": "13:41" }
                            ]
                        }
                    }
                    """.utf8)
                )
            )
            s.selectSession(sid)
            return s
        }

        let emptyLight = AppStore(inMemory: true)
        emptyLight.openOrReuseBlankStandaloneSession()
        savePNG("01_chat_empty_light.png", width: 1340, height: 860, isDark: false) {
            MiloRootView(store: emptyLight).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let emptyDark = AppStore(inMemory: true)
        emptyDark.toggleDarkMode()
        emptyDark.openOrReuseBlankStandaloneSession()
        savePNG("02_chat_empty_dark.png", width: 1340, height: 860, isDark: true) {
            MiloRootView(store: emptyDark).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let richDark = makeRichChatStore(dark: true)
        savePNG("03_chat_process_queue_dark.png", width: 1340, height: 860, isDark: true) {
            MiloRootView(store: richDark).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let richLight = makeRichChatStore(dark: false)
        savePNG("04_chat_process_queue_light.png", width: 1340, height: 860, isDark: false) {
            MiloRootView(store: richLight).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        savePNG("05_chat_compact_980_dark.png", width: 980, height: 660, isDark: true) {
            MiloRootView(store: richDark).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let projectsStore = AppStore(inMemory: true)
        projectsStore.openProjectsHub()
        savePNG("06_projects_hub_light.png", width: 1340, height: 860, isDark: false) {
            MiloRootView(store: projectsStore).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let tasksStore = AppStore(inMemory: true)
        tasksStore.toggleDarkMode()
        tasksStore.openScheduledTasks()
        savePNG("07_scheduled_tasks_dark.png", width: 1340, height: 860, isDark: true) {
            MiloRootView(store: tasksStore).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let settingsExec = AppStore(inMemory: true)
        settingsExec.toggleDarkMode()
        settingsExec.openSettings(.EXECUTION)
        savePNG("08_settings_execution_dark.png", width: 780, height: 560, isDark: true) {
            SettingsModalView(store: settingsExec)
        }

        let settingsSub = AppStore(inMemory: true)
        settingsSub.openSettings(.SUBSCRIPTIONS)
        savePNG("09_settings_subscriptions_light.png", width: 780, height: 560, isDark: false) {
            SettingsModalView(store: settingsSub)
        }

        let settingsApp = AppStore(inMemory: true)
        settingsApp.toggleDarkMode()
        settingsApp.openSettings(.APPEARANCE)
        savePNG("10_settings_appearance_dark.png", width: 780, height: 560, isDark: true) {
            SettingsModalView(store: settingsApp)
        }

        let botDark = AppStore(inMemory: true)
        botDark.toggleDarkMode()
        botDark.selectDockItem(SeedData.coreBotId)
        savePNG("11_bot_workspace_dark.png", width: 1340, height: 860, isDark: true) {
            MiloRootView(store: botDark).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        let panelLight = AppStore(inMemory: true)
        panelLight.selectDockItem(SeedData.corePanelId)
        savePNG("12_panel_overview_light.png", width: 1340, height: 860, isDark: false) {
            MiloRootView(store: panelLight).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }

        // 13. Markdown table + inline code + 1-line user bubble + Quiet Luxury ChatApprovalCard verification
        let tableApprovalStore = AppStore(inMemory: true)
        let tableSid = tableApprovalStore.createSession(projectId: "proj_nexus", title: "表格与审批卡片验收").id
        tableApprovalStore.applyRemoteDelta(
            try! JSONDecoder().decode(
                WireDeltaPatch.self,
                from: Data("""
                {
                    "rev": 510,
                    "kind": "session",
                    "session": {
                        "id": "\(tableSid)",
                        "title": "表格与审批卡片验收",
                        "projectId": "proj_nexus",
                        "providerName": "Claude",
                        "modelName": "Claude 4.6 Opus",
                        "reasoningEffort": "HIGH",
                        "isRunning": false,
                        "messages": [
                            {
                                "id": "u_tbl_1",
                                "isUser": true,
                                "text": "对比各端 UI 修复进度并准备执行发布脚本",
                                "timestamp": "13:50"
                            },
                            {
                                "id": "a_tbl_1",
                                "isUser": false,
                                "text": "各端修复状态对比如下（含 `style: .circular` 与 `milo-table-card` 校验）：\\n\\n| 平台 | 核心修复 | 回归状态 |\\n| --- | --- | --- |\\n| `macOS` | Tahoe 描边、表格对齐、空状态居中 | 已通过 |\\n| `Linux GTK4` | 原生渐变清除、响应式宽度、O(1) 流式 | 已同步 |\\n| `Android` | 步骤摘要去重与四端契约对齐 | 已通过 |\\n\\n请确认是否执行下方工作区检查命令：",
                                "timestamp": "13:50",
                                "providerName": "Claude",
                                "modelName": "Claude 4.6 Opus",
                                "effortLabel": "HIGH",
                                "approvalCard": {
                                    "id": "ap_audit_1",
                                    "title": "执行全栈质量回归门禁脚本",
                                    "hostName": "MacBook-Pro",
                                    "commandPreview": "bash qa/scripts/run_qa_suite.sh",
                                    "riskLabel": "只读校验",
                                    "decision": "PENDING"
                                }
                            }
                        ]
                    }
                }
                """.utf8)
            )
        )
        tableApprovalStore.selectSession(tableSid)
        savePNG("13_chat_table_approval_light.png", width: 1340, height: 860, isDark: false) {
            MiloRootView(store: tableApprovalStore).safeAreaInset(edge: .top, spacing: 0) { Color.clear.frame(height: 32) }
        }
    }

    func testMarkdownBlockCachePrefixHitAndRemoteDeltaReconciliation() {
        let doc1 = "# Heading One\n\nParagraph alpha with **bold** text."
        let doc2 = doc1 + "\n\n```swift\nlet cached = true\n```"
        let kinds1 = MiloMarkdownInspector.blockKinds(for: doc1)
        let kinds2 = MiloMarkdownInspector.blockKinds(for: doc2)
        XCTAssertEqual(kinds1, [.heading, .paragraph])
        XCTAssertEqual(kinds2, [.heading, .paragraph, .code])
        XCTAssertEqual(MiloMarkdownInspector.blockKinds(for: doc2), kinds2)

        let store = AppStore(inMemory: true)
        let proj = store.createProject(name: "Temp Delta Proj")
        let sess = store.createSession(projectId: proj.id, title: "Temp Delta Session")
        let task = store.createScheduledTask(title: "Temp Task", prompt: "ping", cadence: .DAILY, timeLabel: "08:00")
        let botId = store.state.bots.first?.id ?? ""
        let convId = store.state.botConversations.first?.id ?? ""

        store.applyRemoteDelta(
            WireDeltaPatch(
                rev: 99,
                kind: "sync.delta",
                deletedSessionId: sess.id,
                deletedProjectId: proj.id,
                deletedBotId: botId.isEmpty ? nil : botId,
                deletedBotConvId: convId.isEmpty ? nil : convId,
                deletedTaskId: task.id
            )
        )

        XCTAssertFalse(store.state.sessions.contains(where: { $0.id == sess.id }))
        XCTAssertFalse(store.state.projects.contains(where: { $0.id == proj.id }))
        XCTAssertFalse(store.state.scheduledTasks.contains(where: { $0.id == task.id }))
        if !botId.isEmpty {
            XCTAssertFalse(store.state.bots.contains(where: { $0.id == botId }))
        }
        if !convId.isEmpty {
            XCTAssertFalse(store.state.botConversations.contains(where: { $0.id == convId }))
        }

        // Remote settings delta updates global default model & permission cleanly
        store.applyRemoteDelta(
            WireDeltaPatch(
                rev: 100,
                kind: "settingsUpdate",
                settings: WireExecutionSettings(
                    defaultWorkspaceIsolation: "WORKTREE",
                    defaultProjectsRootPath: "~/Workspace",
                    worktreeLocationMode: "CENTRAL_CACHE",
                    defaultBranchPrefix: "feat/",
                    autoInitGitOnCreate: true,
                    autoPullBeforeWorktree: true,
                    midTurnSendMode: "STEER",
                    defaultProviderName: "ChatGPT",
                    defaultModelName: "GPT-5.4",
                    defaultReasoningEffort: "HIGH",
                    defaultModelPermission: "FULL_ACCESS",
                    defaultFastMode: true
                )
            )
        )
        XCTAssertEqual(store.state.defaultProviderName, "ChatGPT")
        XCTAssertEqual(store.state.defaultModelName, "GPT-5.4")
        XCTAssertEqual(store.state.defaultModelPermission, .FULL_ACCESS)
        XCTAssertTrue(store.state.defaultFastMode)
    }

    func testMarkdownRenderCacheEquatableAndOnDemandAnchorRouting() throws {
        // 1. Verify inline AttributedString + code highlight cache hits and fast repeat cost
        let sampleParagraph = "Check **streaming performance** with `MarkdownContentView.equatable()` and [doc](file:///tmp/perf.md)."
        let sampleCode = (1...80).map { "let item\($0) = \"value_\($0)\" // comment \($0)" }.joined(separator: "\n")

        let first = MiloMarkdownInspector.renderCacheDiagnostics(markdown: sampleParagraph, code: sampleCode, isDark: true)
        XCTAssertEqual(first.codeLineCount, 80)
        XCTAssertGreaterThan(first.inlineChars, 20)

        let warmT0 = CFAbsoluteTimeGetCurrent()
        var last = first
        for _ in 0..<50 {
            last = MiloMarkdownInspector.renderCacheDiagnostics(markdown: sampleParagraph, code: sampleCode, isDark: true)
        }
        let warmPerCallMs = ((CFAbsoluteTimeGetCurrent() - warmT0) * 1000.0) / 50.0
        XCTAssertEqual(last.codeLineCount, 80)
        XCTAssertLessThan(warmPerCallMs, 2.0, "Warm cache lookup should be sub-2ms, got \(warmPerCallMs)ms")

        // 2. Verify MarkdownContentView Equatable short-circuits closure changes & honors text/isDark changes
        let viewA = MarkdownContentView(text: sampleParagraph, isDark: true) { _ in }
        let viewB = MarkdownContentView(text: sampleParagraph, isDark: true) { _ in print("other closure") }
        let viewDarkChanged = MarkdownContentView(text: sampleParagraph, isDark: false)
        let viewTextChanged = MarkdownContentView(text: sampleParagraph + "!", isDark: true)
        XCTAssertEqual(viewA, viewB)
        XCTAssertNotEqual(viewA, viewDarkChanged)
        XCTAssertNotEqual(viewA, viewTextChanged)

        // 3. Verify zero-GeometryReader MiloRightClickRouter computes accurate on-demand rects
        let store = AppStore(inMemory: true)
        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1200, height: 860),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.isReleasedWhenClosed = false
        defer {
            win.contentView = nil
            win.orderOut(nil)
        }
        win.contentView = host
        host.frame = NSRect(x: 0, y: 0, width: 1200, height: 860)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.06))
        host.layoutSubtreeIfNeeded()

        let rects = MiloRightClickRouter.shared.debugAnchorRects(in: win)
        let sessionRect = try XCTUnwrap(rects.first(where: { $0.tag.hasPrefix("session:") }))
        XCTAssertLessThanOrEqual(sessionRect.rectInWindow.height, 40.0)
        let hit = try XCTUnwrap(
            MiloRightClickRouter.shared.hitTestAnchor(
                in: win,
                at: NSPoint(x: sessionRect.rectInWindow.midX, y: sessionRect.rectInWindow.midY)
            )
        )
        XCTAssertEqual(hit.tag, sessionRect.tag)
        let screenRect = try XCTUnwrap(MiloRightClickRouter.shared.screenRect(forTag: sessionRect.tag, in: win))
        XCTAssertGreaterThan(screenRect.width, 40.0)
        XCTAssertLessThanOrEqual(screenRect.height, 40.0)
    }

    func testUnifiedThemeColorPresetsAndCustomHexUpdateBubbleAndAccent() throws {
        // 1. Verify New ChatGPT neutral canvas tokens & non-emerald presets never fall back to legacy green
        let lightDefault = MiloPalette.resolve(isDark: false, preset: .OBSIDIAN)
        XCTAssertEqual(lightDefault.bgChatHex, "#F9F9F9")
        XCTAssertEqual(lightDefault.accentHex, "#0D0D0D")
        XCTAssertEqual(lightDefault.userBubbleHex, "#171717")
        XCTAssertEqual(lightDefault.botBubbleIn, Color(hex: "#F3F3F3"))
        XCTAssertTrue(MiloColorMath.bubbleNeedsContrastOutline(bubbleHex: "#FFFFFF", canvasHex: lightDefault.bgChatHex))

        let darkDefault = MiloPalette.resolve(isDark: true, preset: .OBSIDIAN)
        XCTAssertEqual(darkDefault.bgChatHex, "#212121")
        XCTAssertEqual(darkDefault.accentHex, "#ECECEC")
        XCTAssertEqual(darkDefault.userBubbleHex, "#2F2F2F")
        XCTAssertEqual(darkDefault.botBubbleIn, Color(hex: "#2A2A2A"))

        for isDark in [false, true] {
            for preset in ThemeColorPreset.allCases where preset != .EMERALD {
                let pal = MiloPalette.resolve(isDark: isDark, preset: preset, customHex: "#2563EB")
                XCTAssertNotEqual(pal.accentHex, "#10A37F", "Legacy green leaked in \(preset) dark=\(isDark)")
                XCTAssertNotEqual(pal.accentHex, "#19C396", "Legacy green leaked in \(preset) dark=\(isDark)")
                let lum = MiloColorMath.relativeLuminance(hex: pal.accentHex)
                if isDark {
                    XCTAssertGreaterThanOrEqual(lum, 0.20, "Accent \(pal.accentHex) too dark on dark canvas for \(preset)")
                } else {
                    XCTAssertLessThanOrEqual(lum, 0.42, "Accent \(pal.accentHex) too light on white canvas for \(preset)")
                }
            }

            let blue = MiloPalette.resolve(isDark: isDark, preset: .OCEAN_BLUE)
            let rose = MiloPalette.resolve(isDark: isDark, preset: .CRIMSON_ROSE)
            XCTAssertNotEqual(blue.accentHex, rose.accentHex)
            XCTAssertNotEqual(blue.userBubbleHex, rose.userBubbleHex)

            // Light & dark custom colors enforce readable accent and contrasting ink
            let warmYellow = MiloPalette.resolve(isDark: isDark, preset: .CUSTOM, customHex: "#FDE68A")
            XCTAssertEqual(warmYellow.userBubbleHex, "#FDE68A")
            XCTAssertNotEqual(warmYellow.accentHex, "#10A37F")
            XCTAssertNotEqual(warmYellow.accentHex, "#19C396")
            if !isDark {
                XCTAssertLessThanOrEqual(MiloColorMath.relativeLuminance(hex: warmYellow.accentHex), 0.40)
            }

            let deepNavy = MiloPalette.resolve(isDark: isDark, preset: .CUSTOM, customHex: "#1E293B")
            XCTAssertEqual(deepNavy.userBubbleHex, "#1E293B")
            if isDark {
                XCTAssertGreaterThanOrEqual(MiloColorMath.relativeLuminance(hex: deepNavy.accentHex), 0.22)
            }
        }

        // 2. Store setter round-trip + Markdown Equatable invalidation on accentHex change
        let store = AppStore(inMemory: true)
        XCTAssertEqual(store.state.themeColorPreset, .OBSIDIAN)
        store.setThemeColorPreset(.TWILIGHT_PURPLE)
        XCTAssertEqual(store.state.themeColorPreset, .TWILIGHT_PURPLE)
        store.setCustomThemeColorHex("3b82f6")
        XCTAssertEqual(store.state.themeColorPreset, .CUSTOM)
        XCTAssertEqual(store.state.customThemeColorHex, "#3B82F6")

        let viewBlue = MarkdownContentView(text: "[link](https://example.com)", accentHex: "#1A56DB")
        let viewRose = MarkdownContentView(text: "[link](https://example.com)", accentHex: "#BE123C")
        XCTAssertNotEqual(viewBlue, viewRose)

        // 3. Prose run coalescing keeps blockKinds intact while cutting SwiftUI Text subviews
        let multiParaDoc = "# Section\n\nFirst paragraph.\n\nSecond paragraph.\n\nThird paragraph."
        XCTAssertEqual(MiloMarkdownInspector.blockKinds(for: multiParaDoc), [.heading, .paragraph, .paragraph, .paragraph])
        XCTAssertEqual(MiloMarkdownInspector.renderUnitCount(for: multiParaDoc), 1)

        // 4. Verify MiloScrollTunerNSView binds to NSScrollViews after AppKit layout pass
        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 1200, height: 860),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.isReleasedWhenClosed = false
        defer {
            win.contentView = nil
            win.orderOut(nil)
        }
        win.contentView = host
        host.frame = NSRect(x: 0, y: 0, width: 1200, height: 860)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.08))
        host.layoutSubtreeIfNeeded()

        var scrollViews: [NSScrollView] = []
        func collectScrollViews(_ v: NSView) {
            if let sv = v as? NSScrollView { scrollViews.append(sv) }
            for sub in v.subviews { collectScrollViews(sub) }
        }
        collectScrollViews(host)
        XCTAssertFalse(scrollViews.isEmpty)
        XCTAssertTrue(
            scrollViews.contains(where: { !$0.drawsBackground && $0.wantsLayer && $0.contentView.wantsLayer }),
            "Expected MiloScrollTunerNSView to configure drawsBackground=false and layer backing on chat/sidebar NSScrollViews"
        )
    }

    func testVirtualizedChatScroll120HzFrameBudgetAndZeroJump() throws {
        // 1. Populate an 80-message rich multi-block session (> 20,000pt tall)
        let store = AppStore(inMemory: true)
        let session = store.createSession(projectId: "proj_nexus", title: "120Hz Virtual Scroll Benchmark")
        var seedMessages: [[String: Any]] = []
        for i in 0..<80 {
            let isUser = (i % 2 == 0)
            if isUser {
                seedMessages.append([
                    "id": "bench_msg_\(i)",
                    "isUser": true,
                    "text": "请检查第 \(i) 轮并发同步、虚拟化滚动帧耗时与 `MiloVirtualizedScrollView` 缓存命中逻辑。",
                    "timestamp": "14:\(String(format: "%02d", i % 60))"
                ])
            } else {
                seedMessages.append([
                    "id": "bench_msg_\(i)",
                    "isUser": false,
                    "text": """
                    ### 第 \(i) 轮架构核查结果

                    已完成窗口尺寸、行高缓存与离屏回收路径检查：

                    - [x] `MiloVirtualRowHeightCache` 按 `(scope, rowId, revisionKey, widthHalfPt)` 精确命中
                    - [x] 仅挂载可见区及 ±640pt 缓冲行，避免 `NSTrackingArea` 与 `_SelectableTextView` 膨胀

                    | 阶段 | 状态 | 说明 |
                    | --- | --- | --- |
                    | 测量 | OK | 单实例 `NSHostingController` |
                    | 滚动 | OK | 120Hz 主线程 P95 < 3ms |

                    ```swift
                    func renderFrame\(i)(offset: CGFloat) -> CGFloat {
                        let clamped = max(0, offset)
                        return clamped * 0.5
                    }
                    ```
                    """,
                    "timestamp": "14:\(String(format: "%02d", i % 60))",
                    "providerName": "Antigravity",
                    "modelName": "Gemini 4 Neon",
                    "thinkingText": "Step \(i): verifying frame pacing & height stability."
                ])
            }
        }
        let patchDict: [String: Any] = [
            "rev": 999,
            "kind": "session",
            "session": [
                "id": session.id,
                "title": "120Hz Virtual Scroll Benchmark",
                "projectId": "proj_nexus",
                "providerName": "Antigravity",
                "modelName": "Gemini 4 Neon",
                "reasoningEffort": "HIGH",
                "isRunning": false,
                "messages": seedMessages
            ]
        ]
        let patchData = try JSONSerialization.data(withJSONObject: patchDict)
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: patchData))
        store.selectSession(session.id)

        // 2. Host MiloRootView in a 1340x860 NSWindow
        let palette = MiloPalette.forDark(true)
        let rootView = MiloRootView(store: store)
            .frame(width: 1340, height: 860)
            .environment(\.miloPalette, palette)
            .preferredColorScheme(.dark)
        let host = NSHostingView(rootView: rootView)
        host.frame = NSRect(x: 0, y: 0, width: 1340, height: 860)
        let win = NSWindow(
            contentRect: NSRect(x: -10000, y: -10000, width: 1340, height: 860),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        win.isReleasedWhenClosed = false
        defer {
            win.contentView = nil
            win.orderOut(nil)
        }
        win.appearance = NSAppearance(named: .darkAqua)
        win.contentView = host
        host.layoutSubtreeIfNeeded()

        func findVirtualDoc(in view: NSView) -> MiloVirtualDocumentNSView? {
            if let doc = view as? MiloVirtualDocumentNSView { return doc }
            for sub in view.subviews {
                if let found = findVirtualDoc(in: sub) { return found }
            }
            return nil
        }

        let warmDeadline = Date().addingTimeInterval(4.0)
        while Date() < warmDeadline {
            RunLoop.main.run(until: Date().addingTimeInterval(0.015))
            if let doc = findVirtualDoc(in: host), doc.debugRowCount > 0, doc.debugWarmedRowCount == doc.debugRowCount {
                break
            }
        }
        host.layoutSubtreeIfNeeded()
        CATransaction.flush()

        let docView = try XCTUnwrap(findVirtualDoc(in: host))
        let scrollView = try XCTUnwrap(docView.enclosingScrollView)
        let clipView = scrollView.contentView

        XCTAssertGreaterThanOrEqual(docView.debugRowCount, 80)
        XCTAssertEqual(docView.debugWarmedRowCount, docView.debugRowCount)
        XCTAssertGreaterThan(docView.frame.height, 20_000)
        XCTAssertLessThanOrEqual(docView.debugMountedRowCount, 18)

        // Verify long bullet-heavy Markdown splits cleanly into virtual chunks without breaking code fences or tables
        let monsterBullets = (0..<90).map { "- 第 \($0) 项：**高性能 120Hz 滚动** 瓦片化检查项 `tile_\($0)`" }.joined(separator: "\n")
        let monsterDoc = """
        ### 综合性能诊断

        \(monsterBullets)

        ```swift
        func keepFenceIntact() {
            let a = 1
            let b = 2
            print(a + b)
        }
        ```
        """
        let chunks = MiloMarkdownInspector.splitLongMarkdownForVirtualization(monsterDoc)
        XCTAssertGreaterThan(chunks.count, 3)
        let fenceChunk = chunks.first { $0.contains("func keepFenceIntact()") }
        XCTAssertNotNil(fenceChunk)
        XCTAssertEqual(fenceChunk?.components(separatedBy: "```").count, 3, "Code fence must remain intact inside a single virtual chunk")

        // 3A. Realistic High-Velocity 120Hz ProMotion Trackpad Flick WITH AppKit Responsive Scrolling prepareContent(in:)
        let startMaxY = max(0, docView.frame.height - clipView.bounds.height)
        XCTAssertGreaterThan(startMaxY, 19_000)

        var flickMs: [Double] = []
        var flickClipMs: [Double] = []
        var flickLayoutMs: [Double] = []
        flickMs.reserveCapacity(180)
        flickClipMs.reserveCapacity(180)
        flickLayoutMs.reserveCapacity(180)

        var flickY = startMaxY
        for frame in 0..<180 {
            let delta: CGFloat = frame < 90 ? -48.0 : 48.0
            let maxY = max(0, docView.frame.height - clipView.bounds.height)
            flickY = max(0, min(maxY, flickY + delta))
            let prepRect = NSRect(
                x: 0,
                y: max(0, flickY - 1200),
                width: clipView.bounds.width,
                height: clipView.bounds.height + 2400
            )
            let t0 = CFAbsoluteTimeGetCurrent()
            docView.prepareContent(in: prepRect)
            clipView.scroll(to: NSPoint(x: 0, y: flickY))
            scrollView.reflectScrolledClipView(clipView)
            let t1 = CFAbsoluteTimeGetCurrent()
            host.layoutSubtreeIfNeeded()
            CATransaction.flush()
            let t2 = CFAbsoluteTimeGetCurrent()
            flickClipMs.append((t1 - t0) * 1000.0)
            flickLayoutMs.append((t2 - t1) * 1000.0)
            flickMs.append((t2 - t0) * 1000.0)
        }

        let sortedFlick = flickMs.sorted()
        let flickP50 = sortedFlick[sortedFlick.count / 2]
        let flickP95 = sortedFlick[Int(Double(sortedFlick.count - 1) * 0.95)]
        let flickMax = sortedFlick.last ?? 0
        let sortedFlickClip = flickClipMs.sorted()
        let sortedFlickLayout = flickLayoutMs.sorted()
        print(
            String(
                format: "[BENCH] virtual_chat_flick_120hz_180frames p50_ms=%.3f p95_ms=%.3f max_ms=%.3f (clip p50=%.3f p95=%.3f | layout p50=%.3f p95=%.3f) mounted_rows=%d doc_height=%.1f",
                flickP50, flickP95, flickMax,
                sortedFlickClip[sortedFlickClip.count / 2], sortedFlickClip[Int(Double(sortedFlickClip.count - 1) * 0.95)],
                sortedFlickLayout[sortedFlickLayout.count / 2], sortedFlickLayout[Int(Double(sortedFlickLayout.count - 1) * 0.95)],
                docView.debugMountedRowCount, docView.frame.height
            )
        )
        let flickP99 = sortedFlick[Int(Double(sortedFlick.count - 1) * 0.99)]
        let isVirtualizedCI = ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] != nil
            || ProcessInfo.processInfo.environment["CI"] != nil
        XCTAssertLessThan(flickP50, 1.0, "120Hz trackpad flick median exceeded 1.0ms: \(flickP50)")
        XCTAssertLessThan(flickP95, 3.0, "120Hz trackpad flick P95 exceeded 3.0ms: \(flickP95)")
        if isVirtualizedCI {
            XCTAssertLessThan(flickP99, 8.33, "120Hz trackpad flick P99 exceeded 8.33ms budget on CI: \(flickP99)")
            XCTAssertLessThan(flickMax, 35.0, "120Hz trackpad flick max exceeded virtualized CI ceiling: \(flickMax)")
        } else {
            XCTAssertLessThan(flickMax, 8.33, "120Hz trackpad flick max exceeded 8.33ms budget: \(flickMax)")
        }

        // 3B. Full-Conversation 25,000pt Scrollbar-Thumb Sweep (120 steps bottom -> top -> bottom)
        let initialHeight = docView.frame.height
        var sweepMs: [Double] = []
        sweepMs.reserveCapacity(120)
        for frame in 0..<120 {
            let maxY = max(0, docView.frame.height - clipView.bounds.height)
            let targetY: CGFloat
            if frame < 60 {
                let t = CGFloat(frame) / 59.0
                targetY = maxY * (1.0 - t)
            } else {
                let t = CGFloat(frame - 60) / 59.0
                targetY = maxY * t
            }
            let t0 = CFAbsoluteTimeGetCurrent()
            clipView.scroll(to: NSPoint(x: 0, y: max(0, min(maxY, targetY))))
            scrollView.reflectScrolledClipView(clipView)
            host.layoutSubtreeIfNeeded()
            sweepMs.append((CFAbsoluteTimeGetCurrent() - t0) * 1000.0)
        }

        let sortedSweep = sweepMs.sorted()
        let sweepP50 = sortedSweep[sortedSweep.count / 2]
        let sweepP95 = sortedSweep[Int(Double(sortedSweep.count - 1) * 0.95)]
        let sweepMax = sortedSweep.last ?? 0
        print(
            String(
                format: "[BENCH] virtual_chat_fullsweep_120steps p50_ms=%.3f p95_ms=%.3f max_ms=%.3f mounted_rows=%d doc_height=%.1f",
                sweepP50, sweepP95, sweepMax, docView.debugMountedRowCount, docView.frame.height
            )
        )
        XCTAssertLessThan(sweepP95, 6.0, "Full-conversation sweep P95 exceeded 6.0ms: \(sweepP95)")
        XCTAssertLessThanOrEqual(docView.debugMountedRowCount, 18)

        // 4. Verify 0.0pt document height drift across the full sweep
        XCTAssertLessThan(abs(docView.frame.height - initialHeight), 1.0)

        // 5. Verify jumpRequest accurately scrolls a distant message into view
        let jumpRows = (0..<40).map { i in
            MiloVirtualRowItem(id: "jump_\(i)", revisionKey: i, estimatedHeight: 80) {
                AnyView(Text("Row \(i)").frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 24))
            }
        }
        let jumpView = MiloVirtualizedScrollView(
            scopeKey: "jump_scope",
            items: jumpRows,
            jumpRequest: MiloVirtualScrollJump(seq: 1, rowId: "jump_5", anchor: .center, animated: false)
        )
        .frame(width: 900, height: 500)
        .environment(\.miloPalette, palette)

        let jumpHost = NSHostingView(rootView: jumpView)
        jumpHost.frame = NSRect(x: 0, y: 0, width: 900, height: 500)
        let jumpWin = NSWindow(
            contentRect: NSRect(x: -10000, y: -10000, width: 900, height: 500),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        jumpWin.isReleasedWhenClosed = false
        defer {
            jumpWin.contentView = nil
            jumpWin.orderOut(nil)
        }
        jumpWin.contentView = jumpHost
        jumpHost.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        jumpHost.layoutSubtreeIfNeeded()

        let jumpDoc = try XCTUnwrap(findVirtualDoc(in: jumpHost))
        let jumpScroll = try XCTUnwrap(jumpDoc.enclosingScrollView)
        XCTAssertLessThan(jumpScroll.contentView.bounds.minY, 800, "Expected jumpRequest to scroll near jump_5 near top")
        win.orderOut(nil)
        jumpWin.orderOut(nil)
    }

    func testSanitizeSessionReplayDuplicatesPeelsChainedHistoryAndPreservesShortOpenings() {
        let t1 = String(repeating: "第一轮关于 iOS 开发的费用说明与免费本地真机调试流程。", count: 2)
        let t2 = String(repeating: "第二轮围绕苹果抽成政策、欧盟 DMA 法规和第三方应用商店的补充回答。", count: 2)
        let t3 = String(repeating: "第三轮总结跨平台分发成本和审核周期的实际对比建议。", count: 2)
        let th1 = String(repeating: "First turn extended chain-of-thought reasoning trace analysis.", count: 2)
        let th2 = String(repeating: "Second turn fresh reasoning trace for follow-up question.", count: 2)

        var sess = ChatSession(
            id: "sess_swift_sanitize",
            title: "Swift Sanitize Test",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Gemini 4 Neon",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(id: "u1", isUser: true, text: "Q1", timestamp: "10:00"),
                ChatMessage(
                    id: "a1",
                    isUser: false,
                    text: t1,
                    timestamp: "10:00",
                    thinkingText: th1,
                    processSteps: [
                        BotProcessStep(title: "Read", command: "read", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "step_1"),
                        BotProcessStep(title: "思考", command: "100 tok", durationLabel: "已完成", outputLog: "", isWarning: false, uid: "agy_thought_usage"),
                    ]
                ),
                ChatMessage(id: "u2", isUser: true, text: "Q2", timestamp: "10:01"),
                ChatMessage(
                    id: "a2",
                    isUser: false,
                    text: t1 + t2,
                    timestamp: "10:01",
                    thinkingText: th1 + th2,
                    processSteps: [
                        BotProcessStep(title: "Read", command: "read", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "step_1"),
                        BotProcessStep(title: "Bash", command: "ls", durationLabel: "0.2s", outputLog: "ok", isWarning: false, uid: "step_2"),
                        BotProcessStep(title: "思考", command: "200 tok", durationLabel: "已完成", outputLog: "", isWarning: false, uid: "agy_thought_usage"),
                    ]
                ),
                ChatMessage(id: "u3", isUser: true, text: "Q3", timestamp: "10:02"),
                ChatMessage(
                    id: "a3",
                    isUser: false,
                    text: t1 + t2 + "\n" + t3,
                    timestamp: "10:02",
                    thinkingText: th1 + th2,
                    processSteps: [
                        BotProcessStep(title: "Read", command: "read", durationLabel: "0.1s", outputLog: "ok", isWarning: false, uid: "step_1"),
                        BotProcessStep(title: "Bash", command: "ls", durationLabel: "0.2s", outputLog: "ok", isWarning: false, uid: "step_2"),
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
        XCTAssertEqual(sess.messages[1].text, t1)
        XCTAssertEqual(sess.messages[3].text, t2)
        XCTAssertEqual(sess.messages[5].text, t3)
        XCTAssertEqual(sess.messages[1].thinkingText, th1)
        XCTAssertEqual(sess.messages[3].thinkingText, th2)
        XCTAssertNil(sess.messages[5].thinkingText)
        XCTAssertEqual(sess.messages[3].processSteps.compactMap { $0.uid }, ["step_2", "agy_thought_usage"])
        XCTAssertTrue(sess.messages[5].processSteps.isEmpty)

        var shortSess = ChatSession(
            id: "sess_swift_short",
            title: "Short Safety",
            projectId: nil,
            groupLabel: "今天",
            modelName: "GPT-6.2",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(id: "su1", isUser: true, text: "hi", timestamp: "10:00"),
                ChatMessage(id: "sa1", isUser: false, text: "好的，没问题。", timestamp: "10:00"),
                ChatMessage(id: "su2", isUser: true, text: "next", timestamp: "10:01"),
                ChatMessage(id: "sa2", isUser: false, text: "好的，没问题。下面继续展开方案。", timestamp: "10:01"),
            ],
            providerName: "ChatGPT",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        AppStore.sanitizeSessionReplayDuplicates(&shortSess)
        XCTAssertEqual(shortSess.messages[3].text, "好的，没问题。下面继续展开方案。")

        // Verify run-local step UIDs (agy_plan / call_0) in subsequent distinct turns are never falsely wiped
        var runLocalSess = ChatSession(
            id: "sess_swift_runlocal",
            title: "Run-Local Step Preservation",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Gemini 4 Neon",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(id: "ru1", isUser: true, text: "turn 1", timestamp: "10:00"),
                ChatMessage(
                    id: "ra1",
                    isUser: false,
                    text: "第一轮正常回答。",
                    timestamp: "10:00",
                    thinkingText: th1,
                    processSteps: [
                        BotProcessStep(title: "计划", command: "plan v1", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "agy_plan"),
                        BotProcessStep(title: "终端", command: "git status", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "call_0")
                    ]
                ),
                ChatMessage(id: "ru2", isUser: true, text: "turn 2", timestamp: "10:01"),
                ChatMessage(
                    id: "ra2",
                    isUser: false,
                    text: "第二轮全新回答。",
                    timestamp: "10:01",
                    thinkingText: th1 + th2,
                    processSteps: [
                        BotProcessStep(title: "计划", command: "plan v2", durationLabel: "0.1s", outputLog: "", isWarning: false, uid: "agy_plan"),
                        BotProcessStep(title: "终端", command: "swift test", durationLabel: "0.2s", outputLog: "", isWarning: false, uid: "call_0")
                    ]
                )
            ],
            providerName: "Antigravity",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        AppStore.sanitizeSessionReplayDuplicates(&runLocalSess)
        XCTAssertEqual(runLocalSess.messages[3].processSteps.count, 2, "Fresh turn agy_plan and call_0 steps must be preserved")
    }

    func testWirePoisonPillDecodingAndSSRFHostChecks() throws {
        // 1. Verify BotTicketStatus=FAILED, nil slices (options/files/lines: null), and browser takeover fields decode cleanly
        let json = """
        {
            "id": "bconv_poison",
            "botId": "bot_chief",
            "title": "Poison Pill Check",
            "messageSeq": 42,
            "tickets": [
                {"id": "tk_1", "title": "Subtask", "engineName": "Claude", "status": "FAILED", "summary": "timeout"},
                {"id": "tk_2", "title": "Future", "engineName": "Claude", "status": "FUTURE_UNKNOWN_STATE", "summary": ""}
            ],
            "queuedPrompts": [
                {"id": "qp_1", "text": "hello", "createdAt": "刚刚", "isLockedDispatched": false, "topicId": "tp_9", "attachments": null}
            ],
            "messages": [
                {
                    "id": "b_1",
                    "isFromUser": false,
                    "text": "请确认",
                    "questionCard": {"id": "qc_1", "question": "请输入自定义参数", "options": null},
                    "runDiffCard": {"summary": "0 files", "files": null},
                    "forwardRecord": {"title": "转发", "lines": null},
                    "takeoverCard": {
                        "id": "to_1",
                        "title": "登录验证",
                        "hostName": "Mac",
                        "detail": "请完成二次验证",
                        "isResolved": false,
                        "kind": "BROWSER",
                        "sessionId": "bs_1",
                        "pageUrl": "https://example.com/login",
                        "pageTitle": "Sign In",
                        "viewportMode": "DESKTOP",
                        "viewportWidth": 1280,
                        "viewportHeight": 800
                    }
                }
            ]
        }
        """
        let wireConv = try JSONDecoder().decode(WireBotConversation.self, from: Data(json.utf8))
        let domainConv = wireConv.toDomain()
        XCTAssertEqual(domainConv.messageSeq, 42)
        XCTAssertEqual(domainConv.tickets.first?.status, .FAILED)
        XCTAssertEqual(domainConv.tickets.last?.status, .QUEUED)
        XCTAssertEqual(domainConv.queuedPrompts.first?.topicId, "tp_9")
        XCTAssertEqual(domainConv.messages.first?.questionCard?.options, [])
        XCTAssertEqual(domainConv.messages.first?.runDiffCard?.files, [])
        XCTAssertEqual(domainConv.messages.first?.forwardRecord?.lines, [])
        XCTAssertEqual(domainConv.messages.first?.takeoverCard?.kind, "BROWSER")
        XCTAssertEqual(domainConv.messages.first?.takeoverCard?.pageUrl, "https://example.com/login")

        // Round-trip WireBotConversation preserves takeover browser fields & messageSeq
        let reencoded = try JSONEncoder().encode(WireBotConversation(domain: domainConv))
        let roundTrip = try JSONDecoder().decode(WireBotConversation.self, from: reencoded).toDomain()
        XCTAssertEqual(roundTrip.messageSeq, 42)
        XCTAssertEqual(roundTrip.messages.first?.takeoverCard?.pageUrl, "https://example.com/login")
        XCTAssertEqual(roundTrip.queuedPrompts.first?.topicId, "tp_9")

        // 2. Verify SSRF IP / NAT64 / decimal IP blocking
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("127.0.0.1"))
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("2130706433"))
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("64:ff9b::7f00:1"))
        XCTAssertTrue(MiloAttachmentResolver.isBlockedPublicDownloadHost("100.100.100.200"))
        XCTAssertFalse(MiloAttachmentResolver.isBlockedPublicDownloadHost("93.184.216.34"))

        // 3. Verify live browser.frame push envelope & WireBrowserTakeoverState wire parity
        let frameEnvJSON = """
        {
            "type": "browser.frame",
            "sessionId": "bot_mail",
            "seq": 108,
            "data": "dGVzdA==",
            "width": 390,
            "height": 760,
            "viewportWidth": 390,
            "viewportHeight": 760,
            "viewportMode": "MOBILE",
            "controlMode": "USER",
            "pageUrl": "https://xui.ptlogin2.qq.com/cgi-bin/xlogin",
            "pageTitle": "QQ 授权登录",
            "focusedInputKind": "password",
            "focusedInputLabel": "密码",
            "hasPasswordField": true,
            "canGoBack": true,
            "canGoForward": false,
            "isLoading": false,
            "timestampMs": 1733250000000
        }
        """
        let frameEnv = try JSONDecoder().decode(WireRpcEnvelope.self, from: Data(frameEnvJSON.utf8))
        XCTAssertEqual(frameEnv.type, "browser.frame")
        XCTAssertEqual(frameEnv.browserFrame?.sessionId, "bot_mail")
        XCTAssertEqual(frameEnv.browserFrame?.seq, 108)
        XCTAssertEqual(frameEnv.browserFrame?.controlMode, "USER")
        XCTAssertEqual(frameEnv.browserFrame?.focusedInputKind, "password")
        XCTAssertEqual(frameEnv.browserFrame?.hasPasswordField, true)

        // 4. Verify macOS browser takeover canvas serializes pointer/tap gestures FIFO via transient RPC
        let botViewPath = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views/Bot/BotWorkspaceView.swift")
        let botViewSrc = try String(contentsOf: botViewPath, encoding: .utf8)
        XCTAssertTrue(
            botViewSrc.contains("sendBrowserTakeoverInputTransient(") && botViewSrc.contains("action: \"touchCancel\""),
            "LiveBrowserTakeoverModalView must serialize canvas tap/drag FIFO via sendBrowserTakeoverInputTransient and cancel dangling drags on disappear"
        )
    }

    private func pickFreeTCPPort() -> Int {
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        defer { Darwin.close(fd) }
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        addr.sin_addr = in_addr(s_addr: inet_addr("127.0.0.1"))
        withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sptr in
                _ = Darwin.bind(fd, sptr, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        var bound = sockaddr_in()
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        withUnsafeMutablePointer(to: &bound) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sptr in
                _ = Darwin.getsockname(fd, sptr, &len)
            }
        }
        return Int(UInt16(bigEndian: bound.sin_port))
    }
}
