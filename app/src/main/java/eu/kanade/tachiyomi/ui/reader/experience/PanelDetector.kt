package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.abs
import kotlin.math.floor

/**
 * Finds the panels of a comic page, or cuts a long strip into screen sized pieces.
 *
 * Where panels can't be told apart they are reported as one larger rectangle, so that nothing on the page is lost.
 */
object PanelDetector {

    /** Images at least this many times taller than wide are scrolled strips rather than pages. */
    private const val STRIP_RATIO = 2

    /** Pages are analysed in blocks of pixels so that there are at most this many of them per page. */
    private const val MAX_PAGE_CELLS = 1_100_000

    /** Whether an image is a long strip, which is cut to pieces instead of into panels. */
    fun isStrip(width: Int, height: Int): Boolean = height >= width * STRIP_RATIO

    /** Puts [panels] of a page in the order in which they are read. */
    fun sort(panels: List<PageRect>, width: Int, height: Int, rightToLeft: Boolean): List<PageRect> {
        return ReadingOrder(rightToLeft).sortPage(panels, width, height)
    }

    /**
     * @param pixels ARGB pixels in row-major order.
     * @return panels in reading order, never empty. A page without detectable panels yields a
     * single rectangle covering the whole page.
     */
    fun detect(pixels: IntArray, width: Int, height: Int, rightToLeft: Boolean): List<PageRect> {
        require(width > 0 && height > 0) { "Page size must be positive" }
        require(pixels.size.toLong() >= width.toLong() * height) { "Not enough pixels for the page size" }

        if (isStrip(width, height)) return StripCutter(pixels, width, height).pieces()

        val pages = if (width > height) 2 else 1
        var scale = 1
        while (width.toLong() * height / (scale * scale) > MAX_PAGE_CELLS * pages) scale++
        val gutterCutter = GutterCutter(pixels, width, height)
        val cuts = mutableMapOf<PageRect, List<PageRect>>()
        fun cutAlongGutters(panel: PageRect) = cuts.getOrPut(panel) {
            // Banners hold lettering, whose strokes look like gutters
            if (width > height * 2) listOf(panel) else gutterCutter.cut(panel, scale)
        }
        val masks = backgroundColors(pixels, width, height).map { Mask(pixels, width, height, scale, it) }
        // The right background shows the most gutters.
        val mask = masks.singleOrNull() ?: masks.maxBy { mask ->
            PageCutter(mask, useBorders = false, ::cutAlongGutters).panels().size
        }
        val cutter = PageCutter(mask, useBorders = !mask.isDark, ::cutAlongGutters)
        val panels = cutter.panels()
        if (cutter.isPicture(panels)) return listOf(PageRect(0, 0, width, height))

        // A few small scraps on an otherwise empty page are not a panel layout.
        if (panels.sumOf { it.area } * 5 < mask.width.toLong() * mask.height) {
            return listOf(PageRect(0, 0, width, height))
        }
        return ReadingOrder(rightToLeft).sortPage(panels, mask.width, mask.height).map {
            PageRect(
                it.left * scale,
                it.top * scale,
                minOf(it.right * scale, width),
                minOf(it.bottom * scale, height),
            )
        }
    }
}

private val PageRect.area: Long get() = width.toLong() * height

private fun union(a: PageRect, b: PageRect) =
    PageRect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))

private fun overlap(a: PageRect, b: PageRect): Long {
    val width = minOf(a.right, b.right) - maxOf(a.left, b.left)
    val height = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    return if (width <= 0 || height <= 0) 0 else width.toLong() * height
}

private fun distance(a: PageRect, b: PageRect) = maxOf(
    0,
    maxOf(a.left, b.left) - minOf(a.right, b.right),
    maxOf(a.top, b.top) - minOf(a.bottom, b.bottom),
)

/** The colour as it looks on a white page, without alpha. */
private fun onWhite(argb: Int): Int {
    val alpha = argb ushr 24
    if (alpha == 255) return argb and 0xFFFFFF
    fun blend(channel: Int) = (channel * alpha + 255 * (255 - alpha)) / 255
    return (blend((argb shr 16) and 0xFF) shl 16) or (blend((argb shr 8) and 0xFF) shl 8) or blend(argb and 0xFF)
}

private fun isDark(color: Int) = maxOf(color shr 16, (color shr 8) and 0xFF, color and 0xFF) < 64

/** The colour most of the page's outer edge has, or white if there is no such colour, and any other likely one. */
private fun backgroundColors(pixels: IntArray, pageWidth: Int, pageHeight: Int): List<Int> {
    val ring = maxOf(1, minOf(pageWidth, pageHeight) / 100)
    // Four bits per channel, which puts slightly different shades of paper together.
    val counts = IntArray(4096)
    var total = 0
    for (y in 0 until pageHeight) {
        val isEdgeRow = y < ring || y >= pageHeight - ring
        var x = 0
        while (x < pageWidth) {
            val color = onWhite(pixels[y * pageWidth + x])
            counts[((color shr 12) and 0xF00) or ((color shr 8) and 0xF0) or ((color shr 4) and 0xF)]++
            total++
            x++
            // Inner rows only contribute their two ends.
            if (!isEdgeRow && x == ring) x = maxOf(x, pageWidth - ring)
        }
    }
    val dominant = counts.indices.maxBy { counts[it] }

    fun level(bits: Int) = when (bits) {
        0 -> 0
        15 -> 255
        else -> bits * 16 + 8
    }
    val background = if (counts[dominant] * 4 < total) {
        0xFFFFFF
    } else {
        (level(dominant shr 8) shl 16) or (level((dominant shr 4) and 0xF) shl 8) or level(dominant and 0xF)
    }
    val other = if (isDark(background)) 0xFFFFFF else 0
    val otherCount = if (other == 0) counts[0] else counts[4095]
    return if (otherCount * 12 >= total) listOf(background, other) else listOf(background)
}

