package com.airshare.airshare.server

import com.airshare.airshare.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SecurityManagerTest {
    @Before
    fun setup() {
        SecurityManager.resetAll()
    }

    @Test
    fun pinStrengthAnd8DigitGeneration() {
        val generated = SettingsStore.generatePin()
        assertEquals(8, generated.length)
        assertFalse(SettingsStore.isWeakPin(generated))
        assertTrue(SettingsStore.isWeakPin("123456"))
        assertTrue(SettingsStore.isWeakPin("111111"))
        assertTrue(SettingsStore.isWeakPin("121212"))
        assertTrue(SettingsStore.isWeakPin("123123"))
        assertFalse(SettingsStore.isWeakPin("06102000"))
    }

    @Test
    fun authStartRateLimitAndPendingCap() {
        val ip = "192.168.1.50"
        assertTrue(SecurityManager.checkAuthStartLimit(ip).first)
        assertFalse(SecurityManager.checkAuthStartLimit(ip).first)
        SecurityManager.createChallenge("192.168.1.1", "PC1")
        SecurityManager.createChallenge("192.168.1.2", "PC2")
        SecurityManager.createChallenge("192.168.1.3", "PC3")
        assertFalse(SecurityManager.checkAuthStartLimit("192.168.1.4").first)
    }

    @Test
    fun threeRejectionsBlockIp() {
        val ip = "10.0.0.9"
        assertFalse(SecurityManager.registerChallengeRejection(ip))
        assertFalse(SecurityManager.registerChallengeRejection(ip))
        assertTrue(SecurityManager.registerChallengeRejection(ip))
        assertFalse(SecurityManager.checkRateLimit(ip).first)
    }

    @Test
    fun globalPinLimitTriggersAcrossIps() {
        for (i in 1..20) {
            SecurityManager.registerAuthFailure("10.0.1.$i")
        }
        assertTrue(SecurityManager.checkGlobalPinLimit().first)
        SecurityManager.registerAuthFailure("10.0.1.99")
        assertFalse(SecurityManager.checkGlobalPinLimit().first)
    }

    @Test
    fun sessionStoresDeviceIdForRevocation() {
        val ip = "10.0.0.22"
        SecurityManager.createSessionToken(ip, "94827163", trusted = true, deviceId = "dev_abc_1234567890")
        assertTrue("dev_abc_1234567890" in SecurityManager.getDeviceIdsForIp(ip))
    }
}
