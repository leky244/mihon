package eu.kanade.tachiyomi.ui.reader.experience

/** Text recognised in one place, which is worth reading again when [unlistedWords] isn't empty. */
class CheckedText(val blocks: List<TextBlock>, val unlistedWords: List<String>, val wordCount: Int)

/** Looks for mistakes of the text recognition by words that don't exist. */
class TextCheck(private val vocabulary: Vocabulary) {

    /** Words that were read the same twice, mostly names. */
    private val confirmed = mutableSetOf<String>()

    /** Groups the blocks of each bubble. Blocks that aren't in one stay alone. */
    fun group(blocks: List<TextBlock>, bubbles: List<PageRect>): List<CheckedText> {
        val byBubble = blocks.groupBy { block -> bubbles.firstOrNull { isMostlyInside(block.bounds, it) } }
        val alone = byBubble[null].orEmpty().map(::listOf)
        return (byBubble.filterKeys { it != null }.values + alone).map(::check)
    }

    fun check(blocks: List<TextBlock>): CheckedText {
        val words = blocks.sortedBy { it.bounds.top }.flatMap { vocabulary.findWords(it.text) }
        val unlistedWords = words.filterNot { it in confirmed || vocabulary.isListed(it) }
        return CheckedText(blocks, unlistedWords, words.size)
    }

    /** Picks the more believable one of two readings of the same text. */
    fun choose(first: CheckedText, second: CheckedText): CheckedText {
        confirmed += first.unlistedWords.intersect(second.unlistedWords.toSet())
        // A reading that lost words has fewer mistakes too
        val isComplete = second.wordCount * 4 >= first.wordCount * 3
        return if (isComplete && second.unlistedWords.size < first.unlistedWords.size) second else first
    }

    /**
     * Whether [text], which was read twice, is a sound effect or a scribble: it is outside of all bubbles and has
     * neither a real word nor one that was read the same both times, as names are.
     */
    fun isNoise(text: CheckedText, detected: DetectedText): Boolean {
        val bounds = enclose(text.blocks.map { it.bounds })
        val isFreeText = detected.freeText.any { isMostlyInside(bounds, it) } &&
            detected.bubbles.none { isMostlyInside(bounds, it) }
        return isFreeText && text.wordCount > 0 && text.unlistedWords.all { it !in confirmed } &&
            text.unlistedWords.size == text.wordCount
    }

    private fun isMostlyInside(inner: PageRect, outer: PageRect): Boolean {
        return overlapArea(inner, outer) >= MIN_INSIDE * area(inner)
    }

    private companion object {
        const val MIN_INSIDE = 0.7
    }
}
