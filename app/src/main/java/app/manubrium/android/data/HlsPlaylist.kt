package app.manubrium.android.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** The playlists of a converted copy. Every address is checked to be on [server] and loses its key. */
internal class HlsPlaylist(server: String) {
    private val root = server.trimEnd('/')
    private val home = root.toHttpUrlOrNull() ?: throw Stop("The server's address isn't valid.")

    /** A path as the server gives it, "/videos/..." */
    fun address(path: String): HttpUrl {
        // without the slash, "@other.host/" would become part of the host name
        if (!path.startsWith("/")) throw Stop(ELSEWHERE)
        return own((root + path).toHttpUrlOrNull())
    }

    /** The first version in a master playlist, or null if [text] lists the pieces itself. */
    fun variant(text: String, at: HttpUrl): HttpUrl? {
        val lines = lines(text)
        val info = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
        if (info < 0) return null
        return own(at.resolve(lines.drop(info + 1).find { !it.startsWith("#") } ?: throw IOException("Unexpected answer")))
    }

    fun pieces(text: String, at: HttpUrl): List<HttpUrl> {
        val lines = lines(text)
        // cut off on the way, or still growing
        if ("#EXT-X-ENDLIST" !in lines) throw IOException("Unexpected answer")
        // only whole, open MPEG-TS pieces make a playable file when joined
        if (lines.any { UNJOINABLE.containsMatchIn(it) }) throw Stop(UNUSABLE)
        return lines.filter { !it.startsWith("#") }.map { own(at.resolve(it)) }.ifEmpty { throw Stop(UNUSABLE) }
    }

    private fun lines(text: String): List<String> {
        val lines = text.removePrefix("\uFEFF").lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.firstOrNull()?.startsWith("#EXTM3U") != true) throw IOException("Unexpected answer")
        return lines
    }

    private fun own(url: HttpUrl?): HttpUrl {
        val base = home.encodedPath.trimEnd('/') + "/"
        if (url == null || url.scheme != home.scheme || url.host != home.host || url.port != home.port || !url.encodedPath.startsWith(base)) throw Stop(ELSEWHERE)
        return withoutKey(url.newBuilder().username("").password("").fragment(null).build().toString()).toHttpUrlOrNull() ?: throw Stop(ELSEWHERE)
    }

    private companion object {
        const val ELSEWHERE = "The server pointed to another address, so the download was stopped."
        const val UNUSABLE = "The server couldn't convert this title."
        val UNJOINABLE = Regex("^#EXT-X-(MAP|BYTERANGE|KEY:(?!.*METHOD=NONE))")
    }
}
