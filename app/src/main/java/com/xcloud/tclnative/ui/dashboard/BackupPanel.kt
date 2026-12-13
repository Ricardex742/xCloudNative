package com.xcloud.tclnative.ui.dashboard

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.xcloud.tclnative.settings.BackupGroup
import com.xcloud.tclnative.settings.PortablePreferences
import com.xcloud.tclnative.storage.publishMediaStoreFile
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal class BackupPanel(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val store: PortablePreferences,
    private val tv: Boolean,
    private val current: () -> Boolean,
    private val restored: () -> Unit,
    private val back: () -> Unit
) {
    companion object {
        const val OPEN = 7201
        const val SAVE = 7202
        const val LIMIT = 4 * 1024 * 1024
    }
    private val selected = BackupGroup.entries.toMutableSet()
    private var data: JSONObject? = null
    private var preview: Map<BackupGroup, Int>? = null
    private var payload: ByteArray? = null
    private val title = "Backup e restauração"

    fun show() {
        data = null
        preview = null
        selected.addAll(BackupGroup.entries)
        settingsMenu(activity, title, ConsoleGlyph.SETTINGS, listOf(
            ConsoleAction("Exportar preferências") { groups() },
            ConsoleAction("Importar arquivo") {
                try {
                    activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN)
                } catch (_: Exception) { error("O aparelho precisa de um seletor de arquivos para importar.") }
            }
        ), back = back)
    }

    private fun groups() {
        val source = data
        val counts = preview
        ConsoleDialog(activity, if (source == null) "Exportar preferências" else "Prévia da importação").apply {
            if (source?.has("favorites") == true && counts?.containsKey(BackupGroup.FAVORITES) != true)
                body.addView(text("Os favoritos pertencem a outra conta e ficarão de fora.", 19))
            for (group in counts?.keys ?: BackupGroup.entries) {
                val count = counts?.get(group)?.let { " · $it" }.orEmpty()
                addMenuItem((if (group in selected) "✓  " else "○  ") + group.label + count) {
                    if (!selected.remove(group)) selected.add(group)
                    groups()
                }
            }
            if (selected.isNotEmpty()) {
                if (source == null) addMenuItem("Salvar arquivo") { export() }
                else {
                    body.addView(text("Mesclar mantém os itens exclusivos deste aparelho. Em conflitos, prevalece o arquivo.", 18))
                    addMenuItem("Mesclar") { applyFile(source, false) }
                    addMenuItem("Substituir") {
                        ConsoleDialogs.message(activity, title, "Apagar as preferências atuais das categorias marcadas e usar as do arquivo?",
                            listOf(ConsoleAction("Cancelar") { groups() }, ConsoleAction("Substituir") { applyFile(source, true) }),
                            onCancel = { groups() })
                    }
                }
            }
            addAction("Voltar") { this@BackupPanel.show() }
            setOnCancelListener { this@BackupPanel.show() }
            show()
        }
    }

    private fun error(message: String) {
        if (current()) ConsoleDialogs.message(activity, title, message, listOf(ConsoleAction("Voltar") { show() }))
    }

    private fun work(block: suspend () -> Unit) {
        if (!current()) return
        val busy = ConsoleDialog(activity, title).apply {
            setCancelable(false)
            body.addView(text("Processando arquivo…", 20))
            show()
        }
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error("Falha ao ler ou salvar o backup. Confira o formato, a conta e o espaço disponível.") }
            finally { busy.dismiss() }
        }
    }

    private fun export() = work {
        val bytes = withContext(Dispatchers.IO) { store.export(selected).toString().toByteArray() }
        require(bytes.size <= LIMIT)
        if (!current()) return@work
        val name = "xcloud-backup-${System.currentTimeMillis()}.json"
        if (!tv || Build.VERSION.SDK_INT < 29) {
            try {
                payload = bytes
                activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE,name), SAVE)
                return@work
            } catch (_: android.content.ActivityNotFoundException) { payload = null }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            withContext(Dispatchers.IO) {
                publishMediaStoreFile(activity.contentResolver, MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    name, "application/json", "Download/xCLOUD") { write(it, bytes) }
            }
            if (current()) ConsoleDialogs.message(activity, title, "Backup salvo em Downloads/xCLOUD/$name")
        } else error("O aparelho precisa de um seletor de arquivos para exportar.")
    }

    private fun write(uri: Uri, bytes: ByteArray) {
        checkNotNull(activity.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    fun result(request: Int, uri: Uri?) {
        val bytes = payload
        payload = null
        if (!current()) return
        if (uri == null) return show()
        work {
            require(uri.scheme == "content")
            if (request == SAVE) {
                withContext(Dispatchers.IO) { write(uri, checkNotNull(bytes)) }
                if (current()) ConsoleDialogs.message(activity, title, "Backup salvo.")
            } else {
                val (parsed, counts) = withContext(Dispatchers.IO) {
                    checkNotNull(activity.contentResolver.openInputStream(uri)).use { stream ->
                        val result = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val size = stream.read(buffer)
                            if (size < 0) break
                            require(result.size() + size <= LIMIT)
                            result.write(buffer, 0, size)
                        }
                        val document = JSONObject(result.toString("UTF-8"))
                        document to store.inspect(document)
                    }
                }
                selected.clear()
                selected.addAll(counts.keys)
                preview = counts
                data = parsed
                if (current()) groups()
            }
        }
    }

    private fun applyFile(source: JSONObject, replace: Boolean) = work {
        withContext(Dispatchers.IO) { store.restore(source, selected, replace) }
        if (current()) {
            restored()
            android.widget.Toast.makeText(activity, "Preferências importadas.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
