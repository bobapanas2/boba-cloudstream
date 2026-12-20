package com.indo

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class Dramacool9Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(Dramacool9())
    }
}
