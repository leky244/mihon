package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class PhonemizerTest {

    private val phonemizer = Phonemizer(File("src/main/assets/experience/voice/pronunciation_en_us.tsv").readBytes())

    @Test
    fun `sentence is read from the dictionary`() {
        val phonemes = phonemizer.phonemize("I only wanted a quiet cup of coffee.")
        assertEquals("ˌI ˈOnli wˈɑntᵻd ɐ kwˈIət kˈʌp ʌv kˈɔfi.", phonemes)
    }

    @Test
    fun `small words depend on the next sound`() {
        assertEquals("ðə wˈɪndO", phonemizer.phonemize("the window"))
        assertEquals("ði ˈɛnd", phonemizer.phonemize("the end"))
        assertEquals("tə ɹˈʌn", phonemizer.phonemize("to run"))
    }

    @Test
    fun `first and last words of the dictionary are found`() {
        val dictionary = Phonemizer("ab\tx\nabc\ty\nb\tz\n".toByteArray())
        assertEquals("x y", dictionary.phonemize("ab abc"))
    }

    @Test
    fun `names are read as Japanese`() {
        assertEquals("kˈɑnɛki", phonemizer.phonemize("Kaneki"))
        assertEquals("tˌɑkɑhˈɑʃi", phonemizer.phonemize("Takahashi"))
        assertEquals("nˈitɑ", phonemizer.phonemize("Nitta"))
        assertEquals("ʃˈinʤi", phonemizer.phonemize("Shinji"))
    }

    @Test
    fun `Hide is a name only when spoken to`() {
        assertEquals("hˈidA, wˈAt!", phonemizer.phonemize("Hide, wait!"))
        assertEquals("ɹˈʌn ænd hˈId!", phonemizer.phonemize("Run and hide!"))
    }

    @Test
    fun `endings and stretched words are understood`() {
        assertEquals("ɡˈulz", phonemizer.phonemize("ghouls"))
        assertEquals("ɹˈidɪŋ", phonemizer.phonemize("readin'"))
        assertEquals("nˈOː!", phonemizer.phonemize("Nooooo!"))
    }

    @Test
    fun `growls are not spelled out but acronyms are`() {
        assertEquals("ɡˈɜɹː! ˈʌŋ! kˈɜɹʃ!", phonemizer.phonemize("GRRR! Nngh! Krrsh!"))
        assertEquals("sˌisˌiʤˈi", phonemizer.phonemize("CCG"))
        assertEquals("ˌɛfbˌiˈI", phonemizer.phonemize("FBI"))
        assertEquals("ði ˌɑɹˌɛskˈA", phonemizer.phonemize("the RSK"))
    }

    @Test
    fun `words with two pronunciations depend on their neighbours`() {
        assertEquals("ju lˈɪv hˈɪɹ", phonemizer.phonemize("You live here"))
        assertEquals("klˈOz ðə dˈɔɹ", phonemizer.phonemize("Close the door"))
        assertEquals("ɪts klˈOs", phonemizer.phonemize("It's close"))
        assertEquals("ˌIv ɹˈɛd ɪt", phonemizer.phonemize("I've read it"))
        assertEquals("nˈO jˈus", phonemizer.phonemize("No use"))
    }

    @Test
    fun `rare contractions are said as one word`() {
        assertEquals("kʊdəv", phonemizer.phonemize("could've"))
        assertEquals("ðɛɹd", phonemizer.phonemize("there'd"))
        assertEquals("ðætəl", phonemizer.phonemize("that'll"))
    }

    @Test
    fun `numbers are said in words`() {
        val words = phonemizer.phonemize("one thousand two hundred thirty four")
        assertEquals(words, phonemizer.phonemize("1,234"))
        assertEquals(phonemizer.phonemize("the twentieth ward"), phonemizer.phonemize("the 20th ward"))
    }

    @Test
    fun `title does not end the sentence`() {
        assertEquals(phonemizer.phonemize("Mister Smith"), phonemizer.phonemize("Mr. Smith"))
    }

    @Test
    fun `unknown words still get a sound`() {
        for (word in listOf("glimmerbane", "xqz", "thraxton", "brrr", "e", "zz")) {
            assert(phonemizer.phonemize(word).any { it.isLetter() }) { word }
        }
        assertEquals("", phonemizer.phonemize(""))
    }
}
