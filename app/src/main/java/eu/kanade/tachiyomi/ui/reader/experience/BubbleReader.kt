package eu.kanade.tachiyomi.ui.reader.experience

import java.util.Locale
import kotlin.math.abs

/**
 * Puts recognised text, which often comes as single lines or parts of them in no useful order, back together into
 * speech bubbles.
 *
 * Distances are measured in text heights, so that the page resolution does not matter.
 */
object BubbleReader {

    /** Largest gap between the lines of a bubble. Separate bubbles have their padding and outlines in between. */
    private const val MAX_LINE_GAP = 1.0

    /** Largest gap between lines that are not aligned or are in different panels, so are less likely to belong. */
    private const val MAX_DOUBTFUL_GAP = 0.5

    /** How much wider than the tightest gap of a bubble its other gaps may be. */
    private const val MAX_GAP_VARIATION = 0.4

    /** Largest gap between two parts of one line. */
    private const val MAX_WORD_GAP = 0.7

    /** Lettering in one bubble varies less in height than this, sound effects are usually larger. */
    private const val MAX_HEIGHT_RATIO = 1.8

    /** Largest gap between lines that were seen in the same bubble. */
    private const val MAX_GAP_IN_BALLOON = 2.0

    /** Usual space between lines, to work out the text height of a block with several lines. */
    private const val TYPICAL_LINE_GAP = 0.25

    /** Bubbles whose tops or centres are closer than this are read sideways instead of top to bottom. */
    private const val SAME_LEVEL_DISTANCE = 2.0

    /**
     * For each of [panels], its speech bubbles in reading order, with their text cleaned.
     *
     * @param balloons where bubbles were seen, as far as it is known.
     */
    fun read(
        blocks: List<TextBlock>,
        panels: List<PageRect>,
        rightToLeft: Boolean,
        balloons: List<PageRect> = emptyList(),
    ): List<List<SpeechBubble>> {
        if (panels.isEmpty()) return emptyList()

        val bubbles = findBubbles(blocks, panels, balloons).groupBy { bubble -> findPanel(bubble.bounds, panels) }
        return panels.indices.map { index ->
            sortForReading(bubbles[index].orEmpty(), rightToLeft).mapNotNull { bubble ->
                SpeechText.clean(bubble.text)?.let { SpeechBubble(it, bubble.bounds) }
            }
        }
    }

    private class Line(val text: String, val bounds: PageRect, val block: TextBlock) {
        val isPunctuation = text.none { it.isLetterOrDigit() }
    }

    /** One line, or the parts of it that were recognised separately. */
    private class Row(val lines: List<Line>, panels: List<PageRect>, balloons: List<PageRect>) {
        val bounds = enclose(lines.map { it.bounds })
        val textHeight = lines.maxOf { it.bounds.height }.coerceAtLeast(1)
        val isPunctuation = lines.all { it.isPunctuation }

        /** The panel it is in, or null if it reaches over the edge. */
        val panel = panels.firstOrNull { overlapArea(it, bounds) >= area(bounds) * 0.9 }

        /** The smallest one around most of it, or null if none was seen there. */
        val balloon = balloons.filter { overlapArea(it, bounds) >= area(bounds) * 0.7 }.minByOrNull(::area)
    }

    private class Bubble(val rows: List<Row>, val tightestGap: Double = Double.POSITIVE_INFINITY) {
        val bounds = enclose(rows.map { it.bounds })
        val textHeight = rows.map { it.textHeight }.average()
        val balloons = rows.mapNotNullTo(mutableSetOf()) { it.balloon }
        val text get() = joinLines(rows.flatMap { it.lines })
    }

    private class RowLink(val first: Row, val second: Row, val gap: Double)

