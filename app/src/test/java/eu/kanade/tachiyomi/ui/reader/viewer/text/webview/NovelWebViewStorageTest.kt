package eu.kanade.tachiyomi.ui.reader.viewer.text.webview

import android.content.SharedPreferences
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

class NovelWebViewStorageTest {

    @TempDir
    lateinit var tempDir: File

    private fun storage(
        prefs: SharedPreferences = FakePrefs(),
        maxTotalAssetBytes: Long = 1024L * 1024,
        maxTotalValueChars: Long = NovelWebViewStorage.MAX_TOTAL_VALUE_CHARS,
    ) = NovelWebViewStorage(prefs, File(tempDir, "assets"), maxTotalAssetBytes, maxTotalValueChars)

    @Test
    fun `values round-trip and are shared through the same prefs`() {
        val prefs = FakePrefs()
        storage(prefs).set("theme", "dark")
        assertEquals("dark", storage(prefs).get("theme"))
    }

    @Test
    fun `remove and keys`() {
        val s = storage()
        s.set("b", "1")
        s.set("a", "2")
        assertEquals(listOf("a", "b"), s.keys())
        s.remove("a")
        assertNull(s.get("a"))
        assertEquals(listOf("b"), s.keys())
    }

    @Test
    fun `rejects empty key and oversized value`() {
        val s = storage()
        assertFalse(s.set("", "x"))
        assertFalse(s.set("k", "x".repeat(NovelWebViewStorage.MAX_VALUE_CHARS + 1)))
        assertNull(s.get("k"))
    }

    @Test
    fun `rejects over-long keys and writes past the total size cap`() {
        val s = storage(maxTotalValueChars = 20)
        assertFalse(s.set("k".repeat(NovelWebViewStorage.MAX_KEY_CHARS + 1), "x"))
        assertTrue(s.set("a", "123456789"))
        assertFalse(s.set("b", "1234567890"))
        assertTrue(s.set("a", "1234567890123456789"))
        assertFalse(s.set("a", "12345678901234567890"))
        assertEquals("1234567890123456789", s.get("a"))
    }

    @Test
    fun `total asset quota rejects new assets but allows replacing one`() {
        // Each stored file is the 6 bytes plus a 25-byte "application/octet-stream\n" header.
        val s = storage(maxTotalAssetBytes = 40)
        val six = "data:application/octet-stream;base64," + Base64.getEncoder().encodeToString(ByteArray(6) { 1 })
        assertNotNull(s.putAsset("a", six))
        assertNull(s.putAsset("b", six))
        assertNotNull(s.putAsset("a", six))
        assertNull(s.assetUrl("b"))
    }

    @Test
    fun `putAsset stores the mime type and sweeps stale temp files`() {
        val s = storage()
        val dir = File(tempDir, "assets").apply { mkdirs() }
        val stale = File(dir, "deadbeef.tmp").apply { writeText("x") }
        s.putAsset("bg", "data:image/png;base64,AQI=")
        assertFalse(stale.exists())
        val (mime, input) = s.openAsset(NovelWebViewHosts.ASSET_URL_PREFIX + "bg")!!
        input.close()
        assertEquals("image/png", mime)
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun `asset round-trips through its url`() {
        val s = storage()
        val bytes = byteArrayOf(1, 2, 3, 4)
        val dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)

        val url = s.putAsset("tsundoku:bg", dataUrl)

        assertNotNull(url)
        assertTrue(url!!.startsWith(NovelWebViewHosts.ASSET_URL_PREFIX + "tsundoku:bg?v="))
        assertEquals(url, s.assetUrl("tsundoku:bg"))
        val (mime, input) = s.openAsset(url)!!
        assertEquals("image/png", mime)
        assertArrayEquals(bytes, input.use { it.readBytes() })
        assertNotNull(s.openAsset(NovelWebViewHosts.ASSET_URL_PREFIX + "tsundoku:bg")?.also { it.second.close() })
    }

    @Test
    fun `a failed replacement keeps the previous asset and its mime type`() {
        val s = storage()
        s.putAsset("bg", "data:image/png;base64,AQI=")
        assertNull(s.putAsset("bg", "data:text/css;base64,@@@"))
        val (mime, input) = s.openAsset(NovelWebViewHosts.ASSET_URL_PREFIX + "bg")!!
        assertEquals("image/png", mime)
        assertArrayEquals(byteArrayOf(1, 2), input.use { it.readBytes() })
    }

    @Test
    fun `openAsset returns null for a file without a mime header`() {
        val s = storage()
        s.putAsset("bg", "data:image/png;base64,AQI=")
        File(tempDir, "assets").listFiles()!!.single().writeBytes(byteArrayOf(1, 2))
        assertNull(s.openAsset(NovelWebViewHosts.ASSET_URL_PREFIX + "bg"))
    }

