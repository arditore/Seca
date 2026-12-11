package com.seca.contacts

import android.app.Application
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.seca.core.contacts.NameOrder
import com.seca.core.contacts.ContactDetail
import com.seca.core.contacts.ContactField
import com.seca.core.contacts.ContactInput
import com.seca.core.contacts.squareJpeg
import com.seca.core.contacts.Place
import com.seca.core.contacts.ContactWriteException
import com.seca.core.contacts.ContactLabel
import com.seca.core.contacts.ContactsRepository
import com.seca.core.contacts.PhoneNumbers
import com.seca.core.contacts.SharedProfilesClient
import com.seca.core.contacts.SimEntry
import com.seca.core.contacts.VCard
import com.seca.core.contacts.VCardContact
import com.seca.core.design.SecaAvatarShape
import com.seca.core.design.SecaPalette
import com.seca.core.design.component.forgetContactPhoto
import com.seca.core.model.backup.BackupCipher
import org.json.JSONObject
import com.seca.core.model.Calendars
import com.seca.core.model.Profile
import com.seca.core.model.SecaCalendar
import com.seca.core.model.SecaContact
import com.seca.core.suite.SuiteBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.seca.core.design.SecaPaletteSpec
import com.seca.core.design.secaPaletteOf
import com.seca.core.design.stored

/** The app's screens; the last entry of the back stack is the one shown. */
sealed interface Screen {
    data object Home : Screen
    data class Detail(val id: Long) : Screen

    /** [id] is null when creating a contact; [prefillPhone] comes from another app's "add". */
    data class Edit(val id: Long?, val prefillPhone: String? = null, val prefillName: String? = null) : Screen
    data object Settings : Screen
    data object MyCard : Screen
}

/**
 * How many colours there are to go round when each person takes one of their own.
 *
 * The scheme keeps its hues far enough apart to be told apart, which yields about this many.
 * Past it they repeat: thirty contacts show each colour four or five times.
 */
private const val TONES = 7

