package org.webrtc

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

class DirectDisplayClockTest {
    private val step = 16_666_667L
    private val start = 1_000_000_000L
    private val age = 3_000_000L

    @Test fun notificationMatchingIsBoundedAndRejectsDuplicatesAndInversions() {
        val clock = DirectDisplayClock()
        repeat(140) { i ->
            assertEquals(0L, clock.target(start + i * step, 1L+i, age, step))
        }
        assertEquals(-1L,clock.observe(12, start + 12 * step, step))
        assertEquals(step,clock.observe(13, start + 13 * step, step))
        assertEquals(0L,clock.intervening)
        assertEquals(step,clock.observe(15, start + 15 * step, step))
        assertEquals(1L,clock.intervening)
        assertEquals(-1L,clock.observe(15, start + 15 * step, step))
        assertEquals(-1L,clock.observe(14, start + 14 * step, step))
        assertEquals(-1L,clock.observe(140, start + 80 * step, step))
        assertEquals(step,clock.observe(140, start + 140 * step, step))
    }

    private fun exercise(period: Long = step, delay: Int = 0, pipeline: Int = 0,
                         jitter: Long = 1_000_000L, interval: Long = step,
                         decodedAge: Long = age, skew: Long = 0,
                         offset: (Int) -> Long = { if (it % 2 == 0) jitter else -jitter },
                         periodAt: (Int) -> Long = { period },
                         inputAge: Long? = null, buttonAge: Long? = null,
                         renderNoise: (Int) -> Long = { 0L },
                         adjustments: MutableList<Int> = mutableListOf()): Pair<Int,Int> {
        val clock = DirectDisplayClock()
        val slots = LongArray(600)
        var notified = 0
        var conflicts = 0
        var adjusted = 0
        for (i in slots.indices) {
            val now = start + interval * i + offset(i)
            val refresh = periodAt(i)
            while (notified < i && start + slots[notified]*step + step*(delay+pipeline) <= now) {
                val slot = slots[notified]
                while (notified + 1 < i && slots[notified+1] == slot) notified++
                val stamp = start + (slot+pipeline)*step - if (notified%3==0) skew else 0
                clock.observe(notified+1L, stamp + renderNoise(notified), refresh)
                notified++
            }
            val target = clock.target(now, i + 1L, decodedAge, refresh, inputAge?.let { now - it } ?: 0L,
                buttonAge?.let { now - it } ?: 0L)
            if (target != 0L) {
                assertTrue(target-now in 1..3_000_000L)
                adjusted++
                adjustments.add(i)
            }
            slots[i] = (maxOf(target, now)-start+step-1)/step
            if (i > 0) {
                assertTrue(slots[i] >= slots[i-1])
                if (slots[i] == slots[i-1]) conflicts++
            }
        }
        return conflicts to adjusted
    }

    @Test fun onlyProtectRepeatedSameRefreshCollisionsWithRecentFeedback() {
        val immediate = exercise(period = 0)
        assertEquals(300 to 0,immediate)
        for (delay in listOf(0,2,4)) {
            val (conflicts,adjusted) = exercise(delay=delay)
            assertTrue("conflicts=$conflicts",conflicts < 60)
            assertTrue(adjusted > 200)
        }
        assertEquals(immediate,exercise(delay=12))
        assertEquals(immediate,exercise(decodedAge=55_000_000L))
        assertEquals(immediate,exercise(skew=900_000L))
        assertEquals(0 to 0,exercise(jitter=0))
        assertEquals(0 to 0,exercise(interval=2*step))
    }

    @Test fun recentButtonEdgesBypassDownstreamCorrectionsAndKeepTheFastPath() {
        assertEquals(exercise(inputAge = 0L), exercise(inputAge = 0L, buttonAge = 0L))
        for (extra in listOf(1, 2, 3)) {
            for (ageNs in listOf(0L, 50_000_000L, 100_000_000L))
                assertEquals(300 to 0, exercise(pipeline = extra, inputAge = 0L, buttonAge = ageNs))
            assertTrue(exercise(pipeline = extra, inputAge = 0L, buttonAge = 100_000_001L).second > 0)
        }
    }

    @Test fun calibrationDoesNotTreatDownstreamJitterAsAnImmediateDisplayDuringCombos() {
        for (delay in listOf(0,1,3)) for (seed in 1528L..1551L) {
            val random = java.util.Random(seed)
            val (_, adjustments) = exercise(delay = delay, pipeline = 1,
                offset = { random.nextInt(4_000_001) - 2_000_000L },
                inputAge = 500_000L, buttonAge = 500_000L)
            assertEquals("delay=$delay seed=$seed",0,adjustments)
        }
    }

