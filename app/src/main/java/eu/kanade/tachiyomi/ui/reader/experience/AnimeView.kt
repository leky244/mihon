package eu.kanade.tachiyomi.ui.reader.experience

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.sin

/**
 * A panel as the camera films it.
 *
 * @property views where the camera is when the panel comes on, on each of its bubbles in turn and when it is over.
 * @property isWholePage whether it is a picture of its own, none of which may be cut off.
 * @property mood of the scene the panel is part of.
 * @property hasImpact whether the picture shakes as the panel comes on.
 */
class Shot(
    val content: PageContent,
    val panel: PageRect,
    val views: List<CameraView>,
    val isWholePage: Boolean,
    val mood: Mood,
    val transition: Transition,
    val hasImpact: Boolean,
) {
    // Pages too large to be one texture, such as long strips, give only the panel to the GPU
    private val isCropped = content.bitmap.width > MAX_TEXTURE_SIDE || content.bitmap.height > MAX_TEXTURE_SIDE

    val image: ImageBitmap = if (isCropped) {
        Bitmap.createBitmap(content.bitmap, panel.left, panel.top, panel.width, panel.height).asImageBitmap()
    } else {
        content.bitmap.asImageBitmap()
    }

    val backdrop: ImageBitmap = content.backdrop.asImageBitmap()

    /** Where on the page the top left corner of [image] is. */
    val imageLeft = if (isCropped) panel.left else 0
    val imageTop = if (isCropped) panel.top else 0

    /** Which of [views] the panel comes on with: on its first bubble, so that it doesn't start with a move. */
    val startStage = if (views.size > 2) 1 else 0

    /** The view at a place between the views, such as 1.5 for halfway from the second to the third. */
    fun viewAt(position: Float): CameraView {
        val index = position.toInt().coerceIn(0, views.lastIndex)
        val next = (index + 1).coerceAtMost(views.lastIndex)
        return views[index].towards(views[next], (position - index).coerceIn(0f, 1f))
    }
}

/** What was drawn last, so that it can fade out when another shot comes on. */
private class LastFrame {
    var shot: Shot? = null
    var view: CameraView? = null
}

private class Outgoing(val shot: Shot, val view: CameraView)

/**
 * Plays [shot] the way anime would: the panel fills the screen, the camera moves over it, and the shot before it is
 * cut or faded out.
 *
 * @param stage which of the views of the shot the camera goes to, taking [stageMillis].
 * @param isPlaying false while paused, which holds the slow push-in.
 */
@Composable
fun AnimeView(shot: Shot, stage: Int, stageMillis: Int, isPlaying: Boolean, modifier: Modifier = Modifier) {
    val lastFrame = remember { LastFrame() }
    val outgoing = remember(shot) {
        val lastShot = lastFrame.shot
        val lastView = lastFrame.view
        if (lastShot != null && lastView != null && lastShot !== shot) Outgoing(lastShot, lastView) else null
    }
    val arrival = remember(shot) {
        Animatable(if (outgoing == null || shot.transition == Transition.CUT) 1f else 0f)
    }
    val position = remember(shot) { Animatable(shot.startStage.toFloat()) }
    val pushIn = remember(shot) { Animatable(0f) }
    val impact = remember(shot) { Animatable(if (shot.hasImpact) 1f else 0f) }

    LaunchedEffect(shot) { arrival.animateTo(1f, tween(shot.transition.millis, easing = LinearEasing)) }
    LaunchedEffect(shot) { impact.animateTo(0f, tween(IMPACT_MILLIS, easing = LinearOutSlowInEasing)) }
    LaunchedEffect(shot, stage) {
        val target = stage.coerceIn(0, shot.views.lastIndex).toFloat()
        if (shot.views.size == 2) {
            // Across a panel without words, at an even pace
            position.animateTo(target, tween(stageMillis, easing = EaseInAndOut))
        } else if (stageMillis > 0) {
            // A spring keeps its speed when the next bubble comes before the camera has arrived
            position.animateTo(target, spring(Spring.DampingRatioNoBouncy, stiffnessFor(stageMillis), ARRIVED))
        } else {
            position.snapTo(target)
        }
    }
    LaunchedEffect(shot, isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        val millisLeft = ((1f - pushIn.value) * PUSH_IN_MILLIS).toInt()
        pushIn.animateTo(1f, tween(millisLeft, easing = LinearEasing))
    }

    Canvas(modifier.fillMaxSize()) {
        // A picture of its own starts further away, so that closing in never cuts its edges off
        val startZoom = if (shot.isWholePage) 1f - PUSH_IN else 1f
        val zoom = startZoom + PUSH_IN * pushIn.value + IMPACT_ZOOM * impact.value
        val view = shot.viewAt(position.value).let { it.copy(scale = it.scale * zoom) }

        // A fade has two halves: the new shot comes up over the old one, then what still shows of the old one goes.
        // Through black, the old one goes first.
        val arrived = arrival.value
        val throughBlack = shot.transition == Transition.DIP
        val outgoingAlpha = if (throughBlack) 1 - arrived * 2 else (1 - arrived) * 2
        val incomingAlpha = if (throughBlack) arrived * 2 - 1 else arrived * 2
        if (outgoing != null && outgoingAlpha > 0f) {
            drawShot(outgoing.shot, outgoing.view, outgoingAlpha.coerceAtMost(1f), Offset.Zero)
        }
        if (incomingAlpha > 0f) {
            drawShot(shot, view, incomingAlpha.coerceAtMost(1f), shake(impact.value, size.minDimension))
        }

        lastFrame.shot = shot
        lastFrame.view = view
    }
}

