package com.ruskcoder.messages.facetime

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Center-crops camera frames into an encoder of a different shape.
 *
 * The camera only produces its own sizes, all 16:9 or squatter, while an iPhone shows the picture
 * across a ~9:19.5 screen and fits it to the width: anything shorter than the screen came out with
 * its edge rows stretched into bars above and below. The camera draws into [inputSurface] at
 * [source]; each frame is cut down to [target]'s shape and drawn into [output].
 */
class CropRenderer(output: Surface, private val source: Size, private val target: Size) {

    private val thread = HandlerThread("CropRenderer").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texture = 0
    private lateinit var surfaceTexture: SurfaceTexture
    @Volatile private var released = false

    lateinit var inputSurface: Surface
        private set

    init {
        // Everything GL lives on the renderer's thread; wait for it to be ready before handing out
        // the input surface.
        val ready = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                setUp(output)
            } catch (e: Exception) {
                Log.e(TAG, "GL setup failed", e)
            } finally {
                ready.countDown()
            }
        }
        ready.await()
        check(::inputSurface.isInitialized) { "CropRenderer could not start" }
    }

    fun release() {
        if (released) return
        released = true
        handler.post {
            runCatching { surfaceTexture.setOnFrameAvailableListener(null) }
            runCatching { inputSurface.release() }
            runCatching { surfaceTexture.release() }
            if (program != 0) GLES20.glDeleteProgram(program)
            if (texture != 0) GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, eglSurface)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
            thread.quitSafely()
        }
    }

    private fun setUp(output: Surface) {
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
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent" }

        program = buildProgram()
        texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        surfaceTexture = SurfaceTexture(texture).apply {
            setDefaultBufferSize(source.width, source.height)
            setOnFrameAvailableListener({ draw() }, handler)
        }
        inputSurface = Surface(surfaceTexture)
    }

    private fun draw() {
        if (released) return
        // The SurfaceTexture's own transform is not used: the camera fills it with the sensor
        // rotation (and the front camera's mirror) meant for showing the picture on screen, while
        // frames must leave in sensor orientation with the rotation sent beside them. Only the
        // flip from buffer rows to GL's bottom-up texture coordinates is kept.
        surfaceTexture.updateTexImage()

        // The share of the source kept on each axis: all of one, and as much of the other as the
        // target's shape allows.
        val sourceAspect = source.width.toFloat() / source.height
        val targetAspect = target.width.toFloat() / target.height
        val keepX = if (targetAspect < sourceAspect) targetAspect / sourceAspect else 1f
        val keepY = if (targetAspect > sourceAspect) sourceAspect / targetAspect else 1f

        GLES20.glViewport(0, 0, target.width, target.height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "uKeep"), keepX, keepY)
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, QUAD)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)

        EGLExt.eglPresentationTimeANDROID(display, eglSurface, surfaceTexture.timestamp)
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    private fun buildProgram(): Int {
        fun shader(type: Int, source: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, source)
            GLES20.glCompileShader(it)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(it)}" }
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
            GLES20.glLinkProgram(it)
        }
    }

    companion object {
        private const val TAG = "CropRenderer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        // Texture coordinates come from the position, pulled in toward the centre by uKeep, with
        // y flipped: buffer row 0 is the top of the picture, texture y = 0 the bottom.
        private const val VERTEX = """
            attribute vec2 aPosition;
            uniform vec2 uKeep;
            varying vec2 vCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vec2 coord = 0.5 + aPosition * 0.5 * uKeep;
                vCoord = vec2(coord.x, 1.0 - coord.y);
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            varying vec2 vCoord;
            void main() { gl_FragColor = texture2D(uTexture, vCoord); }
        """

        private val QUAD: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }
    }
}
