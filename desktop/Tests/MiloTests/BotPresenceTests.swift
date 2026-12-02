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
}
