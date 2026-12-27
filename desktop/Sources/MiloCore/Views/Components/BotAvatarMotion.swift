import CoreGraphics
import Foundation

/// Semantic avatar states driven by live Bot chat activity, completion, reactions, and profile presence.
public enum BotAvatarMood: Equatable, Sendable, CaseIterable {
    case idle
    case aliveIdle
    case acknowledged
    case thinking
    case typing
    case waiting
    case reading
    case searching
    case coding
    case command
    case testing
    case building
    case browsing
    case dispatching
    case celebrating
    case loved
}

/// Procedural vector eye silhouettes rendered natively inside the 100×100 mascot space.
public enum BotAvatarEyeStyle: String, CaseIterable, Equatable, Sendable {
    case normal
    case happyArc
    case sparkleStar
    case chevronSqueeze
    case sleepyLine
    case heartEyes
    case wideSurprise
    case skepticSlant
    case dizzyRing
    case gentleComfort

    public var wireKey: String {
        switch self {
        case .normal: return "normal"
        case .happyArc: return "happy_arc"
        case .sparkleStar: return "sparkle_star"
        case .chevronSqueeze: return "chevron_squeeze"
        case .sleepyLine: return "sleepy_line"
        case .heartEyes: return "heart_eyes"
        case .wideSurprise: return "wide_surprise"
        case .skepticSlant: return "skeptic_slant"
        case .dizzyRing: return "dizzy_ring"
        case .gentleComfort: return "gentle_comfort"
        }
    }

    public static func fromWireKey(_ raw: String?) -> BotAvatarEyeStyle? {
        guard let raw else { return nil }
        let k = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .replacingOccurrences(of: "-", with: "_")
            .replacingOccurrences(of: " ", with: "_")
        guard !k.isEmpty else { return nil }
        switch k {
        case "normal": return .normal
        case "happy_arc", "happy", "arc", "smile": return .happyArc
        case "sparkle_star", "sparkle", "star": return .sparkleStar
        case "chevron_squeeze", "chevron", "squeeze", "wince": return .chevronSqueeze
        case "sleepy_line", "sleepy", "tired": return .sleepyLine
        case "heart_eyes", "heart", "love": return .heartEyes
        case "wide_surprise", "wide", "surprise", "alert": return .wideSurprise
        case "skeptic_slant", "skeptic", "slant", "squint": return .skepticSlant
        case "dizzy_ring", "dizzy", "shock": return .dizzyRing
        case "gentle_comfort", "gentle", "comfort", "warm": return .gentleComfort
        default: return nil
        }
    }
}

/// 54 hand-crafted, silky kinetic actions for the 50 borderless animal mascots (1:1 parity with Android).
public enum BotAvatarAction: String, CaseIterable, Equatable, Sendable {
    // A. Acknowledge & Greeting (5)
    case perkUp
    case winkGreet
    case happyNod
    case excitedHop
    case bowPolite

    // B. Thinking & Reasoning (8)
    case ponderGaze
    case eyesDartAnalyze
    case headTiltCurious
    case squintSuspicious
    case chinSway
    case deepBreath
    case eurekaSpark
    case brainOrbit

    // C. Tool Craft & Working (9)
    case bookScan
    case detectiveSearch
    case codeCraft
    case terminalRhythm
    case testLabCheck
    case buildHammer
    case webSurfFloat
    case dispatchConduct
    case speedZip

    // D. Typing & Expressing (5)
    case typingGroove
    case chatterBounce
    case whisperLean
    case syncWave
    case doubleWinkPlayful

    // E. Waiting, Celebration & Playful Reactions (8)
    case waitPeek
    case waitTapSway
    case celebrateCheer
    case happySpinPop
    case loveSwoon
    case jellyWiggle
    case giggleShiver
    case surpriseBoing

    // F. Idle Life & Quirks (5)
    case idleBreathe
    case cozyDoze
    case sneezePop
    case shyPeek
    case stretchYawn

    // G. High-Clarity Work & Content Expressions (14)
    case headShakeNo
    case facepalmSigh
    case awkwardSweat
    case comfortSway
    case laughRoll
    case mindBlown
    case debateSeesaw
    case alertRigid
    case saluteNod
    case touchedBlink
    case cozySway
    case diffCompare
    case artSketch
    case rollbackRewind

    public var wireKey: String {
        switch self {
        case .perkUp: return "perk_up"
        case .winkGreet: return "wink_greet"
        case .happyNod: return "happy_nod"
        case .excitedHop: return "excited_hop"
        case .bowPolite: return "bow_polite"
        case .ponderGaze: return "ponder_gaze"
        case .eyesDartAnalyze: return "eyes_dart_analyze"
        case .headTiltCurious: return "head_tilt_curious"
        case .squintSuspicious: return "squint_suspicious"
        case .chinSway: return "chin_sway"
        case .deepBreath: return "deep_breath"
        case .eurekaSpark: return "eureka_spark"
        case .brainOrbit: return "brain_orbit"
        case .bookScan: return "book_scan"
        case .detectiveSearch: return "detective_search"
        case .codeCraft: return "code_craft"
        case .terminalRhythm: return "terminal_rhythm"
        case .testLabCheck: return "test_lab_check"
        case .buildHammer: return "build_hammer"
        case .webSurfFloat: return "web_surf_float"
        case .dispatchConduct: return "dispatch_conduct"
        case .speedZip: return "speed_zip"
        case .typingGroove: return "typing_groove"
        case .chatterBounce: return "chatter_bounce"
        case .whisperLean: return "whisper_lean"
        case .syncWave: return "sync_wave"
        case .doubleWinkPlayful: return "double_wink_playful"
        case .waitPeek: return "wait_peek"
        case .waitTapSway: return "wait_tap_sway"
        case .celebrateCheer: return "celebrate_cheer"
        case .happySpinPop: return "happy_spin_pop"
        case .loveSwoon: return "love_swoon"
        case .jellyWiggle: return "jelly_wiggle"
        case .giggleShiver: return "giggle_shiver"
        case .surpriseBoing: return "surprise_boing"
        case .idleBreathe: return "idle_breathe"
        case .cozyDoze: return "cozy_doze"
        case .sneezePop: return "sneeze_pop"
        case .shyPeek: return "shy_peek"
        case .stretchYawn: return "stretch_yawn"
        case .headShakeNo: return "head_shake_no"
        case .facepalmSigh: return "facepalm_sigh"
        case .awkwardSweat: return "awkward_sweat"
        case .comfortSway: return "comfort_sway"
        case .laughRoll: return "laugh_roll"
        case .mindBlown: return "mind_blown"
        case .debateSeesaw: return "debate_seesaw"
        case .alertRigid: return "alert_rigid"
        case .saluteNod: return "salute_nod"
        case .touchedBlink: return "touched_blink"
        case .cozySway: return "cozy_sway"
        case .diffCompare: return "diff_compare"
        case .artSketch: return "art_sketch"
        case .rollbackRewind: return "rollback_rewind"
        }
    }

    private static let byWireKey: [String: BotAvatarAction] = Dictionary(
        uniqueKeysWithValues: allCases.map { ($0.wireKey, $0) }
    )

    public static func fromWireKey(_ raw: String?) -> BotAvatarAction? {
        guard let raw else { return nil }
        let k = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .replacingOccurrences(of: "-", with: "_")
            .replacingOccurrences(of: " ", with: "_")
        guard !k.isEmpty else { return nil }
        return byWireKey[k]
    }

