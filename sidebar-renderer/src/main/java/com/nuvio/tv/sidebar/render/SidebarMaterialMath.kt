package com.nuvio.tv.sidebar.render

import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.sqrt

/** Independent reference-inspired math. No Android dependencies in the calculations. */
internal object SidebarMaterialMath {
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
