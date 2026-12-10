package com.xcloud.tclnative.capture

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.xcloud.tclnative.storage.publishMediaStoreFile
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
    val directory = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
    publishMediaStoreFile(context.contentResolver, collection, file.name, captureMime(file), "$directory/xCLOUD") {
        copyCapture(context, file, it)
    }
}
