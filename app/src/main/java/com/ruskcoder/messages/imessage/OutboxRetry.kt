package com.ruskcoder.messages.imessage

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ruskcoder.messages.MessagesApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * The outbox: sends that failed in a way worth trying again, and the schedule that tries them.
 *
 * The messages themselves are already persisted. A row that is ours, has no delivery status and no
 * error is exactly what [IMessageSender.resumeInterruptedSends] puts back on the wire. What this
 * adds is the bit that survives the process: which of those rows are waiting on a retry and how
 * many goes each has had, and a WorkManager job, gated on a network, that wakes the app to do it
 * even after it was swiped away.
 *
 * Every attempt reuses the row's own wire GUID ([com.ruskcoder.messages.util.wireGuidFor]), so a
 * try whose first copy did land after all is the same message to the recipient, not a second one.
 * A row that has been confirmed sent or delivered is dropped from the outbox and never attempted
 * again.
 */
class OutboxRetry(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Counts one failed attempt at [messageId] and returns how many there have been. A row past
     * [MAX_ATTEMPTS] is the caller's to mark failed.
     */
    @Synchronized
    fun recordFailure(messageId: String): Int {
        val attempts = prefs.getInt(messageId, 0) + 1
        prefs.edit().putInt(messageId, attempts).apply()
        return attempts
    }

    /** Waiting on another go: queued, and the job that will take it scheduled. */
    fun queue(messageId: String) {
        if (!prefs.contains(messageId)) prefs.edit().putInt(messageId, 0).apply()
        schedule(app)
    }

    /** Done with, whether it went or was given up on. */
    @Synchronized
    fun forget(messageId: String) {
        if (prefs.contains(messageId)) prefs.edit().remove(messageId).apply()
    }

    fun pending(): Set<String> = prefs.all.keys.toSet()

    companion object {
        private const val TAG = "OutboxRetry"
        private const val PREFS = "outbox_retry"
        private const val WORK_NAME = "outbox-retry"

        /** Attempts before the bubble finally says "Not Delivered". */
        const val MAX_ATTEMPTS = 8

        /**
         * Whether a send error is worth another try. Refusals that would come back the same however
         * often they are asked (no reachable devices, the account blocked, a malformed message) are
         * shown straight away. Everything else, from timeouts and dropped sockets to APS hiccups and
         * failed key lookups, is the connection's fault and is retried.
         */
        fun isRetryable(error: Throwable): Boolean {
            val text = generateSequence(error) { it.cause }.joinToString(" ") { it.message.orEmpty() }
            return NON_RETRYABLE.none { text.contains(it, ignoreCase = true) }
        }

        private val NON_RETRYABLE = listOf(
            "Could not deliver message. The recipient does not have iMessage",
            "iMessage access is temporarily disabled",
            "Bad message",
            "Do not retry",
            "No sending handle",
            "add a trusted phone number",
            "Bad auth cert",
        )

        /**
         * Runs the outbox soon, on a network. KEEP rather than REPLACE: a job already waiting is
         * left alone, and one already running finds whatever was queued meanwhile, since it
         * reschedules itself for as long as anything is pending.
         */
        fun schedule(context: Context, delaySeconds: Long = FIRST_DELAY_S) {
            val request = OneTimeWorkRequestBuilder<OutboxWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_S, TimeUnit.SECONDS)
                .build()
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
            }.onFailure { Log.w(TAG, "could not schedule the outbox", it) }
        }

        /** Long enough for the connection a failure just lost to come back on its own. */
        private const val FIRST_DELAY_S = 20L
        private const val BACKOFF_S = 30L
    }
}

/** Wakes the app, waits for the push connection, and puts the outbox back on the wire. */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val container = (context as MessagesApp).container
        val outbox = container.imessageSender.outbox ?: return Result.success()
        if (runCatching { !container.imessageService.isRegistered() }.getOrDefault(true)) return Result.success()

        // Rows that were sent, delivered, failed for good or deleted since being queued are done.
        val waiting = outbox.pending().filter { id ->
            val row = container.chatRepository.storedRow(id)
            val live = row != null && row.status == null && row.errorText == null
            if (!live) outbox.forget(id)
            live
        }
        if (waiting.isEmpty()) return Result.success()

        if (!PushService.isRunning) {
            runCatching { PushService.start(context) }
                .onFailure { Log.w(TAG, "could not start the push service for the outbox", it) }
        }
        val connected = withTimeoutOrNull(CONNECT_WAIT_MS) {
            container.imessageService.state.first { it is IMessageService.State.Connected }
        }
        if (connected == null) {
            Log.i(TAG, "no connection yet; ${waiting.size} send(s) wait for the next try")
            return Result.retry()
        }

        Log.i(TAG, "retrying ${waiting.size} queued send(s)")
        container.imessageSender.resumeInterruptedSends(context)
        // Whatever failed again was queued again, and goes on the next, longer backoff.
        val left = outbox.pending().count { id ->
            container.chatRepository.storedRow(id)?.let { it.status == null && it.errorText == null } == true
        }
        return if (left > 0) Result.retry() else Result.success()
    }

    private companion object {
        const val TAG = "OutboxWorker"
        const val CONNECT_WAIT_MS = 90_000L
    }
}
