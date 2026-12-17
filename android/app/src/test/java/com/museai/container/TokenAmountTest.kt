package com.museai.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenAmountTest {
    @Test
    fun parsesSuffixesAndCommas() {
        assertEquals(28_000_000_000L, TokenAmount.parse("28B tokens left"))
        assertEquals(1_200_000L, TokenAmount.parse("1.2M"))
        assertEquals(950_000L, TokenAmount.parse("950K"))
        assertEquals(12_345L, TokenAmount.parse("12,345"))
        assertEquals(1_234L, TokenAmount.parse("1,234 tokens"))
        assertEquals(950L, TokenAmount.parse("950"))
        assertNull(TokenAmount.parse("Belum terbaca"))
        assertNull(TokenAmount.parse(""))
    }

    @Test
    fun formatsBackToCompact() {
        assertEquals("28B", TokenAmount.format(28_000_000_000L))
        assertEquals("1.2M", TokenAmount.format(1_200_000L))
        assertEquals("950K", TokenAmount.format(950_000L))
        assertEquals("-", TokenAmount.format(null))
    }
}