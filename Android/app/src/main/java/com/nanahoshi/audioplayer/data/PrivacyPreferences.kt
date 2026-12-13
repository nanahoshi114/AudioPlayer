package com.nanahoshi.audioplayer.data

import android.content.Context

class PrivacyPreferences(context: Context) {
    private val prefs = appPreferences(context, "privacy_prefs")
    private val resume = PreferenceFlow(prefs.getBoolean("resume_progress", true))
    private val recent = PreferenceFlow(prefs.getBoolean("recent_history", true))
    private val search = PreferenceFlow(prefs.getBoolean("search_history", false))

    val resumeProgressEnabled = resume.state
    val recentHistoryEnabled = recent.state
    val searchHistoryEnabled = search.state

    fun setResumeProgressEnabled(enabled: Boolean) = save("resume_progress", resume, enabled)
    fun setRecentHistoryEnabled(enabled: Boolean) = save("recent_history", recent, enabled)
    fun setSearchHistoryEnabled(enabled: Boolean) = save("search_history", search, enabled)

    internal fun admitSearch(text: String, origin: SearchOrigin): String? =
        if (search.value) SearchHistoryAdmission.accept(text, origin) else null

    @Synchronized
    private fun save(key: String, flow: PreferenceFlow<Boolean>, enabled: Boolean) {
        prefs.edit().putBoolean(key, enabled).apply()
        flow.set(enabled)
    }
}
