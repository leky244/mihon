package eu.kanade.tachiyomi.ui.reader.experience

import tachiyomi.core.common.preference.PreferenceStore
import java.util.Locale

/**
 * A word worth explaining.
 *
 * @property surface the word as written in the text.
 * @property lemma lowercase base form, to be used for lookup and for marking as known.
 * @property rank position of the lemma in the frequency list, 0 being the most common word.
 */
data class HardWord(val surface: String, val lemma: String, val rank: Int)

/** Storage of the words the user already knows. Words are lowercase base forms. */
interface KnownWordsStore {
    fun getAll(): Set<String>
    fun add(word: String)
    fun remove(word: String)
}

class PreferenceKnownWordsStore(preferenceStore: PreferenceStore) : KnownWordsStore {
    private val preference = preferenceStore.getStringSet("experience_known_words", emptySet())

    override fun getAll(): Set<String> = preference.get()

    @Synchronized
    override fun add(word: String) = preference.set(preference.get() + word)

    @Synchronized
    override fun remove(word: String) = preference.set(preference.get() - word)
}

/**
 * Picks the hard words out of English text.
 *
 * A word is hard when it is in the frequency list, but neither it nor its base form is among the [commonCutoff]
 * most frequent words. Words missing from the list are ignored, as in manga they are mostly names, sound
 * effects and OCR mistakes. Well known names that are in the list can still be picked, mainly in all caps text.
 *
 * @param frequencyList lines of assets/experience/common_words.txt: most frequent first, '#' lines are comments.
 *   Reading and indexing it takes a moment, so create this class off the main thread.
 */
