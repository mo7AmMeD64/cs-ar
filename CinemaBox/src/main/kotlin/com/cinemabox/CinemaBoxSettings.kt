package com.cinemabox

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentContainerView
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * إعدادات CinemaBox: تشغيل / إيقاف كل قسم وكل مجموعة في الصفحة الرئيسية.
 * المفاتيح تأتي من CinemaBoxRows، ويقرأها CinemaBoxProvider.mainPage.
 */
class CinemaBoxSettings : BottomSheetDialogFragment() {

    private var prefsContainerId: Int = View.NO_ID

    private fun dp(dp: Int): Int = (dp * resources.displayMetrics.density + 0.5f).toInt()

    class PrefsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val context = requireContext()
            val screen = preferenceManager.createPreferenceScreen(context)
            preferenceScreen = screen

            fun addGroup(title: String, rows: List<CinemaBoxRows.Row>) {
                val category = PreferenceCategory(context).apply { this.title = title }
                screen.addPreference(category)
                rows.forEach { row ->
                    category.addPreference(
                        SwitchPreferenceCompat(context).apply {
                            key = CinemaBoxRows.prefKey(row)
                            this.title = row.title
                            setDefaultValue(true)
                        }
                    )
                }
            }

            addGroup("الأقسام", CinemaBoxRows.sections)
            addGroup("المجموعات", CinemaBoxRows.collections)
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
            text = "اختر الأقسام والمجموعات التي تظهر في الصفحة الرئيسية"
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
