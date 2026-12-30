package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class TextRepairTest {

    private val knownWords = object : KnownWordsStore {
        override fun getAll(): Set<String> = emptySet()
        override fun add(word: String) = Unit
        override fun remove(word: String) = Unit
    }
    private val words = File("src/main/assets/experience/common_words.txt").readLines()
    private val repair = TextRepair(Vocabulary(words.asSequence(), knownWords))

    @Test
    fun `letters with spaces between them become words`() {
        assertEquals("THEY ARE HERE!", repair.repair("T H E Y A R E H E R E!"))
        assertEquals("IT IS NOT YOUR FAULT", repair.repair("I T I S N O T Y O U R F A U L T"))
        assertEquals("HELP ME\nNOW", repair.repair("H E L P M E\nNOW"))
    }

    @Test
    fun `words without spaces between them are split`() {
        assertEquals("WHAT ARE YOU DOING?", repair.repair("WHATAREYOU DOING?"))
        assertEquals("I WILL GO. I DON'T CARE", repair.repair("IWILL GO. IDON'T CARE"))
    }

    @Test
    fun `letters taken for similar ones are put right`() {
        assertEquals("What are you doing? it's mine.", repair.repair("Wnat are vou d0ing? lt's rnine."))
        assertEquals("THIS IS SOMETHING", repair.repair("TH1S IS SOMETHINC"))
        assertEquals("I'M HERE. DON'T MOVE", repair.repair("IM HERE. DONT MOVE"))
    }

    @Test
    fun `names, sounds and numbers stay as they are`() {
        val texts = listOf(
            "KANEKI, TOUKA AND HINAMI",
            "YOSHIMURA OF ANTEIKU",
            "NARUTO, LUFFY, ZORO AND TANJIRO",
            "GRRR! NGH! KRSSH!",
            "THE 20TH WARD AT 5PM, B12",
            "S-RANK GHOUL",
            "I saw Mado there",
        )
        for (text in texts) assertEquals(text, repair.repair(text))
    }
}
