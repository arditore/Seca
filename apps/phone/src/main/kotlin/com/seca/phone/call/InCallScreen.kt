package com.seca.phone.call

import android.telecom.Call
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seca.core.contacts.SharedProfilesClient
import com.seca.core.design.component.SecaDialog
import com.seca.core.design.SecaAppIdentity
import android.net.Uri
import androidx.core.net.toUri
import android.content.Context
import com.seca.phone.placeCall
import com.seca.core.design.SecaIcons
import com.seca.core.design.SecaPaletteSpec
import com.seca.core.design.secaPaletteOf
import com.seca.core.design.SecaTheme
import com.seca.core.design.component.SecaAvatar
import com.seca.core.design.component.SecaGroupItem
import com.seca.core.design.component.SecaProfileBadge
import com.seca.core.design.component.SecaSettingRow
import com.seca.core.design.component.rememberContactThumbnail
import com.seca.core.design.secaCallColors
import com.seca.core.design.secaToneColors
import com.seca.core.model.Profile
import com.seca.core.model.initialsOf
import com.seca.phone.RememberChoice
import kotlinx.coroutines.delay
import com.seca.core.design.label
import androidx.compose.ui.res.stringResource
import com.seca.phone.R
import com.seca.core.design.SecaAvatarShape

/** How long the screen stays to say how the call ended. */
private const val ENDED_MILLIS = 1500L

/**
 * Whether the buttons carry their name under the icon, as the owner chose.
 *
 * Read by every button rather than passed down through each of them. The name
 * stays the button's spoken label either way, so hiding it changes what is
 * drawn and nothing of what a screen reader says.
 */
internal val LocalCallLabels = staticCompositionLocalOf { true }

private val InCallKeys = listOf('1', '2', '3', '4', '5', '6', '7', '8', '9', '*', '0', '#')


/**
 * The call screen: who is calling and their Seca profile, then the buttons
 * the call allows. It closes on its own once the last call has ended.
 */
@Composable
internal fun InCallRoot(onScreenOffNearEar: (Boolean) -> Unit, onDone: () -> Unit) {
    val calls by CallSession.calls.collectAsState()
    val audio by CallSession.audio.collectAsState()
    val ended by CallSession.ended.collectAsState()
    val shown = calls.primary() ?: ended

    LaunchedEffect(calls.isEmpty(), ended) {
        if (calls.isEmpty()) {
            if (ended != null) delay(ENDED_MILLIS)
            CallSession.clearEnded()
            onDone()
        }
    }
    // The screen darkens against the ear while the phone is at it, which starts when the call
    // goes out rather than when it is answered: a face can press a button during the ringing
    // just as well as during the conversation, and every other dialer darkens then too (#94).
    // A call ringing in is the exception, because that screen is one you are meant to look at.
    val talking = shown?.state == Call.STATE_ACTIVE ||
        shown?.state == Call.STATE_DIALING ||
        shown?.state == Call.STATE_CONNECTING
    val earpiece = audio.route?.kind.let { it == null || it == AudioKind.Earpiece }
    LaunchedEffect(talking, earpiece) { onScreenOffNearEar(talking && earpiece) }

    val (palette, black) = rememberSuiteColors()
    val context = LocalContext.current
    val labels = remember(context) { InCallSettings(context).showLabels }
    val bySwipe = remember(context) { InCallSettings(context).swipeToAct }
    SecaTheme(identity = SecaAppIdentity.Phone, palette = palette, black = black) {
        CompositionLocalProvider(LocalCallLabels provides labels, LocalSwipeToAct provides bySwipe) {
            Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                if (shown != null) CallScreen(shown, calls, audio, black = black)
            }
        }
    }
}

