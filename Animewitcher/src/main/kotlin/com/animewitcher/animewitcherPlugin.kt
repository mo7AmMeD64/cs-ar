package com.animewitcher

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@CloudstreamPlugin
class animewitcherPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences("animewitcher_account", Context.MODE_PRIVATE)
        registerMainAPI(AnimeWitcherProvider(prefs))
        openSettings = { ctx ->
            if (AnimeWitcherAuth.isLoggedIn(prefs)) account(ctx, prefs) else login(ctx, prefs)
        }
    }

    private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()

    private fun login(ctx: Context, prefs: SharedPreferences) {
        val email = EditText(ctx).apply {
            hint = "البريد الإلكتروني"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val password = EditText(ctx).apply {
            hint = "كلمة المرور"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(email)
            addView(password)
        }
        AlertDialog.Builder(ctx)
            .setTitle("تسجيل الدخول - AnimeWitcher")
            .setView(box)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("دخول") { _, _ ->
                val e = email.text.toString().trim()
                val p = password.text.toString()
                toast(ctx, "جارٍ تسجيل الدخول...")
                CoroutineScope(Dispatchers.IO).launch {
                    val error = AnimeWitcherAuth.login(prefs, e, p)
                    Handler(Looper.getMainLooper()).post {
                        toast(ctx, error ?: "تم الدخول ✅ أعد فتح الصفحة الرئيسية")
                    }
                }
            }
            .show()
    }

    private fun account(ctx: Context, prefs: SharedPreferences) {
        AlertDialog.Builder(ctx)
            .setTitle(AnimeWitcherAuth.email(prefs))
            .setMessage("مسجّل الدخول. قسم المفضلة يظهر أعلى الصفحة الرئيسية.")
            .setPositiveButton("تم", null)
            .setNegativeButton("تسجيل الخروج") { _, _ -> AnimeWitcherAuth.logout(prefs) }
            .setNeutralButton("فحص المفضلة") { _, _ ->
                toast(ctx, "جارٍ الفحص...")
                CoroutineScope(Dispatchers.IO).launch {
                    val report = AnimeWitcherAuth.report(prefs)
                    Handler(Looper.getMainLooper()).post {
                        AlertDialog.Builder(ctx)
                            .setTitle("نتيجة الفحص")
                            .setMessage(report)
                            .setPositiveButton("نسخ") { _, _ ->
                                val clip = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clip.setPrimaryClip(ClipData.newPlainText("report", report))
                            }
                            .show()
                    }
                }
            }
            .show()
    }
}
