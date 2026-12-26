package com.airshare.airshare

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import org.json.JSONArray
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Locale
import com.airshare.airshare.server.FolderKey
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class StorageStats(
    val usedGb: Double,
    val totalGb: Double,
    val percent: Float,
)

class SettingsStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("airshare_prefs_v2", Context.MODE_PRIVATE)

    private data class PinCache(val blob: String, val pin: String)

    companion object {
        private val pinLock = Any()
        @Volatile
        private var cachedPin: PinCache? = null

        val SUPPORTED_LANGUAGES = listOf(
            "en" to "English",
            "es" to "Español",
            "de" to "Deutsch",
            "lt" to "Lietuvių",
            "ru" to "Русский",
            "uk" to "Українська",
        )
        val SUPPORTED_CODES = SUPPORTED_LANGUAGES.map { it.first }.toSet()
        val DEFAULT_FAVORITES = listOf("Download", "DCIM")
        val DEFAULT_HIDDEN_ITEMS = listOf("Android")
        private val WEAK_SEQ = "01234567890123456789 98765432109876543210"
        private val PRIMARY_PREFIXES = listOf("wlan", "swlan", "wifi", "eth", "en", "wl")
        private val SECONDARY_PREFIXES = listOf("ap", "softap", "rndis", "usb", "p2p")
        private val rng = SecureRandom()
        fun isPrivateLanIp(ip: String?): Boolean {
            if (ip.isNullOrBlank()) return false
            val parts = ip.trim().split(".")
            if (parts.size != 4) return false
            val nums = parts.map { it.toIntOrNull() ?: return false }
            if (nums.any { it !in 0..255 }) return false
            return nums[0] == 10 ||
                (nums[0] == 172 && nums[1] in 16..31) ||
                (nums[0] == 192 && nums[1] == 168)
        }

        fun formatSize(bytes: Long): String {
            var v = bytes.toDouble().coerceAtLeast(0.0)
            if (v < 1024.0) return "${v.toLong()} B"
            val units = arrayOf("KB", "MB", "GB", "TB", "PB")
            var idx = 0
            v /= 1024.0
            while (v >= 1024.0 && idx < units.lastIndex) {
                v /= 1024.0
                idx++
            }
            return String.format(Locale.US, "%.1f %s", v, units[idx])
        }

        fun sha256Hex(raw: String): String = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun isWeakPin(pin: String): Boolean {
        val v = pin.trim()
        if (v.length < 6) return true
        if (v.all { it.isDigit() } && Regex("^(\\d{1,3})\\1+$").matches(v)) return true
        if (v.toSet().size <= 1) return true
        if (v.all { it.isDigit() } && WEAK_SEQ.contains(v)) return true
        return false
    }

    fun generatePin(): String {
        repeat(32) {
            val pin = String.format(Locale.US, "%08d", rng.nextInt(100_000_000))
            if (!isWeakPin(pin)) return pin
        }
        return (10_000_000 + rng.nextInt(90_000_000)).toString()
    }
    }
    
    private fun getOrCreatePinKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val alias = "airshare_pin_aes_v1"
            (ks.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore",
            ).apply {
                init(
                    KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
        } catch (e: Exception) {
            AppLog.w("SettingsStore", "keystore unavailable", e)
            null
        }
    }

    private fun encryptPin(plain: String): String? {
        val key = getOrCreatePinKey() ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            "v1:$iv:$ct"
        } catch (e: Exception) {
            AppLog.w("SettingsStore", "encryptPin failed", e)
            null
        }
    }

    private fun decryptPin(blob: String): String? {
        if (!blob.startsWith("v1:")) return null
        val parts = blob.split(":")
        if (parts.size != 3) return null
        val key = getOrCreatePinKey() ?: return null
        return try {
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            AppLog.w("SettingsStore", "decryptPin failed", e)
            null
        }
    }

    private fun savePin(clean: String) {
        val enc = encryptPin(clean)
        if (enc != null) {
            prefs.edit().putString("password_enc", enc).remove("password").apply()
            cachedPin = PinCache(enc, clean)
        } else {
            prefs.edit().putString("password", clean).remove("password_enc").apply()
            cachedPin = PinCache("plain:$clean", clean)
        }
    }

    var password: String
        get() {
            val enc = prefs.getString("password_enc", null)
            val snap = cachedPin
            if (!enc.isNullOrBlank() && snap != null && snap.blob == enc) {
                return snap.pin
            }
            return synchronized(pinLock) {
                val encLocked = prefs.getString("password_enc", null)
                val snapLocked = cachedPin
                if (!encLocked.isNullOrBlank()) {
                    if (snapLocked != null && snapLocked.blob == encLocked) {
                        return@synchronized snapLocked.pin
                    }
                    val dec = decryptPin(encLocked)
                    if (!dec.isNullOrBlank()) {
                        if (isWeakPin(dec)) {
                            val fresh = generatePin()
                            savePin(fresh)
                            return@synchronized fresh
                        }
                        cachedPin = PinCache(encLocked, dec)
                        return@synchronized dec
                    }
                    // Fail closed without overwriting existing password_enc on Keystore hiccup/error.
                    AppLog.w("SettingsStore", "Existing encrypted PIN could not be decrypted; refusing silent reset")
                    return@synchronized ""
                }
                val legacy = prefs.getString("password", "") ?: ""
                if (legacy.isNotBlank() && !isWeakPin(legacy)) {
                    if (snapLocked != null && snapLocked.blob == "plain:$legacy") {
                        return@synchronized snapLocked.pin
                    }
                    savePin(legacy)
                    return@synchronized legacy
                }
                val fresh = generatePin()
                savePin(fresh)
                fresh
            }
        }
        set(value) {
            synchronized(pinLock) {
                val clean = if (isWeakPin(value)) generatePin() else value.trim()
                savePin(clean)
            }
        }

    fun peekCachedPin(): String? = cachedPin?.pin?.takeIf { it.isNotEmpty() }

    var port: Int
        get() = prefs.getInt("port", 8080).coerceIn(1024, 65535)
        set(value) {
            if (value in 1024..65535) prefs.edit().putInt("port", value).apply()
        }

    var themeMode: String
        get() = prefs.getString("theme_mode", "dark") ?: "dark"
        set(value) {
            if (value in setOf("dark", "light", "system")) {
                prefs.edit().putString("theme_mode", value).apply()
            }
        }

    var language: String
        get() {
            val saved = prefs.getString("language", null)
            if (saved != null && saved in SUPPORTED_CODES) return saved
            val sys = Locale.getDefault().language.lowercase(Locale.ROOT).take(2)
            val resolved = if (sys in SUPPORTED_CODES) sys else "en"
            prefs.edit().putString("language", resolved).apply()
            return resolved
        }
        set(value) {
            val clean = value.lowercase(Locale.ROOT)
            if (clean in SUPPORTED_CODES) prefs.edit().putString("language", clean).apply()
        }

    var autoOffMinutes: Int
        get() = prefs.getInt("auto_off_minutes", 0).let { if (it in setOf(0, 15, 30, 60)) it else 0 }
        set(value) {
            if (value in setOf(0, 15, 30, 60)) prefs.edit().putInt("auto_off_minutes", value).apply()
        }

    var activeFolderKey: String
        get() = prefs.getString("active_folder_key", "downloads") ?: "downloads"
        set(value) {
            prefs.edit().putString("active_folder_key", value).apply()
        }

    var showHidden: Boolean
        get() = prefs.getBoolean("show_hidden", false)
        set(value) {
            prefs.edit().putBoolean("show_hidden", value).apply()
        }

    var recentIps: List<String>
        get() = readStringList("recent_ips", emptyList())
        set(value) = writeStringList("recent_ips", value.distinct().take(10))

    fun addRecentIp(ip: String) {
        val clean = ip.trim()
        if (clean.isEmpty()) return
        val cur = recentIps.toMutableList()
        cur.remove(clean)
        cur.add(0, clean)
        recentIps = cur.take(10)
    }

    var favorites: List<String>
        get() = readStringList("favorites", DEFAULT_FAVORITES)
        set(value) = writeStringList("favorites", value.distinct().takeLast(50))

    var hiddenItems: List<String>
        get() = readStringList("hidden_items", DEFAULT_HIDDEN_ITEMS)
        set(value) = writeStringList("hidden_items", value.distinct().takeLast(100))

    var hiddenAlbums: List<String>
        get() = readStringList("hidden_albums", emptyList())
        set(value) = writeStringList("hidden_albums", value.distinct().takeLast(100))

    var trustedDevices: Set<String>
        get() = readStringList("trusted_devices_sha", emptyList()).toSet()
        set(value) = writeStringList("trusted_devices_sha", value.toList().distinct().takeLast(64))

    fun isDeviceTrusted(deviceId: String?): Boolean {
        val clean = deviceId?.trim().orEmpty()
        if (!com.airshare.airshare.server.SecurityManager.isValidDeviceId(clean)) return false
        return sha256Hex(clean) in trustedDevices
    }

    fun trustDevice(deviceId: String?) {
        val clean = deviceId?.trim().orEmpty()
        if (!com.airshare.airshare.server.SecurityManager.isValidDeviceId(clean)) return
        trustedDevices = trustedDevices + sha256Hex(clean)
    }


    fun revokeDevices(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val hashes = ids.mapNotNull { it.trim().takeIf { s -> s.isNotEmpty() }?.let(::sha256Hex) }.toSet()
        if (hashes.isNotEmpty()) trustedDevices = trustedDevices - hashes
    }
   
    fun trustDevices(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val cur = trustedDevices.toMutableSet()
        var changed = false
        for (raw in ids) {
            val clean = raw.trim()
            if (com.airshare.airshare.server.SecurityManager.isValidDeviceId(clean)) {
                if (cur.add(sha256Hex(clean))) changed = true
            }
        }
        if (changed) trustedDevices = cur
    }
    

    fun renameEntryPrefix(oldRel: String, newRel: String) {
        val oldClean = oldRel.replace("\\", "/").trim('/')
        val newClean = newRel.replace("\\", "/").trim('/')
        if (oldClean.isEmpty() || newClean.isEmpty() || oldClean == newClean) return
        fun remap(list: List<String>): List<String> = list.map { entry ->
            val e = entry.replace("\\", "/").trim('/')
            when {
                e == oldClean -> newClean
                e.startsWith("$oldClean/") -> "$newClean/${e.removePrefix("$oldClean/")}"
                else -> entry
            }
        }
        hiddenItems = remap(hiddenItems)
        favorites = remap(favorites)
    }
    private fun readStringList(key: String, default: List<String>): List<String> {
        val raw = prefs.getString(key, null) ?: return default
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i)?.takeIf { it.isNotBlank() } }
        } catch (e: Exception) {
           AppLog.w("SettingsStore", "readStringList failed", e)
            default
        }
    }

    private fun writeStringList(key: String, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun getRootStorageDir(): File = Environment.getExternalStorageDirectory()

    fun resolveFolder(key: String): File {
        val root = getRootStorageDir()
        val target = when (FolderKey.fromAny(key) ?: FolderKey.DOWNLOADS) {
            FolderKey.ALL -> root
            FolderKey.CAMERA -> File(root, "DCIM")
            FolderKey.DOCUMENTS -> File(root, "Documents")
            FolderKey.DOWNLOADS -> File(root, "Download")
        }
        if (!target.exists()) target.mkdirs()
        return target
    }

    fun getWifiIp(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallback: String? = null
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement() ?: continue
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase(Locale.ROOT)
                val isPrimary = PRIMARY_PREFIXES.any { name.startsWith(it) }
                val isSecondary = SECONDARY_PREFIXES.any { name.startsWith(it) }
                if (!isPrimary && !isSecondary) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (isPrivateLanIp(host)) {
                            if (isPrimary) return host
                            if (fallback == null) fallback = host
                        }
                    }
                }
            }
            fallback
        } catch (e: Exception) {
           AppLog.w("SettingsStore", "getWifiIp failed", e)
            null
        }
    }

    fun getDeviceName(): String {
        try {
            val n = Settings.Global.getString(context.contentResolver, "device_name")
            if (!n.isNullOrBlank()) return n.trim()
        } catch (e: Exception) { AppLog.w("SettingsStore", "getDeviceName failed", e)
        }
        val model = (Build.MODEL ?: "").trim()
        val mfg = (Build.MANUFACTURER ?: "").trim().replaceFirstChar { it.uppercaseChar() }
        return when {
            model.startsWith(mfg, ignoreCase = true) && model.isNotBlank() -> model
            "$mfg $model".isNotBlank() -> "$mfg $model".trim()
            else -> "Android Device"
        }
    }

    fun getStorageStats(): StorageStats {
        return try {
            val sf = StatFs(getRootStorageDir().absolutePath)
            val total = sf.totalBytes.toDouble().coerceAtLeast(1.0)
            val free = sf.availableBytes.toDouble().coerceAtLeast(0.0)
            val used = (total - free).coerceAtLeast(0.0)
            val gb = 1024.0 * 1024.0 * 1024.0
            StorageStats(
                usedGb = used / gb,
                totalGb = total / gb,
                percent = (used / total).toFloat().coerceIn(0f, 1f),
            )
        } catch (e: Exception) {
           AppLog.w("SettingsStore", "getStorageStats failed", e)
            StorageStats(0.0, 0.0, 0f)
        }
    }

    fun hasFullStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readOk = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val writeOk = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            readOk && writeOk
        }
    }

private fun migrateToRootRelative() {
if (prefs.getInt("paths_schema", 1) >= 2) return
try {
val active = resolveFolder(activeFolderKey)
val prefix = com.airshare.airshare.server.AccessPolicy.relativePath(getRootStorageDir(), active).orEmpty()
if (prefix.isNotEmpty()) {
hiddenItems = hiddenItems.map { item ->
val clean = item.trim('/')
if ('/' in clean && !clean.startsWith("$prefix/")) "$prefix/$clean" else clean
}
favorites = favorites.map { item ->
val clean = item.trim('/')
if (clean in DEFAULT_FAVORITES || clean.startsWith("$prefix/")) clean else "$prefix/$clean"
}
}
prefs.edit().putInt("paths_schema", 2).apply()
} catch (e: Exception) {
AppLog.w("SettingsStore", "migrateToRootRelative failed", e)
}
}

init {
migrateToRootRelative()
}
}
