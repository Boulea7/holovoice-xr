package dev.holovoice.xr.state

import android.content.Context

/**
 * Persists whether the T09 three-step first-launch guide has been completed (or dismissed via
 * "Explore first"). Stored in the app-private SharedPreferences; no account or network data.
 * The permission state itself is always read live from the platform, never cached here.
 */
class OnboardingGuideStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isCompleted(): Boolean = prefs.getBoolean(KEY_GUIDE_COMPLETED, false)

    fun markCompleted() {
        prefs.edit().putBoolean(KEY_GUIDE_COMPLETED, true).apply()
    }

    companion object {
        private const val PREFS_NAME = "holovoice_onboarding"
        private const val KEY_GUIDE_COMPLETED = "three_step_guide_completed_v1"
    }
}
