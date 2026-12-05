package com.nexusai.app.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Semantic avatar states driven by live Bot chat activity, completion, reactions, and profile presence. */
enum class BotAvatarMood {
    IDLE,
    ALIVE_IDLE,
    ACKNOWLEDGED,
    THINKING,
    TYPING,
    WAITING,
    READING,
    SEARCHING,
    CODING,
    COMMAND,
    TESTING,
    BUILDING,
    BROWSING,
    DISPATCHING,
    CELEBRATING,
    LOVED,
}

/** Procedural vector eye silhouettes rendered natively inside the 100×100 mascot space. */
enum class BotAvatarEyeStyle(val wireKey: String) {
    NORMAL("normal"),
    HAPPY_ARC("happy_arc"),
    SPARKLE_STAR("sparkle_star"),
    CHEVRON_SQUEEZE("chevron_squeeze"),
    SLEEPY_LINE("sleepy_line"),
    HEART_EYES("heart_eyes"),
    WIDE_SURPRISE("wide_surprise"),
    SKEPTIC_SLANT("skeptic_slant"),
    DIZZY_RING("dizzy_ring"),
    GENTLE_COMFORT("gentle_comfort"),
    ;

    companion object {
        private val byKey: Map<String, BotAvatarEyeStyle> = entries.associateBy { it.wireKey }

        fun fromWireKey(raw: String?): BotAvatarEyeStyle? {
            val k = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            if (k.isEmpty()) return null
            byKey[k]?.let { return it }
            return when (k) {
                "happy", "arc", "smile" -> HAPPY_ARC
                "sparkle", "star" -> SPARKLE_STAR
                "chevron", "squeeze", "wince" -> CHEVRON_SQUEEZE
                "sleepy", "tired" -> SLEEPY_LINE
                "heart", "love" -> HEART_EYES
                "wide", "surprise", "alert" -> WIDE_SURPRISE
                "skeptic", "slant", "squint" -> SKEPTIC_SLANT
                "dizzy", "shock" -> DIZZY_RING
                "gentle", "comfort", "warm" -> GENTLE_COMFORT
                else -> null
            }
        }
    }
}

/**
 * 54 hand-crafted, silky kinetic actions for the 50 borderless animal mascots.
 * Covers both 20+ live work states and text-content emotional expressions, composable with 10 vector eye styles.
 */
enum class BotAvatarAction(
    val labelZh: String,
    val labelEn: String,
    val naturalCycleSec: Double,
    val wireKey: String,
) {
    // A. Acknowledge & Greeting (5)
    PERK_UP("机灵竖耳", "Perking Up", 1.5, "perk_up"),
    WINK_GREET("俏皮眨眼", "Playful Wink", 1.7, "wink_greet"),
    HAPPY_NOD("元气点头", "Happy Nod", 1.4, "happy_nod"),
    EXCITED_HOP("开心小跳", "Excited Hop", 1.5, "excited_hop"),
    BOW_POLITE("礼貌微躬", "Polite Bow", 1.8, "bow_polite"),

    // B. Thinking & Reasoning (8)
    PONDER_GAZE("托腮沉思", "Deep Ponder", 3.6, "ponder_gaze"),
    EYES_DART_ANALYZE("高速权衡", "Quick Analysis", 2.8, "eyes_dart_analyze"),
    HEAD_TILT_CURIOUS("歪头杀", "Curious Tilt", 2.6, "head_tilt_curious"),
    SQUINT_SUSPICIOUS("眯眼审视", "Close Inspection", 2.8, "squint_suspicious"),
    CHIN_SWAY("慢摇琢磨", "Thoughtful Sway", 3.2, "chin_sway"),
    DEEP_BREATH("深吸酝酿", "Deep Breath", 3.4, "deep_breath"),
    EUREKA_SPARK("灵光一现", "Eureka Spark", 1.8, "eureka_spark"),
    BRAIN_ORBIT("脑洞转圈", "Brainstorm Orbit", 3.0, "brain_orbit"),

    // C. Tool Craft & Working (9)
    BOOK_SCAN("逐行翻阅", "Line-by-Line Scan", 2.4, "book_scan"),
    DETECTIVE_SEARCH("侦探检索", "Detective Search", 2.6, "detective_search"),
    CODE_CRAFT("专注敲码", "Code Crafting", 2.2, "code_craft"),
    TERMINAL_RHYTHM("终端节拍", "Terminal Rhythm", 2.0, "terminal_rhythm"),
    TEST_LAB_CHECK("实验核对", "Lab Verification", 2.4, "test_lab_check"),
    BUILD_HAMMER("精工打磨", "Precision Build", 1.9, "build_hammer"),
    WEB_SURF_FLOAT("冲浪查资料", "Web Surfing", 2.8, "web_surf_float"),
    DISPATCH_CONDUCT("指挥调度", "Orchestrating", 2.6, "dispatch_conduct"),
    SPEED_ZIP("极速冲刺", "Turbo Sprint", 1.8, "speed_zip"),

    // D. Typing & Expressing (5)
    TYPING_GROOVE("丝滑打字", "Smooth Typing", 2.0, "typing_groove"),
    CHATTER_BOUNCE("娓娓道来", "Lively Chatter", 2.2, "chatter_bounce"),
    WHISPER_LEAN("悄悄靠近", "Whisper Lean", 2.6, "whisper_lean"),
    SYNC_WAVE("轻盈哼歌", "Humming Along", 2.6, "sync_wave"),
    DOUBLE_WINK_PLAYFUL("左右电眼", "Double Wink", 2.0, "double_wink_playful"),

    // E. Waiting, Celebration & Playful Reactions (8)
    WAIT_PEEK("乖巧探头", "Patient Peek", 2.6, "wait_peek"),
    WAIT_TAP_SWAY("乖巧晃悠", "Gentle Sway", 2.8, "wait_tap_sway"),
    CELEBRATE_CHEER("欢呼雀跃", "Joyful Cheer", 1.7, "celebrate_cheer"),
    HAPPY_SPIN_POP("开心摇摆", "Happy Wiggle", 1.8, "happy_spin_pop"),
    LOVE_SWOON("害羞开心", "Blushing Joy", 2.0, "love_swoon"),
    JELLY_WIGGLE("Q弹果冻晃", "Jelly Wobble", 1.6, "jelly_wiggle"),
    GIGGLE_SHIVER("咯咯偷笑", "Playful Giggle", 1.7, "giggle_shiver"),
    SURPRISE_BOING("吓一跳弹起", "Surprise Boing", 1.6, "surprise_boing"),

    // F. Idle Life & Quirks (5)
    IDLE_BREATHE("静谧呼吸", "Calm Breathing", 4.2, "idle_breathe"),
    COZY_DOZE("打个小盹", "Cozy Catnap", 3.4, "cozy_doze"),
    SNEEZE_POP("阿嚏！", "Achoo!", 2.2, "sneeze_pop"),
    SHY_PEEK("害羞躲猫猫", "Shy Peekaboo", 2.6, "shy_peek"),
    STRETCH_YAWN("伸大懒腰", "Big Stretch", 2.8, "stretch_yawn"),

    // G. High-Clarity Work & Content Expressions (14)
    HEAD_SHAKE_NO("明确摇头", "Firm Head Shake", 1.6, "head_shake_no"),
    FACEPALM_SIGH("叹气捂脸", "Facepalm Sigh", 2.5, "facepalm_sigh"),
    AWKWARD_SWEAT("尴尬擦汗", "Awkward Sweat", 2.0, "awkward_sweat"),
    COMFORT_SWAY("温柔安慰", "Warm Comfort", 3.2, "comfort_sway"),
    LAUGH_ROLL("前仰后合大笑", "Roaring Laugh", 1.6, "laugh_roll"),
    MIND_BLOWN("大受震撼", "Mind Blown", 1.9, "mind_blown"),
    DEBATE_SEESAW("左右权衡", "Weighing Options", 2.6, "debate_seesaw"),
    ALERT_RIGID("警觉紧绷", "High Alert", 1.8, "alert_rigid"),
    SALUTE_NOD("干脆确认", "Crisp Salute", 1.5, "salute_nod"),
    TOUCHED_BLINK("暖心感动", "Heartfelt Glow", 2.4, "touched_blink"),
    COZY_SWAY("惬意慢晃", "Cozy Groove", 3.0, "cozy_sway"),
    DIFF_COMPARE("左右审阅", "Diff Review", 2.4, "diff_compare"),
    ART_SKETCH("灵感创作", "Creative Sketch", 2.5, "art_sketch"),
    ROLLBACK_REWIND("时光回溯", "Time Rewind", 2.0, "rollback_rewind"),
    ;

    val label: String
        get() = L(labelZh, labelEn)

    companion object {
        private val byKey: Map<String, BotAvatarAction> = entries.associateBy { it.wireKey }

        fun fromWireKey(raw: String?): BotAvatarAction? {
            val k = raw?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            if (k.isEmpty()) return null
            return byKey[k]
        }
    }
}

