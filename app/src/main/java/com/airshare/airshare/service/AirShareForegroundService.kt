package com.airshare.airshare.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.airshare.airshare.AppI18n
import com.airshare.airshare.AppLog
import com.airshare.airshare.AppState
import com.airshare.airshare.MainActivity
import com.airshare.airshare.R
import com.airshare.airshare.SettingsStore
import com.airshare.airshare.server.AuthChallenge
import com.airshare.airshare.server.FileOps
import com.airshare.airshare.server.HttpServer
import com.airshare.airshare.server.MediaLibrary
import com.airshare.airshare.server.SecurityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class AirShareForegroundService : Service() {

    private data class ServiceCmd(val action: String, val startId: Int)

    companion object {
        private const val TAG = "AirShareService"
        const val ACTION_START = "com.airshare.airshare.START"
        const val ACTION_STOP = "com.airshare.airshare.STOP"
        private const val ACTION_TIMEOUT = "com.airshare.airshare.TIMEOUT"

        private const val CH_FG = "airshare_fg_channel"
        private const val CH_ALERTS = "airshare_alerts_channel"
        private const val NOTIF_FG_ID = 1001
        private const val NOTIF_AUTH_ID = 3000
        private const val NOTIF_LOCKOUT_ID = 2002
        private const val NOTIF_TIMEOUT_ID = 1003
        private const val WATCHER_INTERVAL_MS = 3_000L
        private const val CLEANUP_EVERY_TICKS = 20
        private const val WAKELOCK_RENEW_TICKS = 600
        private const val MAX_MISSING_WIFI_TICKS = 2

        fun start(context: Context) {
            val intent = Intent(context, AirShareForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AirShareForegroundService::class.java).setAction(ACTION_STOP)
            try {
                context.startService(intent)
            } catch (e: Exception) {
                AppLog.w(TAG, "stop service intent failed", e)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandChannel = Channel<ServiceCmd>(Channel.UNLIMITED)
    private val lifecycleLock = Any()
    private val isStopping = AtomicBoolean(false)
    @Volatile
    private var latestStartId: Int = -1

    @Volatile
    private var httpServer: HttpServer? = null
    private var autoOffJob: Job? = null
    private var wifiLostJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var boundIp: String? = null
    @Volatile
    private var boundPort: Int = -1
    private var lanNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var activeLanNetwork: Network? = null

    private lateinit var store: SettingsStore
    private lateinit var mediaLibrary: MediaLibrary

    override fun onCreate() {
        super.onCreate()
        store = SettingsStore(applicationContext)
        mediaLibrary = MediaLibrary(applicationContext, store)
        ensureChannels()
        serviceScope.launch(Dispatchers.IO) {
            for (cmd in commandChannel) {
                when (cmd.action) {
                    ACTION_START -> startServer(cmd.startId)
                    ACTION_STOP -> stopServerAndSelf(cmd.startId)
                    ACTION_TIMEOUT -> {
                        sendAlertNotification(
                            NOTIF_TIMEOUT_ID,
                            "AirShare PC",
                            AppI18n.tr(this@AirShareForegroundService, "server_stopped_timeout", store.language),
                        )
                        stopServerAndSelf(-1)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_STOP -> {
                latestStartId = startId
                commandChannel.trySend(ServiceCmd(ACTION_STOP, startId))
                return START_NOT_STICKY
            }
            ACTION_START -> {
                latestStartId = startId
                try {
                    promoteToForeground()
                } catch (e: Exception) {
                    AppLog.w(TAG, "promoteToForeground failed", e)
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                commandChannel.trySend(ServiceCmd(ACTION_START, startId))
                return START_NOT_STICKY
            }
            else -> {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    private fun promoteToForeground() {
        ensureChannels()
        val notif = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_FG_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_FG_ID, notif)
        }
    }

    private fun createHttpServer(): HttpServer {
        return HttpServer(
            context = applicationContext,
            store = store,
            mediaLibrary = mediaLibrary,
            onChallengeCreated = { ch -> handleIncomingChallenge(ch) },
            onLockoutAlert = { ipAddr, attempts -> sendLockoutNotification(ipAddr, attempts) },
            onTransferCompleted = { updateForegroundNotification() },
        )
    }

    private fun startServer(startId: Int) {
        synchronized(lifecycleLock) {
            isStopping.set(false)
            wifiLostJob?.cancel()
            wifiLostJob = null
            val ip = store.getWifiIp()
            if (ip == null) {
                AppState.showToast(AppI18n.tr(this, "no_wifi_title", store.language), "error")
                stopServerAndSelf(startId)
                return
            }
            val port = store.port
            if (httpServer != null && boundIp == ip && boundPort == port) {
                updateForegroundNotification()
                return
            }
            httpServer?.stop()
            httpServer = null

            bindToActiveLanNetworkSync()
            registerLanNetworkCallback()
            acquireLocks()

            val srv = createHttpServer()
            val ok = srv.start(ip, port)
            if (!ok) {
                AppState.showToast(AppI18n.tr(this, "server_start_failed", store.language, "port" to port), "error")
                stopServerAndSelf(startId)
                return
            }

            httpServer = srv
            boundIp = ip
            boundPort = port
            AppState.setActiveFolder(store.activeFolderKey)
            AppState.setServerRunning(true, "http://$ip:$port")
            updateForegroundNotification()
            startAutoOffWatcher()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    FileOps.cleanupOrphanParts(store.resolveFolder(store.activeFolderKey))
                } catch (e: Exception) {
                    AppLog.w(TAG, "cleanupOrphanParts failed", e)
                }
            }
        }
    }

    private fun rebindServer(newIp: String) {
        synchronized(lifecycleLock) {
            if (isStopping.get()) return
            httpServer?.stop()
            httpServer = null
            SecurityManager.resetAll()
            AppState.bumpDevices()
            bindToActiveLanNetworkSync()

            val port = store.port
            val srv = createHttpServer()
            val ok = srv.start(newIp, port)
            if (!ok) {
                AppState.showToast(AppI18n.tr(this, "server_start_failed", store.language, "port" to port), "error")
                stopServerAndSelf(-1)
                return
            }

            httpServer = srv
            boundIp = newIp
            boundPort = port
            AppState.setServerRunning(true, "http://$newIp:$port")
            updateForegroundNotification()
        }
    }

    private fun bindToActiveLanNetworkSync() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            @Suppress("DEPRECATION")
            val lanNet = cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            }
            if (lanNet != null) {
                activeLanNetwork = lanNet
                cm.bindProcessToNetwork(lanNet)
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "bindToActiveLanNetworkSync failed", e)
        }
    }

    private fun registerLanNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        if (lanNetworkCallback != null) return

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiLostJob?.cancel()
                wifiLostJob = null
                activeLanNetwork = network
                try {
                    cm.bindProcessToNetwork(network)
                } catch (e: Exception) {
                    AppLog.w(TAG, "bindProcessToNetwork failed", e)
                }
            }

            override fun onLost(network: Network) {
                if (activeLanNetwork == network) {
                    activeLanNetwork = null
                    try {
                        cm.bindProcessToNetwork(null)
                    } catch (e: Exception) {
                        AppLog.w(TAG, "bindProcessToNetwork(null) failed", e)
                    }
                }
                wifiLostJob?.cancel()
                wifiLostJob = serviceScope.launch(Dispatchers.IO) {
                    delay(1_200L)
                    if (!isStopping.get() && activeLanNetwork == null && store.getWifiIp() == null) {
                        AppState.showToast(AppI18n.tr(this@AirShareForegroundService, "no_wifi", store.language), "error")
                        stopServerAndSelf(-1)
                    }
                }
            }
        }

        try {
            cm.registerNetworkCallback(request, cb)
            lanNetworkCallback = cb
        } catch (e: Exception) {
            AppLog.w(TAG, "registerNetworkCallback failed", e)
        }
    }

    private fun unregisterLanNetworkCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = lanNetworkCallback
        lanNetworkCallback = null
        activeLanNetwork = null
        if (cb != null) {
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (e: Exception) {
                AppLog.w(TAG, "unregisterNetworkCallback failed", e)
            }
        }
        try {
            cm.bindProcessToNetwork(null)
        } catch (e: Exception) {
            AppLog.w(TAG, "bindProcessToNetwork(null) on cleanup failed", e)
        }
    }

    private fun startAutoOffWatcher() {
        autoOffJob?.cancel()
        autoOffJob = serviceScope.launch {
            var ticks = 0
            var missingWifiTicks = 0
            while (isActive) {
                delay(WATCHER_INTERVAL_MS)
                ticks++
                if (ticks % CLEANUP_EVERY_TICKS == 0) {
                    SecurityManager.cleanupExpired()
                }
                if (ticks % WAKELOCK_RENEW_TICKS == 0 && httpServer != null) {
                    renewWakeLock()
                }
                val currentIp = store.getWifiIp()
                if (currentIp == null) {
                    missingWifiTicks++
                    if (missingWifiTicks >= MAX_MISSING_WIFI_TICKS) {
                        AppState.showToast(AppI18n.tr(this@AirShareForegroundService, "no_wifi", store.language), "error")
                        stopServerAndSelf(-1)
                        break
                    }
                } else {
                    missingWifiTicks = 0
                    val prevIp = boundIp
                    if (prevIp != null && currentIp != prevIp) {
                        rebindServer(currentIp)
                    }
                }
                val autoOffMinutes = store.autoOffMinutes
                val srv = httpServer
                if (autoOffMinutes > 0 && srv != null && srv.getIdleSeconds() >= autoOffMinutes * 60L) {
                    stopServerAndSelf(-1)
                    break
                }
            }
        }
    }

    private fun handleIncomingChallenge(ch: AuthChallenge) {
        AppState.setPendingChallenge(ch)
        if (AppState.isActivityInForeground) {
            AppLog.w("Service", "challenge ${ch.id} action=${ch.action} handled in foreground")
            return
        }
        val lang = store.language
        val roleSelect = ch.action == "role_select"
        val title = AppI18n.tr(this, if (roleSelect) "notif_role_title" else "notif_auth_title", lang)
        val body = AppI18n.tr(
            this,
            if (roleSelect) "notif_role_body" else "notif_auth_body",
            lang,
            "device" to ch.device,
            "ip" to ch.ip,
        )
        val nid = NOTIF_AUTH_ID + (ch.id.hashCode() and 0x3F)
        AppLog.w("Service", "posting alert notif id=$nid challenge=${ch.id} action=${ch.action} ip=${ch.ip}")
        sendAlertNotification(nid, title, body)
    }

    private fun sendLockoutNotification(ip: String, attempts: Int) {
        val lang = store.language
        val title = AppI18n.tr(this, "notif_lockout_title", lang)
        val body = AppI18n.tr(this, "notif_lockout_body", lang, "ip" to ip, "attempts" to attempts.toString())
        sendAlertNotification(NOTIF_LOCKOUT_ID, title, body)
    }

    private fun sendAlertNotification(id: Int, title: String, body: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, id, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_airshare)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setTimeoutAfter(120_000L)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(id, notif)
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val fg = NotificationChannel(CH_FG, "AirShare Server", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
            val alerts = NotificationChannel(CH_ALERTS, "AirShare Security Alerts", NotificationManager.IMPORTANCE_HIGH)
            nm.createNotificationChannel(fg)
            nm.createNotificationChannel(alerts)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val lang = store.language
        val title = "AirShare PC - ${AppI18n.tr(this, "server_active", lang)}"
        val stats = AppI18n.tr(this, "notif_stats_fmt", lang, "up" to AppState.sentCount.value, "down" to AppState.receivedCount.value)
        val url = AppState.serverUrl.value
        val bigText = if (url.isNotBlank()) "$stats\n$url" else stats

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AirShareForegroundService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CH_FG)
            .setSmallIcon(R.drawable.ic_stat_airshare)
            .setContentTitle(title)
            .setContentText(stats)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, AppI18n.tr(this, "notif_stop", lang), stopPi)
            .build()
    }

    private fun updateForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_FG_ID, buildForegroundNotification())
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && (wakeLock == null || wakeLock?.isHeld == false)) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AirSharePC::WakeLock").apply {
                    setReferenceCounted(false)
                    acquire(6 * 60 * 60 * 1000L)
                }
            }
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null && (wifiLock == null || wifiLock?.isHeld == false)) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "AirSharePC::WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "acquireLocks failed", e)
        }
    }

    private fun renewWakeLock() {
        synchronized(lifecycleLock) {
            if (httpServer == null || isStopping.get()) return
            try {
                val wl = wakeLock
                if (wl != null) {
                    wl.acquire(6 * 60 * 60 * 1000L)
                } else {
                    acquireLocks()
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "renewWakeLock failed", e)
            }
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            AppLog.w(TAG, "wakeLock release failed", e)
        } finally {
            wakeLock = null
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (e: Exception) {
            AppLog.w(TAG, "wifiLock release failed", e)
        } finally {
            wifiLock = null
        }
    }

    private fun stopServerAndSelf(startId: Int) {
        if (startId != -1 && startId != latestStartId) return
        if (!isStopping.compareAndSet(false, true)) return
        cleanupServerResources()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            AppLog.w(TAG, "stopForeground failed", e)
        }
        if (startId == -1) {
            stopSelf()
        } else {
            stopSelf(startId)
        }
    }

    private fun cleanupServerResources() {
        synchronized(lifecycleLock) {
            wifiLostJob?.cancel()
            wifiLostJob = null
            autoOffJob?.cancel()
            autoOffJob = null
            httpServer?.stop()
            httpServer = null
            boundIp = null
            boundPort = -1
            unregisterLanNetworkCallback()
            SecurityManager.resetAll()
            AppState.setServerRunning(false)
            AppState.bumpDevices()
            releaseLocks()
        }
    }

    override fun onTimeout(startId: Int) {
        commandChannel.trySend(ServiceCmd(ACTION_TIMEOUT, -1))
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        commandChannel.trySend(ServiceCmd(ACTION_TIMEOUT, -1))
    }

    override fun onDestroy() {
        commandChannel.close()
        if (isStopping.compareAndSet(false, true)) {
            cleanupServerResources()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
