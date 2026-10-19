package com.ruskcoder.messages.facetime

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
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
private val NeutralAvatar = Color(0xFF8E8E93)

/** The floating picture: its size, how far it keeps from the edges, and how round it is. */
private val FloatWidth = 112.dp
private val FloatHeight = 168.dp
private val FloatMargin = 16.dp
private val FloatRadius = 18.dp

/** The seam between people in a group call's grid. */
private val GridGap = 2.dp

/** Room the floating picture leaves for the controls while they are showing. */
private val TopControlsRoom = 200.dp
private val BottomControlsRoom = 96.dp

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
    /** Whether the camera may be opened; every local preview waits on it. */
    cameraAllowed: Boolean,
    /** Shrunk to the system's floating window: the picture only, no controls. */
    pip: Boolean = false,
) {
    val controls = CallControls(state, onHangUp, onMute, onCamera, onFlip, onSpeaker, onScreenShare, onAddPeople)
    val video = state.videoCall || state.cameraOn || state.remoteVideo.isNotEmpty()
    when {
        state.phase == CallPhase.RINGING_IN -> RingingScreen(state, cameraAllowed, onAccept, onDecline, onMute, onCamera)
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
)

// ---------------------------------------------------------------------------
// The one button
// ---------------------------------------------------------------------------

private enum class CallButtonStyle {
    /** The resting look: frosted glass under a faint white film, white glyph. */
    Glass,
    /** Something switched on: solid white, black glyph. */
    On,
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
    onClick: () -> Unit,
) {
    val (tint, glyph) = when (style) {
        CallButtonStyle.Glass -> ControlTint to Color.White
        CallButtonStyle.On -> Color.White to Color.Black
        CallButtonStyle.Off -> ControlTint to OffRed
        CallButtonStyle.End -> EndRed.copy(alpha = 0.85f) to Color.White
        CallButtonStyle.Accept -> AcceptGreen.copy(alpha = 0.85f) to Color.White
    }
    Box(
        Modifier.size(size).frostedFill(CircleShape, blur = ControlBlur, tint = tint).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = glyph, modifier = Modifier.size(size * 0.45f))
    }
}

