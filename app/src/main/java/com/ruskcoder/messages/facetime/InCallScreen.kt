package com.ruskcoder.messages.facetime

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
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
import com.ruskcoder.messages.data.model.Contact
import com.ruskcoder.messages.data.model.colorFor
import com.ruskcoder.messages.data.repository.ContactsRepository
import com.ruskcoder.messages.imessage.Handles
import com.ruskcoder.messages.ui.components.AppBottomSheet
import com.ruskcoder.messages.ui.components.Avatar
import com.ruskcoder.messages.ui.components.GroupAvatar
import com.ruskcoder.messages.ui.components.ControlBlur
import com.ruskcoder.messages.ui.components.ControlTint
import com.ruskcoder.messages.ui.components.FrostedBackground
import com.ruskcoder.messages.ui.components.LocalChatBackdrop
import com.ruskcoder.messages.ui.components.chatBackdropSource
import com.ruskcoder.messages.ui.components.frostedFill
import com.ruskcoder.messages.ui.components.rememberChatBackdrop
import com.ruskcoder.messages.ui.theme.LocalSettings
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

/** The caller pill: its picture, and the glass around it on every side. */
private val PillAvatar = 22.dp
private val PillInset = 6.dp

/** Digits that all take the same width, so a ticking timer does not make what holds it twitch. */
private val Tabular = TextStyle(fontFeatureSettings = "tnum")

private const val FadeMillis = 240
/** How long a connected video call leaves its controls up after the last touch. */
private const val AutoHideMillis = 4_000L
/** One ring of the pulse around a caller's picture while the call is still ringing. */
private const val PulseMillis = 1_800

/** How often the glass looks at what is behind it. */
private const val SampleMillis = 300L
/** The width a video frame is shrunk to for reading its brightness. */
private const val SampleWidth = 48
/** The film the glass slides to over bright video, dark enough for white type on white walls. */
private val DarkGlass = Color.Black.copy(alpha = 0.34f)

/**
 * Reads how bright the video is behind a spot on screen, so the glass over it can darken where its
 * white type would otherwise wash out. It samples the TextureViews themselves: the recording the
 * glass blurs cannot be read back with the video in it.
 */
private class LumaProbe {
    private val views = mutableListOf<TextureView>()
    private val frames = HashMap<TextureView, Bitmap>()
    private val taken = HashMap<TextureView, Long>()
    private val at = IntArray(2)

    fun add(view: TextureView) {
        views += view
    }

    fun remove(view: TextureView) {
        views -= view
        frames.remove(view)?.recycle()
        taken.remove(view)
    }

    /** The mean luminance, 0 to 1, of the video under [area] (window pixels); null with no video there. */
    fun lumaAt(area: android.graphics.Rect): Float? {
        val x = area.centerX()
        val y = area.centerY()
        // The smallest picture over the spot is the one on top: a floating card over the full-screen
        // picture, one cell of the grid rather than the grid.
        val view = views.filter { it.isAvailable && it.width > 0 && it.height > 0 && covers(it, x, y) }
            .minByOrNull { it.width.toLong() * it.height } ?: return null
        val frame = frame(view) ?: return null
        view.getLocationInWindow(at)
        val sx = frame.width.toFloat() / view.width
        val sy = frame.height.toFloat() / view.height
        val left = ((area.left - at[0]) * sx).toInt().coerceIn(0, frame.width - 1)
        val top = ((area.top - at[1]) * sy).toInt().coerceIn(0, frame.height - 1)
        val right = ((area.right - at[0]) * sx).toInt().coerceIn(left + 1, frame.width)
        val bottom = ((area.bottom - at[1]) * sy).toInt().coerceIn(top + 1, frame.height)
        val w = right - left
        val h = bottom - top
        val pixels = IntArray(w * h)
        frame.getPixels(pixels, 0, w, left, top, w, h)
        var sum = 0f
        for (p in pixels) sum += 0.2126f * ((p shr 16) and 0xff) + 0.7152f * ((p shr 8) and 0xff) + 0.0722f * (p and 0xff)
        return sum / pixels.size / 255f
    }

    private fun covers(view: TextureView, x: Int, y: Int): Boolean {
        view.getLocationInWindow(at)
        return x >= at[0] && x < at[0] + view.width && y >= at[1] && y < at[1] + view.height
    }

    /** A small copy of what [view] shows, shared by every control that asks within half a sample. */
    private fun frame(view: TextureView): Bitmap? {
        val now = SystemClock.uptimeMillis()
        val last = frames[view]
        if (last != null && now - (taken[view] ?: 0L) < SampleMillis / 2) return last
        val bitmap = last ?: Bitmap.createBitmap(
            SampleWidth,
            (SampleWidth * view.height / view.width).coerceIn(8, 256),
            Bitmap.Config.ARGB_8888,
        )
        return view.getBitmap(bitmap)?.also {
            frames[view] = it
            taken[view] = now
        }
    }
}

private val LocalLumaProbe = staticCompositionLocalOf<LumaProbe?> { null }

/**
 * Glass that keeps white type readable: [base] over dark video, sliding toward a dark film as what is
 * behind it brightens. Returns the modifier that tells it where it sits, and the tint to fill with.
 * Outside a video call there is nothing to read, and it is [base].
 */
@Composable
private fun adaptiveGlass(base: Color): Pair<Modifier, Color> {
    val probe = LocalLumaProbe.current
    val area = remember { android.graphics.Rect() }
    var luma by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(probe) {
        if (probe == null) return@LaunchedEffect
        while (true) {
            if (!area.isEmpty) luma = probe.lumaAt(area) ?: 0f
            delay(SampleMillis)
        }
    }
    val bright = ((luma - 0.45f) / 0.3f).coerceIn(0f, 1f)
    val tint by animateColorAsState(lerpColor(base, DarkGlass, bright), tween(400), label = "glass")
    val where = if (probe == null) {
        Modifier
    } else {
        Modifier.onGloballyPositioned {
            val b = it.boundsInWindow()
            area.set(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
        }
    }
    return where to tint
}

/**
 * Every motion on the call screens is a spring, so a picture that is redirected mid-flight — the
 * controls going away under a picture still settling, a second tap before the first has landed —
 * carries on from the speed it had rather than stopping dead and starting over.
 */
private fun <T> settle(visibilityThreshold: T? = null): SpringSpec<T> =
    spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = visibilityThreshold)
/** [settle] with a little give, for a picture that was thrown and should land like it. */
private fun <T> landing(): SpringSpec<T> = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
private fun <T> fadeEase(): FiniteAnimationSpec<T> = tween(FadeMillis, easing = EaseOutCubic)

/** How far ahead a throw is projected when choosing the corner it lands in. */
private const val ThrowProjectionSeconds = 0.18f
/** The smallest a floating picture can be made, as a share of its usual size. */
private const val MinFloatScale = 0.65f
/** The most of the screen's height, between its edges, a floating picture can be made to take. */
private const val MaxFloatShare = 0.75f
/** The resize corner: what a finger can grab, and how far in from the picture's edge it is drawn. */
private val ResizeTouch = 44.dp
private val ResizeInset = 5.dp
/** The fastest a picture is let go at, so a wild flick lands rather than ricochets. */
private const val MaxThrow = 6_000f