/** The page in cells of [scale] x [scale] pixels, each holding how far it is from the background colour (0..255). */
private class Mask(pixels: IntArray, pageWidth: Int, pageHeight: Int, scale: Int, background: Int) {
    val width = (pageWidth + scale - 1) / scale
    val height = (pageHeight + scale - 1) / scale
    val contrast = IntArray(width * height)

    /** Whether the page's background is black or close to it. Panels on it have no frames. */
    val isDark = isDark(background)

    init {
        val red = background shr 16
        val green = (background shr 8) and 0xFF
        val blue = background and 0xFF
        for (y in 0 until height) {
            val top = y * scale
            val bottom = minOf(pageHeight, top + scale)
            for (x in 0 until width) {
                val left = x * scale
                val right = minOf(pageWidth, left + scale)
                var sum = 0
                for (pixelY in top until bottom) {
                    for (i in pixelY * pageWidth + left until pixelY * pageWidth + right) {
                        val color = onWhite(pixels[i])
                        sum += maxOf(
                            abs((color shr 16) - red),
                            abs(((color shr 8) and 0xFF) - green),
                            abs((color and 0xFF) - blue),
                        )
                    }
                }
                contrast[y * width + x] = sum / ((bottom - top) * (right - left))
            }
        }
    }

    fun isInk(cell: Int) = contrast[cell] > BACKGROUND_TOLERANCE

    private companion object {
        const val BACKGROUND_TOLERANCE = 26
    }
}

/** A list of intervals: [start] until [end] on the line numbered [line], which may be a row or a column. */
private class Spans(capacity: Int = 256) {
    var line = IntArray(capacity)
        private set
    var start = IntArray(capacity)
        private set
    var end = IntArray(capacity)
        private set
    var size = 0
        private set

    fun add(line: Int, start: Int, end: Int) {
        if (size == this.line.size) {
            this.line = this.line.copyOf(size * 2)
            this.start = this.start.copyOf(size * 2)
            this.end = this.end.copyOf(size * 2)
        }
        this.line[size] = line
        this.start[size] = start
        this.end[size] = end
        size++
    }

    fun everyNthLine(n: Int): Spans {
        if (n == 1) return this
        val result = Spans(size / n + 1)
        for (i in 0 until size) if (line[i] % n == 0) result.add(line[i], start[i], end[i])
        return result
    }
}

/** A set of cells, as runs sorted by row and then by column. */
private class Region(capacity: Int = 256) {
    val runs = Spans(capacity)
    var area = 0
        private set
    private var left = Int.MAX_VALUE
    private var right = 0

    val isEmpty get() = runs.size == 0
    val bounds get() = PageRect(left, runs.line[0], right, runs.line[runs.size - 1] + 1)

    fun add(row: Int, start: Int, end: Int) {
        if (start >= end) return
        runs.add(row, start, end)
        area += end - start
        left = minOf(left, start)
        right = maxOf(right, end)
    }

    /** Splits the region into its connected parts. */
    fun components(): List<Region> {
        val parent = IntArray(runs.size) { it }
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }
        var above = 0
        for (i in 0 until runs.size) {
            val row = runs.line[i]
            while (runs.line[above] < row - 1 || (runs.line[above] == row - 1 && runs.end[above] <= runs.start[i])) {
                above++
            }
            var j = above
            while (runs.line[j] == row - 1 && runs.start[j] < runs.end[i]) {
                val a = root(i)
                val b = root(j)
                parent[maxOf(a, b)] = minOf(a, b)
                j++
            }
        }
        val parts = arrayOfNulls<Region>(runs.size)
        for (i in 0 until runs.size) {
            val r = root(i)
            val part = parts[r] ?: Region().also { parts[r] = it }
            part.add(runs.line[i], runs.start[i], runs.end[i])
        }
        return parts.filterNotNull()
    }
}

private inline fun regionWhere(width: Int, height: Int, contains: (cell: Int) -> Boolean): Region {
    val region = Region(4096)
    for (y in 0 until height) {
        val row = y * width
        var x = 0
        while (x < width) {
            while (x < width && !contains(row + x)) x++
            val start = x
            while (x < width && contains(row + x)) x++
            region.add(y, start, x)
        }
    }
    return region
}

/**
 * Cuts a page into panels. The background is flooded in from the margins, which leaves the panels as solid regions,
 * and regions that art or speech bubbles hold together are cut along the gutters and borders still visible.
 */
