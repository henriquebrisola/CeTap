package com.cetap.app.domain

import com.cetap.app.model.PickerPhase
import com.cetap.app.model.TouchPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FingerPickerEngineTest {

    private fun createEngine(
        selectedIndex: Int = 0,
        rankRevealDelayMillis: Long = 750L,
        randomIndex: (Int) -> Int = { selectedIndex }
    ): FingerPickerEngine =
        FingerPickerEngine(
            countdownDurationMillis = 2_000L,
            postSelectionCooldownMillis = 800L,
            rankRevealDelayMillis = rankRevealDelayMillis,
            randomIndex = randomIndex
        )

    @Test
    fun singleFingerEntersWaitingPhaseWithoutStartingCountdown() {
        val engine = createEngine()
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(100f, 200f), nowMillis = 1_000L)

        assertEquals(PickerPhase.WAITING_FOR_PLAYERS, state.phase)
        assertEquals(1, state.fingers.size)
        assertNull(state.countdownStartedAtMillis)
        assertNull(state.winner)
    }

    @Test
    fun twoFingersStartCountdownWithDistinctColors() {
        val engine = createEngine()
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(100f, 200f), nowMillis = 1_000L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(300f, 400f), nowMillis = 1_300L)

        assertEquals(PickerPhase.COUNTDOWN, state.phase)
        assertEquals(2, state.fingers.size)
        assertEquals(1_300L, state.countdownStartedAtMillis)
        assertNotEquals(state.fingers[1L]?.colorHex, state.fingers[2L]?.colorHex)
    }

    @Test
    fun addingThirdFingerResetsCountdown() {
        val engine = createEngine()
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(10f, 10f), nowMillis = 1_000L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(20f, 20f), nowMillis = 1_200L)
        state = engine.onFingerDown(state, pointerId = 3L, position = TouchPoint(30f, 30f), nowMillis = 2_500L)

        assertEquals(PickerPhase.COUNTDOWN, state.phase)
        assertEquals(3, state.fingers.size)
        assertEquals(2_500L, state.countdownStartedAtMillis)
    }

    @Test
    fun tickSelectsWinnerOnceCountdownCompletes() {
        val engine = createEngine(selectedIndex = 1)
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 10L, position = TouchPoint(50f, 60f), nowMillis = 1_000L)
        state = engine.onFingerDown(state, pointerId = 20L, position = TouchPoint(150f, 260f), nowMillis = 1_500L)

        // Before countdown completes, still in countdown
        state = engine.onTick(state, nowMillis = 3_499L)
        assertEquals(PickerPhase.COUNTDOWN, state.phase)
        assertNull(state.winner)

        // At countdown completion, second sorted candidate (pointerId = 20L) wins
        state = engine.onTick(state, nowMillis = 3_500L)
        assertEquals(PickerPhase.SELECTED, state.phase)
        assertNotNull(state.winner)
        assertEquals(20L, state.winner?.fingerId)
        assertEquals(TouchPoint(150f, 260f), state.winner?.position)
        assertFalse(state.allFingersLiftedAfterSelection)
    }

    @Test
    fun winnerFollowsFingerMovementAndRemainsVisibleWhenLifted() {
        val engine = createEngine(selectedIndex = 0)
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(100f, 100f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(200f, 200f), nowMillis = 100L)
        state = engine.onTick(state, nowMillis = 2_100L)

        // Winner moves their finger
        state = engine.onFingerMove(state, pointerId = 1L, position = TouchPoint(125f, 140f))
        assertEquals(TouchPoint(125f, 140f), state.winner?.position)

        // Both players lift their fingers -> winner remains displayed at last position
        state = engine.onFingerUp(state, pointerId = 1L, nowMillis = 2_200L)
        state = engine.onFingerUp(state, pointerId = 2L, nowMillis = 2_300L)

        assertEquals(PickerPhase.SELECTED, state.phase)
        assertEquals(TouchPoint(125f, 140f), state.winner?.position)
        assertTrue(state.allFingersLiftedAfterSelection)
    }

    @Test
    fun newTouchStartsFreshRoundOnlyAfterAllFingersLiftedAndCooldownElapsed() {
        val engine = createEngine(selectedIndex = 0)
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(10f, 10f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(20f, 20f), nowMillis = 100L)
        state = engine.onTick(state, nowMillis = 2_100L)
        state = engine.onFingerUp(state, pointerId = 1L, nowMillis = 2_200L)
        state = engine.onFingerUp(state, pointerId = 2L, nowMillis = 2_250L)

        // Touch during cooldown (< 800ms after 2_100L) is ignored
        state = engine.onFingerDown(state, pointerId = 3L, position = TouchPoint(50f, 50f), nowMillis = 2_500L)
        assertEquals(PickerPhase.SELECTED, state.phase)

        // Touch after cooldown (>= 2_900L) starts a fresh round immediately
        state = engine.onFingerDown(state, pointerId = 4L, position = TouchPoint(80f, 90f), nowMillis = 3_000L)
        assertEquals(PickerPhase.WAITING_FOR_PLAYERS, state.phase)
        assertEquals(1, state.fingers.size)
        assertNull(state.winner)
    }

    @Test
    fun liftingBackToOneFingerCancelsCountdown() {
        val engine = createEngine()
        var state = engine.initialState()

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(10f, 10f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(20f, 20f), nowMillis = 100L)
        state = engine.onFingerUp(state, pointerId = 2L, nowMillis = 500L)

        assertEquals(PickerPhase.WAITING_FOR_PLAYERS, state.phase)
        assertNull(state.countdownStartedAtMillis)

        state = engine.onFingerUp(state, pointerId = 1L, nowMillis = 700L)
        assertEquals(PickerPhase.IDLE, state.phase)
        assertTrue(state.fingers.isEmpty())
    }

    @Test
    fun fullOrderModeShufflesAllPlayersAndRevealsSequentiallyWithDelay() {
        // Deterministic pick sequence from remaining pool [10, 20, 30, 40]:
        // pick index 2 -> 30 (1º), pool [10, 20, 40]
        // pick index 0 -> 10 (2º), pool [20, 40]
        // pick index 1 -> 40 (3º), pool [20]
        // pick index 0 -> 20 (4º)
        val picks = ArrayDeque(listOf(2, 0, 1, 0))
        val engine = createEngine(
            rankRevealDelayMillis = 750L,
            randomIndex = { picks.removeFirst() }
        )
        var state = engine.initialState(rankAllPlayers = true)

        state = engine.onFingerDown(state, pointerId = 10L, position = TouchPoint(10f, 10f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 20L, position = TouchPoint(20f, 20f), nowMillis = 100L)
        state = engine.onFingerDown(state, pointerId = 30L, position = TouchPoint(30f, 30f), nowMillis = 200L)
        state = engine.onFingerDown(state, pointerId = 40L, position = TouchPoint(40f, 40f), nowMillis = 300L)

        // Countdown finishes at 2_300L -> only 1º revealed immediately
        state = engine.onTick(state, nowMillis = 2_300L)
        assertEquals(PickerPhase.SELECTED, state.phase)
        assertEquals(listOf(30L, 10L, 40L, 20L), state.rankings.map { it.fingerId })
        assertEquals(listOf(1, 2, 3, 4), state.rankings.map { it.rank })
        assertEquals(1, state.revealedCount)
        assertTrue(state.isRevealingRankings)
        assertFalse(state.isRevealComplete)
        assertEquals(2_300L, state.rankings[0].revealedAtMillis)
        assertNull(state.rankings[1].revealedAtMillis)

        // Before 750ms elapses, still only 1º revealed
        state = engine.onTick(state, nowMillis = 3_049L)
        assertEquals(1, state.revealedCount)

        // At +750ms (3_050L) -> 2º revealed
        state = engine.onTick(state, nowMillis = 3_050L)
        assertEquals(2, state.revealedCount)
        assertEquals(3_050L, state.rankings[1].revealedAtMillis)
        assertNull(state.rankings[2].revealedAtMillis)

        // At +1500ms (3_800L) -> 3º revealed
        state = engine.onTick(state, nowMillis = 3_800L)
        assertEquals(3, state.revealedCount)
        assertEquals(3_800L, state.rankings[2].revealedAtMillis)
        assertFalse(state.isRevealComplete)

        // At +2250ms (4_550L) -> 4º revealed, sequence complete
        state = engine.onTick(state, nowMillis = 4_550L)
        assertEquals(4, state.revealedCount)
        assertEquals(4_550L, state.rankings[3].revealedAtMillis)
        assertEquals(4_550L, state.lastRevealAtMillis)
        assertTrue(state.isRevealComplete)
        assertFalse(state.isRevealingRankings)
    }

    @Test
    fun fullOrderModeContinuesRevealingEvenIfAllFingersLiftEarly() {
        val engine = createEngine(
            selectedIndex = 0,
            rankRevealDelayMillis = 750L
        )
        var state = engine.initialState(rankAllPlayers = true)

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(100f, 100f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(200f, 200f), nowMillis = 100L)
        state = engine.onFingerDown(state, pointerId = 3L, position = TouchPoint(300f, 300f), nowMillis = 200L)
        state = engine.onTick(state, nowMillis = 2_200L)

        // All players lift immediately after 1º is shown
        state = engine.onFingerUp(state, pointerId = 1L, nowMillis = 2_250L)
        state = engine.onFingerUp(state, pointerId = 2L, nowMillis = 2_260L)
        state = engine.onFingerUp(state, pointerId = 3L, nowMillis = 2_270L)
        assertTrue(state.allFingersLiftedAfterSelection)
        assertTrue(state.fingers.isEmpty())

        // 2º and 3º still reveal at their last known positions
        state = engine.onTick(state, nowMillis = 2_950L)
        assertEquals(2, state.revealedCount)
        assertEquals(TouchPoint(200f, 200f), state.rankings[1].position)

        state = engine.onTick(state, nowMillis = 3_700L)
        assertEquals(3, state.revealedCount)
        assertEquals(TouchPoint(300f, 300f), state.rankings[2].position)
        assertTrue(state.isRevealComplete)
    }

    @Test
    fun fullOrderModeBlocksRestartUntilAllRanksRevealedAndCooldownElapsed() {
        val engine = createEngine(
            selectedIndex = 0,
            rankRevealDelayMillis = 750L
        )
        var state = engine.initialState(rankAllPlayers = true)

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(10f, 10f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(20f, 20f), nowMillis = 100L)
        state = engine.onTick(state, nowMillis = 2_100L)
        state = engine.onFingerUp(state, pointerId = 1L, nowMillis = 2_150L)
        state = engine.onFingerUp(state, pointerId = 2L, nowMillis = 2_160L)

        // Tap while 2º is not yet revealed -> ignored
        state = engine.onFingerDown(state, pointerId = 3L, position = TouchPoint(50f, 50f), nowMillis = 2_500L)
        assertEquals(PickerPhase.SELECTED, state.phase)
        assertEquals(1, state.revealedCount)

        // Reveal 2º at 2_850L
        state = engine.onTick(state, nowMillis = 2_850L)
        assertTrue(state.isRevealComplete)

        // Tap during cooldown (< 800ms after 2_850L) -> ignored
        state = engine.onFingerDown(state, pointerId = 4L, position = TouchPoint(60f, 60f), nowMillis = 3_649L)
        assertEquals(PickerPhase.SELECTED, state.phase)

        // Tap after cooldown (>= 3_650L) -> starts fresh round preserving rankAllPlayers = true
        state = engine.onFingerDown(state, pointerId = 5L, position = TouchPoint(70f, 70f), nowMillis = 3_650L)
        assertEquals(PickerPhase.WAITING_FOR_PLAYERS, state.phase)
        assertTrue(state.rankAllPlayers)
        assertEquals(1, state.fingers.size)
        assertTrue(state.rankings.isEmpty())
    }

    @Test
    fun fullOrderModeTracksMovementForBothRevealedAndUnrevealedFingers() {
        val engine = createEngine(
            selectedIndex = 0,
            rankRevealDelayMillis = 750L
        )
        var state = engine.initialState(rankAllPlayers = true)

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(10f, 10f), nowMillis = 0L)
        state = engine.onFingerDown(state, pointerId = 2L, position = TouchPoint(20f, 20f), nowMillis = 100L)
        state = engine.onTick(state, nowMillis = 2_100L)

        // Move revealed 1º and unrevealed 2º
        state = engine.onFingerMove(state, pointerId = 1L, position = TouchPoint(110f, 115f))
        state = engine.onFingerMove(state, pointerId = 2L, position = TouchPoint(220f, 225f))

        assertEquals(TouchPoint(110f, 115f), state.rankings[0].position)
        assertEquals(TouchPoint(220f, 225f), state.rankings[1].position)
    }

    @Test
    fun setRankAllPlayersOnlyAppliesInIdlePhase() {
        val engine = createEngine()
        var state = engine.initialState()

        assertFalse(state.rankAllPlayers)
        state = engine.setRankAllPlayers(state, true)
        assertTrue(state.rankAllPlayers)

        state = engine.onFingerDown(state, pointerId = 1L, position = TouchPoint(10f, 10f), nowMillis = 0L)
        state = engine.setRankAllPlayers(state, false)
        assertTrue(state.rankAllPlayers)
    }
}
