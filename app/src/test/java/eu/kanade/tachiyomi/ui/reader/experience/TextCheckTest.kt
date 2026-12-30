package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextCheckTest {

    private val knownWords = object : KnownWordsStore {
        override fun getAll(): Set<String> = emptySet()
        override fun add(word: String) = Unit
        override fun remove(word: String) = Unit
    }
    private val words = sequenceOf("this", "what", "walk", "stop", "is", "never", "will", "forgive", "you", "no", "so")
    private val vocabulary = Vocabulary(words, knownWords)
    private val check = TextCheck(vocabulary)
    private val place = PageRect(100, 100, 200, 200)

    private fun read(text: String, bounds: PageRect = place) = check.check(listOf(TextBlock(text, bounds)))

    @Test
    fun `only words that do not exist are reported`() {
        assertEquals(emptyList<String>(), read("WHAT'S THIS? W-WHAT? NOOO... I'LL NEVER FOR-\nGIVE YOU").unlistedWords)
        assertEquals(emptyList<String>(), read("STOPPED WALKING 20TH").unlistedWords)
        assertEquals(listOf("th1s", "wnat"), read("TH1S IS WNAT").unlistedWords)
    }

    @Test
    fun `the reading with fewer mistakes wins`() {
        val first = read("I W1LL NEVER F0RGIVE YOU")
        val second = read("I WILL NEVER FORGIVE YOU")

        assertSame(second, check.choose(first, second))
        assertSame(second, check.choose(second, first))
    }

    @Test
    fun `a reading that lost words does not win`() {
        val first = read("I W1LL NEVER FORGIVE YOU")

        assertSame(first, check.choose(first, read("YOU")))
        assertSame(first, check.choose(first, check.check(emptyList())))
    }

    @Test
    fun `a name read the same twice is not checked again`() {
        check.choose(read("KANEKI IS WNAT"), read("KANEKI IS WHAT"))

        assertEquals(listOf("wnat"), read("KANEKI WNAT").unlistedWords)
    }

    @Test
    fun `blocks are grouped by bubble`() {
        val upper = TextBlock("STOP", PageRect(110, 110, 190, 130))
        val lower = TextBlock("THIS", PageRect(110, 160, 190, 180))
        val other = TextBlock("WHAT", PageRect(300, 110, 380, 130))

        val groups = check.group(listOf(upper, other, lower), listOf(place)).map { it.blocks }

        assertEquals(listOf(listOf(upper, lower), listOf(other)), groups)
    }

    @Test
    fun `only scribbles outside of bubbles are noise`() {
        val outside = DetectedText(bubbles = emptyList(), freeText = listOf(place))
        val inside = DetectedText(bubbles = listOf(place), freeText = listOf(place))
        check.choose(read("KANEKI"), read("KANEKI"))

        assertTrue(check.isNoise(read("KRRSH"), outside))
        assertFalse(check.isNoise(read("KRRSH"), inside))
        assertFalse(check.isNoise(read("KRRSH"), DetectedText.NONE))
        assertFalse(check.isNoise(read("KANEKI"), outside))
        assertFalse(check.isNoise(read("STOP WNAT"), outside))
        assertFalse(check.isNoise(read("..."), outside))
    }
}
