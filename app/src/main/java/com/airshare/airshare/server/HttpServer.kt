package com.airshare.airshare.server

import android.content.Context
import android.content.res.Configuration
import android.webkit.MimeTypeMap
import com.airshare.airshare.AppI18n
import com.airshare.airshare.AppState
import com.airshare.airshare.AppLog
import com.airshare.airshare.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HttpServer(
    private val context: Context,
    private val store: SettingsStore,
    private val mediaLibrary: MediaLibrary,
    private val onChallengeCreated: (AuthChallenge) -> Unit,
    private val onLockoutAlert: (String, Int) -> Unit,
    private val onTransferCompleted: () -> Unit,
) {
    private data class DirEntryMeta(val file: File, val isDir: Boolean, val mtime: Long)
    private data class DirListCacheEntry(val dirMtime: Long, val cachedAtMs: Long, val entries: List<DirEntryMeta>)

    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var pool: ExecutorService? = null
    private val lastActivityMs = AtomicLong(System.currentTimeMillis())
    private val activeTransfers = java.util.concurrent.atomic.AtomicInteger(0)
    private val ipConnections = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    private val ipPreAuthConnections = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    private val dirListCache = ConcurrentHashMap<String, DirListCacheEntry>()
    private val openSockets: MutableSet<Socket> = java.util.Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    private class HeaderTooLarge : java.io.IOException()
    private class PayloadTooLarge : java.io.IOException()
    private class ClientGoneException(cause: java.io.IOException) : java.io.IOException(cause)

    private class GuardedOutputStream(private val inner: OutputStream) : OutputStream() {
        @Volatile var clientGone = false
        private fun <T> guard(block: () -> T): T {
            try { return block() } catch (e: java.io.IOException) { clientGone = true; throw ClientGoneException(e) }
        }
        override fun write(b: Int) = guard { inner.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) = guard { inner.write(b, off, len) }
        override fun flush() = guard { inner.flush() }
        override fun close() { try { inner.flush() } catch (_: java.io.IOException) { clientGone = true } }
    }

    private inline fun <T> trackTransfer(block: () -> T): T {
        activeTransfers.incrementAndGet()
        touchActivity()
        return try { block() } finally { activeTransfers.decrementAndGet(); touchActivity() }
    }

    private fun invalidateDirListCache() {
        dirListCache.clear()
        FileOps.invalidateSearchCache()
    }

    private fun tryAcquireIpSlot(
        map: ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>,
        ip: String,
        limit: Int,
    ): Boolean {
        var acquired = false
        map.compute(ip) { _, cur ->
            val next = (cur?.get() ?: 0) + 1
            if (next > limit) cur else {
                acquired = true
                java.util.concurrent.atomic.AtomicInteger(next)
            }
        }
        return acquired
    }

    private fun releaseIpSlot(
        map: ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>,
        ip: String,
    ) {
        map.compute(ip) { _, cur ->
            if (cur == null) null else {
                val next = cur.decrementAndGet()
                if (next <= 0) null else cur
            }
        }
    }

    companion object {
        private const val MAX_UPLOAD_BYTES = 64L * 1024 * 1024 * 1024
        private const val MAX_GUEST_HASH_BYTES = 256L * 1024 * 1024
        private const val DIR_LIST_CACHE_TTL_MS = 3_000L
        private const val STREAM_BUF = 256 * 1024
        private const val ITEMS_PER_PAGE = 300
        private val liveSocketsByIp = ConcurrentHashMap<String, MutableSet<Socket>>()
        fun registerSocket(ip: String, sock: Socket) {
            liveSocketsByIp.compute(ip) { _, cur ->
                (cur ?: java.util.Collections.newSetFromMap(ConcurrentHashMap())).apply { add(sock) }
            }
        }
        fun unregisterSocket(ip: String, sock: Socket) {
            liveSocketsByIp.computeIfPresent(ip) { _, cur ->
                cur.remove(sock)
                if (cur.isEmpty()) null else cur
            }
        }
        fun closeSocketsForIp(ip: String) {
            val set = liveSocketsByIp.remove(ip) ?: return
            for (s in set.toList()) {
                try { s.close() } catch (e: Exception) { AppLog.w("HttpServer", "close ip socket failed", e) }
            }
        }
        fun closeAllSockets() {
            val snapshot = liveSocketsByIp.values.toList()
            liveSocketsByIp.clear()
            for (set in snapshot) {
                for (s in set.toList()) {
                    try { s.close() } catch (e: Exception) { AppLog.w("HttpServer", "close socket failed", e) }
                }
            }
        }
    }

    private fun closeQuietly(c: java.io.Closeable?) { try { c?.close() } catch (e: Exception) { AppLog.w("HttpServer", "close failed", e) } }
    
    fun touchActivity() {
        lastActivityMs.set(System.currentTimeMillis())
    }

    fun getIdleSeconds(): Long {
        if (activeTransfers.get() > 0) return 0L
        return ((System.currentTimeMillis() - lastActivityMs.get()) / 1000L).coerceAtLeast(0L)
    }

    fun start(bindIp: String?, port: Int): Boolean {
        if (bindIp.isNullOrBlank()) return false
        stop()
        touchActivity()
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(java.net.InetSocketAddress(InetAddress.getByName(bindIp), port), 64)
            serverSocket = ss
            running = true
            pool = java.util.concurrent.ThreadPoolExecutor(
                48,
                48,
                30L,
                java.util.concurrent.TimeUnit.SECONDS,
                java.util.concurrent.ArrayBlockingQueue(128)
            ).apply { allowCoreThreadTimeOut(true) }
            acceptThread = Thread({
                while (running) {
                    try {
                        val sock = ss.accept()
                        sock.tcpNoDelay = true
                        sock.soTimeout = 10_000
                        try {
                    openSockets.add(sock)
                            pool?.execute { handleClient(sock) }
                        } catch (_: java.util.concurrent.RejectedExecutionException) {
                    try { sock.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray()) } catch (e: Exception) { AppLog.w("HttpServer", "cleanup", e) }
                    openSockets.remove(sock)
                            closeQuietly(sock)
                        }
                    } catch (_: Exception) {
                        if (!running) break
                    try { Thread.sleep(50) } catch (_: InterruptedException) { break }
                    }
                }
            }, "AirShare-Accept").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            AppLog.w("HttpServer", "start failed", e)
            stop()
            false
        }
    }

    fun stop() {
        running = false
        closeQuietly(serverSocket)
        serverSocket = null
        try { pool?.shutdownNow() } catch (e: Exception) { AppLog.w("HttpServer", "cleanup", e) }
        pool = null
        acceptThread = null
        openSockets.toList().forEach { try { it.close() } catch (e: Exception) { AppLog.w("HttpServer", "close socket", e) } }
        openSockets.clear()
        liveSocketsByIp.clear()
    }
    

    private fun readLine(ins: InputStream, deadlineNs: Long): String? {
        val baos = ByteArrayOutputStream(128)
        var b = ins.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 16384) throw HeaderTooLarge()
            if (System.nanoTime() > deadlineNs) throw java.net.SocketTimeoutException("header deadline")
            b = ins.read()
        }
        return baos.toString("UTF-8")
    }

    private fun parseQuery(qs: String?): Map<String, List<String>> {
        if (qs.isNullOrBlank()) return emptyMap()
        val map = LinkedHashMap<String, MutableList<String>>()
        for (part in qs.split("&")) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            val k = urlDecode(if (eq >= 0) part.substring(0, eq) else part)
            val v = urlDecode(if (eq >= 0) part.substring(eq + 1) else "")
            map.getOrPut(k) { mutableListOf() }.add(v)
        }
        return map
    }

    private fun urlDecode(s: String): String =
        try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { s }

    private fun parseCookies(header: String?): Map<String, String> {
        if (header.isNullOrBlank()) return emptyMap()
        val res = HashMap<String, String>()
        for (part in header.split(";")) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                res[part.substring(0, eq).trim()] = part.substring(eq + 1).trim()
            }
        }
        return res
    }

    private fun readBodyBytes(ins: InputStream, headers: Map<String, String>, maxBytes: Int = 2 * 1024 * 1024): ByteArray {
        val declared = headers["content-length"]?.toLongOrNull() ?: 0L; if (declared > maxBytes) throw PayloadTooLarge(); val len = declared.toInt().coerceIn(0, maxBytes)
        if (len <= 0) return ByteArray(0)
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val r = ins.read(out, off, len - off)
            if (r <= 0) break
            off += r
        }
        return if (off == len) out else out.copyOf(off)
    }

    private fun isAllowedHost(hostHeader: String?): Boolean {
        val h = hostHeader?.trim()?.lowercase(Locale.ROOT) ?: return false
        val expectedPort = serverSocket?.localPort ?: store.port
        val (name, portStr) = if (h.startsWith("[")) {
            val end = h.indexOf(']')
            if (end <= 1) return false
            val hostPart = h.substring(0, end + 1)
            val rest = h.substring(end + 1)
            if (rest.isNotEmpty() && !rest.startsWith(":")) return false
            hostPart to rest.removePrefix(":")
        } else {
            val idx = h.indexOf(':')
            if (idx >= 0) h.substring(0, idx) to h.substring(idx + 1) else h to ""
        }
        if (portStr.isNotEmpty()) {
            val port = portStr.toIntOrNull() ?: return false
            if (port != expectedPort) return false
        }
        return name == "localhost" || name == "127.0.0.1" || name == "[::1]" || SettingsStore.isPrivateLanIp(name)
    }

    private fun deviceIdFrom(cookies: Map<String, String>): String =
        cookies["airshare_dev"]?.takeIf { SecurityManager.isValidDeviceId(it) } ?: SecurityManager.randomHex(16)
    private fun activePrefix(storage: File): String =
        AccessPolicy.relativePath(store.getRootStorageDir(), storage).orEmpty()

    private fun toRootRel(prefix: String, relInActive: String): String {
        val clean = relInActive.replace('\\', '/').trim('/')
        return when {
            prefix.isEmpty() -> clean
            clean.isEmpty() -> prefix
            else -> "$prefix/$clean"
        }
    }

    private fun handleClient(sock: Socket) {
        try { sock.soTimeout = 10_000 } catch (e: Exception) { AppLog.w("HttpServer", "cleanup", e) }
       
        val ip = sock.inetAddress?.hostAddress?.substringBefore("%") ?: "unknown"
        if (!tryAcquireIpSlot(ipConnections, ip, 16)) {
            openSockets.remove(sock); closeQuietly(sock)
            return
        }
        var heldPreAuth = tryAcquireIpSlot(ipPreAuthConnections, ip, 12)
        if (!heldPreAuth) {
            releaseIpSlot(ipConnections, ip)
            openSockets.remove(sock); closeQuietly(sock)
            return
        }
        registerSocket(ip, sock)
        try {
            val ins = BufferedInputStream(sock.getInputStream(), 65536)
            val out = BufferedOutputStream(sock.getOutputStream(), 65536)
            val headerDeadlineNs = System.nanoTime() + 15_000_000_000L
            val reqLine = readLine(ins, headerDeadlineNs) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.ROOT)
            val rawTarget = parts[1]

            val headers = HashMap<String, String>()
            var headerBytes = reqLine.length
            var headerCount = 0
            while (true) {
                if (System.nanoTime() > headerDeadlineNs) {
                    sendText(out, 408, "Request Timeout", "Header timeout")
                    return
                }
                val line = readLine(ins, headerDeadlineNs) ?: break
                if (line.isEmpty()) break
                headerBytes += line.length
                headerCount++
                if (headerCount > 64 || headerBytes > 32768) {
                    sendText(out, 431, "Request Header Fields Too Large", "Header too large")
                    return
                }
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        line.substring(colon + 1).trim()
                }
            }

                if (!isAllowedHost(headers["host"])) { sendText(out, 421, "Misdirected Request", "Bad host"); return }
                if (!SettingsStore.isPrivateLanIp(ip) && ip != "127.0.0.1" && ip != "::1") {
                sendText(out, 403, "Forbidden", "Local network only")
                return
            }

            val qIdx = rawTarget.indexOf('?')
            val path = (if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget).replace("\u0000", "")
            val query = parseQuery(if (qIdx >= 0) rawTarget.substring(qIdx + 1) else null)
            val cookies = parseCookies(headers["cookie"])
            val reqDevId = cookies["airshare_dev"]?.takeIf { SecurityManager.isValidDeviceId(it) } ?: ""
            val lang = resolveLang(query, cookies, headers["accept-language"])

            if (method == "POST") {
                if (headers["x-airshare-req"]?.trim() != "1") {
                    sendText(out, 403, "Forbidden", "Forbidden")
                    return
                }
                val hostHeader = headers["host"]?.trim() ?: ""
                fun urlHostPort(rawUrl: String): String = try {
                    val uri = java.net.URI(rawUrl)
                    val h = uri.host ?: ""
                    if (uri.port != -1) "$h:${uri.port}" else h
                } catch (_: Exception) { "" }

                val origin = headers["origin"]
                if (!origin.isNullOrBlank()) {
                    val originHostPort = urlHostPort(origin)
                    if (originHostPort.isEmpty() || !originHostPort.equals(hostHeader, ignoreCase = true)) {
                        sendText(out, 403, "Forbidden", "Forbidden")
                        return
                    }
                } else {
                    val fetchSite = headers["sec-fetch-site"]?.trim()?.lowercase(Locale.ROOT)
                    if (!fetchSite.isNullOrEmpty() && fetchSite != "same-origin" && fetchSite != "none") {
                        sendText(out, 403, "Forbidden", "Forbidden")
                        return
                    }
                    val referer = headers["referer"]
                    if (!referer.isNullOrBlank()) {
                        val refHostPort = urlHostPort(referer)
                        if (refHostPort.isEmpty() || !refHostPort.equals(hostHeader, ignoreCase = true)) {
                            sendText(out, 403, "Forbidden", "Forbidden")
                            return
                        }
                    }
                }
            }
            if (method == "GET" && path == "/favicon.ico") { serveAsset(out, "favicon.png"); return }

            if (method == "GET" && path.startsWith("/assets/")) {
                serveAsset(out, path.removePrefix("/assets/"))
                return
            }

            if (SecurityManager.isIpDisconnected(ip, reqDevId)) {
                if (path.startsWith("/api/") || path.startsWith("/auth/") || path == "/login" || path == "/upload") {
                    sendJson(out, 403, JSONObject().put("error", AppI18n.tr(context, "web_dev_blocked", lang)))
                } else {
                    serveHtmlAsset(out, 403, "web/login.html", lang, langSyncHeaders(query, cookies, lang))
                }
                return
            }

            if (method == "GET" && path == "/auth/status") {
                val cid = query["cid"]?.firstOrNull() ?: ""
                val st = SecurityManager.getChallengeStatus(cid, ip)
                sendJson(out, 200, JSONObject().put("status", st))
                return
            }
            if (method == "GET" && path == "/auth/nonce") {
                val nonce = SecurityManager.createLoginNonce(ip)
                sendJson(out, 200, JSONObject().put("nonce", nonce), extraHeaders = mapOf("Cache-Control" to "no-store"))
                return
            }

            if (method == "POST" && path == "/auth/start") {
                handleAuthStart(ins, out, ip, headers, lang)
                return
            }
            if (method == "POST" && path == "/auth/claim") {
                handleAuthClaim(ins, out, ip, headers)
                return
            }
            if (method == "POST" && path == "/login") {
                handlePinLogin(ins, out, ip, headers, lang)
                return
            }
            if (method == "POST" && path == "/logout") {
                SecurityManager.removeSession(cookies["airshare_auth"])
                AppState.bumpDevices()
                sendJson(
                    out,
                    200,
                    JSONObject().put("ok", true),
                    mapOf("Set-Cookie" to "airshare_auth=; HttpOnly; Path=/; SameSite=Lax; Max-Age=0")
                )
                return
            }

            

            val currentPwd = store.password
            val session = if (currentPwd.isNotEmpty()) SecurityManager.getSession(cookies["airshare_auth"], ip, currentPwd, reqDevId) else null
            if (session == null) {
                if (path.startsWith("/api/") || path == "/upload") {
                    sendJson(out, 401, JSONObject().put("error", "Unauthorized"))
                } else {
                    serveHtmlAsset(out, 200, "web/login.html", lang, langSyncHeaders(query, cookies, lang))
                }
                return
            }
            if (heldPreAuth) {
                releaseIpSlot(ipPreAuthConnections, ip)
                heldPreAuth = false
            }
            sock.soTimeout = 60_000

            touchActivity()
            notifyClientIfNew(ip, headers["user-agent"] ?: "")

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    serveHtmlAsset(out, 200, "web/index.html", lang, langSyncHeaders(query, cookies, lang))
                }
                method == "GET" && path == "/api/list" -> {
                    handleApiList(out, query, session.trusted, lang)
                }
                method == "GET" && path == "/api/gallery" -> {
                    val album = query["album"]?.firstOrNull() ?: ""
                    val offset = query["offset"]?.firstOrNull()?.toIntOrNull() ?: 0
                    val limit = query["limit"]?.firstOrNull()?.toIntOrNull() ?: 120
                    val showHid = session.trusted && store.showHidden
                    sendJson(out, 200, mediaLibrary.getGalleryPage(album, offset, limit, showHid, session.trusted, scopeRoot = if (session.trusted) null else activeStorage()))
                }
                method == "GET" && path == "/api/recent" -> {
                    val storage = activeStorage()
                    val hid = if (session.trusted && store.showHidden) emptySet() else store.hiddenItems.toSet()
                    val items = FileOps.scanRecentFiles(storage, hid, 120, rootPrefix = activePrefix(storage))
                    sendJson(out, 200, JSONObject().put("results", items))
                }
                method == "GET" && path == "/api/trash" -> {
                    if (!session.trusted) {
                        sendJson(out, 403, JSONObject().put("error", "Trusted device required"))
                        return
                    }
                    val storage = store.getRootStorageDir()
                    sendJson(
                        out,
                        200,
                        JSONObject()
                            .put("items", FileOps.listTrashItems(storage))
                    )
                }
                method == "GET" && path == "/api/status" -> {
                    val statusObj = JSONObject()
                        .put("trusted", session.trusted)
                        .put("active_folder", store.activeFolderKey)
                        .put("show_hidden", session.trusted && store.showHidden)
                        .put("lang", lang)
                    if (query.containsKey("dir")) {
                        val relDir = (query["dir"]?.firstOrNull() ?: "").replace("\u0000", "").replace("\\", "/").trim('/')
                        val storage = activeStorage()
                        val targetDir = if (relDir.isEmpty()) storage else File(storage, relDir)
                        val safeRel = AccessPolicy.relativePath(storage, targetDir)
                        val rootRel = if (safeRel == null) "" else toRootRel(activePrefix(storage), safeRel)
                        val showHid = session.trusted && store.showHidden
                        val hiddenSet = store.hiddenItems.toSet()
                        val allowed = safeRel != null && targetDir.isDirectory &&
                            !AccessPolicy.isInternalPath(rootRel) &&
                            (showHid || safeRel.isEmpty() || (!AccessPolicy.isDotPath(rootRel) && !AccessPolicy.isHiddenPath(rootRel, hiddenSet)))
                        if (allowed) {
                            statusObj.put("dir_mtime", targetDir.lastModified())
                        }
                    }
                    sendJson(out, 200, statusObj)
                }
                method == "GET" && path == "/api/search" -> {
                    val q = query["q"]?.firstOrNull() ?: ""
                    val page = (query["page"]?.firstOrNull()?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    val limit = (query["limit"]?.firstOrNull()?.toIntOrNull() ?: 150).coerceIn(20, 500)
                    val fl = AppI18n.tr(context, "web_folder", lang)
                    val showHid = session.trusted && store.showHidden
                    val storage = activeStorage()
                    val all = FileOps.searchStorage(storage, q, fl, store.hiddenItems.toSet(), showHid, rootPrefix = activePrefix(storage))
                    val total = all.length()
                    val totalPages = if (total == 0) 1 else ((total + limit - 1) / limit)
                    val safePage = page.coerceAtMost(totalPages)
                    val fromIdx = (safePage - 1) * limit
                    val toIdx = minOf(total, fromIdx + limit)
                    val slice = JSONArray()
                    for (i in fromIdx until toIdx) slice.put(all.get(i))
                    sendJson(out, 200, JSONObject().put("results", slice).put("total", total).put("page", safePage).put("total_pages", totalPages))
                }
                method == "GET" && path == "/api/zip/list" -> {
                    val rel = (query["path"]?.firstOrNull() ?: "").replace("\u0000", "").trimStart('/')
                    val inner = query["inner"]?.firstOrNull() ?: ""
                    handleApiZipList(out, rel, inner, session.trusted && store.showHidden, lang)
                }
                (method == "GET" || method == "HEAD") && path == "/api/zip/entry" -> trackTransfer {
                    val rel = (query["path"]?.firstOrNull() ?: "").replace("\u0000", "").trimStart('/')
                    val entry = query["entry"]?.firstOrNull() ?: ""
                    val asAttach = query["download"]?.firstOrNull() == "1"
                    handleApiZipEntry(out, rel, entry, asAttach, method == "HEAD", session.trusted && store.showHidden)
                }
                method == "GET" && path == "/api/hash" -> trackTransfer {
                    val rel = (query["path"]?.firstOrNull() ?: "").replace("\u0000", "").trimStart('/')
                    val f = File(activeStorage(), rel)
                    if (!f.isFile || !AccessPolicy.canRead(activeStorage(), f, store.hiddenItems.toSet(), session.trusted && store.showHidden, false, store.getRootStorageDir())) {
                        sendJson(out, 404, JSONObject().put("error", "Not found"))
                    } else if (!session.trusted && f.length() > MAX_GUEST_HASH_BYTES) {
                        sendJson(out, 413, JSONObject().put("error", "File too large for guest hash"))
                    } else {
                        val sha = SecurityManager.computeCachedSha256(f)
                        sendJson(out, 200, JSONObject().put("name", f.name).put("sha256", sha))
                    }
                }
                (method == "GET" || method == "HEAD") && path.startsWith("/file/") -> trackTransfer {
                    val rel = urlDecode(path.removePrefix("/file/")).replace("\u0000", "").trimStart('/')
                    val f = File(activeStorage(), rel)
                    val asAttach = query["download"]?.firstOrNull() == "1"
                    val isThumb = query["thumb"]?.firstOrNull() == "1"
                    streamFile(out, activeStorage(), f, headers, asAttach, isThumb, 0L, method == "HEAD", showHidden = session.trusted && store.showHidden, mediaOnly = false)
                }
                (method == "GET" || method == "HEAD") && path.startsWith("/media/") -> trackTransfer {
                    val sub = path.removePrefix("/media/")
                    val (cleanSub, pathThumb) = when {
                        sub.startsWith("thumb/") -> sub.removePrefix("thumb/") to true
                        sub.startsWith("raw/") -> sub.removePrefix("raw/") to false
                        else -> sub to false
                    }
                    val rel = urlDecode(cleanSub).replace("\u0000", "").trimStart('/')
                    val fullRoot = store.getRootStorageDir()
                    val scope = if (session.trusted) fullRoot else activeStorage()
                    val f = File(fullRoot, rel)
                    val asAttach = query["download"]?.firstOrNull() == "1"
                    val isThumb = pathThumb || query["thumb"]?.firstOrNull() == "1"
                    val mid = mediaLibrary.findMediaId(f)
                    streamFile(out, scope, f, headers, asAttach, isThumb, mid, method == "HEAD", showHidden = session.trusted && store.showHidden, mediaOnly = true)
                }
                method == "GET" && path == "/zip" ->trackTransfer  {
                    val rel = (query["dir"]?.firstOrNull() ?: query["path"]?.firstOrNull() ?: "").replace("\u0000", "").trimStart('/')
                    streamFolderZip(out, File(activeStorage(), rel), showHidden = session.trusted && store.showHidden)
                }
                method == "GET" && path == "/download_selected" ->trackTransfer  {
                    val files = (query["files"] ?: emptyList()) + (query["p"] ?: emptyList())
                    val useRootZip = session.trusted && query["base"]?.firstOrNull() == "root"
                    streamSelectedZip(out, files, showHidden = session.trusted && store.showHidden, useRoot = useRootZip)
                }
                method == "POST" && path == "/upload" -> trackTransfer {
                    if (!session.trusted) {
                        sendText(out, 403, "Forbidden", "Trusted device required")
                        return
                    }
                    handleUpload(ins, out, query, headers)
                }
                method == "POST" && path == "/api/op" -> {
                    if (!session.trusted) {
                        sendJson(out, 403, JSONObject().put("error", "Trusted device required"))
                        return
                    }
                    handleApiOp(ins, out, query, headers)
                }
                else -> sendText(out, 404, "Not Found", "Not Found")
            }
        } catch (_: HeaderTooLarge) { try { sendText(BufferedOutputStream(sock.getOutputStream()), 431, "Request Header Fields Too Large", "Header too large") } catch (e: Exception) { AppLog.w("HttpServer", "cleanup", e) } } catch (_: PayloadTooLarge) { try { sendText(BufferedOutputStream(sock.getOutputStream()), 413, "Payload Too Large", "Payload too large") } catch (e: Exception) { AppLog.w("HttpServer", "cleanup", e) } } catch (e: Exception) { AppLog.w("HttpServer", "request failed", e)
        } finally {
            unregisterSocket(ip, sock)
            openSockets.remove(sock)
            if (heldPreAuth) releaseIpSlot(ipPreAuthConnections, ip)
            releaseIpSlot(ipConnections, ip)
            closeQuietly(sock)
        }
    }

    private fun activeStorage(): File = store.resolveFolder(store.activeFolderKey)

    private fun resolveLang(query: Map<String, List<String>>, cookies: Map<String, String>, acceptLang: String?): String {
        query["lang"]?.firstOrNull()?.lowercase(Locale.ROOT)?.let { if (it in SettingsStore.SUPPORTED_CODES) return it }
        val syncedAppLang = cookies["airshare_app_lang"]?.lowercase(Locale.ROOT)
        if (syncedAppLang == store.language) {
            cookies["airshare_lang"]?.lowercase(Locale.ROOT)?.let { if (it in SettingsStore.SUPPORTED_CODES) return it }
        }
        return store.language
    }

    private fun langSyncHeaders(query: Map<String, List<String>>, cookies: Map<String, String>, lang: String): Map<String, String> {
        val qLang = query["lang"]?.firstOrNull()?.lowercase(Locale.ROOT)?.takeIf { it in SettingsStore.SUPPORTED_CODES }
        val appLang = store.language
        return when {
            qLang != null -> mapOf(
                "Set-Cookie" to "airshare_lang=$qLang; Path=/; SameSite=Lax\r\nSet-Cookie: airshare_app_lang=$appLang; Path=/; SameSite=Lax"
            )
            cookies["airshare_app_lang"]?.lowercase(Locale.ROOT) != appLang -> mapOf(
                "Set-Cookie" to "airshare_lang=; Path=/; SameSite=Lax; Max-Age=0\r\nSet-Cookie: airshare_app_lang=$appLang; Path=/; SameSite=Lax"
            )
            else -> emptyMap()
        }
    }
    private fun detectDeviceLabel(ua: String?): String {
        val s = ua ?: ""
        return when {
            "Windows" in s -> "Windows PC"
            "Macintosh" in s || "Mac OS" in s -> "Mac"
            "Android" in s -> "Android"
            "iPhone" in s || "iPad" in s -> "iOS"
            "Linux" in s -> "Linux PC"
            else -> "PC"
        }
    }
    
    private fun notifyClientIfNew(ip: String, ua: String) {
            if (!SecurityManager.markIpNotified(ip)) { return }
            val osName = detectDeviceLabel(ua)
        store.addRecentIp("$osName • $ip")
        AppState.bumpDevices()
        AppState.showToast(AppI18n.tr(context, "toast_connected", store.language, "dev" to osName, "ip" to ip))
    }

    private fun handleAuthStart(ins: InputStream, out: OutputStream, ip: String, headers: Map<String, String>, lang: String) {
        val reqDev = parseCookies(headers["cookie"])["airshare_dev"]?.takeIf { SecurityManager.isValidDeviceId(it) } ?: ""
        val (startOk, startRetry) = SecurityManager.checkAuthStartLimit(ip)
        if (!startOk) {
            AppLog.w("HttpServer", "auth/start 429 ip=$ip retry=${startRetry}s")
            sendJson(out, 429, JSONObject().put("error", AppI18n.tr(context, "web_rate_limit", lang, "sec" to startRetry)).put("retry_after", startRetry), extraHeaders = mapOf("Retry-After" to startRetry.toString()))
            return
        }
        val (rateOk, retrySec) = SecurityManager.checkRateLimit(ip, reqDev)
        if (!rateOk) {
            sendJson(out, 429, JSONObject().put("error", AppI18n.tr(context, "web_rate_limit", lang, "sec" to retrySec)).put("retry_after", retrySec))
            return
        }
        val raw = readBodyBytes(ins, headers, 8192).toString(Charsets.UTF_8)
        val obj = try { JSONObject(raw.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        val mode = obj.optString("mode", "biometric"); val actionCheck = obj.optString("action", "login"); if (actionCheck != "login" || mode !in setOf("biometric", "pairs")) { sendJson(out, 400, JSONObject().put("error", "Invalid auth parameters")); return }; val authCookies = parseCookies(headers["cookie"]); val devId = deviceIdFrom(authCookies)
        val trustedNow = store.isDeviceTrusted(devId)
        val effectiveMode = if (trustedNow) mode else "pairs"
        val ch = SecurityManager.createChallenge(
            ip = ip,
            device = detectDeviceLabel(headers["user-agent"]),
            mode = effectiveMode,
            action = "login",
            deviceId = devId,
            knownTrusted = trustedNow,
        )
        AppLog.w("HttpServer", "auth/start challenge=${ch.id} ip=$ip mode=$effectiveMode knownTrusted=$trustedNow"); onChallengeCreated(ch)
        sendJson(
            out,
            200,
            JSONObject()
                .put("cid", ch.id)
                .put("mode", effectiveMode)
                .put("target", ch.target)
                .put("pairs", JSONArray(ch.pairs)),
        )
    }

    private fun handleAuthClaim(ins: InputStream, out: OutputStream, ip: String, headers: Map<String, String>) {
        val currentPwd = store.password
        if (currentPwd.isEmpty()) {
            sendJson(out, 503, JSONObject().put("error", "Keystore temporarily unavailable"))
            return
        }
        val raw = readBodyBytes(ins, headers, 8192).toString(Charsets.UTF_8)
        val obj = try { JSONObject(raw.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        val cid = obj.optString("cid", "")
        val ch = SecurityManager.claimApprovedChallenge(cid, ip)
        if (ch == null) {
            sendJson(out, 401, JSONObject().put("error", "Not approved"))
            return
        }
        SecurityManager.clearAuthFailures(ip, ch.deviceId)
        if (ch.trusted && ch.deviceId.isNotBlank()) store.trustDevice(ch.deviceId)
        val tok = SecurityManager.createSessionToken(ip, currentPwd, ch.trusted, ch.deviceId); val authCookie = "airshare_auth=$tok; HttpOnly; Path=/; SameSite=Lax"; val cookieHeader = if (ch.deviceId.isNotBlank()) "$authCookie\r\nSet-Cookie: airshare_dev=${ch.deviceId}; HttpOnly; Path=/; SameSite=Lax; Max-Age=31536000" else authCookie
        AppState.bumpDevices()
        sendJson(
            out,
            200,
            JSONObject().put("ok", true).put("trusted", ch.trusted),
            extraHeaders = mapOf("Set-Cookie" to cookieHeader),
        )
    }

    private fun handlePinLogin(ins: InputStream, out: OutputStream, ip: String, headers: Map<String, String>, lang: String) {
        val reqCookies = parseCookies(headers["cookie"])
        val existingDevId = reqCookies["airshare_dev"]?.takeIf { SecurityManager.isValidDeviceId(it) } ?: ""
        val (globalOk, globalRetry) = SecurityManager.checkGlobalPinLimit()
        if (!globalOk) {
            sendJson(out, 429, JSONObject().put("error", AppI18n.tr(context, "web_rate_limit", lang, "sec" to globalRetry)), extraHeaders = mapOf("Retry-After" to globalRetry.toString()))
            return
        }
        val (rateOk, retrySec) = SecurityManager.checkRateLimit(ip, existingDevId)
        if (!rateOk) {
            sendJson(out, 429, JSONObject().put("error", AppI18n.tr(context, "web_rate_limit", lang, "sec" to retrySec)), extraHeaders = mapOf("Retry-After" to retrySec.toString()))
            return
        }
        val currentPwd = store.password
        if (currentPwd.isEmpty()) {
            sendJson(out, 503, JSONObject().put("error", "Keystore temporarily unavailable"))
            return
        }
        val raw = readBodyBytes(ins, headers, 8192).toString(Charsets.UTF_8)
        val obj = try { JSONObject(raw.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        val nonce = obj.optString("nonce", "").trim()
        val proof = obj.optString("proof", "").trim().lowercase(Locale.ROOT)
        val proofOk = nonce.isNotEmpty() &&
            SecurityManager.isValidSha256Hex(proof) &&
            SecurityManager.consumeLoginNonce(nonce, ip) &&
            SecurityManager.constantTimeEquals(proof, SecurityManager.computePinProof(nonce, currentPwd))

        if (proofOk) {
            val devId = deviceIdFrom(reqCookies)
            SecurityManager.clearAuthFailures(ip, devId)
            val startTrusted = store.isDeviceTrusted(devId)
            if (!startTrusted) {
                val ch = SecurityManager.createChallenge(ip = ip, device = detectDeviceLabel(headers["user-agent"]), mode = "biometric", action = "role_select", deviceId = devId, knownTrusted = false)
                AppLog.w("HttpServer", "login role_select challenge=${ch.id} ip=$ip")
                onChallengeCreated(ch)
            }
            val tok = SecurityManager.createSessionToken(ip, currentPwd, trusted = startTrusted, deviceId = devId)
            AppState.bumpDevices()
            val authCookie = "airshare_auth=$tok; HttpOnly; Path=/; SameSite=Lax"
            val cookieHeader = "$authCookie\r\nSet-Cookie: airshare_dev=$devId; HttpOnly; Path=/; SameSite=Lax; Max-Age=31536000"
            sendJson(
                out,
                200,
                JSONObject().put("ok", true).put("trusted", startTrusted),
                extraHeaders = mapOf("Set-Cookie" to cookieHeader),
            )
            return
        }

        val (count, locked) = SecurityManager.registerAuthFailure(ip, existingDevId)
        AppState.showToast(AppI18n.tr(context, "toast_bad_pin", store.language, "ip" to ip), "error")
        if (locked) onLockoutAlert(ip, count)
        val code = if (locked) 429 else 401
        val retryAfter = if (locked) SecurityManager.checkRateLimit(ip, existingDevId).second else 0
        val err = if (locked) AppI18n.tr(context, "web_rate_limit", lang, "sec" to retryAfter) else AppI18n.tr(context, "pin_hint", lang)
        sendJson(out, code, JSONObject().put("error", err), extraHeaders = if (locked) mapOf("Retry-After" to retryAfter.toString()) else emptyMap())
    }

    private fun handleApiList(out: OutputStream, query: Map<String, List<String>>, trusted: Boolean, lang: String) {
        val storage = activeStorage()
        val relDir = (query["path"]?.firstOrNull() ?: query["dir"]?.firstOrNull() ?: "").replace("\u0000", "").replace("\\", "/").trim('/')
        val dir = if (relDir.isEmpty()) storage else File(storage, relDir)
        val favorites = store.favorites
        val hiddenSet = store.hiddenItems.toSet()
        val showHidden = trusted && store.showHidden
        val prefix = activePrefix(storage)
        val rootDir = store.getRootStorageDir()

        val safeRelDir = AccessPolicy.relativePath(storage, dir)
        val rootRelDir = if (safeRelDir == null) "" else toRootRel(prefix, safeRelDir)
        if (safeRelDir == null || !dir.isDirectory || AccessPolicy.isInternalPath(rootRelDir) ||
            (!showHidden && safeRelDir.isNotEmpty() && (AccessPolicy.isDotPath(rootRelDir) || AccessPolicy.isHiddenPath(rootRelDir, hiddenSet)))
        ) {
            sendJson(out, 404, JSONObject().put("error", "Directory not found"))
            return
        }

        val cacheKey = try { dir.canonicalPath } catch (_: Exception) { dir.absolutePath }
        val dirMtime = dir.lastModified()
        val nowMs = System.currentTimeMillis()
        val cached = dirListCache[cacheKey]
        val allEntries = if (cached != null && cached.dirMtime == dirMtime && (nowMs - cached.cachedAtMs) <= DIR_LIST_CACHE_TTL_MS) {
            cached.entries
        } else {
            val scanned = dir.listFiles()?.mapNotNull { f ->
                val n = f.name
                if (FileOps.isInternalHidden(n)) null
                else DirEntryMeta(f, f.isDirectory, f.lastModified())
            } ?: emptyList()
            if (dirListCache.size > 64) dirListCache.clear()
            dirListCache[cacheKey] = DirListCacheEntry(dirMtime, nowMs, scanned)
            scanned
        }

        val visibleEntries = if (showHidden) allEntries else allEntries.filter { entry ->
            val n = entry.file.name
            if (n.startsWith(".")) return@filter false
            if (hiddenSet.isEmpty()) return@filter true
            val relItem = if (relDir.isEmpty()) n else "$relDir/$n"
            !AccessPolicy.isHiddenPath(toRootRel(prefix, relItem), hiddenSet)
        }

        val sortKey = query["sort"]?.firstOrNull() ?: "date"
        val desc = (query["order"]?.firstOrNull() ?: if (sortKey == "name") "asc" else "desc") == "desc"
        val sizesForSort = if (sortKey == "size") visibleEntries.associateWith { if (it.isDir) 0L else it.file.length() } else null
        val byKey = Comparator<DirEntryMeta> { a, b ->
            if (a.isDir != b.isDir) return@Comparator if (a.isDir) -1 else 1
            if (a.isDir) return@Comparator a.file.name.compareTo(b.file.name, ignoreCase = true)
            val r = when (sortKey) {
                "name" -> a.file.name.compareTo(b.file.name, ignoreCase = true)
                "size" -> (sizesForSort?.get(a) ?: 0L).compareTo(sizesForSort?.get(b) ?: 0L)
                else -> a.mtime.compareTo(b.mtime)
            }
            if (desc) -r else r
        }
        val sorted = visibleEntries.sortedWith(
            compareBy<DirEntryMeta> { e ->
                val relItem = if (relDir.isEmpty()) e.file.name else "$relDir/${e.file.name}"
                !(toRootRel(prefix, relItem) in favorites)
            }.then(byKey),
        )

        val total = sorted.size
        val totalPages = ((total + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE).coerceAtLeast(1)
        val page = (query["page"]?.firstOrNull()?.toIntOrNull() ?: 1).coerceIn(1, totalPages)
        val start = (page - 1) * ITEMS_PER_PAGE
        val pageSlice = if (start < total) sorted.subList(start, (start + ITEMS_PER_PAGE).coerceAtMost(total)) else emptyList()

        val itemsArr = JSONArray()
        for (entry in pageSlice) {
            val f = entry.file
            val relItem = if (relDir.isEmpty()) f.name else "$relDir/${f.name}"
            val isDir = entry.isDir
            val dot = f.name.lastIndexOf('.')
            val ext = if (!isDir && dot >= 0) f.name.substring(dot).lowercase(Locale.ROOT) else ""
            val kind = when {
                isDir -> "folder"
                ext in SecurityManager.IMAGE_EXTS -> "image"
                ext in SecurityManager.VIDEO_EXTS -> "video"
                else -> "file"
            }
            val sizeVal = if (isDir) 0L else (sizesForSort?.get(entry) ?: f.length())
            itemsArr.put(
                JSONObject()
                    .put("name", f.name)
                    .put("rel_path", relItem)
                    .put("is_dir", isDir)
                    .put("size_str", if (isDir) AppI18n.tr(context, "web_folder", lang) else SettingsStore.formatSize(sizeVal))
                    .put("kind", kind).put("mtime", entry.mtime / 1000L)
                    .put("fav", toRootRel(prefix, relItem) in favorites),
            )
        }

        val favArr = JSONArray()
        for (fav in favorites) {
            val ff = File(rootDir, fav)
            val inActive = AccessPolicy.relativePath(storage, ff)
            if (!inActive.isNullOrEmpty() && ff.isDirectory) {
                favArr.put(inActive)
            }
        }

        val uploadDest = "/" + if (relDir.isNotEmpty()) relDir else store.activeFolderKey
        sendJson(
            out,
            200,
            JSONObject()
                .put("rel_dir", relDir)
                .put("trusted", trusted)
                .put("show_hidden", showHidden)
                .put("active_folder", store.activeFolderKey).put("active_prefix", prefix)
                .put("upload_dest", uploadDest)
                .put("favorites", favArr)
                .put("page", page)
                .put("total_pages", totalPages)
                .put("total_items", total)
                .put("items", itemsArr),
        )
    }

    private fun handleApiOp(ins: InputStream, out: OutputStream, query: Map<String, List<String>>, headers: Map<String, String>) {
        val op = query["op"]?.firstOrNull() ?: ""
        val raw = readBodyBytes(ins, headers, 1048576).toString(Charsets.UTF_8)
        val obj = try { JSONObject(raw.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        val active = activeStorage()
        val root = store.getRootStorageDir()
        val useRoot = obj.optString("base") == "root"

        fun jsonStringList(key: String): List<String> {
            val a = obj.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optString(it)?.takeIf { s -> s.isNotBlank() } }
        }

        val showHidden = store.showHidden
        val hiddenSet = store.hiddenItems.toSet()
        fun isBlockedHidden(rootRel: String): Boolean =
            !showHidden && (AccessPolicy.isDotPath(rootRel) || AccessPolicy.isHiddenPath(rootRel, hiddenSet))

        when (op) {
            "rename" -> {
                val oldPath = obj.optString("path")
                val newName = obj.optString("new_name")
                val cleanNew = File(newName.replace("\u0000", "").trim()).name
                val safeOldRel = AccessPolicy.relativePath(active, File(active, oldPath))
                if (safeOldRel.isNullOrBlank() || AccessPolicy.isInternalPath(oldPath) || AccessPolicy.isInternalPath(newName) ||
                    isBlockedHidden(toRootRel(activePrefix(active), safeOldRel)) || (!showHidden && cleanNew.startsWith("."))
                ) {
                    sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path"))
                    return
                }
                val (ok, msg) = FileOps.renameItem(active, oldPath, newName, showHidden = showHidden)
                if (ok) { mediaLibrary.invalidateCache(); FileOps.invalidateRecentCache(); invalidateDirListCache(); val prefix = activePrefix(active); val oldFile = File(active, oldPath); val newFile = File(oldFile.parentFile ?: active, msg); val oldRel = AccessPolicy.relativePath(active, oldFile); val newRel = AccessPolicy.relativePath(active, newFile); if (!oldRel.isNullOrBlank() && !newRel.isNullOrBlank()) { val oldRootRel = toRootRel(prefix, oldRel); val newRootRel = toRootRel(prefix, newRel); store.renameEntryPrefix(oldRootRel, newRootRel); FileOps.notifyMediaScanner(context, listOf(oldFile.absolutePath, newFile.absolutePath)) } }; sendJson(out, if (ok) 200 else 400, JSONObject().put("ok", ok).put("msg", msg))
            }
            "move", "copy" -> {
                val storage = if (useRoot) root else active
                val prefix = activePrefix(storage)
                val paths = jsonStringList("paths")
                val destDir = obj.optString("dest_dir")
                val safeDestRel = AccessPolicy.relativePath(storage, if (destDir.isBlank()) storage else File(storage, destDir))
                if (safeDestRel == null || paths.any { AccessPolicy.isInternalPath(it) } || AccessPolicy.isInternalPath(destDir) ||
                    isBlockedHidden(toRootRel(prefix, safeDestRel))
                ) {
                    sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path"))
                    return
                }
                val safePaths = paths.map { p -> AccessPolicy.relativePath(storage, File(storage, p)) }
                if (safePaths.any { it.isNullOrBlank() || isBlockedHidden(toRootRel(prefix, it)) }) {
                    sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path"))
                    return
                }
                if (useRoot) {
                    val isMedia: (String) -> Boolean = { p -> val ext = File(p).extension.lowercase(Locale.ROOT).let { e -> if (e.isEmpty()) "" else ".$e" }; ext in SecurityManager.IMAGE_EXTS || ext in SecurityManager.VIDEO_EXTS }
                    val destInActive = AccessPolicy.relativePath(active, if (destDir.isBlank()) root else File(root, destDir)) != null
                    val allInActive = destInActive && paths.all { p -> AccessPolicy.relativePath(active, File(root, p)) != null }
                    val allMedia = paths.all(isMedia)
                    if (!allInActive && !allMedia) {
                        sendJson(out, 403, JSONObject().put("ok", false).put("msg", "Forbidden path outside active folder")); return
                    }
                }
                val res = FileOps.moveOrCopyItems(storage, paths, destDir, op == "copy"); if (op == "move") { res.done.forEach { (o, n) -> store.renameEntryPrefix(toRootRel(prefix, o), toRootRel(prefix, n)) } }; if (res.done.isNotEmpty()) { val destPaths = res.done.map { File(storage, it.second).absolutePath }; val srcPaths = if (op == "move") res.done.map { File(storage, it.first).absolutePath } else emptyList(); FileOps.notifyMediaScannerAndWait(context, destPaths + srcPaths) }
                mediaLibrary.invalidateCache(); FileOps.invalidateRecentCache(); invalidateDirListCache(); val code = when { res.failed.isEmpty() -> 200; res.done.isEmpty() -> 400; else -> 207 }; val failedArr = JSONArray(); for ((p, err) in res.failed) { failedArr.put(JSONObject().put("path", p).put("error", err)) }; sendJson(out, code, JSONObject().put("ok", res.failed.isEmpty()).put("done", JSONArray(res.done.map { it.first })).put("failed", failedArr))
            }
            "mkdir" -> {
                val dir = obj.optString("dir")
                val name = obj.optString("name")
                val cleanName = File(name.replace("\u0000", "").trim()).name
                val safeDirRel = AccessPolicy.relativePath(active, if (dir.isBlank()) active else File(active, dir))
                if (safeDirRel == null || AccessPolicy.isInternalPath(dir) || AccessPolicy.isInternalPath(name) ||
                    isBlockedHidden(toRootRel(activePrefix(active), safeDirRel)) || (!showHidden && cleanName.startsWith("."))
                ) {
                    sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path"))
                    return
                }
                val (ok, msg) = FileOps.createFolder(active, dir, name, showHidden = showHidden)
                if (ok) { FileOps.invalidateRecentCache(); invalidateDirListCache() }
                sendJson(out, if (ok) 200 else 400, JSONObject().put("ok", ok).put("msg", msg))
            }
            "delete" -> {
                val rawPaths = jsonStringList("paths")
                if (rawPaths.any { AccessPolicy.isInternalPath(it) }) { sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path")); return }
                val rootPaths = if (useRoot) {
                    val isMedia: (String) -> Boolean = { p -> val ext = File(p).extension.lowercase(Locale.ROOT).let { e -> if (e.isEmpty()) "" else ".$e" }; ext in SecurityManager.IMAGE_EXTS || ext in SecurityManager.VIDEO_EXTS }
                    val resolved = rawPaths.map { p -> AccessPolicy.relativePath(root, File(root, p)) }
                    if (resolved.any { it.isNullOrBlank() || AccessPolicy.isInternalPath(it) || isBlockedHidden(it) }) {
                        sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path")); return
                    }
                    val safeList = resolved.filterNotNull()
                    if (safeList.any { p -> AccessPolicy.relativePath(active, File(root, p)) == null && !isMedia(p) }) {
                        sendJson(out, 403, JSONObject().put("ok", false).put("msg", "Forbidden path outside active folder")); return
                    }
                    safeList
                } else {
                    val prefix = activePrefix(active)
                    val resolved = rawPaths.mapNotNull { rel ->
                        val safeRel = AccessPolicy.relativePath(active, File(active, rel))
                        if (safeRel.isNullOrBlank()) null else toRootRel(prefix, safeRel)
                    }
                    if (resolved.any { AccessPolicy.isInternalPath(it) || isBlockedHidden(it) }) {
                        sendJson(out, 400, JSONObject().put("ok", false).put("msg", "Protected path")); return
                    }
                    resolved
                }
                val moved = FileOps.moveToTrash(root, rootPaths)
                if (moved.isNotEmpty()) FileOps.notifyMediaScannerAndWait(context, moved.map { File(root, it).absolutePath })
                mediaLibrary.invalidateCache(); FileOps.invalidateRecentCache(); invalidateDirListCache()
                sendJson(out, if (moved.isNotEmpty()) 200 else 400, JSONObject().put("ok", moved.isNotEmpty()).put("moved", JSONArray(moved)))
            }
            "restore" -> {
                val restored = FileOps.restoreFromTrash(root, jsonStringList("ids"))
                if (restored.isNotEmpty()) FileOps.notifyMediaScanner(context, restored.map { File(root, it).absolutePath })
                mediaLibrary.invalidateCache(); FileOps.invalidateRecentCache(); invalidateDirListCache()
                sendJson(out, if (restored.isNotEmpty()) 200 else 400, JSONObject().put("ok", restored.isNotEmpty()))
            }
            "purge" -> {
                val cnt = FileOps.purgeFromTrash(root, jsonStringList("ids"))
                sendJson(out, 200, JSONObject().put("ok", true).put("purged", cnt))
            }
            "empty_trash" -> {
                val cnt = FileOps.emptyTrash(root)
                sendJson(out, 200, JSONObject().put("ok", true).put("purged", cnt))
            }
            "fav" -> {
                val relActive = obj.optString("rel_path").trim('/')
                val safeRel = AccessPolicy.relativePath(active, File(active, relActive))
                val rootRel = if (safeRel.isNullOrBlank()) "" else toRootRel(activePrefix(active), safeRel)
                if (relActive.isEmpty() || safeRel.isNullOrBlank() || AccessPolicy.isInternalPath(rootRel) || isBlockedHidden(rootRel)) {
                    sendJson(out, 400, JSONObject().put("ok", false)); return
                }
                val list = store.favorites.toMutableList()
                if (rootRel in list) list.remove(rootRel) else list.add(rootRel)
                store.favorites = list
                FileOps.invalidateRecentCache(); invalidateDirListCache()
                sendJson(out, 200, JSONObject().put("ok", true))
            }
            "hide" -> {
                val relActive = obj.optString("rel_path").trim('/')
                val safeRel = AccessPolicy.relativePath(active, File(active, relActive))
                val rootRel = if (safeRel.isNullOrBlank()) "" else toRootRel(activePrefix(active), safeRel)
                if (relActive.isEmpty() || safeRel.isNullOrBlank() || AccessPolicy.isInternalPath(rootRel) || isBlockedHidden(rootRel)) {
                    sendJson(out, 400, JSONObject().put("ok", false)); return
                }
                val list = store.hiddenItems.toMutableList()
                val legacyName = File(active, relActive).name; val legacyHit = list.contains(relActive) || list.contains(legacyName); if (rootRel in list || legacyHit) { list.remove(rootRel); list.remove(relActive); list.remove(legacyName) } else { list.add(rootRel) }
                store.hiddenItems = list
                FileOps.invalidateRecentCache(); invalidateDirListCache()
                sendJson(out, 200, JSONObject().put("ok", true))
            }
            "show_hidden", "toggle_hidden" -> {
                store.showHidden = !store.showHidden
                sendJson(out, 200, JSONObject().put("ok", true).put("show_hidden", store.showHidden))
            }
            "hide_album", "toggle_album" -> {
                val alb = obj.optString("album").trim()
                val list = store.hiddenAlbums.toMutableList()
                if (alb in list) list.remove(alb) else if (alb.isNotEmpty()) list.add(alb)
                store.hiddenAlbums = list
                sendJson(out, 200, JSONObject().put("ok", true))
            }
            else -> sendJson(out, 400, JSONObject().put("error", "Unknown op"))
        }
    }

    private fun handleUpload(ins: InputStream, out: OutputStream, query: Map<String, List<String>>, headers: Map<String, String>) {
        val rawName = query["name"]?.firstOrNull()
            ?: headers["x-file-name"]?.let { urlDecode(it) }
            ?: ""
        val filename = File(rawName.replace("\u0000", "").trim()).name
        if (filename.isEmpty() || filename in setOf(".", "..") || FileOps.isInternalHidden(filename)) {
            sendText(out, 400, "Bad Request", "Invalid filename")
            return
        }
        if (!store.showHidden && filename.startsWith(".")) {
            sendText(out, 403, "Forbidden", "Hidden filename requires Show Hidden")
            return
        }
        val storage = activeStorage()
        val rawRelDir = (query["dir"]?.firstOrNull() ?: "").replace("\u0000", "").replace("\\", "/").trim('/')
        val relSegs = if (rawRelDir.isEmpty()) emptyList() else rawRelDir.split('/').filter { it.isNotEmpty() }
        if (relSegs.any { it == "." || it == ".." || it.startsWith(".") } || AccessPolicy.isInternalPath(rawRelDir)) {
            sendText(out, 403, "Forbidden", "Forbidden target directory")
            return
        }
        val relDir = relSegs.joinToString("/")
        val rootRelDir = if (relDir.isEmpty()) activePrefix(storage) else toRootRel(activePrefix(storage), relDir)
        if (AccessPolicy.isInternalPath(rootRelDir) || (!store.showHidden && rootRelDir.isNotEmpty() && AccessPolicy.isHiddenPath(rootRelDir, store.hiddenItems.toSet()))) {
            sendText(out, 403, "Forbidden", "Forbidden target directory")
            return
        }
        var targetDir = if (relDir.isEmpty()) storage else File(storage, relDir)
        if (!SecurityManager.isWithinStorage(storage, targetDir)) {
            sendText(out, 403, "Forbidden", "Forbidden target directory")
            return
        }
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        if (!SecurityManager.isWithinStorage(storage, targetDir) || !targetDir.isDirectory) {
            sendText(out, 403, "Forbidden", "Forbidden target directory")
            return
        }
        if (targetDir.canonicalPath == store.getRootStorageDir().canonicalPath && !targetDir.canWrite()) {
            val dl = File(store.getRootStorageDir(), "Download")
            if (dl.isDirectory) targetDir = dl
        }

        val length = headers["content-length"]?.toLongOrNull() ?: -1L
        if (length < 0L) {
            sendText(out, 411, "Length Required", "Content-Length required")
            return
        }
        if (length > MAX_UPLOAD_BYTES) {
            sendText(out, 413, "Payload Too Large", "File too large")
            return
        }
        if (targetDir.usableSpace < length + 64L * 1024 * 1024) { sendText(out, 507, "Insufficient Storage", "Not enough free space"); return }
        val expectedSha = (headers["x-content-sha256"] ?: headers["x-airshare-sha256"])?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (expectedSha.isNotEmpty() && !SecurityManager.isValidSha256Hex(expectedSha)) {
            sendText(out, 400, "Bad Request", "Invalid X-Content-SHA256")
            return
        }

        val transferId = "up_${Thread.currentThread().id}_${SecurityManager.randomHex(4)}"
        val tmpFile = File(targetDir, ".airshare_${Thread.currentThread().id}_${SecurityManager.randomHex(4)}.part")
        val md = MessageDigest.getInstance("SHA-256")
        try {
            var remaining = length
            var received = 0L
            var lastProg = 0L
            val buf = ByteArray(STREAM_BUF)
            FileOutputStream(tmpFile).use { fos ->
                while (remaining > 0L) {
                    val toRead = minOf(remaining, buf.size.toLong()).toInt()
                    val r = ins.read(buf, 0, toRead)
                    if (r <= 0) break
                    fos.write(buf, 0, r)
                    md.update(buf, 0, r)
                    remaining -= r
                    received += r
                    val now = System.currentTimeMillis()
                    if (now - lastProg >= 150L || remaining == 0L) {
                        lastProg = now
                        touchActivity()
                        AppState.updateTransferProgress(filename, received, length, "upload", transferId)
                    }
                }
            }
            if (remaining != 0L) {
                tmpFile.delete()
                sendText(out, 400, "Bad Request", "Incomplete upload")
                return
            }
            val actualSha = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha.isNotEmpty() && !SecurityManager.constantTimeEquals(actualSha, expectedSha)) {
                tmpFile.delete()
                sendText(out, 422, "Unprocessable Entity", "SHA-256 mismatch")
                return
            }
            val dest = SecurityManager.reserveUniqueFile(targetDir, filename)
            try {
                java.nio.file.Files.move(
                    tmpFile.toPath(),
                    dest.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                tmpFile.copyTo(dest, overwrite = true)
                tmpFile.delete()
            }
            FileOps.notifyMediaScanner(context, listOf(dest.absolutePath))
            mediaLibrary.invalidateCache(); FileOps.invalidateRecentCache(); invalidateDirListCache()
            val lbl = AppI18n.tr(context, "uploaded", store.language)
            AppState.recordTransfer("${dest.name} ($lbl • ${SettingsStore.formatSize(received)})", "upload", transferId)
            onTransferCompleted()
            sendText(out, 200, "OK", "OK", extraHeaders = mapOf("X-Verified-SHA256" to actualSha))
        } catch (e: Exception) {
            AppLog.w("HttpServer", "upload failed", e)
            tmpFile.delete()
            sendText(out, 500, "Internal Server Error", "Upload error")
        } finally {
            AppState.finishTransfer(transferId)
        }
    }

    private fun streamFile(
        out: OutputStream,
        root: File,
        file: File,
        headers: Map<String, String>,
        asAttachment: Boolean,
        isThumb: Boolean,
        mediaId: Long,
        headOnly: Boolean,
        showHidden: Boolean = false,
        mediaOnly: Boolean = false,
    ) {
        if (!file.isFile || !AccessPolicy.canRead(root, file, store.hiddenItems.toSet(), showHidden, mediaOnly, store.getRootStorageDir())) {
            sendText(out, 404, "Not Found", "File not found")
            return
        }
      if (isThumb) {
         when (val res = mediaLibrary.getOrCreateThumbnailResult(file, mediaId)) {
             is ThumbResult.Ok -> {
                writeHeaders(out, 200, "OK", "image/webp", res.bytes.size.toLong(), mapOf("Cache-Control" to "private, max-age=3600"))
                if (!headOnly) out.write(res.bytes)
                out.flush()
             }
             ThumbResult.Busy -> {
                 writeHeaders(out, 503, "Service Unavailable", "text/plain; charset=utf-8", 0L, mapOf("Retry-After" to "1", "Cache-Control" to "no-store"))
                 out.flush()
             }
             ThumbResult.NotFound -> {
                 writeHeaders(out, 404, "Not Found", "text/plain; charset=utf-8", 0L, mapOf("Cache-Control" to "no-store"))
                 out.flush()
             }
         }
         return
      }

        val size = file.length()
        val ext = file.extension.lowercase(Locale.ROOT)
        val mime = when (ext) { "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"; "avi" -> "video/x-msvideo"; "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "ogg" -> "audio/ogg"; "wav" -> "audio/wav"; "flac" -> "audio/flac"; "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream" }
        val sandboxed = ".$ext" in SecurityManager.SANDBOX_EXTS
        val forceAttach = asAttachment || sandboxed

        val extra = LinkedHashMap<String, String>()
        extra["Accept-Ranges"] = "bytes"
        extra["Cache-Control"] = "no-store"
        if (sandboxed) extra["Content-Security-Policy"] = "sandbox"
        if (forceAttach) extra["Content-Disposition"] = SecurityManager.makeContentDisposition(file.name, "attachment")

        var start = 0L
        var end = (size - 1L).coerceAtLeast(0L)
        val rangeHdr = headers["range"]
        var isPartial = false
        if (!rangeHdr.isNullOrBlank() && rangeHdr.startsWith("bytes=") && size > 0L) {
            val spec = rangeHdr.removePrefix("bytes=").substringBefore(",").trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val sStr = spec.substring(0, dash).trim()
                val eStr = spec.substring(dash + 1).trim()
                if (sStr.isEmpty()) {
                    val suf = eStr.toLongOrNull() ?: 0L
                    if (suf > 0L) {
                        start = (size - suf).coerceAtLeast(0L)
                        end = size - 1L
                        isPartial = true
                    }
                } else {
                    val sVal = sStr.toLongOrNull()
                    val isMediaStream = mime.startsWith("video/") || mime.startsWith("audio/")
                    val eVal = if (eStr.isEmpty()) { if (isMediaStream) minOf(size - 1L, (sVal ?: 0L) + 16L * 1024L * 1024L - 1L) else size - 1L } else eStr.toLongOrNull()
                    if (sVal == null || eVal == null || sVal < 0L || sVal >= size || eVal < sVal) {
                        writeHeaders(out, 416, "Range Not Satisfiable", "text/plain", 0L, mapOf("Content-Range" to "bytes */$size"))
                        out.flush()
                        return
                    }
                    start = sVal
                    end = eVal.coerceAtMost(size - 1L)
                    isPartial = true
                }
            }
        }

        val contentLen = if (size == 0L) 0L else (end - start + 1L)
        if (isPartial) {
            extra["Content-Range"] = "bytes $start-$end/$size"
            writeHeaders(out, 206, "Partial Content", mime, contentLen, extra)
        } else {
            writeHeaders(out, 200, "OK", mime, contentLen, extra)
        }
        out.flush()
        if (headOnly || contentLen == 0L) return

        val transferId = if (forceAttach) "dl_${Thread.currentThread().id}_${SecurityManager.randomHex(4)}" else null
        val buf = ByteArray(STREAM_BUF)
        var left = contentLen
        var done = start
        var lastProg = 0L; var firstChunk = true
        try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                while (left > 0L) {
                    val r = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (r <= 0) break
                    out.write(buf, 0, r); if (firstChunk) { out.flush(); firstChunk = false }
                    left -= r
                    done += r
                    val now = System.currentTimeMillis()
                    if (now - lastProg >= 150L || left == 0L) {
                        lastProg = now
                        touchActivity()
                        if (transferId != null) {
                            AppState.updateTransferProgress(file.name, done, size, "download", transferId)
                        }
                    }
                }
            }
            out.flush()
            if (transferId != null && start == 0L && left == 0L) {
                val lbl = AppI18n.tr(context, "downloaded", store.language)
                AppState.recordTransfer("${file.name} ($lbl • ${SettingsStore.formatSize(size)})", "download", transferId)
                onTransferCompleted()
            }
        } finally {
            if (transferId != null) AppState.finishTransfer(transferId)
        }
    }

    private fun handleApiZipList(out: OutputStream, rel: String, inner: String, showHidden: Boolean, lang: String) {
        val storage = activeStorage()
        val zf = File(storage, rel)
        if (!zf.isFile || !ZipBrowser.isZipName(zf.name) || !AccessPolicy.canRead(storage, zf, store.hiddenItems.toSet(), showHidden, false, store.getRootStorageDir())) {
            sendJson(out, 404, JSONObject().put("error", "Archive not found"))
            return
        }
        try {
            val items = ZipBrowser.listEntries(zf, inner)
            val arr = JSONArray()
            for (it in items) {
                arr.put(
                    JSONObject()
                        .put("name", it.name)
                        .put("entry_path", it.entryPath)
                        .put("is_dir", it.isDir)
                        .put("size", it.size)
                        .put("size_str", if (it.isDir) AppI18n.tr(context, "web_folder", lang) else SettingsStore.formatSize(it.size))
                        .put("kind", it.kind),
                )
            }
            sendJson(
                out,
                200,
                JSONObject()
                    .put("ok", true)
                    .put("zip", rel)
                    .put("inner", ZipBrowser.sanitizeEntryPath(inner) ?: "")
                    .put("items", arr),
            )
        } catch (e: OutOfMemoryError) {
            AppLog.w("HttpServer", "zip list OOM", e)
            sendJson(out, 413, JSONObject().put("error", "Archive too large"))
        } catch (e: Exception) {
            AppLog.w("HttpServer", "zip list failed", e)
            sendJson(out, 400, JSONObject().put("error", "Invalid ZIP archive"))
        }
    }

    private fun handleApiZipEntry(out: OutputStream, rel: String, rawEntry: String, asAttachment: Boolean, headOnly: Boolean, showHidden: Boolean) {
        val storage = activeStorage()
        val zf = File(storage, rel)
        if (!zf.isFile || !ZipBrowser.isZipName(zf.name) || !AccessPolicy.canRead(storage, zf, store.hiddenItems.toSet(), showHidden, false, store.getRootStorageDir())) {
            sendText(out, 404, "Not Found", "Archive not found")
            return
        }
        val cleanEntry = ZipBrowser.sanitizeEntryPath(rawEntry)
        if (cleanEntry == null) {
            sendText(out, 400, "Bad Request", "Invalid entry path")
            return
        }
        var headersSent = false
        val maxZipEntryBytes = 2L * 1024L * 1024L * 1024L
        try {
            java.util.zip.ZipFile(zf).use { zip ->
                val ze = zip.getEntry(cleanEntry) ?: run {
                    val enum = zip.entries()
                    var scanned = 0
                    var match: java.util.zip.ZipEntry? = null
                    while (enum.hasMoreElements() && scanned < ZipBrowser.MAX_ENTRIES) {
                        val e = enum.nextElement()
                        scanned++
                        if (!e.isDirectory && ZipBrowser.sanitizeEntryPath(e.name) == cleanEntry) {
                            match = e
                            break
                        }
                    }
                    match
                }
                if (ze == null || ze.isDirectory) {
                    sendText(out, 404, "Not Found", "Entry not found")
                    return
                }
                val entryName = cleanEntry.substringAfterLast('/')
                val ext = entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val mime = when (ext) {
                    "mp4", "m4v" -> "video/mp4"
                    "webm" -> "video/webm"
                    "mkv" -> "video/x-matroska"
                    "mov" -> "video/quicktime"
                    "mp3" -> "audio/mpeg"
                    "m4a" -> "audio/mp4"
                    "ogg" -> "audio/ogg"
                    "wav" -> "audio/wav"
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "gif" -> "image/gif"
                    "pdf" -> "application/pdf"
                    "txt", "md", "log", "csv", "json", "kt", "java", "js", "ts", "py", "css", "yml", "yaml" -> "text/plain; charset=utf-8"
                    else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                }
                val sandboxed = ".$ext" in SecurityManager.SANDBOX_EXTS
                val forceAttach = asAttachment || sandboxed
                val extra = LinkedHashMap<String, String>()
                extra["Cache-Control"] = "no-store"
                extra["Accept-Ranges"] = "none"
                if (sandboxed) extra["Content-Security-Policy"] = "sandbox"
                if (forceAttach) extra["Content-Disposition"] = SecurityManager.makeContentDisposition(entryName, "attachment")
                val knownSize = ze.size
                if (knownSize > maxZipEntryBytes) {
                    sendText(out, 413, "Payload Too Large", "Archive entry too large")
                    return
                }
                if (knownSize >= 0L) {
                    writeHeaders(out, 200, "OK", mime, knownSize, extra)
                    headersSent = true
                    out.flush()
                    if (headOnly || knownSize == 0L) return
                    val buf = ByteArray(STREAM_BUF)
                    var written = 0L
                    zip.getInputStream(ze).use { zis ->
                        while (written < knownSize) {
                            val r = zis.read(buf)
                            if (r <= 0) break
                            val allowed = minOf(r.toLong(), knownSize - written).toInt()
                            out.write(buf, 0, allowed)
                            written += allowed
                        }
                    }
                    out.flush()
                } else {
                    val sb = StringBuilder()
                        .append("HTTP/1.1 200 OK\r\nContent-Type: ").append(mime).append("\r\n")
                        .append("X-Content-Type-Options: nosniff\r\nX-Frame-Options: SAMEORIGIN\r\nReferrer-Policy: no-referrer\r\n")
                    for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
                    sb.append("Connection: close\r\n\r\n")
                    out.write(sb.toString().toByteArray(Charsets.UTF_8))
                    headersSent = true
                    out.flush()
                    if (headOnly) return
                    val buf = ByteArray(STREAM_BUF)
                    var written = 0L
                    zip.getInputStream(ze).use { zis ->
                        while (written < maxZipEntryBytes) {
                            val r = zis.read(buf)
                            if (r <= 0) break
                            val allowed = minOf(r.toLong(), maxZipEntryBytes - written).toInt()
                            out.write(buf, 0, allowed)
                            written += allowed
                        }
                    }
                    out.flush()
                }
            }
        } catch (e: OutOfMemoryError) {
            AppLog.w("HttpServer", "zip entry OOM", e)
            if (!headersSent) {
                try { sendText(out, 413, "Payload Too Large", "Archive too large") } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            AppLog.w("HttpServer", "zip entry stream failed", e)
            if (!headersSent) {
                try { sendText(out, 500, "Internal Server Error", "Archive read failed") } catch (_: Exception) {}
            }
        }
    }

    private fun streamFolderZip(out: OutputStream, folder: File, showHidden: Boolean = false) {
        val storage = activeStorage()
        val hidden = store.hiddenItems.toSet(); val rootStorage = store.getRootStorageDir()
        if (!SecurityManager.isWithinStorage(storage, folder) || !folder.isDirectory) {
            sendText(out, 404, "Not Found", "Directory not found")
            return
        }
        val entries = mutableListOf<Pair<File, String>>()
        val visitedDirs = HashSet<String>()
        val parentAbs = folder.parentFile?.absolutePath ?: storage.absolutePath
        var accBytes = 0L
        val maxFiles = 15_000
        for (f in folder.walkTopDown().onEnter { d ->
            if (try { java.nio.file.Files.isSymbolicLink(d.toPath()) } catch (_: Exception) { true }) return@onEnter false
            val canon = try { d.canonicalPath } catch (_: Exception) { return@onEnter false }
            if (!visitedDirs.add(canon)) return@onEnter false
            val r = AccessPolicy.relativePath(rootStorage, d) ?: d.name
            !AccessPolicy.isInternalPath(r) && (showHidden || (!AccessPolicy.isDotPath(r) && !AccessPolicy.isHiddenPath(r, hidden)))
        }) {
            if (f.isFile && !FileOps.isInternalHidden(f.name) && !(try { java.nio.file.Files.isSymbolicLink(f.toPath()) } catch (_: Exception) { true }) && SecurityManager.isWithinStorage(storage, f) && AccessPolicy.canRead(storage, f, hidden, showHidden, false, rootStorage)) {
                accBytes += f.length()
                if (accBytes >= 0xFFFF_FFFFL || entries.size >= maxFiles) {
                    sendJson(out, 413, JSONObject().put("error", AppI18n.tr(context, "web_zip_too_big", store.language)))
                    return
                }
                val arc = f.absolutePath.removePrefix(parentAbs).trimStart(File.separatorChar).replace("\\", "/")
                entries.add(f to arc)
            }
        }
        streamZipEntries(out, "${folder.name.ifBlank { "archive" }}.zip", entries)
    }

    private fun streamSelectedZip(out: OutputStream, relPaths: List<String>, showHidden: Boolean = false, useRoot: Boolean = false) {
        val rootStorage = store.getRootStorageDir()
        val storage = if (useRoot) rootStorage else activeStorage()
        val hidden = store.hiddenItems.toSet()
        val entries = mutableListOf<Pair<File, String>>()
        val seen = HashSet<String>()
        val rootAbs = storage.absolutePath
        var accBytes = 0L
        val maxFiles = 15_000
        for (raw in relPaths) {
            val clean = raw.replace("\u0000", "").replace("\\", "/").trimStart('/')
            if (clean.isEmpty()) continue
            val cand = File(storage, clean)
            if (!SecurityManager.isWithinStorage(storage, cand) || !cand.exists()) continue
            if (try { java.nio.file.Files.isSymbolicLink(cand.toPath()) } catch (_: Exception) { true }) continue
            if (cand.isFile && !FileOps.isInternalHidden(cand.name) && AccessPolicy.canRead(storage, cand, hidden, showHidden, useRoot, rootStorage)) {
                val arc = cand.absolutePath.removePrefix(rootAbs).trimStart(File.separatorChar).replace("\\", "/")
                if (seen.add(arc)) {
                    accBytes += cand.length()
                    if (accBytes >= 0xFFFF_FFFFL || entries.size >= maxFiles) {
                        sendJson(out, 413, JSONObject().put("error", AppI18n.tr(context, "web_zip_too_big", store.language)))
                        return
                    }
                    entries.add(cand to arc)
                }
            } else if (!useRoot && cand.isDirectory) {
                val visitedDirs = HashSet<String>()
                for (f in cand.walkTopDown().onEnter { d ->
                    if (try { java.nio.file.Files.isSymbolicLink(d.toPath()) } catch (_: Exception) { true }) return@onEnter false
                    val canon = try { d.canonicalPath } catch (_: Exception) { return@onEnter false }
                    if (!visitedDirs.add(canon)) return@onEnter false
                    val r = AccessPolicy.relativePath(rootStorage, d) ?: d.name
                    !AccessPolicy.isInternalPath(r) && (showHidden || (!AccessPolicy.isDotPath(r) && !AccessPolicy.isHiddenPath(r, hidden)))
                }) {
                    if (f.isFile && !FileOps.isInternalHidden(f.name) && !(try { java.nio.file.Files.isSymbolicLink(f.toPath()) } catch (_: Exception) { true }) && SecurityManager.isWithinStorage(storage, f) && AccessPolicy.canRead(storage, f, hidden, showHidden, false, rootStorage)) {
                        val arc = f.absolutePath.removePrefix(rootAbs).trimStart(File.separatorChar).replace("\\", "/")
                        if (seen.add(arc)) {
                            accBytes += f.length()
                            if (accBytes >= 0xFFFF_FFFFL || entries.size >= maxFiles) {
                                sendJson(out, 413, JSONObject().put("error", AppI18n.tr(context, "web_zip_too_big", store.language)))
                                return
                            }
                            entries.add(f to arc)
                        }
                    }
                }
            }
        }
        if (entries.isEmpty()) {
            sendText(out, 404, "Not Found", "No valid files selected")
            return
        }
        streamZipEntries(out, "selected_files.zip", entries)
    }

    private fun streamZipEntries(out: OutputStream, zipName: String, entries: List<Pair<File, String>>) {
        val total = entries.sumOf { it.first.length() }
        if (total >= 0xFFFF_FFFFL) {
            sendJson(out, 413, JSONObject().put("error", AppI18n.tr(context, "web_zip_too_big", store.language)))
            return
        }
        val head = StringBuilder()
            .append("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\n")
            .append("Content-Disposition: ").append(SecurityManager.makeContentDisposition(zipName)).append("\r\n")
            .append("X-Content-Type-Options: nosniff\r\nX-Frame-Options: SAMEORIGIN\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.UTF_8))
        out.flush()

        val transferId = "zip_${Thread.currentThread().id}_${SecurityManager.randomHex(4)}"
        val guarded = GuardedOutputStream(out)
        val buf = ByteArray(STREAM_BUF)
        var done = 0L
        var lastProg = 0L
        try {
            ZipOutputStream(guarded).use { zos ->
                zos.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
                for ((file, arcName) in entries) {
                    if (guarded.clientGone) break
                    try {
                        FileInputStream(file).use { fis ->
                            zos.putNextEntry(ZipEntry(arcName))
                            while (true) {
                                val r = try { fis.read(buf) } catch (e: java.io.IOException) {
                                    AppLog.w("Zip", "read failed ext=${file.extension}", e); -1
                                }
                                if (r <= 0) break
                                zos.write(buf, 0, r)
                                done += r
                                val now = System.currentTimeMillis()
                                if (now - lastProg >= 200L) {
                                    lastProg = now
                                    touchActivity()
                                    AppState.updateTransferProgress(zipName, done, total, "download", transferId)
                                }
                            }
                            zos.closeEntry()
                        }
                    } catch (e: ClientGoneException) { throw e } catch (e: java.io.IOException) {
                        AppLog.w("Zip", "skip entry ext=${file.extension}", e); try { zos.closeEntry() } catch (e: Exception) { AppLog.w("HttpServer", "cleanup", e) }
                    }
                }
            }
            val lbl = AppI18n.tr(context, "downloaded", store.language)
            AppState.recordTransfer("$zipName ($lbl • ${SettingsStore.formatSize(done)})", "download", transferId)
            onTransferCompleted()
        } catch (e: ClientGoneException) {
            AppLog.w("Zip", "client disconnected after $done bytes", e)
        } finally {
            AppState.finishTransfer(transferId)
        }
    }

    private fun serveAsset(out: OutputStream, rel: String) {
        if (rel.contains("..") || rel.contains("\\") || rel.contains("\u0000") || rel.startsWith("/")) { sendText(out, 404, "Not Found", "Not Found"); return }
        val clean = rel
        val ctype = when {
            clean.endsWith(".css") -> "text/css; charset=utf-8"
            clean.endsWith(".js") -> "application/javascript; charset=utf-8"
            clean.endsWith(".json") -> "application/json; charset=utf-8"
            clean.endsWith(".html") -> "text/html; charset=utf-8"
            clean.endsWith(".png") -> "image/png"
            else -> "application/octet-stream"
        }
        try {
            val bytes = context.assets.open("web/$clean").use { it.readBytes() }
            writeHeaders(out, 200, "OK", ctype, bytes.size.toLong(), mapOf("Cache-Control" to "private, max-age=3600"))
            out.write(bytes)
            out.flush()
        } catch (e: Exception) {
            AppLog.w("HttpServer", "asset not found: $clean", e)
            sendText(out, 404, "Not Found", "Asset not found")
        }
    }

    private fun serveHtmlAsset(out: OutputStream, code: Int, assetPath: String, lang: String, extraHeaders: Map<String, String> = emptyMap()) {
        try {
            val raw = context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val i18nJson = AppI18n.rawJson(context, lang)
            val theme = when (store.themeMode) {
                "light" -> "light"
                "system" -> if ((context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) "dark" else "light"
                else -> "dark"
            }
            val cspNonce = SecurityManager.randomHex(16)
            val rendered = raw
                .replace("__INIT_LANG__", lang)
                .replace("__INIT_THEME__", theme)
                .replace("__INIT_I18N__", i18nJson)
                .replace("__CSP_NONCE__", cspNonce)
            val bytes = rendered.toByteArray(Charsets.UTF_8)
            val respHeaders = mutableMapOf(
                "Cache-Control" to "no-store",
                "Content-Security-Policy" to "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; style-src 'self' 'unsafe-inline'; script-src 'self' 'nonce-$cspNonce'; frame-ancestors 'self'",
            )
            respHeaders.putAll(extraHeaders)
            writeHeaders(out, code, if (code == 200) "OK" else "Error", "text/html; charset=utf-8", bytes.size.toLong(), respHeaders)
            out.write(bytes)
            out.flush()
        } catch (e: Exception) {
            AppLog.w("HttpServer", "UI asset failed: $assetPath", e)
            sendText(out, 500, "Error", "UI asset missing")
        }
    }

    private fun sendJson(out: OutputStream, code: Int, obj: JSONObject, extraHeaders: Map<String, String> = emptyMap()) {
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        val hdrs = LinkedHashMap<String, String>()
        hdrs["Cache-Control"] = "no-store"
        hdrs.putAll(extraHeaders)
        writeHeaders(out, code, if (code in 200..299) "OK" else "Error", "application/json; charset=utf-8", bytes.size.toLong(), hdrs)
        out.write(bytes)
        out.flush()
    }

    private fun sendText(out: OutputStream, code: Int, reason: String, text: String, extraHeaders: Map<String, String> = emptyMap()) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val hdrs = LinkedHashMap<String, String>()
        hdrs["Cache-Control"] = "no-store"
        hdrs.putAll(extraHeaders)
        writeHeaders(out, code, reason, "text/plain; charset=utf-8", bytes.size.toLong(), hdrs)
        out.write(bytes)
        out.flush()
    }

    private fun writeHeaders(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        contentLength: Long,
        extra: Map<String, String> = emptyMap(),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(" ").append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(contentLength).append("\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("X-Frame-Options: SAMEORIGIN\r\n")
        sb.append("Referrer-Policy: no-referrer\r\n")
        for ((k, v) in extra) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }
}
