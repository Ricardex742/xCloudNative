package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import com.xcloud.tclnative.i18n.UiText
import android.os.VibrationEffect
import android.view.InputDevice
import androidx.annotation.RequiresApi

/** Android does not label trigger actuators. Ask the player to identify all four before splitting. */
internal class TriggerMotors(context: Context) {
    private val prefs = context.getSharedPreferences("controller_motors", Context.MODE_PRIVATE)
    fun read(pad: InputDevice) = prefs.getString(pad.descriptor, null)?.split(',')?.mapNotNull(String::toIntOrNull)

    @RequiresApi(31)
    fun setup(context: Context, pad: InputDevice, back: () -> Unit) {
        val manager = pad.vibratorManager
        val roles = listOf("Motor forte", "Motor fraco", "Gatilho esquerdo", "Gatilho direito")
        val order = mutableListOf<Int>()
        fun step() {
            val page = ConsoleDialog(context, UiText.text(roles[order.size]))
            page.body.addView(page.text(UiText.text("Teste cada motor e escolha o que corresponde à posição indicada."),19))
            for (id in manager.vibratorIds.filterNot(order::contains)) {
                page.addMenuItem(UiText.text("Testar motor") + " " + id) {
                    runCatching { manager.getVibrator(id).vibrate(VibrationEffect.createOneShot(250,160)) }
                    step()
                }
                page.addMenuItem(UiText.text("Usar motor") + " " + id) {
                    order.add(id)
                    if (order.size == roles.size) {
                        prefs.edit().putString(pad.descriptor,order.joinToString(",")).apply()
                        back()
                    } else step()
                }
            }
            page.addMenuItem(UiText.text("Usar vibração padrão")) {
                prefs.edit().remove(pad.descriptor).apply()
                back()
            }
            page.addAction(UiText.text("Voltar"),back)
            page.setOnCancelListener { back() }
            page.show()
        }
        step()
    }
}
