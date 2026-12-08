package com.seca.messages.sms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading back the reactions an iPhone sends as sentences (#115).
 *
 * The danger is not missing one: it is taking a message somebody wrote for a reaction and
 * hiding it. So the tests that matter most here are the ones where nothing is found.
 */
class TapbackTextTest {

    @Test
    fun `the six an iPhone names`() {
        assertEquals("❤️", TapbackText.of("Loved “See you at five”")?.emoji)
        assertEquals("👍", TapbackText.of("Liked “See you at five”")?.emoji)
        assertEquals("👎", TapbackText.of("Disliked “See you at five”")?.emoji)
        assertEquals("😂", TapbackText.of("Laughed at “See you at five”")?.emoji)
        assertEquals("‼️", TapbackText.of("Emphasized “See you at five”")?.emoji)
        assertEquals("❓", TapbackText.of("Questioned “See you at five”")?.emoji)
    }

    @Test
    fun `the message it belongs to comes out of the quotation`() {
        assertEquals("See you at five", TapbackText.of("Loved “See you at five”")?.quoted)
    }

    @Test
    fun `straight quotation marks are read too, since gateways change them`() {
        assertEquals("See you at five", TapbackText.of("Loved \"See you at five\"")?.quoted)
    }

    @Test
    fun `any emoji at all, the way a newer iPhone sends it`() {
        val reaction = TapbackText.of("Reacted 🎉 to “We got the flat”")

        assertEquals("🎉", reaction?.emoji)
        assertEquals("We got the flat", reaction?.quoted)
    }

    @Test
    fun `taking a reaction back is a reaction too`() {
        val removed = TapbackText.of("Removed a heart from “See you at five”")

        assertEquals(true, removed?.removed)
        assertEquals("See you at five", removed?.quoted)
    }

    @Test
    fun `a sentence somebody wrote is left alone`() {
        assertNull(TapbackText.of("Loved the film, thank you"))
        assertNull(TapbackText.of("I liked “Dune” more than the book"))
        assertNull(TapbackText.of("Laughed at your joke all evening"))
        assertNull(TapbackText.of("Questioned by the police today, long story"))
        assertNull(TapbackText.of(""))
    }

    @Test
    fun `a quotation with nothing in it is not a reaction`() {
        assertNull(TapbackText.of("Loved “”"))
    }

    @Test
    fun `a paragraph that opens with one of the words is not one`() {
        val long = "Loved “" + "a".repeat(600) + "”"

        assertNull(TapbackText.of(long))
    }

    @Test
    fun `a message quoting several lines is still read`() {
        val reaction = TapbackText.of("Loved “first line\nsecond line”")

        assertTrue(reaction?.quoted?.contains("second line") == true)
    }
}

/**
 * Putting those reactions back where they belong, in a conversation (#115).
 */
class FoldTapbacksTest {

    private fun message(id: Long, body: String, mine: Boolean) = Message(
        id = id,
        threadId = 1,
        address = "+33612345678",
        body = body,
        date = id,
        status = if (mine) MessageStatus.Sent else MessageStatus.Received,
    )

    @Test
    fun `the reaction lands on the message it quotes and leaves the conversation`() {
        val folded = foldTapbacks(
            listOf(
                message(1, "See you at five", mine = true),
                message(2, "Loved “See you at five”", mine = false),
            ),
        )

        assertEquals(1, folded.size)
        assertEquals("❤️", folded.single().theirReaction)
    }

    @Test
    fun `a reaction to a message nobody has keeps being a message`() {
        val folded = foldTapbacks(listOf(message(2, "Loved “something from last year”", mine = false)))

        assertEquals(1, folded.size)
        assertEquals("Loved “something from last year”", folded.single().body)
    }

    @Test
    fun `taking it back takes it off the bubble`() {
        val folded = foldTapbacks(
            listOf(
                message(1, "See you at five", mine = true),
                message(2, "Loved “See you at five”", mine = false),
                message(3, "Removed a heart from “See you at five”", mine = false),
            ),
        )

        assertEquals(1, folded.size)
        assertNull(folded.single().theirReaction)
    }

    @Test
    fun `a sentence this phone sent is not read as a reaction to itself`() {
        val sent = listOf(message(1, "Loved “See you at five”", mine = true))

        assertEquals(sent, foldTapbacks(sent))
    }

    @Test
    fun `a conversation with no reactions in it is handed back untouched`() {
        val plain = listOf(message(1, "Hello", mine = true), message(2, "Hello yourself", mine = false))

        assertEquals(plain, foldTapbacks(plain))
    }
}
