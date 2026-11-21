package com.ruskcoder.messages.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.ruskcoder.messages.data.model.GroupMember

/**
 * A group's roster. Tapping someone opens the same menu their face does in the conversation, plus
 * taking them out of the group.
 */
@Composable
fun MemberList(
    members: List<GroupMember>,
    actions: MemberActions,
    onAddPeople: () -> Unit,
    onRemove: (GroupMember) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text("Add people") },
            leadingContent = { Icon(Icons.Filled.PersonAdd, contentDescription = null) },
            // The panel this list is inset into *is* the surface. A row that paints its own
            // covers the glass the panel is made of, and the roster ends up looking like a
            // second, opaque card sitting inside the first.
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable(onClick = onAddPeople),
        )
        members.forEach { member ->
            var menuOpen by remember(member.id) { mutableStateOf(false) }
            // The box is what the menu drops from, so it opens under the row that was tapped.
            Box {
                ListItem(
                    headlineContent = { Text(member.name) },
                    supportingContent = member.phone?.let { { Text(it) } },
                    leadingContent = { MemberAvatar(member = member, size = 40.dp) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { menuOpen = true },
                )
                AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    MemberMenuItems(member = member, actions = actions, onDismiss = { menuOpen = false })
                    AppMenuItem(
                        text = { Text("Remove from group") },
                        trailingIcon = { Icon(Icons.Outlined.PersonRemove, contentDescription = null) },
                        colors = AppMenu.destructiveItemColors(),
                        onClick = { menuOpen = false; onRemove(member) },
                    )
                }
            }
        }
    }
}
