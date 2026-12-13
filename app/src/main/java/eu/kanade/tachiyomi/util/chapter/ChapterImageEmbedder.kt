package eu.kanade.tachiyomi.util.chapter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import coil3.imageLoader
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewRemoteImageClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.archive.HtmlAssetRewriter
import mihon.core.archive.novelImageUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.download.service.NovelDownloadPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.net.URL

/**
 * Utility class for extracting image URLs from HTML and embedding them as base64.
 */
@Inject
class ChapterImageEmbedder(
    private val networkHelper: NetworkHelper,
    private val novelDownloadPreferences: NovelDownloadPreferences,
) {
    private val client: OkHttpClient get() = networkHelper.client

    /**
     * Process HTML content and embed images as base64 if enabled.
     *
     * @param html The HTML content to process
     * @param baseUrl The base URL of the chapter for resolving relative URLs
     * @return Processed HTML with embedded images
     */
    suspend fun processHtml(
        html: String,
        baseUrl: String?,
        tmpDir: com.hippo.unifile.UniFile? = null,
        source: eu.kanade.tachiyomi.source.Source? = null,
    ): String = withContext(Dispatchers.IO) {
        if (!novelDownloadPreferences.downloadChapterImages().get()) {
            return@withContext html
        }
        val sourceBaseUrl = (source as? eu.kanade.tachiyomi.source.online.HttpSource)?.baseUrl
            ?: (source as? eu.kanade.tachiyomi.jsplugin.source.JsSource)?.baseUrl
        // Chapter urls are usually stored relative to the site, so they're made absolute against it first.
        val pageUrl = absoluteBase(baseUrl, sourceBaseUrl)

        val imageUrls = HtmlAssetRewriter.extractImageUrls(html).filterNot(::isAlreadyLocal)

        logcat { "ChapterImageEmbedder: Found ${imageUrls.size} images to process" }

        var imageCounter = 0
        val replacements = mutableMapOf<String, String>()
        val originals = mutableMapOf<String, String>()
        for (imageUrl in imageUrls) {
            try {
                val absoluteUrl = resolveUrl(unescapeUrl(imageUrl.trim()), pageUrl)
                if (!absoluteUrl.startsWith("http://") && !absoluteUrl.startsWith("https://")) {
                    logcat(LogPriority.WARN) { "ChapterImageEmbedder: Can't resolve image $imageUrl against $pageUrl" }
                    continue
                }
                // A failed image keeps its absolute address, so the reader can still fetch it online.
                replacements[imageUrl] = escapeUrlLike(imageUrl, absoluteUrl)
                val imageResponse = downloadAndEncodeImage(absoluteUrl, pageUrl, source, sourceBaseUrl)

                if (imageResponse != null) {
                    val (imageBytes, mimeType) = imageResponse
                    val finalUrl = if (tmpDir != null) {
                        // Save image to chapter's zip as a local file
                        val extension = when (mimeType) {
                            "image/png" -> "png"
                            "image/gif" -> "gif"
                            "image/webp" -> "webp"
                            "image/svg+xml" -> "svg"
                            "image/avif" -> "avif"
                            else -> "jpg"
                        }
                        var filename: String
                        do {
                            filename = "image_${imageCounter++}.$extension"
                        } while (tmpDir.findFile(filename) != null)

                        tmpDir.createFile(filename)?.openOutputStream()?.use { it.write(imageBytes) }
                        novelImageUrl(filename)
                    } else {
                        // Fallback to base64 if not actively zipping
                        val base64 = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
                        "data:$mimeType;base64,$base64"
                    }

                    replacements[imageUrl] = finalUrl
                    originals[imageUrl] = absoluteUrl
                    logcat { "ChapterImageEmbedder: Embedded image $imageUrl" }
                }
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "ChapterImageEmbedder: Failed to process image $imageUrl" }
            }
        }

        // Attribute-aware rewrite; a plain string replace would corrupt shared-prefix srcset candidates.
        HtmlAssetRewriter.rewriteImageUrls(html, originalOf = originals::get, toScheme = replacements::get)
    }

    // Urls are read out of raw HTML, where an attribute's & is usually written &amp;.
    internal fun unescapeUrl(url: String): String = org.jsoup.parser.Parser.unescapeEntities(url, true)

    internal fun escapeUrlLike(rawUrl: String, url: String): String {
        // Quotes and brackets that were entities would end the attribute.
        val safe = url.replace("\"", "%22").replace("'", "%27").replace("<", "%3C").replace(">", "%3E")
        return if (rawUrl.contains("&amp;")) safe.replace("&", "&amp;") else safe
    }

    /** [baseUrl] made absolute against the source's site when it's a relative chapter path. */
    internal fun absoluteBase(baseUrl: String?, sourceBaseUrl: String?): String? {
        val base = baseUrl?.trim().orEmpty()
        if (base.startsWith("http://") || base.startsWith("https://")) return base
        val root = sourceBaseUrl?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: return base.ifEmpty { null }
        val rootUrl = "${root.trimEnd('/')}/".toHttpUrlOrNull() ?: return root
        if (base.isEmpty()) return rootUrl.toString()
        return rootUrl.resolve(base)?.toString() ?: rootUrl.toString()
    }

    // Source images use its client (cookies, headers); every image gets the page as Referer for hotlink checks.
    private fun requestFor(
        url: String,
        pageUrl: String?,
        source: eu.kanade.tachiyomi.source.Source?,
        sourceBaseUrl: String?,
    ): Pair<OkHttpClient, Request> {
        val httpSource = source as? eu.kanade.tachiyomi.source.online.HttpSource
        val host = url.toHttpUrlOrNull()?.host
        val sourceHost = sourceBaseUrl?.toHttpUrlOrNull()?.host
        val onSourceSite = host != null && httpSource != null &&
            NovelWebViewRemoteImageClient.isSourceHost(host, sourceHost)
        val builder = Request.Builder().url(url)
        if (onSourceSite) {
            builder.headers(httpSource.headers)
        } else {
            builder.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
        }
        builder.header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
        pageUrl?.takeIf { it.startsWith("http") }?.let { builder.header("Referer", it) }
        val imageClient = if (onSourceSite) {
            httpSource.client.newBuilder()
                .addNetworkInterceptor(NovelWebViewRemoteImageClient.CrossSiteRedirectInterceptor)
                .build()
        } else {
            client
        }
        return imageClient to builder.build()
    }

    private fun isAlreadyLocal(url: String): Boolean =
        url.startsWith("tsundoku-novel-image://") || url.startsWith("file://") || url.startsWith("data:")

    /**
     * Resolve a potentially relative URL against a base URL.
     */
    internal fun resolveUrl(url: String, baseUrl: String?): String {
        return when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") && baseUrl != null -> {
                try {
                    val base = URL(baseUrl)
                    "${base.protocol}://${base.host}$url"
                } catch (e: Exception) {
                    url
                }
            }
            baseUrl != null -> {
                try {
                    URL(URL(baseUrl), url).toString()
                } catch (e: Exception) {
                    url
                }
            }
            else -> url
        }
    }

    /**
     * Download an image and encode it as base64 data URI.
     */
    private suspend fun downloadAndEncodeImage(
        url: String,
        pageUrl: String? = null,
        source: eu.kanade.tachiyomi.source.Source? = null,
        sourceBaseUrl: String? = null,
    ): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        try {
            var imageBytes: ByteArray? = null
            var mimeType = "image/jpeg"

            try {
                val context = Injekt.get<android.app.Application>() as android.content.Context
                val diskCache = context.imageLoader.diskCache
                val snapshot = diskCache?.openSnapshot(url)
                if (snapshot != null) {
                    snapshot.use { snap ->
                        val bytes = okio.FileSystem.SYSTEM.read(snap.data) { readByteArray() }
                        // The cache also keeps error pages, so only bytes known to be an image are used.
                        imageTypeOf(bytes)?.let {
                            imageBytes = bytes
                            mimeType = it
                            logcat { "ChapterImageEmbedder: Loaded image from Coil cache: $url" }
                        }
                    }
                }
            } catch (e: Exception) {
                logcat(LogPriority.DEBUG) {
                    "ChapterImageEmbedder: Not found in Coil cache or error reading, fetching from network..."
                }
            }

            if (imageBytes == null) {
                val (imageClient, request) = requestFor(url, pageUrl, source, sourceBaseUrl)

                // One retry for a dropped connection or a server error; client errors (403, 404) are final.
                var response = runCatching { imageClient.newCall(request).execute() }
                    .getOrElse {
                        kotlinx.coroutines.delay(RETRY_DELAY_MS)
                        imageClient.newCall(request).execute()
                    }
                if (response.code >= 500) {
                    response.close()
                    kotlinx.coroutines.delay(RETRY_DELAY_MS)
                    response = imageClient.newCall(request).execute()
                }
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        logcat(LogPriority.WARN) { "ChapterImageEmbedder: Failed to download $url - ${resp.code}" }
                        return@withContext null
                    }

                    val bytes = resp.body.bytes()
                    if (isHtmlPage(bytes)) {
                        logcat(LogPriority.WARN) { "ChapterImageEmbedder: Got a web page instead of an image: $url" }
                        return@withContext null
                    }

                    val contentType = resp.header("Content-Type") ?: "image/jpeg"
                    mimeType = imageTypeOf(bytes) ?: when {
                        contentType.contains("png") -> "image/png"
                        contentType.contains("gif") -> "image/gif"
                        contentType.contains("webp") -> "image/webp"
                        contentType.contains("svg") -> "image/svg+xml"
                        contentType.contains("avif") -> "image/avif"
                        else -> "image/jpeg"
                    }

                    imageBytes = bytes
                }
            }

            val validImageBytes = imageBytes ?: return@withContext null

            // Check if compression is needed
            val maxSizeKb = novelDownloadPreferences.maxImageSizeKb().get()
            val compressionQuality = novelDownloadPreferences.imageCompressionQuality().get()

            val finalBytes = if (maxSizeKb > 0 && validImageBytes.size > maxSizeKb * 1024 &&
                mimeType != "image/svg+xml"
            ) {
                compressImage(validImageBytes, compressionQuality, maxSizeKb)
            } else {
                validImageBytes
            }

            val finalMimeType = if (finalBytes !== validImageBytes) "image/jpeg" else mimeType

            Pair(finalBytes, finalMimeType)
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "ChapterImageEmbedder: Error downloading image $url" }
            null
        }
    }

    /** The image type [bytes] start with, or null when they aren't a known image. */
    internal fun imageTypeOf(bytes: ByteArray): String? {
        fun ascii(from: Int, to: Int) =
            if (bytes.size >= to) String(bytes, from, to - from, Charsets.ISO_8859_1) else ""
        return when {
            ascii(1, 4) == "PNG" -> "image/png"
            ascii(0, 4) == "GIF8" -> "image/gif"
            ascii(0, 3) == "\u00FF\u00D8\u00FF" -> "image/jpeg"
            ascii(0, 4) == "RIFF" && ascii(8, 12) == "WEBP" -> "image/webp"
            ascii(4, 8) == "ftyp" && ascii(8, 12) in AVIF_BRANDS -> "image/avif"
            !isHtmlPage(bytes) && textStart(bytes).let { it.startsWith("<") && "<svg" in it } -> "image/svg+xml"
            else -> null
        }
    }

    internal fun isHtmlPage(bytes: ByteArray): Boolean =
        textStart(bytes).let { it.startsWith("<!doctype html") || it.startsWith("<html") }

    private fun textStart(bytes: ByteArray): String =
        String(bytes, 0, minOf(bytes.size, TEXT_START_BYTES), Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .lowercase()

    /**
     * Compress an image to fit within the size limit.
     */
    private fun compressImage(imageBytes: ByteArray, quality: Int, maxSizeKb: Int): ByteArray {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                ?: return imageBytes

            var currentQuality = quality
            var outputBytes: ByteArray

            do {
                val outputStream = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, currentQuality, outputStream)
                outputBytes = outputStream.toByteArray()
                currentQuality -= 10
            } while (outputBytes.size > maxSizeKb * 1024 && currentQuality > 10)

            bitmap.recycle()
            outputBytes
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "ChapterImageEmbedder: Error compressing image" }
            imageBytes
        }
    }

    private companion object {
        const val RETRY_DELAY_MS = 1_000L
        const val TEXT_START_BYTES = 1024
        val AVIF_BRANDS = setOf("avif", "avis")
    }
}
