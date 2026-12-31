package com.bee

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class Bee(prefs: SharedPreferences) : TmdbProvider(prefs) {
    override var mainUrl = "https://miruro.tv"
    override var name = "Bee"
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    override fun accepts(item: JSONObject) = isAnime(item)

    override val mainPage = mainPageOf(
        "tv|discover/tv|&with_genres=16&with_original_language=ja&sort_by=popularity.desc" to "أنمي شائع",
        "tv|discover/tv|&with_genres=16&with_original_language=ja&sort_by=first_air_date.desc&vote_count.gte=10" to "أحدث الأنمي",
        "tv|discover/tv|&with_genres=16&with_original_language=ja&sort_by=vote_average.desc&vote_count.gte=200" to "الأعلى تقييماً",
        "movie|discover/movie|&with_genres=16&with_original_language=ja&sort_by=popularity.desc" to "أفلام أنمي",
    )

    private val arm = "https://arm.haglund.dev/api/v2/"

    /** أنمي TMDB (موسم/حلقة) -> (رقم AniList, رقم الحلقة داخله). */
    private suspend fun entry(id: String, movie: Boolean, season: Int, episode: Int): Pair<Int, Int>? {
        val list = fetchText("${arm}themoviedb?id=$id")?.let { runCatching { JSONArray(it) }.getOrNull() }.objects()
        val entries = list.filter { it.optInt("anilist") > 0 && (it.text("media") == "MOVIE") == movie }
        if (entries.isEmpty()) return null
        if (movie) return entries.singleOrNull()?.let { it.optInt("anilist") to 1 }
        val shows = entries.filter { it.text("media") in listOf("TV", "ONA", "TV_SHORT") }
        var same = shows.filter { !it.isNull("themoviedb-season") && it.optInt("themoviedb-season") == season }
        if (same.isEmpty()) same = shows.filter { !it.isNull("thetvdb-season") && it.optInt("thetvdb-season") == season }
        if (same.size == 1) return same[0].optInt("anilist") to episode
        if (same.size > 1) return split(same.map { it.optInt("anilist") }, episode)
        val whole = shows.singleOrNull { it.isNull("themoviedb-season") } ?: return null
        var absolute = episode
        if (season > 1) {
            val seasons = tmdb("tv/$id")?.optJSONArray("seasons").objects().filter { it.optInt("season_number") > 0 }
            val own = seasons.firstOrNull { it.optInt("season_number") == season } ?: return null
            if (episode <= own.optInt("episode_count")) {
                absolute += seasons.filter { it.optInt("season_number") < season }.sumOf { it.optInt("episode_count") }
            }
        }
        return whole.optInt("anilist") to absolute
    }

    /** موسم TMDB واحد قد يكون عدة أجزاء في AniList: ترتب حسب تاريخ العرض. */
    private suspend fun split(ids: List<Int>, episode: Int): Pair<Int, Int>? {
        val query = "query(\$i:[Int]){Page{media(id_in:\$i){id format episodes startDate{year month day}}}}"
        val body = JSONObject().put("query", query).put("variables", JSONObject().put("i", JSONArray(ids)))
        val res = app.post(
            "https://graphql.anilist.co",
            requestBody = body.toString().toRequestBody("application/json".toMediaType()),
        )
        val media = JSONObject(res.text).optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media")
            .objects()
            .filter { it.text("format") in listOf("TV", "TV_SHORT", "ONA") }
            .sortedBy {
                val d = it.optJSONObject("startDate")
                (d?.optInt("year", 9999) ?: 9999) * 10000 + (d?.optInt("month", 12) ?: 12) * 100 + (d?.optInt("day", 31) ?: 31)
            }
        var left = episode
        for (m in media) {
            val count = m.optInt("episodes")
            if (count == 0 || left <= count) return m.optInt("id") to left
            left -= count
        }
        return null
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
        val (anilist, number) = entry(id, movie, season.toIntOrNull()?.coerceAtLeast(1) ?: 1, episode.toIntOrNull()?.coerceAtLeast(1) ?: 1)
            ?: return false
        val json = fetchText("https://api.hiyori.tv/watch/bee/$anilist/sub/anikoto-$number", mapOf("User-Agent" to userAgent))
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false

        var found = 0
        var seconds = 0
        var usedHeaders = mapOf("User-Agent" to userAgent)
        val streams = json.optJSONArray("streams").objects()
            .filter { it.text("type") == "hls" && it.text("url") != null }
            .distinctBy { it.text("url") }.take(2)
        for ((index, stream) in streams.withIndex()) {
            val url = stream.text("url") ?: continue
            val headers = mutableMapOf("User-Agent" to userAgent)
            stream.text("referer")?.let { headers["Referer"] = it }
            val master = fetchText(url, headers) ?: continue
            if (!master.startsWith("#EXTM3U")) continue
            val clean = master.lines().filterNot { it.startsWith("#EXT-X-I-FRAME") }.joinToString("\n")
            emitQualities(if (streams.size > 1) "$name ${index + 1}" else name, url, clean, headers, callback)
            found++
            usedHeaders = headers
            if (seconds == 0) seconds = playlistSeconds(url, master, headers)
        }
        if (found == 0) return false

        var hasArabic = false
        var englishUrl: String? = null
        for (track in json.optJSONArray("subtitles").objects()) {
            val label = track.text("label") ?: track.text("language") ?: continue
            if (Regex("sign|song|forced", RegexOption.IGNORE_CASE).containsMatchIn(label)) continue
            val url = track.text("file") ?: track.text("url") ?: continue
            val isArabic = label.startsWith("arab", true)
            if (!isArabic && !label.startsWith("eng", true)) continue
            if (isArabic) hasArabic = true else englishUrl = englishUrl ?: url
            addSubtitle(isArabic, "", url, usedHeaders, subtitleCallback)
        }
        if (!hasArabic) {
            addSpareArabic(type, id, season, episode, seconds, englishUrl, usedHeaders, subtitleCallback)
        }
        return true
    }
}
