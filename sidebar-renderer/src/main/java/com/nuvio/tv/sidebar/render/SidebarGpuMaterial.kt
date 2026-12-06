package com.nuvio.tv.sidebar.render

import android.os.Build
import android.os.Trace
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

const val DEFAULT_SIDEBAR_BLUR_RADIUS = 90f

@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
val supportsModernSidebarBlur: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** Shares a GPU-filtered scene between backdrop consumers inside the same Compose hierarchy. */
class SidebarGpuMaterial internal constructor(
    private val sourceLayer: GraphicsLayer,
    private val pyramid: List<GraphicsLayer>,
    private val horizontalBlurLayer: GraphicsLayer,
    private val blurredLayer: GraphicsLayer,
    private val materialLayer: GraphicsLayer,
    private val radius: Float,
    private val materialEffect: RenderEffect,
    private val openGl: SidebarBackdropCapture?
) {
    private data class BackdropSize(val source: IntSize, val reduced: IntSize, val reducedLayer: GraphicsLayer)

    private var sourceCoordinates by mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy())
    private var preparedSize: BackdropSize? = null
    private var visibleBackdrop by mutableStateOf<BackdropSize?>(null)
    private var sourceRecorded = false
    private var failed = false

    @get:VisibleForTesting
    var usesSeparateReferenceAxes = false
        private set

    @get:VisibleForTesting
    var pyramidRecordCount = 0
        private set

    internal fun sourceModifier(active: State<Boolean>): Modifier = Modifier
        .onGloballyPositioned { sourceCoordinates = it }
        .drawWithContent {
            if (!active.value) {
                if (sourceRecorded) {
                    // Release references to the live scene while retaining the render targets.
                    sourceLayer.record(size = IntSize(1, 1)) { }
                    sourceRecorded = false
                    visibleBackdrop = null
                    openGl?.clear()
                }
                drawContent()
                return@drawWithContent
            }
            if (!supportsModernSidebarBlur || failed || !drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
                size.width <= 0f || size.height <= 0f
            ) {
                visibleBackdrop = null
                openGl?.clear()
                drawContent()
                return@drawWithContent
            }

            val dimensions = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
            traceRender("Sidebar/sourceRecord") {
                sourceLayer.record(size = dimensions) { this@drawWithContent.drawContent() }
            }
            sourceRecorded = true
            drawLayer(sourceLayer)

            try {
                if (preparedSize?.source != dimensions) {
                    openGl?.clear()
                    preparedSize = traceRender("Sidebar/buildPyramid") { prepareBackdrop(dimensions) }
                }
                visibleBackdrop = preparedSize
                preparedSize?.let { openGl?.capture(it.reducedLayer, it.reduced) }
            } catch (error: RuntimeException) {
                disableBackdrop(error)
            }
        }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun DrawScope.prepareBackdrop(dimensions: IntSize): BackdropSize {
        var input = sourceLayer
        var inputSize = dimensions
        SidebarMaterialMath.sizes(dimensions.width, dimensions.height, radius).forEachIndexed { index, outputSize ->
            val output = pyramid[index]
            val previous = input
            val sx = outputSize.width.toFloat() / inputSize.width
            val sy = outputSize.height.toFloat() / inputSize.height
            output.compositingStrategy = CompositingStrategy.Offscreen
            output.clip = true
            output.record(size = outputSize) {
                drawRect(Color.Black)
                scale(sx, sy, pivot = Offset.Zero) { drawLayer(previous) }
            }
            input = output
            inputSize = outputSize
        }

        val axes = SidebarGpuEffects.separateReferenceAxes(inputSize)
        usesSeparateReferenceAxes = axes != null
        if (axes != null) {
            // Separate layer passes avoid a chained runtime shader on the same RenderNode.
            recordEffectLayer(horizontalBlurLayer, input, inputSize, axes.first)
            recordEffectLayer(blurredLayer, horizontalBlurLayer, inputSize, axes.second)
        } else {
            recordEffectLayer(blurredLayer, input, inputSize, SidebarGpuEffects.positionStableBlur())
        }
        // The material pass belongs to the shared reduced scene. Panels only transform and clip it.
        recordEffectLayer(materialLayer, blurredLayer, inputSize, materialEffect)
        pyramidRecordCount++
        return BackdropSize(dimensions, inputSize, input)
    }

    private fun DrawScope.recordEffectLayer(
        output: GraphicsLayer,
        input: GraphicsLayer,
        size: IntSize,
        effect: RenderEffect
    ) {
        output.compositingStrategy = CompositingStrategy.Offscreen
        output.clip = true
        output.renderEffect = effect
        output.record(size = size) {
            drawRect(Color.Black)
            drawLayer(input)
        }
    }

    internal fun DrawScope.drawBackdrop(target: LayoutCoordinates?) {
        val backdrop = visibleBackdrop ?: return
        val source = sourceCoordinates?.takeIf { it.isAttached } ?: return
        val destination = target?.takeIf { it.isAttached } ?: return
        if (failed || !drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
            source.size.width <= 0 || source.size.height <= 0 || size.width <= 0f || size.height <= 0f
        ) return

        val start = source.localPositionOf(destination, Offset.Zero)
        val end = source.localPositionOf(destination, Offset(size.width, size.height))
        val extent = end - start
        if (!start.x.isFinite() || !start.y.isFinite() || !extent.x.isFinite() ||
            !extent.y.isFinite() || extent.x <= 0f || extent.y <= 0f
        ) return

        val sx = size.width / extent.x
        val sy = size.height / extent.y
        val glFrame = openGl?.imageFor(backdrop.reduced)
        try {
            clipRect {
                if (start.x < 0f || start.y < 0f || end.x > backdrop.source.width || end.y > backdrop.source.height) {
                    // Match the filtered black used outside the scene's bounds.
                    drawRect(Color(0xFF0F0F0F))
                }
                translate(-start.x * sx, -start.y * sy) {
                    scale(
                        backdrop.source.width.toFloat() / backdrop.reduced.width * sx,
                        backdrop.source.height.toFloat() / backdrop.reduced.height * sy,
                        pivot = Offset.Zero
                    ) {
                        if (glFrame != null) drawImage(glFrame) else drawLayer(materialLayer)
                    }
                }
            }
        } catch (error: RuntimeException) {
            disableBackdrop(error)
        }
    }

    private fun disableBackdrop(error: RuntimeException) {
        failed = true
        visibleBackdrop = null
        openGl?.close()
        Log.w("NuvioSidebarGPU", "Material disabled; using solid fallback", error)
    }
}

