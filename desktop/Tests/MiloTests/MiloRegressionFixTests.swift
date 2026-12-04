import Foundation
@testable import MiloCore
import SwiftUI
import XCTest

final class MiloRegressionFixTests: XCTestCase {

    // MARK: - P0-M1: clearMobileLocalCache must NEVER delete ~/.milo/uploads

    @MainActor
    func testClearLocalCacheNeverIncludesMiloUploadsDirectory() {
        let dirs = AppStore.transientCacheDirectoryURLs()
        XCTAssertFalse(dirs.isEmpty, "Transient cache directories should be non-empty")
        for dir in dirs {
            XCTAssertFalse(
                dir.standardizedFileURL.path.hasSuffix("/.milo/uploads"),
                "Transient cache list must NEVER include ~/.milo/uploads: \(dir.path)"
            )
            XCTAssertFalse(
                dir.standardizedFileURL.path.contains("/.milo/uploads/"),
                "Transient cache list must NEVER target inside ~/.milo/uploads: \(dir.path)"
            )
        }
    }

    // MARK: - P0-M3: loadInitialState preserves valid empty sessions / bots state

    @MainActor
    func testLoadInitialStatePreservesValidEmptySessionsAndBotsWithoutCorruptionReset() throws {
        let tmpDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("milo_empty_state_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }

        let stateURL = tmpDir.appendingPathComponent("state_v1.json")
        var emptyState = AppStore(inMemory: true).state
        emptyState.sessions = []
        emptyState.bots = []
        emptyState.botConversations = []
        emptyState.projects = []
        emptyState.themeMode = .DARK
        emptyState.defaultBranchPrefix = "qa/"
        emptyState.customSessionSections = ["深度调研"]

        let encoded = try JSONEncoder().encode(emptyState)
        try encoded.write(to: stateURL, options: .atomic)

        let restored = AppStore(inMemory: false, storageURLOverride: stateURL, liveDaemonURL: nil)
        XCTAssertTrue(restored.state.sessions.isEmpty, "Valid empty sessions should NOT trigger seed reset")
        XCTAssertTrue(restored.state.bots.isEmpty, "Valid empty bots should NOT trigger seed reset")
        XCTAssertEqual(restored.state.themeMode, .DARK, "User theme must be preserved")
        XCTAssertEqual(restored.state.defaultBranchPrefix, "qa/", "User preferences must be preserved")
        XCTAssertEqual(restored.state.customSessionSections, ["深度调研"], "Custom sections must be preserved")
        XCTAssertGreaterThanOrEqual(restored.state.dockItems.count, 3, "Core dock items should be intact")

        let corruptBackup = tmpDir.appendingPathComponent("state_v1.corrupt.json")
        XCTAssertFalse(
            FileManager.default.fileExists(atPath: corruptBackup.path),
            "Valid empty state_v1.json must NOT be moved to state_v1.corrupt.json"
        )
    }

    // MARK: - P0-M6: parseRPCEnvelope propagates daemon errors & handles omitted payload ok

    func testParseRPCEnvelopePropagatesErrorAndSupportsOmittedPayloadOk() throws {
        struct SimpleResp: Decodable {
            let ok: Bool?
            let pid: Int?
            let url: String?
            let error: String?
        }

        // Case 1: env.ok == false must propagate env.error instead of collapsing to disconnected/nil
        let errJSON = Data(#"{"type":"rpc.res","id":"req_1","ok":false,"error":"branch already exists"}"#.utf8)
        let errOutcome = MiloDaemonClient.parseRPCEnvelope(errJSON, as: SimpleResp.self)
        switch errOutcome {
        case .rpcError(let msg, _):
            XCTAssertEqual(msg, "branch already exists")
        default:
            XCTFail("Expected .rpcError, got \(errOutcome)")
        }

        // Case 2: env.ok == true with result omitting "ok" (e.g. workspace.scripts.start returning {pid: ...})
        let startJSON = Data(#"{"type":"rpc.res","id":"req_2","ok":true,"result":{"pid":4210}}"#.utf8)
        let startOutcome = MiloDaemonClient.parseRPCEnvelope(startJSON, as: SimpleResp.self)
        switch startOutcome {
        case .success(let resp):
            XCTAssertEqual(resp.pid, 4210)
            XCTAssertNil(resp.ok)
        default:
            XCTFail("Expected .success, got \(startOutcome)")
        }

        // Case 3: env.ok == true with PR creation URL
        let prJSON = Data(#"{"type":"rpc.res","id":"req_3","ok":true,"result":{"url":"https://github.com/org/repo/pull/7"}}"#.utf8)
        let prOutcome = MiloDaemonClient.parseRPCEnvelope(prJSON, as: SimpleResp.self)
        switch prOutcome {
        case .success(let resp):
            XCTAssertEqual(resp.url, "https://github.com/org/repo/pull/7")
        default:
            XCTFail("Expected .success, got \(prOutcome)")
        }
    }

    // MARK: - P1 #15: applyRemoteSnapshot & applyRemoteDelta sync pinnableTiles

    @MainActor
    func testRemoteSnapshotAndDeltaSyncProjectPinnableTiles() throws {
        let store = AppStore(inMemory: true)

        let remoteProject = ProjectItem(
            id: "proj_remote_alpha",
            name: "Remote Alpha",
            branch: "main",
            subtitle: "Daemon synced repo",
            accentColor: "#4F46E5",
            isPinned: false,
            workspacePath: "/tmp/remote-alpha"
        )
        let hostJSON = Data(#"{"serverId":"srv_test","name":"Test Host","platform":"macOS","osKind":"MACOS","listenAddr":"127.0.0.1","port":8787,"endpoints":["http://127.0.0.1:8787"],"tailscaleEndpoints":[]}"#.utf8)
        let hostInfo = try JSONDecoder().decode(WireHostInfo.self, from: hostJSON)
        let settingsJSON = Data(#"{"defaultWorkspaceIsolation":"LOCAL","defaultProjectsRootPath":"~/Workspace","worktreeLocationMode":"PROJECT_ADJACENT","defaultBranchPrefix":"feat/","autoInitGitOnCreate":true,"autoPullBeforeWorktree":false}"#.utf8)
        let settings = try JSONDecoder().decode(WireExecutionSettings.self, from: settingsJSON)
        let snap = WireWorkspaceSnapshot(
            rev: 10,
            stateHash: "hash_10",
            hostInfo: hostInfo,
            projects: [WireProject(domain: remoteProject)],
            sessions: [],
            bots: [],
            botConversations: [],
            scheduledTasks: [],
            providerSubscriptions: [],
            modelCatalog: [],
            quota: store.state.quota,
            connectedHosts: [],
            settings: settings
        )
        store.applyRemoteSnapshot(snap)

        let alphaTile = store.state.pinnableTiles.first { $0.kind == .PROJECT && $0.targetId == "proj_remote_alpha" }
        XCTAssertNotNil(alphaTile, "Remote project should be added to pinnableTiles")
        XCTAssertEqual(alphaTile?.title, "Remote Alpha")
        let staleTiles = store.state.pinnableTiles.filter { $0.kind == .PROJECT && $0.targetId != "proj_remote_alpha" }
        XCTAssertTrue(staleTiles.isEmpty, "Removed seed projects should be pruned from pinnableTiles")

        var renamed = remoteProject
        renamed.name = "Remote Alpha v2"
        let updateDelta = WireDeltaPatch(
            rev: 11,
            kind: "projectUpsert",
            project: WireProject(domain: renamed)
        )
        store.applyRemoteDelta(updateDelta)
        let updatedTile = store.state.pinnableTiles.first { $0.kind == .PROJECT && $0.targetId == "proj_remote_alpha" }
        XCTAssertEqual(updatedTile?.title, "Remote Alpha v2", "Project rename delta must refresh tile title")

        let deleteDelta = WireDeltaPatch(
            rev: 12,
            kind: "projectDelete",
            deletedProjectId: "proj_remote_alpha"
        )
        store.applyRemoteDelta(deleteDelta)
        XCTAssertNil(
            store.state.pinnableTiles.first { $0.kind == .PROJECT && $0.targetId == "proj_remote_alpha" },
            "Deleted project must be pruned from pinnableTiles"
        )
    }

    // MARK: - P1 #17: Stacked sheets mutually exclude cleanly

    @MainActor
    func testStackedSheetsDismissCompetingModals() {
        let store = AppStore(inMemory: true)

        store.openSettings()
        XCTAssertTrue(store.state.settingsOpen)

        store.setSearchModalOpen(true)
        XCTAssertTrue(store.state.searchModalOpen)
        XCTAssertFalse(store.state.settingsOpen, "Opening search modal must close settings sheet")

        store.setPairHostModalOpen(true)
        XCTAssertTrue(store.state.pairHostModalOpen)
        XCTAssertFalse(store.state.searchModalOpen, "Opening pair host modal must close search modal")

        store.openCreateProjectSheet(moveSessionId: nil)
        XCTAssertTrue(store.showCreateProjectSheet)
        XCTAssertFalse(store.state.pairHostModalOpen, "Opening create project sheet must close pair host modal")

        store.openSettings()
        XCTAssertTrue(store.state.settingsOpen)
        XCTAssertFalse(store.showCreateProjectSheet, "Opening settings must close create project sheet")
    }

    // MARK: - P1 #24: Deterministic SHA-256 cache key & inline media detection

    func testDeterministicCacheKeyAndInlineMediaInspection() {
        let urlA = "https://cdn.example.com/assets/photo-1.png?token=abc"
        let urlB = "https://cdn.example.com/assets/photo-2.png?token=abc"
        let key1 = MiloAttachmentResolver.deterministicCacheKey(for: urlA)
        let key2 = MiloAttachmentResolver.deterministicCacheKey(for: urlA)
        let keyB = MiloAttachmentResolver.deterministicCacheKey(for: urlB)

        XCTAssertEqual(key1, key2, "Cache key must be deterministic across calls")
        XCTAssertNotEqual(key1, keyB, "Distinct URLs must produce distinct cache keys")
        XCTAssertEqual(key1.count, 32, "SHA-256 prefix hex digest should be 32 chars")
        XCTAssertTrue(key1.allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) })

        XCTAssertTrue(MiloMarkdownInspector.containsInlineMedia("Look at this:\n![chart](https://example.com/chart.png)"))
        XCTAssertFalse(MiloMarkdownInspector.containsInlineMedia("Just a plain paragraph with [a link](https://example.com)."))
    }

    // MARK: - P2 #29: Soft-wrapped paragraph joining & nested list preservation

    func testMarkdownSoftWrapParagraphJoiningAndNestedLists() {
        let md = """
        First line of paragraph
        second soft-wrapped line

        Second paragraph after blank line
        """
        let kinds = MiloMarkdownInspector.blockKinds(for: md)
        XCTAssertEqual(kinds, [.paragraph, .paragraph], "Soft-wrapped lines should join into a single paragraph block")

        let nestedList = """
        - Top item
          - Nested child A
            - Deep child B
        - Second top item
        """
        let listKinds = MiloMarkdownInspector.blockKinds(for: nestedList)
        XCTAssertEqual(listKinds, [.listItem, .listItem, .listItem, .listItem])
    }

    // MARK: - Live Visual Bugs: Distinct CLOSE_CIRCLE and BELL_OFF icons

    func testCloseCircleAndBellOffIconsHaveDistinctValidSVGPaths() {
        XCTAssertFalse(MiloIcon.CLOSE_CIRCLE.svgPathData.isEmpty)
        XCTAssertFalse(MiloIcon.BELL_OFF.svgPathData.isEmpty)
        XCTAssertNotEqual(
            MiloIcon.CLOSE_CIRCLE.svgPathData,
            MiloIcon.MINI_PROGRAM.svgPathData,
            "CLOSE_CIRCLE must be distinct from MINI_PROGRAM bullseye icon"
        )
    }

    // MARK: - P1 #16: Host device switching restores local host cleanly

    @MainActor
    func testSelectHostDeviceSwitchesToRemoteAndBackToLocal() {
        let store = AppStore(inMemory: true)
        guard let initialLocal = store.state.connectedDevices.first(where: { $0.isCurrent }) else {
            XCTFail("Expected an initial current local host device")
            return
        }
        let remote = store.addHostDevice(
            name: "Studio Remote Mac",
            endpoint: "http://192.168.1.99:8787",
            osKind: .MACOS,
            authToken: "tok_test",
            autoConnect: false
        )
        XCTAssertTrue(store.selectHostDevice(remote.id))
        XCTAssertEqual(store.currentHostId(), remote.id)

        XCTAssertTrue(store.selectHostDevice(initialLocal.id))
        XCTAssertEqual(store.currentHostId(), initialLocal.id)
    }

    // MARK: - Follow-System Dark Mode Regression Gate

    @MainActor
    func testFollowSystemThemeTracksLiveSystemDarkChangesAndPersists() throws {
        // Fresh production state defaults to following the system theme.
        XCTAssertEqual(SeedData.createProductionInitialState().themeMode, .SYSTEM)

        let store = AppStore(inMemory: true)
        store.setThemeMode(.DARK)
        XCTAssertTrue(store.effectiveIsDark)

        // System switches while manual override is active: effectiveIsDark stays pinned,
        // but systemIsDark still caches the latest OS appearance.
        store.syncSystemDarkMode(false)
        XCTAssertTrue(store.effectiveIsDark)
        store.syncSystemDarkMode(true)
        XCTAssertTrue(store.effectiveIsDark)

        // Switching to .SYSTEM immediately reflects cached system dark state (even after manual .LIGHT/.DARK)
        store.setThemeMode(.LIGHT)
        XCTAssertFalse(store.effectiveIsDark)
        store.setThemeMode(.SYSTEM)
        XCTAssertTrue(store.effectiveIsDark)

        // Live OS transitions update effectiveIsDark immediately
        store.syncSystemDarkMode(false)
        XCTAssertFalse(store.effectiveIsDark)
        store.syncSystemDarkMode(true)
        XCTAssertTrue(store.effectiveIsDark)

        // toggleDarkMode from SYSTEM(dark) switches to LIGHT rather than redundantly setting DARK
        store.toggleDarkMode()
        XCTAssertEqual(store.state.themeMode, .LIGHT)
        XCTAssertFalse(store.effectiveIsDark)

        // Render MiloRootView on a blank chat session inside a window previously pinned to .aqua
        // and verify SYSTEM->Dark renders dark surface, then SYSTEM->Light flips live to light surface.
        store.openOrReuseBlankStandaloneSession()
        store.setThemeMode(.SYSTEM)
        store.syncSystemDarkMode(true)
        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 960, height: 640),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        win.appearance = NSAppearance(named: .aqua)
        let host = NSHostingView(rootView: MiloRootView(store: store))
        win.contentView = host
        host.frame = NSRect(x: 0, y: 0, width: 960, height: 640)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.08))
        win.displayIfNeeded()
        host.layoutSubtreeIfNeeded()

        let darkRep = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
        host.cacheDisplay(in: host.bounds, to: darkRep)
        let darkChatSample = try XCTUnwrap(darkRep.colorAt(x: 780, y: 120)?.usingColorSpace(.sRGB))
        let darkRailSample = try XCTUnwrap(darkRep.colorAt(x: 20, y: 320)?.usingColorSpace(.sRGB))
        XCTAssertLessThan(darkChatSample.redComponent, 0.20, "SYSTEM + dark OS must render dark chat surface even if window was previously .aqua")
        XCTAssertLessThan(darkRailSample.redComponent, 0.25, "SYSTEM + dark OS must render dark rail")

        // Now OS flips back to light: MiloRootView must flip back to light surface live
        store.syncSystemDarkMode(false)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.08))
        win.displayIfNeeded()
        host.layoutSubtreeIfNeeded()

