package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CastTest {

    private fun man(name: String, age: Age = Age.ADULT, formerName: String? = null): Character {
        return Character(name, Gender.MALE, age, "looks of $name", formerName)
    }

    private fun woman(name: String, age: Age = Age.ADULT) = Character(name, Gender.FEMALE, age, "looks of $name")

    @Test
    fun `the first of a kind get the best voice of that kind`() {
        val cast = Cast()

        cast.meet(
            listOf(man("Kaneki", Age.YOUNG), woman("Touka", Age.YOUNG), man("Yoshimura", Age.OLD), woman("Ryouko")),
        )

        assertEquals("am_puck", cast.voiceOf("Kaneki"))
        assertEquals("af_bella", cast.voiceOf("Touka"))
        assertEquals("am_michael", cast.voiceOf("Yoshimura"))
        assertEquals("af_heart", cast.voiceOf("Ryouko"))
    }

    @Test
    fun `a voice stays with its character`() {
        val cast = Cast()
        cast.meet(listOf(man("Kaneki", Age.YOUNG)))

        val changed = cast.meet(listOf(man("Hide", Age.YOUNG), man("KANEKI", Age.ADULT)))

        assertTrue(changed)
        assertEquals("am_puck", cast.voiceOf("kaneki"))
        assertEquals("am_echo", cast.voiceOf("Hide"))
        assertFalse(cast.meet(listOf(man("Hide"), man("Kaneki"))))
    }

    @Test
    fun `the narrator and strangers speak in the narrator's voice`() {
        val cast = Cast()

        cast.meet(listOf(Character("Narrator", Gender.MALE, Age.ADULT, ""), Character(" ", Gender.MALE, Age.ADULT, "")))

        assertTrue(cast.members.isEmpty())
        assertEquals(Cast.NARRATOR, cast.voiceOf("Narrator"))
        assertEquals(Cast.NARRATOR, cast.voiceOf("Someone else"))
        assertEquals(Cast.NARRATOR, cast.voiceOf(null))
    }

    @Test
    fun `someone of unknown gender gets a voice once it shows`() {
        val cast = Cast()
        cast.meet(listOf(Character("Masked figure", Gender.UNKNOWN, Age.ADULT, "mask")))
        assertEquals(Cast.NARRATOR, cast.voiceOf("Masked figure"))

        cast.meet(listOf(woman("Masked figure")))

        assertEquals("af_heart", cast.voiceOf("Masked figure"))
    }

    @Test
    fun `a character keeps their voice under their real name`() {
        val cast = Cast()
        cast.meet(listOf(man("Man with glasses"), man("Waiter")))
        val voice = cast.voiceOf("Man with glasses")

        cast.meet(listOf(man("Nishio", formerName = "Man with glasses")))

        assertEquals(voice, cast.voiceOf("Nishio"))
        assertEquals(listOf("Nishio", "Waiter"), cast.members.map { it.name })
        // A page read before the name came up still says the description
        assertFalse(cast.meet(listOf(man("Man with glasses"))))
        assertEquals(voice, cast.voiceOf("Man with glasses"))
        assertEquals("Nishio", cast.known().first().name)
    }

    @Test
    fun `voices are mixed once each has been given`() {
        val cast = Cast()

        cast.meet((1..9).map { man("Man $it") })

        val voices = (1..9).map { cast.voiceOf("Man $it") }
        assertEquals(listOf("am_michael", "bm_george", "am_onyx", "am_puck", "am_echo", "am_liam"), voices.take(6))
        assertEquals(listOf("am_michael+bm_george", "am_michael+am_onyx", "am_michael+am_puck"), voices.drop(6))
        assertEquals(9, voices.distinct().size)
    }

    @Test
    fun `a cast comes back as it was kept`() {
        val first = Cast()
        first.meet(listOf(man("Kaneki", Age.YOUNG), woman("Touka", Age.YOUNG)))

        val second = Cast(first.members)
        second.meet(listOf(man("Hide", Age.YOUNG)))

        assertEquals("am_puck", second.voiceOf("Kaneki"))
        assertNotEquals("am_puck", second.voiceOf("Hide"))
        assertEquals(listOf("Kaneki", "Touka", "Hide"), second.known().map { it.name })
    }
}
