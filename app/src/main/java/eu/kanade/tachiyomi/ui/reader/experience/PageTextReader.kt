package eu.kanade.tachiyomi.ui.reader.experience

import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * On-device OCR of a manga page (Latin script).
 *
 * Blocks are returned in ML Kit's order, which is not necessarily the reading order. Lines inside a block are
 * separated by '\n' and the letter case is left as printed (manga lettering is often all caps).
 *
 * The bitmap must not be recycled until [read] has finished, even if the calling coroutine was cancelled,
 * because a running ML Kit task cannot be stopped.
 */
class PageTextReader : Closeable {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(bitmap: Bitmap): List<TextBlock> = withContext(Dispatchers.Default) {
        // ML Kit cannot read the pixels of hardware bitmaps.
        val source = if (bitmap.config == Bitmap.Config.HARDWARE) {
            requireNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) { "Unable to copy hardware bitmap" }
        } else {
            bitmap
        }

        if (source.height <= MAX_UNTILED_HEIGHT) {
            recognize(source, 0)
        } else {
            readTiled(source)
        }
    }

    /** Reads only [area] of a page, enlarged. */
    suspend fun readEnlarged(bitmap: Bitmap, area: PageRect): List<TextBlock> = withContext(Dispatchers.Default) {
        val part = Bitmap.createBitmap(bitmap, area.left, area.top, area.width, area.height)
        val scale = (ENLARGED_SIZE / maxOf(area.width, area.height)).coerceIn(2, 4)
        val enlarged = part.scale(area.width * scale, area.height * scale)
        recognizer.process(InputImage.fromBitmap(enlarged, 0)).awaitResult().textBlocks.mapNotNull { block ->
            val box = block.boundingBox ?: return@mapNotNull null
            val bounds = PageRect(
                left = area.left + box.left / scale,
                top = area.top + box.top / scale,
                right = area.left + box.right / scale,
                bottom = area.top + box.bottom / scale,
            )
            TextBlock(block.text, bounds)
        }
    }

    /**
     * Long strips (webtoons) are read in overlapping tiles so that the text stays large enough to recognise.
     * Each tile only keeps the blocks centred in its own part, which removes duplicates from the overlaps.
     */
    private suspend fun readTiled(source: Bitmap): List<TextBlock> {
        val blocks = mutableListOf<TextBlock>()
        var top = 0
        while (true) {
            val bottom = minOf(top + TILE_HEIGHT, source.height)
            val isLast = bottom == source.height
            val ownedTop = if (top == 0) 0 else top + TILE_OVERLAP / 2
            val ownedBottom = if (isLast) source.height else bottom - TILE_OVERLAP / 2

            val tile = Bitmap.createBitmap(source, 0, top, source.width, bottom - top)
            blocks += recognize(tile, top).filter {
                (it.bounds.top + it.bounds.bottom) / 2 in ownedTop..<ownedBottom
            }

            if (isLast) return blocks
            top += TILE_HEIGHT - TILE_OVERLAP
        }
    }

    private suspend fun recognize(bitmap: Bitmap, offsetY: Int): List<TextBlock> {
        // Lettering on small scans is below the size ML Kit reads reliably
        val scale = if (bitmap.width < SMALL_PAGE_WIDTH) 2 else 1
        val input = if (scale > 1) bitmap.scale(bitmap.width * scale, bitmap.height * scale) else bitmap
        val result: Text = recognizer.process(InputImage.fromBitmap(input, 0)).awaitResult()
        return result.textBlocks.mapNotNull { block ->
            val box = block.boundingBox ?: return@mapNotNull null
            val bounds = PageRect(
                left = box.left / scale,
                top = box.top / scale + offsetY,
                right = box.right / scale,
                bottom = box.bottom / scale + offsetY,
            )
            TextBlock(block.text, bounds)
        }
    }

    override fun close() {
        recognizer.close()
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    private companion object {
        const val MAX_UNTILED_HEIGHT = 4096
        const val TILE_HEIGHT = 2048
        const val TILE_OVERLAP = 320
        const val SMALL_PAGE_WIDTH = 1000
        const val ENLARGED_SIZE = 1200
    }
}
