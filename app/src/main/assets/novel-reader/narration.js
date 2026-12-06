// EPUB media overlay narration: highlights the active par and exposes the narration JS API.
//
// Replaces:
//   __OBJECT__  - global object name (Tsundoku)
//   __EVENT__   - narration CustomEvent name
//
// runtime.narration.position / duration are the zero-based par index and the par count.
//
// Idempotent: re-injection on a new chapter keeps the existing helpers and runtime state.
(function () {
    var T = window.__OBJECT__ = window.__OBJECT__ || {};
    T.runtime = T.runtime || {};
    T.actions = T.actions || {};

    if (!T.runtime.narration) {
        T.runtime.narration = { available: false, playing: false, parId: null, position: 0, duration: 0, rate: 1 };
    }

    function send(command, arg) {
        if (window.Android && window.Android.requestNarration) {
            window.Android.requestNarration(command, arg == null ? '' : String(arg));
        }
    }

    T.actions.playNarration = function () { send('play'); };
    T.actions.pauseNarration = function () { send('pause'); };
    T.actions.seekNarration = function (target) {
        send(typeof target === 'number' ? 'seekIndex' : 'seekPar', target);
    };
    T.actions.setNarrationRate = function (rate) { send('rate', rate); };

    if (window.__tdNarration) return;

    var state = { el: null, added: [], style: null };
    // Also set on the narrated element: the reader theme clears paragraph backgrounds except under this class.
    var MARK = 'td-narration-active';
    // Added only when the book's own class leaves the element without a background.
    var FALLBACK = 'td-narration-fallback';

    function ensureStyle() {
        if (state.style && state.style.isConnected) return;
        var style = document.createElement('style');
        state.style = style;
        // The highlight is also painted as the only image layer, so an opaque book
        // background-image cannot cover it.
        var color = 'var(--td-tts-highlight-bg,rgba(255,213,79,0.35))';
        style.textContent = '.' + MARK + '.' + FALLBACK +
            '{background-color:' + color + '!important;' +
            'background-image:linear-gradient(' + color + ',' + color + ')!important;border-radius:2px;}';
        (document.head || document.documentElement).appendChild(style);
    }

    function background(el) {
        var cs = getComputedStyle(el);
        return cs.backgroundColor + '|' + cs.backgroundImage;
    }

    function clear() {
        if (state.el) {
            for (var i = 0; i < state.added.length; i++) state.el.classList.remove(state.added[i]);
        }
        state.el = null;
        state.added = [];
    }

    function chapterRoot(chapterId) {
        if (chapterId == null) return document.body;
        return document.querySelector('td-chapter[data-chapter-id="' + chapterId + '"]');
    }

    // Appended chapters share the document, so an id is looked up inside its chapter's element.
    // Forced lowercase also lowercases the rendered ids.
    function find(id, chapterId) {
        if (chapterId == null) return document.getElementById(id) || document.getElementById(id.toLowerCase());
        var root = chapterRoot(chapterId);
        if (!root) return null;
        return root.querySelector('#' + CSS.escape(id)) || root.querySelector('#' + CSS.escape(id.toLowerCase()));
    }

    window.__tdNarration = {
        // Marks the element with [id] as narrated, or the whole chapter for a par without a fragment.
        setActive: function (id, cls, keepInView, chapterId) {
            clear();
            if (!cls) return;
            var el = id ? find(id, chapterId) : chapterRoot(chapterId);
            if (!el) return;
            ensureStyle();
            // MARK goes first: the reader theme lifts its paragraph override under it, which is not the book's mark.
            var added = [MARK, cls].filter(function (c) { return !el.classList.contains(c); });
            var before = null;
            for (var i = 0; i < added.length; i++) {
                if (added[i] === cls) before = background(el);
                el.classList.add(added[i]);
            }
            // A class the markup already carries is measured by lifting it for a moment.
            if (added.indexOf(cls) < 0) {
                el.classList.remove(cls);
                before = background(el);
                el.classList.add(cls);
            }
            // A book rule that styles its narration class wins; when the class changes nothing, the
            // paragraph's own background (or none) would hide the mark, so the reader's highlight applies.
            if (background(el) === before && !el.classList.contains(FALLBACK)) {
                el.classList.add(FALLBACK);
                added.push(FALLBACK);
            }
            state.el = el;
            state.added = added;
            // A hidden element has no layout box, so following it would land on the first page.
            if (!keepInView || !id || !el.getClientRects().length) return;
            if (T.runtime.pagingEnabled && window.__tdPagedGoToElement) {
                window.__tdPagedGoToElement(el);
            } else {
                el.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
            }
        },
        clear: clear,
        find: find,
        setState: function (patch) {
            var n = T.runtime.narration;
            for (var key in patch) {
                if (Object.prototype.hasOwnProperty.call(patch, key)) n[key] = patch[key];
            }
            try {
                window.dispatchEvent(new CustomEvent('__EVENT__', {
                    detail: {
                        available: n.available, playing: n.playing, parId: n.parId,
                        position: n.position, duration: n.duration, rate: n.rate
                    }
                }));
            } catch (e) {}
        }
    };
})();
