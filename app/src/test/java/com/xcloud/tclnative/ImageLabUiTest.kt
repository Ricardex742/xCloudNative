package com.xcloud.tclnative

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.xcloud.tclnative.i18n.*
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.ui.dashboard.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[31],qualifiers="w1280dp-h720dp-land-television-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageLabUiTest {
    private fun all(v: View): List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap {all(v.getChildAt(it))}else emptyList()
    private fun latest()=ShadowDialog.getLatestDialog() as ConsoleDialog
    private fun click(text: String)=all(latest().panel).filterIsInstance<TextView>().single {it.isClickable&&it.text.contains(text)}.performClick()
    @Test fun manualComparisonUsesTheSameSelectionAsTheImageMenuAndCancelKeepsIt() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get().apply { setContentView(FrameLayout(this)) }
            UiText.apply(activity, AppLanguage.PORTUGUESE)
            DashboardTheme.apply(activity, UiTheme.XBOX_SERIES)
            val name = "manual_comparison"
            activity.getSharedPreferences(name, 0).edit().clear().commit()
            val store = PlaybackSettingsStore(activity, preferenceName = name)
            val base = store.read()
            store.update(base, base.copy(imageComparison = ImageComparison.SPLIT,
                imageLab = base.imageLab.copy(enabled = true, autoLab = false, autoToneLab = false)))
            val edits = mutableListOf<PlaybackSettings>()
            ImageLabPanel(activity, store, { edits += it }, live = true) {}.show()
            click("Comparação:")
            latest().cancel()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(edits.isEmpty())
            assertEquals(ImageComparison.SPLIT, store.read().effectiveImageComparison())
            for (mode in listOf(ImageComparison.ORIGINAL, ImageComparison.SPLIT, ImageComparison.PROCESSED)) {
                click("Comparação:")
                click(mode.label)
                assertEquals(mode, edits.last().effectiveImageComparison())
                assertEquals(mode, PlaybackSettingsStore(activity, preferenceName = name).read().effectiveImageComparison())
                assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("Comparação: " + mode.label) })
            }
            assertEquals(3, edits.size)
            latest().dismiss()
        } finally {
            DashboardTheme.apply(RuntimeEnvironment.getApplication(), UiTheme.GREEN)
            controller.pause().stop().destroy()
        }
    }

    @Test fun thermalSwitchWarnsBeforeDisablingAndCanBeRestoredDuringPlayback() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity=controller.get().apply { setContentView(FrameLayout(this)) }
            UiText.apply(activity,AppLanguage.PORTUGUESE)
            DashboardTheme.apply(activity,UiTheme.XBOX_SERIES)
            val store=PlaybackSettingsStore(activity)
            val mode=ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
            val lab=ImageLabSettings(enabled=true,frameGeneration=mode)
            store.save(PlaybackSettings(imageLab=lab))
            val updates=mutableListOf<PlaybackSettings>()
            fun labels()=all(latest().body).filterIsInstance<TextView>().joinToString(" ") { it.text }
            PlaybackSettingsPanel(activity,store,{updates+=it},{},{},{}).showImage()
            click("Geração de quadros:")
            click("Proteção térmica da geração · Ativada")
            val warning=labels()
            for (term in listOf("moderados ou graves","bateria","FPS","atraso na resposta do controle","nível crítico","Android"))
                assertTrue(term,warning.contains(term))
            click("Cancelar")
            assertTrue(updates.isEmpty())
            click("Proteção térmica da geração · Ativada")
            latest().cancel()
            // Dialog.cancel posts its listener to the UI thread.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(updates.isEmpty())
            click("Proteção térmica da geração · Ativada")
            click("Desativar proteção")
            assertEquals(lab.copy(generationThermalProtection=false),updates.single().imageLab)
            assertFalse(PlaybackSettingsStore(activity).read().imageLab.generationThermalProtection)
            assertTrue(labels().contains("Proteção térmica da geração · Desativada"))
            latest().dismiss()
            PlaybackSettingsPanel(activity,store,{updates+=it},{},{},{},liveVideoMode=VideoMode.ADAPTIVE).showImage()
            assertFalse(labels().contains("Geração de quadros:"))
            click("Proteção térmica da geração · Desativada")
            assertEquals(lab,updates.last().imageLab)
            assertEquals(lab,store.read().imageLab)
            latest().dismiss()
        } finally {
            DashboardTheme.apply(RuntimeEnvironment.getApplication(),UiTheme.GREEN)
            controller.pause().stop().destroy()
        }
    }

    @Test fun previousModesMigrateWithoutEnablingADisabledLabOrLosingProtection() {
        val context=RuntimeEnvironment.getApplication()
        val prefs=context.getSharedPreferences("legacy_generation",0)
        fun old(name:String, enabled:Boolean):ImageLabSettings {
            prefs.edit().clear().putString("image_lab_frame_generation",name).putBoolean("image_lab_enabled",enabled).commit()
            return PlaybackSettingsStore(context,preferenceName="legacy_generation").read().imageLab
        }
        val legacy=old("TRIAL_30_TO_60_NO_SUSPENSION",true)
        assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,legacy.frameGeneration)
        assertFalse(legacy.performanceProtection)
        assertTrue(legacy.thermalProtection)
        assertEquals(GenerationDestination.FPS_120,old("TRIAL_60_TO_120",true).destination)
        assertEquals(ExperimentalFrameGeneration.OFF,old("AUTO_60_TO_DISPLAY",false).frameGeneration)
        val store=PlaybackSettingsStore(context,preferenceName="legacy_generation")
        fun toggleLab() {
            val value=store.read()
            store.update(value,value.copy(imageLab=value.imageLab.copy(enabled=!value.imageLab.enabled,autoLab=false)))
        }
        toggleLab()
        assertEquals(ExperimentalFrameGeneration.OFF,store.read().imageLab.frameGeneration)
        old("TRIAL_30_TO_60_NO_SUSPENSION",true)
        toggleLab()
        assertFalse(store.read().imageLab.enabled)
        assertFalse(store.read().imageLab.autoLab)
        assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,store.read().imageLab.frameGeneration)
        assertFalse(store.read().imageLab.performanceProtection)
        val before=store.read()
        val edit=before.copy(imageLab=before.imageLab.selectGeneration(ExperimentalFrameGeneration.AUTO))
        store.update(before,edit)
        assertEquals(edit,store.read())
        assertFalse(store.read().imageLab.enabled)
    }

    @Test fun allFeaturesHaveOneEntryAndRestoreOriginalAlsoDisablesTheLab(){
        val c=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val a=c.get().apply {setContentView(FrameLayout(this))}
            UiText.apply(a,AppLanguage.PORTUGUESE);DashboardTheme.apply(a,UiTheme.XBOX_SERIES)
            a.getSharedPreferences("stream_preferences",0).edit().clear().commit()
            val store=PlaybackSettingsStore(a);val original=store.read();val updates=mutableListOf<PlaybackSettings>()
            val panel=PlaybackSettingsPanel(a,store,{updates+=it},{},{},{})
            panel.showImage();click("Laboratório de imagem:")
            assertFalse(store.read().imageLab.enabled);assertTrue(updates.isEmpty())
            click("Laboratório:");assertTrue(store.read().imageLab.enabled)
            click("Superamostragem:");click("1,50")
            assertEquals(ImageSupersampling.X150,store.read().imageLab.supersampling)
            click("Geração de quadros:")
            fun rows() = all(latest().body).filterIsInstance<TextView>().map {it.text.toString()}
            val guide = rows().first { it.startsWith("30 →") }.lines()
            assertEquals("30 → 60 FPS", guide[0])
            assertEquals("30 → 45 FPS · Em avaliação", guide[1])
            assertEquals("60 → 90 / 120 FPS · Experimental", guide[2])
            assertTrue(rows().containsAll(listOf("○  Desativado","●  Automático","○  Personalizado")))
            click("○  Desativado")
            assertEquals(ExperimentalFrameGeneration.OFF,store.read().imageLab.frameGeneration)
            click("○  Automático")
            assertEquals(ExperimentalFrameGeneration.AUTO,store.read().imageLab.frameGeneration)
            assertFalse(rows().any { it.startsWith("FPS de origem") })
            click("○  Personalizado")
            assertTrue(rows().containsAll(listOf("FPS de origem · Automático","FPS de destino · Limite da tela",
                "Multiplicador · Automático","Proteção de desempenho · Ativada")))
            click("FPS de origem");click("30 FPS")
            click("Proteção de desempenho · Ativada")
            assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,store.read().imageLab.frameGeneration)
            assertFalse(store.read().imageLab.performanceProtection)
            click("FPS de origem");click("60 FPS")
            click("FPS de destino");click("90 FPS")
            click("Multiplicador");click("1,5")
            assertEquals(GenerationDestination.FPS_90,store.read().imageLab.destination)
            assertEquals(GenerationMultiplier.X150,store.read().imageLab.multiplier)
            click("○  Automático")
            assertTrue(store.read().imageLab.performanceProtection)
            click("○  Personalizado")
            assertEquals(ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY,store.read().imageLab.frameGeneration)
            assertFalse(store.read().imageLab.performanceProtection)
            click("VOLTAR")
            click("Reconstrução neural:");assertTrue(store.read().imageLab.neural)
            val d=latest();val v=d.window!!.decorView
            v.measure(View.MeasureSpec.makeMeasureSpec(d.window!!.attributes.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(648,View.MeasureSpec.AT_MOST))
            v.layout(0,0,v.measuredWidth,v.measuredHeight)
            assertTrue(all(d.body).filterIsInstance<TextView>().any {it.isClickable&&it.text.contains("Proteção de HUDs")})
            val image=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888);v.draw(Canvas(image))
            File("build/reports/dashboard/image-lab-experimental.png").apply {parentFile!!.mkdirs()}.outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)};image.recycle()
            assertEquals(original.resolution,store.read().resolution);assertEquals(original.videoCodec,store.read().videoCodec)
            assertEquals(original.touchMode,store.read().touchMode)
            click("Geração de quadros:");click("VOLTAR")
            latest().cancel()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-image").isSelected)
            click("Geração de quadros:")
            click("FPS de origem");click("30 FPS");click("VOLTAR")
            assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,store.read().imageLab.frameGeneration)
            assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-image").isSelected)
            click("Restaurar imagem original")
            assertFalse(store.read().imageLab.enabled);assertFalse(store.read().imageTreatment.active)
            latest().dismiss()
        }finally{DashboardTheme.apply(RuntimeEnvironment.getApplication(),UiTheme.GREEN);c.pause().stop().destroy()}
    }

    @Test fun migrateOldOffOnceAndKeepManualOrNewOptOutAcrossRestarts() {
        val context = RuntimeEnvironment.getApplication()
        for (name in listOf("stream_preferences", "remote_play_image", "game_image_test")) {
            val prefs = context.getSharedPreferences(name,0)
            fun store() = PlaybackSettingsStore(context,preferenceName=name)
            fun legacy(manual: Boolean) {
                prefs.edit().clear().putBoolean("image_lab_enabled",manual)
                    .putBoolean("image_lab_auto",false).putBoolean("image_lab_auto_tone",false)
                    .putInt("image_lab_restoration",if (manual) 75 else 0).commit()
            }
            legacy(false)
            val editor = store()
            val value = editor.read()
            assertTrue(value.imageLab.autoLab && value.imageLab.autoToneLab)
            assertFalse(value.imageLab.enabled)
            editor.update(value,value.copy(imageLab=value.imageLab.copy(autoLab=false,autoToneLab=false)))
            val again = store().read().imageLab
            assertFalse(again.autoLab || again.autoToneLab)
            legacy(true)
            val custom = store().read().imageLab
            assertTrue(custom.enabled)
            assertFalse(custom.autoLab || custom.autoToneLab)
            assertEquals(75,custom.restoration)
        }
    }
}
