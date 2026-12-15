package pk.nagare.core.sync

import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signed request produced by [R2SigV4Signer].
 *
 * [requestUrl] uses the exact percent-encoded path and query string that were signed.
 * [requestHeaders] contains `Authorization`, `x-amz-date`, `x-amz-content-sha256`, and any
 * extra signed `x-amz-*` headers; `host` is tracked separately in [hostHeader] because
 * `HttpURLConnection` derives and transmits `Host` from [requestUrl].
 */
data class SignedS3Request(
    val method: String,
    val requestUrl: String,
    val hostHeader: String,
    val requestHeaders: Map<String, String>,
    val amzDate: String,
    val signedHeaders: String,
    val signature: String,
    internal val canonicalRequest: String,
    internal val stringToSign: String,
)

data class ParsedBackupObjectKey(
    val objectKey: String,
    val exportedAtEpochMs: Long,
    val backupId: String,
)

data class FileSha256Digests(
    val hexLower: String,
    val base64: String,
    val byteCount: Long,
)

/**
 * Pure-JVM AWS Signature Version 4 signer and endpoint/key validator for Cloudflare R2
 * (S3-compatible API, `region = "auto"`, `service = "s3"`, path-style URLs only).
 *
 * Zero external SDK dependencies; deterministic across JVM tests and Android ART.
 */
object R2SigV4Signer {

    const val ALGORITHM = "AWS4-HMAC-SHA256"
    const val R2_REGION = "auto"
    const val S3_SERVICE = "s3"
    const val STORAGE_CLASS_STANDARD = "STANDARD"
    const val EMPTY_PAYLOAD_SHA256 =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    const val BACKUP_PREFIX = "backups/v1/"

