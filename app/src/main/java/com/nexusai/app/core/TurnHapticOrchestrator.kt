package com.nexusai.app.core

/**
 * Semantic haptic cues for an AI turn's cognitive lifecycle, shared identically by
 * Session chats and Bot conversations (direct, side-chat, and group).
 */
enum class TurnHapticCue {
    MODEL_CONNECTED,
    REASONING_ENTER,
    REASONING_STEP_MICRO,
    REASONING_TO_ANSWER,
    INTERVENTION_ALERT,
    TURN_COMPLETE,
    TURN_ERROR,
}

/**
 * Immutable snapshot of one assistant message / bot bubble fed into [TurnHapticOrchestrator]
 * on each UI bind or streaming update.
 */
data class TurnHapticSnapshot(
    val turnId: String,
    val isRunning: Boolean,
    val thinkingText: String = "",
    val nonWarningStepKeys: List<String> = emptyList(),
    val hasFatalStepError: Boolean = false,
    val answerText: String = "",
    val isErrorText: Boolean = false,
    val isInterruptedText: Boolean = false,
    val pendingInterventionKeys: List<String> = emptyList(),
)

/**
 * Pure, deterministic state machine coordinating AI turn tactile cues with:
 * - Heartbeat separation (`MIN_CONNECT_TO_REASONING_GAP_MS`) so "model connected" and
 *   "entering reasoning" never collide into a muddy buzz on fast providers.
 * - Ultra-restrained tool-step micro-pulses (per-step dedupe + `MIN_STEP_MICRO_COOLDOWN_MS`,
 *   with zero buzz on raw thinking-text token streaming).
 * - Sustained reasoning -> answer exhale (`MIN_REASONING_FOR_EXHALE_MS`).
 * - Long-task completion settle (`MIN_TURN_FOR_COMPLETE_MS`).
 * - Immediate intervention alert for approval / question / browser-takeover cards.
 * - Distinct error feedback, silent cancellation on user stop, and graceful fallback
 *   when connected to an older daemon without `turn.phase` events.
 */
