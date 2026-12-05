package com.airshare.airshare.server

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
}
