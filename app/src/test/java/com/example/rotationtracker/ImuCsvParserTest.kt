package com.example.rotationtracker

import org.junit.Assert.assertEquals
import org.junit.Test

class ImuCsvParserTest {

    @Test
    fun `parses serial-monitor formatted lines`() {
        val raw = """
            17:32:17.191 -> A X:5.69 Y:4.92 Z:-5.90  G X:0.01 Y:0.01 Z:0.01
            17:32:17.224 -> A X:5.68 Y:4.93 Z:-5.91  G X:0.01 Y:0.04 Z:-0.09
            17:32:17.362 -> A X:5.69 Y:5.05 Z:-5.86  G X:0.08 Y:0.01 Z:0.01
        """.trimIndent()

        val samples = ImuCsvParser.parse(raw)

        assertEquals(3, samples.size)
        assertEquals(0L, samples[0].tMs)
        assertEquals(33L, samples[1].tMs)
        assertEquals(171L, samples[2].tMs)
        assertEquals(5.69f, samples[0].ax, 1e-4f)
        assertEquals(-5.90f, samples[0].az, 1e-4f)
        assertEquals(0.08f, samples[2].gx, 1e-4f)
    }

    @Test
    fun `skips terminator and malformed lines`() {
        val raw = """
            17:32:17.191 -> A X:5.69 Y:4.92 Z:-5.90  G X:0.01 Y:0.01 Z:0.01
            <<EOF>>
            garbage line that is not a sample
        """.trimIndent()

        val samples = ImuCsvParser.parse(raw)

        assertEquals(1, samples.size)
    }

    @Test
    fun `parses plain csv fallback format`() {
        val raw = "17:32:17.191,5.69,4.92,-5.90,0.01,0.01,0.01"

        val samples = ImuCsvParser.parse(raw)

        assertEquals(1, samples.size)
        assertEquals(5.69f, samples[0].ax, 1e-4f)
        assertEquals(0.01f, samples[0].gz, 1e-4f)
    }
}
