package eu.kanade.presentation.browse.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.source.SourceTypeTag
import eu.kanade.tachiyomi.source.typeTag
import mihon.app.di.appGraph
import tachiyomi.domain.source.model.Source

@Composable
fun SourceTypeBadge(source: Source, modifier: Modifier = Modifier) {
    val sourceManager = LocalContext.current.appGraph.sourceManager
    val fallbackTag = SourceTypeTag.JS.takeIf { source.isJsSource }
    val typeTag = produceState(initialValue = fallbackTag, source.id) {
        value = sourceManager.get(source.id)?.typeTag() ?: fallbackTag
    }.value ?: return

    Text(
        text = typeTag.label,
        modifier = modifier
            .padding(start = 4.dp)
            .background(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                shape = RoundedCornerShape(4.dp),
            )
            .padding(horizontal = 4.dp, vertical = 2.dp),
        fontSize = 10.sp,
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelSmall,
    )
}
