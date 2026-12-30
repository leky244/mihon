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
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Background music from a user-picked folder and English text-to-speech for experience mode.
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
    private var player: MediaPlayer? = null
    private var prepared = false
    private var wantsPlayback = false
    private var pausedByFocusLoss = false
    private var failedInARow = 0
    private var folderGeneration = 0
    private var scanning = false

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
    private var chunks = emptyList<String>()
    private var speechCallback: ((Boolean) -> Unit)? = null

    /** True from [speak] until everything has been read, has failed or has been stopped. */
    var isSpeaking = false
        private set

    /**
     * Sets the music folder, a tree [Uri] from `ACTION_OPEN_DOCUMENT_TREE`, or null to clear it.
     * Subfolders are included. Scanning happens in the background; [onLoaded] receives the number of tracks.
     * If [play] was already requested, playback starts when the scan finishes.
     */
    fun setMusicFolder(treeUri: Uri?, onLoaded: (trackCount: Int) -> Unit = {}) {
        if (released) return
        val generation = ++folderGeneration
        releasePlayer()
        playlist = emptyList()
        trackIndex = 0
        failedInARow = 0
        scanning = treeUri != null
        if (treeUri == null) {
            stopMusic()
            onLoaded(0)
            return
        }
        // Keeps access after an app restart. Fails harmlessly if the grant isn't persistable.
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        executor.execute {
            val tracks = scanFolder(treeUri).shuffled()
            mainHandler.post {
                if (released || generation != folderGeneration) return@post
                scanning = false
                playlist = tracks
                trackIndex = 0
                if (tracks.isEmpty()) {
                    stopMusic()
                } else if (isMusicPlaying) {
                    startTrack()
                }
                onLoaded(tracks.size)
            }
        }
    }

    /** Starts or resumes music. Does nothing if no folder with tracks has been set. */
    fun play() {
        if (released || (!scanning && playlist.isEmpty())) return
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

    /** Skips to the next track. Keeps the paused or playing state. */
    fun next() {
        if (released || playlist.isEmpty()) return
        failedInARow = 0
        advance()
    }

    /**
     * Reads [texts] aloud in English, in order, replacing anything currently being read.
     *
     * [onComplete] receives true when everything has been read, or false if text-to-speech
     * is unavailable or fails. It is not called if [stopSpeaking], [release] or another
     * [speak] call interrupts.
     */
    fun speak(texts: List<String>, onComplete: (success: Boolean) -> Unit = {}) {
        if (released) return
        stopSpeaking()
        val session = speechSession
        chunks = texts.flatMap(::toChunks)
        speechCallback = onComplete
        isSpeaking = true
        if (chunks.isEmpty()) {
            mainHandler.post { finishSpeech(session, true) }
            return
        }
        applyVolume()
        when {
            tts == null -> createTts()
            ttsReady -> enqueueSpeech()
            // Otherwise initialization is pending and will enqueue.
        }
    }

    /** Stops reading. The completion callback of the interrupted [speak] is not called. */
    fun stopSpeaking() {
        speechSession++
        chunks = emptyList()
        speechCallback = null
        isSpeaking = false
        if (ttsReady) tts?.stop()
        applyVolume()
    }

    /** Frees the player, the speech engine and the background thread. */
    fun release() {
        if (released) return
        onMusicStateChanged = null
        stopSpeaking()
        stopMusic()
        released = true
        folderGeneration++
        releasePlayer()
        playlist = emptyList()
        shutdownTts()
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
        val current = player
        when {
            current == null -> startTrack()
            prepared -> current.start()
            // Otherwise it starts once prepared.
        }
    }

    private fun startTrack() {
        releasePlayer()
        val uri = playlist.getOrNull(trackIndex) ?: return
        val newPlayer = MediaPlayer()
        player = newPlayer
        try {
            newPlayer.setAudioAttributes(musicAttributes)
            newPlayer.setOnPreparedListener {
                if (it !== player) return@setOnPreparedListener
                prepared = true
                failedInARow = 0
                applyVolume()
                if (isMusicPlaying) it.start()
            }
            newPlayer.setOnCompletionListener {
                if (it === player) advance()
            }
            newPlayer.setOnErrorListener { failed, what, extra ->
                logcat(LogPriority.WARN) { "Music playback error $what/$extra" }
                if (failed === player) skipFailedTrack()
                true
            }
            newPlayer.setDataSource(context, uri)
            newPlayer.prepareAsync()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to open music track" }
            // Posted to avoid recursion when many files in a row are unreadable.
            mainHandler.post { if (newPlayer === player) skipFailedTrack() }
        }
    }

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
            releasePlayer()
        }
    }

    private fun skipFailedTrack() {
        releasePlayer()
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
        // pause() is an error on a player that is prepared but was never started.
        if (prepared && player?.isPlaying == true) player?.pause()
    }

    private fun releasePlayer() {
        prepared = false
        player?.release()
        player = null
    }

    private fun applyVolume() {
        val volume = if (isSpeaking) musicVolume * DUCK_FACTOR else musicVolume
        player?.setVolume(volume, volume)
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
        if (status != TextToSpeech.SUCCESS || engine.setLanguage(Locale.US) < TextToSpeech.LANG_AVAILABLE) {
            logcat(LogPriority.ERROR) { "English text-to-speech is unavailable (status $status)" }
            // Shut down so the next speak() tries again, e.g. after voice data was installed.
            shutdownTts()
            if (isSpeaking) finishSpeech(speechSession, false)
            return
        }
        engine.setOnUtteranceProgressListener(progressListener)
        ttsReady = true
        if (isSpeaking) enqueueSpeech()
    }

    private fun enqueueSpeech() {
        val engine = tts ?: return
        val session = speechSession
        for ((index, chunk) in chunks.withIndex()) {
            val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            if (engine.speak(chunk, queueMode, null, "$session:$index") != TextToSpeech.SUCCESS) {
                failSpeech(session)
                return
            }
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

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
            onUtteranceFailed(utteranceId)
        }

        // Called when something other than this class interrupts the speech.
        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            onUtteranceFailed(utteranceId)
        }
    }

    private fun onUtteranceFailed(utteranceId: String?) {
        mainHandler.post {
            // Stale ids from earlier sessions are ignored.
            if (utteranceId?.substringBefore(':') == speechSession.toString()) failSpeech(speechSession)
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
        speechCallback = null
        chunks = emptyList()
        isSpeaking = false
        applyVolume()
        callback?.invoke(success)
    }

    private fun shutdownTts() {
        tts?.shutdown()
        tts = null
        ttsReady = false
    }

    private companion object {
        const val DUCK_FACTOR = 0.2f
    }
}
