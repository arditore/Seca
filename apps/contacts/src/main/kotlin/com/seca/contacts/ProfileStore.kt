package com.seca.contacts

import android.content.Context
import androidx.core.content.edit
import com.seca.core.contacts.NameOrder
import com.seca.core.contacts.Place
import com.seca.core.contacts.SharedProfilesContract
import com.seca.core.design.SecaAvatarShape
import com.seca.core.design.SecaPaletteSpec
import com.seca.core.design.secaPaletteOf
import com.seca.core.design.stored
import com.seca.core.model.Profile
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Seca's own contact categories ("profiles") and preferences.
 *
 * Kept in this app's private storage, on the device only. Other apps on the
 * phone cannot see which profile a contact belongs to; the Seca apps signed
 * with the same key read them through [ProfilesProvider], and every change is
 * announced so they refresh. Assignments are keyed by the contact's lookup
 * key, which survives the provider re-aggregating contacts, unlike its row id.
 */
class ProfileStore(context: Context) {

    private val prefs = context.getSharedPreferences("seca_contacts", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    /** Principal first, then the profiles the user created, in creation order. */
    fun profiles(): List<Profile> = listOf(Principal) + customProfiles()

    fun addProfile(name: String): Profile {
        val profile = Profile(id = UUID.randomUUID().toString(), name = name.trim())
        saveCustomProfiles(customProfiles() + profile)
        return profile
    }

    /** Puts back a profile from a backup, keeping its id so that its contacts find it again. */
    fun restoreProfile(profile: Profile) {
        if (profile.id == Principal.id || profile.id == ALL || customProfiles().any { it.id == profile.id }) return
        saveCustomProfiles(customProfiles() + profile)
    }

    fun renameProfile(id: String, name: String) {
        saveCustomProfiles(customProfiles().map { if (it.id == id) it.copy(name = name.trim()) else it })
    }

    /** Removes a profile; its contacts fall back to Principal. No contact is deleted. */
    fun deleteProfile(id: String) {
        saveCustomProfiles(customProfiles().filterNot { it.id == id })
        saveAssignments(assignments().filterValues { it != id })
        // A profile that stood for an address book stops standing for it; the book is
        // untouched, as it always was (#44).
        setBacking(id, null)
        if (currentProfileId() == id) setCurrentProfile(Principal.id)
    }

    fun assignments(): Map<String, String> {
        val json = prefs.getString(KEY_ASSIGNMENTS, null)?.let { JSONObject(it) } ?: return emptyMap()
        return json.keys().asSequence().associateWith { json.getString(it) }
    }

    fun assign(lookupKey: String, profileId: String) {
        if (lookupKey.isEmpty()) return
        val updated = assignments().toMutableMap()
        if (profileId == Principal.id) updated.remove(lookupKey) else updated[lookupKey] = profileId
        saveAssignments(updated)
    }

    /**
     * Which address book a profile stands for, where it stands for one (#44).
     *
     * A profile backed by a book takes its members from the book rather than from anybody's
     * filing. Kept as a map from profile id to the account, written as its type and name with
     * a tab between them, since neither may contain one.
     */
    fun backing(): Map<String, Place> {
        val json = prefs.getString(KEY_BACKING, null)?.let { JSONObject(it) } ?: return emptyMap()
        return json.keys().asSequence().mapNotNull { id ->
            val parts = json.getString(id).split(SEPARATOR)
            if (parts.size != 2) null else id to Place(parts[0].ifEmpty { null }, parts[1].ifEmpty { null })
        }.toMap()
    }

    fun setBacking(profileId: String, place: Place?) {
        val updated = backing().toMutableMap()
        if (place == null) updated.remove(profileId) else updated[profileId] = place
        val json = JSONObject()
        updated.forEach { (id, book) -> json.put(id, "${book.type.orEmpty()}$SEPARATOR${book.name.orEmpty()}") }
        prefs.edit { putString(KEY_BACKING, json.toString()) }
        announceChange()
    }

    /** Replaces every assignment at once, announcing a single change: for a backup being restored. */
    fun assignAll(assignments: Map<String, String>) {
        saveAssignments(assignments.filter { (key, profileId) -> key.isNotEmpty() && profileId != Principal.id })
    }

    /** [ALL] until the owner picks a profile: the list opens on every contact. */
    fun currentProfileId(): String = prefs.getString(KEY_CURRENT, null) ?: ALL

    fun setCurrentProfile(id: String) {
        prefs.edit { putString(KEY_CURRENT, id) }
    }

    /** Null, the default, means the wallpaper colours. */
    fun palette(): SecaPaletteSpec? = secaPaletteOf(prefs.getString(KEY_PALETTE, null))

    fun setPalette(palette: SecaPaletteSpec?) {
        prefs.edit {
            if (palette == null) remove(KEY_PALETTE) else putString(KEY_PALETTE, palette.stored())
        }
        announceChange()
    }

    /**
     * The shape every face is cut to, or null for a different one per person (#25).
     *
     * Null is the default and stays the default: the playful shapes are what the suite looks
     * like. Somebody who wants one shape for all of them says so.
     */
    fun avatarShape(): SecaAvatarShape? {
        val name = prefs.getString(KEY_AVATAR_SHAPE, null) ?: return null
        return SecaAvatarShape.entries.firstOrNull { it.name == name }
    }

    fun setAvatarShape(shape: SecaAvatarShape?) {
        prefs.edit {
            if (shape == null) remove(KEY_AVATAR_SHAPE) else putString(KEY_AVATAR_SHAPE, shape.name)
        }
        announceChange()
    }

    /** Whether each person gets a colour of their own rather than their profile's (#52). */
    fun colourPerPerson(): Boolean = prefs.getBoolean(KEY_COLOUR_PER_PERSON, false)

    /**
     * Which half of a name the list is ordered by, asked for rather than inherited.
     *
     * Android's own sort keys follow a setting buried in the phone's contacts app, so the
     * same code sorted by given name on one phone and by surname on another and nobody could
     * say why. The halves of the name are read and ordered here instead, so this means what
     * it says everywhere.
     *
     * Given name is the default because it is what most of these phones were already doing;
     * a setting arriving in an update should not reorder somebody's address book unasked.
     */
    fun nameOrder(): NameOrder =
        if (prefs.getBoolean(KEY_BY_GIVEN_NAME, true)) NameOrder.GivenName else NameOrder.FamilyName

    fun setNameOrder(order: NameOrder) {
        prefs.edit { putBoolean(KEY_BY_GIVEN_NAME, order == NameOrder.GivenName) }
    }

    fun setColourPerPerson(on: Boolean) {
        prefs.edit { putBoolean(KEY_COLOUR_PER_PERSON, on) }
        announceChange()
    }

    /** The calendar every Seca app writes its dates in, by name; null for the phone's own (#83). */
    fun calendar(): String? = prefs.getString(KEY_CALENDAR, null)

    fun setCalendar(calendar: String?) {
        prefs.edit {
            if (calendar == null) remove(KEY_CALENDAR) else putString(KEY_CALENDAR, calendar)
        }
        announceChange()
    }

    /** A shape chosen for one contact, which outranks the one chosen for everybody. */
    fun shapes(): Map<String, String> {
        val json = prefs.getString(KEY_SHAPES, null)?.let { JSONObject(it) } ?: return emptyMap()
        return json.keys().asSequence().associateWith { json.getString(it) }
    }

    fun setShapeFor(lookupKey: String, shape: SecaAvatarShape?) {
        val kept = shapes().toMutableMap()
        if (shape == null) kept.remove(lookupKey) else kept[lookupKey] = shape.name
        prefs.edit { putString(KEY_SHAPES, JSONObject(kept.toMap<String, Any?>()).toString()) }
        announceChange()
    }

    /**
     * The order the favourites stand in, as lookup keys.
     *
     * Empty until somebody arranges one, and alphabetical until then: a default nobody chose
     * should be the one they would have chosen. A favourite that is not in the list — newly
     * starred, or starred on another phone — goes after the ones that are, in its usual place,
     * rather than nowhere.
     */
    fun favoriteOrder(): List<String> {
        val json = prefs.getString(KEY_FAVORITE_ORDER, null)?.let { JSONArray(it) } ?: return emptyList()
        return (0 until json.length()).map { json.getString(it) }
    }

    fun setFavoriteOrder(lookupKeys: List<String>) {
        prefs.edit { putString(KEY_FAVORITE_ORDER, JSONArray(lookupKeys).toString()) }
        announceChange()
    }

    /** Whether the dark theme goes down to black. Off by default: Material's own dark theme. */
    fun black(): Boolean = prefs.getBoolean(KEY_BLACK, false)

    /** Whether the owner's own card sits at the top of the list. Shown unless they say otherwise. */
    fun showMyCard(): Boolean = prefs.getBoolean(KEY_MY_CARD, true)

    fun setShowMyCard(show: Boolean) {
        prefs.edit { putBoolean(KEY_MY_CARD, show) }
    }

    /** Whether the list shows names alone, for a screen others can see (#126). Off by default. */
    fun hideNumbers(): Boolean = prefs.getBoolean(KEY_HIDE_NUMBERS, false)

    fun setHideNumbers(hide: Boolean) {
        prefs.edit { putBoolean(KEY_HIDE_NUMBERS, hide) }
    }

    fun setBlack(black: Boolean) {
        prefs.edit { putBoolean(KEY_BLACK, black) }
        announceChange()
    }

    private fun customProfiles(): List<Profile> {
        val json = prefs.getString(KEY_PROFILES, null)?.let { JSONArray(it) } ?: return emptyList()
        return (0 until json.length()).map { index ->
            val item = json.getJSONObject(index)
            Profile(id = item.getString("id"), name = item.getString("name"))
        }
    }

    private fun saveCustomProfiles(profiles: List<Profile>) {
        val json = JSONArray()
        profiles.forEach { json.put(JSONObject().put("id", it.id).put("name", it.name)) }
        prefs.edit { putString(KEY_PROFILES, json.toString()) }
        announceChange()
    }

    private fun saveAssignments(assignments: Map<String, String>) {
        prefs.edit { putString(KEY_ASSIGNMENTS, JSONObject(assignments).toString()) }
        announceChange()
    }

    /** Tells Seca Phone and Seca Messages to read the profiles again. */
    private fun announceChange() {
        resolver.notifyChange(SharedProfilesContract.BASE_URI, null)
    }

    companion object {
        /** Not a profile: the choice that shows every contact, whatever their profile. */
        const val ALL = "all"

        val Principal = Profile.Principal
        private const val KEY_PROFILES = "profiles"
        private const val KEY_ASSIGNMENTS = "assignments"
        private const val KEY_CURRENT = "current_profile"
        private const val KEY_AVATAR_SHAPE = "avatar_shape"
        private const val KEY_COLOUR_PER_PERSON = "colour_per_person"
        private const val KEY_CALENDAR = "calendar"
        private const val KEY_BACKING = "profile_backing"

        /** Between an account’s type and its name: a tab, which neither of them may contain. */
        private const val SEPARATOR = "	"
        private const val KEY_BY_GIVEN_NAME = "sort_by_given_name"
        private const val KEY_SHAPES = "avatar_shapes"
        private const val KEY_FAVORITE_ORDER = "favorite_order"
        private const val KEY_PALETTE = "palette"
        private const val KEY_BLACK = "black_theme"
        private const val KEY_MY_CARD = "show_my_card"
        private const val KEY_HIDE_NUMBERS = "hide_numbers"
    }
}
