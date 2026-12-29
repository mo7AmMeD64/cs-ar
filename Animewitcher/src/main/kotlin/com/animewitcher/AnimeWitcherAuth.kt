package com.animewitcher

import android.content.SharedPreferences
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.URLEncoder

/** تسجيل الدخول (Firebase Auth) وقراءة المفضلة من Firestore. لا تُحفظ كلمة المرور. */
object AnimeWitcherAuth {
    private const val API_KEY = "AIzaSyAcbWRwfFNnCpoydDXlEALWnM_TYVcJOMU"
    private const val BASE =
        "https://firestore.googleapis.com/v1/projects/animewitcher-1c66d/databases/(default)/documents"
    private val APP_HEADERS = mapOf(
        "X-Android-Package" to "com.anime.witcher",
        "X-Android-Cert" to "61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81",
    )

    private const val REFRESH = "aw_refresh_token"
    private const val UID = "aw_uid"
    private const val EMAIL = "aw_email"
    private const val PATH = "aw_fav_path"

    fun isLoggedIn(prefs: SharedPreferences) = !prefs.getString(REFRESH, null).isNullOrBlank()
    fun email(prefs: SharedPreferences) = prefs.getString(EMAIL, "").orEmpty()
    fun logout(prefs: SharedPreferences) {
        prefs.edit().remove(REFRESH).remove(UID).remove(EMAIL).remove(PATH).apply()
    }

    /** null = نجح، وإلا نص الخطأ. */
    suspend fun login(prefs: SharedPreferences, email: String, password: String): String? = try {
        val res = app.post(
            "https://www.googleapis.com/identitytoolkit/v3/relyingparty/verifyPassword?key=$API_KEY",
            headers = APP_HEADERS,
            json = mapOf("email" to email, "password" to password, "returnSecureToken" to true),
        )
        val json = JSONObject(res.text)
        val refresh = json.optString("refreshToken")
        if (res.code == 200 && refresh.isNotBlank()) {
            prefs.edit()
                .putString(REFRESH, refresh)
                .putString(UID, json.optString("localId"))
                .putString(EMAIL, json.optString("email", email))
                .remove(PATH)
                .apply()
            null
        } else {
            "فشل الدخول: " + (json.optJSONObject("error")?.optString("message") ?: res.code.toString())
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "تعذّر الاتصال: ${e.message}"
    }

    private suspend fun idToken(prefs: SharedPreferences): String? {
        val refresh = prefs.getString(REFRESH, null) ?: return null
        val res = app.post(
            "https://securetoken.googleapis.com/v1/token?key=$API_KEY",
            headers = APP_HEADERS,
            data = mapOf("grant_type" to "refresh_token", "refresh_token" to refresh),
        )
        return JSONObject(res.text).optString("id_token").takeIf { it.isNotBlank() }
    }

    /** الأماكن المحتملة للمفضلة (اسماء المجموعات مأخوذة من التطبيق الأصلي). */
    private fun candidates(prefs: SharedPreferences): List<String> {
        val ids = listOf(prefs.getString(UID, "").orEmpty(), email(prefs))
            .filter { it.isNotBlank() }
            .map { URLEncoder.encode(it, "UTF-8") }
        return listOf("fav_anime", "user_fav").flatMap { sub ->
            listOf("users_ver2", "users").flatMap { root -> ids.map { "$root/$it/$sub" } }
        }
    }

    private suspend fun get(path: String, token: String): Pair<Int, JSONObject> {
        val res = app.get("$BASE/$path", headers = mapOf("Authorization" to "Bearer $token"))
        return res.code to JSONObject(res.text)
    }

    private suspend fun readAll(path: String, token: String): List<JSONObject> {
        val all = ArrayList<JSONObject>()
        var page = ""
        do {
            val (code, json) = get("$path?pageSize=300$page", token)
            if (code != 200) break
            val docs = json.optJSONArray("documents") ?: break
            for (i in 0 until docs.length()) all.add(docs.getJSONObject(i))
            val next = json.optString("nextPageToken")
            page = if (next.isBlank()) "" else "&pageToken=" + URLEncoder.encode(next, "UTF-8")
        } while (page.isNotEmpty() && all.size < 1500)
        return all
    }

    /** وثائق المفضلة من أول مسار يحتوي بيانات. */
    suspend fun favorites(prefs: SharedPreferences): List<JSONObject> {
        val token = idToken(prefs) ?: return emptyList()
        val saved = prefs.getString(PATH, null)
        for (path in listOfNotNull(saved) + candidates(prefs)) {
            val docs = readAll(path, token)
            if (docs.isNotEmpty()) {
                prefs.edit().putString(PATH, path).apply()
                return docs
            }
        }
        return emptyList()
    }

    /** تقرير تشخيصي: أسماء الحقول فقط، بدون قيم أو توكنات. */
    suspend fun report(prefs: SharedPreferences): String = try {
        val token = idToken(prefs)
        if (token == null) "تعذّر تجديد الجلسة، سجّل الدخول مجدداً" else {
            val uid = prefs.getString(UID, "").orEmpty()
            val paths = listOf("users_ver2/$uid", "users/$uid") + candidates(prefs)
            val lines = ArrayList<String>()
            for (path in paths) {
                val (code, json) = get(path, token)
                val docs = json.optJSONArray("documents")
                val fields = (docs?.optJSONObject(0) ?: json).optJSONObject("fields")
                val names = fields?.keys()?.asSequence()?.joinToString(",").orEmpty()
                val shown = path.replace(uid, "{uid}")
                    .replace(URLEncoder.encode(email(prefs), "UTF-8"), "{email}")
                lines.add("$shown -> $code docs=${docs?.length() ?: 0} [$names]")
            }
            lines.joinToString("\n")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "خطأ: ${e.message}"
    }
}
