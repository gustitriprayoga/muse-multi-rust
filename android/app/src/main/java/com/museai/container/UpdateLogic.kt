package com.museai.container

import org.json.JSONObject

enum class UpdateDecision {
    UP_TO_DATE,
    DOWNLOAD,
    ALREADY_DOWNLOADED,
    OFFLINE,
    CHECK_LATER
}

data class ReleaseInfo(
    val versionCode: Int?,
    val versionName: String,
    val apkUrl: String?,
    val sha256: String?,
    val notes: String
)

/**
 * Logika murni update APK: bisa diuji tanpa Android/network.
 * Aturan: cek maksimal sekali per 24 jam, unduh hanya bila versi rilis lebih baru
 * dari versi terpasang dan belum pernah diunduh.
 */
object UpdateLogic {
    const val DAY_MS = 24L * 60L * 60L * 1000L

    fun decide(
        installedCode: Int,
        latestCode: Int?,
        downloadedCode: Int,
        online: Boolean,
        nowMillis: Long,
        lastCheckAt: Long,
        force: Boolean
    ): UpdateDecision {
        if (!online) return UpdateDecision.OFFLINE
        if (!force && lastCheckAt > 0L && nowMillis - lastCheckAt < DAY_MS) {
            return UpdateDecision.CHECK_LATER
        }
        if (latestCode == null || latestCode <= installedCode) return UpdateDecision.UP_TO_DATE
        if (latestCode == downloadedCode) return UpdateDecision.ALREADY_DOWNLOADED
        return UpdateDecision.DOWNLOAD
    }

    /** 1.9.2 -> 10902, 2.0 -> 20000. Fallback bila release tidak menyebut versionCode. */
    fun versionNameToCode(name: String?): Int? {
        val digits = (name ?: "").trim().removePrefix("v").removePrefix("V")
        val match = Regex("^(\\d{1,3})(?:\\.(\\d{1,2}))?(?:\\.(\\d{1,2}))?").find(digits) ?: return null
        val major = match.groupValues.getOrNull(1)?.toIntOrNull() ?: return null
        val minor = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        val patch = match.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
        if (major <= 0) return null
        return major * 10000 + minor * 100 + patch
    }

    fun versionCodeFromText(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val match = Regex("(?i)(?:versioncode|version-code|vc)[^0-9]{0,8}(\\d{2,8})").find(text)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun sha256FromText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = Regex("(?i)sha-?256[^0-9a-f]{0,12}([0-9a-f]{64})").find(text)
        return match?.groupValues?.getOrNull(1)?.lowercase()
    }

    fun parseRelease(json: String?): ReleaseInfo? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(json)
            val tag = obj.optString("tag_name", "")
            val name = obj.optString("name", "")
            val body = obj.optString("body", "")
            val assets = obj.optJSONArray("assets")
            var apkUrl: String? = null
            var apkName = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val assetName = asset.optString("name", "")
                    if (!assetName.endsWith(".apk", ignoreCase = true)) continue
                    if (apkUrl == null || assetName.contains("android", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "").takeIf { it.isNotBlank() }
                        apkName = assetName
                        if (assetName.contains("android", ignoreCase = true)) break
                    }
                }
            }
            // versionCode eksplisit wajib; fallback nama versi hanya untuk tampilan,
            // bukan untuk memutuskan unduh (bisa salah bila skema versionCode berbeda).
            val code = versionCodeFromText(body)
                ?: versionCodeFromText(apkName)
                ?: versionCodeFromText(obj.optString("release_notes", ""))
            val versionName = tag.removePrefix("v").ifBlank { name }
            ReleaseInfo(
                versionCode = code,
                versionName = versionName,
                apkUrl = apkUrl,
                sha256 = sha256FromText(body),
                notes = body
            )
        }.getOrNull()
    }
}