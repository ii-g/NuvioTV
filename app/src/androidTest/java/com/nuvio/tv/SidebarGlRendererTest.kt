package com.nuvio.tv

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SidebarGlRendererTest {
    @Test
    fun offscreenMaterialPreservesSourceOrientationAndCropsRegion() {
        val source = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(192 * 108) { i ->
            if (i / 192 < 54) Color.RED else Color.BLUE
        }
        source.setPixels(pixels, 0, 192, 0, 0, 192, 108)
        try {
            SidebarGlRenderer().use { gl ->
                gl.prepare(source)
                val top = gl.render(0.25f, 0.05f, 0.5f, 0.25f, false)
                val bottom = gl.render(0.25f, 0.70f, 0.5f, 0.25f, false)
                try {
                    assertEquals(96, top.width)
                    assertEquals(27, top.height)
                    val a = top.getPixel(top.width / 2, top.height / 2)
                    val b = bottom.getPixel(bottom.width / 2, bottom.height / 2)
                    assertTrue(Color.red(a) > Color.blue(a))
                    assertTrue(Color.blue(b) > Color.red(b))
                } finally {
                    top.recycle()
                    bottom.recycle()
                }
            }
        } finally {
            source.recycle()
        }
    }
    @Test
    fun frostedMaterialSuppressesRepeatedHighFrequencyTextLikeStripes() {
        val source = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(640 * 360) { i ->
            if ((i % 640) % 12 < 3) Color.WHITE else Color.BLACK
        }
        source.setPixels(pixels, 0, 640, 0, 0, 640, 360)
        try {
            SidebarGlRenderer().use { gl ->
                gl.prepare(source)
                val output = gl.render(0.2f, 0.2f, 0.6f, 0.6f, false)
                try {
                    val y = output.height / 2
                    val samples = (output.width / 4 until output.width * 3 / 4)
                        .map { Color.red(output.getPixel(it, y)) }
                    assertTrue("Stripe contrast must be suppressed", samples.maxOrNull()!! - samples.minOrNull()!! <= 8)
                } finally {
                    output.recycle()
                }
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun referenceDarkMaterialPreservesNeutralGrayAndAttenuatesWhite() {
        val source = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        try {
            SidebarGlRenderer().use { gl ->
                for ((gray, expected) in listOf(0 to 15, 128 to 79, 255 to 143)) {
                    source.eraseColor(Color.rgb(gray, gray, gray))
                    gl.prepare(source)
                    val output = gl.render(0f, 0f, 1f, 1f, false)
                    try {
                        val pixel = output.getPixel(output.width / 2, output.height / 2)
                        for (channel in listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))) {
                            assertTrue("Neutral input " + gray + ", expected " + expected + ", got " + channel,
                                kotlin.math.abs(channel - expected) <= 3)
                        }
                    } finally {
                        output.recycle()
                    }
                }
            }
        } finally {
            source.recycle()
        }
    }

}
