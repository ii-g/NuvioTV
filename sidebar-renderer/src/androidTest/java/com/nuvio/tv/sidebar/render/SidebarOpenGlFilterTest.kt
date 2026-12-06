package com.nuvio.tv.sidebar.render

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.HardwareBufferRenderer
import android.graphics.Paint
import android.graphics.RenderNode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class SidebarOpenGlFilterTest {
    @Test
    fun hardwareBufferPreservesOrientationAndPublishedFrame() {
        val size = IntSize(64, 64)
        val node = RenderNode("OpenGL test source").apply { setPosition(0, 0, 64, 64) }
        createSidebarBuffer(size).use { source ->
            HardwareBufferRenderer(source).use { capture ->
                capture.setContentRoot(node)
                val canvas = node.beginRecording()
                val paint = Paint()
                paint.color = Color.RED
                canvas.drawRect(0f, 0f, 32f, 32f, paint)
                paint.color = Color.GREEN
                canvas.drawRect(32f, 0f, 64f, 32f, paint)
                paint.color = Color.BLUE
                canvas.drawRect(0f, 32f, 32f, 64f, paint)
                paint.color = Color.WHITE
                canvas.drawRect(32f, 32f, 64f, 64f, paint)
                node.endRecording()
                render(capture)

                SidebarOpenGlFilter().use { filter ->
                    val first = filter.render(source, size).asAndroidBitmap()
                    node.beginRecording().drawColor(Color.BLUE)
                    node.endRecording()
                    render(capture)
                    val second = filter.render(source, size).asAndroidBitmap()

                    // Only the test reads pixels back. Verify both axes and that newer frames do not overwrite older ones.
                    val oldPixels = first.copy(Bitmap.Config.ARGB_8888, false)
                    val newPixels = second.copy(Bitmap.Config.ARGB_8888, false)
                    try {
                        val red = oldPixels.getPixel(12, 12)
                        val green = oldPixels.getPixel(51, 12)
                        val blue = oldPixels.getPixel(12, 51)
                        assertTrue(Color.red(red) > 130 && Color.green(red) < 40 && Color.blue(red) < 40)
                        assertTrue(Color.green(green) > 130 && Color.red(green) < 40 && Color.blue(green) < 40)
                        assertTrue(Color.blue(blue) > 130 && Color.red(blue) < 40 && Color.green(blue) < 40)
                        assertTrue(Color.blue(newPixels.getPixel(12, 12)) > 130)
                    } finally {
                        oldPixels.recycle()
                        newPixels.recycle()
                        first.recycle()
                        second.recycle()
                    }
                }
            }
        }
    }

    private fun render(capture: HardwareBufferRenderer) {
        val future = CompletableFuture<HardwareBufferRenderer.RenderResult>()
        capture.obtainRenderRequest().draw(Runnable::run, future::complete)
        val result = future.get(10, TimeUnit.SECONDS)
        result.fence.use { fence ->
            assertTrue(result.status == HardwareBufferRenderer.RenderResult.SUCCESS)
            assertTrue(!fence.isValid || fence.await(Duration.ofSeconds(3)))
        }
    }
}
