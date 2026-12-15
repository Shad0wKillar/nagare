package pk.nagare.app.platform.cloud

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pk.nagare.core.sync.NagareBackupCrypto
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Minimal HTTP/1.1 loopback test server built solely on `java.net.ServerSocket`
 * so Android JVM unit tests need zero external HTTP server dependencies.
 */
private class MiniHttpTestServer {
    data class Req(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    data class Resp(
        val status: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()
    private val handlerRef = AtomicReference<(Req) -> Resp>({ Resp(404) })

    val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

    fun start() {
        executor.submit {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                executor.submit {
                    socket.use { s ->
                        val input = BufferedInputStream(s.getInputStream())
                        val requestLine = readAsciiLine(input) ?: return@use
                        val parts = requestLine.split(" ")
                        if (parts.size < 2) return@use
                        val method = parts[0]
                        val path = parts[1]

                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = readAsciiLine(input) ?: break
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                                    line.substring(colon + 1).trim()
                            }
                        }

                        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                        val body = ByteArray(contentLen)
                        var read = 0
                        while (read < contentLen) {
                            val n = input.read(body, read, contentLen - read)
                            if (n < 0) break
                            read += n
                        }

                        val resp = handlerRef.get().invoke(Req(method, path, headers, body))
                        val out = s.getOutputStream()
                        val sb = StringBuilder()
                        sb.append("HTTP/1.1 ${resp.status} OK\r\n")
                        sb.append("Connection: close\r\n")
                        sb.append("Content-Length: ${resp.body.size}\r\n")
                        for ((k, v) in resp.headers) {
                            sb.append("$k: $v\r\n")
                        }
                        sb.append("\r\n")
                        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                        if (resp.body.isNotEmpty()) {
                            out.write(resp.body)
                        }
                        out.flush()
                    }
                }
            }
        }
    }

    fun setHandler(handler: (Req) -> Resp) {
        handlerRef.set(handler)
    }

    fun stop() {
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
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
}

class CloudBackupClientTest {

    private lateinit var server: MiniHttpTestServer
    private val testClient = CloudBackupClient(allowLoopbackHttpForTest = true)
    private val prodClient = CloudBackupClient(allowLoopbackHttpForTest = false)
    private val testToken = "nagare_client_test_token_0123456789abcdef0123456789abcdef"

