package com.andrerinas.openheadunit.vehicle

import java.io.File
import java.util.zip.ZipFile

/**
 * Reads the values of a class's `static final int` fields straight out of dex files, without loading
 * the class.
 *
 * Used for the binder command numbers (`TRANSACTION_getGear` and so on) of the TS car adapter, which
 * live in the car's own /system/framework/ts-framework.jar. They move between firmware builds, so
 * they are looked up by name on the car rather than written down. Reflection cannot read them: on a
 * Sealion 7 those fields are hidden-API blocked for an ordinary app. The jar itself is world-readable.
 * (Approach and the finding from github.com/jasoisjaso/byd-nag-killer, MIT; this is a separate
 * implementation following the dex format specification.)
 *
 * Pure JVM code, so it is tested on the build machine.
 */
internal object DexConstants {

    private const val HEADER_SIZE = 0x70
    private const val VALUE_INT = 0x04
    private const val VALUE_ARRAY = 0x1c
    private const val VALUE_ANNOTATION = 0x1d
    private const val VALUE_NULL = 0x1e
    private const val VALUE_BOOLEAN = 0x1f

    /**
     * For each class whose descriptor ("Lcom/x/Y\$Stub;") passes [wanted], its static int constants
     * by field name, from every dex file in the jar. Classes not found are absent from the result.
     */
    fun readJar(file: File, wanted: (String) -> Boolean): Map<String, Map<String, Int>> {
        val found = HashMap<String, Map<String, Int>>()
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.name.startsWith("classes") || !entry.name.endsWith(".dex")) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                // The first definition wins, as it does for a class loader.
                found.putAll(read(bytes) { wanted(it) && it !in found })
            }
        }
        return found
    }

    fun readJar(file: File, descriptors: Set<String>): Map<String, Map<String, Int>> =
        readJar(file) { it in descriptors }

    fun read(dex: ByteArray, descriptors: Set<String>): Map<String, Map<String, Int>> =
        if (descriptors.isEmpty()) emptyMap() else read(dex) { it in descriptors }

    /** As [readJar] for one dex file. Throws [IllegalArgumentException] for a file that is not a readable dex. */
    fun read(dex: ByteArray, wanted: (String) -> Boolean): Map<String, Map<String, Int>> {
        val d = Reader(dex)
        require(dex.size >= HEADER_SIZE && dex[0] == 'd'.code.toByte() && dex[1] == 'e'.code.toByte() &&
            dex[2] == 'x'.code.toByte() && dex[3] == '\n'.code.toByte()) { "not a dex file" }
        val stringIdsOff = d.u4(0x3C)
        val typeIdsSize = d.u4(0x40)
        val typeIdsOff = d.u4(0x44)
        val fieldIdsSize = d.u4(0x50)
        val fieldIdsOff = d.u4(0x54)
        val classDefsSize = d.u4(0x60)
        val classDefsOff = d.u4(0x64)

        val types = HashMap<Int, String>()
        for (i in 0 until typeIdsSize) {
            val name = d.string(stringIdsOff, d.u4(typeIdsOff + 4 * i))
            if (wanted(name)) types[i] = name
        }
        if (types.isEmpty()) return emptyMap()

        val out = HashMap<String, Map<String, Int>>()
        for (c in 0 until classDefsSize) {
            val def = classDefsOff + 32 * c
            val descriptor = types[d.u4(def)] ?: continue
            out[descriptor] = staticInts(d, d.u4(def + 24), d.u4(def + 28)) { field ->
                require(field in 0 until fieldIdsSize) { "field index out of range" }
                d.string(stringIdsOff, d.u4(fieldIdsOff + 8 * field + 4))
            }
        }
        return out
    }

    private fun staticInts(d: Reader, classDataOff: Int, staticValuesOff: Int, fieldName: (Int) -> String): Map<String, Int> {
        if (classDataOff == 0 || staticValuesOff == 0) return emptyMap()
        d.pos = classDataOff
        val staticFields = d.uleb()
        d.uleb() // instance fields
        d.uleb() // direct methods
        d.uleb() // virtual methods
        require(staticFields in 0..65535) { "implausible field count" }
        val fieldIdx = IntArray(staticFields)
        var idx = 0
        for (i in 0 until staticFields) {
            idx += d.uleb()
            d.uleb() // access flags
            fieldIdx[i] = idx
        }

        val out = LinkedHashMap<String, Int>()
        d.pos = staticValuesOff
        // Fields after the last value written keep their default; they are not listed.
        val count = d.uleb()
        for (i in 0 until minOf(count, staticFields)) {
            val head = d.u1()
            val type = head and 0x1f
            val arg = head ushr 5
            if (type == VALUE_INT) {
                out[fieldName(fieldIdx[i])] = d.signed(arg + 1)
            } else {
                d.skipValue(type, arg)
            }
        }
        return out
    }

    private class Reader(private val b: ByteArray) {
        var pos = 0

        private fun at(off: Int): Int {
            require(off >= 0 && off < b.size) { "dex truncated" }
            return b[off].toInt() and 0xff
        }

        fun u4(off: Int): Int = at(off) or (at(off + 1) shl 8) or (at(off + 2) shl 16) or (at(off + 3) shl 24)

        fun u1(): Int = at(pos++)

        fun uleb(): Int {
            var value = 0
            var shift = 0
            var x: Int
            do {
                require(shift < 35) { "bad uleb128" }
                x = u1()
                value = value or ((x and 0x7f) shl shift)
                shift += 7
            } while ((x and 0x80) != 0)
            return value
        }

        /** [size] little-endian bytes, sign-extended to an int. */
        fun signed(size: Int): Int {
            require(size in 1..4) { "bad int width" }
            var v = 0
            for (k in 0 until size) v = v or (u1() shl (8 * k))
            val shift = 32 - 8 * size
            return (v shl shift) shr shift
        }

        /** The string at index [idx]. Names here are ASCII; anything else is read as UTF-8. */
        fun string(stringIdsOff: Int, idx: Int): String {
            val save = pos
            pos = u4(stringIdsOff + 4 * idx)
            uleb() // length in UTF-16 units
            val start = pos
            while (at(pos) != 0) pos += 1
            val text = String(b, start, pos - start, Charsets.UTF_8)
            pos = save
            return text
        }

        fun skipValue(type: Int, arg: Int) {
            when (type) {
                VALUE_ARRAY -> skipArray()
                VALUE_ANNOTATION -> {
                    uleb() // type
                    repeat(uleb()) {
                        uleb() // name
                        val head = u1()
                        skipValue(head and 0x1f, head ushr 5)
                    }
                }
                VALUE_NULL, VALUE_BOOLEAN -> Unit // no bytes follow
                else -> pos += arg + 1 // every sized value: byte, short, char, long, float, string, type...
            }
        }

        private fun skipArray() {
            repeat(uleb()) {
                val head = u1()
                skipValue(head and 0x1f, head ushr 5)
            }
        }
    }
}
