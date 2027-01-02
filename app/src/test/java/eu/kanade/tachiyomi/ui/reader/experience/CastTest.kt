package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CastTest {

    private fun man(
        name: String,
        age: Age = Age.ADULT,
        pitch: Pitch = Pitch.MEDIUM,
        formerName: String? = null,
    ): Character {
        return Character(name, Gender.MALE, age, "looks of $name", formerName, pitch)
    }

    private fun woman(name: String, age: Age = Age.ADULT, pitch: Pitch = Pitch.MEDIUM): Character {
        return Character(name, Gender.FEMALE, age, "looks of $name", pitch = pitch)
    }

    @Test
    fun `a character gets a voice as low or high as they would sound`() {
        val cast = Cast()

        cast.meet(listOf(man("Amon", pitch = Pitch.LOW), man("Yoshimura", Age.OLD), man("Nishio", pitch = Pitch.HIGH)))
        cast.meet(listOf(woman("Rize", pitch = Pitch.LOW), woman("Ryouko"), woman("Itori", pitch = Pitch.HIGH)))

        assertEquals("am_onyx", cast.voiceOf("Amon"))
        assertEquals("am_michael", cast.voiceOf("Yoshimura"))
        assertEquals("bm_george", cast.voiceOf("Nishio"))
        assertEquals("af_alloy", cast.voiceOf("Rize"))
        assertEquals("bf_emma", cast.voiceOf("Ryouko"))
        assertEquals("af_bella", cast.voiceOf("Itori"))
    }

    @Test
    fun `the young get the livelier voices and children the high ones`() {
        val cast = Cast()

        cast.meet(listOf(man("Kaneki", Age.YOUNG), woman("Touka", Age.YOUNG), woman("Hinami", Age.CHILD, Pitch.LOW)))

        assertEquals("am_puck", cast.voiceOf("Kaneki"))
        assertEquals("af_aoede", cast.voiceOf("Touka"))
        assertEquals("af_heart", cast.voiceOf("Hinami"))
    }

    @Test
    fun `a voice stays with its character`() {
        val cast = Cast()
        cast.meet(listOf(man("Kaneki", Age.YOUNG)))

        cast.meet(listOf(man("Hide", Age.YOUNG), man("KANEKI", Age.ADULT, Pitch.LOW)))

        assertEquals("am_puck", cast.voiceOf("kaneki"))
        assertEquals("am_liam", cast.voiceOf("Hide"))
    }

    @Test
    fun `the narrator and strangers speak in the narrator's voice`() {
        val cast = Cast()

        val changed = cast.meet(
            listOf(Character("Narrator", Gender.MALE, Age.ADULT, ""), Character(" ", Gender.MALE, Age.ADULT, "")),
        )

        assertFalse(changed)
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

        assertEquals("bf_emma", cast.voiceOf("Masked figure"))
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
        cast.meet(listOf(man("Man with glasses")))
        assertEquals(listOf("Nishio", "Waiter"), cast.members.map { it.name })
        assertEquals(voice, cast.voiceOf("Man with glasses"))
        assertEquals("Nishio", cast.known().first().name)
    }

    @Test
    fun `the nearest voices go first and are mixed once each has been given`() {
        val cast = Cast()

        cast.meet((1..9).map { man("Man $it") })

        val voices = (1..9).map { cast.voiceOf("Man $it") }
        val nearest = listOf("am_michael", "am_echo", "am_puck", "am_liam")
        val others = listOf("am_onyx", "bm_lewis", "bm_george", "am_eric")
        assertEquals(nearest + others + "am_michael+am_echo", voices)
    }

    @Test
    fun `the user's choice of a voice stays`() {
        val cast = Cast()
        cast.meet(listOf(man("Kaneki", Age.YOUNG), man("Hide", Age.YOUNG)))

        cast.choose("kaneki", "am_liam")
        cast.choose("Nobody", "am_onyx")
        cast.meet(listOf(man("Kaneki", Age.YOUNG)))

        assertEquals("am_liam", cast.voiceOf("Kaneki"))
        assertEquals("am_liam", cast.voiceOf("Hide"))
        assertEquals(2, cast.members.size)
    }

    @Test
    fun `those who speak on more pages have appeared more`() {
        val cast = Cast()

        cast.meet(listOf(man("Kaneki"), man("Hide")))
        cast.meet(listOf(man("Kaneki")))

        assertEquals(mapOf("Kaneki" to 2, "Hide" to 1), cast.members.associate { it.name to it.appearances })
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
