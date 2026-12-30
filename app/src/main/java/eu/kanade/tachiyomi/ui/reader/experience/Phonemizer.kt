package eu.kanade.tachiyomi.ui.reader.experience

import java.util.Locale

/**
 * Turns English text into the phonemes that the Kokoro voice was trained on.
 *
 * Words come from a dictionary, also with common endings. Words that aren't in it are read as Japanese if they are
 * spelled like romaji, as most names in manga are, and by simple English spelling rules otherwise.
 *
 * @param dictionary lines of a word in lower case, a tab and its phonemes, sorted by the bytes of the word.
 */
class Phonemizer(private val dictionary: ByteArray) {

    fun phonemize(text: String): String {
        val tokens = TOKEN.findAll(normalize(text)).map { it.value }.toList()
        val result = StringBuilder()
        // From the end, as "the" and "to" depend on the sound that follows
        var next = ""
        for (token in tokens.asReversed()) {
            val phonemes = when {
                token.first().isDigit() -> numberWords(token).joinToString(" ") { word(it, "") }
                token.first().isLetter() -> word(token.lowercase(Locale.ROOT), next)
                else -> token
            }
            if (phonemes.isEmpty()) continue
            val needsSpace = result.isNotEmpty() && result.first() !in ATTACHED && token !in OPENING
            if (needsSpace) result.insert(0, ' ')
            result.insert(0, phonemes)
            next = phonemes
        }
        return result.toString()
    }

    private fun normalize(text: String) = text
        .replace('’', '\'')
        .replace('‘', '\'')
        .replace("...", "…")
        .replace("--", "—")
        .replace('~', ' ')
        .replace(TITLE, "$1")
        .replace("%", " percent ")
        .replace("&", " and ")

    private fun word(word: String, next: String): String {
        val beforeVowel = next.dropWhile { it == PRIMARY || it == SECONDARY }.firstOrNull()?.let { it in VOWELS }
        return when (word) {
            "a" -> "ɐ"
            "an" -> "ɐn"
            "i" -> "ˌI"
            // Someone called Hide is spoken to, anyone else hides
            "hide" -> if (next.startsWith(",")) "hˈidA" else "hˈId"
            "hide's" -> "hˈidAz"
            "the" -> if (beforeVowel == true) "ði" else "ðə"
            "to" -> when (beforeVowel) {
                true -> "tʊ"
                false -> "tə"
                null -> "tu"
            }
            else ->
                known(word)
                    ?: withEnding(word)
                    ?: word.takeIf {
                        '\'' in it
                    }?.split('\'')?.filter { it.isNotEmpty() }?.joinToString("") { word(it, "") }
                    ?: stretched(word)
                    ?: spelledOut(word)
                    ?: Romaji.read(word)
                    ?: EnglishSpelling.read(word)
        }
    }

    private fun known(word: String): String? = NAMES[word] ?: SOUNDS[word] ?: LETTERS[word] ?: lookUp(word)

    private fun withEnding(word: String): String? {
        fun stem(ending: String, replacement: String = "") = word
            .takeIf { it.endsWith(ending) && it.length > ending.length + 1 }
            ?.let { known(it.dropLast(ending.length) + replacement) }

        fun doubled(ending: String) = word
            .takeIf { it.length > ending.length + 3 && it.endsWith(ending) }
            ?.dropLast(ending.length)
            ?.takeIf { it.last() == it[it.length - 2] }
            ?.let { known(it.dropLast(1)) }

        if (word.endsWith("in'")) return known(word.dropLast(1) + "g") ?: withEnding(word.dropLast(1) + "g")
        return (stem("'s") ?: stem("s'") ?: stem("s") ?: stem("es") ?: stem("ies", "y"))?.let(::plural)
            ?: (stem("ed") ?: stem("d") ?: stem("ied", "y") ?: doubled("ed"))?.let(::past)
            ?: (stem("ing") ?: stem("ing", "e") ?: doubled("ing"))?.let(::progressive)
            ?: stem("ly")?.let { it + "li" }
            ?: (stem("er") ?: stem("er", "e") ?: doubled("er"))?.let { it + "əɹ" }
            ?: stem("ness")?.let { it + "nəs" }
            ?: stem("less")?.let { it + "ləs" }
            ?: stem("'")
    }

    private fun plural(stem: String) = stem + when (stem.last()) {
        in "ptkfθ" -> "s"
        in "szʃʒʧʤ" -> "ᵻz"
        else -> "z"
    }

