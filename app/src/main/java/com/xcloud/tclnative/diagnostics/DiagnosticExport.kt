package com.xcloud.tclnative.diagnostics

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.storage.publishMediaStoreFile
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Only the random id may cross Android's saved-state transaction while DocumentsUI is open. */
internal class PendingDiagnostic private constructor(val id: String) {
    private fun file(context: Context) = File(directory(context), "$id.json")

    fun writeTo(context: Context, uri: Uri) {
        val source = file(context)
        val bytes = source.length()
        if (bytes == 0L) throw IOException("DIAGNOSTIC_MISSING")
        source.inputStream().use { input ->
            diagnosticOutput(context.contentResolver, uri).use { output ->
                if (input.copyTo(output) != bytes) throw IOException("DIAGNOSTIC_INCOMPLETE")
            }
        }
    }

    fun retryPayload(context: Context): String? = try {
        file(context).readText().takeIf { it.isNotBlank() }
    } catch (_: IOException) {
        null
    }

    fun discard(context: Context) {
        file(context).delete()
    }

    companion object {
        private val validId = Regex("[0-9a-f]{32}")
        private fun directory(context: Context) = File(context.noBackupFilesDir, "diagnostic-exports")

        fun restore(id: String?) = id?.takeIf(validId::matches)?.let { PendingDiagnostic(it) }

        fun prepare(context: Context, payload: String): PendingDiagnostic {
            require(payload.isNotBlank())
            val dir = directory(context)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("DIAGNOSTIC_DIRECTORY")
            // The process may have been killed without a picker result.
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
            val pending = PendingDiagnostic(UUID.randomUUID().toString().replace("-", ""))
            try {
                pending.file(context).writeText(payload, Charsets.UTF_8)
                return pending
            } catch (failure: IOException) {
                pending.discard(context)
                throw failure
            }
        }
    }
}

private fun diagnosticOutput(resolver: ContentResolver, uri: Uri) =
    resolver.openOutputStream(uri, "wt") ?: throw IOException("DIAGNOSTIC_OUTPUT")

internal fun writeDiagnostic(resolver: ContentResolver, uri: Uri, payload: String) {
    diagnosticOutput(resolver, uri).bufferedWriter(Charsets.UTF_8).use { it.write(payload) }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun publishDiagnostic(resolver: ContentResolver, payload: String): String {
    val name = "xcloud-diagnostics-${System.currentTimeMillis()}.json"
    val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    publishMediaStoreFile(resolver, collection, name, "application/json", "${Environment.DIRECTORY_DOWNLOADS}/xCLOUD") {
        writeDiagnostic(resolver, it, payload)
    }
    return name
}
