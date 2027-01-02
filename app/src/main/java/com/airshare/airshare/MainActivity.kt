package com.airshare.airshare

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.airshare.airshare.server.AuthChallenge
import com.airshare.airshare.server.SecurityManager
import com.airshare.airshare.service.AirShareForegroundService
import com.airshare.airshare.ui.AirSharePalettes
import com.airshare.airshare.ui.AirShareTheme
import com.airshare.airshare.ui.AppSplashOverlay
import com.airshare.airshare.ui.AppleTactileButton
import com.airshare.airshare.ui.AuthChallengeModal
import com.airshare.airshare.ui.DrawerMenuRowItem
import com.airshare.airshare.ui.LiquidGlassFolderSelector
import com.airshare.airshare.ui.OriginalBottomNav
import com.airshare.airshare.ui.OriginalHeader
import com.airshare.airshare.ui.OriginalModalDialog
import com.airshare.airshare.ui.RadarHeroCard
import com.airshare.airshare.ui.RecentTransfersCard
import com.airshare.airshare.ui.TactileGlassPill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : FragmentActivity() {

    private lateinit var store: SettingsStore
    private val resumeTick = mutableIntStateOf(0)
    
    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { resumeTick.intValue++ }

    private fun resolveDarkTheme(mode: String): Boolean = when (mode) {
        "light" -> false
        "system" -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        else -> true
    }

    private fun applyEdgeToEdge(isDark: Boolean) {
        val style = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = SettingsStore(this)
        applyEdgeToEdge(resolveDarkTheme(store.themeMode))
        AppState.setActiveFolder(store.activeFolderKey)
        requestRuntimePermissions()

        setContent {
            AirShareRootScreen()
        }
    }

    override fun onResume() {
        super.onResume()
        AppState.isActivityInForeground = true
        resumeTick.intValue++
    }

    override fun onPause() {
        super.onPause()
        AppState.isActivityInForeground = false
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            permLauncher.launch(missing.toTypedArray())
        }
    }
    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
            true
}
}

