package com.ruskcoder.messages.facetime

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.EaseOutQuint
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.ruskcoder.messages.ui.components.AppBottomSheet
import com.ruskcoder.messages.ui.components.Avatar
import com.ruskcoder.messages.ui.components.ControlBlur
import com.ruskcoder.messages.ui.components.ControlTint
import com.ruskcoder.messages.ui.components.FrostedBackground
import com.ruskcoder.messages.ui.components.LocalChatBackdrop
import com.ruskcoder.messages.ui.components.chatBackdropSource
import com.ruskcoder.messages.ui.components.frostedFill
import com.ruskcoder.messages.ui.components.rememberChatBackdrop
import com.ruskcoder.messages.util.toComposeColor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val CallBackground = Color(0xFF111114)
private val EndRed = Color(0xFFFF3B30)
private val AcceptGreen = Color(0xFF34C759)
private val OffRed = Color(0xFFFF453A)
/** The platform's own privacy-dot colours: orange while the mic is live, green for the camera. */
private val MicLive = Color(0xFFFF9F0A)
private val CameraLive = Color(0xFF30D158)

/** The side column of a video call: tighter discs around the same size of glyph. */
private val SideButton = 46.dp
/** How far the control column keeps from the screen's edges. */
private val ControlsEdge = 12.dp
private val SideIcon = 25.dp
private val NeutralAvatar = Color(0xFF8E8E93)

/** The floating picture: its size, how far it keeps from the edges, and how round it is. */
private val FloatWidth = 112.dp
private val FloatHeight = 168.dp
private val FloatMargin = 16.dp
private val FloatRadius = 18.dp
/** A floating shared screen's long side: bigger than a camera card, so what is shown can be read. */
private val ScreenFloatLong = 224.dp

/**
 * Every motion on the call screens leaves fast and settles slowly into place. EaseOutQuint starts at
 * five times its average speed, which [throwDuration] leans on to match a thrown picture's speed.
 */
private const val EaseOutStartSpeed = 5f
private const val MoveMillis = 380
private const val FadeMillis = 240

private fun <T> easeOut(millis: Int = MoveMillis): FiniteAnimationSpec<T> = tween(millis, easing = EaseOutQuint)
private fun <T> fadeEase(): FiniteAnimationSpec<T> = tween(FadeMillis, easing = EaseOutCubic)

/** How far ahead a throw is projected when choosing the corner it lands in. */
private const val ThrowProjectionSeconds = 0.18f

/**
 * How long a picture let go at [speed] px/s takes to cover [distance] px, so the ease-out curve
 * starts at the speed it was thrown at — a hard flick lands quickly, a gentle drop drifts in.
 */
private fun throwDuration(distance: Float, speed: Float): Int {
    if (speed < 1f) return MoveMillis
    return (EaseOutStartSpeed * distance / speed * 1000f).roundToInt().coerceIn(220, 600)
}

/** The seam between people in a group call's grid. */
private val GridGap = 2.dp

/** Room the floating picture leaves for the controls while they are showing. */
private val TopControlsRoom = 100.dp
private val BottomControlsRoom = 16.dp

/**
 * A picture of the screen the call was placed from, for an audio call to frost the way the app's
 * other pages frost what they were opened over. Null for a call that rang in with nothing open.
 */
object CallBackdrop {
    var image by mutableStateOf<ImageBitmap?>(null)
}

@Composable
fun InCallScreen(
    state: CallUiState,
    onAccept: (video: Boolean) -> Unit,
    onDecline: () -> Unit,
    onHangUp: () -> Unit,
    onMute: (Boolean) -> Unit,
    onCamera: (Boolean) -> Unit,
    onFlip: () -> Unit,
    onSpeaker: (Boolean) -> Unit,
    onScreenShare: (Boolean) -> Unit,
    onAddPeople: (List<String>) -> Unit,
    /** Opens this call's conversation in the app, the call shrinking to float over it. */
    onMessage: () -> Unit,
    /** Whether the camera may be opened; every local preview waits on it. */
    cameraAllowed: Boolean,
    /** Shrunk to the system's floating window: the picture only, no controls. */
    pip: Boolean = false,
) {
    val controls = CallControls(state, onHangUp, onMute, onCamera, onFlip, onSpeaker, onScreenShare, onAddPeople, onMessage)
    val video = state.videoCall || state.cameraOn || state.remoteVideo.isNotEmpty()
    when {
        state.phase == CallPhase.RINGING_IN -> RingingScreen(state, cameraAllowed, onAccept, onDecline, onMute, onCamera, onFlip)
        video -> VideoCallScreen(state, cameraAllowed, controls, pip)
        pip -> Box(Modifier.fillMaxSize().background(CallBackground), contentAlignment = Alignment.Center) {
            CallerAvatar(state, 56.dp)
        }
        else -> AudioCallScreen(state, controls)
    }
}

