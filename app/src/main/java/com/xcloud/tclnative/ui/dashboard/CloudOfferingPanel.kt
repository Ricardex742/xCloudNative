package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.CloudOffering
import com.xcloud.tclnative.settings.CloudOfferingStore

internal object CloudOfferingPanel {
    fun label(context: Context): String =
        UiText.text("Oferta de nuvem: {0}", UiText.nested(CloudOfferingStore(context).read().label))

    fun show(context: Context, done: (Boolean) -> Unit): ConsoleDialog {
        val store = CloudOfferingStore(context)
        val selected = store.read()
        return settingsPanel(context, UiText.text("Oferta de nuvem"), ConsoleGlyph.NETWORK).apply {
            body.addView(text(UiText.text("CLOUDGAMING usa outra oferta do Xbox. A disponibilidade dos jogos depende da sua conta e do serviço."), 20))
            CloudOffering.entries.forEach { offering ->
                val row = addMenuItem(UiText.text("{0}  {1}", UiText.nested(if (offering == selected) "✓" else "○"),
                    UiText.nested(offering.label))) {
                    if (offering != selected) store.save(offering)
                    done(offering != selected)
                }
                if (offering == selected) focusFirst(row)
            }
            addAction(UiText.text("Voltar")) { done(false) }
            setOnCancelListener { done(false) }
            show()
        }
    }
}
