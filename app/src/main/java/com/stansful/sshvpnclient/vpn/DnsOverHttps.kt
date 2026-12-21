package com.stansful.sshvpnclient.vpn

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * DNS over HTTPS (RFC 8484) as the SSH tunnel's resolver.
 *
 * A query is POSTed to a public resolver over TLS, and that TLS session runs on an SSH
 * `direct-tcpip` channel: the lookup is encrypted to the SSH server, and again from there to the
 * resolver, so neither the network the phone is on nor the network the server is on sees the name.
 * Plain DNS over TCP stays the fallback - see [KotlinTunForwarder.forwardDnsQuery].
 */
internal data class DohEndpoint(
    /** The name the certificate is checked against, sent as SNI and as the `Host` header. */
    val host: String,
    /** The numeric address the SSH server dials. */
    val address: String,
    val port: Int = DohEndpoints.HTTPS_PORT,
    val path: String = DohEndpoints.QUERY_PATH,
)

internal object DohEndpoints {
    const val HTTPS_PORT = 443
    const val QUERY_PATH = "/dns-query"

    /**
     * Both resolvers answer on their IP with a certificate that also covers their name, so the
     * address needs no lookup of its own - a name here would have to be resolved before the tunnel
     * can resolve anything.
     */
    val defaults: List<DohEndpoint> = listOf(
        DohEndpoint(host = "cloudflare-dns.com", address = "1.1.1.1"),
        DohEndpoint(host = "dns.google", address = "8.8.8.8"),
    )
}

/**
 * Just enough HTTP/1.1 for one DoH request per connection.
 *
 * Everything here is defensive: a response that is not a plain 200 with a body that can be framed
 * is an [IOException], which sends the caller on to plain DNS rather than being guessed at.
 */
internal object DohHttp {
    const val MAX_HEADER_BYTES = 8 * 1024
    const val MAX_BODY_BYTES = 4 * 1024

    private const val CRLF = "\r\n"
    private const val STATUS_OK = 200
    private const val LINE_FEED = '\n'.code
    private const val READ_BUFFER_BYTES = 1_024

    fun buildRequest(endpoint: DohEndpoint, query: ByteArray): ByteArray {
        val head = buildString {
            append("POST ").append(endpoint.path).append(" HTTP/1.1").append(CRLF)
            append("Host: ").append(endpoint.host).append(CRLF)
            append("Accept: application/dns-message").append(CRLF)
            append("Content-Type: application/dns-message").append(CRLF)
            append("Content-Length: ").append(query.size).append(CRLF)
            // One request per connection: the answer is framed by its own headers and by the close.
            append("Connection: close").append(CRLF)
            append(CRLF)
        }
        return head.toByteArray(StandardCharsets.US_ASCII) + query
    }

    /** The DNS message of a 200 response; anything else throws, and the caller falls back. */
    fun readResponse(input: InputStream): ByteArray {
        val source = if (input is BufferedInputStream) input else BufferedInputStream(input)
        val statusLine = readLine(source) ?: throw EOFException("DoH response has no status line")
        val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
            ?: throw IOException("Malformed DoH status line: $statusLine")
        val headers = readHeaders(source)
        if (status != STATUS_OK) throw IOException("DoH server answered HTTP $status")
        val body = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
                readChunkedBody(source)
            headers.containsKey("content-length") ->
                readFixedBody(source, contentLength(headers.getValue("content-length")))
            else -> readToEnd(source)
        }
        if (body.isEmpty()) throw IOException("DoH response body is empty")
        return body
    }

    private fun contentLength(value: String): Int =
        value.toIntOrNull() ?: throw IOException("Malformed DoH Content-Length: $value")

    private fun readHeaders(source: InputStream): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        var bytes = 0
        while (true) {
            val line = readLine(source) ?: throw EOFException("DoH response headers ended early")
            if (line.isEmpty()) return headers
            bytes += line.length + 1
            if (bytes > MAX_HEADER_BYTES) throw IOException("DoH response headers are too large")
            val separator = line.indexOf(':')
            if (separator <= 0) throw IOException("Malformed DoH response header: $line")
            headers[line.substring(0, separator).trim().lowercase()] =
                line.substring(separator + 1).trim()
        }
    }

    /** One header line or the status line without its line ending; null at the end of the stream. */
    private fun readLine(source: InputStream): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = source.read()
            if (byte < 0) return if (line.size() == 0) null else finishLine(line)
            if (byte == LINE_FEED) return finishLine(line)
            if (line.size() >= MAX_HEADER_BYTES) throw IOException("DoH response line is too long")
            line.write(byte)
        }
    }

    private fun finishLine(line: ByteArrayOutputStream): String =
        String(line.toByteArray(), StandardCharsets.US_ASCII).removeSuffix("\r")

    private fun readFixedBody(source: InputStream, length: Int): ByteArray {
        if (length <= 0 || length > MAX_BODY_BYTES) {
            throw IOException("DoH response length is $length bytes")
        }
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = source.read(body, read, length - read)
            if (count < 0) throw EOFException("DoH response body ended after $read of $length bytes")
            read += count
        }
        return body
    }

    private fun readChunkedBody(source: InputStream): ByteArray {
        val body = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(source) ?: throw EOFException("DoH chunked body ended early")
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)?.takeIf { it >= 0 }
            if (size == null || body.size() + size > MAX_BODY_BYTES) {
                throw IOException("Malformed or oversized DoH chunk: $sizeLine")
            }
            if (size == 0) return body.toByteArray()
            body.write(readFixedBody(source, size))
            val terminator = readLine(source)
            if (terminator == null || terminator.isNotEmpty()) {
                throw IOException("Malformed DoH chunk terminator")
            }
        }
    }

    private fun readToEnd(source: InputStream): ByteArray {
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) return body.toByteArray()
            body.write(buffer, 0, count)
            if (body.size() > MAX_BODY_BYTES) throw IOException("DoH response body is too large")
        }
    }
}