        let lightRep = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
        host.cacheDisplay(in: host.bounds, to: lightRep)
        let lightChatSample = try XCTUnwrap(lightRep.colorAt(x: 780, y: 120)?.usingColorSpace(.sRGB))
        let lightRailSample = try XCTUnwrap(lightRep.colorAt(x: 20, y: 320)?.usingColorSpace(.sRGB))
        XCTAssertGreaterThan(lightChatSample.redComponent, 0.90, "SYSTEM + light OS must flip chat surface back to light live")
        XCTAssertGreaterThan(lightRailSample.redComponent, 0.90, "SYSTEM + light OS must flip rail back to light live")

        // Persistence round-trip preserves ThemeMode.SYSTEM
        let tmpDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("milo_theme_system_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let stateURL = tmpDir.appendingPathComponent("state_v1.json")
        let encoded = try JSONEncoder().encode(store.state)
        try encoded.write(to: stateURL, options: .atomic)
        let decoded = try JSONDecoder().decode(AppState.self, from: Data(contentsOf: stateURL))
        XCTAssertEqual(decoded.themeMode, .SYSTEM)
    }

    // MARK: - Link Normalization, Autolink & Attachment Media/Upload Regressions

    func testSafeURLRouterNormalizesLinksAndBlocksUnsafeSchemes() {
        XCTAssertEqual(
            MiloSafeURLRouter.normalizeLinkURL("www.example.com/docs")?.absoluteString,
            "https://www.example.com/docs"
        )
        XCTAssertEqual(
            MiloSafeURLRouter.normalizeLinkURL("docs.swift.org/swift-book")?.absoluteString,
            "https://docs.swift.org/swift-book"
        )
        XCTAssertEqual(
            MiloSafeURLRouter.normalizeLinkURL("<https://en.wikipedia.org/wiki/Swift_(programming_language)>")?.absoluteString,
            "https://en.wikipedia.org/wiki/Swift_(programming_language)"
        )
        XCTAssertEqual(
            MiloSafeURLRouter.normalizeLinkURL("/v1/attachments/up_demo.png")?.scheme,
            "milo-attachment"
        )
        XCTAssertEqual(
            MiloSafeURLRouter.normalizeLinkURL("https://127.0.0.1:8787/v1/attachments/up_demo.png?v=1")?.scheme,
            "milo-attachment"
        )
        // Unsafe schemes & source filenames must never be turned into web links
        XCTAssertNil(MiloSafeURLRouter.normalizeLinkURL("javascript:alert(1)"))
        XCTAssertNil(MiloSafeURLRouter.normalizeLinkURL("data:text/html,<h1>x</h1>"))
        XCTAssertNil(MiloSafeURLRouter.normalizeLinkURL("AppStore.swift"))
        XCTAssertNil(MiloSafeURLRouter.normalizeLinkURL("MainActivity.kt"))
    }

