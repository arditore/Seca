package com.seca.core.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The home screen entry, named and drawn either way (#33, #131).
 *
 * What matters most is what nobody chose: a phone that never opens either setting must keep
 * the entry it always had, because a launcher that sees a new one takes the old icon off the
 * home screen.
 */
class LauncherEntryTest {

    @Test
    fun `nothing chosen is the entry the apps have always had`() {
        assertEquals(".LauncherSeca", LauncherEntry.aliasFor(plain = false, simple = false))
    }

    @Test
    fun `each pairing of name and icon has an entry of its own`() {
        val all = listOf(false, true).flatMap { plain -> listOf(false, true).map { LauncherEntry.aliasFor(plain, it) } }

        assertEquals(4, all.toSet().size)
        assertEquals(LauncherEntry.ALIASES.toSet(), all.toSet())
    }

    /** An entry the code enables and no manifest declares would leave the app with no icon. */
    @Test
    fun `every app declares every entry`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
        val missing = listOf("contacts", "phone", "messages").flatMap { app ->
            val manifest = File(root, "apps/$app/src/main/AndroidManifest.xml").readText()
            LauncherEntry.ALIASES.filterNot { manifest.contains("android:name=\"$it\"") }.map { "$app $it" }
        }

        assertTrue(missing.joinToString(), missing.isEmpty())
    }
}
