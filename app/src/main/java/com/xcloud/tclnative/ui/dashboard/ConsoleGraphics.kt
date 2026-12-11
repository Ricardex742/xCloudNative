package com.xcloud.tclnative.ui.dashboard

import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.sin

internal enum class ConsoleGlyph { HOME,FAVORITE,GAME_PASS,PURCHASED,RECENT,LIBRARY,SEARCH,SETTINGS,DISPLAY,IMAGE,PALETTE,NETWORK,CONTROLLER,GYROSCOPE,AUDIO,DIAGNOSTICS,ACCOUNT,XBOX,CLOUD,GRID,CHEVRON_LEFT,CHEVRON_RIGHT,CHEVRON_DOWN,FILTER,MORE,EXIT,SHORTCUT,TROPHY,TOUCH,SLIDERS,LANGUAGE,LOCATION,SPEED,REFRESH,KEYBOARD,MICROPHONE,VIDEO,CLOUD_HOME,CLOUD_LIBRARY,CLOUD_CONTROLLER_OFF,BELL }

internal class ConsoleIconDrawable(private val glyph: ConsoleGlyph,private val size: Int,private val colors: android.content.res.ColorStateList): Drawable() {
    private val icons=ConsoleIcons()
    override fun isStateful()=true
    override fun onStateChange(state: IntArray): Boolean { invalidateSelf();return true }
    override fun getIntrinsicWidth()=size
    override fun getIntrinsicHeight()=size
    override fun draw(canvas: Canvas) { icons.draw(canvas,glyph,bounds.left.toFloat(),bounds.top.toFloat(),minOf(bounds.width(),bounds.height()).toFloat(),colors.getColorForState(state,colors.defaultColor)) }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
}

