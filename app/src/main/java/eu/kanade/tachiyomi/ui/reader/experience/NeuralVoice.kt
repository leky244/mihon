package eu.kanade.tachiyomi.ui.reader.experience

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.Headers
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

/**
 * Reads English aloud with the Kokoro speech model on the device. The model is downloaded once.
 *
 * Speech takes about as long to make as to play on a slower phone, so [prepare] what comes next.
 *
 * All methods must be called from the main thread. Nothing works after [close].
 */
class NeuralVoice(context: Context, client: OkHttpClient) : Closeable {

    sealed interface State {
        data object Missing : State
        data class Downloading(val percent: Int) : State
        data object Ready : State
        data object Failed : State
    }

    private val assets = context.applicationContext.assets
    private val client = client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build()
    private val folder = File(context.filesDir, "experience_voice")
    private val model = File(folder, "kokoro-82m-v1.0-q8.onnx")

    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Used only on the worker
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null
    private var madeMillis = 0L
    private var makingMillis = 0L
    private val phonemizer by lazy { Phonemizer(assets.open("experience/voice/pronunciation_en_us.tsv").readBytes()) }
    private val styles by lazy {
        val bytes = assets.open("experience/voice/am_fenrir.bin").readBytes()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    }

    /** Speech by its text, the least recently used first. */
    private val speech = LinkedHashMap<String, Deferred<ShortArray>>(16, 0.75f, true)
    private var upcoming = emptyList<String>()
    private var isPreparing = false

    private val mutableState = MutableStateFlow(if (model.exists()) State.Ready else State.Missing)
    val state = mutableState.asStateFlow()

    private val mutableSpeed = MutableStateFlow<Float?>(null)

    /** How many seconds of speech are made in a second on average, or null before the first one. */
    val speed = mutableSpeed.asStateFlow()

    /** Downloads the model, going on where an earlier download stopped. */
    fun download() {
        if (state.value !is State.Missing && state.value !is State.Failed) return
        mutableState.value = State.Downloading(0)
        scope.launch {
            mutableState.value = try {
                withContext(Dispatchers.IO) { downloadModel() }
                logcat(LogPriority.INFO) { "Neural voice downloaded" }
                State.Ready
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Neural voice could not be downloaded" }
                State.Failed
            }
        }
    }

    /** Makes the speech for [texts] ahead of time, in this order, instead of what was asked for before. */
    fun prepare(texts: List<String>) {
        upcoming = texts.take(MAX_AHEAD)
        if (isPreparing || state.value != State.Ready) return
        isPreparing = true
        scope.launch {
            try {
                // One at a time, so that something to be said now doesn't have to wait for all of it
                while (true) {
                    val text = upcoming.firstOrNull { it !in speech } ?: break
                    speechFor(text).await()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Speech could not be prepared" }
            } finally {
                isPreparing = false
            }
        }
    }

    /** Says [text] and returns when it is over. Cancelling stops it at once. */
    suspend fun say(text: String) {
        val samples = speechFor(text).await()
        if (samples.isNotEmpty()) play(samples)
    }

    override fun close() {
        scope.cancel()
        // After whatever the worker is still doing, as a session in use can't be closed
        worker.executor.execute { session?.close() }
        worker.close()
    }

    private fun speechFor(text: String): Deferred<ShortArray> {
        speech[text]?.takeUnless { it.isCancelled }?.let { return it }
        while (speech.size >= MAX_KEPT) speech.remove(speech.keys.first())
        return scope.async(worker) { synthesize(text) }.also { speech[text] = it }
    }

    private fun synthesize(text: String): ShortArray {
        val phonemes = split(phonemizer.phonemize(text))
        val openedSession = session ?: openSession().also { session = it }
        // Loading happens only once, so it doesn't count towards the speed
        val startedAt = SystemClock.elapsedRealtime()
        val parts = phonemes.map { run(it, openedSession) }
        val samples = ShortArray(parts.sumOf { it.size })
        var position = 0
        for (part in parts) {
            part.copyInto(samples, position)
            position += part.size
        }
        val length = samples.size * 1000L / SAMPLE_RATE
        val duration = SystemClock.elapsedRealtime() - startedAt
        logcat(LogPriority.INFO) { "Neural voice made $length ms in $duration ms" }
        if (length > 0) {
            madeMillis += length
            makingMillis += duration.coerceAtLeast(1)
            mutableSpeed.value = madeMillis.toFloat() / makingMillis
        }
        return samples
    }

    /** Cuts what is too long for the model after a sentence, or else between words. */
    private fun split(phonemes: String): List<String> {
        val parts = mutableListOf<String>()
        var rest = phonemes
        while (rest.length > MAX_PHONEMES) {
            val window = rest.take(MAX_PHONEMES)
            val end = window.indexOfLast { it in ".!?…" }.takeIf { it > 0 } ?: window.lastIndexOf(' ')
            val cut = if (end > 0) end + 1 else MAX_PHONEMES
            parts += rest.take(cut)
            rest = rest.drop(cut)
        }
        parts += rest
        return parts.map { it.trim() }.filter { part -> part.any { it.isLetter() } }
    }

    private fun run(phonemes: String, openedSession: OrtSession): ShortArray {
        val tokens = phonemes.mapNotNull { TOKENS[it] }
        val input = LongArray(tokens.size + 2)
        tokens.forEachIndexed { index, token -> input[index + 1] = token.toLong() }
        // The voice comes in one style for each length
        val style = FloatArray(STYLE_SIZE)
        styles.position(min(tokens.size, styles.capacity() / STYLE_SIZE - 1) * STYLE_SIZE)
        styles.get(style)

        fun tensor(values: FloatArray, vararg shape: Long) =
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)
        val inputs = mapOf(
            "input_ids" to
                OnnxTensor.createTensor(environment, LongBuffer.wrap(input), longArrayOf(1, input.size.toLong())),
            "style" to tensor(style, 1, STYLE_SIZE.toLong()),
            "speed" to tensor(floatArrayOf(1f), 1),
        )
        try {
            openedSession.run(inputs).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                val samples = FloatArray(buffer.remaining())
                buffer.get(samples)
                return trim(samples)
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    private fun openSession(): OrtSession {
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads((Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4))
        return environment.createSession(model.path, options)
    }

    /** Leaves out the silence around the speech, except for a moment. */
    private fun trim(samples: FloatArray): ShortArray {
        val first = samples.indexOfFirst { abs(it) > SILENCE }
        if (first < 0) return ShortArray(0)
        val from = maxOf(0, first - SAMPLE_RATE / 20)
        val to = minOf(samples.size, samples.indexOfLast { abs(it) > SILENCE } + SAMPLE_RATE / 10)
        val loudness = min(MAX_GAIN, PEAK / samples.maxOf { abs(it) })
        return ShortArray(to - from) { (samples[from + it] * loudness * Short.MAX_VALUE).toInt().toShort() }
    }

    private suspend fun play(samples: ShortArray) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * Short.SIZE_BYTES)
            .build()
        try {
            track.write(samples, 0, samples.size)
            track.play()
            // Ends by the clock as well, in case the position stops short of the end
            val endsBy = SystemClock.elapsedRealtime() + samples.size * 1000L / SAMPLE_RATE + 1000
            while (track.playbackHeadPosition < samples.size && SystemClock.elapsedRealtime() < endsBy) delay(20)
        } finally {
            track.release()
        }
    }

