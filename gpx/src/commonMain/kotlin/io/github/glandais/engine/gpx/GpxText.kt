package io.github.glandais.engine.gpx

/**
 * From the bytes of a GPX file to its text.
 *
 * XML is UTF-8 unless it says otherwise, and some exporters do say otherwise, or say UTF-8 and
 * write Latin-1. Decoding everything as UTF-8 turned each accent of those files into U+FFFD.
 */
object GpxText {
    /**
     * The text of [bytes], by the first rule that applies:
     *
     * 1. UTF-16, when a byte-order mark or a first `<` on two bytes says so;
     * 2. UTF-8, when the bytes are valid UTF-8, whatever the declaration says;
     * 3. windows-1252 (a superset of ISO-8859-1) or ISO-8859-15, when the declaration names a
     *    Latin encoding, or when the file has no valid multi-byte UTF-8 sequence at all;
     * 4. UTF-8 with U+FFFD in place of the invalid bytes.
     *
     * A leading UTF-8 byte-order mark is kept, for [GpxXmlRepair] to remove and report.
     */
    fun decode(bytes: ByteArray): String {
        utf16(bytes)?.let { return it }
        try {
            return bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            // Not UTF-8, or not entirely.
        }
        val declared = declaredEncoding(bytes)
        return when {
            declared in LATIN_9 -> singleByte(bytes) { LATIN_9_CODES[it] ?: it }
            declared in LATIN_1 || !hasMultiByteSequence(bytes) -> singleByte(bytes, ::windows1252)
            else -> bytes.decodeToString()
        }
    }

    private fun utf16(bytes: ByteArray): String? {
        if (bytes.size < 2) return null
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        val mark = (first == 0xFE && second == 0xFF) || (first == 0xFF && second == 0xFE)
        val bigEndian =
            when {
                mark -> first == 0xFE
                first == 0 && second == '<'.code -> true
                first == '<'.code && second == 0 -> false
                else -> return null
            }
        val start = if (mark) 2 else 0
        val chars =
            CharArray((bytes.size - start) / 2) { i ->
                val a = bytes[start + 2 * i].toInt() and 0xFF
                val b = bytes[start + 2 * i + 1].toInt() and 0xFF
                Char(if (bigEndian) (a shl 8) or b else (b shl 8) or a)
            }
        return chars.concatToString()
    }

    /** The `encoding` of the XML declaration, lowercase, or `null`. */
    private fun declaredEncoding(bytes: ByteArray): String? {
        val head = singleByte(bytes.copyOf(minOf(bytes.size, DECLARATION_LENGTH))) { it }
        if (!head.startsWith("<?xml")) return null
        return ENCODING
            .find(head.substringBefore("?>"))
            ?.groupValues
            ?.get(1)
            ?.lowercase()
    }

    private fun hasMultiByteSequence(bytes: ByteArray): Boolean {
        var i = 0
        while (i < bytes.size) {
            val continuation =
                when (bytes[i].toInt() and 0xFF) {
                    in 0xC2..0xDF -> 1
                    in 0xE0..0xEF -> 2
                    in 0xF0..0xF4 -> 3
                    else -> 0
                }
            if (continuation > 0 &&
                i + continuation < bytes.size &&
                (1..continuation).all { bytes[i + it].toInt() and 0xC0 == 0x80 }
            ) {
                return true
            }
            i++
        }
        return false
    }

    private inline fun singleByte(
        bytes: ByteArray,
        code: (Int) -> Int,
    ): String {
        val chars = CharArray(bytes.size)
        for (i in bytes.indices) chars[i] = Char(code(bytes[i].toInt() and 0xFF))
        return chars.concatToString()
    }

    private fun windows1252(byte: Int): Int = if (byte in 0x80..0x9F) WINDOWS_1252_CODES[byte - 0x80] else byte

    private const val DECLARATION_LENGTH = 200

    private val ENCODING = Regex("""encoding\s*=\s*["']([^"']+)["']""")

    private val LATIN_1 = setOf("iso-8859-1", "iso8859-1", "iso_8859-1", "latin1", "windows-1252", "cp1252", "us-ascii", "ascii")

    private val LATIN_9 = setOf("iso-8859-15", "iso8859-15", "iso_8859-15", "latin9")

    /** Code points of the bytes 0x80 to 0x9F; the five unassigned ones become U+FFFD. */
    private val WINDOWS_1252_CODES =
        intArrayOf(
            0x20AC,
            0xFFFD,
            0x201A,
            0x0192,
            0x201E,
            0x2026,
            0x2020,
            0x2021,
            0x02C6,
            0x2030,
            0x0160,
            0x2039,
            0x0152,
            0xFFFD,
            0x017D,
            0xFFFD,
            0xFFFD,
            0x2018,
            0x2019,
            0x201C,
            0x201D,
            0x2022,
            0x2013,
            0x2014,
            0x02DC,
            0x2122,
            0x0161,
            0x203A,
            0x0153,
            0xFFFD,
            0x017E,
            0x0178,
        )

    /** Where ISO-8859-15 differs from ISO-8859-1. */
    private val LATIN_9_CODES =
        mapOf(
            0xA4 to 0x20AC,
            0xA6 to 0x0160,
            0xA8 to 0x0161,
            0xB4 to 0x017D,
            0xB8 to 0x017E,
            0xBC to 0x0152,
            0xBD to 0x0153,
            0xBE to 0x0178,
        )
}