@Composable
private fun CallScreen(view: CallView, calls: List<CallView>, audio: AudioView, black: Boolean) {
    val numbers = CallSession.numbers
    val context = LocalContext.current
    val title = view.title(context, numbers)
    val (tint, _) = secaToneColors(view.caller?.tone ?: 0)
    var keypad by remember { mutableStateOf(false) }
    var dialling by remember { mutableStateOf(false) }
    var replies by remember { mutableStateOf(false) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            // A wash of the profile colour, so the category is felt before it is read. On a black
            // theme it is barely there: the point of that theme is a screen that stays unlit.
            .background(
                Brush.verticalGradient(
                    listOf(tint.copy(alpha = if (black) 0.14f else 0.5f), MaterialTheme.colorScheme.surface),
                ),
            ),
    ) {
        // A call screen that does not fit is a call nobody can hang up. It happens on a
        // four-inch phone, where the keypad's lower rows were off the bottom edge (#117), and
        // on any phone held sideways, where the buttons went the same way (#107). Below the
        // height a tall screen has, the face shrinks and the whole thing scrolls, so every
        // button is reachable whatever the shape of the screen.
        val tight = maxHeight < TALL_ENOUGH
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .then(if (tight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            Badges(view)
            // The avatar makes room for the keypad, so the caller and the timer stay in view.
            val avatarSize by animateDpAsState(if (keypad || tight) 72.dp else 148.dp, label = "avatar")
            SecaAvatar(
                initials = initialsOf(title),
                photoUri = null,
                size = avatarSize,
                tone = view.caller?.tone ?: 0,
                seed = title,
                expressive = true,
                avatarShape = view.caller?.shape ?: SecaAvatarShape.Playful,
                photo = rememberContactThumbnail(view.caller?.photoUri),
                modifier = Modifier.padding(top = 24.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 20.dp),
            )
            view.subtitle(numbers, LocalResources.current)?.let { ProfileLine(view, it) }
            StatusLine(view)
            OtherCall(view, calls)
            // Pushes the buttons to the bottom of the screen. Not while the column scrolls:
            // a part that takes what is left of a height that has no end takes all of it.
            if (tight) Spacer(Modifier.height(16.dp)) else Box(Modifier.weight(1f))
            when {
                view.accountsToChoose.isNotEmpty() -> AccountChooser(view)
                view.state == Call.STATE_RINGING || view.state == Call.STATE_SIMULATED_RINGING ->
                    IncomingControls(view, onReplies = { replies = true })
                view.state == Call.STATE_DISCONNECTED -> Box(Modifier.height(24.dp))
                keypad -> KeypadPanel(view, onClose = { keypad = false })
                dialling -> DialPanel(
                    onClose = { dialling = false },
                    onCall = { number ->
                        dialling = false
                        placeSecondCall(context, number)
                    },
                )
                else -> ActiveControls(
                    view = view,
                    calls = calls,
                    audio = audio,
                    onKeypad = { keypad = true },
                    onAddCall = { dialling = true },
                )
            }
        }
    }
    if (replies) {
        QuickReplyDialog(
            onDismiss = { replies = false },
            onSend = {
                CallSession.decline(view.call, it)
                replies = false
            },
        )
    }
}

/** Under this, the call screen stops standing to attention and starts scrolling. */
private val TALL_ENOUGH = 620.dp

@Composable
private fun Badges(view: CallView) {
    val wifiLabel = stringResource(R.string.wifi_call)
    val badges = buildList<Pair<ImageVector?, String>> {
        if (view.wifi) add(SecaIcons.Wifi to wifiLabel)
        if (view.hd) add(null to "HD")
        view.accountLabel?.let { add(null to it) }
    }
    if (badges.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        badges.forEach { (icon, label) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                icon?.let {
                    Icon(
                        it,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = if (icon != null) 6.dp else 0.dp),
                )
            }
        }
    }
}

