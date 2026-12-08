package com.seca.messages.mms

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony.Mms
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What a file actually is, from the first bytes of it.
 *
 * Only the formats that can be told apart beyond doubt. Anything else returns null and is
 * left exactly as it was: this decides whether to overwrite what a message says about itself,
 * and a guess there is worse than the mistake it would be correcting.
 */
internal fun sniffType(head: ByteArray): String? {
    fun starts(vararg bytes: Int): Boolean =
        head.size >= bytes.size && bytes.withIndex().all { (i, b) -> head[i] == b.toByte() }

    return when {
        starts(0xFF, 0xD8, 0xFF) -> "image/jpeg"
        starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
        starts(0x47, 0x49, 0x46, 0x38) -> "image/gif"
        starts(0x52, 0x49, 0x46, 0x46) && head.size >= 12 &&
            String(head, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        starts(0x42, 0x4D) -> "image/bmp"
        head.size >= 12 && String(head, 4, 4, Charsets.US_ASCII) == "ftyp" ->
            if (String(head, 8, 3, Charsets.US_ASCII) == "3gp") "video/3gpp" else "video/mp4"
        starts(0x4F, 0x67, 0x67, 0x53) -> "audio/ogg"
        starts(0x25, 0x50, 0x44, 0x46) -> "application/pdf"
        else -> null
    }
}

/**
 * Puts right the multimedia parts that were stored under the wrong name (#72).
 *
 * The table that reads a part's type was three places out, so a photograph announced by its
 * number arrived labelled `text/x-vCard`. The parser is fixed, but a message that arrived
 * before the fix is already written into Android's store with that label on it, and nothing
 * about reading the store again changes what is in it: the photograph stays a file nothing
 * will open, and tapping it offers whichever app will take anything.
 *
 * So the ones already received are read once and put right. A part is only touched when its
 * first bytes say, beyond doubt, that it is something other than what it claims to be. The
 * bytes themselves are never altered and nothing is deleted; only the line saying what they
 * are. Run once, quietly, the first time the app starts with this in it.
 */
internal object MmsRepair {

    suspend fun putRightOnce(context: Context) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DONE, false)) return@withContext
        val mended = runCatching { putRight(context) }.getOrElse {
            Log.w(LOG_TAG, "the parts could not be read", it)
            -1
        }
        // Marked done even when nothing was found, and even when the store refused: this is a
        // one-off for messages that arrived before the fix, not a thing to do every morning.
        prefs.edit { putBoolean(KEY_DONE, true) }
        if (mended > 0) Log.i(LOG_TAG, "put right: $mended")
    }

    /** Returns how many parts were given their real type. Visible for the test. */
    internal fun putRight(context: Context): Int {
        val parts = "${Mms.CONTENT_URI}/part".toUri()
        val wrong = mutableMapOf<Long, String>()
        context.contentResolver.query(parts, arrayOf("_id", "ct"), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val claimed = cursor.getString(1).orEmpty()
                // Text is kept in a column rather than in a file, and a part that really is
                // text has nothing to sniff; the ones worth looking at carry bytes.
                if (claimed.equals("text/plain", ignoreCase = true)) continue
                val real = typeOf(context, partAt(id)) ?: continue
                if (!real.equals(claimed, ignoreCase = true)) wrong[id] = real
            }
        }
        wrong.forEach { (id, real) ->
            runCatching {
                context.contentResolver.update(partAt(id), ContentValues().apply { put("ct", real) }, null, null)
            }.onFailure { Log.w(LOG_TAG, "part $id could not be put right", it) }
        }
        return wrong.size
    }

    private fun partAt(id: Long): Uri = "${Mms.CONTENT_URI}/part/$id".toUri()

    private fun typeOf(context: Context, part: Uri): String? = runCatching {
        context.contentResolver.openInputStream(part)?.use { stream ->
            val head = ByteArray(HEAD)
            val read = stream.read(head)
            if (read <= 0) null else sniffType(head.copyOf(read))
        }
    }.getOrNull()

    /** Enough for every signature above, and short enough to read a thousand of them. */
    private const val HEAD = 16

    private const val PREFS = "seca_mms_repair"
    private const val KEY_DONE = "parts_put_right"
    private const val LOG_TAG = "SecaMms"
}