    private fun findBubbles(
        blocks: List<TextBlock>,
        panels: List<PageRect>,
        balloons: List<PageRect>,
    ): List<Bubble> {
        val lines = blocks
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }, { it.text }))
            .flatMap(::splitLines)
        val rows = connect(lines.map { Row(listOf(it), panels, balloons) }, ::continuesLine)
            .map { parts -> Row(parts.flatMap { it.lines }, panels, balloons) }
        val bubbles = connect(rows, ::shareBlock).mapTo(mutableListOf()) { Bubble(it) }

        // The closest lines are joined first, so that a bubble knows its spacing before anything further away is tried.
        for (link in findRowLinks(rows).sortedBy { it.gap }) {
            val first = bubbles.first { link.first in it.rows }
            val second = bubbles.first { link.second in it.rows }
            val tightestGap = minOf(first.tightestGap, second.tightestGap)
            if (first === second || (first.balloons + second.balloons).size > 1) continue
            if (!isInOneBalloon(link.first, link.second) && link.gap > tightestGap + MAX_GAP_VARIATION) continue

            bubbles -= setOf(first, second)
            bubbles += Bubble(first.rows + second.rows, minOf(tightestGap, link.gap))
        }
        return bubbles
    }

    private fun splitLines(block: TextBlock): List<Line> {
        val texts = block.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) return emptyList()

        val textHeight = block.bounds.height / (texts.size + (texts.size - 1) * TYPICAL_LINE_GAP)
        return texts.indices
            .filterNot { SpeechText.isNoise(texts, it) }
            .map { index ->
                val top = block.bounds.top + index * textHeight * (1 + TYPICAL_LINE_GAP)
                val bounds = block.bounds.copy(top = top.toInt(), bottom = (top + textHeight).toInt())
                Line(texts[index], bounds, block)
            }
    }

    /** Groups [items] so that those linked directly or through others end up together. */
    private fun <T> connect(items: List<T>, isLinked: (T, T) -> Boolean): List<List<T>> {
        val groups = mutableListOf<List<T>>()
        for (item in items) {
            val linked = groups.filter { group -> group.any { isLinked(it, item) } }
            groups -= linked.toSet()
            groups.add(linked.flatten() + item)
        }
        return groups
    }

    private fun continuesLine(first: Row, second: Row): Boolean {
        if (isInOtherBalloon(first, second)) return false
        if (!isSameLine(first.bounds, second.bounds) || !hasSimilarHeight(first, second)) return false
        val maxGap = if (isGutterBetween(first, second)) MAX_DOUBTFUL_GAP else MAX_WORD_GAP
        return horizontalGap(first.bounds, second.bounds) <= maxGap * commonTextHeight(first, second)
    }

    private fun shareBlock(first: Row, second: Row): Boolean {
        return first.balloon == second.balloon &&
            first.lines.any { line -> second.lines.any { it.block === line.block } }
    }

    private fun findRowLinks(rows: List<Row>): List<RowLink> {
        return rows.flatMapIndexed { index, first ->
            rows.drop(index + 1).mapNotNull { second -> findRowLink(first, second) }
        }
    }

    /** Links two rows if one can be the next line of the other. */
    private fun findRowLink(first: Row, second: Row): RowLink? {
        if (isInOtherBalloon(first, second)) return null
        if (!isSameColumn(first.bounds, second.bounds) || !hasSimilarHeight(first, second)) return null

        val textHeight = commonTextHeight(first, second)
        val centreDistance = abs(centreX(first.bounds) - centreX(second.bounds))
        val leftDistance = abs(first.bounds.left - second.bounds.left)
        val isAligned = centreDistance <= textHeight || leftDistance * 2 <= textHeight
        val maxGap = when {
            isInOneBalloon(first, second) -> MAX_GAP_IN_BALLOON
            isAligned && !isGutterBetween(first, second) -> MAX_LINE_GAP
            else -> MAX_DOUBTFUL_GAP
        }

        // Boxes of lines that are tilted or close together overlap.
        val gap = verticalGap(first.bounds, second.bounds).coerceAtLeast(0) / textHeight
        return if (gap <= maxGap) RowLink(first, second, gap) else null
    }

    private fun isInOneBalloon(first: Row, second: Row): Boolean {
        return first.balloon != null && first.balloon == second.balloon
    }

    private fun isInOtherBalloon(first: Row, second: Row): Boolean {
        return first.balloon != null && second.balloon != null && first.balloon != second.balloon
    }

    private fun isGutterBetween(first: Row, second: Row): Boolean {
        return first.panel != null && second.panel != null && first.panel != second.panel
    }

    /** The box around "..." says nothing about the size of the lettering. */
    private fun hasSimilarHeight(first: Row, second: Row): Boolean {
        if (first.isPunctuation || second.isPunctuation) return true
        val larger = maxOf(first.textHeight, second.textHeight)
        return larger <= MAX_HEIGHT_RATIO * minOf(first.textHeight, second.textHeight)
    }

    private fun commonTextHeight(first: Row, second: Row): Double {
        return if (first.isPunctuation || second.isPunctuation) {
            maxOf(first.textHeight, second.textHeight).toDouble()
        } else {
            (first.textHeight + second.textHeight) / 2.0
        }
    }

    /** The text of a bubble with one printed line per line. English reads left to right in any manga. */
    private fun joinLines(lines: List<Line>): String {
        val rows = mutableListOf<MutableList<Line>>()
        for (line in lines.sortedBy { centreY(it.bounds) }) {
            val row = rows.lastOrNull()?.takeIf { row -> row.any { isSameLine(it.bounds, line.bounds) } }
            if (row != null) row += line else rows += mutableListOf(line)
        }
        return rows.joinToString("\n") { row ->
            row.sortedBy { centreX(it.bounds) }.joinToString(" ") { it.text }
        }
    }

    /** The panel with most of the bubble, the smallest one if several hold all of it, or else the nearest one. */
    private fun findPanel(bubble: PageRect, panels: List<PageRect>): Int {
        return panels.indices.maxWith(
            compareBy<Int> { overlapArea(panels[it], bubble) }
                .thenByDescending { squaredDistance(panels[it], bubble) }
                .thenByDescending { area(panels[it]) },
        )
    }

    /**
     * Picks one bubble after the other. "Above, unless at about the same height" is not transitive, so it cannot be
     * used to sort them.
     */
    private fun sortForReading(bubbles: List<Bubble>, rightToLeft: Boolean): List<Bubble> {
        val remaining = bubbles.sortedBy { it.bounds.top }.toMutableList()
        return List(bubbles.size) {
            val topmost = remaining.first()
            val level = remaining.filter { it === topmost || isSameLevel(it, topmost) }
            val outermost = level.maxBy { if (rightToLeft) centreX(it.bounds) else -centreX(it.bounds) }
            val next = level.first { it === outermost || isSameColumn(it.bounds, outermost.bounds) }
            remaining -= next
            next
        }
    }

    private fun isSameLevel(first: Bubble, second: Bubble): Boolean {
        if (isSameColumn(first.bounds, second.bounds)) return false
        val topDistance = abs(first.bounds.top - second.bounds.top)
        val centreDistance = abs(centreY(first.bounds) - centreY(second.bounds))
        val textHeight = minOf(first.textHeight, second.textHeight)
        return minOf(topDistance.toDouble(), centreDistance) <= SAME_LEVEL_DISTANCE * textHeight
    }

    private fun isSameLine(first: PageRect, second: PageRect): Boolean {
        val overlap = -verticalGap(first, second)
        if (overlap * 2 < minOf(first.height, second.height)) return false
        // The boxes of tilted lines also overlap, but those are above each other.
        val centreDistance = abs(centreY(first) - centreY(second))
        return !isSameColumn(first, second) || centreDistance * 4 <= maxOf(first.height, second.height)
    }

    private fun isSameColumn(first: PageRect, second: PageRect): Boolean {
        return -horizontalGap(first, second) * 2 >= minOf(first.width, second.width)
    }

    /** Negative if they overlap. */
    private fun horizontalGap(first: PageRect, second: PageRect): Int {
        return maxOf(first.left, second.left) - minOf(first.right, second.right)
    }

    /** Negative if they overlap. */
    private fun verticalGap(first: PageRect, second: PageRect): Int {
        return maxOf(first.top, second.top) - minOf(first.bottom, second.bottom)
    }

    private fun centreX(rect: PageRect): Double = (rect.left + rect.right) / 2.0

    private fun centreY(rect: PageRect): Double = (rect.top + rect.bottom) / 2.0

    private fun squaredDistance(first: PageRect, second: PageRect): Long {
        val x = horizontalGap(first, second).coerceAtLeast(0).toLong()
        val y = verticalGap(first, second).coerceAtLeast(0).toLong()
        return x * x + y * y
    }
}

