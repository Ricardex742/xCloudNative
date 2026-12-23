package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.*

/** Manual image controls have one home and an immediate original-image comparison. */
class ImageLabPanel(private val context: Context,private val store: PlaybackSettingsEditor,
    private val changed: (PlaybackSettings)->Unit,private val live: Boolean=false,
    private val preview: () -> ImageComparison? = { null }, private val back: ()->Unit) {
    private fun state(v: Boolean)=if(v)UiText.text("Ativado")else UiText.text("Desativado")
    private fun protection(v: HudProtection)=when(v){
        HudProtection.OFF->UiText.text("Desativado")
        HudProtection.AUTO->UiText.text("Automático — textos e bordas")
        HudProtection.CORNERS->UiText.text("Quatro cantos — HUDs")
    }
    private fun generation(v: ExperimentalFrameGeneration) = when (v) {
        ExperimentalFrameGeneration.OFF -> UiText.text("Desativado")
        ExperimentalFrameGeneration.AUTO -> UiText.text("Automático")
        else -> UiText.text("Personalizado")
    }
    private fun scale(v: ImageSupersampling)=if(v==ImageSupersampling.OFF)UiText.text("Desativado")else String.format(UiText.locale,"%.2f×",v.scale)
    private fun save(base: PlaybackSettings, lab: ImageLabSettings, onReturn: () -> Unit = { show() }) {
        changed(store.update(base,base.copy(imageLab=lab.bounded())))
        onReturn()
    }
    fun show(): ConsoleDialog {
        val base=store.read()
        val lab=base.imageLab
        // The parent already checks the active session mode, which can differ from the saved mode.
        val tone = base.imageTreatment.tone != SdrTone.OFF
        val automatic = ImageProfiles.automaticLab(base)
        return settingsPanel(context, UiText.text("Laboratório de imagem"), ConsoleGlyph.IMAGE, ConsolePanelPurpose.SETTINGS_LIST).apply {
            if (ImageProfiles.supportsAutomaticLab(base)) {
                addMenuItem(UiText.text("Laboratório automático: {0}", UiText.nested(state(automatic)))) {
                    save(base, if (tone) lab.copy(autoToneLab = !automatic) else lab.copy(autoLab = !automatic))
                }
            } else {
                body.addView(text(UiText.text("Laboratório automático: {0}",
                    UiText.nested(UiText.text("Indisponível"))),18))
            }
            if (automatic) {
                body.addView(text(UiText.text("Protege textos e ajusta os detalhes conforme a fluidez, a memória e o aquecimento. Desative o automático para usar seus ajustes salvos."),18))
            } else body.addView(text(UiText.text("Começa desativado. Ative uma opção por vez. Reconstrução e superamostragem mudam a imagem; geração de quadros pode aumentar o atraso. A proteção reduz efeitos pesados sem mudar suas escolhas salvas."),18))
            if(DevicePerformancePolicy.read(context).constrainedMemory)
                body.addView(text(UiText.text("Pouca memória: usa reconstrução leve; neural, superamostragem e geração ficam suspensas neste aparelho."),18))
            if (!live) addMenuItem(UiText.text("Comparar renderizadores")) {
                context.startActivity(android.content.Intent(context, com.xcloud.tclnative.renderer.trial.RendererTrialActivity::class.java))
            }
            if (!automatic) addMenuItem(UiText.text("Laboratório: {0}",UiText.nested(state(lab.enabled)))) {save(base,lab.copy(enabled=!lab.enabled, autoLab=false))}
            if (lab.enabled && !automatic) {
                addMenuItem(UiText.text("Restauração residual: {0}%",UiText.nested(lab.restoration))){
                    val levels=listOf(0,25,35,50,75,100)
                    choose(UiText.text("Restauração residual"),UiText.text("Realça detalhes com limites de luminância e cor. 0% desliga esta reconstrução. Neural usa o pequeno modelo do app quando suportado; sem suporte, aplica reconstrução espacial."),
                        levels.map {"$it%" to (it==lab.restoration)}){save(base,lab.copy(restoration=levels[it]))}
                }
                addMenuItem(FeatureStatus.EXPERIMENTAL.label(UiText.text("Reconstrução neural: {0}",UiText.nested(state(lab.neural))))){save(base,lab.copy(neural=!lab.neural))}
                addMenuItem(UiText.text("Proteção de HUDs e textos: {0}",UiText.nested(protection(lab.protection)))){
                    choose(UiText.text("Proteção de HUDs e textos"),UiText.text("Automático procura traços finos de alto contraste; não é reconhecimento de texto. Quatro cantos preserva regiões fixas. Os controles virtuais do app ficam fora do vídeo."),
                        HudProtection.entries.map {protection(it) to (it==lab.protection)}){save(base,lab.copy(protection=HudProtection.entries[it]))}
                }
                addMenuItem(FeatureStatus.REVIEW.label(UiText.text("Superamostragem: {0}",UiText.nested(scale(lab.supersampling))))){
                    choose(UiText.text("Superamostragem"),UiText.text("Processa em tamanho intermediário maior e reduz à saída atual. Não muda a resolução pedida ao Xbox. Pode suavizar contornos; exige mais GPU e memória. O tamanho efetivo aparece no diagnóstico."),
                        ImageSupersampling.entries.map {scale(it) to (it==lab.supersampling)}){save(base,lab.copy(supersampling=ImageSupersampling.entries[it]))}
                }
            }
            addGeneration(this, base) { this@ImageLabPanel.show() }
            if (lab.enabled || automatic) {
                val comparison = preview() ?: base.effectiveImageComparison()
                addMenuItem(UiText.text("Comparação: {0}",UiText.nested(comparison.label))){
                    choose(UiText.text("Comparação"),UiText.text("Compara o mesmo quadro, mantendo os ajustes de cor. Original e Dividida suspendem a geração; reative-a na próxima partida."),
                        ImageComparison.entries.map {it.label to (it==comparison)}) {
                            val selected = ImageComparison.entries[it]
                            changed(store.update(base, base.withImageComparison(selected)))
                            this@ImageLabPanel.show()
                        }
                }
                if (!automatic) addMenuItem(UiText.text("Desativar laboratório")){save(base,lab.copy(enabled=false))}
            }
            addAction(UiText.text("Voltar"),back);setOnCancelListener{back()};show()
        }
    }
    internal fun addGeneration(dialog: ConsoleDialog, base: PlaybackSettings, onReturn: () -> Unit) {
        val lab = base.imageLab
        if (live) {
            if (lab.frameGeneration.custom) addProtections(dialog,base,onReturn)
            return
        }
        dialog.addMenuItem(ConsoleGlyph.SPEED, UiText.text("Geração de quadros: {0}", UiText.nested(generation(lab.frameGeneration)))) {
            showGeneration(onReturn)
        }
    }

    private fun showGeneration(backToParent: () -> Unit) {
        val base = store.read()
        val lab = base.imageLab
        val mode = lab.frameGeneration
        val reopen = { showGeneration(backToParent) }
        val help = UiText.join(
            "30 → 60 FPS\n",
            FeatureStatus.REVIEW.label("30 → 45 FPS"), "\n",
            FeatureStatus.EXPERIMENTAL.label("60 → 90 / 120 FPS"), "\n\n",
            UiText.text("Detecta 30 ou 60 FPS e gera até um quadro extra por par, respeitando a tela e o limite de 120 FPS. Use a exibição automática. Aplica na próxima partida e pode aumentar o atraso.")
        )
        settingsPanel(context, UiText.text("Geração de quadros"), ConsoleGlyph.SPEED, ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(help,18))
            for (option in listOf(ExperimentalFrameGeneration.OFF, ExperimentalFrameGeneration.AUTO, lab.customSource)) {
                val active = mode == option
                val row = addMenuItem((if (active) "●  " else "○  ") + generation(option)) {
                    save(base, lab.selectGeneration(option), reopen)
                }
                if (active) focusFirst(row)
            }
            if (mode.custom) {
                fun sourceLabel(value: ExperimentalFrameGeneration) = if (value.detectsSource) UiText.text("Automático")
                    else "${value.sourceFps} FPS"
                fun targetLabel(value: GenerationDestination) = when (value) {
                    GenerationDestination.DISPLAY -> UiText.text("Limite da tela")
                    GenerationDestination.FPS_60 -> "60 FPS"
                    GenerationDestination.FPS_90, GenerationDestination.FPS_120 ->
                        FeatureStatus.EXPERIMENTAL.label("${value.fps} FPS")
                }
                fun factorLabel(value: GenerationMultiplier) = when (value) {
                    GenerationMultiplier.AUTO -> UiText.text("Automático")
                    GenerationMultiplier.X150 -> String.format(UiText.locale,"%.1f×",1.5)
                    GenerationMultiplier.X200 -> "2×"
                }
                fun <T> setting(label: String, current: T, values: List<T>, format: (T) -> String,
                                edit: (T) -> ImageLabSettings) {
                    addMenuItem(UiText.join(label," · ",format(current))) {
                        choose(label,help,values.map {format(it) to (it == current)},reopen) {
                            save(base,edit(values[it]),reopen)
                        }
                    }
                }
                setting(UiText.text("FPS de origem"),mode,listOf(ExperimentalFrameGeneration.CUSTOM_AUTO,
                    ExperimentalFrameGeneration.AUTO_30_TO_60, ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY),::sourceLabel) {
                    val next = lab.selectGeneration(it)
                    if (it == ExperimentalFrameGeneration.AUTO_30_TO_60 ||
                        it == ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY && next.destination == GenerationDestination.FPS_60)
                        next.copy(destination=GenerationDestination.DISPLAY) else next
                }
                setting(UiText.text("FPS de destino"),lab.destination,GenerationDestination.entries.filter {
                    it == GenerationDestination.DISPLAY || it.fps > (if (mode.detectsSource) 30 else mode.sourceFps) &&
                        it.fps <= mode.sourceFps * 2
                },::targetLabel) { lab.copy(destination=it) }
                setting(UiText.text("Multiplicador"),lab.multiplier,GenerationMultiplier.entries,::factorLabel) {
                    lab.copy(multiplier=it)
                }
                addProtections(this,base,reopen)
            }
            addAction(UiText.text("Voltar"),backToParent)
            setOnCancelListener { backToParent() }
            show()
        }
    }

    private fun addProtections(dialog: ConsoleDialog, base: PlaybackSettings, onReturn: () -> Unit) {
        val lab = base.imageLab
        dialog.body.addView(dialog.text(UiText.text("Se a carga continuar alta, a proteção de desempenho pausa a geração por dois segundos e tenta de novo."),18))
        val performance = if (lab.generationPerformanceProtection) UiText.text("Ativada") else UiText.text("Desativada")
        if (android.os.Build.VERSION.SDK_INT >= 29) addThermalSwitch(dialog,base,onReturn)
        dialog.addMenuItem(ConsoleGlyph.SPEED,UiText.join(UiText.text("Proteção de desempenho")," · ",performance)) {
            save(base,lab.copy(generationPerformanceProtection=!lab.generationPerformanceProtection),onReturn)
        }
    }

    private fun addThermalSwitch(dialog: ConsoleDialog, base: PlaybackSettings, onReturn: () -> Unit) {
        val lab = base.imageLab
        val isProtected = lab.generationThermalProtection
        val status = if (isProtected) UiText.text("Ativada") else UiText.text("Desativada")
        dialog.addMenuItem(ConsoleGlyph.SPEED, UiText.text("Proteção térmica da geração · {0}", UiText.nested(status))) {
            if (!isProtected) {
                save(base,lab.copy(generationThermalProtection=true),onReturn)
            } else {
                settingsPanel(context, UiText.text("Desativar a proteção térmica da geração?"),
                    ConsoleGlyph.SPEED, ConsolePanelPurpose.SETTINGS_LIST).apply {
                    body.addView(text(UiText.text("O app poderá continuar gerando quadros mesmo com alertas térmicos moderados ou graves. Isso pode aquecer mais o aparelho, gastar mais bateria e causar quedas de FPS ou atraso na resposta do controle. A geração ainda pausa em nível crítico ou com a economia de energia ativa. As proteções do Android continuam funcionando."),18))
                    focusFirst(addMenuItem(UiText.text("Cancelar"),onReturn))
                    addMenuItem(UiText.text("Desativar proteção")) {
                        save(base,lab.copy(generationThermalProtection=false),onReturn)
                    }
                    setOnCancelListener { onReturn() }
                    show()
                }
            }
        }
    }

    private fun choose(title: String, description: String, rows: List<Pair<String,Boolean>>,
                       onReturn: () -> Unit = { show() }, select: (Int)->Unit) {
        settingsPanel(context, title, ConsoleGlyph.SLIDERS, ConsolePanelPurpose.SETTINGS_LIST).apply {
            body.addView(text(description,18))
            rows.forEachIndexed {i,(label,selected)->val row=addMenuItem((if(selected) "✓  " else "○  ")+label){select(i)};if(selected)focusFirst(row)}
            addAction(UiText.text("Voltar"), onReturn);setOnCancelListener { onReturn() };show()
        }
    }
}
