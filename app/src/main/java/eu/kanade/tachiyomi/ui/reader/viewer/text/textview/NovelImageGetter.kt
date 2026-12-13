package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.Html
import android.text.SpannableStringBuilder
import android.util.Base64
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import androidx.core.text.PrecomputedTextCompat
import androidx.core.widget.TextViewCompat
import coil3.asDrawable
import coil3.imageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import eu.kanade.tachiyomi.jsplugin.source.JsSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewRemoteImageClient
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import logcat.logcat
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.novel.TDMR
import coil3.size.Dimension as CoilDimension
import coil3.size.Size as CoilSize

internal class DrawableWrapper : Drawable() {
    var innerDrawable: Drawable? = null

    override fun draw(canvas: Canvas) {
        innerDrawable?.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        innerDrawable?.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        innerDrawable?.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSPARENT", "android.graphics.PixelFormat"))
    override fun getOpacity(): Int = PixelFormat.TRANSPARENT
}

internal class CoilImageGetter(
    private val activity: ReaderActivity,
    private val scope: CoroutineScope,
    contentWidthPx: Int,
    private val resolveView: (Drawable) -> TextView?,
    // Page url relative image paths resolve against, as a browser would.
    private val baseUrl: String? = null,
    // Web address of each saved image, from the downloader.
    private val originals: Map<String, String> = emptyMap(),
) : Html.ImageGetter {

    private val failReasons = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val capturedContentWidth: Int =
        contentWidthPx.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels

    private val recomputeJobs = mutableMapOf<TextView, Job>()

    // Chunk views that received an image; recomputed in one batch once all loads finish.
    private val dirtyViews = java.util.concurrent.ConcurrentHashMap.newKeySet<TextView>()

    private data class PendingLoad(val source: String, val wrapper: DrawableWrapper)
    private val pendingLoads = mutableListOf<PendingLoad>()

    private val outstandingLoads = java.util.concurrent.atomic.AtomicInteger(0)

    // Sources that can't be loaded at all (relative with no page url); shown as failed once the text is set.
    private val pendingFailures = mutableListOf<PendingLoad>()

    private fun resolveRelative(source: String): String? {
        if (SCHEME_REGEX.containsMatchIn(source)) return null
        val base = baseUrl?.toHttpUrlOrNull() ?: return null
        return base.resolve(source.trim())?.toString()
    }

    override fun getDrawable(source: String?): Drawable {
        val wrapper = DrawableWrapper()

        val placeholderHeight = (200 * activity.resources.displayMetrics.density).toInt()
        val placeholder = android.graphics.Color.LTGRAY.toDrawable()
        placeholder.setBounds(0, 0, capturedContentWidth, placeholderHeight)
        wrapper.innerDrawable = placeholder
        wrapper.setBounds(0, 0, capturedContentWidth, placeholderHeight)

        if (source.isNullOrBlank()) return wrapper

        if (source.startsWith("data:")) {
            decodeBase64InlineImage(source, wrapper)
            return wrapper
        }

        if (source.startsWith("tsundoku-novel-image://") ||
            source.startsWith("http://") || source.startsWith("https://") ||
            source.startsWith("//")
        ) {
            pendingLoads.add(PendingLoad(source, wrapper))
        } else {
            val resolved = resolveRelative(source)
            if (resolved != null) {
                pendingLoads.add(PendingLoad(resolved, wrapper))
            } else {
                logcat(LogPriority.DEBUG) { "Skipping non-URL image source: $source" }
                pendingFailures.add(PendingLoad(source, wrapper))
            }
        }
        return wrapper
    }

    // must run on Main
    fun startLoading() {
        val loader = activity.viewModel.state.value.viewerChapters?.currChapter?.pageLoader
        outstandingLoads.set(pendingLoads.size)
        for ((source, wrapper) in pendingLoads) load(source, wrapper, loader)
        pendingLoads.clear()
        for ((source, wrapper) in pendingFailures) showFailed(source, wrapper)
        pendingFailures.clear()
    }

    private fun load(source: String, wrapper: DrawableWrapper, loader: PageLoader?) {
        when {
            source.startsWith("tsundoku-novel-image://") -> loadFromPageLoader(source, wrapper, loader)
            source.startsWith("http://") || source.startsWith("https://") -> loadFromNetwork(source, wrapper)
            source.startsWith("//") -> loadFromNetwork("https:$source", wrapper)
            else -> {
                showFailed(source, wrapper)
                onLoadFinished()
            }
        }
    }

    // A failed image becomes a box with the link; tapping it offers Retry and Copy link.
    private fun showFailed(source: String, wrapper: DrawableWrapper, reason: String? = null) {
        if (reason.isNullOrBlank()) failReasons.remove(source) else failReasons[source] = reason
        val view = resolveView(wrapper)
        val height = (FAILED_HEIGHT_DP * activity.resources.displayMetrics.density).toInt()
        val drawable = ImageErrorDrawable(
            title = listOfNotNull(
                activity.stringResource(TDMR.strings.novel_image_failed),
                reason?.takeIf { it.isNotBlank() },
            ).joinToString(" · "),
            detail = linkFor(source),
            color = view?.currentTextColor ?: android.graphics.Color.GRAY,
            density = activity.resources.displayMetrics.density,
            textSizePx = view?.textSize ?: (16 * activity.resources.displayMetrics.density),
        )
        // The width captured before layout can be the screen's; the box must fit the text column.
        val width = view?.let { it.width - it.paddingLeft - it.paddingRight }?.takeIf { it > 0 }
            ?: capturedContentWidth
        drawable.setBounds(0, 0, width, height)
        wrapper.innerDrawable = drawable
        wrapper.setBounds(0, 0, width, height)
        view ?: return
        val text = view.text as? android.text.Spannable
        val span = text?.getSpans(0, text.length, android.text.style.ImageSpan::class.java)
            ?.firstOrNull { it.drawable === wrapper }
        if (text != null && span != null) {
            text.getSpans(text.getSpanStart(span), text.getSpanEnd(span), FailedImageSpan::class.java)
                .forEach { text.removeSpan(it) }
            text.setSpan(
                FailedImageSpan(source) { showOptions(source, wrapper) },
                text.getSpanStart(span),
                text.getSpanEnd(span),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        view.invalidate()
        dirtyViews.add(view)
        scheduleRecompute(view)
    }

    private fun linkFor(source: String): String = originals[source] ?: displaySource(source)

    private fun displaySource(source: String): String =
        if (source.startsWith("tsundoku-novel-image://")) {
            android.net.Uri.decode(source.removePrefix("tsundoku-novel-image://"))
        } else {
            source
        }

    private fun showOptions(source: String, wrapper: DrawableWrapper) {
        val link = linkFor(source)
        android.app.AlertDialog.Builder(activity)
            .setTitle(activity.stringResource(TDMR.strings.novel_image_failed))
            .setMessage(listOfNotNull(failReasons[source], link).joinToString("\n\n"))
            .setPositiveButton(activity.stringResource(TDMR.strings.novel_error_retry)) { _, _ ->
                retry(source, wrapper)
            }
            .setNeutralButton(activity.stringResource(TDMR.strings.novel_image_copy_link)) { _, _ ->
                val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("image", link))
                activity.toast(activity.stringResource(TDMR.strings.novel_image_link_copied))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun retry(source: String, wrapper: DrawableWrapper) {
        resolveView(wrapper)?.let { view ->
            (view.text as? android.text.Spannable)?.let { text ->
                // Only this image's: another one with the same link keeps its own box.
                text.getSpans(0, text.length, android.text.style.ImageSpan::class.java)
                    .firstOrNull { it.drawable === wrapper }
                    ?.let { text.getSpans(text.getSpanStart(it), text.getSpanEnd(it), FailedImageSpan::class.java) }
                    ?.forEach { text.removeSpan(it) }
            }
        }
        // Keeps the box's size, so it doesn't cover the text below while loading.
        val placeholder = android.graphics.Color.LTGRAY.toDrawable()
        placeholder.bounds = wrapper.bounds
        wrapper.innerDrawable = placeholder
        resolveView(wrapper)?.invalidate()
        outstandingLoads.incrementAndGet()
        // A saved image that can't be read is fetched again from the web.
        val target = originals[source]?.takeIf { source.startsWith("tsundoku-novel-image://") } ?: source
        load(target, wrapper, activity.viewModel.state.value.viewerChapters?.currChapter?.pageLoader)
    }

    private fun decodeBase64InlineImage(source: String, wrapper: DrawableWrapper) {
        try {
            val commaIndex = source.indexOf(',')
            if (commaIndex <= 0) return
            val base64Data = source.substring(commaIndex + 1)
            val bytes = Base64.decode(base64Data, Base64.DEFAULT)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
            val drawable = bitmap.toDrawable(activity.resources)
            fitToWidth(drawable, wrapper)
        } catch (e: Exception) {
            logcat(LogPriority.DEBUG) { "Failed to decode base64 image: ${e.message}" }
        }
    }

    private fun loadFromPageLoader(source: String, wrapper: DrawableWrapper, loader: PageLoader?) {
        scope.launch(Dispatchers.IO) {
            try {
                val imagePath = android.net.Uri.decode(source.removePrefix("tsundoku-novel-image://"))
                val stream = loader?.getPageDataStream(imagePath)
                if (stream == null) {
                    val reason = activity.stringResource(TDMR.strings.novel_image_missing_file)
                    withContext(Dispatchers.Main) { showFailed(source, wrapper, reason) }
                    return@launch
                }
                val bytes = stream.use { it.readBytes() }
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSizeForWidth(boundsOpts.outWidth)
                }
                // SVG and other formats BitmapFactory can't decode go through Coil, which can.
                val drawable = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                    ?.toDrawable(activity.resources)
                    ?: decodeWithCoil(bytes)
                withContext(Dispatchers.Main) {
                    if (drawable != null) {
                        fitToWidthAndInvalidate(drawable, wrapper)
                    } else {
                        showFailed(source, wrapper, activity.stringResource(TDMR.strings.novel_image_unreadable))
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.DEBUG) { "Failed to load custom novel image: ${e.message}" }
                val reason = NovelWebViewRemoteImageClient.failureReason(e)
                withContext(Dispatchers.Main) { showFailed(source, wrapper, reason) }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { onLoadFinished() }
            }
        }
    }

    private val refererUrl: String? by lazy {
        when (val source = activity.viewModel.source) {
            is JsSource -> source.baseUrl.takeIf { it.isNotBlank() }?.let { "$it/" }
            is HttpSource -> "${source.baseUrl.trimEnd('/')}/"
            else -> null
        }
    }

    private fun sourceHeadersFor(imageUrl: String): okhttp3.Headers? {
        val source = activity.viewModel.source as? HttpSource ?: return null
        val host = imageUrl.toHttpUrlOrNull()?.host ?: return null
        val sourceHost = source.baseUrl.toHttpUrlOrNull()?.host
        return source.headers.takeIf {
            NovelWebViewRemoteImageClient.isSourceHost(host, sourceHost)
        }
    }

    private fun loadFromNetwork(imageUrl: String, wrapper: DrawableWrapper) {
        scope.launch {
            try {
                val headers = NetworkHeaders.Builder().apply {
                    // The source's own headers (user agent, keys) go only to its own site, as in the WebView.
                    sourceHeadersFor(imageUrl)?.forEach { (name, value) -> set(name, value) }
                    set("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                    refererUrl?.let { set("Referer", it) }
                }.build()
                val request = ImageRequest.Builder(activity)
                    .data(imageUrl)
                    .httpHeaders(headers)
                    .size(CoilSize(CoilDimension.Pixels(capturedContentWidth), CoilDimension.Undefined))
                    .build()
                val result = activity.imageLoader.execute(request)
                val drawable = result.image?.asDrawable(activity.resources)
                if (drawable == null) {
                    val reason = (result as? coil3.request.ErrorResult)?.throwable
                        ?.let(NovelWebViewRemoteImageClient::failureReason)
                    logcat(LogPriority.DEBUG) { "Failed to load image in novel reader: $imageUrl - $reason" }
                    showFailed(imageUrl, wrapper, reason)
                    return@launch
                }
                fitToWidthAndInvalidate(drawable, wrapper)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.DEBUG) { "Failed to load image in novel reader: $imageUrl - ${e.message}" }
                showFailed(imageUrl, wrapper, NovelWebViewRemoteImageClient.failureReason(e))
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { onLoadFinished() }
            }
        }
    }

    private fun onLoadFinished() {
        if (outstandingLoads.decrementAndGet() <= 0) {
            val views = dirtyViews.toList()
            dirtyViews.clear()
            views.forEach { scheduleRecompute(it) }
        }
    }

    private fun fitToWidth(drawable: Drawable, wrapper: DrawableWrapper) {
        val imgWidth = drawable.intrinsicWidth
        val imgHeight = drawable.intrinsicHeight
        if (imgWidth <= 0 || imgHeight <= 0) return
        val width = capturedContentWidth.coerceAtLeast(1)
        val ratio = width.toFloat() / imgWidth.toFloat()
        val height = (imgHeight * ratio).toInt().coerceAtLeast(1)
        drawable.setBounds(0, 0, width, height)
        wrapper.innerDrawable = drawable
        wrapper.setBounds(0, 0, width, height)
    }

    private fun fitToWidthAndInvalidate(drawable: Drawable, wrapper: DrawableWrapper) {
        fitToWidth(drawable, wrapper)
        val textView = resolveView(wrapper) ?: return
        textView.invalidate()
        // Recompute is batched in onLoadFinished once outstanding loads reach zero.
        dirtyViews.add(textView)
    }

    private fun scheduleRecompute(textView: TextView) {
        recomputeJobs.remove(textView)?.cancel()
        val job = scope.launch(Dispatchers.Main) {
            delay(RECOMPUTE_DEBOUNCE_MS)
            if (!textView.isAttachedToWindow) return@launch
            val snapshot = textView.text ?: return@launch
            val params = TextViewCompat.getTextMetricsParams(textView)
            val precomputed = withContext(Dispatchers.Default) {
                PrecomputedTextCompat.create(SpannableStringBuilder(snapshot), params)
            }
            if (!textView.isAttachedToWindow) return@launch
            TextViewCompat.setPrecomputedText(textView, precomputed)
            textView.clearCursor()
        }
        recomputeJobs[textView] = job
        job.invokeOnCompletion { recomputeJobs.remove(textView, job) }
    }

    private fun sampleSizeForWidth(srcWidth: Int): Int {
        if (srcWidth <= 0 || capturedContentWidth <= 0) return 1
        var s = 1
        while (srcWidth / (s * 2) >= capturedContentWidth) s *= 2
        return s
    }

    private suspend fun decodeWithCoil(bytes: ByteArray): Drawable? {
        val request = ImageRequest.Builder(activity)
            .data(bytes)
            .size(CoilSize(CoilDimension.Pixels(capturedContentWidth), CoilDimension.Undefined))
            .build()
        return activity.imageLoader.execute(request).image?.asDrawable(activity.resources)
    }

    companion object {
        private const val FAILED_HEIGHT_DP = 120
        private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
        private const val RECOMPUTE_DEBOUNCE_MS = 50L
    }
}

/** Setting selectable text puts a cursor at its start, and a focused view then scrolls there. */
internal fun TextView.clearCursor() {
    (text as? android.text.Spannable)?.let(android.text.Selection::removeSelection)
}

/** Marks a failed image in the text, so a tap on it opens its Retry / Copy link options. */
internal class FailedImageSpan(
    val source: String,
    private val onTap: () -> Unit,
) : android.text.style.ClickableSpan() {
    override fun onClick(widget: android.view.View) = onTap()

    override fun updateDrawState(ds: android.text.TextPaint) {}
}

/** Same footprint as the image it stands in for: a dashed box with the message and the link. */
internal class ImageErrorDrawable(
    private val title: String,
    private val detail: String,
    color: Int,
    private val density: Float,
    textSizePx: Float,
) : Drawable() {
    private val border = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = density
        this.color = color
        alpha = 140
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * density, 4 * density), 0f)
    }
    private val fill = android.graphics.Paint().apply {
        this.color = android.graphics.Color.GRAY
        alpha = 38
    }
    private val titlePaint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = textSizePx
        isFakeBoldText = true
        textAlign = android.graphics.Paint.Align.CENTER
    }
    private val detailPaint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        alpha = 170
        textSize = textSizePx * 0.8f
        textAlign = android.graphics.Paint.Align.CENTER
    }

    // Follows the reader's text color, which can change after the box is made.
    fun setTextColor(color: Int) {
        if (titlePaint.color == color) return
        titlePaint.color = color
        detailPaint.color = color
        detailPaint.alpha = 170
        border.color = color
        border.alpha = 140
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val inset = density
        val rect = android.graphics.RectF(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        canvas.drawRoundRect(rect, 8 * density, 8 * density, fill)
        canvas.drawRoundRect(rect, 8 * density, 8 * density, border)
        val maxWidth = rect.width() - 24 * density
        val cx = rect.centerX()
        val truncate = android.text.TextUtils.TruncateAt.MIDDLE
        val line = android.text.TextUtils.ellipsize(detail, detailPaint, maxWidth, truncate)
        val heading = android.text.TextUtils.ellipsize(
            title,
            titlePaint,
            maxWidth,
            android.text.TextUtils.TruncateAt.END,
        )
        val gap = 6 * density
        canvas.drawText(heading, 0, heading.length, cx, rect.centerY() - gap, titlePaint)
        canvas.drawText(line, 0, line.length, cx, rect.centerY() + gap + detailPaint.textSize, detailPaint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT", "android.graphics.PixelFormat"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
