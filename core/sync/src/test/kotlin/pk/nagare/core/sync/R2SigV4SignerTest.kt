package pk.nagare.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.Locale

class R2SigV4SignerTest {

    @Test
    fun `official AWS S3 GET test_txt vector matches exact signature`() {
        val signed = R2SigV4Signer.signRequest(
            method = "GET",
            endpointOrigin = "https://examplebucket.s3.amazonaws.com",
            rawPath = "/test.txt",
            extraHeaders = mapOf("Range" to "bytes=0-9"),
            payloadSha256Hex = R2SigV4Signer.EMPTY_PAYLOAD_SHA256,
            accessKeyId = "AKIAIOSFODNN7EXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            timestamp = Instant.parse("2013-05-24T00:00:00Z"),
            region = "us-east-1",
            service = "s3",
        )

        assertEquals("host;range;x-amz-content-sha256;x-amz-date", signed.signedHeaders)
        assertEquals(
            "f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            signed.signature,
        )
        assertEquals(
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, " +
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, " +
                "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            signed.requestHeaders["Authorization"],
        )
    }

    @Test
    fun `official AWS S3 ListBucket query vector matches exact signature`() {
        // Deliberately pass query params out of order to verify canonical sorting
        val signed = R2SigV4Signer.signRequest(
            method = "GET",
            endpointOrigin = "https://examplebucket.s3.amazonaws.com",
            rawPath = "/",
            queryParams = listOf("prefix" to "J", "max-keys" to "2"),
            payloadSha256Hex = R2SigV4Signer.EMPTY_PAYLOAD_SHA256,
            accessKeyId = "AKIAIOSFODNN7EXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            timestamp = Instant.parse("2013-05-24T00:00:00Z"),
            region = "us-east-1",
            service = "s3",
        )

        assertEquals("https://examplebucket.s3.amazonaws.com/?max-keys=2&prefix=J", signed.requestUrl)
        assertEquals(
            "34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7",
            signed.signature,
        )
    }

    @Test
    fun `official AWS SigV4 get-vanilla-query-order-key vector matches exact signature`() {
        val signed = R2SigV4Signer.signRequest(
            method = "GET",
            endpointOrigin = "https://example.amazonaws.com",
            rawPath = "/",
            queryParams = listOf("Param2" to "value2", "Param1" to "value1"),
            payloadSha256Hex = R2SigV4Signer.EMPTY_PAYLOAD_SHA256,
            accessKeyId = "AKIDEXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            timestamp = Instant.parse("2015-08-30T12:36:00Z"),
            region = "us-east-1",
            service = "service",
        )

        assertEquals("host;x-amz-date", signed.signedHeaders)
        assertEquals(
            "b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500",
            signed.signature,
        )
    }

    @Test
    fun `official AWS SigV4 get-utf8 vector matches exact signature and S3 single-encodes special chars`() {
        // Official AWS SigV4 get-utf8.creq single-encodes /ሴ -> /%E1%88%B4 (same as S3/R2 path encoding)
        val getUtf8 = R2SigV4Signer.signRequest(
            method = "GET",
            endpointOrigin = "https://example.amazonaws.com",
            rawPath = "/\u1234",
            accessKeyId = "AKIDEXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY",
            timestamp = Instant.parse("2015-08-30T12:36:00Z"),
            region = "us-east-1",
            service = "service",
            doubleEncodeUri = false,
        )
        assertTrue(getUtf8.canonicalRequest.startsWith("GET\n/%E1%88%B4\n"))
        assertEquals("https://example.amazonaws.com/%E1%88%B4", getUtf8.requestUrl)
        assertEquals(
            "8318018e0b0f223aa2bbf98705b62bb787dc9c0e678f255a891fd03141be5d85",
            getUtf8.signature,
        )

        val s3 = R2SigV4Signer.signRequest(
            method = "GET",
            endpointOrigin = "https://0123456789abcdef0123456789abcdef.r2.cloudflarestorage.com",
            rawPath = "/my-bucket/key with space+plus~tilde/\u1234.enc",
            accessKeyId = "R2ACCESSKEY",
            secretAccessKey = "R2SECRETKEY",
            timestamp = Instant.parse("2026-12-15T01:02:03Z"),
            region = R2SigV4Signer.R2_REGION,
            service = R2SigV4Signer.S3_SERVICE,
        )
        // S3 single-encodes path segments: space -> %20, + -> %2B, ~ stays unreserved, UTF-8 encoded once
        val expectedPath = "/my-bucket/key%20with%20space%2Bplus~tilde/%E1%88%B4.enc"
        assertTrue(s3.canonicalRequest.startsWith("GET\n$expectedPath\n"))
        assertEquals(
            "https://0123456789abcdef0123456789abcdef.r2.cloudflarestorage.com$expectedPath",
            s3.requestUrl,
        )
    }

