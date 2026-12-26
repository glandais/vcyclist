package io.github.glandais.engine.gpx

import kotlin.test.Test
import kotlin.test.assertEquals

class GpxTextTest {
    private fun gpx(
        name: String,
        encoding: String? = null,
    ): String {
        val prolog = if (encoding == null) "" else "<?xml version=\"1.0\" encoding=\"$encoding\"?>"
        return "$prolog<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\"><metadata><name>$name</name></metadata></gpx>"
    }

    private fun latin1(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }

    private fun utf16(
        text: String,
        bigEndian: Boolean,
    ): ByteArray =
        ByteArray(text.length * 2) { i ->
            val code = text[i / 2].code
            (if ((i % 2 == 0) == bigEndian) code shr 8 else code).toByte()
        }

    @Test
    fun validUtf8WinsOverTheDeclaration() {
        for (encoding in listOf(null, "UTF-8", "ISO-8859-1")) {
            val text = gpx("Col d'Èze €", encoding)
            assertEquals(text, GpxText.decode(text.encodeToByteArray()), "$encoding")
        }
    }

    @Test
    fun latinBytesKeepTheirAccents() {
        for (encoding in listOf(null, "UTF-8", "ISO-8859-1", "windows-1252", "ISO-8859-15")) {
            val text = gpx("Col d'Èze été", encoding)
            assertEquals(text, GpxText.decode(latin1(text)), "$encoding")
        }
        // The euro sign has its own byte in each of the two.
        assertEquals(gpx("5 €", "windows-1252"), GpxText.decode(latin1(gpx("5 " + Char(0x80), "windows-1252"))))
        assertEquals(gpx("5 €", "ISO-8859-15"), GpxText.decode(latin1(gpx("5 " + Char(0xA4), "ISO-8859-15"))))
    }

    @Test
    fun utf16IsRecognisedWithAndWithoutItsMark() {
        val text = gpx("Col d'Èze été", "UTF-16")
        for (bigEndian in listOf(true, false)) {
            assertEquals(text, GpxText.decode(utf16(text, bigEndian)))
            assertEquals(text, GpxText.decode(utf16(Char(0xFEFF) + text, bigEndian)))
        }
    }

    /** One bad byte in a UTF-8 file must not turn all its other accents into two characters each. */
    @Test
    fun oneBadByteDoesNotMakeAFileLatin() {
        val bytes = "été ".encodeToByteArray() + 0xE9.toByte()
        assertEquals("été " + Char(0xFFFD), GpxText.decode(bytes))
    }

    @Test
    fun parserTakesBytes() {
        assertEquals("Col d'Èze été", GpxParser.parse(latin1(gpx("Col d'Èze été", "ISO-8859-1"))).name)
    }
}