private class PageCutter(
    private val mask: Mask,
    private val useBorders: Boolean,
    private val cutAlongGutters: (PageRect) -> List<PageRect>,
) {
    private val width = mask.width
    private val height = mask.height

    /** The width of one page, given that landscape images usually show two. */
    private val pageWidth = if (width > height) width / 2 else width
    private val shortSide = minOf(pageWidth, height)

    private val minPanelWidth = maxOf(1, pageWidth * 7 / 100)

    /** Banners and comic strips have a single row of panels, so anything low in them is lettering. */
    private val minPanelHeight = maxOf(1, height * (if (width > height * 2) 40 else 4) / 100)
    private val maxGutter = shortSide * 7 / 100

    private val isBackground = Flood(mask, shortSide).fill()
    private val bubbles = findBubbles()
    private val isBubble = markBubbles()

    fun panels(): List<PageRect> {
        val regions = regionWhere(width, height) { !isBackground[it] }.components().flatMap(::cut)
        val (large, scraps) = regions.partition { isPanelSized(it.bounds) }
        val panels = mergeNested(mergeFrameless(large)).toMutableList()
        addScraps(scraps.map { it.bounds }, panels)
        val parts = mergeNested(panels).ifEmpty { listOf(PageRect(0, 0, width, height)) }.flatMap(cutAlongGutters)
        return includeBubbles(dropShadows(joinSlivers(dropRepeated(parts))))
    }

    /** Whether [panels] are only the figures and lettering of one picture, such as a title page or a contents page. */
    fun isPicture(panels: List<PageRect>): Boolean {
        if (panels.size < 2 || mask.isDark) return false
        val framed = panels.filter(::isFramed)
        val framedArea = framed.sumOf { it.area }
        return framed.size * 6 <= panels.size ||
            (framed.size * 3 <= panels.size && framedArea * 10 < panels.sumOf { it.area })
    }

    /** Panels have ink all along at least some of their sides, from their frame or because art fills them. */
    private fun isFramed(panel: PageRect): Boolean {
        val depth = maxOf(2, pageWidth * 14 / 1000)
        fun hasInk(rows: IntRange, columns: IntRange) = rows.any { y -> columns.any { x -> mask.isInk(y * width + x) } }
        fun isFilled(side: IntRange, hasInkAt: (Int) -> Boolean) =
            side.count(hasInkAt) * 10 >= (side.last - side.first + 1) * 7

        val rows = panel.top until panel.bottom
        val columns = panel.left until panel.right
        val left = panel.left until minOf(panel.right, panel.left + depth)
        val right = maxOf(panel.left, panel.right - depth) until panel.right
        val top = panel.top until minOf(panel.bottom, panel.top + depth)
        val bottom = maxOf(panel.top, panel.bottom - depth) until panel.bottom
        val filledSides = listOf(
            isFilled(rows) { hasInk(it..it, left) },
            isFilled(rows) { hasInk(it..it, right) },
            isFilled(columns) { hasInk(top, it..it) },
            isFilled(columns) { hasInk(bottom, it..it) },
        )
        return filledSides.count { it } >= 2
    }

    /** Drops texture in the margins of a black page, which has next to nothing bright in it. */
    private fun dropShadows(panels: List<PageRect>): List<PageRect> {
        if (!mask.isDark) return panels
        val visible = panels.filter { panel ->
            var bright = 0
            for (y in panel.top until panel.bottom) {
                for (x in panel.left until panel.right) if (mask.contrast[y * width + x] > BRIGHT) bright++
            }
            bright * 100L >= panel.area * 2
        }
        return visible.ifEmpty { panels }
    }

    /** Panels with slanted borders overlap, so cutting them can bring up the same piece twice. */
    private fun dropRepeated(parts: List<PageRect>): List<PageRect> {
        val result = mutableListOf<PageRect>()
        for (part in parts.sortedByDescending { it.area }) {
            if (result.none { overlap(part, it) * 100 >= part.area * 70 }) result += part
        }
        return result
    }

    /** Joins what is too narrow to be a panel, such as a sound effect beside one, with its neighbour. */
    private fun joinSlivers(panels: List<PageRect>): List<PageRect> {
        val (slivers, result) = panels.partition { minOf(it.width, it.height) * 100 < shortSide * 7 }
        if (result.isEmpty()) return panels
        val joined = result.toMutableList()
        for (sliver in slivers) {
            val nearest = joined.indices.minBy { distance(joined[it], sliver) }
            joined[nearest] = union(joined[nearest], sliver)
        }
        return joined
    }

    /** The cells inside bubbles, letters included. */
    private fun markBubbles(): BooleanArray {
        val cells = BooleanArray(width * height)
        for (bubble in bubbles) {
            val runs = bubble.runs
            var first = 0
            for (i in 0 until runs.size) {
                val row = runs.line[i]
                if (runs.line[first] != row) first = i
                cells.fill(true, row * width + runs.start[first], row * width + runs.end[i])
            }
        }
        return cells
    }

    private fun isPanelSized(rect: PageRect) = rect.width >= minPanelWidth && rect.height >= minPanelHeight

    /** Areas enclosed by ink that are about the size and shape of a speech bubble. */
    private fun findBubbles(): List<Region> {
        return regionWhere(width, height) { !isBackground[it] && !mask.isInk(it) }.components().filter {
            val bounds = it.bounds
            it.area * 500L >= pageWidth.toLong() * height &&
                it.area * 100L >= bounds.area * 45 &&
                bounds.width * 2 <= pageWidth &&
                bounds.height * 3 <= height
        }
    }

    /** Cuts a connected [region] into panels. Smaller pieces that come off on the way are kept as they are. */
    private fun cut(region: Region): List<Region> {
        if (!isPanelSized(region.bounds)) return listOf(region)
        val parts = candidateLines(region)
            .map { line -> split(region, line).map { it.components() } }
            // A line that only takes a corner off isn't a border.
            .firstOrNull { halves -> halves.all { half -> half.any { isPanelSized(it.bounds) } } }
            ?: return listOf(region)
        return parts.flatten().flatMap(::cut)
    }

    /** Open gutters come before partly covered ones, and those before borders without a gutter. */
    private fun candidateLines(region: Region): Sequence<Line> {
        val profiles = listOf(Profile(region, isVertical = true), Profile(region, isVertical = false))
            .filter { it.canSplit }
        val kinds = sequenceOf(::openGutter, ::coveredGutter, ::sharedBorder)
        return kinds.flatMap { find -> profiles.mapNotNull(find).sortedByDescending { it.score } }
    }

    private fun openGutter(profile: Profile): Line? {
        val line = profile.lines.best(profile.gaps, MIN_OPEN_GUTTER) ?: return null
        val trace = Trace(profile, line)
        return line.takeIf { trace.straight * 2 >= trace.open }
    }

    /** A gutter of which enough can be seen at both ends, with bubbles or art over the rest. */
    private fun coveredGutter(profile: Profile): Line? {
        val line = profile.lines.longest(profile.gaps) ?: return null
        val trace = Trace(profile, line)
        val minStraight = maxOf(6, trace.length / 8, maxOf(pageWidth, height) * 3 / 100)
        val slack = maxOf(4, trace.length / 10)
        val isGutter = trace.straight >= minStraight &&
            trace.blockedBefore <= slack &&
            trace.blockedAfter <= slack &&
            trace.blockedWithin * 4 <= trace.reach * 3
        return line.takeIf { isGutter }
    }

    /** A line drawn between two panels that have no gutter. */
    private fun sharedBorder(profile: Profile): Line? {
        if (!useBorders || profile.bounds.area * 100 < pageWidth.toLong() * height * 8) return null
        return profile.lines.best(profile.strokes(), MIN_BORDER)
    }

    private fun split(region: Region, line: Line): List<Region> {
        val before = Region(region.runs.size)
        val after = Region(region.runs.size)
        val runs = region.runs
        for (i in 0 until runs.size) {
            val row = runs.line[i]
            val start = runs.start[i]
            val end = runs.end[i]
            // Along a run the side changes at most once, as lines are straight.
            val startsBefore = line.isBefore(start, row)
            var turn = end
            if (line.isBefore(end - 1, row) != startsBefore) {
                turn = start + 1
                while (line.isBefore(turn, row) == startsBefore) turn++
            }
            (if (startsBefore) before else after).add(row, start, turn)
            (if (startsBefore) after else before).add(row, turn, end)
        }
        return listOf(before, after)
    }

    /** Joins neighbours without a straight edge between them, which are parts of one panel that has no frame. */
    private fun mergeFrameless(regions: List<Region>): List<PageRect> {
        val columns = regions.map { Profile(it, isVertical = true) }
        val rows = regions.map { Profile(it, isVertical = false) }
        val group = IntArray(regions.size) { it }
        for (i in regions.indices) {
            for (j in regions.indices) {
                val a = regions[i].bounds
                val b = regions[j].bounds
                val sharedWidth = minOf(a.right, b.right) - maxOf(a.left, b.left)
                val sharedHeight = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                val isBeside = a.left < b.left && a.right < b.right && -sharedWidth <= maxGutter &&
                    sharedHeight * 2 > minOf(a.height, b.height) && sharedWidth * 2 < minOf(a.width, b.width)
                val isAbove = a.top < b.top && a.bottom < b.bottom && -sharedHeight <= maxGutter &&
                    sharedWidth * 2 > minOf(a.width, b.width) && sharedHeight * 2 < minOf(a.height, b.height)
                val hasNoEdge = (isBeside && !columns[i].hasStraightEnd && !columns[j].hasStraightStart) ||
                    (isAbove && !rows[i].hasStraightEnd && !rows[j].hasStraightStart)
                if (hasNoEdge) {
                    val joined = group[j]
                    for (k in group.indices) if (group[k] == joined) group[k] = group[i]
                }
            }
        }
        return regions.indices.groupBy { group[it] }.values.map { members ->
            members.map { regions[it].bounds }.reduce(::union)
        }
    }

    private fun mergeNested(rects: List<PageRect>): List<PageRect> {
        val result = mutableListOf<PageRect>()
        for (rect in rects.sortedByDescending { it.area }) {
            val outer = result.indexOfFirst { overlap(rect, it) * 100 >= rect.area * 65 }
            if (outer < 0) result += rect else result[outer] = union(result[outer], rect)
        }
        return result
    }

    /** Makes sure that what is too small to be a panel, such as text between panels, still ends up in one. */
    private fun addScraps(scraps: List<PageRect>, panels: MutableList<PageRect>) {
        val loose = scraps.filter { scrap ->
            val isSpeck = maxOf(scrap.width, scrap.height) <= maxOf(2, shortSide / 100)
            !isSpeck && panels.none { overlap(scrap, it) * 10 >= scrap.area * 8 }
        }
        for (cluster in cluster(loose)) {
            if (isPageNumber(cluster)) continue
            val nearest = panels.indices.minByOrNull { distance(panels[it], cluster) }
            val belongsToNearest = nearest != null && distance(panels[nearest], cluster) <= shortSide / 10
            if (belongsToNearest && !isPanelSized(cluster)) {
                panels[nearest] = union(panels[nearest], cluster)
            } else {
                panels += withPadding(cluster)
            }
        }
    }

    private fun isPageNumber(rect: PageRect): Boolean {
        val isAtEdge = rect.top * 100 >= height * 94 || rect.bottom * 100 <= height * 6
        return isAtEdge && rect.height * 50 <= height && rect.width * 100 <= pageWidth * 6
    }

    private fun withPadding(rect: PageRect): PageRect {
        val padding = shortSide / 50
        return PageRect(
            maxOf(0, rect.left - padding),
            maxOf(0, rect.top - padding),
            minOf(width, rect.right + padding),
            minOf(height, rect.bottom + padding),
        )
    }

    /** Groups rectangles that are closer to each other than about a gutter. */
    private fun cluster(rects: List<PageRect>): List<PageRect> {
        val cell = maxOf(1, shortSide / 60)
        val columns = (width - 1) / cell + 1
        val rows = (height - 1) / cell + 1
        val group = IntArray(columns * rows) { -1 }
        val taken = BooleanArray(columns * rows)
        for (rect in rects) {
            for (y in rect.top / cell..(rect.bottom - 1) / cell) {
                taken.fill(true, y * columns + rect.left / cell, y * columns + (rect.right - 1) / cell + 1)
            }
        }
        regionWhere(columns, rows) { taken[it] }.components().forEachIndexed { index, part ->
            val runs = part.runs
            for (i in 0 until runs.size) {
                group.fill(index, runs.line[i] * columns + runs.start[i], runs.line[i] * columns + runs.end[i])
            }
        }
        return rects.groupBy { group[it.top / cell * columns + it.left / cell] }.values.map { it.reduce(::union) }
    }

    /** Extends the panel that holds most of a bubble where a cut would leave the bubble in pieces. */
    private fun includeBubbles(panels: List<PageRect>): List<PageRect> {
        val result = panels.toMutableList()
        for (bubble in bubbles) {
            val bounds = bubble.bounds
            val holder = panels.indices.maxByOrNull { overlap(panels[it], bounds) } ?: break
            if (overlap(panels[holder], bounds) > 0 && result.none { overlap(it, bounds) == bounds.area }) {
                result[holder] = union(result[holder], bounds)
            }
        }
        return result
    }

    /** A straight line through a region: x by row if [isVertical], otherwise y by column. */
    private class Line(
        val isVertical: Boolean,
        val slope: Double,
        private val offset: Double,
        private val middle: Double,
        val score: Double,
    ) {
        fun at(position: Int) = offset + slope * (position - middle)

        fun isBefore(x: Int, y: Int) = if (isVertical) x < at(y) else y < at(x)
    }

    /** A region as seen along its rows, to find vertical lines, or along its columns, to find horizontal ones. */
    private inner class Profile(region: Region, private val isVertical: Boolean) {
        val bounds = region.bounds
        private val low = if (isVertical) bounds.left else bounds.top
        private val high = if (isVertical) bounds.right else bounds.bottom
        private val minSize = if (isVertical) minPanelWidth else minPanelHeight

        val from = if (isVertical) bounds.top else bounds.left
        val length = if (isVertical) bounds.height else bounds.width

        /** Where the region starts and ends on each line. */
        val start = IntArray(length) { Int.MAX_VALUE }
        val end = IntArray(length)

        /** Background between two parts of the region, no wider than a gutter. */
        val gaps = Spans()

        val canSplit = high - low >= 2 * minSize
        val lines by lazy { LineFinder(this, isVertical, low, high, minSize) }
        val hasStraightStart by lazy { isStraight(start) }
        val hasStraightEnd by lazy { isStraight(end) }

        init {
            val runs = region.runs
            for (i in 0 until runs.size) {
                if (isVertical) {
                    extend(runs.line[i], runs.start[i], runs.end[i])
                } else {
                    for (x in runs.start[i] until runs.end[i]) extend(x, runs.line[i], runs.line[i] + 1)
                }
            }
        }

        private fun extend(line: Int, partStart: Int, partEnd: Int) {
            val i = line - from
            if (start[i] == Int.MAX_VALUE) {
                start[i] = partStart
            } else if (partStart - end[i] in 2..maxGutter) {
                gaps.add(line, end[i], partStart)
            }
            end[i] = partEnd
        }

        fun cell(line: Int, across: Int) = if (isVertical) line * width + across else across * width + line

        /** Dark strokes and the edges of dark areas, any of which could be part of a drawn border. */
        fun strokes(): Spans {
            val strokes = Spans(4096)
            val step = if (isVertical) 1 else width
            for (i in 0 until length) {
                val line = from + i
                if (end[i] == 0) continue
                var cell = cell(line, start[i])
                var position = start[i]
                while (position < end[i]) {
                    val strokeStart = position
                    while (position < end[i] && mask.contrast[cell] >= DARK) {
                        position++
                        cell += step
                    }
                    if (position - strokeStart > MAX_STROKE) {
                        strokes.add(line, strokeStart, strokeStart + 2)
                        strokes.add(line, position - 2, position)
                    } else if (position > strokeStart) {
                        strokes.add(line, strokeStart, position)
                    }
                    position++
                    cell += step
                }
            }
            return strokes
        }

        private fun isStraight(edge: IntArray): Boolean {
            val spans = Spans(length)
            for (i in edge.indices) if (end[i] > 0) spans.add(from + i, edge[i] - 1, edge[i] + 2)
            val finder = LineFinder(this, isVertical, low - 2, high + 3, minSize = 0)
            return (finder.longest(spans)?.score ?: 0.0) * 2 >= spans.size
        }
    }

    /** Finds the straight line that passes through the most spans, by letting every span vote for each slope. */
    private class LineFinder(
        private val profile: Profile,
        private val isVertical: Boolean,
        private val low: Int,
        high: Int,
        private val minSize: Int,
    ) {
        private val middle = profile.from + profile.length / 2.0
        private val votes = IntArray(high - low + 1)
        private val lengths = IntArray(high - low + 1)

        /** The line with the highest share of its length inside [spans], if it reaches [minShare]. */
        fun best(spans: Spans, minShare: Double): Line? {
            val line = search(spans, minShare * 0.8) { votes, length -> votes.toDouble() / length }
            return line?.takeIf { it.score >= minShare }
        }

        /** The line with the most spans on it, scored by their number. */
        fun longest(spans: Spans): Line? = search(spans, 1.0) { votes, _ -> votes.toDouble() }

        private inline fun search(spans: Spans, minScore: Double, score: (votes: Int, length: Int) -> Double): Line? {
            if (spans.size == 0) return null
            val step = maxOf(1, profile.length / COARSE_LINES)
            val sample = spans.everyNthLine(step)
            var coarse: Line? = null
            for (i in -MAX_SLOPE..MAX_SLOPE) {
                val line = bestAt(i * SLOPE_STEP, sample, step, score) ?: continue
                if (coarse == null || line.score > coarse.score) coarse = line
            }
            if (coarse == null || coarse.score < minScore) return null

            var best: Line? = null
            for (i in -FINE_STEPS..FINE_STEPS) {
                val line = bestAt(coarse.slope + i * SLOPE_STEP / (FINE_STEPS + 1), spans, 1, score) ?: continue
                if (best == null || line.score > best.score) best = line
            }
            return best
        }

        private inline fun bestAt(slope: Double, spans: Spans, step: Int, score: (Int, Int) -> Double): Line? {
            votes.fill(0)
            lengths.fill(0)
            for (i in 0 until spans.size) count(votes, slope, spans.line[i], spans.start[i], spans.end[i])
            var i = (step - profile.from % step) % step
            while (i < profile.length) {
                if (profile.end[i] > 0) count(lengths, slope, profile.from + i, profile.start[i], profile.end[i])
                i += step
            }

            var currentVotes = 0
            var currentLength = 0
            var bestScore = 0.0
            var first = 0
            var last = 0
            for (offset in 0 until votes.size - 1) {
                currentVotes += votes[offset]
                currentLength += lengths[offset]
                val isInside = offset >= minSize && offset < votes.size - 1 - minSize
                if (!isInside || currentLength * step < MIN_LENGTH || currentVotes == 0) continue
                val current = score(currentVotes, currentLength)
                if (current > bestScore) {
                    bestScore = current
                    first = offset
                    last = offset
                } else if (current == bestScore && last == offset - 1) {
                    last = offset
                }
            }
            if (bestScore == 0.0) return null
            // Slightly favours lines that aren't slanted.
            val tilt = 1 - abs(slope) * 0.05
            return Line(isVertical, slope, low + (first + last + 1) / 2.0, middle, bestScore * tilt)
        }

        private fun count(into: IntArray, slope: Double, line: Int, start: Int, end: Int) {
            val shift = floor(low + slope * (line - middle) + 0.5).toInt()
            val from = start - shift
            val to = end - shift
            if (to <= 0 || from >= into.size - 1) return
            into[maxOf(0, from)]++
            into[minOf(into.size - 1, to)]--
        }
    }

    /** What a line meets on its way through a region, telling a gutter from space that is open by chance. */
    private inner class Trace(profile: Profile, line: Line) {
        /** How far the line runs inside the region. */
        var length = 0
            private set

        /** Where there is background of at most a gutter's width. */
        var open = 0
            private set

        /** Where in addition both sides of the gutter are in line. */
        var straight = 0
            private set

        /** From the first to the last straight part. */
        var reach = 0
            private set
        var blockedBefore = 0
            private set
        var blockedWithin = 0
            private set
        var blockedAfter = 0
            private set

        init {
            follow(profile, line)
        }

        private fun follow(profile: Profile, line: Line) {
            val walls = Spans()
            val isBlocked = BooleanArray(profile.length)
            for (i in 0 until profile.length) {
                val at = line.at(profile.from + i)
                val across = floor(at).toInt()
                if (across < profile.start[i] || across >= profile.end[i]) continue
                length++
                val row = profile.from + i
                isBlocked[i] = !isBubble[profile.cell(row, across)]
                if (!isBackground[profile.cell(row, across)]) continue

                var start = across
                while (across - start <= maxGutter && isBackground[profile.cell(row, start - 1)]) start--
                var end = across
                while (end - across <= maxGutter && isBackground[profile.cell(row, end)]) end++
                if (end - start <= maxGutter) {
                    walls.add(i, floor(start - at + 0.5).toInt(), floor(end - at + 0.5).toInt())
                }
            }
            open = walls.size
            if (open == 0) return

            val typicalStart = walls.start.copyOf(open).apply { sort() }[open / 2]
            val typicalEnd = walls.end.copyOf(open).apply { sort() }[open / 2]
            var first = -1
            var last = -1
            for (i in 0 until open) {
                if (abs(walls.start[i] - typicalStart) > 2 || abs(walls.end[i] - typicalEnd) > 2) continue
                isBlocked[walls.line[i]] = false
                straight++
                if (first < 0) first = walls.line[i]
                last = walls.line[i]
            }
            reach = last - first
            for (i in isBlocked.indices) {
                if (!isBlocked[i]) continue
                when {
                    i < first -> blockedBefore++
                    i > last -> blockedAfter++
                    else -> blockedWithin++
                }
            }
        }
    }

    private companion object {
        const val MIN_OPEN_GUTTER = 0.6
        const val MIN_BORDER = 0.9
        const val DARK = 120
        const val BRIGHT = 110
        const val MAX_STROKE = 5

        /** Slopes are tried in steps of this size, up to [MAX_SLOPE] steps to either side. */
        const val SLOPE_STEP = 0.02
        const val MAX_SLOPE = 25
        const val FINE_STEPS = 7

        /** About how many rows or columns the first search for a line looks at. */
        const val COARSE_LINES = 150
        const val MIN_LENGTH = 10
    }
}