    private fun past(stem: String) = when {
        stem.last() in "pkfθʃsʧ" -> stem + "t"
        stem.last() == 'd' -> stem + "ᵻd"
        stem.last() != 't' -> stem + "d"
        stem.length > 1 && stem[stem.length - 2] in FLAPS -> stem.dropLast(1) + "ɾᵻd"
        else -> stem + "ᵻd"
    }

    private fun progressive(stem: String) =
        if (stem.length > 1 && stem.last() == 't' && stem[stem.length - 2] in FLAPS) {
            stem.dropLast(1) + "ɾɪŋ"
        } else {
            stem + "ɪŋ"
        }

    /** "Nooooo" and "whaaat". */
    private fun stretched(word: String): String? {
        if (!REPEATED.containsMatchIn(word)) return null
        val phonemes = known(word.replace(REPEATED, "$1")) ?: known(word.replace(REPEATED, "$1$1")) ?: return null
        // Held on its stressed vowel
        val stress = phonemes.indexOfFirst { it == PRIMARY || it == SECONDARY }
        val vowel =
            phonemes.withIndex().firstOrNull { it.index > stress && it.value in VOWELS }?.index ?: return phonemes
        return phonemes.replaceRange(vowel, vowel + 1, "${phonemes[vowel]}ː")
    }

    private fun spelledOut(word: String): String? {
        if (word.length > 5 || word.any { it in "aeiouy" }) return null
        val letters = word.map { LETTERS[it.toString()] ?: return null }
        return letters.dropLast(1).joinToString("") { it.replace(PRIMARY, SECONDARY) } + letters.last()
    }

    private fun lookUp(word: String): String? {
        val wanted = word.toByteArray()
        var low = 0
        var high = dictionary.size
        while (low < high) {
            var start = (low + high) / 2
            while (start > low && dictionary[start - 1] != LINE_END) start--
            var end = start
            while (dictionary[end] != LINE_END) end++
            val order = compare(wanted, start)
            when {
                order == 0 -> return String(dictionary, start + wanted.size + 1, end - start - wanted.size - 1)
                order < 0 -> high = start
                else -> low = end + 1
            }
        }
        return null
    }

    private fun compare(wanted: ByteArray, start: Int): Int {
        for (i in wanted.indices) {
            val byte = dictionary[start + i]
            if (byte == TAB) return 1
            if (wanted[i] != byte) return wanted[i] - byte
        }
        return if (dictionary[start + wanted.size] == TAB) 0 else -1
    }

