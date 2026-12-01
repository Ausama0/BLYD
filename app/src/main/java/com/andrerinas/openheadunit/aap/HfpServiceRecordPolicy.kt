package com.andrerinas.openheadunit.aap

/**
 * Whether to publish the stand-in Hands-Free record beside the Android Auto one.
 *
 * The record exists only so a phone sees a hands-free profile while deciding whether this is a head
 * unit. It cannot carry a call: its responder answers like the phone side and negotiates neither a
 * codec nor an audio link. A car's own Bluetooth stack (BYD's included) already advertises
 * Hands-Free, and a second record beside it can win the phone's hands-free reconnect, leaving a link
 * that never finishes setting up and calls that are not heard.
 *
 * Ported from Open Headunit (`HfpServiceRecordPolicy`, commits c86332be and 80057795). Pure: UUIDs
 * as strings, so no ParcelUuid and no adapter.
 */
object HfpServiceRecordPolicy {

    /** Hands-Free, the head unit's half of HFP. Phones advertise Audio Gateway (`0000111f`). */
    const val HANDS_FREE_UUID = "0000111e-0000-1000-8000-00805f9b34fb"

    /**
     * Whether to register the stand-in. A null [localUuids] means the adapter could not be asked,
     * and a question that could not be asked is not a question answered yes: register, as before.
     */
    fun shouldRegisterDummyHfp(localUuids: List<String>?): Boolean {
        if (localUuids == null) return true
        return localUuids.none { it.trim().equals(HANDS_FREE_UUID, ignoreCase = true) }
    }
}
