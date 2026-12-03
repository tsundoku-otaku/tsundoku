package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

// App-served WebView urls. `.invalid` is reserved (RFC 6761): it can never be registered or resolve,
// and every request under it is answered locally, so none of these can reach the network.
internal object NovelWebViewHosts {
    const val DOMAIN = "tsundoku.invalid"

    // Origin for documents with no http(s) base (local, EPUB), so localStorage works there.
    const val LOCAL_HOST = "local.$DOMAIN"
    const val LOCAL_BASE_URL = "https://$LOCAL_HOST/"
    const val ASSET_URL_PREFIX = "https://asset.$DOMAIN/"
    const val FONT_URL_PREFIX = "https://font.$DOMAIN/custom"

    fun isReserved(url: String): Boolean {
        val rest = when {
            url.startsWith("https://", ignoreCase = true) -> url.substring(8)
            url.startsWith("http://", ignoreCase = true) -> url.substring(7)
            else -> return false
        }
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':').trimEnd('.').lowercase()
        return host == DOMAIN || host.endsWith(".$DOMAIN")
    }
}
