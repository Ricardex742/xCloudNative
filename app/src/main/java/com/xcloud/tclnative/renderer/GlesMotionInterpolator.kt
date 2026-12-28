package com.xcloud.tclnative.renderer

import android.content.Context
import android.graphics.Matrix
import android.opengl.EGL14
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Handler
import org.webrtc.*
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.roundToInt

/** Bounds only interpolation textures, in landscape or portrait, without upscaling small inputs. */
internal enum class MotionQuality(private val maxSide: Int, private val maxShortSide: Int, val flow: VideoViewport) {
    FULL(Int.MAX_VALUE, Int.MAX_VALUE, VideoViewport(64, 36)),
    HD(1280, 720, VideoViewport(48, 27)),
    COMPACT(960, 540, VideoViewport(32, 18));

    fun workingSize(width: Int, height: Int): VideoViewport {
        val scale = minOf(1.0, maxSide.toDouble() / maxOf(width, height), maxShortSide.toDouble() / minOf(width, height))
        return VideoViewport((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }
}

/** One descriptor belongs to exactly one private RGB copy. Commit swaps both together. */
internal class MotionGuide {
    private var valid = false
    private var target: GlTextureFrameBuffer? = null

    fun invalidate() { valid = false }

    inline fun ensure(draw: () -> Unit) {
        if (valid) return
        draw()
        valid = true
    }

    fun texture(pass: LabGlPass, input: GlTextureFrameBuffer, width: Int, height: Int, grid: VideoViewport): Int {
        val buffer = target ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also { target = it }
        ensure {
            buffer.setSize(side(input.width, 64), side(input.height, 48))
            pass.draw(buffer, width, height, input.textureId, grid = grid)
        }
        return buffer.textureId
    }

    fun release() {
        invalidate()
        target?.release()
        target = null
    }

    companion object {
        // Keep enough samples for the search stencil on very small inputs.
        fun side(pixels: Int, minimum: Int) = (pixels / 4).coerceAtLeast(minimum).coerceAtMost(pixels)
    }
}

/**
 * The 30 fps GPU mask is authoritative for every pair. Normally queue synthesis before the
 * one-pixel read. After sustained rejections, read first to avoid rendering a discarded image.
 * The first moving pair is still synthesized, using that same mask and the existing deadline.
 */
internal class NativeSceneGate {
    private var rejected = 0
    var avoided = 0L
        private set

    fun reset() { rejected = 0 }

    inline fun evaluate(read: () -> Boolean, draw: () -> Unit) = evaluate(false, read, draw)

    inline fun evaluate(queued: Boolean, read: () -> Boolean, draw: () -> Unit): Boolean {
        // With an EGL handoff we can read the mask without draining the later
        // flow and warp work. A rejected pair never needs those passes.
        val early = queued || rejected >= 8
        if (!early) draw()
        if (read()) {
            rejected = 0
            if (early) draw()
            return true
        }
        if (early) avoided++ else rejected++
        return false
    }
}

/** Original GLES implementation. Source pixels stay on GPU except a fixed 32x18 luma signature. */
internal class GlesMotionInterpolator(context: Context,shared: EglBase.Context,private val handler: Handler,
    private var protection: Int, useFence: Boolean = false, highRate: Boolean = false,
    private val adaptive: Boolean = false, private val exchange: MotionTextureExchange? = null): MotionInterpolationBackend, NativeThirtyMotionBackend {
    private var egl: EglBase?=null
    private val frameDrawer=VideoFrameDrawer()
    private val copy=GlRectDrawer()
    private val yuv=YuvConverter()
    private var previous: GlTextureFrameBuffer?=null
    private var current: GlTextureFrameBuffer?=null
    private var signature: GlTextureFrameBuffer?=null
    private var previousSignature: GlTextureFrameBuffer? = null
    private var motionGate: GlTextureFrameBuffer? = null
    private var sceneCheck: LabGlPass? = null
    private val sceneGate = NativeSceneGate()
    private var texturesTrimmed = false
    private var gpuCadence = false
    private var pendingSourceRead = false
    private var previousGuide = MotionGuide()
    private var currentGuide = MotionGuide()
    private var seed: GlTextureFrameBuffer? = null
    private var refined: GlTextureFrameBuffer? = null
    private var field: GlTextureFrameBuffer? = null
    private var guidePass: LabGlPass? = null
    private var seedPass: LabGlPass? = null
    private var refinePass: LabGlPass? = null
    private var consensusPass: LabGlPass? = null
    private var midpoint: LabGlPass?=null
    private var thumbnail: LabGlPass?=null
    // The GPU-only 30 fps gate samples two full luma grids. CPU cadence
    // detection uses a single packed target, including 30 fps in a 60 fps stream.
    private var nativeThumbnail: LabGlPass?=null
    private var nativeMidpoint: LabGlPass?=null
    private val assets=context.applicationContext
    private var copyTimer: LabGpuTimer?=null
    private var flowTimer: LabGpuTimer?=null
    private var fenceEnabled = useFence
    private var fenceTimeouts = 0L
    private var fenceFallback = false
    private val displayPath = adaptive && highRate
    private val displayPrefix = if (displayPath) "#define FG_DISPLAY_LIMIT 1\n" else ""
    // fg-signature.frag writes four consecutive luma samples per RGBA pixel.
    private val luma = ByteArray(32 * 18)
    private val pixels = ByteBuffer.allocateDirect(luma.size)
    private val gatePixel = ByteBuffer.allocateDirect(4)
    private var width=0;private var height=0;private var rotation=0
    private val maximumQuality = if (highRate) MotionQuality.HD else MotionQuality.FULL
    private var quality = maximumQuality
    private var workingSize = VideoViewport(0, 0)
    private var valid=false;private var closing=false;private var released=false
    private var closeCallback: (() -> Unit)?=null
    private data class Slot(var target: GlTextureFrameBuffer?=null,var busy: Boolean=false)
    private val slots=Array(2){Slot()}
    private var staged: Slot? = null
    private var fastSearch = false
    private var thermalSearch = false
    private var sizedQuality: MotionQuality? = null
    override fun setThermalSearchLimit(limited: Boolean) { thermalSearch = limited }
    override fun reducedSearchActive() = fastSearch || thermalSearch
    init {
        val created=EglBase.create(shared,EglBase.configBuilder().setOpenGlesVersion(3).setSupportsPixelBuffer(true).createConfigAttributes())
        try {
            created.createDummyPbufferSurface();created.makeCurrent();egl=created
            copyTimer=LabGpuTimer();flowTimer=LabGpuTimer()
        }catch(error: Exception){runCatching {created.release()};throw error}
    }
    override fun prepare(frame: VideoFrame) = prepare(frame, false)
    override fun prepareExpectedPair(frame: VideoFrame) = prepare(frame, true)

    private fun prepare(frame: VideoFrame, expectedPair: Boolean): ByteArray {
        gpuCadence = false
        sceneGate.reset()
        prepareTextures(frame)
        // Queue the expected midpoint before the synchronous signature read. The GPU can
        // continue through flow and warp while the CPU checks the latest 32x18 thumbnail.
        // A speculative texture stays private until interpolate() verifies the handoff.
        // With a GPU handoff, read the source signature first. A readback after drawing the
        // midpoint can force the driver to drain the entire queue, defeating the fence.
        if (expectedPair && adaptive && valid && exchange?.available != true) {
            staged = slots.firstOrNull { !it.busy }?.also { drawMidpoint(it, 0) }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, signature!!.frameBufferId)
        }
        pixels.clear()
        GLES20.glReadPixels(0, 0, 8, 18, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        pendingSourceRead = false
        pixels.rewind()
        pixels.get(luma)
        GlUtil.checkNoGLES2Error("motion signature readback")
        return luma
    }

    override fun prepareNativeThirty(frame: VideoFrame): Boolean {
        gpuCadence = true
        prepareTextures(frame)
        return valid
    }

    private fun prepareTextures(frame: VideoFrame) {
        check(!closing)
        texturesTrimmed = false
        val w=frame.rotatedWidth;val h=frame.rotatedHeight
        require(w>0&&h>0&&w<=4096&&h<=4096&&w.toLong()*h<=2_500_000L){"frame generation requires at most 2.5 MP"}
        if (sizedQuality != quality || width != w || height != h || rotation != frame.rotation) {
            reset()
            width=w; height=h; rotation=frame.rotation
            val size = quality.workingSize(w,h)
            if(previous==null)previous=GlTextureFrameBuffer(GLES20.GL_RGBA)
            if(current==null)current=GlTextureFrameBuffer(GLES20.GL_RGBA)
            previous!!.setSize(size.width, size.height)
            current!!.setSize(size.width, size.height)
            workingSize=size
            sizedQuality=quality
        }
        val size=workingSize
        val grid = signature ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also { signature = it }
        val columns = if (gpuCadence) 32 else 8
        // Keep a previously expanded target when returning to CPU detection. Only the
        // first eight columns are written and read. A new native pair overwrites all 32.
        if (grid.width < columns) grid.setSize(columns, 18)
        val signaturePass = if (gpuCadence) {
            if (previousSignature == null) {
                previousSignature = GlTextureFrameBuffer(GLES20.GL_RGBA)
                previousSignature!!.setSize(32, 18)
            }
            nativeThumbnail ?: LabGlPass(assets,"fg-signature.frag").also { nativeThumbnail=it }
        } else thumbnail ?: LabGlPass(assets,"fg-signature.frag","#define FG_DISPLAY_LIMIT 1\n")
            .also { thumbnail=it }
        copyTimer?.begin()
        try {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,current!!.frameBufferId)
            currentGuide.invalidate()
            pendingSourceRead = true
            frameDrawer.drawFrame(frame, copy, null, 0, 0, size.width, size.height)
            signaturePass.draw(grid, size.width, size.height, source = current!!.textureId, viewportWidth = columns)
        }finally{copyTimer?.end()}
    }
    override fun interpolate(timestampNs: Long): MotionFrameResult {
        if (!valid || closing) return MotionFrameResult.Unavailable
        val slot = staged ?: slots.firstOrNull { !it.busy } ?: return MotionFrameResult.Unavailable
        var needsHandoff = true
        if (gpuCadence) {
            val mask = drawSceneMask()
            val handoff = exchange?.available == true
            val moving = sceneGate.evaluate(handoff,
                read = {
                    // The mask depends on the thumbnail and hence the decoder
                    // copy. A successful CPU read is a barrier for that copy.
                    if (pendingSourceRead && !handoff) {
                        if (!producerReady()) return MotionFrameResult.Unavailable
                        pendingSourceRead = false
                    }
                    sceneHasMotion(mask).also { pendingSourceRead = false }
                },
                draw = {
                    drawMidpoint(slot, if (handoff) 0 else mask.textureId)
                    if (!handoff) {
                        if (!producerReady()) return MotionFrameResult.Unavailable
                        pendingSourceRead = false
                    }
                })
            if (!moving) return MotionFrameResult.PreserveOriginal
            needsHandoff = handoff
        } else if (staged == null) drawMidpoint(slot, 0)
        val queued = needsHandoff && !pendingSourceRead && exchange?.publish(slot.target!!.textureId) == true
        if (needsHandoff && !queued) {
            if (!producerReady()) return MotionFrameResult.Unavailable
            pendingSourceRead = false
        }
        val (workWidth, workHeight) = workingSize
        val id = slot.target!!.textureId
        slot.busy=true
        val buffer=TextureBufferImpl(workWidth,workHeight,VideoFrame.TextureBuffer.Type.RGB,slot.target!!.textureId,
            Matrix(),handler,yuv){
            // A rendered buffer is released on the renderer's current EGL context.
            // A dropped, never-drawn pending frame may be released without a context.
            if (!queued && EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) GLES20.glFinish()
            handler.post {
                if (queued && exchange?.recycle(id) == false) {
                    // No proven return barrier. Delete rather than writing through a pending read.
                    slot.target?.release()
                    slot.target = null
                }
                slot.busy = false
                // A failed deferred delete must not terminate the GL thread before final close.
                if (texturesTrimmed) runCatching { slot.releaseIdle() }
                finishClose()
            }
        }
        // Scale the texture view at presentation, keeping the track's dimensions and Surface stable.
        val frame = if (workWidth == width && workHeight == height) VideoFrame(buffer, 0, timestampNs) else try {
            VideoFrame(buffer.cropAndScale(0, 0, workWidth, workHeight, width, height), 0, timestampNs)
        } finally {
            buffer.release()
        }
        return MotionFrameResult.Generated(frame)
    }

    private fun drawSceneMask(): GlTextureFrameBuffer {
        val gate = motionGate ?: GlTextureFrameBuffer(GLES20.GL_RGBA).apply { setSize(1, 1) }.also { motionGate = it }
        val pass = sceneCheck ?: LabGlPass(assets, "fg-motion-gate.frag").also { sceneCheck = it }
        pass.draw(gate, width, height, signature!!.textureId, previousSignature!!.textureId)
        return gate
    }

    private fun drawMidpoint(slot: Slot, sceneMask: Int) {
        if(slot.target==null)slot.target=GlTextureFrameBuffer(GLES20.GL_RGBA)
        val (workWidth, workHeight) = workingSize
        slot.target!!.setSize(workWidth, workHeight)
        val grid = quality.flow
        val coarse = seed ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also { seed = it }
        val fine = refined ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also { refined = it }
        val vectors = field ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also { field = it }
        coarse.setSize(grid.width, grid.height)
        fine.setSize(grid.width * 2, grid.height * 2)
        vectors.setSize(fine.width, fine.height)
        val pack = guidePass ?: LabGlPass(assets, "fg-guide.frag").also { guidePass = it }
        val search = seedPass ?: LabGlPass(assets, "fg-seed.frag").also { seedPass = it }
        val refine = refinePass ?: LabGlPass(assets, "fg-refine.frag").also { refinePass = it }
        val stabilize = consensusPass ?: LabGlPass(assets, "fg-consensus.frag").also { consensusPass = it }
        val midpointPass = if (gpuCadence) {
            nativeMidpoint ?: LabGlPass(assets,"fg-interpolate.frag").also { nativeMidpoint=it }
        } else midpoint ?: LabGlPass(assets,"fg-interpolate.frag",displayPrefix).also { midpoint=it }
        flowTimer?.begin()
        try {
            // Lazy descriptors avoid extra work on originals that never enter a pair.
            // All intermediate reads are GPU-local, even for the first pair after a skip.
            val before = previousGuide.texture(pack, previous!!, width, height, grid)
            val now = currentGuide.texture(pack, current!!, width, height, grid)
            search.draw(coarse, width, height, now, before, mask = sceneMask,
                reducedSearch = fastSearch || thermalSearch)
            refine.draw(fine, width, height, now, before, coarse.textureId, mask = sceneMask, grid = grid)
            stabilize.draw(vectors, width, height, fine.textureId, grid = grid)
            midpointPass.draw(slot.target!!, width, height, current!!.textureId, previous!!.textureId,
                vectors.textureId, mask = sceneMask, protection = protection)
        }finally{flowTimer?.end()}
    }

    private fun sceneHasMotion(gate: GlTextureFrameBuffer): Boolean {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, gate.frameBufferId)
        gatePixel.clear()
        GLES20.glReadPixels(0, 0, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, gatePixel)
        GlUtil.checkNoGLES2Error("motion scene mask readback")
        return (gatePixel.get(0).toInt() and 255) >= 128
    }
    /** Publish shared texture only after producer GPU work completes. A timeout drops this synthetic frame. */
    private fun producerReady(): Boolean {
        if (fenceEnabled) {
            val fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            if (fence != 0L) {
                val result = try {
                    GLES30.glClientWaitSync(fence, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, 1_000_000L)
                } finally {
                    GLES30.glDeleteSync(fence)
                }
                val error = GLES20.glGetError()
                if (error == GLES20.GL_NO_ERROR) {
                    when (result) {
                        GLES30.GL_ALREADY_SIGNALED, GLES30.GL_CONDITION_SATISFIED -> return true
                        GLES30.GL_TIMEOUT_EXPIRED -> {
                            fenceTimeouts++
                            return false
                        }
                    }
                }
            } else GLES20.glGetError()
            fenceEnabled = false
            fenceFallback = true
        }
        GLES20.glFinish()
        GlUtil.checkNoGLES2Error("motion interpolation handoff")
        return true
    }
    private fun finishSourceRead() {
        // The decoder can reuse the source as soon as the Java frame is released. Normally
        // the synthesis handoff has already signaled; priming and dropped frames still need it.
        if (!pendingSourceRead) return
        GLES20.glFinish()
        pendingSourceRead = false
    }

