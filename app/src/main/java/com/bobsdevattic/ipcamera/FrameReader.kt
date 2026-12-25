package com.bobsdevattic.ipcamera

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Receives a decoder's pictures on [surface] and copies them into bitmaps with the graphics chip.
 *
 * Reading the decoder's memory directly, as ImageReader does, is not safe: some phones decode into
 * a private format, and Android ends the whole app when its planes are asked for.
 *
 * [onFrame] runs on [handler]'s thread for every picture, and only there may [bitmap] be called.
 */
class FrameReader(
    private val handler: Handler,
    private val onFrame: (FrameReader) -> Unit,
    private val onError: (RuntimeException) -> Unit,
) {
    // Not attached to any graphics context yet, so it can be made on any thread.
    private val texture = SurfaceTexture(false)
    val surface = Surface(texture)

    // Used only on the handler's thread.
    private var gl: FrameCopier? = null
    private var closed = false

    init {
        texture.setOnFrameAvailableListener({ receive() }, handler)
    }

    private fun receive() {
        if (closed) return
        try {
            val copier = gl ?: FrameCopier().also {
                gl = it
                texture.attachToGLContext(it.input)
            }
            // Always done, so that the decoder gets its buffers back.
            copier.makeCurrent()
            texture.updateTexImage()
            onFrame(this)
        } catch (e: RuntimeException) {
            onError(e)
        }
    }

    /** The latest picture, scaled to [width] by [height]. */
    fun bitmap(width: Int, height: Int, flipHorizontal: Boolean, flipVertical: Boolean): Bitmap {
        val transform = FloatArray(16)
        texture.getTransformMatrix(transform)
        return checkNotNull(gl).copy(transform, width, height, flipHorizontal, flipVertical)
    }

    /** Call after the player has let go of [surface]. */
    fun close() {
        handler.post {
            closed = true
            surface.release()
            texture.release()
            gl?.close()
            gl = null
        }
    }
}

/** The corners of the picture to draw, in the order of a triangle strip, as x and y from 0 to 1. */
fun pictureCorners(flipHorizontal: Boolean, flipVertical: Boolean): FloatArray {
    val left = if (flipHorizontal) 1f else 0f
    // Pictures start at the bottom in OpenGL and at the top in a bitmap, so upright means turned over.
    val first = if (flipVertical) 0f else 1f
    return floatArrayOf(left, first, 1 - left, first, left, 1 - first, 1 - left, 1 - first)
}

/** A graphics context without a screen. Everything must be called on one thread. */
private class FrameCopier {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var target: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0

    /** The texture that the decoder's pictures appear in. */
    val input: Int

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "no graphics display" }
        try {
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val wanted = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "no graphics configuration"
            }
            context = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(context != EGL14.EGL_NO_CONTEXT) { "no graphics context" }
            target = EGL14.eglCreatePbufferSurface(
                display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            check(target != EGL14.EGL_NO_SURFACE) { "no graphics surface" }
            makeCurrent()
            program = link()
            input = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        } catch (e: RuntimeException) {
            close()
            throw e
        }
    }

    fun makeCurrent() = check(EGL14.eglMakeCurrent(display, target, target, context)) { "graphics context lost" }

    fun copy(transform: FloatArray, width: Int, height: Int, flipHorizontal: Boolean, flipVertical: Boolean): Bitmap {
        val pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        val output = newTexture(GLES20.GL_TEXTURE_2D)
        val frame = IntArray(1)
        GLES20.glGenFramebuffers(1, frame, 0)
        try {
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frame[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, output, 0,
            )
            check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                "the picture is too large to copy"
            }
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, input)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "transform"), 1, false, transform, 0)
            attribute("position", floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            attribute("corner", pictureCorners(flipHorizontal, flipVertical))
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            val error = GLES20.glGetError()
            check(error == GLES20.GL_NO_ERROR) { "graphics error $error" }
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glDeleteFramebuffers(1, frame, 0)
            GLES20.glDeleteTextures(1, intArrayOf(output), 0)
        }
        pixels.rewind()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
    }

    fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (target != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, target)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }

    private fun attribute(name: String, values: FloatArray) {
        val data = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(values).rewind()
        val location = GLES20.glGetAttribLocation(program, name)
        GLES20.glEnableVertexAttribArray(location)
        GLES20.glVertexAttribPointer(location, 2, GLES20.GL_FLOAT, false, 0, data)
    }

    private fun newTexture(kind: Int): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(kind, id[0])
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id[0]
    }

    private fun link(): Int {
        val created = GLES20.glCreateProgram()
        GLES20.glAttachShader(created, compile(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(created, compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES20.glLinkProgram(created)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(created, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "the graphics program did not link" }
        return created
    }

    private fun compile(kind: Int, source: String): Int {
        val shader = GLES20.glCreateShader(kind)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        check(compiled[0] != 0) { "the graphics program did not compile" }
        return shader
    }

    private companion object {
        const val VERTEX = """
            attribute vec4 position;
            attribute vec4 corner;
            uniform mat4 transform;
            varying vec2 place;
            void main() {
                gl_Position = position;
                place = (transform * vec4(corner.xy, 0.0, 1.0)).xy;
            }
        """
        const val FRAGMENT = """#extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES picture;
            varying vec2 place;
            void main() { gl_FragColor = vec4(texture2D(picture, place).rgb, 1.0); }
        """
    }
}