/** Finds the background cells that are connected to the margins of the page. */
private class Flood(private val mask: Mask, private val shortSide: Int) {
    private val width = mask.width
    private val height = mask.height
    private val isFlooded = BooleanArray(width * height)
    private val queue = IntArray(width * height)
    private var size = 0

    /** Cells with only background around them. Others don't carry the flood, so broken borders don't leak. */
    private val isOpen = BooleanArray(width * height)

    fun fill(): BooleanArray {
        findOpenCells()
        val edges = listOf(
            Edge(origin = 0, step = 1, inward = width, length = width, depth = height),
            Edge(origin = (height - 1) * width, step = 1, inward = -width, length = width, depth = height),
            Edge(origin = 0, step = width, inward = 1, length = height, depth = width),
            Edge(origin = width - 1, step = width, inward = -1, length = height, depth = width),
        )
        if (minOf(width, height) <= 2 * EDGE) return isFlooded
        edges.forEach(::seed)

        var head = 0
        while (head < size) {
            val cell = queue[head++]
            val x = cell % width
            if (x > 0) reach(cell - 1)
            if (x < width - 1) reach(cell + 1)
            if (cell >= width) reach(cell - width)
            if (cell + width < isOpen.size) reach(cell + width)
        }
        for (i in 0 until size) {
            val x = queue[i] % width
            val y = queue[i] / width
            for (row in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                isFlooded.fill(true, row * width + maxOf(0, x - 1), row * width + minOf(width, x + 2))
            }
        }
        for (edge in edges) {
            for (i in 0 until edge.length) {
                if (!isFlooded[edge.cell(i, EDGE)]) continue
                for (depth in 0 until EDGE) isFlooded[edge.cell(i, depth)] = true
            }
        }
        return isFlooded
    }

