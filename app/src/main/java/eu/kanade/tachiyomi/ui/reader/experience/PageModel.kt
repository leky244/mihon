package eu.kanade.tachiyomi.ui.reader.experience

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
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
import tachiyomi.core.common.util.system.logcat
import java.io.Closeable
import java.nio.FloatBuffer
import java.util.concurrent.Executors

/**
 * Runs a model that looks at square images of [inputSize] pixels on the device.
 *
 * It only gives hints, so pages are shown without it until it is downloaded and when it fails.
 * Nothing works after [close].
 */
class PageModel(
    private val name: String,
    private val file: ModelFile,
    private val inputSize: Int,
    private val threads: Int,
) : Closeable {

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
            if (!file.exists()) file.download()
            logcat(LogPriority.INFO) { "$name ready" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "$name could not be downloaded" }
        }
    }

    /**
     * Starts [look], which gets a function that runs the model on an input. The result is null without the model.
     *
     * It goes on by itself, because a running model can't be interrupted, so cancel it when the result isn't needed
     * anymore.
     */
    fun <T : Any> start(look: CoroutineScope.(run: (FloatArray) -> FloatArray) -> T): Deferred<T?> = scope.async {
        try {
            if (!file.exists()) return@async null
            val openedSession = session ?: openSession().also { session = it }
            val startedAt = SystemClock.elapsedRealtime()
            val result = look { input ->
                ensureActive()
                run(openedSession, input)
            }
            val pageDuration = SystemClock.elapsedRealtime() - startedAt
            mutableDuration.value = pageDuration
            logcat(LogPriority.INFO) { "$name took $pageDuration ms: $result" }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "$name failed" }
            null
        }
    }

    override fun close() {
        scope.cancel()
        // After whatever the worker is still doing, as a session in use can't be closed
        worker.executor.execute { session?.close() }
        worker.close()
    }

    private fun run(openedSession: OrtSession, values: FloatArray): FloatArray {
        val shape = longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape).use { images ->
            openedSession.run(mapOf(openedSession.inputNames.first() to images)).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                return FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
        }
    }

    private fun openSession(): OrtSession {
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(threads)
        // Threads that wait by spinning take the processor from the rest of the app
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        return environment.createSession(file.path, options)
    }
}

/** The ARGB pixels of [area] scaled to [width] by [height]. */
fun Bitmap.scaledPixels(area: PageRect, width: Int, height: Int): IntArray {
    var scaled = Bitmap.createBitmap(this, area.left, area.top, area.width, area.height)
    // By halves, because thin outlines would get lost in one big step
    while (scaled.width >= 2 * width) scaled = scaled.scale(scaled.width / 2, scaled.height / 2)
    scaled = scaled.scale(width, height)
    return IntArray(width * height).also { scaled.getPixels(it, 0, width, 0, 0, width, height) }
}
