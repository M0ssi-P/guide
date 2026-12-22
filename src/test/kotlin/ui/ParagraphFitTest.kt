package ui

import presentation.DeckItem
import presentation.paragraphShare
import presentation.paragraphText
import kotlin.test.Test
import kotlin.test.assertEquals

class ParagraphFitTest {
    private val items = listOf(DeckItem(1, "¶1", "One."), DeckItem(2, "¶2", "Aaaa."), DeckItem(2, "¶2", "Bbbb."), DeckItem(3, "¶3", "Two."))

    @Test fun measuresTheWholeParagraph() = assertEquals("Aaaa. Bbbb.", paragraphText(items, 2))

    @Test fun sharesFollowTheReading() {
        assertEquals(0f, paragraphShare(items, 1, 0f))
        assertEquals(0.5f, paragraphShare(items, 2, 0f))
        assertEquals(1f, paragraphShare(items, 2, 1f), 0.1f)
    }
}