    public var labelZh: String {
        switch self {
        case .perkUp: return L("机灵竖耳", "Perk Up")
        case .winkGreet: return L("俏皮眨眼", "Playful Wink")
        case .happyNod: return L("元气点头", "Cheerful Nod")
        case .excitedHop: return L("开心小跳", "Excited Hop")
        case .bowPolite: return L("礼貌微躬", "Polite Bow")
        case .ponderGaze: return L("托腮沉思", "Deep Ponder")
        case .eyesDartAnalyze: return L("高速权衡", "Quick Analysis")
        case .headTiltCurious: return L("歪头杀", "Curious Tilt")
        case .squintSuspicious: return L("眯眼审视", "Close Scrutiny")
        case .chinSway: return L("慢摇琢磨", "Thoughtful Sway")
        case .deepBreath: return L("深吸酝酿", "Deep Breath")
        case .eurekaSpark: return L("灵光一现", "Eureka Spark")
        case .brainOrbit: return L("脑洞转圈", "Brain Orbit")
        case .bookScan: return L("逐行翻阅", "Line Scan")
        case .detectiveSearch: return L("侦探检索", "Detective Search")
        case .codeCraft: return L("专注敲码", "Code Craft")
        case .terminalRhythm: return L("终端节拍", "Terminal Rhythm")
        case .testLabCheck: return L("实验核对", "Lab Check")
        case .buildHammer: return L("精工打磨", "Fine Polish")
        case .webSurfFloat: return L("冲浪查资料", "Web Surfing")
        case .dispatchConduct: return L("指挥调度", "Dispatch Conduct")
        case .speedZip: return L("极速冲刺", "Speed Zip")
        case .typingGroove: return L("丝滑打字", "Smooth Typing")
        case .chatterBounce: return L("娓娓道来", "Lively Chatter")
        case .whisperLean: return L("悄悄靠近", "Whisper Lean")
        case .syncWave: return L("轻盈哼歌", "Sync Hum")
        case .doubleWinkPlayful: return L("左右电眼", "Double Wink")
        case .waitPeek: return L("乖巧探头", "Patient Peek")
        case .waitTapSway: return L("乖巧晃悠", "Patient Sway")
        case .celebrateCheer: return L("欢呼雀跃", "Celebrate Cheer")
        case .happySpinPop: return L("开心摇摆", "Happy Spin")
        case .loveSwoon: return L("害羞开心", "Warm Swoon")
        case .jellyWiggle: return L("Q弹果冻晃", "Jelly Wiggle")
        case .giggleShiver: return L("咯咯偷笑", "Giggle Shiver")
        case .surpriseBoing: return L("吓一跳弹起", "Surprise Boing")
        case .idleBreathe: return L("静谧呼吸", "Calm Breathe")
        case .cozyDoze: return L("打个小盹", "Cozy Doze")
        case .sneezePop: return L("阿嚏！", "Achoo!")
        case .shyPeek: return L("害羞躲猫猫", "Shy Peek")
        case .stretchYawn: return L("伸大懒腰", "Stretch & Yawn")
        case .headShakeNo: return L("明确摇头", "Firm Shake")
        case .facepalmSigh: return L("叹气捂脸", "Facepalm Sigh")
        case .awkwardSweat: return L("尴尬擦汗", "Awkward Sweat")
        case .comfortSway: return L("温柔安慰", "Gentle Comfort")
        case .laughRoll: return L("前仰后合大笑", "Rolling Laugh")
        case .mindBlown: return L("大受震撼", "Mind Blown")
        case .debateSeesaw: return L("左右权衡", "Weighing Options")
        case .alertRigid: return L("警觉紧绷", "High Alert")
        case .saluteNod: return L("干脆确认", "Crisp Salute")
        case .touchedBlink: return L("暖心感动", "Touched Blink")
        case .cozySway: return L("惬意慢晃", "Cozy Sway")
        case .diffCompare: return L("左右审阅", "Diff Review")
        case .artSketch: return L("灵感创作", "Art Sketch")
        case .rollbackRewind: return L("时光回溯", "Time Rewind")
        }
    }

    public var naturalCycleSec: Double {
        switch self {
        case .perkUp, .excitedHop, .saluteNod: return 1.5
        case .happyNod: return 1.4
        case .jellyWiggle, .surpriseBoing, .headShakeNo, .laughRoll: return 1.6
        case .winkGreet, .celebrateCheer, .giggleShiver: return 1.7
        case .bowPolite, .eurekaSpark, .speedZip, .happySpinPop, .alertRigid: return 1.8
        case .buildHammer, .mindBlown: return 1.9
        case .terminalRhythm, .typingGroove, .doubleWinkPlayful, .loveSwoon, .awkwardSweat, .rollbackRewind: return 2.0
        case .codeCraft, .chatterBounce, .sneezePop: return 2.2
        case .bookScan, .testLabCheck, .touchedBlink, .diffCompare: return 2.4
        case .facepalmSigh, .artSketch: return 2.5
        case .headTiltCurious, .detectiveSearch, .dispatchConduct, .whisperLean, .syncWave, .waitPeek, .shyPeek, .debateSeesaw: return 2.6
        case .eyesDartAnalyze, .squintSuspicious, .webSurfFloat, .waitTapSway, .stretchYawn: return 2.8
        case .brainOrbit, .cozySway: return 3.0
        case .chinSway, .comfortSway: return 3.2
        case .deepBreath, .cozyDoze: return 3.4
        case .ponderGaze: return 3.6
        case .idleBreathe: return 4.2
        }
    }
}

/// Full 2D mascot animation rig pose in 100×100 artwork space.
public struct BotAvatarPose: Equatable, Sendable {
    public var bodyDx: CGFloat = 0
    public var bodyDy: CGFloat = 0
    public var bodyScaleX: CGFloat = 1
    public var bodyScaleY: CGFloat = 1
    public var bodyRotDeg: CGFloat = 0
    public var bodySkewX: CGFloat = 0
    public var eyeDx: CGFloat = 0
    public var eyeDy: CGFloat = 0
    public var leftEyeScaleX: CGFloat = 1
    public var leftEyeScaleY: CGFloat = 1
    public var rightEyeScaleX: CGFloat = 1
    public var rightEyeScaleY: CGFloat = 1
    public var leftEyeRotDeg: CGFloat = 0
    public var rightEyeRotDeg: CGFloat = 0
    public var leftEyeDy: CGFloat = 0
    public var rightEyeDy: CGFloat = 0
    public var eyeStyle: BotAvatarEyeStyle = .normal

    public static let neutral = BotAvatarPose()

    public func lerped(to target: BotAvatarPose, factor: CGFloat) -> BotAvatarPose {
        let k = min(max(factor, 0), 1)
        func mix(_ a: CGFloat, _ b: CGFloat) -> CGFloat { a + (b - a) * k }
        return BotAvatarPose(
            bodyDx: mix(bodyDx, target.bodyDx),
            bodyDy: mix(bodyDy, target.bodyDy),
            bodyScaleX: mix(bodyScaleX, target.bodyScaleX),
            bodyScaleY: mix(bodyScaleY, target.bodyScaleY),
            bodyRotDeg: mix(bodyRotDeg, target.bodyRotDeg),
            bodySkewX: mix(bodySkewX, target.bodySkewX),
            eyeDx: mix(eyeDx, target.eyeDx),
            eyeDy: mix(eyeDy, target.eyeDy),
            leftEyeScaleX: mix(leftEyeScaleX, target.leftEyeScaleX),
            leftEyeScaleY: mix(leftEyeScaleY, target.leftEyeScaleY),
            rightEyeScaleX: mix(rightEyeScaleX, target.rightEyeScaleX),
            rightEyeScaleY: mix(rightEyeScaleY, target.rightEyeScaleY),
            leftEyeRotDeg: mix(leftEyeRotDeg, target.leftEyeRotDeg),
            rightEyeRotDeg: mix(rightEyeRotDeg, target.rightEyeRotDeg),
            leftEyeDy: mix(leftEyeDy, target.leftEyeDy),
            rightEyeDy: mix(rightEyeDy, target.rightEyeDy),
            eyeStyle: k > 0.35 ? target.eyeStyle : eyeStyle
        )
    }

    public var maxDeltaFromNeutral: CGFloat {
        max(
            max(abs(bodyDx), abs(bodyDy)),
            max(
                max(abs(bodyScaleX - 1) * 24, abs(bodyScaleY - 1) * 24),
                max(
                    max(abs(bodyRotDeg) * 0.5, abs(bodySkewX) * 24),
                    max(
                        max(abs(eyeDx), abs(eyeDy)),
                        max(
                            max(abs(leftEyeScaleY - 1) * 12, abs(rightEyeScaleY - 1) * 12),
                            eyeStyle != .normal ? 1 : 0
                        )
                    )
                )
            )
        )
    }
}

/// Pure deterministic kinetic choreography evaluator for all 54 mascot actions (1:1 port of Android).
public enum BotAvatarMotionEngine {
    private static let tau = 2.0 * Double.pi

    public static let interactivePokePool: [BotAvatarAction] = BotAvatarAction.allCases.filter {
        $0 != .idleBreathe
    }

    public static func actions(for mood: BotAvatarMood) -> [BotAvatarAction] {
        switch mood {
        case .idle:
            return []
        case .aliveIdle:
            return [.idleBreathe, .idleBreathe, .idleBreathe, .headTiltCurious, .winkGreet, .cozySway, .cozyDoze, .shyPeek, .stretchYawn, .perkUp]
        case .acknowledged:
            return [.perkUp, .winkGreet, .happyNod, .excitedHop, .bowPolite]
        case .thinking:
            return [.ponderGaze, .headTiltCurious, .eyesDartAnalyze, .chinSway, .squintSuspicious, .brainOrbit, .deepBreath]
        case .reading:
            return [.bookScan, .squintSuspicious, .headTiltCurious]
        case .searching:
            return [.detectiveSearch, .eyesDartAnalyze, .bookScan]
        case .coding:
            return [.codeCraft, .typingGroove, .eurekaSpark]
        case .command:
            return [.terminalRhythm, .speedZip, .codeCraft]
        case .testing:
            return [.testLabCheck, .squintSuspicious, .happyNod]
        case .building:
            return [.buildHammer, .terminalRhythm, .speedZip]
        case .browsing:
            return [.webSurfFloat, .detectiveSearch, .brainOrbit]
        case .dispatching:
            return [.dispatchConduct, .eyesDartAnalyze, .speedZip]
        case .typing:
            return [.typingGroove, .chatterBounce, .syncWave, .whisperLean, .doubleWinkPlayful]
        case .waiting:
            return [.waitPeek, .waitTapSway, .headTiltCurious]
        case .celebrating:
            return [.celebrateCheer, .happySpinPop, .winkGreet, .giggleShiver]
        case .loved:
            return [.loveSwoon, .giggleShiver, .happySpinPop, .doubleWinkPlayful]
        }
    }

