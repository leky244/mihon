package eu.kanade.tachiyomi.ui.reader.experience

/** Rectangle in page bitmap pixel coordinates; right and bottom are exclusive. */
data class PageRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** A block of recognised text, e.g. one speech bubble. */
data class TextBlock(val text: String, val bounds: PageRect)
