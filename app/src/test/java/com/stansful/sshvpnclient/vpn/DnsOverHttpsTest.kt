package com.stansful.sshvpnclient.vpn

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsOverHttpsTest {
    private val endpoint = DohEndpoints.defaults.first()

    @Test
    fun `request is an RFC 8484 POST carrying the query as the body`() {
        val query = byteArrayOf(1, 2, 3)

        val request = String(DohHttp.buildRequest(endpoint, query), StandardCharsets.US_ASCII)

        val (head, body) = request.split("\r\n\r\n")
        assertTrue(head, head.startsWith("POST /dns-query HTTP/1.1\r\n"))
        assertTrue(head, head.contains("Host: cloudflare-dns.com\r\n"))
        assertTrue(head, head.contains("Accept: application/dns-message\r\n"))
        assertTrue(head, head.contains("Content-Type: application/dns-message\r\n"))
        assertTrue(head, head.contains("Content-Length: 3\r\n"))
        assertEquals(3, body.length)
    }

    @Test
    fun `reads a body framed by content length`() {
        val body = byteArrayOf(9, 8, 7)

        val response = DohHttp.readResponse(response("Content-Length: 3", body))

        assertArrayEquals(body, response)
    }

    @Test
    fun `reads a chunked body`() {
        val body = byteArrayOf(1, 2, 3, 4)

        val response = DohHttp.readResponse(
            response("Transfer-Encoding: chunked", "2\r\n\u0001\u0002\r\n2\r\n\u0003\u0004\r\n0\r\n\r\n"),
        )

        assertArrayEquals(body, response)
    }

    @Test
    fun `reads a body that ends with the connection`() {
        val body = byteArrayOf(5, 6)

        val response = DohHttp.readResponse(response("Content-Type: application/dns-message", body))

        assertArrayEquals(body, response)
    }

    @Test
    fun `an http error is a failure, not an answer`() {
        val error = assertThrows(IOException::class.java) {
            DohHttp.readResponse(response("Content-Length: 0", ByteArray(0), status = "HTTP/1.1 502 Bad Gateway"))
        }

        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("502"))
    }

    @Test
    fun `a body shorter than its content length is a failure`() {
        val truncated = "HTTP/1.1 200 OK\r\nContent-Length: 8\r\n\r\nabc".toByteArray(StandardCharsets.US_ASCII)

        assertThrows(IOException::class.java) { DohHttp.readResponse(ByteArrayInputStream(truncated)) }
    }

    @Test
    fun `a body larger than a DNS answer may be is a failure`() {
        val oversized = "HTTP/1.1 200 OK\r\nContent-Length: ${DohHttp.MAX_BODY_BYTES + 1}\r\n\r\n"
            .toByteArray(StandardCharsets.US_ASCII)

        assertThrows(IOException::class.java) { DohHttp.readResponse(ByteArrayInputStream(oversized)) }
    }

    @Test
    fun `a malformed header is a failure`() {
        val malformed = "HTTP/1.1 200 OK\r\nnot-a-header\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

        assertThrows(IOException::class.java) { DohHttp.readResponse(ByteArrayInputStream(malformed)) }
    }

    @Test
    fun `an empty body is a failure`() {
        val empty = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

        assertThrows(IOException::class.java) { DohHttp.readResponse(ByteArrayInputStream(empty)) }
    }

    @Test
    fun `an endpoint that failed is left out until its cooldown ends`() {
        var nowMs = 0L
        val availability = DohEndpointAvailability(nowMs = { nowMs }, cooldownMs = 1_000L)

        availability.markUnavailable(endpoint)
        assertFalse(availability.isAvailable(endpoint))

        nowMs = 999L
        assertFalse(availability.isAvailable(endpoint))

        nowMs = 1_000L
        assertTrue(availability.isAvailable(endpoint))
    }

    @Test
    fun `an endpoint that answers is available at once again`() {
        val availability = DohEndpointAvailability(nowMs = { 0L }, cooldownMs = 1_000L)

        availability.markUnavailable(endpoint)
        availability.markAnswered(endpoint)

        assertTrue(availability.isAvailable(endpoint))
    }

    @Test
    fun `a new transport starts with every endpoint available`() {
        val availability = DohEndpointAvailability(nowMs = { 0L }, cooldownMs = 1_000L)

        availability.markUnavailable(endpoint)
        availability.reset()

        assertTrue(availability.isAvailable(endpoint))
    }

    @Test
    fun `only a response with the query's id is an answer to it`() {
        val query = header(transactionId = 0x1234, response = false)
        val answer = header(transactionId = 0x1234, response = true)

        assertTrue(DnsMessage.isResponseTo(answer, DnsMessage.transactionId(query)))
        assertFalse(DnsMessage.isResponseTo(query, DnsMessage.transactionId(query)))
        assertFalse(DnsMessage.isResponseTo(header(0x4321, response = true), DnsMessage.transactionId(query)))
        assertFalse(DnsMessage.isResponseTo(ByteArray(4), DnsMessage.transactionId(query)))
    }

    private fun header(transactionId: Int, response: Boolean): ByteArray {
        val flags = if (response) 0x8180 else 0x0100
        return byteArrayOf(
            (transactionId ushr 8).toByte(),
            transactionId.toByte(),
            (flags ushr 8).toByte(),
            flags.toByte(),
            0, 1, 0, 0, 0, 0, 0, 0,
        )
    }

    private fun response(header: String, body: ByteArray, status: String = "HTTP/1.1 200 OK") =
        response(header, String(body, StandardCharsets.ISO_8859_1), status)

    private fun response(header: String, body: String, status: String = "HTTP/1.1 200 OK") =
        ByteArrayInputStream(
            "$status\r\n$header\r\n\r\n$body".toByteArray(StandardCharsets.ISO_8859_1),
        )
}
