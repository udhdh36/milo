package com.nexusai.app.core

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import com.nexusai.app.model.HapticConnectStyle
import com.nexusai.app.model.ReasoningEffort

/**
 * Hardware X-axis linear motor (LRA) haptic engine crafted around tactile restraint:
 * - Zero redundant tap/click/drawer noise so the user's fingers stay sensitive.
 * - Expressive, spectrally-layered AI cognitive choreography shared by Session & Bot chats:
 *     modelConnected -> reasoningEnter -> reasoningStepMicro -> reasoningToAnswer -> turnComplete
 *     plus interventionAlert, turnError, and reactionPop.
 * - Precision gesture detents, long-press mode-switch pops, progressive effort dial, and
 *   high-risk destructive warnings — all gated by [isEnabled].
 */
object HapticsEngine {

    @Volatile
    var isEnabled: Boolean = true

    @Volatile
    var connectStyle: HapticConnectStyle = HapticConnectStyle.MAGNETIC

    data class EffortHapticSpec(
        val levelIndex: Int,
        val primitiveScale: Float,
        val durationMs: Long,
        val amplitude: Int,
    )

    data class ConnectWaveformSpec(
        val timingsMs: List<Long>,
        val amplitudes: List<Int>,
        val emitsSendPulse: Boolean,
    )

    /** Pure waveform specification for the three model-connected styles (A/B/C). */
    fun connectWaveformSpec(style: HapticConnectStyle): ConnectWaveformSpec = when (style) {
        HapticConnectStyle.MAGNETIC -> ConnectWaveformSpec(
            timingsMs = listOf(0L, 12L, 28L, 16L),
            amplitudes = listOf(0, 115, 0, 188),
            emitsSendPulse = false,
        )
        HapticConnectStyle.WARM_PULSE -> ConnectWaveformSpec(
            timingsMs = listOf(0L, 14L, 36L, 18L),
            amplitudes = listOf(0, 120, 0, 178),
            emitsSendPulse = false,
        )
        HapticConnectStyle.CHARGE_LOCK -> ConnectWaveformSpec(
            timingsMs = listOf(0L, 10L, 14L, 12L, 22L, 16L),
            amplitudes = listOf(0, 72, 0, 128, 0, 200),
            emitsSendPulse = true,
        )
    }

