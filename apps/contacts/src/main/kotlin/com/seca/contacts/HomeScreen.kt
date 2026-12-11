package com.seca.contacts

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seca.core.design.SecaAppIdentity
import com.seca.core.design.SecaIcons
import com.seca.core.design.component.SecaAvatar
import androidx.activity.compose.BackHandler
import com.seca.core.design.component.SecaChoiceAction
import com.seca.core.design.component.SecaChoiceBar
import com.seca.core.design.component.SecaContactRow
import com.seca.core.design.component.SecaDialog
import com.seca.core.design.component.SecaEmptyState
import com.seca.core.design.component.SecaFastScroller
import com.seca.core.design.component.SecaGroupItem
import com.seca.core.design.component.SecaProfileBadge
import com.seca.core.model.Profile
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import com.seca.core.design.component.SecaSearchField
import com.seca.core.design.component.SecaSectionLabel
import com.seca.core.design.component.SecaSuiteBar
import com.seca.core.design.component.rememberContactThumbnail
import com.seca.core.model.SecaContact
import com.seca.core.model.initialsOf
import java.text.Normalizer
import kotlinx.coroutines.launch
import com.seca.core.design.label
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalContext
import com.seca.core.design.R as DesignR
import com.seca.core.design.component.secaCopy

@Composable
internal fun HomeScreen(
    ui: ContactsUi,
    viewModel: ContactsViewModel,
    listState: LazyListState,
    onOpenSibling: (SecaAppIdentity) -> Unit,
    /** Another app asked for one contact: touching a row answers it rather than opening it. */
    onPick: ((Long) -> Unit)? = null,
) {
    var addingProfile by remember { mutableStateOf(false) }
    // Renaming and deleting a profile without going to the settings for it (#99).
    var renamingProfile by remember { mutableStateOf<Profile?>(null) }
    var deletingProfile by remember { mutableStateOf<Profile?>(null) }
    // Contacts being chosen, for doing one thing to several of them (#88).
    var chosen by remember { mutableStateOf(emptySet<Long>()) }
    var deletingChosen by remember { mutableStateOf(false) }
    val choosing = chosen.isNotEmpty()
    // Leaving the choosing is what Back means while anything is chosen.
    BackHandler(enabled = choosing) { chosen = emptySet() }
    // The button carries its label at the top of the list and shrinks to an icon once scrolled.
    val fabExpanded by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (choosing) {
                ChosenBar(
                    count = chosen.size,
                    onClear = { chosen = emptySet() },
                    onDelete = { deletingChosen = true },
                )
            } else {
                HomeTopBar(
                    ui = ui,
                    onQueryChange = viewModel::setQuery,
                    onOpenSettings = { viewModel.open(Screen.Settings) },
                    onSelectProfile = viewModel::selectProfile,
                    onAddProfile = { addingProfile = true },
                    onRenameProfile = { renamingProfile = it },
                    onDeleteProfile = { deletingProfile = it },
                )
            }
        },
        // Answering another app is one question with one answer: the ways out of it — the other
        // Seca apps, and writing a new contact — would leave that app waiting on nothing.
        bottomBar = {
            if (onPick == null) SecaSuiteBar(current = SecaAppIdentity.Contacts, onSelect = onOpenSibling)
        },
        floatingActionButton = {
            if (onPick == null) {
                ExtendedFloatingActionButton(
                    text = { Text(stringResource(R.string.new_contact)) },
                    icon = {
                        Icon(
                            imageVector = SecaIcons.PersonAdd,
                            contentDescription = if (fabExpanded) null else stringResource(R.string.new_contact),
                        )
                    },
                    onClick = { viewModel.open(Screen.Edit(null)) },
                    expanded = fabExpanded,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            HomeContent(
                ui,
                listState,
                onOpen = { onPick?.invoke(it.id) ?: viewModel.open(Screen.Detail(it.id)) },
                onOpenMyCard = { viewModel.open(Screen.MyCard) },
                onArrangeFavorites = viewModel::setFavoriteOrder,
                chosen = chosen,
                // Answering another app is one question with one answer, so choosing several
                // is not offered there.
                onChoose = if (onPick != null) {
                    null
                } else {
                    { id -> chosen = if (id in chosen) chosen - id else chosen + id }
                },
            )
        }
    }
    renamingProfile?.let { profile ->
        ProfileNameDialog(
            title = stringResource(R.string.rename_profile),
            initial = profile.name,
            confirmLabel = stringResource(R.string.rename),
            onDismiss = { renamingProfile = null },
            onConfirm = {
                viewModel.renameProfile(profile.id, it)
                renamingProfile = null
            },
        )
    }
    deletingProfile?.let { profile ->
        SecaDialog(
            onDismiss = { deletingProfile = null },
            icon = SecaIcons.Delete,
            title = stringResource(R.string.delete_profile_title, profile.name),
            message = stringResource(R.string.delete_profile_text),
            confirmLabel = stringResource(R.string.delete),
            dismissLabel = stringResource(R.string.cancel),
            destructive = true,
            onConfirm = {
                viewModel.deleteProfile(profile.id)
                deletingProfile = null
            },
        )
    }
    if (addingProfile) {
        ProfileNameDialog(
            title = stringResource(R.string.new_profile),
            initial = "",
            confirmLabel = stringResource(R.string.create),
            onDismiss = { addingProfile = false },
            onConfirm = {
                viewModel.addProfile(it)
                addingProfile = false
            },
        )
    }
    if (deletingChosen) {
        SecaDialog(
            onDismiss = { deletingChosen = false },
            icon = SecaIcons.Delete,
            title = stringResource(R.string.delete_contacts_title),
            // The bar above says how many; this says the part the count does not.
            message = stringResource(R.string.delete_contacts_text),
            confirmLabel = stringResource(R.string.delete),
            dismissLabel = stringResource(R.string.cancel),
            destructive = true,
            onConfirm = {
                viewModel.deleteAll(chosen)
                chosen = emptySet()
                deletingChosen = false
            },
        )
    }
}

