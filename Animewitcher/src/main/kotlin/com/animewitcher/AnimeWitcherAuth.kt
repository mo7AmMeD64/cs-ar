package com.animewitcher

import android.content.SharedPreferences
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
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
    private const val PATH = "aw_user_doc_id"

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

    /**
     * التطبيق يحفظ المفضلة في users/{معرّف مستند المستخدم}/fav_anime.
     * قواعد Firestore تقبل نفس استعلام التطبيق فقط: uid == ... مع limit 2.
     */
    private suspend fun queryUsers(field: String, value: String, token: String): Pair<String, List<String>> {
        val query = JSONObject(
            """{"structuredQuery":{"from":[{"collectionId":"users"}],"limit":2,
               "where":{"fieldFilter":{"field":{"fieldPath":"$field"},"op":"EQUAL",
               "value":{"stringValue":${JSONObject.quote(value)}}}}}}"""
        )
        val res = app.post(
            "$BASE:runQuery",
            headers = mapOf("Authorization" to "Bearer $token"),
            requestBody = query.toString().toByteArray().toRequestBody("application/json".toMediaType()),
        )
        val found = ArrayList<String>()
        var status = res.code.toString()
        if (res.code == 200) {
            val array = JSONArray(res.text)
            for (i in 0 until array.length()) {
                val name = array.getJSONObject(i).optJSONObject("document")?.optString("name").orEmpty()
                if (name.isNotBlank()) found.add(name.substringAfterLast('/'))
            }
        } else {
            val message = Regex("\"message\"\\s*:\\s*\"([^\"]*)\"").find(res.text)?.groupValues?.get(1)
            status += " " + message.orEmpty()
        }
        return status to found
    }

    /** بحث بالـ uid ثم بالإيميل. */
    private suspend fun userDocIds(prefs: SharedPreferences, token: String): Pair<String, List<String>> {
        val byUid = queryUsers("uid", prefs.getString(UID, "").orEmpty(), token)
        if (byUid.second.isNotEmpty()) return byUid
        val byEmail = queryUsers("email", email(prefs), token)
        return "uid: ${byUid.first} | email: ${byEmail.first}" to byEmail.second
    }

    private suspend fun readAll(docId: String, token: String): Pair<Int, List<JSONObject>> {
        val all = ArrayList<JSONObject>()
        var page = ""
        var status: Int
        do {
            val res = app.get(
                "$BASE/users/${URLEncoder.encode(docId, "UTF-8")}/fav_anime?pageSize=300&orderBy=date%20desc$page",
                headers = mapOf("Authorization" to "Bearer $token"),
            )
            status = res.code
            if (status != 200) break
            val json = JSONObject(res.text)
            val docs = json.optJSONArray("documents") ?: break
            for (i in 0 until docs.length()) all.add(docs.getJSONObject(i))
            val next = json.optString("nextPageToken")
            page = if (next.isBlank()) "" else "&pageToken=" + URLEncoder.encode(next, "UTF-8")
        } while (page.isNotEmpty() && all.size < 3000)
        return status to all
    }

    /** وثائق المفضلة (الأحدث أولاً). */
    suspend fun favorites(prefs: SharedPreferences): List<JSONObject> {
        val token = idToken(prefs) ?: return emptyList()
        prefs.getString(PATH, null)?.let { saved ->
            val docs = readAll(saved, token).second
            if (docs.isNotEmpty()) return docs
        }
        val ids = userDocIds(prefs, token).second + prefs.getString(UID, "").orEmpty()
        for (id in ids.filter { it.isNotBlank() }.distinct()) {
            val docs = readAll(id, token).second
            if (docs.isNotEmpty()) {
                prefs.edit().putString(PATH, id).apply()
                return docs
            }
        }
        return emptyList()
    }

    /** تقرير تشخيصي بدون قيم أو توكنات. */
    suspend fun report(prefs: SharedPreferences): String = try {
        val token = idToken(prefs)
        if (token == null) "تعذّر تجديد الجلسة، سجّل الدخول مجدداً" else {
            val (code, ids) = userDocIds(prefs, token)
            val lines = arrayListOf("بحث المستخدم -> $code وجد=${ids.size}")
            ids.forEachIndexed { i, id ->
                val (status, docs) = readAll(id, token)
                lines.add("حساب ${i + 1}: fav_anime -> $status عدد=${docs.size}")
            }
            lines.joinToString("\n")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "خطأ: ${e.message}"
    }
}
