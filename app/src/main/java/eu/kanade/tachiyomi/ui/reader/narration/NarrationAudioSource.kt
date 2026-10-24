package eu.kanade.tachiyomi.ui.reader.narration

import android.content.Context
import android.net.Uri
import mihon.core.archive.ArchiveReader
import java.io.File
import java.security.MessageDigest

fun interface NarrationAudioSource {
    /** Returns a playable local file for the archive entry [audioHref], extracting it when needed. */
    fun fileFor(audioHref: String): File
}

/** Extracts audio entries of a local EPUB into the cache dir before the first play. */
class EpubNarrationAudioSource(
    private val context: Context,
    private val epubUri: Uri,
) : NarrationAudioSource {

    private val cacheDir = File(context.cacheDir, "narration/${sha1(epubUri.toString())}")

    override fun fileFor(audioHref: String): File {
        val extension = audioHref.substringAfterLast('.', "audio")
        val target = File(cacheDir, "${sha1(audioHref)}.$extension")
        if (target.length() > 0) return target

        cacheDir.mkdirs()
        val partial = File(cacheDir, "${target.name}.part")
        val descriptor = context.contentResolver.openFileDescriptor(epubUri, "r")
            ?: error("Cannot open $epubUri")
        descriptor.use {
            ArchiveReader(it).use { reader ->
                val input = reader.getInputStream(audioHref) ?: error("Missing audio entry $audioHref")
                input.use { stream -> partial.outputStream().use { out -> stream.copyTo(out) } }
            }
        }
        check(partial.renameTo(target)) { "Cannot finalize $target" }
        return target
    }

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
