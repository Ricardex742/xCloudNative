package com.xcloud.tclnative.ui.dashboard

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.DynamicWallpaper
import com.xcloud.tclnative.settings.SeriesWallpaper
import kotlinx.coroutines.*

/** Document grants are needed only while copying. No path or storage permission is retained. */
internal class WallpaperDocuments(private val host: Activity, private val scope: CoroutineScope) {
    private var completed: ((SeriesWallpaper?) -> Unit)? = null
    private var pending: Job? = null
    private val treeCode = 7203
    private val zipCode = 7204

    fun pick(tree: Boolean, done: (SeriesWallpaper?) -> Unit) {
        if (pending?.isActive == true) { notice(UiText.text("Importando fundos…")); done(null); return }
        val intent = if (tree) Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        completed = done
        try { host.startActivityForResult(intent, if (tree) treeCode else zipCode) }
        catch (_: android.content.ActivityNotFoundException) {
            // Some TV file managers handle GET_CONTENT but no system DocumentsUI is installed.
            if (tree) unavailable() else try {
                host.startActivityForResult(intent.setAction(Intent.ACTION_GET_CONTENT),zipCode)
            } catch (_: android.content.ActivityNotFoundException) { unavailable() }
              catch (_: SecurityException) { unavailable() }
        }
        catch (_: SecurityException) { unavailable() }
    }

    private fun unavailable() {
        notice(UiText.text("Seletor de arquivos indisponível neste dispositivo."))
        completed?.invoke(null)
        completed = null
    }

    private fun notice(text: String) = Toast.makeText(host,text,Toast.LENGTH_LONG).show()

    fun result(request: Int, result: Int, intent: Intent?): Boolean {
        if (request != treeCode && request != zipCode) return false
        val done = completed
        completed = null
        val uri = intent?.data?.takeIf { result == Activity.RESULT_OK }
        if (uri == null) { done?.invoke(null); return true }
        notice(UiText.text("Importando fundos…"))
        pending = scope.launch {
            val item = try {
                withContext(Dispatchers.IO) {
                    DynamicWallpaper.importPacks(host.applicationContext,uri,request==treeCode).first()
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { null }
              catch (_: OutOfMemoryError) { null }
            if (host.isFinishing || host.isDestroyed) return@launch
            if (item==null) notice(UiText.text("Verifique o pacote, o espaço livre e o limite de 16 fundos."))
            if (done!=null) done(item)
            else if (item!=null) SeriesWallpaperGallery(host,emptyList(),initialImport=item,back={}).show()
        }
        return true
    }

    fun remove(item: SeriesWallpaper, done: () -> Unit) {
        scope.launch {
            try { withContext(Dispatchers.IO) { DynamicWallpaper.remove(host.applicationContext,item) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice(UiText.text("Imagem indisponível. Tente novamente.")) }
            if (!host.isFinishing && !host.isDestroyed) done()
        }
    }
}