    func testMarkdownAutolinkBareURLsBalancedParensAndCodePreservation() {
        let md = """
        See https://en.wikipedia.org/wiki/Swift_(programming_language) and www.example.com/path.
        Keep `https://code.example.com/ignored` untouched.
        Check [guide](https://docs.swift.org/guide) and <https://apple.com>.
        """
        let autolinked = MiloMarkdownInspector.autolinkedMarkdown(md)
        XCTAssertTrue(autolinked.contains("[https://en.wikipedia.org/wiki/Swift_(programming_language)](https://en.wikipedia.org/wiki/Swift_(programming_language))"))
        XCTAssertTrue(autolinked.contains("[www.example.com/path](https://www.example.com/path)"))
        XCTAssertTrue(autolinked.contains("`https://code.example.com/ignored`"))
        XCTAssertFalse(autolinked.contains("[https://code.example.com/ignored]("))

        let urls = MiloMarkdownInspector.extractedLinkURLs(from: md).map(\.absoluteString)
        XCTAssertTrue(urls.contains("https://en.wikipedia.org/wiki/Swift_(programming_language)"))
        XCTAssertTrue(urls.contains("https://www.example.com/path"))
        XCTAssertTrue(urls.contains("https://docs.swift.org/guide"))
        XCTAssertTrue(urls.contains("https://apple.com"))
        XCTAssertFalse(urls.contains("https://code.example.com/ignored"))
    }

