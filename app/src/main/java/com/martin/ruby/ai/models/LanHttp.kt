package com.martin.ruby.ai.models

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Which addresses Ruby may reach with plain http://: only the user's own network. Android's
 * network security config can't name address ranges, so this is the rule, in code, for the
 * Cloud or PC models' connections; everything else in Ruby stays https-only.
 */
object LocalAddress {

    /**
     * Whether [address] is on the user's own network: home Wi-Fi (10.x.x.x, 172.16-31.x.x,
     * 192.168.x.x), Tailscale (100.64-127.x.x), link-local, or the phone itself; for IPv6, the
     * same kinds (fc00::/7, fe80::/10, ::1).
     */
    fun isLocal(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        val b = address.address.map { it.toInt() and 0xff }
        return when (address) {
            is Inet4Address -> b[0] == 100 && b[1] in 64..127 // Tailscale (carrier-grade NAT range)
            is Inet6Address -> (b[0] and 0xfe) == 0xfc // unique local
            else -> false
        }
    }

    /** Whether a typed host is an IP address on the user's own network (no lookup). */
    fun isLocalLiteral(host: String): Boolean = literal(host)?.let(::isLocal) ?: false

    private fun literal(host: String): InetAddress? {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        val ipv4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(h)
        return when {
            ipv4 != null -> {
                val parts = ipv4.groupValues.drop(1).map { it.toInt() }
                if (parts.any { it > 255 }) null else InetAddress.getByAddress(parts.map { it.toByte() }.toByteArray())
            }
            h.contains(':') && h.all { it.isLetterOrDigit() || it == ':' || it == '.' } -> try {
                InetAddress.getByName(h) // an IPv6 literal: no lookup
            } catch (e: Exception) {
                null
            }
            else -> null
        }
    }

    /**
     * For a plain http:// [url] to the user's own network, the address to connect to (looked up
     * once, so the name can't change to an outside address in between). Null for https:// and for
     * the phone itself (Android's network config allows those). Throws [NotLocal] for http:// to
     * anywhere else. Blocks for the lookup: call it off the main thread.
     */
    fun cleartextTarget(url: URL): InetAddress? {
        if (!url.protocol.equals("http", ignoreCase = true)) return null
        val host = url.host.orEmpty()
        val addresses = literal(host)?.let { listOf(it) } ?: try {
            InetAddress.getAllByName(host).toList()
        } catch (e: Exception) {
            throw IOException("Couldn't find \"$host\" on the network (${e.message ?: e.javaClass.simpleName}).", e)
        }
        if (addresses.isEmpty() || !addresses.all(::isLocal)) throw NotLocal(host)
        val first = addresses.first()
        return if (first.isLoopbackAddress) null else first
    }

    class NotLocal(host: String) : IOException(
        "Ruby only uses plain http:// for addresses on your own network (home Wi-Fi or Tailscale), and $host isn't one. " +
            "For anything else, use https://."
    )
}

/**
 * A small HTTP/1.1 connection for plain http:// to the user's own PC ([LocalAddress]): what
 * Ruby's model chat needs (GET and POST, request headers, status, Content-Length and chunked
 * replies, streamed reading, and disconnect to stop). Closing it ([disconnect]) stops a reply
 * partway, as with Android's own connection.
 */
class LanHttpConnection(url: URL, private val address: InetAddress) : HttpURLConnection(url) {

    private val requestHeaders = linkedMapOf<String, String>()
    private val body = ByteArrayOutputStream()
    private var socket: Socket? = null
    private var sent = false
    private var code = -1
    private var message: String? = null
    private var replyHeaders: Map<String, String> = emptyMap()
    private var input: InputStream? = null

    private val port get() = if (url.port > 0) url.port else 80

    override fun setRequestProperty(key: String, value: String) {
        requestHeaders[key] = value
    }

    override fun addRequestProperty(key: String, value: String) {
        requestHeaders[key] = requestHeaders[key]?.let { "$it, $value" } ?: value
    }

    override fun getRequestProperty(key: String): String? = requestHeaders[key]

    override fun connect() {
        if (socket != null) return
        val s = Socket()
        s.connect(InetSocketAddress(address, port), connectTimeout)
        s.soTimeout = readTimeout
        socket = s
        connected = true
    }

