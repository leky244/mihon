package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BubbleBoxesTest {

    private fun answer(
        centreX: Float,
        centreY: Float,
        width: Float,
        height: Float,
        type: Int = 0,
        score: Float = 0.9f,
    ): FloatArray {
        val scores = FloatArray(3) { if (it == type) score else 0.05f }
        return floatArrayOf(centreX, centreY, width, height, 1f) + scores
    }

    @Test
    fun `pieces cover the whole page and overlap`() {
        for ((width, height) in listOf(1080 to 1536, 800 to 7200, 1000 to 1001, 1600 to 1100)) {
            val pieces = BubbleBoxes.findPieces(width, height)

            assertEquals(0, pieces.first().top)
            assertEquals(height, pieces.last().bottom)
            assertTrue(pieces.all { it.left == 0 && it.right == width && it.height <= width })
            assertTrue(pieces.zipWithNext().all { (first, second) -> second.top <= first.bottom - width / 4 })
        }
    }

    @Test
    fun `a page is turned into blue, green and red planes with padding`() {
        val input = BubbleBoxes.toInput(IntArray(448 * 224) { 0xFF102030.toInt() }, 448)

        assertEquals(448 to 224, BubbleBoxes.scaledSize(800, 400))
        val plane = 448 * 448
        assertEquals(listOf(48f, 32f, 16f), listOf(input[0], input[plane], input[2 * plane]))
        assertEquals(48f, input[223 * 448 + 447])
        assertEquals(114f, input[224 * 448])
    }

    @Test
    fun `boxes are placed on the page`() {
        val piece = PageRect(0, 0, 896, 896)

        val found = BubbleBoxes.merge(listOf(piece), listOf(answer(100f, 200f, 50f, 40f)), 896)

        assertEquals(listOf(PageRect(150, 360, 250, 440)), found.bubbles)
    }

    @Test
    fun `a bubble seen in two pieces is found once and whole`() {
        val pieces = listOf(PageRect(0, 0, 448, 448), PageRect(0, 200, 448, 648))
        // From 380 to 480 on the page, so the first piece sees only the upper part
        val cut = answer(200f, 414f, 100f, 68f, score = 0.95f)
        val whole = answer(200f, 230f, 100f, 100f)
        // From 220 to 320, seen by both
        val twice = answer(80f, 270f, 60f, 100f) to answer(80f, 70f, 60f, 100f, score = 0.8f)

        val found = BubbleBoxes.merge(pieces, listOf(cut + twice.first, whole + twice.second), 648)

        assertEquals(setOf(PageRect(150, 380, 250, 480), PageRect(50, 220, 110, 320)), found.bubbles.toSet())
        assertEquals(2, found.bubbles.size)
    }

    @Test
    fun `doubtful boxes are left out and lettering is told from bubbles`() {
        val output = answer(100f, 100f, 50f, 50f, score = 0.3f) +
            answer(200f, 100f, 50f, 50f, type = 1) +
            answer(300f, 100f, 50f, 50f, type = 2)

        val found = BubbleBoxes.merge(listOf(PageRect(0, 0, 448, 448)), listOf(output), 448)

        assertEquals(emptyList<PageRect>(), found.bubbles)
        assertEquals(listOf(PageRect(275, 75, 325, 125)), found.freeText)
    }
}
