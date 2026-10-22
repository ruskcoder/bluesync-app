package com.ruskcoder.messages.facetime

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Rational
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ruskcoder.messages.data.model.Settings
import com.ruskcoder.messages.data.model.ThemeMode
import androidx.lifecycle.lifecycleScope
import com.ruskcoder.messages.MainActivity
import com.ruskcoder.messages.data.db.AppDatabase
import com.ruskcoder.messages.data.db.toChatRecord
import com.ruskcoder.messages.imessage.Handles
import com.ruskcoder.messages.imessage.MessageNotifications
import com.ruskcoder.messages.ui.theme.LocalSettings
import com.ruskcoder.messages.ui.theme.MessagesTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The full-screen call UI: ringing, in-call, and the moment after it ends.
 *
 * Shown over the lock screen and allowed to wake the display, because it is what the incoming
 * call's full-screen intent opens. It holds no call state of its own — closing it leaves the call
 * running in [CallService], and reopening it from the ongoing notification picks it straight back up.
 */
class CallActivity : ComponentActivity() {

    /** What to do once the microphone/camera permissions come back. */
    private var afterPermissions: (() -> Unit)? = null

    /** Read by the ringing preview, which may only open the camera once it is granted. */
    private var cameraGranted by mutableStateOf(false)

    /** Shrunk to the system's floating window, which only has room for the picture. */
    private var inPip by mutableStateOf(false)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        cameraGranted = granted(Manifest.permission.CAMERA)
        afterPermissions?.invoke()
        afterPermissions = null
    }

    private val screenConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            CallService.promoteForScreenShare(this, result.resultCode, data)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        enableEdgeToEdge()
        if (CallManager.state.value == null) {
            finish()
            return
        }
        cameraGranted = granted(Manifest.permission.CAMERA)
        val ringing = CallManager.state.value
        if (intent?.action != ACTION_ANSWER && ringing?.phase == CallPhase.RINGING_IN && ringing.cameraOn && !cameraGranted) {
            // Ask now, so the ringing screen can show the preview before it is answered.
            withPermissions(true) {}
        }
        handleAction(intent)

        setContent {
            val state by CallManager.state.collectAsStateWithLifecycle()
            // Leaving the app while a call is up floats it rather than hiding it.
            val floatable = state?.phase.let { it == CallPhase.RINGING_OUT || it == CallPhase.CONNECTING || it == CallPhase.CONNECTED }
            LaunchedEffect(floatable) { updatePipParams(floatable) }
            LaunchedEffect(state == null) {
                if (state == null) {
                    CallBackdrop.image = null
                    finish()
                }
            }
            // Always dark: the call is white type over video or a frosted, darkened screen.
            val dark = Settings(mode = ThemeMode.DARK)
            MessagesTheme(settings = dark) {
              CompositionLocalProvider(LocalSettings provides dark) {
                state?.let { call ->
                    InCallScreen(
                        state = call,
                        onAccept = { video -> withPermissions(video) { CallManager.accept(video) } },
                        onDecline = CallManager::decline,
                        onHangUp = CallManager::hangUp,
                        onMute = CallManager::setMuted,
                        onCamera = { on -> if (on) withPermissions(true) { CallManager.setCameraOn(true) } else CallManager.setCameraOn(false) },
                        onFlip = CallManager::flipCamera,
                        onSpeaker = CallManager::setSpeaker,
                        onScreenShare = { on -> if (on) requestScreenShare() else CallManager.stopScreenShare() },
                        onAddPeople = CallManager::addToCall,
                        onMessage = { openConversation(call.handles) },
                        cameraAllowed = cameraGranted,
                        pip = inPip,
                    )
                }
              }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // From Android 12 the system enters picture-in-picture on its own (see [updatePipParams]).
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S && pipWanted) {
            runCatching { enterPictureInPictureMode(pipParams()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    private var pipWanted = false

    private fun updatePipParams(wanted: Boolean) {
        pipWanted = wanted
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) runCatching { setPictureInPictureParams(pipParams()) }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun pipParams(): PictureInPictureParams = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(9, 16))
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setAutoEnterEnabled(pipWanted)
                setSeamlessResizeEnabled(false)
            }
        }
        .build()

    /**
     * Opens the conversation this call belongs to, with the keyboard up, and floats the call over it.
     * Looked up the way the call was named: the group with exactly these people, or the one-to-one.
     */
    private fun openConversation(handles: List<String>) {
        lifecycleScope.launch {
            val chatId = withContext(Dispatchers.IO) {
                val wanted = handles.map(Handles::key).toSet()
                val chats = AppDatabase.get(this@CallActivity).chatDao().loadAll().map { it.toChatRecord() }
                val match = if (wanted.size == 1) {
                    chats.firstOrNull { !it.group && Handles.key(it.id) in wanted }
                } else {
                    chats.firstOrNull { it.group && it.members.map { m -> Handles.key(m.id) }.toSet() == wanted }
                }
                match?.id
            }
            if (chatId == null) {
                Toast.makeText(this@CallActivity, "No conversation with them yet", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && pipWanted) {
                runCatching { enterPictureInPictureMode(pipParams()) }
            }
            startActivity(
                Intent(this@CallActivity, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(MessageNotifications.EXTRA_CHAT_ID, chatId)
                    .putExtra(MessageNotifications.EXTRA_FOCUS_COMPOSER, true),
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAction(intent)
    }

    private fun handleAction(intent: Intent?) {
        if (intent?.action == ACTION_ANSWER) {
            val video = CallManager.state.value?.cameraOn == true
            withPermissions(video) { CallManager.accept(video) }
        }
    }

    private fun withPermissions(video: Boolean, action: () -> Unit) {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (video) add(Manifest.permission.CAMERA)
        }.filterNot(::granted)
        if (wanted.isEmpty()) {
            action()
        } else {
            // Answer regardless of the outcome: a call without a camera is still a call, and a
            // denied microphone just means the far end hears silence.
            afterPermissions = action
            permissions.launch(wanted.toTypedArray())
        }
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestScreenShare() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenConsent.launch(manager.createScreenCaptureIntent())
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    companion object {
        const val ACTION_ANSWER = "com.ruskcoder.messages.facetime.ANSWER"

        fun intent(context: Context) = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
