package com.andrerinas.openheadunit.utils

import android.content.Context

/**
 * Other apps on this unit that answer a phone the way BLYD does. Two of them running at once
 * compete for the phone's Bluetooth call-in and for the one Wi-Fi Direct group the radio can hold,
 * so the report names the ones that are installed and Wi-Fi Direct's log names the likely owner of
 * a group that is not BLYD's. Each package is listed under queries in the manifest.
 */
object InstalledPhoneLinkApps {
    /** DiAuto, which BLYD comes from; Headunit Revived uses the same package name. */
    const val DIAUTO = "com.andrerinas.headunitrevived"
    /** DiPlay, the CarPlay app by DiAuto's developer. */
    const val DIPLAY = "com.shihab.diplay"

    private val known = listOf(DIAUTO to "DiAuto", DIPLAY to "DiPlay")

    fun isInstalled(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)

    /** The installed ones by name, for the report: "DiAuto, DiPlay", or "none". */
    fun describe(context: Context): String = describe(known.filter { isInstalled(context, it.first) }.map { it.second })

    /** Pure, so it is unit-tested. */
    fun describe(installed: List<String>): String = installed.ifEmpty { listOf("none") }.joinToString(", ")
}
