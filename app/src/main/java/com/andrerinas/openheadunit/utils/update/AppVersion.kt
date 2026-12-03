package com.andrerinas.openheadunit.utils.update

/**
 * BLYD's version numbers, as they appear in release tags ("v1.0.4") and in the installed
 * versionName ("1.0.3", or "1.0.3-test" for a debug build). Compared number by number, so 1.0.10 is
 * newer than 1.0.9 and 1.1 equals 1.1.0.
 */
object AppVersion {
    /** Longest number part accepted, so a part always fits in an Int. */
    private const val MAX_PART_DIGITS = 9

    /**
     * The numbers of [text], or null when it is not a version. A leading "v" and anything after a
     * "-", "+" or space (a "-test" or "-beta.1" suffix, build metadata) are ignored. Only ASCII
     * digits count: a part written with other digits is not a version.
     */
    fun parse(text: String?): List<Int>? {
        var s = text?.trim() ?: return null
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1)
        s = s.substringBefore('-').substringBefore('+').substringBefore(' ')
        if (s.isEmpty()) return null
        val parts = s.split('.')
        for (part in parts) {
            if (part.isEmpty() || part.length > MAX_PART_DIGITS) return null
            if (!part.all { it in '0'..'9' }) return null
        }
        return parts.map { it.toInt() }
    }

    /** Negative when [a] is older than [b], zero when equal, positive when newer. Missing parts are 0. */
    fun compare(a: List<Int>, b: List<Int>): Int {
        val size = maxOf(a.size, b.size)
        for (i in 0 until size) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /**
     * Whether [candidate] (a release tag) is newer than [installed] (the running versionName).
     * A candidate that is not a version is never newer; an installed version that cannot be read
     * counts as 0, so any real release is offered (the installer's own checks still apply).
     */
    fun isNewer(candidate: String?, installed: String?): Boolean {
        val c = parse(candidate) ?: return false
        val i = parse(installed) ?: listOf(0)
        return compare(c, i) > 0
    }

    /** The tag without its leading "v": "v1.0.4" gives "1.0.4". The suffix, if any, is kept. */
    fun fromTag(tag: String): String {
        val t = tag.trim()
        return if (t.startsWith("v") || t.startsWith("V")) t.substring(1) else t
    }
}
