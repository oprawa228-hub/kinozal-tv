package ru.oprawa.kinozal

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class TransferServerTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
    private val page = "<!doctype html><title>Кинозал</title>"
    private val id = "UC" + "Q".repeat(22)
    private val csv = "Channel Id,Channel Title\r\n$id,Кино".toByteArray()

    private inner class Session {
        val server = TransferServer(loopback, page.toByteArray())
        val uri = URI(server.url)
        val host = "Host: " + uri.authority
        val origin = "Origin: http://" + uri.authority
        val token = "X-Kinozal: 1"
        val type = "Content-Type: text/csv"
        val required = listOf(host, origin, token, type)
        val executor = Executors.newSingleThreadExecutor()
        val result = executor.submit(Callable { server.receive() })
        fun connect() = Socket(loopback, uri.port).apply { soTimeout = 4000 }

        fun request(
            method: String = "POST", path: String = uri.path, body: ByteArray = csv,
            headers: List<String> = required,
            declaredSize: String? = body.size.toString()
        ): String = connect().use { socket ->
            val start = buildString {
                append("$method $path HTTP/1.1\r\n")
                headers.forEach { append("$it\r\n") }
                if (declaredSize != null) append("Content-Length: $declaredSize\r\n")
                append("\r\n")
            }
            socket.getOutputStream().write(start.toByteArray() + body)
            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val status = reader.readLine() ?: error("No HTTP response")
            if (!status.startsWith("HTTP/1.1 200")) return@use status
            status + "\r\n" + reader.readText()
        }

        fun expect(code: Int, reply: String) {
            assertTrue("Expected HTTP $code", reply.startsWith("HTTP/1.1 $code "))
            if (code != 200) assertFalse(result.isDone)
        }
    }

    private fun session(block: Session.() -> Unit) {
        val s = Session()
        try {
            s.block()
        } finally {
            s.server.close()
            s.executor.shutdownNow()
            assertTrue(s.executor.awaitTermination(2, TimeUnit.SECONDS))
        }
    }

    @Test fun exactLoopbackGetThenOneValidUpload() = session {
        val reply = request("GET", body = byteArrayOf(), headers = listOf(host), declaredSize = null)
        expect(200, reply)
        assertTrue(reply.endsWith("\r\n\r\n$page"))
        assertTrue(reply.contains("Cache-Control: no-store"))
        assertTrue(reply.contains("Referrer-Policy: same-origin"))
        assertTrue(reply.contains("Content-Security-Policy: default-src 'none'"))
        assertTrue(reply.contains("frame-ancestors 'none'"))
        assertFalse(reply.contains("Access-Control-Allow", ignoreCase = true))
        assertFalse(result.isDone)
        expect(200, request())
        assertEquals(listOf(Film(id, "Кино", "Кино", kind = Kind.CHANNEL)), result.get(2, TimeUnit.SECONDS))
        assertNull(server.receive())
    }

    @Test fun wrongPathHostOriginOrHeaderCannotConsumeSession() = session {
        expect(403, request(path = "/wrong"))
        expect(403, request(path = uri.path + "?x=1"))
        for (missing in listOf(host, origin, token)) expect(403, request(headers = required - missing))
        expect(403, request(headers = required - host + "Host: localhost"))
        expect(403, request(headers = required - origin + "Origin: null"))
        expect(403, request(headers = required - origin + "$origin/"))
        expect(403, request(headers = required - origin + "Origin: https://example.invalid"))
        expect(403, request(headers = required - token + "X-Kinozal: 0"))
        expect(405, request("OPTIONS"))
        expect(200, request())
    }

    @Test fun ambiguousRequestsAndExcessiveHeadersAreRejected() = session {
        expect(400, request(headers = required + "content-LENGTH: 5"))
        expect(400, request(headers = required + origin))
        expect(400, request(headers = required + "Transfer-Encoding: chunked"))
        expect(400, request(headers = required + "Content-Encoding: gzip"))
        expect(400, request(headers = required + " Bad: folded"))
        expect(431, request(headers = required + List(50) { "X-$it: 1" }))
        expect(431, request(headers = required + ("X-Padding: " + "x".repeat(8192))))
        expect(200, request())
    }

    @Test fun sizeAndFormatAreCheckedBeforeDelivery() = session {
        expect(411, request(declaredSize = null))
        expect(400, request(declaredSize = "-1"))
        expect(413, request(declaredSize = "999999999999999999"))
        expect(413, request(declaredSize = "2097153"))
        expect(413, request(body = byteArrayOf()))
        expect(415, request(headers = required - type + "Content-Type: application/zip"))
        expect(422, request(body = byteArrayOf(80, 75, 3, 4)))
        expect(422, request(body = "wrong,header\nfoo,bar".toByteArray()))
        expect(200, request())
    }

    @Test fun closeInterruptsActiveIncompleteUploadAndIsIdempotent() = session {
        connect().use { socket ->
            val partial = "POST " + uri.path + " HTTP/1.1\r\n" + required.joinToString("\r\n") +
                "\r\nContent-Length: 50000\r\n\r\npartial"
            socket.getOutputStream().write(partial.toByteArray())
            socket.soTimeout = 150
            assertThrows(SocketTimeoutException::class.java) { socket.getInputStream().read() }
            server.close()
            server.close()
            assertNull(result.get(1, TimeUnit.SECONDS))
            socket.soTimeout = 1000
            try { assertEquals(-1, socket.getInputStream().read()) } catch (_: SocketException) { }
        }
    }

    @Test fun idleAcceptCanBeClosedAndEachSessionHasItsOwnPath() = session {
        TransferServer(loopback, byteArrayOf()).use { second ->
            assertNotEquals(uri.path, URI(second.url).path)
            assertTrue(uri.path.matches(Regex("/[a-zA-Z0-9_-]{22,}")))
        }
        server.close()
        assertNull(result.get(1, TimeUnit.SECONDS))
    }

    @Test fun wildcardAndNonPrivateAddressesCannotBind() {
        for (ip in listOf(byteArrayOf(0,0,0,0), byteArrayOf(192.toByte(),0,2,1))) {
            val address = InetAddress.getByAddress(ip) as Inet4Address
            assertThrows(IllegalArgumentException::class.java) { TransferServer(address, byteArrayOf()).close() }
        }
    }
}
