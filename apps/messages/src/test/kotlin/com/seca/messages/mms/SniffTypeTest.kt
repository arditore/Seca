package com.seca.messages.mms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Telling what a file is from its first bytes, for putting right the parts that were stored
 * under the wrong name (#72).
 *
 * This decides whether to overwrite what a message says about itself, so the tests that
 * matter are the ones where it refuses to decide.
 */
class SniffTypeTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `the pictures a phone actually sends`() {
        assertEquals("image/jpeg", sniffType(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10)))
        assertEquals("image/png", sniffType(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2)))
        assertEquals("image/gif", sniffType(bytes(0x47, 0x49, 0x46, 0x38, 0x39, 0x61)))
        assertEquals("image/bmp", sniffType(bytes(0x42, 0x4D, 1, 2, 3)))
    }

    @Test
    fun `a webp needs both halves of its signature`() {
        val webp = bytes(0x52, 0x49, 0x46, 0x46, 1, 2, 3, 4, 0x57, 0x45, 0x42, 0x50)
        assertEquals("image/webp", sniffType(webp))
        // RIFF alone is a wave file as easily as a picture: not decided.
        assertNull(sniffType(bytes(0x52, 0x49, 0x46, 0x46, 1, 2, 3, 4, 0x57, 0x41, 0x56, 0x45)))
    }

    @Test
    fun `a video by its brand`() {
        val mp4 = bytes(0, 0, 0, 0x18) + "ftypmp42".toByteArray()
        val gp3 = bytes(0, 0, 0, 0x18) + "ftyp3gp4".toByteArray()

        assertEquals("video/mp4", sniffType(mp4))
        assertEquals("video/3gpp", sniffType(gp3))
    }

    @Test
    fun `sound and documents`() {
        assertEquals("audio/ogg", sniffType("OggS".toByteArray() + bytes(0, 2)))
        assertEquals("application/pdf", sniffType("%PDF-1.7".toByteArray()))
    }

    @Test
    fun `a contact card is left for what it says it is`() {
        assertNull(sniffType("BEGIN:VCARD\r\n".toByteArray()))
    }

    @Test
    fun `nothing certain, nothing claimed`() {
        assertNull(sniffType(ByteArray(0)))
        assertNull(sniffType(bytes(0xFF)))
        assertNull(sniffType("Bonjour, tu viens ce soir ?".toByteArray()))
        assertNull(sniffType(bytes(0x00, 0x01, 0x02, 0x03, 0x04, 0x05)))
    }
}