@Composable
fun rememberSidebarGpuMaterial(active: Boolean, radiusPx: Float, useOpenGl: Boolean = false): SidebarGpuMaterial? {
    if (!supportsModernSidebarBlur) return null
    var initialized by remember { mutableStateOf(false) }
    if (active && !initialized) SideEffect { initialized = true }
    if (!active && !initialized) return null

    val source = rememberGraphicsLayer()
    val levels = List(SidebarMaterialMath.MAX_LEVELS) { rememberGraphicsLayer() }
    val horizontal = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    val material = rememberGraphicsLayer()
    val openGl: SidebarBackdropCapture? = if (useOpenGl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        remember(source, radiusPx) { SidebarOpenGlBackdrop() }
    } else null
    DisposableEffect(openGl) { onDispose { openGl?.close() } }
    return remember(source, radiusPx, openGl) {
        runCatching {
            SidebarGpuMaterial(source, levels, horizontal, blurred, material, radiusPx, SidebarGpuEffects.material(), openGl)
        }.onFailure { Log.w("NuvioSidebarGPU", "Unable to initialize material", it) }.getOrNull()
    }
}

@Composable
fun Modifier.sidebarGpuSource(engine: SidebarGpuMaterial?, active: Boolean): Modifier {
    val enabled = rememberUpdatedState(active)
    return then(remember(engine) { engine?.sourceModifier(enabled) ?: Modifier })
}

@Composable
fun Modifier.sidebarGpuBackdrop(engine: SidebarGpuMaterial?): Modifier {
    if (engine == null) return this
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    return onGloballyPositioned { coordinates = it }
        .drawWithContent {
            with(engine) { drawBackdrop(coordinates) }
            drawContent()
        }
}

internal inline fun <T> traceRender(name: String, block: () -> T): T {
    Trace.beginSection(name)
    return try {
        block()
    } finally {
        Trace.endSection()
    }
}
