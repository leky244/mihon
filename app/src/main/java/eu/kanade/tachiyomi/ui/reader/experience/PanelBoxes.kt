package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.roundToInt

/** What the panel finder saw on a page. */
data class DetectedPanels(val panels: List<PageRect>, val texts: List<PageRect>)

/** Prepares pages for the panel finder and turns its answers into panels to be shown. */
object PanelBoxes {

    /** Side of the square image the model takes. */
    const val INPUT_SIZE = 1024

    /** Numbers the model gives for each thing it found: two corners, score and class. */
    private const val VALUES = 6
    private const val PANEL = 0

    private const val MIN_SCORE = 0.3f

    /** Colour around the page, as in training. */
    private const val PADDING = 114 / 255f

    /** Two boxes with this share of the smaller one in common are around the same panel. */
    private const val SAME_PANEL = 0.6

    /** A measured panel has more exact borders, if it is this similar to what the model found. */
    private const val SIMILAR = 0.6

    /** With less of the page than this in panels, the model didn't understand it. */
    private const val MIN_COVERED = 0.35

    /** A single panel at least this large is a picture that should be seen whole. */
    private const val WHOLE_PAGE = 0.5
    private const val MIN_PANEL = 0.02

    /** Height of a strip without panels that is worth showing, as a share of the page. */
    private const val MIN_BAND = 0.12

    /** The page is measured on a grid of this many cells each way. */
    private const val GRID = 100

    fun scaledSize(width: Int, height: Int): Pair<Int, Int> {
        val scale = scale(width, height)
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    /** Puts the ARGB [pixels] of a scaled page in the middle of the input: red, green and blue planes from 0 to 1. */
    fun toInput(pixels: IntArray, width: Int, height: Int): FloatArray {
        val planeSize = INPUT_SIZE * INPUT_SIZE
        val input = FloatArray(3 * planeSize) { PADDING }
        val left = (INPUT_SIZE - width) / 2
        val top = (INPUT_SIZE - height) / 2
        for (y in 0..<height) {
            for (x in 0..<width) {
                val color = pixels[y * width + x]
                val target = (top + y) * INPUT_SIZE + left + x
                input[target] = ((color shr 16) and 0xFF) / 255f
                input[planeSize + target] = ((color shr 8) and 0xFF) / 255f
                input[2 * planeSize + target] = (color and 0xFF) / 255f
            }
        }
        return input
    }

    /** Places the model's answer on a page of [width] by [height]. */
    fun read(output: FloatArray, width: Int, height: Int): DetectedPanels {
        val scale = scale(width, height)
        val (scaledWidth, scaledHeight) = scaledSize(width, height)
        val left = (INPUT_SIZE - scaledWidth) / 2
        val top = (INPUT_SIZE - scaledHeight) / 2
        val panels = mutableListOf<PageRect>()
        val texts = mutableListOf<PageRect>()
        val starts = (0..output.size - VALUES step VALUES).filter { output[it + 4] >= MIN_SCORE }
        for (start in starts.sortedByDescending { output[it + 4] }) {
            val bounds = PageRect(
                left = ((output[start] - left) / scale).roundToInt().coerceIn(0, width),
                top = ((output[start + 1] - top) / scale).roundToInt().coerceIn(0, height),
                right = ((output[start + 2] - left) / scale).roundToInt().coerceIn(0, width),
                bottom = ((output[start + 3] - top) / scale).roundToInt().coerceIn(0, height),
            )
            if (bounds.width <= 0 || bounds.height <= 0) continue
            if (output[start + 5].roundToInt() == PANEL) panels += bounds else texts += bounds
        }
        return DetectedPanels(panels, texts)
    }

    /**
     * Picks the panels to show, not in order. [measured] are those found by looking for gutters, which fill in for what
     * the model missed.
     *
     * @param hasContent whether there is anything to see in a part of the page.
     */
    fun combine(
        detected: DetectedPanels,
        measured: List<PageRect>,
        width: Int,
        height: Int,
        hasContent: (PageRect) -> Boolean,
    ): List<PageRect> {
        val pageArea = width.toLong() * height
        val panels = joinRepeated(detected.panels.filter { area(it) >= MIN_PANEL * pageArea })
            .map { panel -> measured.firstOrNull { similarity(it, panel) >= SIMILAR } ?: panel }
            .distinct()
            .toMutableList()
        if (panels.isEmpty()) return measured

        val whole = PageRect(0, 0, width, height)
        if (panels.size == 1 && area(panels.single()) >= WHOLE_PAGE * pageArea) return listOf(whole)

        panels += measured.filter { panel ->
            area(panel) in (MIN_PANEL * pageArea).toLong()..pageArea * 9 / 10 &&
                panels.sumOf { overlapArea(it, panel) } * 5 < area(panel)
        }
        panels += emptyBands(panels, width, height).filter(hasContent)
        if (coveredShare(panels, width, height) < MIN_COVERED) return measured
        return includeTexts(panels, detected.texts, width)
    }

    private fun scale(width: Int, height: Int): Float = INPUT_SIZE.toFloat() / maxOf(width, height)

    /** Joins boxes around the same panel. An inset is seen along with the panel it is in as well. */
    private fun joinRepeated(panels: List<PageRect>): List<PageRect> {
        val joined = mutableListOf<PageRect>()
        for (panel in panels.sortedByDescending(::area)) {
            val index = joined.indexOfFirst { overlapArea(it, panel) >= SAME_PANEL * area(panel) }
            if (index >= 0) joined[index] = enclose(listOf(joined[index], panel)) else joined += panel
        }
        return joined
    }

    /** From 0 for apart to 1 for the same. */
    private fun similarity(first: PageRect, second: PageRect): Double {
        val common = overlapArea(first, second)
        return common.toDouble() / (area(first) + area(second) - common)
    }

    /** Strips across the whole page without any panel. */
    private fun emptyBands(panels: List<PageRect>, width: Int, height: Int): List<PageRect> {
        val bands = mutableListOf<PageRect>()
        var reached = 0
        for (panel in panels.sortedBy { it.top } + PageRect(0, height, width, height)) {
            if (panel.top - reached >= MIN_BAND * height) bands += PageRect(0, reached, width, panel.top)
            reached = maxOf(reached, panel.bottom)
        }
        return bands
    }

    private fun coveredShare(panels: List<PageRect>, width: Int, height: Int): Double {
        val covered = (0..<GRID * GRID).count { cell ->
            val x = (cell % GRID * width + width / 2) / GRID
            val y = (cell / GRID * height + height / 2) / GRID
            panels.any { x in it.left..<it.right && y in it.top..<it.bottom }
        }
        return covered.toDouble() / (GRID * GRID)
    }

    /** Extends the panel that holds most of a text, so that lettering across a border can be read. */
    private fun includeTexts(panels: List<PageRect>, texts: List<PageRect>, width: Int): List<PageRect> {
        val result = panels.toMutableList()
        for (text in texts) {
            if (result.any { overlapArea(it, text) == area(text) }) continue
            val holder = panels.indices.maxWith(
                compareBy<Int> { overlapArea(panels[it], text) }.thenByDescending { distance(panels[it], text) },
            )
            // Far from every panel it is a page number or a title
            if (distance(panels[holder], text) * 20 <= width) result[holder] = enclose(listOf(result[holder], text))
        }
        return result
    }

    private fun distance(first: PageRect, second: PageRect) = maxOf(
        0,
        maxOf(first.left, second.left) - minOf(first.right, second.right),
        maxOf(first.top, second.top) - minOf(first.bottom, second.bottom),
    )
}
