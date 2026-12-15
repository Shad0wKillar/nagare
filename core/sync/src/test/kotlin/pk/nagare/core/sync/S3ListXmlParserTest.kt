package pk.nagare.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

class S3ListXmlParserTest {

    @Test
    fun `parses paginated ListObjectsV2 with encoding-type url and preserves continuation token verbatim`() {
        val token = "1ueGcxLPRx1Tr/XYExHnhb+YLgveDs2J/wm36Hy4vbOwM="
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- Cloudflare R2 ListObjectsV2 -->
            <ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
              <Name>nagare-backups-prod</Name>
              <Prefix>backups%2Fv1%2F</Prefix>
              <KeyCount>2</KeyCount>
              <MaxKeys>100</MaxKeys>
              <EncodingType>url</EncodingType>
              <IsTruncated>true</IsTruncated>
              <NextContinuationToken>$token</NextContinuationToken>
              <Contents>
                <Key>backups%2Fv1%2F001797280000000_550e8400-e29b-41d4-a716-446655440000.nagare.enc</Key>
                <LastModified>2026-12-15T01:23:45.000Z</LastModified>
                <ETag>&quot;d41d8cd98f00b204e9800998ecf8427e&quot;</ETag>
                <Size>45120</Size>
                <StorageClass>STANDARD</StorageClass>
                <Owner>
                  <ID>owner-123</ID>
                  <DisplayName>Nagare</DisplayName>
                </Owner>
              </Contents>
              <Contents>
                <Key>backups%2Fv1%2Ffile+with+space%2Bplus%20and%20%E1%88%B4_%F0%9F%94%92.enc</Key>
                <LastModified>2026-12-14T10:00:00Z</LastModified>
                <ETag>"abc123"</ETag>
                <Size>0</Size>
              </Contents>
              <CommonPrefixes>
                <Prefix>backups%2Fv1%2Fsub%2F</Prefix>
              </CommonPrefixes>
            </ListBucketResult>
        """.trimIndent()

        val page = S3ListXmlParser.parseListObjectsV2(xml)
        assertEquals("nagare-backups-prod", page.bucketName)
        assertEquals("backups/v1/", page.prefix)
        assertEquals("url", page.encodingType)
        assertTrue(page.isTruncated)
        // NextContinuationToken MUST NOT have '+' turned into space or be URL-decoded
        assertEquals(token, page.nextContinuationToken)
        assertEquals(2, page.objects.size)

        val first = page.objects[0]
        assertEquals("backups/v1/001797280000000_550e8400-e29b-41d4-a716-446655440000.nagare.enc", first.key)
        assertEquals(Instant.parse("2026-12-15T01:23:45.000Z").toEpochMilli(), first.lastModifiedEpochMs)
        assertEquals(45120L, first.sizeBytes)
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", first.eTag)
        assertEquals("STANDARD", first.storageClass)

        val second = page.objects[1]
        assertEquals("backups/v1/file with space+plus and \u1234_\uD83D\uDD12.enc", second.key)
        assertEquals(0L, second.sizeBytes)
        assertEquals("abc123", second.eTag)
        assertNull(second.storageClass)
    }

    @Test
    fun `parses empty bucket response with self-closing tags and namespace prefix`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <s3:ListBucketResult xmlns:s3="http://s3.amazonaws.com/doc/2006-03-01/">
              <s3:Name>empty-bucket</s3:Name>
              <s3:Prefix/>
              <s3:IsTruncated>false</s3:IsTruncated>
            </s3:ListBucketResult>
        """.trimIndent()

        val page = S3ListXmlParser.parseListObjectsV2(xml)
        assertEquals("empty-bucket", page.bucketName)
        assertEquals("", page.prefix)
        assertFalse(page.isTruncated)
        assertNull(page.nextContinuationToken)
        assertTrue(page.objects.isEmpty())
    }

    @Test
    fun `rejects XXE DOCTYPE ENTITY and Billion Laughs payloads`() {
        val xxePayloads = listOf(
            """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <ListBucketResult><Name>&xxe;</Name><IsTruncated>false</IsTruncated></ListBucketResult>
            """.trimIndent(),
            """
            <!doctype html>
            <ListBucketResult><IsTruncated>false</IsTruncated></ListBucketResult>
            """.trimIndent(),
            """
            <ListBucketResult><Name>&customEntity;</Name><IsTruncated>false</IsTruncated></ListBucketResult>
            """.trimIndent(),
            """
            <!ENTITY lol "lol">
            <ListBucketResult><IsTruncated>false</IsTruncated></ListBucketResult>
            """.trimIndent(),
        )

        for (payload in xxePayloads) {
            try {
                S3ListXmlParser.parseListObjectsV2(payload)
                fail("Expected S3XmlParseException for XXE payload")
            } catch (_: S3XmlParseException) {
                // expected
            }
        }
    }

    @Test
    fun `rejects wrong root element, malformed tags, negative size, NUL byte, and deep nesting`() {
        val badDocs = listOf(
            "<html><body>502 Bad Gateway</body></html>",
            "<ListBucketResult><IsTruncated>maybe</IsTruncated></ListBucketResult>",
            "<ListBucketResult><Contents><Key>a</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>-5</Size></Contents></ListBucketResult>",
            "<ListBucketResult><Contents><Key>a</Key><LastModified>not-a-date</LastModified><Size>10</Size></Contents></ListBucketResult>",
            "<ListBucketResult><IsTruncated>false</Name></ListBucketResult>",
            "<ListBucketResult>\u0000<IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult>" + "<a>".repeat(40) + "</a>".repeat(40) + "</ListBucketResult>",
        )

        for (doc in badDocs) {
            try {
                S3ListXmlParser.parseListObjectsV2(doc)
                fail("Expected S3XmlParseException for invalid XML: ${doc.take(60)}")
            } catch (_: S3XmlParseException) {
                // expected
            }
        }
    }

