package com.museai.container

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.webkit.HttpAuthHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.museai.container.ui.AccountFilter
import com.museai.container.ui.AccountSendStatus
import com.museai.container.ui.AccountStatus
import com.museai.container.ui.AccountSwitcherScreen
import com.museai.container.ui.AddAccountSheet
import com.museai.container.ui.ChatMessage
import com.museai.container.ui.DailyActivityPoint
import com.museai.container.ui.GroupRoutingMode
import com.museai.container.ui.HomeTab
import com.museai.container.ui.HomeTelemetry
import com.museai.container.ui.MessageSender
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseUsageQuota
import com.museai.container.ui.MentionSuggestionBar
import com.museai.container.ui.MuseVaultTheme
import com.museai.container.ui.ProxyMode
import com.museai.container.ui.ProxySettings
import com.museai.container.ui.RegionInfo
import com.museai.container.ui.WebViewWorkspaceScreen
import com.museai.container.ui.WorkspaceGroup
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var accountRepository: AccountRepository
    private lateinit var telemetryCollector: TelemetryCollector
    private val webViewManager = MuseWebViewManager()

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSessionAccountId: String? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val exportAccountsLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(accountRepository.exportAccountsJson().toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "Daftar akun diekspor.", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "Gagal mengekspor: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val importAccountsLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: return@runCatching
                val summary = accountRepository.importAccountsJson(raw)
                if (summary.error != null) {
                    Toast.makeText(this, "Impor gagal: ${summary.error}", Toast.LENGTH_LONG).show()
                } else {
                    accounts = accountRepository.loadAccounts()
                    Toast.makeText(this, "Impor selesai: ${summary.added} ditambah, ${summary.skipped} dilewati.", Toast.LENGTH_LONG).show()
                }
            }.onFailure {
                Toast.makeText(this, "Impor gagal: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val importSessionLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val accountId = pendingSessionAccountId
        if (uri != null && accountId != null) {
            val payload = runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            if (payload.isNullOrBlank()) {
                Toast.makeText(this, "File sesi tidak bisa dibaca.", Toast.LENGTH_LONG).show()
            } else {
                val input = EditText(this).apply {
                    hint = "Passphrase file sesi"
                    setSingleLine(false)
                }
                AlertDialog.Builder(this)
                    .setTitle("Impor Sesi Terenkripsi (eksperimental)")
                    .setMessage("Sesi Muse bisa terikat perangkat/IP. Bila gagal, login ulang manual.")
                    .setView(input)
                    .setPositiveButton("Impor") { _, _ ->
                        val ok = webViewManager.importSessionCookies(accountId, payload, input.text.toString())
                        Toast.makeText(
                            this,
                            if (ok) "Sesi diimpor. Muat ulang akun bila perlu." else "Passphrase salah atau file rusak.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        }
        pendingSessionAccountId = null
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@registerForActivityResult

        val data = result.data
        val uris = parseFileChooserResult(result.resultCode, data)
        callback.onReceiveValue(uris)
    }

    private var accounts by mutableStateOf<List<MuseAccount>>(emptyList())
    private var groups by mutableStateOf<List<WorkspaceGroup>>(emptyList())
    private var relayLog by mutableStateOf<List<String>>(emptyList())
    private var roomMessages by mutableStateOf<List<ChatMessage>>(emptyList())
    private var proxySettings by mutableStateOf(ProxySettings())
    private var autoApproveEnabled by mutableStateOf(false)
    private var autoApproveLog by mutableStateOf<List<AutoApproveLogEntry>>(emptyList())
    private var keepAliveEnabled by mutableStateOf(true)
    private var mentionSuggestions by mutableStateOf<List<MuseAccount>>(emptyList())
    private val relayEchoGuard = mutableMapOf<String, Long>()
    private val relayDedupe = mutableMapOf<String, Long>()
    private var selectedHomeTab by mutableStateOf(HomeTab.ACCOUNTS)
    private var selectedFilter by mutableStateOf(AccountFilter.ALL)
    private var activeAccountId by mutableStateOf<String?>(null)
    private var showAddSheet by mutableStateOf(false)
    private var telemetry by mutableStateOf(HomeTelemetry())
    private var dailyActivity by mutableStateOf<List<DailyActivityPoint>>(emptyList())
    private var cookieAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var warmAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var webViewRenderEpoch by mutableIntStateOf(0)
    private var sessionStartElapsedMs: Long = 0L

    // Bug 1: WebView "Tes IP" hidup di level Activity (addContentView 1x1), bukan di
    // dalam pohon Compose — WebView interop di dalam Compose memutihkan seluruh subtree.
    private var proxyTestWebView: WebView? = null
    private var proxyTestResult by mutableStateOf<String?>(null)
    private var proxyTestInProgress by mutableStateOf(false)

    // Bug 2: kontainer tersembunyi untuk warm WebView anggota room + notifikasi relay per room.
    private var hiddenWarmContainer: FrameLayout? = null
    private var roomRelayNotices by mutableStateOf<Map<String, String>>(emptyMap())

    // Bug 1 & 3: status kesiapan nyata per akun + region terukur per akun.
    private var roomSendStatus by mutableStateOf<Map<String, AccountSendStatus>>(emptyMap())
    private val activeBroadcastRooms = mutableSetOf<String>()
    private val roomReplyCounts = mutableMapOf<String, MutableMap<String, Int>>()
    private lateinit var updateChecker: UpdateChecker
    private var updateStatus by mutableStateOf("")
    private var updateApkReady by mutableStateOf(false)
    private var pendingUpdateApk: File? = null
    private var pendingUpdateRelease: ReleaseInfo? = null
    private var accountRegions by mutableStateOf<Map<String, RegionInfo>>(emptyMap())
    private val regionApplied = mutableSetOf<String>()

    // Dev-only: paksa profil region tanpa butuh exit IP region tsb.
    // Dipakai menguji wiring TZ/locale/Accept-Language ke dalam WebView:
    //   adb shell am start -n com.museai.container/.MainActivity --es forceRegion US
    // Hanya aktif bila extra dikirim; rilis normal tidak berubah.
    private var forceRegionCountry: String? = null

    private fun readDevRegionOverride(intent: Intent?) {
        forceRegionCountry = intent?.getStringExtra("forceRegion")
            ?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        if (forceRegionCountry != null) {
            // Aktifkan WebView DevTools (CDP) hanya dalam mode dev ini.
            runCatching { WebView.setWebContentsDebuggingEnabled(true) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readDevRegionOverride(intent)

        enableHighRefreshRate()
        configureSystemBars(isHome = true)

        accountRepository = AccountRepository(this)
        telemetryCollector = TelemetryCollector(this)
        updateChecker = UpdateChecker(this)
        accounts = accountRepository.loadAccounts()
        groups = accountRepository.loadGroups()
        roomMessages = accountRepository.loadMessages().map { it.copy(text = cleanDisplayText(it.text)) }
        proxySettings = accountRepository.loadProxySettings()
        autoApproveEnabled = accountRepository.loadAutoApproveEnabled()
        autoApproveLog = accountRepository.loadAutoApproveLog()
        keepAliveEnabled = accountRepository.loadKeepAliveEnabled()
        webViewManager.setAutoApproveEnabled(autoApproveEnabled)
        webViewManager.onAutoApproveEvent = ::handleAutoApproveEvent
        webViewManager.onRelayDiagnostic = { detail ->
            appendRelayLog("Diagnostik WebView: $detail")
        }
        AutoProxy.start(this)
        if (intent?.getBooleanExtra("forceDirect", false) == true) {
            // Dev: matikan proxy agar uji TZ/locale tidak bergantung exit IP region.
            AutoProxy.useManual(ProxySettings(enabled = false))
        }
        dailyActivity = accountRepository.loadRecentDailyActivity()
        MuseNotificationHelper.ensureChannels(this)
        requestNotificationPermissionIfNeeded()
        MuseKeepAliveService.startIfEnabled(this)
        if (keepAliveEnabled && !accountRepository.loadBatteryPromptDone()) {
            accountRepository.saveBatteryPromptDone(true)
            window.decorView.post { offerIgnoreBatteryOptimizations() }
        }
        handleNotificationIntent(intent)

        if (!webViewManager.isMultiProfileSupported) {
            Toast.makeText(
                this,
                "WebView perangkat tidak mendukung Multi-Profile terisolasi.",
                Toast.LENGTH_LONG
            ).show()
        }

        setContent {
            MuseVaultTheme {
                val activeAccount = accounts.firstOrNull { it.id == activeAccountId }

                LaunchedEffect(activeAccountId, selectedHomeTab) {
                    configureSystemBars(isHome = activeAccountId == null)
                    if (activeAccountId == null) {
                        val isTelemetryTab = selectedHomeTab != HomeTab.ACCOUNTS
                        refreshTelemetry(probeNetwork = telemetry.museOnline == null, checkCookies = true)
                        if (isTelemetryTab) {
                            while (activeAccountId == null && selectedHomeTab != HomeTab.ACCOUNTS) {
                                delay(5000L)
                                refreshTelemetry(probeNetwork = false, checkCookies = false)
                            }
                        }
                    }
                }

                if (activeAccount == null) {
                    AccountSwitcherScreen(
                        accounts = accounts,
                        groups = groups,
                        relayLog = relayLog,
                        selectedHomeTab = selectedHomeTab,
                        selectedFilter = selectedFilter,
                        telemetry = telemetry,
                        dailyActivity = dailyActivity,
                        warmAccountIds = warmAccountIds,
                        cookieAccountIds = cookieAccountIds,
                        roomSendStatus = roomSendStatus,
                        accountRegions = accountRegions,
                        onHomeTabSelected = { selectedHomeTab = it },
                        onFilterSelected = { selectedFilter = it },
                        onRefreshTelemetry = { refreshTelemetry(probeNetwork = true, checkCookies = true) },
                        onOpenAccount = { target -> openAccount(target) },
                        onAddAccountClick = { showAddSheet = true },
                        onRenameAccount = { target, newLabel -> renameAccount(target, newLabel) },
                        onResetSession = { target -> resetAccountSession(target) },
                        onDeleteAccount = { target -> deleteAccount(target) },
                        onCloseWarmTab = { target -> closeWarmTab(target) },
                        onCloseAllWarmTabs = { closeAllWarmTabs() },
                        onCreateGroup = { memberIds -> createGroup(memberIds) },
                        onToggleGroupMember = { groupId, accountId -> toggleGroupMember(groupId, accountId) },
                        onToggleGroupRelay = { groupId -> toggleGroupRelay(groupId) },
                        onDeleteGroup = { groupId -> deleteGroup(groupId) },
                        roomMessages = roomMessages.groupBy { it.roomId },
                        onSendRoomMessage = { roomId, recipientId, text ->
                            sendRoomMessage(roomId, recipientId, text)
                        },
                        proxySettings = proxySettings,
                        onSaveProxySettings = { settings ->
                            val manual = settings.copy(mode = ProxyMode.MANUAL)
                            proxySettings = manual
                            accountRepository.saveProxySettings(manual)
                            AutoProxy.useManual(manual)
                        },
                        onUseAutoProxy = {
                            val auto = proxySettings.copy(mode = ProxyMode.AUTO)
                            proxySettings = auto
                            accountRepository.saveProxySettings(auto)
                            AutoProxy.useAuto(this)
                        },
                        proxyTestResult = proxyTestResult,
                        proxyTestInProgress = proxyTestInProgress,
                        onRequestProxyTest = { runProxyIpTest() },
                        roomRelayNotices = roomRelayNotices,
                        onWarmRoomMembers = { memberIds -> warmRoomMembers(memberIds) },
                        autoApproveEnabled = autoApproveEnabled,
                        autoApproveLog = autoApproveLog,
                        onToggleAutoApprove = { enabled ->
                            autoApproveEnabled = enabled
                            accountRepository.saveAutoApproveEnabled(enabled)
                            webViewManager.setAutoApproveEnabled(enabled)
                        },
                        keepAliveEnabled = keepAliveEnabled,
                        onToggleKeepAlive = { enabled ->
                            keepAliveEnabled = enabled
                            accountRepository.saveKeepAliveEnabled(enabled)
                            if (enabled) {
                                requestNotificationPermissionIfNeeded()
                                MuseKeepAliveService.startIfEnabled(this)
                                offerIgnoreBatteryOptimizations()
                            } else {
                                MuseKeepAliveService.stop(this)
                            }
                        },
                        onApprovalAction = { target, index, allow ->
                            webViewManager.approvalAction(target.id, index, allow) { ok, detail ->
                                val verb = if (allow) "disetujui" else "ditolak"
                                val text = if (ok) {
                                    "Approval $verb untuk ${accountLabel(target.id)}."
                                } else {
                                    "Approval gagal: ${plainReason(detail)}"
                                }
                                Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                                if (ok) {
                                    webViewManager.syncSettingsNow(target.id, force = false)
                                }
                            }
                        },
                        onSyncQuota = { target ->
                            webViewManager.syncQuotaNow(target.id)
                            Toast.makeText(this, "Memperbarui kuota ${target.label}...", Toast.LENGTH_SHORT).show()
                        },
                        onExportAccounts = { exportAccountsLauncher.launch("muse-accounts-export.json") },
                        onImportAccounts = { importAccountsLauncher.launch(arrayOf("application/json", "text/plain")) },
                        onImportSession = { target ->
                            pendingSessionAccountId = target.id
                            importSessionLauncher.launch(arrayOf("application/octet-stream", "application/json", "text/plain"))
                        },
                        updateStatus = updateStatus,
                        updateReady = updateApkReady,
                        onCheckUpdate = { checkForUpdates() },
                        onInstallUpdate = { installPendingUpdate() }
                    )

                    if (showAddSheet) {
                        AddAccountSheet(
                            suggestedLabel = accountRepository.nextSuggestedLabel(accounts),
                            onDismiss = { showAddSheet = false },
                            onCreateAndOpen = { label, accentId ->
                                showAddSheet = false
                                createAndOpenAccount(label, accentId)
                            }
                        )
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                    WebViewWorkspaceScreen(
                        activeAccount = activeAccount,
                        allAccounts = accounts,
                        renderEpoch = webViewRenderEpoch,
                        webViewFactory = { context, account, onProgressChanged ->
                            obtainWebView(context, account, onProgressChanged).also {
                                warmAccountIds = webViewManager.warmAccountIds
                            }
                        },
                        onBackToAccounts = { returnToHome() },
                        onSwitchAccount = { nextAccount -> openAccount(nextAccount) },
                        onSyncUsage = { webView ->
                            webViewManager.scanUsageNow(webView)
                        },
                        onWebAction = { testId ->
                            webViewManager.triggerWebAction(activeAccount.id, testId)
                        }
                    )
                        MentionSuggestionBar(
                            suggestions = mentionSuggestions,
                            onSelect = { selectMention(it) },
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val currentId = activeAccountId
        if (currentId != null) {
            if (sessionStartElapsedMs == 0L) {
                sessionStartElapsedMs = SystemClock.elapsedRealtime()
            }
            webViewManager.resumeActiveWebView(currentId)
        } else {
            refreshTelemetry(probeNetwork = false, checkCookies = true)
        }
    }

    override fun onPause() {
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        // Auto Approve / latar belakang perlu WebView warm tetap hidup saat app background.
        if (!autoApproveEnabled && !keepAliveEnabled) {
            webViewManager.pauseAllWebViews()
        }
        super.onPause()
    }

    private fun refreshTelemetry(probeNetwork: Boolean, checkCookies: Boolean = true) {
        lifecycleScope.launch {
            warmAccountIds = webViewManager.warmAccountIds
            val detectedCookies = if (checkCookies) {
                webViewManager.accountsWithCookies(accounts.map { it.id }).also {
                    cookieAccountIds = it
                }
            } else {
                cookieAccountIds
            }
            if (checkCookies) {
                dailyActivity = accountRepository.loadRecentDailyActivity()
            }

            val snapshot = withContext(Dispatchers.IO) {
                telemetryCollector.collectLocalSnapshot(
                    multiProfileSupported = webViewManager.isMultiProfileSupported,
                    warmWebViewCount = webViewManager.warmCount,
                    cookieProfileCount = detectedCookies.size,
                    previous = telemetry
                )
            }
            telemetry = if (probeNetwork) snapshot.copy(isProbing = true) else snapshot

            if (probeNetwork) {
                telemetry = telemetryCollector.probeMuseEndpoint(telemetry)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun enableHighRefreshRate() {
        runCatching {
            val currentDisplay: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display ?: windowManager.defaultDisplay
            } else {
                windowManager.defaultDisplay
            } ?: return

            val currentMode = currentDisplay.mode ?: return
            val bestMode = currentDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return

            if (bestMode.modeId != currentMode.modeId) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun configureSystemBars(isHome: Boolean) {
        if (isHome) {
            window.statusBarColor = 0xFF1D4ED8.toInt()
            window.navigationBarColor = 0xFFF3F4F7.toInt()
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = true
            }
        } else {
            val obsidian = 0xFF060A07.toInt()
            window.statusBarColor = obsidian
            window.navigationBarColor = obsidian
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    private fun checkForUpdates() {
        if (!::updateChecker.isInitialized) return
        updateChecker.check { state ->
            updateStatus = state.message
            updateApkReady = state.apkFile != null || state.pendingRelease != null
            pendingUpdateApk = state.apkFile
            pendingUpdateRelease = state.pendingRelease
        }
    }

    private fun installPendingUpdate() {
        val apk = pendingUpdateApk
        if (apk == null || !apk.exists()) {
            val release = pendingUpdateRelease
            if (release != null) {
                updateChecker.downloadAndPrepare(release) { state ->
                    updateStatus = state.message
                    updateApkReady = state.apkFile != null
                    pendingUpdateApk = state.apkFile
                    pendingUpdateRelease = state.pendingRelease
                    if (state.apkFile != null) {
                        pendingUpdateApk = state.apkFile
                        proceedInstall(state.apkFile)
                    }
                }
            } else {
                updateStatus = "File update tidak ditemukan, tekan Cek Update."
                updateApkReady = false
            }
            return
        }
        proceedInstall(apk)
    }

    private fun proceedInstall(apk: File) {
        if (!apk.exists()) {
            updateStatus = "File update tidak ditemukan, cek ulang."
            updateApkReady = false
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            updateStatus = "Izinkan pemasangan dari aplikasi ini, lalu tekan Pasang Update lagi."
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }
        updateChecker.install(apk)
    }

    private fun returnToHome() {
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        if (!autoApproveEnabled) {
            webViewManager.pauseAllWebViews()
        }
        activeAccountId = null
        refreshTelemetry(probeNetwork = true, checkCookies = true)
    }

    /** Buat/ambil WebView akun beserta semua callback event. Dipakai oleh workspace dan auto-warm room. */
    private fun obtainWebView(
        context: Context,
        account: MuseAccount,
        onProgressChanged: (Int) -> Unit
    ): WebView {
        webViewManager.setAccountEventCallbacks(
            accountId = account.id,
            onIdentityDetected = { name ->
                updateAccountField(account.id) { it.copy(detectedName = name) }
            },
            onSessionStatus = { vmState, vmName, expired ->
                updateAccountField(account.id) {
                    it.copy(
                        vmState = vmState ?: it.vmState,
                        vmName = vmName ?: it.vmName,
                        sessionExpired = expired
                    )
                }
            },
            onIncomingMessage = { text -> handleIncomingMessage(account.id, text) },
            onOutgoingMessage = { text -> handleOutgoingMessage(account.id, text) },
            onMentionQuery = { active, query -> updateMentionSuggestions(account.id, active, query) },
            onApprovalsUpdated = { count ->
                updateAccountField(account.id) { it.copy(pendingApprovalsCount = count) }
            },
            onScheduledTasksUpdated = { tasks ->
                updateAccountField(account.id) { it.copy(scheduledTasks = tasks) }
            },
            onServiceBadges = { badges ->
                updateAccountField(account.id) { it.copy(serviceBadges = badges) }
            },
            onApprovalsDetailed = { items ->
                updateAccountField(account.id) {
                    it.copy(pendingApprovals = items, pendingApprovalsCount = items.size)
                }
            }
        )
        return webViewManager.getOrCreateWebView(
            context = context,
            account = account,
            onProgressChanged = onProgressChanged,
            onUsageCaptured = { captured, isManual ->
                handleUsageCaptured(account.id, captured, showToast = isManual)
            },
            onUsageSyncFailed = {
                Toast.makeText(
                    this@MainActivity,
                    "Pastikan akun sudah login di muse.ai untuk sync kuota.",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onRendererGone = {
                warmAccountIds = webViewManager.warmAccountIds
                if (activeAccountId == account.id) {
                    webViewRenderEpoch++
                }
            },
            onShowFileChooser = ::launchFileChooser
        )
    }

    /** Kontainer transparan di level Activity agar WebView warm tetap hidup tanpa whitening Compose.
     *  Ukuran penuh (bukan 1x1) supaya halaman Muse benar-benar ter-layout dan composer punya ukuran;
     *  alpha 0 + anak INVISIBLE = tidak menggambar, tidak menangkap sentuhan. */
    private fun warmContainer(): FrameLayout {
        hiddenWarmContainer?.let { return it }
        val container = FrameLayout(this).apply {
            alpha = 0f
            visibility = View.INVISIBLE
            isClickable = false
            isFocusable = false
        }
        addContentView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        hiddenWarmContainer = container
        return container
    }

    /**
     * Bug 2 auto-warm: buka semua WebView anggota room yang belum warm supaya injectMessage punya target.
     * WebView non-aktif di-attach ke kontainer tersembunyi (level Activity) agar halaman + observer tetap jalan.
     */
    private fun warmRoomMembers(memberIds: List<String>) {
        if (memberIds.isEmpty()) return
        val container = warmContainer()
        memberIds.forEach { id ->
            val account = accounts.firstOrNull { it.id == id } ?: return@forEach
            val existing = webViewManager.peekWebView(id)
            if (existing == null) {
                val webView = obtainWebView(this, account) {}
                webView.visibility = View.VISIBLE
                container.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                if (webView.url.isNullOrBlank() || webView.url == "about:blank") {
                    webView.loadUrl(account.targetUrl)
                }
            } else if (existing.parent == null) {
                container.addView(existing, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
        webViewManager.resumeWarmWebViews()
        warmAccountIds = webViewManager.warmAccountIds
        probeRoomMembers(memberIds)
    }

    /**
     * Ukur kesiapan nyata (loaded/landing/error) + region (exit IP/country/TZ/locale)
     * tiap akun dari dalam WebView-nya. Status "siap" hanya bila composer benar-benar ada.
     */
    private fun probeRoomMembers(memberIds: List<String>) {
        val forcedProfile = forceRegionCountry?.let { MuseRegion.profileFor(it) }
        memberIds.forEach { id ->
            webViewManager.probeReadiness(id) { status ->
                roomSendStatus = roomSendStatus + (
                    id to AccountSendStatus(role = status, label = accountLabel(id))
                )
            }
            if (forcedProfile != null) {
                // Dev: paksa profil region (mis. US) walau exit IP nyata bukan region itu.
                webViewManager.applyRegion(id, forcedProfile)
            }
            webViewManager.probeRegion(id) { info ->
                accountRegions = accountRegions + (id to info)
                val profile = MuseRegion.profileFor(info.country)
                if (profile != null && info.country != "ID" && regionApplied.add(id)) {
                    webViewManager.applyRegion(id, profile)
                }
            }
        }
        if (forcedProfile != null) {
            // Script region baru saja dievaluasi; baca ulang agar panel menampilkan nilai terpasang.
            lifecycleScope.launch {
                delay(900L)
                memberIds.forEach { id ->
                    webViewManager.probeRegion(id) { info ->
                        accountRegions = accountRegions + (id to info)
                    }
                }
            }
        }
    }

    /** Event Auto Approve dari WebView (bridge JS). Simpan 20 entri terakhir, tanpa kirim ke server. */
    private fun handleAutoApproveEvent(accountId: String, event: org.json.JSONObject) {
        val action = event.optString("action", "")
        if (action.isEmpty() || action == "idle") return
        val entry = AutoApproveLogEntry(
            tsMillis = System.currentTimeMillis(),
            accountId = accountId,
            accountLabel = accountLabel(accountId),
            action = action,
            label = event.optString("label", ""),
            summary = event.optString("summary", event.optString("text", ""))
        )
        autoApproveLog = (autoApproveLog + entry).takeLast(AutoApprove.MAX_LOG_ENTRIES)
        accountRepository.saveAutoApproveLog(autoApproveLog)
    }

    private fun plainReason(detail: String): String = when {
        detail.startsWith("no-composer") -> "room belum terbuka (belum login?)"
        detail == "webview-not-warm" -> "WebView belum siap"
        detail == "not-confirmed" -> "pesan tidak muncul di DOM setelah kirim"
        detail == "empty-result" -> "halaman tidak merespons"
        detail.startsWith("fail:") -> detail.removePrefix("fail:").trim().ifEmpty { "gagal" }
        else -> detail.ifEmpty { "gagal" }
    }

    // ---- Bug 1: tes exit IP proxy di WebView level Activity (bukan di dalam Compose) ----

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureProxyTestWebView(): WebView {
        proxyTestWebView?.let { return it }
        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            visibility = View.INVISIBLE
            webViewClient = object : WebViewClient() {
                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: HttpAuthHandler?,
                    host: String?,
                    realm: String?
                ) {
                    if (handler != null && AppProxy.username.isNotEmpty()) {
                        handler.proceed(AppProxy.username, AppProxy.password)
                    } else {
                        super.onReceivedHttpAuthRequest(view, handler, host, realm)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!proxyTestInProgress) return
                    view?.evaluateJavascript("document.body.innerText") { result ->
                        val ip = result?.trim()?.trim('"')?.trim()
                        proxyTestResult = if (!ip.isNullOrEmpty() && ip != "null") {
                            "Exit IP saat ini: $ip"
                        } else {
                            "Tes IP gagal (tidak ada respons)."
                        }
                        proxyTestInProgress = false
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        proxyTestResult = "Tes IP gagal: ${error?.description ?: "koneksi error"}"
                        proxyTestInProgress = false
                    }
                }
            }
        }
        addContentView(webView, ViewGroup.LayoutParams(1, 1))
        proxyTestWebView = webView
        return webView
    }

    private fun runProxyIpTest() {
        proxyTestInProgress = true
        proxyTestResult = null
        ensureProxyTestWebView().loadUrl("https://api.ipify.org/?t=${SystemClock.elapsedRealtime()}")
    }

    private fun flushActiveSessionDuration() {
        val currentId = activeAccountId ?: return
        if (sessionStartElapsedMs <= 0L) return

        val elapsedSeconds = ((SystemClock.elapsedRealtime() - sessionStartElapsedMs) / 1000L)
            .coerceAtLeast(0L)
        sessionStartElapsedMs = 0L
        if (elapsedSeconds == 0L) return

        val updated = accounts.map { item ->
            if (item.id == currentId) {
                item.copy(totalSessionSeconds = item.totalSessionSeconds + elapsedSeconds)
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    private fun openAccount(account: MuseAccount) {
        if (activeAccountId != null && activeAccountId != account.id) {
            flushActiveSessionDuration()
        }

        val nowMs = System.currentTimeMillis()
        val updated = accounts.map { item ->
            if (item.id == account.id) {
                item.copy(
                    status = AccountStatus.ACTIVE,
                    lastOpenedText = accountRepository.formatOpenedTimestamp(),
                    openCount = item.openCount + 1,
                    lastOpenedEpochMs = nowMs,
                    unreadCount = 0
                )
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
        accountRepository.recordDailyOpen()
        dailyActivity = accountRepository.loadRecentDailyActivity()
        sessionStartElapsedMs = SystemClock.elapsedRealtime()
        activeAccountId = account.id
        mentionSuggestions = emptyList()
    }

    private fun createAndOpenAccount(label: String, accentId: String) {
        val nowMs = System.currentTimeMillis()
        val newAccount = MuseAccount(
            id = accountRepository.newProfileId(),
            label = label,
            status = AccountStatus.ACTIVE,
            accentId = accentId,
            lastOpenedText = accountRepository.formatOpenedTimestamp(),
            openCount = 1,
            lastOpenedEpochMs = nowMs
        )
        val updated = accounts + newAccount
        accounts = updated
        accountRepository.saveAccounts(updated)
        accountRepository.recordDailyOpen()
        dailyActivity = accountRepository.loadRecentDailyActivity()
        sessionStartElapsedMs = SystemClock.elapsedRealtime()
        activeAccountId = newAccount.id
    }

    private fun renameAccount(account: MuseAccount, newLabel: String) {
        val updated = accounts.map { item ->
            if (item.id == account.id) item.copy(label = newLabel) else item
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    private fun resetAccountSession(account: MuseAccount) {
        if (activeAccountId == account.id) {
            flushActiveSessionDuration()
            activeAccountId = null
        }
        webViewManager.resetOrDeleteProfile(account.id)
        warmAccountIds = webViewManager.warmAccountIds
        val updated = accounts.map { item ->
            if (item.id == account.id) {
                item.copy(
                    status = AccountStatus.NEW,
                    lastOpenedText = "Sesi direset",
                    usageQuota = null
                )
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
        refreshTelemetry(probeNetwork = false, checkCookies = true)
    }

    private fun handleUsageCaptured(
        accountId: String,
        captured: MuseUsageQuota,
        showToast: Boolean
    ) {
        val target = accounts.firstOrNull { it.id == accountId } ?: return
        val normalized = captured.copy(syncedAtText = accountRepository.formatSyncTimestamp())
        val previous = target.usageQuota
        val valuesChanged = previous == null ||
            previous.planName != normalized.planName ||
            previous.weeklyUsedPercent != normalized.weeklyUsedPercent ||
            previous.weeklyResetText != normalized.weeklyResetText ||
            previous.additionalUsedPercent != normalized.additionalUsedPercent ||
            previous.additionalLeftText != normalized.additionalLeftText ||
            previous.additionalPermanent != normalized.additionalPermanent

        val updated = accounts.map { item ->
            if (item.id == accountId) item.copy(usageQuota = normalized) else item
        }
        accounts = updated
        accountRepository.saveAccounts(updated)

        if (showToast) {
            val parts = buildList {
                normalized.weeklyUsedPercent?.let { add("Weekly $it%") }
                normalized.additionalUsedPercent?.let { add("Extra $it%") }
            }.joinToString(" • ")
            val suffix = if (parts.isNotEmpty()) ": $parts" else ""
            Toast.makeText(
                this,
                "Kuota ${target.label} tersimpan$suffix",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun deleteAccount(account: MuseAccount) {
        if (activeAccountId == account.id) {
            sessionStartElapsedMs = 0L
            activeAccountId = null
        }
        webViewManager.resetOrDeleteProfile(account.id)
        warmAccountIds = webViewManager.warmAccountIds
        val updated = accounts.filterNot { it.id == account.id }
        accounts = updated
        accountRepository.saveAccounts(updated)
        refreshTelemetry(probeNetwork = false, checkCookies = true)
    }

    private fun closeWarmTab(account: MuseAccount) {
        webViewManager.destroyWebView(account.id, clearCache = false)
        warmAccountIds = webViewManager.warmAccountIds
        refreshTelemetry(probeNetwork = false, checkCookies = false)
    }

    private fun closeAllWarmTabs() {
        webViewManager.destroyAll()
        warmAccountIds = webViewManager.warmAccountIds
        refreshTelemetry(probeNetwork = false, checkCookies = false)
    }

    private fun launchFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams
    ): Boolean {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = filePathCallback

        val intent = runCatching {
            fileChooserParams.createIntent().apply {
                if (fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }
        }.getOrElse {
            pendingFileCallback = null
            filePathCallback.onReceiveValue(null)
            return false
        }

        return runCatching {
            fileChooserLauncher.launch(intent)
            true
        }.getOrElse {
            pendingFileCallback = null
            filePathCallback.onReceiveValue(null)
            false
        }
    }

    private fun parseFileChooserResult(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null

        val clipData = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            return Array(clipData.itemCount) { index ->
                clipData.getItemAt(index).uri
            }
        }
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readDevRegionOverride(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val targetAccountId = intent?.getStringExtra(MuseNotificationHelper.EXTRA_ACCOUNT_ID) ?: return
        val target = accounts.firstOrNull { it.id == targetAccountId } ?: return
        openAccount(target)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun offerIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        }
    }

    // ---- Workspace group relay (prototype) ----

    private fun createGroup(memberIds: List<String>) {
        if (memberIds.size < 2) return
        val group = WorkspaceGroup(
            id = accountRepository.newGroupId(),
            name = "Grup ${groups.size + 1}",
            memberIds = memberIds,
            routingMode = GroupRoutingMode.OFF
        )
        groups = groups + group
        persistGroups()
        appendRelayLog("Grup dibuat: ${memberIds.size} akun")
    }

    private fun toggleGroupMember(groupId: String, accountId: String) {
        groups = groups.map { group ->
            if (group.id != groupId) return@map group
            val members = if (accountId in group.memberIds) {
                group.memberIds - accountId
            } else {
                group.memberIds + accountId
            }
            group.copy(memberIds = members)
        }
        persistGroups()
    }

    private fun toggleGroupRelay(groupId: String) {
        groups = groups.map { group ->
            if (group.id != groupId) return@map group
            val next = if (group.isRelayEnabled) GroupRoutingMode.OFF else GroupRoutingMode.RELAY
            appendRelayLog("Grup ${if (next == GroupRoutingMode.RELAY) "terhubung" else "dilepas"}: ${group.name}")
            group.copy(routingMode = next)
        }
        persistGroups()
    }

    private fun deleteGroup(groupId: String) {
        groups = groups.filterNot { it.id == groupId }
        persistGroups()
    }

    private fun persistGroups() {
        accountRepository.saveGroups(groups)
    }

    private fun accountLabel(accountId: String): String {
        val account = accounts.firstOrNull { it.id == accountId } ?: return "Muse"
        return account.detectedName?.takeIf { it.isNotBlank() } ?: account.label
    }

    private fun appendRelayLog(message: String) {
        relayLog = (listOf(message) + relayLog).take(12)
    }

    private fun handleOutgoingMessage(sourceId: String, text: String) {
        val clean = cleanDisplayText(text)
        if (clean.isEmpty()) return

        val now = System.currentTimeMillis()

        // Abaikan pesan yang kita suntikkan sendiri ke WebView (broadcast room).
        relayEchoGuard.entries.removeAll { now - it.value > ECHO_GUARD_MS }
        if (relayEchoGuard.containsKey(relayEchoKey(clean))) return

        // Dedupe: keydown capture + DOM fallback bisa melaporkan pesan yang sama.
        val dedupeKey = "$sourceId:${clean.hashCode()}"
        val lastSeen = relayDedupe[dedupeKey] ?: 0L
        if (now - lastSeen < 2500L) return
        relayDedupe[dedupeKey] = now
        relayDedupe.entries.removeAll { now - it.value > 15000L }

        // Pesan yang user ketik langsung di composer akun di-mirror ke feed room
        // (tanpa broadcast ulang; broadcast hanya dari composer room).
        val memberRooms = roomsForAccount(sourceId)
        if (memberRooms.isEmpty()) return
        appendRoomMessages(
            memberRooms.map { roomId ->
                ChatMessage(
                    id = accountRepository.newMessageId(),
                    roomId = roomId,
                    senderType = MessageSender.USER,
                    senderAccountId = sourceId,
                    text = clean,
                    tsMillis = now
                )
            }
        )
    }

    /** Balasan assistant dari satu akun masuk ke feed semua room yang memuat akun itu. */
    private fun handleIncomingMessage(accountId: String, text: String) {
        val clean = cleanDisplayText(text)
        if (clean.isEmpty()) return
        val now = System.currentTimeMillis()

        // Sisi Muse kadang merender ulang pesan kita sebagai balasan ("You: ...").
        relayEchoGuard.entries.removeAll { now - it.value > ECHO_GUARD_MS }
        if (relayEchoGuard.containsKey(relayEchoKey(clean))) return

        roomsForAccount(accountId).let { memberRooms ->
            if (memberRooms.isNotEmpty()) {
                memberRooms.forEach { roomId ->
                    val counts = roomReplyCounts.getOrPut(roomId) { mutableMapOf() }
                    counts[accountId] = (counts[accountId] ?: 0) + 1
                    if (roomId !in activeBroadcastRooms) {
                        val summary = counts.entries.joinToString(" · ") { (id, n) -> "${accountLabel(id)}: $n balasan" }
                        setRoomNotice(roomId, "Balasan per akun — $summary")
                    }
                }
                appendRoomMessages(
                    memberRooms.map { roomId ->
                        ChatMessage(
                            id = accountRepository.newMessageId(),
                            roomId = roomId,
                            senderType = MessageSender.MUSE,
                            senderAccountId = accountId,
                            text = clean,
                            tsMillis = now
                        )
                    }
                )
            }
        }

        if (activeAccountId != accountId) {
            updateAccountField(accountId) { it.copy(unreadCount = it.unreadCount + 1) }
            val label = accounts.firstOrNull { it.id == accountId }?.label ?: accountId
            MuseNotificationHelper.showIncomingMessage(this, accountId, label, clean)
        }
    }

    /** User menulis sekali di composer room -> disuntik ke semua anggota (atau satu penerima). */
    private fun sendRoomMessage(roomId: String, recipientId: String?, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        // Klik ganda / retry cepat tidak boleh mengirim dua kali untuk room yang sama.
        if (!activeBroadcastRooms.add(roomId)) return
        val broadcastId = "bc-" + roomId + "-" + System.currentTimeMillis()
        val memberIds = roomMemberIds(roomId)
        if (memberIds.isEmpty()) {
            activeBroadcastRooms.remove(roomId)
            return
        }
        val targetIds = if (recipientId != null && recipientId in memberIds) listOf(recipientId) else memberIds
        roomReplyCounts[roomId] = mutableMapOf()

        // Jangan diam kalau target belum warm: beri tahu langsung di layar room.
        val notWarm = targetIds.filter { it !in warmAccountIds }
        if (notWarm.isNotEmpty()) {
            warmRoomMembers(targetIds)
        }

        // Pastikan halaman room terbuka; muat ulang sekali bila belum "loaded".
        targetIds.forEach { id ->
            webViewManager.probeReadiness(id) { status ->
                roomSendStatus = roomSendStatus + (id to AccountSendStatus(role = status, label = accountLabel(id)))
                if (status == "landing" || status == "error") {
                    accounts.firstOrNull { it.id == id }?.let { acc ->
                        webViewManager.reloadAccount(id, acc.targetUrl)
                        appendRelayLog("${accountLabel(id)}: room belum terbuka, muat ulang sekali")
                    }
                }
            }
        }

        val now = System.currentTimeMillis()
        appendRoomMessages(
            listOf(
                ChatMessage(
                    id = accountRepository.newMessageId(),
                    roomId = roomId,
                    senderType = MessageSender.USER,
                    senderAccountId = "",
                    text = clean,
                    tsMillis = now
                )
            )
        )

        // Anti-loop: tandai teks yang kita suntikkan agar mirror outgoing tidak menggandakan.
        relayEchoGuard[relayEchoKey(clean)] = now
        setRoomNotice(roomId, "Mengirim ke ${targetIds.size} Muse…")

        val outcomes = mutableMapOf<String, String>() // id -> "ok" | alasan
        lifecycleScope.launch {
            delay(700L) // beri waktu reload/probe pertama
            targetIds.forEachIndexed { index, targetId ->
                if (index > 0) delay(450L)
                webViewManager.injectMessage(targetId, clean, broadcastId) { ok, detail ->
                    outcomes[targetId] = if (ok) "ok" else detail
                    val role = when {
                        ok -> "send-ok"
                        detail == "not-confirmed" -> "send-unverified"
                        else -> "send-fail"
                    }
                    roomSendStatus = roomSendStatus + (
                        targetId to AccountSendStatus(
                            role = role,
                            label = accountLabel(targetId),
                            reason = if (ok || detail == "not-confirmed") "" else plainReason(detail)
                        )
                    )
                    if (outcomes.size == targetIds.size) {
                        val fails = targetIds.filter { outcomes[it] != "ok" && outcomes[it] != "not-confirmed" }
                        val unverified = targetIds.filter { outcomes[it] == "not-confirmed" }
                        val sent = targetIds.size - fails.size - unverified.size
                        val header = buildString {
                            append("Terkirim $sent/${targetIds.size}")
                            if (unverified.isNotEmpty()) append(" · tak-terverifikasi ${unverified.size}")
                            if (fails.isNotEmpty()) append(" · gagal ${fails.size}")
                            if (fails.isEmpty() && unverified.isEmpty()) append(" ✓")
                        }
                        val perAccount = targetIds.map { id ->
                            val status = when (outcomes[id]) {
                                "ok" -> "terkirim"
                                "not-confirmed" -> "terkirim-tak-terverifikasi"
                                else -> "GAGAL — ${plainReason(outcomes[id].orEmpty())}"
                            }
                            "${accountLabel(id)}: $status"
                        }
                        // Satu baris per akun di feed (bukan hanya ringkasan / panel Tune).
                        setRoomNotice(roomId, (listOf(header) + perAccount).joinToString("\n"))
                        appendRelayLog("$header — ${perAccount.joinToString("; ")}")
                        activeBroadcastRooms.remove(roomId)
                    }
                }
            }
        }
    }

    private fun setRoomNotice(roomId: String, message: String) {
        roomRelayNotices = roomRelayNotices + (roomId to message)
    }

    private fun appendRoomMessages(additions: List<ChatMessage>) {
        if (additions.isEmpty()) return
        roomMessages = (roomMessages + additions).takeLast(MAX_ROOM_MESSAGES)
        accountRepository.saveMessages(roomMessages)
    }

    private fun roomsForAccount(accountId: String): List<String> =
        buildList {
            groups.filter { accountId in it.memberIds }.forEach { add(it.id) }
            if (accounts.any { it.id == accountId }) add(CONSOLE_ROOM_ID)
        }

    private fun roomMemberIds(roomId: String): List<String> =
        when (roomId) {
            CONSOLE_ROOM_ID -> accounts.map { it.id }
            else -> groups.firstOrNull { it.id == roomId }?.memberIds ?: emptyList()
        }

    private fun updateMentionSuggestions(accountId: String, active: Boolean, query: String) {
        if (!active || activeAccountId != accountId) {
            if (mentionSuggestions.isNotEmpty()) mentionSuggestions = emptyList()
            return
        }
        val group = groups.firstOrNull { it.isRelayEnabled && accountId in it.memberIds }
        val candidateIds = group?.memberIds ?: accounts.map { it.id }
        val q = query.lowercase()
        mentionSuggestions = candidateIds
            .filter { it != accountId }
            .mapNotNull { id -> accounts.firstOrNull { it.id == id } }
            .filter {
                val handle = accountLabel(it.id).lowercase()
                q.isEmpty() || handle.contains(q) || it.label.lowercase().contains(q)
            }
    }

    private fun selectMention(target: MuseAccount) {
        val sourceId = activeAccountId ?: return
        webViewManager.applyMention(sourceId, accountLabel(target.id))
        mentionSuggestions = emptyList()
    }

    private fun relayEchoKey(message: String): String {
        val normalized = normalizeEchoText(message)
        return "${normalized.hashCode()}:${normalized.length}"
    }

    /**
     * Buang prefix yang bocor dari render Muse ("You: ", "User message: ", "Muse: ")
     * agar tidak tampil mentah di bubble chat.
     */
    private fun cleanDisplayText(message: String): String =
        message.trim()
            .replace(Regex("^(?:(?:you|user message|user|muse)\\s*:\\s*)+", RegexOption.IGNORE_CASE), "")
            .trim()

    /**
     * "You: ok" / "User message: Jett" yang di-render ulang Muse harus dianggap
     * sama dengan teks yang kita suntikkan ("ok" / "Jett").
     */
    private fun normalizeEchoText(message: String): String =
        cleanDisplayText(message)
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()

    private fun updateAccountField(accountId: String, transform: (MuseAccount) -> MuseAccount) {
        val updated = accounts.map { if (it.id == accountId) transform(it) else it }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    override fun onDestroy() {
        flushActiveSessionDuration()
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        webViewManager.destroyAll()
        super.onDestroy()
    }

    companion object {
        private const val CONSOLE_ROOM_ID = "console"
        private const val MAX_ROOM_MESSAGES = 300
        private const val ECHO_GUARD_MS = 20000L
    }
}
