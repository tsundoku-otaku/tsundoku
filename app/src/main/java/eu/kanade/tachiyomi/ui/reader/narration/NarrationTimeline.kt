package eu.kanade.tachiyomi.ui.reader.narration

import mihon.core.archive.Par

/** Maps par indexes to (audio segment, position), one gapless segment per run of pars sharing a file. */
class NarrationTimeline(val pars: List<Par>) {

    data class Segment(val audioHref: String, val firstPar: Int, val lastPar: Int)

    // A segment is one clip of one file, so a gap or jump in the clip positions starts a new segment.
    val segments: List<Segment> = buildList {
        var start = 0
        for (i in 1..pars.size) {
            if (i == pars.size || !continues(pars[i - 1], pars[i])) {
                add(Segment(pars[start].audioHref, start, i - 1))
                start = i
            }
        }
    }.takeIf { pars.isNotEmpty() }.orEmpty()

    // Pars sharing one clip stay in its segment, so the clip is not played again for each of them.
    private fun continues(previous: Par, next: Par): Boolean =
        previous.audioHref == next.audioHref &&
            when {
                previous.clipEndMs < 0 -> next.clipBeginMs >= previous.clipBeginMs
                next.clipBeginMs == previous.clipBeginMs && next.clipEndMs == previous.clipEndMs -> true
                else -> previous.clipEndMs == next.clipBeginMs
            }

    fun segmentOfPar(parIndex: Int): Int {
        val index = segments.binarySearch { segment ->
            when {
                parIndex < segment.firstPar -> 1
                parIndex > segment.lastPar -> -1
                else -> 0
            }
        }
        require(index >= 0) { "par $parIndex out of range" }
        return index
    }

    fun clipStartMs(segmentIndex: Int): Long {
        val segment = segments[segmentIndex]
        return (segment.firstPar..segment.lastPar).minOf { pars[it].clipBeginMs }
    }

    fun clipEndMs(segmentIndex: Int): Long? {
        val segment = segments[segmentIndex]
        if (pars[segment.lastPar].clipEndMs < 0) return null
        return (segment.firstPar..segment.lastPar).maxOf {
            pars[it].clipEndMs
        }.takeIf { it >= clipStartMs(segmentIndex) }
    }

    /** Index of the par playing at [positionMs] from the clip start of [segmentIndex], clamped to its bounds. */
    fun parAt(segmentIndex: Int, positionMs: Long): Int {
        val segment = segments[segmentIndex]
        val filePositionMs = clipStartMs(segmentIndex) + positionMs
        var low = segment.firstPar
        var high = segment.lastPar
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (pars[mid].clipBeginMs <= filePositionMs) low = mid else high = mid - 1
        }
        while (low > segment.firstPar && pars[low - 1].clipBeginMs == pars[low].clipBeginMs) low--
        return low
    }

    fun seekTarget(parIndex: Int): Pair<Int, Long> {
        val segment = segmentOfPar(parIndex)
        return segment to pars[parIndex].clipBeginMs - clipStartMs(segment)
    }

    /** Next par index from [from] in direction [delta], optionally passing over skippable pars. */
    fun step(from: Int, delta: Int, skipSkippable: Boolean): Int? = step(pars, from, delta, skipSkippable)

    companion object {
        /** Next index of [pars] from [from] in direction [delta], optionally passing over skippable pars. */
        fun step(pars: List<Par>, from: Int, delta: Int, skipSkippable: Boolean): Int? {
            require(delta == 1 || delta == -1)
            var i = from + delta
            while (i in pars.indices) {
                if (!skipSkippable || !pars[i].skippable) return i
                i += delta
            }
            return null
        }
    }

    /** Par for a text fragment id, used to seek by tapping highlighted text. */
    fun parOfFragment(fragmentId: String): Int? =
        pars.indexOfFirst { it.fragmentId == fragmentId }.takeIf { it >= 0 }
}