/** Search on top; under it, one tab per profile and a button to add another. */
@Composable
private fun HomeTopBar(
    ui: ContactsUi,
    onQueryChange: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onAddProfile: () -> Unit,
    /** Holding a profile down offers these, for one the owner made themselves (#99). */
    onRenameProfile: (Profile) -> Unit,
    onDeleteProfile: (Profile) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .padding(top = 8.dp, bottom = 8.dp),
    ) {
        SecaSearchField(
            query = ui.query,
            onQueryChange = onQueryChange,
            placeholder = stringResource(R.string.search_contacts),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            IconButton(onClick = onOpenSettings) {
                Icon(SecaIcons.Settings, contentDescription = stringResource(R.string.settings))
            }
        }
        // Nothing at all until there is a profile to show. "All" and "Main" were the same
        // list with the same number beside it, and somebody wrote in having looked at two
        // tabs both reading 404 to ask what the second was for; a row that only offers to
        // make a profile is a row most people scroll past forever (#110). Profiles are made
        // in the settings, and the row appears the moment the first one exists.
        val tabs = ui.profiles.takeIf { it.size > 1 }.orEmpty()
        if (tabs.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                item(key = "all-profiles") {
                    ProfileTab(
                        name = stringResource(R.string.all),
                        tone = null,
                        count = ui.contacts.size,
                        selected = ui.showingAll || tabs.isEmpty(),
                        onClick = { onSelectProfile(ProfileStore.ALL) },
                    )
                }
                itemsIndexed(tabs, key = { _, profile -> profile.id }) { index, profile ->
                    ProfileTab(
                        name = profile.label(),
                        tone = index,
                        count = ui.counts[profile.id] ?: 0,
                        selected = profile.id == ui.currentProfileId,
                        onClick = { onSelectProfile(profile.id) },
                        // Everybody has the first profile and nobody made it, so there is nothing
                        // to rename it to and nowhere for its contacts to fall back to.
                        onRename = { onRenameProfile(profile) }.takeIf { profile.id != ProfileStore.Principal.id },
                        onDelete = { onDeleteProfile(profile) }.takeIf { profile.id != ProfileStore.Principal.id },
                    )
                }
                item(key = "add-profile") { AddProfileTab(onClick = onAddProfile) }
            }
        }
    }
}

