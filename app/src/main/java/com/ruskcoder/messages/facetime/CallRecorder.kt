package com.ruskcoder.messages.facetime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.PixelCopy
import android.view.Surface
import android.view.Window
import androidx.annotation.RequiresApi
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Records a call the way it looks on this phone, into an MP4 in the cache.
 *
 * The picture is the call screen itself, copied out of its window every frame with [PixelCopy]: the
 * floating self view wherever it was dragged and however big it was pinched, the grid, the frosted
 * audio screen, the controls coming and going. No screen-capture consent is involved, because only
 * the app's own window is read. While you share your screen, that share's frames are used instead
 * (see [openScreenTee]), so the recording shows whatever you were showing them.
 *
 * The sound is your microphone, as sent, mixed with everyone you heard. Both are pushed in by
 * [CallAudio] at their codec rates and mixed on a 48kHz timeline, a little behind real time so
 * network jitter lands in place instead of as gaps.
 */
@RequiresApi(Build.VERSION_CODES.O)
class CallRecorder(context: Context) {

    val file: File = File(context.cacheDir, "call-recordings").apply { mkdirs() }
        .resolve("call-${System.currentTimeMillis()}.mp4")

    private val size: Size = recordingSize(context)
    private val startNs = SystemClock.elapsedRealtimeNanos()
    private val main = Handler(Looper.getMainLooper())

    // ---- muxer ----
    private val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val muxLock = Any()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private var samplesWritten = 0
    private val early = ArrayList<Triple<Boolean, ByteArray, MediaCodec.BufferInfo>>()

    // ---- video ----
    private val videoThread = HandlerThread("CallRecorder-Video").apply { start() }
    private val videoCodec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val videoDone = CountDownLatch(1)
    private val glThread = HandlerThread("CallRecorder-GL").apply { start() }
    private val gl = Handler(glThread.looper)
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var recordSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program2d = 0
    private var programOes = 0
    private var windowTexture = 0
    private var windowW = 0
    private var windowH = 0
    private var bitmap: Bitmap? = null
    @Volatile private var copyPending = false
    @Volatile private var stopped = false

    // The screen share, when it is running through us.
    private var screenTexture = 0
    private var screenSurfaceTexture: SurfaceTexture? = null
    private var screenInput: Surface? = null
    private var shareSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var screenSize: Size? = null
    private var screenHasFrame = false
    private val screenMatrix = FloatArray(16)

    // ---- audio ----
    private val audioCodec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val ring = IntArray(RING)
    private val cursors = HashMap<Any, Long>()
    private var readPos = 0L
    @Volatile private var audioRunning = true
    private val audioThread: Thread

