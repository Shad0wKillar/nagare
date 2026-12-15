package pk.nagare.core.sync

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.Locale

data class S3ObjectSummary(
    val key: String,
    val lastModifiedEpochMs: Long,
    val sizeBytes: Long,
    val eTag: String?,
    val storageClass: String?,
)

data class S3ListObjectsV2Page(
    val bucketName: String?,
    val prefix: String?,
    val isTruncated: Boolean,
    val nextContinuationToken: String?,
    val encodingType: String?,
    val objects: List<S3ObjectSummary>,
)

data class S3ErrorInfo(
    val code: String?,
    val message: String?,
)

class S3XmlParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Strict, pure-Kotlin, 100% XXE-proof S3 XML parser for `ListObjectsV2` and `<Error>` responses.
 *
 * Security invariants:
 * - Zero dependency on `SAXParser`, `DocumentBuilder`, or Android `XmlPullParser` — behaves
 *   identically on JVM unit tests and Android ART.
 * - Rejects payloads > [MAX_XML_BYTES] (1 MiB), NUL bytes, and ANY DTD/entity declaration
 *   (`<!DOCTYPE`, `<!ENTITY`, `<!ELEMENT`, `<!ATTLIST`, `<!NOTATION`) before parsing.
 * - Enforces single root element, rejects non-whitespace text outside root, rejects nested markup
 *   inside scalar elements, and enforces bounded nesting depth, object count, and text length.
 * - Fails closed on missing `<IsTruncated>` or truncated listings missing `<NextContinuationToken>`.
 * - Only expands the 5 predefined XML character entities (`&amp;`, `&lt;`, `&gt;`, `&quot;`, `&apos;`)
 *   and valid XML 1.0 numeric character references (`&#...;`, `&#x...;`).
 */
object S3ListXmlParser {

    const val MAX_XML_BYTES = 1 * 1024 * 1024 // 1 MiB
    const val MAX_OBJECTS_PER_PAGE = 10_000
    const val MAX_NESTING_DEPTH = 32
    const val MAX_TEXT_LENGTH = 65_536

    private val FORBIDDEN_DTD_REGEX =
        Regex("<!\\s*(DOCTYPE|ENTITY|ELEMENT|ATTLIST|NOTATION)\\b", RegexOption.IGNORE_CASE)

    private val LIST_DEPTH2_SCALARS = setOf(
        "Name",
        "Prefix",
        "EncodingType",
        "IsTruncated",
        "NextContinuationToken",
    )
    private val CONTENTS_DEPTH3_SCALARS = setOf(
        "Key",
        "LastModified",
        "Size",
        "ETag",
        "StorageClass",
    )
    private val ERROR_DEPTH2_SCALARS = setOf("Code", "Message")

