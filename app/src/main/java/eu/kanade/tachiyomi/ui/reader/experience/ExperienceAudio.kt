package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/**
 * Background music and English text-to-speech for experience mode. Music comes from a user-picked folder or,
 * without one, from built-in loops that follow the mood of the page.
 *
 * All methods and properties must be used from the main thread. All callbacks run on the main thread.
 * Nothing works after [release]; create a new instance instead.
 */
class ExperienceAudio(context: Context) {

    private val context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var released = false

    // Music
    private val audioManager = this.context.getSystemService(AudioManager::class.java)
    private val musicAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focusListener = AudioManager.OnAudioFocusChangeListener { onAudioFocusChange(it) }
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(musicAttributes)
        .setOnAudioFocusChangeListener(focusListener, mainHandler)
        .build()

    private var playlist = emptyList<Uri>()
    private var trackIndex = 0
    private var track: Track? = null
    private val endingTracks = mutableListOf<Track>()
    private var wantsPlayback = false
    private var pausedByFocusLoss = false
    private var failedInARow = 0
    private var folderGeneration = 0
    private var scanning = false

    private var mood = Mood.CALM
    private val usesLoops: Boolean
        get() = !scanning && playlist.isEmpty()

    private var ducked = false
    private val unduck = Runnable {
        ducked = false
        startFades()
    }
    private var duckLevel = 1f
    private val fadeStep = Runnable { fade() }

    /** Music volume from 0 to 1. Music is automatically lowered further while speaking. */
    var musicVolume = 0.5f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    /** True if music is meant to be playing (it may still be loading). */
    val isMusicPlaying: Boolean
        get() = wantsPlayback && !pausedByFocusLoss

    /** Called when [isMusicPlaying] changes, including changes caused by other apps. */
    var onMusicStateChanged: ((Boolean) -> Unit)? = null
    private var reportedPlaying = false

    // Speech
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechSession = 0
    private var chunks = emptyList<Chunk>()
    private var speechStartCallback: ((Int) -> Unit)? = null
    private var speechCallback: ((Boolean) -> Unit)? = null

    private val scope = MainScope()
    private var neuralSpeech: Job? = null

    /** Reads instead of the phone's own voice while it is set and ready. */
    var neuralVoice: NeuralVoice? = null

    /** True from [speak] until everything has been read, has failed or has been stopped. */
    var isSpeaking = false
        private set

    /** Called each time text-to-speech can't start or has no English voice. [speak] reports a failure as well. */
    var onSpeechUnavailable: (() -> Unit)? = null

    /**
     * Sets the music folder, a tree [Uri] from `ACTION_OPEN_DOCUMENT_TREE`, or null to use the built-in loops.
     * Subfolders are included. Scanning happens in the background; [onLoaded] receives the number of tracks.
     * If [play] was already requested, playback starts when the scan finishes. The loops play if it finds nothing.
     */
    fun setMusicFolder(treeUri: Uri?, onLoaded: (trackCount: Int) -> Unit = {}) {
        if (released) return
        val generation = ++folderGeneration
        releasePlayers()
        playlist = emptyList()
        trackIndex = 0
        failedInARow = 0
        scanning = treeUri != null
        if (treeUri == null) {
            if (isMusicPlaying) startTrack()
            onLoaded(0)
            return
        }
        try {
            // Keeps access after an app restart
            context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            logcat(LogPriority.WARN, e) { "Access to the music folder can't be kept" }
        }
        executor.execute {
            val tracks = scanFolder(treeUri).shuffled()
            mainHandler.post {
                if (released || generation != folderGeneration) return@post
                scanning = false
                playlist = tracks
                trackIndex = 0
                if (isMusicPlaying) startTrack()
                onLoaded(tracks.size)
            }
        }
    }

    /** Changes the built-in music to fit [mood]. */
    fun setMood(mood: Mood) {
        if (released || mood == this.mood) return
        this.mood = mood
        if (!usesLoops) return
        if (isMusicPlaying) startTrack(crossfade = true) else releasePlayers()
    }