    private fun findOpenCells() {
        for (y in 0 until height) {
            var clearColumns = 0
            for (x in 0..width) {
                val cell = y * width + x
                val isBlocked = x < width && (
                    mask.isInk(cell) ||
                        (y > 0 && mask.isInk(cell - width)) ||
                        (y < height - 1 && mask.isInk(cell + width))
                    )
                clearColumns = if (isBlocked) 0 else clearColumns + 1
                if (x > 0 && clearColumns >= minOf(3, x + 1)) isOpen[cell - 1] = true
            }
        }
    }

    private fun reach(cell: Int) {
        if (!isOpen[cell] || isFlooded[cell]) return
        isFlooded[cell] = true
        queue[size++] = cell
    }

    /** Starts the flood where the edge is a margin or a gutter runs into it, but not in art that bleeds off it. */
    private fun seed(edge: Edge) {
        val band = EDGE + maxOf(3, shortSide / 100)
        val isClear = BooleanArray(edge.length) { depthOfInk(edge, it, band) == band }
        val isMargin = isClear.count { it } * 10 >= edge.length * 9
        var from = 0
        while (from < edge.length) {
            var to = from
            while (to < edge.length && isClear[to]) to++
            if (to > from && (isMargin || isGutter(edge, from, to) || isPartialMargin(edge, from, to))) {
                for (i in from until to) reach(edge.cell(i, EDGE))
            }
            from = to + 1
        }
    }

