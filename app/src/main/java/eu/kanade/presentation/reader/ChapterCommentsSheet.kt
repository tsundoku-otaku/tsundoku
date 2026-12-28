package eu.kanade.presentation.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.imeAwareDialogProperties
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.comments.CommentsUnsupportedException
import eu.kanade.tachiyomi.source.model.SComment
import eu.kanade.tachiyomi.ui.reader.comments.ReaderComments
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import tachiyomi.i18n.MR
import tachiyomi.i18n.novel.TDMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

private const val MAX_INDENT = 3
private const val LOAD_MORE_DISTANCE = 3

private class CommentRow(val comment: SComment, val depth: Int)

private fun List<SComment>.toRows(depth: Int = 0): List<CommentRow> =
    flatMap { listOf(CommentRow(it, depth)) + it.replies.toRows(depth + 1) }

@Composable
fun ChapterCommentsSheet(
    chapterTitle: String,
    state: ReaderComments.State,
    onDismissRequest: () -> Unit,
    onLoadMore: () -> Unit,
    onPost: (text: String, parentId: String?) -> Unit,
    onLogin: (String) -> Unit,
    onOpenInWebView: (() -> Unit)?,
) {
    // Id and author only, so the reply target survives rotation
    var replyToId by rememberSaveable { mutableStateOf<String?>(null) }
    var replyToAuthor by rememberSaveable { mutableStateOf<String?>(null) }

    AdaptiveSheet(onDismissRequest = onDismissRequest, properties = imeAwareDialogProperties) {
        Column(modifier = Modifier.fillMaxHeight(0.85f).imePadding()) {
            Row(
                modifier = Modifier.padding(
                    start = MaterialTheme.padding.medium,
                    top = MaterialTheme.padding.small,
                    bottom = MaterialTheme.padding.small,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(TDMR.strings.action_comments),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = chapterTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismissRequest) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.strings.action_close))
                }
            }
            HorizontalDivider()

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.comments.isEmpty()) {
                    EmptyComments(state, onRetry = onLoadMore, onOpenInWebView = onOpenInWebView)
                } else {
                    CommentList(
                        state,
                        onLoadMore = onLoadMore,
                        onReply = {
                            replyToId = it.id
                            replyToAuthor = it.author
                        },
                    )
                }
            }

            when {
                state.canPost -> CommentField(
                    state = state,
                    replyToId = replyToId,
                    replyToAuthor = replyToAuthor,
                    onCancelReply = {
                        replyToId = null
                        replyToAuthor = null
                    },
                    onPost = onPost,
                )
                state.loginUrl != null -> TextButton(
                    onClick = { onLogin(state.loginUrl) },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(stringResource(TDMR.strings.comments_login))
                }
                state.comments.isNotEmpty() && onOpenInWebView != null -> TextButton(
                    onClick = onOpenInWebView,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(stringResource(TDMR.strings.comments_post_on_website))
                }
            }
        }
    }
}

