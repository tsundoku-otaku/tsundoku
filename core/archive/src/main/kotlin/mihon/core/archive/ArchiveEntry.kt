package mihon.core.archive

class ArchiveEntry(
    val name: String,
    val isFile: Boolean,
    val size: Long = -1L,
)
