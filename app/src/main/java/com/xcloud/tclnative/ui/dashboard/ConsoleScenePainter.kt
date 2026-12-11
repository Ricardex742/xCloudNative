package com.xcloud.tclnative.ui.dashboard

import android.graphics.*
import com.xcloud.tclnative.settings.ConsoleScene
import com.xcloud.tclnative.settings.RecreatedXboxBackgrounds
import kotlin.math.sin

/** Procedural console-inspired artwork. Geometry/shaders are cached; drawing allocates no assets. */
internal class ConsoleScenePainter {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val paths=Array(4) { Path() }
    private val tile=RectF()
    private var scene=ConsoleScene.NONE
    private var scale=1f
    private var height=562.5f
    private var glow: Shader?=null
    private var silver: Shader?=null
    private var orb: Shader?=null
    private var blueWave: Shader?=null
    private val cross=Path()
    private val era=Xbox360EraArt()
    private val original by lazy { RecreatedWallpaperArt(RecreatedXboxBackgrounds.entries.first { it.family==com.xcloud.tclnative.settings.RecreationFamily.CORE }).apply { anchorX=.26f } }
    var lowDetail=false

    fun configure(palette: UiPalette,width: Int,height: Int) {
        scene=palette.theme.scene
        if(width<=0 || height<=0 || scene==ConsoleScene.NONE || scene==ConsoleScene.XBOX_CLOUD) return
        scale=width/1000f;this.height=height/scale
        val h=this.height
        blueWave=LinearGradient(0f,h*.42f,0f,h,intArrayOf(if(palette.theme.night) 0x1a5dc9ff else 0x2c68d5ff,0x0057cfff),null,Shader.TileMode.CLAMP)
        era.configure(scene,h)
        val glowInk=when(scene) { ConsoleScene.PS4 -> 0x003d78cf;ConsoleScene.PS5 -> 0x00c6b8a2;else -> palette.theme.accent and 0x00ffffff }
        glow=RadialGradient(0f,0f,330f,intArrayOf(glowInk or if(scene.playStation) 0x22000000 else 0x55000000,
            glowInk or if(scene.playStation) 0x0a000000 else 0x16000000,Color.TRANSPARENT),floatArrayOf(0f,.4f,1f),Shader.TileMode.CLAMP)
        silver=LinearGradient(0f,0f,500f,h,intArrayOf(0x0addede8,0x426e8d70,0x06ffffff),null,Shader.TileMode.CLAMP)
        orb=RadialGradient(-35f,-40f,188f,intArrayOf(0xffd9ff53.toInt(),0xff76ba0c.toInt(),0xff163e00.toInt()),floatArrayOf(0f,.48f,1f),Shader.TileMode.CLAMP)
        cross.reset();cross.moveTo(-105f,-107f);cross.cubicTo(-38f,-89f,-28f,-45f,0f,-19f)
        cross.cubicTo(28f,-45f,38f,-89f,105f,-107f);cross.lineTo(22f,10f)
        cross.lineTo(111f,108f);cross.cubicTo(45f,88f,25f,56f,0f,30f)
        cross.cubicTo(-25f,56f,-45f,88f,-111f,108f);cross.lineTo(-22f,10f);cross.close()
        paths.forEach { it.reset() }
        when(scene) {
            ConsoleScene.PS4 -> repeat(2) { i ->
                val offset=i*h*.12f
                paths[i].apply {
                    moveTo(-130f,h*1.0f+offset)
                    cubicTo(170f,h*.68f+offset,450f,h*.52f+offset,710f,h*.43f+offset)
                    cubicTo(900f,h*.36f+offset,1080f,h*.33f+offset,1180f,h*.28f+offset)
                    lineTo(1180f,h+180f);lineTo(-130f,h+180f);close()
                }
                paths[i+2].set(paths[i])
            }
            ConsoleScene.PS5 -> repeat(4) { i ->
                val y=h*.52f+i*13f
                paths[i].apply {
                    moveTo(-100f,y+85f);cubicTo(180f,y-120f,530f,y+160f,1100f,y-95f)
                    lineTo(1100f,y-61f);cubicTo(550f,y+200f,170f,y-92f,-100f,y+108f);close()
                }
            }
            ConsoleScene.XBOX_360 -> repeat(4) { i ->
                val x=120f+i*140f
                paths[i].apply {
                    moveTo(x,-80f);cubicTo(x+420f,h*.2f,x-300f,h*.76f,x+180f,h+80f)
                    lineTo(x+350f,h+80f);cubicTo(x-170f,h*.7f,x+560f,h*.25f,x+180f,-80f);close()
                }
            }
            ConsoleScene.XBOX_SERIES -> repeat(4) { i ->
                val x=160f+i*150f
                paths[i].apply {
                    moveTo(x-270f,h+100f);cubicTo(x-350f,h*.15f,x+210f,h*.4f,x+470f,-90f)
                    lineTo(x+640f,-90f);cubicTo(x+240f,h*.72f,x-190f,h*.2f,x-130f,h+100f);close()
                }
            }
            else -> Unit
        }
    }