private fun openNotificationSettings() {
try {
val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
}
startActivity(intent)
} catch (e: Exception) {
AppLog.w("MainActivity", "openNotificationSettings failed", e)
val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
data = Uri.parse("package:$packageName")
}
startActivity(fallback)
}
}

    private fun openAllFilesPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
                return
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    return
                } catch (e: Exception) {
                    AppLog.w("MainActivity", "openAllFilesAccessSettings failed", e)
                }
            }
        }
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        } catch (e: Exception) {
            AppLog.w("MainActivity", "openAppDetailsSettings failed", e)
        }
    }

    private fun canUseBiometrics(): Boolean {
        val bm = BiometricManager.from(this)
        val auth = BiometricManager.Authenticators.BIOMETRIC_STRONG
        return bm.canAuthenticate(auth) == BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun launchBiometricPrompt(
        challenge: AuthChallenge,
        lang: String,
        trusted: Boolean,
    ) {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val (ok, _) = SecurityManager.resolveChallenge(
                        cid = challenge.id,
                        approve = true,
                        trusted = trusted,
                        biometricOk = true,
                    )
                    if (ok && trusted) {
                        store.trustDevice(challenge.deviceId)
                    }
                    AppState.setPendingChallenge(null)
                    AppState.bumpDevices()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    SecurityManager.resolveChallenge(
                        cid = challenge.id,
                        approve = false,
                        cancelled = true,
                    )
                    if (challenge.action == "role_select") {
                        SecurityManager.removeSessionsForIp(challenge.ip)
                        lifecycleScope.launch(Dispatchers.IO) {
                            com.airshare.airshare.server.HttpServer.closeSocketsForIp(challenge.ip)
                        }
                        AppState.bumpDevices()
                    }
                    AppState.setPendingChallenge(null)
                }

                override fun onAuthenticationFailed() {}
            },
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(AppI18n.tr(this, "bio_prompt_title", lang))
            .setSubtitle(AppI18n.tr(this, "bio_prompt_sub", lang, "ip" to challenge.ip))
            .setNegativeButtonText(AppI18n.tr(this, "cancel", lang))
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG
            )
            .build()

        try {
            prompt.authenticate(info)
        } catch (e: Exception) {
            AppLog.w("MainActivity", "BiometricPrompt authenticate failed", e)
            SecurityManager.resolveChallenge(
                cid = challenge.id,
                approve = false,
                cancelled = true,
            )
            if (challenge.action == "role_select") {
                SecurityManager.removeSessionsForIp(challenge.ip)
                lifecycleScope.launch(Dispatchers.IO) {
                    com.airshare.airshare.server.HttpServer.closeSocketsForIp(challenge.ip)
                }
                AppState.bumpDevices()
            }
            AppState.setPendingChallenge(null)
            AppState.showToast(AppI18n.tr(this, "bio_unavailable", lang))
        }
    }

    private fun copyToClipboard(label: String, text: String, toastMsg: String, sensitive: Boolean = false) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) {
            clip.description.extras = android.os.PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
        }
        cm.setPrimaryClip(clip)
        if (!sensitive || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            AppState.showToast(toastMsg)
        }
    }

    @Composable
    private fun AirShareRootScreen() {
        var lang by remember { mutableStateOf(store.language) }
        var themeMode by remember { mutableStateOf(store.themeMode) }
        val systemDark = isSystemInDarkTheme()
        val darkTheme = when (themeMode) {
            "light" -> false
            "system" -> systemDark
            else -> true
        }
        DisposableEffect(darkTheme) {
            applyEdgeToEdge(darkTheme)
            onDispose {}
        }
        var currentPin by remember { mutableStateOf(store.peekCachedPin() ?: "") }
        LaunchedEffect(Unit) {
            if (currentPin.isEmpty()) {
                currentPin = withContext(Dispatchers.IO) { store.password }
            }
        }
        var currentPort by remember { mutableIntStateOf(store.port) }
        var autoOffMin by remember { mutableIntStateOf(store.autoOffMinutes) }
        var wifiIp by remember { mutableStateOf<String?>(null) }

        var showFilesModal by remember { mutableStateOf(false) }
        var showDevicesModal by remember { mutableStateOf(false) }
        var showTransfersModal by remember { mutableStateOf(false) }
        var showAutoOffModal by remember { mutableStateOf(false) }
        var showLanguageModal by remember { mutableStateOf(false) }
        var showSecurityModal by remember { mutableStateOf(false) }
        var showPortModal by remember { mutableStateOf(false) }
        var showHelpModal by remember { mutableStateOf(false) }
        var showAllStorageWarn by remember { mutableStateOf(false) }
        var showAllFilesDisclosure by remember { mutableStateOf(false) }
        var showWifiModal by remember { mutableStateOf(false) }
        var showSplash by remember { mutableStateOf(true) }

        val serverRunning by AppState.serverRunning.collectAsState()
        val serverUrl by AppState.serverUrl.collectAsState()
        val activeFolder by AppState.activeFolderKey.collectAsState()
        val transferProgress by AppState.currentTransfer.collectAsState()
        val history by AppState.transferHistory.collectAsState()
        val pendingChallenge by AppState.pendingChallenge.collectAsState()
        val toastEvent by AppState.toast.collectAsState()
        val devicesVer by AppState.devicesVersion.collectAsState()

        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val palette = if (darkTheme) AirSharePalettes.Dark else AirSharePalettes.Light

        fun t(key: String, vararg args: Pair<String, Any>): String =
            AppI18n.tr(this@MainActivity, key, lang, *args)

        fun folderTitle(key: String): String = when (key) {
            "camera", "Camera Roll" -> t("folder_cam_title")
            "documents", "Documents" -> t("folder_doc_title")
            "all", "All Storage" -> t("folder_all_title")
            else -> t("folder_dl_title")
        }

        fun langFlag(code: String): String = when (code) {
            "en" -> "\uD83C\uDDEC\uD83C\uDDE7"
            "es" -> "\uD83C\uDDEA\uD83C\uDDF8"
            "de" -> "\uD83C\uDDE9\uD83C\uDDEA"
            "lt" -> "\uD83C\uDDF1\uD83C\uDDF9"
            "ru" -> "\uD83C\uDDF7\uD83C\uDDFA"
            "uk" -> "\uD83C\uDDFA\uD83C\uDDE6"
            else -> "\uD83C\uDF10"
        }

        BackHandler(enabled = showSplash) {
            showSplash = false
        }
        BackHandler(enabled = drawerState.isOpen) {
            scope.launch { drawerState.close() }
        }

        LaunchedEffect(toastEvent?.id) {
            val ev = toastEvent ?: return@LaunchedEffect
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(ev.message)
            AppState.clearToast()
        }

        LaunchedEffect(pendingChallenge?.id) {
            val ch = pendingChallenge ?: return@LaunchedEffect
            val remainingMs = (60_000L - (System.currentTimeMillis() - ch.createdMs)).coerceAtLeast(0L)
            delay(remainingMs + 250L)
            if (AppState.pendingChallenge.value?.id == ch.id) {
                AppState.setPendingChallenge(null)
            }
        }

        var storageStats by remember { mutableStateOf(StorageStats(0.0, 0.0, 0f)) }
        LaunchedEffect(serverRunning, history.size) {
            storageStats = withContext(Dispatchers.IO) { store.getStorageStats() }
        }
        val devName = remember { store.getDeviceName() }
        var hasFullPerm by remember { mutableStateOf(store.hasFullStoragePermission()) }
        var hasNotifPerm by remember { mutableStateOf(hasNotificationPermission()) }
        val rTick by resumeTick
        LaunchedEffect(rTick) {
            hasFullPerm = store.hasFullStoragePermission()
            hasNotifPerm = hasNotificationPermission()
            wifiIp = withContext(Dispatchers.IO) { store.getWifiIp() }
        }

        fun handleConnectToggle() {
            val fullOk = store.hasFullStoragePermission()
            hasFullPerm = fullOk
            if (!serverRunning && !fullOk) {
                showAllFilesDisclosure = true
                return
            }
            scope.launch {
                val ipNow = withContext(Dispatchers.IO) { store.getWifiIp() }
                wifiIp = ipNow
                if (!serverRunning && ipNow == null) {
                    showWifiModal = true
                } else if (serverRunning) {
                    AirShareForegroundService.stop(this@MainActivity)
                } else {
                    AirShareForegroundService.start(this@MainActivity)
                }
            }
        }
        
        AirShareTheme(darkTheme = darkTheme) {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        modifier = Modifier
                            .width(292.dp)
                            .fillMaxHeight()
                            .padding(start = 12.dp, top = 28.dp, bottom = 22.dp),
                        drawerShape = RoundedCornerShape(26.dp),
                        drawerContainerColor = palette.drawerBg,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 18.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "AirShare PC",
                                color = palette.text,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                            )

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.PhoneAndroid,
                                    contentDescription = null,
                                    tint = palette.subtext,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = devName,
                                    color = palette.text,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(15.dp))
                                    .clickable {
                                        showFilesModal = true
                                        scope.launch { drawerState.close() }
                                    },
                                shape = RoundedCornerShape(15.dp),
                                color = palette.drawerCard,
                                border = BorderStroke(
                                    1.dp,
                                    Brush.verticalGradient(listOf(palette.highlightBorder, palette.drawerBorder)),
                                ),
                                shadowElevation = 6.dp,
                            ) {
                                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = String.format(Locale.US, "%.1f / %.1f GB", storageStats.usedGb, storageStats.totalGb),
                                            color = palette.text,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = folderTitle(activeFolder),
                                            color = palette.subtext,
                                            fontSize = 11.sp,
                                            textAlign = TextAlign.End,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(99.dp))
                                            .background(palette.pillBg),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(storageStats.percent.coerceIn(0f, 1f))
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(99.dp))
                                                .background(palette.text),
                                        )
                                    }
                                }
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(15.dp))
                                    .clickable { handleConnectToggle() },
                                shape = RoundedCornerShape(15.dp),
                                color = palette.drawerCard,
                                border = BorderStroke(
                                    1.dp,
                                    Brush.verticalGradient(listOf(palette.highlightBorder, palette.drawerBorder)),
                                ),
                                shadowElevation = 6.dp,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Computer,
                                        contentDescription = null,
                                        tint = if (serverRunning) palette.green else palette.text,
                                        modifier = Modifier.size(26.dp),
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = if (serverRunning) t("server_active") else t("server_stopped"),
                                            color = palette.text,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = AppI18n.tr(this@MainActivity, "status_port_pin", lang, "port" to currentPort, "pin" to currentPin.ifEmpty { "—" }),
                                            color = palette.subtext,
                                            fontSize = 11.5.sp,
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.weight(1f))

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                DrawerMenuRowItem(Icons.Default.Timer, t("menu_auto_off"), palette) {
                                    showAutoOffModal = true
                                    scope.launch { drawerState.close() }
                                }
                                DrawerMenuRowItem(Icons.Default.Language, t("menu_language"), palette) {
                                    showLanguageModal = true
                                    scope.launch { drawerState.close() }
                                }
                                DrawerMenuRowItem(Icons.Default.Lock, t("menu_security"), palette) {
                                    showSecurityModal = true
                                    scope.launch { drawerState.close() }
                                }
                                DrawerMenuRowItem(Icons.Default.Tune, t("menu_port"), palette) {
                                    showPortModal = true
                                    scope.launch { drawerState.close() }
                                }
                                DrawerMenuRowItem(Icons.AutoMirrored.Filled.HelpOutline, t("menu_help"), palette) {
                                    showHelpModal = true
                                    scope.launch { drawerState.close() }
                                }
                            }

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = palette.drawerCard,
                                border = BorderStroke(1.dp, palette.drawerBorder),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(4.dp),
                                ) {
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                themeMode = "dark"
                                                store.themeMode = "dark"
                                            },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (darkTheme) palette.pillActive else Color.Transparent,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(t("theme_dark"), color = palette.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable {
                                                themeMode = "light"
                                                store.themeMode = "light"
                                            },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (!darkTheme) palette.pillActive else Color.Transparent,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(t("theme_light"), color = palette.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }

                            Text(
                                text = t("footer_credit"),
                                color = palette.subtext,
                                fontSize = 10.5.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                },
            ) {
                Scaffold(
                    containerColor = palette.bg,
                ) { padding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.bg)
                    .padding(padding),
                contentAlignment = Alignment.TopCenter,
            ) {
                val compactHeight = maxHeight < 620.dp
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp)
                        .then(if (compactHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier.fillMaxHeight())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                        OriginalHeader(
                            deviceName = devName,
                            serverRunning = serverRunning,
                            wifiOnline = wifiIp != null,
                            wifiLabel = if (wifiIp != null) t("wifi_online") else t("no_wifi"),
                            palette = palette,
                            onWifiClick = {
                                scope.launch {
                                    val ipNow = withContext(Dispatchers.IO) { store.getWifiIp() }
                                    wifiIp = ipNow
                                    if (ipNow == null) showWifiModal = true
                                }
                            },
                        )

                        if (!hasFullPerm) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = palette.amber.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, palette.amber.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showAllFilesDisclosure = true },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = t("perm_needed"), tint = palette.amber, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(t("perm_needed"), color = palette.text, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(6.dp))
                                    Text(t("perm_grant"), color = palette.amber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        if (!hasNotifPerm) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = palette.blue.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, palette.blue.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { openNotificationSettings() },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Default.Warning, contentDescription = t("notif_perm_needed"), tint = palette.blue, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(t("notif_perm_needed"), color = palette.text, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(6.dp))
                                    Text(t("perm_grant"), color = palette.blue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        RadarHeroCard(
                            modifier = if (compactHeight) Modifier.fillMaxWidth().height(260.dp) else Modifier.weight(0.50f),
                            palette = palette,
                            serverRunning = serverRunning,
                            buttonLabel = if (serverRunning) t("disconnect") else t("connect"),
                            addressText = if (serverRunning && serverUrl.isNotBlank()) serverUrl else t("tap_to_start_port", "port" to currentPort),
                            httpWarnText = t("http_warn"),
                            onToggleServer = { handleConnectToggle() },
                            onCopyAddress = {
                                if (serverRunning && serverUrl.isNotBlank()) {
                                    copyToClipboard("AirShare URL", serverUrl, t("copied_clipboard"))
                                }
                            },
                        )

                        Text(
                            text = t("recent_transfers"),
                            color = palette.text,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )

                        RecentTransfersCard(
                            modifier = if (compactHeight) Modifier.fillMaxWidth().height(170.dp) else Modifier.weight(0.32f),
                            palette = palette,
                            progress = transferProgress,
                            history = history,
                            noActiveText = t("no_active_transfers"),
                            onClick = { showTransfersModal = true },
                        )

                        val activeNavIndex = when {
                            showFilesModal -> 1
                            showDevicesModal -> 2
                            drawerState.isOpen -> 3
                            else -> 0
                        }
                        OriginalBottomNav(
                            palette = palette,
                            selectedIndex = activeNavIndex,
                            transferLabel = t("nav_transfer"),
                            filesLabel = t("nav_files"),
                            devicesLabel = t("nav_devices"),
                            settingsLabel = t("nav_settings"),
                            onTransfer = {
                                showFilesModal = false
                                showDevicesModal = false
                                if (drawerState.isOpen) scope.launch { drawerState.close() }
                            },
                            onFiles = { showFilesModal = true },
                            onDevices = { showDevicesModal = true },
                            onSettings = { scope.launch { drawerState.open() } },
                        )
                    }
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 56.dp, start = 18.dp, end = 18.dp),
                ) { data ->
                    Surface(
                        modifier = Modifier
                            .widthIn(max = 420.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { data.dismiss() },
                        shape = RoundedCornerShape(16.dp),
                        color = palette.drawerCard.copy(alpha = 0.94f),
                        border = BorderStroke(1.dp, palette.cardBorder),
                        shadowElevation = 0.dp,
                    ) {
                        Text(
                            text = data.visuals.message,
                            color = palette.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
                }
            }

            pendingChallenge?.let { ch ->
                AuthChallengeModal(
                    challenge = ch,
                    palette = palette,
                    tr = { k, a -> AppI18n.tr(this@MainActivity, k, lang, *a) },
                    folderName = folderTitle(activeFolder),
                    canUseBiometrics = canUseBiometrics(),
                    onRoleSelect = { trusted ->
                        val (ok, _) = SecurityManager.resolveChallenge(
                            cid = ch.id,
                            approve = true,
                            trusted = trusted,
                            biometricOk = true,
                        )
                        if (ok && trusted) {
                            store.trustDevice(ch.deviceId)
                        }
                        AppState.setPendingChallenge(null)
                        AppState.bumpDevices()
                    },
                    onBiometricClick = { trusted -> launchBiometricPrompt(ch, lang, trusted) },
                    onPairClick = { code, trusted ->
                        val (ok, status) = SecurityManager.resolveChallenge(
                            cid = ch.id,
                            selectedPair = code,
                            approve = true,
                            trusted = trusted,
                        )
                        if (ok && trusted) {
                            store.trustDevice(ch.deviceId)
                        }
                        AppState.setPendingChallenge(null)
                        if (!ok && status == "mismatch") SecurityManager.registerAuthFailure(ch.ip, ch.deviceId)
                        AppState.bumpDevices()
                    },
                    onDeny = {
                        SecurityManager.resolveChallenge(cid = ch.id, approve = false)
                        if (ch.action == "role_select") {
                            SecurityManager.removeSessionsForIp(ch.ip)
                            scope.launch(Dispatchers.IO) {
                                com.airshare.airshare.server.HttpServer.closeSocketsForIp(ch.ip)
                            }
                            AppState.bumpDevices()
                        } else {
                            SecurityManager.registerChallengeRejection(ch.ip, ch.deviceId)
                        }
                        AppState.setPendingChallenge(null)
                    },
                    onCancel = {
                        SecurityManager.resolveChallenge(cid = ch.id, approve = false, cancelled = true)
                        if (ch.action == "role_select") {
                            SecurityManager.removeSessionsForIp(ch.ip)
                            scope.launch(Dispatchers.IO) {
                                com.airshare.airshare.server.HttpServer.closeSocketsForIp(ch.ip)
                            }
                            AppState.bumpDevices()
                        } else {
                            SecurityManager.registerChallengeRejection(ch.ip, ch.deviceId)
                        }
                        AppState.setPendingChallenge(null)
                    },
                )
            }

            if (showFilesModal) {
                val folders = remember(lang) {
                    listOf(
                        Triple("downloads", t("folder_dl_title"), t("folder_dl_desc")),
                        Triple("camera", t("folder_cam_title"), t("folder_cam_desc")),
                        Triple("documents", t("folder_doc_title"), t("folder_doc_desc")),
                        Triple("all", t("folder_all_title"), t("folder_all_desc")),
                    )
                }
                OriginalModalDialog(
                    palette = palette,
                    title = t("folders_title"),
                    onDismiss = { showFilesModal = false },
                    buttons = {
                        TactileGlassPill(
                            onClick = { showFilesModal = false },
                            palette = palette,
                            accentColor = palette.blue,
                            cornerRadiusDp = 16,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Text(
                                text = t("close"),
                                color = palette.blue,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                ) {
                    Text(t("folders_subtitle"), fontSize = 12.5.sp, color = palette.subtext)
                    LiquidGlassFolderSelector(
                        folders = folders,
                        selectedKey = activeFolder,
                        palette = palette,
                        onSelect = { key ->
                            if (key == "all" && activeFolder != "all") {
                                showFilesModal = false
                                showAllStorageWarn = true
                            } else {
                                store.activeFolderKey = key
                                AppState.setActiveFolder(key)
                                showFilesModal = false
                            }
                        },
                    )
                }
            }

            if (showDevicesModal) {
                val ver = devicesVer
                val (activeDevices, historyDevices) = remember(ver, showDevicesModal, serverRunning) {
                    val activeIps = if (serverRunning) SecurityManager.getActiveSessionIps() else emptySet()
                    val allRecent = store.recentIps
                    val activeFromRecent = allRecent.filter { entry ->
                        entry.substringAfterLast("•").trim() in activeIps
                    }
                    val seenActive = activeFromRecent.map { it.substringAfterLast("•").trim() }.toSet()
                    val extraActive = activeIps.filterNot { it in seenActive }
                    val activeList = activeFromRecent + extraActive
                    val historyList = allRecent.filter { entry ->
                        entry.substringAfterLast("•").trim() !in activeIps
                    }
                    activeList to historyList
                }
                OriginalModalDialog(
                    palette = palette,
                    title = t("devices_title"),
                    onDismiss = { showDevicesModal = false },
                    buttons = {
                        TactileGlassPill(
                            onClick = { showDevicesModal = false },
                            palette = palette,
                            accentColor = palette.blue,
                            cornerRadiusDp = 16,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Text(
                                text = t("close"),
                                color = palette.blue,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                ) {
                    Text(t("devices_subtitle"), fontSize = 12.5.sp, color = palette.subtext)
                    if (activeDevices.isEmpty() && historyDevices.isEmpty()) {
                        Text(t("no_devices_yet"), fontSize = 12.5.sp, color = palette.subtext)
                    } else {
                        if (activeDevices.isNotEmpty()) {
                            Text(
                                text = t("devices_active_section"),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.green,
                            )
                            activeDevices.forEach { entry ->
                                val cleanIp = entry.substringAfterLast("•").trim()
                                val isTrusted = remember(ver, cleanIp) { SecurityManager.isIpTrusted(cleanIp) }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = palette.drawerCard,
                                    border = BorderStroke(1.dp, palette.green.copy(alpha = 0.48f)),
                                    shadowElevation = 0.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(11.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(palette.green),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = entry,
                                                color = palette.text,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Spacer(Modifier.height(8.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            TactileGlassPill(
                                                onClick = {
                                                    val devIds = SecurityManager.getDeviceIdsForIp(cleanIp)
                                                    SecurityManager.setIpTrusted(cleanIp, !isTrusted)
                                                    if (isTrusted) {
                                                        store.revokeDevices(devIds)
                                                    } else {
                                                        store.trustDevices(devIds)
                                                    }
                                                    AppState.bumpDevices()
                                                },
                                                palette = palette,
                                                accentColor = if (isTrusted) palette.green else palette.blue,
                                                selected = isTrusted,
                                                cornerRadiusDp = 14,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(38.dp),
                                            ) {
                                                Text(
                                                    text = if (isTrusted) t("btn_trust") else t("btn_guest"),
                                                    color = if (isTrusted) palette.green else palette.blue,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            TactileGlassPill(
                                                onClick = {
                                                    val deviceIds = SecurityManager.getDeviceIdsForIp(cleanIp)
                                                    SecurityManager.removeSessionsForIp(cleanIp)
                                                    store.revokeDevices(deviceIds)
                                                    scope.launch(Dispatchers.IO) {
                                                        com.airshare.airshare.server.HttpServer.closeSocketsForIp(cleanIp)
                                                    }
                                                    AppState.bumpDevices()
                                                },
                                                palette = palette,
                                                accentColor = palette.red,
                                                selected = false,
                                                cornerRadiusDp = 14,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(38.dp),
                                            ) {
                                                Text(
                                                    text = t("btn_disconnect_dev"),
                                                    color = palette.red,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (historyDevices.isNotEmpty()) {
                            if (activeDevices.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                            }
                            Text(
                                text = t("devices_history_section"),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.subtext.copy(alpha = 0.8f),
                            )
                            historyDevices.forEach { entry ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.drawerCard.copy(alpha = 0.45f),
                                    border = BorderStroke(1.dp, palette.cardBorder.copy(alpha = 0.45f)),
                                    shadowElevation = 0.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(palette.subtext.copy(alpha = 0.45f)),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = entry,
                                            color = palette.subtext.copy(alpha = 0.82f),
                                            fontWeight = FontWeight.Normal,
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (showTransfersModal) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("recent_transfers"),
                    onDismiss = { showTransfersModal = false },
                    buttons = { TextButton(onClick = { showTransfersModal = false }) { Text(t("close"), color = palette.blue) } },
                ) {
                    if (history.isEmpty()) {
                        Text(t("no_transfers_yet"), fontSize = 12.5.sp, color = palette.subtext)
                    } else {
                        history.take(15).forEach { entry ->
                            Text("• $entry", fontSize = 12.sp, color = palette.text)
                        }
                    }
                }
            }

            if (showAutoOffModal) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("menu_auto_off"),
                    compact = true,
                    onDismiss = { showAutoOffModal = false },
                    buttons = { TextButton(onClick = { showAutoOffModal = false }) { Text(t("close"), color = palette.blue) } },
                ) {
                    listOf(0, 15, 30, 60).forEach { mins ->
                        val selected = autoOffMin == mins
                        val label = if (mins == 0) t("auto_off_never") else t("auto_off_min", "m" to mins)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    store.autoOffMinutes = mins
                                    autoOffMin = mins
                                    showAutoOffModal = false
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) palette.pillActive else palette.drawerCard,
                            border = BorderStroke(1.dp, if (selected) palette.green else palette.cardBorder),
                        ) {
                            Text(label, color = palette.text, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp))
                        }
                    }
                }
            }

            if (showLanguageModal) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("lang_title"),
                    compact = true,
                    onDismiss = { showLanguageModal = false },
                    buttons = { TextButton(onClick = { showLanguageModal = false }) { Text(t("close"), color = palette.blue) } },
                ) {
                    Text(t("lang_subtitle"), fontSize = 12.sp, color = palette.subtext)
                    SettingsStore.SUPPORTED_LANGUAGES.forEach { (code, name) ->
                        val selected = lang == code
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    store.language = code
                                    lang = code
                                    showLanguageModal = false
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) palette.pillActive else palette.drawerCard,
                            border = BorderStroke(1.dp, if (selected) palette.green else palette.cardBorder),
                            shadowElevation = 0.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(langFlag(code), fontSize = 16.sp)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = name,
                                    color = palette.text,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
            }

            if (showSecurityModal) {
                var pinInput by remember { mutableStateOf(currentPin) }
                var pinEdited by remember { mutableStateOf(false) }
                var savingPin by remember { mutableStateOf(false) }
                var pinError by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(currentPin) {
                    if (!pinEdited && pinInput.isEmpty() && currentPin.isNotEmpty()) {
                        pinInput = currentPin
                    }
                }
                OriginalModalDialog(
                    palette = palette,
                    title = t("pin_title"),
                    compact = true,
                    onDismiss = { showSecurityModal = false },
                    buttons = {
                        TextButton(onClick = { showSecurityModal = false }) { Text(t("cancel"), color = palette.subtext) }
                        AppleTactileButton(
                            onClick = {
                                val candidate = pinInput.trim()
                                if (SettingsStore.isWeakPin(candidate)) {
                                    pinError = t("pin_weak_error")
                                } else if (!savingPin) {
                                    savingPin = true
                                    scope.launch {
                                        val savedPin = withContext(Dispatchers.IO) {
                                            store.password = candidate
                                            val actual = store.password
                                            SecurityManager.removeAllSessions()
                                            com.airshare.airshare.server.HttpServer.closeAllSockets()
                                            actual
                                        }
                                        currentPin = savedPin
                                        savingPin = false
                                        AppState.bumpDevices()
                                        showSecurityModal = false
                                        AppState.showToast(t("pin_changed_all_disconnected"))
                                    }
                                }
                            },
                            containerColor = palette.green,
                            contentColor = Color.White,
                            modifier = Modifier.height(40.dp),
                        ) {
                            Text(
                                text = t("pin_save"),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                    },
                ) {
                    Text(t("pin_subtitle"), fontSize = 12.5.sp, color = palette.subtext)
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { c -> c in '0'..'9' }.take(12); pinEdited = true; pinError = null },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text(t("pin_new")) },
                    )
                    pinError?.let { Text(it, color = palette.red, fontSize = 12.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        pinInput = SettingsStore.generatePin()
                        pinEdited = true
                        pinError = null
                    }) {
                        Text(t("pin_regenerate"), color = palette.blue)
                    }
                    TextButton(onClick = {
                        if (currentPin.isNotEmpty()) {
                            copyToClipboard("AirShare PIN", currentPin, t("copied_clipboard"), sensitive = true)
                        }
                    }) {
                        Text(t("pin_copy"), color = palette.blue)
                    }
                }
                }
            }

            if (showPortModal) {
                var portInput by remember { mutableStateOf(currentPort.toString()) }
                OriginalModalDialog(
                    palette = palette,
                    title = t("port_title"),
                    compact = true,
                    onDismiss = { showPortModal = false },
                    buttons = {
                        TextButton(onClick = { showPortModal = false }) { Text(t("cancel"), color = palette.subtext) }
                        AppleTactileButton(
                            onClick = {
                                val p = portInput.toIntOrNull()
                                if (p != null && p in 1024..65535) {
                                    val changed = p != currentPort
                                    store.port = p
                                    currentPort = p
                                    if (changed && serverRunning) {
                                        AirShareForegroundService.start(this@MainActivity)
                                    }
                                }
                                showPortModal = false
                            },
                            containerColor = palette.green,
                            contentColor = Color.White,
                            modifier = Modifier.height(40.dp),
                        ) {
                            Text(
                                text = t("port_save"),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                    },
                ) {
                    Text(t("port_subtitle"), fontSize = 12.5.sp, color = palette.subtext)
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                Spacer(Modifier.height(4.dp))
                val portRows = listOf(
                    listOf(8080, 8000, 8888, 3000),
                    listOf(7070, 8765, 9000, 9090),
                )
                portRows.forEach { rowPorts ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowPorts.forEach { preset ->
                            val selected = portInput == preset.toString()
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) palette.green.copy(alpha = 0.22f) else palette.cardBg,
                                border = BorderStroke(1.dp, if (selected) palette.green else palette.cardBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { portInput = preset.toString() },
                            ) {
                                Text(
                                    text = preset.toString(),
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) palette.green else palette.text,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
                }
            }

            if (showAllStorageWarn) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("all_storage_warn_title"),
                    compact = true,
                    onDismiss = { showAllStorageWarn = false },
                    buttons = {
                        TextButton(onClick = { showAllStorageWarn = false }) { Text(t("cancel"), color = palette.subtext) }
                        AppleTactileButton(
                            onClick = {
                                store.activeFolderKey = "all"
                                AppState.setActiveFolder("all")
                                showAllStorageWarn = false
                            },
                            containerColor = palette.green,
                            contentColor = Color.White,
                            modifier = Modifier.height(40.dp),
                        ) {
                            Text(
                                text = t("confirm_allow"),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                    },
                ) {
                    Text(t("all_storage_warn_body"), fontSize = 12.5.sp, color = palette.subtext)
                }
            }

            if (showAllFilesDisclosure) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("all_files_disc_title"),
                    onDismiss = { showAllFilesDisclosure = false },
                    buttons = {
                        TextButton(onClick = { showAllFilesDisclosure = false }) { Text(t("cancel"), color = palette.subtext) }
                        AppleTactileButton(
                            onClick = {
                                showAllFilesDisclosure = false
                                openAllFilesPermissionSettings()
                            },
                            containerColor = palette.green,
                            contentColor = Color.White,
                            modifier = Modifier.height(40.dp),
                        ) {
                            Text(
                                text = t("perm_grant"),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    },
                ) {
                    Text(t("all_files_disc_body"), fontSize = 12.5.sp, color = palette.subtext)
                }
            }

            if (showWifiModal) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("no_wifi_title"),
                    compact = true,
                    onDismiss = { showWifiModal = false },
                    buttons = { TextButton(onClick = { showWifiModal = false }) { Text(t("ok_understand"), color = palette.blue) } },
                ) {
                    Text(t("no_wifi_body"), fontSize = 12.5.sp, color = palette.subtext)
                }
            }

            AppSplashOverlay(visible = showSplash, palette = palette, onDismiss = { showSplash = false })

            if (showHelpModal) {
                OriginalModalDialog(
                    palette = palette,
                    title = t("help_title"),
                    onDismiss = { showHelpModal = false },
                    buttons = {
                        TactileGlassPill(
                            onClick = {
                                runCatching {
                                    startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse("https://jackbrownua.github.io/AirSharePC-/privacy-policy.html"),
                                        ),
                                    )
                                }
                            },
                            palette = palette,
                            accentColor = palette.green,
                            cornerRadiusDp = 16,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Text(
                                text = t("privacy_policy"),
                                color = palette.green,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TactileGlassPill(
                            onClick = { showHelpModal = false },
                            palette = palette,
                            accentColor = palette.blue,
                            cornerRadiusDp = 16,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
                        ) {
                            Text(
                                text = t("close"),
                                color = palette.blue,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                ) {
                    Text(t("help_body"), fontSize = 12.5.sp, color = palette.subtext)
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = palette.green.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, palette.green.copy(alpha = 0.35f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(11.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = palette.green,
                                modifier = Modifier.size(16.dp).padding(top = 1.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = t("help_hotspot_tip"),
                                fontSize = 12.sp,
                                color = palette.text,
                            )
                        }
                    }
                }
            }
        }
    }
}