data class ContactsUi(
    /** Reads numbers with the SIM's country. */
    val numbers: PhoneNumbers,
    val loaded: Boolean = false,
    /** The accounts holding a contact on this phone, each with how many (#74). */
    val accounts: Map<Place, Int> = emptyMap(),
    /** The ones the owner has turned off, whose rows are not drawn. */
    val hiddenAccounts: Set<Place> = emptySet(),
    /** Which half of a name the list is ordered by. */
    val nameOrder: NameOrder = NameOrder.GivenName,
    val contacts: List<SecaContact> = emptyList(),
    val profiles: List<Profile> = listOf(ProfileStore.Principal),
    val currentProfileId: String = ProfileStore.Principal.id,
    val assignments: Map<String, String> = emptyMap(),
    /** Who belongs where because of the address book they are in, rather than by hand (#44). */
    val derived: Map<String, String> = emptyMap(),
    /** Which profile stands for which address book, where one does (#44). */
    val backing: Map<String, Place> = emptyMap(),
    val query: String = "",
    /** Null, the default, follows the wallpaper colours (Material You). */
    val palette: SecaPaletteSpec? = null,
    /** Whether the dark theme goes down to black, for OLED screens. */
    val black: Boolean = false,
    /** The calendar dates are written in, shared with the other two apps (#83). */
    val calendar: SecaCalendar = SecaCalendar.Phone,
    /** Whether the owner's own card sits at the top of the list. */
    val showMyCard: Boolean = true,
    /** Whether the list shows names alone, without a number under each (#126). */
    val hideNumbers: Boolean = false,
    val myCard: MyCard = MyCard(),
    val myPhoto: ImageBitmap? = null,
    /** The phone's SIM lines, read only once the owner allowed it. */
    val simLines: List<SimLine> = emptyList(),
    /** The order the favourites were arranged in, as lookup keys; empty means alphabetical. */
    val favoriteOrder: List<String> = emptyList(),
    /** The shape every face is cut to, or null for a different one per person (#25). */
    val avatarShape: SecaAvatarShape? = null,
    /** Whether each person gets a colour of their own rather than their profile's (#52). */
    val colourPerPerson: Boolean = false,
    /** A shape chosen for one contact, by lookup key, which outranks the one above. */
    val shapes: Map<String, SecaAvatarShape> = emptyMap(),
) {
    /**
     * The shape one contact's face is cut to: their own where they have one, else everyone's.
     *
     * An empty [lookupKey] — the owner's own card, a contact being made — has nobody's choice
     * of its own and takes everyone's.
     */
    fun shapeOf(lookupKey: String): SecaAvatarShape =
        shapes[lookupKey] ?: avatarShape ?: SecaAvatarShape.Playful

    fun shapeOf(contact: SecaContact): SecaAvatarShape = shapeOf(contact.lookupKey)

    /** The owner's numbers: those the SIMs carry, then those typed in, each once. */
    val myNumbers: List<String>
        get() = (simLines.mapNotNull { it.number } + myCard.numbers).distinctBy { numbers.key(it) }

    val currentProfile: Profile
        get() = profiles.firstOrNull { it.id == currentProfileId } ?: ProfileStore.Principal

    /** Whether the list is showing every contact rather than one profile. */
    val showingAll: Boolean get() = currentProfileId == ProfileStore.ALL

    /** How many contacts each profile holds, by profile id. */
    val counts: Map<String, Int> by lazy { contacts.groupingBy { profileOf(it).id }.eachCount() }

    /** A contact never placed anywhere, or whose profile was deleted, is in Principal. */
    fun profileForKey(lookupKey: String): Profile =
        // Filed by hand first, then by the book they are synced from: somebody who moved one
        // contact out of its book's profile meant it (#44).
        profiles.firstOrNull { it.id == (assignments[lookupKey] ?: derived[lookupKey]) }
            ?: ProfileStore.Principal

    fun profileOf(contact: SecaContact): Profile = profileForKey(contact.lookupKey)

    /** A profile's position in the list, which picks its badge colour. */
    fun toneOf(profile: Profile): Int = profiles.indexOfFirst { it.id == profile.id }.coerceAtLeast(0)

    /**
     * The colour one contact's face takes: their profile's, or one of their own (#52).
     *
     * Taken from the lookup key rather than rolled, so a person keeps their colour, and from
     * the key rather than the name so it survives the address book re-aggregating them.
     */
    fun toneFor(lookupKey: String, profile: Profile): Int =
        if (colourPerPerson) Math.floorMod(lookupKey.hashCode(), TONES) else toneOf(profile)

    fun toneOf(contact: SecaContact): Int = toneFor(contact.lookupKey, profileOf(contact))
}

class ContactsViewModel(application: Application) : AndroidViewModel(application) {

    private val numbers = PhoneNumbers(PhoneNumbers.detectRegion(application))
    private val repository = ContactsRepository(application.contentResolver, numbers)
    private val store = ProfileStore(application)
    private val myCards = MyCardStore(application)
    private val resolver = application.contentResolver
    // Read here rather than waited for: these live in this app's own preferences, so the first
    // frame can already be the right colour instead of flashing Material dark on the way.
    private val _ui = MutableStateFlow(
        ContactsUi(
            numbers = numbers,
            palette = store.palette(),
            black = store.black(),
            calendar = SecaCalendar.named(store.calendar()),
        ),
    )
    val ui: StateFlow<ContactsUi> = _ui.asStateFlow()

    /** Kept here rather than in the composition, so it survives rotation. */
    val backStack = mutableStateListOf<Screen>(Screen.Home)

    private var watching: Job? = null

