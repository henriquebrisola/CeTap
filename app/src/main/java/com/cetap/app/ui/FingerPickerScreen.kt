package com.cetap.app.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cetap.app.R
import com.cetap.app.ads.AdBanner
import com.cetap.app.billing.BillingUiState
import com.cetap.app.billing.RemoveAdsPlan
import com.cetap.app.data.PickerPreferences
import com.cetap.app.domain.FingerPickerEngine
import com.cetap.app.model.FingerPickerState
import com.cetap.app.model.FingerTouch
import com.cetap.app.model.PickerPhase
import com.cetap.app.model.RankedFinger
import com.cetap.app.model.TouchPoint
import com.cetap.app.ui.theme.AppAccent
import com.cetap.app.ui.theme.AppBackground
import com.cetap.app.ui.theme.AppMutedText
import com.cetap.app.ui.theme.AppOnBackground
import com.cetap.app.ui.theme.AppSurface
import kotlinx.coroutines.delay

private const val WINNER_REVEAL_ANIMATION_MS = 650L
private const val RUNNER_UP_REVEAL_ANIMATION_MS = 420L

@Composable
fun FingerPickerScreen(
    modifier: Modifier = Modifier,
    engine: FingerPickerEngine = remember { FingerPickerEngine() },
    billingState: BillingUiState = BillingUiState(),
    onPurchaseRemoveAds: (RemoveAdsPlan) -> Unit = {},
    onRestorePurchases: () -> Unit = {},
    onDismissBillingMessage: () -> Unit = {}
) {
    val context = LocalContext.current
    val pickerPreferences = remember(context) { PickerPreferences(context) }

    var pickerState by remember {
        mutableStateOf(
            engine.initialState(
                rankAllPlayers = pickerPreferences.isRankAllPlayersEnabled()
            )
        )
    }
    var nowMillis by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var cooldownReady by remember { mutableStateOf(false) }
    var showRemoveAdsDialog by remember { mutableStateOf(false) }

    val haptic = LocalHapticFeedback.current
    val uriHandler = LocalUriHandler.current
    val textMeasurer = rememberTextMeasurer()
    val winnerBadgeText = stringResource(R.string.winner_badge)
    val rankBadgeFormat = stringResource(R.string.rank_badge)
    val privacyPolicyUrl = stringResource(R.string.privacy_policy_url)
    val purchaseSuccessText = stringResource(R.string.billing_purchase_success)
    val restoreSuccessText = stringResource(R.string.billing_restore_success)

    val infiniteTransition = rememberInfiniteTransition(label = "fingerPulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseValue"
    )
    val idleOrbit by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "idleOrbit"
    )

    // Frame-accurate loop during countdown, staggered ranking reveals, and reveal animations.
    LaunchedEffect(
        pickerState.phase,
        pickerState.countdownStartedAtMillis,
        pickerState.selectionStartedAtMillis
    ) {
        when (pickerState.phase) {
            PickerPhase.COUNTDOWN -> {
                while (pickerState.phase == PickerPhase.COUNTDOWN) {
                    withFrameMillis {
                        val current = SystemClock.elapsedRealtime()
                        nowMillis = current
                        pickerState = engine.onTick(pickerState, current)
                    }
                }
            }

            PickerPhase.SELECTED -> {
                while (pickerState.phase == PickerPhase.SELECTED) {
                    val currentCheck = SystemClock.elapsedRealtime()
                    val lastRevealAt = pickerState.lastRevealAtMillis ?: 0L
                    val animationActive = (currentCheck - lastRevealAt) < WINNER_REVEAL_ANIMATION_MS
                    if (!pickerState.isRevealingRankings && !animationActive) {
                        nowMillis = currentCheck
                        break
                    }
                    withFrameMillis {
                        val current = SystemClock.elapsedRealtime()
                        nowMillis = current
                        pickerState = engine.onTick(pickerState, current)
                    }
                }
            }

            else -> Unit
        }
    }

    // Haptic feedback: strong vibration for 1st place, lighter tactile tick for 2nd, 3rd, 4th…
    LaunchedEffect(pickerState.selectionStartedAtMillis, pickerState.revealedCount) {
        if (pickerState.phase == PickerPhase.SELECTED && pickerState.revealedCount > 0) {
            val feedbackType = if (pickerState.revealedCount == 1) {
                HapticFeedbackType.LongPress
            } else {
                HapticFeedbackType.TextHandleMove
            }
            haptic.performHapticFeedback(feedbackType)
        }
    }

    // Track cooldown only after the full ranking reveal has finished.
    LaunchedEffect(pickerState.isRevealComplete, pickerState.lastRevealAtMillis) {
        val lastRevealAt = pickerState.lastRevealAtMillis
        if (pickerState.isRevealComplete && lastRevealAt != null) {
            cooldownReady = false
            val remaining = FingerPickerState.DEFAULT_POST_SELECTION_COOLDOWN_MS -
                (SystemClock.elapsedRealtime() - lastRevealAt)
            if (remaining > 0L) {
                delay(remaining)
            }
            cooldownReady = true
        } else {
            cooldownReady = false
        }
    }

    // Auto-close the Remove Ads dialog once the subscription becomes active,
    // returning the user cleanly to the initial screen with confirmation feedback.
    LaunchedEffect(billingState.adsRemoved, showRemoveAdsDialog) {
        if (showRemoveAdsDialog && billingState.adsRemoved) {
            val confirmationText = when (billingState.statusMessage) {
                com.cetap.app.billing.BillingMessage.RESTORE_SUCCESS -> restoreSuccessText
                else -> purchaseSuccessText
            }
            showRemoveAdsDialog = false
            pickerState = engine.reset(rankAllPlayers = pickerState.rankAllPlayers)
            onDismissBillingMessage()
            Toast.makeText(context, confirmationText, Toast.LENGTH_SHORT).show()
        }
    }

    val countdownProgress = pickerState.countdownProgress(nowMillis)
    val canTapToRestart = pickerState.isRevealComplete &&
        pickerState.allFingersLiftedAfterSelection &&
        cooldownReady

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AppBackground)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
        // Multi-touch visual canvas (pointerInput sits on Canvas so overlay buttons receive clicks cleanly)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(engine) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Main)
                            val eventTime = SystemClock.elapsedRealtime()
                            nowMillis = eventTime

                            for (change in event.changes) {
                                val pointerId = change.id.value
                                val point = TouchPoint(change.position.x, change.position.y)

                                when {
                                    change.pressed && !change.previousPressed -> {
                                        if (!change.isConsumed) {
                                            val beforeCount = pickerState.fingers.size
                                            pickerState = engine.onFingerDown(
                                                state = pickerState,
                                                pointerId = pointerId,
                                                position = point,
                                                nowMillis = eventTime
                                            )
                                            if (pickerState.fingers.size > beforeCount) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            change.consume()
                                        }
                                    }

                                    change.pressed && change.previousPressed -> {
                                        pickerState = engine.onFingerMove(
                                            state = pickerState,
                                            pointerId = pointerId,
                                            position = point
                                        )
                                        change.consume()
                                    }

                                    !change.pressed && change.previousPressed -> {
                                        pickerState = engine.onFingerUp(
                                            state = pickerState,
                                            pointerId = pointerId,
                                            nowMillis = eventTime
                                        )
                                        change.consume()
                                    }
                                }
                            }
                        }
                    }
                }
        ) {
            if (pickerState.phase == PickerPhase.IDLE) {
                drawIdleBackdrop(idleOrbit)
            }

            val winner = pickerState.winner
            val winnerRevealProgress = if (pickerState.phase == PickerPhase.SELECTED && winner != null) {
                revealProgress(
                    revealedAtMillis = winner.revealedAtMillis,
                    nowMillis = nowMillis,
                    durationMillis = WINNER_REVEAL_ANIMATION_MS
                )
            } else {
                0f
            }

            if (pickerState.phase == PickerPhase.SELECTED && winner != null) {
                drawWinnerSpotlight(
                    winner = winner,
                    reveal = winnerRevealProgress
                )
            }

            if (pickerState.phase == PickerPhase.SELECTED && pickerState.rankAllPlayers) {
                // Draw waiting (not yet revealed) fingers dimmed at their last known positions
                pickerState.unrevealedRankings.forEach { waiting ->
                    drawFingerTouch(
                        finger = FingerTouch(
                            id = waiting.fingerId,
                            position = waiting.position,
                            colorHex = waiting.colorHex
                        ),
                        pulse = pulse,
                        countdownProgress = 0f,
                        isDimmed = true
                    )
                }

                // Draw revealed 2nd, 3rd, 4th… places beneath 1st place
                pickerState.revealedRankings.forEach { ranked ->
                    if (ranked.rank > 1) {
                        val itemReveal = revealProgress(
                            revealedAtMillis = ranked.revealedAtMillis,
                            nowMillis = nowMillis,
                            durationMillis = RUNNER_UP_REVEAL_ANIMATION_MS
                        )
                        drawRankedRunnerUp(
                            ranked = ranked,
                            reveal = itemReveal,
                            textMeasurer = textMeasurer,
                            badgeText = String.format(rankBadgeFormat, ranked.rank)
                        )
                    }
                }
            } else {
                // Draw all fingers currently touching the screen (or non-winner dimmed in 1st-only mode)
                pickerState.fingers.values.forEach { finger ->
                    val isWinner = pickerState.phase == PickerPhase.SELECTED &&
                        winner?.fingerId == finger.id

                    if (!isWinner) {
                        val isDimmed = pickerState.phase == PickerPhase.SELECTED
                        drawFingerTouch(
                            finger = finger,
                            pulse = pulse,
                            countdownProgress = if (pickerState.phase == PickerPhase.COUNTDOWN) {
                                countdownProgress
                            } else {
                                0f
                            },
                            isDimmed = isDimmed
                        )
                    }
                }
            }

            // Draw the selected 1st place winner on top so it always stands out unmistakably
            if (pickerState.phase == PickerPhase.SELECTED && winner != null) {
                drawSelectedWinner(
                    winner = winner,
                    reveal = winnerRevealProgress,
                    pulse = pulse,
                    textMeasurer = textMeasurer,
                    badgeText = winnerBadgeText
                )
            }
        }

        // Idle instructions centered on screen
        androidx.compose.animation.AnimatedVisibility(
            visible = pickerState.phase == PickerPhase.IDLE,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 32.dp)
            ) {
                Text(
                    text = stringResource(R.string.idle_title),
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp
                    ),
                    color = AppOnBackground,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.idle_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = AppMutedText,
                    textAlign = TextAlign.Center,
                    lineHeight = 24.sp
                )
            }
        }

        // Subtle "Full Order" on/off pill in the top-left while idle
        androidx.compose.animation.AnimatedVisibility(
            visible = pickerState.phase == PickerPhase.IDLE,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(top = 14.dp, start = 16.dp)
        ) {
            FullOrderTogglePill(
                checked = pickerState.rankAllPlayers,
                onCheckedChange = { enabled ->
                    pickerPreferences.setRankAllPlayersEnabled(enabled)
                    pickerState = engine.setRankAllPlayers(pickerState, enabled)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            )
        }

        // Subtle "Remove Ads" chip in the top-right while idle
        androidx.compose.animation.AnimatedVisibility(
            visible = pickerState.phase == PickerPhase.IDLE && !billingState.adsRemoved,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 14.dp, end = 16.dp)
        ) {
            OutlinedButton(
                onClick = { showRemoveAdsDialog = true },
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = AppSurface.copy(alpha = 0.85f),
                    contentColor = AppAccent
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = AppAccent.copy(alpha = 0.55f)
                )
            ) {
                Text(
                    text = stringResource(R.string.remove_ads_chip),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold
                    )
                )
            }
        }

        // Discreet Privacy Policy link at the bottom while idle (required by Google Play)
        androidx.compose.animation.AnimatedVisibility(
            visible = pickerState.phase == PickerPhase.IDLE,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .then(
                    if (billingState.adsRemoved) {
                        Modifier.navigationBarsPadding()
                    } else {
                        Modifier
                    }
                )
                .padding(bottom = 12.dp)
        ) {
            TextButton(
                onClick = { runCatching { uriHandler.openUri(privacyPolicyUrl) } }
            ) {
                Text(
                    text = stringResource(R.string.privacy_policy_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = AppMutedText
                )
            }
        }

        // Top status pill during active touches or selection
        androidx.compose.animation.AnimatedVisibility(
            visible = pickerState.phase != PickerPhase.IDLE,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 20.dp, start = 20.dp, end = 20.dp)
        ) {
            StatusBanner(
                state = pickerState,
                canTapToRestart = canTapToRestart
            )
        }
        }

        if (!billingState.adsRemoved) {
            AdBanner()
        }
    }

    if (showRemoveAdsDialog) {
        RemoveAdsDialog(
            billingState = billingState,
            onPurchaseMonthlyClick = { onPurchaseRemoveAds(RemoveAdsPlan.MONTHLY) },
            onPurchaseLifetimeClick = { onPurchaseRemoveAds(RemoveAdsPlan.LIFETIME) },
            onRestoreClick = onRestorePurchases,
            onDismiss = {
                showRemoveAdsDialog = false
                onDismissBillingMessage()
            }
        )
    }
}

