package eu.kanade.tachiyomi.ui.reader.experience

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

class BubbleReaderTest {

    private val page = PageRect(0, 0, 800, 1200)

    /** A recognised line of centred lettering. */
    private fun line(text: String, centreX: Int, top: Int, height: Int = 20): TextBlock {
        val width = text.length * height * 6 / 10
        return TextBlock(text, PageRect(centreX - width / 2, top, centreX + width / 2, top + height))
    }

    /** The lines of one bubble, each recognised as a block of its own. */
    private fun bubble(vararg lines: String, centreX: Int, top: Int, height: Int = 20, gap: Int = 6): List<TextBlock> {
        return lines.mapIndexed { index, text -> line(text, centreX, top + index * (height + gap), height) }
    }

    /** The lines of one bubble, recognised as a single block. */
    private fun block(vararg lines: String, centreX: Int, top: Int): TextBlock {
        val bounds = bubble(*lines, centreX = centreX, top = top, gap = 5).map { it.bounds }
        return TextBlock(
            lines.joinToString("\n"),
            PageRect(
                bounds.minOf { it.left },
                bounds.first().top,
                bounds.maxOf { it.right },
                bounds.last().bottom,
            ),
        )
    }

    /** What the bubbles of each panel say. */
    private fun readTexts(
        blocks: List<TextBlock>,
        panels: List<PageRect>,
        rightToLeft: Boolean,
        balloons: List<PageRect> = emptyList(),
    ): List<List<String>> {
        return BubbleReader.read(blocks, panels, rightToLeft, balloons).map { bubbles -> bubbles.map { it.text } }
    }

    private fun readPage(blocks: List<TextBlock>, rightToLeft: Boolean = true): List<String> {
        return readTexts(blocks, listOf(page), rightToLeft).single()
    }

    /** Reads a bubble with the given printed lines. */
    private fun clean(vararg lines: String): String? {
        return readPage(listOf(block(*lines, centreX = 400, top = 100))).singleOrNull()
    }

    @Test
    fun `lines of a bubble become one sentence in any order`() {
        val lines = bubble("I NEVER", "THOUGHT YOU", "WOULD COME", "BACK HERE!", centreX = 300, top = 100)

        repeat(20) { seed ->
            assertEquals(
                listOf("I never thought you would come back here!"),
                readPage(lines.shuffled(Random(seed))),
            )
        }
    }

    @Test
    fun `parts of a line are read left to right in right to left manga`() {
        val blocks = listOf(
            TextBlock("YOU DOING", PageRect(312, 100, 420, 120)),
            TextBlock("WITH THAT", PageRect(200, 127, 308, 147)),
            TextBlock("WHAT ARE", PageRect(200, 101, 300, 121)),
            TextBlock("SWORD?", PageRect(318, 126, 420, 146)),
        )

        assertEquals(listOf("What are you doing with that sword?"), readPage(blocks))
    }

    @Test
    fun `blocks of several lines are joined with the rest of the bubble`() {
        val blocks = listOf(
            line("STRONGEST HUNTER?", centreX = 300, top = 176),
            block("SO YOU ARE", "REALLY THE", "ONE THEY CALL THE", centreX = 300, top = 100),
        )

        assertEquals(listOf("So you are really the one they call the strongest hunter?"), readPage(blocks))
    }

    @Test
    fun `a missing word is put back into the line of a block`() {
        val blocks = listOf(
            block("GIVE ME BACK MY", "RIGHT NOW!", centreX = 300, top = 100),
            TextBlock("SWORD", PageRect(180, 126, 238, 146)),
        )

        assertEquals(listOf("Give me back my sword right now!"), readPage(blocks))
    }

    @Test
    fun `tilted lines keep their order`() {
        // The boxes of lines tilted by ten degrees overlap by about half.
        val blocks = listOf(
            TextBlock("GET OUT OF", PageRect(200, 100, 380, 152)),
            TextBlock("MY WAY RIGHT", PageRect(195, 126, 385, 179)),
            TextBlock("THIS MINUTE!", PageRect(200, 152, 390, 205)),
        )

        assertEquals(listOf("Get out of my way right this minute!"), readPage(blocks.reversed()))
    }

    @Test
    fun `ellipsis and marks on their own stay with the bubble`() {
        val blocks = listOf(
            line("BUT WHY", centreX = 300, top = 100),
            TextBlock("...", PageRect(346, 115, 366, 120)),
            line("?!", centreX = 300, top = 126),
        )

        assertEquals(listOf("But why...?!"), readPage(blocks))
    }

    @Test
    fun `larger emphasised line stays in the bubble`() {
        val blocks = listOf(
            line("I SAID", centreX = 300, top = 100),
            line("STOP!!", centreX = 300, top = 128, height = 32),
        )

        assertEquals(listOf("I said stop!"), readPage(blocks))
    }

