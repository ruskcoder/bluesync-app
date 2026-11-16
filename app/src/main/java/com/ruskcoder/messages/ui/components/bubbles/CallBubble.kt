package com.ruskcoder.messages.ui.components.bubbles

import com.ruskcoder.messages.ui.components.wallpaperGlass

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallMissed
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.outlined.MissedVideoCall
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ruskcoder.messages.data.model.BubbleStyle
import com.ruskcoder.messages.data.model.Message
import com.ruskcoder.messages.data.model.textScale
import com.ruskcoder.messages.ui.components.LocalRevealShift
import com.ruskcoder.messages.ui.theme.LocalSettings

/** The gap a call card keeps above and below itself, the same rhythm as a lone message. */
private val CallGap = 3.dp

/** The room above and below a call card's two lines. */
internal val CallPaddingVertical = 6.dp

/** What a missed call used to say under its title, when tapping the card rang back. Still in old rows. */
private const val OldCallBackPrompt = "Tap to call back"

/**
 * A FaceTime call in the thread: the card WhatsApp leaves for a call, drawn in whichever bubble
 * style is switched on. A record and nothing more — the only thing it answers is the long press
 * that deletes it. It still travels with the time column, and goes invisible while that press has
 * it lifted into the overlay ([bubbleHidden]), which measures it off [onBubbleLayout].
 */
@Composable
fun CallBubble(
    call: Message.Call,
    bubbleHidden: Boolean = false,
    onBubbleLayout: ((LayoutCoordinates) -> Unit)? = null,
) {
    Box(modifier = Modifier.graphicsLayer { alpha = if (bubbleHidden) 0f else 1f }) {
        when (LocalSettings.current.bubbleType) {
            BubbleStyle.WHATSAPP -> WhatsAppCallBubble(call, onBubbleLayout)
            BubbleStyle.GOOGLE -> GoogleCallBubble(call, onBubbleLayout)
            BubbleStyle.APPLE -> AppleCallBubble(call, onBubbleLayout)
        }
    }
}

/** Google's card: the style's large round corner all the way round, a lone message's shape. */
@Composable
private fun GoogleCallBubble(call: Message.Call, onBubbleLayout: ((LayoutCoordinates) -> Unit)?) {
    val colors = useGoogleBubbleColors(call.mine)
    val revealShift = LocalRevealShift.current
    val shape = RoundedCornerShape(19.dp)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = CallGap),
        horizontalArrangement = if (call.mine) Arrangement.End else Arrangement.Start,
    ) {
        CallBubbleContent(
            call = call,
            colors = colors,
            modifier = Modifier
                // First in the chain, before anything that draws — see [RevealShift].
                .graphicsLayer { translationX = revealShift.of(call.mine) }
                .bubbleMaxWidth(bubbleWidthFraction(call.mine))
                .clip(shape)
                .bubbleSurface(colors.background, shape)
                .onGloballyPositioned { onBubbleLayout?.invoke(it) }
                .padding(horizontal = 12.dp, vertical = CallPaddingVertical),
        )
    }
}

/**
 * Apple's card: the real iMessage outline with its tail, the same path a message is drawn in.
 *
 * Not clipped to it: the tail hangs below the box, into room kept for it underneath, and a clip
 * would cut it off.
 */
@Composable
private fun AppleCallBubble(call: Message.Call, onBubbleLayout: ((LayoutCoordinates) -> Unit)?) {
    val colors = useAppleBubbleColors(call.mine)
    val onPhoto = com.ruskcoder.messages.ui.components.LocalPhotoWallpaper.current
    val glassFill = useAppleGlassFill(call.mine)
    val revealShift = LocalRevealShift.current
    val maxRadius = appleMaxRadius(LocalSettings.current.textScale())
    val shape = AppleBubbleShape(isFromMe = call.mine, showTail = true, maxRadius = maxRadius)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = BubbleRowInset)
            .padding(top = CallGap, bottom = CallGap + maxRadius * TAIL_OVERFLOW_RATIO),
        horizontalArrangement = if (call.mine) Arrangement.End else Arrangement.Start,
    ) {
        CallBubbleContent(
            call = call,
            colors = colors,
            modifier = Modifier
                // First in the chain, before anything that draws — see [RevealShift].
                .graphicsLayer { translationX = revealShift.of(call.mine) }
                .bubbleMaxWidth(bubbleWidthFraction(call.mine))
                .then(
                    if (onPhoto) {
                        Modifier.wallpaperGlass(glassFill, shape, shade = useAppleGlassShade(call.mine))
                    } else {
                        Modifier.bubbleSurface(colors.background, shape)
                    },
                )
                .onGloballyPositioned { onBubbleLayout?.invoke(it) }
                .padding(horizontal = 12.dp, vertical = CallPaddingVertical),
        )
    }
}

/** The inside of every style's card: what kind of call, then how it went and when, on one line. */
@Composable
internal fun CallBubbleContent(call: Message.Call, colors: BubbleColors, modifier: Modifier = Modifier) {
    val accent = if (call.missed) MaterialTheme.colorScheme.error else colors.text
    val outcome = call.detail.takeUnless { it == OldCallBackPrompt }.orEmpty()
    val meta = if (outcome.isBlank()) call.time else "$outcome · ${call.time}"
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Icon(callIcon(call), contentDescription = null, tint = accent, modifier = Modifier.size(28.dp))
        Column(modifier = Modifier.weight(1f, fill = false).padding(start = 10.dp, end = 2.dp)) {
            Text(call.title, color = colors.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, color = colors.meta, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1)
        }
    }
}

/** A camera for a video call, a handset with its direction for an audio one. */
internal fun callIcon(call: Message.Call) = when {
    call.video && call.missed -> Icons.Outlined.MissedVideoCall
    call.video -> Icons.Outlined.Videocam
    call.missed -> Icons.AutoMirrored.Outlined.CallMissed
    call.mine -> Icons.AutoMirrored.Outlined.CallMade
    else -> Icons.AutoMirrored.Outlined.CallReceived
}
