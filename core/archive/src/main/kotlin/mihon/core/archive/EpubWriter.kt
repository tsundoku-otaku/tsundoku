package mihon.core.archive

import org.jsoup.Jsoup
import java.io.File
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * EPUB writer for creating EPUB 3.0 files (with EPUB 2 compatibility).
 * Creates a valid EPUB with: mimetype, META-INF/container.xml, content.opf, nav.xhtml, chapter HTML files,
 * and optionally embedded chapter images.
 *
 * @param deflateLevel Deflate compression level (0-9). 0 = no compression (stored), 9 = max compression.
 *                     Default is [java.util.zip.Deflater.DEFAULT_COMPRESSION] (-1).
 *                     The `mimetype` entry is ALWAYS stored uncompressed per the EPUB spec.
 */
class EpubWriter(
    private val deflateLevel: Int = java.util.zip.Deflater.DEFAULT_COMPRESSION,
) {

    @Suppress("ArrayInDataClass")
    data class EmbeddedImage(
        val id: String,
        val bytes: ByteArray,
        val mimeType: String,
        val extension: String,
    )

    /** Media overlay carried into the export, [audio] maps a source [Par.audioHref] to an extracted local file. */
    data class Narration(
        val activeClass: String,
        val playbackActiveClass: String?,
        val pars: List<Par>,
        val audio: Map<String, File>,
        /** Length of each [audio] file in ms, for clips that run to the end of their file. */
        val audioDurationsMs: Map<String, Long> = emptyMap(),
    )

    data class Chapter(
        val title: String,
        val content: String,
        val order: Int = 0,
        val images: List<EmbeddedImage> = emptyList(),
        val narration: Narration? = null,
    )

    data class Metadata(
        val title: String,
        val author: String? = null,
        val description: String? = null,
        val language: String = "en",
        val coverImagePath: String? = null,
        val genres: List<String> = emptyList(),
        val publisher: String? = null,
    )

    fun write(
        outputStream: OutputStream,
        metadata: Metadata,
        chapters: List<Chapter>,
        coverImage: ByteArray? = null,
        customCss: String? = null,
        customJs: String? = null,
    ) {
        val bookId = UUID.randomUUID().toString()

        val (coverMimeType, coverExtension) = if (coverImage !=
            null
        ) {
            detectImageType(coverImage)
        } else {
            "image/jpeg" to "jpg"
        }
        val coverFileName = "cover.$coverExtension"

        val cssBody = customCss?.takeIf { it.isNotBlank() }
        val jsBody = customJs?.takeIf { it.isNotBlank() }

        ZipOutputStream(outputStream).use { zip ->
            zip.setLevel(deflateLevel)
            writeMimetype(zip)
            writeContainerXml(zip)

            if (coverImage != null) {
                writeEntry(zip, "OEBPS/images/$coverFileName", coverImage)
            }

            if (cssBody != null) {
                writeEntry(zip, "OEBPS/$CUSTOM_CSS_PATH", cssBody)
            }
            if (jsBody != null) {
                writeEntry(zip, "OEBPS/$CUSTOM_JS_PATH", jsBody)
            }

            chapters.forEachIndexed { chIdx, chapter ->
                val chapterPrefix = chapterFilePrefix(chIdx)
                chapter.images.forEach { img ->
                    val epubFileName = chapterImageFileName(chapterPrefix, img)
                    writeEntry(zip, "OEBPS/images/$epubFileName", img.bytes)
                }
            }

            // Written first so the chapter CSS uses the class the OPF declares, from the narration that survived.
            val overlays = writeNarration(zip, chapters)
            chapters.forEachIndexed { index, chapter ->
                writeChapter(
                    zip,
                    index,
                    chapter,
                    includeCustomCss = cssBody != null,
                    includeCustomJs = jsBody != null,
                    narrationClass = overlays.activeClass?.takeIf { index in overlays.chapterSmil },
                )
            }

            writeNavDocument(zip, chapters)
            writeNcxDocument(zip, metadata, chapters, bookId)
            writePackageDocument(
                zip = zip,
                metadata = metadata,
                chapters = chapters,
                hasCover = coverImage != null,
                bookId = bookId,
                coverFileName = coverFileName,
                coverMimeType = coverMimeType,
                hasCustomCss = cssBody != null,
                hasCustomJs = jsBody != null,
                overlays = overlays,
            )
        }
    }

    private fun writeMimetype(zip: ZipOutputStream) {
        val content = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val entry = ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = content.size.toLong()
            compressedSize = content.size.toLong()
            crc = CRC32().apply { update(content) }.value
        }
        zip.putNextEntry(entry)
        zip.write(content)
        zip.closeEntry()
    }

    private fun writeContainerXml(zip: ZipOutputStream) {
        val content = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
    <rootfiles>
        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
    </rootfiles>
</container>"""
        writeEntry(zip, "META-INF/container.xml", content)
    }

    private fun writeChapter(
        zip: ZipOutputStream,
        index: Int,
        chapter: Chapter,
        includeCustomCss: Boolean,
        includeCustomJs: Boolean,
        narrationClass: String? = null,
    ) {
        val chapterPrefix = chapterFilePrefix(index)
        val bodyContent = rewriteChapterHtml(chapter.content, chapterPrefix, chapter.images)

        val customCssLink = if (includeCustomCss) {
            "\n    <link rel=\"stylesheet\" type=\"text/css\" href=\"$CUSTOM_CSS_PATH\"/>"
        } else {
            ""
        }
        val customJsTag = if (includeCustomJs) {
            "\n    <script type=\"text/javascript\" src=\"$CUSTOM_JS_PATH\"><!-- --></script>"
        } else {
            ""
        }
        val narrationStyle = narrationClass?.let {
            "\n        .${cssIdentifier(it)} { background-color: rgba(255, 213, 79, 0.35); }"
        }.orEmpty()

        val content = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="en">
<head>
    <meta charset="UTF-8"/>
    <title>${escapeXml(chapter.title)}</title>
    <style type="text/css">
        body { font-family: serif; line-height: 1.6; margin: 1em; }
        h1, h2, h3 { font-family: sans-serif; }
        p { margin: 0.5em 0; text-indent: 1em; }
        .chapter-title { text-align: center; margin-bottom: 2em; }
        img { max-width: 100%; height: auto; }$narrationStyle
    </style>$customCssLink$customJsTag
</head>
<body>
    <h1 class="chapter-title">${escapeXml(chapter.title)}</h1>
    <div class="chapter-content">
        $bodyContent
    </div>
</body>
</html>"""
        writeEntry(zip, "OEBPS/$chapterPrefix.xhtml", content)
    }

    /**
     * Rewrites [content] HTML for EPUB embedding:
     * - Replaces tsundoku-novel-image:// src attributes with relative EPUB image paths.
     * - Removes orphan tsundoku-novel-image:// img elements (image not in [images]).
     * - Strips <source> children from <picture>, keeping only the <img> fallback.
     * - Removes <picture> elements that have no usable <img> fallback.
     */
    private fun rewriteChapterHtml(content: String, chapterPrefix: String, images: List<EmbeddedImage>): String {
        val hasTsundokuPaths = content.contains("tsundoku-novel-image://")
        val hasPictures = content.contains("<picture")
        if (images.isEmpty() && !hasTsundokuPaths && !hasPictures) return content

        // Encode img.id the same way the read-time rewrite encoded the src attribute, or it won't match.
        val imageMap = images.associate { img ->
            novelImageUrl(img.id) to "images/${chapterImageFileName(chapterPrefix, img)}"
        }

        val doc = Jsoup.parseBodyFragment(content)

        // Process <picture> elements: strip <source> elements, unwrap to bare <img>
        doc.select("picture").forEach { picture ->
            val existingImg = picture.selectFirst("img")
            val img = existingImg ?: run {
                // Build an img from the first <source> that has a usable src/srcset
                val source = picture.selectFirst("source")
                val src = source?.attr("srcset")
                    ?.split(",")?.firstOrNull()?.trim()?.split(" ")?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: source?.attr("src")?.takeIf { it.isNotBlank() }
                if (src != null) {
                    val newImg = doc.createElement("img")
                    newImg.attr("src", src)
                    val altText = source?.attr("alt")?.ifBlank { picture.attr("alt") }
                    if (!altText.isNullOrBlank()) newImg.attr("alt", altText)
                    newImg
                } else {
                    null
                }
            }

            if (img != null) {
                val pictureId = picture.id()
                if (img.id().isEmpty() && pictureId.isNotEmpty()) img.attr("id", pictureId)
                picture.select("source").remove()
                // Overlay pars may target either id, so differing ones both survive.
                if (pictureId.isNotEmpty() && img.id() != pictureId) {
                    picture.replaceWith(doc.createElement("span").attr("id", pictureId).appendChild(img))
                } else {
                    picture.replaceWith(img)
                }
            } else {
                picture.remove()
            }
        }

        // Replace / remove tsundoku-novel-image:// src attributes
        doc.select("img[src]").forEach { imgEl ->
            val src = imgEl.attr("src")
            if (src.startsWith("tsundoku-novel-image://")) {
                val mapped = imageMap[src]
                if (mapped != null) {
                    imgEl.attr("src", mapped)
                } else {
                    imgEl.remove()
                }
            }
        }

        return doc.body().html()
    }

    private fun writeNavDocument(zip: ZipOutputStream, chapters: List<Chapter>) {
        val tocItems = chapters.mapIndexed { index, chapter ->
            val filename = "${chapterFilePrefix(index)}.xhtml"
            """            <li><a href="$filename">${escapeXml(chapter.title)}</a></li>"""
        }.joinToString("\n")

        val content = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="en">
<head>
    <meta charset="UTF-8"/>
    <title>Table of Contents</title>
</head>
<body>
    <nav epub:type="toc" id="toc">
        <h1>Table of Contents</h1>
        <ol>
$tocItems
        </ol>
    </nav>
</body>
</html>"""
        writeEntry(zip, "OEBPS/nav.xhtml", content)
    }

    private fun writeNcxDocument(
        zip: ZipOutputStream,
        metadata: Metadata,
        chapters: List<Chapter>,
        bookId: String,
    ) {
        val navPoints = chapters.mapIndexed { index, chapter ->
            val filename = "${chapterFilePrefix(index)}.xhtml"
            """        <navPoint id="navpoint-${index + 1}" playOrder="${index + 1}">
            <navLabel><text>${escapeXml(chapter.title)}</text></navLabel>
            <content src="$filename"/>
        </navPoint>"""
        }.joinToString("\n")

        val content = """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
    <head>
        <meta name="dtb:uid" content="urn:uuid:$bookId"/>
        <meta name="dtb:depth" content="1"/>
        <meta name="dtb:totalPageCount" content="0"/>
        <meta name="dtb:maxPageNumber" content="0"/>
    </head>
    <docTitle><text>${escapeXml(metadata.title)}</text></docTitle>
    <navMap>
$navPoints
    </navMap>
</ncx>"""
        writeEntry(zip, "OEBPS/toc.ncx", content)
    }

    private fun writePackageDocument(
        zip: ZipOutputStream,
        metadata: Metadata,
        chapters: List<Chapter>,
        hasCover: Boolean,
        bookId: String,
        coverFileName: String,
        coverMimeType: String,
        hasCustomCss: Boolean,
        hasCustomJs: Boolean,
        overlays: NarrationOutput,
    ) {
        val chapterProperties = if (hasCustomJs) " properties=\"scripted\"" else ""

        val manifestItems = buildString {
            appendLine(
                """        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
            )
            appendLine("""        <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""")
            if (hasCover) {
                appendLine(
                    """        <item id="cover-image" href="images/$coverFileName" media-type="$coverMimeType" properties="cover-image"/>""",
                )
            }
            if (hasCustomCss) {
                appendLine("""        <item id="tsundoku-style" href="$CUSTOM_CSS_PATH" media-type="text/css"/>""")
            }
            if (hasCustomJs) {
                appendLine(
                    """        <item id="tsundoku-script" href="$CUSTOM_JS_PATH" media-type="application/javascript"/>""",
                )
            }
            overlays.audioFiles.forEachIndexed { audioIdx, audio ->
                val href = "audio/${escapeXml(audio.name)}"
                appendLine("""        <item id="audio-$audioIdx" href="$href" media-type="${audio.mimeType}"/>""")
            }
            chapters.forEachIndexed { chIdx, chapter ->
                val prefix = chapterFilePrefix(chIdx)
                val overlayAttr = if (chIdx in overlays.chapterSmil) " media-overlay=\"smil-$prefix\"" else ""
                appendLine(
                    """        <item id="$prefix" href="$prefix.xhtml" media-type="application/xhtml+xml"$chapterProperties$overlayAttr/>""",
                )
                if (chIdx in overlays.chapterSmil) {
                    appendLine(
                        """        <item id="smil-$prefix" href="smil/$prefix.smil" media-type="application/smil+xml"/>""",
                    )
                }
                chapter.images.forEach { img ->
                    val epubFileName = chapterImageFileName(prefix, img)
                    val manifestId = "$prefix-img-${img.id.replace('.', '-').replace('_', '-')}"
                    appendLine(
                        """        <item id="$manifestId" href="images/$epubFileName" media-type="${img.mimeType}"/>""",
                    )
                }
            }
        }.trimEnd()

        val spineItems = chapters.mapIndexed { index, _ ->
            """        <itemref idref="${chapterFilePrefix(index)}"/>"""
        }.joinToString("\n")

        val genresMetadata = metadata.genres.joinToString("\n") { genre ->
            """        <dc:subject>${escapeXml(genre)}</dc:subject>"""
        }

        val epub2CoverMeta = if (hasCover) {
            """        <meta name="cover" content="cover-image"/>"""
        } else {
            ""
        }

        val content = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="BookId">
    <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
        <dc:identifier id="BookId">urn:uuid:$bookId</dc:identifier>
        <dc:title>${escapeXml(metadata.title)}</dc:title>
        <dc:language>${metadata.language}</dc:language>
