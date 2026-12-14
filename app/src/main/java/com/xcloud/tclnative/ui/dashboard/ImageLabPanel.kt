package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.*

/** All experimental image controls have one home and an immediate original-image comparison. */
class ImageLabPanel(private val context: Context,private val store: PlaybackSettingsEditor,
    private val changed: (PlaybackSettings)->Unit,private val live: Boolean=false,private val back: ()->Unit) {
    private fun state(v: Boolean)=if(v)UiText.text("Ativado")else UiText.text("Desativado")
    private fun protection(v: HudProtection)=when(v){
        HudProtection.OFF->UiText.text("Desativado")
        HudProtection.AUTO->UiText.text("Automático — textos e bordas")
        HudProtection.CORNERS->UiText.text("Quatro cantos — HUDs")
    }
    private fun generation(v: ExperimentalFrameGeneration) = when (v) {
        ExperimentalFrameGeneration.OFF -> UiText.text("Desativado")
        ExperimentalFrameGeneration.AUTO_30_TO_60 -> UiText.text("30 → até 60 FPS — experimental")
        ExperimentalFrameGeneration.TRIAL_30_TO_60_NO_SUSPENSION -> UiText.text("30 → até 60 FPS — sem suspensão por desempenho")
        ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY -> UiText.text("60 → limite da tela")
        ExperimentalFrameGeneration.TRIAL_60_TO_120 -> UiText.text("60 → até 120 FPS — teste")
    }
    private fun scale(v: ImageSupersampling)=if(v==ImageSupersampling.OFF)UiText.text("Desativado")else String.format(UiText.locale,"%.2f×",v.scale)
    private fun save(base: PlaybackSettings, lab: ImageLabSettings) {
        changed(store.update(base,base.copy(imageLab=lab.bounded())))
        show()
    }
    fun show(): ConsoleDialog {
        val base=store.read()
        val lab=base.imageLab
        val tone = base.imageTreatment.toneActive && base.videoMode != VideoMode.COMPATIBILITY
        val automatic = tone && lab.autoToneLab
        return ConsoleDialog(context,UiText.text("Laboratório de imagem — experimental")).apply {
            if (tone) {
                addMenuItem(UiText.text("Laboratório automático: {0}", UiText.nested(state(automatic)))) {
                    save(base, lab.copy(autoToneLab = !automatic))
                }
            }
            if (automatic) {
                body.addView(text(UiText.text("Protege textos e ajusta os detalhes conforme a fluidez, a memória e o aquecimento. Desative o automático para usar seus ajustes salvos."),18))
            } else body.addView(text(UiText.text("Começa desativado. Ative uma opção por vez. Reconstrução e superamostragem mudam a imagem; geração de quadros pode aumentar o atraso. A proteção reduz efeitos pesados sem mudar suas escolhas salvas."),18))
            if(DevicePerformancePolicy.read(context).constrainedMemory)
                body.addView(text(UiText.text("Pouca memória: usa reconstrução leve; neural, superamostragem e geração ficam suspensas neste aparelho."),18))
            if (!live) addMenuItem(UiText.text("Comparar renderizadores")) {
                context.startActivity(android.content.Intent(context, com.xcloud.tclnative.renderer.trial.RendererTrialActivity::class.java))
            }
            if (!automatic) addMenuItem(UiText.text("Laboratório: {0}",UiText.nested(state(lab.enabled)))) {save(base,lab.copy(enabled=!lab.enabled))}
            if (lab.enabled && !automatic) {
                addMenuItem(UiText.text("Restauração residual: {0}%",UiText.nested(lab.restoration))){
                    val levels=listOf(0,25,35,50,75,100)
                    choose(UiText.text("Restauração residual"),UiText.text("Realça detalhes com limites de luminância e cor. 0% desliga esta reconstrução. Neural usa o pequeno modelo do app quando suportado; sem suporte, aplica reconstrução espacial."),
                        levels.map {"$it%" to (it==lab.restoration)}){save(base,lab.copy(restoration=levels[it]))}
                }
                addMenuItem(UiText.text("Reconstrução neural: {0}",UiText.nested(state(lab.neural)))){save(base,lab.copy(neural=!lab.neural))}
                addMenuItem(UiText.text("Proteção de HUDs e textos: {0}",UiText.nested(protection(lab.protection)))){
                    choose(UiText.text("Proteção de HUDs e textos"),UiText.text("Automático procura traços finos de alto contraste; não é reconhecimento de texto. Quatro cantos preserva regiões fixas. Os controles virtuais do app ficam fora do vídeo."),
                        HudProtection.entries.map {protection(it) to (it==lab.protection)}){save(base,lab.copy(protection=HudProtection.entries[it]))}
                }
                addMenuItem(UiText.text("Superamostragem: {0}",UiText.nested(scale(lab.supersampling)))){
                    choose(UiText.text("Superamostragem"),UiText.text("Processa em tamanho intermediário maior e reduz à saída atual. Não muda a resolução pedida ao Xbox. Pode suavizar contornos; exige mais GPU e memória. O tamanho efetivo aparece no diagnóstico."),
                        ImageSupersampling.entries.map {scale(it) to (it==lab.supersampling)}){save(base,lab.copy(supersampling=ImageSupersampling.entries[it]))}
                }
            }
            if (lab.enabled || automatic) {
                val current = if (lab.enabled) lab.frameGeneration else ExperimentalFrameGeneration.OFF
                if(!live) addMenuItem(UiText.text("Geração de quadros: {0}",UiText.nested(generation(current)))){
                    choose(UiText.text("Geração de quadros"),UiText.join(
                        UiText.text("Aplica na próxima partida. O modo 30 → 60 aceita conteúdo a 30 FPS, inclusive duplicado em transmissões a 60. O teste 60 → 120 exige quadros distintos a 60 FPS, tela a 120 Hz ou mais e apresentação automática. Ambos requerem GLES 3 e até 2,5 MP por quadro. A geração pode acrescentar atraso e artefatos."), "\n",
                        UiText.text("No modo Limite da tela, use apresentação automática e vídeo a 60 FPS. A meta acompanha a tela acima de 60 Hz, até 120 FPS. Em 90 Hz, a meta é 90 FPS.")),
                        ExperimentalFrameGeneration.entries.map {generation(it) to (it==current)}) {
                            val selected = ExperimentalFrameGeneration.entries[it]
                            save(base,lab.copy(enabled=lab.enabled || selected!=ExperimentalFrameGeneration.OFF, frameGeneration=selected))
                        }
                }
                val comparison = if (automatic) base.effectiveImageComparison() else lab.comparison
                addMenuItem(UiText.text("Comparação: {0}",UiText.nested(comparison.label))){
                    choose(UiText.text("Comparação"),UiText.text("Compara o mesmo quadro, mantendo os ajustes de cor. Original e Dividida suspendem a geração; reative-a na próxima partida."),
                        ImageComparison.entries.map {it.label to (it==comparison)}) {
                            val selected = ImageComparison.entries[it]
                            if (automatic) {
                                changed(store.update(base, base.copy(imageComparison=selected, imageLab=lab.copy(comparison=ImageComparison.PROCESSED))))
                                this@ImageLabPanel.show()
                            } else save(base,lab.copy(comparison=selected))
                        }
                }
                if (!automatic) addMenuItem(UiText.text("Desativar laboratório")){save(base,lab.copy(enabled=false))}
            }
            addAction(UiText.text("Voltar"),back);setOnCancelListener{back()};show()
        }
    }
    private fun choose(title: String,description: String,rows: List<Pair<String,Boolean>>,select: (Int)->Unit){
        ConsoleDialog(context,title).apply {
            body.addView(text(description,18))
            rows.forEachIndexed {i,(label,selected)->val row=addMenuItem((if(selected) "✓  " else "○  ")+label){select(i)};if(selected)focusFirst(row)}
            addAction(UiText.text("Voltar")){this@ImageLabPanel.show()};setOnCancelListener{this@ImageLabPanel.show()};show()
        }
    }
}
