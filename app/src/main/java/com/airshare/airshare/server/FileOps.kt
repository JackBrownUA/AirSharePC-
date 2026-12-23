package com.airshare.airshare.server

import com.airshare.airshare.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import android.content.Context
import android.media.MediaScannerConnection
import com.airshare.airshare.AppLog
import java.util.PriorityQueue

object FileOps {
    const val TRASH_DIR_NAME = ".airshare_trash"
    private val trashLock = Any()

    fun isInternalHidden(name: String): Boolean =
        name == TRASH_DIR_NAME || name == ".nomedia" || SecurityManager.isTempPartFile(name)

    private fun trashRoot(storage: File): File = File(storage, TRASH_DIR_NAME)
    private fun trashMetaFile(storage: File): File = File(trashRoot(storage), ".meta.json")

    private fun loadTrashMeta(storage: File): JSONObject {
        val f = trashMetaFile(storage)
        if (!f.isFile) return JSONObject()
        return try {
            JSONObject(f.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            AppLog.w("FileOps", "Corrupt trash meta", e)
            try {
                val corrupt = File(trashRoot(storage), ".meta.json.corrupt.${System.currentTimeMillis()}")
                if (!f.renameTo(corrupt)) {
                    f.copyTo(corrupt, overwrite = true)
                    f.delete()
                }
            } catch (ce: Exception) {
                AppLog.w("FileOps", "Failed to backup corrupt trash meta", ce)
            }
            val fallback = JSONObject()
            trashRoot(storage).listFiles()?.forEach { child ->
                val cname = child.name
                if (cname == ".nomedia" || cname.startsWith(".meta.json")) return@forEach
                val entry = JSONObject()
                    .put("id", cname)
                    .put("name", cname)
                    .put("orig_rel", cname)
                    .put("is_dir", child.isDirectory)
                    .put("deleted_at", child.lastModified())
                fallback.put(cname, entry)
            }
            fallback
        }
    }

    private fun saveTrashMeta(storage: File, meta: JSONObject) {
        val dir = trashRoot(storage)
        if (!dir.exists()) dir.mkdirs()
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) {
            try { nomedia.createNewFile() } catch (e: Exception) { AppLog.w("FileOps", "cleanup/nomedia failed", e) }
        }
        val target = trashMetaFile(storage)
        val tmp = File(dir, ".meta.json.tmp")
        try {
            tmp.writeText(meta.toString(2), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            AppLog.w("FileOps", "saveTrashMeta failed", e)
        }
    }

    private fun isSymbolicLinkSafe(file: File): Boolean =
        try { java.nio.file.Files.isSymbolicLink(file.toPath()) } catch (_: Exception) { true }

    private fun copyRecursivelySafe(src: File, dest: File, storageRoot: File): Boolean {
        val visitedDirs = HashSet<String>()
        fun copyNode(s: File, d: File, depth: Int): Boolean {
            if (depth > 32) return false
            if (isSymbolicLinkSafe(s)) return false
            if (!SecurityManager.isWithinStorage(storageRoot, s)) return false
            if (s.isDirectory) {
                val canon = try { s.canonicalPath } catch (_: Exception) { return false }
                if (!visitedDirs.add(canon)) return false
                if (!d.exists() && !d.mkdirs()) return false
                val children = try { s.listFiles() } catch (_: Exception) { null } ?: return false
                for (child in children) {
                    if (isSymbolicLinkSafe(child)) continue
                    if (!copyNode(child, File(d, child.name), depth + 1)) return false
                }
                try { d.setLastModified(s.lastModified()) } catch (_: Exception) {}
                return true
            } else if (s.isFile) {
                d.parentFile?.let { if (!it.exists()) it.mkdirs() }
                s.copyTo(d, overwrite = true)
                try { d.setLastModified(s.lastModified()) } catch (_: Exception) {}
                return true
            }
            return false
        }
        return copyNode(src, dest, 0)
    }

    private fun canonicalHiddenKey(hidden: Set<String>): String =
        if (hidden.isEmpty()) "" else hidden.map { it.replace("\\", "/").trim('/') }.sorted().joinToString("\u0000")

    private fun cleanRel(raw: String): String =
        raw.replace("\u0000", "").replace("\\", "/").trimStart('/')

    fun moveToTrash(storage: File, relPaths: List<String>): List<String> {
        return synchronized(trashLock) {
        val dir = trashRoot(storage)
        if (!dir.exists()) dir.mkdirs()
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) try { nomedia.createNewFile() } catch (e: Exception) { AppLog.w("FileOps", "cleanup/nomedia failed", e) }
        val meta = loadTrashMeta(storage)
        val moved = mutableListOf<String>()

        for (raw in relPaths) {
            val rel = cleanRel(raw)
            if (rel.isEmpty() || rel == TRASH_DIR_NAME || rel.startsWith("$TRASH_DIR_NAME/")) continue
            val src = File(storage, rel)
            if (!SecurityManager.isWithinStorage(storage, src) || src.canonicalPath == storage.canonicalPath) continue
            if (!src.exists()) continue
            val tid = "${System.currentTimeMillis() / 1000L}_${SecurityManager.randomHex(4)}"
            val dest = File(dir, tid)
            val ok = src.renameTo(dest) || run {
                try {
                    if (copyRecursivelySafe(src, dest, storage)) {
                        src.deleteRecursively()
                        true
                    } else {
                        try { dest.deleteRecursively() } catch (_: Exception) {}
                        false
                    }
                } catch (_: Exception) {
                    try { dest.deleteRecursively() } catch (_: Exception) {}
                    false
                }
            }
            if (ok) {
                meta.put(
                    tid,
                    JSONObject()
                        .put("id", tid)
                        .put("name", src.name)
                        .put("orig_rel", rel)
                        .put("is_dir", dest.isDirectory)
                        .put("deleted_at", System.currentTimeMillis() / 1000L),
                )
                moved.add(rel)
            }
        }
        if (moved.isNotEmpty()) saveTrashMeta(storage, meta)
        return moved
        }
    }