${metadata.author?.let { """        <dc:creator>${escapeXml(it)}</dc:creator>""" } ?: ""}
${metadata.description?.let { """        <dc:description>${escapeXml(it)}</dc:description>""" } ?: ""}
${metadata.publisher?.let { """        <dc:publisher>${escapeXml(it)}</dc:publisher>""" } ?: ""}
$genresMetadata
$epub2CoverMeta
${overlays.metadata}
        <meta property="dcterms:modified">${java.time.Instant.now().toString().substringBefore('.') + "Z"}</meta>
    </metadata>
    <manifest>
$manifestItems
    </manifest>
    <spine toc="ncx">
$spineItems
    </spine>
</package>"""
        writeEntry(zip, "OEBPS/content.opf", content)
    }

    private fun cssIdentifier(value: String): String = buildString {
        value.forEachIndexed { index, char ->
            val plain = char in 'a'..'z' || char in 'A'..'Z' || char == '_' || char == '-' ||
                (char in '0'..'9' && index > 0 && !(index == 1 && value[0] == '-'))
            if (plain) append(char) else append('\\').append(char.code.toString(16)).append(' ')
        }
    }

    private class AudioOutput(val name: String, val mimeType: String)

    private class NarrationOutput(
        val chapterSmil: Map<Int, String>,
        val audioFiles: List<AudioOutput>,
        val metadata: String,
        val activeClass: String?,
    )

    /** Writes SMIL documents and audio files for chapters that carry [Chapter.narration]. */
    private fun writeNarration(zip: ZipOutputStream, chapters: List<Chapter>): NarrationOutput {
        val audioNames = LinkedHashMap<String, AudioOutput>()
        val audioSources = LinkedHashMap<String, File>()
        val chapterSmil = LinkedHashMap<Int, String>()
        val durations = LinkedHashMap<Int, Long?>()
        var activeClass: String? = null
        var playbackActiveClass: String? = null
        // Chapters split from one source document share its document-wide pars; only the first keeps them.
        val documentParOwners = HashMap<List<Any>, Int>()

        chapters.forEachIndexed { index, chapter ->
            val narration = chapter.narration ?: return@forEachIndexed
            val prefix = chapterFilePrefix(index)
            val ids = Jsoup.parseBodyFragment(rewriteChapterHtml(chapter.content, prefix, chapter.images))
                .getElementsByAttribute("id")
                .mapTo(hashSetOf()) { it.id() }
            val pars = narration.pars
                .filter { (it.fragmentId.isEmpty() || it.fragmentId in ids) && it.audioHref in narration.audio }
                .filter { narration.audio.getValue(it.audioHref).extension.lowercase() in EXPORT_AUDIO_EXTENSIONS }
                .filter { par -> narration.audioDurationsMs[par.audioHref]?.let { par.clipBeginMs < it } ?: true }
                .filter { par -> par.clipEndMs >= 0 || par.audioHref in narration.audioDurationsMs }
                .filter { par ->
                    par.fragmentId.isNotEmpty() ||
                        documentParOwners.getOrPut(
                            listOf(
                                par.textHref,
                                narration.audio.getValue(par.audioHref).absolutePath,
                                par.clipBeginMs,
                                par.clipEndMs,
                            ),
                        ) { index } == index
                }
            if (pars.isEmpty()) return@forEachIndexed
            val chapterDuration = pars.sumOf { par ->
                val fileEnd = narration.audioDurationsMs[par.audioHref]
                val end = when {
                    par.clipEndMs < 0 -> fileEnd ?: 0L
                    fileEnd != null -> minOf(par.clipEndMs, fileEnd)
                    else -> par.clipEndMs
                }
                (end - par.clipBeginMs).coerceAtLeast(0L)
            }

            val smilBody = StringBuilder()
            pars.forEachIndexed { parIdx, par ->
                val file = narration.audio.getValue(par.audioHref)
                val audio = audioNames.getOrPut(file.absolutePath) {
                    val extension = file.extension.lowercase()
                    audioSources[file.absolutePath] = file
                    AudioOutput("a${audioNames.size}.$extension", audioMimeType(extension))
                }
                val fileEnd = narration.audioDurationsMs[par.audioHref]
                val clipEndMs =
                    fileEnd?.takeIf { par.clipEndMs >= 0 }?.let { minOf(par.clipEndMs, it) } ?: par.clipEndMs
                val clipEnd = if (clipEndMs >= 0) " clipEnd=\"${formatClock(clipEndMs)}\"" else ""
                val type = if (par.skippable) " epub:type=\"note\"" else ""
                val fragment = if (par.fragmentId.isEmpty()) "" else "#${escapeXml(encodeFragment(par.fragmentId))}"
                smilBody.append(
                    """            <par id="par$parIdx"$type>
                <text src="../$prefix.xhtml$fragment"/>
                <audio src="../audio/${escapeXml(audio.name)}" clipBegin="${formatClock(par.clipBeginMs)}"$clipEnd/>
            </par>