    public static func resolveMood(
        isRunning: Bool,
        isWaiting: Bool,
        liveStatusText: String?,
        activityLabel: String?,
        hasThinking: Bool,
        hasStreamingText: Bool,
        hasProcessSteps: Bool
    ) -> BotAvatarMood {
        if isWaiting { return .waiting }
        if !isRunning { return .idle }
        if hasStreamingText { return .typing }
        let phrase = ([activityLabel, liveStatusText]
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty } ?? "")
            .lowercased()
        if phrase == "已读" || phrase.contains("已读") || phrase == "seen" || phrase.contains("acknowledged") { return .acknowledged }
        if phrase.contains("查资料") || phrase.contains("联网") || phrase.contains("网页") || phrase.contains("web") || phrase.contains("brows") { return .browsing }
        if phrase.contains("测试") || phrase.contains("test") { return .testing }
        if phrase.contains("构建") || phrase.contains("编译") || phrase.contains("打包") || phrase.contains("build") || phrase.contains("compil") { return .building }
        if phrase.contains("修改") || phrase.contains("编辑") || phrase.contains("写入") || phrase.contains("edit") || phrase.contains("write") || phrase.contains("modify") { return .coding }
        if phrase.contains("翻看") || phrase.contains("读取") || phrase.contains("查看") || phrase.contains("read") { return .reading }
        if phrase.contains("检索") || phrase.contains("搜索") || phrase.contains("查找") || phrase.contains("search") || phrase.contains("grep") { return .searching }
        if phrase.contains("执行命令") || phrase.contains("终端") || phrase.contains("shell") || phrase.contains("命令") || phrase.contains("command") || phrase.contains("terminal") { return .command }
        if phrase.contains("拆解") || phrase.contains("派单") || phrase.contains("工单") || phrase.contains("协调") || phrase.contains("汇总") || phrase.contains("dispatch") || phrase.contains("ticket") { return .dispatching }
        if phrase.contains("正在输入") || phrase.contains("回复") || phrase.contains("typing") || phrase.contains("reply") || phrase.contains("replying") { return .typing }
        if phrase.contains("思考") || phrase.contains("梳理") || phrase.contains("整理") || phrase.contains("分析") || phrase.contains("规划") || phrase.contains("think") || phrase.contains("analyz") || phrase.contains("plan") || phrase.contains("organiz") { return .thinking }
        if hasThinking { return .thinking }
        if hasProcessSteps { return .coding }
        return .typing
    }

    public static func resolveCompletionAfterglow(
        lastAction: BotAvatarAction?,
        lastEye: BotAvatarEyeStyle?,
        failedOrInterrupted: Bool
    ) -> (action: BotAvatarAction, eye: BotAvatarEyeStyle?) {
        if failedOrInterrupted {
            return (.facepalmSigh, .chevronSqueeze)
        }
        switch lastAction {
        case .comfortSway: return (.comfortSway, .gentleComfort)
        case .facepalmSigh: return (.facepalmSigh, .chevronSqueeze)
        case .awkwardSweat: return (.awkwardSweat, .chevronSqueeze)
        case .headShakeNo: return (.headShakeNo, lastEye ?? .normal)
        case .alertRigid: return (.alertRigid, .wideSurprise)
        case .cozyDoze: return (.cozyDoze, .sleepyLine)
        case .mindBlown: return (.surpriseBoing, .dizzyRing)
        case .laughRoll, .giggleShiver: return (.laughRoll, .happyArc)
        case .loveSwoon, .touchedBlink: return (.touchedBlink, .heartEyes)
        case .eurekaSpark: return (.eurekaSpark, .sparkleStar)
        case .celebrateCheer, .happySpinPop: return (.celebrateCheer, .happyArc)
        case .headTiltCurious: return (.headTiltCurious, .normal)
        case .cozySway: return (.cozySway, .happyArc)
        case .debateSeesaw, .diffCompare: return (.saluteNod, .normal)
        default: return (.saluteNod, lastEye ?? .happyArc)
        }
    }

    public static func evaluate(
        action: BotAvatarAction,
        tSec: Double,
        globalClockSec: Double? = nil,
        eyeOverride: BotAvatarEyeStyle? = nil
    ) -> BotAvatarPose {
        let clock = globalClockSec ?? tSec
        let period = max(0.8, action.naturalCycleSec)
        let mod = tSec.truncatingRemainder(dividingBy: period)
        let u = (mod < 0 ? mod + period : mod) / period
        var raw = evaluateRaw(action: action, u: u, t: tSec)
        if let eyeOverride, eyeOverride != .normal {
            raw.eyeStyle = eyeOverride
        }

        let suppressBlink = raw.eyeStyle != .normal || raw.leftEyeScaleY < 0.7 || raw.rightEyeScaleY < 0.7
        if suppressBlink { return raw }

        let blink = organicBlinkScaleY(clockSec: clock)
        if blink >= 0.995 { return raw }
        var out = raw
        out.leftEyeScaleY *= blink
        out.rightEyeScaleY *= blink
        return out
    }

    private static func evaluateRaw(action: BotAvatarAction, u: Double, t: Double) -> BotAvatarPose {
        let w = u * tau
        switch action {
        // A. Acknowledge & Greeting
        case .perkUp:
            let dy: Double
            if u < 0.18 {
                dy = smoothBell(u / 0.18) * 3.0
            } else if u < 0.52 {
                dy = -sin(((u - 0.18) / 0.34) * .pi) * 6.8
            } else {
                dy = dampedWave((u - 0.52) / 0.48, freq: 2.0, decay: 4.5) * 2.2
            }
            let stretch = -dy * 0.017
            let eyePop: CGFloat = (u >= 0.20 && u <= 0.58) ? 1.0 + CGFloat(sin(((u - 0.20) / 0.38) * .pi)) * 0.16 : 1.0
            return BotAvatarPose(
                bodyDy: CGFloat(dy),
                bodyScaleX: CGFloat(1.0 - stretch * 0.75),
                bodyScaleY: CGFloat(1.0 + stretch),
                eyeDy: CGFloat(dy * 0.35 - 0.8),
                leftEyeScaleX: eyePop,
                leftEyeScaleY: eyePop,
                rightEyeScaleX: eyePop,
                rightEyeScaleY: eyePop
            )

        case .winkGreet:
            let env = windowBell(u, 0.12, 0.86)
            let wink = windowBell(u, 0.24, 0.70)
            let hop = -sin(env * .pi) * 2.4
            return BotAvatarPose(
                bodyDx: CGFloat(env * 1.4),
                bodyDy: CGFloat(hop),
                bodyScaleX: CGFloat(1.0 - hop * 0.012),
                bodyScaleY: CGFloat(1.0 + hop * 0.014),
                bodyRotDeg: CGFloat(env * 9.5),
                eyeDx: CGFloat(env * 1.2),
                eyeDy: CGFloat(-env * 0.6),
                rightEyeScaleX: CGFloat(1.0 + wink * 0.14),
                rightEyeScaleY: CGFloat(1.0 - wink * 0.86),
                rightEyeDy: CGFloat(wink * 1.0)
            )

        case .happyNod:
            let n = max(windowBell(u, 0.06, 0.46), windowBell(u, 0.48, 0.88))
            let dy = n * 4.4 - sin(w) * 0.5
            return BotAvatarPose(
                bodyDy: CGFloat(dy),
                bodyScaleX: CGFloat(1.0 + n * 0.065),
                bodyScaleY: CGFloat(1.0 - n * 0.075),
                bodyRotDeg: CGFloat(sin(w) * 2.5),
                eyeDy: CGFloat(n * 2.2),
                eyeStyle: n > 0.52 ? .happyArc : .normal
            )

        case .excitedHop:
            let squat = windowBell(u, 0.0, 0.22)
            let air = windowBell(u, 0.20, 0.66)
            let land = windowBell(u, 0.62, 0.90)
            let dy = squat * 3.8 - air * 8.2 + land * 2.6
            let sy = 1.0 - squat * 0.10 + air * 0.11 - land * 0.09
            let sx = 1.0 / pow(sy, 0.8)
            return BotAvatarPose(
                bodyDy: CGFloat(dy),
                bodyScaleX: CGFloat(sx),
                bodyScaleY: CGFloat(sy),
                bodyRotDeg: CGFloat(sin(air * tau) * 5.0),
                eyeDy: CGFloat(dy * 0.32),
                eyeStyle: air > 0.35 ? .happyArc : .normal
            )

        case .bowPolite:
            let bow = windowBell(u, 0.12, 0.84)
            return BotAvatarPose(
                bodyDy: CGFloat(bow * 4.6),
                bodyScaleX: CGFloat(1.0 + bow * 0.055),
                bodyScaleY: CGFloat(1.0 - bow * 0.095),
                bodyRotDeg: CGFloat(bow * 6.5),
                bodySkewX: CGFloat(bow * 0.06),
                eyeDy: CGFloat(bow * 2.8),
                eyeStyle: bow > 0.35 ? .happyArc : .normal
            )

        // B. Thinking & Reasoning
        case .ponderGaze:
            let breath = sin(w)
            let drift = sin(w * 0.5 + 0.4)
            return BotAvatarPose(
                bodyDy: CGFloat(breath * 1.1),
                bodyScaleX: CGFloat(1.0 - breath * 0.02),
                bodyScaleY: CGFloat(1.0 + breath * 0.024),
                bodyRotDeg: CGFloat(6.5 + drift * 3.0),
                eyeDx: CGFloat(2.8 + cos(w) * 0.9),
                eyeDy: CGFloat(-2.6 + sin(w) * 0.6),
                leftEyeScaleY: 0.92,
                rightEyeScaleY: 0.96
            )

        case .eyesDartAnalyze:
            let gazeX = smoothTriWave(u, -3.6, 3.6, 0.0)
            let gazeY = -1.8 + sin(w * 2.0) * 1.2
            return BotAvatarPose(
                bodyDx: CGFloat(gazeX * 0.35),
                bodyDy: CGFloat(sin(w) * 0.8),
                bodyRotDeg: CGFloat(gazeX * 1.3),
                eyeDx: CGFloat(gazeX),
                eyeDy: CGFloat(gazeY),
                leftEyeScaleY: 0.94,
                rightEyeScaleY: 0.94
            )

        case .headTiltCurious:
            let hold = windowBell(u, 0.08, 0.92)
            let side = sin(t * 0.45) >= 0 ? 1.0 : -1.0
            return BotAvatarPose(
                bodyDx: CGFloat(hold * 1.8 * side),
                bodyDy: CGFloat(-hold * 1.1),
                bodyRotDeg: CGFloat(hold * 13.5 * side),
                eyeDx: CGFloat(hold * 1.6 * side),
                eyeDy: CGFloat(-hold * 0.9),
                leftEyeScaleY: CGFloat(min(max(1.0 + hold * 0.12 * side, 0.76), 1.16)),
                rightEyeScaleY: CGFloat(min(max(1.0 - hold * 0.18 * side, 0.72), 1.16)),
                leftEyeDy: CGFloat(-hold * 0.8 * side),
                rightEyeDy: CGFloat(hold * 0.8 * side)
            )

        case .squintSuspicious:
            let sq = windowBell(u, 0.08, 0.90)
            let scan = sin(w * 2.0) * 2.6 * sq
            return BotAvatarPose(
                bodyDx: CGFloat(scan * 0.4),
                bodyDy: CGFloat(sq * 1.3),
                bodyScaleX: CGFloat(1.0 + sq * 0.045),
                bodyScaleY: CGFloat(1.0 - sq * 0.04),
                bodyRotDeg: CGFloat(-sq * 5.0),
                eyeDx: CGFloat(scan),
                eyeDy: CGFloat(sq * 0.4),
                leftEyeScaleX: CGFloat(1.0 + sq * 0.10),
                leftEyeScaleY: CGFloat(1.0 - sq * 0.44),
                rightEyeScaleX: CGFloat(1.0 + sq * 0.10),
                rightEyeScaleY: CGFloat(1.0 - sq * 0.34)
            )

        case .chinSway:
            let sway = sin(w)
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 2.6),
                bodyDy: CGFloat(abs(sway) * 1.1 - 0.6),
                bodyRotDeg: CGFloat(sway * 7.5),
                bodySkewX: CGFloat(sway * 0.045),
                eyeDx: CGFloat(-sway * 1.8),
                eyeDy: CGFloat(-1.6 + cos(w) * 0.5)
            )

        case .deepBreath:
            let breath: Double
            if u < 0.48 {
                breath = easeInOutCubic(u / 0.48)
            } else if u < 0.60 {
                breath = 1.0
            } else {
                breath = 1.0 - easeInOutCubic((u - 0.60) / 0.40)
            }
            return BotAvatarPose(
                bodyDy: CGFloat(-breath * 2.6),
                bodyScaleX: CGFloat(1.0 + breath * 0.06),
                bodyScaleY: CGFloat(1.0 + breath * 0.075),
                eyeDy: CGFloat(-breath * 1.4),
                leftEyeScaleY: CGFloat(1.0 - breath * 0.25),
                rightEyeScaleY: CGFloat(1.0 - breath * 0.25)
            )

        case .eurekaSpark:
            let crouch = windowBell(u, 0.0, 0.20)
            let pop = windowBell(u, 0.18, 0.78)
            let settle = dampedWave(min(max((u - 0.70) / 0.30, 0), 1), freq: 2.0, decay: 4.0)
            let dy = crouch * 3.0 - pop * 6.8 + settle * 1.4
            let sy = 1.0 - crouch * 0.09 + pop * 0.10
            return BotAvatarPose(
                bodyDy: CGFloat(dy),
                bodyScaleX: CGFloat(1.0 / pow(sy, 0.75)),
                bodyScaleY: CGFloat(sy),
                bodyRotDeg: CGFloat(sin(pop * .pi) * -5.5),
                eyeDy: CGFloat(-pop * 1.6),
                eyeStyle: (u >= 0.22 && u <= 0.78) ? .sparkleStar : .normal
            )

        case .brainOrbit:
            let cx = cos(w)
            let sy = sin(w)
            return BotAvatarPose(
                bodyDx: CGFloat(cx * 1.6),
                bodyDy: CGFloat(sy * 1.4),
                bodyRotDeg: CGFloat(cx * 6.0),
                eyeDx: CGFloat(cx * 3.2),
                eyeDy: CGFloat(sy * 2.3 - 1.0)
            )

        // C. Tool Craft & Working
        case .bookScan:
            let linePhase = (u * 2.0).truncatingRemainder(dividingBy: 1.0)
            let eyeX = linePhase < 0.78
                ? (-3.4 + (linePhase / 0.78) * 6.8)
                : (3.4 - easeInOutCubic((linePhase - 0.78) / 0.22) * 6.8)
            let pageDip = linePhase >= 0.78 ? sin(((linePhase - 0.78) / 0.22) * .pi) * 1.8 : 0.0
            return BotAvatarPose(
                bodyDx: CGFloat(eyeX * 0.22),
                bodyDy: CGFloat(1.0 + pageDip),
                bodyRotDeg: CGFloat(eyeX * 1.1),
                eyeDx: CGFloat(eyeX),
                eyeDy: CGFloat(1.4 + (u >= 0.5 ? 0.9 : -0.4)),
                leftEyeScaleY: 0.88,
                rightEyeScaleY: 0.88
            )

        case .detectiveSearch:
            let peek = sin(w)
            let dart = sin(w * 2.0)
            return BotAvatarPose(
                bodyDx: CGFloat(peek * 3.6),
                bodyDy: CGFloat(abs(peek) * 1.2 - 0.5),
                bodyRotDeg: CGFloat(peek * 9.0),
                bodySkewX: CGFloat(peek * 0.06),
                eyeDx: CGFloat(peek * 2.6 + dart * 1.1),
                eyeDy: CGFloat(-0.8 + abs(dart) * 0.7),
                leftEyeScaleY: CGFloat(0.86 + max(0.0, peek) * 0.22),
                rightEyeScaleY: CGFloat(0.86 + max(0.0, -peek) * 0.22)
            )

        case .codeCraft:
            let tap = sin(w * 4.0)
            let check = windowBell(u, 0.72, 0.95)
            return BotAvatarPose(
                bodyDy: CGFloat(1.4 + tap * 0.9 - check * 2.4),
                bodyScaleX: CGFloat(1.0 + tap * 0.025),
                bodyScaleY: CGFloat(1.0 - tap * 0.025 + check * 0.04),
                bodyRotDeg: CGFloat(sin(w * 2.0) * 2.4),
                eyeDx: CGFloat(sin(w * 2.0) * 1.8),
                eyeDy: CGFloat(1.2 - check * 2.8)
            )

        case .terminalRhythm:
            let pulse = pow(abs(sin(w * 2.0)), 3.0)
            return BotAvatarPose(
                bodyDy: CGFloat(-pulse * 2.8 + 1.0),
                bodyScaleX: CGFloat(1.0 - pulse * 0.04),
                bodyScaleY: CGFloat(1.0 + pulse * 0.05),
                bodyRotDeg: CGFloat(sin(w) * 3.5),
                eyeDx: CGFloat(sin(w) * 1.3),
                eyeDy: CGFloat(-pulse * 0.9)
            )

        case .testLabCheck:
            let leftCheck = windowBell(u, 0.05, 0.42)
            let rightCheck = windowBell(u, 0.44, 0.80)
            let okPop = windowBell(u, 0.80, 0.98)
            let side = rightCheck - leftCheck
            return BotAvatarPose(
                bodyDx: CGFloat(side * 2.4),
                bodyDy: CGFloat(-okPop * 3.8),
                bodyScaleX: CGFloat(1.0 - okPop * 0.05),
                bodyScaleY: CGFloat(1.0 + okPop * 0.06),
                bodyRotDeg: CGFloat(side * 10.0),
                eyeDx: CGFloat(side * 2.6),
                eyeDy: CGFloat(-okPop * 1.2),
                eyeStyle: okPop > 0.4 ? .happyArc : .normal
            )

        case .buildHammer:
            let impact = pow(1.0 - abs(sin(w * 2.0)), 3.0)
            return BotAvatarPose(
                bodyDy: CGFloat(impact * 3.6 - 1.2),
                bodyScaleX: CGFloat(1.0 + impact * 0.095),
                bodyScaleY: CGFloat(1.0 - impact * 0.095),
                bodyRotDeg: CGFloat(sin(w * 2.0) * 4.5),
                eyeDy: CGFloat(impact * 1.4)
            )

        case .webSurfFloat:
            let wave = sin(w)
            let bob = cos(w * 2.0)
            return BotAvatarPose(
                bodyDx: CGFloat(wave * 3.0),
                bodyDy: CGFloat(bob * 2.4 - 0.8),
                bodyRotDeg: CGFloat(wave * 9.5),
                bodySkewX: CGFloat(wave * 0.065),
                eyeDx: CGFloat(wave * 2.2),
                eyeDy: CGFloat(bob * 0.8 - 0.5)
            )

        case .dispatchConduct:
            let arcX = sin(w)
            let arcY = -abs(cos(w)) * 2.8 + 1.0
            return BotAvatarPose(
                bodyDx: CGFloat(arcX * 2.8),
                bodyDy: CGFloat(arcY),
                bodyScaleX: CGFloat(1.0 - arcY * 0.015),
                bodyScaleY: CGFloat(1.0 + arcY * 0.018),
                bodyRotDeg: CGFloat(arcX * 10.5),
                eyeDx: CGFloat(arcX * 3.2),
                eyeDy: -0.8
            )

        case .speedZip:
            let buzz = sin(w * 6.0)
            let lean = 0.09 + sin(w) * 0.03
            return BotAvatarPose(
                bodyDx: CGFloat(1.8 + sin(w * 2.0) * 1.4),
                bodyDy: CGFloat(buzz * 0.9 - 0.8),
                bodyScaleX: 1.05,
                bodyScaleY: 0.95,
                bodyRotDeg: CGFloat(7.5 + sin(w) * 2.5),
                bodySkewX: CGFloat(lean),
                eyeDx: 2.6,
                leftEyeScaleY: 0.84,
                rightEyeScaleY: 0.84
            )

        // D. Typing & Expressing
        case .typingGroove:
            let hop = abs(sin(w * 2.0))
            let sway = sin(w)
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 1.4),
                bodyDy: CGFloat(-hop * 2.6 + 1.0),
                bodyScaleX: CGFloat(1.0 - hop * 0.038),
                bodyScaleY: CGFloat(1.0 + hop * 0.044),
                bodyRotDeg: CGFloat(sway * 4.2),
                eyeDx: CGFloat(sway * 1.5),
                eyeDy: CGFloat(0.5 - hop * 0.6)
            )

        case .chatterBounce:
            let talk = sin(w * 3.0) * 0.5 + sin(w * 2.0) * 0.5
            return BotAvatarPose(
                bodyDy: CGFloat(-abs(talk) * 2.4 + 0.8),
                bodyScaleX: CGFloat(1.0 - talk * 0.032),
                bodyScaleY: CGFloat(1.0 + talk * 0.038),
                bodyRotDeg: CGFloat(sin(w) * 3.5),
                eyeDx: CGFloat(sin(w) * 1.2),
                eyeDy: CGFloat(-abs(talk) * 0.5)
            )

        case .whisperLean:
            let lean = windowBell(u, 0.10, 0.90)
            return BotAvatarPose(
                bodyDx: CGFloat(-lean * 2.2),
                bodyDy: CGFloat(lean * 1.4),
                bodyScaleX: CGFloat(1.0 + lean * 0.045),
                bodyScaleY: CGFloat(1.0 + lean * 0.045),
                bodyRotDeg: CGFloat(-lean * 8.0),
                eyeDx: CGFloat(lean * 1.8),
                leftEyeScaleY: CGFloat(1.0 - lean * 0.22),
                rightEyeScaleY: CGFloat(1.0 - lean * 0.22)
            )

        case .syncWave:
            let s1 = sin(w)
            let c1 = cos(w)
            return BotAvatarPose(
                bodyDx: CGFloat(s1 * 2.6),
                bodyDy: CGFloat(-abs(s1) * 1.8 + 0.8),
                bodyRotDeg: CGFloat(s1 * 8.0),
                bodySkewX: CGFloat(c1 * 0.06),
                eyeDx: CGFloat(s1 * 1.4),
                eyeDy: CGFloat(-abs(s1) * 0.8),
                eyeStyle: abs(s1) > 0.78 ? .happyArc : .normal
            )

        case .doubleWinkPlayful:
            let leftW = windowBell(u, 0.10, 0.45)
            let rightW = windowBell(u, 0.52, 0.88)
            return BotAvatarPose(
                bodyDx: CGFloat((rightW - leftW) * 1.8),
                bodyDy: CGFloat(-(leftW + rightW) * 1.5),
                bodyRotDeg: CGFloat((rightW - leftW) * 8.5),
                leftEyeScaleY: CGFloat(1.0 - leftW * 0.86),
                rightEyeScaleY: CGFloat(1.0 - rightW * 0.86),
                leftEyeDy: CGFloat(leftW * 1.0),
                rightEyeDy: CGFloat(rightW * 1.0)
            )

        // E. Waiting, Celebration & Playful Reactions
        case .waitPeek:
            let peek = windowBell(u, 0.14, 0.84)
            return BotAvatarPose(
                bodyDy: CGFloat(-peek * 3.4),
                bodyScaleX: CGFloat(1.0 - peek * 0.03),
                bodyScaleY: CGFloat(1.0 + peek * 0.045),
                bodyRotDeg: CGFloat(sin(w) * 3.0),
                eyeDy: CGFloat(-peek * 1.8),
                leftEyeScaleX: CGFloat(1.0 + peek * 0.12),
                leftEyeScaleY: CGFloat(1.0 + peek * 0.14),
                rightEyeScaleX: CGFloat(1.0 + peek * 0.12),
                rightEyeScaleY: CGFloat(1.0 + peek * 0.14)
            )

        case .waitTapSway:
            let sway = sin(w)
            let tap = pow(abs(sin(w * 2.0)), 4.0)
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 2.2),
                bodyDy: CGFloat(-tap * 1.8),
                bodyRotDeg: CGFloat(sway * 6.0),
                eyeDx: CGFloat(sway * 1.6),
                eyeDy: -0.8
            )

        case .celebrateCheer:
            let h = max(windowBell(u, 0.04, 0.46), windowBell(u, 0.48, 0.92))
            let dir = u < 0.48 ? -1.0 : 1.0
            return BotAvatarPose(
                bodyDx: CGFloat(h * 2.2 * dir),
                bodyDy: CGFloat(-h * 7.5),
                bodyScaleX: CGFloat(1.0 - h * 0.08),
                bodyScaleY: CGFloat(1.0 + h * 0.11),
                bodyRotDeg: CGFloat(h * 9.5 * dir),
                eyeDy: CGFloat(-h * 1.8),
                eyeStyle: .happyArc
            )

        case .happySpinPop:
            let env = windowBell(u, 0.06, 0.94)
            let spin = sin(w * 2.0) * env
            return BotAvatarPose(
                bodyDx: CGFloat(spin * 2.5),
                bodyDy: CGFloat(-env * 5.2),
                bodyScaleX: CGFloat(1.0 - abs(spin) * 0.12 + env * 0.04),
                bodyScaleY: CGFloat(1.0 + env * 0.08),
                bodyRotDeg: CGFloat(spin * 14.0),
                bodySkewX: CGFloat(spin * 0.08),
                eyeStyle: env > 0.25 ? .sparkleStar : .happyArc
            )

        case .loveSwoon:
            let sway = sin(w * 2.0)
            let bloom = windowBell(u, 0.06, 0.94)
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 2.4 * bloom),
                bodyDy: CGFloat(-bloom * 2.8),
                bodyScaleX: CGFloat(1.0 + bloom * 0.065),
                bodyScaleY: CGFloat(1.0 + bloom * 0.055),
                bodyRotDeg: CGFloat(sway * 9.0 * bloom),
                bodySkewX: CGFloat(sway * 0.05 * bloom),
                eyeDy: CGFloat(-bloom * 0.8),
                eyeStyle: .happyArc
            )

        case .jellyWiggle:
            let jello = dampedWave(u, freq: 3.2, decay: 2.6)
            let sq = dampedWave(u, freq: 3.2, decay: 2.8)
            return BotAvatarPose(
                bodyDx: CGFloat(jello * 3.8),
                bodyDy: CGFloat(abs(jello) * 1.4),
                bodyScaleX: CGFloat(1.0 + sq * 0.12),
                bodyScaleY: CGFloat(1.0 - sq * 0.10),
                bodyRotDeg: CGFloat(jello * 8.0),
                bodySkewX: CGFloat(jello * 0.14),
                eyeDx: CGFloat(jello * 2.4),
                eyeStyle: abs(jello) > 0.45 ? .happyArc : .normal
            )

        case .giggleShiver:
            let env = windowBell(u, 0.08, 0.92)
            let shiver = sin(w * 7.0) * env
            return BotAvatarPose(
                bodyDx: CGFloat(shiver * 1.4),
                bodyDy: CGFloat(-abs(shiver) * 2.2 - env * 1.2),
                bodyScaleX: CGFloat(1.0 + shiver * 0.045),
                bodyScaleY: CGFloat(1.0 - shiver * 0.045),
                bodyRotDeg: CGFloat(shiver * 4.0),
                eyeStyle: .happyArc
            )

        case .surpriseBoing:
            let pop = u < 0.12
                ? (-easeInOutCubic(u / 0.12) * 8.5)
                : (-dampedWave((u - 0.12) / 0.88, freq: 2.6, decay: 3.4) * 7.2)
            let stretch = -pop * 0.019
            let wide = windowBell(u, 0.02, 0.65)
            return BotAvatarPose(
                bodyDy: CGFloat(pop),
                bodyScaleX: CGFloat(1.0 - stretch * 0.72),
                bodyScaleY: CGFloat(1.0 + stretch),
                bodyRotDeg: CGFloat(dampedWave(u, freq: 3.0, decay: 4.0) * 7.0),
                eyeDy: CGFloat(pop * 0.28),
                leftEyeScaleX: CGFloat(1.0 + wide * 0.24),
                leftEyeScaleY: CGFloat(1.0 + wide * 0.26),
                rightEyeScaleX: CGFloat(1.0 + wide * 0.24),
                rightEyeScaleY: CGFloat(1.0 + wide * 0.26)
            )

        // F. Idle Life & Quirks
        case .idleBreathe:
            let b = sin(w)
            return BotAvatarPose(
                bodyDy: CGFloat(-b * 0.9),
                bodyScaleX: CGFloat(1.0 - b * 0.015),
                bodyScaleY: CGFloat(1.0 + b * 0.018),
                bodyRotDeg: CGFloat(sin(w * 0.5) * 1.4),
                eyeDy: CGFloat(-b * 0.4)
            )

        case .cozyDoze:
            if u < 0.68 {
                let p = easeInOutCubic(u / 0.68)
                return BotAvatarPose(
                    bodyDy: CGFloat(p * 3.2),
                    bodyScaleX: CGFloat(1.0 + p * 0.04),
                    bodyScaleY: CGFloat(1.0 - p * 0.05),
                    bodyRotDeg: CGFloat(p * 7.5),
                    eyeDy: CGFloat(p * 1.8),
                    leftEyeScaleY: CGFloat(1.0 - p * 0.76),
                    rightEyeScaleY: CGFloat(1.0 - p * 0.76),
                    eyeStyle: p > 0.72 ? .sleepyLine : .normal
                )
            } else {
                let wake = windowBell((u - 0.68) / 0.32, 0.0, 0.85)
                return BotAvatarPose(
                    bodyDy: CGFloat(-wake * 4.5),
                    bodyScaleX: CGFloat(1.0 - wake * 0.06),
                    bodyScaleY: CGFloat(1.0 + wake * 0.08),
                    bodyRotDeg: CGFloat(-wake * 4.0),
                    eyeDy: CGFloat(-wake * 1.4),
                    leftEyeScaleX: CGFloat(1.0 + wake * 0.18),
                    leftEyeScaleY: CGFloat(1.0 + wake * 0.18),
                    rightEyeScaleX: CGFloat(1.0 + wake * 0.18),
                    rightEyeScaleY: CGFloat(1.0 + wake * 0.18)
                )
            }

        case .sneezePop:
            if u < 0.54 {
                let inh = u < 0.28
                    ? windowBell(u / 0.28, 0.0, 1.0) * 0.55
                    : (0.35 + windowBell((u - 0.28) / 0.26, 0.0, 1.0) * 0.65)
                return BotAvatarPose(
                    bodyDy: CGFloat(-inh * 3.8),
                    bodyScaleX: CGFloat(1.0 - inh * 0.05),
                    bodyScaleY: CGFloat(1.0 + inh * 0.085),
                    bodyRotDeg: CGFloat(-inh * 8.5),
                    eyeDy: CGFloat(-inh * 2.0),
                    leftEyeScaleY: CGFloat(1.0 - inh * 0.35),
                    rightEyeScaleY: CGFloat(1.0 - inh * 0.35)
                )
            } else if u < 0.78 {
                let achoo = windowBell((u - 0.54) / 0.24, 0.0, 1.0)
                return BotAvatarPose(
                    bodyDy: CGFloat(achoo * 5.2),
                    bodyScaleX: CGFloat(1.0 + achoo * 0.13),
                    bodyScaleY: CGFloat(1.0 - achoo * 0.13),
                    bodyRotDeg: CGFloat(achoo * 11.0),
                    bodySkewX: CGFloat(achoo * 0.09),
                    eyeDy: CGFloat(achoo * 2.2),
                    eyeStyle: .chevronSqueeze
                )
            } else {
                let shake = dampedWave((u - 0.78) / 0.22, freq: 2.5, decay: 3.0)
                return BotAvatarPose(
                    bodyDx: CGFloat(shake * 2.5),
                    bodyRotDeg: CGFloat(shake * 9.0),
                    eyeDx: CGFloat(shake * 1.4)
                )
            }

        case .shyPeek:
            let duck = windowBell(u, 0.04, 0.90)
            let glance = sin(w * 2.0) * 3.0 * duck
            return BotAvatarPose(
                bodyDy: CGFloat(duck * 6.4),
                bodyScaleX: CGFloat(1.0 + duck * 0.075),
                bodyScaleY: CGFloat(1.0 - duck * 0.10),
                bodyRotDeg: CGFloat(-duck * 4.5 + glance * 0.8),
                eyeDx: CGFloat(glance),
                eyeDy: CGFloat(-duck * 2.6),
                leftEyeScaleY: CGFloat(1.0 + duck * 0.08),
                rightEyeScaleY: CGFloat(1.0 + duck * 0.08)
            )

        case .stretchYawn:
            let st = windowBell(u, 0.08, 0.86)
            let wiggle = sin(w * 3.0) * 3.0 * st
            return BotAvatarPose(
                bodyDy: CGFloat(-st * 4.8),
                bodyScaleX: CGFloat(1.0 - st * 0.095),
                bodyScaleY: CGFloat(1.0 + st * 0.13),
                bodyRotDeg: CGFloat(wiggle),
                eyeDy: CGFloat(-st * 1.6),
                eyeStyle: st > 0.48 ? .happyArc : .normal
            )

        // G. High-Clarity Work & Content Expressions (14)
        case .headShakeNo:
            let env = windowBell(u, 0.06, 0.92)
            let shake = sin(u * 2.5 * tau) * env
            return BotAvatarPose(
                bodyDx: CGFloat(shake * 6.8),
                bodyDy: CGFloat(env * 1.0),
                bodyScaleX: CGFloat(1.0 + abs(shake) * 0.04),
                bodyScaleY: CGFloat(1.0 - env * 0.03),
                bodyRotDeg: CGFloat(shake * 8.5),
                bodySkewX: CGFloat(-shake * 0.06),
                eyeDx: CGFloat(shake * 3.2)
            )

        case .facepalmSigh:
            let droop = windowBell(u, 0.08, 0.88)
            let exhale = u > 0.45 ? sin(((u - 0.45) / 0.55) * .pi) * 1.6 : 0.0
            return BotAvatarPose(
                bodyDx: CGFloat(-droop * 1.8),
                bodyDy: CGFloat(droop * 6.8 + exhale),
                bodyScaleX: CGFloat(1.0 + droop * 0.085),
                bodyScaleY: CGFloat(1.0 - droop * 0.11),
                bodyRotDeg: CGFloat(-droop * 9.5),
                eyeDy: CGFloat(droop * 3.0),
                eyeStyle: droop > 0.22 ? .chevronSqueeze : .normal
            )

        case .awkwardSweat:
            let env = windowBell(u, 0.06, 0.90)
            let shiver = sin(w * 7.0) * env
            return BotAvatarPose(
                bodyDx: CGFloat(env * 2.6 + shiver * 1.2),
                bodyDy: CGFloat(env * 3.2),
                bodyScaleX: CGFloat(1.0 + env * 0.05),
                bodyScaleY: CGFloat(1.0 - env * 0.075),
                bodyRotDeg: CGFloat(env * 6.5 + shiver * 2.2),
                eyeDx: CGFloat(env * 2.8),
                eyeDy: CGFloat(env * 1.0),
                eyeStyle: env > 0.30 ? .chevronSqueeze : .normal
            )

        case .comfortSway:
            let sway = sin(w)
            let breathe = sin(w * 2.0)
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 3.4),
                bodyDy: CGFloat(1.6 + breathe * 1.4),
                bodyScaleX: CGFloat(1.03 - breathe * 0.025),
                bodyScaleY: CGFloat(1.01 + breathe * 0.025),
                bodyRotDeg: CGFloat(sway * 7.5),
                eyeDx: CGFloat(sway * 1.2),
                eyeDy: CGFloat(0.8 + breathe * 0.6),
                eyeStyle: .gentleComfort
            )

        case .laughRoll:
            let bounce = abs(sin(w * 2.0))
            let rock = sin(w)
            return BotAvatarPose(
                bodyDx: CGFloat(rock * 3.2),
                bodyDy: CGFloat(-bounce * 5.8 + 1.5),
                bodyScaleX: CGFloat(1.0 - bounce * 0.07 + 0.04),
                bodyScaleY: CGFloat(1.0 + bounce * 0.095 - 0.03),
                bodyRotDeg: CGFloat(rock * 12.5),
                eyeDy: CGFloat(-bounce * 1.8),
                eyeStyle: .happyArc
            )

        case .mindBlown:
            let recoil = windowBell(u, 0.04, 0.86)
            let buzz = sin(w * 9.0) * recoil
            return BotAvatarPose(
                bodyDx: CGFloat(buzz * 2.0),
                bodyDy: CGFloat(-recoil * 7.2),
                bodyScaleX: CGFloat(1.0 + recoil * 0.08),
                bodyScaleY: CGFloat(1.0 + recoil * 0.10),
                bodyRotDeg: CGFloat(-recoil * 9.0 + buzz * 3.5),
                eyeDy: CGFloat(-recoil * 1.6),
                eyeStyle: .dizzyRing
            )

        case .debateSeesaw:
            let weigh = sin(w)
            let settle = cos(w * 2.0) * 1.2
            return BotAvatarPose(
                bodyDx: CGFloat(weigh * 4.4),
                bodyDy: CGFloat(abs(weigh) * 1.6 + settle),
                bodyScaleX: CGFloat(1.0 + abs(weigh) * 0.035),
                bodyScaleY: CGFloat(1.0 - abs(weigh) * 0.035),
                bodyRotDeg: CGFloat(weigh * 13.5),
                eyeDx: CGFloat(weigh * 3.6),
                eyeDy: -0.8,
                eyeStyle: .skepticSlant
            )

        case .alertRigid:
            let snap = windowBell(u, 0.04, 0.88)
            let pulse = sin(w * 8.0) * snap
            return BotAvatarPose(
                bodyDx: CGFloat(pulse * 1.1),
                bodyDy: CGFloat(-snap * 4.2),
                bodyScaleX: CGFloat(1.0 - snap * 0.06),
                bodyScaleY: CGFloat(1.0 + snap * 0.09),
                bodyRotDeg: CGFloat(pulse * 2.0),
                eyeDy: CGFloat(-snap * 1.4),
                eyeStyle: .wideSurprise
            )

        case .saluteNod:
            let nod = windowBell(u, 0.08, 0.56)
            let lift = windowBell(u, 0.52, 0.92)
            let dy = nod * 5.6 - lift * 3.2
            return BotAvatarPose(
                bodyDy: CGFloat(dy),
                bodyScaleX: CGFloat(1.0 + nod * 0.075 - lift * 0.04),
                bodyScaleY: CGFloat(1.0 - nod * 0.085 + lift * 0.065),
                bodyRotDeg: CGFloat(nod * 4.5 - lift * 2.5),
                eyeDy: CGFloat(nod * 2.6 - lift * 1.0),
                eyeStyle: lift > 0.35 ? .happyArc : .normal
            )

        case .touchedBlink:
            let lift = sin(w)
            let sway = sin(w * 0.5 + 0.3)
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 2.6),
                bodyDy: CGFloat(-2.4 - abs(lift) * 2.6),
                bodyScaleX: CGFloat(1.0 - abs(lift) * 0.035),
                bodyScaleY: CGFloat(1.0 + abs(lift) * 0.055),
                bodyRotDeg: CGFloat(sway * 7.5),
                eyeDy: -1.2,
                eyeStyle: .heartEyes
            )

        case .cozySway:
            let sway = sin(w)
            let bob = abs(sin(w)) * 2.2
            return BotAvatarPose(
                bodyDx: CGFloat(sway * 3.8),
                bodyDy: CGFloat(-bob + 1.0),
                bodyScaleX: CGFloat(1.0 + abs(sway) * 0.035),
                bodyScaleY: CGFloat(1.0 - abs(sway) * 0.03),
                bodyRotDeg: CGFloat(sway * 9.0),
                eyeDx: CGFloat(sway * 1.6),
                eyeStyle: abs(sway) > 0.32 ? .happyArc : .normal
            )

        case .diffCompare:
            let scan = smoothTriWave(u, -4.4, 4.4, 0.0)
            let nod = windowBell(u, 0.72, 0.96)
            return BotAvatarPose(
                bodyDx: CGFloat(scan * 0.72),
                bodyDy: CGFloat(nod * 3.4),
                bodyScaleX: CGFloat(1.0 + nod * 0.045),
                bodyScaleY: CGFloat(1.0 - nod * 0.05),
                bodyRotDeg: CGFloat(scan * 1.6),
                eyeDx: CGFloat(scan),
                eyeDy: CGFloat(nod * 1.6),
                eyeStyle: .skepticSlant
            )

        case .artSketch:
            let fx = sin(w) * 4.4
            let fy = sin(w * 2.0) * 2.6
            return BotAvatarPose(
                bodyDx: CGFloat(fx),
                bodyDy: CGFloat(fy - 1.2),
                bodyScaleX: CGFloat(1.0 - fy * 0.015),
                bodyScaleY: CGFloat(1.0 + fy * 0.018),
                bodyRotDeg: CGFloat(fx * 2.2),
                eyeDx: CGFloat(fx * 0.65),
                eyeDy: CGFloat(fy * 0.45),
                eyeStyle: .sparkleStar
            )

        case .rollbackRewind:
            let tuck = windowBell(u, 0.06, 0.72)
            let pop = windowBell(u, 0.68, 0.96)
            return BotAvatarPose(
                bodyDx: CGFloat(-tuck * 5.2 + pop * 1.6),
                bodyDy: CGFloat(tuck * 2.4 - pop * 2.2),
                bodyScaleX: CGFloat(1.0 - tuck * 0.06 + pop * 0.04),
                bodyScaleY: CGFloat(1.0 + tuck * 0.05 - pop * 0.04),
                bodyRotDeg: CGFloat(-tuck * 12.5 + pop * 3.5),
                bodySkewX: CGFloat(tuck * 0.08),
                eyeDx: CGFloat(-tuck * 3.2)
            )
        }
    }

    private static func organicBlinkScaleY(clockSec: Double) -> CGFloat {
        let period = 4.1
        let idx = Int(clockSec / period)
        let mod = clockSec.truncatingRemainder(dividingBy: period)
        let local = mod < 0 ? mod + period : mod
        let b1 = blinkPulse(local, center: 3.55, halfWidth: 0.085)
        let b2: CGFloat = (idx % 3 == 1) ? blinkPulse(local, center: 3.80, halfWidth: 0.075) : 1.0
        return min(b1, b2)
    }

    private static func blinkPulse(_ local: Double, center: Double, halfWidth: Double) -> CGFloat {
        let d = abs(local - center)
        if d >= halfWidth { return 1.0 }
        let x = 1.0 - d / halfWidth
        let close = x * x * (3.0 - 2.0 * x)
        return CGFloat(1.0 - close * 0.88)
    }

    private static func easeInOutCubic(_ x: Double) -> Double {
        let t = min(max(x, 0), 1)
        return t < 0.5 ? 4 * t * t * t : 1 - pow(-2 * t + 2, 3) / 2
    }

    private static func smoothBell(_ x: Double) -> Double {
        sin(min(max(x, 0), 1) * .pi)
    }

    private static func windowBell(_ u: Double, _ start: Double, _ end: Double) -> Double {
        guard u > start && u < end && end > start else { return 0 }
        return pow(sin(((u - start) / (end - start)) * .pi), 1.2)
    }

    private static func dampedWave(_ x: Double, freq: Double, decay: Double) -> Double {
        let t = min(max(x, 0), 1)
        return sin(t * freq * tau) * exp(-t * decay)
    }

    private static func smoothTriWave(_ u: Double, _ a: Double, _ b: Double, _ c: Double) -> Double {
        if u < 0.34 { return a + (b - a) * easeInOutCubic(u / 0.34) }
        if u < 0.68 { return b + (c - b) * easeInOutCubic((u - 0.34) / 0.34) }
        return c + (a - c) * easeInOutCubic((u - 0.68) / 0.32)
    }
}

