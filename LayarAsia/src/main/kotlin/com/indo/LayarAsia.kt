package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.JsonAsString
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.Jsoup
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class LayarAsia : MainAPI() {
    override var mainUrl = "https://server-2.layar.asia"
    override var name = "LayarAsia"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.AsianDrama)

    private val cfKiller = CloudflareKiller()

    // Tanpa User-Agent kustom: cookie cf_clearance dari WebView
    // CloudflareKiller terikat pada UA WebView perangkat, jadi UA
    // desktop di sini membuat clearance tidak diakui dan challenge
    // berulang tanpa katalog pernah terisi.
    private val headers = mapOf(
        "Referer" to "$mainUrl/",
        "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8"
    )

    // CloudflareKiller tidak aman untuk permintaan paralel ke host yang
    // sama (seksi beranda dimuat bersamaan dan bisa saling mengunci
    // sampai skeleton tidak pernah terisi), jadi jalur killer selalu
    // diserialkan. Jalur biasa dicoba dulu: bila tidak ada challenge,
    // WebView tidak perlu dibuka sama sekali.
    private val cfMutex = Mutex()

    private fun isChallenge(html: String): Boolean {
        val lower = html.lowercase()
        return lower.contains("just a moment") ||
            lower.contains("challenges.cloudflare.com") ||
            lower.contains("cf-chl") ||
            lower.contains("attention required")
    }

    private fun hostOf(url: String): String =
        Regex("""https?://([^/]+)""").find(url)?.groupValues?.getOrNull(1)
            ?.lowercase().orEmpty()

    // Cookie clearance hanya relevan untuk host yang sama; ceknya
    // per-host, bukan global. Domain embed selalu jalur biasa langsung.
    private fun hasClearanceFor(url: String): Boolean {
        val host = hostOf(url)
        if (host.isBlank()) return false
        return cfKiller.savedCookies[host]?.isNotEmpty() == true
    }

    // Mengembalikan (kode HTTP, teks). 404 diteruskan apa adanya agar
    // pemanggil bisa mengosongkan hasil, bukan melempar error.
    private suspend fun fetchResponse(
        url: String,
        reqHeaders: Map<String, String> = headers
    ): Pair<Int, String> {
        suspend fun killer(): Pair<Int, String> = cfMutex.withLock {
            // Cek ulang clearance di dalam mutex: coroutine lain mungkin
            // baru saja menyelesaikan challenge selagi menunggu giliran,
            // dan permintaan ini tetap lewat killer agar cookie ikut.
            hasClearanceFor(url)
            val res = app.get(
                url, headers = reqHeaders, interceptor = cfKiller, timeout = 30L
            )
            res.code to res.text
        }
        if (hostOf(url) != hostOf(mainUrl)) {
            val res = app.get(url, headers = reqHeaders, timeout = 20L)
            return res.code to res.text
        }
        // Sudah pernah lolos verifikasi untuk host ini: langsung jalur
        // killer agar cookie clearance ikut terkirim.
        if (hasClearanceFor(url)) {
            val solved = killer()
            if (!isChallenge(solved.second)) return solved
            // Sudah challenge walau lewat killer: jangan ulangi killer
            // lagi (timeout menumpuk), laporkan apa adanya.
            throw ErrorLoadingException("LayarAsia masih tertahan verifikasi Cloudflare. Coba lagi sebentar lagi.")
        }
        val plain = try {
            val res = app.get(url, headers = reqHeaders, timeout = 20L)
            res.code to res.text
        } catch (_: Exception) {
            null
        }
        if (plain != null && plain.second.isNotBlank() && !isChallenge(plain.second)) {
            return plain
        }
        if (plain != null && plain.first == 404) return plain
        val solved = killer()
        if (isChallenge(solved.second)) {
            throw ErrorLoadingException("LayarAsia masih tertahan verifikasi Cloudflare. Coba lagi sebentar lagi.")
        }
        return solved
    }

    private suspend fun fetchText(url: String, reqHeaders: Map<String, String> = headers): String =
        fetchResponse(url, reqHeaders).second

    private suspend fun fetchDoc(url: String): Document =
        Jsoup.parse(fetchText(url), url)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Rilisan Terbaru",
        "$mainUrl/genres/drama-korea/" to "Drakor",
        "$mainUrl/genres/chinese-drama/" to "Drachin",
        "$mainUrl/type/movie/" to "Movie",
        "$mainUrl/genres/varshow/" to "Variety Show",
        "$mainUrl/series/" to "Semua Series"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data
        val url = if (page <= 1) {
            base
        } else {
            "${base.trimEnd('/')}/page/$page/"
        }

        val (code, html) = fetchResponse(url)
        if (code == 404) {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
        var doc = Jsoup.parse(html, url)
        var items = doc.select("article.bs, .listupd article, .film-item")
            .mapNotNull { toSearchResponse(it) }
            .distinctBy { it.url }
        // Seksi pertama (beranda) memuat sangat banyak kartu; batasi agar ringan.
        // Jalur arsip movie bisa berbeda antar tema; coba bentuk query,
        // hanya untuk halaman pertama agar halaman berikutnya tidak
        // mengulang isi yang sama, dan page tetap diteruskan.
        if (items.isEmpty() && base.contains("/type/movie") && page <= 1) {
            doc = fetchDoc("$mainUrl/series/?type=movie&order=latest&page=$page")
            items = doc.select("article.bs, .listupd article, .film-item")
                .mapNotNull { toSearchResponse(it) }
                .distinctBy { it.url }
        }
        if (base == "$mainUrl/") items = items.take(40)
        if (items.isEmpty() && page <= 1) {
            throw ErrorLoadingException("Katalog LayarAsia kosong dari server. Coba lagi sebentar lagi.")
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/?s=$encoded"
        val (code, html) = fetchResponse(url)
        if (code == 404) return emptyList()
        val doc = Jsoup.parse(html, url)
        return doc.select("article.bs, .listupd article, .film-item")
            .mapNotNull { toSearchResponse(it) }
            .distinctBy { it.url }
    }

    private fun cleanTitle(raw: String): String {
        return raw.replace(Regex("""\s+(?:Episode|Ep)\s*\d+.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^Ep\s*\d+\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^(?:Korea|China|JAP|Thailand|Taiwan)\s+\d{4}\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+Subtitle\s+Indonesia.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+Sub\s+Indo.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    // Poster lazy: data-src adalah gambar asli, src sering placeholder.
    private fun Element.posterAttr(): String? {
        val candidates = listOf(
            attr("data-src"), attr("data-lazy-src"), attr("src")
        ).map { it.trim() }.filter { it.isNotBlank() }
        return candidates.firstOrNull {
            !it.startsWith("data:") && !it.contains("placeholder", ignoreCase = true)
        } ?: candidates.firstOrNull()
    }

    private fun toSearchResponse(element: Element): SearchResponse? {
        val a = element.selectFirst("a[href]") ?: return null
        val rawHref = a.attr("href").trim()
        if (rawHref.isBlank() || rawHref.startsWith("#")) return null
        val href = fixUrlNull(rawHref) ?: return null

        val img = element.selectFirst("img")
        val poster = img?.posterAttr()

        val rawTitle = a.attr("title").ifBlank { null }
            ?: element.selectFirst(".tt, .title, h2, h3, h4")?.text()?.ifBlank { null }
            ?: img?.attr("alt")?.ifBlank { null }
            ?: a.text().trim()
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) return null

        val typeText = element.selectFirst(".typez, .type, .status")?.text()?.trim().orEmpty()
        val isMovie = typeText.contains("movie", ignoreCase = true) || href.contains("type=movie")
        val tvType = if (isMovie) TvType.Movie else TvType.AsianDrama

        return if (isMovie) {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster?.let { fixUrlNull(it) }
            }
        } else {
            newAnimeSearchResponse(title, href, tvType) {
                this.posterUrl = poster?.let { fixUrlNull(it) }
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        var doc = fetchDoc(url)

        // Dokumen hanya diganti ke halaman series bila URL ini memang
        // pola episode dan tautan series-nya berasal dari blok episode
        // atau breadcrumb judul ini. Tautan series sembarang (mis. dari
        // rekomendasi) bisa menukar detail ke judul lain.
        val isEpisodeUrl = Regex("""(?i)-episode-\d+|/episode[-/]\d+""")
            .containsMatchIn(url)
        if (isEpisodeUrl && !url.contains("/series/")) {
            val seriesUrl = doc.select(
                ".ts-breadcrumb a[href*='/series/'], .breadcrumb a[href*='/series/'], " +
                    "nav[aria-label='breadcrumb'] a[href*='/series/'], " +
                    ".eplister a[href*='/series/'], .episodelst a[href*='/series/'], " +
                    ".singlepisode a[href*='/series/'], .epx a[href*='/series/']"
            ).firstOrNull { a ->
                val h = a.attr("href")
                !h.contains("?type=") && !h.contains("?genre") && !h.contains("?country") && !h.contains("?status")
            }?.attr("href")

            if (!seriesUrl.isNullOrBlank()) {
                val fullSeriesUrl = fixUrl(seriesUrl)
                try {
                    val sDoc = fetchDoc(fullSeriesUrl)
                    if (sDoc.select(".eplister li a, .episodelst li a").isNotEmpty()) {
                        doc = sDoc
                    }
                } catch (_: Exception) {
                }
            }
        }

        val rawTitle = doc.selectFirst("h1.entry-title, h1")?.text()
            ?: doc.selectFirst("meta[property='og:title']")?.attr("content")
            ?: name
        val title = cleanTitle(rawTitle)

        val poster = doc.selectFirst(".thumb img, .poster img")?.posterAttr()
            ?: doc.selectFirst("meta[property='og:image']")?.attr("content")?.ifBlank { null }

        val plot = doc.selectFirst(".entry-content, .desc, [itemprop='description'], .sinopsis")?.text()?.trim()
            ?: doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()

        val year = Regex("""\b(19\d{2}|20\d{2})\b""").find(rawTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""\b(19\d{2}|20\d{2})\b""").find(doc.select(".spe, .info-content").text())?.groupValues?.getOrNull(1)?.toIntOrNull()

        val tags = doc.select(".genxed a, a[rel='tag'], .genre a").map { it.text().trim() }.filter { it.isNotBlank() }

        val epElements = doc.select(".eplister li a, .episodelst li a, ul.clstyle li a")

        val isMovie = epElements.size <= 1 && (
            doc.select(".spe, .info-content").text().contains("Movie", ignoreCase = true) ||
            tags.any { it.contains("movie", ignoreCase = true) } ||
            url.contains("type=movie")
        )

        val duration = parseDuration(doc.select(".spe, .info-content").text())

        val response = if (isMovie) {
            val streamUrl = epElements.firstOrNull()?.attr("href")?.let { fixUrlNull(it) } ?: url
            newMovieLoadResponse(title, url, TvType.Movie, streamUrl) {
                this.posterUrl = poster?.let { fixUrlNull(it) }
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
            }
        } else {
            val episodes = epElements.mapNotNull { a ->
                val epHref = a.attr("href").ifBlank { return@mapNotNull null }
                val epUrl = fixUrlNull(epHref) ?: return@mapNotNull null
                val epTitle = a.text().trim()

                val epNumMatch = Regex("""(?:Episode|Ep)\s*(\d+)""", RegexOption.IGNORE_CASE).find(epTitle)
                    ?: Regex("""-episode-(\d+)""", RegexOption.IGNORE_CASE).find(epHref)
                    ?: Regex("""/(\d+)/?$""").find(epHref)
                val epNum = epNumMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                // Musim dari judul episode atau URL-nya, bukan selalu 1.
                val seasonNum = Regex("""Season\s*(\d+)""", RegexOption.IGNORE_CASE)
                    .find(epTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Regex("""\bS(\d{1,2})\s*E\d{1,3}\b""", RegexOption.IGNORE_CASE)
                        .find(epTitle)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Regex("""-season-(\d+)-episode""", RegexOption.IGNORE_CASE)
                        .find(epHref)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Regex("""season-(\d+)""", RegexOption.IGNORE_CASE)
                        .find(epHref)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: 1

                val nameText = if (epNum != null) "Episode $epNum" else epTitle.ifBlank { "Episode" }

                newEpisode(epUrl) {
                    this.name = nameText
                    this.season = seasonNum
                    this.episode = epNum
                }
            }.distinctBy { (it.season ?: 1) to (it.episode ?: -1) }
                .sortedWith(
                    compareBy(
                        { it.season ?: 1 },
                        { it.episode ?: Int.MAX_VALUE }
                    )
                )

            val finalEpisodes = if (episodes.isEmpty()) {
                listOf(
                    newEpisode(url) {
                        this.name = "Episode 1"
                        this.episode = 1
                    }
                )
            } else {
                episodes
            }

            newTvSeriesLoadResponse(title, url, TvType.AsianDrama, finalEpisodes) {
                this.posterUrl = poster?.let { fixUrlNull(it) }
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
            }
        }
        // Data situs didahulukan; TMDB hanya mengisi field yang masih kosong.
        TmdbHelper.enrich(response, isMovie)
        return response
    }

    // "Durasi: 45 min", "Durasi: 1 hr. 10 min", "Durasi: 1 jam 30 menit" -> menit.
    private fun parseDuration(infoText: String): Int? {
        val seg = Regex("""Durasi\s*:?\s*([^|]+)""", RegexOption.IGNORE_CASE)
            .find(infoText)?.groupValues?.getOrNull(1) ?: return null
        val hours = Regex("""(\d+)\s*(?:hr|jam|h)\b""", RegexOption.IGNORE_CASE)
            .find(seg)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val minutes = Regex("""(\d+)\s*(?:mins?|menit|m)\b""", RegexOption.IGNORE_CASE)
            .find(seg)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + minutes
        return total.takeIf { it > 0 }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = fetchDoc(data)

        val iframes = mutableListOf<String>()

        // 1. Direct iframe in embed_holder, pembed, player-embed
        doc.select("#embed_holder iframe[src], #pembed iframe[src], .player-embed iframe[src]").forEach {
            val src = it.attr("src").trim()
            if (src.isNotBlank() && !src.startsWith("about:") && !src.startsWith("javascript:")) {
                iframes.add(fixUrl(src))
            }
        }

        // 2. Mirror select options
        doc.select("select.mirror option, select[name='mirror'] option").forEach { opt ->
            val valStr = opt.attr("value").trim()
            extractSrcFromOption(valStr)?.let { iframes.add(fixUrl(it)) }
        }

        var foundAny = false
        val counting: (ExtractorLink) -> Unit = { foundAny = true; callback(it) }
        for (src in iframes.distinct()) {
            runCatching {
                when {
                    src.contains("byse") || src.contains("bysesukior") -> {
                        extractByse(src, subtitleCallback, counting)
                    }
                    src.contains("upns") || src.contains("strp2p") || src.contains("p2pstream") -> {
                        extractUpns(src, subtitleCallback, counting)
                    }
                    src.contains("abyssplayer") || src.contains("hydrax") || src.contains("abyss.to") || src.contains("playhydrax") -> {
                        extractAbyss(src, data, subtitleCallback, counting)
                    }
                    else -> {
                        loadExtractor(src, data, subtitleCallback, counting)
                    }
                }
            }
        }

        return foundAny
    }

    private fun extractSrcFromOption(valStr: String): String? {
        if (valStr.isBlank()) return null
        val directMatch = Regex("""src\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).find(valStr)?.groupValues?.getOrNull(1)
            ?: if (valStr.startsWith("http")) valStr else null
        if (!directMatch.isNullOrBlank()) return directMatch

        return try {
            val decoded = String(android.util.Base64.decode(valStr, android.util.Base64.DEFAULT), Charsets.UTF_8)
            Regex("""src\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE).find(decoded)?.groupValues?.getOrNull(1)?.trim()
                ?: if (decoded.startsWith("http")) decoded.trim() else null
        } catch (_: Exception) {
            null
        }
    }

    private fun base64UrlDecode(str: String): ByteArray {
        var s = str.trim().replace('-', '+').replace('_', '/')
        val pad = s.length % 4
        if (pad > 0) {
            s += "=".repeat(4 - pad)
        }
        return android.util.Base64.decode(s, android.util.Base64.DEFAULT)
    }

    private suspend fun extractByse(
        embedUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val domain = Regex("""https?://([^/]+)""").find(embedUrl)?.groupValues?.getOrNull(1) ?: return false
            val code = Regex("""/e/([a-zA-Z0-9_-]+)""").find(embedUrl)?.groupValues?.getOrNull(1) ?: return false
            val apiUrl = "https://$domain/api/videos/$code/"

            val resp = fetchText(
                apiUrl,
                mapOf(
                    "Referer" to embedUrl,
                    "Accept" to "application/json, text/plain, */*"
                )
            ).trim()

            val json = JSONObject(resp)
            val playback = json.optJSONObject("playback") ?: return false
            val ivStr = playback.optString("iv").ifBlank { return false }
            val payloadStr = playback.optString("payload").ifBlank { return false }
            val version = playback.optString("version").toIntOrNull() ?: 1
            val keyParts = playback.optJSONArray("key_parts") ?: return false
            if (keyParts.length() < 30) return false

            val idx1 = version
            val idx2 = 31 - version
            if (idx1 < 1 || idx1 > keyParts.length() || idx2 < 1 || idx2 > keyParts.length()) return false

            val part1 = keyParts.getString(idx1 - 1)
            val part2 = keyParts.getString(idx2 - 1)

            val keyBytes = base64UrlDecode(part1) + base64UrlDecode(part2)
            val ivBytes = base64UrlDecode(ivStr)
            val payloadBytes = base64UrlDecode(payloadStr)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val gcmSpec = GCMParameterSpec(128, ivBytes)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)
            val decryptedBytes = cipher.doFinal(payloadBytes)
            val decryptedJson = JSONObject(String(decryptedBytes, Charsets.UTF_8))

            val sources = decryptedJson.optJSONArray("sources") ?: return false
            for (i in 0 until sources.length()) {
                val source = sources.getJSONObject(i)
                val m3u8Url = source.optString("url").ifBlank { null } ?: continue
                val label = source.optString("label", "1080p")
                val quality = when {
                    label.contains("1080") -> Qualities.P1080.value
                    label.contains("720") -> Qualities.P720.value
                    label.contains("480") -> Qualities.P480.value
                    label.contains("360") -> Qualities.P360.value
                    else -> Qualities.Unknown.value
                }

                val links = try {
                    M3u8Helper.generateM3u8(
                        "Byse",
                        m3u8Url,
                        "https://$domain/",
                        headers = mapOf("Referer" to "https://$domain/")
                    )
                } catch (_: Exception) {
                    emptyList()
                }

                if (links.isNotEmpty()) {
                    links.forEach(callback)
                } else {
                    callback(
                        newExtractorLink(
                            "Byse",
                            "Byse $label",
                            m3u8Url,
                            type = ExtractorLinkType.M3U8
                        ) {
                            this.quality = quality
                            this.referer = "https://$domain/"
                            this.headers = mapOf("Referer" to "https://$domain/")
                        }
                    )
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun extractUpns(
        embedUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val hashId = if (embedUrl.contains("#")) {
                embedUrl.substringAfter("#", "").substringBefore("&").trim()
            } else {
                embedUrl.substringAfterLast("/").substringBefore("?").trim()
            }
            if (hashId.isBlank()) return false

            val domain = Regex("""https?://([^/]+)""").find(embedUrl)?.groupValues?.getOrNull(1) ?: return false
            val apiUrl = "https://$domain/api/v1/video?id=$hashId"

            val hexResp = fetchText(
                apiUrl,
                mapOf(
                    "Referer" to "https://$domain/",
                    "Accept" to "application/json, text/plain, */*"
                )
            ).trim()

            if (hexResp.isBlank() || hexResp.length % 32 != 0) return false

            val decryptedJson = decryptAes128Cbc(hexResp, "kiemtienmua911ca", "1234567890oiuytr") ?: return false
            val json = JSONObject(decryptedJson)
            val masterM3u8 = json.optString("cfNative").ifBlank { null } ?: json.optString("source").ifBlank { null } ?: return false

            val links = try {
                M3u8Helper.generateM3u8(
                    "UPNShare",
                    masterM3u8,
                    "https://$domain/",
                    headers = mapOf("Referer" to "https://$domain/")
                )
            } catch (_: Exception) {
                emptyList()
            }

            if (links.isNotEmpty()) {
                links.forEach(callback)
            } else {
                callback(
                    newExtractorLink(
                        "UPNShare",
                        "UPNShare HLS",
                        masterM3u8,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = "https://$domain/"
                        this.headers = mapOf("Referer" to "https://$domain/")
                    }
                )
            }

            true
        } catch (_: Exception) {
            false
        }
    }

    private fun decryptAes128Cbc(hex: String, keyStr: String, ivStr: String): String? {
        return try {
            val key = keyStr.toByteArray(Charsets.UTF_8)
            val iv = ivStr.toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))

            val cipherBytes = ByteArray(hex.length / 2)
            for (i in 0 until hex.length step 2) {
                cipherBytes[i / 2] = hex.substring(i, i + 2).toInt(16).toByte()
            }
            val decryptedBytes = cipher.doFinal(cipherBytes)
            String(decryptedBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun extractAbyss(
        embedUrl: String,
        refererUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val areq = fetchText(
                embedUrl,
                mapOf("Referer" to refererUrl)
            )

            val enc = Regex("""const\s+datas\s*=\s*"([^"]*)"""").find(areq)?.groupValues?.getOrNull(1) ?: return false

            extractAbyssSubtitles(enc, subtitleCallback)

            val jsonPayload = JSONObject().put("text", enc).toString()
            val decRes = app.post(
                "https://enc-dec.app/api/dec-abyss",
                headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36",
                    "Content-Type" to "application/json",
                    "Origin" to "https://playhydrax.com",
                    "Referer" to "https://playhydrax.com/"
                ),
                json = JsonAsString(jsonPayload)
            ).text

            val decJson = JSONObject(decRes)
            val result = decJson.optJSONObject("result") ?: return false
            val sources = result.optJSONArray("sources") ?: return false

            for (i in 0 until sources.length()) {
                val srcObj = sources.optJSONObject(i) ?: continue
                if (!srcObj.optBoolean("status", true)) continue
                val srcUrl = srcObj.optString("url")
                if (srcUrl.isBlank() || !srcUrl.startsWith("http")) continue
                val type = srcObj.optString("type")
                val q = when {
                    type.contains("1080") -> Qualities.P1080.value
                    type.contains("720") -> Qualities.P720.value
                    type.contains("480") -> Qualities.P480.value
                    type.contains("360") -> Qualities.P360.value
                    else -> Qualities.Unknown.value
                }
                callback(
                    newExtractorLink(
                        "HydraX",
                        "HydraX $type",
                        srcUrl,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.quality = q
                        this.referer = "https://abyssplayer.com/"
                        this.headers = mapOf("Referer" to "https://abyssplayer.com/")
                    }
                )
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun extractAbyssSubtitles(enc: String, subtitleCallback: (SubtitleFile) -> Unit) {
        try {
            val rawBytes = android.util.Base64.decode(enc, android.util.Base64.DEFAULT)
            val rawJsonStr = String(rawBytes, Charsets.ISO_8859_1)
            val json = JSONObject(rawJsonStr)
            val md5Id = json.optString("md5_id")
            if (md5Id.isBlank()) return

            val subs = json.optJSONObject("config")?.optJSONArray("subtitles") ?: return
            for (i in 0 until subs.length()) {
                val subObj = subs.optJSONObject(i) ?: continue
                val subSlug = subObj.optString("slug")
                if (subSlug.isBlank()) continue
                val subType = subObj.optString("type", "srt").ifBlank { "srt" }
                val rawLang = subObj.optString("lang", "id").ifBlank { "id" }
                val langLabel = when (rawLang.lowercase()) {
                    "id", "ind", "indonesian", "indonesia" -> "Indonesian"
                    "en", "eng", "english" -> "English"
                    "ms", "may", "malay" -> "Malay"
                    else -> rawLang
                }
                val subUrl = "https://cdn.iamcdn.net/subtitle/$md5Id/$subSlug.$subType"
                subtitleCallback(newSubtitleFile(langLabel, subUrl))
            }
        } catch (_: Exception) {
        }
    }
}
