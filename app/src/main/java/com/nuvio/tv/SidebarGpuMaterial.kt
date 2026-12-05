package com.nuvio.tv

import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as NativeEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Independent reference-inspired math. No Android dependencies in the calculations. */
internal object SidebarMaterialMath {
    const val REFERENCE_RADIUS = 90f
    const val REDUCED_SIGMA = 2.4494898f
    const val MAX_LEVELS = 8

    fun reduction(radius: Float): Float {
        val r = radius.coerceAtLeast(0f).toDouble()
        val variance = 1.142 * r * r + 2.857 * r
        return if (variance <= 6.0) 1f else sqrt(6.0 / variance).toFloat()
    }

    /** Reusable progressively smaller render targets, including the fractional final level. */
    fun sizes(width: Int, height: Int, radius: Float): List<IntSize> {
        if (width <= 0 || height <= 0) return emptyList()
        val wanted = reduction(radius).coerceAtLeast(1f / 256f)
        var factor = 1f
        val result = ArrayList<IntSize>(MAX_LEVELS)
        repeat(MAX_LEVELS) {
            factor = maxOf(wanted, factor * 0.5f)
            val size = IntSize(ceil(width * factor).toInt().coerceAtLeast(1),
                ceil(height * factor).toInt().coerceAtLeast(1))
            if (result.lastOrNull() != size) result.add(size)
            if (factor <= wanted || size == IntSize(1, 1)) return result
        }
        return result
    }

    fun gaussianWeights(): List<Float> {
        val values = (-4..4).map { exp(-it * it / 12.0) }
        val sum = values.sum()
        return values.map { (it / sum).toFloat() }
    }

    // The independent dark-material transform used by the previous experimental branch.
    // Android color matrices use row-major order and byte-space translation.
    fun colorMatrix() = floatArrayOf(
        .634f, -.120f, -.012f, 0f, 15f,
        -.066f, .580f, -.012f, 0f, 15f,
        -.066f, -.120f, .688f, 0f, 15f,
        0f, 0f, 0f, 1f, 0f
    )
}

/**
 * GPU/display-list prototype for API 31+. No CPU bitmap capture, EGL context,
 * worker thread, periodic polling or pixel readback. The source is drawn once
 * normally and referenced by reusable reduced-resolution graphics layers.
 * Old Android versions keep a static material rather than starting a second renderer.
 */
