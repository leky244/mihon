package eu.kanade.tachiyomi.ui.reader.experience

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlin.math.min

/** Shows [panel] of [content] as large as fits, moving there from what was shown before. */
@Composable
fun PanelView(content: PageContent, panel: PageRect, modifier: Modifier = Modifier) {
    if (content.bitmap.height > MAX_TEXTURE_SIDE || content.bitmap.width > MAX_TEXTURE_SIDE) {
        CroppedPanelView(content.bitmap, panel, modifier)
    } else {
        MovingPanelView(content, panel, modifier)
    }
}

@Composable
private fun MovingPanelView(content: PageContent, panel: PageRect, modifier: Modifier) {
    val image = remember(content) { content.bitmap.asImageBitmap() }
    val wholePage = remember(content) {
        Rect(0f, 0f, content.bitmap.width.toFloat(), content.bitmap.height.toFloat())
    }
    var from by remember(content) { mutableStateOf(wholePage) }
    var to by remember(content) { mutableStateOf(wholePage) }
    val move = remember(content) { Animatable(1f) }
    val drift = remember(content) { Animatable(0f) }

    LaunchedEffect(content, panel) {
        val target = panel.toRect()
        // A new page is shown whole for a moment before moving in on the first panel
        if (to == wholePage && target != wholePage) delay(WHOLE_PAGE_MILLIS)
        from = lerp(from, to, move.value)
        to = target
        move.snapTo(0f)
        drift.snapTo(0f)
        move.animateTo(1f, tween(MOVE_MILLIS, easing = FastOutSlowInEasing))
        drift.animateTo(1f, tween(DRIFT_MILLIS, easing = LinearEasing))
    }

    Canvas(modifier.fillMaxSize()) {
        val view = lerp(from, to, move.value)
        drawFitted(view, zoom = START_ZOOM + (1f - START_ZOOM) * drift.value) {
            drawImage(image, filterQuality = FilterQuality.Medium)
        }
    }
}

/** For pages too large to be one texture, such as long strips: only the panel reaches the GPU. */
@Composable
private fun CroppedPanelView(bitmap: Bitmap, panel: PageRect, modifier: Modifier) {
    val image = remember(bitmap, panel) {
        Bitmap.createBitmap(bitmap, panel.left, panel.top, panel.width, panel.height).asImageBitmap()
    }
    val fadeIn = remember(bitmap, panel) { Animatable(0f) }
    LaunchedEffect(fadeIn) { fadeIn.animateTo(1f, tween(MOVE_MILLIS)) }

    Canvas(modifier.fillMaxSize()) {
        val scale = min(size.width / image.width, size.height / image.height)
        val fitted = IntSize((image.width * scale).toInt(), (image.height * scale).toInt())
        drawImage(
            image = image,
            dstOffset = IntOffset(
                ((size.width - fitted.width) / 2).toInt(),
                ((size.height - fitted.height) / 2).toInt(),
            ),
            dstSize = fitted,
            alpha = fadeIn.value,
            filterQuality = FilterQuality.Medium,
        )
    }
}

/** Runs [draw] in page coordinates with [view] centred and fitted, hiding everything around it. */
private inline fun DrawScope.drawFitted(view: Rect, zoom: Float, crossinline draw: DrawScope.() -> Unit) {
    val scale = min(size.width / view.width, size.height / view.height) * zoom
    val left = (size.width - view.width * scale) / 2
    val top = (size.height - view.height * scale) / 2
    clipRect(left, top, left + view.width * scale, top + view.height * scale) {
        withTransform({
            translate(left - view.left * scale, top - view.top * scale)
            scale(scale, scale, pivot = Offset.Zero)
        }) {
            draw()
        }
    }
}

private fun PageRect.toRect() = Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

/** Pages with a longer side can't be drawn as one picture on every phone. */
const val MAX_TEXTURE_SIDE = 4096
private const val WHOLE_PAGE_MILLIS = 700L
private const val MOVE_MILLIS = 550
private const val DRIFT_MILLIS = 6000
private const val START_ZOOM = 0.94f