@Composable
private fun ProfileTab(
    name: String,
    tone: Int?,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val renameLabel = stringResource(R.string.rename)
    // Selecting a profile morphs its pill toward a rounded square, as M3 Expressive toggles do.
    val corner by animateDpAsState(if (selected) 14.dp else 24.dp, label = "corner")
    val container by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "container",
    )
    val content = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .height(48.dp)
                .clip(RoundedCornerShape(corner))
                .background(container)
                // Both gestures in one modifier: a tap handler put on top of a selectable
                // takes the press and the hold never arrives (#53, #96).
                .combinedClickable(
                    onClick = onClick,
                    onLongClickLabel = if (onRename != null) renameLabel else null,
                    onLongClick = if (onRename != null || onDelete != null) ({ menu = true }) else null,
                )
                .semantics { this.selected = selected; role = Role.Tab }
                .padding(start = if (tone != null) 8.dp else 16.dp, end = 16.dp),
        ) {
            if (tone != null) SecaProfileBadge(name = name, tone = tone, size = 32.dp)
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                color = content,
                modifier = Modifier.padding(start = if (tone != null) 10.dp else 0.dp),
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = content.copy(alpha = 0.7f),
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            onRename?.let { rename ->
                DropdownMenuItem(
                    text = { Text(renameLabel) },
                    leadingIcon = { Icon(SecaIcons.Edit, contentDescription = null) },
                    onClick = {
                        menu = false
                        rename()
                    },
                )
            }
            onDelete?.let { delete ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.delete)) },
                    leadingIcon = { Icon(SecaIcons.Delete, contentDescription = null) },
                    onClick = {
                        menu = false
                        delete()
                    },
                )
            }
        }
    }
}