    fun parseListObjectsV2(xml: String): S3ListObjectsV2Page {
        validateRawXmlSafety(xml)

        val events = tokenize(xml)
        var rootTag: String? = null
        var bucketName: String? = null
        var prefix: String? = null
        var encodingType: String? = null
        var isTruncated: Boolean? = null
        var nextContinuationToken: String? = null
        val objects = mutableListOf<S3ObjectSummary>()

        // Active <Contents> accumulator
        var inContents = false
        var objKey: String? = null
        var objLastModified: String? = null
        var objSize: String? = null
        var objETag: String? = null
        var objStorageClass: String? = null

        val pathStack = ArrayDeque<String>()
        val textBuf = StringBuilder()

        for (ev in events) {
            when (ev) {
                is XmlEvent.StartTag -> {
                    if (rootTag == null) {
                        rootTag = ev.localName
                        if (rootTag != "ListBucketResult") {
                            throw S3XmlParseException("Expected <ListBucketResult> root element, got <$rootTag>")
                        }
                    } else if (pathStack.isEmpty()) {
                        throw S3XmlParseException("Multiple root XML elements are not allowed: <${ev.localName}>")
                    } else {
                        // Reject nested markup inside known scalar fields
                        val parent = pathStack.last()
                        if (pathStack.size == 2 && parent in LIST_DEPTH2_SCALARS) {
                            throw S3XmlParseException("Nested element <${ev.localName}> not allowed inside <$parent>")
                        }
                        if (pathStack.size == 3 && inContents && parent in CONTENTS_DEPTH3_SCALARS) {
                            throw S3XmlParseException("Nested element <${ev.localName}> not allowed inside <$parent>")
                        }
                    }

                    if (pathStack.size >= MAX_NESTING_DEPTH) {
                        throw S3XmlParseException("XML nesting depth exceeds limit ($MAX_NESTING_DEPTH)")
                    }
                    pathStack.addLast(ev.localName)
                    textBuf.setLength(0)

                    if (pathStack.size == 2 && ev.localName == "Contents") {
                        if (objects.size >= MAX_OBJECTS_PER_PAGE) {
                            throw S3XmlParseException("S3 listing page exceeds $MAX_OBJECTS_PER_PAGE objects")
                        }
                        inContents = true
                        objKey = null
                        objLastModified = null
                        objSize = null
                        objETag = null
                        objStorageClass = null
                    }
                }
                is XmlEvent.Text -> {
                    if (pathStack.isEmpty()) {
                        if (ev.text.isNotBlank()) {
                            throw S3XmlParseException("Unexpected character data outside root XML element")
                        }
                        continue
                    }
                    if (textBuf.length + ev.text.length > MAX_TEXT_LENGTH) {
                        throw S3XmlParseException("XML text node exceeds limit ($MAX_TEXT_LENGTH chars)")
                    }
                    textBuf.append(ev.text)
                }
                is XmlEvent.EndTag -> {
                    if (pathStack.isEmpty() || pathStack.last() != ev.localName) {
                        throw S3XmlParseException("Mismatched closing tag </${ev.localName}>")
                    }
                    val value = textBuf.toString()
                    val depth = pathStack.size
                    val tag = pathStack.removeLast()
                    textBuf.setLength(0)

                    if (depth == 2) {
                        when (tag) {
                            "Name" -> bucketName = value
                            "Prefix" -> prefix = value
                            "EncodingType" -> encodingType = value.trim()
                            "IsTruncated" -> {
                                isTruncated = when (value.trim().lowercase(Locale.ROOT)) {
                                    "true" -> true
                                    "false" -> false
                                    else -> throw S3XmlParseException("Invalid <IsTruncated> value: $value")
                                }
                            }
                            "NextContinuationToken" -> {
                                // Per S3 spec, NextContinuationToken is opaque and NOT URL-encoded
                                // by encoding-type=url; preserve exact XML-unescaped string verbatim.
                                nextContinuationToken = value.ifEmpty { null }
                            }
                            "Contents" -> {
                                if (inContents) {
                                    val rawKey = objKey
                                        ?: throw S3XmlParseException("<Contents> missing required <Key>")
                                    if (rawKey.isEmpty()) {
                                        throw S3XmlParseException("<Contents> has empty <Key>")
                                    }
                                    val rawLm = objLastModified
                                        ?: throw S3XmlParseException("<Contents> missing required <LastModified>")
                                    val rawSz = objSize
                                        ?: throw S3XmlParseException("<Contents> missing required <Size>")

                                    val lastModMs = try {
                                        Instant.parse(rawLm.trim()).toEpochMilli()
                                    } catch (e: Exception) {
                                        throw S3XmlParseException("Invalid <LastModified> timestamp: $rawLm", e)
                                    }
                                    val sizeBytes = rawSz.trim().toLongOrNull()
                                        ?: throw S3XmlParseException("Invalid <Size> value: $rawSz")
                                    if (sizeBytes < 0L) {
                                        throw S3XmlParseException("Negative object <Size>: $sizeBytes")
                                    }
                                    val cleanedETag = objETag?.trim()?.trim('"')?.ifEmpty { null }
                                    val cleanedClass = objStorageClass?.trim()?.ifEmpty { null }

                                    objects.add(
                                        S3ObjectSummary(
                                            key = rawKey,
                                            lastModifiedEpochMs = lastModMs,
                                            sizeBytes = sizeBytes,
                                            eTag = cleanedETag,
                                            storageClass = cleanedClass,
                                        ),
                                    )
                                    inContents = false
                                }
                            }
                        }
                    } else if (depth == 3 && inContents) {
                        when (tag) {
                            "Key" -> objKey = value
                            "LastModified" -> objLastModified = value
                            "Size" -> objSize = value
                            "ETag" -> objETag = value
                            "StorageClass" -> objStorageClass = value
                        }
                    }
                }
            }
        }

        if (rootTag == null) {
            throw S3XmlParseException("Empty XML document")
        }
        if (pathStack.isNotEmpty()) {
            throw S3XmlParseException("Unclosed XML tag <${pathStack.last()}>")
        }

        val truncated = isTruncated
            ?: throw S3XmlParseException("S3 ListObjectsV2 response missing required <IsTruncated> element")
        if (truncated && nextContinuationToken.isNullOrEmpty()) {
            throw S3XmlParseException("Truncated S3 ListObjectsV2 response missing <NextContinuationToken>")
        }

        val urlEncoded = encodingType.equals("url", ignoreCase = true)
        val decodedPrefix = if (urlEncoded && prefix != null) s3UrlDecode(prefix) else prefix
        val decodedObjects = if (urlEncoded) {
            objects.map { it.copy(key = s3UrlDecode(it.key)) }
        } else {
            objects
        }

        return S3ListObjectsV2Page(
            bucketName = bucketName,
            prefix = decodedPrefix,
            isTruncated = truncated,
            nextContinuationToken = nextContinuationToken,
            encodingType = encodingType,
            objects = decodedObjects,
        )
    }

