package com.seca.core.contacts

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import androidx.annotation.RequiresApi
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Photo
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import com.seca.core.model.PhoneNumber
import com.seca.core.model.SecaContact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import android.database.Cursor

/**
 * One phone number, e-mail address or postal address of a contact; [id] is null until saved.
 *
 * [label] is the name the owner gave this one when [type] is [CUSTOM_TYPE] - "ABC", "Holiday
 * house". The provider keeps it beside the type, and it is the whole of what a custom type
 * means: without it such a field comes back as a plain one, which is what it used to do here.
 */
data class ContactField(
    val id: Long?,
    val value: String,
    val type: Int,
    val label: String? = null,
    /**
     * Whether this is the one to use when a contact is reduced to a single number or address.
     *
     * Android's own flag, which Seca read and wrote for the first time in #34: without it, a
     * contact with a work number and a mobile was called on whichever the provider returned
     * first, which is not a choice anybody made.
     */
    val isDefault: Boolean = false,
) {

    /** What to show for this field's kind, when it is the owner's own word rather than a type. */
    val customLabel: String? get() = label?.takeIf { type == CUSTOM_TYPE && it.isNotBlank() }
}

/**
 * The type that means "the owner named this one themselves".
 *
 * Android spells it once per kind - `Phone.TYPE_CUSTOM`, `Email.TYPE_CUSTOM`,
 * `StructuredPostal.TYPE_CUSTOM` - and all three are zero, so one name serves for all three.
 */
const val CUSTOM_TYPE: Int = Phone.TYPE_CUSTOM

/** Everything the contact screen and the editor need about one contact. */
data class ContactDetail(
    val id: Long,
    val lookupKey: String,
    val displayName: String,
    val givenName: String,
    val familyName: String,
    /** The name between the two, for whoever has one (#57). */
    val middleName: String,
    /** The title in front of the name and the letters after it, where somebody has them (#120). */
    val namePrefix: String,
    val nameSuffix: String,
    /** What they are actually called, in a row of its own, so there may be none (#57). */
    val nickname: ContactField?,
    val starred: Boolean,
    val phones: List<ContactField>,
    val emails: List<ContactField>,
    val addresses: List<PostalAddress>,
    /** The company; the job title lives in the same row. */
    val organization: ContactField?,
    val jobTitle: String,
    val website: ContactField?,
    /** The contact's own ringtone, or null for the phone's. */
    val ringtone: String?,
    /** Whether this contact's calls go straight to the voicemail. */
    val sendToVoicemail: Boolean,
    /** As the provider keeps it: "1990-05-12", or "--05-12" for a day without a year. */
    val birthday: ContactField?,
    /** The same, for the day two people mark together; another app may have written it. */
    val anniversary: ContactField?,
    val note: ContactField?,
    /** The fields the owner named themselves (#66). */
    val customFields: List<CustomField> = emptyList(),
    /**
     * The address books this contact is kept in (#44).
     *
     * Usually one, and more than one where the same person is synced from two places or kept
     * on the phone as well as in an account: a contact is what the provider makes of several
     * raw rows, and those rows can come from different books. All of them are named, because
     * naming one and hiding the rest is how an app tells somebody their work address book does
     * not exist.
     */
    val places: List<Place> = emptyList(),
    /** Where new rows are written: the device-only raw contact when there is one. */
    val rawContactId: Long,
    val nameDataId: Long?,
)

/**
 * A label as Google Contacts and the phone's own address book call a contact group (#65).
 *
 * The same thing a Seca profile is, kept by the account rather than by this app, which is why
 * one can be read into the other.
 */
data class ContactLabel(val id: Long, val title: String, val members: Int)

/**
 * A field the owner named themselves: "Blood type", "Locker", "Allergies".
 *
 * Kept under the mime type Google Contacts uses for the same thing, so a field added in either
 * app shows up in the other (#66). Its two columns are the other way round from what the names
 * suggest and from what this app would have guessed: DATA1 holds the value and DATA2 the label.
 */
data class CustomField(val id: Long?, val name: String, val value: String)

/** What the editor hands back to be saved. */
data class ContactInput(
    val givenName: String,
    val familyName: String,
    /** The name between the two, for whoever has one (#57). */
    val middleName: String = "",
    /** "Dr", "Prof": in front of the name, and never what the list is ordered by (#120). */
    val namePrefix: String = "",
    /** "Jr", "PhD": after it, and likewise. */
    val nameSuffix: String = "",
    /** What they are actually called, searchable like the rest of the name (#57). */
    val nickname: String = "",
    val phones: List<ContactField>,
    val emails: List<ContactField>,
    val addresses: List<PostalAddress> = emptyList(),
    val organization: String = "",
    val jobTitle: String = "",
    val website: String = "",
    val birthday: String = "",
    val anniversary: String = "",
    val note: String = "",
    /** The fields the owner named themselves (#66). */
    val customFields: List<CustomField> = emptyList(),
)

/**
 * Reads and writes the device's own contacts through the system provider.
 *
 * Everything stays on the device: `ContactsContract` is where every contacts app
 * on the phone keeps its data, so contacts created by another app show up here
 * too. Under GrapheneOS Contact Scopes the provider may return only a subset, or
 * nothing — both are normal results, not errors. Contacts created here go to the
 * device's own account and are never synced anywhere.
 */
