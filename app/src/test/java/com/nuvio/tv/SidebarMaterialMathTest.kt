package com.nuvio.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.IntSize

class SidebarMaterialMathTest {
    @Test fun radius90ReducesFullHdToApproximately49By28() {
        val levels = SidebarMaterialMath.sizes(1920, 1080, 90f)
        assertEquals(IntSize(49, 28), levels.last())
        assertEquals(6, levels.size)
        levels.zipWithNext().forEach { (a,b) ->
            assertTrue(b.width <= a.width && b.height <= a.height)
        }
    }

    @Test fun reducedSizeTracksScreenAndRadius() {
        assertEquals(IntSize(192,108), SidebarMaterialMath.sizes(192,108,0f).last())
        val a = SidebarMaterialMath.sizes(1920,1080,90f).last()
        val b = SidebarMaterialMath.sizes(3840,2160,180f).last()
        assertTrue(kotlin.math.abs(a.width-b.width) <= 1)
        assertTrue(kotlin.math.abs(a.height-b.height) <= 1)
    }

    @Test fun nineGaussianWeightsAreNormalizedAndSymmetric() {
        val weights = SidebarMaterialMath.gaussianWeights()
        assertEquals(9, weights.size)
        assertEquals(1f, weights.sum(), 0.00001f)
        for (i in 0..4) assertEquals(weights[i], weights[8-i], 0.000001f)
        assertTrue(weights[4] > weights[0])
    }

    @Test fun neutralColorsAndMatrixOrder() {
        val m = SidebarMaterialMath.colorMatrix()
        for (input in listOf(0f,128f,255f)) {
            for (row in 0..2) {
                val base = row*5
                val actual = (m[base]+m[base+1]+m[base+2])*input+m[base+4]
                assertEquals(0.502f*input+15f,actual,0.0001f)
            }
        }
        assertTrue(m[0] > m[5] && m[10] > m[5])
    }
}
