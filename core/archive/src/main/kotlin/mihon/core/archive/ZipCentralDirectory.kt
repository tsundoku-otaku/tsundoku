package mihon.core.archive

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** An entry as the central directory of a ZIP archive lists it. */
internal class ZipEntryRecord(
    val name: String,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val localHeaderOffset: Long,
)

/**
 * Reads entries of a plain ZIP archive straight from its bytes, using the sizes and offsets of its central
 * directory. The central directory is the authoritative list, and it carries every entry's sizes even when
 * the local header leaves them to a data descriptor after the data.
 */
internal object ZipCentralDirectory {
    private const val EOCD_SIGNATURE = 0x06054b50
    private const val CENTRAL_SIGNATURE = 0x02014b50
    private const val LOCAL_SIGNATURE = 0x04034b50
    private const val EOCD_SIZE = 22
    private const val CENTRAL_HEADER_SIZE = 46
    private const val LOCAL_HEADER_SIZE = 30
    private const val MAX_COMMENT = 0xFFFF
    private const val FLAG_ENCRYPTED = 0x1
    const val METHOD_STORED = 0
    const val METHOD_DEFLATED = 8

    /**
     * Every entry of the archive in [bytes], or null when this reader cannot stand in for the regular one:
     * ZIP64, split or encrypted archives, or anything malformed.
     */
    fun read(bytes: ByteBuffer): List<ZipEntryRecord>? {
        val buffer = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val end = buffer.limit()
        val eocd = findEndOfCentralDirectory(buffer) ?: return null
        val disk = buffer.getShort(eocd + 4).toUShort().toInt()
        val cdDisk = buffer.getShort(eocd + 6).toUShort().toInt()
        val entriesOnDisk = buffer.getShort(eocd + 8).toUShort().toInt()
        val totalEntries = buffer.getShort(eocd + 10).toUShort().toInt()
        val cdSize = buffer.getInt(eocd + 12).toUInt().toLong()
        val cdOffset = buffer.getInt(eocd + 16).toUInt().toLong()
        if (disk != 0 || cdDisk != 0 || entriesOnDisk != totalEntries) return null
        if (totalEntries == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) return null
        // Data prepended to the archive shifts every offset the archive records by the same amount.
        val cdStart = eocd - cdSize
        val shift = cdStart - cdOffset
        if (cdStart < 0 || shift < 0) return null

        val records = ArrayList<ZipEntryRecord>(totalEntries)
        var at = cdStart.toInt()
        repeat(totalEntries) {
            if (at + CENTRAL_HEADER_SIZE > eocd || buffer.getInt(at) != CENTRAL_SIGNATURE) return null
            val flags = buffer.getShort(at + 8).toUShort().toInt()
            val method = buffer.getShort(at + 10).toUShort().toInt()
            val crc = buffer.getInt(at + 16).toUInt().toLong()
            val compressedSize = buffer.getInt(at + 20).toUInt().toLong()
            val size = buffer.getInt(at + 24).toUInt().toLong()
            val nameLength = buffer.getShort(at + 28).toUShort().toInt()
            val extraLength = buffer.getShort(at + 30).toUShort().toInt()
            val commentLength = buffer.getShort(at + 32).toUShort().toInt()
            val localOffset = buffer.getInt(at + 42).toUInt().toLong()
            if (flags and FLAG_ENCRYPTED != 0) return null
            if (compressedSize == 0xFFFFFFFFL || size == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL) return null
            val nameStart = at + CENTRAL_HEADER_SIZE
            if (nameStart + nameLength > eocd) return null
            val nameBytes = ByteArray(nameLength)
            val nameReader = buffer.duplicate()
            nameReader.position(nameStart)
            nameReader.get(nameBytes)
            val name = nameBytes.decodeToString()
            records += ZipEntryRecord(name, method, crc, compressedSize, size, localOffset + shift)
            at = nameStart + nameLength + extraLength + commentLength
        }
        return records.takeIf { at <= end }
    }

