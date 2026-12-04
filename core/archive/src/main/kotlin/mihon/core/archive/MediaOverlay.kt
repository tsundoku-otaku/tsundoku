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

private val SKIPPABLE_TYPES = setOf(
    "sidebar", "practice", "marginalia", "annotation", "help", "note", "footnote", "rearnote",
    "footnotes", "rearnotes", "pagebreak", "page-list", "table", "table-row", "table-cell",
    "list", "list-item",
)

private val CLOCK_UNITS = listOf("ms" to 1L, "min" to 60_000L, "h" to 3_600_000L, "s" to 1_000L)

/** Parses a SMIL clock value (`hh:mm:ss.fff`, `mm:ss`, `12.5s`, `1500ms`, `2min`, `1h`, `npt=`) into ms. */
fun parseClockValue(raw: String?): Long? {
    var value = raw?.trim()?.removePrefix("npt=")?.trim().orEmpty()
    if (value.isEmpty()) return null

    try {
        if (':' in value) {
            val parts = value.split(':')
            if (parts.size !in 2..3) return null
            val seconds = BigDecimal(parts.last())
            val minutes = parts[parts.size - 2].toLong()
            val hours = if (parts.size == 3) parts[0].toLong() else 0L
            if (seconds.signum() < 0 || minutes < 0 || hours < 0 || (minutes > 59 && parts.size == 3)) return null
            return hours * 3_600_000L + minutes * 60_000L + seconds.toMillis()
        }

        var factor = 1_000L
        for ((suffix, unitMs) in CLOCK_UNITS) {
            if (value.endsWith(suffix)) {
                value = value.removeSuffix(suffix).trim()
                factor = unitMs
                break
            }
        }
        val number = BigDecimal(value)
        if (number.signum() < 0) return null
        return number.multiply(BigDecimal(factor)).setScale(0, RoundingMode.HALF_UP).toLong()
    } catch (_: NumberFormatException) {
        return null
    }
}

private fun BigDecimal.toMillis(): Long =
    multiply(BigDecimal(1000)).setScale(0, RoundingMode.HALF_UP).toLong()

private fun Element.attrIgnoreCase(vararg names: String): String? =
    attributes().asList().firstOrNull { attribute -> names.any { it.equals(attribute.key, ignoreCase = true) } }
        ?.value

private fun Element.isSkippable(): Boolean {
    var node: Element? = this
    while (node != null) {
        val types = node.attrIgnoreCase("epub:type", "type")
        if (types != null && types.split(Regex("\\s+")).any { it in SKIPPABLE_TYPES }) return true
        node = node.parent()
    }
    return false
}

/** Flattens a SMIL document into pars, [resolve] maps SMIL-relative paths to zip entry paths. */
fun parseSmilPars(smil: Document, resolve: (String) -> String): List<Par> {
    val raw = ArrayList<Par>()
    for (par in smil.getElementsByTag("par")) {
        val text = par.getElementsByTag("text").firstOrNull() ?: continue
        val audio = par.getElementsByTag("audio").firstOrNull() ?: continue
        val textSrc = text.attrIgnoreCase("src").orEmpty()
        val audioSrc = audio.attrIgnoreCase("src").orEmpty()
        // An empty fragment targets the whole document.
        val fragment = urlDecodePath(textSrc.substringAfter('#', ""))
        if (audioSrc.isEmpty()) continue

        raw += Par(
            textHref = resolve(textSrc.substringBefore('#')),
            fragmentId = fragment,
            audioHref = resolve(audioSrc.substringBefore('#')),
            clipBeginMs = parseClockValue(audio.attrIgnoreCase("clipBegin", "clip-begin")) ?: 0L,
            clipEndMs = parseClockValue(audio.attrIgnoreCase("clipEnd", "clip-end")) ?: -1L,
            skippable = par.isSkippable(),
        )
    }

    return raw.mapIndexed { index, par ->
        if (par.clipEndMs >= 0) return@mapIndexed par
        val next = raw.getOrNull(index + 1)
        if (next != null && next.audioHref == par.audioHref && next.clipBeginMs >= par.clipBeginMs) {
            par.copy(clipEndMs = next.clipBeginMs)
        } else {
            par
        }
    }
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
): Element? =
    resolve("", urlDecodePath(documentPath)).let { target ->
        opf.select("manifest > item").firstOrNull {
            it.hasAttr("media-overlay") && resolve(packageDir, urlDecodePath(it.attr("href"))) == target
        }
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
    val pars = parseSmilPars(smil) { resolve(smilDir, urlDecodePath(it)) }
    if (pars.isEmpty()) return null

    return MediaOverlay(
        documentPath = resolve("", urlDecodePath(documentPath)),
        activeClass = opf.opfMetaProperty("media:active-class") ?: DEFAULT_ACTIVE_CLASS,
        playbackActiveClass = opf.opfMetaProperty("media:playback-active-class"),
        pars = pars,
    )
}

private fun urlDecodePath(value: String): String =
    runCatching { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)
