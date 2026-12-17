package com.museai.container

import android.content.Context
import com.museai.container.ui.AccentPreset
import com.museai.container.ui.AccountStatus
import com.museai.container.ui.ChatMessage
import com.museai.container.ui.DailyActivityPoint
import com.museai.container.ui.GroupRoutingMode
import com.museai.container.ui.MessageSender
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseServiceBadges
import com.museai.container.ui.MuseApprovalItem
import com.museai.container.ui.MuseUsageQuota
import com.museai.container.ui.ProxyMode
import com.museai.container.ui.ProxySettings
import com.museai.container.ui.ProxyType
import com.museai.container.ui.WorkspaceGroup
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

class AccountRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val proxySecrets = ProxySecretStore(appContext)

    fun loadAccounts(): List<MuseAccount> {
        if (!prefs.contains(KEY_ACCOUNTS)) {
            val initial = listOf(
                MuseAccount(
                    id = "muse_profile_1",
                    label = "Muse 1",
                    status = AccountStatus.NEW,
                    accentId = AccentPreset.TEAL.id,
                    lastOpenedText = "Belum dibuka"
                )
            )
            saveAccounts(initial)
            return initial
        }

        val raw = prefs.getString(KEY_ACCOUNTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val statusName = obj.optString("status", AccountStatus.NEW.name)
                    val status = AccountStatus.entries.firstOrNull { it.name == statusName }
                        ?: AccountStatus.NEW
                    add(
                        MuseAccount(
                            id = obj.getString("id"),
                            label = obj.getString("label"),
                            status = status,
                            accentId = obj.optString("accentId", AccentPreset.TEAL.id),
                            lastOpenedText = obj.optString("lastOpenedText", "Belum dibuka"),
                            targetUrl = obj.optString("targetUrl", MuseAccount.MUSE_BASE_URL),
                            openCount = obj.optInt("openCount", 0),
                            totalSessionSeconds = obj.optLong("totalSessionSeconds", 0L),
                            lastOpenedEpochMs = obj.optLong("lastOpenedEpochMs", 0L),
                            detectedName = obj.optString("detectedName", "").takeIf { it.isNotBlank() },
                            vmState = obj.optString("vmState", "").takeIf { it.isNotBlank() },
                            vmName = obj.optString("vmName", "").takeIf { it.isNotBlank() },
                            sessionExpired = obj.optBoolean("sessionExpired", false),
                            unreadCount = obj.optInt("unreadCount", 0),
                            pendingApprovalsCount = obj.optInt("pendingApprovalsCount", 0),
                            scheduledTasks = obj.optJSONArray("scheduledTasks")?.let { arr ->
                                buildList(arr.length()) {
                                    for (j in 0 until arr.length()) {
                                        val item = arr.optString(j, "").trim()
                                        if (item.isNotEmpty()) add(item)
                                    }
                                }
                            } ?: emptyList(),
                            usageQuota = obj.optJSONObject("usageQuota")?.let { q ->
                                MuseUsageQuota(
                                    planName = q.optString("planName", ""),
                                    weeklyUsedPercent = if (q.has("weeklyUsedPercent") && !q.isNull("weeklyUsedPercent")) {
                                        q.optInt("weeklyUsedPercent")
                                    } else {
                                        null
                                    },
                                    weeklyResetText = q.optString("weeklyResetText", ""),
                                    additionalUsedPercent = if (q.has("additionalUsedPercent") && !q.isNull("additionalUsedPercent")) {
                                        q.optInt("additionalUsedPercent")
                                    } else {
                                        null
                                    },
                                    additionalLeftText = q.optString("additionalLeftText", ""),
                                    additionalLeftValue = if (q.has("additionalLeftValue") && !q.isNull("additionalLeftValue")) {
                                        q.optLong("additionalLeftValue")
                                    } else {
                                        TokenAmount.parse(q.optString("additionalLeftText", ""))
                                    },
                                    additionalPermanent = q.optBoolean("additionalPermanent", false),
                                    syncedAtEpochMs = q.optLong("syncedAtEpochMs", 0L),
                                    syncedAtText = q.optString("syncedAtText", "")
                                )
                            },
                            serviceBadges = obj.optJSONObject("serviceBadges")?.let { b ->
                                MuseServiceBadges(
                                    devicesCount = b.optInt("devicesCount", -1),
                                    otherDevicesText = b.optString("otherDevicesText", ""),
                                    whatsappConnected = b.optBoolean("whatsappConnected", false),
                                    connectorsConnectedCount = b.optInt("connectorsConnectedCount", -1),
                                    walletMethodsCount = b.optInt("walletMethodsCount", -1),
                                    secureStoreCount = b.optInt("secureStoreCount", -1),
                                    scrapedAtEpochMs = b.optLong("scrapedAtEpochMs", 0L)
                                )
                            },
                            pendingApprovals = obj.optJSONArray("pendingApprovals")?.let { arr ->
                                buildList(arr.length()) {
                                    for (j in 0 until arr.length()) {
                                        val item = arr.optJSONObject(j) ?: continue
                                        add(
                                            MuseApprovalItem(
                                                index = item.optInt("index", j),
                                                title = item.optString("title", "Approval"),
                                                summary = item.optString("summary", "")
                                            )
                                        )
                                    }
                                }
                            } ?: emptyList()
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveAccounts(accounts: List<MuseAccount>) {
        val array = JSONArray()
        accounts.forEach { account ->
            array.put(
                JSONObject().apply {
                    put("id", account.id)
                    put("label", account.label)
                    put("status", account.status.name)
                    put("accentId", account.accentId)
                    put("lastOpenedText", account.lastOpenedText)
                    put("targetUrl", account.targetUrl)
                    put("openCount", account.openCount)
                    put("totalSessionSeconds", account.totalSessionSeconds)
                    put("lastOpenedEpochMs", account.lastOpenedEpochMs)
                    if (!account.detectedName.isNullOrBlank()) {
                        put("detectedName", account.detectedName)
                    }
                    if (!account.vmState.isNullOrBlank()) {
                        put("vmState", account.vmState)
                    }
                    if (!account.vmName.isNullOrBlank()) {
                        put("vmName", account.vmName)
                    }
                    put("sessionExpired", account.sessionExpired)
                    put("unreadCount", account.unreadCount)
                    put("pendingApprovalsCount", account.pendingApprovalsCount)
                    if (account.scheduledTasks.isNotEmpty()) {
                        put("scheduledTasks", JSONArray(account.scheduledTasks))
                    }
                    account.usageQuota?.let { quota ->
                        put(
                            "usageQuota",
                            JSONObject().apply {
                                put("planName", quota.planName)
                                if (quota.weeklyUsedPercent != null) {
                                    put("weeklyUsedPercent", quota.weeklyUsedPercent)
                                }
                                put("weeklyResetText", quota.weeklyResetText)
                                if (quota.additionalUsedPercent != null) {
                                    put("additionalUsedPercent", quota.additionalUsedPercent)
                                }
                                put("additionalLeftText", quota.additionalLeftText)
                                if (quota.additionalLeftValue != null) {
                                    put("additionalLeftValue", quota.additionalLeftValue)
                                }
                                put("additionalPermanent", quota.additionalPermanent)
                                put("syncedAtEpochMs", quota.syncedAtEpochMs)
                                put("syncedAtText", quota.syncedAtText)
                            }
                        )
                    }
                    account.serviceBadges?.let { b ->
                        put("serviceBadges", JSONObject().apply {
                            put("devicesCount", b.devicesCount)
                            put("otherDevicesText", b.otherDevicesText)
                            put("whatsappConnected", b.whatsappConnected)
                            put("connectorsConnectedCount", b.connectorsConnectedCount)
                            put("walletMethodsCount", b.walletMethodsCount)
                            put("secureStoreCount", b.secureStoreCount)
                            put("scrapedAtEpochMs", b.scrapedAtEpochMs)
                        })
                    }
                    if (account.pendingApprovals.isNotEmpty()) {
                        put("pendingApprovals", JSONArray().apply {
                            account.pendingApprovals.forEach { item ->
                                put(JSONObject().apply {
                                    put("index", item.index)
                                    put("title", item.title)
                                    put("summary", item.summary)
                                })
                            }
                        })
                    }
                }
            )
        }
        prefs.edit().putString(KEY_ACCOUNTS, array.toString()).apply()
    }

    fun loadGroups(): List<WorkspaceGroup> {
        val raw = prefs.getString(KEY_GROUPS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val modeName = obj.optString("routingMode", GroupRoutingMode.OFF.name)
                    val mode = GroupRoutingMode.entries.firstOrNull { it.name == modeName }
                        ?: GroupRoutingMode.OFF
                    val members = obj.optJSONArray("memberIds")?.let { arr ->
                        buildList(arr.length()) {
                            for (j in 0 until arr.length()) {
                                val id = arr.optString(j, "").trim()
                                if (id.isNotEmpty()) add(id)
                            }
                        }
                    } ?: emptyList()
                    add(
                        WorkspaceGroup(
                            id = obj.getString("id"),
                            name = obj.optString("name", "Grup Muse"),
                            memberIds = members,
                            routingMode = mode
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveGroups(groups: List<WorkspaceGroup>) {
        val array = JSONArray()
        groups.forEach { group ->
            array.put(
                JSONObject().apply {
                    put("id", group.id)
                    put("name", group.name)
                    put("memberIds", JSONArray(group.memberIds))
                    put("routingMode", group.routingMode.name)
                }
            )
        }
        prefs.edit().putString(KEY_GROUPS, array.toString()).apply()
    }

    fun newGroupId(): String =
        "grp_${UUID.randomUUID().toString().replace("-", "").take(10)}"

    fun loadMessages(): List<ChatMessage> {
        val raw = prefs.getString(KEY_MESSAGES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val text = obj.optString("text", "")
                    if (text.isEmpty()) continue
                    val typeName = obj.optString("senderType", MessageSender.USER.name)
                    val type = MessageSender.entries.firstOrNull { it.name == typeName }
                        ?: MessageSender.USER
                    add(
                        ChatMessage(
                            id = obj.optString("id", "msg_$i"),
                            roomId = obj.optString("roomId", ""),
                            senderType = type,
                            senderAccountId = obj.optString("senderAccountId", ""),
                            text = text,
                            tsMillis = obj.optLong("tsMillis", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveMessages(messages: List<ChatMessage>) {
        val array = JSONArray()
        messages.takeLast(MAX_MESSAGES).forEach { message ->
            array.put(
                JSONObject().apply {
                    put("id", message.id)
                    put("roomId", message.roomId)
                    put("senderType", message.senderType.name)
                    put("senderAccountId", message.senderAccountId)
                    put("text", message.text)
                    put("tsMillis", message.tsMillis)
                }
            )
        }
        prefs.edit().putString(KEY_MESSAGES, array.toString()).apply()
    }

    fun newMessageId(): String =
        "msg_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    /** Proxy level-app (berlaku untuk semua akun sekaligus). Password dienkripsi Android Keystore. */
    fun loadProxySettings(): ProxySettings {
        val storedPassword = proxySecrets.load()
        val legacy = prefs.getString(KEY_PROXY_PASS, "").orEmpty()
        if (storedPassword.isEmpty() && legacy.isNotEmpty()) {
            proxySecrets.save(legacy)
            prefs.edit().remove(KEY_PROXY_PASS).apply()
        }
        return ProxySettings(
            enabled = prefs.getBoolean(KEY_PROXY_ENABLED, false),
            type = runCatching {
                ProxyType.valueOf(prefs.getString(KEY_PROXY_TYPE, ProxyType.HTTP.name).orEmpty())
            }.getOrDefault(ProxyType.HTTP),
            host = prefs.getString(KEY_PROXY_HOST, "").orEmpty(),
            port = prefs.getString(KEY_PROXY_PORT, "").orEmpty(),
            username = prefs.getString(KEY_PROXY_USER, "").orEmpty(),
            password = storedPassword.ifEmpty { legacy },
            mode = runCatching {
                ProxyMode.valueOf(prefs.getString(KEY_PROXY_MODE, ProxyMode.AUTO.name).orEmpty())
            }.getOrDefault(ProxyMode.AUTO)
        )
    }

    fun saveProxySettings(settings: ProxySettings) {
        proxySecrets.save(settings.password)
        prefs.edit()
            .putBoolean(KEY_PROXY_ENABLED, settings.enabled)
            .putString(KEY_PROXY_TYPE, settings.type.name)
            .putString(KEY_PROXY_HOST, settings.host)
            .putString(KEY_PROXY_PORT, settings.port)
            .putString(KEY_PROXY_USER, settings.username)
            .remove(KEY_PROXY_PASS)
            .putString(KEY_PROXY_MODE, settings.mode.name)
            .apply()
    }

    fun loadAutoApproveEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_APPROVE, false)

    fun saveAutoApproveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_APPROVE, enabled).apply()
    }

    fun loadAutoApproveLog(): List<AutoApproveLogEntry> {
        val raw = prefs.getString(KEY_AUTO_APPROVE_LOG, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(AutoApproveLogEntry.fromJson(it)) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun loadKeepAliveEnabled(): Boolean = prefs.getBoolean(KEY_KEEP_ALIVE, true)

    fun saveKeepAliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_ALIVE, enabled).apply()
    }

    fun loadBatteryPromptDone(): Boolean = prefs.getBoolean(KEY_BG_PROMPTED, false)

    fun saveBatteryPromptDone(done: Boolean) {
        prefs.edit().putBoolean(KEY_BG_PROMPTED, done).apply()
    }

    fun countActiveAccounts(): Int = loadAccounts().count { it.status == AccountStatus.ACTIVE }

    fun countAutoApproveActionsToday(): Int {
        val today = Calendar.getInstance()
        return loadAutoApproveLog().count { entry ->
            val c = Calendar.getInstance().apply { timeInMillis = entry.tsMillis }
            c.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
                c.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
        }
    }

    fun saveAutoApproveLog(entries: List<AutoApproveLogEntry>) {
        val arr = JSONArray()
        entries.takeLast(AutoApprove.MAX_LOG_ENTRIES).forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_AUTO_APPROVE_LOG, arr.toString()).apply()
    }

    fun recordDailyOpen() {
        val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayKey = keyFormat.format(Date())
        val map = loadDailyMap().toMutableMap()
        map[todayKey] = (map[todayKey] ?: 0) + 1

        // Retain last 14 days only
        val validKeys = recentDayKeys(14).toSet()
        val trimmed = JSONObject()
        map.filterKeys { it in validKeys }.forEach { (k, v) -> trimmed.put(k, v) }
        prefs.edit().putString(KEY_DAILY_OPENS, trimmed.toString()).apply()
    }

    fun loadRecentDailyActivity(days: Int = 7): List<DailyActivityPoint> {
        val map = loadDailyMap()
        val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val labelFormat = SimpleDateFormat("EE", Locale("id", "ID"))
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -(days - 1))

        return buildList(days) {
            repeat(days) {
                val date = cal.time
                val key = keyFormat.format(date)
                val label = labelFormat.format(date).replace(".", "").take(3)
                add(DailyActivityPoint(dayLabel = label, count = map[key] ?: 0))
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        }
    }

    private fun loadDailyMap(): Map<String, Int> {
        val raw = prefs.getString(KEY_DAILY_OPENS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, obj.optInt(key, 0))
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun recentDayKeys(days: Int): List<String> {
        val keyFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -(days - 1))
        return buildList(days) {
            repeat(days) {
                add(keyFormat.format(cal.time))
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
        }
    }

    data class ImportSummary(val added: Int, val skipped: Int, val error: String? = null)

    /** Ekspor daftar akun saja. Tidak berisi cookie, token, atau password. */
    fun exportAccountsJson(): String {
        val accounts = loadAccounts()
        val proxy = loadProxySettings()
        val array = JSONArray()
        accounts.forEachIndexed { index, account ->
            array.put(JSONObject().apply {
                put("name", account.detectedName?.takeIf { it.isNotBlank() } ?: account.label)
                put("label", account.label)
                put("email", "")
                put("order", index)
                put("planName", account.usageQuota?.planName ?: "")
                put("usagePercent", account.usageQuota?.weeklyUsedPercent ?: JSONObject.NULL)
                put("usageResetText", account.usageQuota?.weeklyResetText ?: "")
                put("additionalTokensPercent", account.usageQuota?.additionalUsedPercent ?: JSONObject.NULL)
                put("additionalTokensLeftText", account.usageQuota?.additionalLeftText ?: "")
                put("proxyHost", proxy.host)
                put("proxyPort", proxy.port)
                put("proxyUser", proxy.username)
                put("proxyType", proxy.type.name)
                put("proxyEnabled", proxy.enabled)
            })
        }
        return JSONObject().apply {
            put("version", 1)
            put("exportedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date()))
            put("source", "android")
            put("accounts", array)
        }.toString(2)
    }

    /** Impor daftar akun; file rusak/versi asing tidak boleh membuat app crash. */
    fun importAccountsJson(raw: String): ImportSummary {
        val root = runCatching { JSONObject(raw) }.getOrElse {
            return ImportSummary(0, 0, "File JSON tidak valid")
        }
        val version = root.optInt("version", -1)
        if (version != 1) return ImportSummary(0, 0, "Versi file tidak dikenal: $version")
        val arr = root.optJSONArray("accounts") ?: return ImportSummary(0, 0, "Daftar akun tidak ditemukan")
        val existing = loadAccounts().toMutableList()
        var added = 0
        var skipped = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", obj.optString("label", "")).trim()
            if (name.isEmpty()) { skipped++; continue }
            val email = obj.optString("email", "").trim().lowercase(Locale.ROOT)
            val duplicate = existing.any { acc ->
                (email.isNotEmpty() && acc.detectedName?.lowercase(Locale.ROOT) == email) ||
                    acc.label.equals(name, ignoreCase = true)
            }
            if (duplicate) { skipped++; continue }
            val quota = MuseUsageQuota(
                planName = obj.optString("planName", "").trim(),
                weeklyUsedPercent = if (obj.has("usagePercent") && !obj.isNull("usagePercent")) obj.optInt("usagePercent") else null,
                weeklyResetText = obj.optString("usageResetText", "").trim(),
                additionalUsedPercent = if (obj.has("additionalTokensPercent") && !obj.isNull("additionalTokensPercent")) obj.optInt("additionalTokensPercent") else null,
                additionalLeftText = obj.optString("additionalTokensLeftText", "").trim(),
                additionalLeftValue = TokenAmount.parse(obj.optString("additionalTokensLeftText", "")),
                additionalPermanent = false,
                syncedAtEpochMs = 0L,
                syncedAtText = ""
            )
            existing.add(
                MuseAccount(
                    id = newProfileId(),
                    label = name.take(40),
                    status = AccountStatus.NEW,
                    accentId = AccentPreset.entries[existing.size % AccentPreset.entries.size].id,
                    lastOpenedText = "Hasil impor",
                    usageQuota = quota.takeIf {
                        it.planName.isNotBlank() || it.weeklyUsedPercent != null || it.additionalUsedPercent != null
                    }
                )
            )
            added++
        }
        if (added > 0) saveAccounts(existing)
        return ImportSummary(added, skipped)
    }

    fun nextSuggestedLabel(accounts: List<MuseAccount>): String {
        val existing = accounts.map { it.label.trim().lowercase(Locale.ROOT) }.toSet()
        var index = 1
        while (existing.contains("muse $index")) {
            index++
        }
        return "Muse $index"
    }

    fun newProfileId(): String =
        "muse_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    fun formatOpenedTimestamp(): String {
        val formatter = SimpleDateFormat("dd MMM, HH:mm", Locale("id", "ID"))
        return "Dibuka ${formatter.format(Date())}"
    }

    fun formatSyncTimestamp(): String {
        val formatter = SimpleDateFormat("dd MMM, HH:mm", Locale("id", "ID"))
        return formatter.format(Date())
    }

    companion object {
        private const val PREFS_NAME = "muse_multi_accounts"
        private const val KEY_ACCOUNTS = "accounts_json"
        private const val KEY_GROUPS = "groups_json"
        private const val KEY_MESSAGES = "room_messages_json"
        private const val MAX_MESSAGES = 400
        private const val KEY_DAILY_OPENS = "daily_opens_json"
        private const val KEY_PROXY_ENABLED = "proxy_enabled"
        private const val KEY_PROXY_TYPE = "proxy_type"
        private const val KEY_PROXY_HOST = "proxy_host"
        private const val KEY_PROXY_PORT = "proxy_port"
        private const val KEY_PROXY_USER = "proxy_username"
        private const val KEY_PROXY_PASS = "proxy_password"
        private const val KEY_PROXY_MODE = "proxy_mode"
        private const val KEY_AUTO_APPROVE = "auto_approve_enabled"
        private const val KEY_AUTO_APPROVE_LOG = "auto_approve_log_json"
        private const val KEY_KEEP_ALIVE = "keep_alive_enabled"
        private const val KEY_BG_PROMPTED = "battery_prompt_done"
    }
}
