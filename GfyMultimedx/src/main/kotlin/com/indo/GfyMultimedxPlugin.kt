package com.indo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class GfyMultimedxPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GfyMultimedx())
        // Tombol pengaturan (⚙) di daftar ekstensi membuka login halaman situs.
        openSettings = { ctx -> GfyAuth.showSettings(ctx) }
    }
}