    @Test
    fun `large sound effect is not part of the bubble`() {
        val blocks = listOf(
            line("LOOK OUT!", centreX = 300, top = 100),
            line("BOOM", centreX = 300, top = 130, height = 70),
        )

        assertEquals(listOf("Look out!", "Boom"), readPage(blocks))
    }

    @Test
    fun `stacked bubbles stay separate`() {
        val upper = bubble("WHERE IS", "EVERYONE?", centreX = 300, top = 100)
        val lower = bubble("THEY LEFT", "AN HOUR AGO.", centreX = 300, top = 180)

        assertEquals(listOf("Where is everyone?", "They left an hour ago."), readPage(lower + upper))
    }

    @Test
    fun `closely stacked bubbles are told apart by their line spacing`() {
        val upper = bubble("WHERE IS", "EVERYONE?", centreX = 300, top = 100, gap = 4)
        val lower = bubble("THEY LEFT", "AN HOUR AGO.", centreX = 300, top = 159, gap = 4)

        assertEquals(listOf("Where is everyone?", "They left an hour ago."), readPage(lower + upper))
    }

    @Test
    fun `neighbouring bubbles are read in reading direction`() {
        val left = bubble("I'M NOT", "GOING.", centreX = 250, top = 100)
        val right = bubble("COME WITH", "ME, NOW!", centreX = 370, top = 112)

        assertEquals(listOf("Come with me, now!", "I'm not going."), readPage(left + right, rightToLeft = true))
        assertEquals(listOf("I'm not going.", "Come with me, now!"), readPage(left + right, rightToLeft = false))
    }

    @Test
    fun `diagonal bubbles stay separate and the upper one is first`() {
        val upper = bubble("ARE YOU", "SURE ABOUT", "THIS?", centreX = 250, top = 100)
        val lower = bubble("TRUST ME", "FOR ONCE.", centreX = 345, top = 186)

        assertEquals(listOf("Are you sure about this?", "Trust me for once."), readPage(lower + upper))
    }

    @Test
    fun `bubbles are read by level then by direction`() {
        val topRight = bubble("ONE", "IS HERE", centreX = 650, top = 110)
        val topLeft = bubble("TWO", "IS HERE", centreX = 150, top = 95)
        val underTopLeft = bubble("THREE", "IS HERE", centreX = 150, top = 180)
        val bottomRight = bubble("FOUR", "IS HERE", centreX = 650, top = 400)
        val bottomLeft = bubble("FIVE", "IS HERE", centreX = 150, top = 420)
        val blocks = bottomLeft + topLeft + bottomRight + underTopLeft + topRight

        assertEquals(
            listOf("One is here", "Two is here", "Three is here", "Four is here", "Five is here"),
            readPage(blocks.shuffled(Random(3))),
        )
    }

    @Test
    fun `steps of similar height are ordered without contradictions`() {
        // Each bubble is level with the next one, but the first is far above the last.
        val steps = (0..5).map { line("STEP $it", centreX = 80 + it * 120, top = 100 + it * 30) }

        repeat(20) { seed ->
            val read = readPage(steps.shuffled(Random(seed)))
            assertEquals(6, read.toSet().size)
            assertEquals(readPage(steps), read)
        }
    }

    @Test
    fun `bubbles go to the panel with most of them`() {
        val right = PageRect(410, 20, 780, 580)
        val left = PageRect(20, 20, 390, 580)
        val bottom = PageRect(20, 600, 780, 1180)
        val inRight = bubble("STAY", "BEHIND ME.", centreX = 600, top = 60)
        // Reaches over the gutter into the left panel.
        val acrossGutter = bubble("NOBODY IS GOING", "TO HURT YOU.", centreX = 435, top = 400)
        val inBottom = bubble("THANK YOU.", centreX = 200, top = 700)

        assertEquals(
            listOf(listOf("Stay behind me.", "Nobody is going to hurt you."), emptyList(), listOf("Thank you.")),
            readTexts(inBottom + acrossGutter + inRight, listOf(right, left, bottom), rightToLeft = true),
        )
    }

    @Test
    fun `bubble over a horizontal gutter is read once`() {
        val panels = listOf(PageRect(0, 0, 800, 150), PageRect(0, 156, 800, 600))
        val blocks = bubble("I WILL", "BE WAITING", "FOR YOU AT", "THE GATE.", centreX = 300, top = 110)

        assertEquals(
            listOf(emptyList(), listOf("I will be waiting for you at the gate.")),
            readTexts(blocks, panels, rightToLeft = true),
        )
    }

