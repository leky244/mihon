package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MoodPickerTest {

    private fun pick(vararg texts: String, darkness: Float = 0.2f, panelCount: Int = 4) =
        MoodPicker.pick(texts.toList(), darkness, panelCount)

    private fun isStrong(vararg texts: String, darkness: Float = 0.2f, panelCount: Int = 4) =
        MoodPicker.isStrong(texts.toList(), darkness, panelCount)

    @Test
    fun `ordinary talk is calm`() {
        assertEquals(Mood.CALM, pick("What time does the train leave?", "At nine, I think."))
    }

    @Test
    fun `page without text is calm`() {
        assertEquals(Mood.CALM, pick())
        assertEquals(Mood.CALM, pick(panelCount = 0))
        assertEquals(Mood.CALM, pick("", "...", "?!", panelCount = 7))
    }

    @Test
    fun `fight is action`() {
        assertEquals(Mood.ACTION, pick("DODGE IT!!", "TAKE THIS ATTACK!", "CRASH"))
    }

    @Test
    fun `stretched sound effects are recognised`() {
        assertEquals(Mood.ACTION, pick("BOOOOOM", "WHAAAM"))
    }

    @Test
    fun `sound effect on a wordless page with many panels is action`() {
        assertEquals(Mood.ACTION, pick("SLASH", panelCount = 6))
        assertEquals(Mood.CALM, pick("SLASH", panelCount = 2))
    }

    @Test
    fun `shouting alone is not action`() {
        assertEquals(Mood.CALM, pick("WHAT?!", "NO WAY!!!", "YOU ATE MY LUNCH AGAIN!!!!", "I DID NOT!!!!"))
    }

    @Test
    fun `shouting on a cheerful page is happy`() {
        assertEquals(Mood.HAPPY, pick("HAPPY BIRTHDAY!!!", "Thanks, everyone!!!", "Let's eat!"))
        assertEquals(Mood.HAPPY, pick("HAHAHA!!", "That was so funny!"))
    }

    @Test
    fun `farewell is sad`() {
        assertEquals(Mood.SAD, pick("I'm so sorry...", "He died before I could say goodbye."))
    }

    @Test
    fun `threat is tense`() {
        assertEquals(Mood.TENSE, pick("Be careful.", "I can smell blood in here."))
    }

    @Test
    fun `black page is tense`() {
        assertEquals(Mood.TENSE, pick("I have been waiting here for you all this time.", darkness = 0.8f))
    }

    @Test
    fun `dark page needs silence to be tense`() {
        assertEquals(Mood.TENSE, pick("Who is it?", darkness = 0.5f))
        assertEquals(Mood.CALM, pick("So this is the shop you told me about last week.", darkness = 0.5f))
    }

    @Test
    fun `sad words win on a dark page`() {
        val texts = arrayOf("She cried at the funeral.", "I regret that I never said goodbye.")
        assertEquals(Mood.SAD, pick(*texts, darkness = 0.6f))
    }

    @Test
    fun `repeated word counts once`() {
        assertEquals(Mood.CALM, pick("Run. Run. Run. I will just run to the shop and be right back."))
    }

    @Test
    fun `word forms count but words inside others do not`() {
        assertEquals(Mood.ACTION, pick("They attacked us while we were fighting among ourselves."))
        assertEquals(Mood.CALM, pick("The architect praised the hitherto fireproof kitchen, which was grateful."))
    }

    @Test
    fun `only a clear mood is strong`() {
        assertTrue(isStrong("DIE!!", "I'LL SMASH YOU!!", "ATTACK!!"))
        assertFalse(isStrong("SLASH", panelCount = 6))
        assertFalse(isStrong("Attack the monster!", "Kill the demon!", "Beware, it is dangerous!", "Strike! Smash!"))
        assertFalse(isStrong())
    }

    @Test
    fun `first mood is used at once`() {
        assertEquals(Mood.SAD, MoodHold().update(Mood.SAD, strong = false))
    }

    @Test
    fun `new mood has to last two pages`() {
        val hold = MoodHold()
        val pages = listOf(Mood.CALM, Mood.TENSE, Mood.CALM, Mood.TENSE, Mood.TENSE, Mood.HAPPY, Mood.TENSE)
        val expected = listOf(Mood.CALM, Mood.CALM, Mood.CALM, Mood.CALM, Mood.TENSE, Mood.TENSE, Mood.TENSE)
        assertEquals(expected, pages.map { hold.update(it, strong = false) })
    }

    @Test
    fun `strong mood takes over at once and then holds`() {
        val hold = MoodHold()
        hold.update(Mood.CALM, strong = false)
        assertEquals(Mood.ACTION, hold.update(Mood.ACTION, strong = true))
        assertEquals(Mood.ACTION, hold.update(Mood.CALM, strong = false))
        assertEquals(Mood.CALM, hold.update(Mood.CALM, strong = false))
    }
}
