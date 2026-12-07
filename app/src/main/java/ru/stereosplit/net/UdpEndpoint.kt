package ru.stereosplit.net

import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress

class UdpEndpoint(port: Int) : Closeable {
    private val socket: DatagramSocket = DatagramSocket(null).apply {
        reuseAddress = true
        bind(InetSocketAddress(port))
    }
    private val recvBuffer = ByteArray(4096)

    fun send(data: ByteArray, to: SocketAddress) {
        socket.send(DatagramPacket(data, data.size, to))
    }

    /** Blocks until a datagram arrives. Returns the payload copy and sender address. */
    fun receive(): Pair<ByteArray, SocketAddress> {
        val p = DatagramPacket(recvBuffer, recvBuffer.size)
        socket.receive(p)
        return p.data.copyOf(p.length) to p.socketAddress
    }

    override fun close() = socket.close()
}

fun localIpv4(): String? = try {
    NetworkInterface.getNetworkInterfaces()?.toList()
        ?.filter { it.isUp && !it.isLoopback }
        ?.flatMap { it.inetAddresses.toList() }
        ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        ?.hostAddress
} catch (_: Exception) {
    null
}
