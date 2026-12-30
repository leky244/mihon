package eu.kanade.tachiyomi.ui.reader.experience

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Explains [word] in simple English, with the Czech translation only on request. */
@Composable
fun WordDialog(
    word: HardWord,
    lookup: WordLookup,
    onKnown: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var czech by remember(word) { mutableStateOf<String?>(null) }
    val definition by produceState("Loading…", word) {
        value = try {
            lookup.define(word.lemma)
                ?.senses
                ?.take(3)
                ?.joinToString("\n\n") { "${it.partOfSpeech}: ${it.definition}" }
                ?: "No definition found."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't load the definition."
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(word.lemma) },
        text = { Text(listOfNotNull(definition, czech?.let { "Česky: $it" }).joinToString("\n\n")) },
        confirmButton = { TextButton(onClick = onKnown) { Text("Tohle znám") } },
        dismissButton = {
            TextButton(
                onClick = {
                    czech = "překládám…"
                    scope.launch {
                        czech = try {
                            lookup.translateToCzech(word.lemma)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "překlad se nepodařil"
                        }
                    }
                },
            ) { Text("Česky") }
        },
    )
}