    func testComposerAttachmentUploadStateWireCompatibilityAndProgressLabel() throws {
        var att = ComposerAttachment(
            id: "att_1",
            kind: .VIDEO,
            name: "demo.mp4",
            uriString: "/tmp/demo.mp4",
            remotePath: nil,
            mimeType: "video/mp4",
            sizeBytes: 2 * 1024 * 1024
        )
        att.uploadStatus = .uploading
        att.uploadProgress = 0.5
        att.uploadedBytes = 1024 * 1024
        att.uploadError = nil
        att.uploadId = "up_123"
        XCTAssertEqual(att.formattedUploadProgressLabel?.contains("50%"), true)
        XCTAssertEqual(att.inferredFileExtension, "MP4")

        // Local-only upload fields must not leak onto wire JSON, and decode resets cleanly
        let data = try JSONEncoder().encode(att)
        let jsonStr = try XCTUnwrap(String(data: data, encoding: .utf8))
        XCTAssertFalse(jsonStr.contains("uploadProgress"))
        XCTAssertFalse(jsonStr.contains("uploadStatus"))
        let decoded = try JSONDecoder().decode(ComposerAttachment.self, from: data)
        XCTAssertEqual(decoded.uploadStatus, .idle)
        XCTAssertEqual(decoded.name, "demo.mp4")
    }

