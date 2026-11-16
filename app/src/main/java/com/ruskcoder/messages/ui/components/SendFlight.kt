package com.ruskcoder.messages.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.ruskcoder.messages.data.model.Message
import com.ruskcoder.messages.ui.components.bubbles.AppleTextInsetX
import com.ruskcoder.messages.ui.components.bubbles.AppleTextInsetY
import com.ruskcoder.messages.ui.components.bubbles.BubblePaint
import com.ruskcoder.messages.ui.components.bubbles.LocalBubblePaint
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Where the send bar last laid the draft's words out, kept for the moment it is sent.
 *
 * Written by the bar's text field as it is laid out and read once, by the send — plain fields, since
 * nothing has to redraw when they change. The width is the exception: your own bubbles wrap at it
 * (see `LocalDraftTextWidth`), so it is state, and the thread re-measures when it changes.
 */
class DraftGeometry {
    /**
     * Reads the first line's top-left corner in root coordinates, the field's own scroll taken
     * out. A reading rather than a value: the draft scrolls inside a field that does not move, and
     * nothing reports that, so it is asked at the moment of sending.
     */
    var locate: () -> Offset = { Offset.Unspecified }
    /** How many lines the draft was laid out on. */
    var lineCount: Int = 0
    /**
     * Whether the draft is taller than the field and scrolls inside it. Such a draft has lines the
     * bar was not showing, so there is no picture of it in the bar to lift out — it sends with the
     * ordinary entrance instead. Asked at the moment of sending, like [locate].
     */
    var overflows: () -> Boolean = { false }
    /** The width the draft wraps at, in pixels; 0 until the field has been laid out. */
    var textWidth by mutableIntStateOf(0)
}

/**
 * How long the words take to rise out of the bar and into the conversation — and so how long the
 * bar takes to settle back to one line underneath them. See [SendFlight.barResize].
 */
private const val RiseMs = 620

/**
 * The sideways leg: far shorter than the rise, so the bubble has slid across to its side while it
 * is still low and then carries on climbing — the sideways exponential the path is meant to trace.
 */
private const val DriftMs = 300

/** How long a long message takes to push the conversation up out of its way — see [SendFlight.pushSpec]. */
private const val PushMs = 380

/** Both legs ease out; the rise more gently, so its climb is still visibly slowing at the top. */
private val RiseEasing = CubicBezierEasing(0.25f, 0.8f, 0.25f, 1f)
private val DriftEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)


/**
 * A message on its way from the send bar into the conversation.
 *
 * Used for a draft that ran to more than one line, which is where the old entrance went wrong: the
 * bar shrank back to one line first, emptied, and then a bubble the size of the whole draft grew out
 * of the corner of the send button — the words disappeared and came back somewhere else. Here they
 * do not move at the instant of sending at all. A bubble of exactly their shape appears behind
 * them, and the two rise into the conversation together while the bar settles back to one line
 * underneath.
 *
 * The row it is headed for is in the thread the whole time, growing in and pushing the conversation
 * up as any sent message does — only with its bubble hidden, since this is drawing it. The flight
 * aims at wherever that row is on each frame, and hands the bubble back to it on the frame it lands.
 */
class SendFlight(
    val message: Message,
    /** Where the words were in the bar, in root coordinates — where they leave from. */
    val from: Offset,
    /** Its place in its run, as the row it lands on will draw it. */
    val isFirstInRun: Boolean,
) {
    val rise = Animatable(0f)
    val drift = Animatable(0f)

    /**
     * Raised the moment the bubble sets off. Until then the send bar holds its height, so the bar
     * comes down and the bubble goes up on the same frame — see `ChatComposer`'s `holdPill`. Let go
     * of early, the bar had a frame or two of shrinking done before the bubble moved, and the bubble
     * stood out above it, taller than the box it had just come out of.
     */
    var started by mutableStateOf(false)
        private set

    /**
     * Where the bubble sits when nothing is carrying it, in root coordinates: the wrapper's resting
     * corner plus the bubble's place inside it. Both halves are laid out identically, so either may
     * write it.
     */
    internal var restTop by mutableFloatStateOf(Float.NaN)
    internal var restLeft by mutableFloatStateOf(Float.NaN)

    /** Where the row is now, held so a frame on which it cannot be read does not lose the flight. */
    internal var lastLanding = Float.NaN

    /**
     * Runs the whole trip. Returns once the bubble is where its row is — the scope waits for every
     * leg, and the drift is the longest.
     */
    suspend fun fly() {
        started = true
        coroutineScope {
            launch { drift.animateTo(1f, tween(DriftMs, easing = DriftEasing)) }
            rise.animateTo(1f, tween(RiseMs, easing = RiseEasing))
        }
    }

    companion object {
        /**
         * How the send bar's pill settles back to one line while a flight is under way: on the
         * rise's clock and curve, so the bar comes down as the bubble goes up. On its own quick
         * resize it dropped in a few frames and read as a snap.
         */
        val barResize = tween<IntSize>(RiseMs, easing = RiseEasing)

        /** How long [barResize] takes. */
        const val BAR_RESIZE_MS = RiseMs.toLong()

        /**
         * A row growing in under the bar as it settles — a multi-line send. The bar's own
         * clock and curve, so the bubble's height comes in at exactly the rate the bar's goes out.
         */
        val growSpec = tween<Float>(RiseMs, easing = RiseEasing)

        /**
         * The room a message too long to fit in the bar makes for itself in the conversation:
         * opened on a shorter clock than the bubble grows on, so the messages above are pushed
         * clear ahead of it. Such a message is far taller than the height the bar gives back, and
         * opened at the bubble's own rate the conversation crept up for the whole of the growth.
         */
        val pushSpec = tween<Float>(PushMs, easing = RiseEasing)
    }
}