    private val AMZ_DATE_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    private val DATE_STAMP_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT).withZone(ZoneOffset.UTC)

    private val ACCOUNT_ID_REGEX = Regex("^[0-9a-fA-F]{32}$")
    private val R2_ENDPOINT_REGEX =
        Regex("^https://[0-9a-f]{32}(\\.(eu|fedramp))?\\.r2\\.cloudflarestorage\\.com$")
    private val BUCKET_NAME_REGEX = Regex("^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$")
    private val LOWER_HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
    private val HTTP_HEADER_NAME_REGEX = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")
    private val CREDENTIAL_TOKEN_REGEX = Regex("^[\\x21-\\x7E]+$")
    private val UUID_LOWER_REGEX =
        Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val BACKUP_OBJECT_KEY_REGEX =
        Regex("^backups/v1/([0-9]{15})_([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.nagare\\.enc$")

    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
    private val HEX_LOWER = "0123456789abcdef".toCharArray()

    /**
     * Accepts either a 32-char Cloudflare Account ID or a full Cloudflare R2 S3 API endpoint URL
     * (including `.eu.` and `.fedramp.` jurisdiction endpoints), returning a canonical HTTPS origin
     * with no trailing slash.
     *
     * Strictly rejects arbitrary third-party hosts, embedded credentials, query/fragment, or paths.
     */
    fun normalizeAndValidateR2Endpoint(
        rawInput: String,
        allowLoopbackHttpForTest: Boolean = false,
    ): String {
        val trimmed = rawInput.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Cloudflare R2 endpoint or Account ID is required" }

        if (ACCOUNT_ID_REGEX.matches(trimmed)) {
            return "https://${trimmed.lowercase(Locale.ROOT)}.r2.cloudflarestorage.com"
        }

        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid R2 endpoint URL", e)
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("R2 endpoint URL must include a valid host")

        require(uri.rawUserInfo == null) { "R2 endpoint URL must not include embedded credentials" }
        require(uri.rawQuery == null && uri.rawFragment == null) {
            "R2 endpoint URL must not include query parameters or fragments"
        }
        val rawPath = uri.rawPath.orEmpty()
        require(rawPath.isEmpty() || rawPath == "/") {
            "Paste only the S3 Endpoint URL (without the bucket name path); enter the bucket name separately"
        }

        if (allowLoopbackHttpForTest && scheme == "http" && (host == "127.0.0.1" || host == "localhost")) {
            val port = uri.port
            require(port in 1..65535) { "Loopback test endpoint must specify a valid port" }
            return "http://$host:$port"
        }

        require(scheme == "https") { "R2 endpoint must use HTTPS" }
        require(uri.port == -1 || uri.port == 443) { "R2 endpoint must use standard HTTPS port 443" }

        val canonical = "https://$host"
        require(R2_ENDPOINT_REGEX.matches(canonical)) {
            "Endpoint must be a valid Cloudflare R2 S3 URL (https://<32-char-account-id>[.eu|.fedramp].r2.cloudflarestorage.com)"
        }
        return canonical
    }

    /**
     * Validates a Cloudflare R2 bucket name (lowercase letters, digits, hyphens; 3..63 chars).
     */
    fun normalizeAndValidateR2BucketName(rawBucket: String): String {
        val trimmed = rawBucket.trim()
        require(BUCKET_NAME_REGEX.matches(trimmed)) {
            "Bucket name must be 3–63 lowercase letters, numbers, or hyphens (no dots or slashes)"
        }
        return trimmed
    }

    /**
     * Builds an immutable zero-metadata backup object key:
     * `backups/v1/<15-digit-zero-padded-epochMs>_<lowercase-uuid>.nagare.enc`.
     */
    fun buildBackupObjectKey(exportedAtEpochMs: Long, backupUuid: String): String {
        require(exportedAtEpochMs in 0L..999_999_999_999_999L) {
            "Export timestamp out of supported range"
        }
        val normalizedId = backupUuid.trim().lowercase(Locale.ROOT)
        require(UUID_LOWER_REGEX.matches(normalizedId)) { "Backup ID must be a valid lowercase UUID" }
        val paddedTs = exportedAtEpochMs.toString().padStart(15, '0')
        return "$BACKUP_PREFIX${paddedTs}_${normalizedId}.nagare.enc"
    }

    /**
     * Builds a temporary setup-probe object key excluded from [parseBackupObjectKey].
     */
    fun buildProbeObjectKey(probeUuid: String): String {
        val normalizedId = probeUuid.trim().lowercase(Locale.ROOT)
        require(UUID_LOWER_REGEX.matches(normalizedId)) { "Probe ID must be a valid UUID" }
        return "${BACKUP_PREFIX}.nagare_probe_$normalizedId"
    }

    /**
     * Recognizes strictly Nagare-owned immutable backup keys; returns null for probes or unrelated objects.
     */
    fun parseBackupObjectKey(objectKey: String): ParsedBackupObjectKey? {
        val match = BACKUP_OBJECT_KEY_REGEX.matchEntire(objectKey) ?: return null
        val ts = match.groupValues[1].toLongOrNull() ?: return null
        val id = match.groupValues[2]
        return ParsedBackupObjectKey(
            objectKey = objectKey,
            exportedAtEpochMs = ts,
            backupId = id,
        )
    }

    /**
     * Signs an HTTP request using AWS Signature Version 4.
     *
     * @param method HTTP verb (`GET`, `PUT`, `DELETE`, `HEAD`).
     * @param endpointOrigin Normalized origin such as `https://<acct>.r2.cloudflarestorage.com` (no trailing slash).
     * @param rawPath Unencoded path starting with `/`, e.g. `/my-bucket/backups/v1/file.enc` or `/`.
     * @param queryParams Unencoded `(name, value)` query parameter list.
     * @param extraHeaders Additional headers to sign (for R2, pass ONLY explicit `x-amz-*` headers;
     *   never pass `User-Agent`, `Accept`, `Connection`, or `Content-Length`).
     * @param payloadSha256Hex Lowercase 64-char hex SHA-256 of the request body (use [EMPTY_PAYLOAD_SHA256] for empty body).
     * @param accessKeyId R2/AWS Access Key ID.
     * @param secretAccessKey R2/AWS Secret Access Key.
     * @param timestamp Request timestamp in UTC.
     * @param region Signing region (`"auto"` for Cloudflare R2).
     * @param service Signing service (`"s3"` for Cloudflare R2).
     * @param doubleEncodeUri S3 uses single-encoding (`false`); other AWS services double-encode (`true`).
     */
    fun signRequest(
        method: String,
        endpointOrigin: String,
        rawPath: String,
        queryParams: List<Pair<String, String>> = emptyList(),
        extraHeaders: Map<String, String> = emptyMap(),
        payloadSha256Hex: String = EMPTY_PAYLOAD_SHA256,
        accessKeyId: String,
        secretAccessKey: String,
        timestamp: Instant = Instant.now(),
        region: String = R2_REGION,
        service: String = S3_SERVICE,
        doubleEncodeUri: Boolean = (service != S3_SERVICE),
    ): SignedS3Request {
        val verb = method.trim().uppercase(Locale.ROOT)
        require(verb in setOf("GET", "PUT", "DELETE", "HEAD", "POST")) { "Unsupported HTTP method: $verb" }
        require(
            CREDENTIAL_TOKEN_REGEX.matches(accessKeyId) &&
                !accessKeyId.contains('/') &&
                !accessKeyId.contains(','),
        ) { "accessKeyId contains invalid or unsafe characters" }
        require(
            secretAccessKey.isNotBlank() &&
                secretAccessKey.none { it.code < 0x20 || it.code == 0x7F },
        ) { "secretAccessKey must not be blank or contain control characters" }
        require(
            CREDENTIAL_TOKEN_REGEX.matches(region) && !region.contains('/') && !region.contains(','),
        ) { "region contains invalid characters" }
        require(
            CREDENTIAL_TOKEN_REGEX.matches(service) && !service.contains('/') && !service.contains(','),
        ) { "service contains invalid characters" }
        require(LOWER_HEX_64_REGEX.matches(payloadSha256Hex)) {
            "payloadSha256Hex must be a 64-char lowercase hex SHA-256 digest"
        }

        val originUri = URI(endpointOrigin.trimEnd('/'))
        val scheme = originUri.scheme?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("Endpoint origin missing scheme")
        val host = originUri.host?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("Endpoint origin missing host")
        val port = originUri.port
        val isDefaultPort = port == -1 || (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        val hostHeader = if (isDefaultPort) host else "$host:$port"

        val amzDate = AMZ_DATE_FMT.format(timestamp)
        val dateStamp = DATE_STAMP_FMT.format(timestamp)

        val encodedWirePath = encodePathSegmentsOnce(rawPath)
        val canonicalUri = if (doubleEncodeUri) {
            encodePathSegmentsOnce(encodedWirePath)
        } else {
            encodedWirePath
        }

        val canonicalQuery = canonicalizeQuery(queryParams)

        // Assemble signed headers (lowercase keys, trimmed/collapsed values)
        val headerBuckets = linkedMapOf<String, MutableList<String>>()
        fun addHeader(rawName: String, rawValue: String) {
            val trimmedName = rawName.trim()
            require(HTTP_HEADER_NAME_REGEX.matches(trimmedName)) { "Invalid HTTP header name" }
            require(rawValue.none { (it.code < 0x20 && it != '\t') || it.code == 0x7F }) {
                "Invalid control character in HTTP header value"
            }
            val lowerName = trimmedName.lowercase(Locale.ROOT)
            val normalizedValue = normalizeHeaderValue(rawValue)
            headerBuckets.getOrPut(lowerName) { mutableListOf() }.add(normalizedValue)
        }

        addHeader("host", hostHeader)
        addHeader("x-amz-date", amzDate)
        if (service == S3_SERVICE) {
            addHeader("x-amz-content-sha256", payloadSha256Hex)
        }
        for ((k, v) in extraHeaders) {
            val lower = k.trim().lowercase(Locale.ROOT)
            require(lower != "host" && lower != "x-amz-date" && lower != "authorization") {
                "Do not pass '$lower' in extraHeaders; it is derived automatically"
            }
            if (lower == "x-amz-content-sha256") {
                require(v.trim() == payloadSha256Hex) {
                    "extraHeaders x-amz-content-sha256 must match payloadSha256Hex"
                }
                if (headerBuckets.containsKey("x-amz-content-sha256")) continue
            }
            addHeader(k, v)
        }

        val sortedHeaderNames = headerBuckets.keys.sorted()
        val canonicalHeadersBuilder = StringBuilder()
        for (name in sortedHeaderNames) {
            val joinedValue = headerBuckets.getValue(name).joinToString(",")
            canonicalHeadersBuilder.append(name).append(':').append(joinedValue).append('\n')
        }
        val canonicalHeaders = canonicalHeadersBuilder.toString()
        val signedHeaders = sortedHeaderNames.joinToString(";")

        val canonicalRequest = buildString {
            append(verb).append('\n')
            append(canonicalUri).append('\n')
            append(canonicalQuery).append('\n')
            append(canonicalHeaders).append('\n')
            append(signedHeaders).append('\n')
            append(payloadSha256Hex)
        }

        val credentialScope = "$dateStamp/$region/$service/aws4_request"
        val canonicalRequestHash = sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8))
        val stringToSign = "$ALGORITHM\n$amzDate\n$credentialScope\n$canonicalRequestHash"

        val signature = computeSignatureHex(
            secretAccessKey = secretAccessKey,
            dateStamp = dateStamp,
            region = region,
            service = service,
            stringToSign = stringToSign,
        )

        val authorization =
            "$ALGORITHM Credential=$accessKeyId/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

        val requestHeaders = linkedMapOf<String, String>()
        requestHeaders["Authorization"] = authorization
        for (name in sortedHeaderNames) {
            if (name == "host") continue
            requestHeaders[name] = headerBuckets.getValue(name).joinToString(",")
        }

        val requestUrl = buildString {
            append(scheme).append("://").append(hostHeader).append(encodedWirePath)
            if (canonicalQuery.isNotEmpty()) {
                append('?').append(canonicalQuery)
            }
        }

        return SignedS3Request(
            method = verb,
            requestUrl = requestUrl,
            hostHeader = hostHeader,
            requestHeaders = requestHeaders,
            amzDate = amzDate,
            signedHeaders = signedHeaders,
            signature = signature,
            canonicalRequest = canonicalRequest,
            stringToSign = stringToSign,
        )
    }

    /**
     * RFC 3986 UTF-8 byte percent-encoding with UPPERCASE `%XX` hex digits.
     * Spaces always encode to `%20` (never `+`).
     */
    fun uriEncode(input: String, encodeSlash: Boolean = true): String {
        val bytes = input.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            val isUnreserved =
                (u in 'A'.code..'Z'.code) ||
                    (u in 'a'.code..'z'.code) ||
                    (u in '0'.code..'9'.code) ||
                    u == '-'.code ||
                    u == '_'.code ||
                    u == '.'.code ||
                    u == '~'.code ||
                    (!encodeSlash && u == '/'.code)
            if (isUnreserved) {
                out.append(u.toChar())
            } else {
                out.append('%')
                out.append(HEX_UPPER[(u ushr 4) and 0x0F])
                out.append(HEX_UPPER[u and 0x0F])
            }
        }
        return out.toString()
    }

    fun encodePathSegmentsOnce(rawPath: String): String {
        if (rawPath.isEmpty() || rawPath == "/") return "/"
        val withLeadingSlash = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
        return uriEncode(withLeadingSlash, encodeSlash = false)
    }

    fun canonicalizeQuery(queryParams: List<Pair<String, String>>): String {
        if (queryParams.isEmpty()) return ""
        return queryParams
            .map { (k, v) -> uriEncode(k, encodeSlash = true) to uriEncode(v, encodeSlash = true) }
            .sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            .joinToString("&") { (ek, ev) -> "$ek=$ev" }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return bytesToLowerHex(digest)
    }

    fun sha256Base64(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return Base64.getEncoder().encodeToString(digest)
    }

    /**
     * Streams [file] in 8 KiB chunks to compute both lowercase hex and Base64 SHA-256 digests
     * without loading the entire envelope into memory.
     */
    fun sha256File(file: File): FileSha256Digests {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(8 * 1024)
        var total = 0L
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
                total += read
            }
        }
        val digest = md.digest()
        return FileSha256Digests(
            hexLower = bytesToLowerHex(digest),
            base64 = Base64.getEncoder().encodeToString(digest),
            byteCount = total,
        )
    }

    private fun computeSignatureHex(
        secretAccessKey: String,
        dateStamp: String,
        region: String,
        service: String,
        stringToSign: String,
    ): String {
        val kSecret = ("AWS4$secretAccessKey").toByteArray(Charsets.UTF_8)
        var kDate: ByteArray? = null
        var kRegion: ByteArray? = null
        var kService: ByteArray? = null
        var kSigning: ByteArray? = null
        try {
            kDate = hmacSha256(kSecret, dateStamp.toByteArray(Charsets.UTF_8))
            kRegion = hmacSha256(kDate, region.toByteArray(Charsets.UTF_8))
            kService = hmacSha256(kRegion, service.toByteArray(Charsets.UTF_8))
            kSigning = hmacSha256(kService, "aws4_request".toByteArray(Charsets.UTF_8))
            val sig = hmacSha256(kSigning, stringToSign.toByteArray(Charsets.UTF_8))
            return bytesToLowerHex(sig)
        } finally {
            kSecret.fill(0)
            kDate?.fill(0)
            kRegion?.fill(0)
            kService?.fill(0)
            kSigning?.fill(0)
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun normalizeHeaderValue(raw: String): String {
        val trimmed = raw.trim()
        val sb = StringBuilder(trimmed.length)
        var inWhitespace = false
        for (ch in trimmed) {
            if (ch == ' ' || ch == '\t') {
                if (!inWhitespace) {
                    sb.append(' ')
                    inWhitespace = true
                }
            } else {
                sb.append(ch)
                inWhitespace = false
            }
        }
        return sb.toString()
    }

    private fun bytesToLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_LOWER[v ushr 4]
            chars[i * 2 + 1] = HEX_LOWER[v and 0x0F]
        }
        return String(chars)
    }
}
