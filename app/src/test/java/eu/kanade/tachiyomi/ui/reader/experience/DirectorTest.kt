package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DirectorTest {

    private fun bubble(text: String, left: Int = 0, top: Int = 0): SpeechBubble {
        return SpeechBubble(text, PageRect(left, top, left + 100, top + 100))
    }

    private fun line(text: String, speaker: String, left: Int? = null, top: Int = 0): DirectedLine {
        return DirectedLine(text, speaker, left?.let { PageRect(it, top, it + 100, top + 100) })
    }

    private fun speakers(bubbles: List<SpeechBubble>, vararg lines: DirectedLine): List<String?> {
        return Director.attribute(listOf(bubbles), lines.toList()).single().map { it.speaker }
    }

    @Test
    fun `the prompt names the manga and the way it is read`() {
        val prompt = Director.prompt("Tokyo Ghoul", rightToLeft = true, known = emptyList())

        assertTrue("\"Tokyo Ghoul\"" in prompt)
        assertTrue("right to left" in prompt)
        assertFalse("Characters met so far" in prompt)
        assertTrue("left to right" in Director.prompt("Tokyo Ghoul", rightToLeft = false, known = emptyList()))
    }

    @Test
    fun `the prompt lists the characters met so far`() {
        val known = listOf(Character("Kaneki", Gender.MALE, Age.YOUNG, "black hair, eyepatch"))

        val prompt = Director.prompt("Tokyo Ghoul", rightToLeft = true, known = known)

        assertTrue("- Kaneki: male, young, black hair, eyepatch" in prompt)
    }

    @Test
    fun `a box is placed on the page from its top and left`() {
        val rect = Director.toRect(listOf(100f, 250f, 500f, 750f), width = 800, height = 1200)

        assertEquals(PageRect(left = 200, top = 120, right = 600, bottom = 600), rect)
    }

    @Test
    fun `a box stays on the page`() {
        val rect = Director.toRect(listOf(-20f, 900f, 400f, 1100f), width = 800, height = 1200)

        assertEquals(PageRect(left = 720, top = 0, right = 800, bottom = 480), rect)
    }

    @Test
    fun `what is not a box is left out`() {
        assertNull(Director.toRect(listOf(100f, 250f, 500f), width = 800, height = 1200))
        assertNull(Director.toRect(listOf(500f, 250f, 500f, 750f), width = 800, height = 1200))
        assertNull(Director.toRect(listOf(100f, 750f, 500f, 250f), width = 800, height = 1200))
    }

    @Test
    fun `panels follow the order of the model`() {
        val top = PageRect(0, 0, 800, 400)
        val left = PageRect(0, 400, 400, 1200)
        val right = PageRect(400, 400, 800, 1200)
        val directed = listOf(PageRect(10, 390, 410, 1190), PageRect(5, 5, 790, 395), PageRect(405, 410, 795, 1195))

        assertEquals(listOf(left, top, right), Director.order(listOf(top, right, left), directed))
    }

    @Test
    fun `a panel the model did not see stays behind the one before it`() {
        val top = PageRect(0, 0, 800, 400)
        val inset = PageRect(600, 300, 800, 500)
        val bottom = PageRect(0, 400, 800, 1200)
        val directed = listOf(PageRect(0, 500, 600, 1200), PageRect(0, 0, 550, 290))

        assertEquals(listOf(bottom, top, inset), Director.order(listOf(top, inset, bottom), directed))
    }

    @Test
    fun `panels of one picture to the model keep their order`() {
        val first = PageRect(0, 0, 400, 400)
        val second = PageRect(400, 0, 800, 400)
        val third = PageRect(0, 400, 800, 1200)
        val directed = listOf(PageRect(0, 400, 800, 1200), PageRect(0, 0, 800, 400))

        assertEquals(listOf(third, first, second), Director.order(listOf(first, second, third), directed))
    }

    @Test
    fun `a bubble is said by whoever says the same words`() {
        val bubbles = listOf(bubble("Where were you last night?"), bubble("I was at home."))

        val speakers = speakers(bubbles, line("I was at home.", "Kaneki"), line("WHERE WERE YOU LAST NIGHT?", "Touka"))

        assertEquals(listOf("Touka", "Kaneki"), speakers)
    }

    @Test
    fun `words read a little differently still match`() {
        val bubbles = listOf(bubble("I cant belive you ate it all."))

        assertEquals(listOf("Hide"), speakers(bubbles, line("I can't believe you ate it all.", "Hide")))
    }

    @Test
    fun `the same words are told apart by where they are`() {
        val bubbles = listOf(bubble("What?", left = 500), bubble("What?", left = 0))

        val speakers = speakers(bubbles, line("What?", "Kaneki", left = 0), line("What?", "Touka", left = 500))

        assertEquals(listOf("Touka", "Kaneki"), speakers)
    }

    @Test
    fun `marks alone match only in the same place`() {
        val bubbles = listOf(bubble("...!", left = 0), bubble("!?", left = 500))

        assertEquals(listOf("Kaneki", null), speakers(bubbles, line("...!", "Kaneki", left = 0), line("!?", "Touka")))
    }

    @Test
    fun `a bubble is said the way its line is`() {
        val bubbles = listOf(listOf(bubble("Get out!"), bubble("Why me..."), bubble("Chapter 12")))
        val lines = listOf(
            line("GET OUT!", "Touka").copy(delivery = Delivery.SHOUT),
            line("Why me...", "Kaneki").copy(delivery = Delivery.THOUGHT),
        )

        val deliveries = Director.attribute(bubbles, lines).single().map { it.delivery }

        assertEquals(listOf(Delivery.SHOUT, Delivery.THOUGHT, Delivery.NORMAL), deliveries)
    }

    @Test
    fun `a bubble that is no line of the model has no speaker`() {
        val bubbles = listOf(bubble("Good morning."), bubble("Chapter 12"))

        assertEquals(listOf("Kaneki", null), speakers(bubbles, line("Good morning.", "Kaneki")))
    }

    @Test
    fun `both parts of a bubble read in two have its speaker`() {
        val bubbles = listOf(bubble("I never wanted any of this"), bubble("to happen to you"))

        val speakers = speakers(bubbles, line("I never wanted any of this to happen to you", "Kaneki"))

        assertEquals(listOf("Kaneki", "Kaneki"), speakers)
    }

    @Test
    fun `bubbles stay in their panels`() {
        val panels = listOf(listOf(bubble("Good morning.")), emptyList(), listOf(bubble("Is it?")))

        val attributed = Director.attribute(panels, listOf(line("Is it?", "Touka"), line("Good morning.", "Kaneki")))

        val speakers = attributed.map { panel -> panel.map { it.speaker } }
        assertEquals(listOf(listOf("Kaneki"), emptyList(), listOf("Touka")), speakers)
    }
}
