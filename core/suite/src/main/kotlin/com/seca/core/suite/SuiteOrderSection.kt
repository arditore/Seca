package com.seca.core.suite

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.seca.core.design.SecaAppIdentity
import com.seca.core.design.SecaIcons
import com.seca.core.design.SuiteOrder
import com.seca.core.design.component.IconBadge
import com.seca.core.design.component.SecaGroupItem
import com.seca.core.design.component.SecaSectionLabel
import com.seca.core.design.icon
import com.seca.core.design.identityOf
import com.seca.core.design.isInstalled
import com.seca.core.design.label
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import com.seca.core.design.component.SecaSettingRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * In each Seca app's settings: which order the three stand in along the bottom.
 *
 * Asked for by somebody who reaches for the telephone and keeps finding the contacts. Only
 * shown where there is more than one Seca app on the phone — an order of one is not an order,
 * and in that case the bar is not drawn at all either.
 */
@Composable
fun SuiteOrderSection() {
    val context = LocalContext.current
    val order = SuiteOrder.current()
    val here = remember(order) {
        order.filter { it == identityOf(context) || it.isInstalled(context) }
    }
    if (here.size < 2) return

    SecaSectionLabel(stringResource(R.string.suite_order_section))
    Column {
        here.forEachIndexed { index, app ->
            SecaGroupItem(index = index, count = here.size) {
                val name = stringResource(app.label)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                ) {
                    IconBadge(app.icon)
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 16.dp),
                    )
                    // No arrow where there is nowhere to go, and the gap kept, so the other
                    // arrow stays under the one above it rather than sliding across.
                    if (index > 0) {
                        IconButton(onClick = { SuiteOrderSync.set(context, moved(here, index, -1)) }) {
                            Icon(SecaIcons.ArrowUp, contentDescription = stringResource(R.string.suite_order_up, name))
                        }
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                    if (index < here.size - 1) {
                        IconButton(onClick = { SuiteOrderSync.set(context, moved(here, index, 1)) }) {
                            Icon(SecaIcons.ArrowDown, contentDescription = stringResource(R.string.suite_order_down, name))
                        }
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                }
            }
        }
    }
}

/**
 * In each Seca app's settings: whether the launcher says "Contacts" or "Seca Contacts" (#33),
 * and whether the icons keep their gradient (#131).
 *
 * Each switch changes every Seca app, Seca Files included, because nobody wants some of their
 * icons renamed or redrawn and not the others. A launcher may take a moment to notice, and
 * some redraw the drawer only when something else makes them look again. Changing the icon
 * also moves it: the launcher sees a new entry, so one placed on the home screen has to be
 * placed again.
 */
@Composable
fun SuiteNamesSection() {
    val context = LocalContext.current
    var plain by remember { mutableStateOf(LauncherEntry.plainNames(context)) }
    var simple by remember { mutableStateOf(LauncherEntry.simpleIcons(context)) }
    SecaSectionLabel(stringResource(R.string.suite_names_section))
    SecaGroupItem(index = 0, count = 2) {
        SecaSettingRow(
            icon = SecaIcons.Label,
            title = stringResource(R.string.suite_plain_names),
            subtitle = stringResource(R.string.suite_plain_names_hint),
            modifier = Modifier.toggleable(
                value = plain,
                role = Role.Switch,
                onValueChange = { on ->
                    plain = on
                    SuiteOrderSync.setPlainNames(context, on)
                },
            ),
            trailing = { Switch(checked = plain, onCheckedChange = null) },
        )
    }
    SecaGroupItem(index = 1, count = 2) {
        SecaSettingRow(
            icon = SecaIcons.AutoAwesome,
            title = stringResource(R.string.suite_simple_icons),
            subtitle = stringResource(R.string.suite_simple_icons_hint),
            modifier = Modifier.toggleable(
                value = simple,
                role = Role.Switch,
                onValueChange = { on ->
                    simple = on
                    SuiteOrderSync.setSimpleIcons(context, on)
                },
            ),
            trailing = { Switch(checked = simple, onCheckedChange = null) },
        )
    }
}

/** The list with the app at [from] moved by [by] places. */
private fun moved(order: List<SecaAppIdentity>, from: Int, by: Int): List<SecaAppIdentity> {
    val to = (from + by).coerceIn(0, order.size - 1)
    if (to == from) return order
    return order.toMutableList().apply { add(to, removeAt(from)) }
}

/**
 * Keeps the three apps' copies of the order in step.
 *
 * Whichever app is changed writes its own copy and then tells the others, which is the only way
 * across: an app cannot write another app's settings. The message goes to each sibling by name
 * and is guarded both ways by the Seca signing key, so nothing else can send it and nothing
 * else can hear it.
 */
object SuiteOrderSync {

    internal const val ACTION = "com.seca.suite.action.ORDER"
    private const val EXTRA_ORDER = "order"
    private const val EXTRA_PLAIN_NAMES = "plain_names"
    private const val EXTRA_SIMPLE_ICONS = "simple_icons"
    private const val SEPARATOR = ","

    /** The order the bar stands in, here and in the other apps of the bar. */
    fun set(context: Context, order: List<SecaAppIdentity>) {
        SuiteOrder.store(context, order)
        tell(context, SecaAppIdentity.entries.map { it.packageName }) {
            putExtra(EXTRA_ORDER, order.joinToString(SEPARATOR) { it.name })
        }
    }

    /**
     * Whether the launcher shows the plain names, here and in the siblings.
     *
     * An app can only rename its own entry, so each one is told and does it to itself. A
     * sibling that is not running is woken by the message to do it, which is the whole reason
     * this goes by broadcast rather than by a setting one app reads out of another.
     */
    fun setPlainNames(context: Context, plain: Boolean) {
        LauncherEntry.apply(context, plain = plain)
        tell(context, LauncherEntry.FAMILY) { putExtra(EXTRA_PLAIN_NAMES, plain) }
    }

    /** Whether the launcher shows the simplified icons, here and in the siblings, the same way. */
    fun setSimpleIcons(context: Context, simple: Boolean) {
        LauncherEntry.apply(context, simple = simple)
        tell(context, LauncherEntry.FAMILY) { putExtra(EXTRA_SIMPLE_ICONS, simple) }
    }

    /** Sends the change to each of [packages] but this app, by name. */
    private fun tell(context: Context, packages: List<String>, extras: Intent.() -> Intent) {
        packages
            .filterNot { it == context.packageName }
            .forEach { sibling ->
                runCatching {
                    context.sendBroadcast(
                        Intent(ACTION).setPackage(sibling).extras(),
                        SuiteBackup.PERMISSION,
                    )
                }
            }
    }

    /** Hears a sibling's change. Guarded in the manifest: only the Seca apps reach it. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION) return
            val order = intent.getStringExtra(EXTRA_ORDER)
                ?.split(SEPARATOR)
                ?.mapNotNull { name -> SecaAppIdentity.entries.firstOrNull { it.name == name } }
                ?.takeIf { it.isNotEmpty() }
            val plain = if (intent.hasExtra(EXTRA_PLAIN_NAMES)) {
                intent.getBooleanExtra(EXTRA_PLAIN_NAMES, false)
            } else {
                null
            }
            val simple = if (intent.hasExtra(EXTRA_SIMPLE_ICONS)) {
                intent.getBooleanExtra(EXTRA_SIMPLE_ICONS, false)
            } else {
                null
            }
            // Changing the launcher entry is a call into the package manager, which is not a
            // thing to do on the thread that draws.
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    order?.let { SuiteOrder.store(context, it) }
                    if (plain != null || simple != null) LauncherEntry.apply(context, plain = plain, simple = simple)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
