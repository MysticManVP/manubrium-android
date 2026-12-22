package app.manubrium.android.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test fun `compares versions by number`() {
        assertTrue(newer("v0.1.1", "0.1.0"))
        assertTrue(newer("0.10.0", "0.9.9"))
        assertTrue(newer("1.0", "0.99.99"))
        for (v in listOf("v0.1.0", "0.0.9", "", "nonsense", "0.1.0-beta")) assertFalse(v, newer(v, "0.1.0"))
    }

    @Test fun `finds the app and never leaves the releases page`() {
        val base = "https://github.com/MysticManVP/manubrium-android/releases/"
        fun release(page: String, assets: String) = Json.parseToJsonElement("""{"html_url":"$page","assets":[$assets]}""") as JsonObject
        val apk = """{"name":"manubrium-1.0.0.apk","browser_download_url":"${base}download/v1/manubrium-1.0.0.apk"}"""
        assertEquals("${base}download/v1/manubrium-1.0.0.apk", downloadLink(release("${base}tag/v1", """{"name":"notes.txt","browser_download_url":"${base}x"},$apk""")))
        assertEquals("${base}tag/v1", downloadLink(release("${base}tag/v1", "")))
        assertEquals("${base}latest", downloadLink(release("https://example.com/x", "")))
        assertEquals("${base}latest", downloadLink(release("${base}tag/v1", """{"name":"a.apk","browser_download_url":"https://example.com/a.apk"}""")))
    }
}
