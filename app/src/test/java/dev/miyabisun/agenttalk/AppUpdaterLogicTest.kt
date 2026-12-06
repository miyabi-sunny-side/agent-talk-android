package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterLogicTest {
    @Test
    fun comparesSemverProperly() {
        assertTrue(AppUpdaterLogic.isNewerVersion("0.1.0", "0.1.1"))
        assertTrue(AppUpdaterLogic.isNewerVersion("0.1.9", "0.2.0"))
        assertTrue(AppUpdaterLogic.isNewerVersion("0.9.9", "1.0.0"))
        assertFalse(AppUpdaterLogic.isNewerVersion("0.1.0", "0.1.0"))
        assertFalse(AppUpdaterLogic.isNewerVersion("0.2.0", "0.1.9"))
        assertFalse(AppUpdaterLogic.isNewerVersion("invalid", "0.1.1"))
    }

    @Test
    fun parsesReleaseAndChecksum() {
        val json = """
            {
              "tag_name": "v0.1.2",
              "draft": false,
              "prerelease": false,
              "body": "Bug fixes",
              "assets": [
                {"name": "agent-talk-android-v0.1.2.apk", "browser_download_url": "https://example.com/app.apk", "size": 2097152},
                {"name": "SHA256SUMS", "browser_download_url": "https://example.com/SHA256SUMS", "size": 120}
              ]
            }
        """.trimIndent()
        val info = AppUpdaterLogic.parseLatestRelease(json)!!
        assertEquals("0.1.2", info.version)
        assertEquals("agent-talk-android-v0.1.2.apk", info.apkName)
        assertEquals("https://example.com/SHA256SUMS", info.checksumUrl)
        assertEquals("2.0 MB", AppUpdaterLogic.formatBytes(info.apkSizeBytes))

        val hash = "a".repeat(64)
        val sums = "$hash  agent-talk-android-v0.1.2.apk\n"
        assertEquals(hash, AppUpdaterLogic.parseChecksumFor(sums, "agent-talk-android-v0.1.2.apk"))
        assertNull(AppUpdaterLogic.parseChecksumFor(sums, "other.apk"))
    }
}
