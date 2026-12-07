package ru.stereosplit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JitterBufferTest {
    private fun pkt(seq: Int, playAt: Long) =
        AudioPacket(seq = seq, sentUs = playAt - 100_000L, playAtUs = playAt, pcm = ByteArray(4))

    @Test
    fun releasesInOrderOnlyWhenDue() {
        val jb = JitterBuffer()
        jb.push(pkt(2, 2_000), 1_000)
        jb.push(pkt(1, 1_000), 1_000)
        assertNull(jb.pollReady(500))
        assertEquals(1, jb.pollReady(1_000)!!.seq)
        assertNull(jb.pollReady(1_500))
        assertEquals(2, jb.pollReady(2_000)!!.seq)
    }

    @Test
    fun dropsPacketsPastLatenessWindow() {
        val jb = JitterBuffer(maxLatenessUs = 20_000L)
        jb.push(pkt(1, 1_000), 500)
        jb.push(pkt(2, 50_000), 500)
        assertEquals(2, jb.pollReady(60_000)!!.seq)
        assertEquals(1L, jb.lateDrops)
    }

    @Test
    fun duplicatesAreIgnored() {
        val jb = JitterBuffer()
        jb.push(pkt(1, 1_000), 0)
        jb.push(pkt(1, 1_000), 0)
        assertEquals(1, jb.size)
        assertEquals(1L, jb.duplicates)
    }

    @Test
    fun jitterEstimateRisesWithVariableArrival() {
        val jb = JitterBuffer()
        for (i in 0 until 20) {
            val extra = if (i % 2 == 0) 0L else 15_000L
            jb.push(pkt(i, i * 20_000L + 100_000L), i * 20_000L + extra)
        }
        assertTrue(jb.jitterEstimateUs > 0)
    }
}