/** Full 2D mascot animation rig pose in 100×100 artwork space. */
data class BotAvatarPose(
    val bodyDx: Float = 0f,
    val bodyDy: Float = 0f,
    val bodyScaleX: Float = 1f,
    val bodyScaleY: Float = 1f,
    val bodyRotDeg: Float = 0f,
    val bodySkewX: Float = 0f,
    val eyeDx: Float = 0f,
    val eyeDy: Float = 0f,
    val leftEyeScaleX: Float = 1f,
    val leftEyeScaleY: Float = 1f,
    val rightEyeScaleX: Float = 1f,
    val rightEyeScaleY: Float = 1f,
    val leftEyeRotDeg: Float = 0f,
    val rightEyeRotDeg: Float = 0f,
    val leftEyeDy: Float = 0f,
    val rightEyeDy: Float = 0f,
    val eyeStyle: BotAvatarEyeStyle = BotAvatarEyeStyle.NORMAL,
) {
    fun lerpTo(target: BotAvatarPose, t: Float): BotAvatarPose {
        val k = t.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b - a) * k
        return BotAvatarPose(
            bodyDx = mix(bodyDx, target.bodyDx),
            bodyDy = mix(bodyDy, target.bodyDy),
            bodyScaleX = mix(bodyScaleX, target.bodyScaleX),
            bodyScaleY = mix(bodyScaleY, target.bodyScaleY),
            bodyRotDeg = mix(bodyRotDeg, target.bodyRotDeg),
            bodySkewX = mix(bodySkewX, target.bodySkewX),
            eyeDx = mix(eyeDx, target.eyeDx),
            eyeDy = mix(eyeDy, target.eyeDy),
            leftEyeScaleX = mix(leftEyeScaleX, target.leftEyeScaleX),
            leftEyeScaleY = mix(leftEyeScaleY, target.leftEyeScaleY),
            rightEyeScaleX = mix(rightEyeScaleX, target.rightEyeScaleX),
            rightEyeScaleY = mix(rightEyeScaleY, target.rightEyeScaleY),
            leftEyeRotDeg = mix(leftEyeRotDeg, target.leftEyeRotDeg),
            rightEyeRotDeg = mix(rightEyeRotDeg, target.rightEyeRotDeg),
            leftEyeDy = mix(leftEyeDy, target.leftEyeDy),
            rightEyeDy = mix(rightEyeDy, target.rightEyeDy),
            eyeStyle = if (k > 0.35f) target.eyeStyle else eyeStyle,
        )
    }

    fun maxDeltaFromNeutral(): Float = maxOf(
        abs(bodyDx),
        abs(bodyDy),
        abs(bodyScaleX - 1f) * 24f,
        abs(bodyScaleY - 1f) * 24f,
        abs(bodyRotDeg) * 0.5f,
        abs(bodySkewX) * 24f,
        abs(eyeDx),
        abs(eyeDy),
        abs(leftEyeScaleY - 1f) * 12f,
        abs(rightEyeScaleY - 1f) * 12f,
        if (eyeStyle != BotAvatarEyeStyle.NORMAL) 1f else 0f,
    )

    companion object {
        val NEUTRAL = BotAvatarPose()
    }
}

/** Pure deterministic kinetic choreography evaluator for all 54 mascot actions. */
object BotAvatarMotionEngine {

    private val TAU = 2.0 * PI

    /** Playful actions suitable for tap-to-poke interactive showcases (excludes pure static breathe). */
    val interactivePokePool: List<BotAvatarAction> = BotAvatarAction.entries.filter {
        it != BotAvatarAction.IDLE_BREATHE
    }

    fun actionsForMood(mood: BotAvatarMood): List<BotAvatarAction> = when (mood) {
        BotAvatarMood.IDLE -> emptyList()
        BotAvatarMood.ALIVE_IDLE -> listOf(
            BotAvatarAction.IDLE_BREATHE,
            BotAvatarAction.IDLE_BREATHE,
            BotAvatarAction.IDLE_BREATHE,
            BotAvatarAction.HEAD_TILT_CURIOUS,
            BotAvatarAction.WINK_GREET,
            BotAvatarAction.COZY_SWAY,
            BotAvatarAction.COZY_DOZE,
            BotAvatarAction.SHY_PEEK,
            BotAvatarAction.STRETCH_YAWN,
            BotAvatarAction.PERK_UP,
        )
        BotAvatarMood.ACKNOWLEDGED -> listOf(
            BotAvatarAction.PERK_UP,
            BotAvatarAction.WINK_GREET,
            BotAvatarAction.HAPPY_NOD,
            BotAvatarAction.EXCITED_HOP,
            BotAvatarAction.BOW_POLITE,
        )
        BotAvatarMood.THINKING -> listOf(
            BotAvatarAction.PONDER_GAZE,
            BotAvatarAction.HEAD_TILT_CURIOUS,
            BotAvatarAction.EYES_DART_ANALYZE,
            BotAvatarAction.CHIN_SWAY,
            BotAvatarAction.SQUINT_SUSPICIOUS,
            BotAvatarAction.BRAIN_ORBIT,
            BotAvatarAction.DEEP_BREATH,
        )
        BotAvatarMood.READING -> listOf(
            BotAvatarAction.BOOK_SCAN,
            BotAvatarAction.SQUINT_SUSPICIOUS,
            BotAvatarAction.HEAD_TILT_CURIOUS,
        )
        BotAvatarMood.SEARCHING -> listOf(
            BotAvatarAction.DETECTIVE_SEARCH,
            BotAvatarAction.EYES_DART_ANALYZE,
            BotAvatarAction.BOOK_SCAN,
        )
        BotAvatarMood.CODING -> listOf(
            BotAvatarAction.CODE_CRAFT,
            BotAvatarAction.TYPING_GROOVE,
            BotAvatarAction.EUREKA_SPARK,
        )
        BotAvatarMood.COMMAND -> listOf(
            BotAvatarAction.TERMINAL_RHYTHM,
            BotAvatarAction.SPEED_ZIP,
            BotAvatarAction.CODE_CRAFT,
        )
        BotAvatarMood.TESTING -> listOf(
            BotAvatarAction.TEST_LAB_CHECK,
            BotAvatarAction.SQUINT_SUSPICIOUS,
            BotAvatarAction.HAPPY_NOD,
        )
        BotAvatarMood.BUILDING -> listOf(
            BotAvatarAction.BUILD_HAMMER,
            BotAvatarAction.TERMINAL_RHYTHM,
            BotAvatarAction.SPEED_ZIP,
        )
        BotAvatarMood.BROWSING -> listOf(
            BotAvatarAction.WEB_SURF_FLOAT,
            BotAvatarAction.DETECTIVE_SEARCH,
            BotAvatarAction.BRAIN_ORBIT,
        )
        BotAvatarMood.DISPATCHING -> listOf(
            BotAvatarAction.DISPATCH_CONDUCT,
            BotAvatarAction.EYES_DART_ANALYZE,
            BotAvatarAction.SPEED_ZIP,
        )
        BotAvatarMood.TYPING -> listOf(
            BotAvatarAction.TYPING_GROOVE,
            BotAvatarAction.CHATTER_BOUNCE,
            BotAvatarAction.SYNC_WAVE,
            BotAvatarAction.WHISPER_LEAN,
            BotAvatarAction.DOUBLE_WINK_PLAYFUL,
        )
        BotAvatarMood.WAITING -> listOf(
            BotAvatarAction.WAIT_PEEK,
            BotAvatarAction.WAIT_TAP_SWAY,
            BotAvatarAction.HEAD_TILT_CURIOUS,
        )
        BotAvatarMood.CELEBRATING -> listOf(
            BotAvatarAction.CELEBRATE_CHEER,
            BotAvatarAction.HAPPY_SPIN_POP,
            BotAvatarAction.WINK_GREET,
            BotAvatarAction.GIGGLE_SHIVER,
        )
        BotAvatarMood.LOVED -> listOf(
            BotAvatarAction.LOVE_SWOON,
            BotAvatarAction.GIGGLE_SHIVER,
            BotAvatarAction.HAPPY_SPIN_POP,
            BotAvatarAction.DOUBLE_WINK_PLAYFUL,
        )
    }

    /** Maps live Chinese activity text + Bot run state to a fine-grained semantic BotAvatarMood. */
    fun resolveMoodForActivity(
        isRunning: Boolean,
        isWaiting: Boolean,
        liveStatusText: String?,
        activityLabel: String?,
        hasThinking: Boolean,
        hasStreamingText: Boolean,
        hasProcessSteps: Boolean,
    ): BotAvatarMood {
        if (isWaiting) return BotAvatarMood.WAITING
        if (!isRunning) return BotAvatarMood.IDLE
        if (hasStreamingText) return BotAvatarMood.TYPING
        val phrase = listOfNotNull(activityLabel, liveStatusText)
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
            .lowercase()
        return when {
            phrase == "已读" || phrase.contains("已读") || phrase == "seen" || phrase.contains("acknowledged") -> BotAvatarMood.ACKNOWLEDGED
            phrase.contains("查资料") || phrase.contains("联网") || phrase.contains("网页") || phrase.contains("web") || phrase.contains("brows") -> BotAvatarMood.BROWSING
            phrase.contains("测试") || phrase.contains("test") -> BotAvatarMood.TESTING
            phrase.contains("构建") || phrase.contains("编译") || phrase.contains("打包") || phrase.contains("build") || phrase.contains("compil") -> BotAvatarMood.BUILDING
            phrase.contains("修改") || phrase.contains("编辑") || phrase.contains("写入") || phrase.contains("edit") || phrase.contains("write") || phrase.contains("modify") -> BotAvatarMood.CODING
            phrase.contains("翻看") || phrase.contains("读取") || phrase.contains("查看") || phrase.contains("read") -> BotAvatarMood.READING
            phrase.contains("检索") || phrase.contains("搜索") || phrase.contains("查找") || phrase.contains("search") || phrase.contains("grep") -> BotAvatarMood.SEARCHING
            phrase.contains("执行命令") || phrase.contains("终端") || phrase.contains("shell") || phrase.contains("命令") || phrase.contains("command") || phrase.contains("terminal") -> BotAvatarMood.COMMAND
            phrase.contains("拆解") || phrase.contains("派单") || phrase.contains("工单") || phrase.contains("协调") || phrase.contains("汇总") || phrase.contains("dispatch") || phrase.contains("ticket") -> BotAvatarMood.DISPATCHING
            phrase.contains("正在输入") || phrase.contains("回复") || phrase.contains("typing") || phrase.contains("replying") -> BotAvatarMood.TYPING
            phrase.contains("思考") || phrase.contains("梳理") || phrase.contains("分析") || phrase.contains("规划") || phrase.contains("think") || phrase.contains("organiz") || phrase.contains("analyz") || phrase.contains("plan") -> BotAvatarMood.THINKING
            hasThinking -> BotAvatarMood.THINKING
            hasProcessSteps -> BotAvatarMood.CODING
            else -> BotAvatarMood.TYPING
        }
    }

