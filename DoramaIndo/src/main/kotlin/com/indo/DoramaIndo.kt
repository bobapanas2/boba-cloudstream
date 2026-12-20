package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

// DoramaIndo (doramaindo.ai, Next.js dengan REST API resmi).
// Katalog: GET /api/v1/dramas?page=N&limit=24&...
// Cari   : GET /api/v1/dramas?q=<q>&limit=24
// Detail : GET /api/v1/dramas/<slug>
// Stream : GET /api/v1/episodes/<epId> -> files[].url (/api/v1/files/<id>/stream -> 307 MP4)
class DoramaIndo : MainAPI() {
    override var mainUrl = "https://doramaindo.ai"
    override var name = "DoramaIndo"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.AsianDrama, TvType.TvSeries, TvType.Movie
    )

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    private val headers
        get() = mapOf(
            "User-Agent" to userAgent,
            "Accept" to "application/json, */*",
            "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8",
            "Referer" to "$mainUrl/"
        )

    override val mainPage = mainPageOf(
        "" to "Terbaru",
        "country=South%20Korea" to "Drama Korea",
        "country=China" to "Drama China",
        "country=Japan" to "Drama Jepang",
        "country=Thailand" to "Drama Thailand",
        "format=Movie" to "Film Asia"
    )

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", true) }

    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("""\s*\((?:19|20)\d{2}\)\s*$"""), "")
        .trim()

    private fun toSearchResponse(obj: JSONObject): SearchResponse? {
        val slug = obj.str("slug") ?: return null
        val rawTitle = obj.str("title") ?: return null
        val title = cleanTitle(rawTitle).ifBlank { rawTitle }
        val cover = obj.str("cover")?.let { if (it.startsWith("http")) it else "$mainUrl$it" }
        val year = obj.optInt("year", 0).takeIf { it > 0 }
        val isMovie = obj.str("format").equals("Movie", true)
        val url = "$mainUrl/nonton-$slug"
        return if (isMovie) {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = cover
                this.year = year
            }
        } else {
            newTvSeriesSearchResponse(title, url, TvType.AsianDrama) {
                this.posterUrl = cover
                this.year = year
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val filter = if (request.data.isNotBlank()) "&${request.data}" else ""
        val res = app.get(
            "$mainUrl/api/v1/dramas?page=$page&limit=24$filter",
            headers = headers,
            timeout = 20L
        )
        if (res.code != 200) throw ErrorLoadingException("$name API error (HTTP ${res.code}).")
        val root = JSONObject(res.text)
        val arr = root.optJSONArray("items") ?: JSONArray()
        val items = mutableListOf<SearchResponse>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { toSearchResponse(it) }?.let { items.add(it) }
        }
        return newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = items.size >= 24)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val res = app.get(
            "$mainUrl/api/v1/dramas?q=$q&limit=24",
            headers = headers,
            timeout = 20L
        )
        if (res.code != 200) return emptyList()
        val arr = JSONObject(res.text).optJSONArray("items") ?: JSONArray()
        val items = mutableListOf<SearchResponse>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { toSearchResponse(it) }?.let { items.add(it) }
        }
        return items.distinctBy { it.url }
    }

    private fun extractSlug(url: String): String {
        val last = url.substringBefore("?").substringBefore("#").trimEnd('/').substringAfterLast("/")
        return last
            .removePrefix("nonton-")
            .replace(Regex("""-(?:19|20)\d{2}$"""), "")
            .ifBlank { last }
    }

    override suspend fun load(url: String): LoadResponse {
        val rawLast = url.substringBefore("?").substringBefore("#").trimEnd('/').substringAfterLast("/")
        val slugCandidates = listOf(
            rawLast.removePrefix("nonton-"),
            extractSlug(url),
            rawLast
        ).distinct().filter { it.isNotBlank() }

        var root: JSONObject? = null
        for (cand in slugCandidates) {
            val res = app.get("$mainUrl/api/v1/dramas/$cand", headers = headers, timeout = 20L)
            if (res.code == 200) {
                val json = JSONObject(res.text)
                if (json.optJSONObject("drama") != null) {
                    root = json
                    break
                }
            }
        }
        val validRoot = root ?: throw ErrorLoadingException("Detail $name gagal dimuat.")
        val drama = validRoot.optJSONObject("drama") ?: throw ErrorLoadingException("Data $name kosong.")
        val rawTitle = drama.str("title") ?: rawLast
        val title = cleanTitle(rawTitle).ifBlank { rawTitle }
        val poster = drama.str("cover")?.let { if (it.startsWith("http")) it else "$mainUrl$it" }
        val plot = drama.str("synopsis")
        val year = drama.optInt("year", 0).takeIf { it > 0 }
        val country = drama.str("country")
        val isMovie = drama.str("format").equals("Movie", true)
        val season = Regex("""(?i)\b(?:season|s)\s*(\d{1,2})\b""").find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1

        val genres = mutableListOf<String>()
        drama.optJSONArray("genres")?.let { gArr ->
            for (i in 0 until gArr.length()) {
                val g = gArr.optString(i).trim()
                if (g.isNotBlank() && !g.equals("null", true)) genres.add(g)
            }
        }
        val cast = mutableListOf<ActorData>()
        drama.optJSONArray("cast")?.let { cArr ->
            for (i in 0 until cArr.length()) {
                val c = cArr.optJSONObject(i) ?: continue
                val aName = c.str("name") ?: continue
                cast.add(ActorData(actor = Actor(aName, null), roleString = c.str("character")))
            }
        }
        val recs = mutableListOf<SearchResponse>()
        validRoot.optJSONArray("similar")?.let { sArr ->
            for (i in 0 until sArr.length()) {
                sArr.optJSONObject(i)?.let { toSearchResponse(it) }?.let { recs.add(it) }
            }
        }

        val epArr = validRoot.optJSONArray("episodes") ?: JSONArray()
        val episodes = mutableListOf<Episode>()
        for (i in 0 until epArr.length()) {
            val ep = epArr.optJSONObject(i) ?: continue
            val epId = ep.optInt("id", 0)
            if (epId == 0) continue
            val epNum = ep.optInt("number", i + 1).takeIf { it > 0 } ?: (i + 1)
            val epLabel = ep.str("label") ?: "Episode $epNum"
            episodes.add(
                newEpisode("$mainUrl/api/v1/episodes/$epId") {
                    this.name = epLabel
                    this.season = season
                    this.episode = epNum
                    this.description = ep.str("synopsis")
                }
            )
        }
        episodes.sortBy { it.episode ?: 0 }

        val response = if (isMovie && episodes.size <= 1) {
            val movieData = episodes.firstOrNull()?.data
                ?: drama.optInt("firstEpisodeId", 0).takeIf { it > 0 }?.let { "$mainUrl/api/v1/episodes/$it" }
                ?: url
            newMovieLoadResponse(title, url, TvType.Movie, movieData) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = genres
                this.actors = cast
                this.recommendations = recs.distinctBy { it.url }.take(12)
            }
        } else {
            newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = genres
                this.actors = cast
                this.recommendations = recs.distinctBy { it.url }.take(12)
            }
        }
        val hints = listOfNotNull(country)
        TmdbHelper.enrich(response, isMovie = isMovie && episodes.size <= 1, hints = hints)
        return response
    }

    private fun qualityOf(res: String?): Int = when {
        res == null -> Qualities.Unknown.value
        res.contains("2160") -> Qualities.P2160.value
        res.contains("1440") -> Qualities.P1440.value
        res.contains("1080") -> Qualities.P1080.value
        res.contains("720") -> Qualities.P720.value
        res.contains("480") -> Qualities.P480.value
        res.contains("360") -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val epUrl = if (data.contains("/api/v1/episodes/")) {
            data
        } else {
            throw ErrorLoadingException("Tautan episode $name tidak valid.")
        }
        val res = app.get(epUrl, headers = headers, timeout = 20L)
        if (res.code != 200) {
            throw ErrorLoadingException("Episode $name gagal dimuat (HTTP ${res.code}).")
        }
        val files = JSONObject(res.text).optJSONArray("files") ?: JSONArray()
        if (files.length() == 0) {
            throw ErrorLoadingException("Berkas video $name belum tersedia.")
        }
        var emitted = false
        for (i in 0 until files.length()) {
            val f = files.optJSONObject(i) ?: continue
            val rawUrl = f.str("url") ?: f.str("downloadUrl") ?: continue
            val streamUrl = if (rawUrl.startsWith("http")) rawUrl else "$mainUrl$rawUrl"
            val resLabel = f.str("resolution") ?: "Auto"
            val quality = qualityOf(resLabel)
            callback(
                newExtractorLink(
                    name,
                    "$name $resLabel",
                    streamUrl,
                    type = ExtractorLinkType.VIDEO
                ) {
                    this.quality = quality
                    this.referer = "$mainUrl/"
                    this.headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to "$mainUrl/",
                        "Accept" to "*/*"
                    )
                }
            )
            emitted = true
        }
        return emitted
    }
}