/** Makes manga lettering readable for a text-to-speech engine, which expects ordinary sentences. */
private object SpeechText {

    private val WATERMARKS = listOf(
        Regex("""https?:|\bwww\.|\w\.(?:com|net|org|io|gg|xyz|info)\b|\w\.\w{2,4}/""", RegexOption.IGNORE_CASE),
        Regex("""\bscanlat|\w{2,}scans\b|^@\w+$|\bour discord\b""", RegexOption.IGNORE_CASE),
        Regex(
            """^(?:translat(?:or|ion)|typesett(?:er|ing)|proofread(?:er|ing)|redraw(?:er|ing)|clean(?:er|ing))\s*:""",
            RegexOption.IGNORE_CASE,
        ),
    )

    /** Only a watermark when next to one, as in "Read the latest chapters at". */
    private val WATERMARK_INTRO = Regex(
        """\b(?:read|visit|join|support|follow|latest|chapters?|official)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Hatching and outlines taken for letters. */
    private val STROKES = Regex("""[Il1|/\\]{4,}""")
    private val PAUSE_OR_TONE = Regex("""[!?…]|\.\.""")

    private val LINE_END_HYPHEN = Regex("""(\p{L}+)-[ \t]*\n(?=(\p{L}+))""")
    private val HYPHENATED_BEGINNINGS = setOf("self", "well", "half")
    private val HONORIFICS = setOf("san", "kun", "chan", "sama", "senpai", "sensei", "dono")

    private val DOTS = Regex("""\.(?:[ \t]*\.)+""")
    private val TONE_MARKS = Regex("""[!?]{2,}""")
    private val WHITESPACE = Regex("""\s+""")
    private val SYMBOLS = Regex("""[^\p{L}\p{M}\p{N}\s.,!?'"():;%&#/+\$\-—]""")
    private val LEADING_PUNCTUATION = Regex("""^[^\p{L}\p{N}"'(#\$]+""")
    private val DASH = Regex("""\s*(?:-{2,}|[—–]|-(?=\s|$))\s*""")
    private val SPACE_BEFORE_PUNCTUATION = Regex("""\s+(?=[.,!?])""")
    private val MISSING_SPACE = Regex("""(?<=[,!?]|\.{3}|\p{L}{2}\.)(?=\p{L})""")

    /** Everything of two letters that is said on its own, and the longer ones without a vowel. */
    private val SHORT_WORD = Regex(
        """\b(ah|am|aw|ay|do|eh|er|go|ha|he|hi|ho|if|in|is|it|me|my|no|of|oh|oi|ok|on|ow|oy|so|uh|um|up|us|we|yo|""" +
            """dr|mr|hm|mm|hmm|mmm|nn|pf|psh|shh|sh|tch|tsk|pff|tv)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "W-W-WHAT" and "W... WHAT", but not "I-I'M", "T-SHIRT" or "RE-READ". */
    private val STUTTER = Regex(
        """(?<![\p{L}'\-])(?!(?:[ia]|re|co)\b)(?:(\p{L}{2}(?=-)|\p{L})(?:-|\.{3})\s?)+(?=\1\p{L})""",
        RegexOption.IGNORE_CASE,
    )

    private val BAR_AS_I = Regex("""(?<!\S)\|(?='|\s+\p{L})|(?<!\w)1(?=')""")
    private val LOWERCASE_L_AS_I = Regex("""(?<!\p{Ll})l(?!\p{Ll})""")

    /** "I" with its short forms, and letters used as a name as in "S-RANK" or "PLAN B", but not "O'CLOCK" or "A.M." */
    private val CAPITAL_LETTER = Regex("""\bi\b|(?<![\p{L}'.\-])(?:[b-z](?!\.?[\p{L}'])|a(?=-\p{L}))""")
    private val ACRONYM = Regex("""\b(?:id|tv|hp|mp|ceo|cia|dna|fbi|npc|rpg|ufo|usa|vip)\b""")
    private val TITLE = Regex("""\b(?:mr|mrs|ms|dr)\b(?=\.)""")

    /** An ellipsis is only a pause in the sentence. */
    private val SENTENCE_START = Regex("""(?:^|(?:(?<!\.)\.|[!?])["')]*\s)["'(]*\p{L}""")

    private val PAGE_NUMBER = Regex("""(?:page|pg)\W*\d[\d\W]*""", RegexOption.IGNORE_CASE)

    /** "100?!" or the countdown "3... 2... 1...", unlike a page number. */
    private val SPOKEN_NUMBER = Regex("""\d{2}[!?]|\d\.{3}""")

    /** Whether the line at [index] of a text block is not dialogue. */
    fun isNoise(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        return isWatermark(line) ||
            STROKES.matches(line) ||
            (line.none { it.isLetterOrDigit() } && !PAUSE_OR_TONE.containsMatchIn(line)) ||
            (lines.size == 1 && line.length == 1 && isStrayLetter(line)) ||
            (WATERMARK_INTRO.containsMatchIn(line) && isNextToWatermark(lines, index))
    }

    private fun isWatermark(line: String): Boolean = WATERMARKS.any { it.containsMatchIn(line) }

    private fun isNextToWatermark(lines: List<String>, index: Int): Boolean {
        return listOfNotNull(lines.getOrNull(index - 1), lines.getOrNull(index + 1)).any(::isWatermark)
    }

    private fun isStrayLetter(text: String): Boolean = text.any { it.isLetter() } && text.none { it in "IAia" }

    /** The text of a bubble as a sentence, or null if there is nothing to say. Expects one printed line per line. */
    fun clean(text: String): String? {
        val sentence = text
            .replace('’', '\'').replace('‘', '\'').replace('`', '\'')
            .replace('“', '"').replace('”', '"')
            .replace("…", "...")
            .replace(DOTS, "...")
            .let(::joinHyphenated)
            .replace(WHITESPACE, " ")
            .let { if (isAllCaps(it)) toLowercase(it) else it }
            .replace(SYMBOLS, " ")
            .replace(DASH, "— ")
            .replace(STUTTER, "")
            .replace(SPACE_BEFORE_PUNCTUATION, "")
            .replace(TONE_MARKS) { marks -> marks.value.toSet().sortedDescending().joinToString("") }
            .replace(MISSING_SPACE, " ")
            .replace(WHITESPACE, " ")
            .replace(LEADING_PUNCTUATION, "")
            .trim()
            .replace(SENTENCE_START) { it.value.uppercase(Locale.ROOT) }
        return sentence.takeIf(::isSpoken)
    }

    /** Joins words split across lines, but keeps the hyphen of "NARUTO-KUN", "S-RANK" and "WH-WHAT". */
    private fun joinHyphenated(text: String): String = text.replace(LINE_END_HYPHEN) { match ->
        val (beginning, rest) = match.destructured
        val keepsHyphen = beginning.length == 1 ||
            rest.startsWith(beginning, ignoreCase = true) ||
            beginning.lowercase(Locale.ROOT) in HYPHENATED_BEGINNINGS ||
            rest.lowercase(Locale.ROOT) in HONORIFICS
        if (keepsHyphen) "$beginning-" else beginning
    }

    private fun isAllCaps(text: String): Boolean = text.count { it.isUpperCase() } > text.count { it.isLowerCase() }

    private fun toLowercase(text: String): String {
        return text
            .replace(BAR_AS_I, "I")
            .replace(LOWERCASE_L_AS_I, "I")
            .lowercase(Locale.ROOT)
            .replace(CAPITAL_LETTER) { it.value.uppercase(Locale.ROOT) }
            .replace(ACRONYM) { it.value.uppercase(Locale.ROOT) }
            .replace(TITLE) { title -> title.value.replaceFirstChar { it.uppercase(Locale.ROOT) } }
    }

    private fun isSpoken(text: String): Boolean = when (text.count { it.isLetter() }) {
        0 -> SPOKEN_NUMBER.containsMatchIn(text)
        1 -> !isStrayLetter(text) && text.any { it in "Ii" }
        // Text recognition finds pairs of letters all over the art
        2 -> SHORT_WORD.containsMatchIn(text)
        3 -> text.any { it.lowercaseChar() in "aeiouy" } || SHORT_WORD.containsMatchIn(text)
        else -> !PAGE_NUMBER.matches(text)
    }
}
