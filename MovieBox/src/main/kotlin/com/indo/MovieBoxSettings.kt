package com.indo

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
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
 * Pengaturan lokal MovieBox (mirip menu API Host & Manage Sections):
 * - Memilih host API H5 (default h5-api.aoneroom.com) + cek koneksi host
 * - Menyembunyikan/menampilkan serta mengurutkan ulang 24 kategori beranda
 */
object MovieBoxSettings {
    private const val PREFS = "nonton_indo_prefs"
    private const val KEY_API_HOST = "moviebox_api_host"
    private const val KEY_SECTIONS = "moviebox_home_sections_v1"

    const val DEFAULT_API_HOST = "https://h5-api.aoneroom.com"

    // Catatan jujur: host mobile app (apig.inmoviebox.com, api3..api7.aoneroom.com)
    // memakai /wefeed-mobile-bff dengan signature aplikasi (HTTP 407 tanpa signature);
    // API web H5 aktif yang lolos HTTP 200 adalah h5-api.aoneroom.com.
    val API_HOSTS = listOf(
        "https://h5-api.aoneroom.com",
        "https://api.aoneroom.com"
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

    fun apiBase(context: Context?): String {
        if (context == null) return DEFAULT_API_HOST
        return runCatching {
            prefs(context).getString(KEY_API_HOST, DEFAULT_API_HOST)
                ?.trim()?.trimEnd('/')?.takeIf { it.startsWith("https://") }
        }.getOrNull() ?: DEFAULT_API_HOST
    }

    private fun saveApiBase(context: Context, host: String) {
        prefs(context).edit().putString(KEY_API_HOST, host.trimEnd('/')).apply()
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

    private fun testHost(host: String, onResult: (String) -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        Thread {
            val started = System.currentTimeMillis()
            val msg = try {
                val ts = (System.currentTimeMillis() / 1000).toInt()
                val rev = ts.toString().reversed()
                val md5 = MessageDigest.getInstance("MD5").digest(rev.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val conn = (URL("${host.trimEnd('/')}/wefeed-h5api-bff/ranking-list/content?id=872031290915189720&page=1&perPage=3")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("X-Client-Info", "{\"timezone\":\"Asia/Jakarta\"}")
                    setRequestProperty("X-Request-Lang", "en")
                    setRequestProperty("X-Client-Token", "$ts,$md5")
                    setRequestProperty("Referer", "https://themoviebox.org/")
                }
                val code = conn.responseCode
                val elapsed = System.currentTimeMillis() - started
                conn.disconnect()
                if (code == 200) "SEHAT (HTTP 200, ${elapsed} ms)"
                else "TIDAK COCOK / ERROR (HTTP $code, ${elapsed} ms)"
            } catch (e: Exception) {
                "GAGAL (${e.message ?: "timeout"})"
            }
            handler.post { onResult(msg) }
        }.start()
    }

    fun showSettings(context: Context) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val hostStatus = TextView(context)
        val sectionStatus = TextView(context).apply { setPadding(0, pad / 3, 0, pad / 2) }
        val healthView = TextView(context).apply { setPadding(0, 0, 0, pad / 2) }

        fun refreshLabels() {
            hostStatus.text = "API Host aktif: ${apiBase(context).removePrefix("https://")}"
            val states = loadSectionStates(context)
            val activeCount = states.count { it.second }
            sectionStatus.text = "Kategori beranda aktif: $activeCount / ${states.size}"
        }

        val hostBtn = Button(context).apply { text = "Pilih API Host" }
        val checkBtn = Button(context).apply { text = "Cek koneksi API Host" }
        val manageBtn = Button(context).apply { text = "Manage Sections (urutkan / sembunyikan)" }
        val resetBtn = Button(context).apply { text = "Reset semua ke default" }
        val note = TextView(context).apply {
            setPadding(0, pad / 2, 0, 0)
            text = "Catatan: perubahan kategori berlaku saat beranda MovieBox dibuka ulang / di-refresh. " +
                "Host default (h5-api.aoneroom.com) memakai API web H5 resmi yang stabil."
        }

        hostBtn.setOnClickListener {
            showApiHostDialog(context) {
                refreshLabels()
                healthView.text = ""
            }
        }
        checkBtn.setOnClickListener {
            val h = apiBase(context)
            healthView.text = "Mengecek ${h.removePrefix("https://")}..."
            testHost(h) { res ->
                healthView.text = "Tes host ${h.removePrefix("https://")}: $res"
            }
        }
        manageBtn.setOnClickListener {
            showManageSectionsDialog(context) {
                refreshLabels()
            }
        }
        resetBtn.setOnClickListener {
            prefs(context).edit().remove(KEY_API_HOST).remove(KEY_SECTIONS).apply()
            refreshLabels()
            healthView.text = ""
            Toast.makeText(context, "Pengaturan MovieBox dikembalikan ke default.", Toast.LENGTH_SHORT).show()
        }

        layout.addView(hostStatus)
        layout.addView(sectionStatus)
        layout.addView(healthView)
        layout.addView(hostBtn)
        layout.addView(checkBtn)
        layout.addView(manageBtn)
        layout.addView(resetBtn)
        layout.addView(note)
        refreshLabels()

        AlertDialog.Builder(context)
            .setTitle("MovieBox Settings")
            .setView(ScrollView(context).apply { addView(layout) })
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showApiHostDialog(context: Context, onChanged: () -> Unit) {
        val current = apiBase(context)
        val labels = API_HOSTS.map { it.removePrefix("https://") }.toTypedArray()
        var selected = API_HOSTS.indexOf(current).coerceAtLeast(0)
        AlertDialog.Builder(context)
            .setTitle("Select API Host")
            .setSingleChoiceItems(labels, selected) { _, which -> selected = which }
            .setPositiveButton("Simpan") { _, _ ->
                saveApiBase(context, API_HOSTS[selected])
                onChanged()
                Toast.makeText(context, "API Host disimpan: ${labels[selected]}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showManageSectionsDialog(context: Context, onChanged: () -> Unit) {
        val states = loadSectionStates(context)
        val listLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        fun rebuildRows() {
            listLayout.removeAllViews()
            states.forEachIndexed { idx, (def, enabled) ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val cb = CheckBox(context).apply {
                    text = def.label
                    isChecked = enabled
                    setOnCheckedChangeListener { _, checked ->
                        states[idx] = def to checked
                    }
                }
                val upBtn = Button(context).apply {
                    text = "▲"
                    isEnabled = idx > 0
                    setOnClickListener {
                        if (idx > 0) {
                            val tmp = states[idx - 1]
                            states[idx - 1] = states[idx]
                            states[idx] = tmp
                            rebuildRows()
                        }
                    }
                }
                val downBtn = Button(context).apply {
                    text = "▼"
                    isEnabled = idx < states.lastIndex
                    setOnClickListener {
                        if (idx < states.lastIndex) {
                            val tmp = states[idx + 1]
                            states[idx + 1] = states[idx]
                            states[idx] = tmp
                            rebuildRows()
                        }
                    }
                }
                row.addView(cb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(upBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                row.addView(downBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                listLayout.addView(row)
            }
        }
        rebuildRows()

        AlertDialog.Builder(context)
            .setTitle("Manage Sections")
            .setView(ScrollView(context).apply { addView(listLayout) })
            .setPositiveButton("Simpan") { _, _ ->
                if (states.none { it.second }) {
                    Toast.makeText(context, "Minimal 1 kategori harus aktif.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                saveSectionStates(context, states)
                onChanged()
                Toast.makeText(context, "Susunan kategori disimpan. Buka ulang beranda MovieBox.", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
