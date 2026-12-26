package com.airshare.airshare.server

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import com.airshare.airshare.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Semaphore
import com.airshare.airshare.AppLog
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class MediaItem(
    val id: Long,
    val name: String,
    val absPath: String,
    val relPath: String,
    val album: String,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val kind: String,
)

sealed class ThumbResult { class Ok(val bytes: ByteArray) : ThumbResult(); object Busy : ThumbResult(); object NotFound : ThumbResult() }

class MediaLibrary(private val context: Context, private val store: SettingsStore) {
    private val cacheLock = Any()
    private var cachedAtMs = 0L
    private var cachedItems: List<MediaItem> = emptyList()
    @Volatile private var idByPath: Map<String, Long> = emptyMap()
    private val thumbDir = File(context.cacheDir, "airshare_thumbs").apply { mkdirs() }
    private val thumbSemaphore = Semaphore(3)
private val queryLock = Any()
private val thumbWriteCount = AtomicInteger(0)

companion object {
const val MAX_THUMB_CACHE_BYTES = 200L * 1024L * 1024L
}

init {
pruneThumbCacheIfNeeded(force = true)
}

    private fun applyExif(src: Bitmap, file: File): Bitmap {
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (e: Exception) {
            AppLog.w("MediaLibrary", "exif read failed", e)
            return src
        }
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.postScale(-1f, 1f)
            }
            else -> return src
        }
        return try {
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).also {
                if (it !== src) src.recycle()
            }
        } catch (e: OutOfMemoryError) {
            AppLog.w("MediaLibrary", "exif rotate OOM", e)
            src
        }
    }

    fun pruneThumbCacheIfNeeded(force: Boolean = false) {
        if (!force && thumbWriteCount.incrementAndGet() % 100 != 0) return
        try {
            val files = thumbDir.listFiles()?.filter { it.isFile } ?: return
            val now = System.currentTimeMillis()
            val remaining = ArrayList<File>(files.size)
            var total = 0L
            for (f in files) {
                if (f.name.endsWith(".tmp") && now - f.lastModified() > 3_600_000L && f.delete()) continue
                remaining.add(f)
                total += f.length()
            }
            if (total <= MAX_THUMB_CACHE_BYTES) return
            for (f in remaining.sortedBy { it.lastModified() }) {
                if (total <= MAX_THUMB_CACHE_BYTES) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        } catch (e: Exception) { AppLog.w("MediaLibrary", "operation failed", e) }
    }
    
    fun invalidateCache() = synchronized(cacheLock) {
        cachedAtMs = 0L
        cachedItems = emptyList()
    }

    private fun scanFilesystemFallback(
        rootDir: File,
        rootPath: String,
        out: MutableList<MediaItem>,
    ) {
        val rootWithSlash = if (rootPath.endsWith("/")) rootPath else "$rootPath/"
        val seenPaths = HashSet<String>(out.size * 2 + 64)
        for (item in out) seenPaths.add(item.absPath)
        val visitedDirs = HashSet<String>()
        val skipDirs = setOf(".thumbnails", ".trash", ".Trashes", FileOps.TRASH_DIR_NAME, "Android")
        val mediaRoots = listOf("DCIM", "Pictures", "Movies", "Download")
        val maxItems = 10_000
        val maxVisited = 30_000
        var visited = 0

        fun walk(dir: File, depth: Int) {
            if (depth > 6 || out.size >= maxItems || visited >= maxVisited) return
            val dirCanon = try { dir.canonicalPath } catch (_: Exception) { return }
            if (!visitedDirs.add(dirCanon)) return
            val files = try { dir.listFiles() } catch (_: Exception) { null } ?: return
            for (f in files) {
                if (out.size >= maxItems || visited >= maxVisited) return
                val n = f.name
                if (n.isEmpty() || n.startsWith(".") || n in skipDirs || FileOps.isInternalHidden(n)) continue
                if (try { java.nio.file.Files.isSymbolicLink(f.toPath()) } catch (_: Exception) { true }) continue
                if (f.isDirectory) {
                    walk(f, depth + 1)
                } else if (f.isFile) {
                    visited++
                    val dot = n.lastIndexOf('.')
                    val ext = if (dot >= 0) n.substring(dot).lowercase(Locale.ROOT) else ""
                    val kind = when {
                        ext in SecurityManager.IMAGE_EXTS -> "image"
                        ext in SecurityManager.VIDEO_EXTS -> "video"
                        else -> continue
                    }
                    val canon = try { f.canonicalPath } catch (_: Exception) { continue }
                    if (!canon.startsWith(rootWithSlash)) continue
                    val rel = canon.removePrefix(rootWithSlash).trimStart('/')
                    if (rel.isEmpty() || rel.startsWith(".") || rel.contains("/.") || AccessPolicy.isInternalPath(rel)) continue
                    if (!seenPaths.add(canon)) continue
                    val bucket = f.parentFile?.name?.takeIf { it.isNotBlank() } ?: "Phone"
                    val dateSec = (f.lastModified() / 1000L).coerceAtLeast(0L)
                    out.add(MediaItem(0L, n, canon, rel, bucket, f.length(), dateSec, kind))
                }
            }
        }

        for (name in mediaRoots) {
            val dir = File(rootDir, name)
            if (dir.isDirectory) {
                val isLink = try { java.nio.file.Files.isSymbolicLink(dir.toPath()) } catch (_: Exception) { true }
                if (!isLink) walk(dir, 0)
            }
        }
    }

    private fun queryAllMedia(): List<MediaItem> {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            if (cachedAtMs > 0L && (now - cachedAtMs) < 30_000L) {
                return cachedItems
            }
        }
        synchronized(queryLock) {
            val now2 = System.currentTimeMillis()
            synchronized(cacheLock) {
                if (cachedAtMs > 0L && (now2 - cachedAtMs) < 30_000L) {
                    return cachedItems
                }
            }
        val rootDir = store.getRootStorageDir()
        val rootPath = try { rootDir.canonicalPath } catch (_: Exception) { rootDir.absolutePath }
        val result = ArrayList<MediaItem>(2048)
        var mediaStoreFailed = false

        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
        )

        fun scanUri(uri: Uri, kind: String) {
            try {
                context.contentResolver.query(
                    uri,
                    projection,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
                )?.use { c ->
                    val idxId = c.getColumnIndex(MediaStore.MediaColumns._ID)
                    val idxData = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    val idxName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val idxDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    val idxSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val idxBucket = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)

                    while (c.moveToNext()) {
                        val absPath = if (idxData >= 0) c.getString(idxData) else null
                        if (absPath.isNullOrBlank()) continue
                        if (absPath.contains("/.airshare_trash/") || absPath.contains("/.thumbnails/")) continue
                        val rootWithSlash = if (rootPath.endsWith("/")) rootPath else "$rootPath/"
                        if (!absPath.startsWith(rootWithSlash)) continue
                        val rel = absPath.removePrefix(rootWithSlash).trimStart('/')
                        if (rel.isEmpty() || rel.startsWith(".") || rel.contains("/.")) continue
                        val id = if (idxId >= 0) c.getLong(idxId) else 0L
                        val name = (if (idxName >= 0) c.getString(idxName) else null) ?: File(absPath).name
                        val rawDateSec = if (idxDate >= 0) c.getLong(idxDate) else 0L
                        val dateSec = if (rawDateSec > 0L) rawDateSec else (File(absPath).lastModified() / 1000L)
                        val size = if (idxSize >= 0) c.getLong(idxSize) else 0L
                        val bucket = (if (idxBucket >= 0) c.getString(idxBucket) else null)
                            ?.takeIf { it.isNotBlank() }
                            ?: File(absPath).parentFile?.name
                            ?: "Phone"
                        result.add(MediaItem(id, name, absPath, rel, bucket, size, dateSec, kind))
                    }
                }
            } catch (e: Exception) {
                mediaStoreFailed = true
                AppLog.w("MediaLibrary", "MediaStore query failed", e)
            }
        }

        scanUri(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image")
        scanUri(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "video")
        if (result.isEmpty() || mediaStoreFailed) {
            scanFilesystemFallback(rootDir, rootPath, result)
        }
        result.sortByDescending { it.dateModifiedSec }
        val map = HashMap<String, Long>(result.size * 2)
        for (item in result) map[item.absPath] = item.id
        idByPath = map

        synchronized(cacheLock) {
            cachedItems = result
            cachedAtMs = System.currentTimeMillis()
        }
        return result
        }
    }

    fun findMediaId(file: File): Long {
        val needQuery = synchronized(cacheLock) { cachedAtMs == 0L }
        if (needQuery) queryAllMedia()
        idByPath[file.absolutePath]?.let { return it }
        val p = try { file.canonicalPath } catch (_: Exception) { return 0L }
        return idByPath[p] ?: 0L
    }

    fun getGalleryPage(
        album: String,
        offset: Int,
        limit: Int,
        showHidden: Boolean, trusted: Boolean = true,
        scopeRoot: File? = null,
    ): JSONObject {
        val all = queryAllMedia()
        val hiddenAlbums = store.hiddenAlbums.toSet()
        val hiddenFolders = store.hiddenItems.toSet()

        val albumCounts = LinkedHashMap<String, Int>()
        val albumDirs = HashMap<String, String>()
        val filtered = ArrayList<MediaItem>(all.size)
        var visibleTotal = 0
        val scopePath = if (!trusted && scopeRoot != null) try { scopeRoot.canonicalPath } catch (_: Exception) { scopeRoot.absolutePath } else null
        for (item in all) {
                   if (!trusted) {
                if (scopePath != null) {
                    if (!item.absPath.startsWith(scopePath + File.separator)) continue
                } else if (!item.relPath.startsWith("DCIM/Camera/", ignoreCase = true)) {
                    continue
                }
            }
            if (AccessPolicy.isInternalPath(item.relPath)) continue
            if (!showHidden && AccessPolicy.isHiddenPath(item.relPath, hiddenFolders)) continue
            albumCounts[item.album] = (albumCounts[item.album] ?: 0) + 1
            albumDirs.putIfAbsent(item.album, item.relPath.substringBeforeLast('/', ""))
            if (!showHidden && item.album in hiddenAlbums) continue; visibleTotal++
            if (album.isNotEmpty() && album != "__all__" && item.album != album) continue
            filtered.add(item)
        }
        val priorityAlbums = setOf("camera", "камера", "dcim")
        
        val albumsArr = JSONArray()
        albumCounts.entries
            .sortedWith(compareBy<Map.Entry<String, Int>> { if (it.key.lowercase(Locale.ROOT) in priorityAlbums) 0 else 1 }.thenByDescending { it.value }.thenBy { it.key.lowercase(Locale.ROOT) })
            .forEach { (name, cnt) ->
                if (showHidden || name !in hiddenAlbums) {
                    albumsArr.put(
                        JSONObject()
                            .put("name", name)
                            .put("count", cnt)
                            .put("dir", albumDirs[name] ?: "")
                            .put("hidden", name in hiddenAlbums),
                    )
                }
            }

        val safeOff = offset.coerceAtLeast(0)
        val safeLim = limit.coerceIn(1, 300)
        val total = filtered.size
        val slice = if (safeOff < total) filtered.subList(safeOff, (safeOff + safeLim).coerceAtMost(total)) else emptyList()

        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val grouped = LinkedHashMap<String, JSONArray>()
        for (item in slice) {
            val dateStr = sdf.format(Date(item.dateModifiedSec * 1000L))
            val list = grouped.getOrPut(dateStr) { JSONArray() }
            list.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("rel_path", item.relPath)
                    .put("album", item.album)
                    .put("size_str", SettingsStore.formatSize(item.sizeBytes))
                    .put("kind", item.kind),
            )
        }

        val groupsArr = JSONArray()
        for ((dateStr, itemsArr) in grouped) {
            groupsArr.put(JSONObject().put("date", dateStr).put("items", itemsArr))
        }

        return JSONObject()
            .put("groups", groupsArr)
            .put("albums", albumsArr)
            .put("total", total)
            .put("all_total", visibleTotal)
            .put("offset", safeOff)
            .put("has_more", (safeOff + safeLim) < total)
    }

      fun getOrCreateThumbnailResult(file: File, mediaId: Long = 0L): ThumbResult {
        if (!file.isFile || file.length() <= 0L) return ThumbResult.NotFound
        val ext = file.extension.lowercase(Locale.ROOT).let { if (it.isEmpty()) "" else ".$it" }
        if (ext !in SecurityManager.IMAGE_EXTS && ext !in SecurityManager.VIDEO_EXTS) return ThumbResult.NotFound
        val canonical = try { file.canonicalPath } catch (_: Exception) { return ThumbResult.NotFound }
        val keyRaw = "v2_$canonical:${file.lastModified()}:${file.length()}"
        val key = MessageDigest.getInstance("SHA-1").digest(keyRaw.toByteArray()).joinToString("") { "%02x".format(it) }
        val cacheFile = File(thumbDir, "$key.webp")
        if (cacheFile.isFile) {
            val cached = try { cacheFile.readBytes() } catch (_: Exception) { null }
            if (cached != null && cached.isNotEmpty()) return ThumbResult.Ok(cached)
        }

        var bmp: Bitmap? = null
        val acquired = try { thumbSemaphore.tryAcquire(2, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }
        if (!acquired) return ThumbResult.Busy
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaId > 0L) {
                val baseUri = if (ext in SecurityManager.VIDEO_EXTS) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
                val uri = ContentUris.withAppendedId(baseUri, mediaId)
                bmp = try {
                    context.contentResolver.loadThumbnail(uri, Size(320, 320), null)
                } catch (_: Exception) {
                    null
                }
            }
            if (bmp == null && ext in SecurityManager.VIDEO_EXTS) {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(file.absolutePath)
                    val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        mmr.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
                    } else {
                        mmr.getFrameAtTime(-1)
                    }
                    if (frame != null) {
                        val scale = (320f / maxOf(frame.width, frame.height).coerceAtLeast(1)).coerceAtMost(1f)
                        bmp = if (scale < 1f) {
                            Bitmap.createScaledBitmap(
                                frame,
                                (frame.width * scale).toInt().coerceAtLeast(1),
                                (frame.height * scale).toInt().coerceAtLeast(1),
                                true,
                            ).also { if (it !== frame) frame.recycle() }
                        } else {
                            frame
                        }
                    }
                } finally {
                    try { mmr.release() } catch (e: Exception) { AppLog.w("MediaLibrary", "operation failed", e) }
                }
            }
            if (bmp == null && ext in SecurityManager.IMAGE_EXTS) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                var sample = 1
                val w = opts.outWidth; val h = opts.outHeight
                if (w <= 0 || h <= 0) return ThumbResult.NotFound
                while (maxOf(w, h) / sample > 640 && sample < 1024) sample *= 2
                val opts2 = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
                bmp = BitmapFactory.decodeFile(file.absolutePath, opts2)?.let { applyExif(it, file) }
            }
            if (bmp != null) {
                val baos = ByteArrayOutputStream()
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                bmp.compress(fmt, 76, baos)
                val bytes = baos.toByteArray()
                bmp.recycle(); bmp = null
                if (bytes.isNotEmpty()) {
                        val tmp = File(thumbDir, "$key.${Thread.currentThread().id}.tmp")
                        try {
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(cacheFile)) {
                                tmp.delete()
                            }
                        } catch (e: Exception) {
                            AppLog.w("MediaLibrary", "thumb cache write failed", e)
                            tmp.delete()
                        }
                        pruneThumbCacheIfNeeded()
                    return ThumbResult.Ok(bytes)
                }
            }
        } catch (_: Exception) {
            try { bmp?.recycle() } catch (e: Exception) { AppLog.w("MediaLibrary", "operation failed", e) }
        } catch (e: OutOfMemoryError) {
            AppLog.w("MediaLibrary", "OOM generating thumbnail for ${file.name}", e)
            try { bmp?.recycle() } catch (e: Exception) { AppLog.w("MediaLibrary", "operation failed", e) }
            return ThumbResult.NotFound
        } finally { thumbSemaphore.release() }
        return ThumbResult.NotFound
    }
}