    private fun vibrateTouch(vib: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
            vib.vibrate(effect, attrs)
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(effect)
        }
    }

    /** Refined strictly-ascending tactile dial specs for thinking effort tiers. */
    fun effortIntensitySpec(effort: ReasoningEffort): EffortHapticSpec = when (effort) {
        ReasoningEffort.NONE -> EffortHapticSpec(0, 0.14f, 4L, 20)
        ReasoningEffort.MINIMAL -> EffortHapticSpec(1, 0.24f, 6L, 38)
        ReasoningEffort.LOW -> EffortHapticSpec(2, 0.36f, 8L, 64)
        ReasoningEffort.MEDIUM -> EffortHapticSpec(3, 0.48f, 11L, 96)
        ReasoningEffort.HIGH -> EffortHapticSpec(4, 0.60f, 14L, 134)
        ReasoningEffort.XHIGH -> EffortHapticSpec(5, 0.72f, 17L, 172)
        ReasoningEffort.MAX -> EffortHapticSpec(6, 0.82f, 20L, 206)
        ReasoningEffort.ULTRA -> EffortHapticSpec(7, 0.92f, 23L, 238)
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

    /** Progressive X-axis LRA haptic dial matching thinking effort intensity (none -> ultra). */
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
                            vibrateTouch(
                                vib,
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                        ) {
                            vibrateTouch(
                                vib,
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                    }
                    ReasoningEffort.LOW, ReasoningEffort.MEDIUM -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                        ) {
                            vibrateTouch(
                                vib,
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, spec.primitiveScale)
                                    .compose(),
                            )
                            return
                        }
                    }
                    ReasoningEffort.HIGH, ReasoningEffort.XHIGH -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
                        ) {
                            vibrateTouch(
                                vib,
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
                            vibrateTouch(
                                vib,
                                VibrationEffect.startComposition()
                                    .addPrimitive(
                                        VibrationEffect.Composition.PRIMITIVE_THUD,
                                        if (effort == ReasoningEffort.ULTRA) 0.78f else 0.68f,
                                    )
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
                            vibrateTouch(
                                vib,
                                VibrationEffect.startComposition()
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.56f)
                                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, spec.primitiveScale, 14)
                                    .compose(),
                            )
                            return
                        }
                    }
                }
                if (vib.hasAmplitudeControl()) {
                    if (effort == ReasoningEffort.MAX || effort == ReasoningEffort.ULTRA) {
                        vibrateTouch(
                            vib,
                            VibrationEffect.createWaveform(
                                longArrayOf(0L, 9L, 14L, if (effort == ReasoningEffort.ULTRA) 18L else 16L),
                                intArrayOf(0, if (effort == ReasoningEffort.ULTRA) 168 else 152, 0, spec.amplitude),
                                -1,
                            ),
                        )
                    } else {
                        vibrateTouch(vib, VibrationEffect.createOneShot(spec.durationMs, spec.amplitude))
                    }
                    return
                }
                vibrateTouch(vib, VibrationEffect.createOneShot(spec.durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(
            if (spec.levelIndex >= 4) HapticFeedbackConstants.CONTEXT_CLICK else HapticFeedbackConstants.CLOCK_TICK,
        )
    }

    // -------------------------------------------------------------------------
    // AI Cognitive Choreography (shared by Session & Bot conversations)
    // -------------------------------------------------------------------------

    /**
     * Act 0 (Scheme C only) — Message Send Confirmation:
     * Crisp, feather-light tactile tap on send when using [HapticConnectStyle.CHARGE_LOCK],
     * creating a two-step "sent -> model connected" closure.
     */
    fun messageSendPulse(view: View) {
        if (!isEnabled || !connectWaveformSpec(connectStyle).emitsSendPulse) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.32f)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.28f)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(vib, VibrationEffect.createOneShot(6L, 48))
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Act 1 — Model Connected ("engaged / locked in"):
     * Grounded, unmistakable tactile confirmation when the provider HTTP/CLI handshake succeeds,
     * supporting three user-selectable styles (A: MAGNETIC, B: WARM_PULSE, C: CHARGE_LOCK).
     */
    fun modelConnectedPulse(view: View, style: HapticConnectStyle = connectStyle) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                when (style) {
                    HapticConnectStyle.MAGNETIC -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_THUD,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.56f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.78f, 28)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_TICK,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.52f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.78f, 28)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                    }
                    HapticConnectStyle.WARM_PULSE -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                                VibrationEffect.Composition.PRIMITIVE_THUD,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.58f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.80f, 36)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.54f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.80f, 36)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_TICK,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.46f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.64f, 36)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                    }
                    HapticConnectStyle.CHARGE_LOCK -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.54f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.82f, 18)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_THUD,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.60f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.82f, 26)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            vib.areAllPrimitivesSupported(
                                VibrationEffect.Composition.PRIMITIVE_TICK,
                                VibrationEffect.Composition.PRIMITIVE_CLICK,
                            )
                        ) {
                            val effect = VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.44f)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.60f, 16)
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.82f, 22)
                                .compose()
                            vibrateTouch(vib, effect)
                            return
                        }
                    }
                }
                if (vib.hasAmplitudeControl()) {
                    val spec = connectWaveformSpec(style)
                    vibrateTouch(
                        vib,
                        VibrationEffect.createWaveform(
                            spec.timingsMs.toLongArray(),
                            spec.amplitudes.toIntArray(),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val predefined = when (style) {
                        HapticConnectStyle.MAGNETIC -> VibrationEffect.EFFECT_CLICK
                        HapticConnectStyle.WARM_PULSE -> VibrationEffect.EFFECT_DOUBLE_CLICK
                        HapticConnectStyle.CHARGE_LOCK -> VibrationEffect.EFFECT_HEAVY_CLICK
                    }
                    vibrateTouch(vib, VibrationEffect.createPredefined(predefined))
                    return
                }
                vibrateTouch(vib, VibrationEffect.createOneShot(16L, VibrationEffect.DEFAULT_AMPLITUDE))
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /**
     * Act 2 — Entering Reasoning ("lens focus / pen touches paper"):
     * Deeper, silkier low-frequency dual micro-drop distinctly warmer than [modelConnectedPulse].
     */
    fun reasoningEnterPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.24f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.38f, 24)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.20f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.34f, 26)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(
                        vib,
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 5L, 24L, 7L),
                            intArrayOf(0, 34, 0, 54),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    return
                }
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Act 3 — Reasoning Tool-Step Micro-Pulse ("watch escapement grain"):
     * Gossamer-fine low-frequency grain fired only when a new reasoning/tool step starts.
     * Intentionally silent on coarse motors without primitive/amplitude control so it never
     * degrades into a harsh buzz.
     */
    fun reasoningStepMicroPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() } ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.17f)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.15f)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (vib.hasAmplitudeControl()) {
                vibrateTouch(vib, VibrationEffect.createOneShot(4L, 24))
            }
        } catch (_: Throwable) {
            // Silently ignore on restricted devices
        }
    }

    /**
     * Act 4A — Reasoning Finished -> First Answer Token ("soft exhale"):
     * Feather-light release fired once when sustained reasoning (>=1.5s) transitions to output.
     * Silent on coarse motors without fine amplitude control.
     */
    fun reasoningToAnswerPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() } ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.24f)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.22f)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.20f)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (vib.hasAmplitudeControl()) {
                vibrateTouch(vib, VibrationEffect.createOneShot(5L, 32))
            }
        } catch (_: Throwable) {
            // Silently ignore
        }
    }

    /**
     * Act 4B — Human Intervention Needed ("gentle double knock"):
     * Distinct ascending double-tap when an approval, question, or browser takeover card arrives.
     */
    fun interventionAlertPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.42f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.58f, 48)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(
                        vib,
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 8L, 48L, 11L),
                            intArrayOf(0, 74, 0, 112),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    /**
     * Act 4C — Long Turn Settled ("pen lifted"):
     * Soft decrescendo settle fired once when a longer task (>=4s) finishes cleanly.
     */
    fun turnCompletePulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() } ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vib.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
                )
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.22f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.22f, 20)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.22f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.16f, 24)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
            ) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.24f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.16f, 24)
                    .compose()
                vibrateTouch(vib, effect)
                return
            }
            if (vib.hasAmplitudeControl()) {
                vibrateTouch(
                    vib,
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 6L, 22L, 5L),
                        intArrayOf(0, 40, 0, 24),
                        -1,
                    ),
                )
            }
        } catch (_: Throwable) {
            // Silently ignore
        }
    }

    /**
     * Act 4D — Turn Error / Connection Failure ("muted low thud"):
     * Low-frequency dull stop contrasting with the bright [modelConnectedPulse].
     */
    fun turnErrorPulse(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.52f)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.56f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.32f, 36)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(vib, VibrationEffect.createOneShot(14L, 90))
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /**
     * Playful, airy tactile pop when a Bot adds a reaction badge (e.g. 👀, 👍, ❤️).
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
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.22f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.48f, 16)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.28f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.46f, 18)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(
                        vib,
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 5L, 18L, 8L),
                            intArrayOf(0, 44, 0, 86),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    return
                }
                vibrateTouch(vib, VibrationEffect.createOneShot(10L, VibrationEffect.DEFAULT_AMPLITUDE))
                return
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    // -------------------------------------------------------------------------
    // Physical Gesture Thresholds, Long-Press Mode Transitions & Risk Guard
    // -------------------------------------------------------------------------

    /**
     * Crisp, feather-light physical detent for continuous gestures crossing an invisible threshold:
     * pull-down reveal trigger line, voice slide-to-edit boundary, A-Z index scrub,
     * drag-and-drop dock/side-chat slot crossing, and hold-to-scrub menu hover.
     */
    fun gestureDetent(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.28f)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.26f)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(vib, VibrationEffect.createOneShot(5L, 42))
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /**
     * Refined two-stage pop marking a long-press mode boundary:
     * contextual menu bloom, tile/pill drag pickup, or voice hold-to-talk start.
     */
    fun longPressActivate(view: View) {
        if (!isEnabled) return
        val vib = resolveVibrator(view.context)?.takeIf { it.hasVibrator() }
        if (vib != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.30f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.56f, 16)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    vib.areAllPrimitivesSupported(
                        VibrationEffect.Composition.PRIMITIVE_TICK,
                        VibrationEffect.Composition.PRIMITIVE_CLICK,
                    )
                ) {
                    val effect = VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.32f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.56f, 16)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(
                        vib,
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 6L, 16L, 10L),
                            intArrayOf(0, 52, 0, 104),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Distinct double-transient tactile alert for irreversible / high-risk actions (delete, revoke, lock block). */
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
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.76f)
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.50f, 34)
                        .compose()
                    vibrateTouch(vib, effect)
                    return
                }
                if (vib.hasAmplitudeControl()) {
                    vibrateTouch(
                        vib,
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 11L, 34L, 8L),
                            intArrayOf(0, 148, 0, 92),
                            -1,
                        ),
                    )
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    vibrateTouch(vib, VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
                    return
                }
            } catch (_: Throwable) {
                // Fallback below
            }
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Dispatch a high-level AI turn lifecycle cue emitted by [TurnHapticOrchestrator]. */
    fun playTurnCue(view: View, cue: TurnHapticCue) {
        when (cue) {
            TurnHapticCue.MODEL_CONNECTED -> modelConnectedPulse(view)
            TurnHapticCue.REASONING_ENTER -> reasoningEnterPulse(view)
            TurnHapticCue.REASONING_STEP_MICRO -> reasoningStepMicroPulse(view)
            TurnHapticCue.REASONING_TO_ANSWER -> reasoningToAnswerPulse(view)
            TurnHapticCue.INTERVENTION_ALERT -> interventionAlertPulse(view)
            TurnHapticCue.TURN_COMPLETE -> turnCompletePulse(view)
            TurnHapticCue.TURN_ERROR -> turnErrorPulse(view)
        }
    }
}
