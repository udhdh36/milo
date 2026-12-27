import AppKit
import SwiftUI
import XCTest
@testable import MiloCore

final class BotPresenceTests: XCTestCase {

    func testWireBotPresenceAndLegacyDecodingCompatibility() throws {
        // 1. Legacy JSON without thinkingText/activityLabel/reactions/replyRhythm/liveStatusText decodes cleanly
        let legacyBubbleJSON = #"{"id":"b1","isFromUser":false,"text":"hello","timestamp":"刚刚","deliveryStatus":"REPLIED","processSteps":[],"isProcessExpanded":false,"isContextResetMarker":false,"attachments":[],"createdAtMs":1000}"#
        let decodedLegacy = try JSONDecoder().decode(BotChatBubble.self, from: Data(legacyBubbleJSON.utf8))
        XCTAssertEqual(decodedLegacy.id, "b1")
        XCTAssertNil(decodedLegacy.thinkingText)
        XCTAssertNil(decodedLegacy.activityLabel)
        XCTAssertTrue(decodedLegacy.reactions.isEmpty)

        // 2. WireBotChatBubble round-trip with thinking, activity, reactions, and READ status
        let bubble = BotChatBubble(
            id: "ba_1",
            isFromUser: false,
            text: "",
            timestamp: "刚刚",
            speakerBotId: "bot_1",
            deliveryStatus: .REPLYING,
            thinkingText: "先检查状态同步",
            activityLabel: "正在翻看 engine.go…",
            reactions: [
                BotBubbleReaction(emoji: "👀", actorId: "bot_1", isFromUser: false, createdAtMs: 100),
                BotBubbleReaction(emoji: "👍", actorId: "user", isFromUser: true, createdAtMs: 200)
            ]
        )
        let wireData = try JSONEncoder().encode(WireBotChatBubble(domain: bubble))
        let roundTripped = try JSONDecoder().decode(WireBotChatBubble.self, from: wireData).toDomain()
        XCTAssertEqual(roundTripped.thinkingText, "先检查状态同步")
        XCTAssertEqual(roundTripped.activityLabel, "正在翻看 engine.go…")
        XCTAssertEqual(roundTripped.reactions.count, 2)
        XCTAssertEqual(roundTripped.reactions[0].emoji, "👀")
        XCTAssertTrue(roundTripped.reactions[1].isFromUser)

        // 3. WireBotConversation round-trips liveEmoji, liveAction, liveEye
        let conv = BotConversation(
            botId: "bot_1",
            unreadCount: 0,
            lastTime: "刚刚",
            messages: [bubble],
            id: "bconv_expr",
            title: "搭档",
            kind: .DIRECT,
            memberBotIds: ["bot_1"],
            hostId: "host_1",
            runState: .RUNNING,
            liveStatusText: "正在运行测试验证…",
            liveEmoji: "🧪",
            liveAction: "test_lab_check",
            liveEye: "skeptic_slant"
        )
        let convData = try JSONEncoder().encode(WireBotConversation(domain: conv))
        let decodedConv = try JSONDecoder().decode(WireBotConversation.self, from: convData).toDomain()
        XCTAssertEqual(decodedConv.liveStatusText, "正在运行测试验证…")
        XCTAssertEqual(decodedConv.liveEmoji, "🧪")
        XCTAssertEqual(decodedConv.liveAction, "test_lab_check")
        XCTAssertEqual(decodedConv.liveEye, "skeptic_slant")

        // 4. Unknown BotDeliveryStatus falls back safely to .REPLIED
        let unknownStatusJSON = #""FUTURE_STATUS""#
        let parsedStatus = try JSONDecoder().decode(BotDeliveryStatus.self, from: Data(unknownStatusJSON.utf8))
        XCTAssertEqual(parsedStatus, .REPLIED)
    }

