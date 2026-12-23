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

    @Test
    fun deviceIdRateLimit_blocksEvenAfterIpChange() {
        val devId = "abcdef0123456789abcdef0123456789"
        for (i in 1..SecurityManager.RATE_LIMIT_MAX_ATTEMPTS) {
            SecurityManager.registerAuthFailure("192.168.1.${10 + i}", devId)
        }
        val (okSameDevNewIp, sec) = SecurityManager.checkRateLimit("192.168.1.250", devId)
        assertFalse(okSameDevNewIp)
        assertTrue(sec > 0)
        // Unrelated device on fresh IP is still allowed
        assertTrue(SecurityManager.checkRateLimit("192.168.1.250", "11111111111111111111111111111111").first)
    }

    @Test
    fun setIpDisconnected_blocksLinkedDeviceIdAcrossIpChangeAndUnblocksCleanly() {
        val devId = "1234567890abcdef1234567890abcdef"
        val tok = SecurityManager.createSessionToken("192.168.1.40", "84920173", true, devId)
        assertNotNull(SecurityManager.getSession(tok, "192.168.1.40", "84920173", devId))

        SecurityManager.setIpDisconnected("192.168.1.40", true)
        assertTrue(SecurityManager.isIpDisconnected("192.168.1.40"))
        assertTrue(SecurityManager.isIpDisconnected("192.168.1.99", devId))
        assertNull(SecurityManager.getSession(tok, "192.168.1.99", "84920173", devId))

        SecurityManager.setIpDisconnected("192.168.1.40", false)
        assertFalse(SecurityManager.isIpDisconnected("192.168.1.40"))
        assertFalse(SecurityManager.isIpDisconnected("192.168.1.99", devId))
    }

    @Test
    fun getSession_survivesDhcpIpChangeWhenDeviceIdMatches() {
        val devId = "fedcba0987654321fedcba0987654321"
        val tok = SecurityManager.createSessionToken("192.168.1.60", "84920173", true, devId)
        // Wrong IP without matching deviceId fails
        assertNull(SecurityManager.getSession(tok, "192.168.1.61", "84920173", ""))
        // Wrong IP with matching deviceId succeeds and rebinds IP
        val session = SecurityManager.getSession(tok, "192.168.1.61", "84920173", devId)
        assertNotNull(session)
        assertEquals("192.168.1.61", session?.ip)
    }

    @Test
    fun appState_concurrentTransfersAggregateAndCleanUp() {
        com.airshare.airshare.AppState.setServerRunning(false)
        com.airshare.airshare.AppState.updateTransferProgress("a.mp4", 40L, 100L, "upload", "t1")
        com.airshare.airshare.AppState.updateTransferProgress("b.mp4", 60L, 200L, "upload", "t2")
        val combined = com.airshare.airshare.AppState.currentTransfer.value
        assertTrue(combined.active)
        assertEquals(100L, combined.transferredBytes)
        assertEquals(300L, combined.totalBytes)
        assertEquals("b.mp4 (+1)", combined.filename)

        com.airshare.airshare.AppState.finishTransfer("t1")
        val remaining = com.airshare.airshare.AppState.currentTransfer.value
        assertTrue(remaining.active)
        assertEquals("b.mp4", remaining.filename)
        assertEquals(60L, remaining.transferredBytes)

        com.airshare.airshare.AppState.finishTransfer("t2")
        assertFalse(com.airshare.airshare.AppState.currentTransfer.value.active)
    }
}
