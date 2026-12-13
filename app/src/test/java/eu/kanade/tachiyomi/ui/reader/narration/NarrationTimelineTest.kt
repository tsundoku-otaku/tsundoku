package eu.kanade.tachiyomi.ui.reader.narration

import mihon.core.archive.Par
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NarrationTimelineTest {

    private fun par(id: String, audio: String, begin: Long, end: Long, skippable: Boolean = false) =
        Par("t.xhtml", id, audio, begin, end, skippable)

    private val timeline = NarrationTimeline(
        listOf(
            par("p1", "a.mp3", 0, 2000),
            par("p2", "a.mp3", 2000, 4000),
            par("p3", "a.mp3", 4000, 6000, skippable = true),
            par("p4", "b.mp3", 0, 1500),
            par("p5", "b.mp3", 1500, -1),
        ),
    )

    @Test
    fun `consecutive pars of one file form a segment`() {
        assertEquals(
            listOf(NarrationTimeline.Segment("a.mp3", 0, 2), NarrationTimeline.Segment("b.mp3", 3, 4)),
            timeline.segments,
        )
    }

    @Test
    fun `pars sharing one clip stay in one segment`() {
        val t = NarrationTimeline(listOf(par("a", "x", 0, 5), par("b", "x", 0, 5), par("c", "x", 5, 9)))
        assertEquals(listOf(NarrationTimeline.Segment("x", 0, 2)), t.segments)
        assertEquals(0 to 0L, t.seekTarget(1))
        assertEquals(2, t.parAt(0, 6))
    }

    @Test
    fun `same file split by another file yields separate segments`() {
        val t = NarrationTimeline(listOf(par("a", "x", 0, 1), par("b", "y", 0, 1), par("c", "x", 1, 2)))
        assertEquals(
            listOf(
                NarrationTimeline.Segment("x", 0, 0),
                NarrationTimeline.Segment("y", 1, 1),
                NarrationTimeline.Segment("x", 2, 2),
            ),
            t.segments,
        )
    }

    @Test
    fun `empty overlay has no segments`() {
        assertEquals(0, NarrationTimeline(emptyList()).segments.size)
    }

    @Test
    fun `position maps to the par whose clip contains it`() {
        assertEquals(0, timeline.parAt(0, 0))
        assertEquals(0, timeline.parAt(0, 1999))
        assertEquals(1, timeline.parAt(0, 2000))
        assertEquals(2, timeline.parAt(0, 99_999))
        assertEquals(3, timeline.parAt(1, 100))
        assertEquals(4, timeline.parAt(1, 1500))
    }

    @Test
    fun `seek target gives segment and clip start`() {
        assertEquals(0 to 4000L, timeline.seekTarget(2))
        assertEquals(1 to 1500L, timeline.seekTarget(4))
    }

    @Test
    fun `segment clip spans its pars`() {
        assertEquals(0L, timeline.clipStartMs(0))
        assertEquals(6000L, timeline.clipEndMs(0))
        assertNull(timeline.clipEndMs(1))
    }

    @Test
    fun `positions are relative to the segment clip start`() {
        val t = NarrationTimeline(listOf(par("p1", "a.mp3", 5000, 7000), par("p2", "a.mp3", 7000, 9000)))

        assertEquals(5000L, t.clipStartMs(0))
        assertEquals(9000L, t.clipEndMs(0))
        assertEquals(0 to 2000L, t.seekTarget(1))
        assertEquals(0, t.parAt(0, 1999))
        assertEquals(1, t.parAt(0, 2000))
    }

    @Test
    fun `step passes over skippable pars when asked`() {
        assertEquals(2, timeline.step(1, 1, skipSkippable = false))
        assertEquals(3, timeline.step(1, 1, skipSkippable = true))
        assertEquals(1, timeline.step(3, -1, skipSkippable = true))
        assertNull(timeline.step(4, 1, skipSkippable = false))
        assertNull(timeline.step(0, -1, skipSkippable = false))
    }

    @Test
    fun `fragment lookup`() {
        assertEquals(3, timeline.parOfFragment("p4"))
        assertNull(timeline.parOfFragment("zzz"))
    }

    @Test
    fun `open ended pars of one file follow each other without shortening the clip`() {
        val t = NarrationTimeline(listOf(par("p1", "a.mp3", 0, -1), par("p2", "a.mp3", 3000, -1)))

        assertEquals(listOf(NarrationTimeline.Segment("a.mp3", 0, 1)), t.segments)
        assertNull(t.clipEndMs(0))
        assertEquals(0, t.parAt(0, 2999))
        assertEquals(1, t.parAt(0, 3000))
    }

    @Test
    fun `segment ends with its last par when earlier pars are open ended`() {
        val t = NarrationTimeline(listOf(par("p1", "a.mp3", 0, -1), par("p2", "a.mp3", 3000, 5000)))

        assertEquals(5000L, t.clipEndMs(0))
    }

    @Test
    fun `open ended par followed by an earlier clip starts a new segment`() {
        val t = NarrationTimeline(listOf(par("p1", "a.mp3", 3000, -1), par("p2", "a.mp3", 0, 1000)))

        assertEquals(
            listOf(NarrationTimeline.Segment("a.mp3", 0, 0), NarrationTimeline.Segment("a.mp3", 1, 1)),
            t.segments,
        )
    }

    @Test
    fun `an explicit end equal to the start is kept`() {
        val t = NarrationTimeline(listOf(par("p1", "a.mp3", 2000, 2000)))

        assertEquals(2000L, t.clipEndMs(0))
    }

    @Test
    fun `pars sharing a start map to the first of them`() {
        val t =
            NarrationTimeline(
                listOf(par("p1", "a.mp3", 0, -1), par("p2", "a.mp3", 0, -1), par("p3", "a.mp3", 2000, -1)),
            )

        assertEquals(0, t.parAt(0, 500))
        assertEquals(0 to 0L, t.seekTarget(1))
        assertEquals(2, t.parAt(0, 2500))
    }
}
