package eu.kanade.tachiyomi.ui.reader.experience

import android.os.Bundle
import android.util.Log
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.model.Chapter

/**
 * Shows [ExperienceScreen] with generated pages, so it can be tried without a library or an extension.
 *
 * Driven by .github/scripts/experience-test.sh, which relies on what is logged here:
 * `adb shell am start -n app.mihon.dev/eu.kanade.tachiyomi.ui.reader.experience.ExperienceTestActivity`,
 * with `--ez left_to_right true` for the other reading direction, `--ei page 3` to start on the third page,
 * `--ez anime true` to read aloud with the anime look, and `--es director_url` for the address that is asked who
 * speaks instead of Gemini's, once a key is entered.
 */
class ExperienceTestActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val rightToLeft = !intent.getBooleanExtra("left_to_right", false)
        val startIndex = intent.getIntExtra("page", 1) - 1
        // The graph keeps its own store private; this one reads and writes the same preferences
        val preferences = AndroidPreferenceStore(applicationContext)
        // Only where the script asks for it, so that the rest of it sees the panels the way it expects them
        preferences.getBoolean("experience_anime", true).set(intent.getBooleanExtra("anime", false))
        // The script enters a key the way a user does
        preferences.getString(Preference.privateKey("experience_director_key"), "").delete()
        preferences.getString("experience_director_url", DirectorClient.URL)
            .set(intent.getStringExtra("director_url") ?: DirectorClient.URL)
        // Every run meets the characters anew
        preferences.getString("experience_cast_$MANGA_ID", "").delete()

        setComposeContent {
            val pages by produceState<List<ReaderPage>?>(null) {
                value = withContext(Dispatchers.Default) { loadPages(rightToLeft) }
            }
            var isOpen by remember { mutableStateOf(true) }

            pages?.let { readerPages ->
                if (isOpen) {
                    ExperienceScreen(
                        mangaId = MANGA_ID,
                        mangaTitle = "Test manga",
                        pages = readerPages,
                        startIndex = startIndex,
                        rightToLeft = rightToLeft,
                        preferences = preferences,
                        networkHelper = appGraph.networkHelper,
                        onPageShown = { index -> log("page ${index + 1}/${readerPages.size} shown") },
                        onNextChapter = null,
                        onClose = {
                            log("closed")
                            isOpen = false
                        },
                    )
                } else {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Button(onClick = { isOpen = true }) { Text("Open again") }
                    }
                }
            }
        }
    }

    private fun loadPages(rightToLeft: Boolean): List<ReaderPage> {
        val readerChapter = ReaderChapter(Chapter.create())
        return createExperienceTestPages(rightToLeft).mapIndexed { index, testPage ->
            testPage.panelColors.forEach { color -> log("page ${index + 1} panel ${color.toHexString()}") }
            ReaderPage(index = index, stream = { testPage.bytes.inputStream() }).apply {
                chapter = readerChapter
                status = Page.State.Ready
            }
        }
    }

    private fun log(message: String) {
        Log.i("ExperienceTest", message)
    }

    private companion object {
        const val MANGA_ID = 0L
    }
}
