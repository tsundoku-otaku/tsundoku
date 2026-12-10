package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.HtmlUtils
import java.net.URI

internal object NovelWebViewChapterMeta {

    const val CHAPTER_TAG_NAME = "td-chapter"
    const val CHAPTER_ID_ATTR = "data-chapter-id"
    const val CHAPTER_TITLE_ATTR = "data-chapter-title"
    const val CHAPTER_NUMBER_ATTR = "data-chapter-number"
    const val CHAPTER_PATH_ATTR = "data-chapter-path"
    const val CHAPTER_URL_ATTR = "data-chapter-url"
    const val TSUNDOKU_CHAPTER_ATTR = "data-td-chapter"
    const val CHAPTER_DIVIDER_CLASS = "td-chapter-divider"
    const val TSUNDOKU_CHAPTERS_CONTAINER_ID = "td-chapters-container"

    // Paged mode: class toggled on <html> by paged-reader.js, and the CSS multicol target.
    const val PAGED_BODY_CLASS = "td-paged"

    const val TSUNDOKU_OBJECT_NAME = "Tsundoku"
    const val TSUNDOKU_NOVEL_URL_KEY = "novelUrl"
    const val TSUNDOKU_CURRENT_CHAPTER_KEY = "currentChapter"
    const val TSUNDOKU_CHAPTERS_KEY = "chapters"
    const val TSUNDOKU_IS_EDIT_MODE_KEY = "isEditMode"
    const val TSUNDOKU_IS_INF_SCROLL_KEY = "isInfScroll"
    const val TSUNDOKU_TEXT_SELECTION_BLOCKED_KEY = "textSelectionBlocked"
    const val TSUNDOKU_FORCED_LOWERCASE_KEY = "forcedLowercase"
    const val TSUNDOKU_MENU_VISIBLE_KEY = "menuVisible"
    const val TSUNDOKU_IMMERSIVE_KEY = "immersive"
    const val TSUNDOKU_TTS_STATE_KEY = "ttsState"
    const val TSUNDOKU_LOADING_CHAPTER_KEY = "loadingChapter"
    const val TSUNDOKU_PAGING_ENABLED_KEY = "pagingEnabled"

    // Event names dispatched on `window` so plugins/snippets can subscribe with addEventListener.
    const val EVENT_MENU_VISIBILITY = "td:menuvisibilitychange"
    const val EVENT_CHAPTER_NAVIGATE = "td:chapternavigate"
    const val EVENT_CHAPTER_LOADING = "td:chapterloading"
    const val EVENT_TTS_STATE = "td:ttsstatechange"
    const val EVENT_NARRATION = "td:narrationchange"

    // Fired page-side (paged-reader.js) whenever the current page or page count changes: a page
    // turn, a repagination after reflow/rotation/append, or an explicit goToPage.
    const val EVENT_PAGE_CHANGE = "td:pagechange"

    // Fired page-side (scroll-tracking.js, or paged-reader.js when paged mode is active) as reading
    // progress advances, throttled with the slider bridge. Dispatched from JS, not Kotlin, so there
    // is no per-frame bridge hop. Same detail shape `{progress, chapterProgress, chapterId, isLast}`
    // in both modes - a snippet can bind one listener regardless of which mode is active.
    const val EVENT_PROGRESS = "td:progresschange"

    // Safe-area CSS custom properties: the reader menu bar heights the page must clear (0 while the
    // menu is hidden). Single source of truth for both the injector and the CSS that reads them.
    const val CSS_VAR_SAFE_TOP = "--td-safe-top"
    const val CSS_VAR_SAFE_BOTTOM = "--td-safe-bottom"

    // Every id, class, attribute and CSS variable the reader adds to the page. Snippets target
    // these, so they share the td- prefix and are only spelled out here.
    const val TSUNDOKU_CHAPTER_BOUNDARIES_KEY = "chapterBoundaries"

    const val STYLE_ID_CUSTOM = "td-custom-style"
    const val ID_EDIT_MODE_STYLE = "td-edit-mode-style"
    const val ATTR_DATA_EDITABLE = "data-td-editable"
    const val ID_INLINE_LOADING = "td-inline-loading"
    const val ID_INLINE_ERROR = "td-inline-error"
    const val ID_NEXT_CHAPTER_BTN_CONTAINER = "td-next-chapter-button"
    const val PLAIN_TEXT_CLASS = "td-plain-text"
    const val ATTR_DATA_PLAIN_TEXT = "data-td-plain-text"
    const val ATTR_DATA_MARKDOWN = "data-td-markdown"