internal class SidebarGpuMaterial(
    private val sourceLayer: GraphicsLayer,
    private val pyramid: List<GraphicsLayer>,
    private val horizontalBlurLayer: GraphicsLayer,
    private val blurredLayer: GraphicsLayer,
    private val radius: Float,
    private val materialEffect: RenderEffect
) {
    private var sourceCoordinates: LayoutCoordinates? = null
    private var sourceSize = IntSize.Zero
    private var finalLayer by mutableStateOf<GraphicsLayer?>(null)
    private var finalSize by mutableStateOf(IntSize.Zero)
    private var sizes = emptyList<IntSize>()
    private var failed by mutableStateOf(false)
    internal var usesSeparateReferenceAxes = false
        private set
    internal var pyramidRecordCount = 0
        private set
    private var sourceRecorded = false

    fun sourceModifier(active: State<Boolean> = mutableStateOf(true)): Modifier = Modifier
        .onGloballyPositioned { sourceCoordinates = it }
        .drawWithContent {
            if (!active.value) {
                if (sourceRecorded) {
                    // Drop content references while idle; keep reusable GPU node objects.
                    sourceLayer.record(size = IntSize(1, 1)) { }
                    sourceRecorded = false
                    finalLayer = null
                }
                drawContent()
                return@drawWithContent
            }
            if (failed || !drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
                size.width <= 0f || size.height <= 0f) {
                drawContent()
                return@drawWithContent
            }
            val dimensions = IntSize(size.width.roundToInt(), size.height.roundToInt())
            sidebarTrace("Sidebar/sourceRecord") {
                sourceLayer.record { this@drawWithContent.drawContent() }
            }
            sourceRecorded = true
            drawLayer(sourceLayer)
            try {
                if (sourceSize != dimensions || sizes.isEmpty()) {
                    sidebarTrace("Sidebar/buildPyramid") {
                    sourceSize = dimensions
                    sizes = SidebarMaterialMath.sizes(dimensions.width, dimensions.height, radius)
                    if (sizes.isEmpty()) return@drawWithContent
                    pyramid.forEach { it.renderEffect = null }
                    // Effects run only on the final reduced-size targets, never on
                    // a full-screen scene or an individually expanding panel.
                // The display lists reference child nodes, not copied pixels. Record
                // their fixed geometry once per source size, not on every draw.
                var input = sourceLayer
                var inputSize = dimensions
                sizes.forEachIndexed { index, outputSize ->
                    val output = pyramid[index]
                    output.compositingStrategy = CompositingStrategy.Offscreen
                    output.clip = true
                    val previous = input
                    val sx = outputSize.width.toFloat() / inputSize.width
                    val sy = outputSize.height.toFloat() / inputSize.height
                    output.record(size = outputSize) {
                        drawRect(Color.Black)
                        scale(sx, sy, pivot = Offset.Zero) { drawLayer(previous) }
                    }
                    input = output
                    inputSize = outputSize
                }
                val reducedInput = input
                val axes = SidebarGpuEffects.separateReferenceAxes(inputSize)
                usesSeparateReferenceAxes = axes != null
                val finalInput = if (axes != null) {
                    // Do not chain RuntimeShader effects on one RenderNode. Each
                    // axis gets a separately clipped, untransformed input.
                    horizontalBlurLayer.compositingStrategy = CompositingStrategy.Offscreen
                    horizontalBlurLayer.clip = true
                    horizontalBlurLayer.renderEffect = axes.first
                    horizontalBlurLayer.record(size = inputSize) {
                        drawRect(Color.Black)
                        drawLayer(reducedInput)
                    }
                    blurredLayer.renderEffect = axes.second
                    horizontalBlurLayer
                } else {
                    horizontalBlurLayer.renderEffect = null
                    blurredLayer.renderEffect = SidebarGpuEffects.positionStableBlur()
                    reducedInput
                }
                blurredLayer.compositingStrategy = CompositingStrategy.Offscreen
                blurredLayer.clip = true
                blurredLayer.record(size = inputSize) {
                    drawRect(Color.Black)
                    drawLayer(finalInput)
                }
                finalSize = inputSize
                pyramidRecordCount++
                }
                }
                finalLayer = blurredLayer
            } catch (error: RuntimeException) {
                // Keep the ordinary content and the solid panel if a vendor backend fails.
                failed = true
                finalLayer = null
                android.util.Log.w("NuvioSidebarGPU", "Material disabled; using solid fallback", error)
            }
        }

    internal data class PanelCrop(val sourceSize: IntSize, val reduced: IntSize, val panelSize: IntSize,
        val start: Offset, val extent: Offset)
    internal class PanelCache { var crop: PanelCrop? = null }

    fun DrawScope.drawBackdrop(target: LayoutCoordinates?, panel: GraphicsLayer, cache: PanelCache) {
        val source = sourceCoordinates?.takeIf { it.isAttached } ?: return
        val destination = target?.takeIf { it.isAttached } ?: return
        val layer = finalLayer ?: return
        val reduced = finalSize
        if (failed || !drawContext.canvas.nativeCanvas.isHardwareAccelerated ||
            source.size.width <= 0 || source.size.height <= 0 ||
            reduced.width <= 0 || reduced.height <= 0 || size.width <= 0 || size.height <= 0) return
        // Map the real drawn corners into one common source coordinate space.
        // Use the draw bounds rather than the outer layout dimensions (which may
        // include padding/offset modifiers) and keep clipping in panel space.
        val start = source.localPositionOf(destination, Offset.Zero)
        val end = source.localPositionOf(destination, Offset(size.width, size.height))
        val extent = end - start
        if (!start.x.isFinite() || !start.y.isFinite() || !extent.x.isFinite() ||
            !extent.y.isFinite() || extent.x <= 0f || extent.y <= 0f) return
        val sx = size.width / extent.x
        val sy = size.height / extent.y
        val panelSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
        try {
            val crop = PanelCrop(sourceSize, reduced, panelSize, start, extent)
            if (cache.crop != crop) {
            panel.renderEffect = materialEffect
            panel.clip = true
            panel.compositingStrategy = CompositingStrategy.Offscreen
            sidebarTrace("Sidebar/panelRecord") {
            panel.record(size = panelSize) {
                drawRect(Color.Black)
                clipRect(0f, 0f, panelSize.width.toFloat(), panelSize.height.toFloat()) {
                    translate(-start.x * sx, -start.y * sy) {
                        scale(sourceSize.width.toFloat() / reduced.width * sx,
                            sourceSize.height.toFloat() / reduced.height * sy, pivot = Offset.Zero) {
                            drawLayer(layer)
                        }
                    }
                }
            }
            }
            cache.crop = crop
            }
            drawLayer(panel)
        } catch (error: RuntimeException) {
            failed = true
            finalLayer = null
            android.util.Log.w("NuvioSidebarGPU", "Panel render failed; using solid fallback", error)
        }
    }
}

