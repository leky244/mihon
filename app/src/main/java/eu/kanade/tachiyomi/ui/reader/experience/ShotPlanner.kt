package eu.kanade.tachiyomi.ui.reader.experience

import kotlin.math.abs

/** How a shot takes over from the one before it. */
enum class Transition(val millis: Int) {
    CUT(0),
    SOFT_CUT(220),
    DISSOLVE(500),
    SLOW_DISSOLVE(900),

    /** Through black, where a new scene begins. */
    DIP(800),
}

/**
 * What the camera shows: the point of the page in the middle of the screen and how many screen pixels a page pixel
 * takes.
 */
data class CameraView(val centreX: Float, val centreY: Float, val scale: Float) {

    /** The view a [fraction] of the way to [target]. */
    fun towards(target: CameraView, fraction: Float) = CameraView(
        centreX = centreX + (target.centreX - centreX) * fraction,
        centreY = centreY + (target.centreY - centreY) * fraction,
        scale = scale + (target.scale - scale) * fraction,
    )
}

/**
 * How long the parts of a shot last, in milliseconds.
 *
 * @property leadIn before the first bubble is read.
 * @property withoutWords on a panel that has nothing to read.
 * @property leadOut after the last bubble was read.
 */
data class Pace(val leadIn: Long, val withoutWords: Long, val leadOut: Long)

/** Films panels the way anime would: close, with the camera on whoever speaks, cut to the mood of the scene. */
object ShotPlanner {

    /**
     * The views the camera passes through on [panel]: where reading starts, each of [bubbles] in turn and where
     * reading ends. They are all the same when the whole panel fits on the screen. From one bubble to the next the
     * camera moves no further than it takes to show the bubble, and not at all if it is on the screen already.
     *
     * @param fills whether the panel is enlarged past what fits, so that it takes up more of the screen.
     */
    fun views(
        panel: PageRect,
        bubbles: List<PageRect>,
        rightToLeft: Boolean,
        screenWidth: Float,
        screenHeight: Float,
        fills: Boolean,
    ): List<CameraView> {
        val scale = scale(panel, bubbles, screenWidth, screenHeight, fills)
        fun view(focusX: Float, focusY: Float) = CameraView(
            centreX = centre(focusX, panel.left, panel.right, screenWidth / scale),
            centreY = centre(focusY, panel.top, panel.bottom, screenHeight / scale),
            scale = scale,
        )

        val readingStart = if (rightToLeft) panel.right else panel.left
        val readingEnd = if (rightToLeft) panel.left else panel.right
        val first = view(readingStart.toFloat(), panel.top.toFloat())
        var camera = first
        val onBubbles = bubbles.map { bubble ->
            camera = view(
                focusX = follow(camera.centreX, bubble.left, bubble.right, screenWidth / scale),
                focusY = follow(camera.centreY, bubble.top, bubble.bottom, screenHeight / scale),
            )
            camera
        }
        val last = view(readingEnd.toFloat(), panel.bottom.toFloat())
        return listOf(first) + onBubbles + last
    }

    /** How long the camera takes from one view to another on a screen of this size, in milliseconds. */
    fun moveMillis(from: CameraView, to: CameraView, screenWidth: Float, screenHeight: Float): Int {
        if (from == to) return 0
        val screens = screensBetween(from, to, screenWidth, screenHeight)
        return (MOVE_MILLIS + screens * MOVE_MILLIS_PER_SCREEN).toInt().coerceAtMost(MAX_MOVE_MILLIS)
    }

    /** How far apart two views are, in widths or heights of the screen, whichever is more. */
    fun screensBetween(from: CameraView, to: CameraView, screenWidth: Float, screenHeight: Float): Float {
        val across = abs(to.centreX - from.centreX) * from.scale / screenWidth
        val down = abs(to.centreY - from.centreY) * from.scale / screenHeight
        return maxOf(across, down)
    }

    /** Whether [panel] is a picture of its own, such as a title page, which is shown whole. */
    fun isWholePage(panel: PageRect, pageWidth: Int, pageHeight: Int): Boolean {
        return area(panel) >= pageWidth.toLong() * pageHeight * WHOLE_PAGE_SHARE
    }

