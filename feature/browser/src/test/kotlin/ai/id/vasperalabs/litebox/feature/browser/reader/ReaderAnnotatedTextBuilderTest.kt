package ai.id.vasperalabs.litebox.feature.browser.reader

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.TextSpan

class ReaderAnnotatedTextBuilderTest {
    @Test
    fun build_inlineFormattingAndHttpLinks_appliesStylesAndInvokesSafeClickListener() {
        val clickedUrls = mutableListOf<String>()
        val spans = listOf(
            TextSpan(
                text = "Bold ",
                bold = true,
                italic = false,
                underline = false,
                strikethrough = false,
                monospace = false,
                linkUrl = null,
            ),
            TextSpan(
                text = "Italic ",
                bold = false,
                italic = true,
                underline = false,
                strikethrough = false,
                monospace = false,
                linkUrl = null,
            ),
            TextSpan(
                text = "Under ",
                bold = false,
                italic = false,
                underline = true,
                strikethrough = false,
                monospace = false,
                linkUrl = null,
            ),
            TextSpan(
                text = "Strike ",
                bold = false,
                italic = false,
                underline = false,
                strikethrough = true,
                monospace = false,
                linkUrl = null,
            ),
            TextSpan(
                text = "Code ",
                bold = false,
                italic = false,
                underline = false,
                strikethrough = false,
                monospace = true,
                linkUrl = null,
            ),
            TextSpan(
                text = "SafeLink ",
                bold = false,
                italic = false,
                underline = false,
                strikethrough = false,
                monospace = false,
                linkUrl = "https://safe.example/story",
            ),
            TextSpan(
                text = "JsBad ",
                bold = false,
                italic = false,
                underline = false,
                strikethrough = false,
                monospace = false,
                linkUrl = "javascript:alert(1)",
            ),
            TextSpan(
                text = "DataBad",
                bold = false,
                italic = false,
                underline = false,
                strikethrough = false,
                monospace = false,
                linkUrl = "data:text/html,x",
            ),
        )

        val annotated = ReaderAnnotatedTextBuilder.build(
            spans = spans,
            linkColorArgb = 0xFF1565C0.toInt(),
            onLinkClick = { clickedUrls += it },
        )

        assertEquals("Bold Italic Under Strike Code SafeLink JsBad DataBad", annotated.text)

        assertTrue(annotated.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(annotated.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
        assertTrue(annotated.spanStyles.any { it.item.textDecoration == TextDecoration.Underline })
        assertTrue(annotated.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })
        assertTrue(annotated.spanStyles.any { it.item.fontFamily == FontFamily.Monospace })

        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(1, links.size)
        val linkRange = links.single()
        assertEquals("SafeLink ", annotated.text.substring(linkRange.start, linkRange.end))

        val urlAnnotation = linkRange.item as LinkAnnotation.Url
        assertEquals("https://safe.example/story", urlAnnotation.url)
        val listener = urlAnnotation.linkInteractionListener
        assertNotNull(listener)
        listener?.onClick(urlAnnotation)
        assertEquals(listOf("https://safe.example/story"), clickedUrls)
    }
}
