package com.xcloud.tclnative.settings

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** The exported timeline is data, never a program. Only the supported layer operations are accepted. */
internal data class DynamicTimeline(val seconds: Int, val segments: List<Segment>) {
    data class Segment(val track: Int, val type: Int, val start: Float, val duration: Float,
                       val flags: Int, val data: FloatArray) {
        val layer = data[6].toInt() + 1
    }

    companion object {
        fun parse(bytes: ByteArray): DynamicTimeline {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.size >= 20 && buffer.int == 0 && buffer.int == 0)
            val seconds = buffer.int
            val count = buffer.int
            require(seconds in 1..3600 && count in 1..512 && buffer.int == 100 && buffer.remaining() == count * 100)
            val segments = List(count) {
                val track = buffer.int
                val type = buffer.int
                val start = buffer.float
                val duration = buffer.float
                val flags = buffer.int
                val p = FloatArray(20) { buffer.float }
                require(track in 0..31 && type in setOf(1, 4, 6))
                require(start >= 0 && duration > 0 && start + duration <= seconds + .01f)
                require(p.all { it in -65536f..65536f })
                require(p[4] > 0 && p[5] > 0 && p[6] in 0f..15f && p[6] == p[6].toInt().toFloat())
                require(p[16] in 0f..16f && p[17] in 0f..16f)
                if (type == 4) require(p[10] % 1f == 0f && p[11] % 1f == 0f && p[7] >= .001f && p[10] in 1f..512f && p[11] in 1f..512f)
                if (type == 6) require(p[10] in 1f..64f && p[11] in 1f..64f)
                Segment(track, type, start, duration, flags, p)
            }.sortedWith(compareBy({ it.track }, { it.start }))
            // Bound overdraw even for files containing many overlapping copies of the same track.
            for (s in segments) require(segments.count { it.start <= s.start && s.start < it.start + it.duration } <= 16)
            return DynamicTimeline(seconds, segments)
        }
    }
}

/** Import one directory or a collection. Only canonical filenames reach private storage. */
internal object DynamicWallpaper {
    private const val MIB = 1024 * 1024
    const val MAX_COUNT = 16
    private val idPattern = Regex("local:[a-f0-9]{64}")
    private val accepted = (listOf("DynamicConfig", "DynamicBg.png") +
        (1..16).map { "DynamicSubImg$it.png" }).associateBy { it.lowercase() }

    fun validId(id: String) = idPattern.matches(id)
    private fun root(context: Context) = File(context.noBackupFilesDir, "series-dynamic")
    fun folder(context: Context, id: String): File {
        require(validId(id))
        return File(root(context), id.substringAfter(':'))
    }