    fun listTrashItems(storage: File): JSONArray {
        return synchronized(trashLock) {
        val dir = trashRoot(storage)
        val arr = JSONArray()
        if (!dir.isDirectory) return arr
        val meta = loadTrashMeta(storage)
        val keys = mutableListOf<String>()
        val it = meta.keys()
        while (it.hasNext()) keys.add(it.next())
        keys.sortDescending()

        for (tid in keys) {
            val entry = meta.optJSONObject(tid) ?: continue
            val itemFile = File(dir, tid)
            if (!itemFile.exists()) continue
            val isDir = entry.optBoolean("is_dir", itemFile.isDirectory)
            val sz = if (isDir) "—" else SettingsStore.formatSize(itemFile.length())
            arr.put(
                JSONObject()
                    .put("id", tid)
                    .put("name", entry.optString("name", tid))
                    .put("orig_rel", entry.optString("orig_rel", ""))
                    .put("is_dir", isDir)
                    .put("size_str", sz),
            )
        }
        return arr
        }
    }

    fun restoreFromTrash(storage: File, ids: List<String>): List<String> {
        return synchronized(trashLock) {
        val dir = trashRoot(storage)
        val meta = loadTrashMeta(storage)
        val restored = mutableListOf<String>()
        for (rawId in ids) {
                try {
            val tid = File(rawId.replace("\u0000", "")).name
            val entry = meta.optJSONObject(tid) ?: continue
            val src = File(dir, tid)
            if (!src.exists()) {
                meta.remove(tid)
                continue
            }
            val origRel = cleanRel(entry.optString("orig_rel", entry.optString("name", tid)))
            val parentRel = File(origRel).parent
            var targetDir = if (!parentRel.isNullOrBlank()) File(storage, parentRel) else storage
            if (!SecurityManager.isWithinStorage(storage, targetDir)) targetDir = storage
            if (!targetDir.exists()) targetDir.mkdirs()
            val destName = File(origRel).name.ifBlank { entry.optString("name", tid) }
            val dest = if (src.isDirectory) {
                SecurityManager.reserveUniqueDir(targetDir, destName)
            } else {
                SecurityManager.reserveUniqueFile(targetDir, destName)
            }
            val ok = try {
                java.nio.file.Files.move(
                    src.toPath(),
                    dest.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
                true
            } catch (_: Exception) {
                try {
                    val copied = if (src.isDirectory) {
                        copyRecursivelySafe(src, dest, storage)
                    } else {
                        if (isSymbolicLinkSafe(src)) false else {
                            src.copyTo(dest, overwrite = true)
                            try { dest.setLastModified(src.lastModified()) } catch (_: Exception) {}
                            true
                        }
                    }
                    if (copied) {
                        src.deleteRecursively()
                        true
                    } else {
                        try { dest.deleteRecursively() } catch (_: Exception) {}
                        false
                    }
                } catch (_: Exception) {
                    try { dest.deleteRecursively() } catch (_: Exception) {}
                    false
                }
            }
            if (ok) {
                meta.remove(tid)
                val actualRel = try { dest.relativeTo(storage).invariantSeparatorsPath } catch (_: Exception) { origRel }
                restored.add(actualRel)
            }
                } catch (e: Exception) {
                    AppLog.w("FileOps", "restore item failed", e)
                }
        }
        saveTrashMeta(storage, meta)
        return restored
        }
    }

    fun purgeFromTrash(storage: File, ids: List<String>): Int {
        return synchronized(trashLock) {
        val dir = trashRoot(storage)
        val meta = loadTrashMeta(storage)
        var count = 0
        for (rawId in ids) {
            val tid = File(rawId.replace("\u0000", "")).name
            val src = File(dir, tid)
            if (src.exists()) {
                if (src.deleteRecursively()) count++
            }
            meta.remove(tid)
        }
        saveTrashMeta(storage, meta)
        return count
        }
    }

    fun emptyTrash(storage: File): Int {
        return synchronized(trashLock) {
        val dir = trashRoot(storage)
        if (!dir.isDirectory) return 0
        var count = 0
        dir.listFiles()?.forEach { child ->
            if (child.name != ".nomedia") {
                if (child.deleteRecursively()) count++
            }
        }
        saveTrashMeta(storage, JSONObject())
        return count
        }
    }

    fun notifyMediaScanner(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(context.applicationContext, paths.toTypedArray(), null, null)
        } catch (e: Exception) {
            AppLog.w("FileOps", "MediaScannerConnection.scanFile failed", e)
        }
    }