class ContactsRepository(
    private val resolver: ContentResolver,
    /** Fills in the E.164 form of saved numbers, the one callers are matched on. */
    private val numbers: PhoneNumbers? = null,
) {

    /** Every visible contact, in the order the system sorts names. */
    suspend fun contacts(): List<SecaContact> = contacts(emptySet(), NameOrder.FamilyName)

    /**
     * Every contact, minus the accounts the owner has turned off (#74, #64).
     *
     * A contact is not one row: Android keeps one per account that knows the person and shows
     * them aggregated under one name. WhatsApp writes its own, with the same number in it, and
     * a user with 625 contacts counted the duplicates and could not see where they came from.
     * Turning an account off takes its rows out of the picture: a number that only WhatsApp
     * knew stops being drawn twice, and a contact that only the SIM knew stops being drawn.
     *
     * Filtered here rather than in the query. The volume is a few thousand rows at worst, and
     * a selection built by pasting account names into SQL is a quoting bug waiting for the
     * first person whose account has an apostrophe in it.
     */
    suspend fun contacts(hidden: Set<Place>, order: NameOrder): List<SecaContact> = withContext(Dispatchers.IO) {
        if (hidden.isEmpty()) {
            return@withContext groupContacts(
                ordered(queryContacts(order), order),
                queryPhones(),
                nicknamesByContact(),
                queryOrganizations(),
            )
        }
        val byRaw = rawContactAccounts()
        // Known by one account that is still on is enough to stay: turning WhatsApp off must
        // not take away a contact that Google also knows.
        val visible = byRaw.filterValues { places -> places.any { it !in hidden } }.keys
        val contacts = ordered(queryContacts(order).filter { it.id in visible }, order)
        val phones = queryPhones().filter { it.account == null || it.account !in hidden }
        groupContacts(contacts, phones, nicknamesByContact(), queryOrganizations())
    }

    /**
     * Which account each aggregated contact is known by, as a contact id to the accounts
     * behind it. A contact shown by at least one account that is on stays shown.
     */
    private fun rawContactAccounts(): Map<Long, List<Place>> = runCatching {
        val byContact = HashMap<Long, MutableList<Place>>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts.CONTACT_ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
            "${RawContacts.DELETED} = 0",
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val contact = cursor.getLong(0)
                byContact.getOrPut(contact) { mutableListOf() } += Place(cursor.getString(1), cursor.getString(2))
            }
        }
        byContact
    }.getOrDefault(emptyMap())

    /** The accounts that actually hold a contact on this phone, each with how many. */
    suspend fun accountsHolding(): Map<Place, Int> = withContext(Dispatchers.IO) {
        rawContactAccounts().values.flatten().groupingBy { it }.eachCount()
    }

    /**
     * Who belongs to a profile that is backed by an address book (#44).
     *
     * A profile can be a book rather than a list somebody keeps by hand: everyone synced from
     * "work" is in the work profile, with nothing to assign and nothing to keep up to date.
     * This works that out — lookup key to profile id — from the books themselves, so a contact
     * added on a laptop this morning is already in its profile here.
     *
     * [backing] says which profile stands for which book. A contact in two backed books lands
     * in the first of them, by the order the profiles are listed in, because a contact belongs
     * to one profile and the alternative is silently dropping it from both.
     */
    suspend fun membersOfBackedProfiles(backing: Map<String, Place>): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (backing.isEmpty()) return@withContext emptyMap()
            val places = rawContactAccounts()
            if (places.isEmpty()) return@withContext emptyMap()
            val keys = lookupKeys()
            buildMap {
                places.forEach { (contactId, held) ->
                    val key = keys[contactId] ?: return@forEach
                    val profile = backing.entries.firstOrNull { (_, book) -> book in held }?.key
                    if (profile != null) put(key, profile)
                }
            }
        }

    /** Every contact's lookup key by its id, for joining to the raw rows above. */
    private fun lookupKeys(): Map<Long, String> = runCatching {
        resolver.query(
            Contacts.CONTENT_URI,
            arrayOf(Contacts._ID, Contacts.LOOKUP_KEY),
            null,
            null,
            null,
        )?.use { cursor ->
            buildMap {
                while (cursor.moveToNext()) {
                    cursor.getString(1)?.let { put(cursor.getLong(0), it) }
                }
            }
        }
    }.getOrNull().orEmpty()

    /** Emits whenever the contacts provider changes, whichever app changed it. */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(Contacts.CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    suspend fun contactDetail(id: Long): ContactDetail? = withContext(Dispatchers.IO) {
        val head = resolver.query(
            ContentUris.withAppendedId(Contacts.CONTENT_URI, id),
            arrayOf(
                Contacts.LOOKUP_KEY,
                Contacts.DISPLAY_NAME_PRIMARY,
                Contacts.STARRED,
                Contacts.CUSTOM_RINGTONE,
                Contacts.SEND_TO_VOICEMAIL,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                Head(
                    lookupKey = cursor.getString(0).orEmpty(),
                    displayName = cursor.getString(1).orEmpty(),
                    starred = cursor.getInt(2) == 1,
                    ringtone = cursor.getString(3),
                    sendToVoicemail = cursor.getInt(4) == 1,
                )
            } else {
                null
            }
        } ?: return@withContext null
        val rawContactId = primaryRawContact(id) ?: return@withContext null
        val places = placesOf(id)

        var nameDataId: Long? = null
        var givenName = ""
        var familyName = ""
        var middleName = ""
        var namePrefix = ""
        var nameSuffix = ""
        var nickname: ContactField? = null
        var jobTitle = ""
        var organization: ContactField? = null
        var website: ContactField? = null
        var birthday: ContactField? = null
        var anniversary: ContactField? = null
        var note: ContactField? = null
        val phones = mutableListOf<ContactField>()
        val emails = mutableListOf<ContactField>()
        val addresses = mutableListOf<PostalAddress>()
        val customFields = mutableListOf<CustomField>()
        resolver.query(
            Data.CONTENT_URI,
            // DATA5 to DATA10 are an address's parts, and DATA5 is also a name's middle name;
            // every other kind of row leaves them empty, so one projection serves all of them.
            arrayOf(
                Data._ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4,
                Data.DATA5, Data.DATA6, Data.DATA7, Data.DATA8, Data.DATA9, Data.DATA10,
                Data.IS_SUPER_PRIMARY,
            ),
            "${Data.CONTACT_ID} = ?",
            arrayOf(id.toString()),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val dataId = cursor.getLong(0)
                when (cursor.getString(1)) {
                    // For a name, DATA2 is the given name, DATA3 the family name and DATA5 the
                    // one in the middle.
                    StructuredName.CONTENT_ITEM_TYPE -> if (nameDataId == null) {
                        nameDataId = dataId
                        givenName = cursor.getString(3).orEmpty()
                        familyName = cursor.getString(4).orEmpty()
                        // DATA4 is the title in front of a name and DATA6 the letters after
                        // it, which this used to read past and then write away on a save.
                        namePrefix = cursor.getString(5).orEmpty()
                        middleName = cursor.getString(6).orEmpty()
                        nameSuffix = cursor.getString(7).orEmpty()
                    }
                    // A nickname is a row of its own, written by whichever app the owner used.
                    Nickname.CONTENT_ITEM_TYPE -> if (nickname == null) {
                        cursor.getString(2)?.takeIf { it.isNotBlank() }?.let {
                            nickname = ContactField(dataId, it, cursor.getInt(3))
                        }
                    }
                    // For a number, an e-mail or an address, DATA1 is the value and DATA2 its type.
                    // DATA3 holds the owner's own word for the field, kept for a custom type.
                    Phone.CONTENT_ITEM_TYPE -> cursor.getString(2)?.let {
                        phones += ContactField(dataId, it, cursor.getInt(3), cursor.getString(4), superPrimary(cursor))
                    }
                    Email.CONTENT_ITEM_TYPE -> cursor.getString(2)?.let {
                        emails += ContactField(dataId, it, cursor.getInt(3), cursor.getString(4), superPrimary(cursor))
                    }
                    // An address is read from its parts, and only guessed at from the one line
                    // when there are no parts to read — which is every address Seca itself
                    // wrote before it knew how to keep them.
                    StructuredPostal.CONTENT_ITEM_TYPE -> addresses += postalFrom(cursor, dataId)
                    // The company sits in DATA1 and the job title in DATA4, in one row.
                    Organization.CONTENT_ITEM_TYPE -> if (organization == null) {
                        organization = ContactField(dataId, cursor.getString(2).orEmpty(), cursor.getInt(3))
                        jobTitle = cursor.getString(5).orEmpty()
                    }
                    Website.CONTENT_ITEM_TYPE -> if (website == null) {
                        cursor.getString(2)?.let { website = ContactField(dataId, it, cursor.getInt(3)) }
                    }
                    Event.CONTENT_ITEM_TYPE -> when (cursor.getInt(3)) {
                        Event.TYPE_BIRTHDAY -> if (birthday == null) {
                            cursor.getString(2)?.let { birthday = ContactField(dataId, it, Event.TYPE_BIRTHDAY) }
                        }
                        Event.TYPE_ANNIVERSARY -> if (anniversary == null) {
                            cursor.getString(2)?.let { anniversary = ContactField(dataId, it, Event.TYPE_ANNIVERSARY) }
                        }
                    }
                    // DATA1 is the value and DATA2 the label, which is the way round Google
                    // Contacts writes them and not the way round the names suggest (#66).
                    GOOGLE_CUSTOM_FIELD -> {
                        val named = cursor.getString(3).orEmpty()
                        val said = cursor.getString(2).orEmpty()
                        if (named.isNotBlank() || said.isNotBlank()) {
                            customFields += CustomField(dataId, named, said)
                        }
                    }
                    Note.CONTENT_ITEM_TYPE -> if (note == null) {
                        cursor.getString(2)?.takeIf { it.isNotBlank() }?.let { note = ContactField(dataId, it, 0) }
                    }
                }
            }
        }
        ContactDetail(
            id = id,
            lookupKey = head.lookupKey,
            displayName = head.displayName,
            givenName = givenName,
            familyName = familyName,
            middleName = middleName,
            namePrefix = namePrefix,
            nameSuffix = nameSuffix,
            nickname = nickname,
            starred = head.starred,
            phones = phones,
            emails = emails,
            addresses = addresses,
            organization = organization,
            jobTitle = jobTitle,
            website = website,
            ringtone = head.ringtone,
            sendToVoicemail = head.sendToVoicemail,
            birthday = birthday,
            anniversary = anniversary,
            note = note,
            customFields = customFields,
            places = places,
            rawContactId = rawContactId,
            nameDataId = nameDataId,
        )
    }

    /**
     * Creates a contact and returns its contact id.
     *
     * Where it is kept is the owner's choice, not this app's. From Android 16 the phone's own
     * settings name where new contacts go — a cloud account that syncs, the device itself, or the
     * SIM — and an app is asked to respect it: writing on the device while that choice names a
     * cloud account is what Android warns against, and at least one phone refuses it outright.
     * So [placesForNewContact] asks the phone first, and the older ways of saying "device only"
     * are only tried after that. Seca still sends nothing anywhere: it has no Internet permission
     * at all, and a contact that syncs does so through the account's own sync, as it would from
     * the phone's own contacts app.
     *
     * Giving up throws [ContactWriteException] rather than returning quietly, so the screen can
     * say what the provider refused instead of looking as though nothing was pressed.
     */
    suspend fun createContact(input: ContactInput, into: Place? = null): Long? = withContext(Dispatchers.IO) {
        var refusal: Exception? = null
        for (place in placesForNewContact(into)) {
            val ops = arrayListOf<ContentProviderOperation>()
            val raw = ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            if (place != null) {
                raw.withValue(RawContacts.ACCOUNT_TYPE, place.type).withValue(RawContacts.ACCOUNT_NAME, place.name)
            }
            ops += raw.build()
            if (displayNameOf(input).isNotEmpty()) {
                ops += nameRow(input).withValueBackReference(Data.RAW_CONTACT_ID, 0).build()
            }
            input.phones.filter { it.value.isNotBlank() }.forEach { field ->
                ops += fieldRow(Phone.CONTENT_ITEM_TYPE, field).withValueBackReference(Data.RAW_CONTACT_ID, 0).build()
            }
            input.emails.filter { it.value.isNotBlank() }.forEach { field ->
                ops += fieldRow(Email.CONTENT_ITEM_TYPE, field).withValueBackReference(Data.RAW_CONTACT_ID, 0).build()
            }
            input.addresses.map(PostalAddress::trimmed).filterNot(PostalAddress::isBlank).forEach { address ->
                ops += postalRow(address).withValueBackReference(Data.RAW_CONTACT_ID, 0).build()
            }
            singleRows(input).forEach { row -> ops += row.withValueBackReference(Data.RAW_CONTACT_ID, 0).build() }
            val rawContactId = try {
                resolver.applyBatch(ContactsContract.AUTHORITY, ops).firstOrNull()?.uri?.let { ContentUris.parseId(it) }
            } catch (e: Exception) {
                refusal = e
                null
            }
            if (rawContactId != null) return@withContext contactIdOf(rawContactId)
        }
        throw ContactWriteException(describe(refusal))
    }

    private fun placesForNewContact(into: Place?): List<Place?> = when {
        // The owner named a place on the screen: that is the answer, not a starting point.
        into?.onPhoneOnly == true -> listOf(null, Place(null, null))
        into != null -> listOf(into)
        else -> placesToTry(if (Build.VERSION.SDK_INT >= ANDROID_16) syncedAccountChosen() else null)
    }

    /**
     * Where a contact can be saved: the accounts already holding contacts, then the phone.
     *
     * Read from the contacts themselves rather than from the phone's list of accounts, so
     * Seca needs no permission to see accounts and shows nothing that is not already
     * visible in the address book. An account that holds no contact is not offered: there
     * would be no way to know whether it can take one.
     */
    suspend fun placesToSaveIn(): List<Place> = withContext(Dispatchers.IO) {
        val accounts = LinkedHashSet<Place>()
        runCatching {
            resolver.query(
                RawContacts.CONTENT_URI,
                arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
                "${RawContacts.DELETED} = 0",
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val type = cursor.getString(0)
                    val name = cursor.getString(1)
                    if (!type.isNullOrEmpty() && !name.isNullOrEmpty()) accounts += Place(type, name)
                }
            }
        }
        // The phone itself is always a place, and always the last one offered.
        accounts.toList() + Place(null, null)
    }

    /** Where the phone says a new contact goes, which is where Seca puts one unasked. */
    suspend fun placeByDefault(): Place = withContext(Dispatchers.IO) {
        (if (Build.VERSION.SDK_INT >= ANDROID_16) syncedAccountChosen() else null) ?: Place(null, null)
    }

    /**
     * The cloud or SIM account the phone names for new contacts, or null when it names neither.
     *
     * Only those two need naming: a contact meant for the device is written by saying nothing,
     * which the provider reads as "wherever the owner's choice points".
     */
    @RequiresApi(ANDROID_16)
    private fun syncedAccountChosen(): Place? = runCatching {
        val setting = RawContacts.DefaultAccount.getDefaultAccountForNewContacts(resolver)
        when (setting.state) {
            RawContacts.DefaultAccount.DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD,
            RawContacts.DefaultAccount.DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_SIM,
            -> setting.account?.let { Place(it.type, it.name) }
            else -> null
        }
    }.getOrNull()

    /** What went wrong, named so that a truncated copy still says which failure it was. */
    private fun describe(refusal: Exception?): String = when {
        refusal == null -> ""
        refusal.message.isNullOrBlank() -> refusal.javaClass.simpleName
        else -> "${refusal.javaClass.simpleName}: ${refusal.message}"
    }

    private companion object {
        /** Android 16, the version that gave the owner a say in where new contacts are kept. */
        const val ANDROID_16 = 36

        /**
         * Google Contacts' own row for a field the owner named. Undocumented, and the only
         * one there is: Android has no mime type of its own for an arbitrary field, so an app
         * that invents one is an app whose fields nothing else can read.
         */
        /** The label every contact in an account belongs to, which says nothing about anybody. */
        const val EVERYBODY = "Contacts"


        const val GOOGLE_CUSTOM_FIELD = "vnd.com.google.cursor.item/contact_user_defined_field"
    }

    suspend fun updateContact(detail: ContactDetail, input: ContactInput) {
        withContext(Dispatchers.IO) {
            val ops = arrayListOf<ContentProviderOperation>()
            val nameDataId = detail.nameDataId
            if (nameDataId != null) {
                ops += ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                    .withSelection("${Data._ID} = ?", arrayOf(nameDataId.toString()))
                    .withValue(StructuredName.GIVEN_NAME, input.givenName.trim())
                    .withValue(StructuredName.FAMILY_NAME, input.familyName.trim())
                    .withValue(StructuredName.MIDDLE_NAME, input.middleName.trim().ifEmpty { null })
                    .withValue(StructuredName.PREFIX, input.namePrefix.trim().ifEmpty { null })
                    .withValue(StructuredName.SUFFIX, input.nameSuffix.trim().ifEmpty { null })
                    .withValue(StructuredName.DISPLAY_NAME, displayNameOf(input).ifEmpty { null })
                    .build()
            } else if (displayNameOf(input).isNotEmpty()) {
                ops += nameRow(input).withValue(Data.RAW_CONTACT_ID, detail.rawContactId).build()
            }
            syncFields(ops, detail.rawContactId, Phone.CONTENT_ITEM_TYPE, detail.phones, input.phones)
            syncFields(ops, detail.rawContactId, Email.CONTENT_ITEM_TYPE, detail.emails, input.emails)
            syncAddresses(ops, detail.rawContactId, detail.addresses, input.addresses)
            syncSingle(
                ops = ops,
                rawContactId = detail.rawContactId,
                mimeType = Organization.CONTENT_ITEM_TYPE,
                existing = detail.organization,
                value = input.organization,
                // A job title alone is worth a row, even without a company.
                present = input.organization.isNotBlank() || input.jobTitle.isNotBlank(),
            ) {
                withValue(Organization.TITLE, input.jobTitle.trim())
                withValue(Organization.TYPE, Organization.TYPE_WORK)
            }
            syncSingle(ops, detail.rawContactId, Website.CONTENT_ITEM_TYPE, detail.website, input.website)
            syncSingle(ops, detail.rawContactId, Event.CONTENT_ITEM_TYPE, detail.birthday, input.birthday) {
                withValue(Event.TYPE, Event.TYPE_BIRTHDAY)
            }
            syncSingle(ops, detail.rawContactId, Event.CONTENT_ITEM_TYPE, detail.anniversary, input.anniversary) {
                withValue(Event.TYPE, Event.TYPE_ANNIVERSARY)
            }
            syncSingle(ops, detail.rawContactId, Note.CONTENT_ITEM_TYPE, detail.note, input.note)
            syncCustomFields(ops, detail.rawContactId, detail.customFields, input.customFields)
            syncSingle(ops, detail.rawContactId, Nickname.CONTENT_ITEM_TYPE, detail.nickname, input.nickname) {
                withValue(Nickname.TYPE, Nickname.TYPE_DEFAULT)
            }
            resolver.applyBatch(ContactsContract.AUTHORITY, ops)
        }
    }

    suspend fun deleteContact(id: Long) {
        withContext(Dispatchers.IO) {
            resolver.delete(ContentUris.withAppendedId(Contacts.CONTENT_URI, id), null, null)
        }
    }

    /**
     * Gives a contact the picture in [jpeg], or takes their picture away with null.
     *
     * Written through the provider's own display-photo door, which takes a full-sized image and
     * makes the small one from it itself - so the picture looks right both in a list row and on
     * the contact's page, and every other app on the phone sees the same one.
     *
     * A contact whose rows belong to an account that will not be written to falls back to the
     * plain photo row, which is all some sync adapters accept. False when neither works, so the
     * screen can say so instead of appearing to have done something.
     */
    suspend fun setPhoto(contactId: Long, jpeg: ByteArray?): Boolean = withContext(Dispatchers.IO) {
        val rawContactId = primaryRawContact(contactId) ?: return@withContext false
        if (jpeg == null) {
            return@withContext runCatching {
                resolver.delete(
                    Data.CONTENT_URI,
                    "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?",
                    arrayOf(rawContactId.toString(), Photo.CONTENT_ITEM_TYPE),
                ) >= 0
            }.getOrDefault(false)
        }
        val through = Uri.withAppendedPath(
            ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawContactId),
            RawContacts.DisplayPhoto.CONTENT_DIRECTORY,
        )
        val written = runCatching {
            resolver.openAssetFileDescriptor(through, "rw")?.createOutputStream()?.use { it.write(jpeg) } != null
        }.getOrDefault(false)
        if (written) return@withContext true
        runCatching {
            val values = ContentValues().apply {
                put(Data.RAW_CONTACT_ID, rawContactId)
                put(Data.MIMETYPE, Photo.CONTENT_ITEM_TYPE)
                put(Photo.PHOTO, jpeg)
            }
            val existing = resolver.query(
                Data.CONTENT_URI,
                arrayOf(Data._ID),
                "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?",
                arrayOf(rawContactId.toString(), Photo.CONTENT_ITEM_TYPE),
                null,
            )?.use { if (it.moveToFirst()) it.getLong(0) else null }
            if (existing == null) {
                resolver.insert(Data.CONTENT_URI, values) != null
            } else {
                resolver.update(Data.CONTENT_URI, values, "${Data._ID} = ?", arrayOf(existing.toString())) > 0
            }
        }.getOrDefault(false)
    }

    /** Gives a contact their own ringtone, or null to go back to the phone's. */
    suspend fun setRingtone(id: Long, ringtone: String?) {
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply { put(Contacts.CUSTOM_RINGTONE, ringtone) }
            resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, id), values, null, null)
        }
    }

    /** Sends this contact's calls straight to the voicemail, without ringing. */
    suspend fun setSendToVoicemail(id: Long, on: Boolean) {
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply { put(Contacts.SEND_TO_VOICEMAIL, if (on) 1 else 0) }
            resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, id), values, null, null)
        }
    }

    suspend fun setStarred(id: Long, starred: Boolean) {
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply { put(Contacts.STARRED, if (starred) 1 else 0) }
            resolver.update(ContentUris.withAppendedId(Contacts.CONTENT_URI, id), values, null, null)
        }
    }

    /**
     * Joins several contacts into one, as any phone's contacts app does: Android keeps every
     * original entry and shows them together, so nothing is deleted and no account is touched.
     * Returns the id of the joined contact, or null when there was nothing to join.
     */
    suspend fun mergeContacts(ids: List<Long>): Long? = withContext(Dispatchers.IO) {
        val raws = ids.flatMap { id ->
            resolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID),
                "${ContactsContract.RawContacts.CONTACT_ID} = ?",
                arrayOf(id.toString()),
                null,
            )?.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }.orEmpty()
        }.distinct()
        if (raws.size < 2) return@withContext null
        val first = raws.first()
        val operations = ArrayList(
            raws.drop(1).map { other ->
                ContentProviderOperation.newUpdate(ContactsContract.AggregationExceptions.CONTENT_URI)
                    .withValue(ContactsContract.AggregationExceptions.TYPE, ContactsContract.AggregationExceptions.TYPE_KEEP_TOGETHER)
                    .withValue(ContactsContract.AggregationExceptions.RAW_CONTACT_ID1, first)
                    .withValue(ContactsContract.AggregationExceptions.RAW_CONTACT_ID2, other)
                    .build()
            },
        )
        resolver.applyBatch(ContactsContract.AUTHORITY, operations)
        resolver.query(
            ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, first),
            arrayOf(ContactsContract.RawContacts.CONTACT_ID),
            null,
            null,
            null,
        )?.use { if (it.moveToFirst()) it.getLong(0) else null }
    }

    suspend fun lookupKeyOf(contactId: Long): String? = withContext(Dispatchers.IO) {
        resolver.query(
            ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId),
            arrayOf(Contacts.LOOKUP_KEY),
            null,
            null,
            null,
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    /** Every visible contact as a vCard carries it, read in one pass over the provider. */
    suspend fun exportAll(): List<VCardContact> = exportEntries().map { it.second }

    /** Every visible contact with its lookup key, for a backup that keeps each contact's profile. */
    suspend fun exportEntries(): List<Pair<String, VCardContact>> = withContext(Dispatchers.IO) {
        val cards = linkedMapOf<Long, ExportCard>()
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(
                Data.CONTACT_ID,
                Data.DISPLAY_NAME_PRIMARY,
                Data.MIMETYPE,
                Data.DATA1,
                Data.DATA2,
                Data.DATA3,
                Data.DATA4,
                Data.LOOKUP_KEY,
                // An address's parts, so a backup carries a town rather than one long line.
                Data.DATA5,
                Data.DATA6,
                Data.DATA7,
                Data.DATA8,
                Data.DATA9,
                Data.DATA10,
            ),
            "${Data.MIMETYPE} IN (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(
                StructuredName.CONTENT_ITEM_TYPE,
                Phone.CONTENT_ITEM_TYPE,
                Email.CONTENT_ITEM_TYPE,
                StructuredPostal.CONTENT_ITEM_TYPE,
                Organization.CONTENT_ITEM_TYPE,
                Website.CONTENT_ITEM_TYPE,
                Note.CONTENT_ITEM_TYPE,
                Nickname.CONTENT_ITEM_TYPE,
            ),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val card = cards.getOrPut(c.getLong(0)) { ExportCard(c.getString(1).orEmpty(), c.getString(7).orEmpty()) }
                when (c.getString(2)) {
                    StructuredName.CONTENT_ITEM_TYPE -> if (card.given.isEmpty() && card.family.isEmpty()) {
                        card.given = c.getString(4).orEmpty()
                        card.family = c.getString(5).orEmpty()
                        // DATA5, the middle name, which shares the column with an address's box.
                        card.middle = c.getString(8).orEmpty()
                    }
                    Nickname.CONTENT_ITEM_TYPE -> if (card.nickname.isEmpty()) {
                        card.nickname = c.getString(3).orEmpty()
                    }
                    // DATA3 carries the owner's own word for a field; without it a custom
                    // one came out of a backup as a plain one.
                    Phone.CONTENT_ITEM_TYPE -> c.getString(3)?.let {
                        card.phones += ContactField(null, it, c.getInt(4), c.getString(5))
                    }
                    Email.CONTENT_ITEM_TYPE -> c.getString(3)?.let {
                        card.emails += ContactField(null, it, c.getInt(4), c.getString(5))
                    }
                    StructuredPostal.CONTENT_ITEM_TYPE -> card.addresses += exportedPostal(c)
                    Organization.CONTENT_ITEM_TYPE -> if (card.organization.isEmpty() && card.jobTitle.isEmpty()) {
                        card.organization = c.getString(3).orEmpty()
                        card.jobTitle = c.getString(6).orEmpty()
                    }
                    Website.CONTENT_ITEM_TYPE -> if (card.website.isEmpty()) card.website = c.getString(3).orEmpty()
                    Note.CONTENT_ITEM_TYPE -> if (card.note.isEmpty()) card.note = c.getString(3).orEmpty()
                }
            }
        }
        // Dates come from their own rows, and a contact may have both kinds.
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID, Data.DATA1, Data.DATA2),
            "${Data.MIMETYPE} = ? AND ${Data.DATA2} IN (?, ?)",
            arrayOf(Event.CONTENT_ITEM_TYPE, Event.TYPE_BIRTHDAY.toString(), Event.TYPE_ANNIVERSARY.toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val card = cards[c.getLong(0)] ?: continue
                val date = c.getString(1).orEmpty()
                if (c.getInt(2) == Event.TYPE_BIRTHDAY) {
                    if (card.birthday.isEmpty()) card.birthday = date
                } else if (card.anniversary.isEmpty()) {
                    card.anniversary = date
                }
            }
        }
        // Pictures, read one at a time and only for the contacts that have one: asking for
        // the whole column would pull every image into memory at once.
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID),
            "${Data.MIMETYPE} = ?",
            arrayOf(Photo.CONTENT_ITEM_TYPE),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val card = cards[id] ?: continue
                if (card.photo != null) continue
                card.photo = runCatching {
                    Contacts.openContactPhotoInputStream(
                        resolver,
                        ContentUris.withAppendedId(Contacts.CONTENT_URI, id),
                        true,
                    )?.use { stream -> stream.readBytes() }
                }.getOrNull()?.takeIf { it.isNotEmpty() }
            }
        }
        cards.values
            .map { card ->
                card.lookupKey to VCardContact(
                    givenName = card.given,
                    familyName = card.family,
                    middleName = card.middle,
                    nickname = card.nickname,
                    displayName = card.display,
                    phones = card.phones.distinctBy(ContactField::value),
                    emails = card.emails.distinctBy(ContactField::value),
                    addresses = card.addresses.distinctBy(PostalAddress::formatted),
                    organization = card.organization,
                    jobTitle = card.jobTitle,
                    website = card.website,
                    birthday = card.birthday,
                    anniversary = card.anniversary,
                    note = card.note,
                    photo = card.photo,
                )
            }
            .sortedBy { it.second.displayName.lowercase() }
    }

    private class ExportCard(val display: String, val lookupKey: String) {
        var given = ""
        var family = ""
        var middle = ""
        var nickname = ""
        var organization = ""
        var jobTitle = ""
        var website = ""
        var birthday = ""
        var anniversary = ""
        var note = ""
        var photo: ByteArray? = null
        val phones = mutableListOf<ContactField>()
        val emails = mutableListOf<ContactField>()
        val addresses = mutableListOf<PostalAddress>()
    }

    /**
     * The labels on this phone that hold anybody, biggest first (#65).
     *
     * Two of the account's own are left out. "My Contacts" holds everybody, so a profile made
     * from it would be the address book under another name, and "Starred in Android" is the
     * favourites, which Seca already shows as favourites. What is left is the labels somebody
     * actually sorted people into, whether they made them or Google did.
     */
    suspend fun labels(): List<ContactLabel> = withContext(Dispatchers.IO) {
        val counts = HashMap<Long, Int>()
        runCatching {
            resolver.query(
                Data.CONTENT_URI,
                // The row id is asked for although it is never read. Without a column that
                // differs from row to row, the provider hands back one row per distinct value
                // and the count comes out as the number of labels rather than of people:
                // measured, thirty-seven memberships arrived as one.
                arrayOf(Data._ID, GroupMembership.GROUP_ROW_ID),
                "${Data.MIMETYPE} = ?",
                arrayOf(GroupMembership.CONTENT_ITEM_TYPE),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val group = cursor.getLong(1)
                    counts[group] = (counts[group] ?: 0) + 1
                }
            }
        }
        runCatching {
            resolver.query(
                Groups.CONTENT_URI,
                arrayOf(Groups._ID, Groups.TITLE, Groups.SYSTEM_ID, Groups.FAVORITES),
                "${Groups.DELETED} = 0",
                null,
                null,
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        val title = cursor.getString(1).orEmpty()
                        val system = cursor.getString(2)
                        // The favourites group is marked by a column of its own rather than by
                        // a system name: on this phone it carries no system name at all.
                        val favourites = cursor.getInt(3) == 1
                        val members = counts[id] ?: 0
                        if (title.isNotBlank() && members > 0 && system != EVERYBODY && !favourites) {
                            add(ContactLabel(id, title, members))
                        }
                    }
                }
            }
        }.getOrNull().orEmpty().sortedByDescending { it.members }
    }

    /** The lookup keys of the contacts in one label, which is how a profile remembers people. */
    suspend fun membersOf(labelId: Long): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            resolver.query(
                Data.CONTENT_URI,
                arrayOf(Data._ID, Data.LOOKUP_KEY),
                "${Data.MIMETYPE} = ? AND ${GroupMembership.GROUP_ROW_ID} = ?",
                arrayOf(GroupMembership.CONTENT_ITEM_TYPE, labelId.toString()),
                null,
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) cursor.getString(1)?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.getOrNull().orEmpty().distinct()
    }

    /** The contacts link handed over by another app, or null. */
    suspend fun contactIdFor(uri: Uri): Long? = withContext(Dispatchers.IO) {
        try {
            Contacts.lookupContact(resolver, uri)?.let(ContentUris::parseId)
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Each contact's name in two halves, for ordering the list.
     *
     * Android's sort keys cannot be used for this. `SORT_KEY_PRIMARY` and its alternative are
     * both defined relative to a setting inside the phone's own contacts app, so the same code
     * sorts by given name on one phone and by family name on another — which is exactly what
     * happened: a user wrote saying the sort by surname suited him, on a phone where this code
     * had been sorting by given name for everybody else. A setting offering "First name" has
     * to mean first name, so the halves are read and the ordering is done here.
     *
     * One query for every contact at once. A card with no structured name at all keeps its
     * display name, which is what somebody saved as a single word has.
     */
    private fun namesByContact(): Map<Long, Pair<String, String>> = runCatching {
        val names = HashMap<Long, Pair<String, String>>()
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID, StructuredName.GIVEN_NAME, StructuredName.FAMILY_NAME),
            "${Data.MIMETYPE} = ?",
            arrayOf(StructuredName.CONTENT_ITEM_TYPE),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val given = cursor.getString(1).orEmpty()
                val family = cursor.getString(2).orEmpty()
                if (given.isNotBlank() || family.isNotBlank()) names[cursor.getLong(0)] = given to family
            }
        }
        names
    }.getOrDefault(emptyMap())

    /**
     * Each contact's nickname, for the few who have one, so the list can be searched by it
     * without reading a row per contact (#57).
     */
    private fun nicknamesByContact(): Map<Long, String> = runCatching {
        val nicknames = HashMap<Long, String>()
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID, Nickname.NAME),
            "${Data.MIMETYPE} = ?",
            arrayOf(Nickname.CONTENT_ITEM_TYPE),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1).orEmpty()
                if (name.isNotBlank()) nicknames.putIfAbsent(cursor.getLong(0), name)
            }
        }
        nicknames
    }.getOrDefault(emptyMap())

    /** Orders [rows] by the half of the name the owner asked for, then by the other. */
    private fun ordered(rows: List<ContactRow>, order: NameOrder): List<ContactRow> =
        ordered(rows, order, namesByContact())

    private fun queryContacts(order: NameOrder): List<ContactRow> {
        val projection = arrayOf(
            Contacts._ID,
            Contacts.LOOKUP_KEY,
            Contacts.DISPLAY_NAME_PRIMARY,
            Contacts.STARRED,
            Contacts.PHOTO_THUMBNAIL_URI,
        )
        return resolver.query(Contacts.CONTENT_URI, projection, null, null, Contacts.SORT_KEY_PRIMARY)
            ?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(Contacts._ID)
                val lookup = cursor.getColumnIndexOrThrow(Contacts.LOOKUP_KEY)
                val name = cursor.getColumnIndexOrThrow(Contacts.DISPLAY_NAME_PRIMARY)
                val starred = cursor.getColumnIndexOrThrow(Contacts.STARRED)
                val photo = cursor.getColumnIndexOrThrow(Contacts.PHOTO_THUMBNAIL_URI)
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            ContactRow(
                                id = cursor.getLong(id),
                                lookupKey = cursor.getString(lookup).orEmpty(),
                                name = cursor.getString(name).orEmpty(),
                                starred = cursor.getInt(starred) == 1,
                                photoUri = cursor.getString(photo),
                            ),
                        )
                    }
                }
            }
            .orEmpty()
    }

    private fun queryOrganizations(): Map<Long, String> {
        val projection = arrayOf(Data.CONTACT_ID, Organization.COMPANY)
        return resolver.query(
            Data.CONTENT_URI,
            projection,
            "${Data.MIMETYPE} = ?",
            arrayOf(Organization.CONTENT_ITEM_TYPE),
            null,
        )?.use { cursor ->
            val contactId = cursor.getColumnIndexOrThrow(Data.CONTACT_ID)
            val company = cursor.getColumnIndexOrThrow(Organization.COMPANY)
            buildMap {
                while (cursor.moveToNext()) {
                    val rawCompany = cursor.getString(company)
                    if (!rawCompany.isNullOrBlank()) {
                        put(cursor.getLong(contactId), rawCompany)
                    }
                }
            }
        }.orEmpty()
    }

    /**
     * Every contact's numbers, the chosen one first.
     *
     * The order matters: a contact is shown and called by its first number in the list, on the
     * contacts list, under a favourite's face and in Seca Phone's contacts. Unordered, that was
     * whichever row the provider happened to return first (#34).
     */
    private fun queryPhones(): List<PhoneRow> {
        val projection = arrayOf(Phone.CONTACT_ID, Phone.NUMBER, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME)
        return resolver.query(Phone.CONTENT_URI, projection, null, null, "${Phone.IS_SUPER_PRIMARY} DESC")
            ?.use { cursor ->
                val contactId = cursor.getColumnIndexOrThrow(Phone.CONTACT_ID)
                val number = cursor.getColumnIndexOrThrow(Phone.NUMBER)
                buildList {
                    while (cursor.moveToNext()) {
                        val raw = cursor.getString(number) ?: continue
                        add(
                            PhoneRow(
                                contactId = cursor.getLong(contactId),
                                number = raw,
                                account = Place(cursor.getString(2), cursor.getString(3)),
                            ),
                        )
                    }
                }
            }
            .orEmpty()
    }

    private fun contactIdOf(rawContactId: Long): Long? =
        resolver.query(
            ContentUris.withAppendedId(RawContacts.CONTENT_URI, rawContactId),
            arrayOf(RawContacts.CONTACT_ID),
            null,
            null,
            null,
        )?.use { if (it.moveToFirst()) it.getLong(0) else null }

    /** The books a contact's rows come from, in the order the provider lists them (#44). */
    private fun placesOf(contactId: Long): List<Place> =
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME),
            "${RawContacts.CONTACT_ID} = ? AND ${RawContacts.DELETED} = 0",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val place = Place(type = cursor.getString(0), name = cursor.getString(1))
                    if (place !in this) add(place)
                }
            }
        }.orEmpty()

    private fun primaryRawContact(contactId: Long): Long? =
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID, RawContacts.ACCOUNT_TYPE),
            "${RawContacts.CONTACT_ID} = ? AND ${RawContacts.DELETED} = 0",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor ->
            var first: Long? = null
            while (cursor.moveToNext()) {
                val rawId = cursor.getLong(0)
                // Prefer the device-only raw contact, so edits never reach a synced account.
                if (cursor.isNull(1)) return@use rawId
                if (first == null) first = rawId
            }
            first
        }

    private fun nameRow(input: ContactInput): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
            .withValue(StructuredName.GIVEN_NAME, input.givenName.trim())
            .withValue(StructuredName.FAMILY_NAME, input.familyName.trim())
            .withValue(StructuredName.MIDDLE_NAME, input.middleName.trim().ifEmpty { null })
            .withValue(StructuredName.PREFIX, input.namePrefix.trim().ifEmpty { null })
            .withValue(StructuredName.SUFFIX, input.nameSuffix.trim().ifEmpty { null })
            .withValue(StructuredName.DISPLAY_NAME, displayNameOf(input))

    private fun fieldRow(mimeType: String, field: ContactField): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValue(Data.MIMETYPE, mimeType)
            .withValue(Data.DATA1, field.value.trim())
            .withValue(Data.DATA2, field.type)
            .withValue(Data.DATA3, field.customLabel)
            .apply { normalizedNumber(mimeType, field.value)?.let { withValue(Phone.NORMALIZED_NUMBER, it) } }

    /**
     * An address as the provider keeps it: the parts where there are parts, and the one line
     * read apart where there are not.
     *
     * Every address Seca wrote before this had a formatted line and nothing else, so reading
     * only the parts would have emptied them. Reading only the line would throw away what
     * another app wrote properly. Both, in that order.
     */
    private fun postalFrom(cursor: android.database.Cursor, dataId: Long): PostalAddress {
        val saved = PostalAddress(
            id = dataId,
            street = cursor.getString(POSTAL_STREET).orEmpty(),
            postcode = cursor.getString(POSTAL_POSTCODE).orEmpty(),
            city = cursor.getString(POSTAL_CITY).orEmpty(),
            region = cursor.getString(POSTAL_REGION).orEmpty(),
            country = cursor.getString(POSTAL_COUNTRY).orEmpty(),
            type = cursor.getInt(3),
            label = cursor.getString(4),
        )
        if (!saved.isBlank) return saved
        return PostalAddress.from(cursor.getString(2).orEmpty())
            .copy(id = dataId, type = cursor.getInt(3), label = cursor.getString(4))
    }

    /** The same, from the wider query the export uses, where the columns sit elsewhere. */
    private fun exportedPostal(c: android.database.Cursor): PostalAddress {
        val saved = PostalAddress(
            street = c.getString(EXPORT_STREET).orEmpty(),
            postcode = c.getString(EXPORT_POSTCODE).orEmpty(),
            city = c.getString(EXPORT_CITY).orEmpty(),
            region = c.getString(EXPORT_REGION).orEmpty(),
            country = c.getString(EXPORT_COUNTRY).orEmpty(),
            type = c.getInt(4),
            label = c.getString(5),
        )
        if (!saved.isBlank) return saved
        return PostalAddress.from(c.getString(3).orEmpty()).copy(type = c.getInt(4), label = c.getString(5))
    }

    /**
     * An address written as its parts, with the line people read alongside them.
     *
     * The line is assembled rather than typed, so it can never disagree with the parts; the
     * provider and every app that syncs reads the parts.
     */
    private fun postalRow(address: PostalAddress): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(Data.CONTENT_URI)
            .withValue(Data.MIMETYPE, StructuredPostal.CONTENT_ITEM_TYPE)
            .withPostal(address)

    private fun ContentProviderOperation.Builder.withPostal(address: PostalAddress): ContentProviderOperation.Builder =
        withValue(StructuredPostal.FORMATTED_ADDRESS, address.formatted)
            .withValue(StructuredPostal.TYPE, address.type)
            .withValue(StructuredPostal.LABEL, address.customLabel)
            .withValue(StructuredPostal.STREET, address.street)
            .withValue(StructuredPostal.POSTCODE, address.postcode)
            .withValue(StructuredPostal.CITY, address.city)
            .withValue(StructuredPostal.REGION, address.region)
            .withValue(StructuredPostal.COUNTRY, address.country)

    /**
     * Turns the editor's addresses into deletes, updates and inserts.
     *
     * Apart from [syncFields] because an address is not one value: an update has to write every
     * part, including the ones that are now empty. Writing only what was filled in would leave
     * a town behind from a previous address under a street that no longer has one.
     */
    private fun syncAddresses(
        ops: MutableList<ContentProviderOperation>,
        rawContactId: Long,
        before: List<PostalAddress>,
        after: List<PostalAddress>,
    ) {
        val kept = after.map(PostalAddress::trimmed).filterNot(PostalAddress::isBlank)
        val keptIds = kept.mapNotNull { it.id }.toSet()
        before.mapNotNull { it.id }.filterNot { it in keptIds }.forEach { removedId ->
            ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection("${Data._ID} = ?", arrayOf(removedId.toString()))
                .build()
        }
        kept.forEach { address ->
            val savedId = address.id
            if (savedId == null) {
                ops += postalRow(address).withValue(Data.RAW_CONTACT_ID, rawContactId).build()
            } else if (before.firstOrNull { it.id == savedId } != address) {
                ops += ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                    .withSelection("${Data._ID} = ?", arrayOf(savedId.toString()))
                    .withPostal(address)
                    .build()
            }
        }
    }

    /**
     * The E.164 form of a phone number, read with the SIM's country. Left out
     * when the number is not understood, so the provider computes its own.
     */
    private fun normalizedNumber(mimeType: String, value: String): String? =
        if (mimeType == Phone.CONTENT_ITEM_TYPE) numbers?.toE164(value) else null

    /** The rows a contact has at most one of: company and job title, website, birthday, note. */
    private fun singleRows(input: ContactInput): List<ContentProviderOperation.Builder> = buildList {
        if (input.organization.isNotBlank() || input.jobTitle.isNotBlank()) {
            add(
                dataRow(Organization.CONTENT_ITEM_TYPE)
                    .withValue(Organization.COMPANY, input.organization.trim())
                    .withValue(Organization.TITLE, input.jobTitle.trim())
                    .withValue(Organization.TYPE, Organization.TYPE_WORK),
            )
        }
        if (input.website.isNotBlank()) {
            add(dataRow(Website.CONTENT_ITEM_TYPE).withValue(Website.URL, input.website.trim()))
        }
        input.customFields
            .filter { it.name.isNotBlank() && it.value.isNotBlank() }
            .forEach { field ->
                add(
                    dataRow(GOOGLE_CUSTOM_FIELD)
                        .withValue(Data.DATA1, field.value.trim())
                        .withValue(Data.DATA2, field.name.trim()),
                )
            }
        if (input.nickname.isNotBlank()) {
            add(
                dataRow(Nickname.CONTENT_ITEM_TYPE)
                    .withValue(Nickname.NAME, input.nickname.trim())
                    .withValue(Nickname.TYPE, Nickname.TYPE_DEFAULT),
            )
        }
        if (input.birthday.isNotBlank()) {
            add(
                dataRow(Event.CONTENT_ITEM_TYPE)
                    .withValue(Event.START_DATE, input.birthday.trim())
                    .withValue(Event.TYPE, Event.TYPE_BIRTHDAY),
            )
        }
        if (input.anniversary.isNotBlank()) {
            add(
                dataRow(Event.CONTENT_ITEM_TYPE)
                    .withValue(Event.START_DATE, input.anniversary.trim())
                    .withValue(Event.TYPE, Event.TYPE_ANNIVERSARY),
            )
        }
        if (input.note.isNotBlank()) {
            add(dataRow(Note.CONTENT_ITEM_TYPE).withValue(Note.NOTE, input.note.trim()))
        }
    }

    private fun dataRow(mimeType: String): ContentProviderOperation.Builder =
        ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.MIMETYPE, mimeType)

    /** Writes, changes or removes a row the contact has at most one of. */
    private fun syncSingle(
        ops: MutableList<ContentProviderOperation>,
        rawContactId: Long,
        mimeType: String,
        existing: ContactField?,
        value: String,
        present: Boolean = value.isNotBlank(),
        extra: ContentProviderOperation.Builder.() -> Unit = {},
    ) {
        val savedId = existing?.id
        when {
            savedId == null && !present -> Unit
            savedId == null -> ops += dataRow(mimeType)
                .withValue(Data.RAW_CONTACT_ID, rawContactId)
                .withValue(Data.DATA1, value.trim())
                .apply(extra)
                .build()
            !present -> ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection("${Data._ID} = ?", arrayOf(savedId.toString()))
                .build()
            else -> ops += ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                .withSelection("${Data._ID} = ?", arrayOf(savedId.toString()))
                .withValue(Data.DATA1, value.trim())
                .apply(extra)
                .build()
        }
    }

    /** Turns the editor's list into deletes, updates and inserts against the saved rows. */
    /**
     * The default flag.
     *
     * Found by name rather than by counting: the projection above has thirteen columns and the
     * next person to add one would have had to know that the number here moves with it.
     */
    private fun superPrimary(cursor: Cursor): Boolean =
        cursor.getInt(cursor.getColumnIndexOrThrow(Data.IS_SUPER_PRIMARY)) == 1

    /**
     * The owner's own fields, as deletes, updates and inserts against the rows already there.
     *
     * Not [syncFields], which writes a value, a type and a label into DATA1, DATA2 and DATA3.
     * These rows put the value in DATA1 and the label in DATA2, and Google Contacts wants both
     * filled: a field with a name and no value, or the other way round, is dropped rather than
     * written half-made (#66).
     */
    private fun syncCustomFields(
        ops: MutableList<ContentProviderOperation>,
        rawContactId: Long,
        before: List<CustomField>,
        after: List<CustomField>,
    ) {
        val kept = after.filter { it.name.isNotBlank() && it.value.isNotBlank() }
        val keptIds = kept.mapNotNull { it.id }.toSet()
        before.mapNotNull { it.id }.filterNot { it in keptIds }.forEach { removedId ->
            ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection("${Data._ID} = ?", arrayOf(removedId.toString()))
                .build()
        }
        kept.forEach { field ->
            val savedId = field.id
            if (savedId == null) {
                ops += dataRow(GOOGLE_CUSTOM_FIELD)
                    .withValue(Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(Data.DATA1, field.value.trim())
                    .withValue(Data.DATA2, field.name.trim())
                    .build()
            } else if (before.firstOrNull { it.id == savedId } != field) {
                ops += ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                    .withSelection("${Data._ID} = ?", arrayOf(savedId.toString()))
                    .withValue(Data.DATA1, field.value.trim())
                    .withValue(Data.DATA2, field.name.trim())
                    .build()
            }
        }
    }

    private fun syncFields(
        ops: MutableList<ContentProviderOperation>,
        rawContactId: Long,
        mimeType: String,
        before: List<ContactField>,
        after: List<ContactField>,
    ) {
        val kept = after.filter { it.value.isNotBlank() }
        val keptIds = kept.mapNotNull { it.id }.toSet()
        before.mapNotNull { it.id }.filterNot { it in keptIds }.forEach { removedId ->
            ops += ContentProviderOperation.newDelete(Data.CONTENT_URI)
                .withSelection("${Data._ID} = ?", arrayOf(removedId.toString()))
                .build()
        }
        kept.forEach { field ->
            val savedId = field.id
            if (savedId == null) {
                ops += fieldRow(mimeType, field).withValue(Data.RAW_CONTACT_ID, rawContactId).build()
            } else if (before.firstOrNull { it.id == savedId }.let { it == null || it != field }) {
                ops += ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                    .withSelection("${Data._ID} = ?", arrayOf(savedId.toString()))
                    .withValue(Data.DATA1, field.value.trim())
                    .withValue(Data.DATA2, field.type)
                    .withValue(Data.DATA3, field.customLabel)
                    .withValue(Data.IS_SUPER_PRIMARY, if (field.isDefault) 1 else 0)
                    .withValue(Data.IS_PRIMARY, if (field.isDefault) 1 else 0)
                    .apply { normalizedNumber(mimeType, field.value)?.let { withValue(Phone.NORMALIZED_NUMBER, it) } }
                    .build()
            }
        }
    }

    private data class Head(
        val lookupKey: String,
        val displayName: String,
        val starred: Boolean,
        val ringtone: String?,
        val sendToVoicemail: Boolean,
    )
}

