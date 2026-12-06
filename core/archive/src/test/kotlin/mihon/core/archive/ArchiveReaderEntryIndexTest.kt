package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ArchiveReaderEntryIndexTest {

    @Test
    fun `an archive whose entries each appear once is indexed by header offset`() {
        val index = ArchiveReader.entryIndex(
            names = listOf("mimetype", "OEBPS/content.opf", "OEBPS/ch1.xhtml"),
            records = listOf("mimetype" to 0L, "OEBPS/content.opf" to 54L, "OEBPS/ch1.xhtml" to 812L),
        )

        assertEquals(mapOf("mimetype" to 0L, "OEBPS/content.opf" to 54L, "OEBPS/ch1.xhtml" to 812L), index)
    }

    @Test
    fun `an outdated local copy of an entry leaves the archive unindexed`() {
        // Updated in place: the old ch1.xhtml record is still in the file, the central directory lists
        // only the newer one, so the regular listing names it once and the local-header walk twice.
        val index = ArchiveReader.entryIndex(
            names = listOf("mimetype", "OEBPS/ch1.xhtml"),
            records = listOf("mimetype" to 0L, "OEBPS/ch1.xhtml" to 54L, "OEBPS/ch1.xhtml" to 2048L),
        )

        assertNull(index)
    }

    @Test
    fun `a name listed twice by the regular listing leaves the archive unindexed`() {
        val index = ArchiveReader.entryIndex(
            names = listOf("a.xhtml", "a.xhtml"),
            records = listOf("a.xhtml" to 0L, "a.xhtml" to 300L),
        )

        assertNull(index)
    }

    @Test
    fun `different entries on the two sides leave the archive unindexed`() {
        val index = ArchiveReader.entryIndex(
            names = listOf("a.xhtml", "b.xhtml"),
            records = listOf("a.xhtml" to 0L, "c.xhtml" to 300L),
        )

        assertNull(index)
    }
}
