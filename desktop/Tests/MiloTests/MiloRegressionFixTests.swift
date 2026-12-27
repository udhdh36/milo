import AppKit
import CryptoKit
import Foundation
@testable import MiloCore
import os
import QuartzCore
import SwiftUI
import XCTest

final class MiloRegressionFixTests: XCTestCase {
    @MainActor
    func testHapticsOnlyForNewBotReactionsAndOneCuePerBatch() {
        let old = BotChatBubble(id: "msg", isFromUser: true, text: "Hello", timestamp: "now")
        var current = old
        current.reactions = [BotBubbleReaction(emoji: "👍", actorId: "me", isFromUser: true)]
        XCTAssertFalse(MiloDesktopHaptics.hasNewBotReaction(previous: [old], current: [current]))
        current.reactions.append(BotBubbleReaction(emoji: "👍", actorId: "bot", isFromUser: false))
        XCTAssertTrue(MiloDesktopHaptics.hasNewBotReaction(previous: [old], current: [current]))
        XCTAssertFalse(MiloDesktopHaptics.hasNewBotReaction(previous: [], current: [current]))
        XCTAssertFalse(MiloDesktopHaptics.hasNewBotReaction(previous: [current], current: [current]))
        XCTAssertFalse(MiloDesktopHaptics.hasNewBotReaction(previous: [current], current: [old]))
        XCTAssertNil(MiloDesktopHaptics.preferredCue(in: []))
        XCTAssertEqual(MiloDesktopHaptics.preferredCue(in: [.reaction, .turnComplete, .reasoningToAnswer]), .reasoningToAnswer)
        XCTAssertEqual(MiloDesktopHaptics.preferredCue(in: [.reaction, .turnComplete]), .turnComplete)
    }

    func testReadPreviewDoesNotFoldWarningsOrInFlightReads() {
        let read = BotProcessStep(title: "Read", command: "", durationLabel: "", outputLog: "",
                                  status: "completed", toolKind: "read", target: "src/report.kt")
        XCTAssertTrue(MiloProcessTraceHelper.previewsReads([read, read], streaming: false))
        XCTAssertFalse(MiloProcessTraceHelper.previewsReads([read, read], streaming: true))
        var other = read
        other.status = "approval"
        XCTAssertFalse(MiloProcessTraceHelper.previewsReads([read, other], streaming: false))
        other.status = "completed"
        other.isWarning = true
        XCTAssertFalse(MiloProcessTraceHelper.previewsReads([read, other], streaming: false))
    }

    @MainActor
    func testReplacementTakesPriorityAndPreservesLaterChunks() throws {
        let store = AppStore(inMemory: true)
        let sid = try XCTUnwrap(store.state.sessions.first?.id)
        let cid = try XCTUnwrap(store.state.botConversations.first?.id)
        store.state.sessions[0].messages = [ChatMessage(id: "m", isUser: false, text: "old", timestamp: "")]
        store.state.botConversations[0].messages = [BotChatBubble(id: "b", isFromUser: false, text: "old", timestamp: "")]
        for kind in ["messageChunk", "thinkingChunk", "botBubbleChunk", "botThinkingChunk"] {
            let replacement = kind.contains("hinking") ? "" : "new"
            store.applyRemoteDeltas([
                WireDeltaPatch(kind: kind, sessionId: sid, messageId: "m", textAppend: "discard", textReplace: replacement, botConvId: cid, bubbleId: "b"),
                WireDeltaPatch(kind: kind, sessionId: sid, messageId: "m", textAppend: " +", botConvId: cid, bubbleId: "b")
            ])
        }
        XCTAssertEqual(store.state.sessions[0].messages.first?.text, "new +")
        XCTAssertEqual(store.state.sessions[0].messages.first?.thinkingText, " +")
        XCTAssertEqual(store.state.botConversations[0].messages.first?.text, "new +")
        XCTAssertEqual(store.state.botConversations[0].messages.first?.thinkingText, " +")
    }

    @MainActor
    func testMainThreadBotChunksNotDroppedWhileViewingSideChat() throws {
        let store = AppStore(inMemory: true)
        let cid = try XCTUnwrap(store.state.botConversations.first?.id)
        store.state.botConversations[0].kind = .DIRECT
        store.state.botConversations[0].messages = [BotChatBubble(id: "main_b", isFromUser: false, text: "hi", timestamp: "")]
        store.state.botConversations[0].sideChats = [
            BotSideChat(id: "sc_active", title: "Side", messages: [BotChatBubble(id: "side_b", isFromUser: false, text: "side", timestamp: "")])
        ]
        store.state.botConversations[0].activeSideChatId = "sc_active"

        store.applyRemoteDeltas([
            WireDeltaPatch(kind: "botBubbleChunk", textAppend: " there", botConvId: cid, bubbleId: "main_b"),
            WireDeltaPatch(kind: "botThinkingChunk", textAppend: "plan", botConvId: cid, bubbleId: "main_b")
        ])

        XCTAssertEqual(store.state.botConversations[0].messages.first?.text, "hi there")
        XCTAssertEqual(store.state.botConversations[0].messages.first?.thinkingText, "plan")
        XCTAssertEqual(store.state.botConversations[0].sideChats[0].messages.first?.text, "side")
    }

    func testWorkspaceEmptyActionsAndAppearancePreview() throws {
        let views = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore/Views")
        func source(_ path: String) throws -> String {
            try String(contentsOf: views.appendingPathComponent(path), encoding: .utf8)
        }
        let chat = try source("Chat/ChatWorkspaceView.swift")
        XCTAssertTrue(chat.contains("[project.name, project.branch].filter"))
        XCTAssertTrue(chat.contains(".help(project.workspacePath)"))
        XCTAssertTrue(chat.contains(".accessibilityHint(Text(project.workspacePath))"))
        let lists = try source("Chat/ProjectsAndTasksViews.swift")
        XCTAssertTrue(lists.contains("if !store.state.projects.isEmpty {\n                    Button(action: onCreateProject)"))
        XCTAssertTrue(lists.contains("if !store.state.scheduledTasks.isEmpty {\n                    Button(action: onOpenCreate)"))
        XCTAssertTrue(lists.contains("MiloPillButton(title: L(\"清空筛选\""))
        let settings = try source("Modals/SettingsModalView.swift")
        XCTAssertFalse(settings.contains("明亮浅色界面"))
        XCTAssertTrue(settings.contains("查看摘要"))
        XCTAssertFalse(settings.contains("引用链接.swift"))
    }

    @MainActor
    func testStoppingBotRejectsPendingApproval() throws {
        let store = AppStore(inMemory: true)
        let id = try XCTUnwrap(store.state.botConversations.first?.id)
        let card = BotApprovalCard(id: "pending", title: "Edit", hostName: "Mac",
                                   commandPreview: "Edit", riskLabel: "Low", decision: .PENDING)
        store.state.botConversations[0].messages = [
            BotChatBubble(id: "approval", isFromUser: false, text: "", timestamp: "", approvalCard: card)
        ]
        store.state.botConversations[0].runState = .APPROVAL_PAUSED
        XCTAssertTrue(store.stopBotConversationRun(id))
        let stopped = try XCTUnwrap(store.state.botConversations.first(where: { $0.id == id }))
        XCTAssertEqual(stopped.runState, .IDLE)
        XCTAssertEqual(stopped.messages.first?.approvalCard?.decision, .REJECTED)
    }

    func testChunkUploadRejectsPrematureEOFAndGrowth() {
        XCTAssertTrue(MiloDaemonClient.validUploadRead(count: 1, offset: 2, total: 4))
        XCTAssertTrue(MiloDaemonClient.validUploadRead(count: 2, offset: 2, total: 4))
        XCTAssertFalse(MiloDaemonClient.validUploadRead(count: 0, offset: 2, total: 4))
        XCTAssertFalse(MiloDaemonClient.validUploadRead(count: 3, offset: 2, total: 4))
    }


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