/** The solid green utility column is part of the Metro layout, distinct from Series shortcuts. */
internal class MetroShortcutPlate(private val kind: Int): Drawable() {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val icons=ConsoleIcons()
    override fun isStateful()=true
    override fun onStateChange(state: IntArray): Boolean { invalidateSelf();return true }
    override fun draw(c: Canvas) {
        p.style=Paint.Style.FILL;p.color=0xff168d07.toInt();c.drawRect(bounds,p)
        val size=bounds.height()*.36f
        icons.draw(c,when(kind) { 0 -> ConsoleGlyph.LIBRARY;1 -> ConsoleGlyph.GAME_PASS;else -> ConsoleGlyph.PURCHASED },bounds.centerX()-size/2,bounds.top+14f,size)
        if(android.R.attr.state_focused in state || android.R.attr.state_pressed in state) {
            p.style=Paint.Style.STROKE;p.strokeWidth=4f;p.color=Color.WHITE
            c.drawRect(bounds.left+2f,bounds.top+2f,bounds.right-2f,bounds.bottom-2f,p)
        }
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
}

/** Resolution-independent navigation marks, rather than device-dependent Unicode glyphs. */
internal class ConsoleIcons {
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    private val path=Path()
    private val rect=RectF()
    private val gear=Path().apply {
        repeat(32) { i ->
            val angle=i*Math.PI/16;val r=if(i%4 in 1..2) 10f else 8f
            val x=12f+cos(angle).toFloat()*r;val y=12f+sin(angle).toFloat()*r
            if(i==0) moveTo(x,y) else lineTo(x,y)
        };close()
    }
    private val font=Typeface.create("sans-serif-black",Typeface.NORMAL)
    fun draw(c: Canvas,icon: ConsoleGlyph,x: Float,y: Float,size: Float,color: Int=Color.WHITE) {
        val save=c.save();c.translate(x,y);c.scale(size/24f,size/24f)
        p.shader=null;p.color=color;p.style=Paint.Style.STROKE;p.strokeWidth=1.65f;p.strokeCap=Paint.Cap.ROUND;p.strokeJoin=Paint.Join.ROUND
        path.reset()
        when(icon) {
            ConsoleGlyph.CHEVRON_LEFT, ConsoleGlyph.CHEVRON_RIGHT -> {
                val left = icon == ConsoleGlyph.CHEVRON_LEFT
                val edge = if(left) 15f else 9f
                path.moveTo(edge,5f);path.lineTo(if(left) 8f else 16f,12f);path.lineTo(edge,19f);c.drawPath(path,p)
            }
            ConsoleGlyph.CHEVRON_DOWN -> {
                path.moveTo(5f,9f);path.lineTo(12f,16f);path.lineTo(19f,9f);c.drawPath(path,p)
            }
            ConsoleGlyph.FILTER -> {
                c.drawLine(3f,6f,21f,6f,p)
                c.drawLine(6f,12f,18f,12f,p)
                c.drawLine(9f,18f,15f,18f,p)
            }
            ConsoleGlyph.MORE -> {
                p.style=Paint.Style.FILL
                for(center in 5..19 step 7) c.drawCircle(center.toFloat(),12f,1.7f,p)
            }
            ConsoleGlyph.EXIT -> {
                path.moveTo(12f,3f);path.lineTo(3f,3f);path.lineTo(3f,21f);path.lineTo(12f,21f)
                path.moveTo(9f,12f);path.lineTo(21f,12f)
                path.moveTo(16f,7f);path.lineTo(21f,12f);path.lineTo(16f,17f);c.drawPath(path,p)
            }
            ConsoleGlyph.XBOX -> {
                c.drawCircle(12f,12f,10f,p)
                path.moveTo(5f,5f);path.cubicTo(10f,7f,17f,14f,19f,20f)
                path.moveTo(19f,5f);path.cubicTo(14f,7f,7f,14f,5f,20f)
                c.drawPath(path,p)
            }
            ConsoleGlyph.SHORTCUT -> {
                path.moveTo(4f,14f);path.lineTo(4f,21f);path.lineTo(20f,21f);path.lineTo(20f,14f)
                path.moveTo(12f,16f);path.lineTo(12f,3f)
                path.moveTo(7f,8f);path.lineTo(12f,3f);path.lineTo(17f,8f)
                c.drawPath(path,p)
            }
            ConsoleGlyph.BELL -> {
                path.moveTo(4f,18f)
                path.cubicTo(6f,16f,6f,13f,6f,10f)
                path.cubicTo(6f,2f,18f,2f,18f,10f)
                path.cubicTo(18f,13f,18f,16f,20f,18f)
                path.close()
                path.moveTo(10f,21f);path.quadTo(12f,23f,14f,21f)
                c.drawPath(path,p)
            }
            ConsoleGlyph.TROPHY -> {
                path.moveTo(7f,3f);path.lineTo(17f,3f);path.lineTo(17f,9f)
                path.cubicTo(17f,16f,7f,16f,7f,9f);path.close()
                path.moveTo(7f,5f);path.lineTo(3f,5f);path.quadTo(2f,11f,8f,11f)
                path.moveTo(17f,5f);path.lineTo(21f,5f);path.quadTo(22f,11f,16f,11f)
                path.moveTo(12f,14f);path.lineTo(12f,20f)
                path.moveTo(7f,21f);path.lineTo(17f,21f)
                c.drawPath(path,p)
            }
            ConsoleGlyph.CLOUD -> {
                path.moveTo(6f,19f);path.cubicTo(0f,19f,0f,10f,6f,10f);path.cubicTo(7f,2f,17f,2f,19f,9f)
                path.cubicTo(25f,9f,26f,19f,20f,19f);path.close();c.drawPath(path,p)
            }
            ConsoleGlyph.GRID -> { c.drawRect(3f,3f,10f,10f,p);c.drawRect(14f,3f,21f,10f,p);c.drawRect(3f,14f,10f,21f,p);c.drawRect(14f,14f,21f,21f,p) }
            ConsoleGlyph.HOME -> { path.moveTo(3f,11f);path.lineTo(12f,3f);path.lineTo(21f,11f);path.moveTo(5f,9f);path.lineTo(5f,21f);path.lineTo(10f,21f);path.lineTo(10f,15f);path.lineTo(14f,15f);path.lineTo(14f,21f);path.lineTo(19f,21f);path.lineTo(19f,9f);c.drawPath(path,p) }
            ConsoleGlyph.CLOUD_HOME -> {
                p.style=Paint.Style.FILL
                path.moveTo(2.5f,10.5f);path.lineTo(12f,2f);path.lineTo(21.5f,10.5f);path.lineTo(21.5f,20f)
                path.quadTo(21.5f,22f,19.5f,22f);path.lineTo(14.5f,22f);path.lineTo(14.5f,16f)
                path.lineTo(9.5f,16f);path.lineTo(9.5f,22f);path.lineTo(4.5f,22f);path.quadTo(2.5f,22f,2.5f,20f)
                path.close();c.drawPath(path,p)
            }
            ConsoleGlyph.FAVORITE -> { path.moveTo(12f,21f);path.cubicTo(9f,17f,2f,13f,2f,7f);path.cubicTo(2f,1f,10f,1f,12f,7f);path.cubicTo(14f,1f,22f,1f,22f,7f);path.cubicTo(22f,13f,15f,17f,12f,21f);c.drawPath(path,p) }
            ConsoleGlyph.GAME_PASS -> { rect.set(2f,3f,22f,21f);c.drawRoundRect(rect,2f,2f,p);p.style=Paint.Style.FILL;p.typeface=font;p.textAlign=Paint.Align.CENTER;p.textSize=6.2f;c.drawText("GAME",12f,11f,p);c.drawText("PASS",12f,18f,p) }
            ConsoleGlyph.PURCHASED -> { rect.set(3f,8f,21f,22f);c.drawRoundRect(rect,1.2f,1.2f,p);rect.set(8f,2f,16f,14f);c.drawArc(rect,180f,180f,false,p);c.drawLine(8f,7f,8f,10f,p);c.drawLine(16f,7f,16f,10f,p) }
            ConsoleGlyph.RECENT -> { c.drawCircle(12f,12f,9f,p);c.drawLine(12f,6f,12f,12f,p);c.drawLine(12f,12f,17f,15f,p) }
            ConsoleGlyph.LIBRARY -> { c.drawRect(2f,3f,6f,21f,p);c.drawRect(10f,3f,14f,21f,p);val v=c.save();c.rotate(-12f,19f,12f);c.drawRect(18f,3f,22f,21f,p);c.restoreToCount(v) }
            ConsoleGlyph.CLOUD_LIBRARY -> {
                p.style=Paint.Style.FILL
                c.drawRoundRect(2f,3f,6f,21f,1f,1f,p);c.drawRoundRect(9f,3f,13f,21f,1f,1f,p)
                val v=c.save();c.rotate(-15f,19f,12f);c.drawRoundRect(17f,4f,21f,21f,1f,1f,p);c.restoreToCount(v)
            }
            ConsoleGlyph.SEARCH -> { c.drawCircle(10f,10f,7f,p);c.drawLine(15f,15f,22f,22f,p) }
            ConsoleGlyph.SETTINGS -> { c.drawPath(gear,p);c.drawCircle(12f,12f,3.2f,p) }
            ConsoleGlyph.DISPLAY -> { rect.set(2f,3f,22f,17f);c.drawRoundRect(rect,1f,1f,p);c.drawLine(8f,21f,16f,21f,p);c.drawLine(12f,17f,12f,21f,p) }
            ConsoleGlyph.IMAGE -> { c.drawRect(2f,3f,22f,21f,p);c.drawCircle(7f,8f,2f,p);path.moveTo(3f,18f);path.lineTo(10f,11f);path.lineTo(14f,15f);path.lineTo(18f,11f);path.lineTo(22f,15f);c.drawPath(path,p) }
            ConsoleGlyph.PALETTE -> { rect.set(2f,2f,22f,22f);c.drawOval(rect,p);c.drawCircle(8f,7f,1f,p);c.drawCircle(15f,7f,1f,p);c.drawCircle(18f,13f,1f,p);c.drawCircle(7f,14f,1f,p);c.drawCircle(12f,18f,2f,p) }
            ConsoleGlyph.NETWORK -> { c.drawCircle(12f,5f,3f,p);c.drawRect(1f,17f,7f,23f,p);c.drawRect(17f,17f,23f,23f,p);c.drawLine(12f,8f,12f,13f,p);c.drawLine(4f,13f,20f,13f,p);c.drawLine(4f,13f,4f,17f,p);c.drawLine(20f,13f,20f,17f,p) }
            ConsoleGlyph.CONTROLLER -> { path.moveTo(6f,5f);path.lineTo(18f,5f);path.cubicTo(23f,7f,25f,21f,20f,20f);path.lineTo(16f,16f);path.lineTo(8f,16f);path.cubicTo(1f,24f,0f,18f,2f,11f);path.quadTo(3f,5f,6f,5f);c.drawPath(path,p);c.drawLine(5f,9f,5f,14f,p);c.drawLine(3f,11.5f,7f,11.5f,p);c.drawCircle(18f,10f,1f,p);c.drawCircle(20f,13f,1f,p) }
            ConsoleGlyph.CLOUD_CONTROLLER_OFF -> {
                path.moveTo(21f,9f);path.quadTo(19f,3.5f,16f,4f);path.lineTo(8f,4f)
                path.quadTo(4f,3.5f,2.5f,8f);path.quadTo(-.5f,18f,3f,18f);path.lineTo(8f,13f)
                path.lineTo(11f,13f);c.drawPath(path,p);c.drawCircle(11f,8f,.7f,p)
                c.drawCircle(17.5f,16.5f,5f,p);c.drawLine(14f,20f,21f,13f,p)
            }
            ConsoleGlyph.TOUCH -> {
                c.drawArc(4f,1.5f,15f,12.5f,190f,160f,false,p)
                path.moveTo(8f,15f);path.lineTo(8f,7f);path.quadTo(8f,4f,10f,4f);path.quadTo(12f,4f,12f,7f)
                path.lineTo(12f,11f);path.lineTo(18f,12f);path.quadTo(21f,13f,20f,17f)
                path.lineTo(19f,22f);path.lineTo(10f,22f);path.lineTo(5f,16f);path.quadTo(4f,12f,8f,15f);path.close()
                c.drawPath(path,p)
            }
            ConsoleGlyph.SLIDERS -> {
                c.drawLine(5f,3f,5f,21f,p);c.drawLine(12f,3f,12f,21f,p);c.drawLine(19f,3f,19f,21f,p)
                c.drawLine(2f,9f,8f,9f,p);c.drawLine(9f,15f,15f,15f,p);c.drawLine(16f,7f,22f,7f,p)
            }
            ConsoleGlyph.LANGUAGE -> {
                c.drawCircle(12f,12f,9.5f,p);c.drawOval(7.5f,2.5f,16.5f,21.5f,p);c.drawLine(2.5f,12f,21.5f,12f,p)
            }
            ConsoleGlyph.LOCATION -> {
                path.moveTo(12f,22f);path.cubicTo(8f,17f,4f,13f,4f,9.5f);path.cubicTo(4f,0f,20f,0f,20f,9.5f)
                path.cubicTo(20f,13f,16f,17f,12f,22f);path.close();c.drawPath(path,p);c.drawCircle(12f,9f,2.5f,p)
            }
            ConsoleGlyph.SPEED -> {
                c.drawArc(2.5f,5f,21.5f,24f,180f,180f,false,p);c.drawLine(12f,14f,17f,9f,p)
                c.drawCircle(12f,14f,1f,p);c.drawLine(4f,19f,20f,19f,p)
            }
            ConsoleGlyph.REFRESH -> {
                c.drawArc(3f,3f,21f,21f,-145f,285f,false,p)
                path.moveTo(21f,3f);path.lineTo(21f,9f);path.lineTo(15f,9f);c.drawPath(path,p)
            }
            ConsoleGlyph.KEYBOARD -> {
                rect.set(1.5f,5f,22.5f,19f);c.drawRoundRect(rect,2f,2f,p)
                for(column in 5..19 step 3) { c.drawPoint(column.toFloat(),9f,p);c.drawPoint(column.toFloat(),12f,p) }
                c.drawLine(8f,15.5f,16f,15.5f,p)
            }
            ConsoleGlyph.MICROPHONE -> {
                rect.set(9f,2f,15f,15f);c.drawRoundRect(rect,3f,3f,p)
                c.drawArc(5.5f,6f,18.5f,19f,0f,180f,false,p);c.drawLine(12f,19f,12f,22f,p);c.drawLine(8f,22f,16f,22f,p)
            }
            ConsoleGlyph.VIDEO -> {
                rect.set(2f,4f,22f,20f);c.drawRoundRect(rect,2f,2f,p)
                path.moveTo(10f,8f);path.lineTo(16f,12f);path.lineTo(10f,16f);path.close();c.drawPath(path,p)
            }
            ConsoleGlyph.GYROSCOPE -> {
                c.drawCircle(12f,12f,9.5f,p)
                val tilt=c.save();c.rotate(-35f,12f,12f)
                c.drawOval(7.5f,2.5f,16.5f,21.5f,p);c.restoreToCount(tilt)
                c.drawCircle(12f,12f,2f,p)
            }
            ConsoleGlyph.AUDIO -> { path.moveTo(2f,9f);path.lineTo(6f,9f);path.lineTo(12f,4f);path.lineTo(12f,20f);path.lineTo(6f,15f);path.lineTo(2f,15f);path.close();c.drawPath(path,p);rect.set(10f,3f,23f,21f);c.drawArc(rect,-60f,120f,false,p);rect.set(12f,7f,19f,17f);c.drawArc(rect,-60f,120f,false,p) }
            ConsoleGlyph.DIAGNOSTICS -> { c.drawRect(2f,2f,22f,22f,p);path.moveTo(3f,13f);path.lineTo(7f,13f);path.lineTo(10f,7f);path.lineTo(14f,18f);path.lineTo(17f,11f);path.lineTo(21f,11f);c.drawPath(path,p) }
            ConsoleGlyph.ACCOUNT -> { c.drawCircle(12f,7f,4f,p);rect.set(4f,13f,20f,25f);c.drawArc(rect,180f,180f,false,p);c.drawLine(4f,19f,4f,22f,p);c.drawLine(20f,19f,20f,22f,p) }
        }
        p.style=Paint.Style.FILL;c.restoreToCount(save)
    }
}

/** Reuses already-decoded catalog bitmaps; the dashboard tiles do not fetch a second set of artwork. */
internal class SeriesShortcutBackground(private val kind: Int): Drawable() {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val icons=ConsoleIcons()
    private val dst=RectF()
    private val src=Rect()
    private val clip=Path()
    private var shade: Shader?=null
    private var pictures: List<Bitmap> = emptyList()
    private var focused=false
    fun mosaic(values: List<Drawable>) {
        val next=values.filterIsInstance<BitmapDrawable>().map { it.bitmap }.take(4)
        if(next==pictures) return
        pictures=next;invalidateSelf()
    }
    fun clear() { pictures=emptyList();invalidateSelf() }
    override fun isStateful()=true
    override fun onStateChange(state: IntArray): Boolean {
        val next=android.R.attr.state_focused in state || android.R.attr.state_pressed in state
        if(next==focused) return false
        focused=next;invalidateSelf();return true
    }
    override fun onBoundsChange(b: Rect) {
        clip.reset();dst.set(b);dst.inset(3f,3f);clip.addRoundRect(dst,6f,6f,Path.Direction.CW)
        shade=LinearGradient(0f,0f,b.width().toFloat(),b.height().toFloat(),intArrayOf(0x50000000,0xdc000000.toInt()),null,Shader.TileMode.CLAMP)
    }
    override fun draw(c: Canvas) {
        val save=c.save();c.clipPath(clip);paint.style=Paint.Style.FILL;paint.shader=null;paint.alpha=255
        paint.color=when(kind) { 1 -> 0xff0c5717.toInt();2 -> 0xff193d4b.toInt();else -> 0xff17212a.toInt() };c.drawRect(bounds,paint)
        if(kind==0 && pictures.isNotEmpty()) {
            val width=bounds.width().toFloat()/pictures.size
            pictures.forEachIndexed { i,b ->
                dst.set(bounds.left+i*width,bounds.top.toFloat(),bounds.left+(i+1)*width,bounds.bottom.toFloat())
                val sourceWidth=(b.height*width/bounds.height()).toInt().coerceIn(1,b.width)
                src.set((b.width-sourceWidth)/2,0,(b.width+sourceWidth)/2,b.height)
                c.drawBitmap(b,src,dst,paint)
            }
        }
        paint.shader=shade;c.drawRect(bounds,paint);paint.shader=null
        val size=(bounds.height()*.31f).coerceAtMost(38f)
        icons.draw(c,when(kind) { 0 -> ConsoleGlyph.LIBRARY;1 -> ConsoleGlyph.GAME_PASS;2 -> ConsoleGlyph.PURCHASED;else -> ConsoleGlyph.SETTINGS },bounds.left+16f,bounds.top+13f,size)
        c.restoreToCount(save)
        if(focused) { dst.set(bounds);dst.inset(2.5f,2.5f);paint.style=Paint.Style.STROKE;paint.color=Color.WHITE;paint.strokeWidth=3f;c.drawRoundRect(dst,7f,7f,paint);paint.style=Paint.Style.FILL }
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
}