    init {
        // The dates drawn in the very first frame are already in the owner's own calendar.
        Calendars.remember(application, SecaCalendar.named(store.calendar()))
        refreshPreferences()
        loadMyCard()
        refreshSimLines()
        // Seca Phone can change the suite's palette too: follow it.
        viewModelScope.launch {
            SharedProfilesClient(application.contentResolver).changes().conflate().collect { refreshPreferences() }
        }
    }

    /** Loads once access is granted, then follows every change to the provider. */
    fun start() {
        if (watching != null) return
        watching = viewModelScope.launch {
            load()
            repository.changes().conflate().collect { load() }
        }
    }

    fun open(screen: Screen) {
        backStack.add(screen)
    }

    fun back() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    /** Opens straight on [screen] for another app's request, so going back returns to that app. */
    fun startWith(screen: Screen) {
        backStack.clear()
        backStack.add(screen)
    }

    /** Opens the card of the contact behind a contacts link from another app. */
    fun openExternal(uri: Uri) {
        viewModelScope.launch {
            repository.contactIdFor(uri)?.let { startWith(Screen.Detail(it)) }
        }
    }

    fun setQuery(query: String) = _ui.update { it.copy(query = query) }

    fun selectProfile(id: String) {
        store.setCurrentProfile(id)
        refreshPreferences()
    }

    /** Reads every label into the app, so a profile can be made from one. */
    suspend fun labels(): List<ContactLabel> = repository.labels()

    /**
     * Makes a profile out of a label, with the people in it (#65).
     *
     * A copy taken once, not a link kept: the profile is Seca's own from then on, and the
     * label is left exactly as it was. Nothing is written to the account.
     */
    fun profileFromLabel(label: ContactLabel) {
        viewModelScope.launch {
            val members = repository.membersOf(label.id)
            val profile = store.addProfile(label.title)
            members.forEach { store.assign(it, profile.id) }
            refreshPreferences()
            load()
        }
    }

    fun addProfile(name: String) {
        val profile = store.addProfile(name)
        store.setCurrentProfile(profile.id)
        refreshPreferences()
    }

    fun renameProfile(id: String, name: String) {
        store.renameProfile(id, name)
        refreshPreferences()
    }

    fun deleteProfile(id: String) {
        store.deleteProfile(id)
        refreshPreferences()
    }

    fun assignProfile(lookupKey: String, profileId: String) {
        store.assign(lookupKey, profileId)
        refreshPreferences()
    }

    /** Null goes back to the wallpaper colours. */
    fun setPalette(palette: SecaPaletteSpec?) {
        store.setPalette(palette)
        refreshPreferences()
    }

    /** Gives every person a colour of their own, or puts them back on their profile's (#52). */
    fun setColourPerPerson(on: Boolean) {
        store.setColourPerPerson(on)
        refreshPreferences()
    }

    /** Cuts every face in all three apps to one shape, or back to one per person (#25). */
    fun setAvatarShape(shape: SecaAvatarShape?) {
        store.setAvatarShape(shape)
        refreshPreferences()
    }

    /** Cuts one contact's face to a shape of its own, or back to everybody's. */
    fun setShapeFor(lookupKey: String, shape: SecaAvatarShape?) {
        store.setShapeFor(lookupKey, shape)
        refreshPreferences()
    }

    /** Remembers the order the favourites were arranged in (#26). */
    fun setFavoriteOrder(lookupKeys: List<String>) {
        store.setFavoriteOrder(lookupKeys)
        refreshPreferences()
    }

    /** Takes the dark theme down to black, in all three apps. */
    fun setBlack(black: Boolean) {
        store.setBlack(black)
        refreshPreferences()
    }

    /**
     * Makes a profile that stands for an address book, or stops one standing for it (#44).
     *
     * Its members are then the book's, worked out afresh each time the list is read, so a
     * contact added on another device is already in its profile here. Nothing is written to
     * the book.
     */
    fun addProfileFor(place: Place) {
        val name = place.name?.takeIf { it.isNotBlank() } ?: text(R.string.on_this_phone)
        val profile = store.addProfile(name)
        store.setBacking(profile.id, place)
        refreshPreferences()
        viewModelScope.launch { load() }
    }

