package com.indo

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

// Bstation / Bilibili.tv Indonesia (https://www.bilibili.tv/id).
// Memakai REST API resmi api.bilibili.tv/intl/gateway/web/...
// Mendukung konten OGV resmi (/id/play/<season_id>: anime, donghua, serial)
// sekaligus video UGC (/id/video/<aid>: drakor, drachin, film, variety, dll.)
// lewat /v2/search_v2.
// Video DASH non-DRM (video/mp4 + audio/mp4) dirakit menjadi MPD inline (data URI)
// lengkap dengan subtitle Bahasa Indonesia (.ass).
// Mode tamu: hingga 480P (beberapa UGC hingga 720P). Login akun sendiri di pengaturan
// plugin (⚙) untuk kualitas lebih tinggi sesuai hak akun pengguna.
class BilibiliTV : MainAPI() {
    override var mainUrl = "https://www.bilibili.tv"
    override var name = "Bstation (Bilibili.tv)"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(
        TvType.Anime, TvType.AsianDrama, TvType.Movie, TvType.TvSeries, TvType.Others
    )

    private val apiUrl = "https://api.bilibili.tv/intl/gateway/web"
    private val defaultUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun apiHeaders(referer: String = "$mainUrl/id"): Map<String, String> {
        val ctx = CommonActivity.activity
        val ua = BilibiliAuth.sessionUserAgent(ctx) ?: defaultUa
        val cookie = BilibiliAuth.sessionCookie(ctx)
        val map = mutableMapOf(
            "User-Agent" to ua,
            "Origin" to mainUrl,
            "Referer" to referer,
            "Accept" to "application/json, */*",
            "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8"
        )
        if (!cookie.isNullOrBlank()) map["Cookie"] = cookie
        return map
    }

