package com.movieboxprovider

import android.content.SharedPreferences
import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class MovieBoxProvider(private val prefs: SharedPreferences) : MainAPI() {
    override var mainUrl = "https://api3.aoneroom.com"
    override var name = "MovieBox"
    override var lang = "hi"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val hosts = listOf(
        "https://api3.aoneroom.com", "https://api4.aoneroom.com", "https://api5.aoneroom.com",
        "https://api6.aoneroom.com", "https://api.aoneroom.com", "https://api4sg.aoneroom.com",
        "https://apig.inmoviebox.com", "https://api.inmoviebox.com",
    )

    private val secret = "76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O"
    private val userAgent =
        "com.community.oneroom/52120160 (Linux; U; Android 14; en_IN; Pixel 8; Build/UD1A.230803.041; Cronet/145.0.7582.0)"
    private val deviceId = (1..32).map { "0123456789abcdef".random() }.joinToString("")
    private var token: String? = null

    private val familyWatch: Boolean get() = prefs.getBoolean(KEY_FAMILY, false)
    private val restrictKid: Int get() = if (familyWatch) 1 else 0

    // ---------------------------------------------------------------- signing

    private fun md5(bytes: ByteArray) =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun clientToken(ts: Long) = "$ts,${md5(ts.toString().reversed().toByteArray())}"

    private fun buildTag(): String {
        val ts = System.currentTimeMillis().toString().padStart(13, '0')
        val salt = "03d4b741632d136bc23e2de4c6adcdb7712f1980b619c183221801730bbd0410ormbox"
        return "$ts.${md5((salt + ts).toByteArray())}"
    }

    private fun signature(method: String, url: String, body: String?, ts: Long): String {
        val uri = URI(url)
        val query = uri.rawQuery?.split("&")?.filter { it.isNotEmpty() }
            ?.map {
                val key = URLDecoder.decode(it.substringBefore("="), "UTF-8")
                val value = URLDecoder.decode(it.substringAfter("=", "").replace("+", "%2B"), "UTF-8")
                key to value
            }
            ?.sortedBy { it.first }
            ?.joinToString("&") { "${it.first}=${it.second}" }
            .orEmpty()
        val path = if (query.isEmpty()) uri.path else "${uri.path}?$query"
        val bytes = body?.toByteArray()
        val canonical = listOf(
            method, "application/json", "application/json",
            bytes?.size?.toString() ?: "", ts.toString(),
            bytes?.let { md5(it.copyOf(minOf(it.size, 102400))) } ?: "", path,
        ).joinToString("\n")
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(Base64.decode(secret, Base64.DEFAULT), "HmacMD5"))
        return "$ts|2|" + Base64.encodeToString(mac.doFinal(canonical.toByteArray()), Base64.NO_WRAP)
    }

    private fun headers(method: String, url: String, body: String?): Map<String, String> {
        val ts = System.currentTimeMillis()
        val tag = buildTag()
        val info = """{"device_id":"$deviceId","os_version":"14","gaid":"1b2212c1-dadf-43c3-a0c8-bd6ce48ae22d","package_name":"com.community.oneroom","version_code":50020139,"X-Client-Build":"$tag","X-Family-Mode":"$restrictKid","X-Content-Mode":"0"}"""
        val map = mutableMapOf(
            "user-agent" to userAgent,
            "accept" to "application/json",
            "content-type" to "application/json",
            "connection" to "keep-alive",
            "x-client-token" to clientToken(ts),
            "x-tr-signature" to signature(method, url, body, ts),
            "x-client-info" to info,
            "x-client-status" to "0",
            "x-play-mode" to "2",
            "x-client-build" to tag,
        )
        token?.let { map["Authorization"] = "Bearer $it" }
        return map
    }

    // ---------------------------------------------------------------- requests

    private fun JsonElement?.obj() = this as? JsonObject
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.list(key: String) =
        (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
    private fun JsonObject.str(key: String) =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.int(key: String) = str(key)?.toIntOrNull()

    private fun parse(text: String): JsonObject? = try {
        Json.parseToJsonElement(text).obj()
    } catch (e: Exception) {
        null
    }

    private suspend fun rawRequest(host: String, path: String, body: String?): Pair<Int, JsonObject?> {
        val url = host + path
        val res = if (body == null) {
            app.get(url, headers = headers("GET", url, null))
        } else {
            // toByteArray: stops OkHttp adding "; charset=utf-8", which would break the signature
            app.post(
                url,
                headers = headers("POST", url, body),
                requestBody = body.toByteArray().toRequestBody("application/json".toMediaType()),
            )
        }
        res.headers["x-user"]?.let { parse(it)?.str("token") }?.let { token = it }
        return res.code to parse(res.text)
    }

    private suspend fun ensureToken(host: String) {
        if (token != null) return
        val (_, json) = rawRequest(host, "/wefeed-mobile-bff/user-api/visitor-login", "{}")
        json?.obj("data")?.str("token")?.let { token = it }
    }

    /** Returns the "data" object; tries the other API hosts if one fails. */
    private suspend fun api(path: String, body: String? = null): JsonObject? {
        for (host in listOf(mainUrl) + hosts.filter { it != mainUrl }) {
            try {
                ensureToken(host)
                var (code, json) = rawRequest(host, path, body)
                if (code == 401 || code == 403) {
                    token = null
                    ensureToken(host)
                    rawRequest(host, path, body).let { code = it.first; json = it.second }
                }
                if (code == 200) {
                    mainUrl = host
                    return json?.obj("data")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return null
    }

    // ---------------------------------------------------------------- family watch

    private val adultWords = listOf(
        "porn", "hentai", "ecchi", "xxx", "18+", "uncensored", "erotic", "seduc", "nude", "naked",
        "vivamax", "ullu", "charmsukh", "kooku", "primeplay", "bhabhi", "x-rated", "nympho",
        "lust", "sensual", "mistress", "escort", "affair", "stepmom", "step mom", "سكس", "جنس", "إباحي",
    )

    private fun isAdultText(text: String): Boolean {
        val t = text.lowercase()
        return adultWords.any { it in t } || Regex("\\bsex").containsMatchIn(t)
    }

    private fun isAdult(item: JsonObject): Boolean {
        val genres = item.str("genre").orEmpty().lowercase()
        val rating = item.str("contentRating").orEmpty().uppercase().trim()
        return listOf("adult", "erotic", "hentai", "ecchi", "porn").any { it in genres } ||
            genres.split(",").any { it.trim() == "hot" } ||
            isAdultText(item.str("title").orEmpty()) ||
            listOf("hentai", "porn", "erotic").any { it in item.str("description").orEmpty().lowercase() } ||
            rating in setOf("R", "R+", "RX", "NC-17", "TV-MA", "18", "18+", "A")
    }

    private fun allowed(item: JsonObject) = !familyWatch || !isAdult(item)

    // ---------------------------------------------------------------- browse

    private fun JsonObject.toSearch(): SearchResponse? {
        val id = str("subjectId") ?: return null
        val title = str("title") ?: return null
        if (!allowed(this)) return null
        val poster = obj("cover")?.str("url")
        val rating = str("imdbRatingValue")
        return if (int("subjectType") == 2) {
            newTvSeriesSearchResponse(title, id, TvType.TvSeries) {
                posterUrl = poster
                score = Score.from10(rating)
            }
        } else {
            newMovieSearchResponse(title, id, TvType.Movie) {
                posterUrl = poster
                score = Score.from10(rating)
            }
        }
    }

    override val mainPage = mainPageOf(
        "4516404531735022304" to "Trending",
        "5692654647815587592" to "Trending in Cinema",
        "414907768299210008" to "Bollywood",
        "3859721901924910512" to "South Indian",
        "8019599703232971616" to "Hollywood",
        "4741626294545400336" to "Top Series This Week",
        "8434602210994128512" to "Anime",
        "1255898847918934600" to "Reality TV",
        "4903182713986896328" to "Indian Drama",
        "7878715743607948784" to "Korean Drama",
        "8788126208987989488" to "Chinese Drama",
        "3910636007619709856" to "Western TV",
        "5177200225164885656" to "Turkish Drama",
        "1|1" to "Movies",
        "1|2" to "Series",
        "1|1006" to "Anime",
        "1|1;country=India" to "Indian (Movies)",
        "1|2;country=India" to "Indian (Series)",
        "1|1;classify=Hindi dub;country=United States" to "USA (Movies)",
        "1|2;classify=Hindi dub;country=United States" to "USA (Series)",
        "1|1;country=Japan" to "Japan (Movies)",
        "1|2;country=Japan" to "Japan (Series)",
        "1|1;country=China" to "China (Movies)",
        "1|2;country=China" to "China (Series)",
        "1|1;country=Philippines" to "Philippines (Movies)",
        "1|2;country=Philippines" to "Philippines (Series)",
        "1|1;country=Thailand" to "Thailand (Movies)",
        "1|2;country=Thailand" to "Thailand (Series)",
        "1|1;country=Nigeria" to "Nollywood (Movies)",
        "1|2;country=Nigeria" to "Nollywood (Series)",
        "1|1;country=Korea" to "South Korean (Movies)",
        "1|2;country=Korea" to "South Korean (Series)",
        "1|1;classify=Hindi dub;genre=Action" to "Action (Movies)",
        "1|1;classify=Hindi dub;genre=Crime" to "Crime (Movies)",
        "1|1;classify=Hindi dub;genre=Comedy" to "Comedy (Movies)",
        "1|1;classify=Hindi dub;genre=Romance" to "Romance (Movies)",
        "1|2;classify=Hindi dub;genre=Crime" to "Crime (Series)",
        "1|2;classify=Hindi dub;genre=Comedy" to "Comedy (Series)",
        "1|2;classify=Hindi dub;genre=Romance" to "Romance (Series)",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = if ("|" in request.data) {
            val parts = request.data.split(";")
            val filters = parts.drop(1).associate { it.substringBefore("=") to it.substringAfter("=") }
            val body = buildJsonObject {
                put("page", page)
                put("perPage", 15)
                put("channelId", parts[0].substringAfter("|"))
                listOf("classify", "country", "year", "genre", "sort").forEach {
                    put(it, filters[it] ?: "")
                }
                put("restrictKid", restrictKid)
            }.toString()
            api("/wefeed-mobile-bff/subject-api/list", body)
        } else {
            api("/wefeed-mobile-bff/tab/ranking-list?tabId=0&categoryType=${request.data}&page=$page&perPage=15&restrictKid=$restrictKid")
        }
        val raw = data?.list("items")?.ifEmpty { null } ?: data?.list("subjects") ?: emptyList()
        return newHomePageResponse(request, raw.mapNotNull { it.toSearch() }, raw.isNotEmpty())
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (familyWatch && isAdultText(query)) return newSearchResponseList(emptyList(), false)
        val body = buildJsonObject {
            put("page", page)
            put("perPage", 20)
            put("keyword", query)
            put("restrictKid", restrictKid)
        }.toString()
        val raw = api("/wefeed-mobile-bff/subject-api/search/v2", body)
            ?.list("results")?.flatMap { it.list("subjects") } ?: emptyList()
        return newSearchResponseList(raw.mapNotNull { it.toSearch() }, raw.isNotEmpty())
    }

    override suspend fun load(url: String): LoadResponse {
        val id = url.substringAfterLast("subjectId=").substringAfterLast("/")
        val info = api("/wefeed-mobile-bff/subject-api/get?subjectId=$id")
            ?: throw ErrorLoadingException("تعذّر تحميل التفاصيل")
        if (!allowed(info)) throw ErrorLoadingException("هذا المحتوى محجوب بسبب Family Watch")

        val title = info.str("title") ?: throw ErrorLoadingException("No title")
        val poster = info.obj("cover")?.str("url")
        val plot = info.str("description")
        val year = info.str("releaseDate")?.take(4)?.toIntOrNull()
        val tags = info.str("genre")?.split(",")?.map { it.trim() }
        val rating = info.str("imdbRatingValue")

        if (info.int("subjectType") != 2) {
            return newMovieLoadResponse(title, id, TvType.Movie, "$id|0|0") {
                posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                score = Score.from10(rating)
            }
        }

        val seasons = api("/wefeed-mobile-bff/subject-api/season-info?subjectId=$id")?.list("seasons")
        val episodes = seasons.orEmpty().flatMap { s ->
            val se = s.int("se") ?: 1
            (1..(s.int("maxEp") ?: 0)).map { ep ->
                newEpisode("$id|$se|$ep") {
                    season = se
                    episode = ep
                }
            }
        }
        return newTvSeriesLoadResponse(title, id, TvType.TvSeries, episodes) {
            posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            score = Score.from10(rating)
        }
    }

    // ---------------------------------------------------------------- links

    private fun decode(value: String): String = String(Base64.decode(value, Base64.DEFAULT))

    private fun pad(value: String) = value + "=".repeat((4 - value.length % 4) % 4)

    /** The real stream address is inside the signed cookie; the plain "url" can be a decoy. */
    private fun urlFromCookie(cookie: String): String? = try {
        val edge = Regex("Edge-Cache-Cookie=urlprefix=([^:;\\s]+)").find(cookie)?.groupValues?.get(1)
        val cloudFront = Regex("CloudFront-Policy=([^;]+)").find(cookie)?.groupValues?.get(1)
        when {
            edge != null -> {
                val base = decode(pad(edge.replace('_', '/').replace('-', '+'))).trimEnd('/')
                if ("/hls/" in base) "$base/local.m3u8" else "$base/index.mpd"
            }
            cloudFront != null -> {
                val policy = decode(pad(cloudFront.replace('-', '+').replace('~', '/').replace('_', '=').trimEnd('=')))
                val resource = parse(policy)?.list("Statement")?.firstOrNull()?.str("Resource")
                resource?.trimEnd('*', '/')?.let {
                    if (it.endsWith(".mpd") || it.endsWith(".m3u8")) it else "$it/index.mpd"
                }
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun isDecoy(url: String, duration: Int?) =
        "b164fbfb4347792950bdfbfb563d39d9" in url || "80da52722ee7de7a4303290af6783424" in url ||
            "/preview/" in url || (duration != null && duration in 1 until 300)

    private suspend fun emit(
        subjectId: String,
        language: String,
        se: String,
        ep: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        var found = false
        for (endpoint in listOf("play-info/v2", "play-info")) {
            val streams = api("/wefeed-mobile-bff/subject-api/$endpoint?subjectId=$subjectId&se=$se&ep=$ep")
                ?.list("streams") ?: continue

            for (stream in streams) {
                val cookie = stream.str("signCookie")
                val url = cookie?.let { urlFromCookie(it) } ?: stream.str("url") ?: continue
                if (isDecoy(url, stream.int("duration"))) continue

                val format = stream.str("format").orEmpty()
                val type = when {
                    ".mpd" in url || format.equals("DASH", true) -> ExtractorLinkType.DASH
                    ".m3u8" in url || format.equals("HLS", true) -> ExtractorLinkType.M3U8
                    else -> ExtractorLinkType.VIDEO
                }
                val best = stream.str("resolutions")?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.maxOrNull()
                val linkHeaders = mutableMapOf("User-Agent" to userAgent)
                cookie?.let { linkHeaders["Cookie"] = it }

                callback(
                    newExtractorLink(name, "$name $language ${type.name}", url, type) {
                        quality = best ?: 0
                        referer = mainUrl
                        headers = linkHeaders
                    }
                )
                found = true

                val streamId = stream.str("id") ?: continue
                val captions = listOf(
                    "/wefeed-mobile-bff/subject-api/get-stream-captions?subjectId=$subjectId&streamId=$streamId",
                    "/wefeed-mobile-bff/subject-api/get-ext-captions?subjectId=$subjectId&resourceId=$streamId&episode=0",
                )
                for (path in captions) {
                    api(path)?.list("extCaptions")?.forEach { c ->
                        val subUrl = c.str("url") ?: return@forEach
                        val subName = c.str("lanName") ?: c.str("lan") ?: language
                        subtitleCallback(newSubtitleFile(subName, subUrl))
                    }
                }
            }
            if (found) break
        }
        return found
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val parts = data.substringAfterLast("/").split("|")
        val id = parts[0]
        val se = parts.getOrElse(1) { "0" }
        val ep = parts.getOrElse(2) { "0" }

        // the title itself + every dubbed version of it
        val versions = linkedMapOf(id to "Original")
        api("/wefeed-mobile-bff/subject-api/get?subjectId=$id")?.list("dubs")?.forEach { dub ->
            val dubId = dub.str("subjectId") ?: return@forEach
            versions[dubId] = dub.str("lanName") ?: "Dub"
        }

        var found = false
        for ((subjectId, language) in versions) {
            if (emit(subjectId, language, se, ep, subtitleCallback, callback)) found = true
        }
        return found
    }

    companion object {
        const val KEY_FAMILY = "family_watch"
    }
}
