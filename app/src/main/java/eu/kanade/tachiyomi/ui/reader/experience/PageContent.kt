package eu.kanade.tachiyomi.ui.reader.experience

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * A decoded page ready to be shown panel by panel.
 *
 * @property darkness share of dark pixels, from 0 to 1.
 */
class PageContent(val bitmap: Bitmap, val panels: List<PageRect>, val darkness: Float)

/** Downloads [page] if needed, decodes it and finds its panels. */
suspend fun loadPageContent(page: ReaderPage, rightToLeft: Boolean): PageContent {
    awaitImage(page)
    return withContext(Dispatchers.Default) {
        val bitmap = decode(checkNotNull(page.stream) { "Page has no image" })
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        PageContent(
            bitmap = bitmap,
            panels = PanelDetector.detect(pixels, bitmap.width, bitmap.height, rightToLeft),
            darkness = darkness(pixels),
        )
    }
}

private suspend fun awaitImage(page: ReaderPage) = coroutineScope {
    val loader = page.chapter.pageLoader
    // Puts the page back in the queue, otherwise the old error would be taken for the result
    if (page.status is Page.State.Error) loader?.retryPage(page)
    // Some loaders stay suspended for as long as the page is wanted
    val loadJob = loader?.let { launch(Dispatchers.IO) { it.loadPage(page) } }
    try {
        val result = page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
        if (result is Page.State.Error) throw result.error
    } finally {
        loadJob?.cancel()
    }
}

private fun decode(open: () -> InputStream): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, bounds) }

    val bitmap = if (bounds.outWidth > 0) {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        open().use { BitmapFactory.decodeStream(it, null, options) }
    } else {
        null
    }
    // Formats the system can't read, such as JXL
    return bitmap ?: open().use(ImageDecoder::decode)
}

private fun sampleSize(width: Int, height: Int): Int {
    var size = 1
    while (width.toLong() * height / (size * size) > MAX_PIXELS) size *= 2
    return size
}

private fun darkness(pixels: IntArray): Float {
    val step = maxOf(1, pixels.size / DARKNESS_SAMPLES)
    val samples = pixels.indices step step
    val dark = samples.count { index ->
        val color = pixels[index]
        val brightest = maxOf((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF)
        brightest < DARK_THRESHOLD
    }
    return dark.toFloat() / samples.count()
}

private const val MAX_PIXELS = 16_000_000L
private const val DARKNESS_SAMPLES = 20_000
private const val DARK_THRESHOLD = 60