@Composable
private fun FullOrderTogglePill(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val contentDesc = stringResource(R.string.mode_full_order_cd)
    val borderColor by animateColorAsState(
        targetValue = if (checked) AppAccent.copy(alpha = 0.70f) else AppMutedText.copy(alpha = 0.35f),
        animationSpec = tween(durationMillis = 180),
        label = "orderToggleBorder"
    )
    val labelColor by animateColorAsState(
        targetValue = if (checked) AppOnBackground else AppMutedText,
        animationSpec = tween(durationMillis = 180),
        label = "orderToggleLabel"
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) AppAccent else AppMutedText.copy(alpha = 0.35f),
        animationSpec = tween(durationMillis = 180),
        label = "orderToggleTrack"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) AppBackground else AppOnBackground.copy(alpha = 0.85f),
        animationSpec = tween(durationMillis = 180),
        label = "orderToggleThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 17.dp else 3.dp,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "orderToggleThumbOffset"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(AppSurface.copy(alpha = 0.85f))
            .border(
                width = 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(999.dp)
            )
            .semantics(mergeDescendants = true) {
                contentDescription = contentDesc
            }
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)
    ) {
        Text(
            text = stringResource(R.string.mode_full_order_label),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold
            ),
            color = labelColor
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(width = 34.dp, height = 20.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(trackColor),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(thumbColor)
            )
        }
    }
}

