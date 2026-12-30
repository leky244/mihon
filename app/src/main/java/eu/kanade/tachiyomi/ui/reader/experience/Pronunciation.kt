package eu.kanade.tachiyomi.ui.reader.experience

/** Respells names and terms that an English voice would read wrong. Only Tokyo Ghoul so far. */
object Pronunciation {

    private val SPELLINGS = mapOf(
        "anteiku" to "Antayku",
        "aogiri" to "Ahogeery",
        "ccg" to "C C G",
        "hinami" to "Heenahmee",
        "kagune" to "Kahgooneh",
        "kakuja" to "Kahkoojah",
        "kaneki" to "Kahnekee",
        "kirishima" to "Keereesheema",
        "nishiki" to "Neesheekee",
        "quinque" to "Kweenkeh",
        "rize" to "Reezeh",
        "touka" to "Tohka",
        "tsukiyama" to "Tsookeeyama",
        "yamori" to "Yahmoree",
        "yomo" to "Yohmoh",
    )
    private val WORD = Regex("[A-Za-z]+")

    fun respell(text: String) = WORD.replace(text) { SPELLINGS[it.value.lowercase()] ?: it.value }
}
