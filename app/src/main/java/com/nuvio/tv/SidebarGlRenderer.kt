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
    private var lensProgram = 0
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
            lensProgram = program(LENS)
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

    /** Upload a downsampled frame and blur it separably, once for both menu surfaces. */
    fun prepare(bitmap: Bitmap) {
        if (width != bitmap.width || height != bitmap.height) {
            width = bitmap.width
            height = bitmap.height
            for (i in textures.indices) {
                bindTexture(textures[i])
                if (i != 0) glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height,
                    0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            }
        }
        glActiveTexture(GL_TEXTURE0)
        bindTexture(textures[0])
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
        // Begin with adjacent texels so wide taps never create duplicate text silhouettes.
        // Increasing the radius only after the previous pass has removed high frequencies
        // approximates a continuous, broad Gaussian with inexpensive five-tap shaders.
        val scale = width / 640f
        var input = textures[0]
        for (radius in floatArrayOf(1f, 2f, 4f, 8f)) {
            val step = (radius * scale).coerceAtLeast(1f)
            blur(input, textures[1], step / width, 0f)
            blur(textures[1], textures[2], 0f, step / height)
            input = textures[2]
        }
        check(glGetError() == GL_NO_ERROR) { "GL backdrop pass failed" }
    }

    /** Region is in top-left normalized source coordinates. Read back only the glass region. */
    fun render(x: Float, y: Float, w: Float, h: Float, compact: Boolean): Bitmap {
        val outW = (w * width).roundToInt().coerceIn(1, width)
        val outH = (h * height).roundToInt().coerceIn(1, height)
        target(textures[3], outW, outH)
        use(lensProgram)
        textureUniform(lensProgram, "uBlur", 0, textures[2])
        glUniform4f(glGetUniformLocation(lensProgram, "uRect"), x, y, w, h)
        glUniform2f(glGetUniformLocation(lensProgram, "uSize"), outW.toFloat(), outH.toFloat())
        glUniform2f(glGetUniformLocation(lensProgram, "uFrame"), width.toFloat(), height.toFloat())
        val radius = if (compact) outH / 2f else width * (52f / 1920f)
        glUniform1f(glGetUniformLocation(lensProgram, "uRadius"), radius.coerceAtLeast(1f))
        draw(lensProgram)
        val buffer = ByteBuffer.allocateDirect(outW * outH * 4)
        glReadPixels(0, 0, outW, outH, GL_RGBA, GL_UNSIGNED_BYTE, buffer)
        check(glGetError() == GL_NO_ERROR) { "GL lens pass failed" }
        buffer.rewind()
        // Texture row zero is the source bitmap's top row throughout the offscreen passes.
        val pixels = IntArray(outW * outH) {
            val r = buffer.get().toInt() and 255
            val g = buffer.get().toInt() and 255
            val b = buffer.get().toInt() and 255
            buffer.get()
            (255 shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun blur(input: Int, output: Int, dx: Float, dy: Float) {
        target(output, width, height)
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
            if (lensProgram != 0) glDeleteProgram(lensProgram)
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
        const val BLUR = """
            precision mediump float;
            uniform sampler2D uImage;
            uniform vec2 uStep;
            varying mediump vec2 vUv;
            void main() {
                vec4 c = texture2D(uImage, vUv) * 0.227027;
                c += (texture2D(uImage, vUv + uStep * 1.384615) +
                      texture2D(uImage, vUv - uStep * 1.384615)) * 0.316216;
                c += (texture2D(uImage, vUv + uStep * 3.230769) +
                      texture2D(uImage, vUv - uStep * 3.230769)) * 0.070270;
                gl_FragColor = vec4(c.rgb, 1.0);
            }
        """
        const val LENS = """
            precision mediump float;
            uniform sampler2D uBlur;
            uniform vec4 uRect;
            uniform vec2 uSize;
            uniform vec2 uFrame;
            uniform float uRadius;
            varying mediump vec2 vUv;
            float sd(vec2 p) {
                vec2 b = max(uSize * 0.5 - vec2(uRadius), vec2(0.0));
                vec2 q = abs(p) - b;
                return length(max(q, vec2(0.0))) + min(max(q.x,q.y),0.0) - uRadius;
            }
            void main() {
                vec2 p = (vUv - 0.5) * uSize;
                float d = sd(p);
                vec2 n = vec2(sd(p + vec2(1.0,0.0)) - sd(p - vec2(1.0,0.0)),
                              sd(p + vec2(0.0,1.0)) - sd(p - vec2(0.0,1.0)));
                n /= max(length(n), 0.001);
                float bevel = 1.0 - smoothstep(0.0, max(2.0,uRadius * 0.65), -d);
                vec2 uv = uRect.xy + vUv * uRect.zw;
                vec2 bent = clamp(uv - n * bevel * bevel * (uRadius * 0.20) / uFrame,
                                  vec2(0.0), vec2(1.0));
                // Refract the frosted image only. Never mix readable raw content back in.
                vec3 col = texture2D(uBlur, bent).rgb;
                float glint = pow(bevel, 4.0) * (0.012 + 0.025 * max(0.0, dot(n, vec2(-0.6,-0.8))));
                gl_FragColor = vec4(clamp(col + glint, 0.0, 1.0), 1.0);
            }
        """
    }
}
