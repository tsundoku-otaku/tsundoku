package mihon.core.archive

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.math.BigDecimal
import java.math.RoundingMode

/** SMIL media overlay of one spine document, with normalized zip entry paths and pars in document order. */
data class MediaOverlay(
    val documentPath: String,
    val activeClass: String,
    val playbackActiveClass: String?,
    val pars: List<Par>,
)

/** [clipEndMs] is -1 when the clip runs to the end of the audio file. */
data class Par(
    val textHref: String,
    val fragmentId: String,
    val audioHref: String,
    val clipBeginMs: Long,
    val clipEndMs: Long,
    val skippable: Boolean,
)

internal const val DEFAULT_ACTIVE_CLASS = "-epub-media-overlay-active"

internal const val MAX_SMIL_BYTES = 16L * 1024 * 1024
internal const val MAX_SMIL_PARS = 100_000

private val SKIPPABLE_TYPES = setOf(
    "sidebar", "practice", "marginalia", "annotation", "help", "note", "footnote", "rearnote",
    "footnotes", "rearnotes", "pagebreak", "page-list", "table", "table-row", "table-cell",
    "list", "list-item",
)

private val CLOCK_UNITS = listOf("ms" to 1L, "min" to 60_000L, "h" to 3_600_000L, "s" to 1_000L)
private val CLOCK_INTEGER = Regex("[0-9]{1,15}")
private val CLOCK_NUMBER = Regex("[0-9]{1,15}([.][0-9]+)?")

private fun clockDecimal(text: String): BigDecimal {
    val fraction = text.substringAfter('.', "").take(9)
    return BigDecimal(if (fraction.isEmpty()) text.substringBefore('.') else "${text.substringBefore('.')}.$fraction")
}

/** Parses a SMIL clock value (`hh:mm:ss.fff`, `mm:ss`, `12.5s`, `1500ms`, `2min`, `1h`, `npt=`) into ms. */
fun parseClockValue(raw: String?): Long? {
    var value = raw?.trim()?.removePrefix("npt=")?.trim().orEmpty()
    if (value.isEmpty()) return null

    try {
        if (':' in value) {
            val parts = value.split(':')
            if (parts.size !in 2..3) return null
            if (!CLOCK_NUMBER.matches(parts.last()) || parts.dropLast(1).any { !CLOCK_INTEGER.matches(it) }) return null
            val seconds = clockDecimal(parts.last())
            val minutes = parts[parts.size - 2].toLong()
            val hours = if (parts.size == 3) parts[0].toLong() else 0L
            if (seconds >= BigDecimal(60) || (minutes > 59 && parts.size == 3)) return null
            return BigDecimal(hours).multiply(BigDecimal(3_600_000L))
                .add(BigDecimal(minutes).multiply(BigDecimal(60_000L)))
                .add(seconds.multiply(BigDecimal(1000)))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        }

        var factor = 1_000L
        for ((suffix, unitMs) in CLOCK_UNITS) {
            if (value.endsWith(suffix)) {
                value = value.removeSuffix(suffix).trim()
                factor = unitMs
                break
            }
        }
        if (!CLOCK_NUMBER.matches(value)) return null
        val number = clockDecimal(value)
        return number.multiply(BigDecimal(factor)).setScale(0, RoundingMode.HALF_UP).longValueExact()
    } catch (_: NumberFormatException) {
        return null
    } catch (_: ArithmeticException) {
        return null
    }
}

private fun Element.attrIgnoreCase(vararg names: String): String? =
    attributes().asList().firstOrNull { attribute -> names.any { it.equals(attribute.key, ignoreCase = true) } }
        ?.value

private fun Element.hasSkippableType(): Boolean {
    val types = attrIgnoreCase("epub:type", "type") ?: return false
    return types.split(Regex("\\s+")).any { it in SKIPPABLE_TYPES }
}

