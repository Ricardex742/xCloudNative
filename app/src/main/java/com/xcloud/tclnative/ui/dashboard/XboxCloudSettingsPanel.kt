package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.xcloud.tclnative.R
import com.xcloud.tclnative.i18n.AppLanguage
import com.xcloud.tclnative.i18n.AppLanguageStore
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.DesktopInputMode
import com.xcloud.tclnative.settings.PlaybackSettings
import com.xcloud.tclnative.settings.PlaybackSettingsEditor
import com.xcloud.tclnative.settings.TouchMode
import com.xcloud.tclnative.settings.XboxCloudPreferences
import com.xcloud.tclnative.ui.ImmersiveWindow
import kotlin.math.roundToInt

internal enum class XboxCloudSection(private val source: String) {
    ACCOUNT("Conta"), PRIVACY("Segurança e privacidade"), LANGUAGE("Idioma e região"),
    MEDIA("Áudio e Vídeo"), ACCESSIBILITY("Acessibilidade"), APPEARANCE("Aparência"),
    STREAMING("Streaming"), INPUT("Entrada");

    val label get() = UiText.text(source)
}

internal class XboxCloudSettingsPanel(
    private val activity: Activity,
    private val store: PlaybackSettingsEditor,
    private val changed: (PlaybackSettings) -> Unit,
    private val profile: String?,
    private val subscription: String?,
    private val networkIndicator: () -> Boolean,
    private val setNetworkIndicator: (Boolean) -> Unit,
    private val presentationChanged: () -> Unit,
    private val openLink: (String) -> Unit,
    private val openNative: (SettingsPage, XboxCloudSection) -> Unit,
    private val selectTheme: () -> Unit,
    private val switchAccount: (() -> Unit)?,
    private val pairController: () -> Unit,
    private val openAccessibility: () -> Unit,
    private val back: () -> Unit
) {
    private val prefs = XboxCloudPreferences(activity)
    private val language = AppLanguageStore(activity)
    private var section: XboxCloudSection? = null

    @SuppressLint("ViewConstructor")
    private inner class SettingsWindow : Dialog(activity, R.style.ConsoleDialog) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            com.xcloud.tclnative.webrtc.AndroidControllerMonitor.key(event)
            if (AppControllerWindows.suppressed(activity, event.deviceId)) return true
            when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) backOneLevel()
                    return true
                }
                KeyEvent.KEYCODE_BUTTON_A -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) currentFocus?.performClick()
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            super.onWindowFocusChanged(hasFocus)
            if (hasFocus) window?.let { ImmersiveWindow.apply(it) }
        }
    }

    private val dialog = SettingsWindow()
    private val root = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val sidebar = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val menu = ScrollView(activity).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(sidebar)
    }
    private val body = ScrollView(activity).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(rows)
    }
    private val close = xboxCloudButton(activity, "×", prominent = false, action = ::backOneLevel).apply {
        textSize = 25f
        contentDescription = UiText.text("Fechar")
    }
    private val title = xboxCloudLabel(activity, "", 24f, true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(24), 0, dp(12), 0)
    }
    private val categoryButtons = linkedMapOf<XboxCloudSection, TextView>()
    private val wide get() = activity.resources.configuration.screenWidthDp >= 680

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()

    fun show(initial: XboxCloudSection? = null): Dialog {
        section = initial ?: XboxCloudSection.ACCOUNT.takeIf { wide }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, dp(56), 1f))
            addView(close, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        }
        content.addView(header)
        content.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(menu, LinearLayout.LayoutParams(dp(264), -1))
        root.addView(content, LinearLayout.LayoutParams(0, -1, 1f))
        val backdrop = FrameLayout(activity).apply {
            setOnClickListener { dialog.dismiss() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(root, FrameLayout.LayoutParams(-1, -1).apply {
                val horizontal = if (wide) dp(24) else dp(10)
                val vertical = if (wide) dp(28) else dp(12)
                setMargins(horizontal, vertical, horizontal, vertical)
            })
        }
        ImmersiveWindow.protectContent(backdrop)
        dialog.setContentView(backdrop)
        dialog.setOnDismissListener {
            dialog.window?.let(AppControllerWindows::detach)
            back()
        }
        renderMenu()
        renderSection()
        dialog.show()
        dialog.window?.let {
            it.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            it.decorView.setPadding(0, 0, 0, 0)
            it.setLayout(-1, -1)
            it.setDimAmount(.74f)
            it.setWindowAnimations(0)
            ImmersiveWindow.apply(it)
            AppControllerWindows.attach(activity, it, followsPlaybackDisplay = true)
        }
        (categoryButtons[section]?.takeIf { it.isShown } ?: body.takeIf { section != null } ?: close).requestFocus()
        return dialog
    }

    private fun backOneLevel() {
        if (!wide && section != null) {
            val previous = section
            section = null
            renderSection()
            categoryButtons[previous]?.requestFocus()
        } else dialog.dismiss()
    }

    private fun renderMenu() {
        categoryButtons.clear()
        sidebar.removeAllViews()
        sidebar.setPadding(dp(12), 0, dp(12), dp(14))
        if (wide) sidebar.addView(xboxCloudLabel(activity, UiText.text("Configurações"), 24f, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(-1, dp(66)))
        for (category in XboxCloudSection.entries) {
            val action = xboxCloudButton(activity, category.label, prominent = false) {
                section = category
                renderSection()
            }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(12), 0, dp(8), 0)
                textSize = 15f
                maxLines = 2
            }
            sidebar.addView(action, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(3) })
            categoryButtons[category] = action
        }
    }

    private fun renderSection() {
        val active = section
        val high = prefs.highContrast
        menu.visibility = if (wide) View.VISIBLE else View.GONE
        sidebar.setBackgroundColor(if (high) Color.BLACK else 0xff191a1c.toInt())
        root.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            if (high) intArrayOf(Color.BLACK, Color.BLACK) else intArrayOf(0xff1a1c20.toInt(), 0xff090a0b.toInt())).apply {
            cornerRadius = dp(14).toFloat()
            if (high) setStroke(dp(1), Color.WHITE)
        }
        root.clipToOutline = true
        categoryButtons.forEach { (category, button) ->
            button.isSelected = category == active
            button.isSoundEffectsEnabled = prefs.navigationSounds
            button.background = xboxCloudFocus(activity, Color.TRANSPARENT, 7, selected = 0xff303235.toInt())
        }
        close.isSoundEffectsEnabled = prefs.navigationSounds
        close.contentDescription = if (wide || active == null) UiText.text("Fechar") else UiText.text("Voltar")
        close.text = if (wide || active == null) "×" else "‹"
        title.text = if (wide) "" else active?.label ?: UiText.text("Configurações")
        rows.removeAllViews()
        rows.setPadding(dp(if (wide) 26 else 12), 0, dp(if (wide) 34 else 12), dp(18))
        body.scrollTo(0, 0)
        if (active == null) {
            // In compact windows the section list takes the place of the detail view.
            for (category in XboxCloudSection.entries) addRow(category.label) {
                section = category
                renderSection()
                (0 until rows.childCount).map(rows::getChildAt).firstOrNull(View::isFocusable)?.requestFocus()
            }
            return
        }
        if (wide) rows.addView(xboxCloudLabel(activity, active.label, 24f, true), LinearLayout.LayoutParams(-1, dp(52)))
        when (active) {
            XboxCloudSection.ACCOUNT -> {
                profile?.takeIf(String::isNotBlank)?.let { text(it, 18f, true) }
                subscription?.takeIf(String::isNotBlank)?.let { text(it, 14f) }
                addLink(UiText.text("Gerenciar assinatura")) { openLink("https://account.microsoft.com/services") }
                switchAccount?.let { addLink(UiText.text("Trocar conta"), it) }
                addLink(UiText.text("Obter ajuda")) { openLink("https://support.xbox.com/pt-BR/help/games-apps/cloud-gaming/about-cloud-gaming") }
            }
            XboxCloudSection.PRIVACY -> addLink(UiText.text("Obter ajuda com segurança e privacidade")) {
                openLink("https://support.xbox.com/pt-BR/help/family-online-safety/online-safety")
            }
            XboxCloudSection.LANGUAGE -> {
                text(UiText.text("Seu idioma"), 14f, true)
                val current = language.read()
                addChoice(current.nativeName, true) {}
                text(UiText.text("Todos os idiomas"), 14f, true)
                AppLanguage.entries.filter { it != current }.forEach { item ->
                    addChoice(item.nativeName, false) {
                        language.save(item)
                        UiText.apply(activity, item)
                        activity.findViewById<View>(android.R.id.content)?.let(UiText::refresh)
                        renderMenu()
                    }
                }
            }
            XboxCloudSection.MEDIA -> {
                addSwitch(UiText.text("Habilitar os sons da navegação"), prefs.navigationSounds) {
                    prefs.navigationSounds = it
                    refreshPresentation()
                }
                volume()
                addLink(UiText.text("Áudio e microfone")) { openNative(SettingsPage.AUDIO, active) }
            }
            XboxCloudSection.ACCESSIBILITY -> {
                contrastSwitch()
                addLink(UiText.text("Acessibilidade no Android"), openAccessibility)
            }
            XboxCloudSection.APPEARANCE -> {
                text(UiText.text("Tema"), 14f, true)
                addLink(UiText.text("Tema do aplicativo"), selectTheme)
                contrastSwitch()
            }
            XboxCloudSection.STREAMING -> {
                addSwitch(UiText.text("Indicador de qualidade de rede"), networkIndicator(), setNetworkIndicator)
                addSwitch(UiText.text("Sobreposição de estatísticas de streaming"), prefs.streamingStatistics) {
                    prefs.streamingStatistics = it
                }
                addLink(UiText.text("Ajustes avançados")) { openNative(SettingsPage.VIDEO, active) }
            }
            XboxCloudSection.INPUT -> {
                addLink(UiText.text("Conectar meu controle"), pairController)
                text(UiText.text("Controle virtual"), 14f, true)
                val touch = store.read().touchMode
                TouchMode.entries.forEach { mode ->
                    addChoice(mode.label, touch == mode) { saveChoice { it.copy(touchMode = mode) } }
                }
                text(UiText.text("Mouse e teclado"), 14f, true)
                val input = store.read().desktopInput
                DesktopInputMode.entries.forEach { mode ->
                    addChoice(mode.label, input == mode) { saveChoice { it.copy(desktopInput = mode) } }
                }
            }
        }
        val firstAction = (0 until rows.childCount).map(rows::getChildAt).firstOrNull(View::isFocusable)
        if (firstAction != null) categoryButtons[active]?.nextFocusRightId = firstAction.id
        if (wide) (0 until rows.childCount).map(rows::getChildAt).forEach { view ->
            view.nextFocusLeftId = categoryButtons[active]?.id ?: View.NO_ID
        }
    }

    private fun contrastSwitch() = addSwitch(UiText.text("Habilitar alto contraste"), prefs.highContrast) {
        prefs.highContrast = it
        refreshPresentation()
    }

    private fun refreshPresentation() {
        presentationChanged()
        renderSection()
        (0 until rows.childCount).map(rows::getChildAt).firstOrNull { it is Switch }?.requestFocus()
    }

    private fun saveChoice(edit: (PlaybackSettings) -> PlaybackSettings) {
        val current = store.read()
        changed(store.update(current, edit(current)))
    }

    private fun volume() {
        val value = store.read().audioGain
        val line = text(UiText.text("Ganho de áudio: {0}%", value))
        val slider = SeekBar(activity).apply {
            id = View.generateViewId()
            max = 300
            progress = value
            contentDescription = UiText.text("Ganho de áudio")
            keyProgressIncrement = 5
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    saveChoice { it.copy(audioGain = progress) }
                    line.text = UiText.text("Ganho de áudio: {0}%", progress)
                }
            })
        }
        rows.addView(slider, LinearLayout.LayoutParams(-1, dp(48)))
    }

    private fun text(label: String, size: Float = 15f, bold: Boolean = false) =
        xboxCloudLabel(activity, label, size, bold).apply {
            setPaddingRelative(dp(10), dp(12), dp(10), dp(8))
            rows.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

    private fun addLink(label: String, action: () -> Unit) {
        addRow(label) { dialog.dismiss(); action() }.apply {
            val chevron = ConsoleIconDrawable(ConsoleGlyph.CHEVRON_RIGHT, dp(16), ColorStateList.valueOf(Color.WHITE))
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chevron, null)
            compoundDrawablePadding = dp(8)
        }
    }

    private fun addRow(label: String, action: () -> Unit): TextView =
        xboxCloudButton(activity, label, prominent = false, action = action).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(10), dp(4), dp(10), dp(4))
            textSize = 15f
            maxLines = 2
            isSoundEffectsEnabled = prefs.navigationSounds
            minHeight = dp(48)
            rows.addView(this, LinearLayout.LayoutParams(-1, -2))
        }

    private fun addChoice(label: String, selected: Boolean, action: () -> Unit) {
        addRow(UiText.join(if (selected) "●  " else "○  ", label)) {
            val focused = rows.indexOfChild(dialog.currentFocus)
            val scroll = body.scrollY
            action()
            renderSection()
            rows.getChildAt(focused)?.requestFocus()
            body.scrollTo(0, scroll)
        }.isSelected = selected
    }

    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun addSwitch(label: String, checked: Boolean, action: (Boolean) -> Unit) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        rows.addView(Switch(activity).apply {
            id = View.generateViewId()
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = checked
            minHeight = dp(52)
            setPaddingRelative(dp(10), dp(5), dp(10), dp(5))
            thumbTintList = ColorStateList(states, intArrayOf(0xff111213.toInt(), Color.WHITE))
            trackTintList = ColorStateList(states, intArrayOf(Color.WHITE, 0xff535457.toInt()))
            background = xboxCloudFocus(activity, Color.TRANSPARENT, 8)
            isSoundEffectsEnabled = prefs.navigationSounds
            setOnCheckedChangeListener { _, enabled -> action(enabled) }
        }, LinearLayout.LayoutParams(-1, -2))
    }
}