class TurnHapticOrchestrator(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val scheduleDelayed: (delayMs: Long, block: () -> Unit) -> (() -> Unit),
    private val canEmit: () -> Boolean,
    private val onEmit: (TurnHapticCue) -> Unit,
) {
    companion object {
        const val MIN_CONNECT_TO_REASONING_GAP_MS = 280L
        const val MIN_STEP_MICRO_AFTER_ENTER_MS = 350L
        const val MIN_STEP_MICRO_COOLDOWN_MS = 800L
        const val MIN_REASONING_FOR_EXHALE_MS = 350L
        const val MIN_TURN_FOR_COMPLETE_MS = 4000L
        const val MIN_CUE_SPACER_MS = 260L
        const val MIN_CONCLUSION_TO_COMPLETE_GAP_MS = 600L
        const val INTERVENTION_COMPLETE_SUPPRESS_MS = 800L
        private const val MAX_TRACKED_TURNS = 24
    }

    private class TurnState(
        val turnId: String,
        val startedAtMs: Long,
    ) {
        var connectedFired: Boolean = false
        var connectedAtMs: Long = 0L
        var reasoningEntered: Boolean = false
        var seededInProgressReasoning: Boolean = false
        var reasoningEnteredAtMs: Long = 0L
        var pendingReasoningCancel: (() -> Unit)? = null
        var pendingExhaleCancel: (() -> Unit)? = null
        var pendingCompleteCancel: (() -> Unit)? = null
        val seenStepKeys: MutableSet<String> = linkedSetOf()
        var lastStepMicroAtMs: Long = 0L
        var answerEntered: Boolean = false
        val seenInterventionKeys: MutableSet<String> = linkedSetOf()
        var lastInterventionAtMs: Long = 0L
        var lastCue: TurnHapticCue? = null
        var lastCueAtMs: Long = 0L
        var finished: Boolean = false
    }

    private val tracked = linkedMapOf<String, TurnState>()

    fun isTracking(turnId: String): Boolean = tracked.containsKey(turnId)

    // Avoid rebuilding text and step lists for settled history on every stream update.
    fun needsSnapshot(turnId: String): Boolean {
        val state = tracked[turnId] ?: return false
        return !state.finished || state.pendingCompleteCancel != null
    }

    /**
     * Begin tracking a freshly created assistant turn (after user send or when a new
     * live replying bot bubble spawns in an already-open conversation).
     */
    fun trackTurn(turnId: String, preConnected: Boolean = false) {
        if (turnId.isBlank()) return
        val existing = tracked[turnId]
        if (existing != null) {
            if (existing.finished) {
                // Regenerated message reusing the same turnId must start a clean lifecycle.
                cancelPendingFor(tracked.remove(turnId))
            } else {
                if (preConnected && !existing.connectedFired) {
                    onModelConnected(turnId)
                }
                return
            }
        }
        pruneOldTurnsIfNeeded()
        val state = TurnState(turnId = turnId, startedAtMs = clockMs())
        tracked[turnId] = state
        if (preConnected) {
            onModelConnected(turnId)
        }
    }

    /**
     * Record an already-existing turn when opening a conversation so historical content
     * or already-active cards never fire spurious haptics on navigation.
     */
    fun seedExistingTurn(snapshot: TurnHapticSnapshot) {
        if (snapshot.turnId.isBlank()) return
        cancelPendingFor(tracked.remove(snapshot.turnId))
        val now = clockMs()
        val state = TurnState(turnId = snapshot.turnId, startedAtMs = now).apply {
            val hasReasoning = snapshot.thinkingText.isNotBlank() || snapshot.nonWarningStepKeys.isNotEmpty()
            val hasAnswer = snapshot.answerText.isNotBlank() && !snapshot.isErrorText && !snapshot.isInterruptedText
            connectedFired = hasReasoning || hasAnswer || !snapshot.isRunning
            connectedAtMs = if (connectedFired) now else 0L
            reasoningEntered = hasReasoning
            seededInProgressReasoning = snapshot.isRunning && hasReasoning && !hasAnswer
            reasoningEnteredAtMs = if (hasReasoning) now else 0L
            seenStepKeys.addAll(snapshot.nonWarningStepKeys)
            answerEntered = hasAnswer
            seenInterventionKeys.addAll(snapshot.pendingInterventionKeys)
            finished = !snapshot.isRunning
        }
        pruneOldTurnsIfNeeded()
        tracked[snapshot.turnId] = state
    }

    /** This orchestrator belongs to one visible conversation. Stop synchronously,
     * before the store publishes any partially completed answer as non-running. */
    fun cancelActiveTurns() {
        for (state in tracked.values) {
            cancelPendingFor(state)
            state.finished = true
        }
    }

    /** A late phase notification alone cannot restart a stopped or completed turn. */
    fun receiveConnected(turnId: String) {
        if (!isTracking(turnId)) trackTurn(turnId)
        onModelConnected(turnId)
    }

    /**
     * Explicit Act-1 trigger from daemon `turn.phase` ("connected") or mobile direct API HTTP 200.
     */
    fun onModelConnected(turnId: String) {
        if (turnId.isBlank()) return
        val state = tracked[turnId] ?: return
        if (state.connectedFired || state.finished) return
        val now = clockMs()
        state.connectedFired = true
        state.connectedAtMs = now
        emitIfAllowed(state, TurnHapticCue.MODEL_CONNECTED, now)
    }

    /**
     * Feed the latest live snapshot of a tracked turn.
     */
    fun onTurnSnapshot(snapshot: TurnHapticSnapshot) {
        val state = tracked[snapshot.turnId] ?: return
        if (snapshot.isInterruptedText) {
            cancelPendingFor(state)
            state.finished = true
            return
        }
        if (state.finished) return
        val now = clockMs()

        val hasThinking = snapshot.thinkingText.isNotBlank()
        val nonWarningSteps = snapshot.nonWarningStepKeys
        val hasReasoningSignal = (hasThinking || nonWarningSteps.isNotEmpty()) && !snapshot.isErrorText && !snapshot.hasFatalStepError
        val hasAnswerSignal = snapshot.answerText.isNotBlank() && !snapshot.isErrorText && !snapshot.isInterruptedText
        val isError = snapshot.isErrorText || snapshot.hasFatalStepError

        // 1. Intervention alerts (approval / question / browser takeover) — always highest priority.
        var firedIntervention = false
        for (key in snapshot.pendingInterventionKeys) {
            if (state.seenInterventionKeys.add(key)) {
                firedIntervention = true
            }
        }
        if (snapshot.pendingInterventionKeys.isNotEmpty()) {
            // A waiting card owns this frame. Consume co-delivered progress silently
            // so rebinding the same card cannot replay "connected" or "thinking".
            cancelPendingFor(state)
            if (!state.connectedFired) {
                state.connectedFired = true
                state.connectedAtMs = now
            }
            if (hasReasoningSignal && !state.reasoningEntered) {
                state.reasoningEntered = true
                state.reasoningEnteredAtMs = now
            }
            state.seenStepKeys.addAll(nonWarningSteps)
            if (hasAnswerSignal) state.answerEntered = true
            if (firedIntervention) {
                state.lastInterventionAtMs = now
                emitIfAllowed(state, TurnHapticCue.INTERVENTION_ALERT, now)
            }
            return
        }

        // 2. Active non-error progression: connected -> reasoning enter -> tool step micro -> exhale.
        if (!isError) {
            if (hasReasoningSignal) {
                if (!state.connectedFired) {
                    // Graceful fallback for older daemons without explicit `turn.phase`.
                    state.connectedFired = true
                    state.connectedAtMs = now
                    emitIfAllowed(state, TurnHapticCue.MODEL_CONNECTED, now)
                }
                if (!state.reasoningEntered) {
                    state.reasoningEntered = true
                    state.seenStepKeys.addAll(nonWarningSteps)
                    val elapsedSinceConnect = now - state.connectedAtMs
                    val neededDelay = (MIN_CONNECT_TO_REASONING_GAP_MS - elapsedSinceConnect).coerceAtLeast(0L)
                    if (neededDelay == 0L) {
                        state.reasoningEnteredAtMs = now
                        emitIfAllowed(state, TurnHapticCue.REASONING_ENTER, now)
                    } else {
                        state.reasoningEnteredAtMs = now + neededDelay
                        state.pendingReasoningCancel?.invoke()
                        state.pendingReasoningCancel = scheduleDelayed(neededDelay) {
                            state.pendingReasoningCancel = null
                            if (!state.finished) {
                                val fireAt = clockMs()
                                state.reasoningEnteredAtMs = fireAt
                                emitIfAllowed(state, TurnHapticCue.REASONING_ENTER, fireAt)
                            }
                        }
                    }
                } else {
                    // Already in reasoning: fire ultra-fine micro-pulse ONLY for new tool steps (1B).
                    var hasNewStep = false
                    for (k in nonWarningSteps) {
                        if (state.seenStepKeys.add(k)) {
                            hasNewStep = true
                        }
                    }
                    if (hasNewStep &&
                        state.pendingReasoningCancel == null &&
                        now - state.reasoningEnteredAtMs >= MIN_STEP_MICRO_AFTER_ENTER_MS &&
                        now - state.lastStepMicroAtMs >= MIN_STEP_MICRO_COOLDOWN_MS &&
                        (state.lastCue == null || now - state.lastCueAtMs >= MIN_CUE_SPACER_MS) &&
                        !hasAnswerSignal
                    ) {
                        state.lastStepMicroAtMs = now
                        emitIfAllowed(state, TurnHapticCue.REASONING_STEP_MICRO, now)
                    }
                }
            }

            if (hasAnswerSignal) {
                if (!state.connectedFired) {
                    // Direct non-thinking reply without prior `turn.phase` signal.
                    state.connectedFired = true
                    state.connectedAtMs = now
                    state.answerEntered = true
                    emitIfAllowed(state, TurnHapticCue.MODEL_CONNECTED, now)
                } else if (!state.answerEntered) {
                    state.answerEntered = true
                    if (state.reasoningEntered) {
                        // Reasoning already concluded — cancel any deferred "entering reasoning" pulse.
                        state.pendingReasoningCancel?.invoke()
                        state.pendingReasoningCancel = null
                        val spacerDelay = if (state.lastCue != null) {
                            (MIN_CUE_SPACER_MS - (now - state.lastCueAtMs)).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        if (spacerDelay == 0L) {
                            emitIfAllowed(state, TurnHapticCue.REASONING_TO_ANSWER, now)
                        } else {
                            state.pendingExhaleCancel?.invoke()
                            state.pendingExhaleCancel = scheduleDelayed(spacerDelay) {
                                state.pendingExhaleCancel = null
                                if (!state.finished) {
                                    emitIfAllowed(state, TurnHapticCue.REASONING_TO_ANSWER, clockMs())
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Turn terminal settlement (error vs interrupted vs reasoning/long-task complete).
        if (!snapshot.isRunning) {
            state.finished = true
            state.pendingReasoningCancel?.invoke()
            state.pendingReasoningCancel = null
            state.pendingExhaleCancel?.invoke()
            state.pendingExhaleCancel = null
            when {
                isError -> {
                    state.pendingCompleteCancel?.invoke()
                    state.pendingCompleteCancel = null
                    emitIfAllowed(state, TurnHapticCue.TURN_ERROR, now)
                }
                hasAnswerSignal || hasReasoningSignal -> {
                    val totalDuration = now - state.startedAtMs
                    val recentIntervention = state.seenInterventionKeys.isNotEmpty() &&
                        (now - state.lastInterventionAtMs) < INTERVENTION_COMPLETE_SUPPRESS_MS
                    val justSignaledConclusion = state.lastCue == TurnHapticCue.REASONING_TO_ANSWER &&
                        (now - state.lastCueAtMs) < MIN_CONCLUSION_TO_COMPLETE_GAP_MS
                    val eligibleForComplete = state.reasoningEntered || totalDuration >= MIN_TURN_FOR_COMPLETE_MS
                    if (eligibleForComplete && !recentIntervention && !justSignaledConclusion) {
                        val spacerDelay = if (state.lastCue != null) {
                            (MIN_CUE_SPACER_MS - (now - state.lastCueAtMs)).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        if (spacerDelay == 0L) {
                            emitIfAllowed(state, TurnHapticCue.TURN_COMPLETE, now)
                        } else {
                            state.pendingCompleteCancel?.invoke()
                            state.pendingCompleteCancel = scheduleDelayed(spacerDelay) {
                                state.pendingCompleteCancel = null
                                emitIfAllowed(state, TurnHapticCue.TURN_COMPLETE, clockMs())
                            }
                        }
                    }
                }
            }
        }
    }

    /** Clear all tracked turns and cancel pending timers (on session/conv switch or detach). */
    fun reset() {
        tracked.values.forEach { cancelPendingFor(it) }
        tracked.clear()
    }

    private fun cancelPendingFor(state: TurnState?) {
        if (state == null) return
        state.pendingReasoningCancel?.invoke()
        state.pendingReasoningCancel = null
        state.pendingExhaleCancel?.invoke()
        state.pendingExhaleCancel = null
        state.pendingCompleteCancel?.invoke()
        state.pendingCompleteCancel = null
    }

    private fun emitIfAllowed(state: TurnState, cue: TurnHapticCue, now: Long) {
        if (!canEmit()) return
        state.lastCue = cue
        state.lastCueAtMs = now
        onEmit(cue)
    }

    private fun pruneOldTurnsIfNeeded() {
        while (tracked.size >= MAX_TRACKED_TURNS) {
            val oldestKey = tracked.entries.firstOrNull()?.key ?: break
            cancelPendingFor(tracked.remove(oldestKey))
        }
    }
}
