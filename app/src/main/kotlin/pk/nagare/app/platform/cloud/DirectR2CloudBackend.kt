package pk.nagare.app.platform.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pk.nagare.app.data.ActiveBackendCredentials
import pk.nagare.core.sync.NagareBackupCrypto
import pk.nagare.core.sync.R2SigV4Signer
import pk.nagare.core.sync.S3ListXmlParser
import pk.nagare.core.sync.S3ObjectSummary
import pk.nagare.core.sync.S3XmlParseException
import pk.nagare.core.sync.SignedS3Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * Direct BYO Cloudflare R2 backend using Pure-JVM AWS SigV4 over TLS `HttpURLConnection`.
 *
 * Security, Privacy & Free-Tier Safeguards:
 * - Path-style HTTPS ONLY (`https://<acct>[.eu|.fedramp].r2.cloudflarestorage.com/<bucket>/<key>`),
 *   strictly allowlisted via [R2SigV4Signer.normalizeAndValidateR2Endpoint] on every request.
 * - Redirects strictly disabled (`instanceFollowRedirects = false`); 3xx fails closed.
 * - Always signs and sends `x-amz-storage-class: STANDARD` on `PUT` (overrides accidental IA default).
 * - Never sends multipart uploads; single-part `PUT` capped at 10 MiB with real SHA-256 payload digest.
 * - Zero financial metadata leakage: immutable keys `backups/v1/<15-digit-ts>_<uuid>.nagare.enc`.
 * - Bounded `ListObjectsV2` pagination (max 20 pages, cycle detection, 1 MiB XML stream cap,
 *   strict XXE-proof [S3ListXmlParser]); never prunes after an incomplete/truncated listing.
 * - Client-side safeguards: 500 MB `backups/v1/` prefix cap, 15-snapshot retention sorted by
 *   `LastModified DESC, key DESC` (never deleting the newly uploaded key), and pessimistic per-device
 *   UTC monthly Class A (50k) / Class B (500k) counters via [R2ClientQuotaLedger].
 * - Handles `403 RequestTimeTooSkewed` with at most 1 bounded retry using the TLS-verified `Date`
 *   header into an ephemeral in-memory clock offset (never persisted).
 */