/// Stateful silky-smooth exponential pose-blending controller for SwiftUI `BotAvatarView`.
@MainActor
final class BotAvatarMotionState {
    var mood: BotAvatarMood = .idle
    var currentAction: BotAvatarAction = .idleBreathe
    var currentPose: BotAvatarPose = .neutral
    var directAction: BotAvatarAction?
    var directEye: BotAvatarEyeStyle?
    var lastActiveAction: BotAvatarAction?
    var lastActiveEye: BotAvatarEyeStyle?

    private var lastSampleDate: Date?
    private var clockSec: Double = 0
    private var actionElapsedSec: Double = 0
    private var nextRotateAtSec: Double = 4.2
    private var poolCursor: Int = 0
    private var phaseSeedApplied: Bool = false

    private var oneShotAction: BotAvatarAction?
    private var oneShotEye: BotAvatarEyeStyle?
    private var oneShotElapsedSec: Double = 0
    private var oneShotRemainingSec: Double = 0
    private var recentPokeHistory: [BotAvatarAction] = []

    // Additive streaming punctuation micro-cadence
    private var cadenceTiltDeg: Double = 0
    private var cadenceBounceDy: Double = 0
    private var cadenceSlowRemainingSec: Double = 0

    var isActivelyAnimating: Bool {
        mood != .idle || directAction != nil || oneShotAction != nil || currentPose.maxDeltaFromNeutral > 0.04
    }

