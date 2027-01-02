package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.presentation.core.util.collectAsState
import java.util.Locale

private class LoadedPage(val page: ReaderPage, val attempt: Int, val result: Result<PageContent>)

private class PageBubbles(val pageIndex: Int, val bubbles: List<SpeechBubble>)

private class PageText(val content: PageContent, val bubblesByPanel: List<List<SpeechBubble>>) {
    val texts: List<String> get() = bubblesByPanel.flatten().map { it.text }
}

private suspend fun loadPage(
    page: ReaderPage,
    attempt: Int,
    rightToLeft: Boolean,
    panelFinder: PanelFinder,
    director: DirectorClient?,
    ahead: Boolean,
): LoadedPage {
    val result = try {
        Result.success(loadPageContent(page, rightToLeft, panelFinder, director, ahead))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        page.logcat(LogPriority.ERROR, e)
        Result.failure(e)
    }
    return LoadedPage(page, attempt, result)
}

private suspend fun BubbleTextReader.readBubbles(
    content: PageContent,
    rightToLeft: Boolean,
    ahead: Boolean,
): PageText {
    val bubblesByPanel = try {
        read(content, rightToLeft, ahead)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logcat(LogPriority.ERROR, e)
        content.panels.map { emptyList() }
    }
    val lines = content.direction?.lines
    return PageText(content, if (lines == null) bubblesByPanel else Director.attribute(bubblesByPanel, lines))
}

private fun describeDirectorFailure(failure: Int): String = when (failure) {
    DirectorClient.NO_CONNECTION -> "AI režisér: bez připojení. Čtu zatím jedním hlasem."
    DirectorClient.NO_ANSWER -> "AI režisér stránce nerozuměl. Čtu ji jedním hlasem."
    400, 401, 403 -> "AI režisér: Gemini požadavek odmítlo ($failure). Zkontroluj klíč v nabídce Víc."
    404 -> "AI režisér: tenhle model Gemini už není dostupný. Je potřeba nová verze aplikace."
    429 -> "AI režisér: limit klíče je vyčerpaný. Čtu zatím jedním hlasem."
    else -> "AI režisér teď neodpovídá (chyba $failure). Čtu zatím jedním hlasem."
}

private fun loadVocabulary(context: Context, store: PreferenceStore): Vocabulary {
    return context.assets.open(Vocabulary.ASSET_PATH).bufferedReader().useLines {
        Vocabulary(it, PreferenceKnownWordsStore(store))
    }
}

/** How long a panel stays while it is read aloud without the anime look. */
private val READING_PACE = Pace(leadIn = 500, withoutWords = 2000, leadOut = 500)

/** What a voice says for the user to hear what it is like. */
private const val VOICE_SAMPLE = "I didn't expect to see you here."

/**
 * Full screen panel by panel reading of one chapter, with music, read aloud and word tips. While it reads aloud it
 * can play like anime: the panel fills the screen, the camera follows the bubble being read and the controls stay
 * away until the middle of the screen is tapped, which also pauses.
 *
 * @param onPageShown called with every page shown, so reading progress is kept.
 * @param onNextChapter switches [pages] to the next chapter; null on the last one.
 */