/** [CallButton] with its name under it, for the layouts that spell their buttons out. */
@Composable
private fun LabeledCallButton(icon: ImageVector, label: String, style: CallButtonStyle, size: Dp = 72.dp, onClick: () -> Unit) {
    Column(Modifier.width(size + 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        CallButton(icon, label, style, size, onClick)
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

private fun micStyle(muted: Boolean) = if (muted) CallButtonStyle.Off else CallButtonStyle.On
private fun micIcon(muted: Boolean) = if (muted) Icons.Rounded.MicOff else Icons.Rounded.Mic
private fun cameraStyle(on: Boolean) = if (on) CallButtonStyle.On else CallButtonStyle.Off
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
    TopStart(true, true), TopEnd(true, false), BottomStart(false, true), BottomEnd(false, false),
}

/**
 * A video call. One picture fills the screen — the far end once they are on (everyone in a grid, on
 * a group call), your own camera until then — and the other floats in a corner: drag it anywhere and it settles into the nearest corner,
 * tap it and the two trade places. Tapping anywhere else sends the controls off to their edges.
 *
 * Both pictures stay in the same place in the composition for the whole call, and only their frame
 * animates between full screen and floating. A TextureView that is rebuilt hands the camera a new
 * surface, and the camera has to set up a fresh session to draw on it — a visible blank.
 */
@Composable
private fun VideoCallScreen(state: CallUiState, cameraAllowed: Boolean, controls: CallControls, pip: Boolean) {
    val connected = state.phase == CallPhase.CONNECTED
    // A shared screen leads; everyone else keeps the order they arrived in.
    val remotes = if (!connected) emptyList() else state.remoteVideo.sortedBy { it.key.source != VideoSource.SCREEN }
    val selfShown = state.cameraOn && cameraAllowed
    val both = remotes.isNotEmpty() && selfShown
    var selfBig by remember { mutableStateOf(false) }
    // In the system's floating window only the big picture is shown, so nothing floats in it.
    val selfFloats = both && !selfBig
    val remoteFloats = both && selfBig
    val pictureShown = remotes.isNotEmpty() || selfShown

    var controlsWanted by remember { mutableStateOf(true) }
    val controlsShown = (controlsWanted || !pictureShown) && !pip && state.phase != CallPhase.ENDED

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val safe = WindowInsets.safeDrawing
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val floatW: Float
        val floatH: Float
        val margin: Float
        val topEdge: Float
        val bottomEdge: Float
        val startEdge: Float
        val endEdge: Float
        with(density) {
            floatW = FloatWidth.toPx()
            floatH = FloatHeight.toPx()
            margin = FloatMargin.toPx()
            topEdge = safe.getTop(this) + if (controlsShown) TopControlsRoom.toPx() else margin
            bottomEdge = safe.getBottom(this) + if (controlsShown) BottomControlsRoom.toPx() else margin
            startEdge = safe.getLeft(this, direction) + margin
            endEdge = safe.getRight(this, direction) + margin
        }
        fun cornerOffset(corner: Corner): Offset {
            val left = if (corner.start == (direction == LayoutDirection.Ltr)) startEdge else width - endEdge - floatW
            return Offset(left, if (corner.top) topEdge else height - bottomEdge - floatH)
        }

        var corner by remember { mutableStateOf(Corner.BottomEnd) }
        var dragging by remember { mutableStateOf(false) }
        val position = remember { Animatable(cornerOffset(corner), Offset.VectorConverter) }
        val scope = rememberCoroutineScope()
        val target = cornerOffset(corner)
        // Follows its corner as the controls come and go, rather than sitting under them.
        LaunchedEffect(target) { if (!dragging) position.animateTo(target, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)) }
        val cornerAt by rememberUpdatedState { c: Corner -> cornerOffset(c) }
        val nearest by rememberUpdatedState { at: Offset ->
            val top = at.y + floatH / 2 < height / 2
            val left = at.x + floatW / 2 < width / 2
            val start = left == (direction == LayoutDirection.Ltr)
            Corner.entries.first { it.top == top && it.start == start }
        }

        val floating = Modifier
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = {
                        dragging = false
                        corner = nearest(position.value)
                        scope.launch { position.animateTo(cornerAt(corner), spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow)) }
                    },
                    onDragCancel = { dragging = false },
                ) { change, delta ->
                    change.consume()
                    scope.launch { position.snapTo(position.value + delta) }
                }
            }
            .pointerInput(Unit) { detectTapGestures { selfBig = !selfBig } }

        /** The frame of a picture, sliding between full screen (0) and floating (1). */
        @Composable
        fun Modifier.tile(floats: Boolean): Modifier {
            val f by animateFloatAsState(if (floats) 1f else 0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow), label = "tile")
            val x = lerp(0f, position.value.x, f)
            val y = lerp(0f, position.value.y, f)
            val w = lerp(width, floatW, f)
            val h = lerp(height, floatH, f)
            return this
                .zIndex(if (floats) 1f else 0f)
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                .clip(RoundedCornerShape(FloatRadius * f))
                .then(if (floats) floating else Modifier)
        }

        GlassStage(
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = pictureShown && !pip,
            ) { controlsWanted = !controlsWanted },
            picture = {
                // Keyed, so each picture keeps its own TextureView however the other comes and goes.
                key("remote") {
                    if (remotes.isNotEmpty() && !(pip && remoteFloats)) {
                        Box(Modifier.tile(remoteFloats)) {
                            RemoteGrid(remotes, portrait = height >= width, floats = remoteFloats)
                        }
                    }
                }
                key("self") {
                    if (selfShown && !(pip && selfFloats)) {
                        Box(Modifier.tile(selfFloats)) {
                            LocalPreview(front = state.frontCamera, rounded = false, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
            },
        ) {
            if (!pictureShown && !pip) CallerHeader(state, Modifier.align(Alignment.Center))

            AnimatedVisibility(
                visible = controlsShown && pictureShown,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
            ) {
                CallTitle(state, Modifier, avatar = false)
            }

            AnimatedVisibility(
                visible = controlsShown,
                modifier = Modifier.align(Alignment.TopEnd),
                enter = slideInHorizontally { it } + fadeIn(),
                exit = slideOutHorizontally { it } + fadeOut(),
            ) {
                Column(
                    Modifier.safeDrawingPadding().padding(top = 16.dp, end = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AddPersonButton(controls.onAddPeople, size = 48.dp)
                    if (state.cameraOn) CallButton(Icons.Rounded.Cameraswitch, "Flip camera", CallButtonStyle.Glass, 48.dp, controls.onFlip)
                    ScreenShareButton(state, controls.onScreenShare, size = 48.dp)
                }
            }

            AnimatedVisibility(
                visible = controlsShown,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                Row(
                    Modifier.fillMaxWidth().safeDrawingPadding().padding(bottom = 24.dp, start = 24.dp, end = 24.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    CallButton(cameraIcon(state.cameraOn), "Camera", cameraStyle(state.cameraOn)) { controls.onCamera(!state.cameraOn) }
                    CallButton(micIcon(state.muted), "Mute", micStyle(state.muted)) { controls.onMute(!state.muted) }
                    CallButton(Icons.AutoMirrored.Rounded.VolumeUp, "Speaker", toggleStyle(state.speaker)) { controls.onSpeaker(!state.speaker) }
                    CallButton(Icons.Rounded.CallEnd, "End", CallButtonStyle.End, onClick = controls.onHangUp)
                }
            }
        }
    }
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

/** Rings someone else into the call, by phone number or email. */
@Composable
private fun AddPersonButton(onAddPeople: (List<String>) -> Unit, size: Dp) {
    var asking by remember { mutableStateOf(false) }
    CallButton(Icons.Rounded.PersonAdd, "Add person", CallButtonStyle.Glass, size) { asking = true }
    if (!asking) return
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { asking = false },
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
                    asking = false
                    onAddPeople(text.split(',').map(String::trim).filter(String::isNotEmpty))
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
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