    /** Starts or resumes music. */
    fun play() {
        if (released) return
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        wantsPlayback = true
        pausedByFocusLoss = false
        failedInARow = 0
        resumePlayer()
        notifyMusicState()
    }

    /** Pauses music, keeping the position in the current track. */
    fun pause() {
        if (released) return
        stopMusic()
    }

    /** Skips to the next track. Keeps the paused or playing state. Does nothing to the built-in loops. */
    fun next() {
        if (released || playlist.isEmpty()) return
        failedInARow = 0
        advance()
    }

    /**
     * Reads [texts] aloud in English, in order and with a short pause between them, replacing anything
     * currently being read.
     *
     * [onStart] receives the index of each of [texts] as its reading begins. [onComplete] receives true when
     * everything has been read, or false if text-to-speech is unavailable or fails. Neither is called after
     * [stopSpeaking], [release] or another [speak] call interrupts.
     */
    fun speak(
        lines: List<SpokenLine>,
        onStart: (index: Int) -> Unit = {},
        onComplete: (success: Boolean) -> Unit = {},
    ) {
        if (released) return
        stopSpeaking()
        val session = speechSession
        chunks = lines.flatMapIndexed { textIndex, line ->
            toChunks(line.text).mapIndexed { index, part -> Chunk(part, textIndex, startsText = index == 0) }
        }
        speechStartCallback = onStart
        speechCallback = onComplete
        isSpeaking = true
        if (chunks.isEmpty()) {
            mainHandler.post { finishSpeech(session, true) }
            return
        }
        mainHandler.removeCallbacks(unduck)
        ducked = true
        startFades()
        val voice = neuralVoice?.takeIf { it.state.value == NeuralVoice.State.Ready }
        if (voice == null) speakWithPhoneVoice() else speakWith(voice, lines, session)
    }

    private fun speakWithPhoneVoice() {
        when {
            tts == null -> createTts()
            ttsReady -> enqueueSpeech()
            // Otherwise initialization is pending and will enqueue.
        }
    }

