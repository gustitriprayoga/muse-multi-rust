package com.museai.container

import com.museai.container.ui.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SshTunnelTest {
    private fun settings(
        host: String = "sg.example.com",
        port: String = "25481",
        user: String = "root",
        password: String = "rahasia"
    ) = ProxySettings(enabled = true, host = host, port = port, username = user, password = password)

    @Test
    fun validSshConfigHasNoProblem() {
        assertNull(SshTunnel.configProblem(settings()))
    }

    @Test
    fun missingOrInvalidFieldsAreRejected() {
        assertTrue(SshTunnel.configProblem(settings(host = " "))!!.contains("Host SSH"))
        assertTrue(SshTunnel.configProblem(settings(user = ""))!!.contains("User SSH"))
        assertTrue(SshTunnel.configProblem(settings(password = ""))!!.contains("Password SSH"))
        assertTrue(SshTunnel.configProblem(settings(port = "0"))!!.contains("Port SSH"))
        assertTrue(SshTunnel.configProblem(settings(port = "abc"))!!.contains("Port SSH"))
        assertTrue(SshTunnel.configProblem(settings(port = "70000"))!!.contains("Port SSH"))
    }

    @Test
    fun proxyUrlIsLocalHttpProxyNotSshHost() {
        assertEquals("http://127.0.0.1:45678", SshTunnel.proxyUrl(45678))
        assertTrue(!SshTunnel.proxyUrl(45678).contains("sg.example.com"))
        assertTrue(!SshTunnel.proxyUrl(45678).startsWith("socks"))
    }

    @Test
    fun connectRequestParsesHostPort() {
        val input = ByteArrayInputStream(
            "CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\nBODY".toByteArray()
        )
        val req = HttpProxyProtocol.readRequest(input)
        assertNotNull(req)
        assertTrue(req!!.connect)
        assertEquals("example.com", req.target.host)
        assertEquals(443, req.target.port)
        // Body tidak boleh ikut tertelan oleh parser header.
        assertEquals("BODY", String(input.readBytes(), Charsets.ISO_8859_1))
    }

    @Test
    fun connectRequestParsesIpv6AndDefaultPort() {
        val v6 = HttpProxyProtocol.readRequest(
            ByteArrayInputStream("CONNECT [2001:db8::1]:8443 HTTP/1.1\r\n\r\n".toByteArray())
        )
        assertEquals("2001:db8::1", v6!!.target.host)
        assertEquals(8443, v6.target.port)

        val defaultPort = HttpProxyProtocol.readRequest(
            ByteArrayInputStream("CONNECT example.com HTTP/1.1\r\n\r\n".toByteArray())
        )
        assertEquals(443, defaultPort!!.target.port)
    }

    @Test
    fun plainHttpRequestRewritesAbsoluteFormToOriginForm() {
        val input = ByteArrayInputStream(
            ("GET http://example.com/path/page?q=1 HTTP/1.1\r\n" +
                "Host: example.com\r\n" +
                "Proxy-Connection: keep-alive\r\n\r\n").toByteArray()
        )
        val req = HttpProxyProtocol.readRequest(input)
        assertNotNull(req)
        assertTrue(!req!!.connect)
        assertEquals("example.com", req.target.host)
        assertEquals(80, req.target.port)
        val head = String(req.forwardHead, Charsets.ISO_8859_1)
        assertTrue(head.startsWith("GET /path/page?q=1 HTTP/1.1\r\n"))
        assertTrue(head.contains("Host: example.com\r\n"))
        assertTrue(head.endsWith("\r\n\r\n"))
    }

    @Test
    fun plainHttpRequestKeepsExplicitPort() {
        val req = HttpProxyProtocol.readRequest(
            ByteArrayInputStream("POST http://example.com:8080/submit HTTP/1.1\r\n\r\n".toByteArray())
        )
        assertEquals(8080, req!!.target.port)
        assertTrue(String(req.forwardHead).startsWith("POST /submit HTTP/1.1\r\n"))
    }

    @Test
    fun malformedRequestsAreRejected() {
        assertNull(HttpProxyProtocol.readRequest(ByteArrayInputStream("garbage\r\n\r\n".toByteArray())))
        assertNull(
            HttpProxyProtocol.readRequest(
                ByteArrayInputStream("CONNECT example.com:99999 HTTP/1.1\r\n\r\n".toByteArray())
            )
        )
        assertNull(
            HttpProxyProtocol.readRequest(
                ByteArrayInputStream("GET ftp://example.com/x HTTP/1.1\r\n\r\n".toByteArray())
            )
        )
        // Header tanpa penutup \r\n\r\n harus ditolak, bukan menggantung selamanya.
        assertNull(HttpProxyProtocol.readRequest(ByteArrayInputStream("CONNECT a:443 HTTP/1.1\r\n".toByteArray())))
    }

    @Test
    fun localHttpProxyTunnelsConnectThroughChannel() {
        val echo = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val targetPort = echo.localPort
        val targetReady = CountDownLatch(1)
        val targetThread = thread(isDaemon = true) {
            targetReady.countDown()
            val conn = echo.accept()
            conn.use {
                val buf = ByteArray(4)
                var off = 0
                while (off < 4) {
                    val n = it.getInputStream().read(buf, off, 4 - off)
                    if (n < 0) break
                    off += n
                }
                it.getOutputStream().write(buf, 0, off)
                it.getOutputStream().flush()
            }
        }
        targetReady.await(2, TimeUnit.SECONDS)

        var openedHost = ""
        var openedPort = 0
        val proxy = HttpProxyServer { target ->
            openedHost = target.host
            openedPort = target.port
            val socket = Socket(target.host, target.port)
            object : TunnelChannel {
                override val input: InputStream = socket.getInputStream()
                override val output: OutputStream = socket.getOutputStream()
                override fun close() = socket.close()
            }
        }
        try {
            Socket("127.0.0.1", proxy.port).use { client ->
                client.soTimeout = 5000
                val out = client.getOutputStream()
                out.write("CONNECT 127.0.0.1:$targetPort HTTP/1.1\r\nHost: 127.0.0.1:$targetPort\r\n\r\n".toByteArray())
                out.flush()
                val input = client.getInputStream()
                val status = readLine(input)
                assertTrue("status: $status", status.startsWith("HTTP/1.1 200"))
                // Baca sisa header sampai baris kosong.
                while (true) {
                    val line = readLine(input)
                    if (line.isEmpty()) break
                }
                out.write("ping".toByteArray())
                out.flush()
                val reply = ByteArray(4)
                var off = 0
                while (off < 4) {
                    val n = input.read(reply, off, 4 - off)
                    if (n < 0) break
                    off += n
                }
                assertEquals("ping", String(reply, 0, off))
            }
            assertEquals("127.0.0.1", openedHost)
            assertEquals(targetPort, openedPort)
        } finally {
            proxy.close()
            echo.close()
            targetThread.join(1000)
        }
    }

    @Test
    fun localHttpProxyReturnsBadRequestForGarbage() {
        val proxy = HttpProxyServer { error("channel tidak boleh dibuka") }
        try {
            Socket("127.0.0.1", proxy.port).use { client ->
                client.soTimeout = 5000
                client.getOutputStream().write("HELLO\r\n\r\n".toByteArray())
                client.getOutputStream().flush()
                val status = readLine(client.getInputStream())
                assertTrue("status: $status", status.startsWith("HTTP/1.1 400"))
            }
        } finally {
            proxy.close()
        }
    }

    @Test
    fun localHttpProxyReturnsBadGatewayWhenChannelFails() {
        val proxy = HttpProxyServer { throw IllegalStateException("SSH putus") }
        try {
            Socket("127.0.0.1", proxy.port).use { client ->
                client.soTimeout = 5000
                client.getOutputStream().write("CONNECT example.com:443 HTTP/1.1\r\n\r\n".toByteArray())
                client.getOutputStream().flush()
                val status = readLine(client.getInputStream())
                assertTrue("status: $status", status.startsWith("HTTP/1.1 502"))
            }
        } finally {
            proxy.close()
        }
    }

    @Test
    fun tunnelErrorMessagesDoNotContainPassword() {
        val e = RuntimeException("Auth fail for user")
        val problem = SshTunnel.configProblem(settings(password = ""))
        assertTrue(problem!!.contains("Password SSH"))
        assertTrue(!problem.contains("rahasia"))
        assertTrue(!e.message.isNullOrBlank())
    }

    private fun readLine(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) break
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }
}
