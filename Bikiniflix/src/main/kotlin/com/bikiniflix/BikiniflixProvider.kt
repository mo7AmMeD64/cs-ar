package com.bikiniflix

import android.content.SharedPreferences
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class BikiniflixProvider(private val prefs: SharedPreferences) : MainAPI() {
    override var mainUrl = "https://bikiniflix.xyz"
    override var name = "Bikiniflix"
    override var lang = "ar"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val media = "https://media.bikiniflix.xyz"
    private val spare = "https://sub.1x2.space"
    private val userAgent =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    private val siteHeaders
        get() = mapOf("User-Agent" to userAgent, "Referer" to "$mainUrl/", "Origin" to mainUrl)

    private val arabic get() = prefs.getBoolean("arabic_titles", true)
    private val language get() = if (arabic) "ar-SA" else "en-US"
    private val tmdbKey
        get() = prefs.getString("tmdb_key", "").orEmpty().ifBlank { "06f120992cfacd7c118f6e7086d23544" }

    // ---------------------------------------------------------------- TMDB

    private suspend fun tmdb(path: String, query: String = ""): JSONObject? = try {
        val res = app.get("https://api.themoviedb.org/3/$path?api_key=$tmdbKey$query")
        if (res.code == 200) JSONObject(res.text) else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun image(path: String?, size: String = "w500") = path?.let { "https://image.tmdb.org/t/p/$size$it" }

    private fun isAnime(item: JSONObject): Boolean {
        val ids = item.optJSONArray("genre_ids")
        val animation = if (ids != null) (0 until ids.length()).any { ids.optInt(it) == 16 }
        else item.optJSONArray("genres").objects().any { it.optInt("id") == 16 }
        return animation && item.optString("original_language") == "ja"
    }

    private fun toSearch(item: JSONObject, fallbackType: String): SearchResponse? {
        val type = item.text("media_type") ?: fallbackType
        if (type != "movie" && type != "tv") return null
        val id = item.optInt("id").takeIf { it > 0 } ?: return null
        val title = item.text("title") ?: item.text("name") ?: return null
        if (isAnime(item)) return null
        val url = "$mainUrl/tmdb/$type/$id"
        val poster = image(item.text("poster_path"))
        val rating = Score.from10(item.optDouble("vote_average", 0.0).takeIf { it > 0 }?.toString())
        return when {
            type == "movie" -> newMovieSearchResponse(title, url, TvType.Movie) {
                posterUrl = poster
                score = rating
            }
            else -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                posterUrl = poster
                score = rating
            }
        }
    }

    override val mainPage = mainPageOf(
        "movie|trending/movie/week|" to "أفلام رائجة",
        "tv|trending/tv/week|" to "مسلسلات رائجة",
        "movie|movie/popular|" to "أفلام شائعة",
        "tv|tv/popular|" to "مسلسلات شائعة",
        "movie|movie/top_rated|" to "الأعلى تقييماً (أفلام)",
        "tv|tv/top_rated|" to "الأعلى تقييماً (مسلسلات)",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (type, path, extra) = request.data.split("|", limit = 3)
        val data = tmdb(path, "&language=$language&page=$page$extra")
        val items = data?.optJSONArray("results").objects().mapNotNull { toSearch(it, type) }
        return newHomePageResponse(request, items, page < (data?.optInt("total_pages") ?: 0))
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val data = tmdb("search/multi", "&language=$language&page=$page&query=$encoded")
        val items = data?.optJSONArray("results").objects().mapNotNull { toSearch(it, "") }
        return newSearchResponseList(items, page < (data?.optInt("total_pages") ?: 0))
    }

    // ---------------------------------------------------------------- details

    override suspend fun load(url: String): LoadResponse {
        val type = url.substringBeforeLast("/").substringAfterLast("/")
        val id = url.substringAfterLast("/")
        val info = tmdb("$type/$id", "&language=$language") ?: throw ErrorLoadingException("تعذّر جلب التفاصيل")
        val english = if (info.text("overview") == null) tmdb("$type/$id", "&language=en-US") else null

        val title = info.text("title") ?: info.text("name") ?: throw ErrorLoadingException("No title")
        val overview = info.text("overview") ?: english?.text("overview")
        val year = (info.text("release_date") ?: info.text("first_air_date"))?.take(4)?.toIntOrNull()
        val genres = info.optJSONArray("genres").objects().mapNotNull { it.text("name") }
        val poster = image(info.text("poster_path"))
        val back = image(info.text("backdrop_path"), "w1280")
        val rating = Score.from10(info.optDouble("vote_average", 0.0).takeIf { it > 0 }?.toString())

        if (type == "movie") {
            return newMovieLoadResponse(title, url, TvType.Movie, "movie|$id|0|0") {
                posterUrl = poster
                backgroundPosterUrl = back
                plot = overview
                this.year = year
                tags = genres
                score = rating
                duration = info.optInt("runtime").takeIf { it > 0 }
            }
        }

        val numbers = info.optJSONArray("seasons").objects().map { it.optInt("season_number") }.filter { it > 0 }
        val episodes = ArrayList<Episode>()
        for (chunk in numbers.chunked(20)) {
            val append = chunk.joinToString(",") { "season/$it" }
            val data = tmdb("tv/$id", "&language=$language&append_to_response=$append") ?: continue
            for (number in chunk) {
                data.optJSONObject("season/$number")?.optJSONArray("episodes").objects().forEach { e ->
                    val ep = e.optInt("episode_number")
                    episodes.add(newEpisode("tv|$id|$number|$ep") {
                        season = number
                        episode = ep
                        name = e.text("name")
                        description = e.text("overview")
                        posterUrl = image(e.text("still_path"))
                    })
                }
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            posterUrl = poster
            backgroundPosterUrl = back
            plot = overview
            this.year = year
            tags = genres
            score = rating
        }
    }

    // ---------------------------------------------------------------- links

    private fun resolve(base: String, path: String) = URI(base).resolve(path.trim()).toString()

    private suspend fun fetchText(url: String, headers: Map<String, String> = emptyMap()): String? = try {
        val res = app.get(url, headers = headers)
        if (res.code == 200) res.text else null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun playlistSeconds(url: String, master: String): Int {
        var text = master
        if ("#EXT-X-STREAM-INF" in text) {
            val variant = text.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return 0
            text = fetchText(resolve(url, variant), siteHeaders) ?: return 0
        }
        if ("#EXT-X-ENDLIST" !in text) return 0
        return Regex("#EXTINF:([\\d.]+)").findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }.roundToInt()
    }

    private fun cueStarts(text: String): List<Double> =
        Regex("^(?:Dialogue: *\\d+, *)?(?:(\\d+):)?(\\d+):(\\d+)[.,](\\d+)(?=\\s*-->|,)", RegexOption.MULTILINE)
            .findAll(text).map {
                val (h, m, s, f) = it.destructured
                (h.toIntOrNull() ?: 0) * 3600 + m.toInt() * 60 + s.toInt() + "0.$f".toDouble()
            }.toList().sorted()

    /** هل التوقيتان لنفس النسخة؟ (مع السماح بإزاحة صغيرة ثابتة). */
    private fun sameTiming(ar: List<Double>, en: List<Double>): Boolean {
        val third = ar.size / 3
        if (third == 0 || en.isEmpty()) return false
        fun share(from: Int, shift: Double): Double {
            var hits = 0
            var j = 0
            for (i in from until from + third) {
                val t = ar[i] + shift
                while (j < en.size - 1 && en[j + 1] <= t) j++
                if (abs(en[j] - t) < 0.35 || (j + 1 < en.size && abs(en[j + 1] - t) < 0.35)) hits++
            }
            return hits.toDouble() / third
        }
        return (-6..6).any { step ->
            val shift = step * 0.25
            share(0, shift) >= 0.5 && share(third, shift) >= 0.5 && share(2 * third, shift) >= 0.5
        }
    }

    /** ترجمة عربية احتياطية: (الرابط، الاسم) أو null إذا لم تناسب مدة الفيديو. */
    private suspend fun spareArabic(
        path: String, seconds: Int, officialSeconds: Int, englishUrl: String?,
    ): Pair<String, String>? = try {
        val list = fetchText("$spare/api/$path")?.let { JSONArray(it) }.objects()
        val own = list.firstOrNull {
            val label = it.text("language") ?: it.text("label") ?: ""
            label.startsWith("arabic", true) && it.text("url") != null
        }
        val url = own?.text("url")?.let { resolve("$spare/", it) }
        val text = url?.let { fetchText(it) }.orEmpty()
        val starts = cueStarts(text)
        val persian = text.take(20000).count { it in "پچژگ" } > 20
        val fits = starts.size > 30 && !persian &&
            starts.last() <= seconds + 15 && starts.last() >= seconds * 0.85
        if (url == null || !fits) null else {
            val english = englishUrl?.let { fetchText(it, siteHeaders) }?.let { cueStarts(it) }.orEmpty()
            when {
                english.size > starts.size * 0.4 -> if (sameTiming(starts, english)) url to "Arabic" else null
                officialSeconds > 0 && abs(seconds - officialSeconds) > max(90.0, officialSeconds * 0.025) -> null
                else -> url to "العربية (احتياطية)"
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun heightOf(width: Int) = when {
        width >= 3000 -> 2160
        width >= 1700 -> 1080
        width >= 1100 -> 720
        width >= 800 -> 480
        width > 0 -> 360
        else -> 0
    }

    /** رابط مستقل لكل جودة (أعلى bitrate لكل ارتفاع). */
    private suspend fun emitQualities(url: String, master: String, callback: (ExtractorLink) -> Unit) {
        val lines = master.lines()
        val best = HashMap<Int, Pair<Long, String>>()
        lines.forEachIndexed { i, line ->
            if (!line.startsWith("#EXT-X-STREAM-INF")) return@forEachIndexed
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                ?: return@forEachIndexed
            val width = Regex("RESOLUTION=(\\d+)x").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val rate = Regex("[:,]BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val height = heightOf(width)
            val old = best[height]
            if (old == null || rate > old.first) best[height] = rate to resolve(url, uri)
        }

        // الصوت في ملف منفصل: روابط الجودة وحدها تكون بلا صوت، فنبقي الرابط الأصلي.
        val separateAudio = lines.any { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it && "URI=" in it }
        val links = if (separateAudio || best.isEmpty()) listOf(0 to url)
        else best.entries.sortedByDescending { it.key }.map { it.key to it.value.second }

        for ((height, link) in links) {
            val label = when {
                height >= 2160 -> "$name 4K"
                height > 0 -> "$name ${height}p"
                else -> name
            }
            callback(newExtractorLink(name, label, link, ExtractorLinkType.M3U8) {
                referer = "$mainUrl/"
                quality = height
                headers = siteHeaders
            })
        }
    }

    private suspend fun source(page: String, query: String): JSONObject? =
        fetchText("$page$query", siteHeaders)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun usable(data: JSONObject?) =
        data?.text("url") != null && data.text("encoded").let { it == null || it == "none" }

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

        val info = tmdb("$type/$id", "&language=en-US&append_to_response=external_ids") ?: return false
        val imdb = info.text("imdb_id") ?: info.optJSONObject("external_ids")?.text("imdb_id") ?: return false
        val title = info.text("title") ?: info.text("name") ?: return false
        val year = (info.text("release_date") ?: info.text("first_air_date"))?.take(4)

        val page = "$media/source1/" + (if (movie) "movie/$id" else "tv/$id/$season/$episode") + "?"
        val query = "title=" + URLEncoder.encode(title, "UTF-8").replace("+", "%20") +
            (if (year != null) "&year=$year" else "") + "&imdb=$imdb"

        var result = source(page, "format=png&$query")
        if (result != null && !usable(result)) result = source(page, query)
        if (result == null || !usable(result)) return false

        val url = resolve("$media/", result.text("url") ?: return false)
        val master = fetchText(url, siteHeaders) ?: return false
        if (!master.startsWith("#EXTM3U")) return false

        emitQualities(url, master, callback)

        // الترجمات: العربية أولاً
        val captions = result.optJSONArray("captions").objects()
        var hasArabic = false
        var englishUrl: String? = null
        for (code in listOf("ar", "en")) {
            captions.filter { it.text("language") == code }.take(3).forEach { c ->
                val sub = resolve("$media/", c.text("url") ?: return@forEach)
                if (code == "ar") hasArabic = true else englishUrl = englishUrl ?: sub
                if (code == "ar" || prefs.getBoolean("english_subs", true)) {
                    subtitleCallback(newSubtitleFile(if (code == "ar") "Arabic" else "English", sub) {
                        headers = siteHeaders
                    })
                }
            }
        }

        if (!hasArabic && prefs.getBoolean("spare_subs", true)) {
            val seconds = playlistSeconds(url, master)
            if (seconds > 0) {
                val official = if (movie) info.optInt("runtime") * 60 else
                    (tmdb("tv/$id/season/$season")?.optJSONArray("episodes").objects()
                        .firstOrNull { it.optInt("episode_number") == episode.toIntOrNull() }
                        ?.optInt("runtime") ?: 0) * 60
                val path = if (movie) "movie/$id" else "tv/$id/$season/$episode"
                spareArabic(path, seconds, official, englishUrl)?.let { (sub, label) ->
                    subtitleCallback(newSubtitleFile(label, sub))
                }
            }
        }
        return true
    }
}