    override val mainPage = mainPageOf(
        "home" to "Beranda Bstation (Trending)",
        "timeline" to "Jadwal Anime & Terbaru",
        "all:sub indo" to "Terbaru Sub Indo",
        "all:drama korea sub indo" to "Drama Korea",
        "all:drama china sub indo" to "Drama China",
        "all:film full movie sub indo" to "Film & Movie",
        "all:variety show sub indo" to "Variety & Acara",
        "all:donghua sub indo" to "Donghua",
        "all:musik mv" to "Musik & MV",
        "all:gaming" to "Gaming & Hiburan",
        "all:dokumenter" to "Dokumenter & Edukasi",
        "search:dub indo" to "Anime Dub Indonesia",
        "search:action" to "Anime Aksi",
        "search:fantasy" to "Anime Fantasi",
        "search:romance" to "Anime Romantis",
        "search:adventure" to "Anime Petualangan"
    )

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && !it.equals("null", true) }

    private fun toSearchResponse(obj: JSONObject): SearchResponse? {
        val seasonId = obj.str("season_id") ?: return null
        val title = obj.str("title") ?: return null
        val cover = obj.str("cover") ?: obj.str("vertical_cover")
        val url = "$mainUrl/id/play/$seasonId"
        return newAnimeSearchResponse(title, url, TvType.Anime) {
            this.posterUrl = cover
        }
    }

    private fun toUgcSearchResponse(obj: JSONObject): SearchResponse? {
        val aid = obj.str("aid") ?: return null
        val title = obj.str("title") ?: return null
        val cover = obj.str("cover")
        val url = "$mainUrl/id/video/$aid"
        return newMovieSearchResponse(title, url, TvType.Others) {
            this.posterUrl = cover
        }
    }

    private fun parseSearchV2Modules(dataObj: JSONObject): List<SearchResponse> {
        val items = mutableListOf<SearchResponse>()
        val modules = dataObj.optJSONArray("modules") ?: JSONArray()
        for (i in 0 until modules.length()) {
            val mod = modules.optJSONObject(i) ?: continue
            val modType = mod.optString("type").lowercase()
            val arr = mod.optJSONArray("items") ?: continue
            for (j in 0 until arr.length()) {
                val it = arr.optJSONObject(j) ?: continue
                when (modType) {
                    "ogv" -> toSearchResponse(it)?.let(items::add)
                    "ogv_subject" -> {
                        val seasons = it.optJSONArray("seasons") ?: continue
                        for (k in 0 until seasons.length()) {
                            seasons.optJSONObject(k)?.let(::toSearchResponse)?.let(items::add)
                        }
                    }
                    "ugc" -> toUgcSearchResponse(it)?.let(items::add)
                    else -> {
                        when {
                            !it.str("season_id").isNullOrBlank() -> toSearchResponse(it)?.let(items::add)
                            !it.str("aid").isNullOrBlank() -> toUgcSearchResponse(it)?.let(items::add)
                        }
                    }
                }
            }
        }
        return items.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data
        return when {
            data == "home" -> {
                if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val html = app.get(
                    "$mainUrl/id",
                    headers = apiHeaders("$mainUrl/id") - "Accept",
                    timeout = 20L
                ).text
                val doc = Jsoup.parse(html)
                val items = mutableListOf<SearchResponse>()
                for (card in doc.select("div.bstar-video-card")) {
                    val link = card.selectFirst("a.bstar-video-card__cover-link, a.bstar-video-card__title-text") ?: continue
                    val rawHref = link.attr("href").trim()
                    val img = card.selectFirst("img.bstar-image__img, img")
                    val poster = img?.attr("src")?.trim()?.takeIf { it.isNotBlank() }?.let {
                        if (it.startsWith("//")) "https:$it" else it
                    }
                    val title = card.selectFirst("a.bstar-video-card__title-text")?.text()?.trim()?.ifBlank { null }
                        ?: img?.attr("alt")?.trim()?.ifBlank { null }
                        ?: continue
                    val playId = Regex("""/id/play/(\d+)""").find(rawHref)?.groupValues?.getOrNull(1)
                    val videoId = Regex("""/id/video/(\d+)""").find(rawHref)?.groupValues?.getOrNull(1)
                    when {
                        playId != null -> items.add(
                            newAnimeSearchResponse(title, "$mainUrl/id/play/$playId", TvType.Anime) {
                                this.posterUrl = poster
                            }
                        )
                        videoId != null -> items.add(
                            newMovieSearchResponse(title, "$mainUrl/id/video/$videoId", TvType.Others) {
                                this.posterUrl = poster
                            }
                        )
                    }
                }
                if (items.isEmpty()) {
                    throw ErrorLoadingException("Beranda $name kosong dari server.")
                }
                newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = false)
            }
            data == "timeline" -> {
                if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val res = app.get(
                    "$apiUrl/v2/ogv/timeline?s_locale=id_ID&platform=web",
                    headers = apiHeaders(),
                    timeout = 20L
                )
                if (res.code != 200) throw ErrorLoadingException("$name timeline error (HTTP ${res.code}).")
                val days = JSONObject(res.text).optJSONObject("data")?.optJSONArray("items") ?: JSONArray()
                val items = mutableListOf<SearchResponse>()
                for (i in 0 until days.length()) {
                    val cards = days.optJSONObject(i)?.optJSONArray("cards") ?: continue
                    for (j in 0 until cards.length()) {
                        cards.optJSONObject(j)?.let { toSearchResponse(it) }?.let { items.add(it) }
                    }
                }
                newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = false)
            }
            data.startsWith("all:") -> {
                val kw = data.removePrefix("all:").trim()
                val encoded = URLEncoder.encode(kw, "UTF-8")
                val res = app.get(
                    "$apiUrl/v2/search_v2?s_locale=id_ID&platform=web&keyword=$encoded&pn=$page&ps=20",
                    headers = apiHeaders(),
                    timeout = 20L
                )
                if (res.code != 200) return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val dataObj = JSONObject(res.text).optJSONObject("data")
                    ?: return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val items = parseSearchV2Modules(dataObj)
                val hasNext = dataObj.optBoolean("has_next", false) && items.isNotEmpty()
                newHomePageResponse(request.name, items, hasNext = hasNext)
            }
            else -> {
                val kw = data.removePrefix("search:").trim()
                val encoded = URLEncoder.encode(kw, "UTF-8")
                val res = app.get(
                    "$apiUrl/v2/search_v2/anime?s_locale=id_ID&platform=web&keyword=$encoded&pn=$page&ps=20",
                    headers = apiHeaders(),
                    timeout = 20L
                )
                if (res.code != 200) return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val dataObj = JSONObject(res.text).optJSONObject("data")
                    ?: return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val arr = dataObj.optJSONArray("items") ?: JSONArray()
                val hasNext = dataObj.optBoolean("has_next", false)
                val items = mutableListOf<SearchResponse>()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { toSearchResponse(it) }?.let { items.add(it) }
                }
                newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = hasNext)
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val res = app.get(
            "$apiUrl/v2/search_v2?s_locale=id_ID&platform=web&keyword=$q&pn=1&ps=20",
            headers = apiHeaders(),
            timeout = 20L
        )
        if (res.code != 200) return emptyList()
        val dataObj = JSONObject(res.text).optJSONObject("data") ?: return emptyList()
        return parseSearchV2Modules(dataObj)
    }

    override suspend fun load(url: String): LoadResponse {
        val ugcAid = Regex("""/video/(\d+)""").find(url)?.groupValues?.getOrNull(1)
        if (ugcAid != null) {
            val pageUrl = "$mainUrl/id/video/$ugcAid"
            val html = runCatching {
                app.get(pageUrl, headers = apiHeaders(pageUrl) - "Accept", timeout = 20L).text
            }.getOrNull().orEmpty()
            val doc = Jsoup.parse(html)
            val rawTitle = doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
                ?.ifBlank { null }
                ?: doc.title().trim().ifBlank { null }
                ?: "Video $ugcAid"
            val title = rawTitle
                .replace(Regex("""\s*[|\-–]\s*(?:bilibili|Bstation)\s*$""", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifBlank { "Video $ugcAid" }
            val cover = doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()?.ifBlank { null }
            val desc = doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()?.ifBlank { null }
            val payload = JSONObject().put("aid", ugcAid).toString()
            return newMovieLoadResponse(title, pageUrl, TvType.Others, payload) {
                this.posterUrl = cover
                this.plot = desc
            }
        }

        val seasonId = Regex("""/play/(\d+)""").find(url)?.groupValues?.getOrNull(1)
            ?: throw ErrorLoadingException("ID konten $name tidak ditemukan.")
        val referer = "$mainUrl/id/play/$seasonId"

        val infoRes = app.get(
            "$apiUrl/v2/ogv/play/season_info?s_locale=id_ID&platform=web&season_id=$seasonId",
            headers = apiHeaders(referer),
            timeout = 20L
        )
        if (infoRes.code != 200) throw ErrorLoadingException("Detail $name gagal dimuat (HTTP ${infoRes.code}).")
        val season = JSONObject(infoRes.text).optJSONObject("data")?.optJSONObject("season")
            ?: throw ErrorLoadingException("Data season $name kosong.")

        val title = season.str("title") ?: "Season $seasonId"
        val cover = season.str("vertical_cover") ?: season.str("horizontal_cover")
        val plot = season.str("description")
        val area = season.str("area_names")
        val year = season.str("player_date")?.let {
            Regex("""\b((?:19|20)\d{2})\b""").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        val tags = mutableListOf<String>()
        season.optJSONArray("styles")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.str("title")?.let { tags.add(it) }
            }
        }

        val epRes = app.get(
            "$apiUrl/v2/ogv/play/episodes?s_locale=id_ID&platform=web&season_id=$seasonId",
            headers = apiHeaders(referer),
            timeout = 20L
        )
        val episodes = mutableListOf<Episode>()
        if (epRes.code == 200) {
            val sections = JSONObject(epRes.text).optJSONObject("data")?.optJSONArray("sections") ?: JSONArray()
            var seq = 1
            for (s in 0 until sections.length()) {
                val epArr = sections.optJSONObject(s)?.optJSONArray("episodes") ?: continue
                for (i in 0 until epArr.length()) {
                    val ep = epArr.optJSONObject(i) ?: continue
                    val epId = ep.str("episode_id") ?: continue
                    val shortTitle = ep.str("short_title_display") ?: "E$seq"
                    val longTitle = ep.str("long_title_display")
                    val epName = if (!longTitle.isNullOrBlank()) "$shortTitle - $longTitle" else shortTitle
                    val epNum = Regex("""(\d+)""").find(shortTitle)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: seq
                    val payload = JSONObject()
                        .put("season_id", seasonId)
                        .put("episode_id", epId)
                        .toString()
                    episodes.add(
                        newEpisode(payload) {
                            this.name = epName
                            this.season = 1
                            this.episode = epNum
                            this.posterUrl = ep.str("cover")
                        }
                    )
                    seq++
                }
            }
        }

        val response = newTvSeriesLoadResponse(title, "$mainUrl/id/play/$seasonId", TvType.Anime, episodes) {
            this.posterUrl = cover
            this.plot = plot
            this.year = year
            this.tags = tags
        }
        val hints = listOfNotNull(area)
        TmdbHelper.enrich(response, isMovie = false, hints = hints)
        return response
    }

    private fun xmlEsc(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun qualityOf(qn: Int): Int = when {
        qn >= 112 -> Qualities.P1080.value
        qn >= 80 -> Qualities.P1080.value
        qn >= 64 -> Qualities.P720.value
        qn >= 32 -> Qualities.P480.value
        qn >= 16 -> Qualities.P360.value
        else -> Qualities.Unknown.value
    }

    private fun buildDashMpd(
        durationMs: Long,
        videoObj: JSONObject,
        audioObj: JSONObject?
    ): String {
        val durSec = (durationMs.coerceAtLeast(1000L) / 1000.0)
        val vUrl = xmlEsc(videoObj.optString("url"))
        val vMime = xmlEsc(videoObj.optString("mime_type", "video/mp4"))
        val vCodecs = xmlEsc(videoObj.optString("codecs", "avc1.64001F"))
        val vWidth = videoObj.optInt("width", 852)
        val vHeight = videoObj.optInt("height", 480)
        val vBw = videoObj.optInt("bandwidth", 250000)
        val vSeg = videoObj.optJSONObject("segment_base")
        val vInit = xmlEsc(vSeg?.optString("range", "0-900") ?: "0-900")
        val vIdx = xmlEsc(vSeg?.optString("index_range", "901-3000") ?: "901-3000")

        val audioBlock = if (audioObj != null && audioObj.optString("url").startsWith("http")) {
            val aUrl = xmlEsc(audioObj.optString("url"))
            val aMime = xmlEsc(audioObj.optString("mime_type", "audio/mp4"))
            val aCodecs = xmlEsc(audioObj.optString("codecs", "mp4a.40.2"))
            val aBw = audioObj.optInt("bandwidth", 96000)
            val aSeg = audioObj.optJSONObject("segment_base")
            val aInit = xmlEsc(aSeg?.optString("range", "0-800") ?: "0-800")
            val aIdx = xmlEsc(aSeg?.optString("index_range", "801-3000") ?: "801-3000")
            """
            <AdaptationSet contentType="audio" mimeType="$aMime" segmentAlignment="true">
              <Representation id="a0" bandwidth="$aBw" codecs="$aCodecs">
                <BaseURL>$aUrl</BaseURL>
                <SegmentBase indexRange="$aIdx"><Initialization range="$aInit"/></SegmentBase>
              </Representation>
            </AdaptationSet>
            """.trimIndent()
        } else {
            ""
        }

        val mpd = """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT${durSec}S" minBufferTime="PT2S" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011">
              <Period>
                <AdaptationSet contentType="video" mimeType="$vMime" segmentAlignment="true">
                  <Representation id="v0" bandwidth="$vBw" codecs="$vCodecs" width="$vWidth" height="$vHeight">
                    <BaseURL>$vUrl</BaseURL>
                    <SegmentBase indexRange="$vIdx"><Initialization range="$vInit"/></SegmentBase>
                  </Representation>
                </AdaptationSet>
                $audioBlock
              </Period>
            </MPD>
        """.trimIndent()
        val encoded = Base64.encodeToString(mpd.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "data:application/dash+xml;base64,$encoded"
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val meta = JSONObject(data)
        val aid = meta.optString("aid")
        val seasonId = meta.optString("season_id")
        val epId = meta.optString("episode_id")
        val isUgc = aid.isNotBlank() && epId.isBlank()
        if (!isUgc && epId.isBlank()) throw ErrorLoadingException("ID episode/video $name kosong.")
        val referer = if (isUgc) "$mainUrl/id/video/$aid" else "$mainUrl/id/play/$seasonId/$epId"
        val hdr = apiHeaders(referer)

        // Ambil subtitle resmi (.ass, termasuk Bahasa Indonesia)
        runCatching {
            val subQuery = if (isUgc) {
                "$apiUrl/v2/subtitle?s_locale=id_ID&platform=web&aid=$aid"
            } else {
                "$apiUrl/v2/subtitle?s_locale=id_ID&platform=web&episode_id=$epId"
            }
            val subRes = app.get(subQuery, headers = hdr, timeout = 15L)
            if (subRes.code == 200) {
                val subData = JSONObject(subRes.text).optJSONObject("data")
                val arrays = listOfNotNull(
                    subData?.optJSONArray("subtitles"),
                    subData?.optJSONArray("video_subtitle")
                )
                for (subs in arrays) {
                    for (i in 0 until subs.length()) {
                        val s = subs.optJSONObject(i) ?: continue
                        val sUrl = s.str("url") ?: continue
                        val lang = s.str("lang") ?: s.str("lang_key") ?: "Subtitle"
                        subtitleCallback(newSubtitleFile(lang, sUrl))
                    }
                }
            }
        }

        val playQuery = if (isUgc) {
            "$apiUrl/playurl?s_locale=id_ID&platform=web&aid=$aid&qn=112&type=0&device=wap&tf=0&spm_id=bstar-web.ugc-video-detail.0.0&from_spm_id=bstar-web.homepage.0.0"
        } else {
            "$apiUrl/playurl?s_locale=id_ID&platform=web&ep_id=$epId&qn=112&type=0&device=wap&tf=0"
        }
        val playRes = app.get(playQuery, headers = hdr, timeout = 20L)
        if (playRes.code != 200) throw ErrorLoadingException("Gagal memuat stream $name (HTTP ${playRes.code}).")
        val root = JSONObject(playRes.text)
        val code = root.optInt("code", -1)
        if (code != 0) {
            val loggedIn = BilibiliAuth.sessionCookie(CommonActivity.activity) != null
            val hint = if (loggedIn) {
                "Episode mungkin memerlukan paket/wilayah tertentu pada akun Bstation kamu (code $code)."
            } else {
                "Episode ini memerlukan login akun Bstation lewat pengaturan plugin (⚙) (code $code)."
            }
            throw ErrorLoadingException(hint)
        }

        val playurl = root.optJSONObject("data")?.optJSONObject("playurl")
            ?: throw ErrorLoadingException("Data stream $name kosong.")
        val durationMs = playurl.optLong("duration", 0L)
        val audios = playurl.optJSONArray("audio_resource") ?: JSONArray()
        var bestAudio: JSONObject? = null
        var bestAudioBw = -1
        for (i in 0 until audios.length()) {
            val a = audios.optJSONObject(i) ?: continue
            if (!a.optString("url").startsWith("http")) continue
            val bw = a.optInt("bandwidth", 0)
            if (bw > bestAudioBw) {
                bestAudioBw = bw
                bestAudio = a
            }
        }

        val videos = playurl.optJSONArray("video") ?: JSONArray()
        val seenQuality = mutableSetOf<String>()
        var emitted = false
        val linkHeaders = mapOf(
            "User-Agent" to (BilibiliAuth.sessionUserAgent(CommonActivity.activity) ?: defaultUa),
            "Referer" to referer,
            "Origin" to mainUrl,
            "Accept" to "*/*"
        )
        for (i in 0 until videos.length()) {
            val entry = videos.optJSONObject(i) ?: continue
            val vr = entry.optJSONObject("video_resource") ?: continue
            val vUrl = vr.optString("url").trim()
            if (!vUrl.startsWith("http")) continue
            val codecId = vr.optInt("codec_id", 7)
            val qn = vr.optInt("quality", 32)
            val label = entry.optJSONObject("stream_info")?.str("desc_words") ?: "${qn}Q"
            val dedupKey = "$qn-$codecId"
            if (!seenQuality.add(dedupKey)) continue
            val codecTag = if (codecId == 12) "HEVC" else "AVC"
            val mpdDataUri = buildDashMpd(durationMs, vr, bestAudio)
            callback(
                newExtractorLink(
                    "Bstation",
                    "Bstation $label ($codecTag)",
                    mpdDataUri,
                    type = ExtractorLinkType.DASH
                ) {
                    this.quality = qualityOf(qn)
                    this.referer = referer
                    this.headers = linkHeaders
                }
            )
            emitted = true
        }
        if (!emitted) {
            throw ErrorLoadingException("Tidak ada stream tersedia untuk episode ini (coba login akun Bstation di pengaturan ⚙).")
        }
        return true
    }
}
