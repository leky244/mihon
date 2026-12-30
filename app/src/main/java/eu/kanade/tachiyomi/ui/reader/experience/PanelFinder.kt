package eu.kanade.tachiyomi.ui.reader.experience

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Deferred
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File

/**
 * Finds panels with a model trained on 87 different manga, manga-panel-detector-yolo26n by Leandro Narosky (AGPL 3.0),
 * which is why it is downloaded and not a part of the app.
 */
class PanelFinder(context: Context, client: OkHttpClient) : Closeable {

    private val model = PageModel(
        name = "Panel finder",
        file = ModelFile(
            client = client,
            file = File(context.filesDir, "experience_panels/manga_panel_detector_fp32_1024.onnx"),
            url = "https://huggingface.co/mednasserallah/manga-panel-detector-yolo26n-onnx/resolve/" +
                "f6b7f3cb2bada1ec7d8b16501f9c984890811445/manga_panel_detector_fp32_1024.onnx",
            size = 10_068_534,
            sha256 = "e66667bc6d5f00013ff27efc15d21e521825369d44dfd5d7f6e43cda2ca512b7",
        ),
        inputSize = PanelBoxes.INPUT_SIZE,
        threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4),
    )

    val duration get() = model.duration

    suspend fun prepare() = model.prepare()

    /** See [PageModel.start]. */
    fun start(bitmap: Bitmap): Deferred<DetectedPanels?> = model.start { run ->
        val (width, height) = PanelBoxes.scaledSize(bitmap.width, bitmap.height)
        val page = PageRect(0, 0, bitmap.width, bitmap.height)
        val input = PanelBoxes.toInput(bitmap.scaledPixels(page, width, height), width, height)
        PanelBoxes.read(run(input), bitmap.width, bitmap.height)
    }

    override fun close() = model.close()
}
