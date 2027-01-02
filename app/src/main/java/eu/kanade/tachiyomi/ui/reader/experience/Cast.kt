package eu.kanade.tachiyomi.ui.reader.experience

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * A voice that comes with the app.
 *
 * @property isLively whether it rises and falls a lot as it speaks, which suits the young.
 */
data class Voice(val name: String, val gender: Gender, val pitch: Pitch, val isLively: Boolean)

/**
 * A character of a story and the voice they were given.
 *
 * @property appearances on how many pages they have spoken, which tells the main characters from the rest.
 */
@Serializable
data class CastMember(
    val name: String,
    val gender: Gender,
    val age: Age,
    val looks: String,
    val voice: String,
    val formerNames: List<String> = emptyList(),
    val appearances: Int = 0,
)

/**
 * The characters met in a story so far, each with a voice that stays theirs.
 *
 * A character gets the voice nearest to how low or high they would sound that nobody has yet. When those of their
 * gender run out, two voices are mixed into a new one.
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
            val voice = if (gender == member.gender) {
                member.voice
            } else {
                freeVoice(gender, character.age, character.pitch)
            }
            cast[index] = member.copy(
                name = if (isRenamed) character.name else member.name,
                gender = gender,
                looks = member.looks.ifBlank { character.looks },
                voice = voice,
                formerNames = if (isRenamed) member.formerNames + member.name else member.formerNames,
                appearances = member.appearances + 1,
            )
        }
        return cast != before
    }

    /** Gives the character called [name] a [voice] of the user's choice, whoever else has it. */
    @Synchronized
    fun choose(name: String, voice: String) {
        val index = indexOf(name) ?: return
        cast[index] = cast[index].copy(voice = voice)
    }

    /** The voice of [speaker], or the narrator's for someone not met and for no one. */
    @Synchronized
    fun voiceOf(speaker: String?): String = speaker?.let(::indexOf)?.let { cast[it].voice } ?: NARRATOR

    private fun indexOf(name: String): Int? {
        fun isName(other: String) = other.equals(name, ignoreCase = true)
        val index = cast.indexOfFirst { member -> isName(member.name) || member.formerNames.any(::isName) }
        return index.takeIf { it >= 0 }
    }

    private fun freeVoice(gender: Gender, age: Age, pitch: Pitch): String {
        val wantedPitch = if (age == Age.CHILD) Pitch.HIGH else pitch
        val wantsLively = age == Age.CHILD || age == Age.YOUNG
        // The sort keeps the better of two equally fitting voices first
        val voices = VOICES
            .filter { it.gender == gender }
            .sortedWith(
                compareBy<Voice> { abs(it.pitch.ordinal - wantedPitch.ordinal) }.thenBy { it.isLively != wantsLively },
            )
            .map { it.name }
        if (voices.isEmpty()) return NARRATOR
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

        /**
         * The voices characters are cast from, the better sounding of a kind first.
         *
         * Their pitch and liveliness were measured on one sentence said by each: at how many hertz it speaks and how
         * far that rises and falls. Men are low under 108 Hz and high from 135 Hz, women under 160 Hz and from 190 Hz.
         * A voice is lively if it rises and falls by 80 Hz or more.
         */
        val VOICES = listOf(
            Voice("am_onyx", Gender.MALE, Pitch.LOW, isLively = false),
            Voice("bm_lewis", Gender.MALE, Pitch.LOW, isLively = false),
            Voice("am_michael", Gender.MALE, Pitch.MEDIUM, isLively = false),
            Voice("am_puck", Gender.MALE, Pitch.MEDIUM, isLively = true),
            Voice("am_echo", Gender.MALE, Pitch.MEDIUM, isLively = false),
            Voice("am_liam", Gender.MALE, Pitch.MEDIUM, isLively = true),
            Voice("bm_george", Gender.MALE, Pitch.HIGH, isLively = false),
            Voice("am_eric", Gender.MALE, Pitch.HIGH, isLively = true),
            Voice("af_kore", Gender.FEMALE, Pitch.LOW, isLively = true),
            Voice("af_alloy", Gender.FEMALE, Pitch.LOW, isLively = false),
            Voice("af_sky", Gender.FEMALE, Pitch.LOW, isLively = true),
            Voice("bf_emma", Gender.FEMALE, Pitch.MEDIUM, isLively = false),
            Voice("af_aoede", Gender.FEMALE, Pitch.MEDIUM, isLively = true),
            Voice("af_nova", Gender.FEMALE, Pitch.MEDIUM, isLively = false),
            Voice("af_heart", Gender.FEMALE, Pitch.HIGH, isLively = true),
            Voice("af_bella", Gender.FEMALE, Pitch.HIGH, isLively = false),
            Voice("af_sarah", Gender.FEMALE, Pitch.HIGH, isLively = true),
            Voice("bf_alice", Gender.FEMALE, Pitch.HIGH, isLively = true),
        )
    }
}