    fun notifyMediaScannerAndWait(context: Context, paths: List<String>, timeoutMs: Long = 2000L) {
        if (paths.isEmpty()) return
        try {
            val files = paths.flatMap { p ->
                val f = File(p)
                if (f.isDirectory) {
                    f.walkTopDown().onEnter { d -> !isSymbolicLinkSafe(d) }.filter { it.isFile && !isSymbolicLinkSafe(it) }.take(500).map { it.absolutePath }.toList()
                } else {
                    listOf(p)
                }
            }.distinct()
            if (files.isEmpty()) return
            val latch = java.util.concurrent.CountDownLatch(files.size)
            MediaScannerConnection.scanFile(context.applicationContext, files.toTypedArray(), null) { _, _ ->
                latch.countDown()
            }
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            AppLog.w("FileOps", "MediaScannerConnection.scanFile wait failed", e)
        }
    }

    fun renameItem(storage: File, relPath: String, newName: String, showHidden: Boolean = false): Pair<Boolean, String> {
        val rel = cleanRel(relPath)
        val cleanNew = File(newName.replace("\u0000", "").trim()).name
        if (rel.isEmpty() || cleanNew.isEmpty() || cleanNew in setOf(".", "..") || isInternalHidden(cleanNew)) {
            return false to "Invalid name"
        }
        if (!showHidden && (cleanNew.startsWith(".") || AccessPolicy.isDotPath(rel))) {
            return false to "Hidden names require Show Hidden"
        }
        val src = File(storage, rel)
        if (!SecurityManager.isWithinStorage(storage, src) || src.canonicalPath == storage.canonicalPath || !src.exists()) {
            return false to "Not found"
        }
        val dest = File(src.parentFile ?: storage, cleanNew)
        if (!SecurityManager.isWithinStorage(storage, dest)) return false to "Forbidden"
        if (dest.exists() && dest.canonicalPath != src.canonicalPath) return false to "Already exists"
        return if (src.renameTo(dest)) true to cleanNew else false to "Rename failed"
    }

