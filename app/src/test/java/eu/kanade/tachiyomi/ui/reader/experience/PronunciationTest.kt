package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PronunciationTest {

    @Test
    fun `only whole known words are respelled`() {
        assertEquals("Kahnekee's realizer, C C G!", Pronunciation.respell("Kaneki's realizer, CCG!"))
    }
}