/** The caller's profile: the category asked for when someone calls. */
@Composable
private fun ProfileLine(view: CallView, subtitle: String) {
    val caller = view.caller
    if (caller != null && caller.profile.id != Profile.Principal.id) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(top = 12.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        ) {
            SecaProfileBadge(caller.profile.label(), tone = caller.tone, size = 28.dp)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    } else {
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun StatusLine(view: CallView) {
    val context = LocalContext.current
    val running = view.state != Call.STATE_DISCONNECTED && view.state != Call.STATE_DISCONNECTING
    val text = if (view.connectTime > 0 && running) {
        val seconds by produceState(0L, view.connectTime) {
            while (true) {
                value = (System.currentTimeMillis() - view.connectTime) / 1000
                delay(1000)
            }
        }
        elapsed(seconds.coerceAtLeast(0))
    } else if (view.connectTime > 0) {
        // The screen stays up for a moment after a call ends, and "Call ended" on its own
        // throws away the one thing somebody looks for then: how long it lasted (#122). The
        // clock stops at the moment the call did rather than carrying on counting.
        val lasted = remember(view.connectTime) {
            ((System.currentTimeMillis() - view.connectTime) / 1000).coerceAtLeast(0)
        }
        "${view.status(context)} · ${elapsed(lasted)}"
    } else {
        view.status(context)
    }
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun OtherCall(view: CallView, calls: List<CallView>) {
    val other = calls.firstOrNull { it.call !== view.call && !it.isConferencePart } ?: return
    val context = LocalContext.current
    Text(
        text = stringResource(R.string.other_call, other.title(context, CallSession.numbers), other.status(context)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun IncomingControls(view: CallView, onReplies: () -> Unit) {
    val (green, onGreen) = secaCallColors()
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = onReplies) {
            Icon(SecaIcons.Messages, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.reply_with_message), modifier = Modifier.padding(start = 8.dp))
        }
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 24.dp),
        ) {
            RoundAction(
                icon = SecaIcons.CallEnd,
                label = stringResource(R.string.decline),
                container = MaterialTheme.colorScheme.error,
                content = MaterialTheme.colorScheme.onError,
            ) { CallSession.decline(view.call) }
            RoundAction(icon = SecaIcons.Phone, label = stringResource(R.string.answer), container = green, content = onGreen) {
                CallSession.answer(view.call)
            }
        }
    }
}

@Composable
private fun ActiveControls(
    view: CallView,
    calls: List<CallView>,
    audio: AudioView,
    onKeypad: () -> Unit,
    onAddCall: () -> Unit,
) {
    val another = calls.any { it.call !== view.call && !it.isConferencePart }
    val canMerge = view.canMerge || view.call.conferenceableCalls.isNotEmpty()
    // Offered only while there is room for a second call and the line can be held: a
    // button that dialled into a call the network would drop is worse than no button.
    val canAdd = !another && view.canHold && view.state == Call.STATE_ACTIVE
    Column(modifier = Modifier.fillMaxWidth()) {
        CallControlGrid(
            audio = audio,
            holding = view.state == Call.STATE_HOLDING,
            canHold = view.canHold,
            canAdd = canAdd,
            another = another,
            canMerge = canMerge,
            onMute = { CallSession.setMuted(!audio.muted) },
            onKeypad = onKeypad,
            onHold = { CallSession.toggleHold(view) },
            onAddCall = onAddCall,
            onSwap = { CallSession.swap() },
            onMerge = { CallSession.merge(view) },
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 16.dp),
        ) {
            HangUpButton(view)
        }
    }
}

/**
 * The buttons under a call in progress.
 *
 * Takes plain flags rather than the call itself, so the part that is only layout can be drawn
 * without Android's telephony behind it, and looked at in every language the apps ship.
 */
@Composable
internal fun CallControlGrid(
    audio: AudioView,
    holding: Boolean,
    canHold: Boolean,
    canAdd: Boolean,
    another: Boolean,
    canMerge: Boolean,
    onMute: () -> Unit,
    onKeypad: () -> Unit,
    onHold: () -> Unit,
    onAddCall: () -> Unit,
    onSwap: () -> Unit,
    onMerge: () -> Unit,
) {
    // A grid of three, not rows that share out whatever width is left. The controls come and go
    // with the call - Add appears alone, Swap and Merge arrive together - so rows of two, three
    // and four followed each other and nothing stood in a column. Three fixed columns, filled
    // from the left and padded with empty cells, keep every button under the one above it.
    val cells = buildList<@Composable () -> Unit> {
        add { CallControl(SecaIcons.MicOff, stringResource(R.string.mute), checked = audio.muted, onClick = onMute) }
        add { CallControl(SecaIcons.Dialpad, stringResource(R.string.keypad), checked = false, onClick = onKeypad) }
        add { AudioControl(audio) }
        add {
            CallControl(
                icon = SecaIcons.Pause,
                label = stringResource(R.string.hold),
                checked = holding,
                enabled = canHold,
                onClick = onHold,
            )
        }
        // "Add call" is the heading of the keypad it opens; under an icon it is one word, or
        // French, Polish and German run past the end of the button.
        if (canAdd) add { CallControl(SecaIcons.PersonAdd, stringResource(R.string.add), checked = false, onClick = onAddCall) }
        if (another) add { CallControl(SecaIcons.SwapCalls, stringResource(R.string.swap), checked = false, onClick = onSwap) }
        if (canMerge) add { CallControl(SecaIcons.CallMerge, stringResource(R.string.merge), checked = false, onClick = onMerge) }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        cells.chunked(COLUMNS).forEachIndexed { row, group ->
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (row == 0) 0.dp else 20.dp),
            ) {
                group.forEach { cell ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) { cell() }
                }
                repeat(COLUMNS - group.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

/** Three across. Four is narrower than a thumb at this size, and two leaves a hole. */
private const val COLUMNS = 3

@Composable
private fun HangUpButton(view: CallView) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .actOnSwipeUp(stringResource(R.string.hang_up), LocalSwipeToAct.current) { CallSession.hangUp(view.call) }
            .width(120.dp)
            .height(68.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.error),
    ) {
        Icon(SecaIcons.CallEnd, contentDescription = stringResource(R.string.hang_up), tint = MaterialTheme.colorScheme.onError)
    }
}

