package ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import parsers.vgr.models.Paragraph
import parsers.vgr.models.Section
import parsers.vgr.models.Sermon
import ui.screens.table.findInSermon
import ui.screens.table.markMatches
import kotlin.test.Test
import kotlin.test.assertEquals

class FindInSermonTest {
    private fun p(n: Int?, text: String) = Paragraph(n?.toLong(), null, n, text, false, content = mutableListOf())
    private val sermon = Sermon(
        id = null, dateCode = "65-1127", date = "", language = "en", location = "", title = "T", sortDate = "", c = 0, i = 0, ct = "",
        sections = listOf(Section(null, false, false, "a", "", mutableListOf(p(1, "In the beginning was the Word"), p(null, "the word heading"), p(2, "Nothing here"), p(3, "the WORD was made flesh")))),
    )

    @Test fun findsNumberedParagraphsInOrderIgnoringCase() =
        assertEquals(listOf(1, 3), findInSermon(sermon, " word ").map { it.paragraphNumber })

    @Test fun blankFindsNothing() = assertEquals(emptyList(), findInSermon(sermon, "  "))

    @Test fun marksEveryMatch() {
        val marked = AnnotatedString("word Word sword").markMatches("word", Color.Red)
        assertEquals(listOf(0, 5, 11), marked.spanStyles.map { it.start })
    }
}
