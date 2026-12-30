package eu.kanade.tachiyomi.ui.reader.experience

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** A model that is downloaded once from [url] and kept as [file]. */
class ModelFile(
    client: OkHttpClient,
    private val file: File,
    private val url: String,
    private val size: Long,
    private val sha256: String,
) {

    private val client = client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build()

    val path: String get() = file.path

    fun exists(): Boolean = file.exists()

    /** Goes on where an earlier download stopped. [onProgress] gets the share that is done, from 0 to 1. */
    suspend fun download(onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        val partial = File(file.path + ".part")
        if (partial.length() < size) downloadRest(partial, onProgress)
        if (hash(partial) != sha256) {
            // Kept if it only ended early, to go on from there
            if (partial.length() >= size) partial.delete()
            throw IOException("${file.name} is incomplete or damaged")
        }
        if (!partial.renameTo(file)) throw IOException("${file.name} could not be saved")
    }

    private suspend fun downloadRest(partial: File, onProgress: (Float) -> Unit) {
        val headers = Headers.headersOf("Range", "bytes=${partial.length()}-")
        client.newCall(GET(url, headers)).await().use { response ->
            if (!response.isSuccessful) throw HttpException(response.code)
            // The whole file comes with any other code than 206
            val isRest = response.code == 206
            var done = if (isRest) partial.length() else 0
            FileOutputStream(partial, isRest).use { output ->
                val input = response.body.byteStream()
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    done += count
                    onProgress(done.toFloat() / size)
                }
            }
        }
    }

    private fun hash(partial: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        partial.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