    var hasActiveOneShot: Bool {
        oneShotAction != nil
    }

    func resetAfterPause() {
        lastSampleDate = nil
        if oneShotAction == nil {
            currentPose = .neutral
        }
    }

    func applyPhaseSeed(_ seedKey: String?) {
        guard !phaseSeedApplied, let seedKey, !seedKey.isEmpty else { return }
        phaseSeedApplied = true
        var h: UInt64 = 5381
        for b in seedKey.utf8 {
            h = ((h &<< 5) &+ h) &+ UInt64(b)
        }
        let v = Int(h % 997)
        clockSec = Double(v % 97) * 0.19
        poolCursor = v % 11
        actionElapsedSec = Double(v % 31) * 0.14
        nextRotateAtSec = 2.6 + Double(v % 23) * 0.18
    }

    func syncLiveExpression(action: BotAvatarAction?, eye: BotAvatarEyeStyle?) {
        guard directAction != action || directEye != eye else { return }
        let changed = directAction != action
        directAction = action
        directEye = eye
        if let action {
            currentAction = action
            lastActiveAction = action
            lastActiveEye = eye
            if changed {
                actionElapsedSec = 0
            }
        } else if let eye {
            lastActiveEye = eye
        }
    }

    func pulseSpeechPunctuation(_ ch: Character) {
        switch ch {
        case "?", "？":
            cadenceTiltDeg = cadenceTiltDeg >= 0 ? 6.5 : -6.5
        case "!", "！":
            cadenceBounceDy = -3.4
        case "…":
            cadenceSlowRemainingSec = 0.65
        default:
            break
        }
    }

