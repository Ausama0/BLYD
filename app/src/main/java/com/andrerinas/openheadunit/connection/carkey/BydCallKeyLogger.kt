package com.andrerinas.openheadunit.connection.carkey

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.utils.AppLog

/**
 * Records BYD's own trace of the wheel's call keys. Sends nothing anywhere.
 *
 * On DiLink 3 BYD's window manager acts on the hang-up key (314) and the multifunction key (309)
 * before any app sees them; the only trace an app can get is BYD's broadcast
 * `com.byd.btcall.action.CLOSE_BLUETOOTHSETTING` with the key code in "keycode" (DiPlay
 * CarPlayCallKeyPolicy). Whether DiLink 5.0 does the same is what this line in a report answers.
 *
 * Nothing is forwarded to Android Auto, deliberately: Android Auto calls run over the car's own
 * Bluetooth hands-free link, so BYD's phone already answers and ends them with these keys, and a
 * second key to the phone would act twice. The broadcast is never aborted, so BYD's handling stands.
 */
class BydCallKeyLogger : BroadcastReceiver(), CarKeyReceiver {

    companion object {
        const val ACTION_BYD_CALL_KEY = "com.byd.btcall.action.CLOSE_BLUETOOTHSETTING"
    }

    private var context: Context? = null

    override val isSupported: Boolean =
        Build.MANUFACTURER.contains("BYD", ignoreCase = true) || Build.BRAND.contains("BYD", ignoreCase = true)

    override val isSUNeeded = false

    override fun register(context: Context) {
        this.context = context
        ContextCompat.registerReceiver(context, this, IntentFilter(ACTION_BYD_CALL_KEY), ContextCompat.RECEIVER_EXPORTED)
    }

    override fun unregister() {
        context?.unregisterReceiver(this)
        context = null
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_BYD_CALL_KEY) return
        val code = runCatching { intent.getIntExtra("keycode", -1) }.getOrDefault(-1)
        val name = runCatching { KeyEvent.keyCodeToString(code) }.getOrDefault(code.toString())
        AppLog.i("CarKeyReceiver: BYD call-key broadcast, keycode=$code ($name); left to BYD's hands-free phone, not sent to Android Auto")
    }
}
