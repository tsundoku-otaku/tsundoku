package eu.kanade.tachiyomi.ui.reader.viewer.text.textview

import android.text.style.ClickableSpan
import android.view.View

/** A link in the chapter text; [url] is as written, possibly relative. */
internal class NovelLinkSpan(
    val url: String,
    private val onLinkClick: (NovelLinkSpan, View) -> Unit,
) : ClickableSpan() {
    override fun onClick(widget: View) = onLinkClick(this, widget)
}
