package com.indo

import android.app.AlertDialog
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Login akun resmi Bstation / Bilibili.tv (https://www.bilibili.tv/id) di WebView.
 *
 * Pengguna menyelesaikan login sendiri di halaman resmi situs (termasuk email/Google/QR).
 * Password dan nilai mentah cookie tidak pernah disentuh, diekspor, atau ditampilkan;
 * hanya sesi lokal perangkat yang disimpan agar kualitas putar mengikuti hak akun sendiri
 * (tanpa login maksimal 480P, dengan login sesuai hak akun hingga 720P/1080P).
 */
object BilibiliAuth {
    private const val MAIN_URL = "https://www.bilibili.tv/id"
    private const val ORIGIN_URL = "https://www.bilibili.tv"
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_COOKIE = "bilibilitv_session_cookie"
    private const val KEY_UA = "bilibilitv_session_ua"
    private const val KEY_SAVED_AT = "bilibilitv_session_saved_at"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun sessionCookie(context: Context?): String? {
        if (context == null) return null
        return try {
            prefs(context).getString(KEY_COOKIE, null)?.ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    fun sessionUserAgent(context: Context?): String? {
        if (context == null) return null
        return try {
            prefs(context).getString(KEY_UA, null)?.ifBlank { null }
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

    private fun cookieCount(raw: String?): Int =
        raw?.split(';')?.count { it.contains('=') && it.substringBefore('=').trim().isNotBlank() } ?: 0

    private fun hasAuthCookie(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        return raw.contains("SESSDATA=") || raw.contains("bili_jct=") || raw.contains("DedeUserID=")
    }

    fun clearSession(context: Context?) {
        if (context == null) return
        try {
            prefs(context).edit()
                .remove(KEY_COOKIE)
                .remove(KEY_UA)
                .remove(KEY_SAVED_AT)
                .apply()
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie(ORIGIN_URL).orEmpty()
            for (part in raw.split(';')) {
                val name = part.substringBefore('=').trim()
                if (name.isNotBlank()) {
                    cm.setCookie(ORIGIN_URL, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
                }
            }
            cm.flush()
        } catch (_: Exception) {
        }
    }

    private fun statusText(context: Context): String {
        val raw = sessionCookie(context)
            ?: return "Status: belum login (mode tamu: hingga 480P, subtitle Indonesia aktif)."
        val count = cookieCount(raw)
        val at = savedAt(context)
        val whenText = if (at > 0L) {
            " sejak " + SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
                .format(Date(at))
        } else {
            ""
        }
        val authStatus = if (hasAuthCookie(raw)) "sesi akun terdeteksi" else "perlu login ulang"
        return buildString {
            append("Status: tersimpan").append(whenText)
            append("\n• Jumlah cookie: ").append(count)
            append("\n• Keterangan: ").append(authStatus)
            append("\n• Password & cookie mentah: tidak ditampilkan demi keamanan.")
        }
    }

    fun showSettings(context: Context) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val status = TextView(context)
        val loginButton = Button(context).apply { text = "Login akun Bstation di WebView" }
        val openAccountButton = Button(context).apply { text = "Buka halaman Bstation" }
        val logoutButton = Button(context).apply { text = "Keluar / hapus sesi" }
        val note = TextView(context).apply {
            setPadding(0, pad / 2, 0, 0)
            text = "Tanpa login, video gratis bisa diputar hingga 480P lengkap subtitle Bahasa Indonesia. " +
                "Untuk kualitas lebih tinggi (720P/1080P sesuai hak akunmu), tekan tombol login, " +
                "masuk di halaman resmi Bstation, lalu tekan \"Sudah login, simpan sesi\"."
        }

        fun refreshStatus(message: String? = null) {
            status.text = message ?: statusText(context)
            val vis = if (sessionCookie(context) != null) View.VISIBLE else View.GONE
            openAccountButton.visibility = vis
            logoutButton.visibility = vis
        }

        loginButton.setOnClickListener {
            showWebLogin(context) { message ->
                refreshStatus(message)
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        openAccountButton.setOnClickListener {
            showAccountWebView(context)
        }
        logoutButton.setOnClickListener {
            clearSession(context)
            val message = "Sudah keluar. Sesi Bstation di perangkat ini dihapus."
            refreshStatus(message)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }

        layout.addView(status)
        layout.addView(loginButton)
        layout.addView(openAccountButton)
        layout.addView(logoutButton)
        layout.addView(note)
        refreshStatus()

        AlertDialog.Builder(context)
            .setTitle("Bstation (Bilibili.tv) — Akun & Login")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun prepareFocusableWebView(context: Context): WebView =
        WebView(context).apply {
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

    private fun applyKeyboardFix(dialog: AlertDialog, webView: WebView) {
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

    private fun wrapHeight(context: Context, webView: WebView): FrameLayout {
        val desiredHeight = (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
        return FrameLayout(context).apply {
            addView(
                webView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredHeight)
            )
        }
    }

    private fun showAccountWebView(context: Context) {
        val webView = prepareFocusableWebView(context)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        sessionCookie(context)?.split(';')?.forEach { part ->
            val trimmed = part.trim()
            if (trimmed.contains('=')) cm.setCookie(ORIGIN_URL, "$trimmed; Path=/")
        }
        cm.flush()
        val dialog = AlertDialog.Builder(context)
            .setTitle("Halaman Bstation")
            .setView(wrapHeight(context, webView))
            .setNegativeButton("Tutup", null)
            .create()
        dialog.setOnDismissListener { webView.destroy() }
        dialog.show()
        applyKeyboardFix(dialog, webView)
        webView.loadUrl(MAIN_URL)
    }

    private fun showWebLogin(context: Context, onDone: (String) -> Unit) {
        val webView = prepareFocusableWebView(context)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val dialog = AlertDialog.Builder(context)
            .setTitle("Login Bstation (bilibili.tv)")
            .setView(wrapHeight(context, webView))
            .setPositiveButton("Sudah login, simpan sesi", null)
            .setNegativeButton("Batal", null)
            .create()
        dialog.setOnDismissListener { webView.destroy() }
        dialog.show()
        applyKeyboardFix(dialog, webView)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val cm = CookieManager.getInstance()
            val c1 = cm.getCookie(ORIGIN_URL).orEmpty()
            val c2 = cm.getCookie("https://api.bilibili.tv").orEmpty()
            val merged = LinkedHashMap<String, String>()
            listOf(c1, c2).forEach { raw ->
                raw.split(';').forEach { part ->
                    val kv = part.trim().split('=', limit = 2)
                    if (kv.size == 2 && kv[0].isNotBlank()) merged[kv[0].trim()] = kv[1].trim()
                }
            }
            val cookieStr = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if (cookieStr.isBlank() || !hasAuthCookie(cookieStr)) {
                Toast.makeText(
                    context,
                    "Belum terdeteksi login akun (SESSDATA/DedeUserID kosong). Selesaikan login dulu di halaman situs.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            val ua = webView.settings.userAgentString.orEmpty()
            prefs(context).edit()
                .putString(KEY_COOKIE, cookieStr)
                .putString(KEY_UA, ua)
                .putLong(KEY_SAVED_AT, System.currentTimeMillis())
                .apply()
            cm.flush()
            dialog.dismiss()
            onDone("Sesi Bstation tersimpan! Kualitas video akan mengikuti hak akunmu.")
        }
        webView.loadUrl(MAIN_URL)
    }
}
