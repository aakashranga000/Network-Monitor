package com.networkmonitor.app

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class DownloadLimiter {
    private val lock = ReentrantLock(true)
    private val rateChanged = lock.newCondition()
    private var rate = 0
    private var nextWrite = 0L

    fun setRate(bytesPerSecond: Int) = lock.withLock {
        if (rate != bytesPerSecond) {
            rate = bytesPerSecond
            nextWrite = System.nanoTime()
            rateChanged.signalAll()
        }
    }

    fun acquire(bytes: Int) = lock.withLock {
        while (rate > 0) {
            val now = System.nanoTime()
            val delay = nextWrite - now
            if (delay <= 0) {
                nextWrite = now + bytes * 1_000_000_000L / rate
                return@withLock
            }
            rateChanged.awaitNanos(delay)
        }
    }
}

/** An HTTPS CONNECT proxy bound to the hotspot gateway address. */
internal class HotspotProxy(
    address: InetAddress,
    port: Int,
    private val limiter: DownloadLimiter,
    private val uploadLimiter: DownloadLimiter = DownloadLimiter(),
    private val onTransfer: (Int) -> Unit = {},
    private val connect: (String) -> Socket,
) : AutoCloseable {
    private val server = ServerSocket().apply {
        try {
            reuseAddress = true
            bind(InetSocketAddress(address, port), MAX_CLIENTS)
        } catch (error: IOException) {
            close()
            throw error
        }
    }
    private val workers = Executors.newFixedThreadPool(2 * MAX_CLIENTS + 1)
    private val slots = Semaphore(MAX_CLIENTS)
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    val port: Int get() = server.localPort

    init {
        workers.execute {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                if (slots.tryAcquire()) {
                    track(client)
                    try {
                        workers.execute { serve(client) }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        release(client)
                        slots.release()
                    }
                } else {
                    closeSocket(client)
                }
            }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = 10_000
            val input = client.getInputStream().buffered()
            val output = client.getOutputStream()
            val host = parseTarget(readRequest(input))
            if (host == null) {
                output.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val upstream = try {
                connect(host)
            } catch (_: IOException) {
                output.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            track(upstream)
            try {
                client.soTimeout = 120_000
                upstream.soTimeout = 120_000
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                val upload = workers.submit {
                    try {
                        forward(input, upstream.getOutputStream(), uploadLimiter)
                        upstream.shutdownOutput()
                    } catch (_: IOException) {
                        closeSocket(upstream)
                    }
                }
                try {
                    forward(upstream.getInputStream(), output, limiter)
                } finally {
                    upload.cancel(true)
                }
            } finally {
                release(upstream)
            }
        } catch (_: IOException) {
            // The peer disconnected or timed out.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Sharing was stopped during connection setup.
        } finally {
            release(client)
            slots.release()
        }
    }

    private fun forward(input: InputStream, output: OutputStream, limit: DownloadLimiter) {
        val buffer = ByteArray(8_192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) return
            limit.acquire(size)
            output.write(buffer, 0, size)
            onTransfer(size)
        }
    }

    private fun track(socket: Socket) {
        sockets.add(socket)
        if (server.isClosed) release(socket)
    }

    private fun release(socket: Socket) {
        closeSocket(socket)
        sockets.remove(socket)
    }

    private fun closeSocket(socket: Socket) {
        runCatching { socket.close() }
    }

    override fun close() {
        runCatching { server.close() }
        sockets.forEach(::release)
        workers.shutdownNow()
    }

    companion object {
        private const val MAX_CLIENTS = 12
        private val requestLine = Regex("CONNECT ([A-Za-z0-9.\\-]+|\\[[0-9A-Fa-f:.]+]):443 HTTP/1\\.[01]")

        private fun parseTarget(request: String): String? =
            requestLine.matchEntire(request.substringBefore("\r\n"))?.groupValues?.get(1)
                ?.removeSurrounding("[", "]")

        private fun readRequest(input: InputStream): String {
            val header = StringBuilder()
            repeat(8_192) {
                val byte = input.read()
                if (byte == -1) throw EOFException()
                header.append(byte.toChar())
                if (header.endsWith("\r\n\r\n")) return header.toString()
            }
            throw IOException("Proxy request header too large")
        }
    }
}
