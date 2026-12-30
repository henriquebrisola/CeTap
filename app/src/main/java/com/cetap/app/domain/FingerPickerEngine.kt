package com.cetap.app.domain

import com.cetap.app.model.FingerPalette
import com.cetap.app.model.FingerPickerState
import com.cetap.app.model.FingerTouch
import com.cetap.app.model.PickerPhase
import com.cetap.app.model.RankedFinger
import com.cetap.app.model.TouchPoint
import java.security.SecureRandom

/**
 * Pure state machine managing multi-touch finger tracking, countdown stability,
 * and fair random selection of the first player or full player ordering.
 */
class FingerPickerEngine(
    private val countdownDurationMillis: Long = FingerPickerState.DEFAULT_COUNTDOWN_DURATION_MS,
    private val postSelectionCooldownMillis: Long = FingerPickerState.DEFAULT_POST_SELECTION_COOLDOWN_MS,
    private val rankRevealDelayMillis: Long = FingerPickerState.DEFAULT_RANK_REVEAL_DELAY_MS,
    private val palette: List<Long> = FingerPalette.colors,
    private val randomIndex: (Int) -> Int = { bound -> SecureRandom().nextInt(bound) }
) {

    fun initialState(rankAllPlayers: Boolean = false): FingerPickerState = FingerPickerState(
        rankAllPlayers = rankAllPlayers,
        countdownDurationMillis = countdownDurationMillis,
        rankRevealDelayMillis = rankRevealDelayMillis
    )

    fun setRankAllPlayers(
        state: FingerPickerState,
        enabled: Boolean
    ): FingerPickerState {
        if (state.phase != PickerPhase.IDLE) return state
        return state.copy(rankAllPlayers = enabled)
    }

    fun onFingerDown(
        state: FingerPickerState,
        pointerId: Long,
        position: TouchPoint,
        nowMillis: Long
    ): FingerPickerState {
        if (state.phase == PickerPhase.SELECTED) {
            if (!state.isRevealComplete) {
                return state
            }
            val lastRevealAt = state.lastRevealAtMillis
            val cooldownElapsed = lastRevealAt == null ||
                (nowMillis - lastRevealAt) >= postSelectionCooldownMillis
            return if (state.allFingersLiftedAfterSelection && cooldownElapsed) {
                startFreshRoundWithFinger(
                    pointerId = pointerId,
                    position = position,
                    rankAllPlayers = state.rankAllPlayers
                )
            } else {
                state
            }
        }

        if (pointerId in state.fingers) {
            return onFingerMove(state, pointerId, position)
        }

        val assignedColor = pickNextColor(state.fingers.values)
        val updatedFingers = state.fingers + (
            pointerId to FingerTouch(
                id = pointerId,
                position = position,
                colorHex = assignedColor
            )
        )

        return recomputeActivePhase(
            state = state.copy(fingers = updatedFingers),
            nowMillis = nowMillis
        )
    }

    fun onFingerMove(
        state: FingerPickerState,
        pointerId: Long,
        position: TouchPoint
    ): FingerPickerState {
        val existing = state.fingers[pointerId]
        val updatedFingers = if (existing != null) {
            state.fingers + (pointerId to existing.copy(position = position))
        } else {
            state.fingers
        }

        val updatedRankings = if (
            state.phase == PickerPhase.SELECTED &&
            state.rankings.any { it.fingerId == pointerId }
        ) {
            state.rankings.map { entry ->
                if (entry.fingerId == pointerId) {
                    entry.copy(position = position)
                } else {
                    entry
                }
            }
        } else {
            state.rankings
        }

        return state.copy(
            fingers = updatedFingers,
            rankings = updatedRankings
        )
    }

    fun onFingerUp(
        state: FingerPickerState,
        pointerId: Long,
        nowMillis: Long
    ): FingerPickerState {
        if (pointerId !in state.fingers) {
            return if (state.phase == PickerPhase.SELECTED && state.fingers.isEmpty()) {
                state.copy(allFingersLiftedAfterSelection = true)
            } else {
                state
            }
        }

        val updatedFingers = state.fingers - pointerId

        if (state.phase == PickerPhase.SELECTED) {
            return state.copy(
                fingers = updatedFingers,
                allFingersLiftedAfterSelection = state.allFingersLiftedAfterSelection ||
                    updatedFingers.isEmpty()
            )
        }

        return recomputeActivePhase(
            state = state.copy(fingers = updatedFingers),
            nowMillis = nowMillis
        )
    }

    fun onTick(
        state: FingerPickerState,
        nowMillis: Long
    ): FingerPickerState {
        if (state.phase == PickerPhase.SELECTED) {
            return advanceRankReveal(state, nowMillis)
        }

        if (state.phase != PickerPhase.COUNTDOWN) return state
        val startedAt = state.countdownStartedAtMillis ?: return state
        if (state.fingers.size < FingerPickerState.MIN_PLAYERS) {
            return recomputeActivePhase(state, nowMillis)
        }

        if (nowMillis - startedAt < state.countdownDurationMillis) {
            return state
        }

        val candidates = state.fingers.values.sortedBy { it.id }
        val rankings = if (state.rankAllPlayers) {
            shuffleCandidates(candidates).mapIndexed { index, finger ->
                RankedFinger(
                    fingerId = finger.id,
                    rank = index + 1,
                    position = finger.position,
                    colorHex = finger.colorHex,
                    revealedAtMillis = if (index == 0) nowMillis else null
                )
            }
        } else {
            val chosenIndex = randomIndex(candidates.size).coerceIn(0, candidates.lastIndex)
            val chosenFinger = candidates[chosenIndex]
            listOf(
                RankedFinger(
                    fingerId = chosenFinger.id,
                    rank = 1,
                    position = chosenFinger.position,
                    colorHex = chosenFinger.colorHex,
                    revealedAtMillis = nowMillis
                )
            )
        }

        return state.copy(
            phase = PickerPhase.SELECTED,
            countdownStartedAtMillis = null,
            rankings = rankings,
            revealedCount = 1,
            selectionStartedAtMillis = nowMillis,
            lastRevealAtMillis = nowMillis,
            allFingersLiftedAfterSelection = false
        )
    }

    fun reset(rankAllPlayers: Boolean = false): FingerPickerState =
        initialState(rankAllPlayers = rankAllPlayers)

    private fun advanceRankReveal(
        state: FingerPickerState,
        nowMillis: Long
    ): FingerPickerState {
        if (!state.isRevealingRankings) return state
        val startedAt = state.selectionStartedAtMillis ?: return state
        val elapsed = (nowMillis - startedAt).coerceAtLeast(0L)
        val steps = if (state.rankRevealDelayMillis <= 0L) {
            state.rankings.size
        } else {
            (elapsed / state.rankRevealDelayMillis).toInt() + 1
        }
        val nextRevealedCount = steps.coerceIn(state.revealedCount, state.rankings.size)
        if (nextRevealedCount <= state.revealedCount) return state

        val updatedRankings = state.rankings.mapIndexed { index, entry ->
            if (index in state.revealedCount until nextRevealedCount && entry.revealedAtMillis == null) {
                entry.copy(revealedAtMillis = nowMillis)
            } else {
                entry
            }
        }

        return state.copy(
            rankings = updatedRankings,
            revealedCount = nextRevealedCount,
            lastRevealAtMillis = nowMillis
        )
    }

    private fun shuffleCandidates(candidates: List<FingerTouch>): List<FingerTouch> {
        val pool = candidates.toMutableList()
        val ordered = ArrayList<FingerTouch>(pool.size)
        while (pool.isNotEmpty()) {
            val chosenIndex = randomIndex(pool.size).coerceIn(0, pool.lastIndex)
            ordered.add(pool.removeAt(chosenIndex))
        }
        return ordered
    }

    private fun startFreshRoundWithFinger(
        pointerId: Long,
        position: TouchPoint,
        rankAllPlayers: Boolean
    ): FingerPickerState {
        val finger = FingerTouch(
            id = pointerId,
            position = position,
            colorHex = palette.first()
        )
        return FingerPickerState(
            fingers = mapOf(pointerId to finger),
            phase = PickerPhase.WAITING_FOR_PLAYERS,
            rankAllPlayers = rankAllPlayers,
            countdownStartedAtMillis = null,
            countdownDurationMillis = countdownDurationMillis,
            rankings = emptyList(),
            revealedCount = 0,
            selectionStartedAtMillis = null,
            lastRevealAtMillis = null,
            rankRevealDelayMillis = rankRevealDelayMillis,
            allFingersLiftedAfterSelection = false
        )
    }

    private fun recomputeActivePhase(
        state: FingerPickerState,
        nowMillis: Long
    ): FingerPickerState {
        return when {
            state.fingers.isEmpty() -> state.copy(
                phase = PickerPhase.IDLE,
                countdownStartedAtMillis = null,
                rankings = emptyList(),
                revealedCount = 0,
                selectionStartedAtMillis = null,
                lastRevealAtMillis = null,
                allFingersLiftedAfterSelection = false
            )

            state.fingers.size < FingerPickerState.MIN_PLAYERS -> state.copy(
                phase = PickerPhase.WAITING_FOR_PLAYERS,
                countdownStartedAtMillis = null,
                rankings = emptyList(),
                revealedCount = 0,
                selectionStartedAtMillis = null,
                lastRevealAtMillis = null,
                allFingersLiftedAfterSelection = false
            )

            else -> state.copy(
                phase = PickerPhase.COUNTDOWN,
                countdownStartedAtMillis = nowMillis,
                rankings = emptyList(),
                revealedCount = 0,
                selectionStartedAtMillis = null,
                lastRevealAtMillis = null,
                allFingersLiftedAfterSelection = false
            )
        }
    }

    private fun pickNextColor(activeFingers: Collection<FingerTouch>): Long {
        val usedColors = activeFingers.mapTo(HashSet()) { it.colorHex }
        val unused = palette.firstOrNull { it !in usedColors }
        if (unused != null) return unused
        return palette[activeFingers.size % palette.size]
    }
}
