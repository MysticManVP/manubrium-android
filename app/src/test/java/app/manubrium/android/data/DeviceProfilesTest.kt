package app.manubrium.android.data

import androidx.media3.common.MimeTypes
import app.manubrium.android.core.JellyfinJson
import app.manubrium.android.core.Settings
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProfilesTest {
    /** Codec to the levels its decoder has per profile. */
    private class Fake(
        val codecs: Map<String, Map<Int, Int>>,
        override val hdr: Set<Int> = emptySet(),
        val soft: Boolean = true,
        override val model: String = "Phone",
    ) : Hardware {
        override fun has(mime: String) = mime in codecs
        override fun maxLevel(mime: String, vararg profiles: Int) = codecs[mime]?.filterKeys { it in profiles }?.values?.maxOrNull() ?: 0
        override fun maxSize(mime: String) = if (has(mime)) 3840 to 2160 else null
        override fun severalAtOnce(mime: String) = true
        override fun software(mime: String) = soft
        override fun passthrough(mime: String) = false
        override val stereo = true
        override val device = "phone"
    }

    private val h264 = MimeTypes.VIDEO_H264 to mapOf(0x1 to 0x4000, 0x8 to 0x8000)
    private val hevc10 = MimeTypes.VIDEO_H265 to mapOf(0x1 to 0x10000, 0x2 to 0x10000)
    private val dolby = MimeTypes.VIDEO_DOLBY_VISION to mapOf(0x20 to 0x100)

    private fun ranges(p: Profile, codec: String, container: String? = null) =
        p.codecProfiles.first { it.codec == codec && it.container == container }.conditions.first { it.property == "VideoRangeType" }.value.split('|')

    @Test fun `levels are written the server's way`() {
        assertEquals(10, avcLevel(0x1))
        assertEquals(51, avcLevel(0x8000))
        assertEquals(153, hevcLevel(0x10000))
        assertEquals(153, hevcLevel(0x20000))
        assertEquals(186, hevcLevel(1 shl 30))
    }

    @Test fun `offers only what plays`() {
        val p = buildProfile(Fake(mapOf(h264)), Settings(), false)
        val mkv = p.directPlayProfiles.first { it.container == "mkv" }
        assertEquals("h264", mkv.videoCodec)
        assertTrue("truehd" in mkv.audioCodec!!)
        assertFalse(p.directPlayProfiles.any { it.type == "Video" && it.videoCodec.isNullOrEmpty() })
        assertEquals(listOf("ts"), p.transcodingProfiles.filter { it.type == "Video" }.map { it.container })
        val quiet = buildProfile(Fake(mapOf(h264), soft = false), Settings(), false).directPlayProfiles.first { it.container == "mkv" }
        assertFalse("dts" in quiet.audioCodec!!)
    }

    @Test fun `follows the settings`() {
        val hw = Fake(mapOf(h264, hevc10, MimeTypes.VIDEO_AV1 to mapOf(1 to 0x2000)))
        assertEquals("h264,hevc,av1", buildProfile(hw, Settings(), false).directPlayProfiles.first { it.container == "mkv" }.videoCodec)
        assertEquals("h264", buildProfile(hw, Settings(allowHevc = false, allowAv1 = false), false).directPlayProfiles.first { it.container == "mkv" }.videoCodec)
        assertFalse(buildProfile(hw, Settings(softwareAudio = false), false).directPlayProfiles.any { "dts" in it.audioCodec.orEmpty() })
        fun embedded(burn: Boolean) = buildProfile(hw, Settings(), burn).subtitleProfiles.any { it.format == "pgssub" && it.method == "Embed" }
        assertTrue(embedded(false))
        assertFalse(embedded(true))
    }

    @Test fun `HDR depends on the screen and the decoder`() {
        val codecs = mapOf(h264, hevc10, dolby)
        assertEquals(listOf("SDR", "DOVIWithSDR"), ranges(buildProfile(Fake(codecs), Settings(), false), "hevc"))
        val hdr10 = ranges(buildProfile(Fake(codecs, setOf(2)), Settings(), false), "hevc")
        assertTrue(hdr10.containsAll(listOf("HDR10", "HLG", "DOVIWithHDR10", "DOVIWithHDR10Plus")))
        assertFalse("DOVI" in hdr10)
        val full = buildProfile(Fake(codecs, setOf(1, 2, 3)), Settings(), false)
        assertTrue("DOVI" in ranges(full, "hevc"))
        assertFalse("DOVIWithEL" in ranges(full, "hevc"))
        assertFalse(ranges(full, "hevc", "ts").any { it.startsWith("DOVI") })
        val layers = buildProfile(Fake(codecs + (MimeTypes.VIDEO_DOLBY_VISION to mapOf(0x80 to 1)), setOf(1, 2)), Settings(), false)
        assertTrue(ranges(layers, "hevc").containsAll(listOf("DOVIWithEL", "DOVIWithELHDR10Plus")))
        val stick = ranges(buildProfile(Fake(codecs, setOf(1, 2), model = "AFTKA"), Settings(), false), "hevc")
        assertFalse("DOVIWithHDR10Plus" in stick)
    }

    @Test fun `uses the server's names`() {
        val text = JellyfinJson.encodeToJsonElement(buildProfile(Fake(mapOf(h264)), Settings(), false)).toString()
        assertTrue(text.contains("\"DirectPlayProfiles\"") && text.contains("\"IsRequired\":false") && text.contains("\"MaxAudioChannels\":\"2\""))
    }
}
