package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan

internal class ParagraphSpacingSpan(private val spacingPx: Int) : LineHeightSpan {
    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: Paint.FontMetricsInt,
    ) {
        if (end > 0 && end <= text.length && text[end - 1] == '\n') {
            fm.descent += spacingPx
            fm.bottom += spacingPx
        }
    }
}

// Line spacing multiplies each line's height, so an image line gained blank space in proportion to the
// image (a tall image left screens of black). The line is shrunk so it's the image's height after spacing.
internal class ImageLineSpan(
    drawable: Drawable,
    source: String?,
    private val lineSpacing: () -> Float,
) : ImageSpan(drawable, source.orEmpty(), ALIGN_BOTTOM), LineHeightSpan {

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: Paint.FontMetricsInt,
    ) {
        val at = (text as? Spanned)?.getSpanStart(this) ?: return
        if (at !in start until end) return
        // No spacing is added below a layout's last line.
        if (end == text.length && text[end - 1] != '\n') return
        val lineSpacing = lineSpacing()
        val height = drawable.bounds.height()
        // Only when the image sets the line's height; a small inline image keeps the text's spacing.
        if (lineSpacing <= 1f || height <= 0 || -fm.ascent > height) return
        fm.ascent = -height
        fm.top = -height
        fm.descent = kotlin.math.ceil(height / lineSpacing).toInt() - height
        fm.bottom = fm.descent
    }

    // From the line top: the bottom moves with the spacing added below the line.
    override fun draw(
        canvas: Canvas,
        text: CharSequence?,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        ((drawable as? DrawableWrapper)?.innerDrawable as? ImageErrorDrawable)?.setTextColor(paint.color)
        canvas.save()
        canvas.translate(x, top.toFloat())
        drawable.draw(canvas)
        canvas.restore()
    }
}

internal class ParagraphIndentSpan(private val indentPx: Int) : LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean): Int = if (first) indentPx else 0

    override fun drawLeadingMargin(
        c: Canvas,
        p: Paint,
        x: Int,
        dir: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence,
        start: Int,
        end: Int,
        first: Boolean,
        layout: Layout,
    ) {
    }
}

internal class RoundedOutlineSpan(
    private val color: Int,
    private val strokeWidthPx: Float = 3f,
    private val cornerRadiusPx: Float = 10f,
) : LineBackgroundSpan {

    private val path = android.graphics.Path()
    private val radii = FloatArray(8)

    override fun drawBackground(
        c: Canvas,
        p: Paint,
        left: Int,
        right: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence,
        start: Int,
        end: Int,
        lineNumber: Int,
    ) {
        val spanned = text as? Spanned
        val spanStart = spanned?.getSpanStart(this) ?: start
        val spanEnd = spanned?.getSpanEnd(this) ?: end
        val lineStart = maxOf(start, spanStart)
        val lineEnd = minOf(end, spanEnd)
        if (lineEnd <= lineStart) return

        val isFirstLine = spanStart in start until end
        val isLastLine = spanEnd in start..end
        val topR = if (isFirstLine) cornerRadiusPx else 0f
        val botR = if (isLastLine) cornerRadiusPx else 0f
        radii[0] = topR
        radii[1] = topR // top-left
        radii[2] = topR
        radii[3] = topR // top-right
        radii[4] = botR
        radii[5] = botR // bottom-right
        radii[6] = botR
        radii[7] = botR // bottom-left

        val originalStyle = p.style
        val originalColor = p.color
        val originalStroke = p.strokeWidth

        val prefixWidth = p.measureText(text, start, lineStart)
        val contentWidth = p.measureText(text, lineStart, lineEnd)
        val drawLeft = left + prefixWidth - strokeWidthPx
        val drawRight = drawLeft + contentWidth + (strokeWidthPx * 2f)

        path.rewind()
        path.addRoundRect(
            RectF(drawLeft, top.toFloat(), drawRight, bottom.toFloat()),
            radii,
            android.graphics.Path.Direction.CW,
        )

        p.style = Paint.Style.STROKE
        p.color = color
        p.strokeWidth = strokeWidthPx
        c.drawPath(path, p)

        p.style = originalStyle
        p.color = originalColor
        p.strokeWidth = originalStroke
    }
}
