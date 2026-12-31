package com.dulo

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

class Dulo(prefs: SharedPreferences) : TmdbProvider(prefs) {
    override var mainUrl = "https://dulo.mov"
    override var name = "Dulo"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val headers get() = mapOf("User-Agent" to userAgent, "Referer" to "$mainUrl/")

    /** يقرأ عرض الفيديو من SPS داخل أول 128KB من قطعة TS. */
    private suspend fun pieceWidth(playlist: String, url: String): Int = try {
        val pieces = playlist.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (pieces.isEmpty()) 0 else {
            val res = app.get(resolve(url, pieces[pieces.size / 10]), headers = headers + ("Range" to "bytes=0-131071"))
            val bytes = res.okhttpResponse.body?.byteStream()?.use { input ->
                val buffer = ByteArray(131072)
                var n = 0
                while (n < buffer.size) {
                    val read = input.read(buffer, n, buffer.size - n)
                    if (read < 0) break
                    n += read
                }
                buffer.copyOf(n)
            } ?: ByteArray(0)
            H264.width(bytes)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        0
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val parts = data.substringAfterLast("/").split("|")
        if (parts.size < 4) return false
        val (type, id, season, episode) = parts
        val movie = type == "movie"
        val api = "$mainUrl/api/streams/resolve?tmdbId=$id" +
            (if (movie) "&type=movie" else "&type=tv&seasonId=$season&episodeId=$episode")
        val json = fetchText(api, headers)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false

        var found = 0
        var seconds = 0
        var hasArabic = false
        var englishUrl: String? = null
        val seen = HashSet<String>()
        for (source in json.optJSONArray("sources").objects().take(5)) {
            val url = source.text("url") ?: continue
            val list = fetchText(url, headers) ?: continue
            if (!list.startsWith("#EXTM3U")) continue
            val server = source.text("label").orEmpty().substringBefore("·").trim()
            val height = heightOf(pieceWidth(list, url))
            val label = listOf(name, server, if (height > 0) "${height}p" else "")
                .filter { it.isNotBlank() }.joinToString(" ")
            callback(newExtractorLink(name, label, url, ExtractorLinkType.M3U8) {
                referer = "$mainUrl/"
                quality = height
                this.headers = this@Dulo.headers
            })
            found++
            if (seconds == 0) seconds = playlistSeconds(url, list, headers)

            for (caption in source.optJSONArray("captions").objects()) {
                val sub = caption.text("url") ?: continue
                val code = caption.text("language")
                if (code != "ar" && code != "en" || !seen.add(sub)) continue
                if (code == "ar") hasArabic = true else englishUrl = englishUrl ?: sub
                addSubtitle(code == "ar", if (server.isBlank()) "" else " ($server)", sub, headers, subtitleCallback)
            }
        }
        if (found > 0 && !hasArabic) {
            addSpareArabic(type, id, season, episode, seconds, englishUrl, headers, subtitleCallback)
        }
        return found > 0
    }
}