    func syncMood(_ nextMood: BotAvatarMood) {
        guard mood != nextMood else { return }
        let prev = mood
        mood = nextMood
        let pool = BotAvatarMotionEngine.actions(for: nextMood)
        if !pool.isEmpty && directAction == nil {
            poolCursor = (poolCursor + 1) % pool.count
            currentAction = pool[poolCursor]
            if nextMood != .idle && nextMood != .aliveIdle {
                lastActiveAction = currentAction
            }
            actionElapsedSec = 0
            nextRotateAtSec = max(3.0, currentAction.naturalCycleSec * 1.65)
            if nextMood == .typing,
               (prev == .thinking || prev == .reading || prev == .searching),
               oneShotAction == nil {
                triggerOneShot(.eurekaSpark, durationSec: 0.78)
            }
        }
    }

    func triggerOneShot(_ action: BotAvatarAction, durationSec: Double? = nil, eyeOverride: BotAvatarEyeStyle? = nil) {
        oneShotAction = action
        oneShotEye = eyeOverride
        oneShotElapsedSec = 0
        oneShotRemainingSec = max(0.6, durationSec ?? action.naturalCycleSec)
        currentAction = action
        lastSampleDate = nil
    }

    @discardableResult
    func triggerRandomFunAction() -> BotAvatarAction {
        let pool = BotAvatarMotionEngine.interactivePokePool
        let candidates = pool.filter { !recentPokeHistory.contains($0) }
        let chosen = (candidates.isEmpty ? pool : candidates).randomElement() ?? .jellyWiggle
        recentPokeHistory.append(chosen)
        if recentPokeHistory.count > 10 {
            recentPokeHistory.removeFirst()
        }
        let dur = min(max(chosen.naturalCycleSec, 1.5), 2.6)
        triggerOneShot(chosen, durationSec: dur)
        return chosen
    }