    @MainActor
    func testApplyRemoteDeltaSessionAndBotAttachmentDeduplication() throws {
        let store = AppStore(inMemory: true)
        let sessionId = try XCTUnwrap(store.state.sessions.first?.id)
        let msgId = "msg_stream_target"
        let botConvId = "bconv_stream_target"
        let bubbleId = "bb_stream_target"
        store.state.sessions[0].messages.append(
            ChatMessage(id: msgId, isUser: false, text: "Generating chart...", timestamp: "刚刚")
        )
        store.state.botConversations.append(
            BotConversation(
                botId: "bot_1",
                unreadCount: 0,
                lastTime: "刚刚",
                messages: [
                    BotChatBubble(id: bubbleId, isFromUser: false, text: "Preparing video...", timestamp: "刚刚")
                ],
                id: botConvId,
                title: "Test Bot",
                kind: .DIRECT,
                memberBotIds: ["bot_1"],
                hostId: "host_1"
            )
        )

        let deltaJSON = """
        {
          "rev": 99,
          "kind": "sessionAttachment",
          "sessionId": "\(sessionId)",
          "messageId": "\(msgId)",
          "attachment": {
            "id": "att_stream_1",
            "kind": "IMAGE",
            "name": "chart.png",
            "remotePath": "/v1/attachments/up_chart.png",
            "mimeType": "image/png",
            "sizeBytes": 12345
          }
        }
        """
        let delta = try JSONDecoder().decode(WireDeltaPatch.self, from: Data(deltaJSON.utf8))
        store.applyRemoteDelta(delta)
        store.applyRemoteDelta(delta) // Duplicate must be ignored

        let updatedSession = try XCTUnwrap(store.state.sessions.first(where: { $0.id == sessionId }))
        let updatedMsg = try XCTUnwrap(updatedSession.messages.first(where: { $0.id == msgId }))
        XCTAssertEqual(updatedMsg.attachments.count, 1)
        XCTAssertEqual(updatedMsg.attachments.last?.remotePath, "/v1/attachments/up_chart.png")

        let botDeltaJSON = """
        {
          "rev": 100,
          "kind": "botBubbleAttachment",
          "botConvId": "\(botConvId)",
          "bubbleId": "\(bubbleId)",
          "attachment": {
            "id": "att_bot_1",
            "kind": "VIDEO",
            "name": "clip.mp4",
            "remotePath": "/v1/attachments/up_clip.mp4",
            "mimeType": "video/mp4",
            "sizeBytes": 54321
          }
        }
        """
        let botDelta = try JSONDecoder().decode(WireDeltaPatch.self, from: Data(botDeltaJSON.utf8))
        store.applyRemoteDelta(botDelta)
        store.applyRemoteDelta(botDelta)
        let updatedConv = try XCTUnwrap(store.state.botConversations.first(where: { $0.id == botConvId }))
        let updatedBubble = try XCTUnwrap(updatedConv.messages.first(where: { $0.id == bubbleId }))
        XCTAssertEqual(updatedBubble.attachments.count, 1)
        XCTAssertEqual(updatedBubble.attachments.last?.name, "clip.mp4")
    }

