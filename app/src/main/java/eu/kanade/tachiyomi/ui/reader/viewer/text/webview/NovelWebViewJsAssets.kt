package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

internal object NovelWebViewJsAssets {

    private val cache = ConcurrentHashMap<String, String>()

    fun load(context: Context, name: String): String {
        return cache.getOrPut(name) {
            val raw = context.assets.open("novel-reader/$name").bufferedReader().use { it.readText() }
            fillTokens(raw, NovelWebViewChapterMeta.ASSET_TOKENS)
        }
    }

    fun loadWith(context: Context, name: String, tokens: Map<String, String>): String =
        fillTokens(load(context, name), tokens)

    internal fun fillTokens(content: String, tokens: Map<String, String>): String {
        var result = content
        tokens.forEach { (key, value) -> result = result.replace("__${key}__", value) }
        return result
    }
}
