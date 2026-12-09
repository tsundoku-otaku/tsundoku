package eu.kanade.tachiyomi.util.system

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.time.Duration.Companion.seconds

val Context.workManager: WorkManager
    get() = WorkManager.getInstance(this)

// MigrationJob/QuickMigrateJob pass includeEnqueued: a job restored after process death sits ENQUEUED
// for a moment before WorkManager moves it back to RUNNING
suspend fun WorkManager.isRunning(tag: String, includeEnqueued: Boolean = false): Boolean {
    val list = getWorkInfosByTagFlow(tag).first()
    return list.any {
        it.state == WorkInfo.State.RUNNING || (includeEnqueued && it.state == WorkInfo.State.ENQUEUED)
    }
}

/**
 * Makes this worker run in the context of a foreground service.
 *
 * Note that this function is a no-op if the process is subject to foreground
 * service restrictions.
 *
 * Moving to foreground service context requires the worker to run a bit longer,
 * allowing Service.startForeground() to be called and avoiding system crash.
 */
suspend fun CoroutineWorker.setForegroundSafely() {
    try {
        setForeground(getForegroundInfo())
        delay(0.5.seconds)
    } catch (e: IllegalStateException) {
        logcat(LogPriority.ERROR, e) { "Not allowed to set foreground job" }
    }
}
