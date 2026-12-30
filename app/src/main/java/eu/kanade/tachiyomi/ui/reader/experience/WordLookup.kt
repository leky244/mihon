package eu.kanade.tachiyomi.ui.reader.experience

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class WordDefinition(val word: String, val phonetic: String?, val senses: List<WordSense>)

data class WordSense(val partOfSpeech: String, val definition: String, val example: String?)

/**
 * English definitions from dictionaryapi.dev (the looked up word is sent to that service) and on-device
 * English to Czech translation with ML Kit.
 *
 * @param client the app's client, `NetworkHelper.client`.
 */
class WordLookup(private val client: OkHttpClient) : Closeable {

    private val json = Json { ignoreUnknownKeys = true }

    private val translator = lazy<Translator> {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.CZECH)
                .build(),
        )
    }

    /**
     * Returns null if the dictionary does not have the word.
     *
     * @throws java.io.IOException on network failure.
     * @throws HttpException on any other unsuccessful response.
     * @throws kotlinx.serialization.SerializationException on an unexpected response body.
     */
    suspend fun define(word: String): WordDefinition? = withContext(Dispatchers.IO) {
        val url = BASE_URL.toHttpUrl().newBuilder()
            .addPathSegment(word.trim().lowercase())
            .build()

        client.newCall(GET(url)).await().use { response ->
            if (response.code == 404) return@withContext null
            if (!response.isSuccessful) throw HttpException(response.code)

            val entries = json.decodeFromString<List<Entry>>(response.body.string())
            // The first sense of each part of speech is enough for a quick, simple explanation.
            val senses = entries
                .flatMap { it.meanings }
                .distinctBy { it.partOfSpeech }
                .mapNotNull { meaning ->
                    meaning.definitions.firstOrNull()?.let {
                        WordSense(meaning.partOfSpeech, it.definition, it.example)
                    }
                }
                .take(MAX_SENSES)

            if (senses.isEmpty()) {
                null
            } else {
                WordDefinition(
                    word = entries.first().word,
                    phonetic = entries.firstNotNullOfOrNull { it.phonetic },
                    senses = senses,
                )
            }
        }
    }

    /**
     * Translates a word or a sentence into Czech. The first call downloads the language model (about 30 MB),
     * after that it works offline.
     *
     * @param requireWifi only allow the model to be downloaded over Wi-Fi.
     */
    suspend fun translateToCzech(text: String, requireWifi: Boolean = false): String {
        val conditions = DownloadConditions.Builder()
            .apply { if (requireWifi) requireWifi() }
            .build()
        translator.value.downloadModelIfNeeded(conditions).awaitDone()
        // Lettering in all caps translates badly.
        val input = if (text.none { it.isLowerCase() }) text.lowercase() else text
        return translator.value.translate(input).awaitDone()
    }

    override fun close() {
        if (translator.isInitialized()) translator.value.close()
    }

    private suspend fun <T> Task<T>.awaitDone(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
        addOnCanceledListener { continuation.cancel() }
    }

    @Serializable
    private data class Entry(
        val word: String,
        val phonetic: String? = null,
        val meanings: List<Meaning> = emptyList(),
    )

    @Serializable
    private data class Meaning(val partOfSpeech: String = "", val definitions: List<Definition> = emptyList())

    @Serializable
    private data class Definition(val definition: String, val example: String? = null)

    private companion object {
        const val BASE_URL = "https://api.dictionaryapi.dev/api/v2/entries/en"
        const val MAX_SENSES = 3
    }
}