/** The seam between people in a group call's grid. */
private val GridGap = 2.dp

/** Room the floating picture leaves for the controls while they are showing: the pill and its edges. */
private val TopControlsRoom = ControlsEdge + PillAvatar + PillInset * 2 + ControlsEdge
private val BottomControlsRoom = 16.dp

/**
 * A picture of the screen the call was placed from, for an audio call to frost the way the app's
 * other pages frost what they were opened over. Null for a call that rang in with nothing open.
 */
object CallBackdrop {
    var image by mutableStateOf<ImageBitmap?>(null)
}

/**
 * The shape of the picture filling a video call, for the system's floating window to take: a shared
 * screen's own aspect while one has the stage, null for the usual portrait.
 */
object CallPip {
    var aspect by mutableStateOf<Float?>(null)
}

/** The call screen's four faces, cross-faded between so none of them arrives as a cut. */
private enum class Stage { Ringing, Video, Audio, Floating }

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
    val controls = CallControls(state, onAccept, onDecline, onHangUp, onMute, onCamera, onFlip, onSpeaker, onScreenShare, onAddPeople, onMessage)
    // A group call is always drawn as FaceTime draws one, a grid of everyone, even audio only and
    // with a single person on the other end.
    val video = state.isGroup || state.videoCall || state.cameraOn || state.remoteVideo.isNotEmpty()
    // A video call ringing in over your own camera is drawn by the video layout itself, so the
    // preview you see while it rings is the very one that carries on once you answer.
    val ringingPreview = state.phase == CallPhase.RINGING_IN && state.cameraOn && cameraAllowed
    val stage = when {
        state.phase == CallPhase.RINGING_IN && !ringingPreview -> Stage.Ringing
        video -> Stage.Video
        pip -> Stage.Floating
        else -> Stage.Audio
    }
    Crossfade(stage, animationSpec = fadeEase(), label = "stage") { shown ->
        when (shown) {
            Stage.Ringing -> RingingScreen(state, controls)
            Stage.Video -> VideoCallScreen(state, cameraAllowed, controls, pip)
            Stage.Floating -> Box(Modifier.fillMaxSize().background(CallBackground), contentAlignment = Alignment.Center) {
                CallerAvatar(state, 56.dp)
            }
            Stage.Audio -> AudioCallScreen(state, controls)
        }
    }
}

/** Everything the call layouts can do, bundled so all of them take the same thing. */
private class CallControls(
    val state: CallUiState,
    val onAccept: (video: Boolean) -> Unit,
    val onDecline: () -> Unit,
    val onHangUp: () -> Unit,
    val onMute: (Boolean) -> Unit,
    val onCamera: (Boolean) -> Unit,
    val onFlip: () -> Unit,
    val onSpeaker: (Boolean) -> Unit,
    val onScreenShare: (Boolean) -> Unit,
    val onAddPeople: (List<String>) -> Unit,
    val onMessage: () -> Unit,
)

private fun ringing(phase: CallPhase) = phase == CallPhase.RINGING_IN || phase == CallPhase.RINGING_OUT || phase == CallPhase.CONNECTING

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

/** What a press of a button in [style] feels like: switching something on or off, answering, ending. */
private fun hapticFor(style: CallButtonStyle) = when (style) {
    CallButtonStyle.Accept -> HapticFeedbackType.Confirm
    CallButtonStyle.End -> HapticFeedbackType.Reject
    CallButtonStyle.Off -> HapticFeedbackType.ToggleOn
    CallButtonStyle.On, CallButtonStyle.MicOn, CallButtonStyle.CameraOn -> HapticFeedbackType.ToggleOff
    CallButtonStyle.Glass -> HapticFeedbackType.ContextClick
}

/**
 * Every button on the call screens. Each is a disc of the glass behind it — the video or the frosted
 * screen — blurred under a tint, so the picture shows through rather than being covered over.
 * Switching it eases between looks, and holding it down darkens it.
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
    val (where, glass) = adaptiveGlass(ControlTint)
    val (tint, glyph) = when (style) {
        CallButtonStyle.Glass -> glass to Color.White
        CallButtonStyle.On -> Color.White to Color.Black
        CallButtonStyle.MicOn -> Color.White to MicLive
        CallButtonStyle.CameraOn -> Color.White to CameraLive
        CallButtonStyle.Off -> glass to OffRed
        CallButtonStyle.End -> EndRed.copy(alpha = 0.85f) to Color.White
        CallButtonStyle.Accept -> AcceptGreen.copy(alpha = 0.85f) to Color.White
    }
    val fill by animateColorAsState(tint, fadeEase(), label = "fill")
    val ink by animateColorAsState(glyph, fadeEase(), label = "ink")
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    // In fast, out slow: the press shows the moment a finger lands and lingers a little after.
    val shade by animateFloatAsState(if (pressed) 0.22f else 0f, tween(if (pressed) 60 else 220), label = "press")
    val haptics = LocalHapticFeedback.current
    val buzz = LocalSettings.current.haptics
    Box(
        Modifier
            .size(size)
            .then(where)
            .frostedFill(CircleShape, blur = ControlBlur, tint = fill)
            .drawWithContent {
                drawContent()
                if (shade > 0f) drawRect(Color.Black.copy(alpha = shade))
            }
            .clickable(interactionSource = press, indication = null, role = Role.Button) {
                if (buzz) haptics.performHapticFeedback(hapticFor(style))
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(icon, animationSpec = fadeEase(), label = "icon") { shown ->
            Icon(shown, contentDescription = null, tint = ink, modifier = Modifier.size(iconSize))
        }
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
private fun cameraIcon(on: Boolean) = if (on) Icons.Outlined.Videocam else Icons.Outlined.VideocamOff
private fun toggleStyle(on: Boolean) = if (on) CallButtonStyle.On else CallButtonStyle.Glass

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
 * Mute and camera, chosen before picking up and carried into the answered call, over the answer
 * and decline pair. Shared by both ringing layouts.
 */
