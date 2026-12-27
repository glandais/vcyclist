package io.github.glandais.engine.gpx

/**
 * Result of [GpxXmlRepair.repairVerbose] : the (possibly) repaired XML, plus a human-readable
 * trace of every repair actually applied (empty when the input needed nothing).
 */
data class RepairResult(
    val xml: String,
    val repairs: List<String>,
)

/**
 * Cleans up raw GPX XML text **before** parsing, to rescue files produced by approximate GPS
 * devices or exporters. Every repair is independent and a no-op on an already-valid document:
 * `repair(validXml) == validXml` and `repair(repair(x)) == repair(x)` both hold.
 *
 * One repair is deliberately **absent**: fixing a wrong-charset decoding needs the raw bytes, which
 * is the job of [GpxText.decode]. This object takes an already-decoded [String] — by the time we see it, a wrong-charset decode has already
 * lost information (invalid UTF-8 byte sequences become `U+FFFD` in a strict decoder) and cannot
 * be reconstructed from the String alone. Attempting the same trick at the String level (checking whether every char fits in a
 * byte, then re-decoding as UTF-8) was considered and rejected : it risks silently corrupting a
 * *correctly* decoded file whose accented Latin-1 characters happen to align into a
 * syntactically valid UTF-8 sequence — a false positive with no error message, which is worse
 * than the status quo. See the g04 task's "Résultat" section for the full inventory this
 * decision is based on.
 *
 * What *does* work on a String-based API: declaring on the root the namespace prefixes used without
 * a declaration, and recombining a UTF-16 surrogate pair written as two adjacent numeric character references
 * (`&#55358;&#56600;`) into the single supplementary-plane reference XML 1.0 actually allows.
 * The other two repairs below are new, chosen from the task's own "attendus typiques" list —
 * they target exactly the malformed-device-export symptoms this task exists for, and are safe
 * because each fixes syntax that is *always* illegal XML 1.0, never a legitimate character.
 *
 * Implementation note: deliberately scans with hand-written index loops rather than [Regex].
 * A GPX file can be several MB (one line per point, no line breaks) ; a backtracking regex
 * engine invoked per-character is a needless cost on the common case (a valid file, repaired
 * 0 times) and a possible pathological-input hazard on the broken case.
 */
object GpxXmlRepair {
    private val PREDEFINED_ENTITIES = setOf("amp", "lt", "gt", "apos", "quot")

    /** Opening and closing delimiters of the spans [verbatimSpanEnd] copies untouched. */
    private val VERBATIM_SPANS = listOf("<![CDATA[" to "]]>", "<!--" to "-->", "<?" to "?>")

    private const val DOCTYPE = "<!DOCTYPE"

    /**
     * Whether [xml] carries a `<!DOCTYPE` with an internal subset (`[ … ]`), the only place a GPX
     * can declare entities of its own. A bare `<!DOCTYPE gpx>` declares nothing and answers `false`,
     * as does the same text inside a comment or a CDATA section.
     */
    internal fun hasInternalDtdSubset(xml: String): Boolean {
        // Nearly every file stops here, at the cost of one search.
        if (xml.indexOf(DOCTYPE, ignoreCase = true) == -1) return false
        var i = xml.indexOf('<')
        while (i != -1) {
            val verbatimEnd = verbatimSpanEnd(xml, i)
            val next =
                when {
                    verbatimEnd != -1 -> verbatimEnd
                    xml.startsWith(DOCTYPE, i, ignoreCase = true) -> {
                        val end = plainDoctypeEnd(xml, i)
                        if (end == -1) return true
                        end
                    }
                    else -> i + 1
                }
            i = xml.indexOf('<', next)
        }
        return false
    }

