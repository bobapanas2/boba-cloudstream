package com.indo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class DrakorIDToPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DrakorIDTo())
        // Tombol pengaturan (⚙) membuka login resmi lewat halaman situs drakorid.to.
        openSettings = { ctx -> DrakorIDToAuth.showSettings(ctx) }
    }
}
