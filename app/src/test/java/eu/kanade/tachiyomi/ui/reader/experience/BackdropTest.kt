package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackdropTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun red(color: Int) = (color shr 16) and 0xFF

    @Test
    fun `the copy is small and keeps the shape of the page`() {
        val backdrop = Backdrop.of(IntArray(1080 * 1536) { white }, width = 1080, height = 1536)

        assertEquals(96, backdrop.width)
        assertEquals(137, backdrop.height)
        assertEquals(96 * 137, backdrop.pixels.size)
    }

    @Test
    fun `a long strip keeps its width`() {
        val backdrop = Backdrop.of(IntArray(800 * 7200) { white }, width = 800, height = 7200)

        assertEquals(96, backdrop.width)
        assertEquals(864, backdrop.height)
    }

    @Test
    fun `a page smaller than the copy stays as it is`() {
        val backdrop = Backdrop.of(IntArray(40 * 60) { white }, width = 40, height = 60)

        assertEquals(40, backdrop.width)
        assertEquals(60, backdrop.height)
    }

    @Test
    fun `a white page turns dark and stays even`() {
        val backdrop = Backdrop.of(IntArray(1080 * 1536) { white }, width = 1080, height = 1536)

        assertTrue(backdrop.pixels.all { it == 0xFF737373.toInt() })
    }

    @Test
    fun `colours keep their place`() {
        val blue = 0xFF0000FF.toInt()

        val backdrop = Backdrop.of(IntArray(960 * 960) { blue }, width = 960, height = 960)

        assertTrue(backdrop.pixels.all { it == 0xFF000073.toInt() })
    }

    @Test
    fun `a hard edge turns soft`() {
        val width = 960
        val pixels = IntArray(width * 960) { index -> if (index % width < width / 2) black else white }

        val backdrop = Backdrop.of(pixels, width, height = 960)

        val row = (0..<backdrop.width).map { red(backdrop.pixels[48 * backdrop.width + it]) }
        assertEquals(row.sorted(), row)
        assertEquals(0, row.first())
        assertEquals(115, row.last())
        // Several shades lie between the black and the white side
        assertTrue(row.distinct().size >= 5)
    }
}
