import Foundation
@testable import MiloCore
import XCTest

final class BotUnreadAndDraftRegressionTests: XCTestCase {

    @MainActor
    private func makeSnapshot(
        store: AppStore,
        rev: UInt64,
        sessions: [ChatSession] = [],
        bots: [BotContact] = [],
        botConversations: [BotConversation] = []
    ) throws -> WireWorkspaceSnapshot {
        let hostJSON = Data(#"{"serverId":"srv_mac_test","name":"Test Mac","platform":"macOS","osKind":"MACOS","listenAddr":"127.0.0.1","port":8787,"endpoints":["http://127.0.0.1:8787"],"tailscaleEndpoints":[]}"#.utf8)
        let hostInfo = try JSONDecoder().decode(WireHostInfo.self, from: hostJSON)
        let settingsJSON = Data(#"{"defaultWorkspaceIsolation":"LOCAL","defaultProjectsRootPath":"~/Workspace","worktreeLocationMode":"PROJECT_ADJACENT","defaultBranchPrefix":"feat/","autoInitGitOnCreate":true,"autoPullBeforeWorktree":false}"#.utf8)
        let settings = try JSONDecoder().decode(WireExecutionSettings.self, from: settingsJSON)
        return WireWorkspaceSnapshot(
            rev: rev,
            stateHash: "hash_\(rev)",
            hostInfo: hostInfo,
            projects: [],
            sessions: sessions.map { WireChatSession(domain: $0) },
            bots: bots.map { WireBotContact(domain: $0) },
            botConversations: botConversations.map { WireBotConversation(domain: $0) },
            scheduledTasks: [],
            providerSubscriptions: [],
            modelCatalog: [],
            quota: store.state.quota,
            connectedHosts: [],
            settings: settings
        )
    }

    @MainActor
    private func makeDirectBot(id: String = "bot_colab") -> BotContact {
        BotContact(
            id: id,
            name: "colab抢机专员",
            roleTag: "算力抢机",
            category: "运维",
            model: "Gemini 4 Neon",
            avatarColor: "#EA580C",
            avatarGlyph: "C",
            isStarred: false,
            statusText: "空闲",
            handle: "@colab",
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
    }

    @MainActor
    func testOpenBotAndSelectBotDockClearsUnreadAndReconnectNeverResurrects() throws {
        let store = AppStore(inMemory: true)
        let bot = makeDirectBot()
        let convId = "bconv_mac_reconnect"
        let bubbleUser = BotChatBubble(id: "u1", isFromUser: true, text: "开始", timestamp: "10:00", deliveryStatus: .READ, createdAtMs: 1000)
        let bubbleDone = BotChatBubble(id: "a1", isFromUser: false, text: "已完成抢机，拿到 A100。", timestamp: "10:01", deliveryStatus: .REPLIED, createdAtMs: 2000)
        let conv = BotConversation(
            botId: bot.id,
            unreadCount: 1,
            lastTime: "10:01",
            messages: [bubbleUser, bubbleDone],
            id: convId,
            title: bot.name,
            kind: .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            readSeq: 2,
            lastReadBubbleId: ""
        )

        store.selectDockItem(SeedData.coreChatId)
        store.applyRemoteSnapshot(try makeSnapshot(store: store, rev: 1, bots: [bot], botConversations: [conv]))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)

        // Open bot conversation -> clears unread immediately.
        store.openBotConversation(convId)
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0)

        // Switch away to Chat dock, then receive a stale reconnect snapshot carrying unreadCount=1 for the same bubble.
        store.selectDockItem(SeedData.coreChatId)
        store.applyRemoteSnapshot(try makeSnapshot(store: store, rev: 2, bots: [bot], botConversations: [conv]))
        XCTAssertEqual(
            store.state.botConversations.first { $0.id == convId }?.unreadCount,
            0,
            "Stale reconnect snapshot must NEVER resurrect read bot unread count"
        )

        // Genuine NEW completed reply while backgrounded MUST show unreadCount=1.
        var nextConv = conv
        nextConv.readSeq = 5
        nextConv.lastReadBubbleId = "a1"
        nextConv.unreadCount = 1
        nextConv.messages.append(
            BotChatBubble(id: "a2_new", isFromUser: false, text: "第二轮结论已出。", timestamp: "10:05", deliveryStatus: .REPLIED, createdAtMs: 5000)
        )
        store.applyRemoteDelta(WireDeltaPatch(rev: 3, kind: "botConvUpsert", botConv: WireBotConversation(domain: nextConv)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)

        // Switching back to Bot dock with activeBotConversationId already set clears unread on that visible conversation.
        store.selectDockItem(SeedData.coreBotId)
        XCTAssertEqual(
            store.state.botConversations.first { $0.id == convId }?.unreadCount,
            0,
            "Selecting Bot dock must clear unread on the already-active visible bot conversation"
        )
    }

    @MainActor
    func testReplyingPlaceholderDoesNotSwallowFutureCompletionUnread() throws {
        let store = AppStore(inMemory: true)
        let bot = makeDirectBot()
        let convId = "bconv_mac_replying"
        let u1 = BotChatBubble(id: "u1", isFromUser: true, text: "跑测试", timestamp: "11:00", deliveryStatus: .READ, createdAtMs: 1000)
        let streaming = BotChatBubble(id: "a_stream", isFromUser: false, text: "", timestamp: "11:00", deliveryStatus: .REPLYING, createdAtMs: 2000)
        let conv = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "11:00",
            messages: [u1, streaming],
            id: convId,
            title: bot.name,
            kind: .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            runState: .RUNNING,
            readSeq: 1
        )
        store.applyRemoteSnapshot(try makeSnapshot(store: store, rev: 1, bots: [bot], botConversations: [conv]))
        store.openBotConversation(convId)
        store.selectDockItem(SeedData.coreChatId)

        var doneConv = conv
        doneConv.unreadCount = 1
        doneConv.readSeq = 2
        doneConv.runState = .IDLE
        doneConv.messages[1].text = "测试全部通过。"
        doneConv.messages[1].deliveryStatus = .REPLIED
        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "botConvUpsert", botConv: WireBotConversation(domain: doneConv)))
        XCTAssertEqual(
            store.state.botConversations.first { $0.id == convId }?.unreadCount,
            1,
            "Finalized reply after REPLYING placeholder must still show unread when user is away"
        )
    }

    @MainActor
    func testZombieDraftNeverResurrectsAfterDeletionAndWireCodecStripsDrafts() throws {
        let store = AppStore(inMemory: true)
        let bot = makeDirectBot()
        let convId = "bconv_mac_draft"
        let sessId = "sess_mac_draft"

        let cleanConv = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "12:00",
            messages: [],
            id: convId,
            title: bot.name,
            kind: .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            topics: [BotGroupTopic(id: "tp_1", title: "主频道", messages: [], draftText: "")],
            draftText: "",
            sideChats: [BotSideChat(id: "sc_1", title: "旁聊", messages: [], draftText: "")]
        )
        let cleanSess = ChatSession(
            id: sessId,
            title: "主对话",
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
        store.applyRemoteSnapshot(try makeSnapshot(store: store, rev: 1, sessions: [cleanSess], bots: [bot], botConversations: [cleanConv]))

        // Build raw wire payloads that STILL contain stale remote draftText (simulating an old daemon before restart).
        let staleWireConv = try JSONDecoder().decode(
            WireBotConversation.self,
            from: Data(#"{"id":"bconv_mac_draft","botId":"bot_colab","title":"colab抢机专员","kind":"DIRECT","hostId":"srv_mac_test","draftText":"怎么又显示中断","topics":[{"id":"tp_1","title":"主频道","messages":[],"draftText":"僵尸话题草稿","hasUnread":false}],"sideChats":[{"id":"sc_1","title":"旁聊","messages":[],"draftText":"僵尸旁聊草稿","hasUnread":false}]}"#.utf8)
        )
        let staleWireSess = try JSONDecoder().decode(
            WireChatSession.self,
            from: Data(#"{"id":"sess_mac_draft","title":"主对话","groupLabel":"今天","modelName":"Gemini 4 Neon","updatedAt":"刚刚","draftText":"僵尸会话草稿"}"#.utf8)
        )

        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "botConvUpsert", session: staleWireSess, botConv: staleWireConv))
        let afterConv = try XCTUnwrap(store.state.botConversations.first { $0.id == convId })
        XCTAssertEqual(afterConv.draftText, "", "Deleted local bot draft must never be overwritten by stale remote draftText")
        XCTAssertEqual(afterConv.topics.first?.draftText, "")
        XCTAssertEqual(afterConv.sideChats.first?.draftText, "")
        XCTAssertEqual(store.state.sessions.first { $0.id == sessId }?.draftText, "")

        // Meanwhile, active local unsent drafts ARE preserved across deltas, and wire encoding strips them to "".
        store.updateBotConversationDraft(convId, draft: "正在输入中的本地草稿")
        store.selectSession(sessId)
        store.updateComposerDraftText(sessionId: sessId, viewingProjId: nil, text: "正在输入中的会话草稿")
        store.applyRemoteDelta(WireDeltaPatch(rev: 3, kind: "botConvUpsert", session: staleWireSess, botConv: staleWireConv))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.draftText, "正在输入中的本地草稿")
        XCTAssertEqual(store.state.sessions.first { $0.id == sessId }?.draftText, "正在输入中的会话草稿")

        let encodedConv = WireBotConversation(domain: try XCTUnwrap(store.state.botConversations.first { $0.id == convId }))
        XCTAssertEqual(encodedConv.draftText, "", "WireBotConversation must strip local draftText before sending to daemon")
        var sessWithDraft = cleanSess
        sessWithDraft.draftText = "本地输入"
        XCTAssertEqual(WireChatSession(domain: sessWithDraft).draftText, "", "WireChatSession must strip local draftText before sending to daemon")
    }

    @MainActor
    func testReturningFromBackgroundProfileSettingsMiniProgramClearsUnreadAndStaysZero() throws {
        let store = AppStore(inMemory: true)
        let bot = makeDirectBot()
        let convId = "bconv_mac_lifecycle"
        let u1 = BotChatBubble(id: "u1", isFromUser: true, text: "帮我查日志", timestamp: "10:00", deliveryStatus: .READ, createdAtMs: 1000)
        var conv = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "10:00",
            messages: [u1],
            id: convId,
            title: bot.name,
            kind: .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            readSeq: 1,
            lastReadBubbleId: "u1"
        )
        store.applyRemoteSnapshot(try makeSnapshot(store: store, rev: 1, bots: [bot], botConversations: [conv]))
        store.openBotConversation(convId)

        // 1. App loses focus -> reply arrives -> unreadCount = 1 -> app regains focus -> unread cleared immediately
        store.setAppActive(false)
        conv.messages.append(BotChatBubble(id: "a1", isFromUser: false, text: "后台回复 1", timestamp: "10:01", deliveryStatus: .REPLIED, createdAtMs: 2000))
        conv.unreadCount = 1
        conv.readSeq = 2
        conv.lastReadBubbleId = "u1"
        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "botConvUpsert", botConv: WireBotConversation(domain: conv)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)

        store.setAppActive(true)
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0, "Activating window while viewing Bot chat must clear unread")

        // 2. Open BotProfile -> reply arrives -> backToBotChat() clears unread
        store.openBotProfile(bot.id)
        conv.messages.append(BotChatBubble(id: "a2", isFromUser: false, text: "资料页回复 2", timestamp: "10:02", deliveryStatus: .REPLIED, createdAtMs: 3000))
        conv.unreadCount = 1
        conv.readSeq = 3
        conv.lastReadBubbleId = "a1"
        store.applyRemoteDelta(WireDeltaPatch(rev: 3, kind: "botConvUpsert", botConv: WireBotConversation(domain: conv)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)

        store.backToBotChat()
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0, "Returning from BotProfile to Bot chat must clear unread")

        // 3. Open Settings -> reply arrives -> closeSettings() clears unread
        store.openSettings()
        conv.messages.append(BotChatBubble(id: "a3", isFromUser: false, text: "设置页回复 3", timestamp: "10:03", deliveryStatus: .REPLIED, createdAtMs: 4000))
        conv.unreadCount = 1
        conv.readSeq = 4
        conv.lastReadBubbleId = "a2"
        store.applyRemoteDelta(WireDeltaPatch(rev: 4, kind: "botConvUpsert", botConv: WireBotConversation(domain: conv)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)

        store.closeSettings()
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0, "Closing Settings over Bot chat must clear unread")

        // 4. Open MiniProgram -> reply arrives -> closeMiniProgram() clears unread
        let mp = MiniProgramItem(
            id: "mp_test",
            name: "测试小工具",
            category: "工具",
            summary: "test",
            icon: .BOT,
            accentColor: "#0F8A68"
        )
        store.openMiniProgram(mp)
        conv.messages.append(BotChatBubble(id: "a4", isFromUser: false, text: "小程序回复 4", timestamp: "10:04", deliveryStatus: .REPLIED, createdAtMs: 5000))
        conv.unreadCount = 1
        conv.readSeq = 5
        conv.lastReadBubbleId = "a3"
        store.applyRemoteDelta(WireDeltaPatch(rev: 5, kind: "botConvUpsert", botConv: WireBotConversation(domain: conv)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)

        store.closeMiniProgram()
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0, "Closing MiniProgram over Bot chat must clear unread")

        // Switch away to Chat dock -> Bot unread must stay 0
        store.selectDockItem(SeedData.coreChatId)
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0)
    }

    @MainActor
    func testForegroundReadKeepsPendingMarkReadUntilServerConfirmsZeroAndHonorsLaterRemoteUnread() throws {
        let store = AppStore(inMemory: true)
        let bot = makeDirectBot()
        let convId = "bconv_mac_pending_ack"
        var conv = BotConversation(
            botId: bot.id,
            unreadCount: 0,
            lastTime: "11:00",
            messages: [
                BotChatBubble(id: "u1", isFromUser: true, text: "你好", timestamp: "11:00", deliveryStatus: .READ, createdAtMs: 1000)
            ],
            id: convId,
            title: bot.name,
            kind: .DIRECT,
            memberBotIds: [bot.id],
            hostId: bot.hostId,
            readSeq: 10,
            lastReadBubbleId: "u1"
        )
        store.applyRemoteSnapshot(try makeSnapshot(store: store, rev: 1, bots: [bot], botConversations: [conv]))
        store.openBotConversation(convId)

        // Reply arrives while actively viewing Bot chat
        conv.messages.append(BotChatBubble(id: "a1", isFromUser: false, text: "实时回复", timestamp: "11:01", deliveryStatus: .REPLIED, createdAtMs: 2000))
        conv.unreadCount = 1
        conv.readSeq = 11
        conv.lastReadBubbleId = "u1"
        store.applyRemoteDelta(WireDeltaPatch(rev: 2, kind: "botConvUpsert", botConv: WireBotConversation(domain: conv)))

        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0)
        XCTAssertEqual(
            store.botReadWatermarks[convId]?.pendingMarkRead,
            true,
            "pendingMarkRead must NOT be cleared in the same call before daemon confirms unreadCount == 0"
        )

        // User switches away before daemon ACK arrives
        store.selectDockItem(SeedData.coreChatId)

        // Stale in-flight delta with bumped readSeq & empty lastReadBubbleId arrives before ACK -> must stay 0!
        var staleInFlight = conv
        staleInFlight.unreadCount = 1
        staleInFlight.readSeq = 12
        staleInFlight.lastReadBubbleId = ""
        store.applyRemoteDelta(WireDeltaPatch(rev: 3, kind: "botConvUpsert", botConv: WireBotConversation(domain: staleInFlight)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0)
        XCTAssertEqual(store.botReadWatermarks[convId]?.pendingMarkRead, true)

        // Daemon ACK confirms unreadCount == 0
        var ack = staleInFlight
        ack.unreadCount = 0
        ack.readSeq = 13
        ack.lastReadBubbleId = "a1"
        store.applyRemoteDelta(WireDeltaPatch(rev: 4, kind: "botConvUpsert", botConv: WireBotConversation(domain: ack)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 0)
        XCTAssertEqual(store.botReadWatermarks[convId]?.pendingMarkRead, false)
        XCTAssertEqual(store.botReadWatermarks[convId]?.seenReadSeq, 13)

        // Later explicit remote mark-unread from another device IS honored
        var remoteUnread = ack
        remoteUnread.unreadCount = 1
        remoteUnread.readSeq = 14
        remoteUnread.lastReadBubbleId = ""
        store.applyRemoteDelta(WireDeltaPatch(rev: 5, kind: "botConvUpsert", botConv: WireBotConversation(domain: remoteUnread)))
        XCTAssertEqual(store.state.botConversations.first { $0.id == convId }?.unreadCount, 1)
    }
}
