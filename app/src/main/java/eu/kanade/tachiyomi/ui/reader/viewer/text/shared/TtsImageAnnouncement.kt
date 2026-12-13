package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

/**
 * Builds the text TTS speaks for a chapter so images get announced instead of being skipped.
 *
 * In the TextView path every `<img>` shows up in the chapter text as the object replacement
 * character (what `Html.fromHtml` puts under an ImageSpan), so the spoken text is built by
 * replacing each occurrence with a short announcement. Because the spoken text then differs
 * from the rendered [fullText], the builder also produces offset maps so highlight ranges and
 * tap positions can be converted both ways.
 */
object TtsImageAnnouncement {

    const val MODE_OFF = "off"
    const val MODE_IMAGE = "image"
    const val MODE_ALT = "alt"

    /** `Html.fromHtml` marks every `<img>` with the object replacement character. */
    const val IMAGE_CHAR = '\uFFFC'

    const val DEFAULT_PLACEHOLDER = "Image"

    /**
     * The announcement spoken for one image: [MODE_ALT] leads with "Image." so any alt text is
     * still identifiable as an image, [MODE_IMAGE] is "Image.", and [MODE_OFF] speaks nothing
     * (null). Sentence punctuation is added so the engine pauses after.
     */
    fun placeholderFor(mode: String, alt: String?): String? {
        return when (mode) {
            MODE_IMAGE -> "$DEFAULT_PLACEHOLDER."
            MODE_ALT -> {
                val cleaned = alt?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }
                    ?: return "$DEFAULT_PLACEHOLDER."
                "$DEFAULT_PLACEHOLDER. ${punctuate(cleaned)}"
            }
            else -> null
        }
    }

    private fun punctuate(text: String) =
        if (text.last() in listOf('.', '!', '?', '…')) text else "$text."

    /**
     * The chapter text with every image character replaced by its announcement, plus offset maps
     * between the two coordinate spaces. Null when images are not announced ([MODE_OFF]) or the
     * text has no images, in which case the source text is spoken verbatim.
     */
    fun build(text: String, mode: String, altFor: (Int) -> String?): SpokenText? {
        if (mode == MODE_OFF || !text.contains(IMAGE_CHAR)) return null

        val spoken = StringBuilder(text.length)
        val sourceToSpoken = IntArray(text.length + 1)
        val spokenToSource = mutableListOf<Int>()
        var imageIndex = 0

        for (i in text.indices) {
            if (text[i] != IMAGE_CHAR) {
                sourceToSpoken[i] = spoken.length
                spoken.append(text[i])
                spokenToSource.add(i)
                continue
            }
            val placeholder = placeholderFor(mode, altFor(imageIndex))
            imageIndex++
            if (placeholder == null) {
                sourceToSpoken[i] = spoken.length
                continue
            }
            // Keep the announcement from gluing onto the surrounding words.
            if (spoken.isNotEmpty() && !spoken.last().isWhitespace()) {
                spoken.append(' ')
                spokenToSource.add(i)
            }
            sourceToSpoken[i] = spoken.length
            for (c in placeholder) {
                spoken.append(c)
                spokenToSource.add(i)
            }
            if (i + 1 < text.length && !text[i + 1].isWhitespace()) {
                spoken.append(' ')
                spokenToSource.add(i)
            }
        }
        sourceToSpoken[text.length] = spoken.length
        spokenToSource.add(text.length)

        return SpokenText(
            text = spoken.toString(),
            sourceToSpoken = sourceToSpoken,
            spokenToSource = spokenToSource.toIntArray(),
        )
    }

    /** Text TTS speaks, with offset maps to and from the rendered chapter text. */
    class SpokenText(
        val text: String,
        private val sourceToSpoken: IntArray,
        private val spokenToSource: IntArray,
    ) {
        fun toSpokenOffset(sourceOffset: Int): Int =
            sourceToSpoken[sourceOffset.coerceIn(0, sourceToSpoken.size - 1)]

        fun toSourceOffset(spokenOffset: Int): Int =
            spokenToSource[spokenOffset.coerceIn(0, spokenToSource.size - 1)]
    }
}
