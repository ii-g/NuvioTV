package com.nuvio.tv.sidebar.render

import android.graphics.HardwareBufferRenderer
import android.graphics.RenderNode
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import java.time.Duration
import java.util.concurrent.Executors

internal interface SidebarBackdropCapture : AutoCloseable {
    fun capture(layer: GraphicsLayer, size: IntSize)
    fun imageFor(size: IntSize): ImageBitmap?
    fun clear()
}

/** Records a reduced Compose layer on the UI thread, then filters its buffer on an EGL worker. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal class SidebarOpenGlBackdrop : SidebarBackdropCapture {
    private data class Capture(val layer: GraphicsLayer, val size: IntSize)
    private data class Frame(val image: ImageBitmap, val size: IntSize)

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "NuvioSidebarEGL") }
    private val drawScope = CanvasDrawScope()
    private var captureTarget: CaptureTarget? = null
    private var filter: SidebarOpenGlFilter? = null // Worker thread only.
    private var frame by mutableStateOf<Frame?>(null)
    private var pending: Capture? = null
    private var inFlight = false
    private var scheduled = false
    private var closed = false
    private var published = false
    private var generation = 0L

    override fun capture(layer: GraphicsLayer, size: IntSize) {
        if (closed) return
        pending = Capture(layer, size)
        scheduleCapture()
    }

    override fun imageFor(size: IntSize): ImageBitmap? = frame?.takeIf { it.size == size }?.image

    override fun clear() {
        pending = null
        frame = null
        generation++
        if (!inFlight) captureTarget?.node?.discardDisplayList()
    }

    private fun scheduleCapture() {
        if (scheduled || inFlight || pending == null) return
        scheduled = true
        ui.post {
            scheduled = false
            val capture = pending ?: return@post
            pending = null
            submit(capture)
        }
    }

    private fun submit(capture: Capture) {
        val submittedGeneration = generation
        try {
            val target = captureTarget?.takeIf { it.size == capture.size } ?: run {
                captureTarget?.close()
                captureTarget = null
                CaptureTarget(capture.size).also { captureTarget = it }
            }
            traceRender("Sidebar/glCapture") { recordScene(target, capture.layer) }
            inFlight = true
            target.renderer.obtainRenderRequest().draw(worker) { result ->
                val filtered = runCatching {
                    result.fence.use { fence ->
                        check(result.status == HardwareBufferRenderer.RenderResult.SUCCESS)
                        check(!fence.isValid || fence.await(Duration.ofSeconds(2))) {
                            "Backdrop capture did not finish"
                        }
                    }
                    val renderer = filter ?: SidebarOpenGlFilter().also { filter = it }
                    traceRender("Sidebar/glFilter") { renderer.render(target.buffer, capture.size) }
                }
                ui.post { finish(submittedGeneration, capture.size, filtered) }
            }
        } catch (error: RuntimeException) {
            inFlight = false
            disable(error)
        }
    }

    private fun recordScene(target: CaptureTarget, layer: GraphicsLayer) {
        val canvas = target.node.beginRecording()
        try {
            canvas.drawColor(android.graphics.Color.BLACK)
            drawScope.draw(
                Density(1f),
                LayoutDirection.Ltr,
                Canvas(canvas),
                Size(target.size.width.toFloat(), target.size.height.toFloat())
            ) { drawLayer(layer) }
        } finally {
            target.node.endRecording()
        }
    }

    private fun finish(submittedGeneration: Long, size: IntSize, filtered: Result<ImageBitmap>) {
        inFlight = false
        if (closed) {
            release()
            return
        }
        filtered.onFailure { error ->
            disable(error)
            return
        }
        if (submittedGeneration == generation) {
            frame = Frame(filtered.getOrThrow(), size)
            if (!published) {
                published = true
                Log.i("NuvioSidebarGPU", "OpenGL backdrop active")
            }
        } else if (pending == null) {
            captureTarget?.node?.discardDisplayList()
        }
        scheduleCapture()
    }

    private fun disable(error: Throwable) {
        Log.w("NuvioSidebarGPU", "OpenGL backdrop unavailable; using RenderEffect", error)
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        clear()
        if (!inFlight) release()
    }

    private fun release() {
        captureTarget?.close()
        captureTarget = null
        worker.execute { filter?.close() }
        worker.shutdown()
    }

    private class CaptureTarget(val size: IntSize) : AutoCloseable {
        val node = RenderNode("Sidebar OpenGL source").apply {
            setPosition(0, 0, size.width, size.height)
        }
        val buffer = createSidebarBuffer(size)
        val renderer = try {
            HardwareBufferRenderer(buffer).apply { setContentRoot(node) }
        } catch (error: RuntimeException) {
            buffer.close()
            throw error
        }

        override fun close() {
            renderer.close()
            node.discardDisplayList()
            buffer.close()
        }
    }
}