    data class MoveCopyResult(val done: List<Pair<String, String>>, val failed: List<Pair<String, String>>)

    fun moveOrCopyItems(storage: File, relPaths: List<String>, destRelDir: String, copyMode: Boolean): MoveCopyResult {
        val cleanDest = cleanRel(destRelDir)
        val destDir = if (cleanDest.isEmpty()) storage else File(storage, cleanDest)
        if (!SecurityManager.isWithinStorage(storage, destDir) || !destDir.isDirectory) {
            return MoveCopyResult(emptyList(), relPaths.map { it to "Invalid destination" })
        }
        val done = mutableListOf<Pair<String, String>>()
        val failed = mutableListOf<Pair<String, String>>()
        for (raw in relPaths) {
            val rel = cleanRel(raw)
            if (rel.isEmpty()) continue
            val src = File(storage, rel)
            if (!SecurityManager.isWithinStorage(storage, src) || src.canonicalPath == storage.canonicalPath || !src.exists()) {
                failed += rel to "Not found"
                continue
            }
            if (src.isDirectory && (destDir.canonicalPath == src.canonicalPath || destDir.canonicalPath.startsWith(src.canonicalPath + File.separator))) {
                failed += rel to "Into itself"
                continue
            }
            var target: File? = null
            var copyComplete = false
            try {
                target = if (src.isDirectory) {
                    SecurityManager.reserveUniqueDir(destDir, src.name)
                } else {
                    SecurityManager.reserveUniqueFile(destDir, src.name)
                }
                if (copyMode) {
                    if (!copyRecursivelySafe(src, target, storage)) throw java.io.IOException("copy failed")
                    copyComplete = true
                } else {
                    val moved = try {
                        java.nio.file.Files.move(
                            src.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING
                        )
                        true
                    } catch (_: Exception) {
                        false
                    }
                    if (!moved) {
                        if (!copyRecursivelySafe(src, target, storage)) throw java.io.IOException("copy failed")
                        copyComplete = true
                        if (!src.deleteRecursively()) throw java.io.IOException("copied, but source not fully removed (copy kept)")
                    } else {
                        copyComplete = true
                    }
                }
                val newRel = if (cleanDest.isEmpty()) target.name else "$cleanDest/${target.name}"
                done += rel to newRel
            } catch (e: Exception) {
                AppLog.w("FileOps", "move/copy failed", e)
                if (!copyComplete) try { target?.deleteRecursively() } catch (e: Exception) { AppLog.w("FileOps", "cleanup/nomedia failed", e) }
                failed += rel to (e.message ?: e.javaClass.simpleName)
            }
        }
        return MoveCopyResult(done, failed)
    }

    fun createFolder(storage: File, relParent: String, folderName: String, showHidden: Boolean = false): Pair<Boolean, String> {
        val parentRel = cleanRel(relParent)
        val cleanName = File(folderName.replace("\u0000", "").trim()).name
        if (cleanName.isEmpty() || cleanName in setOf(".", "..") || isInternalHidden(cleanName)) {
            return false to "Invalid folder name"
        }
        if (!showHidden && (cleanName.startsWith(".") || AccessPolicy.isDotPath(parentRel))) {
            return false to "Hidden names require Show Hidden"
        }
        val parentDir = if (parentRel.isEmpty()) storage else File(storage, parentRel)
        if (!SecurityManager.isWithinStorage(storage, parentDir) || !parentDir.isDirectory) {
            return false to "Invalid parent"
        }
        val target = File(parentDir, cleanName)
        if (!SecurityManager.isWithinStorage(storage, target)) return false to "Forbidden"
        if (target.exists()) return false to "Already exists"
        return if (target.mkdir()) true to cleanName else false to "Cannot create folder"
    }

