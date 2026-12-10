package com.xcloud.tclnative.diagnostics

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.storage.publishMediaStoreFile
import java.io.IOException

internal fun writeDiagnostic(resolver: ContentResolver, uri: Uri, payload: String) {
    val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("DIAGNOSTIC_OUTPUT")
    stream.bufferedWriter(Charsets.UTF_8).use { it.write(payload) }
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