    // MARK: - Desktop Font Ghosting / Hover Engine Swap & Tile Exclusion Regressions

    @MainActor
    func testMarkdownLinkHeightStableAcrossHoverSelectionAndCompactBubbleWidth() {
        let palette = MiloPalette.forDark(false)
        let newsChunk = """
        ### 四、科学、航天与公共卫生

        - 11 月 29 日 | 国际空间站补给任务成功发射。SpaceX 猎鹰 9 号将诺斯罗普·格鲁曼的 Cygnus XL 货运飞船送入轨道。飞船搭载约 5 吨物资和科研设备，包括用于癌症药物递送、肌肉流失和太空作物生产的实验。NASA 公布的机械臂捕获时间为 12 月 1 日。[NASA](https://nasa.gov)
        - 11 月 30 日 | 全球日均气温连续 10 天高出工业化前水平 2°C。《时代》援引哥白尼气候监测数据报道，11 月 28 日的日均气温偏高约 2.3°C。这一纪录采用逐日数据，《巴黎协定》的温控目标以长期升温衡量。[《时代》](https://time.com)
        - 12 月 1 日 | 世界艾滋病日聚焦服务可及性。世界卫生组织呼吁各国维持投入并加强政策承诺，让更多人公平获得 HIV 预防、检测、治疗和照护服务。[世界卫生组织](https://who.int)
        """

        XCTAssertTrue(MiloMarkdownInspector.containsLinks(newsChunk))
        XCTAssertTrue(MiloMarkdownInspector.containsLinks("查看 https://example.com/news"))
        XCTAssertFalse(MiloMarkdownInspector.containsLinks("纯中文正文没有任何链接"))
        XCTAssertFalse(MiloMarkdownInspector.containsLinks("```swift\nlet url = \"https://example.com\"\n```"))

        let colW: CGFloat = 760
        let hcBeforeHover = NSHostingController(
            rootView: AnyView(
                MarkdownContentView(
                    text: newsChunk,
                    fontScale: .STANDARD,
                    accentHex: palette.accentHex,
                    isDark: false,
                    selectionEnabled: false
                )
                .frame(width: colW, alignment: .topLeading)
                .fixedSize(horizontal: false, vertical: true)
                .environment(\.miloPalette, palette)
            )
        )
        hcBeforeHover.sizingOptions = []
        let sizeBefore = hcBeforeHover.sizeThatFits(in: NSSize(width: colW, height: 10_000))

        let hcAfterHover = NSHostingController(
            rootView: AnyView(
                MarkdownContentView(
                    text: newsChunk,
                    fontScale: .STANDARD,
                    accentHex: palette.accentHex,
                    isDark: false,
                    selectionEnabled: true
                )
                .frame(width: colW, alignment: .topLeading)
                .fixedSize(horizontal: false, vertical: true)
                .environment(\.miloPalette, palette)
            )
        )
        hcAfterHover.sizingOptions = []
        let sizeAfter = hcAfterHover.sizeThatFits(in: NSSize(width: colW, height: 10_000))

        XCTAssertEqual(
            sizeBefore.height,
            sizeAfter.height,
            accuracy: 0.5,
            "Hover-arming text selection must never swap text engines or alter row height (before=\(sizeBefore.height), after=\(sizeAfter.height))"
        )

        // Short link-only user bubble must stay compact instead of stretching to max bubble width (620pt)
        let shortLinkHC = NSHostingController(
            rootView: AnyView(
                MarkdownContentView(
                    text: "https://youtu.be/demo123",
                    fontScale: .STANDARD,
                    accentHex: palette.accentHex,
                    isDark: false,
                    selectionEnabled: true
                )
                .fixedSize(horizontal: false, vertical: true)
                .environment(\.miloPalette, palette)
            )
        )
        shortLinkHC.sizingOptions = []
        let shortSize = shortLinkHC.sizeThatFits(in: NSSize(width: 620, height: 10_000))
        XCTAssertLessThan(shortSize.width, 320, "Short link-only user bubble should fit its content width, not stretch to 620pt")
    }

