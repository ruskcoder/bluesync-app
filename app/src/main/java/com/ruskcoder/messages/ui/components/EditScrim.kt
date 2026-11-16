package com.ruskcoder.messages.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** How out of focus the conversation goes while one of its messages is being rewritten. */
private val EditBlur = 18.dp

/** How dark the scrim is. Shared with the edited row, which dims itself to the same depth. */
internal const val EditScrimDim = 0.42f

/** How long the scrim takes to come and go — the edited row's own dim runs on the same clock. */
internal const val EDIT_SCRIM_MS = 260

/**
 * The conversation, out of focus and out of reach, while one of its messages is being rewritten.
 *
 * Two bands rather than one sheet with a hole in it: the row being edited lives *inside* the
 * scrolling list, so it cannot be lifted above a scrim that covers the list. Covering everything
 * above it and everything below it leaves it standing in the gap — the only thing on screen still
 * answering a touch — which is the same result reached from the other side. The gap is not left
 * bright: the row dims its own background and everything on it but the field to the same depth
 * ([editDimmed]), so the field and its two buttons are the only things standing above the dark.
 *
 * Both bands swallow taps. Rewriting a message is a modal act: the two buttons on the field are the
 * way out of it, and a stray press on a bubble you cannot see should not open a menu over it.
 *
 * With [liveHole] the bands only take the taps, and the dark is drawn by one sheet that asks where
 * the row is at the moment it draws — see [MessageThreadState.liveRowRect]. The bands are placed off
 * a reading published a frame after the layout it came from, so whenever the row moved — the
 * keyboard lifting it, the field growing a line, the edit closing — their edges trailed it, and a
 * strip along the row was dimmed twice on one side and not at all on the other.
 *
 * [rowTopInRoot] is where the edited row sits in the window, which is how the thread reports it;
 * this measures its own place in the same coordinates and works out the difference, rather than
 * assuming it starts at the top of the window. Before the row has been measured both are zero and
 * the upper band covers the screen alone — the right answer for the frame between an edit beginning
 * and its field being laid out.
 */
@Composable
fun BoxScope.EditScrim(
    editing: Boolean,
    rowTopInRoot: Float,
    rowHeight: Float,
    backdrop: ChatBackdrop?,
    /**
     * Whether the conversation goes out of focus as well as dark. Off for an edit: the field is
     * made of the send bar's glass, and frosted glass over a frosted conversation is two of the same
     * thing with nothing to tell them apart — dark is what lets the field stand out of it.
     */
    blur: Boolean = true,
    /** The row left out, in root coordinates, asked at draw time. Null draws the bands themselves. */
    liveHole: (() -> Rect?)? = null,
) {
    val opacity by animateFloatAsState(if (editing) 1f else 0f, tween(EDIT_SCRIM_MS), label = "editScrim")
    if (opacity <= 0.01f) return

    var originInRoot by remember { mutableFloatStateOf(0f) }
    val live = liveHole.takeIf { !blur }
    Box(
        modifier = Modifier
            .matchParentSize()
            .onGloballyPositioned { originInRoot = it.positionInRoot().y },
    ) {
        if (live != null) {
            LiveDim(opacity = { opacity }, hole = live)
            // The taps go by the same live reading. Placed off [rowTopInRoot] they waited on the row
            // to report itself, which it only does when its layout changes — and a field exactly the
            // size of the bubble it stands in for changes nothing. The lower band then covered the
            // whole screen, field and buttons included, and the check stopped answering.
            LiveSink(hole = live, above = true)
            LiveSink(hole = live, above = false)
            return@Box
        }
        val rowTop = rowTopInRoot - originInRoot
        val frost = backdrop.takeIf { blur }
        Band(opacity = opacity, backdrop = frost, topPx = 0f, heightPx = rowTop.coerceAtLeast(0f))
        Band(opacity = opacity, backdrop = frost, topPx = rowTop + rowHeight, heightPx = Float.MAX_VALUE)
    }
}

/**
 * A tap sink over the part of the screen above or below [hole], re-placed every frame from where
 * the row is at layout time. Invisible: [LiveDim] does the drawing.
 */