/** Speaker, or the list of devices when a headset or a car is also connected. */
@Composable
private fun AudioControl(audio: AudioView) {
    var open by remember { mutableStateOf(false) }
    val kind = audio.route?.kind ?: AudioKind.Earpiece
    // With a headset or a car connected there is more than a speaker to switch: the button names where the sound goes.
    val choices = audio.routes.size > 2
    Box {
        CallControl(
            icon = iconFor(kind),
            label = if (choices) audio.route?.name ?: stringResource(R.string.audio_output) else stringResource(R.string.audio_speaker),
            checked = kind == AudioKind.Speaker || (choices && kind != AudioKind.Earpiece),
        ) {
            if (choices) open = true else toggleSpeaker(audio)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            audio.routes.forEach { route ->
                DropdownMenuItem(
                    text = { Text(route.name) },
                    leadingIcon = { Icon(iconFor(route.kind), contentDescription = null) },
                    trailingIcon = if (route == audio.route) {
                        { Icon(SecaIcons.Check, contentDescription = stringResource(R.string.current_output)) }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        CallSession.route(route)
                    },
                )
            }
        }
    }
}

private fun iconFor(kind: AudioKind): ImageVector = when (kind) {
    AudioKind.Bluetooth -> SecaIcons.Bluetooth
    AudioKind.Headset -> SecaIcons.Headset
    else -> SecaIcons.VolumeUp
}

private fun toggleSpeaker(audio: AudioView) {
    val speaker = audio.routes.firstOrNull { it.kind == AudioKind.Speaker }
    val quiet = audio.routes.firstOrNull { it.kind == AudioKind.Headset }
        ?: audio.routes.firstOrNull { it.kind == AudioKind.Earpiece }
    val target = if (audio.route?.kind == AudioKind.Speaker) quiet else speaker
    target?.let(CallSession::route)
}

@Composable
private fun CallControl(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // A control in use fills with the accent and squares off, as M3 Expressive toggles do.
    val corner by animateDpAsState(if (checked) 20.dp else 36.dp, label = "corner")
    val container by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "container",
    )
    val content = if (checked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(corner))
                .background(if (enabled) container else MaterialTheme.colorScheme.surfaceContainer)
                .clickable(enabled = enabled, onClickLabel = label, role = Role.Switch, onClick = onClick),
        ) {
            Icon(icon, contentDescription = null, tint = if (enabled) content else content.copy(alpha = 0.38f))
        }
        if (LocalCallLabels.current) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                // Two lines and an ellipsis rather than one line cut wherever it ran out: a
                // Bluetooth device names itself and no caption here can be kept short enough
                // to be sure. The captions themselves are one word, so this rarely shows.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
            )
        }
    }
}

@Composable
private fun RoundAction(icon: ImageVector, label: String, container: Color, content: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .actOnSwipeUp(label, LocalSwipeToAct.current, onClick)
                .size(76.dp)
                .clip(CircleShape)
                .background(container),
        ) {
            Icon(icon, contentDescription = null, tint = content)
        }
        if (LocalCallLabels.current) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** Android asks which SIM places the call; without an answer the call would wait forever. */
@Composable
private fun AccountChooser(view: CallView) {
    // Kept for this contact's next calls, unless the owner unticks it.
    var keep by remember { mutableStateOf(true) }
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp),
    ) {
        RememberChoice(
            checked = keep,
            label = stringResource(R.string.always_use_sim, view.caller?.name ?: stringResource(R.string.this_number)),
            onCheckedChange = { keep = it },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        view.accountsToChoose.forEachIndexed { index, account ->
            SecaGroupItem(
                index = index,
                count = view.accountsToChoose.size,
                onClick = { CallSession.chooseAccount(view.call, account, remember = keep) },
            ) {
                SecaSettingRow(
                    icon = SecaIcons.Phone,
                    title = CallSession.accountName(account),
                    subtitle = stringResource(R.string.place_call_with_sim),
                )
            }
        }
        TextButton(
            onClick = { CallSession.hangUp(view.call) },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) { Text(stringResource(R.string.cancel)) }
    }
}

