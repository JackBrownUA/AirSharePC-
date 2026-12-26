package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class Audit2FixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun renameItemAndCreateFolder_blockDotNamesWhenShowHiddenFalse() {
        val root = tempFolder.newFolder("hidden_ops_root")
        File(root, "normal.txt").writeText("hello")

        val (renameBlocked, _) = FileOps.renameItem(root, "normal.txt", ".secret.txt", showHidden = false)
        assertFalse(renameBlocked)
        assertTrue(File(root, "normal.txt").exists())
        assertFalse(File(root, ".secret.txt").exists())

        val (mkdirBlocked, _) = FileOps.createFolder(root, "", ".hidden_dir", showHidden = false)
        assertFalse(mkdirBlocked)
        assertFalse(File(root, ".hidden_dir").exists())

        val (mkdirAllowed, createdName) = FileOps.createFolder(root, "", ".hidden_dir", showHidden = true)
        assertTrue(mkdirAllowed)
        assertEquals(".hidden_dir", createdName)
        assertTrue(File(root, ".hidden_dir").isDirectory)

        val (renameAllowed, renamed) = FileOps.renameItem(root, "normal.txt", ".secret.txt", showHidden = true)
        assertTrue(renameAllowed)
        assertEquals(".secret.txt", renamed)
        assertTrue(File(root, ".secret.txt").exists())

        val (renameHiddenBlocked, _) = FileOps.renameItem(root, ".secret.txt", "visible.txt", showHidden = false)
        assertFalse(renameHiddenBlocked)
        assertTrue(File(root, ".secret.txt").exists())
    }

    @Test
    fun copyItems_skipsSymlinksInsideCopiedDirectory() {
        val root = tempFolder.newFolder("sym_copy_root")
        val outside = tempFolder.newFolder("outside")
        val outsideSecret = File(outside, "secret.txt").apply { writeText("do-not-copy") }

        val srcDir = File(root, "Album").apply { mkdirs() }
        File(srcDir, "keep.txt").writeText("ok")
        val destDir = File(root, "Dest").apply { mkdirs() }

        val linkPath = File(srcDir, "evil_link.txt").toPath()
        val createdLink = try {
            Files.createSymbolicLink(linkPath, outsideSecret.toPath())
            true
        } catch (_: Exception) {
            false
        }

        val res = FileOps.moveOrCopyItems(root, listOf("Album"), "Dest", copyMode = true)
        assertEquals(1, res.done.size)
        assertTrue(File(destDir, "Album/keep.txt").exists())
        if (createdLink) {
            assertFalse(File(destDir, "Album/evil_link.txt").exists())
        }
    }

    @Test
    fun scanRecentAndSearch_handleSymlinkCyclesAndDistinctHiddenSets() {
        FileOps.invalidateRecentCache()
        val root = tempFolder.newFolder("cache_sym_root")
        val subA = File(root, "SubA").apply { mkdirs() }
        val subB = File(root, "SubB").apply { mkdirs() }
        File(subA, "alpha.txt").writeText("a")
        File(subB, "beta.txt").writeText("b")

        try {
            Files.createSymbolicLink(File(subA, "loop").toPath(), root.toPath())
        } catch (_: Exception) {
            // Symlinks unsupported on this FS; cycle protection still runs on normal dirs.
        }

        val hideA = FileOps.scanRecentFiles(root, setOf("SubA"), limit = 10)
        val namesHideA = (0 until hideA.length()).map { hideA.getJSONObject(it).getString("name") }
        assertEquals(listOf("beta.txt"), namesHideA)

        val hideB = FileOps.scanRecentFiles(root, setOf("SubB"), limit = 10)
        val namesHideB = (0 until hideB.length()).map { hideB.getJSONObject(it).getString("name") }
        assertEquals(listOf("alpha.txt"), namesHideB)

        val searchHideA = FileOps.searchStorage(root, "a", "Folder", setOf("SubA"), showHidden = false)
        val sNamesA = (0 until searchHideA.length()).map { searchHideA.getJSONObject(it).getString("name") }
        assertFalse("alpha.txt" in sNamesA)

        val searchHideB = FileOps.searchStorage(root, "a", "Folder", setOf("SubB"), showHidden = false)
        val sNamesB = (0 until searchHideB.length()).map { searchHideB.getJSONObject(it).getString("name") }
        assertTrue("alpha.txt" in sNamesB)
    }

    @Test
    fun searchStorage_usesSingleUnifiedCacheInvalidatedByRecentReset() {
        FileOps.invalidateRecentCache()
        val root = tempFolder.newFolder("unified_search_root")
        File(root, "note_1.txt").writeText("1")
        assertEquals(1, FileOps.searchStorage(root, "note", "Folder").length())

        File(root, "note_2.txt").writeText("2")
        assertEquals(1, FileOps.searchStorage(root, "note", "Folder").length())

        FileOps.invalidateSearchCache()
        assertEquals(2, FileOps.searchStorage(root, "note", "Folder").length())
    }

    @Test
    fun removeAllSessions_evictsSessionsAndPreservesBans() {
        SecurityManager.resetAll()
        try {
            val devId = "0123456789abcdef0123456789abcdef"
            val tok = SecurityManager.createSessionToken("192.168.1.50", "84920173", trusted = true, deviceId = devId)
            val nonce = SecurityManager.createLoginNonce("192.168.1.50")
            SecurityManager.setIpDisconnected("192.168.1.99", true)

            SecurityManager.removeAllSessions()

            assertEquals(null, SecurityManager.getSession(tok, "192.168.1.50", "84920173", devId))
            assertFalse(SecurityManager.consumeLoginNonce(nonce, "192.168.1.50"))
            assertTrue(SecurityManager.isIpDisconnected("192.168.1.99"))
        } finally {
            SecurityManager.resetAll()
        }
    }

    @Test
    fun getActiveSessionIps_tracksActiveAndDisconnectedAndClearsOnReset() {
        SecurityManager.resetAll()
        try {
            assertTrue(SecurityManager.getActiveSessionIps().isEmpty())
            assertTrue(SecurityManager.getDisconnectedIps().isEmpty())

            val tok1 = SecurityManager.createSessionToken("192.168.1.10", "84920173", trusted = true)
            SecurityManager.createSessionToken("192.168.1.20", "84920173", trusted = false)
            assertEquals(setOf("192.168.1.10", "192.168.1.20"), SecurityManager.getActiveSessionIps())

            SecurityManager.removeSession(tok1)
            assertEquals(setOf("192.168.1.20"), SecurityManager.getActiveSessionIps())

            SecurityManager.setIpDisconnected("192.168.1.20", true)
            assertTrue(SecurityManager.getActiveSessionIps().isEmpty())
            assertEquals(setOf("192.168.1.20"), SecurityManager.getDisconnectedIps())

            SecurityManager.removeAllSessions()
            assertTrue(SecurityManager.getActiveSessionIps().isEmpty())
            SecurityManager.resetAll()
            assertTrue(SecurityManager.getDisconnectedIps().isEmpty())
        } finally {
            SecurityManager.resetAll()
        }
    }
}
