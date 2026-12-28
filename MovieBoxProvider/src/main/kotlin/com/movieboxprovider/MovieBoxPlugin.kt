package com.movieboxprovider

import android.app.AlertDialog
import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MovieBoxPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences("moviebox_settings", Context.MODE_PRIVATE)
        registerMainAPI(MovieBoxProvider(prefs))

        openSettings = { ctx ->
            val checked = booleanArrayOf(prefs.getBoolean(MovieBoxProvider.KEY_FAMILY, false))
            AlertDialog.Builder(ctx)
                .setTitle("إعدادات MovieBox")
                .setMultiChoiceItems(arrayOf("Family Watch (إخفاء محتوى +18)"), checked) { _, _, value ->
                    prefs.edit().putBoolean(MovieBoxProvider.KEY_FAMILY, value).apply()
                }
                .setPositiveButton("تم", null)
                .show()
        }
    }
}