/**
 * Where an address's parts sit in the two queries that read them.
 *
 * Android numbers them DATA4 to DATA10 in the order street, post-office box, neighbourhood,
 * city, region, postcode, country. Seca keeps five of those seven; the two it does not model
 * are left alone rather than cleared, so an app that writes them keeps them.
 */
private const val POSTAL_STREET = 5
private const val POSTAL_CITY = 8
private const val POSTAL_REGION = 9
private const val POSTAL_POSTCODE = 10
private const val POSTAL_COUNTRY = 11

/** The export's own query has the lookup key wedged between DATA4 and DATA5, hence the jump. */
private const val EXPORT_STREET = 6
private const val EXPORT_CITY = 10
private const val EXPORT_REGION = 11
private const val EXPORT_POSTCODE = 12
private const val EXPORT_COUNTRY = 13

private fun displayNameOf(input: ContactInput): String =
    listOf(input.givenName.trim(), input.middleName.trim(), input.familyName.trim())
        .filter { it.isNotEmpty() }
        .joinToString(" ")

internal data class ContactRow(
    val id: Long,
    val lookupKey: String,
    val name: String,
    val starred: Boolean,
    val photoUri: String?,
    /** The name the list is ordered and indexed by; see [sortKeyOf]. */
    val sortKey: String = "",
)

