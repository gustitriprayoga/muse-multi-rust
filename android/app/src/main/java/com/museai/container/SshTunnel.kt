package com.museai.container

import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.museai.container.ui.ProxySettings
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.util.Properties
import kotlin.concurrent.thread

/**
 * Tunnel SSH manual seperti versi Windows: aplikasi membuka sesi SSH ke host:port
 * memakai username/password, lalu menyediakan HTTP proxy lokal di 127.0.0.1:<port acak>.
 * WebView diarahkan ke HTTP proxy lokal itu (ProxyConfig "http://127.0.0.1:<port>"),
 * BUKAN langsung ke host SSH. HTTP proxy dipakai karena WebView/Chromium jauh lebih
 * konsisten dengan HTTP CONNECT daripada SOCKS ("socks://" bisa dipetakan ke SOCKS4).
 *
 * Password hanya hidup di memori selama sesi SSH; tidak pernah ditulis ke log.
 */
object SshTunnel {
    @Volatile
    var localPort: Int = 0
        private set

    @Volatile
    var lastMessage: String = ""
        private set

    private var session: Session? = null
    private var server: HttpProxyServer? = null

    @Volatile
    private var token: Int = 0

    data class Config(
        val host: String,
        val sshPort: Int,
        val user: String,
        val password: String
    )

    fun configProblem(settings: ProxySettings): String? {
        val host = settings.host.trim()
        val user = settings.username.trim()
        val port = settings.port.trim().toIntOrNull() ?: 0
        if (host.isEmpty()) return "Host SSH belum diisi"
        if (port !in 1..65535) return "Port SSH tidak valid (1-65535)"
        if (user.isEmpty()) return "User SSH belum diisi"
        if (settings.password.isEmpty()) return "Password SSH belum diisi"
        return null
    }

    /** URL proxy lokal untuk WebView. Jangan pernah berisi host SSH. */
    fun proxyUrl(port: Int): String = "http://127.0.0.1:$port"

    /**
     * Mulai tunnel. Callback dipanggil dari thread background:
     * (berhasil, pesan untuk UI, port proxy lokal).
     */
    @Synchronized
    fun start(settings: ProxySettings, onResult: (Boolean, String, Int) -> Unit) {
        stop()
        val myToken = ++token
        val problem = configProblem(settings)
        if (problem != null) {
            lastMessage = problem
            onResult(false, problem, 0)
            return
        }
        val config = Config(
            host = settings.host.trim(),
            sshPort = settings.port.trim().toInt(),
            user = settings.username.trim(),
            password = settings.password
        )
        thread(name = "muse-ssh-tunnel", isDaemon = true) {
            var newSession: Session? = null
            try {
                val jsch = JSch()
                val s = jsch.getSession(config.user, config.host, config.sshPort)
                s.setPassword(config.password)
                val props = Properties().apply {
                    put("StrictHostKeyChecking", "no")
                    put("PreferredAuthentications", "password,keyboard-interactive")
                    put("PubkeyAuthentication", "no")
                    put("ConnectTimeout", "10000")
                    put("ServerAliveInterval", "30000")
                    put("ServerAliveCountMax", "3")
                }
                s.setConfig(props)
                s.connect(10_000)
                if (myToken != token) {
                    runCatching { s.disconnect() }
                    return@thread
                }
                newSession = s
                val socks = HttpProxyServer { openSshChannel(s, it) }
                if (myToken != token) {
                    runCatching { socks.close() }
                    runCatching { s.disconnect() }
                    return@thread
                }
                server = socks
                session = s
                localPort = socks.port
                lastMessage = "Proxy aktif (HTTP 127.0.0.1:${socks.port} via ${config.host})"
                onResult(true, lastMessage, socks.port)
            } catch (e: Exception) {
                runCatching { newSession?.disconnect() }
                runCatching { server?.close() }
                server = null
                session = null
                localPort = 0
                lastMessage = tunnelError(e)
                onResult(false, lastMessage, 0)
            }
        }
    }

    @Synchronized
    fun stop() {
        token++
        runCatching { server?.close() }
        runCatching { session?.disconnect() }
        server = null
        session = null
        localPort = 0
    }

    private fun openSshChannel(session: Session, target: HttpProxyProtocol.Target): TunnelChannel {
        if (!session.isConnected) throw IllegalStateException("Sesi SSH sudah terputus")
        val channel = session.openChannel("direct-tcpip") as ChannelDirectTCPIP
        channel.setHost(target.host)
        channel.setPort(target.port)
        channel.connect(10_000)
        return object : TunnelChannel {
            override val input: InputStream get() = channel.inputStream
            override val output: OutputStream get() = channel.outputStream
            override fun close() {
                runCatching { channel.disconnect() }
            }
        }
    }

    private fun tunnelError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Auth fail", ignoreCase = true) ||
                msg.contains("auth cancel", ignoreCase = true) ->
                "Tunnel gagal: user/password SSH ditolak"
            e is java.net.UnknownHostException -> "Tunnel gagal: host SSH tidak ditemukan"
            e is java.net.ConnectException ->
                "Tunnel gagal: tidak bisa terhubung ke host/port SSH"
            e is java.net.SocketTimeoutException ->
                "Tunnel gagal: koneksi SSH timeout"
            msg.isNotBlank() -> "Tunnel gagal: $msg"
            else -> "Tunnel gagal: periksa host/port/user/password SSH"
        }
    }
}

/** Kanal dua arah ke target; di produksi dibungkus channel direct-tcpip JSch. */
internal interface TunnelChannel : Closeable {
    val input: InputStream
    val output: OutputStream
}