    @Test
    fun `removeAsset deletes it`() {
        val s = storage()
        s.putAsset("bg", "data:text/plain,hi")
        s.removeAsset("bg")
        assertNull(s.assetUrl("bg"))
        assertNull(s.openAsset(NovelWebViewHosts.ASSET_URL_PREFIX + "bg"))
    }

    @Test
    fun `rejects invalid asset keys and data`() {
        val s = storage()
        assertNull(s.putAsset("../x", "data:text/plain,hi"))
        assertNull(s.putAsset("a b", "data:text/plain,hi"))
        assertNull(s.putAsset(".", "data:text/plain,hi"))
        assertNull(s.putAsset("..", "data:text/plain,hi"))
        assertNull(s.putAsset("bg", "https://example.com/x.png"))
        assertNull(s.putAsset("bg", "data:image/png;base64,@@@"))
        assertNull(s.openAsset(NovelWebViewHosts.ASSET_URL_PREFIX + "..%2Fx"))
    }

    @Test
    fun `decodeDataUrl handles percent-encoded bodies`() {
        val out = ByteArrayOutputStream()
        val mime = NovelWebViewStorage.decodeDataUrl("data:image/svg+xml,%3Csvg%3E+%3C%2Fsvg%3E", out, 1024)
        assertEquals("image/svg+xml", mime)
        assertEquals("<svg>+</svg>", out.toByteArray().decodeToString())
    }

    @Test
    fun `decodeDataUrl streams base64 with whitespace and enforces the limit`() {
        val bytes = ByteArray(10_000) { it.toByte() }
        val encoded = Base64.getMimeEncoder().encodeToString(bytes)
        val out = ByteArrayOutputStream()
        assertEquals("image/png", NovelWebViewStorage.decodeDataUrl("data:image/png;base64,$encoded", out, 10_000))
        assertArrayEquals(bytes, out.toByteArray())
        assertNull(NovelWebViewStorage.decodeDataUrl("data:image/png;base64,$encoded", ByteArrayOutputStream(), 9_999))
    }

    @Test
    fun `decodeDataUrl defaults mime`() {
        assertEquals(
            "application/octet-stream",
            NovelWebViewStorage.decodeDataUrl("data:;base64,AQI=", ByteArrayOutputStream(), 16),
        )
    }

    @Test
    fun `clearAll removes values and assets`() {
        val s = storage()
        s.set("a", "1")
        s.putAsset("bg", "data:text/plain,hi")
        s.clearAll()
        assertTrue(s.keys().isEmpty())
        assertNull(s.assetUrl("bg"))
    }

    @Test
    fun `disabled storage refuses every call and keeps existing data`() {
        val prefs = FakePrefs()
        var enabled = true
        val s = NovelWebViewStorage(prefs, File(tempDir, "assets"), isEnabled = { enabled })
        s.set("a", "1")
        val url = s.putAsset("bg", "data:text/plain,hi")!!

        enabled = false

        assertFalse(s.enabled)
        assertNull(s.get("a"))
        assertFalse(s.set("b", "2"))
        assertTrue(s.keys().isEmpty())
        s.remove("a")
        s.removeAsset("bg")
        assertNull(s.putAsset("bg2", "data:text/plain,hi"))
        assertNull(s.assetUrl("bg"))
        assertNull(s.openAsset(url))

        enabled = true

        assertEquals("1", s.get("a"))
        assertEquals(listOf("a"), s.keys())
        assertNotNull(s.openAsset(url)?.also { it.second.close() })
    }

    @Test
    fun `decodeDataUrl keeps percent-encoded binary bytes and stops past the limit`() {
        val out = ByteArrayOutputStream()
        assertEquals("application/octet-stream", NovelWebViewStorage.decodeDataUrl("data:,%FF%00%80", out, 1024))
        assertArrayEquals(byteArrayOf(-1, 0, -128), out.toByteArray())
        assertNull(NovelWebViewStorage.decodeDataUrl("data:,%41%42%43", ByteArrayOutputStream(), 2))
        assertNull(NovelWebViewStorage.decodeDataUrl("data:,%4", ByteArrayOutputStream(), 1024))
    }

    @Test
    fun `decodeDataUrl ignores an invalid mime type`() {
        val mime = NovelWebViewStorage.decodeDataUrl("data:${"x".repeat(500)},hi", ByteArrayOutputStream(), 1024)
        assertEquals("application/octet-stream", mime)
    }

    private class FakePrefs : SharedPreferences {
        private val map = sortedMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = map.toMap()
        override fun getString(key: String, defValue: String?): String? = map[key] as String? ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = key in map
        override fun registerOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            l: SharedPreferences.OnSharedPreferenceChangeListener,
        ) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String, value: String?): SharedPreferences.Editor {
                map[key] = value
                return this
            }
            override fun putStringSet(key: String, values: Set<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = this
            override fun remove(key: String): SharedPreferences.Editor {
                map.remove(key)
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                map.clear()
                return this
            }
            override fun commit() = true
            override fun apply() = Unit
        }
    }
}
