package com.jnaeemx.localtocloud.data

import android.content.Context

/** Small user settings, kept in SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(value) = prefs.edit().putBoolean("wifi_only", value).apply()

    var chargingOnly: Boolean
        get() = prefs.getBoolean("charging_only", false)
        set(value) = prefs.edit().putBoolean("charging_only", value).apply()

    var intervalMinutes: Int
        get() = prefs.getInt("interval_minutes", 60)
        set(value) = prefs.edit().putInt("interval_minutes", value).apply()

    /** Email of the connected Google account, or null if not connected. */
    var accountEmail: String?
        get() = prefs.getString("account_email", null)
        set(value) = prefs.edit().putString("account_email", value).apply()

    /** Drive id of the top "Local to Cloud" folder. */
    var rootFolderId: String?
        get() = prefs.getString("root_folder_id", null)
        set(value) = prefs.edit().putString("root_folder_id", value).apply()

    /** True when a background sync found that Google needs the user to allow access again. */
    var needsSignIn: Boolean
        get() = prefs.getBoolean("needs_sign_in", false)
        set(value) = prefs.edit().putBoolean("needs_sign_in", value).apply()
}
