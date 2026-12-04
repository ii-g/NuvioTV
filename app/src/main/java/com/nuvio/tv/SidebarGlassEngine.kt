package com.nuvio.tv

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal data class GlassRegion(val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * Record only content behind the navigation layer. Produce one full-screen material
 * frame, then crop it at draw time. The morph never stretches an old panel crop.
 */
internal class SidebarGlassEngine(private val layer: GraphicsLayer) {
    private var source: LayoutCoordinates? = null
    private var surface: LayoutCoordinates? = null
    private var region by mutableStateOf<GlassRegion?>(null)
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    var pauseCapture by mutableStateOf(false)
    var failed by mutableStateOf(false)
        private set

    fun target(coordinates: LayoutCoordinates?) {
        surface = coordinates
        updateRegion()
    }

    private fun updateRegion() {
        val src = source?.takeIf { it.isAttached }
        val dst = surface?.takeIf { it.isAttached }
        if (src == null || dst == null || src.size.width <= 0 || src.size.height <= 0 ||
            dst.size.width <= 0 || dst.size.height <= 0) {
            region = null
            return
        }
        val sw = src.size.width.toFloat()
        val sh = src.size.height.toFloat()
        val start = src.localPositionOf(dst, Offset.Zero)
        val end = src.localPositionOf(dst, Offset(dst.size.width.toFloat(), dst.size.height.toFloat()))
        val x = (start.x / sw).coerceIn(0f, 1f)
        val y = (start.y / sh).coerceIn(0f, 1f)
        val w = (end.x / sw).coerceIn(x, 1f) - x
        val h = (end.y / sh).coerceIn(y, 1f) - y
        region = if (w > 0f && h > 0f) GlassRegion(x, y, w, h) else null
    }

    fun currentRegion(): GlassRegion? = region
    fun clear() { frame = null }

    fun sourceModifier(): Modifier = Modifier
        .onGloballyPositioned { source = it; updateRegion() }
        .drawWithContent {
            if (failed || (pauseCapture && frame != null)) drawContent()
            else {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }
        }

    suspend fun run() {
        val dispatcher = Executors.newSingleThreadExecutor { task ->
            Thread(task, "NuvioSidebarGL")
        }.asCoroutineDispatcher()
        var renderer: SidebarGlRenderer? = null
        var reportedFirstFrame = false
        failed = false
        try {
            while (kotlin.coroutines.coroutineContext.isActive) {
                if (region == null || layer.size.width <= 0 || layer.size.height <= 0) {
                    delay(80)
                    continue
                }
                // Do not read back a full-screen bitmap during animation, including first capture.
                // The material fallback remains visible until the transition settles.
                if (pauseCapture) {
                    delay(32)
                    continue
                }
                val snapshot = layer.toImageBitmap().asAndroidBitmap()
                try {
                    val result = withContext(dispatcher) {
                        val gl = renderer ?: SidebarGlRenderer().also { renderer = it }
                        val scale = minOf(1f, 640f / maxOf(snapshot.width, snapshot.height))
                        val w = (snapshot.width * scale).roundToInt().coerceAtLeast(1)
                        val h = (snapshot.height * scale).roundToInt().coerceAtLeast(1)
                        val scaled = Bitmap.createScaledBitmap(snapshot, w, h, true)
                        var upload = scaled
                        try {
                            if (scaled.config != Bitmap.Config.ARGB_8888) {
                                upload = checkNotNull(scaled.copy(Bitmap.Config.ARGB_8888, false))
                            }
                            gl.prepare(upload)
                            gl.render(0f, 0f, 1f, 1f, false).asImageBitmap()
                        } finally {
                            if (upload !== scaled) upload.recycle()
                            if (scaled !== snapshot) scaled.recycle()
                        }
                    }
                    if (!reportedFirstFrame) {
                        Log.i("NuvioSidebarGL", "Dark material active: shared pyramid and color transform")
                        reportedFirstFrame = true
                    }
                    if (surface?.isAttached == true) frame = result
                } finally {
                    snapshot.recycle()
                }
                // Full-scene material updates remain bounded; crop and morph run at UI frame rate.
                delay(200)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failed = true
            clear()
            Log.w("NuvioSidebarGL", "Material backend unavailable; using glass fallback", error)
        } finally {
            try {
                withContext(NonCancellable + dispatcher) { renderer?.close() }
            } finally {
                dispatcher.close()
                clear()
            }
        }
    }
}

@Composable
internal fun rememberSidebarGlassEngine(enabled: Boolean, pauseCapture: Boolean = false): SidebarGlassEngine {
    val layer = rememberGraphicsLayer()
    val engine = remember(layer) { SidebarGlassEngine(layer) }
    SideEffect { engine.pauseCapture = pauseCapture }
    LaunchedEffect(engine, enabled) {
        if (enabled) engine.run() else engine.clear()
    }
    return engine
}

@Composable
internal fun Modifier.glassOpticalBackdrop(engine: SidebarGlassEngine): Modifier {
    DisposableEffect(engine) { onDispose { engine.target(null) } }
    return this
        .onGloballyPositioned { engine.target(it) }
        .drawWithContent {
            val image = engine.frame
            val r = engine.currentRegion()
            if (image != null && r != null && size.width > 0f && size.height > 0f) {
                val x = (r.x * image.width).roundToInt().coerceIn(0, image.width - 1)
                val y = (r.y * image.height).roundToInt().coerceIn(0, image.height - 1)
                val right = ((r.x + r.w) * image.width).roundToInt().coerceIn(x + 1, image.width)
                val bottom = ((r.y + r.h) * image.height).roundToInt().coerceIn(y + 1, image.height)
                drawImage(image, srcOffset = IntOffset(x, y), srcSize = IntSize(right - x, bottom - y),
                    dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)))
            }
            drawContent()
        }
}
