package com.cinemabox

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentContainerView
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * إعدادات CinemaBox: تسجيل الدخول بالإيميل (للمفضلة) + تشغيل / إيقاف كل قسم وكل مجموعة.
 * المفاتيح تأتي من CinemaBoxRows، ويقرأها CinemaBoxProvider.mainPage.
 */
class CinemaBoxSettings : BottomSheetDialogFragment() {

    private var prefsContainerId: Int = View.NO_ID

    private fun dp(dp: Int): Int = (dp * resources.displayMetrics.density + 0.5f).toInt()

    class PrefsFragment : PreferenceFragmentCompat() {

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            buildScreen()
        }

        /** يُعاد بناء الشاشة بعد تسجيل الدخول / الخروج ليتغير قسم الحساب. */
        private fun buildScreen() {
            val context = requireContext()
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val loggedIn = CinemaBoxAuth.isLoggedIn(prefs)

            val screen = preferenceManager.createPreferenceScreen(context)
            preferenceScreen = screen

            // ---- الحساب
            val account = PreferenceCategory(context).apply { title = "الحساب" }
            screen.addPreference(account)
            if (loggedIn) {
                account.addPreference(Preference(context).apply {
                    title = "مسجّل الدخول"
                    summary = CinemaBoxAuth.displayName(prefs)
                    isSelectable = false
                })
                account.addPreference(Preference(context).apply {
                    title = "تسجيل الخروج"
                    summary = "سيختفي صف المفضلة من الصفحة الرئيسية"
                    setOnPreferenceClickListener {
                        CinemaBoxAuth.logout(prefs)
                        buildScreen()
                        true
                    }
                })
            } else {
                account.addPreference(Preference(context).apply {
                    title = "تسجيل الدخول بالإيميل"
                    summary = "للوصول إلى مفضلتك كمجموعة في الصفحة الرئيسية"
                    setOnPreferenceClickListener {
                        showLoginDialog()
                        true
                    }
                })
            }

            // ---- الأقسام والمجموعات
            fun addGroup(title: String, rows: List<CinemaBoxRows.Row>) {
                val category = PreferenceCategory(context).apply { this.title = title }
                screen.addPreference(category)
                rows.forEach { row ->
                    category.addPreference(
                        SwitchPreferenceCompat(context).apply {
                            key = CinemaBoxRows.prefKey(row)
                            this.title = row.title
                            if (row.data == CinemaBoxRows.FAVORITES && !loggedIn) {
                                summary = "يتطلب تسجيل الدخول"
                            }
                            setDefaultValue(true)
                        }
                    )
                }
            }

            addGroup("الأقسام", CinemaBoxRows.sections)
            addGroup("المجموعات", CinemaBoxRows.collections)
        }

        private fun showLoginDialog() {
            val ctx = requireContext()
            val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)

            fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(24), dp(22), dp(14))
                background = GradientDrawable().apply {
                    setColor(0xFF1B1B2F.toInt())
                    cornerRadius = dp(22).toFloat()
                }
            }

            card.addView(TextView(ctx).apply {
                text = "تسجيل الدخول"
                textSize = 19f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(16))
            })

            fun inputField(hintText: String, password: Boolean): EditText = EditText(ctx).apply {
                hint = hintText
                setHintTextColor(0xFF8A8AA0.toInt())
                setTextColor(Color.WHITE)
                textSize = 15f
                setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT or (
                    if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                )
                background = GradientDrawable().apply {
                    setColor(0xFF26263F.toInt())
                    cornerRadius = dp(12).toFloat()
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            val emailField = inputField("البريد الإلكتروني أو اسم المستخدم", false)
            val passwordField = inputField("كلمة المرور", true)
            card.addView(emailField)
            card.addView(passwordField)

            val status = TextView(ctx).apply {
                textSize = 13f
                setTextColor(0xFFFF7B7B.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, dp(8))
                visibility = View.GONE
            }
            card.addView(status)

            val dlg = AlertDialog.Builder(ctx).create()

            val loginButton = Button(ctx).apply {
                text = "دخول"
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                textSize = 15f
                isAllCaps = false
                stateListAnimator = null
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFF2AABEE.toInt(), 0xFF1D86C9.toInt())
                ).apply { cornerRadius = dp(24).toFloat() }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
                ).apply { bottomMargin = dp(6) }
            }
            card.addView(loginButton)

            card.addView(TextView(ctx).apply {
                text = "إلغاء"
                textSize = 14f
                setTextColor(0xFF8A8AA0.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(4))
                setOnClickListener { dlg.dismiss() }
            })

            loginButton.setOnClickListener {
                val user = emailField.text.toString().trim()
                val password = passwordField.text.toString()
                if (user.isEmpty() || password.isEmpty()) {
                    status.text = "أدخل البريد الإلكتروني وكلمة المرور"
                    status.visibility = View.VISIBLE
                    return@setOnClickListener
                }

                loginButton.isEnabled = false
                loginButton.text = "جارٍ تسجيل الدخول..."
                status.visibility = View.GONE

                CoroutineScope(Dispatchers.IO).launch {
                    val error = CinemaBoxAuth.login(prefs, user, password)
                    activity?.runOnUiThread {
                        if (error == null) {
                            dlg.dismiss()
                            if (isAdded) {
                                buildScreen()
                                Toast.makeText(ctx, "تم تسجيل الدخول ✅", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            loginButton.isEnabled = true
                            loginButton.text = "دخول"
                            status.text = error
                            status.visibility = View.VISIBLE
                        }
                    }
                }
            }

            dlg.setView(card)
            dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dlg.show()
        }
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)
            ?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.let { sheet -> sheet.background = null }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#181926"))
                cornerRadii = floatArrayOf(
                    dp(24).toFloat(), dp(24).toFloat(),
                    dp(24).toFloat(), dp(24).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
        }

        root.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#45475A"))
                cornerRadius = dp(3).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(20)
            }
        })

        root.addView(TextView(ctx).apply {
            text = "إعدادات Cinema Box"
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#CAD3F5"))
            gravity = Gravity.CENTER
        })

        root.addView(TextView(ctx).apply {
            text = "سجّل الدخول للوصول إلى مفضلتك، واختر ما يظهر في الصفحة الرئيسية"
            textSize = 12.5f
            setTextColor(Color.parseColor("#8087A2"))
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(16))
        })

        prefsContainerId = View.generateViewId()
        root.addView(FragmentContainerView(ctx).apply {
            id = prefsContainerId
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(420)
            )
        })

        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (prefsContainerId != View.NO_ID && childFragmentManager.findFragmentById(prefsContainerId) == null) {
            childFragmentManager.beginTransaction()
                .replace(prefsContainerId, PrefsFragment())
                .commit()
        }
    }
}
