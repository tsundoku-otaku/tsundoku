package mihon.core.archive

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class EpubWriterNarrationTest {

    @TempDir
    lateinit var tempDir: File

    private fun par(id: String, audio: String, begin: Long, end: Long) =
        Par("OEBPS/text/src.xhtml", id, audio, begin, end, skippable = false)

    private fun write(chapters: List<EpubWriter.Chapter>): Map<String, ByteArray> {
        val out = ByteArrayOutputStream()
        EpubWriter().write(out, EpubWriter.Metadata(title = "Book"), chapters)
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entries[it.name] = zip.readBytes() }
        }
        return entries
    }

    private fun xml(bytes: ByteArray) =
        EpubReader.stripNamespacePrefixes(Jsoup.parse(bytes.decodeToString(), "", Parser.xmlParser()))

    private fun audioFile(name: String, content: ByteArray) = File(tempDir, name).apply { writeBytes(content) }

    @Test
    fun `narration round trips through the overlay parser`() {
        val a = audioFile("one.mp3", byteArrayOf(1, 2, 3))
        val b = audioFile("two.mp3", byteArrayOf(4, 5))
        val narration = EpubWriter.Narration(
            activeClass = "hl",
            playbackActiveClass = "playing",
            pars = listOf(
                par("p1", "src/a.mp3", 0, 2000),
                par("p2", "src/a.mp3", 2000, 4000),
                par("p3", "src/b.mp3", 0, 1500),
            ),
            audio = mapOf("src/a.mp3" to a, "src/b.mp3" to b),
        )

        val entries = write(
            listOf(
                EpubWriter.Chapter(
                    title = "C1",
                    content = """<p id="p1">a</p><p id="p2">b</p><p id="p3">c</p>""",
                    narration = narration,
                ),
            ),
        )

        val opf = xml(entries.getValue("OEBPS/content.opf"))
        val overlay = buildMediaOverlay(
            opf = opf,
            documentPath = "OEBPS/chapter0000.xhtml",
            packageDir = "OEBPS",
            resolve = { base, rel ->
                val out = ArrayDeque<String>()
                (if (base.isEmpty()) rel else "$base/$rel").split('/').forEach {
                    when (it) {
                        "", "." -> Unit
                        ".." -> out.removeLastOrNull()
                        else -> out.addLast(it)
                    }
                }
                out.joinToString("/")
            },
            parentOf = { it.substringBeforeLast('/', "") },
            readSmil = { path -> entries[path]?.let(::xml) },
        )

        assertNotNull(overlay)
        assertEquals("hl", overlay!!.activeClass)
        assertEquals("playing", overlay.playbackActiveClass)
        assertEquals(listOf("p1", "p2", "p3"), overlay.pars.map { it.fragmentId })
        assertEquals(listOf(0L, 2000L, 0L), overlay.pars.map { it.clipBeginMs })
        assertEquals(listOf(2000L, 4000L, 1500L), overlay.pars.map { it.clipEndMs })
        assertEquals("OEBPS/chapter0000.xhtml", overlay.pars[0].textHref)
        assertEquals(
            listOf("OEBPS/audio/a0.mp3", "OEBPS/audio/a0.mp3", "OEBPS/audio/a1.mp3"),
            overlay.pars.map {
                it.audioHref
            },
        )

        assertArrayEquals(byteArrayOf(1, 2, 3), entries["OEBPS/audio/a0.mp3"])
        assertArrayEquals(byteArrayOf(4, 5), entries["OEBPS/audio/a1.mp3"])
        val manifestHrefs = opf.select("manifest > item").map { it.attr("href") }
        overlay.pars.map { it.audioHref.removePrefix("OEBPS/") }.distinct().forEach { assertTrue(it in manifestHrefs) }
        assertTrue(
            opf.select("manifest > item").any {
                it.attr("href") == "audio/a0.mp3" &&
                    it.attr("media-type") == "audio/mpeg"
            },
        )
        assertEquals(
            "0:00:05.500",
            opf.getElementsByTag("meta").first {
                it.attr("property") == "media:duration" &&
                    !it.hasAttr("refines")
            }.text(),
        )
    }

    @Test
    fun `pars whose id is missing from the exported chapter are dropped`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            activeClass = "hl",
            playbackActiveClass = null,
            pars = listOf(par("kept", "x", 0, 1000), par("gone", "x", 1000, 2000)),
            audio = mapOf("x" to a),
        )

        val entries = write(listOf(EpubWriter.Chapter("C", """<p id="kept">a</p>""", narration = narration)))

        val pars = xml(entries.getValue("OEBPS/smil/chapter0000.smil")).select("par")
        assertEquals(
            listOf("chapter0000.xhtml#kept"),
            pars.map {
                it.selectFirst("text")!!.attr("src").substringAfterLast('/')
            },
        )
    }

    @Test
    fun `chapter with no surviving pars gets no overlay or audio`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration("hl", null, listOf(par("nope", "x", 0, 1000)), mapOf("x" to a))

        val entries = write(listOf(EpubWriter.Chapter("C", "<p>text</p>", narration = narration)))

        assertNull(entries["OEBPS/smil/chapter0000.smil"])
        assertTrue(entries.keys.none { it.startsWith("OEBPS/audio/") })
        val opf = entries.getValue("OEBPS/content.opf").decodeToString()
        assertFalse("media-overlay" in opf)
        assertFalse("media:active-class" in opf)
    }

    @Test
    fun `open ended pars use the audio length for duration metadata`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            activeClass = "hl",
            playbackActiveClass = null,
            pars = listOf(par("p", "x", 500, -1)),
            audio = mapOf("x" to a),
            audioDurationsMs = mapOf("x" to 3000L),
        )

        val entries = write(listOf(EpubWriter.Chapter("C", """<p id="p">t</p>""", narration = narration)))

        val opf = entries.getValue("OEBPS/content.opf").decodeToString()
        assertTrue("""<meta property="media:duration">0:00:02.500</meta>""" in opf)
        assertTrue("""refines="#smil-chapter0000">0:00:02.500</meta>""" in opf)
        val pars = xml(entries.getValue("OEBPS/smil/chapter0000.smil")).select("par")
        assertEquals(listOf("../chapter0000.xhtml#p"), pars.map { it.selectFirst("text")!!.attr("src") })
        assertEquals(listOf("../audio/a0.mp3"), pars.map { it.selectFirst("audio")!!.attr("src") })
        assertEquals(listOf("0:00:00.500"), pars.map { it.selectFirst("audio")!!.attr("clipBegin") })
        assertTrue(pars.none { it.selectFirst("audio")!!.hasAttr("clipEnd") })
    }

    @Test
    fun `open ended pars run to the file end for duration metadata`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            activeClass = "hl",
            playbackActiveClass = null,
            pars = listOf(par("p1", "x", 0, -1), par("p2", "x", 1000, -1)),
            audio = mapOf("x" to a),
            audioDurationsMs = mapOf("x" to 3000L),
        )

        val entries =
            write(listOf(EpubWriter.Chapter("C", """<p id="p1">a</p><p id="p2">b</p>""", narration = narration)))

        assertTrue(
            """<meta property="media:duration">0:00:05.000</meta>""" in
                entries.getValue("OEBPS/content.opf").decodeToString(),
        )
        val pars = xml(entries.getValue("OEBPS/smil/chapter0000.smil")).select("par")
        assertEquals(
            listOf("../chapter0000.xhtml#p1", "../chapter0000.xhtml#p2"),
            pars.map { it.selectFirst("text")!!.attr("src") },
        )
        assertEquals(listOf("0:00:00.000", "0:00:01.000"), pars.map { it.selectFirst("audio")!!.attr("clipBegin") })
        assertTrue(pars.none { it.selectFirst("audio")!!.hasAttr("clipEnd") })
    }

    @Test
    fun `chapter css and package metadata use the class of the narration that survived`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val b = audioFile("two.mp3", byteArrayOf(2))
        val lost = EpubWriter.Narration("first", null, listOf(par("nope", "x", 0, 1000)), mapOf("x" to a))
        val kept = EpubWriter.Narration("second", null, listOf(par("p", "y", 0, 1000)), mapOf("y" to b))

        val entries = write(
            listOf(
                EpubWriter.Chapter("A", "<p>text</p>", narration = lost),
                EpubWriter.Chapter("B", """<p id="p">t</p>""", narration = kept),
            ),
        )

        val opf = entries.getValue("OEBPS/content.opf").decodeToString()
        assertTrue("""<meta property="media:active-class">second</meta>""" in opf)
        val chapterB = entries.getValue("OEBPS/chapter0001.xhtml").decodeToString()
        assertTrue(".second" in chapterB)
        assertFalse(".first" in chapterB)
        assertFalse(".first" in entries.getValue("OEBPS/chapter0000.xhtml").decodeToString())
    }

    @Test
    fun `skippable pars keep a skippable type`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            activeClass = "hl",
            playbackActiveClass = null,
            pars = listOf(par("p", "x", 0, 1000).copy(skippable = true)),
            audio = mapOf("x" to a),
        )

        val entries = write(listOf(EpubWriter.Chapter("C", """<p id="p">t</p>""", narration = narration)))

        assertTrue("""epub:type="note"""" in entries.getValue("OEBPS/smil/chapter0000.smil").decodeToString())
    }

    @Test
    fun `open ended pars without a known audio length drop the overlay`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration("hl", null, listOf(par("p", "x", 0, -1)), mapOf("x" to a))

        val entries = write(listOf(EpubWriter.Chapter("C", """<p id="p">t</p>""", narration = narration)))

        assertNull(entries["OEBPS/smil/chapter0000.smil"])
        assertFalse("media:duration" in entries.getValue("OEBPS/content.opf").decodeToString())
    }

    @Test
    fun `clip ends past the known audio length are clamped for duration metadata`() {
        val a = audioFile("one.opus", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            activeClass = "hl",
            playbackActiveClass = null,
            pars = listOf(par("p", "x", 1000, 5000)),
            audio = mapOf("x" to a),
            audioDurationsMs = mapOf("x" to 3000L),
        )

        val entries = write(listOf(EpubWriter.Chapter("C", """<p id="p">t</p>""", narration = narration)))

        val opf = entries.getValue("OEBPS/content.opf").decodeToString()
        assertTrue("""<meta property="media:duration">0:00:02.000</meta>""" in opf)
        assertTrue("""clipEnd="0:00:03.000"""" in entries.getValue("OEBPS/smil/chapter0000.smil").decodeToString())
        val mediaTypes = xml(entries.getValue("OEBPS/content.opf")).select("manifest > item").map {
            it.attr("media-type")
        }
        assertTrue("audio/ogg; codecs=opus" in mediaTypes)
    }

    @Test
    fun `document wide pars repeat within a chapter but not in later chapters`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            "hl",
            null,
            listOf(par("", "x", 0, 1000), par("", "x", 0, 1000)),
            mapOf("x" to a),
        )

        val entries = write(
            listOf(
                EpubWriter.Chapter("C1", "<p>a</p>", narration = narration),
                EpubWriter.Chapter("C2", "<p>b</p>", narration = narration),
            ),
        )

        val smil = entries.getValue("OEBPS/smil/chapter0000.smil").decodeToString()
        assertEquals(2, Regex("<par ").findAll(smil).count())
        assertNull(entries["OEBPS/smil/chapter0001.smil"])
    }

    @Test
    fun `chapters without narration are unchanged`() {
        val entries = write(listOf(EpubWriter.Chapter("C", "<p>t</p>")))

        assertFalse("media-overlay" in entries.getValue("OEBPS/content.opf").decodeToString())
    }

    @Test
    fun `clock formatting ignores the default locale`() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("1:02:03.250", EpubWriter.formatClock(3_723_250))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    @Test
    fun `clock formatting`() {
        assertEquals("0:00:00.000", EpubWriter.formatClock(0))
        assertEquals("1:02:03.250", EpubWriter.formatClock(3_723_250))
        assertEquals(3_723_250L, parseClockValue(EpubWriter.formatClock(3_723_250)))
    }

    @Test
    fun `audio with an unsupported extension is left out`() {
        val a = audioFile("book.wav", byteArrayOf(1))
        val narration = EpubWriter.Narration("hl", null, listOf(par("p", "x", 0, 1000)), mapOf("x" to a))

        val entries = write(listOf(EpubWriter.Chapter("C", """<p id="p">t</p>""", narration = narration)))

        assertNull(entries["OEBPS/smil/chapter0000.smil"])
        assertTrue(entries.keys.none { it.startsWith("OEBPS/audio/") })
    }

    @Test
    fun `bounded pars survive an open ended par without a known audio length`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration(
            "hl",
            null,
            listOf(par("p1", "x", 0, 1000), par("p2", "x", 1000, -1)),
            mapOf("x" to a),
        )

        val entries =
            write(listOf(EpubWriter.Chapter("C", """<p id="p1">a</p><p id="p2">b</p>""", narration = narration)))

        val smil = entries.getValue("OEBPS/smil/chapter0000.smil").decodeToString()
        assertTrue("#p1" in smil)
        assertFalse("#p2" in smil)
        assertTrue(
            """<meta property="media:duration">0:00:01.000</meta>""" in
                entries.getValue("OEBPS/content.opf").decodeToString(),
        )
    }

    @Test
    fun `picture targets keep their id after the picture is unwrapped`() {
        val a = audioFile("one.mp3", byteArrayOf(1))
        val narration = EpubWriter.Narration("hl", null, listOf(par("pic", "x", 0, 1000)), mapOf("x" to a))

        val entries = write(
            listOf(
                EpubWriter.Chapter(
                    "C",
                    """<picture id="pic"><source srcset="b.webp"/><img src="a.png"/></picture>""",
                    narration = narration,
                ),
            ),
        )

        assertTrue("#pic" in entries.getValue("OEBPS/smil/chapter0000.smil").decodeToString())
        assertTrue("""id="pic"""" in entries.getValue("OEBPS/chapter0000.xhtml").decodeToString())
    }
}