    override fun commit() {
        staged = null
        finishSourceRead()
        val old = previous
        previous = current
        current = old
        val oldGuide = previousGuide
        previousGuide = currentGuide
        currentGuide = oldGuide
        if (gpuCadence) {
            val oldSignature = previousSignature
            previousSignature = signature
            signature = oldSignature
        }
        valid = true
    }
    override fun updateProtection(value: Int){protection=value}
    override fun reset() {
        valid = false
        staged = null
        previousGuide.invalidate()
        currentGuide.invalidate()
        sceneGate.reset()
    }

    private fun releaseMotionTextures() {
        previousGuide.release()
        currentGuide.release()
        seed?.release(); seed = null
        refined?.release(); refined = null
        field?.release(); field = null
    }

    private fun Slot.releaseIdle() {
        if (busy) return
        val idle = target ?: return
        target = null
        idle.release()
    }

    // GL thread, after reset. A busy slot is still leased by WebRTC and is retired only
    // after its existing handoff completes. Retain shaders and the selected quality tier.
    override fun trimIdleTextures() {
        if (closing || texturesTrimmed) return
        reset()
        finishSourceRead()
        texturesTrimmed = true
        sizedQuality = null
        previous?.release(); previous = null
        current?.release(); current = null
        releaseMotionTextures()
        slots.forEach { it.releaseIdle() }
    }

