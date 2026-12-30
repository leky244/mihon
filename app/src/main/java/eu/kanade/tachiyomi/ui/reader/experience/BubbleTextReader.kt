package eu.kanade.tachiyomi.ui.reader.experience

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.Closeable
import kotlin.time.Duration.Companion.seconds

/** Reads the speech bubbles of a page and gives those that were read badly a second try. */
class BubbleTextReader(
    private val detector: BubbleDetector,
    private val vocabulary: Deferred<Vocabulary>,
) : Closeable {

    private val textReader = PageTextReader()

    // The current and the next page can be read at once, but share what was learned
    private val checkLock = Mutex()
    private var textCheck: TextCheck? = null

    suspend fun prepare() = detector.prepare()

    /** For each panel of [content], the text of its bubbles in reading order. Pages read [ahead] can take longer. */
    suspend fun read(
        content: PageContent,
        rightToLeft: Boolean,
        ahead: Boolean,
    ): List<List<String>> = coroutineScope {
        val detection = async { detector.find(content.bitmap, if (ahead) 10.seconds else 1.5.seconds) }
        val recognised = textReader.read(content.bitmap)
        val detected = detection.await()
        val checked = checkLock.withLock { check(content, recognised, detected) }
        withContext(Dispatchers.Default) {
            BubbleReader.read(checked, content.panels, rightToLeft, detected.bubbles)
        }
    }

    override fun close() {
        detector.close()
        textReader.close()
    }

    private suspend fun check(
        content: PageContent,
        blocks: List<TextBlock>,
        detected: DetectedText,
    ): List<TextBlock> = withContext(Dispatchers.Default) {
        val check = textCheck ?: TextCheck(vocabulary.await()).also { textCheck = it }
        val texts = check.group(blocks, detected.bubbles)
        var tries = 0
        var changes = 0
        val chosen = texts.mapNotNull { text ->
            if (text.unlistedWords.isEmpty() || tries == MAX_TRIES) return@mapNotNull text
            tries++
            val textArea = enclose(text.blocks.map { it.bounds })
            // The space around it can hold a bit of the next bubble
            val blocksInArea = textReader.readEnlarged(content.bitmap, enlarge(textArea, content))
                .filter { overlapArea(it.bounds, textArea) * 2 > area(it.bounds) }
            val second = check.check(blocksInArea)
            val better = check.choose(text, second)
            if (better === second) changes++
            better.takeUnless { check.isNoise(it, detected) }
        }
        logcat(LogPriority.INFO) { "Bubble check: ${texts.size} texts, $tries read again, $changes changed" }
        chosen.flatMap { it.blocks }
    }

    /** Some space around the letters, which text recognition needs. */
    private fun enlarge(area: PageRect, content: PageContent) = PageRect(
        left = (area.left - MARGIN).coerceAtLeast(0),
        top = (area.top - MARGIN).coerceAtLeast(0),
        right = (area.right + MARGIN).coerceAtMost(content.bitmap.width),
        bottom = (area.bottom + MARGIN).coerceAtMost(content.bitmap.height),
    )

    private companion object {
        /** Keeps a page full of names from taking long. */
        const val MAX_TRIES = 6
        const val MARGIN = 16
    }
}