    @Test
    fun `R2 ListObjectsV2 continuation token encodes plus slash equals and sorts query parameters`() {
        val token = "1ueGcxLPRx1Tr/XYExHnhb+YLgveDs2J/wm36Hy4vbOwM="
        val signed = R2SigV4Signer.signRequest(
            method = "GET",
            endpointOrigin = "https://0123456789abcdef0123456789abcdef.r2.cloudflarestorage.com",
            rawPath = "/nagare-backups-prod",
            queryParams = listOf(
                "prefix" to "backups/v1/",
                "list-type" to "2",
                "max-keys" to "100",
                "encoding-type" to "url",
                "continuation-token" to token,
            ),
            accessKeyId = "R2ACCESSKEY",
            secretAccessKey = "R2SECRETKEY",
            timestamp = Instant.parse("2026-12-15T01:02:03Z"),
        )

        val expectedQuery =
            "continuation-token=1ueGcxLPRx1Tr%2FXYExHnhb%2BYLgveDs2J%2Fwm36Hy4vbOwM%3D" +
                "&encoding-type=url" +
                "&list-type=2" +
                "&max-keys=100" +
                "&prefix=backups%2Fv1%2F"

        assertEquals(
            "https://0123456789abcdef0123456789abcdef.r2.cloudflarestorage.com/nagare-backups-prod?$expectedQuery",
            signed.requestUrl,
        )
        assertTrue(signed.canonicalRequest.contains("\n$expectedQuery\n"))
        assertEquals("host;x-amz-content-sha256;x-amz-date", signed.signedHeaders)
        assertFalse(signed.requestHeaders.containsKey("host"))
        assertEquals(R2SigV4Signer.EMPTY_PAYLOAD_SHA256, signed.requestHeaders["x-amz-content-sha256"])
        assertEquals("20261215T010203Z", signed.requestHeaders["x-amz-date"])
    }

    @Test
    fun `R2 PUT signs x-amz-storage-class STANDARD and x-amz-checksum-sha256 and real payload hash`() {
        val body = "encrypted-envelope-payload".toByteArray(Charsets.UTF_8)
        val hex = R2SigV4Signer.sha256Hex(body)
        val b64 = R2SigV4Signer.sha256Base64(body)

        val signed = R2SigV4Signer.signRequest(
            method = "PUT",
            endpointOrigin = "http://127.0.0.1:18080",
            rawPath = "/nagare-backups/backups/v1/001797280000000_550e8400-e29b-41d4-a716-446655440000.nagare.enc",
            extraHeaders = mapOf(
                "x-amz-storage-class" to R2SigV4Signer.STORAGE_CLASS_STANDARD,
                "x-amz-checksum-sha256" to b64,
            ),
            payloadSha256Hex = hex,
            accessKeyId = "R2KEY",
            secretAccessKey = "R2SECRET",
            timestamp = Instant.parse("2026-12-15T01:02:03Z"),
        )

        assertEquals("127.0.0.1:18080", signed.hostHeader)
        assertEquals(
            "host;x-amz-checksum-sha256;x-amz-content-sha256;x-amz-date;x-amz-storage-class",
            signed.signedHeaders,
        )
        assertEquals("STANDARD", signed.requestHeaders["x-amz-storage-class"])
        assertEquals(b64, signed.requestHeaders["x-amz-checksum-sha256"])
        assertEquals(hex, signed.requestHeaders["x-amz-content-sha256"])
        assertTrue(signed.canonicalRequest.endsWith("\n$hex"))
    }

