package com.pocketledger.app

import android.content.Context

/** Small settings store. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var aiCategories: Boolean
        get() = sp.getBoolean("ai_categories", true)
        set(v) = sp.edit().putBoolean("ai_categories", v).apply()

    var aiParsing: Boolean
        get() = sp.getBoolean("ai_parsing", true)
        set(v) = sp.edit().putBoolean("ai_parsing", v).apply()

    var modelUrl: String
        get() = sp.getString("model_url", ModelStore.DEFAULT_URL) ?: ModelStore.DEFAULT_URL
        set(v) = sp.edit().putString("model_url", v).apply()

    var dataVersion: Int
        get() = sp.getInt("data_version", 1)
        set(v) = sp.edit().putInt("data_version", v).apply()

    var downloadId: Long
        get() = sp.getLong("download_id", -1L)
        set(v) = sp.edit().putLong("download_id", v).apply()
}
