package pk.nagare.app.platform.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import pk.nagare.app.data.CloudBackupStore
import pk.nagare.core.sync.NagareBackupCrypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

@Serializable
data class CloudQuotaMetricDto(
    val used: Long = 0L,
    val cap: Long = 0L,
    val freeTierReference: Long = 0L,
)

@Serializable
data class CloudStorageMetricDto(
    val reserved: Long = 0L,
    val committed: Long = 0L,
    val cap: Long = 0L,
    val maxSingleEnvelope: Long = 0L,
    val freeTierReference: Long = 0L,
)

@Serializable
data class CloudSnapshotCountsDto(
    val committed: Int = 0,
    val pending: Int = 0,
    val deleting: Int = 0,
    val retentionLimit: Int = 15,
)

@Serializable
data class CloudUsageResponse(
    val scope: String = "",
    val note: String = "",
    val month: String = "",
    val classA: CloudQuotaMetricDto = CloudQuotaMetricDto(),
    val classB: CloudQuotaMetricDto = CloudQuotaMetricDto(),
    val deleteOps: Long = 0L,
    val storageBytes: CloudStorageMetricDto = CloudStorageMetricDto(),
    val snapshots: CloudSnapshotCountsDto = CloudSnapshotCountsDto(),
)

@Serializable
data class CloudBackupMetadata(
    val id: String,
    @SerialName("device_id") val deviceId: String = "primary",
    @SerialName("size_bytes") val sizeBytes: Long,
    @SerialName("content_hmac") val contentHmac: String = "",
    @SerialName("ciphertext_sha256") val ciphertextSha256: String,
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("format_version") val formatVersion: String = NagareBackupCrypto.FORMAT_MAGIC,
    @SerialName("txn_count") val txnCount: Int = 0,
    @SerialName("account_count") val accountCount: Int = 0,
    @SerialName("created_at_ms") val createdAtEpochMs: Long = 0L,
    @SerialName("committed_at_ms") val committedAtEpochMs: Long? = null,
    @SerialName("object_key") val objectKey: String? = null,
    @SerialName("etag") val eTag: String? = null,
    val countsAvailable: Boolean = true,
)

@Serializable
private data class CloudBackupListEnvelope(
    val backups: List<CloudBackupMetadata> = emptyList(),
)

@Serializable
data class CloudPutResponse(
    val ok: Boolean = false,
    val idempotent: Boolean = false,
    val pruned: Int = 0,
)

@Serializable
private data class CloudErrorEnvelope(
    val error: String? = null,
)

data class DownloadedCloudBackup(
    val backupId: String,
    val envelopeBytes: ByteArray,
    val ciphertextSha256Hex: String,
)

sealed interface CloudHttpResult<out T> {
    data class Success<T>(val data: T) : CloudHttpResult<T>

    /** Non-retryable client/quota/auth/redirect failure (400/401/403/404/409/411/413/422/429/507/3xx). */
    data class NonRetryableError(val statusCode: Int, val message: String) : CloudHttpResult<Nothing>

    /** Transient server/network failure safe for bounded WorkManager exponential backoff. */
    data class RetryableError(val statusCode: Int?, val message: String) : CloudHttpResult<Nothing>
}

/**
 * Lightweight zero-SDK HTTPS client for Nagare's Cloudflare Sync Worker (`nagare_enc_v1`).
 *
 * Security & Free-Tier Invariants:
 * - Enforces `https://` in production (loopback HTTP allowed ONLY when explicitly enabled in JVM tests).
 * - Disables automatic HTTP redirects (`instanceFollowRedirects = false`) so the Bearer token
 *   is never forwarded to an unexpected host.
 * - Streams uploads from disk with `setFixedLengthStreamingMode(file.length())` (exact `Content-Length`,
 *   no chunked encoding, minimal RAM footprint on mid-range Android devices).
 * - Enforces bounded download reads (`<= 10 MiB`) and verifies `X-Nagare-Ciphertext-Sha256` before
 *   returning downloaded bytes to the crypto layer.
 * - Classifies HTTP `429` (circuit breaker) and `507` (storage cap) as [CloudHttpResult.NonRetryableError]
 *   so background workers NEVER hammer tripped free-tier safety caps.
 */
class CloudBackupClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
    internal val allowLoopbackHttpForTest: Boolean = false,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    suspend fun fetchUsage(baseUrl: String, syncToken: String): CloudHttpResult<CloudUsageResponse> =
        withContext(Dispatchers.IO) {
            executeJsonGet(baseUrl, "/v1/usage", syncToken) { body ->
                json.decodeFromString<CloudUsageResponse>(body)
            }
        }

    suspend fun listBackups(baseUrl: String, syncToken: String): CloudHttpResult<List<CloudBackupMetadata>> =
        withContext(Dispatchers.IO) {
            executeJsonGet(baseUrl, "/v1/backups", syncToken) { body ->
                json.decodeFromString<CloudBackupListEnvelope>(body).backups
            }
        }

    suspend fun uploadBackupFile(
        baseUrl: String,
        syncToken: String,
        backupId: String,
        envelopeFile: File,
        ciphertextSha256Hex: String,
        contentHmacHex: String,
        schemaVersion: Int,
        txnCount: Int,
        accountCount: Int,
    ): CloudHttpResult<CloudPutResponse> = withContext(Dispatchers.IO) {
        if (!UUID_REGEX.matches(backupId)) {
            return@withContext CloudHttpResult.NonRetryableError(400, "Invalid backup UUID")
        }
        val length = envelopeFile.length()
        if (!envelopeFile.isFile || length <= 0L) {
            return@withContext CloudHttpResult.NonRetryableError(400, "Backup file is missing or empty")
        }
        if (length > NagareBackupCrypto.MAX_ENVELOPE_BYTES) {
            return@withContext CloudHttpResult.NonRetryableError(413, "Encrypted backup exceeds 10 MiB cloud limit")
        }

        val url = try {
            buildEndpointUrl(baseUrl, "/v1/backups/$backupId")
        } catch (e: IllegalArgumentException) {
            return@withContext CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid endpoint URL")
        }

        var conn: HttpURLConnection? = null
        try {
            conn = openSecureConnection(url, "PUT", syncToken).apply {
                doOutput = true
                setFixedLengthStreamingMode(length)
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("X-Nagare-Format", NagareBackupCrypto.FORMAT_MAGIC)
                setRequestProperty("X-Nagare-Ciphertext-Sha256", ciphertextSha256Hex.lowercase(Locale.ROOT))
                setRequestProperty("X-Nagare-Content-Hmac", contentHmacHex.lowercase(Locale.ROOT))
                setRequestProperty("X-Nagare-Schema-Version", schemaVersion.toString())
                setRequestProperty("X-Nagare-Txn-Count", txnCount.coerceAtLeast(0).toString())
                setRequestProperty("X-Nagare-Account-Count", accountCount.coerceAtLeast(0).toString())
            }

            FileInputStream(envelopeFile).use { input ->
                conn.outputStream.use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                    output.flush()
                }
            }

            val code = conn.responseCode
            if (code == 200 || code == 201) {
                val bodyStr = readResponseStringBounded(conn, MAX_JSON_RESPONSE_BYTES)
                val parsed = runCatching { json.decodeFromString<CloudPutResponse>(bodyStr) }
                    .getOrDefault(CloudPutResponse(ok = true, idempotent = code == 200))
                CloudHttpResult.Success(parsed)
            } else {
                // Classify HTTP status first; never let an oversized/timed-out error body flip 429/507/4xx to retryable
                val errBody = readErrorBodySafely(conn)
                classifyHttpError(code, errBody)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PayloadTooLargeException) {
            CloudHttpResult.NonRetryableError(413, e.message ?: "Server response too large")
        } catch (e: IOException) {
            CloudHttpResult.RetryableError(null, e.message ?: "Network error during upload")
        } catch (e: Exception) {
            CloudHttpResult.NonRetryableError(0, e.message ?: "Unexpected upload error")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadBackup(
        baseUrl: String,
        syncToken: String,
        backupId: String,
        expectedSha256Hex: String? = null,
    ): CloudHttpResult<DownloadedCloudBackup> = withContext(Dispatchers.IO) {
        if (!UUID_REGEX.matches(backupId)) {
            return@withContext CloudHttpResult.NonRetryableError(400, "Invalid backup UUID")
        }
        val url = try {
            buildEndpointUrl(baseUrl, "/v1/backups/$backupId")
        } catch (e: IllegalArgumentException) {
            return@withContext CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid endpoint URL")
        }

        var conn: HttpURLConnection? = null
        try {
            conn = openSecureConnection(url, "GET", syncToken)
            val code = conn.responseCode
            if (code != 200) {
                val errBody = readErrorBodySafely(conn)
                return@withContext classifyHttpError(code, errBody)
            }

            val declaredLen = conn.contentLengthLong
            if (declaredLen > NagareBackupCrypto.MAX_ENVELOPE_BYTES) {
                return@withContext CloudHttpResult.NonRetryableError(413, "Cloud backup exceeds 10 MiB safety limit")
            }

            val bytes = readStreamBounded(conn.inputStream, NagareBackupCrypto.MAX_ENVELOPE_BYTES)
            val actualSha = NagareBackupCrypto.sha256Hex(bytes)

            val headerSha = conn.getHeaderField("X-Nagare-Ciphertext-Sha256")?.trim()?.lowercase(Locale.ROOT)
            val expectedNormalized = expectedSha256Hex?.trim()?.lowercase(Locale.ROOT)
            if (headerSha.isNullOrEmpty() && expectedNormalized.isNullOrEmpty()) {
                return@withContext CloudHttpResult.NonRetryableError(
                    200,
                    "Missing SHA-256 integrity digest for downloaded backup",
                )
            }
            if (!headerSha.isNullOrEmpty() && headerSha != actualSha) {
                return@withContext CloudHttpResult.NonRetryableError(
                    200,
                    "Downloaded backup failed SHA-256 transport integrity check",
                )
            }
            if (!expectedNormalized.isNullOrEmpty() && expectedNormalized != actualSha) {
                return@withContext CloudHttpResult.NonRetryableError(
                    200,
                    "Downloaded backup SHA-256 did not match expected snapshot digest",
                )
            }

            CloudHttpResult.Success(
                DownloadedCloudBackup(
                    backupId = backupId,
                    envelopeBytes = bytes,
                    ciphertextSha256Hex = actualSha,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: PayloadTooLargeException) {
            CloudHttpResult.NonRetryableError(413, e.message ?: "Cloud backup exceeds 10 MiB safety limit")
        } catch (e: IOException) {
            CloudHttpResult.RetryableError(null, e.message ?: "Network error during download")
        } catch (e: Exception) {
            CloudHttpResult.NonRetryableError(0, e.message ?: "Unexpected download error")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun deleteBackup(baseUrl: String, syncToken: String, backupId: String): CloudHttpResult<Unit> =
        withContext(Dispatchers.IO) {
            if (!UUID_REGEX.matches(backupId)) {
                return@withContext CloudHttpResult.NonRetryableError(400, "Invalid backup UUID")
            }
            val url = try {
                buildEndpointUrl(baseUrl, "/v1/backups/$backupId")
            } catch (e: IllegalArgumentException) {
                return@withContext CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid endpoint URL")
            }

            var conn: HttpURLConnection? = null
            try {
                conn = openSecureConnection(url, "DELETE", syncToken)
                val code = conn.responseCode
                if (code == 200 || code == 204) {
                    runCatching { readResponseStringBounded(conn, MAX_JSON_RESPONSE_BYTES) }
                    CloudHttpResult.Success(Unit)
                } else {
                    val errBody = readErrorBodySafely(conn)
                    classifyHttpError(code, errBody)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PayloadTooLargeException) {
                CloudHttpResult.NonRetryableError(413, e.message ?: "Server response too large")
            } catch (e: IOException) {
                CloudHttpResult.RetryableError(null, e.message ?: "Network error during delete")
            } catch (e: Exception) {
                CloudHttpResult.NonRetryableError(0, e.message ?: "Unexpected delete error")
            } finally {
                conn?.disconnect()
            }
        }

    private fun <T> executeJsonGet(
        baseUrl: String,
        path: String,
        syncToken: String,
        decoder: (String) -> T,
    ): CloudHttpResult<T> {
        val url = try {
            buildEndpointUrl(baseUrl, path)
        } catch (e: IllegalArgumentException) {
            return CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid endpoint URL")
        }

        var conn: HttpURLConnection? = null
        try {
            conn = openSecureConnection(url, "GET", syncToken)
            val code = conn.responseCode
            return if (code == 200) {
                val body = readResponseStringBounded(conn, MAX_JSON_RESPONSE_BYTES)
                try {
                    CloudHttpResult.Success(decoder(body))
                } catch (e: Exception) {
                    CloudHttpResult.NonRetryableError(200, "Invalid server JSON response: ${e.message}")
                }
            } else {
                val errBody = readErrorBodySafely(conn)
                classifyHttpError(code, errBody)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PayloadTooLargeException) {
            return CloudHttpResult.NonRetryableError(413, e.message ?: "Server response too large")
        } catch (e: IOException) {
            return CloudHttpResult.RetryableError(null, e.message ?: "Network error")
        } catch (e: Exception) {
            return CloudHttpResult.NonRetryableError(0, e.message ?: "Unexpected error")
        } finally {
            conn?.disconnect()
        }
    }

    private fun openSecureConnection(url: URL, method: String, syncToken: String): HttpURLConnection {
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.instanceFollowRedirects = false // Prevent Bearer token forwarding on redirect
        conn.useCaches = false
        conn.setRequestProperty("Authorization", "Bearer $syncToken")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "Nagare-Android/1.0")
        return conn
    }

    private fun buildEndpointUrl(baseUrl: String, path: String): URL {
        val normalizedBase = if (allowLoopbackHttpForTest) {
            val trimmed = baseUrl.trim().trimEnd('/')
            val uri = URI(trimmed)
            val isLoopback = uri.scheme.equals("http", ignoreCase = true) &&
                (uri.host == "127.0.0.1" || uri.host == "localhost")
            if (isLoopback) trimmed else CloudBackupStore.normalizeAndValidateHttpsUrl(baseUrl)
        } else {
            CloudBackupStore.normalizeAndValidateHttpsUrl(baseUrl)
        }
        return URL("$normalizedBase$path")
    }

    private fun classifyHttpError(code: Int, rawBody: String): CloudHttpResult<Nothing> {
        val serverMsg = runCatching {
            json.decodeFromString<CloudErrorEnvelope>(rawBody).error
        }.getOrNull()?.takeIf { it.isNotBlank() }

        val message = when (code) {
            in 300..399 -> "Unexpected HTTP redirect ($code) rejected for security"
            401, 403 -> serverMsg ?: "Authentication failed ($code) — check your Sync API Token"
            429 -> serverMsg ?: "Free-tier safety limit reached ($code); backup paused"
            507 -> serverMsg ?: "Cloud storage 500 MB safety cap reached (507)"
            else -> serverMsg ?: "Cloud request failed (HTTP $code)"
        }

        // Strict non-retryable list: 3xx redirects, all 4xx (incl. 429), and 507 storage cap
        val isRetryable = code in 500..599 && code != 507
        return if (isRetryable) {
            CloudHttpResult.RetryableError(code, message)
        } else {
            CloudHttpResult.NonRetryableError(code, message)
        }
    }

    private fun readErrorBodySafely(conn: HttpURLConnection): String {
        val stream = runCatching { conn.errorStream ?: conn.inputStream }.getOrNull() ?: return ""
        return runCatching { readStreamBounded(stream, MAX_ERROR_BODY_BYTES).toString(Charsets.UTF_8) }
            .getOrDefault("")
    }

    private fun readResponseStringBounded(conn: HttpURLConnection, maxBytes: Int): String {
        val stream = runCatching {
            if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        }.getOrNull() ?: return ""
        return readStreamBounded(stream, maxBytes).toString(Charsets.UTF_8)
    }

    private fun readStreamBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw PayloadTooLargeException("Response exceeded $maxBytes byte safety limit")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    private class PayloadTooLargeException(message: String) : IOException(message)

    companion object {
        private const val MAX_JSON_RESPONSE_BYTES = 1 * 1024 * 1024 // 1 MiB cap for JSON metadata
        private const val MAX_ERROR_BODY_BYTES = 64 * 1024 // 64 KiB cap for JSON error diagnostics
        private val UUID_REGEX =
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
