package com.cinemabox

import android.content.Context
import androidx.fragment.app.FragmentActivity
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CinemaBoxPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(CinemaBoxProvider(context))

        openSettings = { activityContext ->
            (activityContext as? FragmentActivity)?.let { activity ->
                CinemaBoxSettings().show(activity.supportFragmentManager, "CinemaBoxSettings")
            }
        }
    }
}