    @Test
    fun `signing is deterministic under Turkish locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val signed = R2SigV4Signer.signRequest(
                method = "GET",
                endpointOrigin = "https://examplebucket.s3.amazonaws.com",
                rawPath = "/test.txt",
                extraHeaders = mapOf("Range" to "bytes=0-9"),
                accessKeyId = "AKIAIOSFODNN7EXAMPLE",
                secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
                timestamp = Instant.parse("2013-05-24T00:00:00Z"),
                region = "us-east-1",
                service = "s3",
            )
            assertEquals(
                "f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
                signed.signature,
            )
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `endpoint and bucket validation allow valid Cloudflare R2 jurisdictions and reject unsafe inputs`() {
        val acct = "0123456789abcdef0123456789abcdef"
        assertEquals(
            "https://$acct.r2.cloudflarestorage.com",
            R2SigV4Signer.normalizeAndValidateR2Endpoint(acct.uppercase(Locale.ROOT)),
        )
        assertEquals(
            "https://$acct.r2.cloudflarestorage.com",
            R2SigV4Signer.normalizeAndValidateR2Endpoint("  https://$acct.r2.cloudflarestorage.com/  "),
        )
        assertEquals(
            "https://$acct.eu.r2.cloudflarestorage.com",
            R2SigV4Signer.normalizeAndValidateR2Endpoint("https://$acct.eu.r2.cloudflarestorage.com"),
        )
        assertEquals(
            "https://$acct.fedramp.r2.cloudflarestorage.com",
            R2SigV4Signer.normalizeAndValidateR2Endpoint("https://$acct.fedramp.r2.cloudflarestorage.com"),
        )
        assertEquals(
            "http://127.0.0.1:9999",
            R2SigV4Signer.normalizeAndValidateR2Endpoint("http://127.0.0.1:9999/", allowLoopbackHttpForTest = true),
        )

        val invalidEndpoints = listOf(
            "",
            "http://$acct.r2.cloudflarestorage.com",
            "https://evil.example.com",
            "https://$acct.r2.cloudflarestorage.com.evil.com",
            "https://$acct.r2.cloudflarestorage.com/my-bucket",
            "https://user:pass@$acct.r2.cloudflarestorage.com",
            "https://$acct.r2.cloudflarestorage.com?foo=bar",
            "https://$acct.r2.cloudflarestorage.com#frag",
            "https://$acct.ap.r2.cloudflarestorage.com",
            "http://127.0.0.1:9999", // loopback rejected when flag is false
        )
        for (bad in invalidEndpoints) {
            try {
                R2SigV4Signer.normalizeAndValidateR2Endpoint(bad)
                fail("Expected rejection for endpoint: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }

        assertEquals("nagare-backups-prod", R2SigV4Signer.normalizeAndValidateR2BucketName("  nagare-backups-prod "))
        val invalidBuckets = listOf("ab", "UpperCase", "has.dot", "-leading", "trailing-", "has/slash", "a".repeat(64))
        for (bad in invalidBuckets) {
            try {
                R2SigV4Signer.normalizeAndValidateR2BucketName(bad)
                fail("Expected rejection for bucket: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `immutable object keys round-trip cleanly and ignore probe or unrelated objects`() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        val key = R2SigV4Signer.buildBackupObjectKey(1_797_280_000_000L, uuid)
        assertEquals("backups/v1/001797280000000_$uuid.nagare.enc", key)

        val parsed = R2SigV4Signer.parseBackupObjectKey(key)
        assertNotNull(parsed)
        assertEquals(1_797_280_000_000L, parsed!!.exportedAtEpochMs)
        assertEquals(uuid, parsed.backupId)

        assertNull(R2SigV4Signer.parseBackupObjectKey(R2SigV4Signer.buildProbeObjectKey(uuid)))
        assertNull(R2SigV4Signer.parseBackupObjectKey("backups/v1/manifest.json"))
        assertNull(R2SigV4Signer.parseBackupObjectKey("other-app/file.enc"))
        assertNull(R2SigV4Signer.parseBackupObjectKey("backups/v1/001797280000000_${uuid.uppercase(Locale.ROOT)}.nagare.enc"))
    }

    @Test
    fun `sha256File streams file and matches in-memory hashes`() {
        val tmp = File.createTempFile("nagare_sigv4_", ".bin")
        try {
            val payload = ByteArray(25_000) { (it * 31).toByte() }
            tmp.writeBytes(payload)
            val digests = R2SigV4Signer.sha256File(tmp)
            assertEquals(payload.size.toLong(), digests.byteCount)
            assertEquals(R2SigV4Signer.sha256Hex(payload), digests.hexLower)
            assertEquals(R2SigV4Signer.sha256Base64(payload), digests.base64)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `rejects CR LF header injection in credentials, region, service, and extraHeaders`() {
        val origin = "https://0123456789abcdef0123456789abcdef.r2.cloudflarestorage.com"
        val badCalls: List<() -> Unit> = listOf(
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID\r\nX-Injected: evil",
                    secretAccessKey = "secret",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID/bad",
                    secretAccessKey = "secret",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID",
                    secretAccessKey = "secret\u0001bad",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID",
                    secretAccessKey = "secret\u007Fbad",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID",
                    secretAccessKey = "secret\n",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID",
                    secretAccessKey = "secret",
                    region = "auto\r\n",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    accessKeyId = "AKID",
                    secretAccessKey = "secret",
                    service = "s3,evil",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    extraHeaders = mapOf("Authorization" to "spoofed"),
                    accessKeyId = "AKID",
                    secretAccessKey = "secret",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    extraHeaders = mapOf("x-bad:name" to "val"),
                    accessKeyId = "AKID",
                    secretAccessKey = "secret",
                )
            },
            {
                R2SigV4Signer.signRequest(
                    method = "GET",
                    endpointOrigin = origin,
                    rawPath = "/",
                    extraHeaders = mapOf("x-amz-test" to "val\u0000bad"),
                    accessKeyId = "AKID",
                    secretAccessKey = "secret",
                )
            },
        )
        for (call in badCalls) {
            try {
                call()
                fail("Expected IllegalArgumentException for unsafe header/credential input")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `canonicalizeQuery sorts duplicate parameter names by encoded value`() {
        val q = R2SigV4Signer.canonicalizeQuery(
            listOf("Param1" to "value2", "Param1" to "value1", "Param1" to "a b"),
        )
        assertEquals("Param1=a%20b&Param1=value1&Param1=value2", q)
    }
}