    /**
     * Safely parses an S3/R2 `<Error>` XML body (e.g., `RequestTimeTooSkewed`, `AccessDenied`).
     * Returns `null` if [xml] is empty, non-XML, malformed, or not an `<Error>` element.
     */
    fun parseS3Error(xml: String): S3ErrorInfo? {
        if (xml.isBlank()) return null
        return try {
            validateRawXmlSafety(xml)
            val events = tokenize(xml)
            var rootTag: String? = null
            var code: String? = null
            var message: String? = null
            val pathStack = ArrayDeque<String>()
            val textBuf = StringBuilder()

            for (ev in events) {
                when (ev) {
                    is XmlEvent.StartTag -> {
                        if (rootTag == null) {
                            rootTag = ev.localName
                            if (rootTag != "Error") return null
                        } else if (pathStack.isEmpty()) {
                            return null
                        } else if (pathStack.size == 2 && pathStack.last() in ERROR_DEPTH2_SCALARS) {
                            return null
                        }
                        if (pathStack.size >= MAX_NESTING_DEPTH) return null
                        pathStack.addLast(ev.localName)
                        textBuf.setLength(0)
                    }
                    is XmlEvent.Text -> {
                        if (pathStack.isEmpty()) {
                            if (ev.text.isNotBlank()) return null
                            continue
                        }
                        if (textBuf.length + ev.text.length <= MAX_TEXT_LENGTH) {
                            textBuf.append(ev.text)
                        }
                    }
                    is XmlEvent.EndTag -> {
                        if (pathStack.isEmpty() || pathStack.last() != ev.localName) return null
                        val value = textBuf.toString().trim()
                        val depth = pathStack.size
                        val tag = pathStack.removeLast()
                        textBuf.setLength(0)
                        if (depth == 2) {
                            when (tag) {
                                "Code" -> code = value.ifEmpty { null }
                                "Message" -> message = value.ifEmpty { null }
                            }
                        }
                    }
                }
            }
            if (rootTag == "Error" && pathStack.isEmpty()) S3ErrorInfo(code = code, message = message) else null
        } catch (_: S3XmlParseException) {
            null
        }
    }