    /**
     * How a panel comes on in a scene of [mood].
     *
     * @param startsPage whether it is the first panel shown of its page.
     * @param startsScene whether the mood is another than on the page before.
     */
    fun transition(mood: Mood, startsPage: Boolean, startsScene: Boolean): Transition = when {
        mood == Mood.ACTION -> Transition.CUT
        startsPage && startsScene -> Transition.DIP
        mood == Mood.SAD -> if (startsPage) Transition.SLOW_DISSOLVE else Transition.DISSOLVE
        else -> if (startsPage) Transition.DISSOLVE else Transition.SOFT_CUT
    }

    /** Whether a panel with these [texts] hits hard enough to shake the picture: a shout or a wordless blow. */
    fun hasImpact(mood: Mood, texts: List<String>): Boolean {
        return mood == Mood.ACTION && (texts.isEmpty() || texts.any { '!' in it })
    }

    fun pace(mood: Mood): Pace = when (mood) {
        Mood.ACTION -> Pace(leadIn = 100, withoutWords = 1400, leadOut = 250)
        Mood.SAD -> Pace(leadIn = 400, withoutWords = 3200, leadOut = 700)
        else -> Pace(leadIn = 250, withoutWords = 2400, leadOut = 450)
    }

    private fun scale(
        panel: PageRect,
        bubbles: List<PageRect>,
        screenWidth: Float,
        screenHeight: Float,
        fills: Boolean,
    ): Float {
        val width = panel.width.coerceAtLeast(1)
        val height = panel.height.coerceAtLeast(1)
        val fit = minOf(screenWidth / width, screenHeight / height)
        if (!fills) return fit
        val cover = maxOf(screenWidth / width, screenHeight / height)
        // The lettering of a bubble has to be readable without the camera moving
        val widestText = bubbles.maxOfOrNull { it.width }?.coerceAtLeast(1)
        val tallestText = bubbles.maxOfOrNull { it.height }?.coerceAtLeast(1)
        val readable = if (widestText == null || tallestText == null) {
            Float.MAX_VALUE
        } else {
            minOf(screenWidth / widestText, screenHeight / tallestText) * TEXT_SHARE
        }
        // Never smaller than what fits, even where that is past the sharpest already
        return maxOf(fit, minOf(cover, fit * MAX_ENLARGEMENT, MAX_SCALE, readable))
    }

    /**
     * Where the middle of what is shown goes along one axis, so that a bubble from [start] to [end] is on the screen
     * with some room around it: as near [centre], where it is now, as that allows.
     */
    private fun follow(centre: Float, start: Int, end: Int, shown: Float): Float {
        val room = (end - start) * BUBBLE_ROOM
        val from = start - room
        val to = end + room
        if (to - from >= shown) return (start + end) / 2f
        return centre.coerceIn(to - shown / 2, from + shown / 2)
    }

    /** The middle of what is shown along one axis: [focus], moved so that nothing outside the panel shows. */
    private fun centre(focus: Float, start: Int, end: Int, shown: Float): Float {
        val middle = (start + end) / 2f
        val room = (end - start - shown) / 2
        return if (room <= 0) middle else focus.coerceIn(middle - room, middle + room)
    }

    /** How much larger than fitted a panel gets. More would show too little of it at a time. */
    private const val MAX_ENLARGEMENT = 1.8f

    /** Screen pixels a page pixel may take before the picture looks blurred. */
    private const val MAX_SCALE = 3f

    /** How much of the screen the lettering of a bubble may take across or down. */
    private const val TEXT_SHARE = 0.9f

    private const val WHOLE_PAGE_SHARE = 0.7f

    /** Room kept around the lettering of a bubble, as a share of its size, for the balloon it is in. */
    private const val BUBBLE_ROOM = 0.25f

    private const val MOVE_MILLIS = 500
    private const val MOVE_MILLIS_PER_SCREEN = 1600
    private const val MAX_MOVE_MILLIS = 2600
}