@Composable
private fun RingingControls(state: CallUiState, controls: CallControls, modifier: Modifier = Modifier) {
    Column(
        modifier.safeDrawingPadding().padding(bottom = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            CallButton(micIcon(state.muted), if (state.muted) "Unmute" else "Mute", micStyle(state.muted)) { controls.onMute(!state.muted) }
            CallButton(cameraIcon(state.cameraOn), if (state.cameraOn) "Turn camera off" else "Turn camera on", cameraStyle(state.cameraOn)) {
                controls.onCamera(!state.cameraOn)
            }
            AnimatedVisibility(state.cameraOn, enter = fadeIn(fadeEase()), exit = fadeOut(fadeEase())) {
                CallButton(Icons.Rounded.Cameraswitch, "Flip camera", CallButtonStyle.Glass, onClick = controls.onFlip)
            }
        }
        Spacer(Modifier.height(36.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 48.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            LabeledCallButton(Icons.Outlined.CallEnd, "Decline", CallButtonStyle.End, onClick = controls.onDecline)
            LabeledCallButton(
                if (state.cameraOn) Icons.Outlined.Videocam else Icons.Outlined.Call,
                "Accept",
                CallButtonStyle.Accept,
            ) { controls.onAccept(state.cameraOn) }
        }
    }
}

/**
 * The incoming call with no camera to show: who is calling, over the frosted screen. A video call
 * ringing in over your own camera is [VideoCallScreen]'s, so the preview survives the answer.
 */
@Composable
private fun RingingScreen(state: CallUiState, controls: CallControls) {
    FrostedBackground(image = CallBackdrop.image) {
        // Stacked rather than overlaid: a long name (a group with no name of its own) takes room
        // from above the buttons instead of running under them.
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Box(Modifier.fillMaxWidth().weight(1f).padding(top = 24.dp), contentAlignment = Alignment.Center) {
                CallerHeader(state, Modifier)
            }
            RingingControls(state, controls)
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
    /** Where the finger is holding the picture; null while it rests or flies. */
    var held by mutableStateOf<Offset?>(null)
    /** Where the finger has carried it this drag, before the edges push back — what [velocity] tracks. */
    var carried = Offset.Zero
    val velocity = VelocityTracker()
    val position = Animatable(Offset.Zero, Offset.VectorConverter)
    var placed = false
    /** How much bigger or smaller than its usual size it was dragged to be, by its inner corner. */
    var scale by mutableFloatStateOf(1f)

    val shown: Offset get() = held ?: position.value
}

/**
 * How far a picture dragged [over] px past its edge actually goes: less and less the further it is
 * pulled, never more than [range], the way a scroll view resists being pulled past its end.
 */
private fun band(over: Float, range: Float) = (1f - 1f / (over * 0.55f / range + 1f)) * range

private fun rubberBand(value: Float, min: Float, max: Float, range: Float) = when {
    value < min -> min - band(min - value, range)
    value > max -> max + band(value - max, range)
    else -> value
}

/** One cell of the people grid: a participant, with their camera when it is on. */
private class GridCell(val key: Any, val handle: String?, val video: RemoteVideo?, val muted: Boolean = false)

/**
 * Everyone on the call, in the order the call lists them: their camera, or their face while it is
 * off. A stream whose owner is not listed yet (the list can trail the first frames) still shows.
 */
private fun gridCells(participants: List<CallParticipant>, streams: List<RemoteVideo>): List<GridCell> {
    val listed = participants.map { it.id }.toSet()
    val cameras = streams.filter { it.key.source == VideoSource.CAMERA }
    return participants.map { p -> GridCell(p.id, p.handle, cameras.firstOrNull { it.key.participant == p.id }, p.muted) } +
        streams.filter { it.key.participant !in listed || it.key.source != VideoSource.CAMERA }.map { video ->
            val owner = participants.firstOrNull { it.id == video.key.participant }
            // A shared screen is not their microphone: only a camera cell wears the mute.
            GridCell(video.key, owner?.handle, video, video.key.source == VideoSource.CAMERA && owner?.muted == true)
        }
}

/**
 * A video call. One picture fills the screen and the rest float in corners: drag one anywhere and it
 * settles into the nearest corner (trading places with whatever was there), tap one and it takes
 * the screen. Tapping anywhere else sends the controls off to their edges; left alone, they go by
 * themselves.
 *
 * What fills the screen: a shared screen, as soon as one starts — your own camera steps aside then,
 * and the people on the call float in its place. Tap them and they take the screen back, with your
 * camera floating again and the shared screen in the opposite corner. With nothing shared, it is
 * the far end (everyone in a grid, on a group call), or your own camera until they are on.
 *
 * It also draws a video call ringing in, over your own camera, so answering only swaps the buttons.
 *
 * Every picture stays in the same place in the composition for the whole call, and only its frame
 * animates between full screen, floating and hidden. A TextureView that is rebuilt hands the camera
 * a new surface, and the camera has to set up a fresh session to draw on it — a visible blank.
 */
@Composable
private fun VideoCallScreen(state: CallUiState, cameraAllowed: Boolean, controls: CallControls, pip: Boolean) {
    val connected = state.phase == CallPhase.CONNECTED
    val ringingIn = state.phase == CallPhase.RINGING_IN
    val ended = state.phase == CallPhase.ENDED
    val screen = if (!connected) null else state.remoteVideo.firstOrNull { it.key.source == VideoSource.SCREEN }
    val people = if (!connected) emptyList() else gridCells(state.participants, state.remoteVideo.filter { it != screen })
    val selfShown = state.cameraOn && cameraAllowed
    val present = buildList {
        if (people.isNotEmpty()) add(Tile.People)
        if (screen != null) add(Tile.Screen)
        if (selfShown) add(Tile.Self)
    }
    val faces = rememberFaces(state)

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

    // The floating window takes the shape of what fills the screen.
    val stageAspect = screen?.takeIf { big == Tile.Screen && it.width > 0 && it.height > 0 }?.let { it.width.toFloat() / it.height }
    LaunchedEffect(stageAspect) { CallPip.aspect = stageAspect }
    DisposableEffect(Unit) { onDispose { CallPip.aspect = null } }

    var controlsWanted by remember { mutableStateOf(true) }
    val controlsShown = (controlsWanted || !pictureShown) && !pip && !ringingIn && !ended
    var optionsOpen by remember { mutableStateOf(false) }
    var addingPeople by remember { mutableStateOf(false) }

    // Any touch at all restarts the countdown that puts the controls away.
    var touches by remember { mutableIntStateOf(0) }
    LaunchedEffect(controlsWanted, connected, pictureShown, optionsOpen, addingPeople, touches) {
        if (controlsWanted && connected && pictureShown && !optionsOpen && !addingPeople) {
            delay(AutoHideMillis)
            controlsWanted = false
        }
    }

    // A shared screen gets the whole display, status bar included.
    HideStatusBar(big == Tile.Screen && !pip)

    val haptics = LocalHapticFeedback.current
    val buzz = LocalSettings.current.haptics
    val probe = remember { LumaProbe() }

    CompositionLocalProvider(LocalLumaProbe provides probe) {
    BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touches++
            }
        },
    ) {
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

        val slots = remember {
            mapOf(
                Tile.People to FloatSlot(Corner.BottomEnd),
                Tile.Self to FloatSlot(Corner.BottomEnd),
                // Opposite your camera, which is where it goes when both float.
                Tile.Screen to FloatSlot(Corner.TopStart),
            )
        }

        // The controls run up the bottom of the end edge, so a picture resting in that corner moves
        // inward to sit beside them while they show, and slides back when they go.
        val controlsRoom = with(density) { (SideButton + ControlsEdge * 2).toPx() }
        val besideControls = if (controlsShown) controlsRoom else 0f

        /** A floating shared screen keeps its own shape; everything else is a portrait card. */
        fun baseFloatSize(tile: Tile): Size {
            val shared = screen?.takeIf { tile == Tile.Screen && it.width > 0 && it.height > 0 } ?: return Size(floatW, floatH)
            val aspect = shared.width.toFloat() / shared.height
            return if (aspect >= 1f) Size(screenLong, screenLong / aspect) else Size(screenLong * aspect, screenLong)
        }

        /**
         * How far a picture can be scaled: down to [MinFloatScale], up to what fits across the
         * screen beside the controls and [MaxFloatShare] of its height. Measured as if the controls
         * were showing, so a picture made big does not shrink each time they come back.
         */
        fun scaleRange(tile: Tile): ClosedFloatingPointRange<Float> {
            val base = baseFloatSize(tile)
            val top = with(density) { safe.getTop(this) + TopControlsRoom.toPx() }
            val bottom = with(density) { safe.getBottom(this) + BottomControlsRoom.toPx() }
            val across = (width - startEdge - endEdge - controlsRoom) / base.width
            val tall = (height - top - bottom) * MaxFloatShare / base.height
            return MinFloatScale..maxOf(MinFloatScale, minOf(across, tall))
        }

        fun floatSize(tile: Tile): Size {
            val base = baseFloatSize(tile)
            val scale = slots.getValue(tile).scale.coerceIn(scaleRange(tile))
            return Size(base.width * scale, base.height * scale)
        }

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
                    } else if (slot.held == null) {
                        slot.position.animateTo(target, settle(Offset.VisibilityThreshold))
                    }
                }
            }
        }

        // Where a picture held at [at] is drawn: free between the corners, resisting past them.
        val hold by rememberUpdatedState { tile: Tile, at: Offset ->
            val size = floatSize(tile)
            val corners = Corner.entries.map { cornerOffset(it, size) }
            Offset(
                rubberBand(at.x, corners.minOf { it.x }, corners.maxOf { it.x }, width),
                rubberBand(at.y, corners.minOf { it.y }, corners.maxOf { it.y }, height),
            )
        }

        val drop by rememberUpdatedState { tile: Tile, velocity: Offset ->
            val slot = slots.getValue(tile)
            val size = floatSize(tile)
            val from = slot.shown
            val speed = velocity.getDistance()
            val thrown = if (speed > MaxThrow) velocity * (MaxThrow / speed) else velocity
            // A flick lands in the corner it was flung toward, not just the one it was let go nearest.
            val dropped = nearest(from + thrown * ThrowProjectionSeconds, size)
            val previous = cornerOf[tile] ?: slot.corner
            // Landing on another picture's corner trades places with it.
            floats.filter { it != tile && cornerOf[it] == dropped }.forEach { slots.getValue(it).corner = previous }
            slot.corner = dropped
            if (buzz) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            val target = cornerOffset(dropped, size)
            scope.launch {
                slot.position.snapTo(from)
                slot.held = null
                // Leaves at the speed it was thrown at, so the hand-off from finger to spring is seamless.
                slot.position.animateTo(target, landing(), initialVelocity = thrown)
            }
        }

        fun Modifier.floating(tile: Tile): Modifier {
            val slot = slots.getValue(tile)
            return this
                .pointerInput(tile) {
                    detectDragGestures(
                        onDragStart = {
                            slot.carried = slot.shown
                            slot.held = slot.carried
                            slot.velocity.resetTracking()
                            scope.launch { slot.position.stop() }
                        },
                        onDragEnd = {
                            val v = slot.velocity.calculateVelocity()
                            drop(tile, Offset(v.x, v.y))
                        },
                        onDragCancel = { drop(tile, Offset.Zero) },
                    ) { change, delta ->
                        change.consume()
                        slot.carried += delta
                        slot.velocity.addPosition(change.uptimeMillis, slot.carried)
                        slot.held = hold(tile, slot.carried)
                    }
                }
                .pointerInput(tile) { detectTapGestures { focus = tile } }
        }

        /**
         * A picture's frame, sliding between full screen (0) and floating (1), and fading when hidden.
         * The glide is only read while laying out and drawing, so each of its frames re-lays the
         * picture out (the TextureView re-fits to its new size after layout, never a frame behind)
         * without recomposing the whole tile.
         */
        @Composable
        fun Modifier.tile(tile: Tile): Modifier {
            val floating = tile in floats
            val hidden = tile != big && !floating
            val f = animateFloatAsState(if (tile == big) 0f else 1f, settle(0.001f), label = "tile")
            val alpha = animateFloatAsState(if (hidden) 0f else 1f, fadeEase(), label = "tileAlpha")
            val slot = slots.getValue(tile)
            val size = floatSize(tile)
            val radius = with(density) { FloatRadius.toPx() }
            return this
                .zIndex(if (tile == big) 0f else if (floating) 1f else -1f)
                .layout { measurable, _ ->
                    val t = f.value
                    val w = lerp(width, size.width, t).roundToInt()
                    val h = lerp(height, size.height, t).roundToInt()
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(w, h) {
                        val position = slot.shown
                        placeable.place(lerp(0f, position.x, t).roundToInt(), lerp(0f, position.y, t).roundToInt())
                    }
                }
                .graphicsLayer {
                    this.alpha = alpha.value
                    shape = RoundedCornerShape(radius * f.value)
                    clip = true
                }
                .then(if (floating) Modifier.floating(tile) else Modifier)
        }

        /** The corner of a floating picture that faces into the screen, where it is resized from. */
        fun innerCorner(tile: Tile): Corner = (cornerOf[tile] ?: slots.getValue(tile).corner).opposite

        /**
         * A drag of [drag] px on [tile]'s inner corner: the picture grows as the corner is pulled
         * into the screen and shrinks as it is pushed back, staying pinned to its own corner. Each
         * axis counts as a share of the picture's size, averaged, so the corner keeps up with the
         * finger whichever way it goes.
         */
        val resize by rememberUpdatedState { tile: Tile, drag: Offset ->
            val slot = slots.getValue(tile)
            val inner = innerCorner(tile)
            val right = inner.start != (direction == LayoutDirection.Ltr)
            val size = floatSize(tile)
            val grow = (if (right) drag.x else -drag.x) / size.width + (if (inner.top) -drag.y else drag.y) / size.height
            slot.scale = (slot.scale.coerceIn(scaleRange(tile)) * (1f + grow / 2f)).coerceIn(scaleRange(tile))
            slot.held = cornerOffset(cornerOf[tile] ?: slot.corner, floatSize(tile))
        }

        /** Let go of a resize: rest where it was left, then follow its corner as usual. */
        val endResize by rememberUpdatedState { tile: Tile ->
            val slot = slots.getValue(tile)
            val at = slot.held
            val target = cornerOffset(cornerOf[tile] ?: slot.corner, floatSize(tile))
            scope.launch {
                if (at != null) slot.position.snapTo(at)
                slot.held = null
                slot.position.animateTo(target, settle(Offset.VisibilityThreshold))
            }
        }

        /**
         * The grip on a floating picture's inner corner: a short arc following its rounded edge.
         * Dragging it scales the picture; tapping it still brings the picture to the screen.
         */
        @Composable
        fun BoxScope.ResizeHandle(tile: Tile) {
            if (tile !in floats || ringingIn || ended) return
            val inner = innerCorner(tile)
            val right = inner.start != (direction == LayoutDirection.Ltr)
            val bottom = !inner.top
            Box(
                Modifier
                    .align(
                        when {
                            bottom && right -> AbsoluteAlignment.BottomRight
                            bottom -> AbsoluteAlignment.BottomLeft
                            right -> AbsoluteAlignment.TopRight
                            else -> AbsoluteAlignment.TopLeft
                        },
                    )
                    .size(ResizeTouch)
                    .semantics { contentDescription = "Resize" }
                    .pointerInput(tile, inner) {
                        detectDragGestures(
                            onDragStart = {
                                val slot = slots.getValue(tile)
                                slot.held = slot.shown
                                scope.launch { slot.position.stop() }
                                if (buzz) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            },
                            onDragEnd = { endResize(tile) },
                            onDragCancel = { endResize(tile) },
                        ) { change, drag ->
                            change.consume()
                            resize(tile, drag)
                        }
                    }
                    .drawBehind {
                        val inset = ResizeInset.toPx()
                        val r = (FloatRadius - ResizeInset).toPx()
                        val arc = Size(r * 2, r * 2)
                        val topLeft = Offset(
                            if (right) size.width - inset - arc.width else inset,
                            if (bottom) size.height - inset - arc.height else inset,
                        )
                        // Angles from three o'clock, clockwise: the quarter that hugs this corner.
                        val start = when {
                            bottom && right -> 0f
                            bottom -> 90f
                            right -> 270f
                            else -> 180f
                        }
                        // A dark line under the white keeps it visible over a bright picture.
                        drawArc(Color.Black.copy(alpha = 0.3f), start, 90f, false, topLeft, arc, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
                        drawArc(Color.White.copy(alpha = 0.9f), start, 90f, false, topLeft, arc, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                    },
            )
        }

        GlassStage(
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = pictureShown && !pip && !ringingIn && !ended,
            ) { controlsWanted = !controlsWanted },
            picture = {
                // Nothing to show yet — ringing out without a camera: the screen it was placed from,
                // frosted, as an audio call has.
                AnimatedVisibility(!pictureShown, enter = fadeIn(fadeEase()), exit = fadeOut(fadeEase())) {
                    FrostedBackground(image = CallBackdrop.image) {}
                }
                // Keyed, so each picture keeps its own TextureView however the others come and go.
                key(Tile.People) {
                    if (Tile.People in present) {
                        Box(Modifier.tile(Tile.People)) {
                            // A mute badge sits top right; it moves aside when the grip is there.
                            val gripTopRight = innerCorner(Tile.People).let { it.top && it.start != (direction == LayoutDirection.Ltr) }
                            RemoteGrid(
                                people,
                                portrait = height >= width,
                                floats = big != Tile.People,
                                faces = faces,
                                badgeLeft = Tile.People in floats && gripTopRight,
                            )
                            ResizeHandle(Tile.People)
                        }
                    }
                }
                key(Tile.Screen) {
                    if (screen != null) {
                        Box(Modifier.tile(Tile.Screen).background(CallBackground)) {
                            // Shown whole: a shared screen cropped to fill loses its edges, which is
                            // usually where the thing being shown is.
                            RemoteVideoView(screen, crop = false, modifier = Modifier.fillMaxSize())
                            ResizeHandle(Tile.Screen)
                        }
                    }
                }
                key(Tile.Self) {
                    if (selfShown) {
                        Box(Modifier.tile(Tile.Self)) {
                            LocalPreview(front = state.frontCamera, rounded = false, modifier = Modifier.fillMaxSize())
                            val selfFloating = Tile.Self in floats
                            if (!pip && !ringingIn && (selfFloating || (big == Tile.Self && controlsShown))) {
                                // Floating, it sits bottom end, unless that is where the resize grip is.
                                val floatingAt = if (innerCorner(Tile.Self) == Corner.BottomEnd) Alignment.BottomStart else Alignment.BottomEnd
                                Box(
                                    Modifier
                                        .align(if (selfFloating) floatingAt else Alignment.BottomStart)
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
                            ResizeHandle(Tile.Self)
                        }
                    }
                }
            },
        ) {
            // Over: the last of the picture dims under who it was with and how it ended, rather than
            // freezing as it was until the screen goes.
            AnimatedVisibility(
                visible = ended && pictureShown && !pip,
                enter = fadeIn(fadeEase()),
                exit = fadeOut(fadeEase()),
            ) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    CallerHeader(state, Modifier)
                }
            }

            AnimatedVisibility(
                visible = !pictureShown && !pip,
                modifier = Modifier.align(Alignment.Center),
                enter = fadeIn(fadeEase()),
                exit = fadeOut(fadeEase()),
            ) {
                CallerHeader(state, Modifier)
            }

            AnimatedVisibility(
                visible = ringingIn && pictureShown,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn(fadeEase()),
                exit = fadeOut(fadeEase()),
            ) {
                CallTitle(state, Modifier, avatar = true)
            }

            AnimatedVisibility(
                visible = ringingIn,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(fadeEase()),
                exit = slideOutVertically(settle(IntOffset.VisibilityThreshold)) { it / 3 } + fadeOut(fadeEase()),
            ) {
                RingingControls(state, controls)
            }

            AnimatedVisibility(
                visible = controlsShown && pictureShown,
                modifier = Modifier.align(Alignment.TopStart),
                enter = slideInVertically(settle(IntOffset.VisibilityThreshold)) { -it } + fadeIn(fadeEase()),
                exit = slideOutVertically(settle(IntOffset.VisibilityThreshold)) { -it } + fadeOut(fadeEase()),
            ) {
                CallerPill(state, onClick = controls.onMessage)
            }

            AnimatedVisibility(
                visible = controlsShown,
                modifier = Modifier.align(Alignment.BottomEnd),
                enter = slideInHorizontally(settle(IntOffset.VisibilityThreshold)) { it } + fadeIn(fadeEase()),
                exit = slideOutHorizontally(settle(IntOffset.VisibilityThreshold)) { it } + fadeOut(fadeEase()),
            ) {
                Column(
                    Modifier.safeDrawingPadding().padding(end = ControlsEdge, bottom = ControlsEdge),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CallButton(cameraIcon(state.cameraOn), if (state.cameraOn) "Turn camera off" else "Turn camera on", cameraStyle(state.cameraOn), SideButton, SideIcon) {
                        controls.onCamera(!state.cameraOn)
                    }
                    CallButton(micIcon(state.muted), if (state.muted) "Unmute" else "Mute", micStyle(state.muted), SideButton, SideIcon) {
                        controls.onMute(!state.muted)
                    }
                    // Nobody's picture is up, so this is an audio call for now: the earpiece is
                    // allowed again, and the loudspeaker gets its switch back.
                    AnimatedVisibility(
                        visible = connected && !state.cameraOn && state.remoteVideo.isEmpty(),
                        enter = fadeIn(fadeEase()),
                        exit = fadeOut(fadeEase()),
                    ) {
                        CallButton(Icons.AutoMirrored.Rounded.VolumeUp, if (state.speaker) "Speaker off" else "Speaker on", toggleStyle(state.speaker), SideButton, SideIcon) {
                            controls.onSpeaker(!state.speaker)
                        }
                    }
                    CallButton(Icons.Rounded.MoreHoriz, "More", CallButtonStyle.Glass, SideButton, SideIcon) { optionsOpen = true }
                    CallButton(Icons.Outlined.CallEnd, "End", CallButtonStyle.End, SideButton, SideIcon, controls.onHangUp)
                }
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
    if (addingPeople) AddPeopleSheet(onDismiss = { addingPeople = false }, onAddPeople = controls.onAddPeople)
}

/**
 * Where each of [n] cells sits, as fractions of the grid: the grid whose cells come out closest to
 * square, the long side of the screen getting ceil(√n) lines and the short side the rest, so two
 * people stack along the long edge rather than being sliced into slivers beside each other, four
 * make a plus, and so on. A short last line stretches across the gap rather than leaving a hole.
 */
private fun gridRects(n: Int, portrait: Boolean): List<Rect> {
    if (n == 0) return emptyList()
    val long = kotlin.math.ceil(kotlin.math.sqrt(n.toDouble())).toInt().coerceAtLeast(1)
    val short = (n + long - 1) / long
    val perLine = if (portrait) short else long
    val lines = (n + perLine - 1) / perLine
    return List(n) { i ->
        val line = i / perLine
        val inLine = if (line == lines - 1) n - line * perLine else perLine
        val column = i % perLine
        Rect(column / inLine.toFloat(), line / lines.toFloat(), (column + 1) / inLine.toFloat(), (line + 1) / lines.toFloat())
    }
}

/**
 * Places a grid cell at [rect], a fraction of the grid, with half of [gap] taken off each side that
 * meets another cell. Laid out from the fraction on every pass, so the cell follows the grid as it
 * shrinks into its corner without animating that, and only glides when the grid itself reshapes.
 */
private fun Modifier.gridCell(rect: Animatable<Rect, AnimationVector4D>, gap: Float) = layout { measurable, constraints ->
    val w = constraints.maxWidth
    val h = constraints.maxHeight
    val r = rect.value
    val half = gap / 2
    val left = r.left * w + if (r.left > 0.001f) half else 0f
    val top = r.top * h + if (r.top > 0.001f) half else 0f
    val right = r.right * w - if (r.right < 0.999f) half else 0f
    val bottom = r.bottom * h - if (r.bottom < 0.999f) half else 0f
    val placeable = measurable.measure(
        Constraints.fixed((right - left).roundToInt().coerceAtLeast(0), (bottom - top).roundToInt().coerceAtLeast(0)),
    )
    layout(w, h) { placeable.place(left.roundToInt(), top.roundToInt()) }
}

/**
 * Everyone on the call at once, see [gridRects]. Someone joining or leaving makes the others glide
 * to their new places; someone with their camera off shows their face.
 *
 * The grid is shaped by the screen, not by the frame it is drawn in, so it keeps its shape (and its
 * TextureViews) while it shrinks into the floating corner.
 */
@Composable
private fun RemoteGrid(
    cells: List<GridCell>,
    portrait: Boolean,
    floats: Boolean,
    faces: (String?) -> CallIdentity,
    /** Put mute badges top left instead: the floating grid's resize grip is top right. */
    badgeLeft: Boolean = false,
) {
    val rects = gridRects(cells.size, portrait)
    val gap = with(LocalDensity.current) { GridGap.toPx() }
    fun crop(video: RemoteVideo) = floats || cells.size > 1 || video.key.source == VideoSource.CAMERA
    Box(Modifier.fillMaxSize().background(CallBackground)) {
        cells.forEachIndexed { i, cell ->
            key(cell.key) {
                val target = rects[i]
                val rect = remember { Animatable(target, Rect.VectorConverter) }
                LaunchedEffect(target) { rect.animateTo(target, settle()) }
                Box(Modifier.gridCell(rect, gap)) {
                    val face = faces(cell.handle)
                    val video = cell.video
                    if (video != null) {
                        RemoteVideoView(video, crop = crop(video), modifier = Modifier.fillMaxSize()) { FaceTile(face, cell.muted) }
                        if (cell.muted) {
                            // Over the picture's top right, clear of the caller pill top left and the
                            // controls bottom right; a cell at the screen's edge keeps off the bars.
                            val edges = if (floats) null else listOfNotNull(
                                WindowInsetsSides.Top.takeIf { target.top < 0.001f },
                                WindowInsetsSides.Right.takeIf { target.right > 0.999f },
                            ).reduceOrNull { a, b -> a + b }
                            MutedBadge(
                                small = floats,
                                modifier = Modifier
                                    .align(if (badgeLeft && target.right > 0.999f && target.top < 0.001f) AbsoluteAlignment.TopLeft else AbsoluteAlignment.TopRight)
                                    .then(edges?.let { Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(it)) } ?: Modifier)
                                    .padding(if (floats) 6.dp else 12.dp),
                            )
                        }
                    } else {
                        FaceTile(face, cell.muted)
                    }
                }
            }
        }
    }
}

/**
 * Someone on the call with no picture to show: their face, scaled to the cell, and their name when
 * there is room, with a muted microphone beside it while they are [muted] (under the face alone in
 * a cell too small for the name).
 */
@Composable
private fun FaceTile(face: CallIdentity, muted: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxSize().background(CallBackground), contentAlignment = Alignment.Center) {
        val size = (minOf(maxWidth, maxHeight) * 0.38f).coerceIn(28.dp, 112.dp)
        val named = maxHeight >= 200.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(
                initials = initials(face.name),
                color = face.color?.toComposeColor() ?: NeutralAvatar,
                size = size,
                photoUri = face.photoUri,
            )
            if (named) {
                Spacer(Modifier.height(12.dp))
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        face.name,
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (muted) {
                        Spacer(Modifier.width(6.dp))
                        MutedGlyph(18.dp)
                    }
                }
            } else if (muted) {
                Spacer(Modifier.height(6.dp))
                MutedGlyph(14.dp)
            }
        }
    }
}

