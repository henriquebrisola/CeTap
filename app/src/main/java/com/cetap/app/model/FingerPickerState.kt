package com.cetap.app.model

data class TouchPoint(
    val x: Float,
    val y: Float
)

data class FingerTouch(
    val id: Long,
    val position: TouchPoint,
    val colorHex: Long
)

data class RankedFinger(
    val fingerId: Long,
    val rank: Int,
    val position: TouchPoint,
    val colorHex: Long,
    val revealedAtMillis: Long? = null
)

enum class PickerPhase {
    IDLE,
    WAITING_FOR_PLAYERS,
    COUNTDOWN,
    SELECTED
}

data class FingerPickerState(
    val fingers: Map<Long, FingerTouch> = emptyMap(),
    val phase: PickerPhase = PickerPhase.IDLE,
    val rankAllPlayers: Boolean = false,
    val countdownStartedAtMillis: Long? = null,
    val countdownDurationMillis: Long = DEFAULT_COUNTDOWN_DURATION_MS,
    val rankings: List<RankedFinger> = emptyList(),
    val revealedCount: Int = 0,
    val selectionStartedAtMillis: Long? = null,
    val lastRevealAtMillis: Long? = null,
    val rankRevealDelayMillis: Long = DEFAULT_RANK_REVEAL_DELAY_MS,
    val allFingersLiftedAfterSelection: Boolean = false
) {
    val winner: RankedFinger?
        get() = rankings.firstOrNull()

    val revealedRankings: List<RankedFinger>
        get() = rankings.take(revealedCount)

    val unrevealedRankings: List<RankedFinger>
        get() = rankings.drop(revealedCount)

    val isRevealComplete: Boolean
        get() = phase == PickerPhase.SELECTED &&
            rankings.isNotEmpty() &&
            revealedCount >= rankings.size

    val isRevealingRankings: Boolean
        get() = phase == PickerPhase.SELECTED &&
            revealedCount < rankings.size

    fun countdownProgress(nowMillis: Long): Float {
        if (phase != PickerPhase.COUNTDOWN) return 0f
        val startedAt = countdownStartedAtMillis ?: return 0f
        if (countdownDurationMillis <= 0L) return 1f
        val elapsed = (nowMillis - startedAt).coerceAtLeast(0L)
        return (elapsed.toFloat() / countdownDurationMillis.toFloat()).coerceIn(0f, 1f)
    }

    companion object {
        const val MIN_PLAYERS = 2
        const val DEFAULT_COUNTDOWN_DURATION_MS = 2_500L
        const val DEFAULT_POST_SELECTION_COOLDOWN_MS = 900L
        const val DEFAULT_RANK_REVEAL_DELAY_MS = 750L
    }
}
