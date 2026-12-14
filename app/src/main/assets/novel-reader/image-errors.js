// Replaces images that fail to load with a box of the same size showing the link, with Retry and
// Copy link buttons. Runs from <head>, so errors during the first load are caught too.

(function () {
    if (window.__TD_IMAGE_ERRORS__) return;
    window.__TD_IMAGE_ERRORS__ = true;

    var BOX = 'td-img-error';
    var ASSET_PREFIX = '__ASSET_PREFIX__';
    var LOCAL_PREFIX = '__LOCAL_PREFIX__';
    var LABELS = __LABELS__;
    var BOX_CSS =
        '.td-img-error-msg { font-weight: bold; opacity: 0.85; }' +
        '.td-img-error-url { opacity: 0.7; font-size: 0.85em; word-break: break-all; max-width: 100%;' +
        ' display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }' +
        '.td-img-error-actions { display: flex; gap: 8px; flex-wrap: wrap; justify-content: center; }' +
        '.td-img-error-actions button { font: inherit; color: inherit; background: rgba(150, 150, 150, 0.25);' +
        ' border: 1px solid currentColor; border-radius: 16px; padding: 6px 14px; }';

    // Chapter assets show as their path in the book, not the reader's internal url.
    function displayUrl(url) {
        var rest;
        if (url.indexOf(ASSET_PREFIX) === 0) {
            rest = url.substring(ASSET_PREFIX.length);
            rest = rest.substring(rest.indexOf('/') + 1);
        } else if (url.indexOf(LOCAL_PREFIX) === 0) {
            rest = url.substring(LOCAL_PREFIX.length);
        } else {
            return url;
        }
        try { return decodeURIComponent(rest); } catch (e) { return rest; }
    }

    function webUrl(url) {
        return url && /^https?:\/\//i.test(url) ? url : null;
    }

    function sizeLike(img, box) {
        var w = parseInt(img.getAttribute('width'), 10);
        var h = parseInt(img.getAttribute('height'), 10);
        if (w > 0) box.style.width = w + 'px';
        if (w > 0 && h > 0) box.style.aspectRatio = w + ' / ' + h;
        else if (h > 0) box.style.height = h + 'px';
    }

    // The tap belongs to the button, so the reader's tap zones and menu toggle ignore it.
    function consumeTap() {
        if (window.Android && window.Android.onFragmentLinkTapped) window.Android.onFragmentLinkTapped();
    }

    function button(label, onTap) {
        var b = document.createElement('button');
        b.type = 'button';
        b.textContent = label;
        b.addEventListener('click', function (e) {
            e.preventDefault();
            e.stopPropagation();
            consumeTap();
            onTap();
        }, true);
        return b;
    }

    // An http image picked through srcset or <picture> is blocked as mixed content on the reader's https
    // page, where a plain <img src> is allowed (and proxied). Load the chosen candidate as a plain src once.
    function unwrapResponsive(img) {
        var picture = img.parentNode && img.parentNode.tagName === 'PICTURE' ? img.parentNode : null;
        if (img.__tdPlain || (!img.hasAttribute('srcset') && !picture)) return false;
        var url = img.currentSrc || img.getAttribute('src') || '';
        if (!url) return false;
        img.__tdPlain = true;
        img.removeAttribute('srcset');
        img.removeAttribute('sizes');
        // An <img> still inside <picture> stays blockable, so it replaces the picture element.
        if (picture && picture.parentNode) picture.parentNode.replaceChild(img, picture);
        img.src = url;
        return true;
    }

    function fail(img) {
        if (img.__tdErrorBox || !img.parentNode) return;
        if (unwrapResponsive(img)) return;
        var url = img.currentSrc || img.src || '';
        if (!url || url.indexOf('data:') === 0) return;
        // A downloaded image keeps its web address, which is what the user can open or fetch again.
        var original = webUrl(img.getAttribute('data-td-original'));
        var shown = original || displayUrl(url);
        var reason = window.Android && window.Android.imageErrorReason ? window.Android.imageErrorReason(url) : '';
        var box = document.createElement('div');
        box.className = BOX;
        box.setAttribute('contenteditable', 'false');
        box.setAttribute('data-td-ignore', '1');
        sizeLike(img, box);
        var msg = document.createElement('div');
        msg.className = BOX + '-msg';
        msg.textContent = reason ? LABELS.failed + ' · ' + reason : LABELS.failed;
        var link = document.createElement('div');
        link.className = BOX + '-url';
        link.textContent = shown;
        var actions = document.createElement('div');
        actions.className = BOX + '-actions';
        actions.appendChild(button(LABELS.retry, function () { retry(img); }));
        actions.appendChild(button(LABELS.copy, function () {
            if (window.Android && window.Android.copyImageUrl) window.Android.copyImageUrl(original || url);
        }));
        // In a shadow root, so read-aloud, page scripts and saved edits never see the box's text.
        var root = box.attachShadow({ mode: 'open' });
        var style = document.createElement('style');
        style.textContent = BOX_CSS;
        root.appendChild(style);
        root.appendChild(msg);
        root.appendChild(link);
        root.appendChild(actions);
        img.__tdErrorBox = box;
        img.__tdDisplay = img.style.display;
        box.setAttribute('data-td-display', img.__tdDisplay);
        img.style.display = 'none';
        img.parentNode.insertBefore(box, img.nextSibling);
    }

    // A new element makes a new request; reassigning the same src to the old one can reuse the failure.
    function retry(img) {
        var box = img.__tdErrorBox;
        if (box && box.parentNode) box.parentNode.removeChild(box);
        img.__tdErrorBox = null;
        var fresh = img.cloneNode(true);
        fresh.style.display = img.__tdDisplay || '';
        var original = webUrl(img.getAttribute('data-td-original'));
        // A saved copy that can't be read is fetched from the web instead.
        if (original && (img.currentSrc || img.src).indexOf(ASSET_PREFIX) === 0) {
            fresh.removeAttribute('srcset');
            fresh.src = original;
        }
        if (img.parentNode) img.parentNode.replaceChild(fresh, img);
    }

    window.addEventListener('error', function (e) {
        var t = e.target;
        if (t && t.tagName === 'IMG') fail(t);
    }, true);

    // A page script can point a failed image at a working url; the box then gives way to the image.
    // An element's load event reaches document but never window.
    document.addEventListener('load', function (e) {
        var img = e.target;
        if (!img || img.tagName !== 'IMG' || !img.__tdErrorBox) return;
        if (img.__tdErrorBox.parentNode) img.__tdErrorBox.parentNode.removeChild(img.__tdErrorBox);
        img.__tdErrorBox = null;
        img.style.display = img.__tdDisplay || '';
    }, true);

    // Errors that fired before this ran (or on nodes inserted later from a cached failure).
    function scan(root) {
        var imgs = (root || document).querySelectorAll('img');
        for (var i = 0; i < imgs.length; i++) {
            var img = imgs[i];
            if (img.complete && img.naturalWidth === 0 && img.getAttribute('src') && !img.__tdErrorBox) fail(img);
        }
    }
    document.addEventListener('DOMContentLoaded', function () { scan(); });
    window.addEventListener('load', function () { scan(); });
    window.__TD_SCAN_IMAGE_ERRORS__ = scan;

    // The chapter's HTML without the error boxes, with the images they stand in for visible again.
    window.__TD_CHAPTER_HTML__ = function (node) {
        if (!node.querySelector('.' + BOX)) return node.innerHTML;
        var copy = node.cloneNode(true);
        copy.querySelectorAll('.' + BOX).forEach(function (box) {
            var img = box.previousElementSibling;
            if (img && img.tagName === 'IMG') {
                img.style.display = box.getAttribute('data-td-display') || '';
                if (!img.getAttribute('style')) img.removeAttribute('style');
            }
            box.parentNode.removeChild(box);
        });
        return copy.innerHTML;
    };
})();