@Composable
private fun EmptyComments(
    state: ReaderComments.State,
    onRetry: () -> Unit,
    onOpenInWebView: (() -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxWidth().fillMaxHeight().padding(MaterialTheme.padding.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (state.isLoading) {
            CircularProgressIndicator()
            return@Column
        }
        val isUnsupported = state.error is CommentsUnsupportedException
        Text(
            text = when {
                isUnsupported -> stringResource(TDMR.strings.comments_unsupported)
                state.error != null -> errorMessage(state.error)
                else -> stringResource(TDMR.strings.comments_empty)
            },
            textAlign = TextAlign.Center,
        )
        if (state.error != null && !isUnsupported) {
            TextButton(onClick = onRetry) { Text(stringResource(MR.strings.action_retry)) }
        }
        if (onOpenInWebView != null) {
            TextButton(onClick = onOpenInWebView) { Text(stringResource(MR.strings.action_open_in_web_view)) }
        }
    }
}

@Composable
private fun CommentList(
    state: ReaderComments.State,
    onLoadMore: () -> Unit,
    onReply: (SComment) -> Unit,
) {
    val rows = remember(state.comments) { state.comments.toRows() }
    val avatarLoader = avatarImageLoader()
    val listState = rememberLazyListState()
    val nearEnd by remember(rows.size) {
        derivedStateOf {
            val info = listState.layoutInfo
            // The count check waits for the layout of the latest rows, plus the footer
            info.totalItemsCount == rows.size + 1 &&
                (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - LOAD_MORE_DISTANCE
        }
    }
    // Keyed on the size as well, so a short page that leaves the end in view loads the next one
    LaunchedEffect(nearEnd, rows.size, state.hasNextPage, state.error, state.isLoading) {
        if (nearEnd && state.hasNextPage && state.error == null && !state.isLoading) onLoadMore()
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxHeight()) {
        itemsIndexed(rows) { _, row ->
            // Ids invented by the app are not reply targets the provider knows;
            // offering Reply would silently publish a new thread instead
            val canReply = state.canPost && row.comment.canReply
            CommentItem(row, avatarLoader, onReply = { onReply(row.comment) }.takeIf { canReply })
        }
        item {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.padding(MaterialTheme.padding.medium))
                } else if (state.error != null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(errorMessage(state.error), textAlign = TextAlign.Center)
                        TextButton(onClick = onLoadMore) { Text(stringResource(MR.strings.action_retry)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentItem(row: CommentRow, avatarLoader: ImageLoader, onReply: (() -> Unit)?) {
    val comment = row.comment
    var revealed by rememberSaveable(comment.id) { mutableStateOf(!comment.isSpoiler) }
    val linkColor = MaterialTheme.colorScheme.primary
    val text = remember(comment.content, linkColor) {
        AnnotatedString.fromHtml(
            comment.content,
            linkStyles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
        ).let { it.subSequence(0, it.text.trimEnd().length) } // Paragraphs end in blank lines
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = MaterialTheme.padding.medium + 20.dp * row.depth.coerceAtMost(MAX_INDENT),
                end = MaterialTheme.padding.medium,
                top = MaterialTheme.padding.small,
                bottom = MaterialTheme.padding.small,
            ),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        if (comment.avatarUrl != null) {
            AsyncImage(
                model = comment.avatarUrl,
                imageLoader = avatarLoader,
                contentDescription = null,
                modifier = Modifier.size(32.dp).clip(CircleShape),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                Text(
                    text = comment.author.ifEmpty { stringResource(TDMR.strings.comments_anonymous) },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                val date = if (comment.date > 0) relativeTimeSpanString(comment.date) else comment.dateText
                if (date != null) {
                    Text(
                        text = date,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (revealed) {
                Text(text = text, style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    text = stringResource(TDMR.strings.comments_spoiler),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { revealed = true },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                comment.likes?.let { likes ->
                    Icon(
                        Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = likes.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                if (onReply != null) {
                    Text(
                        text = stringResource(TDMR.strings.comments_reply),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable(role = Role.Button, onClick = onReply)
                            .padding(vertical = MaterialTheme.padding.small),
                    )
                }
            }
        }
    }
}

@Composable
private fun CommentField(
    state: ReaderComments.State,
    replyToId: String?,
    replyToAuthor: String?,
    onCancelReply: () -> Unit,
    onPost: (String, String?) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var clearedAt by rememberSaveable { mutableIntStateOf(state.postedCount) }
    LaunchedEffect(state.postedCount) {
        if (state.postedCount != clearedAt) {
            clearedAt = state.postedCount
            text = ""
            onCancelReply()
        }
    }

    Column(modifier = Modifier.padding(MaterialTheme.padding.small)) {
        if (replyToId != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(TDMR.strings.comments_replying_to, replyToAuthor.orEmpty()),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onCancelReply) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.strings.action_cancel))
                }
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.isPosting,
            placeholder = { Text(stringResource(TDMR.strings.comments_write)) },
            maxLines = 5,
            isError = state.postError != null,
            supportingText = state.postError?.let { error -> { Text(errorMessage(error)) } },
            trailingIcon = {
                IconButton(
                    onClick = { onPost(text, replyToId) },
                    enabled = text.isNotBlank() && !state.isPosting,
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.Send,
                        contentDescription = stringResource(TDMR.strings.comments_send),
                    )
                }
            },
        )
    }
}

@Composable
private fun errorMessage(error: Throwable): String = with(LocalContext.current) { error.formattedMessage }

/**
 * Avatars are provider-controlled URLs: load them with no cookie jar and no
 * scheme-changing redirects, so a redirect to HTTP can never carry a stored
 * session cookie in cleartext.
 */
@Composable
private fun avatarImageLoader(): ImageLoader {
    val context = LocalContext.current
    return remember(context) {
        val client = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followSslRedirects(false)
            .build()
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory { client }) }
            .build()
    }
}
