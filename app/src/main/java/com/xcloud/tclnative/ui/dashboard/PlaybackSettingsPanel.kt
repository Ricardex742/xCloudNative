package com.xcloud.tclnative.ui.dashboard

import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.view.Surface
import android.view.View
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.TextView
import android.content.ClipData
import android.content.ClipboardManager
import com.xcloud.tclnative.diagnostics.AppMemoryDiagnostics
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.GyroController
import com.xcloud.tclnative.webrtc.GyroInputProbe
import com.xcloud.tclnative.webrtc.JoystickLayout
import com.xcloud.tclnative.webrtc.StreamResolution
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SettingsPage { ROOT, VIDEO, IMAGE, APPEARANCE, NETWORK, CONTROLS, PHYSICAL, MOUSE, GYRO, RUMBLE, AUDIO, DIAGNOSTICS, ACCOUNT, TREATMENT, UPSCALING }

private val SettingsPage.icon: ConsoleGlyph get() = when (this) {
    SettingsPage.ROOT -> ConsoleGlyph.SETTINGS
    SettingsPage.VIDEO -> ConsoleGlyph.DISPLAY
    SettingsPage.IMAGE, SettingsPage.UPSCALING -> ConsoleGlyph.IMAGE
    SettingsPage.TREATMENT -> ConsoleGlyph.SLIDERS
    SettingsPage.APPEARANCE -> ConsoleGlyph.PALETTE
    SettingsPage.NETWORK -> ConsoleGlyph.NETWORK
    SettingsPage.CONTROLS, SettingsPage.PHYSICAL, SettingsPage.RUMBLE -> ConsoleGlyph.CONTROLLER
    SettingsPage.MOUSE -> ConsoleGlyph.KEYBOARD
    SettingsPage.GYRO -> ConsoleGlyph.GYROSCOPE
    SettingsPage.AUDIO -> ConsoleGlyph.AUDIO
    SettingsPage.DIAGNOSTICS -> ConsoleGlyph.DIAGNOSTICS
    SettingsPage.ACCOUNT -> ConsoleGlyph.ACCOUNT
}

