package com.indo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LayarAsiaPlugin : Plugin() {
    override fun load(context: Context) {
        val api = LayarAsia()
        registerMainAPI(api)
        // Tombol pengaturan (⚙): tools centang Cloudflare manual.
        openSettings = { ctx -> LayarAsiaVerify.showSettings(ctx, api.mainUrl) }
    }
}