@Composable
private fun StatusBanner(
    state: FingerPickerState,
    canTapToRestart: Boolean
) {
    val winnerColor = state.winner?.let { Color(it.colorHex) } ?: AppAccent
    val latestRevealedColor = state.revealedRankings.lastOrNull()?.let { Color(it.colorHex) } ?: winnerColor

    val (title, subtitle, borderColor) = when (state.phase) {
        PickerPhase.WAITING_FOR_PLAYERS -> Triple(
            stringResource(R.string.waiting_one_finger),
            null,
            AppMutedText.copy(alpha = 0.35f)
        )

        PickerPhase.COUNTDOWN -> Triple(
            stringResource(R.string.countdown_status, state.fingers.size),
            null,
            AppAccent.copy(alpha = 0.6f)
        )

        PickerPhase.SELECTED -> when {
            state.rankAllPlayers && state.isRevealingRankings -> Triple(
                stringResource(
                    R.string.ranking_revealing_title,
                    state.revealedCount.coerceAtLeast(1),
                    state.rankings.size
                ),
                stringResource(R.string.ranking_revealing_subtitle),
                latestRevealedColor.copy(alpha = 0.85f)
            )

            state.rankAllPlayers -> Triple(
                stringResource(R.string.ranking_complete_title),
                if (canTapToRestart) {
                    stringResource(R.string.winner_subtitle_ready)
                } else {
                    stringResource(R.string.winner_subtitle_holding)
                },
                winnerColor.copy(alpha = 0.85f)
            )

            else -> Triple(
                stringResource(R.string.winner_title),
                if (canTapToRestart) {
                    stringResource(R.string.winner_subtitle_ready)
                } else {
                    stringResource(R.string.winner_subtitle_holding)
                },
                winnerColor.copy(alpha = 0.85f)
            )
        }

        PickerPhase.IDLE -> Triple("", null, Color.Transparent)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .background(
                color = AppSurface.copy(alpha = 0.88f),
                shape = RoundedCornerShape(24.dp)
            )
            .border(
                width = 1.25.dp,
                color = borderColor,
                shape = RoundedCornerShape(24.dp)
            )
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = AppOnBackground,
            textAlign = TextAlign.Center
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AppMutedText,
                textAlign = TextAlign.Center
            )
        }
    }
}