/** Draws the panel of [shot] as [view] sees it, moved by [offset], with the rest of its page soft and dark around it. */
private fun DrawScope.drawShot(shot: Shot, view: CameraView, alpha: Float, offset: Offset) {
    val pageLeft = size.width / 2 - view.centreX * view.scale + offset.x
    val pageTop = size.height / 2 - view.centreY * view.scale + offset.y
    val page = shot.content.bitmap
    withTransform({
        translate(pageLeft, pageTop)
        val across = view.scale * page.width / shot.backdrop.width
        val down = view.scale * page.height / shot.backdrop.height
        scale(across, down, pivot = Offset.Zero)
    }) {
        drawImage(shot.backdrop, alpha = alpha, filterQuality = FilterQuality.Medium)
    }

    val left = pageLeft + shot.panel.left * view.scale
    val top = pageTop + shot.panel.top * view.scale
    val right = pageLeft + shot.panel.right * view.scale
    val bottom = pageTop + shot.panel.bottom * view.scale
    // In a layer of its own, so that its edges can be taken away without what is behind them
    val canvas = drawContext.canvas
    canvas.saveLayer(Rect(left, top, right, bottom), Paint().apply { this.alpha = alpha })
    clipRect(left, top, right, bottom) {
        withTransform({
            translate(pageLeft + shot.imageLeft * view.scale, pageTop + shot.imageTop * view.scale)
            scale(view.scale, view.scale, pivot = Offset.Zero)
        }) {
            drawImage(shot.image, filterQuality = FilterQuality.Medium)
        }
    }

    // The edges fade out, which hides a border that was found a little off and whatever is just past it
    val fade = this.size.minDimension * EDGE_FADE
    val across = Size(fade, bottom - top)
    val down = Size(right - left, fade)
    val fromLeft = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), left, left + fade)
    val fromRight = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), right - fade, right)
    val fromTop = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), top, top + fade)
    val fromBottom = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), bottom - fade, bottom)
    drawRect(fromLeft, Offset(left, top), across, blendMode = BlendMode.DstOut)
    drawRect(fromRight, Offset(right - fade, top), across, blendMode = BlendMode.DstOut)
    drawRect(fromTop, Offset(left, top), down, blendMode = BlendMode.DstOut)
    drawRect(fromBottom, Offset(left, bottom - fade), down, blendMode = BlendMode.DstOut)
    canvas.restore()
}

/** The stiffness of a spring that has all but arrived after [millis]. */
private fun stiffnessFor(millis: Int): Float {
    // Without bounce, a hundredth of the way is left after 6.64 divided by the square root of the stiffness, in seconds
    val rate = 6640f / millis
    return rate * rate
}

/** How far the picture is off its place while it trembles. [strength] falls from 1 to 0 as the tremble dies down. */
private fun shake(strength: Float, screenSide: Float): Offset {
    if (strength <= 0f) return Offset.Zero
    val reach = screenSide * SHAKE_REACH * strength
    val turns = (1f - strength) * 2 * PI.toFloat()
    return Offset(reach * sin(turns * SHAKES_ACROSS), reach * sin(turns * SHAKES_DOWN))
}

private val EaseInAndOut = CubicBezierEasing(0.45f, 0f, 0.55f, 1f)

/** How near its view the camera has to be to stop, as a share of the way between two views. */
private const val ARRIVED = 0.0005f

/** Share of the shorter side of the screen over which the edges of a panel fade out. */
private const val EDGE_FADE = 0.02f

private const val PUSH_IN = 0.05f
private const val PUSH_IN_MILLIS = 8000
private const val IMPACT_ZOOM = 0.08f
private const val IMPACT_MILLIS = 450

/** Share of the shorter side of the screen. */
private const val SHAKE_REACH = 0.012f
private const val SHAKES_ACROSS = 5
private const val SHAKES_DOWN = 7
