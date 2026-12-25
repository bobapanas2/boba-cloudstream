package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.JsonAsString
import com.lagradost.nicehttp.NiceResponse
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

// Juragan Film (tv55.juragan.film, tema Muvipro WordPress).
// Katalog situs ditampilkan apa adanya, tanpa penyaringan kategori.
// Halaman detail memuat iframe pemutar icefile.web.id; tautan putar
// diambil langsung dari konfigurasi pemutar itu (sumber ter-seal +
// token putar) tanpa WebView. Host pemutar WAJIB telanjang
// (icefile.web.id): konfigurasi ter-seal untuk host itu, sehingga
// www.icefile.web.id gagal dibuka, token ditolak 403, dan stream
// ikut 403. Dibuktikan langsung: unseal + token + stream 206 hanya
// di host telanjang dengan UA browser dan Referer halaman embed.
class JuraganFilm : MainAPI() {
    override var mainUrl = "https://tv55.juragan.film"
    override var name = "Juragan Film"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.Movie, TvType.TvSeries, TvType.AsianDrama, TvType.Anime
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

    private val cfKiller = CloudflareKiller()

    private fun isIcefileLike(url: String): Boolean {
        val low = url.lowercase()
        return low.contains("icefile.web.id") ||
            low.contains("acefile.web.id") ||
            Regex("""https?://(?:www\.)?[a-z0-9-]+\.web\.id/embed/""").containsMatchIn(low)
    }

    private fun normalizePlayerUrl(url: String): String =
        url.replace(Regex("""^(https?://)www\.(?=[a-z0-9-]+\.web\.id/)""", RegexOption.IGNORE_CASE), "$1")


    private fun isChallengeHtml(html: String): Boolean {
        val lower = html.lowercase()
        return lower.contains("just a moment") ||
            lower.contains("challenges.cloudflare.com") ||
            lower.contains("cf-chl") || lower.contains("attention required")
    }

    // Stabil: jalur polos dulu (situs menjawab 200 tanpa challenge
    // di jaringan umum), retry sekali untuk gagal sesaat, killer
    // hanya bila benar-benar challenge. Sebelumnya semua request
    // katalog/detail/putar lewat WebView killer paralel sehingga
    // di perangkat bisa menggantung/error lalu tiba-tiba bisa.
    private suspend fun fetchDocStable(
        url: String,
        reqHeaders: Map<String, String> = headers
    ): org.jsoup.nodes.Document {
        var lastError: Exception? = null
        repeat(2) {
            try {
                val res = app.get(url, headers = reqHeaders, timeout = 15L)
                if (!isChallengeHtml(res.text)) return res.document
            } catch (e: Exception) {
                lastError = e
            }
        }
        val solved = runCatching {
            app.get(url, headers = reqHeaders, interceptor = cfKiller, timeout = 30L)
        }.getOrNull()
        if (solved != null && !isChallengeHtml(solved.text)) return solved.document
        throw ErrorLoadingException(
            "Juragan Film tidak menjawab stabil" +
                (lastError?.message?.let { ": $it" } ?: "") +
                ". Coba lagi sebentar lagi."
        )
    }

    private suspend fun fetchRespStable(
        url: String,
        reqHeaders: Map<String, String>
    ): NiceResponse {
        val plain = runCatching {
            app.get(url, headers = reqHeaders, timeout = 15L)
        }.getOrNull()
        if (plain != null && !isChallengeHtml(plain.text)) return plain
        return app.get(url, headers = reqHeaders, interceptor = cfKiller, timeout = 30L)
    }

    override val mainPage = mainPageOf(
        "" to "Upload Terbaru",
        "kategori-film/box-office/" to "Film Box Office",
        "kategori-film/ongoing/" to "Film Seri Ongoing",
        "kategori-film/drama-serial-korea/" to "Drama Korea",
        "kategori-film/drama-serial-china/" to "Drama China",
        "kategori-film/drama-serial-barat/" to "Serial Barat",
        "kategori-film/anime/" to "Anime",
        "kategori-film/action/" to "Action",
        "kategori-film/horror/" to "Horror",
        "kategori-film/comedy/" to "Comedy",
        "kategori-film/romance/" to "Romance"
    )

    private fun pageUrl(data: String, page: Int): String {
        val pagePart = if (page <= 1) "" else "page/$page/"
        return "$mainUrl/$data$pagePart"
    }

    private val cardSelector = "article.item"

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = fetchDocStable(pageUrl(request.data, page))
        val items = doc.select(cardSelector).mapNotNull { toSearchResponse(it) }.distinctBy { it.url }
        if (items.isEmpty() && page <= 1) {
            throw ErrorLoadingException("Katalog Juragan Film kosong dari server. Coba lagi sebentar lagi.")
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        // Ambil sampai 3 halaman hasil (bentuk /page/N/?s= terbukti di situs);
        // berhenti bila halaman kosong atau tidak menambah hasil baru.
        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        for (page in 1..3) {
            val url = if (page <= 1) "$mainUrl/?s=$q" else "$mainUrl/page/$page/?s=$q"
            val doc = try {
                fetchDocStable(url)
            } catch (e: Exception) {
                if (page <= 1) {
                    throw ErrorLoadingException("Pencarian Juragan Film gagal dimuat: ${e.message}")
                }
                break
            }
            val items = doc.select(cardSelector).mapNotNull { toSearchResponse(it) }
                .filter { seen.add(it.url) }
            if (items.isEmpty()) {
                if (page <= 1) {
                    throw ErrorLoadingException("Pencarian Juragan Film kosong dari server. Coba kata kunci lain atau coba lagi sebentar lagi.")
                }
                break
            }
            results.addAll(items)
        }
        return results
    }