    /** phase is a wrapping 0..1 cycle, independent of stream frames. */
    fun draw(canvas: Canvas,phase: Float) {
        if(scene==ConsoleScene.NONE || scene==ConsoleScene.XBOX_CLOUD) return
        val wave=sin(phase*2f*Math.PI).toFloat()
        val other=sin(phase*2f*Math.PI+1.5f).toFloat()
        val saved=canvas.save();canvas.scale(scale,scale)
        if(scene==ConsoleScene.XBOX_ORIGINAL) {
            original.setBounds(0,0,1000,height.toInt());original.phase=phase;original.lowDetail=lowDetail;original.draw(canvas)
            canvas.restoreToCount(saved);return
        }
        paint.style=Paint.Style.FILL;paint.shader=null;paint.alpha=255
        when(scene) {
            ConsoleScene.PS4 -> {
                canvas.translate(wave*22f,other*12f)
                repeat(2) { i ->
                    paint.shader=blueWave;canvas.drawPath(paths[i],paint);paint.shader=null
                    paint.style=Paint.Style.STROKE;paint.strokeWidth=.8f;paint.color=0x2295eaff;canvas.drawPath(paths[i+2],paint);paint.style=Paint.Style.FILL
                }
                drawGlow(canvas,760f+wave*35f,height*.58f)
            }
            ConsoleScene.PS5 -> {
                drawGlow(canvas,190f+wave*30f,height*.12f)
                canvas.translate(wave*9f,other*7f)
                paint.style=Paint.Style.STROKE;paint.strokeWidth=.65f
                repeat(3) { i -> paint.color=0x126f86a1;canvas.drawPath(paths[i],paint) }
                paint.style=Paint.Style.FILL
                repeat(if(lowDetail) 18 else 38) { i ->
                    paint.color=if(i%3==0) 0x45c6b486 else 0x25c5d3e2
                    canvas.drawCircle((i*173f+47f)%1000f,(i*97f+11f)%height,if(i%4==0) 1.5f else .7f,paint)
                }
            }
            ConsoleScene.XBOX_360_NXE,ConsoleScene.XBOX_360_METRO -> era.draw(canvas,phase)
            ConsoleScene.XBOX_360 -> {
                canvas.translate(wave*23f,other*9f)
                paint.shader=silver
                repeat(4) { canvas.drawPath(paths[it],paint) }
                paint.shader=null;paint.style=Paint.Style.STROKE;paint.strokeWidth=1.1f
                paint.color=0x4bdbefce
                repeat(4) { canvas.drawPath(paths[it],paint) }
            }
            ConsoleScene.XBOX_ONE -> {
                canvas.translate(wave*32f,other*17f)
                repeat(4) { row -> repeat(5) { col ->
                    val x=38f+col*207f;val y=15f+row*(height/3f)
                    tile.set(x,y,x+188f,y+height/3f-18f)
                    paint.color=if((row+col)%3==0) 0x483d9f48 else 0x2732733d
                    canvas.drawRoundRect(tile,3f,3f,paint)
                } }
                drawGlow(canvas,700f+wave*180f,height*.4f)
            }
            ConsoleScene.XBOX_SERIES -> {
                canvas.translate(wave*27f,other*13f)
                repeat(4) { i ->
                    paint.color=if(i%2==0) 0x26366c66 else 0x26347b59
                    canvas.drawPath(paths[i],paint)
                    paint.style=Paint.Style.STROKE;paint.strokeWidth=1.3f;paint.color=0x344eaa91
                    canvas.drawPath(paths[i],paint);paint.style=Paint.Style.FILL
                }
            }
            ConsoleScene.XBOX_ORIGINAL -> {
                // A native vector reactor and wireframe sphere, with no software blur or video asset.
                val x=260f;val y=height*.48f
                paint.color=0x203e6d12;paint.strokeWidth=.7f
                repeat(8) { i ->
                    val py=height*(i+1)/9f;canvas.drawLine(0f,py,1000f,py-60f,paint)
                    canvas.drawLine(i*145f,0f,i*145f+60f,height,paint)
                }
                drawGlow(canvas,x,y)
                val core=canvas.save();canvas.translate(x,y);val breathe=(1f+wave*.04f)*minOf(1f,height/562.5f);canvas.scale(breathe,breathe)
                canvas.rotate(other*9f)
                paint.shader=orb;canvas.drawCircle(0f,0f,150f,paint);paint.shader=null
                paint.style=Paint.Style.STROKE;paint.strokeWidth=1.5f;paint.color=0x8dcbff72.toInt()
                repeat(3) { i ->
                    val r=40f+i*40f;tile.set(-150f,-r,150f,r);canvas.drawOval(tile,paint)
                    tile.set(-r,-150f,r,150f);canvas.drawOval(tile,paint)
                }
                paint.strokeWidth=4f;paint.color=0x8869a81d.toInt();canvas.drawCircle(0f,0f,163f+wave*3f,paint)
                paint.style=Paint.Style.FILL;paint.color=0xb82d6300.toInt();canvas.drawPath(cross,paint)
                paint.style=Paint.Style.STROKE;paint.strokeWidth=1.5f;paint.color=0xaae1ff86.toInt();canvas.drawPath(cross,paint)
                paint.style=Paint.Style.FILL;canvas.restoreToCount(core)
            }
            ConsoleScene.XBOX_CLOUD, ConsoleScene.NONE -> Unit
        }
        paint.shader=null;paint.style=Paint.Style.FILL;paint.alpha=255
        canvas.restoreToCount(saved)
    }
    private fun drawGlow(canvas: Canvas,x: Float,y: Float) {
        val saved=canvas.save();canvas.translate(x,y)
        paint.alpha=255;paint.shader=glow;canvas.drawCircle(0f,0f,330f,paint);paint.shader=null
        canvas.restoreToCount(saved)
    }
}