/**
 * One half of a [SendFlight] — the fill, which belongs under the bar's glass, or the words, which
 * belong over it. Drawn twice from the same state so the halves can never part.
 *
 * [landingNow] is the top of the row's bubble on this frame, in root coordinates, or `null` while
 * the row is not laid out.
 */
@Composable
fun SendFlightLayer(
    flight: SendFlight,
    words: Boolean,
    landingNow: () -> Float?,
    myHandles: Set<String> = emptySet(),
) {
    val density = LocalDensity.current
    val insetX = with(density) { AppleTextInsetX.toPx() }
    val insetY = with(density) { AppleTextInsetY.toPx() }
    val paint = remember(flight, words) {
        if (words) {
            BubblePaint(fill = null, words = true)
        } else {
            // Its own width and its own blue, from the frame the send is pressed: the message was
            // always going to be this, so it is there under the words at once.
            BubblePaint(fill = { own -> own }, words = false)
        }
    }
    val placed = remember { Placement() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // Before the layer: where the wrapper is with no flight applied to it.
            .onGloballyPositioned { placed.wrapperRoot = it.positionInRoot(); placed.update(flight) }
            .graphicsLayer {
                val top = flight.restTop
                val left = flight.restLeft
                // Nothing to place until the bubble inside has been measured.
                if (top.isNaN() || left.isNaN()) {
                    alpha = 0f
                    return@graphicsLayer
                }
                alpha = 1f
                // The bubble's corner as it sat in the bar: the words' corner, less the room the
                // bubble keeps around them.
                val startTop = flight.from.y - insetY
                val startLeft = flight.from.x - insetX
                val landing = landingNow()?.also { flight.lastLanding = it } ?: flight.lastLanding
                val endTop = if (landing.isNaN()) startTop else landing
                translationY = startTop + (endTop - startTop) * flight.rise.value - top
                // At rest the wrapper puts the bubble exactly where the row does, so the drift runs
                // from the bar's offset down to none at all.
                translationX = (startLeft - left) * (1f - flight.drift.value)
            }
            // After it: the frame the bubble is measured against, which moves with the flight and so
            // gives the bubble's place inside the wrapper whatever the flight is doing.
            .onGloballyPositioned { placed.inner = it; placed.update(flight) },
    ) {
        CompositionLocalProvider(LocalBubblePaint provides paint) {
            MessageBubble(
                message = flight.message,
                isFirstInRun = flight.isFirstInRun,
                isLastInRun = true,
                myHandles = myHandles,
                onBubbleLayout = { bubble -> placed.bubble = bubble; placed.update(flight) },
            )
        }
    }
}

/** The three readings a layer needs to say where its bubble rests; see [SendFlight.restTop]. */
private class Placement {
    var wrapperRoot: Offset = Offset.Unspecified
    var inner: LayoutCoordinates? = null
    var bubble: LayoutCoordinates? = null

    fun update(flight: SendFlight) {
        val inner = inner?.takeIf { it.isAttached } ?: return
        val bubble = bubble?.takeIf { it.isAttached } ?: return
        if (!wrapperRoot.isSpecified) return
        val at = inner.localPositionOf(bubble, Offset.Zero)
        flight.restTop = wrapperRoot.y + at.y
        flight.restLeft = wrapperRoot.x + at.x
    }
}
