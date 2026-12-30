package eu.kanade.tachiyomi.ui.reader.experience

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.core.graphics.scale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.common.util.system.logcat
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.Executors

/**
 * Finds speech bubbles on the device with a small model, ascon-bubble by drmzero (Apache License 2.0).
 *
 * It only helps [BubbleReader], so pages are read without it until it is downloaded and when it fails.
 * Nothing works after [close].
 */
class BubbleDetector(context: Context, client: OkHttpClient) : Closeable {

    private val model = ModelFile(
        client = client,
        file = File(context.filesDir, "experience_bubbles/ascon-bubble-tiny-int8.onnx"),
        url = "https://huggingface.co/drmzero/ascon-bubble/resolve/" +
            "9a9c036fa366de697566392019ac4ec62003ab03/ascon-bubble-tiny-int8.onnx",
        size = 5_591_095,
        sha256 = "50801cf1f07cb3bdb72ef5cef946f7107004d1cddf099c3b08902e95f4038d64",
    )
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + worker)

    // Used only on the worker
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null

    private val mutableDuration = MutableStateFlow<Long?>(null)

    /** How many milliseconds the last page took, or null before the first one. */
    val duration = mutableDuration.asStateFlow()

    /** Downloads the model unless it is there already. */
    suspend fun prepare() {
        try {
            if (!model.exists()) model.download()
            logcat(LogPriority.INFO) { "Bubble detector ready" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Bubble detector could not be downloaded" }
        }
    }

    /**
     * Starts looking for bubbles. It goes on by itself, because a piece that is being looked at can't be interrupted,
     * so cancel it when the result isn't needed anymore.
     */
    fun start(bitmap: Bitmap): Deferred<DetectedText> = scope.async {
        try {
            if (model.exists()) detect(bitmap) else DetectedText.NONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Bubble detector failed" }
            DetectedText.NONE
        }
    }

    override fun close() {
        scope.cancel()
        // After whatever the worker is still doing, as a session in use can't be closed
        worker.executor.execute { session?.close() }
        worker.close()
    }

    private fun CoroutineScope.detect(bitmap: Bitmap): DetectedText {
        val openedSession = session ?: openSession().also { session = it }
        val startedAt = SystemClock.elapsedRealtime()
        val pieces = BubbleBoxes.findPieces(bitmap.width, bitmap.height)
        var preparing = 0L
        val outputs = pieces.map { piece ->
            ensureActive()
            val pieceStartedAt = SystemClock.elapsedRealtime()
            val input = prepareInput(bitmap, piece)
            preparing += SystemClock.elapsedRealtime() - pieceStartedAt
            run(openedSession, input)
        }
        val detected = BubbleBoxes.merge(pieces, outputs, bitmap.height)
        val pageDuration = SystemClock.elapsedRealtime() - startedAt
        mutableDuration.value = pageDuration
        logcat(LogPriority.INFO) {
            "Bubble detector took $pageDuration ms, $preparing ms of it to prepare " +
                "${pieces.size} pieces: bubbles ${detected.bubbles}, free text ${detected.freeText}"
        }
        return detected
    }

    private fun prepareInput(bitmap: Bitmap, piece: PageRect): FloatArray {
        val (width, height) = BubbleBoxes.scaledSize(piece.width, piece.height)
        var scaled = Bitmap.createBitmap(bitmap, piece.left, piece.top, piece.width, piece.height)
        // By halves, because thin outlines would get lost in one big step
        while (scaled.width >= 2 * width) scaled = scaled.scale(scaled.width / 2, scaled.height / 2)
        scaled = scaled.scale(width, height)
        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        return BubbleBoxes.toInput(pixels, width)
    }

    private fun run(openedSession: OrtSession, values: FloatArray): FloatArray {
        val input = FloatBuffer.wrap(values)
        val side = BubbleBoxes.INPUT_SIZE.toLong()
        OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, side, side)).use { images ->
            openedSession.run(mapOf(openedSession.inputNames.first() to images)).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
    }

    private fun openSession(): OrtSession {
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(2)
        // Threads that wait by spinning take the processor from the rest of the app
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        return environment.createSession(model.path, options)
    }
}