    @MainActor
    func testBotReactionsReplyRhythmAndThinkingPreview() {
        let store = AppStore(inMemory: true)
        guard let conv = store.state.botConversations.first(where: { $0.kind == .DIRECT }),
              let bot = store.botById(conv.botId) else {
            XCTFail("Expected seed direct bot conversation")
            return
        }

        XCTAssertTrue(store.setBotReplyRhythm(bot.id, rhythm: .NATURAL))
        XCTAssertEqual(store.botById(bot.id)?.replyRhythm, .NATURAL)

        store.setBotAutoUpdateMemory(bot.id, enabled: true)
        let targetBubble = store.activeBotMessages(conv).last(where: { !$0.isFromUser && !$0.text.isEmpty })!
        XCTAssertTrue(store.toggleBotBubbleReaction(conv.id, bubbleId: targetBubble.id, emoji: "👍"))

        let updatedConv = store.state.botConversations.first { $0.id == conv.id }!
        let updatedBubble = store.activeBotMessages(updatedConv).first { $0.id == targetBubble.id }!
        XCTAssertTrue(updatedBubble.reactions.contains(where: { $0.isFromUser && $0.emoji == "👍" }))
        XCTAssertTrue(store.botById(bot.id)!.memoryMarkdown.contains("正向反馈（👍）"))

        // Second toggle removes it cleanly
        XCTAssertTrue(store.toggleBotBubbleReaction(conv.id, bubbleId: targetBubble.id, emoji: "👍"))
        let afterToggle = store.state.botConversations.first { $0.id == conv.id }!
        let bubbleAfter = store.activeBotMessages(afterToggle).first { $0.id == targetBubble.id }!
        XCTAssertFalse(bubbleAfter.reactions.contains(where: { $0.isFromUser && $0.emoji == "👍" }))

        // Avatar moods render cleanly inside an installed SwiftUI view host (0 runtime warnings)
        for mood in BotAvatarMood.allCases {
            let host = NSHostingView(
                rootView: BotAvatarView(style: bot.avatarStyle, color: bot.avatarColor, size: 32, mood: mood)
                    .environment(\.miloPalette, MiloPalette.forDark(true))
            )
            host.frame = NSRect(x: 0, y: 0, width: 32, height: 32)
            host.layoutSubtreeIfNeeded()
            XCTAssertEqual(host.frame.width, 32)
        }

        // Verify all 54 kinetic mascot actions and 10 vector eye styles produce finite, bounded, silky poses
        XCTAssertEqual(BotAvatarAction.allCases.count, 54)
        XCTAssertEqual(BotAvatarEyeStyle.allCases.count, 10)
        for action in BotAvatarAction.allCases {
            XCTAssertFalse(action.labelZh.isEmpty)
            XCTAssertEqual(BotAvatarAction.fromWireKey(action.wireKey), action)
            for frac in [0.0, 0.25, 0.5, 0.75, 1.0] {
                let pose = BotAvatarMotionEngine.evaluate(action: action, tSec: action.naturalCycleSec * frac)
                XCTAssertTrue(pose.bodyDx.isFinite && pose.bodyDy.isFinite)
                XCTAssertTrue(pose.bodyScaleX > 0.7 && pose.bodyScaleX < 1.35)
                XCTAssertTrue(pose.bodyScaleY > 0.7 && pose.bodyScaleY < 1.35)
                XCTAssertTrue(abs(pose.bodyRotDeg) <= 22.0)
            }
        }
        for eye in BotAvatarEyeStyle.allCases {
            XCTAssertEqual(BotAvatarEyeStyle.fromWireKey(eye.wireKey), eye)
        }
        let composedPose = BotAvatarMotionEngine.evaluate(action: .happyNod, tSec: 0.3, eyeOverride: .gentleComfort)
        XCTAssertEqual(composedPose.eyeStyle, .gentleComfort)

        let errAfter = BotAvatarMotionEngine.resolveCompletionAfterglow(lastAction: .typingGroove, lastEye: nil, failedOrInterrupted: true)
        XCTAssertEqual(errAfter.action, .facepalmSigh)
        XCTAssertEqual(errAfter.eye, .chevronSqueeze)
        let warmAfter = BotAvatarMotionEngine.resolveCompletionAfterglow(lastAction: .comfortSway, lastEye: .gentleComfort, failedOrInterrupted: false)
        XCTAssertEqual(warmAfter.action, .comfortSway)
        XCTAssertEqual(warmAfter.eye, .gentleComfort)

        XCTAssertEqual(BotAvatarMotionEngine.resolveMood(isRunning: true, isWaiting: false, liveStatusText: "正在翻看 engine.go…", activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: true), .reading)
        XCTAssertEqual(BotAvatarMotionEngine.resolveMood(isRunning: true, isWaiting: false, liveStatusText: "正在执行命令…", activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: true), .command)
        XCTAssertEqual(BotAvatarMotionEngine.resolveMood(isRunning: true, isWaiting: false, liveStatusText: "正在查资料…", activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: true), .browsing)
        XCTAssertEqual(BotAvatarMotionEngine.resolveMood(isRunning: true, isWaiting: false, liveStatusText: "正在运行测试验证…", activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: true), .testing)

        let controller = BotAvatarMotionState()
        controller.applyPhaseSeed("bot_alpha")
        controller.syncLiveExpression(action: .headShakeNo, eye: .wideSurprise)
        controller.pulseSpeechPunctuation("？")
        var t = Date()
        for _ in 0..<20 {
            t = t.addingTimeInterval(1.0 / 60.0)
            _ = controller.samplePose(at: t)
        }
        XCTAssertTrue(controller.isActivelyAnimating)
        XCTAssertEqual(controller.currentAction, .headShakeNo)
        controller.syncLiveExpression(action: nil, eye: nil)
        controller.syncMood(.idle)
        for _ in 0..<90 {
            t = t.addingTimeInterval(1.0 / 60.0)
            _ = controller.samplePose(at: t)
        }
        XCTAssertFalse(controller.isActivelyAnimating)

        // Running header status emojis: daemon liveEmoji takes priority while active, nil once idle
        XCTAssertNil(BotPresenceEmoji.resolve(runState: .IDLE, liveStatusText: "正在输入…", activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: false, liveEmoji: "💡"))
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .RUNNING, liveStatusText: "已读", activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: false), "👀")
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .RUNNING, liveStatusText: "正在输入…", activityLabel: nil, hasThinking: false, hasStreamingText: true, hasProcessSteps: false), "⌨️")
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .RUNNING, liveStatusText: "正在翻看 engine.go…", activityLabel: "正在翻看 engine.go…", hasThinking: false, hasStreamingText: false, hasProcessSteps: true), "📖")
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .RUNNING, liveStatusText: "正在执行命令…", activityLabel: "正在执行命令…", hasThinking: false, hasStreamingText: false, hasProcessSteps: true), "⚡")
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .RUNNING, liveStatusText: "正在思考…", activityLabel: nil, hasThinking: true, hasStreamingText: false, hasProcessSteps: false), "🤔")
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .APPROVAL_PAUSED, liveStatusText: nil, activityLabel: nil, hasThinking: false, hasStreamingText: false, hasProcessSteps: false), "✋")
        XCTAssertEqual(BotPresenceEmoji.resolve(runState: .RUNNING, liveStatusText: "正在输入…", activityLabel: nil, hasThinking: false, hasStreamingText: true, hasProcessSteps: false, liveEmoji: "☕"), "☕")

        // Process trace expand/collapse toggles cleanly back and forth on Bot conversations
        let targetId = targetBubble.id
        let initialExpanded = store.activeBotMessages(store.state.botConversations.first { $0.id == conv.id }!)
            .first { $0.id == targetId }!.isProcessExpanded
        store.toggleProcessExpanded(conv.id, bubbleId: targetId)
        let afterExpand = store.activeBotMessages(store.state.botConversations.first { $0.id == conv.id }!)
            .first { $0.id == targetId }!.isProcessExpanded
        XCTAssertEqual(afterExpand, !initialExpanded)
        store.toggleProcessExpanded(conv.id, bubbleId: targetId)
        let afterCollapse = store.activeBotMessages(store.state.botConversations.first { $0.id == conv.id }!)
            .first { $0.id == targetId }!.isProcessExpanded
        XCTAssertEqual(afterCollapse, initialExpanded)
    }

    @MainActor
    func testBotProactiveConfigWireRoundTripAndStoreClamping() throws {
        let store = AppStore(inMemory: true)
        let chief = try XCTUnwrap(store.botById("bot_chief"))
        XCTAssertEqual(chief.proactiveMode, .SMART)
        XCTAssertEqual(chief.proactiveDailyLimit, 2)

        XCTAssertTrue(store.updateBotProactiveConfig(
            chief.id,
            mode: .IMPORTANT_ONLY,
            dailyLimit: 99,
            scoutProvider: "Gemini",
            scoutModel: "Gemini 3.1 Flash",
            scoutEffort: .HIGH,
            scoutPermission: .AUTO_EDIT,
            scoutFastMode: true,
            quietHours: "23:00-08:00",
            focus: "关注仓库进展与开源动态"
        ))
        let updated = try XCTUnwrap(store.botById("bot_chief"))
        XCTAssertEqual(updated.proactiveMode, .IMPORTANT_ONLY)
        XCTAssertEqual(updated.proactiveDailyLimit, 12)
        XCTAssertEqual(updated.proactiveScoutProvider, "Gemini")
        XCTAssertEqual(updated.proactiveScoutModel, "Gemini 3.1 Flash")
        XCTAssertEqual(updated.proactiveScoutEffort, .HIGH)
        XCTAssertEqual(updated.proactiveScoutPermission, .AUTO_EDIT)
        XCTAssertTrue(updated.proactiveScoutFastMode)
        XCTAssertEqual(updated.proactiveQuietHours, "23:00-08:00")
        XCTAssertEqual(updated.proactiveFocus, "关注仓库进展与开源动态")

        // Clearing scoutModel back to Auto Fast clears scoutProvider too.
        XCTAssertTrue(store.updateBotProactiveConfig(chief.id, dailyLimit: 0, scoutModel: ""))
        let autoFast = try XCTUnwrap(store.botById("bot_chief"))
        XCTAssertEqual(autoFast.proactiveDailyLimit, 1)
        XCTAssertEqual(autoFast.proactiveScoutProvider, "")
        XCTAssertEqual(autoFast.proactiveScoutModel, "")

        // Wire round-trip preserves proactive focus & server telemetry fields on BotContact.
        var telemetryBot = updated
        telemetryBot.proactiveTodaySent = 3
        telemetryBot.proactiveLastSentAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        telemetryBot.proactiveLastStatus = "已发送 · 灵感火花"
        let wireBot = WireBotContact(domain: telemetryBot)
        let rawBot = try JSONEncoder().encode(wireBot)
        let decodedBot = try JSONDecoder().decode(WireBotContact.self, from: rawBot).toDomain()
        XCTAssertEqual(decodedBot.proactiveMode, .IMPORTANT_ONLY)
        XCTAssertEqual(decodedBot.proactiveDailyLimit, 12)
        XCTAssertEqual(decodedBot.proactiveScoutModel, "Gemini 3.1 Flash")
        XCTAssertEqual(decodedBot.proactiveScoutEffort, .HIGH)
        XCTAssertEqual(decodedBot.proactiveScoutPermission, .AUTO_EDIT)
        XCTAssertTrue(decodedBot.proactiveScoutFastMode)
        XCTAssertEqual(decodedBot.proactiveFocus, "关注仓库进展与开源动态")
        XCTAssertEqual(decodedBot.proactiveTodaySent, 3)
        XCTAssertEqual(decodedBot.proactiveLastStatus, "已发送 · 灵感火花")
        XCTAssertEqual(proactiveEffectiveTodaySent(count: 3, lastSentAtMs: decodedBot.proactiveLastSentAtMs), 3)
        XCTAssertEqual(proactiveEffectiveTodaySent(count: 3, lastSentAtMs: 1_000), 0)
        XCTAssertFalse(proactiveEstimatedGapLabel(dailyLimit: 8, quietHours: "22:30-08:30").isEmpty)

        let bubble = BotChatBubble(
            id: "ba_pr_test",
            isFromUser: false,
            text: "跨 Bot 发现",
            timestamp: "刚刚",
            proactiveKind: "ceo_radar"
        )
        let rawBubble = try JSONEncoder().encode(WireBotChatBubble(domain: bubble))
        let decodedBubble = try JSONDecoder().decode(WireBotChatBubble.self, from: rawBubble).toDomain()
        XCTAssertEqual(decodedBubble.proactiveKind, "ceo_radar")
        XCTAssertNotNil(localizedProactiveKindBadge(decodedBubble.proactiveKind))

        // Positive proactive update clears stale legacy muted-skip & silent parse-failure statuses.
        if let idx = store.state.bots.firstIndex(where: { $0.id == chief.id }) {
            store.state.bots[idx].proactiveLastStatus = "跳过：会话已静音"
        }
        XCTAssertTrue(store.updateBotProactiveConfig(chief.id, focus: "AI 开源与项目进展"))
        XCTAssertEqual(store.botById(chief.id)?.proactiveLastStatus, "已就绪 · 等待下次检查")

        if let idx = store.state.bots.firstIndex(where: { $0.id == chief.id }) {
            store.state.bots[idx].proactiveLastStatus = "静默：侦察结果格式无法解析"
        }
        XCTAssertTrue(store.updateBotProactiveConfig(chief.id, dailyLimit: 5))
        XCTAssertEqual(store.botById(chief.id)?.proactiveLastStatus, "已就绪 · 等待下次检查")
    }

    func testLocalizedBotCronPresetHumanizesFiveFieldCronWithoutAsterisks() {
        let zh = localizedBotCronPreset("0 5 * * * · 每日下属工作总结 (台北时间 05:00)", isEnglish: false)
        XCTAssertEqual(zh, "每天 05:00 · 每日下属工作总结 (台北时间 05:00)")
        XCTAssertFalse(zh.contains("*"))

        let en = localizedBotCronPreset("0 5 * * * · Daily Team Summary", isEnglish: true)
        XCTAssertEqual(en, "Daily 05:00 · Daily Team Summary")
        XCTAssertFalse(en.contains("*"))

        XCTAssertEqual(localizedBotCronPreset("30 9 * * 1-5", isEnglish: false), "工作日 09:30")
        XCTAssertEqual(localizedBotCronPreset("30 9 * * 1-5", isEnglish: true), "Weekdays 09:30")
        XCTAssertEqual(localizedBotCronPreset("0 */4 * * *", isEnglish: false), "每 4 小时")
        XCTAssertEqual(localizedBotCronPreset("每天 09:30 晨间简报", isEnglish: false), "每天 09:30 晨间简报")
    }

    @MainActor
    func testReplyQuoteResolvesFullProactiveAndGroupBubbleOriginalText() {
        let store = AppStore(inMemory: true)
        guard let chiefIdx = store.state.botConversations.firstIndex(where: { $0.id == "bconv_chief_main" }) else {
            XCTFail("Expected seeded bconv_chief_main")
            return
        }
        let proactiveBubble = BotChatBubble(
            id: "ba_pr_long_1",
            isFromUser: false,
            text: "主动巡检发现：网关鉴权模块在并发令牌刷新时缺少互斥保护，建议在 `TokenLimiter` 中增加单飞合并。",
            timestamp: "刚刚",
            speakerBotId: "bot_chief",
            proactiveKind: "ceo_radar"
        )
        var seededConv = store.state.botConversations[chiefIdx]
        seededConv.messages.append(proactiveBubble)
        seededConv.messageSeq += 1
        store.applyRemoteDelta(
            WireDeltaPatch(
                rev: 900,
                kind: "botConvUpsert",
                botConv: WireBotConversation(domain: seededConv)
            )
        )
        let convNow = store.state.botConversations[chiefIdx]
        XCTAssertEqual(store.findBotBubble(in: convNow, bubbleId: "ba_pr_long_1")?.text, proactiveBubble.text)

        store.sendBotConversationMessage(
            "bconv_chief_main",
            text: "按你说的单飞合并推进",
            replyQuote: BotReplyQuote(
                bubbleId: "ba_pr_long_1",
                senderName: "幕僚长",
                excerpt: "主动巡检发现…"
            )
        )
        let afterMsgs = store.state.botConversations.first { $0.id == "bconv_chief_main" }?.messages ?? []
        let lastBotReply = afterMsgs.last { !$0.isFromUser }
        XCTAssertTrue(
            lastBotReply?.text.contains("TokenLimiter") == true,
            "Expected resolved full proactive original text beyond truncated excerpt, got: \(lastBotReply?.text ?? "")"
        )

        XCTAssertFalse(isMiloVersionAtLeast("2.35.12", 2, 35, 14))
        XCTAssertTrue(isMiloVersionAtLeast("2.35.14", 2, 35, 14))
        let legacyEnvelope = store.buildLegacyRemoteRefContextEnvelope(
            userText: "直接全部改好",
            conv: store.state.botConversations.first { $0.id == "bconv_chief_main" }!,
            scopeMsgs: store.state.botConversations.first { $0.id == "bconv_chief_main" }!.messages,
            replyQuote: BotReplyQuote(bubbleId: "ba_pr_long_1", senderName: "幕僚长", excerpt: "主动巡检…")
        )
        XCTAssertTrue(legacyEnvelope.contains("TokenLimiter"))
        XCTAssertEqual(stripMiloRefContext(legacyEnvelope), "直接全部改好")
    }
}