    /**
     * Just past the closing `>` of the DOCTYPE at [start], or `-1` when a `[` comes first, quoted text
     * aside. `-1` too when it never closes: no reader can make sense of that one, and going on past
     * it would scan the rest of the text again for each of the DOCTYPEs a hostile file repeats.
     */
    private fun plainDoctypeEnd(
        xml: String,
        start: Int,
    ): Int {
        var quote: Char? = null
        for (j in start until xml.length) {
            val c = xml[j]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '[' -> return -1
                c == '>' -> return j + 1
            }
        }
        return -1
    }

    /** Max characters scanned between `&` and a candidate `;` before giving up on a reference. */
    private const val MAX_REFERENCE_BODY_LENGTH = 20

    fun repair(xml: String): String = repairVerbose(xml).xml

    /** Variante instrumentée : renvoie aussi la liste des réparations appliquées. */
    fun repairVerbose(xml: String): RepairResult {
        val repairs = mutableListOf<String>()

        var current = xml
        stripBom(current)?.let {
            current = it
            repairs += "removed leading UTF-8 BOM (U+FEFF)"
        }
        stripIllegalControlChars(current)?.let { (repairedXml, count) ->
            current = repairedXml
            repairs += "removed $count illegal XML 1.0 control character(s)"
        }
        recombineSurrogatePairReferences(current)?.let { (repairedXml, count) ->
            current = repairedXml
            repairs += "recombined $count surrogate-pair numeric character reference(s)"
        }
        escapeBareAmpersands(current)?.let { (repairedXml, count) ->
            current = repairedXml
            repairs += "escaped $count bare '&' character(s)"
        }
        declareMissingPrefixes(current)?.let { (repairedXml, prefixes) ->
            current = repairedXml
            repairs += "declared the missing namespace prefix(es) ${prefixes.joinToString(", ")}"
        }

        return RepairResult(current, repairs)
    }

    /** A leading byte-order-mark survives naive byte->String decoding and breaks strict parsers
     * expecting the very first character to start `<?xml` or `<gpx`. */
    private fun stripBom(xml: String): String? = if (xml.isNotEmpty() && xml[0] == '\uFEFF') xml.substring(1) else null

    /**
     * XML 1.0 forbids most C0 control characters outside `\t \n \r`, and the whole surrogate
     * range outside of valid pairs. Buggy firmware occasionally embeds a stray NUL byte or
     * similar in a `<name>`/`<desc>`, which a strict parser rejects outright (the JVM backend lets
     * it through, so [GpxWriter] applies this to the names it writes too). Valid surrogate
     * pairs (real astral characters, e.g. emoji in a track name) are recognised and kept intact.
     */
    internal fun stripIllegalControlChars(xml: String): Pair<String, Int>? {
        var count = 0
        var sb: StringBuilder? = null
        var i = 0
        val n = xml.length
        while (i < n) {
            val c = xml[i]
            if (c.isHighSurrogate() && i + 1 < n && xml[i + 1].isLowSurrogate()) {
                sb?.append(c)?.append(xml[i + 1])
                i += 2
                continue
            }
            val code = c.code
            val allowed = code == 0x9 || code == 0xA || code == 0xD || code in 0x20..0xD7FF || code in 0xE000..0xFFFD
            if (allowed) {
                sb?.append(c)
            } else {
                if (sb == null) sb = StringBuilder(xml.length).append(xml, 0, i)
                count++
            }
            i++
        }
        return if (count > 0) Pair(sb.toString(), count) else null
    }

    /**
     * A GPS export occasionally writes a literal `&` (e.g. `Café & Croissant` in a `<name>`)
     * instead of `&amp;`. Escapes any `&` that does not start a syntactically valid character or
     * predefined entity reference — leaving `&#233;`, `&amp;`, `&lt;`, etc. untouched, and
     * everything inside CDATA sections, comments and processing instructions, where a literal
     * `&` is legal.
     */
    private fun escapeBareAmpersands(xml: String): Pair<String, Int>? {
        var count = 0
        var sb: StringBuilder? = null
        var i = 0
        val n = xml.length
        while (i < n) {
            val c = xml[i]
            val verbatimEnd = verbatimSpanEnd(xml, i)
            if (verbatimEnd != -1) {
                sb?.append(xml, i, verbatimEnd)
                i = verbatimEnd
                continue
            }
            if (c == '&') {
                if (findReferenceEnd(xml, i) != -1) {
                    sb?.append(c)
                } else {
                    if (sb == null) sb = StringBuilder(xml.length + 16).append(xml, 0, i)
                    sb.append("&amp;")
                    count++
                }
            } else {
                sb?.append(c)
            }
            i++
        }
        return if (count > 0) Pair(sb.toString(), count) else null
    }

    /**
     * Scans references one by one (outside CDATA sections, comments and processing
     * instructions, where `&#55357;` is literal text, not a reference)
     * rather than matching pairs directly, so that in `&#65;&#55358;&#56600;` the real pair
     * (positions 2-3) is not missed because a two-at-a-time pattern already consumed the first
     * reference as a (mismatched) partner.
     */
    private fun recombineSurrogatePairReferences(xml: String): Pair<String, Int>? {
        val refs = findNumericReferences(xml)
        if (refs.size < 2) return null

        var count = 0
        val sb = StringBuilder(xml.length)
        var copiedUpTo = 0
        var i = 0
        while (i < refs.size) {
            val high = refs[i]
            val low = refs.getOrNull(i + 1)
            if (low != null && high.end == low.start && isHighSurrogate(high.value) && isLowSurrogate(low.value)) {
                sb.append(xml, copiedUpTo, high.start)
                val codePoint = 0x10000 + (high.value - 0xD800) * 0x400 + (low.value - 0xDC00)
                sb.append("&#").append(codePoint).append(';')
                copiedUpTo = low.end
                count++
                i += 2
            } else {
                i++
            }
        }
        if (count == 0) return null
        sb.append(xml, copiedUpTo, xml.length)
        return Pair(sb.toString(), count)
    }

    /** What the prefixes seen in GPX files stand for; any other gets [PLACEHOLDER_NAMESPACE]. */
    private val KNOWN_NAMESPACES =
        mapOf(
            "xsi" to "http://www.w3.org/2001/XMLSchema-instance",
            "gpxtpx" to "http://www.garmin.com/xmlschemas/TrackPointExtension/v1",
            "gpxx" to "http://www.garmin.com/xmlschemas/GpxExtensions/v3",
            "gpxpx" to "http://www.garmin.com/xmlschemas/PowerExtension/v1",
        )

    private const val PLACEHOLDER_NAMESPACE = "urn:undeclared:"

    /**
     * An exporter that copies `<gpxtpx:hr>` without the `xmlns:gpxtpx` of the original root gives a
     * file every namespace-aware reader refuses. Each prefix used on an element or an attribute
     * outside the scope of a declaration is declared on the root element. The URI may be a
     * placeholder: [GpxParser] matches extensions by local name.
     */
    private fun declareMissingPrefixes(xml: String): Pair<String, Set<String>>? {
        val missing = LinkedHashSet<String>()
        // One entry per open element: the prefixes it declares, null for the usual none.
        val scopes = ArrayList<Set<String>?>()
        // How many open elements declare each prefix: asking [scopes] would cost the depth each time.
        val inScope = HashMap<String, Int>()
        var rootNameEnd = -1
        var i = xml.indexOf('<')
        while (i != -1) {
            val verbatimEnd = verbatimSpanEnd(xml, i)
            val next = if (i + 1 < xml.length) xml[i + 1] else return null
            i =
                when {
                    verbatimEnd != -1 -> verbatimEnd
                    next == '!' -> i + 1
                    next == '/' -> {
                        scopes.removeLastOrNull()?.forEach { inScope[it] = inScope.getValue(it) - 1 }
                        i + 1
                    }
                    else -> {
                        val tag = readStartTag(xml, i) ?: return null
                        if (rootNameEnd == -1) rootNameEnd = tag.nameEnd
                        for (prefix in tag.used) {
                            if (tag.declared?.contains(prefix) != true && (inScope[prefix] ?: 0) == 0) missing += prefix
                        }
                        if (!tag.selfClosing) {
                            scopes += tag.declared
                            tag.declared?.forEach { inScope[it] = (inScope[it] ?: 0) + 1 }
                        }
                        tag.end
                    }
                }
            i = xml.indexOf('<', i)
        }
        if (missing.isEmpty()) return null
        val declarations = missing.joinToString("") { " xmlns:$it=\"${KNOWN_NAMESPACES[it] ?: (PLACEHOLDER_NAMESPACE + it)}\"" }
        return Pair(xml.substring(0, rootNameEnd) + declarations + xml.substring(rootNameEnd), missing)
    }

    private class StartTag(
        val nameEnd: Int,
        val end: Int,
        val selfClosing: Boolean,
        val used: List<String>,
        val declared: Set<String>?,
    )

    /** The start tag at `xml[start]`, or `null` when it does not end: nothing to repair safely then. */
    private fun readStartTag(
        xml: String,
        start: Int,
    ): StartTag? {
        val nameEnd = nameEnd(xml, start + 1)
        val used = mutableListOf<String>()
        var declared: MutableSet<String>? = null

        fun use(prefix: String?) {
            if (prefix != null && prefix != "xml") used += prefix
        }
        use(prefixOf(xml, start + 1, nameEnd))
        var i = nameEnd
        while (i < xml.length) {
            val c = xml[i]
            when {
                c == '>' -> return StartTag(nameEnd, i + 1, xml[i - 1] == '/', used, declared)
                c == '"' || c == '\'' -> {
                    val close = xml.indexOf(c, i + 1)
                    if (close == -1) return null
                    i = close + 1
                }
                c.isWhitespace() || c == '/' || c == '=' -> i++
                else -> {
                    val end = nameEnd(xml, i)
                    val prefix = prefixOf(xml, i, end)
                    if (prefix == "xmlns") {
                        declared = (declared ?: mutableSetOf()).apply { add(xml.substring(i + "xmlns:".length, end)) }
                    } else {
                        use(prefix)
                    }
                    i = end
                }
            }
        }
        return null
    }

    private fun nameEnd(
        xml: String,
        start: Int,
    ): Int {
        var i = start
        while (i < xml.length && !xml[i].isWhitespace() && xml[i] !in "=/>\"'<") i++
        // A stray '<' is not the end of anything: step over it so that the scan always advances.
        return if (i == start) i + 1 else i
    }

    /** The prefix of the qualified name in `start until end`, `null` when it has none worth declaring. */
    private fun prefixOf(
        xml: String,
        start: Int,
        end: Int,
    ): String? {
        var colon = start
        while (colon < end && xml[colon] != ':') colon++
        if (colon == start || colon >= end) return null
        val prefix = xml.substring(start, colon)
        val declarable = (prefix[0].isLetter() || prefix[0] == '_') && prefix.all { it.isLetterOrDigit() || it in "_-." }
        return prefix.takeIf { declarable }
    }

    private data class NumericRef(
        val start: Int,
        val end: Int,
        val value: Int,
    )

    private fun findNumericReferences(xml: String): List<NumericRef> {
        val refs = mutableListOf<NumericRef>()
        var i = 0
        val n = xml.length
        while (i < n) {
            val verbatimEnd = verbatimSpanEnd(xml, i)
            if (verbatimEnd != -1) {
                i = verbatimEnd
                continue
            }
            if (xml[i] == '&' && i + 1 < n && xml[i + 1] == '#') {
                val end = findReferenceEnd(xml, i)
                if (end != -1) {
                    val value = parseNumericReferenceValue(xml.substring(i + 2, end))
                    if (value != -1) refs.add(NumericRef(i, end + 1, value))
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return refs
    }

    /**
     * Markup whose content is literal text, not parsed for references: a CDATA section, a comment
     * or a processing instruction. Inside them `&` is legal as is, and `&amp;` would be five
     * literal characters, so the reference repairs must copy them verbatim — escaping a CDATA
     * `Café & Croissant` would change the text a strict parser reads back.
     *
     * @return the index just past the span starting at `xml[start]`, `xml.length` when it is
     *   unterminated (the rest of the text is then the span's), or -1 when none starts there.
     */
    private fun verbatimSpanEnd(
        xml: String,
        start: Int,
    ): Int {
        if (xml[start] != '<') return -1
        for ((open, close) in VERBATIM_SPANS) {
            if (xml.startsWith(open, start)) {
                val end = xml.indexOf(close, start + open.length)
                return if (end == -1) xml.length else end + close.length
            }
        }
        return -1
    }

    private fun parseNumericReferenceValue(body: String): Int =
        try {
            val hex = body.isNotEmpty() && (body[0] == 'x' || body[0] == 'X')
            val raw = (if (hex) body.substring(1) else body).toLong(if (hex) 16 else 10)
            if (raw in 0..0x10FFFF) raw.toInt() else -1
        } catch (e: NumberFormatException) {
            -1
        }

    private fun isHighSurrogate(codePoint: Int) = codePoint in 0xD800..0xDBFF

    private fun isLowSurrogate(codePoint: Int) = codePoint in 0xDC00..0xDFFF

    /**
     * @return the index of the terminating `;` of a well-formed char/entity reference starting
     *   at `xml[amp]` (which must be `&`), or -1 when none is found within
     *   [MAX_REFERENCE_BODY_LENGTH] characters.
     */
    private fun findReferenceEnd(
        xml: String,
        amp: Int,
    ): Int {
        val n = xml.length
        var j = amp + 1
        if (j >= n) return -1
        if (xml[j] == '#') {
            j++
            val hex = j < n && (xml[j] == 'x' || xml[j] == 'X')
            if (hex) j++
            val digitsStart = j
            while (j < n && j - digitsStart < MAX_REFERENCE_BODY_LENGTH && (if (hex) xml[j].isHexDigit() else xml[j].isDigit())) {
                j++
            }
            return if (j > digitsStart && j < n && xml[j] == ';') j else -1
        }
        val nameStart = j
        while (j < n && j - nameStart < MAX_REFERENCE_BODY_LENGTH && xml[j] != ';' && xml[j] != '&' && !xml[j].isWhitespace()) {
            j++
        }
        if (j >= n || xml[j] != ';') return -1
        return if (xml.substring(nameStart, j) in PREDEFINED_ENTITIES) j else -1
    }

    private fun Char.isHexDigit(): Boolean = isDigit() || this in 'a'..'f' || this in 'A'..'F'
}
