package com.ruskcoder.messages.ui.screens.calls

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.automirrored.outlined.CallReceived
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ruskcoder.messages.data.model.Chat
import com.ruskcoder.messages.data.model.Message
import com.ruskcoder.messages.data.repository.CallEntry
import com.ruskcoder.messages.data.repository.ChatRepository
import com.ruskcoder.messages.facetime.CallManager
import com.ruskcoder.messages.imessage.Handles
import com.ruskcoder.messages.ui.components.ChatAvatar
import com.ruskcoder.messages.ui.components.FrostedPage
import com.ruskcoder.messages.util.formatChatTime

/** Calls in a row that read as one line of the log, the way a phone's recents fold them. */
private data class CallGroup(val chatId: String, val first: Message.Call, val count: Int)

/**
 * Every FaceTime call, newest first — the app's recents.
 *
 * A row opens its conversation; the button at its end rings back, video for a video call and audio
 * for an audio one. Back-to-back calls with the same person, of the same kind and going the same
 * way, fold into one row with a count, so ten tries at someone who isn't picking up is one line.
 */
@Composable
fun CallsScreen(
    chatRepository: ChatRepository,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
) {
    val calls by remember { chatRepository.callsFlow() }.collectAsStateWithLifecycle(emptyList())
    val chats by chatRepository.chats.collectAsStateWithLifecycle()
    val chatsById = remember(chats) { chats.associateBy { it.id } }
    var missedOnly by rememberSaveable { mutableStateOf(false) }
    val groups = remember(calls, missedOnly) { fold(if (missedOnly) calls.filter { it.call.missed } else calls) }

    var pending by remember { mutableStateOf<Pair<Chat, Boolean>?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pending?.let { (chat, video) -> CallManager.placeCall(handlesOf(chat), chat.name, video) }
        pending = null
    }
    val callBack = { chat: Chat, video: Boolean ->
        pending = chat to video
        permissions.launch(
            buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (video) add(Manifest.permission.CAMERA)
            }.toTypedArray(),
        )
    }

    FrostedPage(
        title = { Text("Calls", fontWeight = FontWeight.SemiBold, fontSize = 20.sp) },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp),
        ) {
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    FilterChip(selected = !missedOnly, onClick = { missedOnly = false }, label = { Text("All") })
                    FilterChip(selected = missedOnly, onClick = { missedOnly = true }, label = { Text("Missed") })
                }
            }
            if (groups.isEmpty()) {
                item {
                    Text(
                        if (missedOnly) "No missed calls" else "No FaceTime calls yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    )
                }
            }
            items(groups, key = { it.first.id }) { group ->
                val chat = chatsById[group.chatId] ?: return@items
                CallRow(
                    chat = chat,
                    group = group,
                    onOpen = { onOpenChat(chat.id) },
                    onCall = { callBack(chat, group.first.video) },
                )
            }
        }
    }
}

@Composable
private fun CallRow(chat: Chat, group: CallGroup, onOpen: () -> Unit, onCall: () -> Unit) {
    val call = group.first
    val kind = if (call.video) "FaceTime Video" else "FaceTime Audio"
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            ChatAvatar(chat = chat, size = 48.dp)
            Column(modifier = Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    chat.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    // A missed call is the one asking for something, and the list says so in red.
                    color = if (call.missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (call.mine) Icons.AutoMirrored.Outlined.CallMade else Icons.AutoMirrored.Outlined.CallReceived,
                        contentDescription = if (call.mine) "Outgoing" else "Incoming",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        if (group.count > 1) "$kind (${group.count})" else kind,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
            Text(
                formatChatTime(call.createdAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(onClick = onCall) {
                Icon(
                    if (call.video) Icons.Outlined.Videocam else Icons.Outlined.Call,
                    contentDescription = if (call.video) "FaceTime Video" else "FaceTime Audio",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Box(modifier = Modifier.padding(start = 78.dp)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        }
    }
}

/** Folds runs of the same person, kind, direction and outcome into one row, newest call first. */
private fun fold(entries: List<CallEntry>): List<CallGroup> {
    val groups = mutableListOf<CallGroup>()
    for (entry in entries) {
        val last = groups.lastOrNull()
        val call = entry.call
        if (last != null && last.chatId == entry.chatId && last.first.video == call.video &&
            last.first.mine == call.mine && last.first.missed == call.missed
        ) {
            groups[groups.lastIndex] = last.copy(count = last.count + 1)
        } else {
            groups += CallGroup(entry.chatId, call, 1)
        }
    }
    return groups
}

/** Who to ring for a conversation: a group's members, or the one person a one-to-one is with. */
private fun handlesOf(chat: Chat): List<String> =
    if (chat.group) chat.members.map { Handles.normalize(it.id) } else listOf(Handles.normalize(chat.id))
