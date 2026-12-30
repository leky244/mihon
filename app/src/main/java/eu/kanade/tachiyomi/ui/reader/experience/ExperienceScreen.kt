package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.PreferenceStore
import kotlin.math.min
import kotlin.math.sqrt

private class PageContent(val bitmap: Bitmap, val panels: List<PageRect>)

private class Loaded(val page: ReaderPage, val result: Result<PageContent>)

private const val MAX_PIXELS = 12_000_000.0

private suspend fun loadPage(page: ReaderPage, rtl: Boolean): PageContent = coroutineScope {
    val loader = page.chapter.pageLoader
    // Some loaders keep loadPage suspended for as long as the page is wanted
    val job = loader?.let { launch(Dispatchers.IO) { it.loadPage(page) } }
    try {
        val status = page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
        check(status == Page.State.Ready) { "Page failed to load" }
        withContext(Dispatchers.Default) {
            val open = checkNotNull(page.stream) { "Page has no image" }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, bounds) }
            val pixelCount = bounds.outWidth.toDouble() * bounds.outHeight
            var sample = 1
            while (pixelCount / (sample * sample) > MAX_PIXELS) sample *= 2
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = checkNotNull(open().use { BitmapFactory.decodeStream(it, null, options) }) {
                "Unsupported image"
            }
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            PageContent(bitmap, PanelDetector.detect(pixels, bitmap.width, bitmap.height, rtl))
        }
    } finally {
        job?.cancel()
    }
}

/** OCR often returns each line of a bubble on its own; join lines that sit right under each other. */
private fun joinBubbles(blocks: List<TextBlock>): List<TextBlock> {
    val bubbles = mutableListOf<TextBlock>()
    for (block in blocks.sortedBy { it.bounds.top }) {
        val lineHeight = block.bounds.height / (block.text.count { it == '\n' } + 1)
        val index = bubbles.indexOfLast {
            val overlapsSideways = block.bounds.left < it.bounds.right && block.bounds.right > it.bounds.left
            val gap = block.bounds.top - it.bounds.bottom
            overlapsSideways && gap < lineHeight * 0.8
        }
        if (index < 0) {
            bubbles += block
        } else {
            val above = bubbles[index]
            val bounds = PageRect(
                left = minOf(above.bounds.left, block.bounds.left),
                top = minOf(above.bounds.top, block.bounds.top),
                right = maxOf(above.bounds.right, block.bounds.right),
                bottom = maxOf(above.bounds.bottom, block.bounds.bottom),
            )
            bubbles[index] = TextBlock("${above.text}\n${block.text}", bounds)
        }
    }
    return bubbles
}

/** Speech bubbles whose centre lies in [panel], ordered top to bottom, then in reading direction. */
private fun textIn(blocks: List<TextBlock>, panel: PageRect, rtl: Boolean): List<String> {
    return joinBubbles(blocks)
        .filter {
            val x = (it.bounds.left + it.bounds.right) / 2
            val y = (it.bounds.top + it.bounds.bottom) / 2
            x >= panel.left && x < panel.right && y >= panel.top && y < panel.bottom
        }
        .sortedWith(
            compareBy<TextBlock> { it.bounds.top / 80 }
                .thenBy { if (rtl) -it.bounds.left else it.bounds.left },
        )
        .map { it.text.replace("-\n", "").replace('\n', ' ') }
}

private fun loadVocabulary(context: Context, store: PreferenceStore): Vocabulary {
    return context.assets.open(Vocabulary.ASSET_PATH).bufferedReader().useLines {
        Vocabulary(it, PreferenceKnownWordsStore(store))
    }
}

/**
 * Full screen panel by panel reading of one chapter, with music, read aloud and word tips.
 *
 * @param onPageShown called with every page shown, so reading progress is kept.
 * @param onNextChapter switches [pages] to the next chapter; null on the last one.
 */
