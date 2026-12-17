package com.museai.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateLogicTest {
    @Test
    fun sameVersionDoesNotDownload() {
        assertEquals(
            UpdateDecision.UP_TO_DATE,
            UpdateLogic.decide(19, 19, 0, true)
        )
        assertEquals(
            UpdateDecision.UP_TO_DATE,
            UpdateLogic.decide(19, 18, 0, true)
        )
    }

    @Test
    fun newerVersionDownloadsOnce() {
        assertEquals(
            UpdateDecision.DOWNLOAD,
            UpdateLogic.decide(19, 20, 0, true)
        )
        assertEquals(
            UpdateDecision.ALREADY_DOWNLOADED,
            UpdateLogic.decide(19, 20, 20, true)
        )
    }

    @Test
    fun offlineDoesNotRetry() {
        assertEquals(
            UpdateDecision.OFFLINE,
            UpdateLogic.decide(19, 20, 0, false)
        )
    }

    @Test
    fun parsesVersionNamesAndReleaseAssets() {
        assertEquals(10902, UpdateLogic.versionNameToCode("v1.9.2"))
        assertEquals(20000, UpdateLogic.versionNameToCode("2.0"))
        assertNull(UpdateLogic.versionNameToCode("nightly"))
        assertEquals(23, UpdateLogic.versionCodeFromText("versionCode: 23"))

        val json = """
            {
              "tag_name": "v1.9.2",
              "name": "Muse 1.9.2",
              "body": "versionCode 20\nsha256: ${"a".repeat(64)}",
              "assets": [
                {"name": "muse-multi-akun.exe", "browser_download_url": "https://example.test/app.exe"},
                {"name": "muse-multi-akun-android.apk", "browser_download_url": "https://example.test/app.apk"}
              ]
            }
        """.trimIndent()
        val release = UpdateLogic.parseRelease(json)
        assertEquals(20, release?.versionCode)
        assertEquals("https://example.test/app.apk", release?.apkUrl)
        assertEquals("a".repeat(64), release?.sha256)
    }

    @Test
    fun rateLimitStatusesAreDetected() {
        assertTrue(UpdateLogic.isRateLimited(403, null))
        assertTrue(UpdateLogic.isRateLimited(429, null))
        assertTrue(UpdateLogic.isRateLimited(200, "0"))
        org.junit.Assert.assertFalse(UpdateLogic.isRateLimited(200, "42"))
        assertEquals("Batas cek versi tercapai, coba lagi nanti.", UpdateLogic.RATE_LIMIT_MESSAGE)
    }

    @Test
    fun assetSizeIsRenderedForUi() {
        val json = """
            {"tag_name":"v1.9.2","body":"versionCode 20","assets":[
              {"name":"muse-multi-akun-android-vc20.apk","size":16777216,"browser_download_url":"https://e.test/a.apk"}]}
        """.trimIndent()
        val release = UpdateLogic.parseRelease(json)
        assertEquals("16.0 MB", release?.sizeLabel())
        assertEquals(20, release?.versionCode)
    }

    @Test
    fun checksumIsOptional() {
        val json = """
            {"tag_name":"v1.9.3","assets":[{"name":"x.apk","browser_download_url":"https://e.test/x.apk"}]}
        """.trimIndent()
        val release = UpdateLogic.parseRelease(json)
        // Tanpa versionCode eksplisit, jangan menebak dari versionName.
        assertNull(release?.versionCode)
        assertEquals(UpdateDecision.UP_TO_DATE, UpdateLogic.decide(19, release?.versionCode, 0, true))
        assertNull(release?.sha256)
        val notes = "No checksum here"
        assertNull(UpdateLogic.sha256FromText(notes))
        assertTrue(UpdateLogic.parseRelease("not json") == null)
    }
}