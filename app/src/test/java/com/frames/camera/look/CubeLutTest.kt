package com.frames.camera.look

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException

class CubeLutTest {

    private fun parse(text: String) = CubeLut.parse(text.trimIndent().reader().buffered())

    private fun CubeLut.at(r: Float, g: Float, b: Float) = FloatArray(3).also { sample(r, g, b, it) }

    private val identity2 = """
        # comment line
        TITLE "Tiny identity"
        LUT_3D_SIZE 2

        0 0 0
        1 0 0
        0 1 0
        1 1 0
        0 0 1   # trailing comment
        1 0 1
        0 1 1
        1 1 1
    """

    @Test
    fun parsesTitleSizeAndData() {
        val lut = parse(identity2)
        assertEquals(2, lut.size)
        assertEquals("Tiny identity", lut.title)
        assertArrayEquals(floatArrayOf(0.25f, 0.5f, 0.75f), lut.at(0.25f, 0.5f, 0.75f), 1e-5f)
    }

    @Test
    fun resamplesNonUnitDomain() {
        // Domain 0..2: an input of 1.0 lands half way through the table.
        val lut = parse(identity2.replace("LUT_3D_SIZE 2", "LUT_3D_SIZE 2\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 2 2 2"))
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.5f), lut.at(1f, 1f, 1f), 1e-4f)
    }

    @Test
    fun expandsOneDimensionalTables() {
        val lut = parse(
            """
            LUT_1D_SIZE 2
            1 1 1
            0 0 0
            """,
        )
        assertEquals(33, lut.size)
        assertArrayEquals(floatArrayOf(0.75f, 0.5f, 0.25f), lut.at(0.25f, 0.5f, 0.75f), 1e-4f)
    }

    @Test
    fun acceptsResolveInputRange() {
        val lut = parse(identity2.replace("LUT_3D_SIZE 2", "LUT_3D_SIZE 2\nLUT_3D_INPUT_RANGE 0 1"))
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), lut.at(0.1f, 0.2f, 0.3f), 1e-5f)
    }

    @Test
    fun rejectsBrokenFiles() {
        assertThrows(IOException::class.java) { parse("0 0 0\n1 1 1") }  // no size
        assertThrows(IOException::class.java) { parse("LUT_3D_SIZE 2\n0 0 0\n1 0 0") }  // too short
        assertThrows(IOException::class.java) { parse("LUT_3D_SIZE 2\n0 0 zero") }  // bad number
        assertThrows(IOException::class.java) { parse("LUT_3D_SIZE 400\n0 0 0") }  // absurd size
    }

    @Test
    fun builtInLooksAreValid() {
        val dir = File("src/main/assets/luts")
        val files = dir.listFiles { f -> f.name.endsWith(".cube") }!!.sortedBy { it.name }
        assertEquals(11, files.size)
        for (f in files) {
            val lut = f.bufferedReader().use { CubeLut.parse(it) }
            assertEquals(f.name, 33, lut.size)
            assertEquals(f.name, true, lut.data.all { it in 0f..1f })
        }
    }
}
