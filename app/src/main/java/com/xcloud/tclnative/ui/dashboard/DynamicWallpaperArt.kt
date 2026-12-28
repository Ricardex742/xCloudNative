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

    private class Layer(
        val segment: DynamicTimeline.Segment, val image: Bitmap,
        val spansWidth: Boolean, val spansHeight: Boolean
    ) {
        val repeat = if (segment.type == 6) BitmapShader(image, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) else null
    }
    // Decide once for the entire animation of each asset. Its scale may cross
    // the stage size during a zoom or between two adjacent keyframes.
    private val layers = run {
        val spansWidth = BooleanArray(17)
        val spansHeight = BooleanArray(17)
        for (s in timeline.segments) {
            val p = s.data
            val scale = maxOf(p[16], p[17])
            if (p[4] * scale >= 1920f) spansWidth[s.layer] = true
            if (p[5] * scale >= 1080f) spansHeight[s.layer] = true
        }
        timeline.segments.map { s ->
            Layer(s, images.getValue(s.layer), spansWidth[s.layer], spansHeight[s.layer])
        }.toTypedArray()
    }

    private var viewport = WallpaperViewport(0,0)
    override fun onBoundsChange(bounds: Rect) {
        viewport = WallpaperViewport(bounds.width(),bounds.height())
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        val time = if (animationEnabled) phase * timeline.seconds else 0f
        val v = viewport
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.clipRect(0, 0, bounds.width(), bounds.height())
        if (v.bands == 1) canvas.scale(bounds.width() / 1920f, bounds.height() / 1080f)
        drawScenery(canvas) { canvas.drawBitmap(background, null, area, paint) }
        for (layer in layers) {
            val s = layer.segment
            val t = time - s.start
            if (t < 0f || t >= s.duration) continue
            // Keep track order, including scenery in front of moving objects.
            val scenery = layer.repeat != null || (if (v.horizontal) layer.spansWidth else layer.spansHeight)
            if (v.bands == 1) {
                drawLayer(canvas, layer, t)
            } else if (scenery) {
                drawScenery(canvas) { drawLayer(canvas, layer, t) }
            } else {
                // A moving object and its accompanying effects stay in one
                // coordinate system even when they straddle an outer band.
                val n = canvas.save()
                if (v.horizontal) canvas.translate(v.offset(1), 0f) else canvas.translate(0f, v.offset(1))
                canvas.scale(v.scale, v.scale)
                drawLayer(canvas, layer, t)
                canvas.restoreToCount(n)
            }
        }
        canvas.restoreToCount(saved)
    }

    private inline fun drawScenery(canvas: Canvas, draw: () -> Unit) {
        val v = viewport
        if (v.bands == 1) {
            draw()
            return
        }
        val w = bounds.width()
        val h = bounds.height()
        val length = if (v.horizontal) w else h
        for (band in 0..2) {
            val n = canvas.save()
            val begin = when (band) { 0 -> 0; 1 -> v.cut; else -> length - v.cut }
            val end = when (band) { 0 -> v.cut; 1 -> length - v.cut; else -> length }
            if (v.horizontal) {
                canvas.clipRect(begin, 0, end, h)
                canvas.translate(v.offset(band), 0f)
                canvas.scale(v.stretch(band), v.scale)
            } else {
                canvas.clipRect(0, begin, w, end)
                canvas.translate(0f, v.offset(band))
                canvas.scale(v.scale, v.stretch(band))
            }
            draw()
            canvas.restoreToCount(n)
        }
    }

    private fun drawLayer(canvas: Canvas, layer: Layer, t: Float) {
        val s = layer.segment
        val u = t / s.duration
        val p = s.data
        val left = p[0] + (p[2]-p[0])*u
        val top = p[1] + (p[3]-p[1])*u
        val scale = p[16] + (p[17]-p[16])*u
        if (scale <= 0f) return
        val w = p[4]*scale
        val h = p[5]*scale
        // The common 500/500 anchor in exported packs is the unscaled
        // rectangle's centre. Tiled layers keep their scrolling origin.
        val centered = s.type != 6 && p[8] == 500f && p[9] == 500f
        val x = if (centered) left + (p[4]-w)*.5f else left
        val y = if (centered) top + (p[5]-h)*.5f else top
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
