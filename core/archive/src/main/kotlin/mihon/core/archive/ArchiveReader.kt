package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.InputStream
import kotlin.concurrent.Volatile

class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    private val size = pfd.statSize
    private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T = ArchiveInputStream(address, size).use {
        block(generateSequence { it.getNextEntry() })
    }

    fun getEntry(entryName: String): ArchiveEntry? =
        useEntries { entries -> entries.firstOrNull { it.name == entryName } }

    fun getInputStream(entryName: String): InputStream? = openEntry(entryName)?.second

    /** Entry name to the offset of its header, once [indexEntries] has indexed a ZIP archive. */
    @Volatile
    private var entryOffsets: Map<String, Long>? = null

    /**
     * Records where every entry starts, so later [openEntry] and [getInputStream] calls open an entry
     * directly instead of reading past every entry before it. Worth it when many entries will be read
     * from one open archive. Only ZIP-based archives (EPUB, CBZ) are indexed; for any other format, or
     * when the index cannot be built, lookups keep scanning from the start. Call it before sharing the
     * reader between threads.
     */
    fun indexEntries() {
        if (entryOffsets != null) return
        entryOffsets = try {
            val names = useEntries { entries -> entries.map { it.name }.toList() }
            // Header positions are only file offsets when the entries are read as a stream of local
            // headers, so index with the streamable reader and trust it only if it lists the same entries.
            val records = ArchiveInputStream(address, size, streamableZip = true).use { archive ->
                buildList {
                    while (true) {
                        val entry = archive.getNextEntry() ?: break
                        add(entry.name to archive.headerPosition())
                    }
                }
            }
            entryIndex(names, records)
        } catch (e: ArchiveException) {
            null
        }
    }

    fun openEntry(entryName: String): Pair<ArchiveEntry, InputStream>? {
        entryOffsets?.let { offsets ->
            // The index lists every entry, so a name it lacks is not in the archive.
            val offset = offsets[entryName] ?: return null
            openEntryAt(offset, entryName)?.let { return it }
        }
        val archive = ArchiveInputStream(address, size)
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.name == entryName) {
                    return entry to archive
                }
            }
        } catch (e: ArchiveException) {
            archive.close()
            throw e
        }
        archive.close()
        return null
    }

    /** Opens the archive at the header of [entryName], or returns null if it is not found there. */
    private fun openEntryAt(offset: Long, entryName: String): Pair<ArchiveEntry, InputStream>? {
        if (offset !in 0..<size) return null
        val archive = try {
            ArchiveInputStream(address + offset, size - offset, streamableZip = true)
        } catch (e: ArchiveException) {
            return null
        }
        val entry = try {
            archive.getNextEntry()
        } catch (e: ArchiveException) {
            null
        }
        // An entry whose size only follows its data is left to the regular lookup.
        if (entry != null && entry.name == entryName && entry.size >= 0) return entry to archive
        archive.close()
        return null
    }

    override fun close() {
        Os.munmap(address, size)
    }

    internal companion object {
        /**
         * The offset of every entry, from the [records] (name, header offset) of a walk over the local
         * headers, or null when that walk cannot stand in for the regular [names] listing. Each name has
         * to appear exactly once on both sides: an archive that was updated in place can keep an
         * outdated local copy of an entry next to the one its central directory lists, and only the
         * regular listing knows which of the two is current.
         */
        fun entryIndex(names: List<String>, records: List<Pair<String, Long>>): Map<String, Long>? {
            val offsets = records.toMap()
            val unique = offsets.size == records.size && names.size == names.toSet().size
            return offsets.takeIf { unique && it.keys == names.toSet() }
        }
    }
}
