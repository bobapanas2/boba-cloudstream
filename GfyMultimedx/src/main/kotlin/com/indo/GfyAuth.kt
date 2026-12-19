package com.indo

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Login OTP email GfyMultimedx.
 *
 * Alur situs: POST /akun/masuk dengan email
 * mengirim kode 6 angka ke email (berlaku 10 menit, maksimal 5
 * percobaan, kirim ulang jeda 60 detik), lalu POST /akun/otp dengan
 * kode itu membuat sesi login (cookie laravel-session). Akun dibuat
 * otomatis setelah kode benar, tanpa password.
 *
 * Sesi disimpan di SharedPreferences plugin dan dipakai otomatis
 * untuk detail/putar. Cookie pra-login disimpan terpisah selama
 * menunggu kode, karena verifikasi harus memakai sesi yang sama
 * dengan permintaan kode.
 */
object GfyAuth {
    private const val MAIN_URL = "https://gfymultimedx.online"
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_SESSION = "gfy_session_cookie"
    private const val KEY_EMAIL = "gfy_email"
    private const val KEY_PENDING_COOKIE = "gfy_pending_cookie"
    private const val KEY_PENDING_EMAIL = "gfy_pending_email"
    private const val KEY_PENDING_TOKEN = "gfy_pending_token"

    // Tanpa User-Agent kustom: bila situs memasang verifikasi
    // Cloudflare, cookie clearance WebView terikat UA perangkat.
    private val headers = mapOf(
        "Referer" to "$MAIN_URL/",
        "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8"
    )

    // Jalur biasa dulu; bila tertahan verifikasi anti-bot/Cloudflare
    // atau jaringan gagal, ulangi lewat CloudflareKiller yang
    // diserialkan. Tanpa ini permintaan kode di sebagian jaringan
    // langsung gagal menghubungi situs.
    private val cfKiller = CloudflareKiller()
    private val cfMutex = Mutex()

    // Cookie anti-bot (cf_clearance dll.) hanya hidup di killer;
    // ikutkan ke sesi tersimpan agar langkah berikutnya tidak mulai
    // dari nol dan menabrak verifikasi lagi.
    private fun killerCookies(): Map<String, String> =
        cfKiller.savedCookies["gfymultimedx.online"] ?: emptyMap()

    private fun mergedCookies(
        vararg maps: Map<String, String>
    ): MutableMap<String, String> {
        val merged = killerCookies().toMutableMap()
        maps.forEach { merged.putAll(it) }
        return merged
    }

    // Hanya challenge tepi Cloudflare (403/503) yang membuktikan
    // origin belum memproses permintaan. Form verifikasi situs pada
    // respons 200 berarti permintaan SUDAH diproses; mengulang POST
    // akan mengirim kode dua kali / kena jeda dan membuang sesi.
    private fun isEdgeChallenge(resp: NiceResponse): Boolean =
        resp.code in listOf(403, 503) && isChallenge(resp.text)

    private fun isChallenge(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("just a moment") ||
            lower.contains("challenges.cloudflare.com") ||
            lower.contains("cf-chl") ||
            lower.contains("data-traffic-verification")
    }

    private suspend fun getPage(
        url: String,
        cookies: Map<String, String> = emptyMap(),
        referer: String = "$MAIN_URL/"
    ): NiceResponse {
        val reqHeaders = headers + mapOf("Referer" to referer)
        val plain = try {
            app.get(url, headers = reqHeaders, cookies = cookies, timeout = 30L)
        } catch (_: Exception) {
            null
        }
        if (plain != null && !isEdgeChallenge(plain)) return plain
        val solved = cfMutex.withLock {
            app.get(url, headers = reqHeaders, cookies = cookies, interceptor = cfKiller, timeout = 60L)
        }
        if (isChallenge(solved.text)) {
            throw IllegalStateException("Situs meminta verifikasi anti-bot. Coba lagi sebentar lagi.")
        }
        return solved
    }