private fun revealProgress(
    revealedAtMillis: Long?,
    nowMillis: Long,
    durationMillis: Long
): Float {
    if (revealedAtMillis == null) return 0f
    if (durationMillis <= 0L) return 1f
    val fraction = ((nowMillis - revealedAtMillis).coerceAtLeast(0L).toFloat() /
        durationMillis.toFloat()).coerceIn(0f, 1f)
    return FastOutSlowInEasing.transform(fraction)
}

private fun DrawScope.drawIdleBackdrop(orbit: Float) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val baseRadius = size.minDimension * 0.28f

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                AppAccent.copy(alpha = 0.10f),
                Color.Transparent
            ),
            center = center,
            radius = baseRadius * 1.9f
        ),
        radius = baseRadius * 1.9f,
        center = center
    )

    val expandingRadius = baseRadius * (0.75f + orbit * 0.55f)
    val expandingAlpha = (1f - orbit) * 0.16f
    drawCircle(
        color = AppAccent.copy(alpha = expandingAlpha),
        radius = expandingRadius,
        center = center,
        style = Stroke(width = 2.dp.toPx())
    )
}

private fun DrawScope.drawFingerTouch(
    finger: FingerTouch,
    pulse: Float,
    countdownProgress: Float,
    isDimmed: Boolean
) {
    val center = Offset(finger.position.x, finger.position.y)
    val baseColor = Color(finger.colorHex)

    if (isDimmed) {
        val dimmedRadius = 32.dp.toPx()
        drawCircle(
            color = baseColor.copy(alpha = 0.18f),
            radius = dimmedRadius,
            center = center
        )
        drawCircle(
            color = baseColor.copy(alpha = 0.35f),
            radius = dimmedRadius,
            center = center,
            style = Stroke(width = 2.dp.toPx())
        )
        return
    }

    val coreRadius = 42.dp.toPx()
    val outerRingRadius = 54.dp.toPx() + pulse * 6.dp.toPx()
    val glowRadius = 82.dp.toPx()

    // Soft radial aura
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                baseColor.copy(alpha = 0.35f),
                baseColor.copy(alpha = 0.0f)
            ),
            center = center,
            radius = glowRadius
        ),
        radius = glowRadius,
        center = center
    )

    // Pulsing outer ring
    drawCircle(
        color = baseColor.copy(alpha = 0.65f),
        radius = outerRingRadius,
        center = center,
        style = Stroke(width = 3.dp.toPx())
    )

    // Solid main circle under fingertip
    drawCircle(
        color = baseColor,
        radius = coreRadius,
        center = center
    )

    // Inner bright highlight
    drawCircle(
        color = Color.White.copy(alpha = 0.28f),
        radius = coreRadius * 0.48f,
        center = center
    )

    // Radial countdown progress arc around every touching finger
    if (countdownProgress > 0f) {
        val progressRadius = outerRingRadius + 7.dp.toPx()
        val arcTopLeft = Offset(center.x - progressRadius, center.y - progressRadius)
        val arcSize = Size(progressRadius * 2f, progressRadius * 2f)

        drawArc(
            color = Color.White.copy(alpha = 0.92f),
            startAngle = -90f,
            sweepAngle = 360f * countdownProgress,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

private fun DrawScope.drawWinnerSpotlight(
    winner: RankedFinger,
    reveal: Float
) {
    val center = Offset(winner.position.x, winner.position.y)
    val winnerColor = Color(winner.colorHex)
    val maxRadius = size.maxDimension * (0.45f + 0.55f * reveal)

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                winnerColor.copy(alpha = 0.32f * reveal),
                winnerColor.copy(alpha = 0.10f * reveal),
                Color.Transparent
            ),
            center = center,
            radius = maxRadius.coerceAtLeast(1f)
        ),
        radius = maxRadius.coerceAtLeast(1f),
        center = center
    )
}

