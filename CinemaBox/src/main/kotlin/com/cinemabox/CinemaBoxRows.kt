package com.cinemabox

import android.content.SharedPreferences

/**
 * Every row that can appear on the extension's home screen.
 * Used by the provider (to build the home page) and by the settings sheet (one switch per row).
 */
object CinemaBoxRows {

    class Row(val data: String, val title: String)

    /** صف المفضلة: يظهر فقط بعد تسجيل الدخول (بيانات الصف = "favorites"). */
    const val FAVORITES = "favorites"

    /** صف New Anime: أحدث الأنمي (categories/8/shows/more). */
    const val NEW_ANIME = "new_anime"

    val sections = listOf(
        Row("home", "الرئيسية"),
        Row("18", "أفلام"),
        Row("20", "مسلسلات"),
        Row("8", "أنمي"),
        Row(NEW_ANIME, "New Anime"),
        Row("9", "برامج تلفزيونية"),
        Row("39", "كرتون"),
        Row("50", "رمضان"),
    )

    val collections = listOf(
        Row(FAVORITES, "المفضلة"),
        Row("collection:6", "Marvel"),
        Row("collection:32", "HBO"),
        Row("collection:19", "Top 250 IMDB"),
        Row("collection:38", "Studio Ghibli"),
        Row("collection:11", "DC"),
        Row("collection:23", "Pixar"),
        Row("collection:25", "Disney"),
        Row("collection:27", "Netflix"),
    )

    val all: List<Row> = sections + collections

    private const val KEY_ORDER = "cinemabox_row_order"

    /**
     * كل الصفوف بالترتيب الذي اختاره المستخدم.
     * الصفوف التي لم تُرتَّب بعد (مثلاً صف جديد في تحديث) تأتي في النهاية بترتيبها الافتراضي.
     */
    fun ordered(prefs: SharedPreferences): List<Row> {
        val saved = prefs.getString(KEY_ORDER, null)
            ?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
        val byData = all.associateBy { it.data }
        val head = saved.mapNotNull { byData[it] }.distinct()
        return head + all.filter { it !in head }
    }

    fun saveOrder(prefs: SharedPreferences, rows: List<Row>) {
        prefs.edit().putString(KEY_ORDER, rows.joinToString(",") { it.data }).apply()
    }

    fun resetOrder(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_ORDER).apply()
    }

    /** يحرّك [row] خطوة واحدة: delta = -1 للأعلى، +1 للأسفل. */
    fun move(prefs: SharedPreferences, row: Row, delta: Int) {
        val list = ordered(prefs).toMutableList()
        val from = list.indexOfFirst { it.data == row.data }
        val to = from + delta
        if (from < 0 || to !in list.indices) return
        val moved = list.removeAt(from)
        list.add(to, moved)
        saveOrder(prefs, list)
    }

    fun prefKey(row: Row): String = "cinemabox_show_" + row.data.replace(':', '_')

    fun isEnabled(prefs: SharedPreferences, row: Row): Boolean =
        prefs.getBoolean(prefKey(row), true)
}
