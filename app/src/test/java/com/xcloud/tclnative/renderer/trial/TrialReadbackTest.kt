package com.xcloud.tclnative.renderer.trial

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class TrialReadbackTest {
    @Test fun excludesWrongSurfacesAndPartialUpscalingFromTheRequestedPath() {
        val native = org.json.JSONObject().put("surfaceWidth", 1920).put("surfaceHeight", 1080)
        val qhd = org.json.JSONObject().put("surfaceWidth", 2560).put("surfaceHeight", 1440)
        for (path in TrialPath.entries - TrialPath.FSR1) {
            assertNull(path.rejection(native))
            assertNotNull(path.rejection(qhd))
        }
        assertNotNull(TrialPath.FSR1.rejection(native.put("filterApplied", true)))
        assertNotNull(TrialPath.FSR1.rejection(qhd))
        qhd.put("draws", 200).put("filteredDraws", 199).put("filterApplied", false)
        assertEquals("FSR 199/200", TrialPath.FSR1.rejection(qhd))
        assertNull(TrialPath.FSR1.rejection(qhd.put("filteredDraws", 200).put("filterApplied", true)))
    }

    @Test fun rejectsBlankFramesAndReadsKnownFrameIds() {
        val image = Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888)
        assertNull(marker(image))
        for (id in listOf(0, 39, 123, 209, 239, 250)) {
            val cells = listOf(0) + (0..7).map { id shr it and 1 } + listOf(1)
            cells.forEachIndexed { cell, bit ->
                image.setPixel((2*cell+1)*image.width/20,image.height/32, if (bit == 1) Color.WHITE else Color.BLACK)
            }
            assertEquals(id.takeIf { it < 240 },marker(image))
        }
        assertNull(percentile95(emptyList()))
        assertEquals(19.0,percentile95((1..20).map { it.toDouble() })!!,0.0)
    }

    @Test fun identifiesAReferenceFrameDisplayedUpsideDown() {
        val image = Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888)
        val id = 225
        val cells = listOf(0) + (0..7).map { id shr it and 1 } + listOf(1)
        cells.forEachIndexed { cell, bit ->
            image.setPixel((2*cell+1)*image.width/20,image.height-1-image.height/32,
                if (bit == 1) Color.WHITE else Color.BLACK)
        }
        assertNull(marker(image))
        assertEquals(id, marker(image, fromBottom = true))
    }

    @Test fun psnrUsesRgbAndExcludesTheTimestampStrip() {
        val frame = Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888)
        val reference = Bitmap.createBitmap(48,48,Bitmap.Config.ARGB_8888)
        frame.eraseColor(Color.rgb(25,25,25))
        reference.eraseColor(Color.BLACK)
        for (y in (0..3) + (44..47)) for (x in 0..47) frame.setPixel(x,y,Color.WHITE)
        assertEquals(20.172, surfacePsnr(frame,reference), .002)
    }
}
