package com.nuvio.tv

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SidebarGpuMaterialTest {
    @get:Rule val compose = createComposeRule()

    @Test fun inactiveNeverStartsTheMaterialBackend() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(false, 90f)
            SideEffect { assertNull(material) }
            Box(Modifier.size(100.dp))
        }
        compose.waitForIdle()
    }

    @Test @SdkSuppress(maxSdkVersion = 30)
    fun olderAndroidUsesSolidFallback() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(true,90f)
            SideEffect { assertNull(material) }
            Box(Modifier.size(100.dp))
        }
        compose.waitForIdle()
    }

    @Test @SdkSuppress(minSdkVersion = 33)
    fun customShadersCompileWithoutPlatformFallback() {
        assertNotNull(SidebarGpuEffects.referenceBlur(androidx.compose.ui.unit.IntSize(49,28)))
        assertNotNull(SidebarGpuEffects.referenceMaterial())
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun materialFollowsTwoPanelsAndPreservesNeutralGray() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(true, 18f)
            SideEffect { assertNotNull(material) }
            Box(Modifier.size(280.dp, 200.dp).testTag("root")) {
                Column(Modifier.fillMaxSize().then(material?.sourceModifier() ?: Modifier)) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Red))
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Blue))
                }
                Box(Modifier.offset(16.dp, 12.dp).size(56.dp)
                    .background(Color.Green).sidebarGpuBackdrop(material).testTag("top"))
                Box(Modifier.offset(16.dp, 132.dp).size(56.dp)
                    .background(Color.Green).sidebarGpuBackdrop(material).testTag("bottom"))
            }
        }
        compose.waitForIdle()
        val top = compose.onNodeWithTag("top").captureToImage().toPixelMap()
        val bottom = compose.onNodeWithTag("bottom").captureToImage().toPixelMap()
        val a = top[top.width/2,top.height/2]
        val b = bottom[bottom.width/2,bottom.height/2]
        assertTrue("Top must sample red rather than fallback green: $a",a.red > 0.4f && a.red > a.blue && a.green < 0.2f)
        assertTrue("Bottom must sample blue rather than fallback green: $b",b.blue > 0.4f && b.blue > b.red && b.green < 0.2f)
    }

    @Test @SdkSuppress(minSdkVersion = 31)
    fun constantGrayHasExpectedMaterialColor() {
        compose.setContent {
            val material = rememberSidebarGpuMaterial(true, 20f)
            Box(Modifier.size(180.dp, 180.dp)) {
                Box(Modifier.fillMaxSize().then(material?.sourceModifier() ?: Modifier)
                    .background(Color(0xFF808080)))
                Box(Modifier.offset(40.dp,40.dp).size(80.dp).background(Color.Green)
                    .sidebarGpuBackdrop(material).testTag("gray"))
            }
        }
        compose.waitForIdle()
        val pixels = compose.onNodeWithTag("gray").captureToImage().toPixelMap()
        val c = pixels[pixels.width/2,pixels.height/2]
        val expected = (128f*0.502f+15f)/255f
        assertEquals(expected,c.red,0.025f)
        assertEquals(expected,c.green,0.025f)
        assertEquals(expected,c.blue,0.025f)
    }
}