    const val PAGED_NO_TRANSITION_CLASS = "td-paged-no-transition"
    const val PAGED_TRANSITION_CLASS = "td-paged-chapter-transition"
    const val PAGED_TRANSITION_BADGE_CLASS = "td-paged-transition-badge"
    const val VISIBLE_CLASS = "td-visible"

    const val TTS_HIGHLIGHT_STYLE_ID = "td-tts-highlight-style"
    const val TTS_HIGHLIGHT_BG_CLASS = "td-tts-highlight-bg"
    const val TTS_HIGHLIGHT_UNDERLINE_CLASS = "td-tts-highlight-underline"
    const val TTS_HIGHLIGHT_OUTLINE_CLASS = "td-tts-highlight-outline"
    const val CSS_VAR_TTS_HIGHLIGHT_BG = "--td-tts-highlight-bg"
    const val CSS_VAR_TTS_HIGHLIGHT_TEXT = "--td-tts-highlight-text"

    const val FIND_STYLE_ID = "td-find-style"
    const val FIND_MATCH_CLASS = "td-find-match"
    const val FIND_CURRENT_CLASS = "td-find-current"
    const val FIND_HIGHLIGHT_ALL = "td-find-all"
    const val FIND_HIGHLIGHT_CURRENT = "td-find-current"

    const val STYLE_ID_CONTRAST_GUARD = "td-contrast-guard"
    const val ATTR_DATA_CONTRAST = "data-td-contrast"
    const val CSS_VAR_CONTRAST_COLOR = "--td-contrast-color"

    // Never present in the page; repeating :not(#id) only raises selector specificity.
    const val SPECIFICITY_ID = "td-specificity"

    const val CSS_VAR_READER_BACKGROUND = "--td-reader-background"
    const val CSS_VAR_READER_TEXT = "--td-reader-text"
    const val CSS_VAR_APP_BACKGROUND = "--td-app-background"
    const val CSS_VAR_APP_ON_BACKGROUND = "--td-app-on-background"
    const val CSS_VAR_APP_SURFACE = "--td-app-surface"
    const val CSS_VAR_APP_ON_SURFACE = "--td-app-on-surface"
    const val CSS_VAR_APP_SURFACE_VARIANT = "--td-app-surface-variant"
    const val CSS_VAR_APP_ON_SURFACE_VARIANT = "--td-app-on-surface-variant"
    const val CSS_VAR_APP_OUTLINE = "--td-app-outline"

    // Private window hooks the reader scripts and Kotlin call each other through.
    const val JS_PAGED = "__tdPaged"
    const val JS_PAGED_DRAG_TO = "__tdPagedDragTo"
    const val JS_PAGED_DRAG_RELEASE = "__tdPagedDragRelease"
    const val JS_PAGED_RELEASE_EDGE_TRANSITION = "__tdPagedReleaseEdgeTransition"
    const val JS_PAGED_SET_SUSPENDED = "__tdPagedSetSuspended"
    const val JS_PAGED_REPAGINATE = "__tdPagedRepaginate"
    const val JS_PAGED_GO_TO_ELEMENT = "__tdPagedGoToElement"
    const val JS_PAGED_RESTORE_RATIO = "__tdPagedRestoreRatio"
    const val JS_FRAGMENT_LINKS_INSTALLED = "__tdFragmentLinksInstalled"
    const val JS_UPDATE_CHAPTER_BOUNDARIES = "__tdUpdateChapterBoundaries"
    const val JS_AUTO_SCROLL = "__tdAutoScroll"
    const val JS_FIND = "__tdFind"
    const val JS_FIND_STATE = "__tdFindState"
    const val JS_TTS_STATE = "__tdTtsState"

