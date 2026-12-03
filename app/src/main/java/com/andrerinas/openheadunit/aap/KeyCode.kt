package com.andrerinas.openheadunit.aap

import android.view.KeyEvent
import com.andrerinas.openheadunit.aap.protocol.messages.ScrollWheelEvent // Not directly in supported list, but used in AapTransport
import com.andrerinas.openheadunit.utils.AppLog

object KeyCode {

    val supported = listOf(
        // Standard Android KeyEvents used in the convert method or common
        KeyEvent.KEYCODE_SOFT_LEFT,
        KeyEvent.KEYCODE_SOFT_RIGHT,
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_SEARCH,
        KeyEvent.KEYCODE_CALL,
        KeyEvent.KEYCODE_MUSIC,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_SPACE,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_HEADSETHOOK,
        KeyEvent.KEYCODE_MEDIA_STOP,

        // Additional keys explicitly listed by number in BuildCarConfig.java
        // Mapped to named constants where they exist in KeyEvent
        KeyEvent.KEYCODE_ENDCALL, // 6
        KeyEvent.KEYCODE_0, // 7
        KeyEvent.KEYCODE_1, // 8
        KeyEvent.KEYCODE_2, // 9
        KeyEvent.KEYCODE_3, // 10
        KeyEvent.KEYCODE_4, // 11
        KeyEvent.KEYCODE_5, // 12
        KeyEvent.KEYCODE_6, // 13
        KeyEvent.KEYCODE_7, // 14
        KeyEvent.KEYCODE_8, // 15
        KeyEvent.KEYCODE_9, // 16
        KeyEvent.KEYCODE_STAR, // 17
        KeyEvent.KEYCODE_POUND, // 18

        // Custom/Rotary codes from BuildCarConfig.java (no direct KeyEvent.KEYCODE_X mapping)
        1, // Appears to be a custom keycode
        2, // Appears to be a custom keycode
        81, // Appears to be a custom keycode or old BOOKMARK (actual BOOKMARK is 137)
        224, // KEYCODE_WAKEUP → Voice Command
        264, 265, 267, // STEM_PRIMARY, STEM_1, STEM_3 (steering wheel)
        268, 269, 270, 271, // Rotary controller
        65536, 65537, 65538 // Rotary controller
    ).distinct().sorted()

    /** BYD's KEYCODE_AUTO_MEDIA_VOICE_LP, verified on DiLink 3.0 (Android 10). */
    const val BYD_VOICE_LONG_PRESS = 312

    private val isByd: Boolean by lazy {
        android.os.Build.MANUFACTURER.contains("BYD", ignoreCase = true) ||
            android.os.Build.BRAND.contains("BYD", ignoreCase = true)
    }

    val KeyEvent.isMediaSessionKey: Boolean
        get() = keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                keyCode == KeyEvent.KEYCODE_MEDIA_NEXT ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
                keyCode == KeyEvent.KEYCODE_MEDIA_STOP ||
                keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
                keyCode == KeyEvent.KEYCODE_MEDIA_REWIND

    internal fun convert(keyCode: Int): Int {
        // If it's in our supported list or a standard media key, pass it through.
        // We no longer force ENTER -> DPAD_CENTER here to allow users to map it specifically.
        if (supported.contains(keyCode) ||
            keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
            keyCode == KeyEvent.KEYCODE_MEDIA_REWIND ||
            keyCode == KeyEvent.KEYCODE_MUTE ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return keyCode
        }

        if (keyCode == KeyEvent.KEYCODE_VOICE_ASSIST)
            return KeyEvent.KEYCODE_SEARCH

        // BYD DiLink: a long press on the steering-wheel voice button reaches the foreground app as
        // KEYCODE_AUTO_MEDIA_VOICE_LP (312), a BYD framework keycode, while a short press stays with
        // the BYD assistant. Map the long press to the phone assistant, like a dedicated voice key.
        // Gated to BYD because 312 is not a standard keycode on other head units.
        if (keyCode == BYD_VOICE_LONG_PRESS && isByd)
            return KeyEvent.KEYCODE_SEARCH

        // Return KEYCODE_UNKNOWN for anything else to avoid sending invalid codes to AA. Every such
        // event is logged with what produced it, so a report from a car says what its buttons send.
        AppLog.w(describeUnhandled(keyCode, keyName(keyCode), originOf(keyCode)))
        return KeyEvent.KEYCODE_UNKNOWN
    }

