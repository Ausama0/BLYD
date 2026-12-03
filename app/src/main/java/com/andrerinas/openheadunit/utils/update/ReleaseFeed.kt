package com.andrerinas.openheadunit.utils.update

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** One BLYD release on GitHub that the app can update to. */
data class Release(
    /** The tag as written on GitHub, e.g. "v1.0.4". */
    val tag: String,
    /** The tag without its "v", e.g. "1.0.4"; also the version in the APK's file name. */
    val version: String,
    /** A short, plain-text summary of the release notes; empty when there are none. */
    val notes: String,
    /** "BLYD-1.0.4.apk". */
    val apkName: String,
    /** The release asset's download link (redirects to GitHub's file host). */
    val apkUrl: String,
    /** The APK's size as GitHub reports it, or -1. */
    val apkSize: Long,
    /** The SHA256SUMS.txt asset's download link. */
    val sumsUrl: String,
    val prerelease: Boolean,
)

/**
 * Reads GitHub's list of releases (`GET /repos/{owner}/{repo}/releases`, newest first) and picks the
 * one to offer: the first that is not a draft, whose tag is a version, and that has both the APK and
 * SHA256SUMS.txt fully uploaded. Pre-releases count, since every BLYD release so far is one.
 */
object ReleaseFeed {
    const val SUMS_NAME = "SHA256SUMS.txt"

    fun apkName(version: String) = "BLYD-$version.apk"

    /** The release to offer, or null when the list has none. Throws [JSONException] on text that is not a list. */
    @Throws(JSONException::class)
    fun pick(json: String): Release? {
        val releases = JSONArray(json)
        for (i in 0 until releases.length()) {
            val release = releases.optJSONObject(i) ?: continue
            val usable = fromJson(release) ?: continue
            return usable
        }
        return null
    }

    private fun fromJson(release: JSONObject): Release? {
        if (release.optBoolean("draft", false)) return null
        val tag = release.optString("tag_name", "").trim()
        if (AppVersion.parse(tag) == null) return null
        val version = AppVersion.fromTag(tag)
        val apkName = apkName(version)
        val assets = release.optJSONArray("assets") ?: return null
        var apk: JSONObject? = null
        var sums: JSONObject? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (!isUsable(asset)) continue
            when (asset.optString("name", "")) {
                apkName -> apk = asset
                SUMS_NAME -> sums = asset
            }
        }
        if (apk == null || sums == null) return null
        return Release(
            tag = tag,
            version = version,
            notes = ReleaseNotes.summarize(if (release.isNull("body")) null else release.optString("body", "")),
            apkName = apkName,
            apkUrl = apk.optString("browser_download_url"),
            apkSize = apk.optLong("size", -1L),
            sumsUrl = sums.optString("browser_download_url"),
            prerelease = release.optBoolean("prerelease", false),
        )
    }

    /** Fully uploaded, and downloadable over https only. */
    private fun isUsable(asset: JSONObject): Boolean {
        val state = asset.optString("state", "uploaded")
        val url = asset.optString("browser_download_url", "")
        return state == "uploaded" && url.startsWith("https://")
    }
}

/** Turns a release's Markdown notes into a few plain lines for a dialog or banner. */
object ReleaseNotes {
    const val MAX_LINES = 8
    const val MAX_CHARS = 600

    private val LINK = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val HEADING = Regex("^#{1,6}\\s+")
    private val BULLET = Regex("^[-*+]\\s+")
    private val EMPHASIS = Regex("\\*\\*|__|`")

    fun summarize(body: String?, maxLines: Int = MAX_LINES, maxChars: Int = MAX_CHARS): String {
        if (body.isNullOrBlank()) return ""
        val lines = body.replace("\r", "").split('\n')
            .map { clean(it) }
            .filter { it.isNotEmpty() }
        val out = StringBuilder()
        var truncated = false
        for ((index, line) in lines.withIndex()) {
            if (index >= maxLines) { truncated = true; break }
            val next = if (out.isEmpty()) line else "\n" + line
            if (out.length + next.length > maxChars) {
                val room = maxChars - out.length
                if (room > 1) out.append(next.substring(0, room - 1).trimEnd())
                truncated = true
                break
            }
            out.append(next)
        }
        if (truncated) out.append('…')
        return out.toString()
    }

    private fun clean(raw: String): String {
        var line = raw.trim()
        line = HEADING.replace(line, "")
        val bullet = BULLET.containsMatchIn(line)
        line = BULLET.replace(line, "")
        line = LINK.replace(line) { it.groupValues[1] }
        line = EMPHASIS.replace(line, "")
        line = line.trim()
        if (line.isEmpty()) return ""
        return if (bullet) "• $line" else line
    }
}