private fun DrawScope.drawRankedRunnerUp(
    ranked: RankedFinger,
    reveal: Float,
    textMeasurer: TextMeasurer,
    badgeText: String
) {
    val center = Offset(ranked.position.x, ranked.position.y)
    val rankColor = Color(ranked.colorHex)

    // Mini expanding shockwave ring when this rank is revealed
    if (reveal < 1f) {
        val shockwaveRadius = 42.dp.toPx() + reveal * 95.dp.toPx()
        drawCircle(
            color = Color.White.copy(alpha = (1f - reveal) * 0.55f),
            radius = shockwaveRadius,
            center = center,
            style = Stroke(width = 3.5.dp.toPx() * (1f - reveal * 0.5f))
        )
    }

    val coreRadius = 36.dp.toPx() + reveal * 8.dp.toPx()
    val outerHaloRadius = coreRadius + 9.dp.toPx()

    // Subtle colored halo
    drawCircle(
        color = rankColor.copy(alpha = 0.32f * reveal),
        radius = outerHaloRadius,
        center = center,
        style = Stroke(width = 2.5.dp.toPx())
    )

    // Main disc in the player's own color
    drawCircle(
        color = rankColor.copy(alpha = 0.88f),
        radius = coreRadius,
        center = center
    )

    // Crisp subtle white border
    drawCircle(
        color = Color.White.copy(alpha = 0.80f),
        radius = coreRadius + 2.5.dp.toPx(),
        center = center,
        style = Stroke(width = 2.5.dp.toPx())
    )

    // Centered rank badge ("2º", "3º", "4º"…) with luminance-aware contrast
    val badgeColor = if (rankColor.luminance() > 0.55f) AppBackground else Color.White
    val textLayout = textMeasurer.measure(
        text = badgeText,
        style = TextStyle(
            color = badgeColor.copy(alpha = reveal.coerceIn(0.2f, 1f)),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
    )
    drawText(
        textLayoutResult = textLayout,
        topLeft = Offset(
            x = center.x - textLayout.size.width / 2f,
            y = center.y - textLayout.size.height / 2f
        )
    )
}

private fun DrawScope.drawSelectedWinner(
    winner: RankedFinger,
    reveal: Float,
    pulse: Float,
    textMeasurer: TextMeasurer,
    badgeText: String
) {
    val center = Offset(winner.position.x, winner.position.y)
    val winnerColor = Color(winner.colorHex)

    // Expanding shockwave ring on selection reveal
    if (reveal < 1f) {
        val shockwaveRadius = 56.dp.toPx() + reveal * 170.dp.toPx()
        drawCircle(
            color = Color.White.copy(alpha = (1f - reveal) * 0.75f),
            radius = shockwaveRadius,
            center = center,
            style = Stroke(width = 5.dp.toPx() * (1f - reveal * 0.6f))
        )
    }

    val coreRadius = (48.dp.toPx() + reveal * 10.dp.toPx()) + pulse * 3.dp.toPx()
    val outerHaloRadius = coreRadius + 16.dp.toPx() + pulse * 8.dp.toPx()

    // Glowing halo ring
    drawCircle(
        color = winnerColor.copy(alpha = 0.50f),
        radius = outerHaloRadius,
        center = center,
        style = Stroke(width = 4.dp.toPx())
    )

    // Winner main disc
    drawCircle(
        color = winnerColor,
        radius = coreRadius,
        center = center
    )

    // Crisp white selection border
    drawCircle(
        color = Color.White,
        radius = coreRadius + 4.dp.toPx(),
        center = center,
        style = Stroke(width = 4.5.dp.toPx())
    )

    // Centered "1º" badge with luminance-aware contrast
    val badgeColor = if (winnerColor.luminance() > 0.55f) AppBackground else Color.White
    val textLayout = textMeasurer.measure(
        text = badgeText,
        style = TextStyle(
            color = badgeColor,
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold
        )
    )
    drawText(
        textLayoutResult = textLayout,
        topLeft = Offset(
            x = center.x - textLayout.size.width / 2f,
            y = center.y - textLayout.size.height / 2f
        )
    )
}