    @Test
    fun `captions on both sides of a gutter stay separate`() {
        val panels = listOf(PageRect(0, 0, 800, 125), PageRect(0, 129, 800, 600))
        val blocks = listOf(
            line("THAT NIGHT", centreX = 300, top = 100),
            line("THE NEXT DAY", centreX = 300, top = 134),
        )

        assertEquals(
            listOf(listOf("That night"), listOf("The next day")),
            readTexts(blocks, panels, rightToLeft = true),
        )
    }

    @Test
    fun `bubble outside all panels goes to the nearest`() {
        val panels = listOf(PageRect(100, 100, 700, 500), PageRect(100, 600, 700, 1000))

        assertEquals(
            listOf(emptyList(), listOf("Over here!")),
            readTexts(listOf(line("OVER HERE!", centreX = 400, top = 1040)), panels, rightToLeft = true),
        )
    }

    @Test
    fun `there is one entry per panel`() {
        val panels = listOf(page, PageRect(0, 0, 10, 10))

        assertEquals(listOf(emptyList<String>(), emptyList()), readTexts(emptyList(), panels, true))
        assertEquals(emptyList<List<String>>(), readTexts(listOf(line("HELLO", 300, 100)), emptyList(), true))
    }

    @Test
    fun `no bubble is lost or read twice on random pages`() {
        repeat(300) { seed ->
            val random = Random(seed)
            val panels = List(random.nextInt(1, 6)) {
                val left = random.nextInt(0, 600)
                val top = random.nextInt(0, 900)
                PageRect(left, top, left + random.nextInt(50, 400), top + random.nextInt(50, 500))
            }
            val words = List(random.nextInt(0, 40)) { "word" + ('a' + it / 26) + ('a' + it % 26) }
            val blocks = words.map {
                line(it, random.nextInt(0, 800), random.nextInt(0, 1200), random.nextInt(12, 40))
            }

            val read = readTexts(blocks, panels, random.nextBoolean())

            assertEquals(panels.size, read.size)
            assertEquals(words, read.flatten().flatMap { it.lowercase().split(' ') }.sorted())
        }
    }

    @Test
    fun `words split across lines are joined`() {
        assertEquals("That was incredible, treachery!", clean("THAT WAS INCRED-", "IBLE, TREACH-", "ERY!"))
        assertEquals("An incomprehensible word", clean("AN IN-", "COMPRE-", "HENSIBLE WORD"))
    }

    @Test
    fun `hyphens that belong to the word are kept`() {
        assertEquals("Wait, naruto-kun!", clean("WAIT, NARUTO-", "KUN!"))
        assertEquals("An S-rank gate", clean("AN S-", "RANK GATE"))
        assertEquals("Pure self-defense.", clean("PURE SELF-", "DEFENSE."))
        assertEquals("A well-known man", clean("A WELL-KNOWN", "MAN"))
    }

    @Test
    fun `all caps becomes sentence case`() {
        assertEquals("I think I'm lost. Where am I? I'll ask.", clean("I THINK I'M LOST.", "WHERE AM I? I'LL ASK."))
        assertEquals("Mr. Kim saw it on TV.", clean("MR. KIM SAW", "IT ON TV."))
        assertEquals("I... don't know.", clean("I... DON'T", "KNOW."))
        assertEquals("Plan B at five o'clock", clean("PLAN B AT", "FIVE O'CLOCK"))
        assertEquals("Be there at 10 a.m.", clean("BE THERE AT", "10 A.M."))
        assertEquals("\"Run!\" He said", clean("“RUN!”", "HE SAID"))
    }

    @Test
    fun `mixed case is left alone`() {
        assertEquals("You told Sakura to STOP?", clean("You told Sakura", "to STOP?"))
        assertEquals("No", clean("No"))
    }

    @Test
    fun `letters mistaken for I are corrected in all caps text`() {
        assertEquals("I'm sure I will win", clean("l'M SURE | WlLL", "WIN"))
    }

    @Test
    fun `stutters are not spelled out`() {
        assertEquals("What?!", clean("W-WHAT?!"))
        assertEquals("What is that?", clean("WH-WHAT IS", "T-T-THAT?"))
        assertEquals("What...", clean("W-", "WHAT..."))
        assertEquals("But you're", clean("B... BUT", "YOU'RE"))
        assertEquals("I-I'm fine", clean("I-I'M FINE"))
        assertEquals("No... not him", clean("NO... NOT", "HIM"))
        assertEquals("My T-shirt", clean("MY T-SHIRT"))
        assertEquals("Re-read it", clean("RE-READ IT"))
    }

    @Test
    fun `punctuation is kept for the intonation`() {
        assertEquals("What?! No way!", clean("WHAT!? NO", "WAY!!!"))
        assertEquals("Wait... what?", clean("WAIT…WHAT ?"))
        assertEquals("But... why", clean(". . . BUT....", "WHY"))
        assertEquals("Stop— come back—", clean("STOP--COME", "BACK—"))
        assertEquals("Yay! Let's go", clean("~YAY♪!LET'S", "GO~"))
    }

