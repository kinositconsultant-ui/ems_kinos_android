package tl.kinos.employeeattendance

import android.content.Context

object BackendConfig {
    private const val PREFS_NAME = "backend_config"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_WEB_PROFILE = "web_profile"

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun baseUrl(context: Context): String =
        preferences(context).getString(KEY_BASE_URL, null) ?: defaultBaseUrl()

    fun defaultBaseUrl(): String = BuildConfig.BACKEND_BASE_URL

    fun webProfile(context: Context): String? = preferences(context).getString(KEY_WEB_PROFILE, null)

    // Store the server and its session boundary together. A null origin restores the default.
    fun setBaseUrl(context: Context, origin: TrustedOrigin?, profile: String): Boolean {
        val prefs = preferences(context)
        val previousUrl = prefs.getString(KEY_BASE_URL, null)
        val previousProfile = prefs.getString(KEY_WEB_PROFILE, null)
        if (prefs.edit().putString(KEY_WEB_PROFILE, profile).putString(KEY_BASE_URL, origin?.baseUrl).commit()) {
            return true
        }
        // SharedPreferences also updates its in-memory map when the disk write fails.
        prefs.edit().putString(KEY_WEB_PROFILE, previousProfile).putString(KEY_BASE_URL, previousUrl).commit()
        return false
    }

    fun hasOverride(context: Context): Boolean = preferences(context).contains(KEY_BASE_URL)

    fun restoreDefaultWithoutSwitch(context: Context): Boolean {
        val prefs = preferences(context)
        val previousUrl = prefs.getString(KEY_BASE_URL, null)
        if (prefs.edit().remove(KEY_BASE_URL).commit()) return true
        prefs.edit().putString(KEY_BASE_URL, previousUrl).commit()
        return false
    }
}
