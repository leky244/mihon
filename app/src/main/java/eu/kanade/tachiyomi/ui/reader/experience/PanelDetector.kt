package eu.kanade.tachiyomi.ui.reader.experience

/**
 * Finds manga panels on a page bitmap using a recursive XY-cut over the non-gutter pixels, with a
 * connected-component pass for layouts that no straight cut can separate (e.g. pinwheels).
 *
 * Panels joined by art or by slanted gutters are reported as one rectangle.
 */
object PanelDetector {

    /** Longest side of the working mask; larger pages are reduced by an integer factor. */
    private const val MAX_MASK_SIDE = 1200

    private const val WHITE_THRESHOLD = 225
    private const val BLACK_THRESHOLD = 40

    /**
     * @param pixels ARGB pixels in row-major order.
     * @return panels in reading order, never empty. A page without detectable panels yields a
     * single rectangle covering the whole page.
     */
    fun detect(pixels: IntArray, width: Int, height: Int, rightToLeft: Boolean): List<PageRect> {
        require(width > 0 && height > 0) { "Page size must be positive" }
        require(pixels.size.toLong() >= width.toLong() * height) { "Not enough pixels for the page size" }

        val fullPage = listOf(PageRect(0, 0, width, height))
        val scale = (maxOf(width, height) + MAX_MASK_SIDE - 1) / MAX_MASK_SIDE
        val mask = buildMask(pixels, width, height, scale, hasBlackGutters(pixels, width, height))
        removeSpecks(mask)

        val panels = Cutter(mask, rightToLeft).cut(PageRect(0, 0, mask.width, mask.height))

        // A few small scraps on an otherwise empty page are not a panel layout.
        val coveredArea = panels.sumOf { it.width.toLong() * it.height }
        if (coveredArea * 5 < mask.width.toLong() * mask.height) return fullPage

        return panels.map {
            PageRect(
                it.left * scale,
                it.top * scale,
                minOf(it.right * scale, width),
                minOf(it.bottom * scale, height),
            )
        }
    }

    private class Mask(val width: Int, val height: Int) {
        /** True where the page has content, false where it has gutter colour. */
        val ink = BooleanArray(width * height)
    }

    private fun luminance(argb: Int): Int {
        val alpha = argb ushr 24
        val gray = (((argb shr 16) and 0xFF) * 299 + ((argb shr 8) and 0xFF) * 587 + (argb and 0xFF) * 114) / 1000
        // Transparency is shown on white.
        return (gray * alpha + 255 * (255 - alpha)) / 255
    }

    /** Gutters are black only if the outer edge of the page is predominantly black, otherwise white. */
    private fun hasBlackGutters(pixels: IntArray, width: Int, height: Int): Boolean {
        val ring = maxOf(1, minOf(width, height) / 100)
        var total = 0
        var black = 0
        for (y in 0 until height) {
            val edgeRow = y < ring || y >= height - ring
            var x = 0
            while (x < width) {
                total++
                if (luminance(pixels[y * width + x]) <= BLACK_THRESHOLD) black++
                x++
                // Inner rows only contribute their two ends.
                if (!edgeRow && x == ring) x = maxOf(x, width - ring)
            }
        }
        return black * 5 > total * 3
    }

    /** A mask cell has content if any pixel of its block does, so that thin borders survive. */
    private fun buildMask(pixels: IntArray, width: Int, height: Int, scale: Int, blackGutters: Boolean): Mask {
        val mask = Mask((width + scale - 1) / scale, (height + scale - 1) / scale)
        for (y in 0 until height) {
            val row = (y / scale) * mask.width
            for (x in 0 until width) {
                val value = luminance(pixels[y * width + x])
                val isContent = if (blackGutters) value > BLACK_THRESHOLD else value < WHITE_THRESHOLD
                if (isContent) mask.ink[row + x / scale] = true
            }
        }
        return mask
    }

    /** Erases dust and dots which would otherwise block a gutter. */
    private fun removeSpecks(mask: Mask) {
        val maxSpeck = maxOf(2, minOf(mask.width, mask.height) / 100)
        forEachComponent(mask, PageRect(0, 0, mask.width, mask.height)) { bounds, cells, size ->
            if (bounds.width <= maxSpeck && bounds.height <= maxSpeck) {
                for (i in 0 until size) mask.ink[cells[i]] = false
            }
        }
    }

    /**
     * Visits the 8-connected content components inside [region]. [action] receives the bounds and
     * the first `size` entries of `cells`, which are only valid during the call.
     */
    private inline fun forEachComponent(
        mask: Mask,
        region: PageRect,
        action: (bounds: PageRect, cells: IntArray, size: Int) -> Unit,
    ) {
        val visited = BooleanArray(mask.ink.size)
        // Serves as both the flood fill queue and the list of cells in the component.
        val cells = IntArray(region.width * region.height)
        for (startY in region.top until region.bottom) {
            for (startX in region.left until region.right) {
                val start = startY * mask.width + startX
                if (!mask.ink[start] || visited[start]) continue

                visited[start] = true
                cells[0] = start
                var head = 0
                var size = 1
                var left = startX
                var right = startX
                var bottom = startY
                while (head < size) {
                    val x = cells[head] % mask.width
                    val y = cells[head] / mask.width
                    head++
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    bottom = maxOf(bottom, y)
                    for (ny in maxOf(region.top, y - 1)..minOf(region.bottom - 1, y + 1)) {
                        for (nx in maxOf(region.left, x - 1)..minOf(region.right - 1, x + 1)) {
                            val next = ny * mask.width + nx
                            if (mask.ink[next] && !visited[next]) {
                                visited[next] = true
                                cells[size++] = next
                            }
                        }
                    }
                }
                action(PageRect(left, startY, right + 1, bottom + 1), cells, size)
            }
        }
    }