    private fun isGutter(edge: Edge, from: Int, to: Int): Boolean {
        val depth = edge.depth * 6 / 100
        return to - from in 3..edge.length * 6 / 100 && depthOfInk(edge, (from + to) / 2, depth) >= depth
    }

    /** A margin next to only some panels, all of which end at the same distance from the edge. */
    private fun isPartialMargin(edge: Edge, from: Int, to: Int): Boolean {
        if ((to - from) * 10 < edge.length) return false
        val limit = edge.depth * 15 / 100
        val depths = IntArray(to - from) { depthOfInk(edge, from + it, limit) }
        val typical = depths.copyOf().apply { sort() }[depths.size / 2]
        return typical < limit && depths.count { abs(it - typical) <= 2 } * 10 >= depths.size * 6
    }

    private fun depthOfInk(edge: Edge, position: Int, limit: Int): Int {
        var depth = EDGE
        while (depth < limit && !mask.isInk(edge.cell(position, depth))) depth++
        return depth
    }

    /** One side of the page, addressed by the position along it and the depth into the page. */
    private class Edge(val origin: Int, val step: Int, val inward: Int, val length: Int, val depth: Int) {
        fun cell(position: Int, depth: Int) = origin + position * step + depth * inward
    }

    private companion object {
        /** Scans often have a dark line along the very edge, which is ignored. */
        const val EDGE = 3
    }
}