/** Everything the in-call layouts can do, bundled so both take the same thing. */
private class CallControls(
    val state: CallUiState,
    val onHangUp: () -> Unit,
    val onMute: (Boolean) -> Unit,
    val onCamera: (Boolean) -> Unit,
    val onFlip: () -> Unit,
    val onSpeaker: (Boolean) -> Unit,
    val onScreenShare: (Boolean) -> Unit,
    val onAddPeople: (List<String>) -> Unit,
    val onMessage: () -> Unit,
)

// ---------------------------------------------------------------------------
// The one button
// ---------------------------------------------------------------------------

private enum class CallButtonStyle {
    /** The resting look: frosted glass under a faint white film, white glyph. */
    Glass,
    /** Something switched on: solid white, black glyph. */
    On,
    /** The microphone, live: solid white, orange glyph. */
    MicOn,
    /** The camera, live: solid white, green glyph. */
    CameraOn,
    /** Something switched off that the far end will notice — mic, camera: glass with a red glyph. */
    Off,
    /** Hang up / decline: glass tinted red. */
    End,
    /** Answer: glass tinted green. */
    Accept,
}

/**
 * Every button on the call screens. Each is a disc of the glass behind it — the video or the frosted
 * screen — blurred under a tint, so the picture shows through rather than being covered over.
 */
@Composable
private fun CallButton(
    icon: ImageVector,
    label: String,
    style: CallButtonStyle,
    size: Dp = 56.dp,
    iconSize: Dp = size * 0.45f,
    onClick: () -> Unit,
) {
    val (tint, glyph) = when (style) {
        CallButtonStyle.Glass -> ControlTint to Color.White
        CallButtonStyle.On -> Color.White to Color.Black
        CallButtonStyle.MicOn -> Color.White to MicLive
        CallButtonStyle.CameraOn -> Color.White to CameraLive
        CallButtonStyle.Off -> ControlTint to OffRed
        CallButtonStyle.End -> EndRed.copy(alpha = 0.85f) to Color.White
        CallButtonStyle.Accept -> AcceptGreen.copy(alpha = 0.85f) to Color.White
    }
    Box(
        Modifier.size(size).frostedFill(CircleShape, blur = ControlBlur, tint = tint).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = glyph, modifier = Modifier.size(iconSize))
    }
}

