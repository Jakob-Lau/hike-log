package io.github.jakoblau.hikelog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test
    fun `versions are compared as numbers`() {
        assertTrue(AppUpdate.isNewer("1.10.0", "1.9.0"))
        assertTrue(AppUpdate.isNewer("1.1", "1.0.5"))
        assertFalse(AppUpdate.isNewer("1.0.0", "1.0.0"))
        assertFalse(AppUpdate.isNewer("1.0.0", "1.1.0"))
        assertFalse(AppUpdate.isNewer("2.0.0", "dev"))
    }

    @Test
    fun `only an APK of this repository is accepted`() {
        fun release(url: String) = """{"tag_name":"v1.2.0","assets":[{"browser_download_url":"$url"}]}"""
        val url = "https://github.com/Jakob-Lau/hike-log/releases/download/v1.2.0/hike-log.apk"
        assertEquals(AppUpdate.Release("1.2.0", url), AppUpdate.parse(release(url)))
        assertNull(AppUpdate.parse(release("https://example.com/hike-log.apk")))
    }
}
