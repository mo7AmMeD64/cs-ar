package com.cineruv

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.URLDecoder
import org.json.JSONObject

class Cineruv(prefs: SharedPreferences) : TmdbProvider(prefs) {
    override var mainUrl = "https://cineruv.website"
    override var name = "Cineruv"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val servers = linkedMapOf("cinejoy-ultra" to "Nebula", "vidnest" to "VidNest", "vidzee" to "VidZee")

    private fun originalUrl(url: String) =
        Regex("[?&]url=([^&]+)").find(url)?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") } ?: url

    private fun headersOf(source: JSONObject?): Map<String, String> {
        val map = mutableMapOf("User-Agent" to userAgent)
        source?.optJSONObject("headers")?.let { h -> h.keys().forEach { map[it] = h.optString(it) } }
        return map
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
        val api = "https://api.cineruv.website/api/stream?tmdbId=$id" +
            (if (movie) "&type=movie" else "&type=tv&season=$season&episode=$episode")
        val json = fetchText(api, mapOf("User-Agent" to userAgent, "Accept" to "application/json"))
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        val sources = json.optJSONArray("primarySources").objects()
        val indian = Regex("hindi|tamil|telugu|kannada|malayalam|bengali", RegexOption.IGNORE_CASE)
        val indianAudio = Regex("TYPE=AUDIO[^\\n]*(LANGUAGE=\"(hi|ta|te|kn|ml|bn)[^\\n]*DEFAULT=YES|DEFAULT=YES[^\\n]*LANGUAGE=\"(hi|ta|te|kn|ml|bn))", RegexOption.IGNORE_CASE)

        // مدة كل سيرفر عمل، لمطابقة الترجمة معه
        val lengths = LinkedHashMap<String, Int>()
        for ((serverId, label) in servers) {
            if (!prefs.getBoolean("server_$serverId", true)) continue
            val candidates = sources.filter {
                it.text("providerId") == serverId && it.text("type") == "hls" &&
                    !indian.containsMatchIn(it.text("language").orEmpty())
            }
            for (source in candidates) {
                val url = originalUrl(source.text("url") ?: continue)
                val headers = headersOf(source)
                val master = fetchText(url, headers) ?: continue
                if (!master.startsWith("#EXTM3U") || indianAudio.containsMatchIn(master)) continue
                val seconds = playlistSeconds(url, master, headers)
                if (seconds <= 0) continue
                emitQualities("$name $label", url, master, headers, callback)
                lengths[serverId] = seconds
                break
            }
        }
        if (lengths.isEmpty()) return false

        var hasArabic = false
        var englishUrl: String? = null
        var englishHeaders = emptyMap<String, String>()
        val count = HashMap<String, Int>()
        for (sub in json.optJSONArray("subtitles").objects()) {
            val code = sub.text("language").orEmpty().lowercase()
            if ("forced" in code) continue
            val isArabic = code.startsWith("ar")
            if (!isArabic && !code.startsWith("en")) continue
            val provider = sub.text("id").orEmpty().replace(Regex("-sub-\\d+$"), "")
            val url = originalUrl(sub.text("url") ?: continue)
            val headers = headersOf(sources.firstOrNull { it.text("providerId") == provider })
            val label = servers[provider]?.let { " ($it)" }.orEmpty()
            if (isArabic) {
                // لا تُعرض ترجمة نسخة أخرى إلا إذا وافقت مدتها مدة أحد الروابط
                if (provider !in lengths) {
                    val end = fetchText(url, headers)?.let { cueStarts(it).lastOrNull() } ?: continue
                    if (lengths.values.none { end <= it + 10 && end > it * 0.85 }) continue
                }
                hasArabic = true
            } else if (englishUrl == null) {
                englishUrl = url
                englishHeaders = headers
            }
            val key = if (isArabic) "ar" else "en"
            if ((count[key] ?: 0) >= 4) continue
            count[key] = (count[key] ?: 0) + 1
            addSubtitle(isArabic, label, url, headers, subtitleCallback)
        }
        if (!hasArabic) {
            addSpareArabic(type, id, season, episode, lengths.values.first(), englishUrl, englishHeaders, subtitleCallback)
        }
        return true
    }
}
