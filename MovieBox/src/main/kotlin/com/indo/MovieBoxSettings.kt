package com.indo

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.mainPageOf
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Panel konfigurasi MovieBox bergaya Boba CloudStream (desain orisinal:
 * tema obsidian-teal, tab tersegmentasi Server API & Susunan Beranda,
 * uji latensi semua mirror paralel, auto-fallback mirror, input host kustom,
 * pencarian kategori, dan sakelar Switch di sisi kanan).
 */
object MovieBoxSettings {
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_API_HOST = "moviebox_api_host"
    private const val KEY_AUTO_FALLBACK = "moviebox_auto_fallback_v1"
    private const val KEY_SECTIONS = "moviebox_home_sections_v1"

    const val DEFAULT_API_HOST = "https://h5-api.aoneroom.com"

    // Palet Boba Obsidian-Teal (berbeda dari tema indigo/ungu standar)
    private const val COLOR_BG = 0xFF0D1517.toInt()
    private const val COLOR_CARD = 0xFF142024.toInt()
    private const val COLOR_CARD_ALT = 0xFF19282D.toInt()
    private const val COLOR_BORDER = 0xFF21373D.toInt()
    private const val COLOR_TEAL = 0xFF14B8A6.toInt()
    private const val COLOR_TEAL_LIGHT = 0xFF5EEAD4.toInt()
    private const val COLOR_TEAL_DARK_BG = 0xFF103133.toInt()
    private const val COLOR_TEXT = 0xFFECFDF5.toInt()
    private const val COLOR_MUTED = 0xFF94AEB3.toInt()
    private const val COLOR_AMBER = 0xFFF59E0B.toInt()
    private const val COLOR_AMBER_BG = 0xFF2D220D.toInt()
    private const val COLOR_ERR = 0xFFF87171.toInt()
    private const val COLOR_ERR_BG = 0xFF2F1416.toInt()
    private const val COLOR_OK = 0xFF34D399.toInt()
    private const val COLOR_OK_BG = 0xFF0D2E25.toInt()
    private const val COLOR_TRACK_OFF = 0xFF294047.toInt()

    data class HostEntry(val url: String, val tag: String, val note: String)

    // Semua host di bawah sudah diuji live mengembalikan HTTP 200 JSON (code:0)
    // untuk endpoint /wefeed-h5api-bff/ (home, ranking-list, detail, & play).
    val API_HOSTS = listOf(
        HostEntry("https://h5-api.aoneroom.com", "Utama", "API H5 resmi default"),
        HostEntry("https://movieboxonline.net", "Mirror", "Gateway web cepat"),
        HostEntry("https://moviebox.biz", "Mirror", "Gateway web cadangan"),
        HostEntry("https://h5.inmoviebox.com", "Mirror", "Endpoint H5 alternatif")
    )

    data class SectionDef(val data: String, val label: String)