    @MainActor
    func testVirtualizedScrollNeverDoubleCompositesLiveRowsWithVisibleTiles() throws {
        let store = AppStore(inMemory: true)
        store.setThemeMode(.LIGHT)
        let session = store.createSession(projectId: nil, title: "GPT-6.2-Sol 新闻调研")

        let longNewsMarkdown = (1...5).map { section in
            """
            ### 第 \(section) 部分：全球科学、航天与财经动态

            - 11 月 29 日 | 国际空间站补给任务成功发射。SpaceX 猎鹰 9 号将诺斯罗普·格鲁曼的 Cygnus XL 货运飞船送入轨道。飞船搭载约 5 吨物资和科研设备。[NASA](https://nasa.gov/mission-\(section))
            - 11 月 30 日 | 全球日均气温连续 10 天高出工业化前水平 2°C。《时代》援引哥白尼气候监测数据报道，11 月 28 日的日均气温偏高约 2.3°C。[《时代》](https://time.com/climate-\(section))
            - 12 月 1 日 | 世界艾滋病日聚焦服务可及性。世界卫生组织呼吁各国维持投入并加强政策承诺。[世界卫生组织](https://who.int/hiv-\(section))
            """
        }.joined(separator: "\n\n")

        let patchDict: [String: Any] = [
            "rev": 500,
            "kind": "session",
            "session": [
                "id": session.id,
                "title": "GPT-6.2-Sol 新闻调研",
                "providerName": "OpenAI",
                "modelName": "GPT-6.2-Sol",
                "reasoningEffort": "LOW",
                "isRunning": false,
                "messages": [
                    ["id": "u_news_1", "isUser": true, "text": "https://youtu.be/demo123 总结最新新闻", "timestamp": "22:58"],
                    ["id": "a_news_1", "isUser": false, "text": longNewsMarkdown, "timestamp": "22:59", "providerName": "OpenAI", "modelName": "GPT-6.2-Sol"]
                ]
            ]
        ]
        let patchData = try JSONSerialization.data(withJSONObject: patchDict)
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: patchData))
        store.selectSession(session.id)

        let palette = MiloPalette.forDark(false)
        let host = NSHostingView(
            rootView: MiloRootView(store: store)
                .frame(width: 1200, height: 820)
                .environment(\.miloPalette, palette)
                .preferredColorScheme(.light)
        )
        host.frame = NSRect(x: 0, y: 0, width: 1200, height: 820)
        let win = NSWindow(
            contentRect: NSRect(x: -10_000, y: -10_000, width: 1200, height: 820),
            styleMask: [.titled],
            backing: .buffered,
            defer: false
        )
        win.isReleasedWhenClosed = false
        defer {
            win.contentView = nil
            win.orderOut(nil)
        }
        win.appearance = NSAppearance(named: .aqua)
        win.contentView = host
        host.layoutSubtreeIfNeeded()

        func findVirtualDoc(in view: NSView) -> MiloVirtualDocumentNSView? {
            if let doc = view as? MiloVirtualDocumentNSView { return doc }
            for sub in view.subviews {
                if let found = findVirtualDoc(in: sub) { return found }
            }
            return nil
        }

        let deadline = Date().addingTimeInterval(3.0)
        while Date() < deadline {
            RunLoop.main.run(until: Date().addingTimeInterval(0.02))
            if let doc = findVirtualDoc(in: host), doc.debugRowCount >= 2, doc.debugWarmedRowCount == doc.debugRowCount {
                break
            }
        }
        host.layoutSubtreeIfNeeded()

        let docView = try XCTUnwrap(findVirtualDoc(in: host))
        let scrollView = try XCTUnwrap(docView.enclosingScrollView)
        let clipView = scrollView.contentView

        XCTAssertGreaterThanOrEqual(docView.debugRowCount, 3, "Long assistant message should split into multiple virtual chunks")
        XCTAssertEqual(docView.debugWarmedRowCount, docView.debugRowCount, "All link-bearing chunks should warm cleanly via cacheDisplay tiles")
        XCTAssertGreaterThan(docView.debugMountedLiveRowCount, 0)
        XCTAssertGreaterThan(docView.debugResidentTileRowCount, 0)
        XCTAssertEqual(
            docView.debugVisibleOverlappingTileRowCount,
            0,
            "Resident IOSurface tile CALayers must be hidden whenever a live NSHostingView is mounted on top"
        )

        // Scroll to top and back to bottom: invariant must hold throughout scroll & settle
        clipView.scroll(to: NSPoint(x: 0, y: 0))
        scrollView.reflectScrolledClipView(clipView)
        host.layoutSubtreeIfNeeded()
        XCTAssertEqual(docView.debugVisibleOverlappingTileRowCount, 0)

        let maxY = max(0, docView.frame.height - clipView.bounds.height)
        clipView.scroll(to: NSPoint(x: 0, y: maxY))
        scrollView.reflectScrolledClipView(clipView)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.35))
        host.layoutSubtreeIfNeeded()
        XCTAssertEqual(docView.debugVisibleOverlappingTileRowCount, 0)
    }

    // MARK: - Notification Markdown Sanitization

    @MainActor
    func testNotificationMarkdownSanitizerAndRemoteNotifyToast() {
        let cases: [(String, String)] = [
            (
                "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：\n\n### 📋 各模块进展\n- **后端**：已完成",
                "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 各模块进展 后端：已完成"
            ),
            (
                "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ...",
                "收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ..."
            ),
            (
                "***紧急*** 与 **外层 *内层*** 与 *外层 **内层*** 与 **foo****bar**",
                "紧急 与 外层 内层 与 外层 内层 与 foobar"
            ),
            (
                "> ## **今日汇报** ##\n---\n- [x] **任务A**\n* *任务B*\n1. ~~旧步骤~~ 新步骤\n| 成员 | 状态 |\n| --- | :---: |\n| Alice | **完成** |",
                "今日汇报 任务A 任务B 1. 旧步骤 新步骤 成员 状态 Alice 完成"
            ),
            (
                "已修复 `foo_bar` 中的 `2 * 3` 问题：\n```go\nfmt.Println(\"ok\")\n```\n详见 `__init__`",
                "已修复 foo_bar 中的 2 * 3 问题： fmt.Println(\"ok\") 详见 __init__"
            ),
            (
                "查看 [Rust 文档](https://en.wikipedia.org/wiki/Rust_(programming_language) \"Wiki\")、![架构图](/v1/attachments/arch.png)、![](https://example.com/empty.png) 与 [步骤1](已完成)",
                "查看 Rust 文档、架构图、 与 [步骤1](已完成)"
            ),
            (
                "已完成检查，**核心改动包括重构认证模块和详见 [完整周报](https://docs.example.com/rep…",
                "已完成检查，核心改动包括重构认证模块和详见 完整周报…"
            ),
            (
                "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)",
                "结果 2 * 3 = 6，2**10 = 1024，检查 *.go、*.ts、**/*.tmp、src/**/dist、user_profile_id 与 #42 (C#)"
            ),
            (
                "**注意：**/etc/hosts 和 **/var/log/app.log**",
                "注意：/etc/hosts 和 /var/log/app.log"
            ),
            (
                "*注：请检查 *.go 文件*",
                "注：请检查 *.go 文件"
            ),
            ("  \n\t  \n---", ""),
        ]

        for (input, expected) in cases {
            let actual = NotificationTextSanitizer.stripMarkdownForNotification(input)
            XCTAssertEqual(actual, expected, "Failed for input: \(input)")
            XCTAssertEqual(
                NotificationTextSanitizer.stripMarkdownForNotification(actual),
                actual,
                "Sanitizer must be idempotent for: \(actual)"
            )
        }

        XCTAssertEqual(
            NotificationTextSanitizer.stripMarkdownForNotification("这是 __重要__ 与 _斜体_<br/>以及 foo\\_bar 和 \\*星号"),
            "这是 重要 与 斜体 以及 foo_bar 和 *星号"
        )

        let store = AppStore(inMemory: true)
        store.setNotifyOnTaskComplete(true)
        store.handleRemoteNotify(
            WireNotifyEvent(
                kind: "task_complete",
                title: "**幕僚长** 已回复",
                body: "收到，这是截至 **台北时间今天(12月3日) 16:50** 的全员进度汇总：   ### 📋 ...",
                targetId: "bconv_other"
            )
        )
        XCTAssertEqual(
            store.toasts.last?.message,
            "幕僚长 已回复：收到，这是截至 台北时间今天(12月3日) 16:50 的全员进度汇总： 📋 ..."
        )
    }

    func testPanelFeaturePreviewAndMainStageTransitionContracts() throws {
        let viewsDir = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views")

        let panelSrc = try String(
            contentsOf: viewsDir.appendingPathComponent("Panel/PanelAndStudiosView.swift"),
            encoding: .utf8
        )
        XCTAssertTrue(
            panelSrc.contains(".move(edge: .trailing).combined(with: .opacity)"),
            "PanelDashboardView must slide and fade feature studio previews instead of hard-cutting"
        )
        XCTAssertTrue(
            panelSrc.contains(".animation(.spring(response: 0.28, dampingFraction: 0.90), value: previewingFeatureTile?.id)"),
            "PanelDashboardView must spring-animate preview feature entry and dismissal"
        )
        XCTAssertTrue(
            panelSrc.contains(".animation(.easeOut(duration: 0.18), value: state.activePanelSection)"),
            "PanelDashboardView must smoothly animate panel section switches"
        )

        let rootSrc = try String(
            contentsOf: viewsDir.appendingPathComponent("MiloRootView.swift"),
            encoding: .utf8
        )
        XCTAssertTrue(
            rootSrc.contains("mainStageTransitionKey"),
            "MiloRootView must compute a route key for smooth main stage transitions"
        )
        XCTAssertTrue(
            rootSrc.contains(".animation(.easeOut(duration: 0.16), value: mainStageTransitionKey)"),
            "MiloRootView must animate top-level stage transitions without hard-cutting"
        )
    }
}
