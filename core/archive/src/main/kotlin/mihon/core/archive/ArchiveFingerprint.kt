package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import java.security.MessageDigest

private const val FINGERPRINT_BYTES = 64 * 1024

/** Size plus a hash of the first and last 64 KiB, which tells a replaced file at the same URI apart. */
fun archiveFingerprint(descriptor: ParcelFileDescriptor): String {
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