    override fun reduceWorkload(): Boolean {
        val smaller = MotionQuality.entries.getOrNull(quality.ordinal + 1)
        if (smaller != null) quality = smaller
        else if (adaptive && !fastSearch && !thermalSearch) {
            // At the texture floor, trim the search instead of shrinking the image further.
            fastSearch = true
        } else return false
        reset()
        return true
    }

    override fun restoreWorkload(): Boolean {
        if (closing) return false
        when {
            fastSearch -> fastSearch = false
            quality.ordinal > maximumQuality.ordinal -> quality = MotionQuality.entries[quality.ordinal - 1]
            else -> return false
        }
        // Busy output textures stay leased. The next free slot is resized at draw time.
        reset()
        return true
    }

    override fun diagnostics()=String.format(Locale.US,
        "GLES motion: %dx%d | internal=%dx%d (%s) | flow=%dx%d bidirectional fastSearch=%s thermalSearch=%s | pool=%d/2 | GPU copy/flow+warp=%s/%s ms | rejected before flow=%d | buffers <=48 MiB | signature=%s | GPU_HANDOFF/%s; timeout=%d",
        width,height,workingSize.width,workingSize.height,quality.name,quality.flow.width * 2,quality.flow.height * 2,fastSearch || thermalSearch,thermalSearch,slots.count {it.busy},copyTimer?.milliseconds()?.let {"%.2f".format(Locale.US,it)} ?: "n/a",
        flowTimer?.milliseconds()?.let {"%.2f".format(Locale.US,it)} ?: "n/a",sceneGate.avoided,
        if (gpuCadence) "32x18 on GPU, 1-pixel scene decision" else "packed 8x18 RGBA, 576 samples",
        when {
            exchange?.available == true -> "EGL_SERVER_WAIT"
            fenceEnabled -> "FENCE"
            fenceFallback || exchange != null -> "FINISH_FALLBACK"
            else -> "FINISH"
        }, fenceTimeouts)
    override fun close(released: () -> Unit){
        if(this.released){released();return}
        if(closing)return
        finishSourceRead()
        closing=true;valid=false;closeCallback=released;finishClose()
    }
    private fun finishClose(){
        if(!closing||released||slots.any {it.busy})return
        released=true
        runCatching {
            egl?.makeCurrent()
            listOf(previous,current,signature,previousSignature,motionGate).forEach {it?.release()}
            slots.forEach {it.target?.release();it.target=null}
            releaseMotionTextures()
            guidePass?.release();seedPass?.release();refinePass?.release();consensusPass?.release()
            nativeMidpoint?.release();nativeThumbnail?.release()
            midpoint?.release();thumbnail?.release();sceneCheck?.release();copy.release();frameDrawer.release();yuv.release()
            copyTimer?.release();flowTimer?.release()
        }
        runCatching {egl?.release()};egl=null
        closeCallback?.invoke();closeCallback=null
    }
}

