package com.andrerinas.openheadunit.utils

import android.content.Context

/**
 * "Connect automatically when BLYD opens": once per app start, the home screen does what pressing
 * Connect phone does, for the last phone used. With BLYD launched at boot this means starting the
 * car brings Android Auto up without a tap. The app's own hotspot needs BLYD in the foreground to
 * start, which is why this lives on the home screen rather than in the background service.
 *
 * Kept in its own preferences file so it does not touch the shared Settings class.
 */
object AutoConnectOnStart {
    private const val PREFS = "blyd_autoconnect"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_PHONE = "last_phone"

    /** Once per process: coming back to the home screen later must not connect again. */
    @Volatile var doneThisProcess = false
        private set

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** The phone last chosen with Connect phone, so a first-time phone is remembered too. */
    fun rememberPhone(context: Context, address: String) {
        prefs(context).edit().putString(KEY_LAST_PHONE, address).apply()
    }

    fun lastPhone(context: Context, autoStartPhones: Collection<String>): String? =
        prefs(context).getString(KEY_LAST_PHONE, null)?.takeIf { it.isNotBlank() }
            ?: autoStartPhones.firstOrNull()?.takeIf { it.isNotBlank() }

    fun markDone() { doneThisProcess = true }

    /**
     * Connect phone was pressed by hand. An automatic press still waiting for the service to arm
     * stands down: on a Seal 6 (1.0.5) both landed 0.2 s apart and asked for the same phone twice.
     */
    @Volatile var userPressedConnect = false
        private set

    fun noteUserPressedConnect() {
        userPressedConnect = true
        doneThisProcess = true
    }

    /** Pure decision, so it is unit-tested. */
    fun shouldConnect(
        enabled: Boolean,
        alreadyDone: Boolean,
        nativeWireless: Boolean,
        wirelessAllowed: Boolean,
        sessionActive: Boolean,
        phone: String?,
    ): Boolean = enabled && !alreadyDone && nativeWireless && wirelessAllowed && !sessionActive && !phone.isNullOrBlank()

    internal fun resetForTest() { doneThisProcess = false; userPressedConnect = false }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