    private companion object {
        const val PRIMARY = 'ˈ'
        const val SECONDARY = 'ˌ'
        const val LINE_END = '\n'.code.toByte()
        const val TAB = '\t'.code.toByte()

        const val VOWELS = "AIOQWYaiuæɑɐɒɔəɚɛɜɪʊʌᵻ"
        const val FLAPS = "AIOWYiuæɑəɛɪɹʊʌ"

        const val ATTACHED = ".,!?…;:)”"
        val OPENING = setOf("(", "“")
        val TOKEN = Regex("""[A-Za-z]+(?:'[A-Za-z]+)*'?|\d+(?:,\d{3})*(?:st|nd|rd|th)?|[.,!?…;:—()]""")

        /** Their full stop would be read as the end of a sentence. */
        val TITLE = Regex("""\b(Mr|Mrs|Ms|Dr|St)\.""", RegexOption.IGNORE_CASE)
        val REPEATED = Regex("""(.)\1{2,}""")

        /** Names and terms of Tokyo Ghoul. */
        val NAMES = mapOf(
            "anteiku" to "ˈɑntAku",
            "aogiri" to "ˈWɡiɹi",
            "ccg" to "sˌisˌiʤˈi",
            "hinami" to "hˈinɑmi",
            "kagune" to "kˈɑɡunA",
            "kakuja" to "kˈɑkuʤɑ",
            "kaneki" to "kˈɑnɛki",
            "nishiki" to "nˈiʃiki",
            "quinque" to "kwˈɪŋkA",
            "rize" to "ɹˈizA",
            "touka" to "tˈOkə",
            "tsukiyama" to "tsˌukijˈɑmə",
            "yamori" to "jˈɑmɔɹi",
            "yomo" to "jˈOmO",
        )

        /** Sounds that people make, which the dictionary lacks or spells out. */
        val SOUNDS = mapOf(
            "aah" to "ˈɑː", "ah" to "ˈɑ", "ahh" to "ˈɑː", "argh" to "ˈɑɹɡ", "eh" to "ˈɛ", "gah" to "ɡˈɑ",
            "ha" to "hˈɑ", "hah" to "hˈɑ", "heh" to "hˈɛ", "hehe" to "hˌɛhˈɛ", "hm" to "hˈəm", "hmm" to "hˈəːm",
            "hmph" to "hˈəmf", "huh" to "hˈʌ", "mm" to "ˈəm", "mmm" to "ˈəːm", "oh" to "ˈO", "ohh" to "ˈOː",
            "oi" to "ˈY", "ooh" to "ˈuː", "pfft" to "pˈəft", "sh" to "ʃː", "shh" to "ʃː", "tch" to "ʧˈə",
            "tsk" to "tˈɪsk", "ugh" to "ˈʌɡ", "uh" to "ˈʌ", "uhh" to "ˈʌː", "um" to "ˈʌm", "umm" to "ˈʌːm",
            "whoa" to "wˈO", "yo" to "jˈO",
        )
        val LETTERS = mapOf(
            "b" to "bˈi", "c" to "sˈi", "d" to "dˈi", "e" to "ˈi", "f" to "ˈɛf", "g" to "ʤˈi", "h" to "ˈAʧ",
            "j" to "ʤˈA", "k" to "kˈA", "l" to "ˈɛl", "m" to "ˈɛm", "n" to "ˈɛn", "o" to "ˈO", "p" to "pˈi",
            "q" to "kjˈu", "r" to "ˈɑɹ", "s" to "ˈɛs", "t" to "tˈi", "u" to "jˈu", "v" to "vˈi",
            "w" to "dˈʌbᵊlju", "x" to "ˈɛks", "y" to "wˈI", "z" to "zˈi",
        )

        val SMALL = listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
            "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
        )
        val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        val ORDINALS = mapOf(
            "one" to "first",
            "two" to "second",
            "three" to "third",
            "five" to "fifth",
            "eight" to "eighth",
            "nine" to "ninth",
            "twelve" to "twelfth",
        )

        fun numberWords(token: String): List<String> {
            val digits = token.filter { it.isDigit() }
            val number = digits.toLongOrNull()
            // Codes and numbers too long to be said as one
            if (number == null || number >= 1_000_000_000 || (digits.length > 1 && digits.first() == '0')) {
                return digits.map { SMALL[it - '0'] }
            }
            val words = cardinal(number.toInt())
            if (token.last().isDigit()) return words
            val last = words.last()
            val ordinal = ORDINALS[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
            return words.dropLast(1) + ordinal
        }

        private fun cardinal(number: Int): List<String> = when {
            number < 20 -> listOf(SMALL[number])
            number < 100 -> listOf(TENS[number / 10 - 2]) + rest(number % 10)
            number < 1000 -> listOf(SMALL[number / 100], "hundred") + rest(number % 100)
            number < 1_000_000 -> cardinal(number / 1000) + "thousand" + rest(number % 1000)
            else -> cardinal(number / 1_000_000) + "million" + rest(number % 1_000_000)
        }

        private fun rest(number: Int) = if (number == 0) emptyList() else cardinal(number)
    }
}

/** Reads words that are made of Japanese syllables only. */
private object Romaji {
    private val SYLLABLE =
        Regex("(ch|sh|ts|[kgnhmrbp]y|[kgszjtdnhbpmyrwf])?(ou|oo|uu|aa|ei|ii|[aiueo])(n(?![aiueoy]))?")
    private val WORD = Regex("(?:${SYLLABLE.pattern}|(?:([kstp])(?=\\d))){2,}")
    private val DOUBLED = Regex("([kstpc])(?=\\1|(?<=t)ch)")

    private val CONSONANTS = mapOf(
        "ch" to "ʧ",
        "sh" to "ʃ",
        "ts" to "ts",
        "j" to "ʤ",
        "y" to "j",
        "r" to "ɹ",
        "g" to "ɡ",
    )
    private val VOWELS = mapOf(
        "a" to "ɑ", "aa" to "ɑ", "i" to "i", "ii" to "i", "u" to "u", "uu" to "u", "e" to "ɛ", "ei" to "A",
        "o" to "O", "oo" to "O", "ou" to "O",
    )

