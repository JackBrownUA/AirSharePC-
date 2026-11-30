package com.airshare.airshare.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderKeyTest {
    @Test
    fun parsesCanonicalAndLegacyKeys() {
        assertEquals(FolderKey.DOWNLOADS, FolderKey.fromAny("downloads"))
        assertEquals(FolderKey.DOWNLOADS, FolderKey.fromAny("Download"))
        assertEquals(FolderKey.CAMERA, FolderKey.fromAny("camera"))
        assertEquals(FolderKey.CAMERA, FolderKey.fromAny("Camera Roll"))
        assertEquals(FolderKey.CAMERA, FolderKey.fromAny("DCIM"))
        assertEquals(FolderKey.DOCUMENTS, FolderKey.fromAny("Documents"))
        assertEquals(FolderKey.ALL, FolderKey.fromAny("all"))
        assertEquals(FolderKey.ALL, FolderKey.fromAny("All Storage"))
    }

    @Test
    fun rejectsTraversalAndGarbage() {
        assertNull(FolderKey.fromAny("../.."))
        assertNull(FolderKey.fromAny(""))
        assertNull(FolderKey.fromAny("   "))
        assertNull(FolderKey.fromAny("system"))
        assertNull(FolderKey.fromAny(null))
    }
}
