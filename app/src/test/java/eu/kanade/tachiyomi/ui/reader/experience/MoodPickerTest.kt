package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MoodPickerTest {

    private fun pick(vararg texts: String, darkness: Float = 0.2f, panelCount: Int = 4) =
        MoodPicker.pick(texts.toList(), darkness, panelCount)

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
    fun `slightly dark page needs silence to be tense`() {
        assertEquals(Mood.TENSE, pick("Who is it?", darkness = 0.37f))
        assertEquals(Mood.CALM, pick("So this is the shop you told me about last week.", darkness = 0.37f))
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
    fun `dark page is tense and never happy`() {
        assertEquals(Mood.TENSE, pick("I had fun, thank you. You look happy.", darkness = 0.4f))
    }

    @Test
    fun `scene keeps its mood on a page without words`() {
        val tracker = MoodTracker()
        val fight = listOf("ATTACK!!", "I'LL KILL YOU!!", "DIE!!")
        assertEquals(Mood.ACTION, tracker.next(fight, 0.2f, 4))
        assertEquals(Mood.ACTION, tracker.next(emptyList(), 0.2f, 1))
    }

    @Test
    fun `mood fades when nothing supports it any more`() {
        val tracker = MoodTracker()
        tracker.next(listOf("ATTACK!!", "I'LL KILL YOU!!", "DIE!!"), 0.2f, 4)
        val chat = listOf("Which book did you bring with you to the station this morning?")
        assertEquals(Mood.CALM, List(5) { tracker.next(chat, 0.2f, 4) }.last())
    }

    @Test
    fun `hints on several pages add up`() {
        val tracker = MoodTracker()
        val page = listOf("There is something strange about all of the people who live here.")
        assertEquals(Mood.CALM, tracker.next(page, 0.2f, 4))
        assertEquals(Mood.TENSE, List(4) { tracker.next(page, 0.2f, 4) }.last())
    }
}