internal data class PhoneRow(val contactId: Long, val number: String, val account: Place? = null)

/**
 * The name a contact is ordered and indexed by (#120, #109).
 *
 * The whole name in the order the owner asked for, and nothing else in front of it. Three
 * things went wrong without it, all reported:
 *
 * A **title** is part of the name the provider hands over, so "Dr. Hans Meier" was filed under
 * D, and a list with a dozen doctors in it had a dozen contacts under D with nothing in common.
 *
 * Only the **first word** was compared, with the other half as a tiebreaker. Somebody whose
 * given name field holds "Andreas Przesang BBK Greiz" — which is how an import leaves it —
 * then sorted after every plain "Andreas", because "Andreas" is a prefix of it. Comparing the
 * whole name puts him back between Paschold and Roßberg, where the phone's own list has him.
 *
 * And the **index letter** was taken from the display name, which starts with the given name
 * whatever the ordering: a list sorted by surname showed its letters as L, S, H, J, A, Y.
 * Taking it from this key instead is what makes the alphabet down the side an alphabet again.
 */
internal fun sortKeyOf(given: String, family: String, display: String, order: NameOrder): String {
    val parts = if (order == NameOrder.GivenName) listOf(given, family) else listOf(family, given)
    return parts.filter { it.isNotBlank() }.joinToString(" ").ifBlank { display }
}

