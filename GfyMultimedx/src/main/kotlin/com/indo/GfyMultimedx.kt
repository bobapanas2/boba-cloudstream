package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class GfyMultimedx : MainAPI() {
    override var mainUrl = "https://gfymultimedx.online"
    override var name = "GfyMultimedx"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    private fun getAuthHeaders(): Map<String, String> {
        val cookie = GfyAuth.sessionCookie(
            com.lagradost.cloudstream3.CommonActivity.activity
        )
        return if (!cookie.isNullOrBlank()) {
            headers + mapOf("Cookie" to cookie)
        } else {
            headers
        }
    }

    private fun loginRequiredMessage(hadSession: Boolean): String {
        val ctx = com.lagradost.cloudstream3.CommonActivity.activity
        return if (hadSession) {
            GfyAuth.clearSession(ctx)
            "Sesi login GfyMultimedx sudah kedaluwarsa. Login ulang lewat " +
                "Extensions > GfyMultimedx > tombol pengaturan (⚙), lalu minta kode OTP baru."
        } else {
            "GfyMultimedx mewajibkan login kode OTP email untuk membuka film/episode. " +
                "Login lewat Extensions > GfyMultimedx > tombol pengaturan (⚙): " +
                "masukkan email, minta kode, lalu masukkan 6 angkanya."
        }
    }

    // /film, /serial, dan /anime redirect ke home, jadi tidak dipakai
    // sebagai seksi. Home sendiri adalah daftar film terbaru.
    override val mainPage = mainPageOf(
        "$mainUrl/" to "Film Terbaru",
        "$mainUrl/genre/action" to "Action",
        "$mainUrl/genre/horror" to "Horor",
        "$mainUrl/genre/drama" to "Drama",
        "$mainUrl/genre/comedy" to "Komedi",
        "$mainUrl/genre/thriller" to "Thriller"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = fetchSectionItems(request.data, page)
        if (page > 1 && items.isNotEmpty()) {
            // Situs bisa mengabaikan ?page= dan mengembalikan halaman
            // pertama lagi; kalau isinya sama, anggap sudah habis
            // supaya pagination tidak mengulang kartu yang sama.
            val firstPageUrls = fetchSectionItems(request.data, 1).map { it.url }.toSet()
            if (items.all { it.url in firstPageUrls }) {
                return newHomePageResponse(request.name, emptyList(), hasNext = false)
            }
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private suspend fun fetchSectionItems(sectionUrl: String, page: Int): List<SearchResponse> {
        val url = if (page <= 1) sectionUrl else "$sectionUrl?page=$page"
        val doc = app.get(url, headers = headers).document
        return doc.select("a.web-media-link, a[href*='/film/']")
            .mapNotNull { toSearchResponse(it) }
            .distinctBy { it.url }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/cari?q=$encoded"
        val doc = app.get(url, headers = headers).document
        return doc.select("a.web-media-link, a[href*='/film/']").mapNotNull { toSearchResponse(it) }
    }

    private fun cleanTitle(raw: String): String {
        return raw.replace(Regex("""^Poster\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^[▶★\s0-9.]+"""), "")
            .replace(Regex("""(?:Film|Serial|Anime)$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun toSearchResponse(element: Element): SearchResponse? {
        val rawHref = element.attr("href").trim()
        if (rawHref.isBlank() || rawHref.startsWith("#")) return null
        if (!rawHref.contains("/film/")) return null

        val href = fixUrlNull(rawHref) ?: return null

        val rawTitle = element.attr("data-web-title").ifBlank { null }
            ?: element.selectFirst("img")?.attr("alt")?.ifBlank { null }
            ?: element.text().trim()
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) return null

        // Poster potret dari <img> dulu; backdrop hanya cadangan bila
        // tidak ada img (SearchResponse tidak punya backgroundPosterUrl).
        val poster = element.selectFirst("img")
            ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
            ?.ifBlank { null }?.let { fixUrlNull(it) }
            ?: element.attr("data-web-backdrop").ifBlank { null }?.let { fixUrlNull(it) }

        // Rating/tahun dari meta kartu, mis. "★ 4.9 · 2026 · 109m";
        // teks kartu jadi cadangan bila atribut meta kosong.
        val meta = element.attr("data-web-meta")
        val cardText = element.text()
        val score = Regex("""★\s*([0-9.]+)""").find(meta)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            ?: Regex("""★\s*([0-9.]+)""").find(cardText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val year = Regex("""\b(19\d{2}|20\d{2})\b""").find(meta)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""★[^·]*·\s*(19\d{2}|20\d{2})\b""").find(cardText)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val kind = element.attr("data-kind").lowercase()
        val tvType = when {
            kind.contains("anime") -> TvType.Anime
            kind.contains("serial") || kind.contains("series") || kind == "tv" -> TvType.TvSeries
            kind.contains("movie") || kind.contains("film") -> TvType.Movie
            meta.contains("Serial", ignoreCase = true) -> TvType.TvSeries
            meta.contains("Anime", ignoreCase = true) -> TvType.Anime
            else -> TvType.Movie
        }

        return when (tvType) {
            TvType.TvSeries -> newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
                score?.let { this.score = Score.from10(it) }
            }
            TvType.Anime -> newAnimeSearchResponse(title, href, TvType.Anime) {
                this.posterUrl = poster
                this.year = year
                score?.let { this.score = Score.from10(it) }
            }
            else -> newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
                score?.let { this.score = Score.from10(it) }
            }
        }
    }

    /**
     * Detail/episode tanpa sesi login di-redirect ke home. Kenali dari
     * URL akhir yang jadi home, atau halaman home (h1 nama situs tanpa
     * penanda detail apa pun), supaya home tidak di-parse sebagai detail.
     */
    private fun isRedirectedHome(requestedUrl: String, finalUrl: String, doc: Document): Boolean {
        fun pathOf(u: String) = u.substringBefore('?').substringBefore('#')
            .removePrefix(mainUrl).trimEnd('/')
        val requestedPath = pathOf(requestedUrl)
        if (requestedPath.isEmpty()) return false
        if (pathOf(finalUrl).isEmpty()) return true
        val h1 = doc.selectFirst("h1")?.text()?.trim().orEmpty()
        val hasDetailMarkers = doc.selectFirst(
            "[data-web-trailer], video, .web-media-poster, a[href*='/season-'][href*='/episode-']"
        ) != null
        return !hasDetailMarkers && h1.contains("GfyMultimedx", ignoreCase = true)
    }

    override suspend fun load(url: String): LoadResponse {
        val reqHeaders = getAuthHeaders()
        val resp = app.get(url, headers = reqHeaders)
        val doc = resp.document

        if (isRedirectedHome(url, resp.url, doc) ||
            doc.select("form[data-traffic-verification]").isNotEmpty() ||
            doc.title().contains("Akun", ignoreCase = true) ||
            doc.location().contains("/akun/masuk")
        ) {
            throw ErrorLoadingException(
                loginRequiredMessage(reqHeaders.containsKey("Cookie"))
            )
        }
        GfyAuth.mergeSessionCookies(
            com.lagradost.cloudstream3.CommonActivity.activity, resp.cookies
        )

        val rawTitle = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?: "GfyMultimedx"
        val title = cleanTitle(rawTitle)

        val poster = doc.selectFirst("meta[property='og:image']")?.attr("content")
            ?: doc.selectFirst("video[poster]")?.attr("poster")
            ?: doc.selectFirst(".web-media-poster img, img")?.attr("src")

        val plot = doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()
            ?: doc.selectFirst(".synopsis, p")?.text()?.trim()

        // Tahun hanya dari area metadata/judul (meta kartu "★ .. · 2026 · .."
        // atau "(2026)" di judul); regex tahun pertama seluruh halaman
        // gampang menangkap tahun dari rekomendasi/footer.
        // Kartu rekomendasi juga membawa data-web-meta (tahun film lain),
        // jadi hanya elemen meta non-link pertama yang dipakai.
        val metaArea = doc.select("[data-web-meta]:not(a)").firstOrNull()
            ?.let { it.attr("data-web-meta") + " " + it.text() }
            ?: doc.selectFirst(".web-media-meta, .detail-meta, .movie-meta")?.text()
            ?: ""
        val year = Regex("""\b(19\d{2}|20\d{2})\b""").find(metaArea)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""\((19\d{2}|20\d{2})\)""").find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val tags = doc.select("a[href*='/genre/']").map { it.text().trim() }.filter { it.isNotBlank() }.distinct()

        val trailerUrl = doc.selectFirst("[data-web-trailer]")?.attr("data-web-trailer")?.ifBlank { null }?.let {
            if (it.startsWith("http")) it else "https://www.youtube.com/watch?v=$it"
        }

        val epLinks = doc.select("a[href*='/season-'][href*='/episode-']")
        val isSeries = epLinks.isNotEmpty() || url.contains("/serial")

        val response = if (isSeries) {
            val episodes = epLinks.mapIndexedNotNull { index, a ->
                val epUrl = fixUrlNull(a.attr("href")) ?: return@mapIndexedNotNull null
                val epText = a.text().trim().replace(Regex("""\s+"""), " ")

                val sMatch = Regex("""season-(\d+)""", RegexOption.IGNORE_CASE).find(epUrl)
                    ?: Regex("""S(\d+)""", RegexOption.IGNORE_CASE).find(epText)
                val eMatch = Regex("""episode-(\d+)""", RegexOption.IGNORE_CASE).find(epUrl)
                    ?: Regex("""E(\d+)""", RegexOption.IGNORE_CASE).find(epText)

                val sNum = sMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                val eNum = eMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: (index + 1)
                val epName = epText.ifBlank { "S${sNum}E$eNum" }

                newEpisode(epUrl) {
                    this.name = epName
                    this.season = sNum
                    this.episode = eNum
                }
            }.ifEmpty {
                listOf(
                    newEpisode(url) {
                        this.name = "Episode 1"
                        this.season = 1
                        this.episode = 1
                    }
                )
            }

            val isAnime = tags.any { it.contains("anime", ignoreCase = true) } || url.contains("/anime")
            val tvType = if (isAnime) TvType.Anime else TvType.TvSeries

            newTvSeriesLoadResponse(title, url, tvType, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                trailerUrl?.let { trailers.add(TrailerData(it, null, false)) }
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                trailerUrl?.let { trailers.add(TrailerData(it, null, false)) }
            }
        }
        TmdbHelper.enrich(response, isMovie = !isSeries)
        return response
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val reqHeaders = getAuthHeaders()
        val pageResp = app.get(data, headers = reqHeaders)
        val doc = pageResp.document

        if (isRedirectedHome(data, pageResp.url, doc) ||
            doc.select("form[data-traffic-verification]").isNotEmpty() ||
            doc.title().contains("Akun", ignoreCase = true) ||
            pageResp.url.contains("/akun/masuk")
        ) {
            throw ErrorLoadingException(
                loginRequiredMessage(reqHeaders.containsKey("Cookie"))
            )
        }
        GfyAuth.mergeSessionCookies(
            com.lagradost.cloudstream3.CommonActivity.activity, pageResp.cookies
        )

        // 1. Extract subtitles from <track>
        doc.select("track[kind='subtitles'], track[src]").forEach { track ->
            val subUrl = fixUrlNull(track.attr("src")) ?: return@forEach
            val rawLang = track.attr("label").ifBlank { track.attr("srclang") }.ifBlank { "Indonesia" }
            val label = when (rawLang.lowercase()) {
                "id", "ind", "indonesia", "indonesian" -> "Indonesian"
                "en", "eng", "english" -> "English"
                else -> rawLang
            }
            subtitleCallback(newSubtitleFile(label, subUrl))
        }

        var foundStream = false

        // 2. Extract video from data-gfy-deferred-source
        val video = doc.selectFirst("video[data-gfy-deferred-source]")
        val deferredSource = video?.attr("data-gfy-deferred-source")

        if (!deferredSource.isNullOrBlank()) {
            try {
                val endpoint = fixUrl(deferredSource)
                val postResp = app.post(
                    endpoint,
                    headers = mapOf(
                        "Accept" to "application/json",
                        "X-Requested-With" to "XMLHttpRequest",
                        "Referer" to data,
                        "Origin" to mainUrl
                    ),
                    cookies = GfyAuth.sessionCookieMap(
                        com.lagradost.cloudstream3.CommonActivity.activity
                    ) + pageResp.cookies
                ).text

                val json = JSONObject(postResp)
                val streamUrl = json.optString("url")
                val isHls = json.optString("type") == "hls" || streamUrl.contains(".m3u8")

                if (streamUrl.isNotBlank() && streamUrl.startsWith("http")) {
                    if (isHls) {
                        try {
                            val m3u8Links = M3u8Helper.generateM3u8(this.name, streamUrl, mainUrl)
                            if (m3u8Links.isNotEmpty()) {
                                m3u8Links.forEach { callback(it) }
                                foundStream = true
                            } else {
                                callback(
                                    newExtractorLink(
                                        this.name,
                                        this.name,
                                        streamUrl,
                                        type = ExtractorLinkType.M3U8
                                    ) {
                                        this.referer = mainUrl
                                    }
                                )
                                foundStream = true
                            }
                        } catch (_: Exception) {
                            callback(
                                newExtractorLink(
                                    this.name,
                                    this.name,
                                    streamUrl,
                                    type = ExtractorLinkType.M3U8
                                ) {
                                    this.referer = mainUrl
                                }
                            )
                            foundStream = true
                        }
                    } else {
                        callback(
                            newExtractorLink(
                                this.name,
                                this.name,
                                streamUrl,
                                type = ExtractorLinkType.VIDEO
                            ) {
                                this.referer = mainUrl
                                this.quality = Qualities.P1080.value
                            }
                        )
                        foundStream = true
                    }
                }
            } catch (_: Exception) {
            }
        }

        // 3. Fallback: check for iframes
        doc.select("iframe.external-embed, .player iframe, iframe[src]").forEach { iframe ->
            val src = fixUrlNull(iframe.attr("src")) ?: return@forEach
            if (!src.contains("quge5") && !src.contains("adsterra") && !src.contains("highrevenueformat")) {
                loadExtractor(src, data, subtitleCallback, callback)
                foundStream = true
            }
        }

        return foundStream
    }
}