    init {
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        videoCodec.setCallback(VideoCallback(), Handler(videoThread.looper))
        videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val encoderInput = videoCodec.createInputSurface()
        videoCodec.start()

        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2 * 4)
        }
        audioCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec.start()

        val ready = CountDownLatch(1)
        var failure: Throwable? = null
        gl.post {
            try {
                setUpGl(encoderInput)
            } catch (e: Throwable) {
                failure = e
            } finally {
                ready.countDown()
            }
        }
        ready.await()
        failure?.let {
            release()
            throw IllegalStateException("Call recorder could not start", it)
        }
        gl.post(::tick)

        audioThread = Thread(::audioLoop, "CallRecorder-Audio").apply { start() }
        Log.i(TAG, "Recording the call at ${size.width}x${size.height} into ${file.name}")
    }

    // ---- audio in -----------------------------------------------------------------------------

    /**
     * One run of PCM from [source] (the microphone, or one remote stream), at [rate]. Each source
     * keeps its own cursor on the timeline; one that falls behind what has been mixed, or runs far
     * ahead of real time, is moved back to now.
     */
    fun pushAudio(source: Any, pcm: ShortArray, count: Int, rate: Int) {
        if (stopped || count <= 0) return
        val samples = resample(pcm, count, rate)
        synchronized(ring) {
            val now = nowSample()
            var cursor = cursors[source] ?: now
            if (cursor < readPos || cursor > now + MAX_AHEAD) cursor = maxOf(now, readPos)
            if (cursor + samples.size > readPos + RING) return
            for (i in samples.indices) {
                val at = ((cursor + i) % RING).toInt()
                ring[at] += samples[i].toInt()
            }
            cursors[source] = cursor + samples.size
        }
    }

    private fun resample(pcm: ShortArray, count: Int, rate: Int): ShortArray {
        if (rate == SAMPLE_RATE) return pcm.copyOf(count)
        val outCount = (count.toLong() * SAMPLE_RATE / rate).toInt()
        val out = ShortArray(outCount)
        val step = rate.toDouble() / SAMPLE_RATE
        for (i in 0 until outCount) {
            val pos = i * step
            val a = pos.toInt().coerceAtMost(count - 1)
            val b = (a + 1).coerceAtMost(count - 1)
            val frac = pos - a
            out[i] = (pcm[a] * (1 - frac) + pcm[b] * frac).toInt().toShort()
        }
        return out
    }

    private fun nowSample() = (SystemClock.elapsedRealtimeNanos() - startNs) * SAMPLE_RATE / 1_000_000_000L

    private fun audioLoop() {
        val chunk = ShortArray(CHUNK)
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val running = audioRunning
                val target = if (running) nowSample() - LATENCY else readPos + CHUNK
                while (readPos + CHUNK <= target) {
                    synchronized(ring) {
                        for (i in 0 until CHUNK) {
                            val at = ((readPos + i) % RING).toInt()
                            chunk[i] = ring[at].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            ring[at] = 0
                        }
                    }
                    queueAudio(chunk, readPos * 1_000_000L / SAMPLE_RATE, endOfStream = !running)
                    synchronized(ring) { readPos += CHUNK }
                    drainAudio(info, wait = false)
                    if (!running) break
                }
                if (!running) break
                drainAudio(info, wait = false)
                Thread.sleep(10)
            }
            // Everything queued, the last chunk flagged: let it come out.
            val deadline = SystemClock.elapsedRealtime() + 2_000
            while (!drainAudio(info, wait = true) && SystemClock.elapsedRealtime() < deadline) Unit
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.w(TAG, "Recording's audio stopped", e)
        }
    }

    private fun queueAudio(chunk: ShortArray, ptsUs: Long, endOfStream: Boolean) {
        val index = audioCodec.dequeueInputBuffer(50_000)
        if (index < 0) return
        val buffer = audioCodec.getInputBuffer(index) ?: return
        buffer.clear()
        val bytes = minOf(chunk.size * 2, buffer.remaining())
        buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(chunk, 0, bytes / 2)
        audioCodec.queueInputBuffer(index, 0, bytes, ptsUs, if (endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
    }

    /** Takes what the AAC encoder has ready; true once its end of stream has come out. */
    private fun drainAudio(info: MediaCodec.BufferInfo, wait: Boolean): Boolean {
        while (true) {
            val index = audioCodec.dequeueOutputBuffer(info, if (wait) 20_000 else 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(audio = true, audioCodec.outputFormat)
                index < 0 -> return false
                else -> {
                    val buffer = audioCodec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        write(audio = true, buffer, info)
                    }
                    audioCodec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
        }
    }

    // ---- muxing -------------------------------------------------------------------------------

    private fun addTrack(audio: Boolean, format: MediaFormat) = synchronized(muxLock) {
        if (muxerStarted) return@synchronized
        if (audio && audioTrack < 0) audioTrack = muxer.addTrack(format)
        if (!audio && videoTrack < 0) videoTrack = muxer.addTrack(format)
        if (audioTrack >= 0 && videoTrack >= 0) {
            muxer.start()
            muxerStarted = true
            early.forEach { (isAudio, bytes, info) ->
                muxer.writeSampleData(if (isAudio) audioTrack else videoTrack, ByteBuffer.wrap(bytes), info)
                samplesWritten++
            }
            early.clear()
        }
    }

    private fun write(audio: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(muxLock) {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        if (muxerStarted) {
            muxer.writeSampleData(if (audio) audioTrack else videoTrack, buffer, info)
            samplesWritten++
        } else if (early.size < MAX_EARLY) {
            val bytes = ByteArray(info.size).also { buffer.get(it) }
            val copy = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
            early += Triple(audio, bytes, copy)
        }
    }

    private inner class VideoCallback : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            try {
                val buffer = codec.getOutputBuffer(index)
                if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    write(audio = false, buffer, info)
                }
                codec.releaseOutputBuffer(index, false)
            } catch (e: Exception) {
                Log.w(TAG, "Recording's video output failed", e)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) videoDone.countDown()
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            Log.w(TAG, "Recording's video encoder failed", e)
            videoDone.countDown()
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = addTrack(audio = false, format)
    }

    // ---- picture ------------------------------------------------------------------------------

    private fun setUpGl(encoderInput: Surface) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "eglChooseConfig" }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        recordSurface = EGL14.eglCreateWindowSurface(display, configs[0], encoderInput, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, recordSurface, recordSurface, eglContext)) { "eglMakeCurrent" }
        program2d = buildProgram(FRAGMENT_2D)
        programOes = buildProgram(FRAGMENT_OES)
        windowTexture = newTexture(GLES20.GL_TEXTURE_2D)
    }

    private fun newTexture(target: Int): Int {
        val id = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(target, id)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    private var nextTickAt = SystemClock.uptimeMillis()

    /** One frame of the recording: the newest picture we have, then ask for the next one. */
    private fun tick() {
        if (stopped) return
        try {
            drawFrame()
            if (screenInput == null) requestWindowCopy()
        } catch (e: Exception) {
            Log.w(TAG, "Recording frame failed", e)
        }
        nextTickAt += 1000L / FPS
        val now = SystemClock.uptimeMillis()
        if (nextTickAt < now) nextTickAt = now
        gl.postAtTime(::tick, nextTickAt)
    }

    private fun drawFrame() {
        EGL14.eglMakeCurrent(display, recordSurface, recordSurface, eglContext)
        GLES20.glViewport(0, 0, size.width, size.height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val shared = screenSize
        when {
            screenInput != null && screenHasFrame && shared != null ->
                drawTexture(programOes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, screenTexture, screenMatrix, shared.width, shared.height, size)
            windowW > 0 && windowH > 0 ->
                drawTexture(program2d, GLES20.GL_TEXTURE_2D, windowTexture, FLIP, windowW, windowH, size)
        }
        EGLExt.eglPresentationTimeANDROID(display, recordSurface, SystemClock.elapsedRealtimeNanos() - startNs)
        EGL14.eglSwapBuffers(display, recordSurface)
    }

    /** Draws a [w]x[h] picture into the current surface of [into], fitted inside it, its shape kept. */
    private fun drawTexture(program: Int, target: Int, texture: Int, matrix: FloatArray, w: Int, h: Int, into: Size) {
        val content = w.toFloat() / h
        val canvas = into.width.toFloat() / into.height
        val sx = if (content > canvas) 1f else content / canvas
        val sy = if (content > canvas) canvas / content else 1f
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uScale"), sx, sy)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, matrix, 0)
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, QUAD)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
    }

    /**
     * Copies the call screen's window, scaled to the recording, for the next frame. The copy is
     * asked for on the main thread, where the window lives, and lands back on the GL thread.
     */
    private fun requestWindowCopy() {
        if (copyPending) return
        val window = window ?: return
        val decor = window.peekDecorView() ?: return
        val dw = decor.width
        val dh = decor.height
        if (dw <= 0 || dh <= 0) return
        val scale = minOf(1f, minOf(size.width.toFloat() / dw, size.height.toFloat() / dh))
        val bw = (dw * scale).toInt().coerceAtLeast(2)
        val bh = (dh * scale).toInt().coerceAtLeast(2)
        val target = bitmap?.takeIf { it.width == bw && it.height == bh }
            ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
                bitmap?.recycle()
                bitmap = it
            }
        copyPending = true
        main.post {
            if (stopped || !decor.isAttachedToWindow) {
                copyPending = false
                return@post
            }
            runCatching {
                PixelCopy.request(window, target, { result ->
                    if (result == PixelCopy.SUCCESS && !stopped && bitmap === target) {
                        runCatching {
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, windowTexture)
                            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, target, 0)
                            windowW = target.width
                            windowH = target.height
                        }
                    }
                    copyPending = false
                }, gl)
            }.onFailure { copyPending = false }
        }
    }

    /**
     * Puts the screen share through the recorder: the virtual display draws into the returned
     * surface, and each of its frames is passed on to [shareEncoder] and used as the recording's
     * picture. Null if that couldn't be set up, in which case the share should go to its encoder
     * directly.
     */
    fun openScreenTee(shareEncoder: Surface, screen: Size): Surface? {
        if (stopped) return null
        val done = CountDownLatch(1)
        var input: Surface? = null
        gl.post {
            try {
                closeTeeOnGl()
                shareSurface = EGL14.eglCreateWindowSurface(display, eglConfig, shareEncoder, intArrayOf(EGL14.EGL_NONE), 0)
                screenTexture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
                screenSize = screen
                screenHasFrame = false
                val st = SurfaceTexture(screenTexture).apply {
                    setDefaultBufferSize(screen.width, screen.height)
                    setOnFrameAvailableListener({ onScreenFrame() }, gl)
                }
                screenSurfaceTexture = st
                input = Surface(st).also { screenInput = it }
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't put the screen share through the recording", e)
                closeTeeOnGl()
            } finally {
                done.countDown()
            }
        }
        done.await(2, TimeUnit.SECONDS)
        return input
    }

    /** Takes the screen share back out; returns once the share's encoder surface is no longer drawn to. */
    fun closeScreenTee() {
        val done = CountDownLatch(1)
        gl.post {
            closeTeeOnGl()
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
    }

    private fun onScreenFrame() {
        val st = screenSurfaceTexture ?: return
        val shared = screenSize ?: return
        try {
            EGL14.eglMakeCurrent(display, shareSurface, shareSurface, eglContext)
            st.updateTexImage()
            st.getTransformMatrix(screenMatrix)
            screenHasFrame = true
            GLES20.glViewport(0, 0, shared.width, shared.height)
            drawTexture(programOes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, screenTexture, screenMatrix, shared.width, shared.height, shared)
            EGLExt.eglPresentationTimeANDROID(display, shareSurface, st.timestamp)
            EGL14.eglSwapBuffers(display, shareSurface)
        } catch (e: Exception) {
            Log.w(TAG, "Passing a shared screen frame on failed", e)
        } finally {
            EGL14.eglMakeCurrent(display, recordSurface, recordSurface, eglContext)
        }
    }

    private fun closeTeeOnGl() {
        screenSurfaceTexture?.setOnFrameAvailableListener(null)
        screenInput?.release()
        screenSurfaceTexture?.release()
        screenInput = null
        screenSurfaceTexture = null
        screenSize = null
        screenHasFrame = false
        if (screenTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(screenTexture), 0)
        screenTexture = 0
        if (shareSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, recordSurface, recordSurface, eglContext)
            EGL14.eglDestroySurface(display, shareSurface)
            shareSurface = EGL14.EGL_NO_SURFACE
        }
    }

    // ---- ending -------------------------------------------------------------------------------

    /**
     * Ends the recording and closes the file. Returns it when it holds anything playable, null
     * (with the file deleted) when not. Blocks for up to a few seconds; not for the main thread.
     */
    fun finish(): File? {
        if (stopped) return null
        stopped = true
        audioRunning = false
        runCatching { audioThread.join(3_000) }
        val glDone = CountDownLatch(1)
        gl.post {
            runCatching { closeTeeOnGl() }
            glDone.countDown()
        }
        glDone.await(2, TimeUnit.SECONDS)
        runCatching { videoCodec.signalEndOfInputStream() }
        videoDone.await(3, TimeUnit.SECONDS)
        val ok = synchronized(muxLock) {
            val written = muxerStarted && samplesWritten > 0
            if (muxerStarted) runCatching { muxer.stop() }.onFailure { Log.w(TAG, "Closing the recording failed", it) }
            written
        }
        release()
        if (!ok) {
            file.delete()
            return null
        }
        Log.i(TAG, "Recording finished: ${file.length() / 1024}KB")
        return file
    }

    private fun release() {
        stopped = true
        runCatching { muxer.release() }
        runCatching { videoCodec.stop() }
        runCatching { videoCodec.release() }
        runCatching { audioCodec.stop() }
        runCatching { audioCodec.release() }
        gl.post {
            runCatching { closeTeeOnGl() }
            if (program2d != 0) GLES20.glDeleteProgram(program2d)
            if (programOes != 0) GLES20.glDeleteProgram(programOes)
            if (windowTexture != 0) GLES20.glDeleteTextures(1, intArrayOf(windowTexture), 0)
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (recordSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, recordSurface)
                EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglTerminate(display)
                display = EGL14.EGL_NO_DISPLAY
            }
            bitmap?.recycle()
            bitmap = null
            glThread.quitSafely()
        }
        videoThread.quitSafely()
    }

    private fun buildProgram(fragment: String): Int {
        fun shader(type: Int, source: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, source)
            GLES20.glCompileShader(it)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(it)}" }
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(it)
        }
    }

    companion object {
        private const val TAG = "CallRecorder"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        /** The call screen's window while it is showing, full screen or floating; set by [CallActivity]. */
        @Volatile var window: Window? = null

        const val FPS = 30
        private const val VIDEO_BITRATE = 4_000_000
        private const val SAMPLE_RATE = 48_000
        private const val AUDIO_BITRATE = 96_000
        /** 20ms of the mix, the unit it is encoded in. */
        private const val CHUNK = 960
        /** How far behind real time the mix is read, so jittery packets still land where they belong. */
        private const val LATENCY = SAMPLE_RATE / 5L
        /** How far ahead of real time a source may run before it is pulled back. */
        private const val MAX_AHEAD = SAMPLE_RATE / 2L
        private const val RING = SAMPLE_RATE * 2
        private const val MAX_EARLY = 300

        /** The phone's portrait shape, its short edge at 720. */
        private fun recordingSize(context: Context): Size {
            val metrics = context.resources.displayMetrics
            val short = minOf(metrics.widthPixels, metrics.heightPixels).coerceAtLeast(1)
            val long = maxOf(metrics.widthPixels, metrics.heightPixels)
            val height = (720f * long / short).toInt() / 16 * 16
            return Size(720, height.coerceAtLeast(720))
        }

        private const val VERTEX = """
            attribute vec2 aPosition;
            uniform vec2 uScale;
            uniform mat4 uTex;
            varying vec2 vCoord;
            void main() {
                gl_Position = vec4(aPosition * uScale, 0.0, 1.0);
                vCoord = (uTex * vec4(aPosition * 0.5 + 0.5, 0.0, 1.0)).xy;
            }
        """
        private const val FRAGMENT_2D = """
            precision mediump float;
            uniform sampler2D uTexture;
            varying vec2 vCoord;
            void main() { gl_FragColor = texture2D(uTexture, vCoord); }
        """
        private const val FRAGMENT_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            varying vec2 vCoord;
            void main() { gl_FragColor = texture2D(uTexture, vCoord); }
        """

        /** A bitmap's row 0 is its top; a texture's t = 0 is its bottom. */
        private val FLIP = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)

        private val QUAD: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }
    }
}
