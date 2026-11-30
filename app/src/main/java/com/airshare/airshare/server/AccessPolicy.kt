package com.airshare.airshare.server

import java.io.File
import java.util.Locale

object AccessPolicy {
    fun isInternalPath(rel: String): Boolean {
        val clean = rel.replace("\\", "/").trim('/')
        if (clean.isEmpty()) return false
        return clean.split('/').any { seg ->
            seg == FileOps.TRASH_DIR_NAME ||
                seg == ".nomedia" ||
                seg == ".thumbnails" ||
                seg == ".trash" ||
                seg == ".Trashes" ||
                SecurityManager.isTempPartFile(seg)
        }
    }

    fun isDotPath(rel: String): Boolean {
        val clean = rel.replace("\\", "/").trim('/')
        if (clean.isEmpty()) return false
        return clean.split('/').any { it.startsWith(".") }
    }

    fun isHiddenPath(rel: String, hidden: Set<String>): Boolean {
        val clean = rel.replace("\\", "/").trim('/')
        if (clean.isEmpty() || hidden.isEmpty()) return false
        val segments = clean.split('/')
        val bareNames = HashSet<String>()
        val pathPrefixes = HashSet<String>()
        for (h in hidden) {
            val norm = h.replace("\\", "/").trim('/')
            if (norm.isEmpty()) continue
            if ('/' in norm) pathPrefixes.add(norm) else bareNames.add(norm)
        }
        if (segments.any { it in bareNames }) return true
        val sb = StringBuilder()
        for (i in segments.indices) {
            if (i > 0) sb.append('/')
            sb.append(segments[i])
            if (sb.toString() in pathPrefixes) return true
        }
        return false
    }

    fun relativePath(root: File, candidate: File): String? {
        return try {
            val realRoot = root.canonicalPath
            val realCand = candidate.canonicalPath
            if (realCand == realRoot) ""
            else if (realCand.startsWith(realRoot + File.separator)) {
                realCand.removePrefix(realRoot + File.separator).replace(File.separatorChar, '/')
            } else null
        } catch (_: Exception) {
            null
        }
    }

    fun canRead(
        root: File,
        file: File,
        hidden: Set<String>,
        showHidden: Boolean,
        mediaOnly: Boolean,
        storageRootForHidden: File = root,
    ): Boolean {
        val relInRoot = relativePath(root, file) ?: return false
        if (isInternalPath(relInRoot)) return false
        val relForHidden = relativePath(storageRootForHidden, file) ?: relInRoot
        if (isInternalPath(relForHidden)) return false
        if (!showHidden && (isDotPath(relForHidden) || isHiddenPath(relForHidden, hidden))) return false
        if (mediaOnly) {
            val name = file.name
            val dot = name.lastIndexOf('.')
            val ext = if (dot >= 0) name.substring(dot).lowercase(Locale.ROOT) else ""
            if (ext !in SecurityManager.IMAGE_EXTS && ext !in SecurityManager.VIDEO_EXTS) return false
        }
        return true
    }
}