    @Test
    fun `short exclamations are kept`() {
        for (word in listOf("No", "Oh", "Hm", "Tch", "Go", "I", "Huh")) assertEquals(word, clean(word))
    }

    @Test
    fun `text without words is dropped`() {
        val recognisedInArt = listOf("Ss", "EE", "A", "Wf")
        val punctuationAndNumbers =
            listOf("...", "?!", "|", "|||", "IIIII", "////", "K", "12", "- 12 -", "Page 12", "1!", "")
        for (garbage in recognisedInArt + punctuationAndNumbers) {
            assertEquals(null, clean(garbage), garbage)
        }
    }

    @Test
    fun `short dialogue is kept`() {
        assertEquals("I...", clean("I..."))
        assertEquals("Oh", clean("OH"))
        assertEquals("Hmm...", clean("HMM..."))
        assertEquals("3... 2... 1...", clean("3... 2... 1..."))
        assertEquals("100?!", clean("100?!"))
        assertEquals("I am 18 years old", clean("I AM", "18", "YEARS OLD"))
        assertEquals("He scans the room", clean("HE SCANS THE", "ROOM"))
        assertEquals("I read the latest chapter.", clean("I READ THE", "LATEST CHAPTER."))
    }

    @Test
    fun `watermarks are dropped and dialogue next to them is not`() {
        assertEquals(null, clean("READ THE LATEST CHAPTERS AT", "EXAMPLESCANS.COM"))
        assertEquals(null, clean("www.example.to/manga"))
        assertEquals(null, clean("discord.gg/example"))
        assertEquals(null, clean("Translator: Someone"))
        assertEquals("Don't go!", clean("DON'T", "GO!", "MANGAEXAMPLE.ORG"))
    }

    @Test
    fun `result does not depend on the page resolution`() {
        val blocks = bubble("DON'T TELL", "ANYONE", "ABOUT THIS.", centreX = 300, top = 100) +
            bubble("I WON'T.", centreX = 450, top = 104) +
            bubble("PROMISE ME!", centreX = 300, top = 200)
        val expected = listOf("I won't.", "Don't tell anyone about this.", "Promise me!")

        for (scale in 1..4) {
            val scaled = blocks.map { block ->
                val bounds = block.bounds
                TextBlock(
                    block.text,
                    PageRect(bounds.left * scale, bounds.top * scale, bounds.right * scale, bounds.bottom * scale),
                )
            }
            val panel = PageRect(0, 0, 800 * scale, 1200 * scale)
            assertEquals(expected, readTexts(scaled, listOf(panel), rightToLeft = true).single())
        }
    }

    @Test
    fun `sentences keep their hard words findable`() {
        val sentence = requireNotNull(clean("THIS TREACH-", "ERY IS", "UNFORGIVABLE!"))
        val knownWords = object : KnownWordsStore {
            override fun getAll() = emptySet<String>()
            override fun add(word: String) = Unit
            override fun remove(word: String) = Unit
        }
        val vocabulary = Vocabulary(sequenceOf("this", "is", "treachery", "unforgivable"), knownWords, commonCutoff = 2)

        assertEquals(listOf("treachery", "unforgivable"), vocabulary.findHardWords(sentence).map { it.lemma })
    }

    @Test
    fun `lines in different balloons stay apart even when close`() {
        val upper = block("WAIT FOR", "ME HERE", centreX = 300, top = 100)
        val lower = block("NO I AM", "COMING TOO", centreX = 300, top = 150)
        val balloons = listOf(PageRect(200, 90, 400, 148), PageRect(200, 148, 400, 210))

        val separate = readTexts(listOf(upper, lower), listOf(page), true, balloons).single()

        assertEquals(listOf("Wait for me here", "No I am coming too"), separate)
        assertEquals(1, readPage(listOf(upper, lower)).size)
    }

    @Test
    fun `a block across two balloons is split`() {
        val both = block("WAIT FOR ME", "NOT TODAY", centreX = 300, top = 100)
        val balloons = listOf(PageRect(200, 80, 400, 122), PageRect(200, 122, 400, 160))

        val bubbles = readTexts(listOf(both), listOf(page), true, balloons).single()

        assertEquals(listOf("Wait for me", "Not today"), bubbles)
    }

    @Test
    fun `widely spaced lines in one balloon belong together`() {
        val blocks = bubble("I WILL", "BE THERE", centreX = 300, top = 100, gap = 32)

        val bubbles = readTexts(blocks, listOf(page), true, listOf(PageRect(200, 80, 400, 200))).single()

        assertEquals(listOf("I will be there"), bubbles)
        assertEquals(2, readPage(blocks).size)
    }
}