@Composable
private fun AddProfileTab(onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(48.dp)
            .clip(CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        Icon(
            SecaIcons.Add,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = stringResource(R.string.new_profile),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

/** The bar that replaces the search while contacts are being chosen (#88). */
@Composable
private fun ChosenBar(count: Int, onClear: () -> Unit, onDelete: () -> Unit) {
    SecaChoiceBar(
        count = count,
        onClear = onClear,
        actions = listOf(
            SecaChoiceAction(
                icon = SecaIcons.Delete,
                label = stringResource(R.string.delete),
                onClick = onDelete,
            ),
        ),
    )
}

@Composable
private fun HomeContent(
    ui: ContactsUi,
    listState: LazyListState,
    chosen: Set<Long>,
    onChoose: ((Long) -> Unit)?,
    onOpen: (SecaContact) -> Unit,
    onOpenMyCard: () -> Unit,
    onArrangeFavorites: (List<String>) -> Unit,
) {
    if (!ui.loaded) return
    val searching = ui.query.isNotBlank()
    val shown = remember(ui) {
        if (searching) {
            ui.contacts.filter { matchesQuery(it, ui.query, ui.numbers) }
        } else if (ui.showingAll) {
            ui.contacts
        } else {
            ui.contacts.filter { ui.profileOf(it).id == ui.currentProfileId }
        }
    }
    if (searching && shown.isEmpty()) {
        EmptyHome(ui, searching = true)
        return
    }
    var arranging by remember { mutableStateOf(false) }
    // Arranged by hand where somebody has arranged them, and alphabetical where they have not.
    // A newly starred contact is not in the arrangement yet, so it follows the ones that are.
    val favorites = remember(shown, searching, ui.favoriteOrder) {
        if (searching) {
            emptyList()
        } else {
            val starred = shown.filter { it.isFavorite }
            val places = ui.favoriteOrder.withIndex().associate { (place, key) -> key to place }
            starred.sortedBy { places[it.lookupKey] ?: (places.size + starred.indexOf(it)) }
        }
    }
    // The provider already sorts by name, so grouping keeps the letters in order.
    val sections = remember(shown, searching) {
        // Indexed by the name it is listed under, not by the one on screen: with the list
        // ordered by surname those are different words, and the letters down the side were
        // being taken from the wrong one (#120).
        if (searching) emptyMap() else shown.groupBy { sectionLetterOf(it.sortKey.ifBlank { it.displayName }) }
    }
    // Where each letter's title sits in the list: after "My card" and the favourites.
    val letterIndex = remember(sections, favorites) {
        var index = 1 + if (favorites.isNotEmpty()) 2 else 0
        sections.mapValues { (_, group) -> index.also { index += 1 + group.size } }
    }
    val showScroller = sections.size >= MIN_SECTIONS_FOR_SCROLLER
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // Room at the bottom so the last contact clears the floating button, and on
            // the right for the letter strip when there is one.
            contentPadding = PaddingValues(end = if (showScroller) SCROLLER_WIDTH else 0.dp, bottom = 112.dp),
        ) {
            if (!searching) {
                if (ui.showMyCard) item(key = "my-card", contentType = "my-card") { MyCardRow(ui, onOpenMyCard) }
                if (shown.isEmpty()) {
                    item(key = "empty", contentType = "empty") {
                        EmptyHome(ui, searching = false, modifier = Modifier.fillParentMaxHeight(0.6f))
                    }
                }
            }
            if (searching) {
                // Search looks through every profile; results are grouped by profile.
                shown.groupBy { ui.profileOf(it) }.forEach { (profile, group) ->
                    item(key = "profile-${profile.id}", contentType = "label") { SecaSectionLabel(profile.label()) }
                    contactGroup(group, keyPrefix = "result", ui = ui, onOpen = onOpen, chosen = chosen, onChoose = onChoose)
                }
            } else {
                if (favorites.isNotEmpty()) {
                    item(key = "favorites-label", contentType = "label") {
                        FavoritesLabel(
                            // Nothing to arrange with one favourite, so nothing is offered.
                            onArrange = { arranging = true }.takeIf { favorites.size > 1 },
                        )
                    }
                    item(key = "favorites", contentType = "favorites") {
                        FavoritesRow(favorites, ui, onOpen, beside = if (showScroller) SCROLLER_WIDTH else 0.dp)
                    }
                }
                sections.forEach { (letter, group) ->
                    item(key = "letter-$letter", contentType = "label") { SecaSectionLabel(letter) }
                    contactGroup(group, keyPrefix = "contact", ui = ui, onOpen = onOpen, chosen = chosen, onChoose = onChoose)
                }
                if (shown.isNotEmpty()) {
                    item(key = "count") {
                        Text(
                            text = pluralStringResource(R.plurals.contacts_count, shown.size, shown.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 24.dp),
                        )
                    }
                }
            }
        }
        if (showScroller) {
            SecaFastScroller(
                letters = sections.keys.toList(),
                onSelect = { letter -> letterIndex[letter]?.let { scope.launch { listState.scrollToItem(it) } } },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(top = 16.dp, bottom = 112.dp, end = 2.dp),
            )
        }
    }

    if (arranging) {
        ArrangeFavoritesDialog(
            favorites = favorites,
            ui = ui,
            onDismiss = { arranging = false },
            onKeep = { order ->
                onArrangeFavorites(order)
                arranging = false
            },
        )
    }
}

/** A rounded group of contacts; each avatar takes its profile's colour. */
private fun LazyListScope.contactGroup(
    group: List<SecaContact>,
    keyPrefix: String,
    chosen: Set<Long>,
    onChoose: ((Long) -> Unit)?,
    ui: ContactsUi,
    onOpen: (SecaContact) -> Unit,
) {
    // A shared content type lets the list reuse rows it scrolled past instead of building new ones.
    itemsIndexed(
        group,
        key = { _, contact -> "$keyPrefix-${contact.id}" },
        contentType = { _, _ -> "contact" },
    ) { index, contact ->
        SecaGroupItem(index = index, count = group.size) {
            val context = LocalContext.current
            val copyLabel = stringResource(DesignR.string.design_copy)
            val chooseLabel = stringResource(R.string.choose_contacts)
            val numberLabel = stringResource(R.string.number)
            val number = contact.phoneNumbers.firstOrNull()?.raw
            val choosing = chosen.isNotEmpty()
            SecaContactRow(
                contact = contact,
                // While rows are being chosen, touching one chooses it too: nobody expects a
                // list half in one mode and half in another.
                onClick = { if (choosing && onChoose != null) onChoose(contact.id) else onOpen(contact) },
                supportingText = number?.takeUnless { ui.hideNumbers }?.let(ui.numbers::display),
                tone = ui.toneOf(contact),
                photo = rememberContactThumbnail(contact.photoUri),
                // Holding a row down starts choosing several (#88). It used to copy the
                // number, which was the only way to get it anywhere else (#24); that moved to
                // the contact's own page, where every other thing you can do to a number is.
                onLongClick = onChoose?.let { choose -> { choose(contact.id) } }
                    ?: number?.let { { secaCopy(context, numberLabel, it) } },
                longClickLabel = if (onChoose != null) chooseLabel else copyLabel,
                chosen = contact.id in chosen,
            )
        }
    }
}

/** Favourites as a row of large avatars, the way a dialer shows speed dials. */
@Composable
private fun FavoritesRow(
    favorites: List<SecaContact>,
    ui: ContactsUi,
    onOpen: (SecaContact) -> Unit,
    /** The strip of letters down the side, which the rest of the list stands clear of. */
    beside: Dp,
) {
    // The row takes back the width the letters reserved, and gives it away again as padding
    // inside itself. Nothing lands under the letters, and a favourite that does not fit is cut
    // off by the edge of the screen instead of ending a clean twenty points early — which is
    // the difference between a row that looks scrollable and one that looks finished.
    val extra = with(LocalDensity.current) { beside.roundToPx() }
    LazyRow(
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp + beside),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + extra))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
    ) {
        items(favorites, key = { it.id }) { contact ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(88.dp)
                    .clip(MaterialTheme.shapes.large)
                    .clickable { onOpen(contact) }
                    .padding(vertical = 8.dp),
            ) {
                SecaAvatar(
                    initials = contact.initials,
                    photoUri = contact.photoUri,
                    size = 64.dp,
                    tone = ui.toneOf(contact),
                    seed = contact.displayName,
                    expressive = true,
                    avatarShape = ui.shapeOf(contact),
                    photo = rememberContactThumbnail(contact.photoUri),
                )
                Text(
                    // The whole name, over two lines. Keeping only what came before the first
                    // space was meant to be the forename, and a name is not built that way:
                    // it turned "Abbé Christophe Decerf" into "Abbé" and a two-word surname
                    // into half of itself. Two lines are always reserved, so a name that wraps
                    // does not stand taller than its neighbours.
                    text = contact.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                )
            }
        }
    }
}

