package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.roundToInt

/** A picture of few pixels: [pixels] are ARGB, row by row. */
class SmallPicture(val pixels: IntArray, val width: Int, val height: Int)

/** Makes the soft, dark copy of a page that is seen around a panel. */
object Backdrop {

    /** So few pixels along the shorter side are a blur once the copy is drawn as large as the page. */
    private const val SHORT_SIDE = 96

    /** Each pixel of the copy is the average of this many of the page each way. */
    private const val SAMPLES = 4
    private const val SMOOTHINGS = 2

    /** Dark enough for the panel in front to stand out. */
    private const val BRIGHTNESS = 0.45f
    private const val CHANNELS = 3

    fun of(pixels: IntArray, width: Int, height: Int): SmallPicture {
        val scale = SHORT_SIDE.toFloat() / minOf(width, height)
        val smallWidth = (width * scale).roundToInt().coerceIn(1, width)
        val smallHeight = (height * scale).roundToInt().coerceIn(1, height)

        var shades = IntArray(smallWidth * smallHeight * CHANNELS)
        for (row in 0..<smallHeight) {
            for (column in 0..<smallWidth) {
                val sums = IntArray(CHANNELS)
                for (sample in 0..<SAMPLES * SAMPLES) {
                    val across = (sample % SAMPLES + 0.5f) / SAMPLES
                    val down = (sample / SAMPLES + 0.5f) / SAMPLES
                    val x = ((column + across) * width / smallWidth).toInt().coerceAtMost(width - 1)
                    val y = ((row + down) * height / smallHeight).toInt().coerceAtMost(height - 1)
                    val color = pixels[y * width + x]
                    for (channel in 0..<CHANNELS) sums[channel] += (color shr (channel * 8)) and 0xFF
                }
                val cell = (row * smallWidth + column) * CHANNELS
                for (channel in 0..<CHANNELS) shades[cell + channel] = sums[channel] / (SAMPLES * SAMPLES)
            }
        }
        repeat(SMOOTHINGS) { shades = smoothed(shades, smallWidth, smallHeight) }

        val dark = IntArray(smallWidth * smallHeight) { index ->
            var color = 0xFF shl 24
            for (channel in 0..<CHANNELS) {
                val shade = (shades[index * CHANNELS + channel] * BRIGHTNESS).roundToInt()
                color = color or (shade shl (channel * 8))
            }
            color
        }
        return SmallPicture(dark, smallWidth, smallHeight)
    }

    /** Each pixel becomes the average of itself and those around it. */
    private fun smoothed(shades: IntArray, width: Int, height: Int): IntArray {
        return IntArray(shades.size) { index ->
            val channel = index % CHANNELS
            val column = index / CHANNELS % width
            val row = index / CHANNELS / width
            var sum = 0
            var count = 0
            for (y in maxOf(0, row - 1)..minOf(height - 1, row + 1)) {
                for (x in maxOf(0, column - 1)..minOf(width - 1, column + 1)) {
                    sum += shades[(y * width + x) * CHANNELS + channel]
                    count++
                }
            }
            sum / count
        }
    }
}
