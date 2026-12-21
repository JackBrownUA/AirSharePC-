package com.airshare.airshare.server

import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

data class ZipBrowseItem(
    val name: String,
    val entryPath: String,
    val isDir: Boolean,
    val size: Long,
    val kind: String,
)

object ZipBrowser {
    const val MAX_ENTRIES = 5000

    fun isZipName(name: String): Boolean = name.lowercase(Locale.ROOT).endsWith(".zip")

    fun sanitizeEntryPath(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val norm = raw.replace('\\', '/').replace("\u0000", "").replace(Regex("/+"), "/").trim('/')
        if (norm.isEmpty()) return null
        val parts = norm.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return norm
    }

    fun listEntries(zipFile: File, rawInnerDir: String = ""): List<ZipBrowseItem> {
        val innerDir = sanitizeEntryPath(rawInnerDir) ?: ""
        val prefix = if (innerDir.isEmpty()) "" else "$innerDir/"
        val folders = LinkedHashMap<String, ZipBrowseItem>()
        val files = mutableListOf<ZipBrowseItem>()

        ZipFile(zipFile).use { zf ->
            val enum = zf.entries()
            var count = 0
            while (enum.hasMoreElements() && count < MAX_ENTRIES) {
                val entry = enum.nextElement()
                count++
                val clean = sanitizeEntryPath(entry.name) ?: continue
                if (prefix.isNotEmpty() && !clean.startsWith(prefix)) continue
                val rest = if (prefix.isEmpty()) clean else clean.removePrefix(prefix)
                if (rest.isEmpty()) continue
                val slash = rest.indexOf('/')
                if (slash >= 0 || entry.isDirectory) {
                    val dirName = if (slash >= 0) rest.substring(0, slash) else rest
                    if (dirName.isEmpty() || dirName.startsWith(".")) continue
                    val dirPath = if (prefix.isEmpty()) dirName else "$prefix$dirName"
                    folders.putIfAbsent(
                        dirPath,
                        ZipBrowseItem(
                            name = dirName,
                            entryPath = dirPath,
                            isDir = true,
                            size = 0L,
                            kind = "folder",
                        ),
                    )
                } else {
                    if (rest.startsWith(".")) continue
                    val dot = rest.lastIndexOf('.')
                    val ext = if (dot >= 0) rest.substring(dot).lowercase(Locale.ROOT) else ""
                    val kind = when {
                        ext in SecurityManager.IMAGE_EXTS -> "image"
                        ext in SecurityManager.VIDEO_EXTS -> "video"
                        ext in setOf(".mp3", ".wav", ".ogg", ".flac", ".m4a", ".aac") -> "audio"
                        else -> "file"
                    }
                    files.add(
                        ZipBrowseItem(
                            name = rest,
                            entryPath = clean,
                            isDir = false,
                            size = entry.size.coerceAtLeast(0L),
                            kind = kind,
                        ),
                    )
                }
            }
        }

        val sortedFolders = folders.values.sortedBy { it.name.lowercase(Locale.ROOT) }
        val sortedFiles = files.sortedBy { it.name.lowercase(Locale.ROOT) }
        return sortedFolders + sortedFiles
    }
}