    private suspend fun postForm(
        url: String,
        data: Map<String, String>,
        cookies: Map<String, String>,
        referer: String
    ): NiceResponse {
        val reqHeaders = headers + mapOf("Referer" to referer, "Origin" to MAIN_URL)
        val plain = try {
            app.post(url, headers = reqHeaders, cookies = cookies, data = data, timeout = 30L)
        } catch (e: Exception) {
            // POST mungkin sudah diproses server sebelum timeout;
            // mengulang bisa mengirim kode dua kali. Lempar apa adanya.
            throw IllegalStateException(
                "Permintaan ke situs terputus (${e.message}). " +
                    "Bila kode sudah masuk email, langsung masukkan kodenya."
            )
        }
        if (!isEdgeChallenge(plain)) return plain
        val solved = cfMutex.withLock {
            app.post(
                url, headers = reqHeaders, cookies = cookies, data = data,
                interceptor = cfKiller, timeout = 60L
            )
        }
        if (isChallenge(solved.text)) {
            throw IllegalStateException("Situs meminta verifikasi anti-bot. Coba lagi sebentar lagi.")
        }
        return solved
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun sessionCookie(context: Context?): String? {
        if (context == null) return null
        return try {
            prefs(context).getString(KEY_SESSION, null)?.ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    fun sessionCookieMap(context: Context?): Map<String, String> =
        parseCookies(sessionCookie(context))

    fun storedEmail(context: Context): String? =
        prefs(context).getString(KEY_EMAIL, null)?.ifBlank { null }
            ?: prefs(context).getString(KEY_PENDING_EMAIL, null)?.ifBlank { null }

    private fun parseCookies(raw: String?): MutableMap<String, String> {
        val map = mutableMapOf<String, String>()
        raw?.split(';')?.forEach { part ->
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) map[kv[0].trim()] = kv[1].trim()
        }
        return map
    }

    private fun cookieString(map: Map<String, String>): String =
        map.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** Perbarui cookie sesi tersimpan dari respons situs (rotasi sesi). */
    fun mergeSessionCookies(context: Context?, fresh: Map<String, String>) {
        if (context == null || fresh.isEmpty()) return
        val current = parseCookies(sessionCookie(context))
        if (current.isEmpty()) return
        current.putAll(fresh)
        try {
            prefs(context).edit().putString(KEY_SESSION, cookieString(current)).apply()
        } catch (_: Exception) {
        }
    }

    fun clearSession(context: Context?) {
        if (context == null) return
        try {
            prefs(context).edit()
                .remove(KEY_SESSION)
                .remove(KEY_PENDING_COOKIE)
                .remove(KEY_PENDING_EMAIL)
                .apply()
        } catch (_: Exception) {
        }
    }

    private fun csrfToken(html: String): String? =
        Regex("""name="_token"\s+value="([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
            ?: Regex("""value="([^"]+)"[^>]*name="_token"""").find(html)?.groupValues?.getOrNull(1)

    /** Minta kode OTP dikirim ke email. Mengembalikan pesan untuk pengguna. */
    suspend fun requestOtp(context: Context, emailRaw: String): Result<String> {
        val email = emailRaw.trim()
        if (!email.contains('@') || !email.substringAfter('@').contains('.')) {
            return Result.failure(IllegalArgumentException("Alamat email tidak valid."))
        }
        return try {
            val page = getPage("$MAIN_URL/akun/masuk")
            val token = csrfToken(page.text)
                ?: return Result.failure(IllegalStateException("Formulir login tidak ditemukan. Situs mungkin berubah."))
            // Simpan sesi pending SEBELUM POST: kode yang terkirim
            // tidak boleh kehilangan sesinya walau respons gagal.
            prefs(context).edit()
                .putString(KEY_PENDING_COOKIE, cookieString(mergedCookies(page.cookies)))
                .putString(KEY_PENDING_EMAIL, email)
                .apply()
            val resp = postForm(
                "$MAIN_URL/akun/masuk",
                data = mapOf("_token" to token, "email" to email),
                cookies = mergedCookies(page.cookies),
                referer = "$MAIN_URL/akun/masuk"
            )
            val merged = mergedCookies(page.cookies, resp.cookies)
            when {
                resp.url.contains("/akun/otp") -> {
                    // Simpan token formulir OTP dari halaman hasil
                    // redirect ini juga: verifikasi tidak boleh GET
                    // /akun/otp lagi karena GET ulang bisa merotasi
                    // sesi/token dan membuat kode yang benar ditolak.
                    prefs(context).edit()
                        .putString(KEY_PENDING_COOKIE, cookieString(merged))
                        .putString(KEY_PENDING_EMAIL, email)
                        .putString(KEY_PENDING_TOKEN, csrfToken(resp.text) ?: "")
                        .apply()
                    Result.success("Kode OTP terkirim ke $email. Periksa kotak masuk dan folder spam, lalu masukkan 6 angkanya di bawah. Kode berlaku 10 menit.")
                }
                resp.text.contains("validation.email") ->
                    Result.failure(IllegalArgumentException("Alamat email tidak valid menurut situs."))
                resp.code == 419 ->
                    Result.failure(IllegalStateException("Sesi formulir kedaluwarsa (419). Tekan kirim kode sekali lagi."))
                resp.code == 429 || resp.text.contains("terlalu sering", ignoreCase = true) ->
                    Result.failure(IllegalStateException("Permintaan kode terlalu sering. Tunggu 60 detik; bila kode sebelumnya sudah masuk email, langsung masukkan kodenya."))
                resp.document.select("form[data-traffic-verification]").isNotEmpty() ->
                    Result.failure(IllegalStateException("Situs meminta verifikasi anti-bot. Bila kode sudah masuk email, langsung masukkan kodenya."))
                else ->
                    Result.failure(IllegalStateException("Kode OTP gagal dikirim (HTTP ${resp.code}). Bila kode sudah masuk email, langsung masukkan kodenya."))
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Gagal menghubungi situs: ${e.message ?: "jaringan bermasalah"}"))
        }
    }

    /** Verifikasi kode OTP dan simpan sesi login. */
    suspend fun verifyOtp(context: Context, codeRaw: String): Result<String> {
        val code = codeRaw.trim()
        if (!code.matches(Regex("""\d{6}"""))) {
            return Result.failure(IllegalArgumentException("Kode OTP harus 6 angka."))
        }
        val pending = parseCookies(prefs(context).getString(KEY_PENDING_COOKIE, null))
        val email = prefs(context).getString(KEY_PENDING_EMAIL, null)
        if (pending.isEmpty() || email.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Minta kode OTP dulu dengan emailmu, baru masukkan kodenya."))
        }
        return try {
            // Pakai token + cookie persis dari respons permintaan
            // kode, tanpa GET /akun/otp ulang (browser asli juga
            // langsung POST dari halaman hasil redirect). GET hanya
            // cadangan bila token tersimpan kosong.
            val savedToken = prefs(context).getString(KEY_PENDING_TOKEN, null)
            val page = if (savedToken.isNullOrBlank()) {
                getPage("$MAIN_URL/akun/otp", pending, "$MAIN_URL/akun/masuk")
            } else {
                null
            }
            if (page != null && page.url.contains("/akun/masuk")) {
                prefs(context).edit().remove(KEY_PENDING_COOKIE).apply()
                return Result.failure(IllegalStateException("Sesi permintaan kode sudah kedaluwarsa. Minta kode baru."))
            }
            val token = savedToken?.ifBlank { null } ?: page?.let { csrfToken(it.text) }
                ?: return Result.failure(IllegalStateException("Formulir kode tidak ditemukan. Minta kode baru."))
            val cookies = mergedCookies(pending, page?.cookies ?: emptyMap())
            val resp = postForm(
                "$MAIN_URL/akun/otp",
                data = mapOf("_token" to token, "code" to code),
                cookies = cookies,
                referer = "$MAIN_URL/akun/otp"
            )
            val merged = mergedCookies(cookies, resp.cookies)
            if (resp.code == 419) {
                return Result.failure(IllegalStateException("Sesi verifikasi tidak nyambung (419). Tekan verifikasi sekali lagi; bila tetap gagal, minta kode baru."))
            }
            if (resp.code == 429) {
                return Result.failure(IllegalStateException("Terlalu banyak percobaan (429). Tunggu sebentar lalu coba lagi."))
            }
            if (resp.url.contains("/akun/otp")) {
                return Result.failure(IllegalArgumentException("Kode salah, kedaluwarsa, atau batas percobaan habis. Minta kode baru bila perlu."))
            }
            // Buktikan sesi benar-benar membuka halaman terproteksi.
            val profile = getPage("$MAIN_URL/akun/profil", merged)
            if (profile.url.contains("/akun/masuk")) {
                return Result.failure(IllegalStateException("Login belum diterima situs. Minta kode baru dan coba lagi."))
            }
            merged.putAll(profile.cookies)
            prefs(context).edit()
                .putString(KEY_SESSION, cookieString(merged))
                .putString(KEY_EMAIL, email)
                .remove(KEY_PENDING_COOKIE)
                .remove(KEY_PENDING_EMAIL)
                .apply()
            Result.success("Login berhasil sebagai $email. Detail dan putar GfyMultimedx sekarang terbuka.")
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Gagal menghubungi situs: ${e.message ?: "jaringan bermasalah"}"))
        }
    }

    /** Keluar dari akun dan hapus sesi tersimpan. */
    suspend fun logout(context: Context): Result<String> {
        val session = sessionCookieMap(context)
        try {
            if (session.isNotEmpty()) {
                val profile = getPage("$MAIN_URL/akun/profil", session)
                val token = csrfToken(profile.text)
                if (token != null) {
                    val cookies = session.toMutableMap().apply { putAll(profile.cookies) }
                    postForm(
                        "$MAIN_URL/akun/keluar",
                        data = mapOf("_token" to token),
                        cookies = cookies,
                        referer = "$MAIN_URL/akun/profil"
                    )
                }
            }
        } catch (_: Exception) {
            // Sesi lokal tetap dihapus walau situs tidak terjangkau.
        }
        clearSession(context)
        return Result.success("Sudah keluar. Sesi login di perangkat ini dihapus.")
    }

    /** Dialog pengaturan plugin: login OTP, status, dan keluar. */
    fun showSettings(context: Context) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val status = TextView(context)
        val emailInput = EditText(context).apply {
            hint = "Alamat email"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(storedEmail(context) ?: "")
        }
        val sendButton = Button(context).apply { text = "Kirim kode OTP" }
        val codeInput = EditText(context).apply {
            hint = "Kode OTP 6 angka"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val verifyButton = Button(context).apply { text = "Verifikasi & masuk" }
        val logoutButton = Button(context).apply { text = "Keluar / ganti akun" }
        val webLoginButton = Button(context).apply {
            text = "Login manual lewat halaman situs (bila OTP di sini gagal)"
        }
        val note = TextView(context).apply {
            text = "Akun dibuat otomatis setelah kode benar, tanpa password. " +
                "Jangan bagikan kode OTP kepada siapa pun. " +
                "Tanpa login, katalog tetap bisa dibuka; detail dan putar wajib login."
        }

        fun refreshStatus(message: String? = null) {
            val email = storedEmail(context)
            status.text = message ?: if (sessionCookie(context) != null) {
                "Status: sudah login${if (email != null) " sebagai $email" else ""}."
            } else {
                "Status: belum login."
            }
            logoutButton.visibility =
                if (sessionCookie(context) != null) android.view.View.VISIBLE else android.view.View.GONE
        }

        fun runTask(task: suspend () -> Result<String>) {
            sendButton.isEnabled = false
            verifyButton.isEnabled = false
            logoutButton.isEnabled = false
            status.text = "Memproses…"
            CoroutineScope(Dispatchers.Main).launch {
                val result = withContext(Dispatchers.IO) { task() }
                sendButton.isEnabled = true
                verifyButton.isEnabled = true
                logoutButton.isEnabled = true
                val message = result.fold(
                    onSuccess = { it },
                    onFailure = { it.message ?: "Terjadi kesalahan." }
                )
                refreshStatus(message)
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }

        sendButton.setOnClickListener {
            runTask { requestOtp(context, emailInput.text.toString()) }
        }
        verifyButton.setOnClickListener {
            runTask { verifyOtp(context, codeInput.text.toString()) }
        }
        logoutButton.setOnClickListener {
            runTask { logout(context) }
        }
        webLoginButton.setOnClickListener {
            showWebLogin(context) { message -> refreshStatus(message) }
        }

        layout.addView(status)
        layout.addView(emailInput)
        layout.addView(sendButton)
        layout.addView(codeInput)
        layout.addView(verifyButton)
        layout.addView(logoutButton)
        layout.addView(webLoginButton)
        layout.addView(note)
        refreshStatus()

        AlertDialog.Builder(context)
            .setTitle("GfyMultimedx — Login OTP")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }

    /**
     * Login manual di WebView situs asli: pengguna memasukkan email
     * dan kode OTP langsung di halaman situs, lalu cookie sesi dari
     * WebView disimpan untuk plugin. Jalur cadangan bila alur OTP
     * bawaan tertahan anti-bot.
     */
    fun showWebLogin(context: Context, onDone: (String) -> Unit) {
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        val dialog = AlertDialog.Builder(context)
            .setTitle("Login GfyMultimedx di halaman situs")
            .setView(webView)
            .setPositiveButton("Sudah login, simpan sesi") { _, _ ->
                val cookies = CookieManager.getInstance().getCookie(MAIN_URL)
                if (!cookies.isNullOrBlank() && cookies.contains("laravel-session")) {
                    prefs(context).edit()
                        .putString(KEY_SESSION, cookies)
                        .remove(KEY_PENDING_COOKIE)
                        .remove(KEY_PENDING_EMAIL)
                        .apply()
                    onDone("Sesi login dari halaman situs tersimpan. Detail dan putar sekarang terbuka.")
                } else {
                    onDone("Cookie sesi belum ditemukan. Selesaikan login di halaman situs sampai masuk, lalu coba lagi.")
                }
            }
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnDismissListener { webView.destroy() }
        dialog.show()
        webView.loadUrl("$MAIN_URL/akun/masuk")
    }
}
