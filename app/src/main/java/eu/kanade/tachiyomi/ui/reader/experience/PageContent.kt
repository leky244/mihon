package eu.kanade.tachiyomi.ui.reader.experience

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.ImageDecoder
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.InputStream
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A decoded page ready to be shown panel by panel.
 *
 * @property darkness share of dark pixels, from 0 to 1.
 * @property backdrop a small, soft and dark copy of the page to show around a panel.
 * @property direction what the director made of the page, or null without one.
 */
class PageContent(
    val bitmap: Bitmap,
    val backdrop: Bitmap,
    val panels: List<PageRect>,
    val darkness: Float,
    val direction: PageDirection?,
)

/**
 * Downloads [page] if needed, decodes it and finds its panels. Pages loaded [ahead] can take longer.
 *
 * @param director reads the page as well if there is one, which is waited for a while.
 */
suspend fun loadPageContent(
    page: ReaderPage,
    rightToLeft: Boolean,
    panelFinder: PanelFinder,
    director: DirectorClient?,
    ahead: Boolean,
): PageContent {
    awaitImage(page)
    return withContext(Dispatchers.Default) {
        val bitmap = decode(checkNotNull(page.stream) { "Page has no image" })
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        // Started first, as it takes the longest
        val directing = director?.takeUnless { PanelDetector.isStrip(width, height) }?.start(bitmap, rightToLeft)
        val found = findPanels(bitmap, pixels, rightToLeft, panelFinder, if (ahead) 10.seconds else 1.5.seconds)
        val direction = directing?.let { awaitDirection(it, if (ahead) 60.seconds else 12.seconds) }
        val directed = direction?.panels.orEmpty()
        val panels = if (directed.isEmpty()) {
            found
        } else {
            // The director knows which panels there are, the device where exactly their borders run
            val seen = DetectedPanels(panels = directed, texts = emptyList())
            val combined = PanelBoxes.combine(seen, found, width, height) { hasContent(pixels, width, it) }
            Director.order(PanelDetector.sort(combined, width, height, rightToLeft), directed)
        }
        val soft = Backdrop.of(pixels, width, height)
        PageContent(
            bitmap = bitmap,
            backdrop = Bitmap.createBitmap(soft.pixels, soft.width, soft.height, Bitmap.Config.ARGB_8888),
            panels = panels,
            darkness = darkness(pixels),
            direction = direction,
        )
    }
}

/** What the director made of the page, or null if that takes longer than [maxWait] or fails. */
private suspend fun awaitDirection(directing: Deferred<PageDirection?>, maxWait: Duration): PageDirection? {
    return withTimeoutOrNull(maxWait) {
        try {
            directing.await()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // A page is shown whatever happens to the director
            directing.logcat(LogPriority.ERROR, e) { "Director failed" }
            null
        }
    }
}

private suspend fun findPanels(
    bitmap: Bitmap,
    pixels: IntArray,
    rightToLeft: Boolean,
    panelFinder: PanelFinder,
    maxWait: Duration,
): List<PageRect> {
    val width = bitmap.width
    val height = bitmap.height
    if (PanelDetector.isStrip(width, height)) return PanelDetector.detect(pixels, width, height, rightToLeft)

    val detection = panelFinder.start(bitmap)
    val (measured, detected) = try {
        val panels = PanelDetector.detect(pixels, width, height, rightToLeft)
        panels to withTimeoutOrNull(maxWait) { detection.await() }
    } finally {
        detection.cancel()
    }
    if (detected == null) return measured
    val panels = PanelBoxes.combine(detected, measured, width, height) { hasContent(pixels, width, it) }
    return PanelDetector.sort(panels, width, height, rightToLeft)
}

/** Whether [area] is more than plain paper with specks. */
private fun hasContent(pixels: IntArray, width: Int, area: PageRect): Boolean {
    val step = maxOf(1, area.width / CONTENT_SAMPLES)
    val shades = (area.top..<area.bottom step step).flatMap { y ->
        (area.left..<area.right step step).map { x -> (pixels[y * width + x] shr 8) and 0xFF }
    }
    val paper = shades.sorted()[shades.size / 2]
    return shades.count { abs(it - paper) > CONTENT_CONTRAST } * 20 > shades.size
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
private const val CONTENT_SAMPLES = 100
private const val CONTENT_CONTRAST = 60
