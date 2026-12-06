package com.nuvio.tv.sidebar.render

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.opengl.EGL14
import android.opengl.GLES20.*
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.graphics.opengl.FrameBuffer
import androidx.graphics.opengl.egl.EGLConfigAttributes
import androidx.graphics.opengl.egl.EGLManager
import androidx.opengl.EGLExt
import androidx.opengl.EGLImageKHR
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal fun createSidebarBuffer(size: IntSize): HardwareBuffer = HardwareBuffer.create(
    size.width,
    size.height,
    HardwareBuffer.RGBA_8888,
    1,
    HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
)

/** The EGL context and its resources belong to the calling worker thread. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal class SidebarOpenGlFilter : AutoCloseable {
    private val egl = EGLManager()
    private var inputBuffer: HardwareBuffer? = null
    private var inputImage: EGLImageKHR? = null
    private var inputTexture = 0
    private var horizontalTexture = 0
    private var horizontalFramebuffer = 0
    private var horizontalSize = IntSize.Zero
    private var program = 0
    private var stepUniform = -1
    private var tintUniform = -1
    private val vertices = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    init {
        try {
            egl.initialize()
            val attributes = EGLConfigAttributes {
                include(EGLConfigAttributes.RGBA_8888)
                EGL14.EGL_SURFACE_TYPE to EGL14.EGL_PBUFFER_BIT
            }
            val config = checkNotNull(egl.loadConfig(attributes))
            check(egl.createContext(config) != EGL14.EGL_NO_CONTEXT)
            program = createProgram()
            stepUniform = glGetUniformLocation(program, "stepSize")
            tintUniform = glGetUniformLocation(program, "applyTint")
            horizontalTexture = createTexture()
            horizontalFramebuffer = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
            glDisable(GL_BLEND)
            checkGl("initializing filter")
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    /** The caller holds the capture buffer until GLES finishes reading it. */
    fun render(source: HardwareBuffer, size: IntSize): ImageBitmap {
        if (inputBuffer !== source) importSource(source)
        prepareHorizontalTarget(size)
        pass(inputTexture, 1f / size.width, 0f, applyTint = false)

        // An immutable output per published frame lets the UI retain older buffers until it releases them.
        val output = createSidebarBuffer(size)
        val target = try {
            FrameBuffer(egl.eglSpec, output)
        } catch (error: Throwable) {
            output.close()
            throw error
        }
        return target.use {
            target.makeCurrent()
            checkFramebuffer()
            pass(horizontalTexture, 0f, 1f / size.height, applyTint = true)
            glFinish()
            checkGl("finishing backdrop")
            // The bitmap retains the hardware buffer. No pixels are copied to CPU memory.
            checkNotNull(Bitmap.wrapHardwareBuffer(output, ColorSpace.get(ColorSpace.Named.SRGB)))
                .asImageBitmap()
        }
    }

    private fun importSource(source: HardwareBuffer) {
        releaseInput()
        val image = checkNotNull(egl.eglSpec.eglCreateImageFromHardwareBuffer(source))
        inputImage = image
        inputTexture = createTexture()
        EGLExt.glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, image)
        checkGl("importing the source buffer")
        inputBuffer = source
    }

    private fun prepareHorizontalTarget(size: IntSize) {
        glBindFramebuffer(GL_FRAMEBUFFER, horizontalFramebuffer)
        if (horizontalSize != size) {
            glBindTexture(GL_TEXTURE_2D, horizontalTexture)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, size.width, size.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, horizontalTexture, 0)
            checkFramebuffer()
            horizontalSize = size
        }
        glViewport(0, 0, size.width, size.height)
    }

    private fun pass(texture: Int, dx: Float, dy: Float, applyTint: Boolean) {
        glUseProgram(program)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, texture)
        glUniform2f(stepUniform, dx, dy)
        glUniform1i(tintUniform, if (applyTint) 1 else 0)
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, vertices)
        glEnableVertexAttribArray(0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(0)
    }

    private fun createProgram(): Int {
        val vertex = compile(GL_VERTEX_SHADER, """
            attribute vec2 position;
            varying vec2 uv;
            void main() {
                uv = position * 0.5 + 0.5;
                gl_Position = vec4(position, 0.0, 1.0);
            }
        """.trimIndent())
        try {
            val weights = SidebarMaterialMath.gaussianWeights()
            val taps = (-4..4).joinToString("\n") { offset ->
                "color += texture2D(scene, uv + stepSize * ${offset}.0).rgb * ${weights[offset + 4]};"
            }
            val matrix = SidebarMaterialMath.colorMatrix()
            val tintRows = (0..2).joinToString(",\n") { row ->
                val index = row * 5
                "dot(color, vec3(${matrix[index]}, ${matrix[index + 1]}, ${matrix[index + 2]})) + ${matrix[index + 4] / 255f}"
            }
            val fragment = compile(GL_FRAGMENT_SHADER, """
                precision mediump float;
                uniform sampler2D scene;
                uniform vec2 stepSize;
                uniform bool applyTint;
                varying vec2 uv;
                void main() {
                    vec3 color = vec3(0.0);
                    $taps
                    if (applyTint) color = vec3($tintRows);
                    gl_FragColor = vec4(color, 1.0);
                }
            """.trimIndent())
            try {
                val linked = glCreateProgram()
                glAttachShader(linked, vertex)
                glAttachShader(linked, fragment)
                glBindAttribLocation(linked, 0, "position")
                glLinkProgram(linked)
                val status = IntArray(1)
                glGetProgramiv(linked, GL_LINK_STATUS, status, 0)
                if (status[0] == 0) {
                    val linkLog = glGetProgramInfoLog(linked)
                    glDeleteProgram(linked)
                    error("OpenGL backdrop program did not link: $linkLog")
                }
                return linked
            } finally {
                glDeleteShader(fragment)
            }
        } finally {
            glDeleteShader(vertex)
        }
    }

    private fun compile(type: Int, source: String): Int {
        val shader = glCreateShader(type)
        glShaderSource(shader, source)
        glCompileShader(shader)
        val status = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val shaderLog = glGetShaderInfoLog(shader)
            glDeleteShader(shader)
            error("OpenGL backdrop shader did not compile: $shaderLog")
        }
        return shader
    }

    private fun createTexture(): Int {
        val texture = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, texture)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        return texture
    }

    private fun checkFramebuffer() {
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) {
            "OpenGL backdrop framebuffer is incomplete"
        }
    }

    private fun checkGl(operation: String) {
        val error = glGetError()
        check(error == GL_NO_ERROR) { "OpenGL error $error while $operation" }
    }

    private fun releaseInput() {
        if (inputTexture != 0) glDeleteTextures(1, intArrayOf(inputTexture), 0)
        inputImage?.let(egl.eglSpec::eglDestroyImageKHR)
        inputBuffer = null
        inputImage = null
        inputTexture = 0
    }

    override fun close() {
        if (egl.eglContext != EGL14.EGL_NO_CONTEXT) {
            releaseInput()
            if (program != 0) glDeleteProgram(program)
            if (horizontalTexture != 0) glDeleteTextures(1, intArrayOf(horizontalTexture), 0)
            if (horizontalFramebuffer != 0) glDeleteFramebuffers(1, intArrayOf(horizontalFramebuffer), 0)
        }
        egl.release()
    }
}
