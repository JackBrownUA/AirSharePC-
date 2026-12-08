package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AuditV6FixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        SecurityManager.resetAll()
    }

    @Test
    fun copyItem_preservesLastModifiedTimestamp() {
        val root = tempFolder.newFolder("copy_mtime_root")
        val dest = File(root, "Dest").apply { mkdirs() }
        val expectedMs = 1_700_000_000_000L
        val src = File(root, "photo.jpg").apply {
            writeText("jpeg-bytes")
            setLastModified(expectedMs)
        }

        val res = FileOps.moveOrCopyItems(root, listOf("photo.jpg"), "Dest", copyMode = true)

        assertEquals(1, res.done.size)
        assertEquals(0, res.failed.size)
        val copied = File(dest, "photo.jpg")
        assertTrue(copied.exists())
        assertTrue(src.exists())
        assertTrue(
            "Expected copied mtime near $expectedMs but was ${copied.lastModified()}",
            kotlin.math.abs(copied.lastModified() - expectedMs) <= 2_000L
        )
    }

    @Test
    fun securityManager_tracksClientFpAndKnownTrusted() {
        val fp = "192.168.1.42|chrome-win"
        val ch = SecurityManager.createChallenge(
            ip = "192.168.1.42",
            device = "Chrome",
            mode = "biometric",
            knownTrusted = true,
            clientFp = fp
        )
        assertTrue(ch.knownTrusted)
        assertEquals(fp, ch.clientFp)

        val tok = SecurityManager.createSessionToken(
            ip = "192.168.1.42",
            pwd = "84920173",
            trusted = true,
            deviceId = "0123456789abcdef0123456789abcdef",
            clientFp = fp
        )
        val session = SecurityManager.getSession(tok, "192.168.1.42", "84920173")
        assertNotNull(session)
        assertEquals(fp, session?.clientFp)

        val fps = SecurityManager.getClientFpsForIp("192.168.1.42")
        assertEquals(setOf(fp), fps)
        assertFalse(SecurityManager.getClientFpsForIp("192.168.1.99").contains(fp))
    }
}
