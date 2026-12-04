package com.nuvio.tv

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20.*
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Offscreen, independent GLES 2.0 material prototype. All calls belong to one GL thread. */
internal class SidebarGlRenderer : AutoCloseable {
    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var surface = EGL14.EGL_NO_SURFACE
    private val textures = IntArray(4)
    private val framebuffer = IntArray(1)
    private var blurProgram = 0
    private var materialProgram = 0
    private var reduceProgram = 0
    private var width = 0
    private var height = 0
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0)
        }

    init {
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY)
            check(EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0))
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val attrs = intArrayOf(EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE)
            check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0)
            val config = checkNotNull(configs[0])
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT)
            surface = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE)
            check(EGL14.eglMakeCurrent(display, surface, surface, context))
            blurProgram = program(BLUR)
            materialProgram = program(MATERIAL)
            reduceProgram = program(REDUCE)
            glGenTextures(textures.size, textures, 0)
            glGenFramebuffers(1, framebuffer, 0)
            glDisable(GL_BLEND)
            glDisable(GL_DEPTH_TEST)
            glDisable(GL_DITHER)
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    /** Progressive low-pass pyramid, then a normalized nine-tap Gaussian at the coarse level. */
    fun prepare(bitmap: Bitmap) {
        width = bitmap.width
        height = bitmap.height
        glActiveTexture(GL_TEXTURE0)
        bindTexture(textures[0])
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
        // Reference material uses a coarse level near 1/32 of a 1920x1080 viewport.
        // Capture has already been reduced to at most 640 pixels by the Compose bridge.
        val targetW = (width * (60f / 640f)).roundToInt().coerceAtLeast(1)
        val targetH = (height * (60f / 640f)).roundToInt().coerceAtLeast(1)
        var inW = width
        var inH = height
        var input = textures[0]
        var next = textures[1]
        while (inW > targetW || inH > targetH) {
            val outW = maxOf(targetW, (inW + 1) / 2)
            val outH = maxOf(targetH, (inH + 1) / 2)
            allocate(next, outW, outH)
            target(next, outW, outH)
            use(reduceProgram)
            textureUniform(reduceProgram, "uImage", 0, input)
            glUniform2f(glGetUniformLocation(reduceProgram, "uStep"), 0.5f / inW, 0.5f / inH)
            draw(reduceProgram)
            input = next
            next = if (next == textures[1]) textures[2] else textures[1]
            inW = outW
            inH = outH
        }
        allocate(next, inW, inH)
        blur(input, next, inW, inH, 1f / inW, 0f)
        // No input/output aliasing on any pass. The final coarse texture is always slot 0.
        allocate(textures[0], inW, inH)
        blur(next, textures[0], inW, inH, 0f, 1f / inH)
        check(glGetError() == GL_NO_ERROR) { "GL backdrop pyramid failed" }
    }

    /** Region is in top-left normalized source coordinates; material is sampled from the pyramid. */
    fun render(x: Float, y: Float, w: Float, h: Float, compact: Boolean): Bitmap {
        val outW = (w * width).roundToInt().coerceIn(1, width)
        val outH = (h * height).roundToInt().coerceIn(1, height)
        allocate(textures[3], outW, outH)
        target(textures[3], outW, outH)
        use(materialProgram)
        textureUniform(materialProgram, "uBlur", 0, textures[0])
        glUniform4f(glGetUniformLocation(materialProgram, "uRect"), x, y, w, h)
        draw(materialProgram)
        val buffer = ByteBuffer.allocateDirect(outW * outH * 4)
        glReadPixels(0, 0, outW, outH, GL_RGBA, GL_UNSIGNED_BYTE, buffer)
        check(glGetError() == GL_NO_ERROR) { "GL material pass failed" }
        buffer.rewind()
        val pixels = IntArray(outW * outH) {
            val r = buffer.get().toInt() and 255
            val g = buffer.get().toInt() and 255
            val b = buffer.get().toInt() and 255
            buffer.get()
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun allocate(texture: Int, w: Int, h: Int) {
        glActiveTexture(GL_TEXTURE0)
        bindTexture(texture)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
    }

    private fun blur(input: Int, output: Int, w: Int, h: Int, dx: Float, dy: Float) {
        target(output, w, h)
        use(blurProgram)
        textureUniform(blurProgram, "uImage", 0, input)
        glUniform2f(glGetUniformLocation(blurProgram, "uStep"), dx, dy)
        draw(blurProgram)
    }

    private fun target(texture: Int, w: Int, h: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
        glViewport(0, 0, w, h)
    }

    private fun bindTexture(texture: Int) {
        glBindTexture(GL_TEXTURE_2D, texture)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    }

    private fun textureUniform(program: Int, name: String, unit: Int, texture: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, texture)
        glUniform1i(glGetUniformLocation(program, name), unit)
    }

    private fun use(program: Int) { glUseProgram(program) }

    private fun draw(program: Int) {
        val pos = glGetAttribLocation(program, "aPos")
        val uv = glGetAttribLocation(program, "aUv")
        vertices.position(0)
        glEnableVertexAttribArray(pos)
        glVertexAttribPointer(pos, 2, GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        glEnableVertexAttribArray(uv)
        glVertexAttribPointer(uv, 2, GL_FLOAT, false, 16, vertices)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        glDisableVertexAttribArray(pos)
        glDisableVertexAttribArray(uv)
    }

    private fun compile(type: Int, source: String): Int {
        val shader = glCreateShader(type)
        glShaderSource(shader, source)
        glCompileShader(shader)
        val ok = IntArray(1)
        glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = glGetShaderInfoLog(shader)
            glDeleteShader(shader)
            error("Sidebar shader: " + log)
        }
        return shader
    }

    private fun program(fragment: String): Int {
        val vertex = compile(GL_VERTEX_SHADER, VERTEX)
        var frag = 0
        var p = 0
        try {
            frag = compile(GL_FRAGMENT_SHADER, fragment)
            p = glCreateProgram()
            glAttachShader(p, vertex)
            glAttachShader(p, frag)
            glLinkProgram(p)
            val ok = IntArray(1)
            glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { glGetProgramInfoLog(p) }
            return p
        } catch (t: Throwable) {
            if (p != 0) glDeleteProgram(p)
            throw t
        } finally {
            glDeleteShader(vertex)
            if (frag != 0) glDeleteShader(frag)
        }
    }

    override fun close() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (context != EGL14.EGL_NO_CONTEXT && surface != EGL14.EGL_NO_SURFACE &&
            EGL14.eglMakeCurrent(display, surface, surface, context)) {
            if (blurProgram != 0) glDeleteProgram(blurProgram)
            if (materialProgram != 0) glDeleteProgram(materialProgram)
            if (reduceProgram != 0) glDeleteProgram(reduceProgram)
            glDeleteTextures(textures.size, textures, 0)
            glDeleteFramebuffers(1, framebuffer, 0)
        }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        EGL14.eglReleaseThread()
        display = EGL14.EGL_NO_DISPLAY
    }

    private companion object {
        const val VERTEX = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            varying mediump vec2 vUv;
            void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }
        """
        const val REDUCE = """
            precision mediump float;
            uniform sampler2D uImage;
            uniform vec2 uStep;
            varying mediump vec2 vUv;
            void main() {
                vec3 c = texture2D(uImage, vUv + vec2(-uStep.x,-uStep.y)).rgb;
                c += texture2D(uImage, vUv + vec2(uStep.x,-uStep.y)).rgb;
                c += texture2D(uImage, vUv + vec2(-uStep.x,uStep.y)).rgb;
                c += texture2D(uImage, vUv + vec2(uStep.x,uStep.y)).rgb;
                gl_FragColor = vec4(c * 0.25, 1.0);
            }
        """
        // Independent normalized Gaussian, sigma sqrt(6), bilinear paired taps.
        const val BLUR = """
            precision mediump float;
            uniform sampler2D uImage;
            uniform vec2 uStep;
            varying mediump vec2 vUv;
            void main() {
                vec3 c = texture2D(uImage, vUv).rgb * 0.174062;
                c += (texture2D(uImage, vUv + uStep * 1.4378235).rgb +
                      texture2D(uImage, vUv - uStep * 1.4378235).rgb) * 0.284866;
                c += (texture2D(uImage, vUv + uStep * 3.358166).rgb +
                      texture2D(uImage, vUv - uStep * 3.358166).rgb) * 0.128103;
                gl_FragColor = vec4(c, 1.0);
            }
        """
        // Matrix constructor is column-major. All three rows have neutral gain 0.502.
        // Reference-derived constants; material composition is independently implemented.
        const val MATERIAL = """
            precision mediump float;
            uniform sampler2D uBlur;
            uniform vec4 uRect;
            varying mediump vec2 vUv;
            void main() {
                vec3 c = texture2D(uBlur, uRect.xy + vUv * uRect.zw).rgb;
                mat3 colorMatrix = mat3(0.634,-0.066,-0.066,
                                       -0.120,0.580,-0.120,
                                       -0.012,-0.012,0.688);
                vec3 dark = colorMatrix * c + vec3(0.05882353);
                // Stable low-amplitude ordered dithering, no procedural grain or refraction.
                float x = mod(gl_FragCoord.x, 2.0);
                float y = mod(gl_FragCoord.y, 2.0);
                float d = (mod(2.0*x + 3.0*y, 4.0) - 1.5) / 1020.0;
                gl_FragColor = vec4(clamp(dark + vec3(d), 0.0, 1.0), 1.0);
            }
        """
    }
}