@Composable
fun ExperienceScreen(
    pages: List<ReaderPage>,
    startIndex: Int,
    rightToLeft: Boolean,
    preferences: PreferenceStore,
    networkHelper: NetworkHelper,
    onPageShown: (Int) -> Unit,
    onNextChapter: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val folderPreference = remember { preferences.getString("experience_music_folder", "") }

    val audio = remember { ExperienceAudio(context.applicationContext) }
    val textReader = remember { PageTextReader() }
    val lookup = remember { WordLookup(networkHelper.client) }

    // The chapter it was opened on starts where the reader was, later ones at the beginning
    val openedPages = remember { pages }
    var pageIndex by remember(pages) {
        mutableIntStateOf(if (pages === openedPages) startIndex.coerceIn(pages.indices) else 0)
    }
    var panelIndex by remember(pages) { mutableIntStateOf(0) }
    // Set when going back, so the previous page opens on its last panel
    var openAtEnd by remember { mutableStateOf(false) }
    var readAloud by remember { mutableStateOf(false) }
    var musicOn by remember { mutableStateOf(false) }
    var selectedWord by remember { mutableStateOf<HardWord?>(null) }
    var knownRevision by remember { mutableIntStateOf(0) }

    val loaded by produceState<Loaded?>(null, pages, pageIndex) {
        val target = pages[pageIndex]
        val result = try {
            Result.success(loadPage(target, rightToLeft))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        panelIndex = if (openAtEnd) (result.getOrNull()?.panels?.lastIndex ?: 0) else 0
        value = Loaded(target, result)
    }
    // Ignore what is left over from the previous page while the next one loads
    val content = loaded?.takeIf { it.page === pages[pageIndex] }?.result
    val page = content?.getOrNull()

    LaunchedEffect(pages, pageIndex) { onPageShown(pageIndex) }

    val recognised by produceState<Pair<PageContent, List<TextBlock>>?>(null, page) {
        if (page != null) {
            val result = try {
                textReader.read(page.bitmap)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            value = page to result
        }
    }
    val blocks = recognised?.takeIf { it.first === page }?.second.orEmpty()
    val vocabulary by produceState<Vocabulary?>(null) {
        value = withContext(Dispatchers.IO) { loadVocabulary(context, preferences) }
    }

    val panel = page?.panels?.getOrNull(panelIndex)
    val panelText = remember(blocks, panel) { panel?.let { textIn(blocks, it, rightToLeft) }.orEmpty() }
    val hardWords = remember(panelText, vocabulary, knownRevision) {
        vocabulary?.findHardWords(panelText.joinToString("\n")).orEmpty()
    }

    fun next() {
        if (content == null) return
        val panels = page?.panels?.size ?: 1
        if (panelIndex < panels - 1) {
            panelIndex++
        } else if (pageIndex < pages.lastIndex) {
            openAtEnd = false
            panelIndex = 0
            pageIndex++
        } else if (onNextChapter != null) {
            openAtEnd = false
            onNextChapter()
        }
    }

    fun previous() {
        if (content == null) return
        if (panelIndex > 0) {
            panelIndex--
        } else if (pageIndex > 0) {
            openAtEnd = true
            pageIndex--
        }
    }

    // pointerInput keeps its first lambda, so reach the current state through this
    val onTap by rememberUpdatedState { onLeft: Boolean -> if (onLeft == rightToLeft) next() else previous() }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            folderPreference.set(uri.toString())
            audio.setMusicFolder(uri) { count -> if (count > 0) audio.play() }
        }
    }

    DisposableEffect(Unit) {
        audio.onMusicStateChanged = { musicOn = it }
        folderPreference.get().takeIf { it.isNotEmpty() }?.let { audio.setMusicFolder(it.toUri()) }
        onDispose {
            audio.release()
            textReader.close()
            lookup.close()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        audio.pause()
        audio.stopSpeaking()
    }
    val textReady = page != null && recognised?.first === page
    val wordOpen = selectedWord != null
    val advance by rememberUpdatedState { next() }
    // With reading on the pages play by themselves; an open word dialog pauses them
    LaunchedEffect(page, panelIndex, panelText, readAloud, textReady, wordOpen) {
        audio.stopSpeaking()
        if (!readAloud || !textReady || wordOpen) return@LaunchedEffect
        if (panelText.isEmpty()) {
            delay(2500)
        } else {
            val finished = CompletableDeferred<Boolean>()
            audio.speak(panelText) { finished.complete(it) }
            if (!finished.await()) return@LaunchedEffect
            delay(700)
        }
        advance()
    }

    Dialog(
        onDismissRequest = { onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .safeDrawingPadding(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectTapGestures { offset -> onTap(offset.x < size.width / 3) }
                    },
            ) {
                when {
                    content == null -> CircularProgressIndicator()
                    page == null -> Text(
                        text = content?.exceptionOrNull()?.message ?: "Error",
                        color = Color.White,
                    )
                    panel != null -> PanelView(page.bitmap, panel)
                }
            }

            if (hardWords.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    hardWords.forEach { word ->
                        TextButton(onClick = { selectedWord = word }) { Text(word.lemma) }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                TextButton(onClick = { onClose() }) { Text("Zavřít") }
                TextButton(
                    onClick = {
                        when {
                            folderPreference.get().isEmpty() -> pickFolder.launch(null)
                            musicOn -> audio.pause()
                            else -> audio.play()
                        }
                    },
                ) { Text(if (musicOn) "Pauza" else "Hudba") }
                TextButton(onClick = audio::next) { Text("Další skladba") }
                TextButton(onClick = { pickFolder.launch(null) }) { Text("Složka") }
                TextButton(onClick = { readAloud = !readAloud }) {
                    Text(if (readAloud) "Čtení: ano" else "Čtení: ne")
                }
                Text("${pageIndex + 1}/${pages.size}", color = Color.White)
            }
        }

        selectedWord?.let { word ->
            WordDialog(
                word = word,
                lookup = lookup,
                onKnown = {
                    scope.launch {
                        vocabulary?.markKnown(word.lemma)
                        knownRevision++
                        selectedWord = null
                    }
                },
                onDismiss = { selectedWord = null },
            )
        }
    }
}

@Composable
private fun PanelView(bitmap: Bitmap, panel: PageRect) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val spec = tween<Float>(durationMillis = 450)
    val left by animateFloatAsState(panel.left.toFloat(), spec, label = "left")
    val top by animateFloatAsState(panel.top.toFloat(), spec, label = "top")
    val width by animateFloatAsState(panel.width.toFloat(), spec, label = "width")
    val height by animateFloatAsState(panel.height.toFloat(), spec, label = "height")

    Canvas(Modifier.fillMaxSize()) {
        val scale = min(size.width / width, size.height / height)
        val x = (size.width - width * scale) / 2
        val y = (size.height - height * scale) / 2
        // Hide the neighbouring panels
        clipRect(x, y, x + width * scale, y + height * scale) {
            withTransform({
                translate(x - left * scale, y - top * scale)
                scale(scale, scale, pivot = androidx.compose.ui.geometry.Offset.Zero)
            }) {
                drawImage(image)
            }
        }
    }
}

@Composable
private fun WordDialog(
    word: HardWord,
    lookup: WordLookup,
    onKnown: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var czech by remember(word) { mutableStateOf<String?>(null) }
    val definition by produceState("Loading…", word) {
        value = try {
            lookup.define(word.lemma)
                ?.senses
                ?.take(3)
                ?.joinToString("\n\n") { "${it.partOfSpeech}: ${it.definition}" }
                ?: "No definition found."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't load the definition."
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(word.lemma) },
        text = { Text(listOfNotNull(definition, czech?.let { "Česky: $it" }).joinToString("\n\n")) },
        confirmButton = { TextButton(onClick = onKnown) { Text("Tohle znám") } },
        dismissButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        czech = try {
                            lookup.translateToCzech(word.lemma)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "překlad se nepodařil"
                        }
                    }
                },
            ) { Text("Česky") }
        },
    )
}
