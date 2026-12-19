package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.delay
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

// Pahe.ink memakai tema TieLabs + plugin IMDbWP untuk metadata (rating, genre, tahun).
// Halaman tidak di-render via JS, jadi cukup HTML scraping biasa.
//
// Semua link unduhan Pahe berada di balik shortener + captcha, jadi
// tidak ada jalur putar/unduh yang bisa diambil dari sini. Plugin ini katalog saja:
// jelajah, cari, dan metadata detail; loadLinks selalu false.
class Pahe : MainAPI() {
    override var mainUrl = "https://pahe.ink"
    override var name = "Pahe"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val ua = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.5",
        "Referer" to "https://pahe.ink/"
    )

    override val mainPage = mainPageOf(
        "$mainUrl" to "Film & Series Terbaru"
    )

    // Koneksi ke Pahe kadang putus di tengah (error HTTP/2); coba
    // sekali lagi sebelum menyerah, dengan timeout yang wajar.
    private suspend fun fetchDoc(url: String): Document {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                return app.get(url, headers = ua, timeout = 20L).document
            } catch (e: Exception) {
                lastError = e
                if (attempt == 0) delay(600)
            }
        }
        throw lastError ?: ErrorLoadingException("Gagal memuat halaman Pahe")
    }

    private fun cleanPoster(url: String?): String? =
        url?.replace(
            Regex("""-\d+x\d+(?=\.(?:jpg|jpeg|png|webp))""", RegexOption.IGNORE_CASE),
            ""
        )

    private fun normalizeTitle(text: String): String = text
        .lowercase()
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
        .replace(Regex("""\s+"""), " ")

    // Series hanya bila ada penanda musim/episode bernomor. Kata
    // "Complete"/"Season"/"Episode" polos bisa bagian judul film
    // ("A Complete Unknown", "Season of the Witch").
    private fun isSeriesTitle(rawTitle: String): Boolean =
        Regex(
            """\b(?:Season|Episode)\s*#?\s*\d|\bS\d{1,2}E\d{1,3}\b|\b\d{1,3}\s+Eps\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(rawTitle)

    private fun seasonOf(rawTitle: String): Int? =
        Regex("""\bSeason\s*(\d+)""", RegexOption.IGNORE_CASE)
            .find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""\bS(\d{1,2})E\d{1,3}\b""", RegexOption.IGNORE_CASE)
                .find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()

    // -------------------------------------------------------------------------
    // List parsing
    // -------------------------------------------------------------------------

    // Pasangan respons + kunci dedupe (judul ternormalisasi + tahun +
    // tipe) agar varian kualitas rilisan yang sama tidak tampil dobel.
    private fun parseListItem(el: Element): Pair<SearchResponse, String>? {
        val a = el.selectFirst("h2.post-box-title a[href], h2 a[href], h3 a[href]")
            ?: return null
        val href = a.attr("href").ifBlank { null } ?: return null
        val rawTitle = a.text().trim().ifBlank { null } ?: return null
        val poster = cleanPoster(
            el.selectFirst("img.wp-post-image, img")
                ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
                ?.ifBlank { null }
        )

        val isSeries = isSeriesTitle(rawTitle)

        // Tahun dari judul: utamakan "(2024)", cadangan tahun polos tepat
        // sebelum token kualitas ("Judul 2024 1080p ...").
        val parenYear = Regex("""\(((?:19|20)\d{2})\)""").find(rawTitle)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
        val bareYear = if (parenYear == null) {
            Regex(
                """\b((?:19|20)\d{2})\b(?=\s+(?:480p|720p|1080p|2160p|4K|BluRay|WEB))""",
                RegexOption.IGNORE_CASE
            ).find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
        } else null
        val year = parenYear ?: bareYear

        var title = cleanTitle(rawTitle).ifBlank { rawTitle }
        // Tahun polos yang tertinggal di ujung judul bersih ikut dibuang.
        if (bareYear != null && title.endsWith(bareYear.toString())) {
            title = title.removeSuffix(bareYear.toString()).trim(' ', '-', '\u2013', '\u2014')
                .ifBlank { title }
        }

        // Nomor musim ikut kunci: musim berbeda dari judul yang sama
        // (mis. Tulsa King Season 1-4) bukan duplikat satu kartu.
        val dedupeKey = "${normalizeTitle(title)}|${year ?: 0}|" +
            "${if (isSeries) "tv" else "movie"}|s${seasonOf(rawTitle) ?: 0}"
        val response = if (isSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        }
        return response to dedupeKey
    }

    private fun listNodes(doc: org.jsoup.nodes.Document): List<Element> {
        val timelinePosts = doc.select("ul.timeline li.timeline-post, li.timeline-post")
        if (timelinePosts.isNotEmpty()) return timelinePosts

        val scopes = doc.select("section.recent-blog .cat-box-content, div.post-listing .post-inner")
        val nodes = if (scopes.isNotEmpty()) {
            scopes.flatMap { it.select("article.item-list, li.timeline-post") }
        } else {
            emptyList()
        }
        return if (nodes.isNotEmpty()) nodes else doc.select("article.item-list, li.timeline-post")
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val targetUrl = if (page <= 1) "$mainUrl/" else "$mainUrl/page/$page/"
        val doc = fetchDoc(targetUrl)
        val home = listNodes(doc).mapNotNull { parseListItem(it) }
            .distinctBy { it.second }
            .map { it.first }
        return newHomePageResponse(request.name, home, hasNext = home.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = fetchDoc("$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}")
        return listNodes(doc).mapNotNull { parseListItem(it) }
            .distinctBy { it.second }
            .map { it.first }
    }

    // -------------------------------------------------------------------------
    // Detail
    // -------------------------------------------------------------------------

    private fun cleanTitle(text: String): String = text
        .replace(
            Regex(
                "\\b(480p|720p|1080p|2160p|4K|BluRay|WEB[- ]?DL|WEB[- ]?HD|WEBRip|HDTV|HDRip|x264|x265|HEVC)\\b.*",
                RegexOption.IGNORE_CASE
            ),
            ""
        )
        // "Judul Season 2" -> "Judul" (musimnya dibaca terpisah untuk episode).
        // "Season" tanpa angka bagian judul, tidak dipotong.
        .replace(Regex("\\bSeason\\s*\\d+\\b.*", RegexOption.IGNORE_CASE), "")
        // Tahun dalam kurung di ujung: "Judul (2024)" -> "Judul".
        .replace(Regex("\\s*\\((?:19|20)\\d{2}\\)\\s*$"), "")
        // "Complete" hanya penanda rilis bila di ujung judul bersih
        // ("Judul Complete"); di tengah judul ia bagian judul film
        // ("A Complete Unknown") dan tidak boleh memotong judul.
        .replace(Regex("\\s+Complete\\s*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s{2,}"), " ")
        .trim(' ', '-', '\u2013', '\u2014')

    override suspend fun load(url: String): LoadResponse {
        val doc = fetchDoc(url)

        // Judul utama halaman adalah h1.post-title. Judul IMDbWP bisa
        // berupa judul episode ("Episode #4.1"), jadi ia hanya cadangan
        // dan pola episode seperti itu selalu ditolak.
        val episodeTitlePattern = Regex("""^Episode\s*#""", RegexOption.IGNORE_CASE)
        val rawTitle = listOf(
            doc.selectFirst("h1.post-title")?.text(),
            doc.selectFirst("h1.entry-title")?.text(),
            doc.selectFirst(".imdbwp__title")?.text(),
            doc.selectFirst("h1")?.text()
        ).firstNotNullOfOrNull { candidate ->
            candidate?.trim()?.takeIf {
                it.isNotBlank() && !episodeTitlePattern.containsMatchIn(it)
            }
        } ?: throw ErrorLoadingException("Title not found")

        val title = cleanTitle(rawTitle).ifBlank { rawTitle }

        // Metadata dari plugin IMDbWP
        val headerText = doc.selectFirst("div.imdbwp__header")?.text().orEmpty()
        // Tahun rilis adalah (yyyy) dalam kurung; tahun pertama di
        // header bisa bagian judul itu sendiri ("1917" rilis 2019).
        val releaseYear = Regex("""\(((?:19|20)\d{2})\)""").find(headerText)
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""\(((?:19|20)\d{2})\)""").find(rawTitle)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
        val rating = doc.selectFirst("span.imdbwp__star")?.text()?.trim()
            ?.replace(",", ".")?.toDoubleOrNull()

        val genreList = doc.selectFirst("div.imdbwp__meta")?.select("span")
            ?.getOrNull(1)?.text()
            ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
            ?: doc.select("a[rel=category tag]").map { it.text().trim() }.filter { it.isNotBlank() }

        val synopsis = doc.selectFirst("div.imdbwp__teaser")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("div.entry > p")?.text()?.trim()

        val poster = cleanPoster(
            doc.selectFirst("img.imdbwp__img")?.attr("src")?.ifBlank { null }
                ?: doc.selectFirst("div.entry img, img.wp-post-image, img")
                    ?.let { it.attr("src").ifBlank { it.attr("data-src") } }?.ifBlank { null }
        )

        // Durasi: span pertama imdbwp__meta, bentuk "166 min" (genre span kedua).
        val durationText = doc.selectFirst("div.imdbwp__meta")?.select("span")
            ?.getOrNull(0)?.text()?.trim().orEmpty()
        val duration = Regex("""(\d+)\s*(?:min|menit)\b""", RegexOption.IGNORE_CASE)
            .find(durationText)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""(\d+)\s*h(?:\s*(\d+)\s*m)?""", RegexOption.IGNORE_CASE)
                .find(durationText)?.let { m ->
                    val hours = m.groupValues.getOrNull(1)?.toIntOrNull() ?: 0
                    val mins = m.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
                    (hours * 60 + mins).takeIf { it > 0 }
                }

        // Sutradara + pemeran dari imdbwp__footer ("Director: X | Stars: A, B").
        // Bentuk persisnya bisa beda, jadi parsing label dibuat defensif dan
        // nama yang tidak masuk akal dibuang.
        val footer = doc.selectFirst("div.imdbwp__footer, .imdbwp__footer")
        val footerText = footer?.text().orEmpty()
        fun labeledNames(vararg labels: String): List<String> {
            for (label in labels) {
                val match = Regex("""(?i)\b$label\s*:\s*([^|•]+)""").find(footerText) ?: continue
                val segment = match.groupValues[1].replace(
                    Regex("""(?i)\b(Directors?|Sutradara|Creators?|Stars?|Cast|Pemeran|Actors?|Writers?|Penulis)\s*:.*$"""),
                    ""
                )
                val names = segment.split(",")
                    .map { it.trim().trim('.') }
                    .filter { it.length in 2..50 && it.any { ch -> ch.isLetter() } }
                if (names.isNotEmpty()) return names
            }
            return emptyList()
        }
        val directors = labeledNames("Directors?", "Sutradara", "Creators?")
        var cast = labeledNames("Stars?", "Cast", "Pemeran", "Actors?")
        if (cast.isEmpty() && directors.isEmpty() && footer != null) {
            cast = footer.select("a").map { it.text().trim() }
                .filter { it.length in 2..50 && it.any { ch -> ch.isLetter() } }
                .distinct()
        }
        // Pemeran dulu, sutradara terakhir dengan peran Sutradara,
        // agar tidak tampil sebagai cast terdepan.
        val actorsData = (
            cast.filterNot { it in directors }
                .map { ActorData(actor = Actor(it, null)) } +
                directors.map { ActorData(actor = Actor(it, null), roleString = "Sutradara") }
            ).distinctBy { it.actor.name }.take(25)

        // Trailer YouTube embed bila ada di halaman.
        val trailer = doc.select("iframe[src], a[href]")
            .firstNotNullOfOrNull { el ->
                val src = el.attr("src").ifBlank { el.attr("href") }
                val videoId = Regex("""youtube(?:-nocookie)?\.com/(?:embed/|watch\?v=)([\w-]{6,})""")
                    .find(src)?.groupValues?.getOrNull(1)
                    ?: Regex("""youtu\.be/([\w-]{6,})""").find(src)?.groupValues?.getOrNull(1)
                videoId?.let { "https://www.youtube.com/watch?v=$it" }
            }

        val isSeries = isSeriesTitle(rawTitle)

        // Musim dari judul ("... Season 2 ..."), default musim 1.
        val seasonNo = seasonOf(rawTitle) ?: 1

        val blocks = doc.select("div.box-inner-block")
        val episodes = mutableListOf<Episode>()

        // Episode hanya dari awal blok unduhan: "Episode 5 ..." di awal
        // teks. Sebutan bebas di tengah teks (sinopsis, "Per Episode
        // 700 MB") bukan daftar episode dan tidak boleh jadi episode.
        val epStartRegex = Regex(
            """^\s*Episode\s+(\d+)\b(?!\s*(?:MB|GB)\b)""",
            RegexOption.IGNORE_CASE
        )
        val epRangeRegex = Regex(
            """^\s*Episode\s+(\d+)\s*[-\u2013]\s*(\d+)\b(?!\s*(?:MB|GB)\b)""",
            RegexOption.IGNORE_CASE
        )
        val batchRegex = Regex("""\b(\d{1,3})\s+Eps\b""", RegexOption.IGNORE_CASE)
        fun addEpisode(epNum: Int, season: Int) {
            if (epNum !in 1..500) return
            // Data beda per (musim, episode) supaya tiap episode
            // tercatat sebagai entri sendiri, bukan URL yang sama semua.
            episodes.add(
                newEpisode("$url#s=$season&ep=$epNum") {
                    this.name = "Episode $epNum"
                    this.season = season
                    this.episode = epNum
                }
            )
        }
        // Halaman multi-musim: musim dibaca per blok unduhan
        // ("Season 2 Episode 1 ...", "S02E01", atau blok judul musim
        // yang berlaku untuk blok-blok sesudahnya), bukan hanya dari
        // judul halaman.
        var currentSeason = seasonNo
        blocks.forEach { block ->
            val blockText = block.text()
            seasonOf(blockText)?.let { currentSeason = it }
            val sxe = Regex("""^\s*S(\d{1,2})E(\d{1,3})\b""", RegexOption.IGNORE_CASE)
                .find(blockText)
            if (sxe != null) {
                sxe.groupValues[1].toIntOrNull()?.let { currentSeason = it }
            }
            // Awalan "Season N" dibuang agar pola episode di awal
            // blok tetap cocok.
            val epText = blockText.replace(
                Regex("""^\s*Season\s*\d+\s*[-\u2013:]?\s*""", RegexOption.IGNORE_CASE),
                ""
            )
            val range = epRangeRegex.find(epText)
            val single = if (range == null) epStartRegex.find(epText) else null
            when {
                range != null -> {
                    val from = range.groupValues[1].toIntOrNull()
                    val to = range.groupValues[2].toIntOrNull()
                    if (from != null && to != null && to >= from && to - from <= 200) {
                        for (ep in from..to) addEpisode(ep, currentSeason)
                    }
                }
                single != null -> {
                    single.groupValues[1].toIntOrNull()?.let { addEpisode(it, currentSeason) }
                }
                sxe != null -> {
                    sxe.groupValues[2].toIntOrNull()?.let { addEpisode(it, currentSeason) }
                }
                else -> {
                    // Batch lengkap "16 Eps" tanpa rincian per episode:
                    // buat placeholder episode 1..N.
                    val batch = batchRegex.find(epText)
                        ?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (batch != null && batch in 2..200) {
                        for (ep in 1..batch) addEpisode(ep, currentSeason)
                    }
                }
            }
        }
        val sortedEpisodes = episodes
            .distinctBy { "${it.season ?: seasonNo}|${it.episode ?: it.data}" }
            .sortedWith(
                compareBy({ it.season ?: seasonNo }, { it.episode ?: Int.MAX_VALUE })
            )

        if (sortedEpisodes.isNotEmpty() || isSeries) {
            val response = newTvSeriesLoadResponse(title, url, TvType.TvSeries, sortedEpisodes) {
                this.posterUrl = poster
                this.plot = synopsis
                this.tags = genreList
                this.year = releaseYear
                this.score = Score.from10(rating)
                this.duration = duration
                if (actorsData.isNotEmpty()) this.actors = actorsData
                addTrailer(trailer)
            }
            TmdbHelper.enrich(response, isMovie = false)
            return response
        }

        val response = newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = synopsis
            this.tags = genreList
            this.year = releaseYear
            this.score = Score.from10(rating)
            this.duration = duration
            if (actorsData.isNotEmpty()) this.actors = actorsData
            addTrailer(trailer)
        }
        TmdbHelper.enrich(response, isMovie = true)
        return response
    }

    // -------------------------------------------------------------------------
    // Links: katalog saja. Semua link unduhan Pahe berada di balik
    // shortener + captcha, jadi tidak ada yang bisa diputar/diunduh dari
    // sini. Mengembalikan false apa adanya.
    // -------------------------------------------------------------------------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        throw ErrorLoadingException(
            "Pahe hanya menyediakan link unduhan file host di balik shortener + captcha per link, bukan streaming. Plugin ini katalog saja; putar judul yang sama dari plugin lain."
        )
    }
}
