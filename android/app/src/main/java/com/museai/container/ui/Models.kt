package com.museai.container.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

enum class AccountStatus(val label: String) {
    ACTIVE("Sesi Aktif"),
    NEW("Baru")
}

enum class AccountFilter(val label: String) {
    ALL("Semua"),
    ACTIVE("Aktif"),
    NEW("Baru")
}

enum class HomeTab(val label: String) {
    ACCOUNTS("Akun"),
    MONITOR("Monitor"),
    SESSIONS("Sesi"),
    GROUP("Grup"),
    NETWORK("Jaringan")
}

enum class GroupRoutingMode(val label: String) {
    OFF("Nonaktif"),
    RELAY("Relay aktif")
}

enum class MessageSender { USER, MUSE }

enum class ProxyType(val label: String) {
    HTTP("HTTP"),
    SOCKS("SOCKS")
}

enum class ProxyMode(val label: String) {
    AUTO("Otomatis (bawaan)"),
    MANUAL("Manual")
}

/**
 * Konfigurasi proxy LEVEL-APP: berlaku untuk SEMUA WebView/akun sekaligus, bukan per akun.
 * Password disimpan plaintext di SharedPreferences karena EncryptedSharedPreferences tidak
 * ada di dependency saat ini.
 *
 * mode = AUTO: endpoint bawaan dipakai otomatis (tanpa input user), field manual diabaikan.
 * mode = MANUAL: host/port/tipe di bawah dipakai apa adanya.
 */
@Immutable
data class ProxySettings(
    val enabled: Boolean = false,
    val type: ProxyType = ProxyType.HTTP,
    val host: String = "",
    val port: String = "",
    val username: String = "",
    val password: String = "",
    val mode: ProxyMode = ProxyMode.AUTO
)

/** Kontrak data Group Chat Room (disepakati dengan NEXUS, jangan diubah sepihak). */
@Immutable
data class GroupRoom(
    val id: String,
    val name: String,
    val memberIds: List<String> = emptyList()
)

@Immutable
data class ChatMessage(
    val id: String,
    val roomId: String,
    val senderType: MessageSender,
    val senderAccountId: String,
    val text: String,
    val tsMillis: Long
)

@Immutable
data class WorkspaceGroup(
    val id: String,
    val name: String,
    val memberIds: List<String> = emptyList(),
    val routingMode: GroupRoutingMode = GroupRoutingMode.OFF
) {
    val isRelayEnabled: Boolean
        get() = routingMode == GroupRoutingMode.RELAY
}

enum class AccentPreset(
    val id: String,
    val label: String,
    val color: Color
) {
    TEAL("mint", "Teal", Color(0xFF1D4ED8)),
    YELLOW("amber", "Yellow", Color(0xFFB45309)),
    PINK("coral", "Pink", Color(0xFFB91C1C)),
    LAVENDER("lavender", "Violet", Color(0xFF4338CA)),
    ORANGE("emerald", "Orange", Color(0xFF047857)),
    CYAN("cyan", "Sky", Color(0xFF0369A1));

    companion object {
        fun fromId(id: String): AccentPreset =
            entries.firstOrNull { it.id == id } ?: TEAL
    }
}

@Immutable
data class MuseServiceBadges(
    val devicesCount: Int = -1,
    val otherDevicesText: String = "",
    val whatsappConnected: Boolean = false,
    val connectorsConnectedCount: Int = -1,
    val walletMethodsCount: Int = -1,
    val secureStoreCount: Int = -1,
    val scrapedAtEpochMs: Long = 0L
)

@Immutable
data class MuseApprovalItem(
    val index: Int,
    val title: String,
    val summary: String
)

@Immutable
data class MuseUsageQuota(
    val planName: String = "",
    val weeklyUsedPercent: Int? = null,
    val weeklyResetText: String = "",
    val additionalUsedPercent: Int? = null,
    val additionalLeftText: String = "",
    val additionalLeftValue: Long? = null,
    val additionalPermanent: Boolean = false,
    val syncedAtEpochMs: Long = 0L,
    val syncedAtText: String = ""
)

/** Hasil ukur region dari dalam WebView akun. */
@Immutable
data class RegionInfo(
    val ip: String = "",
    val country: String = "",
    val timeZone: String = "",
    val locale: String = ""
)

/** Status kesiapan nyata akun untuk kirim pesan grup. */
@Immutable
data class AccountSendStatus(
    val role: String = "unknown",
    val label: String = "",
    val reason: String = ""
) {
    val isReady: Boolean get() = role == "loaded"
}

@Immutable
data class MuseAccount(
    val id: String,
    val label: String,
    val status: AccountStatus = AccountStatus.NEW,
    val accentId: String = AccentPreset.TEAL.id,
    val lastOpenedText: String = "Belum dibuka",
    val targetUrl: String = MUSE_BASE_URL,
    val openCount: Int = 0,
    val totalSessionSeconds: Long = 0L,
    val lastOpenedEpochMs: Long = 0L,
    val usageQuota: MuseUsageQuota? = null,
    val detectedName: String? = null,
    val vmState: String? = null,
    val vmName: String? = null,
    val sessionExpired: Boolean = false,
    val unreadCount: Int = 0,
    val pendingApprovalsCount: Int = 0,
    val scheduledTasks: List<String> = emptyList(),
    val serviceBadges: MuseServiceBadges? = null,
    val pendingApprovals: List<MuseApprovalItem> = emptyList()
) {
    val accentColor: Color
        get() = AccentPreset.fromId(accentId).color

    val initials: String
        get() = label
            .trim()
            .split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifEmpty { "M" }

    companion object {
        const val MUSE_BASE_URL = "https://muse.ai"
    }
}

@Immutable
data class DailyActivityPoint(
    val dayLabel: String,
    val count: Int
)

@Immutable
data class HomeTelemetry(
    val appHeapUsedMb: Int = 0,
    val appHeapMaxMb: Int = 1,
    val deviceRamUsedGb: Float = 0f,
    val deviceRamTotalGb: Float = 0f,
    val deviceRamPercent: Int = 0,
    val profileStorageBytes: Long = 0L,
    val deviceFreeGb: Float = 0f,
    val webViewVersion: String = "-",
    val multiProfileSupported: Boolean = true,
    val warmWebViewCount: Int = 0,
    val cookieProfileCount: Int = 0,
    val museOnline: Boolean? = null,
    val museLatencyMs: Long? = null,
    val museHttpStatus: Int? = null,
    val isProbing: Boolean = false,
    val lastUpdatedText: String = "-"
)
