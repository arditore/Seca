package com.seca.core.contacts

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The order a list of contacts comes out in, and the letter each one is filed under (#120, #109).
 *
 * Every case here was reported by somebody looking at their own address book: a list whose
 * letters down the side read L S H J A Y, a row of doctors filed under D, and an "Andreas"
 * sitting after all the other Andreases because his given name field holds his whole name.
 */
class ContactOrderTest {

    private fun row(id: Long, display: String) =
        ContactRow(id = id, lookupKey = "k$id", name = display, starred = false, photoUri = null)

    @Test
    fun `the whole name is compared, not the first word and then the rest`() {
        val rows = listOf(row(1, "Andreas Roßberg"), row(2, "Andreas Przesang BBK Greiz"))
        val names = mapOf(
            1L to ("Andreas" to "Roßberg"),
            // As an import leaves it: everything in the given name, nothing in the family name.
            2L to ("Andreas Przesang BBK Greiz" to ""),
        )

        val ordered = ordered(rows, NameOrder.GivenName, names)

        assertEquals(listOf(2L, 1L), ordered.map { it.id })
    }

    @Test
    fun `a title is not the name a contact is filed under`() {
        val rows = listOf(row(1, "Dr. Hans Meier"), row(2, "Anna Bauer"))
        val names = mapOf(1L to ("Hans" to "Meier"), 2L to ("Anna" to "Bauer"))

        val ordered = ordered(rows, NameOrder.GivenName, names)

        assertEquals(listOf("Anna Bauer", "Hans Meier"), ordered.map { it.sortKey })
    }

    @Test
    fun `by surname, the key starts with the surname`() {
        val rows = listOf(row(1, "Lisa Heimbuch"), row(2, "Lars Bauer"), row(3, "Lydia Dörfel"))
        val names = mapOf(
            1L to ("Lisa" to "Heimbuch"),
            2L to ("Lars" to "Bauer"),
            3L to ("Lydia" to "Dörfel"),
        )

        val ordered = ordered(rows, NameOrder.FamilyName, names)

        assertEquals(listOf("Bauer Lars", "Dörfel Lydia", "Heimbuch Lisa"), ordered.map { it.sortKey })
        // Which is what the letters down the side are taken from, so they read B D H and not
        // the L L L of the given names.
        assertEquals(listOf('B', 'D', 'H'), ordered.map { it.sortKey.first() })
    }

    @Test
    fun `a contact with no name of its own keeps the one the phone shows`() {
        val ordered = ordered(listOf(row(1, "+33 6 12 34 56 78")), NameOrder.GivenName, emptyMap())

        assertEquals("+33 6 12 34 56 78", ordered.single().sortKey)
    }

    @Test
    fun `one half of a name missing does not leave a space in front of the other`() {
        assertEquals("Prince", sortKeyOf(given = "Prince", family = "", display = "Prince", order = NameOrder.FamilyName))
        assertEquals("Meier", sortKeyOf(given = "", family = "Meier", display = "Meier", order = NameOrder.GivenName))
    }
}
