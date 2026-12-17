package com.museai.container

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseApprovalItem
import com.museai.container.ui.MuseServiceBadges
import com.museai.container.ui.MuseUsageQuota
import com.museai.container.ui.RegionInfo
import org.json.JSONObject

class MuseWebViewManager {
    private val cachedWebViews = LinkedHashMap<String, WebView>(4, 0.75f, true)
    private val progressCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val usageCallbacks = mutableMapOf<String, (MuseUsageQuota, Boolean) -> Unit>()
    private val syncFailedCallbacks = mutableMapOf<String, () -> Unit>()
    private val rendererGoneCallbacks = mutableMapOf<String, () -> Unit>()
    private val identityCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val sessionStatusCallbacks = mutableMapOf<String, (String?, String?, Boolean) -> Unit>()
    private val incomingMessageCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val outgoingMessageCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val approvalsCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val approvalsDetailCallbacks = mutableMapOf<String, (List<MuseApprovalItem>) -> Unit>()
    private val serviceBadgesCallbacks = mutableMapOf<String, (MuseServiceBadges) -> Unit>()
    private val scheduledTasksCallbacks = mutableMapOf<String, (List<String>) -> Unit>()
    private val mentionQueryCallbacks = mutableMapOf<String, (Boolean, String) -> Unit>()
    private val regionCallbacks = mutableMapOf<String, (RegionInfo) -> Unit>()
    private val regionScriptHandlers = mutableMapOf<String, ScriptHandler>()
    private val sentBroadcastAccounts = mutableMapOf<String, MutableSet<String>>()

    var autoApproveEnabled: Boolean = false
        private set
    var onAutoApproveEvent: ((String, JSONObject) -> Unit)? = null
    var onRelayDiagnostic: ((String) -> Unit)? = null

    fun setAccountEventCallbacks(
        accountId: String,
        onIdentityDetected: (String) -> Unit,
        onSessionStatus: (vmState: String?, vmName: String?, expired: Boolean) -> Unit,
        onIncomingMessage: (String) -> Unit,
        onOutgoingMessage: (String) -> Unit,
        onApprovalsUpdated: (Int) -> Unit,
        onScheduledTasksUpdated: (List<String>) -> Unit,
        onMentionQuery: (active: Boolean, query: String) -> Unit = { _, _ -> },
        onServiceBadges: (MuseServiceBadges) -> Unit = {},
        onApprovalsDetailed: (List<MuseApprovalItem>) -> Unit = {}
    ) {
        identityCallbacks[accountId] = onIdentityDetected
        sessionStatusCallbacks[accountId] = onSessionStatus
        incomingMessageCallbacks[accountId] = onIncomingMessage
        outgoingMessageCallbacks[accountId] = onOutgoingMessage
        approvalsCallbacks[accountId] = onApprovalsUpdated
        scheduledTasksCallbacks[accountId] = onScheduledTasksUpdated
        mentionQueryCallbacks[accountId] = onMentionQuery
        serviceBadgesCallbacks[accountId] = onServiceBadges
        approvalsDetailCallbacks[accountId] = onApprovalsDetailed
    }

    fun syncSettingsNow(accountId: String, force: Boolean = true) {
        val webView = cachedWebViews[accountId] ?: return
        webView.post {
            webView.evaluateJavascript(SETTINGS_AND_APPROVAL_JS, null)
            webView.evaluateJavascript(
                "window.__museSyncSettingsNow && window.__museSyncSettingsNow($force)", null
            )
        }
    }

    fun approvalAction(
        accountId: String,
        index: Int,
        allow: Boolean,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val webView = cachedWebViews[accountId]
        if (webView == null) {
            onResult(false, "webview-not-warm")
            return
        }
        webView.post {
            val requestId = "ap-" + System.currentTimeMillis()
            webView.evaluateJavascript(
                "window.__museApprovalAction && window.__museApprovalAction($index, $allow, ${JSONObject.quote(requestId)})"
            ) { result ->
                val raw = result?.removeSurrounding("\"")?.replace("\\\"", "\"")?.trim().orEmpty()
                onResult(raw == "clicked", raw.ifEmpty { "empty-result" })
            }
        }
    }

    /** Ganti mention parsial (@...) di composer dengan handle penuh yang dipilih user. */
    fun applyMention(accountId: String, handle: String) {
        val webView = cachedWebViews[accountId] ?: return
        val payload = JSONObject.quote("@$handle ")
        val script = MENTION_APPLY_JS.replace("__MUSE_MENTION_HANDLE__", payload)
        webView.post { webView.evaluateJavascript(script, null) }
    }

    /**
     * Menyuntikkan teks ke composer chat Muse pada WebView akun tujuan lalu mengirimnya.
     * Ok HANYA bila pesan terverifikasi muncul di DOM sebagai pesan user; bila tidak,
     * kirim ulang sekali lalu laporkan gagal + alasan.
     */
    fun injectMessage(
        accountId: String,
        text: String,
        broadcastId: String? = null,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val webView = cachedWebViews[accountId]
        if (webView == null) {
            onResult(false, "webview-not-warm")
            return
        }
        if (broadcastId != null) {
            val sent = sentBroadcastAccounts.getOrPut(broadcastId) { mutableSetOf() }
            if (!sent.add(accountId)) {
                onResult(false, "duplicate-blocked")
                return
            }
        }
        injectAndVerify(webView, text, 0, onResult)
    }

    private fun injectAndVerify(
        webView: WebView,
        text: String,
        sendAttempt: Int,
        onResult: (Boolean, String) -> Unit
    ) {
        val payload = JSONObject.quote(text)
        val script = COMPOSER_INJECT_JS.replace("__MUSE_RELAY_TEXT__", payload)
        attemptInject(webView, script, 0) { ok, detail ->
            if (!ok) {
                onResult(false, detail)
                return@attemptInject
            }
            webView.postDelayed({
                val verify = VERIFY_SENT_JS.replace("__MUSE_RELAY_TEXT__", payload)
                webView.evaluateJavascript(verify) { result ->
                    val raw = result?.removeSurrounding("\"")?.replace("\\\"", "\"").orEmpty()
                    if (raw == "confirmed") {
                        onResult(true, "confirmed")
                    } else {
                        // Jangan kirim ulang: verifikasi yang terlambat tidak boleh memicu pesan ganda.
                        webView.postDelayed({
                            webView.evaluateJavascript(verify) { second ->
                                val raw2 = second?.removeSurrounding("\"")?.replace("\\\"", "\"").orEmpty()
                                if (raw2 == "confirmed") onResult(true, "confirmed")
                                else onResult(false, "not-confirmed")
                            }
                        }, VERIFY_SENT_DELAY_MS)
                    }
                }
            }, VERIFY_SENT_DELAY_MS)
        }
    }

    /**
     * Akun cold: halaman baru dimuat, composer belum ada. Coba ulang bertahap
     * (8 x 1,5 dtk) selama composer belum muncul / halaman belum siap.
     */
    private fun attemptInject(
        webView: WebView,
        script: String,
        attempt: Int,
        onResult: (Boolean, String) -> Unit
    ) {
        webView.post {
            webView.evaluateJavascript(script) { result ->
                val raw = result
                    ?.removeSurrounding("\"")
                    ?.replace("\\\"", "\"")
                    ?.replace("\\n", "\n")
                    .orEmpty()
                val retryable = !raw.startsWith("ok") && attempt < MAX_INJECT_ATTEMPTS
                if (retryable) {
                    webView.postDelayed(
                        { attemptInject(webView, script, attempt + 1, onResult) },
                        INJECT_RETRY_DELAY_MS
                    )
                } else {
                    val detail = when {
                        raw.startsWith("ok") -> raw
                        raw.isEmpty() -> "empty-result"
                        raw.startsWith("fail:no-composer") -> "no-composer-after-${attempt + 1}"
                        else -> raw
                    }
                    onResult(detail.startsWith("ok"), detail)
                }
            }
        }
    }

    fun triggerWebAction(accountId: String, testId: String): Boolean {
        val webView = cachedWebViews[accountId] ?: return false
        val safeId = JSONObject.quote(testId)
        webView.post {
            webView.evaluateJavascript(
                "(function(){var el=document.querySelector('[data-testid='+$safeId+']');if(el){el.click();return true;}return false;})()",
                null
            )
        }
        return true
    }

    /**
     * Status kesiapan nyata akun untuk menerima kiriman: "not-warm" | "loaded" | "landing" | "error".
     * "loaded" berarti halaman chat muse.ai termuat dan composer ada — bukan sekadar WebView dibuat.
     */
    fun probeReadiness(accountId: String, onResult: (String) -> Unit) {
        val webView = cachedWebViews[accountId]
        if (webView == null) {
            onResult("not-warm")
            return
        }
        webView.post {
            webView.evaluateJavascript(READINESS_PROBE_JS) { result ->
                val raw = result?.removeSurrounding("\"")?.replace("\\\"", "\"").orEmpty()
                val status = runCatching { JSONObject(raw) }.getOrNull()?.let { obj ->
                    val composer = obj.optBoolean("composer")
                    val login = obj.optBoolean("login")
                    when {
                        composer -> "loaded"
                        login -> "landing"
                        obj.optBoolean("muse") -> "landing"
                        else -> "error"
                    }
                } ?: "error"
                onResult(status)
            }
        }
    }

