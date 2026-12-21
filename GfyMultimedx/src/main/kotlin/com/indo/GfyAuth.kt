package com.indo

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Login GfyMultimedx lewat halaman situs asli.
 *
 * Situs mewajibkan login untuk detail/putar, katalog bebas tanpa
 * login. Pengguna menyelesaikan login (termasuk kode yang dikirim
 * situs ke email) langsung di halaman situs dalam WebView, lalu
 * cookie sesi dari WebView disimpan dan dipakai plugin untuk
 * detail/putar. Tidak ada form login bawaan plugin.
 */
object GfyAuth {
    private const val MAIN_URL = "https://gfymultimedx.online"
    private const val ACCOUNT_URL = "https://gfymultimedx.online/akun/profil"
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_SESSION = "gfy_session_cookie"
    private const val KEY_SESSION_UA = "gfy_session_ua"
    private const val KEY_SAVED_AT = "gfy_session_saved_at"

    // Kunci lama dari form login bawaan yang sudah dihapus.
    private val LEGACY_KEYS = listOf(
        "gfy_email", "gfy_pending_cookie", "gfy_pending_email", "gfy_pending_token"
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

    /** UA WebView saat login; cookie anti-bot terikat UA ini. */
    fun sessionUserAgent(context: Context?): String? {
        if (context == null) return null
        return try {
            prefs(context).getString(KEY_SESSION_UA, null)?.ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun savedAt(context: Context): Long =
        try {
            prefs(context).getLong(KEY_SAVED_AT, 0L)
        } catch (_: Exception) {
            0L
        }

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
            val editor = prefs(context).edit()
                .remove(KEY_SESSION)
                .remove(KEY_SESSION_UA)
                .remove(KEY_SAVED_AT)
            LEGACY_KEYS.forEach { editor.remove(it) }
            editor.apply()
        } catch (_: Exception) {
        }
    }

    private fun statusText(context: Context): String {
        val raw = sessionCookie(context) ?: return "Status: belum login."
        val count = parseCookies(raw).size
        val hasLaravel = parseCookies(raw).containsKey("laravel-session")
        val at = savedAt(context)
        val whenText = if (at > 0L) {
            " sejak " + SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
                .format(Date(at))
        } else {
            ""
        }
        val extra = if (hasLaravel) " ($count cookie, sesi aktif)" else " ($count cookie)"
        return "Status: sudah login$whenText$extra."
    }

    /**
     * Ambil ringkasan akun (email, nama/status/paket/masa aktif) langsung dari
     * halaman resmi /akun/profil memakai sesi lokal perangkat. Password dan nilai
     * mentah cookie tidak pernah dibaca, disimpan, atau ditampilkan.
     */
    private fun fetchAccountSummary(context: Context, onResult: (String) -> Unit) {
        val cookie = sessionCookie(context)
        if (cookie.isNullOrBlank()) {
            onResult("Belum login.")
            return
        }
        val ua = sessionUserAgent(context)
            ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        val handler = Handler(Looper.getMainLooper())
        Thread {
            val summary = try {
                val conn = (URL(ACCOUNT_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Cookie", cookie)
                    setRequestProperty("User-Agent", ua)
                    setRequestProperty("Referer", "$MAIN_URL/")
                    setRequestProperty("Accept", "text/html,application/xhtml+xml")
                }
                val code = conn.responseCode
                val finalUrl = conn.url?.toString().orEmpty()
                val body = runCatching {
                    (if (code in 200..399) conn.inputStream else conn.errorStream)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                conn.disconnect()

                if (finalUrl.contains("/akun/masuk", ignoreCase = true) ||
                    code in 401..403
                ) {
                    "Info akun: sesi sudah habis atau perlu login ulang (HTTP $code)."
                } else {
                    val doc = Jsoup.parse(body)
                    doc.select("script, style, nav, footer, input[type=password]").remove()
                    val text = doc.body()?.text().orEmpty()
                    val email = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
                        .find(text)?.value
                    val lines = doc.select("p, li, div, span, td, th, h1, h2, h3, h4, h5, strong, small")
                        .map { it.ownText().ifBlank { it.text() }.trim() }
                        .filter { it.length in 3..120 }
                        .distinct()
                    val keywords = listOf(
                        "premium", "vip", "aktif", "berakhir", "expired",
                        "masa aktif", "sisa", "paket", "langganan", "hari",
                        "status", "member", "nama", "akun", "kuota", "perangkat"
                    )
                    val matched = lines.filter { line ->
                        val lower = line.lowercase()
                        !lower.contains("password") && !lower.contains("kata sandi") &&
                            keywords.any { it in lower }
                    }.take(6)
                    buildString {
                        append("Info akun (dari /akun/profil):")
                        if (!email.isNullOrBlank()) append("\n• Email: ").append(email)
                        if (matched.isNotEmpty()) {
                            matched.forEach { append("\n• ").append(it) }
                        } else if (email.isNullOrBlank()) {
                            append("\n• Sesi aktif (HTTP ").append(code)
                                .append("). Tekan \"Buka halaman akun\" untuk melihat detail lengkap.")
                        }
                        append("\n• Password & cookie mentah: tidak ditampilkan demi keamanan.")
                    }
                }
            } catch (e: Exception) {
                "Info akun gagal dimuat: ${e.message ?: "koneksi bermasalah"}."
            }
            handler.post { onResult(summary) }
        }.start()
    }

    /** Dialog pengaturan plugin: login halaman situs, info akun, status, keluar. */
    fun showSettings(context: Context) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val status = TextView(context)
        val accountInfo = TextView(context).apply {
            setPadding(0, pad / 2, 0, pad / 2)
        }
        val loginButton = Button(context).apply {
            text = "Login lewat halaman situs"
        }
        val refreshAccountButton = Button(context).apply {
            text = "Cek info akun"
        }
        val openAccountButton = Button(context).apply {
            text = "Buka halaman akun"
        }
        val logoutButton = Button(context).apply {
            text = "Keluar / hapus sesi"
        }
        val note = TextView(context).apply {
            setPadding(0, pad / 2, 0, 0)
            text = "Login dilakukan langsung di halaman situs GfyMultimedx, " +
                "termasuk memasukkan kode yang dikirim situs ke emailmu. " +
                "Sesudah masuk, tekan \"Sudah login, simpan sesi\". " +
                "Tanpa login, katalog tetap bisa dibuka; detail dan putar wajib login. " +
                "Bila sesi kedaluwarsa, login ulang lewat tombol di atas."
        }

        fun loadAccountIfLoggedIn() {
            if (sessionCookie(context) != null) {
                accountInfo.visibility = View.VISIBLE
                accountInfo.text = "Memuat info akun dari gfymultimedx.online..."
                fetchAccountSummary(context) { summary ->
                    accountInfo.text = summary
                }
            } else {
                accountInfo.visibility = View.GONE
                accountInfo.text = ""
            }
        }

        fun refreshStatus(message: String? = null) {
            status.text = message ?: statusText(context)
            val vis = if (sessionCookie(context) != null) View.VISIBLE else View.GONE
            refreshAccountButton.visibility = vis
            openAccountButton.visibility = vis
            logoutButton.visibility = vis
        }

        loginButton.setOnClickListener {
            showWebLogin(context) { message ->
                refreshStatus(message)
                loadAccountIfLoggedIn()
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        refreshAccountButton.setOnClickListener {
            loadAccountIfLoggedIn()
        }
        openAccountButton.setOnClickListener {
            showAccountWebView(context)
        }
        logoutButton.setOnClickListener {
            clearSession(context)
            val message = "Sudah keluar. Sesi login di perangkat ini dihapus."
            refreshStatus(message)
            loadAccountIfLoggedIn()
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }

        layout.addView(status)
        layout.addView(accountInfo)
        layout.addView(loginButton)
        layout.addView(refreshAccountButton)
        layout.addView(openAccountButton)
        layout.addView(logoutButton)
        layout.addView(note)
        refreshStatus()
        loadAccountIfLoggedIn()

        AlertDialog.Builder(context)
            .setTitle("GfyMultimedx — Akun & Login")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showAccountWebView(context: Context) {
        val webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        sessionCookieMap(context).forEach { (k, v) ->
            cm.setCookie(MAIN_URL, "$k=$v; Path=/")
        }
        cm.flush()
        val desiredHeight = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
        val container = FrameLayout(context).apply {
            addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    desiredHeight
                )
            )
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("Akun GfyMultimedx")
            .setView(container)
            .setNegativeButton("Tutup", null)
            .create()
        dialog.setOnDismissListener { webView.destroy() }
        dialog.show()
        dialog.window?.let { win ->
            win.clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            )
            @Suppress("DEPRECATION")
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        webView.loadUrl(ACCOUNT_URL)
    }

    /**
     * Login di WebView situs asli: pengguna menyelesaikan login
     * langsung di halaman situs, lalu cookie sesi dari WebView
     * disimpan untuk plugin.
     */
    fun showWebLogin(context: Context, onDone: (String) -> Unit) {
        val webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            isFocusable = true
            isFocusableInTouchMode = true
            setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP -> {
                        if (!v.hasFocus()) v.requestFocus()
                    }
                }
                false
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        // Beri tinggi eksplisit agar input tetap nyaman terlihat saat keyboard muncul.
        val desiredHeight = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
        val container = FrameLayout(context).apply {
            addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    desiredHeight
                )
            )
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("Login GfyMultimedx di halaman situs")
            .setView(container)
            .setPositiveButton("Sudah login, simpan sesi", null)
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnDismissListener { webView.destroy() }
        dialog.show()
        // AlertDialog tanpa EditText bawaan menandai window dengan FLAG_NOT_FOCUSABLE /
        // FLAG_ALT_FOCUSABLE_IM sehingga keyboard Android tidak mau muncul di input WebView.
        dialog.window?.let { win ->
            win.clearFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            )
            @Suppress("DEPRECATION")
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        webView.requestFocus(View.FOCUS_DOWN)
        // Cookie laravel-session juga ada untuk pengunjung anonim,
        // jadi verifikasi dulu halaman benar-benar sudah masuk
        // (bukan halaman masuk, ada penanda keluar/akun) sebelum
        // sesi disimpan; belum masuk = dialog tetap terbuka.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val cookies = CookieManager.getInstance().getCookie(MAIN_URL)
            val url = webView.url.orEmpty()
            if (cookies.isNullOrBlank() || !cookies.contains("laravel-session") ||
                url.contains("/akun/masuk")
            ) {
                Toast.makeText(
                    context,
                    "Belum terdeteksi masuk. Selesaikan login di halaman situs dulu.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            webView.evaluateJavascript(
                "(function(){var t=document.body?document.body.innerText:'';" +
                    "return /keluar|logout|profil|akun saya/i.test(t);})()"
            ) { result ->
                if (result == "true") {
                    val editor = prefs(context).edit()
                        .putString(KEY_SESSION, cookies)
                        .putString(KEY_SESSION_UA, webView.settings.userAgentString ?: "")
                        .putLong(KEY_SAVED_AT, System.currentTimeMillis())
                    LEGACY_KEYS.forEach { editor.remove(it) }
                    editor.apply()
                    dialog.dismiss()
                    onDone("Sesi login dari halaman situs tersimpan. Detail dan putar sekarang terbuka.")
                } else {
                    Toast.makeText(
                        context,
                        "Belum terdeteksi masuk. Selesaikan login sampai halaman akun/beranda terbuka.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        webView.loadUrl("$MAIN_URL/akun/masuk")
    }
}
