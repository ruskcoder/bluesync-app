package com.ruskcoder.messages.imessage

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uniffi.imessage_core.ImException
import uniffi.imessage_core.IncomingEvent

/**
 * Pulls the account's message history out of iCloud and files it into the conversations here.
 *
 * Ported from OpenBubbles' `doCloudKitSyncPrivate`, download half only: chats and attachment records
 * are read through first so every message can be placed and can find its files, then messages are
 * paged through newest first. The message continuation token is kept, so a sync that is cut off —
 * or the next one — picks up where the last left off instead of reading 30,000 messages again.
 *
 * Runs on the application's scope, so leaving the settings page does not stop it.
 */
class ICloudSync(
    context: Context,
    private val service: IMessageService,
    private val syncer: IMessageSyncer,
    private val scope: CoroutineScope,
) {
    data class Progress(
        val running: Boolean = false,
        /** What is being read right now, while [running]. */
        val step: String? = null,
        val chats: Int = 0,
        val messages: Int = 0,
        val error: String? = null,
        /** Apple wants a 2FA code before handing out iCloud tokens. */
        val needsCode: Boolean = false,
        val lastSyncedAt: Long = 0,
    )

    private val prefs = context.getSharedPreferences("icloud_sync", Context.MODE_PRIVATE)

    private val _progress = MutableStateFlow(Progress(lastSyncedAt = prefs.getLong(KEY_LAST_SYNCED, 0)))
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    private var job: Job? = null

    /** Start a sync, unless one is already running. [fromScratch] reads every message again. */
    fun start(fromScratch: Boolean = false) {
        if (job?.isActive == true) return
        job = scope.launch {
            _progress.update { it.copy(running = true, error = null, needsCode = false, chats = 0, messages = 0, step = "Connecting to iCloud") }
            try {
                run(fromScratch)
                val now = System.currentTimeMillis()
                prefs.edit().putLong(KEY_LAST_SYNCED, now).apply()
                _progress.update { it.copy(running = false, step = null, lastSyncedAt = now) }
            } catch (e: CancellationException) {
                _progress.update { it.copy(running = false, step = null) }
                throw e
            } catch (e: ImException.FindMyNeedsCode) {
                _progress.update { it.copy(running = false, step = null, needsCode = true) }
            } catch (e: Exception) {
                Log.w(TAG, "iCloud sync failed", e)
                _progress.update { it.copy(running = false, step = null, error = e.describe()) }
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    private suspend fun run(fromScratch: Boolean) {
        val session = service.session()
        if (fromScratch) prefs.edit().remove(KEY_MESSAGE_TOKEN).apply()

        _progress.update { it.copy(step = "Reading chats") }
        pageThrough { token ->
            val page = retrying { session.icloudSyncChats(token) }
            _progress.update { it.copy(chats = it.chats + page.count.toInt()) }
            Page(page.token, page.done, page.count.toInt())
        }

        _progress.update { it.copy(step = "Reading attachments") }
        pageThrough { token ->
            val page = retrying { session.icloudSyncAttachments(token) }
            Page(page.token, page.done, page.count.toInt())
        }

        _progress.update { it.copy(step = "Downloading messages") }
        // Tapbacks on a message that is further back in time than this page reaches.
        val held = mutableListOf<IncomingEvent>()
        pageThrough(start = prefs.getString(KEY_MESSAGE_TOKEN, null)?.let { Base64.decode(it, Base64.NO_WRAP) }) { token ->
            val page = retrying { session.icloudSyncMessages(token) }
            for (event in page.events) {
                val filed = runCatching { syncer.importHistory(event) }
                    .onFailure { Log.w(TAG, "could not file a message from iCloud", it) }
                    .getOrDefault(true)
                if (!filed) held += event
            }
            // Saved only once the page is filed, so a sync killed part-way reads it again.
            prefs.edit().putString(KEY_MESSAGE_TOKEN, Base64.encodeToString(page.token, Base64.NO_WRAP)).apply()
            _progress.update { it.copy(messages = it.messages + page.count.toInt()) }
            Page(page.token, page.done, page.count.toInt())
        }

        _progress.update { it.copy(step = "Adding reactions") }
        held.forEach { event -> runCatching { syncer.importHistory(event) } }

        // Photos and files come down a few at a time from here, through the usual resume pass.
        syncer.resumePendingDownloads()
    }

    private class Page(val token: ByteArray, val done: Boolean, val count: Int)

    /** Calls [read] with each continuation token until Apple says there is nothing more. */
    private suspend fun pageThrough(start: ByteArray? = null, read: suspend (ByteArray?) -> Page) {
        var token = start
        var idle = 0
        while (true) {
            val page = read(token)
            if (page.done) return
            // A page that moves nothing on, again and again, is a loop rather than progress.
            idle = if (page.count == 0 && token?.contentEquals(page.token) == true) idle + 1 else 0
            if (idle >= MAX_IDLE_PAGES) return
            token = page.token
        }
    }

    /** Apple rate-limits CloudKit reads; OpenBubbles waits ten seconds and asks again. */
    private suspend fun <T> retrying(call: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return call()
            } catch (e: ImException.Failed) {
                if (++attempt >= MAX_ATTEMPTS || !e.reason.contains("Too many requests", ignoreCase = true)) throw e
                delay(RATE_LIMIT_WAIT_MS)
            }
        }
    }

    private companion object {
        const val TAG = "ICloudSync"
        const val KEY_MESSAGE_TOKEN = "message_token"
        const val KEY_LAST_SYNCED = "last_synced"
        const val MAX_ATTEMPTS = 4
        const val RATE_LIMIT_WAIT_MS = 10_000L
        const val MAX_IDLE_PAGES = 3
    }
}