    @MainActor
    func testSummaryRegenerationAndRemoteParentDeletion() throws {
        let store = AppStore(inMemory: true)
        var child = store.createSession(projectId: nil, title: "Summary")
        child.messages = [ChatMessage(id: "summary", isUser: false, text: "summary", timestamp: "now")]
        child.parentSessionId = "parent"
        store.applyRemoteDelta(WireDeltaPatch(rev: 1, kind: "sessionUpsert", session: WireChatSession(domain: child)))
        XCTAssertFalse(store.regenerateAssistantMessage(child.id, assistantMessageId: "summary"))
        XCTAssertEqual(store.state.sessions.first { $0.id == child.id }?.messages.first?.text, "summary")
        child.isLocked = true
        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "sessionUpsert", session: WireChatSession(domain: child)))
        store.applyRemoteDelta(WireDeltaPatch(rev: 3, kind: "sessionDelete", deletedSessionId: "parent"))
        let kept = try XCTUnwrap(store.state.sessions.first { $0.id == child.id })
        XCTAssertNil(kept.parentSessionId)
        XCTAssertTrue(kept.isLocked)
        XCTAssertEqual(kept.messages.first?.text, "summary")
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

    // MARK: - Follow-System Dark Mode Regression Gate (System Highest Priority)

    @MainActor
    func testFollowSystemThemeTracksLiveSystemDarkChangesAndPersists() throws {
        // Fresh production state defaults to following the system theme.
        XCTAssertEqual(SeedData.createProductionInitialState().themeMode, .SYSTEM)

        let store = AppStore(inMemory: true)
        store.syncSystemDarkMode(false)
        store.setThemeMode(.DARK)
        XCTAssertTrue(store.effectiveIsDark)
        XCTAssertEqual(store.state.themeOverrideSystemIsDark, false)

        // Redundant sync with unchanged OS appearance keeps the temporary manual override intact.
        store.syncSystemDarkMode(false)
        XCTAssertEqual(store.state.themeMode, .DARK)
        XCTAssertTrue(store.effectiveIsDark)

        // OS switches Light -> Dark: system has highest priority and automatically reclaims .SYSTEM.
        store.syncSystemDarkMode(true)
        XCTAssertEqual(store.state.themeMode, .SYSTEM)
        XCTAssertNil(store.state.themeOverrideSystemIsDark)
        XCTAssertTrue(store.effectiveIsDark)

        // Subsequent OS transition Dark -> Light immediately updates effectiveIsDark.
        store.syncSystemDarkMode(false)
        XCTAssertEqual(store.state.themeMode, .SYSTEM)
        XCTAssertFalse(store.effectiveIsDark)

        // Manual LIGHT override while OS is Dark: stays LIGHT while OS stays Dark,
        // then immediately reclaims .SYSTEM as soon as OS switches Dark -> Light.
        store.syncSystemDarkMode(true)
        store.setThemeMode(.LIGHT)
        XCTAssertFalse(store.effectiveIsDark)
        XCTAssertEqual(store.state.themeOverrideSystemIsDark, true)
        store.syncSystemDarkMode(true)
        XCTAssertEqual(store.state.themeMode, .LIGHT)
        XCTAssertFalse(store.effectiveIsDark)
        store.syncSystemDarkMode(false)
        XCTAssertEqual(store.state.themeMode, .SYSTEM)
        XCTAssertNil(store.state.themeOverrideSystemIsDark)
        XCTAssertFalse(store.effectiveIsDark)
        store.syncSystemDarkMode(true)
        XCTAssertTrue(store.effectiveIsDark)

        // toggleDarkMode from SYSTEM(dark) temporarily overrides to LIGHT;
        // toggling back to Dark (matching OS) automatically restores .SYSTEM instead of locking .DARK.
        store.toggleDarkMode()
        XCTAssertEqual(store.state.themeMode, .LIGHT)
        XCTAssertFalse(store.effectiveIsDark)
        store.toggleDarkMode()
        XCTAssertEqual(store.state.themeMode, .SYSTEM)
        XCTAssertNil(store.state.themeOverrideSystemIsDark)
        XCTAssertTrue(store.effectiveIsDark)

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

        // Persistence round-trip preserves ThemeMode.SYSTEM and reconciles offline OS changes on cold start
        let tmpDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("milo_theme_system_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tmpDir) }
        let stateURL = tmpDir.appendingPathComponent("state_v1.json")
        let encoded = try JSONEncoder().encode(store.state)
        try encoded.write(to: stateURL, options: .atomic)
        let decoded = try JSONDecoder().decode(AppState.self, from: Data(contentsOf: stateURL))
        XCTAssertEqual(decoded.themeMode, .SYSTEM)

        // Cold-start reconciliation: if OS switched while app was closed (baseline != liveOS), reclaim .SYSTEM
        let liveDark = MiloSystemAppearanceMonitor.detectSystemDarkMode()
        var staleManual = store.state
        staleManual.themeMode = liveDark ? .LIGHT : .DARK
        staleManual.themeOverrideSystemIsDark = !liveDark
        let staleURL = tmpDir.appendingPathComponent("state_stale_override.json")
        try JSONEncoder().encode(staleManual).write(to: staleURL, options: .atomic)
        let reclaimedStore = AppStore(inMemory: false, storageURLOverride: staleURL, liveDaemonURL: nil)
        XCTAssertEqual(reclaimedStore.state.themeMode, .SYSTEM, "OS change while app was closed must reclaim manual override to .SYSTEM")
        XCTAssertNil(reclaimedStore.state.themeOverrideSystemIsDark)
        XCTAssertEqual(reclaimedStore.effectiveIsDark, liveDark)

        // Cold-start with matching baseline preserves temporary manual override until next OS change
        var currentManual = store.state
        currentManual.themeMode = liveDark ? .LIGHT : .DARK
        currentManual.themeOverrideSystemIsDark = liveDark
        let currentURL = tmpDir.appendingPathComponent("state_current_override.json")
        try JSONEncoder().encode(currentManual).write(to: currentURL, options: .atomic)
        let preservedStore = AppStore(inMemory: false, storageURLOverride: currentURL, liveDaemonURL: nil)
        XCTAssertEqual(preservedStore.state.themeMode, currentManual.themeMode)
        XCTAssertEqual(preservedStore.effectiveIsDark, !liveDark)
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

    @MainActor
    func testEnteringSessionAndBotConversationsAlwaysLandsAtBottom() throws {
        let store = AppStore(inMemory: true)
        store.setThemeMode(.LIGHT)

        func makeLongSessionMessages(prefix: String, count: Int) -> [[String: Any]] {
            (0..<count).map { i in
                let isUser = (i % 2 == 0)
                let body = isUser
                    ? "第 \(i + 1) 条提问（\(prefix)）：请详细分析全栈渲染链路与滚动状态机。"
                    : (1...4).map { sec in
                        "### \(prefix) 回复 #\(i + 1)-\(sec)\n- 检查端侧布局时序与视口裁剪边界。\n- 确认切换会话、群话题、旁聊及快照回填都稳定停留在最底部。"
                    }.joined(separator: "\n\n")
                return [
                    "id": "\(prefix)_m_\(i)",
                    "isUser": isUser,
                    "text": body,
                    "timestamp": "14:\(String(format: "%02d", i % 60))",
                    "providerName": "OpenAI",
                    "modelName": "GPT-5.4"
                ]
            }
        }

        let sessA = store.createSession(projectId: nil, title: "长会话 A")
        let sessB = store.createSession(projectId: nil, title: "长会话 B")
        let sessCold = store.createSession(projectId: nil, title: "冷启动空会话")

        func applySessionMessages(_ session: ChatSession, prefix: String, count: Int, rev: Int) throws {
            let patch: [String: Any] = [
                "rev": rev,
                "kind": "session",
                "session": [
                    "id": session.id,
                    "title": session.title,
                    "providerName": "OpenAI",
                    "modelName": "GPT-5.4",
                    "reasoningEffort": "LOW",
                    "isRunning": false,
                    "messages": makeLongSessionMessages(prefix: prefix, count: count)
                ]
            ]
            let data = try JSONSerialization.data(withJSONObject: patch)
            store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: data))
        }

        try applySessionMessages(sessA, prefix: "sA", count: 16, rev: 700)
        try applySessionMessages(sessB, prefix: "sB", count: 10, rev: 701)

        // Populate a Bot DM conversation with long history + a side chat
        let botConv = try XCTUnwrap(store.state.botConversations.first)
        let dmBubbles: [[String: Any]] = (0..<14).map { i in
            let isUser = (i % 2 == 0)
            let body = isUser
                ? "Bot 第 \(i + 1) 条消息：汇总今天所有端侧测试进展。"
                : "### Bot 汇报 #\(i + 1)\n- Android / macOS / Linux 三端滚动位置已逐项核查。\n- 切换任意会话与助手对话均需默认停留在最新消息最底部。\n- 保留用户手动向上翻阅时的阅读位置。"
            return [
                "id": "bot_m_\(i)",
                "isFromUser": isUser,
                "text": body,
                "timestamp": "15:\(String(format: "%02d", i % 60))",
                "deliveryStatus": "DONE",
                "createdAtMs": 1_764_000_000_000 + i * 60_000
            ]
        }
        let sideBubbles: [[String: Any]] = (0..<12).map { i in
            [
                "id": "side_m_\(i)",
                "isFromUser": (i % 2 == 0),
                "text": "旁聊记录 #\(i + 1)：\n" + String(repeating: "详细上下文内容段落与代码检查结论。\n", count: 4),
                "timestamp": "16:\(String(format: "%02d", i % 60))",
                "deliveryStatus": "DONE",
                "createdAtMs": 1_764_100_000_000 + i * 60_000
            ]
        }
        let botPatch: [String: Any] = [
            "rev": 702,
            "kind": "botConv",
            "botConv": [
                "id": botConv.id,
                "botId": botConv.botId,
                "kind": botConv.kind.rawValue,
                "title": botConv.title,
                "messages": dmBubbles,
                "sideChats": [
                    [
                        "id": "side_scroll_test",
                        "title": "滚动专项旁聊",
                        "messages": sideBubbles
                    ]
                ]
            ]
        ]
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: botPatch)))

        store.selectSession(sessA.id)

        let palette = MiloPalette.forDark(false)
        let host = NSHostingView(
            rootView: MiloRootView(store: store)
                .frame(width: 1180, height: 760)
                .environment(\.miloPalette, palette)
                .preferredColorScheme(.light)
        )
        host.frame = NSRect(x: 0, y: 0, width: 1180, height: 760)
        let win = NSWindow(
            contentRect: NSRect(x: -10_000, y: -10_000, width: 1180, height: 760),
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

        func findVirtualDoc(in view: NSView) -> MiloVirtualDocumentNSView? {
            if let doc = view as? MiloVirtualDocumentNSView { return doc }
            for sub in view.subviews {
                if let found = findVirtualDoc(in: sub) { return found }
            }
            return nil
        }

        func pumpLayout(seconds: TimeInterval = 0.35) {
            host.layoutSubtreeIfNeeded()
            CATransaction.flush()
            let end = Date().addingTimeInterval(seconds)
            while Date() < end {
                RunLoop.main.run(until: Date().addingTimeInterval(0.015))
                host.layoutSubtreeIfNeeded()
                CATransaction.flush()
            }
        }

        func assertAtBottom(_ label: String, file: StaticString = #filePath, line: UInt = #line) throws {
            let doc = try XCTUnwrap(findVirtualDoc(in: host), "\(label): missing MiloVirtualDocumentNSView", file: file, line: line)
            let scrollView = try XCTUnwrap(doc.enclosingScrollView, "\(label): missing enclosingScrollView", file: file, line: line)
            let clip = scrollView.contentView
            XCTAssertGreaterThan(
                doc.frame.height,
                clip.bounds.height + 150,
                "\(label): test fixture must actually overflow viewport (docH=\(doc.frame.height), clipH=\(clip.bounds.height))",
                file: file,
                line: line
            )
            let distanceFromBottom = doc.frame.height - clip.bounds.maxY
            XCTAssertLessThanOrEqual(
                distanceFromBottom,
                4.0,
                "\(label): expected viewport at bottom, but distanceFromBottom=\(distanceFromBottom) (originY=\(clip.bounds.origin.y), clipH=\(clip.bounds.height), docH=\(doc.frame.height))",
                file: file,
                line: line
            )
        }

        // 1) Initial mount into long Chat session A must land at the bottom
        pumpLayout()
        try assertAtBottom("Initial Chat Session A")

        // 2) Scroll up to top of Session A, then switch to shorter long Session B -> must land at bottom of B
        do {
            let doc = try XCTUnwrap(findVirtualDoc(in: host))
            let sv = try XCTUnwrap(doc.enclosingScrollView)
            sv.contentView.scroll(to: NSPoint(x: 0, y: 0))
            sv.reflectScrolledClipView(sv.contentView)
            pumpLayout(seconds: 0.08)
            XCTAssertLessThan(sv.contentView.bounds.origin.y, 10.0)
        }
        store.selectSession(sessB.id)
        pumpLayout()
        try assertAtBottom("Switch Session A (top) -> Session B")

        // 3) Re-selecting the same Session B after scrolling up must return to bottom
        do {
            let doc = try XCTUnwrap(findVirtualDoc(in: host))
            let sv = try XCTUnwrap(doc.enclosingScrollView)
            sv.contentView.scroll(to: NSPoint(x: 0, y: 0))
            sv.reflectScrolledClipView(sv.contentView)
            pumpLayout(seconds: 0.08)
        }
        store.selectSession(sessB.id)
        pumpLayout(seconds: 0.35)
        try assertAtBottom("Re-select same Session B")

        // 4) Cold-start / empty-to-populated 0 -> N snapshot arrival on same session must land at bottom
        store.selectSession(sessCold.id)
        pumpLayout(seconds: 0.12)
        try applySessionMessages(sessCold, prefix: "sCold", count: 12, rev: 703)
        pumpLayout()
        try assertAtBottom("Empty 0 -> N snapshot load on Session Cold")

        // 5) Opening Bot DM conversation from Chat must land at bottom
        store.openBotConversation(botConv.id)
        pumpLayout()
        try assertAtBottom("Open Bot DM conversation")

        // 6) Scroll up in Bot DM, then switch to Bot side-chat -> must land at bottom of side-chat
        do {
            let doc = try XCTUnwrap(findVirtualDoc(in: host))
            let sv = try XCTUnwrap(doc.enclosingScrollView)
            sv.contentView.scroll(to: NSPoint(x: 0, y: 0))
            sv.reflectScrolledClipView(sv.contentView)
            pumpLayout(seconds: 0.08)
        }
        store.openBotConversation(botConv.id, targetSideChatId: "side_scroll_test", forceScope: true)
        pumpLayout(seconds: 0.45)
        try assertAtBottom("Switch Bot DM -> Side-Chat")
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

        // Huge 240 KB pathological unclosed-delimiter input must stay bounded and fast
        let hugePathological = String(
            repeating: "**标题** *unclosed `tick [bracket (paren _under ",
            count: 5_000
        )
        let boundedOut = NotificationTextSanitizer.stripMarkdownForNotification(hugePathological)
        XCTAssertTrue(boundedOut.hasPrefix("标题"))
        XCTAssertLessThanOrEqual(boundedOut.unicodeScalars.count, 16_384)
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
            panelSrc.contains(".animation(MiloMotion.panelSpring, value: previewingFeatureTile?.id)"),
            "PanelDashboardView must spring-animate preview feature entry and dismissal with MiloMotion.panelSpring"
        )
        XCTAssertTrue(
            panelSrc.contains(".animation(MiloMotion.standard, value: state.activePanelSection)"),
            "PanelDashboardView must smoothly animate panel section switches with MiloMotion.standard"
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
            rootSrc.contains(".animation(MiloMotion.quick, value: mainStageTransitionKey)"),
            "MiloRootView must animate top-level stage transitions with MiloMotion.quick without hard-cutting"
        )
    }

    func testSyncDeltaBatchWithOmittedOrEmptyDeltasMarksConnected() throws {
        final class EventCollector: @unchecked Sendable {
            private let lock = NSLock()
            private var values: [Bool] = []
            func append(_ v: Bool) {
                lock.lock()
                values.append(v)
                lock.unlock()
            }
            func snapshot() -> [Bool] {
                lock.lock()
                defer { lock.unlock() }
                return values
            }
        }
        for rawJSON in [
            #"{"id":"h1","type":"sync.delta_batch","ok":true}"#,
            #"{"id":"h2","type":"sync.delta_batch","ok":true,"deltas":[]}"#,
        ] {
            let client = MiloDaemonClient()
            let collector = EventCollector()
            client.configure(
                onSnapshot: { _ in },
                onDelta: { _ in },
                onNotify: { _ in },
                onConnectionChanged: { connected, _ in
                    collector.append(connected)
                },
                seedProvider: { nil }
            )
            XCTAssertFalse(client.isConnected)
            client.handleDecodedEnvelope(rawData: Data(rawJSON.utf8))
            XCTAssertTrue(client.isConnected, "sync.delta_batch (\(rawJSON)) must transition client to connected")
            XCTAssertEqual(collector.snapshot(), [true], "onConnectionChanged(true) must fire once for \(rawJSON)")
        }
    }

    func testAllMacOSAnimationsRunAtNative120HzWithoutSub120HzThrottle() throws {
        let coreDir = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore")

        let animatedViewFiles = [
            "Views/Components/BotAvatarView.swift",
            "Views/Bot/BotWorkspaceView.swift",
            "Views/Components/SharedControls.swift",
            "Views/Panel/PanelAndStudiosView.swift",
        ]
        for rel in animatedViewFiles {
            let src = try String(contentsOf: coreDir.appendingPathComponent(rel), encoding: .utf8)
            XCTAssertFalse(src.contains("minimumInterval: 1.0 / 20.0"), "\(rel) must not throttle animation to 20Hz")
            XCTAssertFalse(src.contains("minimumInterval: 1.0 / 24.0"), "\(rel) must not throttle animation to 24Hz")
            XCTAssertFalse(src.contains("minimumInterval: 1.0 / 30.0"), "\(rel) must not throttle animation to 30Hz")
            XCTAssertFalse(src.contains("minimumInterval: 1.0 / 60.0"), "\(rel) must not throttle animation to 60Hz")
            XCTAssertFalse(src.contains("by: 1.0 / 30.0"), "\(rel) must not throttle periodic timeline to 30Hz")
            XCTAssertFalse(src.contains("by: 1.0 / 60.0"), "\(rel) must not throttle periodic timeline to 60Hz")
            XCTAssertFalse(src.contains("by: active ? 0.14"), "\(rel) must not throttle voice waveform to 7Hz")
        }

        let panelSrc = try String(contentsOf: coreDir.appendingPathComponent("Views/Panel/PanelAndStudiosView.swift"), encoding: .utf8)
        XCTAssertTrue(panelSrc.contains(".miloShadow(.card, isDark: palette.isDark)\n                    .overlay("), "Panel cards must attach shadow to the opaque RoundedRectangle shape")
        XCTAssertGreaterThanOrEqual(
            panelSrc.components(separatedBy: ".miloSmoothScroll()").count - 1,
            4,
            "All vertical Panel & Studio ScrollViews must attach .miloSmoothScroll()"
        )

        let motionSrc = try String(contentsOf: coreDir.appendingPathComponent("Views/Components/BotAvatarMotion.swift"), encoding: .utf8)
        XCTAssertTrue(motionSrc.contains("1.0 / 120.0"), "BotAvatarMotionController must use 120Hz initial dt fallback")
        XCTAssertFalse(motionSrc.contains("dt = 1.0 / 60.0"), "BotAvatarMotionController must not use 60Hz initial dt fallback")

        let clientSrc = try String(contentsOf: coreDir.appendingPathComponent("Runtime/MiloDaemonClient.swift"), encoding: .utf8)
        XCTAssertTrue(
            clientSrc.contains("deadline: .now() + .milliseconds(12), leeway: .milliseconds(1)")
                || clientSrc.contains("deadline: .now() + .milliseconds(24), leeway: .milliseconds(4)"),
            "MiloDaemonClient chunk flush timer must pace at <=24ms coalescing cadence"
        )
    }

    @MainActor
    func testSenderAttributedNotificationsScopeSuppressionAndClickRouting() throws {
        // 1. WireNotifyEvent decodes both enriched payloads and legacy 4-field payloads.
        let fullJSON = #"""
        {
          "kind": "task_complete",
          "title": "研发作战室 · 小狐狸",
          "body": "小狐狸: 已完成基准测试",
          "targetId": "bconv_grp",
          "targetType": "bot",
          "senderId": "bot_fox",
          "senderName": "小狐狸",
          "senderAvatarStyle": "KITSUNE_FOX",
          "senderAvatarColor": "#EA580C",
          "conversationName": "研发作战室",
          "topicId": "topic_perf",
          "bubbleId": "bb_perf_1",
          "isGroup": true
        }
        """#
        let decodedFull = try JSONDecoder().decode(WireNotifyEvent.self, from: Data(fullJSON.utf8))
        XCTAssertEqual(decodedFull.targetType, "bot")
        XCTAssertEqual(decodedFull.senderId, "bot_fox")
        XCTAssertEqual(decodedFull.senderName, "小狐狸")
        XCTAssertEqual(decodedFull.senderAvatarStyle, "KITSUNE_FOX")
        XCTAssertEqual(decodedFull.conversationName, "研发作战室")
        XCTAssertEqual(decodedFull.topicId, "topic_perf")
        XCTAssertEqual(decodedFull.bubbleId, "bb_perf_1")
        XCTAssertEqual(decodedFull.isGroup, true)

        let legacyJSON = #"{"kind":"task_complete","title":"幕僚长 已回复","body":"你好","targetId":"bconv_1"}"#
        let decodedLegacy = try JSONDecoder().decode(WireNotifyEvent.self, from: Data(legacyJSON.utf8))
        XCTAssertEqual(decodedLegacy.targetId, "bconv_1")
        XCTAssertNil(decodedLegacy.targetType)
        XCTAssertNil(decodedLegacy.isGroup)

        // 2. Store foreground attribution, scope-aware suppression, background handling, and click routing.
        let store = AppStore(inMemory: true)
        store.setNotifyOnTaskComplete(true)
        store.setNotifyOnApprovalRequired(true)

        let fox = BotContact(
            id: "bot_fox",
            name: "小狐狸",
            roleTag: "运维",
            category: "运维",
            model: "Gemini 4 Neon",
            avatarColor: "#EA580C",
            avatarGlyph: "狐",
            isStarred: false,
            statusText: "空闲",
            handle: "@fox",
            hostId: "srv_mac_test",
            providerName: "Antigravity",
            fallbackModel: "Gemini 3 Pro",
            effort: .HIGH,
            permission: .APPROVAL,
            roleKind: .SPECIALIST,
            workspacePath: "/tmp",
            runState: .IDLE,
            skills: [],
            memories: [],
            avatarStyle: .KITSUNE_FOX,
            soulPrompt: "",
            memoryMarkdown: ""
        )
        let dmFox = BotConversation(
            botId: fox.id,
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [],
            id: "bconv_fox",
            title: fox.name,
            kind: .DIRECT,
            memberBotIds: [fox.id],
            hostId: fox.hostId,
            sideChats: [BotSideChat(id: "side_gpu", title: "GPU 抢卡", messages: [])],
            activeSideChatId: "side_gpu"
        )
        let grp = BotConversation(
            botId: "",
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [],
            id: "bconv_grp",
            title: "研发作战室",
            kind: .GROUP,
            memberBotIds: [fox.id],
            hostId: fox.hostId,
            topics: [
                BotGroupTopic(id: "topic_daily", title: "日常", messages: []),
                BotGroupTopic(id: "topic_perf", title: "性能", messages: []),
            ],
            activeTopicId: "topic_daily"
        )
        func makeSession(id: String, title: String) -> ChatSession {
            ChatSession(
                id: id,
                title: title,
                projectId: nil,
                groupLabel: "今天",
                modelName: "Gemini 4 Neon",
                updatedAt: "刚刚",
                messages: [],
                providerName: "Antigravity",
                reasoningEffort: .HIGH,
                permission: .APPROVAL,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                draftText: ""
            )
        }
        let sessA = makeSession(id: "sess_alpha", title: "Alpha 会话")
        let sessB = makeSession(id: "sess_beta", title: "Beta 会话")
        store.state.bots.append(fox)
        store.state.botConversations.append(contentsOf: [dmFox, grp])
        store.state.sessions.append(contentsOf: [sessA, sessB])

        // Reports must not switch DMs on sender conflicts or a partial snapshot.
        let reports = AppStore(inMemory: true)
        reports.state.bots = [fox]
        reports.state.botConversations = [dmFox, grp]
        XCTAssertNil(reports.resolveChiefBotId())
        XCTAssertFalse(reports.openChiefConversation())
        reports.setNotifyOnTaskComplete(true)
        reports.setAppActive(true)
        let stale = WireNotifyEvent(
            kind: "proactive_spark", title: "Report", body: "Other bot",
            targetId: dmFox.id, targetType: "bot", senderId: "bot_other"
        )
        reports.handleRemoteNotify(stale)
        XCTAssertTrue(reports.toasts.isEmpty)
        XCTAssertFalse(reports.openNotificationTarget(NotificationNavigationTarget(
            targetType: "bot", targetId: dmFox.id, senderId: "bot_other", kind: "proactive_spark"
        )))
        XCTAssertFalse(reports.openNotificationTarget(NotificationNavigationTarget(
            targetType: "bot", targetId: grp.id, senderId: fox.id, kind: "routine_alert"
        )))
        let late = NotificationNavigationTarget(
            targetType: "bot", targetId: "bconv_later", senderId: fox.id, kind: "routine_alert"
        )
        XCTAssertFalse(reports.openNotificationTarget(late))
        var secondDM = dmFox
        secondDM.id = late.targetId
        reports.applyRemoteDelta(WireDeltaPatch(rev: 501, kind: "botConvUpsert", botConv: WireBotConversation(domain: secondDM)))
        XCTAssertEqual(reports.state.activeBotConversationId, late.targetId)

        // Viewing sess_alpha -> sess_alpha notify is suppressed in foreground, sess_beta is NOT.
        store.selectSession("sess_alpha")
        store.toasts.removeAll()
        store.setAppActive(true)
        store.handleRemoteNotify(
            WireNotifyEvent(
                kind: "task_complete",
                title: "Alpha 会话 已完成",
                body: "当前会话完成",
                targetId: "sess_alpha",
                targetType: "session",
                senderName: "Alpha 会话"
            )
        )
        XCTAssertTrue(store.toasts.isEmpty, "Actively viewed Chat session must suppress foreground toast")

        // Group notify strips redundant speaker prefix and builds clickable card with avatar & routing target.
        store.handleRemoteNotify(decodedFull)
        let groupToast = try XCTUnwrap(store.toasts.last)
        XCTAssertEqual(groupToast.senderTitle, "研发作战室 · 小狐狸")
        XCTAssertEqual(groupToast.detailBody, "已完成基准测试")
        XCTAssertEqual(groupToast.avatarStyle, .KITSUNE_FOX)
        XCTAssertEqual(groupToast.navigationTarget?.targetType, "bot")
        XCTAssertEqual(groupToast.navigationTarget?.targetId, "bconv_grp")
        XCTAssertEqual(groupToast.navigationTarget?.topicId, "topic_perf")
        XCTAssertEqual(groupToast.navigationTarget?.bubbleId, "bb_perf_1")

        // Clicking group target jumps directly into Bot group + topic_perf + bubble highlight.
        XCTAssertTrue(store.openNotificationTarget(try XCTUnwrap(groupToast.navigationTarget)))
        XCTAssertEqual(store.state.activeDockId, SeedData.coreBotId)
        XCTAssertEqual(store.state.activeBotConversationId, "bconv_grp")
        XCTAssertEqual(
            store.state.botConversations.first(where: { $0.id == "bconv_grp" })?.activeTopicId,
            "topic_perf"
        )
        XCTAssertEqual(store.state.pendingBotJumpBubbleId, "bb_perf_1")

        // Opening Fox main-chat notification resets activeSideChatId from side_gpu back to nil.
        XCTAssertTrue(
            store.openNotificationTarget(
                NotificationNavigationTarget(targetType: "bot", targetId: "bconv_fox", bubbleId: "bb_main")
            )
        )
        XCTAssertEqual(store.state.activeBotConversationId, "bconv_fox")
        XCTAssertNil(store.state.botConversations.first(where: { $0.id == "bconv_fox" })?.activeSideChatId)

        // While viewing Fox main chat, a Fox side-chat notify is NOT suppressed!
        store.toasts.removeAll()
        store.handleRemoteNotify(
            WireNotifyEvent(
                kind: "approval_required",
                title: "小狐狸 需要审批",
                body: "GPU 重启",
                targetId: "bconv_fox",
                targetType: "bot",
                senderId: fox.id,
                senderName: fox.name,
                sideChatId: "side_gpu"
            )
        )
        XCTAssertEqual(store.toasts.count, 1)
        XCTAssertEqual(store.toasts.last?.navigationTarget?.sideChatId, "side_gpu")

        // Clicking Chat session notification jumps into sess_beta.
        XCTAssertTrue(
            store.openNotificationTarget(
                NotificationNavigationTarget(targetType: "session", targetId: "sess_beta")
            )
        )
        XCTAssertEqual(store.state.activeDockId, SeedData.coreChatId)
        XCTAssertEqual(store.state.activeSessionId, "sess_beta")

        // Clicking Device approval notification opens Settings -> HOSTS.
        XCTAssertTrue(
            store.openNotificationTarget(
                NotificationNavigationTarget(targetType: "device", targetId: "dev_9", kind: "deviceApprovalRequired")
            )
        )
        XCTAssertTrue(store.state.settingsOpen)
        XCTAssertEqual(store.state.settingsCategory, .HOSTS)

        // Deferred navigation for not-yet-synced target is fulfilled on delta arrival.
        XCTAssertFalse(
            store.openNotificationTarget(
                NotificationNavigationTarget(targetType: "session", targetId: "sess_future")
            )
        )
        store.applyRemoteDelta(
            WireDeltaPatch(
                rev: 500,
                kind: "sessionUpsert",
                session: WireChatSession(domain: makeSession(id: "sess_future", title: "延迟同步会话"))
            )
        )
        XCTAssertEqual(store.state.activeSessionId, "sess_future")
        XCTAssertFalse(store.state.settingsOpen)
    }

    @MainActor
    func testApplyRemoteSnapshotHostSwitchClearsInspectorAndProviderCaches() throws {
        let store = AppStore(inMemory: true)
        let hostA = try JSONDecoder().decode(
            WireHostInfo.self,
            from: Data(#"{"serverId":"srv_host_a","name":"Mac-A","platform":"darwin/arm64","osKind":"MACOS","listenAddr":"127.0.0.1:8787","port":8787,"endpoints":[]}"#.utf8)
        )
        let settings = try JSONDecoder().decode(
            WireExecutionSettings.self,
            from: Data(#"{"defaultWorkspaceIsolation":"LOCAL","defaultProjectsRootPath":"~/Workspace","worktreeLocationMode":"PROJECT_ADJACENT","defaultBranchPrefix":"feat/","autoInitGitOnCreate":true,"autoPullBeforeWorktree":false}"#.utf8)
        )
        let openAICfg = try JSONDecoder().decode(
            ProviderUserConfig.self,
            from: Data(#"{"provider":"OpenAI","baseUrl":"https://api.host-a.example/v1","defaultModel":"gpt-5","customModels":["gpt-5"],"hasApiKey":true}"#.utf8)
        )
        let snapA = WireWorkspaceSnapshot(
            rev: 1,
            stateHash: "hash_a_1",
            hostInfo: hostA,
            projects: [],
            sessions: [],
            bots: [],
            botConversations: [],
            scheduledTasks: [],
            providerSubscriptions: [],
            modelCatalog: [],
            quota: store.state.quota,
            connectedHosts: [],
            settings: settings,
            plugins: nil,
            providerConfigs: ["OpenAI": openAICfg],
            studioArtworks: nil
        )
        store.applyRemoteSnapshot(snapA)

        // Populate inspector caches while connected to Host A
        store.workspaceScripts["proj_1"] = [
            try JSONDecoder().decode(
                WorkspaceScript.self,
                from: Data(#"{"id":"s1","name":"test","command":"go test","category":"test"}"#.utf8)
            )
        ]
        store.gitStatuses["proj_1"] = try JSONDecoder().decode(
            GitStatusSummary.self,
            from: Data(#"{"branch":"main","ahead":0,"behind":0,"dirtyCount":1,"branches":["main"],"hasGhCli":true}"#.utf8)
        )
        store.pullRequestsByProject["proj_1"] = [
            try JSONDecoder().decode(
                PullRequestSummary.self,
                from: Data(#"{"number":42,"title":"Host A PR","state":"OPEN","headRefName":"feat/a","url":"https://example.com/pr/42","author":"dev"}"#.utf8)
            )
        ]
        store.issuesByProject["proj_1"] = [
            try JSONDecoder().decode(
                IssueSummary.self,
                from: Data(#"{"number":7,"title":"Host A Issue","state":"OPEN","url":"https://example.com/issues/7"}"#.utf8)
            )
        ]

        // Switch to Host B (different serverId, nil providerConfigs)
        let hostB = try JSONDecoder().decode(
            WireHostInfo.self,
            from: Data(#"{"serverId":"srv_host_b","name":"Linux-B","platform":"linux/amd64","osKind":"LINUX","listenAddr":"100.64.0.2:8787","port":8787,"endpoints":[]}"#.utf8)
        )
        let snapB = WireWorkspaceSnapshot(
            rev: 1,
            stateHash: "hash_b_1",
            hostInfo: hostB,
            projects: [],
            sessions: [],
            bots: [],
            botConversations: [],
            scheduledTasks: [],
            providerSubscriptions: [],
            modelCatalog: [],
            quota: store.state.quota,
            connectedHosts: [],
            settings: settings,
            plugins: nil,
            providerConfigs: nil,
            studioArtworks: nil
        )
        store.applyRemoteSnapshot(snapB)

        XCTAssertTrue(store.workspaceScripts.isEmpty, "Host switch must clear stale workspaceScripts")
        XCTAssertTrue(store.gitStatuses.isEmpty, "Host switch must clear stale gitStatuses")
        XCTAssertTrue(store.pullRequestsByProject.isEmpty, "Host switch must clear stale pullRequestsByProject")
        XCTAssertTrue(store.issuesByProject.isEmpty, "Host switch must clear stale issuesByProject")
        XCTAssertTrue(store.providerConfigs.isEmpty, "Host switch must clear stale providerConfigs when new host has none")
    }

    func testMarkdownTableCellsRespectSelectionEnabledOnMacOS() throws {
        let testsFile = URL(fileURLWithPath: #filePath)
        let desktopRoot = testsFile.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let mdSrc = try String(
            contentsOf: desktopRoot.appendingPathComponent("Sources/MiloCore/Views/Components/MarkdownContentView.swift"),
            encoding: .utf8
        )
        let tableStart = try XCTUnwrap(mdSrc.range(of: "private func markdownTableGrid(")?.lowerBound)
        let bodyStart = try XCTUnwrap(mdSrc.range(of: "public var body: some View {", range: tableStart..<mdSrc.endIndex)?.lowerBound)
        let tableSection = String(mdSrc[tableStart..<bodyStart])
        let occurrences = tableSection.components(separatedBy: ".miloSelectable(selectionEnabled)").count - 1
        XCTAssertGreaterThanOrEqual(occurrences, 2, "Both Markdown table header cells and body cells on macOS must apply .miloSelectable(selectionEnabled)")
    }

    @MainActor
    func testMacOSMarkdownEdgeCasesAndBotBubblePlainTextStripSymbols() {
        let md = """
        ### 标题 ###

        + [x] 已完成
        + 列表项

        | 列1 | 列2 |
        | - | - |
        | `a | b` | A \\| B<br/>换行 |

        ````markdown
        ```swift
        let x = 1
        ```
        ````

        ~~~sh
        echo hi
        ~~~
        """
        let kinds = MiloMarkdownInspector.blockKinds(for: md)
        XCTAssertTrue(kinds.contains(.heading))
        XCTAssertTrue(kinds.contains(.checklist))
        XCTAssertTrue(kinds.contains(.listItem))
        XCTAssertTrue(kinds.contains(.table))
        XCTAssertEqual(kinds.filter { $0 == .code }.count, 2, "Both 4-backtick and tilde code fences must parse as code blocks")

        XCTAssertEqual(
            NotificationTextSanitizer.replaceInlineHtmlBreaksOutsideCode("第一行<br/>第二行 `<br>`"),
            "第一行\n第二行 `<br>`"
        )

        let store = AppStore()
        let bubble = BotChatBubble(
            id: "b_clean_mac_1",
            isFromUser: false,
            text: "### 汇总\n- **要点**：详见 [文档](https://example.com)<br/>补充说明\n---\n| X | Y |\n|---|---|\n| `a | b` | A \\| B |",
            timestamp: "刚刚"
        )
        let plain = store.botBubblePlainText(bubble)
        XCTAssertFalse(plain.contains("###"), "Heading hashes leaked: \(plain)")
        XCTAssertFalse(plain.contains("---"), "Rule leaked: \(plain)")
        XCTAssertFalse(plain.contains("<br"), "HTML br leaked: \(plain)")
        XCTAssertFalse(plain.contains("https://example.com"), "Raw link URL leaked: \(plain)")
        XCTAssertTrue(plain.contains("汇总"))
        XCTAssertTrue(plain.contains("要点：详见 文档"))
        XCTAssertTrue(plain.contains("a | b"))
        XCTAssertTrue(plain.contains("A | B"))
    }

    // MARK: - Reasoning Trace & Vertical Rail Blank-Space Regression (macOS Parity)

    @MainActor
    func testExpandedTimelineAndQuoteRailsDoNotStretchInsideEnclosingHStack() throws {
        let steps: [BotProcessStep] = [
            BotProcessStep(
                title: "终端命令",
                command: "ls -la",
                durationLabel: "1.2s",
                outputLog: "DONE",
                uid: "mac_s1",
                status: "done",
                toolKind: "shell"
            ),
            BotProcessStep(
                title: "python3",
                command: "python3 -c 'print(1)'",
                durationLabel: "30ms",
                outputLog: "1",
                uid: "mac_s2",
                status: "done",
                toolKind: "shell"
            )
        ]
        let longAnswer = Array(
            repeating: "Detailed explanation paragraph that should keep its full natural height without losing vertical space to timeline rails.",
            count: 20
        ).joined(separator: "\n\n")

        var step0Height: CGFloat = 0
        var answerHeight: CGFloat = 0
        let probe = ScrollView {
            HStack(alignment: .top, spacing: 10) {
                Circle().fill(Color.gray).frame(width: 32, height: 32)
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 6) {
                        MiloToolTimelineStepRow(
                            step: steps[0],
                            isLast: false,
                            isLiveGroup: false,
                            parentIsStreaming: false,
                            isFatalError: false,
                            nowMs: 0,
                            selectionEnabled: false
                        )
                        .background(GeometryReader { g in
                            Color.clear.onAppear { step0Height = g.size.height }
                        })
                        MiloToolTimelineStepRow(
                            step: steps[1],
                            isLast: true,
                            isLiveGroup: false,
                            parentIsStreaming: false,
                            isFatalError: false,
                            nowMs: 0,
                            selectionEnabled: false
                        )
                    }
                    Text(longAnswer)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(GeometryReader { g in
                            Color.clear.onAppear { answerHeight = g.size.height }
                        })
                }
                Spacer(minLength: 0)
            }
            .padding(16)
        }
        .frame(width: 680, height: 800)

        let host = NSHostingView(rootView: probe)
        host.frame = NSRect(x: 0, y: 0, width: 680, height: 800)
        host.layoutSubtreeIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.05))
        host.layoutSubtreeIfNeeded()

        XCTAssertGreaterThan(step0Height, 30)
        XCTAssertLessThan(step0Height, 130, "Non-last MiloToolTimelineStepRow must stay compact and not stretch into blank voids (got \(step0Height))")
        XCTAssertGreaterThan(answerHeight, 400, "Sibling answer text must keep full natural height beside timeline rows (got \(answerHeight))")

        // Static gates ensuring vertical rail Shapes use overlays instead of unconstrained HStack siblings
        let testsFile = URL(fileURLWithPath: #filePath)
        let desktopRoot = testsFile.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let viewsRoot = desktopRoot.appendingPathComponent("Sources/MiloCore/Views")

        let sharedSrc = try String(contentsOf: viewsRoot.appendingPathComponent("Components/SharedControls.swift"), encoding: .utf8)
        XCTAssertFalse(sharedSrc.contains(".frame(minHeight: 12, maxHeight: .infinity)"), "MiloToolTimelineStepRow connector must live in an overlay, not an unconstrained HStack sibling")

        let chatSrc = try String(contentsOf: viewsRoot.appendingPathComponent("Chat/ChatWorkspaceView.swift"), encoding: .utf8)
        XCTAssertFalse(
            chatSrc.contains("HStack(alignment: .top, spacing: 11) {\n                                    RoundedRectangle(cornerRadius: 1, style: .circular)"),
            "ChatProcessTraceCardView thinking rail must be drawn via .overlay(alignment: .leading)"
        )

        let botSrc = try String(contentsOf: viewsRoot.appendingPathComponent("Bot/BotWorkspaceView.swift"), encoding: .utf8)
        XCTAssertFalse(
            botSrc.contains("HStack(alignment: .top, spacing: 8) {\n                                RoundedRectangle(cornerRadius: 1.5, style: .circular)"),
            "BotWorkspaceView thinking rail must be drawn via .overlay(alignment: .leading)"
        )

        let mdSrc = try String(contentsOf: viewsRoot.appendingPathComponent("Components/MarkdownContentView.swift"), encoding: .utf8)
        XCTAssertFalse(
            mdSrc.contains("HStack(spacing: 0) {\n                        Rectangle()\n                            .fill(quoteAccent)\n                            .frame(width: 3)"),
            "MarkdownContentView blockquote bar must be drawn via .overlay(alignment: .leading)"
        )
    }

    func testCjkEmphasisCommonMarkPunctuationFlankingAndFixedSizeGuards() throws {
        let samples: [(String, String, [String])] = [
            (
                "大白话定调：今天这波跌，核心是**“上面有国安局按着脖子（NSA 管研究）、下面有收入跟不上烧钱（OpenAI 停滞+软银债）”**。",
                "大白话定调：今天这波跌，核心是“上面有国安局按着脖子（NSA 管研究）、下面有收入跟不上烧钱（OpenAI 停滞+软银债）”。",
                ["“上面有国安局按着脖子（NSA 管研究）、下面有收入跟不上烧钱（OpenAI 停滞+软银债）”"]
            ),
            (
                "**Blackwell 合约价首次月度下滑：**SemiAnalysis 最新报告显示",
                "Blackwell 合约价首次月度下滑：SemiAnalysis 最新报告显示",
                ["Blackwell 合约价首次月度下滑："]
            ),
            (
                "**昨晚的“司法部无罪”为什么没扛住？**市场冷静下来后发现",
                "昨晚的“司法部无罪”为什么没扛住？市场冷静下来后发现",
                ["昨晚的“司法部无罪”为什么没扛住？"]
            ),
            (
                "核心是**+15%**涨幅和**-8.5%**跌幅，以及**`NVDA`上涨**了",
                "核心是+15%涨幅和-8.5%跌幅，以及NVDA上涨了",
                ["+15%", "-8.5%", "NVDA", "上涨"]
            ),
        ]
        for (raw, expectedPlain, boldSegs) in samples {
            let attr = try XCTUnwrap(MiloMarkdownInspector.parseInlineMarkdownForTest(raw))
            let plain = String(attr.characters)
            XCTAssertEqual(plain, expectedPlain)
            XCTAssertFalse(plain.contains("\u{2E31}"))
            let boldRuns = attr.runs
                .filter { $0.inlinePresentationIntent?.contains(.stronglyEmphasized) == true }
                .map { String(attr[$0.range].characters) }
            for seg in boldSegs {
                XCTAssertTrue(boldRuns.contains(where: { $0.contains(seg) }), "Missing bold segment '\(seg)' in \(boldRuns)")
            }
        }

        let safe = try XCTUnwrap(MiloMarkdownInspector.parseInlineMarkdownForTest(#"逃逸\*\*“星号”\*\*与`核心是**“代码”**`与 **/*.go 与 [链接](https://example.com/a**b)"#))
        XCTAssertEqual(String(safe.characters), #"逃逸**“星号”**与核心是**“代码”**与 **/*.go 与 链接"#)
        XCTAssertTrue(safe.runs.contains { $0.link?.absoluteString == "https://example.com/a**b" })

        let testsFile = URL(fileURLWithPath: #filePath)
        let desktopRoot = testsFile.deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let mdSrc = try String(contentsOf: desktopRoot.appendingPathComponent("Sources/MiloCore/Views/Components/MarkdownContentView.swift"), encoding: .utf8)
        let fixedCount = mdSrc.components(separatedBy: ".fixedSize(horizontal: false, vertical: true)").count - 1
        XCTAssertGreaterThanOrEqual(fixedCount, 6, "macOS MarkdownContentView prose blocks must enforce .fixedSize(horizontal: false, vertical: true)")
    }

    func testDaemonClientRevGapDoesNotApplyOrAdvancePastMissingDelta() {
        final class PatchCollector: @unchecked Sendable {
            private let lock = NSLock()
            private var items: [WireDeltaPatch] = []
            func append(_ item: WireDeltaPatch) { lock.withLock { items.append(item) } }
            func append(contentsOf batch: [WireDeltaPatch]) { lock.withLock { items.append(contentsOf: batch) } }
            func snapshot() -> [WireDeltaPatch] { lock.withLock { items } }
        }
        let client = MiloDaemonClient()
        defer { client.invalidate() }
        let collector = PatchCollector()
        final class Counter: @unchecked Sendable {
            private let lock = NSLock()
            private var value = 0
            func inc() { lock.withLock { value += 1 } }
            func get() -> Int { lock.withLock { value } }
        }
        let snapCounter = Counter()
        client.configure(
            onSnapshot: { _ in snapCounter.inc() },
            onDelta: { p in collector.append(p) },
            onDeltaBatch: { batch in collector.append(contentsOf: batch) },
            onNotify: { _ in },
            onConnectionChanged: { _, _ in },
            seedProvider: { nil }
        )
        let snapJSON = #"{"type":"sync.snapshot","snapshot":{"rev":10,"stateHash":"","hostInfo":{"serverId":"srv1","name":"Mac","platform":"macOS","osKind":"MACOS","listenAddr":"127.0.0.1:8787","port":8787,"endpoints":[],"tailscaleEndpoints":[]},"projects":[],"sessions":[],"bots":[],"botConversations":[],"scheduledTasks":[],"providerSubscriptions":[],"modelCatalog":[],"quota":{"planName":"Pro","remainingPercent":100,"fastRequestsRemaining":50,"fastRequestsTotal":50,"tokenBalanceLabel":"100%","drawingCredits":10,"resetCountdown":"1d","tokensUsed":0},"connectedHosts":[],"settings":{"defaultWorkspaceIsolation":"WORKTREE","defaultProjectsRootPath":"","worktreeLocationMode":"IN_PROJECT","defaultBranchPrefix":"milo/","autoInitGitOnCreate":true,"autoPullBeforeWorktree":false}}}"#
        client.handleDecodedEnvelope(rawData: Data(snapJSON.utf8))
        XCTAssertEqual(snapCounter.get(), 1, "Snapshot envelope must decode cleanly and set lastRev = 10")

        // Rev 12 skips rev 11 -> must NOT be applied or advance lastRev past 10
        let gapChunkJSON = #"{"type":"sync.delta","delta":{"rev":12,"kind":"botBubbleChunk","botConvId":"c1","bubbleId":"b1","textAppend":"SKIPPED_POST_GAP"}}"#
        client.handleDecodedEnvelope(rawData: Data(gapChunkJSON.utf8))

        // Rev 11 arrives next -> since lastRev stayed at 10, rev 11 is still accepted cleanly!
        let inOrderJSON = #"{"type":"sync.delta","delta":{"rev":11,"kind":"botActivity","botConvId":"c1","bubbleId":"b1","activityLabel":"ok"}}"#
        client.handleDecodedEnvelope(rawData: Data(inOrderJSON.utf8))

        let collected = collector.snapshot()
        XCTAssertFalse(collected.contains(where: { $0.textAppend == "SKIPPED_POST_GAP" }), "Post-gap chunk must not be emitted before missing rev arrives or snapshot resyncs")
        XCTAssertTrue(collected.contains(where: { $0.rev == 11 && $0.kind == "botActivity" }), "lastRev must stay at 10 across a rev gap so rev 11 is not falsely dropped as stale")
    }

    @MainActor
    func testConnectionToastsSilentOnConnectAndSingleNoticeOnFailure() async throws {
        let store = AppStore(inMemory: true)
        store.disconnectToastGraceNanoseconds = 20_000_000 // 20ms for deterministic test timing
        store.toasts.removeAll()

        let hostInfo = try JSONDecoder().decode(
            WireHostInfo.self,
            from: Data(#"{"serverId":"srv_local","name":"Studio Mac","platform":"macOS","osKind":"MACOS","listenAddr":"127.0.0.1:8787","port":8787,"endpoints":[],"tailscaleEndpoints":[]}"#.utf8)
        )

        // 1. Connecting and reconnecting must NEVER emit "已连接" toast
        store.handleDaemonConnectionStateChange(connected: true, hostInfo: hostInfo, allowFailureNoticeInTests: true)
        store.handleDaemonConnectionStateChange(connected: true, hostInfo: hostInfo, allowFailureNoticeInTests: true)
        XCTAssertTrue(store.toasts.isEmpty, "Connected transitions on macOS must stay silent without '已连接' toast")

        // 2. Sustained disconnect past grace emits ONE failure toast; repeated failures do not spam or postpone
        store.handleDaemonConnectionStateChange(connected: false, hostInfo: nil, allowFailureNoticeInTests: true)
        store.handleDaemonConnectionStateChange(connected: false, hostInfo: nil, allowFailureNoticeInTests: true)
        for _ in 0..<40 {
            if !store.toasts.isEmpty { break }
            try await Task.sleep(nanoseconds: 15_000_000)
        }
        try await Task.sleep(nanoseconds: 25_000_000)
        XCTAssertEqual(store.toasts.count, 1, "Sustained disconnect must show exactly one failure toast")
        let msg = store.toasts.first?.message ?? ""
        XCTAssertTrue(
            msg.contains("未连接到本地守护进程") || msg.contains("Not connected to local daemon"),
            "Unexpected macOS disconnect toast: \(msg)"
        )

        // Additional retry failures in the same episode must stay silent
        store.toasts.removeAll()
        store.handleDaemonConnectionStateChange(connected: false, hostInfo: nil, allowFailureNoticeInTests: true)
        try await Task.sleep(nanoseconds: 60_000_000)
        XCTAssertTrue(store.toasts.isEmpty, "Repeated retry failures must not spam failure toasts")

        // 3. Reconnecting resets latch silently
        store.handleDaemonConnectionStateChange(connected: true, hostInfo: hostInfo, allowFailureNoticeInTests: true)
        XCTAssertTrue(store.toasts.isEmpty, "Reconnecting must remain silent")

        // 4. Duplicate showToast calls collapse instead of stacking identical pills
        store.showToast("重复测试消息")
        store.showToast("重复测试消息")
        XCTAssertEqual(store.toasts.count, 1, "showToast must deduplicate identical active messages")
    }

    @MainActor
    func testAnchoredStreamScrollStopsAtTurnTopOnMacOSChatAndBot() throws {
        // 1. Pure math invariants matching Android / iOS / Linux
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.computeFollowDelta(
                distanceFromBottom: 900,
                anchorTopInViewport: 26,
                topAnchorLimit: 26
            ),
            0,
            accuracy: 0.01
        )
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.computeFollowDelta(
                distanceFromBottom: 900,
                anchorTopInViewport: -120,
                topAnchorLimit: 26
            ),
            0,
            accuracy: 0.01
        )
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.computeFollowDelta(
                distanceFromBottom: 500,
                anchorTopInViewport: 226,
                topAnchorLimit: 26
            ),
            200,
            accuracy: 0.01
        )
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.computeFollowDelta(
                distanceFromBottom: 80,
                anchorTopInViewport: 500,
                topAnchorLimit: 26
            ),
            80,
            accuracy: 0.01
        )
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.computeFollowDelta(
                distanceFromBottom: 400,
                anchorTopInViewport: nil,
                topAnchorLimit: 26
            ),
            0,
            accuracy: 0.01
        )

        // 2. Turn anchor selection for Chat & Bot (45% viewport threshold on user prompts)
        let chatItems: [MiloAnchoredStreamScrollMath.TimelineDescriptor] = [
            .init(id: "u1", isUser: true),
            .init(id: "a1", isUser: false),
            .init(id: "u2", isUser: true),
            .init(id: "a2", isUser: false)
        ]
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.selectTurnAnchorId(
                items: chatItems,
                viewportHeight: 600,
                heightForId: { $0 == "u2" ? 80 : 1200 },
                mode: .chat
            ),
            "u2"
        )
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.selectTurnAnchorId(
                items: chatItems,
                viewportHeight: 600,
                heightForId: { $0 == "u2" ? 360 : 1200 },
                mode: .chat
            ),
            "a2"
        )

        let botItems: [MiloAnchoredStreamScrollMath.TimelineDescriptor] = [
            .init(id: "u1", isUser: true),
            .init(id: "b1", isUser: false),
            .init(id: "b2", isUser: false)
        ]
        XCTAssertEqual(
            MiloAnchoredStreamScrollMath.selectTurnAnchorId(
                items: botItems,
                viewportHeight: 600,
                heightForId: { $0 == "u1" ? 360 : 900 },
                mode: .bot
            ),
            "b1"
        )

        // 3. Real headless AppKit NSWindow test: streaming a long reply into a new Chat session must NOT drag the screen down!
        let store = AppStore(inMemory: true)
        let sess = store.createSession(projectId: nil, title: "流式锚定回归")
        let initialPatch: [String: Any] = [
            "rev": 900,
            "kind": "session",
            "session": [
                "id": sess.id,
                "title": sess.title,
                "providerName": "OpenAI",
                "modelName": "GPT-5.4",
                "reasoningEffort": "LOW",
                "isRunning": true,
                "activeMessageId": "a_stream_1",
                "messages": [
                    ["id": "u_stream_1", "isUser": true, "text": "请写一篇非常长的架构总结", "timestamp": "15:00"],
                    ["id": "a_stream_1", "isUser": false, "text": "第一段开篇内容。", "timestamp": "15:00", "providerName": "OpenAI", "modelName": "GPT-5.4"]
                ]
            ]
        ]
        store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: initialPatch)))
        store.selectSession(sess.id)

        let palette = MiloPalette.forDark(false)
        let host = NSHostingView(
            rootView: MiloRootView(store: store)
                .frame(width: 1080, height: 680)
                .environment(\.miloPalette, palette)
                .preferredColorScheme(.light)
        )
        host.frame = NSRect(x: 0, y: 0, width: 1080, height: 680)
        let win = NSWindow(
            contentRect: NSRect(x: -10_000, y: -10_000, width: 1080, height: 680),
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

        func findVirtualDoc(in view: NSView) -> MiloVirtualDocumentNSView? {
            if let doc = view as? MiloVirtualDocumentNSView { return doc }
            for sub in view.subviews {
                if let found = findVirtualDoc(in: sub) { return found }
            }
            return nil
        }

        func pumpLayout(seconds: TimeInterval = 0.12) {
            host.layoutSubtreeIfNeeded()
            let end = Date().addingTimeInterval(seconds)
            while Date() < end {
                RunLoop.main.run(until: Date().addingTimeInterval(0.015))
                host.layoutSubtreeIfNeeded()
            }
        }

        pumpLayout()

        // Stream 36 long paragraphs that overflow the viewport by >1200pt
        for step in 1...12 {
            let chunk = (1...3).map { p in
                "\n\n### 章节 \(step)-\(p)\n这是一段用于验证流式输出不会把屏幕往下拖的长段落，包含多行中文与技术细节，确保视口牢牢停留在当前轮次顶部而不发生自动下拉滚动。"
            }.joined()
            let delta: [String: Any] = [
                "rev": 900 + step,
                "kind": "messageChunk",
                "sessionId": sess.id,
                "messageId": "a_stream_1",
                "textAppend": chunk
            ]
            store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: JSONSerialization.data(withJSONObject: delta)))
            pumpLayout(seconds: 0.04)
        }

        let doc = try XCTUnwrap(findVirtualDoc(in: host))
        let scrollView = try XCTUnwrap(doc.enclosingScrollView)
        let clip = scrollView.contentView
        let finalLen = store.activeSession()?.messages.last?.text.count ?? -1
        XCTAssertGreaterThan(
            doc.frame.height,
            clip.bounds.height + 400,
            "Streamed content must significantly overflow viewport (finalLen=\(finalLen), rows=\(doc.debugRowCount), docH=\(doc.frame.height), clipH=\(clip.bounds.height), originY=\(clip.bounds.origin.y))"
        )
        XCTAssertLessThanOrEqual(
            clip.bounds.origin.y,
            4.0,
            "Brand-new streaming turn must stay anchored at top (origin.y=\(clip.bounds.origin.y), docH=\(doc.frame.height), clipH=\(clip.bounds.height))"
        )
    }

    func testMacOSPassiveScrollAndInactiveWindowTimelineGating() throws {
        let coreDir = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore")

        let avatarSrc = try String(contentsOf: coreDir.appendingPathComponent("Views/Components/BotAvatarView.swift"), encoding: .utf8)
        XCTAssertTrue(avatarSrc.contains("MiloScrollActivityTracker.shared.isScrolling"), "macOS passive aliveIdle BotAvatarView must freeze pose sampling during active trackpad scrolling")

        let controlsSrc = try String(contentsOf: coreDir.appendingPathComponent("Views/Components/SharedControls.swift"), encoding: .utf8)
        XCTAssertTrue(controlsSrc.contains("paused: controlActiveState == .inactive"), "ActivityDotView TimelineView must pause when window is inactive")

        let botWorkspaceSrc = try String(contentsOf: coreDir.appendingPathComponent("Views/Bot/BotWorkspaceView.swift"), encoding: .utf8)
        XCTAssertTrue(botWorkspaceSrc.contains("let isPaused = reduceMotion || controlActiveState == .inactive"), "BotHeaderLiveDot and BotTypingDotsView must pause when window is inactive")
    }

    func testMacOSScrollToBottomButtonPreemptsMomentumScrollAndStreamingAnchor() throws {
        let coreDir = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("Sources/MiloCore")

        let scrollSrc = try String(contentsOf: coreDir.appendingPathComponent("Views/Components/MiloVirtualizedScrollView.swift"), encoding: .utf8)
        XCTAssertTrue(
            scrollSrc.contains("var suppressMomentumUntilNewGesture: Bool = false"),
            "MiloVirtualScrollNSView must support suppressing stale trackpad momentum after clicking scroll-to-bottom"
        )
        XCTAssertTrue(
            scrollSrc.contains("self.scrollView.suppressMomentumUntilNewGesture = true"),
            "Clicking scrollToBottomButton must suppress lingering trackpad momentum events so the button outranks scrolling"
        )
        XCTAssertTrue(
            scrollSrc.contains("guard !isUserScrolledAwayFromBottom,\n              !isProgrammaticScrollAnimating,"),
            "Streaming followActiveTurnAnchor must not interrupt an active scroll-to-bottom animation"
        )
    }

    @MainActor
    func testMacOSMarkdownLinkProseRunPreservesCjkHeadingLineHeightAndHeadroom() throws {
        let palette = MiloPalette.forDark(false)
        let md = """
        ### 仅剩的两点待你择机处理

        - **选个方便的时间重启一次**：可一次性让 **512 MB 物理内存释放** + `zram0` **扩容至 12 GiB**（[zram-generator.conf](https://example.com/zram-generator.conf)）生效。
        """
        let host = NSHostingView(
            rootView: MarkdownContentView(
                text: md,
                fontScale: .STANDARD,
                accentHex: palette.accentHex,
                isDark: false,
                selectionEnabled: true
            )
            .frame(width: 560, alignment: .topLeading)
            .fixedSize(horizontal: false, vertical: true)
            .environment(\.miloPalette, palette)
        )
        host.frame = NSRect(x: 0, y: 0, width: 560, height: 400)
        host.layoutSubtreeIfNeeded()

        func findNSTextViews(_ v: NSView) -> [NSTextView] {
            var out: [NSTextView] = []
            if let tv = v as? NSTextView { out.append(tv) }
            for s in v.subviews { out.append(contentsOf: findNSTextViews(s)) }
            return out
        }
        let textViews = findNSTextViews(host)
        XCTAssertFalse(textViews.isEmpty, "Link-bearing proseRun must mount MiloLinkNSTextView")

        let h3Size = MiloTypography.chat(.STANDARD) + 3
        let h3Font = NSFont.systemFont(ofSize: h3Size, weight: .semibold)
        let minExpectedH3LineH = h3Font.ascender - h3Font.descender + max(0, h3Font.leading)

        for tv in textViews {
            XCTAssertGreaterThanOrEqual(tv.textContainerInset.height, 1.5 - 0.01, "MiloLinkNSTextView must reserve vertical glyph headroom")
            guard let storage = tv.textStorage, let lm = tv.layoutManager, let tc = tv.textContainer else {
                XCTFail("Missing TextKit 1 stack on MiloLinkNSTextView")
                continue
            }
            lm.ensureLayout(for: tc)
            storage.enumerateAttributes(in: NSRange(location: 0, length: storage.length), options: []) { attrs, range, _ in
                let sub = (storage.string as NSString).substring(with: range).replacingOccurrences(of: "\n", with: "\\n")
                let font = attrs[.font] as? NSFont
                XCTAssertNotNil(font, "Run '\(sub)' must carry explicit .font")
                XCTAssertFalse(
                    font?.fontName.lowercased().contains("helvetica") ?? true,
                    "ProseRun must never leak unattributed Helvetica newline on '\(sub)'"
                )
            }
            let gr = lm.glyphRange(for: tc)
            var checkedHeadingLine = false
            lm.enumerateLineFragments(forGlyphRange: gr) { _, used, _, range, _ in
                let cr = lm.characterRange(forGlyphRange: range, actualGlyphRange: nil)
                let sub = (storage.string as NSString).substring(with: cr)
                if sub.contains("仅剩的两点待你择机处理") {
                    checkedHeadingLine = true
                    XCTAssertGreaterThanOrEqual(
                        used.height,
                        minExpectedH3LineH - 0.2,
                        "Pure-CJK H3 heading usedRect.height (\(used.height)) must never collapse below heading lineHeight (\(minExpectedH3LineH))"
                    )
                }
            }
            XCTAssertTrue(checkedHeadingLine, "Expected to inspect line fragment for pure-CJK H3 heading")
        }
    }

    @MainActor
    func testResolveBotTakeoverWithOptionalEncryptedHandoff() throws {
        let store = AppStore(inMemory: true)
        let conv = try XCTUnwrap(store.state.botConversations.first)
        let bubbleId = "bb_takeover_handoff_1"
        store.applyRemoteDelta(
            try JSONDecoder().decode(
                WireDeltaPatch.self,
                from: JSONSerialization.data(withJSONObject: [
                    "rev": 999,
                    "kind": "botConvUpsert",
                    "botConv": [
                        "id": conv.id,
                        "botId": conv.botId,
                        "title": conv.title,
                        "kind": conv.kind.rawValue,
                        "runState": "TAKEOVER_REQUIRED",
                        "messages": [
                            [
                                "id": bubbleId,
                                "isFromUser": false,
                                "text": "请完成网页验证",
                                "timestamp": "刚刚",
                                "deliveryStatus": "REPLIED",
                                "takeoverCard": [
                                    "id": "tc_1",
                                    "title": "登录 Monid",
                                    "hostName": "Eyu",
                                    "detail": "登录完成后交回",
                                    "isResolved": false,
                                    "kind": "BROWSER",
                                    "pageUrl": "https://app.monid.ai/access/api-keys"
                                ]
                            ]
                        ]
                    ]
                ])
            )
        )
        XCTAssertTrue(store.resolveBotTakeover(conv.id, bubbleId: bubbleId, handoffValue: "mn_live_token_abc"))
        let updatedConv = try XCTUnwrap(store.state.botConversations.first(where: { $0.id == conv.id }))
        let resolvedCard = try XCTUnwrap(updatedConv.messages.first(where: { $0.id == bubbleId })?.takeoverCard)
        XCTAssertTrue(resolvedCard.isResolved)
    }

    @MainActor
    func testDesktopMarkdownTableWaterFillingAndMultilineScrollHeight() throws {
        // 1. Water-filling 3-column desktop solver locks narrow columns at natural width and gives prose column the surplus
        let cols3 = DesktopMarkdownTableLayout.resolveColumnWidths(
            naturalWidths: [96, 540, 132],
            availableWidth: 640,
            fitContainerWidth: true
        )
        XCTAssertEqual(cols3.count, 3)
        XCTAssertEqual(cols3.reduce(0, +), 640, accuracy: 0.5)
        XCTAssertEqual(cols3[0], 96, accuracy: 0.5)
        XCTAssertEqual(cols3[2], 132, accuracy: 0.5)
        XCTAssertEqual(cols3[1], 412, accuracy: 0.5)

        // 2. 5-column scrollable table measures full multi-line wrapped row height without 1-line height collapse
        let short5ColMd = """
        | A | B | C | D | E |
        |---|---|---|---|---|
        | 1 | 2 | 3 | 4 | 5 |
        """
        let wrapped5ColMd = """
        | A | B | C | D | E |
        |---|---|---|---|---|
        | 1 | 这是一段在五列表格横向滚动容器中需要自动折行三行以上并完整保留上下内边距的长说明文本，绝不能只按单行高度裁切 | 3 | 4 | 5 |
        """
        let palette = MiloPalette.forDark(false)
        let shortHost = NSHostingView(
            rootView: MarkdownContentView(text: short5ColMd)
                .frame(width: 620)
                .environment(\.miloPalette, palette)
        )
        let wrappedHost = NSHostingView(
            rootView: MarkdownContentView(text: wrapped5ColMd)
                .frame(width: 620)
                .environment(\.miloPalette, palette)
        )
        shortHost.frame = NSRect(x: 0, y: 0, width: 620, height: 600)
        wrappedHost.frame = NSRect(x: 0, y: 0, width: 620, height: 600)
        XCTAssertGreaterThan(
            wrappedHost.fittingSize.height,
            shortHost.fittingSize.height + 28,
            "Multi-line cells inside horizontally scrolling 4+ column macOS tables must expand row height cleanly"
        )
    }

    func testFriendlyDeviceTransportRecognizesTailscaleIPv4IPv6AndDaemonLabels() {
        XCTAssertTrue(SettingsModalView.friendlyDeviceTransport("TAILSCALE", remoteAddr: "100.124.216.68:51234").contains("Tailscale"))
        XCTAssertTrue(
            SettingsModalView.friendlyDeviceTransport("DIRECT", remoteAddr: "100.103.184.60:12160").contains("Tailscale"),
            "Legacy DIRECT transport from a Tailscale CGNAT peer (e.g. proxy node vps-107) must display as Tailscale"
        )
        XCTAssertTrue(SettingsModalView.friendlyDeviceTransport("DIRECT", remoteAddr: "[fd7a:115c:a1e0::99]:54321").contains("Tailscale"))
        XCTAssertFalse(SettingsModalView.friendlyDeviceTransport("LAN", remoteAddr: "192.168.50.25:51234").contains("Tailscale"))
    }

    @MainActor
    func testArchivedSessionSelectionStaysReadOnlyAcrossRefreshAndSearchStaysBound() throws {
        let store = AppStore(inMemory: true)
        func makeSess(id: String, title: String, messages: [ChatMessage], isArchived: Bool = false) -> ChatSession {
            ChatSession(
                id: id,
                title: title,
                projectId: nil,
                groupLabel: "今天",
                modelName: "Claude Sonnet 4.6",
                updatedAt: "10:00",
                messages: messages,
                providerName: "Claude",
                reasoningEffort: .HIGH,
                permission: .AUTO_EDIT,
                fastMode: false,
                planMode: false,
                multiAgentMode: false,
                isArchived: isArchived
            )
        }
        let regular = makeSess(
            id: "sess_reg",
            title: "月报",
            messages: [ChatMessage(id: "m_r1", isUser: false, text: "普通月报", timestamp: "10:00")]
        )
        let archived = makeSess(
            id: "sess_atlas_mac",
            title: "Atlas 设计记录",
            messages: [
                ChatMessage(id: "u_a1", isUser: true, text: "整理 Atlas", timestamp: "上周"),
                ChatMessage(id: "m_a1", isUser: false, text: "Atlas 方案正文", timestamp: "上周")
            ],
            isArchived: true
        )
        let hostJSON = Data(#"{"serverId":"srv_arch_mac","name":"Mac","platform":"macOS","osKind":"MACOS","listenAddr":"127.0.0.1","port":8787,"endpoints":["http://127.0.0.1:8787"],"tailscaleEndpoints":[]}"#.utf8)
        let hostInfo = try JSONDecoder().decode(WireHostInfo.self, from: hostJSON)
        let settingsJSON = Data(#"{"defaultWorkspaceIsolation":"LOCAL","defaultProjectsRootPath":"~/Workspace","worktreeLocationMode":"PROJECT_ADJACENT","defaultBranchPrefix":"feat/","autoInitGitOnCreate":true,"autoPullBeforeWorktree":false}"#.utf8)
        let settings = try JSONDecoder().decode(WireExecutionSettings.self, from: settingsJSON)
        store.applyRemoteSnapshot(
            WireWorkspaceSnapshot(
                rev: 10,
                stateHash: "h10",
                hostInfo: hostInfo,
                projects: [],
                sessions: [WireChatSession(domain: regular), WireChatSession(domain: archived)],
                bots: [],
                botConversations: [],
                scheduledTasks: [],
                providerSubscriptions: [],
                modelCatalog: [],
                quota: store.state.quota,
                connectedHosts: [],
                settings: settings
            )
        )

        store.selectSession(regular.id)
        store.setPendingInChatSearch(sessionId: archived.id, query: "atlas")
        store.selectSession(archived.id, allowArchived: true)
        XCTAssertEqual(store.state.activeSessionId, archived.id)
        XCTAssertTrue(store.activeSession()?.isArchived ?? false)
        XCTAssertNil(store.consumePendingInChatSearchQuery(forSessionId: regular.id))
        XCTAssertEqual(store.consumePendingInChatSearchQuery(forSessionId: archived.id), "atlas")

        // Delta updating another session must NOT jump away from explicitly viewed archived session.
        var updatedRegular = regular
        updatedRegular.messages.append(ChatMessage(id: "m_r2", isUser: false, text: "新进展", timestamp: "10:05"))
        store.applyRemoteDelta(WireDeltaPatch(rev: 11, kind: "sessionUpsert", session: WireChatSession(domain: updatedRegular)))
        XCTAssertEqual(store.state.activeSessionId, archived.id)
        XCTAssertTrue(store.activeSession()?.isArchived ?? false)

        // Full snapshot refresh must also preserve explicitly viewed archived session as read-only.
        store.applyRemoteSnapshot(
            WireWorkspaceSnapshot(
                rev: 12,
                stateHash: "h12",
                hostInfo: hostInfo,
                projects: [],
                sessions: [WireChatSession(domain: updatedRegular), WireChatSession(domain: archived)],
                bots: [],
                botConversations: [],
                scheduledTasks: [],
                providerSubscriptions: [],
                modelCatalog: [],
                quota: store.state.quota,
                connectedHosts: [],
                settings: settings
            )
        )
        XCTAssertEqual(store.state.activeSessionId, archived.id)
        XCTAssertTrue(store.activeSession()?.isArchived ?? false)

        // Archived session must reject send and regenerate.
        XCTAssertFalse(store.sendChatMessage("写入归档", targetSessionId: archived.id))
        XCTAssertFalse(store.canRegenerateAssistantMessage(archived, assistantMessageId: "m_a1"))
        XCTAssertFalse(store.regenerateAssistantMessage(archived.id, assistantMessageId: "m_a1"))

        XCTAssertEqual(store.rootStandaloneSession()?.id, regular.id)
        XCTAssertFalse(store.toggleSessionArchived(archived.id))
        XCTAssertEqual(store.activeSession()?.id, archived.id)
        XCTAssertEqual(store.rootStandaloneSession()?.id, archived.id)

        store.selectSession(regular.id)
        XCTAssertTrue(store.toggleSessionArchived(archived.id))
        store.selectSession(archived.id, allowArchived: true)
        var restored = archived
        restored.isArchived = false
        store.applyRemoteDelta(WireDeltaPatch(rev: 13, kind: "sessionUpsert", session: WireChatSession(domain: restored)))
        XCTAssertEqual(store.activeSession()?.id, archived.id)
        XCTAssertEqual(store.rootStandaloneSession()?.id, archived.id)
    }

    @MainActor
    func testRegenerateGuardsFullCopyWithCodeSnippetAndOfflineDraftPreservation() {
        let store = AppStore(inMemory: true)
        let orphan = ChatSession(
            id: "sess_mac_orphan",
            title: "Orphan",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Claude Sonnet 4.6",
            updatedAt: "刚刚",
            messages: [ChatMessage(id: "a_only", isUser: false, text: "keep me", timestamp: "刚刚")],
            providerName: "Claude",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        let attOnly = ChatSession(
            id: "sess_mac_att",
            title: "AttOnly",
            projectId: nil,
            groupLabel: "今天",
            modelName: "Claude Sonnet 4.6",
            updatedAt: "刚刚",
            messages: [
                ChatMessage(
                    id: "u_att",
                    isUser: true,
                    text: "",
                    timestamp: "刚刚",
                    attachments: [ComposerAttachment(id: "att1", kind: .IMAGE, name: "ui.png")]
                ),
                ChatMessage(id: "a_att", isUser: false, text: "old reply", timestamp: "刚刚")
            ],
            providerName: "Claude",
            reasoningEffort: .HIGH,
            permission: .AUTO_EDIT,
            fastMode: false,
            planMode: false,
            multiAgentMode: false
        )
        XCTAssertFalse(store.canRegenerateAssistantMessage(orphan, assistantMessageId: "a_only"))
        XCTAssertTrue(store.canRegenerateAssistantMessage(attOnly, assistantMessageId: "a_att"))

        // Full copy must include fenced codeSnippet for both text+snippet and snippet-only messages.
        let combined = ChatMessage(
            id: "m_code_1",
            isUser: false,
            text: "说明文字",
            timestamp: "刚刚",
            codeSnippet: "let x = 1",
            codeLanguage: "swift"
        )
        XCTAssertEqual(AppStore.fullCopyText(for: combined), "说明文字\n\n```swift\nlet x = 1\n```")
        let snippetOnly = ChatMessage(
            id: "m_code_2",
            isUser: false,
            text: "   ",
            timestamp: "刚刚",
            codeSnippet: "fn main() {}",
            codeLanguage: "rust"
        )
        XCTAssertEqual(AppStore.fullCopyText(for: snippetOnly), "```rust\nfn main() {}\n```")

        // Offline production-like store (liveDaemonURL set while disconnected) must preserve drafts & attachments.
        let offlineStore = AppStore(inMemory: true, liveDaemonURL: URL(string: "ws://127.0.0.1:1/ws"))
        let sid = offlineStore.state.activeSessionId
        let att = ComposerAttachment(id: "att_off", kind: .IMAGE, name: "draft.png")
        offlineStore.updateComposerDraftText(sessionId: sid, viewingProjId: nil, text: "离线保留草稿")
        offlineStore.updateComposerAttachments(sessionId: sid, viewingProjId: nil, attachments: [att])
        XCTAssertFalse(offlineStore.sendChatMessage("离线保留草稿", attachments: [att], targetSessionId: sid))
        let sessAfter = offlineStore.state.sessions.first(where: { $0.id == sid })
        XCTAssertEqual(sessAfter?.draftText, "离线保留草稿")
        XCTAssertEqual(sessAfter?.stagedAttachments.count, 1)
        var queued = attOnly
        queued.queuedPrompts = [BotQueuedPrompt(id: "queued", text: "下一条", createdAt: "刚刚")]
        offlineStore.state.sessions.append(queued)
        XCTAssertFalse(offlineStore.removeSessionQueuedPrompt(sessionId: queued.id, promptId: "queued"))
        XCTAssertFalse(offlineStore.promoteSessionQueuedPromptToSteer(sessionId: queued.id, promptId: "queued"))
        XCTAssertFalse(offlineStore.editAndResendUserMessage(queued.id, userMessageId: queued.messages[0].id, newText: "重发"))
        XCTAssertEqual(offlineStore.state.sessions.first { $0.id == queued.id }, queued)
    }

    func testEmbeddedTailscaleStatusPayloadDecodesCleanly() throws {
        let json = Data(#"""
        {
            "enabled": true,
            "running": true,
            "backendState": "Running",
            "selfIp": "100.64.22.33",
            "dnsName": "milo-mac.tail99.ts.net",
            "endpoints": ["ws://100.64.22.33:8787/ws"]
        }
        """#.utf8)
        let decoded = try JSONDecoder().decode(MiloDaemonClient.EmbeddedTailscaleStatusPayload.self, from: json)
        XCTAssertTrue(decoded.enabled)
        XCTAssertTrue(decoded.running)
        XCTAssertEqual(decoded.selfIp, "100.64.22.33")
        XCTAssertEqual(decoded.dnsName, "milo-mac.tail99.ts.net")
        XCTAssertEqual(decoded.endpoints, ["ws://100.64.22.33:8787/ws"])
        XCTAssertEqual(decoded.authUrl, "")
    }

    @MainActor
    func testScrollToBottomButtonIsHorizontallyCentered() {
        let normalBounds = CGRect(x: 0, y: 0, width: 800, height: 600)
        let frame = MiloVirtualScrollContainerNSView.scrollToBottomButtonFrame(in: normalBounds)
        XCTAssertEqual(frame.width, 34, accuracy: 0.001)
        XCTAssertEqual(frame.height, 34, accuracy: 0.001)
        XCTAssertEqual(frame.midX, normalBounds.midX, accuracy: 0.5, "Scroll-to-bottom button must be horizontally centered")
        XCTAssertEqual(frame.origin.y, 600 - 16 - 34, accuracy: 0.001)

        let narrowBounds = CGRect(x: 0, y: 0, width: 40, height: 200)
        let narrowFrame = MiloVirtualScrollContainerNSView.scrollToBottomButtonFrame(in: narrowBounds)
        XCTAssertEqual(narrowFrame.origin.x, 8, accuracy: 0.001, "Narrow bounds should respect minimum leading inset")
    }

    @MainActor
    func testMacStreamingScrollNeverTrapsUserAndZeroMisalignmentOnLinksAndChunkSplit() throws {
        let store = AppStore(inMemory: true)
        store.setThemeMode(.DARK)
        let session = store.createSession(projectId: nil, title: "Streaming Scroll & Layout Regression")

        var seedMessages: [[String: Any]] = (0..<12).map { i in
            let isUser = (i % 2 == 0)
            return [
                "id": "hist_\(i)",
                "isUser": isUser,
                "text": isUser
                    ? "历史问题 #\(i)：请检查流式滚动死区与虚拟行高度同步。"
                    : "### 历史回答 #\(i)\n- 已验证离屏缓存与视口边界。\n- 保持 120Hz 帧预算与零重叠排版。\n\n| 列1 | 列2 | 列3 | 列4 | 列5 |\n| --- | --- | --- | --- | --- |\n| A | B | C | D | E |",
                "timestamp": "10:\(String(format: "%02d", i))",
                "providerName": "Antigravity",
                "modelName": "Gemini Carbon"
            ]
        }
        seedMessages.append([
            "id": "u_live",
            "isUser": true,
            "text": "开始输出带文件链接与多段代码的长回复",
            "timestamp": "10:20"
        ])
        seedMessages.append([
            "id": "a_live",
            "isUser": false,
            "text": "参考 [MiloVirtualizedScrollView.swift](file:///tmp/MiloVirtualizedScrollView.swift)",
            "thinkingText": String(repeating: "正在检查流式布局与滚动锚点一致性…\n", count: 8),
            "timestamp": "10:20",
            "providerName": "Antigravity",
            "modelName": "Gemini Carbon"
        ])

        func applyPatch(_ dict: [String: Any]) throws {
            let data = try JSONSerialization.data(withJSONObject: dict)
            store.applyRemoteDelta(try JSONDecoder().decode(WireDeltaPatch.self, from: data))
        }

        try applyPatch([
            "rev": 1001,
            "kind": "session",
            "session": [
                "id": session.id,
                "title": session.title,
                "providerName": "Antigravity",
                "modelName": "Gemini Carbon",
                "reasoningEffort": "HIGH",
                "isRunning": true,
                "activeMessageId": "a_live",
                "messages": seedMessages
            ]
        ])
        store.selectSession(session.id)

        let palette = MiloPalette.forDark(true)
        let host = NSHostingView(
            rootView: MiloRootView(store: store)
                .frame(width: 1180, height: 720)
                .environment(\.miloPalette, palette)
                .preferredColorScheme(.dark)
        )
        host.frame = NSRect(x: 0, y: 0, width: 1180, height: 720)
        let win = NSWindow(
            contentRect: NSRect(x: -10_000, y: -10_000, width: 1180, height: 720),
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

        func findVirtualDoc(in view: NSView) -> MiloVirtualDocumentNSView? {
            if let doc = view as? MiloVirtualDocumentNSView { return doc }
            for sub in view.subviews {
                if let found = findVirtualDoc(in: sub) { return found }
            }
            return nil
        }

        func pump(_ sec: TimeInterval = 0.06) {
            host.layoutSubtreeIfNeeded()
            let end = Date().addingTimeInterval(sec)
            while Date() < end {
                RunLoop.main.run(until: Date().addingTimeInterval(0.012))
                host.layoutSubtreeIfNeeded()
            }
        }

        func assertNoMountedFrameDriftOrOverlap(_ contextLabel: String) throws {
            let doc = try XCTUnwrap(findVirtualDoc(in: host))
            let mounted = doc.debugMountedRowFrames
            let metrics = doc.debugMetricFrames
            XCTAssertFalse(mounted.isEmpty, "\(contextLabel): expected mounted live rows")
            for (rid, actual) in mounted {
                let expected = try XCTUnwrap(metrics[rid], "\(contextLabel): mounted row \(rid) missing from metrics")
                XCTAssertLessThanOrEqual(
                    abs(actual.minY - expected.minY),
                    0.5,
                    "\(contextLabel): row \(rid) minY drift actual=\(actual) expected=\(expected)"
                )
                XCTAssertLessThanOrEqual(
                    abs(actual.height - expected.height),
                    0.5,
                    "\(contextLabel): row \(rid) height drift actual=\(actual) expected=\(expected)"
                )
            }
            let sortedFrames = mounted.sorted { $0.value.minY < $1.value.minY }
            for i in 1..<sortedFrames.count {
                let prev = sortedFrames[i - 1]
                let curr = sortedFrames[i]
                XCTAssertLessThanOrEqual(
                    prev.value.maxY,
                    curr.value.minY + 0.5,
                    "\(contextLabel): overlapping mounted rows \(prev.key) (\(prev.value)) and \(curr.key) (\(curr.value))"
                )
            }
        }

        pump(0.18)
        let docView = try XCTUnwrap(findVirtualDoc(in: host))
        let scrollView = try XCTUnwrap(docView.enclosingScrollView)
        let clipView = scrollView.contentView

        let initialTailHeight = try XCTUnwrap(docView.debugMountedRowFrames["a_live"]?.height)
        let startMaxY = max(0, docView.frame.height - clipView.bounds.height)
        XCTAssertGreaterThan(startMaxY, 200)
        XCTAssertLessThanOrEqual(abs(clipView.bounds.origin.y - startMaxY), 2.0)

        let userUpY = startMaxY - 24.0
        clipView.scroll(to: NSPoint(x: 0, y: userUpY))
        scrollView.reflectScrolledClipView(clipView)
        pump(0.03)
        XCTAssertTrue(
            docView.debugIsUserScrolledAwayFromBottom,
            "A 24pt upward scroll inside the 64pt zone must immediately detach from streaming auto-pin"
        )

        var revSeq = 1002
        for chunkIdx in 0..<10 {
            revSeq += 1
            let chunkText = " — 补充说明第 \(chunkIdx + 1) 段：详见 [MarkdownContentView.swift](file:///tmp/MarkdownContentView.swift) 与 https://docs.swift.org/guide 验证 `sizeThatFits` 同步刷新。\n\n"
                + (0..<6).map { line in "- 流式条目 \(chunkIdx).\(line)：确保 `NSHostingView` 精确重算高度。" }.joined(separator: "\n")
                + "\n\n"
            try applyPatch([
                "rev": revSeq,
                "kind": "messageChunk",
                "sessionId": session.id,
                "messageId": "a_live",
                "textAppend": chunkText
            ])
            pump(0.025)
            XCTAssertEqual(
                clipView.bounds.origin.y,
                userUpY,
                accuracy: 1.0,
                "Streaming chunk \(chunkIdx) must NOT yank user scroll position back to bottom"
            )
            try assertNoMountedFrameDriftOrOverlap("Streaming chunk \(chunkIdx)")
        }

        let grownTailHeight = try XCTUnwrap(docView.debugMountedRowFrames["a_live"]?.height)
        XCTAssertGreaterThan(
            grownTailHeight,
            initialTailHeight + 900,
            "Link-bearing streaming tail row must accurately expand height across fast-path chunks"
        )

        let midStreamMaxY = max(0, docView.frame.height - clipView.bounds.height)
        let preFinishY = max(0, midStreamMaxY - 140.0)
        clipView.scroll(to: NSPoint(x: 0, y: preFinishY))
        scrollView.reflectScrolledClipView(clipView)
        pump(0.03)
        let detachedLowerHalfY = max(0, preFinishY - 10.0)
        clipView.scroll(to: NSPoint(x: 0, y: detachedLowerHalfY))
        scrollView.reflectScrolledClipView(clipView)
        pump(0.03)
        XCTAssertTrue(docView.debugIsUserScrolledAwayFromBottom)

        let finalSessionSnap = try XCTUnwrap(store.state.sessions.first(where: { $0.id == session.id }))
        let finalMessagesWire: [[String: Any]] = finalSessionSnap.messages.map { m in
            var d: [String: Any] = [
                "id": m.id,
                "isUser": m.isUser,
                "text": m.text,
                "timestamp": m.timestamp
            ]
            if let th = m.thinkingText { d["thinkingText"] = th }
            if let pn = m.providerName { d["providerName"] = pn }
            if let mn = m.modelName { d["modelName"] = mn }
            return d
        }
        revSeq += 1
        try applyPatch([
            "rev": revSeq,
            "kind": "session",
            "session": [
                "id": session.id,
                "title": session.title,
                "providerName": "Antigravity",
                "modelName": "Gemini Carbon",
                "reasoningEffort": "HIGH",
                "isRunning": false,
                "messages": finalMessagesWire
            ]
        ])
        pump(0.08)

        XCTAssertGreaterThan(docView.debugRowCount, seedMessages.count, "Completed long reply must split into multiple virtual chunks")
        try assertNoMountedFrameDriftOrOverlap("Post-completion chunk split while scrolled in lower half")

        var sweepY = clipView.bounds.origin.y
        for step in 0..<12 {
            sweepY = max(0, sweepY - 180)
            clipView.scroll(to: NSPoint(x: 0, y: sweepY))
            scrollView.reflectScrolledClipView(clipView)
            host.layoutSubtreeIfNeeded()
            if !docView.debugMountedRowFrames.isEmpty {
                try assertNoMountedFrameDriftOrOverlap("Upward sweep step \(step)")
            }
        }
        pump(0.32)
        try assertNoMountedFrameDriftOrOverlap("Post-sweep settled state")

        let endMaxY = max(0, docView.frame.height - clipView.bounds.height)
        clipView.scroll(to: NSPoint(x: 0, y: endMaxY))
        scrollView.reflectScrolledClipView(clipView)
        pump(0.05)
        XCTAssertFalse(
            docView.debugIsUserScrolledAwayFromBottom,
            "Scrolling downward to the bottom must re-enable bottom auto-follow"
        )
    }

    // MARK: - Code Review Security & Protocol Regression Gates (P0/P1/P2)

    @MainActor
    private func makeSecurityReviewSnapshot(
        store: AppStore,
        rev: UInt64,
        stateHash: String,
        serverId: String,
        hostName: String = "Milo Host",
        connectedHosts: [WireConnectedHost] = [],
        bots: [BotContact] = [],
        botConversations: [BotConversation] = []
    ) throws -> WireWorkspaceSnapshot {
        let hostDict: [String: Any] = [
            "serverId": serverId,
            "name": hostName,
            "platform": "macOS",
            "osKind": "MACOS",
            "listenAddr": "127.0.0.1",
            "port": 8787,
            "endpoints": ["http://127.0.0.1:8787"],
            "tailscaleEndpoints": []
        ]
        let hostData = try JSONSerialization.data(withJSONObject: hostDict)
        let hostInfo = try JSONDecoder().decode(WireHostInfo.self, from: hostData)
        let settingsJSON = Data(#"{"defaultWorkspaceIsolation":"LOCAL","defaultProjectsRootPath":"~/Workspace","worktreeLocationMode":"PROJECT_ADJACENT","defaultBranchPrefix":"feat/","autoInitGitOnCreate":true,"autoPullBeforeWorktree":false}"#.utf8)
        let settings = try JSONDecoder().decode(WireExecutionSettings.self, from: settingsJSON)
        return WireWorkspaceSnapshot(
            rev: rev,
            stateHash: stateHash,
            hostInfo: hostInfo,
            projects: [],
            sessions: [],
            bots: bots.map { WireBotContact(domain: $0) },
            botConversations: botConversations.map { WireBotConversation(domain: $0) },
            scheduledTasks: [],
            providerSubscriptions: [],
            modelCatalog: [],
            quota: store.state.quota,
            connectedHosts: connectedHosts,
            settings: settings
        )
    }

    func testPreE2EEIncomingFrameGateAndSendTransientRPCFailClosed() throws {
        let client = MiloDaemonClient()
        defer { client.invalidate() }

        struct EventCounts: Sendable {
            var snapshots: Int = 0
            var deltas: Int = 0
            var notifies: Int = 0
        }
        let counts = OSAllocatedUnfairLock(initialState: EventCounts())
        client.configure(
            onSnapshot: { _ in counts.withLock { $0.snapshots += 1 } },
            onDelta: { _ in counts.withLock { $0.deltas += 1 } },
            onDeltaBatch: { batch in counts.withLock { $0.deltas += batch.count } },
            onNotify: { _ in counts.withLock { $0.notifies += 1 } },
            onConnectionChanged: { _, _ in },
            seedProvider: { nil }
        )

        // 1. Pre-E2EE direct WebSocket: reject rogue unencrypted sync.snapshot, sync.delta, sync.delta_batch, notify, and wrong-ID rpc.result
        client.debugConfigureForUnitTesting(
            connected: false,
            e2eeRequired: true,
            expectedHostPubKey: nil,
            pendingUpgradeReqID: "rpc_1",
            nkV2: false,
            activeWSURL: URL(string: "ws://192.168.1.50:8787/ws")!,
            recordTransientOutboxOnly: true
        )

        let rogueFrames = [
            #"{"type":"sync.snapshot","ok":true,"snapshot":{"rev":9,"stateHash":"rogue"}}"#,
            #"{"type":"sync.delta","delta":{"rev":2,"kind":"deletedSession","deletedSessionId":"s1"}}"#,
            #"{"type":"sync.delta_batch","deltas":[{"rev":2,"kind":"deletedSession","deletedSessionId":"s1"}]}"#,
            #"{"type":"notify","notify":{"kind":"info","title":"MITM","body":"spoof"}}"#,
            #"{"id":"rpc_999","type":"rpc.result","ok":true}"#
        ]
        for frame in rogueFrames {
            client.handleIncomingPayload(Data(frame.utf8))
        }
        XCTAssertEqual(client.debugPreE2EERejectedFrameCount, rogueFrames.count)
        XCTAssertFalse(client.isConnected)
        let afterDirectRogue = counts.withLock { $0 }
        XCTAssertEqual(afterDirectRogue.snapshots, 0)
        XCTAssertEqual(afterDirectRogue.deltas, 0)
        XCTAssertEqual(afterDirectRogue.notifies, 0)

        // Matching pending e2ee.upgrade rpc.result ID IS permitted through the pre-E2EE gate.
        client.handleIncomingPayload(Data(#"{"id":"rpc_1","type":"rpc.result","ok":true}"#.utf8))
        XCTAssertEqual(client.debugPreE2EERejectedFrameCount, rogueFrames.count)

        // 2. Pre-E2EE Relay WebSocket: reject rogue unencrypted sync.snapshot before relay.ready + nk-v2 setup
        client.debugConfigureForUnitTesting(
            connected: false,
            e2eeRequired: true,
            nkV2: false,
            relayMode: true,
            activeWSURL: URL(string: "wss://relay.milo.dev/v1/relay/client?serverId=srv_1")!,
            recordTransientOutboxOnly: true
        )
        client.handleIncomingPayload(Data(#"{"type":"sync.snapshot","ok":true}"#.utf8))
        XCTAssertEqual(client.debugPreE2EERejectedFrameCount, 1)
        XCTAssertFalse(client.isConnected)

        // 3. e2ee.upgrade response validation must fail-closed if MITM strips serverNonce or mismatches pinnedPubKey
        let hostPubB64 = Curve25519.KeyAgreement.PrivateKey().publicKey.rawRepresentation.base64EncodedString()
        let otherPubB64 = Curve25519.KeyAgreement.PrivateKey().publicKey.rawRepresentation.base64EncodedString()
        XCTAssertNil(
            MiloDaemonClient.validateE2EEUpgradeFields(
                protocolName: "nk-v2",
                hostPubKey: hostPubB64,
                serverId: "srv_host",
                serverNonce: nil,
                pinnedPubKey: hostPubB64,
                requireNonEmptyServerNonce: true
            ),
            "Stripped nil serverNonce must fail closed"
        )
        XCTAssertNil(
            MiloDaemonClient.validateE2EEUpgradeFields(
                protocolName: "nk-v2",
                hostPubKey: hostPubB64,
                serverId: "srv_host",
                serverNonce: "   ",
                pinnedPubKey: hostPubB64,
                requireNonEmptyServerNonce: true
            ),
            "Whitespace serverNonce must fail closed"
        )
        XCTAssertNil(
            MiloDaemonClient.validateE2EEUpgradeFields(
                protocolName: "nk-v2",
                hostPubKey: otherPubB64,
                serverId: "srv_host",
                serverNonce: "srv_nonce_ok",
                pinnedPubKey: hostPubB64,
                requireNonEmptyServerNonce: true
            ),
            "Mismatched hostPubKey must fail closed"
        )
        XCTAssertNotNil(
            MiloDaemonClient.validateE2EEUpgradeFields(
                protocolName: "nk-v2",
                hostPubKey: hostPubB64,
                serverId: "srv_host",
                serverNonce: "srv_nonce_ok",
                pinnedPubKey: hostPubB64,
                requireNonEmptyServerNonce: true
            )
        )

        // 4. sendTransientRPC must drop plaintext before E2EE is established, and seal e2ee2 / relay.msg2 after upgrade
        struct TransientPayload: Encodable, Sendable {
            let sessionId: String
            let action: String
        }
        client.debugConfigureForUnitTesting(
            connected: false,
            e2eeRequired: true,
            nkV2: false,
            activeWSURL: URL(string: "ws://127.0.0.1:8787/ws")!,
            recordTransientOutboxOnly: true
        )
        client.sendTransientRPC(method: "browser.takeover.input", params: TransientPayload(sessionId: "bs_1", action: "move"))
        XCTAssertTrue(
            client.debugFlushSendQueueAndDrainTransientOutbox().isEmpty,
            "sendTransientRPC must drop plaintext when e2eeRequired is true and E2EE keys are not installed"
        )

        client.debugConfigureForUnitTesting(
            connected: true,
            e2eeRequired: false,
            expectedHostPubKey: hostPubB64,
            nkV2: false,
            activeWSURL: URL(string: "ws://127.0.0.1:18787/ws")!,
            recordTransientOutboxOnly: true
        )
        client.sendTransientRPC(method: "browser.takeover.input", params: TransientPayload(sessionId: "bs_1", action: "move"))
        XCTAssertTrue(
            client.debugFlushSendQueueAndDrainTransientOutbox().isEmpty,
            "sendTransientRPC must drop plaintext when expectedHostPubKey is pinned and E2EE keys are not installed"
        )

        let c2sKey = Data(repeating: 0x41, count: 32)
        let s2cKey = Data(repeating: 0x52, count: 32)
        client.debugConfigureForUnitTesting(
            connected: true,
            e2eeRequired: true,
            nkV2: true,
            c2sKey: c2sKey,
            s2cKey: s2cKey,
            relayMode: false,
            activeWSURL: URL(string: "ws://192.168.1.50:8787/ws")!,
            recordTransientOutboxOnly: true
        )
        client.sendTransientRPC(method: "browser.takeover.input", params: TransientPayload(sessionId: "bs_1", action: "click"))
        let directFrames = client.debugFlushSendQueueAndDrainTransientOutbox()
        XCTAssertEqual(directFrames.count, 1)
        let directBox = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(directFrames[0].utf8)) as? [String: String])
        let directCipher = try XCTUnwrap(directBox["e2ee2"].flatMap { Data(base64Encoded: $0) })
        var verifyMax: UInt64 = 0
        var verifyBitmap: UInt64 = 0
        let directPlain = try XCTUnwrap(
            NativeComputeKernel.openSessionCounter(key: c2sKey, direction: 1, maxSeq: &verifyMax, bitmap: &verifyBitmap, packet: directCipher)
        )
        let directPlainStr = try XCTUnwrap(String(data: directPlain, encoding: .utf8))
        XCTAssertTrue(directPlainStr.contains("browser.takeover.input"))

        // 5. Relay v2 outgoing & incoming relay.msg2 framing
        let relayCliPub = Curve25519.KeyAgreement.PrivateKey().publicKey.rawRepresentation
        client.debugConfigureForUnitTesting(
            connected: true,
            e2eeRequired: true,
            nkV2: true,
            c2sKey: c2sKey,
            s2cKey: s2cKey,
            relayMode: true,
            relayClientPub: relayCliPub,
            activeWSURL: URL(string: "wss://relay.milo.dev/v1/relay/client?serverId=srv_host")!,
            recordTransientOutboxOnly: true
        )
        client.sendTransientRPC(method: "browser.takeover.input", params: TransientPayload(sessionId: "bs_relay", action: "scroll"))
        let relayOutFrames = client.debugFlushSendQueueAndDrainTransientOutbox()
        XCTAssertEqual(relayOutFrames.count, 1)
        let relayOutObj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(relayOutFrames[0].utf8)) as? [String: String])
        XCTAssertEqual(relayOutObj["type"], "relay.msg2")
        let relayOutPkt = try XCTUnwrap(relayOutObj["payload"].flatMap { Data(base64Encoded: $0) })
        XCTAssertEqual(Data(relayOutPkt.prefix(32)), relayCliPub)
        var relayVerifyMax: UInt64 = 0
        var relayVerifyBitmap: UInt64 = 0
        let relayOutPlain = try XCTUnwrap(
            NativeComputeKernel.openSessionCounter(
                key: c2sKey,
                direction: 1,
                maxSeq: &relayVerifyMax,
                bitmap: &relayVerifyBitmap,
                packet: Data(relayOutPkt.dropFirst(32))
            )
        )
        XCTAssertTrue((String(data: relayOutPlain, encoding: .utf8) ?? "").contains("bs_relay"))

        let incomingPlain = Data(#"{"type":"sync.delta","delta":{"rev":1,"kind":"deletedProject","deletedProjectId":"p_1"}}"#.utf8)
        let incomingS2CPkt = try XCTUnwrap(
            NativeComputeKernel.sealSessionCounter(key: s2cKey, direction: 2, seq: 1, plaintext: incomingPlain)
        )
        let incomingRelayFrame = #"{"type":"relay.msg2","payload":"\#(incomingS2CPkt.base64EncodedString())"}"#
        client.handleIncomingPayload(Data(incomingRelayFrame.utf8))
        XCTAssertEqual(counts.withLock { $0.deltas }, 1)
    }

    func testBearerTokenPortScopingRelaySuppressionAndPersistentClientIdentityKey() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("milo_sec_token_test_\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        try "local_loopback_secret_8787\n".write(
            to: tempDir.appendingPathComponent("local_auth_token"),
            atomically: true,
            encoding: .utf8
        )

        let client = MiloDaemonClient()
        defer { client.invalidate() }
        client.setLocalDataDir(tempDir)
        client.setLocalSupervisedPort(8787)

        // 1. Local local_auth_token must ONLY attach to supervised loopback port 8787 (never custom SSH forwarded port 18787)
        XCTAssertEqual(
            client.effectiveBearerToken(for: URL(string: "http://127.0.0.1:8787/v1/health")!),
            "local_loopback_secret_8787"
        )
        XCTAssertEqual(
            client.effectiveBearerToken(for: URL(string: "ws://localhost:8787/ws")!),
            "local_loopback_secret_8787"
        )
        XCTAssertNil(
            client.effectiveBearerToken(for: URL(string: "http://127.0.0.1:18787/v1/health")!),
            "Must never leak local_auth_token to custom SSH port-forward 127.0.0.1:18787"
        )
        XCTAssertNil(
            client.effectiveBearerToken(for: URL(string: "ws://127.0.0.1:18787/ws")!),
            "Must never leak local_auth_token to custom loopback WS port"
        )

        // When expectedHostPubKey is pinned for a remote tunnel on loopback, never use Mac's own local_auth_token
        client.setExpectedHostPubKey("pinned_remote_host_pk")
        XCTAssertNil(client.effectiveBearerToken(for: URL(string: "http://127.0.0.1:8787/v1/health")!))
        client.setExpectedHostPubKey(nil)

        // 2. Device authToken must NEVER be sent in cleartext over non-loopback http:// or ws://, nor to Relay endpoints
        client.setAuthToken("device_tok_sensitive")
        XCTAssertNil(
            client.effectiveBearerToken(for: URL(string: "http://192.168.1.40:8787/v1/pair/offer")!),
            "Must suppress Authorization: Bearer on cleartext LAN HTTP"
        )
        XCTAssertNil(
            client.effectiveBearerToken(for: URL(string: "ws://100.90.10.2:8787/ws")!),
            "Must suppress Authorization: Bearer on cleartext Tailscale WS"
        )
        let relayWS = URL(string: "wss://relay.milo.dev/v1/relay/client?serverId=srv_remote")!
        XCTAssertTrue(MiloDaemonClient.isRelayWSURL(relayWS))
        XCTAssertFalse(MiloDaemonClient.canUseDirectHTTPTransport(relayWS))
        XCTAssertNil(
            client.effectiveBearerToken(for: relayWS),
            "Must suppress Authorization: Bearer on Relay WebSocket URL"
        )
        client.debugConfigureForUnitTesting(activeWSURL: relayWS)
        XCTAssertNil(
            client.effectiveBearerToken(for: URL(string: "https://relay.milo.dev/v1/pair/offer")!),
            "Must suppress Authorization: Bearer on HTTP base derived from an active Relay WS URL"
        )

        // Direct TLS tunnel (non-Relay wss:// / https://) IS allowed to attach Bearer token
        let tunnelWS = URL(string: "wss://tunnel.example.com/ws")!
        client.debugConfigureForUnitTesting(activeWSURL: tunnelWS)
        XCTAssertEqual(client.effectiveBearerToken(for: tunnelWS), "device_tok_sensitive")
        XCTAssertEqual(
            client.effectiveBearerToken(for: URL(string: "https://tunnel.example.com/v1/attachments/att_1")!),
            "device_tok_sensitive"
        )

        // 3. Relay URL conversion & wall-clock-seeded counter
        let convertedRelay = try XCTUnwrap(
            MiloDaemonClient.buildRelayClientWSURL(rawRelayURL: "https://relay.milo.dev/v1/relay/host", serverId: "srv_abc")
        )
        XCTAssertEqual(convertedRelay.absoluteString, "wss://relay.milo.dev/v1/relay/client?serverId=srv_abc")
        XCTAssertTrue(MiloDaemonClient.isRelayWSURL(convertedRelay))
        XCTAssertEqual(
            AppStore.normalizeWSURL(from: "https://relay.milo.dev/v1/relay/host")?.absoluteString,
            "wss://relay.milo.dev/v1/relay/client"
        )
        XCTAssertGreaterThan(MiloDaemonClient.wallClockSeededSendSeq(), UInt64(1_700_000_000_000) << 16)

        // 4. Persistent X25519 client identity keypair & 0600 permissions
        let pub1 = client.clientIdentityPublicKeyBase64()
        let pub1Bytes = try XCTUnwrap(Data(base64Encoded: pub1))
        XCTAssertEqual(pub1Bytes.count, 32)
        let devId1 = client.loadOrCreateClientDeviceId()
        XCTAssertTrue(devId1.hasPrefix("mac_"))

        let keyFile = tempDir.appendingPathComponent("client_x25519.key")
        let keyAttrs = try FileManager.default.attributesOfItem(atPath: keyFile.path)
        let keyMode = (keyAttrs[.posixPermissions] as? NSNumber)?.intValue ?? 0
        XCTAssertEqual(keyMode & 0o777, 0o600, "Persisted client X25519 private key file must enforce 0600 permissions")

        let client2 = MiloDaemonClient()
        defer { client2.invalidate() }
        client2.setLocalDataDir(tempDir)
        XCTAssertEqual(
            client2.clientIdentityPublicKeyBase64(),
            pub1,
            "Client X25519 identity keypair must persist across MiloDaemonClient instances"
        )
        XCTAssertEqual(client2.loadOrCreateClientDeviceId(), devId1)
    }

    @MainActor
    func testDeleteBotBubblesMessageSeqAndMultiHostDevicesAndWatermarksIsolation() throws {
        let store = AppStore(inMemory: true)
        defer { store.daemonClient.invalidate() }

        let bot = BotContact(
            id: "bot_chief",
            name: "首席幕僚长",
            roleTag: "统筹",
            category: "核心",
            model: "Gemini 3.1 Pro",
            avatarColor: "#EA580C",
            avatarGlyph: "首",
            isStarred: true,
            statusText: "在线",
            handle: "@chief",
            hostId: "srv_local",
            providerName: "Antigravity",
            fallbackModel: "Claude 4.6 Sonnet",
            effort: .HIGH,
            permission: .APPROVAL,
            roleKind: .DISPATCHER,
            workspacePath: "/tmp",
            runState: .IDLE,
            skills: [],
            memories: [],
            avatarStyle: .KITSUNE_FOX,
            soulPrompt: "",
            memoryMarkdown: ""
        )
        let b1 = BotChatBubble(id: "b_1", isFromUser: true, text: "First", timestamp: "10:00", deliveryStatus: .READ, createdAtMs: 1000)
        let b2 = BotChatBubble(id: "b_2", isFromUser: false, text: "Second", timestamp: "10:01", deliveryStatus: .REPLIED, createdAtMs: 2000)
        let b3 = BotChatBubble(id: "b_3", isFromUser: false, text: "Third", timestamp: "10:02", deliveryStatus: .REPLIED, createdAtMs: 3000)
        var seededConv = BotConversation(
            botId: bot.id,
            unreadCount: 1,
            lastTime: "10:02",
            messages: [b1, b2, b3],
            id: "bconv_chief_main",
            title: bot.name,
            kind: .DIRECT,
            memberBotIds: [bot.id],
            hostId: "srv_local",
            readSeq: 3,
            lastReadBubbleId: ""
        )
        seededConv.messageSeq = 10

        let localConnectedHost = try JSONDecoder().decode(
            WireConnectedHost.self,
            from: Data(#"{"id":"srv_local","name":"My MacBook","platform":"macOS","statusLabel":"本机","isCurrent":true,"osKind":"MACOS"}"#.utf8)
        )
        store.selectDockItem(SeedData.coreChatId)
        store.applyRemoteSnapshot(
            try makeSecurityReviewSnapshot(
                store: store,
                rev: 1,
                stateHash: "hash_local_1",
                serverId: "srv_local",
                hostName: "My MacBook",
                connectedHosts: [localConnectedHost],
                bots: [bot],
                botConversations: [seededConv]
            )
        )

        // 1. Offline deleteBotBubbles increments messageSeq once (10 -> 11)
        store.daemonClient.debugConfigureForUnitTesting(connected: false)
        XCTAssertEqual(store.deleteBotBubbles("bconv_chief_main", bubbleIds: ["b_1"]), 1)
        XCTAssertEqual(store.state.botConversations.first { $0.id == "bconv_chief_main" }?.messageSeq, 11)

        // Connected deleteBotBubbles MUST NOT increment messageSeq locally (daemon UpsertBotConversation owns the bump)
        store.daemonClient.debugConfigureForUnitTesting(connected: true)
        XCTAssertEqual(store.deleteBotBubbles("bconv_chief_main", bubbleIds: ["b_2"]), 1)
        XCTAssertEqual(
            store.state.botConversations.first { $0.id == "bconv_chief_main" }?.messageSeq,
            11,
            "deleteBotBubbles must not increment messageSeq locally when connected to daemonClient"
        )
        store.daemonClient.debugConfigureForUnitTesting(connected: false)

        // 2. Saved remote hostDevices (both token-paired and SSH/manual endpoint-only) must survive connectedHosts deltas
        let remotePaired = store.addHostDevice(
            name: "Linux Workstation",
            endpoint: "ws://10.0.0.21:8787/ws",
            osKind: .LINUX,
            authToken: "tok_linux",
            hostPubKey: "pk_linux",
            autoConnect: false,
            serverId: "srv_linux"
        )
        let remoteSSH = store.addHostDevice(
            name: "SSH Tunnel Server",
            endpoint: "ws://127.0.0.1:18787/ws",
            osKind: .LINUX,
            authToken: nil,
            autoConnect: false,
            serverId: "srv_ssh"
        )
        XCTAssertEqual(remotePaired.id, "srv_linux")
        XCTAssertEqual(remoteSSH.id, "srv_ssh")

        XCTAssertTrue(store.selectHostDevice("srv_local"))
        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "connectedHosts", connectedHosts: [localConnectedHost]))
        XCTAssertEqual(
            Set(store.state.connectedDevices.map(\.id)),
            ["srv_local", "srv_linux", "srv_ssh"],
            "Local connectedHosts delta must preserve all saved remote hostDevices"
        )

        // Mark bconv_chief_main as read on srv_local (records watermark b_3 under srv_local)
        store.openBotConversation("bconv_chief_main")
        XCTAssertEqual(store.botReadWatermarks["bconv_chief_main"]?.lastReadBubbleId, "b_3")

        // Switch to remote host srv_linux: remote connectedHosts delta must NOT wipe saved devices,
        // and remote bconv_chief_main with identical conversationId/bubbleId must NOT inherit srv_local's read watermark!
        store.selectDockItem(SeedData.coreChatId)
        XCTAssertTrue(store.selectHostDevice("srv_linux"))
        let remoteConnectedHost = try JSONDecoder().decode(
            WireConnectedHost.self,
            from: Data(#"{"id":"srv_linux","name":"Linux Workstation","platform":"Linux","statusLabel":"在线","isCurrent":true,"osKind":"LINUX"}"#.utf8)
        )
        var remoteBot = bot
        remoteBot.hostId = "srv_linux"
        let remoteConv = BotConversation(
            botId: remoteBot.id,
            unreadCount: 1,
            lastTime: "10:05",
            messages: [b3],
            id: "bconv_chief_main",
            title: remoteBot.name,
            kind: .DIRECT,
            memberBotIds: [remoteBot.id],
            hostId: "srv_linux",
            readSeq: 3,
            lastReadBubbleId: ""
        )
        store.applyRemoteSnapshot(
            try makeSecurityReviewSnapshot(
                store: store,
                rev: 1,
                stateHash: "hash_remote_1",
                serverId: "srv_linux",
                hostName: "Linux Workstation",
                connectedHosts: [remoteConnectedHost],
                bots: [remoteBot],
                botConversations: [remoteConv]
            )
        )
        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "connectedHosts", connectedHosts: [remoteConnectedHost]))
        XCTAssertEqual(
            Set(store.state.connectedDevices.map(\.id)),
            ["srv_local", "srv_linux", "srv_ssh"],
            "Remote connectedHosts delta must never wipe locally saved hostDevices"
        )
        XCTAssertNil(
            store.botReadWatermarks["bconv_chief_main"],
            "botReadWatermarks must be isolated per host serverId"
        )
        XCTAssertEqual(
            store.state.botConversations.first { $0.id == "bconv_chief_main" }?.unreadCount,
            1,
            "Unread conversation on remote host must not be suppressed by local host's watermark"
        )
    }

    @MainActor
    func testHelloStateHashResyncValidationAndSecureDaemonLogPermissions() throws {
        // 1. HelloParams includes stateHash only when lastRev > 0 and stateHash is non-empty
        let h0 = MiloDaemonClient.buildHelloParams(lastRev: 0, lastStateHash: "sha256_abc")
        XCTAssertEqual(h0.lastRev, 0)
        XCTAssertNil(h0.stateHash)

        let hEmpty = MiloDaemonClient.buildHelloParams(lastRev: 7, lastStateHash: "   ")
        XCTAssertEqual(hEmpty.lastRev, 7)
        XCTAssertNil(hEmpty.stateHash)

        let hValid = MiloDaemonClient.buildHelloParams(lastRev: 7, lastStateHash: "sha256_state_7")
        XCTAssertEqual(hValid.lastRev, 7)
        XCTAssertEqual(hValid.stateHash, "sha256_state_7")

        // 2. sync.snapshot updates client.currentLastStateHash and stop() resets it
        let store = AppStore(inMemory: true)
        defer { store.daemonClient.invalidate() }
        let client = MiloDaemonClient()
        defer { client.invalidate() }
        let snap = try makeSecurityReviewSnapshot(
            store: store,
            rev: 14,
            stateHash: "sha256_snap_14",
            serverId: "srv_test_hash"
        )
        struct SnapEnvelope: Encodable {
            let type: String = "sync.snapshot"
            let ok: Bool = true
            let snapshot: WireWorkspaceSnapshot
        }
        client.handleDecodedEnvelope(rawData: try JSONEncoder().encode(SnapEnvelope(snapshot: snap)))
        XCTAssertEqual(client.currentLastStateHash, "sha256_snap_14")
        client.stop()
        XCTAssertEqual(client.currentLastStateHash, "")

        // 3. triggerSnapshotResync response validator rejects ok:false and malformed responses
        XCTAssertFalse(MiloDaemonClient.isValidResyncHelloResponse(Data(#"{"type":"rpc.result","ok":false,"error":"busy"}"#.utf8)))
        XCTAssertFalse(MiloDaemonClient.isValidResyncHelloResponse(Data(#"{"type":"sync.snapshot","ok":false}"#.utf8)))
        XCTAssertFalse(MiloDaemonClient.isValidResyncHelloResponse(Data(#"{}"#.utf8)))
        XCTAssertFalse(MiloDaemonClient.isValidResyncHelloResponse(Data("not-json".utf8)))
        XCTAssertTrue(MiloDaemonClient.isValidResyncHelloResponse(Data(#"{"type":"sync.snapshot","ok":true}"#.utf8)))
        XCTAssertTrue(MiloDaemonClient.isValidResyncHelloResponse(Data(#"{"type":"sync.delta_batch","ok":true}"#.utf8)))

        // 4. MiloDaemonSupervisor enforces 0700 on ~/.milo dir and 0600 on milod.log (tightening permissive existing modes too)
        let tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("milo_sup_perm_\(UUID().uuidString)", isDirectory: true)
        let logDir = tempRoot.appendingPathComponent(".milo", isDirectory: true)
        try FileManager.default.createDirectory(at: logDir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o755])
        let preLog = logDir.appendingPathComponent("milod.log")
        _ = FileManager.default.createFile(atPath: preLog.path, contents: Data("old".utf8), attributes: [.posixPermissions: 0o644])
        defer { try? FileManager.default.removeItem(at: tempRoot) }

        let preparedLog = MiloDaemonSupervisor.prepareSecureDaemonLogFile(in: logDir)
        XCTAssertEqual(preparedLog.path, preLog.path)
        let dirMode = ((try FileManager.default.attributesOfItem(atPath: logDir.path))[.posixPermissions] as? NSNumber)?.intValue ?? 0
        let fileMode = ((try FileManager.default.attributesOfItem(atPath: preparedLog.path))[.posixPermissions] as? NSNumber)?.intValue ?? 0
        XCTAssertEqual(dirMode & 0o777, 0o700, "Daemon state/log directory must enforce 0700 permissions")
        XCTAssertEqual(fileMode & 0o777, 0o600, "milod.log must enforce 0600 permissions")
    }

    @MainActor
    func testExternalURLSchemeValidationAndNoRawWorkspaceOpenGate() throws {
        XCTAssertEqual(
            MiloSafeExternalURL.validatedWebURL("https://login.tailscale.com/a/12345")?.absoluteString,
            "https://login.tailscale.com/a/12345"
        )
        XCTAssertEqual(
            MiloSafeExternalURL.validatedWebURL("  HTTP://127.0.0.1:8787/preview  ")?.scheme?.lowercased(),
            "http"
        )

        let forbiddenURLs = [
            "",
            "   ",
            "file:///System/Applications/Calculator.app",
            "javascript:alert(1)",
            "applescript://com.apple.scripteditor?action=new",
            "ssh://attacker.example.com",
            "milo://pair#offer=abc",
            "data:text/html,<script>alert(1)</script>",
            "about:blank",
            "https:///missing-host",
            "http://"
        ]
        for bad in forbiddenURLs {
            XCTAssertNil(
                MiloSafeExternalURL.validatedWebURL(bad),
                "MiloSafeExternalURL must reject non-http/https or hostless URL: \(bad)"
            )
        }

        let pkgRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let auditedViews = [
            "Sources/MiloCore/Views/Bot/BotWorkspaceView.swift",
            "Sources/MiloCore/Views/Modals/SettingsModalView.swift",
            "Sources/MiloCore/Views/Modals/ProvidersUsageSettingsView.swift"
        ]
        for relPath in auditedViews {
            let fileURL = pkgRoot.appendingPathComponent(relPath)
            let src = try String(contentsOf: fileURL, encoding: .utf8)
            XCTAssertFalse(
                src.contains("NSWorkspace.shared.open("),
                "\(relPath) must route external browser launches through MiloSafeExternalURL.open instead of raw NSWorkspace.shared.open"
            )
            XCTAssertTrue(
                src.contains("MiloSafeExternalURL.open("),
                "\(relPath) must validate external URLs via MiloSafeExternalURL.open"
            )
        }
    }
}
