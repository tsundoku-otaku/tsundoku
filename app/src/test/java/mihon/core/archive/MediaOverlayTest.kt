package mihon.core.archive

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaOverlayTest {

    private fun xml(text: String): Document =
        EpubReader.stripNamespacePrefixes(Jsoup.parse(text, "", Parser.xmlParser()))

    private fun join(base: String, relative: String): String {
        val out = ArrayDeque<String>()
        val full = if (base.isEmpty()) relative else "$base/$relative"
        for (segment in full.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> out.removeLastOrNull()
                else -> out.addLast(segment)
            }
        }
        return out.joinToString("/")
    }

    private fun parent(path: String) = path.substringBeforeLast('/', "")

    private fun overlay(opf: String, smil: String?, spineHref: String = "text/ch1.xhtml"): MediaOverlay? =
        buildMediaOverlay(
            opf = xml(opf),
            documentPath = join("OEBPS", spineHref),
            packageDir = "OEBPS",
            resolve = ::join,
            parentOf = ::parent,
            readSmil = { smil?.let(::xml) },
        )

    private val opf = """
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
          <metadata>
            <meta property="media:active-class">hl</meta>
            <meta property="media:playback-active-class">playing</meta>
            <meta property="media:duration" refines="#smil1">0:00:10.000</meta>
          </metadata>
          <manifest>
            <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml" media-overlay="smil1"/>
            <item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
            <item id="smil1" href="smil/ch1.smil" media-type="application/smil+xml"/>
          </manifest>
          <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
        </package>
    """.trimIndent()

    // Clock values.

    @Test
    fun `clock value table`() {
        val table = mapOf(
            "0:00:01.500" to 1500L,
            "01:02:03.250" to 3_723_250L,
            "02:03" to 123_000L,
            "02:03.5" to 123_500L,
            "12.5s" to 12_500L,
            "12.5" to 12_500L,
            "1500ms" to 1500L,
            "2min" to 120_000L,
            "1h" to 3_600_000L,
            "npt=3.2s" to 3200L,
            "npt=0:00:03" to 3000L,
            "  7s " to 7000L,
            "0" to 0L,
            "1.0000000000s" to 1000L,
            "0:00:01.25000000000000000000" to 1250L,
        )
        table.forEach { (raw, expected) -> assertEquals(expected, parseClockValue(raw), raw) }
    }

    @Test
    fun `malformed clock values return null`() {
        listOf(
            null, "", "abc", "1:2:3:4", "-1s", "1:99:00", "s", "1.2.3s",
            "3000000000000000:00:00", "99999999999999999999:00:00", "1e30s", "9223372036854775807h",
            "1e-1000000000s", "0:00:1e-1000000000", "0:00:60", "1:75", "+5s", ".5s",
        ).forEach {
            assertNull(parseClockValue(it), it)
        }
    }

    // SMIL parsing.

    @Test
    fun `nested seq is flattened in document order`() {
        val smil = """
            <smil xmlns="http://www.w3.org/ns/SMIL" xmlns:epub="http://www.idpf.org/2007/ops" version="3.0">
              <body>
                <seq epub:textref="../text/ch1.xhtml">
                  <par id="a"><text src="../text/ch1.xhtml#p1"/><audio src="../audio/a.mp3" clipBegin="0:00:00" clipEnd="0:00:02"/></par>
                  <seq>
                    <par id="b"><text src="../text/ch1.xhtml#p2"/><audio src="../audio/a.mp3" clipBegin="2s" clipEnd="4s"/></par>
                    <par id="c"><text src="../text/ch1.xhtml#p3"/><audio src="../audio/b.mp3" clipBegin="0s" clipEnd="1s"/></par>
                  </seq>
                  <par id="d"><text src="../text/ch1.xhtml#p4"/><audio src="../audio/b.mp3" clipBegin="1s" clipEnd="3s"/></par>
                </seq>
              </body>
            </smil>
        """.trimIndent()

        val result = overlay(opf, smil)!!

        assertEquals(listOf("p1", "p2", "p3", "p4"), result.pars.map { it.fragmentId })
        assertEquals("OEBPS/text/ch1.xhtml", result.pars[0].textHref)
        assertEquals("OEBPS/audio/a.mp3", result.pars[1].audioHref)
        assertEquals(2000L, result.pars[1].clipBeginMs)
        assertEquals(4000L, result.pars[1].clipEndMs)
        assertEquals("hl", result.activeClass)
        assertEquals("playing", result.playbackActiveClass)
    }

    @Test
    fun `missing clipEnd stays open ended`() {
        val smil = """
            <smil><body><seq>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../audio/a.mp3" clipBegin="0s"/></par>
              <par><text src="../text/ch1.xhtml#p2"/><audio src="../audio/a.mp3" clipBegin="3s"/></par>
              <par><text src="../text/ch1.xhtml#p3"/><audio src="../audio/b.mp3"/></par>
            </seq></body></smil>
        """.trimIndent()

        val pars = overlay(opf, smil)!!.pars

        assertEquals(-1L, pars[0].clipEndMs)
        assertEquals(3000L, pars[1].clipBeginMs)
        assertEquals(-1L, pars[1].clipEndMs)
        assertEquals(0L, pars[2].clipBeginMs)
        assertEquals(-1L, pars[2].clipEndMs)
    }

    @Test
    fun `relative paths with parent segments resolve from the smil directory`() {
        val smil = """
            <smil><body>
              <par><text src="../../OEBPS/text/./ch1.xhtml#x"/><audio src="./clip%20one.mp3" clipBegin="0s" clipEnd="1s"/></par>
            </body></smil>
        """.trimIndent()

        val par = overlay(opf, smil)!!.pars.single()

        assertEquals("OEBPS/text/ch1.xhtml", par.textHref)
        assertEquals("OEBPS/smil/clip one.mp3", par.audioHref)
    }

    @Test
    fun `epub type marks skippable pars including inherited from seq`() {
        val smil = """
            <smil xmlns:epub="http://www.idpf.org/2007/ops"><body>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../a.mp3" clipBegin="0s" clipEnd="1s"/></par>
              <par epub:type="pagebreak"><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="1s" clipEnd="2s"/></par>
              <seq epub:type="footnote">
                <par><text src="../text/ch1.xhtml#p3"/><audio src="../a.mp3" clipBegin="2s" clipEnd="3s"/></par>
              </seq>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf(false, true, true), overlay(opf, smil)!!.pars.map { it.skippable })
    }

    @Test
    fun `pars without audio are dropped and fragmentless pars target the document`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml"/><audio src="../a.mp3"/></par>
              <par><text src="../text/ch1.xhtml#p1"/></par>
              <par><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="0s" clipEnd="1s"/></par>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf("", "p2"), overlay(opf, smil)!!.pars.map { it.fragmentId })
    }

    @Test
    fun `percent encoded fragments are decoded`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml#p%C3%A91"/><audio src="../a.mp3" clipBegin="0s" clipEnd="1s"/></par>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf("pé1"), overlay(opf, smil)!!.pars.map { it.fragmentId })
    }

    // Manifest lookup.

    @Test
    fun `default active class applies when the book has none`() {
        val bare = opf.replace(Regex("<meta property=\"media:(playback-)?active-class\">[^<]*</meta>"), "")
        val smil = """<smil><body><par><text src="../text/ch1.xhtml#p"/><audio src="../a.mp3"/></par></body></smil>"""

        val result = overlay(bare, smil)!!

        assertEquals("-epub-media-overlay-active", result.activeClass)
        assertNull(result.playbackActiveClass)
    }

    @Test
    fun `spine document without overlay returns null`() {
        assertNull(overlay(opf, "<smil/>", spineHref = "text/ch2.xhtml"))
        assertNull(findMediaOverlayItem(xml(opf), "OEBPS/text/ch2.xhtml", "OEBPS", ::join))
        assertTrue(findMediaOverlayItem(xml(opf), "OEBPS/text/ch1.xhtml", "OEBPS", ::join) != null)
    }

    @Test
    fun `manifest hrefs with dot segments match the zip path`() {
        val dotted = opf.replace("href=\"text/ch1.xhtml\"", "href=\"./text/../text/ch1.xhtml\"")

        assertTrue(findMediaOverlayItem(xml(dotted), "OEBPS/text/ch1.xhtml", "OEBPS", ::join) != null)
        assertNull(findMediaOverlayItem(xml(dotted), "text/ch1.xhtml", "OEBPS", ::join))
    }

    @Test
    fun `manifest hrefs leaving the package dir match the zip path`() {
        val outside = opf.replace("href=\"text/ch1.xhtml\"", "href=\"../Text/ch1.xhtml\"")

        assertTrue(findMediaOverlayItem(xml(outside), "Text/ch1.xhtml", "OEBPS", ::join) != null)
    }

    @Test
    fun `epub2 package without overlay references returns null`() {
        val epub2 = """
            <package version="2.0"><manifest>
              <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
            </manifest><spine toc="ncx"><itemref idref="c1"/></spine></package>
        """.trimIndent()

        assertNull(overlay(epub2, "<smil/>"))
    }

    @Test
    fun `missing or empty smil returns null`() {
        assertNull(overlay(opf, null))
        assertFalse(overlay(opf, "<smil><body/></smil>") != null)
    }

    @Test
    fun `percent encoded manifest hrefs match the decoded spine href`() {
        val encoded = opf.replace("text/ch1.xhtml", "text/Chapter%201.xhtml")
        val smil = """<smil><body><par><text src="../text/Chapter%201.xhtml#p"/>""" +
            """<audio src="../a.mp3"/></par></body></smil>"""

        val result = overlay(encoded, smil, spineHref = "text/Chapter 1.xhtml")!!

        assertEquals("OEBPS/text/Chapter 1.xhtml", result.pars.single().textHref)
    }

    @Test
    fun `pars of another document are dropped`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../a.mp3" clipBegin="0s" clipEnd="1s"/></par>
              <par><text src="../text/ch2.xhtml#p1"/><audio src="../a.mp3" clipBegin="1s" clipEnd="2s"/></par>
              <par><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="2s" clipEnd="3s"/></par>
            </body></smil>
        """.trimIndent()

        val pars = overlay(opf, smil)!!.pars

        assertEquals(listOf(0L, 2000L), pars.map { it.clipBeginMs })
        assertTrue(pars.all { it.textHref == "OEBPS/text/ch1.xhtml" })
        assertNull(overlay(opf, smil.replace("ch1.xhtml", "ch3.xhtml")))
    }

    @Test
    fun `entry paths are not decoded again`() {
        val encoded = opf.replace("text/ch1.xhtml", "text/ch%2520.xhtml")
        val smil = """<smil><body><par><text src="../text/ch%2520.xhtml#p"/>""" +
            """<audio src="../a.mp3"/></par></body></smil>"""

        val result = overlay(encoded, smil, spineHref = "text/ch%20.xhtml")!!

        assertEquals("OEBPS/text/ch%20.xhtml", result.documentPath)
        assertEquals("OEBPS/text/ch%20.xhtml", result.pars.single().textHref)
    }

    @Test
    fun `too many pars is no overlay`() {
        val par = """<par><text src="../text/ch1.xhtml#p"/><audio src="../a.mp3"/></par>"""
        val smil = "<smil><body>${par.repeat(100_001)}</body></smil>"

        assertNull(overlay(opf, smil))
    }

    @Test
    fun `pars nested inside a par are ignored`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../a.mp3" clipBegin="0s" clipEnd="1s"/>
                <par><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="1s" clipEnd="2s"/></par>
              </par>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf("p1"), overlay(opf, smil)!!.pars.map { it.fragmentId })
    }

    @Test
    fun `pars ending before they begin are dropped`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../a.mp3" clipBegin="5s" clipEnd="2s"/></par>
              <par><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="5s" clipEnd="6s"/></par>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf("p2"), overlay(opf, smil)!!.pars.map { it.fragmentId })
    }

    @Test
    fun `pars with a malformed explicit clip are dropped`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../a.mp3" clipBegin="0s" clipEnd="oops"/></par>
              <par><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="bad" clipEnd="2s"/></par>
              <par><text src="../text/ch1.xhtml#p3"/><audio src="../a.mp3" clipBegin="2s"/></par>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf("p3"), overlay(opf, smil)!!.pars.map { it.fragmentId })
    }

    @Test
    fun `percent encoded chapter paths match a file name with a space`() {
        val spaced = opf.replace("text/ch1.xhtml", "text/Chapter%201.xhtml")
        val smil = """<smil><body><par><text src="../text/Chapter%201.xhtml#p"/>""" +
            """<audio src="../a.mp3"/></par></body></smil>"""

        val result = overlay(spaced, smil, spineHref = "text/Chapter%201.xhtml")!!

        assertEquals("OEBPS/text/Chapter 1.xhtml", result.documentPath)
        assertEquals("p", result.pars.single().fragmentId)
    }

    @Test
    fun `zero length clips are dropped`() {
        val smil = """
            <smil><body>
              <par><text src="../text/ch1.xhtml#p1"/><audio src="../a.mp3" clipBegin="2s" clipEnd="2s"/></par>
              <par><text src="../text/ch1.xhtml#p2"/><audio src="../a.mp3" clipBegin="2s" clipEnd="3s"/></par>
            </body></smil>
        """.trimIndent()

        assertEquals(listOf("p2"), overlay(opf, smil)!!.pars.map { it.fragmentId })
    }

    @Test
    fun `audio support follows the extension or the declared media type`() {
        assertTrue(isSupportedNarrationAudio("OEBPS/audio/a.mp3"))
        assertTrue(isSupportedNarrationAudio("OEBPS/audio/track"))
        assertFalse(isSupportedNarrationAudio("OEBPS/audio/a.bin"))
        assertTrue(isSupportedNarrationAudio("OEBPS/audio/a.bin", "audio/mpeg"))
        assertFalse(isSupportedNarrationAudio("OEBPS/audio/a.bin", "application/octet-stream"))
        assertFalse(isSupportedNarrationAudio("OEBPS/audio/track", "application/octet-stream"))
        assertEquals("opus", narrationAudioExtension("audio/ogg; codecs=opus"))
        assertEquals("ogg", narrationAudioExtension("audio/ogg"))
        assertEquals("opus", narrationAudioExtension("audio/opus"))
    }

    @Test
    fun `packaged audio extension honors declared codecs in any case`() {
        assertEquals("ogg", narrationAudioFileExtension("audio/speech.opus", "audio/ogg; codecs=vorbis"))
        assertEquals("ogg", narrationAudioFileExtension("audio/speech.opus", "audio/ogg; CODECS=vorbis"))
        assertEquals("opus", narrationAudioFileExtension("audio/speech.opus", "audio/ogg; CODECS=opus"))
        assertEquals("opus", narrationAudioFileExtension("audio/speech.opus", "audio/ogg"))
        assertEquals("ogg", narrationAudioFileExtension("audio/speech.ogg", "audio/ogg"))
        assertEquals("mp3", narrationAudioFileExtension("audio/track", null))
        assertEquals("m4a", narrationAudioFileExtension("audio/a.m4a", null))
        assertNull(narrationAudioFileExtension("audio/a.bin", "application/octet-stream"))
    }
}
