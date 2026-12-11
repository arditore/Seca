package com.seca.core.suite

import com.seca.core.design.SecaAppIdentity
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
 *
 * This file is the same in the Seca and the Seca Files repositories, so it finds the apps from
 * [LauncherEntry.FAMILY] and checks those whose sources are here.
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
        val manifests = LauncherEntry.FAMILY
            .map { File(root(), "apps/${it.removePrefix("com.seca.")}/src/main/AndroidManifest.xml") }
            .filter { it.isFile }
        assertTrue("no app of the family in this repository", manifests.isNotEmpty())

        val missing = manifests.flatMap { manifest ->
            val text = manifest.readText()
            LauncherEntry.ALIASES.filterNot { text.contains("android:name=\"$it\"") }.map { "$manifest $it" }
        }

        assertTrue(missing.joinToString(), missing.isEmpty())
    }

    /** Seca Files is not in the bar, but its icon must change with the others. */
    @Test
    fun `every app of the bar and seca files are told, once each`() {
        val family = LauncherEntry.FAMILY

        assertTrue("com.seca.files" in family)
        SecaAppIdentity.entries.forEach { assertTrue(it.packageName, it.packageName in family) }
        assertEquals(family.size, family.toSet().size)
    }

    /** Android delivers no message to an app the sender cannot see. */
    @Test
    fun `every app told is one the manifest lets the sender see`() {
        val manifest = File(root(), "core/suite/src/main/AndroidManifest.xml").readText()

        val unseen = LauncherEntry.FAMILY.filterNot { manifest.contains("<package android:name=\"$it\" />") }

        assertTrue(unseen.joinToString(), unseen.isEmpty())
    }

    private fun root(): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
}
