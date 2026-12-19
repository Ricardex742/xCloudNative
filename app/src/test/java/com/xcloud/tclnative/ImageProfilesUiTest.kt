package com.xcloud.tclnative

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.xcloud.tclnative.i18n.AppLanguage
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.renderer.FrameGenerationPhase
import com.xcloud.tclnative.renderer.FrameGenerationSnapshot
import com.xcloud.tclnative.ui.dashboard.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],qualifiers="w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageProfilesUiTest {
    @Test @Config(sdk=[29])
    fun toneMenuPersistsPerGameAndOnlyAppearsOnNativeOutput() {
        val c=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity=c.get()
            UiText.apply(activity,AppLanguage.PORTUGUESE)
            val store=PlaybackSettingsStore(activity)
            store.save(PlaybackSettings(imageLab=ImageLabSettings()))
            val panel=PlaybackSettingsPanel(activity,store,{},{},{},{})
            panel.showImage()
            click("Perfil de imagem:")
            val profiles=all(latest().body).filterIsInstance<TextView>().filter { it.isClickable }
            assertEquals(1,profiles.count { it.text.contains("HDR") })
            click("HDR10+ simulado")
            click("Intensidade:")
            click("50%")
            val global=PlaybackSettingsStore(activity).read()
            assertEquals(SdrTone.HDR,global.imageTreatment.tone)
            assertEquals(50,global.imageTreatment.toneIntensity)
            latest().dismiss()

            val game=GameImageSettings(activity,"account","title",store)
            val live=PlaybackSettingsPanel(activity,game,{},{},{},{},liveVideoMode=VideoMode.ADAPTIVE,liveDirectOutput=false,
                gameImageScope={ game.enabled }, switchImageScope={ game.useGame(!game.enabled) })
            live.showUpscaling()
            click("Salvar ajustes em: Padrão do xCloud")
            assertFalse(game.enabled)
            click("Este jogo")
            assertTrue(game.enabled)
            click("Perfil de imagem:")
            click("AMD FSR 1.0.2")
            click("Cores da imagem")
            click("Simulação em SDR:")
            click("Dolby Vision Bright")
            assertEquals(SdrTone.CINEMA_BRIGHT,GameImageSettings(activity,"account","title",store).read().imageTreatment.tone)
            click("Simulação em SDR:")
            click("Dolby Vision Dark")
            val saved=GameImageSettings(activity,"account","title",store).read()
            assertEquals(FsrMode.FSR1,saved.fsr)
            assertEquals(SdrTone.CINEMA_DARK,saved.imageTreatment.tone)
            assertTrue(saved.imageLab.autoToneLab)
            latest().dismiss()
            live.showUpscaling()
            click("Salvar ajustes em: Este jogo")
            all(latest().panel).filterIsInstance<TextView>().single { it.isClickable && it.text.toString()=="VOLTAR" }.performClick()
            assertTrue(game.enabled)
            assertEquals(saved,game.read())
            click("Laboratório de imagem: Automático")
            assertFalse(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("Restauração residual:") })
            click("Laboratório automático: Ativado")
            assertFalse(GameImageSettings(activity,"account","title",store).read().imageLab.autoToneLab)
            click("Laboratório: Desativado")
            click("Restauração residual:")
            click("75%")
            click("Laboratório automático: Desativado")
            val automatic = GameImageSettings(activity,"account","title",store).read()
            assertTrue(automatic.imageLab.autoToneLab)
            assertEquals(75,automatic.imageLab.restoration)
            assertEquals(ExperimentalFrameGeneration.OFF,automatic.imageLab.frameGeneration)
            assertEquals(global,store.read())
            latest().dismiss()

            val direct=PlaybackSettingsPanel(activity,game,{},{},{},{},liveVideoMode=VideoMode.LOW_LATENCY,liveDirectOutput=true)
            direct.showUpscaling()
            val texts=all(latest().body).filterIsInstance<TextView>()
            assertTrue(texts.any { it.text.contains("filtros salvos ficam inativos") })
            assertFalse(texts.any { it.text.contains("HDR10+ simulado") || it.text.contains("Dolby Vision") || it.text.contains("Perfil de imagem:") })
            assertEquals(automatic,game.read())
            latest().dismiss()
            store.save(global.copy(tryDirectOutput=true))
            panel.showImage()
            assertFalse(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("HDR10+ simulado") || it.text.contains("Laboratório de imagem:") })
            click("Vídeo e transmissão")
            click("Renderizadores: Saída direta")
            click("Renderizador Nativo")
            assertEquals(global,store.read())
            latest().panel.findViewWithTag<TextView>("settings-section-image").performClick()
            assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("HDR10+ simulado") })
            latest().dismiss()

            live.showUpscaling()
            click("Salvar ajustes em: Este jogo")
            assertEquals(automatic,game.read())
            click("Padrão do xCloud")
            assertFalse(game.enabled)
            assertEquals(global,game.read())
            latest().dismiss()
        } finally { c.pause().stop().destroy() }
    }

    @Test fun generationSummaryDistinguishesThermalTargetAndActualSubmissions() {
        UiText.apply(org.robolectric.RuntimeEnvironment.getApplication(), AppLanguage.PORTUGUESE)
        val state = FrameGenerationSnapshot(FrameGenerationPhase.UNAVAILABLE, submittedPerSecond = 59.8)
        assertTrue(state.text(75, true).contains("Meta de 75 FPS por limite térmico"))
        assertTrue(state.text(75, true).contains("enviados/s 59.8"))
        assertTrue(state.text(90).contains("Quadro intermediário indisponível"))
        assertFalse(state.text(90).contains("térmico"))
        assertFalse(state.text().contains("Meta"))
    }

    @Test fun catalogAndLiveMenuEditTheSameRemoteDefaultWithoutChangingCloud() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            UiText.apply(activity, AppLanguage.PORTUGUESE)
            val cloud = PlaybackSettingsStore(activity)
            val original = PlaybackSettings()
            cloud.save(original)
            val remote = RemoteImageSettings(activity, cloud)
            val catalog = PlaybackSettingsPanel(activity, cloud, {}, {}, {}, {}, remoteImageStore = remote)
            catalog.showImage()
            click("Salvar ajustes em: Padrão do xCloud")
            click("Padrão do Remote Play")
            assertEquals(original, remote.read())
            click("Proporção:")
            click("Zoom")
            click("Perfil de imagem:")
            click("Dolby Vision Dark")
            click("Intensidade:")
            click("50%")
            click("Nitidez simples:")
            click("75%")
            click("Filtros adicionais:")
            click("Degradês:")
            click("25%")
            assertFalse(remote.read().autoFilters)
            assertEquals(25, remote.read().imageTreatment.deband)
            latest().dismiss()
            catalog.showImage()
            click("Laboratório de imagem: Automático")
            click("Laboratório automático: Ativado")
            assertFalse(remote.read().imageLab.autoToneLab)
            latest().dismiss()
            catalog.showImage()
            click("Salvar ajustes em: Padrão do Remote Play")
            click("Padrão do xCloud")
            assertEquals(original, cloud.read())
            click("Perfil de imagem:")
            click("AMD FSR 1.0.2")
            latest().dismiss()

            val live = PlaybackSettingsPanel(activity, RemoteImageSettings(activity, cloud), {}, {}, {}, {},
                liveVideoMode = VideoMode.ADAPTIVE, liveDirectOutput = false)
            live.showUpscaling()
            val targets = all(latest().body).filterIsInstance<TextView>().filter { it.text.contains("Salvar ajustes em") }
            assertEquals("Salvar ajustes em: Padrão do Remote Play", targets.single().text.toString())
            assertFalse(targets.single().isClickable)
            assertEquals(VideoAspect.ZOOM, remote.read().aspect)
            assertEquals(SdrTone.CINEMA_DARK, remote.read().imageTreatment.tone)
            assertEquals(50, remote.read().imageTreatment.toneIntensity)
            assertEquals(75, remote.read().imageTreatment.simpleSharpness)
            click("Perfil de imagem:")
            click("Dolby Vision Bright")
            assertEquals(SdrTone.CINEMA_BRIGHT, remote.read().imageTreatment.tone)
            assertEquals(ImageProfile.FSR, ImageProfiles.selected(cloud.read()))
            assertEquals(VideoAspect.RATIO_16_9, cloud.read().aspect)
            latest().dismiss()
        } finally { controller.pause().stop().destroy() }
    }

    private fun all(v: View): List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun latest()=ShadowDialog.getLatestDialog() as ConsoleDialog
    private fun click(s: String)=all(latest().body).filterIsInstance<TextView>().single {it.isClickable&&it.text.contains(s)}.performClick()
    @Test fun simpleProfilesAndCommonComparisonPersistWithoutOpeningAdvancedControls() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity=controller.get();UiText.apply(activity,AppLanguage.PORTUGUESE)
            activity.getSharedPreferences("stream_preferences",0).edit().clear().commit()
            val store=PlaybackSettingsStore(activity);val before=store.read()
            val panel=PlaybackSettingsPanel(activity,store,{},{},{},{})
            panel.showUpscaling()
            capturePanel(latest(),"image-profiles-simple")
            assertFalse(all(latest().body).filterIsInstance<TextView>().any {it.isClickable&&it.text.contains("Laboratório:")})
            assertEquals(0, store.read().imageTreatment.simpleSharpness)
            click("Nitidez simples:");click("100%")
            click("Perfil de imagem:");click("Perfil leve")
            assertEquals(ImageProfile.LIGHT,ImageProfiles.selected(store.read()))
            capturePanel(latest(),"image-profiles-light")
            click("Intensidade:");click("50%")
            assertEquals(50,store.read().sharpness)
            click("Perfil de imagem:");click("AMD FSR 1.0.2")
            click("Intensidade:");click("75%")
            val fsr=PlaybackSettingsStore(activity).read()
            assertEquals(75,fsr.fsrSharpness)
            assertEquals(100,fsr.imageTreatment.simpleSharpness)
            assertEquals(0,fsr.reconstruction.strength);assertEquals(0,fsr.imageTreatment.temporal)
            click("Perfil de imagem:");click("Imagem original")
            val original=PlaybackSettingsStore(activity).read()
            assertEquals(ImageProfile.ORIGINAL,ImageProfiles.selected(original))
            assertEquals(0,ImageProfiles.forRendering(original).imageTreatment.simpleSharpness)
            assertTrue(all(latest().body).filterIsInstance<TextView>().any { it.text.contains("Nitidez simples: 0%") })
            click("Perfil de imagem:");click("HDR10+ simulado")
            click("Intensidade:");click("100%")
            click("Perfil de imagem:");click("AMD FSR 1.0.2")
            assertEquals(75,ImageProfiles.intensity(store.read()))
            assertEquals(100,ImageProfiles.forRendering(store.read()).imageTreatment.simpleSharpness)
            click("Perfil de imagem:");click("HDR10+ simulado")
            assertEquals(100,ImageProfiles.intensity(store.read()))
            click("Comparação:");click("Dividida")
            assertEquals(ImageComparison.SPLIT,PlaybackSettingsStore(activity).read().imageComparison)
            click("Perfil de imagem:")
            val profiles = all(latest().body).filterIsInstance<TextView>().filter { it.isClickable }
                .map { it.contentDescription.toString().substringBefore(",") }
            assertEquals(listOf("Imagem original", "Perfil leve", "AMD FSR 1.0.2", "HDR10+ simulado",
                "Dolby Vision Bright", "Dolby Vision Dark"), profiles)
            click("AMD FSR 1.0.2")
            click("Intensidade:")
            all(latest().body).filterIsInstance<TextView>().single { it.isClickable && it.contentDescription=="0%" }.performClick()
            val disabledFsr=PlaybackSettingsStore(activity).read()
            assertEquals(FsrMode.FSR1,disabledFsr.fsr)
            assertEquals(FsrMode.OFF,ImageProfiles.forRendering(disabledFsr).fsr)
            assertEquals(100,ImageProfiles.forRendering(disabledFsr).imageTreatment.simpleSharpness)
            click("Restaurar imagem original")
            assertEquals(0,store.read().imageTreatment.simpleSharpness)
            assertEquals(before.resolution,store.read().resolution);assertEquals(before.videoCodec,store.read().videoCodec)
            assertEquals(before.touchMode,store.read().touchMode)
            latest().dismiss()
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun oldCustomChoicesRemainUntouchedAndCompatibilitySuppressesAllComparison() {
        val controller=Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity=controller.get();UiText.apply(activity,AppLanguage.PORTUGUESE)
            val store=PlaybackSettingsStore(activity)
            val old=PlaybackSettings(fsr=FsrMode.FSR1,imageTreatment=ImageTreatmentSettings(cleanup=75))
            store.save(old)
            // Legacy reconstruction comparison does not opt the entire app into the new comparison.
            activity.getSharedPreferences("stream_preferences",0).edit().putString("image_comparison","ORIGINAL").remove("image_comparison_all").commit()
            assertEquals(old,store.read())
            PlaybackSettingsPanel(activity,store,{},{},{},{}).showUpscaling()
            assertTrue(all(latest().body).filterIsInstance<TextView>().any {it.text.toString().contains("Personalizado")})
            assertEquals(old,store.read());latest().dismiss()
            val compatibility=old.copy(videoMode=VideoMode.COMPATIBILITY,imageComparison=ImageComparison.SPLIT)
            assertEquals(ImageComparison.PROCESSED,compatibility.forSession().imageComparison)
        } finally { controller.pause().stop().destroy() }
    }
}
