package com.nuvio.tv.sidebar.render

import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SidebarGpuEffectsTest {
    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun customShadersCompileWithoutPlatformFallback() {
        assertNotNull(SidebarGpuEffects.referenceBlur(IntSize(49, 28)))
        assertNotNull(SidebarGpuEffects.referenceMaterial())
    }
}
