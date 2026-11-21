package com.ruskcoder.messages.ui.screens.chatlist

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ruskcoder.messages.data.model.Chat
import com.ruskcoder.messages.data.model.ThemeMode
import com.ruskcoder.messages.ui.components.ChatAvatar
import com.ruskcoder.messages.ui.components.activeBubbleColors
import com.ruskcoder.messages.ui.theme.ChatThemeProvider
import com.ruskcoder.messages.ui.theme.LocalSettings

/** The most faces a row of the pinned grid holds; a shorter row is centred under the full ones. */
private const val PinnedColumns = 3

private val PinnedAvatarSize = 76.dp

/** Room above a face for its last-message bubble: two short lines and the bubble's tail. */
private val BubbleArea = 48.dp

/** How far a bubble comes down over the top of the face it belongs to. */
private val BubbleOverlap = 16.dp

/** Narrow on purpose, so a preview wraps to a second line and is cut there rather than spreading. */
private val BubbleMaxWidth = 104.dp

/** One cell, top to bottom: the bubble's room, the face under it, the gap, the name, and padding. */
private val PinnedCellHeight = BubbleArea - BubbleOverlap + PinnedAvatarSize + 6.dp + 20.dp + 12.dp

/** How tiles travel between cells — soft enough to read as the grid settling, not snapping. */
private val MoveSpring = spring<Dp>(
    dampingRatio = Spring.DampingRatioLowBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

/**
 * One tile's place in the grid: its row, its column, and how many share that row (which is what
 * centres it). Kept after the chat is unpinned so it can shrink away from where it was.
 */
private data class PinnedTile(val chat: Chat, val row: Int, val col: Int, val rowSize: Int, val leaving: Boolean)

/**
 * Pinned conversations as big faces across the top of the list, up to three to a row and each row
 * centred, with the last thing said in a little bubble over each face.
 *
 * Every tile is placed by hand rather than by a flow layout, so that a change in order — a new pin,
 * one taken off, a conversation jumping ahead on a new message — slides each face from its old spot
 * to its new one instead of jumping. A new pin grows in from nothing; an unpinned one shrinks away
 * from where it stood while the rest close the gap.
 */
@Composable
fun PinnedGrid(
    pinned: List<Chat>,
    containerColor: Color,
    onOpen: (Chat) -> Unit,
    onLongClick: (Chat) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Everything on screen, including what is on its way out. A plain map, not state: it is only
    // ever rewritten inside the `remember` below, which `pinned` and [settledOut] already drive.
    val retained = remember { LinkedHashMap<String, PinnedTile>() }
    var settledOut by remember { mutableIntStateOf(0) }
    val tiles = remember(pinned, settledOut) {
        val ids = pinned.mapTo(HashSet()) { it.id }
        retained.entries.forEach { entry ->
            if (entry.key !in ids) entry.setValue(entry.value.copy(leaving = true))
        }
        pinned.forEachIndexed { index, chat ->
            val row = index / PinnedColumns
            val rowSize = minOf(PinnedColumns, pinned.size - row * PinnedColumns)
            retained[chat.id] = PinnedTile(chat, row, index % PinnedColumns, rowSize, leaving = false)
        }
        retained.values.toList()
    }
    // Faces already pinned when the list first draws are simply there; only later changes animate.
    var firstFrame by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { firstFrame = false }

    val rows = (pinned.size + PinnedColumns - 1) / PinnedColumns
    val height by animateDpAsState(PinnedCellHeight * rows, MoveSpring, label = "pinned-height")

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor)
            .padding(horizontal = 12.dp)
            .height(height),
    ) {
        val cellWidth = maxWidth / PinnedColumns
        tiles.forEach { tile ->
            key(tile.chat.id) {
                val rowStart = (maxWidth - cellWidth * tile.rowSize) / 2
                val x by animateDpAsState(rowStart + cellWidth * tile.col, MoveSpring, label = "pinned-x")
                val y by animateDpAsState(PinnedCellHeight * tile.row, MoveSpring, label = "pinned-y")
                val presence = remember { Animatable(if (firstFrame) 1f else 0f) }
                LaunchedEffect(tile.leaving) {
                    presence.animateTo(
                        if (tile.leaving) 0f else 1f,
                        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    )
                    if (tile.leaving) {
                        retained.remove(tile.chat.id)
                        settledOut++
                    }
                }
                PinnedCell(
                    chat = tile.chat,
                    onClick = { onOpen(tile.chat) },
                    onLongClick = { onLongClick(tile.chat) },
                    ringColor = containerColor,
                    modifier = Modifier
                        .offset(x = x, y = y)
                        .width(cellWidth)
                        .graphicsLayer {
                            val p = presence.value.coerceAtLeast(0f)
                            scaleX = 0.4f + 0.6f * p
                            scaleY = 0.4f + 0.6f * p
                            alpha = p.coerceAtMost(1f)
                        },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinnedCell(
    chat: Chat,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    ringColor: Color,
    modifier: Modifier = Modifier,
) {
    val unread = chat.unread > 0
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(bottom = 6.dp),
    ) {
        // The face sits at the bottom of this box and the bubble at the top, drawn after it so the
        // bubble's lower edge lies over the top of the face.
        Box(modifier = Modifier.fillMaxWidth().height(BubbleArea - BubbleOverlap + PinnedAvatarSize)) {
            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                ChatAvatar(chat = chat, size = PinnedAvatarSize, ringColor = ringColor)
                if (unread) UnreadBadge(chat.unread, Modifier.align(Alignment.TopEnd))
            }
            if (chat.last != null && chat.preview.isNotBlank()) {
                Box(
                    modifier = Modifier.align(Alignment.TopCenter).height(BubbleArea),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    LastMessageBubble(chat)
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            // A first name fits under a face; a group's name or a bare number is kept whole.
            chat.name.let { if (chat.group || it.none(Char::isLetter)) it else it.substringBefore(' ') },
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
            color = if (unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }
}

/**
 * The last thing said, in the colours the conversation itself would draw it in: your own in the
 * chat's sent-bubble colour, theirs in its received grey — so the grid says who spoke last without
 * a word about it.
 */
@Composable
private fun LastMessageBubble(chat: Chat) {
    val last = chat.last ?: return
    val mine = last.mine
    val settings = LocalSettings.current
    ChatThemeProvider(themeKey = chat.theme, darkTheme = settings.mode == ThemeMode.DARK, hue = chat.themeHue) {
        val colors = activeBubbleColors(mine)
        // In a group, theirs says whose it was; your own colour already says it was you.
        val sender = if (!mine && chat.group && last.kind != "system") {
            last.senderName?.substringBefore(' ')?.let { "$it: " }.orEmpty()
        } else {
            ""
        }
        Box {
            Text(
                sender + chat.preview,
                color = colors.text,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .widthIn(max = BubbleMaxWidth)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.background)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
            )
            // The tail: a small dot just under the bubble, the way a thought trails off a face.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 10.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(colors.background),
            )
        }
    }
}

@Composable
private fun UnreadBadge(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 22.dp)
            .height(22.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondary)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            count.toString(),
            color = MaterialTheme.colorScheme.onSecondary,
            fontSize = 12.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
