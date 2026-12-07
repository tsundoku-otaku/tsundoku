package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelWebViewHostsTest {

    @Test
    fun `app urls are reserved`() {
        assertTrue(NovelWebViewHosts.isReserved(NovelWebViewHosts.LOCAL_BASE_URL + "images/x.jpg"))
        assertTrue(NovelWebViewHosts.isReserved(NovelWebViewHosts.ASSET_URL_PREFIX + "bg?v=1"))
        assertTrue(NovelWebViewHosts.isReserved(NovelWebViewHosts.FONT_URL_PREFIX))
        assertTrue(NovelWebViewHosts.isReserved("HTTPS://Other.Tsundoku.Invalid:443/x"))
        assertTrue(NovelWebViewHosts.isReserved("http://tsundoku.invalid"))
        assertTrue(NovelWebViewHosts.isReserved("https://asset.tsundoku.invalid./x"))
        assertTrue(NovelWebViewHosts.isReserved("https://user@asset.tsundoku.invalid:8080/x"))
    }

    @Test
    fun `lookalike hosts are not reserved`() {
        assertFalse(NovelWebViewHosts.isReserved("https://tsundoku.invalid.example.com/x"))
        assertFalse(NovelWebViewHosts.isReserved("https://eviltsundoku.invalid/x"))
        assertFalse(NovelWebViewHosts.isReserved("https://example.com/?u=https://asset.tsundoku.invalid/"))
        assertFalse(NovelWebViewHosts.isReserved("tsundoku-novel-image://x.jpg"))
    }
}
