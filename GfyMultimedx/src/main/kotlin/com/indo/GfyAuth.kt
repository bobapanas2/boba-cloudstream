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
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Login OTP email GfyMultimedx.
 *
 * Alur situs (terbukti 19 Des 2026): POST /akun/masuk dengan email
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

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36",
        "Referer" to "$MAIN_URL/"
    )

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
            val page = app.get("$MAIN_URL/akun/masuk", headers = headers)
            val token = csrfToken(page.text)
                ?: return Result.failure(IllegalStateException("Formulir login tidak ditemukan. Situs mungkin berubah."))
            val resp = app.post(
                "$MAIN_URL/akun/masuk",
                headers = headers + mapOf("Referer" to "$MAIN_URL/akun/masuk"),
                cookies = page.cookies,
                data = mapOf("_token" to token, "email" to email)
            )
            val merged = page.cookies.toMutableMap().apply { putAll(resp.cookies) }
            when {
                resp.url.contains("/akun/otp") -> {
                    prefs(context).edit()
                        .putString(KEY_PENDING_COOKIE, cookieString(merged))
                        .putString(KEY_PENDING_EMAIL, email)
                        .apply()
                    Result.success("Kode OTP terkirim ke $email. Periksa kotak masuk dan folder spam, lalu masukkan 6 angkanya di bawah. Kode berlaku 10 menit.")
                }
                resp.text.contains("validation.email") ->
                    Result.failure(IllegalArgumentException("Alamat email tidak valid menurut situs."))
                resp.document.select("form[data-traffic-verification]").isNotEmpty() ->
                    Result.failure(IllegalStateException("Situs meminta verifikasi anti-bot. Coba lagi sebentar lagi."))
                else ->
                    Result.failure(IllegalStateException("Kode OTP gagal dikirim. Coba lagi, jeda kirim ulang minimal 60 detik."))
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
            val page = app.get(
                "$MAIN_URL/akun/otp",
                headers = headers + mapOf("Referer" to "$MAIN_URL/akun/masuk"),
                cookies = pending
            )
            if (page.url.contains("/akun/masuk")) {
                return Result.failure(IllegalStateException("Sesi permintaan kode sudah kedaluwarsa. Minta kode baru."))
            }
            val token = csrfToken(page.text)
                ?: return Result.failure(IllegalStateException("Formulir kode tidak ditemukan. Minta kode baru."))
            val cookies = pending.toMutableMap().apply { putAll(page.cookies) }
            val resp = app.post(
                "$MAIN_URL/akun/otp",
                headers = headers + mapOf("Referer" to "$MAIN_URL/akun/otp"),
                cookies = cookies,
                data = mapOf("_token" to token, "code" to code)
            )
            val merged = cookies.toMutableMap().apply { putAll(resp.cookies) }
            if (resp.url.contains("/akun/otp")) {
                return Result.failure(IllegalArgumentException("Kode salah, kedaluwarsa, atau batas percobaan habis. Minta kode baru bila perlu."))
            }
            // Buktikan sesi benar-benar membuka halaman terproteksi.
            val profile = app.get(
                "$MAIN_URL/akun/profil",
                headers = headers,
                cookies = merged
            )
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
                val profile = app.get("$MAIN_URL/akun/profil", headers = headers, cookies = session)
                val token = csrfToken(profile.text)
                if (token != null) {
                    val cookies = session.toMutableMap().apply { putAll(profile.cookies) }
                    app.post(
                        "$MAIN_URL/akun/keluar",
                        headers = headers + mapOf("Referer" to "$MAIN_URL/akun/profil"),
                        cookies = cookies,
                        data = mapOf("_token" to token)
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

        layout.addView(status)
        layout.addView(emailInput)
        layout.addView(sendButton)
        layout.addView(codeInput)
        layout.addView(verifyButton)
        layout.addView(logoutButton)
        layout.addView(note)
        refreshStatus()

        AlertDialog.Builder(context)
            .setTitle("GfyMultimedx — Login OTP")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }
}