    private fun speakWith(voice: NeuralVoice, lines: List<SpokenLine>, session: Int) {
        neuralSpeech = scope.launch {
            try {
                lines.forEachIndexed { index, line ->
                    if (index > 0) delay(PAUSE_MS)
                    speechStartCallback?.invoke(index)
                    voice.say(line)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Neural voice failed, the phone's voice reads instead" }
                neuralVoice = null
                if (session == speechSession) speakWithPhoneVoice()
                return@launch
            }
            finishSpeech(session, true)
        }
    }

    /** Stops reading. The completion callback of the interrupted [speak] is not called. */
    fun stopSpeaking() {
        speechSession++
        neuralSpeech?.cancel()
        neuralSpeech = null
        chunks = emptyList()
        speechStartCallback = null
        speechCallback = null
        isSpeaking = false
        if (ttsReady) tts?.stop()
        unduckLater()
    }

    /** Frees the player, the speech engine and the background thread. */
    fun release() {
        if (released) return
        onMusicStateChanged = null
        onSpeechUnavailable = null
        stopSpeaking()
        stopMusic()
        released = true
        folderGeneration++
        releasePlayers()
        playlist = emptyList()
        shutdownTts()
        scope.cancel()
        executor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun scanFolder(treeUri: Uri): List<Uri> {
        val tracks = mutableListOf<Uri>()
        try {
            val folders = ArrayDeque<String>()
            val visited = mutableSetOf<String>()
            folders.add(DocumentsContract.getTreeDocumentId(treeUri))
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            while (folders.isNotEmpty() && !Thread.currentThread().isInterrupted) {
                val folderId = folders.removeFirst()
                if (!visited.add(folderId)) continue
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId)
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0) ?: continue
                        val mime = cursor.getString(1) ?: continue
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            folders.add(id)
                        } else if (isAudio(mime)) {
                            tracks.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, id))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to scan music folder" }
        }
        return tracks
    }

    private fun isAudio(mime: String): Boolean {
        // Playlists also use audio/* types but aren't tracks.
        return mime == "application/ogg" || (mime.startsWith("audio/") && !mime.endsWith("mpegurl"))
    }

    private fun resumePlayer() {
        val current = track
        when {
            current == null -> startTrack()
            current.prepared -> current.player.start()
            // Otherwise it starts once prepared.
        }
    }

    private fun startTrack(crossfade: Boolean = false) {
        val previous = track
        if (crossfade && previous?.prepared == true) {
            endingTracks.add(previous)
        } else {
            previous?.player?.release()
        }
        if (!crossfade) releaseEndingTracks()
        track = null
        if (scanning) return

        val newPlayer = MediaPlayer()
        val newTrack = Track(newPlayer, level = if (endingTracks.isEmpty()) 1f else 0f)
        track = newTrack
        try {
            newPlayer.setAudioAttributes(musicAttributes)
            newPlayer.setOnPreparedListener {
                if (newTrack !== track) return@setOnPreparedListener
                newTrack.prepared = true
                failedInARow = 0
                applyVolume()
                if (isMusicPlaying) newPlayer.start()
                startFades()
            }
            newPlayer.setOnCompletionListener {
                if (newTrack === track) advance()
            }
            newPlayer.setOnErrorListener { _, what, extra ->
                logcat(LogPriority.WARN) { "Music playback error $what/$extra" }
                if (newTrack === track) {
                    skipFailedTrack()
                } else if (endingTracks.remove(newTrack)) {
                    newPlayer.release()
                }
                true
            }
            if (usesLoops) {
                context.assets.openFd(loopPath(mood)).use { newPlayer.setDataSource(it) }
                newPlayer.isLooping = true
            } else {
                newPlayer.setDataSource(context, playlist[trackIndex])
            }
            newPlayer.prepareAsync()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to open music track" }
            // Posted to avoid recursion when many files in a row are unreadable.
            mainHandler.post { if (newTrack === track) skipFailedTrack() }
        }
    }

    private fun loopPath(mood: Mood) = "experience/music/${mood.name.lowercase()}.ogg"

    private fun advance() {
        if (playlist.isEmpty()) return
        trackIndex++
        if (trackIndex >= playlist.size) {
            val last = playlist.last()
            val reshuffled = playlist.shuffled()
            // Don't play the same track twice in a row.
            playlist = if (reshuffled.first() == last) reshuffled.drop(1) + last else reshuffled
            trackIndex = 0
        }
        if (isMusicPlaying) {
            startTrack()
        } else {
            releasePlayers()
        }
    }

    private fun skipFailedTrack() {
        releasePlayers()
        failedInARow++
        if (failedInARow >= playlist.size) {
            stopMusic()
        } else {
            advance()
        }
    }

    private fun stopMusic() {
        wantsPlayback = false
        pausedByFocusLoss = false
        pausePlayer()
        audioManager.abandonAudioFocusRequest(focusRequest)
        notifyMusicState()
    }

    private fun pausePlayer() {
        releaseEndingTracks()
        val current = track ?: return
        // pause() is an error on a player that is prepared but was never started.
        if (current.prepared && current.player.isPlaying) current.player.pause()
        current.level = 1f
        applyVolume()
    }

    private fun releasePlayers() {
        releaseEndingTracks()
        track?.player?.release()
        track = null
    }

    private fun releaseEndingTracks() {
        endingTracks.forEach { it.player.release() }
        endingTracks.clear()
    }

    private fun applyVolume() {
        for (audible in endingTracks + listOfNotNull(track)) {
            // Two different loops only stay equally loud through a crossfade on a sine curve
            val volume = musicVolume * duckLevel * sin(audible.level * PI.toFloat() / 2)
            audible.player.setVolume(volume, volume)
        }
    }

    private fun startFades() {
        mainHandler.removeCallbacks(fadeStep)
        fade()
    }

    /** Moves the volumes one step closer to where they should be and keeps going until they are there. */
    private fun fade() {
        val duckTarget = if (ducked) DUCK_FACTOR else 1f
        duckLevel = if (isMusicPlaying) {
            duckLevel.towards(duckTarget, (1 - DUCK_FACTOR) * FADE_STEP_MS / DUCK_FADE_MS)
        } else {
            duckTarget
        }

        val current = track
        // The old loop plays on until the new one is ready
        val crossfading = current?.prepared == true && current.level < 1f
        if (crossfading) {
            val step = FADE_STEP_MS / CROSSFADE_MS
            current.level = current.level.towards(1f, step)
            endingTracks.forEach { it.level = it.level.towards(0f, step) }
        }
        if (current?.level == 1f) releaseEndingTracks()
        applyVolume()

        if (isMusicPlaying && (crossfading || duckLevel != duckTarget)) {
            mainHandler.postDelayed(fadeStep, FADE_STEP_MS.toLong())
        }
    }

    private fun Float.towards(target: Float, step: Float): Float {
        return if (this < target) minOf(this + step, target) else maxOf(this - step, target)
    }

    private fun onAudioFocusChange(change: Int) {
        if (released) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> stopMusic()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (wantsPlayback) {
                    pausedByFocusLoss = true
                    pausePlayer()
                    notifyMusicState()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (pausedByFocusLoss) {
                    pausedByFocusLoss = false
                    resumePlayer()
                    notifyMusicState()
                }
            }
            // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK is handled by the system since Android 8.
        }
    }

    private fun notifyMusicState() {
        val playing = isMusicPlaying
        if (playing == reportedPlaying) return
        reportedPlaying = playing
        onMusicStateChanged?.invoke(playing)
    }

    private fun toChunks(text: String): List<String> {
        var rest = text.trim()
        // Manga lettering is usually all caps, which some engines spell out letter by letter.
        if (rest.none { it.isLowerCase() }) rest = rest.lowercase(Locale.US)
        rest = Pronunciation.respell(rest)

        val maxLength = TextToSpeech.getMaxSpeechInputLength() - 1
        val result = mutableListOf<String>()
        while (rest.length > maxLength) {
            val split = rest.lastIndexOf(' ', maxLength).takeIf { it > 0 } ?: maxLength
            result.add(rest.substring(0, split))
            rest = rest.substring(split).trim()
        }
        if (rest.isNotEmpty()) result.add(rest)
        return result
    }

    private fun createTts() {
        ttsReady = false
        var created: TextToSpeech? = null
        created = TextToSpeech(context) { status ->
            // Posted because the listener can run before the constructor has returned.
            mainHandler.post { onTtsInit(created, status) }
        }
        tts = created
    }

    private fun onTtsInit(engine: TextToSpeech?, status: Int) {
        if (released || engine == null || engine !== tts) return
        if (status != TextToSpeech.SUCCESS || !useEnglish(engine)) {
            logcat(LogPriority.ERROR) { "English text-to-speech is unavailable (status $status)" }
            // Shut down so the next speak() tries again, e.g. after voice data was installed.
            shutdownTts()
            if (isSpeaking) finishSpeech(speechSession, false)
            onSpeechUnavailable?.invoke()
            return
        }
        engine.setSpeechRate(SPEECH_RATE)
        engine.setOnUtteranceProgressListener(progressListener)
        ttsReady = true
        if (isSpeaking) enqueueSpeech()
    }

    /** Returns false if [engine] has no English. */
    private fun useEnglish(engine: TextToSpeech): Boolean {
        val languageSet = engine.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE
        val voice = findBestVoice(engine) ?: return languageSet
        return engine.setVoice(voice) == TextToSpeech.SUCCESS || languageSet
    }

    /** The best English voice that works offline, or null if there is none or [engine] doesn't list its voices. */
    private fun findBestVoice(engine: TextToSpeech): Voice? {
        // Some engines throw instead of returning nothing
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        val defaultName = runCatching { engine.voice }.getOrNull()?.name
        return voices
            .filter { voice ->
                voice.locale.language == Locale.ENGLISH.language &&
                    !voice.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
            }
            .maxWithOrNull(
                compareBy({ it.quality }, { it.locale.country == Locale.US.country }, { it.name == defaultName }),
            )
    }

    private fun enqueueSpeech() {
        val engine = tts ?: return
        val session = speechSession
        for ((index, chunk) in chunks.withIndex()) {
            if (index > 0 && chunk.startsText) {
                engine.playSilentUtterance(PAUSE_MS, TextToSpeech.QUEUE_ADD, "$session:pause")
            }
            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (engine.speak(chunk.text, queueMode, null, "$session:$index") != TextToSpeech.SUCCESS) {
                failSpeech(session)
                return
            }
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            mainHandler.post {
                val id = utteranceId ?: return@post
                if (id.substringBefore(':') != speechSession.toString()) return@post
                val chunk = id.substringAfter(':').toIntOrNull()?.let(chunks::getOrNull) ?: return@post
                if (chunk.startsText) speechStartCallback?.invoke(chunk.textIndex)
            }
        }

        override fun onDone(utteranceId: String?) {
            mainHandler.post {
                if (utteranceId == "$speechSession:${chunks.lastIndex}") finishSpeech(speechSession, true)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            onUtteranceFailed(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            onUtteranceFailed(utteranceId, voiceMissing = errorCode == TextToSpeech.ERROR_NOT_INSTALLED_YET)
        }

        // Called when something other than this class interrupts the speech.
        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            onUtteranceFailed(utteranceId)
        }
    }

    private fun onUtteranceFailed(utteranceId: String?, voiceMissing: Boolean = false) {
        mainHandler.post {
            // Stale ids from earlier sessions are ignored.
            if (!isSpeaking || utteranceId?.substringBefore(':') != speechSession.toString()) return@post
            failSpeech(speechSession)
            if (voiceMissing) {
                logcat(LogPriority.ERROR) { "English text-to-speech is unavailable (voice not downloaded)" }
                onSpeechUnavailable?.invoke()
            }
        }
    }

    private fun failSpeech(session: Int) {
        if (session != speechSession || !isSpeaking) return
        tts?.stop()
        finishSpeech(session, false)
    }

    private fun finishSpeech(session: Int, success: Boolean) {
        if (released || session != speechSession || !isSpeaking) return
        val callback = speechCallback
        speechStartCallback = null
        speechCallback = null
        chunks = emptyList()
        isSpeaking = false
        unduckLater()
        callback?.invoke(success)
    }

    /** Waits, so that music doesn't rise and drop again between two panels. */
    private fun unduckLater() {
        mainHandler.removeCallbacks(unduck)
        if (ducked) mainHandler.postDelayed(unduck, DUCK_HOLD_MS)
    }

    private fun shutdownTts() {
        tts?.shutdown()
        tts = null
        ttsReady = false
    }

    /** @property level place in a crossfade, from 0 (silent) to 1. */
    private class Track(val player: MediaPlayer, var level: Float) {
        var prepared = false
    }

    /**
     * Text short enough for the speech engine.
     *
     * @property textIndex which of the texts given to [speak] it is part of.
     */
    private class Chunk(val text: String, val textIndex: Int, val startsText: Boolean)

    private companion object {
        const val DUCK_FACTOR = 0.2f
        const val DUCK_FADE_MS = 300f
        const val DUCK_HOLD_MS = 1800L
        const val CROSSFADE_MS = 2000f
        const val FADE_STEP_MS = 20

        const val SPEECH_RATE = 0.95f
        const val PAUSE_MS = 350L
    }
}
