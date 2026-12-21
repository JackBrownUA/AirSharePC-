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
    fun securityManager_tracksDeviceIdAndKnownTrusted() {
        val devId = "0123456789abcdef0123456789abcdef"
        val ch = SecurityManager.createChallenge(
            ip = "192.168.1.42",
            device = "Chrome",
            mode = "biometric",
            deviceId = devId,
            knownTrusted = true,
        )
        assertTrue(ch.knownTrusted)
        assertEquals(devId, ch.deviceId)

        val tok = SecurityManager.createSessionToken(
            ip = "192.168.1.42",
            pwd = "84920173",
            trusted = true,
            deviceId = devId,
        )
        val session = SecurityManager.getSession(tok, "192.168.1.42", "84920173")
        assertNotNull(session)
        assertEquals(devId, session?.deviceId)

        val ids = SecurityManager.getDeviceIdsForIp("192.168.1.42")
        assertEquals(setOf(devId), ids)
        assertFalse(SecurityManager.getDeviceIdsForIp("192.168.1.99").contains(devId))
    }

    @Test
    fun reserveUniqueDirAndMoveFolder_preservesContentsWithoutCollision() {
        val root = tempFolder.newFolder("atomic_dir_root")
        val dest = File(root, "Dest").apply { mkdirs() }
        File(dest, "Album").apply { mkdirs(); File(this, "existing.txt").writeText("keep") }
        val src = File(root, "Album").apply { mkdirs(); File(this, "new.txt").writeText("moved") }

        val res = FileOps.moveOrCopyItems(root, listOf("Album"), "Dest", copyMode = false)
        assertEquals(1, res.done.size)
        assertEquals(0, res.failed.size)
        assertTrue(File(dest, "Album/existing.txt").exists())
        assertTrue(File(dest, "Album (1)/new.txt").exists())
        assertEquals("moved", File(dest, "Album (1)/new.txt").readText())
        assertFalse(src.exists())
    }

    @Test
    fun computeCachedSha256_returnsConsistentHashConcurrently() {
        val f = tempFolder.newFile("hash_test.bin").apply { writeBytes(ByteArray(65536) { (it % 251).toByte() }) }
        val results = java.util.Collections.synchronizedList(mutableListOf<String>())
        val threads = (1..4).map {
            Thread { results.add(SecurityManager.computeCachedSha256(f)) }.apply { start() }
        }
        threads.forEach { it.join() }
        assertEquals(4, results.size)
        assertEquals(1, results.toSet().size)
        assertEquals(64, results[0].length)
    }

    @Test
    fun unifiedRootTrash_deletesFromSubfolderAndRestoresToOriginalLocation() {
        val root = tempFolder.newFolder("unified_trash_root")
        val downloadDir = File(root, "Download").apply { mkdirs() }
        val file = File(downloadDir, "report.pdf").apply { writeText("pdf-data") }

        // Simulate active folder = Download -> root-relative path = Download/report.pdf
        val relInActive = AccessPolicy.relativePath(downloadDir, file)
        assertEquals("report.pdf", relInActive)
        val rootRel = "Download/$relInActive"

        val moved = FileOps.moveToTrash(root, listOf(rootRel))
        assertEquals(listOf("Download/report.pdf"), moved)
        assertFalse(file.exists())

        val items = FileOps.listTrashItems(root)
        assertEquals(1, items.length())
        val item = items.getJSONObject(0)
        assertEquals("report.pdf", item.getString("name"))
        assertEquals("Download/report.pdf", item.getString("orig_rel"))

        val restored = FileOps.restoreFromTrash(root, listOf(item.getString("id")))
        assertEquals(listOf("Download/report.pdf"), restored)
        assertTrue(file.exists())
        assertEquals("pdf-data", file.readText())
    }

    @Test
    fun activeFolderRelativePath_blocksTraversalOutsideActiveFolder() {
        val root = tempFolder.newFolder("scope_root")
        val downloadDir = File(root, "Download").apply { mkdirs() }
        val secretFile = File(root, "secret.txt").apply { writeText("private") }

        val escaped = AccessPolicy.relativePath(downloadDir, File(downloadDir, "../secret.txt"))
        assertEquals(null, escaped)
        assertTrue(secretFile.exists())
    }

    @Test
    fun resolveChallenge_scopesTrustUpgradeToMatchingDeviceIdOnly() {
        val ip = "192.168.1.77"
        val devA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val devB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val tokA = SecurityManager.createSessionToken(ip, "84920173", trusted = false, deviceId = devA)
        val tokB = SecurityManager.createSessionToken(ip, "84920173", trusted = false, deviceId = devB)

        val ch = SecurityManager.createChallenge(ip = ip, device = "PC", mode = "biometric", deviceId = devA)
        val (ok, status) = SecurityManager.resolveChallenge(ch.id, approve = true, trusted = true, biometricOk = true)

        assertTrue(ok)
        assertEquals("approved", status)
        assertTrue(SecurityManager.getSession(tokA, ip, "84920173")?.trusted == true)
        assertFalse(SecurityManager.getSession(tokB, ip, "84920173")?.trusted == true)
    }

    @Test
    fun zipBrowser_listsNestedFoldersAndBlocksTraversal() {
        val zipFile = File(tempFolder.root, "sample.zip")
        java.util.zip.ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("readme.txt"))
            zos.write("hello".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("docs/guide.pdf"))
            zos.write("%PDF-1.4".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("../evil.txt"))
            zos.write("nope".toByteArray())
            zos.closeEntry()
        }

        val rootItems = ZipBrowser.listEntries(zipFile, "")
        assertEquals(2, rootItems.size)
        assertTrue(rootItems[0].isDir && rootItems[0].name == "docs")
        assertTrue(!rootItems[1].isDir && rootItems[1].name == "readme.txt")

        val nested = ZipBrowser.listEntries(zipFile, "docs")
        assertEquals(1, nested.size)
        assertEquals("guide.pdf", nested[0].name)
        assertEquals("docs/guide.pdf", nested[0].entryPath)

        assertEquals(null, ZipBrowser.sanitizeEntryPath("../evil.txt"))
        assertEquals(null, ZipBrowser.sanitizeEntryPath("docs/../../etc/passwd"))
        assertEquals("docs/guide.pdf", ZipBrowser.sanitizeEntryPath("/docs//guide.pdf"))
    }
}
