package eu.kanade.tachiyomi.ui.reader.experience

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Writes what the Gemini API is asked about a page and reads what it answers. */
object DirectorAnswer {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        // The model leaves out or nulls what it doesn't know
        coerceInputValues = true
    }

    /** The body of a request about a page, which is given as a JPEG in Base64. */
    fun request(prompt: String, jpeg: String): String {
        val body = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    putJsonArray("parts") {
                        addJsonObject {
                            putJsonObject("inline_data") {
                                put("mime_type", "image/jpeg")
                                put("data", jpeg)
                            }
                        }
                        addJsonObject { put("text", prompt) }
                    }
                }
            }
        }
        return body.toString()
    }

    /** What the model wrote in the API's [reply], or null if it wrote nothing. */
    fun text(reply: String): String? {
        val parts = try {
            json.decodeFromString<Reply>(reply).candidates.firstOrNull()?.content?.parts.orEmpty()
        } catch (_: SerializationException) {
            return null
        }
        return parts.filterNot { it.thought }.mapNotNull { it.text }.joinToString("").takeIf { it.isNotBlank() }
    }

    /** What the model's [answer] says about a page of [width] by [height], or null if it says nothing of use. */
    fun read(answer: String, width: Int, height: Int): PageDirection? {
        // The model may put the JSON in a code block or explain it
        val start = answer.indexOf('{')
        val end = answer.lastIndexOf('}')
        if (start < 0 || end < start) return null
        val page = try {
            json.decodeFromString<Page>(answer.substring(start, end + 1))
        } catch (_: SerializationException) {
            return null
        }
        val direction = PageDirection(
            panels = page.panels.mapNotNull { Director.toRect(it.box, width, height) },
            lines = page.lines.filter { it.text.isNotBlank() }.map { line ->
                DirectedLine(
                    text = line.text.trim(),
                    speaker = line.speaker.trim().ifEmpty { Director.NARRATOR },
                    bounds = Director.toRect(line.box, width, height),
                    delivery = Delivery.entries.firstOrNull { it.name.equals(line.how, ignoreCase = true) }
                        ?: Delivery.NORMAL,
                )
            },
            characters = page.characters.map { person ->
                Character(
                    name = person.name.trim(),
                    gender = Gender.entries.firstOrNull { it.name.equals(person.gender, ignoreCase = true) }
                        ?: Gender.UNKNOWN,
                    age = Age.entries.firstOrNull { it.name.equals(person.age, ignoreCase = true) } ?: Age.ADULT,
                    looks = person.looks.trim(),
                    formerName = person.was?.trim()?.takeIf { it.isNotEmpty() },
                    pitch = Pitch.entries.firstOrNull { it.name.equals(person.voice, ignoreCase = true) }
                        ?: Pitch.MEDIUM,
                )
            },
        )
        return direction.takeIf { it.panels.isNotEmpty() || it.lines.isNotEmpty() }
    }

    @Serializable
    private class Reply(val candidates: List<Candidate> = emptyList())

    @Serializable
    private class Candidate(val content: Content? = null)

    @Serializable
    private class Content(val parts: List<Part> = emptyList())

    @Serializable
    private class Part(val text: String? = null, val thought: Boolean = false)

    @Serializable
    private class Page(
        val panels: List<Box> = emptyList(),
        val lines: List<Line> = emptyList(),
        val characters: List<Person> = emptyList(),
    )

    @Serializable
    private class Box(@SerialName("box_2d") val box: List<Float> = emptyList())

    @Serializable
    private class Line(
        @SerialName("box_2d") val box: List<Float> = emptyList(),
        val text: String = "",
        val speaker: String = "",
        val how: String = "",
    )

    @Serializable
    private class Person(
        val name: String = "",
        val was: String? = null,
        val gender: String = "",
        val age: String = "",
        val voice: String = "",
        val looks: String = "",
    )
}
