package com.nanahoshi.audioplayer.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.playback.PlayerUiState
import com.nanahoshi.audioplayer.playback.playbackProgress
import com.nanahoshi.audioplayer.ui.components.AppTonalIconButton
import com.nanahoshi.audioplayer.ui.components.CoverImage
import com.nanahoshi.audioplayer.ui.components.pressScale
import com.nanahoshi.audioplayer.ui.theme.LocalDarkTheme
import com.nanahoshi.audioplayer.ui.theme.LocalReduceMotion
import com.nanahoshi.audioplayer.ui.theme.Motion
import kotlin.math.abs
import kotlinx.coroutines.launch

@Composable
fun MiniPlayer(
    onOpen: () -> Unit,
    viewModel: PlayerViewModel = viewModel(),
    coverModifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val reduce = LocalReduceMotion.current
    val enter = if (reduce) {
        EnterTransition.None
    } else {
        slideInVertically(tween(Motion.medium, easing = Motion.enter)) { it / 2 } + fadeIn(tween(Motion.medium, easing = Motion.enter))
    }
    val exit = if (reduce) {
        ExitTransition.None
    } else {
        slideOutVertically(tween(Motion.short, easing = Motion.exit)) { it / 2 } + fadeOut(tween(Motion.short, easing = Motion.exit))
    }
    AnimatedVisibility(visible = state.hasMedia, enter = enter, exit = exit) {
        MiniPlayerCard(state, onOpen, viewModel, coverModifier)
    }
}

@Composable
private fun MiniPlayerCard(
    state: PlayerUiState,
    onOpen: () -> Unit,
    viewModel: PlayerViewModel,
    coverModifier: Modifier,
) {
    val openInteraction = remember { MutableInteractionSource() }
    val reduce = LocalReduceMotion.current
    val dark = LocalDarkTheme.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentOnOpen by rememberUpdatedState(onOpen)
    val dragOffsetX = remember { Animatable(0f) }
    LaunchedEffect(reduce) {
        if (reduce) dragOffsetX.snapTo(0f)
    }
    val nowPlaying = stringResource(R.string.player_now_playing)
    val openPlayerLabel = stringResource(R.string.a11y_open_player)
    val hasDuration = state.durationMs > 0L
    val progress by animateFloatAsState(
        targetValue = playbackProgress(state.positionMs, state.durationMs),
        animationSpec = if (reduce || !hasDuration) snap() else tween(400, easing = LinearEasing),
        label = "miniProgress",
    )
    val swipeXThresholdPx = with(density) { 72.dp.toPx() }
    val swipeUpThresholdPx = with(density) { 48.dp.toPx() }
    val maxDragPx = with(density) { 56.dp.toPx() }
    val tintBrush = Brush.horizontalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (dark) 0.16f else 0.22f),
            Color.Transparent,
        ),
    )
    Surface(
        onClick = onOpen,
        interactionSource = openInteraction,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        shadowElevation = 6.dp,
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .graphicsLayer { translationX = if (reduce) 0f else dragOffsetX.value }
            .pressScale(openInteraction)
            .semantics {
                onClick(label = openPlayerLabel) {
                    currentOnOpen()
                    true
                }
            }
            .pointerInput(reduce) {
                var totalX = 0f
                var totalY = 0f
                detectDragGestures(
                    onDragStart = {
                        totalX = 0f
                        totalY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        totalX += dragAmount.x
                        totalY += dragAmount.y
                        if (abs(totalX) > abs(totalY)) {
                            change.consume()
                            if (!reduce) {
                                val target = (totalX * 0.55f).coerceIn(-maxDragPx, maxDragPx)
                                scope.launch { dragOffsetX.snapTo(target) }
                            }
                        } else if (totalY < 0f) {
                            change.consume()
                        }
                    },
                    onDragEnd = {
                        if (abs(totalX) >= swipeXThresholdPx && abs(totalX) > abs(totalY)) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (totalX < 0f) {
                                viewModel.client.next()
                            } else {
                                viewModel.client.previous()
                            }
                        } else if (totalY <= -swipeUpThresholdPx && abs(totalY) > abs(totalX)) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnOpen()
                        }
                        scope.launch {
                            if (reduce) {
                                dragOffsetX.snapTo(0f)
                            } else {
                                dragOffsetX.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.72f, stiffness = 420f),
                                )
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            if (reduce) {
                                dragOffsetX.snapTo(0f)
                            } else {
                                dragOffsetX.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.72f, stiffness = 420f),
                                )
                            }
                        }
                    },
                )
            },
    ) {
        Column(Modifier.background(tintBrush)) {
            Row(
                Modifier.padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverImage(state.coverUri, modifier = coverModifier, size = 44.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(
                        state.title.ifBlank { nowPlaying },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (state.artist.isNotBlank()) {
                        Text(
                            state.artist,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                AppTonalIconButton(
                    onClick = viewModel.client::toggle,
                    icon = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = stringResource(if (state.isPlaying) R.string.a11y_pause else R.string.a11y_play),
                )
                IconButton(onClick = viewModel.client::next) {
                    Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.a11y_next))
                }
            }
            if (hasDuration) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(CircleShape)
                        .height(2.5.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    strokeCap = StrokeCap.Round,
                )
                Spacer(Modifier.height(3.dp))
            } else {
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
