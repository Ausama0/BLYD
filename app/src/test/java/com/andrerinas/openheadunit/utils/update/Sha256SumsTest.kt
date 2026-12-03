package com.andrerinas.openheadunit.utils.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class Sha256SumsTest {
    /** The v1.0.3 release's SHA256SUMS.txt, as published. */
    private val published = "b7a5d669a4d3e910f9c1ae7d1beba208c51a1b6db794bf49e0bfaaefbfcaf641  BLYD-1.0.3.apk\n"
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test
    fun `the published file gives the APK's digest`() {
        assertEquals(
            "b7a5d669a4d3e910f9c1ae7d1beba208c51a1b6db794bf49e0bfaaefbfcaf641",
            Sha256Sums.find(published, "BLYD-1.0.3.apk"),
        )
    }

    @Test
    fun `a file that is not listed gives null`() {
        assertNull(Sha256Sums.find(published, "BLYD-1.0.4.apk"))
        assertNull(Sha256Sums.find("", "BLYD-1.0.3.apk"))
    }

    @Test
    fun `several files, binary marks, paths, CRLF and a BOM are read`() {
        val text = "﻿$a  BLYD-1.0.4.apk\r\n" +
            "${b.uppercase()} *BLYD-1.0.4.aab\r\n" +
            "$a  ./dist/notes.txt\r\n"
        val sums = Sha256Sums.parse(text)
        assertEquals(a, sums["BLYD-1.0.4.apk"])
        // Upper case is normalised; "*" (binary mode) is not part of the name.
        assertEquals(b, sums["BLYD-1.0.4.aab"])
        assertEquals(a, sums["notes.txt"])
        assertEquals(3, sums.size)
    }

    @Test
    fun `the BSD form is read`() {
        assertEquals(a, Sha256Sums.find("SHA256 (BLYD-1.0.4.apk) = $a", "BLYD-1.0.4.apk"))
    }

    @Test
    fun `malformed lines and comments are skipped`() {
        val text = "# checksums\n" +
            "${"a".repeat(63)}  short.apk\n" +
            "${"g".repeat(64)}  not-a-digest.apk\n" +
            "$a\n" +
            "$b  BLYD-1.0.4.apk\n"
        val sums = Sha256Sums.parse(text)
        assertEquals(mapOf("BLYD-1.0.4.apk" to b), sums)
    }

    @Test
    fun `the first line for a name wins`() {
        assertEquals(a, Sha256Sums.find("$a  BLYD.apk\n$b  BLYD.apk\n", "BLYD.apk"))
    }

    @Test
    fun `digests match the standard test vectors`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256Sums.of(ByteArray(0)))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256Sums.of("abc".toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256Sums.of(ByteArrayInputStream("abc".toByteArray(Charsets.US_ASCII))),
        )
    }

    @Test
    fun `digests compare ignoring case`() {
        assertTrue(Sha256Sums.same(a, a.uppercase()))
        assertTrue(Sha256Sums.same(" $a ", a))
        assertFalse(Sha256Sums.same(a, b))
        assertFalse(Sha256Sums.same(null, a))
        assertFalse(Sha256Sums.same(a, null))
        assertFalse(Sha256Sums.same("", ""))
    }
}
