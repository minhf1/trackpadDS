package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Render all tiles from the same projection frame. No screen readback or per-tile virtual display. */
internal class MirrorMosaic(
    context: Context,
    private val session: MirrorSession,
    private val sourceW: Int,
    private val sourceH: Int
) : GLSurfaceView(context), GLSurfaceView.Renderer {
    private val pending = AtomicBoolean()
    private val transform = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); rewind() }
    private var program = 0
    private var sourceLoc = 0
    private var destLoc = 0
    private var transformLoc = 0
    private var hasFrame = false
    private var texture: SurfaceTexture? = null
    private var input: Surface? = null
    @Volatile private var closed = false
    @Volatile private var scene: List<PlacedTile> = emptyList()
    private var outW = 1
    private var outH = 1

    init {
        setEGLContextClientVersion(2)
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun show(regions: List<PlacedTile>) {
        scene = regions
        requestRender()
    }

    private fun releaseInput() {
        input?.let { session.detach(it); it.release() }
        input = null
        texture?.release()
        texture = null
    }

    override fun onDetachedFromWindow() {
        closed = true
        super.onDetachedFromWindow() // Stops the GL thread before releasing the input.
        releaseInput()
    }

    private fun shader(type: Int, code: String): Int {
        val shader = glCreateShader(type)
        glShaderSource(shader, code)
        glCompileShader(shader)
        val ok = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { glGetShaderInfoLog(shader) }
        return shader
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val vertex = shader(GL_VERTEX_SHADER, """
            attribute vec2 point;
            uniform vec4 src;
            uniform vec4 dst;
            uniform mat4 transform;
            varying vec2 samplePoint;
            void main() {
                vec2 pos = dst.xy + point * dst.zw;
                gl_Position = vec4(pos.x * 2.0 - 1.0, 1.0 - pos.y * 2.0, 0.0, 1.0);
                // Crop coordinates start at the top. SurfaceTexture expects bottom-origin UVs.
                vec2 uv = src.xy + point * src.zw;
                samplePoint = (transform * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
            }
        """)
        val fragment = shader(GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 samplePoint;
            uniform samplerExternalOES image;
            void main() { gl_FragColor = texture2D(image, samplePoint); }
        """)
        program = glCreateProgram()
        glAttachShader(program, vertex)
        glAttachShader(program, fragment)
        glLinkProgram(program)
        glDeleteShader(vertex)
        glDeleteShader(fragment)
        val ok = IntArray(1)
        glGetProgramiv(program, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        val point = glGetAttribLocation(program, "point")
        glEnableVertexAttribArray(point)
        glVertexAttribPointer(point, 2, GL_FLOAT, false, 0, quad)
        sourceLoc = glGetUniformLocation(program, "src")
        destLoc = glGetUniformLocation(program, "dst")
        transformLoc = glGetUniformLocation(program, "transform")
        val id = IntArray(1)
        glGenTextures(1, id, 0)
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, id[0])
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        hasFrame = false
        pending.set(false)
        val feed = SurfaceTexture(id[0])
        feed.setDefaultBufferSize(sourceW, sourceH)
        feed.setOnFrameAvailableListener {
            if (!closed && pending.compareAndSet(false, true)) requestRender()
        }
        post {
            if (closed) {
                feed.release()
            } else {
                releaseInput()
                texture = feed
                input = Surface(feed).also { session.attach(it) }
            }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        outW = width.coerceAtLeast(1)
        outH = height.coerceAtLeast(1)
        glViewport(0, 0, outW, outH)
    }

    override fun onDrawFrame(gl: GL10?) {
        glClearColor(0f, 0f, 0f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        if (pending.getAndSet(false)) {
            val feed = texture ?: return
            feed.updateTexImage()
            feed.getTransformMatrix(transform)
            hasFrame = true
        }
        if (!hasFrame) return
        glUniformMatrix4fv(transformLoc, 1, false, transform, 0)
        for ((source, frame) in scene) {
            glUniform4f(sourceLoc, source.left, source.top, source.width, source.height)
            glUniform4f(destLoc, frame.left / outW, frame.top / outH, frame.width / outW, frame.height / outH)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
    }
}
