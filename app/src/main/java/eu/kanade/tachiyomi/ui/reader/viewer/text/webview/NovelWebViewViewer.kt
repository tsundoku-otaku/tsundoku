@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import androidx.annotation.Keep
import androidx.lifecycle.Lifecycle
import eu.kanade.presentation.util.chapterTitleOrNumber
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.rateLimitExempt
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.text.NovelConfig
import eu.kanade.tachiyomi.ui.reader.viewer.text.NovelReaderViewer
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ChapterQueue
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ContentConfig
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ContentPipeline
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ContextMenuUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ErrorFormatter
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.HtmlUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.NovelPageLoader
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.NovelProgress
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ProcessedContent
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.RenderTarget
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.ThemeUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsController
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsHandoffState
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsImageAnnouncement
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.TtsTextUtils
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.handleNovelFlingGesture
import eu.kanade.tachiyomi.ui.reader.viewer.text.shared.localized
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.ATTR_DATA_EDITABLE
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.ATTR_DATA_PLAIN_TEXT
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_DIVIDER_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_ID_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_NUMBER_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_PATH_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_TAG_NAME
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_TITLE_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CHAPTER_URL_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CSS_VAR_TTS_HIGHLIGHT_BG
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.CSS_VAR_TTS_HIGHLIGHT_TEXT
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.FIND_CURRENT_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.FIND_HIGHLIGHT_ALL
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.FIND_HIGHLIGHT_CURRENT
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.FIND_MATCH_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.FIND_STYLE_ID
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.ID_EDIT_MODE_STYLE
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_AUTO_SCROLL
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_FIND
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_FIND_STATE
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_DRAG_RELEASE
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_DRAG_TO
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_GO_TO_ELEMENT
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_RELEASE_EDGE_TRANSITION
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_REPAGINATE
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_RESTORE_RATIO
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_PAGED_SET_SUSPENDED
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_TTS_STATE
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.JS_UPDATE_CHAPTER_BOUNDARIES
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_CHAPTERS_CONTAINER_ID
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_CHAPTER_ATTR
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_CHAPTER_BOUNDARIES_KEY
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_OBJECT_NAME
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TSUNDOKU_PAGING_ENABLED_KEY
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TTS_HIGHLIGHT_BG_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TTS_HIGHLIGHT_OUTLINE_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TTS_HIGHLIGHT_STYLE_ID
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.TTS_HIGHLIGHT_UNDERLINE_CLASS
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.quoteForJson
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewChapterMeta.unescapeJsResult
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import logcat.logcat
import mihon.app.di.appGraph
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.novel.TDMR
import java.io.File
import kotlin.math.ceil

class NovelWebViewViewer(val activity: ReaderActivity) : NovelReaderViewer {

    private companion object {
        const val REMEMBER_MENU_ITEM_ID = 0xBEEF // arbitrary unique ID
        const val SEEK_ECHO_SUPPRESS_MS = 350L
        const val AUTO_SCROLL_START_VERIFY_MS = 400L
        const val AUTO_SCROLL_MAX_START_ATTEMPTS = 3
        const val PAGED_CHAPTER_SWITCH_WATCHDOG_MS = 8_000L
        const val TTS_PREFETCH_RETRY_COOLDOWN_MS = 30_000L

        // A resolved point or paragraph outside every chapter wrapper, which falls back to the reading chapter.
        const val NO_CHAPTER_ID = -1L
        const val USER_GESTURE_WINDOW_MS = 1_500L

        // Paragraph list shared by TTS extraction, highlight and chapter range so their indexes agree.
        // Installed once as window.__tdTtsParagraphs; every call first normalizes degraded markup
        // (when the document state changed): runs of inline-level siblings outside any p are turned
        // into lines — split at <br> and block-display elements, with a line merged into the
        // previous line only when no <br> separates them and it continues that line's sentence —
        // so sources that emit bare div/span/font lines are detected per line instead of as one
        // huge paragraph. A run that covers its parent's entire content marks the PARENT as the
        // line (td-tts-line class) instead of moving the children into a wrapper element, so
        // parent relationships and page selectors like 'div > span' keep matching during reading;
        // only genuinely multi-line parents get their runs moved into layout-transparent
        // <td-tts-line> wrappers. Source <br> elements are never removed, so the page's rendering
        // is untouched. The wrapper is an unstyled custom inline element, so it generates no box
        // of its own and changes nothing the user sees; all paragraph entries stay real DOM
        // elements.
        // Nested matches (li > p, blockquote > p, td > p) keep only the innermost element so text is
        // not read twice, and a chapter with no standard paragraph element at all falls back to its
        // innermost text-holding elements. Setting window.__tdTtsDetectionFix = false restores the
        // legacy paragraph detection (standard elements only, no DOM normalization).
        const val TTS_COLLECT_PARAGRAPHS_JS = """
            (window.__tdTtsParagraphs || (window.__tdTtsParagraphs = function() {
                var SELECTORS = 'p, li, blockquote, h1, h2, h3, h4, h5, h6, pre, dt, dd, figcaption, td, th, td-tts-line, .td-tts-line';
                var LEGACY_SELECTORS = 'p, li, blockquote, h1, h2, h3, h4, h5, h6, pre';
                var WRAPPER = 'TD-TTS-LINE';
                var BLOCK = 'div,p,ul,ol,li,table,figure,blockquote,pre,h1,h2,h3,h4,h5,h6,hr,section,article,aside,header,footer,main,dl,dt,dd,td,th,figcaption,tr';
                var SEPARATOR = /^[=\-\u2010-\u2015~*#_\u00b7\u2022\s]{3,}$/;
                var TERMINAL = /[.!?…'"\u201d\u2019)\]]$/;
                var MERGE_LIMIT = 400;

                function chapterRoots() {
                    var roots = document.querySelectorAll('$CHAPTER_TAG_NAME');
                    return roots.length ? roots : (document.body ? [document.body] : []);
                }

                function stateKey() {
                    var count = document.querySelectorAll('$CHAPTER_TAG_NAME').length;
                    // The wrapper count catches a structural rebuild with identical text (e.g. a
                    // media reload replacing a chapter's innerHTML): the old wrappers are gone,
                    // so the key changes and normalization runs again. It settles after one
                    // idempotent re-pass.
                    return (window.__tdTtsDetectionFix !== false) + ':' + count + ':' +
                        (document.body ? document.body.textContent.length : 0) + ':' +
                        document.querySelectorAll('td-tts-line, .td-tts-line').length;
                }

                // Legacy detection (fix disabled): standard paragraph elements only, body children
                // as the fallback, and any normalization wrappers from an earlier ON state removed
                // so the page goes back to exactly the markup the source provided.
                function legacyCollect() {
                    var leftovers = document.querySelectorAll('td-tts-line');
                    for (var w = 0; w < leftovers.length; w++) {
                        var lw = leftovers[w];
                        var parent = lw.parentNode;
                        if (!parent) continue;
                        while (lw.firstChild) parent.insertBefore(lw.firstChild, lw);
                        parent.removeChild(lw);
                    }
                    var marked = document.querySelectorAll('.td-tts-line');
                    for (var mk = 0; mk < marked.length; mk++) {
                        marked[mk].classList.remove('td-tts-line');
                    }
                    window.__tdTtsWrappedKey = null;
                    var els = Array.prototype.slice.call(document.querySelectorAll(LEGACY_SELECTORS))
                        .filter(function (el) { return !!(el.innerText && el.innerText.trim().length > 0); });
                    if (!els.length && document.body) {
                        els = Array.prototype.slice.call(document.body.children)
                            .filter(function (el) { return !!(el.innerText && el.innerText.trim().length > 0); });
                    }
                    return els;
                }

                function textOf(el) {
                    var t = el.innerText || '';
                    return t.replace(/\s+/g, ' ').trim();
                }

                function isSeparator(t) { return SEPARATOR.test(t); }

                function endsSentence(t) { return TERMINAL.test(t); }

                function directText(el) {
                    var nodes = el.childNodes;
                    for (var i = 0; i < nodes.length; i++) {
                        var t = nodes[i].nodeType === 3 ?
                            (nodes[i].textContent || '').replace(/\u00A0/g, ' ').trim() : '';
                        if (t) return true;
                    }
                    return false;
                }

                function inlineLevel(el) {
                    var d = getComputedStyle(el).display;
                    return d === 'inline' || d.indexOf('inline-') === 0;
                }

                // True when the element is rendered: neither it nor any ancestor is
                // display:none. innerText on a non-rendered element falls back to
                // textContent, so a wrapper inside a hidden subtree would otherwise be
                // spoken even though the page does not render it (legacy collection never
                // saw it, because the hidden container itself was not a candidate).
                // Deliberately no geometry here: off-screen content is rendered and must
                // stay in the paragraph list.
                function isRendered(el) {
                    var n = el;
                    while (n && n.nodeType === 1) {
                        var d = getComputedStyle(n);
                        if (d && d.display === 'none') return false;
                        n = n.parentNode;
                    }
                    return true;
                }

                function runMember(n) {
                    if (n.nodeType === 3) return true;
                    if (n.nodeType !== 1) return false;
                    // A wrapped line already holds exactly one paragraph; never re-wrap it.
                    if (n.tagName === WRAPPER) return false;
                    return inlineLevel(n) && !n.querySelector(BLOCK);
                }

                function hasMedia(n) {
                    if (n.nodeType !== 1) return false;
                    return n.tagName === 'IMG' || n.tagName === 'PICTURE' || n.tagName === 'VIDEO' ||
                        n.tagName === 'AUDIO' ||
                        !!(n.querySelector && n.querySelector('img, picture, svg, video, audio'));
                }

                // Returns true when the run became (or joined) a paragraph.
                function flush(run) {
                    if (!run.length) return false;
                    var hasText = false;
                    var media = false;
                    for (var i = 0; i < run.length; i++) {
                        var t = (run[i].textContent || '').replace(/\u00A0/g, ' ').trim();
                        if (t) { hasText = true; break; }
                        if (hasMedia(run[i])) media = true;
                    }
                    if (!hasText && !media) return false;
                    var parent = run[0].parentNode;
                    if (!parent) return false;
                    var runText = '';
                    for (var j = 0; j < run.length; j++) runText += ' ' + (run[j].textContent || '');
                    runText = runText.replace(/\s+/g, ' ').trim();
                    // A line that continues the previous wrapped paragraph's sentence joins it,
                    // so per-line markup does not pause TTS mid-sentence. Whitespace between the
                    // elements is skipped, so pretty-printed markup merges the same way.
                    var prev = run[0].previousSibling;
                    while (prev && prev.nodeType === 3 && !(prev.textContent || '').replace(/\u00A0/g, ' ').trim()) {
                        prev = prev.previousSibling;
                    }
                    if (prev && prev.nodeType === 1 && prev.tagName === WRAPPER) {
                        var prevText = textOf(prev);
                        if (prevText && !isSeparator(prevText) && !endsSentence(prevText) &&
                            prevText.length + runText.length < MERGE_LIMIT) {
                            // The run's elements were adjacent (no br between them, which the
                            // prev scan stops at), so the merge inserts the word space the
                            // source markup did not render.
                            var prevRaw = prev.textContent || '';
                            if (prevRaw.length && !/\s$/.test(prevRaw)) {
                                prev.appendChild(document.createTextNode(' '));
                            }
                            for (var k = 0; k < run.length; k++) prev.appendChild(run[k]);
                            return true;
                        }
                    }
                    // When the run covers every non-whitespace child of its parent, the parent
                    // itself is the line: mark it instead of moving the children into a wrapper,
                    // so parent relationships (and page selectors like 'div > span') stay intact
                    // during reading. The class also stops a re-scan from descending into the
                    // covered element, and is removed again by the unwrap paths and on disable.
                    if (coversParent(parent, run)) {
                        parent.classList.add('td-tts-line');
                        return true;
                    }
                    // An unstyled custom inline element: it participates in the parent's inline
                    // layout exactly like the bare run it wraps, so rendering is unchanged.
                    var p = document.createElement('td-tts-line');
                    parent.insertBefore(p, run[0]);
                    for (var m = 0; m < run.length; m++) p.appendChild(run[m]);
                    return true;
                }

                // Collapsed text of a run, the way TTS will see it.
                function runTextOf(run) {
                    var s = '';
                    for (var i = 0; i < run.length; i++) s += ' ' + (run[i].textContent || '');
                    return s.replace(/\s+/g, ' ').trim();
                }

                // True when the run holds every non-whitespace child of its parent, so the
                // parent can serve as the line itself instead of a wrapper element.
                function coversParent(parent, run) {
                    var children = parent.childNodes;
                    for (var i = 0; i < children.length; i++) {
                        var c = children[i];
                        if (run.indexOf(c) !== -1) continue;
                        if (c.nodeType === 3 && !(c.textContent || '').replace(/\u00A0/g, ' ').trim()) continue;
                        return false;
                    }
                    return true;
                }

                // True when the next non-whitespace sibling after children[i] is another br,
                // i.e. this br starts a paragraph gap rather than a soft line break.
                function nextIsBreak(children, i) {
                    for (var k = i + 1; k < children.length; k++) {
                        var n = children[k];
                        if (n.nodeType === 3 && !(n.textContent || '').replace(/\u00A0/g, ' ').trim()) continue;
                        return n.nodeType === 1 && n.tagName === 'BR';
                    }
                    return false;
                }

                function scan(root) {
                    // Headings must be scanned before their inline children (querySelectorAll
                    // returns pre-order, so a heading always precedes the spans inside it): the
                    // whole heading content is wrapped as one line and a child span is then
                    // skipped by the td-tts-line guard below. Without the heading in this list,
                    // the span would be wrapped alone first and the heading's loose text (e.g.
                    // "Chapter " in <h2>Chapter <span>Seven</span></h2>) would never be wrapped,
                    // while collect() then drops the heading for containing a wrapper.
                    var groups = [root].concat(Array.prototype.slice.call(root.querySelectorAll(
                        'h1, h2, h3, h4, h5, h6, ' +
                        'div, span, font, center, section, article, aside, header, footer, main, ' +
                        'blockquote, li, td, th, dt, dd, figure, figcaption'
                    )));
                    for (var g = 0; g < groups.length; g++) {
                        var el = groups[g];
                        if (el.nodeType !== 1 ||
                            (el.closest && el.closest('p, pre, td-tts-line, .td-tts-line'))) continue;
                        var current = [];
                        var children = Array.prototype.slice.call(el.childNodes);
                        for (var i = 0; i < children.length; i++) {
                            var child = children[i];
                            if (child.nodeType === 1 && child.tagName === 'BR') {
                                // The source br always stays in the DOM: removing it would reflow
                                // the lines it separates. A single br that continues the current
                                // run's sentence is kept inside the run, so the wrapped paragraph
                                // spans the break and TTS does not pause mid-sentence; a br that
                                // starts a gap (another br follows, the run ends a sentence, or
                                // the run is empty) ends the paragraph here and stays where it is.
                                var runText = runTextOf(current);
                                var joinsBreak = current.length > 0 && !nextIsBreak(children, i) &&
                                    runText.length > 0 && !endsSentence(runText) && runText.length < MERGE_LIMIT;
                                if (joinsBreak) {
                                    current.push(child);
                                } else {
                                    flush(current);
                                    current = [];
                                }
                                continue;
                            }
                            if (runMember(child)) {
                                current.push(child);
                                continue;
                            }
                            flush(current);
                            current = [];
                        }
                        flush(current);
                    }
                }

                function normalize() {
                    var roots = chapterRoots();
                    for (var i = 0; i < roots.length; i++) {
                        if (roots[i].nodeType === 1) scan(roots[i]);
                    }
                }

                function walk(el, out) {
                    if (el.nodeType !== 1 || !isRendered(el)) return;
                    var t = textOf(el);
                    if (!t || el.querySelector(BLOCK)) {
                        for (var i = 0; i < el.children.length; i++) walk(el.children[i], out);
                        return;
                    }
                    if (directText(el) || el.children.length === 0) {
                        out.push(el);
                        return;
                    }
                    // Text comes only from element children (per-line markup): each text-holding
                    // child becomes its own paragraph; the container is used when none does.
                    var before = out.length;
                    for (var j = 0; j < el.children.length; j++) walk(el.children[j], out);
                    if (out.length === before) out.push(el);
                }

                function collect() {
                    if (window.__tdTtsDetectionFix === false) return legacyCollect();
                    // The memoized function's body re-runs on every call, so the last-normalized
                    // state key lives on window rather than in a closure variable.
                    var key = stateKey();
                    if (key !== window.__tdTtsWrappedKey) {
                        try { normalize(); } catch (e) {}
                        // Store the post-normalize key: the wrappers just added are part of the
                        // settled state, so a later rebuild that drops them (same text, fresh
                        // markup) changes the key again and triggers a fresh normalization.
                        window.__tdTtsWrappedKey = stateKey();
                    }
                    var matched = Array.prototype.slice.call(document.querySelectorAll(SELECTORS));
                    var els = [];
                    for (var i = 0; i < matched.length; i++) {
                        var el = matched[i];
                        // innerText on a non-rendered element returns its text anyway, so the
                        // render check must come before any innerText-based decision.
                        if (!isRendered(el)) continue;
                        var t = textOf(el);
                        if (!t || el.querySelector(SELECTORS)) continue;
                        els.push(el);
                    }
                    if (!els.length) {
                        var out = [];
                        var roots = chapterRoots();
                        for (var r = 0; r < roots.length; r++) walk(roots[r], out);
                        els = out;
                    }
                    return els;
                }

                return collect();
            }))()
        """

        // An overlay fragment of chapterId: appended chapters share the document, so ids can repeat across them.
        const val NARRATION_FRAGMENT_JS = """
            function(id, chapterId) {
                if (chapterId == null) {
                    return id ? document.getElementById(id) || document.getElementById(id.toLowerCase()) : null;
                }
                var root = document.querySelector('$CHAPTER_TAG_NAME[$CHAPTER_ID_ATTR="' + chapterId + '"]');
                if (!id) return root;
                if (!root) return null;
                // Forced lowercase also lowercases the rendered ids.
                return root.querySelector('#' + CSS.escape(id)) ||
                    root.querySelector('#' + CSS.escape(id.toLowerCase()));
            }
        """

        // Id of the loaded chapter holding the TTS paragraph at index, or null outside any chapter.
        const val PARAGRAPH_CHAPTER_JS = """
            function(index) {
                var el = $TTS_COLLECT_PARAGRAPHS_JS[index];
                var root = el && el.closest('$CHAPTER_TAG_NAME');
                return root ? root.getAttribute('$CHAPTER_ID_ATTR') : null;
            }
        """

        // Id of the loaded chapter under the viewport point, or null outside any chapter.
        const val POINT_CHAPTER_JS = """
            function(x, y) {
                var el = document.elementFromPoint(x, y);
                var root = el && el.closest('$CHAPTER_TAG_NAME');
                return root ? root.getAttribute('$CHAPTER_ID_ATTR') : null;
            }
        """

        // Index of the first TTS paragraph (or id of the first overlay fragment of chapterId when ids is given)
        // on the current page that reaches below y, or the first visible one when y is null. A fragment in the
        // dropped column wins over one at the same height in another column.
        const val READING_TARGET_JS = """
            function(x, y, ids, chapterId) {
                var paragraphs = $TTS_COLLECT_PARAGRAPHS_JS;
                // The overlay's own ids are returned, since forced lowercase can change the rendered ones.
                var targetIds = [];
                var targets = ids ? [] : paragraphs;
                if (ids) {
                    ids.forEach(function(id) {
                        var el = ($NARRATION_FRAGMENT_JS)(id, chapterId);
                        if (el) { targets.push(el); targetIds.push(id); }
                    });
                }
                var vh = window.innerHeight || document.documentElement.clientHeight;
                var vw = window.innerWidth || document.documentElement.clientWidth;
                function hit(el, useX) {
                    // getClientRects (per fragment), not getBoundingClientRect: a paragraph split
                    // across a page break has a bounding box spanning both pages.
                    var rects = el.getClientRects();
                    for (var j = 0; j < rects.length; j++) {
                        var r = rects[j];
                        if (r.bottom <= 0 || r.top >= vh || r.right <= 0 || r.left >= vw) continue;
                        if (useX && (x < r.left || x > r.right)) continue;
                        if (y == null || r.bottom > y) return true;
                    }
                    return false;
                }
                var passes = x == null ? [false] : [true, false];
                for (var p = 0; p < passes.length; p++) {
                    for (var i = 0; i < targets.length; i++) {
                        if (hit(targets[i], passes[p])) return ids ? targetIds[i] : i;
                    }
                }
                if (!ids) return 0;
                var before = null;
                for (var k = 0; k < targets.length; k++) {
                    var box = targets[k].getBoundingClientRect();
                    if (box.bottom <= 0 || box.right <= 0 || (y != null && box.bottom <= y)) before = targetIds[k];
                }
                return before;
            }
        """

        const val NARRATION_SCROLL_RATIO_JS = """
            function(id, chapterId, paged) {
                var root = document.querySelector('$CHAPTER_TAG_NAME[$CHAPTER_ID_ATTR="' + chapterId + '"]');
                var el = ($NARRATION_FRAGMENT_JS)(id, chapterId);
                if (!el || !el.getClientRects().length) return null;
                if (paged) return window.__tdPagedRatioOfElement ? window.__tdPagedRatioOfElement(el) : null;
                var viewport = window.innerHeight || document.documentElement.clientHeight;
                var top = el.getBoundingClientRect().top;
                if (root) {
                    var box = root.getBoundingClientRect();
                    var chapters = document.querySelectorAll('$CHAPTER_TAG_NAME');
                    var isLast = chapters[chapters.length - 1] === root;
                    var range = isLast && box.height > viewport ? box.height - viewport : box.height;
                    return Math.max(0, Math.min(1, (top - box.top) / Math.max(range, 1)));
                }
                var docHeight = Math.max(
                    document.documentElement.scrollHeight,
                    document.body ? document.body.scrollHeight : 0
                );
                var scrollTop = window.scrollY || document.documentElement.scrollTop || 0;
                return Math.max(0, Math.min(1, (top + scrollTop) / Math.max(docHeight - viewport, 1)));
            }
        """

        const val FRAGMENT_TO_PARAGRAPH_JS = """
            function(id, chapterId) {
                var root = chapterId == null ? null : ($NARRATION_FRAGMENT_JS)('', chapterId);
                var anchor = ($NARRATION_FRAGMENT_JS)(id, chapterId) || root;
                if (!anchor) return null;
                var paragraphs = $TTS_COLLECT_PARAGRAPHS_JS;
                var last = null;
                for (var i = 0; i < paragraphs.length; i++) {
                    var el = paragraphs[i];
                    if (root && !root.contains(el)) continue;
                    last = i;
                    if (el === anchor || el.contains(anchor) || anchor.contains(el) ||
                        (anchor.compareDocumentPosition(el) & Node.DOCUMENT_POSITION_FOLLOWING)) return i;
                }
                return last;
            }
        """

        const val PARAGRAPH_TO_FRAGMENT_JS = """
            function(index, ids, chapterId) {
                var el = $TTS_COLLECT_PARAGRAPHS_JS[index];
                if (!el) return null;
                var before = null;
                for (var i = 0; i < ids.length; i++) {
                    var f = ($NARRATION_FRAGMENT_JS)(ids[i], chapterId);
                    if (!f) continue;
                    if (f === el || el.contains(f) || f.contains(el) ||
                        (el.compareDocumentPosition(f) & Node.DOCUMENT_POSITION_FOLLOWING)) return ids[i];
                    before = ids[i];
                }
                return before;
            }
        """

        const val DROP_ANCHOR_TO_FRAGMENT_JS = """
            function(index, ids, chapterId) {
                var anchor = window.__tdDropAnchor;
                var caret = window.__tdDropCaret;
                window.__tdDropAnchor = null;
                window.__tdDropCaret = null;
                if (caret && !(anchor && anchor.contains(caret.startContainer))) caret = null;
                if (anchor && anchor.isConnected) {
                    var before = null;
                    var outer = null;
                    var outerId = null;
                    for (var i = 0; i < ids.length; i++) {
                        var f = ($NARRATION_FRAGMENT_JS)(ids[i], chapterId);
                        if (!f) continue;
                        if (f === anchor) return ids[i];
                        if (f.contains(anchor)) {
                            if (!outer || outer.contains(f)) { outer = f; outerId = ids[i]; }
                            continue;
                        }
                        if (anchor.contains(f)) {
                            // Several fragments can share the dropped element: take the one at or before the dropped text.
                            if (!caret || f.contains(caret.startContainer)) return ids[i];
                            var span = document.createRange();
                            span.selectNode(f);
                            if (span.compareBoundaryPoints(Range.START_TO_START, caret) > 0) return before || ids[i];
                            before = ids[i];
                            continue;
                        }
                        if (anchor.compareDocumentPosition(f) & Node.DOCUMENT_POSITION_PRECEDING) {
                            before = ids[i];
                        } else {
                            return outerId || before || ids[i];
                        }
                    }
                    if (outerId) return outerId;
                    if (before) return before;
                }
                return ($PARAGRAPH_TO_FRAGMENT_JS)(index, ids, chapterId);
            }
        """

        // Text TTS speaks. Image elements get a short announcement (the alt text, or "Image")
        // merged into the nearest text paragraph's line, so the result still has exactly one
        // line per TTS_COLLECT_PARAGRAPHS_JS entry and paragraph indexes stay aligned.
        private fun ttsTextExtractionJs(includeImages: Boolean, imageMode: String): String {
            val mode = quoteForJson(imageMode)
            return """
            (function() {
                var els = $TTS_COLLECT_PARAGRAPHS_JS;
                var includeImages = $includeImages;
                function announcement(img) {
                    var mode = $mode;
                    if (mode === '${TtsImageAnnouncement.MODE_ALT}') {
                        var alt = (img.getAttribute('alt') || '').replace(/\s+/g, ' ').trim();
                        // Lead with "Image." so any alt text is still identifiable as an image.
                        if (alt) return 'Image. ' + punctuate(alt);
                    }
                    return punctuate('${TtsImageAnnouncement.DEFAULT_PLACEHOLDER}');
                }
                function punctuate(t) { return /[.!?…]$/.test(t) ? t : t + '.'; }
                if (!els.length) {
                    if (includeImages) {
                        var onlyImages = Array.from(document.querySelectorAll('img')).map(announcement);
                        if (onlyImages.length) return onlyImages.join('\n');
                    }
                    var body = document.body;
                    return body ? body.innerText || body.textContent : '';
                }
                var texts = els.map(function(el) {
                    return el.innerText.trim().replace(/\s*\n\s*/g, ' ');
                });
                if (!includeImages) return texts.join('\n');
                // Merge els (document order) with the images, attaching each image announcement
                // to the next text paragraph - or the last one when no paragraph follows.
                var imgs = Array.from(document.querySelectorAll('img'));
                var pending = [];
                var out = [];
                var i = 0, j = 0;
                while (i < els.length || j < imgs.length) {
                    if (j >= imgs.length ||
                        (i < els.length && (els[i].compareDocumentPosition(imgs[j]) & Node.DOCUMENT_POSITION_FOLLOWING))) {
                        var text = texts[i];
                        if (pending.length) { text = pending.join(' ') + ' ' + text; pending = []; }
                        out.push(text);
                        i++;
                    } else {
                        pending.push(announcement(imgs[j]));
                        j++;
                    }
                }
                if (pending.length) {
                    if (out.length) out[out.length - 1] += ' ' + pending.join(' ');
                    else out = pending;
                }
                return out.join('\n');
            })();
            """.trimIndent()
        }
    }

