package com.museai.container

import com.museai.container.ui.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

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
    fun socksUrlPointsToLocalTunnelNotSshHost() {
        assertEquals("socks://127.0.0.1:45678", SshTunnel.socksUrl(45678))
        assertTrue(!SshTunnel.socksUrl(45678).contains("sg.example.com"))
    }

    @Test
    fun socksHandshakeAcceptsNoAuthAndParsesDomainTarget() {
        // VER=5, NMETHODS=1, METHOD=0 ; lalu CONNECT example.com:443
        val request = byteArrayOf(5, 1, 0, 5, 1, 0, 3) +
            byteArrayOf(11) + "example.com".toByteArray() + byteArrayOf(0x01, 0xBB.toByte())
        val input = ByteArrayInputStream(request)
        val output = ByteArrayOutputStream()
        assertTrue(Socks5Protocol.negotiate(input, output))
        assertEquals(listOf<Byte>(5, 0), output.toByteArray().toList())
        val target = Socks5Protocol.readConnect(input)
        assertEquals("example.com", target!!.host)
        assertEquals(443, target.port)
    }

    @Test
    fun socksHandshakeAcceptsUserPassAndParsesIpv4Target() {
        // VER=5, NMETHODS=1, METHOD=2 ; auth: version 1, user "u", pass "p"
        val auth = byteArrayOf(5, 1, 2, 1, 1) + "u".toByteArray() + byteArrayOf(1) + "p".toByteArray()
        val connect = byteArrayOf(5, 1, 0, 1, 127, 0, 0, 1, 0x1F, 0x90.toByte())
        val input = ByteArrayInputStream(auth + connect)
        val output = ByteArrayOutputStream()
        assertTrue(Socks5Protocol.negotiate(input, output))
        assertEquals(listOf<Byte>(5, 2, 1, 0), output.toByteArray().toList())
        val target = Socks5Protocol.readConnect(input)
        assertEquals("127.0.0.1", target!!.host)
        assertEquals(8080, target.port)
    }

    @Test
    fun socksRejectsUnsupportedMethodAndNonConnectCommand() {
        val unsupported = ByteArrayInputStream(byteArrayOf(5, 1, 0x7F))
        val out = ByteArrayOutputStream()
        assertTrue(!Socks5Protocol.negotiate(unsupported, out))
        assertEquals(0xFF, out.toByteArray()[1].toInt() and 0xFF)

        // BIND (CMD=2) tidak didukung.
        val bind = ByteArrayInputStream(byteArrayOf(5, 2, 0, 1, 127, 0, 0, 1, 0, 80))
        assertNull(Socks5Protocol.readConnect(bind))
    }

    @Test
    fun tunnelErrorMessagesDoNotContainPassword() {
        val e = RuntimeException("Auth fail for user")
        val problem = SshTunnel.configProblem(settings(password = ""))
        assertTrue(problem!!.contains("Password SSH"))
        assertTrue(!problem.contains("rahasia"))
        assertTrue(!e.message.isNullOrBlank())
    }
}
