package ui

import ui.screens.projection.paragraphStep
import kotlin.test.Test
import kotlin.test.assertEquals

class ParagraphStepTest {
    // sentences of paragraphs 1 (x2), 2 (x3), 3 (x1)
    private val numbers = listOf(1, 1, 2, 2, 2, 3)

    @Test fun nextGoesToTheNextParagraphsFirstSentence() {
        assertEquals(2, paragraphStep(numbers, 0, 1))
        assertEquals(5, paragraphStep(numbers, 3, 1))
        assertEquals(5, paragraphStep(numbers, 5, 1)) // last stays
    }

    @Test fun backGoesToThisParagraphsStartThenThePreviousOne() {
        assertEquals(2, paragraphStep(numbers, 4, -1))
        assertEquals(0, paragraphStep(numbers, 2, -1))
        assertEquals(0, paragraphStep(numbers, 0, -1))
        assertEquals(2, paragraphStep(numbers, 5, -1))
    }
}
