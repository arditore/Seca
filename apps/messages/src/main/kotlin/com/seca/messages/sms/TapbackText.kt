package com.seca.messages.sms

/** A reaction somebody sent as a sentence, and the message they meant it for. */
internal data class Tapback(val emoji: String, val quoted: String, val removed: Boolean)

/**
 * The reactions an iPhone sends as text, read back into reactions (#115).
 *
 * An iPhone shows a reaction as a little symbol stuck to a bubble. When the other phone is not
 * an iPhone there is nothing to stick it to, so it is sent as an ordinary text message:
 * `Loved “see you at five”`. Several of those in a row turn a conversation into a transcript
 * of somebody agreeing with themselves, and the message they refer to is three screens up.
 *
 * So they are read: the sentence names a feeling and quotes the message, and both are taken
 * out of it. What is left is put on the bubble it belongs to, the way a reaction is shown
 * everywhere else, and the sentence itself is not shown twice.
 *
 * **In English and in whatever emoji the sender picked.** The sentence is written in the
 * sender's own language, and iOS has a different wording for each one. English and the
 * newer `Reacted 🎉 to …` are read here; a reaction in another language stays a message,
 * which is what it was before. That is the honest half-measure: a wrong guess would hide a
 * real sentence somebody wrote.
 *
 * The quotation marks are the curly ones iOS actually sends, and the straight ones, since a
 * carrier or a gateway may have changed them on the way.
 */
internal object TapbackText {

    fun of(body: String): Tapback? {
        val text = body.trim()
        if (text.length > LONGEST) return null
        REACTED.find(text)?.let { match ->
            val emoji = match.groupValues[1].trim()
            val quoted = match.groupValues[2]
            if (emoji.isNotEmpty() && quoted.isNotBlank()) return Tapback(emoji, quoted, removed = false)
        }
        NAMED.forEach { (pattern, emoji) ->
            pattern.find(text)?.let { match ->
                val quoted = match.groupValues[1]
                if (quoted.isNotBlank()) return Tapback(emoji, quoted, removed = false)
            }
        }
        REMOVED.find(text)?.let { match ->
            val quoted = match.groupValues[1]
            if (quoted.isNotBlank()) return Tapback("", quoted, removed = true)
        }
        return null
    }

    /** Both kinds of quotation mark, because only one of them survives some gateways. */
    private const val QUOTED = "[“\"](.+)[”\"]"

    /** `Reacted 🎉 to “…”`, which is what a recent iPhone sends for anything but the six. */
    private val REACTED = Regex("""^Reacted\s+(.+?)\s+to\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL)

    /** The six an iPhone has always had, in the words it writes them. */
    private val NAMED = listOf(
        Regex("""^Loved\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL) to "❤️",
        Regex("""^Liked\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL) to "👍",
        Regex("""^Disliked\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL) to "👎",
        Regex("""^Laughed at\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL) to "😂",
        Regex("""^Emphasized\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL) to "‼️",
        Regex("""^Questioned\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL) to "❓",
    )

    /** Taking one back: "Removed a heart from “…”", and the same for the others. */
    private val REMOVED = Regex("""^Removed (?:a|an) \w+ from\s+$QUOTED$""", RegexOption.DOT_MATCHES_ALL)

    /**
     * Longer than this and it is not a reaction.
     *
     * A reaction quotes the message it answers, and iOS cuts a long one short, so the sentence
     * stays short. The cap is what stops a message that happens to begin with "Loved" from
     * swallowing a paragraph.
     */
    private const val LONGEST = 500
}

/**
 * Puts the reactions an iPhone sent as sentences back onto the messages they belong to (#115).
 *
 * The sentence quotes the message, so the message is found by what it says: the latest one
 * before it with that text. Found, the reaction goes on that bubble and the sentence is not
 * shown; not found — the message was deleted, or came from before this conversation was on
 * this phone — the sentence stays exactly as it arrived, because the alternative is a message
 * disappearing with nothing to show for it.
 *
 * Only what arrives counts: a reaction this phone sent is already its own.
 */
internal fun foldTapbacks(messages: List<Message>): List<Message> {
    if (messages.none { !it.outgoing && TapbackText.of(it.body) != null }) return messages
    val kept = messages.toMutableList()
    val reactions = messages.withIndex().filter { (_, message) ->
        !message.outgoing && TapbackText.of(message.body) != null
    }
    val dropped = mutableSetOf<Int>()
    reactions.forEach { (index, message) ->
        val tapback = TapbackText.of(message.body) ?: return@forEach
        val target = (index - 1 downTo 0).firstOrNull { earlier ->
            earlier !in dropped && kept[earlier].body.trim() == tapback.quoted.trim()
        } ?: return@forEach
        kept[target] = kept[target].copy(theirReaction = tapback.emoji.takeIf { !tapback.removed })
        dropped += index
    }
    return kept.filterIndexed { index, _ -> index !in dropped }
}
