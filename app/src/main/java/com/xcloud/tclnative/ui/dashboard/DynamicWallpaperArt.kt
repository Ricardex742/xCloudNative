package com.xcloud.tclnative.ui.dashboard

import android.content.Context
import android.graphics.*
import com.xcloud.tclnative.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** The dashboard owns the only clock. A track is drawn from elapsed time, never a queue of frames. */
internal class DynamicWallpaperArt(private val timeline: DynamicTimeline, images: Map<Int, Bitmap>) : MotionWallpaperArt() {
    private val background = images.getValue(0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val area = RectF(0f, 0f, 1920f, 1080f)
    private val destination = RectF()
    private val source = Rect()
    private val matrix = Matrix()
    override var phase = 0f
    override val cycleMillis = timeline.seconds * 1000f

    private class Layer(val segment: DynamicTimeline.Segment, val image: Bitmap) {
        val repeat = if (segment.type == 6) BitmapShader(image, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) else null
    }
    private val layers = timeline.segments.map { Layer(it, images.getValue(it.layer)) }.toTypedArray()

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val time = if (animationEnabled) phase * timeline.seconds else 0f
        val fit = maxOf(bounds.width()/1920f, bounds.height()/1080f)
        val saved = canvas.save()
        canvas.clipRect(bounds)
        canvas.translate(bounds.exactCenterX() - fit*960f, bounds.exactCenterY() - fit*540f)
        canvas.scale(fit, fit)
        canvas.drawBitmap(background, null, area, paint)
        for (layer in layers) {
            val s = layer.segment
            val t = time - s.start
            if (t < 0f || t >= s.duration) continue
            val u = t / s.duration
            val p = s.data
            val x = p[0] + (p[2]-p[0])*u
            val y = p[1] + (p[3]-p[1])*u
            val scale = p[16] + (p[17]-p[16])*u
            if (scale <= 0f) continue
            val w = p[4]*scale
            val h = p[5]*scale
            val angle = p[18] + (p[19]-p[18])*u
            val bitmap = layer.image
            if (angle != 0f) {
                canvas.save()
                canvas.rotate(angle, x + w*.5f, y + h*.5f)
            }
            if (layer.repeat != null) {
                matrix.setScale(w/bitmap.width, h/bitmap.height)
                matrix.postTranslate(x, y)
                layer.repeat.setLocalMatrix(matrix)
                paint.shader = layer.repeat
                canvas.drawRect(x, y, x+w*p[10], y+h*p[11], paint)
                paint.shader = null
            } else {
                if (s.type == 4) {
                    val frames = p[10].toInt()
                    val cols = p[11].toInt()
                    val rows = (frames+cols-1)/cols
                    val frame = (t/p[7]).toInt() % frames
                    val col = frame % cols
                    val row = frame / cols
                    source.set(col*bitmap.width/cols, row*bitmap.height/rows,
                        maxOf(col*bitmap.width/cols+1, (col+1)*bitmap.width/cols),
                        maxOf(row*bitmap.height/rows+1, (row+1)*bitmap.height/rows))
                } else source.set(0, 0, bitmap.width, bitmap.height)
                destination.set(x,y,x+w,y+h)
                canvas.drawBitmap(bitmap, source, destination, paint)
            }
            if (angle != 0f) canvas.restore()
        }
        canvas.restoreToCount(saved)
    }
    override fun setAlpha(value: Int) { paint.alpha=value }
    override fun setColorFilter(value: ColorFilter?) { paint.colorFilter=value }
    @Deprecated("Drawable opacity")
    override fun getOpacity()=PixelFormat.TRANSLUCENT

    companion object {
        private val decoder = Mutex()
        private suspend fun <T> decode(block: suspend () -> T): T? = withContext(Dispatchers.IO) {
            decoder.withLock {
                try { block() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                catch (_: OutOfMemoryError) { null }
            }
        }
        suspend fun thumbnail(context: Context, entry: SeriesWallpaper) = decode {
            BitmapFactory.decodeFile(File(DynamicWallpaper.folder(context,entry.id),"DynamicBg.png").path,
                BitmapFactory.Options().apply { inSampleSize=8 })
        }
        suspend fun load(context: Context, entry: SeriesWallpaper, preview: Boolean) = decode {
            val dir = DynamicWallpaper.folder(context, entry.id)
            val timeline = DynamicTimeline.parse(File(dir,"DynamicConfig").readBytes())
            val low = DevicePerformancePolicy.read(context).constrainedMemory
            val ids = (listOf(0) + timeline.segments.map { it.layer }).distinct()
            val options = BitmapFactory.Options()
            // Keep the base at full resolution on normal devices. Budget overlays separately.
            var remaining = if (low || preview) 2_000_000L else 6_000_000L
            val images = ids.associateWith { id ->
                currentCoroutineContext().ensureActive()
                val path = File(dir, if(id==0) "DynamicBg.png" else "DynamicSubImg$id.png").path
                options.inJustDecodeBounds=true
                options.inSampleSize=1
                BitmapFactory.decodeFile(path,options)
                val w=options.outWidth
                val h=options.outHeight
                require(w>0 && h>0)
                var sample = if (preview || low) 2 else 1
                while (maxOf(w,h)/sample>4096 || w.toLong()*h/sample/sample>remaining) sample*=2
                remaining=(remaining-w.toLong()*h/sample/sample).coerceAtLeast(100_000L)
                options.inJustDecodeBounds=false
                options.inSampleSize=sample
                requireNotNull(BitmapFactory.decodeFile(path,options))
            }
            DynamicWallpaperArt(timeline, images)
        }
    }
}
