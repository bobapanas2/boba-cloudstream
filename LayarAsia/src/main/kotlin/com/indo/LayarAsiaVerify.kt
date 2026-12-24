package com.indo

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tools centang Cloudflare manual untuk LayarAsia.
 *
 * Host aktif situs memasang challenge Cloudflare yang di sebagian
 * jaringan tidak selesai lewat jalur otomatis. Di sini pengguna
 * membuka situsnya di WebView dan menyelesaikan verifikasi sekali;
 * cookie cf_clearance yang terbit disimpan beserta User-Agent
 * WebView yang sama persis (clearance terikat UA + IP), lalu dipakai
 * semua request plugin sebelum jalur otomatis dicoba.
 */
object LayarAsiaVerify {
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_COOKIE = "layarasia_cf_cookie"
    private const val KEY_UA = "layarasia_cf_ua"
    private const val KEY_TIME = "layarasia_cf_time"
    private const val KEY_HOST = "layarasia_cf_host"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Cookie + UA verifikasi manual tersimpan, bila ada. */
    fun saved(context: Context?): Pair<String, String>? {
        if (context == null) return null
        return try {
            val cookie = prefs(context).getString(KEY_COOKIE, null)?.ifBlank { null }
            val ua = prefs(context).getString(KEY_UA, null)?.ifBlank { null }
            if (cookie != null && ua != null) cookie to ua else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Simpan SELURUH cookie host + UA persis. Simpanan di
     * SharedPreferences aplikasi: tidak terhapus saat plugin
     * diperbarui dan tidak dihapus saat request gagal sesaat.
     */
    fun save(context: Context?, cookies: String, ua: String, host: String, preserveTime: Boolean = false) {
        if (context == null || cookies.isBlank() || ua.isBlank()) return
        try {
            val editor = prefs(context).edit()
                .putString(KEY_COOKIE, cookies)
                .putString(KEY_UA, ua)
                .putString(KEY_HOST, host)
            if (!preserveTime || prefs(context).getLong(KEY_TIME, 0L) <= 0L) {
                editor.putLong(KEY_TIME, System.currentTimeMillis())
            }
            editor.apply()
        } catch (_: Exception) {
        }
    }

    /**
     * Rolling refresh aman: jangan pernah menghapus cf_clearance saat
     * server mengirim Set-Cookie kosong, dan pertahankan waktu verifikasi
     * kecuali nilai cf_clearance benar-benar diperbarui Cloudflare.
     */
    fun refreshFromCookies(
        context: Context?,
        cookies: Map<String, String>,
        host: String
    ) {
        if (context == null || cookies.isEmpty()) return
        val current = saved(context) ?: return
        if (hostOf(savedHost(context).orEmpty()) != hostOf(host)) return
        val merged = LinkedHashMap<String, String>()
        for (pair in current.first.split(";")) {
            val name = pair.substringBefore("=").trim()
            if (name.isNotBlank() && pair.contains("=")) merged[name] = pair.trim()
        }
        val oldCf = merged["cf_clearance"]
        var changed = false
        var cfRotated = false
        for ((name, value) in cookies) {
            if (name.isBlank() || value.isBlank()) continue
            if (name == "cf_clearance" && value.length < 20) continue
            val newPair = "$name=$value"
            if (merged[name] != newPair) {
                merged[name] = newPair
                changed = true
                if (name == "cf_clearance" && oldCf != newPair) cfRotated = true
            }
        }
        if (changed && merged.containsKey("cf_clearance")) {
            save(context, merged.values.joinToString("; "), current.second, host, preserveTime = !cfRotated)
        }
    }

    /**
     * Panen cookie WebView (sesudah killer berhasil) hanya bila
     * belum ada cookie manual atau cookie lama memang sudah ditolak.
     */
    fun harvestWebViewCookies(context: Context?, host: String, overwriteExisting: Boolean = false) {
        if (context == null) return
        try {
            if (!overwriteExisting && saved(context) != null) return
            val cookies = CookieManager.getInstance().getCookie(host)
            if (!cookies.isNullOrBlank() && cookies.contains("cf_clearance")) {
                save(context, cookies, WebSettings.getDefaultUserAgent(context), host)
            }
        } catch (_: Exception) {
        }
    }

    private fun hostOf(url: String): String =
        Regex("""https?://([^/]+)""").find(url)?.groupValues?.getOrNull(1)
            ?.lowercase().orEmpty()

    /** Host tempat cookie verifikasi diterbitkan, bila tercatat. */
    fun savedHost(context: Context?): String? {
        if (context == null) return null
        return try {
            prefs(context).getString(KEY_HOST, null)?.ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        val savedHost = prefs(context).getString(KEY_HOST, null)
        prefs(context).edit()
            .remove(KEY_COOKIE).remove(KEY_UA).remove(KEY_TIME).remove(KEY_HOST)
            .apply()
        try {
            // Hanya cookie host LayarAsia; removeAllCookies akan ikut
            // menghapus sesi login plugin lain di WebView yang sama.
            val host = savedHost ?: "https://server-2.layar.asia"
            CookieManager.getInstance().setCookie(
                host, "cf_clearance=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            )
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    private fun formatAge(savedAtMillis: Long): String {
        val diff = (System.currentTimeMillis() - savedAtMillis).coerceAtLeast(0L)
        val minutes = diff / 60_000L
        val hours = minutes / 60L
        val days = hours / 24L
        return when {
            days > 0 -> "$days hari ${hours % 24} jam lalu"
            hours > 0 -> "$hours jam ${minutes % 60} menit lalu"
            minutes > 0 -> "$minutes menit lalu"
            else -> "baru saja"
        }
    }

    private fun statusText(context: Context, mainUrl: String): String {
        val pair = saved(context)
        val time = prefs(context).getLong(KEY_TIME, 0L)
        val host = prefs(context).getString(KEY_HOST, null)
        if (pair == null || time <= 0L) {
            return "Status cookie: belum ada verifikasi manual tersimpan."
        }
        val cookieParts = pair.first.split(";").map { it.trim() }.filter { it.contains("=") }
        val hasCf = cookieParts.any { it.startsWith("cf_clearance=") }
        val hostMatch = if (!host.isNullOrBlank()) {
            if (hostOf(host) == hostOf(mainUrl)) "cocok" else "berbeda ($host vs $mainUrl)"
        } else {
            "tidak tercatat"
        }
        val fmt = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
        return buildString {
            append("Info cookie verifikasi (nilai mentah tidak ditampilkan):")
            append("\n• Host: ").append(host ?: "-").append(" (").append(hostMatch).append(")")
            append("\n• Disimpan: ").append(fmt.format(Date(time))).append(" (").append(formatAge(time)).append(")")
            append("\n• Jumlah cookie: ").append(cookieParts.size)
            append("\n• cf_clearance: ").append(if (hasCf) "ADA" else "TIDAK ADA")
            append("\n• User-Agent tersimpan: ").append(if (pair.second.isNotBlank()) "ADA" else "TIDAK ADA")
        }
    }

    /** Tes langsung apakah cookie verifikasi saat ini masih diterima server. */
    private fun checkCookieHealth(context: Context, mainUrl: String, onResult: (String) -> Unit) {
        val pair = saved(context)
        if (pair == null) {
            onResult("Tes koneksi: belum ada cookie tersimpan.")
            return
        }
        val handler = Handler(Looper.getMainLooper())
        Thread {
            val started = System.currentTimeMillis()
            val result = try {
                val conn = (URL("${mainUrl.trimEnd('/')}/").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Cookie", pair.first)
                    setRequestProperty("User-Agent", pair.second)
                    setRequestProperty("Referer", "${mainUrl.trimEnd('/')}/")
                    setRequestProperty("Accept", "text/html,application/xhtml+xml")
                }
                val code = conn.responseCode
                val body = runCatching {
                    (if (code in 200..399) conn.inputStream else conn.errorStream)
                        ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                val elapsed = System.currentTimeMillis() - started
                conn.disconnect()
                val lower = body.lowercase()
                val isChallenge = lower.contains("just a moment") ||
                    lower.contains("challenges.cloudflare.com") ||
                    lower.contains("cf-chl") ||
                    lower.contains("attention required")
                when {
                    code == 200 && !isChallenge -> {
                        val kb = body.length / 1024
                        "Tes kesehatan: SEHAT (HTTP 200, ${kb} KB, ${elapsed} ms). Cookie masih diterima server."
                    }
                    isChallenge || code == 403 ->
                        "Tes kesehatan: KEDALUWARSA / CHALLENGE (HTTP $code, ${elapsed} ms). Silakan centang ulang verifikasi Cloudflare."
                    else ->
                        "Tes kesehatan: BERMASALAH (HTTP $code, ${elapsed} ms). Coba centang ulang bila katalog kosong."
                }
            } catch (e: Exception) {
                val elapsed = System.currentTimeMillis() - started
                "Tes kesehatan: GAGAL TERHUBUNG (${e.message ?: "timeout"}, ${elapsed} ms)."
            }
            handler.post { onResult(result) }
        }.start()
    }

    fun showSettings(context: Context, mainUrl: String) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val status = TextView(context).apply { text = statusText(context, mainUrl) }
        val healthView = TextView(context).apply {
            setPadding(0, pad / 2, 0, pad / 2)
        }
        val note = TextView(context).apply {
            text = "Bila beranda LayarAsia gelap/kosong atau tes kesehatan menunjukkan " +
                "kedaluwarsa/challenge, tekan \"Centang verifikasi Cloudflare\", " +
                "tunggu sampai katalog situs muncul, lalu tekan \"Simpan verifikasi\". " +
                "Verifikasi terikat jaringan dan perangkat ini; ganti jaringan/IP bisa membuatmu perlu centang ulang."
        }
        val checkButton = Button(context).apply { text = "Cek kesehatan cookie sekarang" }
        val openButton = Button(context).apply { text = "Centang verifikasi Cloudflare" }
        val clearButton = Button(context).apply { text = "Hapus verifikasi tersimpan" }

        fun runHealthCheck() {
            if (saved(context) == null) {
                healthView.text = "Tes kesehatan: belum ada cookie tersimpan."
                checkButton.visibility = View.GONE
                return
            }
            checkButton.visibility = View.VISIBLE
            healthView.text = "Tes kesehatan: mengecek koneksi ke $mainUrl..."
            checkCookieHealth(context, mainUrl) { msg ->
                healthView.text = msg
            }
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle("LayarAsia — Kesehatan Cookie & Verifikasi")
            .setView(android.widget.ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .create()

        checkButton.setOnClickListener { runHealthCheck() }
        openButton.setOnClickListener {
            dialog.dismiss()
            openWebView(context, mainUrl)
        }
        clearButton.setOnClickListener {
            clear(context)
            status.text = statusText(context, mainUrl)
            runHealthCheck()
            Toast.makeText(context, "Verifikasi tersimpan dihapus.", Toast.LENGTH_LONG).show()
        }

        layout.addView(status)
        layout.addView(healthView)
        layout.addView(checkButton)
        layout.addView(openButton)
        layout.addView(clearButton)
        layout.addView(note)
        runHealthCheck()
        dialog.show()
    }

    private fun openWebView(context: Context, mainUrl: String) {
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
        val ua = WebSettings.getDefaultUserAgent(context)
        webView.settings.userAgentString = ua
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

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
            .setTitle("Selesaikan verifikasi, tunggu katalog muncul")
            .setView(container)
            .setPositiveButton("Simpan verifikasi") { _, _ ->
                // Seluruh cookie host akhir WebView (sesudah redirect
                // verifikasi), bukan cf_clearance saja.
                val finalUrl = webView.url?.ifBlank { null } ?: mainUrl
                val cookies = CookieManager.getInstance().getCookie(finalUrl)
                    ?.takeIf { it.contains("cf_clearance") }
                    ?: CookieManager.getInstance().getCookie(mainUrl)
                if (!cookies.isNullOrBlank() && cookies.contains("cf_clearance")) {
                    val origin = Regex("""https?://[^/]+""").find(finalUrl)?.value
                        ?: mainUrl
                    save(context, cookies, ua, origin)
                    CookieManager.getInstance().flush()
                    Toast.makeText(
                        context,
                        "Verifikasi tersimpan. Buka lagi LayarAsia.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        context,
                        "Cookie verifikasi belum terbit. Selesaikan centangnya dan tunggu katalog situs muncul, lalu coba lagi.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("Batal", null)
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
        webView.loadUrl(mainUrl)
    }
}
