package eu.kanade.tachiyomi.ui.reader.experience

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DirectorAnswerTest {

    private val answer = """
        {
          "panels": [{"box_2d": [0, 500, 500, 1000]}, {"box_2d": [0, 0, 500, 500]}, {"box_2d": [1, 2]}],
          "lines": [
            {"box_2d": [100, 600, 200, 900], "text": " Where were you? ", "speaker": "Touka", "how": "Shout"},
            {"box_2d": null, "text": "It was raining that night.", "speaker": "", "how": "sung"},
            {"text": "  ", "speaker": "Kaneki"}
          ],
          "characters": [
            {"name": "Touka", "gender": "Female", "age": "young", "voice": "HIGH", "looks": "short dark hair"},
            {"name": "Nishio", "was": "Man with glasses", "gender": "male", "age": null, "looks": "glasses"},
            {"name": "Shadow", "gender": "none", "age": "ancient"}
          ],
          "mood": "tense"
        }
    """.trimIndent()

    private fun reply(vararg parts: String): String {
        val written = parts.joinToString(",")
        return """{"candidates":[{"content":{"role":"model","parts":[$written]}}],"usageMetadata":{}}"""
    }

    @Test
    fun `a request holds the page and the question`() {
        val request = Json.parseToJsonElement(DirectorAnswer.request("Who speaks?", "aGVsbG8="))

        val parts = request.jsonObject.getValue("contents").jsonArray.single().jsonObject.getValue("parts").jsonArray
        val image = parts[0].jsonObject.getValue("inline_data").jsonObject
        assertEquals("image/jpeg", image.getValue("mime_type").jsonPrimitive.content)
        assertEquals("aGVsbG8=", image.getValue("data").jsonPrimitive.content)
        assertEquals("Who speaks?", parts[1].jsonObject.getValue("text").jsonPrimitive.content)
    }

    @Test
    fun `what the model wrote is put together without its thoughts`() {
        val text = DirectorAnswer.text(
            reply("""{"text":"Let me look.","thought":true}""", """{"text":"{\"panels\""}""", """{"text":":[]}"}"""),
        )

        assertEquals("""{"panels":[]}""", text)
    }

    @Test
    fun `a reply without words gives nothing`() {
        assertNull(DirectorAnswer.text("""{"candidates":[]}"""))
        assertNull(DirectorAnswer.text("""{"promptFeedback":{"blockReason":"OTHER"}}"""))
        assertNull(DirectorAnswer.text(reply("""{"text":" "}""")))
        assertNull(DirectorAnswer.text("<html>Bad gateway</html>"))
    }

    @Test
    fun `panels are placed on the page in the order they were given`() {
        val direction = DirectorAnswer.read(answer, width = 800, height = 1200)!!

        assertEquals(listOf(PageRect(400, 0, 800, 600), PageRect(0, 0, 400, 600)), direction.panels)
    }

    @Test
    fun `lines keep their speaker and how they are said, and those without a speaker are the narrator's`() {
        val direction = DirectorAnswer.read(answer, width = 800, height = 1200)!!

        val expected = listOf(
            DirectedLine("Where were you?", "Touka", PageRect(480, 120, 720, 240), Delivery.SHOUT),
            DirectedLine("It was raining that night.", Director.NARRATOR, null),
        )
        assertEquals(expected, direction.lines)
    }

    @Test
    fun `characters are read with what is known of them`() {
        val direction = DirectorAnswer.read(answer, width = 800, height = 1200)!!

        val expected = listOf(
            Character("Touka", Gender.FEMALE, Age.YOUNG, "short dark hair", pitch = Pitch.HIGH),
            Character("Nishio", Gender.MALE, Age.ADULT, "glasses", formerName = "Man with glasses"),
            Character("Shadow", Gender.UNKNOWN, Age.ADULT, ""),
        )
        assertEquals(expected, direction.characters)
    }

    @Test
    fun `an answer in a code block is read`() {
        val direction = DirectorAnswer.read("Here it is:\n```json\n$answer\n```", width = 800, height = 1200)!!

        assertEquals(2, direction.panels.size)
    }

    @Test
    fun `an answer that says nothing of the page gives nothing`() {
        assertNull(DirectorAnswer.read("I can't read this page.", width = 800, height = 1200))
        assertNull(DirectorAnswer.read("""{"panels": "none"}""", width = 800, height = 1200))
        assertNull(DirectorAnswer.read("""{"panels": [], "lines": []}""", width = 800, height = 1200))
    }
}
