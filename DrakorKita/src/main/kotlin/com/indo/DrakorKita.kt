package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder

// DrakorKita (drakor.kita.mobi) — drama Korea subtitle Indonesia.
// Katalog HTML biasa (/all?q=, /all?media_type=, kartu a.poster),
// halaman detail memuat variabel global ter-encode (c, t, c_api_host,
// initEpisodeList) yang menunjuk API api.nonton.bid/c_api:
//   episode_mob.php -> daftar episode
//   server_mob.php  -> daftar server (loc/P2P/Hydrax/SB/Filemoon)
//   video.php       -> HLS langsung (wajib header X-Hls-Key)
//   video_<server>.php -> URL embed untuk extractor bawaan
// Semua alur di atas dibuktikan langsung 19 Des 2026 (Crash S2 E1:
// episode -> server -> playlist HLS 480/720/1080p menjawab 200
// dengan X-Hls-Key, 404 tanpa header itu).
class DrakorKita : MainAPI() {
    override var mainUrl = "https://drakor.kita.mobi"
    override var name = "DrakorKita"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries, TvType.Movie)

    private val headers
        get() = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml",
            "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8",
            "Referer" to "$mainUrl/"
        )

    private val desktopHeaders
        get() = headers + mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"
        )

    /**
     * Catalog fetch with one retry under a desktop user agent. The
     * catalog sometimes answers empty/challenge pages to some networks;
     * a plain retry with fuller browser headers is all the plugin can
     * do about that from here.
     */
    private suspend fun fetchCatalog(url: String): org.jsoup.nodes.Document {
        val first = runCatching { app.get(url, headers = headers, timeout = 20L).document }
            .getOrNull()
        if (first != null && first.selectFirst("a.poster[href*=/detail/]") != null) {
            return first
        }
        val second = runCatching {
            app.get(url, headers = desktopHeaders, timeout = 20L).document
        }.getOrNull()
        if (second != null && second.selectFirst("a.poster[href*=/detail/]") != null) {
            return second
        }
        // Situs menjawab tapi tanpa kartu katalog: biasanya halaman
        // challenge/blokir wilayah untuk jaringan ini. Beri pesan
        // jelas, bukan baris beranda kosong menggantung.
        val answered = second ?: first
        if (answered != null) {
            val bodyText = answered.body()?.text()?.lowercase().orEmpty()
            val challenged = listOf(
                "cloudflare", "checking your browser", "just a moment",
                "attention required", "access denied", "blocked"
            ).any { it in bodyText }
            throw ErrorLoadingException(
                if (challenged) {
                    "DrakorKita menolak jaringan ini (verifikasi/blokir wilayah). " +
                        "Coba jaringan lain."
                } else {
                    "Katalog DrakorKita kosong dari situs untuk jaringan ini. " +
                        "Coba lagi sebentar lagi atau ganti jaringan."
                }
            )
        }
        throw ErrorLoadingException(
            "Katalog DrakorKita tidak menjawab, coba lagi sebentar lagi"
        )
    }

    override val mainPage = mainPageOf(
        "$mainUrl/all?media_type=tv" to "Series Terbaru",
        "$mainUrl/all?status=returning%20series" to "Ongoing",
        "$mainUrl/all?status=ended" to "Complete / Ended",
        "$mainUrl/all?media_type=movie" to "Movie Terbaru",
        "$mainUrl/all?country=South%20Korea" to "Drama Korea"
    )

    private fun pageUrl(base: String, page: Int): String {
        if (page <= 1) return base
        return base + (if (base.contains("?")) "&" else "?") + "page=$page"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = fetchCatalog(pageUrl(request.data, page))
        val isMovieSection = request.data.contains("media_type=movie")
        val items = doc.select("a.poster[href*=/detail/]")
            .mapNotNull { toSearchResponse(it, isMovieSection) }
            .distinctBy { it.url }
        if (items.isEmpty() && page <= 1) {
            throw ErrorLoadingException(
                "Katalog DrakorKita kosong dari situs. Coba lagi sebentar lagi."
            )
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val doc = fetchCatalog("$mainUrl/all?q=$q")
        return doc.select("a.poster[href*=/detail/]")
            .mapNotNull { toSearchResponse(it, isMovie = false) }
            .distinctBy { it.url }
    }

    // Judul kartu: "Streaming Drama Korea Crash 2 (2026) Subtitle Indonesia"
    // atau teks .titit "Crash 2 (2026)" + kualitas di span kecil.
    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("""(?i)^streaming\s+(drama korea\s+)?"""), "")
        .replace(Regex("""(?i)\s+subtitle indonesia.*$"""), "")
        .replace(Regex("""\s*\(\d{4}\)\s*$"""), "")
        .trim()

    private fun toSearchResponse(element: Element, isMovie: Boolean): SearchResponse? {
        val href = fixUrlNull(element.attr("href")) ?: return null
        if (!href.contains("/detail/")) return null
        val rawTitle = element.attr("title").trim().ifBlank { null }
            ?: element.selectFirst(".titit")?.ownText()?.trim()?.ifBlank { null }
            ?: element.selectFirst("img")?.attr("alt")?.trim()
            ?: return null
        val year = Regex("""\((\d{4})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""-(\d{4})-[a-z0-9]+/?$""").find(href)?.groupValues?.get(1)?.toIntOrNull()
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) return null
        // img.poster is the artwork; the first img on the card is the
        // subtitle flag inside span.sub.
        val posterImg = element.selectFirst("img.poster")
            ?: element.select("img").firstOrNull { img ->
                img.parents().none { it.hasClass("sub") } &&
                    !img.attr("src").contains("flag", ignoreCase = true) &&
                    !img.className().contains("flag", ignoreCase = true)
            }
        val poster = posterImg?.let { img ->
            fixUrlNull(img.attr("data-src").ifBlank { img.attr("src") })
        }
        // Card type/rating when the card carries them; the section
        // guess is only a fallback (search cards were all series).
        // Tipe ada di class span (class="type TV"/"type Movie"),
        // teksnya durasi; baca class dulu, teks hanya cadangan.
        val typeEl = element.selectFirst("span.type, .type")
        val typeText = (typeEl?.className().orEmpty() + " " + typeEl?.text().orEmpty()).trim()
        val cardIsMovie = when {
            typeText.contains("movie", ignoreCase = true) -> true
            typeText.contains("tv", ignoreCase = true) ||
                typeText.contains("series", ignoreCase = true) ||
                typeText.contains("drama", ignoreCase = true) -> false
            else -> isMovie
        }
        val rating = element.selectFirst(".rat")?.text()?.trim()
            ?.let { Regex("""([0-9]+(?:\.[0-9]+)?)""").find(it)?.groupValues?.getOrNull(1) }
            ?.toDoubleOrNull()?.takeIf { it in 0.0..10.0 }
        return if (cardIsMovie) {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
                rating?.let { this.score = Score.from10(it) }
            }
        } else {
            newTvSeriesSearchResponse(title, href, TvType.AsianDrama) {
                this.posterUrl = poster
                this.year = year
                rating?.let { this.score = Score.from10(it) }
            }
        }
    }

    /**
     * Halaman detail menyembunyikan variabel global dalam script
     * ter-encode: <script>XXXX='a.b.c...'; ... document.write(...)
     * Tiap potongan adalah base64 yang digitnya membentuk kode char.
     * Hasil decode berisi var c/t/is_mob/c_api_host dan panggilan
     * initEpisodeList('movieId','cat','tag').
     */
    private data class DetailGlobals(
        val movieId: String,
        val cat: String,
        val tag: String,
        val c: String,
        val t: String,
        val apiHost: String,
        val movieTitle: String?
    )

    private fun decodeGlobals(html: String): DetailGlobals? {
        val encoded = Regex("""<script>[A-Za-z]+='([A-Za-z0-9+/=.]+)';""")
            .find(html)?.groupValues?.get(1) ?: return null
        val decoded = try {
            encoded.split(".").joinToString("") { part ->
                val padded = part + "=".repeat((4 - part.length % 4) % 4)
                val raw = String(
                    android.util.Base64.decode(padded, android.util.Base64.DEFAULT),
                    Charsets.ISO_8859_1
                )
                val digits = raw.filter { it.isDigit() }
                if (digits.isEmpty()) "" else digits.toInt().toChar().toString()
            }
        } catch (_: Exception) {
            return null
        }
        fun global(name: String): String? =
            Regex("""var\s+$name\s*=\s*'([^']*)'""").find(decoded)?.groupValues?.get(1)
        val init = Regex("""initEpisodeList\('([^']+)',\s*'([^']+)',\s*'([^']+)'\)""")
            .find(decoded) ?: return null
        return DetailGlobals(
            movieId = init.groupValues[1],
            cat = init.groupValues[2],
            tag = init.groupValues[3],
            c = global("c") ?: "",
            t = global("t") ?: "",
            apiHost = global("c_api_host") ?: "https://api.nonton.bid/c_api",
            movieTitle = global("movie_title")
        )
    }

    private fun apiUrl(globals: DetailGlobals, endpoint: String, params: String): String =
        "${globals.apiHost}/$endpoint?is_mob=1&is_uc=0&$params&c=${globals.c}&t=${globals.t}"

    override suspend fun load(url: String): LoadResponse {
        val html = app.get(url, headers = headers).text
        val doc = Jsoup.parse(html, url)
        val globals = decodeGlobals(html)
            ?: throw ErrorLoadingException("Gagal membaca data episode DrakorKita")

        val rawTitle = globals.movieTitle
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: name
        val year = Regex("""\((\d{4})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""-(\d{4})-[a-z0-9]+/?$""").find(url)?.groupValues?.get(1)?.toIntOrNull()
        val title = cleanTitle(
            rawTitle
                .replace(Regex("""(?i)^nonton\s+"""), "")
                .replace(Regex("""(?i)\s+season\s*\d+.*$"""), "")
                .replace(Regex("""(?i)\s*\[episode[^\]]*\].*$"""), "")
                .replace(Regex("""(?i)\s+(?:1080p|720p|480p|web-?dl|bluray).*$"""), "")
        ).ifBlank { cleanTitle(rawTitle) }

        val poster = doc.selectFirst(".thumb img")?.attr("src")?.let { fixUrlNull(it) }
            ?: doc.selectFirst("meta[property='og:image']")?.attr("content")
                ?.replace("w220_and_h330_face", "w500")
        val rawBackdrop = doc.selectFirst(".bigcover img")?.let { img ->
            fixUrlNull(img.attr("data-src").ifBlank { img.attr("src") })
        }
        // bigcover often reuses the portrait poster; a portrait
        // "backdrop" is worse than none (TMDB may fill a real one).
        fun artworkKey(u: String?) = u?.substringBefore('?')
            ?.replace(Regex("""/w\d+(_and_h\d+_face)?/"""), "/")
            ?.substringAfterLast('/')
        val backdrop = rawBackdrop?.takeIf { artworkKey(it) != artworkKey(poster) }
        val plot = doc.selectFirst(".desc-wrap")?.text()?.trim()?.ifBlank { null }
        val tags = doc.select(".gnr a").map { it.text().trim() }.filter { it.isNotBlank() }

        val info = mutableMapOf<String, String>()
        for (li in doc.select("li:has(b)")) {
            val key = li.selectFirst("b")?.text()?.trim()?.trimEnd(':')?.trim() ?: continue
            val value = li.text().substringAfter(":", "").trim()
            if (key.isNotBlank() && value.isNotBlank()) info[key.lowercase()] = value
        }
        val isMovie = info["type"]?.contains("Movie", ignoreCase = true) == true
        val duration = info["video length"]?.let { parseClockDuration(it) }
        val season = info["season"]?.filter { it.isDigit() }?.toIntOrNull()
        // Cast links glue name and role without a space in text()
        // ("Lee Min-kias Cha..."); ownText is the name, the child
        // span carries "as <role>".
        val actors = doc.select("a[href*='/all?cast=']").mapNotNull { a ->
            val own = a.ownText().trim()
            val full = a.text().trim()
            val role = a.selectFirst("span")?.text()?.trim()
                ?.replace(Regex("""(?i)^as\s+"""), "")?.ifBlank { null }
                ?: Regex("""(?i)\bas\s+(.+)$""").find(full)?.groupValues?.getOrNull(1)?.trim()
            val name = when {
                own.isNotBlank() -> own
                full.contains(" as ", ignoreCase = true) ->
                    full.substringBefore(" as ").trim()
                role != null && full.endsWith(role) ->
                    full.removeSuffix(role).removeSuffix("as").trim()
                else -> full
            }
            if (name.isBlank()) null
            else ActorData(actor = Actor(name, null), roleString = role)
        }.distinctBy { it.actor.name }
        val recommendations = doc.select("a.poster[href*=/detail/]")
            .mapNotNull { toSearchResponse(it, isMovie = false) }
            .filter { it.url != url }
            .distinctBy { it.url }

        // Daftar episode dari API situs.
        val episodeJson = JSONObject(
            app.get(
                apiUrl(
                    globals, "episode_mob.php",
                    "movie_id=${globals.movieId}&cat=${globals.cat}&tag=${globals.tag}"
                ),
                headers = headers + ("Referer" to url)
            ).text
        )
        val activeCat = episodeJson.optString("active_cat").ifBlank { globals.cat }
        val activeTag = episodeJson.optString("active_tag").ifBlank { globals.tag }
        val episodeDoc = Jsoup.parse(episodeJson.optString("episode_lists"))
        val episodeEls = episodeDoc.select("a[data-epid]")

        fun episodeData(epId: String, serverXid: String): String = JSONObject()
            .put("epId", epId)
            .put("cat", activeCat)
            .put("tag", activeTag)
            .put("serverXid", serverXid)
            .put("c", globals.c)
            .put("t", globals.t)
            .put("apiHost", globals.apiHost)
            .put("detailUrl", url)
            .toString()

        if (isMovie) {
            val first = episodeEls.firstOrNull()
            val data = if (first != null) {
                episodeData(
                    first.attr("data-epid"),
                    first.attr("data-server_xid").ifBlank { episodeJson.optString("server_xid") }
                )
            } else {
                episodeData(
                    episodeJson.optString("first_ep_id"),
                    episodeJson.optString("server_xid")
                )
            }
            val response = newMovieLoadResponse(title, url, TvType.Movie, data) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
                this.recommendations = recommendations
                if (actors.isNotEmpty()) this.actors = actors
            }
            TmdbHelper.enrich(
                response,
                isMovie = true,
                hints = tags + listOfNotNull(info["country"], info["negara"], info["network"])
            )
            return response
        }

        val episodes = episodeEls.mapNotNull { a ->
            val epId = a.attr("data-epid").ifBlank { return@mapNotNull null }
            val epNum = a.text().trim().toIntOrNull()
                ?: Regex("""epz-(\d+)""").find(a.className())?.groupValues?.get(1)?.toIntOrNull()
            newEpisode(
                episodeData(
                    epId,
                    a.attr("data-server_xid").ifBlank { episodeJson.optString("server_xid") }
                )
            ) {
                this.name = if (epNum != null) "Episode $epNum" else "Episode"
                this.episode = epNum
                this.season = season
            }
        }.ifEmpty {
            listOf(
                newEpisode(
                    episodeData(
                        episodeJson.optString("first_ep_id"),
                        episodeJson.optString("server_xid")
                    )
                ) {
                    this.name = "Episode 1"
                    this.episode = 1
                    this.season = season
                }
            )
        }

        val response = newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.tags = tags
            this.duration = duration
            this.recommendations = recommendations
            this.showStatus = when {
                info["status"]?.contains("Complete", true) == true ||
                    info["status"]?.contains("Ended", true) == true -> ShowStatus.Completed
                else -> ShowStatus.Ongoing
            }
            if (actors.isNotEmpty()) this.actors = actors
        }
        TmdbHelper.enrich(
            response,
            isMovie = false,
            hints = tags + listOfNotNull(info["country"], info["negara"], info["network"])
        )
        return response
    }

    // "55:42" / "1:20:52" -> menit.
    private fun parseClockDuration(raw: String): Int? {
        val parts = raw.trim().split(":").mapNotNull { it.trim().toIntOrNull() }
        if (parts.isEmpty()) return null
        val minutes = when (parts.size) {
            3 -> parts[0] * 60 + parts[1]
            2 -> parts[0]
            else -> return null
        }
        return minutes.takeIf { it > 0 }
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
        val payload = try {
            JSONObject(data)
        } catch (_: Exception) {
            return false
        }
        val epId = payload.optString("epId").ifBlank { return false }
        val cat = payload.optString("cat").ifBlank { "hs" }
        val tag = payload.optString("tag")
        val serverXid = payload.optString("serverXid")
        val detailUrl = payload.optString("detailUrl").ifBlank { "$mainUrl/" }
        val globals = DetailGlobals(
            movieId = "",
            cat = cat,
            tag = tag,
            c = payload.optString("c"),
            t = payload.optString("t"),
            apiHost = payload.optString("apiHost").ifBlank { "https://api.nonton.bid/c_api" },
            movieTitle = null
        )
        val apiHeaders = headers + ("Referer" to detailUrl)
        var found = false
        val counting: (ExtractorLink) -> Unit = { link ->
            found = true
            callback(link)
        }

        // Daftar server untuk episode ini.
        val serverJson = runCatching {
            JSONObject(
                app.get(
                    apiUrl(
                        globals, "server_mob.php",
                        "episode_id=$epId&cat=$cat&tag=$tag&server_xid=$serverXid"
                    ),
                    headers = apiHeaders
                ).text
            )
        }.getOrNull()
        val serverData = serverJson?.optJSONObject("data")
        val qua = serverData?.optString("qua")?.ifBlank { "web" } ?: "web"
        val serverId = serverData?.optString("server_id")?.ifBlank { serverXid } ?: serverXid

        // Server lokal situs: HLS langsung, wajib header X-Hls-Key.
        runCatching {
            val videoJson = JSONObject(
                app.get(
                    apiUrl(
                        globals, "video.php",
                        "id=$epId&qua=$qua&server_id=$serverId&cat=$cat&tag=$tag"
                    ),
                    headers = apiHeaders
                ).text
            )
            val hlsKey = videoJson.optString("hls_key")
            val fileField = videoJson.optString("file")
            // Format Playerjs: [<font ...>720p</font> ...]https://.../e/xxx,[...]https://...
            val entries = Regex("""\[([^\]]*)\](https?://[^\s,\]]+)""").findAll(fileField)
            for (entry in entries) {
                val label = entry.groupValues[1].replace(Regex("<[^>]+>"), " ")
                val streamUrl = entry.groupValues[2]
                val res = Regex("""(\d{3,4})p""").find(label)?.groupValues?.get(1)
                counting(
                    newExtractorLink(
                        name,
                        "$name ${res?.plus("p") ?: "HLS"}",
                        streamUrl,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.quality = qualityOf(res)
                        this.referer = "$mainUrl/"
                        if (hlsKey.isNotBlank()) {
                            this.headers = mapOf("X-Hls-Key" to hlsKey)
                        }
                    }
                )
            }
            // Softsub (bila ada): "[Indonesia]https://...srt,[English]https://..."
            val subtitleField = videoJson.optString("subtitle")
            if (subtitleField.isNotBlank() && subtitleField != "off") {
                for (entry in Regex("""\[([^\]]+)\](https?://[^\s,\]]+)""").findAll(subtitleField)) {
                    subtitleCallback(
                        newSubtitleFile(entry.groupValues[1].trim(), entry.groupValues[2])
                    )
                }
            }
        }

        // Server embed (P2P/Hydrax/SB/Filemoon) dari tombol di server_lists.
        val serverLists = serverJson?.optString("server_lists").orEmpty()
        val embedCalls = Regex(
            """loadVideo(P2P|HYDRAX|SB|FILEMOON)\('([^']+)','([^']*)','([^']*)','([^']*)','([^']*)','([^']*)'"""
        ).findAll(serverLists)
            .map { it.groupValues }
            .distinctBy { "${it[1]}|${it[4]}" }
            .toList()
        for (call in embedCalls) {
            val serverName = call[1].lowercase()
            runCatching {
                val embedJson = JSONObject(
                    app.get(
                        apiUrl(
                            globals, "video_$serverName.php",
                            "id=${call[2]}&qua=${call[3]}&res=${call[4]}" +
                                "&server_id=${call[5]}&cat=${call[6]}&tag=${call[7]}"
                        ),
                        headers = apiHeaders
                    ).text
                )
                val embedUrl = embedJson.optString("${serverName}_url")
                    .ifBlank { embedJson.optString("url") }
                if (embedUrl.startsWith("http")) {
                    loadExtractor(embedUrl, detailUrl, subtitleCallback, counting)
                }
            }
        }

        return found
    }
}