    private suspend fun downloadModel() {
        folder.mkdirs()
        val partial = File(folder, "${model.name}.part")
        if (partial.length() < MODEL_SIZE) {
            val headers = Headers.headersOf("Range", "bytes=${partial.length()}-")
            client.newCall(GET(MODEL_URL, headers)).await().use { response ->
                if (!response.isSuccessful) throw HttpException(response.code)
                // The whole file comes with any other code than 206
                val isRest = response.code == 206
                var size = if (isRest) partial.length() else 0
                FileOutputStream(partial, isRest).use { output ->
                    val input = response.body.byteStream()
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        size += count
                        mutableState.value = State.Downloading((size * 100 / MODEL_SIZE).toInt().coerceAtMost(99))
                    }
                }
            }
        }
        if (sha256(partial) != MODEL_SHA256) {
            // Kept if it only ended early, to go on from there
            if (partial.length() >= MODEL_SIZE) partial.delete()
            throw IOException("The speech model is incomplete or damaged")
        }
        if (!partial.renameTo(model)) throw IOException("The speech model could not be saved")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MODEL_SIZE = 92_361_116L
        private const val MODEL_SHA256 = "fbae9257e1e05ffc727e951ef9b9c98418e6d79f1c9b6b13bd59f5c9028a1478"
        private const val MODEL_URL =
            "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/main/onnx/model_quantized.onnx"

        private const val SAMPLE_RATE = 24_000
        private const val STYLE_SIZE = 256

        /** The model takes 510 at most, but sounds rushed long before that. */
        private const val MAX_PHONEMES = 300
        private const val MAX_AHEAD = 24
        private const val MAX_KEPT = 40

        private const val SILENCE = 0.01f
        private const val PEAK = 0.9f
        private const val MAX_GAIN = 3f

        /** The numbers of the phonemes in the model's vocabulary. */
        private val TOKENS = mapOf(
            ' ' to 16, ';' to 1, ':' to 2, ',' to 3, '.' to 4, '!' to 5, '?' to 6, '—' to 9,
            '…' to 10, '"' to 11, '(' to 12, ')' to 13, '“' to 14, '”' to 15, 'A' to 24, 'I' to 25,
            'O' to 31, 'Q' to 33, 'W' to 39, 'Y' to 41, 'ᵊ' to 42, 'a' to 43, 'b' to 44, 'c' to 45,
            'd' to 46, 'e' to 47, 'f' to 48, 'h' to 50, 'i' to 51, 'j' to 52, 'k' to 53, 'l' to 54,
            'm' to 55, 'n' to 56, 'o' to 57, 'p' to 58, 'r' to 60, 's' to 61, 't' to 62, 'u' to 63,
            'v' to 64, 'w' to 65, 'x' to 66, 'y' to 67, 'z' to 68, 'ɑ' to 69, 'ɐ' to 70, 'ɒ' to 71,
            'æ' to 72, 'ɔ' to 76, 'ð' to 81, 'ʤ' to 82, 'ə' to 83, 'ɚ' to 85, 'ɛ' to 86, 'ɜ' to 87,
            'ɡ' to 92, 'ɪ' to 102, 'ŋ' to 112, 'ɹ' to 123, 'ɾ' to 125, 'ʃ' to 131, 'ʧ' to 133, 'ʊ' to 135,
            'ʌ' to 138, 'ʒ' to 147, 'ʔ' to 148, 'ˈ' to 156, 'ˌ' to 157, 'ː' to 158, 'ᵻ' to 177,
        )
    }
}
