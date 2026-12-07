package ru.stereosplit.core

import java.util.TreeMap
import kotlin.math.abs

/**
 * Receiver playout queue. Timestamps are in the TX clock domain.
 * A packet is released once nowRemoteUs >= playAtUs. Packets more than
 * maxLatenessUs past their deadline are dropped. Missing seq numbers are not waited for.
 */
class JitterBuffer(
    private val maxLatenessUs: Long = 20_000L,
    private val maxPackets: Int = 256,
) {
    private val queue = TreeMap<Int, AudioPacket>()
    private var lastTransitUs: Long? = null
    private var jitterUs = 0.0

    var lateDrops = 0L
        private set
    var duplicates = 0L
        private set
    var overflowDrops = 0L
        private set

    val size: Int get() = queue.size
    val jitterEstimateUs: Long get() = jitterUs.toLong()

    /** arrivalRemoteUs: arrival time converted to the TX clock domain. */
    fun push(packet: AudioPacket, arrivalRemoteUs: Long) {
        updateJitter(arrivalRemoteUs - packet.sentUs)
        if (queue.containsKey(packet.seq)) {
            duplicates++
            return
        }
        queue[packet.seq] = packet
        while (queue.size > maxPackets) {
            queue.pollFirstEntry()
            overflowDrops++
        }
    }

    fun nextPlayAtUs(): Long? = queue.firstEntry()?.value?.playAtUs

    fun pollReady(nowRemoteUs: Long): AudioPacket? {
        while (true) {
            val head = queue.firstEntry()?.value ?: return null
            if (nowRemoteUs < head.playAtUs) return null
            queue.pollFirstEntry()
            if (nowRemoteUs - head.playAtUs > maxLatenessUs) {
                lateDrops++
                continue
            }
            return head
        }
    }

    /** Playout delay that absorbs observed jitter: min + 4 * jitter, clamped. */
    fun suggestedPlayoutDelayUs(minDelayUs: Long, maxDelayUs: Long): Long =
        (minDelayUs + 4 * jitterUs.toLong()).coerceIn(minDelayUs, maxDelayUs)

    private fun updateJitter(transitUs: Long) {
        val last = lastTransitUs
        if (last != null) {
            val d = abs(transitUs - last).toDouble()
            jitterUs += (d - jitterUs) / 16.0
        }
        lastTransitUs = transitUs
    }
}