    /**
     * Picks a tone-matched closing afterglow when a turn transitions from RUNNING -> IDLE
     * so errors, apologies, warnings, and comforting replies never trigger blind cheering.
     */
    fun resolveCompletionAfterglow(
        lastAction: BotAvatarAction?,
        lastEye: BotAvatarEyeStyle?,
        failedOrInterrupted: Boolean,
    ): Pair<BotAvatarAction, BotAvatarEyeStyle?> {
        if (failedOrInterrupted) {
            return BotAvatarAction.FACEPALM_SIGH to BotAvatarEyeStyle.CHEVRON_SQUEEZE
        }
        return when (lastAction) {
            BotAvatarAction.COMFORT_SWAY -> BotAvatarAction.COMFORT_SWAY to BotAvatarEyeStyle.GENTLE_COMFORT
            BotAvatarAction.FACEPALM_SIGH -> BotAvatarAction.FACEPALM_SIGH to BotAvatarEyeStyle.CHEVRON_SQUEEZE
            BotAvatarAction.AWKWARD_SWEAT -> BotAvatarAction.AWKWARD_SWEAT to BotAvatarEyeStyle.CHEVRON_SQUEEZE
            BotAvatarAction.HEAD_SHAKE_NO -> BotAvatarAction.HEAD_SHAKE_NO to (lastEye ?: BotAvatarEyeStyle.NORMAL)
            BotAvatarAction.ALERT_RIGID -> BotAvatarAction.ALERT_RIGID to BotAvatarEyeStyle.WIDE_SURPRISE
            BotAvatarAction.COZY_DOZE -> BotAvatarAction.COZY_DOZE to BotAvatarEyeStyle.SLEEPY_LINE
            BotAvatarAction.MIND_BLOWN -> BotAvatarAction.SURPRISE_BOING to BotAvatarEyeStyle.DIZZY_RING
            BotAvatarAction.LAUGH_ROLL, BotAvatarAction.GIGGLE_SHIVER -> BotAvatarAction.LAUGH_ROLL to BotAvatarEyeStyle.HAPPY_ARC
            BotAvatarAction.LOVE_SWOON, BotAvatarAction.TOUCHED_BLINK -> BotAvatarAction.TOUCHED_BLINK to BotAvatarEyeStyle.HEART_EYES
            BotAvatarAction.EUREKA_SPARK -> BotAvatarAction.EUREKA_SPARK to BotAvatarEyeStyle.SPARKLE_STAR
            BotAvatarAction.CELEBRATE_CHEER, BotAvatarAction.HAPPY_SPIN_POP -> BotAvatarAction.CELEBRATE_CHEER to BotAvatarEyeStyle.HAPPY_ARC
            BotAvatarAction.HEAD_TILT_CURIOUS -> BotAvatarAction.HEAD_TILT_CURIOUS to BotAvatarEyeStyle.NORMAL
            BotAvatarAction.COZY_SWAY -> BotAvatarAction.COZY_SWAY to BotAvatarEyeStyle.HAPPY_ARC
            BotAvatarAction.DEBATE_SEESAW, BotAvatarAction.DIFF_COMPARE -> BotAvatarAction.SALUTE_NOD to BotAvatarEyeStyle.NORMAL
            else -> BotAvatarAction.SALUTE_NOD to (lastEye ?: BotAvatarEyeStyle.HAPPY_ARC)
        }
    }

    /** Evaluates the instantaneous smooth pose for any of the 54 actions at continuous time [tSec], optionally composing [eyeOverride]. */
    fun evaluate(
        action: BotAvatarAction,
        tSec: Double,
        globalClockSec: Double = tSec,
        eyeOverride: BotAvatarEyeStyle? = null,
    ): BotAvatarPose {
        val period = action.naturalCycleSec.coerceAtLeast(0.8)
        val u = ((tSec % period) + period) % period / period // normalized [0, 1)
        var raw = evaluateRaw(action, u, tSec)
        if (eyeOverride != null && eyeOverride != BotAvatarEyeStyle.NORMAL) {
            raw = raw.copy(eyeStyle = eyeOverride)
        }

        // Layer organic double-harmonic natural blinking on NORMAL-eye actions that don't already blink/wink
        val suppressAutoBlink = raw.eyeStyle != BotAvatarEyeStyle.NORMAL ||
            raw.leftEyeScaleY < 0.7f ||
            raw.rightEyeScaleY < 0.7f
        if (suppressAutoBlink) return raw

        val blinkFactor = organicBlinkScaleY(globalClockSec)
        if (blinkFactor >= 0.995f) return raw
        return raw.copy(
            leftEyeScaleY = raw.leftEyeScaleY * blinkFactor,
            rightEyeScaleY = raw.rightEyeScaleY * blinkFactor,
        )
    }

