package com.cineruv

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.widget.EditText
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CineruvPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences("cineruv_settings", Context.MODE_PRIVATE)
        registerMainAPI(Cineruv(prefs))
        openSettings = { ctx -> settings(ctx, prefs) }
    }

    private fun settings(ctx: Context, prefs: SharedPreferences) {
        val keys = arrayOf("arabic_titles", "spare_subs", "english_subs", "server_cinejoy-ultra", "server_vidnest", "server_vidzee")
        val labels = arrayOf("العناوين والوصف بالعربية", "ترجمة عربية احتياطية (sub.1x2.space)", "إظهار الترجمة الإنجليزية", "سيرفر Nebula", "سيرفر VidNest", "سيرفر VidZee")
        val checked = BooleanArray(keys.size) { prefs.getBoolean(keys[it], true) }
        AlertDialog.Builder(ctx)
            .setTitle("إعدادات Cineruv")
            .setMultiChoiceItems(labels, checked) { _, index, value ->
                prefs.edit().putBoolean(keys[index], value).apply()
            }
            .setPositiveButton("تم", null)
            .setNeutralButton("مفتاح TMDB") { _, _ -> keyDialog(ctx, prefs) }
            .show()
    }

    private fun keyDialog(ctx: Context, prefs: SharedPreferences) {
        val input = EditText(ctx).apply {
            hint = "اتركه فارغاً لاستخدام المفتاح المدمج"
            setText(prefs.getString("tmdb_key", ""))
        }
        AlertDialog.Builder(ctx)
            .setTitle("مفتاح TMDB")
            .setView(input)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                prefs.edit().putString("tmdb_key", input.text.toString().trim()).apply()
            }
            .show()
    }
}