""",
                )
            }
            val smil = """<?xml version="1.0" encoding="UTF-8"?>
<smil xmlns="http://www.w3.org/ns/SMIL" xmlns:epub="http://www.idpf.org/2007/ops" version="3.0">
    <body>
        <seq id="seq1" epub:textref="../$prefix.xhtml" epub:type="bodymatter chapter">
$smilBody        </seq>
    </body>
</smil>"""
            writeEntry(zip, "OEBPS/smil/$prefix.smil", smil)
            chapterSmil[index] = prefix
            durations[index] = chapterDuration
            activeClass = activeClass ?: narration.activeClass
            playbackActiveClass = playbackActiveClass ?: narration.playbackActiveClass
        }

        for ((path, file) in audioSources) {
            writeFileEntry(zip, "OEBPS/audio/${audioNames.getValue(path).name}", file)
        }

        val metadata = buildString {
            if (chapterSmil.isEmpty()) return@buildString
            activeClass?.let { appendLine("""        <meta property="media:active-class">${escapeXml(it)}</meta>""") }
            playbackActiveClass?.let {
                appendLine("""        <meta property="media:playback-active-class">${escapeXml(it)}</meta>""")
            }
            chapterSmil.forEach { (index, prefix) ->
                durations[index]?.let {
                    appendLine(
                        """        <meta property="media:duration" refines="#smil-$prefix">${formatClock(it)}</meta>""",
                    )
                }
            }
            if (durations.values.all { it != null }) {
                val total = durations.values.sumOf { it ?: 0L }
                appendLine("""        <meta property="media:duration">${formatClock(total)}</meta>""")
            }
        }.trimEnd()

        return NarrationOutput(chapterSmil, audioNames.values.toList(), metadata, activeClass)
    }

    /** Audio is already compressed, so it is deflated at level 0. */
    private fun writeFileEntry(zip: ZipOutputStream, path: String, file: File) {
        zip.setLevel(0)
        try {
            zip.putNextEntry(ZipEntry(path).apply { method = ZipEntry.DEFLATED })
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        } finally {
            zip.setLevel(deflateLevel)
        }
    }

    private fun writeEntry(zip: ZipOutputStream, path: String, content: String) {
        writeEntry(zip, path, content.toByteArray(Charsets.UTF_8))
    }

    private fun writeEntry(zip: ZipOutputStream, path: String, content: ByteArray) {
        val entry = ZipEntry(path).apply {
            method = ZipEntry.DEFLATED
        }
        zip.putNextEntry(entry)
        zip.write(content)
        zip.closeEntry()
    }

    private fun encodeFragment(fragment: String): String = buildString {
        for (byte in fragment.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in FRAGMENT_SAFE)) {
                append(c.toChar())
            } else {
                append('%').append("%02X".format(c))
            }
        }
    }

    private fun escapeXml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private fun chapterFilePrefix(index: Int) = "chapter${index.toString().padStart(4, '0')}"

    private fun chapterImageFileName(chapterPrefix: String, img: EmbeddedImage): String {
        val baseName = img.id.substringBeforeLast(".", img.id)
        return "${chapterPrefix}_$baseName.${img.extension}"
    }

    companion object {
        /**
         * Detects image MIME type and extension from magic bytes.
         * Returns Pair(mimeType, extension).
         */
        fun detectImageType(bytes: ByteArray): Pair<String, String> {
            if (bytes.size < 4) return "image/jpeg" to "jpg"
            return when {
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() ->
                    "image/jpeg" to "jpg"
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                    bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() ->
                    "image/png" to "png"
                bytes.size >= 12 &&
                    bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                    bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() &&
                    bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() &&
                    bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte() ->
                    "image/webp" to "webp"
                bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() ->
                    "image/gif" to "gif"
                else -> "image/jpeg" to "jpg"
            }
        }

        fun formatClock(ms: Long): String {
            val hours = ms / 3_600_000
            val minutes = ms / 60_000 % 60
            val seconds = ms / 1000 % 60
            return String.format(Locale.ROOT, "%d:%02d:%02d.%03d", hours, minutes, seconds, ms % 1000)
        }

        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "mp4", "aac", "ogg", "oga", "opus", "wav")
        val EXPORT_AUDIO_EXTENSIONS = setOf("mp3", "m4a", "mp4", "opus")
        private const val FRAGMENT_SAFE = "-._~!$&'()*+,;=:@/?"

        private fun audioMimeType(extension: String): String = when (extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            // The codecs parameter lets a later import tell opus from vorbis.
            "opus" -> "audio/ogg; codecs=opus"
            "ogg", "oga" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }

        const val CUSTOM_CSS_PATH = "styles/tsundoku-style.css"
        const val CUSTOM_JS_PATH = "scripts/tsundoku-script.js"
    }
}
