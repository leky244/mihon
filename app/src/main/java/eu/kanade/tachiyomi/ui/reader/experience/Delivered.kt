package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.roundToInt

/** Shapes speech to the way a line is said. */
object Delivered {

    /** How long after the voice each echo of a thought comes, and how much quieter each is than the one before. */
    private const val ECHO_SECONDS = 0.11f
    private const val ECHO_STRENGTH = 0.45f
    private const val ECHOES = 2

    /** [samples] as loud as [delivery] asks, with a fading echo behind what is only thought. */
    fun shape(samples: ShortArray, delivery: Delivery, sampleRate: Int): ShortArray {
        if (samples.isEmpty()) return samples
        val echoes = if (delivery == Delivery.THOUGHT) ECHOES else 0
        val delay = (ECHO_SECONDS * sampleRate).toInt()
        val shaped = FloatArray(samples.size + delay * echoes)
        for (index in samples.indices) {
            var strength = 1f
            for (echo in 0..echoes) {
                shaped[index + delay * echo] += samples[index] * strength
                strength *= ECHO_STRENGTH
            }
        }
        return ShortArray(shaped.size) { index ->
            val loud = (shaped[index] * delivery.volume).roundToInt()
            loud.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}