@Composable
fun ExperienceScreen(
    mangaId: Long,
    mangaTitle: String,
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
    val neuralVoicePreference = remember { preferences.getBoolean("experience_neural_voice", true) }
    val voiceOfferedPreference = remember { preferences.getBoolean("experience_neural_voice_offered", false) }
    val animePreference = remember { preferences.getBoolean("experience_anime", true) }
    val subtitlesPreference = remember { preferences.getBoolean("experience_subtitles", true) }
    val animeHintPreference = remember { preferences.getBoolean("experience_anime_hint_shown", false) }
    val directorKeyPreference = remember {
        preferences.getString(Preference.privateKey("experience_director_key"), "")
    }
    val folder by folderPreference.collectAsState()
    val musicOn by musicPreference.collectAsState()
    val readAloud by readAloudPreference.collectAsState()
    val usesNeuralVoice by neuralVoicePreference.collectAsState()
    val animeOn by animePreference.collectAsState()
    val subtitlesOn by subtitlesPreference.collectAsState()
    val directorKey by directorKeyPreference.collectAsState()
    // Reading aloud is what moves the picture along
    val isAnime = animeOn && readAloud

    val audio = remember { ExperienceAudio(context.applicationContext) }
    val moodTracker = remember { MoodTracker() }
    val loadedVocabulary = remember { CompletableDeferred<Vocabulary>() }
    val textReader = remember {
        BubbleTextReader(BubbleDetector(context.applicationContext, networkHelper.client), loadedVocabulary)
    }
    val panelFinder = remember { PanelFinder(context.applicationContext, networkHelper.client) }
    val panelDuration by panelFinder.duration.collectAsState()
    val detectionDuration by textReader.detectionDuration.collectAsState()
    val lookup = remember { WordLookup(networkHelper.client) }
    val neuralVoice = remember { NeuralVoice(context.applicationContext, networkHelper.client) }
    val voiceState by neuralVoice.state.collectAsState()
    val voiceSpeed by neuralVoice.speed.collectAsState()
    var offersVoice by remember { mutableStateOf(false) }
    var showsDirector by remember { mutableStateOf(false) }
    var showsCast by remember { mutableStateOf(false) }
    val director = remember(directorKey) {
        if (directorKey.isEmpty()) {
            null
        } else {
            DirectorClient(
                context = context.applicationContext,
                client = networkHelper.client,
                key = directorKey,
                title = mangaTitle,
                keptCast = preferences.getString("experience_cast_$mangaId", ""),
                url = preferences.getString("experience_director_url", DirectorClient.URL).get(),
            )
        }
    }

    fun lineOf(bubble: SpeechBubble): SpokenLine {
        return SpokenLine(bubble.text, director?.cast?.voiceOf(bubble.speaker) ?: Cast.NARRATOR, bubble.delivery)
    }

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
    var mood by remember { mutableStateOf(Mood.CALM) }
    var isPaused by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var lastShot by remember { mutableStateOf<Shot?>(null) }

    // The page after the current one, prepared while that is being read
    val preparedPages = remember(pages) { mutableMapOf<Int, LoadedPage>() }
    val preparedTexts = remember(pages) { mutableMapOf<PageContent, PageText>() }
    var preparedBubbles by remember(pages) { mutableStateOf<PageBubbles?>(null) }

    val loaded by produceState<LoadedPage?>(null, pages, pageIndex, attempt) {
        val target = pageIndex
        val result = preparedPages.remove(target)?.takeIf { it.result.isSuccess }
            ?: loadPage(pages[target], attempt, rightToLeft, panelFinder, director, ahead = false)
        panelIndex = if (openAtEnd) (result.result.getOrNull()?.panels?.lastIndex ?: 0) else 0
        value = LoadedPage(result.page, attempt, result.result)
    }
    // Ignore what is left over from the previous page while the next one loads
    val current = loaded?.takeIf { it.page === pages[pageIndex] && it.attempt == attempt }?.result
    val content = current?.getOrNull()

    val recognised by produceState<PageText?>(null, content) {
        if (content != null) {
            val pageText = preparedTexts.remove(content)
                ?: textReader.readBubbles(content, rightToLeft, ahead = false)
            // Together with the text, so that the first panel of the page is already cut in its mood
            mood = moodTracker.next(pageText.texts, content.darkness, content.panels.size)
            value = pageText
        }
    }
    val text = recognised?.takeIf { it.content === content }

    val vocabulary by produceState<Vocabulary?>(null) {
        value = withContext(Dispatchers.IO) { loadVocabulary(context, preferences) }
            .also { loadedVocabulary.complete(it) }
    }

    val panel = content?.panels?.getOrNull(panelIndex)
    val bubbles = text?.bubblesByPanel?.getOrNull(panelIndex).orEmpty()
    val hardWords = remember(bubbles, vocabulary, knownRevision) {
        // One bubble at a time, or the capital that starts the next one would be taken for a name
        bubbles.flatMap { vocabulary?.findHardWords(it.text).orEmpty() }.distinctBy { it.lemma }
    }

    val readyShot = remember(content, panel, text, viewport, isAnime) {
        if (!isAnime || content == null || panel == null || text == null || viewport == IntSize.Zero) {
            null
        } else {
            val startsPage = lastShot?.content !== content
            val isWholePage = ShotPlanner.isWholePage(panel, content.bitmap.width, content.bitmap.height)
            Shot(
                content = content,
                panel = panel,
                views = ShotPlanner.views(
                    panel = panel,
                    bubbles = bubbles.map { it.bounds },
                    rightToLeft = rightToLeft,
                    screenWidth = viewport.width.toFloat(),
                    screenHeight = viewport.height.toFloat(),
                    fills = !isWholePage,
                ),
                isWholePage = isWholePage,
                mood = mood,
                transition = ShotPlanner.transition(
                    mood = mood,
                    startsPage = startsPage,
                    startsScene = startsPage && lastShot?.mood != mood,
                ),
                hasImpact = ShotPlanner.hasImpact(mood, bubbles.map { it.text }),
            )
        }
    }
    SideEffect {
        if (!isAnime) {
            lastShot = null
        } else if (readyShot != null) {
            lastShot = readyShot
        }
    }
    // The shot before stays on while the next page is loaded and read
    val shot = if (isAnime) readyShot ?: lastShot else null
    var stage by remember(readyShot) { mutableIntStateOf(readyShot?.startStage ?: 0) }
    var stageMillis by remember(readyShot) { mutableIntStateOf(0) }
    var spokenBubble by remember(text, panelIndex) { mutableStateOf<Int?>(null) }
    val subtitle = spokenBubble?.let { bubbles.getOrNull(it)?.text }?.takeIf { isAnime && subtitlesOn }

    LaunchedEffect(pages, pageIndex) { onPageShown(pageIndex) }
    LaunchedEffect(text) {
        if (text == null) return@LaunchedEffect
        audio.setMood(mood)
        val nextIndex = pageIndex + 1
        if (nextIndex > pages.lastIndex) return@LaunchedEffect
        val nextPage = loadPage(pages[nextIndex], attempt, rightToLeft, panelFinder, director, ahead = true)
        preparedPages.clear()
        preparedTexts.clear()
        preparedPages[nextIndex] = nextPage
        val nextContent = nextPage.result.getOrNull() ?: return@LaunchedEffect
        val nextText = textReader.readBubbles(nextContent, rightToLeft, ahead = true)
        preparedTexts[nextContent] = nextText
        preparedBubbles = PageBubbles(nextIndex, nextText.bubblesByPanel.flatten())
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
    val onTap by rememberUpdatedState { fromStart: Float, width: Float ->
        when {
            fromStart < width / 3 -> previous()
            isAnime && fromStart < width * 2 / 3 -> isPaused = !isPaused
            else -> next()
        }
    }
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
            panelFinder.close()
            lookup.close()
            neuralVoice.close()
        }
    }
    DisposableEffect(director) {
        onDispose { director?.close() }
    }
    LaunchedEffect(director) {
        director?.failure?.collect { failure ->
            if (failure != null) context.toast(describeDirectorFailure(failure))
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { inForeground = true }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { inForeground = false }

    LaunchedEffect(musicOn, inForeground) {
        if (musicOn && inForeground) audio.play() else audio.pause()
    }

    LaunchedEffect(Unit) { textReader.prepare() }
    LaunchedEffect(Unit) { panelFinder.prepare() }

    LaunchedEffect(readAloud) {
        if (readAloud && voiceState == NeuralVoice.State.Missing && !voiceOfferedPreference.get()) offersVoice = true
    }
    LaunchedEffect(usesNeuralVoice) { audio.neuralVoice = neuralVoice.takeIf { usesNeuralVoice } }
    LaunchedEffect(text, panelIndex, readAloud, usesNeuralVoice, voiceState, preparedBubbles) {
        if (!readAloud || !usesNeuralVoice || voiceState != NeuralVoice.State.Ready) return@LaunchedEffect
        val onThisPage = text?.bubblesByPanel?.drop(panelIndex)?.flatten().orEmpty()
        val onNextPage = preparedBubbles?.takeIf { it.pageIndex == pageIndex + 1 }?.bubbles.orEmpty()
        neuralVoice.prepare((onThisPage + onNextPage).map(::lineOf))
    }
    val isDownloadingVoice = voiceState is NeuralVoice.State.Downloading
    var wasDownloadingVoice by remember { mutableStateOf(false) }
    LaunchedEffect(isDownloadingVoice) {
        if (wasDownloadingVoice && voiceState == NeuralVoice.State.Ready) context.toast("Lepší hlas je připravený")
        if (wasDownloadingVoice && voiceState == NeuralVoice.State.Failed) {
            context.toast("Hlas se nepodařilo stáhnout. Zkus to znovu v nabídce Víc.")
        }
        wasDownloadingVoice = isDownloadingVoice
    }

    LaunchedEffect(isAnime) {
        if (!isAnime) {
            isPaused = false
        } else if (!animeHintPreference.get()) {
            animeHintPreference.set(true)
            context.toast("Ťukni doprostřed pro pauzu a ovládání", Toast.LENGTH_LONG)
        }
    }

    val isInDialog = selectedWord != null || offersVoice || showsCast
    val isReading = readAloud && inForeground && !isInDialog && !isPaused
    // With reading on, the pages play by themselves; an open dialog pauses them
    LaunchedEffect(text, panelIndex, isReading, readyShot) {
        audio.stopSpeaking()
        spokenBubble = null
        // The anime look times the panel by its shot, which takes the size of the screen
        if (!isReading || text == null || (isAnime && readyShot == null)) return@LaunchedEffect

        val views = readyShot?.views.orEmpty()
        val screenWidth = viewport.width.toFloat()
        val screenHeight = viewport.height.toFloat()
        fun moveCamera(target: Int) {
            if (views.isEmpty()) return
            val from = views[stage.coerceIn(views.indices)]
            val to = views[target.coerceIn(views.indices)]
            stageMillis = ShotPlanner.moveMillis(from, to, screenWidth, screenHeight)
            stage = target
        }

        val pace = if (isAnime) ShotPlanner.pace(mood) else READING_PACE
        delay(pace.leadIn)
        if (bubbles.isEmpty()) {
            // The camera crosses a panel that doesn't fit the screen while it is on
            val screens = if (views.isEmpty()) {
                0f
            } else {
                ShotPlanner.screensBetween(views.first(), views.last(), screenWidth, screenHeight)
            }
            val stay = pace.withoutWords + (screens * CROSSING_MILLIS_PER_SCREEN).toLong()
            stageMillis = stay.toInt()
            stage = views.lastIndex.coerceAtLeast(0)
            delay(stay)
        } else {
            val finished = CompletableDeferred<Boolean>()
            audio.speak(
                lines = bubbles.map(::lineOf),
                onStart = { index ->
                    spokenBubble = index
                    moveCamera(index + 1)
                },
                onComplete = { finished.complete(it) },
            )
            val wasRead = finished.await()
            spokenBubble = null
            moveCamera(views.lastIndex)
            // Leave time to read when the voice failed, and to see the end of the panel when the camera goes there
            delay(if (wasRead) maxOf(pace.leadOut, stageMillis + AFTER_MOVE_MILLIS) else 3000)
        }
        advance()
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        HideSystemBars(hidden = isAnime)

        val controls = @Composable {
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
                animeOn = animeOn,
                onToggleAnime = { animePreference.set(!animeOn) },
                subtitlesOn = subtitlesOn,
                onToggleSubtitles = { subtitlesPreference.set(!subtitlesOn) },
                directorOn = director != null,
                onOpenDirector = { showsDirector = true },
                onOpenCast = { showsCast = true },
                voiceState = voiceState,
                voiceSpeed = voiceSpeed,
                detectionDuration = detectionDuration,
                panelDuration = panelDuration,
                usesNeuralVoice = usesNeuralVoice,
                onDownloadVoice = neuralVoice::download,
                onToggleNeuralVoice = { neuralVoicePreference.set(!usesNeuralVoice) },
                onClose = onClose,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .keepScreenOn()
                .safeDrawingPadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onSizeChanged { viewport = it }
                        .pointerInput(rightToLeft) {
                            detectTapGestures { offset ->
                                val fromStart = if (rightToLeft) size.width - offset.x else offset.x
                                onTap(fromStart, size.width.toFloat())
                            }
                        },
                ) {
                    when {
                        current != null && content == null -> LoadError(
                            message = current.exceptionOrNull()?.message,
                            onRetry = { attempt++ },
                        )
                        isAnime -> {
                            if (shot != null) AnimeView(shot, stage, stageMillis, isPlaying = isReading)
                            if (current == null || shot == null) LoadingIndicator()
                        }
                        current == null -> LoadingIndicator()
                        content != null && panel != null -> PanelView(content, panel)
                    }
                }
                if (!isAnime) controls()
            }

            // Over the picture, so that it keeps its size when they come and go
            if (isAnime) {
                val hasFailed = current != null && content == null
                Column(modifier = Modifier.align(Alignment.BottomCenter)) {
                    if (subtitle != null) Subtitle(subtitle)
                    if (isPaused || hasFailed) {
                        Column(modifier = Modifier.background(Color.Black.copy(alpha = 0.75f))) { controls() }
                    }
                }
            }
        }

        if (showsDirector) {
            DirectorDialog(
                key = directorKey,
                onSave = { key ->
                    showsDirector = false
                    if (key != directorKey) {
                        directorKeyPreference.set(key)
                        // What was loaded under the old key is loaded again under the new one
                        preparedPages.clear()
                        preparedTexts.clear()
                        attempt++
                    }
                },
                onDismiss = { showsDirector = false },
            )
        }

        if (showsCast && director != null) {
            CastDialog(
                cast = director.cast,
                onChoose = director::choose,
                onListen = { voice -> audio.speak(listOf(SpokenLine(VOICE_SAMPLE, voice))) },
                onDismiss = {
                    audio.stopSpeaking()
                    showsCast = false
                },
            )
        }

        if (offersVoice) {
            VoiceOffer(
                onAnswer = { accepted ->
                    offersVoice = false
                    voiceOfferedPreference.set(true)
                    if (accepted) neuralVoice.download()
                },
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

/** Keeps the status and navigation bars of the dialog this is in out of the picture while [hidden]. */
@Composable
private fun HideSystemBars(hidden: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(window, hidden) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hidden) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/** What is being said, the way anime shows it. */
@Composable
private fun Subtitle(text: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Text(
            text = text,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun VoiceOffer(onAnswer: (accepted: Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text("Stáhnout lepší hlas?") },
        text = {
            Text(
                "Zní přirozeněji a líp vyslovuje jména. Stáhne se jednou, má 92 MB a pak čte i bez internetu. " +
                    "Než bude připravený, čte hlas z mobilu.",
            )
        },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text("Stáhnout") } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text("Teď ne") } },
    )
}

@Composable
private fun DirectorDialog(key: String, onSave: (key: String) -> Unit, onDismiss: () -> Unit) {
    var entered by remember { mutableStateOf(key) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI režisér") },
        text = {
            Column {
                Text(
                    "Gemini od Googlu si při čtení nahlas přečte každou stránku: pozná okna, jejich pořadí a kdo co " +
                        "říká, takže každá postava mluví svým hlasem. Stránky se kvůli tomu posílají Googlu a je " +
                        "potřeba internet. Klíč si vytvoříš zdarma na aistudio.google.com/apikey. Bez klíče je " +
                        "režisér vypnutý.",
                )
                OutlinedTextField(
                    value = entered,
                    onValueChange = { entered = it.trim() },
                    label = { Text("Klíč Gemini API") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(entered) }) { Text("Uložit") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Zrušit") } },
    )
}

/** Who speaks in the story, those heard on most pages first, and the voices to choose from for one of them. */
@Composable
private fun CastDialog(
    cast: Cast,
    onChoose: (name: String, voice: String) -> Unit,
    onListen: (voice: String) -> Unit,
    onDismiss: () -> Unit,
) {
    fun mostHeardFirst() = cast.members.sortedByDescending { it.appearances }
    var members by remember { mutableStateOf(mostHeardFirst()) }
    var chosen by remember { mutableStateOf<CastMember?>(null) }
    val member = chosen
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (member == null) "Hlasy postav" else "${member.name} · ${member.voice}") },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (member == null) {
                    if (members.isEmpty()) Text("Zatím nikdo nepromluvil. Postavy se tu objeví, až je režisér pozná.")
                    members.forEach { each ->
                        TextButton(onClick = { chosen = each }) { Text("${each.name} · ${each.voice}") }
                    }
                } else {
                    val narrator = Cast.NARRATOR to "${Cast.NARRATOR} · vypravěč"
                    val voices = listOf(narrator) + Cast.VOICES.map { it.name to describeVoice(it) }
                    voices.forEach { (voice, description) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { onListen(voice) },
                                modifier = Modifier.semantics { contentDescription = "Přehrát $voice" },
                            ) {
                                Text("▶")
                            }
                            TextButton(
                                onClick = {
                                    onChoose(member.name, voice)
                                    members = mostHeardFirst()
                                    chosen = null
                                },
                            ) {
                                Text(description)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Hotovo") } },
        dismissButton = {
            if (member != null) TextButton(onClick = { chosen = null }) { Text("Zpět") }
        },
    )
}

private fun describeVoice(voice: Voice): String {
    val gender = if (voice.gender == Gender.MALE) "mužský" else "ženský"
    val pitch = when (voice.pitch) {
        Pitch.LOW -> "hluboký"
        Pitch.MEDIUM -> "střední"
        Pitch.HIGH -> "vysoký"
    }
    val manner = if (voice.isLively) "živý" else "klidný"
    return "${voice.name} · $gender, $pitch, $manner"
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
    animeOn: Boolean,
    onToggleAnime: () -> Unit,
    subtitlesOn: Boolean,
    onToggleSubtitles: () -> Unit,
    directorOn: Boolean,
    onOpenDirector: () -> Unit,
    onOpenCast: () -> Unit,
    voiceState: NeuralVoice.State,
    voiceSpeed: Float?,
    detectionDuration: Long?,
    panelDuration: Long?,
    usesNeuralVoice: Boolean,
    onDownloadVoice: () -> Unit,
    onToggleNeuralVoice: () -> Unit,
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

    @Composable
    fun Note(label: String) {
        DropdownMenuItem(text = { Text(label) }, onClick = {}, enabled = false)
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
                MenuItem(if (animeOn) "Vypnout anime režim" else "Zapnout anime režim", onToggleAnime)
                if (animeOn) MenuItem(if (subtitlesOn) "Vypnout titulky" else "Zapnout titulky", onToggleSubtitles)
                MenuItem(if (directorOn) "AI režisér: zapnutý" else "AI režisér: hlasy postav", onOpenDirector)
                if (directorOn) MenuItem("Hlasy postav", onOpenCast)
                MenuItem("Hudba z mé složky", onPickMusicFolder)
                if (hasOwnMusic) {
                    MenuItem("Další skladba", onNextTrack)
                    MenuItem("Vestavěná hudba", onUseBuiltInMusic)
                }
                when (voiceState) {
                    is NeuralVoice.State.Downloading -> MenuItem("Hlas se stahuje: ${voiceState.percent} %", onClick = {
                    })
                    NeuralVoice.State.Ready -> MenuItem(
                        if (usesNeuralVoice) "Číst hlasem z mobilu" else "Číst lepším hlasem",
                        onToggleNeuralVoice,
                    )
                    else -> MenuItem("Stáhnout lepší hlas (92 MB)", onDownloadVoice)
                }
                if (voiceSpeed != null) Note(describeSpeed(voiceSpeed))
                if (panelDuration != null) Note("Hledání oken: $panelDuration ms na stránku")
                if (detectionDuration != null) Note("Hledání bublin: $detectionDuration ms na stránku")
            }
        }
    }
}

private fun describeSpeed(speed: Float): String {
    val isFaster = speed >= 1
    val ratio = "%.1f".format(Locale.forLanguageTag("cs"), if (isFaster) speed else 1 / speed)
    return "Hlas vzniká $ratio× ${if (isFaster) "rychleji" else "pomaleji"}, než mluví"
}

@Composable
private fun BarButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(label, maxLines = 1)
    }
}

/** How much longer a panel without words stays for every screen the camera has to cross on it. */
private const val CROSSING_MILLIS_PER_SCREEN = 900

/** How long the end of a panel is shown once the camera got there. */
private const val AFTER_MOVE_MILLIS = 200L
