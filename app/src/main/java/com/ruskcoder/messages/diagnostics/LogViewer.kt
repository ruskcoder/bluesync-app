package com.ruskcoder.messages.diagnostics

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lines worth reading when a call misbehaves: the call stack on both sides of the FFI. */
/** Matched against the tag only: file paths in messages (the build folder is named after FaceTime) would match everything. */
private val CALL_TAG = Regex(
    "facetime|avconference|ids::link|ids::identity_manager|quinn|h3|rustls|" +
        "CallManager|CallTelecom|CallService|CallAudio|RustCallTransport|VideoEncoder|VideoDecoder|CameraCapture|ScreenCapture",
    RegexOption.IGNORE_CASE,
)

/** rustpush's lock tracing: one line per lock taken, and nothing a reader needs. */
private fun String.isLockTrace(): Boolean = tag() == "rustpush::util"

/** How much text a share carries: two bytes a character, well under binder's 1 MB limit. */
private const val SHARE_CHARS = 150_000

/** How many lines to keep on screen; logcat for a busy session runs to tens of thousands. */
private const val MAX_LINES = 4000

/**
 * The app's own logcat, readable on the phone.
 *
 * Covers the Rust core as well as Kotlin: the core logs to logcat at debug level. Shared copies go
 * through [LogRedactor] first, the same as an export, so handles and addresses do not leave as-is.
 */
@Composable
fun LogViewerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf<String?>(null) }
    var callsOnly by remember { mutableStateOf(true) }
    var errorsOnly by remember { mutableStateOf(false) }
    var reloads by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(reloads) { raw = LogExport.currentLogcat() }

    /** Everything the filters let through; the screen shows the newest part, Save writes it all. */
    val matching = remember(raw, callsOnly, errorsOnly) {
        raw?.lineSequence()
            ?.filter { it.isNotBlank() }
            ?.filter { !it.isLockTrace() }
            ?.filter { !callsOnly || CALL_TAG.containsMatchIn(it.tag().orEmpty()) || it.level() == 'E' }
            ?.filter { !errorsOnly || it.level() == 'E' || it.level() == 'W' }
            ?.toList()
            .orEmpty()
    }
    val lines = remember(matching) { matching.takeLast(MAX_LINES) }

    // Written through the storage picker rather than shared, so there is no size limit and the file
    // can go straight into Drive.
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val text = LogRedactor.redact(matching.joinToString("\n"), LogRedactor.Secrets()).text
                    context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use { it.write(text) }
                        ?: error("could not open the file")
                }
            }
            Toast.makeText(context, if (result.isSuccess) "Logs saved" else "Could not save logs", Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
                Text("Logs", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { reloads++ }) { Icon(Icons.Rounded.Refresh, contentDescription = "Refresh") }
                IconButton(onClick = { save.launch(LogExport.defaultFileName()) }) {
                    Icon(Icons.Rounded.Save, contentDescription = "Save")
                }
                IconButton(onClick = {
                    scope.launch {
                        // An intent extra crosses binder, which refuses anything near 1 MB; keep the newest part.
                        val joined = lines.joinToString("\n")
                        val tail = if (joined.length > SHARE_CHARS) {
                            "…older lines omitted…\n" + joined.takeLast(SHARE_CHARS).substringAfter('\n')
                        } else {
                            joined
                        }
                        val text = LogRedactor.redact(tail, LogRedactor.Secrets()).text
                        val share = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Messages logs")
                            .putExtra(Intent.EXTRA_TEXT, text)
                        runCatching { context.startActivity(Intent.createChooser(share, "Share logs")) }
                    }
                }) { Icon(Icons.Rounded.Share, contentDescription = "Share") }
            }
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = callsOnly, onClick = { callsOnly = !callsOnly }, label = { Text("FaceTime") })
                FilterChip(selected = errorsOnly, onClick = { errorsOnly = !errorsOnly }, label = { Text("Warnings & errors") })
            }
            when {
                raw == null -> Text("Reading logs…", Modifier.padding(16.dp))
                lines.isEmpty() -> Text("Nothing logged that matches.", Modifier.padding(16.dp))
                else -> SelectionContainer(Modifier.weight(1f)) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                        items(lines) { line ->
                            Text(
                                line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                color = line.color(MaterialTheme.colorScheme.onSurface),
                                modifier = Modifier.padding(vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The tag of a `threadtime` line. */
private fun String.tag(): String? =
    trim().split(Regex("\\s+"), limit = 6).getOrNull(5)?.substringBefore(": ")?.trim()

/** The level letter of a `threadtime` line: `MM-DD HH:MM:SS.mmm PID TID L TAG: message`. */
private fun String.level(): Char? =
    trim().split(Regex("\\s+"), limit = 6).getOrNull(4)?.singleOrNull()

private fun String.color(normal: Color): Color = when (level()) {
    'E' -> Color(0xFFE5484D)
    'W' -> Color(0xFFE5A50A)
    else -> normal
}
