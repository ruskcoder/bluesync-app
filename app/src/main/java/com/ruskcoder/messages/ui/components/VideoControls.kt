package com.ruskcoder.messages.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ruskcoder.messages.util.formatDuration
import kotlin.math.PI
import kotlin.math.sin

/**
 * A seek bar whose played part is a travelling wave while the clip plays, the way Android's own
 * media controls draw one. The wave flattens out when playback stops or the bar is being dragged, so
 * a still line means "paused" at a glance without reading the button.
 *
 * Tapping anywhere on it jumps there; dragging scrubs. [onSeek] is called throughout the drag with
 * the fraction under the finger, and [onSeekEnd] once with where it let go.
 */
@Composable
fun SquigglySeekBar(
    progress: Float,
    playing: Boolean,
    onSeek: (Float) -> Unit,
    onSeekEnd: (Float) -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragAt by remember { mutableStateOf(0f) }
    val amplitude by animateFloatAsState(
        targetValue = if (playing && !dragging) 1f else 0f,
        animationSpec = tween(420),
        label = "squiggle",
    )
    val phase = rememberInfiniteTransition(label = "squigglePhase").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "squigglePhaseValue",
    )
    val shown = if (dragging) dragAt else progress.coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(Unit) {
                fun fractionAt(x: Float): Float = (x / size.width).coerceIn(0f, 1f)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    dragging = true
                    dragAt = fractionAt(down.position.x)
                    onSeek(dragAt)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        dragAt = fractionAt(change.position.x)
                        onSeek(dragAt)
                        change.consume()
                    }
                    dragging = false
                    onSeekEnd(dragAt)
                }
            },
    ) {
        val stroke = 4.dp.toPx()
        val mid = size.height / 2f
        val start = stroke / 2f
        val end = size.width - stroke / 2f
        val at = start + (end - start) * shown
        val wavelength = 22.dp.toPx()
        val height = 3.5.dp.toPx() * amplitude
        val gap = 6.dp.toPx()

        // The part still to play: a flat, dimmer line from just past the thumb to the end.
        if (at + gap < end) {
            drawLine(
                color = color.copy(alpha = 0.32f),
                start = Offset(at + gap, mid),
                end = Offset(end, mid),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }

        // The part already played: the wave, fading into a straight line at the thumb so it meets
        // the thumb at its middle rather than wherever the wave happened to be.
        val playedEnd = (at - gap).coerceAtLeast(start)
        if (playedEnd > start) {
            val path = Path()
            val turn = phase.value
            var x = start
            val step = 2f
            val taper = 10.dp.toPx()
            fun y(px: Float): Float {
                val fade = ((playedEnd - px) / taper).coerceIn(0f, 1f)
                return mid + height * fade * sin(2f * PI.toFloat() * (px / wavelength - turn))
            }
            path.moveTo(x, y(x))
            while (x < playedEnd) {
                x = (x + step).coerceAtMost(playedEnd)
                path.lineTo(x, y(x))
            }
            drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        }

        // The thumb: an upright pill, taller while it is held.
        val thumbW = 6.dp.toPx()
        val thumbH = (if (dragging) 24.dp else 18.dp).toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(at - thumbW / 2f, mid - thumbH / 2f),
            size = Size(thumbW, thumbH),
            cornerRadius = CornerRadius(thumbW / 2f),
        )
    }
}

/**
 * The player's controls over the clip: a play button in the middle, and the seek bar with its two
 * clocks along the bottom on a gradient that fades up out of the picture.
 */
@Composable
fun VideoControlsOverlay(
    visible: Boolean,
    playing: Boolean,
    ended: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onScrub: (Long) -> Unit,
    onScrubEnd: (Long) -> Unit,
    /** Where the bottom bar is, so a swipe between pictures is not started from on top of it. */
    barModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            FilledIconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(76.dp),
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.45f),
                    contentColor = Color.White,
                ),
            ) {
                Icon(
                    imageVector = when {
                        ended -> Icons.Filled.Replay
                        playing -> Icons.Filled.Pause
                        else -> Icons.Filled.PlayArrow
                    },
                    contentDescription = if (playing) "Pause" else "Play",
                    modifier = Modifier.size(42.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = barModifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))))
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 12.dp),
            ) {
                var scrubbing by remember { mutableStateOf<Float?>(null) }
                val fraction = scrubbing ?: if (durationMs > 0) positionMs.toFloat() / durationMs else 0f
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val shownMs = scrubbing?.let { (it * durationMs).toLong() } ?: positionMs
                    Text(
                        formatDuration(shownMs / 1000f),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        formatDuration(durationMs.coerceAtLeast(0) / 1000f),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                SquigglySeekBar(
                    progress = fraction,
                    playing = playing,
                    onSeek = {
                        scrubbing = it
                        onScrub((it * durationMs).toLong())
                    },
                    onSeekEnd = {
                        scrubbing = null
                        onScrubEnd((it * durationMs).toLong())
                    },
                )
            }
        }
    }
}

/** The "2×" pill shown while an edge of the clip is held. */
@Composable
fun SpeedBadge(visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = visible, enter = fadeIn(tween(150)), exit = fadeOut(tween(150)), modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text("2×", color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Filled.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.padding(start = 4.dp).size(18.dp))
        }
    }
}

/** "−10s" or "+10s", flashed on the side that was double-tapped. */
@Composable
fun SeekFlash(text: String?, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible = text != null, enter = fadeIn(tween(120)), exit = fadeOut(tween(300)), modifier = modifier) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Text(text.orEmpty(), color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}
