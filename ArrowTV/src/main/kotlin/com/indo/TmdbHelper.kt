package com.indo

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.app
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Suntikan metadata TMDB bersama untuk plugin Nonton Indo.
 *
 * Aturan pencocokan ketat (film A tidak boleh berisi film B):
 * kandidat TMDB hanya dipakai bila judul ternormalisasi sama persis
 * dengan judul situs (atau judul aslinya) DAN tahunnya cocok bila
 * tahun situs diketahui (selisih 1 tahun ditoleransi hanya untuk
 * series (!isMovie) dan hanya bila kandidat judul-persisnya tunggal,
 * karena tahun musim bisa beda dari tahun tayang pertama; untuk film
 * tahun harus sama persis). Ragu = tidak menempel apa pun.
 *
 * Hanya mengisi field yang kosong/miskin, tidak menimpa data situs
 * yang sudah bagus, dan tidak menyentuh jalur putar.
 *
 * Kunci API di bawah adalah kunci yang sama dengan yang sudah ada di
 * repo asal (LayarAsia) dan bawaan CloudStream, bukan kunci pribadi.
 * Ganti satu baris ini bila suatu saat memakai kunci khusus.
 */
data class TmdbMetadata(
    val tmdbId: Int,
    val title: String?,
    val plot: String?,
    val posterUrl: String?,
    val backgroundPosterUrl: String?,
    val voteAverage: Double,
    val actors: List<ActorData>,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val duration: Int? = null,
    val director: String? = null,
    val trailerUrl: String? = null,
    val replaceArtwork: Boolean = false
)

object TmdbHelper {
    private const val API_KEY = "e6333b32409e02a4a6eba6fb7ff866bb"
    private const val BASE_URL = "https://api.themoviedb.org/3"
    private const val IMG_W500 = "https://image.tmdb.org/t/p/w500"
    private const val IMG_W780 = "https://image.tmdb.org/t/p/w780"
    private const val IMG_W1280 = "https://image.tmdb.org/t/p/w1280"

    private val cache = ConcurrentHashMap<String, TmdbMetadata>()
    private val missCache = ConcurrentHashMap.newKeySet<String>()

    /** Isi field kosong pada [response] dari TMDB bila cocok ketat. */
    suspend fun enrich(response: LoadResponse, isMovie: Boolean, hints: List<String> = emptyList()) {
        try {
            val meta = getMetadata(response.name, isMovie, response.year, originHint(hints + response.tags.orEmpty()))
            if (meta == null) {
                // Tidak cocok ketat = jangan tempel apa pun; sinopsis
                // situs yang boilerplate tetap dibuang agar tidak
                // menampilkan teks ngaco/SEO.
                if (isPoorPlot(response.plot)) response.plot = null
                return
            }
            if (isPlaceholder(response.posterUrl) ||
                (meta.replaceArtwork && !meta.posterUrl.isNullOrBlank())
            ) response.posterUrl = meta.posterUrl
            if (isPlaceholder(response.backgroundPosterUrl) ||
                (meta.replaceArtwork && !meta.backgroundPosterUrl.isNullOrBlank())
            ) {
                response.backgroundPosterUrl = meta.backgroundPosterUrl
            }
            // Sinopsis TMDB adalah utama: bila cocok ketat dan
            // sinopsisnya ada, ia menggantikan sinopsis situs.
            // Sinopsis situs hanya cadangan bila TMDB tidak ada;
            // boilerplate situs dibuang walau TMDB kosong.
            if (!meta.plot.isNullOrBlank()) {
                response.plot = meta.plot
            } else if (isPoorPlot(response.plot)) {
                response.plot = null
            }
            if ((response.score == null || response.score == Score.from10(0.0)) &&
                meta.voteAverage > 0
            ) {
                response.score = Score.from10(meta.voteAverage)
            }
            if (response.year == null) response.year = meta.year
            // Tag genre TMDB adalah utama bila cocok ketat: tag
            // situs sering tercampur network/negara/nama pemain
            // judul lain. Ragu (tidak cocok) = tidak menempel.
            if (meta.genres.isNotEmpty()) {
                response.tags = meta.genres
            }
            if (response.duration == null) response.duration = meta.duration
            if (meta.replaceArtwork && meta.actors.isNotEmpty()) {
                response.actors = meta.actors
            } else if (response.actors.isNullOrEmpty() && meta.actors.isNotEmpty()) {
                response.actors = meta.actors
            } else if (!meta.director.isNullOrBlank() &&
                response.actors.orEmpty().none { it.actor.name == meta.director }
            ) {
                // Sutradara tetap ditambah walau pemain dari situs.
                response.actors = response.actors.orEmpty() +
                    ActorData(actor = Actor(meta.director, null), roleString = "Sutradara")
            }
            // Cuplikan TMDB adalah utama: trailer situs bisa saja
            // trailer film lain, jadi bila cocok ketat trailer TMDB
            // menggantikannya, bukan sekadar mengisi yang kosong.
            if (!meta.trailerUrl.isNullOrBlank()) {
                response.trailers.clear()
                response.trailers.add(TrailerData(meta.trailerUrl, null, false))
            }
            response.syncData["tmdb"] = meta.tmdbId.toString()
            if (!isMovie && response is TvSeriesLoadResponse) {
                enrichEpisodes(response, meta.tmdbId)
            }
        } catch (_: Exception) {
            // Metadata tambahan tidak boleh menggagalkan load.
        }
    }

