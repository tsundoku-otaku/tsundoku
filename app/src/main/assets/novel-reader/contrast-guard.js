// Falls back to readable colors for text that source CSS priority left unreadable.
//
// Replaces:
//   __GUARD_ID__     - DOM id of the <style> element holding the fallback
//   __BG__           - reader background hex
//   __TEXT__         - reader text hex
//   __MIN_CONTRAST__ - lowest contrast ratio treated as readable

(function () {
    if (!document.body) return;
    var old = document.getElementById('__GUARD_ID__');
    if (old) old.remove();

    function parse(c) {
        var m = c.match(/[\d.]+/g);
        return m ? m.map(Number) : [0, 0, 0, 1];
    }
    function lum(c) {
        var ch = [c[0], c[1], c[2]].map(function (v) {
            v /= 255;
            return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        });
        return 0.2126 * ch[0] + 0.7152 * ch[1] + 0.0722 * ch[2];
    }
    function contrast(a, b) {
        var la = lum(a), lb = lum(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }
    function hex(h) {
        return [parseInt(h.substr(1, 2), 16), parseInt(h.substr(3, 2), 16), parseInt(h.substr(5, 2), 16), 1];
    }

    function blend(fg, bg) {
        var a = fg.length < 4 ? 1 : fg[3];
        if (a >= 1) return fg;
        return [0, 1, 2].map(function (k) { return fg[k] * a + bg[k] * (1 - a); }).concat([1]);
    }

    function effectiveBackground(el) {
        var layers = [];
        for (var n = el; n && n.nodeType === 1; n = n.parentElement) {
            var c = parse(getComputedStyle(n).backgroundColor);
            var a = c.length < 4 ? 1 : c[3];
            if (a <= 0) continue;
            layers.push([c[0], c[1], c[2], a]);
            if (a >= 1) break;
        }
        var out = hex('__BG__');
        for (var i = layers.length - 1; i >= 0; i--) {
            var l = layers[i];
            out = [0, 1, 2].map(function (k) { return l[k] * l[3] + out[k] * (1 - l[3]); }).concat([1]);
        }
        return out;
    }

    function readableColor(bg) {
        var text = hex('__TEXT__');
        if (contrast(text, bg) >= __MIN_CONTRAST__) return '__TEXT__';
        return contrast([0, 0, 0, 1], bg) >= contrast([255, 255, 255, 1], bg) ? '#000000' : '#ffffff';
    }
    function hasOwnText(el) {
        for (var c = el.firstChild; c; c = c.nextSibling) {
            if (c.nodeType === 3 && c.nodeValue.trim()) return true;
        }
        return false;
    }
    // An inserted chapter can change the background of text checked before, so every run starts over.
    Array.prototype.forEach.call(document.querySelectorAll('[__ATTR_DATA_CONTRAST__]'), function (el) {
        var saved = el.getAttribute('__ATTR_DATA_CONTRAST__');
        if (saved) el.style.setProperty('color', saved, 'important');
        el.removeAttribute('__ATTR_DATA_CONTRAST__');
        el.style.removeProperty('__CSS_VAR_CONTRAST_COLOR__');
    });
    // The :not(#id) parts only raise specificity above the site's own !important rules.
    var style = document.createElement('style');
    style.id = '__GUARD_ID__';
    style.textContent =
        '[__ATTR_DATA_CONTRAST__]:not(#__SPECIFICITY_ID__):not(#__SPECIFICITY_ID__):not(#__SPECIFICITY_ID__):not(.__TTS_HIGHLIGHT_BG_CLASS__, .__TTS_HIGHLIGHT_BG_CLASS__ *){color:var(__CSS_VAR_CONTRAST_COLOR__)!important}';
    document.head.appendChild(style);
    var root = document.querySelector('__CHAPTER_TAG_NAME__') ? '__CHAPTER_TAG_NAME__' : 'body';
    var fixed = 0;
    Array.prototype.forEach.call(document.querySelectorAll(root + ', ' + root + ' *'), function (el) {
        if (!hasOwnText(el)) return;
        // Spoilers hide text by matching its color to the background on purpose.
        if (el.closest('__SPOILER_SELECTOR__')) return;
        var bg = effectiveBackground(el);
        if (contrast(blend(parse(getComputedStyle(el).color), bg), bg) >= __MIN_CONTRAST__) return;
        // An inline !important color would beat any stylesheet rule, so it is set aside until the next run.
        var inline = el.style.getPropertyPriority('color') === 'important' ? el.style.getPropertyValue('color') : '';
        if (inline) el.style.removeProperty('color');
        el.setAttribute('__ATTR_DATA_CONTRAST__', inline);
        el.style.setProperty('__CSS_VAR_CONTRAST_COLOR__', readableColor(bg));
        fixed++;
    });
    if (!fixed) style.remove();
})();