private class ReadingOrder(private val rightToLeft: Boolean) {

    fun sortPage(panels: List<PageRect>, width: Int, height: Int): List<PageRect> {
        if (width > height) {
            // The two pages of a spread are read one after the other, unlike the columns of a single page.
            val (left, right) = panels.partition { it.left + it.right < width }
            val gap = if (left.isEmpty() || right.isEmpty()) 0 else right.minOf { it.left } - left.maxOf { it.right }
            if (gap * 40 >= width) return if (rightToLeft) sort(right) + sort(left) else sort(left) + sort(right)
        }
        return sort(panels)
    }

    /** Rows take precedence over columns, which gives the order of a regular grid. */
    private fun sort(panels: List<PageRect>): List<PageRect> {
        if (panels.size < 2) return panels
        for (tolerance in TOLERANCES) {
            split(panels, tolerance, { it.top }, { it.bottom })?.let { (upper, lower) ->
                return sort(upper) + sort(lower)
            }
            split(panels, tolerance, { it.left }, { it.right })?.let { (left, right) ->
                return if (rightToLeft) sort(right) + sort(left) else sort(left) + sort(right)
            }
        }
        val highest = panels.minBy { it.top }
        // Panels starting above the middle of the highest one are read in the same row.
        val row = panels.filter { it.top <= highest.top + highest.height / 2 }
        val next = if (rightToLeft) row.maxBy { it.right } else row.minBy { it.left }
        return listOf(next) + sort(panels - next)
    }

