package com.xcloud.tclnative.capture

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException

internal fun captureFile(context: Context, video: Boolean): File {
    val directory = File(context.cacheDir, "game-capture")
    if (!directory.mkdirs() && !directory.isDirectory) throw IOException("CAPTURE_DIRECTORY")
    return File.createTempFile("xCLOUD-", if (video) ".mp4" else ".png", directory)
}

internal fun captureMime(file: File) = if (file.extension == "mp4") "video/mp4" else "image/png"

internal fun copyCapture(context: Context, file: File, uri: Uri) {
    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("CAPTURE_OUTPUT")
    output.use { destination -> file.inputStream().use { it.copyTo(destination) } }
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun publishCapture(context: Context, file: File) {
    val video = file.extension == "mp4"
    val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
        put(MediaStore.MediaColumns.MIME_TYPE, captureMime(file))
        put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/xCLOUD")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(collection, values) ?: throw IOException("CAPTURE_MEDIASTORE")
    try {
        copyCapture(context, file, uri)
        val published = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (published == 0) throw IOException("CAPTURE_PUBLISH")
    } catch (error: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}
