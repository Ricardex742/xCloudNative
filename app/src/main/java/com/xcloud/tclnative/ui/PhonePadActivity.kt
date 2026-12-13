package com.xcloud.tclnative.ui

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import com.xcloud.tclnative.net.LocalPad
import com.xcloud.tclnative.net.activeRemotePrefixes
import com.xcloud.tclnative.net.sameSubnet
import com.xcloud.tclnative.settings.TouchMode
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import java.net.Inet4Address
import java.net.InetAddress

class PhonePadActivity : Activity() {
    private var link: LocalPad? = null
    private lateinit var pad: GameTouchView
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ImmersiveWindow.apply(window, true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        pad = GameTouchView(this, { link?.send(it) }, {}, { _, _ -> null }, ::finish)
        status = TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 18f
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(0xff0b151b.toInt())
            addView(pad, FrameLayout.LayoutParams(-1,-1))
            addView(status, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        })
        prompt()
    }

    private fun prompt() {
        ConsoleDialog(this, "Controlar TV").apply {
            body.addView(text("Na mesma rede, abra Controles › Celular como controle na TV e digite o endereço exibido.", 18))
            val field = EditText(context).apply {
                inputType = InputType.TYPE_CLASS_PHONE
                keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.")
                hint = "192.168.0.10"
                setTextColor(android.graphics.Color.WHITE)
                setHintTextColor(android.graphics.Color.LTGRAY)
            }
            body.addView(field)
            addAction("Conectar") {
                val bytes = field.text.toString().trim().split('.').mapNotNull { it.toIntOrNull()?.takeIf { num -> num in 0..255 } }
                val address = if (bytes.size == 4 && bytes.joinToString(".") == field.text.toString().trim())
                    InetAddress.getByAddress(ByteArray(4) { bytes[it].toByte() }) else null
                if (address == null || !address.isSiteLocalAddress ||
                    activeRemotePrefixes(this@PhonePadActivity).none { (local,prefix) ->
                        local is Inet4Address && local != address && sameSubnet(local,address,prefix)
                    }) {
                    Toast.makeText(context, "Use o endereço IPv4 da TV na mesma rede.", Toast.LENGTH_LONG).show()
                    prompt()
                } else connect(address)
            }
            addAction("Voltar") { finish() }
            setOnCancelListener { finish() }
            show()
        }
    }

    private fun connect(address: InetAddress) {
        status.setText(com.xcloud.tclnative.R.string.pad_connecting)
        val client = LocalPad()
        link = client
        client.connect(address) { message, active ->
            if (link === client) {
                status.text = message
                pad.configure(if (active) TouchMode.VIRTUAL else TouchMode.OFF)
            }
        }
    }

    override fun onPause() {
        pad.releaseInputs()
        super.onPause()
    }

    override fun onStop() {
        link?.close()
        link = null
        super.onStop()
        finish()
    }
}