    val DEFAULT_SECTIONS = listOf(
        SectionDef("rank:872031290915189720", "Trending"),
        SectionDef("rank:4380734070238626200", "K-Drama: New Release"),
        SectionDef("rank:6528093688173053896", "Trending Indonesia"),
        SectionDef("home:Trending Movies", "Trending Movies"),
        SectionDef("home:Trending Drama", "Trending Drama"),
        SectionDef("home:Trending Indonesian Movies", "Film Indonesia Trending"),
        SectionDef("home:Trending Indonesian Drama", "Drama Indonesia Trending"),
        SectionDef("home:Trending C-Drama", "Trending C-Drama"),
        SectionDef("home:Thai-Drama", "Thai-Drama"),
        SectionDef("home:Trending Japanese Drama", "Drama Jepang Trending"),
        SectionDef("home:Trending Western", "Trending Western"),
        SectionDef("home:Into Animeverse", "Animeverse"),
        SectionDef("home:Trending Indo Dubbed", "Dub Indonesia"),
        SectionDef("home:Recently Added", "Baru Ditambahkan"),
        SectionDef("home:Free Now", "Gratis Sekarang"),
        SectionDef("home:Midnight Horror", "Horror Malam"),
        SectionDef("home:Indonesian Horror Stories", "Horror Indonesia"),
        SectionDef("home:Action & Crime", "Action & Crime"),
        SectionDef("home:100% LOVE", "Romance & Love"),
        SectionDef("home:Family Time", "Family Time"),
        SectionDef("home:Animated Flim", "Animasi"),
        SectionDef("home:Cyberpunk World", "Sci-Fi & Cyberpunk"),
        SectionDef("home:Monster & Titan", "Monster & Titan"),
        SectionDef("home:Hot Short TV", "Short TV Populer")
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun normalizeHost(raw: String): String? {
        val cleaned = raw.trim().trimEnd('/').lowercase()
        if (cleaned.isEmpty()) return null
        val withScheme = if (cleaned.startsWith("https://")) cleaned
        else if (!cleaned.contains("://")) "https://$cleaned"
        else return null
        val parsed = runCatching { URL(withScheme) }.getOrNull() ?: return null
        val host = parsed.host?.lowercase().orEmpty()
        if (parsed.protocol != "https" || host.isBlank() || !host.contains('.')) return null
        if (parsed.userInfo != null) return null
        val portPart = if (parsed.port in 1..65535 && parsed.port != 443) ":${parsed.port}" else ""
        return "https://$host$portPart"
    }

    fun apiBase(context: Context?): String {
        if (context == null) return DEFAULT_API_HOST
        val stored = runCatching { prefs(context).getString(KEY_API_HOST, DEFAULT_API_HOST) }.getOrNull()
        return stored?.let { normalizeHost(it) } ?: DEFAULT_API_HOST
    }

    fun isAutoFallback(context: Context?): Boolean {
        if (context == null) return true
        return runCatching { prefs(context).getBoolean(KEY_AUTO_FALLBACK, true) }.getOrDefault(true)
    }

    fun fallbackHosts(context: Context?, primary: String): List<String> {
        if (!isAutoFallback(context)) return listOf(primary)
        val normPrimary = primary.trimEnd('/')
        return (listOf(normPrimary) + API_HOSTS.map { it.url }).distinct()
    }

    private fun saveApiConfig(context: Context, host: String, autoFallback: Boolean) {
        prefs(context).edit()
            .putString(KEY_API_HOST, host.trimEnd('/'))
            .putBoolean(KEY_AUTO_FALLBACK, autoFallback)
            .apply()
    }

    /** Kembalikan urutan lengkap (data, enabled) dengan default untuk seksi baru. */
    fun loadSectionStates(context: Context?): MutableList<Pair<SectionDef, Boolean>> {
        val byKey = DEFAULT_SECTIONS.associateBy { it.data }
        val result = mutableListOf<Pair<SectionDef, Boolean>>()
        val seen = mutableSetOf<String>()
        if (context != null) {
            val raw = runCatching { prefs(context).getString(KEY_SECTIONS, null) }.getOrNull()
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val key = o.optString("k")
                        val def = byKey[key] ?: continue
                        if (seen.add(key)) {
                            result.add(def to o.optBoolean("e", true))
                        }
                    }
                }
            }
        }
        for (def in DEFAULT_SECTIONS) {
            if (seen.add(def.data)) result.add(def to true)
        }
        return result
    }

    private fun saveSectionStates(context: Context, states: List<Pair<SectionDef, Boolean>>) {
        val arr = JSONArray()
        for ((def, enabled) in states) {
            arr.put(JSONObject().put("k", def.data).put("e", enabled))
        }
        prefs(context).edit().putString(KEY_SECTIONS, arr.toString()).apply()
    }

    fun buildMainPage(context: Context?): List<MainPageData> {
        val enabled = loadSectionStates(context).filter { it.second }.map { it.first }
        val effective = enabled.ifEmpty { DEFAULT_SECTIONS.take(3) }
        return mainPageOf(*effective.map { it.data to it.label }.toTypedArray())
    }

    private data class ProbeResult(val ok: Boolean, val slow: Boolean, val label: String)

    private fun probeHostSync(host: String): ProbeResult {
        val started = System.currentTimeMillis()
        return try {
            val ts = (System.currentTimeMillis() / 1000).toInt()
            val rev = ts.toString().reversed()
            val md5 = MessageDigest.getInstance("MD5").digest(rev.toByteArray())
                .joinToString("") { "%02x".format(it) }
            val conn = (URL("${host.trimEnd('/')}/wefeed-h5api-bff/ranking-list/content?id=872031290915189720&page=1&perPage=1")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7_000
                readTimeout = 7_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Client-Info", "{\"timezone\":\"Asia/Jakarta\"}")
                setRequestProperty("X-Request-Lang", "en")
                setRequestProperty("X-Client-Token", "$ts,$md5")
                setRequestProperty("Referer", "https://themoviebox.org/")
            }
            val code = conn.responseCode
            val body = runCatching {
                (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText().take(256) }.orEmpty()
            }.getOrDefault("")
            val elapsed = System.currentTimeMillis() - started
            conn.disconnect()
            when {
                code == 200 && body.contains("\"code\":0") ->
                    ProbeResult(ok = true, slow = elapsed > 2500L, label = "$elapsed ms")
                code == 200 ->
                    ProbeResult(ok = false, slow = false, label = "Bukan JSON H5")
                else ->
                    ProbeResult(ok = false, slow = false, label = "HTTP $code")
            }
        } catch (_: Exception) {
            ProbeResult(ok = false, slow = false, label = "Timeout / Blok")
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun shape(
        fill: Int,
        radiusPx: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthPx: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radiusPx
        if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
    }

    private fun styleTealSwitch(sw: Switch) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val states = arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            )
            sw.thumbTintList = ColorStateList(states, intArrayOf(COLOR_TEAL_LIGHT, 0xFFCBD5E1.toInt()))
            sw.trackTintList = ColorStateList(states, intArrayOf(COLOR_TEAL, COLOR_TRACK_OFF))
        }
    }

    fun showSettings(context: Context) {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        val dm = context.resources.displayMetrics
        val handler = Handler(Looper.getMainLooper())

        // State lokal sementara (diterapkan saat tombol Simpan & Terapkan ditekan)
        var selectedHost = apiBase(context)
        var autoFallback = isAutoFallback(context)
        val states = loadSectionStates(context)
        val hostResults = mutableMapOf<String, ProbeResult>()
        val hostTesting = mutableSetOf<String>()
        var searchQuery = ""
        var activeTab = 0 // 0 = Server API, 1 = Susunan Beranda

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(COLOR_BG, dp(context, 20).toFloat(), COLOR_BORDER, dp(context, 1))
        }

        // ===== HEADER =====
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 18), dp(context, 16), dp(context, 14), dp(context, 12))
        }
        val accentBar = View(context).apply {
            background = shape(COLOR_TEAL, dp(context, 3).toFloat())
        }
        header.addView(accentBar, LinearLayout.LayoutParams(dp(context, 4), dp(context, 34)).apply {
            rightMargin = dp(context, 12)
        })
        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(context).apply {
            text = "Konfigurasi MovieBox"
            setTextColor(COLOR_TEXT)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(context).apply {
            text = "Boba CloudStream · Server API & Baris Beranda"
            setTextColor(COLOR_MUTED)
            textSize = 12f
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(COLOR_MUTED)
            textSize = 15f
            gravity = Gravity.CENTER
            background = shape(COLOR_CARD, dp(context, 18).toFloat(), COLOR_BORDER, dp(context, 1))
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(context, 34), dp(context, 34)))
        root.addView(header)

        // ===== SEGMENTED TABS =====
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = shape(COLOR_CARD, dp(context, 12).toFloat(), COLOR_BORDER, dp(context, 1))
            val p = dp(context, 4)
            setPadding(p, p, p, p)
        }
        val tabServer = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(context, 9), 0, dp(context, 9))
        }
        val tabSections = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(context, 9), 0, dp(context, 9))
        }
        tabBar.addView(tabServer, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tabBar.addView(tabSections, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(context, 16)
            rightMargin = dp(context, 16)
            bottomMargin = dp(context, 10)
        })

        // ===== CONTENT AREA (SCROLLABLE) =====
        val contentScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
        }
        val contentHolder = FrameLayout(context).apply {
            setPadding(dp(context, 16), dp(context, 4), dp(context, 16), dp(context, 10))
        }
        contentScroll.addView(contentHolder)

        val maxBodyHeight = (dm.heightPixels * 0.56f).toInt().coerceAtLeast(dp(context, 260))
        root.addView(contentScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxBodyHeight))

        val serverPanel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val sectionsPanel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        contentHolder.addView(serverPanel)
        contentHolder.addView(sectionsPanel)

        fun updateTabs() {
            tabServer.text = "Server API (${API_HOSTS.size})"
            val activeCount = states.count { it.second }
            tabSections.text = "Baris Beranda ($activeCount/${states.size})"

            if (activeTab == 0) {
                tabServer.background = shape(COLOR_TEAL_DARK_BG, dp(context, 9).toFloat(), COLOR_TEAL, dp(context, 1))
                tabServer.setTextColor(COLOR_TEAL_LIGHT)
                tabSections.background = null
                tabSections.setTextColor(COLOR_MUTED)
                serverPanel.visibility = View.VISIBLE
                sectionsPanel.visibility = View.GONE
            } else {
                tabSections.background = shape(COLOR_TEAL_DARK_BG, dp(context, 9).toFloat(), COLOR_TEAL, dp(context, 1))
                tabSections.setTextColor(COLOR_TEAL_LIGHT)
                tabServer.background = null
                tabServer.setTextColor(COLOR_MUTED)
                serverPanel.visibility = View.GONE
                sectionsPanel.visibility = View.VISIBLE
            }
        }

        // ===== PANEL 1: SERVER API =====
        val hostsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val customHostFeedback = TextView(context).apply {
            textSize = 11.5f
            setPadding(dp(context, 2), dp(context, 4), 0, 0)
            visibility = View.GONE
        }

        fun badgeColors(res: ProbeResult?): Pair<Int, Int> = when {
            res == null -> COLOR_CARD_ALT to COLOR_MUTED
            res.ok && !res.slow -> COLOR_OK_BG to COLOR_OK
            res.ok -> COLOR_AMBER_BG to COLOR_AMBER
            else -> COLOR_ERR_BG to COLOR_ERR
        }

        fun rebuildHostCards() {
            hostsContainer.removeAllViews()
            val entries = API_HOSTS.toMutableList()
            if (entries.none { it.url == selectedHost }) {
                entries.add(0, HostEntry(selectedHost, "Kustom", "Host HTTPS pilihan pengguna"))
            }
            entries.forEach { entry ->
                val isSelected = selectedHost == entry.url
                val res = hostResults[entry.url]
                val testing = hostTesting.contains(entry.url)

                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = shape(
                        if (isSelected) COLOR_TEAL_DARK_BG else COLOR_CARD,
                        dp(context, 12).toFloat(),
                        if (isSelected) COLOR_TEAL else COLOR_BORDER,
                        dp(context, 1)
                    )
                    setPadding(dp(context, 12), dp(context, 11), dp(context, 12), dp(context, 11))
                    setOnClickListener {
                        selectedHost = entry.url
                        rebuildHostCards()
                    }
                }
                val infoCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(TextView(context).apply {
                    text = entry.url.removePrefix("https://")
                    setTextColor(COLOR_TEXT)
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                })
                topRow.addView(TextView(context).apply {
                    text = entry.tag
                    setTextColor(if (entry.tag == "Utama") COLOR_TEAL_LIGHT else COLOR_MUTED)
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    background = shape(
                        if (entry.tag == "Utama") 0xFF0E3E3B.toInt() else COLOR_CARD_ALT,
                        dp(context, 6).toFloat()
                    )
                    setPadding(dp(context, 6), dp(context, 2), dp(context, 6), dp(context, 2))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(context, 7)
                })
                infoCol.addView(topRow)

                val subRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(context, 3), 0, 0)
                }
                subRow.addView(TextView(context).apply {
                    text = entry.note
                    setTextColor(COLOR_MUTED)
                    textSize = 11.5f
                })
                if (testing || res != null) {
                    val (bg, fg) = if (testing) COLOR_AMBER_BG to COLOR_AMBER else badgeColors(res)
                    subRow.addView(TextView(context).apply {
                        text = if (testing) "Menguji..." else res?.label.orEmpty()
                        setTextColor(fg)
                        textSize = 10.5f
                        typeface = Typeface.DEFAULT_BOLD
                        background = shape(bg, dp(context, 6).toFloat())
                        setPadding(dp(context, 6), dp(context, 1), dp(context, 6), dp(context, 1))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(context, 8)
                    })
                }
                infoCol.addView(subRow)
                card.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                // Indikator pilihan melingkar di kanan (berbeda dari radio button kiri)
                val ring = FrameLayout(context).apply {
                    background = shape(
                        Color.TRANSPARENT,
                        dp(context, 12).toFloat(),
                        if (isSelected) COLOR_TEAL_LIGHT else COLOR_MUTED,
                        dp(context, 2)
                    )
                }
                if (isSelected) {
                    ring.addView(View(context).apply {
                        background = shape(COLOR_TEAL_LIGHT, dp(context, 6).toFloat())
                    }, FrameLayout.LayoutParams(dp(context, 10), dp(context, 10), Gravity.CENTER))
                }
                card.addView(ring, LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)).apply {
                    leftMargin = dp(context, 10)
                })

                hostsContainer.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(context, 8)
                })
            }
        }

        // Baris atas panel Server API: ringkasan + tombol Tes Semua
        val serverTopBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 10))
        }
        serverTopBar.addView(TextView(context).apply {
            text = "Pilih Mirror H5 Aktif"
            setTextColor(COLOR_TEXT)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val testAllBtn = Button(context).apply {
            text = "Tes Semua"
            isAllCaps = false
            setTextColor(COLOR_TEAL_LIGHT)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            background = shape(COLOR_TEAL_DARK_BG, dp(context, 10).toFloat(), COLOR_TEAL, dp(context, 1))
            setPadding(dp(context, 12), dp(context, 5), dp(context, 12), dp(context, 5))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val targets = (API_HOSTS.map { it.url } + selectedHost).distinct()
                hostTesting.clear()
                hostTesting.addAll(targets)
                rebuildHostCards()
                targets.forEach { target ->
                    Thread {
                        val res = probeHostSync(target)
                        handler.post {
                            if (!dialog.isShowing) return@post
                            hostTesting.remove(target)
                            hostResults[target] = res
                            rebuildHostCards()
                        }
                    }.start()
                }
            }
        }
        serverTopBar.addView(testAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        serverPanel.addView(serverTopBar)
        serverPanel.addView(hostsContainer)

        // Kartu Auto-Fallback
        val fallbackCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(COLOR_CARD, dp(context, 12).toFloat(), COLOR_BORDER, dp(context, 1))
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
        }
        val fbText = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fbText.addView(TextView(context).apply {
            text = "Auto-Fallback Mirror"
            setTextColor(COLOR_TEXT)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })
        fbText.addView(TextView(context).apply {
            text = "Otomatis coba mirror lain bila host utama gagal / timeout"
            setTextColor(COLOR_MUTED)
            textSize = 11f
        })
        fallbackCard.addView(fbText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val fbSwitch = Switch(context).apply {
            isChecked = autoFallback
            styleTealSwitch(this)
            setOnCheckedChangeListener { _, checked -> autoFallback = checked }
        }
        fallbackCard.addView(fbSwitch)
        serverPanel.addView(fallbackCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(context, 2)
            bottomMargin = dp(context, 10)
        })

        // Kartu Host Kustom (HTTPS)
        val customCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(COLOR_CARD, dp(context, 12).toFloat(), COLOR_BORDER, dp(context, 1))
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
        }
        customCard.addView(TextView(context).apply {
            text = "Tambah / Uji Host Kustom (HTTPS)"
            setTextColor(COLOR_TEXT)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        val customRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 7), 0, 0)
        }
        val customInput = EditText(context).apply {
            hint = "contoh: mirror.domainbaru.com"
            setHintTextColor(0xFF647B80.toInt())
            setTextColor(COLOR_TEXT)
            textSize = 12.5f
            isSingleLine = true
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            background = shape(COLOR_CARD_ALT, dp(context, 9).toFloat(), COLOR_BORDER, dp(context, 1))
            setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8))
        }
        val useCustomBtn = Button(context).apply {
            text = "Pakai"
            isAllCaps = false
            setTextColor(0xFF042F2E.toInt())
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            background = shape(COLOR_TEAL_LIGHT, dp(context, 9).toFloat())
            setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val normalized = normalizeHost(customInput.text.toString())
                if (normalized == null) {
                    customHostFeedback.visibility = View.VISIBLE
                    customHostFeedback.setTextColor(COLOR_ERR)
                    customHostFeedback.text = "Domain tidak valid. Gunakan format https://namadomain.com"
                    return@setOnClickListener
                }
                customHostFeedback.visibility = View.VISIBLE
                customHostFeedback.setTextColor(COLOR_AMBER)
                customHostFeedback.text = "Memeriksa $normalized..."
                selectedHost = normalized
                hostTesting.add(normalized)
                rebuildHostCards()
                Thread {
                    val res = probeHostSync(normalized)
                    handler.post {
                        if (!dialog.isShowing) return@post
                        hostTesting.remove(normalized)
                        hostResults[normalized] = res
                        rebuildHostCards()
                        customHostFeedback.setTextColor(if (res.ok) COLOR_OK else COLOR_ERR)
                        customHostFeedback.text = if (res.ok) {
                            "Cocok & sehat (${res.label})! Tekan Simpan & Terapkan di bawah."
                        } else {
                            "Host dipilih, namun tes gagal (${res.label}). Pastikan mendukung API H5."
                        }
                    }
                }.start()
            }
        }
        customRow.addView(customInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(context, 8)
        })
        customRow.addView(useCustomBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        customCard.addView(customRow)
        customCard.addView(customHostFeedback)
        serverPanel.addView(customCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(context, 10)
        })

        // Catatan transparan soal host mobile app (404/407)
        serverPanel.addView(TextView(context).apply {
            text = "Info: host aplikasi mobile (apig/apii.inmoviebox.com & api3–api7.aoneroom.com) " +
                "memakai BFF mobile bertanda tangan (HTTP 404/407 di API web H5), sehingga hanya 4 " +
                "mirror H5 aktif yang dipasang agar bebas error. Anda tetap dapat memasukkan mirror baru di atas."
            setTextColor(COLOR_MUTED)
            textSize = 11f
            setLineSpacing(dp(context, 2).toFloat(), 1f)
            setPadding(dp(context, 2), 0, dp(context, 2), dp(context, 4))
        })

        // ===== PANEL 2: SUSUNAN BERANDA =====
        val sectionListLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        val searchBox = EditText(context).apply {
            hint = "Cari baris beranda (contoh: Drama, Anime, Horror)..."
            setHintTextColor(0xFF647B80.toInt())
            setTextColor(COLOR_TEXT)
            textSize = 12.5f
            isSingleLine = true
            background = shape(COLOR_CARD, dp(context, 11).toFloat(), COLOR_BORDER, dp(context, 1))
            setPadding(dp(context, 12), dp(context, 9), dp(context, 12), dp(context, 9))
        }
        sectionsPanel.addView(searchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(context, 8)
        })

        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
            text = label
            setTextColor(COLOR_TEAL_LIGHT)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            background = shape(COLOR_CARD, dp(context, 9).toFloat(), COLOR_BORDER, dp(context, 1))
            setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
            setOnClickListener { onClick() }
        }

        fun rebuildSectionRows() {
            sectionListLayout.removeAllViews()
            val q = searchQuery.trim().lowercase()
            val filtering = q.isNotEmpty()
            var shown = 0
            states.forEachIndexed { idx, (def, enabled) ->
                if (filtering && !def.label.lowercase().contains(q) && !def.data.lowercase().contains(q)) {
                    return@forEachIndexed
                }
                shown++
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = shape(
                        if (enabled) COLOR_CARD else 0xFF10191B.toInt(),
                        dp(context, 11).toFloat(),
                        if (enabled) COLOR_BORDER else 0xFF1A2A2E.toInt(),
                        dp(context, 1)
                    )
                    setPadding(dp(context, 10), dp(context, 7), dp(context, 8), dp(context, 7))
                }
                row.addView(TextView(context).apply {
                    text = String.format("%02d", idx + 1)
                    setTextColor(if (enabled) COLOR_TEAL_LIGHT else 0xFF4F666B.toInt())
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    gravity = Gravity.CENTER
                    background = shape(if (enabled) COLOR_TEAL_DARK_BG else COLOR_CARD_ALT, dp(context, 6).toFloat())
                }, LinearLayout.LayoutParams(dp(context, 28), dp(context, 24)).apply {
                    rightMargin = dp(context, 9)
                })
                row.addView(TextView(context).apply {
                    text = def.label
                    setTextColor(if (enabled) COLOR_TEXT else COLOR_MUTED)
                    textSize = 13f
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                if (!filtering) {
                    val upBtn = TextView(context).apply {
                        text = "↑"
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        setTextColor(if (idx > 0) COLOR_TEXT else 0xFF3E5459.toInt())
                        background = shape(COLOR_CARD_ALT, dp(context, 14).toFloat(), COLOR_BORDER, dp(context, 1))
                        isEnabled = idx > 0
                        setOnClickListener {
                            if (idx > 0) {
                                val tmp = states[idx - 1]
                                states[idx - 1] = states[idx]
                                states[idx] = tmp
                                rebuildSectionRows()
                            }
                        }
                    }
                    val downBtn = TextView(context).apply {
                        text = "↓"
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        setTextColor(if (idx < states.lastIndex) COLOR_TEXT else 0xFF3E5459.toInt())
                        background = shape(COLOR_CARD_ALT, dp(context, 14).toFloat(), COLOR_BORDER, dp(context, 1))
                        isEnabled = idx < states.lastIndex
                        setOnClickListener {
                            if (idx < states.lastIndex) {
                                val tmp = states[idx + 1]
                                states[idx + 1] = states[idx]
                                states[idx] = tmp
                                rebuildSectionRows()
                            }
                        }
                    }
                    row.addView(upBtn, LinearLayout.LayoutParams(dp(context, 26), dp(context, 26)).apply {
                        rightMargin = dp(context, 4)
                    })
                    row.addView(downBtn, LinearLayout.LayoutParams(dp(context, 26), dp(context, 26)).apply {
                        rightMargin = dp(context, 6)
                    })
                }

                val sw = Switch(context).apply {
                    isChecked = enabled
                    styleTealSwitch(this)
                    setOnCheckedChangeListener { _, checked ->
                        states[idx] = def to checked
                        updateTabs()
                        rebuildSectionRows()
                    }
                }
                row.addView(sw)

                sectionListLayout.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(context, 6)
                })
            }
            if (shown == 0) {
                sectionListLayout.addView(TextView(context).apply {
                    text = "Tidak ada kategori cocok dengan \"$searchQuery\"."
                    setTextColor(COLOR_MUTED)
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(context, 24), 0, dp(context, 24))
                })
            }
        }

        chipsRow.addView(makeChip("Semua Aktif") {
            for (i in states.indices) states[i] = states[i].first to true
            updateTabs()
            rebuildSectionRows()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(context, 6)
        })
        chipsRow.addView(makeChip("Top 5") {
            for (i in states.indices) states[i] = states[i].first to (i < 5)
            updateTabs()
            rebuildSectionRows()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(context, 6)
        })
        chipsRow.addView(makeChip("Urutan Awal") {
            states.clear()
            DEFAULT_SECTIONS.forEach { states.add(it to true) }
            searchQuery = ""
            searchBox.setText("")
            updateTabs()
            rebuildSectionRows()
        })
        sectionsPanel.addView(chipsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(context, 10)
        })
        sectionsPanel.addView(sectionListLayout)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                rebuildSectionRows()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // ===== FOOTER ACTIONS (Bawah, bukan pil kanan atas) =====
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 14))
            background = shape(0xFF0A1112.toInt(), 0f)
        }
        val divider = View(context).apply { setBackgroundColor(COLOR_BORDER) }
        root.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1)))

        val resetBtn = Button(context).apply {
            text = "Reset Default"
            isAllCaps = false
            setTextColor(COLOR_MUTED)
            textSize = 13f
            background = shape(COLOR_CARD, dp(context, 11).toFloat(), COLOR_BORDER, dp(context, 1))
            setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                prefs(context).edit()
                    .remove(KEY_API_HOST)
                    .remove(KEY_AUTO_FALLBACK)
                    .remove(KEY_SECTIONS)
                    .apply()
                selectedHost = DEFAULT_API_HOST
                autoFallback = true
                fbSwitch.isChecked = true
                states.clear()
                DEFAULT_SECTIONS.forEach { states.add(it to true) }
                searchQuery = ""
                searchBox.setText("")
                customHostFeedback.visibility = View.GONE
                rebuildHostCards()
                rebuildSectionRows()
                updateTabs()
                Toast.makeText(context, "Konfigurasi MovieBox direset ke default.", Toast.LENGTH_SHORT).show()
            }
        }
        val saveBtn = Button(context).apply {
            text = "Simpan & Terapkan"
            isAllCaps = false
            setTextColor(0xFF042F2E.toInt())
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            background = shape(COLOR_TEAL_LIGHT, dp(context, 11).toFloat())
            setPadding(dp(context, 18), dp(context, 10), dp(context, 18), dp(context, 10))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                if (states.none { it.second }) {
                    activeTab = 1
                    updateTabs()
                    Toast.makeText(context, "Aktifkan minimal 1 baris beranda.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                saveApiConfig(context, selectedHost, autoFallback)
                saveSectionStates(context, states)
                Toast.makeText(
                    context,
                    "Disimpan (${selectedHost.removePrefix("https://")} · ${states.count { it.second }} baris). Buka ulang beranda MovieBox.",
                    Toast.LENGTH_LONG
                ).show()
                dialog.dismiss()
            }
        }
        footer.addView(resetBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(context, 10)
        })
        footer.addView(saveBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(footer)

        // Hook tab switcher
        tabServer.setOnClickListener {
            activeTab = 0
            contentScroll.scrollTo(0, 0)
            updateTabs()
        }
        tabSections.setOnClickListener {
            activeTab = 1
            contentScroll.scrollTo(0, 0)
            updateTabs()
        }

        rebuildHostCards()
        rebuildSectionRows()
        updateTabs()

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val targetWidth = (dm.widthPixels * 0.93f).toInt().coerceAtMost(dp(context, 500))
            setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }
}
