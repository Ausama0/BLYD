package com.andrerinas.openheadunit.utils.update

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * The release's SHA256SUMS.txt, as written by `sha256sum`: one `<digest>  <file name>` per line
 * (a `*` before the name marks binary mode). The BSD form `SHA256 (name) = digest` is read too.
 */
object Sha256Sums {
    private val GNU_LINE = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")
    private val BSD_LINE = Regex("^SHA256\\s*\\((.+)\\)\\s*=\\s*([0-9a-fA-F]{64})$")

    /** File name (without any directory) to its digest in lower case. Lines that do not parse are skipped. */
    fun parse(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (raw in text.removePrefix("﻿").split('\n')) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val gnu = GNU_LINE.matchEntire(line)
            val bsd = if (gnu == null) BSD_LINE.matchEntire(line) else null
            val (digest, name) = when {
                gnu != null -> gnu.groupValues[1] to gnu.groupValues[2]
                bsd != null -> bsd.groupValues[2] to bsd.groupValues[1]
                else -> continue
            }
            val fileName = name.trim().substringAfterLast('/')
            if (fileName.isEmpty()) continue
            // The first line for a name wins. (Map.putIfAbsent needs API 24.)
            if (!out.containsKey(fileName)) out[fileName] = digest.lowercase()
        }
        return out
    }

    /** The digest listed for [fileName], in lower case, or null when the file is not listed. */
    fun find(text: String, fileName: String): String? = parse(text)[fileName]

    fun newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    /** [digest]'s result as 64 lower-case characters. */
    fun format(digest: ByteArray): String {
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            chars[i * 2] = DIGITS[b ushr 4]
            chars[i * 2 + 1] = DIGITS[b and 0x0F]
        }
        return String(chars)
    }

    fun of(bytes: ByteArray): String = format(newDigest().digest(bytes))

    fun of(input: InputStream): String {
        val md = newDigest()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
        }
        return format(md.digest())
    }

    fun of(file: File): String = file.inputStream().use { of(it) }

    /** Whether two digests are the same, ignoring case and surrounding space. */
    fun same(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        val x = a.trim()
        val y = b.trim()
        return x.length == 64 && x.equals(y, ignoreCase = true)
    }

    private val DIGITS = "0123456789abcdef".toCharArray()
}