class Vocabulary(
    frequencyList: Sequence<String>,
    private val knownWords: KnownWordsStore,
    private val commonCutoff: Int = DEFAULT_COMMON_CUTOFF,
) {

    private val ranks: Map<String, Int> = HashMap<String, Int>(1 shl 17).also { map ->
        frequencyList
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .forEachIndexed { index, word -> map.putIfAbsent(word, index) }
    }

    /** Returns the hard, not yet known words of [text] in order of appearance, one entry per lemma. */
    fun findHardWords(text: String): List<HardWord> {
        val normalized = text
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace(LINE_BREAK_HYPHEN, "-")
        // Capital letters only hint at names when the text is not lettered in all caps.
        val isMixedCase = normalized.count { it.isLowerCase() } > normalized.count { it.isUpperCase() }

        val tokens = TOKEN.findAll(normalized).toList()
        val names = tokens.flatMapTo(mutableSetOf()) { namesBeforeHonorific(it.value) }
        val known = knownWords.getAll()
        val result = LinkedHashMap<String, HardWord>()

        for (match in tokens) {
            val token = match.value
            // Whatever follows "Mr." or similar is a name.
            if (TITLE.containsMatchIn(normalized.substring(maxOf(0, match.range.first - 6), match.range.first))) {
                continue
            }
            if (isMixedCase && token.first().isUpperCase() && !startsSentence(normalized, match.range.first)) {
                continue
            }
            for (surface in splitCompound(token)) {
                val word = evaluate(surface) ?: continue
                if (word.lemma in names || word.lemma in known || surface.lowercase(Locale.ROOT) in known) continue
                result.putIfAbsent(word.lemma, word)
            }
        }
        return result.values.toList()
    }

    /** The words of [text] as written, without stutters and with words split across lines joined. */
    fun findWords(text: String): List<String> {
        val joined = text.replace('\u2019', '\'').replace('\u2018', '\'').replace(LINE_BREAK_HYPHEN, "-")
        return WORD_WITH_DIGITS.findAll(joined)
            .flatMap { splitCompound(it.value) }
            .map { it.lowercase(Locale.ROOT) }
            .filter { it.length >= 3 }
            .toList()
    }

    /** Whether the lowercase [word] exists as far as the list knows, no matter how rare it is. */
    fun isListed(word: String): Boolean {
        val whole = if (word.endsWith("in'")) word.dropLast(1) + "g" else word.trimEnd('\'')
        val contraction = CONTRACTIONS.firstOrNull { whole.endsWith(it) }.orEmpty()
        // "I'll", but also "can't", which leaves "ca"
        if (contraction.isNotEmpty() && whole.length - contraction.length < 3) return true
        val shortened = listOf(whole, whole.replace(REPEATED, "$1"), whole.replace(REPEATED, "$1$1"))
        return (shortened + whole.dropLast(contraction.length)).any { form ->
            form in ranks || form in IGNORED || form in IRREGULAR || baseForm(form) != null
        }
    }

    /** Position of exactly this lowercase [word] in the list, or [Int.MAX_VALUE] if it is missing. */
    fun rank(word: String): Int = ranks[word] ?: Int.MAX_VALUE

    fun markKnown(lemma: String) = knownWords.add(lemma.lowercase(Locale.ROOT))

    fun unmarkKnown(lemma: String) = knownWords.remove(lemma.lowercase(Locale.ROOT))

    private fun namesBeforeHonorific(token: String): List<String> {
        val parts = token.lowercase(Locale.ROOT).split('-')
        return if (parts.size > 1 && parts.last() in HONORIFICS) parts.dropLast(1) else emptyList()
    }

    private fun startsSentence(text: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && (text[i].isWhitespace() || text[i] in "\"'(\u201C")) i--
        return i < 0 || text[i] in ".!?\u2026"
    }

    /** Splits "well-known" style tokens, rejoins words hyphenated across lines and drops stutters ("W-what"). */
    private fun splitCompound(token: String): List<String> {
        if ('-' !in token) return listOf(token)
        val parts = token.split('-')
        val joined = parts.joinToString("")
        if (joined.lowercase(Locale.ROOT) in ranks) return listOf(joined)
        return parts.filterIndexed { i, part ->
            val next = parts.getOrNull(i + 1)
            next == null || !next.startsWith(part, ignoreCase = true)
        }
    }

    private fun evaluate(surface: String): HardWord? {
        var word = surface.lowercase(Locale.ROOT)
        // "goin'" -> "going"
        word = if (word.endsWith("in'")) word.dropLast(1) + "g" else word.trimEnd('\'')
        if (word.length < 3 || word.any { it !in 'a'..'z' && it != '\'' }) return null
        if (word in IGNORED) return null

        // Drawn out words: "sooo", "nooo".
        if (REPEATED.containsMatchIn(word)) {
            val variants = listOf(word.replace(REPEATED, "$1"), word.replace(REPEATED, "$1$1"))
            if (variants.any { isCommon(it) }) return null
        }
        if (isCommon(word)) return null

        val contraction = CONTRACTIONS.firstOrNull { word.endsWith(it) }
        if (contraction != null) word = word.dropLast(contraction.length)
        if (word in IGNORED || isCommon(word)) return null

        val lemma = IRREGULAR[word] ?: baseForm(word) ?: word
        val rank = ranks[lemma] ?: return null
        return if (rank < commonCutoff) null else HardWord(surface, lemma, rank)
    }

    private fun isCommon(word: String): Boolean = ranks[word].let { it != null && it < commonCutoff }

    /** Base form of a regular plural, third person, past or -ing form, or null if none is in the list. */
    private fun baseForm(word: String): String? {
        fun listed(vararg candidates: String) = candidates.firstOrNull { it.length >= 3 && it in ranks }

        return when {
            word.endsWith("ies") || word.endsWith("ied") -> listed(word.dropLast(3) + "y", word.dropLast(1))
            word.endsWith("ing") -> verbStem(word.dropLast(3))
            word.endsWith("ed") -> verbStem(word.dropLast(2))
            word.endsWith("es") && ES_ENDING.containsMatchIn(word) -> listed(word.dropLast(2), word.dropLast(1))
            word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us") && !word.endsWith("is") ->
                listed(word.dropLast(1))
            else -> null
        }
    }

    private fun verbStem(stem: String): String? {
        if (stem.length < 2 || stem.none { it in "aeiouy" }) return null
        val withE = stem + "e"
        // "stopped" -> "stop", "falling" -> "fall"
        if (stem.length >= 3 && stem.last() == stem[stem.length - 2]) {
            return listOf(stem, stem.dropLast(1))
                .filter { it in ranks }
                .minByOrNull { ranks.getValue(it) }
        }
        // "stared" -> "stare" rather than "star"
        val withERank = ranks[withE]
        if (SHORT_VOWEL_END.containsMatchIn(stem) && withERank != null && withERank < RARE_RANK) return withE
        return listOf(stem, withE).firstOrNull { it.length >= 3 && it in ranks }
    }

    companion object {
        const val DEFAULT_COMMON_CUTOFF = 8000
        const val ASSET_PATH = "experience/common_words.txt"

        private const val RARE_RANK = 20000

        private val TOKEN = Regex("""\p{L}+(?:['-]\p{L}+)*'?""")

        /** Letters taken for digits, as in "TH1S", are part of the word, but "20TH" isn't one. */
        private val WORD_WITH_DIGITS = Regex("""(?<![\p{L}\p{N}])\p{L}[\p{L}\p{N}]*(?:['-]\p{L}[\p{L}\p{N}]*)*'?""")
        private val LINE_BREAK_HYPHEN = Regex("""(?<=\p{L})-[ \t]*\r?\n\s*(?=\p{L})""")
        private val TITLE = Regex("""\b(?:mr|mrs|ms|dr)\.\s*$""", RegexOption.IGNORE_CASE)
        private val REPEATED = Regex("""(.)\1{2,}""")
        private val ES_ENDING = Regex("""(?:s|x|z|ch|sh|o)es$""")
        private val SHORT_VOWEL_END = Regex("""(?:^|[^aeiou])[aeiou][^aeiouwxy]$""")

        private val CONTRACTIONS = listOf("n't", "'ll", "'re", "'ve", "'s", "'d", "'m")

        private val HONORIFICS = setOf("san", "kun", "chan", "sama", "senpai", "sensei", "dono", "tan")

        /** Interjections, slang and Japanese terms that a manga reader does not need explained. */
        private val IGNORED = HONORIFICS + setOf(
            "ugh", "argh", "gah", "tch", "tsk", "heh", "hah", "hmph", "huh", "hmm", "uhh", "umm", "eek",
            "ahh", "ohh", "whoa", "woah", "phew", "haha", "hehe", "hee", "nah", "yea", "yeah", "yep", "nope",
            "gonna", "wanna", "gotta", "kinda", "sorta", "dunno", "lemme", "gimme", "ain't", "y'all",
            "ghoul", "ghouls", "manga", "anime", "onii", "onee", "nii", "nee",
        )

        private val IRREGULAR = mapOf(
            "arose" to "arise", "arisen" to "arise", "awoke" to "awake", "awoken" to "awake",
            "bade" to "bid", "beheld" to "behold", "besought" to "beseech", "bitten" to "bite",
            "clung" to "cling", "crept" to "creep", "dealt" to "deal", "dwelt" to "dwell", "fled" to "flee",
            "flung" to "fling", "forbade" to "forbid", "forbidden" to "forbid", "forsook" to "forsake",
            "forsaken" to "forsake", "knelt" to "kneel", "leapt" to "leap", "slain" to "slay",
            "slew" to "slay", "slung" to "sling", "slunk" to "slink", "smote" to "smite",
            "smitten" to "smite", "sought" to "seek", "spat" to "spit", "sprang" to "spring",
            "stung" to "sting", "stank" to "stink", "strode" to "stride", "strove" to "strive",
            "swore" to "swear", "sworn" to "swear", "swung" to "swing", "trod" to "tread",
            "trodden" to "tread", "wept" to "weep", "wove" to "weave", "woven" to "weave",
            "wrought" to "work", "wrung" to "wring", "wolves" to "wolf", "thieves" to "thief",
            "knives" to "knife", "selves" to "self", "halves" to "half", "calves" to "calf",
            "teeth" to "tooth", "geese" to "goose", "mice" to "mouse", "oxen" to "ox",
        )
    }
}