class DirectR2CloudBackend(
    private val quotaLedger: R2ClientQuotaLedger,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
    private val clock: Clock = Clock.systemUTC(),
    internal val allowLoopbackHttpForTest: Boolean = false,
) : CloudVaultBackend {

    @Volatile
    private var ephemeralClockSkewOffsetMs: Long = 0L

    private data class ValidatedR2Target(
        val endpointOrigin: String,
        val bucketName: String,
        val accessKeyId: String,
        val secretAccessKey: String,
    )

    private data class RecognizedSnapshot(
        val summary: S3ObjectSummary,
        val exportedAtEpochMs: Long,
        val backupId: String,
    )

    private data class PrefixListingResult(
        val totalPrefixBytes: Long,
        val allObjectCount: Int,
        val snapshots: List<RecognizedSnapshot>,
    )

    private data class RawHttpResponse(
        val statusCode: Int,
        val bodyBytes: ByteArray,
        val headers: Map<String, String>,
    )

    override suspend fun verifyConnectionAndFetchUsage(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<CloudConnectionProbeResult> = withContext(Dispatchers.IO) {
        val target = validateTarget(credentials).getOrElse {
            return@withContext CloudHttpResult.NonRetryableError(400, it.message ?: "Invalid Cloudflare R2 configuration")
        }

        // Step 1: Complete bounded ListObjectsV2 verifies endpoint, bucket, clock, and Object Read
        val listing = when (val listRes = listAllPrefixObjects(target)) {
            is CloudHttpResult.Success -> listRes.data
            is CloudHttpResult.NonRetryableError -> return@withContext listRes
            is CloudHttpResult.RetryableError -> return@withContext listRes
        }

        // Step 2: Tiny write-probe PUT + immediate DELETE proves Object Read & Write end-to-end
        val probeId = UUID.randomUUID().toString().lowercase(Locale.ROOT)
        val probeKey = R2SigV4Signer.buildProbeObjectKey(probeId)
        val probePayload = "nagare-probe-v1".toByteArray(Charsets.UTF_8)
        val probeShaHex = R2SigV4Signer.sha256Hex(probePayload)
        val probeShaB64 = R2SigV4Signer.sha256Base64(probePayload)

        val putProbeRes = executeR2Operation(
            target = target,
            opKind = OpKind.CLASS_A,
            method = "PUT",
            rawPath = "/${target.bucketName}/$probeKey",
            extraHeaders = mapOf(
                "x-amz-storage-class" to R2SigV4Signer.STORAGE_CLASS_STANDARD,
                "x-amz-checksum-sha256" to probeShaB64,
            ),
            payloadSha256Hex = probeShaHex,
            bodyBytes = probePayload,
            maxResponseBytes = MAX_ERROR_BODY_BYTES,
        )
        when (putProbeRes) {
            is CloudHttpResult.NonRetryableError -> {
                val hint = if (putProbeRes.statusCode == 403 &&
                    putProbeRes.message.contains("access denied", ignoreCase = true)
                ) {
                    "R2 token lacks Object Write permission on bucket '${target.bucketName}'. Create an API token with Object Read & Write."
                } else {
                    putProbeRes.message
                }
                return@withContext CloudHttpResult.NonRetryableError(putProbeRes.statusCode, hint)
            }
            is CloudHttpResult.RetryableError -> return@withContext putProbeRes
            is CloudHttpResult.Success -> Unit
        }

        // Immediately clean up probe object ($0 free DELETE on R2)
        val deleteProbeRes = executeR2Operation(
            target = target,
            opKind = OpKind.DELETE_FREE,
            method = "DELETE",
            rawPath = "/${target.bucketName}/$probeKey",
            maxResponseBytes = MAX_ERROR_BODY_BYTES,
        )
        val warnings = mutableListOf<String>()
        if (deleteProbeRes !is CloudHttpResult.Success) {
            warnings.add(
                "Connection succeeded, but removing the 15-byte setup probe failed. Ensure your R2 token allows Object Delete on '${target.bucketName}'.",
            )
        }

        // Step 3: Non-blocking Scope Hygiene Check — GET / (ListBuckets)
        // A properly single-bucket-scoped token returns 403; HTTP 200 (or 413 on huge 2xx bucket list) warns.
        val listBucketsRes = executeR2Operation(
            target = target,
            opKind = OpKind.CLASS_A,
            method = "GET",
            rawPath = "/",
            maxResponseBytes = S3ListXmlParser.MAX_XML_BYTES,
        )
        val isOverBroadToken = listBucketsRes is CloudHttpResult.Success ||
            (listBucketsRes is CloudHttpResult.NonRetryableError && listBucketsRes.statusCode == 413)
        if (isOverBroadToken) {
            warnings.add(
                "Your R2 API token can list all buckets in your Cloudflare account. For best security, recreate the token scoped to '${target.bucketName}' only.",
            )
        }

        val localUsage = quotaLedger.readUsageSnapshot(currentUtcMonth())
        val usageDto = buildUsageResponse(localUsage, listing)
        CloudHttpResult.Success(CloudConnectionProbeResult(usage = usageDto, warnings = warnings))
    }

    override suspend fun fetchUsage(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<CloudUsageResponse> = withContext(Dispatchers.IO) {
        val target = validateTarget(credentials).getOrElse {
            return@withContext CloudHttpResult.NonRetryableError(400, it.message ?: "Invalid Cloudflare R2 configuration")
        }

        val listing = when (val listRes = listAllPrefixObjects(target)) {
            is CloudHttpResult.Success -> listRes.data
            is CloudHttpResult.NonRetryableError -> return@withContext listRes
            is CloudHttpResult.RetryableError -> return@withContext listRes
        }

        val localUsage = quotaLedger.readUsageSnapshot(currentUtcMonth())
        CloudHttpResult.Success(buildUsageResponse(localUsage, listing))
    }

    override suspend fun listBackups(
        credentials: ActiveBackendCredentials,
    ): CloudHttpResult<List<CloudBackupMetadata>> = withContext(Dispatchers.IO) {
        val target = validateTarget(credentials).getOrElse {
            return@withContext CloudHttpResult.NonRetryableError(400, it.message ?: "Invalid Cloudflare R2 configuration")
        }

        val listing = when (val listRes = listAllPrefixObjects(target)) {
            is CloudHttpResult.Success -> listRes.data
            is CloudHttpResult.NonRetryableError -> return@withContext listRes
            is CloudHttpResult.RetryableError -> return@withContext listRes
        }

        val backups = listing.snapshots.map { snap ->
            CloudBackupMetadata(
                id = snap.backupId,
                deviceId = "direct-r2",
                sizeBytes = snap.summary.sizeBytes,
                contentHmac = "",
                ciphertextSha256 = "",
                schemaVersion = 1,
                formatVersion = NagareBackupCrypto.FORMAT_MAGIC,
                txnCount = 0,
                accountCount = 0,
                createdAtEpochMs = snap.exportedAtEpochMs,
                committedAtEpochMs = snap.summary.lastModifiedEpochMs,
                objectKey = snap.summary.key,
                eTag = snap.summary.eTag,
                countsAvailable = false,
            )
        }
        CloudHttpResult.Success(backups)
    }

    override suspend fun uploadBackup(
        credentials: ActiveBackendCredentials,
        request: CloudUploadRequest,
    ): CloudHttpResult<CloudPutResponse> = withContext(Dispatchers.IO) {
        val target = validateTarget(credentials).getOrElse {
            return@withContext CloudHttpResult.NonRetryableError(400, it.message ?: "Invalid Cloudflare R2 configuration")
        }

        if (!request.envelopeFile.isFile) {
            return@withContext CloudHttpResult.NonRetryableError(400, "Encrypted backup file is missing")
        }
        val digests = try {
            R2SigV4Signer.sha256File(request.envelopeFile)
        } catch (e: IOException) {
            return@withContext CloudHttpResult.RetryableError(null, e.message ?: "Failed reading backup file")
        }
        if (digests.byteCount <= 0L) {
            return@withContext CloudHttpResult.NonRetryableError(400, "Encrypted backup file is empty")
        }
        if (digests.byteCount > NagareBackupCrypto.MAX_ENVELOPE_BYTES) {
            return@withContext CloudHttpResult.NonRetryableError(413, "Encrypted backup exceeds 10 MiB cloud limit")
        }
        if (digests.hexLower != request.ciphertextSha256Hex.lowercase(Locale.ROOT)) {
            return@withContext CloudHttpResult.NonRetryableError(400, "Backup file digest mismatch before upload")
        }

        val objectKey = try {
            R2SigV4Signer.buildBackupObjectKey(request.exportedAtEpochMs, request.backupId)
        } catch (e: IllegalArgumentException) {
            return@withContext CloudHttpResult.NonRetryableError(400, e.message ?: "Invalid backup key parameters")
        }

        // Step 1: Complete bounded listing to enforce 500 MB Nagare prefix safeguard before PUT
        val listing = when (val listRes = listAllPrefixObjects(target)) {
            is CloudHttpResult.Success -> listRes.data
            is CloudHttpResult.NonRetryableError -> return@withContext listRes
            is CloudHttpResult.RetryableError -> return@withContext listRes
        }

        if (safeAddBytes(listing.totalPrefixBytes, digests.byteCount) > PREFIX_STORAGE_CAP_BYTES) {
            return@withContext CloudHttpResult.NonRetryableError(
                507,
                "Nagare prefix 500 MB safeguard reached (${listing.totalPrefixBytes} + ${digests.byteCount} > $PREFIX_STORAGE_CAP_BYTES bytes)",
            )
        }

        // Step 2: Single-part PUT with explicit STANDARD storage class and real SHA-256
        val putRes = executeR2Operation(
            target = target,
            opKind = OpKind.CLASS_A,
            method = "PUT",
            rawPath = "/${target.bucketName}/$objectKey",
            extraHeaders = mapOf(
                "x-amz-storage-class" to R2SigV4Signer.STORAGE_CLASS_STANDARD,
                "x-amz-checksum-sha256" to digests.base64,
            ),
            payloadSha256Hex = digests.hexLower,
            bodyFile = request.envelopeFile,
            expectedFileSize = digests.byteCount,
            maxResponseBytes = MAX_ERROR_BODY_BYTES,
        )
        when (putRes) {
            is CloudHttpResult.NonRetryableError -> return@withContext putRes
            is CloudHttpResult.RetryableError -> return@withContext putRes
            is CloudHttpResult.Success -> Unit
        }

        // Step 3: Post-upload retention pruning (keep newly uploaded key + newest 14 others = 15 total).
        // Safe because Step 1 completed a non-truncated bounded listing.
        val otherSnapshots = listing.snapshots
            .filter { it.summary.key != objectKey }
            .sortedWith(SNAPSHOT_RETENTION_COMPARATOR)
        val victims = otherSnapshots.drop(RETENTION_LIMIT - 1)
        var pruned = 0
        for (victim in victims) {
            val delRes = executeR2Operation(
                target = target,
                opKind = OpKind.DELETE_FREE,
                method = "DELETE",
                rawPath = "/${target.bucketName}/${victim.summary.key}",
                maxResponseBytes = MAX_ERROR_BODY_BYTES,
            )
            if (delRes is CloudHttpResult.Success) {
                pruned++
            }
        }

        CloudHttpResult.Success(CloudPutResponse(ok = true, idempotent = false, pruned = pruned))
    }

    override suspend fun downloadBackup(
        credentials: ActiveBackendCredentials,
        backup: CloudBackupMetadata,
    ): CloudHttpResult<DownloadedCloudBackup> = withContext(Dispatchers.IO) {
        val target = validateTarget(credentials).getOrElse {
            return@withContext CloudHttpResult.NonRetryableError(400, it.message ?: "Invalid Cloudflare R2 configuration")
        }

        val objectKey = backup.objectKey?.takeIf { R2SigV4Signer.parseBackupObjectKey(it) != null }
            ?: return@withContext CloudHttpResult.NonRetryableError(400, "Unrecognized or missing R2 backup object key")

        val getRes = executeR2Operation(
            target = target,
            opKind = OpKind.CLASS_B,
            method = "GET",
            rawPath = "/${target.bucketName}/$objectKey",
            extraHeaders = mapOf("x-amz-checksum-mode" to "ENABLED"),
            maxResponseBytes = NagareBackupCrypto.MAX_ENVELOPE_BYTES,
        )
        val raw = when (getRes) {
            is CloudHttpResult.Success -> getRes.data
            is CloudHttpResult.NonRetryableError -> return@withContext getRes
            is CloudHttpResult.RetryableError -> return@withContext getRes
        }

        // Verify Content-Length if server supplied it
        val declaredLen = raw.headers["content-length"]?.toLongOrNull()
        if (declaredLen != null && declaredLen >= 0L && declaredLen != raw.bodyBytes.size.toLong()) {
            return@withContext CloudHttpResult.RetryableError(
                200,
                "Truncated R2 backup download (expected $declaredLen bytes, received ${raw.bodyBytes.size})",
            )
        }

        // Transport diagnostic integrity check: prefer x-amz-checksum-sha256, else single-part MD5 ETag.
        // Mandatory AES-256-GCM AAD verification in NagareBackupCrypto always runs right after this.
        val actualShaHex = R2SigV4Signer.sha256Hex(raw.bodyBytes)
        val serverShaB64 = raw.headers["x-amz-checksum-sha256"]?.trim()
        if (!serverShaB64.isNullOrEmpty()) {
            val actualShaB64 = R2SigV4Signer.sha256Base64(raw.bodyBytes)
            if (serverShaB64 != actualShaB64) {
                return@withContext CloudHttpResult.NonRetryableError(
                    200,
                    "Downloaded R2 backup failed SHA-256 transport checksum verification",
                )
            }
        } else {
            val responseETag = (raw.headers["etag"] ?: backup.eTag)?.trim()?.trim('"')?.lowercase(Locale.ROOT)
            if (responseETag != null && MD5_HEX_32_REGEX.matches(responseETag)) {
                val actualMd5 = md5LowerHex(raw.bodyBytes)
                if (actualMd5 != responseETag) {
                    return@withContext CloudHttpResult.NonRetryableError(
                        200,
                        "Downloaded R2 backup failed ETag MD5 transport check",
                    )
                }
            }
        }

        CloudHttpResult.Success(
            DownloadedCloudBackup(
                backupId = backup.id,
                envelopeBytes = raw.bodyBytes,
                ciphertextSha256Hex = actualShaHex,
            ),
        )
    }

    override suspend fun deleteBackup(
        credentials: ActiveBackendCredentials,
        backup: CloudBackupMetadata,
    ): CloudHttpResult<Unit> = withContext(Dispatchers.IO) {
        val target = validateTarget(credentials).getOrElse {
            return@withContext CloudHttpResult.NonRetryableError(400, it.message ?: "Invalid Cloudflare R2 configuration")
        }

        val objectKey = backup.objectKey?.takeIf { R2SigV4Signer.parseBackupObjectKey(it) != null }
            ?: return@withContext CloudHttpResult.NonRetryableError(400, "Refused to delete non-Nagare R2 object key")

        return@withContext when (
            val res = executeR2Operation(
                target = target,
                opKind = OpKind.DELETE_FREE,
                method = "DELETE",
                rawPath = "/${target.bucketName}/$objectKey",
                maxResponseBytes = MAX_ERROR_BODY_BYTES,
            )
        ) {
            is CloudHttpResult.Success -> CloudHttpResult.Success(Unit)
            is CloudHttpResult.NonRetryableError -> res
            is CloudHttpResult.RetryableError -> res
        }
    }

    /**
     * Loops `ListObjectsV2` with `prefix=backups/v1/` and `encoding-type=url` until `IsTruncated == false`.
     * Enforces: max 20 pages, continuation-token cycle detection, 1 MiB XML byte cap, and strict UTF-8.
     */
    private suspend fun listAllPrefixObjects(target: ValidatedR2Target): CloudHttpResult<PrefixListingResult> {
        var continuationToken: String? = null
        val seenTokens = HashSet<String>()
        var totalPrefixBytes = 0L
        var allObjectCount = 0
        val snapshotsByKey = LinkedHashMap<String, RecognizedSnapshot>()

        for (pageIndex in 1..MAX_LIST_PAGES) {
            val query = mutableListOf(
                "encoding-type" to "url",
                "list-type" to "2",
                "max-keys" to LIST_PAGE_SIZE.toString(),
                "prefix" to R2SigV4Signer.BACKUP_PREFIX,
            )
            if (continuationToken != null) {
                query.add("continuation-token" to continuationToken)
            }

            val res = executeR2Operation(
                target = target,
                opKind = OpKind.CLASS_A,
                method = "GET",
                rawPath = "/${target.bucketName}",
                queryParams = query,
                maxResponseBytes = S3ListXmlParser.MAX_XML_BYTES,
            )
            val raw = when (res) {
                is CloudHttpResult.Success -> res.data
                is CloudHttpResult.NonRetryableError -> return res
                is CloudHttpResult.RetryableError -> return res
            }

            val xmlStr = try {
                decodeStrictUtf8(raw.bodyBytes)
            } catch (e: CharacterCodingException) {
                return CloudHttpResult.NonRetryableError(200, "R2 ListObjectsV2 response was not valid UTF-8")
            }

            val page = try {
                S3ListXmlParser.parseListObjectsV2(xmlStr)
            } catch (e: S3XmlParseException) {
                return CloudHttpResult.NonRetryableError(200, "Invalid R2 XML listing: ${e.message}")
            }

            if (page.objects.isNotEmpty() && !page.encodingType.equals("url", ignoreCase = true)) {
                return CloudHttpResult.NonRetryableError(
                    200,
                    "Unexpected R2 ListObjectsV2 EncodingType '${page.encodingType}' (expected 'url')",
                )
            }

            for (obj in page.objects) {
                totalPrefixBytes = safeAddBytes(totalPrefixBytes, obj.sizeBytes)
                allObjectCount++
                val parsedKey = R2SigV4Signer.parseBackupObjectKey(obj.key)
                if (parsedKey != null) {
                    snapshotsByKey[obj.key] = RecognizedSnapshot(
                        summary = obj,
                        exportedAtEpochMs = parsedKey.exportedAtEpochMs,
                        backupId = parsedKey.backupId,
                    )
                }
            }

            if (!page.isTruncated) {
                val sorted = snapshotsByKey.values.sortedWith(SNAPSHOT_RETENTION_COMPARATOR)
                return CloudHttpResult.Success(
                    PrefixListingResult(
                        totalPrefixBytes = totalPrefixBytes,
                        allObjectCount = allObjectCount,
                        snapshots = sorted,
                    ),
                )
            }

            val nextToken = page.nextContinuationToken
            if (nextToken.isNullOrEmpty() || !seenTokens.add(nextToken)) {
                return CloudHttpResult.NonRetryableError(
                    200,
                    "R2 bucket listing returned a missing or repeated continuation token; aborted safely",
                )
            }
            continuationToken = nextToken
        }

        return CloudHttpResult.NonRetryableError(
            507,
            "R2 prefix '${R2SigV4Signer.BACKUP_PREFIX}' exceeded $MAX_LIST_PAGES listing pages; aborting safely without pruning",
        )
    }

    private enum class OpKind { CLASS_A, CLASS_B, DELETE_FREE }

    private suspend fun executeR2Operation(
        target: ValidatedR2Target,
        opKind: OpKind,
        method: String,
        rawPath: String,
        queryParams: List<Pair<String, String>> = emptyList(),
        extraHeaders: Map<String, String> = emptyMap(),
        payloadSha256Hex: String = R2SigV4Signer.EMPTY_PAYLOAD_SHA256,
        bodyBytes: ByteArray? = null,
        bodyFile: File? = null,
        expectedFileSize: Long? = null,
        maxResponseBytes: Int,
    ): CloudHttpResult<RawHttpResponse> {
        var attempt = 0
        while (attempt <= 1) {
            // Reserve local client safeguard counter pessimistically before each attempt
            val month = currentUtcMonth()
            when (opKind) {
                OpKind.CLASS_A -> {
                    val cap = quotaLedger.tryReserveClassA(month)
                    if (cap is R2QuotaReserveResult.CapExceeded) {
                        return CloudHttpResult.NonRetryableError(429, cap.message)
                    }
                }
                OpKind.CLASS_B -> {
                    val cap = quotaLedger.tryReserveClassB(month)
                    if (cap is R2QuotaReserveResult.CapExceeded) {
                        return CloudHttpResult.NonRetryableError(429, cap.message)
                    }
                }
                OpKind.DELETE_FREE -> {
                    quotaLedger.recordDeleteOp(month)
                }
            }

            val signed = try {
                R2SigV4Signer.signRequest(
                    method = method,
                    endpointOrigin = target.endpointOrigin,
                    rawPath = rawPath,
                    queryParams = queryParams,
                    extraHeaders = extraHeaders,
                    payloadSha256Hex = payloadSha256Hex,
                    accessKeyId = target.accessKeyId,
                    secretAccessKey = target.secretAccessKey,
                    timestamp = currentAdjustedInstant(),
                    region = R2SigV4Signer.R2_REGION,
                    service = R2SigV4Signer.S3_SERVICE,
                )
            } catch (e: IllegalArgumentException) {
                return CloudHttpResult.NonRetryableError(400, e.message ?: "Failed to sign R2 request")
            }

            val execResult = sendSignedHttp(
                signed = signed,
                bodyBytes = bodyBytes,
                bodyFile = bodyFile,
                expectedFileSize = expectedFileSize,
                maxResponseBytes = maxResponseBytes,
            )

            when (execResult) {
                is LowLevelResult.Ok -> return CloudHttpResult.Success(execResult.response)
                is LowLevelResult.HttpError -> {
                    val errInfo = S3ListXmlParser.parseS3Error(execResult.errorBody)
                    val isSkew = execResult.statusCode == 403 &&
                        errInfo?.code.equals("RequestTimeTooSkewed", ignoreCase = true)
                    if (isSkew && attempt == 0) {
                        val serverDateMs = parseHttpDateHeaderMs(execResult.dateHeader)
                        if (serverDateMs != null) {
                            ephemeralClockSkewOffsetMs = serverDateMs - clock.millis()
                            attempt++
                            continue
                        }
                    }
                    return classifyR2HttpError(execResult.statusCode, errInfo?.code, errInfo?.message)
                }
                is LowLevelResult.TooLarge -> {
                    return CloudHttpResult.NonRetryableError(413, execResult.message)
                }
                is LowLevelResult.IoFailure -> {
                    return CloudHttpResult.RetryableError(null, execResult.message)
                }
                is LowLevelResult.Unexpected -> {
                    return CloudHttpResult.NonRetryableError(0, execResult.message)
                }
            }
        }
        return CloudHttpResult.NonRetryableError(
            403,
            "Device clock is out of sync with Cloudflare R2. Enable Automatic date & time in Android Settings and try again.",
        )
    }

    private sealed interface LowLevelResult {
        data class Ok(val response: RawHttpResponse) : LowLevelResult
        data class HttpError(val statusCode: Int, val errorBody: String, val dateHeader: String?) : LowLevelResult
        data class TooLarge(val message: String) : LowLevelResult
        data class IoFailure(val message: String) : LowLevelResult
        data class Unexpected(val message: String) : LowLevelResult
    }

    private fun sendSignedHttp(
        signed: SignedS3Request,
        bodyBytes: ByteArray?,
        bodyFile: File?,
        expectedFileSize: Long?,
        maxResponseBytes: Int,
    ): LowLevelResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(signed.requestUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = signed.method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false // Strictly block 3xx redirects (SSRF/credential leak protection)
                useCaches = false
                for ((k, v) in signed.requestHeaders) {
                    setRequestProperty(k, v)
                }
            }

            if (bodyFile != null) {
                val len = expectedFileSize ?: bodyFile.length()
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(len)
                conn.setRequestProperty("Content-Type", "application/octet-stream")
                var written = 0L
                FileInputStream(bodyFile).use { input ->
                    conn.outputStream.use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            written += n
                        }
                        output.flush()
                    }
                }
                if (written != len) {
                    return LowLevelResult.IoFailure("Backup file changed during upload stream")
                }
            } else if (bodyBytes != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bodyBytes.size)
                conn.setRequestProperty("Content-Type", "application/octet-stream")
                conn.outputStream.use { output ->
                    output.write(bodyBytes)
                    output.flush()
                }
            }

            val code = conn.responseCode
            val dateHeader = conn.getHeaderField("Date")
            if (code in 200..299) {
                val declaredLen = conn.contentLengthLong
                if (declaredLen > maxResponseBytes) {
                    return LowLevelResult.TooLarge("R2 response exceeded $maxResponseBytes byte safety limit")
                }
                val bytes = if (code == 204 || signed.method == "HEAD") {
                    ByteArray(0)
                } else {
                    readStreamBounded(conn.inputStream, maxResponseBytes)
                }
                val respHeaders = linkedMapOf<String, String>()
                conn.headerFields?.forEach { (k, values) ->
                    if (k != null && !values.isNullOrEmpty()) {
                        respHeaders[k.lowercase(Locale.ROOT)] = values.first()
                    }
                }
                LowLevelResult.Ok(RawHttpResponse(statusCode = code, bodyBytes = bytes, headers = respHeaders))
            } else {
                val errBody = readErrorBodySafely(conn)
                LowLevelResult.HttpError(statusCode = code, errorBody = errBody, dateHeader = dateHeader)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PayloadTooLargeException) {
            LowLevelResult.TooLarge(e.message ?: "R2 response exceeded safety limit")
        } catch (e: IOException) {
            LowLevelResult.IoFailure(e.message ?: "Network error communicating with Cloudflare R2")
        } catch (e: Exception) {
            LowLevelResult.Unexpected(e.message ?: "Unexpected Cloudflare R2 client error")
        } finally {
            conn?.disconnect()
        }
    }

    private fun classifyR2HttpError(
        statusCode: Int,
        s3Code: String?,
        s3Message: String?,
    ): CloudHttpResult<Nothing> {
        val msg = when {
            statusCode in 300..399 -> "Unexpected HTTP redirect ($statusCode) from R2 rejected for security"
            s3Code.equals("RequestTimeTooSkewed", ignoreCase = true) ->
                "Device clock is out of sync with Cloudflare R2. Enable Automatic date & time in Android Settings and try again."
            s3Code.equals("InvalidAccessKeyId", ignoreCase = true) ||
                s3Code.equals("SignatureDoesNotMatch", ignoreCase = true) ->
                "R2 authentication failed ($s3Code). Check your Access Key ID and Secret Access Key."
            s3Code.equals("NoSuchBucket", ignoreCase = true) ->
                "R2 bucket not found (NoSuchBucket). Verify the bucket name in your Cloudflare Dashboard."
            s3Code.equals("AccessDenied", ignoreCase = true) || statusCode == 401 || statusCode == 403 ->
                "R2 access denied ($statusCode). Ensure your R2 API token has Object Read & Write for this bucket."
            statusCode == 404 || s3Code.equals("NoSuchKey", ignoreCase = true) ->
                "Cloud backup object not found in R2 (404)."
            statusCode == 429 ->
                "Cloudflare R2 rate limit reached (429); backup paused."
            statusCode == 507 ->
                "Cloud storage safeguard reached (507)."
            !s3Code.isNullOrBlank() && !s3Message.isNullOrBlank() -> "R2 error ($s3Code): $s3Message"
            !s3Code.isNullOrBlank() -> "R2 request failed ($s3Code, HTTP $statusCode)"
            else -> "Cloudflare R2 request failed (HTTP $statusCode)"
        }

        // Strict non-retryable list: 3xx redirects, all 4xx (incl. 403/429), and 507 storage cap
        val isRetryable = statusCode in 500..599 && statusCode != 507
        return if (isRetryable) {
            CloudHttpResult.RetryableError(statusCode, msg)
        } else {
            CloudHttpResult.NonRetryableError(statusCode, msg)
        }
    }

    private fun validateTarget(credentials: ActiveBackendCredentials): Result<ValidatedR2Target> {
        val r2 = credentials as? ActiveBackendCredentials.DirectR2
            ?: return Result.failure(IllegalArgumentException("Expected Direct Cloudflare R2 credentials"))
        return runCatching {
            val origin = R2SigV4Signer.normalizeAndValidateR2Endpoint(
                r2.endpointUrl,
                allowLoopbackHttpForTest = allowLoopbackHttpForTest,
            )
            val bucket = R2SigV4Signer.normalizeAndValidateR2BucketName(r2.bucketName)
            val ak = r2.accessKeyId.trim()
            val sk = r2.secretAccessKey.trim()
            require(ak.isNotEmpty()) { "R2 Access Key ID is required" }
            require(sk.isNotEmpty()) { "R2 Secret Access Key is required" }
            ValidatedR2Target(
                endpointOrigin = origin,
                bucketName = bucket,
                accessKeyId = ak,
                secretAccessKey = sk,
            )
        }
    }

    private fun buildUsageResponse(
        localUsage: R2LocalOpUsage,
        listing: PrefixListingResult,
    ): CloudUsageResponse = CloudUsageResponse(
        scope = "device_client_safeguard",
        note = "Device 5% free-tier safeguard · Nagare prefix 500 MB cap",
        month = localUsage.monthUtc,
        classA = CloudQuotaMetricDto(
            used = localUsage.classAUsed,
            cap = localUsage.classACap,
            freeTierReference = 1_000_000L,
        ),
        classB = CloudQuotaMetricDto(
            used = localUsage.classBUsed,
            cap = localUsage.classBCap,
            freeTierReference = 10_000_000L,
        ),
        deleteOps = localUsage.deleteOps,
        storageBytes = CloudStorageMetricDto(
            reserved = listing.totalPrefixBytes,
            committed = listing.totalPrefixBytes,
            cap = PREFIX_STORAGE_CAP_BYTES,
            maxSingleEnvelope = NagareBackupCrypto.MAX_ENVELOPE_BYTES.toLong(),
            freeTierReference = 10_000_000_000L,
        ),
        snapshots = CloudSnapshotCountsDto(
            committed = listing.snapshots.size,
            pending = 0,
            deleting = 0,
            retentionLimit = RETENTION_LIMIT,
        ),
    )

    private fun currentAdjustedInstant(): Instant = Instant.ofEpochMilli(clock.millis() + ephemeralClockSkewOffsetMs)

    private fun currentUtcMonth(): String = UTC_MONTH_FMT.format(currentAdjustedInstant())

    private fun parseHttpDateHeaderMs(dateHeader: String?): Long? {
        if (dateHeader.isNullOrBlank()) return null
        return runCatching {
            ZonedDateTime.parse(dateHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()
    }

    private fun readErrorBodySafely(conn: HttpURLConnection): String {
        val stream = runCatching { conn.errorStream ?: conn.inputStream }.getOrNull() ?: return ""
        return runCatching { readStreamBounded(stream, MAX_ERROR_BODY_BYTES).toString(Charsets.UTF_8) }
            .getOrDefault("")
    }

    private fun readStreamBounded(stream: InputStream, maxBytes: Int): ByteArray {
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

    private fun decodeStrictUtf8(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun md5LowerHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        val hex = "0123456789abcdef"
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    private fun safeAddBytes(a: Long, b: Long): Long {
        if (b <= 0L) return a
        return if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b
    }

    private class PayloadTooLargeException(message: String) : IOException(message)

    companion object {
        const val PREFIX_STORAGE_CAP_BYTES = 500_000_000L // 500 MB decimal (5% of 10 GB R2 free tier)
        const val RETENTION_LIMIT = 15
        const val MAX_LIST_PAGES = 20
        const val LIST_PAGE_SIZE = 100
        private const val MAX_ERROR_BODY_BYTES = 64 * 1024 // 64 KiB cap for XML error diagnostics
        private val MD5_HEX_32_REGEX = Regex("^[0-9a-f]{32}$")
        private val UTC_MONTH_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT).withZone(ZoneOffset.UTC)

        /**
         * Retention order: newest R2 server `LastModified` first, tie-breaking 1-second S3 timestamps
         * deterministically by object key descending (`<15-digit-epochMs>_<uuid>.nagare.enc`).
         */
        private val SNAPSHOT_RETENTION_COMPARATOR = compareByDescending<RecognizedSnapshot> {
            it.summary.lastModifiedEpochMs
        }.thenByDescending { it.summary.key }
    }
}
