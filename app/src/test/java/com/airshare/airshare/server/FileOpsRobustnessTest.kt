package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileOpsRobustnessTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cleanupOrphanParts_removesOnlyStaleAirsharePartFiles() {
        val root = tempFolder.newFolder("parts_root")
        val now = System.currentTimeMillis()
        val stale = File(root, ".airshare_old.part").apply { writeText("old"); setLastModified(now - 7_200_000L) }
        val fresh = File(root, ".airshare_fresh.part").apply { writeText("new"); setLastModified(now) }
        val other = File(root, "normal.part").apply { writeText("keep"); setLastModified(now - 7_200_000L) }
        val trashDir = File(root, FileOps.TRASH_DIR_NAME).apply { mkdirs() }
        val inTrash = File(trashDir, ".airshare_trash.part").apply { writeText("trash"); setLastModified(now - 7_200_000L) }

        val removed = FileOps.cleanupOrphanParts(root, olderThanMs = 3_600_000L)

        assertEquals(1, removed)
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        assertTrue(other.exists())
        assertTrue(inTrash.exists())
    }

    @Test
    fun moveOrCopyItems_handlesPartialFailureAndPreservesGoodMoves() {
        val root = tempFolder.newFolder("move_root")
        val dest = File(root, "Target").apply { mkdirs() }
        File(root, "good.txt").writeText("hello")

        val res = FileOps.moveOrCopyItems(root, listOf("good.txt", "missing.txt"), "Target", copyMode = false)

        assertEquals(1, res.done.size)
        assertEquals(1, res.failed.size)
        assertTrue(File(dest, "good.txt").exists())
        assertFalse(File(root, "good.txt").exists())
    }

    @Test
    fun moveOrCopyItems_blocksMovingDirectoryIntoItself() {
        val root = tempFolder.newFolder("self_root")
        val folder = File(root, "Folder").apply { mkdirs() }
        val child = File(folder, "Sub").apply { mkdirs() }

        val res = FileOps.moveOrCopyItems(root, listOf("Folder"), "Folder/Sub", copyMode = false)

        assertEquals(0, res.done.size)
        assertEquals(1, res.failed.size)
        assertTrue(child.exists())
    }
}
