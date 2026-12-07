package ru.stereosplit.core

/**
 * NTP-style offset estimation. Convention: remoteUs = localUs + offsetUs.
 * t0 = local send, t1 = remote receive, t2 = remote send, t3 = local receive.
 * The sample with the smallest round-trip delay in the window is trusted.
 */
class ClockSync(private val windowSize: Int = 16) {

    private data class Sample(val offsetUs: Long, val delayUs: Long)

    private val samples = ArrayDeque<Sample>()

    val sampleCount: Int get() = samples.size

    fun addSample(t0: Long, t1: Long, t2: Long, t3: Long) {
        val delay = (t3 - t0) - (t2 - t1)
        if (delay < 0) return
        val offset = ((t1 - t0) + (t2 - t3)) / 2
        samples.addLast(Sample(offset, delay))
        while (samples.size > windowSize) samples.removeFirst()
    }

    fun offsetUs(): Long? = samples.minByOrNull { it.delayUs }?.offsetUs

    fun bestDelayUs(): Long? = samples.minByOrNull { it.delayUs }?.delayUs

    fun toRemote(localUs: Long): Long? = offsetUs()?.let { localUs + it }
}
