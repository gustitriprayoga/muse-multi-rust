package com.museai.container

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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

    data class State(
        val checking: Boolean = false,
        val availableVersion: String = "",
        val availableCode: Int? = null,
        val apkFile: File? = null,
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

    fun check(force: Boolean, onState: (State) -> Unit = {}) {
        val now = System.currentTimeMillis()
        val lastCheckAt = prefs.getLong(KEY_LAST_CHECK, 0L)
        val downloadedCode = prefs.getInt(KEY_DOWNLOADED_CODE, 0)
        val installed = installedVersionCode()
        val cachedVersion = prefs.getString(KEY_AVAILABLE_VERSION, "").orEmpty()
        val cachedCode = prefs.getInt(KEY_AVAILABLE_CODE, 0).takeIf { it > 0 }

        if (!force && lastCheckAt > 0L && now - lastCheckAt < UpdateLogic.DAY_MS) {
            val file = downloadedFile(downloadedCode)
            val cachedApk = file.takeIf { downloadedCode > installed && it.exists() }
            onState(
                State(
                    checking = false,
                    availableVersion = cachedVersion,
                    availableCode = cachedCode,
                    apkFile = cachedApk,
                    message = when {
                        cachedApk != null -> "Update $cachedVersion siap dipasang."
                        cachedCode != null && cachedCode > installed -> "Update $cachedVersion tersedia."
                        else -> "Sudah versi terbaru."
                    }
                )
            )
            return
        }

        onState(State(checking = true, message = "Memeriksa update…"))
        Thread {
            val state = runCatching { fetchAndDecide(force) }.getOrElse { err ->
                State(checking = false, message = "Cek update gagal: ${err.message ?: "tidak diketahui"}", failed = true)
            }
            prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            if (state.apkFile != null) notifyAvailable(state)
            android.os.Handler(appContext.mainLooper).post { onState(state) }
        }.apply { isDaemon = true }.start()
    }

    private fun fetchAndDecide(force: Boolean): State {
        val now = System.currentTimeMillis()
        val installed = installedVersionCode()
        val downloadedCode = prefs.getInt(KEY_DOWNLOADED_CODE, 0)
        val conn = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 15000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MuseMulti-Android/${appVersionName()}")
        }
        try {
            val status = conn.responseCode
            if (status == 403 || status == 429 || conn.getHeaderField("X-RateLimit-Remaining") == "0") {
                return State(
                    checking = false,
                    message = "Batas cek GitHub tercapai. Coba lagi nanti.",
                    failed = true
                )
            }
            if (status !in 200..299) {
                return State(checking = false, message = "GitHub membalas HTTP $status.", failed = true)
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val release = UpdateLogic.parseRelease(body)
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
                online = true,
                nowMillis = now,
                lastCheckAt = 0L,
                force = force
            )
            return when (decision) {
                UpdateDecision.UP_TO_DATE -> State(
                    checking = false,
                    availableVersion = release.versionName,
                    availableCode = release.versionCode,
                    message = "Sudah versi terbaru."
                )
                UpdateDecision.OFFLINE -> State(checking = false, message = "Tidak ada koneksi.", failed = true)
                UpdateDecision.CHECK_LATER -> State(checking = false, message = "Sudah dicek hari ini.")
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
                        download(release, installed, downloadedCode)
                    }
                }
                UpdateDecision.DOWNLOAD -> download(release, installed, downloadedCode)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun download(release: ReleaseInfo, installed: Int, downloadedCode: Int): State {
        val url = release.apkUrl
            ?: return State(checking = false, message = "Rilis tidak menyertakan APK.", failed = true)
        val code = release.versionCode ?: return State(checking = false, message = "versionCode rilis tidak terbaca.", failed = true)
        if (code <= installed) return State(checking = false, message = "Sudah versi terbaru.")
        if (code == downloadedCode && downloadedFile(code).exists()) {
            return State(
                checking = false,
                availableVersion = release.versionName,
                availableCode = code,
                apkFile = downloadedFile(code),
                message = "Update ${release.versionName} sudah terunduh."
            )
        }

        purgeOldFiles(keepCode = code)
        val target = downloadedFile(code)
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

    private fun notifyAvailable(state: State) {
        if (state.apkFile == null) return
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Update APK", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Pemberitahuan versi APK baru yang siap dipasang"
                }
            )
        }
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.updates", state.apkFile)
        val install = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            appContext,
            7001,
            install,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Update tersedia ${state.availableVersion}")
            .setContentText("Ketuk untuk memasang APK baru.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        runCatching { NotificationManagerCompat.from(appContext).notify(7001, notification) }
    }

    private fun canInstallUnknownApps(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()

    fun installPermissionMissing(): Boolean = !canInstallUnknownApps()

    companion object {
        private const val RELEASE_API =
            "https://api.github.com/repos/gustitriprayoga/muse-multi-rust/releases/latest"
        private const val PREFS = "muse_updates"
        private const val KEY_LAST_CHECK = "lastCheckAt"
        private const val KEY_DOWNLOADED_CODE = "downloadedVersionCode"
        private const val KEY_AVAILABLE_VERSION = "availableVersionName"
        private const val KEY_AVAILABLE_CODE = "availableVersionCode"
        private const val CHANNEL = "muse_app_updates"
    }
}