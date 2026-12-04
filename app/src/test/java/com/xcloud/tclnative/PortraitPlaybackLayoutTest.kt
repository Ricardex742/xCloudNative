package com.xcloud.tclnative

import android.graphics.Rect
import com.xcloud.tclnative.touch.HudPlacement
import com.xcloud.tclnative.touch.HudPreset
import com.xcloud.tclnative.touch.HudSettings
import com.xcloud.tclnative.ui.PortraitPlaybackLayout
import com.xcloud.tclnative.webrtc.VirtualGamepad
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PortraitPlaybackLayoutTest {
    @Test fun sourceAspectAndCutoutsDefineTheVideoAndControlAreas() {
        val insets = Rect(12, 40, 12, 24)
        val layout = requireNotNull(PortraitPlaybackLayout.resolve(1080, 2400, insets, 16f / 9f))
        assertEquals(Rect(12, 40, 1068, 634), layout.video)
        assertEquals(Rect(12, 634, 1068, 2376), layout.controls)
        assertNull(PortraitPlaybackLayout.resolve(2400, 1080, Rect(), 16f / 9f))
        assertNull(PortraitPlaybackLayout.resolve(0, 0, Rect(), 16f / 9f))
    }

    @Test fun theSameSavedButtonPlacementIsRelativeToThePortraitControls() {
        val layout = requireNotNull(PortraitPlaybackLayout.resolve(1080, 2250, Rect(16, 50, 16, 50), 16f / 9f))
        val settings = HudSettings(placements = mapOf("a" to HudPlacement(.75f, .5f)))
        val controls = layout.controls
        val pad = VirtualGamepad(controls.width(), controls.height(), HudPreset.GAMEPAD, settings,
            left = controls.left, top = controls.top)
        val button = pad.controls.single { it.id == "a" }
        assertEquals(controls.left + controls.width() * .75f, button.x, 1f)
        assertEquals(controls.top + controls.height() * .5f, button.y, 1f)
        assertNull(pad.down(1, button.x, layout.video.exactCenterY(), 0))
        assertEquals(button, pad.down(2, button.x, button.y, 1))
    }

    @Test fun portraitGamepadKeepsSticksClearOfAdjacentButtonsAtDefaultScale() {
        val layout = requireNotNull(PortraitPlaybackLayout.resolve(488, 928, Rect(), 16f / 9f))
        val controls = layout.controls
        val pad = VirtualGamepad(controls.width(), controls.height(), top = controls.top)
        val byId = pad.controls.associateBy { it.id }
        fun assertSeparated(first: String, second: String) {
            val a = byId.getValue(first)
            val b = byId.getValue(second)
            assertTrue("$first overlaps $second", hypot(a.x - b.x, a.y - b.y) >= a.radius + b.radius)
        }
        assertSeparated("move", "dpad")
        assertSeparated("right", "x")
    }
}
