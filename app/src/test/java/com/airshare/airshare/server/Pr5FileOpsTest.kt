package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Pr5FileOpsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun scanRecentFiles_returnsTopNewestWithPriorityQueue() {
        FileOps.invalidateRecentCache()
        val root = tempFolder.newFolder("recent_root")
        val now = System.currentTimeMillis()
        for (i in 1..10) {
            val f = File(root, "file_$i.txt")
            f.writeText("content $i")
            f.setLastModified(now - (10 - i) * 10_000L)
        }
        val res = FileOps.scanRecentFiles(root, emptySet(), limit = 3)
        assertEquals(3, res.length())
        assertEquals("file_10.txt", res.getJSONObject(0).getString("name"))
        assertEquals("file_9.txt", res.getJSONObject(1).getString("name"))
        assertEquals("file_8.txt", res.getJSONObject(2).getString("name"))
    }

    @Test
    fun searchStorage_usesCacheAndInvalidatesOnReset() {
        FileOps.invalidateRecentCache()
        val root = tempFolder.newFolder("search_root")
        File(root, "alpha_doc.txt").writeText("a")

        val first = FileOps.searchStorage(root, "alpha", "Folder")
        assertEquals(1, first.length())

        File(root, "alpha_two.txt").writeText("b")
        val cached = FileOps.searchStorage(root, "alpha", "Folder")
        assertEquals(1, cached.length())

        FileOps.invalidateRecentCache()
        val refreshed = FileOps.searchStorage(root, "alpha", "Folder")
        assertEquals(2, refreshed.length())
    }

    @Test
    fun trashMoveListAndRestore_worksEndToEnd() {
        val root = tempFolder.newFolder("trash_root")
        val sub = File(root, "Docs").apply { mkdirs() }
        val file = File(sub, "note.txt").apply { writeText("hello") }

        val moved = FileOps.moveToTrash(root, listOf("Docs/note.txt"))
        assertEquals(listOf("Docs/note.txt"), moved)
        assertTrue(!file.exists())

        val items = FileOps.listTrashItems(root)
        assertEquals(1, items.length())
        val tid = items.getJSONObject(0).getString("id")
        assertEquals("note.txt", items.getJSONObject(0).getString("name"))

        val restored = FileOps.restoreFromTrash(root, listOf(tid))
        assertEquals(listOf("Docs/note.txt"), restored)
        assertTrue(file.exists())
        assertEquals("hello", file.readText())
        assertEquals(0, FileOps.listTrashItems(root).length())
    }

    @Test
    fun trashList_recoversFromCorruptMetaJson() {
        val root = tempFolder.newFolder("corrupt_trash_root")
        File(root, "photo.jpg").writeText("img")
        FileOps.moveToTrash(root, listOf("photo.jpg"))

        val trashDir = File(root, FileOps.TRASH_DIR_NAME)
        File(trashDir, ".meta.json").writeText("{broken json!!!")

        val items = FileOps.listTrashItems(root)
        assertEquals(1, items.length())
        val backups = trashDir.listFiles()?.filter { it.name.startsWith(".meta.json.corrupt.") } ?: emptyList()
        assertTrue(backups.isNotEmpty())
    }
}