    @Test
    fun `parses S3 Error XML safely and rejects XXE inside Error XML`() {
        val errXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <Error>
              <Code>RequestTimeTooSkewed</Code>
              <Message>The difference between the request time and the server's time is too large.</Message>
            </Error>
        """.trimIndent()

        val parsed = S3ListXmlParser.parseS3Error(errXml)
        assertNotNull(parsed)
        assertEquals("RequestTimeTooSkewed", parsed!!.code)
        assertTrue(parsed.message!!.contains("difference"))

        val xxeErr = """<!DOCTYPE e [<!ENTITY a "b">]><Error><Code>&a;</Code></Error>"""
        assertNull(S3ListXmlParser.parseS3Error(xxeErr))
        assertNull(S3ListXmlParser.parseS3Error("<html>502</html>"))
        assertNull(S3ListXmlParser.parseS3Error("<Error><Code>A<X/>B</Code></Error>"))
        assertNull(S3ListXmlParser.parseS3Error("<Error><Code>A</Code></Error><Error><Code>B</Code></Error>"))
    }

    @Test
    fun `rejects multi-root XML, outside-root text, nested scalar markup, and fail-open pagination`() {
        val badDocs = listOf(
            // Second root element spoofing bucket name
            "<ListBucketResult><IsTruncated>false</IsTruncated></ListBucketResult><Other><Name>spoofed</Name></Other>",
            // Non-whitespace text outside root
            "prefix text<ListBucketResult><IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult><IsTruncated>false</IsTruncated></ListBucketResult>trailing text",
            // Nested markup inside scalar field
            "<ListBucketResult><IsTruncated>false</IsTruncated><Contents><Key>orig<X/>repl</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>10</Size></Contents></ListBucketResult>",
            // Missing required IsTruncated (must NOT default to false)
            "<ListBucketResult><Name>bucket</Name></ListBucketResult>",
            // Truncated without NextContinuationToken
            "<ListBucketResult><IsTruncated>true</IsTruncated></ListBucketResult>",
            "<ListBucketResult><IsTruncated>true</IsTruncated><NextContinuationToken/></ListBucketResult>",
            // Empty key
            "<ListBucketResult><IsTruncated>false</IsTruncated><Contents><Key/><LastModified>2026-12-15T00:00:00Z</LastModified><Size>10</Size></Contents></ListBucketResult>",
            // XML 1.0 disallowed numeric char references & literal invalid chars (including inside CDATA)
            "<ListBucketResult><Name>&#1;</Name><IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult><Name>&#xD800;</Name><IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult><Name>\u0001</Name><IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult><Name>\uD800</Name><IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult><Name><![CDATA[\u0001]]></Name><IsTruncated>false</IsTruncated></ListBucketResult>",
            "<ListBucketResult><Name><![CDATA[\uD800]]></Name><IsTruncated>false</IsTruncated></ListBucketResult>",
            // Invalid UTF-8 in encoding-type=url key
            "<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated><Contents><Key>%FF%FE</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>1</Size></Contents></ListBucketResult>",
            // Truncated percent escape
            "<ListBucketResult><EncodingType>url</EncodingType><IsTruncated>false</IsTruncated><Contents><Key>abc%2</Key><LastModified>2026-12-15T00:00:00Z</LastModified><Size>1</Size></Contents></ListBucketResult>",
        )
        for (doc in badDocs) {
            try {
                S3ListXmlParser.parseListObjectsV2(doc)
                fail("Expected S3XmlParseException for: $doc")
            } catch (_: S3XmlParseException) {
                // expected
            }
        }
    }

    @Test
    fun `handles CDATA, raw non-BMP emoji, preserves untrimmed continuation token, and enforces 1 MiB cap`() {
        val rawTokenWithSpace = "  token+with/padding=  "
        val xml = """
            <ListBucketResult>
              <EncodingType>url</EncodingType>
              <IsTruncated>true</IsTruncated>
              <NextContinuationToken><![CDATA[$rawTokenWithSpace]]></NextContinuationToken>
              <Contents>
                <Key>backups%2Fv1%2Femoji_${"\uD83D\uDD12"}.enc</Key>
                <LastModified>2026-12-15T00:00:00Z</LastModified>
                <Size>42</Size>
              </Contents>
            </ListBucketResult>
        """.trimIndent()

        val page = S3ListXmlParser.parseListObjectsV2(xml)
        assertEquals(rawTokenWithSpace, page.nextContinuationToken)
        assertEquals("backups/v1/emoji_\uD83D\uDD12.enc", page.objects.single().key)

        val hugeXml = "<ListBucketResult><Name>" + "a".repeat(S3ListXmlParser.MAX_XML_BYTES + 10) + "</Name><IsTruncated>false</IsTruncated></ListBucketResult>"
        try {
            S3ListXmlParser.parseListObjectsV2(hugeXml)
            fail("Expected S3XmlParseException for >1 MiB XML")
        } catch (_: S3XmlParseException) {
            // expected
        }

        // Direct lone-surrogate rejection in s3UrlDecode
        try {
            S3ListXmlParser.s3UrlDecode("backups/v1/\uD800bad")
            fail("Expected S3XmlParseException for lone surrogate in s3UrlDecode")
        } catch (_: S3XmlParseException) {
            // expected
        }
    }
}