    private val container = FrameLayout(activity)
    private lateinit var webView: WebView
    private var loadingIndicator: ReaderProgressIndicator? = null
    private val preferences: ReaderPreferences by lazy { activity.appGraph.readerPreferences }
    private val libraryPreferences: tachiyomi.domain.library.service.LibraryPreferences by lazy {
        activity.appGraph.libraryPreferences
    }
    private val contentPipeline = ContentPipeline(preferences)

    private val includeTtsImages: Boolean
        get() = preferences.novelTtsReadImages.get() != TtsImageAnnouncement.MODE_OFF

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val narration = WebViewNarration(
        context = activity,
        scope = scope,
        preferences = preferences,
        localSource = { activity.viewModel.source as? tachiyomi.source.local.LocalNovelSource },
        evaluateJs = { evaluateJavascriptSafe(it, null) },
        onChapterEnded = ::handoffNarrationToNextChapter,
        onSessionChanged = {
            invalidateStoppedNarrationSaves()
            dispatchTtsState()
            saveNarrationProgress()
            activity.onNarrationStateChanged()
        },
    )
    private var loadJob: Job? = null
    private var contentJob: Job? = null
    private var appendJob: Job? = null
    private var narrationAppendJob: Job? = null

    // Bumped by every explicit narration start, so a handoff begun before it does not replace that playback.
    private var narrationStartGeneration = 0
    private var narrationHandoffLoadJob: Job? = null
    private var lastTouchUpUptime = 0L
    private var attachListener: View.OnAttachStateChangeListener? = null
    private var currentPage: ReaderPage? = null
    private var currentChapters: ViewerChapters? = null
    private val imageCache = NovelWebViewImageCache(
        File(activity.cacheDir, NovelWebViewImageCache.DIR_NAME),
        scope,
    )
    private val networkHelper: NetworkHelper by lazy { activity.appGraph.networkHelper }

    // Source images keep its client but not its rate limit, which would stall WebView's few request threads.
    private val sourceImageClient by lazy {
        val base = (activity.viewModel.source as? HttpSource)?.client ?: networkHelper.client
        NovelWebViewRemoteImageClient.get(NovelWebViewRemoteImageClient.withoutRateLimit(base), activity.cacheDir)
    }

    // No cookie jar: a page fetch may omit credentials, which the intercepted request doesn't reveal.
    // Images that need cookies get a non-2xx here and fall back to WebView's own loading. Cloudflare
    // recovery is dropped too: its retry needs the clearance cookie, so it would only delay that fallback.
    private val otherHostImageClient by lazy {
        val base = networkHelper.client.rateLimitExempt().newBuilder()
            .cookieJar(CookieJar.NO_COOKIES)
            .apply { interceptors().removeAll { it is CloudflareInterceptor } }
            .build()
        NovelWebViewRemoteImageClient.get(base, activity.cacheDir)
    }
    private val imageErrorScript by lazy {
        NovelWebViewJsAssets.loadWith(
            activity,
            "image-errors.js",
            mapOf(
                "ASSET_PREFIX" to NovelWebViewImageCache.ASSET_URL_PREFIX,
                "LOCAL_PREFIX" to NovelWebViewHosts.LOCAL_BASE_URL,
                "LABELS" to org.json.JSONObject()
                    .put("failed", activity.stringResource(TDMR.strings.novel_image_failed))
                    .put("retry", activity.stringResource(TDMR.strings.novel_error_retry))
                    .put("copy", activity.stringResource(TDMR.strings.novel_image_copy_link))
                    .toString(),
            ),
        )
    }
    private val storage = NovelWebViewStorage.create(activity) { preferences.novelWebViewStorageEnabled.get() }

    private var lastSavedProgress = 0f

    private var isInfiniteScrollNavigation = false
    private var isInfiniteScrollPrepend = false
    private val chapterQueue = ChapterQueue<ReaderChapter> { it.chapter.id }

    // Suppresses JS scroll callbacks while a full-document load + scroll restore is in flight, so a
    // stale event or the programmatic restore scroll can't persist against the new chapter's page.
    private var isRestoringScroll = false
    private var scrollRestoreToken = 0

    // Blocks flushing the backward-entry 1f baseline until a real scroll sample replaces it.
    private var awaitingFirstScrollSample = false

    // Timestamp of the last slider seek; scroll->slider echoes are ignored briefly after so a stale
    // async onScrollUpdate can't overwrite the value the user is dragging to.
    private var lastUserSeekAt = 0L

    // Latched once the novel has no further chapter to append.
    private var reachedNovelEnd = false

    // Set after a failed infinite-scroll append; blocks auto-append retries until the user taps
    // the inline error banner (never auto-retries on its own).
    private var nextLoadRequiresManualRetry = false

    // Lightweight property accessors so existing call sites keep working.
    // Mutations should go through chapterQueue's methods (append / prepend /
    // removeFirst / clear) - they keep the cursor and id-set in sync.
    private val loadedChapters: List<ReaderChapter> get() = chapterQueue.all
    private val loadedChapterIds: Set<Long> get() = chapterQueue.loadedIds
    private var currentChapterIndex: Int
        get() = chapterQueue.currentIndex
        set(value) {
            chapterQueue.currentIndex = value
        }
    private var isLoadingNext: Boolean
        get() = chapterQueue.isLoadingNext
        set(value) {
            chapterQueue.isLoadingNext = value
        }
    private var isDestroyed = false
    private var isEditingMode = false

    // Target of a tapped link into a chapter that is still loading, revealed once it renders. It
    // replaces the saved-position restore, so the chapter opens at the fragment or its start.
    private var pendingLinkAnchor: PendingLinkAnchor? = null

    private data class PendingLinkAnchor(val chapterId: Long, val fragment: String?)

    // Debounces paged mode's next/prev bridge calls, which skip the isLoadingNext guard below.
    // Cleared once the new chapter's document commits (DocState.READY/ERROR).
    private var pagedChapterSwitchPending = false

    // Last non-zero page count reported by paged-reader.js, independent of the ViewModel's
    // novelPageCount (which gets zeroed synchronously on chapter switch - see saveProgress()).
    private var lastKnownPagedPageCount = 0

    // Mode the currently-rendered DOM was built in (not a live pref read - can diverge from it).
    private var loadedDocumentIsPaged = false

    // A document built without a chapter id has no chapter wrapper, so nothing in it can be saved.
    private var loadedDocumentHasChapter = false

    private var isAutoScrolling = false
    private var autoScrollStartAttempt = 0

    // Never reset (unlike autoScrollStartAttempt, which restarts at 0 each session), so a verify
    // callback from a stopped/superseded session can't collide with a same-numbered attempt from a
    // fresh one started within the same AUTO_SCROLL_START_VERIFY_MS window.
    private var autoScrollSession = 0

    // The error page is a fresh document that drops the autoscroll rAF loop; re-arm it once its
    // onPageFinished lands, since that load never enters DocState.LOADING_REAL so the re-arm path
    // in the real-chapter gate is skipped.
    private var rearmAutoScrollOnErrorPage = false

    // Tracked so a JS dialog still on screen at teardown is dismissed instead of leaking the window.
    private var activeJsDialog: AlertDialog? = null

    // Reader-chrome obstruction pushed from ReaderActivity: the transient reader menu bars (shown
    // only with the menu) plus system bars. The novel status bar is NOT here - it gets real layout
    // space via viewer_container padding. Exposed as CSS_VAR_SAFE_TOP/BOTTOM +
    // Tsundoku.runtime.menuVisible so fixed elements clear the menu. Re-applied on each fresh-DOM load.
    // Menu visibility itself isn't cached here -- pushReaderChrome() reads it live off the ViewModel
    // so a DOM reload can't race a stale value against buildTsundokuScript()'s live read of the same
    // state and clobber it back (or fire a spurious/missed menuvisibilitychange event).
    private var chromeSafeTopDp = 0f
    private var chromeSafeBottomDp = 0f

    private var findRequestGeneration = 0

    private val config = NovelConfig(scope, preferences)
    private val navigator get() = config.navigator

    private var handoffState: TtsHandoffState<Pair<ReaderChapter, ReaderPage>> = TtsHandoffState.Idle

    // The chapter the cached next chapter follows.
    private var cachedAnchorChapterId: Long? = null

    private fun ttsAnchorChapterId(): Long? = (loadedChapters.lastOrNull() ?: currentChapters?.currChapter)?.chapter?.id

    // A chapter cached after an anchor that is no longer the last loaded one (a new document, or a cold
    // append got there first) would never be appended, and would keep every later prefetch out.
    private fun isTtsHandoffIdle(): Boolean {
        if (handoffState.cachedOrNull != null && cachedAnchorChapterId != ttsAnchorChapterId()) {
            handoffState = TtsHandoffState.Idle
        }
        return handoffState.isIdle
    }

    private val prefetchCompletedSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // ttsChunks spans every loaded chapter, so the prefetch midpoint is resolved for the playback chapter.
    private var ttsMidpointChunkIndex: Int? = null

    // Keeps the per-chunk midpoint trigger from refetching a fast-failing source on every paragraph.
    private var ttsPrefetchRetryAtMs = 0L

    // Bumped by stopTts so a handoff started before the stop cannot restart playback.
    private var ttsStopGeneration = 0

    // Survives ttsController.stop() - set when TTS triggers a non-inf-scroll chapter load.
    private var pendingTtsAutoStartOnLoad = false
    private var lastDispatchedTtsState: String? = null

    // Set when a reload stopped TTS, to start it again from the restored position.
    private var resumeTtsAfterRestore = false

    // Set while a media reload re-renders the chapter a paused TTS session is on, so the session survives.
    private var keepPausedTtsOnReload = false

    // Single source of truth for the loaded document's lifecycle, replacing three hand-synced
    // booleans (isLoadingRealChapter/webChapterContentReady/webChapterIsError) that had to be flipped
    // together on every load/error/finish. Only these four combinations were ever legal; the enum
    // makes the illegal ones unrepresentable.
    //   LOADING       loading-indicator page up, or a base load queued but not yet issued
    //   LOADING_REAL  real-chapter loadDataWithBaseURL issued, awaiting its onPageFinished
    //   READY         real content committed; TTS may read the body and appends may splice onto it
    //   ERROR         error placeholder committed; body counts as ready but has no DOM to append onto
    private enum class DocState { LOADING, LOADING_REAL, READY, ERROR }

    override val editModeEnded = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override val supportsEditMode: Boolean get() = true

    // restoreScrollPosition() pushes the new chapter's progress as soon as its document loads.
    override val reportsChapterProgressOnLoad: Boolean get() = true
    private var docState = DocState.LOADING

    // Real content or an error placeholder is committed. Error counts as ready so a failed load
    // can't block infinite-scroll appends forever; webChapterIsError then suppresses the append.
    private val webChapterContentReady get() = docState == DocState.READY || docState == DocState.ERROR

    // Current DOM is an error placeholder, so there is no valid base to append the next chapter onto.
    private val webChapterIsError get() = docState == DocState.ERROR

    private val ttsController: TtsController

    // Initialized in [initWebView] after the WebView lateinit is assigned.
    // Was previously `by lazy { ... }` but the lazy initializer ran from
    // inside the WebView's `.apply { }` block (before `webView = …` had
    // completed assignment), causing "lateinit property webView has not been
    // initialized" when toggling rendering mode mid-session.
    private lateinit var styler: NovelWebViewStyler

    private val inlineFeedback by lazy {
        NovelWebViewInlineFeedback(
            context = activity,
            scope = scope,
            evaluateJs = { js -> evaluateJavascriptSafe(js, null) },
        )
    }

    var pendingSelectedText: String? = null
    var pendingParagraphIndex: Int? = null

