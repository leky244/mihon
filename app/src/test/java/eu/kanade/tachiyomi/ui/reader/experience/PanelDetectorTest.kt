package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PanelDetectorTest {

    private class Page(val width: Int, val height: Int, background: Int = WHITE) {
        val pixels = IntArray(width * height) { background }

        fun fill(rect: PageRect, color: Int) = apply {
            for (y in rect.top until rect.bottom) {
                pixels.fill(color, y * width + rect.left, y * width + rect.right)
            }
        }

        /** A white panel with a black border. */
        fun panel(rect: PageRect, border: Int = 3) = apply {
            fill(rect, BLACK)
            fill(PageRect(rect.left + border, rect.top + border, rect.right - border, rect.bottom - border), WHITE)
        }

        fun detect(rightToLeft: Boolean = true) = PanelDetector.detect(pixels, width, height, rightToLeft)
    }

    private val topLeft = PageRect(40, 40, 390, 590)
    private val topRight = PageRect(410, 40, 760, 590)
    private val bottomLeft = PageRect(40, 610, 390, 1160)
    private val bottomRight = PageRect(410, 610, 760, 1160)

    private fun grid() = Page(800, 1200).panel(topLeft).panel(topRight).panel(bottomLeft).panel(bottomRight)

    @Test
    fun `grid is read right to left`() {
        assertEquals(listOf(topRight, topLeft, bottomRight, bottomLeft), grid().detect(rightToLeft = true))
    }

    @Test
    fun `grid is read left to right`() {
        assertEquals(listOf(topLeft, topRight, bottomLeft, bottomRight), grid().detect(rightToLeft = false))
    }

    @Test
    fun `black gutters separate panels`() {
        val top = PageRect(30, 30, 770, 500)
        val left = PageRect(30, 520, 390, 1170)
        val right = PageRect(410, 520, 770, 1170)
        val page = Page(800, 1200, BLACK).fill(top, WHITE).fill(left, WHITE).fill(right, WHITE)

        assertEquals(listOf(top, right, left), page.detect())
    }

    @Test
    fun `nested layout finishes a column before moving on`() {
        val tall = PageRect(410, 40, 760, 760)
        val upper = PageRect(40, 40, 390, 390)
        val lower = PageRect(40, 410, 390, 760)
        val wide = PageRect(40, 780, 760, 1160)
        val page = Page(800, 1200).panel(wide).panel(lower).panel(tall).panel(upper)

        assertEquals(listOf(tall, upper, lower, wide), page.detect())
    }

    @Test
    fun `interlocked layout without a full gutter is separated`() {
        val top = PageRect(40, 40, 500, 300)
        val right = PageRect(520, 40, 760, 780)
        val bottom = PageRect(280, 800, 760, 1160)
        val left = PageRect(40, 320, 260, 1160)
        val center = PageRect(280, 320, 500, 780)
        val page = Page(800, 1200).panel(top).panel(right).panel(bottom).panel(left).panel(center)

        val panels = page.detect()

        assertEquals(setOf(top, right, bottom, left, center), panels.toSet())
        assertEquals(5, panels.size)
        assertEquals(right, panels.first())
    }

    @Test
    fun `dust and page number are ignored`() {
        val page = grid()
            .fill(PageRect(200, 598, 203, 601), BLACK)
            .fill(PageRect(399, 300, 401, 302), BLACK)
            .fill(PageRect(390, 1175, 402, 1190), BLACK)

        assertEquals(listOf(topRight, topLeft, bottomRight, bottomLeft), page.detect())
    }

    @Test
    fun `large page is reported in its own coordinates`() {
        val upper = PageRect(100, 100, 2300, 1700)
        val lower = PageRect(100, 1760, 2300, 3500)
        val page = Page(2400, 3600).panel(upper, border = 6).panel(lower, border = 6)

        val panels = page.detect()

        // The page is analysed at a third of its size, so edges are exact only to within 3 px.
        assertEquals(2, panels.size)
        listOf(upper, lower).zip(panels).forEach { (expected, actual) ->
            assertTrue(expected.left - actual.left in 0..2 && expected.top - actual.top in 0..2)
            assertTrue(actual.right - expected.right in 0..2 && actual.bottom - expected.bottom in 0..2)
        }
    }

    @Test
    fun `blank pages fall back to the full page`() {
        val fullPage = listOf(PageRect(0, 0, 800, 1200))

        assertEquals(fullPage, Page(800, 1200, WHITE).detect())
        assertEquals(fullPage, Page(800, 1200, BLACK).detect())
    }

    @Test
    fun `full bleed art is one panel`() {
        assertEquals(listOf(PageRect(0, 0, 800, 1200)), Page(800, 1200, GRAY).detect())
    }

    @Test
    fun `tiny page does not crash`() {
        assertEquals(listOf(PageRect(0, 0, 1, 1)), Page(1, 1).detect())
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val GRAY = 0xFF808080.toInt()
    }
}
