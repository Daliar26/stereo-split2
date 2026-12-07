package ru.stereosplit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClockSyncTest {
    @Test
    fun symmetricDelayGivesExactOffset() {
        val offset = 5_000L
        val d = 2_000L
        val t0 = 100_000L
        val t1 = t0 + d + offset
        val t2 = t1
        val t3 = t0 + 2 * d
        val cs = ClockSync()
        cs.addSample(t0, t1, t2, t3)
        assertEquals(offset, cs.offsetUs())
        assertEquals(2 * d, cs.bestDelayUs())
    }

    @Test
    fun lowestDelaySampleWinsOverAsymmetricOne() {
        val cs = ClockSync()
        cs.addSample(t0 = 0, t1 = 6_000, t2 = 6_000, t3 = 4_000)   // asymmetric, biased
        cs.addSample(t0 = 0, t1 = 5_500, t2 = 5_500, t3 = 1_000)   // symmetric, exact
        assertEquals(5_000L, cs.offsetUs())
    }

    @Test
    fun invalidSampleIsDiscarded() {
        val cs = ClockSync()
        cs.addSample(t0 = 0, t1 = 0, t2 = 100, t3 = 10)
        assertNull(cs.offsetUs())
        assertEquals(0, cs.sampleCount)
    }
}
