package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

// Dubbindo / UVideo (www.dubbindo.site, skrip PlayTube).
// Menampilkan film, serial TV, dan anime dubbing Indonesia.
// Halaman watch memuat tautan MP4 langsung (240p/360p/480p/720p) yang
// redirect ke storage S3 dan menjawab HTTP 206.
class Dubbindo : MainAPI() {
    override var mainUrl = "https://www.dubbindo.site"
    override var name = "Dubbindo"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.Cartoon
    )

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    private val headers
        get() = mapOf(
            "User-Agent" to userAgent,
            "Accept" to "*/*",
            "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8",
            "Referer" to "$mainUrl/"
        )

    private suspend fun fetchDoc(url: String): Document {
        var lastError: Exception? = null
        repeat(2) {
            try {
                return app.get(url, headers = headers, timeout = 20L).document
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw ErrorLoadingException("$name tidak menjawab: ${lastError?.message ?: "timeout"}")
    }

    override val mainPage = mainPageOf(
        "videos/category/1" to "Film Movie",
        "videos/category/3" to "TV Series",
        "videos/category/4" to "Anime Movie",
        "videos/category/5" to "Anime Series",
        "videos/latest" to "Terbaru",
        "videos/trending" to "Trending"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) "$mainUrl/${request.data}" else "$mainUrl/${request.data}?page_id=$page"
        val doc = fetchDoc(url)
        val items = parseCards(doc)
        if (items.isEmpty() && page <= 1) {
            throw ErrorLoadingException("Katalog $name kosong dari server.")
        }
        return newHomePageResponse(request.name, items, hasNext = items.size >= 12)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = fetchDoc("$mainUrl/search?keyword=$q")
        return parseCards(doc)
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        val anchors = doc.select(".video-wrapper a[href*='/watch/'], a[href*='/watch/']")
        for (a in anchors) {
            val href = fixUrlNull(a.attr("href")) ?: continue
            if (!href.contains("/watch/") || href.contains("#")) continue
            val img = a.selectFirst("img") ?: a.parent()?.selectFirst("img")
            val rawTitle = a.attr("title").trim().ifBlank { null }
                ?: img?.attr("alt")?.trim()?.ifBlank { null }
                ?: a.text().trim().ifBlank { null }
                ?: continue
            if (rawTitle.length < 2 || rawTitle.equals("Watch", true)) continue
            if (!seen.add(href)) continue
            val poster = img?.let { it.imageUrl() }
            val title = cleanTitle(rawTitle)
            val year = yearOf(rawTitle)
            val isAnime = rawTitle.contains("anime", true) || rawTitle.contains("one piece", true) ||
                rawTitle.contains("naruto", true) || rawTitle.contains("hunter x hunter", true)
            val isSeries = Regex("""(?i)\b(?:s\d{1,2}\s*e\d{1,3}|ep(?:isode)?\s*\d+)\b""").containsMatchIn(rawTitle)
            val item = when {
                isAnime -> newAnimeSearchResponse(title, href, TvType.Anime) {
                    this.posterUrl = poster
                    this.year = year
                }
                isSeries -> newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = year
                }
                else -> newMovieSearchResponse(title, href, TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                }
            }
            results.add(item)
        }
        return results
    }

    private fun Element.imageUrl(): String? {
        val src = attr("data-src").ifBlank { attr("data-original") }.ifBlank { attr("src") }
        return if (src.startsWith("data:")) null else fixUrlNull(src)
    }

    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("""\[(?:S\d+\s*E\d+|.*?)\]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""(?i)\s*(?:dubbing|dub)\s+indo(?:nesia)?.*$"""), "")
        .replace(Regex("""(?i)\s*indo\s+dub.*$"""), "")
        .replace(Regex("""\s*\((?:19|20)\d{2}\)\s*"""), " ")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
        .ifBlank { raw.trim() }

    private fun yearOf(raw: String): Int? =
        Regex("""\b((?:19|20)\d{2})\b""").findAll(raw).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    override suspend fun load(url: String): LoadResponse {
        val doc = fetchDoc(url)
        val rawTitle = doc.selectFirst("h1, meta[property='og:title']")?.let {
            it.attr("content").ifBlank { it.text() }
        }?.trim() ?: name
        val title = cleanTitle(rawTitle)
        val poster = fixUrlNull(doc.selectFirst("meta[property='og:image']")?.attr("content"))
        val plot = doc.selectFirst("meta[property='og:description'], .watch-video-description p")
            ?.let { it.attr("content").ifBlank { it.text() } }
            ?.trim()?.ifBlank { null }
        val year = yearOf(rawTitle)
        val epMatch = Regex("""(?i)\bs0*(\d{1,2})\s*e0*(\d{1,3})\b""").find(rawTitle)
        val epOnly = Regex("""(?i)\bep(?:isode)?\s*0*(\d{1,3})\b""").find(rawTitle)
        val isSeries = epMatch != null || epOnly != null
        val tags = listOf("Dubbing Indonesia")
        val recs = parseCards(doc).filterNot { it.url == url }.take(12)

        val response = if (isSeries) {
            val s = epMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
            val e = (epMatch?.groupValues?.getOrNull(2) ?: epOnly?.groupValues?.getOrNull(1))?.toIntOrNull() ?: 1
            val episodes = listOf(
                newEpisode(url) {
                    this.name = "Episode $e"
                    this.season = s
                    this.episode = e
                }
            )
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.recommendations = recs
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.recommendations = recs
            }
        }
        // Jangan paksa hint "Indonesia": Dubbindo berisi film Hollywood/anime/drama dubbing Indo.
        TmdbHelper.enrich(response, isMovie = !isSeries)
        return response
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, headers = headers, timeout = 20L).text.replace("\\/", "/")
        val urls = Regex(
            """https?://[^"'\\\s<>]+?\.(?:mp4|m3u8)(?:\?[^"'\\\s<>]*)?""",
            RegexOption.IGNORE_CASE
        ).findAll(html).map { it.value }
            .filterNot {
                val lower = it.lowercase()
                lower.contains("preview") || lower.contains("trailer") ||
                    lower.contains("ad_") || lower.contains("blank") ||
                    lower.contains("bigbuckbunny") || lower.contains("test-videos")
            }
            .distinct()
            .toList()
        if (urls.isEmpty()) {
            throw ErrorLoadingException("Tautan video $name tidak ditemukan.")
        }
        var emitted = false
        for (rawUrl in urls) {
            val isHls = rawUrl.contains(".m3u8", ignoreCase = true)
            val quality = when {
                rawUrl.contains("2160") -> Qualities.P2160.value
                rawUrl.contains("1440") -> Qualities.P1440.value
                rawUrl.contains("1080") -> Qualities.P1080.value
                rawUrl.contains("720") -> Qualities.P720.value
                rawUrl.contains("480") -> Qualities.P480.value
                rawUrl.contains("360") -> Qualities.P360.value
                rawUrl.contains("240") -> Qualities.P240.value
                else -> Qualities.Unknown.value
            }
            val label = if (quality == Qualities.Unknown.value) name else "$name ${quality}p"
            callback(
                newExtractorLink(
                    name,
                    label,
                    rawUrl,
                    type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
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
