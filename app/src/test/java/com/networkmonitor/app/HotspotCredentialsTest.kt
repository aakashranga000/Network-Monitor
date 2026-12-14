package com.networkmonitor.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotCredentialsTest {
    @Test
    fun chosenNameAndPasswordAreUsedWithoutRandomization() {
        val chosen = HotspotCredentials("Laptop café", "my-Exact-pass$")
        assertEquals("DIRECT-NM-Laptop café", chosen.networkName)
        assertEquals("my-Exact-pass$", chosen.password)
        assertTrue(chosen.validPassword())
    }

    @Test
    fun fullNameWithPrefixMustFitTheUtf8SsidLimit() {
        val fullName = HotspotCredentials("é".repeat(16), "validPassword")
        assertFalse(fullName.validName())
        assertTrue(fullName.copy(name = "é".repeat(11)).validName())
        assertFalse(fullName.copy(name = "").validName())
        assertFalse(fullName.copy(name = "abc\ndef").validName())
        assertFalse(fullName.copy(name = "abc\u2028def").validName())
    }

    @Test
    fun passwordUsesTheWpa2PassphraseLengthAndCharacterRange() {
        val chosen = HotspotCredentials("Desk", "12345678")
        assertTrue(chosen.validPassword())
        assertTrue(chosen.copy(password = "x".repeat(63)).validPassword())
        assertFalse(chosen.copy(password = "1234567").validPassword())
        assertFalse(chosen.copy(password = "x".repeat(64)).validPassword())
        assertFalse(chosen.copy(password = "résumé123").validPassword())
    }
}
