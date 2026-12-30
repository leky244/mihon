package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.roundToInt

/**
 * What the bubble detector saw on a page.
 *
 * @property freeText lettering outside of bubbles, such as thoughts, captions and sound effects.
 */
data class DetectedText(val bubbles: List<PageRect>, val freeText: List<PageRect>) {
    companion object {
        val NONE = DetectedText(emptyList(), emptyList())
    }
}

/**
 * Prepares pages for the bubble detector and makes sense of its answers.
 *
 * It looks at square pieces as wide as the page. They overlap, so that a bubble cut by the edge of one is whole in the
 * next.
 */
object BubbleBoxes {

    /** Side of the square image the detector takes. */
    const val INPUT_SIZE = 448

    /** Numbers the detector gives for each place it looks at: centre, size, certainty and one score per class. */
    private const val VALUES = 8
    private const val BUBBLE = 0
    private const val FREE_TEXT = 2

    private const val MIN_SCORE = 0.4f
    private const val MAX_OVERLAP = 0.5
    private const val PIECE_OVERLAP = 0.3

    /** A box this close to a cut, in pixels of the input, may go on behind it. */
    private const val CUT_MARGIN = 3f

    /** Colour around what doesn't fill the input, as in training. */
    private const val PADDING = 114f

    private class Box(val bounds: PageRect, val type: Int, val score: Float)

    fun findPieces(width: Int, height: Int): List<PageRect> {
        if (height <= width) return listOf(PageRect(0, 0, width, height))
        val step = (width * (1 - PIECE_OVERLAP)).toInt().coerceAtLeast(1)
        val tops = (0..<height - width step step) + (height - width)
        return tops.map { top -> PageRect(0, top, width, top + width) }
    }

    /** The size at which a piece of [width] by [height] fills the input. */
    fun scaledSize(width: Int, height: Int): Pair<Int, Int> {
        val scale = inputScale(width, height)
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    /** Turns the ARGB [pixels] of a scaled piece into the input: blue, green and red planes from 0 to 255. */
    fun toInput(pixels: IntArray, width: Int): FloatArray {
        val planeSize = INPUT_SIZE * INPUT_SIZE
        val input = FloatArray(3 * planeSize) { PADDING }
        for (index in pixels.indices) {
            val color = pixels[index]
            val target = index / width * INPUT_SIZE + index % width
            input[target] = (color and 0xFF).toFloat()
            input[planeSize + target] = ((color shr 8) and 0xFF).toFloat()
            input[2 * planeSize + target] = ((color shr 16) and 0xFF).toFloat()
        }
        return input
    }

    /** Puts the answers for all [pieces] of a page of [pageHeight] together. */
    fun merge(pieces: List<PageRect>, outputs: List<FloatArray>, pageHeight: Int): DetectedText {
        val boxes = pieces.zip(outputs).flatMap { (piece, output) -> readBoxes(piece, output, pageHeight) }
        return DetectedText(
            bubbles = removeRepeated(boxes.filter { it.type == BUBBLE }),
            freeText = removeRepeated(boxes.filter { it.type == FREE_TEXT }),
        )
    }

    private fun inputScale(width: Int, height: Int): Float = INPUT_SIZE.toFloat() / maxOf(width, height)

    private fun readBoxes(piece: PageRect, output: FloatArray, pageHeight: Int): List<Box> {
        val scale = inputScale(piece.width, piece.height)
        return (0..output.size - VALUES step VALUES).mapNotNull { start ->
            val certainty = output[start + 4]
            if (certainty < MIN_SCORE) return@mapNotNull null
            val type = (0..2).maxBy { output[start + 5 + it] }
            val score = certainty * output[start + 5 + type]
            if (score < MIN_SCORE) return@mapNotNull null

            val halfWidth = output[start + 2] / 2
            val halfHeight = output[start + 3] / 2
            val top = output[start + 1] - halfHeight
            val bottom = output[start + 1] + halfHeight
            val isCutAbove = piece.top > 0 && top < CUT_MARGIN
            val isCutBelow = piece.bottom < pageHeight && bottom > piece.height * scale - CUT_MARGIN
            if (isCutAbove || isCutBelow) return@mapNotNull null

            val bounds = PageRect(
                left = ((output[start] - halfWidth) / scale).toInt().coerceIn(0, piece.width),
                top = (piece.top + top / scale).toInt().coerceIn(0, pageHeight),
                right = ((output[start] + halfWidth) / scale).toInt().coerceIn(0, piece.width),
                bottom = (piece.top + bottom / scale).toInt().coerceIn(0, pageHeight),
            )
            if (bounds.width > 0 && bounds.height > 0) Box(bounds, type, score) else null
        }
    }

    /** Keeps the most certain one of the boxes around the same thing. */
    private fun removeRepeated(boxes: List<Box>): List<PageRect> {
        val kept = mutableListOf<PageRect>()
        for (box in boxes.sortedByDescending { it.score }) {
            if (kept.none { isSame(it, box.bounds) }) kept += box.bounds
        }
        return kept
    }

    private fun isSame(first: PageRect, second: PageRect): Boolean {
        val common = overlapArea(first, second)
        return common > MAX_OVERLAP * (area(first) + area(second) - common)
    }
}
