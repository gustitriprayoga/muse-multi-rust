package com.museai.container

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Pemeriksa update APK dari GitHub Releases.
 * - Maksimal sekali per 24 jam (kecuali tombol "Cek Update" manual).
 * - Hanya mengunduh bila versionCode rilis > versionCode terpasang dan belum pernah diunduh.
 * - Offline / rate limit GitHub tidak memicu retry beruntun.
 */
class UpdateChecker(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        cleanupInstalledCache()
    }

    /** Setelah versi terpasang, file APK cache lama tidak diperlukan lagi. */
    fun cleanupInstalledCache() {
        val installed = installedVersionCode()
        val downloaded = prefs.getInt(KEY_DOWNLOADED_CODE, 0)
        if (downloaded in 1..installed) {
            updatesDir().listFiles()?.forEach { it.delete() }
            prefs.edit().remove(KEY_DOWNLOADED_CODE).remove(KEY_AVAILABLE_VERSION).remove(KEY_AVAILABLE_CODE).apply()
        }
    }

    data class State(
        val checking: Boolean = false,
        val availableVersion: String = "",
        val availableCode: Int? = null,
        val apkFile: File? = null,
        val pendingRelease: ReleaseInfo? = null,
        val message: String = "",
        val failed: Boolean = false
    )

    fun installedVersionCode(): Int {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
    }

    /** Hanya dipanggil dari tombol Cek Update; tidak ada pengecekan otomatis. */
    fun check(onState: (State) -> Unit = {}) {
        onState(State(checking = true, message = "Memeriksa update…"))
        Thread {
            val state = runCatching { fetchAndDecide() }.getOrElse { err ->
                State(checking = false, message = "Cek update gagal: ${err.message ?: "tidak diketahui"}", failed = true)
            }
            android.os.Handler(appContext.mainLooper).post { onState(state) }
        }.apply { isDaemon = true }.start()
    }

    private data class ReleaseResponse(
        val status: Int,
        val body: String?,
        val rateRemaining: String?
    )

    private fun fetchReleaseResponse(): ReleaseResponse {
        val conn = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 15000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MuseMulti-Android/${appVersionName()}")
        }
        try {
            val status = conn.responseCode
            val remaining = conn.getHeaderField("X-RateLimit-Remaining")
            val body = if (status in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
            return ReleaseResponse(status, body, remaining)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAndDecide(): State {
        val installed = installedVersionCode()
        val downloadedCode = prefs.getInt(KEY_DOWNLOADED_CODE, 0)
        val response = fetchReleaseResponse()
        if (UpdateLogic.isRateLimited(response.status, response.rateRemaining)) {
            return State(checking = false, message = UpdateLogic.RATE_LIMIT_MESSAGE, failed = true)
        }
        if (response.status !in 200..299) {
            return State(checking = false, message = "GitHub membalas HTTP ${response.status}.", failed = true)
        }
        val release = UpdateLogic.parseRelease(response.body)
            ?: return State(checking = false, message = "Format rilis tidak dikenali.", failed = true)
        prefs.edit()
            .putString(KEY_AVAILABLE_VERSION, release.versionName)
            .putInt(KEY_AVAILABLE_CODE, release.versionCode ?: 0)
            .apply()

        if (release.versionCode == null) {
            return State(
                checking = false,
                availableVersion = release.versionName,
                message = "Rilis ${release.versionName} tersedia, tetapi versionCode tidak terbaca. Unduh manual dari GitHub.",
                failed = true
            )
        }
        val decision = UpdateLogic.decide(
            installedCode = installed,
            latestCode = release.versionCode,
            downloadedCode = downloadedCode,
            online = true
        )
        return when (decision) {
            UpdateDecision.UP_TO_DATE -> State(
                checking = false,
                availableVersion = release.versionName,
                availableCode = release.versionCode,
                message = "Sudah versi terbaru."
            )
            UpdateDecision.OFFLINE -> State(checking = false, message = "Tidak ada koneksi.", failed = true)
            UpdateDecision.ALREADY_DOWNLOADED -> {
                val existing = downloadedFile(downloadedCode)
                if (existing.exists()) {
                    State(
                        checking = false,
                        availableVersion = release.versionName,
                        availableCode = release.versionCode,
                        apkFile = existing,
                        message = "Update ${release.versionName} sudah terunduh."
                    )
                } else {
                    State(
                        checking = false,
                        availableVersion = release.versionName,
                        availableCode = release.versionCode,
                        pendingRelease = release,
                        message = updateAvailableMessage(release)
                    )
                }
            }
            UpdateDecision.DOWNLOAD -> State(
                checking = false,
                availableVersion = release.versionName,
                availableCode = release.versionCode,
                pendingRelease = release,
                message = updateAvailableMessage(release)
            )
        }
    }

    private fun updateAvailableMessage(release: ReleaseInfo): String {
        val size = release.sizeLabel()
        val suffix = if (size.isNotEmpty()) " ($size)" else ""
        return "Update tersedia ${release.versionName}$suffix. Tekan Unduh & Pasang."
    }

    /** Dipicu tombol Unduh & Pasang: sinkron ke rilis terbaru, unduh sekali, verifikasi SHA256. */
    fun downloadAndPrepare(onState: (State) -> Unit = {}) {
        onState(State(checking = true, message = "Menyiapkan unduhan…"))
        Thread {
            val state = runCatching {
                val response = fetchReleaseResponse()
                when {
                    UpdateLogic.isRateLimited(response.status, response.rateRemaining) ->
                        State(checking = false, message = UpdateLogic.RATE_LIMIT_MESSAGE, failed = true)
                    response.status !in 200..299 ->
                        State(checking = false, message = "GitHub membalas HTTP ${response.status}.", failed = true)
                    else -> {
                        val release = UpdateLogic.parseRelease(response.body)
                        when {
                            release == null ->
                                State(checking = false, message = "Format rilis tidak dikenali.", failed = true)
                            release.versionCode == null ->
                                State(checking = false, message = "versionCode rilis tidak terbaca.", failed = true)
                            release.versionCode <= installedVersionCode() ->
                                State(checking = false, message = "Sudah versi terbaru.")
                            else -> download(
                                release,
                                installedVersionCode(),
                                prefs.getInt(KEY_DOWNLOADED_CODE, 0)
                            )
                        }
                    }
                }
            }.getOrElse { err ->
                State(checking = false, message = "Unduh gagal: ${err.message ?: "tidak diketahui"}", failed = true)
            }
            android.os.Handler(appContext.mainLooper).post { onState(state) }
        }.apply { isDaemon = true }.start()
    }

    private fun download(release: ReleaseInfo, installed: Int, downloadedCode: Int): State {
        val url = release.apkUrl
            ?: return State(checking = false, message = "Rilis tidak menyertakan APK.", failed = true)
        val code = release.versionCode ?: return State(checking = false, message = "versionCode rilis tidak terbaca.", failed = true)
        if (code <= installed) return State(checking = false, message = "Sudah versi terbaru.")
        val target = downloadedFile(code)
        val expectedExisting = release.sha256
        if (target.exists() && (expectedExisting == null || sha256(target).equals(expectedExisting, ignoreCase = true))) {
            prefs.edit().putInt(KEY_DOWNLOADED_CODE, code).apply()
            return State(
                checking = false,
                availableVersion = release.versionName,
                availableCode = code,
                apkFile = target,
                message = "Update ${release.versionName} sudah ada di cache."
            )
        }

        purgeOldFiles(keepCode = code)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MuseMulti-Android/${appVersionName()}")
        }
        try {
            if (conn.responseCode !in 200..299) {
                return State(checking = false, message = "Unduh APK gagal (HTTP ${conn.responseCode}).", failed = true)
            }
            conn.inputStream.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
        } finally {
            conn.disconnect()
        }

        val expected = release.sha256
        if (expected != null) {
            val actual = sha256(tmp)
            if (!actual.equals(expected, ignoreCase = true)) {
                tmp.delete()
                return State(checking = false, message = "Checksum APK tidak cocok, unduhan dibatalkan.", failed = true)
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.delete()
            return State(checking = false, message = "Gagal menyimpan APK.", failed = true)
        }
        prefs.edit().putInt(KEY_DOWNLOADED_CODE, code).apply()
        return State(
            checking = false,
            availableVersion = release.versionName,
            availableCode = code,
            apkFile = target,
            message = "Update ${release.versionName} siap dipasang."
        )
    }

    private fun purgeOldFiles(keepCode: Int) {
        val dir = updatesDir()
        dir.listFiles()?.forEach { file ->
            if (!file.name.contains("-$keepCode.apk")) file.delete()
        }
    }

    private fun updatesDir(): File = File(appContext.cacheDir, "updates")

    private fun downloadedFile(code: Int): File = File(updatesDir(), "muse-multi-$code.apk")

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun appVersionName(): String =
        runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }
            .getOrNull() ?: "unknown"

    fun install(file: File) {
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    private fun canInstallUnknownApps(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()

    fun installPermissionMissing(): Boolean = !canInstallUnknownApps()

    companion object {
        private const val RELEASE_API =
            "https://api.github.com/repos/gustitriprayoga/muse-multi-rust/releases/latest"
        private const val PREFS = "muse_updates"
        private const val KEY_DOWNLOADED_CODE = "downloadedVersionCode"
        private const val KEY_AVAILABLE_VERSION = "availableVersionName"
        private const val KEY_AVAILABLE_CODE = "availableVersionCode"
    }
}