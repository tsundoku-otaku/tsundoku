package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.text.webview.NovelWebViewHosts.ASSET_URL_PREFIX
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64

// Backs window.Tsundoku.storage: one store shared by every source, so snippets aren't bound to a WebView origin.
internal class NovelWebViewStorage(
    private val prefs: SharedPreferences,
    private val assetDir: File,
    private val maxTotalAssetBytes: Long = MAX_TOTAL_ASSET_BYTES,
    private val maxTotalValueChars: Long = MAX_TOTAL_VALUE_CHARS,
    private val isEnabled: () -> Boolean = { true },
) {

    val enabled: Boolean get() = isEnabled()

    fun get(key: String): String? = if (enabled) prefs.getString(key, null) else null

    fun set(key: String, value: String): Boolean = synchronized(LOCK) {
        if (!enabled) return false
        if (key.isEmpty() || key.length > MAX_KEY_CHARS || value.length > MAX_VALUE_CHARS) return false
        // SharedPreferences keeps everything in memory and rewrites the whole file on each change.
        val others = prefs.all.entries.sumOf { (k, v) ->
            if (k == key) 0L else k.length.toLong() + ((v as? String)?.length ?: 0)
        }
        if (others + key.length + value.length > maxTotalValueChars) return false
        prefs.edit().putString(key, value).apply()
        true
    }

    fun remove(key: String): Unit = synchronized(LOCK) {
        if (!enabled) return
        prefs.edit().remove(key).apply()
    }

    fun keys(): List<String> = if (enabled) prefs.all.keys.sorted() else emptyList()

    // Assets go first, so values are only cleared once the files are gone.
    fun clearAll(): Boolean = synchronized(LOCK) {
        if (!assetDir.deleteRecursively()) return false
        prefs.edit().clear().apply()
        true
    }

    // Each asset file holds its mime type on the first line, then the bytes, so both are replaced together.
    fun putAsset(key: String, dataUrl: String): String? = synchronized(LOCK) {
        if (!enabled || !isValidAssetKey(key)) return null
        val mime = dataUrlMime(dataUrl) ?: return null
        assetDir.mkdirs()
        assetDir.listFiles { f -> f.name.endsWith(TMP_SUFFIX) }?.forEach { it.delete() }
        val name = fileName(key)
        val tmp = File(assetDir, "$name$TMP_SUFFIX")
        val header = "$mime\n".toByteArray(Charsets.US_ASCII)
        try {
            tmp.outputStream().use { out ->
                out.write(header)
                decodeDataUrl(dataUrl, out, MAX_ASSET_BYTES)
            } ?: return null
            val size = tmp.length()
            if (size == header.size.toLong()) return null
            val target = File(assetDir, name)
            val others = assetDir.listFiles { f -> f.isFile && f != target && f != tmp }?.sumOf { it.length() } ?: 0L
            if (others + size > maxTotalAssetBytes) return null
            // Replaces the old file in one step, so a failed write keeps the previous asset.
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                return null
            }
        } catch (_: IOException) {
            return null
        } finally {
            tmp.delete()
        }
        assetUrl(key)
    }

    fun assetUrl(key: String): String? {
        if (!enabled || !isValidAssetKey(key)) return null
        val file = File(assetDir, fileName(key)).takeIf { it.isFile } ?: return null
        return "$ASSET_URL_PREFIX$key?v=${file.lastModified()}"
    }

    fun removeAsset(key: String): Unit = synchronized(LOCK) {
        if (!enabled || !isValidAssetKey(key)) return
        File(assetDir, fileName(key)).delete()
    }

    // Opened under the lock so a concurrent removal can't land between the check and the open.
    // Returns the mime type and a stream positioned at the asset's bytes; the caller closes it.
    fun openAsset(url: String): Pair<String, InputStream>? = synchronized(LOCK) {
        if (!enabled || !url.startsWith(ASSET_URL_PREFIX)) return null
        val key = url.removePrefix(ASSET_URL_PREFIX).substringBefore('?').substringBefore('#')
        if (!isValidAssetKey(key)) return null
        val file = File(assetDir, fileName(key)).takeIf { it.isFile } ?: return null
        val input = try {
            BufferedInputStream(file.inputStream())
        } catch (_: IOException) {
            return null
        }
        try {
            val mime = readHeader(input)?.takeIf { MIME_REGEX.matches(it) }
            if (mime == null) {
                input.close()
                return null
            }
            mime to input
        } catch (_: IOException) {
            input.close()
            null
        }
    }

    private fun readHeader(input: InputStream): String? {
        val header = StringBuilder()
        while (header.length <= MAX_MIME_CHARS) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return header.toString()
            header.append(b.toChar())
        }
        return null
    }

    companion object {
        const val PREFS_NAME = "novel_webview_storage"
        const val ASSET_DIR_NAME = "novel_webview_assets"
        const val MAX_VALUE_CHARS = 64 * 1024
        const val MAX_TOTAL_VALUE_CHARS = 5L * 1024 * 1024
        const val MAX_KEY_CHARS = 128
        const val MAX_ASSET_BYTES = 2 * 1024 * 1024
        const val MAX_TOTAL_ASSET_BYTES = 20L * 1024 * 1024
        private const val TMP_SUFFIX = ".tmp"
        private const val MAX_MIME_CHARS = 129
        private val LOCK = Any()
        private const val DEFAULT_MIME = "application/octet-stream"
        private val ASSET_KEY_REGEX = Regex("[A-Za-z0-9._:-]{1,128}")
        private val MIME_REGEX = Regex("[A-Za-z0-9.+-]{1,64}/[A-Za-z0-9.+-]{1,64}")

        fun create(context: Context, isEnabled: () -> Boolean = { true }) = NovelWebViewStorage(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            File(context.filesDir, ASSET_DIR_NAME),
            isEnabled = isEnabled,
        )

        // "." and ".." would be read as dot segments in the asset URL path.
        fun isValidAssetKey(key: String): Boolean = key != "." && key != ".." && ASSET_KEY_REGEX.matches(key)

        // Keys may hold ':', which isn't a legal file name everywhere.
        private fun fileName(key: String): String =
            MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
                .joinToString("") { "%02x".format(it) }

        // Writes percent-decoded bytes as-is, so binary bodies aren't mangled by a UTF-8 round trip,
        // and stops once [maxBytes] is passed instead of decoding the whole body first.
        private fun decodePercent(source: String, start: Int, out: OutputStream, maxBytes: Int): Boolean {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var used = 0
            var total = 0L
            fun put(b: Int): Boolean {
                if (++total > maxBytes) return false
                if (used == buffer.size) {
                    out.write(buffer, 0, used)
                    used = 0
                }
                buffer[used++] = b.toByte()
                return true
            }
            var i = start
            while (i < source.length) {
                val c = source[i]
                if (c == '%') {
                    if (i + 2 >= source.length) return false
                    val hi = Character.digit(source[i + 1], 16)
                    val lo = Character.digit(source[i + 2], 16)
                    if (hi < 0 || lo < 0 || !put((hi shl 4) or lo)) return false
                    i += 3
                } else {
                    val end = if (Character.isHighSurrogate(c) && i + 1 < source.length) i + 2 else i + 1
                    for (b in source.substring(i, end).toByteArray(Charsets.UTF_8)) {
                        if (!put(b.toInt())) return false
                    }
                    i = end
                }
            }
            out.write(buffer, 0, used)
            return true
        }

        // Mime type a data URL declares, or null when it isn't a data URL.
        private fun dataUrlMime(dataUrl: String): String? {
            if (!dataUrl.startsWith("data:", ignoreCase = true)) return null
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return null
            return dataUrl.substring(5, comma).substringBefore(';').trim().takeIf { MIME_REGEX.matches(it) }
                ?: DEFAULT_MIME
        }

        // Writes the decoded body to [out] and returns the mime type, or null when invalid or over
        // [maxBytes]. Base64 is decoded straight from the string, never as one byte array.
        fun decodeDataUrl(dataUrl: String, out: OutputStream, maxBytes: Int): String? {
            val mime = dataUrlMime(dataUrl) ?: return null
            val comma = dataUrl.indexOf(',')
            val header = dataUrl.substring(5, comma)
            if (!header.endsWith(";base64", ignoreCase = true)) {
                return if (decodePercent(dataUrl, comma + 1, out, maxBytes)) mime else null
            }
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            try {
                Base64.getDecoder().wrap(Base64CharStream(dataUrl, comma + 1)).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) return null
                        out.write(buffer, 0, read)
                    }
                }
            } catch (_: IOException) {
                return null
            }
            return mime
        }
    }

    // ASCII view of a string range, skipping whitespace, so the decoder reads without a copy.
    private class Base64CharStream(private val source: String, private var index: Int) : InputStream() {
        override fun read(): Int {
            while (index < source.length) {
                val c = source[index++]
                if (!c.isWhitespace()) return if (c.code < 128) c.code else '!'.code
            }
            return -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            var n = 0
            while (n < len) {
                val c = read()
                if (c < 0) break
                b[off + n++] = c.toByte()
            }
            return if (n == 0) -1 else n
        }
    }
}
