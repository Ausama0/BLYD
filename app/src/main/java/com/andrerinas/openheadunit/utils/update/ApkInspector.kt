package com.andrerinas.openheadunit.utils.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

/**
 * Reads a downloaded APK before it is installed: it must be this app (same package), newer (higher
 * versionCode) and signed with the installed app's key. Android would refuse the last two itself,
 * but only after the driver has been asked to confirm; this answers first, with a clear reason.
 */
internal object ApkInspector {

    fun inspect(context: Context, apk: File): UpdatePolicy.Verdict {
        val pm = context.packageManager
        val candidate = archiveInfo(pm, apk)
        if (candidate == null) {
            UpdateLog.w("the downloaded file could not be read as an APK")
            return UpdatePolicy.Verdict.NOT_AN_APK
        }
        val installed = installedInfo(pm, context.packageName)
        if (installed == null) {
            UpdateLog.w("could not read the installed app's own package information")
            return UpdatePolicy.Verdict.OTHER_SIGNER
        }
        val installedSigners = currentSigners(installed)
        val candidateSigners = currentSigners(candidate)
        val signersMatch = UpdatePolicy.signersMatch(installedSigners, candidateSigners, lineage(candidate))
        val installedCode = PackageInfoCompat.getLongVersionCode(installed)
        val candidateCode = PackageInfoCompat.getLongVersionCode(candidate)
        val verdict = UpdatePolicy.judge(context.packageName, installedCode, candidate.packageName, candidateCode, signersMatch)
        UpdateLog.i(
            "checked the download: package ${candidate.packageName}, versionCode $candidateCode " +
                "(installed $installedCode), same signer: $signersMatch " +
                "(${installedSigners.size} installed, ${candidateSigners.size} in the file) -> $verdict"
        )
        return verdict
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, apk: File): PackageInfo? {
        // On Android 9 an archive's signingInfo is only filled when GET_SIGNATURES is asked too.
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return try {
            pm.getPackageArchiveInfo(apk.absolutePath, flags)
        } catch (e: RuntimeException) {
            UpdateLog.w("reading the downloaded APK failed: ${UpdateLog.describe(e)}")
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun installedInfo(pm: PackageManager, packageName: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return try {
            pm.getPackageInfo(packageName, flags)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        } catch (e: RuntimeException) {
            UpdateLog.w("reading the installed package failed: ${UpdateLog.describe(e)}")
            null
        }
    }

    /** Fingerprints of the certificates that signed this APK now (no past keys). */
    @Suppress("DEPRECATION")
    private fun currentSigners(info: PackageInfo): Set<String> {
        if (Build.VERSION.SDK_INT >= 28) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                val signers = fingerprints(signingInfo.apkContentsSigners)
                if (signers.isNotEmpty()) return signers
            }
        }
        return fingerprints(info.signatures)
    }

    /** The current signers plus, with a single signer, every key it rotated from. */
    private fun lineage(info: PackageInfo): Set<String> {
        val out = LinkedHashSet(currentSigners(info))
        if (Build.VERSION.SDK_INT >= 28) {
            val signingInfo = info.signingInfo
            if (signingInfo != null && !signingInfo.hasMultipleSigners()) {
                out.addAll(fingerprints(signingInfo.signingCertificateHistory))
            }
        }
        return out
    }

    private fun fingerprints(signatures: Array<out Signature>?): Set<String> {
        if (signatures == null) return emptySet()
        val out = LinkedHashSet<String>()
        for (signature in signatures) {
            out.add(Sha256Sums.of(signature.toByteArray()))
        }
        return out
    }
}