    /**
     * Strictly decodes S3 `encoding-type=url` strings (`+` -> space, `%XX` -> UTF-8 bytes),
     * rejecting malformed UTF-8 byte sequences or lone UTF-16 surrogates.
     */
    fun s3UrlDecode(encoded: String): String {
        val out = ByteArrayOutputStream(encoded.length)
        var i = 0
        while (i < encoded.length) {
            val ch = encoded[i]
            when {
                ch == '+' -> {
                    out.write(' '.code)
                    i++
                }
                ch == '%' -> {
                    if (i + 2 >= encoded.length) {
                        throw S3XmlParseException("Truncated percent-encoding in S3 key")
                    }
                    val hi = hexVal(encoded[i + 1])
                    val lo = hexVal(encoded[i + 2])
                    if (hi < 0 || lo < 0) {
                        throw S3XmlParseException("Invalid hex escape in S3 key")
                    }
                    out.write((hi shl 4) or lo)
                    i += 3
                }
                else -> {
                    val cp = Character.codePointAt(encoded, i)
                    if (Character.isSurrogate(ch) && Character.charCount(cp) == 1) {
                        throw S3XmlParseException("Lone UTF-16 surrogate in S3 key")
                    }
                    val charCount = Character.charCount(cp)
                    val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
                    out.write(bytes)
                    i += charCount
                }
            }
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
        } catch (e: CharacterCodingException) {
            throw S3XmlParseException("Invalid UTF-8 byte sequence in S3 URL-encoded string", e)
        }
    }

    private fun validateRawXmlSafety(xml: String) {
        if (xml.length > MAX_XML_BYTES || xml.toByteArray(Charsets.UTF_8).size > MAX_XML_BYTES) {
            throw S3XmlParseException("XML response exceeds $MAX_XML_BYTES byte limit")
        }
        var i = 0
        while (i < xml.length) {
            val ch = xml[i]
            val cp = Character.codePointAt(xml, i)
            val charCount = Character.charCount(cp)
            if (Character.isSurrogate(ch) && charCount == 1) {
                throw S3XmlParseException("XML response contains lone UTF-16 surrogate")
            }
            if (!isValidXml10Char(cp)) {
                throw S3XmlParseException("XML response contains disallowed XML 1.0 character U+${cp.toString(16).uppercase(Locale.ROOT)}")
            }
            i += charCount
        }
        if (FORBIDDEN_DTD_REGEX.containsMatchIn(xml)) {
            throw S3XmlParseException("Rejected XML containing DTD/ENTITY declaration")
        }
    }

    private sealed interface XmlEvent {
        data class StartTag(val localName: String) : XmlEvent
        data class EndTag(val localName: String) : XmlEvent
        data class Text(val text: String) : XmlEvent
    }

    private fun tokenize(xml: String): List<XmlEvent> {
        val events = mutableListOf<XmlEvent>()
        val len = xml.length
        var i = 0
        // Skip optional UTF-8 BOM
        if (len > 0 && xml[0] == '\uFEFF') i = 1

        while (i < len) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) {
                val trailing = xml.substring(i)
                if (trailing.isNotEmpty()) {
                    events.add(XmlEvent.Text(unescapeXml(trailing)))
                }
                break
            }
            if (lt > i) {
                events.add(XmlEvent.Text(unescapeXml(xml.substring(i, lt))))
            }
            if (lt + 1 >= len) {
                throw S3XmlParseException("Unexpected end of XML after '<'")
            }

