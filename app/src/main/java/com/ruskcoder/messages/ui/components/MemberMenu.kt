package com.ruskcoder.messages.ui.components

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import com.ruskcoder.messages.data.model.GroupMember
import com.ruskcoder.messages.facetime.CallBackdrop
import com.ruskcoder.messages.facetime.CallManager
import com.ruskcoder.messages.imessage.Handles
import kotlinx.coroutines.launch

/**
 * What tapping someone's face or name in a group conversation can do.
 *
 * A composition local rather than a parameter threaded through the thread, the row and all three
 * bubble styles: the thing that knows how to open a chat or place a call is the screen, and the
 * things that draw a face are four layers down.
 */
class MemberActions(
    val onMessage: (GroupMember) -> Unit,
    val onCall: (GroupMember) -> Unit,
    /** A FaceTime call to just this person; `true` for video. */
    val onFaceTime: (GroupMember, Boolean) -> Unit,
    val onDetails: (GroupMember) -> Unit,
)

val LocalMemberActions = compositionLocalOf<MemberActions?> { null }

/**
 * Hands a phone number to the phone app. Takes a number or a handle; an email address is a handle
 * nobody can ring, which is said rather than silently ignored.
 */
@Composable
fun rememberPhoneDialer(): (handle: String, name: String) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { handle: String, name: String ->
            val number = handle.takeIf { id -> id.any { it.isDigit() } && !id.contains('@') }
            if (number == null) {
                Toast.makeText(context, "No phone number for $name", Toast.LENGTH_SHORT).show()
            } else {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number)))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { Toast.makeText(context, "No phone app to call with", Toast.LENGTH_SHORT).show() }
            }
        }
    }
}

/**
 * Places a FaceTime call to one person, asking for the microphone (and the camera, for video)
 * first — the camera starts capturing as soon as an outgoing video call is placed.
 */
@Composable
fun rememberMemberFaceTime(): (GroupMember, Boolean) -> Unit {
    var pending by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pending?.let { (handle, name, video) -> CallManager.placeCall(listOf(handle), name, video) }
        pending = null
    }
    return remember(permissions) {
        { member: GroupMember, video: Boolean ->
            pending = Triple(Handles.normalize(member.id), member.name, video)
            // The page as it is now, for an audio call's screen to frost the way the app's pages do.
            scope.launch { CallBackdrop.image = ScreenSnapshot.copyOf(view) }
            permissions.launch(
                buildList {
                    add(Manifest.permission.RECORD_AUDIO)
                    if (video) add(Manifest.permission.CAMERA)
                }.toTypedArray(),
            )
        }
    }
}

/**
 * The menu's own rows, shared by a face in the thread and a row on the group's page so the two
 * offer the same things in the same order.
 */
@Composable
fun MemberMenuItems(member: GroupMember, actions: MemberActions, onDismiss: () -> Unit) {
    AppMenuItem(
        text = { Text("Message") },
        trailingIcon = { Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null) },
        onClick = { onDismiss(); actions.onMessage(member) },
    )
    AppMenuItem(
        text = { Text("Call") },
        trailingIcon = { Icon(Icons.Outlined.Call, contentDescription = null) },
        onClick = { onDismiss(); actions.onCall(member) },
    )
    AppMenuItem(
        text = { Text("FaceTime video") },
        trailingIcon = { Icon(Icons.Outlined.Videocam, contentDescription = null) },
        onClick = { onDismiss(); actions.onFaceTime(member, true) },
    )
    AppMenuItem(
        text = { Text("FaceTime audio") },
        trailingIcon = { Icon(Icons.Outlined.Phone, contentDescription = null) },
        onClick = { onDismiss(); actions.onFaceTime(member, false) },
    )
    AppMenuItem(
        text = { Text("Show contact") },
        trailingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
        onClick = { onDismiss(); actions.onDetails(member) },
    )
}

/**
 * Makes [content] — a face or a name — open a menu of what can be done with [member].
 *
 * Inert where nothing provides [LocalMemberActions], such as the appearance preview and the
 * lifted-message overlay, so the same bubble draws everywhere.
 */
@Composable
fun MemberMenuTarget(member: GroupMember, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val actions = LocalMemberActions.current
    if (actions == null) {
        Box(modifier) { content() }
        return
    }
    var open by remember(member.id) { mutableStateOf(false) }
    Box(
        modifier = modifier
            .semantics { onClick(label = "Open menu for ${member.name}") { open = true; true } }
            // On the way down, ahead of the row it sits in: the row answers a tap anywhere by
            // opening the message's time and status, and that is for the message, not for the face
            // or name beside it. Taking the touch here leaves the row nothing to answer.
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    val up = waitForUpOrCancellation(PointerEventPass.Initial)
                    if (up != null) {
                        up.consume()
                        open = true
                    }
                }
            },
    ) {
        content()
        AppDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MemberMenuItems(member = member, actions = actions, onDismiss = { open = false })
        }
    }
}
