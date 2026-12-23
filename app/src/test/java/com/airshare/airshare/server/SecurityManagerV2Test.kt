package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SecurityManagerV2Test {

    @Before
    fun setUp() {
        SecurityManager.resetAll()
    }

    @Test
    fun isValidDeviceId_acceptsOnly32LowerHex() {
        assertTrue(SecurityManager.isValidDeviceId("0123456789abcdef0123456789abcdef"))
        assertFalse(SecurityManager.isValidDeviceId(null))
        assertFalse(SecurityManager.isValidDeviceId(""))
        assertFalse(SecurityManager.isValidDeviceId("aaaaaaaaaaaaaaaa"))
        assertFalse(SecurityManager.isValidDeviceId("0123456789ABCDEF0123456789ABCDEF"))
        assertFalse(SecurityManager.isValidDeviceId("0123456789abcdef0123456789abcdeg"))
    }

    @Test
    fun removeSessionsForIp_revokesOnlyTargetIp() {
        val tok1 = SecurityManager.createSessionToken("192.168.1.10", "84920173", true, "0123456789abcdef0123456789abcdef")
        val tok2 = SecurityManager.createSessionToken("192.168.1.11", "84920173", false, "fedcba9876543210fedcba9876543210")

        assertNotNull(SecurityManager.getSession(tok1, "192.168.1.10", "84920173"))
        assertNotNull(SecurityManager.getSession(tok2, "192.168.1.11", "84920173"))

        SecurityManager.removeSessionsForIp("192.168.1.10")

        assertNull(SecurityManager.getSession(tok1, "192.168.1.10", "84920173"))
        assertNotNull(SecurityManager.getSession(tok2, "192.168.1.11", "84920173"))
    }

    @Test
    fun globalPinLimit_blocksAfter21FailuresWithoutAffectingValidSession() {
        val validTok = SecurityManager.createSessionToken("192.168.1.50", "84920173", true)
        for (i in 1..21) {
            SecurityManager.registerAuthFailure("192.168.1.${100 + (i % 5)}")
        }
        val (globalOk, retrySec) = SecurityManager.checkGlobalPinLimit()
        assertFalse(globalOk)
        assertTrue(retrySec > 0)
        assertNotNull(SecurityManager.getSession(validTok, "192.168.1.50", "84920173"))
    }

    @Test
    fun loginNonce_isOneTimeIpBoundAndMatchesSha256Proof() {
        val nonce = SecurityManager.createLoginNonce("192.168.1.25")
        assertEquals(32, nonce.length)
        // Wrong IP cannot consume it
        assertFalse(SecurityManager.consumeLoginNonce(nonce, "192.168.1.99"))
        // Fresh nonce works once for the right IP
        val nonce2 = SecurityManager.createLoginNonce("192.168.1.25")
        assertTrue(SecurityManager.consumeLoginNonce(nonce2, "192.168.1.25"))
        // Replay fails
        assertFalse(SecurityManager.consumeLoginNonce(nonce2, "192.168.1.25"))
        // Deterministic SHA-256 proof ("abc:12345678")
        assertEquals(
            "689fbe86c8d95fb2216d6e726928dfdfff6fb23e5f59a3a958172f1ba17d5179",
            SecurityManager.computePinProof("abc", "12345678"),
        )
    }
}