@get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
internal val supportsModernSidebarBlur: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@Composable
internal fun rememberSidebarGpuMaterial(active: Boolean, radiusPx: Float): SidebarGpuMaterial? {
    if (!supportsModernSidebarBlur) return null
    var initialized by remember { mutableStateOf(false) }
    if (active && !initialized) SideEffect { initialized = true }
    if (!active && !initialized) return null
    val source = rememberGraphicsLayer()
    val levels = listOf(rememberGraphicsLayer(), rememberGraphicsLayer(), rememberGraphicsLayer(),
        rememberGraphicsLayer(), rememberGraphicsLayer(), rememberGraphicsLayer(), rememberGraphicsLayer(),
        rememberGraphicsLayer())
    val horizontal = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    return remember(source, radiusPx) {
        runCatching { SidebarGpuMaterial(source, levels, horizontal, blurred, radiusPx, SidebarGpuEffects.material()) }
            .onFailure { android.util.Log.w("NuvioSidebarGPU", "Unable to initialize material", it) }
            .getOrNull()
    }
}

// Stable modifier identity; idle draws bypass all material work.
@Composable
internal fun Modifier.sidebarGpuSource(engine: SidebarGpuMaterial?, active: Boolean): Modifier {
    val enabled = rememberUpdatedState(active)
    return this.then(remember(engine) { engine?.sourceModifier(enabled) ?: Modifier })
}

@Composable
internal fun Modifier.sidebarGpuBackdrop(engine: SidebarGpuMaterial?): Modifier {
    if (engine == null) return this
    val panel = rememberGraphicsLayer()
    val cache = remember(engine, panel) { SidebarGpuMaterial.PanelCache() }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return this
        .onGloballyPositioned { coordinates = it }
        .drawWithContent {
            with(engine) { drawBackdrop(coordinates, panel, cache) }
            drawContent()
        }
}

@RequiresApi(31)
internal object SidebarGpuEffects {
    // Keep the position-stable platform fallback for API 31/32 and shader
    // creation failures. API 33+ now uses two independent reduced-size nodes,
    // whose spatial output is covered by the existing quadrant tests.
    fun positionStableBlur(): RenderEffect = platformBlur().asComposeRenderEffect()