/**
 * HTTP proxy lokal di 127.0.0.1. Melayani CONNECT (HTTPS) dan request HTTP biasa
 * (absolute-form seperti "GET http://host/path HTTP/1.1"), lalu meneruskan seluruh
 * byte lewat kanal SSH.
 */
internal class HttpProxyServer(
    private val openChannel: (HttpProxyProtocol.Target) -> TunnelChannel
) : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort

    @Volatile
    private var running = true

    private val acceptThread = thread(name = "muse-http-proxy-accept", isDaemon = true) {
        while (running) {
            val client = try {
                server.accept()
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                continue
            }
            thread(name = "muse-http-proxy-client", isDaemon = true) {
                handle(client)
            }
        }
    }

    private fun handle(client: Socket) {
        var channel: TunnelChannel? = null
        try {
            client.soTimeout = 15_000
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val request = HttpProxyProtocol.readRequest(input)
            if (request == null) {
                HttpProxyProtocol.writeError(output, 400, "Bad Request")
                return
            }
            channel = try {
                openChannel(request.target)
            } catch (_: Exception) {
                HttpProxyProtocol.writeError(output, 502, "Bad Gateway")
                return
            }
            if (request.connect) {
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
            } else {
                channel.output.write(request.forwardHead)
                channel.output.flush()
            }

            client.soTimeout = 0
            val up = thread(name = "muse-http-proxy-up", isDaemon = true) {
                copy(input, channel.output, client)
            }
            val down = thread(name = "muse-http-proxy-down", isDaemon = true) {
                copy(channel.input, output, client)
            }
            up.join()
            down.join()
        } catch (_: Exception) {
            runCatching { HttpProxyProtocol.writeError(client.getOutputStream(), 502, "Bad Gateway") }
        } finally {
            runCatching { channel?.close() }
            runCatching { client.close() }
        }
    }

    private fun copy(from: InputStream, to: OutputStream, client: Socket) {
        val buffer = ByteArray(16 * 1024)
        try {
            while (running) {
                val read = from.read(buffer)
                if (read < 0) break
                to.write(buffer, 0, read)
                to.flush()
            }
        } catch (_: Exception) {
            // Koneksi ditutup salah satu sisi; keluar dari loop.
        } finally {
            runCatching { client.close() }
        }
    }

    override fun close() {
        running = false
        runCatching { server.close() }
        acceptThread.interrupt()
    }
}

/** Parser HTTP proxy minimal untuk request WebView (CONNECT dan absolute-form). */
internal object HttpProxyProtocol {
    data class Target(val host: String, val port: Int)

    data class Request(
        val connect: Boolean,
        val target: Target,
        val forwardHead: ByteArray
    )

    private const val MAX_HEADER_BYTES = 64 * 1024

    /**
     * Baca header sampai \r\n\r\n. Mengembalikan null bila request tidak valid.
     * Body (bila ada) tidak ikut dibaca sehingga tetap tersedia di stream untuk diteruskan.
     */
    fun readRequest(input: InputStream): Request? {
        val raw = readHead(input) ?: return null
        val text = String(raw, Charsets.ISO_8859_1)
        val lines = text.split("\r\n")
        if (lines.isEmpty()) return null
        val first = lines[0].split(" ")
        if (first.size != 3) return null
        val method = first[0].uppercase()
        val targetText = first[1]
        val version = first[2]
        if (!version.startsWith("HTTP/")) return null

        if (method == "CONNECT") {
            val target = parseHostPort(targetText, 443) ?: return null
            return Request(connect = true, target = target, forwardHead = raw)
        }

        // Request HTTP biasa lewat proxy memakai absolute-form: GET http://host/path HTTP/1.1
        val uri = runCatching { URI(targetText) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", ignoreCase = true)) return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 80
        if (port !in 1..65535) return null
        val path = buildString {
            append(uri.rawPath?.ifEmpty { "/" } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }
        val rewritten = "$method $path $version\r\n" +
            lines.drop(1).joinToString("\r\n") + "\r\n\r\n"
        val headBytes = rewritten.toByteArray(Charsets.ISO_8859_1)
        if (headBytes.size > MAX_HEADER_BYTES) return null
        return Request(connect = false, target = Target(host, port), forwardHead = headBytes)
    }

    private fun readHead(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream()
        var matched = 0
        while (buffer.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            buffer.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return buffer.toByteArray()
        }
        return null
    }

    private fun parseHostPort(value: String, defaultPort: Int): Target? {
        if (value.isBlank()) return null
        val host: String
        val portText: String?
        if (value.startsWith("[")) {
            val end = value.indexOf(']')
            if (end <= 1) return null
            host = value.substring(1, end)
            val rest = value.substring(end + 1)
            portText = when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return null
            }
        } else {
            val idx = value.lastIndexOf(':')
            if (idx < 0) {
                host = value
                portText = null
            } else {
                // Hostname tanpa kurung tidak boleh punya lebih dari satu titik dua.
                if (value.indexOf(':') != idx) return null
                host = value.substring(0, idx)
                portText = value.substring(idx + 1)
            }
        }
        if (host.isBlank()) return null
        val port = if (portText.isNullOrEmpty()) defaultPort else portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return Target(host, port)
    }

    fun writeError(output: OutputStream, code: Int, reason: String) {
        runCatching {
            output.write(
                ("HTTP/1.1 $code $reason\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
                    .toByteArray(Charsets.ISO_8859_1)
            )
            output.flush()
        }
    }
}
