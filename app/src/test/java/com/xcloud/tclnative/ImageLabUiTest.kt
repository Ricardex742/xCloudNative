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
    private fun click(text: String)=all(latest().body).filterIsInstance<TextView>().single {it.isClickable&&it.text.contains(text)}.performClick()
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
            click("Geração de quadros:")
            assertTrue(labels().contains("Proteção térmica desativada"))
            assertFalse(labels().contains("gera menos quadros"))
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
            click("Geração de quadros:");click("experimental")
            assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,store.read().imageLab.frameGeneration)
            click("Geração de quadros:");click("sem suspensão por desempenho")
            assertEquals(ExperimentalFrameGeneration.TRIAL_30_TO_60_NO_SUSPENSION, PlaybackSettingsStore(a).read().imageLab.frameGeneration)
            click("Geração de quadros:");click("60 → até 120")
            assertEquals(ExperimentalFrameGeneration.TRIAL_60_TO_120, PlaybackSettingsStore(a).read().imageLab.frameGeneration)
            click("Geração de quadros:")
            val help = all(latest().body).filterIsInstance<TextView>().joinToString(" ") { it.text }
            assertTrue(help.contains("40 a 60 FPS") && help.contains("alerta térmico moderado"))
            click("60 → limite da tela")
            assertEquals(ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY, PlaybackSettingsStore(a).read().imageLab.frameGeneration)
            click("Reconstrução neural:");assertTrue(store.read().imageLab.neural)
            val d=latest();val v=d.window!!.decorView
            v.measure(View.MeasureSpec.makeMeasureSpec(d.window!!.attributes.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(648,View.MeasureSpec.AT_MOST))
            v.layout(0,0,v.measuredWidth,v.measuredHeight)
            assertTrue(all(d.body).filterIsInstance<TextView>().any {it.isClickable&&it.text.contains("Proteção de HUDs")})
            val image=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888);v.draw(Canvas(image))
            File("build/reports/dashboard/image-lab-experimental.png").apply {parentFile!!.mkdirs()}.outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)};image.recycle()
            assertEquals(original.resolution,store.read().resolution);assertEquals(original.videoCodec,store.read().videoCodec)
            assertEquals(original.touchMode,store.read().touchMode)
            click("Geração de quadros:");click("60 → limite da tela")
            latest().cancel()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-image").isSelected)
            click("Geração de quadros:")
            click("30 → até 60 FPS — experimental")
            assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,store.read().imageLab.frameGeneration)
            assertTrue(latest().panel.findViewWithTag<TextView>("settings-section-image").isSelected)
            click("Restaurar imagem original")
            assertFalse(store.read().imageLab.enabled);assertFalse(store.read().imageTreatment.active)
            latest().dismiss()
        }finally{DashboardTheme.apply(RuntimeEnvironment.getApplication(),UiTheme.GREEN);c.pause().stop().destroy()}
    }
}