    private val gestureDetector = GestureDetector(
        activity,
        object : GestureDetector.SimpleOnGestureListener() {

            override fun onDown(e: MotionEvent): Boolean = false

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (isEditingMode) return false
                // Paged mode's own touch tracking (see the touch listener below) already drives
                // and resolves the whole gesture live; this fling callback would otherwise fire
                // on release too and double-turn the page, so it's a pure no-op while paged.
                if (isPagedModeActive()) return true
                if (!preferences.novelSwipeNavigation.get()) return false
                return handleNovelFlingGesture(
                    e1,
                    e2,
                    velocityX,
                    velocityY,
                    onPrevious = { activity.loadPreviousChapter() },
                    onNext = { activity.loadNextChapter() },
                )
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isEditingMode) return false
                if (e.eventTime - e.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) return true
                // A tapped link is the tap's action: an in-chapter jump, or a web link opening in the browser.
                // The hit test is set when the touch lands, so it doesn't depend on when the page's click
                // handler reports back.
                if (fragmentLinkTappedAt >= e.downTime || isLinkHit()) return true

                val pos = android.graphics.PointF(
                    e.x / container.width.toFloat(),
                    e.y / container.height.toFloat(),
                )

                if (preferences.navigationModeNovel.get() in ReaderPreferences.TAPZONE_ZONE_ONLY_MODES) {
                    val menuZone = navigator.getRegions().firstOrNull()?.rectF
                    if (menuZone != null && menuZone.contains(pos.x, pos.y)) {
                        activity.toggleMenu()
                    }
                    return true
                }

                when (navigator.getAction(pos)) {
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.MENU -> {
                        activity.toggleMenu()
                    }
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.NEXT,
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.RIGHT,
                    -> {
                        pageScrollBy(1)
                    }
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.PREV,
                    eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion.LEFT,
                    -> {
                        pageScrollBy(-1)
                    }
                }

                return true
            }
        },
    ).apply {
        // Disable long press handling so WebView can handle text selection
        setIsLongpressEnabled(false)
    }

    init {
        ttsController = TtsController(
            context = activity,
            preferences = preferences,
            scope = scope,
            callbacks = object : TtsController.Callbacks {
                override fun onInitialized(pendingRequest: TtsController.StartRequest?) {
                    when (pendingRequest) {
                        TtsController.StartRequest.NORMAL -> startTts()
                        TtsController.StartRequest.VIEWPORT -> replayPendingPointStart()
                        null -> {}
                    }
                }

                override fun getCurrentPage(): ReaderPage? = currentPage

                override fun onHighlightChunk(chunkIndex: Int, chunk: String, startOffset: Int, paragraphIndex: Int) {
                    applyTtsHighlight(chunkIndex, paragraphIndex)
                    saveTtsProgressForChunk(chunkIndex)
                }

                override fun onChunkStart(chunkIndex: Int) {
                    prefetchIfPastMidpoint(chunkIndex)
                }

                override fun onClearHighlights() {
                    clearWebViewTtsHighlight()
                }

                override fun onLastChunkDone() {
                    val nextAlreadyLoaded = preferences.novelInfiniteScroll.get() && !isPagedModeActive() &&
                        loadedChapters.getOrNull(ttsController.ttsPlaybackChapterIndex + 1) != null
                    if (nextAlreadyLoaded) {
                        unloadReadChaptersAndStartNextTts()
                    } else {
                        loadNextChapterForTts(ttsController.ttsPlaybackChapterIndex)
                    }
                }

                override fun runOnUiThread(action: () -> Unit) {
                    activity.runOnUiThread(action)
                }
            },
        )
        initWebView()
        observePreferences()

        // NovelConfig swallows the initial navigationMode emit, so this
        // listener now fires only when the user actually changes the nav-mode
        // preference. Always show the preview in that case - opening the
        // reader plainly should NOT re-pop the overlay.
        config.navigationModeChangedListener = {
            activity.binding.navigationOverlay.setNavigation(config.navigator, true)
        }
        // Initial publish so overlay reflects the configured navigator from the
        // start instead of staying on whatever the previous viewer set, but
        // without the show-on-start preview.
        activity.binding.navigationOverlay.setNavigation(config.navigator, false)
        // Brand-new-user one-shot: surface the nav layout on first reader open.
        if (config.forceNavigationOverlay && !activity.tapZonesShownInSession) {
            activity.tapZonesShownInSession = true
            activity.binding.navigationOverlay.setNavigation(config.navigator, true)
        }
    }

    private fun applyTtsHighlight(chunkIndex: Int, paragraphIndex: Int) {
        if (chunkIndex < 0 || chunkIndex >= ttsController.ttsChunks.size) return

        val highlightColor = ThemeUtils.colorToCss(preferences.novelTtsHighlightColor.get())
        val highlightTextColor = ThemeUtils.colorToCss(preferences.novelTtsHighlightTextColor.get())
        val highlightStyle = quoteForJson(preferences.novelTtsHighlightStyle.get())
        val keepInView = preferences.novelTtsKeepHighlightInView.get()

        val jsCode = """
            (function() {
                var state = window.${JS_TTS_STATE} || (window.${JS_TTS_STATE} = {});
                if (!state.styleEl) {
                    state.styleEl = document.createElement('style');
                    state.styleEl.id = '$TTS_HIGHLIGHT_STYLE_ID';
                    state.styleEl.textContent =
                        '.$TTS_HIGHLIGHT_BG_CLASS{background:var($CSS_VAR_TTS_HIGHLIGHT_BG)!important;color:var($CSS_VAR_TTS_HIGHLIGHT_TEXT)!important;border-radius:6px;padding:0 .2em;}' +
                        '.$TTS_HIGHLIGHT_UNDERLINE_CLASS{text-decoration:underline 2px var($CSS_VAR_TTS_HIGHLIGHT_BG)!important;text-underline-offset:0.2em;}' +
                        '.$TTS_HIGHLIGHT_OUTLINE_CLASS{outline:2px solid var($CSS_VAR_TTS_HIGHLIGHT_BG)!important;outline-offset:2px;border-radius:8px;padding:0 .2em;}' +
                        '$CHAPTER_TAG_NAME:has(.$TTS_HIGHLIGHT_OUTLINE_CLASS){contain:layout style;}' ;
                    document.head.appendChild(state.styleEl);
                }

                document.documentElement.style.setProperty('$CSS_VAR_TTS_HIGHLIGHT_BG', '$highlightColor');
                document.documentElement.style.setProperty('$CSS_VAR_TTS_HIGHLIGHT_TEXT', '$highlightTextColor');

                var paragraphs = $TTS_COLLECT_PARAGRAPHS_JS;

                if (state.currentEl) {
                    state.currentEl.classList.remove('$TTS_HIGHLIGHT_BG_CLASS', '$TTS_HIGHLIGHT_UNDERLINE_CLASS', '$TTS_HIGHLIGHT_OUTLINE_CLASS');
                }

                var targetIndex = Math.min(Math.max($paragraphIndex, 0), Math.max(paragraphs.length - 1, 0));
                var target = paragraphs[targetIndex];
                if (!target) {
                    state.currentEl = null;
                    return;
                }

                var style = $highlightStyle;
                if (style === 'underline') {
                    target.classList.add('$TTS_HIGHLIGHT_UNDERLINE_CLASS');
                } else if (style === 'outline') {
                    target.classList.add('$TTS_HIGHLIGHT_OUTLINE_CLASS');
                } else {
                    target.classList.add('$TTS_HIGHLIGHT_BG_CLASS');
                }

                state.currentEl = target;
                if ($keepInView) {
                    var pagedActive = window.$TSUNDOKU_OBJECT_NAME &&
                        window.$TSUNDOKU_OBJECT_NAME.runtime &&
                        window.$TSUNDOKU_OBJECT_NAME.runtime.pagingEnabled;
                    if (pagedActive && window.${JS_PAGED_GO_TO_ELEMENT}) {
                        window.${JS_PAGED_GO_TO_ELEMENT}(target);
                    } else {
                        target.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
                    }
                }
            })();
        """.trimIndent()

        evaluateJavascriptSafe(jsCode)
    }

    private fun clearWebViewTtsHighlight() {
        evaluateJavascriptSafe(
            """
            (function() {
                var state = window.${JS_TTS_STATE};
                if (state && state.currentEl) {
                    state.currentEl.classList.remove('$TTS_HIGHLIGHT_BG_CLASS', '$TTS_HIGHLIGHT_UNDERLINE_CLASS', '$TTS_HIGHLIGHT_OUTLINE_CLASS');
                    state.currentEl = null;
                }
            })();
            """.trimIndent(),
        )
    }

    // region Find in chapter (WebView path)
    //
    // Matches are located natively in JS and addressed by (paragraph index, offset within the
    // paragraph's concatenated text). All matches are highlighted through the CSS Custom
    // Highlight API when the WebView supports it; older WebViews fall back to wrapping only the
    // current match in a <span>. The search is scoped to the current chapter element so
    // infinite-scroll chapters further down the document are not searched.

    /**
     * Searches [query] in the current chapter and jumps to the first match.
     * Reports the result through [ReaderActivity.onNovelFindResult].
     */
    override fun searchInChapter(query: String) {
        val generation = ++findRequestGeneration
        val q = query.trim()
        if (q.isEmpty()) {
            clearFind()
            return
        }
        val chapterId = currentPage?.chapter?.chapter?.id ?: return
        evaluateJavascriptSafe(findEngineJs(chapterId) + "window.${JS_FIND}.prepare(${quoteForJson(q)});") { result ->
            if (generation != findRequestGeneration) return@evaluateJavascriptSafe
            val (count, _) = parseFindResult(result)
            if (count > 0) stepFind(1, generation) else activity.onNovelFindResult(0, -1)
        }
    }

    override fun findNext() = stepFind(1, ++findRequestGeneration)

    override fun findPrevious() = stepFind(-1, ++findRequestGeneration)

    override fun clearFind() {
        findRequestGeneration++
        val chapterId = currentPage?.chapter?.chapter?.id
        evaluateJavascriptSafe(
            buildString {
                if (chapterId != null) append(findEngineJs(chapterId))
                append("if (window.${JS_FIND}) { window.${JS_FIND}.clear(); }")
            },
        )
        activity.onNovelFindResult(0, -1)
    }

    private fun stepFind(dir: Int, generation: Int) {
        val chapterId = currentPage?.chapter?.chapter?.id ?: return
        evaluateJavascriptSafe(findEngineJs(chapterId) + "window.${JS_FIND}.go($dir);") { result ->
            if (generation != findRequestGeneration) return@evaluateJavascriptSafe
            parseFindResult(result).let { (total, current) ->
                if (total > 0) activity.onNovelFindResult(total, current)
            }
        }
    }

    /** Returns (total, current) from a JSON-encoded JS completion value; (-1, -1) if unusable. */
    private fun parseFindResult(result: String?): Pair<Int, Int> {
        if (result == null || result == "null") return -1 to -1
        return try {
            val obj = JSONObject(result)
            obj.optInt("count", 0) to obj.optInt("current", -1)
        } catch (_: Exception) {
            -1 to -1
        }
    }

    /**
     * The find engine, idempotently installed on window. Works against the same paragraph
     * enumeration as the TTS highlight so scrolling behaves identically (paged mode uses
     * JS_PAGED_GO_TO_ELEMENT; scroll mode uses window.scrollTo).
     */
    private fun findEngineJs(chapterId: Long): String {
        val tagName = NovelWebViewChapterMeta.CHAPTER_TAG_NAME
        val idAttr = NovelWebViewChapterMeta.CHAPTER_ID_ATTR
        return """
            (function() {
                var chapterId = '$chapterId';
                if (window.${JS_FIND}) {
                    window.${JS_FIND}.setChapter(chapterId);
                    return;
                }
                var S = window.${JS_FIND_STATE} || (window.${JS_FIND_STATE} = {
                    chapterId: null,
                    matches: [],
                    current: -1,
                    spans: [],
                    styleEl: null
                });
                S.chapterId = chapterId;

                function ensureStyle() {
                    if (S.styleEl) { return; }
                    S.styleEl = document.createElement('style');
                    S.styleEl.id = '$FIND_STYLE_ID';
                    S.styleEl.textContent =
                        '.$FIND_MATCH_CLASS{background:rgba(255,145,0,.35);border-radius:3px;}' +
                        '.$FIND_CURRENT_CLASS{background:rgba(255,145,0,.95);color:#101010;border-radius:3px;}' +
                        '::highlight($FIND_HIGHLIGHT_ALL){background-color:rgba(255,145,0,.35);}' +
                        '::highlight($FIND_HIGHLIGHT_CURRENT){background-color:rgba(255,145,0,.95);color:#101010;}';
                    document.head.appendChild(S.styleEl);
                }

                function supportsHighlights() {
                    return typeof Highlight !== 'undefined' &&
                        typeof CSS !== 'undefined' &&
                        !!CSS.highlights;
                }

                function scope() {
                    return document.querySelector('$tagName[$idAttr="' + S.chapterId + '"]') || document.body;
                }

                function paragraphs(root) {
                    var sel = 'p, li, blockquote, h1, h2, h3, h4, h5, h6, pre';
                    var list = Array.prototype.slice.call(root.querySelectorAll(sel)).filter(function(el) {
                        return !!(el.innerText && el.innerText.trim().length);
                    });
                    return list.filter(function(el) {
                        for (var parent = el.parentElement; parent && parent !== root; parent = parent.parentElement) {
                            if (parent.matches && parent.matches(sel)) { return false; }
                        }
                        return true;
                    });
                }

                function searchBlocks(root) {
                    var elements = paragraphs(root);
                    var nodes = textNodes(root);
                    var blocks = [];
                    for (var ni = 0; ni < nodes.length; ni++) {
                        var node = nodes[ni];
                        var owner = null;
                        for (var ei = 0; ei < elements.length; ei++) {
                            if (elements[ei].contains(node)) {
                                owner = elements[ei];
                                break;
                            }
                        }
                        if (!owner) {
                            owner = node;
                            for (var parent = node.parentElement; parent && parent !== root; parent = parent.parentElement) {
                                owner = parent;
                            }
                        }
                        var block = null;
                        for (var bi = 0; bi < blocks.length; bi++) {
                            if (blocks[bi].owner === owner) {
                                block = blocks[bi];
                                break;
                            }
                        }
                        if (!block) {
                            blocks.push({
                                owner: owner,
                                nodes: []
                            });
                            block = blocks[blocks.length - 1];
                        }
                        block.nodes.push(node);
                    }
                    return blocks;
                }

                function textNodes(root) {
                    var out = [];
                    var w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
                        acceptNode: function(n) {
                            var p = n.parentNode;
                            if (!p || p.nodeName === 'SCRIPT' || p.nodeName === 'STYLE') {
                                return NodeFilter.FILTER_REJECT;
                            }
                            return NodeFilter.FILTER_ACCEPT;
                        }
                    });
                    while (w.nextNode()) { out.push(w.currentNode); }
                    return out;
                }

                function clearFallbackSpans() {
                    S.spans.forEach(function(s) {
                        if (s.parentNode) { s.replaceWith(document.createTextNode(s.textContent)); }
                    });
                    S.spans = [];
                }

                function clearHighlights() {
                    if (!supportsHighlights()) { return; }
                    CSS.highlights.delete('$FIND_HIGHLIGHT_ALL');
                    CSS.highlights.delete('$FIND_HIGHLIGHT_CURRENT');
                }

                function rangeFor(nodes, offset, len) {
                    var startNode = null;
                    var startOffset = 0;
                    var endNode = null;
                    var endOffset = 0;
                    var acc = 0;
                    var endPos = offset + len;
                    for (var i = 0; i < nodes.length; i++) {
                        var data = nodes[i].data;
                        var nodeStart = acc;
                        var nodeEnd = acc + data.length;
                        if (!startNode && offset >= nodeStart && offset <= nodeEnd) {
                            startNode = nodes[i];
                            startOffset = offset - nodeStart;
                        }
                        if (!endNode && endPos >= nodeStart && endPos <= nodeEnd) {
                            endNode = nodes[i];
                            endOffset = endPos - nodeStart;
                        }
                        acc = nodeEnd;
                        if (startNode && endNode) { break; }
                    }
                    if (!startNode || !endNode) { return null; }
                    try {
                        var range = document.createRange();
                        range.setStart(startNode, startOffset);
                        range.setEnd(endNode, endOffset);
                        return range;
                    } catch (e) {
                        return null;
                    }
                }

                function applyHighlights() {
                    if (!supportsHighlights()) { return false; }
                    clearHighlights();
                    var all = new Highlight();
                    for (var i = 0; i < S.matches.length; i++) {
                        if (S.matches[i].range) { all.add(S.matches[i].range); }
                    }
                    CSS.highlights.set('$FIND_HIGHLIGHT_ALL', all);
                    var current = S.matches[S.current];
                    if (current && current.range) {
                        var cur = new Highlight();
                        cur.add(current.range);
                        CSS.highlights.set('$FIND_HIGHLIGHT_CURRENT', cur);
                    }
                    return true;
                }

                function escapeRegExp(value) {
                    return value.replace(/[.*+?^$()|[\]\\]/g, '\\$&');
                }

                function prepare(q) {
                    ensureStyle();
                    clearFallbackSpans();
                    clearHighlights();
                    S.current = -1;
                    S.matches = [];
                    if (!q) { return { count: 0, current: -1 }; }

                    // A case-insensitive regex returns the real match length, so Unicode case
                    // folding (which can change string length) cannot shift later offsets.
                    var re = new RegExp(escapeRegExp(q), 'gi');
                    var blocks = searchBlocks(scope());
                    for (var pi = 0; pi < blocks.length; pi++) {
                        var nodes = blocks[pi].nodes;
                        var full = '';
                        for (var ni = 0; ni < nodes.length; ni++) { full += nodes[ni].data; }
                        var match;
                        while ((match = re.exec(full)) !== null) {
                            S.matches.push({
                                para: pi,
                                offset: match.index,
                                len: match[0].length,
                                range: rangeFor(nodes, match.index, match[0].length)
                            });
                            if (match[0].length === 0) { re.lastIndex++; }
                        }
                    }
                    return { count: S.matches.length, current: -1 };
                }

                function wrapCurrent() {
                    var m = S.matches[S.current];
                    if (!m) { return null; }
                    var block = searchBlocks(scope())[m.para];
                    if (!block) { return null; }
                    var acc = 0;
                    var firstSpan = null;
                    var nodes = block.nodes;
                    for (var ni = 0; ni < nodes.length; ni++) {
                        var node = nodes[ni];
                        var len = node.data.length;
                        var localStart = Math.max(0, m.offset - acc);
                        var localEnd = Math.min(len, m.offset + m.len - acc);
                        if (localEnd > localStart) {
                            var selected = node;
                            if (localEnd < len) { selected.splitText(localEnd); }
                            if (localStart > 0) { selected = selected.splitText(localStart); }
                            var span = document.createElement('span');
                            span.className = '$FIND_MATCH_CLASS $FIND_CURRENT_CLASS';
                            selected.parentNode.replaceChild(span, selected);
                            span.appendChild(selected);
                            S.spans.push(span);
                            if (!firstSpan) { firstSpan = span; }
                        }
                        acc += len;
                    }
                    return firstSpan;
                }

                function scrollToEl(el) {
                    var T = window.$TSUNDOKU_OBJECT_NAME;
                    if (T && T.runtime && T.runtime.pagingEnabled && window.${JS_PAGED_GO_TO_ELEMENT}) {
                        window.${JS_PAGED_GO_TO_ELEMENT}(el);
                    } else {
                        el.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
                    }
                }

                function scrollToRange(range) {
                    var T = window.$TSUNDOKU_OBJECT_NAME;
                    var el = range.startContainer.parentElement || range.startContainer.parentNode;
                    if (T && T.runtime && T.runtime.pagingEnabled && window.${JS_PAGED_GO_TO_ELEMENT} && el) {
                        window.${JS_PAGED_GO_TO_ELEMENT}(el);
                        return;
                    }
                    var rect = range.getBoundingClientRect();
                    var top = rect.top + (window.pageYOffset || document.documentElement.scrollTop) -
                        (window.innerHeight / 2);
                    window.scrollTo({ top: Math.max(0, top), behavior: 'smooth' });
                }

                function go(dir) {
                    ensureStyle();
                    var count = S.matches.length;
                    if (!count) { return { count: 0, current: -1 }; }
                    var cur = S.current;
                    S.current = cur === -1
                        ? (dir > 0 ? 0 : count - 1)
                        : (((cur + dir) % count) + count) % count;

                    if (applyHighlights()) {
                        var m = S.matches[S.current];
                        if (m && m.range) { scrollToRange(m.range); }
                    } else {
                        clearFallbackSpans();
                        var span = wrapCurrent();
                        if (span) { scrollToEl(span); }
                    }
                    return { count: count, current: S.current };
                }

                function clearAll() {
                    clearFallbackSpans();
                    clearHighlights();
                    S.matches = [];
                    S.current = -1;
                    if (S.styleEl && S.styleEl.parentNode) { S.styleEl.remove(); }
                    S.styleEl = null;
                }

                function setChapter(id) {
                    if (S.chapterId === id) { return; }
                    S.chapterId = id;
                    clearFallbackSpans();
                    clearHighlights();
                    S.matches = [];
                    S.current = -1;
                }

                window.${JS_FIND} = { setChapter: setChapter, prepare: prepare, go: go, clear: clearAll };
            })();
        """.trimIndent()
    }
    // endregion

    private fun loadNextChapterForTts(_anchorChapterIndex: Int = ttsController.ttsPlaybackChapterIndex) {
        logcat(LogPriority.DEBUG) {
            "TTS (WebView): Auto-loading next chapter ts=${System.currentTimeMillis()} ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex} ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
        }

        val generation = ttsStopGeneration
        scope.launch {
            // Paged mode never appends into the DOM (see loadNextChapter()'s JS-interface guard) -
            // always fall through to the full chapter-switch handoff below, same as infinite
            // scroll being off.
            if (preferences.novelInfiniteScroll.get() && !isPagedModeActive()) {
                // TTS owns the chapter transition here; suppress the visible "Loading…"
                // banner so it doesn't flash while the cache hits (or the fresh fetch
                // runs in the background). Errors still surface via showInlineError.
                // 30 s hard cap: if the fetch stalls (e.g. no-timeout HTTP client),
                // stop TTS rather than leaving isTtsAutoPlay stuck true indefinitely.
                val appended = withTimeoutOrNull(30_000L) { appendNextChapterIfAvailable(silent = true) }
                if (generation != ttsStopGeneration) return@launch
                if (appended == true) {
                    // Drive the handoff directly instead of waiting on a JS callback +
                    // watchdog timer. The DOM append and the unload-and-start JS are queued
                    // on the WebView in order, and evaluateJavascript completion fires even
                    // when the activity is backgrounded (requestAnimationFrame does not), so
                    // the next chapter starts reliably during background TTS.
                    unloadReadChaptersAndStartNextTts()
                } else {
                    // Nothing appended (end of novel or fetch failure): no callback will ever
                    // come, so stop here instead of hanging with isTtsAutoPlay stuck true.
                    stopTts()
                }
            } else {
                val chapters = currentChapters ?: return@launch
                if (chapters.nextChapter == null) {
                    // End of novel: stop so the background service tears down instead of
                    // lingering with isTtsAutoPlay stuck true.
                    stopTts()
                    return@launch
                }
                // Use a viewer-owned flag so ttsController.stop() (called from setChapters)
                // cannot clear it before onPageFinished fires.
                pendingTtsAutoStartOnLoad = true
                // Must NOT use activity.loadNextChapter(): stopNovelTtsForManualNav() →
                // stopTts() clears pendingTtsAutoStartOnLoad, so playback never resumes.
                activity.loadNextChapterForTtsHandoff()
            }
        }
    }

    /**
     * Remove all chapters already read (0..ttsPlaybackChapterIndex) from the DOM and Kotlin state,
     * then start TTS fresh from the beginning of the next chapter. Used in inf-scroll mode when
     * TTS finishes the last chunk and the next chapter is already appended to the DOM - avoids the
     * unreliable scroll-based viewport handoff entirely.
     */
    private fun ttsNextChapterLoaded(): Boolean =
        loadedChapters.getOrNull(ttsController.ttsPlaybackChapterIndex + 1) != null

    private fun unloadReadChaptersAndStartNextTts(generation: Int = ttsStopGeneration) {
        val currentIdx = ttsController.ttsPlaybackChapterIndex
        val nextIdx = currentIdx + 1
        val nextChapter = loadedChapters.getOrNull(nextIdx) ?: return
        val nextChapterId = nextChapter.chapter.id ?: return

        // Collect IDs of all chapters up to the current one (using the ordered
        // list, not the id set, to guarantee declaration order).
        val idsToRemove = loadedChapters.take(nextIdx).mapNotNull { it.chapter.id }

        logcat(LogPriority.DEBUG) {
            "TTS (WebView): Unloading ${idsToRemove.size} chapter(s) from DOM before starting next ($nextChapterId)"
        }

        val idsJsonArray = idsToRemove.joinToString(",") { "\"$it\"" }
        val js = """
            (function() {
                var ids = [$idsJsonArray];
                ids.forEach(function(id) {
                    var el = document.querySelector('$CHAPTER_TAG_NAME[$CHAPTER_ID_ATTR="' + id + '"]');
                    var div = document.querySelector('.$CHAPTER_DIVIDER_CLASS[$CHAPTER_ID_ATTR="' + id + '"]');
                    if (el) el.remove();
                    if (div) div.remove();
                });
                // scrollTo(0,0) BEFORE updateChapterBoundaries so boundary callbacks
                // report 0% progress instead of a stale scroll position from the old content.
                window.scrollTo(0, 0);
                if (typeof window.$JS_UPDATE_CHAPTER_BOUNDARIES === 'function') window.$JS_UPDATE_CHAPTER_BOUNDARIES();
            })();
        """.trimIndent()

        evaluateJavascriptSafe(js) {
            chapterQueue.removeFirstN(nextIdx)
            currentChapterIndex = 0

            nextChapter.pages?.firstOrNull()?.let { page ->
                currentPage = page
                activity.viewModel.setNovelVisibleChapter(nextChapter.chapter)
                activity.onPageSelected(page)
                activity.onNovelProgressChanged(0f)
            }

            clearWebViewTtsHighlight()
            // The DOM already dropped the read chapters, so the state above follows it either way; only
            // playback waits on whether TTS was stopped meanwhile.
            if (generation == ttsStopGeneration) startTts()
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun initWebView() {
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                // Remove blocksDescendants from reader_activity.xml's viewer_container parent
                // so the WebView can actually receive text input focus.
                (container.parent as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            override fun onViewDetachedFromWindow(v: View) {}
        }.also(container::addOnAttachStateChangeListener)

        webView = object : WebView(activity) {
            override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
                if (!preferences.novelTextSelectable.get() || callback == null) {
                    return super.startActionMode(callback, type)
                }
                // Preserve Callback2 so the floating toolbar anchors correctly to the selection
                val wrapped = if (callback is ActionMode.Callback2) {
                    object : ActionMode.Callback2() {
                        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                            val result = callback.onCreateActionMode(mode, menu)
                            menu.add(
                                Menu.NONE,
                                REMEMBER_MENU_ITEM_ID,
                                Menu.NONE,
                                activity.stringResource(TDMR.strings.action_remember),
                            )
                                .setIcon(android.R.drawable.ic_menu_save)
                                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                            return result
                        }
                        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean =
                            callback.onPrepareActionMode(mode, menu)
                        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                            if (item.itemId == REMEMBER_MENU_ITEM_ID) {
                                onRememberSelectedText(mode) // pass mode in
                                return true
                            }
                            return callback.onActionItemClicked(mode, item)
                        }
                        override fun onDestroyActionMode(mode: ActionMode) =
                            callback.onDestroyActionMode(mode)

                        // Forward the content rect so the toolbar floats near the selection
                        override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) =
                            callback.onGetContentRect(mode, view, outRect)
                    }
                } else {
                    object : ActionMode.Callback {
                        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                            val result = callback.onCreateActionMode(mode, menu)
                            menu.add(
                                Menu.NONE,
                                REMEMBER_MENU_ITEM_ID,
                                Menu.NONE,
                                activity.stringResource(TDMR.strings.action_remember),
                            )
                                .setIcon(android.R.drawable.ic_menu_save)
                                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                            return result
                        }
                        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean =
                            callback.onPrepareActionMode(mode, menu)
                        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                            if (item.itemId == REMEMBER_MENU_ITEM_ID) {
                                onRememberSelectedText()
                                mode.finish()
                                return true
                            }
                            return callback.onActionItemClicked(mode, item)
                        }
                        override fun onDestroyActionMode(mode: ActionMode) =
                            callback.onDestroyActionMode(mode)
                    }
                }
                return super.startActionMode(wrapped, type)
            }
        }.apply {
            isFocusable = true
            isFocusableInTouchMode = true
            if (preferences.novelTextSelectable.get() &&
                preferences.novelForceDictionaryAction.get() &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            ) {
                setTextClassifier(ContextMenuUtils.createDictionaryTextClassifier(activity))
            }
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_DEFAULT
                val shouldBlock = preferences.novelBlockMedia.get()
                blockNetworkImage = shouldBlock
                loadsImagesAutomatically = !shouldBlock
            }

            webViewClient = object : WebViewClient() {
                // Tapped links never navigate the reader away from the chapter.
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                ): Boolean {
                    if (request == null || !request.isForMainFrame || !request.hasGesture()) return false
                    // Tapped links never navigate the reader away from the chapter.
                    val url = request.url
                    if (url.scheme == "http" || url.scheme == "https") openLink(url.toString())
                    return true
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                ): android.webkit.WebResourceResponse? {
                    val url = request?.url?.toString() ?: return null
                    styler.interceptFont(url)?.let { return it }
                    interceptStorageAsset(url)?.let { return it }
                    val fallbackChapterId =
                        currentPage?.chapter?.chapter?.id ?: currentChapters?.currChapter?.chapter?.id
                    val fallbackLoader = activity.viewModel.state.value.viewerChapters?.currChapter?.pageLoader
                    // Chapter assets are served under the reserved domain, so they're looked up before its 404.
                    imageCache.intercept(url, fallbackChapterId, fallbackLoader)?.let { return it }
                    if (url.startsWith(NovelWebViewImageCache.ASSET_URL_PREFIX) ||
                        url.startsWith(NovelWebViewHosts.LOCAL_BASE_URL)
                    ) {
                        imageErrors[url] = activity.stringResource(TDMR.strings.novel_image_missing_file)
                    }
                    if (NovelWebViewHosts.isReserved(url)) return emptyNotFound()
                    interceptRemoteImage(url, request)?.let { return it }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    hideLoadingIndicator()

                    // The error page is a fresh document; re-arm autoscroll before the real-chapter
                    // gate below, which the error load (docState=ERROR, not LOADING_REAL) would skip.
                    if (rearmAutoScrollOnErrorPage) {
                        rearmAutoScrollOnErrorPage = false
                        if (isAutoScrolling) startAutoScroll()
                    }

                    // Loading/error loads also fire onPageFinished(about:blank), and some WebView
                    // builds fire twice per navigation; gate the whole body so scripts/snippets
                    // inject only on the first genuine chapter load.
                    if (docState != DocState.LOADING_REAL) return
                    docState = DocState.READY
                    pagedChapterSwitchPending = false

                    styler.injectScript(beforeSnippets = ::injectNarrationScript) { buildTsundokuScript() }
                    styler.injectScrollTracking()
                    loadedDocumentIsPaged = isPagedModeActive()
                    if (loadedDocumentIsPaged) styler.injectPagedReader()
                    // Fresh DOM lost the CSS_VAR_SAFE_* vars and menuVisible flag; re-apply them.
                    pushReaderChrome()
                    // A fresh document also lost the TTS detection fix flag; re-apply it before
                    // any paragraph collection can run.
                    pushTtsDetectionFixFlag()
                    styler.injectFragmentLinks()
                    narration.onChapterReady(
                        chapterUrl = getCurrentTsundokuChapter()?.chapter?.url,
                        chapterId = getCurrentTsundokuChapter()?.chapter?.id,
                        narrationBlocked = activity.isTranslationEnabled(),
                    )
                    restoreScrollPosition()
                    revealPendingLinkAnchor()
                    // Nothing to restore: the position is already final.
                    if (!isRestoringScroll) resumeTtsIfPending()
                    syncShortChapterProgressIfNeeded()
                    // Paged mode's own edge-swipe chevron replaces this button; it would also
                    // render inert here anyway since paged-reader.js already moved body's content
                    // into the page container by this point, leaving the button appended outside
                    // it and clipped by body's paged overflow:hidden.
                    if (!preferences.novelInfiniteScroll.get() && !isPagedModeActive()) {
                        styler.injectNextChapterButton(currentChapters?.nextChapter != null)
                    }
                    if (isEditingMode) {
                        toggleEditMode(true)
                    }
                    // Real content rendered (docState = READY above); TTS may now read the body.
                    dispatchLoadingChapter(false)
                    if (pendingTtsAutoStartOnLoad) {
                        pendingTtsAutoStartOnLoad = false
                        startTts()
                    }
                    ttsController.pendingStartRequest?.let { request ->
                        ttsController.pendingStartRequest = null
                        when (request) {
                            TtsController.StartRequest.NORMAL -> startTts()
                            TtsController.StartRequest.VIEWPORT -> replayPendingPointStart()
                        }
                    }
                    // A full reload replaces window, dropping the autoscroll rAF loop; re-arm it
                    // on the new document so autoscroll survives a non-inf-scroll chapter change.
                    if (isAutoScrolling) startAutoScroll()
                }
            }

            if (preferences.novelWebViewDevTools.get()) {
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                        val level = consoleMessage.messageLevel()
                        val shouldToast = level == ConsoleMessage.MessageLevel.LOG ||
                            level == ConsoleMessage.MessageLevel.WARNING ||
                            level == ConsoleMessage.MessageLevel.ERROR
                        if (shouldToast && preferences.novelConsoleErrorToast.get()) {
                            activity.toast(consoleMessage.message().take(120))
                        }
                        return true
                    }

                    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                        if (activity.isFinishing || activity.isDestroyed) {
                            result.cancel()
                            return true
                        }
                        activeJsDialog = AlertDialog.Builder(activity)
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                            .setOnCancelListener { result.cancel() }
                            .setOnDismissListener { activeJsDialog = null }
                            .show()
                        return true
                    }

                    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                        if (activity.isFinishing || activity.isDestroyed) {
                            result.cancel()
                            return true
                        }
                        activeJsDialog = AlertDialog.Builder(activity)
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
                            .setOnCancelListener { result.cancel() }
                            .setOnDismissListener { activeJsDialog = null }
                            .show()
                        return true
                    }

                    override fun onJsPrompt(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        defaultValue: String?,
                        result: JsPromptResult,
                    ): Boolean {
                        if (activity.isFinishing || activity.isDestroyed) {
                            result.cancel()
                            return true
                        }
                        val input = EditText(activity).apply { setText(defaultValue.orEmpty()) }
                        activeJsDialog = AlertDialog.Builder(activity)
                            .setMessage(message)
                            .setView(input)
                            .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm(input.text.toString()) }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
                            .setOnCancelListener { result.cancel() }
                            .setOnDismissListener { activeJsDialog = null }
                            .show()
                        return true
                    }

                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?,
                    ): Boolean {
                        if (filePathCallback == null || fileChooserParams == null) return false
                        return activity.launchWebViewFileChooser(filePathCallback, fileChooserParams)
                    }
                }
            }

            addJavascriptInterface(this@NovelWebViewViewer.WebViewInterface(), "Android")

            isLongClickable = true

            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP) lastTouchUpUptime = SystemClock.uptimeMillis()
                if (isPagedModeActive() && preferences.novelPagedSwipeEnabled.get() && !isEditingMode) {
                    handlePagedDragTouch(event, view.width)
                }
                gestureDetector.onTouchEvent(event)
                false
            }
        }

        // Construct the styler now that `webView` has been assigned. Doing this
        // here (instead of as a `by lazy { … }` initializer that referenced
        // `webView`) avoids the "lateinit property webView has not been
        // initialized" crash that fired when the lazy initializer ran from
        // inside the WebView's `.apply { }` block during construction.
        styler = NovelWebViewStyler(
            activity = activity,
            preferences = preferences,
            webView = webView,
            container = container,
            evaluateJs = { js -> evaluateJavascriptSafe(js, null) },
        )
        styler.applyScrollbarSettings()
        scope.launch {
            merge(
                preferences.novelHideWebViewScrollbar.changes().drop(1),
                preferences.novelShowProgressSlider.changes().drop(1),
            ).collect { styler.applyScrollbarSettings() }
        }

        val (finalBgColor, _) = getThemeColors(preferences.novelTheme.get())
        webView.setBackgroundColor(finalBgColor)
        container.setBackgroundColor(finalBgColor)

        container.addView(webView, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }

    private fun observePreferences() {
        NovelWebViewPreferenceObserver(
            preferences = preferences,
            scope = scope,
            onStyleChanged = { keepPosition ->
                val paged = isPagedModeActive()
                styler.injectStyles(keepPosition = keepPosition && !paged)
                if (paged) {
                    evaluateJavascriptSafe("if (window.${JS_PAGED_REPAGINATE}) window.${JS_PAGED_REPAGINATE}();")
                }
            },
            onScriptChanged = {
                val isAppend = preferences.novelInfiniteScroll.get() && loadedChapterIds.size > 1
                styler.injectScript(isAppend = isAppend, reapplyChangedOnly = true) { buildTsundokuScript() }
            },
            onChapterReloadRequested = {
                // Force a full pipeline re-run so the new prefs take effect.
                // Plain setChapters() would no-op on an already-loaded chapter.
                reloadChapter()
            },
            onBlockMediaChanged = { blockMedia ->
                webView.settings.apply {
                    blockNetworkImage = blockMedia
                    loadsImagesAutomatically = !blockMedia
                }
                // A plain WebView reload never reaches the real-chapter path that installs the reader
                // scripts, fragment links and saved position.
                // A second reload before the restore finds TTS already stopped, so the earlier intent is kept.
                val resumeTts = resumeTtsAfterRestore || (ttsController.isTtsAutoPlay && !ttsController.isPaused())
                val pausedChapterId = ttsController.ttsPlaybackChapterId.takeIf { ttsController.isPaused() }
                keepPausedTtsOnReload = pausedChapterId != null &&
                    pausedChapterId == activity.viewModel.state.value.viewerChapters?.currChapter?.chapter?.id
                try {
                    reloadChapter()
                } finally {
                    // The reload leaves only this chapter queued
                    if (keepPausedTtsOnReload) {
                        ttsController.shiftPlaybackChapterIndex(
                            ttsController.ttsPlaybackChapterIndex - currentChapterIndex,
                        )
                    }
                    keepPausedTtsOnReload = false
                }
                // The reload stops TTS; it picks up again once the saved position is back on screen.
                resumeTtsAfterRestore = resumeTts
            },
            onTtsSettingsChanged = {
                if (ttsController.ttsInitialized) ttsController.applySettings()
                narration.onSpeedPreferenceChanged()
            },
            onTtsImageModeChanged = ::restartTtsForImageModeChange,
            onTtsDetectionFixChanged = ::restartTtsForDetectionFixChange,
            onPagedDragCommitPercentChanged = { percent ->
                val fraction = percent / 100.0
                evaluateJavascriptSafe(
                    "if (window.$TSUNDOKU_OBJECT_NAME && window.$TSUNDOKU_OBJECT_NAME.actions && " +
                        "window.$TSUNDOKU_OBJECT_NAME.actions.setPagedConfig) " +
                        "window.$TSUNDOKU_OBJECT_NAME.actions.setPagedConfig(" +
                        "{dragCommitFraction: $fraction, edgeCommitFraction: $fraction});",
                )
            },
        ).observe()
    }

    private fun restoreScrollPosition() {
        val page = currentPage ?: run {
            isRestoringScroll = false
            return
        }
        val opensAtLink = pendingLinkAnchor?.chapterId == page.chapter.chapter.id
        val jumpProgress = if (opensAtLink) null else activity.viewModel.takeJumpProgress(page.chapter)
        val savedProgress = jumpProgress ?: page.chapter.chapter.lastPageRead
        val isRead = page.chapter.chapter.read

        val shouldRestore = if (opensAtLink) {
            false
        } else if (jumpProgress != null) {
            true
        } else if (!isRead) {
            savedProgress > 0 && savedProgress <= 100
        } else {
            libraryPreferences.novelReadProgress100.get() && savedProgress > 0 && savedProgress <= 100
        }
        if (shouldRestore) {
            val progress = savedProgress / 100f
            lastSavedProgress = progress
            activity.onNovelProgressChanged(progress)
            isRestoringScroll = true
            val token = ++scrollRestoreToken

            if (isPagedModeActive()) {
                evaluateJavascriptSafe(
                    "if (window.${JS_PAGED_RESTORE_RATIO}) window.${JS_PAGED_RESTORE_RATIO}($progress, $token);",
                )
                webView.postDelayed({ liftRestoreGuard(token) }, 3000)
                return
            }

            // Apply the saved ratio once the content has a scrollable range: immediately if laid
            // out, else a ResizeObserver waits for the body height. onScrollRestoreComplete lifts
            // the guard when done.
            val js = """
                (function() {
                    var target = $progress;
                    var token = $token;
                    function range() {
                        var docHeight = Math.max(
                            document.documentElement.scrollHeight,
                            document.body ? document.body.scrollHeight : 0
                        );
                        var viewport = window.innerHeight || document.documentElement.clientHeight;
                        return docHeight - viewport;
                    }
                    function done() {
                        if (window.Android && window.Android.onScrollRestoreComplete) {
                            window.Android.onScrollRestoreComplete(token);
                        }
                    }
                    function apply() {
                        var r = range();
                        if (r > 0) { window.scrollTo(0, r * target); return true; }
                        return false;
                    }
                    if (apply()) {
                        requestAnimationFrame(function() { apply(); done(); });
                        return;
                    }
                    // Short chapter fits the viewport: finish now, keep observing for a late reflow.
                    if (typeof ResizeObserver === 'function' && document.body) {
                        var ro = new ResizeObserver(function() {
                            if (apply()) {
                                ro.disconnect();
                                requestAnimationFrame(function() { apply(); });
                            }
                        });
                        ro.observe(document.body);
                    }
                    requestAnimationFrame(function() { done(); });
                })();
            """
            evaluateJavascriptSafe(js)
            webView.postDelayed({ liftRestoreGuard(token) }, 3000)
        } else {
            isRestoringScroll = true
            val token = ++scrollRestoreToken
            lastSavedProgress = 0f
            activity.onNovelProgressChanged(0f)
            if (isPagedModeActive()) {
                evaluateJavascriptSafe(
                    "if (window.${JS_PAGED_RESTORE_RATIO}) window.${JS_PAGED_RESTORE_RATIO}(0, $token);",
                )
                webView.postDelayed({ liftRestoreGuard(token) }, 3000)
                return
            }
            webView.scrollTo(0, 0)
            // Hold the guard past the scrollTo(0,0) settle so it can't persist 0 over a read chapter.
            webView.postDelayed({ liftRestoreGuard(token) }, 300)
        }
    }

    private fun getThemeColors(theme: String): Pair<Int, Int> =
        ThemeUtils.getThemeColors(activity, preferences, theme)

    override fun destroy() {
        if (isDestroyed) return
        // Only persist if real progress exists. lastSavedProgress starts at 0 and stays 0
        // until onPageFinished restores or the user scrolls. Saving 0 here on an early
        // teardown (orientation lock recreates the activity before restore runs) would
        // wipe the chapter's saved progress.
        if (lastSavedProgress > 0f && !awaitingFirstScrollSample) saveProgress()

        ttsController.destroy()
        narration.release()
        imageCache.clear()

        isDestroyed = true

        scope.cancel()

        attachListener?.let(container::removeOnAttachStateChangeListener)
        attachListener = null

        // cancel(), not dismiss(): dismiss() skips the OnCancelListener, so the pending
        // JsResult/JsPromptResult would never resolve and the WebView's JS thread stays blocked.
        try {
            activeJsDialog?.cancel()
        } catch (e: Throwable) {
            logcat(LogPriority.WARN) { "Failed to cancel active JS dialog during destroy (${e.message})" }
        }
        activeJsDialog = null

        container.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.removeJavascriptInterface("Android")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = null
        webView.destroy()
    }

    private fun evaluateJavascriptSafe(js: String, callback: ((String) -> Unit)? = null) {
        if (isDestroyed) return
        activity.runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            try {
                webView.evaluateJavascript(js, callback)
            } catch (t: Throwable) {
                // WebView may already be destroyed; avoid crashing.
                logcat(LogPriority.WARN) { "NovelWebViewViewer: evaluateJavascript ignored (${t.message})" }
            }
        }
    }

    /**
     * Persist the latest live progress immediately. The JS debounce timer can be throttled while
     * the WebView is backgrounded, so the activity's onPause calls this to avoid losing the tail.
     */
    override fun flushProgress() {
        if (awaitingFirstScrollSample) return
        if (lastSavedProgress > 0f && NovelProgress.progressToPercent(lastSavedProgress) != lastPersistedPercent) {
            saveProgress()
        }
    }

    private var lastPersistedPercent = -1

    private fun saveProgress() {
        currentPage?.let { page ->
            val progressValue = NovelProgress.progressToPercent(lastSavedProgress)
            lastPersistedPercent = progressValue
            // Paged mode's reports are always a deliberate page-turn ratio, never a relayout
            // blip, so a legitimate single-page-back turn in a short chapter isn't rejected by
            // the backward-jump guard the way a spurious continuous-scroll 0% would be. The
            // allowance is sized to exactly one page (never more), not an unconditional bypass -
            // an actual spurious backward report in paged mode should still be caught.
            // Uses lastKnownPagedPageCount, not the ViewModel's novelPageCount: the latter is
            // zeroed synchronously by resetNovelPageInfoIfPaged() the moment a chapter switch
            // starts, before the outgoing chapter's WebView can be guaranteed done reporting -
            // reading it here would size a straggler's allowance off 0 (falling through to the
            // stricter 10% default) instead of the outgoing chapter's own page count.
            val pageCount = lastKnownPagedPageCount
            val backwardJumpAllowance = if (isPagedModeActive() && pageCount > 1) {
                ceil(100.0 / pageCount).toInt()
            } else {
                10
            }
            activity.saveNovelProgress(page, progressValue, backwardJumpAllowance)
            logcat(LogPriority.DEBUG) { "NovelWebViewViewer: Saving progress $progressValue%" }
        }
    }

    /**
     * Persists progress for the chapter currently being spoken by TTS based on
     * chunk index. The scroll-based save path does not fire when the activity
     * is in the background (no JS scroll events make it back through the
     * bridge while paused), so TTS sessions running under the foreground
     * service would lose progress until the user returns.
     */
    private var lastSavedTtsChunkIndex: Int = -1
    private var pageNarrationPlayToken = 0
    private var lastSavedNarrationPar: Pair<Long, Int>? = null
    private var narrationSaveInFlight: Pair<Long, Int>? = null
    private var narrationSaveSeq = 0
    private var narrationOwnsLoadingLatch = false

    private fun invalidateStoppedNarrationSaves() {
        if (narration.sessionActive) return
        narrationSaveSeq++
        lastSavedNarrationPar = null
        narrationSaveInFlight = null
    }

    private fun saveNarrationProgress() {
        if (!narration.sessionActive) return
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            // The scroll bridge saves foreground positions; a foreground seek must not widen a later background save.
            narration.seekGrant.clear()
            return
        }
        val chapterId = narration.boundChapterId ?: return
        val par = narration.knownPar ?: return
        if (narration.overlayParCount <= 0) return
        val fragment = narration.currentFragmentId.orEmpty()
        val key = chapterId to par
        if (narrationSaveInFlight == key) return
        // A deliberate seek retries its checkpoint even when an earlier save of that par was rejected.
        if (lastSavedNarrationPar == key && !narration.seekGrant.has(chapterId)) {
            narrationSaveInFlight = null
            narrationSaveSeq++
            return
        }
        val page = loadedChapters.firstOrNull { it.chapter.id == chapterId }?.pages?.firstOrNull() ?: return
        narrationSaveInFlight = key
        val seq = ++narrationSaveSeq
        evaluateJavascriptSafe(
            "($NARRATION_SCROLL_RATIO_JS)(${JSONObject.quote(fragment)}, $chapterId, ${isPagedModeActive()});",
        ) { raw ->
            if (narrationSaveInFlight == key) narrationSaveInFlight = null
            if (seq != narrationSaveSeq || !narration.sessionActive) return@evaluateJavascriptSafe
            val ratio = unescapeJsResult(raw).toFloatOrNull() ?: return@evaluateJavascriptSafe
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@evaluateJavascriptSafe
            lastSavedNarrationPar = key
            val allowance = if (narration.seekGrant.take(chapterId)) 100 else 10
            activity.saveNovelProgress(page, NovelProgress.progressToPercent(ratio), allowance)
        }
    }

    private fun saveTtsProgressForChunk(chunkIndex: Int) {
        // Foreground: the per-chapter scroll bridge (onScrollProgress) owns progress and the slider.
        // WebView TTS extracts the whole loaded (multi-chapter) body, so its chunk% is document-wide,
        // not per-chapter, it would misattribute the visible chapter's position. Persist from TTS
        // only when backgrounded, where the JS scroll bridge is paused and this is the sole source.
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (chunkIndex == lastSavedTtsChunkIndex) return
        lastSavedTtsChunkIndex = chunkIndex
        val total = ttsController.ttsChunks.size
        if (total <= 0) return
        val chapterIdx = ttsController.ttsPlaybackChapterIndex
        val chapter = loadedChapters.getOrNull(chapterIdx) ?: return
        val page = chapter.pages?.firstOrNull() ?: return
        val percent = (((chunkIndex + 1) * 100f) / total).toInt().coerceIn(0, 100)
        activity.saveNovelProgress(page, percent)
    }

    private fun shouldAutoMarkShortChapter(page: ReaderPage?): Boolean {
        if (!preferences.novelMarkShortChapterAsRead.get()) return false
        val chapter = page?.chapter?.chapter ?: return false
        // A search jump sets last_page_read to the match, but a chapter that fits on screen is still read whole.
        return !chapter.read && (chapter.lastPageRead <= 0 || activity.viewModel.isSearchJumpChapter(chapter.id))
    }

    private fun syncShortChapterProgressIfNeeded() {
        val page = currentPage ?: return
        if (!shouldAutoMarkShortChapter(page)) return
        if (page.status != Page.State.Ready || page.text.isNullOrBlank()) return

        val isPaged = isPagedModeActive()
        evaluateJavascriptSafe(
            """
            (function() {
                function checkIfShortChapter() {
                    if ($isPaged) {
                        // Paged mode never has scroll room (docHeight - viewport is always ~0),
                        // so "short" means "fits on one page" instead. Require p.restored: before
                        // that, pageCount still holds its unmeasured default of 1.
                        var pd = window.${JS_PAGED};
                        return !!(pd && pd.restored && typeof pd.pageCount === 'number' && pd.pageCount <= 1);
                    }
                    var docHeight = Math.max(
                        document.documentElement.scrollHeight,
                        document.body ? document.body.scrollHeight : 0
                    );
                    var viewport = window.innerHeight || document.documentElement.clientHeight;
                    return docHeight - viewport <= 0;
                }
                var called = false;
                function tryMarkShort() {
                    if (!called && checkIfShortChapter()) {
                        called = true;
                        Android.markChapterAsShort();
                    }
                }
                var debounceTimer = null;
                var resizeObserver = new ResizeObserver(function() {
                    clearTimeout(debounceTimer);
                    debounceTimer = setTimeout(function() {
                        tryMarkShort();
                        if (called) resizeObserver.disconnect();
                    }, 450);
                });
                resizeObserver.observe(document.body);
                function finish() {
                    tryMarkShort();
                    resizeObserver.disconnect();
                }
                function deadline(remainingRetries) {
                    if ($isPaged && !called && !(window.${JS_PAGED} && window.${JS_PAGED}.restored) && remainingRetries > 0) {
                        setTimeout(function() { deadline(remainingRetries - 1); }, 150);
                        return;
                    }
                    finish();
                }
                setTimeout(function() { deadline(14); }, 900);
            })();
            """.trimIndent(),
            null,
        )
    }

    override fun getView(): View = container

    override fun reloadWithTranslation() {
        val page = currentPage ?: return
        val chapter = currentChapters?.currChapter ?: return
        val content = page.text ?: return
        val cfg = ContentConfig.from(
            preferences,
            RenderTarget.WEB_VIEW,
            chapter.chapter.url,
            chapter.chapter.name,
        )

        contentJob?.cancel()
        contentJob = if (activity.isTranslationEnabled()) {
            loadingIndicator?.show()
            scope.launch {
                val processed = withContext(Dispatchers.Default) {
                    contentPipeline.process(content, cfg) { activity.translateContentIfEnabled(it) }
                }
                loadingIndicator?.hide()
                loadHtmlContent(processed, chapter)
            }
        } else {
            scope.launch {
                val processed = withContext(Dispatchers.Default) { contentPipeline.process(content, cfg) }
                loadHtmlContent(processed, chapter)
            }
        }
    }

    override fun setChapters(chapters: ViewerChapters) {
        // A getPageList failure leaves the chapter in Error state with no pages - must be checked
        // before the null-pages early return below, which would otherwise swallow it silently.
        val chapterLoadError = (chapters.currChapter.state as? ReaderChapter.State.Error)?.error
        if (chapterLoadError != null) {
            hideLoadingIndicator()
            displayError(chapterLoadError)
            return
        }
        val page = chapters.currChapter.pages?.firstOrNull()
        val chapterId = chapters.currChapter.chapter.id
        if (page == null || chapterId == null) {
            releasePagedChapterSwitchIfPending()
            return
        }

        loadJob?.cancel()

        val previousChapterId = currentPage?.chapter?.chapter?.id
        currentPage = page
        currentChapters = chapters
        if (previousChapterId != chapterId) {
            findRequestGeneration++
            activity.dismissFindBar()
            evaluateJavascriptSafe("if (window.${JS_FIND}) { window.${JS_FIND}.clear(); }")
            activity.onNovelFindResult(0, -1)
        }
        lastPreloadRequestedNextChapterId = null
        lastPreloadRequestedPrevChapterId = null

        val isPrepend = isInfiniteScrollPrepend
        isInfiniteScrollPrepend = false
        isInfiniteScrollNavigation = false

        if (loadedChapterIds.contains(chapterId)) {
            logcat(LogPriority.DEBUG) { "NovelWebViewViewer: Chapter $chapterId already loaded, skipping" }
            val index = chapterQueue.indexOf(chapterId)
            if (index >= 0) {
                currentChapterIndex = index
            }
            releasePagedChapterSwitchIfPending()
            return
        }

        if (!keepPausedTtsOnReload) ttsController.stop()
        // A chapter the user picked replaces the narrated one; only a handoff carries narration over.
        if (!isPrepend && narration.sessionActive && chapterId != narration.boundChapterId && !narration.handoffArmed) {
            narration.stop()
        }

        // Paged mode always does a full chapter switch (never an append), same as infinite
        // scroll being off, so the queue resets here too regardless of the underlying pref.
        if (!preferences.novelInfiniteScroll.get() || loadedDocumentIsPaged || loadedChapterIds.isEmpty()) {
            chapterQueue.clear()
            currentChapterIndex = 0
        }

        if (page.status == Page.State.Ready && !page.text.isNullOrEmpty()) {
            if (!isPrepend) hideLoadingIndicator()
            displayContent(chapters.currChapter, page, isPrepend, isPrepend)
            if (!isPrepend) activity.viewModel.setNovelVisibleChapter(page.chapter.chapter)
            return
        }

        if (!isPrepend) showLoadingIndicator()

        loadJob = scope.launch {
            val loader = page.chapter.pageLoader
            if (loader == null) {
                logcat(LogPriority.ERROR) { "NovelWebViewViewer: No page loader available" }
                if (!isPrepend) hideLoadingIndicator()
                releasePagedChapterSwitchIfPending()
                return@launch
            }

            launch(Dispatchers.IO) {
                loader.loadPage(page)
            }

            page.statusFlow.collectLatest { state ->
                when (state) {
                    Page.State.Queue, Page.State.LoadPage -> {
                        if (!isPrepend) showLoadingIndicator()
                    }
                    Page.State.Ready -> {
                        if (!isPrepend) hideLoadingIndicator()
                        displayContent(chapters.currChapter, page, isPrepend, isPrepend)
                        if (!isPrepend) activity.viewModel.setNovelVisibleChapter(page.chapter.chapter)
                    }
                    is Page.State.Error -> {
                        if (isPrepend) {
                            // A prepend fetch failing must not replace the whole multi-chapter DOM
                            // (and scroll position) with a full-page error; surface it inline and
                            // leave the document (and docState) intact.
                            inlineFeedback.hideInlineLoading(isPrepend = true)
                            inlineFeedback.showInlineError(
                                ErrorFormatter.format(state.error).summary,
                                isPrepend = true,
                            )
                        } else {
                            hideLoadingIndicator()
                            displayError(state.error)
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    private fun displayContent(
        chapter: ReaderChapter,
        page: ReaderPage,
        isAppendOrPrepend: Boolean = false,
        isPrepend: Boolean = false,
    ) {
        val rawContent = page.text
        if (rawContent.isNullOrBlank()) {
            // An append/prepend failure must not wipe the whole multi-chapter DOM with a full-page error.
            if (!isAppendOrPrepend) {
                displayError(Exception(activity.stringResource(TDMR.strings.novel_error_empty_chapter)))
            }
            return
        }

        val chapterId = chapter.chapter.id ?: return

        val translator: (suspend (String) -> String)? =
            if (activity.isTranslationEnabled()) { c -> activity.translateContentIfEnabled(c, chapterId) } else null
        val cfg = ContentConfig.from(
            preferences,
            RenderTarget.WEB_VIEW,
            chapter.chapter.url,
            chapter.chapter.name,
        )

        if (!isAppendOrPrepend) {
            contentJob?.cancel()
            // An in-flight append targets the DOM this base load is about to replace; cancelling it
            // avoids splicing a stale chapter's content onto the newly loaded one when it resumes.
            appendJob?.cancel()
            narrationAppendJob?.cancel()
            // Gate infinite-scroll appends until this base chapter's DOM is committed (onPageFinished
            // sets READY). Otherwise an early append (JS scroll threshold) is wiped by the
            // clear()+loadHtmlContent this job runs, which re-appends and duplicates the chapter.
            docState = DocState.LOADING
            // Until the new document is ready, Play must not start the previous chapter's overlay.
            if (chapter.chapter.url != narration.boundChapterUrl) narration.detach()
        }
        val job = scope.launch {
            if (!isAppendOrPrepend && translator != null) {
                val labelRes = if (activity.hasCachedTranslation(chapterId)) {
                    TDMR.strings.novel_chapter_translating_from_cache
                } else {
                    TDMR.strings.novel_chapter_translating_from_api
                }
                showLoadingIndicator(activity.stringResource(labelRes))
            }

            val processed = withContext(Dispatchers.Default) {
                contentPipeline.process(rawContent, cfg, translator)
            }
            // Raw HTML wasn't blank, but the pipeline's selectors can still extract it to nothing.
            if (!NovelProgress.isUsableChapterText(processed.text)) {
                withContext(Dispatchers.Main) {
                    if (!isAppendOrPrepend) {
                        displayError(Exception(activity.stringResource(TDMR.strings.novel_error_empty_chapter)))
                    } else {
                        inlineFeedback.hideInlineLoading(isPrepend = isPrepend)
                        inlineFeedback.showInlineError(
                            activity.stringResource(TDMR.strings.novel_error_empty_chapter),
                            isPrepend = isPrepend,
                            onRetry = if (!isPrepend) ::retryAppendNextChapter else null,
                        )
                    }
                }
                return@launch
            }

            // For infinite-scroll appends/prepends, prefix every tsundoku-novel-image://
            // URL with the chapter ID so that shouldInterceptRequest can resolve the
            // correct loader even when multiple chapters share identical image filenames
            // (e.g. image_0.jpg in both chapter 3 and chapter 4).
            val finalProcessed = if (isAppendOrPrepend &&
                processed.text.contains(NovelWebViewImageCache.URL_SCHEME_NOVEL_IMAGE)
            ) {
                processed.copy(
                    text = processed.text.replace(
                        NovelWebViewImageCache.URL_SCHEME_NOVEL_IMAGE,
                        "${NovelWebViewImageCache.URL_SCHEME_NOVEL_IMAGE}$chapterId/",
                    ),
                )
            } else {
                processed
            }
            imageCache.schedulePrefetch(finalProcessed.text, chapter.chapter.id, page.chapter.pageLoader)

            withContext(Dispatchers.Main) {
                if (isAppendOrPrepend && preferences.novelInfiniteScroll.get()) {
                    // Queue add and DOM insert share one guard: a redundant displayContent() for the
                    // same chapter would otherwise skip the queue add but still re-insert the DOM copy,
                    // corrupting chapterBoundaries.
                    if (!loadedChapterIds.contains(chapterId)) {
                        if (isPrepend) {
                            chapterQueue.prepend(chapter)
                            prependHtmlContent(
                                finalProcessed,
                                chapterId,
                                chapter.chapter.name,
                                chapter.chapter.chapterNumber,
                                chapter.chapter.url,
                            )
                        } else {
                            chapterQueue.append(chapter)
                            appendHtmlContent(
                                finalProcessed,
                                chapterId,
                                chapter.chapter.name,
                                chapter.chapter.chapterNumber,
                                chapter.chapter.url,
                            )
                        }
                    }
                } else {
                    loadHtmlContent(finalProcessed, chapter)

                    chapterQueue.clear()
                    chapterQueue.append(chapter)
                    currentChapterIndex = 0
                }
            }
        }
        if (!isAppendOrPrepend) contentJob = job
    }

    /**
     * Prepend [processed] (already through [ContentPipeline]) to the WebView DOM.
     * No preprocessing is performed here; the content is injected as-is.
     */
    private fun prependHtmlContent(
        processed: ProcessedContent,
        chapterId: Long,
        chapterName: String,
        chapterNumber: Double,
        chapterUrl: String?,
    ) {
        val plainTextMode = processed.isPlainText
        val escapedContent = quoteForJson(NovelWebViewImageCache.toWebUrls(processed.text, chapterId))
        val token = ++scrollRestoreToken

        val js = """
            (function() {
                var oldHeight = document.body.scrollHeight;
                var oldScrollY = window.scrollY || window.pageYOffset;

                var chapterElement = document.createElement('${CHAPTER_TAG_NAME}');
                chapterElement.setAttribute('${CHAPTER_ID_ATTR}', '$chapterId');
                chapterElement.setAttribute('${TSUNDOKU_CHAPTER_ATTR}', '1');
                chapterElement.setAttribute('$CHAPTER_TITLE_ATTR', ${quoteForJson(chapterName)});
                chapterElement.setAttribute('$CHAPTER_NUMBER_ATTR', '$chapterNumber');
                chapterElement.setAttribute('$CHAPTER_PATH_ATTR', ${quoteForJson(chapterUrl.orEmpty())});
                chapterElement.setAttribute('$CHAPTER_URL_ATTR', ${quoteForJson(toAbsoluteChapterUrl(chapterUrl))});
                ${if (plainTextMode) "chapterElement.textContent = $escapedContent;" else "chapterElement.innerHTML = $escapedContent;"}

                var divider = document.createElement('div');
                divider.className = '$CHAPTER_DIVIDER_CLASS';
                divider.setAttribute('${CHAPTER_ID_ATTR}', '$chapterId');
                divider.setAttribute('${TSUNDOKU_CHAPTER_ATTR}', '1');
                divider.setAttribute('$CHAPTER_TITLE_ATTR', ${quoteForJson(chapterName)});
                divider.setAttribute('$CHAPTER_NUMBER_ATTR', '$chapterNumber');
                divider.setAttribute('$CHAPTER_PATH_ATTR', ${quoteForJson(chapterUrl.orEmpty())});
                divider.setAttribute('$CHAPTER_URL_ATTR', ${quoteForJson(toAbsoluteChapterUrl(chapterUrl))});

                var firstChild = document.body.firstChild;
                document.body.insertBefore(chapterElement, firstChild);
                document.body.insertBefore(divider, chapterElement);

                // Reading scrollHeight inside rAF forces the pending layout so the delta is exact.
                // Pin the reading position, rebuild boundaries, then lift the guard.
                requestAnimationFrame(function() {
                    var newHeight = document.body.scrollHeight;
                    var diff = newHeight - oldHeight;
                    if (diff > 0) {
                        window.scrollTo(0, oldScrollY + diff);
                    }
                    if (typeof window.$JS_UPDATE_CHAPTER_BOUNDARIES === 'function') {
                        window.$JS_UPDATE_CHAPTER_BOUNDARIES();
                    }
                    if (window.Android && window.Android.onScrollRestoreComplete) {
                        window.Android.onScrollRestoreComplete($token);
                    }
                });
            })();
        """.trimIndent()

        // Guard scroll callbacks while the prepend shifts every startOffset, JS lifts it when done.
        isRestoringScroll = true
        evaluateJavascriptSafe(js) {
            styler.injectScript(isAppend = true) { buildTsundokuScript() }
        }
        // JS lift runs in rAF (paused while backgrounded); fallback so the guard can't stick forever.
        webView.postDelayed({ liftRestoreGuard(token) }, 3000)

        logcat(LogPriority.DEBUG) {
            "NovelWebViewViewer: Prepended chapter $chapterId (${loadedChapterIds.size} total)"
        }
    }

    private fun appendHtmlContent(processed: ProcessedContent, chapterId: Long, chapterName: String, chapterNumber: Double, chapterUrl: String?) {
        val plainTextMode = processed.isPlainText
        val escapedContent = quoteForJson(NovelWebViewImageCache.toWebUrls(processed.text, chapterId))

        val js = """
            (function() {
                var chaptersContainer = document.getElementById('$TSUNDOKU_CHAPTERS_CONTAINER_ID');
                if (!chaptersContainer) {
                    chaptersContainer = document.createElement('div');
                    chaptersContainer.id = '$TSUNDOKU_CHAPTERS_CONTAINER_ID';
                    while (document.body.firstChild) {
                        chaptersContainer.appendChild(document.body.firstChild);
                    }
                    document.body.appendChild(chaptersContainer);
                }

                var divider = document.createElement('div');
                divider.className = '$CHAPTER_DIVIDER_CLASS';
                divider.setAttribute('$CHAPTER_ID_ATTR', '$chapterId');
                divider.setAttribute('$CHAPTER_TITLE_ATTR', ${quoteForJson(chapterName)});
                divider.setAttribute('$CHAPTER_NUMBER_ATTR', '$chapterNumber');
                divider.setAttribute('$CHAPTER_PATH_ATTR', ${quoteForJson(chapterUrl.orEmpty())});
                divider.setAttribute('$CHAPTER_URL_ATTR', ${quoteForJson(toAbsoluteChapterUrl(chapterUrl))});
                chaptersContainer.appendChild(divider);

                var chapterElement = document.createElement('${CHAPTER_TAG_NAME}');
                chapterElement.setAttribute('${CHAPTER_ID_ATTR}', '$chapterId');
                chapterElement.setAttribute('$CHAPTER_TITLE_ATTR', ${quoteForJson(chapterName)});
                chapterElement.setAttribute('$CHAPTER_NUMBER_ATTR', '$chapterNumber');
                chapterElement.setAttribute('$CHAPTER_PATH_ATTR', ${quoteForJson(chapterUrl.orEmpty())});
                chapterElement.setAttribute('$CHAPTER_URL_ATTR', ${quoteForJson(toAbsoluteChapterUrl(chapterUrl))});
                chapterElement.setAttribute('${TSUNDOKU_CHAPTER_ATTR}', '1');
                ${if (plainTextMode) "chapterElement.textContent = $escapedContent;" else "chapterElement.innerHTML = $escapedContent;"}
                chaptersContainer.appendChild(chapterElement);

                // Rebuild boundaries synchronously (getBoundingClientRect forces layout) BEFORE the
                // browser can fire a scroll frame. Otherwise the DOM has the new chapter (doubled
                // scrollHeight) while chapterBoundaries still has one entry, so computeState falls into
                // the whole-document branch and reports the current chapter's position as a fraction of
                // both chapters (e.g. 70% -> 50%) until the rAF rebuild catches up. The rAF rebuild
                // below still runs to pick up late reflow (image/font load).
                if (typeof window.$JS_UPDATE_CHAPTER_BOUNDARIES === 'function') {
                    window.$JS_UPDATE_CHAPTER_BOUNDARIES();
                }

                requestAnimationFrame(function() {
                    if (typeof window.$JS_UPDATE_CHAPTER_BOUNDARIES === 'function') {
                        window.$JS_UPDATE_CHAPTER_BOUNDARIES();
                    }
                    if (window.Android && window.Android.onInfiniteScrollAppendComplete) {
                        window.Android.onInfiniteScrollAppendComplete($chapterId);
                    }
                });
            })();
        """.trimIndent()

        dispatchLoadingChapter(true)
        evaluateJavascriptSafe(js) {
            styler.injectScript(isAppend = true) { buildTsundokuScript() }
            dispatchLoadingChapter(false)
        }

        // A chapter was appended, so the end-of-novel verdict is stale.
        reachedNovelEnd = false
        setJsNoMoreChapters(false)

        logcat(LogPriority.DEBUG) { "NovelWebViewViewer: Appended chapter $chapterId (${loadedChapterIds.size} total)" }
    }

    private suspend fun loadHtmlContent(
        processed: ProcessedContent,
        chapter: ReaderChapter? = null,
    ) {
        val chapterModel = chapter?.chapter
        val chapterId = chapterModel?.id ?: -1L
        val chapterPath = chapterModel?.url.orEmpty()

        findRequestGeneration++
        activity.dismissFindBar()

        val stylePayload = styler.buildPayload()
        webView.setBackgroundColor(stylePayload.backgroundColor)
        container.setBackgroundColor(stylePayload.backgroundColor)

        chapterQueue.clear()
        currentChapterIndex = 0
        loadedDocumentHasChapter = chapterId != -1L

        // A fresh document discards the old find engine state along with the old DOM.
        evaluateJavascriptSafe("if (window.${JS_FIND}) { window.${JS_FIND}.clear(); }")
        activity.onNovelFindResult(0, -1)

        // Inputs are gathered on Main (touch viewer state), but the heavy work - the image-URL
        // regex scan and the Jsoup parse + full-document string build - runs off the main thread.
        // For large chapters this was a multi-MB alloc + DOM parse on the UI thread (frame skips).
        val input = NovelWebViewDocumentBuilder.DocumentInput(
            processed = processed.copy(text = NovelWebViewImageCache.toWebUrls(processed.text, chapterId)),
            chapter = chapter,
            style = stylePayload,
            themeTokens = ThemeUtils.getThemeTokens(activity, preferences, preferences.novelTheme.get()),
            tsundokuScript = buildTsundokuScript(),
            imageErrorScript = imageErrorScript,
            infiniteScrollEnabled = preferences.novelInfiniteScroll.get(),
            blockMedia = preferences.novelBlockMedia.get(),
        )
        val pageLoader = currentPage?.chapter?.pageLoader
        val html = withContext(Dispatchers.Default) {
            imageCache.schedulePrefetch(processed.text, chapterId.takeIf { it != -1L }, pageLoader)
            NovelWebViewDocumentBuilder.assemble(input)
        }

        // Signal to onPageFinished that the next callback is for real chapter content, not
        // the loading-indicator page (which also fires onPageFinished with url="about:blank").
        docState = DocState.LOADING_REAL
        dispatchLoadingChapter(true)
        // New document: hold scroll callbacks and clear the baseline so a stale flush can't write
        // the previous chapter's percent here, restoreScrollPosition seeds the real value.
        isRestoringScroll = true
        lastSavedProgress = 0f
        lastPersistedPercent = -1
        reachedNovelEnd = false
        // Fresh document: a prior auto-append failure latch is stale. Without this, switching
        // chapters via the toolbar (instead of tapping the inline retry banner) destroys the banner
        // DOM but leaves the flag set, permanently disabling infinite-scroll auto-append.
        nextLoadRequiresManualRetry = false
        val siteBaseUrl = resolveWebViewBaseUrl(chapterPath)
        val baseUrl = siteBaseUrl ?: NovelWebViewHosts.localBaseUrl(chapterPath)
        // Lets http images through on the https page; http scripts, styles and frames stay blocked.
        webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
    }

    // Memoized: the manga URL is fixed for the viewer's lifetime, and getMangaUrl() does a source
    // lookup + toSManga() + getMangaUrlOrNull() that ran twice per chapter load/append otherwise.
    private var cachedMangaUrl: String? = null

    private fun resolvedMangaUrl(): String? {
        cachedMangaUrl?.let { return it }
        return (activity.viewModel.getMangaUrl() ?: activity.viewModel.manga?.url)
            ?.also { cachedMangaUrl = it }
    }

    private fun resolveWebViewBaseUrl(chapterUrl: String?): String? =
        NovelWebViewChapterMeta.resolveWebViewBaseUrl(chapterUrl, resolvedMangaUrl(), sourceBaseUrl())

    private fun interceptStorageAsset(url: String): android.webkit.WebResourceResponse? {
        val (mime, input) = storage.openAsset(url) ?: return null
        return android.webkit.WebResourceResponse(mime, null, input).apply {
            responseHeaders = mapOf("Access-Control-Allow-Origin" to "*")
        }
    }

    // Why an image request failed, for the page's error box.
    private val imageErrors = java.util.concurrent.ConcurrentHashMap<String, String>()

    // Proxies image requests through a disk-cached OkHttp client for sources whose images fail in WebView's own stack.
    private fun interceptRemoteImage(
        url: String,
        request: android.webkit.WebResourceRequest,
    ): android.webkit.WebResourceResponse? {
        if (request.method?.uppercase() != "GET") return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val headers = request.requestHeaders
        val accept = headers.entries.firstOrNull { it.key.equals("Accept", ignoreCase = true) }?.value
        if (accept?.contains("image/", ignoreCase = true) != true) return null
        val referer = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
            ?: sourceBaseUrl()?.let { "${it.trimEnd('/')}/" }

        val httpUrl = url.toHttpUrlOrNull() ?: return null
        if (NovelWebViewRemoteImageClient.isPrivateHost(httpUrl.host)) return null

        var response: Response? = null
        return try {
            val sourceHost = sourceBaseUrl()?.toHttpUrlOrNull()?.host
            val onSourceSite = NovelWebViewRemoteImageClient.isSourceHost(httpUrl.host, sourceHost)
            // The source's own headers (user agent, custom keys) go only to its own site.
            val sourceHeaders = (activity.viewModel.source as? HttpSource)?.headers
                ?.takeIf { onSourceSite }
            val call = Request.Builder().url(httpUrl)
                .apply { sourceHeaders?.let { headers(it) } }
                .header("Accept", accept)
                .apply { referer?.let { header("Referer", it) } }
                .build()
            val client = if (onSourceSite) sourceImageClient else otherHostImageClient
            val result = client.newCall(call).execute().also { response = it }
            if (result.isSuccessful) imageErrors.remove(url) else imageErrors[url] = "HTTP ${result.code}"
            val proxied = NovelWebViewRemoteImageClient.toProxiedImage(
                statusCode = result.code,
                message = result.message,
                contentType = result.header("Content-Type"),
                headers = NovelWebViewRemoteImageClient.forwardedHeaders(result.headers),
            )
            if (proxied == null) {
                result.close()
                return null
            }
            android.webkit.WebResourceResponse(
                proxied.mimeType,
                null,
                proxied.statusCode,
                proxied.reasonPhrase,
                proxied.headers,
                result.body.byteStream(),
            )
        } catch (e: Exception) {
            response?.close()
            imageErrors[url] = NovelWebViewRemoteImageClient.failureReason(e)
            logcat(LogPriority.DEBUG) { "NovelWebViewViewer: remote image proxy failed for $url (${e.message})" }
            null
        }
    }

    private fun emptyNotFound(): android.webkit.WebResourceResponse =
        android.webkit.WebResourceResponse(
            "text/plain",
            null,
            404,
            "Not Found",
            emptyMap(),
            java.io.ByteArrayInputStream(ByteArray(0)),
        )

    // Site url of the current source, so relative asset paths in chapter HTML resolve like a browser.
    private fun sourceBaseUrl(): String? = when (val source = activity.viewModel.source) {
        is eu.kanade.tachiyomi.jsplugin.source.JsSource -> source.baseUrl.takeIf { it.isNotBlank() }
        is eu.kanade.tachiyomi.source.online.HttpSource -> source.baseUrl.takeIf { it.isNotBlank() }
        else -> null
    }

    private fun toAbsoluteChapterUrl(chapterPath: String?): String =
        NovelWebViewChapterMeta.toAbsoluteChapterUrl(chapterPath, activity.viewModel.manga?.url)

    private fun buildTsundokuScript(): String {
        val context = NovelWebViewChapterMeta.TsundokuScriptContext(
            novelUrl = resolvedMangaUrl(),
            currentChapter = getCurrentTsundokuChapter(),
            chaptersInOrder = if (loadedChapters.isNotEmpty()) {
                loadedChapters
            } else {
                currentChapters?.currChapter?.let { listOf(it) }.orEmpty()
            },
            isEditingMode = isEditingMode,
            isInfiniteScroll = preferences.novelInfiniteScroll.get(),
            isPagedMode = isPagedModeActive(),
            textSelectionBlocked = !preferences.novelTextSelectable.get(),
            forcedLowercase = preferences.novelForceTextLowercase.get(),
            menuVisible = activity.viewModel.state.value.menuVisible,
            immersive = !activity.viewModel.state.value.menuVisible,
            ttsState = currentTtsState().also { lastDispatchedTtsState = it },
            loadingChapter = !webChapterContentReady,
        )
        return NovelWebViewChapterMeta.buildTsundokuScript(context)
    }

    private fun getCurrentTsundokuChapter(): ReaderChapter? =
        loadedChapters.getOrNull(currentChapterIndex) ?: currentChapters?.currChapter

    private fun updateChapterMetaJs() {
        val js = buildTsundokuScript()
        evaluateJavascriptSafe("(function(){$js})();", null)
    }

    private fun currentTtsState(): String = when {
        narration.sessionActive -> if (narration.paused) "paused" else "playing"
        ttsController.isPaused() || pendingTtsResumeStart -> "paused"
        ttsController.isTtsAutoPlay || ttsController.isSpeaking() || ttsController.isStarting() -> "playing"
        else -> "stopped"
    }

    // Updates the runtime state via [assignments] (JS statements against `t.runtime`) and fires a
    // CustomEvent on `window` so novel-source plugins and user snippets can react. See the EVENT_*
    // and *_KEY constants in NovelWebViewChapterMeta. No-ops safely when the WebView isn't ready.
    private fun dispatchTsundokuEvent(eventName: String, assignments: String, detailJson: String) {
        val obj = NovelWebViewChapterMeta.TSUNDOKU_OBJECT_NAME
        evaluateJavascriptSafe(
            """
            (function(){
              var t = window.$obj = window.$obj || {};
              t.runtime = t.runtime || {};
              $assignments
              try { window.dispatchEvent(new CustomEvent('$eventName', { detail: $detailJson })); } catch (e) {}
            })();
            """.trimIndent(),
            null,
        )
    }

    override fun onMenuVisibilityChanged(visible: Boolean) {
        dispatchTsundokuEvent(
            NovelWebViewChapterMeta.EVENT_MENU_VISIBILITY,
            "t.runtime.${NovelWebViewChapterMeta.TSUNDOKU_MENU_VISIBLE_KEY} = $visible; " +
                "t.runtime.${NovelWebViewChapterMeta.TSUNDOKU_IMMERSIVE_KEY} = ${!visible};",
            "{ menuVisible: $visible, immersive: ${!visible} }",
        )
    }

    override fun onChapterNavigate(direction: String) {
        dispatchTsundokuEvent(
            NovelWebViewChapterMeta.EVENT_CHAPTER_NAVIGATE,
            "",
            "{ direction: '$direction' }",
        )
    }

    private fun dispatchLoadingChapter(loading: Boolean) {
        dispatchTsundokuEvent(
            NovelWebViewChapterMeta.EVENT_CHAPTER_LOADING,
            "t.runtime.${NovelWebViewChapterMeta.TSUNDOKU_LOADING_CHAPTER_KEY} = $loading;",
            "{ loading: $loading }",
        )
    }

    private fun dispatchTtsState() {
        val state = currentTtsState()
        if (state == lastDispatchedTtsState) return
        lastDispatchedTtsState = state
        dispatchTsundokuEvent(
            NovelWebViewChapterMeta.EVENT_TTS_STATE,
            "t.runtime.${NovelWebViewChapterMeta.TSUNDOKU_TTS_STATE_KEY} = '$state';",
            "{ state: '$state' }",
        )
    }

    override fun onReaderChromeChanged(menuVisible: Boolean, safeTopDp: Float, safeBottomDp: Float) {
        chromeSafeTopDp = safeTopDp
        chromeSafeBottomDp = safeBottomDp
        pushReaderChrome()
    }

    private fun injectNarrationScript() {
        evaluateJavascriptSafe(
            NovelWebViewJsAssets.loadWith(
                activity,
                "narration.js",
                mapOf(
                    "OBJECT" to NovelWebViewChapterMeta.TSUNDOKU_OBJECT_NAME,
                    "EVENT" to NovelWebViewChapterMeta.EVENT_NARRATION,
                ),
            ),
            null,
        )
    }

    private fun handoffNarrationToNextChapter() {
        val endedId = narration.boundChapterId
        narrationSaveSeq++
        endedId?.let { id -> loadedChapters.firstOrNull { it.chapter.id == id } }?.pages?.firstOrNull()?.let { page ->
            activity.saveNovelProgress(page, 100)
        }
        continueNarrationHandoff()
    }

    private fun continueNarrationHandoff() {
        if (!preferences.novelTtsAutoNextChapter.get()) {
            narration.stop()
            return
        }
        if (preferences.novelInfiniteScroll.get() && !isPagedModeActive()) {
            handoffNarrationToAppendedChapter()
            return
        }
        if (currentChapters?.nextChapter == null) {
            narration.stop()
            return
        }
        narration.armAutoPlay()
        narrationHandoffLoadJob = activity.loadNextChapterForTtsHandoff(narration.boundChapterId)
    }

    private fun handoffNarrationToAppendedChapter() {
        val endedId = narration.boundChapterId
        val stopGeneration = ttsStopGeneration
        val startGeneration = narrationStartGeneration
        narrationAppendJob?.cancel()
        narrationAppendJob = scope.launch {
            val nextLoaded = loadedChapters.indexOfFirst { it.chapter.id == endedId }
                .let { it >= 0 && it + 1 < loadedChapters.size }
            if (!nextLoaded) {
                withTimeoutOrNull(30_000L) {
                    appendJob?.join()
                    if (stopGeneration == ttsStopGeneration && loadedChapters.lastOrNull()?.chapter?.id == endedId &&
                        !isLoadingNext
                    ) {
                        isLoadingNext = true
                        narrationOwnsLoadingLatch = true
                        try {
                            appendNextChapterIfAvailable()
                        } finally {
                            narrationOwnsLoadingLatch = false
                            isLoadingNext = false
                            setJsLoadingNext()
                        }
                    }
                }
            }
            if (stopGeneration != ttsStopGeneration || startGeneration != narrationStartGeneration ||
                !narration.sessionActive || narration.boundChapterId != endedId
            ) {
                return@launch
            }
            val endedIndex = loadedChapters.indexOfFirst { it.chapter.id == endedId }
            val next = loadedChapters.getOrNull(endedIndex + 1)?.chapter
            if (endedIndex < 0 || next == null) {
                narration.stop()
                return@launch
            }
            narration.armAutoPlay()
            narration.onChapterReady(next.url, next.id, activity.isTranslationEnabled())
        }
    }

    // Infinite scroll appends chapters without a page load, so narration follows the chapter being read,
    // or the loaded chapter [chapterId] when given.
    private fun bindNarrationToReadingChapter(chapterId: Long? = null) {
        if (docState != DocState.READY) return
        val chapter = chapterId?.let { id -> loadedChapters.firstOrNull { it.chapter.id == id }?.chapter }
            ?: getCurrentTsundokuChapter()?.chapter
            ?: return
        if (chapter.url == narration.boundChapterUrl && !narration.lookupFailed) return
        narration.onChapterReady(chapter.url, chapter.id, activity.isTranslationEnabled())
    }

    private fun canNarrate(): Boolean =
        preferences.novelNarrationPreferred.get() &&
            activity.viewModel.source is tachiyomi.source.local.LocalNovelSource

    /** Defers [retry] while the overlay lookup that decides between narration and TTS runs. */
    // An explicit narration Play binds the reading chapter whatever the TTS/narration preference says.
    private fun awaitNarrationLookup(chapterId: Long? = null, explicit: Boolean = false, retry: () -> Unit): Boolean {
        if (!explicit && !preferences.novelNarrationPreferred.get()) return false
        bindNarrationToReadingChapter(chapterId)
        val generation = ttsPointStartGeneration
        return narration.runAfterLookup { if (generation == ttsPointStartGeneration) retry() }
    }

    // Sets the safe-area CSS vars and Tsundoku.runtime.menuVisible via the reader-chrome.js asset
    // (same token-substitution path as the other injected scripts), firing the menu-visibility event
    // only when the flag actually flips so a load/inset re-apply is silent.
    private fun pushReaderChrome() {
        val js = NovelWebViewJsAssets.loadWith(
            activity,
            "reader-chrome.js",
            mapOf(
                "SAFE_TOP_VAR" to NovelWebViewChapterMeta.CSS_VAR_SAFE_TOP,
                "SAFE_BOTTOM_VAR" to NovelWebViewChapterMeta.CSS_VAR_SAFE_BOTTOM,
                "SAFE_TOP" to chromeSafeTopDp.toString(),
                "SAFE_BOTTOM" to chromeSafeBottomDp.toString(),
                "OBJECT" to NovelWebViewChapterMeta.TSUNDOKU_OBJECT_NAME,
                "MENU_KEY" to NovelWebViewChapterMeta.TSUNDOKU_MENU_VISIBLE_KEY,
                "MENU_VISIBLE" to activity.viewModel.state.value.menuVisible.toString(),
                "EVENT" to NovelWebViewChapterMeta.EVENT_MENU_VISIBILITY,
            ),
        )
        evaluateJavascriptSafe(js, null)
    }

    private fun showLoadingIndicator(message: String = "Loading...") {
        val theme = preferences.novelTheme.get()
        val (finalBgColor, finalTextColor) = getThemeColors(theme)

        val bgColorHex = ThemeUtils.colorToHex(finalBgColor)
        val textColorHex = ThemeUtils.colorToHex(finalTextColor)

        val loadingHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <style>
                    body {
                        margin: 0;
                        padding: 16px;
                        background-color: $bgColorHex;
                        color: $textColorHex;
                        display: flex;
                        justify-content: center;
                        align-items: center;
                        height: 100vh;
                        font-family: sans-serif;
                    }
                </style>
            </head>
            <body>
                <div>${message.replace("<", "&lt;").replace(">", "&gt;")}</div>
            </body>
            </html>
        """.trimIndent()

        docState = DocState.LOADING
        webView.loadDataWithBaseURL(null, loadingHtml, "text/html", "UTF-8", null)
    }

    private fun hideLoadingIndicator() {
    }

    private fun displayError(error: Throwable) {
        val fmt = ErrorFormatter.format(error)
        logcat(LogPriority.ERROR) { "NovelWebViewViewer: Chapter load failed\n${fmt.stackTrace}" }

        // No real chapter DOM is coming for this load, so onPageFinished won't reach the READY
        // transition. ERROR keeps webChapterContentReady true (so a failed load can't block
        // infinite-scroll appends forever) while marking the body un-appendable.
        docState = DocState.ERROR
        releasePagedChapterSwitchIfPending()
        narration.unbind()
        if (isEditingMode) {
            // The error page replaces the edited document, so nothing is left to save.
            isEditingMode = false
            activity.viewModel.setHasUnsavedChanges(false)
            hideKeyboard()
            editModeEnded.tryEmit(Unit)
        }

        val theme = preferences.novelTheme.get()
        val (finalBgColor, finalTextColor) = getThemeColors(theme)
        val errorColorHex = ThemeUtils.colorToHex(ThemeUtils.getErrorColor(finalBgColor))
        val mutedColorHex = ThemeUtils.colorToHex(ThemeUtils.getMutedColor(finalBgColor, finalTextColor))
        val accentColorHex = ThemeUtils.colorToHex(ThemeUtils.getLinkColor(activity, finalBgColor, finalTextColor))
        val bgColorHex = ThemeUtils.colorToHex(finalBgColor)
        val textColorHex = ThemeUtils.colorToHex(finalTextColor)

        val escapedCategory = HtmlUtils.escapeHtml(fmt.category.localized(activity))
        val escapedSummary = HtmlUtils.escapeHtml(fmt.summary)
        val escapedTrace = HtmlUtils.escapeHtml(fmt.stackTrace)
        // Base64-encode the trace so it can be safely passed to the Android JS bridge
        // without worrying about special characters breaking the JS string literal.
        val base64Trace = android.util.Base64.encodeToString(
            fmt.stackTrace.toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP,
        )

        val errorHtml = """
            <!DOCTYPE html>
            <html>
            <head>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
              body { margin: 0; padding: 24px 16px; background: $bgColorHex; color: $textColorHex; font-family: sans-serif; }
              .err { max-width: 600px; margin: 0 auto; text-align: center; padding-top: 10vh; }
              .category { color: $errorColorHex; font-size: 18px; font-weight: bold; margin-bottom: 12px; }
              .summary { color: $mutedColorHex; font-size: 14px; margin-bottom: 24px; word-break: break-word; }
              .copy-btn, .retry-btn { background: transparent; color: $textColorHex; border: 1px solid $textColorHex; border-radius: 8px; padding: 10px 20px; font-size: 14px; cursor: pointer; margin-bottom: 12px; margin-right: 8px; }
              .retry-btn { border-color: $accentColorHex; color: $accentColorHex; }
              details { text-align: left; margin-top: 4px; }
              summary { cursor: pointer; color: $mutedColorHex; font-size: 13px; padding: 8px 0; user-select: none; }
              pre { background: rgba(128,128,128,0.2); color: $textColorHex; padding: 12px; border-radius: 6px; font-size: 11px; white-space: pre-wrap; word-break: break-all; max-height: 280px; overflow-y: auto; margin: 0; }
            </style>
            </head>
            <body>
            <div class="err">
              <div class="category">$escapedCategory</div>
              <div class="summary">$escapedSummary</div>
              <div>
                <button class="retry-btn" onclick="retryErr()">${HtmlUtils.escapeHtml(
            activity.stringResource(TDMR.strings.novel_error_retry),
        )}</button>
                <button class="copy-btn" onclick="copyErr()">${HtmlUtils.escapeHtml(
            activity.stringResource(TDMR.strings.novel_error_copy_details),
        )}</button>
              </div>
              <details>
                <summary>${HtmlUtils.escapeHtml(
            activity.stringResource(TDMR.strings.novel_error_technical_details),
        )}</summary>
                <pre>$escapedTrace</pre>
              </details>
            </div>
            <script>
            function retryErr() {
              if (window.Android && window.Android.retryChapterLoad) {
                window.Android.retryChapterLoad();
              }
            }
            function copyErr() {
              if (window.Android && window.Android.copyToClipboard) {
                window.Android.copyToClipboard('$base64Trace');
              }
            }
            </script>
            </body>
            </html>
        """.trimIndent()

        rearmAutoScrollOnErrorPage = isAutoScrolling
        webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
    }

    override fun moveToPage(page: ReaderPage) {
    }

    override fun handleKeyEvent(event: KeyEvent): Boolean {
        val isUp = event.action == KeyEvent.ACTION_UP
        // Paged mode's page turn doesn't need the menu hidden first, unlike continuous scroll.
        val volumeKeysActive = preferences.novelVolumeKeysScroll.get() && !isEditingMode &&
            (isPagedModeActive() || !activity.viewModel.state.value.menuVisible)

        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                if (isUp) activity.toggleMenu()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (volumeKeysActive) {
                    if (!isUp) pageScrollBy(1, (preferences.novelVolumeKeysScrollFraction() ?: 0.3f).toDouble())
                    return true
                }
                return false
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (volumeKeysActive) {
                    if (!isUp) pageScrollBy(-1, (preferences.novelVolumeKeysScrollFraction() ?: 0.3f).toDouble())
                    return true
                }
                return false
            }
            KeyEvent.KEYCODE_SPACE -> {
                if (!isUp) {
                    if (event.isShiftPressed) {
                        webView.pageUp(false)
                    } else {
                        webView.pageDown(false)
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                if (!isUp) webView.pageUp(false)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (!isUp) webView.pageDown(false)
                return true
            }
        }
        return false
    }

    private fun hideKeyboard() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(webView.windowToken, 0)
    }

    override fun toggleEditMode(isEditing: Boolean, save: Boolean): Boolean {
        val blockedReason = when {
            !isEditing -> null
            docState == DocState.ERROR -> TDMR.strings.error_cant_edit_error_page
            docState != DocState.READY -> TDMR.strings.error_cant_edit_while_loading
            !loadedDocumentHasChapter -> TDMR.strings.error_cant_edit_no_chapter
            else -> null
        }
        if (blockedReason != null) {
            activity.toast(activity.stringResource(blockedReason))
            return false
        }

        if (!isEditing && !save) {
            this.isEditingMode = false
            webView.evaluateJavascript(
                "(function() { window.getSelection().removeAllRanges(); document.activeElement.blur(); })();",
                null,
            )
            webView.clearFocus()
            hideKeyboard()

            // Reload chapter to discard edits
            chapterQueue.clear()
            activity.viewModel.reloadChapter(fromSource = false)
            return true
        }

        this.isEditingMode = isEditing
        styler.injectScript { buildTsundokuScript() }
        updateChapterMetaJs()

        if (isEditing) {
            // Focusing a contenteditable for the keyboard scrolls Chromium to the top; snapshot the
            // ratio, restore it after focus settles, and gate onScrollProgress meanwhile.
            val restoreRatio = lastSavedProgress
            isRestoringScroll = true
            val token = ++scrollRestoreToken
            webView.post {
                activity.window.decorView.clearFocus()
                webView.requestFocus()
                webView.requestFocusFromTouch()
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(webView, 0)
                webView.postDelayed({
                    imm?.showSoftInput(webView, 0)
                }, 120)
            }
            webView.postDelayed({
                if (token != scrollRestoreToken) return@postDelayed
                evaluateJavascriptSafe(
                    """
                    (function() {
                        var target = $restoreRatio;
                        var docHeight = Math.max(
                            document.documentElement.scrollHeight,
                            document.body ? document.body.scrollHeight : 0
                        );
                        var viewport = window.innerHeight || document.documentElement.clientHeight;
                        var range = docHeight - viewport;
                        if (range > 0) window.scrollTo(0, range * target);
                    })();
                    """.trimIndent(),
                )
                isRestoringScroll = false
            }, 220)
        } else {
            // Invalidate a pending entry-side restore callback so it can't fire after we've
            // already left edit mode.
            ++scrollRestoreToken
            isRestoringScroll = false
            webView.evaluateJavascript(
                "(function() { window.getSelection().removeAllRanges(); document.activeElement.blur(); })();",
                null,
            )
            webView.clearFocus()
            hideKeyboard()
        }

        val script = """
            (function() {
                if (window.${JS_PAGED_SET_SUSPENDED}) {
                    window.${JS_PAGED_SET_SUSPENDED}('$isEditing' === 'true');
                }
                function enableEdit() {
                    document.designMode = 'off';
                    var styleId = '${ID_EDIT_MODE_STYLE}';
                    if ('$isEditing' === 'true') {
                        if (!document.getElementById(styleId)) {
                            var style = document.createElement('style');
                            style.id = styleId;
                            style.innerHTML = '${CHAPTER_TAG_NAME}, [${ATTR_DATA_EDITABLE}="1"], body { -webkit-user-select: text !important; user-select: text !important; pointer-events: auto !important; -webkit-tap-highlight-color: transparent; outline: none; } ' +
                                'body { padding-bottom: max(220px, 38vh) !important; }';
                            document.head.appendChild(style);
                        }

                        // Only chapter wrappers are editable, since only they are saved.
                        var editTargets = document.querySelectorAll('${CHAPTER_TAG_NAME}');
                        for (var i = 0; i < editTargets.length; i++) {
                            editTargets[i].setAttribute('contenteditable', 'true');
                            editTargets[i].setAttribute('${ATTR_DATA_EDITABLE}', '1');
                            editTargets[i].setAttribute('tabindex', '0');
                        }

                        window.$TSUNDOKU_OBJECT_NAME = window.$TSUNDOKU_OBJECT_NAME || {};
                        window.$TSUNDOKU_OBJECT_NAME.runtime = window.$TSUNDOKU_OBJECT_NAME.runtime || {};
                        if (!window.$TSUNDOKU_OBJECT_NAME.runtime.editInputBound) {
                            window.$TSUNDOKU_OBJECT_NAME.runtime.editInputBound = true;
                            var existingListener = window.$TSUNDOKU_OBJECT_NAME.runtime.inputListener;
                            if (existingListener) {
                                document.removeEventListener('input', existingListener);
                            }
                            var inputListener = function(e) {
                                if (window.Android && window.Android.onContentEdited) {
                                    window.Android.onContentEdited();
                                }
                            };
                            document.addEventListener('input', inputListener);
                            window.$TSUNDOKU_OBJECT_NAME.runtime.inputListener = inputListener;
                        }
                    } else {
                        var style = document.getElementById(styleId);
                        if (style) {
                            style.parentNode.removeChild(style);
                        }

                        var editableNodes = document.querySelectorAll('[$ATTR_DATA_EDITABLE="1"]');
                        for (var j = 0; j < editableNodes.length; j++) {
                            editableNodes[j].removeAttribute('contenteditable');
                            editableNodes[j].removeAttribute('${ATTR_DATA_EDITABLE}');
                            editableNodes[j].removeAttribute('tabindex');
                        }

                        if (window.__tdNarration) window.__tdNarration.clear();
                        // TTS normalization is transient segmentation, not content: unwrap the
                        // multi-line wrappers (children and edits stay in place) and unmark the
                        // covered-parent lines, so the saved chapter HTML holds only the source
                        // markup plus the user's edits.
                        var ttsLines = document.querySelectorAll('td-tts-line');
                        for (var w = 0; w < ttsLines.length; w++) {
                            var ttsLine = ttsLines[w];
                            var ttsLineParent = ttsLine.parentNode;
                            if (!ttsLineParent) continue;
                            while (ttsLine.firstChild) ttsLineParent.insertBefore(ttsLine.firstChild, ttsLine);
                            ttsLineParent.removeChild(ttsLine);
                        }
                        var markedLines = document.querySelectorAll('.td-tts-line');
                        for (var mw = 0; mw < markedLines.length; mw++) {
                            markedLines[mw].classList.remove('td-tts-line');
                        }
                        window.__tdTtsWrappedKey = null;
                        var contents = [];
                        var nodes = document.querySelectorAll('${CHAPTER_TAG_NAME}');
                        for (var i = 0; i < nodes.length; i++) {
                            var html = window.__TD_CHAPTER_HTML__ ? window.__TD_CHAPTER_HTML__(nodes[i]) : nodes[i].innerHTML;
                            var chapterId = nodes[i].getAttribute('${CHAPTER_ID_ATTR}');
                            contents.push({id: chapterId, content: html});
                        }
                        if (window.Android && window.Android.onSaveEditedContent) {
                            window.Android.onSaveEditedContent(JSON.stringify(contents));
                        }
                    }
                }

                if (document.readyState === 'complete') {
                    enableEdit();
                } else {
                    window.addEventListener('load', enableEdit);
                }
            })();
        """.trimIndent()

        webView.evaluateJavascript(script, null)
        return true
    }

    override fun handleGenericMotionEvent(event: MotionEvent): Boolean = false

    // Links to this novel's chapters open in the reader, other sites in the browser.
    // Relative links in local chapters resolve under the app origin; leaving it would blank the reader.
    private fun openLink(url: String) {
        if (docState != DocState.READY || isEditingMode) return
        if (activity.viewModel.state.value.isLoadingAdjacentChapter) return
        scope.launch {
            val chapter = activity.viewModel.findNovelChapterByLink(url)
            if (chapter == null) {
                if (!NovelWebViewHosts.isReserved(url)) activity.openInBrowser(url)
                return@launch
            }
            val chapterId = chapter.chapter.id ?: return@launch
            // Another tap may have started loading, or editing may have begun, while this one looked
            // the chapter up. Loading a chapter now would drop unsaved edits without the save prompt.
            if (docState != DocState.READY || isEditingMode ||
                activity.viewModel.state.value.isLoadingAdjacentChapter
            ) {
                return@launch
            }
            val fragment = Uri.parse(url).fragment?.takeIf { it.isNotEmpty() }
            if (chapterId in loadedChapterIds) {
                activity.stopNovelTtsForManualNav()
                // Switch first without saving, so the scroll below isn't read as moving past chapters.
                selectLoadedChapter(chapterQueue.indexOf(chapterId), persist = false)
                revealLinkFragment(chapterId, fragment, wait = false)
                onChapterNavigate("link")
                return@launch
            }
            val anchor = PendingLinkAnchor(chapterId, fragment)
            pendingLinkAnchor = anchor
            if (!activity.loadNovelChapterFromLink(chapter) && pendingLinkAnchor === anchor) pendingLinkAnchor = null
        }
    }

    // Makes a loaded chapter the current one. [persist] false is a jump, not reading: the chapters
    // passed are not marked read and the switch saves nothing.
    private fun selectLoadedChapter(chapterIndex: Int, persist: Boolean) {
        if (chapterIndex == currentChapterIndex || chapterIndex < 0) return
        // Skip if the target has no page yet: advancing the index without currentPage
        // would persist the new chapter's progress against the old page.
        val newPage = loadedChapters.getOrNull(chapterIndex)?.pages?.firstOrNull() ?: return
        val oldIndex = currentChapterIndex
        currentChapterIndex = chapterIndex

        // Moving forward marks the outgoing chapter (and any skipped) read, per-chapter
        // progress never snaps to 100 in the DOM so onScrollProgress can't.
        if (persist) {
            NovelProgress.forwardChaptersToMarkRead(oldIndex, chapterIndex, loadedChapters.size)
                .forEach { idx ->
                    loadedChapters.getOrNull(idx)?.pages?.firstOrNull()?.let { page ->
                        activity.saveNovelProgress(page, 100)
                        logcat(LogPriority.DEBUG) {
                            "NovelWebViewViewer: Marking chapter index $idx as 100% (moved forward)"
                        }
                    }
                }
        }

        activity.viewModel.setNovelVisibleChapter(loadedChapters.getOrNull(chapterIndex)?.chapter)

        currentPage = newPage
        activity.onPageSelected(newPage, persistProgress = persist)

        // Directional baseline so a flush before the next scroll event isn't wrong.
        // The next onScrollUpdate replaces it with the real position. A jump lands at the start.
        lastSavedProgress = if (!persist || chapterIndex > oldIndex) 0f else 1f
        lastPersistedPercent = -1
        awaitingFirstScrollSample = true

        updateChapterMetaJs()
        if (!narration.sessionActive && !narration.awaitingLookup) bindNarrationToReadingChapter()
    }

    private fun revealPendingLinkAnchor() {
        val anchor = pendingLinkAnchor ?: return
        pendingLinkAnchor = null
        if (anchor.chapterId == currentPage?.chapter?.chapter?.id) {
            revealLinkFragment(anchor.chapterId, anchor.fragment, wait = true)
        }
    }

    // Falls back to the top of the chapter when the id is missing.
    private fun revealLinkFragment(chapterId: Long, fragment: String?, wait: Boolean) {
        val id = quoteForJson(chapterId.toString())
        val fragmentJs = quoteForJson(fragment.orEmpty())
        evaluateJavascriptSafe(
            "(function(){ " +
                "var c = document.querySelector('$CHAPTER_TAG_NAME[$CHAPTER_ID_ATTR=\"' + $id + '\"]'); " +
                "if (!c) return; var f = $fragmentJs; " +
                "var el = (f && (c.querySelector('[id=\"' + CSS.escape(f) + '\"]') || " +
                "c.querySelector('[name=\"' + CSS.escape(f) + '\"]'))) || c; " +
                "var t = window.$TSUNDOKU_OBJECT_NAME; var tries = 0; " +
                "(function go() { " +
                "var pending = t && t.runtime && t.runtime.$TSUNDOKU_PAGING_ENABLED_KEY && " +
                "!(window.__tdPaged && window.__tdPaged.restored); " +
                "if ($wait && pending && tries++ < 30) { setTimeout(go, 100); return; } " +
                "if (t && t.actions && t.actions.goToElement) t.actions.goToElement(el); " +
                "else el.scrollIntoView({ block: 'start' }); })(); })();",
        )
    }

    private fun isLinkHit(): Boolean = when (webView.hitTestResult.type) {
        WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> true
        else -> false
    }

    // Uptime of the last tap that fragment-links.js turned into an in-chapter jump.
    @Volatile
    private var fragmentLinkTappedAt = 0L

    @Keep
    @Suppress("unused")
    inner class WebViewInterface {
        @JavascriptInterface
        fun onFragmentLinkTapped() {
            fragmentLinkTappedAt = android.os.SystemClock.uptimeMillis()
        }

        @JavascriptInterface
        fun onContentEdited() {
            activity.runOnUiThread {
                activity.viewModel.setHasUnsavedChanges(true)
            }
        }

        @JavascriptInterface
        fun onSaveEditedContent(json: String) {
            logcat(LogPriority.DEBUG) { "NovelWebViewViewer: onSaveEditedContent(length=${json.length})" }
            activity.runOnUiThread {
                // Chapter assets go back to the stored scheme, not the page's https urls.
                activity.viewModel.saveEditedChapterContent(NovelWebViewImageCache.fromWebUrls(json))
            }
        }

        @JavascriptInterface
        fun onPageInfoChanged(pageIndex: Int, pageCount: Int) {
            activity.runOnUiThread {
                if (pageCount > 0) lastKnownPagedPageCount = pageCount
                activity.onNovelPageInfoChanged(pageIndex, pageCount)
                // Prefetch the neighbor chapter(s) once the reader nears an edge, so a chapter-switch
                // triggered by paging past it (always a full switch now, never an append) is fast.
                // A single-page chapter is simultaneously at both edges, so both are checked
                // independently rather than an if/else-if that can only ever pick one.
                // Reads the ViewModel's viewerChapters, not this viewer's own (possibly stale)
                // currentChapters - see loadNextChapter()'s matching comment.
                val chapters = activity.viewModel.state.value.viewerChapters
                if (pageIndex >= pageCount - 1) {
                    val next = chapters?.nextChapter
                    val nextId = next?.chapter?.id
                    if (next != null && nextId != lastPreloadRequestedNextChapterId) {
                        lastPreloadRequestedNextChapterId = nextId
                        activity.requestPreloadChapter(next)
                    }
                }
                if (pageIndex <= 0) {
                    val prev = chapters?.prevChapter
                    val prevId = prev?.chapter?.id
                    if (prev != null && prevId != lastPreloadRequestedPrevChapterId) {
                        lastPreloadRequestedPrevChapterId = prevId
                        activity.requestPreloadChapter(prev)
                    }
                }
            }
        }

        @JavascriptInterface
        fun onScrollProgress(progress: Float) {
            activity.runOnUiThread {
                if (isRestoringScroll) return@runOnUiThread
                awaitingFirstScrollSample = false
                lastSavedProgress = progress
                if (NovelProgress.progressToPercent(progress) == lastPersistedPercent) return@runOnUiThread
                saveProgress()
            }
        }

        @JavascriptInterface
        fun onScrollUpdate(progress: Float) {
            activity.runOnUiThread {
                if (isRestoringScroll) return@runOnUiThread
                // Don't let a delayed echo from a slider seek overwrite the finger's live position,
                // nor let it clobber lastSavedProgress with a stale in-flight value.
                if (System.currentTimeMillis() - lastUserSeekAt < SEEK_ECHO_SUPPRESS_MS) return@runOnUiThread
                awaitingFirstScrollSample = false
                lastSavedProgress = progress
                activity.onNovelProgressChanged(progress)
            }
        }

        @JavascriptInterface
        fun onChapterScrollUpdate(chapterId: String, @Suppress("UNUSED_PARAMETER") progress: Float) {
            activity.runOnUiThread {
                if (isRestoringScroll) return@runOnUiThread
                // Fired edge-triggered by the JS (only on a real change). Resolve by stable chapter
                // id, not index: DOM boundaries and chapterQueue briefly disagree after a prepend.
                val id = chapterId.toLongOrNull() ?: return@runOnUiThread
                val chapterIndex = loadedChapters.indexOfFirst { it.chapter.id == id }
                selectLoadedChapter(chapterIndex, persist = true)
            }
        }

        @JavascriptInterface
        fun onScrollRestoreComplete(token: Int) {
            // Only the latest restore may lift the guard; ignore stale completions.
            activity.runOnUiThread { liftRestoreGuard(token) }
        }

        @JavascriptInterface
        fun onInfiniteScrollAppendComplete(@Suppress("UNUSED_PARAMETER") chapterId: Long) {
            // No-op: the TTS handoff is now driven directly from loadNextChapterForTts after the
            // append completes, instead of waiting on this requestAnimationFrame-fired callback
            // (which is paused while the activity is backgrounded, stalling background TTS).
        }

        @JavascriptInterface
        fun loadNextChapter() {
            activity.runOnUiThread {
                // Paged mode never appends into the DOM (in-place append fights the page-index
                // math and caused real progress bugs) - always a full chapter switch, regardless
                // of infinite scroll; Kotlin prefetches the next chapter ahead of time instead
                // (see onPageInfoChanged below) so the switch is still fast.
                if (isPagedModeActive()) {
                    // Check the ViewModel's viewerChapters, not this viewer's own (possibly
                    // stale) currentChapters, matching what activity.loadNextChapter() reads -
                    // otherwise the latch could be set and never cleared.
                    val hasNext = activity.viewModel.state.value.viewerChapters?.nextChapter != null
                    if (beginPagedEdgeCrossing(hasNext)) activity.loadNextChapter()
                    return@runOnUiThread
                }
                logcat(LogPriority.DEBUG) {
                    "NovelWebViewViewer: loadNextChapter triggered, infiniteScroll=${preferences.novelInfiniteScroll.get()}, isLoadingNext=$isLoadingNext, loadedCount=${loadedChapterIds.size}"
                }
                if (preferences.novelInfiniteScroll.get() && !webChapterContentReady) {
                    // Base chapter DOM not committed yet. Appending now races the base load's
                    // loadHtmlContent (replaces the body) and its chapterQueue.clear(), which would
                    // wipe the just-appended chapter and cause a duplicate re-append. Release the JS
                    // latch so the page retries once the base chapter has finished rendering.
                    setJsLoadingNext()
                    return@runOnUiThread
                }
                if (preferences.novelInfiniteScroll.get() && webChapterIsError) {
                    // Current DOM is an error placeholder, not a real chapter; appending the next
                    // chapter onto it would stack content below the error and race a reload. Release
                    // the latch and wait for a successful reload to clear webChapterIsError.
                    setJsLoadingNext()
                    return@runOnUiThread
                }
                if (!preferences.novelInfiniteScroll.get()) {
                    activity.loadNextChapter()
                } else if (reachedNovelEnd) {
                    setJsNoMoreChapters(true)
                } else if (ttsController.isTtsAutoPlay) {
                    // Don't append while TTS is active, pre-fetch so the next chapter is ready when
                    // TTS calls appendNextChapterIfAvailable.
                    if (isTtsHandoffIdle()) {
                        scope.launch { preFetchNextChapterForTts() }
                    }
                } else if (nextLoadRequiresManualRetry) {
                    // Awaiting an explicit tap on the inline error banner's retry.
                    logcat(LogPriority.DEBUG) { "NovelWebViewViewer: loadNextChapter ignored, awaiting manual retry" }
                } else if (!isLoadingNext) {
                    isLoadingNext = true
                    appendJob = scope.launch {
                        try {
                            val ok = appendNextChapterIfAvailable()
                            nextLoadRequiresManualRetry = !ok
                        } finally {
                            isLoadingNext = false
                            setJsLoadingNext()
                        }
                    }
                } else {
                    logcat(LogPriority.WARN) {
                        "NovelWebViewViewer: loadNextChapter ignored (infiniteScroll=${preferences.novelInfiniteScroll.get()}, isLoadingNext=$isLoadingNext)"
                    }
                }
            }
        }

        @JavascriptInterface
        fun markChapterAsShort() {
            activity.runOnUiThread {
                lastSavedProgress = 1f
                saveProgress()
                activity.onNovelProgressChanged(1f)
                logcat(LogPriority.DEBUG) { "NovelWebViewViewer: Chapter marked as short (fits in viewport)" }

                // Chapter fits in viewport → no scroll events fire → threshold never reached.
                // Trigger infinite scroll append manually. Paged mode's own "fits on one page"
                // check reuses this same short-chapter path but must never append (see
                // loadNextChapter()'s JS-interface guard) - a paged chapter switch happens on the
                // next explicit page turn past this single page instead.
                if (preferences.novelInfiniteScroll.get() && !isPagedModeActive() && !isLoadingNext &&
                    !ttsController.isTtsAutoPlay && !webChapterIsError
                ) {
                    isLoadingNext = true
                    appendJob = scope.launch {
                        try {
                            appendNextChapterIfAvailable()
                        } finally {
                            isLoadingNext = false
                            setJsLoadingNext()
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun copyToClipboard(base64Text: String) {
            activity.runOnUiThread {
                val text = try {
                    android.util.Base64.decode(base64Text, android.util.Base64.DEFAULT)
                        .toString(Charsets.UTF_8)
                } catch (_: Exception) {
                    base64Text
                }
                val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("error", text))
                activity.toast(activity.stringResource(TDMR.strings.novel_error_copied))
            }
        }

        @JavascriptInterface
        fun imageErrorReason(url: String): String = imageErrors[url].orEmpty()

        @JavascriptInterface
        fun copyImageUrl(url: String) {
            activity.runOnUiThread {
                val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("image", url))
                activity.toast(activity.stringResource(TDMR.strings.novel_image_link_copied))
            }
        }

        @JavascriptInterface
        fun retryInlineError() {
            activity.runOnUiThread { inlineFeedback.retryPendingError() }
        }

        @JavascriptInterface
        fun retryChapterLoad() {
            activity.runOnUiThread {
                if (docState != DocState.ERROR) return@runOnUiThread
                isInfiniteScrollPrepend = false
                // The view model's chapters point at the failed chapter even when its page list failed.
                val page = activity.viewModel.state.value.viewerChapters?.currChapter?.pages?.firstOrNull()
                // The error page replaced every chapter, so none may be skipped as already loaded.
                chapterQueue.clear()
                if (activity.viewModel.reloadChapter(fromSource = shouldRetryFromSource(page))) {
                    // Leaves ERROR, so further taps are ignored until the reload shows its result.
                    showLoadingIndicator()
                }
            }
        }

        @JavascriptInterface
        fun requestNextChapter() {
            loadNextChapter()
        }

        @JavascriptInterface
        fun requestPrevChapter() {
            activity.runOnUiThread {
                if (isPagedModeActive()) {
                    // See loadNextChapter()'s matching comment: check the ViewModel's viewerChapters,
                    // not this viewer's own currentChapters, so this gate can't diverge from what
                    // activity.loadPreviousChapter() below actually acts on.
                    val hasPrev = activity.viewModel.state.value.viewerChapters?.prevChapter != null
                    if (!beginPagedEdgeCrossing(hasPrev)) return@runOnUiThread
                }
                activity.loadPreviousChapter()
            }
        }

        @JavascriptInterface
        fun requestStartTts() {
            activity.runOnUiThread { startTts() }
        }

        @JavascriptInterface
        fun requestPauseTts() {
            activity.runOnUiThread { pauseTts() }
        }

        @JavascriptInterface
        fun requestResumeTts() {
            activity.runOnUiThread { resumeTts() }
        }

        @JavascriptInterface
        fun requestStopTts() {
            activity.runOnUiThread { stopTts() }
        }

        @JavascriptInterface
        fun requestNarration(command: String, arg: String) {
            activity.runOnUiThread {
                if (SystemClock.uptimeMillis() - lastTouchUpUptime > USER_GESTURE_WINDOW_MS) return@runOnUiThread
                // A later page Play or Pause supersedes a Play still waiting for its overlay.
                if (command == "play" || command == "pause") pageNarrationPlayToken++
                val token = pageNarrationPlayToken
                if (command == "play") {
                    // A new Play follows the chapter being read, not one an earlier session left bound.
                    val replay = {
                        if (token == pageNarrationPlayToken && narration.available) {
                            stopTtsForNarration()
                            narration.handleCommand(command, arg)
                        }
                    }
                    if (!narration.sessionActive && awaitNarrationLookup(explicit = true, retry = replay)) {
                        return@runOnUiThread
                    }
                    replay()
                    return@runOnUiThread
                }
                narration.handleCommand(command, arg)
            }
        }

        @JavascriptInterface
        fun requestSetProgress(percent: Int) {
            activity.runOnUiThread { setProgressPercent(percent) }
        }

        @JavascriptInterface
        fun storageEnabled(): Boolean = storage.enabled

        @JavascriptInterface
        fun storageGet(key: String): String? = storage.get(key)

        @JavascriptInterface
        fun storageSet(key: String, value: String): Boolean = storage.set(key, value)

        @JavascriptInterface
        fun storageRemove(key: String) = storage.remove(key)

        @JavascriptInterface
        fun storageKeys(): String = storage.keys().joinToString(",", "[", "]") { quoteForJson(it) }

        @JavascriptInterface
        fun storageSetAsset(key: String, dataUrl: String): String? = try {
            storage.putAsset(key, dataUrl)
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "NovelWebViewViewer: storageSetAsset($key) failed: ${e.message}" }
            null
        }

        @JavascriptInterface
        fun storageAssetUrl(key: String): String? = storage.assetUrl(key)

        @JavascriptInterface
        fun storageRemoveAsset(key: String) = storage.removeAsset(key)
    }

    private fun setJsLoadingNext() {
        evaluateJavascriptSafe(
            "(function(){ if (window.$TSUNDOKU_OBJECT_NAME && window.$TSUNDOKU_OBJECT_NAME.runtime && window.$TSUNDOKU_OBJECT_NAME.runtime.setLoadingNext) window.$TSUNDOKU_OBJECT_NAME.runtime.setLoadingNext(false); })();",
            null,
        )
    }

    private fun setJsNoMoreChapters(value: Boolean) {
        evaluateJavascriptSafe(
            "(function(){ if (window.$TSUNDOKU_OBJECT_NAME && window.$TSUNDOKU_OBJECT_NAME.runtime && window.$TSUNDOKU_OBJECT_NAME.runtime.setNoMoreChapters) window.$TSUNDOKU_OBJECT_NAME.runtime.setNoMoreChapters($value); })();",
            null,
        )
    }

    // Releases paged-reader.js's edgeTransitionPending latch and hides its chevron when an edge
    // crossing found no adjacent chapter - no document reload is coming to clear them on its own.
    private fun releasePagedEdgeTransition() {
        evaluateJavascriptSafe(
            "(function(){ if (window.${JS_PAGED_RELEASE_EDGE_TRANSITION}) window.${JS_PAGED_RELEASE_EDGE_TRANSITION}(); })();",
            null,
        )
    }

    private fun releasePagedChapterSwitchIfPending() {
        if (pagedChapterSwitchPending) {
            pagedChapterSwitchPending = false
            releasePagedEdgeTransition()
        }
    }

    // Shared by loadNextChapter()/requestPrevChapter(): latches pagedChapterSwitchPending and
    // arms the watchdog, or releases the edge transition when there's no adjacent chapter to
    // switch to. Returns false when the caller should not proceed with the switch.
    private fun beginPagedEdgeCrossing(hasAdjacentChapter: Boolean): Boolean {
        if (pagedChapterSwitchPending) return false
        if (!hasAdjacentChapter) {
            releasePagedEdgeTransition()
            return false
        }
        pagedChapterSwitchPending = true
        schedulePagedChapterSwitchWatchdog()
        return true
    }

    // Safety net for pagedChapterSwitchPending: normally cleared by onPageFinished (success) or
    // displayError (failure), but a switch that silently no-ops before reaching either of those -
    // e.g. ReaderViewModel.loadAdjacent's own early-return paths - would otherwise leave the latch
    // stuck true forever, permanently blocking every later paged edge-crossing in both directions.
    private fun schedulePagedChapterSwitchWatchdog() {
        webView.postDelayed({
            if (pagedChapterSwitchPending) {
                logcat(LogPriority.WARN) {
                    "NovelWebViewViewer: paged chapter switch watchdog released a stuck latch"
                }
                pagedChapterSwitchPending = false
                releasePagedEdgeTransition()
            }
        }, PAGED_CHAPTER_SWITCH_WATCHDOG_MS)
    }

    // Lift the scroll-restore guard for [token] only if it's still the latest restore, and tell the
    // page to re-emit onChapterScrollUpdate so a chapter switch dropped while the guard was up isn't
    // lost (the JS callback is edge-triggered and won't re-fire for the same idx on its own).
    private fun liftRestoreGuard(token: Int) {
        if (token != scrollRestoreToken) return
        isRestoringScroll = false
        resumeTtsIfPending()
        evaluateJavascriptSafe(
            "(function(){ if (window.$TSUNDOKU_OBJECT_NAME && window.$TSUNDOKU_OBJECT_NAME.runtime && window.$TSUNDOKU_OBJECT_NAME.runtime.resetChapterTracking) window.$TSUNDOKU_OBJECT_NAME.runtime.resetChapterTracking(); })();",
            null,
        )
    }

    private fun resumeTtsIfPending() {
        if (!resumeTtsAfterRestore) return
        resumeTtsAfterRestore = false
        startTtsFromViewport()
    }

    private suspend fun awaitPageText(page: ReaderPage, loader: PageLoader, timeoutMs: Long): Boolean =
        NovelPageLoader.awaitPageText("NovelWebViewViewer", page, loader, timeoutMs, scope)

    /** @return false if content was rejected (empty/unusable); caller shows its own error for that. */
    private suspend fun displayContentImmediate(
        chapter: ReaderChapter,
        page: ReaderPage,
        isAppendOrPrepend: Boolean,
        isPrepend: Boolean,
    ): Boolean {
        if (isDestroyed) return false

        val rawContent = page.text
        if (rawContent.isNullOrBlank()) {
            if (!isAppendOrPrepend) {
                displayError(Exception(activity.stringResource(TDMR.strings.novel_error_empty_chapter)))
            }
            return false
        }

        val chapterId = chapter.chapter.id ?: return false

        val cfg = ContentConfig.from(
            preferences,
            RenderTarget.WEB_VIEW,
            chapter.chapter.url,
            chapter.chapter.name,
        )
        val translator: (suspend (String) -> String)? =
            if (activity.isTranslationEnabled()) { c -> activity.translateContentIfEnabled(c, chapterId) } else null
        val processed = withContext(Dispatchers.Default) {
            contentPipeline.process(rawContent, cfg, translator)
        }
        // Raw HTML wasn't blank, but the pipeline's selectors can still extract it to nothing.
        if (!NovelProgress.isUsableChapterText(processed.text)) {
            if (!isAppendOrPrepend) {
                displayError(Exception(activity.stringResource(TDMR.strings.novel_error_empty_chapter)))
            }
            return false
        }
        imageCache.schedulePrefetch(processed.text, chapterId, page.chapter.pageLoader)

        withContext(Dispatchers.Main) {
            if (isDestroyed) return@withContext

            if (isAppendOrPrepend && preferences.novelInfiniteScroll.get()) {
                // Queue add and DOM insert share one guard: a redundant append for the same
                // chapter would otherwise skip the queue add but still re-insert the DOM copy,
                // corrupting chapterBoundaries.
                if (!loadedChapterIds.contains(chapterId)) {
                    if (isPrepend) {
                        return@withContext
                    }
                    chapterQueue.append(chapter)
                    appendHtmlContent(
                        processed,
                        chapterId,
                        chapter.chapter.name,
                        chapter.chapter.chapterNumber,
                        chapter.chapter.url,
                    )
                }
            } else {
                loadHtmlContent(processed, chapter)
                chapterQueue.reset(chapter)
            }
        }
        return true
    }

    /**
     * Fetch and cache the next chapter without appending to the DOM.
     * Called when the JS scroll threshold fires during TTS auto-play so the chapter is
     * immediately available when TTS finishes the current one.
     */
    private suspend fun preFetchNextChapterForTts() {
        if (!isTtsHandoffIdle()) return
        val anchor = loadedChapters.lastOrNull() ?: currentChapters?.currChapter ?: return
        // Claimed before the first suspension so concurrent triggers stop at the isIdle guard, and
        // compared by identity so a prefetch outliving stopTts or a coalesce timeout changes nothing.
        val claim = TtsHandoffState.PreFetching(anchorChapterId = anchor.chapter.id)
        handoffState = claim
        try {
            val preparedChapter = activity.viewModel.prepareNextChapterForInfiniteScroll(anchor)
            if (preparedChapter == null) {
                // A newer start may have set its own midpoint meanwhile
                if (handoffState === claim) ttsMidpointChunkIndex = null
                return
            }
            val nextId = preparedChapter.chapter.id ?: return
            if (loadedChapterIds.contains(nextId)) return

            val page = preparedChapter.pages?.firstOrNull() ?: return
            val loader = page.chapter.pageLoader ?: return

            logcat(LogPriority.DEBUG) { "TTS (WebView): Pre-fetching next chapter ${preparedChapter.chapter.name}" }
            val loaded = awaitPageText(page = page, loader = loader, timeoutMs = 30_000)
            if (loaded) {
                withContext(Dispatchers.Main) {
                    if (handoffState === claim && !loadedChapterIds.contains(nextId)) {
                        cachedAnchorChapterId = anchor.chapter.id
                        handoffState = TtsHandoffState.Cached(Pair(preparedChapter, page))
                        prefetchCompletedSignal.tryEmit(Unit)
                        logcat(LogPriority.DEBUG) {
                            "TTS (WebView): Cached next chapter ${preparedChapter.chapter.name}"
                        }
                    }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "TTS (WebView): Pre-fetch failed: ${e.message}" }
        } finally {
            // Drop back to Idle if we never reached Cached (e.g. load failed), and let a waiting append go on.
            if (handoffState === claim) {
                handoffState = TtsHandoffState.Idle
                ttsPrefetchRetryAtMs = SystemClock.elapsedRealtime() + TTS_PREFETCH_RETRY_COOLDOWN_MS
                prefetchCompletedSignal.tryEmit(Unit)
            }
        }
    }

    /**
     * Append the next chapter to the WebView, using the pre-fetched cache if
     * available. [silent] suppresses the inline "Loading…" banner - set it
     * when this is invoked from the TTS auto-advance path so the user doesn't
     * see the banner flash during TTS chapter handoff (errors still surface
     * via `showInlineError`). The JS-driven scroll trigger path uses the
     * default (`silent = false`) so the user gets the loading hint when they
     * scroll to the threshold themselves.
     */
    private suspend fun appendNextChapterIfAvailable(silent: Boolean = false): Boolean {
        // TTS only needs the chapter after the one it read; a scroll append may have brought it in already.
        if (silent && ttsNextChapterLoaded()) return true
        isTtsHandoffIdle()
        val cached = handoffState.cachedOrNull
        if (cached != null) {
            handoffState = TtsHandoffState.Idle
            val (preparedChapter, page) = cached
            val nextId = preparedChapter.chapter.id ?: return false
            // A prefetch that raced a cold append caches a chapter that is already in the DOM; that
            // counts as appended so TTS moves onto it, even when it is the novel's last chapter.
            if (loadedChapterIds.contains(nextId)) return true
            logcat(LogPriority.DEBUG) {
                "NovelWebViewViewer: using pre-fetched chapter $nextId (${preparedChapter.chapter.name})"
            }
            val displayed = try {
                displayContentImmediate(preparedChapter, page, isAppendOrPrepend = true, isPrepend = false)
            } finally {
                if (!silent) inlineFeedback.hideInlineLoading(isPrepend = false)
                setJsLoadingNext()
            }
            if (!displayed) {
                inlineFeedback.showInlineError(
                    activity.stringResource(TDMR.strings.novel_error_couldnt_load_next_chapter),
                    isPrepend = false,
                    onRetry = ::retryAppendNextChapter,
                )
                return false
            }
            logcat(LogPriority.INFO) {
                "NovelWebViewViewer: Successfully appended pre-fetched chapter ${preparedChapter.chapter.name}"
            }
            return true
        }

        // Coalesce with an in-flight TTS pre-fetch: if one is running, wait for
        // it to complete instead of starting a second fetch + showing loading.
        if (silent && handoffState.isPreFetching) {
            logcat(LogPriority.DEBUG) { "NovelWebViewViewer: TTS append waiting on in-flight pre-fetch" }
            withTimeoutOrNull(5_000L) { prefetchCompletedSignal.first() }
            if (!ttsController.isTtsAutoPlay) return false
            if (ttsNextChapterLoaded()) return true
            if (handoffState.cachedOrNull != null) {
                // Cache populated while we waited - recurse to take the cache path.
                return appendNextChapterIfAvailable(silent = true)
            }
            // Timed out: the prefetch is still running but we're proceeding with a
            // cold fetch. Clear PreFetching now so the racing prefetch coroutine
            // cannot later set handoffState = Cached for a chapter we're about to
            // load here - that stale entry would confuse the *next* TTS handoff.
            handoffState = TtsHandoffState.Idle
        }

        val anchor = loadedChapters.lastOrNull() ?: currentChapters?.currChapter ?: run {
            logcat(LogPriority.ERROR) {
                "NovelWebViewViewer: appendNext failed, no anchor chapter (loadedCount=${loadedChapters.size})"
            }
            inlineFeedback.showInlineError(
                activity.stringResource(TDMR.strings.novel_error_no_anchor_chapter),
                isPrepend = false,
                onRetry = ::retryAppendNextChapter,
            )
            return false
        }
        logcat(LogPriority.DEBUG) {
            "NovelWebViewViewer: appendNext starting from anchor=${anchor.chapter.id}/${anchor.chapter.name}"
        }

        val preparedChapter = activity.viewModel.prepareNextChapterForInfiniteScroll(anchor) ?: run {
            logcat(LogPriority.WARN) { "NovelWebViewViewer: No next chapter available after ${anchor.chapter.name}" }
            // Surface once, then latch so the scroll handler stops re-triggering at the last chapter.
            if (!reachedNovelEnd) {
                inlineFeedback.showInlineError(
                    activity.stringResource(TDMR.strings.novel_error_no_next_chapter_available),
                    isPrepend = false,
                )
            }
            reachedNovelEnd = true
            setJsNoMoreChapters(true)
            return false
        }
        val nextId = preparedChapter.chapter.id ?: run {
            logcat(LogPriority.ERROR) { "NovelWebViewViewer: prepared next chapter has null id" }
            inlineFeedback.showInlineError(
                activity.stringResource(TDMR.strings.novel_error_chapter_no_id),
                isPrepend = false,
                onRetry = ::retryAppendNextChapter,
            )
            return false
        }
        logcat(LogPriority.DEBUG) { "NovelWebViewViewer: prepared next=$nextId/${preparedChapter.chapter.name}" }

        if (loadedChapterIds.contains(nextId)) {
            logcat(LogPriority.DEBUG) { "NovelWebViewViewer: next chapter $nextId already loaded, skipping" }
            return true
        }

        val page = preparedChapter.pages?.firstOrNull() ?: run {
            val prepareError = (preparedChapter.state as? ReaderChapter.State.Error)?.error
            logcat(LogPriority.ERROR) {
                "NovelWebViewViewer: No page in prepared next chapter, prepareError=$prepareError"
            }
            if (prepareError != null) {
                inlineFeedback.showInlineError(prepareError, isPrepend = false, onRetry = ::retryAppendNextChapter)
            } else {
                inlineFeedback.showInlineError(
                    activity.stringResource(TDMR.strings.novel_error_no_page_in_next_chapter),
                    isPrepend = false,
                    onRetry = ::retryAppendNextChapter,
                )
            }
            return false
        }
        val loader = page.chapter.pageLoader ?: run {
            logcat(LogPriority.ERROR) { "NovelWebViewViewer: No page loader for next chapter" }
            inlineFeedback.showInlineError(
                activity.stringResource(TDMR.strings.novel_error_no_loader_next_chapter),
                isPrepend = false,
                onRetry = ::retryAppendNextChapter,
            )
            return false
        }

        if (!silent) inlineFeedback.showInlineLoading(isPrepend = false)
        try {
            logcat(LogPriority.DEBUG) {
                "NovelWebViewViewer: loading page for next chapter $nextId, state=${page.status}"
            }
            val loadError: Throwable? = try {
                val loaded = awaitPageText(page = page, loader = loader, timeoutMs = 30_000)
                if (loaded) {
                    null
                } else {
                    (page.status as? Page.State.Error)?.error
                        ?: Exception(activity.stringResource(TDMR.strings.novel_error_couldnt_load_next_chapter))
                }
            } catch (_: TimeoutCancellationException) {
                logcat(LogPriority.ERROR) { "NovelWebViewViewer: Timed out loading next chapter page after 30s" }
                java.util.concurrent.TimeoutException(
                    activity.stringResource(TDMR.strings.novel_error_timeout_next_chapter),
                )
            } catch (_: CancellationException) {
                logcat(LogPriority.DEBUG) { "NovelWebViewViewer: appendNext cancelled" }
                return false
            } catch (e: Exception) {
                logcat(LogPriority.ERROR) { "NovelWebViewViewer: Error loading next chapter page: ${e.message}" }
                e
            }

            if (loadError != null) {
                inlineFeedback.showInlineError(
                    loadError,
                    isPrepend = false,
                    onRetry = ::retryAppendNextChapter,
                )
                return false
            }

            logcat(LogPriority.DEBUG) {
                "NovelWebViewViewer: appending content for chapter $nextId ts=${System.currentTimeMillis()} ttsCurrentChunkIndex=${ttsController.ttsCurrentChunkIndex} ttsResumeChunkIndex=${ttsController.ttsResumeChunkIndex} ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex} ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
            }
            val displayed = displayContentImmediate(preparedChapter, page, isAppendOrPrepend = true, isPrepend = false)
            if (!displayed) {
                inlineFeedback.showInlineError(
                    activity.stringResource(TDMR.strings.novel_error_couldnt_load_next_chapter),
                    isPrepend = false,
                    onRetry = ::retryAppendNextChapter,
                )
                return false
            }
            logcat(LogPriority.INFO) {
                "NovelWebViewViewer: Successfully appended next chapter ${preparedChapter.chapter.name}"
            }
            return true
        } finally {
            if (!silent) inlineFeedback.hideInlineLoading(isPrepend = false)
            setJsLoadingNext()
        }
    }

    /** Retries a failed infinite-scroll append; only invoked from the inline error banner's tap. */
    private fun retryAppendNextChapter() {
        if (isLoadingNext) return
        nextLoadRequiresManualRetry = false
        isLoadingNext = true
        appendJob = scope.launch {
            try {
                val ok = appendNextChapterIfAvailable()
                nextLoadRequiresManualRetry = !ok
            } finally {
                isLoadingNext = false
                setJsLoadingNext()
            }
        }
    }

    /**
     * Scroll to the top of the content
     */
    override fun scrollToTop() {
        webView.scrollTo(0, 0)
    }

    /**
     * Scroll by [fraction] of the viewport in [direction] (+1 down/forward, -1 up/back). Uses
     * window.innerHeight (CSS pixels) rather than container.height (device pixels): window.scrollBy
     * expects CSS pixels, so passing device pixels overshoots by devicePixelRatio and skips content
     * between taps.
     *
     * In paged mode this instead turns exactly one page via the paged-reader.js engine, which
     * handles overflow past the first/last page as a chapter switch itself - same single call site
     * for tap zones, volume keys, and the bottom-bar prev/next arrows.
     */
    private fun pageScrollBy(direction: Int, fraction: Double = 0.9) {
        if (isPagedModeActive()) {
            val action = if (direction < 0) "prevPage" else "nextPage"
            evaluateJavascriptSafe(
                "if (window.$TSUNDOKU_OBJECT_NAME && window.$TSUNDOKU_OBJECT_NAME.actions && " +
                    "window.$TSUNDOKU_OBJECT_NAME.actions.$action) " +
                    "window.$TSUNDOKU_OBJECT_NAME.actions.$action();",
            )
            return
        }
        val sign = if (direction < 0) "-" else ""
        evaluateJavascriptSafe("window.scrollBy(0, $sign(window.innerHeight * $fraction));")
    }

    override fun isPagedModeActive(): Boolean = preferences.novelPagedMode.get()

    // Overflow past the first or last page is a chapter switch inside paged-reader.js.
    override fun turnPage(forward: Boolean) = pageScrollBy(if (forward) 1 else -1)

    private var lastPreloadRequestedNextChapterId: Long? = null
    private var lastPreloadRequestedPrevChapterId: Long? = null

    private var pagedDragStartX = 0f
    private var pagedDragStartY = 0f
    private var pagedDragDetermined = false
    private var pagedDragActive = false

    // Live finger-follow for paged mode: forwards each touch move as a fraction of the WebView's
    // own width to paged-reader.js's JS_PAGED_DRAG_TO, which drives the transform in real time
    // (LNReader-style, instead of only reacting after a completed fling).
    private fun handlePagedDragTouch(event: MotionEvent, viewWidthPx: Int) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pagedDragStartX = event.x
                pagedDragStartY = event.y
                pagedDragDetermined = false
                pagedDragActive = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - pagedDragStartX
                val dy = event.y - pagedDragStartY
                if (!pagedDragDetermined) {
                    val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) {
                        pagedDragDetermined = true
                        pagedDragActive = kotlin.math.abs(dx) > kotlin.math.abs(dy)
                    }
                }
                if (pagedDragActive && viewWidthPx > 0) {
                    val fraction = dx / viewWidthPx.toFloat()
                    evaluateJavascriptSafe("if (window.${JS_PAGED_DRAG_TO}) window.${JS_PAGED_DRAG_TO}($fraction);")
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pagedDragActive && viewWidthPx > 0) {
                    // A cancelled gesture (parent intercept, multi-touch conflict, system gesture)
                    // isn't a real release - always snap back to the current page instead of
                    // committing whatever fraction the finger happened to be at.
                    val fraction = if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        0f
                    } else {
                        (event.x - pagedDragStartX) / viewWidthPx.toFloat()
                    }
                    evaluateJavascriptSafe(
                        "if (window.${JS_PAGED_DRAG_RELEASE}) window.${JS_PAGED_DRAG_RELEASE}($fraction);",
                    )
                }
                pagedDragDetermined = false
                pagedDragActive = false
            }
        }
    }

    override fun toggleAutoScroll() {
        if (isAutoScrolling) stopAutoScroll() else startAutoScroll()
    }

    private fun startAutoScroll() {
        isAutoScrolling = true
        autoScrollStartAttempt = 0
        issueAutoScrollStart(++autoScrollSession)
    }

    private fun issueAutoScrollStart(session: Int) {
        // Pref is half-steps (speed x2); level is 1.0..10.0 in 0.5 increments.
        val level = preferences.novelAutoScrollLevel()

        // Drive the scroll from a single in-page requestAnimationFrame loop instead of a Kotlin
        // timer that fires window.scrollBy over the JS bridge every 50ms: those round-trips arrive
        // with jittery timing and each moves a fixed integer step, which reads as stutter. The rAF
        // loop advances by (px/sec * frame delta) with sub-pixel accumulation for smooth motion, and
        // naturally pauses while the WebView is backgrounded (no frames), resuming without a jump via
        // the dt clamp. speed level (1..10) maps to CSS px/sec.
        val pxPerSec = level * 20
        val attempt = ++autoScrollStartAttempt
        evaluateJavascriptSafe(
            """
            (function() {
                var s = window.${JS_AUTO_SCROLL} || (window.${JS_AUTO_SCROLL} = {});
                s.pxPerSec = $pxPerSec;
                if (s.running) return;
                s.running = true;
                s.last = null;
                s.acc = 0;
                function step(ts) {
                    if (!s.running) return;
                    if (s.last === null) s.last = ts;
                    var dt = (ts - s.last) / 1000;
                    s.last = ts;
                    // Clamp so a long background gap (or first frame) can't jump the page.
                    if (dt > 0.05) dt = 0.05;
                    s.acc += s.pxPerSec * dt;
                    var whole = Math.floor(s.acc);
                    if (whole > 0) { window.scrollBy(0, whole); s.acc -= whole; }
                    s.raf = requestAnimationFrame(step);
                }
                s.raf = requestAnimationFrame(step);
            })();
            """.trimIndent(),
            null,
        )
        // Confirm the in-page loop actually started: evaluateJavascript is silently dropped when the
        // JS context isn't ready, which would leave isAutoScrolling stuck on with no motion. Query the
        // loop's own flag; retry a few times, then give up and clear isAutoScrolling so the state
        // reflects reality. s.running stays true while backgrounded (rAF paused), so this won't
        // false-negative on a paused page.
        webView.postDelayed({
            if (!isAutoScrolling || session != autoScrollSession || attempt != autoScrollStartAttempt) {
                return@postDelayed
            }
            evaluateJavascriptSafe(
                "(function(){ return !!(window.${JS_AUTO_SCROLL} && window.${JS_AUTO_SCROLL}.running); })();",
            ) { running ->
                if (!isAutoScrolling || session != autoScrollSession || attempt != autoScrollStartAttempt) {
                    return@evaluateJavascriptSafe
                }
                if (running != "true") {
                    if (autoScrollStartAttempt < AUTO_SCROLL_MAX_START_ATTEMPTS) {
                        issueAutoScrollStart(session)
                    } else {
                        isAutoScrolling = false
                        logcat(LogPriority.WARN) { "NovelWebViewViewer: autoscroll failed to start, giving up" }
                    }
                }
            }
        }, AUTO_SCROLL_START_VERIFY_MS)
    }

    override fun stopAutoScroll() {
        isAutoScrolling = false
        ++autoScrollSession
        evaluateJavascriptSafe(
            """
            (function() {
                var s = window.${JS_AUTO_SCROLL};
                if (s) { s.running = false; if (s.raf) cancelAnimationFrame(s.raf); }
            })();
            """.trimIndent(),
            null,
        )
    }

    override fun isAutoScrollActive(): Boolean = isAutoScrolling

    override fun getProgressPercent(): Int {
        return NovelProgress.progressToPercent(lastSavedProgress)
    }

    override fun setProgressPercent(percent: Int) {
        val progress = percent.coerceIn(0, 100)
        lastSavedProgress = progress / 100f
        // An explicit user seek is a real sample, so drop the backward-entry baseline hold or a
        // flush on pause right after would skip persisting this position.
        awaitingFirstScrollSample = false
        // Suppress the scroll->slider echo so the async, throttled onScrollUpdate from this
        // programmatic scroll can't fight the user's finger.
        lastUserSeekAt = System.currentTimeMillis()

        if (isPagedModeActive()) {
            // Dragging the slider is the paged-mode jump-to-page mechanism: convert the percent
            // to a page via the same ratio math restoreScrollPosition uses, against the CURRENT
            // pageCount (not a raw saved page index), so it's correct regardless of font size etc.
            evaluateJavascriptSafe(
                "if (window.${JS_PAGED_REPAGINATE}) window.${JS_PAGED_REPAGINATE}($progress / 100);",
            )
            return
        }

        evaluateJavascriptSafe(
            """
            (function() {
                var frac = $progress / 100;
                var viewport = window.innerHeight || document.documentElement.clientHeight;
                var boundaries = window.$TSUNDOKU_OBJECT_NAME?.runtime?.$TSUNDOKU_CHAPTER_BOUNDARIES_KEY || [];
                if (boundaries.length > 1) {
                    // The slider shows per-chapter progress, so seek within the current chapter
                    // (not the whole loaded document) or the landing point won't match the display.
                    var scrollTop = window.scrollY || document.documentElement.scrollTop || 0;
                    var idx = 0;
                    for (var i = 0; i < boundaries.length; i++) {
                        if (scrollTop >= boundaries[i].startOffset) idx = i; else break;
                    }
                    var b = boundaries[idx];
                    var isLast = idx === boundaries.length - 1;
                    var effectiveHeight = Math.max(b.height - (isLast ? viewport : 0), 1);
                    window.scrollTo(0, b.startOffset + effectiveHeight * frac);
                } else {
                    var docHeight = Math.max(
                        document.documentElement.scrollHeight,
                        document.body ? document.body.scrollHeight : 0
                    );
                    window.scrollTo(0, (docHeight - viewport) * frac);
                }
                // A programmatic scrollTo does not reliably fire the page's 'scroll' listener, so the
                // infinite-scroll threshold check (which lives there) never runs. Dispatch one so a
                // slider jump to the chapter end still triggers the next-chapter load.
                window.dispatchEvent(new Event('scroll'));
            })();
            """.trimIndent(),
            null,
        )
    }

    fun reloadChapter() {
        // An infinite-scroll append makes a chapter active in the view model only, so its state names
        // the chapter being read.
        val chapters = activity.viewModel.state.value.viewerChapters ?: currentChapters ?: return
        chapterQueue.clear()
        currentChapterIndex = 0
        setChapters(chapters)
    }

    // The dragged point of a start waiting for TTS or the page; null for a tap.
    private var pendingTtsPoint: Pair<Float, Float>? = null
    private var pendingTtsParagraph: Int? = null
    private var pendingTtsResumeStart = false
    private var pendingTtsResumeParagraph: Int? = null
    private var pendingTtsResumePoint: Pair<Float, Float>? = null
    private var requestedTtsParagraph: Int? = null
    private var requestedTtsPoint: Pair<Float, Float>? = null

    private fun clearPendingTtsResume() {
        pendingTtsResumeStart = false
        pendingTtsResumeParagraph = null
        pendingTtsResumePoint = null
    }

    // Bumped by every point start and by stopTts, so a JavaScript callback only speaks for its own request.
    private var ttsPointStartGeneration = 0

    private fun replayPendingPointStart() {
        val point = pendingTtsPoint
        val paragraph = pendingTtsParagraph
        pendingTtsPoint = null
        pendingTtsParagraph = null
        readFromPoint(point?.first, point?.second, paragraph)
    }

    private fun ensureTtsInitialized() {
        ttsController.ensureInitialized()
    }

    // An explicit start replaces a chapter handoff still loading the next page.
    private fun cancelNarrationPageHandoff() {
        if (narrationHandoffLoadJob == null && !narration.handoffArmed) return
        activity.cancelHandoffNavigation()
        narrationHandoffLoadJob?.cancel()
        narrationHandoffLoadJob = null
        narration.disarmAutoPlay()
    }

    private fun stopTtsForNarration() {
        ttsPointStartGeneration++
        narrationStartGeneration++
        cancelNarrationPageHandoff()
        pendingTtsAutoStartOnLoad = false
        pendingTtsPoint = null
        pendingTtsParagraph = null
        requestedTtsParagraph = null
        requestedTtsPoint = null
        clearPendingTtsResume()
        if (!ttsController.isTtsAutoPlay && !ttsController.isSpeaking() && !ttsController.isPaused() &&
            ttsController.pendingStartRequest == null
        ) {
            return
        }
        ttsStopGeneration++
        handoffState = TtsHandoffState.Idle
        ttsController.stop()
        dispatchTtsState()
    }

    override fun startTts() {
        clearPendingTtsResume()
        // Claimed before the lookup wait, so an older drop's callback can't replace this Play.
        ttsPointStartGeneration++
        if (awaitNarrationLookup(retry = ::startTts)) return
        if (narration.useNarration) {
            stopTtsForNarration()
            narration.play()
            return
        }
        if (!webChapterContentReady && canNarrate()) {
            // The loading chapter's overlay decides between narration and TTS once it is rendered.
            // The latest deferred start wins over an earlier read-from-here.
            pendingTtsAutoStartOnLoad = true
            pendingTtsPoint = null
            pendingTtsParagraph = null
            if (ttsController.pendingStartRequest == TtsController.StartRequest.VIEWPORT) {
                ttsController.pendingStartRequest = null
            }
            return
        }
        ensureTtsInitialized()

        if (!ttsController.ttsInitialized) {
            logcat(LogPriority.WARN) { "TTS (WebView): Not initialized yet, waiting..." }
            ttsController.pendingStartRequest = TtsController.StartRequest.NORMAL
            return
        }

        ttsController.pendingStartRequest = null
        cancelNarrationPageHandoff()
        if (narration.sessionActive) narration.stop()
        ttsController.isTtsAutoPlay = true
        dispatchTtsState()
        if (!webChapterContentReady) {
            // Loading indicator still up; reading the body now would speak the placeholder
            // and auto-advance. Defer; onPageFinished starts TTS once content is rendered.
            pendingTtsAutoStartOnLoad = true
            return
        }
        val (chapterIdx, chapterId) = getTtsChapterContext()
        val imageMode = preferences.novelTtsReadImages.get()
        val generation = ttsPointStartGeneration
        evaluateJavascriptSafe(ttsTextExtractionJs(includeTtsImages, imageMode)) { result ->
            if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
            val text = unescapeJsResult(result)

            if (text.isNotBlank() && text != "null") {
                logcat(LogPriority.DEBUG) { "TTS (WebView): Starting to speak ${text.length} characters" }
                ttsChunksImageMode = imageMode
                ttsChunksDetectionFix = preferences.novelTtsTextDetectionFix.get()
                ttsController.speak(text, chapterIdx, chapterId)
                resolveTtsMidpointChunk(chapterId)

                // Inf-scroll TTS reads in place; the JS scroll threshold that normally kicks
                // the prefetch may never fire. Start it when playback begins on the last loaded
                // chapter so the next chapter is cached before onLastChunkDone hands off,
                // instead of stalling on a cold fetch. Idempotent via the handoffState guard.
                if (preferences.novelInfiniteScroll.get() &&
                    !isPagedModeActive() &&
                    isTtsHandoffIdle() &&
                    loadedChapters.getOrNull(chapterIdx + 1) == null
                ) {
                    scope.launch { preFetchNextChapterForTts() }
                }
            } else {
                logcat(LogPriority.WARN) { "TTS (WebView): No text to speak" }
                // Autoplay was set above but nothing was queued: publish the stopped state
                // instead of leaving the UI waiting on a session that can never start.
                stopTts()
            }
        }
    }

    // A failed prefetch retries on a later chunk once the cooldown has passed.
    private fun prefetchIfPastMidpoint(chunkIndex: Int) {
        val midpoint = ttsMidpointChunkIndex ?: return
        if (preferences.novelInfiniteScroll.get() &&
            !isPagedModeActive() &&
            isTtsHandoffIdle() &&
            chunkIndex >= midpoint &&
            SystemClock.elapsedRealtime() >= ttsPrefetchRetryAtMs &&
            loadedChapters.getOrNull(ttsController.ttsPlaybackChapterIndex + 1) == null
        ) {
            scope.launch { preFetchNextChapterForTts() }
        }
    }

    private fun resolveTtsMidpointChunk(chapterId: Long?) {
        ttsMidpointChunkIndex = null
        ttsPrefetchRetryAtMs = 0L
        val chunkParagraphIndexes = ttsController.ttsChunkParagraphIndexes
        if (chapterId == null) {
            ttsMidpointChunkIndex = TtsTextUtils.midpointChunkIndex(chunkParagraphIndexes, null)
            return
        }
        evaluateJavascriptSafe(ttsChapterParagraphRangeJs(chapterId)) { result ->
            if (ttsController.ttsChunkParagraphIndexes !== chunkParagraphIndexes) return@evaluateJavascriptSafe
            val bounds = unescapeJsResult(result).split(',').mapNotNull { it.trim().toIntOrNull() }
            val range = if (bounds.size == 2 && bounds[0] >= 0) bounds[0]..bounds[1] else null
            ttsMidpointChunkIndex = TtsTextUtils.midpointChunkIndex(chunkParagraphIndexes, range)
            // Playback may already be past the midpoint, e.g. a viewport start, before it was known.
            prefetchIfPastMidpoint(ttsController.ttsCurrentChunkIndex)
        }
    }

    /** "first,last" indexes, in the TTS extraction paragraph list, of the paragraphs inside [chapterId]. */
    private fun ttsChapterParagraphRangeJs(chapterId: Long): String = """
        (function() {
            var els = $TTS_COLLECT_PARAGRAPHS_JS;
            var sel = '$CHAPTER_TAG_NAME[$CHAPTER_ID_ATTR="$chapterId"]';
            var first = -1, last = -1;
            for (var i = 0; i < els.length; i++) {
                if (els[i].closest(sel)) {
                    if (first < 0) first = i;
                    last = i;
                }
            }
            return first + ',' + last;
        })();
    """.trimIndent()

    override fun stopTts() {
        activity.cancelHandoffNavigation()
        narrationHandoffLoadJob?.cancel()
        narrationHandoffLoadJob = null
        // A narration handoff still appending the next chapter ends with the playback.
        narrationAppendJob?.cancel()
        narrationAppendJob = null
        if (narration.sessionActive) narration.stop()
        logcat(LogPriority.DEBUG) {
            "TTS (WebView): stopTts called ts=${System.currentTimeMillis()} currentChapterIndex=$currentChapterIndex, ttsCurrentChunkIndex=${ttsController.ttsCurrentChunkIndex}, ttsResumeChunkIndex=${ttsController.ttsResumeChunkIndex}, ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex}, ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
        }
        resumeTtsAfterRestore = false
        pendingTtsAutoStartOnLoad = false
        pendingTtsPoint = null
        pendingTtsParagraph = null
        clearPendingTtsResume()
        requestedTtsParagraph = null
        requestedTtsPoint = null
        ttsPointStartGeneration++
        // A chapter load in flight still has to finish setting up the reader, so docState stays as is.
        ttsController.stop()
        handoffState = TtsHandoffState.Idle
        ttsMidpointChunkIndex = null
        ttsChunksImageMode = null
        ttsChunksDetectionFix = null
        ttsPrefetchRetryAtMs = 0L
        ttsStopGeneration++
        prefetchCompletedSignal.tryEmit(Unit)
        dispatchTtsState()
        // stopTts also runs when a start ended up empty (blank extraction or a deferred start
        // whose chapter produced no chunks): the activity pinned isTtsActive = true in
        // startReadAloud, so it must be told to re-read the viewer state, or the controls and
        // the background sync keep showing a session that was never going to speak.
        activity.onNarrationStateChanged()
        // The loadNextChapter TTS branch skips the JS-latch release, so after a threshold hit during
        // playback runtime.loadingNext stays true and scroll-driven appending never re-fires. Clear
        // it so infinite scroll resumes once TTS is off, but not while a real append is in flight:
        // that append still owns the latch and will release it, and clobbering it here would let a
        // second scroll launch a duplicate append.
        if (appendJob?.isActive != true && !narrationOwnsLoadingLatch) {
            isLoadingNext = false
            setJsLoadingNext()
        }
        // Don't clear the end-of-novel latch if it's already set: loadNextChapterForTts() calls
        // stopTts() right after appendNextChapterIfAvailable() sets reachedNovelEnd on a genuine
        // "no next chapter" result, and resetting it here would let the next scroll event re-fetch
        // and re-show the "No next chapter available" error a second time.
        if (!reachedNovelEnd) {
            setJsNoMoreChapters(false)
        }
    }

    override fun pauseTts() {
        ttsPointStartGeneration++
        if (narration.sessionActive) {
            narration.pause()
            return
        }
        logcat(LogPriority.DEBUG) {
            "TTS (WebView): pauseTts called ts=${System.currentTimeMillis()} currentChapterIndex=$currentChapterIndex, ttsCurrentChunkIndex=${ttsController.ttsCurrentChunkIndex}, ttsResumeChunkIndex=${ttsController.ttsResumeChunkIndex}, ttsPlaybackChapterIndex=${ttsController.ttsPlaybackChapterIndex}, ttsPlaybackChapterId=${ttsController.ttsPlaybackChapterId}"
        }
        val waitsOnInit = ttsController.pendingStartRequest != null
        if (waitsOnInit || (ttsController.isTtsAutoPlay && !ttsController.isSpeaking() && !ttsController.isPaused())) {
            val paragraph = pendingTtsParagraph ?: requestedTtsParagraph
            pendingTtsResumeStart = true
            pendingTtsResumeParagraph = paragraph
            pendingTtsResumePoint = (pendingTtsPoint ?: requestedTtsPoint).takeIf { paragraph == null }
            pendingTtsAutoStartOnLoad = false
            ttsController.pendingStartRequest = null
            pendingTtsPoint = null
            pendingTtsParagraph = null
        }
        ttsController.pause()
        dispatchTtsState()
    }

    override fun resumeTts() {
        if (narration.sessionActive) {
            narration.resume()
            return
        }
        if (pendingTtsResumeStart) {
            val paragraph = pendingTtsResumeParagraph
            val point = pendingTtsResumePoint
            clearPendingTtsResume()
            when {
                paragraph != null -> readFromPoint(null, null, paragraph)
                point != null -> readFromPoint(point.first, point.second)
                else -> startTts()
            }
            return
        }
        val chunksImageMode = ttsChunksImageMode
        val chunksDetectionFix = ttsChunksDetectionFix
        val imageModeStale = chunksImageMode != null && chunksImageMode != preferences.novelTtsReadImages.get()
        val detectionFixStale = chunksDetectionFix != null &&
            chunksDetectionFix != preferences.novelTtsTextDetectionFix.get()
        if (ttsController.isPaused() && ttsController.ttsChunks.isNotEmpty() &&
            (imageModeStale || detectionFixStale)
        ) {
            // A Pause during an extraction restart invalidated that restart, leaving chunks
            // extracted with a previous image-announcement or detection-fix mode. Rebuild them
            // before resuming so Resume does not replay old-mode audio; the restart commits
            // unpaused because this is a Resume. When the document has no images and only the
            // image mode changed, the extraction is identical for every mode, so a plain resume
            // is the fallback rather than staying paused.
            val generation = ++ttsPointStartGeneration
            val paragraph = ttsController.getParagraphProgress().first
            if (!imageModeStale) {
                // Only the detection mode is stale: the rebuild does not depend on images.
                restartTtsExtractionFrom(paragraph, stayPaused = false)
                return
            }
            evaluateJavascriptSafe("!!document.querySelector('img');") { result ->
                if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
                if (unescapeJsResult(result) == "true" || detectionFixStale) {
                    // The restart commits speech after its JS round trips and dispatches the
                    // state there, once it reflects playback instead of the paused state here.
                    restartTtsExtractionFrom(paragraph, stayPaused = false)
                } else {
                    ttsChunksImageMode = preferences.novelTtsReadImages.get()
                    ttsController.resume()
                    dispatchTtsState()
                }
            }
            return
        }
        ttsController.resume()
        dispatchTtsState()
    }

    override fun ttsNextParagraph() {
        stepTtsParagraph(1)
    }

    override fun ttsPreviousParagraph() {
        stepTtsParagraph(-1)
    }

    private fun stepTtsParagraph(delta: Int) {
        if (narration.sessionActive) {
            narration.step(delta)
            return
        }
        ttsController.stepParagraph(delta) { startTtsFromViewport() }
        // Same as a seek: a step during a pending extraction restart replaces it from the
        // paragraph playback actually landed on.
        if (isTtsRestartPending()) {
            restartTtsExtractionFrom(ttsController.getParagraphProgress().first)
        }
    }

    private fun getTtsChapterContext(): Pair<Int, Long?> {
        val activeChapter = getCurrentTsundokuChapter()
            ?: currentPage?.chapter
            ?: return Pair(currentChapterIndex, null)
        return Pair(
            currentChapterIndex,
            activeChapter.chapter.id ?: currentPage?.chapter?.chapter?.id,
        )
    }

    override fun isNarrationAvailable(): Boolean = narration.available

    fun isNarrationPreferred(): Boolean = preferences.novelNarrationPreferred.get()

    /** Flips between narration and TTS, continuing a running session from its paragraph. Returns the new preference. */
    override fun toggleNarrationMode(): Boolean {
        // A running session switches away from the engine that owns it, whatever the saved preference says.
        val preferred = if (isTtsActive()) !narration.sessionActive else !preferences.novelNarrationPreferred.get()
        preferences.novelNarrationPreferred.set(preferred)
        if (isTtsActive()) switchReadingMode() else ttsPointStartGeneration++
        return preferred
    }

    private fun switchReadingMode(chapterId: Long? = null, spokenParagraph: Int? = null) {
        val generation = ++ttsPointStartGeneration
        if (!narration.sessionActive && preferences.novelNarrationPreferred.get() && chapterId == null) {
            // TTS paragraphs span every loaded chapter, so narration binds to the one being spoken.
            val spoken = ttsController.getParagraphProgress().first
            evaluateJavascriptSafe("($PARAGRAPH_CHAPTER_JS)($spoken);") { raw ->
                if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
                switchReadingMode(unescapeJsResult(raw).toLongOrNull() ?: NO_CHAPTER_ID, spoken)
            }
            return
        }
        if (awaitNarrationLookup(chapterId) { switchReadingMode(chapterId, spokenParagraph) }) return
        val fragmentId = if (narration.sessionActive) {
            narration.currentFragmentId ?: narration.boundChapterId?.let { "" }
        } else {
            null
        }
        val paragraph = if (narration.sessionActive) {
            null
        } else {
            spokenParagraph
                ?: ttsController.getParagraphProgress().first
        }
        val bound = narration.boundChapterId
        val boundId = bound ?: "null"
        when {
            narration.useNarration && paragraph != null -> {
                val ids = JSONArray(narration.fragmentIds)
                evaluateJavascriptSafe("($PARAGRAPH_TO_FRAGMENT_JS)($paragraph, $ids, $boundId);") { raw ->
                    if (generation != ttsPointStartGeneration || narration.boundChapterId != bound) {
                        return@evaluateJavascriptSafe
                    }
                    stopTts()
                    val id = raw.takeIf { it != "null" }?.let(::unescapeJsResult)?.takeIf { it.isNotBlank() }
                    if (id != null) narration.playFrom(id) else narration.play()
                }
            }
            !narration.useNarration && fragmentId != null -> {
                evaluateJavascriptSafe(
                    "($FRAGMENT_TO_PARAGRAPH_JS)(${JSONObject.quote(fragmentId)}, $boundId);",
                ) { raw ->
                    if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
                    stopTts()
                    readFromPoint(null, null, raw.trim('"').toIntOrNull())
                }
            }
            else -> {
                stopTts()
                if (paragraph != null) readFromPoint(null, null, paragraph) else startTts()
            }
        }
    }

    override fun isTtsPaused(): Boolean =
        if (narration.sessionActive) narration.paused else ttsController.isPaused() || pendingTtsResumeStart

    override fun isTtsSpeaking(): Boolean = if (narration.sessionActive) !narration.paused else ttsController.isSpeaking()

    /**
     * High-level "TTS session active" flag for the background-notification
     * sync. Stays `true` across the brief stop/restart gap inside
     * `stepParagraph` so the periodic sync doesn't tear down the foreground
     * service mid-step.
     */
    override fun isTtsActive(): Boolean =
        narration.sessionActive || ttsController.isTtsAutoPlay || ttsController.isSpeaking() ||
            ttsController.isPaused() || ttsController.isStarting()

    /** (paragraphIndex, paragraphCount) for the media notification's "paragraph N of M". */
    override fun getTtsParagraphProgress(): Pair<Int, Int> =
        if (narration.sessionActive) narration.progress else ttsController.getParagraphProgress()

    /** Media-notification seek-bar drag: jump straight to [paragraphIndex]. */
    override fun seekTtsToParagraph(paragraphIndex: Int) {
        if (narration.sessionActive) {
            narration.seekToIndex(paragraphIndex)
            return
        }
        ttsController.seekToParagraph(paragraphIndex)
        // A seek during a pending extraction restart replaces it: restart from the paragraph the
        // user jumped to instead of letting the stale index overwrite the seek.
        if (isTtsRestartPending()) restartTtsExtractionFrom(paragraphIndex)
    }

    override fun startTtsFromViewport() = readFromPoint(null, null)

    override fun startTtsAt(windowX: Float, windowY: Float) {
        val origin = IntArray(2)
        webView.getLocationInWindow(origin)
        @Suppress("DEPRECATION")
        val scale = webView.scale.takeIf { it > 0f } ?: 1f
        readFromPoint((windowX - origin[0]) / scale, (windowY - origin[1]) / scale)
    }

    private fun readFromPoint(x: Float?, y: Float?, paragraph: Int? = null, pointChapterId: Long? = null) {
        val generation = ++ttsPointStartGeneration
        clearPendingTtsResume()
        requestedTtsParagraph = null
        requestedTtsPoint = if (x != null && y != null) x to y else null
        if (!webChapterContentReady && canNarrate()) {
            // The loading chapter's overlay decides between narration and TTS once it is rendered.
            pendingTtsPoint = if (x != null && y != null) x to y else null
            pendingTtsParagraph = paragraph
            pendingTtsAutoStartOnLoad = false
            ttsController.pendingStartRequest = TtsController.StartRequest.VIEWPORT
            return
        }
        if (x != null && y != null && pointChapterId == null && canNarrate()) {
            // Appended chapters share the viewport, so the overlay is the one of the chapter under the point.
            val script = "window.__tdDropAnchor = document.elementFromPoint($x, $y); " +
                "window.__tdDropCaret = document.caretRangeFromPoint ? document.caretRangeFromPoint($x, $y) : null; " +
                "JSON.stringify({ chapter: ($POINT_CHAPTER_JS)($x, $y), " +
                "paragraph: ($READING_TARGET_JS)($x, $y, null, null) });"
            evaluateJavascriptSafe(script) { raw ->
                if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
                val json = runCatching { JSONObject(unescapeJsResult(raw)) }.getOrNull()
                val chapterId = json?.optString("chapter")?.toLongOrNull() ?: NO_CHAPTER_ID
                val anchor = paragraph ?: json?.optString("paragraph")?.toIntOrNull()
                readFromPoint(x, y, anchor, chapterId)
            }
            return
        }
        if (awaitNarrationLookup(pointChapterId) { readFromPoint(x, y, paragraph, pointChapterId) }) return
        if (narration.useNarration) {
            pendingTtsPoint = null
            val ids = JSONArray(narration.fragmentIds)
            val boundId = narration.boundChapterId
            val target = if (paragraph != null && x != null && y != null) {
                "($DROP_ANCHOR_TO_FRAGMENT_JS)($paragraph, $ids, ${boundId ?: "null"});"
            } else if (paragraph != null) {
                "($PARAGRAPH_TO_FRAGMENT_JS)($paragraph, $ids, ${boundId ?: "null"});"
            } else {
                "($READING_TARGET_JS)(${x ?: "null"}, ${y ?: "null"}, $ids, ${boundId ?: "null"});"
            }
            evaluateJavascriptSafe(target) { raw ->
                if (generation != ttsPointStartGeneration || narration.boundChapterId != boundId) {
                    return@evaluateJavascriptSafe
                }
                stopTtsForNarration()
                val id = raw.takeIf { it != "null" }?.let(::unescapeJsResult)?.takeIf { it.isNotBlank() }
                if (id != null) narration.playFrom(id) else narration.play()
            }
            return
        }
        pendingTtsPoint = if (x != null && y != null) x to y else null
        pendingTtsParagraph = paragraph
        ensureTtsInitialized()

        if (!ttsController.ttsInitialized) {
            logcat(LogPriority.WARN) { "TTS (WebView): Not initialized yet" }
            ttsController.pendingStartRequest = TtsController.StartRequest.VIEWPORT
            return
        }

        ttsController.pendingStartRequest = null
        cancelNarrationPageHandoff()
        if (narration.sessionActive) narration.stop()
        ttsController.isTtsAutoPlay = true
        dispatchTtsState()
        if (!webChapterContentReady) {
            // Still loading; defer so onPageFinished re-runs the viewport start once content is in.
            ttsController.pendingStartRequest = TtsController.StartRequest.VIEWPORT
            return
        }
        pendingTtsPoint = null
        pendingTtsParagraph = null
        if (paragraph != null) {
            speakFromParagraph(paragraph, generation)
            return
        }
        evaluateJavascriptSafe("($READING_TARGET_JS)(${x ?: "null"}, ${y ?: "null"}, null, null);") { rawIndex ->
            if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
            speakFromParagraph(rawIndex.trim('"').toIntOrNull() ?: 0, generation)
        }
    }

    private fun speakFromParagraph(paragraphIndex: Int, generation: Int, stayPaused: Boolean = false) {
        requestedTtsParagraph = paragraphIndex
        val imageMode = preferences.novelTtsReadImages.get()
        val extraction = ttsTextExtractionJs(includeTtsImages, imageMode)
            .trim().removeSuffix(";")
        val startParagraph = paragraphIndex.coerceAtLeast(0)
        val script = "JSON.stringify({ chapter: ($PARAGRAPH_CHAPTER_JS)($startParagraph), text: $extraction });"
        evaluateJavascriptSafe(script) { raw ->
            if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
            // This extraction is the live one: whichever restart registered the pending marker,
            // it is settled now (a superseding action bumps the generation, so a stale marker is
            // all that could remain here).
            pendingTtsRestart = null
            requestedTtsParagraph = null
            requestedTtsPoint = null
            val json = runCatching { JSONObject(unescapeJsResult(raw)) }.getOrNull()
            val paragraphChapterId = json?.optString("chapter")?.toLongOrNull()
            val paragraphChapterIndex = loadedChapters.indexOfFirst { it.chapter.id == paragraphChapterId }
            val (chapterIdx, chapterId) = if (paragraphChapterIndex >= 0) {
                paragraphChapterIndex to paragraphChapterId
            } else {
                getTtsChapterContext()
            }
            val text = json?.optString("text").orEmpty()

            if (text.isNotBlank() && text != "null") {
                ttsController.ttsViewportParagraphIndex = paragraphIndex.coerceAtLeast(0)
                ttsController.hasViewportStartOverride = true
                // [stayPaused] was captured before the JS round trips; a Resume during them must
                // not commit a stale paused state while the old audio continues, so reconcile
                // with the live pause state before committing.
                ttsChunksImageMode = imageMode
                ttsChunksDetectionFix = preferences.novelTtsTextDetectionFix.get()
                ttsController.speak(
                    text,
                    chapterIdx,
                    chapterId,
                    stayPaused = stayPaused && ttsController.isPaused(),
                )
                resolveTtsMidpointChunk(chapterId)
                // Publish the state now that speech actually commits (e.g. a paused-to-resume
                // image-mode rebuild): dispatching earlier would only republish the paused state.
                dispatchTtsState()
            } else {
                logcat(LogPriority.WARN) { "TTS (WebView): No text available for viewport start" }
                // A start/restart whose extraction came back empty must leave the session
                // stopped - no old audio running on stale chunks, and no "starting" state
                // stuck on autoplay with nothing queued.
                stopTts()
            }
        }
    }

    /**
     * The image-announcement mode changed mid-playback: re-extract with the new mode and restart
     * from the current paragraph. No-op when nothing is playing or the document has no images (a
     * restart would otherwise jump back to the paragraph start for no audible change).
     */
    private fun restartTtsForImageModeChange() {
        if (narration.sessionActive) return
        if (ttsController.ttsChunks.isEmpty()) return
        if (!ttsController.isSpeaking() && !ttsController.isPaused()) return
        restartTtsExtractionFrom(ttsController.getParagraphProgress().first)
    }

    /**
     * The TTS text-detection fix toggled mid-playback: the collected paragraph list changes with
     * it, so push the new flag into the page and restart from the current paragraph with the new
     * segmentation. Disabling the fix also unwraps any existing normalization wrappers right
     * away — independently of whether TTS is playing — so the page returns to the source's markup.
     */
    private fun restartTtsForDetectionFixChange() {
        val fixEnabled = preferences.novelTtsTextDetectionFix.get()
        pushTtsDetectionFixFlag()
        if (!fixEnabled) unwrapTtsDetectionLines()
        if (narration.sessionActive) return
        if (ttsController.ttsChunks.isEmpty()) return
        if (!ttsController.isSpeaking() && !ttsController.isPaused()) return
        // Goes through the pending-restart helper, so a seek or step during its JS round trips
        // replaces it from the paragraph playback actually landed on. Toggling a setting must not
        // resume a paused session (a Resume during the round trips is still honored by
        // speakFromParagraph's live commit-time check).
        restartTtsExtractionFrom(
            ttsController.getParagraphProgress().first,
            stayPaused = ttsController.isPaused(),
        )
    }

    /** Publishes the text-detection fix toggle to the page's paragraph collector. */
    private fun pushTtsDetectionFixFlag() {
        evaluateJavascriptSafe(
            "window.__tdTtsDetectionFix = ${preferences.novelTtsTextDetectionFix.get()};",
        )
    }

    /**
     * Removes every TTS line marker from the page (unwraps the multi-line wrappers, unmarks the
     * covered-parent lines) and invalidates the collection memo, so the next collection
     * re-normalizes (or, with the fix off, re-reads the legacy markup). Unwrapping moves the
     * wrapped children back to their original parents, so no content or in-progress edits are
     * lost.
     */
    private fun unwrapTtsDetectionLines() {
        evaluateJavascriptSafe(
            """
            (function() {
                var leftovers = document.querySelectorAll('td-tts-line');
                for (var i = 0; i < leftovers.length; i++) {
                    var line = leftovers[i];
                    var parent = line.parentNode;
                    if (!parent) continue;
                    while (line.firstChild) parent.insertBefore(line.firstChild, line);
                    parent.removeChild(line);
                }
                var marked = document.querySelectorAll('.td-tts-line');
                for (var j = 0; j < marked.length; j++) {
                    marked[j].classList.remove('td-tts-line');
                }
                window.__tdTtsWrappedKey = null;
            })();
            """.trimIndent(),
        )
    }

    // Image-announcement mode and text-detection-fix state the current ttsChunks were extracted
    // with, captured when their extraction script was built. resumeTts uses them to detect chunks
    // kept from a previous mode (a Pause during a restart invalidates that restart) and rebuilds
    // them instead of replaying old audio.
    private var ttsChunksImageMode: String? = null
    private var ttsChunksDetectionFix: Boolean? = null

    // Paragraph a pending extraction restart (image-mode or detection-fix change) will resume
    // from, tagged with the ttsPointStartGeneration it belongs to. A seek or step while one is
    // pending replaces it with a restart from the new paragraph, so the user's jump wins over the
    // index captured when the mode changed - the pending extraction's callback would otherwise
    // restart the captured paragraph even when both modes produce identical paragraphs. An entry
    // is stale once the generation moved on and is then ignored; it is cleared when the restart's
    // extraction commits.
    private var pendingTtsRestart: Pair<Int, Int>? = null

    private fun isTtsRestartPending(): Boolean =
        pendingTtsRestart?.second == ttsPointStartGeneration

    /**
     * Re-extracts the TTS text with the current preferences and restarts from [paragraphIndex].
     * Registered as the pending restart, so a seek or step during the JS round trips replaces it
     * from the paragraph playback actually landed on instead of the captured index.
     */
    private fun restartTtsExtractionFrom(paragraphIndex: Int, stayPaused: Boolean? = null) {
        val generation = ++ttsPointStartGeneration
        pendingTtsRestart = paragraphIndex to generation
        // A stale detection mode makes the rebuild necessary regardless of images: the paragraph
        // segmentation itself changed, so "no images" no longer means "extraction identical".
        val detectionFixStale = ttsChunksDetectionFix != null &&
            ttsChunksDetectionFix != preferences.novelTtsTextDetectionFix.get()
        evaluateJavascriptSafe("!!document.querySelector('img');") { result ->
            if (generation != ttsPointStartGeneration) return@evaluateJavascriptSafe
            if (unescapeJsResult(result) != "true" && !detectionFixStale) {
                // No images and only the image mode changed: the extraction is identical for
                // every mode, so no restart is needed (one would jump back to the paragraph
                // start for no audible change).
                pendingTtsRestart = null
                return@evaluateJavascriptSafe
            }
            // The pause state is read live at commit unless overridden: resumeTts does not bump
            // the generation, so a Resume during the JS round trips must not be rolled back into
            // a paused start.
            speakFromParagraph(
                paragraphIndex,
                generation,
                stayPaused = stayPaused ?: ttsController.isPaused(),
            )
        }
    }

    /**
     * Get the currently selected text from the WebView
     */
    fun getSelectedText(): String? {
        var selectedText: String? = null
        evaluateJavascriptSafe(
            """
            (function() {
                var selection = window.getSelection();
                if (selection && selection.toString().trim()) {
                    return selection.toString().trim();
                }
                return null;
            })();
            """.trimIndent(),
        ) { result ->
            selectedText = unescapeJsResult(result)
        }
        return selectedText
    }

    /**
     * Get the current chapter name for quote context
     */
    override fun getCurrentChapterName(): String? {
        val loaded = loadedChapters.getOrNull(currentChapterIndex) ?: return null
        return activity.chapterTitleOrNumber(loaded.chapter.name, loaded.chapter.chapterNumber)
    }

    override fun quoteSelectionText(): String? = pendingSelectedText ?: getSelectedText()

    override fun quoteSelectionParagraphIndex(): Int? = pendingParagraphIndex

    override fun clearQuoteSelection() {
        clearTextSelection()
        pendingSelectedText = null
        pendingParagraphIndex = null
    }

    /** Clears the text selection in the WebView. */
    fun clearTextSelection() {
        evaluateJavascriptSafe(
            """
            (function() {
                var selection = window.getSelection();
                if (selection) {
                    selection.removeAllRanges();
                }
            })();
            """.trimIndent(),
            null,
        )
    }

    /**
     * Handle the "Remember" action from text selection menu
     */
    private fun onRememberSelectedText(actionMode: ActionMode? = null) {
        evaluateJavascriptSafe(
            """
        (function() {
            var sel = window.getSelection();
            if (!sel || sel.rangeCount === 0) return null;
            var text = sel.toString().trim();
            if (!text) return null;
            var range = sel.getRangeAt(0);
            var node = range.startContainer;
            if (node && node.nodeType === 3) node = node.parentNode;
            var para = -1;
            try {
                var chapterEl = (node && node.closest) ? node.closest('$CHAPTER_TAG_NAME') : null;
                if (chapterEl) {
                    var plain = chapterEl.querySelector('[$ATTR_DATA_PLAIN_TEXT]');
                    if (plain) {
                        var pre = document.createRange();
                        pre.selectNodeContents(plain);
                        pre.setEnd(range.startContainer, range.startOffset);
                        var lines = pre.toString().split('\n');
                        var count = 0;
                        for (var i = 0; i < lines.length - 1; i++) {
                            if (lines[i].trim().length > 0) count++;
                        }
                        para = count;
                    } else {
                        var blocks = chapterEl.querySelectorAll('p, li, blockquote, h1, h2, h3, h4, h5, h6, pre');
                        for (var j = 0; j < blocks.length; j++) {
                            if (blocks[j].contains(node)) { para = j; break; }
                        }
                    }
                }
            } catch (e) {
                para = -1;
            }
            return para + '\n' + text;
        })();
            """.trimIndent(),
        ) { result ->
            activity.runOnUiThread {
                actionMode?.finish() // finish AFTER JS has read the selection
                val raw = if (result != "null") unescapeJsResult(result) else null
                val newlineIdx = raw?.indexOf('\n') ?: -1
                val paragraphIndex = raw?.takeIf { newlineIdx >= 0 }
                    ?.substring(0, newlineIdx)
                    ?.toIntOrNull()
                    ?.takeIf { it >= 0 }
                val selectedText = when {
                    raw == null -> null
                    newlineIdx >= 0 -> raw.substring(newlineIdx + 1).trim().ifEmpty { null }
                    else -> raw.trim().ifEmpty { null }
                }

                if (!selectedText.isNullOrBlank()) {
                    pendingSelectedText = selectedText
                    pendingParagraphIndex = paragraphIndex
                    activity.onRememberSelectedText()
                    clearTextSelection()
                } else {
                    activity.toast("No text selected")
                }
            }
        }
    }
}

/** Only a page that loaded with no text at all can get different text by skipping the local copy. */
internal fun shouldRetryFromSource(page: Page?): Boolean =
    page?.status == Page.State.Ready && page.text.isNullOrBlank()