    /** Writes every date in all three apps in this calendar (#83). */
    fun setCalendar(calendar: SecaCalendar) {
        store.setCalendar(calendar.takeIf { it != SecaCalendar.Phone }?.name)
        Calendars.remember(getApplication(), calendar)
        refreshPreferences()
    }

    /** Shows or hides the owner's own card at the top of the list. */
    fun setShowMyCard(show: Boolean) {
        store.setShowMyCard(show)
        refreshPreferences()
    }

    /** Keeps the numbers off the list, so only names show (#126). */
    fun setHideNumbers(hide: Boolean) {
        store.setHideNumbers(hide)
        refreshPreferences()
    }

    /** Writes every contact to the chosen .vcf file, each with the profile it is filed in. */
    fun exportContacts(uri: Uri) {
        viewModelScope.launch {
            val state = _ui.value
            val cards = repository.exportEntries().map { (key, card) ->
                val profile = state.profileForKey(key)
                if (profile.id == ProfileStore.Principal.id) card else card.copy(profile = profile.name)
            }
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    resolver.openOutputStream(uri, "wt")?.use { it.write(VCard.write(cards).toByteArray(Charsets.UTF_8)) } != null
                }.getOrDefault(false)
            }
            toast(if (written) quantity(R.plurals.contacts_exported, cards.size) else text(R.string.export_failed))
        }
    }

    /**
     * A card another app handed over, waiting on the right to write it.
     *
     * Held rather than written at once: adding somebody to the address book asks for a
     * permission, and a permission is asked for by the screen, not by the activity that was
     * handed the file.
     */
    var offered by mutableStateOf<Uri?>(null)
        private set

    /** Another app opened a card with this one. */
    fun offer(uri: Uri) {
        offered = uri
    }

    /** The screen has taken it from here. */
    fun offerTaken() {
        offered = null
    }

    /** Adds the contacts of a .vcf file, on this device only, skipping those already here. */
    fun importContacts(uri: Uri) {
        viewModelScope.launch {
            val cards = withContext(Dispatchers.IO) {
                runCatching { resolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            }?.let(VCard::parse)
            if (cards == null) {
                toast(text(R.string.unreadable_file))
                return@launch
            }
            val existing = _ui.value.contacts
            var added = 0
            var refused = 0
            val filed = store.assignments().toMutableMap()
            cards.forEach { card ->
                val key = existing.firstOrNull { it.isSameAs(card) }?.lookupKey ?: try {
                    repository.createContact(card.toInput())?.also { added++ }?.also { newId ->
                        // The picture travels in the card; it is put back once the contact exists.
                        card.photo?.let { repository.setPhoto(newId, it) }
                    }?.let { repository.lookupKeyOf(it) }
                } catch (e: ContactWriteException) {
                    // One contact the provider refuses does not stop the rest of the file.
                    refused++
                    null
                }
                // A card exported by Seca names its profile: the contact goes back there, unless already filed here.
                if (card.profile.isBlank() || key.isNullOrEmpty() || key in filed) return@forEach
                val profile = store.profiles().firstOrNull { it.name.equals(card.profile, ignoreCase = true) }
                    ?: store.addProfile(card.profile)
                if (profile.id != ProfileStore.Principal.id) filed[key] = profile.id
            }
            store.assignAll(filed)
            refreshPreferences()
            load()
            toast(
                when {
                    cards.isEmpty() -> text(R.string.no_contacts_in_file)
                    added == 0 && refused > 0 -> text(R.string.contact_not_saved)
                    added == 0 -> text(R.string.contacts_already_here)
                    refused > 0 -> text(R.string.contacts_imported_some_refused, added, refused)
                    else -> quantity(R.plurals.contacts_imported, added)
                },
            )
        }
    }

    /**
     * Writes every contact, its profile, the profiles themselves and "My card" to [uri],
     * encrypted with [passphrase]. The passphrase is wiped from memory once used.
     */
    fun exportBackup(uri: Uri, passphrase: CharArray) {
        viewModelScope.launch {
            val part = ContactsBackup(getApplication()).export()
            val sealed = withContext(Dispatchers.Default) {
                BackupCipher.encrypt(part.toString().toByteArray(Charsets.UTF_8), passphrase).also { passphrase.fill(' ') }
            }
            val written = withContext(Dispatchers.IO) {
                runCatching { resolver.openOutputStream(uri, "wt")?.use { it.write(sealed) } != null }.getOrDefault(false)
            }
            toast(if (written) text(R.string.backup_done, part.optString(SuiteBackup.KEY_SUMMARY)) else text(R.string.backup_failed))
        }
    }

    /** Restores a backup made by [exportBackup]: missing profiles and contacts come back, each in its profile. */
    fun importBackup(uri: Uri, passphrase: CharArray) {
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { resolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            val plain = bytes?.let { withContext(Dispatchers.Default) { BackupCipher.decrypt(it, passphrase) } }
            passphrase.fill(' ')
            val json = plain?.let { runCatching { JSONObject(it.toString(Charsets.UTF_8)) }.getOrNull() }
            if (json == null || json.optString("app") != "seca-contacts") {
                toast(
                    when {
                        bytes == null -> text(R.string.unreadable_file)
                        plain == null -> text(R.string.wrong_password)
                        else -> text(R.string.not_contacts_backup)
                    },
                )
                return@launch
            }
            val restored = ContactsBackup(getApplication()).restore(json)
            refreshPreferences()
            loadMyCard()
            load()
            toast(text(R.string.backup_restored, restored))
        }
    }

    /** One contact as a vCard, for sharing it. */
    suspend fun vCardOf(id: Long): String? = repository.contactDetail(id)?.let { detail ->
        VCard.write(listOf(VCardContact(detail.givenName, detail.familyName, detail.displayName, detail.phones, detail.emails)))
    }

    private fun SecaContact.isSameAs(card: VCardContact): Boolean = isSameAs(card, numbers)

    private fun text(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private fun quantity(@PluralsRes id: Int, count: Int): String =
        getApplication<Application>().resources.getQuantityString(id, count, count)

    private fun toast(text: String) {
        Toast.makeText(getApplication(), text, Toast.LENGTH_LONG).show()
    }

    /** Says something out loud for a page that did its own work, such as the SIM card's (#97). */
    fun say(text: String) = toast(text)

    /**
     * Copies one entry of a SIM card into the phone's own contacts (#97).
     *
     * A card holds a name, a number and sometimes an email, so that is all there is to copy.
     * An entry whose number is already on the phone is left alone and said so: reading a card
     * twice should not leave the address book with everything in duplicate.
     */
    fun saveFromSim(entry: SimEntry) {
        viewModelScope.launch {
            val key = numbers.key(entry.number)
            val already = _ui.value.contacts.any { contact ->
                contact.phoneNumbers.any { numbers.key(it.raw) == key }
            }
            if (already) {
                toast(text(R.string.contacts_already_here))
                return@launch
            }
            val input = ContactInput(
                givenName = entry.name.ifBlank { entry.number },
                familyName = "",
                phones = listOf(ContactField(id = null, value = entry.number, type = Phone.TYPE_MOBILE)),
                emails = entry.email.takeIf { it.isNotBlank() }
                    ?.let { listOf(ContactField(id = null, value = it, type = Email.TYPE_HOME)) }
                    .orEmpty(),
            )
            val saved = try {
                repository.createContact(input) != null
            } catch (e: ContactWriteException) {
                val said = e.message?.takeIf { it.isNotBlank() }
                toast(if (said == null) text(R.string.contact_not_saved) else text(R.string.contact_not_saved_because, said))
                return@launch
            }
            if (saved) {
                load()
                toast(text(R.string.sim_copied))
            }
        }
    }

    fun saveMyCard(name: String, numbers: List<String>) {
        myCards.save(name, numbers)
        loadMyCard()
    }

    fun setMyPhoto(uri: Uri) {
        viewModelScope.launch { if (myCards.setPhoto(uri)) loadMyCard() }
    }

    /** The square the owner framed, rather than whatever happened to be in the middle. */
    fun setMyPhoto(jpeg: ByteArray) {
        viewModelScope.launch { if (myCards.setPhoto(jpeg)) loadMyCard() }
    }

    fun removeMyPhoto() {
        myCards.removePhoto()
        loadMyCard()
    }

    /** Reads the SIM lines again, e.g. once the owner allowed it; nothing without the permissions. */
    fun refreshSimLines() {
        viewModelScope.launch {
            val lines = withContext(Dispatchers.IO) { readSimLines(getApplication<Application>()) }
            _ui.update { it.copy(simLines = lines) }
        }
    }

    private fun loadMyCard() {
        viewModelScope.launch {
            val card = myCards.load()
            val photo = myCards.photo()?.asImageBitmap()
            _ui.update { it.copy(myCard = card, myPhoto = photo) }
        }
    }

    suspend fun detail(id: Long): ContactDetail? = repository.contactDetail(id)

    /** Where a new contact can be saved, and where it goes unasked. */
    suspend fun savingPlaces(): Pair<List<Place>, Place> =
        repository.placesToSaveIn() to repository.placeByDefault()

    /**
     * What is to become of a contact's picture when the editor is saved.
     *
     * Three states rather than a nullable one, because "leave it alone" and "take it away"
     * are different instructions and a null cannot say which was meant.
     */
    sealed interface Picture {
        data object Unchanged : Picture
        data object Removed : Picture
        data class Chosen(val jpeg: ByteArray) : Picture {
            // Compared by identity: two different pictures of the same size are not the same
            // picture, and nothing here needs to know whether their bytes match.
            override fun equals(other: Any?): Boolean = this === other

            override fun hashCode(): Int = System.identityHashCode(this)
        }
    }

    /** Shrinks and crops a picked image, off the main thread; null when it cannot be read. */
    suspend fun pictureFrom(uri: Uri): Picture.Chosen? =
        squareJpeg(getApplication(), uri)?.let(Picture::Chosen)

    fun save(
        existing: ContactDetail?,
        input: ContactInput,
        profileId: String,
        into: Place? = null,
        picture: Picture = Picture.Unchanged,
    ) {
        viewModelScope.launch {
            val id: Long = if (existing == null) {
                // A phone whose provider refuses to write says so, rather than leaving the
                // owner pressing a button that appears to do nothing.
                try {
                    repository.createContact(input, into) ?: return@launch
                } catch (e: ContactWriteException) {
                    val said = e.message?.takeIf { it.isNotBlank() }
                    toast(if (said == null) text(R.string.contact_not_saved) else text(R.string.contact_not_saved_because, said))
                    return@launch
                }
            } else {
                repository.updateContact(existing, input)
                existing.id
            }
            // Written after the contact exists: a new one has no rows to hang a picture on
            // until it has been created.
            when (picture) {
                is Picture.Chosen -> if (!repository.setPhoto(id, picture.jpeg)) toast(text(R.string.photo_not_saved))
                Picture.Removed -> repository.setPhoto(id, null)
                Picture.Unchanged -> Unit
            }
            // Decoded photographs are cached for as long as the app runs, so a changed one has
            // to be forgotten or the old face stays on screen until the app is killed.
            if (picture != Picture.Unchanged) forgetContactPhoto(id)
            // The provider rebuilds a contact's key when its name changes, so the profile is
            // filed again under the key the contact has now, and the old one is let go.
            val currentKey = repository.lookupKeyOf(id)
            existing?.lookupKey?.takeIf { it != currentKey }?.let { store.assign(it, ProfileStore.Principal.id) }
            if (currentKey != null) store.assign(currentKey, profileId)
            refreshPreferences()
            load()
            if (existing == null) backStack[backStack.lastIndex] = Screen.Detail(id) else back()
        }
    }

    /** Deletes several at once, chosen from the list, and reads the list back once (#88). */
    fun deleteAll(ids: Set<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { repository.deleteContact(it) }
            load()
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            repository.deleteContact(id)
            load()
            backStack.removeAll { (it is Screen.Detail && it.id == id) || (it is Screen.Edit && it.id == id) }
            if (backStack.isEmpty()) backStack.add(Screen.Home)
        }
    }

    /** Null goes back to the phone's own ringtone. */
    fun setRingtone(id: Long, ringtone: String?) {
        viewModelScope.launch {
            repository.setRingtone(id, ringtone)
            load()
        }
    }

    fun setSendToVoicemail(id: Long, on: Boolean) {
        viewModelScope.launch {
            repository.setSendToVoicemail(id, on)
            load()
        }
    }

    /** Joins contacts that are the same person; the joined contact keeps the first one's profile. */
    fun merge(group: List<SecaContact>) {
        viewModelScope.launch {
            val profileId = _ui.value.profileOf(group.first()).id
            val merged = runCatching { repository.mergeContacts(group.map { it.id }) }.getOrNull()
            if (merged == null) {
                toast(text(R.string.merge_failed))
                return@launch
            }
            // Joining changes the contact's lookup key, which carries its profile.
            repository.lookupKeyOf(merged)?.let { assignProfile(it, profileId) }
            load()
            toast(quantity(R.plurals.cards_merged, group.size))
        }
    }

    fun setStarred(id: Long, starred: Boolean) {
        viewModelScope.launch {
            repository.setStarred(id, starred)
            load()
        }
    }

    /** Orders the list by one half of the name or the other. */
    fun setNameOrder(order: NameOrder) {
        store.setNameOrder(order)
        viewModelScope.launch { load() }
    }

    /** Draws an account's rows again, or stops (#74). */
    fun setAccountShown(account: Place, shown: Boolean) {
        HiddenAccounts.setHidden(getApplication(), account, hidden = !shown)
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val contacts = repository.contacts(HiddenAccounts.hidden(getApplication()), store.nameOrder())
        // Worked out with the contacts rather than with the preferences: it is read from the
        // address books themselves, which is a trip to the provider (#44).
        val derived = repository.membersOfBackedProfiles(store.backing())
        // Every number is read here, off the main thread: the list then only
        // looks results up, and scrolling never waits on parsing.
        withContext(Dispatchers.Default) {
            contacts.forEach { contact -> contact.phoneNumbers.forEach { numbers.prepare(it.raw) } }
        }
        _ui.update {
            it.copy(
                loaded = true,
                contacts = contacts,
                accounts = repository.accountsHolding(),
                hiddenAccounts = HiddenAccounts.hidden(getApplication()),
                nameOrder = store.nameOrder(),
                derived = derived,
            )
        }
    }

    private fun refreshPreferences() {
        _ui.update {
            it.copy(
                profiles = store.profiles(),
                currentProfileId = store.currentProfileId(),
                assignments = store.assignments(),
                palette = store.palette(),
                black = store.black(),
                showMyCard = store.showMyCard(),
                hideNumbers = store.hideNumbers(),
                favoriteOrder = store.favoriteOrder(),
                avatarShape = store.avatarShape(),
                colourPerPerson = store.colourPerPerson(),
                backing = store.backing(),
                calendar = SecaCalendar.named(store.calendar()),
                shapes = store.shapes().mapValues { (_, name) -> SecaAvatarShape.of(name) },
            )
        }
    }
}
