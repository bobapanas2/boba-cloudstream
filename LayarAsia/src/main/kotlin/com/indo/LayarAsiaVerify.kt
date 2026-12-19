package com.indo

import android.app.AlertDialog
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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
    fun save(context: Context?, cookies: String, ua: String, host: String) {
        if (context == null || cookies.isBlank() || ua.isBlank()) return
        try {
            prefs(context).edit()
                .putString(KEY_COOKIE, cookies)
                .putString(KEY_UA, ua)
                .putLong(KEY_TIME, System.currentTimeMillis())
                .putString(KEY_HOST, host)
                .apply()
        } catch (_: Exception) {
        }
    }

    /**
     * Rolling refresh: gabung cookie respons sukses ke
     * simpanan (per nama cookie), UA dan host dipertahankan.
     * cf_clearance yang diperbarui Cloudflare ikut tersimpan
     * sehingga verifikasi awet selama IP+UA tidak berubah.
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
        var changed = false
        for ((name, value) in cookies) {
            if (name.isBlank()) continue
            if (value.isBlank()) {
                if (merged.remove(name) != null) changed = true
            } else if (merged[name] != "$name=$value") {
                merged[name] = "$name=$value"
                changed = true
            }
        }
        if (changed && merged.containsKey("cf_clearance")) {
            save(context, merged.values.joinToString("; "), current.second, host)
        }
    }

    /**
     * Panen cookie WebView (sesudah killer berhasil) ke simpanan
     * manual dengan UA WebView bawaan perangkat.
     */
    fun harvestWebViewCookies(context: Context?, host: String) {
        if (context == null) return
        try {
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

    private fun statusText(context: Context): String {
        val time = prefs(context).getLong(KEY_TIME, 0L)
        val host = prefs(context).getString(KEY_HOST, null)
        return if (saved(context) != null && time > 0) {
            val fmt = SimpleDateFormat("d MMM yyyy HH:mm", Locale("id", "ID"))
            "Status: sudah terverifikasi manual" +
                (if (host != null) " untuk $host" else "") +
                " pada ${fmt.format(Date(time))}. " +
                "Cookie bisa kedaluwarsa; bila katalog gelap lagi, centang ulang di sini."
        } else {
            "Status: belum terverifikasi manual."
        }
    }

    fun showSettings(context: Context, mainUrl: String) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val status = TextView(context).apply { text = statusText(context) }
        val note = TextView(context).apply {
            text = "Bila beranda LayarAsia gelap/kosong, tekan tombol di bawah, " +
                "selesaikan centang verifikasi Cloudflare di halaman yang terbuka, " +
                "tunggu sampai katalog situsnya muncul, lalu tekan \"Simpan verifikasi\". " +
                "Sesudah itu buka lagi LayarAsia. Verifikasi terikat jaringan dan " +
                "perangkat ini; ganti jaringan/IP bisa membuatmu perlu centang ulang."
        }
        val openButton = Button(context).apply { text = "Centang verifikasi Cloudflare" }
        val clearButton = Button(context).apply { text = "Hapus verifikasi tersimpan" }

        val dialog = AlertDialog.Builder(context)
            .setTitle("LayarAsia — Verifikasi Cloudflare")
            .setView(android.widget.ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .create()

        openButton.setOnClickListener {
            dialog.dismiss()
            openWebView(context, mainUrl)
        }
        clearButton.setOnClickListener {
            clear(context)
            status.text = statusText(context)
            Toast.makeText(context, "Verifikasi tersimpan dihapus.", Toast.LENGTH_LONG).show()
        }

        layout.addView(status)
        layout.addView(note)
        layout.addView(openButton)
        layout.addView(clearButton)
        dialog.show()
    }

    private fun openWebView(context: Context, mainUrl: String) {
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        val ua = WebSettings.getDefaultUserAgent(context)
        webView.settings.userAgentString = ua
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        val dialog = AlertDialog.Builder(context)
            .setTitle("Selesaikan verifikasi, tunggu katalog muncul")
            .setView(webView)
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
        webView.loadUrl(mainUrl)
    }
}