    private val posterCache = ConcurrentHashMap<String, String>()

    /**
     * Poster kartu home/search: hanya kartu yang posternya kosong/
     * placeholder (atau, bila [replaceHostContains] diisi, posternya
     * berasal dari host itu — mis. host di balik challenge yang
     * gambarnya ditolak pemuat gambar) yang dicarikan poster TMDB.
     * Pencocokan tetap ketat judul persis + tahun dari nama kartu;
     * ragu = poster lama dipertahankan. Request dibatasi paralel
     * dan total waktunya agar home tidak melambat.
     */
    suspend fun enrichCards(
        items: List<SearchResponse>,
        replaceHostContains: String? = null
    ) {
        val targets = items.filter { item ->
            isPlaceholder(item.posterUrl) ||
                (replaceHostContains != null &&
                    item.posterUrl?.contains(replaceHostContains, ignoreCase = true) == true)
        }.take(24)
        if (targets.isEmpty()) return
        val semaphore = Semaphore(4)
        withTimeoutOrNull(9_000L) {
            coroutineScope {
                targets.map { item ->
                    async {
                        semaphore.withPermit {
                            runCatching {
                                val year = (item as? MovieSearchResponse)?.year
                                    ?: (item as? TvSeriesSearchResponse)?.year ?: Regex("""\b(19\d{2}|20\d{2})\b""")
                                    .find(item.name)?.groupValues?.getOrNull(1)?.toIntOrNull()
                                val poster = posterFor(
                                    item.name, item.type == TvType.Movie, year
                                )
                                if (!poster.isNullOrBlank()) {
                                    item.posterUrl = poster
                                    item.posterHeaders = null
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }

    private suspend fun posterFor(title: String, isMovie: Boolean, year: Int?): String? {
        val clean = cleanTitle(title)
        if (clean.isBlank() || normalize(clean).isBlank()) return null
        val key = "${if (isMovie) "movie" else "tv"}|${normalize(clean)}|${year ?: 0}"
        posterCache[key]?.let { return it }
        cache[key]?.posterUrl?.let { posterCache[key] = it; return it }
        val type = if (isMovie) "movie" else "tv"
        for (language in listOf("id-ID", "en-US")) {
            val yearParam = if (year != null) {
                if (isMovie) "&year=$year" else "&first_air_date_year=$year"
            } else ""
            val url = "$BASE_URL/search/$type?api_key=$API_KEY" +
                "&query=${URLEncoder.encode(clean, "UTF-8")}$yearParam&language=$language"
            val resp = runCatching { app.get(url, timeout = 8L) }.getOrNull() ?: continue
            if (resp.code != 200) continue
            val candidate = pickStrict(
                JSONObject(resp.text).optJSONArray("results"), normalize(clean), year, isMovie
            ) ?: continue
            val path = candidate.optString("poster_path").ifBlank { null } ?: continue
            if (!validPath(path)) continue
            val poster = "$IMG_W500$path"
            if (posterCache.size > 500) posterCache.clear()
            posterCache[key] = poster
            return poster
        }
        return null
    }

    private val seasonCache = ConcurrentHashMap<String, Map<Int, JSONObject>>()

    /**
     * Sinopsis/judul/poster/durasi per episode dari TMDB, dipasang
     * hanya bila nomor season+episode cocok persis. Sinopsis episode
     * TMDB menggantikan punya situs; ragu/beda nomor tidak ditempel.
     * Satu request per season, di-cache per series.
     */
    private suspend fun enrichEpisodes(response: TvSeriesLoadResponse, tmdbId: Int) {
        val seasons = response.episodes.mapNotNull { it.season }.distinct()
        for (season in seasons) {
            val byNumber = seasonEpisodes(tmdbId, season) ?: continue
            for (ep in response.episodes) {
                if (ep.season != season) continue
                val num = ep.episode ?: continue
                val tmdbEp = byNumber[num] ?: continue
                tmdbEp.optString("overview").ifBlank { null }?.let { ep.description = it }
                tmdbEp.optString("name").ifBlank { null }?.let { ep.name = it }
                tmdbEp.optString("still_path").ifBlank { null }?.let {
                    if (validPath(it)) ep.posterUrl = "$IMG_W500$it"
                }
                tmdbEp.optInt("runtime", 0).takeIf { it > 0 }?.let { ep.runTime = it }
            }
        }
    }

    private suspend fun seasonEpisodes(tmdbId: Int, season: Int): Map<Int, JSONObject>? {
        val key = "$tmdbId|$season"
        seasonCache[key]?.let { return it }
        return try {
            fun parse(text: String): MutableMap<Int, JSONObject> {
                val map = mutableMapOf<Int, JSONObject>()
                val arr = JSONObject(text).optJSONArray("episodes") ?: return map
                for (i in 0 until arr.length()) {
                    val ep = arr.optJSONObject(i) ?: continue
                    val num = ep.optInt("episode_number", 0)
                    if (num > 0) map[num] = ep
                }
                return map
            }
            val idResp = app.get(
                "$BASE_URL/tv/$tmdbId/season/$season?api_key=$API_KEY&language=id-ID"
            )
            if (idResp.code != 200) return null
            val map = parse(idResp.text)
            if (map.values.any { it.optString("overview").isBlank() }) {
                val enResp = app.get(
                    "$BASE_URL/tv/$tmdbId/season/$season?api_key=$API_KEY&language=en-US"
                )
                if (enResp.code == 200) {
                    for ((num, enEp) in parse(enResp.text)) {
                        val cur = map[num]
                        if (cur == null) {
                            map[num] = enEp
                        } else if (cur.optString("overview").isBlank() &&
                            enEp.optString("overview").isNotBlank()
                        ) {
                            cur.put("overview", enEp.optString("overview"))
                        }
                    }
                }
            }
            if (seasonCache.size > 200) seasonCache.clear()
            seasonCache[key] = map
            map
        } catch (_: Exception) {
            null
        }
    }

    // Petunjuk negara dari situs (tag network/negara, mis. "South
    // Korea"/"COUPANG TV") membedakan judul sama beda negara:
    // Family Matters Korea (Coupang) vs Family Matters Kuwait.
    private fun originHint(hints: List<String>): String? {
        val text = hints.joinToString(" ").lowercase()
        val map = listOf(
            "south korea" to "KR", "korea selatan" to "KR", "coupang" to "KR",
            "kuwait" to "KW", "japan" to "JP", "jepang" to "JP",
            "china" to "CN", "tiongkok" to "CN", "thailand" to "TH",
            "indonesia" to "ID", "united states" to "US", "amerika" to "US",
            "united kingdom" to "GB", "philippines" to "PH", "filipina" to "PH",
            "india" to "IN", "taiwan" to "TW", "hong kong" to "HK",
            "malaysia" to "MY", "vietnam" to "VN", "turkey" to "TR", "turki" to "TR"
        )
        return map.firstOrNull { it.first in text }?.second
    }

    suspend fun getMetadata(
        title: String, isMovie: Boolean, year: Int?, originHint: String? = null
    ): TmdbMetadata? {
        // Musim dari judul situs ("Good Partner Season 2" tahun
        // 2026): tahun situs adalah tahun musim itu, bukan tahun
        // tayang pertama series-nya (2024). Tanpa ini pencocokan
        // tahun gagal total dan metadata tidak pernah menempel.
        val season = if (isMovie) null else
            Regex("""(?i)\bseason\s*(\d{1,2})\b""").find(title)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("""(?i)\bs(\d{1,2})\s*e\d{1,3}\b""").find(title)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
        val cleanTitle = cleanTitle(title)
        // Judul yang ternormalisasi kosong (hanya tanda baca/simbol)
        // tidak boleh dicocokkan: semua kandidat kosong akan terlihat sama.
        if (cleanTitle.isBlank() || normalize(cleanTitle).isBlank()) return null
        val cacheKey = "${if (isMovie) "movie" else "tv"}|${normalize(cleanTitle)}|${year ?: 0}|s${season ?: 0}|${originHint ?: ""}"
        cache[cacheKey]?.let { return it }
        if (cacheKey in missCache) return null

        val result = try {
            fetchMetadata(cleanTitle, isMovie, year, season, originHint)
        } catch (_: Exception) {
            // Kegagalan jaringan/parsing bukan bukti tidak ada kandidat:
            // jangan simpan sebagai miss agar percobaan berikutnya bisa
            // mencoba lagi, bukan terkunci null selamanya.
            return null
        }
        if (cache.size > 500) cache.clear()
        if (missCache.size > 500) missCache.clear()
        if (result != null) cache[cacheKey] = result else missCache.add(cacheKey)
        return result
    }

    private suspend fun fetchMetadata(
        title: String,
        isMovie: Boolean,
        year: Int?,
        season: Int? = null,
        originHint: String? = null
    ): TmdbMetadata? {
        val type = if (isMovie) "movie" else "tv"
        val wanted = normalize(title)

        var candidate: JSONObject? = null
        var seasonMatched = false
        // Musim >=2 didahulukan: judul sama beda negara bisa tayang
        // pertama pada tahun yang sama dengan musim judul ini
        // (Family Matters Kuwait S1 2026 vs Korea S2 2026). Yang
        // musim ke-N-nya tayang tahun situs adalah judulnya.
        if (!isMovie && season != null && season >= 2 && year != null) {
            candidate = seasonCandidate(title, wanted, season, year, originHint)
            seasonMatched = candidate != null
        }
        // Cari di id-ID dulu (sinopsis Indonesia), lalu en-US.
        for (language in if (candidate == null) listOf("id-ID", "en-US") else emptyList()) {
            val yearParam = if (year != null) {
                if (isMovie) "&year=$year" else "&first_air_date_year=$year"
            } else ""
            val searchUrl = "$BASE_URL/search/$type?api_key=$API_KEY" +
                "&query=${URLEncoder.encode(title, "UTF-8")}$yearParam&language=$language"
            val searchResp = app.get(searchUrl)
            if (searchResp.code != 200) throw IllegalStateException("TMDB HTTP ${searchResp.code}")
            val results = JSONObject(searchResp.text).optJSONArray("results")
            candidate = pickStrict(results, wanted, year, isMovie, originHint)
            if (candidate != null) break
            // Tahun situs kadang tahun musim/posting; coba sekali tanpa
            // filter tahun, tapi pencocokan ketat tetap berlaku penuh.
            if (year != null) {
                val noYearUrl = "$BASE_URL/search/$type?api_key=$API_KEY" +
                    "&query=${URLEncoder.encode(title, "UTF-8")}&language=$language"
                val noYearResp = app.get(noYearUrl)
                if (noYearResp.code != 200) throw IllegalStateException("TMDB HTTP ${noYearResp.code}")
                val noYearResults = JSONObject(noYearResp.text).optJSONArray("results")
                candidate = pickStrict(noYearResults, wanted, year, isMovie, originHint)
                if (candidate != null) break
            }
        }
        val first = candidate ?: return null
        val tmdbId = first.optInt("id", 0)
        if (tmdbId == 0) return null

        // Detail + credits + videos dalam satu panggilan.
        val detailUrl = "$BASE_URL/$type/$tmdbId?api_key=$API_KEY&language=id-ID" +
            "&append_to_response=credits,videos&include_video_language=id,en,null"
        val detailResp = app.get(detailUrl)
        if (detailResp.code != 200) throw IllegalStateException("TMDB HTTP ${detailResp.code}")
        val detail = JSONObject(detailResp.text)

        var plot = detail.optString("overview").ifBlank { null }
            ?: first.optString("overview").ifBlank { null }
        if (plot.isNullOrBlank()) {
            val enUrl = "$BASE_URL/$type/$tmdbId?api_key=$API_KEY&language=en-US"
            val enResp = app.get(enUrl)
            if (enResp.code == 200) {
                plot = JSONObject(enResp.text).optString("overview").ifBlank { null }
            }
        }

        val posterPath = detail.optString("poster_path").ifBlank { null }
            ?: first.optString("poster_path").ifBlank { null }
        val backdropPath = detail.optString("backdrop_path").ifBlank { null }
            ?: first.optString("backdrop_path").ifBlank { null }

        val genres = mutableListOf<String>()
        detail.optJSONArray("genres")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }
                    ?.let { genres.add(it) }
            }
        }

        val duration = if (isMovie) {
            detail.optInt("runtime", 0).takeIf { it > 0 }
        } else {
            detail.optJSONArray("episode_run_time")?.optInt(0, 0)?.takeIf { it > 0 }
        }

        val credits = detail.optJSONObject("credits")
        val actors = mutableListOf<ActorData>()
        credits?.optJSONArray("cast")?.let { cast ->
            for (i in 0 until minOf(cast.length(), 15)) {
                val c = cast.optJSONObject(i) ?: continue
                val actorName = c.optString("name").ifBlank { null } ?: continue
                val profilePath = c.optString("profile_path").ifBlank { null }
                actors.add(
                    ActorData(
                        actor = Actor(
                            actorName,
                            if (validPath(profilePath)) "$IMG_W500$profilePath" else null
                        ),
                        roleString = c.optString("character").ifBlank { null }
                    )
                )
            }
        }
        var director: String? = null
        credits?.optJSONArray("crew")?.let { crew ->
            for (i in 0 until crew.length()) {
                val c = crew.optJSONObject(i) ?: continue
                if (c.optString("job") == "Director") {
                    director = c.optString("name").ifBlank { null }
                    if (director != null) break
                }
            }
        }
        if (director == null) {
            detail.optJSONArray("created_by")?.optJSONObject(0)
                ?.optString("name")?.ifBlank { null }?.let { director = it }
        }
        director?.let { name ->
            if (actors.none { it.actor.name == name }) {
                actors.add(ActorData(actor = Actor(name, null), roleString = "Sutradara"))
            }
        }

        var trailerUrl: String? = null
        detail.optJSONObject("videos")?.optJSONArray("results")?.let { videos ->
            var fallback: String? = null
            for (i in 0 until videos.length()) {
                val v = videos.optJSONObject(i) ?: continue
                if (v.optString("site") != "YouTube") continue
                val key = v.optString("key").ifBlank { null } ?: continue
                val url = "https://www.youtube.com/watch?v=$key"
                if (v.optString("type") == "Trailer" && v.optBoolean("official", false)) {
                    trailerUrl = url
                    break
                }
                if (fallback == null && v.optString("type") == "Trailer") fallback = url
                if (fallback == null) fallback = url
            }
            if (trailerUrl == null) trailerUrl = fallback
        }

        if (trailerUrl == null) {
            // append_to_response kadang tidak membawa videos untuk
            // bahasa id; coba endpoint videos en-US lalu tanpa bahasa.
            for (langParam in listOf("&language=en-US", "")) {
                val vResp = runCatching {
                    app.get("$BASE_URL/$type/$tmdbId/videos?api_key=$API_KEY$langParam")
                }.getOrNull() ?: continue
                if (vResp.code != 200) continue
                val arr = JSONObject(vResp.text).optJSONArray("results") ?: continue
                var fb: String? = null
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    if (v.optString("site") != "YouTube") continue
                    val key = v.optString("key").ifBlank { null } ?: continue
                    val url = "https://www.youtube.com/watch?v=$key"
                    if (v.optString("type") == "Trailer" && v.optBoolean("official", false)) {
                        trailerUrl = url; break
                    }
                    if (fb == null && v.optString("type") == "Trailer") fb = url
                    if (fb == null) fb = url
                }
                if (trailerUrl == null) trailerUrl = fb
                if (trailerUrl != null) break
            }
        }

        val releaseYear = (detail.optString("release_date").ifBlank { null }
            ?: detail.optString("first_air_date").ifBlank { null })
            ?.take(4)?.toIntOrNull()

        return TmdbMetadata(
            tmdbId = tmdbId,
            title = detail.optString("title").ifBlank { null }
                ?: detail.optString("name").ifBlank { null },
            plot = plot,
            posterUrl = if (validPath(posterPath)) "$IMG_W780$posterPath" else null,
            backgroundPosterUrl = if (validPath(backdropPath)) "$IMG_W1280$backdropPath" else null,
            voteAverage = detail.optDouble("vote_average", first.optDouble("vote_average", 0.0)),
            actors = actors,
            year = releaseYear,
            genres = genres,
            duration = duration,
            director = director,
            trailerUrl = trailerUrl,
            replaceArtwork = seasonMatched
        )
    }

    private suspend fun seasonCandidate(
        title: String, wanted: String, season: Int, year: Int, originHint: String?
    ): JSONObject? {
        val searchUrl = "$BASE_URL/search/tv?api_key=$API_KEY" +
            "&query=${URLEncoder.encode(title, "UTF-8")}&language=en-US"
        val searchResp = app.get(searchUrl)
        if (searchResp.code != 200) return null
        val results = JSONObject(searchResp.text).optJSONArray("results") ?: return null
        val exact = mutableListOf<JSONObject>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val names = listOf(item.optString("name"), item.optString("original_name"))
            if (names.none { it.isNotBlank() && normalize(it) == wanted }) continue
            if (originHint != null) {
                val countries = item.optJSONArray("origin_country")
                val ok = countries != null && (0 until countries.length())
                    .any { countries.optString(it) == originHint }
                if (!ok) continue
            }
            exact.add(item)
        }
        val matches = mutableListOf<JSONObject>()
        for (item in exact) {
            val id = item.optInt("id", 0)
            if (id == 0) continue
            val detailResp = runCatching {
                app.get("$BASE_URL/tv/$id?api_key=$API_KEY&language=en-US")
            }.getOrNull() ?: continue
            if (detailResp.code != 200) continue
            val seasons = JSONObject(detailResp.text).optJSONArray("seasons") ?: continue
            var hit = false
            for (i in 0 until seasons.length()) {
                val sObj = seasons.optJSONObject(i) ?: continue
                if (sObj.optInt("season_number", -1) != season) continue
                val airYear = sObj.optString("air_date").take(4).toIntOrNull() ?: continue
                if (kotlin.math.abs(airYear - year) <= 1) hit = true
            }
            if (hit) matches.add(item)
        }
        return if (matches.size == 1) matches[0] else null
    }

    /**
     * Pilih kandidat hanya bila judul ternormalisasi sama persis dan
     * tahun cocok. Tanpa tahun situs: hanya bila kandidat judul-persis
     * tepat satu. Selain itu null (jangan tempel).
     */
    private fun pickStrict(
        results: JSONArray?,
        wantedNormalized: String,
        year: Int?,
        isMovie: Boolean,
        originHint: String? = null
    ): JSONObject? {
        if (results == null || results.length() == 0) return null
        if (wantedNormalized.isBlank()) return null
        val exact = mutableListOf<JSONObject>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val names = listOf(
                item.optString("title"),
                item.optString("name"),
                item.optString("original_title"),
                item.optString("original_name")
            )
            if (names.any {
                    it.isNotBlank() && normalize(it).isNotBlank() &&
                        normalize(it) == wantedNormalized
                }) {
                exact.add(item)
            }
        }
        if (exact.isEmpty()) return null
        // Negara asal bertentangan dengan petunjuk situs = judul lain.
        val filtered = if (originHint == null) exact else exact.filter { item ->
            val countries = item.optJSONArray("origin_country")
            countries == null || countries.length() == 0 ||
                (0 until countries.length()).any { countries.optString(it) == originHint }
        }
        if (filtered.isEmpty()) return null
        exact.clear(); exact.addAll(filtered)
        if (year == null) return if (exact.size == 1) exact[0] else null

        fun candidateYear(item: JSONObject): Int? =
            (item.optString("release_date").ifBlank { null }
                ?: item.optString("first_air_date").ifBlank { null })
                ?.take(4)?.toIntOrNull()

        val sameYear = exact.filter { candidateYear(it) == year }
        if (sameYear.size == 1) return sameYear[0]
        if (sameYear.size > 1) return null
        // Selisih 1 tahun hanya untuk series dan hanya bila kandidat
        // judul-persis tunggal (tahun musim vs tahun tayang pertama).
        // Film tahunnya harus sama persis.
        if (!isMovie && exact.size == 1) {
            val cy = candidateYear(exact[0])
            if (cy != null && kotlin.math.abs(cy - year) == 1) return exact[0]
        }
        return null
    }

    private fun cleanTitle(title: String): String = title
        .replace(Regex("""(?i)^(?:nonton|download|streaming|watch)\s+(?:film|movie|series|drama)?\s*"""), "")
        .replace(Regex("""(?i)\s+(?:full\s+movie|full\s+episode|episode\s+\d+.*|ep\s*\d+.*)$"""), "")
        .replace(Regex("""(?i)\s+(?:720p|1080p|480p|360p|4k|uhd|hdr|remux|proper|repack)\b.*$"""), "")
        .replace(Regex("""(?i)\s*[-|:]\s*(?:subtitle|sub)\s+indonesia.*$"""), "")
        .replace(Regex("""(?i)\bseason\s*\d+.*$"""), "")
        .replace(Regex("""(?i)\bs\d{1,2}\s*e\d{1,3}\b.*$"""), "")
        .replace(Regex("""\s*\(\d{4}\).*$"""), "")
        .replace(Regex("""(?i)\s+(?:subtitle|sub)\s+indonesia.*$"""), "")
        .replace(Regex("""(?i)\s+(?:bluray|web-?dl|webrip|hdrip|dvdrip|hdtv)\b.*$"""), "")
        .replace(Regex("""(?i)^movie\s+"""), "")
        .trim()
        .trim('-', ':', ' ')

    private fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("""\p{Mn}+"""), "")
        .lowercase()
        .replace("&", " and ")
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
        .replace(Regex("""\s+"""), " ")