/** Orders rows by [sortKeyOf], and keeps the key on each row so the list can be indexed by it. */
internal fun ordered(
    rows: List<ContactRow>,
    order: NameOrder,
    names: Map<Long, Pair<String, String>>,
): List<ContactRow> = rows
    .map { row ->
        val (given, family) = names[row.id] ?: ("" to "")
        row.copy(sortKey = sortKeyOf(given, family, row.name, order))
    }
    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortKey })

/**
 * Attaches each contact's numbers, dropping the same number written twice.
 *
 * The same line, not the same string. A contact known by two accounts is one card with both
 * accounts' rows in it, and nothing makes them agree on a format: Google holds
 * "+33 7 43 72 27 39" where Telegram holds "07 43 72 27 39". Those are the same line and the
 * same nine digits, and they used to come out as two entries that looked identical on screen,
 * because both are formatted the same way before anybody sees them.
 *
 * A user with 625 contacts counted those and could not work out what he had done wrong. He had
 * done nothing wrong (#74).
 *
 * The first spelling wins, which is the one the provider sorted first: the super-primary
 * number, then whatever order it gave. Comparing by the last nine digits is [PhoneNumber.matches],
 * the same rule used to recognise a caller, so a card and an incoming call cannot disagree.
 */
internal fun groupContacts(
    contacts: List<ContactRow>,
    phones: List<PhoneRow>,
    nicknames: Map<Long, String> = emptyMap(),
    organizations: Map<Long, String> = emptyMap(),
): List<SecaContact> {
    val numbersByContact = phones.groupBy(PhoneRow::contactId, PhoneRow::number)
    return contacts.map { row ->
        SecaContact(
            id = row.id,
            displayName = row.name,
            phoneNumbers = numbersByContact[row.id].orEmpty()
                .map(::PhoneNumber)
                .distinctLines(),
            isFavorite = row.starred,
            photoUri = row.photoUri,
            organization = organizations[row.id],
            lookupKey = row.lookupKey,
            nickname = nicknames[row.id].orEmpty(),
            sortKey = row.sortKey.ifBlank { row.name },
        )
    }
}

