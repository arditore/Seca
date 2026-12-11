package com.seca.core.model

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.Locale

/**
 * Dates in the language the screens are in (#129).
 *
 * The case from the report: German chosen for the app alone, on a phone that speaks English.
 * The screens resolve to German, the phone's own list stays English, and the dates have to
 * follow the screens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiLocaleTest {

    private val phone: Context = ApplicationProvider.getApplicationContext()

    /** The app as Android hands it over once German was picked for it alone. */
    private fun appIn(locale: Locale): Context {
        val configuration = Configuration(phone.resources.configuration).apply { setLocales(LocaleList(locale)) }
        return phone.createConfigurationContext(configuration)
    }

    @Test
    fun `a language chosen for the app wins over the phone's`() {
        LocaleList.setDefault(LocaleList(Locale.US))

        assertEquals("de", uiLocale(appIn(Locale.GERMANY)).language)
    }

    @Test
    fun `the dates of an app in German are German on an English phone`() {
        LocaleList.setDefault(LocaleList(Locale.US))
        Calendars.remember(phone, SecaCalendar.Phone)

        val written = Calendars.text(appIn(Locale.GERMANY), LocalDate.of(2026, 12, 9), "EEEEdMMMM")

        assertTrue(written, written.contains("Dezember"))
        assertTrue(written, written.contains("Mittwoch"))
    }

    @Test
    fun `a language Seca does not ship falls back to English, like the screens`() {
        assertEquals(Locale.ENGLISH, firstShipped(listOf(Locale.JAPAN)))
        assertEquals("de", firstShipped(listOf(Locale.JAPAN, Locale.GERMANY)).language)
    }
}
