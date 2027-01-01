package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShotPlannerTest {

    // An upright phone
    private val screenWidth = 1000f
    private val screenHeight = 2000f

    private val widePanel = PageRect(100, 200, 1100, 600)

    private fun views(
        panel: PageRect,
        vararg bubbles: PageRect,
        rightToLeft: Boolean = true,
        fills: Boolean = true,
    ): List<CameraView> {
        return ShotPlanner.views(panel, bubbles.toList(), rightToLeft, screenWidth, screenHeight, fills)
    }

    private fun assertView(centreX: Float, centreY: Float, scale: Float, view: CameraView) {
        assertEquals(centreX, view.centreX, 0.01f)
        assertEquals(centreY, view.centreY, 0.01f)
        assertEquals(scale, view.scale, 0.001f)
    }

    @Test
    fun `a panel shaped like the screen stays still in the middle`() {
        val panel = PageRect(100, 100, 600, 1100)

        val shot = views(panel, PageRect(150, 150, 250, 250), PageRect(450, 900, 550, 1000))

        assertEquals(4, shot.size)
        shot.forEach { assertView(350f, 600f, 2f, it) }
    }

    @Test
    fun `a wide panel is enlarged and crossed from right to left`() {
        val shot = views(widePanel)

        // 1.8 times what fits shows 555.6 of its 1000 pixels at a time
        assertView(1100 - 277.78f, 400f, 1.8f, shot.first())
        assertView(100 + 277.78f, 400f, 1.8f, shot.last())
    }

    @Test
    fun `a wide panel is crossed from left to right when read that way`() {
        val shot = views(widePanel, rightToLeft = false)

        assertView(100 + 277.78f, 400f, 1.8f, shot.first())
        assertView(1100 - 277.78f, 400f, 1.8f, shot.last())
    }

    @Test
    fun `the camera goes only as far as it takes to show each bubble`() {
        val inTheMiddle = PageRect(550, 250, 650, 350)
        val atTheEdge = PageRect(110, 250, 210, 350)

        val shot = views(widePanel, inTheMiddle, atTheEdge)

        assertEquals(4, shot.size)
        // With a quarter of its size as room, the bubble starts at 525, which is the left edge of what is shown
        assertView(525 + 277.78f, 400f, 1.8f, shot[1])
        // No further than the edge of the panel
        assertView(100 + 277.78f, 400f, 1.8f, shot[2])
    }

    @Test
    fun `the camera stays where it is for a bubble that is on the screen`() {
        val nearTheStart = PageRect(800, 250, 900, 350)
        val nextToIt = PageRect(650, 250, 750, 350)

        val shot = views(widePanel, nearTheStart, nextToIt)

        assertEquals(shot[0], shot[1])
        assertEquals(shot[1], shot[2])
    }

    @Test
    fun `a panel is enlarged no further than its widest bubble can be read`() {
        // 1.8 times what fits would show 555.6 of its pixels across, less than the 700 of the lettering
        val caption = PageRect(250, 250, 950, 300)

        val shot = views(widePanel, caption)

        // 0.9 of the screen for 700 pixels
        assertView(600f, 400f, 900f / 700, shot[1])
    }

    @Test
    fun `a bubble wider than the panel fits leaves the panel as it fits`() {
        val shot = views(widePanel, PageRect(100, 250, 1100, 300))

        shot.forEach { assertView(600f, 400f, 1f, it) }
    }

    @Test
    fun `a tall panel is crossed from top to bottom`() {
        val panel = PageRect(100, 100, 400, 2500)

        val shot = views(panel)

        // What fits is 0.833, and 1.8 times that shows 1333.3 of its 2400 pixels at a time
        assertView(250f, 100 + 666.67f, 1.5f, shot.first())
        assertView(250f, 2500 - 666.67f, 1.5f, shot.last())
    }

    @Test
    fun `a picture of its own is shown whole`() {
        val shot = views(widePanel, fills = false)

        shot.forEach { assertView(600f, 400f, 1f, it) }
    }

    @Test
    fun `a small panel is not blown up past the sharpest`() {
        // Fits at 4 and would fill the screen at 8
        val shot = views(PageRect(0, 0, 250, 250))

        shot.forEach { assertView(125f, 125f, 4f, it) }
    }

    @Test
    fun `a panel is enlarged no further than the sharpest`() {
        // Fits at 2 and would be 3.6 at 1.8 times that
        val shot = views(PageRect(0, 0, 500, 100))

        assertEquals(3f, shot.first().scale, 0.001f)
    }

    @Test
    fun `a panel fills the screen at most`() {
        // Fits at 1 and covers the screen at 1.25, which shows 800 of its 1000 pixels across
        val shot = views(PageRect(0, 0, 1000, 1600))

        assertView(600f, 800f, 1.25f, shot.first())
        assertView(400f, 800f, 1.25f, shot.last())
    }

    @Test
    fun `a longer way takes the camera longer`() {
        val shot = views(widePanel, PageRect(550, 250, 650, 350))
        fun millis(from: CameraView, to: CameraView) = ShotPlanner.moveMillis(from, to, screenWidth, screenHeight)

        assertEquals(0, millis(shot[0], shot[0]))
        assertTrue(millis(shot[0], shot[1]) in 500..<millis(shot[0], shot[2]))
        assertEquals(2600, millis(CameraView(0f, 0f, 1f), CameraView(5000f, 0f, 1f)))
    }

    @Test
    fun `only a picture that takes most of the page is one of its own`() {
        assertTrue(ShotPlanner.isWholePage(PageRect(0, 0, 800, 1200), 800, 1200))
        assertTrue(ShotPlanner.isWholePage(PageRect(40, 60, 760, 1140), 800, 1200))
        assertFalse(ShotPlanner.isWholePage(PageRect(40, 40, 760, 700), 800, 1200))
    }

    @Test
    fun `a fight is cut hard`() {
        assertEquals(Transition.CUT, ShotPlanner.transition(Mood.ACTION, startsPage = true, startsScene = true))
        assertEquals(Transition.CUT, ShotPlanner.transition(Mood.ACTION, startsPage = false, startsScene = false))
    }

    @Test
    fun `a new scene comes up out of black`() {
        assertEquals(Transition.DIP, ShotPlanner.transition(Mood.CALM, startsPage = true, startsScene = true))
        assertEquals(Transition.DIP, ShotPlanner.transition(Mood.SAD, startsPage = true, startsScene = true))
    }

    @Test
    fun `panels follow each other the way the scene feels`() {
        assertEquals(Transition.SOFT_CUT, ShotPlanner.transition(Mood.CALM, startsPage = false, startsScene = false))
        assertEquals(Transition.DISSOLVE, ShotPlanner.transition(Mood.HAPPY, startsPage = true, startsScene = false))
        assertEquals(Transition.SOFT_CUT, ShotPlanner.transition(Mood.TENSE, startsPage = false, startsScene = false))
        assertEquals(Transition.DISSOLVE, ShotPlanner.transition(Mood.SAD, startsPage = false, startsScene = false))
        assertEquals(
            Transition.SLOW_DISSOLVE,
            ShotPlanner.transition(Mood.SAD, startsPage = true, startsScene = false),
        )
    }

    @Test
    fun `shouts and wordless blows shake the picture in a fight only`() {
        assertTrue(ShotPlanner.hasImpact(Mood.ACTION, listOf("Take this!")))
        assertTrue(ShotPlanner.hasImpact(Mood.ACTION, emptyList()))
        assertFalse(ShotPlanner.hasImpact(Mood.ACTION, listOf("He is fast.")))
        assertFalse(ShotPlanner.hasImpact(Mood.CALM, listOf("Good morning!")))
        assertFalse(ShotPlanner.hasImpact(Mood.TENSE, emptyList()))
    }

    @Test
    fun `a view part of the way is between the two`() {
        val halfway = CameraView(100f, 200f, 1f).towards(CameraView(300f, 100f, 2f), 0.5f)

        assertView(200f, 150f, 1.5f, halfway)
    }
}
