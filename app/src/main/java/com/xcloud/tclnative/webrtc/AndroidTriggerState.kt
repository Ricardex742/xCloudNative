package com.xcloud.tclnative.webrtc

/** One instance per physical pad. A real axis takes precedence over its threshold key. */
internal class AndroidTriggerState {
    private class Channel {
        private var analog = false
        var value = 0f
            private set

        fun motion(pressure: Float) {
            // An undeclared axis may start reporting after the key. Keep using it through
            // zero so a late key-up cannot turn a released trigger back on.
            if (pressure > 0f) analog = true
            if (analog) value = pressure
        }

        fun key(down: Boolean): Boolean {
            val next = if (down) 1f else 0f
            if (analog || value == next) return false
            value = next
            return true
        }
    }

    private val left = Channel()
    private val right = Channel()
    val leftValue get() = left.value
    val rightValue get() = right.value

    fun key(side: TriggerSide, down: Boolean) = when (side) {
        TriggerSide.LEFT -> left.key(down)
        TriggerSide.RIGHT -> right.key(down)
    }

    fun motion(lt: Float, rt: Float) {
        left.motion(lt)
        right.motion(rt)
    }
}
