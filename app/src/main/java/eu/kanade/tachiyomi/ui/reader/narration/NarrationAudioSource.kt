package eu.kanade.tachiyomi.ui.reader.narration

import android.content.Context
import android.net.Uri
import mihon.core.archive.ArchiveReader
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

fun interface NarrationAudioSource {
    /** Returns a playable local file for the archive entry [audioHref], extracting it when needed. */
    fun fileFor(audioHref: String): File
}

/** Extracts audio entries of a local EPUB into the cache dir before the first play. */
class EpubNarrationAudioSource(
    private val context: Context,
    private val epubUri: Uri,
) : NarrationAudioSource {

    private val cacheDir = File(context.cacheDir, "$CACHE_DIR/${sha1(epubUri.toString())}")

    override fun fileFor(audioHref: String): File {
        val extension = audioHref.substringAfterLast('.', "audio")
        val target = File(cacheDir, "${sha1(audioHref)}.$extension")
        if (!staleCacheCleared) {
            staleCacheCleared = true
            File(context.cacheDir, "narration").deleteRecursively()
        }
        // A cancelled load keeps extracting while the next load starts, so both must not share a file.
        synchronized(locks.getOrPut(target.path) { Any() }) {
            if (target.length() > 0) return target

            cacheDir.mkdirs()
            val partial = File.createTempFile(target.name, ".part", cacheDir)
            try {
                val descriptor = context.contentResolver.openFileDescriptor(epubUri, "r")
                    ?: error("Cannot open $epubUri")
                descriptor.use {
                    ArchiveReader(it).use { reader ->
                        val expected = reader.getEntry(audioHref)?.size ?: -1L
                        val input = reader.getInputStream(audioHref) ?: error("Missing audio entry $audioHref")
                        input.use { stream -> partial.outputStream().use { out -> stream.copyTo(out) } }
                        check(expected < 0 || partial.length() == expected) {
                            "Truncated audio entry $audioHref: ${partial.length()} of $expected bytes"
                        }
                    }
                }
                check(partial.renameTo(target)) { "Cannot finalize $target" }
            } finally {
                partial.delete()
            }
            return target
        }
    }

    companion object {
        // Bumped when files written by an older version may be incomplete.
        private const val CACHE_DIR = "narration-v2"

        private val locks = ConcurrentHashMap<String, Any>()

        @Volatile
        private var staleCacheCleared = false
    }

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