    private class Cutter(private val mask: Mask, private val rightToLeft: Boolean) {

        private val minPanelWidth = maxOf(1, mask.width * 8 / 100)
        private val minPanelHeight = maxOf(1, mask.height * 5 / 100)
        private val minGutter = maxOf(2, minOf(mask.width, mask.height) * 6 / 1000)

        /** Returns the panels of [region] in reading order; empty if it holds nothing panel sized. */
        fun cut(region: PageRect): List<PageRect> {
            val bounds = trim(region) ?: return emptyList()
            if (!isPanelSized(bounds)) return emptyList()

            // Rows take precedence over columns, which gives the reading order of a regular grid.
            val rows = segments(bounds.top, bounds.bottom) { y -> rowHasInk(y, bounds.left, bounds.right) }
            if (rows.size > 1) {
                val panels = rows.flatMap { cut(PageRect(bounds.left, it.first, bounds.right, it.last + 1)) }
                return panels.ifEmpty { listOf(bounds) }
            }

            val columns = segments(bounds.left, bounds.right) { x -> columnHasInk(x, bounds.top, bounds.bottom) }
            if (columns.size > 1) {
                val ordered = if (rightToLeft) columns.asReversed() else columns
                val panels = ordered.flatMap { cut(PageRect(it.first, bounds.top, it.last + 1, bounds.bottom)) }
                return panels.ifEmpty { listOf(bounds) }
            }

            return splitInterlocked(bounds) ?: listOf(bounds)
        }

        private fun isPanelSized(rect: PageRect) = rect.width >= minPanelWidth && rect.height >= minPanelHeight

        private fun rowHasInk(y: Int, left: Int, right: Int): Boolean {
            for (x in left until right) if (mask.ink[y * mask.width + x]) return true
            return false
        }

        private fun columnHasInk(x: Int, top: Int, bottom: Int): Boolean {
            for (y in top until bottom) if (mask.ink[y * mask.width + x]) return true
            return false
        }

        /** Shrinks [region] to its content, or returns null if it has none. */
        private fun trim(region: PageRect): PageRect? {
            var (left, top, right, bottom) = region
            while (top < bottom && !rowHasInk(top, left, right)) top++
            if (top == bottom) return null
            while (!rowHasInk(bottom - 1, left, right)) bottom--
            while (!columnHasInk(left, top, bottom)) left++
            while (!columnHasInk(right - 1, top, bottom)) right--
            return PageRect(left, top, right, bottom)
        }

        /** Splits a trimmed range into the runs separated by gaps at least as wide as a gutter. */
        private inline fun segments(from: Int, to: Int, hasInk: (Int) -> Boolean): List<IntRange> {
            val result = mutableListOf<IntRange>()
            var start = from
            var lastInk = from
            for (i in from until to) {
                if (!hasInk(i)) continue
                if (i - lastInk - 1 >= minGutter) {
                    result += start..lastInk
                    start = i
                }
                lastInk = i
            }
            result += start..lastInk
            return result
        }

        /**
         * Separates panels arranged so that no gutter runs all the way across. Returns null unless
         * [region] consists of several large pieces whose bounds barely overlap.
         */
        private fun splitInterlocked(region: PageRect): List<PageRect>? {
            val pieces = mutableListOf<PageRect>()
            forEachComponent(mask, region) { bounds, _, _ ->
                if (isPanelSized(bounds)) pieces += bounds
            }
            if (pieces.size < 2) return null
            for (i in pieces.indices) {
                for (j in i + 1 until pieces.size) {
                    if (overlaps(pieces[i], pieces[j])) return null
                }
            }
            val coveredArea = pieces.sumOf { it.width.toLong() * it.height }
            if (coveredArea * 5 < region.width.toLong() * region.height * 3) return null
            return inReadingOrder(pieces)
        }

        private fun overlaps(a: PageRect, b: PageRect): Boolean {
            val width = minOf(a.right, b.right) - maxOf(a.left, b.left)
            val height = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
            if (width <= 0 || height <= 0) return false
            val smallerArea = minOf(a.width.toLong() * a.height, b.width.toLong() * b.height)
            return width.toLong() * height * 20 > smallerArea
        }

        private fun inReadingOrder(panels: List<PageRect>): List<PageRect> {
            val remaining = panels.sortedBy { it.top }.toMutableList()
            val result = mutableListOf<PageRect>()
            while (remaining.isNotEmpty()) {
                val highest = remaining.first()
                // Panels starting above the middle of the highest one are read in the same row.
                val row = remaining.filter { it.top <= highest.top + highest.height / 2 }
                val next = if (rightToLeft) row.maxBy { it.right } else row.minBy { it.left }
                result += next
                remaining -= next
            }
            return result
        }
    }
}
