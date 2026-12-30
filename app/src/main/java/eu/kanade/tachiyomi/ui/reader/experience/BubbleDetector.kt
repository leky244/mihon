package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Deferred
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File

/** Finds speech bubbles with a small model, ascon-bubble by drmzero (Apache License 2.0). */
class BubbleDetector(context: Context, client: OkHttpClient) : Closeable {

    private val model = PageModel(
        name = "Bubble detector",
        file = ModelFile(
            client = client,
            file = File(context.filesDir, "experience_bubbles/ascon-bubble-tiny-int8.onnx"),
            url = "https://huggingface.co/drmzero/ascon-bubble/resolve/" +
                "9a9c036fa366de697566392019ac4ec62003ab03/ascon-bubble-tiny-int8.onnx",
            size = 5_591_095,
            sha256 = "50801cf1f07cb3bdb72ef5cef946f7107004d1cddf099c3b08902e95f4038d64",
        ),
        inputSize = BubbleBoxes.INPUT_SIZE,
        threads = 2,
    )

    val duration get() = model.duration

    suspend fun prepare() = model.prepare()

    /** See [PageModel.start]. */
    fun start(bitmap: Bitmap): Deferred<DetectedText?> = model.start { run ->
        val pieces = BubbleBoxes.findPieces(bitmap.width, bitmap.height)
        val outputs = pieces.map { piece ->
            val (width, height) = BubbleBoxes.scaledSize(piece.width, piece.height)
            run(BubbleBoxes.toInput(bitmap.scaledPixels(piece, width, height), width))
        }
        BubbleBoxes.merge(pieces, outputs, bitmap.height)
    }

    override fun close() = model.close()
}
