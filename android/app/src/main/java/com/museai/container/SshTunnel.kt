package com.museai.container

import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.museai.container.ui.ProxySettings
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Properties
import kotlin.concurrent.thread

/**
 * Tunnel SSH manual seperti versi Windows: aplikasi membuka sesi SSH ke host:port
 * memakai username/password, lalu menyediakan SOCKS5 lokal di 127.0.0.1:<port acak>.
 * WebView diarahkan ke SOCKS5 lokal itu, BUKAN langsung ke host SSH.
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
    private var server: SocksLocalServer? = null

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

    fun socksUrl(port: Int): String = "socks://127.0.0.1:$port"

    /**
     * Mulai tunnel. Callback dipanggil dari thread background:
     * (berhasil, pesan untuk UI, port SOCKS lokal).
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
                val socks = SocksLocalServer({ s })
                if (myToken != token) {
                    runCatching { socks.close() }
                    runCatching { s.disconnect() }
                    return@thread
                }
                server = socks
                session = s
                localPort = socks.port
                lastMessage = "Proxy aktif (SOCKS5 127.0.0.1:${socks.port} via ${config.host})"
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

/**
 * Server SOCKS5 lokal. Setiap koneksi diteruskan lewat channel direct-tcpip
 * pada sesi SSH yang sudah terautentikasi.
 */
internal class SocksLocalServer(private val sessionProvider: () -> Session) : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort

    @Volatile
    private var running = true

    private val acceptThread = thread(name = "muse-socks-accept", isDaemon = true) {
        while (running) {
            val client = try {
                server.accept()
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                continue
            }
            thread(name = "muse-socks-client", isDaemon = true) {
                handle(client)
            }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 15_000
            val input = client.getInputStream()
            val output = client.getOutputStream()
            if (!Socks5Protocol.negotiate(input, output)) return
            val target = Socks5Protocol.readConnect(input)
            if (target == null) {
                Socks5Protocol.writeFailure(output, Socks5Protocol.REP_COMMAND_NOT_SUPPORTED)
                return
            }
            val session = sessionProvider()
            if (!session.isConnected) {
                Socks5Protocol.writeFailure(output, Socks5Protocol.REP_GENERAL_FAILURE)
                return
            }
            val channel = session.openChannel("direct-tcpip") as ChannelDirectTCPIP
            channel.setHost(target.host)
            channel.setPort(target.port)
            channel.connect(10_000)
            Socks5Protocol.writeSuccess(output)

            client.soTimeout = 0
            val up = thread(name = "muse-socks-up", isDaemon = true) {
                copy(input, channel.outputStream, client)
            }
            val down = thread(name = "muse-socks-down", isDaemon = true) {
                copy(channel.inputStream, output, client)
            }
            up.join()
            down.join()
            runCatching { channel.disconnect() }
        } catch (_: Exception) {
            runCatching { Socks5Protocol.writeFailure(client.getOutputStream(), Socks5Protocol.REP_GENERAL_FAILURE) }
        } finally {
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

/** Parser SOCKS5 minimal tanpa autentikasi wajib (tetap menerima user/pass lokal). */
internal object Socks5Protocol {
    const val REP_GENERAL_FAILURE = 0x01
    const val REP_COMMAND_NOT_SUPPORTED = 0x07

    data class Target(val host: String, val port: Int)

    fun negotiate(input: InputStream, output: OutputStream): Boolean {
        val version = input.read()
        if (version != 5) return false
        val count = input.read()
        if (count <= 0) return false
        val methods = ByteArray(count)
        if (!readFully(input, methods)) return false
        val noAuth = methods.any { (it.toInt() and 0xFF) == 0x00 }
        val userPass = methods.any { (it.toInt() and 0xFF) == 0x02 }
        when {
            noAuth -> {
                output.write(byteArrayOf(5, 0))
                output.flush()
                return true
            }
            userPass -> {
                output.write(byteArrayOf(5, 2))
                output.flush()
                return readUserPassAuth(input, output)
            }
            else -> {
                output.write(byteArrayOf(5, 0xFF.toByte()))
                output.flush()
                return false
            }
        }
    }

    private fun readUserPassAuth(input: InputStream, output: OutputStream): Boolean {
        if (input.read() != 1) return false
        val userLen = input.read()
        if (userLen < 0) return false
        if (!skipFully(input, userLen)) return false
        val passLen = input.read()
        if (passLen < 0) return false
        if (!skipFully(input, passLen)) return false
        output.write(byteArrayOf(1, 0))
        output.flush()
        return true
    }

    fun readConnect(input: InputStream): Target? {
        val header = ByteArray(4)
        if (!readFully(input, header)) return null
        if ((header[0].toInt() and 0xFF) != 5) return null
        if ((header[1].toInt() and 0xFF) != 1) return null
        val host = when (header[3].toInt() and 0xFF) {
            1 -> {
                val ip = ByteArray(4)
                if (!readFully(input, ip)) return null
                InetAddress.getByAddress(ip).hostAddress ?: return null
            }
            3 -> {
                val len = input.read()
                if (len <= 0) return null
                val name = ByteArray(len)
                if (!readFully(input, name)) return null
                String(name, Charsets.ISO_8859_1)
            }
            4 -> {
                val ip = ByteArray(16)
                if (!readFully(input, ip)) return null
                InetAddress.getByAddress(ip).hostAddress ?: return null
            }
            else -> return null
        }
        val port = ByteArray(2)
        if (!readFully(input, port)) return null
        val portNumber = ((port[0].toInt() and 0xFF) shl 8) or (port[1].toInt() and 0xFF)
        if (portNumber !in 1..65535) return null
        return Target(host, portNumber)
    }

    fun writeSuccess(output: OutputStream) {
        output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        output.flush()
    }

    fun writeFailure(output: OutputStream, code: Int) {
        output.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
        output.flush()
    }

    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun skipFully(input: InputStream, count: Int): Boolean {
        var left = count
        val buffer = ByteArray(64)
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(left, buffer.size))
            if (read < 0) return false
            left -= read
        }
        return true
    }
}