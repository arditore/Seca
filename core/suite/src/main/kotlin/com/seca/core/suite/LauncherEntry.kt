package com.seca.core.suite

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit
import com.seca.core.design.SecaAppIdentity

/**
 * How the app shows on the home screen: "Contacts" or "Seca Contacts" (#33), and the icon with
 * its gradient or the simplified one (#131).
 *
 * An app's label and icon are fixed in its manifest and cannot be changed while it runs, so the
 * launcher entry lives on four aliases of the same activity, one for each pairing, and exactly
 * one of them is enabled. `MainActivity` itself is never disabled: notifications and the
 * sibling apps start it by name, and a disabled component cannot be started at all.
 *
 * The alias with the Seca name and the gradient keeps the name the launcher entry always had,
 * so a phone that never touches either setting keeps its icon where the owner put it.
 *
 * An app can only enable or disable its own components, so the choice is kept here and each
 * app applies it to itself: the one that is changed does so at once, and tells the others,
 * which do the same.
 */
object LauncherEntry {

    fun plainNames(context: Context): Boolean =
        notes(context).getBoolean(KEY_PLAIN, false)

    fun simpleIcons(context: Context): Boolean =
        notes(context).getBoolean(KEY_SIMPLE, false)

    /** Remembers whichever choice is given, and applies both to this app's own launcher entry. */
    fun apply(context: Context, plain: Boolean? = null, simple: Boolean? = null) {
        notes(context).edit {
            plain?.let { putBoolean(KEY_PLAIN, it) }
            simple?.let { putBoolean(KEY_SIMPLE, it) }
        }
        val wanted = aliasFor(plainNames(context), simpleIcons(context))
        val packages = context.packageManager
        // Enabled first, disabled second. The other way round there is an instant with no
        // launcher entry at all, and a launcher that reads the list in that instant loses the
        // icon until something else makes it look again.
        setEnabled(packages, context, wanted, enabled = true)
        ALIASES.filter { it != wanted }.forEach { setEnabled(packages, context, it, enabled = false) }
    }

    /**
     * The apps whose home screen entry follows the two choices: every app of the suite bar, and
     * Seca Files, which is named and drawn like them but lives in its own repository
     * (arditore/Seca-Files) and has no place in the bar. Each one is told by package name.
     */
    internal val FAMILY: List<String> = (SecaAppIdentity.entries.map { it.packageName } + FILES).distinct()

    /** The alias that shows [plain] names and [simple] icons. */
    internal fun aliasFor(plain: Boolean, simple: Boolean): String = when {
        plain && simple -> PLAIN_SIMPLE
        plain -> PLAIN
        simple -> SECA_SIMPLE
        else -> SECA
    }

    private fun setEnabled(packages: PackageManager, context: Context, alias: String, enabled: Boolean) {
        val component = ComponentName(context.packageName, "${context.packageName}$alias")
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching { packages.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP) }
    }

    // The file keeps its first name, so the choice made before icons could change survives.
    private fun notes(context: Context) =
        context.getSharedPreferences("suite-names", Context.MODE_PRIVATE)

    private const val KEY_PLAIN = "plain"
    private const val KEY_SIMPLE = "simple_icons"
    private const val FILES = "com.seca.files"
    private const val SECA = ".LauncherSeca"
    private const val PLAIN = ".LauncherPlain"
    private const val SECA_SIMPLE = ".LauncherSecaSimple"
    private const val PLAIN_SIMPLE = ".LauncherPlainSimple"
    internal val ALIASES = listOf(SECA, PLAIN, SECA_SIMPLE, PLAIN_SIMPLE)
}
