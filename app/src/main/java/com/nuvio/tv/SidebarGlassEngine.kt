package com.nuvio.tv

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal data class GlassRegion(val x: Float, val y: Float, val w: Float, val h: Float, val compact: Boolean)

/**
 * Records only the navigation content, not the glass overlay. EGL work runs on its
 * own thread, with downsampled textures and bounded capture cadence.
 */
internal class SidebarGlassEngine(private val layer: GraphicsLayer) {
    var source: LayoutCoordinates? = null
    private var expandedTarget: LayoutCoordinates? = null
    private var compactTarget: LayoutCoordinates? = null
    private var expandedFrame by mutableStateOf<ImageBitmap?>(null)
    private var compactFrame by mutableStateOf<ImageBitmap?>(null)
    var failed by mutableStateOf(false)
        private set

    fun frame(compact: Boolean): ImageBitmap? = if (compact) compactFrame else expandedFrame

    fun target(compact: Boolean, coordinates: LayoutCoordinates?) {
        if (compact) {
            compactTarget = coordinates
            if (coordinates == null) compactFrame = null
        } else {
            expandedTarget = coordinates
            if (coordinates == null) expandedFrame = null
        }
    }

    fun clear() {
        expandedFrame = null
        compactFrame = null
    }

    fun sourceModifier(): Modifier = Modifier
        .onGloballyPositioned { source = it }
        .drawWithContent {
            if (failed) {
                drawContent()
            } else {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }
        }

    private fun region(compact: Boolean): GlassRegion? {
        val src = source?.takeIf { it.isAttached } ?: return null
        val dst = (if (compact) compactTarget else expandedTarget)?.takeIf { it.isAttached } ?: return null
        val sw = src.size.width.toFloat()
        val sh = src.size.height.toFloat()
        if (sw <= 0 || sh <= 0 || dst.size.width <= 0 || dst.size.height <= 0) return null
        val start = src.localPositionOf(dst, Offset.Zero)
        val end = src.localPositionOf(dst, Offset(dst.size.width.toFloat(), dst.size.height.toFloat()))
        val x = (start.x / sw).coerceIn(0f, 1f)
        val y = (start.y / sh).coerceIn(0f, 1f)
        val w = (end.x / sw).coerceIn(x, 1f) - x
        val h = (end.y / sh).coerceIn(y, 1f) - y
        if (w < 0.005f || h < 0.005f) return null
        return GlassRegion(x, y, w, h, compact)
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
                val regions = listOfNotNull(region(false), region(true))
                if (regions.isEmpty() || layer.size.width <= 0 || layer.size.height <= 0) {
                    delay(80)
                    continue
                }
                val snapshot = layer.toImageBitmap().asAndroidBitmap()
                try {
                    val results = withContext(dispatcher) {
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
                            regions.map { r ->
                                r.compact to gl.render(r.x, r.y, r.w, r.h, r.compact).asImageBitmap()
                            }
                        } finally {
                            if (upload !== scaled) upload.recycle()
                            if (scaled !== snapshot) scaled.recycle()
                        }
                    }
                    if (!reportedFirstFrame && results.isNotEmpty()) {
                        Log.i("NuvioSidebarGL", "Optical material active: continuous multi-pass blur")
                        reportedFirstFrame = true
                    }
                    for ((compact, image) in results) {
                        if (compact && compactTarget?.isAttached == true) compactFrame = image
                        if (!compact && expandedTarget?.isAttached == true) expandedFrame = image
                    }
                } finally {
                    snapshot.recycle()
                }
                // 5 fps maximum for this prototype; UI and focus animation remain independent.
                delay(200)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            failed = true
            clear()
            Log.w("NuvioSidebarGL", "Optical backend unavailable; using glass fallback", error)
        } finally {
            withContext(NonCancellable + dispatcher) { renderer?.close() }
            dispatcher.close()
            clear()
        }
    }
}

@Composable
internal fun rememberSidebarGlassEngine(enabled: Boolean): SidebarGlassEngine {
    val layer = rememberGraphicsLayer()
    val engine = remember(layer) { SidebarGlassEngine(layer) }
    LaunchedEffect(engine, enabled) {
        if (enabled) engine.run() else engine.clear()
    }
    return engine
}

/** Only the material pixels are affected; text, focus and icons stay native Compose. */
@Composable
internal fun Modifier.glassOpticalBackdrop(engine: SidebarGlassEngine, compact: Boolean): Modifier {
    DisposableEffect(engine, compact) {
        onDispose { engine.target(compact, null) }
    }
    return this
        .onGloballyPositioned { engine.target(compact, it) }
        .drawWithContent {
            engine.frame(compact)?.let { image ->
                if (size.width > 0f && size.height > 0f) {
                    drawImage(image, dstSize = IntSize(
                        size.width.roundToInt().coerceAtLeast(1),
                        size.height.roundToInt().coerceAtLeast(1)
                    ))
                }
            }
            drawContent()
        }
}
