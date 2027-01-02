package eu.kanade.tachiyomi.ui.reader.experience

enum class Gender { MALE, FEMALE, UNKNOWN }

enum class Age { CHILD, YOUNG, ADULT, OLD }

/**
 * Someone who speaks in the story.
 *
 * @property looks what tells them apart, in a few words.
 * @property formerName the description they went by before their name came up.
 */
data class Character(
    val name: String,
    val gender: Gender,
    val age: Age,
    val looks: String,
    val formerName: String? = null,
)

/** Something said on a page and who says it. */
data class DirectedLine(val text: String, val speaker: String, val bounds: PageRect?)

/** What a vision model made of a page: its panels in reading order and who says what. */
class PageDirection(
    val panels: List<PageRect>,
    val lines: List<DirectedLine>,
    val characters: List<Character>,
)

/** Asks a vision model to read a page the way a director would, and fits its answer to what was found on the device. */
object Director {

    const val NARRATOR = "Narrator"

    /** Boxes come as [ymin, xmin, ymax, xmax] on this scale, whatever the size of the image. */
    private const val BOX_SCALE = 1000f

    /** A bubble and a line with this much in common are the same. */
    private const val SAME_TEXT = 0.5

    /** What being in the right place adds to that, for lines with the same words or with none. */
    private const val SAME_PLACE = 0.3

    private val TASK = """
        Reply with JSON only, in this shape:
        {"panels":[{"box_2d":[ymin,xmin,ymax,xmax]}],
        "lines":[{"box_2d":[ymin,xmin,ymax,xmax],"text":"...","speaker":"..."}],
        "characters":[{"name":"...","was":"...","gender":"male|female|unknown","age":"child|young|adult|old","looks":"..."}]}

        panels: every panel of the page in the order it is read, each with the box around its whole frame. A picture that takes the whole page is one panel.
        lines: everything that is said, thought or narrated, in the order it is read: the text of each speech bubble, thought bubble and narration box exactly as printed, with the box around its lettering. Leave out sound effects, signs and page numbers.
        speaker: who says the line. Use the character's real name from the story when you know it, otherwise a short description such as "Waiter" or "Girl with glasses". Keep to one name for one person. Use "$NARRATOR" for narration boxes.
        characters: everyone who speaks on this page, named as in speaker, with what they look like in a few words. Set "was" only when someone from the list of characters met so far now has a real name: the name they had in that list.
        Every box_2d is normalised to 0-1000.
    """.trimIndent()

    fun prompt(title: String, rightToLeft: Boolean, known: List<Character>): String = buildString {
        val direction = if (rightToLeft) "right to left" else "left to right"
        append("This image is one page of the manga \"$title\", which is read from $direction.\n\n")
        append(TASK)
        if (known.isNotEmpty()) {
            append("\n\nCharacters met so far. When one of them speaks, use exactly this name:\n")
            for (character in known) {
                val gender = character.gender.name.lowercase()
                val age = character.age.name.lowercase()
                append("- ${character.name}: $gender, $age, ${character.looks}\n")
            }
        }
    }

    /** Where a box of the model is on a page of [width] by [height], or null if it isn't a box. */
    fun toRect(box: List<Float>, width: Int, height: Int): PageRect? {
        if (box.size != 4) return null
        fun across(value: Float) = (value / BOX_SCALE * width).toInt().coerceIn(0, width)
        fun down(value: Float) = (value / BOX_SCALE * height).toInt().coerceIn(0, height)
        val rect = PageRect(left = across(box[1]), top = down(box[0]), right = across(box[3]), bottom = down(box[2]))
        return rect.takeIf { it.width > 0 && it.height > 0 }
    }

    /**
     * Puts [panels], sorted as the device would read them, in the order the model read its own [directed] panels.
     * A panel the model didn't see stays behind the one before it.
     */
    fun order(panels: List<PageRect>, directed: List<PageRect>): List<PageRect> {
        var place = -1.0
        val places = panels.map { panel ->
            val match = directed.indices.maxByOrNull { overlapArea(directed[it], panel) }
                ?.takeIf { overlapArea(directed[it], panel) * 2 >= minOf(area(directed[it]), area(panel)) }
            place = match?.toDouble() ?: (place + 1.0 / (panels.size + 1))
            place
        }
        return panels.indices.sortedBy { places[it] }.map { panels[it] }
    }

    /** Names the speaker of each bubble that is one of the model's [lines]. */
    fun attribute(bubblesByPanel: List<List<SpeechBubble>>, lines: List<DirectedLine>): List<List<SpeechBubble>> {
        val bubbles = bubblesByPanel.flatten()
        val matches = bubbles.indices
            .flatMap { bubble ->
                lines.indices.map { line -> Match(bubble, line, likeness(bubbles[bubble], lines[line])) }
            }
            .filter { it.likeness >= SAME_TEXT }
            .sortedByDescending { it.likeness }

        val lineOfBubble = HashMap<Int, Int>()
        for (match in matches) {
            val isFree = match.bubble !in lineOfBubble && match.line !in lineOfBubble.values
            if (isFree) lineOfBubble[match.bubble] = match.line
        }
        // A bubble read in two parts on the device is one line to the model
        for (match in matches) lineOfBubble.putIfAbsent(match.bubble, match.line)

        var index = 0
        return bubblesByPanel.map { panel ->
            panel.map { bubble -> bubble.copy(speaker = lineOfBubble[index++]?.let { lines[it].speaker }) }
        }
    }

    private fun likeness(bubble: SpeechBubble, line: DirectedLine): Double {
        val centreX = (bubble.bounds.left + bubble.bounds.right) / 2
        val centreY = (bubble.bounds.top + bubble.bounds.bottom) / 2
        val inPlace = line.bounds != null &&
            centreX in line.bounds.left..<line.bounds.right &&
            centreY in line.bounds.top..<line.bounds.bottom
        val bubbleWords = words(bubble.text)
        val lineWords = words(line.text)
        if (bubbleWords.isEmpty() || lineWords.isEmpty()) {
            // Only marks, such as "!?", which are worth nothing apart from where they are
            return if (inPlace && bubbleWords.isEmpty() && lineWords.isEmpty()) SAME_TEXT else 0.0
        }
        val left = lineWords.toMutableList()
        val common = bubbleWords.count { left.remove(it) }
        return 2.0 * common / (bubbleWords.size + lineWords.size) + if (inPlace) SAME_PLACE else 0.0
    }

    private fun words(text: String): List<String> {
        return text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    }

    private class Match(val bubble: Int, val line: Int, val likeness: Double)
}