    @Before
    fun setUp() {
        server = MiniHttpTestServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun `production client rejects cleartext http endpoints`() = runBlocking {
        val res = prodClient.fetchUsage(server.baseUrl, testToken)
        assertTrue(res is CloudHttpResult.NonRetryableError)
        assertEquals(400, (res as CloudHttpResult.NonRetryableError).statusCode)
    }

    @Test
    fun `fetchUsage sends Bearer auth and decodes Worker usage response`() = runBlocking {
        val seenAuth = AtomicReference<String?>()
        server.setHandler { req ->
            seenAuth.set(req.headers["authorization"])
            val body = """
                {
                  "scope":"nagare_application_quota",
                  "month":"2026-12",
                  "classA":{"used":4,"cap":50000,"freeTierReference":1000000},
                  "classB":{"used":1,"cap":500000,"freeTierReference":10000000},
                  "deleteOps":2,
                  "storageBytes":{"reserved":1024,"committed":1024,"cap":500000000,"maxSingleEnvelope":10485760,"freeTierReference":10000000000},
                  "snapshots":{"committed":2,"pending":0,"deleting":0,"retentionLimit":15}
                }
            """.trimIndent().toByteArray()
            MiniHttpTestServer.Resp(200, mapOf("Content-Type" to "application/json"), body)
        }

        val res = testClient.fetchUsage(server.baseUrl, testToken)
        assertTrue(res is CloudHttpResult.Success)
        val usage = (res as CloudHttpResult.Success).data
        assertEquals("Bearer $testToken", seenAuth.get())
        assertEquals(4L, usage.classA.used)
        assertEquals(50_000L, usage.classA.cap)
        assertEquals(1024L, usage.storageBytes.committed)
        assertEquals(2, usage.snapshots.committed)
    }

    @Test
    fun `uploadBackupFile sends exact Content-Length and required headers without chunked encoding`() = runBlocking {
        val backupId = "00000000-0000-4000-8000-00000000a001"
        val payload = "encrypted-envelope-bytes-v1".toByteArray()
        val sha = NagareBackupCrypto.sha256Hex(payload)
        val hmac = "a".repeat(64)
        val tmpFile = File.createTempFile("nagare_upload_test_", ".enc").apply { writeBytes(payload) }

        val capturedReq = AtomicReference<MiniHttpTestServer.Req>()
        server.setHandler { req ->
            capturedReq.set(req)
            MiniHttpTestServer.Resp(201, mapOf("Content-Type" to "application/json"), """{"ok":true,"pruned":1}""".toByteArray())
        }

        try {
            val res = testClient.uploadBackupFile(
                baseUrl = server.baseUrl,
                syncToken = testToken,
                backupId = backupId,
                envelopeFile = tmpFile,
                ciphertextSha256Hex = sha,
                contentHmacHex = hmac,
                schemaVersion = 1,
                txnCount = 12,
                accountCount = 3,
            )
            assertTrue(res is CloudHttpResult.Success)
            assertEquals(1, (res as CloudHttpResult.Success).data.pruned)
            val req = capturedReq.get()
            assertEquals("PUT", req.method)
            assertEquals("/v1/backups/$backupId", req.path)
            assertEquals("application/octet-stream", req.headers["content-type"])
            assertEquals(payload.size.toString(), req.headers["content-length"])
            assertEquals(null, req.headers["transfer-encoding"])
            assertEquals("nagare_enc_v1", req.headers["x-nagare-format"])
            assertEquals(sha, req.headers["x-nagare-ciphertext-sha256"])
            assertEquals(hmac, req.headers["x-nagare-content-hmac"])
            assertEquals("1", req.headers["x-nagare-schema-version"])
            assertEquals("12", req.headers["x-nagare-txn-count"])
            assertEquals("3", req.headers["x-nagare-account-count"])
            assertArrayEquals(payload, req.body)
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun `downloadBackup verifies SHA-256 and rejects tampered transport bytes`() = runBlocking {
        val backupId = "00000000-0000-4000-8000-00000000a002"
        val goodBytes = byteArrayOf(10, 20, 30, 40, 50)
        val goodSha = NagareBackupCrypto.sha256Hex(goodBytes)
        val corruptMode = AtomicInteger(0)

        server.setHandler {
            val out = if (corruptMode.get() == 0) goodBytes else byteArrayOf(99, 20, 30, 40, 50)
            MiniHttpTestServer.Resp(
                200,
                mapOf(
                    "Content-Type" to "application/octet-stream",
                    "X-Nagare-Ciphertext-Sha256" to goodSha,
                ),
                out,
            )
        }

        val ok = testClient.downloadBackup(server.baseUrl, testToken, backupId, expectedSha256Hex = goodSha)
        assertTrue(ok is CloudHttpResult.Success)
        assertArrayEquals(goodBytes, (ok as CloudHttpResult.Success).data.envelopeBytes)

        corruptMode.set(1)
        val corrupted = testClient.downloadBackup(server.baseUrl, testToken, backupId, expectedSha256Hex = goodSha)
        assertTrue(corrupted is CloudHttpResult.NonRetryableError)
    }

    @Test
    fun `downloadBackup fails closed when no integrity digest is provided and enforces list and delete`() = runBlocking {
        val backupId = "00000000-0000-4000-8000-00000000a003"
        server.setHandler { req ->
            when {
                req.method == "GET" && req.path == "/v1/backups/$backupId" ->
                    MiniHttpTestServer.Resp(200, mapOf("Content-Type" to "application/octet-stream"), byteArrayOf(1, 2, 3))
                req.method == "GET" && req.path == "/v1/backups" ->
                    MiniHttpTestServer.Resp(
                        200,
                        mapOf("Content-Type" to "application/json"),
                        """{"backups":[{"id":"$backupId","size_bytes":3,"ciphertext_sha256":"${"a".repeat(64)}","txn_count":5}]}""".toByteArray(),
                    )
                req.method == "DELETE" && req.path == "/v1/backups/$backupId" ->
                    MiniHttpTestServer.Resp(200, mapOf("Content-Type" to "application/json"), """{"ok":true}""".toByteArray())
                else -> MiniHttpTestServer.Resp(404)
            }
        }

        // Missing both header digest and expected digest -> NonRetryableError
        val noDigest = testClient.downloadBackup(server.baseUrl, testToken, backupId, expectedSha256Hex = null)
        assertTrue(noDigest is CloudHttpResult.NonRetryableError)

        // List & delete succeed
        val list = testClient.listBackups(server.baseUrl, testToken)
        assertTrue(list is CloudHttpResult.Success)
        assertEquals(1, (list as CloudHttpResult.Success).data.size)

        val del = testClient.deleteBackup(server.baseUrl, testToken, backupId)
        assertTrue(del is CloudHttpResult.Success)

        // Invalid UUID rejected locally with 400
        val badId = testClient.deleteBackup(server.baseUrl, testToken, "not-a-uuid")
        assertTrue(badId is CloudHttpResult.NonRetryableError)
        assertEquals(400, (badId as CloudHttpResult.NonRetryableError).statusCode)
    }

    @Test
    fun `oversized 429 error body stays NonRetryableError instead of flipping to retryable`() = runBlocking {
        val backupId = "00000000-0000-4000-8000-00000000a004"
        val payload = "small-payload".toByteArray()
        val tmpFile = File.createTempFile("nagare_429_test_", ".enc").apply { writeBytes(payload) }
        val hugeErrorBody = ByteArray(100 * 1024) { 'X'.code.toByte() } // > 64 KiB MAX_ERROR_BODY_BYTES

        server.setHandler {
            MiniHttpTestServer.Resp(429, mapOf("Content-Type" to "text/plain"), hugeErrorBody)
        }

        try {
            val res = testClient.uploadBackupFile(
                baseUrl = server.baseUrl,
                syncToken = testToken,
                backupId = backupId,
                envelopeFile = tmpFile,
                ciphertextSha256Hex = NagareBackupCrypto.sha256Hex(payload),
                contentHmacHex = "b".repeat(64),
                schemaVersion = 1,
                txnCount = 1,
                accountCount = 1,
            )
            assertTrue(res is CloudHttpResult.NonRetryableError)
            assertEquals(429, (res as CloudHttpResult.NonRetryableError).statusCode)
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun `never follows redirects and classifies 429 and 507 as non-retryable while 503 is retryable`() = runBlocking {
        val redirectHits = AtomicInteger(0)
        val statusToReturn = AtomicInteger(302)

        server.setHandler { req ->
            if (req.path == "/redirect-target") {
                redirectHits.incrementAndGet()
                return@setHandler MiniHttpTestServer.Resp(200)
            }
            val code = statusToReturn.get()
            if (code == 302) {
                MiniHttpTestServer.Resp(302, mapOf("Location" to "${server.baseUrl}/redirect-target"))
            } else {
                MiniHttpTestServer.Resp(code, mapOf("Content-Type" to "application/json"), """{"error":"err-$code"}""".toByteArray())
            }
        }

        val r302 = testClient.fetchUsage(server.baseUrl, testToken)
        assertTrue(r302 is CloudHttpResult.NonRetryableError)
        assertEquals(302, (r302 as CloudHttpResult.NonRetryableError).statusCode)
        assertEquals(0, redirectHits.get())

        for (code in listOf(401, 422, 429, 507)) {
            statusToReturn.set(code)
            val res = testClient.fetchUsage(server.baseUrl, testToken)
            assertTrue("Expected NonRetryableError for HTTP $code", res is CloudHttpResult.NonRetryableError)
            assertEquals(code, (res as CloudHttpResult.NonRetryableError).statusCode)
        }

        for (code in listOf(502, 503)) {
            statusToReturn.set(code)
            val res = testClient.fetchUsage(server.baseUrl, testToken)
            assertTrue("Expected RetryableError for HTTP $code", res is CloudHttpResult.RetryableError)
            assertEquals(code, (res as CloudHttpResult.RetryableError).statusCode)
        }
    }
}
