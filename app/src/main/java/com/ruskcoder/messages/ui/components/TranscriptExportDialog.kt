package com.ruskcoder.messages.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ruskcoder.messages.data.backup.TranscriptExporter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Asks whether to include media, where to save, then shows the export running.
 *
 * [chatIds] null exports every conversation. One conversation without media saves as a text file;
 * anything else is a zip.
 */
@Composable
fun TranscriptExportDialog(
    exporter: TranscriptExporter,
    chatIds: List<String>?,
    title: String,
    fileStem: String,
    onDismiss: () -> Unit,
) {
    var includeMedia by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    val progress by exporter.progress.collectAsState()
    val zip = includeMedia || chatIds == null || chatIds.size > 1

    LaunchedEffect(Unit) { exporter.dismiss() }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(if (zip) "application/zip" else "text/plain"),
    ) { uri ->
        if (uri != null) {
            started = true
            exporter.start(uri, chatIds, includeMedia)
        }
    }

    fun close() {
        exporter.dismiss()
        onDismiss()
    }

    AppDialog(
        title = title,
        onDismiss = { if (!progress.running) close() },
        content = {
            Column(Modifier.padding(horizontal = 24.dp)) {
                when {
                    !started -> Row(
                        Modifier.fillMaxWidth().clickable { includeMedia = !includeMedia },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Include media", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(checked = includeMedia, onCheckedChange = { includeMedia = it })
                    }
                    progress.running -> {
                        Text(
                            if (progress.chatsTotal > 1) "Exporting ${progress.chatsDone} of ${progress.chatsTotal} chats" else "Exporting…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = DialogMutedInk,
                        )
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp), color = Color.White)
                    }
                    progress.error != null ->
                        Text("Export failed: ${progress.error}", style = MaterialTheme.typography.bodyMedium, color = DialogMutedInk)
                    progress.finishedMessages != null ->
                        Text("Exported ${progress.finishedMessages} messages.", style = MaterialTheme.typography.bodyMedium, color = DialogMutedInk)
                }
            }
        },
        buttons = {
            when {
                !started -> {
                    TextButton(onClick = ::close) { Text("Cancel", color = Color.White) }
                    TextButton(onClick = {
                        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        launcher.launch("$fileStem $stamp.${if (zip) "zip" else "txt"}")
                    }) { Text("Export", color = Color.White) }
                }
                !progress.running -> TextButton(onClick = ::close) { Text("Done", color = Color.White) }
                else -> {}
            }
        },
    )
}
