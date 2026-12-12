package ru.oprawa.kinozal

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.Timer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.schedule

/** One local import, one accepting thread. The UI can close the session from any thread. */
internal class TransferServer(address: Inet4Address, private val page: ByteArray) : Closeable {
    init { require(address.isSiteLocalAddress || address.isLoopbackAddress) }

    private val path = "/" + Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(24).also { SecureRandom().nextBytes(it) })
    private val listener = ServerSocket(0, 5, address)
    private val host = "${address.hostAddress}:${listener.localPort}"
    private val origin = "http://$host"
    val url: String = origin + path

    private val started = AtomicBoolean()
    private val timer = Timer("Kinozal transfer", true)
    private var active: Socket? = null
    @Volatile private var closed = false

    init { timer.schedule(300_000L) { this@TransferServer.close() } }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        timer.cancel()
        listener.closeQuietly()
        active?.closeQuietly()
    }

    fun receive(): List<Film>? {
        if (!started.compareAndSet(false, true)) return null
        try {
            while (!closed) {
                val peer = try { listener.accept() } catch (e: IOException) {
                    if (closed) return null else throw e
                }
                try {
                    peer.use {
                        val deadline = synchronized(this) {
                            if (closed) return null
                            active = peer
                            // Also bounds slow trickles and a blocked response write.
                            timer.schedule(12_000L) { peer.closeQuietly() }
                        }
                        try {
                            peer.soTimeout = 3000
                            handle(peer)?.let { return it }
                        } catch (e: Rejected) {
                            peer.reply(e.status)
                        } finally {
                            deadline.cancel()
                            timer.purge()
                            synchronized(this) { active = null }
                        }
                    }
                } catch (_: IOException) {
                    // A client disconnect or timeout must not consume the session.
                }
            }
            return null
        } finally { close() }
    }

    private fun handle(peer: Socket): List<Film>? {
        if (!peer.inetAddress.isSiteLocalAddress && !peer.inetAddress.isLoopbackAddress) refuse(403)
        val input = DataInputStream(peer.getInputStream().buffered())
        var budget = 8192
        fun next(): Int {
            if (--budget < 0) refuse(431)
            return input.read()
        }
        fun line() = buildString {
            while (true) {
                when (val c = next()) {
                    13 -> if (next() == 10) return@buildString else refuse(400)
                    9, in 32..126 -> append(c.toChar())
                    else -> refuse(400)
                }
            }
        }

        val request = line().split(' ', limit = 4)
        if (request.size != 3 || request[2] != "HTTP/1.1") refuse(400)
        val (method, target) = request
        if (target != path) refuse(403)
        if (method != "GET" && method != "POST") refuse(405)
        val headers = mutableMapOf<String, String>()
        while (true) {
            val row = line()
            if (row.isEmpty()) break
            if (headers.size >= 48) refuse(431)
            val name = row.substringBefore(':').lowercase(Locale.ROOT)
            if (':' !in row || !HEADER.matches(name) || name in headers) refuse(400)
            headers[name] = row.substringAfter(':').trim()
        }
        if (headers["host"] != host || (headers["origin"] != null && headers["origin"] != origin)) refuse(403)
        if ("transfer-encoding" in headers || "content-encoding" in headers || "expect" in headers) refuse(400)
        if (method == "GET") {
            if (headers.getOrDefault("content-length", "0") != "0") refuse(400)
            peer.reply(200, page)
            return null
        }
        if (headers["origin"] != origin || headers["x-kinozal"] != "1") refuse(403)
        if (!headers["content-type"].equals("text/csv", ignoreCase = true)) refuse(415)
        val length = headers["content-length"] ?: refuse(411)
        if (length.isEmpty() || length.any { it !in '0'..'9' }) refuse(400)
        val size = length.toIntOrNull() ?: refuse(413)
        if (size !in 1..2 * 1024 * 1024) refuse(413)
        val csv = ByteArray(size)
        input.readFully(csv)
        if (size >= 2 && csv[0] == 80.toByte() && csv[1] == 75.toByte()) refuse(422)
        val result = try { readTakeout(csv.inputStream()) } catch (_: IllegalArgumentException) { refuse(422) }
        peer.reply(200)
        return result
    }

    private fun Socket.reply(code: Int, html: ByteArray? = null) {
        val headers = "HTTP/1.1 $code ${if (code == 200) "OK" else "Rejected"}\r\n" +
            "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: same-origin\r\n" +
            "X-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
            "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n" +
            "Content-Type: ${if (html != null) "text/html" else "text/plain"}; charset=utf-8\r\n" +
            "Content-Length: ${html?.size ?: 0}\r\n\r\n"
        val output = getOutputStream().buffered()
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (html != null) output.write(html)
        output.flush()
    }

    private class Rejected(val status: Int) : Exception()
    private fun refuse(status: Int): Nothing = throw Rejected(status)
    private fun Closeable.closeQuietly() { try { close() } catch (_: IOException) { } }
    private companion object { val HEADER = Regex("[a-z0-9-]+") }
}
