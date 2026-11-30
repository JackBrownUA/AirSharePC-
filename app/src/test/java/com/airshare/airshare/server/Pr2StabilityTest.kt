package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class Pr2StabilityTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setup() {
        SecurityManager.resetAll()
    }

    @Test
    fun reserveUniqueFileTruncatesLongAsciiAndCyrillicNames() {
        val dir = tmp.newFolder("long")
        val longAscii = "a".repeat(300) + ".txt"
        val f1 = SecurityManager.reserveUniqueFile(dir, longAscii)
        assertTrue(f1.exists())
        assertTrue(f1.name.endsWith(".txt"))
        assertTrue(f1.name.toByteArray(Charsets.UTF_8).size <= 255)

        val longCyr = "ф".repeat(160) + ".mp4"
        val f2 = SecurityManager.reserveUniqueFile(dir, longCyr)
        assertTrue(f2.exists())
        assertTrue(f2.name.endsWith(".mp4"))
        assertTrue(f2.name.toByteArray(Charsets.UTF_8).size <= 255)
    }

    @Test
    fun reserveUniqueFileAppendsCounterAndThrowsAfter1000() {
        val dir = tmp.newFolder("cnt")
        val f0 = SecurityManager.reserveUniqueFile(dir, "doc.txt")
        val f1 = SecurityManager.reserveUniqueFile(dir, "doc.txt")
        assertEquals("doc.txt", f0.name)
        assertEquals("doc (1).txt", f1.name)

        val fullDir = tmp.newFolder("full")
        File(fullDir, "a.txt").createNewFile()
        for (i in 1..999) File(fullDir, "a ($i).txt").createNewFile()
        var threw = false
        try {
            SecurityManager.reserveUniqueFile(fullDir, "a.txt")
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun contentDispositionStripsBackslashAndSemicolon() {
        val hdr = SecurityManager.makeContentDisposition("bad;name\\test.txt")
        val asciiPart = hdr.substringAfter("filename=\"").substringBefore("\"")
        assertFalse(asciiPart.contains(";"))
        assertFalse(asciiPart.contains("\\"))
    }

    @Test
    fun removeSessionInvalidatesTokenImmediately() {
        val tok = SecurityManager.createSessionToken("10.0.0.5", "87654321", trusted = true, deviceId = "dev_1234567890123456")
        assertNotNull(SecurityManager.getSession(tok, "10.0.0.5", "87654321"))
        SecurityManager.removeSession(tok)
        assertNull(SecurityManager.getSession(tok, "10.0.0.5", "87654321"))
    }
}
