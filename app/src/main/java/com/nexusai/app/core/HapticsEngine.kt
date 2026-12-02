package com.nexusai.app.core

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import com.nexusai.app.model.ReasoningEffort

/**
 * Hardware X-axis linear motor (LRA) haptic engine tuned for ChatGPT-style crisp micro-detents,
 * contextual long-press popups, finger scrubbing ticks, and destructive warnings.
 */
object HapticsEngine {

    @Volatile
    var isEnabled: Boolean = true

    data class EffortHapticSpec(
        val levelIndex: Int,
        val primitiveScale: Float,
        val durationMs: Long,
        val amplitude: Int,
    )

    fun effortIntensitySpec(effort: ReasoningEffort): EffortHapticSpec = when (effort) {
        ReasoningEffort.NONE -> EffortHapticSpec(0, 0.18f, 6L, 26)
        ReasoningEffort.MINIMAL -> EffortHapticSpec(1, 0.30f, 8L, 50)
        ReasoningEffort.LOW -> EffortHapticSpec(2, 0.44f, 11L, 84)
        ReasoningEffort.MEDIUM -> EffortHapticSpec(3, 0.58f, 14L, 128)
        ReasoningEffort.HIGH -> EffortHapticSpec(4, 0.72f, 17L, 172)
        ReasoningEffort.XHIGH -> EffortHapticSpec(5, 0.84f, 20L, 208)
        ReasoningEffort.MAX -> EffortHapticSpec(6, 0.92f, 23L, 234)
        ReasoningEffort.ULTRA -> EffortHapticSpec(7, 1.00f, 27L, 255)
    }

    /** Progressive X-axis LRA haptic detent matching thinking effort intensity (low -> high). */
    fun thinkingEffortStep(view: View, effort: ReasoningEffort) {
        if (!isEnabled) return
        val spec = effortIntensitySpec(effort)
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                when (effort) {
                    ReasoningEffort.NONE, ReasoningEffort.MINIMAL -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                        ) {
                            vib.vibrate(
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                        ) {
                            vib.vibrate(
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                    }
                    ReasoningEffort.LOW -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                        ) {
                            vib.vibrate(
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                    }
                    ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
                        ) {
                            vib.vibrate(
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                    }
                    ReasoningEffort.MAX, ReasoningEffort.ULTRA -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_THUD,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            vib.vibrate(
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, if (effort == ReasoningEffort.ULTRA) 0.88f else 0.78f)
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, spec.primitiveScale, 14)
                                    .compose(),
                            )
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_TICK,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            vib.vibrate(
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.68f)
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, spec.primitiveScale, 14)
                                    .compose(),
                            )
                            return
                        }
                    }
                }
                if (vib.hasAmplitudeControl()) {
                    if (effort == ReasoningEffort.MAX || effort == ReasoningEffort.ULTRA) {
                        vib.vibrate(
                            VibrationEffect.createWaveform(
                                longArrayOf(0L, 10L, 14L, if (effort == ReasoningEffort.ULTRA) 20L else 18L),
                                intArrayOf(0, if (effort == ReasoningEffort.ULTRA) 190 else 175, 0, spec.amplitude),
                                -1,
                            ),
                        )
                    } else {
                        vib.vibrate(VibrationEffect.createOneShot(spec.durationMs, spec.amplitude))
                    }
                    return
                }
                vib.vibrate(VibrationEffect.createOneShot(spec.durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(
            if (spec.levelIndex >= 4) HapticFeedbackConstants.VIRTUAL_KEY else HapticFeedbackConstants.CLOCK_TICK,
        )
    }

    private var cachedVibrator: Vibrator? = null
    private var vibratorResolved = false

    private fun resolveVibrator(context: Context): Vibrator? {
        if (vibratorResolved) return cachedVibrator
        vibratorResolved = true
        cachedVibrator = try {
            val appCtx = context.applicationContext ?: context
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val mgr = appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                mgr?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
        return cachedVibrator
    }

    /** Subtle light tick during initial press-down anticipation (~90ms). */
    fun pressAnticipation(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() } ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.34f)
                    .compose()
                vib.vibrate(effect)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.28f)
                    .compose()
                vib.vibrate(effect)
            }
        } catch (_: Throwable) {
            // Silently ignore on devices restricting background/custom haptics
        }
    }

    /** Crisp two-stage LRA pop when a long-press contextual menu blooms out of a row. */
    fun contextMenuPop(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.48f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, 16)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fall back to View haptic constant below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Feather-light mechanical ratchet tick while scrubbing a finger across popup menu items. */
    fun menuHoverTick(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.44f)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Clean tactile tick for tabs, pills, and drawer boundary detents. */
    fun selectionTick(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.56f)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Delicate, organic Claude-style tactile bloom fired once when a sent message is
     * successfully accepted by the model and reasoning/generation begins without error.
     */
    fun messageAcceptedPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.36f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.56f, 22)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.34f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.54f, 28)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.28f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.52f, 30)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vib.vibrate(
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 7L, 24L, 11L),
                            intArrayOf(0, 46, 0, 94),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    return
                }
                vib.vibrate(VibrationEffect.createOneShot(10L, VibrationEffect.DEFAULT_AMPLITUDE))
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Crisp, playful Muse-style tactile pop fired when a reaction badge (e.g. 👀, 👍, ❤️)
     * appears on a message bubble or when the user adds a reaction.
     */
    fun reactionPopPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.30f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.72f, 16)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.62f, 20)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vib.vibrate(
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 6L, 18L, 10L),
                            intArrayOf(0, 58, 0, 118),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    return
                }
                vib.vibrate(VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE))
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /** Firm single click for confirming an action (send, pin, compact, fork). */
    fun confirmAction(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.72f)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** Distinct double-transient tactile alert before destructive confirmations (delete). */
    fun destructiveWarning(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.88f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.62f, 34)
                        .compose()
                    vib.vibrate(effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vib.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
}
