package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.FileInputStream
import java.io.InputStream
import java.nio.channels.FileChannel

/**
 * @param indexEntries index a ZIP-based archive (EPUB, CBZ) by its central directory, so later [openEntry]
 *   and [getInputStream] calls open an entry directly instead of reading past every entry before it.
 *   Worth it when many entries will be read from one open archive. For any other format, or when the
 *   index cannot be built, lookups keep scanning from the start.
 */
class ArchiveReader(pfd: ParcelFileDescriptor, indexEntries: Boolean = false) : Closeable {
    private val size = pfd.statSize
    private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T = ArchiveInputStream(address, size).use {
        block(generateSequence { it.getNextEntry() })
    }

    fun getEntry(entryName: String): ArchiveEntry? =
        useEntries { entries -> entries.firstOrNull { it.name == entryName } }

    fun getInputStream(entryName: String): InputStream? = openEntry(entryName)?.second

    /** A copy of the archive's descriptor, kept open for [file] only while there is an [index]. */
    private val indexDescriptor: ParcelFileDescriptor?

    /** The archive file, read with positional reads for indexed entries. */
    private val file: FileChannel?

    /** Entry name to the entry and its central directory record, when indexed. */
    private val index: Map<String, Pair<ArchiveEntry, ZipEntryRecord>>?

    init {
        var descriptor: ParcelFileDescriptor? = null
        var channel: FileChannel? = null
        var indexed: Map<String, Pair<ArchiveEntry, ZipEntryRecord>>? = null
        if (indexEntries) {
            try {
                descriptor = pfd.dup()
                // The stream does not own the descriptor; closing [descriptor] releases it.
                channel = FileInputStream(descriptor.fileDescriptor).channel
                indexed = buildIndex(channel)
            } catch (e: Exception) {
                indexed = null
            } catch (e: Throwable) {
                descriptor?.close()
                Os.munmap(address, size)
                throw e
            }
            if (indexed == null) {
                descriptor?.close()
                descriptor = null
                channel = null
            }
        }
        indexDescriptor = descriptor
        file = channel
        index = indexed
    }

    private fun buildIndex(file: FileChannel): Map<String, Pair<ArchiveEntry, ZipEntryRecord>>? {
        val records = ZipCentralDirectory.read(file) ?: return null
        val listed = useEntries { entries -> entries.toList() }
        // Trusted only if it lists exactly the entries the regular listing does.
        entryIndex(listed.map { it.name }, records.map { it.name to it.localHeaderOffset }) ?: return null
        val byName = records.associateBy { it.name }
        return listed.associate { entry -> entry.name to (entry to byName.getValue(entry.name)) }
    }

    fun openEntry(entryName: String): Pair<ArchiveEntry, InputStream>? {
        index?.let { entries ->
            // The index lists every entry, so a name it lacks is not in the archive.
            val (entry, record) = entries[entryName] ?: return null
            ZipCentralDirectory.open(file!!, record)?.let { return entry to it }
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

    override fun close() {
        Os.munmap(address, size)
        indexDescriptor?.close()
    }

    internal companion object {
        /**
         * The offset of every entry, from the [records] (name, header offset) of the central directory,
         * or null when they cannot stand in for the regular [names] listing. Each name has to appear
         * exactly once on both sides, so a lookup by name always means the entry the listing names.
         */
        fun entryIndex(names: List<String>, records: List<Pair<String, Long>>): Map<String, Long>? {
            val offsets = records.toMap()
            val unique = offsets.size == records.size && names.size == names.toSet().size
            return offsets.takeIf { unique && it.keys == names.toSet() }
        }
    }
}
