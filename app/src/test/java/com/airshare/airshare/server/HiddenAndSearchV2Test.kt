package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HiddenAndSearchV2Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun hiddenNestedEntry_blocksDirectReadAndRecentAndSearchWhenActiveIsDownload() {
        FileOps.invalidateRecentCache()
        val root = tempFolder.newFolder("storage_root")
        val download = File(root, "Download").apply { mkdirs() }
        val sub = File(download, "Private").apply { mkdirs() }
        val secret = File(sub, "secret.pdf").apply { writeText("top-secret") }
        val visible = File(download, "public_secret.txt").apply { writeText("ok") }
        File(download, ".hidden_secret").apply { writeText("dot") }

        val hidden = setOf("Download/Private")

        assertFalse(AccessPolicy.canRead(download, secret, hidden, showHidden = false, mediaOnly = false, storageRootForHidden = root))
        assertTrue(AccessPolicy.canRead(download, secret, hidden, showHidden = true, mediaOnly = false, storageRootForHidden = root))
        assertTrue(AccessPolicy.canRead(download, visible, hidden, showHidden = false, mediaOnly = false, storageRootForHidden = root))

        val recent = FileOps.scanRecentFiles(download, hidden, limit = 50, rootPrefix = "Download")
        val recentNames = (0 until recent.length()).map { recent.getJSONObject(it).getString("name") }
        assertTrue("public_secret.txt" in recentNames)
        assertFalse("secret.pdf" in recentNames)

        val searchHiddenOff = FileOps.searchStorage(download, "secret", "Download", hidden, showHidden = false, rootPrefix = "Download")
        val namesOff = (0 until searchHiddenOff.length()).map { searchHiddenOff.getJSONObject(it).getString("name") }
        assertEquals(listOf("public_secret.txt"), namesOff)

        val searchHiddenOn = FileOps.searchStorage(download, "secret", "Download", hidden, showHidden = true, rootPrefix = "Download")
        val namesOn = (0 until searchHiddenOn.length()).map { searchHiddenOn.getJSONObject(it).getString("name") }
        assertTrue("secret.pdf" in namesOn)
        assertTrue(".hidden_secret" in namesOn)
    }
}