    /**
     * Where a key code last arrived as a [KeyEvent]: what convert() cannot see by itself, kept so an
     * unhandled code is logged with its scan code, input source and device.
     */
    internal data class KeyOrigin(
        val scanCode: Int,
        val source: Int,
        val deviceId: Int,
        val device: String?,
        val path: String,
        val atMs: Long,
    )

    private const val ORIGIN_MAX_AGE_MS = 5_000L

    private val origins = object : LinkedHashMap<Int, KeyOrigin>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, KeyOrigin>?): Boolean = size > 32
    }

    /**
     * Call where a [KeyEvent] arrives (the projection screen, the media session, key broadcasts)
     * before handing its code on. [path] names the route, e.g. "projection".
     */
    fun noteKeyEvent(event: KeyEvent, path: String) {
        val origin = KeyOrigin(event.scanCode, event.source, event.deviceId, builtInDeviceName(event.deviceId),
            path, android.os.SystemClock.uptimeMillis())
        synchronized(origins) { origins[event.keyCode] = origin }
    }

    private fun originOf(keyCode: Int): KeyOrigin? {
        val origin = synchronized(origins) { origins[keyCode] } ?: return null
        return origin.takeIf { android.os.SystemClock.uptimeMillis() - it.atMs <= ORIGIN_MAX_AGE_MS }
    }

    /** The device's name for built-in input devices only: an external one may carry a name its owner gave it. */
    private fun builtInDeviceName(deviceId: Int): String? = try {
        val device = android.view.InputDevice.getDevice(deviceId)
        if (device != null && android.os.Build.VERSION.SDK_INT >= 29 && !device.isExternal) device.name else null
    } catch (_: Throwable) {
        null
    }

    /** Android's name for a code; BYD firmware names its own codes too (e.g. KEYCODE_AUTO_MEDIA_VOICE_LP). */
    private fun keyName(keyCode: Int): String = try {
        KeyEvent.keyCodeToString(keyCode)
    } catch (_: Throwable) {
        keyCode.toString()
    }

    /** The log line for a key BLYD does not send to Android Auto. */
    internal fun describeUnhandled(keyCode: Int, name: String, origin: KeyOrigin?): String {
        val line = StringBuilder("KeyCode: unhandled key ").append(keyCode).append(" (").append(name).append(')')
        if (origin == null) {
            line.append(", scancode and source unknown (not seen as a key event)")
        } else {
            line.append(", scancode=").append(origin.scanCode)
                .append(", source=0x").append(Integer.toHexString(origin.source))
                .append(" (").append(sourceNames(origin.source)).append(')')
                .append(", device=").append(origin.deviceId)
            origin.device?.let { line.append(" '").append(it).append('\'') }
            line.append(", via ").append(origin.path)
        }
        return line.append(" - not sent to Android Auto").toString()
    }

    /** Names of the input source classes in [source], e.g. "keyboard" for 0x101. */
    internal fun sourceNames(source: Int): String {
        val known = listOf(
            android.view.InputDevice.SOURCE_KEYBOARD to "keyboard",
            android.view.InputDevice.SOURCE_DPAD to "dpad",
            android.view.InputDevice.SOURCE_GAMEPAD to "gamepad",
            android.view.InputDevice.SOURCE_TOUCHSCREEN to "touchscreen",
            android.view.InputDevice.SOURCE_MOUSE to "mouse",
            android.view.InputDevice.SOURCE_TRACKBALL to "trackball",
            android.view.InputDevice.SOURCE_TOUCHPAD to "touchpad",
            android.view.InputDevice.SOURCE_JOYSTICK to "joystick",
            ROTARY_ENCODER to "rotary",
        )
        val names = known.filter { (bits, _) -> (source and bits) == bits }.map { it.second }
        return when {
            source == 0 -> "none"
            names.isEmpty() -> "other"
            else -> names.joinToString("+")
        }
    }

    /** InputDevice.SOURCE_ROTARY_ENCODER (API 26), written out for minSdk 16. */
    private const val ROTARY_ENCODER = 0x00400000
}
