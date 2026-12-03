package com.andrerinas.openheadunit.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DexConstantsTest {

    private val sensorStub = "Lcom/ts/lib/caradapter/sensor/ICarSensorService\$Stub;"
    private val cabinStub = "Lcom/ts/lib/caradapter/cabin/ICabinService\$Stub;"

    @Test
    fun `reads the static int constants of the wanted class only`() {
        val dex = DexBuilder()
            .addClass(cabinStub, listOf("TRANSACTION_getGear" to intValue(116), "TRANSACTION_setSomething" to intValue(117)))
            .addClass(sensorStub, listOf("TRANSACTION_getCurrentSpeed" to intValue(12)))
            .build()

        val found = DexConstants.read(dex, setOf(cabinStub))

        assertEquals(setOf(cabinStub), found.keys)
        assertEquals(mapOf("TRANSACTION_getGear" to 116, "TRANSACTION_setSomething" to 117), found[cabinStub])
    }

    @Test
    fun `sign extends values of every width`() {
        val values = listOf(1, -1, 127, 128, 300, -300, 70_000, -1_807_745_016, Int.MAX_VALUE, Int.MIN_VALUE)
        val dex = DexBuilder()
            .addClass(sensorStub, values.mapIndexed { i, v -> "F$i" to intValue(v) })
            .build()

        val found = DexConstants.read(dex, setOf(sensorStub)).getValue(sensorStub)

        values.forEachIndexed { i, v -> assertEquals("F$i", v, found["F$i"]) }
    }

    @Test
    fun `skips values that are not ints`() {
        val dex = DexBuilder()
            .addClass(sensorStub, listOf(
                "DESCRIPTOR" to stringValue(0),
                "FLAG" to booleanValue(true),
                "NOTHING" to byteArrayOf(0x1e), // null
                "LIST" to byteArrayOf(0x1c, 2, 0x00, 5, 0x00, 6), // array of two bytes
                "TRANSACTION_getCurrentSpeed" to intValue(12),
            ))
            .build()

        assertEquals(mapOf("TRANSACTION_getCurrentSpeed" to 12), DexConstants.read(dex, setOf(sensorStub))[sensorStub])
    }

    @Test
    fun `fields after the last written value are left out`() {
        val dex = DexBuilder()
            .addClass(sensorStub, listOf("A" to intValue(5), "B" to intValue(6)), writtenValues = 1)
            .build()

        assertEquals(mapOf("A" to 5), DexConstants.read(dex, setOf(sensorStub))[sensorStub])
    }

    @Test
    fun `a class that is not there is absent and a predicate finds every stub`() {
        val dex = DexBuilder()
            .addClass(cabinStub, listOf("TRANSACTION_getGear" to intValue(116)))
            .addClass("Lcom/other/Thing;", listOf("X" to intValue(1)))
            .build()

        assertTrue(DexConstants.read(dex, setOf(sensorStub)).isEmpty())
        assertTrue(DexConstants.read(dex, emptySet<String>()).isEmpty())
        val stubs = DexConstants.read(dex) { it.startsWith("Lcom/ts/lib/caradapter/") && it.endsWith("\$Stub;") }
        assertEquals(setOf(cabinStub), stubs.keys)
    }

    @Test
    fun `a file that is not a dex is refused`() {
        for (bytes in listOf(ByteArray(0), ByteArray(200), "PK\u0003\u0004 not a dex".toByteArray())) {
            try {
                DexConstants.read(bytes, setOf(sensorStub))
                fail("expected a refusal for ${bytes.size} bytes")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun `a truncated dex is refused rather than read past its end`() {
        val dex = DexBuilder().addClass(sensorStub, listOf("A" to intValue(5))).build()
        try {
            DexConstants.read(dex.copyOf(dex.size - 3), setOf(sensorStub))
            fail("expected a refusal")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun `reads from every dex file in a jar, first definition winning`() {
        val first = DexBuilder().addClass(sensorStub, listOf("TRANSACTION_getCurrentSpeed" to intValue(12))).build()
        val second = DexBuilder()
            .addClass(sensorStub, listOf("TRANSACTION_getCurrentSpeed" to intValue(99)))
            .addClass(cabinStub, listOf("TRANSACTION_getGear" to intValue(116)))
            .build()
        val jar = File.createTempFile("ts-framework", ".jar")
        try {
            ZipOutputStream(jar.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/MANIFEST.MF")); zip.write("Manifest-Version: 1.0\n".toByteArray()); zip.closeEntry()
                zip.putNextEntry(ZipEntry("classes.dex")); zip.write(first); zip.closeEntry()
                zip.putNextEntry(ZipEntry("classes2.dex")); zip.write(second); zip.closeEntry()
            }

            val found = DexConstants.readJar(jar, setOf(sensorStub, cabinStub))

            assertEquals(12, found[sensorStub]?.get("TRANSACTION_getCurrentSpeed"))
            assertEquals(116, found[cabinStub]?.get("TRANSACTION_getGear"))
            assertFalse(found.containsKey("Lcom/other/Thing;"))
        } finally {
            jar.delete()
        }
    }

    // --- A minimal dex writer: just the sections DexConstants reads. ---

    private fun intValue(v: Int): ByteArray {
        var width = 1
        while (width < 4) {
            val shift = 32 - 8 * width
            if ((v shl shift) shr shift == v) break
            width++
        }
        val out = ByteArray(width + 1)
        out[0] = (((width - 1) shl 5) or 0x04).toByte()
        for (k in 0 until width) out[k + 1] = (v ushr (8 * k)).toByte()
        return out
    }

    private fun stringValue(index: Int): ByteArray = byteArrayOf(0x17, index.toByte())

    private fun booleanValue(value: Boolean): ByteArray = byteArrayOf((((if (value) 1 else 0) shl 5) or 0x1f).toByte())

    private class DexBuilder {
        private val strings = mutableListOf<String>()
        private val types = mutableListOf<Int>()
        private val fields = mutableListOf<Triple<Int, Int, Int>>()
        private class ClassSpec(val type: Int, val fieldIds: List<Int>, val values: List<ByteArray>)
        private val classes = mutableListOf<ClassSpec>()

        private fun str(s: String): Int = strings.indexOf(s).takeIf { it >= 0 } ?: strings.run { add(s); size - 1 }
        private fun type(descriptor: String): Int {
            val s = str(descriptor)
            return types.indexOf(s).takeIf { it >= 0 } ?: types.run { add(s); size - 1 }
        }

        fun addClass(descriptor: String, statics: List<Pair<String, ByteArray>>, writtenValues: Int = statics.size): DexBuilder {
            val t = type(descriptor)
            val intType = type("I")
            val ids = statics.map { (name, _) -> fields.add(Triple(t, intType, str(name))); fields.size - 1 }
            classes += ClassSpec(t, ids, statics.take(writtenValues).map { it.second })
            return this
        }

        fun build(): ByteArray {
            val stringIdsOff = 0x70
            val typeIdsOff = stringIdsOff + 4 * strings.size
            val fieldIdsOff = typeIdsOff + 4 * types.size
            val classDefsOff = fieldIdsOff + 8 * fields.size
            val dataOff = classDefsOff + 32 * classes.size
            val data = ByteArrayOutputStream()
            fun uleb(v: Int) {
                var x = v
                do {
                    var b = x and 0x7f
                    x = x ushr 7
                    if (x != 0) b = b or 0x80
                    data.write(b)
                } while (x != 0)
            }
            val stringOffsets = strings.map { s ->
                val off = dataOff + data.size()
                uleb(s.length); data.write(s.toByteArray(Charsets.UTF_8)); data.write(0)
                off
            }
            val classData = classes.map { c ->
                val classDataOff = dataOff + data.size()
                uleb(c.fieldIds.size); uleb(0); uleb(0); uleb(0)
                var previous = 0
                c.fieldIds.forEachIndexed { i, f -> uleb(if (i == 0) f else f - previous); uleb(0x19); previous = f }
                val staticValuesOff = dataOff + data.size()
                uleb(c.values.size)
                c.values.forEach { data.write(it) }
                classDataOff to staticValuesOff
            }

            val out = ByteBuffer.allocate(dataOff + data.size()).order(ByteOrder.LITTLE_ENDIAN)
            out.put("dex\n035\u0000".toByteArray(Charsets.ISO_8859_1))
            out.putInt(0x38, strings.size); out.putInt(0x3C, stringIdsOff)
            out.putInt(0x40, types.size); out.putInt(0x44, typeIdsOff)
            out.putInt(0x50, fields.size); out.putInt(0x54, fieldIdsOff)
            out.putInt(0x60, classes.size); out.putInt(0x64, classDefsOff)
            stringOffsets.forEachIndexed { i, off -> out.putInt(stringIdsOff + 4 * i, off) }
            types.forEachIndexed { i, s -> out.putInt(typeIdsOff + 4 * i, s) }
            fields.forEachIndexed { i, (cls, type, name) ->
                out.putShort(fieldIdsOff + 8 * i, cls.toShort())
                out.putShort(fieldIdsOff + 8 * i + 2, type.toShort())
                out.putInt(fieldIdsOff + 8 * i + 4, name)
            }
            classes.forEachIndexed { i, c ->
                val def = classDefsOff + 32 * i
                out.putInt(def, c.type)
                out.putInt(def + 24, classData[i].first)
                out.putInt(def + 28, classData[i].second)
            }
            out.position(dataOff)
            out.put(data.toByteArray())
            return out.array()
        }
    }
}
