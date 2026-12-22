package mihon.core.archive

import android.content.Context
import android.os.ParcelFileDescriptor
import com.hippo.unifile.UniFile

internal fun UniFile.openFileDescriptor(context: Context, mode: String): ParcelFileDescriptor =
    context.contentResolver.openFileDescriptor(uri, mode) ?: error("Failed to open file descriptor: ${filePath ?: uri}")

fun UniFile.archiveReader(context: Context, indexEntries: Boolean = false) =
    openFileDescriptor(context, "r").use { ArchiveReader(it, indexEntries) }

fun UniFile.epubReader(context: Context) = EpubReader(archiveReader(context))
