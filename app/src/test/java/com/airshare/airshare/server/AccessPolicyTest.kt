package com.airshare.airshare.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccessPolicyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun blocksInternalAndTrashAtAnyDepth() {
        assertTrue(AccessPolicy.isInternalPath(".airshare_trash/abc"))
        assertTrue(AccessPolicy.isInternalPath("Download/.airshare_trash/123"))
        assertTrue(AccessPolicy.isInternalPath("DCIM/.nomedia"))
        assertTrue(AccessPolicy.isInternalPath("Download/.airshare_1.part"))
        assertFalse(AccessPolicy.isInternalPath("DCIM/Camera/photo.jpg"))
    }

    @Test
    fun matchesHiddenByBareNameAndNestedPath() {
        val hidden = setOf("Android", "DCIM/Private")
        assertTrue(AccessPolicy.isHiddenPath("Android/data/foo", hidden))
        assertTrue(AccessPolicy.isHiddenPath("Sub/Android/file.txt", hidden))
        assertTrue(AccessPolicy.isHiddenPath("DCIM/Private/secret.jpg", hidden))
        assertFalse(AccessPolicy.isHiddenPath("DCIM/Camera/pic.jpg", hidden))
    }

    @Test
    fun enforcesMediaOnlyAndGuestCameraScope() {
        val root = tmp.newFolder("storage")
        val camDir = File(root, "DCIM/Camera").apply { mkdirs() }
        val dlDir = File(root, "Download").apply { mkdirs() }
        val privDir = File(root, "DCIM/Private").apply { mkdirs() }
        val pdf = File(dlDir, "doc.pdf").apply { writeText("x") }
        val camJpg = File(camDir, "a.jpg").apply { writeText("x") }
        val dlJpg = File(dlDir, "b.jpg").apply { writeText("x") }
        val privJpg = File(privDir, "c.jpg").apply { writeText("x") }
        val hidden = setOf("Android", "DCIM/Private")

        assertFalse(AccessPolicy.canRead(root, pdf, hidden, false, mediaOnly = true))
        assertTrue(AccessPolicy.canRead(root, camJpg, hidden, false, mediaOnly = true))
        assertTrue(AccessPolicy.canRead(camDir, camJpg, hidden, false, mediaOnly = true, storageRootForHidden = root))
        assertFalse(AccessPolicy.canRead(camDir, dlJpg, hidden, false, mediaOnly = true, storageRootForHidden = root))
        assertFalse(AccessPolicy.canRead(root, privJpg, hidden, false, mediaOnly = true))
        assertTrue(AccessPolicy.canRead(root, privJpg, hidden, showHidden = true, mediaOnly = true))
    }
}