            when {
                // XML declaration or processing instruction: <?xml ... ?>
                xml[lt + 1] == '?' -> {
                    val endPi = xml.indexOf("?>", lt + 2)
                    if (endPi < 0) throw S3XmlParseException("Unterminated XML processing instruction")
                    i = endPi + 2
                }
                // Comment: <!-- ... -->
                xml.startsWith("<!--", lt) -> {
                    val endComment = xml.indexOf("-->", lt + 4)
                    if (endComment < 0) throw S3XmlParseException("Unterminated XML comment")
                    i = endComment + 3
                }
                // CDATA: <![CDATA[ ... ]]>
                xml.startsWith("<![CDATA[", lt) -> {
                    val endCdata = xml.indexOf("]]>", lt + 9)
                    if (endCdata < 0) throw S3XmlParseException("Unterminated CDATA section")
                    events.add(XmlEvent.Text(xml.substring(lt + 9, endCdata)))
                    i = endCdata + 3
                }
                // Any other <! declaration is rejected
                xml[lt + 1] == '!' -> {
                    throw S3XmlParseException("Disallowed XML declaration")
                }
                // End tag: </Name>
                xml[lt + 1] == '/' -> {
                    val gt = xml.indexOf('>', lt + 2)
                    if (gt < 0) throw S3XmlParseException("Unterminated closing tag")
                    val rawName = xml.substring(lt + 2, gt).trim()
                    if (rawName.isEmpty() || rawName.any { it.isWhitespace() }) {
                        throw S3XmlParseException("Invalid closing tag name: $rawName")
                    }
                    events.add(XmlEvent.EndTag(stripNamespacePrefix(rawName)))
                    i = gt + 1
                }
                // Start tag (or self-closing tag): <Name attr="val"> or <Name/>
                else -> {
                    val gt = findTagEndOutsideQuotes(xml, lt + 1)
                    if (gt < 0) throw S3XmlParseException("Unterminated start tag")
                    var inner = xml.substring(lt + 1, gt).trim()
                    val selfClosing = inner.endsWith("/")
                    if (selfClosing) {
                        inner = inner.dropLast(1).trimEnd()
                    }
                    val nameEnd = inner.indexOfFirst { it.isWhitespace() }
                    val rawName = if (nameEnd < 0) inner else inner.substring(0, nameEnd)
                    if (rawName.isEmpty()) {
                        throw S3XmlParseException("Empty XML tag name")
                    }
                    val localName = stripNamespacePrefix(rawName)
                    events.add(XmlEvent.StartTag(localName))
                    if (selfClosing) {
                        events.add(XmlEvent.EndTag(localName))
                    }
                    i = gt + 1
                }
            }
        }
        return events
    }

    private fun findTagEndOutsideQuotes(xml: String, start: Int): Int {
        var quote: Char? = null
        var i = start
        while (i < xml.length) {
            val c = xml[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> quote = c
                    '>' -> return i
                }
            }
            i++
        }
        return -1
    }

    private fun stripNamespacePrefix(tagName: String): String {
        val colon = tagName.lastIndexOf(':')
        return if (colon >= 0 && colon + 1 < tagName.length) tagName.substring(colon + 1) else tagName
    }

    private fun isValidXml10Char(cp: Int): Boolean =
        cp == 0x9 ||
            cp == 0xA ||
            cp == 0xD ||
            cp in 0x20..0xD7FF ||
            cp in 0xE000..0xFFFD ||
            cp in 0x10000..0x10FFFF

    private fun unescapeXml(text: String): String {
        if (text.indexOf('&') < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch != '&') {
                sb.append(ch)
                i++
                continue
            }
            val semi = text.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 12) {
                throw S3XmlParseException("Malformed XML entity reference")
            }
            val ref = text.substring(i + 1, semi)
            when {
                ref == "amp" -> sb.append('&')
                ref == "lt" -> sb.append('<')
                ref == "gt" -> sb.append('>')
                ref == "quot" -> sb.append('"')
                ref == "apos" -> sb.append('\'')
                ref.startsWith("#x") || ref.startsWith("#X") -> {
                    val cp = ref.substring(2).toIntOrNull(16)
                        ?: throw S3XmlParseException("Invalid hex character reference: &$ref;")
                    if (!isValidXml10Char(cp)) {
                        throw S3XmlParseException("Disallowed XML 1.0 Unicode code point: &$ref;")
                    }
                    sb.appendCodePoint(cp)
                }
                ref.startsWith("#") -> {
                    val cp = ref.substring(1).toIntOrNull(10)
                        ?: throw S3XmlParseException("Invalid decimal character reference: &$ref;")
                    if (!isValidXml10Char(cp)) {
                        throw S3XmlParseException("Disallowed XML 1.0 Unicode code point: &$ref;")
                    }
                    sb.appendCodePoint(cp)
                }
                else -> throw S3XmlParseException("Unsupported external/custom XML entity: &$ref;")
            }
            i = semi + 1
        }
        return sb.toString()
    }

    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }
}
