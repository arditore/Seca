package com.seca.core.model

import android.content.Context
import android.content.res.Resources
import android.os.LocaleList
import java.util.Locale

/**
 * The languages Seca ships, as `localeFilters` in the build lists them.
 *
 * A test holds this to that list, because the two falling out of step is not hypothetical: this
 * named three of them while the apps shipped six, so a German phone was given its screens in
 * German and its dates in English (reported with a screenshot of a call list reading
 * "Sunday, November 15" on a German handset).
 */
val ShippedLanguages = listOf("en", "fr", "es", "pl", "de", "tr", "zh", "fa", "it", "vi")

/**
 * The locale dates, times and numbers are written in, matching the language the screens
 * resolve to.
 *
 * The owner's first locale in a language Seca ships keeps its own regional formats, and a phone
 * in a language Seca does not ship gets English, like the screens: a Japanese phone reading
 * English words beside Japanese dates is worse than English throughout.
 *
 * Read from the app's own configuration and not from the phone's. A language picked for one
 * app alone, which is what the language setting in each app does, changes what that app's
 * screens resolve to and leaves `LocaleList.getDefault()` on the phone's language. Reading
 * the default gave a German Seca Phone on an English phone "Heute" and "Gestern" above
 * "Wednesday, 9 December" (#129).
 */
fun uiLocale(context: Context): Locale {
    appResources = context.applicationContext?.resources ?: context.resources
    return firstShipped(context.resources.configuration.locales)
}

/**
 * The same, for code that has no context at hand.
 *
 * It reads the app's configuration as soon as any screen has asked with one, which every app
 * does as it opens, and the phone's own list before that.
 */
fun uiLocale(): Locale {
    // Unit tests run without Android's locale list, so the phone's may be null: declared
    // nullable, it falls through to the JVM's default rather than failing a check.
    val phone: LocaleList? = LocaleList.getDefault()
    return firstShipped(appResources?.configuration?.locales ?: phone)
}

/** The app's resources, which follow the language chosen for it, once a context has been seen. */
@Volatile
private var appResources: Resources? = null

private fun firstShipped(list: LocaleList?): Locale {
    val candidates = if (list != null && !list.isEmpty) (0 until list.size()).map(list::get) else listOf(Locale.getDefault())
    return firstShipped(candidates)
}

/** The first of [candidates] in a language Seca ships, or English. */
internal fun firstShipped(candidates: List<Locale>): Locale =
    candidates.firstOrNull { it.language in ShippedLanguages } ?: Locale.ENGLISH
