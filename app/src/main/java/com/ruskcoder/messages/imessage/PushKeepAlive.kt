package com.ruskcoder.messages.imessage

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.ruskcoder.messages.MessagesApp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "PushKeepAlive"
private const val ACTION_TICK = "com.ruskcoder.messages.PUSH_KEEPALIVE"
private const val REQUEST_CODE = 0x5EB2

/**
 * The clock that keeps the push connection to Apple alive while the phone sleeps.
 *
 * The core pings Apple every minute, but on a timer that stands still whenever the processor is
 * suspended. A phone asleep in a pocket therefore sends nothing, the router or carrier forgets the
 * idle connection, and messages have no way in until the phone has been awake long enough for a
 * ping to be sent and missed: nothing for an hour, then twenty at once. A wakeup alarm is the one
 * timer that still fires.
 *
 * Exact where that is allowed, which it is without any extra permission for an app exempt from
 * battery optimisation. Otherwise inexact, and Doze stretches it to nine minutes or more, but each
 * round still comes with a few seconds of network in which waiting messages can arrive.
 */
object PushKeepAlive {

    /** Inside the idle timeout of ordinary home routers, which is the shortest one usually met. */
    private const val INTERVAL_MS = 5L * 60 * 1000

    fun arm(context: Context) {
        val app = context.applicationContext
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return
        val at = SystemClock.elapsedRealtime() + INTERVAL_MS
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        runCatching {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pendingIntent(app))
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pendingIntent(app))
            }
        }.onFailure { Log.w(TAG, "could not arm the keepalive", it) }
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, PushKeepAliveReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** One round: bring the service back if it is gone, and make sure Apple answers. */
class PushKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TICK) return
        val app = context.applicationContext
        val container = (app as MessagesApp).container
        val pending = goAsync()
        container.applicationScope.launch {
            try {
                // Signed out since the alarm was set: let the chain end here. Signing in again
                // starts the service, which arms it.
                if (!container.imessageService.isRegistered()) return@launch
                // Before the round rather than after it, so a round cut short is not the last one.
                PushKeepAlive.arm(app)
                if (!PushService.isRunning) {
                    // Refused in the background without the battery exemption. The check below
                    // still connects for as long as this round lasts and collects what is waiting.
                    runCatching { PushService.start(app) }
                        .onFailure { Log.w(TAG, "the system refused to restart the push service", it) }
                }
                withTimeoutOrNull(ROUND_MS) { container.imessageSyncer.checkConnection() }
            } catch (e: Exception) {
                Log.w(TAG, "keepalive round failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        /** A background broadcast that takes a minute is treated as hung. */
        const val ROUND_MS = 45_000L
    }
}