    private fun evaluateRaw(action: BotAvatarAction, u: Double, t: Double): BotAvatarPose {
        val w = u * TAU
        return when (action) {
            // ---------- A. Acknowledge & Greeting ----------
            BotAvatarAction.PERK_UP -> {
                // Anticipation squish (0..0.18), snappy perk up (0.18..0.52), damped jelly settle (0.52..1)
                val dy = when {
                    u < 0.18 -> smoothBell(u / 0.18) * 3.0
                    u < 0.52 -> -sin(((u - 0.18) / 0.34) * PI) * 6.8
                    else -> dampedWave((u - 0.52) / 0.48, freq = 2.0, decay = 4.5) * 2.2
                }
                val stretch = -dy * 0.017
                val eyePop = if (u in 0.20..0.58) 1f + sin(((u - 0.20) / 0.38) * PI).toFloat() * 0.16f else 1f
                BotAvatarPose(
                    bodyDy = dy.toFloat(),
                    bodyScaleX = (1.0 - stretch * 0.75).toFloat(),
                    bodyScaleY = (1.0 + stretch).toFloat(),
                    eyeDy = (dy * 0.35 - 0.8).toFloat(),
                    leftEyeScaleX = eyePop,
                    leftEyeScaleY = eyePop,
                    rightEyeScaleX = eyePop,
                    rightEyeScaleY = eyePop,
                )
            }

            BotAvatarAction.WINK_GREET -> {
                val env = windowBell(u, 0.12, 0.86)
                val wink = windowBell(u, 0.24, 0.70)
                val tilt = env * 9.5
                val hop = -sin(env * PI) * 2.4
                BotAvatarPose(
                    bodyDx = (env * 1.4).toFloat(),
                    bodyDy = hop.toFloat(),
                    bodyScaleX = (1.0 - hop * 0.012).toFloat(),
                    bodyScaleY = (1.0 + hop * 0.014).toFloat(),
                    bodyRotDeg = tilt.toFloat(),
                    eyeDx = (env * 1.2).toFloat(),
                    eyeDy = (-env * 0.6).toFloat(),
                    rightEyeScaleY = (1.0 - wink * 0.86).toFloat(),
                    rightEyeScaleX = (1.0 + wink * 0.14).toFloat(),
                    rightEyeDy = (wink * 1.0).toFloat(),
                )
            }

            BotAvatarAction.HAPPY_NOD -> {
                // Two crisp upbeat elastic nods
                val nod1 = windowBell(u, 0.06, 0.46)
                val nod2 = windowBell(u, 0.48, 0.88)
                val n = max(nod1, nod2)
                val dy = n * 4.4 - sin(w) * 0.5
                BotAvatarPose(
                    bodyDy = dy.toFloat(),
                    bodyScaleX = (1.0 + n * 0.065).toFloat(),
                    bodyScaleY = (1.0 - n * 0.075).toFloat(),
                    bodyRotDeg = (sin(w) * 2.5).toFloat(),
                    eyeDy = (n * 2.2).toFloat(),
                    eyeStyle = if (n > 0.52) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.EXCITED_HOP -> {
                val squat = windowBell(u, 0.0, 0.22)
                val air = windowBell(u, 0.20, 0.66)
                val land = windowBell(u, 0.62, 0.90)
                val dy = squat * 3.8 - air * 8.2 + land * 2.6
                val sy = 1.0 - squat * 0.10 + air * 0.11 - land * 0.09
                val sx = 1.0 / sy.pow(0.8)
                BotAvatarPose(
                    bodyDy = dy.toFloat(),
                    bodyScaleX = sx.toFloat(),
                    bodyScaleY = sy.toFloat(),
                    bodyRotDeg = (sin(air * TAU) * 5.0).toFloat(),
                    eyeDy = (dy * 0.32).toFloat(),
                    eyeStyle = if (air > 0.35) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.BOW_POLITE -> {
                val bow = windowBell(u, 0.12, 0.84)
                BotAvatarPose(
                    bodyDy = (bow * 4.6).toFloat(),
                    bodyScaleX = (1.0 + bow * 0.055).toFloat(),
                    bodyScaleY = (1.0 - bow * 0.095).toFloat(),
                    bodyRotDeg = (bow * 6.5).toFloat(),
                    bodySkewX = (bow * 0.06).toFloat(),
                    eyeDy = (bow * 2.8).toFloat(),
                    eyeStyle = if (bow > 0.35) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            // ---------- B. Thinking & Reasoning ----------
            BotAvatarAction.PONDER_GAZE -> {
                val breath = sin(w)
                val drift = sin(w * 0.5 + 0.4)
                BotAvatarPose(
                    bodyDy = (breath * 1.1).toFloat(),
                    bodyScaleX = (1.0 - breath * 0.02).toFloat(),
                    bodyScaleY = (1.0 + breath * 0.024).toFloat(),
                    bodyRotDeg = (6.5 + drift * 3.0).toFloat(),
                    eyeDx = (2.8 + cos(w) * 0.9).toFloat(),
                    eyeDy = (-2.6 + sin(w) * 0.6).toFloat(),
                    leftEyeScaleY = 0.92f,
                    rightEyeScaleY = 0.96f,
                )
            }

            BotAvatarAction.EYES_DART_ANALYZE -> {
                // Smooth stepped gaze: upper-left -> upper-right -> center-up -> left
                val gazeX = smoothTriWave(u, -3.6, 3.6, 0.0)
                val gazeY = -1.8 + sin(w * 2.0) * 1.2
                BotAvatarPose(
                    bodyDx = (gazeX * 0.35).toFloat(),
                    bodyDy = (sin(w) * 0.8).toFloat(),
                    bodyRotDeg = (gazeX * 1.3).toFloat(),
                    eyeDx = gazeX.toFloat(),
                    eyeDy = gazeY.toFloat(),
                    leftEyeScaleY = 0.94f,
                    rightEyeScaleY = 0.94f,
                )
            }

            BotAvatarAction.HEAD_TILT_CURIOUS -> {
                val hold = windowBell(u, 0.08, 0.92)
                val side = if (sin(t * 0.45) >= 0) 1.0 else -1.0
                val tilt = hold * 13.5 * side
                BotAvatarPose(
                    bodyDx = (hold * 1.8 * side).toFloat(),
                    bodyDy = (-hold * 1.1).toFloat(),
                    bodyRotDeg = tilt.toFloat(),
                    eyeDx = (hold * 1.6 * side).toFloat(),
                    eyeDy = (-hold * 0.9).toFloat(),
                    leftEyeScaleY = (1.0 + hold * 0.12 * side).coerceIn(0.76, 1.16).toFloat(),
                    rightEyeScaleY = (1.0 - hold * 0.18 * side).coerceIn(0.72, 1.16).toFloat(),
                    leftEyeDy = (-hold * 0.8 * side).toFloat(),
                    rightEyeDy = (hold * 0.8 * side).toFloat(),
                )
            }

            BotAvatarAction.SQUINT_SUSPICIOUS -> {
                val sq = windowBell(u, 0.08, 0.90)
                val scan = sin(w * 2.0) * 2.6 * sq
                BotAvatarPose(
                    bodyDx = (scan * 0.4).toFloat(),
                    bodyDy = (sq * 1.3).toFloat(),
                    bodyScaleX = (1.0 + sq * 0.045).toFloat(),
                    bodyScaleY = (1.0 - sq * 0.04).toFloat(),
                    bodyRotDeg = (-sq * 5.0).toFloat(),
                    eyeDx = scan.toFloat(),
                    eyeDy = (sq * 0.4).toFloat(),
                    leftEyeScaleY = (1.0 - sq * 0.44).toFloat(),
                    rightEyeScaleY = (1.0 - sq * 0.34).toFloat(),
                    leftEyeScaleX = (1.0 + sq * 0.10).toFloat(),
                    rightEyeScaleX = (1.0 + sq * 0.10).toFloat(),
                )
            }

            BotAvatarAction.CHIN_SWAY -> {
                val sway = sin(w)
                BotAvatarPose(
                    bodyDx = (sway * 2.6).toFloat(),
                    bodyDy = (abs(sway) * 1.1 - 0.6).toFloat(),
                    bodyRotDeg = (sway * 7.5).toFloat(),
                    bodySkewX = (sway * 0.045).toFloat(),
                    eyeDx = (-sway * 1.8).toFloat(),
                    eyeDy = (-1.6 + cos(w) * 0.5).toFloat(),
                )
            }

            BotAvatarAction.DEEP_BREATH -> {
                // Slow inhale (0..0.48), hold (0.48..0.60), gentle exhale (0.60..1.0)
                val breath = when {
                    u < 0.48 -> easeInOutCubic(u / 0.48)
                    u < 0.60 -> 1.0
                    else -> 1.0 - easeInOutCubic((u - 0.60) / 0.40)
                }
                BotAvatarPose(
                    bodyDy = (-breath * 2.6).toFloat(),
                    bodyScaleX = (1.0 + breath * 0.06).toFloat(),
                    bodyScaleY = (1.0 + breath * 0.075).toFloat(),
                    eyeDy = (-breath * 1.4).toFloat(),
                    leftEyeScaleY = (1.0 - breath * 0.25).toFloat(),
                    rightEyeScaleY = (1.0 - breath * 0.25).toFloat(),
                )
            }

            BotAvatarAction.EUREKA_SPARK -> {
                val crouch = windowBell(u, 0.0, 0.20)
                val pop = windowBell(u, 0.18, 0.78)
                val settle = dampedWave(((u - 0.70) / 0.30).coerceIn(0.0, 1.0), freq = 2.0, decay = 4.0)
                val dy = crouch * 3.0 - pop * 6.8 + settle * 1.4
                val sy = 1.0 - crouch * 0.09 + pop * 0.10
                BotAvatarPose(
                    bodyDy = dy.toFloat(),
                    bodyScaleX = (1.0 / sy.pow(0.75)).toFloat(),
                    bodyScaleY = sy.toFloat(),
                    bodyRotDeg = (sin(pop * PI) * -5.5).toFloat(),
                    eyeDy = (-pop * 1.6).toFloat(),
                    eyeStyle = if (u in 0.22..0.78) BotAvatarEyeStyle.SPARKLE_STAR else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.BRAIN_ORBIT -> {
                val cx = cos(w)
                val sy = sin(w)
                BotAvatarPose(
                    bodyDx = (cx * 1.6).toFloat(),
                    bodyDy = (sy * 1.4).toFloat(),
                    bodyRotDeg = (cx * 6.0).toFloat(),
                    eyeDx = (cx * 3.2).toFloat(),
                    eyeDy = (sy * 2.3 - 1.0).toFloat(),
                )
            }

            // ---------- C. Tool Craft & Working ----------
            BotAvatarAction.BOOK_SCAN -> {
                // Smooth left-to-right reading scan across 2 lines with quick carriage return
                val linePhase = (u * 2.0) % 1.0
                val eyeX = if (linePhase < 0.78) {
                    -3.4 + (linePhase / 0.78) * 6.8
                } else {
                    3.4 - easeInOutCubic((linePhase - 0.78) / 0.22) * 6.8
                }
                val pageDip = if (linePhase >= 0.78) sin(((linePhase - 0.78) / 0.22) * PI) * 1.8 else 0.0
                BotAvatarPose(
                    bodyDx = (eyeX * 0.22).toFloat(),
                    bodyDy = (1.0 + pageDip).toFloat(),
                    bodyRotDeg = (eyeX * 1.1).toFloat(),
                    eyeDx = eyeX.toFloat(),
                    eyeDy = (1.4 + if (u >= 0.5) 0.9 else -0.4).toFloat(),
                    leftEyeScaleY = 0.88f,
                    rightEyeScaleY = 0.88f,
                )
            }

            BotAvatarAction.DETECTIVE_SEARCH -> {
                val peek = sin(w)
                val dart = sin(w * 2.0)
                BotAvatarPose(
                    bodyDx = (peek * 3.6).toFloat(),
                    bodyDy = (abs(peek) * 1.2 - 0.5).toFloat(),
                    bodyRotDeg = (peek * 9.0).toFloat(),
                    bodySkewX = (peek * 0.06).toFloat(),
                    eyeDx = (peek * 2.6 + dart * 1.1).toFloat(),
                    eyeDy = (-0.8 + abs(dart) * 0.7).toFloat(),
                    leftEyeScaleY = (0.86 + max(0.0, peek) * 0.22).toFloat(),
                    rightEyeScaleY = (0.86 + max(0.0, -peek) * 0.22).toFloat(),
                )
            }

            BotAvatarAction.CODE_CRAFT -> {
                val tap = sin(w * 4.0)
                val check = windowBell(u, 0.72, 0.95)
                BotAvatarPose(
                    bodyDy = (1.4 + tap * 0.9 - check * 2.4).toFloat(),
                    bodyScaleX = (1.0 + tap * 0.025).toFloat(),
                    bodyScaleY = (1.0 - tap * 0.025 + check * 0.04).toFloat(),
                    bodyRotDeg = (sin(w * 2.0) * 2.4).toFloat(),
                    eyeDx = (sin(w * 2.0) * 1.8).toFloat(),
                    eyeDy = (1.2 - check * 2.8).toFloat(),
                )
            }

            BotAvatarAction.TERMINAL_RHYTHM -> {
                val beat = abs(sin(w * 2.0))
                val pulse = beat.pow(3.0)
                BotAvatarPose(
                    bodyDy = (-pulse * 2.8 + 1.0).toFloat(),
                    bodyScaleX = (1.0 - pulse * 0.04).toFloat(),
                    bodyScaleY = (1.0 + pulse * 0.05).toFloat(),
                    bodyRotDeg = (sin(w) * 3.5).toFloat(),
                    eyeDx = (sin(w) * 1.3).toFloat(),
                    eyeDy = (-pulse * 0.9).toFloat(),
                )
            }

            BotAvatarAction.TEST_LAB_CHECK -> {
                val leftCheck = windowBell(u, 0.05, 0.42)
                val rightCheck = windowBell(u, 0.44, 0.80)
                val okPop = windowBell(u, 0.80, 0.98)
                val side = rightCheck - leftCheck
                BotAvatarPose(
                    bodyDx = (side * 2.4).toFloat(),
                    bodyDy = (-okPop * 3.8).toFloat(),
                    bodyScaleX = (1.0 - okPop * 0.05).toFloat(),
                    bodyScaleY = (1.0 + okPop * 0.06).toFloat(),
                    bodyRotDeg = (side * 10.0).toFloat(),
                    eyeDx = (side * 2.6).toFloat(),
                    eyeDy = (-okPop * 1.2).toFloat(),
                    eyeStyle = if (okPop > 0.4) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.BUILD_HAMMER -> {
                // Rhythmic compress & spring release
                val strike = abs(sin(w * 2.0))
                val impact = (1.0 - strike).pow(3.0)
                BotAvatarPose(
                    bodyDy = (impact * 3.6 - 1.2).toFloat(),
                    bodyScaleX = (1.0 + impact * 0.095).toFloat(),
                    bodyScaleY = (1.0 - impact * 0.095).toFloat(),
                    bodyRotDeg = (sin(w * 2.0) * 4.5).toFloat(),
                    eyeDy = (impact * 1.4).toFloat(),
                )
            }

            BotAvatarAction.WEB_SURF_FLOAT -> {
                val wave = sin(w)
                val bob = cos(w * 2.0)
                BotAvatarPose(
                    bodyDx = (wave * 3.0).toFloat(),
                    bodyDy = (bob * 2.4 - 0.8).toFloat(),
                    bodyRotDeg = (wave * 9.5).toFloat(),
                    bodySkewX = (wave * 0.065).toFloat(),
                    eyeDx = (wave * 2.2).toFloat(),
                    eyeDy = (bob * 0.8 - 0.5).toFloat(),
                )
            }

            BotAvatarAction.DISPATCH_CONDUCT -> {
                val arcX = sin(w)
                val arcY = -abs(cos(w)) * 2.8 + 1.0
                BotAvatarPose(
                    bodyDx = (arcX * 2.8).toFloat(),
                    bodyDy = arcY.toFloat(),
                    bodyScaleX = (1.0 - arcY * 0.015).toFloat(),
                    bodyScaleY = (1.0 + arcY * 0.018).toFloat(),
                    bodyRotDeg = (arcX * 10.5).toFloat(),
                    eyeDx = (arcX * 3.2).toFloat(),
                    eyeDy = (-0.8).toFloat(),
                )
            }

            BotAvatarAction.SPEED_ZIP -> {
                val buzz = sin(w * 6.0)
                val lean = 0.09 + sin(w) * 0.03
                BotAvatarPose(
                    bodyDx = (1.8 + sin(w * 2.0) * 1.4).toFloat(),
                    bodyDy = (buzz * 0.9 - 0.8).toFloat(),
                    bodyScaleX = 1.05f,
                    bodyScaleY = 0.95f,
                    bodyRotDeg = (7.5 + sin(w) * 2.5).toFloat(),
                    bodySkewX = lean.toFloat(),
                    eyeDx = 2.6f,
                    leftEyeScaleY = 0.84f,
                    rightEyeScaleY = 0.84f,
                )
            }

            // ---------- D. Typing & Expressing ----------
            BotAvatarAction.TYPING_GROOVE -> {
                val hop = abs(sin(w * 2.0))
                val sway = sin(w)
                BotAvatarPose(
                    bodyDx = (sway * 1.4).toFloat(),
                    bodyDy = (-hop * 2.6 + 1.0).toFloat(),
                    bodyScaleX = (1.0 - hop * 0.038).toFloat(),
                    bodyScaleY = (1.0 + hop * 0.044).toFloat(),
                    bodyRotDeg = (sway * 4.2).toFloat(),
                    eyeDx = (sway * 1.5).toFloat(),
                    eyeDy = (0.5 - hop * 0.6).toFloat(),
                )
            }

            BotAvatarAction.CHATTER_BOUNCE -> {
                val talk = sin(w * 3.0) * 0.5 + sin(w * 2.0) * 0.5
                BotAvatarPose(
                    bodyDy = (-abs(talk) * 2.4 + 0.8).toFloat(),
                    bodyScaleX = (1.0 - talk * 0.032).toFloat(),
                    bodyScaleY = (1.0 + talk * 0.038).toFloat(),
                    bodyRotDeg = (sin(w) * 3.5).toFloat(),
                    eyeDx = (sin(w) * 1.2).toFloat(),
                    eyeDy = (-abs(talk) * 0.5).toFloat(),
                )
            }

            BotAvatarAction.WHISPER_LEAN -> {
                val lean = windowBell(u, 0.10, 0.90)
                BotAvatarPose(
                    bodyDx = (-lean * 2.2).toFloat(),
                    bodyDy = (lean * 1.4).toFloat(),
                    bodyScaleX = (1.0 + lean * 0.045).toFloat(),
                    bodyScaleY = (1.0 + lean * 0.045).toFloat(),
                    bodyRotDeg = (-lean * 8.0).toFloat(),
                    eyeDx = (lean * 1.8).toFloat(),
                    leftEyeScaleY = (1.0 - lean * 0.22).toFloat(),
                    rightEyeScaleY = (1.0 - lean * 0.22).toFloat(),
                )
            }

            BotAvatarAction.SYNC_WAVE -> {
                val s1 = sin(w)
                val c1 = cos(w)
                BotAvatarPose(
                    bodyDx = (s1 * 2.6).toFloat(),
                    bodyDy = (-abs(s1) * 1.8 + 0.8).toFloat(),
                    bodyRotDeg = (s1 * 8.0).toFloat(),
                    bodySkewX = (c1 * 0.06).toFloat(),
                    eyeDx = (s1 * 1.4).toFloat(),
                    eyeDy = (-abs(s1) * 0.8).toFloat(),
                    eyeStyle = if (abs(s1) > 0.78) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.DOUBLE_WINK_PLAYFUL -> {
                val leftW = windowBell(u, 0.10, 0.45)
                val rightW = windowBell(u, 0.52, 0.88)
                val tilt = (rightW - leftW) * 8.5
                BotAvatarPose(
                    bodyDx = ((rightW - leftW) * 1.8).toFloat(),
                    bodyDy = (-(leftW + rightW) * 1.5).toFloat(),
                    bodyRotDeg = tilt.toFloat(),
                    leftEyeScaleY = (1.0 - leftW * 0.86).toFloat(),
                    rightEyeScaleY = (1.0 - rightW * 0.86).toFloat(),
                    leftEyeDy = (leftW * 1.0).toFloat(),
                    rightEyeDy = (rightW * 1.0).toFloat(),
                )
            }

            // ---------- E. Waiting, Celebration & Playful Reactions ----------
            BotAvatarAction.WAIT_PEEK -> {
                val peek = windowBell(u, 0.14, 0.84)
                BotAvatarPose(
                    bodyDy = (-peek * 3.4).toFloat(),
                    bodyScaleX = (1.0 - peek * 0.03).toFloat(),
                    bodyScaleY = (1.0 + peek * 0.045).toFloat(),
                    bodyRotDeg = (sin(w) * 3.0).toFloat(),
                    eyeDy = (-peek * 1.8).toFloat(),
                    leftEyeScaleX = (1.0 + peek * 0.12).toFloat(),
                    leftEyeScaleY = (1.0 + peek * 0.14).toFloat(),
                    rightEyeScaleX = (1.0 + peek * 0.12).toFloat(),
                    rightEyeScaleY = (1.0 + peek * 0.14).toFloat(),
                )
            }

            BotAvatarAction.WAIT_TAP_SWAY -> {
                val sway = sin(w)
                val tap = abs(sin(w * 2.0)).pow(4.0)
                BotAvatarPose(
                    bodyDx = (sway * 2.2).toFloat(),
                    bodyDy = (-tap * 1.8).toFloat(),
                    bodyRotDeg = (sway * 6.0).toFloat(),
                    eyeDx = (sway * 1.6).toFloat(),
                    eyeDy = (-0.8).toFloat(),
                )
            }

            BotAvatarAction.CELEBRATE_CHEER -> {
                val h1 = windowBell(u, 0.04, 0.46)
                val h2 = windowBell(u, 0.48, 0.92)
                val h = max(h1, h2)
                val dir = if (u < 0.48) -1.0 else 1.0
                BotAvatarPose(
                    bodyDx = (h * 2.2 * dir).toFloat(),
                    bodyDy = (-h * 7.5).toFloat(),
                    bodyScaleX = (1.0 - h * 0.08).toFloat(),
                    bodyScaleY = (1.0 + h * 0.11).toFloat(),
                    bodyRotDeg = (h * 9.5 * dir).toFloat(),
                    eyeDy = (-h * 1.8).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.HAPPY_ARC,
                )
            }

            BotAvatarAction.HAPPY_SPIN_POP -> {
                val env = windowBell(u, 0.06, 0.94)
                val spin = sin(w * 2.0) * env
                BotAvatarPose(
                    bodyDx = (spin * 2.5).toFloat(),
                    bodyDy = (-env * 5.2).toFloat(),
                    bodyScaleX = (1.0 - abs(spin) * 0.12 + env * 0.04).toFloat(),
                    bodyScaleY = (1.0 + env * 0.08).toFloat(),
                    bodyRotDeg = (spin * 14.0).toFloat(),
                    bodySkewX = (spin * 0.08).toFloat(),
                    eyeStyle = if (env > 0.25) BotAvatarEyeStyle.SPARKLE_STAR else BotAvatarEyeStyle.HAPPY_ARC,
                )
            }

            BotAvatarAction.LOVE_SWOON -> {
                val sway = sin(w * 2.0)
                val bloom = windowBell(u, 0.06, 0.94)
                BotAvatarPose(
                    bodyDx = (sway * 2.4 * bloom).toFloat(),
                    bodyDy = (-bloom * 2.8).toFloat(),
                    bodyScaleX = (1.0 + bloom * 0.065).toFloat(),
                    bodyScaleY = (1.0 + bloom * 0.055).toFloat(),
                    bodyRotDeg = (sway * 9.0 * bloom).toFloat(),
                    bodySkewX = (sway * 0.05 * bloom).toFloat(),
                    eyeDy = (-bloom * 0.8).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.HAPPY_ARC,
                )
            }

            BotAvatarAction.JELLY_WIGGLE -> {
                // Classic damped silicone jello wobble!
                val jello = dampedWave(u, freq = 3.2, decay = 2.6)
                val sq = dampedWave(u, freq = 3.2, decay = 2.8)
                BotAvatarPose(
                    bodyDx = (jello * 3.8).toFloat(),
                    bodyDy = (abs(jello) * 1.4).toFloat(),
                    bodyScaleX = (1.0 + sq * 0.12).toFloat(),
                    bodyScaleY = (1.0 - sq * 0.10).toFloat(),
                    bodyRotDeg = (jello * 8.0).toFloat(),
                    bodySkewX = (jello * 0.14).toFloat(),
                    eyeDx = (jello * 2.4).toFloat(),
                    eyeStyle = if (abs(jello) > 0.45) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.GIGGLE_SHIVER -> {
                val env = windowBell(u, 0.08, 0.92)
                val shiver = sin(w * 7.0) * env
                BotAvatarPose(
                    bodyDx = (shiver * 1.4).toFloat(),
                    bodyDy = (-abs(shiver) * 2.2 - env * 1.2).toFloat(),
                    bodyScaleX = (1.0 + shiver * 0.045).toFloat(),
                    bodyScaleY = (1.0 - shiver * 0.045).toFloat(),
                    bodyRotDeg = (shiver * 4.0).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.HAPPY_ARC,
                )
            }

            BotAvatarAction.SURPRISE_BOING -> {
                val pop = when {
                    u < 0.12 -> -easeInOutCubic(u / 0.12) * 8.5
                    else -> -dampedWave((u - 0.12) / 0.88, freq = 2.6, decay = 3.4) * 7.2
                }
                val stretch = -pop * 0.019
                val wide = windowBell(u, 0.02, 0.65)
                BotAvatarPose(
                    bodyDy = pop.toFloat(),
                    bodyScaleX = (1.0 - stretch * 0.72).toFloat(),
                    bodyScaleY = (1.0 + stretch).toFloat(),
                    bodyRotDeg = (dampedWave(u, freq = 3.0, decay = 4.0) * 7.0).toFloat(),
                    eyeDy = (pop * 0.28).toFloat(),
                    leftEyeScaleX = (1.0 + wide * 0.24).toFloat(),
                    leftEyeScaleY = (1.0 + wide * 0.26).toFloat(),
                    rightEyeScaleX = (1.0 + wide * 0.24).toFloat(),
                    rightEyeScaleY = (1.0 + wide * 0.26).toFloat(),
                )
            }

            // ---------- F. Idle Life & Quirks ----------
            BotAvatarAction.IDLE_BREATHE -> {
                val b = sin(w)
                BotAvatarPose(
                    bodyDy = (-b * 0.9).toFloat(),
                    bodyScaleX = (1.0 - b * 0.015).toFloat(),
                    bodyScaleY = (1.0 + b * 0.018).toFloat(),
                    bodyRotDeg = (sin(w * 0.5) * 1.4).toFloat(),
                    eyeDy = (-b * 0.4).toFloat(),
                )
            }

            BotAvatarAction.COZY_DOZE -> {
                // Slowly droop sleepy eyes (0..0.68), tiny head nod drop (0.58..0.74), cute startle awake (0.74..0.94)
                when {
                    u < 0.68 -> {
                        val p = easeInOutCubic(u / 0.68)
                        BotAvatarPose(
                            bodyDy = (p * 3.2).toFloat(),
                            bodyScaleX = (1.0 + p * 0.04).toFloat(),
                            bodyScaleY = (1.0 - p * 0.05).toFloat(),
                            bodyRotDeg = (p * 7.5).toFloat(),
                            eyeDy = (p * 1.8).toFloat(),
                            leftEyeScaleY = (1.0 - p * 0.76).toFloat(),
                            rightEyeScaleY = (1.0 - p * 0.76).toFloat(),
                            eyeStyle = if (p > 0.72) BotAvatarEyeStyle.SLEEPY_LINE else BotAvatarEyeStyle.NORMAL,
                        )
                    }
                    else -> {
                        val wake = windowBell((u - 0.68) / 0.32, 0.0, 0.85)
                        BotAvatarPose(
                            bodyDy = (-wake * 4.5).toFloat(),
                            bodyScaleX = (1.0 - wake * 0.06).toFloat(),
                            bodyScaleY = (1.0 + wake * 0.08).toFloat(),
                            bodyRotDeg = (-wake * 4.0).toFloat(),
                            eyeDy = (-wake * 1.4).toFloat(),
                            leftEyeScaleX = (1.0 + wake * 0.18).toFloat(),
                            leftEyeScaleY = (1.0 + wake * 0.18).toFloat(),
                            rightEyeScaleX = (1.0 + wake * 0.18).toFloat(),
                            rightEyeScaleY = (1.0 + wake * 0.18).toFloat(),
                        )
                    }
                }
            }

            BotAvatarAction.SNEEZE_POP -> {
                // Inhale #1 (0..0.28), Inhale #2 (0.28..0.54), ACHOO! squeeze (0.54..0.76), cute head shake (0.76..1.0)
                when {
                    u < 0.54 -> {
                        val inh = if (u < 0.28) windowBell(u / 0.28, 0.0, 1.0) * 0.55 else 0.35 + windowBell((u - 0.28) / 0.26, 0.0, 1.0) * 0.65
                        BotAvatarPose(
                            bodyDy = (-inh * 3.8).toFloat(),
                            bodyScaleX = (1.0 - inh * 0.05).toFloat(),
                            bodyScaleY = (1.0 + inh * 0.085).toFloat(),
                            bodyRotDeg = (-inh * 8.5).toFloat(),
                            eyeDy = (-inh * 2.0).toFloat(),
                            leftEyeScaleY = (1.0 - inh * 0.35).toFloat(),
                            rightEyeScaleY = (1.0 - inh * 0.35).toFloat(),
                        )
                    }
                    u < 0.78 -> {
                        val achoo = windowBell((u - 0.54) / 0.24, 0.0, 1.0)
                        BotAvatarPose(
                            bodyDy = (achoo * 5.2).toFloat(),
                            bodyScaleX = (1.0 + achoo * 0.13).toFloat(),
                            bodyScaleY = (1.0 - achoo * 0.13).toFloat(),
                            bodyRotDeg = (achoo * 11.0).toFloat(),
                            bodySkewX = (achoo * 0.09).toFloat(),
                            eyeDy = (achoo * 2.2).toFloat(),
                            eyeStyle = BotAvatarEyeStyle.CHEVRON_SQUEEZE,
                        )
                    }
                    else -> {
                        val shake = dampedWave((u - 0.78) / 0.22, freq = 2.5, decay = 3.0)
                        BotAvatarPose(
                            bodyDx = (shake * 2.5).toFloat(),
                            bodyRotDeg = (shake * 9.0).toFloat(),
                            eyeDx = (shake * 1.4).toFloat(),
                        )
                    }
                }
            }

            BotAvatarAction.SHY_PEEK -> {
                // Duck down shyly (0..0.32), peek left-right (0.32..0.72), pop back up (0.72..1.0)
                val duck = windowBell(u, 0.04, 0.90)
                val glance = sin(w * 2.0) * 3.0 * duck
                BotAvatarPose(
                    bodyDy = (duck * 6.4).toFloat(),
                    bodyScaleX = (1.0 + duck * 0.075).toFloat(),
                    bodyScaleY = (1.0 - duck * 0.10).toFloat(),
                    bodyRotDeg = (-duck * 4.5 + glance * 0.8).toFloat(),
                    eyeDx = glance.toFloat(),
                    eyeDy = (-duck * 2.6).toFloat(),
                    leftEyeScaleY = (1.0 + duck * 0.08).toFloat(),
                    rightEyeScaleY = (1.0 + duck * 0.08).toFloat(),
                )
            }

            BotAvatarAction.STRETCH_YAWN -> {
                val st = windowBell(u, 0.08, 0.86)
                val wiggle = sin(w * 3.0) * 3.0 * st
                BotAvatarPose(
                    bodyDy = (-st * 4.8).toFloat(),
                    bodyScaleX = (1.0 - st * 0.095).toFloat(),
                    bodyScaleY = (1.0 + st * 0.13).toFloat(),
                    bodyRotDeg = wiggle.toFloat(),
                    eyeDy = (-st * 1.6).toFloat(),
                    eyeStyle = if (st > 0.48) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            // ---------- G. High-Clarity Work & Content Expressions (14) ----------
            BotAvatarAction.HEAD_SHAKE_NO -> {
                // Crisp horizontal left-right-left-right "NO!" shake unmistakable even at 28dp
                val env = windowBell(u, 0.06, 0.92)
                val shake = sin(u * 2.5 * TAU) * env
                BotAvatarPose(
                    bodyDx = (shake * 6.8).toFloat(),
                    bodyDy = (env * 1.0).toFloat(),
                    bodyScaleX = (1.0 + abs(shake) * 0.04).toFloat(),
                    bodyScaleY = (1.0 - env * 0.03).toFloat(),
                    bodyRotDeg = (shake * 8.5).toFloat(),
                    bodySkewX = (-shake * 0.06).toFloat(),
                    eyeDx = (shake * 3.2).toFloat(),
                )
            }

            BotAvatarAction.FACEPALM_SIGH -> {
                // Heavy slow droop downward with squeezed eyes & long exhale recovery
                val droop = windowBell(u, 0.08, 0.88)
                val exhale = if (u > 0.45) sin(((u - 0.45) / 0.55) * PI) * 1.6 else 0.0
                BotAvatarPose(
                    bodyDx = (-droop * 1.8).toFloat(),
                    bodyDy = (droop * 6.8 + exhale).toFloat(),
                    bodyScaleX = (1.0 + droop * 0.085).toFloat(),
                    bodyScaleY = (1.0 - droop * 0.11).toFloat(),
                    bodyRotDeg = (-droop * 9.5).toFloat(),
                    eyeDy = (droop * 3.0).toFloat(),
                    eyeStyle = if (droop > 0.22) BotAvatarEyeStyle.CHEVRON_SQUEEZE else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.AWKWARD_SWEAT -> {
                // Sheepish slight recoil + nervous shiver + sideways glance
                val env = windowBell(u, 0.06, 0.90)
                val shiver = sin(w * 7.0) * env
                BotAvatarPose(
                    bodyDx = (env * 2.6 + shiver * 1.2).toFloat(),
                    bodyDy = (env * 3.2).toFloat(),
                    bodyScaleX = (1.0 + env * 0.05).toFloat(),
                    bodyScaleY = (1.0 - env * 0.075).toFloat(),
                    bodyRotDeg = (env * 6.5 + shiver * 2.2).toFloat(),
                    eyeDx = (env * 2.8).toFloat(),
                    eyeDy = (env * 1.0).toFloat(),
                    eyeStyle = if (env > 0.30) BotAvatarEyeStyle.CHEVRON_SQUEEZE else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.COMFORT_SWAY -> {
                // Warm, slow, empathetic lullaby sway leaning softly toward the user
                val sway = sin(w)
                val breathe = sin(w * 2.0)
                BotAvatarPose(
                    bodyDx = (sway * 3.4).toFloat(),
                    bodyDy = (1.6 + breathe * 1.4).toFloat(),
                    bodyScaleX = (1.03 - breathe * 0.025).toFloat(),
                    bodyScaleY = (1.01 + breathe * 0.025).toFloat(),
                    bodyRotDeg = (sway * 7.5).toFloat(),
                    eyeDx = (sway * 1.2).toFloat(),
                    eyeDy = (0.8 + breathe * 0.6).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.GENTLE_COMFORT,
                )
            }

            BotAvatarAction.LAUGH_ROLL -> {
                // Joyful rocking chuckle bounces tilting back-and-forth with crescent eyes
                val bounce = abs(sin(w * 2.0))
                val rock = sin(w)
                BotAvatarPose(
                    bodyDx = (rock * 3.2).toFloat(),
                    bodyDy = (-bounce * 5.8 + 1.5).toFloat(),
                    bodyScaleX = (1.0 - bounce * 0.07 + 0.04).toFloat(),
                    bodyScaleY = (1.0 + bounce * 0.095 - 0.03).toFloat(),
                    bodyRotDeg = (rock * 12.5).toFloat(),
                    eyeDy = (-bounce * 1.8).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.HAPPY_ARC,
                )
            }

            BotAvatarAction.MIND_BLOWN -> {
                // Dramatic upward-backward recoil pop + elastic dizzy vibration
                val recoil = windowBell(u, 0.04, 0.86)
                val buzz = sin(w * 9.0) * recoil
                BotAvatarPose(
                    bodyDx = (buzz * 2.0).toFloat(),
                    bodyDy = (-recoil * 7.2).toFloat(),
                    bodyScaleX = (1.0 + recoil * 0.08).toFloat(),
                    bodyScaleY = (1.0 + recoil * 0.10).toFloat(),
                    bodyRotDeg = (-recoil * 9.0 + buzz * 3.5).toFloat(),
                    eyeDy = (-recoil * 1.6).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.DIZZY_RING,
                )
            }

            BotAvatarAction.DEBATE_SEESAW -> {
                // Deliberate left-vs-right weighing tilt with scrutinizing eyes
                val weigh = sin(w)
                val settle = cos(w * 2.0) * 1.2
                BotAvatarPose(
                    bodyDx = (weigh * 4.4).toFloat(),
                    bodyDy = (abs(weigh) * 1.6 + settle).toFloat(),
                    bodyScaleX = (1.0 + abs(weigh) * 0.035).toFloat(),
                    bodyScaleY = (1.0 - abs(weigh) * 0.035).toFloat(),
                    bodyRotDeg = (weigh * 13.5).toFloat(),
                    eyeDx = (weigh * 3.6).toFloat(),
                    eyeDy = (-0.8).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.SKEPTIC_SLANT,
                )
            }

            BotAvatarAction.ALERT_RIGID -> {
                // Instant attentive upright snap + alert micro-pulse + wide eyes
                val snap = windowBell(u, 0.04, 0.88)
                val pulse = sin(w * 8.0) * snap
                BotAvatarPose(
                    bodyDx = (pulse * 1.1).toFloat(),
                    bodyDy = (-snap * 4.2).toFloat(),
                    bodyScaleX = (1.0 - snap * 0.06).toFloat(),
                    bodyScaleY = (1.0 + snap * 0.09).toFloat(),
                    bodyRotDeg = (pulse * 2.0).toFloat(),
                    eyeDy = (-snap * 1.4).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.WIDE_SURPRISE,
                )
            }

            BotAvatarAction.SALUTE_NOD -> {
                // Crisp decisive single confirmation nod + proud upright lift
                val nod = windowBell(u, 0.08, 0.56)
                val lift = windowBell(u, 0.52, 0.92)
                val dy = nod * 5.6 - lift * 3.2
                BotAvatarPose(
                    bodyDy = dy.toFloat(),
                    bodyScaleX = (1.0 + nod * 0.075 - lift * 0.04).toFloat(),
                    bodyScaleY = (1.0 - nod * 0.085 + lift * 0.065).toFloat(),
                    bodyRotDeg = (nod * 4.5 - lift * 2.5).toFloat(),
                    eyeDy = (nod * 2.6 - lift * 1.0).toFloat(),
                    eyeStyle = if (lift > 0.35) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.TOUCHED_BLINK -> {
                // Soft heartwarming lift & gentle sway with vector heart eyes
                val lift = sin(w)
                val sway = sin(w * 0.5 + 0.3)
                BotAvatarPose(
                    bodyDx = (sway * 2.6).toFloat(),
                    bodyDy = (-2.4 - abs(lift) * 2.6).toFloat(),
                    bodyScaleX = (1.0 - abs(lift) * 0.035).toFloat(),
                    bodyScaleY = (1.0 + abs(lift) * 0.055).toFloat(),
                    bodyRotDeg = (sway * 7.5).toFloat(),
                    eyeDy = (-1.2).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.HEART_EYES,
                )
            }

            BotAvatarAction.COZY_SWAY -> {
                // Chill rhythmic lounge sway for coffee, food, travel, daily chat
                val sway = sin(w)
                val bob = abs(sin(w)) * 2.2
                BotAvatarPose(
                    bodyDx = (sway * 3.8).toFloat(),
                    bodyDy = (-bob + 1.0).toFloat(),
                    bodyScaleX = (1.0 + abs(sway) * 0.035).toFloat(),
                    bodyScaleY = (1.0 - abs(sway) * 0.03).toFloat(),
                    bodyRotDeg = (sway * 9.0).toFloat(),
                    eyeDx = (sway * 1.6).toFloat(),
                    eyeStyle = if (abs(sway) > 0.32) BotAvatarEyeStyle.HAPPY_ARC else BotAvatarEyeStyle.NORMAL,
                )
            }

            BotAvatarAction.DIFF_COMPARE -> {
                // Crisp left-pause-right-pause code diff scanning + tiny confirmation nod
                val scan = smoothTriWave(u, -4.4, 4.4, 0.0)
                val nod = windowBell(u, 0.72, 0.96)
                BotAvatarPose(
                    bodyDx = (scan * 0.72).toFloat(),
                    bodyDy = (nod * 3.4).toFloat(),
                    bodyScaleX = (1.0 + nod * 0.045).toFloat(),
                    bodyScaleY = (1.0 - nod * 0.05).toFloat(),
                    bodyRotDeg = (scan * 1.6).toFloat(),
                    eyeDx = scan.toFloat(),
                    eyeDy = (nod * 1.6).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.SKEPTIC_SLANT,
                )
            }

            BotAvatarAction.ART_SKETCH -> {
                // Graceful figure-8 creative brush-stroke sway with sparkle star eyes
                val fx = sin(w) * 4.4
                val fy = sin(w * 2.0) * 2.6
                BotAvatarPose(
                    bodyDx = fx.toFloat(),
                    bodyDy = (fy - 1.2).toFloat(),
                    bodyScaleX = (1.0 - fy * 0.015).toFloat(),
                    bodyScaleY = (1.0 + fy * 0.018).toFloat(),
                    bodyRotDeg = (fx * 2.2).toFloat(),
                    eyeDx = (fx * 0.65).toFloat(),
                    eyeDy = (fy * 0.45).toFloat(),
                    eyeStyle = BotAvatarEyeStyle.SPARKLE_STAR,
                )
            }

            BotAvatarAction.ROLLBACK_REWIND -> {
                // Smooth backward-left rewind tuck & snap recovery
                val tuck = windowBell(u, 0.06, 0.72)
                val pop = windowBell(u, 0.68, 0.96)
                BotAvatarPose(
                    bodyDx = (-tuck * 5.2 + pop * 1.6).toFloat(),
                    bodyDy = (tuck * 2.4 - pop * 2.2).toFloat(),
                    bodyScaleX = (1.0 - tuck * 0.06 + pop * 0.04).toFloat(),
                    bodyScaleY = (1.0 + tuck * 0.05 - pop * 0.04).toFloat(),
                    bodyRotDeg = (-tuck * 12.5 + pop * 3.5).toFloat(),
                    bodySkewX = (tuck * 0.08).toFloat(),
                    eyeDx = (-tuck * 3.2).toFloat(),
                )
            }
        }
    }

    /** Organic non-robotic blinking (single blink most cycles, occasional double-blink). */
    private fun organicBlinkScaleY(clockSec: Double): Float {
        val period = 4.1
        val idx = (clockSec / period).toInt()
        val local = ((clockSec % period) + period) % period
        val b1 = blinkPulse(local, center = 3.55, halfWidth = 0.085)
        val doDouble = (idx % 3) == 1
        val b2 = if (doDouble) blinkPulse(local, center = 3.80, halfWidth = 0.075) else 1f
        return min(b1, b2)
    }

    private fun blinkPulse(local: Double, center: Double, halfWidth: Double): Float {
        val d = abs(local - center)
        if (d >= halfWidth) return 1f
        val x = 1.0 - d / halfWidth
        val close = x * x * (3.0 - 2.0 * x)
        return (1.0 - close * 0.88).toFloat()
    }

    private fun easeInOutCubic(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return if (t < 0.5) 4.0 * t * t * t else 1.0 - (-2.0 * t + 2.0).pow(3.0) / 2.0
    }

    private fun smoothBell(x: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return sin(t * PI)
    }

    private fun windowBell(u: Double, start: Double, end: Double): Double {
        if (u <= start || u >= end || end <= start) return 0.0
        val x = (u - start) / (end - start)
        return sin(x * PI).pow(1.2)
    }

    private fun dampedWave(x: Double, freq: Double, decay: Double): Double {
        val t = x.coerceIn(0.0, 1.0)
        return sin(t * freq * TAU) * exp(-t * decay)
    }

    private fun smoothTriWave(u: Double, a: Double, b: Double, c: Double): Double = when {
        u < 0.34 -> a + (b - a) * easeInOutCubic(u / 0.34)
        u < 0.68 -> b + (c - b) * easeInOutCubic((u - 0.34) / 0.34)
        else -> c + (a - c) * easeInOutCubic((u - 0.68) / 0.32)
    }
}

/**
 * Stateful silky-smooth mascot choreography controller:
 * - Cross-fades smoothly between any actions/moods via exponential damping (~140ms)
 * - Rotates organically through each mood's action pool so the Bot never looks repetitive
 * - Supports one-shot celebratory / reaction / tap-to-poke bursts with zero snapping
 */
class BotAvatarMotionController {
    var mood: BotAvatarMood = BotAvatarMood.IDLE
        private set

    var currentAction: BotAvatarAction = BotAvatarAction.IDLE_BREATHE
        private set

    var currentPose: BotAvatarPose = BotAvatarPose.NEUTRAL
        private set

    var directAction: BotAvatarAction? = null
        private set

    var directEye: BotAvatarEyeStyle? = null
        private set

    var lastActiveAction: BotAvatarAction? = null
        private set

    var lastActiveEye: BotAvatarEyeStyle? = null
        private set

    private var clockSec: Double = 0.0
    private var actionElapsedSec: Double = 0.0
    private var nextRotateAtSec: Double = 4.2
    private var poolCursor: Int = 0
    private var phaseSeedApplied: Boolean = false

    private var oneShotAction: BotAvatarAction? = null
    private var oneShotEye: BotAvatarEyeStyle? = null
    private var oneShotRemainingSec: Double = 0.0
    private var oneShotElapsedSec: Double = 0.0
    private val recentPokeHistory = ArrayDeque<BotAvatarAction>()

    // Additive streaming punctuation micro-cadence (decays smoothly to zero)
    private var cadenceTiltDeg: Double = 0.0
    private var cadenceBounceDy: Double = 0.0
    private var cadenceSlowRemainingSec: Double = 0.0

    val isActivelyAnimating: Boolean
        get() = mood != BotAvatarMood.IDLE ||
            directAction != null ||
            oneShotAction != null ||
            currentPose.maxDeltaFromNeutral() > 0.04f

    /** Staggers idle breathing, blinking, and quirk rotation across lists of mascots so they feel individually alive. */
    fun applyPhaseSeed(seedKey: String) {
        if (phaseSeedApplied || seedKey.isEmpty()) return
        phaseSeedApplied = true
        val h = seedKey.hashCode() and 0x7fffffff
        clockSec = (h % 97) * 0.19
        poolCursor = h % 11
        actionElapsedSec = (h % 31) * 0.14
        nextRotateAtSec = 2.6 + (h % 23) * 0.18
    }

    /** Directly drives a daemon-resolved work or text-content expression (composable Action × Eye). */
    fun setLiveExpression(action: BotAvatarAction?, eye: BotAvatarEyeStyle?) {
        if (directAction == action && directEye == eye) return
        val actionChanged = directAction != action
        directAction = action
        directEye = eye
        if (action != null) {
            currentAction = action
            lastActiveAction = action
            lastActiveEye = eye
            if (actionChanged) {
                actionElapsedSec = 0.0
            }
        } else if (eye != null) {
            lastActiveEye = eye
        }
    }

    /** Adds a subtle, non-intrusive speaking cadence impulse when streaming text hits ?, !, or … */
    fun pulseSpeechPunctuation(ch: Char) {
        when (ch) {
            '?', '？' -> {
                cadenceTiltDeg = if (cadenceTiltDeg >= 0.0) 6.5 else -6.5
            }
            '!', '！' -> {
                cadenceBounceDy = -3.4
            }
            '…' -> {
                cadenceSlowRemainingSec = 0.65
            }
        }
    }

    fun setMood(nextMood: BotAvatarMood) {
        if (mood == nextMood) return
        val prevMood = mood
        mood = nextMood
        val pool = BotAvatarMotionEngine.actionsForMood(nextMood)
        if (pool.isNotEmpty() && directAction == null) {
            poolCursor = (poolCursor + 1) % pool.size
            currentAction = pool[poolCursor]
            if (nextMood != BotAvatarMood.IDLE && nextMood != BotAvatarMood.ALIVE_IDLE) {
                lastActiveAction = currentAction
            }
            actionElapsedSec = 0.0
            nextRotateAtSec = max(3.0, currentAction.naturalCycleSec * 1.65)
            if (nextMood == BotAvatarMood.TYPING &&
                (prevMood == BotAvatarMood.THINKING || prevMood == BotAvatarMood.READING || prevMood == BotAvatarMood.SEARCHING) &&
                oneShotAction == null
            ) {
                triggerOneShot(BotAvatarAction.EUREKA_SPARK, durationSec = 0.78)
            }
        }
    }

    fun triggerOneShot(
        action: BotAvatarAction,
        durationSec: Double = action.naturalCycleSec,
        eyeOverride: BotAvatarEyeStyle? = null,
    ) {
        oneShotAction = action
        oneShotEye = eyeOverride
        oneShotElapsedSec = 0.0
        oneShotRemainingSec = durationSec.coerceAtLeast(0.6)
        currentAction = action
    }

    /** Picks a playful action without repeating the last 10 pokes. */
    fun triggerRandomFunAction(): BotAvatarAction {
        val pool = BotAvatarMotionEngine.interactivePokePool
        val candidates = pool.filterNot { it in recentPokeHistory }.ifEmpty { pool }
        val seed = ((System.nanoTime() ushr 7) xor (clockSec * 1000.0).toLong()).toInt() and 0x7fffffff
        val chosen = candidates[seed % candidates.size]
        recentPokeHistory.addLast(chosen)
        while (recentPokeHistory.size > 10) recentPokeHistory.removeFirst()
        triggerOneShot(chosen, durationSec = chosen.naturalCycleSec.coerceIn(1.5, 2.6))
        return chosen
    }

    /** Advances choreography by [dtSec] and smoothly blends [currentPose]. Returns true if still moving. */
    fun step(dtSec: Double): Boolean {
        val dt = dtSec.coerceIn(0.0, 0.08)
        val tempoScale = if (cadenceSlowRemainingSec > 0.0) {
            cadenceSlowRemainingSec = max(0.0, cadenceSlowRemainingSec - dt)
            0.72
        } else {
            1.0
        }
        clockSec += dt
        val effDt = dt * tempoScale

        var targetPose: BotAvatarPose = if (oneShotAction != null) {
            val act = oneShotAction!!
            val eye = oneShotEye
            oneShotElapsedSec += dt
            oneShotRemainingSec -= dt
            val pose = BotAvatarMotionEngine.evaluate(act, oneShotElapsedSec, clockSec, eye)
            if (oneShotRemainingSec <= 0.0) {
                oneShotAction = null
                oneShotEye = null
                if (directAction != null) {
                    currentAction = directAction!!
                    actionElapsedSec = 0.0
                } else {
                    val pool = BotAvatarMotionEngine.actionsForMood(mood)
                    if (pool.isNotEmpty()) {
                        currentAction = pool[poolCursor % pool.size]
                        actionElapsedSec = 0.0
                    }
                }
            }
            pose
        } else if (directAction != null) {
            actionElapsedSec += effDt
            val act = directAction!!
            currentAction = act
            BotAvatarMotionEngine.evaluate(act, actionElapsedSec, clockSec, directEye)
        } else if (mood == BotAvatarMood.IDLE) {
            BotAvatarPose.NEUTRAL
        } else {
            actionElapsedSec += effDt
            val pool = BotAvatarMotionEngine.actionsForMood(mood)
            if (pool.size > 1 && actionElapsedSec >= nextRotateAtSec) {
                poolCursor = (poolCursor + 1) % pool.size
                currentAction = pool[poolCursor]
                actionElapsedSec = 0.0
                nextRotateAtSec = max(3.2, currentAction.naturalCycleSec * 1.75)
            }
            BotAvatarMotionEngine.evaluate(currentAction, actionElapsedSec, clockSec, directEye)
        }

        // Apply smoothly decaying streaming punctuation cadence overlay
        if (abs(cadenceTiltDeg) > 0.05 || abs(cadenceBounceDy) > 0.05) {
            targetPose = targetPose.copy(
                bodyRotDeg = (targetPose.bodyRotDeg + cadenceTiltDeg).toFloat(),
                bodyDy = (targetPose.bodyDy + cadenceBounceDy).toFloat(),
            )
            val decay = exp(-dt * 6.5)
            cadenceTiltDeg *= decay
            cadenceBounceDy *= exp(-dt * 8.0)
        } else {
            cadenceTiltDeg = 0.0
            cadenceBounceDy = 0.0
        }

        // Exponential critically-smooth cross-fade (frame-rate independent 60Hz/90Hz/120Hz)
        val blendSpeed = if (mood == BotAvatarMood.IDLE && directAction == null && oneShotAction == null) 14.0 else 13.0
        val alpha = (1.0 - exp(-dt * blendSpeed)).toFloat().coerceIn(0f, 1f)
        currentPose = currentPose.lerpTo(targetPose, alpha)

        if (mood == BotAvatarMood.IDLE && directAction == null && oneShotAction == null && currentPose.maxDeltaFromNeutral() <= 0.04f) {
            currentPose = BotAvatarPose.NEUTRAL
            return false
        }
        return true
    }

    /** Convenience jump for callers still driving via monotonic [phaseSec]. */
    fun syncFromPhaseSec(phaseSec: Float) {
        val next = phaseSec.toDouble().coerceAtLeast(0.0)
        val dt = if (next >= clockSec && next - clockSec < 0.25) next - clockSec else 1.0 / 60.0
        step(dt)
    }
}
