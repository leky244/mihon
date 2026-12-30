package eu.kanade.tachiyomi.ui.reader.experience

enum class Mood { CALM, TENSE, ACTION, SAD, HAPPY }

/**
 * Guesses the mood of a page from its English text, how dark it is and how many panels it has.
 *
 * Each mood collects points and the one with the most wins. Without a clear winner the page is calm.
 * - Every word typical of a mood is worth a point, however often it is repeated.
 * - Exclamation marks add up to 1.5 points to action, or to happiness on a cheerful page.
 * - A dark page adds up to 2 points to tension and up to 1 to sadness.
 * - A page with hardly any text adds 1.5 points to action if it has many panels, and 1 to tension if it is dark.
 */
object MoodPicker {

    /** Expects the [texts] of all bubbles on the page and its [darkness], the share of dark pixels from 0 to 1. */
    fun pick(texts: List<String>, darkness: Float, panelCount: Int): Mood {
        val (mood, points) = score(texts, darkness, panelCount).maxBy { it.value }
        return if (points >= MIN_POINTS) mood else Mood.CALM
    }

    /** Whether the page fits its mood so well that music can follow at once. Calm pages never do. */
    fun isStrong(texts: List<String>, darkness: Float, panelCount: Int): Boolean {
        val (best, second) = score(texts, darkness, panelCount).values.sortedDescending()
        return best >= STRONG_POINTS && best - second >= STRONG_LEAD
    }

    private fun score(texts: List<String>, darkness: Float, panelCount: Int): Map<Mood, Float> {
        val allWords = texts.flatMap { text -> WORD.findAll(text.lowercase()).map { it.value } }
        val words = allWords.toSet()

        var action = words.count { it.isIn(ACTION_WORDS) }.toFloat()
        var tense = words.count { it.isIn(TENSE_WORDS) }.toFloat()
        var sad = words.count { it.isIn(SAD_WORDS) }.toFloat()
        var happy = words.count { it.isIn(HAPPY_WORDS) || LAUGHTER.matches(it) }.toFloat()

        val exclamationMarks = texts.sumOf { text -> text.count { it == '!' } }
        val shouting = (exclamationMarks * 0.25f).coerceAtMost(1.5f)
        if (happy > action) happy += shouting else action += shouting

        val isDark = darkness >= DARK_PAGE
        if (isDark) {
            val gloom = 1 + ((darkness - DARK_PAGE) / (BLACK_PAGE - DARK_PAGE)).coerceAtMost(1f)
            tense += gloom
            sad += gloom / 2
        }

        if (allWords.size <= FEW_WORDS) {
            if (panelCount >= MANY_PANELS) action += 1.5f
            if (isDark) tense += 1
        }

        // The first one wins a draw
        return linkedMapOf(Mood.ACTION to action, Mood.TENSE to tense, Mood.SAD to sad, Mood.HAPPY to happy)
    }

    private fun String.isIn(words: Set<String>): Boolean {
        // Sound effects are stretched at will: "BOOOOOM", "WHAAAM"
        val spellings = listOf(replace(STRETCHED, "$1$1"), replace(STRETCHED, "$1"))
        return spellings.any { word ->
            word in words || ENDINGS.any { word.endsWith(it) && word.removeSuffix(it) in words }
        }
    }

    private const val MIN_POINTS = 2f
    private const val STRONG_POINTS = 4f
    private const val STRONG_LEAD = 1.5f

    private const val DARK_PAGE = 0.4f
    private const val BLACK_PAGE = 0.7f
    private const val FEW_WORDS = 6
    private const val MANY_PANELS = 5

    private val WORD = Regex("[a-z]+")
    private val STRETCHED = Regex("(.)\\1{2,}")
    private val LAUGHTER = Regex("(ha|he|hi|ho){2,}h?")
    private val ENDINGS = listOf("s", "es", "d", "ed", "ing")

    private val ACTION_WORDS = setOf(
        "aargh", "argh", "attack", "bam", "bang", "battle", "blast", "block", "boom", "charge", "clang", "clash",
        "crack", "crash", "dash", "destroy", "die", "dodge", "enemies", "enemy", "explode", "explosion", "fight",
        "fire", "fist", "gah", "gyaah", "hit", "kaboom", "kick", "kill", "punch", "raah", "run", "running", "shoot",
        "slam", "slash", "smash", "stab", "strike", "swing", "swoosh", "sword", "thud", "thwack", "weapon", "whack",
        "wham", "whoosh",
    )
    private val TENSE_WORDS = setOf(
        "afraid", "beware", "blood", "bloody", "careful", "corpse", "creepy", "curse", "danger", "dangerous",
        "darkness", "demon", "escape", "evil", "fear", "footstep", "ghost", "haunted", "hide", "hiding", "killer",
        "monster", "murder", "murderer", "mysterious", "nightmare", "poison", "scared", "scary", "scream", "shadow",
        "shh", "silence", "strange", "suspicious", "terrifying", "threat", "threaten", "trap", "trapped", "victim",
        "warning",
    )
    private val SAD_WORDS = setOf(
        "cried", "cry", "dead", "death", "died", "farewell", "forgive", "funeral", "goodbye", "grave", "grief",
        "heartbroken", "loneliness", "lonely", "lost", "mourn", "regret", "sad", "sadness", "sniff", "sob", "sorrow",
        "sorry", "tears", "unhappy", "weep",
    )
    private val HAPPY_WORDS = setOf(
        "adorable", "amazing", "awesome", "birthday", "celebrate", "cheers", "congrats", "congratulations", "cute",
        "delicious", "festival", "fun", "funny", "glad", "great", "ha", "happy", "hooray", "hurray", "joy", "laugh",
        "love", "lovely", "lucky", "party", "smile", "smiling", "tasty", "thank", "welcome", "wonderful", "wow",
        "yahoo", "yay", "yummy",
    )
}

/**
 * Keeps music from changing on every page. A new mood takes over on its second page in a row,
 * or at once if it is strong or the first one.
 */
class MoodHold {

    private var current: Mood? = null
    private var previousPage: Mood? = null

    /** Takes the mood of the next page and returns the one to play. */
    fun update(mood: Mood, strong: Boolean): Mood {
        val settled = current?.takeUnless { strong || mood == previousPage } ?: mood
        previousPage = mood
        current = settled
        return settled
    }
}
