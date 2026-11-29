package com.ruskcoder.messages.ui.screens.settings

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Laptop
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TabletMac
import androidx.compose.material.icons.outlined.Key
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import com.ruskcoder.messages.ui.components.AppDialog
import com.ruskcoder.messages.ui.components.DialogMutedInk
import com.ruskcoder.messages.ui.components.dialogFieldColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ruskcoder.messages.imessage.ICloudSync
import com.ruskcoder.messages.imessage.IMessageService
import com.ruskcoder.messages.imessage.describe
import com.ruskcoder.messages.ui.components.settings.SettingsGroup
import com.ruskcoder.messages.ui.components.settings.SettingsPage
import com.ruskcoder.messages.ui.components.settings.SettingsRow
import kotlinx.coroutines.launch
import uniffi.imessage_core.ICloudDevice
import uniffi.imessage_core.ICloudStatus
import uniffi.imessage_core.ImException

/**
 * Messages in iCloud: join the account's iCloud Keychain with one of its devices' passcodes, then
 * pull the history Apple keeps there into the conversations here. Ported from OpenBubbles' clique
 * join (`joinClique`, `attemptBottle`) and its CloudKit sync.
 */
@Composable
fun ICloudSyncScreen(
    imessageService: IMessageService,
    icloudSync: ICloudSync,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val progress by icloudSync.progress.collectAsState()

    var status by remember { mutableStateOf<ICloudStatus?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var needsCode by remember { mutableStateOf(false) }
    var codeSent by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }

    var devices by remember { mutableStateOf<List<ICloudDevice>?>(null) }
    var chosen by remember { mutableStateOf<ICloudDevice?>(null) }
    var passcode by remember { mutableStateOf("") }
    var passcodeError by remember { mutableStateOf<String?>(null) }
    var joining by remember { mutableStateOf(false) }

    LaunchedEffect(reload, progress.needsCode) {
        loading = true
        val result = runCatching { imessageService.session().icloudStatus() }
        loading = false
        result.onSuccess {
            status = it
            needsCode = false
            error = null
        }
        when (val failure = result.exceptionOrNull()) {
            null -> {}
            is ImException.FindMyNeedsCode -> needsCode = true
            else -> error = failure.describe()
        }
    }

    fun fetch(fromScratch: Boolean) {
        if (status?.joined == true) {
            icloudSync.start(fromScratch)
            return
        }
        // Not trusted yet: the history is encrypted to the keychain, so a device's passcode first.
        scope.launch {
            runCatching { imessageService.session().icloudDevices() }
                .onSuccess { list ->
                    if (list.isEmpty()) {
                        error = "No device on this account has backed up its iCloud Keychain. Turn on Messages in iCloud on your iPhone or Mac first."
                    } else {
                        devices = list
                    }
                }
                .onFailure { error = it.describe() }
        }
    }

    SettingsPage(title = "iMessage sync", onBack = onBack) {
        error?.let { message ->
            SettingsGroup(title = "Something went wrong") { SettingsRow(title = message) }
        }
        progress.error?.let { message ->
            SettingsGroup(title = "Sync stopped") { SettingsRow(title = message) }
        }

        if (needsCode) {
            SettingsGroup(title = "Verify your Apple Account") {
                if (!codeSent) {
                    SettingsRow(
                        title = "Send a code to your devices",
                        onClick = {
                            scope.launch {
                                runCatching { imessageService.session().findMySendCode() }
                                    .onSuccess { codeSent = true; error = null }
                                    .onFailure { error = it.describe() }
                            }
                        },
                    )
                    SettingsRow(
                        title = "Text a code to a phone number",
                        onClick = {
                            scope.launch {
                                runCatching { imessageService.session().findMySmsOptions() }
                                    .onSuccess { options ->
                                        when {
                                            options.alreadySent -> codeSent = true
                                            options.targets.isNotEmpty() -> {
                                                runCatching { imessageService.session().findMySendSms(options.targets.first().id) }
                                                    .onSuccess { codeSent = true }
                                                    .onFailure { error = it.describe() }
                                            }
                                            else -> error = "This account has no trusted phone number"
                                        }
                                    }
                                    .onFailure { error = it.describe() }
                            }
                        },
                    )
                } else {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { entered ->
                            code = entered.filter(Char::isDigit).take(6)
                            if (code.length == 6) {
                                val submitted = code
                                code = ""
                                scope.launch {
                                    runCatching { imessageService.session().findMySubmitCode(submitted) }
                                        .onSuccess { codeSent = false; reload++ }
                                        .onFailure { error = it.describe() }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        singleLine = true,
                        label = { Text("Code") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    )
                }
            }
        }

        SettingsGroup(title = "Messages in iCloud") {
            SettingsRow(
                icon = Icons.Outlined.Key,
                title = "iCloud Keychain",
                trailing = {
                    Text(
                        when {
                            loading -> "Checking…"
                            status?.joined == true -> "Joined"
                            else -> "Not joined"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            status?.deviceCode?.let { deviceCode ->
                SettingsRow(
                    title = "This device's code",
                    trailing = { Text(deviceCode, style = MaterialTheme.typography.bodyLarge) },
                )
            }
            if (progress.lastSyncedAt > 0) {
                SettingsRow(
                    title = "Last synced",
                    trailing = {
                        Text(
                            DateUtils.getRelativeTimeSpanString(progress.lastSyncedAt).toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }
        }

        SettingsGroup(title = "Sync") {
            if (progress.running) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(progress.step ?: "Syncing", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${progress.chats} chats · ${progress.messages} messages",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
                    )
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                SettingsRow(title = "Stop", onClick = { icloudSync.stop() })
            } else {
                SettingsRow(
                    icon = Icons.Outlined.CloudDownload,
                    title = "Fetch messages from iCloud",
                    enabled = !loading && !needsCode,
                    onClick = { fetch(fromScratch = false) },
                )
                SettingsRow(
                    icon = Icons.Outlined.Refresh,
                    title = "Fetch everything again",
                    enabled = !loading && !needsCode,
                    onClick = { fetch(fromScratch = true) },
                )
            }
        }
    }

    devices?.let { list ->
        AppDialog(
            title = "Choose a device",
            message = "Enter the passcode of one of your devices to unlock your messages in iCloud.",
            onDismiss = { devices = null },
            content = {
                list.forEach { device ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                devices = null
                                passcode = ""
                                passcodeError = null
                                chosen = device
                            }
                            .padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(
                            when {
                                device.model.contains("Mac", ignoreCase = true) -> Icons.Outlined.Laptop
                                device.model.contains("iPad", ignoreCase = true) -> Icons.Outlined.TabletMac
                                else -> Icons.Outlined.PhoneIphone
                            },
                            contentDescription = null,
                            tint = Color.White,
                        )
                        Text(device.name, style = MaterialTheme.typography.bodyLarge, color = Color.White)
                    }
                }
            },
            buttons = { TextButton(onClick = { devices = null }) { Text("Cancel", color = Color.White) } },
        )
    }

    chosen?.let { device ->
        val numeric = device.passcodeLength > 0u
        AppDialog(
            title = device.name,
            message = "Enter the passcode you use to unlock ${device.name}.",
            onDismiss = { if (!joining) chosen = null },
            content = {
                Column(Modifier.padding(horizontal = 24.dp)) {
                    OutlinedTextField(
                        value = passcode,
                        onValueChange = { entered ->
                            passcode = if (numeric) entered.filter(Char::isDigit).take(device.passcodeLength.toInt()) else entered
                        },
                        singleLine = true,
                        enabled = !joining,
                        label = { Text("Passcode") },
                        isError = passcodeError != null,
                        supportingText = passcodeError?.let { { Text(it) } },
                        modifier = Modifier.fillMaxWidth(),
                        colors = dialogFieldColors(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (numeric) KeyboardType.NumberPassword else KeyboardType.Password,
                        ),
                    )
                    if (joining) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp), color = Color.White)
                }
            },
            buttons = {
                TextButton(enabled = !joining, onClick = { chosen = null; devices = null; fetch(false) }) {
                    Text("Other device", color = if (joining) DialogMutedInk else Color.White)
                }
                TextButton(
                    enabled = !joining && passcode.isNotEmpty() &&
                        (!numeric || passcode.length == device.passcodeLength.toInt()),
                    onClick = {
                        joining = true
                        scope.launch {
                            runCatching { imessageService.session().icloudJoin(device.id, passcode) }
                                .onSuccess {
                                    chosen = null
                                    status = runCatching { imessageService.session().icloudStatus() }.getOrNull()
                                    icloudSync.start()
                                }
                                .onFailure { passcodeError = it.describe() }
                            joining = false
                        }
                    },
                ) {
                    val ready = !joining && passcode.isNotEmpty() &&
                        (!numeric || passcode.length == device.passcodeLength.toInt())
                    Text("Unlock", color = if (ready) Color.White else DialogMutedInk)
                }
            },
        )
    }
}
