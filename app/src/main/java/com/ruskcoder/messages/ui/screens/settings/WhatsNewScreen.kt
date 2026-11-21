package com.ruskcoder.messages.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ruskcoder.messages.data.datastore.SettingsRepository
import com.ruskcoder.messages.data.whatsnew.WhatsNew
import com.ruskcoder.messages.data.whatsnew.WhatsNewEntry
import com.ruskcoder.messages.ui.components.FrostedSection
import com.ruskcoder.messages.ui.components.settings.SettingsGroup
import com.ruskcoder.messages.ui.components.settings.SettingsPage

/** Every release, newest first, each on its own card with a short summary of what changed. */
@Composable
fun WhatsNewScreen(
    settingsRepository: SettingsRepository,
    onBack: () -> Unit,
    onOpenEntry: (WhatsNewEntry) -> Unit,
) {
    val context = LocalContext.current
    val entries = remember { WhatsNew.entries(context) }

    // Opening the list is what clears the dot: everything on it has now been seen.
    LaunchedEffect(entries) {
        val newest = entries.firstOrNull()?.key ?: return@LaunchedEffect
        settingsRepository.update { if (it.whatsNewSeen == newest) it else it.copy(whatsNewSeen = newest) }
    }

    SettingsPage(title = "What's New", onBack = onBack) {
        if (entries.isEmpty()) {
            Text(
                "Nothing here yet",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
            )
        }
        entries.forEach { entry ->
            FrostedSection(modifier = Modifier.padding(bottom = 12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenEntry(entry) }
                        .padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 14.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        EntryHeader(entry)
                        Text(
                            entry.summary(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/** One release in full: every area and every change in it. */
@Composable
fun WhatsNewDetailScreen(entryKey: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val entry = remember(entryKey) { WhatsNew.entries(context).find { it.key == entryKey } }

    SettingsPage(title = entry?.let { "Version ${it.version}" } ?: "What's New", onBack = onBack) {
        if (entry == null) return@SettingsPage
        Text(
            entry.displayDate,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 16.dp),
        )
        entry.changes.forEach { (area, items) ->
            SettingsGroup(title = area) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items.forEach { item ->
                        Row {
                            Text("•", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(end = 10.dp))
                            Text(item, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryHeader(entry: WhatsNewEntry) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Version ${entry.version}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            entry.displayDate,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "FaceTime: a, b · Chats: c" — cut short by the row's line limit. */
private fun WhatsNewEntry.summary(): String =
    changes.entries.joinToString(" · ") { (area, items) -> "$area: ${items.joinToString(", ")}" }