@Composable
private fun BoxScope.LiveSink(hole: () -> Rect?, above: Boolean) {
    val tick = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { tick.longValue = it } }
    val self = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(
        modifier = Modifier
            .matchParentSize()
            .onPlaced { self[0] = it }
            .layout { measurable, constraints ->
                tick.longValue
                val full = constraints.maxHeight
                val cut = hole()
                val me = self[0]?.takeIf { it.isAttached }
                // Unmeasured, the lower sink takes the screen and the upper one nothing — the same
                // answer the drawn bands give for the frame before the row is known.
                val (top, bottom) = if (cut == null || me == null) {
                    if (above) 0 to 0 else 0 to full
                } else {
                    val origin = me.positionInRoot().y
                    val rowTop = (cut.top - origin).roundToInt().coerceIn(0, full)
                    val rowBottom = (cut.bottom - origin).roundToInt().coerceIn(0, full)
                    if (above) 0 to rowTop else rowBottom to full
                }
                val height = (bottom - top).coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(constraints.maxWidth, full) { placeable.place(IntOffset(0, top)) }
            }
            .pointerInput(Unit) { detectTapGestures { } },
    )
}

/**
 * The dark itself, cut around [hole] as it stands on the frame being drawn.
 *
 * Redrawn on every frame it is up, not only when something tells it to. Nothing would: the row it
 * leaves out moves by being laid out somewhere else, which says nothing to a sheet that is not
 * itself being laid out. A frame tick read in the draw is what has it ask again — and asked at draw
 * time, the row's coordinates are already this frame's.
 */
@Composable
private fun BoxScope.LiveDim(opacity: () -> Float, hole: () -> Rect?) {
    val tick = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { tick.longValue = it } }
    val self = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Box(
        modifier = Modifier
            .matchParentSize()
            .onPlaced { self[0] = it }
            .drawBehind {
                tick.longValue
                val dark = Color.Black.copy(alpha = EditScrimDim * opacity())
                val me = self[0]?.takeIf { it.isAttached }
                val cut = hole()
                if (me == null || cut == null) {
                    drawRect(dark)
                    return@drawBehind
                }
                val originY = me.positionInRoot().y
                val top = (cut.top - originY).coerceIn(0f, size.height)
                val bottom = (cut.bottom - originY).coerceIn(0f, size.height)
                if (top > 0f) drawRect(dark, size = Size(size.width, top))
                if (bottom < size.height) {
                    drawRect(dark, topLeft = Offset(0f, bottom), size = Size(size.width, size.height - bottom))
                }
            },
    )
}

/** One horizontal slice of frosted dark, placed by hand at [topPx]. */
@Composable
private fun BoxScope.Band(opacity: Float, backdrop: ChatBackdrop?, topPx: Float, heightPx: Float) {
    if (heightPx <= 0f) return
    Box(
        modifier = Modifier
            .matchParentSize()
            // Laid out by hand: a band is a slice of the screen at a position that moves with the
            // list, which no arrangement of padding expresses. The node keeps the full box so the
            // placement offset means what it says.
            .layout { measurable, constraints ->
                val top = topPx.roundToInt().coerceIn(0, constraints.maxHeight)
                val height = heightPx
                    .coerceAtMost((constraints.maxHeight - top).toFloat())
                    .coerceAtLeast(0f)
                    .roundToInt()
                val placeable = measurable.measure(
                    constraints.copy(minHeight = height, maxHeight = height),
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(IntOffset(0, top))
                }
            }
            .graphicsLayer { alpha = opacity }
            .chatBackdropBlur(backdrop, RectangleShape, radius = EditBlur)
            .background(Color.Black.copy(alpha = EditScrimDim))
            // Consumed rather than merely ignored: the conversation underneath is still a
            // conversation, and a bubble does not need to be visible to answer a long press.
            .pointerInput(Unit) { detectTapGestures { } },
    )
}

/**
 * Darkens what this draws by [dim] — the scrim's own black at the same alpha — and nothing around it.
 *
 * `SrcAtop` on an offscreen layer lands the black only on pixels the content actually drew, so a
 * line of text over the row's already-dimmed background comes out exactly as dark as the same text
 * under a band would: the content's own coverage times the same film. Offscreen only while there is
 * a dim to apply, so a row nobody is editing pays for no layer.
 */
internal fun Modifier.editDimmed(dim: () -> Float): Modifier = this
    .graphicsLayer {
        compositingStrategy = if (dim() > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }
    .drawWithContent {
        drawContent()
        val d = dim()
        if (d > 0f) drawRect(Color.Black.copy(alpha = d), blendMode = BlendMode.SrcAtop)
    }
