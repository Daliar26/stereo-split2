package ru.stereosplit.core

/** PCM format shared by TX and RX: 48 kHz, 16-bit little-endian, stereo, 10 ms packets. */
object AudioFormatSpec {
    const val SAMPLE_RATE = 48_000
    const val BYTES_PER_FRAME = 4
    const val FRAMES_PER_PACKET = 480
    const val PACKET_BYTES = FRAMES_PER_PACKET * BYTES_PER_FRAME
    const val DEFAULT_PORT = 45454
}

/** Which channel this device plays. STEREO plays both. */
enum class ChannelMode { STEREO, LEFT, RIGHT }

object MonotonicClock {
    fun nowUs(): Long = System.nanoTime() / 1_000L
}
