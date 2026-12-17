package com.museai.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionCryptoTest {
    @Test
    fun roundTripAndWrongPassphrase() {
        val plain = "{\"cookies\":\"session=abc; other=def\"}"
        val encrypted = SessionCrypto.encrypt(plain, "pierogi-123")
        assertEquals(plain, SessionCrypto.decrypt(encrypted, "pierogi-123"))
        assertNull(SessionCrypto.decrypt(encrypted, "salah"))
        assertNull(SessionCrypto.decrypt("bukan json", "pierogi-123"))
    }
}
