package com.indo

import android.app.AlertDialog
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
            if (k.isBlank() || v.isBlank()) continue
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

    fun showSettings(context: Context) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val status = TextView(context)
        val loginButton = Button(context).apply {
            text = "Login lewat halaman situs"
        }
        val logoutButton = Button(context).apply {
            text = "Keluar / hapus sesi"
        }
        val note = TextView(context).apply {
            text = "Login dilakukan langsung di halaman resmi drakorid.to lewat WebView perangkat ini. " +
                "Setelah berhasil masuk dan halaman utama/profil terbuka, tekan " +
                "\"Sudah login, simpan sesi\". Sesi hanya disimpan lokal di perangkatmu " +
                "dan dipakai sesuai hak akunmu. Bila sesi habis, login ulang lewat tombol ini."
        }

        fun refreshStatus(message: String? = null) {
            status.text = message ?: statusText(context)
            logoutButton.visibility =
                if (sessionCookie(context) != null) android.view.View.VISIBLE
                else android.view.View.GONE
        }

        loginButton.setOnClickListener {
            showWebLogin(context) { message ->
                refreshStatus(message)
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        logoutButton.setOnClickListener {
            clearSession(context)
            val message = "Sudah keluar. Sesi drakorid.to di perangkat ini dihapus."
            refreshStatus(message)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }

        layout.addView(status)
        layout.addView(loginButton)
        layout.addView(logoutButton)
        layout.addView(note)
        refreshStatus()

        AlertDialog.Builder(context)
            .setTitle("DrakorID To — Login")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }

    fun showWebLogin(context: Context, onDone: (String) -> Unit) {
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val dialog = AlertDialog.Builder(context)
            .setTitle("Login drakorid.to")
            .setView(webView)
            .setPositiveButton("Sudah login, simpan sesi", null)
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnDismissListener { webView.destroy() }
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val currentUrl = webView.url.orEmpty()
            val cookies = CookieManager.getInstance().getCookie(MAIN_URL).orEmpty()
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
                CookieManager.getInstance().flush()
                dialog.dismiss()
                onDone("Sesi login drakorid.to berhasil disimpan!")
            }
        }

        webView.loadUrl(LOGIN_URL)
    }
}