/** Shader pass with stable sampler bindings. All assets are original xCloudNative GLES code. */
internal class LabGlPass(context: Context,asset: String, prefix: String = ""){
    private val shader = createShader(context, asset, prefix)

    private fun createShader(context: Context, asset: String, prefix: String): GlShader {
        val fragment = prefix + TreatmentShaderDrawer.asset(context, asset)
        val main = "void main(){gl_Position=vec4(pos,0.,1.);tc=pos*.5+.5;}"
        if (asset == "fg-interpolate.frag") {
            // This pass always writes a full-size, zero-origin private viewport.
            // Fall back to the normalized-coordinate shader on driver rejection.
            val version = "#version 300 es\n"
            try {
                return GlShader(version + "in vec2 pos;out vec2 tc;" + main, version + fragment)
            } catch (_: RuntimeException) {
                GLES20.glGetError()
            }
        }
        return GlShader("attribute vec2 pos;varying vec2 tc;" + main, fragment)
    }

    private val quad=GlUtil.createFloatBuffer(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f))
    private val position = shader.getAttribLocation("pos")
    private val samplerNames = arrayOf("source", "history_tex", "flow_forward", "scene_mask")
    private fun u(name: String) = runCatching { shader.getUniformLocation(name) }.getOrDefault(-1)
    private val gridLocation = u("grid")
    private var lastGrid: VideoViewport? = null
    private val sizeLocation = u("frame_size")
    private val protectionLocation = u("protection")
    private val gateLocation = u("gate_scene")
    private val searchLocation = u("reduced_search")
    private var lastReducedSearch = false // GLES initializes uniforms to zero at link time.
    // Each pass owns its program and retains uniform values across pairs.
    private var lastWidth = -1
    private var lastHeight = -1
    private var lastProtection = -1
    private var lastGate = -1
    init {
        // Each pass owns its program. Bind fixed sampler units once, including
        // the optional mask, so a pair needs no temporary maps or lookups.
        shader.useProgram()
        samplerNames.forEachIndexed { unit, name -> GLES20.glUniform1i(u(name), unit) }
    }
    private fun bind(unit: Int, texture: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
    }
    fun draw(target: GlTextureFrameBuffer, w: Int, h: Int, source: Int, history: Int = 0,
             forward: Int = 0, mask: Int = 0, protection: Int = 0,
             reducedSearch: Boolean = false, grid: VideoViewport? = null,
             viewportWidth: Int = target.width) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,target.frameBufferId)
        GLES20.glViewport(0,0,viewportWidth,target.height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        shader.useProgram()
        if (sizeLocation >= 0 && (lastWidth != w || lastHeight != h)) {
            GLES20.glUniform2f(sizeLocation,w.toFloat(),h.toFloat())
            lastWidth = w
            lastHeight = h
        }
        if (grid != null && lastGrid != grid) {
            GLES20.glUniform2f(gridLocation, grid.width.toFloat(), grid.height.toFloat())
            lastGrid = grid
        }
        if (protectionLocation >= 0 && lastProtection != protection) {
            GLES20.glUniform1i(protectionLocation,protection)
            lastProtection = protection
        }
        val gate = if (mask != 0) 1 else 0
        if (gateLocation >= 0 && lastGate != gate) {
            GLES20.glUniform1i(gateLocation,gate)
            lastGate = gate
        }
        if (searchLocation >= 0 && lastReducedSearch != reducedSearch) {
            GLES20.glUniform1i(searchLocation,if (reducedSearch) 1 else 0)
            lastReducedSearch = reducedSearch
        }
        bind(0, source)
        if (history != 0) bind(1, history)
        if (forward != 0) bind(2, forward)
        if (mask != 0) bind(3, mask)
        quad.position(0)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position,2,GLES20.GL_FLOAT,false,0,quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
        GlUtil.checkNoGLES2Error("image lab pass")
    }
    fun release(){shader.release()}
}