/** Explicit single-choice menus: opening a row does not change the selected value. */
class PlaybackSettingsPanel(
    private val context: Context,
    private val primaryStore: PlaybackSettingsEditor,
    private val changed: (PlaybackSettings) -> Unit,
    private val subscription: () -> Unit,
    private val refresh: () -> Unit,
    private val switchAccount: () -> Unit,
    private val testRumble: () -> Unit = {},
    private val homeShortcuts: () -> Unit = {},
    private val lastReport: () -> Unit = {},
    private val sessionOptions: () -> Unit = {},private val controllerProfiles: () -> Unit = {},
    private val onPageEntered: (SettingsPage) -> Unit = {},
    private val catalogInformation: () -> String? = { null },
    private val backgrounds: () -> List<SeriesWallpaper> = { emptyList() },
    private val refreshPlaytime: () -> Unit = {},
    private val playtimeInformation: () -> String = { com.xcloud.tclnative.catalog.CloudPlaytime().diagnostics() },
    private val friends: (() -> Unit)?=null,private val gameShortcut: (() -> Unit)?=null,
    private val sessionPanel: SessionOptionsPanel?=null,private val back: () -> Unit={},
    private val allowAccountChanges: Boolean=true,
    private val gameControls: (() -> Unit)?=null,private val recovery: (() -> Unit)?=null,
    private val currentDiagnostics: (() -> Unit)?=null,private val microphone: (() -> Unit)?=null,
    private val statisticsChanged: () -> Unit={},
    private val microphoneLabel: () -> String={ UiText.text("Ativar microfone") },
    private val liveVideoMode: VideoMode?=null,
    private val liveDirectOutput: Boolean?=null,
    private val liveGyro: Boolean=false,
    private val videoMemoryInformation: () -> String? = { null },
    private val buyHours: (() -> Unit)? = null,
    private val nanoCloudConnect: ((() -> Unit) -> Unit)? = null,
    private val sessionHistory: (() -> Unit)? = null,
    private val sessionData: ((() -> Unit) -> Unit)? = null,
    private val startupTiming: (() -> Unit)? = null,
    private val gyroControllerId: () -> Int? = { null },
    private val recentHomeChannel: (() -> Unit)? = null,
    private val cloudConnectionTest: ((() -> Unit) -> Unit)? = null,
    private val gameImageScope: (() -> Boolean)? = null,
    private val switchImageScope: (() -> Unit)? = null,
    private val imageStatus: (() -> String)? = null,
    private val comparisonPreview: () -> ImageComparison? = { null },
    private val soundOptions: ((() -> Unit) -> Unit)? = null,
    private val screenOptions: (() -> Unit)? = null,
    private val phonePad: (() -> Unit)? = null,
    private val backup: (() -> Unit)? = null,
    private val toggleOriginal: (() -> Unit)? = null,
    private val remoteImageStore: PlaybackSettingsEditor? = null
) {
    private var currentPage=SettingsPage.ROOT
    private var editingRemote = false
    private val store: PlaybackSettingsEditor
        get() = when (currentPage) {
            SettingsPage.IMAGE, SettingsPage.UPSCALING, SettingsPage.TREATMENT ->
                if (editingRemote && remoteImageStore != null) remoteImageStore else primaryStore
            else -> primaryStore
        }
    private var upscalingBack: () -> Unit = { showImage() }
    // Image controls are shared by the catalog tab and the in-game panel.
    private var imagePage = SettingsPage.IMAGE
    private fun returnToImage() { open(imagePage) }
    private var gyroBack: () -> Unit = { showControls() }
    private var appearanceBack: (() -> Unit)?=null
    private fun directOutput(value: PlaybackSettings) = liveDirectOutput ?: value.tryDirectOutput
    private fun directNotice() = UiText.text("A Saída direta usa H.264 por hardware e prioriza o menor atraso. Os filtros salvos ficam inativos.")
    private fun toneHelp() = UiText.text("Simulações em SDR. Dolby Vision Bright abre as sombras para salas claras. Dolby Vision Dark dá mais profundidade à noite. Ambos usam tons quentes. HDR10+ ajusta contraste e cor por cena.")
    private fun compatibility(value: PlaybackSettings)=(liveVideoMode ?: value.videoMode)==VideoMode.COMPATIBILITY
    private fun resetImageLab(value: PlaybackSettings)=if(liveVideoMode==null) ImageLabSettings()
        else value.imageLab.copy(enabled=false,restoration=35,protection=HudProtection.AUTO,
            supersampling=ImageSupersampling.OFF,comparison=ImageComparison.PROCESSED,neural=false,autoToneLab=true,autoLab=true)
    private fun enter(page: SettingsPage) { currentPage=page;onPageEntered(page) }
    fun open(page: SettingsPage): ConsoleDialog = when(page) {
        SettingsPage.ROOT -> show();SettingsPage.VIDEO -> showVideo();SettingsPage.IMAGE -> showImage();SettingsPage.APPEARANCE -> showAppearance()
        SettingsPage.NETWORK -> showNetwork();SettingsPage.CONTROLS -> showControls();SettingsPage.PHYSICAL -> showPhysical()
        SettingsPage.MOUSE -> showMouse();SettingsPage.GYRO -> showGyro();SettingsPage.RUMBLE -> showRumble()
        SettingsPage.AUDIO -> showAudio();SettingsPage.DIAGNOSTICS -> showDiagnostics();SettingsPage.ACCOUNT -> showAccount()
        SettingsPage.TREATMENT -> showTreatment()
        SettingsPage.UPSCALING -> showUpscaling()
    }
    private fun settingsDialog(title: String, glyph: ConsoleGlyph = currentPage.icon) =
        settingsPanel(context, title, glyph, ConsolePanelPurpose.SETTINGS_LIST)
    private fun category(page: SettingsPage,title: String,rows: List<ConsoleAction>,parent: SettingsPage=SettingsPage.ROOT): ConsoleDialog {
        enter(page)
        return settingsMenu(context, title, page.icon, rows, ConsolePanelPurpose.SETTINGS_LIST) { open(parent) }
    }

    fun show(): ConsoleDialog = showSettings(SettingsPage.ROOT)
    fun showVideo(): ConsoleDialog = showSettings(SettingsPage.VIDEO)
    fun showNetwork(): ConsoleDialog = showSettings(SettingsPage.NETWORK)
    fun showControls(): ConsoleDialog = showSettings(SettingsPage.CONTROLS)

    private fun showSettings(initial: SettingsPage): ConsoleDialog {
        val dialog=settingsDialog(UiText.text("Configurações"), initial.icon)
        val tabs=LinearLayout(context).apply { orientation=LinearLayout.HORIZONTAL;isBaselineAligned=false }
        val pages=listOf(
            Triple(SettingsPage.ROOT, UiText.text("Geral"), ConsoleGlyph.SETTINGS),
            Triple(SettingsPage.VIDEO, UiText.text("Vídeo"), ConsoleGlyph.DISPLAY),
            Triple(SettingsPage.IMAGE, UiText.text("Imagem"), ConsoleGlyph.IMAGE),
            Triple(SettingsPage.NETWORK, UiText.text("Rede"), ConsoleGlyph.NETWORK),
            Triple(SettingsPage.CONTROLS, UiText.text("Controles"), ConsoleGlyph.CONTROLLER),
            Triple(SettingsPage.AUDIO, UiText.text("Áudio"), ConsoleGlyph.AUDIO)
        )
        val buttons=linkedMapOf<SettingsPage,TextView>()
        fun select(page: SettingsPage) {
            enter(page)
            dialog.useSettingsIcon(page.icon)
            pages.forEach { (section,label) -> buttons[section]?.apply {
                isSelected=section==page
                text=UiText.join(if(isSelected) "✓ " else "",label)
            } }
            dialog.clearSettingsRows()
            when(page) {
                SettingsPage.VIDEO -> appendVideo(dialog)
                SettingsPage.IMAGE -> appendImage(dialog, store.read())
                SettingsPage.NETWORK -> appendNetwork(dialog)
                SettingsPage.CONTROLS -> appendControls(dialog)
                SettingsPage.AUDIO -> appendAudio(dialog) { showAudio() }
                else -> with(dialog) {
                    addSetting(UiText.text("Aparência e temas"),UiText.text("Tema, cor e idioma do aplicativo."),ConsoleGlyph.PALETTE) { showAppearance() }
                    if (Build.VERSION.SDK_INT >= 29) {
                        addMenuItem(ConsoleGlyph.SETTINGS, UiText.text("Ocultar notificações durante o jogo")) {
                            GameplayNotificationsPanel(context) { showSettings(SettingsPage.ROOT) }.show()
                        }
                    }
                    addSetting(UiText.text("Conta e amigos"),UiText.text("Contas Xbox, tempo de jogo e catálogo."),ConsoleGlyph.ACCOUNT) { showAccount() }
                    backup?.let { addMenuItem(ConsoleGlyph.SETTINGS, UiText.text("Backup e restauração"), it) }
                    recentHomeChannel?.let { addMenuItem(ConsoleGlyph.RECENT, UiText.text("Jogados recentemente na TV"), it) }
                    addSetting(UiText.text("Ajuda e diagnóstico"),UiText.text("Estatísticas e informações para resolver problemas."),ConsoleGlyph.DIAGNOSTICS) { showDiagnostics() }
                }
            }
        }
        val tabHeight = maxOf(dialog.touchSize(), dialog.px(64))
        pages.forEachIndexed { index,(page,label,glyph) ->
            val tab=dialog.keyButton(label) { select(page) }.apply {
                tag="settings-section-${page.name.lowercase(java.util.Locale.ROOT)}"
                minHeight=dialog.touchSize()
                setPadding(dialog.px(4),dialog.px(6),dialog.px(4),dialog.px(3))
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,dialog.px(19).toFloat())
                maxLines=1
                if (Build.VERSION.SDK_INT >= 26) setAutoSizeTextTypeUniformWithConfiguration(
                    dialog.px(12).coerceAtLeast(1), dialog.px(19).coerceAtLeast(2), 1,
                    android.util.TypedValue.COMPLEX_UNIT_PX)
                dialog.setIcon(this, glyph, 23, above = true)
            }
            buttons[page]=tab
            tabs.addView(tab,LinearLayout.LayoutParams(0,tabHeight,1f).apply { if(index<pages.lastIndex) marginEnd=dialog.px(4) })
        }
        dialog.setSettingsNavigation(tabs)
        select(initial)
        dialog.addAction(UiText.text("Voltar"),back)
        dialog.setOnCancelListener { back() }
        dialog.show()
        return dialog
    }

    private fun appendVideo(dialog: ConsoleDialog) = with(dialog) {
        val value=store.read()
        addSection(UiText.text("Vídeo e transmissão"), body, ConsoleGlyph.VIDEO)
        if (sessionPanel != null) sessionPanel.appendTransmission(this, { showVideo() })
        else addSetting(UiText.text("Resolução: {0}",UiText.nested(value.forSession().resolution.label)),
            UiText.text("Qualidade do vídeo recebido. Vale na próxima partida."),ConsoleGlyph.DISPLAY) { chooseResolution() }
        val directSelected = directOutput(value)
        addMenuItem(ConsoleGlyph.DISPLAY, UiText.text("{0}: {1}",
            UiText.nested(UiText.text("Renderizadores")), UiText.nested(rendererLabel(directSelected)))) { chooseRenderer() }
        addMenuItem(ConsoleGlyph.VIDEO,UiText.text("Codec: {0}",UiText.nested(sessionCodec(value).label))) { chooseCodec() }
        addMenuItem(ConsoleGlyph.SPEED,UiText.text("Fluidez: {0}",UiText.nested(value.presentationPacing.label))) { choosePacing() }
        addMenuItem(ConsoleGlyph.DISPLAY,UiText.text("Ajuste automático da tela: {0}", UiText.nested(
            if(value.matchDisplayMode) UiText.text("Ativado") else UiText.text("Desativado")))) {
            save(value,value.copy(matchDisplayMode=!value.matchDisplayMode)) { showVideo() }
        }
        addMenuItem(ConsoleGlyph.VIDEO,UiText.text("Modo de vídeo: {0}",UiText.nested(value.videoMode.label))) { chooseVideo() }
        if (sessionPanel != null) addSetting(
            UiText.text("Resolução: {0}", UiText.nested(value.forSession().resolution.label)),
            UiText.text("Padrão do aparelho"), ConsoleGlyph.DISPLAY) { chooseResolution() }
        if (screenOptions != null || sessionPanel == null) {
            addSection(UiText.text("Imagem e tela"), body, ConsoleGlyph.DISPLAY)
            screenOptions?.let { addMenuItem(ConsoleGlyph.DISPLAY, UiText.text("Tablet e tela externa"), it) }
            if (sessionPanel == null) addMenuItem(ConsoleGlyph.DISPLAY,
                UiText.text("Proporção: {0}",UiText.nested(value.aspect.label))) { chooseAspect { showVideo() } }
        }
        addSection(UiText.text("Testes de desempenho"), body, ConsoleGlyph.SPEED)
        if (directSelected) addTrial(UiText.text("MediaCodec assíncrono"), value.tryAsyncDirectDecoder,
            UiText.text("Saída direta — experimental")) {
            save(value, value.copy(tryAsyncDirectDecoder = !value.tryAsyncDirectDecoder)) { showVideo() }
        }
        addTrial(UiText.text("Decoder H.264 alternativo"), value.tryAlternateDecoder,
            UiText.text("Requer H.264 e o modo Adaptativo.")) {
            save(value, value.copy(tryAlternateDecoder = !value.tryAlternateDecoder)) { showVideo() }
        }
        addTrial(UiText.text("Sincronização por fence"), value.tryMotionFence,
            UiText.text("Requer geração de quadros.")) {
            save(value, value.copy(tryMotionFence = !value.tryMotionFence)) { showVideo() }
        }
        Unit
    }

    private fun ConsoleDialog.addTrial(label: String, enabled: Boolean, hint: String, toggle: () -> Unit) {
        val state = if (enabled) UiText.text("Ativado") else UiText.text("Desativado")
        addSetting(FeatureStatus.EXPERIMENTAL.label(UiText.text("{0}: {1}", UiText.nested(label), UiText.nested(state))),
            UiText.join(hint, " ", UiText.text("Vale na próxima partida.")), ConsoleGlyph.SPEED, toggle)
    }

    private fun appendNetwork(dialog: ConsoleDialog) {
        sessionPanel?.appendTo(dialog) { showNetwork() }
        sessionData?.let { show -> dialog.addMenuItem(ConsoleGlyph.NETWORK, UiText.text("Uso de dados")) { show { showNetwork() } } }
        dialog.addSection(UiText.text("Rede avançada"))
        val value=store.read()
        dialog.addMenuItem(ConsoleGlyph.NETWORK,UiText.text("IPv4 / IPv6: {0}",UiText.nested(value.ipPreference.label))) { chooseNetwork() }
        dialog.addMenuItem(ConsoleGlyph.LOCATION,UiText.text("Bypass de região: {0}",UiText.nested(RegionBypassStore(context).read().label))) {
            RegionBypassPanel.show(context) { showNetwork() }
        }
    }

    fun showAppearance(onBack: (() -> Unit)?=null): ConsoleDialog {
        if(onBack!=null) appearanceBack=onBack
        val appearance=AppearanceSettingsStore(context)
        val appearanceTheme=appearance.read()
        val rows=mutableListOf(
            settingAction(ConsoleGlyph.DISPLAY,UiText.text("Tema do aplicativo: {0}",UiText.nested(appearanceTheme.layoutLabel))) { chooseTheme() }
        )
        if(appearanceTheme.colors.size>1) rows+=settingAction(ConsoleGlyph.PALETTE,UiText.text("Cores: {0}",UiText.nested(appearanceTheme.colorLabel))) { chooseColors() }
        if(appearanceTheme.scene!=ConsoleScene.NONE) rows+=settingAction(ConsoleGlyph.IMAGE,UiText.text("Fundo dinâmico: {0}",UiText.nested(appearance.motion().label))) { chooseBackgroundMotion() }
        if(appearanceTheme.scene==ConsoleScene.XBOX_SERIES) rows+=settingAction(ConsoleGlyph.SLIDERS,UiText.text("Personalizar Series X|S")) {
            SeriesPersonalizationPanel(context,backgrounds) { showAppearance() }.show()
        }
        rows+=settingAction(ConsoleGlyph.LANGUAGE,UiText.text("Idioma do aplicativo: {0}",UiText.nested(com.xcloud.tclnative.i18n.AppLanguageStore(context).read().nativeName))) {
            LanguageMenu.show(context) { showAppearance() }
        }
        enter(SettingsPage.APPEARANCE)
        return settingsDialog(UiText.text("Aparência e temas")).apply {
            rows.forEach { addSettingsAction(it) }
            val returnToSettings: () -> Unit = { appearanceBack?.invoke() ?: open(SettingsPage.ROOT) }
            addAction(UiText.text("Voltar"),returnToSettings)
            setOnCancelListener { returnToSettings() }
            show()
        }
    }
    private fun chooseBackgroundMotion(): ConsoleDialog {
        enter(SettingsPage.APPEARANCE)
        val preferences=AppearanceSettingsStore(context)
        return settingsDialog(UiText.text("Fundo dinâmico")).apply {
            body.addView(text(UiText.text("Automático respeita a economia de energia e as animações do sistema. Ativado mantém um movimento leve, reduzido em aparelhos modestos ou em economia de energia. O fundo para durante a partida e quando o aplicativo não está visível."),20,color=DashboardTheme.muted))
            BackgroundMotion.entries.forEach { mode ->
                val row=addMenuItem(UiText.text("{0}  {1}",UiText.nested(if(mode==preferences.motion()) "✓" else "○"),UiText.nested(mode.label))) {
                    preferences.saveMotion(mode);showAppearance()
                }
                if(mode==preferences.motion()) focusFirst(row)
            }
            addAction(UiText.text("Voltar")) { showAppearance() };setOnCancelListener { showAppearance() };show()
        }
    }
    fun chooseTheme(): ConsoleDialog {
        val preferences=AppearanceSettingsStore(context)
        return chooseAppearanceStyle(UiText.text("Tema do aplicativo"),UiTheme.layouts,preferences.read().layout,
            showColors=false,select=preferences::selectLayout)
    }
    private fun chooseColors(): ConsoleDialog {
        val preferences=AppearanceSettingsStore(context)
        val selected=preferences.read()
        return chooseAppearanceStyle(UiText.text("Cores"),selected.colors,selected,showColors=true) {
            it.also(preferences::save)
        }
    }
    private fun chooseAppearanceStyle(
        title: String, choices: List<UiTheme>, selected: UiTheme, showColors: Boolean, select: (UiTheme) -> UiTheme
    ): ConsoleDialog {
        enter(SettingsPage.APPEARANCE)
        val host=context
        return settingsPanel(host,title,if(showColors) ConsoleGlyph.PALETTE else ConsoleGlyph.DISPLAY).apply {
            for(theme in choices) {
                val label=if(showColors) theme.colorLabel else theme.layoutLabel
                val selectedMark=UiText.nested(if(theme==selected) "✓" else "○")
                val text=if(showColors) UiText.text("{0}  ■  {1}",selectedMark,UiText.nested(label))
                    else UiText.text("{0}  {1}",selectedMark,UiText.nested(label))
                val glyph = when {
                    showColors -> ConsoleGlyph.PALETTE
                    theme.scene.playStation -> ConsoleGlyph.DISPLAY
                    theme.scene == ConsoleScene.NONE -> ConsoleGlyph.SETTINGS
                    else -> ConsoleGlyph.XBOX
                }
                val row=addMenuItem(glyph,text) {
                    val applied=select(theme)
                    val root=(host as? android.app.Activity)?.findViewById<android.view.View>(android.R.id.content)
                    DashboardTheme.apply(host,applied,root)
                    showAppearance()
                }
                val swatch=row.text.indexOf('■')
                if(showColors && swatch>=0) row.text=android.text.SpannableString(row.text).apply {
                    setSpan(android.text.style.ForegroundColorSpan(theme.accent),swatch,swatch+1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                row.isSelected=theme==selected
                row.contentDescription=UiText.text("{0}{1}",UiText.nested(label),UiText.nested(if(theme==selected) UiText.text(", selecionado") else ""))
                if(theme==selected) focusFirst(row)
            }
            addAction(UiText.text("Voltar")) { showAppearance() };setOnCancelListener { showAppearance() };show()
        }
    }
    fun showImage(): ConsoleDialog = showSettings(SettingsPage.IMAGE)
    private fun serviceDefault(remote: Boolean) =
        UiText.text("Padrão do {0}", UiText.nested(if (remote) "Remote Play" else "xCloud"))

    private fun scopeLabel(target: String) =
        UiText.text("{0}: {1}", UiText.nested(UiText.text("Salvar ajustes em")), UiText.nested(target))

    private fun chooseImageService() {
        choices(UiText.text("Salvar ajustes em"),
            UiText.text("O xCloud e o Remote Play têm ajustes de imagem independentes. Os jogos do xCloud com ajustes próprios continuam usando esses ajustes."),
            listOf(serviceDefault(false) to !editingRemote, serviceDefault(true) to editingRemote),
            ::returnToImage) { index ->
            editingRemote = index == 1
            returnToImage()
        }
    }
    private fun methodName(mode: FsrMode): String = when(mode) {
        FsrMode.OFF -> UiText.text("Padrão do aparelho")
        else -> mode.label
    }
    private fun methodDescription(mode: FsrMode): String = when(mode) {
        FsrMode.OFF -> UiText.text("Usa a escala padrão do aparelho. A nitidez e os filtros adicionais abaixo são opcionais.")
        FsrMode.FSR1 -> UiText.text("O FSR melhora detalhes e amplia o vídeo para a tela. A qualidade automática ajusta o processamento à fluidez da partida.")
    }
    /** In-game controls share the same rows, with the session scope and live status above them. */
    fun showUpscaling(onBack: (() -> Unit)? = null): ConsoleDialog {
        if(onBack!=null) upscalingBack=onBack
        enter(SettingsPage.UPSCALING)
        val value=store.read()
        val live=liveVideoMode!=null
        val compatible=compatibility(value)
        val direct=directOutput(value)
        return settingsDialog(if(live) UiText.text("Imagem e tela") else UiText.text("Upscaling e tratamento")).apply {
            imageStatus?.let { summary ->
                val label = text(summary(), 18)
                body.addView(label)
                val refresh = object : Runnable {
                    override fun run() {
                        label.text = summary()
                        label.postDelayed(this, 1000)
                    }
                }
                label.postDelayed(refresh, 1000)
                addCleanup { label.removeCallbacks(refresh) }
            }
            if (!direct && !compatible && gameImageScope != null && switchImageScope != null) {
                val perGame = gameImageScope.invoke()
                val scope = UiText.text("Salvar ajustes em")
                val game = UiText.text("Este jogo")
                val cloud = serviceDefault(false)
                addMenuItem(ConsoleGlyph.SETTINGS, scopeLabel(if (perGame) game else cloud)) {
                    choices(scope, UiText.text("Este jogo começa com uma cópia do padrão do xCloud. Voltar ao padrão remove os ajustes exclusivos deste jogo."),
                        listOf(game to perGame, cloud to !perGame), { showUpscaling() }) { index ->
                        if ((index == 0) != gameImageScope.invoke()) switchImageScope.invoke()
                        showUpscaling()
                    }
                }
            }
            if (live && primaryStore is RemoteImageSettings) {
                body.addView(text(scopeLabel(serviceDefault(true)), 18, color = DashboardTheme.muted))
            }
            if (!direct && !compatible && toggleOriginal != null) {
                val next = value.nextComparisonPreview(comparisonPreview()) ?: value.effectiveImageComparison()
                val target = if (next == ImageComparison.PROCESSED) ImageProfiles.label(value) else next.label
                addMenuItem(ConsoleGlyph.IMAGE, "⇄ $target") { toggleOriginal.invoke(); showUpscaling() }
            }
            if(live) addMenuItem(ConsoleGlyph.DISPLAY,UiText.text("Proporção: {0}",UiText.nested(value.aspect.label))) { chooseAspect { showUpscaling() } }
            appendImage(this, value)
            addAction(UiText.text("Voltar"),upscalingBack);setOnCancelListener { upscalingBack() };show()
        }
    }
    private fun chooseImageProfile(onReturn: () -> Unit): ConsoleDialog {
        enter(imagePage)
        val value=store.read()
        val profiles=ImageProfile.entries.filter { it!=ImageProfile.CUSTOM }
        return choices(UiText.text("Perfil de imagem"), toneHelp(),
            profiles.map {it.label to (it==ImageProfiles.selected(value))},onReturn) { save(value,ImageProfiles.apply(value,profiles[it]),onReturn) }
    }
    private val imagePolicy by lazy { DevicePerformancePolicy.read(context) }
    private val television by lazy { DevicePlatform.read(context).television }
    private fun filterPlan(value: PlaybackSettings) = AutomaticImageFilters.plan(value, imagePolicy, television)

    private fun ConsoleDialog.addSimpleSharpness(value: PlaybackSettings, onReturn: () -> Unit) {
        addMenuItem(ConsoleGlyph.SLIDERS, UiText.text("Nitidez simples: {0}%", UiText.nested(ImageProfiles.manualAdjustments(value).imageTreatment.simpleSharpness))) {
            val current = store.read()
            val levels = listOf(0, 25, 50, 75, 100)
            choices(UiText.text("Nitidez simples"),
                UiText.text("A imagem original pausa os ajustes manuais. Nos outros perfis, 0% usa a nitidez do próprio perfil."),
                levels.map { "$it%" to (it == ImageProfiles.manualAdjustments(current).imageTreatment.simpleSharpness) }, onReturn) { index ->
                save(current, current.copy(neutralOriginal = false, imageTreatment = current.imageTreatment.copy(simpleSharpness = levels[index])), onReturn)
            }
        }
    }

    private fun chooseImageIntensity(onReturn: () -> Unit): ConsoleDialog {
        enter(imagePage)
        val value=store.read();val levels=listOf(0,25,50,75,100)
        val description=if (value.imageTreatment.tone != SdrTone.OFF)
            UiText.text("Ajusta luz, cor e detalhe local. Em 0%, só a simulação é desligada.")
            else if (ImageProfiles.selected(value) == ImageProfile.FSR) UiText.text("O FSR ajusta nitidez e contraste. Em 0%, usa a escala padrão.")
            else UiText.text("Nitidez")
        return choices(UiText.text("Intensidade"),description,
            levels.map {"$it%" to (it==ImageProfiles.intensity(value))},onReturn) {save(value,ImageProfiles.withIntensity(value,levels[it]),onReturn)}
    }
    private fun chooseGlobalComparison(onReturn: () -> Unit): ConsoleDialog {
        enter(imagePage)
        val value=store.read()
        return choices(UiText.text("Comparação da imagem"),UiText.text("Compara o mesmo quadro com e sem tratamento, mantendo as cores e o enquadramento. Dividida mostra o original à esquerda. A comparação suspende a geração de quadros até a próxima partida. O custo de meia tela não representa o de tela inteira."),
            ImageComparison.entries.map {it.label to (it == (comparisonPreview() ?: value.effectiveImageComparison()))},onReturn) {
            save(value, value.withImageComparison(ImageComparison.entries[it]), onReturn)
        }
    }
    private fun appendImage(dialog: ConsoleDialog, value: PlaybackSettings) = with(dialog) {
        imagePage = currentPage
        val live = liveVideoMode != null
        val direct = directOutput(value)
        if (!live && remoteImageStore != null) {
            addMenuItem(ConsoleGlyph.SETTINGS, scopeLabel(serviceDefault(editingRemote)), ::chooseImageService)
            addMenuItem(ConsoleGlyph.DISPLAY, UiText.text("Proporção: {0}", UiText.nested(value.aspect.label))) {
                chooseAspect(::returnToImage)
            }
        }
        if (direct || compatibility(value)) {
            val notice = if (direct) directNotice() else UiText.text("O modo Compatibilidade desativa o tratamento de imagem. Mude o modo em Vídeo para usar os filtros.")
            body.addView(text(notice, 18, color=DashboardTheme.muted))
            if (!live) addMenuItem(ConsoleGlyph.DISPLAY, UiText.text("Vídeo e transmissão")) { showVideo() }
            return@with
        }

        val profile = ImageProfiles.selected(value)
        addSection(UiText.text("Imagem e tela"), body, ConsoleGlyph.IMAGE)
        addMenuItem(ConsoleGlyph.IMAGE, UiText.text("Perfil de imagem: {0}", UiText.nested(ImageProfiles.label(value)))) {
            chooseImageProfile(::returnToImage)
        }
        if (profile.adjustable) addMenuItem(ConsoleGlyph.SLIDERS,
            UiText.text("Intensidade: {0}%",UiText.nested(ImageProfiles.intensity(value)))) { chooseImageIntensity(::returnToImage) }
        addSimpleSharpness(value, ::returnToImage)
        addMenuItem(ConsoleGlyph.PALETTE,UiText.text("Cores da imagem")) { showImageAdjustments() }
        addMenuItem(ConsoleGlyph.IMAGE,UiText.text("Comparação: {0}",UiText.nested((comparisonPreview() ?: value.effectiveImageComparison()).label))) {
            chooseGlobalComparison(::returnToImage)
        }

        addSection(UiText.text("Upscaling e tratamento"), body, ConsoleGlyph.SLIDERS)
        val mode = value.fsr
        addSetting(UiText.text("Método: {0}",UiText.nested(methodName(mode))), methodDescription(mode), ConsoleGlyph.SLIDERS) {
            chooseFsr()
        }
        if (mode == FsrMode.OFF) {
            if (!live) addMenuItem(ConsoleGlyph.DISPLAY,UiText.text("Upscaling nativo: {0}",
                UiText.nested(if(value.nativeUpscaling) UiText.text("Ativado") else UiText.text("Desativado")))) { chooseUpscaling() }
        } else {
            addMenuItem(ConsoleGlyph.DISPLAY,UiText.text("Saída do escalador: {0}",UiText.nested(value.fsrOutput.label))) { chooseFsrOutput() }
        }
        // Light and FSR expose this exact value as the profile intensity above.
        if (profile != ImageProfile.LIGHT && profile != ImageProfile.FSR) {
            val amount=if(mode==FsrMode.OFF) value.sharpness else value.fsrSharpness
            val sharpLabel = if (mode == FsrMode.OFF && value.autoNativeSharpness) {
                val automatic = filterPlan(value).nativeSharpness
                val status = if (automatic > 0) UiText.text("Automático • {0}", UiText.nested("$automatic%"))
                    else UiText.text("Automático")
                UiText.text("Nitidez: {0}", UiText.nested(status))
            } else UiText.text("Nitidez: {0}%",UiText.nested(amount))
            addMenuItem(ConsoleGlyph.SLIDERS, sharpLabel) { chooseSharpeningStrength() }
        }
        addMenuItem(ConsoleGlyph.SLIDERS,UiText.text("Método de nitidez: {0}",UiText.nested(sharpeningName(value)))) { chooseSharpeningMethod() }
        if (mode == FsrMode.FSR1) {
            addMenuItem(ConsoleGlyph.SPEED,UiText.text("Qualidade do processamento: {0}",UiText.nested(value.reconstruction.quality.label))) { chooseReconstructionQuality() }
            addMenuItem(ConsoleGlyph.SLIDERS,if (value.reconstruction.automaticStrength)
                UiText.join(UiText.text("Intensidade dos detalhes")," · ",UiText.text("Automático"))
                else UiText.text("Intensidade dos detalhes: {0}%",UiText.nested(value.reconstruction.strength))) { chooseReconstructionStrength() }
        }

        addSection(UiText.text("Filtros e desempenho"), body, ConsoleGlyph.FILTER)
        val lab = ImageLabPanel(this@PlaybackSettingsPanel.context, store, changed, live = live, preview = comparisonPreview, back = ::returnToImage)
        val automatic = ImageProfiles.automaticLab(value)
        val status = when {
            automatic -> UiText.text("Automático")
            value.imageLab.enabled -> UiText.text("Ativado")
            else -> UiText.text("Desativado")
        }
        val labTitle = UiText.text("Laboratório de imagem: {0}", UiText.nested(status))
        addMenuItem(ConsoleGlyph.IMAGE, labTitle) { lab.show() }
        lab.addGeneration(this, value, ::returnToImage)
        val filters = when {
            value.autoFilters -> UiText.text("Automático")
            value.imageTreatment.hasAdditionalFilters -> UiText.text("Ativados")
            else -> UiText.text("Desativados")
        }
        addMenuItem(ConsoleGlyph.FILTER,UiText.text("Filtros adicionais: {0}",UiText.nested(filters))) { showTreatment() }
        addMenuItem(ConsoleGlyph.SPEED,UiText.text("Proteção de desempenho: {0}",UiText.nested(if(value.imageTreatment.autoProtect) UiText.text("Ativada") else UiText.text("Desativada")))) { choosePerformanceProtection() }
        addMenuItem(ConsoleGlyph.REFRESH,UiText.text("Restaurar imagem original")) {
            val original = ImageProfiles.apply(value,ImageProfile.ORIGINAL)
            save(value, original.copy(neutralOriginal=false, autoFilters=true, autoNativeSharpness=true, savedFsrIntensity=50, imageTreatment=ImageTreatmentSettings(),
                nativeUpscaling=!live || value.nativeUpscaling, saturation=100, brightness=0, contrast=100,
                imageLab=resetImageLab(value)), ::returnToImage)
        }
        Unit
    }
    private fun sharpeningName(value: PlaybackSettings): String = when(value.imageTreatment.sharpening) {
        ImageSharpening.LEGACY -> if(value.fsr==FsrMode.FSR1) UiText.text("RCAS original") else UiText.text("Nitidez simples")
        else -> value.imageTreatment.sharpening.label
    }
    private fun chooseSharpeningStrength(): ConsoleDialog {
        enter(imagePage);val value=store.read();val levels=listOf(0,25,50,75,100)
        val amount=if(value.fsr==FsrMode.OFF) value.sharpness else value.fsrSharpness
        val native = value.fsr == FsrMode.OFF
        val auto = native && value.autoNativeSharpness
        val entries = levels.map { "$it%" to (!auto && it==amount) }.toMutableList()
        if (native) entries.add(0, UiText.text("Automático") to auto)
        val help = if (native) UiText.text("Automático ajusta a nitidez nativa ao aparelho. A nitidez simples do perfil tem prioridade. A imagem original fica sem filtros.")
            else UiText.text("0% desativa somente a nitidez deste método. A ampliação e os filtros adicionais continuam independentes. Comece com 25%.")
        return choices(UiText.text("{0} — Nitidez",UiText.nested(methodName(value.fsr))),help,entries) { index ->
            save(value, when {
                !native -> value.copy(fsrSharpness=levels[index])
                index == 0 -> value.copy(sharpness=0, autoNativeSharpness=true)
                else -> value.copy(sharpness=levels[index-1], autoNativeSharpness=false)
            })
        }
    }
    private fun chooseSharpeningMethod(): ConsoleDialog {
        enter(imagePage);val value=store.read()
        return choices(UiText.text("Método de nitidez"),UiText.text("Este ajuste pertence ao método selecionado. RCAS adaptativo e USM trabalham na luminância para limitar ruído e halos."),
            ImageSharpening.entries.map { sharpeningName(value.copy(imageTreatment=value.imageTreatment.copy(sharpening=it))) to (it==value.imageTreatment.sharpening) }) {
            save(value,value.copy(imageTreatment=value.imageTreatment.copy(sharpening=ImageSharpening.entries[it])))
        }
    }
    private fun choosePerformanceProtection(): ConsoleDialog {
        enter(imagePage);val value=store.read();val image=value.imageTreatment
        return choices(UiText.text("Proteção de desempenho"),UiText.text("Reduz temporal, saída, antialiasing, neural e filtros quando a cadência desenhada fica abaixo da recebida. As escolhas salvas são preservadas. Os cortes valem nesta partida e aparecem no diagnóstico."),
            listOf(UiText.text("Ativada") to image.autoProtect,UiText.text("Desativada") to !image.autoProtect)) { save(value,value.copy(imageTreatment=image.copy(autoProtect=it==0))) }
    }
    fun showDiagnostics(): ConsoleDialog {
        val value=store.read()
        return category(SettingsPage.DIAGNOSTICS,UiText.text("Ajuda e diagnóstico"),listOfNotNull(
            if (allowAccountChanges) settingAction(ConsoleGlyph.REFRESH, UiText.text("Verificar atualização")) {
                AppUpdatePanel(context).show { showDiagnostics() }
            } else null,
            cloudConnectionTest?.let { test ->
                settingAction(ConsoleGlyph.NETWORK, UiText.text("Testar conexão")) { test { showDiagnostics() } }
            },
            recovery?.let { settingAction(ConsoleGlyph.REFRESH,UiText.text("Recuperar / recarregar transmissão"),it) },
            currentDiagnostics?.let { settingAction(ConsoleGlyph.DIAGNOSTICS,UiText.text("Diagnóstico da partida"),it) },
            startupTiming?.let { settingAction(ConsoleGlyph.DIAGNOSTICS, UiText.text("Início da partida"), it) },
            settingAction(ConsoleGlyph.DIAGNOSTICS,UiText.text("Memória e última saída do app")) { showMemoryDiagnostics() },
            settingAction(ConsoleGlyph.DIAGNOSTICS,UiText.text("Estatísticas durante a partida")) {
                StatisticsSettingsPanel(context,StatisticsSettingsStore(context),statisticsChanged,back={ showDiagnostics() }).show()
            },
            if (television) settingAction(ConsoleGlyph.CONTROLLER, UiText.text("Marcador de atraso")) {
                LatencyMarkerPanel(context, StatisticsSettingsStore(context), statisticsChanged) { showDiagnostics() }.show()
            } else null,
            settingAction(ConsoleGlyph.DIAGNOSTICS,UiText.text("Diagnóstico pós-partida: {0}",UiText.nested(if(value.sessionReport) UiText.text("Ativado") else UiText.text("Desativado")))) {
                choices(UiText.text("Diagnóstico pós-partida"),UiText.text("Guarda o último resumo local. As estatísticas da partida continuam ocultas até você ativá-las."),
                    listOf(UiText.text("Ativado — abrir ao sair do jogo") to value.sessionReport,UiText.text("Desativado — consultar nas configurações") to !value.sessionReport)) {
                    save(value,value.copy(sessionReport=it==0))
                }
            },
            sessionHistory?.let { settingAction(ConsoleGlyph.RECENT, UiText.text("Histórico de diagnósticos"), it) },
            settingAction(ConsoleGlyph.RECENT,UiText.text("Último diagnóstico"),lastReport)
        ))
    }
    private fun showMemoryDiagnostics() {
        val title = UiText.text("Memória e última saída do app")
        val technical = videoMemoryInformation()
        val dialog = settingsDialog(title)
        val report = dialog.text(UiText.text("Consultando memória…"), 19)
        dialog.body.addView(report)
        val copy = dialog.addPersistentAction(UiText.text("Copiar detalhes")) {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(title, report.text))
        }.apply { isEnabled = false }
        dialog.addAction(UiText.text("Voltar")) { showDiagnostics() }
        dialog.setOnCancelListener { showDiagnostics() }
        dialog.show()
        val job = CoroutineScope(Dispatchers.Main.immediate).launch {
            val data = withContext(Dispatchers.IO) {
                runCatching { AppMemoryDiagnostics.collect(context) }.getOrDefault("MEMORY/UNAVAILABLE")
            }
            report.text = listOfNotNull(data, technical).joinToString("\n")
            copy.isEnabled = true
        }
        dialog.addCleanup { job.cancel() }
    }
    fun showAccount(): ConsoleDialog = category(SettingsPage.ACCOUNT,UiText.text("Conta e amigos"),listOfNotNull(
        if(allowAccountChanges) settingAction(ConsoleGlyph.ACCOUNT,UiText.text("Trocar conta"),switchAccount) else null,
        friends?.let { settingAction(ConsoleGlyph.ACCOUNT,UiText.text("Amigos"),it) },
        gameShortcut?.let { settingAction(ConsoleGlyph.SHORTCUT,UiText.text("Atalho do jogo selecionado"),it) },
        settingAction(ConsoleGlyph.FAVORITE,UiText.text("Atalhos dos favoritos"),homeShortcuts),settingAction(ConsoleGlyph.ACCOUNT,UiText.text("Gerenciar assinatura Microsoft"),subscription),
        buyHours?.let { settingAction(ConsoleGlyph.PURCHASED,UiText.text("Comprar horas de jogo"), it) },
        settingAction(ConsoleGlyph.REFRESH,UiText.text("Atualizar tempo restante")) { refreshPlaytime();showAccount() },
        settingAction(ConsoleGlyph.RECENT,UiText.text("Detalhes do tempo restante")) {
            ConsoleDialogs.message(context,UiText.text("Detalhes do tempo restante"),playtimeInformation(),
                listOf(settingAction(ConsoleGlyph.REFRESH,UiText.text("Atualizar tempo restante")) { refreshPlaytime();showAccount() },
                    ConsoleAction(UiText.text("Voltar")) { showAccount() }),onCancel={ showAccount() })
        },
        settingAction(ConsoleGlyph.LIBRARY,UiText.text("Informações do catálogo")) {
            ConsoleDialogs.message(context,UiText.text("Informações do catálogo"),catalogInformation()?.takeIf { it.isNotBlank() }
                ?: UiText.text("Catálogos oficiais com disponibilidade sujeita à conta, à região e às condições do serviço."),
                listOf(ConsoleAction(UiText.text("Voltar")) { showAccount() }),onCancel={ showAccount() })
        },
        if(allowAccountChanges) settingAction(ConsoleGlyph.REFRESH,UiText.text("Atualizar catálogo"),refresh) else null
    ))
    private fun save(base: PlaybackSettings, settings: PlaybackSettings, after: () -> Unit = { open(currentPage) }) {
        changed(store.update(base,settings))
        after()
    }
    private fun choices(title: String, description: String, entries: List<Pair<String,Boolean>>,
                        onBack: () -> Unit = { open(currentPage) }, select: (Int) -> Unit): ConsoleDialog {
        val dialog=settingsDialog(title)
        dialog.body.addView(dialog.text(description,20,color=DashboardTheme.muted),LinearLayout.LayoutParams(-1,-2)
            .apply { bottomMargin=dialog.px(16) })
        entries.forEachIndexed { i,(label,selected) ->
            val row=dialog.addMenuItem(UiText.text("{0}  {1}",UiText.nested(if(selected) "✓" else "○"),UiText.nested(label))) { select(i) }
            row.isSelected=selected
            row.contentDescription=UiText.text("{0}{1}",UiText.nested(label),UiText.nested(if(selected) UiText.text(", selecionado") else ""))
            if (selected) dialog.focusFirst(row)
        }
        dialog.addAction(UiText.text("Voltar"),onBack)
        dialog.setOnCancelListener { onBack() }
        dialog.show()
        return dialog
    }
    fun chooseVideo(): ConsoleDialog {
        enter(SettingsPage.VIDEO)
        val current=store.read()
        return choices(UiText.text("Modo de vídeo"),UiText.text("Menor atraso reduz buffers. Adaptativo permite mais margem para a rede. Compatibilidade seleciona 720p, pede até 6 Mbps no Automático, prioriza H.264 Baseline e apresenta até 30 quadros/s. A decodificação ainda depende do fluxo recebido. Aplica-se à próxima partida."),
            VideoMode.entries.map { it.label to (it==current.videoMode) }) {
            val mode=VideoMode.entries[it]
            save(current,if(mode==VideoMode.COMPATIBILITY) current.copy(videoMode=mode,resolution=StreamResolution.HD_720,
                nativeUpscaling=true,sharpness=0,saturation=100,videoCodec=VideoCodecMode.H264,fsr=FsrMode.OFF,brightness=0,contrast=100) else current.copy(videoMode=mode))
        }
    }
    private fun rendererLabel(direct: Boolean) = if (direct) UiText.text("Saída direta — experimental") else UiText.text("Renderizador Nativo")

    private fun chooseRenderer(): ConsoleDialog {
        enter(SettingsPage.VIDEO)
        val current = store.read()
        val entries = listOf(rendererLabel(false) to !current.tryDirectOutput,
            rendererLabel(true) to current.tryDirectOutput)
        val dialog = choices(UiText.text("Renderizadores"), UiText.join(
            directNotice(),
            "\n\n", UiText.text("Vale na próxima partida.")), entries) { index ->
            save(current, current.copy(tryDirectOutput = index == 1))
        }
        val activity = context as? android.app.Activity
        val report = dialog.text("H.264…", 18, color = DashboardTheme.muted)
        dialog.body.addView(report)
        val job = CoroutineScope(Dispatchers.Main.immediate).launch {
            val result = when {
                activity?.isInMultiWindowMode == true || activity?.isInPictureInPictureMode == true ->
                    UiText.text("Para usar a Saída direta, volte à tela cheia.")
                else -> withContext(Dispatchers.IO) { directVideoSupport() }
            }
            report.text = result
        }
        dialog.addCleanup { job.cancel() }
        return dialog
    }

    private fun directVideoSupport(): String = runCatching {
        val type = android.media.MediaFormat.MIMETYPE_VIDEO_AVC
        val hardware = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { runCatching { org.webrtc.HardwareCodecSupport.directAvcCandidate(it) }.getOrDefault(false) }
        if (hardware.isEmpty()) return@runCatching UiText.text("Nenhum decoder H.264 de hardware identificado.")
        val modes = listOf(StreamResolution.HD_720, StreamResolution.HD_1080, StreamResolution.QHD_1440)
            .filter { mode -> hardware.any { codec ->
                runCatching { codec.getCapabilitiesForType(type).videoCapabilities
                    ?.areSizeAndRateSupported(mode.width,mode.height,60.0) == true }.getOrDefault(false)
            } }
        val sizes = modes.joinToString(" · ") { "${it.height}p" }.ifBlank { "—" }
        UiText.text("H.264 a 60 FPS segundo o Android · {0}\nA partida confirma a compatibilidade no xCloud e no Remote Play.",
            UiText.nested(sizes))
    }.getOrElse { UiText.text("Nenhum decoder H.264 de hardware identificado.") }

    private fun sessionCodec(value: PlaybackSettings): VideoCodecMode = when {
        directOutput(value) -> value.forSession().videoCodec
        compatibility(value) -> VideoCodecMode.H264_BASELINE
        else -> value.videoCodec
    }

    fun chooseCodec(): ConsoleDialog {
        enter(SettingsPage.VIDEO)
        val current=store.read()
        val description = UiText.join(
            UiText.text("Atualmente, o xCloud só negocia H.264 padrão e H.264 Main."), "\n",
            UiText.text("H.264 High, H.265 (HEVC), VP9 e AV1 são preferências para possível suporte futuro da Microsoft."), "\n\n",
            UiText.text("H.264 leve e Compatibilidade solicitam o perfil Baseline em 720p, com até 6 Mbps no Automático. Confira o codec recebido no diagnóstico."), " ", UiText.text("Vale na próxima partida.")
        )
        return choices(UiText.text("Codec de vídeo"), description,
            VideoCodecMode.entries.map { it.label to (it==sessionCodec(current)) }) {
            val selected=current.copy(videoCodec=VideoCodecMode.entries[it])
            if (selected.videoCodec == VideoCodecMode.H265 && (directOutput(current) || compatibility(current))) {
                choices(selected.videoCodec.label, UiText.text("O xCloud ainda não oferece H.265. Salvar essa preferência e mudar para o Renderizador Nativo no modo Adaptativo?"),
                    listOf(UiText.text("Cancelar") to true, UiText.text("Confirmar") to false), { chooseCodec() }) { choice ->
                    if (choice == 0) chooseCodec()
                    else save(current, selected.copy(tryDirectOutput = false, videoMode = VideoMode.ADAPTIVE))
                }
            } else save(current,if(selected.videoCodec==VideoCodecMode.H264_BASELINE) selected.copy(resolution=StreamResolution.HD_720) else selected)
        }
    }
    fun choosePacing(): ConsoleDialog {
        enter(SettingsPage.VIDEO);val value=store.read()
        return choices(UiText.text("Fluidez da apresentação"),UiText.text("Suave agenda os quadros com uma pequena espera e pode aumentar o atraso do controle. Mantém apenas o quadro pendente mais recente; não gera novos quadros. Só atua em Adaptativo. Menor atraso e Compatibilidade mantêm a apresentação imediata. Vale na próxima partida."),
            PresentationPacing.entries.map { it.label to (it==value.presentationPacing) }) { save(value,value.copy(presentationPacing=PresentationPacing.entries[it])) }
    }
    fun chooseResolution(): ConsoleDialog {
        enter(SettingsPage.VIDEO)
        val current=store.read()
        return choices(UiText.text("Resolução da transmissão"),UiText.join(
            UiText.text("H.264 leve e Compatibilidade usam 720p mesmo com outra escolha salva. 720p solicita menos banda e trabalho de decodificação. A resolução recebida depende do Xbox, do jogo e da conexão. Aplica-se à próxima partida."),"\n\n",
            UiText.text("1440p solicita vídeo em até 2560×1440 pelo perfil de qualidade máxima do Xbox. A disponibilidade depende da assinatura, do jogo e do serviço. Exige mais rede e decodificação; confira a resolução realmente recebida no diagnóstico.")),
            StreamResolution.entries.map { it.label to (it==current.resolution) }) { save(current,current.copy(resolution=StreamResolution.entries[it])) }
    }
    private fun autoOutputHint() = UiText.text("Em TVs 4K a 60 Hz com memória livre e proteção de desempenho ativa, o modo Automático tenta 4K e reduz para 1440p ou 1080p se a imagem atrasar. A resolução recebida do Xbox é mantida.")
    fun chooseUpscaling(): ConsoleDialog {
        enter(imagePage)
        val current=store.read()
        return choices(UiText.text("Upscaling nativo"),UiText.join(UiText.text("A imagem se ajusta à janela nos dois modos, respeitando a proporção escolhida. Ativado solicita a escala da Surface Android; desativado usa a escala do renderer. Quando o FSR está ativo, ele usa o renderer na resolução de saída. O processamento da TV é ajustado na própria TV. Aplica-se à próxima partida."), "\n\n", autoOutputHint()),
            listOf(UiText.text("Ativado — escala da Surface") to current.nativeUpscaling,UiText.text("Desativado — escala do renderer") to !current.nativeUpscaling)) {
            save(current,current.copy(nativeUpscaling=it==0))
        }
    }
    fun chooseFsr(): ConsoleDialog {
        enter(imagePage)
        val current=store.read()
        return choices(UiText.text("Escolher método de imagem"),UiText.text("Padrão usa a escala do aparelho. O FSR amplia o vídeo e melhora os detalhes na tela."),
            FsrMode.entries.map { methodName(it) to (it==current.fsr) }) {
            val mode=FsrMode.entries[it]
            val treatment=if(mode==FsrMode.FSR1 && current.fsr==FsrMode.OFF && current.imageTreatment.sharpening==ImageSharpening.LEGACY)
                current.imageTreatment.copy(sharpening=ImageSharpening.RCAS_LUMA) else current.imageTreatment
            save(current,current.copy(fsr=mode,imageTreatment=treatment))
        }
    }
    fun chooseFsrOutput(): ConsoleDialog {
        enter(imagePage)
        val current=store.read()
        return choices(UiText.text("Saída do escalador"),autoOutputHint(),
            FsrOutput.entries.map { it.label to (it==current.fsrOutput) }) { save(current,current.copy(fsrOutput=FsrOutput.entries[it])) }
    }
    fun chooseAspect(onBack: () -> Unit = { showVideo() }): ConsoleDialog {
        if (currentPage != SettingsPage.UPSCALING && currentPage != SettingsPage.IMAGE) enter(SettingsPage.VIDEO)
        val current=store.read()
        return choices(UiText.text("Proporção da imagem"),UiText.text("Original preserva o formato recebido e usa o maior tamanho que cabe na janela. Um vídeo 16:9 pode deixar barras laterais no celular; alguns jogos com toque nativo oferecem vídeo mais largo. Esticar preenche sem cortar, mas deforma a imagem. Zoom preenche sem deformar, cortando as bordas. Proporções fixas também podem deformar. Use ↑/↓ ou deslize para ver todas as opções. A mudança é imediata durante a partida e fica salva para os próximos jogos."),
            VideoAspect.entries.map { it.label to (it==current.aspect) },onBack=onBack) {
            save(current,current.copy(aspect=VideoAspect.entries[it]),onBack)
        }
    }
    fun showImageAdjustments(onBack: () -> Unit = ::returnToImage): ConsoleDialog {
        enter(imagePage)
        val settings=store.read()
        val shown = ImageProfiles.manualAdjustments(settings)
        fun backToImage() { showImageAdjustments(onBack) }
        return settingsDialog(UiText.text("Cores da imagem")).apply {
            body.addView(text(UiText.text("Brilho, contraste e saturação são ajustes de cor compartilhados. A nitidez fica em Upscaling e tratamento, junto ao método escolhido."),20,color=DashboardTheme.muted))
            if (!directOutput(settings) && !compatibility(settings)) {
                val filter = settings.imageTreatment
                fun label(tone: SdrTone) = if (tone == SdrTone.OFF) UiText.text("Desativado") else ImageProfiles.toneProfile(tone).label
                addMenuItem(ConsoleGlyph.PALETTE, UiText.text("Simulação em SDR: {0}", UiText.nested(label(filter.tone)))) {
                    choices(UiText.text("Simulação em SDR"), toneHelp(),
                        SdrTone.entries.map { label(it) to (it == filter.tone) }, ::backToImage) { index ->
                        save(settings, settings.copy(neutralOriginal=false, imageTreatment=filter.copy(tone=SdrTone.entries[index])), ::backToImage)
                    }
                }
                if (filter.tone != SdrTone.OFF) {
                    addMenuItem(ConsoleGlyph.SLIDERS, UiText.text("Intensidade: {0}%", UiText.nested(filter.toneIntensity))) {
                        chooseImageIntensity(::backToImage)
                    }
                }
            }
            addMenuItem(ConsoleGlyph.IMAGE,UiText.text("Brilho: {0}%",UiText.nested(shown.brightness))) {
                val levels=listOf(-50,-25,-10,0,10,25,50)
                choices(UiText.text("Brilho"),UiText.text("0% preserva a imagem original. Aplicado junto aos filtros existentes, inclusive no FSR."),
                    levels.map { "$it%" to (it==shown.brightness) },::backToImage) { save(settings,settings.copy(neutralOriginal=false, brightness=levels[it]),::backToImage) }
            }
            addMenuItem(ConsoleGlyph.SLIDERS,UiText.text("Contraste: {0}%",UiText.nested(shown.contrast))) {
                val levels=listOf(50,75,90,100,110,125,150)
                choices(UiText.text("Contraste"),UiText.text("100% preserva o contraste original. Valores extremos podem esconder detalhes claros ou escuros."),
                    levels.map { "$it%" to (it==shown.contrast) },::backToImage) { save(settings,settings.copy(neutralOriginal=false, contrast=levels[it]),::backToImage) }
            }
            addMenuItem(ConsoleGlyph.PALETTE,UiText.text("Saturação: {0}%",UiText.nested(shown.saturation))) {
                val levels=listOf(0,75,100,110,125,150,200)
                choices(UiText.text("Saturação"),UiText.text("100% mantém as cores originais. Valores maiores intensificam as cores; 0% deixa a imagem em cinza."),
                    levels.map { UiText.text("{0}%{1}",UiText.nested(it),UiText.nested(if(it==100) UiText.text(" — original") else "")) to (it==shown.saturation) },::backToImage) {
                    save(settings,settings.copy(neutralOriginal=false, saturation=levels[it]),::backToImage)
                }
            }
            addAction(UiText.text("Voltar"),onBack); setOnCancelListener { onBack() }; show()
        }
    }
    private fun chooseReconstructionQuality(): ConsoleDialog {
        enter(imagePage);val value=store.read();val options=value.reconstruction
        return choices(UiText.text("Qualidade do processamento"),UiText.text("Automático começa leve e aumenta a qualidade enquanto a partida estiver fluida. Em aparelhos com pouca memória, o FSR prioriza a ampliação."),
            ReconstructionQuality.entries.map { it.label to (it==options.quality) }) { save(value,value.copy(reconstruction=options.copy(quality=ReconstructionQuality.entries[it]))) }
    }
    private fun chooseReconstructionStrength(): ConsoleDialog {
        enter(imagePage);val value=store.read();val options=value.reconstruction;val levels=listOf(0,25,50,75,100)
        return choices(UiText.text("Intensidade dos detalhes"),UiText.text("Controla o realce antes da ampliação. Em 0%, o FSR aplica apenas a ampliação e a nitidez escolhida."),
            listOf(UiText.text("Automático") to options.automaticStrength) +
                levels.map { "$it%" to (!options.automaticStrength && it==options.strength) }) {
            val next=if (it==0) options.copy(automaticStrength=true) else options.copy(strength=levels[it-1],automaticStrength=false)
            save(value,value.copy(reconstruction=next))
        }
    }
    fun showTreatment(): ConsoleDialog {
        if (store.read().let { compatibility(it) || directOutput(it) }) return open(imagePage)
        enter(SettingsPage.TREATMENT)
        val value=store.read()
        val plan=filterPlan(value)
        val image=if (value.autoFilters) value.imageTreatment.copy(deband=plan.deband, cleanup=plan.cleanup,
            chroma=plan.chroma, antialias=plan.antialias, temporal=0, neural=0) else value.imageTreatment
        val help=UiText.text("Protege textos e ajusta os detalhes conforme a fluidez, a memória e o aquecimento. Desative o automático para usar seus ajustes salvos.")
        fun level(title: String,current: Int,max: Int=100,change: (ImageTreatmentSettings,Int)->ImageTreatmentSettings) {
            val levels=listOf(0,25,50,75,100).filter { it<=max }
            choices(title,UiText.text("Filtros opcionais. Use intensidades baixas e compare com a imagem original. Temporal pode deixar rastros. A rede neural exige renderização half-float e fonte de até 1080p; o diagnóstico informa quando não há suporte. Compatibilidade desativa o tratamento."),
                levels.map { "$it%" to (!value.autoFilters && it==current) },{ showTreatment() }) { index ->
                val now=store.read()
                save(now,now.copy(autoFilters=false,imageTreatment=change(now.imageTreatment,levels[index])))
            }
        }
        return settingsDialog(UiText.text("Filtros adicionais")).apply {
            body.addView(text(UiText.text("Método: {0}",UiText.nested(methodName(value.fsr))),20,color=DashboardTheme.muted))
            val modes = listOf(UiText.text("Automático"), UiText.text("Personalizado"), UiText.text("Desativados"))
            val selected = if (value.autoFilters) 0 else if (image.hasAdditionalFilters) 1 else 2
            addSetting(UiText.text("Modo: {0}", UiText.nested(modes[selected])), help, ConsoleGlyph.FILTER) {
                choices(UiText.text("Filtros adicionais"), help,
                    modes.mapIndexed { index,label -> label to (index == selected) }, { showTreatment() }) { index ->
                    save(value,value.copy(autoFilters=index==0, imageTreatment=if (index==2)
                        value.imageTreatment.withoutAdditionalFilters() else value.imageTreatment))
                }
            }
            addMenuItem(ConsoleGlyph.IMAGE,UiText.text("Degradês: {0}%",UiText.nested(image.deband))) { level(UiText.text("Degradês"),image.deband) { s,n -> s.copy(deband=n) } }
            addMenuItem(ConsoleGlyph.VIDEO,UiText.text("Limpeza de compressão: {0}%",UiText.nested(image.cleanup))) { level(UiText.text("Limpeza de compressão"),image.cleanup) { s,n -> s.copy(cleanup=n) } }
            addMenuItem(ConsoleGlyph.PALETTE,UiText.text("Cor nas bordas: {0}%",UiText.nested(image.chroma))) { level(UiText.text("Cor nas bordas"),image.chroma) { s,n -> s.copy(chroma=n) } }
            addMenuItem(ConsoleGlyph.FILTER,UiText.text("Antialiasing: {0}%",UiText.nested(image.antialias))) { level("Antialiasing",image.antialias) { s,n -> s.copy(antialias=n) } }
            val temporal = if (value.autoFilters) UiText.join(UiText.text("Estabilidade temporal"), " · ", UiText.text("Automático"))
                else UiText.text("Estabilidade temporal: {0}%", UiText.nested(image.temporal))
            addMenuItem(ConsoleGlyph.SPEED, FeatureStatus.REVIEW.label(temporal)) {
                level(UiText.text("Estabilidade temporal"), image.temporal, 50) { s, n -> s.copy(temporal = n) }
            }
            val neural = if (value.autoFilters) UiText.join(UiText.text("Reconstrução neural"), " · ", UiText.text("Automático"))
                else UiText.text("Reconstrução neural: {0}%", UiText.nested(image.neural))
            addMenuItem(ConsoleGlyph.IMAGE, FeatureStatus.EXPERIMENTAL.label(neural)) {
                level(UiText.text("Reconstrução neural"), image.neural) { s, n -> s.copy(neural = n) }
            }
            addAction(UiText.text("Voltar"), ::returnToImage);setOnCancelListener { returnToImage() };show()
        }
    }
    private fun appendControls(dialog: ConsoleDialog) = with(dialog) {
        val value=store.read()
        addSection(UiText.text("Controles e toque"), body, ConsoleGlyph.TOUCH)
        addSetting(UiText.text("Jogar com toque: {0}",UiText.nested(value.touchMode.label)),
            UiText.text("Escolhe como os jogos respondem ao toque no celular."),ConsoleGlyph.TOUCH) { chooseTouch() }
        gameControls?.let { addMenuItem(ConsoleGlyph.TOUCH,UiText.text("HUD e controles deste jogo"),it) }
        addSection(UiText.text("Controle físico"), body, ConsoleGlyph.CONTROLLER)
        addMenuItem(ConsoleGlyph.CONTROLLER,UiText.text("Controle físico e coop local")) { showPhysical() }
        addIdleGamepadCadence(value) { showControls() }
        nanoCloudConnect?.let { test ->
            addMenuItem(ConsoleGlyph.NETWORK,FeatureStatus.EXPERIMENTAL.label(UiText.text("Teste do Xbox Nano"))) { test { showControls() } }
        }
        addMenuItem(ConsoleGlyph.GYROSCOPE,UiText.text("Giroscópio: {0}",UiText.nested(value.gyroMode.label))) { showGyro() }
        addMenuItem(ConsoleGlyph.CONTROLLER,UiText.text("Vibração do controle e celular")) { showRumble() }
        addSection(UiText.text("Outras formas de jogar"), body, ConsoleGlyph.KEYBOARD)
        phonePad?.let { addMenuItem(ConsoleGlyph.CONTROLLER, UiText.text("Celular como controle"), it) }
        addMenuItem(ConsoleGlyph.KEYBOARD,UiText.text("Mouse e teclado")) { showMouse() }
        Unit
    }
    private fun ConsoleDialog.addIdleGamepadCadence(value: PlaybackSettings, onReturn: () -> Unit) {
        val state = if (value.tryIdleGamepadCadence) UiText.text("Ativado") else UiText.text("Desativado")
        addMenuItem(ConsoleGlyph.SPEED, FeatureStatus.EXPERIMENTAL.label(UiText.text("{0}: {1}",
            UiText.nested(UiText.text("Cadência reduzida no controle neutro")), UiText.nested(state)))) {
            save(value, value.copy(tryIdleGamepadCadence = !value.tryIdleGamepadCadence), onReturn)
        }
    }

    fun showPhysical(): ConsoleDialog {
        val value=store.read()
        return category(SettingsPage.PHYSICAL,UiText.text("Controles › Controle físico"),listOf(
            settingAction(ConsoleGlyph.SLIDERS,UiText.text("Calibração e remapeamento por controle"),controllerProfiles),
            ConsoleAction(UiText.text("Coop local: {0}",UiText.nested(if(value.localCoOp) UiText.text("Ativado — até 4 jogadores") else UiText.text("Desativado")))) {
                choices(UiText.text("Coop local"),UiText.text("Cada controle ocupa um jogador. Toque/teclado reservam o jogador 1. O jogo e a sessão precisam aceitar multiplayer local. Vale na próxima partida."),
                    listOf(UiText.text("Desativado") to !value.localCoOp,UiText.text("Ativado — até 4 jogadores") to value.localCoOp)) { save(value,value.copy(localCoOp=it==1)) }
            }
        ),SettingsPage.CONTROLS)
    }
    fun chooseTouch(onBack: (() -> Unit)?=null): ConsoleDialog {
        enter(SettingsPage.CONTROLS);val value=store.read()
        return choices(UiText.text("Jogar com toque"),UiText.text("Na TV, o jogo usa controle físico. No celular, Automático prioriza toque nativo em jogos compatíveis e HUD nos demais. Exclusivo — controle virtual força o HUD. Vale na próxima partida."),
            TouchMode.entries.map { it.label to (it==value.touchMode) },onBack={ if(onBack!=null) onBack() else showControls() }) {
                save(value,value.copy(touchMode=TouchMode.entries[it])) { if(onBack!=null) onBack() else showControls() }
            }
    }
    fun showMouse(): ConsoleDialog {
        val value=store.read()
        return category(SettingsPage.MOUSE,UiText.text("Controles › Mouse e teclado"),listOf(
            ConsoleAction(UiText.text("Modo: {0}",UiText.nested(value.desktopInput.label))) { chooseDesktopInput() },
            ConsoleAction(UiText.text("Sensibilidade do mouse emulado: {0}%",UiText.nested(value.mouseSensitivity))) {
                val levels=listOf(25,50,75,100,125,150,200,250,300)
                choices(UiText.text("Sensibilidade do mouse emulado"),UiText.text("Ajusta o analógico direito emulado. No modo nativo, use a sensibilidade do próprio jogo. Vale na próxima partida."),
                    levels.map { "$it%" to (it==value.mouseSensitivity) }) { save(value,value.copy(mouseSensitivity=levels[it])) }
            }
        ),SettingsPage.CONTROLS)
    }
    fun showGyro(onBack: () -> Unit = gyroBack): ConsoleDialog {
        gyroBack=onBack
        enter(SettingsPage.GYRO)
        val value=store.read()
        return settingsMenu(context,UiText.text("Configurações › {0}",UiText.nested(UiText.text("Controles › Giroscópio"))),ConsoleGlyph.GYROSCOPE,listOfNotNull(
            ConsoleAction(UiText.text("Modo: {0}",UiText.nested(value.gyroMode.label))) { chooseGyro() },
            settingAction(ConsoleGlyph.GYROSCOPE, UiText.text("Método: {0}",UiText.nested(value.gyroMethod.label))) {
                choices(UiText.text("Mira por movimento"),
                    UiText.text("O virtual usa a orientação ou o acelerômetro com bússola. Com apenas acelerômetro, incline para mirar e volte ao centro para parar. Na TV, o automático usa o analógico direito se o controle não enviar movimento."),
                    GyroMethod.entries.map { it.label to (it == value.gyroMethod) },{ showGyro() }) {
                    save(value,value.copy(gyroMethod=GyroMethod.entries[it])) { showGyro() }
                }
            },
            if (value.gyroMethod == GyroMethod.STICK) null else settingAction(ConsoleGlyph.CONTROLLER,UiText.text("Fonte do giroscópio: {0}", UiText.nested(value.gyroSource.label))) {
                choices(UiText.text("Fonte do giroscópio"),
                    UiText.text("O automático prioriza o controle. Sensores USB e Bluetooth dependem do Android 12 ou superior e do driver. A precisão do analógico funciona sem sensor ou celular."),
                    GyroSource.entries.map { it.label to (it==value.gyroSource) },{ showGyro() }) {
                    save(value,value.copy(gyroSource=GyroSource.entries[it])) { showGyro() }
                }
            },
            settingAction(ConsoleGlyph.DIAGNOSTICS,UiText.text("Testar giroscópio")) { showGyroTest(value) },
            gyroSensitivityAction(value, vertical = false),
            gyroSensitivityAction(value, vertical = true),
            settingAction(ConsoleGlyph.GYROSCOPE,UiText.text("Inverter eixo horizontal: {0}",
                UiText.nested(if(value.gyroInvertX) UiText.text("Ativado") else UiText.text("Desativado")))) {
                save(value,value.copy(gyroInvertX=!value.gyroInvertX)) { showGyro() }
            },
            settingAction(ConsoleGlyph.GYROSCOPE,UiText.text("Inverter eixo vertical: {0}",
                UiText.nested(if(value.gyroInvertY) UiText.text("Ativado") else UiText.text("Desativado")))) {
                save(value,value.copy(gyroInvertY=!value.gyroInvertY)) { showGyro() }
            },
            settingAction(ConsoleGlyph.TOUCH, FeatureStatus.REVIEW.label(UiText.text("Toque nativo Xbox: {0}",
                UiText.nested(if (value.gyroNativeTouch) UiText.text("Ativado") else UiText.text("Desativado"))))) { chooseNativeGyro() }
        ),back=onBack)
    }

    private fun gyroSensitivityAction(value: PlaybackSettings, vertical: Boolean): ConsoleAction {
        val current = if (vertical) value.gyroSensitivityY else value.gyroSensitivity
        val label = if (vertical) UiText.text("Sensibilidade vertical") else UiText.text("Sensibilidade horizontal")
        return settingAction(ConsoleGlyph.SLIDERS, UiText.text("{0}: {1}%", UiText.nested(label), UiText.nested(current))) {
            val levels = listOf(25,50,75,100,125,150,200,250,300)
            choices(label, gyroApplyLabel(), levels.map { "$it%" to (it == current) }, { showGyro() }) { selected ->
                val next = if (vertical) value.copy(gyroSensitivityY = levels[selected]) else value.copy(gyroSensitivity = levels[selected])
                save(value, next) { showGyro() }
            }
        }
    }

    private fun gyroApplyLabel() = if (liveGyro) UiText.text("Aplica ao retomar a partida.") else UiText.text("Vale na próxima partida.")

    private fun showGyroTest(settings: PlaybackSettings) {
        val dialog = settingsDialog(UiText.text("Testar giroscópio"))
        dialog.body.addView(dialog.text(UiText.text("Mova o aparelho ou controle selecionado para testar o sensor e o analógico direito."),20))
        val source = dialog.text("", 22, true)
        dialog.body.addView(source)
        val sample = dialog.text("",20,color=DashboardTheme.muted)
        dialog.body.addView(sample)
        val calibration = dialog.text("",19,color=DashboardTheme.muted)
        dialog.body.addView(calibration)
        val preview = GyroController(context,{ dialog.window?.decorView?.display?.rotation ?: Surface.ROTATION_0 }) {}
        val detected = dialog.text("",18,color=DashboardTheme.muted)
        dialog.body.addView(detected)
        val activity = context as? android.app.Activity
        var axes = GamepadState()
        var layout: JoystickLayout? = null
        var testId: Int? = null
        dialog.observeGamepad = { event ->
            if (preview.precision && (testId == null || testId == event.deviceId)) {
                val device = event.device
                val current = layout?.takeIf { it.matches(device,event.source) }
                    ?: JoystickLayout(device,event.source).also { layout = it }
                axes = current.read(event)
                if (testId == null) testId = event.deviceId
            }
        }
        val calibrate = dialog.addPersistentAction(UiText.text("Calibrar em repouso")) { preview.calibrate() }
        calibrate.isEnabled = false
        dialog.addAction(UiText.text("Voltar")) { showGyro() }
        dialog.setOnCancelListener { showGyro() }

        lateinit var poll: Runnable
        poll = Runnable {
            if (sample.hasWindowFocus()) {
                val direct = AppControllerWindows.directPad(activity)
                val stick = if (preview.precision) preview.applyStick(direct?.currentInput() ?: axes)
                    else preview.apply(GamepadState())
                val active = if (preview.precision && (direct != null || layout != null)) GyroSource.CONTROLLER
                    else preview.effectiveSource?.takeIf { preview.receivingSamples }
                source.text = UiText.text("Fonte ativa: {0}", UiText.nested(active?.label ?: UiText.text("Indisponível")))
                val status = if (preview.listening && !preview.receivingSamples) UiText.text("Aguardando amostras do sensor…") else preview.status
                val x = UiText.nested(String.format(Locale.US,"%.2f",stick.rightX))
                val y = UiText.nested(String.format(Locale.US,"%.2f",stick.rightY))
                sample.text = status + "\n" + if (preview.precision) UiText.text("Analógico direito X: {0} / Y: {1}", x, y)
                    else UiText.text("Amostras: {0} • Analógico direito X: {1} / Y: {2}",UiText.nested(preview.samplesReceived),x,y)
                calibrate.isEnabled = preview.receivingSamples
                calibration.text = preview.calibrationStatus.orEmpty()
                calibration.visibility = if (preview.calibrationStatus == null) View.GONE else View.VISIBLE
                sample.postDelayed(poll,100)
            }
        }
        fun refreshSensor() {
            if (!sample.hasWindowFocus()) return
            sample.removeCallbacks(poll)
            preview.stop()
            preview.resetDiagnostics()
            layout = null
            axes = GamepadState()
            val direct = AppControllerWindows.directPad(activity)
            testId = gyroControllerId() ?: direct?.let { it.androidAliases().singleOrNull() ?: -1 }
            detected.text = if (settings.gyroSource != GyroSource.DEVICE || settings.gyroMethod == GyroMethod.STICK)
                GyroInputProbe.describe(context,testId,direct != null) else ""
            detected.visibility = if (detected.text.isEmpty()) View.GONE else View.VISIBLE
            preview.start(GyroMode.ALWAYS,settings.gyroSensitivity,nativeTouch=false,source=settings.gyroSource,
                controllerId=testId,invertY=settings.gyroInvertY,sensitivityY=settings.gyroSensitivityY,
                invertX=settings.gyroInvertX,method=settings.gyroMethod)
            sample.post(poll)
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) refreshSensor() else { sample.removeCallbacks(poll); preview.stop() }
        }
        val inputs = if(settings.gyroSource!=GyroSource.DEVICE || settings.gyroMethod==GyroMethod.STICK) context.getSystemService(InputManager::class.java) else null
        val devices = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refreshSensor()
            override fun onInputDeviceRemoved(deviceId: Int) = refreshSensor()
            override fun onInputDeviceChanged(deviceId: Int) = refreshSensor()
        }
        dialog.show()
        val tree = sample.viewTreeObserver
        tree.addOnWindowFocusChangeListener(focus)
        inputs?.registerInputDeviceListener(devices, android.os.Handler(android.os.Looper.getMainLooper()))
        refreshSensor()
        dialog.addCleanup {
            dialog.observeGamepad = null
            inputs?.unregisterInputDeviceListener(devices)
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
            sample.removeCallbacks(poll)
            preview.stop()
        }
    }

    fun chooseNativeGyro(): ConsoleDialog {
        enter(SettingsPage.GYRO);val value=store.read()
        return choices(UiText.text("Giroscópio com toque nativo Xbox"),UiText.text("Teste opcional: mantém os dedos no toque nativo e envia a mira pelo analógico direito. Alguns jogos podem alternar a interface de entrada. Se o modo estiver Desativado, ativar este teste escolhe Sempre. LT/LB exigem controle físico no toque nativo. {0}", UiText.nested(gyroApplyLabel())),
            listOf(UiText.text("Desativado") to !value.gyroNativeTouch,FeatureStatus.REVIEW.label(UiText.text("Ativado")) to value.gyroNativeTouch)) {
            save(value,value.copy(gyroNativeTouch=it==1,gyroMode=if(it==1 && value.gyroMode==GyroMode.OFF) GyroMode.ALWAYS else value.gyroMode))
        }
    }
    fun showRumble(): ConsoleDialog {
        val value=store.read()
        return category(SettingsPage.RUMBLE,UiText.text("Controles › Vibração"),listOfNotNull(
            settingAction(ConsoleGlyph.CONTROLLER,UiText.text("Vibração: {0}",UiText.nested(if(value.rumble) UiText.text("Ativada") else UiText.text("Desativada")))) {
                choices(UiText.text("Vibração"),UiText.text("Aciona o controle correspondente quando Android ou o teste USB oferecem suporte. Vale na próxima partida."),
                    listOf(UiText.text("Ativada") to value.rumble,UiText.text("Desativada") to !value.rumble)) { save(value,value.copy(rumble=it==0)) }
            },
            settingAction(ConsoleGlyph.CONTROLLER, UiText.text("Intensidade da vibração") + " · " + value.rumbleStrength + "%") {
                val levels = listOf(25,50,75,100)
                choices(UiText.text("Intensidade da vibração"), UiText.text("Vale na próxima partida."),
                    levels.map { "$it%" to (it == value.rumbleStrength) }) {
                    save(value,value.copy(rumbleStrength=levels[it]))
                }
            },
            if (television) null else settingAction(ConsoleGlyph.CONTROLLER,
                UiText.text("Vibração do jogador 1") + " · " + value.rumbleOutput.label) {
                choices(UiText.text("Vibração do jogador 1"),
                    UiText.text("No automático, controles integrados podem usar o motor do aparelho. Vale na próxima partida."),
                    RumbleOutput.entries.map { it.label to (it == value.rumbleOutput) }) {
                    save(value,value.copy(rumbleOutput=RumbleOutput.entries[it]))
                }
            },
            settingAction(ConsoleGlyph.TOUCH,UiText.text("Vibração do celular no toque: {0}",UiText.nested(if(value.touchRumble) UiText.text("Ativada") else UiText.text("Desativada")))) {
                choices(UiText.text("Vibração do celular"),UiText.text("Usa rumble do jogador de toque quando não há controle físico associado. Requer Vibração ativada e vibrador no celular. Vale na próxima partida."),
                    listOf(UiText.text("Desativada") to !value.touchRumble,UiText.text("Ativada") to value.touchRumble)) { save(value,value.copy(touchRumble=it==1)) }
            },
            ConsoleAction(UiText.text("Testar vibração / verificar suporte"),testRumble)
        ),SettingsPage.CONTROLS)
    }
    fun chooseNetwork(): ConsoleDialog {
        enter(SettingsPage.NETWORK)
        val current=store.read()
        return choices(UiText.text("Preferência de rede"),UiText.text("Automático mantém IPv4/IPv6 disponíveis e verifica as rotas durante a partida. O WebRTC considera conectividade, recebimento e RTT, mantendo alternativas de reserva. As preferências IPv4/IPv6 dão até 750 ms iniciais à família escolhida e preservam a outra. A rota depende também do servidor; não há garantia do menor ping. Vale na próxima partida."),
            IpPreference.entries.map { it.label to (it==current.ipPreference) }) { save(current,current.copy(ipPreference=IpPreference.entries[it])) }
    }
    fun chooseDesktopInput(): ConsoleDialog {
        enter(SettingsPage.MOUSE)
        val current=store.read()
        return choices(UiText.text("Mouse e teclado"),UiText.text("Emulação: WASD move, mouse mira, clique esquerdo RT, direito LT; Espaço A, Ctrl B, R/E X, Q Y, Shift L3, Tab View e Esc Menu. Nativo envia teclas e mouse apenas em jogos que anunciam suporte. F7 abre o menu do app; F8 captura/solta entradas. Captura relativa requer Android 8+. Vale na próxima partida."),
            DesktopInputMode.entries.map { it.label to (it==current.desktopInput) },{ showMouse() }) { save(current,current.copy(desktopInput=DesktopInputMode.entries[it])) { showMouse() } }
    }
    fun chooseGyro(): ConsoleDialog {
        enter(SettingsPage.GYRO)
        val current=store.read()
        return choices(UiText.text("Mira por movimento"),UiText.text("Emula o analógico direito em controle/HUD. Para combinar com toque nativo Xbox, ative também o teste na categoria Giroscópio. LT/LB no toque nativo dependem de controle físico. {0}", UiText.nested(gyroApplyLabel())),
            GyroMode.entries.map { it.label to (it==current.gyroMode) },{ showGyro() }) { save(current,current.copy(gyroMode=GyroMode.entries[it])) { showGyro() } }
    }
    fun showAudio(onBack: (() -> Unit)?=null): ConsoleDialog {
        if(onBack==null && liveVideoMode==null) return showSettings(SettingsPage.AUDIO)
        enter(SettingsPage.AUDIO)
        val back: () -> Unit=onBack ?: { show() }
        return settingsDialog(UiText.text("Áudio e microfone")).apply {
            appendAudio(this) { showAudio(onBack) }
            addAction(UiText.text("Voltar"),back)
            setOnCancelListener { back() }
            show()
        }
    }

    private fun appendAudio(dialog: ConsoleDialog, onReturn: () -> Unit) = with(dialog) {
        if (liveVideoMode == null) addSection(UiText.text("Áudio e microfone"), body, ConsoleGlyph.AUDIO)
        audioRows(onReturn).forEach { addSettingsAction(it) }
        if (liveVideoMode == null) {
            val value = store.read()
            addSection(UiText.text("Testes de desempenho"), body, ConsoleGlyph.SPEED)
            addTrial(UiText.text("Pular análise de áudio com ganho até 100%"), value.trySkipAudioSamples,
                UiText.text("Sem análise, aumentar o ganho acima de 100% exige reiniciar a partida.")) {
                save(value, value.copy(trySkipAudioSamples = !value.trySkipAudioSamples), onReturn)
            }
        }
    }

    private fun audioRows(onReturn: () -> Unit): List<ConsoleAction> {
        val current=store.read()
        val audio=context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        return listOfNotNull(
            if(audio.isVolumeFixed) null else ConsoleAction(UiText.text("Volume de mídia: {0}/{1}",UiText.nested(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)),UiText.nested(audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)))) {
                val values=(0..audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)).toList()
                choices(UiText.text("Volume de mídia"),UiText.text("Áudio e microfone"),values.map { it.toString() to (it==audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)) },{ onReturn() }) {
                    audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC,values[it],0);onReturn()
                }
            },
            soundOptions?.let { open -> settingAction(ConsoleGlyph.AUDIO, UiText.text("Dispositivos, voz e equalizador")) { open(onReturn) } },
            microphone?.let { settingAction(ConsoleGlyph.MICROPHONE,microphoneLabel(),it) },
            if(liveVideoMode!=null) null else ConsoleAction(UiText.text("Perfil de áudio: {0}", UiText.nested(current.audioMode.label))) {
                choices(UiText.text("Perfil de áudio"), UiText.text("Solicita saída de áudio de baixa latência no Android 8 ou superior. O sistema pode ignorar o pedido. Padrão mantém o comportamento atual. Vale na próxima partida; volte ao padrão se houver estalos ou cortes."),
                    AudioPlaybackMode.entries.map { it.label to (it==current.audioMode) }, { onReturn() }) {
                    save(current,current.copy(audioMode=AudioPlaybackMode.entries[it])) { onReturn() }
                }
            },
            settingAction(ConsoleGlyph.SLIDERS,UiText.text("Ganho de áudio: {0}%",UiText.nested(current.audioGain))) {
                val values=listOf(0,50,75,100,125,150,175,200,250,300)
                choices(UiText.text("Ganho de áudio"),UiText.text("100% preserva o volume. Acima disso, o app aumenta gradualmente e reduz o ganho ao detectar picos no áudio. Transientes ainda podem distorcer. Comece em 125%. O foco e o volume do Android continuam ativos."),
                    values.map { "$it%" to (it==current.audioGain) },{ onReturn() }) { save(current,current.copy(audioGain=values[it])) { onReturn() } }
            },
            if (liveVideoMode != null) null else settingAction(ConsoleGlyph.MICROPHONE,
                FeatureStatus.REVIEW.label(UiText.text("Microfone nas próximas partidas: {0}",
                    UiText.nested(if (current.microphone) UiText.text("Disponível — inicia mudo") else UiText.text("Desativado"))))) {
                choices(UiText.text("Microfone opcional"),UiText.text("A sessão sempre inicia muda. Com esta opção, o app consulta suporte a chat; ative a captura no menu da partida, após conceder a permissão do Android. Ir para segundo plano silencia. Alguns servidores podem não oferecer chat."),
                    listOf(UiText.text("Desativado") to !current.microphone,UiText.text("Disponível — iniciar mudo") to current.microphone),{ onReturn() }) { save(current,current.copy(microphone=it==1)) { onReturn() } }
            }
        )
    }

}
