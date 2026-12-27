// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A TCP forwarder on a free loopback [port] to [target], also on the loopback. [close] drops its listener and its open
 * connections, so that a new connection to [port] is refused. With [listenPort], the port of a closed one, the address
 * answers again.
 */
internal class SeedForwarder(
    private val target: Int,
    listenPort: Int = 0,
) : AutoCloseable {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val server =
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(loopback, listenPort), 50)
        }
    private val sockets = mutableListOf<Socket>()
    private var closed = false

    val port: Int = server.localPort

    private val acceptor =
        thread(isDaemon = true, name = "seed-forwarder-$port") {
            while (true) {
                val client =
                    try {
                        server.accept()
                    } catch (_: IOException) {
                        break
                    }
                forward(client)
            }
        }

    private fun forward(client: Socket) {
        val upstream =
            try {
                Socket(loopback, target)
            } catch (_: IOException) {
                client.close()
                return
            }
        synchronized(sockets) {
            if (closed) {
                client.close()
                upstream.close()
                return
            }
            sockets += client
            sockets += upstream
        }
        copy(client, upstream)
        copy(upstream, client)
    }

    /** Copies what [from] sends to [to], until either side ends; then closes both. */
    private fun copy(
        from: Socket,
        to: Socket,
    ) {
        thread(isDaemon = true) {
            try {
                from.getInputStream().copyTo(to.getOutputStream())
            } catch (_: IOException) {
                // One side was closed: the other is closed below.
            } finally {
                from.close()
                to.close()
            }
        }
    }

    /** Fails unless a new connection to [port] is refused. */
    fun assertRefused() {
        assertThrows<ConnectException> { Socket().use { it.connect(InetSocketAddress(loopback, port), 1_000) } }
    }

    override fun close() {
        synchronized(sockets) {
            closed = true
            server.close()
            sockets.forEach { it.close() }
            sockets.clear()
        }
        acceptor.join(5_000)
    }
}
