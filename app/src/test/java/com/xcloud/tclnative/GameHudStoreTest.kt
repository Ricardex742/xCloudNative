package com.xcloud.tclnative

import android.app.Activity
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.touch.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class GameHudStoreTest {
    @Test fun portraitAndLandscapeUseIndependentLayoutsAndShareTheLibrary() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val landscape = GameHudStore(context)
        val portrait = landscape.portraitVersion()
        val game = "portrait-game"
        val original = HudSettings(preset = HudPreset.CALL_OF_DUTY,
            placements = mapOf("fire" to HudPlacement(.8f, .5f)))
        landscape.save(game, original, preferLocalHud = true)
        assertEquals(HudSettings(), portrait.read(game))
        assertFalse(portrait.prefersVirtualTouch(game))
        val shared = landscape.duplicate(landscape.currentCopy(game, "Portable layout"))
        assertEquals(shared, portrait.copies().single())

        val portraitOriginal = HudSettings(preset = HudPreset.GAMEPAD, opacity = 75)
        portrait.save(game, portraitOriginal)
        portrait.applyCopy(game, shared)
        assertEquals(original, GameHudStore(context).portraitVersion().read(game))
        assertTrue(portrait.prefersVirtualTouch(game))
        assertFalse(landscape.hasPrevious(game))
        assertEquals(portraitOriginal, portrait.restorePrevious(game))
        assertEquals(original, landscape.read(game))
        assertEquals(portraitOriginal, portrait.read(game))
    }

    @Test fun aPortableHudKeepsCommandsAndTheTargetCanUndoItsApplication() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val sender = GameHudStore(context)
        val custom = HudSettings(preset = HudPreset.CALL_OF_DUTY, aimAndFire = true,
            placements = mapOf("fire" to HudPlacement(.92f, .68f, action = HudAction(HudBinding.LT, HudBinding.RT))))
        sender.save("cod-sender", custom)
        val share = sender.export(sender.currentCopy("cod-sender", "COD"))
        val recipient = GameHudStore(context)
        val old = HudSettings(preset = HudPreset.GAMEPAD, opacity = 80)
        recipient.save("cod-recipient", old)
        val imported = requireNotNull(recipient.import(share))
        assertEquals(custom, imported.settings)
        assertEquals(old, recipient.read("cod-recipient"))
        val saved = recipient.duplicate(imported)
        assertEquals(saved, recipient.copies().single())

        recipient.applyCopy("cod-recipient", saved)
        assertEquals(custom, recipient.read("cod-recipient"))
        assertTrue(recipient.prefersVirtualTouch("cod-recipient"))
        val resized = com.xcloud.tclnative.webrtc.VirtualGamepad(2200, 1000, HudPreset.CALL_OF_DUTY, imported.settings)
        val fire = resized.controls.single { it.id == "fire" }
        val left = resized.controls.single { it.id == "move" }
        assertTrue(fire.x + fire.radius <= 2200f)
        resized.down(1, left.x, left.y, 0)
        resized.move(1, left.x + left.radius / 2, left.y, 16)
        resized.down(2, fire.x, fire.y, 17)
        val state = resized.state(18)
        assertTrue(state.leftX > 0f)
        assertTrue(state.rightTrigger > 0f)
        assertEquals(old, recipient.restorePrevious("cod-recipient"))
        assertFalse(recipient.prefersVirtualTouch("cod-recipient"))
        assertFalse(recipient.hasPrevious("cod-recipient"))
    }

    @Test fun unrelatedAndOversizedFilesCannotBecomeHudLayouts() {
        val store = GameHudStore(org.robolectric.RuntimeEnvironment.getApplication())
        val exported = store.export(HudCopy("Demo", HudSettings(preset = HudPreset.GAMEPAD)))
        assertNull(store.import("{\"format\":\"xcloud-hud\",\"version\":1}"))
        assertNull(store.import(exported.replace("GAMEPAD", "INVALID")))
        assertNull(store.import(exported + " ".repeat(MAX_DOCUMENT_BYTES)))
        assertNull(store.import(exported.replace("xcloud-hud", "other")))
    }

    @Test fun savingTheLocalEditorRemembersTheHudButAnExplicitNativeChoiceStillWins() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val store = GameHudStore(context)
        val settings = HudSettings(placements = mapOf("fire" to HudPlacement(.8f,.4f)))
        store.save("game", settings, preferLocalHud = true)
        assertTrue(GameHudStore(context).prefersVirtualTouch("game"))
        assertEquals(settings, GameHudStore(context).read("game"))
        assertFalse(store.prefersVirtualTouch("another"))

        store.save("game", HudSettings(), resetPresets = true)
        assertFalse(store.prefersVirtualTouch("game"))
        store.selectPreset("game", HudPreset.GAMEPAD, HudPreset.CALL_OF_DUTY)
        assertTrue(store.prefersVirtualTouch("game"))
        store.setTouchPreference("game", TouchMode.NATIVE)
        store.save("game", settings, preferLocalHud = true)
        assertFalse(store.prefersVirtualTouch("game"))
        assertTrue(store.prefersNativeTouchWithController("game"))
        assertEquals(settings, store.read("game"))
    }

    @Test fun switchingHudPresetsRestoresEachLayoutsSavedPositionsAndMappings() {
        val store = GameHudStore(org.robolectric.RuntimeEnvironment.getApplication())
        val cod = HudSettings(preset = HudPreset.CALL_OF_DUTY, sensitivity = 450, codDpad = true,
            placements = mapOf("fire" to HudPlacement(.8f, .4f, binding = HudBinding.LT)))
        store.save("game", cod)
        val xbox = store.selectPreset("game", HudPreset.GAMEPAD, HudPreset.GAMEPAD)
        assertTrue(xbox.placements.isEmpty())
        val customizedXbox = xbox.copy(placements = mapOf("a" to HudPlacement(.7f, .6f)))
        store.save("game", customizedXbox)
        assertEquals(cod, store.selectPreset("game", HudPreset.GAMEPAD, HudPreset.CALL_OF_DUTY))
        assertEquals(customizedXbox.copy(preset = null), store.selectPreset("game", HudPreset.GAMEPAD, null))
    }

    @Test fun perGameLayoutsPersistAcrossRecreationWithoutChangingOtherGames() {
        val first=Robolectric.buildActivity(Activity::class.java).setup()
        val settings=HudSettings(HudPreset.CALL_OF_DUTY,75,115,160,
            mapOf("fire" to HudPlacement(.8f,.4f,1.2f,HudBinding.RT)),codDpad=true)
        GameHudStore(first.get()).save("CALLOFDUTY",settings)
        val firstStore=GameHudStore(first.get())
        firstStore.setTouchPreference("game-touch",TouchMode.NATIVE)
        firstStore.setTouchPreference("dungeons",TouchMode.VIRTUAL)
        first.pause().stop().destroy()
        val next=Robolectric.buildActivity(Activity::class.java).setup()
        val store=GameHudStore(next.get())
        assertEquals(settings,store.read("callofduty"))
        assertTrue(store.prefersNativeTouchWithController("GAME-TOUCH"))
        assertTrue(store.prefersVirtualTouch("DUNGEONS"))
        store.setTouchPreference("dungeons",TouchMode.NATIVE)
        assertFalse(store.prefersVirtualTouch("DUNGEONS"))
        assertTrue(store.prefersNativeTouchWithController("DUNGEONS"))
        assertFalse(store.prefersNativeTouchWithController("CALLOFDUTY"))
        assertEquals(HudSettings(),store.read("FORZAHORIZON6"))
        store.save("CALLOFDUTY",HudSettings())
        store.save("game-touch",HudSettings())
        assertTrue(store.prefersNativeTouchWithController("game-touch"))
        assertEquals(HudSettings(),GameHudStore(next.get()).read("CALLOFDUTY"))
        next.pause().stop().destroy()
    }
    @Test fun removedFortnitePresetsDiscardTheirBindingsWithoutChangingOtherGames() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        val activity=controller.get();val store=GameHudStore(activity)
        val other=HudSettings(preset=HudPreset.HADES,opacity=75)
        store.save("HADES",other)
        for(preset in listOf("FORTNITE","FORTNITE_BUILD")) {
            val prefs=activity.getSharedPreferences("hud_"+GameLibrary.accountKey(preset),0)
            prefs.edit().putString("layout","""{"preset":"$preset","opacity":90,"controls":{"fire":{"x":0.8,"y":0.4,"binding":"RT"}}}""").commit()
            assertEquals(HudSettings(),store.read(preset))
            assertFalse(prefs.contains("layout"))
        }
        assertEquals(other,store.read("HADES"))
        controller.pause().stop().destroy()
    }
    @Test fun invalidStoredCoordinatesAreIgnoredAndOutOfRangeValuesAreClamped() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        controller.get().getSharedPreferences("hud_"+GameLibrary.accountKey("CORRUPT"),0).edit().putString("layout",
            """{"preset":"future","opacity":999,"scale":1,"sensitivity":900,"controls":{"missing":{"x":0.2},"fire":{"x":2,"y":-1,"scale":99}}}""").commit()
        val restored=GameHudStore(controller.get()).read("CORRUPT")
        assertNull(restored.preset); assertEquals(100,restored.opacity); assertEquals(75,restored.scale)
        assertEquals(900,restored.sensitivity); assertFalse("missing" in restored.placements)
        assertEquals(1f,restored.placements["fire"]!!.x,0f); assertEquals(0f,restored.placements["fire"]!!.y,0f)
        controller.pause().stop().destroy()
    }
    @Test fun chordsGesturesAndFootballSchemeSurviveRecreationAndOldLayoutsStillLoad() {
        val activity=Robolectric.buildActivity(Activity::class.java).setup()
        val store=GameHudStore(activity.get())
        val setting=HudSettings(sensitivity=1200,lookDeadzone=25,footballScheme=FootballScheme.ALTERNATE,
            placements=mapOf("shoot" to HudPlacement(.8f,.6f,action=HudAction(HudBinding.RB,HudBinding.X),
                gestures=mapOf(HudSwipe.UP to HudGesture("Cavadinha",HudAction(HudBinding.LB,HudBinding.X))))))
        store.save("FC",setting)
        assertEquals(setting,GameHudStore(activity.get()).read("fc"))
        val prefs=activity.get().getSharedPreferences("hud_"+GameLibrary.accountKey("LEGACY"),0)
        prefs.edit().putString("layout","""{"version":1,"sensitivity":220,"controls":{"fire":{"x":0.8,"y":0.4,"binding":"RT"}}}""").commit()
        val old=store.read("LEGACY")
        assertEquals(220,old.sensitivity); assertEquals(HudBinding.RT,old.placements["fire"]!!.binding)
        assertEquals(12,old.lookDeadzone)
        activity.pause().stop().destroy()
    }
    @Test fun oldNativeTouchPreferenceMovesToHudsOnceButAnExplicitExperimentalChoiceIsPreserved() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        controller.get().getSharedPreferences("stream_preferences",0).edit().clear().putString("touch_mode","NATIVE").commit()
        val store=PlaybackSettingsStore(controller.get())
        assertEquals(TouchMode.VIRTUAL,store.read().touchMode)
        store.save(store.read().copy(touchMode=TouchMode.NATIVE))
        assertEquals(TouchMode.NATIVE,PlaybackSettingsStore(controller.get()).read().touchMode)
        controller.pause().stop().destroy()
    }
}
