package org.webrtc

import android.opengl.GLES20
import android.opengl.GLES30

/** One outstanding batch per EGL context. No waits, readbacks of image data or nested queries. */
internal class ImageGpuTimer(private val driver: Driver = GlDriver()) {
    enum class Stage { IMAGE, SCENE, RECONSTRUCTION, EASU, RCAS, COMPOSITE, GRADE_TABLE, TV_SCALE, TV_SCALE_1440 }
    enum class State { PENDING, UNSUPPORTED, ACTIVE, ERROR }
    interface Sink {
        fun result(atNs: Long, stage: Stage, durationNs: Long)
        fun completed(atNs: Long, totalNs: Long) {}
        fun rejected(atNs: Long)
    }
    interface Driver {
        fun supported(): Boolean
        fun create(ids: IntArray)
        fun delete(ids: IntArray)
        fun disjoint(): Boolean
        fun begin(id: Int)
        fun end()
        fun available(id: Int): Boolean
        fun result(id: Int): Long
        fun failed(): Boolean
    }

    private val ids = IntArray(8)
    private val stages = Array(ids.size) { Stage.IMAGE }
    private val times = LongArray(ids.size)
    private var sink: Sink? = null
    private var at = 0L
    private var size = 0
    private var active = false
    private var skip = 0
    var state = State.PENDING
        private set

    // A prime stride avoids always measuring the same phase of periodic rendering work.
    fun start(nowNs: Long, receiver: Sink) {
        if (state == State.UNSUPPORTED || state == State.ERROR) return
        if (skip > 0) { skip--; return }
        skip = 30
        try {
            if (state == State.PENDING) {
                if (!driver.supported()) { state = State.UNSUPPORTED; return }
                driver.create(ids)
                if (driver.failed() || ids.any { it == 0 }) { state = State.ERROR; return }
                state = State.ACTIVE
            }
            if (!collect()) return
            sink = receiver
            at = nowNs
            open(Stage.IMAGE)
        } catch (_: RuntimeException) { disable() }
    }

    private fun collect(): Boolean {
        val disjoint = driver.disjoint()
        if (driver.failed()) { disable(); return false }
        if (disjoint) {
            discard()
            // A disjoint invalidates the entire batch. Query names can be reused without waiting.
        }
        for (i in 0 until size) {
            val ready = driver.available(ids[i])
            if (driver.failed()) { disable(); return false }
            if (!ready) return false
        }
        for (i in 0 until size) times[i] = driver.result(ids[i])
        if (size > 0) {
            val invalid = driver.disjoint()
            if (driver.failed()) { disable(); return false }
            if (invalid || (0 until size).any { times[it] !in 0 until 0xffffffffL }) discard()
            else {
                // A single frame may contain two IMAGE intervals around SCENE.
                // Only offer the complete, non-overlapping batch for recovery.
                var total = 0L
                for (i in 0 until size) {
                    total += times[i]
                    sink?.result(at, stages[i], times[i])
                }
                sink?.completed(at, total)
                size = 0
                sink = null
            }
        }
        return true
    }

    private fun open(stage: Stage) {
        driver.begin(ids[size])
        if (driver.failed()) { disable(); return }
        stages[size++] = stage
        active = true
    }

    fun stage(stage: Stage) {
        if (!active || stages[size - 1] == stage) return
        end()
        if (state != State.ACTIVE) return
        if (size == ids.size) { discard(); return }
        try { open(stage) } catch (_: RuntimeException) { disable() }
    }

    fun end() {
        if (!active) return
        active = false
        try {
            driver.end()
            if (driver.failed()) disable()
        } catch (_: RuntimeException) { disable() }
    }

    private fun discard() {
        sink?.rejected(at)
        sink = null
        size = 0
    }

    private fun disable() {
        state = State.ERROR
        discard()
    }

    fun release() {
        end()
        discard()
        if (ids.any { it != 0 }) {
            try { driver.delete(ids) } catch (_: RuntimeException) { /* Lost EGL context. */ }
            ids.fill(0)
        }
        state = State.PENDING
        skip = 0
    }

    private class GlDriver : Driver {
        private val out = IntArray(1)
        override fun supported(): Boolean {
            if (GLES20.glGetString(GLES20.GL_VERSION)?.startsWith("OpenGL ES 3.") != true ||
                GLES20.glGetString(GLES20.GL_EXTENSIONS)?.split(' ')?.contains("GL_EXT_disjoint_timer_query") != true) return false
            // EXT permits a zero-bit counter. Such a driver cannot report elapsed time.
            GLES30.glGetQueryiv(0x88BF, 0x8864, out, 0) // GL_QUERY_COUNTER_BITS_EXT
            return !failed() && out[0] > 0
        }
        override fun create(ids: IntArray) = GLES30.glGenQueries(ids.size, ids, 0)
        override fun delete(ids: IntArray) = GLES30.glDeleteQueries(ids.size, ids, 0)
        override fun disjoint(): Boolean {
            GLES20.glGetIntegerv(0x8FBB, out, 0) // GL_GPU_DISJOINT_EXT
            return out[0] != 0
        }
        override fun begin(id: Int) = GLES30.glBeginQuery(0x88BF, id) // GL_TIME_ELAPSED_EXT
        override fun end() = GLES30.glEndQuery(0x88BF)
        override fun available(id: Int): Boolean {
            GLES30.glGetQueryObjectuiv(id, GLES30.GL_QUERY_RESULT_AVAILABLE, out, 0)
            return out[0] != 0
        }
        override fun result(id: Int): Long {
            GLES30.glGetQueryObjectuiv(id, GLES30.GL_QUERY_RESULT, out, 0)
            return out[0].toLong() and 0xffffffffL
        }
        override fun failed() = GLES20.glGetError() != GLES20.GL_NO_ERROR
    }
}