    /** Muat ulang halaman akun (dipakai bila room belum terbuka sebelum kirim). */
    fun reloadAccount(accountId: String, url: String) {
        val wv = cachedWebViews[accountId] ?: return
        wv.post { wv.loadUrl(url) }
    }

    /** Ukur exit IP + country + timezone + locale dari DALAM halaman akun. */
    fun probeRegion(accountId: String, onResult: (RegionInfo) -> Unit) {
        val webView = cachedWebViews[accountId]
        if (webView == null) {
            onResult(RegionInfo())
            return
        }
        regionCallbacks[accountId] = onResult
        webView.post { webView.evaluateJavascript(REGION_PROBE_JS, null) }
    }

    /**
     * Samakan timezone/locale/Accept-Language WebView akun dengan region exit IP.
     * Dipasang sebagai document-start script agar terbaca sebelum skrip halaman.
     */
    fun applyRegion(accountId: String, profile: MuseRegion.Profile) {
        val webView = cachedWebViews[accountId] ?: return
        webView.post {
            runCatching {
                val m = android.webkit.WebSettings::class.java
                    .getMethod("setAcceptLanguage", String::class.java)
                m.invoke(webView.settings, profile.acceptLanguage)
            }
            val script = MuseRegion.documentStartScript(profile)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                runCatching {
                    regionScriptHandlers.remove(accountId)?.remove()
                    regionScriptHandlers[accountId] = WebViewCompat.addDocumentStartJavaScript(
                        webView, script, setOf("*")
                    )
                }
            }
            // Terapkan juga ke halaman yang SUDAH termuat (deteksi berikutnya pakai nilai baru).
            runCatching { webView.evaluateJavascript(script, null) }
        }
    }

    val isMultiProfileSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    val warmAccountIds: Set<String>
        get() = cachedWebViews.keys.toSet()

    val warmCount: Int
        get() = cachedWebViews.size

    fun peekWebView(accountId: String): WebView? = cachedWebViews[accountId]

    fun resumeWarmWebViews() {
        cachedWebViews.values.forEach { webView ->
            runCatching {
                webView.resumeTimers()
                webView.onResume()
            }
        }
    }

    /** Hidup/matikan Auto Approve di semua WebView warm. OFF = nol klik. */
    fun setAutoApproveEnabled(enabled: Boolean) {
        autoApproveEnabled = enabled
        cachedWebViews.values.forEach { webView ->
            webView.post {
                webView.evaluateJavascript(AutoApprove.AUTO_APPROVE_JS) {
                    webView.evaluateJavascript(AutoApprove.setEnabledScript(enabled), null)
                }
            }
        }
    }

    /** Pemicu segera saat ada approval tertunda (selain ticker 2.5 dtk di halaman). */
    fun tickAutoApprove(accountId: String) {
        if (!autoApproveEnabled) return
        val webView = cachedWebViews[accountId] ?: return
        webView.post {
            webView.evaluateJavascript(
                "window.__museAutoApproveTick && window.__museAutoApproveTick()",
                null
            )
        }
    }

    fun accountsWithCookies(accountIds: List<String>): Set<String> {
        if (!isMultiProfileSupported) return emptySet()
        val store = ProfileStore.getInstance()
        return buildSet {
            accountIds.forEach { id ->
                val hasCookie = runCatching {
                    store.getProfile(id)?.cookieManager?.hasCookies() == true
                }.getOrDefault(false)
                if (hasCookie) add(id)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(
        context: Context,
        account: MuseAccount,
        onProgressChanged: (Int) -> Unit,
        onUsageCaptured: (MuseUsageQuota, isManual: Boolean) -> Unit,
        onUsageSyncFailed: () -> Unit,
        onRendererGone: () -> Unit,
        onShowFileChooser: (
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: WebChromeClient.FileChooserParams
        ) -> Boolean
    ): WebView {
        progressCallbacks[account.id] = onProgressChanged
        usageCallbacks[account.id] = onUsageCaptured
        syncFailedCallbacks[account.id] = onUsageSyncFailed
        rendererGoneCallbacks[account.id] = onRendererGone
        pauseOtherWebViews(exceptId = account.id)

        cachedWebViews[account.id]?.let { existing ->
            (existing.parent as? ViewGroup)?.removeView(existing)
            existing.post {
                existing.resumeTimers()
                existing.onResume()
                existing.requestLayout()
                existing.invalidate()
                if (existing.url.isNullOrBlank() || existing.url == "about:blank") {
                    existing.loadUrl(account.targetUrl)
                } else {
                    existing.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(false)", null)
                }
            }
            return existing
        }

        evictOldestWarmIfNeeded(exceptId = account.id)

        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.id)
        }

        val webView = WebView(context).apply {
            // Assign isolated profile immediately before touching WebSettings or navigation
            configureIsolatedProfile(this, account.id)

            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFF060A07.toInt())
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val wv = v as? WebView ?: return
                    nudgeWebViewPaint(wv)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    (v as? WebView)?.onPause()
                }
            })

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }

            addJavascriptInterface(MuseUsageBridge(account.id), "MuseContainerBridge")

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: return false
                    if (scheme == "https" || scheme == "http") {
                        return false
                    }
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view != null && url?.contains("muse.ai", ignoreCase = true) == true) {
                        view.evaluateJavascript(USAGE_OBSERVER_JS, null)
                    }
                    if (view != null) {
                        view.evaluateJavascript(SETTINGS_AND_APPROVAL_JS) { }
                        view.evaluateJavascript(AutoApprove.AUTO_APPROVE_JS) {
                            view.evaluateJavascript(AutoApprove.setEnabledScript(autoApproveEnabled), null)
                        }
                    }
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: HttpAuthHandler?,
                    host: String?,
                    realm: String?
                ) {
                    // Kredensial proxy HTTP level-app (lihat AppProxy).
                    if (handler != null && AppProxy.username.isNotEmpty()) {
                        handler.proceed(AppProxy.username, AppProxy.password)
                    } else {
                        super.onReceivedHttpAuthRequest(view, handler, host, realm)
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    destroyWebView(account.id, clearCache = false)
                    rendererGoneCallbacks[account.id]?.invoke()
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressCallbacks[account.id]?.invoke(newProgress)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    if (filePathCallback == null || fileChooserParams == null) {
                        return false
                    }
                    return onShowFileChooser(filePathCallback, fileChooserParams)
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                enqueueDownload(
                    context = context,
                    profileId = account.id,
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimetype
                )
            }
        }

        cachedWebViews[account.id] = webView
        return webView
    }

    private fun configureIsolatedProfile(webView: WebView, profileId: String) {
        if (isMultiProfileSupported) {
            val profile = ProfileStore.getInstance().getOrCreateProfile(profileId)
            WebViewCompat.setProfile(webView, profileId)
            profile.cookieManager.setAcceptCookie(true)
            profile.cookieManager.setAcceptThirdPartyCookies(webView, true)
        } else {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
        }
    }

    private fun enqueueDownload(
        context: Context,
        profileId: String,
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            Toast.makeText(
                context,
                "Unduhan skema $scheme belum didukung langsung.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        runCatching {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            // Header Cookie hanya untuk domain muse.ai; CDN/domain lain tidak boleh menerimanya.
            val museHost = uri.host?.lowercase()?.let { it == "muse.ai" || it.endsWith(".muse.ai") } == true
            val cookie = if (!museHost) null else if (isMultiProfileSupported) {
                runCatching { ProfileStore.getInstance().getProfile(profileId) }
                    .getOrNull()
                    ?.cookieManager
                    ?.getCookie(url)
            } else {
                CookieManager.getInstance().getCookie(url)
            }

            val request = DownloadManager.Request(uri).apply {
                setMimeType(mimeType)
                if (!cookie.isNullOrBlank()) {
                    addRequestHeader("Cookie", cookie)
                }
                if (userAgent.isNotBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                setTitle(fileName)
                setDescription("Mengunduh dari Muse AI")
                setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }

            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(context, "Mengunduh $fileName", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Gagal memulai unduhan", Toast.LENGTH_SHORT).show()
        }
    }

    fun pauseOtherWebViews(exceptId: String? = null) {
        cachedWebViews.forEach { (id, webView) ->
            if (id != exceptId) {
                runCatching { webView.onPause() }
            }
        }
    }

    fun pauseAllWebViews() {
        pauseOtherWebViews(exceptId = null)
    }

    fun resumeActiveWebView(accountId: String) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            nudgeWebViewPaint(webView)
        }
    }

    private fun nudgeWebViewPaint(webView: WebView) {
        webView.resumeTimers()
        webView.onResume()
        webView.post {
            webView.requestLayout()
            webView.invalidate()
            webView.evaluateJavascript(
                "(function(){try{requestAnimationFrame(function(){if(document.documentElement){document.documentElement.style.opacity='0.999';requestAnimationFrame(function(){document.documentElement.style.opacity='';});}});}catch(e){}})()",
                null
            )
        }
    }

    private fun evictOldestWarmIfNeeded(exceptId: String) {
        while (cachedWebViews.size >= MAX_WARM_WEBVIEWS) {
            val victim = cachedWebViews.keys.firstOrNull { it != exceptId } ?: break
            destroyWebView(victim, clearCache = false)
        }
    }

    fun flushAllCookies() {
        if (isMultiProfileSupported) {
            val store = ProfileStore.getInstance()
            cachedWebViews.keys.forEach { id ->
                runCatching { store.getProfile(id)?.cookieManager?.flush() }
            }
        } else {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun destroyWebView(profileId: String, clearCache: Boolean = true) {
        progressCallbacks.remove(profileId)
        usageCallbacks.remove(profileId)
        syncFailedCallbacks.remove(profileId)
        rendererGoneCallbacks.remove(profileId)
        regionCallbacks.remove(profileId)
        runCatching { regionScriptHandlers.remove(profileId)?.remove() }
        val webView = cachedWebViews.remove(profileId) ?: return
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        if (clearCache) {
            webView.clearCache(true)
        }
        webView.removeAllViews()
        webView.destroy()
    }

    fun resetOrDeleteProfile(profileId: String) {
        destroyWebView(profileId, clearCache = true)

        if (isMultiProfileSupported) {
            val profileStore = ProfileStore.getInstance()
            val profile = runCatching { profileStore.getProfile(profileId) }.getOrNull()
            if (profile != null) {
                profile.cookieManager.removeAllCookies(null)
                profile.cookieManager.flush()
                profile.webStorage.deleteAllData()
                runCatching { profileStore.deleteProfile(profileId) }
            }
        } else {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    fun destroyAll() {
        val keys = cachedWebViews.keys.toList()
        keys.forEach { destroyWebView(it, clearCache = false) }
    }

    fun scanUsageNow(webView: WebView) {
        webView.evaluateJavascript(USAGE_OBSERVER_JS) {
            webView.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(true)", null)
        }
    }

    /** Impor sesi terenkripsi (eksperimental). Cookie tidak pernah ditulis ke log/plaintext. */
    fun importSessionCookies(accountId: String, encryptedPayload: String, passphrase: String): Boolean {
        val decrypted = SessionCrypto.decrypt(encryptedPayload, passphrase) ?: return false
        val cookies = runCatching { JSONObject(decrypted).optString("cookies", "") }.getOrDefault("")
        if (cookies.isBlank()) return false
        val manager = runCatching {
            if (isMultiProfileSupported) {
                ProfileStore.getInstance().getProfile(accountId)?.cookieManager
            } else null
        }.getOrNull() ?: CookieManager.getInstance()
        cookies.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { pair ->
            manager.setCookie(MuseAccount.MUSE_BASE_URL, pair)
        }
        manager.flush()
        cachedWebViews[accountId]?.post {
            cachedWebViews[accountId]?.reload()
        }
        return true
    }

    fun syncQuotaNow(accountId: String) {
        val webView = cachedWebViews[accountId] ?: return
        webView.post {
            webView.evaluateJavascript(USAGE_OBSERVER_JS, null)
            webView.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(true)", null)
        }
    }

    private inner class MuseUsageBridge(
        private val accountId: String
    ) {
        @JavascriptInterface
        fun onUsageParsed(jsonPayload: String, isManual: Boolean) {
            val parsed = runCatching {
                val obj = JSONObject(jsonPayload)
                MuseUsageQuota(
                    planName = obj.optString("planName", "").trim(),
                    weeklyUsedPercent = if (obj.has("weeklyUsedPercent") && !obj.isNull("weeklyUsedPercent")) {
                        obj.optInt("weeklyUsedPercent").coerceIn(0, 100)
                    } else {
                        null
                    },
                    weeklyResetText = obj.optString("weeklyResetText", "").trim(),
                    additionalUsedPercent = if (obj.has("additionalUsedPercent") && !obj.isNull("additionalUsedPercent")) {
                        obj.optInt("additionalUsedPercent").coerceIn(0, 100)
                    } else {
                        null
                    },
                    additionalLeftText = obj.optString("additionalLeftText", "").trim(),
                    additionalLeftValue = if (obj.has("additionalLeftValue") && !obj.isNull("additionalLeftValue")) {
                        obj.optLong("additionalLeftValue")
                    } else {
                        TokenAmount.parse(obj.optString("additionalLeftText", ""))
                    },
                    additionalPermanent = obj.optBoolean("additionalPermanent", false),
                    syncedAtEpochMs = System.currentTimeMillis()
                )
            }.getOrNull() ?: return

            if (parsed.weeklyUsedPercent == null && parsed.additionalUsedPercent == null) return

            val webView = cachedWebViews[accountId]
            if (webView != null) {
                webView.post {
                    usageCallbacks[accountId]?.invoke(parsed, isManual)
                }
            } else {
                usageCallbacks[accountId]?.invoke(parsed, isManual)
            }
        }

        @JavascriptInterface
        fun onSyncFailed() {
            val webView = cachedWebViews[accountId]
            if (webView != null) {
                webView.post {
                    syncFailedCallbacks[accountId]?.invoke()
                }
            } else {
                syncFailedCallbacks[accountId]?.invoke()
            }
        }

        @JavascriptInterface
        fun onIdentityDetected(name: String) {
            val clean = name.trim()
            if (clean.isEmpty()) return
            postToWebView { identityCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onSessionStatus(vmState: String?, vmName: String?, expired: Boolean) {
            val cleanState = vmState?.trim()?.takeIf { it.isNotEmpty() }
            val cleanName = vmName?.trim()?.takeIf { it.isNotEmpty() }
            postToWebView { sessionStatusCallbacks[accountId]?.invoke(cleanState, cleanName, expired) }
        }

        @JavascriptInterface
        fun onIncomingMessage(preview: String) {
            val clean = preview.trim()
            postToWebView { incomingMessageCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onOutgoingMessage(text: String) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            postToWebView { outgoingMessageCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onMentionQuery(active: Boolean, query: String) {
            val clean = query.trim()
            postToWebView { mentionQueryCallbacks[accountId]?.invoke(active, clean) }
        }

        @JavascriptInterface
        fun onApprovalsUpdated(count: Int) {
            postToWebView { approvalsCallbacks[accountId]?.invoke(count.coerceAtLeast(0)) }
            if (count > 0) {
                tickAutoApprove(accountId)
            }
        }

        @JavascriptInterface
        fun onApprovalsDetailed(payload: String) {
            val items = runCatching {
                val arr = org.json.JSONArray(payload)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(
                            MuseApprovalItem(
                                index = obj.optInt("index", i),
                                title = obj.optString("title", "Approval").take(100),
                                summary = obj.optString("summary", "").take(240)
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
            postToWebView { approvalsDetailCallbacks[accountId]?.invoke(items) }
        }

        @JavascriptInterface
        fun onServiceBadges(payload: String) {
            val obj = runCatching { org.json.JSONObject(payload) }.getOrNull() ?: return
            val badges = MuseServiceBadges(
                devicesCount = obj.optInt("devicesCount", -1),
                otherDevicesText = obj.optString("otherDevicesText", "").trim(),
                whatsappConnected = obj.optBoolean("whatsappConnected", false),
                connectorsConnectedCount = obj.optInt("connectorsConnectedCount", -1),
                walletMethodsCount = obj.optInt("walletMethodsCount", -1),
                secureStoreCount = obj.optInt("secureStoreCount", -1),
                scrapedAtEpochMs = obj.optLong("scrapedAtEpochMs", System.currentTimeMillis())
            )
            postToWebView { serviceBadgesCallbacks[accountId]?.invoke(badges) }
        }

        @JavascriptInterface
        fun onAutoApproveEvent(payload: String) {
            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: return
            postToWebView { onAutoApproveEvent?.invoke(accountId, obj) }
        }

        @JavascriptInterface
        fun onRelayLog(message: String) {
            val clean = message.trim()
            if (clean.isEmpty()) return
            postToWebView { onRelayDiagnostic?.invoke(clean) }
        }

        @JavascriptInterface
        fun onScheduledTasksUpdated(tasksJson: String) {
            val list = runCatching {
                val arr = org.json.JSONArray(tasksJson)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "").trim()
                        if (item.isNotEmpty()) add(item)
                    }
                }
            }.getOrDefault(emptyList())
            postToWebView { scheduledTasksCallbacks[accountId]?.invoke(list) }
        }

        @JavascriptInterface
        fun onRegionProbe(json: String) {
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
            val info = RegionInfo(
                ip = obj.optString("ip", "").trim(),
                country = obj.optString("country", "").trim().uppercase(),
                timeZone = obj.optString("tz", "").trim(),
                locale = obj.optString("locale", "").trim()
            )
            postToWebView { regionCallbacks[accountId]?.invoke(info) }
        }

        private fun postToWebView(block: () -> Unit) {
            val webView = cachedWebViews[accountId]
            if (webView != null) {
                webView.post(block)
            } else {
                block()
            }
        }
    }

    companion object {
        private const val MAX_WARM_WEBVIEWS = 12
        private const val MAX_INJECT_ATTEMPTS = 7
        private const val INJECT_RETRY_DELAY_MS = 1500L
        private const val MAX_SEND_ATTEMPTS = 2
        private const val VERIFY_SENT_DELAY_MS = 1600L

        /** Status kesiapan nyata: composer ada = loaded; halaman login = landing. */
        private val READINESS_PROBE_JS = """
            (function(){
              try{
                var composer = document.querySelector('textarea[aria-label*="message" i], textarea[placeholder], [contenteditable="true"][role="textbox"]');
                var body = (document.body ? (document.body.innerText||'') : '').toLowerCase();
                var login = body.indexOf('log in or create an account') !== -1 || body.indexOf('mobile number or email') !== -1;
                var isMuse = (location.hostname||'').indexOf('muse.ai') !== -1;
                return JSON.stringify({composer: !!composer, login: login, muse: isMuse});
              }catch(e){ return JSON.stringify({composer:false, login:false, muse:false}); }
            })();
        """.trimIndent()

        /** Kirim ulang lalu pastikan teks kita benar-benar muncul sebagai pesan user di DOM. */
        private val VERIFY_SENT_JS = """
            (function(){
              try{
                var text = __MUSE_RELAY_TEXT__;
                function norm(s){ return (s||'').replace(/^\s*(you|user message|user|muse)\s*:\s*/i,'').replace(/\s+/g,' ').trim().toLowerCase(); }
                var target = norm(text);
                if (!target) return 'pending';
                var probe = target.slice(0, Math.min(target.length, 60));
                var msgs = document.querySelectorAll('[data-message-item="true"][data-message-role="user"]');
                if (!msgs.length) msgs = document.querySelectorAll('[data-message-role="user"]');
                var n = msgs.length;
                for (var i = n - 1; i >= Math.max(0, n - 4); i--){
                  var t = norm(msgs[i].innerText || msgs[i].textContent);
                  if (t && (t.indexOf(probe) !== -1 || probe.indexOf(t) !== -1)) return 'confirmed';
                }
                return 'pending';
              }catch(e){ return 'pending'; }
            })();
        """.trimIndent()

        /** Ukur exit IP + country + tz + locale dari dalam halaman, balas via bridge. */
        private val REGION_PROBE_JS = """
            (function(){
              try{
                var done = false;
                function send(o){
                  if (done) return; done = true;
                  try{ if (window.MuseContainerBridge && window.MuseContainerBridge.onRegionProbe) window.MuseContainerBridge.onRegionProbe(JSON.stringify(o)); }catch(e){}
                }
                var out = { ip:'', country:'', tz:'', locale:'' };
                try{ out.tz = (Intl.DateTimeFormat().resolvedOptions().timeZone)||''; }catch(e){}
                out.locale = navigator.language || '';
                var timer = setTimeout(function(){ send(out); }, 6000);
                fetch('https://api.country.is/?t=' + Date.now())
                  .then(function(r){ return r.json(); })
                  .then(function(j){
                    out.country = (j && j.country) ? j.country : out.country;
                    out.ip = (j && j.ip) ? j.ip : out.ip;
                    clearTimeout(timer); send(out);
                  })
                  .catch(function(){
                    fetch('https://api.ipify.org/?t=' + Date.now())
                      .then(function(r){ return r.text(); })
                      .then(function(x){ out.ip = (x||'').trim(); clearTimeout(timer); send(out); })
                      .catch(function(){ clearTimeout(timer); send(out); });
                  });
                return 'probe-started';
              }catch(e){ return 'probe-fail'; }
            })();
        """.trimIndent()

        private val USAGE_OBSERVER_JS = """
            (function() {
              if (!location.hostname || location.hostname.indexOf('muse.ai') === -1) return;

              var FALLBACK_SUB_ACTION_ID = '406cd44441421b58cea8309747129141947de9f499';

              ${IdentityScan.IDENTITY_JS}

              function parseSubscriptionObject(sub) {
                if (!sub || typeof sub !== 'object') return null;
                var usage = sub.usage || {};
                var weeklyPct = typeof usage.percentUsed === 'number' ? Math.round(usage.percentUsed) : null;
                if (weeklyPct === null && typeof sub.usageRowValueLabel === 'string') {
                  var wm = sub.usageRowValueLabel.match(/(\d{1,3})\s*%/);
                  if (wm) weeklyPct = parseInt(wm[1], 10);
                }

                var resetText = '';
                if (typeof sub.statusSubtitle === 'string' && sub.statusSubtitle.trim()) {
                  resetText = sub.statusSubtitle
                    .replace(/^weekly\s+limit\s+resets?(?:\s+on)?\s+/i, '')
                    .replace(/^resets?(?:\s+on)?\s+/i, '')
                    .trim();
                } else if (typeof usage.resetsAt === 'number' && usage.resetsAt > 0) {
                  try {
                    var d = new Date(usage.resetsAt * 1000);
                    resetText = d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
                  } catch (e) {}
                }

                var planName = '';
                if (typeof sub.usageRowLabel === 'string' && sub.usageRowLabel.trim()) {
                  planName = sub.usageRowLabel.trim();
                } else if (sub.tier && typeof sub.tier.name === 'string') {
                  planName = sub.tier.name.trim();
                }

                var addPct = null;
                var addLeft = '';
                if (typeof sub.topupRowValueLabel === 'string' && sub.topupRowValueLabel.trim()) {
                  var am = sub.topupRowValueLabel.match(/(\d{1,3})\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                  if (am) {
                    addPct = parseInt(am[1], 10);
                    if (am[2]) addLeft = am[2].trim();
                  } else {
                    addLeft = sub.topupRowValueLabel.trim();
                  }
                }
                if (addPct === null && typeof sub.topupTotal === 'number' && sub.topupTotal > 0 && typeof sub.topupBalance === 'number') {
                  addPct = Math.max(0, Math.min(100, Math.round((1 - (sub.topupBalance / sub.topupTotal)) * 100)));
                }
                var addPermanent = !!(
                  (typeof sub.topupTotal === 'number' && sub.topupTotal > 0) ||
                  (typeof sub.topupBalance === 'number' && sub.topupBalance > 0) ||
                  (typeof sub.topupRowLabel === 'string' && sub.topupRowLabel.trim())
                );

                if (weeklyPct === null && addPct === null) return null;
                return {
                  planName: planName,
                  weeklyUsedPercent: weeklyPct,
                  weeklyResetText: resetText,
                  additionalUsedPercent: addPct,
                  additionalLeftText: addLeft,
                  additionalPermanent: addPermanent
                };
              }

              function parseRscText(text) {
                if (!text || text.indexOf('"subscription"') === -1) return null;
                var lines = text.split(/\r?\n/);
                for (var i = 0; i < lines.length; i++) {
                  var line = lines[i].trim();
                  var colonIdx = line.indexOf(':');
                  var jsonPart = colonIdx > 0 && colonIdx <= 4 ? line.slice(colonIdx + 1) : line;
                  if (jsonPart.charAt(0) !== '{') continue;
                  try {
                    var parsed = JSON.parse(jsonPart);
                    if (parsed && parsed.subscription) {
                      return parseSubscriptionObject(parsed.subscription);
                    }
                  } catch (e) {}
                }
                return null;
              }

              function extractDomUsage() {
                var body = document.body;
                if (!body) return null;
                var rawText = body.innerText || '';
                if (!rawText || (rawText.indexOf('% used') === -1 && rawText.indexOf('Weekly limit') === -1)) {
                  return null;
                }

                var lines = rawText.split(/\r?\n/).map(function(s) { return s.trim(); }).filter(Boolean);
                var usageIdx = -1;
                for (var i = 0; i < lines.length; i++) {
                  if (/^usage$/i.test(lines[i])) {
                    usageIdx = i;
                    break;
                  }
                }

                var slice = usageIdx >= 0 ? lines.slice(usageIdx + 1, usageIdx + 24) : lines;
                var endIdx = slice.length;
                for (var j = 0; j < slice.length; j++) {
                  if (/^(language|appearance|meta account|redeem invite code)$/i.test(slice[j])) {
                    endIdx = j;
                    break;
                  }
                }
                var block = slice.slice(0, endIdx);
                var addIdx = -1;
                for (var k = 0; k < block.length; k++) {
                  if (/additional\s+tokens/i.test(block[k])) {
                    addIdx = k;
                    break;
                  }
                }

                var weeklyLines = addIdx >= 0 ? block.slice(0, addIdx) : block;
                var addLines = addIdx >= 0 ? block.slice(addIdx) : [];

                var weeklyText = weeklyLines.join('\n');
                var addText = addLines.join('\n');

                var weeklyPctMatch = weeklyText.match(/(\d{1,3})\s*%\s*used/i);
                var weeklyResetMatch = weeklyText.match(/weekly\s+limit\s+resets?(?:\s+on)?\s+([^\n]+)/i);
                var planName = '';
                for (var p = 0; p < weeklyLines.length; p++) {
                  var line = weeklyLines[p];
                  if (/%|\bweekly\b|\bupgrade\b|\bnever expires\b/i.test(line)) continue;
                  if (line.length >= 2 && line.length <= 36) {
                    planName = line;
                    break;
                  }
                }

                var addPctMatch = addText.match(/(\d{1,3})\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                var addLeftMatch = addText.match(/\(([^)]*(?:left|tokens)[^)]*)\)/i);
                var addPermanent = /never\s+expires/i.test(addText);

                var weeklyPct = weeklyPctMatch ? parseInt(weeklyPctMatch[1], 10) : null;
                var addPct = addPctMatch ? parseInt(addPctMatch[1], 10) : null;
                if (weeklyPct === null && addPct === null) return null;

                return {
                  planName: planName,
                  weeklyUsedPercent: weeklyPct,
                  weeklyResetText: weeklyResetMatch ? weeklyResetMatch[1].trim() : '',
                  additionalUsedPercent: addPct,
                  additionalLeftText: addPctMatch && addPctMatch[2]
                    ? addPctMatch[2].trim()
                    : (addLeftMatch ? addLeftMatch[1].trim() : ''),
                  additionalPermanent: addPermanent
                };
              }

              function emitQuota(parsed, isManual) {
                if (!parsed) return false;
                var key = JSON.stringify(parsed);
                if (isManual || window.__museLastUsagePayload !== key) {
                  window.__museLastUsagePayload = key;
                  if (window.MuseContainerBridge && window.MuseContainerBridge.onUsageParsed) {
                    window.MuseContainerBridge.onUsageParsed(key, !!isManual);
                  }
                }
                return true;
              }

              async function resolveSubscriptionActionId() {
                if (window.__museSubActionId) return window.__museSubActionId;
                try {
                  var scripts = document.querySelectorAll('script[src*="/_next/static/"]');
                  for (var i = 0; i < scripts.length; i++) {
                    var src = scripts[i].src;
                    if (!src) continue;
                    try {
                      var res = await window.__museRawFetch(src, { cache: 'force-cache' });
                      var txt = await res.text();
                      var m = txt.match(/["']([0-9a-f]{40,42})["'][^;\n]{0,120}"fetchSubscriptionAction"/);
                      if (m && m[1]) {
                        window.__museSubActionId = m[1];
                        return m[1];
                      }
                    } catch (e) {}
                  }
                } catch (e) {}
                return FALLBACK_SUB_ACTION_ID;
              }

              async function fetchQuotaDirect(isManual) {
                if (window.__museQuotaFetching) return false;
                window.__museQuotaFetching = true;
                try {
                  var actionId = await resolveSubscriptionActionId();
                  var res = await window.__museRawFetch('/', {
                    method: 'POST',
                    credentials: 'include',
                    headers: {
                      'Accept': 'text/x-component',
                      'Content-Type': 'text/plain;charset=UTF-8',
                      'Next-Action': actionId
                    },
                    body: JSON.stringify([{ includeAgreement: false }])
                  });
                  if (res && res.ok) {
                    var txt = await res.text();
                    var parsed = parseRscText(txt);
                    if (parsed) {
                      return emitQuota(parsed, isManual);
                    }
                  }
                } catch (e) {
                } finally {
                  window.__museQuotaFetching = false;
                }
                return false;
              }

              window.__museSyncUsageNow = async function(isManual) {
                var ok = await fetchQuotaDirect(isManual);
                if (!ok) {
                  var domParsed = extractDomUsage();
                  ok = emitQuota(domParsed, isManual);
                }
                if (!ok && isManual && window.MuseContainerBridge && window.MuseContainerBridge.onSyncFailed) {
                  window.MuseContainerBridge.onSyncFailed();
                }
                return ok;
              };

              if (!window.__museRawFetch) {
                window.__museRawFetch = window.fetch.bind(window);
                window.fetch = async function() {
                  var args = arguments;
                  var url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                  var res = await window.__museRawFetch.apply(window, args);
                  try {
                    if (url && url.indexOf('/api/session') !== -1) {
                      var sClone = res.clone();
                      sClone.json().then(function(sData) {
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus(
                            sData && (sData.vm_state || sData.status) ? String(sData.vm_state || sData.status) : '',
                            sData && sData.vm_name ? String(sData.vm_name) : '',
                            res.status === 401
                          );
                        }
                      }).catch(function() {
                        if (res.status === 401 && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus('', '', true);
                        }
                      });
                    } else if (res.status === 401 && url && url.indexOf('muse.ai') !== -1) {
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                        window.MuseContainerBridge.onSessionStatus('', '', true);
                      }
                    }
                    if (url && (url === '/' || url.indexOf('muse.ai/') !== -1) && url.indexOf('/api/falco') === -1) {
                      var clone = res.clone();
                      clone.text().then(function(txt) {
                        try {
                          if (window.__museScanTextPayload) window.__museScanTextPayload(txt);
                          if (window.__museDetectIdentity) window.__museDetectIdentity();
                        } catch (e) {}
                        var subParsed = parseRscText(txt);
                        if (subParsed) {
                          emitQuota(subParsed, false);
                        } else if (/\/api\/hatch\/.*(chat|message|run|agent|stream)/i.test(url)) {
                          if (window.__musePostChatTimer) clearTimeout(window.__musePostChatTimer);
                          window.__musePostChatTimer = setTimeout(function() {
                            window.__museSyncUsageNow(false);
                          }, 2200);
                        }
                      }).catch(function() {});
                    }
                  } catch (e) {}
                  return res;
                };
              }

              if (!window.__museUsageObserverInstalled) {
                window.__museUsageObserverInstalled = true;
                var timer = null;
                var observer = new MutationObserver(function() {
                  if (timer) clearTimeout(timer);
                  timer = setTimeout(function() {
                    var domParsed = extractDomUsage();
                    if (domParsed) emitQuota(domParsed, false);
                  }, 500);
                });
                if (document.body) {
                  observer.observe(document.body, { childList: true, subtree: true, characterData: true });
                }
              }

              if (!window.__museExtendedObserversInstalled) {
                window.__museExtendedObserversInstalled = true;
                window.__musePageSettled = false;
                window.__museLastAssistantCount = 0;
                window.__museLastIdentity = '';
                window.__museLastApprovals = -1;
                window.__museLastTasksJson = '';

                var identityBlacklist = /^(share|close|copy|menu|settings|log ?out|logout|help|info|cancel|save|back|open|more|edit|delete|remove|add|search|chat|home|profile|account|notifications?|download|upload|refresh|reload|invite|upgrade|billing|usage|general|additional tokens|new chat|log in|login|sign in|sign up|pengaturan|akun|profil|beranda|bantuan)$/i;
                function titleNameCandidate(raw) {
                  if (typeof raw !== 'string') return '';
                  var v = raw.trim().replace(/\s+/g, ' ');
                  if (v.length < 2 || v.length > 40) return '';
                  if (!/^[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ'’ .\-]*(?:\s+[A-Za-zÀ-ÿ][A-Za-zÀ-ÿ'’ .\-]*){0,2}$/.test(v)) return '';
                  if (identityBlacklist.test(v)) return '';
                  if (/^(muse|menu|dashboard|home|chat|new chat)$/i.test(v)) return '';
                  return v;
                }
                function scanTitleAttrs() {
                  try {
                    var els = document.querySelectorAll('[title]');
                    var best = '', bestScore = 0;
                    for (var i = 0; i < els.length && i < 400; i++) {
                      var el = els[i];
                      if (!el || !el.getAttribute || el.isConnected === false) continue;
                      if (el.offsetParent === null) continue;
                      var cand = titleNameCandidate(el.getAttribute('title'));
                      if (!cand) continue;
                      var score = 1;
                      try {
                        if (el.closest && el.closest("[class*='avatar' i], [data-testid*='account' i], [data-testid*='user' i], [data-testid*='profile' i], [class*='account' i], [class*='profile' i], [class*='user' i], header, nav, [role='menu'], [class*='sidebar' i]")) score = 2;
                      } catch (e) {}
                      if (score > bestScore) { best = cand; bestScore = score; }
                    }
                    return best;
                  } catch (e) { return ''; }
                }
                function detectIdentity() {
                  try {
                    var t = document.title || '';
                    var m = t.match(/Chat\s*[—\-]\s*(.+)$/i);
                    var name = m && m[1] ? m[1].trim() : '';
                    if (!name) {
                      var idEl = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"] [data-testid*="identity"], header [data-testid*="user"]');
                      if (idEl && idEl.textContent) name = idEl.textContent.trim().split('\n')[0].trim();
                    }
                    if (!name) name = scanTitleAttrs();
                    // Nama dari payload JSON/RSC/localStorage menang atas atribut title.
                    if (window.__musePickIdentityName) name = window.__musePickIdentityName(name);
                    name = titleNameCandidate(name) || name;
                    if (name && name !== window.__museLastIdentity && window.MuseContainerBridge && window.MuseContainerBridge.onIdentityDetected) {
                      window.__museLastIdentity = name;
                      window.MuseContainerBridge.onIdentityDetected(name);
                    }
                  } catch (e) {}
                }

                window.__museDetectIdentity = detectIdentity;

                function detectPanelState() {
                  try {
                    var panel = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"]');
                    if (!panel) return;
                    var text = panel.innerText || '';
                    var apprMatch = text.match(/Approvals?\s*\(?(\d+)\)?/i);
                    var apprCount = apprMatch ? parseInt(apprMatch[1], 10) : 0;
                    if (apprCount !== window.__museLastApprovals && window.MuseContainerBridge && window.MuseContainerBridge.onApprovalsUpdated) {
                      window.__museLastApprovals = apprCount;
                      window.MuseContainerBridge.onApprovalsUpdated(apprCount);
                    }
                    var tasks = [];
                    var headings = panel.querySelectorAll('h3');
                    for (var i = 0; i < headings.length; i++) {
                      var ht = (headings[i].textContent || '').trim();
                      if (/scheduled tasks?/i.test(ht)) {
                        tasks.push(ht);
                        var nextEl = headings[i].nextElementSibling;
                        if (nextEl) {
                          var items = nextEl.querySelectorAll('li, [role="listitem"], p');
                          for (var j = 0; j < items.length && tasks.length < 6; j++) {
                            var it = (items[j].textContent || '').trim();
                            if (it) tasks.push(it);
                          }
                        }
                      }
                    }
                    var tJson = JSON.stringify(tasks);
                    if (tJson !== window.__museLastTasksJson && window.MuseContainerBridge && window.MuseContainerBridge.onScheduledTasksUpdated) {
                      window.__museLastTasksJson = tJson;
                      window.MuseContainerBridge.onScheduledTasksUpdated(tJson);
                    }
                  } catch (e) {}
                }

                function detectIncomingAssistant() {
                  try {
                    var msgs = document.querySelectorAll('[data-message-item="true"][data-message-role="assistant"]');
                    var count = msgs.length;
                    if (!window.__musePageSettled) {
                      window.__museLastAssistantCount = count;
                      return;
                    }
                    if (count > window.__museLastAssistantCount) {
                      var last = msgs[count - 1];
                      // innerText kosong saat WebView background/tidak ter-render -> pakai textContent.
                      var raw = last ? String((last.innerText || last.textContent || '')) : '';
                      var preview = raw.replace(/\s+/g, ' ').trim().slice(0, 2000);
                      if (preview) {
                        window.__museLastAssistantCount = count;
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                          window.MuseContainerBridge.onIncomingMessage(preview);
                        }
                      } else if (last && !last.__museEmptyLogged) {
                        // Node ada tapi benar-benar kosong: catat sekali, coba lagi saat terisi.
                        last.__museEmptyLogged = true;
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onRelayLog) {
                          window.MuseContainerBridge.onRelayLog('empty-render');
                        }
                      }
                    }
                  } catch (e) {}
                }

                if (window.Notification && !window.__museNotifHooked) {
                  window.__museNotifHooked = true;
                  var OrigNotif = window.Notification;
                  window.Notification = function(title, opts) {
                    try {
                      var body = (opts && opts.body) ? String(opts.body) : String(title || '');
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                        window.MuseContainerBridge.onIncomingMessage(body.slice(0, 2000));
                      }
                    } catch (e) {}
                    return new OrigNotif(title, opts);
                  };
                  window.Notification.permission = OrigNotif.permission;
                  window.Notification.requestPermission = OrigNotif.requestPermission ? OrigNotif.requestPermission.bind(OrigNotif) : undefined;
                }

                setTimeout(function() {
                  window.__musePageSettled = true;
                  detectIdentity();
                  detectPanelState();
                  var msgs = document.querySelectorAll('[data-message-item="true"][data-message-role="assistant"]');
                  window.__museLastAssistantCount = msgs.length;
                  if (window.__museDetectOutgoingByDom) window.__museDetectOutgoingByDom();
                }, 2500);

                var extTimer = null;
                var extObserver = new MutationObserver(function() {
                  if (extTimer) clearTimeout(extTimer);
                  extTimer = setTimeout(function() {
                    detectIdentity();
                    detectPanelState();
                    detectIncomingAssistant();
                    if (window.__museDetectOutgoingByDom) window.__museDetectOutgoingByDom();
                  }, 600);
                });
                if (document.body) {
                  extObserver.observe(document.body, { childList: true, subtree: true, characterData: true });
                }
              }

              // Outgoing (user -> Muse) message capture for group relay.
              // Primary: capture Enter/Send keystroke on the composer before it clears.
              // Fallback: MutationObserver on user message bubbles.
              if (!window.__museOutgoingInstalled) {
                window.__museOutgoingInstalled = true;
                window.__museLastUserCount = 0;

                function emitOutgoing(txt) {
                  try {
                    var clean = (txt || '').trim();
                    if (!clean) return;
                    if (window.MuseContainerBridge && window.MuseContainerBridge.onOutgoingMessage) {
                      window.MuseContainerBridge.onOutgoingMessage(clean.slice(0, 800));
                    }
                  } catch (e) {}
                }

                function userMessageNodes() {
                  return document.querySelectorAll('[data-message-item="true"][data-message-role="user"]');
                }

                function countUserMessages() {
                  try { return userMessageNodes().length; } catch (e) { return 0; }
                }

                function lastUserMessageText() {
                  try {
                    var msgs = userMessageNodes();
                    var last = msgs[msgs.length - 1];
                    return last && last.innerText ? last.innerText.trim() : '';
                  } catch (e) { return ''; }
                }

                document.addEventListener('keydown', function(e) {
                  try {
                    if (window.__museRelayInjecting) return;
                    if (e.key !== 'Enter' || e.shiftKey || e.ctrlKey || e.metaKey || e.altKey || e.isComposing) return;
                    var t = e.target;
                    if (!t) return;
                    var tag = (t.tagName || '').toLowerCase();
                    var editable = tag === 'textarea' || tag === 'input' || t.isContentEditable;
                    if (!editable) return;
                    var txt = (t.value || t.innerText || '').trim();
                    if (!txt) return;
                    setTimeout(function() { emitOutgoing(txt); }, 30);
                  } catch (err) {}
                }, true);

                window.__museDetectOutgoingByDom = function() {
                  try {
                    if (window.__museRelayInjecting) return;
                    var count = countUserMessages();
                    if (!window.__musePageSettled) {
                      window.__museLastUserCount = count;
                      return;
                    }
                    if (count > window.__museLastUserCount) {
                      window.__museLastUserCount = count;
                      emitOutgoing(lastUserMessageText());
                    }
                  } catch (e) {}
                };
              }

              // Live @mention detection in the composer for group addressing.
              if (!window.__museMentionInstalled) {
                window.__museMentionInstalled = true;
                document.addEventListener('input', function(e) {
                  try {
                    if (window.__museRelayInjecting) return;
                    var t = e.target;
                    if (!t) return;
                    var tag = (t.tagName || '').toLowerCase();
                    var editable = tag === 'textarea' || tag === 'input' || t.isContentEditable;
                    if (!editable) return;
                    var val = (t.value !== undefined ? t.value : t.innerText) || '';
                    var m = val.match(/@([^\s@]*)$/);
                    if (window.MuseContainerBridge && window.MuseContainerBridge.onMentionQuery) {
                      window.MuseContainerBridge.onMentionQuery(!!m, m ? m[1] : '');
                    }
                  } catch (err) {}
                }, true);
              }

              // Auto-sync once shortly after page load without needing to open General
              if (!window.__museInitialSyncScheduled) {
                window.__museInitialSyncScheduled = true;
                setTimeout(function() {
                  window.__museSyncUsageNow(false);
                }, 1400);
              }
            })();
        """.trimIndent()

        // Composer injection for group relay. Selector list is a best-effort against the
        // live muse.ai DOM (data-testid hatch-*); falls back to generic editable elements.
        private val COMPOSER_INJECT_JS = """
            (function() {
              try {
                var text = __MUSE_RELAY_TEXT__;
                if (!text) return 'fail:empty';

                function isVisible(el) {
                  if (!el) return false;
                  var r = el.getBoundingClientRect();
                  if (r.width <= 0 || r.height <= 0) return false;
                  var s = window.getComputedStyle(el);
                  return s.visibility !== 'hidden' && s.display !== 'none';
                }

                var selectors = [
                  'textarea[aria-label*="message" i]',
                  'textarea[data-testid*="composer" i]',
                  'textarea[data-testid*="chat" i]',
                  '[contenteditable="true"][data-testid*="composer" i]',
                  'textarea[placeholder]',
                  '[contenteditable="true"][role="textbox"]',
                  'textarea',
                  '[contenteditable="true"]'
                ];

                var el = null;
                for (var i = 0; i < selectors.length && !el; i++) {
                  var list = document.querySelectorAll(selectors[i]);
                  for (var j = 0; j < list.length; j++) {
                    if (isVisible(list[j])) { el = list[j]; break; }
                  }
                }
                if (!el) return 'fail:no-composer';

                window.__museRelayInjecting = true;
                el.focus();

                var tag = (el.tagName || '').toLowerCase();
                var strategy = tag;
                if (tag === 'textarea' || tag === 'input') {
                  var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (desc && desc.set) { desc.set.call(el, text); } else { el.value = text; }
                } else {
                  strategy = 'contenteditable';
                  el.textContent = text;
                }

                el.dispatchEvent(new InputEvent('input', {
                  bubbles: true, cancelable: true, data: text, inputType: 'insertText'
                }));
                el.dispatchEvent(new Event('change', { bubbles: true }));

                var kd = new KeyboardEvent('keydown', {
                  key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true
                });
                var handledByEnter = !el.dispatchEvent(kd);
                el.dispatchEvent(new KeyboardEvent('keyup', {
                  key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true
                }));

                var clicked = false;
                if (!handledByEnter) {
                  var sendBtn = document.querySelector('[data-testid*="send" i], button[aria-label*="send" i], button[type="submit"]');
                  if (sendBtn && isVisible(sendBtn)) {
                    try { sendBtn.click(); clicked = true; } catch (e) {}
                  }
                }

                setTimeout(function() { window.__museRelayInjecting = false; }, 500);
                return 'ok:' + strategy + (clicked ? '+btn' : (handledByEnter ? '+enter' : ''));
              } catch (e) {
                try { window.__museRelayInjecting = false; } catch (_) {}
                return 'fail:' + (e && e.message ? e.message : 'exception');
              }
            })();
        """.trimIndent()

        private val MENTION_APPLY_JS = """
            (function() {
              try {
                var insert = __MUSE_MENTION_HANDLE__;

                function isVisible(el) {
                  if (!el) return false;
                  var r = el.getBoundingClientRect();
                  if (r.width <= 0 || r.height <= 0) return false;
                  var s = window.getComputedStyle(el);
                  return s.visibility !== 'hidden' && s.display !== 'none';
                }

                var selectors = [
                  'textarea[aria-label*="message" i]',
                  'textarea[data-testid*="composer" i]',
                  'textarea[data-testid*="chat" i]',
                  '[contenteditable="true"][data-testid*="composer" i]',
                  'textarea[placeholder]',
                  '[contenteditable="true"][role="textbox"]',
                  'textarea',
                  '[contenteditable="true"]'
                ];

                var el = null;
                for (var i = 0; i < selectors.length && !el; i++) {
                  var list = document.querySelectorAll(selectors[i]);
                  for (var j = 0; j < list.length; j++) {
                    if (isVisible(list[j])) { el = list[j]; break; }
                  }
                }
                if (!el) return 'fail:no-composer';

                var tag = (el.tagName || '').toLowerCase();
                var isField = tag === 'textarea' || tag === 'input';
                var cur = isField ? el.value : el.innerText;
                var next = (cur || '').replace(/@([^\s@]*)$/, insert);
                if (next === cur) next = (cur || '') + insert;

                window.__museRelayInjecting = true;
                if (isField) {
                  var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (desc && desc.set) { desc.set.call(el, next); } else { el.value = next; }
                } else {
                  el.textContent = next;
                }
                el.dispatchEvent(new InputEvent('input', { bubbles: true, data: insert, inputType: 'insertText' }));
                el.focus();
                setTimeout(function() { window.__museRelayInjecting = false; }, 300);
                return 'ok';
              } catch (e) {
                try { window.__museRelayInjecting = false; } catch (_) {}
                return 'fail';
              }
            })();
        """.trimIndent()
    }

        private val SETTINGS_AND_APPROVAL_JS = """
            (function() {
              if (!location.hostname || location.hostname.indexOf('muse.ai') === -1) return;
              if (window.__museSettingsApprovalInstalled) {
                if (window.__museSyncSettingsNow && window.__museSettingsDue && window.__museSettingsDue()) {
                  window.__museSyncSettingsNow(false);
                }
                return;
              }
              window.__museSettingsApprovalInstalled = true;

              function sleep(ms) { return new Promise(function(r) { setTimeout(r, ms); }); }
              function lines(raw) {
                return String(raw || '').replace(/\r/g, '').split('\n')
                  .map(function(l) { return l.replace(/\s+/g, ' ').trim(); })
                  .filter(Boolean);
              }
              function visible(el) {
                if (!el || el.disabled || el.isConnected === false) return false;
                var r = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 1, height: 1 };
                return el.offsetParent !== null && r.width > 0 && r.height > 0;
              }
              function text(el) {
                return String((el.innerText || el.textContent || el.getAttribute('aria-label') || el.getAttribute('title') || '')).trim().replace(/\s+/g, ' ');
              }
              function dialog() {
                var ds = document.querySelectorAll('[role="dialog"]');
                for (var i = 0; i < ds.length; i++) if (visible(ds[i])) return ds[i];
                return null;
              }
              function clickTab(d, re) {
                var els = d.querySelectorAll('button, [role="tab"], [role="menuitem"], a');
                for (var i = 0; i < els.length; i++) {
                  if (visible(els[i]) && re.test(text(els[i]))) { els[i].click(); return true; }
                }
                return false;
              }
              function parseDeviceSummary(raw) {
                var ls = lines(raw);
                var out = { count: 0, other: '' };
                if (!ls.length) return out;
                var others = [];
                var skip = /^(phones\s*&\s*computers|devices|browsers?|active sessions?|this device)$/i;
                var statusRe = /^(Active|Just now|\d+\s*(?:s|m|h|d|w)\s*ago|Kemarin|\d+\s*menit lalu|\d+\s*jam lalu|\d+\s*hari lalu)(?:\s*[·•|-]\s*(.+))?$/i;
                var inlineRe = /^(.+?)\s*\(\s*(Active|Just now|\d+\s*(?:s|m|h|d|w)\s*ago|Kemarin|\d+\s*menit lalu|\d+\s*jam lalu|\d+\s*hari lalu)\s*[·•|-]\s*([^)]+)\)\s*$/i;
                for (var i = 0; i < ls.length; i++) {
                  var line = ls[i], nm = '', status = '', rest = '';
                  var im = line.match(inlineRe);
                  if (im) { nm = im[1].trim(); status = im[2].trim(); rest = im[3].trim(); }
                  else {
                    var sm = line.match(statusRe);
                    if (!sm) continue;
                    status = sm[1].trim(); rest = (sm[2] || '').trim();
                    var prev = i > 0 ? ls[i - 1] : '';
                    if (prev && !skip.test(prev) && !statusRe.test(prev) && !/^(.+?)\s*\(/.test(prev) &&
                        !/\bon\s+(Windows|macOS|Linux|Android|iOS|Chrome|Edge|Safari|Firefox)\b/i.test(prev)) nm = prev;
                  }
                  if (!nm && !/^(Active|Just now|\d+\s*[smhdw]\s*ago)/i.test(status)) continue;
                  out.count++;
                  if (!/^(Active|Just now)/i.test(status)) {
                    var label = (nm ? nm + ' · ' : '') + status;
                    if (others.indexOf(label) < 0) others.push(label);
                  }
                }
                out.other = others.join(', ').slice(0, 160);
                return out;
              }
              function parseBadges(snap) {
                var result = { devicesCount: -1, otherDevicesText: '', whatsappConnected: false,
                  connectorsConnectedCount: -1, walletMethodsCount: -1, secureStoreCount: -1 };
                if (snap.devices) {
                  var dv = parseDeviceSummary(snap.devices);
                  result.devicesCount = dv.count;
                  result.otherDevicesText = dv.other;
                }
                if (snap.messaging !== undefined) {
                  var ml = lines(snap.messaging);
                  result.whatsappConnected = false;
                  for (var i = 0; i < ml.length; i++) {
                    if (!/whatsapp/i.test(ml[i])) continue;
                    var around = ml.slice(i, Math.min(ml.length, i + 4)).join(' ');
                    var neg = /(not connected|disconnected|belum terhubung|tidak terhubung)/i.test(around);
                    if (!neg && /whatsapp[\s\S]{0,80}?\b(connected|terhubung)\b/i.test(around)) result.whatsappConnected = true;
                    break;
                  }
                }
                if (snap.connectors !== undefined && lines(snap.connectors).length) {
                  var cl = lines(snap.connectors);
                  var ci = -1;
                  for (var c = 0; c < cl.length; c++) if (/^connected$/i.test(cl[c])) { ci = c; break; }
                  var count = 0;
                  if (ci >= 0) {
                    var started = false;
                    for (var k = ci + 1; k < cl.length; k++) {
                      var l2 = cl[k];
                      if (/^(available|featured)$/i.test(l2) && !started) continue;
                      if (/^(available|featured)$/i.test(l2)) break;
                      if (/^(connect|disconnect|manage|settings?|view|see all|show all|remove|add)$/i.test(l2)) continue;
                      started = true;
                      if (l2.length <= 50 && !/%/.test(l2)) count++;
                    }
                  }
                  result.connectorsConnectedCount = count;
                }
                if (snap.wallet !== undefined && lines(snap.wallet).length) {
                  var wl = lines(snap.wallet), ws = -1, we = wl.length;
                  for (var w = 0; w < wl.length; w++) {
                    if (/^payment methods\b/i.test(wl[w])) { ws = w; break; }
                  }
                  if (ws >= 0) {
                    for (var q = ws + 1; q < wl.length; q++) {
                      if (/^(purchase history|preapproved purchases)\b/i.test(wl[q])) { we = q; break; }
                    }
                    var wc = 0;
                    for (var x = ws + 1; x < we; x++) {
                      if (/^(add|manage|edit|remove|default|set as default|payment methods?)$/i.test(wl[x])) continue;
                      if (wl[x].length <= 60) wc++;
                    }
                    result.walletMethodsCount = wc;
                  }
                }
                if (snap.secure !== undefined && lines(snap.secure).length) {
                  var sl = lines(snap.secure);
                  var sc = 0;
                  if (/(no (saved )?(passwords?|items?|logins?)|belum ada|kosong)/i.test(sl.join('\n'))) sc = 0;
                  else {
                    for (var s = 0; s < sl.length; s++) {
                      if (/[A-Za-z0-9*•·._%+-]+@[A-Za-z0-9.-]+/.test(sl[s]) || /[•*·]{3,}/.test(sl[s])) sc++;
                    }
                  }
                  result.secureStoreCount = sc;
                }
                return result;
              }
              function emitBadges(obj) {
                try {
                  obj.scrapedAtEpochMs = Date.now();
                  var key = JSON.stringify(obj);
                  if (key !== window.__museLastBadges && window.MuseContainerBridge && window.MuseContainerBridge.onServiceBadges) {
                    window.__museLastBadges = key;
                    window.MuseContainerBridge.onServiceBadges(key);
                  }
                  try { localStorage.setItem('__museSettingsScrapedAt', String(Date.now())); } catch (e) {}
                } catch (e) {}
              }
              window.__museSettingsDue = function() {
                try {
                  var last = parseInt(localStorage.getItem('__museSettingsScrapedAt') || '0', 10) || 0;
                  return !last || Date.now() - last > 6 * 3600 * 1000;
                } catch (e) { return true; }
              };
              var scraping = false;
              window.__museSyncSettingsNow = async function(force) {
                if (scraping) return false;
                if (!force && !window.__museSettingsDue()) return false;
                if (dialog()) return false;
                if (window.__museAutoApproveEnabled && window.__museAutoApproveTimer) return false;
                scraping = true;
                var opened = false;
                try {
                  var trigger = null;
                  var btns = document.querySelectorAll("button, [role='button']");
                  for (var i = 0; i < btns.length; i++) {
                    var b = btns[i];
                    if (!visible(b) || (b.closest && b.closest('[role="menu"]'))) continue;
                    var bt = text(b);
                    if (/^(settings|pengaturan)$/i.test(bt) || /^(settings|pengaturan)$/i.test(b.getAttribute('aria-label') || '')) { trigger = b; break; }
                  }
                  if (!trigger) return false;
                  trigger.click();
                  var d = null;
                  for (var w = 0; w < 8 && !d; w++) { await sleep(120); d = dialog(); }
                  if (!d) {
                    var mi = null;
                    for (var j = 0; j < 12 && !mi; j++) {
                      await sleep(120);
                      var items = document.querySelectorAll('[role="menuitem"]');
                      for (var k = 0; k < items.length; k++) {
                        if (visible(items[k]) && /^settings\b/i.test(text(items[k]))) { mi = items[k]; break; }
                      }
                    }
                    if (!mi) return false;
                    mi.click();
                    for (var w2 = 0; w2 < 20 && !d; w2++) { await sleep(120); d = dialog(); }
                  }
                  if (!d) return false;
                  opened = true;
                  var snap = { devices: '', messaging: '', connectors: '', wallet: '', secure: '' };
                  clickTab(d, /^devices$/i); await sleep(500);
                  snap.devices = String((d.innerText || d.textContent || '')).slice(0, 20000);
                  clickTab(d, /^messaging channels$/i); await sleep(500);
                  snap.messaging = String((d.innerText || d.textContent || '')).slice(0, 12000);
                  clickTab(d, /^connectors$/i); await sleep(500);
                  snap.connectors = String((d.innerText || d.textContent || '')).slice(0, 20000);
                  clickTab(d, /^wallet$/i); await sleep(500);
                  snap.wallet = String((d.innerText || d.textContent || '')).slice(0, 12000);
                  clickTab(d, /^secure store$/i); await sleep(500);
                  snap.secure = String((d.innerText || d.textContent || '')).slice(0, 12000);
                  emitBadges(parseBadges(snap));
                  return true;
                } catch (e) {
                  return false;
                } finally {
                  if (opened) {
                    try {
                      var opts = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
                      var tgt = document.activeElement || document.body;
                      tgt.dispatchEvent(new KeyboardEvent('keydown', opts));
                      tgt.dispatchEvent(new KeyboardEvent('keyup', opts));
                      document.dispatchEvent(new KeyboardEvent('keydown', opts));
                    } catch (e) {}
                    await sleep(250);
                    if (dialog()) {
                      try {
                        var cbs = dialog().querySelectorAll('button');
                        for (var c2 = 0; c2 < cbs.length; c2++) {
                          if (/^(close|tutup|done|selesai)$/i.test(text(cbs[c2]))) { cbs[c2].click(); break; }
                        }
                      } catch (e) {}
                    }
                  }
                  scraping = false;
                }
              };

              // Approval center: hanya kartu approval nyata, tidak pernah document.body.
              function approvalScope(el) {
                if (!el || !el.closest) return null;
                var c = el.closest('[data-testid*="approval" i], [data-hatch-approval], [class*="approval" i]');
                if (!c || c === document.body || c === document.documentElement) return null;
                return c;
              }
              function approvalCards() {
                var nodes = document.querySelectorAll('[data-testid*="approval" i], [data-hatch-approval-primary-action="true"]');
                var found = [];
                for (var i = 0; i < nodes.length; i++) {
                  var n = nodes[i];
                  if (!visible(n)) continue;
                  var c = approvalScope(n) || (n.matches && n.matches('[data-hatch-approval-primary-action="true"]') ? n : null);
                  if (!c) continue;
                  if (found.indexOf(c) >= 0) continue;
                  var nested = false;
                  for (var j = 0; j < found.length; j++) if (found[j].contains && found[j].contains(c)) { nested = true; break; }
                  if (!nested) found.push(c);
                }
                return found;
              }
              function approvalItems() {
                var cards = approvalCards();
                var out = [];
                for (var i = 0; i < cards.length && i < 20; i++) {
                  var raw = String(cards[i].innerText || '').replace(/\s+/g, ' ').trim();
                  if (!raw) continue;
                  var parts = String(cards[i].innerText || '').split('\n').map(function(s) { return s.trim(); }).filter(Boolean);
                  out.push({ index: i, title: (parts[0] || 'Approval').slice(0, 100), summary: raw.slice(0, 240) });
                }
                return out;
              }
              function emitApprovals() {
                try {
                  var payload = JSON.stringify(approvalItems());
                  if (payload !== window.__museLastApprovalsList && window.MuseContainerBridge && window.MuseContainerBridge.onApprovalsDetailed) {
                    window.__museLastApprovalsList = payload;
                    window.MuseContainerBridge.onApprovalsDetailed(payload);
                  }
                } catch (e) {}
              }
              window.__museApprovalAction = function(index, allow, requestId) {
                try {
                  var cards = approvalCards();
                  var card = cards[index];
                  if (!card || card.isConnected === false || (document.contains && !document.contains(card))) return 'no-card';
                  var btns = card.querySelectorAll('button, [role="button"]');
                  var allowRe = /^(allow|allow once|always allow|approve|izinkan|setujui)(\s|$|\()/i;
                  var denyRe = /^(deny|decline|reject|tolak|batalkan)(\s|$|\()/i;
                  for (var i = 0; i < btns.length; i++) {
                    var b = btns[i];
                    if (!visible(b)) continue;
                    if (b.isConnected === false || (document.contains && !document.contains(b))) continue;
                    var label = text(b);
                    if (label.length > 40 || label.indexOf('\n') >= 0) continue;
                    if (allow ? allowRe.test(label) : denyRe.test(label)) {
                      b.click();
                      try {
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onAutoApproveEvent) {
                          window.MuseContainerBridge.onAutoApproveEvent(JSON.stringify({
                            action: allow ? 'manual_approve' : 'manual_deny', label: label, summary: text(card).slice(0, 100)
                          }));
                        }
                      } catch (e) {}
                      return 'clicked';
                    }
                  }
                  return 'not-found';
                } catch (e) { return 'fail'; }
              };
              window.__musePendingApprovals = function() { return JSON.stringify(approvalItems()); };

              var timer = null;
              var observer = new MutationObserver(function() {
                if (timer) clearTimeout(timer);
                timer = setTimeout(function() {
                  emitApprovals();
                  if (window.__museAutoApproveEnabled) window.__museAutoApproveTick && window.__museAutoApproveTick();
                }, 600);
              });
              if (document.body) observer.observe(document.body, { childList: true, subtree: true, characterData: true });
              setTimeout(function() {
                emitApprovals();
                if (window.__museSettingsDue()) window.__museSyncSettingsNow(false);
              }, 4200);
            })();
        """.trimIndent()

}
