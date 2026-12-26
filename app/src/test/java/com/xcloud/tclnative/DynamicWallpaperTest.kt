package com.xcloud.tclnative

import android.graphics.*
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.ui.dashboard.DynamicWallpaperArt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DynamicWallpaperTest {
    private val app get()=RuntimeEnvironment.getApplication()

    private fun config(type: Int=1): ByteArray {
        val b=ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0).putInt(0).putInt(2).putInt(1).putInt(100)
        b.putInt(0).putInt(type).putFloat(0f).putFloat(2f).putInt(0)
        val data=floatArrayOf(0f,0f,if(type==1) 960f else 0f,0f,480f,540f,0f,.5f,
            0f,0f,2f,2f,0f,0f,0f,0f,1f,1f,0f,0f)
        data.forEach { b.putFloat(it) }
        return b.array()
    }
    private fun solid(w: Int,h: Int,color: Int)=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun png(w: Int,h: Int,color: Int)=ByteArrayOutputStream().also {
        val b=solid(w,h,color)
        check(b.compress(Bitmap.CompressFormat.PNG,100,it))
        b.recycle()
    }.toByteArray()
    private fun archive(files: Map<String,ByteArray>)=ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { z ->
            files.forEach { (name,body) -> z.putNextEntry(ZipEntry(name));z.write(body);z.closeEntry() }
        }
    }.toByteArray().inputStream()

    @Test fun folderAndNestedZipDeduplicateAndRemovalCleansSavedReferences() {
        val store=SeriesPersonalizationStore(app)
        val files=mapOf("DynamicConfig" to config(),"DynamicBg.png" to png(1920,1080,Color.BLACK),
            "DynamicSubImg1.png" to png(160,160,Color.RED))
        val item=DynamicWallpaper.install(app) { batch ->
            batch.names["id"]="Test"
            files.forEach { (name,data) -> batch.copy("id",name,data.inputStream()) }
        }.single()
        val zip=archive(files.mapKeys { "collection/test /"+it.key })
        val second=DynamicWallpaper.install(app) { it.zip(zip,"test.zip") }.single()
        assertEquals(item.id,second.id)
        assertEquals(listOf(item),store.imported())
        assertNotNull(runBlocking { DynamicWallpaperArt.load(app,item,true) })
        store.select(item)
        assertTrue(store.toggleFavorite(item))
        store.configureShuffle(WallpaperShuffle.OPEN,WallpaperCategory.ALL,listOf(item,SeriesWallpaper.builtIns.last()))
        DynamicWallpaper.remove(app,item)
        assertFalse(DynamicWallpaper.folder(app,item.id).exists())
        assertTrue(store.imported().isEmpty())
        assertFalse(store.isFavorite(item.id))
        assertEquals(WallpaperShuffle.OFF,store.shuffle())
        assertEquals(SeriesWallpaper.builtIns.last(),store.selected())
    }

    @Test fun invalidAndIncompleteFilesCannotReplaceAnExistingSelection() {
        val store=SeriesPersonalizationStore(app)
        store.select(SeriesWallpaper.builtIns.last())
        assertThrows(IllegalArgumentException::class.java) { DynamicTimeline.parse(config(3)) }
        assertThrows(IllegalArgumentException::class.java) { DynamicTimeline.parse(config().copyOf(119)) }
        assertThrows(IllegalArgumentException::class.java) { DynamicWallpaper.folder(app,"local:../../") }
        for (files in listOf(mapOf("../DynamicConfig" to config()),mapOf("DynamicConfig" to config()),
            mapOf("a/DynamicConfig" to config(),"a/dynamicconfig" to config()),
            mapOf("DynamicConfig" to config(),"DynamicBg.png" to png(64,64,Color.RED)))) {
            assertTrue(runCatching { DynamicWallpaper.install(app) { it.zip(archive(files),"x.zip") } }.isFailure)
        }
        assertTrue(store.imported().isEmpty())
        assertEquals(SeriesWallpaper.builtIns.last(),store.selected())
    }

    @Test fun timelineMovesSpritesTilesAndFreezesWhenDisabled() {
        val sprite=solid(100,50,Color.RED)
        Canvas(sprite).drawRect(50f,0f,100f,50f,Paint().apply { color=Color.GREEN })
        val images=mapOf(0 to solid(192,108,Color.BLACK),1 to sprite)
        val screen=solid(192,108,Color.BLACK)
        val canvas=Canvas(screen)
        fun sample(type: Int,time: Float,x: Int,enabled: Boolean=true): Int {
            val art=DynamicWallpaperArt(DynamicTimeline.parse(config(type)),images)
            art.setBounds(0,0,192,108)
            art.phase=time;art.animationEnabled=enabled;art.draw(canvas)
            return screen.getPixel(x,20)
        }
        assertEquals(Color.RED,sample(1,0f,10))
        assertEquals(Color.BLACK,sample(1,.5f,10))
        assertEquals(Color.RED,sample(1,.5f,10,false))
        assertEquals(Color.RED,sample(4,0f,10))
        assertEquals(Color.GREEN,sample(4,.25f,10))
        assertEquals(Color.RED,sample(4,.5f,10))
        assertEquals(Color.RED,sample(6,0f,58))
        assertEquals(Color.GREEN,sample(6,0f,84))
    }

    @Test fun outerBandsFillWideAndNarrowDisplaysWithoutCroppingOrStretchingTheCenter() {
        val bg=solid(1920,1080,Color.BLUE)
        val c=Canvas(bg)
        val p=Paint().apply { color=Color.GREEN }
        c.drawRect(0f,0f,40f,1080f,p)
        c.drawRect(1880f,0f,1920f,1080f,p)
        p.color=Color.YELLOW
        c.drawRect(40f,0f,1880f,40f,p)
        c.drawRect(40f,1040f,1880f,1080f,p)
        val timeline=DynamicTimeline.parse(config())
        val layer=timeline.segments.single().data
        layer[0]=910f;layer[1]=490f;layer[4]=100f;layer[5]=100f
        layer[8]=500f;layer[9]=500f;layer[16]=2f;layer[17]=2f
        val art=DynamicWallpaperArt(timeline,mapOf(0 to bg,1 to solid(10,10,Color.RED)))
        for ((w,h) in listOf(2048 to 945,1920 to 1080,1440 to 1080,2400 to 1080,1080 to 1920)) {
            val screen=solid(w+6,h+6,Color.BLACK)
            art.setBounds(3,3,w+3,h+3)
            art.draw(Canvas(screen))
            val cx=w/2+3;val cy=h/2+3
            assertEquals(Color.BLACK,screen.getPixel(2,cy))
            assertEquals(Color.GREEN,screen.getPixel(4,cy))
            assertEquals(Color.GREEN,screen.getPixel(w+1,cy))
            assertEquals(Color.YELLOW,screen.getPixel(cx,4))
            assertEquals(Color.YELLOW,screen.getPixel(cx,h+1))
            val radius=(100*minOf(w/1920f,h/1080f)).toInt()
            for (sign in listOf(-1,1)) {
                assertEquals(Color.RED,screen.getPixel(cx+sign*(radius-2),cy))
                assertEquals(Color.RED,screen.getPixel(cx,cy+sign*(radius-2)))
                assertEquals(Color.BLUE,screen.getPixel(cx+sign*(radius+2),cy))
                assertEquals(Color.BLUE,screen.getPixel(cx,cy+sign*(radius+2)))
            }
            val row=IntArray(w)
            screen.getPixels(row,0,w,3,cy,w,1)
            assertFalse(row.contains(Color.BLACK))
            screen.recycle()
        }
    }
}
