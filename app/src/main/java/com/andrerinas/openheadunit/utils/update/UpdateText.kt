package com.andrerinas.openheadunit.utils.update

import android.content.Context
import androidx.core.os.ConfigurationCompat
import com.andrerinas.openheadunit.BuildConfig
import com.andrerinas.openheadunit.R
import java.text.NumberFormat
import java.util.Locale

/** The words for an [UpdateState], for the About screen's status line or a banner. */
object UpdateText {

    fun status(context: Context, state: UpdateState): String = when (state) {
        is UpdateState.Idle -> context.getString(R.string.update_status_installed, BuildConfig.VERSION_NAME)
        is UpdateState.Checking -> context.getString(R.string.update_status_checking)
        is UpdateState.UpToDate -> context.getString(R.string.update_status_up_to_date, state.installedVersion)
        is UpdateState.Available -> context.getString(
            if (state.canInstall) R.string.update_status_available else R.string.update_status_available_page,
            state.version,
        )
        is UpdateState.Downloading -> if (state.progress < 0) {
            context.getString(R.string.update_status_downloading, state.version)
        } else {
            context.getString(R.string.update_status_downloading_progress, state.version, percent(context, state.progress))
        }
        is UpdateState.ReadyToInstall -> context.getString(R.string.update_status_ready, state.version)
        is UpdateState.Installing -> context.getString(R.string.update_status_installing, state.version)
        is UpdateState.Failed -> failure(context, state.reason, state.detail)
    }

    fun failure(context: Context, reason: UpdateFailure, detail: String?): String {
        val message = context.getString(
            when (reason) {
                UpdateFailure.NO_INTERNET -> R.string.update_failed_no_internet
                UpdateFailure.UNREACHABLE -> R.string.update_failed_unreachable
                UpdateFailure.RATE_LIMITED -> R.string.update_failed_rate_limited
                UpdateFailure.BAD_ANSWER -> R.string.update_failed_bad_answer
                UpdateFailure.DOWNLOAD_FAILED -> R.string.update_failed_download
                UpdateFailure.NO_CHECKSUM -> R.string.update_failed_no_checksum
                UpdateFailure.CHECKSUM_MISMATCH -> R.string.update_failed_checksum
                UpdateFailure.NO_SPACE -> R.string.update_failed_no_space
                UpdateFailure.NOT_AN_APK -> R.string.update_failed_not_apk
                UpdateFailure.OTHER_APP -> R.string.update_failed_other_app
                UpdateFailure.NOT_NEWER -> R.string.update_failed_not_newer
                UpdateFailure.OTHER_SIGNER -> R.string.update_failed_other_signer
                UpdateFailure.INSTALL_FAILED -> R.string.update_failed_install
            }
        )
        return if (detail.isNullOrBlank()) message else context.getString(R.string.update_failed_detail, message, detail)
    }

    /** "42%" in the app's language ("٤٢٪" in Arabic). */
    fun percent(context: Context, progress: Int): String {
        val locale = ConfigurationCompat.getLocales(context.resources.configuration).get(0) ?: Locale.getDefault()
        return NumberFormat.getPercentInstance(locale).format(progress.coerceIn(0, 100) / 100.0)
    }
}