    private fun children(context: Context, uri: Uri, parent: String, depth: Int, batch: Batch) {
        require(depth <= 3)
        val provider = context.contentResolver
        val path = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
        provider.query(path, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE), null, null, null)!!.use { cursor ->
            while (cursor.moveToNext()) {
                batch.countEntry()
                val id = cursor.getString(0)
                val name = cursor.getString(1)
                if (cursor.getString(2) == Document.MIME_TYPE_DIR) {
                    batch.names[id] = name
                    children(context, uri, id, depth + 1, batch)
                } else if (accepted.containsKey(name.lowercase())) {
                    val file = DocumentsContract.buildDocumentUriUsingTree(uri, id)
                    requireNotNull(provider.openInputStream(file)).use { batch.copy(parent, name, it) }
                }
            }
        }
    }

    @Synchronized fun importPacks(context: Context, uri: Uri, tree: Boolean): List<SeriesWallpaper> {
        require(uri.scheme == "content")
        val id = if (tree) DocumentsContract.getTreeDocumentId(uri) else ""
        val doc = if (tree) DocumentsContract.buildDocumentUriUsingTree(uri, id) else uri
        val title = try {
            context.contentResolver.query(doc, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: IllegalArgumentException) { null } ?: "Xbox"
        return install(context) { batch ->
            if (tree) {
                batch.names[id] = title
                children(context, uri, id, 0, batch)
            } else requireNotNull(context.contentResolver.openInputStream(uri)).use { batch.zip(it, title) }
        }
    }

    internal class Batch(private val stage: File) {
        private val buffer = ByteArray(32768)
        private var remaining = 64 * MIB
        private var count = 0
        val packages = linkedMapOf<String, File>()
        val names = mutableMapOf<String, String>()
        fun countEntry() { require(++count <= 512) }

        fun zip(input: InputStream, title: String) {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val item = zip.nextEntry ?: break
                    countEntry()
                    val path = item.name.replace('\\', '/')
                    require(path.length <= 1024 && !path.startsWith('/') && ".." !in path.split('/'))
                    val parent = path.substringBeforeLast('/', "")
                    names[parent] = parent.substringAfterLast('/').ifBlank { title.substringBeforeLast('.') }
                    // Drain ignored entries through the same budget, never via an unbounded closeEntry().
                    copy(parent, path.substringAfterLast('/'), zip)
                }
            }
        }

        fun copy(parent: String, name: String, input: InputStream) {
            val canonical = accepted[name.lowercase()]
            val file = canonical?.let {
                val dir = packages.getOrPut(parent) {
                    require(packages.size < MAX_COUNT)
                    File(stage, packages.size.toString()).also { require(it.mkdir()) }
                }
                File(dir, it).also { target -> require(!target.exists()) }
            }
            var limit = if (canonical == "DynamicConfig") 512 * 100 + 20 else 16 * MIB
            file?.outputStream().use { out ->
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    remaining -= n
                    limit -= n
                    require(n > 0 && remaining >= 0 && limit >= 0)
                    out?.write(buffer, 0, n)
                }
            }
        }

        fun validate(parent: String, dir: File): SeriesWallpaper {
            val config = File(dir,"DynamicConfig").readBytes()
            val plan = DynamicTimeline.parse(config)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(config)
            var pixels = 0L
            val layers = (listOf(0) + plan.segments.map { it.layer }).distinct().sorted()
            val required = layers.map { if (it == 0) "DynamicBg.png" else "DynamicSubImg$it.png" }
            dir.listFiles()?.filter { it.name != "DynamicConfig" && it.name !in required }?.forEach { require(it.delete()) }
            for (id in layers) {
                val file = File(dir, if (id == 0) "DynamicBg.png" else "DynamicSubImg$id.png")
                file.inputStream().use { input ->
                    require(input.read(buffer,0,8) == 8 && ByteBuffer.wrap(buffer).long == -8552249625308161526L)
                    digest.update(id.toByte())
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, options)
                require(options.outWidth in 1..8192 && options.outHeight in 1..8192)
                if (id == 0) require(options.outWidth == 1920 && options.outHeight == 1080)
                for (s in plan.segments) if (s.layer == id && s.type == 4) {
                    val columns = s.data[11].toInt()
                    val rows = (s.data[10].toInt() + columns - 1) / columns
                    require(columns <= options.outWidth && rows <= options.outHeight)
                }
                pixels += options.outWidth.toLong() * options.outHeight
                require(pixels <= 24L * MIB)
                options.inJustDecodeBounds = false
                options.inSampleSize = 8
                requireNotNull(BitmapFactory.decodeFile(file.path, options)).recycle()
            }
            val key = digest.digest().joinToString("") { "%02x".format(it) }
            val name = names[parent].orEmpty().filterNot(Char::isISOControl).trim().take(100).ifBlank { "Xbox" }
            return SeriesWallpaper("local:$key", name, category = WallpaperCategory.IMPORTED)
        }
    }

    @Synchronized fun install(context: Context, read: (Batch) -> Unit): List<SeriesWallpaper> {
        val root = root(context)
        require(root.mkdirs() || root.isDirectory)
        val store = SeriesPersonalizationStore(context)
        val previous = store.imported()
        root.listFiles()?.filter { it.name.startsWith("stage-") }?.forEach { it.deleteRecursively() }
        val stage = File(root, "stage-" + UUID.randomUUID())
        require(stage.mkdir())
        val moved = mutableListOf<File>()
        try {
            val batch = Batch(stage)
            read(batch)
            require(batch.packages.isNotEmpty())
            val packs = batch.packages.map { (key, dir) -> batch.validate(key, dir) to dir }.distinctBy { it.first.id }
            val all = (previous + packs.map { it.first }).distinctBy { it.id }
            require(all.size <= MAX_COUNT)
            for ((entry, dir) in packs) {
                val target = folder(context, entry.id)
                if (target.exists()) {
                    if (previous.any { it.id == entry.id }) continue
                    require(target.deleteRecursively())
                }
                require(dir.renameTo(target))
                moved.add(target)
            }
            store.saveImports(all)
            return packs.map { it.first }
        } catch (error: Exception) {
            moved.forEach { it.deleteRecursively() }
            throw error
        } finally { stage.deleteRecursively() }
    }

    @Synchronized fun remove(context: Context, entry: SeriesWallpaper) {
        val target = folder(context, entry.id)
        SeriesPersonalizationStore(context).removeImport(entry)
        target.deleteRecursively()
    }
}