/** A muted microphone beside someone's name. */
@Composable
private fun MutedGlyph(size: Dp) {
    Icon(Icons.Rounded.MicOff, contentDescription = "Muted", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(size))
}

/** A muted microphone over someone's picture: white on a red disc. */
@Composable
private fun MutedBadge(small: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.size(if (small) 22.dp else 30.dp).background(OffRed, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.MicOff, contentDescription = "Muted", tint = Color.White, modifier = Modifier.size(if (small) 14.dp else 18.dp))
    }
}

/**
 * Who each handle on the call is. A one-to-one call is the conversation's own face; on a group call
 * each person is looked up in the address book, falling back to their handle.
 */
@Composable
private fun rememberFaces(state: CallUiState): (String?) -> CallIdentity {
    val context = LocalContext.current
    val group = state.handles.size > 1 || state.participants.size > 1
    val book by produceState(emptyList<Contact>(), group) {
        if (group) value = runCatching { ContactsRepository(context.applicationContext).loadContacts() }.getOrDefault(emptyList())
    }
    val own = CallIdentity(state.displayName, state.photoUri, state.avatarColor)
    return { handle ->
        if (!group || handle == null) {
            own
        } else {
            val contact = book.firstOrNull { Handles.matchesNumber(handle, it.about) }
            contact?.let { CallIdentity(it.name, it.photoUri, it.color) }
                ?: Handles.display(handle).let { CallIdentity(it, null, colorFor(it)) }
        }
    }
}

