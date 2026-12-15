package pk.nagare.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class CloudBackupUrlTest {

    @Test
    fun `accepts valid https worker URL, normalizes case, and strips trailing slashes and default 443`() {
        assertEquals(
            "https://nagare-sync-worker.legendatonline.workers.dev",
            CloudBackupStore.normalizeAndValidateHttpsUrl(
                "  HTTPS://Nagare-Sync-Worker.LegendAtOnline.Workers.Dev:443///  ",
            ),
        )
        assertEquals(
            "https://sync.example.com:8443/api",
            CloudBackupStore.normalizeAndValidateHttpsUrl("https://SYNC.example.com:8443/api/"),
        )
    }

    @Test
    fun `rejects cleartext http, out-of-range ports, credentials, query strings, and fragments`() {
        val badUrls = listOf(
            "",
            "http://nagare-sync-worker.legendatonline.workers.dev",
            "https://nagare-sync-worker.legendatonline.workers.dev:0",
            "https://nagare-sync-worker.legendatonline.workers.dev:70000",
            "https://user:pass@nagare-sync-worker.legendatonline.workers.dev",
            "https://nagare-sync-worker.legendatonline.workers.dev?foo=bar",
            "https://nagare-sync-worker.legendatonline.workers.dev#frag",
            "not a url",
        )
        for (url in badUrls) {
            try {
                CloudBackupStore.normalizeAndValidateHttpsUrl(url)
                fail("Expected rejection for URL: $url")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }
}
