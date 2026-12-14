package com.camoufox.browser.privacy

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.StandardConstants

/**
 * Live egress verification helpers used by the privacy dashboard and the
 * emulator tunnel tests. Every value is measured, never assumed:
 *
 *  - [cloudflareTrace]  GET https://www.cloudflare.com/cdn-cgi/trace — reports
 *                       the caller's egress IP and `warp=on|off`;
 *  - [torCheck]         GET https://check.torproject.org/api/ip through a
 *                       local SOCKS5 with *remote* DNS (ATYP=DOMAIN), so the
 *                       check itself cannot leak a DNS query to the system
 *                       resolver — the same property the browser gets from
 *                       `network.proxy.socks_remote_dns`.
 */
object Egress {

    data class Trace(val ip: String?, val warp: String?, val loc: String?)

    data class TorCheck(val isTor: Boolean, val ip: String?)

    /** Direct (or through the active VpnService TUN) Cloudflare trace. */
    fun cloudflareTrace(timeoutMs: Int = 15_000): Trace {
        // The first request right after a tunnel comes up can race the
        // WireGuard session establishment and come back empty/truncated;
        // one retry with a logged warning keeps the probe honest.
        var last: IOException? = null
        repeat(2) { attempt ->
            try {
                return parseTrace(
                    httpGet(
                        host = "www.cloudflare.com",
                        path = "/cdn-cgi/trace",
                        useTls = true,
                        timeoutMs = timeoutMs,
                    ),
                )
            } catch (e: IOException) {
                last = e
                Log.w("Egress", "cloudflareTrace attempt ${attempt + 1} failed: $e")
            }
        }
        throw last!!
    }

    /** Same trace, but through a SOCKS5 proxy (Tor). */
    fun cloudflareTraceViaSocks(socksPort: Int, timeoutMs: Int = 20_000): Trace =
        parseTrace(
            httpGet(
                host = "www.cloudflare.com",
                path = "/cdn-cgi/trace",
                useTls = true,
                timeoutMs = timeoutMs,
                socksPort = socksPort,
            ),
        )

    /** IsTor check through the local Tor SOCKS port (remote DNS). */
    fun torCheck(socksPort: Int, timeoutMs: Int = 25_000): TorCheck {
        val body = httpGet(
            host = "check.torproject.org",
            path = "/api/ip",
            useTls = true,
            timeoutMs = timeoutMs,
            socksPort = socksPort,
        )
        val isTor = body.contains("\"IsTor\":true") || body.contains("\"IsTor\": true")
        val ip = Regex("\"IP\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        return TorCheck(isTor, ip)
    }

    fun parseTrace(body: String): Trace {
        fun field(name: String): String? =
            Regex("^$name=(.*)$", RegexOption.MULTILINE).find(body)?.groupValues?.get(1)?.trim()
        return Trace(ip = field("ip"), warp = field("warp"), loc = field("loc"))
    }

    /**
     * Minimal HTTP/1.1 GET over a plain or SOCKS5-proxied TLS socket.
     * SOCKS5 handshake uses ATYP=DOMAIN so the hostname is resolved by the
     * proxy (Tor), never by the device.
     */
    internal fun httpGet(
        host: String,
        path: String,
        useTls: Boolean,
        timeoutMs: Int,
        socksPort: Int? = null,
    ): String {
        val plain = if (socksPort != null) {
            socks5Connect("127.0.0.1", socksPort, host, if (useTls) 443 else 80, timeoutMs)
        } else {
            Socket().apply {
                connect(InetSocketAddress(host, if (useTls) 443 else 80), timeoutMs)
                soTimeout = timeoutMs
            }
        }
        val socket: Socket = if (useTls) {
            val factory = SSLContext.getDefault().socketFactory
            // SNI = host; certificate validated against the host CA store.
            val ssl = factory.createSocket(plain, host, 443, true) as SSLSocket
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            ssl
        } else {
            plain
        }
        socket.use { s ->
            val out = BufferedOutputStream(s.getOutputStream())
            val request = buildString {
                append("GET $path HTTP/1.1\r\n")
                append("Host: $host\r\n")
                append("User-Agent: CamoufoxAndroid/1.0\r\n")
                append("Accept: */*\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(request.toByteArray(Charsets.US_ASCII))
            out.flush()
            val body = s.getInputStream().readBytes()
            val text = String(body, Charsets.UTF_8)
            val idx = text.indexOf("\r\n\r\n")
            if (idx < 0) {
                // Surface what actually came back (empty? binary? truncated?)
                // so a black-hole vs. a bad payload is distinguishable.
                val head = text.take(240).map { c ->
                    if (c.code in 32..126) c else '·'
                }.joinToString("")
                throw IOException("malformed HTTP response (len=${body.size}, head=$head)")
            }
            val code = text.substringAfter("HTTP/1.").substringAfter(' ').take(3).toIntOrNull()
            if (code == null || code !in 200..399) {
                throw IOException("HTTP ${code ?: "?"} from $host$path")
            }
            val raw = text.substring(idx + 4)
            return if (text.contains("Transfer-Encoding: chunked", ignoreCase = true)) {
                dechunk(raw)
            } else {
                raw
            }
        }
    }

    private fun dechunk(input: String): String {
        val out = StringBuilder()
        var rest = input
        while (true) {
            val lineEnd = rest.indexOf("\r\n")
            if (lineEnd < 0) break
            val size = rest.substring(0, lineEnd).trim().toIntOrNull(16) ?: break
            if (size == 0) break
            val start = lineEnd + 2
            if (start + size > rest.length) break
            out.append(rest, start, start + size)
            rest = rest.substring(start + size + 2)
        }
        return out.toString()
    }

    /** SOCKS5 no-auth CONNECT with remote (domain) name resolution. */
    private fun socks5Connect(
        proxyHost: String,
        proxyPort: Int,
        targetHost: String,
        targetPort: Int,
        timeoutMs: Int,
    ): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
        socket.soTimeout = timeoutMs
        try {
            val out = BufferedOutputStream(socket.getOutputStream())
            val input: InputStream = BufferedInputStream(socket.getInputStream())

            // greeting: version 5, 1 method, no-auth
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greeting = readFully(input, 2)
            require(greeting[0] == 0x05.toByte() && greeting[1] == 0x00.toByte()) {
                "SOCKS5 auth negotiation failed"
            }

            // CONNECT request, ATYP = domain name (remote DNS)
            val hostBytes = targetHost.toByteArray(Charsets.US_ASCII)
            require(hostBytes.size <= 255) { "hostname too long" }
            val portHi = ((targetPort ushr 8) and 0xff).toByte()
            val portLo = (targetPort and 0xff).toByte()
            val request = byteArrayOf(
                0x05, 0x01, 0x00,
                0x03, hostBytes.size.toByte(),
            ) + hostBytes + byteArrayOf(portHi, portLo)
            out.write(request)
            out.flush()

            val head = readFully(input, 4)
            require(head[0] == 0x05.toByte()) { "bad SOCKS5 version" }
            val rep = head[1].toInt() and 0xff
            require(rep == 0x00) { "SOCKS5 connect refused (code $rep)" }
            val atyp = head[3].toInt() and 0xff
            when (atyp) {
                0x01 -> readFully(input, 4)
                0x03 -> readFully(input, readFully(input, 1)[0].toInt() and 0xff)
                0x04 -> readFully(input, 16)
                else -> throw IOException("SOCKS5 bad ATYP $atyp")
            }
            readFully(input, 2) // port
            return socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun readFully(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) throw IOException("SOCKS5 stream closed")
            off += r
        }
        return buf
    }
}