// ---------------------------------------------------------------------------
// Audio
// ---------------------------------------------------------------------------

/** An audio call: the screen it came from, frosted, with the name up top and a grid of controls. */
@Composable
private fun AudioCallScreen(state: CallUiState, controls: CallControls) {
    var addingPeople by remember { mutableStateOf(false) }
    FrostedBackground(image = CallBackdrop.image) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // A short screen gets smaller buttons and tighter gaps rather than running off the bottom.
            val compact = maxHeight < 700.dp
            val button = if (compact) 64.dp else 72.dp
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(top = if (compact) 32.dp else 56.dp, bottom = if (compact) 28.dp else 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CallerAvatar(state, 88.dp, pulsing = ringing(state.phase))
                Spacer(Modifier.height(16.dp))
                // The name is the one person's on a one-to-one call, so it wears their mute.
                val remoteMuted = state.phase == CallPhase.CONNECTED && state.participants.singleOrNull()?.muted == true
                Row(Modifier.padding(horizontal = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        state.displayName,
                        color = Color.White,
                        fontSize = 32.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (remoteMuted) {
                        Spacer(Modifier.width(10.dp))
                        MutedGlyph(26.dp)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(statusLine(state), color = Color.White.copy(alpha = 0.7f), fontSize = 17.sp, style = Tabular)
                Spacer(Modifier.weight(1f))
                AnimatedVisibility(
                    visible = state.phase != CallPhase.ENDED,
                    exit = slideOutVertically(settle(IntOffset.VisibilityThreshold)) { it / 4 } + fadeOut(fadeEase()),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            LabeledCallButton(micIcon(state.muted), "mute", micStyle(state.muted), button) { controls.onMute(!state.muted) }
                            LabeledCallButton(cameraIcon(state.cameraOn), "video", cameraStyle(state.cameraOn), button) {
                                controls.onCamera(!state.cameraOn)
                            }
                            LabeledCallButton(Icons.AutoMirrored.Rounded.VolumeUp, "speaker", toggleStyle(state.speaker), button) {
                                controls.onSpeaker(!state.speaker)
                            }
                        }
                        Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            LabeledCallButton(Icons.Rounded.PersonAdd, "add", CallButtonStyle.Glass, button) { addingPeople = true }
                            LabeledCallButton(Icons.AutoMirrored.Rounded.ScreenShare, "share", toggleStyle(state.screenSharing), button) {
                                controls.onScreenShare(!state.screenSharing)
                            }
                        }
                        Spacer(Modifier.height(if (compact) 32.dp else 56.dp))
                        CallButton(Icons.Outlined.CallEnd, "End", CallButtonStyle.End, size = button, onClick = controls.onHangUp)
                    }
                }
            }
        }
    }
    if (addingPeople) AddPeopleSheet(onDismiss = { addingPeople = false }, onAddPeople = controls.onAddPeople)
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
    OptionRow(onClick, label) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

