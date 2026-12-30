package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.presentation.core.util.collectAsState

private class LoadedPage(val page: ReaderPage, val attempt: Int, val result: Result<PageContent>)

private class PageText(val content: PageContent, val bubblesByPanel: List<List<String>>)

private suspend fun loadPage(page: ReaderPage, attempt: Int, rightToLeft: Boolean): LoadedPage {
    val result = try {
        Result.success(loadPageContent(page, rightToLeft))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        page.logcat(LogPriority.ERROR, e)
        Result.failure(e)
    }
    return LoadedPage(page, attempt, result)
}

private suspend fun PageTextReader.readBubbles(content: PageContent, rightToLeft: Boolean): PageText {
    val bubblesByPanel = try {
        val blocks = read(content.bitmap)
        withContext(Dispatchers.Default) { BubbleReader.read(blocks, content.panels, rightToLeft) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e)
        content.panels.map { emptyList() }
    }
    return PageText(content, bubblesByPanel)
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
    val folderPreference = remember { preferences.getString("experience_music_folder", "") }
    val musicPreference = remember { preferences.getBoolean("experience_music", true) }
    val readAloudPreference = remember { preferences.getBoolean("experience_read_aloud", false) }
    val folder by folderPreference.collectAsState()
    val musicOn by musicPreference.collectAsState()
    val readAloud by readAloudPreference.collectAsState()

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
    var attempt by remember { mutableIntStateOf(0) }
    var selectedWord by remember { mutableStateOf<HardWord?>(null) }
    var knownRevision by remember { mutableIntStateOf(0) }
    var inForeground by remember { mutableStateOf(true) }

    // The page after the current one, prepared while that is being read
    val preparedPages = remember(pages) { mutableMapOf<Int, LoadedPage>() }
    val preparedTexts = remember(pages) { mutableMapOf<PageContent, PageText>() }

    val loaded by produceState<LoadedPage?>(null, pages, pageIndex, attempt) {
        val target = pageIndex
        val result = preparedPages.remove(target)?.takeIf { it.result.isSuccess }
            ?: loadPage(pages[target], attempt, rightToLeft)
        panelIndex = if (openAtEnd) (result.result.getOrNull()?.panels?.lastIndex ?: 0) else 0
        value = LoadedPage(result.page, attempt, result.result)
    }
    // Ignore what is left over from the previous page while the next one loads
    val current = loaded?.takeIf { it.page === pages[pageIndex] && it.attempt == attempt }?.result
    val content = current?.getOrNull()

    val recognised by produceState<PageText?>(null, content) {
        if (content != null) {
            value = preparedTexts.remove(content) ?: textReader.readBubbles(content, rightToLeft)
        }
    }
    val text = recognised?.takeIf { it.content === content }

    val vocabulary by produceState<Vocabulary?>(null) {
        value = withContext(Dispatchers.IO) { loadVocabulary(context, preferences) }
    }

    val panel = content?.panels?.getOrNull(panelIndex)
    val bubbles = text?.bubblesByPanel?.getOrNull(panelIndex).orEmpty()
    val hardWords = remember(bubbles, vocabulary, knownRevision) {
        // One bubble at a time, or the capital that starts the next one would be taken for a name
        bubbles.flatMap { vocabulary?.findHardWords(it).orEmpty() }.distinctBy { it.lemma }
    }

    LaunchedEffect(pages, pageIndex) { onPageShown(pageIndex) }
    LaunchedEffect(text) {
        if (text == null) return@LaunchedEffect
        val pageBubbles = text.bubblesByPanel.flatten()
        val panelCount = text.content.panels.size
        audio.setMood(
            mood = MoodPicker.pick(pageBubbles, text.content.darkness, panelCount),
            strong = MoodPicker.isStrong(pageBubbles, text.content.darkness, panelCount),
        )
        val nextIndex = pageIndex + 1
        if (nextIndex > pages.lastIndex) return@LaunchedEffect
        val nextPage = loadPage(pages[nextIndex], attempt, rightToLeft)
        preparedPages.clear()
        preparedTexts.clear()
        preparedPages[nextIndex] = nextPage
        val nextContent = nextPage.result.getOrNull() ?: return@LaunchedEffect
        preparedTexts[nextContent] = textReader.readBubbles(nextContent, rightToLeft)
    }

    fun next() {
        if (current == null) return
        val lastPanel = content?.panels?.lastIndex ?: 0
        openAtEnd = false
        when {
            panelIndex < lastPanel -> panelIndex++
            pageIndex < pages.lastIndex -> {
                panelIndex = 0
                pageIndex++
            }
            onNextChapter != null -> onNextChapter()
            else -> context.toast("Tohle je konec poslední kapitoly")
        }
    }

    fun previous() {
        if (current == null) return
        if (panelIndex > 0) {
            panelIndex--
        } else if (pageIndex > 0) {
            openAtEnd = true
            pageIndex--
        }
    }

    // pointerInput keeps its first lambda, so reach the current state through this
    val onTap by rememberUpdatedState { isBackZone: Boolean -> if (isBackZone) previous() else next() }
    val advance by rememberUpdatedState { next() }

    fun useMusicFolder(uri: String) {
        audio.setMusicFolder(uri.toUri()) { trackCount ->
            if (trackCount == 0) {
                context.toast("Ve složce není žádná hudba")
                folderPreference.set("")
                audio.setMusicFolder(null)
            }
            if (musicPreference.get()) audio.play()
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            folderPreference.set(uri.toString())
            musicPreference.set(true)
            useMusicFolder(uri.toString())
        }
    }

    DisposableEffect(Unit) {
        audio.onSpeechUnavailable = {
            context.toast("Mobil nemá anglický hlas. Nainstaluj ho v nastavení převodu textu na řeč.")
            readAloudPreference.set(false)
        }
        folderPreference.get().takeIf { it.isNotEmpty() }?.let(::useMusicFolder)
        onDispose {
            audio.release()
            textReader.close()
            lookup.close()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { inForeground = true }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { inForeground = false }

    LaunchedEffect(musicOn, inForeground) {
        if (musicOn && inForeground) audio.play() else audio.pause()
    }

    val isReading = readAloud && inForeground && selectedWord == null
    // With reading on, the pages play by themselves; an open word dialog pauses them
    LaunchedEffect(text, panelIndex, isReading) {
        audio.stopSpeaking()
        if (!isReading || text == null) return@LaunchedEffect
        delay(500)
        if (bubbles.isEmpty()) {
            delay(2000)
        } else {
            val finished = CompletableDeferred<Boolean>()
            audio.speak(bubbles) { finished.complete(it) }
            // Leave time to read when the voice failed
            delay(if (finished.await()) 500 else 3000)
        }
        advance()
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .keepScreenOn()
                .safeDrawingPadding(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(rightToLeft) {
                        detectTapGestures { offset ->
                            val fromStart = if (rightToLeft) size.width - offset.x else offset.x
                            onTap(fromStart < size.width / 3)
                        }
                    },
            ) {
                when {
                    current == null -> LoadingIndicator()
                    content == null -> LoadError(
                        message = current.exceptionOrNull()?.message,
                        onRetry = { attempt++ },
                    )
                    panel != null -> PanelView(content, panel)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // Keeps the panel from jumping when there are no words
                    .heightIn(min = 48.dp)
                    .horizontalScroll(rememberScrollState()),
            ) {
                hardWords.forEach { word ->
                    TextButton(onClick = { selectedWord = word }) { Text(word.lemma) }
                }
            }

            ControlBar(
                position = "${pageIndex + 1}/${pages.size}",
                musicOn = musicOn,
                onToggleMusic = { musicPreference.set(!musicOn) },
                readAloud = readAloud,
                onToggleReadAloud = { readAloudPreference.set(!readAloud) },
                hasOwnMusic = folder.isNotEmpty(),
                onPickMusicFolder = { pickFolder.launch(null) },
                onNextTrack = audio::next,
                onUseBuiltInMusic = {
                    folderPreference.set("")
                    audio.setMusicFolder(null)
                    if (musicOn) audio.play()
                },
                onClose = onClose,
            )
        }

        selectedWord?.let { word ->
            WordDialog(
                word = word,
                lookup = lookup,
                onKnown = {
                    vocabulary?.markKnown(word.lemma)
                    knownRevision++
                    selectedWord = null
                },
                onDismiss = { selectedWord = null },
            )
        }
    }
}

/** Appears only when loading takes a while, so quick page changes don't flicker. */
@Composable
private fun LoadingIndicator() {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        visible = true
    }
    if (visible) CircularProgressIndicator()
}

@Composable
private fun LoadError(message: String?, onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Stránku se nepodařilo načíst", color = Color.White)
        if (message != null) Text(message, color = Color.Gray)
        TextButton(onClick = onRetry) { Text("Zkusit znovu") }
    }
}

