package com.podcastmbab.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.podcastmbab.data.remote.DescriptionTimestamps

/**
 * Description HTML avec liens cliquables. Les timestamps (`12:34`, `1:02:03`) deviennent des liens
 * qui appellent [onTimestamp] (spec 06 AC4) ; les autres liens s'ouvrent dans le navigateur.
 */
@Composable
fun HtmlText(html: String, onTimestamp: (Long) -> Unit, modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val currentOnTimestamp by rememberUpdatedState(onTimestamp)
    val linkColor = MaterialTheme.colorScheme.primary
    val text = remember(html, linkColor) {
        AnnotatedString.fromHtml(
            htmlString = DescriptionTimestamps.linkify(html),
            linkStyles = TextLinkStyles(
                style = SpanStyle(color = linkColor, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline),
            ),
            linkInteractionListener = LinkInteractionListener { link ->
                val url = (link as? LinkAnnotation.Url)?.url ?: return@LinkInteractionListener
                val ms = DescriptionTimestamps.parseLink(url)
                if (ms != null) currentOnTimestamp(ms) else runCatching { uriHandler.openUri(url) }
            },
        )
    }
    Text(text, modifier = modifier, style = MaterialTheme.typography.bodyMedium)
}