/**
 * The keypad during a call, for voice menus, in place of the buttons: the
 * caller, their profile and the timer stay in view above it. Each key is sent
 * down the line.
 */
@Composable
private fun KeypadPanel(view: CallView, onClose: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
    ) {
        Text(
            text = typed.ifEmpty { " " },
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        InCallKeys.chunked(3).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.padding(bottom = 10.dp),
            ) {
                row.forEach { key ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable(role = Role.Button) {
                                typed += key
                                CallSession.dtmf(view.call, key)
                            },
                    ) {
                        Text(
                            text = key.toString(),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        ) {
            TextButton(onClick = onClose, modifier = Modifier.width(96.dp)) { Text(stringResource(R.string.hide)) }
            HangUpButton(view)
            // Balances the "Hide" button, so the red button stays centred.
            Box(Modifier.width(96.dp))
        }
    }
}

@Composable
private fun QuickReplyDialog(onDismiss: () -> Unit, onSend: (String) -> Unit) {
    val context = LocalContext.current
    SecaDialog(
        onDismiss = onDismiss,
        icon = SecaIcons.Messages,
        title = stringResource(R.string.decline_and_reply),
        confirmLabel = stringResource(R.string.cancel),
        onConfirm = onDismiss,
        content = {
        Column {
                        // Read each time the dialog opens, so a reply edited in the settings is the one
                        // offered on the next call rather than the one the app started with.
                        val replies = remember(context) { InCallSettings(context).replies }
                        replies.forEach { reply ->
                            Text(
                                text = reply,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable { onSend(reply) }
                                    .padding(horizontal = 8.dp, vertical = 12.dp),
                            )
                        }
                    }
        },
    )
}

/** The colours chosen in Seca Contacts, so the call screen matches the rest of the suite. */
@Composable
private fun rememberSuiteColors(): Pair<SecaPaletteSpec?, Boolean> {
    val context = LocalContext.current
    val colors by produceState<Pair<SecaPaletteSpec?, Boolean>>(null to false, context) {
        val shared = SharedProfilesClient(context.contentResolver).load()
        value = secaPaletteOf(shared.palette) to shared.black
    }
    return colors
}

/**
 * The keypad for calling someone else without leaving the call.
 *
 * Asked for in #8, where the other half - Swap and Merge - was already there: a second call had
 * to be started from the dialer, which meant leaving the call screen to do it.
 *
 * It looks like the in-call keypad and does the opposite: nothing is sent down the line, the
 * digits make a number, and the call button places it. Android puts the first call on hold by
 * itself, and Merge appears once both are up.
 */
@Composable
private fun DialPanel(onClose: () -> Unit, onCall: (String) -> Unit) {
    var typed by remember { mutableStateOf("") }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = typed.ifEmpty { stringResource(R.string.add_call) },
            style = MaterialTheme.typography.headlineSmall,
            color = if (typed.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.padding(bottom = 12.dp),
        )
        InCallKeys.chunked(3).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.padding(bottom = 10.dp),
            ) {
                row.forEach { key ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable(role = Role.Button) { typed += key },
                    ) {
                        Text(
                            text = key.toString(),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 16.dp),
        ) {
            TextButton(onClick = onClose, modifier = Modifier.width(96.dp)) { Text(stringResource(R.string.cancel)) }
            val (container, content) = secaCallColors()
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(width = 96.dp, height = 60.dp)
                    .clip(CircleShape)
                    .background(if (typed.isEmpty()) MaterialTheme.colorScheme.surfaceContainerHigh else container)
                    .clickable(
                        enabled = typed.isNotEmpty(),
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.call),
                    ) { onCall(typed) },
            ) {
                Icon(
                    SecaIcons.Phone,
                    contentDescription = stringResource(R.string.call),
                    tint = if (typed.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else content,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .width(96.dp)
                    .clickable(
                        enabled = typed.isNotEmpty(),
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.erase),
                    ) { typed = typed.dropLast(1) },
            ) {
                if (typed.isNotEmpty()) {
                    Icon(SecaIcons.Backspace, contentDescription = stringResource(R.string.erase))
                }
            }
        }
    }
}

/**
 * Places the second call, on the same SIM as the one already up.
 *
 * Asking which SIM here would be wrong twice over: the first call is holding that line, and a
 * second call on the other SIM could not be merged with it.
 */
private fun placeSecondCall(context: Context, number: String) {
    val account = CallSession.calls.value.firstOrNull()?.call?.details?.accountHandle
    placeCall(context, number, account)
}
