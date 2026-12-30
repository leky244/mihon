package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Splits areas along straight gutters that run all the way through them, also slanted, black or very narrow ones.
 *
 * Every row (or column) is searched for runs of plain black or white that could be a gutter, and a gutter is where
 * such runs of the same width line up.
 */
internal class GutterCutter(pixels: IntArray, pageWidth: Int, pageHeight: Int) {
    private val scale = maxOf(1, (minOf(pageWidth, pageHeight) + 300) / 1000)
    private val width = pageWidth / scale
    private val height = pageHeight / scale
    private val shades = IntArray(width * height)

    /** The width of one page, given that landscape images usually show two. */
    private val size = if (width > height) width / 2 else width
    private val minWidth = size * 9 / 100
    private val minHeight = height * 5 / 100

    init {
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0
                for (pixelY in y * scale until (y + 1) * scale) {
                    for (i in pixelY * pageWidth + x * scale until pixelY * pageWidth + (x + 1) * scale) {
                        val color = pixels[i]
                        val shade = (((color shr 16) and 0xFF) + 2 * ((color shr 8) and 0xFF) + (color and 0xFF)) / 4
                        val alpha = color ushr 24
                        sum += (shade * alpha + 255 * (255 - alpha)) / 255
                    }
                }
                shades[y * width + x] = sum / (scale * scale)
            }
        }
    }

    /**
     * Cuts [panel] into its parts, or returns only [panel] if there is no gutter in it.
     *
     * @param unit the size in pixels of the units that [panel] is in.
     */
    fun cut(panel: PageRect, unit: Int): List<PageRect> {
        val ratio = unit.toDouble() / scale
        val area = Shape.of(
            panel.left * ratio,
            panel.top * ratio,
            minOf(width.toDouble(), panel.right * ratio),
            minOf(height.toDouble(), panel.bottom * ratio),
        )
        val parts = split(area, depth = 0)
        if (parts.size == 1) return listOf(panel)
        return parts.map {
            PageRect(
                maxOf(panel.left, floor(it.left / ratio).toInt()),
                maxOf(panel.top, floor(it.top / ratio).toInt()),
                minOf(panel.right, ceil(it.right / ratio).toInt()),
                minOf(panel.bottom, ceil(it.bottom / ratio).toInt()),
            )
        }
    }

    private fun split(shape: Shape, depth: Int): List<Shape> {
        if (depth == MAX_DEPTH) return listOf(shape)
        val gutter = listOf(true, false)
            .flatMap { isVertical -> listOf(Tone.BLACK, Tone.WHITE).mapNotNull { find(shape, isVertical, it) } }
            .maxByOrNull { it.score }
            ?: return listOf(shape)
        return halves(shape, gutter).flatMap { split(it, depth + 1) }
    }

    private fun halves(shape: Shape, gutter: Gutter): List<Shape> {
        val half = gutter.width / 2
        return listOf(shape.clip(gutter, -half, keepBefore = true), shape.clip(gutter, half, keepBefore = false))
    }

    private fun isPanelSized(shape: Shape) = !shape.isEmpty &&
        shape.right - shape.left >= minWidth &&
        shape.bottom - shape.top >= minHeight &&
        shape.area * 100 >= size.toDouble() * height * 1.2

    private fun find(shape: Shape, isVertical: Boolean, tone: Tone): Gutter? {
        val from = ceil(if (isVertical) shape.top else shape.left).toInt()
        val to = floor(if (isVertical) shape.bottom else shape.right).toInt()
        val low = floor(if (isVertical) shape.left else shape.top).toInt()
        val high = ceil(if (isVertical) shape.right else shape.bottom).toInt()
        val minSize = if (isVertical) minWidth else minHeight
        if (to - from < minHeight || high - low < 2 * minSize) return null

        val runs = findRuns(shape, isVertical, tone, from, to)
        val middle = (from + to) / 2.0
        val candidates = Search(runs, low, high, middle, minSize).best()
        return candidates
            .mapNotNull { (slope, offset) ->
                trace(shape, runs, Gutter(isVertical, slope, offset, middle), tone, from, to)
            }
            .filter { gutter -> halves(shape, gutter).all(::isPanelSized) }
            .maxByOrNull { it.score }
    }

    private fun shade(line: Int, across: Int, isVertical: Boolean) =
        shades[if (isVertical) line * width + across else across * width + line]

    /** Plain stretches across every line that are as wide as a gutter could be. */
    private fun findRuns(shape: Shape, isVertical: Boolean, tone: Tone, from: Int, to: Int): Runs {
        val maxLength = size * tone.maxWidth / 1000
        val minLength = maxOf(tone.minCells, size * tone.minWidth / 1000)
        val runs = Runs(from, to)
        for (line in from until to) {
            runs.startLine(line)
            val (spanStart, spanEnd) = shape.span(line + 0.5, isVertical) ?: continue
            val start = ceil(spanStart).toInt()
            val end = minOf(floor(spanEnd).toInt(), if (isVertical) width else height)
            var position = start
            while (position < end) {
                if (!tone.contains(shade(line, position, isVertical))) {
                    position++
                    continue
                }
                val runStart = position
                while (position < end && tone.contains(shade(line, position, isVertical))) position++
                if (position - runStart !in minLength..maxLength || runStart == start || position == end) continue
                val hasEdges = tone == Tone.BLACK || (
                    hasBorder(line, runStart, -1, start, end, isVertical) &&
                        hasBorder(line, position - 1, 1, start, end, isVertical)
                    )
                if (hasEdges) runs.add(runStart, position)
            }
        }
        runs.finish()
        return runs
    }

    /** White gutters lie between dark frames. */
    private fun hasBorder(line: Int, at: Int, step: Int, start: Int, end: Int, isVertical: Boolean): Boolean {
        for (i in 1..3) {
            val position = at + i * step
            if (position !in start until end) return false
            if (shade(line, position, isVertical) < BORDER) return true
        }
        return false
    }

    /** Follows a possible gutter from end to end, and returns it with its width and score if it is one. */
    private fun trace(shape: Shape, runs: Runs, line: Gutter, tone: Tone, from: Int, to: Int): Gutter? {
        val widths = mutableListOf<Int>()
        for (row in from until to) {
            val run = runs.at(row, line.at(row)) ?: continue
            widths += runs.end[run] - runs.start[run]
        }
        if (widths.size < (to - from) / 4) return null
        val typical = widths.apply { sort() }[widths.size / 2]

        var length = 0
        var clear = 0
        var straight = 0
        var edged = 0
        val isClear = BooleanArray(to - from)
        val rows = IntArray(to - from)
        for (row in from until to) {
            val center = line.at(row)
            val (spanStart, spanEnd) = shape.span(row + 0.5, line.isVertical) ?: continue
            if (center - typical / 2.0 < spanStart || center + typical / 2.0 > spanEnd) continue
            rows[length] = row
            val first = ceil(center - typical / 2.0 + 1).toInt()
            val last = floor(center + typical / 2.0 - 1).toInt()
            var plain = 0
            for (across in first..last) if (tone.contains(shade(row, across, line.isVertical))) plain++
            if (plain * 10 >= (last - first + 1) * 9 && last >= first) {
                isClear[length] = true
                clear++
            }
            val run = runs.at(row, center)
            if (run != null && abs(runs.end[run] - runs.start[run] - typical) <= 3) {
                straight++
                edged++
            } else if (isClear[length] && hasEdge(row, center, typical, tone, line.isVertical, spanStart, spanEnd)) {
                edged++
            }
            length++
        }
        if (length < (to - from) * 3 / 4) return null
        val end = maxOf(1, length / 8)
        val clearAtStart = (0 until end).count { isClear[it] }
        val clearAtEnd = (length - end until length).count { isClear[it] }
        val isGutter = clear >= length * tone.minClear &&
            straight >= length * tone.minStraight &&
            edged >= length * tone.minEdged &&
            clearAtStart * 10 >= end * 4 &&
            clearAtEnd * 10 >= end * 4
        if (!isGutter) return null
        return line.copy(width = typical.toDouble(), score = (clear + edged).toDouble() / length)
    }

    /** Whether at least one side of the gutter is where it should be, as black art often touches black gutters. */
    private fun hasEdge(
        row: Int,
        center: Double,
        gutterWidth: Int,
        tone: Tone,
        isVertical: Boolean,
        spanStart: Double,
        spanEnd: Double,
    ): Boolean {
        val before = floor(center - gutterWidth / 2.0 - 2).toInt()
        val after = ceil(center + gutterWidth / 2.0 + 2).toInt()
        return (before >= spanStart && !tone.contains(shade(row, before, isVertical))) ||
            (after < spanEnd - 1 && !tone.contains(shade(row, after, isVertical)))
    }

    /** What a gutter looks like. Widths are in thousandths of the page's width. */
    private enum class Tone(
        val minCells: Int,
        val minWidth: Int,
        val maxWidth: Int,
        val minClear: Double,
        val minStraight: Double,
        val minEdged: Double,
    ) {
        BLACK(minCells = 4, minWidth = 5, maxWidth = 80, minClear = 0.7, minStraight = 0.2, minEdged = 0.55),
        WHITE(minCells = 2, minWidth = 2, maxWidth = 40, minClear = 0.6, minStraight = 0.5, minEdged = 0.5),
        ;

        fun contains(shade: Int) = if (this == BLACK) shade < 45 else shade > 200
    }

    /** A straight band through a shape: x by row if [isVertical], otherwise y by column. */
    private data class Gutter(
        val isVertical: Boolean,
        val slope: Double,
        val offset: Double,
        val middle: Double,
        val width: Double = 0.0,
        val score: Double = 0.0,
    ) {
        fun at(line: Int) = offset + slope * (line - middle)
    }

    /** Runs grouped by the line they are on. */
    private class Runs(private val from: Int, to: Int) {
        private val first = IntArray(to - from + 1)
        var start = IntArray(1024)
            private set
        var end = IntArray(1024)
            private set
        var line = IntArray(1024)
            private set
        var size = 0
            private set
        private var current = from

        fun startLine(line: Int) {
            current = line
            first[line - from] = size
        }

        fun add(runStart: Int, runEnd: Int) {
            if (size == start.size) {
                start = start.copyOf(size * 2)
                end = end.copyOf(size * 2)
                line = line.copyOf(size * 2)
            }
            start[size] = runStart
            end[size] = runEnd
            line[size] = current
            size++
        }

        fun finish() {
            first[first.lastIndex] = size
        }

        /** The run on a line whose middle is at [center], if any. */
        fun at(row: Int, center: Double): Int? {
            for (i in first[row - from] until first[row - from + 1]) {
                if (abs((start[i] + end[i]) / 2.0 - center) <= 2.0) return i
            }
            return null
        }
    }

    /** Finds the lines that pass through the middle of the most runs, by letting every run vote for each slope. */
    private class Search(
        private val runs: Runs,
        private val low: Int,
        high: Int,
        private val middle: Double,
        private val minSize: Int,
    ) {
        private val votes = IntArray(high - low + 1)

        fun best(): List<Pair<Double, Double>> {
            val coarse = (-COARSE_STEPS..COARSE_STEPS)
                .mapNotNull { vote(it * COARSE_STEP, every = 4, reach = 3) }
                .sortedByDescending { it.votes }
            val distinct = mutableListOf<Vote>()
            for (vote in coarse) {
                if (distinct.none { abs(it.offset - vote.offset) < 12 }) distinct += vote
                if (distinct.size == MAX_CANDIDATES) break
            }
            return distinct.mapNotNull { vote ->
                (-FINE_STEPS..FINE_STEPS)
                    .mapNotNull {
                        val slope = vote.slope + it * COARSE_STEP / FINE_STEPS
                        vote(slope, every = 1, reach = 1, near = vote.offset)
                    }
                    .maxByOrNull { it.votes }
                    ?.let { it.slope to it.offset }
            }
        }

        private fun vote(slope: Double, every: Int, reach: Int, near: Double? = null): Vote? {
            votes.fill(0)
            for (i in 0 until runs.size) {
                val line = runs.line[i]
                if (line % every != 0) continue
                val center = (runs.start[i] + runs.end[i]) / 2.0 - slope * (line - middle)
                val at = floor(center + 0.5).toInt() - low
                if (at in votes.indices) votes[at]++
            }
            var best = 0
            var bestAt = -1
            var sum = 0
            for (i in votes.indices) {
                sum += votes[i]
                if (i > 2 * reach) sum -= votes[i - 2 * reach - 1]
                val at = i - reach
                if (near != null && abs(at + low - near) > 6) continue
                if (sum > best) {
                    best = sum
                    bestAt = at
                }
            }
            if (bestAt < 0) return null
            // The middle of the votes is more exact than the middle of the window
            var weighted = 0.0
            for (i in maxOf(0, bestAt - reach)..minOf(votes.lastIndex, bestAt + reach)) {
                weighted += votes[i] * i.toDouble()
            }
            return Vote(slope, low + weighted / best, best)
        }

        private class Vote(val slope: Double, val offset: Double, val votes: Int)

        private companion object {
            const val COARSE_STEP = 0.01
            const val COARSE_STEPS = 60
            const val FINE_STEPS = 8
            const val MAX_CANDIDATES = 8
        }
    }

    /** A convex polygon. */
    private class Shape(private val xs: DoubleArray, private val ys: DoubleArray) {
        val isEmpty = xs.size < 3
        val left = xs.minOrNull() ?: 0.0
        val right = xs.maxOrNull() ?: 0.0
        val top = ys.minOrNull() ?: 0.0
        val bottom = ys.maxOrNull() ?: 0.0
        val area: Double
            get() = abs(xs.indices.sumOf { i -> xs[i] * ys[(i + 1) % xs.size] - xs[(i + 1) % xs.size] * ys[i] }) / 2

        /** Where the row, or column, at [line] enters and leaves the polygon. */
        fun span(line: Double, isRow: Boolean): Pair<Double, Double>? {
            val along = if (isRow) ys else xs
            val across = if (isRow) xs else ys
            var low = Double.MAX_VALUE
            var high = -Double.MAX_VALUE
            for (i in along.indices) {
                val j = (i + 1) % along.size
                if ((along[i] <= line) == (along[j] <= line)) continue
                val at = across[i] + (across[j] - across[i]) * (line - along[i]) / (along[j] - along[i])
                low = minOf(low, at)
                high = maxOf(high, at)
            }
            return if (low < high) low to high else null
        }

        /** The part on one side of [gutter], moved sideways by [shift]. */
        fun clip(gutter: Gutter, shift: Double, keepBefore: Boolean): Shape {
            fun side(i: Int): Double {
                val along = if (gutter.isVertical) ys[i] else xs[i]
                val across = if (gutter.isVertical) xs[i] else ys[i]
                val distance = across - (gutter.offset + gutter.slope * (along - gutter.middle) + shift)
                return if (keepBefore) -distance else distance
            }
            val newXs = mutableListOf<Double>()
            val newYs = mutableListOf<Double>()
            for (i in xs.indices) {
                val j = (i + 1) % xs.size
                val a = side(i)
                val b = side(j)
                if (a >= 0) {
                    newXs += xs[i]
                    newYs += ys[i]
                }
                if ((a >= 0) != (b >= 0)) {
                    val share = a / (a - b)
                    newXs += xs[i] + (xs[j] - xs[i]) * share
                    newYs += ys[i] + (ys[j] - ys[i]) * share
                }
            }
            return Shape(newXs.toDoubleArray(), newYs.toDoubleArray())
        }

        companion object {
            fun of(left: Double, top: Double, right: Double, bottom: Double) =
                Shape(doubleArrayOf(left, right, right, left), doubleArrayOf(top, top, bottom, bottom))
        }
    }

    private companion object {
        const val BORDER = 150
        const val MAX_DEPTH = 6
    }
}
