package com.andrerinas.openheadunit.utils

/**
 * The words [WirelessSetupProbe] prints for the values it reads. Pure, so what a report says for a
 * given value can be pinned in a test.
 *
 * Nothing here returns a saved value itself: a hotspot name or key comes back only as yes/no, a
 * length range and whether it is plain ASCII. The report filter drops any line holding one of the
 * words it treats as secret, so none of these words appear here either.
 */
internal object WirelessSetupLabels {

    fun yesNo(value: Boolean?): String = when (value) {
        true -> "yes"
        false -> "no"
        null -> "unknown"
    }

    /** Printable ASCII only (0x20..0x7e). Anything else is a character some phones cannot match. */
    fun isPlainAscii(text: String): Boolean = text.all { it in ' '..'~' }

    /** "empty", "<8", "8-63" or ">63": the range a WPA2 key must fall in, without the key. */
    fun keyLengthBucket(key: String): String = when {
        key.isEmpty() -> "empty"
        key.length < 8 -> "<8"
        key.length <= 63 -> "8-63"
        else -> ">63"
    }

    /** Whether a hotspot name was saved, and what about it could stop a phone from joining. */
    fun hotspotName(name: String): String {
        if (name.isEmpty()) return "no"
        val notes = mutableListOf("yes")
        notes += if (isPlainAscii(name)) "plain ASCII" else "contains non-ASCII characters — some phones cannot match it"
        if (name != name.trim()) notes += "starts or ends with a space"
        if (name.toByteArray(Charsets.UTF_8).size > 32) notes += "longer than 32 bytes"
        return notes.joinToString(", ")
    }

    /** Whether a hotspot key was saved, its length range and whether it is plain ASCII. */
    fun hotspotKey(key: String): String {
        if (key.isEmpty()) return "no"
        val ascii = if (isPlainAscii(key)) "plain ASCII" else "contains non-ASCII characters"
        return "yes, length ${keyLengthBucket(key)}, $ascii"
    }

    /** [Settings.staticBSSID]: "0" (its default) or empty means Auto. */
    fun staticBssidSet(value: String?): Boolean = !(value.isNullOrBlank() || value.trim() == "0")

    /** [Settings.connectionModes], by key. Empty means nothing chosen yet, which allows everything. */
    fun connectionModes(keys: Collection<String>): String = when {
        keys.isEmpty() -> "none chosen (all allowed)"
        "wifi" !in keys -> keys.sorted().joinToString() + " — WiFi not chosen, so wireless stays off"
        else -> keys.sorted().joinToString()
    }

    /** [Settings.wifiConnectionMode]. */
    fun wirelessMode(mode: Int): String = "$mode (" + when (mode) {
        0 -> "manual"
        1 -> "auto, head unit server"
        2 -> "helper app"
        3 -> "native Android Auto"
        else -> "unknown"
    } + ")"

    /** [Settings.nativeApTransport]. */
    fun nativeTransport(transport: Int): String = "$transport (" + when (transport) {
        0 -> "WiFi Direct"
        1 -> "car hotspot"
        2 -> "app hotspot"
        else -> "unknown"
    } + ")"

    /** `AppOpsManager.MODE_*`. */
    fun appOpMode(mode: Int): String = when (mode) {
        0 -> "allowed"
        1 -> "ignored"
        2 -> "errored"
        3 -> "default"
        4 -> "foreground"
        else -> "other $mode"
    }

    /** `AudioManager.MODE_*`. */
    fun audioMode(mode: Int): String = when (mode) {
        0 -> "normal"
        1 -> "ringtone"
        2 -> "in_call"
        3 -> "in_communication"
        else -> "other $mode"
    }

    /**
     * `ActivityManager.RunningAppProcessInfo.IMPORTANCE_*`. Android 8 moved perceptible and
     * cant_save_state, and Android 9 moved top_sleeping, so both values of each are named.
     */
    fun importance(importance: Int): String = when (importance) {
        100 -> "foreground"
        125 -> "foreground_service"
        130, 230 -> "perceptible"
        150, 325 -> "top_sleeping"
        170, 350 -> "cant_save_state"
        200 -> "visible"
        300 -> "service"
        400 -> "cached"
        500 -> "empty"
        1000 -> "gone"
        else -> "other"
    } + " ($importance)"

    /** `BluetoothDevice.BOND_*`. */
    fun bondState(state: Int): String = when (state) {
        10 -> "none"
        11 -> "bonding"
        12 -> "bonded"
        else -> "other $state"
    }

    /** `BluetoothClass.Device.Major.*`, or "unknown" when the device has no class. */
    fun majorClass(major: Int?): String = when (major) {
        null -> "unknown"
        0x0000 -> "misc"
        0x0100 -> "computer"
        0x0200 -> "phone"
        0x0300 -> "networking"
        0x0400 -> "audio/video"
        0x0500 -> "peripheral"
        0x0600 -> "imaging"
        0x0700 -> "wearable"
        0x0800 -> "toy"
        0x0900 -> "health"
        0x1F00 -> "uncategorized"
        else -> "other $major"
    }

    /** `BluetoothDevice.DEVICE_TYPE_*`. An LE-only device cannot carry the RFCOMM handshake. */
    fun deviceType(type: Int): String = when (type) {
        0 -> "unknown"
        1 -> "classic"
        2 -> "LE only"
        3 -> "dual"
        else -> "other $type"
    }
}
