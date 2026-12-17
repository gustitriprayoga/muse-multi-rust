package com.museai.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SecretBoxTest {
    @Test
    fun roundTripsWithSameKey() {
        val key = SecretBox.newTestKey()
        val blob = SecretBox.encrypt(key, "proxy-pass-123")
        assertNotEquals("proxy-pass-123", blob)
        assertEquals("proxy-pass-123", SecretBox.decrypt(key, blob))
    }

    @Test
    fun wrongKeyOrTamperedBlobReturnsNull() {
        val key = SecretBox.newTestKey()
        val other = SecretBox.newTestKey()
        val blob = SecretBox.encrypt(key, "s3cret")
        assertNull(SecretBox.decrypt(other, blob))
        val tampered = blob.dropLast(4) + "AAAA"
        assertNull(SecretBox.decrypt(key, tampered))
        assertNull(SecretBox.decrypt(key, ""))
    }

    @Test
    fun everyEncryptionUsesFreshIv() {
        val key = SecretBox.newTestKey()
        assertNotEquals(SecretBox.encrypt(key, "same"), SecretBox.encrypt(key, "same"))
    }
}