/** How much room the strip of letters down the side needs. */
private val SCROLLER_WIDTH = 20.dp

@Composable
private fun EmptyHome(ui: ContactsUi, searching: Boolean, modifier: Modifier = Modifier) {
    when {
        searching -> SecaEmptyState(
            icon = SecaIcons.Search,
            title = stringResource(R.string.no_results),
            description = stringResource(R.string.no_results_hint, ui.query.trim()),
            modifier = modifier,
        )
        ui.currentProfileId == ProfileStore.Principal.id -> SecaEmptyState(
            icon = SecaIcons.Contacts,
            title = stringResource(R.string.no_contacts),
            description = stringResource(R.string.no_contacts_hint),
            modifier = modifier,
        )
        else -> SecaEmptyState(
            icon = SecaIcons.Label,
            title = stringResource(R.string.profile_empty, ui.currentProfile.label()),
            description = stringResource(R.string.profile_empty_hint),
            modifier = modifier,
        )
    }
}

/** "My card": the owner's own card, first in the list. */
@Composable
private fun MyCardRow(ui: ContactsUi, onClick: () -> Unit) {
    val mine = ui.myNumbers
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(16.dp),
    ) {
        SecaAvatar(
            initials = initialsOf(ui.myCard.name),
            photoUri = null,
            size = 64.dp,
            seed = MY_CARD_SEED,
            expressive = true,
            // The owner's own card is not a contact and has no shape of its own: it takes the
            // one everybody else has, so the top of the list matches the rest of it.
            avatarShape = ui.shapeOf(""),
            photo = ui.myPhoto,
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 16.dp),
        ) {
            Text(
                text = ui.myCard.name.ifBlank { stringResource(R.string.my_card) },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val below = when {
                mine.isEmpty() -> stringResource(R.string.my_card_hint)
                ui.hideNumbers -> null
                else -> mine.joinToString(" · ", transform = ui.numbers::display)
            }
            if (below != null) {
                Text(
                    text = below,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Below this many letters the list is short enough to scroll by hand. */
private const val MIN_SECTIONS_FOR_SCROLLER = 4

/** "Élodie" files under E, not under a separate É; anything without a letter under #. */
private fun sectionLetterOf(name: String): String {
    val letter = name.firstOrNull { it.isLetter() } ?: return "#"
    return Normalizer.normalize(letter.toString(), Normalizer.Form.NFD).first().uppercaseChar().toString()
}
