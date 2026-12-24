package com.cinemabox

import android.content.SharedPreferences
import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * تسجيل الدخول بالإيميل (POST /auth/login) وحفظ الـ JWT.
 * لا تُحفظ كلمة المرور أبداً — فقط التوكن واسم الحساب المعروض في الإعدادات.
 */
object CinemaBoxAuth {

    private const val API = "https://cinema.albox.co/api/v4"
    private const val USER_AGENT =
        "Dalvik/2.1.0 (Linux; U; Android 14; 23043RP34G Build/UKQ1.240624.001)"

    private const val KEY_TOKEN = "cinemabox_jwt"
    private const val KEY_NAME = "cinemabox_user_name"
    private const val KEY_EMAIL = "cinemabox_user_email"
    private const val KEY_DEVICE = "cinemabox_device_id"

    fun token(prefs: SharedPreferences): String? =
        prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun isLoggedIn(prefs: SharedPreferences): Boolean = token(prefs) != null

    /** "الاسم · email" لعرضه في الإعدادات. */
    fun displayName(prefs: SharedPreferences): String {
        val name = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() }
        val email = prefs.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() }
        return listOfNotNull(name, email).joinToString(" · ").ifBlank { "—" }
    }

    /** معرّف جهاز ثابت يُستعمل في تسجيل الدخول وفي طلبات المفضلة. */
    fun deviceId(prefs: SharedPreferences): String {
        prefs.getString(KEY_DEVICE, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val id = (1..16).map { "0123456789abcdef".random() }.joinToString("")
        prefs.edit().putString(KEY_DEVICE, id).apply()
        return id
    }

    fun logout(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_NAME).remove(KEY_EMAIL).apply()
    }

    private fun baseHeaders(deviceId: String): Map<String, String> = mapOf(
        "Accept-Language" to "ar",
        "Device-Id" to deviceId,
        "Device-Model" to "Xiaomi 23043RP34G",
        "Device-OS-Version" to "14",
        "Device-Store" to "googleplay",
        "App-Version" to "4.6.12",
        "X-Hide-Sensitive-Content" to "true",
        "X-Local-Before" to "true",
        "X-ISP-ID" to "1",
        "User-Agent" to USER_AGENT,
    )

    private fun String.toJsonObject(): JsonObject? = try {
        if (isBlank()) null else Json.parseToJsonElement(this).jsonObject
    } catch (e: Exception) {
        null
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    /**
     * يسجّل الدخول ويحفظ التوكن.
     * @return null عند النجاح، أو نص الخطأ (بالعربية) ليُعرض للمستخدم.
     */
    suspend fun login(prefs: SharedPreferences, userOrEmail: String, password: String): String? {
        return try {
            val deviceId = deviceId(prefs)
            val res = app.post(
                "$API/auth/login",
                headers = baseHeaders(deviceId),
                json = mapOf(
                    "username_or_email" to userOrEmail.trim(),
                    "password" to password,
                ),
            )
            val body = res.text.toJsonObject()
            val jwt = body?.str("jwt")

            if (res.code !in 200..299 || jwt.isNullOrBlank()) {
                val serverMessage = body?.str("message") ?: body?.str("error")
                return serverMessage?.takeIf { it.isNotBlank() && it.length < 120 }
                    ?: when (res.code) {
                        400, 401, 403, 404 -> "البريد الإلكتروني أو كلمة المرور غير صحيحة"
                        else -> "فشل تسجيل الدخول (${res.code})"
                    }
            }

            // الاسم والإيميل للعرض فقط — إن فشل الطلب لا يهم.
            var name: String? = null
            var email: String? = null
            try {
                val profile = app.get(
                    "$API/auth/profile",
                    headers = baseHeaders(deviceId) + ("Authorization" to jwt),
                ).text.toJsonObject()
                name = profile?.str("name") ?: profile?.str("username")
                email = profile?.str("email")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }

            prefs.edit()
                .putString(KEY_TOKEN, jwt)
                .putString(KEY_NAME, name ?: "")
                .putString(KEY_EMAIL, email ?: userOrEmail.trim())
                .apply()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "تعذّر الاتصال بالخادم، تحقق من الإنترنت وحاول مرة أخرى"
        }
    }

    /** هيدرز الطلبات التي تحتاج حساباً (المفضلة). */
    fun authHeaders(prefs: SharedPreferences, base: Map<String, String>): Map<String, String> {
        val token = token(prefs) ?: return base
        return base + mapOf("Device-Id" to deviceId(prefs), "Authorization" to token)
    }
}
