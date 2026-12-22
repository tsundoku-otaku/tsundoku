package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipCentralDirectoryTest {

    private val chapter = "<html><body>${"word ".repeat(2000)}</body></html>".toByteArray()

    private fun zip(comment: String? = null, block: ZipOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                comment?.let(zip::setComment)
                zip.block()
            }
        }.toByteArray()

    private fun ZipOutputStream.stored(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }
        putNextEntry(
            ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = data.size.toLong()
                compressedSize = data.size.toLong()
                this.crc = crc.value
            },
        )
        write(data)
        closeEntry()
    }

    private fun ZipOutputStream.deflated(name: String, data: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(data)
        closeEntry()
    }

    private fun read(bytes: ByteArray, record: ZipEntryRecord): ByteArray? =
        ZipCentralDirectory.open(ByteBuffer.wrap(bytes), record)?.use { it.readBytes() }

    @Test
    fun `entries whose sizes follow their data are listed with their sizes and read directly`() {
        // ZipOutputStream writes deflated entries with a data descriptor and no sizes in the local header.
        val bytes = zip {
            stored("mimetype", "application/epub+zip".toByteArray())
            putNextEntry(ZipEntry("OEBPS/"))
            closeEntry()
            deflated("OEBPS/ch1.xhtml", chapter)
            deflated("OEBPS/ch2.xhtml", "second".toByteArray())
        }

        val records = ZipCentralDirectory.read(ByteBuffer.wrap(bytes))!!

        assertEquals(listOf("mimetype", "OEBPS/", "OEBPS/ch1.xhtml", "OEBPS/ch2.xhtml"), records.map { it.name })
        assertEquals(chapter.size.toLong(), records[2].size)
        assertEquals("application/epub+zip", read(bytes, records[0])!!.decodeToString())
        assertArrayEquals(chapter, read(bytes, records[2]))
        assertEquals("second", read(bytes, records[3])!!.decodeToString())
    }

    @Test
    fun `an archive comment and data before the archive are allowed for`() {
        val archive = zip(comment = "made by a test") { deflated("a.txt", chapter) }
        val bytes = ByteArray(100) { 7 } + archive

        val records = ZipCentralDirectory.read(ByteBuffer.wrap(bytes))!!

        assertArrayEquals(chapter, read(bytes, records.single()))
    }

    @Test
    fun `an encrypted entry leaves the archive unindexed`() {
        val bytes = zip { deflated("a.txt", chapter) }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val central = (bytes.size - 22 downTo 0).first { buffer.getInt(it) == 0x02014b50 }
        buffer.putShort(central + 8, (buffer.getShort(central + 8).toInt() or 1).toShort())

        assertNull(ZipCentralDirectory.read(buffer))
    }

    @Test
    fun `bytes that are not a whole ZIP archive are not indexed`() {
        val bytes = zip { deflated("a.txt", chapter) }

        assertNull(ZipCentralDirectory.read(ByteBuffer.wrap(bytes.copyOf(bytes.size - 10))))
        assertNull(ZipCentralDirectory.read(ByteBuffer.wrap("not a zip".toByteArray())))
    }

    @Test
    fun `an entry whose local header is not where the central directory says is not opened`() {
        val bytes = zip { deflated("a.txt", chapter) }
        val record = ZipCentralDirectory.read(ByteBuffer.wrap(bytes))!!.single()
        val moved = ZipEntryRecord(record.name, record.method, record.crc, record.compressedSize, record.size, 5)

        assertNull(ZipCentralDirectory.open(ByteBuffer.wrap(bytes), moved))
    }

    @Test
    fun `an entry whose local header names another entry is not opened`() {
        val bytes = zip {
            deflated("a.txt", chapter)
            deflated("b.txt", "other".toByteArray())
        }
        val (a, b) = ZipCentralDirectory.read(ByteBuffer.wrap(bytes))!!
        val swapped = ZipEntryRecord(a.name, b.method, b.crc, b.compressedSize, b.size, b.localHeaderOffset)

        assertNull(ZipCentralDirectory.open(ByteBuffer.wrap(bytes), swapped))
    }

    @Test
    fun `changed entry data fails its CRC check`() {
        val data = "stored chapter text".toByteArray()
        val bytes = zip { stored("a.txt", data) }
        val record = ZipCentralDirectory.read(ByteBuffer.wrap(bytes))!!.single()
        val at = (0 until bytes.size - data.size).first { i -> data.indices.all { bytes[i + it] == data[it] } }
        bytes[at] = 'S'.code.toByte()

        assertThrows<IOException> { read(bytes, record) }
    }

    @Test
    fun `data longer or shorter than the listed size fails`() {
        val bytes = zip { deflated("a.txt", chapter) }
        val record = ZipCentralDirectory.read(ByteBuffer.wrap(bytes))!!.single()
        fun sized(size: Long) =
            ZipEntryRecord(
                record.name,
                record.method,
                record.crc,
                record.compressedSize,
                size,
                record.localHeaderOffset,
            )

        assertThrows<IOException> { read(bytes, sized(record.size - 1)) }
        assertThrows<IOException> { read(bytes, sized(record.size + 1)) }
    }
}
