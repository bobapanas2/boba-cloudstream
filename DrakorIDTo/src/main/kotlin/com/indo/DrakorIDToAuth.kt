package com.indo

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.jsoup.Jsoup
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Login akun DrakorID To (drakorid.to) langsung di halaman situs asli.
 *
 * Pengguna login sendiri di WebView perangkat (email/password tidak pernah
 * disentuh atau disimpan plugin). Hanya cookie sesi WebView & User-Agent
 * yang disimpan lokal di SharedPreferences agar pemutaran mengikuti hak
 * akun pengguna sendiri (tanpa melewati batas login/kuota server).
 */
object DrakorIDToAuth {
    private const val MAIN_URL = "https://drakorid.to"
    private const val LOGIN_URL = "https://drakorid.to/login.html"
    private const val ACCOUNT_URL = "https://drakorid.to/akun.html"
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_SESSION = "drakoridto_session_cookie"
    private const val KEY_SESSION_UA = "drakoridto_session_ua"
    private const val KEY_SAVED_AT = "drakoridto_session_saved_at"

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
        val map = LinkedHashMap<String, String>()
        raw?.split(';')?.forEach { part ->
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2 && kv[0].isNotBlank()) map[kv[0].trim()] = kv[1].trim()
        }
        return map
    }

    private fun cookieString(map: Map<String, String>): String =
        map.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** Gabungkan cookie rotasi dari respons situs tanpa menimpa cookie auth dengan nilai kosong. */
    fun mergeSessionCookies(context: Context?, fresh: Map<String, String>) {
        if (context == null || fresh.isEmpty()) return
        val current = parseCookies(sessionCookie(context))
        if (current.isEmpty()) return
        var changed = false
        for ((k, v) in fresh) {
            if (k.isBlank() || v.isBlank() || v.equals("deleted", true)) continue
            if (k.startsWith("streaming-", ignoreCase = true)) continue
            if (current[k] != v) {
                current[k] = v
                changed = true
            }
        }
        if (changed) {
            try {
                prefs(context).edit().putString(KEY_SESSION, cookieString(current)).apply()
            } catch (_: Exception) {
            }
        }
    }

    fun clearSession(context: Context?) {
        if (context == null) return
        try {
            prefs(context).edit()
                .remove(KEY_SESSION)
                .remove(KEY_SESSION_UA)
                .remove(KEY_SAVED_AT)
                .apply()
            // Hapus hanya cookie domain drakorid.to agar sesi plugin lain aman.
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie(MAIN_URL).orEmpty()
            for (part in raw.split(";")) {
                val name = part.substringBefore("=").trim()
                if (name.isNotBlank()) {
                    cm.setCookie(MAIN_URL, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
                }
            }
            cm.flush()
        } catch (_: Exception) {
        }
    }

    private fun statusText(context: Context): String {
        val raw = sessionCookie(context) ?: return "Status: belum login (guest dibatasi 1x/hari, 360p)."
        val count = parseCookies(raw).size
        val hasPhpSess = parseCookies(raw).containsKey("PHPSESSID")
        val at = savedAt(context)
        val whenText = if (at > 0L) {
            " sejak " + SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
                .format(Date(at))
        } else {
            ""
        }
        val extra = if (hasPhpSess) " ($count cookie, PHPSESSID OK)" else " ($count cookie)"
        return "Status: sudah login$whenText$extra."
    }

    /**
     * Ambil ringkasan akun (email, status/paket, masa aktif/sisa premium)
     * langsung dari halaman resmi /akun.html memakai sesi lokal perangkat.
     * Password sengaja tidak pernah dibaca, disimpan, atau ditampilkan.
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

                if (finalUrl.contains("/login", ignoreCase = true) ||
                    body.contains("name=\"password\"", ignoreCase = true) && body.contains("login", ignoreCase = true)
                ) {
                    "Info akun: sesi sudah habis / perlu login ulang."
                } else {
                    val doc = Jsoup.parse(body)
                    // Buang elemen skrip/gaya & input password agar aman.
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
                        "masa aktif", "sisa", "paket", "langganan", "hari", "status", "member"
                    )
                    val matched = lines.filter { line ->
                        val lower = line.lowercase()
                        !lower.contains("password") && !lower.contains("kata sandi") &&
                            keywords.any { it in lower }
                    }.take(6)
                    buildString {
                        append("Info akun (dari /akun.html):")
                        if (!email.isNullOrBlank()) append("\n• Email: ").append(email)
                        if (matched.isNotEmpty()) {
                            matched.forEach { append("\n• ").append(it) }
                        } else if (email.isNullOrBlank()) {
                            append("\n• Sesi aktif (HTTP ").append(code)
                                .append("). Tekan \"Buka halaman akun\" untuk melihat detail lengkap.")
                        }
                        append("\n• Password: tidak disimpan/ditampilkan demi keamanan.")
                    }
                }
            } catch (e: Exception) {
                "Info akun gagal dimuat: ${e.message ?: "koneksi bermasalah"}."
            }
            handler.post { onResult(summary) }
        }.start()
    }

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
            text = "Cek info akun & sisa premium"
        }
        val openAccountButton = Button(context).apply {
            text = "Buka halaman akun"
        }
        val logoutButton = Button(context).apply {
            text = "Keluar / hapus sesi"
        }
        val note = TextView(context).apply {
            setPadding(0, pad / 2, 0, 0)
            text = "Login dilakukan langsung di halaman resmi drakorid.to lewat WebView perangkat ini. " +
                "Password tidak pernah disentuh, disimpan, atau ditampilkan. " +
                "Gunakan login resmi di tiap perangkat sesuai ketentuan paket akunmu. " +
                "Bila sesi habis, login ulang lewat tombol di atas."
        }

        fun loadAccountIfLoggedIn() {
            if (sessionCookie(context) != null) {
                accountInfo.visibility = android.view.View.VISIBLE
                accountInfo.text = "Memuat info akun dari drakorid.to..."
                fetchAccountSummary(context) { summary ->
                    accountInfo.text = summary
                }
            } else {
                accountInfo.visibility = android.view.View.GONE
                accountInfo.text = ""
            }
        }

        fun refreshStatus(message: String? = null) {
            status.text = message ?: statusText(context)
            val loggedIn = sessionCookie(context) != null
            val vis = if (loggedIn) android.view.View.VISIBLE else android.view.View.GONE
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
            val message = "Sudah keluar. Sesi drakorid.to di perangkat ini dihapus."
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
            .setTitle("DrakorID — Akun & Login")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun isAllowedNavHost(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val host = uri?.host?.lowercase().orEmpty()
        return host == "drakorid.to" ||
            host.endsWith(".drakorid.to") ||
            host == "challenges.cloudflare.com" ||
            host.endsWith(".cloudflare.com") ||
            host.startsWith("accounts.google.") ||
            host.endsWith(".google.com") ||
            host.endsWith(".gstatic.com")
    }

    private fun createConfiguredWebView(context: Context): WebView =
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.userAgentString = settings.userAgentString
                ?.replace("; wv", "")
                ?.replace(Regex("""Version/\d+\.\d+\s*"""), "")
                ?.trim()
                ?: settings.userAgentString
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return !isAllowedNavHost(request?.url)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val uri = url?.let { runCatching { Uri.parse(it) }.getOrNull() }
                    return !isAllowedNavHost(uri)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    runCatching { CookieManager.getInstance().flush() }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean = false
            }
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

    private fun buildWebContainer(
        context: Context,
        webView: WebView,
        homeUrl: String,
        homeLabel: String
    ): LinearLayout {
        val navBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                Button(context).apply {
                    text = "←"
                    setOnClickListener { if (webView.canGoBack()) webView.goBack() }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                Button(context).apply {
                    text = "→"
                    setOnClickListener { if (webView.canGoForward()) webView.goForward() }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                Button(context).apply {
                    text = "↻"
                    setOnClickListener { webView.reload() }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                Button(context).apply {
                    text = homeLabel
                    setOnClickListener { webView.loadUrl(homeUrl) }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f)
            )
        }
        val desiredHeight = (context.resources.displayMetrics.heightPixels * 0.58f).toInt()
        val webFrame = FrameLayout(context).apply {
            addView(
                webView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredHeight)
            )
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(navBar)
            addView(webFrame)
        }
    }

    private fun attachDialogWebViewFixes(dialog: AlertDialog, webView: WebView) {
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && webView.canGoBack()) {
                webView.goBack()
                true
            } else {
                false
            }
        }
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
    }

    private fun showAccountWebView(context: Context) {
        val webView = createConfiguredWebView(context)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        sessionCookieMap(context).forEach { (k, v) ->
            cm.setCookie(MAIN_URL, "$k=$v; Path=/")
        }
        cm.flush()
        val dialog = AlertDialog.Builder(context)
            .setTitle("Akun drakorid.to")
            .setView(buildWebContainer(context, webView, ACCOUNT_URL, "Akun"))
            .setNegativeButton("Tutup", null)
            .create()
        attachDialogWebViewFixes(dialog, webView)
        webView.loadUrl(ACCOUNT_URL)
    }

    fun showWebLogin(context: Context, onDone: (String) -> Unit) {
        val webView = createConfiguredWebView(context)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val dialog = AlertDialog.Builder(context)
            .setTitle("Login drakorid.to")
            .setView(buildWebContainer(context, webView, LOGIN_URL, "Login"))
            .setPositiveButton("Sudah login, simpan sesi", null)
            .setNegativeButton("Batal", null)
            .create()
        attachDialogWebViewFixes(dialog, webView)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val cm = CookieManager.getInstance()
            runCatching { cm.flush() }
            val currentUrl = webView.url.orEmpty()
            val merged = LinkedHashMap<String, String>()
            listOf(MAIN_URL, ACCOUNT_URL, currentUrl).distinct().forEach { u ->
                if (u.startsWith("https://drakorid.to")) {
                    parseCookies(runCatching { cm.getCookie(u).orEmpty() }.getOrDefault("")).forEach { (k, v) ->
                        if (v.isNotBlank()) merged[k] = v
                    }
                }
            }
            val cookies = cookieString(merged)
            val ua = webView.settings.userAgentString.orEmpty()
            if (currentUrl.contains("/login", ignoreCase = true) || cookies.isBlank()) {
                Toast.makeText(
                    context,
                    "Selesaikan login dulu sampai halaman berpindah dari halaman login.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            // Pastikan halaman sudah keluar dari form login dan bukan guest card.
            webView.evaluateJavascript(
                "(function(){var p=document.querySelector('input[name=\"password\"]');" +
                    "var g=document.querySelector('.sidebar-guest-card,.desktop-login-btn');" +
                    "return JSON.stringify({hasPw:!!p,hasGuest:!!g});})()"
            ) { result ->
                val raw = result.orEmpty()
                if (raw.contains("\"hasPw\":true")) {
                    Toast.makeText(
                        context,
                        "Form login masih terbuka. Selesaikan login dulu lalu simpan sesi.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@evaluateJavascript
                }
                if (raw.contains("\"hasGuest\":true")) {
                    Toast.makeText(
                        context,
                        "Situs masih menampilkan status guest (belum masuk). Pastikan login berhasil dulu.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@evaluateJavascript
                }
                prefs(context).edit()
                    .putString(KEY_SESSION, cookies)
                    .putString(KEY_SESSION_UA, ua)
                    .putLong(KEY_SAVED_AT, System.currentTimeMillis())
                    .apply()
                runCatching { cm.flush() }
                dialog.dismiss()
                onDone("Sesi login drakorid.to berhasil disimpan!")
            }
        }

        webView.loadUrl(LOGIN_URL)
    }
}
