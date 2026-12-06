package eu.kanade.tachiyomi.ui.reader.narration

import android.content.Context
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.novel.TDMR
import tachiyomi.source.local.LocalNovelSource

/** A controller for the chapter's EPUB overlay, at [rate] and not yet loaded. */
internal fun epubNarrationController(
    context: Context,
    scope: CoroutineScope,
    info: LocalNovelSource.NarrationInfo,
    rate: Float,
    callbacks: NarrationController.Callbacks,
): NarrationController = NarrationController(
    context = context,
    scope = scope,
    audioSource = EpubNarrationAudioSource(context, info.epubUri, info.fingerprint),
    callbacks = callbacks,
).also { it.setRate(rate) }

internal fun Context.toastNarrationFailure(error: Throwable) {
    val reason = error.message ?: error.javaClass.simpleName
    toast(stringResource(TDMR.strings.narration_playback_failed, reason))
}

/**
 * The chapter whose next progress checkpoint follows an explicit seek, which may move far back.
 * Playback can pass the seek target before its checkpoint is saved, so any checkpoint of that chapter consumes it.
 */
internal class NarrationSeekGrant {

    var chapterId: Long? = null
        private set

    /** Grants [chapterId], returning the grant it replaces so a rejected seek can [restore] it. */
    fun grant(chapterId: Long?): Long? = this.chapterId.also { this.chapterId = chapterId }

    fun restore(previous: Long?) {
        chapterId = previous
    }

    fun has(chapterId: Long): Boolean = this.chapterId == chapterId

    /** True once for the first checkpoint of [chapterId] after a seek. */
    fun take(chapterId: Long): Boolean = has(chapterId).also { if (it) this.chapterId = null }

    fun clear() {
        chapterId = null
    }
}
