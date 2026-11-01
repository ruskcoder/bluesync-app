package com.ruskcoder.messages.ui.components.bubbles

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.MissedVideoCall
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ruskcoder.messages.data.model.BubbleStyle
import com.ruskcoder.messages.data.model.Message
import com.ruskcoder.messages.data.model.textScale
import com.ruskcoder.messages.ui.theme.LocalSettings

/**
 * Rings the conversation back, as FaceTime Video (`true`) or FaceTime Audio (`false`).
 *
 * Provided by the conversation screen, the one place a call can be placed from. Null everywhere
 * else — a peek, the long-press overlay, the settings preview — and there the card is inert.
 */
val LocalCallBack = compositionLocalOf<((video: Boolean) -> Unit)?> { null }

/** The gap a call card keeps above and below itself, the same rhythm as a lone message. */
private val CallGap = 3.dp

/**
 * A FaceTime call in the thread: the card WhatsApp leaves for a call, drawn in whichever bubble
 * style is switched on. Tapping it calls back the same way — video for video, audio for audio.
 */
@Composable
fun CallBubble(call: Message.Call) {
    val callBack = LocalCallBack.current
    val onClick = callBack?.let { { it(call.video) } }
    when (LocalSettings.current.bubbleType) {
        BubbleStyle.WHATSAPP -> WhatsAppCallBubble(call, onClick)
        BubbleStyle.GOOGLE -> GoogleCallBubble(call, onClick)
        BubbleStyle.APPLE -> AppleCallBubble(call, onClick)
    }
}

/** Google's card: the style's large round corner all the way round, a lone message's shape. */
@Composable
private fun GoogleCallBubble(call: Message.Call, onClick: (() -> Unit)?) {
    val colors = useGoogleBubbleColors(call.mine)
    val shape = RoundedCornerShape(19.dp)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = CallGap),
        horizontalArrangement = if (call.mine) Arrangement.End else Arrangement.Start,
    ) {
        CallBubbleContent(
            call = call,
            colors = colors,
            modifier = Modifier
                .bubbleMaxWidth(bubbleWidthFraction(call.mine))
                .clip(shape)
                .bubbleSurface(colors.background, shape)
                .callClickable(onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/**
 * Apple's card: the real iMessage outline with its tail, the same path a message is drawn in.
 *
 * Not clipped to it: the tail hangs below the box, into room kept for it underneath, and a clip
 * would cut it off. The ripple is clipped to the body alone instead.
 */
@Composable
private fun AppleCallBubble(call: Message.Call, onClick: (() -> Unit)?) {
    val colors = useAppleBubbleColors(call.mine)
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
                .bubbleMaxWidth(bubbleWidthFraction(call.mine))
                .bubbleSurface(colors.background, shape)
                .clip(RoundedCornerShape(maxRadius))
                .callClickable(onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** The inside of every style's card: what kind of call, how it went, and when. */
@Composable
internal fun CallBubbleContent(call: Message.Call, colors: BubbleColors, modifier: Modifier = Modifier) {
    val accent = if (call.missed) MaterialTheme.colorScheme.error else colors.text
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Box(
            modifier = Modifier.size(40.dp).background(colors.text.copy(alpha = 0.12f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(callIcon(call), contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f, fill = false).padding(horizontal = 12.dp)) {
            Text(call.title, color = colors.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(call.detail, color = colors.meta, fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(top = 1.dp))
        }
        Text(call.time, color = colors.meta, fontSize = 11.sp, modifier = Modifier.align(Alignment.Bottom))
    }
}

/** A camera for a video call, a handset with its direction for an audio one. */
internal fun callIcon(call: Message.Call) = when {
    call.video && call.missed -> Icons.Filled.MissedVideoCall
    call.video -> Icons.Filled.Videocam
    call.missed -> Icons.AutoMirrored.Filled.CallMissed
    call.mine -> Icons.AutoMirrored.Filled.CallMade
    else -> Icons.AutoMirrored.Filled.CallReceived
}

/** Clickable only where there is somewhere to call from, so a peek's card doesn't ripple at nothing. */
internal fun Modifier.callClickable(onClick: (() -> Unit)?): Modifier =
    if (onClick == null) this else clickable(onClick = onClick)