    private fun cleanPoster(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url.replace(Regex("""-\d+x\d+(?=\.(?:jpg|jpeg|png|webp))""", RegexOption.IGNORE_CASE), "")
    }

    // "Nonton Dune: Prophecy Season 1 2024 Sub Indo" -> "Dune: Prophecy Season 1"
    // "Nonton Digger 2026 Film Seri Barat Sub Indo" -> "Digger"
    private fun cleanTitle(raw: String): String {
        var title = raw.trim()
            .replace(Regex("""^(?:Permalink (?:ke|to):|Nonton(?: Film)?)\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*Sub(?:title)?\s*Indo(?:nesia)?.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        title = title.replace(
            Regex("""\s+(?:19|20)\d{2}\s+(?:Film Seri\b.*|Drama\b.*|Serial\b.*)$""", RegexOption.IGNORE_CASE), ""
        ).trim()
        title = title.replace(Regex("""\s+(?:19|20)\d{2}$"""), "").trim()
        title = title.replace(Regex("""\s*\((?:19|20)\d{2}\)\s*"""), " ")
            .replace(Regex("""\s{2,}"""), " ").trim()
        return title
    }

    private fun yearOf(raw: String): Int? =
        Regex("""\b((?:19|20)\d{2})\b""").findAll(raw).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    private fun Element.imageUrl(): String? {
        val src = attr("data-src").ifBlank { attr("data-lazy-src") }.ifBlank { attr("src") }
        return cleanPoster(fixUrlNull(src))
    }

    private fun toSearchResponse(element: Element): SearchResponse? {
        val linkEl = element.selectFirst("h2.entry-title a, .entry-title a, .content-thumbnail a") ?: return null
        val href = fixUrlNull(linkEl.attr("href")) ?: return null
        if (!href.startsWith(mainUrl)) return null

        val rawTitle = element.selectFirst(".entry-title a")?.text()?.trim()?.ifBlank { null }
            ?: linkEl.attr("title").trim().ifBlank { null }
            ?: return null
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) return null

        val poster = element.selectFirst(".content-thumbnail img, img")?.imageUrl()
        val score = element.selectFirst(".gmr-rating-item")?.text()?.trim()?.toDoubleOrNull()
        val year = yearOf(rawTitle)
        val qualityEl = element.selectFirst(".gmr-quality-item a, .gmr-quality-item")
        val qualityRaw = listOfNotNull(
            qualityEl?.text()?.trim(),
            qualityEl?.attr("href")?.substringAfter("/kualitas/")?.trim('/')
        ).joinToString(" ")
        val quality = when {
            qualityRaw.contains("2160") || qualityRaw.contains("4k", true) -> "2160p"
            qualityRaw.contains("1440") -> "1440p"
            qualityRaw.contains("1080") -> "1080p"
            qualityRaw.contains("720") -> "720p"
            qualityRaw.contains("480") -> "480p"
            qualityRaw.contains("360") -> "360p"
            qualityRaw.contains("bluray", true) || qualityRaw.contains("webdl", true) ||
                qualityRaw.contains("webrip", true) || qualityRaw.contains("hd", true) -> "HD"
            else -> qualityEl?.text()?.trim()
        }
        val isSeries = href.contains("/film-seri/") ||
            element.selectFirst(".gmr-posttype-item")?.text()?.contains("Serial", true) == true ||
            element.selectFirst(".gmr-episode-item") != null

        return if (isSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
                score?.let { this.score = Score.from10(it) }
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
                score?.let { this.score = Score.from10(it) }
                if (!quality.isNullOrBlank()) addQuality(quality)
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        // Episode series adalah halaman turunan /2/, /3/, ... dari halaman
        // series; muat halaman induknya agar semua episode tampil.
        val baseUrl = url.replace(Regex("""/\d+/?$"""), "/")
        val doc = fetchDocStable(baseUrl)

        val rawTitle = doc.selectFirst(".gmr-movie-data .entry-title, h3.entry-title, h1.entry-title, h1")
            ?.text()?.trim() ?: name
        val title = cleanTitle(rawTitle)
        val poster = cleanPoster(doc.selectFirst("meta[property='og:image']")?.attr("content"))
            ?: doc.selectFirst(".gmr-movie-data img, figure.pull-left img")?.imageUrl()
        // Sinopsis hanya dari paragraf .gmr-movie-data yang bukan boilerplate
        // SEO/pemutar ("MEMUAT PEMUTAR", "Sebelum nonton ...", og:description
        // berisi kalimat SEO). Bila tidak ada yang bersih, kosongkan agar
        // TMDB yang mengisi.
        val plot = doc.select(".gmr-movie-data p, .entry-content-single p, .entry-content[itemprop=description] p")
            .map { it.text().trim() }
            .filter { it.length >= 40 }
            .firstOrNull { text ->
                val lower = text.lowercase()
                !lower.contains("memuat pemutar") &&
                    !lower.contains("sebelum nonton") &&
                    !lower.contains("ada baiknya pengunjung") &&
                    !lower.contains("watch streaming") &&
                    !lower.contains("sub indo") &&
                    !lower.contains("juraganfilm") &&
                    !lower.contains("layarkaca") &&
                    !lower.contains("download film") &&
                    !lower.contains("hanya ada di")
            }
        val score = doc.selectFirst("[itemprop='ratingValue']")?.text()?.trim()?.toDoubleOrNull()
        val rawYear = yearOf(rawTitle)
        val taxYear = doc.selectFirst(".gmr-movie-innermeta a[href*='/tahun/']")
            ?.text()?.trim()?.toIntOrNull()
        var season = Regex("""(?:Season\s*(\d+)|\bS0*(\d{1,2})\b)""", RegexOption.IGNORE_CASE)
            .find(rawTitle)?.let { m ->
                (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull()
            } ?: 1
        val explicitSeason1 = Regex("""(?:Season\s*1\b|\bS0*1\b)""", RegexOption.IGNORE_CASE)
            .containsMatchIn(rawTitle)
        // Untuk judul "Season 2 2026", taxonomy /tahun/ sering masih
        // memakai tahun tayang pertama (mis. Good Partner -> 2024).
        var year = if (season >= 2 && rawYear != null) rawYear else (taxYear ?: rawYear)
        var displayTitle = title
        val duration = parseDuration(doc.selectFirst(".gmr-movie-runtime")?.text())
        val tags = doc.select(".gmr-movie-innermeta a[href*='/kategori-film/']")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val actors = doc.select("[itemprop='actors'] [itemprop='name']")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val trailer = doc.select("iframe[src*='youtube.com/embed/'], a[href*='youtube.com/watch'], a[href*='youtu.be/']")
            .firstNotNullOfOrNull { el ->
                val href = el.attr("src").ifBlank { el.attr("href") }
                Regex("""(?:youtube\.com/(?:watch\?v=|embed/|shorts/)|youtu\.be/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""")
                    .find(href)?.groupValues?.getOrNull(1)
            }?.let { "https://www.youtube.com/watch?v=$it" }
        var recommendations = doc.select(
            "article.item, .gmr-grid .item, .gmr-module-posts .item, " +
                ".related-posts article, .gmr-related article, .gmr-related-posts article"
        )
            .mapNotNull { toSearchResponse(it) }
            .distinctBy { it.url }
            .filterNot { it.url.trimEnd('/') == baseUrl.trimEnd('/') }
        if (recommendations.isEmpty()) {
            // Halaman detail situs tidak memuat blok terkait; ambil kartu
            // kategori pertama judul ini sebagai rekomendasi sejenis.
            val categoryUrl = doc.select(".gmr-movie-innermeta a[href*='/kategori-film/']")
                .mapNotNull { fixUrlNull(it.attr("href")) }
                .firstOrNull { !it.contains("/ongoing/") }
            if (categoryUrl != null) {
                recommendations = runCatching {
                    fetchDocStable(categoryUrl)
                        .select(cardSelector)
                        .mapNotNull { toSearchResponse(it) }
                        .distinctBy { it.url }
                        .filterNot { it.url.trimEnd('/') == baseUrl.trimEnd('/') }
                        .take(12)
                }.getOrDefault(emptyList())
            }
        }

        // Tombol episode: .jf-eps-wrap berisi nomor 1..N, episode N>1 di
        // halaman turunan baseUrl + "N/".
        // Nomor episode dari teks tombol dan dari href turunan /N/ agar
        // tidak ada episode yang hilang bila teks tombol berubah format.
        // (Situs sendiri hanya mengunggah episode yang ada tombolnya;
        // halaman turunan di luar itu mengarah ke beranda.)
        val episodeNumbers = doc.select(".jf-eps-wrap a, .jf-eps-wrap span.post-page-numbers")
            .flatMap { el ->
                listOfNotNull(
                    el.text().trim().toIntOrNull(),
                    Regex("""/(\d+)/?$""").find(el.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                )
            }
            .filter { it in 1..500 }
            .distinct().sorted()
        val isSeries = baseUrl.contains("/film-seri/") || episodeNumbers.size > 1
        // Beberapa halaman situs salah melabeli Season 2 sebagai judul/tahun
        // Season 1 (contoh: Family Matters 2024 -2 yang file embed-nya
        // family.matters.s02.2026.e01.mp4). Intip judul file di config icefile
        // agar nomor season, tahun musim, dan metadata TMDB tepat.
        if (isSeries && season == 1 && !explicitSeason1) {
            val firstIcefile = doc.select("iframe[src], iframe[data-src]")
                .mapNotNull { fixUrlNull(it.attr("src").ifBlank { it.attr("data-src") }) }
                .map { normalizePlayerUrl(it) }
                .firstOrNull { isIcefileLike(it) }
            if (firstIcefile != null) {
                val cfgTitle = runCatching {
                    val res = app.get(
                        firstIcefile,
                        headers = headers + ("Referer" to baseUrl),
                        timeout = 8L
                    )
                    extractPlayerConfig(res.text)?.optString("title").orEmpty()
                }.getOrDefault("")
                if (cfgTitle.isNotBlank()) {
                    val detectedSeason = Regex(
                        """(?i)(?:^|[.\s_-])(?:s0*(\d{1,2})|season[.\s_-]*(\d{1,2}))(?:[.\s_-]|$)"""
                    ).find(cfgTitle)?.let { m ->
                        (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull()
                    }
                    if (detectedSeason != null && detectedSeason in 2..30) {
                        season = detectedSeason
                        if (!Regex("""(?i)\bseason\s*$season\b|\bs0*$season\b""").containsMatchIn(displayTitle)) {
                            displayTitle = "$displayTitle Season $season"
                        }
                        val detectedYear = Regex("""(?:^|[.\s_-])(20\d{2})(?:[.\s_-]|$)""")
                            .find(cfgTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        if (detectedYear != null) year = detectedYear
                    }
                }
            }
        }

        val response = if (isSeries) {
            val numbers = episodeNumbers.ifEmpty { listOf(1) }
            val episodes = numbers.map { ep ->
                val epUrl = if (ep <= 1) baseUrl else baseUrl.trimEnd('/') + "/$ep/"
                newEpisode(epUrl) {
                    this.name = "Episode $ep"
                    this.season = season
                    this.episode = ep
                }
            }
            newTvSeriesLoadResponse(displayTitle, baseUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
                score?.let { this.score = Score.from10(it) }
            }
        } else {
            newMovieLoadResponse(displayTitle, baseUrl, TvType.Movie, baseUrl) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
                score?.let { this.score = Score.from10(it) }
            }
        }
        TmdbHelper.enrich(response, isMovie = !isSeries)
        return response
    }

    // "Duration: 120 Min", "1 hr. 10 min" -> menit.
    private fun parseDuration(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val hours = Regex("""(\d+)\s*(?:hr|jam)\b""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val minutes = Regex("""(\d+)\s*(?:mins?|menit)\b""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + minutes
        return total.takeIf { it > 0 }
    }

    private fun qualityOf(text: String?): Int {
        // Resolusi "1280 x 544" (crop lebar): tingginya terpotong, jadi
        // kualitas ditentukan lebarnya (1280 -> 720p, 640 -> 360p).
        // Ambil yang tertinggi dari tafsiran lebar dan tinggi.
        val dims = text?.let {
            Regex("""(\d{3,4})\s*[x\u00d7]\s*(\d{3,4})""").find(it)
        }
        if (dims != null) {
            val width = dims.groupValues[1].toIntOrNull() ?: 0
            val height = dims.groupValues[2].toIntOrNull() ?: 0
            val byWidth = when {
                width >= 3840 -> Qualities.P2160.value
                width >= 2560 -> Qualities.P1440.value
                width >= 1920 -> Qualities.P1080.value
                width >= 1280 -> Qualities.P720.value
                width >= 854 -> Qualities.P480.value
                width >= 640 -> Qualities.P360.value
                else -> Qualities.Unknown.value
            }
            val byHeight = when {
                height >= 2160 -> Qualities.P2160.value
                height >= 1440 -> Qualities.P1440.value
                height >= 1080 -> Qualities.P1080.value
                height >= 720 -> Qualities.P720.value
                height >= 480 -> Qualities.P480.value
                height >= 360 -> Qualities.P360.value
                else -> Qualities.Unknown.value
            }
            return maxOf(byWidth, byHeight)
        }
        return when {
        text == null -> Qualities.Unknown.value
        text.contains("2160") -> Qualities.P2160.value
        text.contains("1440") -> Qualities.P1440.value
        text.contains("1080") -> Qualities.P1080.value
        text.contains("720") -> Qualities.P720.value
        text.contains("480") -> Qualities.P480.value
        text.contains("360") -> Qualities.P360.value
        else -> Qualities.Unknown.value
        }
    }

    // --- Pemutar icefile.web.id -------------------------------------------
    // Konfigurasi pemutar adalah JSON "var C={...}"; daftar sumber di
    // field _s ter-seal XOR keystream yang diturunkan dari guardSalt,
    // host, dan awalan path "/embed/". Token putar diminta ke embTokUrl
    // dengan bukti hashGuardRule atas challenge + host/path/framed/pk.

    private fun hashGuardRule(salt: String, value: String): String {
        val data = "$salt|$value"
        var h1 = 2166136261L
        var h2 = 2166136261L
        for (i in data.indices) {
            val c = data[i].code.toLong()
            h1 = ((h1 xor c) * 16777619L) and 0xFFFFFFFFL
            h2 = ((h2 xor (c + i + 1)) * 16777619L) and 0xFFFFFFFFL
        }
        return "%08x%08x".format(h1, h2)
    }

    private fun unsealSources(b64: String, salt: String, host: String): JSONObject? {
        return try {
            val raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            val ks = "$salt|${host.lowercase()}|/embed/|0"
            var s0 = 2166136261L
            var s1 = 0x9e3779b9L
            var s2 = 0x85ebca6bL
            var s3 = 0xc2b2ae35L
            val mask = 0xFFFFFFFFL
            for (ki in ks.indices) {
                val ch = ks[ki].code.toLong()
                s0 = ((s0 xor ch) * 16777619L) and mask
                s1 = ((s1 xor ((ch + ki + 1) and 0xFFFFL)) * 2246822519L) and mask
                s2 = (s2 xor ((s0 ushr 11) or ((s1 shl 21) and mask))) and mask
                s3 = ((s3 + s2 + ch + 1) * 3266489917L) and mask
            }
            if (s0 == 0L) s0 = 0x12345678L
            if (s1 == 0L) s1 = 0x9abcdef0L
            if (s2 == 0L) s2 = 0x0fedcba9L
            if (s3 == 0L) s3 = 0x87654321L
            for (bi in raw.indices) {
                var t = s3
                val x = s0
                s3 = s2; s2 = s1; s1 = x
                t = t xor ((t shl 11) and mask); t = t and mask; t = t xor (t ushr 8)
                s0 = (t xor x xor (x ushr 19)) and mask
                raw[bi] = (raw[bi].toInt() xor (s0 and 0xFFL).toInt()).toByte()
            }
            if (raw.size < 5) return null
            JSONObject(String(raw, 4, raw.size - 4, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    // Ambil objek JSON sesudah "var C=" dengan menyeimbangkan kurung kurawal.
    private fun extractPlayerConfig(html: String): JSONObject? {
        val marker = html.indexOf("var C={")
        if (marker < 0) return null
        val start = html.indexOf('{', marker)
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until html.length) {
            val c = html[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return try {
                                JSONObject(html.substring(start, i + 1))
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = try {
            fetchDocStable(data)
        } catch (e: Exception) {
            throw ErrorLoadingException("Halaman Juragan Film gagal dimuat: ${e.message}")
        }

        var found = false
        val counting: (ExtractorLink) -> Unit = { link ->
            found = true
            callback(link)
        }

        val embedUrls = doc.select("iframe[src], iframe[data-src]")
            .mapNotNull { fixUrlNull(it.attr("src").ifBlank { it.attr("data-src") }) }
            .filter { !it.contains("youtube.com") && !it.contains("youtu.be") }
            // Host pemutar dinormalisasi ke telanjang (icefile/acefile/*.web.id):
            // varian www. kadang membuat konfigurasi gagal dibuka dan token/stream 403.
            .map { normalizePlayerUrl(it) }
            .distinct()
        if (embedUrls.none { isIcefileLike(it) }) {
            // Direct MP4/HLS hanya cadangan generasi situs lama.
            // Bila pemutar icefile ada, tautan langsung di HTML
            // (iklan/trailer) tidak boleh menang: link-nya ketemu
            // tapi player menjawab HTTP buruk.
            // Direct MP4/HLS di halaman detail (generasi situs lama memakai
            // tautan langsung / scroll.web.id / halaman /file/?id=) diambil
            // apa adanya tanpa pemutar.
            if (emitDirectLinks(doc.html(), data, counting)) return true
            val filePages = Regex("""href="([^"]*(?:/file/\?id=|action=download)[^"]*)"""")
                .findAll(doc.html()).mapNotNull { fixUrlNull(it.groupValues[1].replace("&amp;", "&")) }
                .distinct().take(5)
            for (filePage in filePages) {
                val fileHtml = runCatching { fetchRespStable(filePage, headers).text }.getOrNull() ?: continue
                if (emitDirectLinks(fileHtml, filePage, counting)) return true
            }
        }
        if (embedUrls.isEmpty()) {
            throw ErrorLoadingException("Tidak ada pemutar di halaman Juragan Film ini.")
        }

        val ordered = embedUrls.sortedBy { if (isIcefileLike(it)) 0 else 1 }
        var lastError: String? = null
        for (embedUrl in ordered) {
            if (found) break
            runCatching {
                if (isIcefileLike(embedUrl)) {
                    // Jalur utama: buka konfigurasi pemutar langsung
                    // (unseal + token + probe range), tanpa WebView.
                    // Capture WebView hanya cadangan bila konfigurasi
                    // atau proteksi pemutar berubah format.
                    runCatching {
                        loadIcefile(embedUrl, data, subtitleCallback, counting)
                    }.onFailure { unsealError ->
                        lastError = unsealError.message
                        val (caught, _) = catchStream(embedUrl, data)
                        if (caught != null) {
                            runCatching { loadIcefileSubtitles(embedUrl, data, subtitleCallback) }
                            counting(caught)
                        } else {
                            throw unsealError
                        }
                    }
                } else {
                    loadExtractor(embedUrl, data, subtitleCallback, counting)
                }
            }.onFailure {
                lastError = it.message ?: it.javaClass.simpleName
            }
        }
        if (!found) {
            throw ErrorLoadingException(
                "Tautan putar Juragan Film gagal: ${lastError ?: "pemutar tidak menjawab"}. " +
                    "Coba lagi atau ganti jaringan."
            )
        }
        return true
    }


    // Tautan media langsung dari HTML (MP4/HLS/scroll.web.id), pola
    // generasi situs lama. .txt adalah playlist HLS tersamar.
    private suspend fun emitDirectLinks(
        html: String,
        refererPage: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val clean = html.replace("\\/", "/").replace("&amp;", "&")
        val urls = Regex(
            """https?://[^"'\\\s<>]+?(?:\.m3u8|\.mp4|\.txt)(?:\?[^"'\\\s<>]*)?""",
            RegexOption.IGNORE_CASE
        ).findAll(clean).map { it.value.replace(".txt", ".m3u8") }
            .filterNot { it.contains("youtube") || it.contains("vast") }
            .distinct().take(10).toList()
        var emitted = false
        for (url in urls) {
            val isHls = url.contains(".m3u8", ignoreCase = true)
            val mediaReferer = if (url.contains("scroll.web.id", true)) "$mainUrl/" else refererPage
            val quality = qualityOf(url)
            callback(
                newExtractorLink(
                    name,
                    if (quality == Qualities.Unknown.value) name else "$name ${quality}p",
                    url,
                    type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = quality
                    this.referer = mediaReferer
                    this.headers = mapOf(
                        "User-Agent" to userAgent,
                        "Referer" to mediaReferer,
                        "Origin" to runCatching { URI(mediaReferer).let { "${it.scheme}://${it.host}" } }.getOrDefault(mainUrl),
                        "Accept" to "*/*"
                    )
                }
            )
            emitted = true
        }
        return emitted
    }

    /**
     * Buka embed pemutar di WebView dan tangkap request stream asli
     * (MP4/HLS) beserta header yang dipakai WebView. Service worker
     * pemutar menulis ulang request media, jadi URL hasil tangkapan
     * inilah yang benar-benar bisa diputar player perangkat.
     */
    // Pair(link, timedOut): timedOut membedakan timeout capture dari
    // kegagalan lain agar host kedua tidak dicoba ulang.
    private suspend fun catchStream(embedUrl: String, refererPage: String): Pair<ExtractorLink?, Boolean> {
        val ctx = com.lagradost.cloudstream3.CommonActivity.activity ?: return null to false
        val found = CompletableDeferred<Pair<String, Map<String, String>>>()
        var webView: WebView? = null
        withContext(Dispatchers.Main) {
            webView = WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse? {
                        if (!request.method.equals("GET", ignoreCase = true)) return null
                        val url = request.url.toString()
                        val path = url.substringBefore('?').lowercase()
                        // Tolak audio/subtitle/segmen/config/gambar, endpoint
                        // API non-video (mis. /play-token), dan iklan: hanya
                        // stream video utuh yang ditangkap.
                        val rejected = listOf(
                            ".m4a", ".aac", ".vtt", ".srt", ".ts", ".json",
                            ".webp", ".jpg", ".jpeg", ".png", ".gif", ".svg",
                            ".js", ".css", ".wasm", ".ico"
                        ).any { path.endsWith(it) } ||
                            listOf(
                                "/play-token", "/renew", "/thumbnail", "/thumb",
                                "/poster", "/sprite", "/preview", "/audio/",
                                "/subtitle", "/vast", "/track", "/ping", "/beacon",
                                "/analytics", "/error", "/log", "/info", "/meta",
                                "/config", "/status", "/health",
                                "doubleclick", "googlesyndication", "adservice",
                                "adnxs", "adsystem"
                            ).any { path.contains(it) } ||
                            Regex("""(^|[/._-])(ads?|advert\w*|banner|promo|preroll)([/._-]|$)""")
                                .containsMatchIn(path)
                        val isMedia = !rejected && (
                            path.endsWith(".mp4") || path.endsWith(".m3u8") ||
                                (path.contains("/api/v1/media/") &&
                                    (path.contains("/original/") || path.contains("/encoded/")))
                            )
                        if (isMedia && !found.isCompleted) {
                            val hdrs = (request.requestHeaders ?: emptyMap())
                                .filterKeys {
                                    it.lowercase() !in setOf(
                                        "range", "accept-encoding", "connection",
                                        "host", "content-length", "content-type"
                                    )
                                }
                            found.complete(url to hdrs)
                        }
                        return null
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        view.evaluateJavascript(
                            "(function(){var t=setInterval(function(){" +
                                "var v=document.querySelector('video');" +
                                "if(v){v.muted=true;var p=v.play();if(p)p.catch(function(){});}" +
                                "var b=document.querySelector('#bigPlayBtn,.big-play,button[aria-label*=Play i]');" +
                                "if(b)b.click();" +
                                "},1500);setTimeout(function(){clearInterval(t);},20000);})();",
                            null
                        )
                    }
                }
                loadUrl(embedUrl, mapOf("Referer" to refererPage))
            }
        }
        val caught = withTimeoutOrNull(20_000L) { found.await() }
        withContext(Dispatchers.Main) {
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
        if (caught == null) return null to true
        val (rawStreamUrl, hdrs) = caught
        val streamPath = rawStreamUrl.substringBefore('?')
        val isHls = streamPath.lowercase().endsWith(".m3u8")
        // Server icefile menolak 403 bila /api/v1/media/... tidak membawa inline=1.
        val streamUrl = if (
            !isHls &&
            rawStreamUrl.contains("/api/v1/media/") &&
            !Regex("""[?&]inline=""").containsMatchIn(rawStreamUrl)
        ) {
            rawStreamUrl + (if (rawStreamUrl.contains("?")) "&" else "?") + "inline=1"
        } else {
            rawStreamUrl
        }
        val origin = runCatching { URI(embedUrl).let { "${it.scheme}://${it.host}" } }.getOrDefault(embedUrl)
        // Label kualitas dari path bila ada (mis. /720p/, _1080., 1280x544).
        val qualityToken = Regex(
            """(\d{3,4}\s*[x\u00d7]\s*\d{3,4}|(?:2160|1440|1080|720|480|360)p)""",
            RegexOption.IGNORE_CASE
        ).find(streamPath)?.groupValues?.get(1)
            ?: Regex("""[/._-](2160|1440|1080|720|480|360)(?:[/._-]|$)""")
                .find(streamPath)?.groupValues?.get(1)
        val quality = qualityOf(qualityToken)
        val label = if (quality == Qualities.Unknown.value) name else "$name ${quality}p"
        // Header default di bawah hdrs tangkapan: hdrs menang bila tidak kosong,
        // tetapi Referer/Origin/User-Agent/Accept:*/* selalu tersedia.
        val mergedHeaders = linkedMapOf(
            "Referer" to embedUrl,
            "Origin" to origin,
            "User-Agent" to userAgent,
            "Accept" to "*/*"
        )
        for ((key, value) in hdrs) {
            if (value.isBlank()) continue
            mergedHeaders.keys.firstOrNull { it.equals(key, ignoreCase = true) }
                ?.let { mergedHeaders.remove(it) }
            mergedHeaders[key] = value
        }
        if (mergedHeaders.entries.none { it.key.equals("Accept", ignoreCase = true) && it.value.isNotBlank() }) {
            mergedHeaders["Accept"] = "*/*"
        }
        return newExtractorLink(
            name,
            label,
            streamUrl,
            type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        ) {
            this.quality = quality
            this.referer = embedUrl
            this.headers = mergedHeaders
        } to false
    }

    // Subtitle saja dari config pemutar (untuk jalur capture sukses).
    private suspend fun loadIcefileSubtitles(
        embedUrl: String,
        refererPage: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ) {
        val uri = URI(embedUrl)
        val host = uri.host ?: return
        val origin = "${uri.scheme}://$host"
        val html = fetchRespStable(
            embedUrl,
            headers + ("Referer" to refererPage)
        ).text
        val config = extractPlayerConfig(html) ?: return
        emitConfigSubtitles(config, origin, subtitleCallback)
    }

    private suspend fun emitConfigSubtitles(
        config: JSONObject,
        origin: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ) {
        val subtitles = config.optJSONArray("subtitles") ?: return
        for (i in 0 until subtitles.length()) {
            val sub = subtitles.optJSONObject(i) ?: continue
            val subUrl = sub.optString("url").ifBlank { sub.optString("file") }
            if (subUrl.isBlank()) continue
            val label = sub.optString("label")
                .ifBlank { sub.optString("language") }
                .ifBlank { sub.optString("lang") }
                .ifBlank { "Subtitle" }
            subtitleCallback(
                newSubtitleFile(label, if (subUrl.startsWith("http")) subUrl else origin + subUrl)
            )
        }
    }

    private suspend fun loadIcefile(
        embedUrl: String,
        refererPage: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val uri = URI(embedUrl)
        val host = uri.host ?: throw ErrorLoadingException("Alamat pemutar tidak valid.")
        val origin = "${uri.scheme}://$host"
        // Request icefile juga lewat CloudflareKiller: sebelumnya hanya
        // dua request ini yang tanpa killer, jadi tantangan Cloudflare
        // ke host pemutar di jaringan perangkat mematikan semua judul
        // diam-diam walau katalog/detail terbuka.
        val embedResp = fetchRespStable(
            embedUrl,
            headers + ("Referer" to refererPage)
        )
        val html = embedResp.text
        if (embedResp.code !in 200..299 || !html.contains("var C=")) {
            throw ErrorLoadingException(
                "Pemutar Juragan Film tertahan (HTTP ${embedResp.code})."
            )
        }
        val config = extractPlayerConfig(html)
            ?: throw ErrorLoadingException("Konfigurasi pemutar tidak terbaca.")
        // Format baru icefile.web.id menaruh array "sources" polos langsung
        // di dalam var C={...} tanpa _s/embChal/embTokUrl. Format lama
        // memakai _s ter-seal XOR + playToken. Dukung keduanya.
        val directSources = config.optJSONArray("sources")
        val payload = if (directSources != null && directSources.length() > 0) {
            null
        } else {
            val sealed = config.optString("_s")
                .ifBlank { throw ErrorLoadingException("Sumber pemutar kosong.") }
            val salt = config.optString("guardSalt")
            unsealSources(sealed, salt, host)
                ?: throw ErrorLoadingException("Sumber pemutar gagal dibuka.")
        }
        val sources = directSources?.takeIf { it.length() > 0 }
            ?: payload?.optJSONArray("sources")
            ?: throw ErrorLoadingException("Daftar sumber pemutar kosong.")
        val pk = payload?.optString("pk").orEmpty()

        // Minta token putar; tanpa token stream menjawab 403.
        var playToken = ""
        val challenge = config.optString("embChal")
        val tokenPath = config.optString("embTokUrl")
        if (challenge.isNotBlank() && tokenPath.isNotBlank() && pk.isNotBlank()) {
            val path = uri.path.trimEnd('/').lowercase()
            val proof = hashGuardRule(challenge, "emb:${host.lowercase()}:$path:1:$pk")
            val body = JSONObject()
                .put("challenge", challenge)
                .put("proof", proof)
                .put("host", host.lowercase())
                .put("path", path)
                .put("framed", 1)
                .toString()
            // Permintaan token harus tampak seperti fetch same-origin dari
            // halaman pemutar (Origin + Accept: */* + Sec-Fetch-*); tanpa itu
            // server menjawab 403 dan stream tanpa token ikut 403.
            val tokenHeaders = headers + mapOf(
                "Referer" to embedUrl,
                "Origin" to origin,
                "Accept" to "*/*",
                "Content-Type" to "application/json",
                "X-Requested-With" to "fetch",
                "Sec-Fetch-Site" to "same-origin",
                "Sec-Fetch-Mode" to "cors",
                "Sec-Fetch-Dest" to "empty"
            )
            val tokenResp = runCatching {
                app.post(
                    origin + tokenPath,
                    headers = tokenHeaders,
                    json = JsonAsString(body),
                    timeout = 20L
                )
            }.getOrNull() ?: runCatching {
                app.post(
                    origin + tokenPath,
                    headers = tokenHeaders,
                    json = JsonAsString(body),
                    interceptor = cfKiller,
                    timeout = 30L
                )
            }.getOrNull()
            if (tokenResp != null) {
                if (tokenResp.code !in 200..299) {
                    throw ErrorLoadingException(
                        "Token putar ditolak pemutar (HTTP ${tokenResp.code})."
                    )
                }
                playToken = runCatching {
                    JSONObject(tokenResp.text).optJSONObject("data")
                        ?.optString("playToken").orEmpty()
                }.getOrDefault("")
            }
        }

        // Subtitle lunak bila pemutar menyediakannya (umumnya hardsub).
        emitConfigSubtitles(config, origin, subtitleCallback)

        if (challenge.isNotBlank() && playToken.isBlank()) {
            // Stream tanpa token menjawab 403; jangan kirim link mati.
            throw ErrorLoadingException("Token putar pemutar kosong.")
        }
        val parsed = mutableListOf<Triple<Int, Boolean, ExtractorLink>>()
        for (i in 0 until sources.length()) {
            val source = sources.optJSONObject(i) ?: continue
            val kind = source.optString("kind")
            if (kind == "audio") continue
            val rawUrl = source.optString("url")
            if (rawUrl.isBlank()) continue
            val label = source.optString("label").ifBlank { kind }
            val isHls = kind == "hls" || rawUrl.contains(".m3u8")
            var streamUrl = if (rawUrl.startsWith("http")) rawUrl else origin + rawUrl
            val params = mutableListOf<String>()
            if (!isHls && streamUrl.contains("/api/v1/media/")) params.add("inline=1")
            if (playToken.isNotBlank()) params.add("playToken=" + URLEncoder.encode(playToken, "UTF-8"))
            if (params.isNotEmpty()) {
                streamUrl += (if (streamUrl.contains("?")) "&" else "?") + params.joinToString("&")
            }
            val quality = qualityOf(label + " " + source.optString("res"))
            parsed.add(
                Triple(
                    quality,
                    kind == "original" || source.optBoolean("isOriginal"),
                    newExtractorLink(
                        name,
                        "$name $label",
                        streamUrl,
                        type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        this.quality = quality
                        this.referer = embedUrl
                        // Server menolak UA okhttp, header tanpa Accept: */*,
                        // dan Referer host www; player wajib menerima UA browser,
                        // Accept: */*, Origin, dan Referer embed telanjang persis.
                        this.headers = mapOf(
                            "Referer" to embedUrl,
                            "Origin" to origin,
                            "User-Agent" to userAgent,
                            "Accept" to "*/*"
                        )
                    }
                )
            )
        }
        // 720p dulu: berkas 1080p/original 1 GB+ membuat player
        // loading terus di jaringan perangkat, padahal 720p
        // (sekitar 1,25 Mbps) langsung jalan. Urutan sesudahnya
        // 1080p encoded, 360p, terakhir original.
        fun rank(q: Int, original: Boolean): Int = when {
            original -> 4
            q == Qualities.P720.value -> 0
            q == Qualities.P1080.value -> 1
            q == Qualities.P360.value -> 2
            q == Qualities.P480.value -> 3
            else -> 5
        }
        // Kirim SEMUA kualitas video valid yang lolos verifikasi range
        // (720p di urutan pertama agar default lancar, lalu 1080p,
        // 360p, 480p, dan Original bila tersedia).
        val candidates = parsed
            .sortedWith(
                compareBy<Triple<Int, Boolean, ExtractorLink>> { rank(it.first, it.second) }
            )
            .distinctBy { it.third.url.substringBefore("?") }
        if (candidates.isEmpty()) {
            throw ErrorLoadingException("Sumber video pemutar kosong.")
        }
        var lastProbeCode = 0
        val probeResults = coroutineScope {
            candidates.map { candidate ->
                async {
                    val probe = runCatching {
                        app.get(
                            candidate.third.url,
                            headers = candidate.third.headers + ("Range" to "bytes=0-1023"),
                            timeout = 10L
                        )
                    }.getOrNull()
                    val code = probe?.code ?: 0
                    val ct = probe?.headers?.get("Content-Type").orEmpty().lowercase()
                    val ok = probe != null && code in listOf(200, 206) &&
                        !ct.contains("json") && !ct.contains("html")
                    Triple(candidate.third, code, ok)
                }
            }.awaitAll()
        }
        val verifiedLinks = mutableListOf<ExtractorLink>()
        for ((link, code, ok) in probeResults) {
            lastProbeCode = code
            if (ok) verifiedLinks.add(link)
        }
        if (verifiedLinks.isEmpty()) {
            throw ErrorLoadingException(
                "Stream pemutar menolak header player (HTTP $lastProbeCode)."
            )
        }
        verifiedLinks.forEach { callback(it) }
    }
}
