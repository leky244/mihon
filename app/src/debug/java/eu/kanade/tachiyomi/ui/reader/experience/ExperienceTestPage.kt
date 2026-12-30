package eu.kanade.tachiyomi.ui.reader.experience

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

/** @property panelColors fill of each panel in reading order; empty for the unreadable page. */
class ExperienceTestPage(val bytes: ByteArray, val panelColors: List<Int>)

/** A speech bubble centred at [x], [y], which are fractions of the panel. */
private class TestBubble(val x: Float, val y: Float, vararg val lines: String)

/** @property color appears nowhere else on any page, so a screenshot tells which panel is shown. */
private class TestPanel(val color: Long, val bounds: Rect, vararg val bubbles: TestBubble)

/** Laid out for right to left and mirrored for left to right; panels are in reading order for both. */
private class TestPage(val width: Int, val height: Int, vararg val panels: TestPanel)

private val testPages = listOf(
    TestPage(
        1080,
        1536,
        TestPanel(
            0xFFE8998D,
            Rect(554, 40, 1040, 700),
            // Hard for Vocabulary, unlike every other word before the strip
            TestBubble(0.5f, 0.25f, "HE IS NOT", "A BENEVOLENT", "KING!"),
        ),
        TestPanel(
            0xFF8FB8DE,
            Rect(40, 40, 526, 700),
            TestBubble(0.5f, 0.25f, "THEN WE MUST", "LEAVE BEFORE", "MORNING."),
        ),
        TestPanel(
            0xFFB5D99C,
            Rect(40, 728, 1040, 1496),
            TestBubble(0.74f, 0.2f, "DO YOU HEAR THAT?", "SOMEONE IS", "COMING."),
            TestBubble(0.25f, 0.55f, "QUIET!", "PUT OUT", "THE LIGHT."),
        ),
    ),
    TestPage(
        1080,
        1536,
        TestPanel(
            0xFFF2C14E,
            Rect(40, 40, 1040, 560),
            TestBubble(0.65f, 0.3f, "WE RAN ALL NIGHT", "AND NOBODY", "FOLLOWED US."),
        ),
        TestPanel(0xFF9D8DF1, Rect(726, 588, 1040, 1496), TestBubble(0.5f, 0.2f, "ARE YOU", "HURT?")),
        TestPanel(0xFF5FAD9E, Rect(383, 588, 697, 1496), TestBubble(0.5f, 0.3f, "ONLY A", "LITTLE.")),
        TestPanel(0xFFD77FA1, Rect(40, 588, 354, 1496), TestBubble(0.5f, 0.2f, "COME,", "SIT DOWN.")),
    ),
    TestPage(
        1080,
        1536,
        TestPanel(0xFFC48A5A, Rect(554, 40, 1040, 1496), TestBubble(0.5f, 0.2f, "DID YOU KEEP", "THE LETTER?")),
        TestPanel(0xFF7FD1E0, Rect(40, 40, 526, 754), TestBubble(0.5f, 0.3f, "OF COURSE", "I DID.")),
        // Reading aloud has to move on from a panel without words too
        TestPanel(0xFFA0A84F, Rect(40, 782, 526, 1496)),
    ),
    // A webtoon strip, too tall for one texture and for reading the text in one piece
    TestPage(
        800,
        7200,
        TestPanel(0xFFF28C38, Rect(40, 200, 760, 1500), TestBubble(0.5f, 0.2f, "THE TOWER IS", "EMPTY NOW.")),
        TestPanel(
            0xFF6C8EAD,
            Rect(40, 1800, 760, 3000),
            TestBubble(0.5f, 0.25f, "NO ONE COMES", "BACK FROM", "THE LABYRINTH."),
        ),
        TestPanel(
            0xFF66C266,
            Rect(40, 3400, 760, 4900),
            TestBubble(0.5f, 0.2f, "THEN WHY", "IS THE DOOR", "OPEN?"),
        ),
        TestPanel(0xFFBC6FD0, Rect(40, 5300, 760, 6900), TestBubble(0.5f, 0.2f, "SOMEONE CAME", "BACK.")),
    ),
)

fun createExperienceTestPages(rightToLeft: Boolean): List<ExperienceTestPage> {
    val unreadable = ExperienceTestPage("This is not an image".toByteArray(), emptyList())
    return testPages.map { page ->
        ExperienceTestPage(page.toPng(rightToLeft), page.panels.map { it.color.toInt() })
    } + unreadable
}

private fun TestPage.toPng(rightToLeft: Boolean): ByteArray {
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    for (panel in panels) {
        val bounds = RectF(panel.bounds)
        if (!rightToLeft) bounds.offsetTo(width - bounds.right, bounds.top)
        canvas.withClip(bounds) { drawArt(bounds, panel.color.toInt()) }
        for (bubble in panel.bubbles) {
            val x = if (rightToLeft) bubble.x else 1 - bubble.x
            canvas.drawBubble(bounds.left + bounds.width() * x, bounds.top + bounds.height() * bubble.y, bubble.lines)
        }
        canvas.drawRect(bounds, borderPaint(BORDER_WIDTH))
    }
    return ByteArrayOutputStream().use { output ->
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Couldn't encode the test page" }
        output.toByteArray()
    }
}

/** A figure standing on the ground under a few speed lines. */
private fun Canvas.drawArt(bounds: RectF, color: Int) {
    drawColor(color)
    val dark = fillPaint(Color.DKGRAY)
    val unit = minOf(bounds.width(), bounds.height()) / 10
    drawRect(bounds.left, bounds.bottom - unit, bounds.right, bounds.bottom, dark)
    drawCircle(bounds.centerX(), bounds.bottom - unit * 4, unit, dark)
    val body = RectF(
        bounds.centerX() - unit,
        bounds.bottom - unit * 3,
        bounds.centerX() + unit,
        bounds.bottom,
    )
    drawRoundRect(body, unit / 2, unit / 2, dark)
    for (i in 2..4) {
        drawLine(bounds.left, bounds.bottom - unit * i, bounds.left + unit * 2, bounds.bottom - unit * i, dark)
    }
}

private fun Canvas.drawBubble(centerX: Float, centerY: Float, lines: Array<out String>) {
    val lettering = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        textSize = TEXT_SIZE
        typeface = Typeface.DEFAULT_BOLD
    }
    val lineHeight = TEXT_SIZE * 1.2f
    // The smallest ellipse around a rectangle is wider and higher than it by the square root of two
    val halfWidth = lines.maxOf { lettering.measureText(it) } / 2 * sqrt(2f) + BUBBLE_PADDING
    val halfHeight = lines.size * lineHeight / 2 * sqrt(2f) + BUBBLE_PADDING
    val bubble = RectF(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
    drawOval(bubble, fillPaint(Color.WHITE))
    drawOval(bubble, borderPaint(BORDER_WIDTH / 2))

    val firstBaseline = centerY - (lettering.ascent() + lettering.descent()) / 2 - (lines.size - 1) * lineHeight / 2
    lines.forEachIndexed { index, line ->
        drawText(line, centerX, firstBaseline + index * lineHeight, lettering)
    }
}

private fun fillPaint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    this.color = color
    strokeWidth = BORDER_WIDTH / 2
}

private fun borderPaint(width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.BLACK
    style = Paint.Style.STROKE
    strokeWidth = width
}

private const val TEXT_SIZE = 34f
private const val BORDER_WIDTH = 8f
private const val BUBBLE_PADDING = 10f
