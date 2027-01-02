package eu.kanade.tachiyomi.ui.reader.experience

import kotlinx.serialization.Serializable

/** A character of a story and the voice they were given. */
@Serializable
data class CastMember(
    val name: String,
    val gender: Gender,
    val age: Age,
    val looks: String,
    val voice: String,
    val formerNames: List<String> = emptyList(),
)

/**
 * The characters met in a story so far, each with a voice that stays theirs.
 *
 * The first of a kind get the voices that sound best. When those run out, two voices are mixed into a new one.
 */
class Cast(members: List<CastMember> = emptyList()) {

    private val cast = members.toMutableList()

    val members: List<CastMember> @Synchronized get() = cast.toList()

    /** Those met last, for the model to know them by. */
    @Synchronized
    fun known(): List<Character> {
        return cast.takeLast(MAX_KNOWN).map { Character(it.name, it.gender, it.age, it.looks) }
    }

    /** Takes in who spoke on a page. Returns whether anything about the cast changed. */
    @Synchronized
    fun meet(characters: List<Character>): Boolean {
        val before = cast.toList()
        for (character in characters) {
            if (character.name.isBlank() || character.name.equals(Director.NARRATOR, ignoreCase = true)) continue
            val byName = indexOf(character.name)
            val byFormerName = if (byName == null) character.formerName?.let(::indexOf) else null
            val index = byName ?: byFormerName
                ?: cast.size.also { cast += CastMember(character.name, Gender.UNKNOWN, character.age, "", NARRATOR) }
            val member = cast[index]
            val isRenamed = byFormerName != null
            val gender = if (member.gender == Gender.UNKNOWN) character.gender else member.gender
            cast[index] = member.copy(
                name = if (isRenamed) character.name else member.name,
                gender = gender,
                looks = member.looks.ifBlank { character.looks },
                voice = if (gender == member.gender) member.voice else freeVoice(gender, character.age),
                formerNames = if (isRenamed) member.formerNames + member.name else member.formerNames,
            )
        }
        return cast != before
    }

    /** The voice of [speaker], or the narrator's for someone not met and for no one. */
    @Synchronized
    fun voiceOf(speaker: String?): String = speaker?.let(::indexOf)?.let { cast[it].voice } ?: NARRATOR

    private fun indexOf(name: String): Int? {
        fun isName(other: String) = other.equals(name, ignoreCase = true)
        val index = cast.indexOfFirst { member -> isName(member.name) || member.formerNames.any(::isName) }
        return index.takeIf { it >= 0 }
    }

    private fun freeVoice(gender: Gender, age: Age): String {
        val (young, adult) = VOICES[gender] ?: return NARRATOR
        val voices = if (age == Age.CHILD || age == Age.YOUNG) young + adult else adult + young
        val mixes = voices.flatMapIndexed { index, voice -> voices.drop(index + 1).map { "$voice$MIXED_WITH$it" } }
        val taken = cast.map { it.voice }
        return (voices + mixes).firstOrNull { it !in taken }
            ?: voices.minBy { voice -> taken.count { it == voice } }
    }

    companion object {
        const val NARRATOR = "am_fenrir"

        /** Between the names of voices that are mixed in equal parts. */
        const val MIXED_WITH = '+'

        private const val MAX_KNOWN = 40

        /** The voices for the young and for the grown, the best of each first. */
        private val VOICES = mapOf(
            Gender.MALE to (listOf("am_puck", "am_echo", "am_liam") to listOf("am_michael", "bm_george", "am_onyx")),
            Gender.FEMALE to (listOf("af_bella", "af_aoede", "af_sky") to listOf("af_heart", "af_kore", "bf_emma")),
        )
    }
}