    func samplePose(at date: Date) -> BotAvatarPose {
        let dt: Double
        if let prev = lastSampleDate {
            dt = min(max(date.timeIntervalSince(prev), 0.001), 0.06)
        } else {
            dt = 1.0 / 120.0
        }
        lastSampleDate = date
        let tempoScale: Double
        if cadenceSlowRemainingSec > 0 {
            cadenceSlowRemainingSec = max(0, cadenceSlowRemainingSec - dt)
            tempoScale = 0.72
        } else {
            tempoScale = 1.0
        }
        clockSec += dt
        let effDt = dt * tempoScale

        var target: BotAvatarPose
        if let act = oneShotAction {
            oneShotElapsedSec += dt
            oneShotRemainingSec -= dt
            target = BotAvatarMotionEngine.evaluate(action: act, tSec: oneShotElapsedSec, globalClockSec: clockSec, eyeOverride: oneShotEye)
            if oneShotRemainingSec <= 0 {
                oneShotAction = nil
                oneShotEye = nil
                if let dir = directAction {
                    currentAction = dir
                    actionElapsedSec = 0
                } else {
                    let pool = BotAvatarMotionEngine.actions(for: mood)
                    if !pool.isEmpty {
                        currentAction = pool[poolCursor % pool.count]
                        actionElapsedSec = 0
                    }
                }
            }
        } else if let dir = directAction {
            actionElapsedSec += effDt
            currentAction = dir
            target = BotAvatarMotionEngine.evaluate(action: dir, tSec: actionElapsedSec, globalClockSec: clockSec, eyeOverride: directEye)
        } else if mood == .idle {
            target = .neutral
        } else {
            actionElapsedSec += effDt
            let pool = BotAvatarMotionEngine.actions(for: mood)
            if pool.count > 1 && actionElapsedSec >= nextRotateAtSec {
                poolCursor = (poolCursor + 1) % pool.count
                currentAction = pool[poolCursor]
                actionElapsedSec = 0
                nextRotateAtSec = max(3.2, currentAction.naturalCycleSec * 1.75)
            }
            target = BotAvatarMotionEngine.evaluate(action: currentAction, tSec: actionElapsedSec, globalClockSec: clockSec, eyeOverride: directEye)
        }

        if abs(cadenceTiltDeg) > 0.05 || abs(cadenceBounceDy) > 0.05 {
            target.bodyRotDeg += CGFloat(cadenceTiltDeg)
            target.bodyDy += CGFloat(cadenceBounceDy)
            cadenceTiltDeg *= exp(-dt * 6.5)
            cadenceBounceDy *= exp(-dt * 8.0)
        } else {
            cadenceTiltDeg = 0
            cadenceBounceDy = 0
        }

        let blendSpeed = (mood == .idle && directAction == nil && oneShotAction == nil) ? 14.0 : 13.0
        let alpha = CGFloat(1.0 - exp(-dt * blendSpeed))
        currentPose = currentPose.lerped(to: target, factor: alpha)
        if mood == .idle && directAction == nil && oneShotAction == nil && currentPose.maxDeltaFromNeutral <= 0.04 {
            currentPose = .neutral
        }
        return currentPose
    }
}
