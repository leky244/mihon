package eu.kanade.tachiyomi.ui.reader.experience

/** Rectangle in page bitmap pixel coordinates; right and bottom are exclusive. */
data class PageRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

fun area(rect: PageRect): Long = rect.width.toLong() * rect.height

fun overlapArea(first: PageRect, second: PageRect): Long {
    val width = minOf(first.right, second.right) - maxOf(first.left, second.left)
    val height = minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)
    return if (width > 0 && height > 0) width.toLong() * height else 0
}

fun enclose(rects: List<PageRect>): PageRect {
    return PageRect(
        left = rects.minOf { it.left },
        top = rects.minOf { it.top },
        right = rects.maxOf { it.right },
        bottom = rects.maxOf { it.bottom },
    )
}

/** A block of recognised text, e.g. one speech bubble. */
data class TextBlock(val text: String, val bounds: PageRect)

/**
 * What one speech bubble says, as a sentence, and where its lettering is.
 *
 * @property speaker who says it, or null if that isn't known.
 */
data class SpeechBubble(
    val text: String,
    val bounds: PageRect,
    val speaker: String? = null,
    val delivery: Delivery = Delivery.NORMAL,
)

/** A sentence to say, the voice that says it and the way it is said. */
data class SpokenLine(val text: String, val voice: String, val delivery: Delivery = Delivery.NORMAL)