/** Flattens a SMIL document into pars, [resolve] maps SMIL-relative paths to zip entry paths. */
fun parseSmilPars(smil: Document, resolve: (String) -> String): List<Par> {
    val raw = ArrayList<Par>()
    val pending = ArrayDeque<Pair<Element, Boolean>>()
    pending.addLast(smil to false)
    while (pending.isNotEmpty()) {
        val (element, inheritedSkippable) = pending.removeLast()
        val skippable = inheritedSkippable || element.hasSkippableType()
        if (element.normalName() != "par") {
            element.children().asReversed().forEach { pending.addLast(it to skippable) }
            continue
        }
        if (raw.size >= MAX_SMIL_PARS) return emptyList()
        val text = element.children().firstOrNull { it.normalName() == "text" } ?: continue
        val audio = element.children().firstOrNull { it.normalName() == "audio" } ?: continue
        val textSrc = text.attrIgnoreCase("src").orEmpty()
        val audioSrc = audio.attrIgnoreCase("src").orEmpty()
        // An empty fragment targets the whole document.
        val fragment = urlDecodePath(textSrc.substringAfter('#', ""))
        if (audioSrc.isEmpty()) continue
        val rawClipBegin = audio.attrIgnoreCase("clipBegin", "clip-begin")
        val rawClipEnd = audio.attrIgnoreCase("clipEnd", "clip-end")
        val clipBeginMs = parseClockValue(rawClipBegin) ?: if (rawClipBegin.isNullOrBlank()) 0L else continue
        val clipEndMs = parseClockValue(rawClipEnd) ?: if (rawClipEnd.isNullOrBlank()) -1L else continue
        if (clipEndMs in 0..clipBeginMs) continue

        raw += Par(
            textHref = resolve(textSrc.substringBefore('#')),
            fragmentId = fragment,
            audioHref = resolve(audioSrc.substringBefore('#')),
            clipBeginMs = clipBeginMs,
            clipEndMs = clipEndMs,
            skippable = skippable,
        )
    }

    return raw
}

fun isSupportedNarrationAudio(href: String, mediaType: String? = null): Boolean {
    val extension = href.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "").lowercase()
    if (mediaType != null && narrationAudioExtension(mediaType) != null) return true
    if (extension.isEmpty()) return mediaType == null
    return extension in EpubWriter.AUDIO_EXTENSIONS
}

fun narrationAudioExtension(mediaType: String): String? {
    val parameters = mediaType.substringAfter(';', "").lowercase()
    return when (mediaType.substringBefore(';').trim().lowercase()) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a"
        "audio/aac" -> "aac"
        "audio/ogg" -> if ("opus" in parameters) "opus" else "ogg"
        "audio/opus" -> "opus"
        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
        else -> null
    }
}

/**
 * Extension to package the audio entry [href] under, from its declared [mediaType] and its own file
 * extension, or null when neither identifies a supported format.
 */
fun narrationAudioFileExtension(href: String, mediaType: String?): String? {
    val ownExtension = href.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "")
        .takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
    // A plain audio/ogg also covers opus, which its own .opus extension tells apart.
    val declared = mediaType?.let(::narrationAudioExtension)?.let {
        val parameters = mediaType.substringAfter(';', "")
        if (it == "ogg" && !parameters.contains("codecs", ignoreCase = true) && ownExtension.equals("opus", true)) {
            "opus"
        } else {
            it
        }
    }
    return declared
        ?: ownExtension?.takeIf { it.lowercase() in EpubWriter.AUDIO_EXTENSIONS }
        ?: "mp3".takeIf { ownExtension == null && mediaType == null }
}

/** Reads a global (non-refining) `<meta property="[property]">` value from an OPF document. */
internal fun Document.opfMetaProperty(property: String): String? =
    getElementsByTag("meta")
        .firstOrNull { it.attr("property") == property && !it.hasAttr("refines") }
        ?.text()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

fun findMediaOverlayItem(
    opf: Document,
    documentPath: String,
    packageDir: String,
    resolve: (base: String, relative: String) -> String,
): Element? {
    val target = resolve("", documentPath)
    val decodedTarget = resolve("", urlDecodePath(documentPath))
    val items = opf.select("manifest > item").filter { it.hasAttr("media-overlay") }
    return items.firstOrNull { resolve(packageDir, urlDecodePath(it.attr("href"))) == target }
        ?: items.firstOrNull { resolve(packageDir, urlDecodePath(it.attr("href"))) == decodedTarget }
}

fun buildMediaOverlay(
    opf: Document,
    documentPath: String,
    packageDir: String,
    resolve: (base: String, relative: String) -> String,
    parentOf: (String) -> String,
    readSmil: (String) -> Document?,
): MediaOverlay? {
    val item = findMediaOverlayItem(opf, documentPath, packageDir, resolve) ?: return null
    val smilItem = opf.select("manifest > item").firstOrNull { it.attr("id") == item.attr("media-overlay") }
        ?: return null

    val smilPath = resolve(packageDir, urlDecodePath(smilItem.attr("href")))
    val smil = readSmil(smilPath) ?: return null
    val smilDir = parentOf(smilPath)
    val target = resolve(packageDir, urlDecodePath(item.attr("href")))
    val pars = parseSmilPars(smil) { resolve(smilDir, urlDecodePath(it)) }.filter { it.textHref == target }
    if (pars.isEmpty()) return null

    return MediaOverlay(
        documentPath = target,
        activeClass = opf.opfMetaProperty("media:active-class") ?: DEFAULT_ACTIVE_CLASS,
        playbackActiveClass = opf.opfMetaProperty("media:playback-active-class"),
        pars = pars,
    )
}

internal fun urlDecodePath(value: String): String =
    runCatching { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)
