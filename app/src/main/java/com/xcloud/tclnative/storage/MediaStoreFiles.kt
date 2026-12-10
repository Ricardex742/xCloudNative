package com.xcloud.tclnative.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.IOException

/** Keep incomplete exports hidden and remove their rows if writing or publishing fails. */
@RequiresApi(Build.VERSION_CODES.Q)
internal fun publishMediaStoreFile(resolver: ContentResolver, collection: Uri, name: String, mime: String,
                                   relativePath: String, write: (Uri) -> Unit) {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values) ?: throw IOException("MEDIASTORE_INSERT")
    try {
        write(uri)
        val published = resolver.update(uri, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }, null, null)
        if (published == 0) throw IOException("MEDIASTORE_PUBLISH")
    } catch (error: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}
