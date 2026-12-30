package eu.kanade.tachiyomi.ui.reader.experience

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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

    // Used only on the worker
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var session: OrtSession? = null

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

    suspend fun find(bitmap: Bitmap): DetectedText {
        if (!model.exists()) return DetectedText.NONE
        return try {
            withContext(worker) {
                val openedSession = session ?: openSession().also { session = it }
                val startedAt = SystemClock.elapsedRealtime()
                val pieces = BubbleBoxes.findPieces(bitmap.width, bitmap.height)
                val outputs = pieces.map { piece ->
                    ensureActive()
                    run(openedSession, bitmap, piece)
                }
                val detected = BubbleBoxes.merge(pieces, outputs, bitmap.height)
                logcat(LogPriority.INFO) {
                    "Bubble detector took ${SystemClock.elapsedRealtime() - startedAt} ms for ${pieces.size} pieces: " +
                        "bubbles ${detected.bubbles}, free text ${detected.freeText}"
                }
                detected
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Bubble detector failed" }
            DetectedText.NONE
        }
    }

    override fun close() {
        // After whatever the worker is still doing, as a session in use can't be closed
        worker.executor.execute { session?.close() }
        worker.close()
    }

    private fun run(openedSession: OrtSession, bitmap: Bitmap, piece: PageRect): FloatArray {
        val pixels = IntArray(piece.width * piece.height)
        bitmap.getPixels(pixels, 0, piece.width, piece.left, piece.top, piece.width, piece.height)
        val input = FloatBuffer.wrap(BubbleBoxes.toInput(pixels, piece.width, piece.height))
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
        return environment.createSession(model.path, options)
    }
}