    // Filled into every novel-reader asset as __KEY__, so the scripts never spell a name out.
    val ASSET_TOKENS: Map<String, String> = mapOf(
        "CHAPTER_TAG_NAME" to CHAPTER_TAG_NAME,
        "TSUNDOKU_OBJECT_NAME" to TSUNDOKU_OBJECT_NAME,
        "TSUNDOKU_CHAPTER_BOUNDARIES_KEY" to TSUNDOKU_CHAPTER_BOUNDARIES_KEY,
        "ID_INLINE_LOADING" to ID_INLINE_LOADING,
        "ID_INLINE_ERROR" to ID_INLINE_ERROR,
        "PAGED_NO_TRANSITION_CLASS" to PAGED_NO_TRANSITION_CLASS,
        "PAGED_TRANSITION_CLASS" to PAGED_TRANSITION_CLASS,
        "PAGED_TRANSITION_BADGE_CLASS" to PAGED_TRANSITION_BADGE_CLASS,
        "VISIBLE_CLASS" to VISIBLE_CLASS,
        "TTS_HIGHLIGHT_BG_CLASS" to TTS_HIGHLIGHT_BG_CLASS,
        "ATTR_DATA_CONTRAST" to ATTR_DATA_CONTRAST,
        "CSS_VAR_CONTRAST_COLOR" to CSS_VAR_CONTRAST_COLOR,
        "SPECIFICITY_ID" to SPECIFICITY_ID,
        "CSS_VAR_READER_BACKGROUND" to CSS_VAR_READER_BACKGROUND,
        "CSS_VAR_READER_TEXT" to CSS_VAR_READER_TEXT,
        "JS_PAGED" to JS_PAGED,
        "JS_PAGED_DRAG_TO" to JS_PAGED_DRAG_TO,
        "JS_PAGED_DRAG_RELEASE" to JS_PAGED_DRAG_RELEASE,
        "JS_PAGED_RELEASE_EDGE_TRANSITION" to JS_PAGED_RELEASE_EDGE_TRANSITION,
        "JS_PAGED_SET_SUSPENDED" to JS_PAGED_SET_SUSPENDED,
        "JS_PAGED_REPAGINATE" to JS_PAGED_REPAGINATE,
        "JS_PAGED_GO_TO_ELEMENT" to JS_PAGED_GO_TO_ELEMENT,
        "JS_PAGED_RESTORE_RATIO" to JS_PAGED_RESTORE_RATIO,
        "JS_FRAGMENT_LINKS_INSTALLED" to JS_FRAGMENT_LINKS_INSTALLED,
        "JS_UPDATE_CHAPTER_BOUNDARIES" to JS_UPDATE_CHAPTER_BOUNDARIES,
    )

    fun String.jsEscape(): String =
        this.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("</script>", "<\\/script>")
            .replace("</Script>", "<\\/Script>")
            .replace("</SCRIPT>", "<\\/SCRIPT>")

