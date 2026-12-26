// Copyright 2027 by Adsumsoft. Licensed under CC BY-NC 4.0, see LICENSE.
// Provided as is, without warranty or liability, see DISCLAIMER.md.

package app.gruevision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks that streamed text is cut into sentences that sound right when spoken. */
class SentenceChunkerTest {
    private val chunker = SentenceChunker()

    @Test
    fun `speaks a sentence as soon as the next one begins`() {
        assertEquals(emptyList<String>(), chunker.add("A table is "))
        assertEquals(emptyList<String>(), chunker.add("ahead."))
        assertEquals(listOf("A table is ahead."), chunker.add(" The door"))
        assertEquals("The door", chunker.finish())
        assertNull(chunker.finish())
    }

    @Test
    fun `does not split decimals, even across pieces`() {
        assertEquals(emptyList<String>(), chunker.add("About 2."))
        assertEquals(listOf("About 2.5 meters away."), chunker.add("5 meters away. "))
    }

    @Test
    fun `removes formatting that would be read aloud`() {
        assertEquals(listOf("Obstacles", "A chair on the left."), chunker.add("**Obstacles**\n- A *chair* on the left.\n"))
    }

    @Test
    fun `splits languages that do not use spaces`() {
        assertEquals(listOf("前に机があります。"), chunker.add("前に机があります。右"))
    }
}