/** One row of a call sheet: something round at the start, then its name. */
@Composable
private fun OptionRow(onClick: () -> Unit, label: String, detail: String? = null, leading: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(16.dp))
        Column {
            Text(label, color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp, maxLines = 1)
        }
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

/** Whether typed text is an address to ring as it is: an email, or something with enough digits to be a number. */
private fun looksLikeAddress(text: String) = '@' in text || text.count(Char::isDigit) >= 3

/**
 * Rings someone else into the call: search the address book by name or number, or type a phone
 * number or email (several, separated by commas) and add it as it is.
 */
@Composable
private fun AddPeopleSheet(onDismiss: () -> Unit, onAddPeople: (List<String>) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val book by produceState(emptyList<Contact>()) {
        value = runCatching { ContactsRepository(context.applicationContext).loadContacts() }.getOrDefault(emptyList())
    }
    val matches = remember(query, book) {
        val digits = query.filter(Char::isDigit)
        book.filter { contact ->
            contact.about != null && (
                query.isBlank() ||
                    contact.name.contains(query.trim(), ignoreCase = true) ||
                    (digits.length >= 2 && contact.about.filter(Char::isDigit).contains(digits))
                )
        }.take(50)
    }
    val typed = query.split(',').map(String::trim).filter(String::isNotEmpty)
    fun add(addresses: List<String>) {
        onDismiss()
        onAddPeople(addresses)
    }

    AppBottomSheet(onDismiss = onDismiss) {
        Text(
            "Add to call",
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        BasicTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 17.sp),
            cursorBrush = SolidColor(Color.White),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (typed.isNotEmpty() && typed.all(::looksLikeAddress)) add(typed) }),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(Color.White.copy(alpha = 0.12f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            decorationBox = { field ->
                Box {
                    if (query.isEmpty()) Text("Name, number or email", color = Color.White.copy(alpha = 0.5f), fontSize = 17.sp)
                    field()
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            if (typed.isNotEmpty() && typed.all(::looksLikeAddress)) {
                item(key = "typed") {
                    CallOption(Icons.Rounded.PersonAdd, "Add ${typed.joinToString(", ")}") { add(typed) }
                }
            }
            items(matches, key = { it.id }) { contact ->
                OptionRow(onClick = { add(listOf(contact.about!!)) }, label = contact.name, detail = contact.about) {
                    Avatar(initials = contact.initials, color = contact.color.toComposeColor(), size = 44.dp, photoUri = contact.photoUri)
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding().height(16.dp))
    }
}

/** The name and status at the top of a screen whose middle is taken by a picture. */
@Composable
private fun CallTitle(state: CallUiState, modifier: Modifier, avatar: Boolean) {
    Column(
        modifier.safeDrawingPadding().padding(top = 20.dp, start = 80.dp, end = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (avatar) {
            CallerAvatar(state, 64.dp, pulsing = ringing(state.phase))
            Spacer(Modifier.height(10.dp))
        }
        Text(
            state.displayName,
            color = Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(statusLine(state), color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp, style = Tabular)
    }
}

/** Who the video call is with, as a glass pill in the top corner: their picture, then their name. */
@Composable
private fun CallerPill(state: CallUiState, onClick: () -> Unit) {
    val (where, glass) = adaptiveGlass(ControlTint)
    Row(
        Modifier
            .safeDrawingPadding()
            .padding(start = ControlsEdge, top = ControlsEdge, end = 96.dp)
            .then(where)
            .frostedFill(RoundedCornerShape(percent = 50), blur = ControlBlur, tint = glass)
            .clickable(onClickLabel = "Message ${state.displayName}", onClick = onClick)
            // Height pinned to the picture, so it sits at the centre of the pill's rounded end:
            // as far from the start edge as from the top.
            .height(PillAvatar + PillInset * 2)
            .padding(start = PillInset, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CallerAvatar(state, PillAvatar)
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
            style = Tabular,
        )
    }
}

@Composable
private fun CallerHeader(state: CallUiState, modifier: Modifier) {
    Column(modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CallerAvatar(state, 112.dp, pulsing = ringing(state.phase))
        Spacer(Modifier.height(20.dp))
        Text(
            state.displayName,
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(statusLine(state), color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp, textAlign = TextAlign.Center, style = Tabular)
    }
}

/** The caller's picture; while [pulsing], rings spread slowly out from it, so a call that is still ringing looks alive. */
@Composable
private fun CallerAvatar(state: CallUiState, size: Dp, pulsing: Boolean = false) {
    Box(if (pulsing) Modifier.pulse() else Modifier) {
        if (state.members.size >= 2) {
            // A group wears what the chat list gives it: its photo, else two of its members' faces.
            GroupAvatar(
                members = state.members,
                fallbackInitials = initials(state.displayName),
                fallbackColor = state.avatarColor?.toComposeColor() ?: NeutralAvatar,
                size = size,
                ringColor = Color.Black.copy(alpha = 0.35f),
                photoUri = state.photoUri,
            )
        } else {
            Avatar(
                initials = initials(state.displayName),
                color = state.avatarColor?.toComposeColor() ?: NeutralAvatar,
                size = size,
                photoUri = state.photoUri,
            )
        }
    }
}

/** Two rings, half a beat apart, spreading out from behind whatever this is on and fading as they go. */
@Composable
private fun Modifier.pulse(): Modifier {
    val beat = rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(PulseMillis, easing = LinearEasing)),
        label = "pulse",
    )
    return drawBehind {
        val radius = size.minDimension / 2
        for (ring in 0 until 2) {
            val t = (beat.value + ring / 2f) % 1f
            drawCircle(Color.White.copy(alpha = 0.22f * (1f - t)), radius = radius * (1f + 0.5f * EaseOutCubic.transform(t)))
        }
    }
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
private fun RemoteVideoView(
    video: RemoteVideo,
    crop: Boolean,
    modifier: Modifier,
    placeholder: @Composable BoxScope.() -> Unit = {},
) {
    VideoTexture(
        modifier = modifier,
        key = video.key,
        onSurface = { CallManager.attachRemoteSurface(video.key, it) },
        transform = { view -> fitTransform(view, video.width, video.height, video.rotation, mirror = false, crop = crop) },
        placeholder = placeholder,
    )
}

/**
 * Your own camera. Turning it round leaves a gap while the other camera starts, so the last frame of
 * the one going away is held over it, blurred, turning over like the card it is on, until the new
 * one draws.
 */
@Composable
private fun LocalPreview(front: Boolean, modifier: Modifier, rounded: Boolean = true) {
    val size = remember(front) { CallManager.localCaptureSize() }
    val textureView = remember { arrayOfNulls<TextureView>(1) }
    var shownFront by remember { mutableStateOf(front) }
    var frozen by remember { mutableStateOf<ImageBitmap?>(null) }
    if (front != shownFront) {
        // Taken here, while composing the flip, because the old view is gone by the time any effect runs.
        // A quarter size is plenty for something about to be blurred.
        frozen = textureView[0]?.takeIf { it.isAvailable && it.width > 3 && it.height > 3 }
            ?.let { runCatching { it.getBitmap(it.width / 4, it.height / 4) }.getOrNull() }
            ?.asImageBitmap()
        shownFront = front
    }
    VideoTexture(
        modifier = if (rounded) modifier.clip(RoundedCornerShape(16.dp)) else modifier,
        key = front,
        bufferSize = size?.let { it.width to it.height },
        onSurface = CallManager::attachLocalPreview,
        // Camera2 already turns the preview upright (and mirrors the front camera) for the device's
        // natural orientation, so only the aspect is left: a landscape sensor shown portrait.
        transform = { view -> size?.let { fitTransform(view, it.height, it.width, 0, mirror = false, crop = true) } },
        onView = { textureView[0] = it },
        placeholder = { frozen?.let { TurningFrame(it) } },
    )
}

/** A frozen frame, blurred, making one half turn about its upright axis. */
@Composable
private fun TurningFrame(frame: ImageBitmap) {
    val turn = remember(frame) { Animatable(0f) }
    LaunchedEffect(frame) { turn.animateTo(180f, settle()) }
    val density = LocalDensity.current.density
    Image(
        frame,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                rotationY = turn.value
                cameraDistance = 12f * density
            }
            .blur(28.dp),
    )
}

/**
 * A TextureView whose surface belongs to [key] alone. The view is rebuilt whenever [key] changes:
 * kept across keys, its surface stays available and never announces itself to the new owner, so
 * the screen share that took over the main slot got no surface while the slot went on showing the
 * camera's last frame.
 *
 * Until its first frame lands it is covered by [placeholder] on the call's background, which then
 * fades away: a camera warming up or a stream waiting on a key frame shows that rather than black.
 */
@Composable
private fun VideoTexture(
    modifier: Modifier,
    key: Any,
    onSurface: (Surface?) -> Unit,
    transform: (TextureView) -> Matrix?,
    bufferSize: Pair<Int, Int>? = null,
    /** Handed each TextureView as it is made, for a caller that needs to read its picture back. */
    onView: (TextureView) -> Unit = {},
    placeholder: @Composable BoxScope.() -> Unit = {},
) = androidx.compose.runtime.key(key) {
    val currentTransform by rememberUpdatedState(transform)
    val holder = remember { arrayOfNulls<Surface>(1) }
    val probe = LocalLumaProbe.current
    var drawing by remember { mutableStateOf(false) }
    val cover by animateFloatAsState(if (drawing) 0f else 1f, fadeEase(), label = "cover")
    DisposableEffect(key) {
        onDispose {
            onSurface(null)
            holder[0]?.release()
            holder[0] = null
        }
    }
    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                TextureView(context).apply {
                    probe?.add(this)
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
                            drawing = false
                            onSurface(null)
                            holder[0]?.release()
                            holder[0] = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                            if (!drawing) drawing = true
                        }
                    }
                }.also(onView)
            },
            onRelease = { view -> probe?.remove(view) },
            update = { view -> if (view.isAvailable) transform(view)?.let(view::setTransform) },
        )
        if (cover > 0f) {
            Box(
                Modifier.fillMaxSize().graphicsLayer { alpha = cover }.background(CallBackground),
                contentAlignment = Alignment.Center,
                content = placeholder,
            )
        }
    }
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
