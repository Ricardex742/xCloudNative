package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.GameShortcutId
import com.xcloud.tclnative.settings.GameShortcutSettings

internal class GameShortcutEditor(
    private val context: Context,
    private val settings: GameShortcutSettings,
    private val back: () -> Unit,
    private val menuItems: List<GameShortcutId> = emptyList()
) {
    private var dialog: ConsoleDialog? = null
    val isShowing get() = dialog?.isShowing == true

    fun show(focusSlot: Int? = null) {
        val panel = ConsoleDialog(context, UiText.text("Editar atalhos"), ConsolePanelPurpose.GAME_SESSION)
        panel.body.addView(panel.text(UiText.text("Atalhos indisponíveis nesta partida ficam ocultos."), 18, color = DashboardTheme.muted))
        settings.slots().forEachIndexed { index, id ->
            val slot = panel.addMenuItem(UiText.text("Atalho {0}: {1}", index + 1, UiText.nested(label(id)))) { choose(index) }
            if (index == focusSlot) panel.focusFirst(slot)
        }
        if (menuItems.size > 1) panel.addMenuItem(UiText.text("Ordenar menu")) { showMenuOrder(backToSlots = true) }
        panel.addMenuItem(UiText.text("Restaurar padrão")) { settings.restoreSlots(); show() }
        panel.addAction(UiText.text("Voltar"), back)
        panel.setOnCancelListener { back() }
        open(panel)
    }

    fun showMenuOrder(focus: GameShortcutId? = null, backToSlots: Boolean = false) {
        val panel = ConsoleDialog(context, UiText.text("Ordenar menu"), ConsolePanelPurpose.GAME_SESSION)
        val goBack: () -> Unit = if (backToSlots) ({ show() }) else back
        val order = settings.menuOrder(menuItems)
        order.forEachIndexed { index, id ->
            val row = panel.addMenuItem(id.label) { choosePosition(id, index, order.lastIndex, backToSlots) }
            if (id == focus) panel.focusFirst(row)
        }
        panel.addMenuItem(UiText.text("Restaurar padrão")) {
            settings.restoreMenuOrder()
            showMenuOrder(backToSlots = backToSlots)
        }
        panel.addAction(UiText.text("Voltar"), goBack)
        panel.setOnCancelListener { goBack() }
        open(panel)
    }

    private fun choosePosition(id: GameShortcutId, position: Int, lastPosition: Int, backToSlots: Boolean) {
        val panel = ConsoleDialog(context, id.label, ConsolePanelPurpose.GAME_SESSION)
        val goBack = { showMenuOrder(id, backToSlots) }
        if (position > 0) panel.addMenuItem(UiText.text("Mover para cima")) {
            settings.moveMenuItem(menuItems, id, -1)
            goBack()
        }
        if (position < lastPosition) panel.addMenuItem(UiText.text("Mover para baixo")) {
            settings.moveMenuItem(menuItems, id, 1)
            goBack()
        }
        panel.addAction(UiText.text("Voltar"), goBack)
        panel.setOnCancelListener { goBack() }
        open(panel)
    }

    fun close() { dialog?.dismiss() }

    private fun choose(index: Int) {
        val panel = ConsoleDialog(context, UiText.text("Atalho {0}", index + 1), ConsolePanelPurpose.GAME_SESSION)
        val current = settings.slots()[index]
        (listOf<GameShortcutId?>(null) + GameShortcutId.entries.filter { it != GameShortcutId.NANO_TEST }).forEach { id ->
            val checked = if (id == current) "✓" else "○"
            val row = panel.addMenuItem(UiText.text("{0}  {1}", UiText.nested(checked), UiText.nested(label(id)))) {
                settings.assign(index, id)
                show(index)
            }
            if (id == current) panel.focusFirst(row)
        }
        panel.addAction(UiText.text("Voltar")) { show(index) }
        panel.setOnCancelListener { show(index) }
        open(panel)
    }

    private fun label(id: GameShortcutId?) = id?.label ?: UiText.text("Sem atalho")

    private fun open(panel: ConsoleDialog) {
        dialog = panel
        panel.addCleanup { if (dialog === panel) dialog = null }
        panel.show()
    }
}