    /** Splits where no panel is on both sides, except for the little that slanted borders and bubbles stick out. */
    private fun split(
        panels: List<PageRect>,
        tolerance: Double,
        start: (PageRect) -> Int,
        end: (PageRect) -> Int,
    ): Pair<List<PageRect>, List<PageRect>>? {
        val sorted = panels.sortedBy { start(it) + end(it) }
        val maxOverlap = sorted.minOf { end(it) - start(it) } * tolerance
        for (i in 1 until sorted.size) {
            val before = sorted.subList(0, i)
            val after = sorted.subList(i, sorted.size)
            if (before.maxOf { end(it) } - after.minOf { start(it) } <= maxOverlap) return before to after
        }
        return null
    }

    private companion object {
        /** How far panels may reach over the line between them, as a share of the smallest one. */
        val TOLERANCES = listOf(0.15, 0.35)
    }
}

/** Cuts a strip that is read by scrolling into pieces which fit a phone's screen at full width. */
private class StripCutter(private val pixels: IntArray, private val width: Int, private val height: Int) {
    private val scale = (width + MAX_COLUMNS - 1) / MAX_COLUMNS
    private val columns = maxOf(1, width / scale)
    private val rows = (height + scale - 1) / scale
    private val maxHeight = columns * 16 / 10

    /** A panel a little over [maxHeight] is better shown whole and slightly smaller than in two steps. */
    private val maxWholeHeight = columns * 21 / 10

    /** How many sharp changes of colour there are along each row. Text and outlines have many. */
    private val edges = IntArray(rows)

    /** Rows of a single colour. */
    private val isBlank = BooleanArray(rows)

    init {
        val shades = IntArray(columns)
        for (row in 0 until rows) {
            measureShades(row, shades)
            val average = shades.average()
            // Tolerates compression noise and specks.
            isBlank[row] = shades.count { abs(it - average) > MAX_NOISE } * 200 <= columns
            edges[row] = (2 until columns).count { abs(shades[it] - shades[it - 2]) > EDGE_CONTRAST }
        }
    }

    fun pieces(): List<PageRect> {
        val pieces = joinShort(blocks()).flatMap(::splitTall)
        if (pieces.isEmpty()) return listOf(PageRect(0, 0, width, height))
        return pieces.map { PageRect(0, it.first * scale, width, minOf((it.last + 1) * scale, height)) }
    }

    private fun measureShades(row: Int, shades: IntArray) {
        val top = row * scale
        val bottom = minOf(height, top + scale)
        for (column in 0 until columns) {
            var sum = 0
            for (y in top until bottom) {
                for (i in y * width + column * scale until y * width + (column + 1) * scale) {
                    val color = onWhite(pixels[i])
                    sum += (color shr 16) + 2 * ((color shr 8) and 0xFF) + (color and 0xFF)
                }
            }
            shades[column] = sum / (4 * (bottom - top) * scale)
        }
    }

    /** The stretches of rows with something on them, between bands of plain background. */
    private fun blocks(): List<IntRange> {
        val minBand = maxOf(2, columns * 3 / 100)
        val blocks = mutableListOf<IntRange>()
        var start = -1
        var last = -1
        for (row in 0 until rows) {
            if (isBlank[row]) continue
            if (start >= 0 && row - last > minBand) {
                blocks += start..last
                start = row
            } else if (start < 0) {
                start = row
            }
            last = row
        }
        if (start >= 0) blocks += start..last
        val padding = (minBand - 1) / 2
        return blocks
            // Dust and compression noise.
            .filter { it.length > columns / 70 }
            .map { maxOf(0, it.first - padding)..minOf(rows - 1, it.last + padding) }
    }

    /** Keeps what is too short to be a step of its own, such as a caption, with its closest neighbour. */
    private fun joinShort(blocks: List<IntRange>): List<IntRange> {
        val result = mutableListOf<IntRange>()
        for (block in blocks) {
            val previous = result.lastOrNull()
            val joined = previous?.let { it.first..block.last }
            val isShort = previous != null && minOf(previous.length, block.length) * 3 < columns
            if (joined != null && isShort && joined.length <= maxHeight && block.first - previous.last < columns / 2) {
                result[result.lastIndex] = joined
            } else {
                result += block
            }
        }
        return result
    }

    private fun splitTall(block: IntRange): List<IntRange> {
        val pieces = mutableListOf<IntRange>()
        var start = block.first
        while (block.last - start + 1 > maxWholeHeight) {
            val remaining = block.last - start + 1
            val target = remaining / ((remaining + maxHeight - 1) / maxHeight)
            val end = start + maxHeight
            val cut = (start + target / 2 until end).minBy { row ->
                val around = maxOf(start, row - 2)..minOf(block.last, row + 2)
                around.sumOf { edges[it] } * 100L + abs(row - start - target) * 100L / maxHeight
            }
            pieces += start until cut
            // Without a calm row the cut may go through a bubble, which is then whole in one of the pieces.
            val isCalm = edges[cut] * 50 <= columns
            start = if (isCalm) cut else maxOf(start + 1, cut - columns / 4)
        }
        pieces += start..block.last
        return pieces
    }

    private val IntRange.length get() = last - first + 1

    private companion object {
        const val MAX_COLUMNS = 400
        const val EDGE_CONTRAST = 24
        const val MAX_NOISE = 14
    }
}
