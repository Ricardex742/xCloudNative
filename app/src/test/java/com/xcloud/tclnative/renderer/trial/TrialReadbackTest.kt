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

    @Test fun correctionRequiresMatchingControlFramesAndAnUprightRecheck() {
        fun reading(path: TrialPath) = org.json.JSONObject().put("path",path.name)
            .put("decoder","codec").put("surfaceWidth",path.width).put("surfaceHeight",path.height)
            .put("filterApplied",true).put("reversedRows",false)
            .put("verticallyInverted", path==TrialPath.FSR1)
        val rows=(TrialPath.entries + TrialPath.entries.reversed()).map(::reading)
        assertEquals(true,proposedReversal(rows))
        assertNull(proposedReversal(rows.dropLast(1)))
        rows[0].put("verticallyInverted",true)
        assertNull(proposedReversal(rows))
        rows[0].put("verticallyInverted",false)
        rows[3].put("decoder","another")
        assertNull(proposedReversal(rows))
        rows[3].put("decoder","codec").put("verticallyInverted",false)
        assertNull(proposedReversal(rows))
        rows[3].put("verticallyInverted",true).put("filterApplied",false)
        assertNull(proposedReversal(rows))
        rows[3].put("filterApplied",true).put("reversedRows",true)
        assertNull(proposedReversal(rows))
        rows[4].put("reversedRows",true)
        assertEquals(false,proposedReversal(rows))
        val check=reading(TrialPath.FSR1).put("surfacePsnr",23.4).put("reversedRows",true)
        assertFalse(confirmsOrientation(check,true,"codec"))
        check.put("verticallyInverted",false)
        assertFalse(confirmsOrientation(check,false,"codec"))
        assertTrue(confirmsOrientation(check,true,"codec"))
        check.put("surfacePsnr",12.3)
        assertFalse(confirmsOrientation(check,true,"codec"))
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
