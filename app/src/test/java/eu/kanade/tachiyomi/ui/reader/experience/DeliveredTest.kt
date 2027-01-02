package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeliveredTest {

    private val sampleRate = 1000
    private val click = ShortArray(300).also { it[0] = 10_000 }

    @Test
    fun `a shout is louder than talk and a whisper quieter`() {
        val talk = Delivered.shape(click, Delivery.NORMAL, sampleRate)
        val shout = Delivered.shape(click, Delivery.SHOUT, sampleRate)
        val whisper = Delivered.shape(click, Delivery.WHISPER, sampleRate)

        assertEquals(8_000, talk[0].toInt())
        assertEquals(10_000, shout[0].toInt())
        assertEquals(4_000, whisper[0].toInt())
        assertEquals(click.size, talk.size)
    }

    @Test
    fun `a thought has echoes that fade`() {
        val thought = Delivered.shape(click, Delivery.THOUGHT, sampleRate)

        assertEquals(6_000, thought[0].toInt())
        assertEquals(2_700, thought[110].toInt())
        assertEquals(1_215, thought[220].toInt())
        assertEquals(3, thought.count { it.toInt() != 0 })
        // The last echo is heard to its end
        assertEquals(click.size + 220, thought.size)
    }

    @Test
    fun `what is too loud is held at the loudest there is`() {
        val loud = ShortArray(300) { Short.MAX_VALUE }

        val thought = Delivered.shape(loud, Delivery.THOUGHT, sampleRate)

        assertTrue(thought.all { it >= 0 })
        assertEquals(Short.MAX_VALUE.toInt(), Delivered.shape(loud, Delivery.SHOUT, sampleRate)[0].toInt())
    }

    @Test
    fun `silence stays empty`() {
        assertEquals(0, Delivered.shape(ShortArray(0), Delivery.THOUGHT, sampleRate).size)
    }
}
