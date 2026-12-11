package com.seca.core.model

/** A contact as Seca understands it, independent of any storage concern. */
data class SecaContact(
    val id: Long,
    val displayName: String,
    val phoneNumbers: List<PhoneNumber>,
    val isFavorite: Boolean,
    val photoUri: String?,
    /** The provider's stable key: unlike [id], it survives contacts being re-aggregated. */
    val lookupKey: String = "",
    /** What they are actually called, searched like the name itself; empty for most (#57). */
    val nickname: String = "",
    /** Company or organization name, searched like the name itself. */
    val organization: String? = null,
    /**
     * The name this contact is listed under: the whole name in the order the owner chose,
     * without the title in front of it (#120). Empty where nothing read it, and then the
     * display name stands in.
     */
    val sortKey: String = "",
) {
    /** Up to two letters used when no photo is available. */
    val initials: String
        get() = initialsOf(displayName)
}

private val Whitespace = Regex("\\s+")

/** Up to two letters taken from the first words of [name], for avatars. */
fun initialsOf(name: String): String = name
    .split(Whitespace)
    .mapNotNull { word -> word.firstOrNull { it.isLetter() } }
    .take(2)
    .joinToString("")
    .uppercase()