/** Non-blocking GPU timestamps only where EXT_disjoint_timer_query is advertised. */
internal class LabGpuTimer {
    private val ids=IntArray(2)
    private val pending=BooleanArray(2)
    private val disjoint = IntArray(1)
    private val result = IntArray(1)
    private var supported=GLES20.glGetString(GLES20.GL_EXTENSIONS)?.split(' ')?.contains("GL_EXT_disjoint_timer_query")==true
    private var active=-1
    private var untilSample=0
    private var latest: Double?=null
    init {if(supported){GLES30.glGenQueries(2,ids,0);if(GLES20.glGetError()!=GLES20.GL_NO_ERROR)supported=false}}
    fun begin(){
        if(!supported)return
        // These timestamps are only for diagnostics. Do not poll the driver on
        // every frame. The scheduler still times every preparation and deadline.
        if (untilSample > 0) { untilSample--; return }
        untilSample=15
        GLES20.glGetIntegerv(0x8FBB,disjoint,0)
        if(disjoint[0]!=0)latest=null
        repeat(2){i->
            if(pending[i]){
                GLES30.glGetQueryObjectuiv(ids[i],0x8867,result,0)
                if(result[0]!=0){
                    GLES30.glGetQueryObjectuiv(ids[i],0x8866,result,0)
                    if(disjoint[0]==0)latest=(result[0].toLong() and 0xffffffffL)/1e6
                    pending[i]=false
                }
            }
        }
        active=pending.indexOfFirst {!it}
        if(active>=0)GLES30.glBeginQuery(0x88BF,ids[active])
        if(GLES20.glGetError()!=GLES20.GL_NO_ERROR){supported=false;active=-1;latest=null}
    }
    fun end(){if(supported&&active>=0){GLES30.glEndQuery(0x88BF);pending[active]=true;active=-1}}
    fun milliseconds()=latest
    fun release(){if(ids.any {it!=0})GLES30.glDeleteQueries(2,ids,0)}
}