/**
 * The two streams of an SSH channel as a [Socket], which is all an SSLSocket needs to run TLS on
 * top of them: the handshake, the records and the certificate check are the platform's, only the
 * transport underneath is the SSH channel.
 *
 * Timeouts are not this socket's business. The forwarder disconnects the channel when a query runs
 * out of time, and that fails the reads here - a socket timeout would have to interrupt a read that
 * the channel cannot interrupt.
 */
internal class SshChannelSocket(
    private val input: InputStream,
    private val output: OutputStream,
    private val remoteAddress: InetAddress,
    private val remotePort: Int,
) : Socket() {
    private var closed = false
    private var readTimeoutMs = 0

    override fun getInputStream(): InputStream = input

    override fun getOutputStream(): OutputStream = output

    override fun connect(endpoint: SocketAddress?) = Unit

    override fun connect(endpoint: SocketAddress?, timeout: Int) = Unit

    override fun isConnected(): Boolean = !closed

    override fun isClosed(): Boolean = closed

    override fun isInputShutdown(): Boolean = closed

    override fun isOutputShutdown(): Boolean = closed

    /** The channel is the forwarder's to close; closing this view only marks it closed. */
    override fun close() {
        closed = true
    }

    override fun setSoTimeout(timeout: Int) {
        readTimeoutMs = timeout
    }

    override fun getSoTimeout(): Int = readTimeoutMs

    override fun setTcpNoDelay(on: Boolean) = Unit

    override fun getTcpNoDelay(): Boolean = true

    override fun shutdownInput() = Unit

    override fun shutdownOutput() = Unit

    override fun getInetAddress(): InetAddress = remoteAddress

    override fun getPort(): Int = remotePort

    override fun getRemoteSocketAddress(): SocketAddress = InetSocketAddress(remoteAddress, remotePort)
}

/**
 * The DoH endpoints that recently failed, and until when to leave them out.
 *
 * Plain DNS is always there as the fallback, so a broken endpoint costs one slow query per cooldown
 * instead of one per lookup. Marks go with the transport: a new SSH session reaches the endpoints
 * over a new path, and what failed there says nothing about this one.
 */
internal class DohEndpointAvailability(
    private val nowMs: () -> Long,
    private val cooldownMs: Long = DOH_ENDPOINT_COOLDOWN_MS,
) {
    private val unavailableUntilMs = ConcurrentHashMap<String, Long>()

    fun isAvailable(endpoint: DohEndpoint): Boolean {
        val untilMs = unavailableUntilMs[endpoint.host] ?: return true
        if (nowMs() < untilMs) return false
        unavailableUntilMs.remove(endpoint.host, untilMs)
        return true
    }

    fun markUnavailable(endpoint: DohEndpoint) {
        unavailableUntilMs[endpoint.host] = nowMs() + cooldownMs
    }

    fun markAnswered(endpoint: DohEndpoint) {
        unavailableUntilMs.remove(endpoint.host)
    }

    fun reset() {
        unavailableUntilMs.clear()
    }

    companion object {
        const val DOH_ENDPOINT_COOLDOWN_MS = 5 * 60_000L
    }
}