    fun separateReferenceAxes(size: IntSize): Pair<RenderEffect, RenderEffect>? {
        if (Build.VERSION.SDK_INT < 33) return null
        return runCatching {
            Api33.axis(size, true).asComposeRenderEffect() to Api33.axis(size, false).asComposeRenderEffect()
        }.onFailure { android.util.Log.w("NuvioSidebarGPU", "Reference axes unsupported; using platform blur", it) }.getOrNull()
    }

    fun blur(size: IntSize): RenderEffect {
        val native = if (Build.VERSION.SDK_INT >= 33) {
            runCatching { referenceBlur(size) }.getOrElse {
                android.util.Log.w("NuvioSidebarGPU", "Custom blur unsupported; using Android blur", it)
                platformBlur()
            }
        } else platformBlur()
        return native.asComposeRenderEffect()
    }

    private fun platformBlur(): NativeEffect = NativeEffect.createBlurEffect(
        SidebarMaterialMath.REDUCED_SIGMA, SidebarMaterialMath.REDUCED_SIGMA, Shader.TileMode.CLAMP)

    fun material(): RenderEffect {
        val native = if (Build.VERSION.SDK_INT >= 33) {
            runCatching { referenceMaterial() }.getOrElse {
                android.util.Log.w("NuvioSidebarGPU", "Custom material unsupported; using color matrix", it)
                platformMaterial()
            }
        } else platformMaterial()
        return native.asComposeRenderEffect()
    }

    private fun platformMaterial(): NativeEffect =
        NativeEffect.createColorFilterEffect(ColorMatrixColorFilter(SidebarMaterialMath.colorMatrix()))

    @RequiresApi(33)
    internal fun referenceBlur(size: IntSize): NativeEffect = Api33.blur(size)

    @RequiresApi(33)
    internal fun referenceMaterial(): NativeEffect = Api33.material()

    @RequiresApi(33)
    private object Api33 {
        // Explicit integer taps: RuntimeShader input filtering is not guaranteed
        // to reproduce GL's bilinear tap pairing on every Android driver.
        fun axis(size: IntSize, horizontal: Boolean): NativeEffect {
            val weights = SidebarMaterialMath.gaussianWeights()
            val taps = (-4..4).joinToString("\n") { i ->
                val x = if (horizontal) i else 0
                val y = if (horizontal) 0 else i
                "sum += float4(src.eval(clamp(p + float2(${x}.0, ${y}.0), float2(0.5), bounds - float2(0.5)))) * ${weights[i + 4]};"
            }
            val shader = RuntimeShader("""
                uniform shader src;
                uniform float2 bounds;
                half4 main(float2 p) {
                    float4 sum = float4(0.0);
                    $taps
                    return half4(sum);
                }
            """.trimIndent())
            shader.setFloatUniform("bounds", size.width.toFloat(), size.height.toFloat())
            return NativeEffect.createRuntimeShaderEffect(shader, "src")
        }

        fun blur(size: IntSize): NativeEffect =
            NativeEffect.createChainEffect(axis(size, false), axis(size, true))

        fun material(): NativeEffect {
            val shader = RuntimeShader("""
                uniform shader src;
                half4 main(float2 p) {
                    half4 c = src.eval(p);
                    float3 rgb = float3(c.rgb);
                    float3 result = float3(
                        dot(rgb, float3(0.634, -0.120, -0.012)),
                        dot(rgb, float3(-0.066, 0.580, -0.012)),
                        dot(rgb, float3(-0.066, -0.120, 0.688))
                    ) + float3(15.0 / 255.0);
                    float t = dot(p, float2(131.0, 312.0));
                    float3 noise = (fract(t / float3(79.0, 47.0, 97.0)) - 0.5) * (2.0 / 255.0);
                    return half4(clamp(result + noise, 0.0, 1.0), 1.0);
                }
            """.trimIndent())
            return NativeEffect.createRuntimeShaderEffect(shader, "src")
        }
    }
}
