package com.xcloud.tclnative.ui.dashboard

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Toast
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.AppUpdate
import com.xcloud.tclnative.net.AppUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal class AppUpdatePanel(private val context: Context, private val updates: AppUpdates = AppUpdates()) {
    fun show(back: () -> Unit): ConsoleDialog {
        val title = UiText.text("Verificar atualização")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        val dialog = settingsPanel(context, title, ConsoleGlyph.REFRESH, ConsolePanelPurpose.SETTINGS_LIST)
        dialog.body.addView(dialog.text(UiText.text("Versão instalada: {0}", UiText.nested(version))))
        // Stable releases cannot update the separate application ID.
        if (com.xcloud.tclnative.home.GameLaunchLink.experimental) {
            dialog.focusFirst(dialog.addMenuItem("xCLOUD Beta · GitHub Actions") {
                openDownload("https://github.com/Ricardex742/xCloudNative/actions/workflows/build-apk.yml")
                back()
            })
            dialog.addAction(UiText.text("Voltar"), back)
            dialog.setOnCancelListener { back() }
            dialog.show()
            return dialog
        }
        val status = dialog.text(UiText.text("Consultando o GitHub…"))
        dialog.body.addView(status)
        var apk: AppUpdate.Available? = null
        val download = dialog.addMenuItem(UiText.text("Baixar APK oficial")) {
            apk?.let { openDownload(it.apk) }
            back()
        }.apply { visibility = View.GONE }
        val retry = dialog.addMenuItem(UiText.text("Tentar novamente")) { show(back) }
            .apply { visibility = View.GONE }
        dialog.focusFirst(dialog.addAction(UiText.text("Voltar"), back))
        dialog.setOnCancelListener { back() }
        dialog.show()
        val job = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                status.text = when (val result = updates.check(version)) {
                    AppUpdate.Current -> UiText.text("Você já está com a versão mais recente.")
                    AppUpdate.ApkUnavailable -> UiText.text("A nova versão ainda está sem APK oficial.")
                    is AppUpdate.Available -> {
                        apk = result
                        download.visibility = View.VISIBLE
                        UiText.text("Atualização disponível: {0}", UiText.nested(result.version))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status.text = UiText.text("Não foi possível verificar a atualização.")
                retry.visibility = View.VISIBLE
            }
        }
        dialog.setOnDismissListener { job.cancel() }
        return dialog
    }

    private fun openDownload(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("xCLOUD", url))
            if (clipboard != null) {
                Toast.makeText(context, UiText.text("Link do APK copiado."), Toast.LENGTH_LONG).show()
            }
        }
    }
}