    @Test fun downstreamRefreshOffsetPreservesRawDurationsAndDoesNotChainDuringInput() {
        for (extra in listOf(1,2,3)) {
            val shifts = mutableListOf<Int>()
            val (conflicts, count) = exercise(pipeline = extra, inputAge = 0L, delay = 1, adjustments = shifts)
            assertTrue("conflicts=$conflicts count=$count", count in 15..25)
            assertEquals(300 - count, conflicts)
            assertTrue(shifts.first() >= 24)
            assertTrue(shifts.zipWithNext().all { (a,b) -> b-a >= 24 })
            assertEquals(0 to 0, exercise(pipeline = extra, jitter = 0, inputAge = 0L))
            assertEquals(300 to 0, exercise(pipeline = extra, skew = 950_000L, inputAge = 0L))
            val clock = DirectDisplayClock()
            repeat(90) { i ->
                val now = start + step*i
                clock.target(now, i+1L, age, step, now)
                val elapsed = extra*step + 3_000_000L
                assertEquals(elapsed, clock.observe(i+1L, now+elapsed, step))
            }
        }
        assertEquals(300 to 0, exercise(pipeline = 5, inputAge = 0L))
    }

    @Test fun phaseAloneDoesNotDelayASteadySourceOrARefreshChange() {
        val clock = DirectDisplayClock()
        repeat(40) { i ->
            assertEquals(0L,clock.target(start+i*step,i+1L,age,step))
            assertEquals(step,clock.observe(i+1L,start+(i+1L)*step,step))
        }
        assertEquals(0L,clock.target(start+40*step-100_000L,41,age,step))
        assertEquals(0L,clock.target(start+41*step-100_000L,42,age,0))
    }

    @Test fun subToleranceDriftDoesNotRescheduleAStableSource() {
        for (delay in listOf(0, 2, 4)) {
            // Cross a refresh boundary slowly. The two releases can
            // straddle it within the accuracy of the render callback.
            val drift = { i: Int ->
                (i % 60 - 30) * 8_000L + if (i % 2 == 0) 80_000L else -80_000L
            }
            val baseline = exercise(period = 0, delay = delay, offset = drift)
            assertTrue(baseline.first > 0)
            assertEquals(baseline, exercise(delay = delay, offset = drift))
        }
    }

    @Test fun persistentAlternationCanRecoverEvenBelowOneMillisecond() {
        for (delay in listOf(0, 2, 4)) {
            val shifts = mutableListOf<Int>()
            val (conflicts, count) = exercise(delay = delay, jitter = 400_000L, adjustments = shifts)
            assertTrue("delay=$delay conflicts=$conflicts", conflicts < 90)
            assertTrue(count > 200)
            assertTrue(shifts.none { it < 16 })
        }
    }

    @Test fun earlySteadySourceStopsCarryingThePreviousDelay() {
        for (delay in listOf(0, 2, 4)) {
            val adjusted = mutableListOf<Int>()
            exercise(delay = delay, adjustments = adjusted, offset = { i ->
                if (i >= 41) -1_250_000L else if (i % 2 == 0) 1_000_000L else -1_000_000L
            })
            assertTrue(adjusted.any { it < 41 })
            assertTrue("delay=$delay adjusted=$adjusted", adjusted.none { it >= 44 })
        }
    }

    @Test fun varyingEarlyArrivalsCannotCreateAnUnboundedChain() {
        val adjusted = mutableListOf<Int>()
        exercise(adjustments = adjusted, offset = { i ->
            if (i % 2 != 0) -1_000_000L else if (i < 41) 1_000_000L else -1_500_000L
        })
        assertTrue(adjusted.any { it >= 41 })
        assertTrue(adjusted.windowed(9).none { it.last() - it.first() == 8 })
    }

    @Test fun regularPairsKeepTheOriginalAdjustmentBudget() {
        val (_, alternating) = exercise()
        assertTrue("alternating=$alternating", alternating <= 280)
        val (conflicts, adjusted) = exercise(offset = { i ->
            if (i % 48 < 36) 1_200_000L else if (i % 2 == 0) 1_000_000L else -1_000_000L
        })
        assertEquals(12 to 60, conflicts to adjusted)
    }

    @Test fun shortIrregularRunsGetProtectionWithoutDelayingTheRest() {
        val adjusted = mutableListOf<Int>()
        val (conflicts, _) = exercise(adjustments = adjusted, offset = { i ->
            when {
                i % 48 < 36 -> 1_200_000L
                i % 4 == 0 -> 1_100_000L
                i % 4 == 1 -> -800_000L
                i % 4 == 2 -> 900_000L
                else -> -1_200_000L
            }
        })
        assertTrue("conflicts=$conflicts", conflicts < 10)
        assertTrue(adjusted.isNotEmpty())
        assertTrue(adjusted.all { it % 48 >= 36 && it % 2 == 1 })
    }

