package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.touch.GameHudStore
import com.xcloud.tclnative.touch.HudCopy
import com.xcloud.tclnative.touch.HudPlacement
import com.xcloud.tclnative.touch.HudPreset
import com.xcloud.tclnative.touch.HudSettings
import com.xcloud.tclnative.ui.HudSkin
import com.xcloud.tclnative.webrtc.GamepadState
import com.xcloud.tclnative.webrtc.TouchKind
import com.xcloud.tclnative.webrtc.VirtualGamepad
import kotlin.math.roundToInt

internal class GameHudLibraryPanel(
    private val context: Context,
    private val game: GameTitle,
    private val store: GameHudStore,
    private val aspect: Float,
    private val write: (() -> Unit, (Boolean) -> Unit) -> Unit,
    private val applied: (HudSettings) -> Unit,
    private val importFile: ((String) -> Unit) -> Unit,
    private val exportFile: (String) -> Unit,
    private val back: () -> Unit
) {
    private var dialog: ConsoleDialog? = null
    private var closed = false

    fun show(): ConsoleDialog = replace(UiText.text("Biblioteca de HUDs")) {
        addSetting(UiText.text("Duplicar HUD atual"), UiText.text("Guarda uma cópia do layout deste jogo.")) {
            preview(store.currentCopy(game.titleId, game.name), current = true)
        }
        addMenuItem(UiText.text("Galeria do xCLOUD"), ::gallery)
        val copies = store.copies()
        if (copies.isNotEmpty()) {
            addSection(UiText.text("Meus HUDs"))
            copies.forEach { copy -> addMenuItem(copy.name) { preview(copy) } }
        }
        if (store.hasPrevious(game.titleId)) {
            addMenuItem(UiText.text("Restaurar layout anterior")) {
                write({ store.restorePrevious(game.titleId) }) { success ->
                    if (success && !closed) applied(store.read(game.titleId))
                    if (!closed) show()
                }
            }
        }
        addPersistentAction(UiText.text("Importar HUD")) { importFile(::imported) }
        addPersistentAction(UiText.text("Exportar HUD")) {
            exportFile(store.export(store.currentCopy(game.titleId, game.name)))
        }
        addAction(UiText.text("Voltar"), back)
        setOnCancelListener { back() }
    }

    private fun gallery() = replace(UiText.text("Galeria do xCLOUD")) {
        val layouts = listOf(
            HudCopy(UiText.text("Call of Duty · Controles compactos"), HudSettings(
                preset = HudPreset.CALL_OF_DUTY, scale = 90,
                placements = mapOf("fire" to HudPlacement(.90f, .54f), "fire-left" to HudPlacement(.10f, .39f))
            )),
            HudCopy(UiText.text("Forza · Pedais grandes"), HudSettings(
                preset = HudPreset.FORZA, placements = mapOf("accelerate" to HudPlacement(.91f, .72f, 1.20f),
                    "brake" to HudPlacement(.78f, .76f, 1.20f))
            )),
            HudCopy(UiText.text("Hades · Ajuste para ação"), HudSettings(preset = HudPreset.HADES, scale = 115))
        )
        layouts.forEach { copy -> addMenuItem(copy.name) { preview(copy, fromGallery = true) } }
        returnTo { show() }
    }

    private fun imported(raw: String) {
        if (closed) return
        val copy = store.import(raw)
        if (copy != null) preview(copy)
        else replace(UiText.text("Importar HUD")) {
            body.addView(text(UiText.text("O arquivo não contém um HUD xCLOUD compatível."), 20))
            returnTo { show() }
        }
    }

    private fun preview(copy: HudCopy, current: Boolean = false, fromGallery: Boolean = false) {
        val goBack: () -> Unit = { if (fromGallery) gallery() else show(); Unit }
        replace(UiText.text("Prévia do HUD")) {
            body.addView(text(copy.name, 23, true))
            val preset = checkNotNull(copy.settings.preset).family
            body.addView(text(preset.label, 18, color = DashboardTheme.muted))
            body.addView(HudPreviewView(context, preset, copy.settings, aspect).apply {
                background = DashboardTheme.panel(px(12).toFloat())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = px(12)
                bottomMargin = px(12)
            })
            if (!current) addMenuItem(UiText.text("Aplicar neste jogo")) {
                write({ store.applyCopy(game.titleId, copy) }) { success ->
                    if (success && !closed) {
                        applied(copy.settings)
                        back()
                    } else if (!closed) preview(copy, fromGallery = fromGallery)
                }
            }
            addMenuItem(if (current) UiText.text("Duplicar HUD") else UiText.text("Salvar uma cópia")) {
                write({ store.duplicate(copy) }) { success ->
                    if (!closed) {
                        if (success) show() else preview(copy, current, fromGallery)
                    }
                }
            }
            copy.id?.let { id ->
                addMenuItem(UiText.text("Remover da biblioteca")) {
                    replace(UiText.text("Remover da biblioteca")) {
                        body.addView(text(copy.name, 20))
                        addAction(UiText.text("Remover")) {
                            write({ store.deleteCopy(id) }) { if (!closed) show() }
                        }
                        returnTo { preview(copy) }
                    }
                }
            }
            addPersistentAction(UiText.text("Exportar HUD")) { exportFile(store.export(copy)) }
            returnTo(goBack)
        }
    }

    private fun ConsoleDialog.returnTo(action: () -> Unit) {
        addAction(UiText.text("Voltar"), action)
        setOnCancelListener { action() }
    }

    private fun replace(title: String, content: ConsoleDialog.() -> Unit): ConsoleDialog {
        dialog?.dismiss()
        return settingsPanel(context, title, ConsoleGlyph.TOUCH, ConsolePanelPurpose.SETTINGS_LIST).apply {
            dialog = this
            content()
            show()
        }
    }

    fun close() {
        closed = true
        dialog?.dismiss()
        dialog = null
    }
}

// The HUD preview is constructed with the selected preset by the library panel.
@android.annotation.SuppressLint("ViewConstructor")
private class HudPreviewView(context: Context, private val preset: HudPreset, private val settings: HudSettings,
                             private val aspect: Float) : View(context) {
    private val skin = HudSkin()
    private val neutralState = GamepadState()
    private var model: VirtualGamepad? = null
    private var modelWidth = 0
    private val previewAspect = aspect.takeIf { it.isFinite() && it > 0f }?.coerceIn(.5f, 2.8f) ?: (16f / 9f)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val maxHeight = (resources.displayMetrics.heightPixels * .34f).roundToInt()
        val height = (width / previewAspect).roundToInt().coerceAtMost(maxHeight)
        setMeasuredDimension(resolveSize((height * previewAspect).roundToInt(), widthMeasureSpec),
            resolveSize(height, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        modelWidth = minOf(w, (h * previewAspect).roundToInt())
        model = if (modelWidth > 0 && h > 0) VirtualGamepad(modelWidth, h, preset, settings) else null
    }

    override fun onDraw(canvas: Canvas) {
        val pad = model ?: return
        val save = canvas.save()
        canvas.translate((width - modelWidth) / 2f, 0f)
        pad.controls.forEach { control ->
            if (control.kind != TouchKind.CAMERA) {
                skin.draw(canvas, control, preset, neutralState, false, false, settings.opacity, false, null)
            }
        }
        canvas.restoreToCount(save)
    }
}
