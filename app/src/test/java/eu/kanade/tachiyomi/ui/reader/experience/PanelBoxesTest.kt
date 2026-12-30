package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PanelBoxesTest {

    private val page = PageRect(0, 0, 800, 1200)
    private val top = PageRect(40, 40, 760, 400)
    private val left = PageRect(40, 440, 380, 1160)
    private val right = PageRect(420, 440, 760, 1160)

    private fun combine(
        panels: List<PageRect>,
        measured: List<PageRect> = listOf(page),
        texts: List<PageRect> = emptyList(),
        hasContent: Boolean = true,
    ): Set<PageRect> {
        return PanelBoxes.combine(DetectedPanels(panels, texts), measured, 800, 1200) { hasContent }.toSet()
    }

    @Test
    fun `answers are placed on the page`() {
        // The page of 512 by 1024 is in the middle of the input
        val panel = floatArrayOf(256f, 0f, 512f, 512f, 0.9f, 0f)
        val text = floatArrayOf(300f, 100f, 400f, 200f, 0.8f, 1f)
        val doubtful = floatArrayOf(256f, 512f, 768f, 1024f, 0.1f, 0f)

        val detected = PanelBoxes.read(panel + text + doubtful, 1000, 2000)

        assertEquals(listOf(PageRect(0, 0, 500, 1000)), detected.panels)
        assertEquals(listOf(PageRect(86, 195, 281, 391)), detected.texts)
    }

    @Test
    fun `the page is put in the middle as red, green and blue`() {
        val input = PanelBoxes.toInput(IntArray(512 * 1024) { 0xFFFF8000.toInt() }, 512, 1024)

        val plane = 1024 * 1024
        assertEquals(listOf(1f, 128 / 255f, 0f), listOf(input[256], input[plane + 256], input[2 * plane + 256]))
        assertEquals(114 / 255f, input[255])
        assertEquals(114 / 255f, input[768])
    }

    @Test
    fun `the model is trusted over the gutters`() {
        assertEquals(setOf(top, left, right), combine(listOf(top, left, right)))
        val joined = PageRect(40, 440, 760, 1160)
        assertEquals(setOf(top, left, right), combine(listOf(top, left, right), listOf(top, joined)))
    }

    @Test
    fun `gutters fill in for a panel the model missed`() {
        assertEquals(setOf(top, left, right), combine(listOf(top, left), listOf(top, left, right)))
    }

    @Test
    fun `without panels or with too few the gutters decide`() {
        assertEquals(setOf(top, left), combine(emptyList(), listOf(top, left)))
        val small = PageRect(100, 100, 300, 300)
        assertEquals(setOf(page), combine(listOf(small), hasContent = false))
    }

    @Test
    fun `a full page picture stays whole`() {
        assertEquals(setOf(page), combine(listOf(PageRect(30, 30, 770, 1000)), listOf(top, left, right)))
    }

    @Test
    fun `art without a frame is not skipped`() {
        val band = PageRect(0, 400, 800, 1200)

        assertEquals(setOf(top, band), combine(listOf(top)))
        assertEquals(setOf(page), combine(listOf(top), hasContent = false))
    }

    @Test
    fun `an inset is seen with its panel`() {
        assertEquals(setOf(top, left, right), combine(listOf(top, left, right, PageRect(60, 60, 260, 260))))
    }

    @Test
    fun `a panel found twice is shown once with its exact borders`() {
        val shifted = PageRect(200, 45, 760, 390)
        val narrow = PageRect(100, 50, 700, 405)

        assertEquals(setOf(top, left, right), combine(listOf(shifted, narrow, left, right), listOf(top, left, right)))
        val joined = PageRect(100, 45, 760, 405)
        assertEquals(setOf(joined, left, right), combine(listOf(shifted, narrow, left, right)))
    }

    @Test
    fun `lettering across a border is shown whole`() {
        val text = PageRect(100, 350, 200, 430)
        val pageNumber = PageRect(390, 1180, 410, 1195)

        val panels = combine(listOf(top, left, right), texts = listOf(text))

        assertEquals(setOf(PageRect(40, 40, 760, 430), left, right), panels)
        assertEquals(3, combine(listOf(top, left, right), texts = listOf(pageNumber)).size)
    }
}
