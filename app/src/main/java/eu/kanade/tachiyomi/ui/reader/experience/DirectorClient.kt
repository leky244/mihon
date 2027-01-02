package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Has Gemini read the pages of a manga: their panels in reading order and who says what.
 *
 * One page at a time, so that the model is told who was met on the pages before. Its answers are kept, as each is
 * paid for or counted against a daily limit.
 *
 * @param key the user's key for the Gemini API.
 * @param keptCast where the cast of this manga is kept between sessions.
 * @param url where the model is asked, which is another place in tests.
 */
class DirectorClient(
    context: Context,
    client: OkHttpClient,
    private val key: String,
    private val title: String,
    private val keptCast: Preference<String>,
    private val url: String,
) : Closeable {

    // The answer comes all at once, after the model has thought about the page
    private val client = client.newBuilder()
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()
    private val answers = File(context.cacheDir, "experience_director")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val turn = Mutex()

    val cast = Cast(
        try {
            Json.decodeFromString<List<CastMember>>(keptCast.get().ifEmpty { "[]" })
        } catch (e: SerializationException) {
            logcat(LogPriority.ERROR, e) { "The kept cast can't be read, so it starts anew" }
            emptyList()
        },
    )

    private val mutableFailure = MutableStateFlow<Int?>(null)

    /** Why the last page wasn't read: an HTTP status, [NO_CONNECTION] or [NO_ANSWER]. Null once a page is read. */
    val failure = mutableFailure.asStateFlow()

    /**
     * Starts reading a page. It isn't cancelled along with whoever waits for it, as an answer underway is worth
     * keeping for the next time.
     */
    fun start(bitmap: Bitmap, rightToLeft: Boolean): Deferred<PageDirection?> = scope.async {
        val image = jpeg(bitmap)
        val kept = File(answers, "${sha256(image)}-${Director.question}.json")
        turn.withLock {
            val direction = if (kept.exists()) {
                DirectorAnswer.read(kept.readText(), bitmap.width, bitmap.height)
            } else {
                ask(image, rightToLeft)?.let { answer ->
                    DirectorAnswer.read(answer, bitmap.width, bitmap.height).also { read ->
                        if (read == null) {
                            logcat(LogPriority.WARN) { "Director's answer can't be read: ${answer.take(200)}" }
                            mutableFailure.value = NO_ANSWER
                        } else {
                            answers.mkdirs()
                            kept.writeText(answer)
                            mutableFailure.value = null
                        }
                    }
                }
            }
            if (direction != null && cast.meet(direction.characters)) keptCast.set(Json.encodeToString(cast.members))
            direction
        }
    }

    /** Gives the character called [name] the [voice] the user chose for them. */
    fun choose(name: String, voice: String) {
        cast.choose(name, voice)
        keptCast.set(Json.encodeToString(cast.members))
    }

    override fun close() {
        scope.cancel()
    }

    /** What the model wrote about the page, or null if it couldn't be asked. */
    private suspend fun ask(image: ByteArray, rightToLeft: Boolean): String? {
        val prompt = Director.prompt(title, rightToLeft, cast.known())
        val body = DirectorAnswer.request(prompt, Base64.getEncoder().encodeToString(image))
        val request = POST(
            url = url,
            headers = Headers.headersOf("x-goog-api-key", key),
            body = body.toRequestBody("application/json".toMediaType()),
        )
        val startedAt = SystemClock.elapsedRealtime()
        return try {
            client.newCall(request).await().use { response -> answerIn(response, startedAt) }
        } catch (e: IOException) {
            logcat(LogPriority.WARN, e) { "Director couldn't be reached" }
            mutableFailure.value = NO_CONNECTION
            null
        }
    }

    private fun answerIn(response: Response, startedAt: Long): String? {
        if (!response.isSuccessful) {
            val reason = response.body.string().take(300)
            logcat(LogPriority.WARN) { "Director was refused with ${response.code}: $reason" }
            mutableFailure.value = response.code
            return null
        }
        val answer = DirectorAnswer.text(response.body.string())
        val duration = SystemClock.elapsedRealtime() - startedAt
        logcat(LogPriority.INFO) { "Director read a page in $duration ms" }
        if (answer == null) mutableFailure.value = NO_ANSWER
        return answer
    }

    private fun jpeg(bitmap: Bitmap): ByteArray {
        val scale = MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height)
        val scaled = if (scale < 1) {
            val width = (bitmap.width * scale).roundToInt()
            val height = (bitmap.height * scale).roundToInt()
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        } else {
            bitmap
        }
        val output = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
        if (scaled !== bitmap) scaled.recycle()
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val URL = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"

        const val NO_CONNECTION = 0
        const val NO_ANSWER = 1

        /** Enough for lettering to be read, in as few tokens as that takes. */
        private const val MAX_SIDE = 1536
        private const val JPEG_QUALITY = 85
        private const val READ_TIMEOUT_SECONDS = 90L
    }
}
