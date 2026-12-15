package pk.nagare.app.platform.cloud

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pk.nagare.app.data.ActiveBackendCredentials
import pk.nagare.app.data.CloudBackupStore
import pk.nagare.core.sync.R2SigV4Signer
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class DirectR2CloudBackendTest {

    private class InMemoryR2QuotaLedger(
        private val classACap: Long = CloudBackupStore.R2_CLASS_A_MONTHLY_CAP,
        private val classBCap: Long = CloudBackupStore.R2_CLASS_B_MONTHLY_CAP,
    ) : R2ClientQuotaLedger {
        var month: String = ""
        var classA: Long = 0L
        var classB: Long = 0L
        var deletes: Long = 0L

        private fun resetIfMonthChanged(monthUtc: String) {
            // Monotonic forward-only progression (mirrors CloudBackupStore)
            if (month.isEmpty() || monthUtc > month) {
                month = monthUtc
                classA = 0L
                classB = 0L
                deletes = 0L
            }
        }

        override suspend fun tryReserveClassA(monthUtc: String, count: Long): R2QuotaReserveResult {
            resetIfMonthChanged(monthUtc)
            if (classA + count > classACap) {
                return R2QuotaReserveResult.CapExceeded("Class A cap exceeded", snapshot(monthUtc))
            }
            classA += count
            return R2QuotaReserveResult.Allowed(snapshot(monthUtc))
        }

        override suspend fun tryReserveClassB(monthUtc: String, count: Long): R2QuotaReserveResult {
            resetIfMonthChanged(monthUtc)
            if (classB + count > classBCap) {
                return R2QuotaReserveResult.CapExceeded("Class B cap exceeded", snapshot(monthUtc))
            }
            classB += count
            return R2QuotaReserveResult.Allowed(snapshot(monthUtc))
        }

        override suspend fun recordDeleteOp(monthUtc: String, count: Long) {
            resetIfMonthChanged(monthUtc)
            deletes += count
        }

        override suspend fun readUsageSnapshot(monthUtc: String): R2LocalOpUsage {
            resetIfMonthChanged(monthUtc)
            return snapshot(monthUtc)
        }

        private fun snapshot(m: String) = R2LocalOpUsage(m, classA, classACap, classB, classBCap, deletes)
    }

    private data class RecordedRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private data class MockResponse(
        val statusCode: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
    )

    private class LoopbackR2Server(
        private val handler: (RecordedRequest) -> MockResponse,
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val baseUrl: String get() = "http://127.0.0.1:${socket.localPort}"

        @Volatile
        private var running = true

        private val thread = Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                try {
                    client.soTimeout = 5_000
                    val input = BufferedInputStream(client.getInputStream())
                    val reqLine = readLineCrLf(input) ?: continue
                    val parts = reqLine.split(" ")
                    val method = parts[0]
                    val target = parts[1]
                    val headers = linkedMapOf<String, String>()
                    while (true) {
                        val line = readLineCrLf(input) ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                                line.substring(colon + 1).trim()
                        }
                    }
                    val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                    val body = ByteArray(contentLen)
                    var offset = 0
                    while (offset < contentLen) {
                        val n = input.read(body, offset, contentLen - offset)
                        if (n <= 0) break
                        offset += n
                    }
                    val req = RecordedRequest(method, target, headers, body)
                    recorded.add(req)
                    val resp = handler(req)
                    val out = client.getOutputStream()
                    val headerText = buildString {
                        append("HTTP/1.1 ${resp.statusCode} OK\r\n")
                        append("Content-Length: ${resp.body.size}\r\n")
                        append("Connection: close\r\n")
                        for ((k, v) in resp.headers) {
                            append("$k: $v\r\n")
                        }
                        append("\r\n")
                    }
                    out.write(headerText.toByteArray(Charsets.US_ASCII))
                    out.write(resp.body)
                    out.flush()
                } catch (_: Exception) {
                    // ignore test teardown disconnects
                } finally {
                    runCatching { client.close() }
                }
            }
        }.apply { isDaemon = true; start() }

        private fun readLineCrLf(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (out.size() == 0) null else out.toString("ISO-8859-1")
                if (b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.ISO_8859_1)
                }
                out.write(b)
                prev = b
            }
        }

        override fun close() {
            running = false
            runCatching { socket.close() }
            thread.join(1_000)
        }
    }

    private fun testCreds(baseUrl: String) = ActiveBackendCredentials.DirectR2(
        endpointUrl = baseUrl,
        bucketName = "nagare-backups-prod",
        accessKeyId = "R2TESTACCESSKEY12345",
        secretAccessKey = "R2TESTSECRETKEY0123456789abcdef0123456789",
    )

    @Test
    fun `verifyConnection runs ListObjectsV2, STANDARD write-probe, DELETE probe, and warns on ListBuckets 200`() =
        runBlocking {
            val ledger = InMemoryR2QuotaLedger()
            var listBucketsStatus = 403
            LoopbackR2Server { req ->
                when {
                    req.method == "GET" && req.target.startsWith("/nagare-backups-prod?") -> {
                        MockResponse(
                            200,
                            """<ListBucketResult><Name>nagare-backups-prod</Name><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated></ListBucketResult>"""
                                .toByteArray(Charsets.UTF_8),
                        )
                    }
                    req.method == "PUT" && req.target.contains("/backups/v1/.nagare_probe_") -> {
                        assertEquals("STANDARD", req.headers["x-amz-storage-class"])
                        assertNotNull(req.headers["x-amz-checksum-sha256"])
                        assertTrue(req.headers["authorization"]!!.startsWith("AWS4-HMAC-SHA256 "))
                        MockResponse(200)
                    }
                    req.method == "DELETE" && req.target.contains("/backups/v1/.nagare_probe_") -> {
                        MockResponse(204)
                    }
                    req.method == "GET" && req.target == "/" -> {
                        MockResponse(listBucketsStatus)
                    }
                    else -> MockResponse(404)
                }
            }.use { server ->
                val backend = DirectR2CloudBackend(
                    quotaLedger = ledger,
                    allowLoopbackHttpForTest = true,
                )

                // Single-bucket scoped token (ListBuckets -> 403): zero warnings
                val res1 = backend.verifyConnectionAndFetchUsage(testCreds(server.baseUrl))
                assertTrue(res1 is CloudHttpResult.Success)
                val probe1 = (res1 as CloudHttpResult.Success).data
                assertTrue(probe1.warnings.isEmpty())
                assertEquals("device_client_safeguard", probe1.usage.scope)
                assertEquals(3L, ledger.classA) // ListObjectsV2 + PUT probe + ListBuckets
                assertEquals(1L, ledger.deletes)

                // Over-broad token (ListBuckets -> 200): non-blocking amber warning emitted
                listBucketsStatus = 200
                val res2 = backend.verifyConnectionAndFetchUsage(testCreds(server.baseUrl))
                assertTrue(res2 is CloudHttpResult.Success)
                val probe2 = (res2 as CloudHttpResult.Success).data
                assertEquals(1, probe2.warnings.size)
                assertTrue(probe2.warnings.single().contains("scoped to 'nagare-backups-prod'"))
            }
        }

    @Test
    fun `uploadBackup enforces 500 MB prefix cap and prunes oldest beyond 15 without touching non-Nagare files`() =
        runBlocking {
            val ledger = InMemoryR2QuotaLedger()
            val deletedPaths = CopyOnWriteArrayList<String>()
            val existingXml = buildString {
                append("<ListBucketResult><Name>nagare-backups-prod</Name><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated>")
                // 15 existing Nagare snapshots: i=1 and i=2 share IDENTICAL LastModified to assert key-desc tie-breaking!
                // With 15 existing + 1 new = 16 -> exactly 1 victim pruned: MUST be i=1 (lower key), keeping i=2 (higher key).
                for (i in 1..15) {
                    val ts = 1_797_000_000_000L + i * 1_000L
                    val uuid = String.format(Locale.ROOT, "00000000-0000-4000-8000-%012d", i)
                    val key = R2SigV4Signer.buildBackupObjectKey(ts, uuid)
                    val lm = if (i <= 2) "2026-12-01T00:00:00.000Z" else String.format(Locale.ROOT, "2026-12-%02dT00:00:00.000Z", i)
                    append("<Contents><Key>${R2SigV4Signer.uriEncode(key, true)}</Key><LastModified>$lm</LastModified><Size>1024</Size></Contents>")
                }
                // Unrelated file & stray probe under backups/v1/ MUST never be pruned
                append("<Contents><Key>backups%2Fv1%2Fnotes.txt</Key><LastModified>2020-01-01T00:00:00.000Z</LastModified><Size>500</Size></Contents>")
                append("<Contents><Key>backups%2Fv1%2F.nagare_probe_old</Key><LastModified>2020-01-01T00:00:00.000Z</LastModified><Size>15</Size></Contents>")
                append("</ListBucketResult>")
            }

            LoopbackR2Server { req ->
                when (req.method) {
                    "GET" -> MockResponse(200, existingXml.toByteArray(Charsets.UTF_8))
                    "PUT" -> {
                        assertEquals("STANDARD", req.headers["x-amz-storage-class"])
                        MockResponse(200)
                    }
                    "DELETE" -> {
                        deletedPaths.add(req.target)
                        MockResponse(204)
                    }
                    else -> MockResponse(404)
                }
            }.use { server ->
                val backend = DirectR2CloudBackend(ledger, allowLoopbackHttpForTest = true)
                val tmp = File.createTempFile("nagare_r2_up_", ".enc")
                try {
                    val bytes = "encrypted-nagare-backup-bytes".toByteArray(Charsets.UTF_8)
                    tmp.writeBytes(bytes)
                    val newId = "550e8400-e29b-41d4-a716-446655440099"
                    val res = backend.uploadBackup(
                        testCreds(server.baseUrl),
                        CloudUploadRequest(
                            backupId = newId,
                            exportedAtEpochMs = 1_797_280_000_000L,
                            envelopeFile = tmp,
                            ciphertextSha256Hex = R2SigV4Signer.sha256Hex(bytes),
                            contentHmacHex = "a".repeat(64),
                            schemaVersion = 1,
                            txnCount = 5,
                            accountCount = 2,
                        ),
                    )
                    assertTrue(res is CloudHttpResult.Success)
                    assertEquals(1, (res as CloudHttpResult.Success).data.pruned)
                    assertEquals(1, deletedPaths.size)
                    // Tied LastModified (i=1 vs i=2): MUST prune ONLY i=1 (lower key), preserving i=2, notes.txt, probe & newId
                    assertTrue(deletedPaths.single().contains("000000000001.nagare.enc"))
                    assertFalse(deletedPaths.any { it.contains("000000000002.nagare.enc") || it.contains("notes.txt") || it.contains(".nagare_probe") || it.contains(newId) })
                } finally {
                    tmp.delete()
                }
            }

            // Verify 500 MB prefix storage cap refuses PUT before writing
            val almostFullXml = """
                <ListBucketResult><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated>
                  <Contents><Key>backups%2Fv1%2Fbig.bin</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>499999990</Size></Contents>
                </ListBucketResult>
            """.trimIndent()
            var putCalled = false
            LoopbackR2Server { req ->
                if (req.method == "PUT") putCalled = true
                MockResponse(200, almostFullXml.toByteArray(Charsets.UTF_8))
            }.use { server ->
                val backend = DirectR2CloudBackend(ledger, allowLoopbackHttpForTest = true)
                val tmp = File.createTempFile("nagare_r2_cap_", ".enc")
                try {
                    val bytes = ByteArray(100) { 7 }
                    tmp.writeBytes(bytes)
                    val res = backend.uploadBackup(
                        testCreds(server.baseUrl),
                        CloudUploadRequest(
                            backupId = "550e8400-e29b-41d4-a716-446655440099",
                            exportedAtEpochMs = 1_797_280_000_000L,
                            envelopeFile = tmp,
                            ciphertextSha256Hex = R2SigV4Signer.sha256Hex(bytes),
                            contentHmacHex = "b".repeat(64),
                            schemaVersion = 1,
                            txnCount = 1,
                            accountCount = 1,
                        ),
                    )
                    assertTrue(res is CloudHttpResult.NonRetryableError)
                    assertEquals(507, (res as CloudHttpResult.NonRetryableError).statusCode)
                    assertFalse(putCalled)
                } finally {
                    tmp.delete()
                }
            }
        }

    @Test
    fun `listBackups paginates with continuation token, detects cycles, and rejects XXE`() = runBlocking {
        val ledger = InMemoryR2QuotaLedger()
        val token = "page2+token/with=chars"
        val key1 = R2SigV4Signer.buildBackupObjectKey(1_797_200_000_000L, "11111111-1111-4111-8111-111111111111")
        val key2 = R2SigV4Signer.buildBackupObjectKey(1_797_300_000_000L, "22222222-2222-4222-8222-222222222222")

        LoopbackR2Server { req ->
            if (!req.target.contains("continuation-token=")) {
                MockResponse(
                    200,
                    """<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>true</IsTruncated>
                       <NextContinuationToken>$token</NextContinuationToken>
                       <Contents><Key>${R2SigV4Signer.uriEncode(key1, true)}</Key><LastModified>2026-12-14T00:00:00Z</LastModified><Size>111</Size></Contents>
                       </ListBucketResult>""".toByteArray(Charsets.UTF_8),
                )
            } else {
                assertTrue(req.target.contains("continuation-token=page2%2Btoken%2Fwith%3Dchars"))
                MockResponse(
                    200,
                    """<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated>
                       <Contents><Key>${R2SigV4Signer.uriEncode(key2, true)}</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>222</Size></Contents>
                       </ListBucketResult>""".toByteArray(Charsets.UTF_8),
                )
            }
        }.use { server ->
            val backend = DirectR2CloudBackend(ledger, allowLoopbackHttpForTest = true)
            val res = backend.listBackups(testCreds(server.baseUrl))
            assertTrue(res is CloudHttpResult.Success)
            val list = (res as CloudHttpResult.Success).data
            assertEquals(2, list.size)
            assertEquals("22222222-2222-4222-8222-222222222222", list[0].id)
            assertFalse(list[0].countsAvailable)
            assertEquals(key2, list[0].objectKey)
        }

        // Cycle detection: repeated continuation token fails closed
        LoopbackR2Server {
            MockResponse(
                200,
                """<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>true</IsTruncated>
                   <NextContinuationToken>stuck-token</NextContinuationToken></ListBucketResult>"""
                    .toByteArray(Charsets.UTF_8),
            )
        }.use { server ->
            val backend = DirectR2CloudBackend(ledger, allowLoopbackHttpForTest = true)
            val res = backend.listBackups(testCreds(server.baseUrl))
            assertTrue(res is CloudHttpResult.NonRetryableError)
            assertEquals(2, server.recorded.size) // Page 1 + Page 2 detects duplicate token and stops
        }

        // XXE payload rejected
        LoopbackR2Server {
            MockResponse(
                200,
                """<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><ListBucketResult><IsTruncated>false</IsTruncated></ListBucketResult>"""
                    .toByteArray(Charsets.UTF_8),
            )
        }.use { server ->
            val backend = DirectR2CloudBackend(ledger, allowLoopbackHttpForTest = true)
            val res = backend.listBackups(testCreds(server.baseUrl))
            assertTrue(res is CloudHttpResult.NonRetryableError)
        }
    }

    @Test
    fun `RequestTimeTooSkewed retries once using server Date header and stops after 1 retry`() = runBlocking {
        val ledger = InMemoryR2QuotaLedger()
        val skewedClientClock = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC)
        val serverTime = Instant.parse("2026-12-15T01:00:00Z")
        val serverDateHeader = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC).format(serverTime)
        val calls = AtomicInteger(0)

        LoopbackR2Server { req ->
            if (calls.incrementAndGet() == 1) {
                assertEquals("20261215T000000Z", req.headers["x-amz-date"])
                MockResponse(
                    403,
                    "<Error><Code>RequestTimeTooSkewed</Code><Message>Skew</Message></Error>".toByteArray(),
                    mapOf("Date" to serverDateHeader),
                )
            } else {
                assertEquals("20261215T010000Z", req.headers["x-amz-date"])
                MockResponse(
                    200,
                    "<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated></ListBucketResult>".toByteArray(),
                )
            }
        }.use { server ->
            val backend = DirectR2CloudBackend(ledger, clock = skewedClientClock, allowLoopbackHttpForTest = true)
            val res = backend.listBackups(testCreds(server.baseUrl))
            assertTrue(res is CloudHttpResult.Success)
            assertEquals(2, calls.get())
        }

        // Persistent skew fails after at most 1 retry with clear user-actionable message
        val persistentCalls = AtomicInteger(0)
        LoopbackR2Server {
            persistentCalls.incrementAndGet()
            MockResponse(
                403,
                "<Error><Code>RequestTimeTooSkewed</Code><Message>Still skewed</Message></Error>".toByteArray(),
                mapOf("Date" to serverDateHeader),
            )
        }.use { server ->
            val backend = DirectR2CloudBackend(ledger, clock = skewedClientClock, allowLoopbackHttpForTest = true)
            val res = backend.listBackups(testCreds(server.baseUrl))
            assertTrue(res is CloudHttpResult.NonRetryableError)
            assertEquals(2, persistentCalls.get())
            assertTrue((res as CloudHttpResult.NonRetryableError).message.contains("Automatic date & time"))
        }
    }

    @Test
    fun `downloadBackup verifies sha256 or ETag, rejects redirects, and enforces local Class B cap`() = runBlocking {
        val ledger = InMemoryR2QuotaLedger(classBCap = 2L)
        val payload = "verified-encrypted-blob-12345".toByteArray(Charsets.UTF_8)
        val shaB64 = R2SigV4Signer.sha256Base64(payload)
        val md5Hex = MessageDigest.getInstance("MD5").digest(payload)
            .joinToString("") { "%02x".format(it) }
        val key = R2SigV4Signer.buildBackupObjectKey(1_797_280_000_000L, "550e8400-e29b-41d4-a716-446655440000")
        val meta = CloudBackupMetadata(
            id = "550e8400-e29b-41d4-a716-446655440000",
            sizeBytes = payload.size.toLong(),
            ciphertextSha256 = "",
            objectKey = key,
            eTag = md5Hex,
            countsAvailable = false,
        )

        var mode = "sha_ok"
        LoopbackR2Server { req ->
            assertEquals("ENABLED", req.headers["x-amz-checksum-mode"])
            when (mode) {
                "sha_ok" -> MockResponse(200, payload, mapOf("x-amz-checksum-sha256" to shaB64))
                "sha_bad" -> MockResponse(200, payload, mapOf("x-amz-checksum-sha256" to "AAAA"))
                "redirect" -> MockResponse(302, ByteArray(0), mapOf("Location" to "https://evil.example.com"))
                else -> MockResponse(404)
            }
        }.use { server ->
            val backend = DirectR2CloudBackend(ledger, allowLoopbackHttpForTest = true)

            // 1. Valid SHA-256 checksum
            val ok = backend.downloadBackup(testCreds(server.baseUrl), meta)
            assertTrue(ok is CloudHttpResult.Success)
            assertEquals(payload.toList(), (ok as CloudHttpResult.Success).data.envelopeBytes.toList())

            // 2. Corrupted checksum header -> NonRetryableError
            mode = "sha_bad"
            val bad = backend.downloadBackup(testCreds(server.baseUrl), meta)
            assertTrue(bad is CloudHttpResult.NonRetryableError)

            // 3. Local Class B cap (2/2 used) blocks BEFORE hitting server!
            mode = "redirect"
            val capped = backend.downloadBackup(testCreds(server.baseUrl), meta)
            assertTrue(capped is CloudHttpResult.NonRetryableError)
            assertEquals(429, (capped as CloudHttpResult.NonRetryableError).statusCode)
            assertEquals(2, server.recorded.size) // 3rd call never left the device!
        }

        // Redirect rejected without following
        val freshLedger = InMemoryR2QuotaLedger()
        LoopbackR2Server {
            MockResponse(302, ByteArray(0), mapOf("Location" to "https://evil.example.com/steal"))
        }.use { server ->
            val backend = DirectR2CloudBackend(freshLedger, allowLoopbackHttpForTest = true)
            val redir = backend.downloadBackup(testCreds(server.baseUrl), meta)
            assertTrue(redir is CloudHttpResult.NonRetryableError)
            assertEquals(302, (redir as CloudHttpResult.NonRetryableError).statusCode)
        }

        // Unrecognized objectKey rejected before HTTP call
        val badMeta = meta.copy(objectKey = "other/secret.txt")
        val backend = DirectR2CloudBackend(freshLedger, allowLoopbackHttpForTest = true)
        val badKeyRes = backend.downloadBackup(testCreds("http://127.0.0.1:1"), badMeta)
        assertTrue(badKeyRes is CloudHttpResult.NonRetryableError)
        assertEquals(400, (badKeyRes as CloudHttpResult.NonRetryableError).statusCode)
    }

    @Test
    fun `enforces 20-page listing cap, Long MAX_VALUE prefix overflow guard, UTF-8, EncodingType, ETag fallback, and Class A cap`() =
        runBlocking {
            // 1. 20-page listing cap aborts safely without pruning
            val pageCounter = AtomicInteger(0)
            LoopbackR2Server {
                val n = pageCounter.incrementAndGet()
                MockResponse(
                    200,
                    """<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>true</IsTruncated>
                       <NextContinuationToken>tok-$n</NextContinuationToken></ListBucketResult>""".toByteArray(),
                )
            }.use { server ->
                val backend = DirectR2CloudBackend(InMemoryR2QuotaLedger(), allowLoopbackHttpForTest = true)
                val res = backend.listBackups(testCreds(server.baseUrl))
                assertTrue(res is CloudHttpResult.NonRetryableError)
                assertEquals(507, (res as CloudHttpResult.NonRetryableError).statusCode)
                assertEquals(DirectR2CloudBackend.MAX_LIST_PAGES, pageCounter.get())
            }

            // 2. Long.MAX_VALUE prefix size saturation MUST NOT wrap negative and bypass 500 MB cap
            val overflowXml = """
                <ListBucketResult><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated>
                  <Contents><Key>backups%2Fv1%2Fgiant1.bin</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>${Long.MAX_VALUE}</Size></Contents>
                </ListBucketResult>
            """.trimIndent()
            var putCalledOnOverflow = false
            LoopbackR2Server { req ->
                if (req.method == "PUT") putCalledOnOverflow = true
                MockResponse(200, overflowXml.toByteArray(Charsets.UTF_8))
            }.use { server ->
                val backend = DirectR2CloudBackend(InMemoryR2QuotaLedger(), allowLoopbackHttpForTest = true)
                val tmp = File.createTempFile("nagare_r2_ovf_", ".enc")
                try {
                    val bytes = ByteArray(64) { 3 }
                    tmp.writeBytes(bytes)
                    val res = backend.uploadBackup(
                        testCreds(server.baseUrl),
                        CloudUploadRequest(
                            backupId = "550e8400-e29b-41d4-a716-446655440099",
                            exportedAtEpochMs = 1_797_280_000_000L,
                            envelopeFile = tmp,
                            ciphertextSha256Hex = R2SigV4Signer.sha256Hex(bytes),
                            contentHmacHex = "c".repeat(64),
                            schemaVersion = 1,
                            txnCount = 1,
                            accountCount = 1,
                        ),
                    )
                    assertTrue(res is CloudHttpResult.NonRetryableError)
                    assertEquals(507, (res as CloudHttpResult.NonRetryableError).statusCode)
                    assertFalse(putCalledOnOverflow)
                } finally {
                    tmp.delete()
                }
            }

            // 3. Invalid UTF-8 and EncodingType mismatch both fail closed
            LoopbackR2Server { MockResponse(200, byteArrayOf(0xFF.toByte(), 0xFE.toByte())) }.use { server ->
                val res = DirectR2CloudBackend(InMemoryR2QuotaLedger(), allowLoopbackHttpForTest = true)
                    .listBackups(testCreds(server.baseUrl))
                assertTrue(res is CloudHttpResult.NonRetryableError)
            }
            LoopbackR2Server {
                MockResponse(
                    200,
                    """<ListBucketResult><IsTruncated>false</IsTruncated>
                       <Contents><Key>backups/v1/a.bin</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>10</Size></Contents>
                       </ListBucketResult>""".toByteArray(),
                )
            }.use { server ->
                val res = DirectR2CloudBackend(InMemoryR2QuotaLedger(), allowLoopbackHttpForTest = true)
                    .listBackups(testCreds(server.baseUrl))
                assertTrue(res is CloudHttpResult.NonRetryableError)
            }

            // 4. ETag MD5 fallback when x-amz-checksum-sha256 is absent (valid passes, bad fails)
            val payload = "etag-fallback-test-bytes".toByteArray(Charsets.UTF_8)
            val goodMd5 = MessageDigest.getInstance("MD5").digest(payload).joinToString("") { "%02x".format(it) }
            val key = R2SigV4Signer.buildBackupObjectKey(1_797_280_000_000L, "550e8400-e29b-41d4-a716-446655440000")
            val meta = CloudBackupMetadata(
                id = "550e8400-e29b-41d4-a716-446655440000",
                sizeBytes = payload.size.toLong(),
                ciphertextSha256 = "",
                objectKey = key,
                eTag = null,
                countsAvailable = false,
            )
            var etagToReturn = "\"$goodMd5\""
            LoopbackR2Server {
                MockResponse(200, payload, mapOf("ETag" to etagToReturn))
            }.use { server ->
                val backend = DirectR2CloudBackend(InMemoryR2QuotaLedger(), allowLoopbackHttpForTest = true)
                assertTrue(backend.downloadBackup(testCreds(server.baseUrl), meta) is CloudHttpResult.Success)
                etagToReturn = "\"00000000000000000000000000000000\""
                assertTrue(backend.downloadBackup(testCreds(server.baseUrl), meta) is CloudHttpResult.NonRetryableError)
            }

            // 5. Class A local cap blocks upload BEFORE any HTTP call
            val exhaustedLedger = InMemoryR2QuotaLedger(classACap = 0L)
            val tmp = File.createTempFile("nagare_r2_ca_", ".enc")
            try {
                val bytes = ByteArray(32) { 1 }
                tmp.writeBytes(bytes)
                val res = DirectR2CloudBackend(exhaustedLedger, allowLoopbackHttpForTest = true).uploadBackup(
                    testCreds("http://127.0.0.1:1"),
                    CloudUploadRequest(
                        backupId = "550e8400-e29b-41d4-a716-446655440099",
                        exportedAtEpochMs = 1_797_280_000_000L,
                        envelopeFile = tmp,
                        ciphertextSha256Hex = R2SigV4Signer.sha256Hex(bytes),
                        contentHmacHex = "d".repeat(64),
                        schemaVersion = 1,
                        txnCount = 1,
                        accountCount = 1,
                    ),
                )
                assertTrue(res is CloudHttpResult.NonRetryableError)
                assertEquals(429, (res as CloudHttpResult.NonRetryableError).statusCode)
            } finally {
                tmp.delete()
            }
        }
}
