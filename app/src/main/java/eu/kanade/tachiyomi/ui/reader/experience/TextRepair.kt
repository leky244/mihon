package eu.kanade.tachiyomi.ui.reader.experience

import java.util.Locale
import kotlin.math.ln

/** Undoes the usual mistakes of text recognition: letters taken for similar ones and lost or added spaces. */
class TextRepair(private val vocabulary: Vocabulary) {

    fun repair(text: String): String {
        val joined = SPACED_LETTERS.replace(text) { match ->
            val letters = match.value.replace(" ", "")
            splitWords(letters, MAX_RANK_SPACED)?.joinToString(" ") ?: letters
        }
        val isMixedCase = joined.count { it.isLowerCase() } > joined.count { it.isUpperCase() }
        return TOKEN.replace(joined) { match ->
            // Capital letters say something only when not everything is lettered in them
            val isName = isMixedCase && match.value.first().isUpperCase() && match.range.first > 0
            repairWord(match.value, isName)
        }
    }

    private fun repairWord(written: String, isName: Boolean): String {
        val word = written.lowercase(Locale.ROOT)
        FIXES[word]?.let { return withCaseOf(written, it) }
        if (word.any { it.isDigit() }) return withoutDigits(word)?.let { withCaseOf(written, it) } ?: written
        if (isName || word.length < MIN_REPAIRED || vocabulary.isListed(word)) return written

        similarWord(word)?.let { return withCaseOf(written, it) }
        if (word.first() == 'i' && word.drop(1) in AFTER_I) return "I " + written.drop(1)
        if (word.length < MIN_SPLIT || '\'' in word) return written
        return splitWords(written, MAX_RANK_SPLIT)?.joinToString(" ") ?: written
    }

    /** "TH1S" and "D0ING", but not "20TH", "5PM" or "B12". */
    private fun withoutDigits(word: String): String? {
        val letters = word.count { it.isLetter() }
        if (letters < 2 || letters <= word.length - letters || QUANTITY.matches(word)) return null
        val candidates = word.fold(listOf("")) { beginnings, char ->
            val options = DIGITS[char] ?: char.toString()
            beginnings.flatMap { beginning -> options.map { beginning + it } }
        }
        return candidates.filter { it.all { char -> !char.isDigit() } }.mostCommon(Vocabulary.DEFAULT_COMMON_CUTOFF)
    }

    private fun similarWord(word: String): String? {
        val replaced = word.indices.flatMap { index ->
            SIMILAR[word[index]].orEmpty().map { word.replaceRange(index, index + 1, it.toString()) }
        }
        val merged = listOf("rn" to "m", "vv" to "w", "ii" to "u").map { (from, to) -> word.replaceFirst(from, to) }
        return (replaced + merged).filter { it != word }.mostCommon(MAX_RANK_SIMILAR)
    }

    private fun List<String>.mostCommon(maxRank: Int): String? {
        return filter { it.length > 1 && vocabulary.rank(it) < maxRank }.minByOrNull { vocabulary.rank(it) }
    }

    /** The most likely words that [letters] are made of, or null if they aren't made of common words only. */
    private fun splitWords(letters: String, maxRank: Int): List<String>? {
        val text = letters.lowercase(Locale.ROOT)
        val costs = DoubleArray(text.length + 1) { if (it == 0) 0.0 else Double.POSITIVE_INFINITY }
        val starts = IntArray(text.length + 1)
        for (end in 1..text.length) {
            for (start in maxOf(0, end - MAX_WORD_LENGTH)..<end) {
                val cost = costs[start] + cost(text.substring(start, end), maxRank)
                if (cost < costs[end]) {
                    costs[end] = cost
                    starts[end] = start
                }
            }
        }
        if (costs.last().isInfinite()) return null
        return generateSequence(text.length) { end -> starts[end].takeIf { it > 0 } }
            .map { end -> letters.substring(starts[end], end) }
            .toList()
            .asReversed()
    }

    private fun cost(word: String, maxRank: Int): Double {
        val rank = vocabulary.rank(word)
        val isWord = when (word.length) {
            1 -> maxRank == MAX_RANK_SPACED && word in "ai"
            2 -> word in SHORT_WORDS
            else -> rank < maxRank
        }
        return if (isWord) WORD_COST + ln(rank + 2.0) else Double.POSITIVE_INFINITY
    }

