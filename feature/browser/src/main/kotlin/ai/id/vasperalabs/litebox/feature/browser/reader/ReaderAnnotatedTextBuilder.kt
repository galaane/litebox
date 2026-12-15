package ai.id.vasperalabs.litebox.feature.browser.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.TextSpan

/**
 * Converts Rust Readability [TextSpan] lists into Compose [AnnotatedString]s while restricting
 * clickable links strictly to validated `http://` and `https://` URLs routed to [onLinkClick].
 */
object ReaderAnnotatedTextBuilder {
    /** Builds a styled [AnnotatedString] from [spans] using [linkColorArgb] and [onLinkClick] for safe links. */
    fun build(
        spans: List<TextSpan>,
        linkColorArgb: Int,
        onLinkClick: (String) -> Unit,
    ): AnnotatedString = buildAnnotatedString {
        val linkColor = Color(linkColorArgb)
        for (span in spans) {
            if (span.text.isEmpty()) continue
            val safeUrl = sanitizeHttpUrlOrNull(span.linkUrl)
            val decoration = resolveDecoration(
                underline = span.underline,
                strikethrough = span.strikethrough,
            )
            val hasInlineStyle = span.bold || span.italic || span.monospace || decoration != null
            val spanStyle = SpanStyle(
                fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.monospace) FontFamily.Monospace else null,
                textDecoration = decoration,
            )

            val appendFormatted: AnnotatedString.Builder.() -> Unit = {
                if (hasInlineStyle) {
                    withStyle(spanStyle) {
                        append(span.text)
                    }
                } else {
                    append(span.text)
                }
            }

            if (safeUrl != null) {
                val linkDecoration = if (span.strikethrough) {
                    TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                } else {
                    TextDecoration.Underline
                }
                withLink(
                    LinkAnnotation.Url(
                        url = safeUrl,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = linkColor,
                                textDecoration = linkDecoration,
                            ),
                        ),
                        // Override Compose's default LocalUriHandler so links never escape the active sandbox/Incognito session.
                        linkInteractionListener = LinkInteractionListener {
                            onLinkClick(safeUrl)
                        },
                    ),
                    appendFormatted,
                )
            } else {
                appendFormatted()
            }
        }
    }

    private fun resolveDecoration(underline: Boolean, strikethrough: Boolean): TextDecoration? = when {
        underline && strikethrough -> TextDecoration.combine(
            listOf(TextDecoration.Underline, TextDecoration.LineThrough),
        )
        underline -> TextDecoration.Underline
        strikethrough -> TextDecoration.LineThrough
        else -> null
    }

    private fun sanitizeHttpUrlOrNull(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        val isHttpOrHttps = parsed.scheme.equals("http", ignoreCase = true) ||
            parsed.scheme.equals("https", ignoreCase = true)
        return if (isHttpOrHttps && parsed.host.isNotBlank()) trimmed else null
    }
}