/** [CallButton] with its name under it, for the layouts that spell their buttons out. */
@Composable
private fun LabeledCallButton(icon: ImageVector, label: String, style: CallButtonStyle, size: Dp = 72.dp, onClick: () -> Unit) {
    Column(Modifier.width(size + 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CallButton(icon, label, style, size, onClick = onClick)
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

private fun micStyle(muted: Boolean) = if (muted) CallButtonStyle.Off else CallButtonStyle.MicOn
private fun micIcon(muted: Boolean) = if (muted) Icons.Rounded.MicOff else Icons.Rounded.Mic
private fun cameraStyle(on: Boolean) = if (on) CallButtonStyle.CameraOn else CallButtonStyle.Off
private fun cameraIcon(on: Boolean) = if (on) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff
private fun toggleStyle(on: Boolean) = if (on) CallButtonStyle.On else CallButtonStyle.Glass

@Composable
private fun ScreenShareButton(state: CallUiState, onScreenShare: (Boolean) -> Unit, size: Dp) {
    CallButton(
        Icons.AutoMirrored.Rounded.ScreenShare,
        if (state.screenSharing) "Stop sharing screen" else "Share screen",
        toggleStyle(state.screenSharing),
        size,
    ) { onScreenShare(!state.screenSharing) }
}

/**
 * Lays [content] over [picture], with [picture] recorded so every [CallButton] on top can blur the
 * part of it that is behind that button.
 */
@Composable
private fun GlassStage(
    modifier: Modifier = Modifier,
    picture: @Composable BoxScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val glass = rememberChatBackdrop()
    Box(modifier.fillMaxSize().background(CallBackground)) {
        Box(Modifier.fillMaxSize().chatBackdropSource(glass), content = picture)
        CompositionLocalProvider(LocalChatBackdrop provides glass) {
            Box(Modifier.fillMaxSize(), content = content)
        }
    }
}

// ---------------------------------------------------------------------------
// Ringing in
// ---------------------------------------------------------------------------

/**
 * The incoming call: who is calling, over your own camera when it is a video call, so you see how
 * you look before you pick up. Mute and camera are chosen here and carried into the answered call.
 */
@Composable
private fun RingingScreen(
    state: CallUiState,
    cameraAllowed: Boolean,
    onAccept: (video: Boolean) -> Unit,
    onDecline: () -> Unit,
    onMute: (Boolean) -> Unit,
    onCamera: (Boolean) -> Unit,
    onFlip: () -> Unit,
) {
    val buttons: @Composable BoxScope.() -> Unit = {
        Column(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                CallButton(micIcon(state.muted), if (state.muted) "Unmute" else "Mute", micStyle(state.muted)) { onMute(!state.muted) }
                CallButton(cameraIcon(state.cameraOn), if (state.cameraOn) "Turn camera off" else "Turn camera on", cameraStyle(state.cameraOn)) {
                    onCamera(!state.cameraOn)
                }
                if (state.cameraOn) CallButton(Icons.Rounded.Cameraswitch, "Flip camera", CallButtonStyle.Glass, onClick = onFlip)
            }
            Spacer(Modifier.height(36.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 48.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                LabeledCallButton(Icons.Rounded.CallEnd, "Decline", CallButtonStyle.End, onClick = onDecline)
                LabeledCallButton(
                    if (state.cameraOn) Icons.Rounded.Videocam else Icons.Rounded.Call,
                    "Accept",
                    CallButtonStyle.Accept,
                ) { onAccept(state.cameraOn) }
            }
        }
    }

    if (state.cameraOn && cameraAllowed) {
        GlassStage(
            picture = { LocalPreview(front = state.frontCamera, rounded = false, modifier = Modifier.fillMaxSize()) },
        ) {
            CallTitle(state, Modifier.align(Alignment.TopCenter), avatar = true)
            buttons()
        }
    } else {
        FrostedBackground(image = CallBackdrop.image) {
            CallerHeader(state, Modifier.align(Alignment.Center))
            buttons()
        }
    }
}

// ---------------------------------------------------------------------------
// Video
// ---------------------------------------------------------------------------

private enum class Corner(val top: Boolean, val start: Boolean) {
    TopStart(true, true), TopEnd(true, false), BottomStart(false, true), BottomEnd(false, false);

    val opposite: Corner get() = entries.first { it.top != top && it.start != start }
}

/** The pictures a video call can show: the far end's cameras, a screen they are sharing, and you. */
private enum class Tile { People, Screen, Self }

/** Where one picture rests while it floats, and where it is right now. */
private class FloatSlot(initial: Corner) {
    var corner by mutableStateOf(initial)
    var dragging by mutableStateOf(false)
    val velocity = VelocityTracker()
    /** Where the finger has carried the picture this drag, for [velocity] — the picture's own coordinates move with it. */
    var dragged = Offset.Zero
    val position = Animatable(Offset.Zero, Offset.VectorConverter)
    var placed = false
}

/**
 * A video call. One picture fills the screen and the rest float in corners: drag one anywhere and it
 * settles into the nearest corner (trading places with whatever was there), tap one and it takes
 * the screen. Tapping anywhere else sends the controls off to their edges.
 *
 * What fills the screen: a shared screen, as soon as one starts — your own camera steps aside then,
 * and the people on the call float in its place. Tap them and they take the screen back, with your
 * camera floating again and the shared screen in the opposite corner. With nothing shared, it is
 * the far end (everyone in a grid, on a group call), or your own camera until they are on.
 *
 * Every picture stays in the same place in the composition for the whole call, and only its frame
 * animates between full screen, floating and hidden. A TextureView that is rebuilt hands the camera
 * a new surface, and the camera has to set up a fresh session to draw on it — a visible blank.
 */
@Composable
private fun VideoCallScreen(state: CallUiState, cameraAllowed: Boolean, controls: CallControls, pip: Boolean) {
    val connected = state.phase == CallPhase.CONNECTED
    val screen = if (!connected) null else state.remoteVideo.firstOrNull { it.key.source == VideoSource.SCREEN }
    val people = if (!connected) emptyList() else state.remoteVideo.filter { it != screen }
    val selfShown = state.cameraOn && cameraAllowed
    val present = buildList {
        if (people.isNotEmpty()) add(Tile.People)
        if (screen != null) add(Tile.Screen)
        if (selfShown) add(Tile.Self)
    }

    // What you last tapped to fill the screen. A screen share that starts takes the stage.
    var focus by remember { mutableStateOf<Tile?>(null) }
    LaunchedEffect(screen?.key) { if (screen != null) focus = Tile.Screen }
    val big = focus?.takeIf { it in present } ?: listOf(Tile.Screen, Tile.People, Tile.Self).firstOrNull { it in present }
    val floats = when {
        big == null || pip -> emptyList()
        // Your own camera steps aside while a shared screen has the stage.
        big == Tile.Screen && Tile.People in present -> listOf(Tile.People)
        else -> present - big
    }
    val pictureShown = big != null

    var controlsWanted by remember { mutableStateOf(true) }
    val controlsShown = (controlsWanted || !pictureShown) && !pip && state.phase != CallPhase.ENDED
    var optionsOpen by remember { mutableStateOf(false) }
    var addingPeople by remember { mutableStateOf(false) }

    // A shared screen gets the whole display, status bar included.
    HideStatusBar(big == Tile.Screen && !pip)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val safe = WindowInsets.safeDrawing
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val floatW: Float
        val floatH: Float
        val screenLong: Float
        val margin: Float
        val topEdge: Float
        val bottomEdge: Float
        val startEdge: Float
        val endEdge: Float
        with(density) {
            floatW = FloatWidth.toPx()
            floatH = FloatHeight.toPx()
            screenLong = ScreenFloatLong.toPx()
            margin = FloatMargin.toPx()
            topEdge = safe.getTop(this) + if (controlsShown) TopControlsRoom.toPx() else margin
            bottomEdge = safe.getBottom(this) + if (controlsShown) BottomControlsRoom.toPx() else margin
            startEdge = safe.getLeft(this, direction) + margin
            endEdge = safe.getRight(this, direction) + margin
        }

        /** A floating shared screen keeps its own shape; everything else is a portrait card. */
        fun floatSize(tile: Tile): Size {
            val shared = screen?.takeIf { tile == Tile.Screen && it.width > 0 && it.height > 0 } ?: return Size(floatW, floatH)
            val aspect = shared.width.toFloat() / shared.height
            return if (aspect >= 1f) Size(screenLong, screenLong / aspect) else Size(screenLong * aspect, screenLong)
        }

        // The controls run up the bottom of the end edge, so a picture resting in that corner moves
        // inward to sit beside them while they show, and slides back when they go.
        val besideControls = if (controlsShown) with(density) { (SideButton + ControlsEdge * 2).toPx() } else 0f

        fun cornerOffset(corner: Corner, size: Size): Offset {
            val left = if (corner.start == (direction == LayoutDirection.Ltr)) {
                startEdge
            } else {
                width - endEdge - size.width - if (corner.top) 0f else besideControls
            }
            return Offset(left, if (corner.top) topEdge else height - bottomEdge - size.height)
        }

        fun nearest(at: Offset, size: Size): Corner {
            val top = at.y + size.height / 2 < height / 2
            val left = at.x + size.width / 2 < width / 2
            val start = left == (direction == LayoutDirection.Ltr)
            return Corner.entries.first { it.top == top && it.start == start }
        }

        val slots = remember {
            mapOf(
                Tile.People to FloatSlot(Corner.BottomEnd),
                Tile.Self to FloatSlot(Corner.BottomEnd),
                // Opposite your camera, which is where it goes when both float.
                Tile.Screen to FloatSlot(Corner.TopStart),
            )
        }

        // One picture to a corner. Your camera keeps its own; whoever wanted the same one is sent to
        // the opposite corner instead.
        val cornerOf = HashMap<Tile, Corner>()
        for (tile in listOf(Tile.Self, Tile.People, Tile.Screen).filter { it in floats }) {
            val want = slots.getValue(tile).corner
            cornerOf[tile] = listOf(want, want.opposite).firstOrNull { it !in cornerOf.values }
                ?: Corner.entries.first { it !in cornerOf.values }
        }

        val scope = rememberCoroutineScope()
        for (tile in present) {
            key(tile) {
                val slot = slots.getValue(tile)
                val target = cornerOffset(cornerOf[tile] ?: slot.corner, floatSize(tile))
                // Follows its corner as the controls come and go, rather than sitting under them.
                LaunchedEffect(target) {
                    if (!slot.placed) {
                        slot.placed = true
                        slot.position.snapTo(target)
                    } else if (!slot.dragging) {
                        slot.position.animateTo(target, easeOut())
                    }
                }
            }
        }

        val drop by rememberUpdatedState { tile: Tile, thrown: Offset ->
            val slot = slots.getValue(tile)
            val size = floatSize(tile)
            // A flick lands in the corner it was flung toward, not just the one it was let go nearest.
            val dropped = nearest(slot.position.value + thrown * ThrowProjectionSeconds, size)
            val previous = cornerOf[tile] ?: slot.corner
            // Landing on another picture's corner trades places with it.
            floats.filter { it != tile && cornerOf[it] == dropped }.forEach { slots.getValue(it).corner = previous }
            slot.corner = dropped
            val target = cornerOffset(dropped, size)
            val millis = throwDuration((target - slot.position.value).getDistance(), thrown.getDistance())
            scope.launch { slot.position.animateTo(target, easeOut(millis)) }
        }

        fun Modifier.floating(tile: Tile): Modifier {
            val slot = slots.getValue(tile)
            return this
                .pointerInput(tile) {
                    detectDragGestures(
                        onDragStart = {
                            slot.dragging = true
                            slot.velocity.resetTracking()
                            slot.dragged = Offset.Zero
                        },
                        onDragEnd = {
                            slot.dragging = false
                            val v = slot.velocity.calculateVelocity()
                            drop(tile, Offset(v.x, v.y))
                        },
                        onDragCancel = {
                            slot.dragging = false
                            drop(tile, Offset.Zero)
                        },
                    ) { change, delta ->
                        change.consume()
                        slot.dragged += delta
                        slot.velocity.addPosition(change.uptimeMillis, slot.dragged)
                        scope.launch { slot.position.snapTo(slot.position.value + delta) }
                    }
                }
                .pointerInput(tile) { detectTapGestures { focus = tile } }
        }

        /** A picture's frame, sliding between full screen (0) and floating (1), and fading when hidden. */
        @Composable
        fun Modifier.tile(tile: Tile): Modifier {
            val floating = tile in floats
            val hidden = tile != big && !floating
            val f by animateFloatAsState(if (tile == big) 0f else 1f, easeOut(), label = "tile")
            val alpha by animateFloatAsState(if (hidden) 0f else 1f, fadeEase(), label = "tileAlpha")
            val position = slots.getValue(tile).position.value
            val size = floatSize(tile)
            val w = lerp(width, size.width, f)
            val h = lerp(height, size.height, f)
            return this
                .zIndex(if (tile == big) 0f else if (floating) 1f else -1f)
                .offset { IntOffset(lerp(0f, position.x, f).roundToInt(), lerp(0f, position.y, f).roundToInt()) }
                .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                .graphicsLayer { this.alpha = alpha }
                .clip(RoundedCornerShape(FloatRadius * f))
                .then(if (floating) Modifier.floating(tile) else Modifier)
        }

        GlassStage(
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = pictureShown && !pip,
            ) { controlsWanted = !controlsWanted },
            picture = {
                // Keyed, so each picture keeps its own TextureView however the others come and go.
                key(Tile.People) {
                    if (Tile.People in present) {
                        Box(Modifier.tile(Tile.People)) {
                            RemoteGrid(people, portrait = height >= width, floats = big != Tile.People)
                        }
                    }
                }
                key(Tile.Screen) {
                    if (screen != null) {
                        Box(Modifier.tile(Tile.Screen).background(CallBackground)) {
                            // Shown whole: a shared screen cropped to fill loses its edges, which is
                            // usually where the thing being shown is.
                            RemoteVideoView(screen, crop = false, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
                key(Tile.Self) {
                    if (selfShown) {
                        Box(Modifier.tile(Tile.Self)) {
                            LocalPreview(front = state.frontCamera, rounded = false, modifier = Modifier.fillMaxSize())
                            val selfFloating = Tile.Self in floats
                            if (!pip && (selfFloating || (big == Tile.Self && controlsShown))) {
                                Box(
                                    Modifier
                                        .align(if (selfFloating) Alignment.BottomEnd else Alignment.BottomStart)
                                        .then(if (selfFloating) Modifier.padding(6.dp) else Modifier.safeDrawingPadding().padding(16.dp)),
                                ) {
                                    CallButton(
                                        Icons.Rounded.Cameraswitch,
                                        "Flip camera",
                                        CallButtonStyle.Glass,
                                        size = if (selfFloating) 32.dp else SideButton,
                                        iconSize = if (selfFloating) 18.dp else SideIcon,
                                        onClick = controls.onFlip,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) {
            if (!pictureShown && !pip) CallerHeader(state, Modifier.align(Alignment.Center))

            AnimatedVisibility(
                visible = controlsShown && pictureShown,
                modifier = Modifier.align(Alignment.TopStart),
                enter = slideInVertically(easeOut()) { -it } + fadeIn(fadeEase()),
                exit = slideOutVertically(easeOut()) { -it } + fadeOut(fadeEase()),
            ) {
                CallerPill(state, onClick = controls.onMessage)
            }

            AnimatedVisibility(
                visible = controlsShown,
                modifier = Modifier.align(Alignment.BottomEnd),
                enter = slideInHorizontally(easeOut()) { it } + fadeIn(fadeEase()),
                exit = slideOutHorizontally(easeOut()) { it } + fadeOut(fadeEase()),
            ) {
                Column(
                    Modifier.safeDrawingPadding().padding(end = ControlsEdge, bottom = ControlsEdge),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CallButton(cameraIcon(state.cameraOn), "Camera", cameraStyle(state.cameraOn), SideButton, SideIcon) {
                        controls.onCamera(!state.cameraOn)
                    }
                    CallButton(micIcon(state.muted), "Mute", micStyle(state.muted), SideButton, SideIcon) { controls.onMute(!state.muted) }
                    CallButton(Icons.Rounded.MoreHoriz, "More", CallButtonStyle.Glass, SideButton, SideIcon) { optionsOpen = true }
                    CallButton(Icons.Rounded.CallEnd, "End", CallButtonStyle.End, SideButton, SideIcon, controls.onHangUp)
                }
            }
        }
    }

    if (optionsOpen) {
        CallOptionsSheet(
            state = state,
            onDismiss = { optionsOpen = false },
            onAddPeople = {
                optionsOpen = false
                addingPeople = true
            },
            onScreenShare = {
                optionsOpen = false
                controls.onScreenShare(!state.screenSharing)
            },
            onMessage = {
                optionsOpen = false
                controls.onMessage()
            },
        )
    }
    if (addingPeople) AddPeopleDialog(onDismiss = { addingPeople = false }, onAddPeople = controls.onAddPeople)
}

/**
 * Everyone's video at once, in the grid whose cells come out closest to square: the long side of
 * the screen gets ceil(√n) lines and the short side the rest, so two people stack along the long
 * edge rather than being sliced into slivers beside each other, four make a plus, and so on. A short
 * last line stretches across the gap rather than leaving a hole.
 *
 * The grid is shaped by the screen, not by the frame it is drawn in, so it keeps its shape (and its
 * TextureViews) while it shrinks into the floating corner.
 */
@Composable
private fun RemoteGrid(streams: List<RemoteVideo>, portrait: Boolean, floats: Boolean) {
    val long = kotlin.math.ceil(kotlin.math.sqrt(streams.size.toDouble())).toInt().coerceAtLeast(1)
    val short = (streams.size + long - 1) / long
    val perLine = if (portrait) short else long
    fun crop(video: RemoteVideo) = floats || streams.size > 1 || video.key.source == VideoSource.CAMERA
    Column(Modifier.fillMaxSize().background(CallBackground), verticalArrangement = Arrangement.spacedBy(GridGap)) {
        streams.chunked(perLine).forEach { line ->
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GridGap)) {
                line.forEach { video ->
                    key(video.key) {
                        RemoteVideoView(video, crop = crop(video), modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Audio
// ---------------------------------------------------------------------------

/** An audio call: the screen it came from, frosted, with the name up top and a grid of controls. */
@Composable
private fun AudioCallScreen(state: CallUiState, controls: CallControls) {
    FrostedBackground(image = CallBackdrop.image) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(top = 56.dp, bottom = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CallerAvatar(state, 88.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                state.displayName,
                color = Color.White,
                fontSize = 32.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(statusLine(state), color = Color.White.copy(alpha = 0.7f), fontSize = 17.sp)
            Spacer(Modifier.weight(1f))
            if (state.phase != CallPhase.ENDED) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    LabeledCallButton(micIcon(state.muted), "mute", micStyle(state.muted)) { controls.onMute(!state.muted) }
                    LabeledCallButton(cameraIcon(state.cameraOn), "video", cameraStyle(state.cameraOn)) { controls.onCamera(!state.cameraOn) }
                    LabeledCallButton(Icons.AutoMirrored.Rounded.VolumeUp, "speaker", toggleStyle(state.speaker)) {
                        controls.onSpeaker(!state.speaker)
                    }
                }
                Spacer(Modifier.height(24.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.width(84.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AddPersonButton(controls.onAddPeople, size = 72.dp)
                        Spacer(Modifier.height(8.dp))
                        Text("add", color = Color.White, fontSize = 13.sp)
                    }
                    Column(Modifier.width(84.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ScreenShareButton(state, controls.onScreenShare, size = 72.dp)
                        Spacer(Modifier.height(8.dp))
                        Text("share", color = Color.White, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(56.dp))
                CallButton(Icons.Rounded.CallEnd, "End", CallButtonStyle.End, size = 72.dp, onClick = controls.onHangUp)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Pieces
// ---------------------------------------------------------------------------

/** What the three dots open: the call's less frequent actions, listed like contacts. */
@Composable
private fun CallOptionsSheet(
    state: CallUiState,
    onDismiss: () -> Unit,
    onAddPeople: () -> Unit,
    onScreenShare: () -> Unit,
    onMessage: () -> Unit,
) {
    AppBottomSheet(onDismiss = onDismiss) {
        Spacer(Modifier.height(4.dp))
        CallOption(Icons.Rounded.PersonAdd, "Add people", onAddPeople)
        CallOption(
            Icons.AutoMirrored.Rounded.ScreenShare,
            if (state.screenSharing) "Stop sharing screen" else "Share screen",
            onScreenShare,
        )
        CallOption(Icons.AutoMirrored.Rounded.Chat, "Send message", onMessage)
        Spacer(Modifier.navigationBarsPadding().height(16.dp))
    }
}

@Composable
private fun CallOption(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(16.dp))
        Text(label, color = Color.White, fontSize = 17.sp)
    }
}

/** Hides the status bar while [hidden], swipe-to-peek, and gives it back when that ends. */
@Composable
private fun HideStatusBar(hidden: Boolean) {
    val view = LocalView.current
    DisposableEffect(hidden) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        if (hidden && bars != null) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.statusBars())
        }
        onDispose { if (hidden) bars?.show(WindowInsetsCompat.Type.statusBars()) }
    }
}

/** Rings someone else into the call, by phone number or email. */
@Composable
private fun AddPersonButton(onAddPeople: (List<String>) -> Unit, size: Dp) {
    var asking by remember { mutableStateOf(false) }
    CallButton(Icons.Rounded.PersonAdd, "Add person", CallButtonStyle.Glass, size) { asking = true }
    if (asking) AddPeopleDialog(onDismiss = { asking = false }, onAddPeople = onAddPeople)
}

/** Asks who to ring into the call, by phone number or email. */
@Composable
private fun AddPeopleDialog(onDismiss: () -> Unit, onAddPeople: (List<String>) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to call") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("Phone number or email") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = {
                    onDismiss()
                    onAddPeople(text.split(',').map(String::trim).filter(String::isNotEmpty))
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The name and status at the top of a screen whose middle is taken by a picture. */
@Composable
private fun CallTitle(state: CallUiState, modifier: Modifier, avatar: Boolean) {
    Column(
        modifier.safeDrawingPadding().padding(top = 20.dp, start = 80.dp, end = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (avatar) {
            CallerAvatar(state, 64.dp)
            Spacer(Modifier.height(10.dp))
        }
        Text(state.displayName, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(2.dp))
        Text(statusLine(state), color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp)
    }
}

/** Who the video call is with, as a glass pill in the top corner: their picture, then their name. */
@Composable
private fun CallerPill(state: CallUiState, onClick: () -> Unit) {
    val avatar = 22.dp
    val inset = 6.dp
    Row(
        Modifier
            .safeDrawingPadding()
            .padding(start = ControlsEdge, top = ControlsEdge, end = 96.dp)
            .frostedFill(RoundedCornerShape(percent = 50), blur = ControlBlur, tint = ControlTint)
            .clickable(onClickLabel = "Message ${state.displayName}", onClick = onClick)
            // Height pinned to the picture, so it sits at the centre of the pill's rounded end:
            // as far from the start edge as from the top.
            .height(avatar + inset * 2)
            .padding(start = inset, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CallerAvatar(state, avatar)
        Spacer(Modifier.width(8.dp))
        // The name gives way to the timer: a long one ends in an ellipsis rather than pushing it out.
        Text(
            state.displayName,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            " · ${statusLine(state)}",
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 15.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CallerHeader(state: CallUiState, modifier: Modifier) {
    Column(modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CallerAvatar(state, 112.dp)
        Spacer(Modifier.height(20.dp))
        Text(
            state.displayName,
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(statusLine(state), color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CallerAvatar(state: CallUiState, size: Dp) {
    Avatar(
        initials = initials(state.displayName),
        color = state.avatarColor?.toComposeColor() ?: NeutralAvatar,
        size = size,
        photoUri = state.photoUri,
    )
}

@Composable
private fun statusLine(state: CallUiState): String {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.connectedAt) {
        while (state.connectedAt != null) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val kind = if (state.videoCall) "FaceTime Video" else "FaceTime Audio"
    return when (state.phase) {
        CallPhase.RINGING_IN -> kind
        CallPhase.RINGING_OUT -> "Ringing…"
        CallPhase.CONNECTING -> "Connecting…"
        CallPhase.CONNECTED -> state.connectedAt?.let { elapsed((now - it) / 1000) } ?: kind
        CallPhase.ENDED -> state.endedReason ?: "Call ended"
    }
}

/** One remote stream, decoded straight onto a TextureView and turned upright by a transform. */
@Composable
private fun RemoteVideoView(video: RemoteVideo, crop: Boolean, modifier: Modifier) {
    VideoTexture(
        modifier = modifier,
        key = video.key,
        onSurface = { CallManager.attachRemoteSurface(video.key, it) },
        transform = { view -> fitTransform(view, video.width, video.height, video.rotation, mirror = false, crop = crop) },
    )
}

@Composable
private fun LocalPreview(front: Boolean, modifier: Modifier, rounded: Boolean = true) {
    val size = remember(front) { CallManager.localCaptureSize() }
    VideoTexture(
        modifier = if (rounded) modifier.clip(RoundedCornerShape(16.dp)) else modifier,
        key = front,
        bufferSize = size?.let { it.width to it.height },
        onSurface = CallManager::attachLocalPreview,
        // Camera2 already turns the preview upright (and mirrors the front camera) for the device's
        // natural orientation, so only the aspect is left: a landscape sensor shown portrait.
        transform = { view -> size?.let { fitTransform(view, it.height, it.width, 0, mirror = false, crop = true) } },
    )
}

/**
 * A TextureView whose surface belongs to [key] alone. The view is rebuilt whenever [key] changes:
 * kept across keys, its surface stays available and never announces itself to the new owner, so
 * the screen share that took over the main slot got no surface while the slot went on showing the
 * camera's last frame.
 */
@Composable
private fun VideoTexture(
    modifier: Modifier,
    key: Any,
    onSurface: (Surface?) -> Unit,
    transform: (TextureView) -> Matrix?,
    bufferSize: Pair<Int, Int>? = null,
) = androidx.compose.runtime.key(key) {
    val currentTransform by rememberUpdatedState(transform)
    val holder = remember { arrayOfNulls<Surface>(1) }
    DisposableEffect(key) {
        onDispose {
            onSurface(null)
            holder[0]?.release()
            holder[0] = null
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        bufferSize?.let { (w, h) -> texture.setDefaultBufferSize(w, h) }
                        val surface = Surface(texture)
                        holder[0] = surface
                        currentTransform(this@apply)?.let(::setTransform)
                        onSurface(surface)
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                        currentTransform(this@apply)?.let(::setTransform)
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        onSurface(null)
                        holder[0]?.release()
                        holder[0] = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
        update = { view -> if (view.isAvailable) transform(view)?.let(view::setTransform) },
    )
}

/**
 * Maps a [width]×[height] picture, which TextureView stretches over its bounds, to one shown
 * upright after [rotation] clockwise degrees at its own aspect: filling the view when [crop],
 * letterboxed otherwise.
 */
private fun fitTransform(view: TextureView, width: Int, height: Int, rotation: Int, mirror: Boolean, crop: Boolean): Matrix? {
    val viewW = view.width.toFloat()
    val viewH = view.height.toFloat()
    if (viewW == 0f || viewH == 0f || width == 0 || height == 0) return null
    val turned = rotation % 180 != 0
    val shownW = if (turned) height.toFloat() else width.toFloat()
    val shownH = if (turned) width.toFloat() else height.toFloat()
    val scale = if (crop) maxOf(viewW / shownW, viewH / shownH) else minOf(viewW / shownW, viewH / shownH)
    val cx = viewW / 2
    val cy = viewH / 2
    return Matrix().apply {
        setScale(width * scale / viewW, height * scale / viewH, cx, cy)
        postRotate(rotation.toFloat(), cx, cy)
        if (mirror) postScale(-1f, 1f, cx, cy)
    }
}

private fun initials(name: String): String =
    name.split(' ').filter { it.firstOrNull()?.isLetter() == true }.take(2).joinToString("") { it.first().uppercase() }
        .ifEmpty { name.take(1) }

private fun elapsed(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
