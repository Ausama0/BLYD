package com.andrerinas.openheadunit.utils.report

import android.content.Context

/**
 * The automatic report setting and the times reports were sent, in their own private preferences
 * file (not in Settings, so a settings export or backup never turns it on somewhere else).
 */
class AutoReportPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Off until the driver turns it on on the Diagnostics screen. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** Wall-clock times of the automatic reports sent, oldest first. */
    val sentTimes: List<Long>
        get() = prefs.getString(KEY_SENT, null).orEmpty()
            .split(',')
            .mapNotNull { it.trim().toLongOrNull() }

    fun recordSent(now: Long) {
        prefs.edit().putString(KEY_SENT, AutoReportRateLimit.record(sentTimes, now).joinToString(",")).apply()
    }

    companion object {
        const val PREFS_NAME = "blyd_auto_report"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SENT = "sent_times"
    }
}