    // Sinopsis situs yang boilerplate SEO/generik dianggap kosong:
    // teks semacam itu panjangnya bisa >40 huruf sehingga aturan lama
    // tidak pernah menggantinya dengan sinopsis TMDB.
    private fun isPoorPlot(plot: String?): Boolean {
        if (plot.isNullOrBlank()) return true
        val p = plot.trim()
        if (p.length < 80) return true
        val lower = p.lowercase()
        val boilerplate = listOf(
            "memuat pemutar", "loading player", "nonton film", "nonton movie",
            "download film", "streaming film", "subtitle indonesia gratis",
            "sub indo gratis", "film ini menceritakan tentang seorang",
            "the post ", "appeared first on", "sinopsis belum tersedia",
            "belum ada sinopsis", "tidak ada sinopsis", "satu ruang. banyak cerita",
            "klik tombol play", "pilih server", "server streaming",
            "ditonton secara gratis", "nonton streaming", "movie terbaru sub indo"
        )
        if (boilerplate.any { it in lower }) return true
        // Teks yang isinya cuma judul + tahun + embel-embel situs.
        if (Regex("""(?i)^(nonton|download|streaming)\b.*\b(sub\s*indo|subtitle indonesia)\b.*$""")
                .matches(p.replace("\n", " "))
        ) return true
        return false
    }

    private fun isPlaceholder(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val u = url.lowercase()
        return u.startsWith("data:") || listOf(
            "placeholder", "no-image", "noimage", "blank.", "1x1",
            "spinner", "loading", "lazy"
        ).any { it in u }
    }

    private fun validPath(path: String?): Boolean =
        !path.isNullOrBlank() && path != "null"
}