    private data class RecentCacheEntry(val key: String, val json: String, val createdMs: Long)
    @Volatile private var recentCache: RecentCacheEntry? = null
    private const val RECENT_CACHE_TTL_MS = 15_000L
    private const val SEARCH_CACHE_MAX = 32
    private const val SEARCH_CACHE_TTL_MS = 25_000L
    private data class SearchCacheEntry(val json: String, val createdMs: Long)
    private val searchCacheLock = Any()
    private val searchCache = object : LinkedHashMap<String, SearchCacheEntry>(SEARCH_CACHE_MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SearchCacheEntry>?): Boolean = size > SEARCH_CACHE_MAX
    }
    fun invalidateRecentCache() {
        recentCache = null
        invalidateSearchCache()
    }
    fun invalidateSearchCache() {
        synchronized(searchCacheLock) { searchCache.clear() }
    }
    fun scanRecentFiles(storage: File, hiddenItems: Set<String>, limit: Int = 100, rootPrefix: String = ""): JSONArray {
        val cacheKey = "${storage.absolutePath}\u0001${canonicalHiddenKey(hiddenItems)}\u0001$limit\u0001$rootPrefix"
        val now = System.currentTimeMillis()
        val cached = recentCache
        if (cached != null && cached.key == cacheKey && now - cached.createdMs < RECENT_CACHE_TTL_MS) {
            return JSONArray(cached.json)
        }
        data class Entry(val name: String, val rel: String, val size: Long, val mtime: Long, val kind: String)
        val heap = PriorityQueue<Entry>(limit.coerceAtLeast(1) + 1, compareBy<Entry> { it.mtime })
        var visited = 0
        val visitedDirs = HashSet<String>()
        val skip = setOf(".thumbnails", ".trash", ".Trashes", TRASH_DIR_NAME, "Android")
        fun walk(dir: File, relPrefix: String, depth: Int) {
            if (depth > 5 || visited >= 20_000) return
            val dirCanon = try { dir.canonicalPath } catch (_: Exception) { return }
            if (!visitedDirs.add(dirCanon)) return
            val files = dir.listFiles() ?: return
            for (f in files) {
                val n = f.name
                if (n.startsWith(".") || isInternalHidden(n) || n in skip) continue
                if (isSymbolicLinkSafe(f)) continue
                val rel = if (relPrefix.isEmpty()) n else "$relPrefix/$n"
                val fullRel = if (rootPrefix.isEmpty()) rel else "$rootPrefix/$rel"
                if (AccessPolicy.isInternalPath(fullRel) || AccessPolicy.isHiddenPath(fullRel, hiddenItems)) continue
                if (f.isDirectory) {
                    walk(f, rel, depth + 1)
                } else if (f.isFile) {
                    val dot = n.lastIndexOf('.')
                    val ext = if (dot >= 0) n.substring(dot).lowercase(Locale.ROOT) else ""
                    val kind = when {
                        ext in SecurityManager.IMAGE_EXTS -> "image"
                        ext in SecurityManager.VIDEO_EXTS -> "video"
                        else -> "file"
                    }
                    visited++
                    if (visited > 20_000) return
                    val entry = Entry(n, rel, f.length(), f.lastModified(), kind)
                    if (heap.size < limit) {
                        heap.offer(entry)
                    } else if (limit > 0) {
                        val minEntry = heap.peek()
                        if (minEntry != null && entry.mtime > minEntry.mtime) {
                            heap.poll()
                            heap.offer(entry)
                        }
                    }
                }
            }
        }
        walk(storage, "", 0)
        val sorted = heap.toList().sortedByDescending { it.mtime }
        val arr = JSONArray()
        for (e in sorted) {
            arr.put(
                JSONObject()
                    .put("name", e.name)
                    .put("rel_path", e.rel)
                    .put("size_str", SettingsStore.formatSize(e.size))
                    .put("kind", e.kind),
            )
        }
        recentCache = RecentCacheEntry(cacheKey, arr.toString(), System.currentTimeMillis())
        return arr
    }

    fun searchStorage(storage: File, query: String, folderLabel: String, hiddenSet: Set<String> = emptySet(), showHidden: Boolean = false, rootPrefix: String = ""): JSONArray {
        val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val arr = JSONArray()
        if (tokens.isEmpty()) return arr
        val cacheKey = "${storage.absolutePath}\u0001${tokens.joinToString(" ")}\u0001$folderLabel\u0001${canonicalHiddenKey(hiddenSet)}\u0001$showHidden\u0001$rootPrefix"
        val cached = synchronized(searchCacheLock) { searchCache[cacheKey] }
        if (cached != null && System.currentTimeMillis() - cached.createdMs < SEARCH_CACHE_TTL_MS) return JSONArray(cached.json)
        val skip = setOf(".thumbnails", ".trash", ".Trashes", TRASH_DIR_NAME)
        val visitedDirs = HashSet<String>()
        val deadlineNs = System.nanoTime() + 3_000_000_000L
        fun walk(dir: File, relPrefix: String, depth: Int) {
            if (arr.length() >= 5000 || System.nanoTime() > deadlineNs) { return }
            if (depth > 8) return
            val dirCanon = try { dir.canonicalPath } catch (_: Exception) { return }
            if (!visitedDirs.add(dirCanon)) return
            val files = dir.listFiles() ?: return
            for (f in files) {
                if (arr.length() >= 5000 || System.nanoTime() > deadlineNs) return
                val n = f.name
                if (isInternalHidden(n) || n in skip) continue
                if (isSymbolicLinkSafe(f)) continue
                val rel = if (relPrefix.isEmpty()) n else "$relPrefix/$n"
                val fullRel = if (rootPrefix.isEmpty()) rel else "$rootPrefix/$rel"
                if (AccessPolicy.isInternalPath(fullRel)) continue
                if (!showHidden && (n.startsWith(".") || AccessPolicy.isHiddenPath(fullRel, hiddenSet))) continue
                val low = n.lowercase(Locale.ROOT)
                if (tokens.all { low.contains(it) }) {
                    val isDir = f.isDirectory
                    val dot = n.lastIndexOf('.')
                    val ext = if (dot >= 0) n.substring(dot).lowercase(Locale.ROOT) else ""
                    val kind = when {
                        isDir -> "folder"
                        ext in SecurityManager.IMAGE_EXTS -> "image"
                        ext in SecurityManager.VIDEO_EXTS -> "video"
                        else -> "file"
                    }
                    arr.put(
                        JSONObject()
                            .put("name", n)
                            .put("rel_path", rel)
                            .put("is_dir", isDir)
                            .put("size_str", if (isDir) folderLabel else SettingsStore.formatSize(f.length()))
                            .put("kind", kind),
                    )
                }
                if (f.isDirectory) walk(f, rel, depth + 1)
            }
        }
        walk(storage, "", 0)
        synchronized(searchCacheLock) { searchCache[cacheKey] = SearchCacheEntry(arr.toString(), System.currentTimeMillis()) }
        return arr
    }

    fun cleanupOrphanParts(storage: File, olderThanMs: Long = 3_600_000L): Int {
        var removed = 0
        val now = System.currentTimeMillis()
        val visitedDirs = HashSet<String>()
        fun walk(dir: File, depth: Int) {
            if (depth > 6) return
            val dirCanon = try { dir.canonicalPath } catch (_: Exception) { return }
            if (!visitedDirs.add(dirCanon)) return
            val list = try { dir.listFiles() } catch (_: Exception) { null } ?: return
            for (f in list) {
                if (isSymbolicLinkSafe(f)) continue
                if (f.isDirectory) {
                    if (f.name != TRASH_DIR_NAME && f.name != "Android") walk(f, depth + 1)
                } else if (f.name.startsWith(".airshare_") && f.name.endsWith(".part") && now - f.lastModified() > olderThanMs) {
                    try {
                        if (f.delete()) removed++
                    } catch (e: Exception) {
                        AppLog.w("FileOps", "cleanupOrphanParts delete failed", e)
                    }
                }
            }
        }
        walk(storage, 0)
        return removed
    }
}