@Composable
private fun ControlBar(
    position: String,
    musicOn: Boolean,
    onToggleMusic: () -> Unit,
    readAloud: Boolean,
    onToggleReadAloud: () -> Unit,
    hasOwnMusic: Boolean,
    onPickMusicFolder: () -> Unit,
    onNextTrack: () -> Unit,
    onUseBuiltInMusic: () -> Unit,
    onClose: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    @Composable
    fun MenuItem(label: String, onClick: () -> Unit) {
        DropdownMenuItem(
            text = { Text(label) },
            onClick = {
                menuOpen = false
                onClick()
            },
        )
    }

    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        BarButton("Zavřít", onClick = onClose)
        BarButton(if (musicOn) "Hudba: ano" else "Hudba: ne", onClick = onToggleMusic)
        BarButton(if (readAloud) "Čtení: ano" else "Čtení: ne", onClick = onToggleReadAloud)
        Text(position, color = Color.White, maxLines = 1)
        Box {
            BarButton("Víc", onClick = { menuOpen = true })
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                MenuItem("Hudba z mé složky", onPickMusicFolder)
                if (hasOwnMusic) {
                    MenuItem("Další skladba", onNextTrack)
                    MenuItem("Vestavěná hudba", onUseBuiltInMusic)
                }
            }
        }
    }
}

@Composable
private fun BarButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(label, maxLines = 1)
    }
}
