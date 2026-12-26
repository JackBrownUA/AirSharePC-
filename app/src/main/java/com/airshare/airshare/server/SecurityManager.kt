package com.airshare.airshare.server

import java.io.File
import java.io.FileInputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class DeviceSession(
    val token: String,
    @Volatile var ip: String,
    val pwd: String,
    @Volatile var trusted: Boolean,
    val createdMs: Long,
    val deviceId: String = "",
)

data class AuthChallenge(
    val id: String,
    val ip: String,
    val device: String,
    val mode: String, // "biometric" or "pairs"
    val action: String = "login", // "login" or "role_select"
    val pairs: List<String>,
    val target: String,
    @Volatile var status: String = "pending", // pending, approved, denied, cancelled, expired
    @Volatile var trusted: Boolean = false,
    val createdMs: Long = System.currentTimeMillis(),
    val deviceId: String = "",
    val knownTrusted: Boolean = false,
)

data class FailureState(
    val count: Int,
    val blockedUntilMs: Long,
    val lockLevel: Int = 0,
    val lastFailMs: Long = 0L,
)

object SecurityManager {
    const val RATE_LIMIT_MAX_ATTEMPTS = 5
    const val SESSION_TTL_MS = 12 * 3600 * 1000L
    const val CHALLENGE_TTL_MS = 180_000L
    const val LOGIN_NONCE_TTL_MS = 60_000L
    val LOCK_DURATIONS_MS = longArrayOf(300_000L, 900_000L, 3_600_000L)
    const val GLOBAL_PIN_MAX_FAILS = 20
    const val GLOBAL_PIN_WINDOW_MS = 600_000L
    const val GLOBAL_PIN_BLOCK_MS = 300_000L
    const val AUTH_START_MIN_INTERVAL_MS = 10_000L
    const val AUTH_START_MAX_PER_MIN = 5
    const val MAX_PENDING_CHALLENGES = 8
    const val MAX_PENDING_PER_IP = 2
    private val DEV_ID_RE = Regex("^[0-9a-f]{32}$")
    fun isValidDeviceId(id: String?): Boolean = !id.isNullOrBlank() && DEV_ID_RE.matches(id)