    /**
     * The data of [record] in [bytes], or null when it cannot be read directly: its local header does not
     * match the central directory, or it uses a compression method other than stored or deflated. The
     * stream throws an [IOException] at the end of data whose length or CRC differs from the record's.
     */
    fun open(bytes: ByteBuffer, record: ZipEntryRecord): InputStream? {
        val buffer = bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val header = record.localHeaderOffset
        if (header < 0 || header + LOCAL_HEADER_SIZE > buffer.limit()) return null
        val at = header.toInt()
        if (buffer.getInt(at) != LOCAL_SIGNATURE) return null
        val flags = buffer.getShort(at + 6).toUShort().toInt()
        val method = buffer.getShort(at + 8).toUShort().toInt()
        val nameLength = buffer.getShort(at + 26).toUShort().toInt()
        val extraLength = buffer.getShort(at + 28).toUShort().toInt()
        if (flags and FLAG_ENCRYPTED != 0 || method != record.method) return null
        if (header + LOCAL_HEADER_SIZE + nameLength > buffer.limit()) return null
        val nameBytes = ByteArray(nameLength)
        val nameReader = buffer.duplicate()
        nameReader.position(at + LOCAL_HEADER_SIZE)
        nameReader.get(nameBytes)
        if (nameBytes.decodeToString() != record.name) return null
        val dataStart = header + LOCAL_HEADER_SIZE + nameLength + extraLength
        val dataEnd = dataStart + record.compressedSize
        if (dataEnd > buffer.limit()) return null
        buffer.limit(dataEnd.toInt())
        buffer.position(dataStart.toInt())
        val data = buffer.slice()
        val stream = when (record.method) {
            METHOD_STORED -> if (record.compressedSize == record.size) ByteBufferInputStream(data) else null
            METHOD_DEFLATED -> InflatingStream(ByteBufferInputStream(data))
            else -> null
        } ?: return null
        return VerifyingStream(stream, record)
    }

    private fun findEndOfCentralDirectory(buffer: ByteBuffer): Int? {
        val last = buffer.limit() - EOCD_SIZE
        if (last < 0) return null
        val first = maxOf(0, last - MAX_COMMENT)
        for (at in last downTo first) {
            if (buffer.getInt(at) != EOCD_SIGNATURE) continue
            // The comment must run exactly to the end of the file.
            val commentLength = buffer.getShort(at + 20).toUShort().toInt()
            if (at + EOCD_SIZE + commentLength == buffer.limit()) return at
        }
        return null
    }

    private class ByteBufferInputStream(private val buffer: ByteBuffer) : InputStream() {
        override fun read(): Int = if (buffer.hasRemaining()) buffer.get().toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!buffer.hasRemaining()) return -1
            val count = minOf(len, buffer.remaining())
            buffer.get(b, off, count)
            return count
        }

        override fun skip(n: Long): Long {
            val count = n.coerceIn(0L, buffer.remaining().toLong()).toInt()
            buffer.position(buffer.position() + count)
            return count.toLong()
        }

        override fun available(): Int = buffer.remaining()
    }

    /** Fails when the data runs past or ends short of the record's size, or its CRC differs from the record's. */
    private class VerifyingStream(input: InputStream, private val record: ZipEntryRecord) : FilterInputStream(input) {
        private val crc = CRC32()
        private var count = 0L

        override fun read(): Int {
            val byte = super.read()
            if (byte < 0) {
                verifyEnd()
            } else {
                crc.update(byte)
                count(1)
            }
            return byte
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = super.read(b, off, len)
            if (read < 0) {
                verifyEnd()
            } else {
                crc.update(b, off, read)
                count(read)
            }
            return read
        }

        override fun skip(n: Long): Long {
            val buffer = ByteArray(8192)
            var skipped = 0L
            while (skipped < n) {
                val read = read(buffer, 0, minOf(buffer.size.toLong(), n - skipped).toInt())
                if (read < 0) break
                skipped += read
            }
            return skipped
        }

        override fun markSupported(): Boolean = false

        private fun count(read: Int) {
            count += read
            if (count > record.size) throw IOException("${record.name} is longer than its ${record.size} bytes")
        }

        private fun verifyEnd() {
            if (count != record.size) throw IOException("${record.name} ended at $count of ${record.size} bytes")
            if (crc.value != record.crc) throw IOException("${record.name} failed its CRC check")
        }
    }

    /** Raw deflate data; releases its inflater on close, which [InflaterInputStream] leaves to its caller. */
    private class InflatingStream(input: InputStream) : InflaterInputStream(input, Inflater(true), 8192) {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            try {
                super.close()
            } finally {
                inf.end()
            }
        }
    }
}