    @Test fun irregularReplacementCanPrecedeTheEmptyRefresh() {
        // The fifth-frame pattern loses an early picture on one pulse and
        // repeats on the *next*. No individual callback reports both events.
        val arrivals = { i: Int ->
            (if (i % 5 == 3) -700_000L else 1_200_000L) + (i % 3 - 1) * 300_000L
        }
        assertEquals(120 to 0, exercise(period = 0, offset = arrivals))
        for (delay in listOf(0, 2, 4)) {
            val shifts = mutableListOf<Int>()
            val (conflicts, count) = exercise(delay = delay, offset = arrivals, adjustments = shifts)
            assertTrue("delay=$delay conflicts=$conflicts", conflicts < 10)
            assertEquals(120 - conflicts, count)
            assertTrue(shifts.all { it % 5 == 3 })
        }
    }

    @Test fun noisyRenderPhaseDoesNotAuthorizeSingleCycleInference() {
        val arrivals = { i: Int ->
            (if (i % 5 == 3) -700_000L else 1_200_000L) + (i % 3 - 1) * 300_000L
        }
        // Below the threshold for a complete reset but too imprecise to
        // distinguish an overlap inside a single period.
        assertEquals(120 to 0, exercise(skew = 100_000L, offset = arrivals))
    }

    @Test fun activeInputStillProtectsRepeatedAlternationWithCallbackJitter() {
        val random = java.util.Random(624)
        val (conflicts, adjusted) = exercise(inputAge = 0L, offset = { i ->
            val delivery = (320_000L + random.nextGaussian() * 230_000L).toLong().coerceAtLeast(0)
            delivery - 780_000L + if (i % 2 == 0) 1_000_000L else -1_000_000L
        })
        assertTrue("conflicts=$conflicts", conflicts < 60)
        assertTrue("adjusted=$adjusted", adjusted in 200..300)
    }

    @Test fun shortBurstsOfGoodTimestampsBetweenDiscontinuitiesDoNotShiftFrames() {
        val shifts = mutableListOf<Int>()
        val (_, adjusted) = exercise(renderNoise = { i ->
            if (i < 300 && i % 14 == 1) 600_000L else 0L
        }, adjustments = shifts)
        assertTrue(shifts.none { it < 300 })
        assertTrue("Stable feedback did not recover: $adjusted", adjusted > 90)
    }

    @Test fun lostNotificationsWithoutOverlapNeverEnableShifts() {
        val clock = DirectDisplayClock()
        repeat(150) { i ->
            val stamp = start + (i + 1) * step
            val now = stamp - 1_000_000L - i % 3 * 300_000L
            assertEquals(0L, clock.target(now, i + 1L, age, step))
            if (i % 5 != 3) clock.observe(i + 1L, stamp, step)
        }
    }

    @Test fun activeInputSkipsMarginalShiftsUntilTheHintExpires() {
        fun run(ageNs: Long?): Pair<Int,Int> {
            val random = java.util.Random(0)
            return exercise(inputAge = ageNs, offset = { random.nextInt(4_000_001) - 2_000_000L })
        }
        val idle = run(null)
        val playing = run(0L)
        assertTrue("idle=$idle playing=$playing", playing.second in 1 until idle.second)
        assertEquals(playing, run(250_000_000L))
        assertEquals(idle, run(250_000_001L))
        assertEquals(exercise(), exercise(inputAge = 0L))
    }

    @Test fun pauseAndRefreshChangeBothRequireNewEvidence() {
        for (pause in listOf(false, true)) {
            val adjusted = mutableListOf<Int>()
            exercise(adjustments = adjusted, offset = { i ->
                val jump = if (pause && i >= 41) 12 * step else 0L
                jump + if (i % 2 == 0) 1_000_000L else -1_000_000L
            }, periodAt = { if (!pause && it == 41) 0L else step })
            assertTrue(adjusted.any { it < 41 })
            assertTrue(adjusted.none { it in 41..47 })
            assertTrue(adjusted.any { it > 47 })
        }
    }

    @Test fun busyNotificationCannotBlockOutputOrInventAMatch() {
        val clock = DirectDisplayClock()
        val lock = DirectDisplayClock::class.java.getDeclaredField("lock").let {
            it.isAccessible = true
            it.get(clock) as ReentrantLock
        }
        val output = FutureTask { clock.target(start, 1, age, step) }
        lock.lock()
        try {
            thread(isDaemon = true) { output.run() }
            // The notification stays suspended until after target returns.
            assertEquals(0L, output.get(2, TimeUnit.SECONDS))
        } finally {
            lock.unlock()
        }
        assertEquals(-1L, clock.observe(1, start + step, step))
        assertEquals(0L, clock.target(start + step, 2, age, step))
        assertEquals(step, clock.observe(2, start + 2 * step, step))
        assertEquals(0L, clock.intervening)
    }
}
