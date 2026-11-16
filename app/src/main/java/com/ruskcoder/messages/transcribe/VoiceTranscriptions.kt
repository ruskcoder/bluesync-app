package com.ruskcoder.messages.transcribe

import android.util.Log
import com.ruskcoder.messages.data.model.Message
import com.ruskcoder.messages.data.repository.ChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the bubble should be showing about a clip's transcript right now. */
enum class TranscriptionState {
    /**
     * This surface does not do transcripts at all — a preview, a chat-list peek.
     *
     * Distinct from [IDLE], and the distinction is the whole point: a bubble lifted by a long press
     * has no action to offer, but it must still draw the row, or the bubble changes height in the
     * middle of the animation lifting it out of the conversation.
     */
    OFF,

    /** Nothing has been asked, or the answer is already stored on the message. */
    IDLE,

    /** The model is working on this clip. */
    RUNNING,

    /** The last attempt did not produce anything, and the button should offer to try again. */
    FAILED,

    /** No speech model is downloaded yet, so the action sends you to settings rather than running. */
    NO_MODEL,
}

/**
 * Runs transcriptions on behalf of the whole app, and remembers which are in flight.
 *
 * App-scoped rather than owned by the conversation, because a transcription outlives the screen it
 * was started from: `base.en` takes seconds on a phone, and backing out of a conversation while it
 * runs should not throw the work away. The result goes to the database, so whatever is on screen
 * when it lands picks it up through the same flow every other message change arrives on.
 *
 * Failures are held per message rather than raised: the only place the news is useful is on the
 * bubble somebody pressed, and a dialog over the conversation would be a heavier answer than the
 * question deserves.
 */
class VoiceTranscriptions(
    private val transcriber: VoiceTranscriber,
    private val chats: ChatRepository,
    private val scope: CoroutineScope,
) {
    private val _running = MutableStateFlow<Set<String>>(emptySet())

    /** Message ids currently being transcribed. */
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    private val _failed = MutableStateFlow<Set<String>>(emptySet())

    /** Message ids whose last attempt failed, cleared when one is retried. */
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    /** False where the native library is missing, which hides the button entirely. */
    val isSupported: Boolean get() = transcriber.isSupported

    /**
     * Transcribe one voice message, if it is not already being transcribed.
     *
     * Returns immediately; watch [running] for progress and the message's own `transcript` for the
     * result.
     */
    fun transcribe(message: Message.Audio) {
        if (message.uri.isBlank()) return

        // The set is the lock, claimed with a compare-and-set rather than `update`: `update` may
        // run its lambda more than once under contention, so counting the claim inside it could
        // report a run started that a retry then decided against.
        val current = _running.value
        if (message.id in current) return
        if (!_running.compareAndSet(current, current + message.id)) return
        _failed.update { it - message.id }

        scope.launch {
            try {
                when (val result = transcriber.transcribe(message.uri)) {
                    is VoiceTranscriber.Result.Text -> {
                        chats.setTranscript(message.id, result.text)
                        // Fresh times were written beside the clip; let the next play read them.
                        _timings.update { it - message.uri }
                    }
                    // Stored as an answer of its own. Left unset it would look untranscribed, and
                    // the button would invite you to spend another few seconds finding out the
                    // same nothing.
                    VoiceTranscriber.Result.NoSpeech -> chats.setTranscript(message.id, "")
                    // Only reachable if the model went away between the press and the run — the
                    // UI decides readiness up front, from what is installed, so it never offers a
                    // press that would land here.
                    VoiceTranscriber.Result.NoModel,
                    VoiceTranscriber.Result.Unavailable,
                    VoiceTranscriber.Result.Failed -> {
                        Log.w(TAG, "could not transcribe ${message.id}: $result")
                        _failed.update { it + message.id }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "transcription of ${message.id} failed", e)
                _failed.update { it + message.id }
            } finally {
                _running.update { it - message.id }
            }
        }
    }

    private val _timings = MutableStateFlow<Map<String, List<TimedWord>>>(emptyMap())

    /** Word times by clip uri, for the clips that have been asked about and have them. */
    val timings: StateFlow<Map<String, List<TimedWord>>> = _timings.asStateFlow()

    /** Clips whose times are being worked out, so a second press does not start a second run. */
    private val timing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Makes sure the word times for a playing clip are on hand.
     *
     * Read from beside the clip when they are there. A clip transcribed before times were kept has
     * none, so it is run through the model again, quietly — the transcript already on the message
     * is left as it is, and the words light up once the run lands.
     */
    fun ensureTimings(uri: String, hasTranscript: Boolean) {
        if (uri.isBlank() || uri in _timings.value) return
        if (!timing.add(uri)) return
        scope.launch {
            try {
                val stored = withContext(Dispatchers.IO) { WordTimings.load(uri) }
                if (stored != null) {
                    _timings.update { it + (uri to stored) }
                    return@launch
                }
                if (!hasTranscript || !transcriber.isSupported) return@launch
                transcriber.transcribe(uri)
                val fresh = withContext(Dispatchers.IO) { WordTimings.load(uri) } ?: return@launch
                _timings.update { it + (uri to fresh) }
            } catch (e: Exception) {
                Log.w(TAG, "could not time the words of $uri", e)
            } finally {
                timing.remove(uri)
            }
        }
    }

    private companion object {
        const val TAG = "VoiceTranscriptions"
    }
}