    fun read(word: String): String? {
        // "Hokkaido", "Nitta" and "Itchi": the first of two consonants only makes a short stop
        val simple = word.replace(DOUBLED, "")
        if (!WORD.matches(simple)) return null
        val syllables = SYLLABLE.findAll(simple).toList()
        val stressed = if (syllables.size <= 3) 0 else syllables.size - 2
        return syllables.withIndex().joinToString("") { (index, syllable) ->
            val (consonant, vowel, ending) = syllable.destructured
            val stress = when {
                index == stressed -> "ˈ"
                index == 0 -> "ˌ"
                else -> ""
            }
            val onset = when {
                consonant.length == 2 && consonant[1] == 'y' ->
                    (CONSONANTS[consonant.take(1)] ?: consonant.take(1)) + "j"
                else -> CONSONANTS[consonant] ?: consonant
            }
            val sound = if (vowel == "e" && index == syllables.lastIndex && ending.isEmpty()) "A" else VOWELS[vowel]
            onset + stress + sound + ending
        }
    }
}

/** A rough reading of words that no dictionary has, letter group by letter group. */
private object EnglishSpelling {
    private val GROUPS = listOf(
        "tion" to "ʃən", "sion" to "ʒən", "ough" to "O", "augh" to "ɔ", "eigh" to "A", "igh" to "I", "tch" to "ʧ",
        "dge" to "ʤ", "sch" to "ʃ", "ch" to "ʧ", "sh" to "ʃ", "th" to "θ", "ph" to "f", "gh" to "ɡ", "wh" to "w",
        "ck" to "k", "ng" to "ŋ", "qu" to "kw", "kn" to "n", "wr" to "ɹ", "ee" to "i", "ea" to "i", "oo" to "u",
        "ou" to "W", "ow" to "O", "oa" to "O", "oi" to "Y", "oy" to "Y", "ai" to "A", "ay" to "A", "ei" to "A",
        "ey" to "i", "au" to "ɔ", "aw" to "ɔ", "ew" to "u", "ie" to "i", "ue" to "u", "ar" to "ɑɹ", "er" to "əɹ",
        "ir" to "ɜɹ", "ur" to "ɜɹ", "or" to "ɔɹ", "bb" to "b", "cc" to "k", "dd" to "d", "ff" to "f", "gg" to "ɡ",
        "ll" to "l", "mm" to "m", "nn" to "n", "pp" to "p", "rr" to "ɹ", "ss" to "s", "tt" to "t", "zz" to "z",
        "a" to "æ", "b" to "b", "c" to "k", "d" to "d", "e" to "ɛ", "f" to "f", "g" to "ɡ", "h" to "h", "i" to "ɪ",
        "j" to "ʤ", "k" to "k", "l" to "l", "m" to "m", "n" to "n", "o" to "ɑ", "p" to "p", "q" to "k", "r" to "ɹ",
        "s" to "s", "t" to "t", "u" to "ʌ", "v" to "v", "w" to "w", "x" to "ks", "y" to "i", "z" to "z",
    )
    private val LONG = mapOf('a' to "A", 'e' to "i", 'i' to "I", 'o' to "O", 'u' to "u")
    private val SILENT_E = Regex("[aeiou][bcdfgklmnprstvz]e")
    private const val VOWELS = "AIOWYiuæɑɔəɛɜɪʌ"

    fun read(word: String): String {
        val sounds = mutableListOf<String>()
        var i = 0
        while (i < word.length) {
            val ending = word.substring(i)
            if (SILENT_E.matches(ending)) {
                sounds += LONG.getValue(ending[0])
                sounds += if (ending[1] == 'c') {
                    "s"
                } else if (ending[1] == 'g') {
                    "ʤ"
                } else {
                    single(ending[1])
                }
                break
            }
            if (ending == "e" && sounds.any { it.first() in VOWELS }) break
            val (letters, sound) = GROUPS.first { word.startsWith(it.first, i) }
            val isSoft = letters == "c" && word.getOrNull(i + 1)?.let { it in "eiy" } == true
            sounds += if (isSoft) "s" else sound
            i += letters.length
        }
        val stressed = sounds.indexOfFirst { it.first() in VOWELS }
        return sounds.withIndex().joinToString("") { (index, sound) -> if (index == stressed) "ˈ$sound" else sound }
    }

    private fun single(letter: Char) = GROUPS.first { it.first == letter.toString() }.second
}
