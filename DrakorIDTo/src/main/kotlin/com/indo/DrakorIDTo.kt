package com.indo

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

// DrakorID To (drakorid.to) — drama Korea, China, Jepang, Thailand, dan film Asia.
// Katalog SSR memakai /list/<page>, /kategori/<slug>/<page>, dan /cari.html?q=<query>
// dengan kartu article.movie-list-card. Pemutaran menggunakan sesi akun pengguna sendiri
// yang login lewat Pengaturan Plugin (⚙ -> DrakorIDToAuth) melalui halaman resmi situs;
// plugin mencoba watch-max, watch-fast, lalu watch-lite dan men-decode player/bunny*.php?v=.
class DrakorIDTo : MainAPI() {
    override var mainUrl = "https://drakorid.to"
    override var name = "DrakorID To"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries, TvType.Movie)

    private val defaultUserAgent =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    private val cfKiller = CloudflareKiller()

    private fun activeUserAgent(): String {
        val ctx = CommonActivity.activity
        return DrakorIDToAuth.sessionUserAgent(ctx) ?: defaultUserAgent
    }

    private fun requestHeaders(referer: String = "$mainUrl/"): Map<String, String> = mapOf(
        "User-Agent" to activeUserAgent(),
        "Accept" to "*/*",
        "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8",
        "Referer" to referer
    )

    private fun sessionCookies(): Map<String, String> =
        DrakorIDToAuth.sessionCookieMap(CommonActivity.activity)

    private fun isChallengeHtml(html: String): Boolean {
        val lower = html.lowercase()
        return lower.contains("just a moment") ||
            lower.contains("challenges.cloudflare.com") ||
            lower.contains("cf-chl") ||
            lower.contains("attention required")
    }

    private suspend fun fetchDoc(url: String, referer: String = "$mainUrl/"): Document {
        val hdrs = requestHeaders(referer)
        val cookies = sessionCookies()
        var lastError: Exception? = null
        repeat(2) {
            try {
                val res = app.get(url, headers = hdrs, cookies = cookies, timeout = 20L)
                if (!isChallengeHtml(res.text)) {
                    DrakorIDToAuth.mergeSessionCookies(CommonActivity.activity, res.cookies)
                    return res.document
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        val solved = runCatching {
            app.get(url, headers = hdrs, cookies = cookies, interceptor = cfKiller, timeout = 30L)
        }.getOrNull()
        if (solved != null && !isChallengeHtml(solved.text)) {
            DrakorIDToAuth.mergeSessionCookies(CommonActivity.activity, solved.cookies)
            return solved.document
        }
        throw ErrorLoadingException(
            "$name tidak menjawab stabil" + (lastError?.message?.let { ": $it" } ?: "")
        )
    }

    override val mainPage = mainPageOf(
        "list/" to "Update Terbaru",
        "kategori/drama-korea/" to "Drama Korea",
        "kategori/film-korea/" to "Film Korea",
        "kategori/drama-china/" to "Drama China",
        "kategori/drama-jepang/" to "Drama Jepang",
        "kategori/drama-thailand/" to "Drama Thailand",
        "kategori/variety-show/" to "Variety Show",
        "kategori/romance/" to "Romance",
        "kategori/action/" to "Action",
        "kategori/comedy/" to "Comedy",
        "kategori/thriller/" to "Thriller",
        "kategori/fantasy/" to "Fantasy",
        "kategori/horror/" to "Horror",
        "kategori/adventure/" to "Adventure"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = "$mainUrl/${request.data}$page"
        val doc = fetchDoc(url)
        val items = doc.select("article.movie-list-card")
            .mapNotNull { toSearchResponse(it) }
            .distinctBy { it.url }
        if (items.isEmpty() && page <= 1) {
            throw ErrorLoadingException("Katalog $name kosong dari server. Coba lagi sebentar lagi.")
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = fetchDoc("$mainUrl/cari.html?q=$q")
        return doc.select("article.movie-list-card")
            .mapNotNull { toSearchResponse(it) }
            .distinctBy { it.url }
    }

    private fun cleanTitle(raw: String): String = raw.trim()
        .replace(Regex("""^(?:Nonton\s+)?(?:Drama|Film)\s+(?:Korea|China|Jepang|Thailand)?\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*Sub(?:title)?\s*Indo(?:nesia)?.*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*-\s*Drakor\.id.*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*\((?:19|20)\d{2}\)\s*$"""), "")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()

    private fun yearOf(raw: String): Int? =
        Regex("""\b((?:19|20)\d{2})\b""").findAll(raw).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    private fun toSearchResponse(card: Element): SearchResponse? {
        val linkEl = card.selectFirst("a.movie-list-card__media, a[href*='/nonton/']") ?: return null
        val href = fixUrlNull(linkEl.attr("href")) ?: return null
        if (!href.startsWith(mainUrl)) return null
        val img = card.selectFirst("img")
        val titleEl = card.selectFirst(".movie-list-card__title")
        val rawTitle = titleEl?.attr("data-original-title")?.trim()?.ifBlank { null }
            ?: img?.attr("alt")?.trim()?.ifBlank { null }
            ?: titleEl?.text()?.trim()?.ifBlank { null }
            ?: return null
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) return null
        val poster = img?.attr("data-src")?.ifBlank { null }
            ?: img?.attr("src")?.ifBlank { null }
        val year = yearOf(rawTitle)
        return newTvSeriesSearchResponse(title, href, TvType.AsianDrama) {
            this.posterUrl = poster?.let { fixUrlNull(it) }
            this.year = year
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = fetchDoc(url)
        val html = doc.outerHtml()
        val slug = Regex("""var\s+link\s*=\s*["']([^"']+)["']""").find(html)?.groupValues?.getOrNull(1)
            ?: url.trimEnd('/').substringAfterLast("/")
        val mTipe = Regex("""var\s+mTipe\s*=\s*(\d+)""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 2

        val rawTitle = doc.selectFirst(".komentar-sheet-subtitle")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()?.ifBlank { null }
            ?: doc.selectFirst("title")?.text()?.trim()?.ifBlank { null }
            ?: slug
        val title = cleanTitle(rawTitle)
        val poster = doc.selectFirst("img.poster-img")?.attr("src")?.let { fixUrlNull(it) }
            ?: doc.selectFirst("meta[property='og:image']")?.attr("content")?.let { fixUrlNull(it) }
        val plot = doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()
            ?.replace(Regex("""^Link Nonton .*? Subtitle Indonesia,\s*""", RegexOption.IGNORE_CASE), "")
            ?.replace(Regex("""\s*Download .*?$""", RegexOption.IGNORE_CASE), "")
            ?.ifBlank { null }
        val year = yearOf(rawTitle)
        val season = Regex("""(?:\bseason\s*|\bs)(\d{1,2})\b""", RegexOption.IGNORE_CASE)
            .find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1

        val epNumbers = doc.select("button[data-episode]")
            .mapNotNull { it.attr("data-episode").trim().toIntOrNull() }
            .filter { it > 0 }
            .distinct()
            .sorted()

        val recommendations = doc.select("article.movie-list-card, a.right-rail-popular-card[href*='/nonton/']")
            .mapNotNull { el ->
                if (el.tagName() == "article") {
                    toSearchResponse(el)
                } else {
                    val href = fixUrlNull(el.attr("href")) ?: return@mapNotNull null
                    val rTitle = el.attr("title").trim().ifBlank { null } ?: return@mapNotNull null
                    val img = el.selectFirst("img")?.attr("src")?.let { fixUrlNull(it) }
                    newTvSeriesSearchResponse(cleanTitle(rTitle), href, TvType.AsianDrama) {
                        this.posterUrl = img
                        this.year = yearOf(rTitle)
                    }
                }
            }
            .distinctBy { it.url }
            .filterNot { it.url.trimEnd('/') == url.trimEnd('/') }
            .take(12)

        val isSeries = mTipe == 2 || epNumbers.size > 1
        val hints = listOfNotNull(
            if (rawTitle.contains("Korea", true)) "South Korea" else null,
            if (rawTitle.contains("China", true)) "China" else null,
            if (rawTitle.contains("Jepang", true)) "Japan" else null,
            if (rawTitle.contains("Thailand", true)) "Thailand" else null
        )

        val response = if (isSeries) {
            val numbers = epNumbers.ifEmpty { listOf(1) }
            val episodes = numbers.map { ep ->
                newEpisode("$slug|$ep") {
                    this.name = "Episode $ep"
                    this.season = season
                    this.episode = ep
                }
            }
            newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.recommendations = recommendations
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, "$slug|1") {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.recommendations = recommendations
            }
        }
        TmdbHelper.enrich(response, isMovie = !isSeries, hints = hints)
        return response
    }

    private fun qualityFromUrl(url: String): Int = when {
        url.contains("/2160p/", true) || url.contains("2160p", true) -> Qualities.P2160.value
        url.contains("/1440p/", true) || url.contains("1440p", true) -> Qualities.P1440.value
        url.contains("/1080p/", true) || url.contains("1080p", true) -> Qualities.P1080.value
        url.contains("/720p/", true) || url.contains("720p", true) -> Qualities.P720.value
        url.contains("/480p/", true) || url.contains("480p", true) -> Qualities.P480.value
        url.contains("/360p/", true) || url.contains("360p", true) -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }

    private fun decodeBase64Safe(raw: String): String? {
        val clean = raw.replace(" ", "+").replace("&amp;", "&").trim()
        return runCatching {
            String(Base64.decode(clean, Base64.DEFAULT), Charsets.UTF_8).trim()
        }.getOrNull() ?: runCatching {
            String(Base64.decode(clean, Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8).trim()
        }.getOrNull()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val slug: String
        val ep: String
        if (data.contains("|")) {
            slug = data.substringBefore("|").trim()
            ep = data.substringAfter("|").trim().ifBlank { "1" }
        } else {
            slug = data.trimEnd('/').substringAfterLast("/")
            ep = "1"
        }
        val referer = "$mainUrl/nonton/$slug/"
        val linkHeaders = requestHeaders("$mainUrl/") + ("Origin" to mainUrl)

        var foundAny = false
        var sawLoginGate = false
        val seenUrls = mutableSetOf<String>()
        val counting: (ExtractorLink) -> Unit = { link ->
            if (seenUrls.add(link.url)) {
                foundAny = true
                callback(link)
            }
        }

        // Coba mode kualitas tertinggi dulu sesuai hak akun pengguna:
        // watch-max (HD/FHD), watch-fast (MP4 BunnyCDN), watch-lite (HLS).
        for (mode in listOf("max", "fast", "lite")) {
            val watchUrl = "$mainUrl/watch-$mode/$slug/$ep"
            val doc = runCatching { fetchDoc(watchUrl, referer) }.getOrNull() ?: continue
            val html = doc.outerHtml()
            if (html.contains("belum login", true) || html.contains("hanya bisa streaming 1x", true)) {
                sawLoginGate = true
            }

            // 1) Ekstrak parameter base64 v= pada iframe player/bunny*.php
            val modeLabel = mode.uppercase()
            val vParams = Regex("""player/bunny[^"'<>]*?(?:\?|&amp;|&)v=([A-Za-z0-9+/=_\-%]+)""")
                .findAll(html).map { it.groupValues[1] }.distinct().toList()
            for (rawV in vParams) {
                val decoded = decodeBase64Safe(rawV) ?: continue
                if (!decoded.startsWith("http")) continue
                if (decoded.contains(".m3u8", true)) {
                    emitM3u8Safely("$name $modeLabel", decoded, "$mainUrl/", linkHeaders, counting)
                } else {
                    val q = qualityFromUrl(decoded)
                    val qTag = if (q != Qualities.Unknown.value) "${q}p" else modeLabel
                    counting(
                        newExtractorLink("$name $modeLabel", "$name $modeLabel $qTag", decoded, type = ExtractorLinkType.VIDEO) {
                            this.quality = q
                            this.referer = "$mainUrl/"
                            this.headers = linkHeaders
                        }
                    )
                }
            }

            // 2) Cadangan: buka iframe player langsung bila memakai host/format lain.
            doc.select("iframe[src], video source[src]").forEach { el ->
                val src = el.attr("src").trim()
                if (src.isBlank() || src.contains("youtube.com") || src.contains("youtu.be")) return@forEach
                val full = fixUrlNull(src) ?: return@forEach
                runCatching {
                    when {
                        full.contains("/player/bunny") -> {
                            val pHtml = app.get(full, headers = requestHeaders(watchUrl), cookies = sessionCookies(), timeout = 20L).text
                            Regex("""https?://[^"'\\\s<>]+?(?:\.m3u8|\.mp4)(?:\?[^"'\\\s<>]*)?""", RegexOption.IGNORE_CASE)
                                .findAll(pHtml.replace("\\/", "/")).map { it.value }.distinct().take(4).forEach { mediaUrl ->
                                    if (mediaUrl.contains(".m3u8", true)) {
                                        emitM3u8Safely("$name $modeLabel", mediaUrl, "$mainUrl/", linkHeaders, counting)
                                    } else {
                                        counting(
                                            newExtractorLink("$name $modeLabel", "$name $modeLabel", mediaUrl, type = ExtractorLinkType.VIDEO) {
                                                this.quality = qualityFromUrl(mediaUrl)
                                                this.referer = "$mainUrl/"
                                                this.headers = linkHeaders
                                            }
                                        )
                                    }
                                }
                        }
                        full.contains(".m3u8", true) -> emitM3u8Safely("$name $modeLabel", full, "$mainUrl/", linkHeaders, counting)
                        full.contains(".mp4", true) -> counting(
                            newExtractorLink("$name $modeLabel", "$name $modeLabel", full, type = ExtractorLinkType.VIDEO) {
                                this.quality = qualityFromUrl(full)
                                this.referer = "$mainUrl/"
                                this.headers = linkHeaders
                            }
                        )
                        else -> loadExtractor(full, watchUrl, subtitleCallback, counting)
                    }
                }
            }
        }

        if (!foundAny) {
            if (sawLoginGate) {
                throw ErrorLoadingException(
                    "Sesi login drakorid.to belum ada / habis (guest dibatasi 1x/hari). " +
                        "Silakan login lewat Pengaturan Plugin (⚙) DrakorID To."
                )
            }
            throw ErrorLoadingException(
                "Tautan putar DrakorID To gagal diambil. Pastikan sudah login lewat Pengaturan Plugin (⚙)."
            )
        }
        return true
    }

    private suspend fun emitM3u8Safely(
        sourceName: String,
        url: String,
        referer: String,
        reqHeaders: Map<String, String>,
        callback: (ExtractorLink) -> Unit
    ) {
        val text = runCatching {
            app.get(url, headers = reqHeaders, timeout = 15L).text
        }.getOrNull().orEmpty()
        if (text.contains("#EXT-X-MEDIA:TYPE=AUDIO", ignoreCase = true)) {
            val maxRes = Regex("""RESOLUTION=\d+x(\d+)""").findAll(text)
                .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0
            val quality = when {
                maxRes >= 2160 -> Qualities.P2160.value
                maxRes >= 1440 -> Qualities.P1440.value
                maxRes >= 1080 -> Qualities.P1080.value
                maxRes >= 720 -> Qualities.P720.value
                maxRes >= 480 -> Qualities.P480.value
                maxRes >= 360 -> Qualities.P360.value
                else -> qualityFromUrl(url)
            }
            callback(
                newExtractorLink(sourceName, sourceName, url, type = ExtractorLinkType.M3U8) {
                    this.quality = quality
                    this.referer = referer
                    this.headers = reqHeaders
                }
            )
        } else {
            val links = runCatching {
                M3u8Helper.generateM3u8(sourceName, url, referer = referer, headers = reqHeaders)
                    .filterNot { it.url.contains("iframes-", ignoreCase = true) }
            }.getOrDefault(emptyList())
            if (links.isNotEmpty()) {
                links.forEach(callback)
            } else {
                val q = qualityFromUrl(url)
                val qTag = if (q != Qualities.Unknown.value) " ${q}p" else ""
                callback(
                    newExtractorLink(sourceName, "$sourceName$qTag", url, type = ExtractorLinkType.M3U8) {
                        this.quality = q
                        this.referer = referer
                        this.headers = reqHeaders
                    }
                )
            }
        }
    }
}
