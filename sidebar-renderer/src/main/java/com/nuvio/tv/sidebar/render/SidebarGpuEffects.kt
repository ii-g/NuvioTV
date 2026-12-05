package com.nuvio.tv.sidebar.render

import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect as NativeEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.unit.IntSize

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
