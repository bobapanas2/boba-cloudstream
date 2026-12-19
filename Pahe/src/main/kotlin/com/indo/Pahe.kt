package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.ExtractorLink
import org.jsoup.nodes.Element
import java.net.URLEncoder

// Pahe.ink memakai tema TieLabs + plugin IMDbWP untuk metadata (rating, genre, tahun).
// Halaman tidak di-render via JS, jadi cukup HTML scraping biasa.
//
// Jujur soal putar/unduh: semua link unduhan Pahe berada di balik shortener
// + captcha, jadi tidak ada jalur putar/unduh yang bisa diambil dari sini
// (resolver captcha sengaja TIDAK dibangun). Plugin ini katalog saja:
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

    // -------------------------------------------------------------------------
    // List parsing
    // -------------------------------------------------------------------------

    private fun parseListItem(el: Element): SearchResponse? {
        val a = el.selectFirst("h2.post-box-title a[href], h2 a[href], h3 a[href]")
            ?: return null
        val href = a.attr("href").ifBlank { null } ?: return null
        val rawTitle = a.text().trim().ifBlank { null } ?: return null
        val poster = el.selectFirst("img.wp-post-image, img")
            ?.let { it.attr("src").ifBlank { it.attr("data-src") } }
            ?.ifBlank { null }

        val isSeries = rawTitle.contains("Season", true) ||
            rawTitle.contains("Episode", true) ||
            rawTitle.contains("Complete", true)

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

        return if (isSeries) {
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
        val doc = app.get(targetUrl, headers = ua).document
        val home = listNodes(doc).mapNotNull { parseListItem(it) }.distinctBy { it.url }
        return newHomePageResponse(request.name, home)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}", headers = ua).document
        return listNodes(doc).mapNotNull { parseListItem(it) }.distinctBy { it.url }
    }

    // -------------------------------------------------------------------------
    // Detail
    // -------------------------------------------------------------------------

    private fun cleanTitle(text: String): String = text
        .replace(
            Regex(
                "\\b(480p|720p|1080p|2160p|4K|BluRay|WEB[- ]?DL|WEB[- ]?HD|WEBRip|HDTV|HDRip|x264|x265|HEVC|Complete)\\b.*",
                RegexOption.IGNORE_CASE
            ),
            ""
        )
        // "Judul Season 2" -> "Judul" (musimnya dibaca terpisah untuk episode).
        .replace(Regex("\\bSeason\\s*\\d+\\b.*", RegexOption.IGNORE_CASE), "")
        // Tahun dalam kurung di ujung: "Judul (2024)" -> "Judul".
        .replace(Regex("\\s*\\((?:19|20)\\d{2}\\)\\s*$"), "")
        .replace(Regex("\\s{2,}"), " ")
        .trim(' ', '-', '\u2013', '\u2014')

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, headers = ua).document

        val rawTitle = doc.selectFirst(".imdbwp__title")?.text()?.trim()
            ?: doc.selectFirst("h1.post-title")?.text()?.trim()
            ?: doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: throw ErrorLoadingException("Title not found")

        val title = cleanTitle(rawTitle).ifBlank { rawTitle }

        // Metadata dari plugin IMDbWP
        val headerText = doc.selectFirst("div.imdbwp__header")?.text().orEmpty()
        val releaseYear = Regex("(?:19|20)\\d{2}").find(headerText)?.value?.toIntOrNull()
        val rating = doc.selectFirst("span.imdbwp__star")?.text()?.trim()
            ?.replace(",", ".")?.toDoubleOrNull()

        val genreList = doc.selectFirst("div.imdbwp__meta")?.select("span")
            ?.getOrNull(1)?.text()
            ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
            ?: doc.select("a[rel=category tag]").map { it.text().trim() }.filter { it.isNotBlank() }

        val synopsis = doc.selectFirst("div.imdbwp__teaser")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("div.entry > p")?.text()?.trim()

        val poster = doc.selectFirst("img.imdbwp__img")?.attr("src")?.ifBlank { null }
            ?: doc.selectFirst("div.entry img, img.wp-post-image, img")
                ?.let { it.attr("src").ifBlank { it.attr("data-src") } }?.ifBlank { null }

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
                    Regex("""(?i)\b(Directors?|Sutradara|Stars?|Cast|Pemeran|Writers?|Penulis)\s*:.*$"""),
                    ""
                )
                val names = segment.split(",")
                    .map { it.trim().trim('.') }
                    .filter { it.length in 2..50 && it.any { ch -> ch.isLetter() } }
                if (names.isNotEmpty()) return names
            }
            return emptyList()
        }
        val directors = labeledNames("Directors?", "Sutradara")
        var cast = labeledNames("Stars?", "Cast", "Pemeran")
        if (cast.isEmpty() && directors.isEmpty() && footer != null) {
            cast = footer.select("a").map { it.text().trim() }
                .filter { it.length in 2..50 && it.any { ch -> ch.isLetter() } }
                .distinct()
        }
        val actorsData = (
            directors.map { ActorData(actor = Actor(it, null), roleString = "Sutradara") } +
                cast.filterNot { it in directors }
                    .map { ActorData(actor = Actor(it, null)) }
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

        val isSeries = rawTitle.contains("Season", true) ||
            rawTitle.contains("Episode", true) ||
            rawTitle.contains("Complete", true)

        // Musim dari judul ("... Season 2 ..."), default musim 1.
        val seasonNo = Regex("""Season\s*(\d+)""", RegexOption.IGNORE_CASE)
            .find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1

        val blocks = doc.select("div.box-inner-block")
        val episodes = mutableListOf<Episode>()

        blocks.forEach { block ->
            val blockText = block.text()
            val epMatch = Regex("""(?:Episode|Ep)\s*(\d+)""", RegexOption.IGNORE_CASE).find(blockText)
            if (epMatch != null) {
                val epNum = epMatch.groupValues[1].toIntOrNull()
                // Data beda per episode (url#ep=N) supaya tiap episode
                // tercatat sebagai entri sendiri, bukan URL yang sama semua.
                episodes.add(
                    newEpisode("$url#ep=${epNum ?: episodes.size + 1}") {
                        this.name = "Episode ${epNum ?: ""}".trim()
                        this.season = seasonNo
                        this.episode = epNum
                    }
                )
            }
        }
        val sortedEpisodes = episodes
            .distinctBy { it.episode ?: it.data }
            .sortedBy { it.episode ?: Int.MAX_VALUE }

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
    // sini dan resolver captcha sengaja tidak dibangun. Jujur false,
    // bukan pura-pura berhasil tanpa link.
    // -------------------------------------------------------------------------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = false
}
