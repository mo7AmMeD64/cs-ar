package com.cinemabox

import android.content.Context
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.net.URLEncoder
import java.util.Calendar
import java.util.TimeZone


class CinemaBoxProvider(private val context: Context) : MainAPI() {

    override var name = "Cinema Box"
    override var mainUrl = "https://cinema.albox.co"
    private val apiUrl = "$mainUrl/api/v4"
    override var lang = "ar"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.Cartoon,
    )

    companion object {
        private const val PAGE_SIZE = 25
        private const val COLLECTION_PAGE_SIZE = 20
        private const val COLLECTION_PREFIX = "collection:"
        private const val MAX_SEARCH_PAGES = 3
        private const val USER_AGENT =
            "Dalvik/2.1.0 (Linux; U; Android 14; 23043RP34G Build/UKQ1.240624.001)"
        private val ANIME_GENRES = setOf("shounen", "shoujo", "seinen", "josei", "anime")
    }

    // Random per-session id, the API only uses it to tell devices apart.
    private val deviceId: String =
        (1..16).map { "0123456789abcdef".random() }.joinToString("")

    private val apiHeaders: Map<String, String> = mapOf(
        "Accept-Language" to "ar",
        "Device-Id" to deviceId,
        "Device-Model" to "Xiaomi 23043RP34G",
        "Device-OS-Version" to "14",
        "Device-Store" to "googleplay",
        "App-Version" to "4.6.12",
        "X-Hide-Sensitive-Content" to "true",
        "X-Local-Before" to "true",
        "X-ISP-ID" to "1",
        "User-Agent" to USER_AGENT,
    )

    // ------------------------------------------------------------------ helpers

    private fun String.toJsonObject(): JsonObject? = try {
        if (isBlank()) null else Json.parseToJsonElement(this).jsonObject
    } catch (e: Exception) {
        null
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonArray.objects(): List<JsonObject> = mapNotNull { it as? JsonObject }

    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(context)

    /** [authenticated] = send the saved login token (only the favorites request needs it). */
    private suspend fun apiGet(path: String, authenticated: Boolean = false): JsonObject? = try {
        val headers = if (authenticated) CinemaBoxAuth.authHeaders(prefs(), apiHeaders) else apiHeaders
        app.get("$apiUrl/$path", headers = headers).text.toJsonObject()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Card -> SearchResponse. Only MOVIE / SERIES cards are kept (genres, ads, collections are dropped). */
    private fun JsonObject.toSearch(categoryHint: String? = null): SearchResponse? {
        val id = str("id") ?: return null
        val title = str("title")?.trim() ?: return null
        val poster = obj("style")?.str("image")

        return when (str("type")?.uppercase()) {
            "MOVIE" -> newMovieSearchResponse(title, id, TvType.Movie) {
                this.posterUrl = poster
            }

            "SERIES" -> {
                val hint = categoryHint?.lowercase() ?: ""
                val tvType = when {
                    hint.contains("anime") -> TvType.Anime
                    hint.contains("cartoon") || hint.contains("carton") -> TvType.Cartoon
                    else -> TvType.TvSeries
                }
                newTvSeriesSearchResponse(title, id, tvType) {
                    this.posterUrl = poster
                }
            }

            else -> null
        }
    }

    private suspend fun searchPage(
        term: String,
        page: Int,
        categoryId: String?,
    ): Pair<List<SearchResponse>, Int> {
        val q = URLEncoder.encode(term, "UTF-8")
        val cat = if (categoryId != null) "&category_id=$categoryId" else ""
        val res = apiGet("search?page_size=$PAGE_SIZE&page_number=$page&term=$q$cat")
            ?: return emptyList<SearchResponse>() to 0

        val items = res.arr("results")?.objects()
            ?.mapNotNull { it.toSearch(it.str("category_name")) }
            ?: emptyList()
        val totalPages = res.obj("pagination")?.str("total_pages")?.toIntOrNull() ?: 1
        return items to totalPages
    }

    /**
     * Cards of a list response. Looks under the usual keys ("results" / "data" / ...);
     * sections that wrap their cards in their own "data" array are flattened.
     */
    private fun JsonObject.cardList(): List<JsonObject> {
        for (key in listOf("results", "data", "items", "shows", "posts", "cards", "sections")) {
            val list = arr(key)?.objects() ?: continue
            val flat = list.flatMap { el ->
                val inner = el.arr("data")?.objects()
                if (el.str("id") == null && inner != null) inner else listOf(el)
            }
            if (flat.isNotEmpty()) return flat
        }
        return emptyList()
    }

    /** One page of a collection (shows/collections/{id}/more) -> (cards, hasNextPage). */
    private suspend fun collectionPage(
        collectionId: String,
        page: Int,
    ): Pair<List<SearchResponse>, Boolean> =
        cardPage("shows/collections/$collectionId/more", page)

    /**
     * One page of any paged card list (page_size / page_number) -> (cards, hasNextPage).
     * Collections and the account's favorites (users/profile/show_favorites) share this shape.
     */
    private suspend fun cardPage(
        path: String,
        page: Int,
        authenticated: Boolean = false,
    ): Pair<List<SearchResponse>, Boolean> {
        val res = apiGet(
            "$path?page_size=$COLLECTION_PAGE_SIZE&page_number=$page",
            authenticated,
        ) ?: return emptyList<SearchResponse>() to false

        val cards = res.cardList()
        val items = cards.mapNotNull { it.toSearch(it.str("category_name")) }.distinctBy { it.url }

        // Same pagination block as /search; without it, a full page means there may be more.
        val totalPages = res.obj("pagination")?.str("total_pages")?.toIntOrNull()
        val hasNext = if (totalPages != null) page < totalPages else cards.size >= COLLECTION_PAGE_SIZE
        return items to hasNext
    }

    private fun epochMillisToYear(millis: String?): Int? {
        val ms = millis?.toLongOrNull() ?: return null
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = ms
        return cal.get(Calendar.YEAR)
    }

    private fun languageName(code: String): String = when (code.lowercase()) {
        "ar" -> "Arabic"
        "en" -> "English"
        "fr" -> "French"
        "tr" -> "Turkish"
        "es" -> "Spanish"
        else -> code
    }

    // ------------------------------------------------------------ season helpers

    /** Season cards of a details response: cards typed "season" (they sit in a "normalPoster" section). */
    private fun List<JsonObject>.seasonCards(): List<JsonObject> =
        flatMap { s -> s.arr("data")?.objects() ?: emptyList() }
            .filter {
                it.str("type").equals("season", ignoreCase = true) ||
                    it.str("card_type").equals("seasonPoster", ignoreCase = true)
            }

    private fun firstNumber(text: String?): Int? =
        text?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }

    /** Cards of the "episodes" section -> Episode list for [seasonNumber]. */
    private fun List<JsonObject>.episodesOf(seasonNumber: Int): List<Episode> {
        val cards = firstOrNull { it.str("section_type") == "episodes" }
            ?.arr("data")?.objects() ?: return emptyList()
        return cards.mapIndexedNotNull { index, ep ->
            val epId = ep.str("id") ?: return@mapIndexedNotNull null
            val epNumber = ep.str("description")?.toIntOrNull()
                ?: firstNumber(ep.str("title"))
                ?: (index + 1)
            newEpisode(epId) {
                this.name = "الحلقة $epNumber"
                this.season = seasonNumber
                this.episode = epNumber
                this.posterUrl = ep.obj("style")?.str("image")
                this.runTime = ep.str("length")?.toIntOrNull()?.div(60)
            }
        }
    }

    /** Every episode of one season. */
    private suspend fun loadSeasonEpisodes(
        showId: String,
        seasonId: String,
        seasonNumber: Int,
    ): List<Episode> {
        // What the app itself does: the details endpoint with ?season_id= returns that
        // season's episodes. current_season_id is checked so a season is never mixed up.
        val res = apiGet("shows/shows/dynamic/$showId?season_id=$seasonId")
        if (res != null && res.obj("post_info")?.str("current_season_id") == seasonId) {
            val eps = (res.arr("sections")?.objects() ?: emptyList()).episodesOf(seasonNumber)
            if (eps.isNotEmpty()) return eps
        }

        // Fallback: the dedicated season endpoint.
        val list = apiGet("shows/seasons/player/$seasonId")?.arr("episodes")?.objects()
            ?: return emptyList()
        return list.mapIndexedNotNull { index, ep ->
            val epId = ep.str("id") ?: return@mapIndexedNotNull null
            val epNumber = ep.str("episode_number")?.toIntOrNull() ?: (index + 1)
            newEpisode(epId) {
                this.name = "الحلقة $epNumber"
                this.season = seasonNumber
                this.episode = epNumber
                this.posterUrl = ep.str("image")
                this.runTime = ep.str("length")?.toIntOrNull()?.div(60)
            }
        }
    }

    // ---------------------------------------------------------------- main page

    // Rows come from CinemaBoxRows in the order saved in the settings sheet;
    // the ones switched off there are left out.
    // If every row is switched off, the home row stays so the screen is never empty.
    override val mainPage: List<MainPageData>
        get() {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val loggedIn = CinemaBoxAuth.isLoggedIn(prefs)
            val rows = CinemaBoxRows.ordered(prefs)
                .filter { loggedIn || it.data != CinemaBoxRows.FAVORITES }
                .filter { CinemaBoxRows.isEnabled(prefs, it) }
                .ifEmpty { listOf(CinemaBoxRows.all.first()) }
            return mainPageOf(*rows.map { it.data to it.title }.toTypedArray())
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // "home" returns every section of the app home screen in one request.
        if (request.data == "home") {
            if (page > 1) return newHomePageResponse(emptyList<HomePageList>(), false)

            val res = apiGet("home")
                ?: return newHomePageResponse(emptyList<HomePageList>(), false)

            val lists = res.arr("sections")?.objects()?.mapNotNull { section ->
                val title = section.str("title")?.trim()
                if (title.isNullOrBlank()) return@mapNotNull null
                val items = section.arr("data")?.objects()
                    ?.mapNotNull { it.toSearch(title) }
                    ?: emptyList()
                if (items.isEmpty()) null
                else HomePageList(title.replace("Carton", "Cartoon"), items)
            } ?: emptyList()

            return newHomePageResponse(lists, false)
        }

        // New Anime: newest shows of the anime category (id 8), paged like a collection.
        if (request.data == CinemaBoxRows.NEW_ANIME) {
            val (items, hasNext) = cardPage("categories/8/shows/more", page)
            return newHomePageResponse(request, items, hasNext)
        }

        // Favorites of the logged-in account: paged like a collection (infinite scroll + "view more").
        if (request.data == CinemaBoxRows.FAVORITES) {
            val (items, hasNext) = cardPage("users/profile/show_favorites", page, authenticated = true)
            return newHomePageResponse(request, items, hasNext)
        }

        // Collections: one row each, paged (infinite scroll + "view more" come from the request).
        if (request.data.startsWith(COLLECTION_PREFIX)) {
            val (items, hasNext) = collectionPage(request.data.removePrefix(COLLECTION_PREFIX), page)
            return newHomePageResponse(request, items, hasNext)
        }

        // Any other entry is a category id, paged through /search.
        val (items, totalPages) = searchPage("", page, request.data)
        return newHomePageResponse(request, items, page < totalPages)
    }

    // ------------------------------------------------------------------- search

    override suspend fun search(query: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        var page = 1
        while (page <= MAX_SEARCH_PAGES) {
            val (items, totalPages) = searchPage(query.trim(), page, null)
            results.addAll(items)
            if (items.isEmpty() || page >= totalPages) break
            page++
        }
        return results.distinctBy { it.url }
    }

    // --------------------------------------------------------------------- load

    override suspend fun load(url: String): LoadResponse? {
        val id = url.trim().substringAfterLast("/")

        var res = apiGet("shows/shows/dynamic/$id")
        if (res?.obj("post_info") == null) {
            res = apiGet("shows/shows/dynamic/$id?season_id=0")
        }
        val details = res ?: return null
        val info = details.obj("post_info") ?: return null

        val title = info.str("title")?.trim() ?: return null
        val poster = info.str("image")
        val background = info.str("background_image")
        val year = epochMillisToYear(info.str("release_date"))
        val genres = info.arr("genres")
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()

        val rating = info.obj("rating")
        val header = listOfNotNull(
            rating?.str("value")?.let { "IMDb $it" },
            rating?.str("age"),
        ).joinToString(" | ")
        val plot = listOf(header, info.str("description")?.trim() ?: "")
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .ifBlank { null }

        val sections = details.arr("sections")?.objects() ?: emptyList()

        val trailerUrl = sections
            .firstOrNull { it.str("section_type") == "trailer" }
            ?.arr("data")?.objects()?.firstOrNull()
            ?.str("url")

        val related = sections
            .filter { it.str("section_type") == "normalPoster" }
            .flatMap { s -> s.arr("data")?.objects()?.mapNotNull { it.toSearch() } ?: emptyList() }

        val isMovie = info.str("type")?.uppercase() == "MOVIE"

        if (isMovie) {
            val playerId = info.str("episode_id") ?: id
            return newMovieLoadResponse(title, id, TvType.Movie, playerId) {
                this.posterUrl = poster
                this.backgroundPosterUrl = background
                this.plot = plot
                this.tags = genres
                this.year = year
                this.duration = info.str("length")?.toIntOrNull()?.div(60)
                this.recommendations = related
                addTrailer(trailerUrl)
            }
        }

        // ---- series: every season card -> (season number, season id)
        val currentSeasonId = info.str("current_season_id")
        val seasons = mutableListOf<Pair<Int, String>>()
        val usedNumbers = mutableSetOf<Int>()
        sections.seasonCards().forEachIndexed { index, card ->
            val sid = card.str("id") ?: return@forEachIndexed
            if (seasons.any { it.second == sid }) return@forEachIndexed
            var number = firstNumber(card.str("title")) ?: (index + 1)
            if (!usedNumbers.add(number)) {
                number = (usedNumbers.maxOrNull() ?: 0) + 1
                usedNumbers.add(number)
            }
            seasons.add(number to sid)
        }
        if (currentSeasonId != null && seasons.none { it.second == currentSeasonId }) {
            seasons.add((info.str("season_number")?.toIntOrNull() ?: 1) to currentSeasonId)
        }

        // Seasons are fetched in small parallel batches (one request per season).
        val episodes = seasons.chunked(6)
            .flatMap { batch ->
                batch.amap { (seasonNumber, seasonId) ->
                    loadSeasonEpisodes(id, seasonId, seasonNumber)
                }
            }
            .flatten()
            .toMutableList()

        // Last resort: the "episodes" section of the details response (current season only).
        if (episodes.isEmpty()) {
            episodes.addAll(sections.episodesOf(info.str("season_number")?.toIntOrNull() ?: 1))
        }

        val sorted = episodes.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        val isAnime = genres.any { it.lowercase() in ANIME_GENRES }
        val tvType = if (isAnime) TvType.Anime else TvType.TvSeries

        return newTvSeriesLoadResponse(title, id, tvType, sorted) {
            this.posterUrl = poster
            this.backgroundPosterUrl = background
            this.plot = plot
            this.tags = genres
            this.year = year
            this.recommendations = related
            addTrailer(trailerUrl)
        }
    }

    // ---------------------------------------------------------------- loadLinks

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val id = data.trim().substringAfterLast("/")
        val res = apiGet("shows/episodes/player/$id") ?: return false

        res.arr("subtitles")?.objects()?.forEach { sub ->
            val subUrl = sub.str("vtt") ?: sub.str("srt") ?: return@forEach
            val code = sub.str("language") ?: "ar"
            subtitleCallback(newSubtitleFile(languageName(code), subUrl))
        }

        var found = false
        res.arr("videos")?.objects()?.forEach { video ->
            val videoUrl = video.str("url") ?: return@forEach
            val quality = video.str("quality") ?: ""
            callback(
                newExtractorLink(
                    source = name,
                    name = if (quality.isBlank()) name else "$name $quality",
                    url = videoUrl,
                    type = ExtractorLinkType.VIDEO,
                ) {
                    this.quality = getQualityFromName(quality)
                    this.headers = mapOf("User-Agent" to USER_AGENT)
                }
            )
            found = true
        }
        return found
    }
}