    override fun getOutputStream(): OutputStream {
        if (sent) throw IOException("The request was already sent.")
        doOutput = true
        return body
    }

    private fun exchange() {
        if (sent) return
        sent = true
        connect()
        val s = socket ?: throw IOException("Not connected.")
        val bytes = body.toByteArray()
        val head = StringBuilder()
            .append("$requestMethod ${url.file.ifEmpty { "/" }} HTTP/1.1\r\n")
            .append("Host: ${url.host}:$port\r\n")
            .append("Connection: close\r\n")
        requestHeaders.forEach { (k, v) -> head.append("$k: $v\r\n") }
        if (doOutput || requestMethod == "POST") head.append("Content-Length: ${bytes.size}\r\n")
        head.append("\r\n")
        val out = BufferedOutputStream(s.getOutputStream())
        out.write(head.toString().toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()

        val raw = BufferedInputStream(s.getInputStream())
        val status = readLine(raw) ?: throw IOException("The PC closed the connection without answering.")
        val parts = status.split(' ', limit = 3)
        code = parts.getOrNull(1)?.toIntOrNull() ?: throw IOException("The PC's answer wasn't HTTP: ${status.take(80)}")
        message = parts.getOrNull(2)
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(raw) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        replyHeaders = headers
        input = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> ChunkedInput(raw)
            headers["content-length"]?.toLongOrNull() != null -> LimitedInput(raw, headers.getValue("content-length").toLong())
            else -> raw
        }
    }

    override fun getResponseCode(): Int {
        exchange()
        return code
    }

    override fun getResponseMessage(): String? {
        exchange()
        return message
    }

    override fun getInputStream(): InputStream {
        exchange()
        if (code >= 400) throw IOException("The PC answered $code ${message.orEmpty()}".trim())
        return input ?: throw IOException("No answer.")
    }

    override fun getErrorStream(): InputStream? = if (sent && code >= 400) input else null

    override fun getHeaderField(name: String?): String? = name?.let { replyHeaders[it.lowercase()] }

    override fun getContentType(): String? = getHeaderField("content-type")

    override fun disconnect() {
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    override fun usingProxy() = false

    private class ChunkedInput(private val raw: InputStream) : InputStream() {
        private var left = 0L
        private var done = false

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done) return -1
            if (left == 0L) {
                val size = readLine(raw) ?: return (-1).also { done = true }
                left = size.substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("Bad chunk size: ${size.take(20)}")
                if (left == 0L) {
                    done = true
                    return -1
                }
            }
            val n = raw.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("The PC stopped partway.")
            left -= n
            if (left == 0L) readLine(raw) // the line break after each chunk
            return n
        }
    }

    private class LimitedInput(private val raw: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else raw.read().also { if (it >= 0) left-- }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = raw.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    companion object {
        /** One header or chunk line, without its line break; null at the end. */
        internal fun readLine(input: InputStream): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c < 0) return if (bytes.size() == 0) null else bytes.toString(Charsets.ISO_8859_1.name())
                if (c == '\n'.code) break
                if (c != '\r'.code) bytes.write(c)
            }
            return bytes.toString(Charsets.ISO_8859_1.name())
        }
    }
}

/** Android 17's "Local network access" permission, needed to reach the user's PC on the home network. */
object LocalNetworkPermission {

    const val NAME = "android.permission.ACCESS_LOCAL_NETWORK"

    /** Whether reaching [baseUrl] needs the permission: plain http:// to anything but the phone itself, on Android 17+. */
    fun neededFor(baseUrl: String, sdk: Int = android.os.Build.VERSION.SDK_INT): Boolean {
        if (sdk < 37) return false
        val uri = try {
            java.net.URI(baseUrl.trim())
        } catch (e: Exception) {
            return false
        }
        val host = uri.host?.lowercase() ?: return false
        if (host == "localhost" || host.startsWith("127.")) return false
        return uri.scheme.equals("http", ignoreCase = true) || LocalAddress.isLocalLiteral(host)
    }

    fun granted(context: android.content.Context): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(context, NAME) == android.content.pm.PackageManager.PERMISSION_GRANTED

    const val ASK =
        "Ruby needs \"Local network access\" to reach your PC on your home network. Allow it when Android asks, then try again."
}
