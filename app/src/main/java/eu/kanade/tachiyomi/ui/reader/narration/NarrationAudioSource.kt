package eu.kanade.tachiyomi.ui.reader.narration

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import mihon.core.archive.ArchiveReader
import mihon.core.archive.EpubWriter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/** The EPUB behind a narration was replaced, so its overlay and audio binding are stale. */
class NarrationSourceChangedException(message: String) : IOException(message)

fun interface NarrationAudioSource {
    /** Returns a playable local file for the archive entry [audioHref], extracting it when needed. */
    fun fileFor(audioHref: String, isActive: () -> Boolean): File

    /** Lets the files returned so far be evicted from the cache again. */
    fun release() {}
}

/** Extracts audio entries of a local EPUB into the cache dir before the first play. */
class EpubNarrationAudioSource(
    private val context: Context,
    private val epubUri: Uri,
) : NarrationAudioSource {

    // A replaced EPUB at the same URI gets its own folder, so its audio is never mixed with the old one's.
    private var identityFingerprint = ""

    private val cacheDir: File by lazy {
        val version = DocumentFile.fromSingleUri(context, epubUri)?.let { "${it.length()}:${it.lastModified()}" }.orEmpty()
        identityFingerprint = fingerprint()
        val identity = identityFingerprint.takeIf { it.isNotEmpty() }?.let { "$epubUri|$version|$it" }
            ?: UUID.randomUUID().toString()
        File(context.cacheDir, "$CACHE_DIR/${sha1(identity)}")
    }

    override fun fileFor(audioHref: String, isActive: () -> Boolean): File {
        val extension = audioHref.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "")
            .lowercase()
            .takeIf { it in EpubWriter.AUDIO_EXTENSIONS } ?: "audio"
        val target = File(cacheDir, "${sha1(audioHref)}.$extension")
        if (!staleCacheCleared) {
            staleCacheCleared = true
            File(context.cacheDir, "narration").deleteRecursively()
            val abandonedBefore = System.currentTimeMillis() - ABANDONED_PART_MS
            File(context.cacheDir, CACHE_DIR).walk()
                .filter { it.isFile && it.name.endsWith(".part") && it.lastModified() < abandonedBefore }
                .forEach { it.delete() }
        }
        pin(target, isActive)
        // A cancelled load keeps extracting while the next load starts, so both must not share a file.
        withPathLock(target.path) {
            if (!isActive()) throw CancellationException("Narration load was cancelled")
            if (target.length() > 0) {
                target.setLastModified(System.currentTimeMillis())
                return target
            }

            cacheDir.mkdirs()
            val partial = File.createTempFile(target.name, ".part", cacheDir)
            var reserved = 0L
            try {
                val descriptor = context.contentResolver.openFileDescriptor(epubUri, "r")
                    ?: error("Cannot open $epubUri")
                descriptor.use {
                    if (identityFingerprint.isNotEmpty() && fingerprintOf(it) != identityFingerprint) {
                        throw NarrationSourceChangedException("$epubUri changed while its audio was read")
                    }
                    ArchiveReader(it).use { reader ->
                        val (entry, input) = reader.openEntry(audioHref) ?: error("Missing audio entry $audioHref")
                        val expected = entry.size
                        input.use { stream ->
                            if (expected > MAX_AUDIO_BYTES) throw IOException("Audio entry $audioHref is too large")
                            val size = if (expected >= 0) expected else MAX_AUDIO_BYTES
                            reserve(File(context.cacheDir, CACHE_DIR), size)
                            reserved = size
                            partial.outputStream().use { out ->
                                stream.copyLimited(out, limit = size, isActive = isActive)
                            }
                        }
                        check(expected < 0 || partial.length() == expected) {
                            "Truncated audio entry $audioHref: ${partial.length()} of $expected bytes"
                        }
                    }
                }
                if (!isActive()) throw CancellationException("Narration load was cancelled")
                check(partial.renameTo(target)) { "Cannot finalize $target" }
            } finally {
                partial.delete()
                if (reserved > 0) synchronized(pins) { reservedBytes -= reserved }
            }
            return target
        }
    }

    private val ownPins = mutableListOf<String>()

    private fun pin(file: File, isActive: () -> Boolean) = synchronized(pins) {
        if (!isActive()) throw CancellationException("Narration load was cancelled")
        pins[file.path] = (pins[file.path] ?: 0) + 1
        ownPins += file.path
    }

    override fun release() = synchronized(pins) {
        ownPins.forEach { path ->
            val count = (pins[path] ?: 1) - 1
            if (count > 0) pins[path] = count else pins.remove(path)
        }
        ownPins.clear()
    }

    companion object {
        // Bumped when files written by an older version may be incomplete.
        private const val CACHE_DIR = "narration-v2"

        /** Largest audio entry extracted; also bounds a crafted entry that inflates without end. */
        const val MAX_AUDIO_BYTES = 512L * 1024 * 1024
        private const val MAX_CACHE_BYTES = 1024L * 1024 * 1024
        private const val ABANDONED_PART_MS = 10 * 60_000L
        private const val FINGERPRINT_BYTES = 64 * 1024

        /**
         * Makes room for [bytes] more audio by removing the least recently used files not in use, and fails when
         * pinned files and extractions in progress leave no room.
         */
        private fun reserve(root: File, bytes: Long) {
            // Deleting under the lock keeps a file from being pinned and returned while it is removed.
            synchronized(pins) {
                val files = root.walk().filter { it.isFile && !it.name.endsWith(".part") }.toList()
                var total = files.sumOf { it.length() } + reservedBytes + bytes
                for (file in files.sortedBy { it.lastModified() }) {
                    if (total <= MAX_CACHE_BYTES) break
                    if (file.path in pins) continue
                    val length = file.length()
                    if (file.delete()) total -= length
                }
                if (total > MAX_CACHE_BYTES) throw IOException("Narration audio cache is full")
                reservedBytes += bytes
            }
        }

        // Files of live sources, counted per source, which playback or an extraction may still read.
        private val pins = HashMap<String, Int>()

        // Bytes that extractions in progress may still write, guarded by the pins lock.
        private var reservedBytes = 0L

        private class PathLock {
            var users = 0
        }

        private val locks = HashMap<String, PathLock>()

        private inline fun <T> withPathLock(path: String, block: () -> T): T {
            val lock = synchronized(locks) { locks.getOrPut(path) { PathLock() }.also { it.users++ } }
            try {
                return synchronized(lock) { block() }
            } finally {
                synchronized(locks) {
                    lock.users--
                    if (lock.users == 0) locks.remove(path)
                }
            }
        }

        @Volatile
        private var staleCacheCleared = false
    }

    private fun fingerprint(): String = runCatching {
        context.contentResolver.openFileDescriptor(epubUri, "r")?.use(::fingerprintOf).orEmpty()
    }.getOrDefault("")

    private fun fingerprintOf(descriptor: ParcelFileDescriptor): String {
        val fd = descriptor.fileDescriptor
        val size = Os.fstat(fd).st_size
        val digest = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(FINGERPRINT_BYTES)
        listOf(0L, (size - FINGERPRINT_BYTES).coerceAtLeast(0L)).distinct().forEach { start ->
            var filled = 0
            while (filled < buffer.size) {
                val read = Os.pread(fd, buffer, filled, buffer.size - filled, start + filled)
                if (read <= 0) break
                filled += read
            }
            digest.update(buffer, 0, filled)
        }
        return "$size:" + digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Copies at most [EpubNarrationAudioSource.MAX_AUDIO_BYTES], failing on anything longer. */
fun InputStream.copyLimited(
    out: OutputStream,
    limit: Long = EpubNarrationAudioSource.MAX_AUDIO_BYTES,
    isActive: () -> Boolean = { true },
): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        if (!isActive()) throw CancellationException("Audio copy was cancelled")
        val read = read(buffer)
        if (read < 0) return total
        total += read
        if (total > limit) throw IOException("Audio entry is larger than $limit bytes")
        out.write(buffer, 0, read)
    }
}
