package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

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

        /** Colours every pixel for which [contains] is true. */
        fun shape(color: Int, contains: (x: Int, y: Int) -> Boolean) = apply {
            for (i in pixels.indices) if (contains(i % width, i / width)) pixels[i] = color
        }

        /** A white oval with a black outline and lines of text in it. */
        fun bubble(rect: PageRect) = apply {
            fun isInside(x: Int, y: Int, inset: Int): Boolean {
                val dx = (x - (rect.left + rect.right) / 2.0) / (rect.width / 2.0 - inset)
                val dy = (y - (rect.top + rect.bottom) / 2.0) / (rect.height / 2.0 - inset)
                return dx * dx + dy * dy <= 1
            }
            shape(BLACK) { x, y -> isInside(x, y, inset = 0) }
            shape(WHITE) { x, y -> isInside(x, y, inset = 3) }
            shape(BLACK) { x, y -> isInside(x, y, inset = 20) && y % 20 < 10 && x % 12 < 7 }
        }

        /** Off-white paper with the noise of a scan or of strong compression. */
        fun aged() = apply {
            val random = Random(1)
            for (i in pixels.indices) {
                val gray = (pixels[i] and 0xFF) * 215 / 255 + random.nextInt(-10, 11) + 12
                pixels[i] = (0xFF shl 24) or (gray + 12 shl 16) or (gray + 6 shl 8) or gray
            }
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
    fun `bubble across a gutter doesn't join panels`() {
        val besideGutter = PageRect(330, 200, 490, 330)
        val overCrossing = PageRect(300, 540, 480, 690)
        val panels = grid().bubble(besideGutter).bubble(overCrossing).detect()

        assertEquals(4, panels.size)
        listOf(topRight, topLeft, bottomRight, bottomLeft).zip(panels).forEach { (expected, actual) ->
            assertTrue(actual.contains(expected.inset(20))) { "$actual should hold $expected" }
        }
        listOf(besideGutter, overCrossing).forEach { bubble ->
            assertTrue(panels.any { it.contains(bubble.inset(4)) }) { "$bubble is cut off" }
        }
    }

    @Test
    fun `bubble over most of a gutter doesn't join panels`() {
        val page = Page(800, 1200)
            .panel(PageRect(40, 40, 390, 400))
            .panel(PageRect(410, 40, 760, 400))
            .panel(PageRect(40, 420, 760, 1160))
            .bubble(PageRect(330, 100, 470, 340))

        assertEquals(3, page.detect().size)
    }

    @Test
    fun `tall panel isn't cut along the gutter beside it`() {
        val tall = PageRect(540, 40, 760, 1160)
        val upper = PageRect(40, 40, 520, 590)
        val lower = PageRect(40, 610, 520, 1160)
        val page = Page(800, 1200).panel(tall).panel(upper).panel(lower).bubble(PageRect(440, 200, 620, 330))

        val panels = page.detect()

        assertEquals(3, panels.size)
        assertTrue(panels.first().contains(tall))
    }

    @Test
    fun `column is finished first even if a bubble sticks out of it`() {
        val tall = PageRect(40, 40, 300, 1160)
        val upper = PageRect(320, 40, 760, 500)
        val lower = PageRect(320, 520, 760, 1160)
        val page = Page(800, 1200).panel(tall).panel(upper).panel(lower).bubble(PageRect(225, 700, 425, 850))

        val panels = page.detect()

        assertEquals(3, panels.size)
        assertTrue(panels[0].contains(upper) && panels[1].contains(lower) && panels[2].left == 40)
    }

    @Test
    fun `slanted gutters separate panels`() {
        fun gutter(y: Int) = 460 - y / 5
        val page = Page(800, 1200)
            .shape(GRAY) { x, y -> y in 40 until 590 && x in 40 until gutter(y) }
            .shape(GRAY) { x, y -> y in 40 until 590 && x in gutter(y) + 16 until 760 }
            .fill(PageRect(40, 610, 760, 1160), GRAY)

        val joined = page.bubble(PageRect(330, 250, 500, 360)).detect()

        assertEquals(3, joined.size)
        assertEquals(760, joined[0].right)
        assertEquals(40, joined[1].left)
        assertEquals(PageRect(40, 610, 760, 1160), joined[2])
    }

    @Test
    fun `panels that share a border are separated`() {
        val page = Page(800, 1200).panel(PageRect(40, 40, 760, 1160))
            .fill(PageRect(40, 500, 760, 503), BLACK)
            .fill(PageRect(400, 500, 403, 1160), BLACK)

        val panels = page.detect()

        assertEquals(3, panels.size)
        assertTrue(panels[0].bottom in 500..503)
        assertTrue(panels[1].left in 400..403 && panels[2].right in 400..403)
    }

    @Test
    fun `white panels that bleed off the page are kept whole`() {
        val page = Page(800, 1200)
            .fill(PageRect(0, 580, 740, 583), BLACK)
            .fill(PageRect(737, 0, 740, 583), BLACK)
            .fill(PageRect(200, 100, 500, 400), GRAY)
            .panel(PageRect(60, 610, 740, 1140))

        val panels = page.detect()

        assertEquals(2, panels.size)
        assertTrue(panels[0].contains(PageRect(200, 100, 500, 400)))
        assertEquals(PageRect(60, 610, 740, 1140), panels[1])
    }

    @Test
    fun `noise, paper colour and a dark line at the page edge don't matter`() {
        val page = grid()
            .fill(PageRect(0, 0, 800, 2), BLACK)
            .fill(PageRect(798, 0, 800, 1200), BLACK)
            .aged()

        assertEquals(listOf(topRight, topLeft, bottomRight, bottomLeft), page.detect())
    }

    @Test
    fun `text outside the panels is never lost`() {
        val caption = PageRect(200, 1166, 600, 1184)
        val betweenPanels = PageRect(60, 380, 260, 440)
        val page = Page(800, 1200)
            .panel(PageRect(40, 40, 760, 360))
            .panel(PageRect(40, 700, 760, 1140))
            .shape(BLACK) { x, y -> caption.contains(PageRect(x, y, x + 1, y + 1)) && x % 12 < 7 }
            .shape(BLACK) { x, y -> betweenPanels.contains(PageRect(x, y, x + 1, y + 1)) && x % 12 < 7 }

        val panels = page.detect()

        assertTrue(panels.any { it.contains(caption.inset(5)) }) { "caption is missing from $panels" }
        assertTrue(panels.any { it.contains(betweenPanels.inset(5)) }) { "text is missing from $panels" }
    }

    @Test
    fun `lettering on a banner isn't a row of panels`() {
        val page = Page(1000, 260).shape(BLACK) { x, y -> x in 100 until 900 && x % 80 < 60 && y in 80 until 170 }

        assertEquals(1, page.detect().size)
    }

    @Test
    fun `right page of a spread is read first`() {
        val rightPage = listOf(PageRect(880, 40, 1560, 590), PageRect(880, 610, 1560, 1160))
        val leftPage = listOf(PageRect(40, 40, 720, 590), PageRect(40, 610, 720, 1160))
        val page = Page(1600, 1200)
        (rightPage + leftPage).forEach { page.panel(it, border = 4) }

        assertEquals(rightPage + leftPage, page.detect(rightToLeft = true))
        assertEquals(leftPage + rightPage, page.detect(rightToLeft = false))
    }

    @Test
    fun `black gutters separate panels that bleed off the page`() {
        val page = Page(1080, 1620)
            .fill(PageRect(0, 700, 1080, 760), BLACK)
            .fill(PageRect(400, 760, 430, 1620), BLACK)
            .fill(PageRect(150, 150, 900, 600), GRAY)
            .fill(PageRect(60, 900, 340, 1500), GRAY)
            .fill(PageRect(520, 900, 980, 1500), GRAY)

        val panels = page.detect()

        assertEquals(3, panels.size)
        assertTrue(panels[0].contains(PageRect(150, 150, 900, 600)) && panels[0].bottom <= 760) { "$panels" }
        assertTrue(panels[1].contains(PageRect(520, 900, 980, 1500)) && panels[1].left >= 400) { "$panels" }
        assertTrue(panels[2].contains(PageRect(60, 900, 340, 1500)) && panels[2].right <= 430) { "$panels" }
    }

    @Test
    fun `narrow slanted gutter is cut`() {
        val page = Page(1080, 1620, GRAY)
            .shape(BLACK) { x, y -> x - 400 - y / 8 in 0 until 12 }
            .shape(WHITE) { x, y -> x - 400 - y / 8 in 3 until 9 }

        val parts = GutterCutter(page.pixels, 1080, 1620).cut(PageRect(0, 0, 1080, 1620), unit = 1)

        assertEquals(2, parts.size)
        assertTrue(parts[0].right in 600..615)
        assertTrue(parts[1].left in 400..415)
    }

    @Test
    fun `figures of a title page are one picture`() {
        val page = Page(1000, 800)
            .shape(GRAY) { x, y -> (x - 200) * (x - 200) / 2 + (y - 400) * (y - 400) / 6 < 12_000 }
            .shape(GRAY) { x, y -> (x - 750) * (x - 750) + (y - 500) * (y - 500) < 36_000 }

        assertEquals(listOf(PageRect(0, 0, 1000, 800)), page.detect())
    }

    @Test
    fun `strip is split between its panels`() {
        val page = Page(800, 4000)
            .fill(PageRect(0, 2400, 800, 4000), BLACK)
            .fill(PageRect(200, 2900, 600, 3500), WHITE)
            .fill(PageRect(60, 1300, 740, 2000), GRAY)
        // Soft shading without any outlines is art too.
        for (i in 100 * 800 until 900 * 800) page.pixels[i] = (0xFF shl 24) or (i % 800 / 4 * 0x010101)

        val pieces = page.detect()

        assertEquals(3, pieces.size)
        assertTrue(pieces.all { it.left == 0 && it.right == 800 && it.height <= 800 * 2.1 })
        assertTrue(pieces[0].contains(PageRect(0, 100, 800, 900)))
        assertTrue(pieces[1].contains(PageRect(60, 1300, 740, 2000)))
        assertTrue(pieces[2].contains(PageRect(200, 2900, 600, 3500)))
    }

    @Test
    fun `strip panel a little taller than a screen stays whole`() {
        val page = Page(800, 3600)
            .fill(PageRect(20, 100, 780, 1400), GRAY)
            .fill(PageRect(20, 1700, 780, 3300), GRAY)

        val panels = page.detect()

        assertEquals(2, panels.size)
    }

    @Test
    fun `long art in a strip is cut into overlapping pieces that keep bubbles whole`() {
        val bubbles = (0 until 9).map {
            val left = 100 + it % 3 * 150
            val top = 300 + it * 640
            PageRect(left, top, left + 300, top + 120)
        }
        val page = Page(800, 6000).shape(GRAY) { x, y -> (x * 7 + y * 3) % 40 < 20 }
        bubbles.forEach { page.bubble(it) }

        val pieces = page.detect()

        assertTrue(pieces.all { it.height <= 800 * 2.1 }) { "$pieces" }
        assertEquals(0, pieces.first().top)
        assertEquals(6000, pieces.last().bottom)
        for ((piece, next) in pieces.zipWithNext()) {
            assertTrue(next.top <= piece.bottom && next.top > piece.top && next.bottom > piece.bottom)
        }
        bubbles.forEach { bubble ->
            assertTrue(pieces.any { it.contains(bubble) }) { "$bubble is cut in $pieces" }
        }
    }

    @Test
    fun `blank strip is reported whole`() {
        assertEquals(listOf(PageRect(0, 0, 400, 3000)), Page(400, 3000).detect())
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

    private fun PageRect.contains(other: PageRect) =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private fun PageRect.inset(by: Int) = PageRect(left + by, top + by, right - by, bottom - by)

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val GRAY = 0xFF808080.toInt()
    }
}
