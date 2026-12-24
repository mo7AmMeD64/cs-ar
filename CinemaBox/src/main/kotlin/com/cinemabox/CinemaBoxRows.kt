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

    val sections = listOf(
        Row("home", "الرئيسية"),
        Row("18", "أفلام"),
        Row("20", "مسلسلات"),
        Row("8", "أنمي"),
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

    fun prefKey(row: Row): String = "cinemabox_show_" + row.data.replace(':', '_')

    fun isEnabled(prefs: SharedPreferences, row: Row): Boolean =
        prefs.getBoolean(prefKey(row), true)
}