/**
 * One entry per line, keeping the first spelling of each.
 *
 * Not `distinctBy`: there is no key that makes a national and an international form equal
 * without deciding a country first, and the country is the thing that is not known here.
 * Nine digits at a time is quadratic, and a card with more than a handful of numbers does not
 * exist.
 */
private fun List<PhoneNumber>.distinctLines(): List<PhoneNumber> {
    val kept = mutableListOf<PhoneNumber>()
    forEach { number -> if (kept.none { it.matches(number) }) kept += number }
    return kept
}

/**
 * The phone's contacts provider refused to write a contact.
 *
 * [message] is what it said, when it said anything: there is no catalogue of reasons a provider
 * can refuse, and a phone maker is free to add its own, so the words are carried to the screen
 * rather than translated into a guess.
 */
class ContactWriteException(message: String) : Exception(message)

/**
 * One place a contact can be kept: an account, by type and name.
 *
 * Both null means the phone itself, with no account behind it - a contact that syncs
 * nowhere and leaves with no one.
 */
/**
 * Which half of a name the list is ordered by.
 *
 * Seca used to pass `SORT_KEY_PRIMARY` and leave it at that, which quietly follows a setting
 * buried in the phone's own contacts app. Two people with the same contacts therefore got
 * different orders and neither could say why: one wrote in saying the sort by surname suited
 * him, on a phone where this code sorts by given name. So it is asked for rather than
 * inherited.
 */
enum class NameOrder { GivenName, FamilyName }

data class Place(val type: String?, val name: String?) {

    /** Kept on the phone and nowhere else. */
    val onPhoneOnly: Boolean get() = type.isNullOrEmpty()
}

/**
 * The places a new contact is offered to, in order, until one is accepted.
 *
 * 1. [chosen], the account the phone names for new contacts when that is a cloud or SIM account.
 *    From Android 16 the owner picks this in the phone's settings, and an app that ignores it
 *    writes a contact where the owner did not ask for it — or is refused outright, which is what
 *    a Pixel on Android 17 does when its choice names a cloud account.
 * 2. No account columns at all. Android saves such a contact wherever the owner's choice points,
 *    so this covers "on this phone" without naming it, and it is the only form phones before
 *    Android 16 were ever asked to understand.
 * 3. The columns set to nothing. How a device-only contact was written before that choice
 *    existed, kept because some providers still want exactly that.
 *
 * Nothing further is tried: guessing an account from where the other contacts live would put a
 * contact in a syncing account the owner did not choose, and a refusal said out loud is better
 * than that.
 */
internal fun placesToTry(chosen: Place?): List<Place?> =
    listOfNotNull(chosen) + listOf(null, Place(null, null))
