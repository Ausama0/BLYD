package com.andrerinas.openheadunit.utils.report

import android.content.Context

/** Where report sending keeps the GitHub sign-in it was given. */
interface ReportCredentialStore {
    val credential: String?
    fun save(credential: String)
    fun forget()
}

/**
 * The GitHub sign-in for report sending, in its own private preferences file: not in Settings, so
 * a settings export or backup made by the app never carries it.
 */
class GitHubReportAuthStore(context: Context) : ReportCredentialStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override val credential: String? get() = prefs.getString(KEY, null)?.takeIf { it.isNotEmpty() }

    val isSignedIn: Boolean get() = credential != null

    override fun save(credential: String) {
        prefs.edit().putString(KEY, credential).apply()
    }

    override fun forget() {
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        const val PREFS_NAME = "github_report_auth"
        private const val KEY = "credential"
    }
}