    private fun withCaseOf(written: String, word: String): String = when {
        written.count { it.isUpperCase() } > 1 || (written.length < 3 && written.first().isUpperCase()) ->
            word.uppercase(Locale.ROOT)
        written.first().isUpperCase() -> word.replaceFirstChar { it.uppercase(Locale.ROOT) }
        else -> word
    }

    private companion object {
        const val MIN_REPAIRED = 4
        const val MIN_SPLIT = 7
        const val MAX_WORD_LENGTH = 16
        const val MAX_RANK_SPACED = 20_000
        const val MAX_RANK_SPLIT = 1500
        const val MAX_RANK_SIMILAR = 2500

        /** Prefers few long words over many short ones. */
        const val WORD_COST = 3.0

        val SPACED_LETTERS = Regex("""(?<![\p{L}\p{N}'])\p{L}(?: \p{L}){3,}(?![\p{L}\p{N}'])""")
        val TOKEN = Regex("""[\p{L}\p{N}]+(?:['’][\p{L}\p{N}]+)*""")
        val QUANTITY = Regex("""\d+(?:st|nd|rd|th|am|pm|kg|km|cm|mm|ft|x|m|k)""")

        val DIGITS = mapOf('0' to "o", '1' to "il", '3' to "e", '4' to "a", '5' to "s", '6' to "g", '8' to "b")

        /** Capital letters that look alike, as most manga is lettered in them. */
        val SIMILAR = mapOf(
            'b' to "hr", 'c' to "geo", 'd' to "o", 'e' to "cf", 'f' to "ep", 'g' to "c", 'h' to "nmb", 'i' to "ltj",
            'j' to "i", 'l' to "it", 'm' to "nh", 'n' to "hm", 'o' to "dqcu", 'p' to "rf", 'q' to "o", 'r' to "p",
            't' to "ily", 'u' to "vo", 'v' to "yu", 'w' to "v", 'y' to "vt",
        )

        val SHORT_WORDS = setOf(
            "ah", "am", "an", "as", "at", "be", "by", "do", "go", "he", "hi", "if", "in", "is", "it", "me", "my", "no",
            "of", "oh", "on", "or", "so", "to", "up", "us", "we",
        )
        val AFTER_I = setOf(
            "am", "can", "can't", "could", "did", "didn't", "don't", "feel", "guess", "had", "hate", "have", "just",
            "knew", "know", "love", "mean", "must", "need", "never", "said", "saw", "see", "should", "still", "think",
            "want", "was", "will", "wish", "won't", "would",
        )

        /** Short words, which would match too much by similarity, and words that lost their apostrophe. */
        val FIXES = mapOf(
            "lt" to "it", "lt's" to "it's", "lts" to "its", "ls" to "is", "ln" to "in", "lf" to "if", "l'm" to "i'm",
            "l'll" to "i'll", "l've" to "i've", "l'd" to "i'd", "tbe" to "the", "tne" to "the", "tho" to "though",
            "vou" to "you", "yov" to "you", "vour" to "your", "yoi" to "you", "ihe" to "the", "idon't" to "i don't",
            "ils" to "it's",
            "aint" to "ain't", "arent" to "aren't", "cant" to "can't", "couldnt" to "couldn't", "didnt" to "didn't",
            "doesnt" to "doesn't", "dont" to "don't", "hadnt" to "hadn't", "hasnt" to "hasn't",
            "havent" to "haven't", "heres" to "here's", "hes" to "he's", "im" to "i'm", "isnt" to "isn't",
            "itll" to "it'll", "ive" to "i've", "shes" to "she's", "shouldnt" to "shouldn't", "thats" to "that's",
            "theres" to "there's", "theyll" to "they'll", "theyre" to "they're", "theyve" to "they've",
            "wasnt" to "wasn't", "werent" to "weren't", "weve" to "we've", "whats" to "what's", "wheres" to "where's",
            "whos" to "who's", "wont" to "won't", "wouldnt" to "wouldn't", "youd" to "you'd", "youll" to "you'll",
            "youre" to "you're", "youve" to "you've",
        )
    }
}