    val SANDBOX_EXTS = setOf(".html", ".htm", ".svg", ".xhtml", ".js", ".mjs", ".xml")
    val IMAGE_EXTS = setOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".avif", ".heic")
    val VIDEO_EXTS = setOf(".mp4", ".mov", ".webm", ".mkv", ".avi", ".m4v", ".3gp")
    private val SHA_REGEX = Regex("^[0-9a-fA-F]{64}$")

    private val rng = SecureRandom()
    private val lock = Any()
    private var sessionSecret = randomHex(16)
    private data class LoginNonce(val ip: String, val createdMs: Long)
    private val sessions = LinkedHashMap<String, DeviceSession>()
    private val challenges = LinkedHashMap<String, AuthChallenge>()
    private val loginNonces = LinkedHashMap<String, LoginNonce>()
    private val failures = HashMap<String, FailureState>()
    private val disconnectedIps = HashSet<String>()
    private val disconnectedDeviceIds = HashSet<String>()
    private val ipBannedDeviceIds = HashMap<String, MutableSet<String>>()
    private val notifiedIps = HashSet<String>()
    private val hashCache: MutableMap<String, String> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 512
        }
    )
    private val inFlightHashes = ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<String>>()
    private val globalPinFails = ArrayDeque<Long>()
    private var globalPinBlockedUntilMs = 0L
    private val authStartHistory = HashMap<String, ArrayDeque<Long>>()
    private val rejectionHistory = HashMap<String, ArrayDeque<Long>>()

    fun randomHex(bytes: Int): String {
        val arr = ByteArray(bytes)
        rng.nextBytes(arr)
        return arr.joinToString("") { "%02x".format(it) }
    }

    fun isTempPartFile(name: String): Boolean =
        name.startsWith(".airshare_") && name.endsWith(".part")

    fun isValidSha256Hex(v: String?): Boolean =
        !v.isNullOrBlank() && SHA_REGEX.matches(v.trim())

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun isWithinStorage(root: File, candidate: File): Boolean {
        return try {
            val realRoot = root.canonicalPath
            val realCand = candidate.canonicalPath
            realCand == realRoot || realCand.startsWith(realRoot + File.separator)
        } catch (_: Exception) {
            false
        }
    }

    fun makeContentDisposition(filename: String, disposition: String = "attachment"): String {
        val clean = File(filename).name.replace("\"", "_").replace("\\", "_").replace(";", "_").replace("\r", "").replace("\n", "")
        val ascii = clean.filter { it.code in 32..126 }.trim().let {
            if (it.isEmpty() || it.startsWith(".")) {
                val dot = clean.lastIndexOf('.')
                val ext = if (dot >= 0) clean.substring(dot) else ""
                "download$ext"
            } else it
        }
        val utf8 = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        return "$disposition; filename=\"$ascii\"; filename*=UTF-8''$utf8"
    }

    fun truncateFileName(filename: String, maxBytes: Int = 200): String {
        val clean = File(filename).name.replace("\u0000", "").ifBlank { "file" }
        if (clean.toByteArray(Charsets.UTF_8).size <= maxBytes) return clean
        val dot = clean.lastIndexOf('.')
        val rawStem = if (dot > 0) clean.substring(0, dot) else clean
        val rawExt = if (dot > 0) clean.substring(dot) else ""
        val ext = if (rawExt.toByteArray(Charsets.UTF_8).size <= 32) rawExt else ""
        val stemBudget = (maxBytes - ext.toByteArray(Charsets.UTF_8).size).coerceAtLeast(16)
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < rawStem.length) {
            val cp = rawStem.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val bLen = ch.toByteArray(Charsets.UTF_8).size
            if (used + bLen > stemBudget) break
            sb.append(ch)
            used += bLen
            i += Character.charCount(cp)
        }
        return sb.toString().ifBlank { "file" } + ext
    }

    fun reserveUniqueFile(dir: File, filename: String): File {
        val safe = truncateFileName(filename, maxBytes = 200)
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        for (counter in 0..999) {
            val name = if (counter == 0) safe else "$stem ($counter)$ext"
            val cand = File(dir, name)
            if (cand.createNewFile()) return cand
        }
        throw java.io.IOException("Cannot reserve unique file name")
    }

    fun reserveUniqueDir(dir: File, dirname: String): File {
        val safe = truncateFileName(dirname, maxBytes = 200)
        for (counter in 0..999) {
            val name = if (counter == 0) safe else "$safe ($counter)"
            val cand = File(dir, name)
            if (cand.mkdir()) return cand
        }
        throw java.io.IOException("Cannot reserve unique directory name")
    }

    fun computeCachedSha256(file: File): String {
        val key = "${file.canonicalPath}:${file.lastModified()}:${file.length()}"
        hashCache[key]?.let { return it }
        val mine = java.util.concurrent.CompletableFuture<String>()
        val existing = inFlightHashes.putIfAbsent(key, mine)
        if (existing != null) {
            return try {
                existing.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause ?: e)
            }
        }
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1024 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val r = fis.read(buf)
                    if (r <= 0) break
                    md.update(buf, 0, r)
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            hashCache[key] = hex
            mine.complete(hex)
            hex
        } catch (t: Throwable) {
            mine.completeExceptionally(t)
            throw t
        } finally {
            inFlightHashes.remove(key, mine)
        }
    }

    fun resetAll() = synchronized(lock) {
        sessionSecret = randomHex(16)
        sessions.clear()
        challenges.clear()
        loginNonces.clear()
        failures.clear()
        disconnectedIps.clear()
        disconnectedDeviceIds.clear()
        ipBannedDeviceIds.clear()
        notifiedIps.clear()
        globalPinFails.clear()
        globalPinBlockedUntilMs = 0L
        authStartHistory.clear()
        rejectionHistory.clear()
    }
        private fun normalizeIp(ip: String): String = ip.substringAfterLast("•").trim()
    
    fun setIpDisconnected(ip: String, disconnected: Boolean) = synchronized(lock) {
        val clean = normalizeIp(ip)
        if (disconnected) {
            disconnectedIps.add(clean)
            notifiedIps.remove(clean)
            val linkedDevs = HashSet<String>()
            sessions.values.filter { it.ip == clean && isValidDeviceId(it.deviceId) }.forEach { linkedDevs.add(it.deviceId) }
            challenges.values.filter { it.ip == clean && isValidDeviceId(it.deviceId) }.forEach { linkedDevs.add(it.deviceId) }
            if (linkedDevs.isNotEmpty()) {
                disconnectedDeviceIds.addAll(linkedDevs)
                ipBannedDeviceIds.getOrPut(clean) { HashSet() }.addAll(linkedDevs)
            }
            sessions.entries.removeIf { it.value.ip == clean || (it.value.deviceId.isNotBlank() && it.value.deviceId in linkedDevs) }
        } else {
            disconnectedIps.remove(clean)
            ipBannedDeviceIds.remove(clean)?.let { disconnectedDeviceIds.removeAll(it) }
        }
    }

    fun isIpDisconnected(ip: String, deviceId: String = ""): Boolean = synchronized(lock) {
        val clean = normalizeIp(ip)
        clean in disconnectedIps || (isValidDeviceId(deviceId) && deviceId in disconnectedDeviceIds)
    }

    fun markIpNotified(ip: String): Boolean = synchronized(lock) { val clean = normalizeIp(ip); notifiedIps.add(clean) }

    fun setIpTrusted(ip: String, trusted: Boolean) = synchronized(lock) {
            val clean = normalizeIp(ip)
            sessions.values.filter { it.ip == clean }.forEach { it.trusted = trusted }
    }

    fun isIpTrusted(ip: String): Boolean = synchronized(lock) {
            val clean = normalizeIp(ip)
            sessions.values.any { it.ip == clean && it.trusted }
    }

    private fun failureKeys(ip: String, deviceId: String): List<String> =
        if (isValidDeviceId(deviceId)) listOf(ip, "dev:$deviceId") else listOf(ip)

    private fun checkKeyRateLimitLocked(key: String, now: Long): Pair<Boolean, Int> {
        val rec = failures[key] ?: return true to 0
        if (rec.blockedUntilMs > now) {
            val sec = ((rec.blockedUntilMs - now) / 1000L).toInt() + 1
            return false to sec
        }
        if (rec.lastFailMs > 0L && now - rec.lastFailMs > 86_400_000L) {
            failures.remove(key)
            return true to 0
        }
        if (rec.blockedUntilMs > 0L) {
            failures[key] = rec.copy(count = 0, blockedUntilMs = 0L)
        }
        return true to 0
    }

    fun checkRateLimit(ip: String, deviceId: String = ""): Pair<Boolean, Int> = synchronized(lock) {
        val now = System.currentTimeMillis()
        var maxSec = 0
        for (key in failureKeys(ip, deviceId)) {
            val (ok, sec) = checkKeyRateLimitLocked(key, now)
            if (!ok && sec > maxSec) maxSec = sec
        }
        if (maxSec > 0) false to maxSec else true to 0
    }

    private fun incrementFailureKeyLocked(key: String, now: Long): Pair<Int, Boolean> {
        val rawPrev = failures[key]
        val prev = if (rawPrev != null && rawPrev.lastFailMs > 0L && now - rawPrev.lastFailMs > 86_400_000L) null else rawPrev
        val level = prev?.lockLevel ?: 0
        val baseCount = if (prev != null && (prev.blockedUntilMs == 0L || prev.blockedUntilMs > now)) prev.count else 0
        val nextCount = baseCount + 1
        val locked = nextCount >= RATE_LIMIT_MAX_ATTEMPTS
        val blockedUntil = if (locked) now + LOCK_DURATIONS_MS[level.coerceAtMost(LOCK_DURATIONS_MS.lastIndex)] else 0L
        val nextLevel = if (locked) level + 1 else level
        failures[key] = FailureState(nextCount, blockedUntil, nextLevel, now)
        return nextCount to (blockedUntil > now)
    }

    fun registerAuthFailure(ip: String, deviceId: String = ""): Pair<Int, Boolean> = synchronized(lock) {
        val now = System.currentTimeMillis()
        var maxCount = 0
        var anyLocked = false
        for (key in failureKeys(ip, deviceId)) {
            val (c, l) = incrementFailureKeyLocked(key, now)
            if (c > maxCount) maxCount = c
            if (l) anyLocked = true
        }
        globalPinFails.addLast(now)
        while (globalPinFails.isNotEmpty() && now - globalPinFails.first() > GLOBAL_PIN_WINDOW_MS) {
            globalPinFails.removeFirst()
        }
        if (globalPinFails.size >= GLOBAL_PIN_MAX_FAILS) {
            globalPinBlockedUntilMs = now + GLOBAL_PIN_BLOCK_MS
            globalPinFails.clear()
        }
        maxCount to anyLocked
    }

    fun clearAuthFailures(ip: String, deviceId: String = "") = synchronized(lock) {
        for (key in failureKeys(ip, deviceId)) {
            failures.remove(key)
        }
    }

    fun createSessionToken(ip: String, pwd: String, trusted: Boolean, deviceId: String = ""): String = synchronized(lock) {
        val nonce = randomHex(16)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionSecret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val tok = mac.doFinal("$ip:$pwd:$nonce".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        if (sessions.size >= 256) {
            sessions.keys.firstOrNull()?.let { sessions.remove(it) }
        }
        sessions[tok] = DeviceSession(tok, ip, pwd, trusted, System.currentTimeMillis(), deviceId)
        tok
    }

    fun getSession(token: String?, ip: String, expectedPwd: String, deviceId: String = ""): DeviceSession? = synchronized(lock) {
        if (token.isNullOrBlank()) return null
        val s = sessions[token] ?: return null
        if (System.currentTimeMillis() - s.createdMs > SESSION_TTL_MS) {
            sessions.remove(token)
            return null
        }
        if (!constantTimeEquals(s.pwd, expectedPwd)) return null
        if (s.ip == ip) return s
        if (isValidDeviceId(deviceId) && s.deviceId.isNotBlank() && constantTimeEquals(s.deviceId, deviceId)) {
            val cleanIp = normalizeIp(ip)
            val sameSubnet = s.ip.count { it == '.' } == 3 &&
                cleanIp.count { it == '.' } == 3 &&
                s.ip.substringBeforeLast('.') == cleanIp.substringBeforeLast('.')
            if (sameSubnet && cleanIp !in disconnectedIps && deviceId !in disconnectedDeviceIds) {
                s.ip = cleanIp
                return s
            }
        }
        null
    }

    fun removeSession(token: String?) = synchronized(lock) { if (!token.isNullOrBlank()) sessions.remove(token) }
    fun removeSessionsForIp(ip: String) = synchronized(lock) { sessions.entries.removeIf { it.value.ip == ip } }
    fun removeAllSessions() = synchronized(lock) {
        sessionSecret = randomHex(16)
        sessions.clear()
        challenges.clear()
        loginNonces.clear()
    }

    fun getActiveSessionIps(): Set<String> = synchronized(lock) {
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { now - it.value.createdMs > SESSION_TTL_MS }
        sessions.values.map { it.ip }.toSet()
    }

    fun getDisconnectedIps(): Set<String> = synchronized(lock) {
        disconnectedIps.toSet()
    }

    fun cleanupExpired() = synchronized(lock) { val now = System.currentTimeMillis(); sessions.entries.removeIf { now - it.value.createdMs > SESSION_TTL_MS }; challenges.entries.removeIf { now - it.value.createdMs > CHALLENGE_TTL_MS }; loginNonces.entries.removeIf { now - it.value.createdMs > LOGIN_NONCE_TTL_MS } }

    fun createLoginNonce(ip: String): String = synchronized(lock) {
        val now = System.currentTimeMillis()
        val cleanIp = normalizeIp(ip)
        loginNonces.entries.removeIf { now - it.value.createdMs > LOGIN_NONCE_TTL_MS }
        loginNonces.entries
            .filter { it.value.ip == cleanIp }
            .map { it.key }
            .dropLast(7)
            .forEach { loginNonces.remove(it) }
        while (loginNonces.size >= 128) {
            val firstKey = loginNonces.keys.firstOrNull() ?: break
            loginNonces.remove(firstKey)
        }
        val nonce = randomHex(16)
        loginNonces[nonce] = LoginNonce(cleanIp, now)
        nonce
    }

    fun consumeLoginNonce(nonce: String?, ip: String): Boolean = synchronized(lock) {
        if (nonce.isNullOrBlank()) return false
        val rec = loginNonces.remove(nonce) ?: return false
        val now = System.currentTimeMillis()
        rec.ip == normalizeIp(ip) && (now - rec.createdMs) <= LOGIN_NONCE_TTL_MS
    }

    fun computePinProof(nonce: String, pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$nonce:$pin".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun createChallenge(
        ip: String,
        device: String,
        mode: String = "biometric",
        action: String = "login",
        deviceId: String = "",
        knownTrusted: Boolean = false,
    ): AuthChallenge = synchronized(lock) {
        val pool = LinkedHashSet<String>()
        while (pool.size < 3) {
            pool.add((10 + rng.nextInt(90)).toString())
        }
        val list = pool.toList()
        val target = list[rng.nextInt(3)]
        val now = System.currentTimeMillis()
        expireChallengesLocked(now)
        challenges.entries.removeIf { (_, v) -> v.ip == ip && v.status == "pending" }
        if (challenges.size >= 32) {
            challenges.keys.firstOrNull()?.let { challenges.remove(it) }
        }
        val ch = AuthChallenge(
            id = randomHex(12),
            ip = ip,
            device = device.take(64),
            mode = if (mode == "pairs") "pairs" else "biometric",
            action = action,
            pairs = list,
            target = target,
            createdMs = now,
            deviceId = deviceId,
            knownTrusted = knownTrusted,
        )
        challenges[ch.id] = ch
        ch
    }

    fun getChallengeStatus(cid: String, ip: String): String = synchronized(lock) {
        val ch = challenges[cid] ?: return "expired"
        if ((System.currentTimeMillis() - ch.createdMs) > CHALLENGE_TTL_MS) {
            challenges.remove(cid)
            return "expired"
        }
        if (ch.ip != ip) return "expired"
        ch.status
    }

    fun resolveChallenge(
        cid: String,
        selectedPair: String = "",
        approve: Boolean = true,
        trusted: Boolean = false,
        biometricOk: Boolean = false,
        cancelled: Boolean = false,
    ): Pair<Boolean, String> = synchronized(lock) {
        val ch = challenges[cid] ?: return false to "expired"
        if ((System.currentTimeMillis() - ch.createdMs) > CHALLENGE_TTL_MS) {
            challenges.remove(cid)
            return false to "expired"
        }
        if (ch.status != "pending") return false to ch.status
        if (cancelled) {
            ch.status = "cancelled"
            return true to "cancelled"
        }
        if (!approve) {
            ch.status = "denied"
            return true to "denied"
        }
        val pairOk = selectedPair.isNotBlank() && constantTimeEquals(selectedPair.trim(), ch.target)
        if (biometricOk || pairOk) {
            ch.status = "approved"
            ch.trusted = trusted
            sessions.values.filter { it.ip == ch.ip && (ch.deviceId.isBlank() || it.deviceId == ch.deviceId) }.forEach { it.trusted = trusted }
                return true to "approved"
        }
        ch.status = "denied"
        false to "mismatch"
    }

    fun claimApprovedChallenge(cid: String, ip: String): AuthChallenge? = synchronized(lock) {
        val ch = challenges[cid] ?: return null
        if (ch.ip != ip || ch.status != "approved") return null
        challenges.remove(cid)
        ch
    }

    fun checkGlobalPinLimit(): Pair<Boolean, Int> = synchronized(lock) {
        val now = System.currentTimeMillis()
        if (globalPinBlockedUntilMs > now) {
            val sec = ((globalPinBlockedUntilMs - now) / 1000L).toInt() + 1
            return false to sec
        }
        if (globalPinBlockedUntilMs > 0L) {
            globalPinBlockedUntilMs = 0L
        }
        true to 0
    }

    private fun expireChallengesLocked(now: Long) {
        val it = challenges.entries.iterator()
        while (it.hasNext()) {
            val (_, v) = it.next()
            if ((now - v.createdMs) > CHALLENGE_TTL_MS) {
                it.remove()
                if (v.status == "pending") {
                    recordChallengeRejectionLocked(v.ip, v.deviceId, now)
                }
            }
        }
    }

    fun checkAuthStartLimit(ip: String): Pair<Boolean, Int> = synchronized(lock) {
        val now = System.currentTimeMillis()
        expireChallengesLocked(now)
        val pendingCount = challenges.values.count { it.status == "pending" }
        val pendingForIp = challenges.values.count { it.status == "pending" && it.ip == ip }
        if (pendingForIp >= MAX_PENDING_PER_IP || pendingCount >= MAX_PENDING_CHALLENGES) {
            return false to 10
        }
        val history = authStartHistory.getOrPut(ip) { ArrayDeque() }
        while (history.isNotEmpty() && now - history.first() > 60_000L) {
            history.removeFirst()
        }
        val last = history.lastOrNull()
        if (last != null && now - last < AUTH_START_MIN_INTERVAL_MS) {
            val sec = ((AUTH_START_MIN_INTERVAL_MS - (now - last)) / 1000L).toInt() + 1
            return false to sec
        }
        if (history.size >= AUTH_START_MAX_PER_MIN) {
            val sec = ((60_000L - (now - history.first())) / 1000L).toInt() + 1
            return false to sec
        }
        history.addLast(now)
        true to 0
    }

    private fun recordChallengeRejectionLocked(ip: String, deviceId: String, now: Long): Boolean {
        var lockedAny = false
        for (key in failureKeys(ip, deviceId)) {
            val history = rejectionHistory.getOrPut(key) { ArrayDeque() }
            while (history.isNotEmpty() && now - history.first() > 600_000L) {
                history.removeFirst()
            }
            history.addLast(now)
            if (history.size >= 3) {
                history.clear()
                val prev = failures[key]
                val level = prev?.lockLevel ?: 0
                failures[key] = FailureState(
                    count = RATE_LIMIT_MAX_ATTEMPTS,
                    blockedUntilMs = now + 600_000L,
                    lockLevel = level + 1,
                    lastFailMs = now,
                )
                lockedAny = true
            }
        }
        return lockedAny
    }

    fun registerChallengeRejection(ip: String, deviceId: String = ""): Boolean = synchronized(lock) {
        recordChallengeRejectionLocked(ip, deviceId, System.currentTimeMillis())
    }

    fun getDeviceIdsForIp(ip: String): Set<String> = synchronized(lock) {
        val clean = normalizeIp(ip)
        sessions.values
            .filter { it.ip == clean && it.deviceId.isNotBlank() }
            .map { it.deviceId }
            .toSet()
    }
}
