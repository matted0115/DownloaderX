package dev.velox.downloader.engine

import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Tunes TCP sockets with a 512 KB receive buffer and TCP_NODELAY so high-BDP
 * Wi-Fi 6E/7 and 5G links saturate immediately on Android 15 arm64-v8a.
 */
class HighThroughputSocketFactory(
    private val receiveBufferBytes: Int = 512 * 1024
) : SocketFactory() {

    private val delegate = getDefault()

    private fun Socket.tune(): Socket {
        runCatching {
            tcpNoDelay = true
            receiveBufferSize = receiveBufferBytes
            keepAlive = true
        }
        return this
    }

    override fun createSocket(): Socket = delegate.createSocket().tune()

    override fun createSocket(host: String?, port: Int): Socket =
        delegate.createSocket(host, port).tune()

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int
    ): Socket = delegate.createSocket(host, port, localHost, localPort).tune()

    override fun createSocket(host: InetAddress?, port: Int): Socket =
        delegate.createSocket(host, port).tune()

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int
    ): Socket = delegate.createSocket(address, port, localAddress, localPort).tune()
}