    fun String.htmlAttributeEscape(): String =
        this.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    fun quoteForJson(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '/' -> sb.append("\\/")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c.code < 0x20) {
                    sb.append("\\u").append(String.format("%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /**
     * Inverse of [quoteForJson]: decodes a JSON string literal (as handed back by
     * `evaluateJavascript`, quotes included) into the raw text.
     *
     * Walks the string once, consuming each backslash escape together with the character
     * after it. Sequential global replaces (e.g. `.replace("\\n", "\n")` after `.replace("\\\\",
     * "\\")`) can't tell a real `\n` escape apart from an escaped literal backslash followed by
     * the letter n - both collapse to the same two characters after the backslash-unescape pass,
     * so a page using "\" as text obfuscation would have it misread as a newline.
     */
    fun unescapeJsResult(result: String): String {
        if (!(result.startsWith("\"") && result.endsWith("\""))) return result
        val inner = result.substring(1, result.length - 1)
        val sb = StringBuilder(inner.length)
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            if (c == '\\' && i + 1 < inner.length) {
                when (inner[i + 1]) {
                    '\\' -> {
                        sb.append('\\')
                        i += 2
                    }
                    'n' -> {
                        sb.append('\n')
                        i += 2
                    }
                    't' -> {
                        sb.append('\t')
                        i += 2
                    }
                    'r' -> {
                        sb.append('\r')
                        i += 2
                    }
                    '"' -> {
                        sb.append('"')
                        i += 2
                    }
                    '/' -> {
                        sb.append('/')
                        i += 2
                    }
                    'b' -> {
                        sb.append('\b')
                        i += 2
                    }
                    'f' -> {
                        sb.append('\u000C')
                        i += 2
                    }
                    'u' -> {
                        val hex = inner.substring(i + 2, minOf(i + 6, inner.length))
                        val code = hex.takeIf { it.length == 4 }?.toIntOrNull(16)
                        if (code != null) {
                            sb.append(code.toChar())
                            i += 6
                        } else {
                            sb.append(c)
                            i += 1
                        }
                    }
                    else -> {
                        sb.append(c)
                        i += 1
                    }
                }
            } else {
                sb.append(c)
                i += 1
            }
        }
        return sb.toString()
    }

    fun toAbsoluteChapterUrl(chapterPath: String?, novelUrl: String?): String {
        val normalized = HtmlUtils.normalizeUrl(chapterPath).orEmpty().trim()
        if (normalized.isBlank()) return ""
        if (normalized.startsWith("http://") || normalized.startsWith("https://")) return normalized

        val novel = HtmlUtils.normalizeUrl(novelUrl).orEmpty().trim()
        if (!(novel.startsWith("http://") || novel.startsWith("https://"))) return normalized

        return try {
            URI(novel).resolve(normalized).toString()
        } catch (_: Exception) {
            normalized
        }
    }

    fun resolveWebViewBaseUrl(chapterUrl: String?, novelUrl: String?, sourceBaseUrl: String? = null): String? {
        val repaired = HtmlUtils.normalizeUrl(chapterUrl)
        val absoluteChapterUrl = repaired?.trim().takeUnless { it.isNullOrBlank() }
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        if (absoluteChapterUrl != null) return absoluteChapterUrl
        val novel = HtmlUtils.normalizeUrl(novelUrl)?.trim().takeUnless { it.isNullOrBlank() }
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        if (novel != null) return novel

        // Neither url is absolute (common: sources store relative paths). Anchor the WebView base
        // on the source's site so the browser resolves relative asset urls (e.g. /uploads/x.webp)
        // itself, exactly like a normal page load. Prefer the chapter path, then the novel path.
        val base = sourceBaseUrl?.trim().takeUnless { it.isNullOrBlank() }
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: return null
        val relative = repaired?.trim().takeUnless { it.isNullOrBlank() }
            ?: HtmlUtils.normalizeUrl(novelUrl)?.trim().takeUnless { it.isNullOrBlank() }
            ?: return base
        return try {
            URI(base.trimEnd('/') + "/").resolve(relative.trimStart('/')).toString()
        } catch (_: Exception) {
            base
        }
    }

    fun buildChapterJson(chapter: ReaderChapter?, novelUrl: String?): String {
        val chapterModel = chapter?.chapter
        val chapterId = chapterModel?.id ?: -1L
        val chapterTitle = quoteForJson(chapterModel?.name.orEmpty())
        val chapterNumber = chapterModel?.chapterNumber ?: -1.0
        val chapterPath = quoteForJson(chapterModel?.url.orEmpty())
        val chapterUrl = quoteForJson(toAbsoluteChapterUrl(chapterModel?.url, novelUrl))
        return buildString {
            append('{')
            append("\"id\": ").append(chapterId).append(',')
            append("\"title\": ").append(chapterTitle).append(',')
            append("\"number\": ").append(chapterNumber).append(',')
            append("\"path\": ").append(chapterPath).append(',')
            append("\"url\": ").append(chapterUrl)
            append('}')
        }
    }

    fun buildChaptersJson(chapters: List<ReaderChapter>, novelUrl: String?): String =
        chapters.joinToString(prefix = "[", postfix = "]") { buildChapterJson(it, novelUrl) }

    data class TsundokuScriptContext(
        val novelUrl: String?,
        val currentChapter: ReaderChapter?,
        val chaptersInOrder: List<ReaderChapter>,
        val isEditingMode: Boolean,
        val isInfiniteScroll: Boolean,
        val isPagedMode: Boolean,
        val textSelectionBlocked: Boolean,
        val forcedLowercase: Boolean,
        val menuVisible: Boolean = false,
        val immersive: Boolean = false,
        val ttsState: String = "stopped",
        val loadingChapter: Boolean = false,
    )

    fun buildTsundokuScript(context: TsundokuScriptContext): String {
        val novelUrl = quoteForJson(HtmlUtils.normalizeUrl(context.novelUrl).orEmpty())
        val currentChapterJson = buildChapterJson(context.currentChapter, context.novelUrl)
        val chaptersJson = buildChaptersJson(context.chaptersInOrder, context.novelUrl)
        return """
            window.$TSUNDOKU_OBJECT_NAME = window.$TSUNDOKU_OBJECT_NAME || {};
            window.$TSUNDOKU_OBJECT_NAME.$TSUNDOKU_NOVEL_URL_KEY = $novelUrl;
            window.$TSUNDOKU_OBJECT_NAME.$TSUNDOKU_CURRENT_CHAPTER_KEY = $currentChapterJson;
            window.$TSUNDOKU_OBJECT_NAME.$TSUNDOKU_CHAPTERS_KEY = $chaptersJson;
            window.$TSUNDOKU_OBJECT_NAME.runtime = window.$TSUNDOKU_OBJECT_NAME.runtime || {};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_IS_EDIT_MODE_KEY = ${context.isEditingMode};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_IS_INF_SCROLL_KEY = ${context.isInfiniteScroll};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_PAGING_ENABLED_KEY = ${context.isPagedMode};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_TEXT_SELECTION_BLOCKED_KEY = ${context.textSelectionBlocked};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_FORCED_LOWERCASE_KEY = ${context.forcedLowercase};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_MENU_VISIBLE_KEY = ${context.menuVisible};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_IMMERSIVE_KEY = ${context.immersive};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_TTS_STATE_KEY = ${quoteForJson(context.ttsState)};
            window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_LOADING_CHAPTER_KEY = ${context.loadingChapter};
            window.$TSUNDOKU_OBJECT_NAME.actions = window.$TSUNDOKU_OBJECT_NAME.actions || {
                nextChapter: function() { Android.requestNextChapter(); },
                prevChapter: function() { Android.requestPrevChapter(); },
                startTts: function() { Android.requestStartTts(); },
                pauseTts: function() { Android.requestPauseTts(); },
                resumeTts: function() { Android.requestResumeTts(); },
                stopTts: function() { Android.requestStopTts(); },
                setProgress: function(percent) { Android.requestSetProgress(percent); },
                goToElement: function(el) {
                    if (!el) return;
                    var paged = window.$TSUNDOKU_OBJECT_NAME.runtime.$TSUNDOKU_PAGING_ENABLED_KEY;
                    if (paged && window.${JS_PAGED_GO_TO_ELEMENT}) window.${JS_PAGED_GO_TO_ELEMENT}(el);
                    else el.scrollIntoView({ block: 'start' });
                },
            };
            window.$TSUNDOKU_OBJECT_NAME.storage = window.$TSUNDOKU_OBJECT_NAME.storage || (function() {
                function on(name) {
                    if (!Android.storageEnabled()) {
                        throw new Error('Tsundoku.storage.' + name + ': storage is disabled in the novel reader settings');
                    }
                }
                return {
                    get enabled() { return Android.storageEnabled(); },
                    get: function(key) { on('get'); var v = Android.storageGet(String(key)); return v == null ? null : v; },
                    set: function(key, value) {
                        on('set');
                        if (Android.storageSet(String(key), String(value))) return;
                        throw new Error('Tsundoku.storage.set: invalid key, value over 64 KB or storage full (5 MB)');
                    },
                    remove: function(key) { on('remove'); Android.storageRemove(String(key)); },
                    keys: function() { on('keys'); return JSON.parse(Android.storageKeys()); },
                    setAsset: function(key, dataUrl) {
                        on('setAsset');
                        var url = Android.storageSetAsset(String(key), String(dataUrl));
                        if (url != null) return url;
                        throw new Error('Tsundoku.storage.setAsset: invalid key, file over 2 MB or asset storage full (20 MB)');
                    },
                    assetUrl: function(key) { on('assetUrl'); var v = Android.storageAssetUrl(String(key)); return v == null ? null : v; },
                    removeAsset: function(key) { on('removeAsset'); Android.storageRemoveAsset(String(key)); },
                };
            })();
        """.trimIndent()
    }
}
