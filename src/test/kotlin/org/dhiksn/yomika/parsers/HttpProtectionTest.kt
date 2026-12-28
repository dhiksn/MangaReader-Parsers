package org.dhiksn.yomika.parsers

import org.dhiksn.yomika.parsers.util.HttpClientConfig
import org.dhiksn.yomika.parsers.util.HttpProtection
import org.dhiksn.yomika.parsers.util.resolveUserAgent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpProtectionTest {

    @AfterTest
    fun cleanup() {
        HttpClientConfig.clearVerifiedUserAgent("https://01.apkomik.com/manga/test/")
    }

    @Test
    fun `403 cloudflare challenge is detected as captcha`() {
        val body = """
            <html><head><title>Just a moment...</title></head>
            <body><div id="challenge-running">Checking your browser</div></body></html>
        """.trimIndent()
        assertEquals(
            HttpProtection.PROTECTION_CAPTCHA,
            HttpProtection.detect(403, mapOf("server" to "cloudflare"), body),
        )
    }

    @Test
    fun `503 challenge with cf mitigated header is detected`() {
        assertEquals(
            HttpProtection.PROTECTION_CAPTCHA,
            HttpProtection.detect(
                503,
                mapOf("cf-mitigated" to "challenge"),
                "<html><body>verifying you are human</body></html>",
            ),
        )
    }

    @Test
    fun `generic html 403 still requests verification`() {
        assertEquals(
            HttpProtection.PROTECTION_CAPTCHA,
            HttpProtection.detect(
                403,
                mapOf("content-type" to "text/html"),
                "<html><body>Akses ditolak</body></html>",
            ),
        )
    }

    @Test
    fun `cloudflare blocked page is detected as blocked`() {
        val body = """
            <html><head><title>Attention Required! | Cloudflare</title></head>
            <body><h2 data-translate="blocked_why_headline">Sorry, you have been blocked</h2></body></html>
        """.trimIndent()
        assertEquals(
            HttpProtection.PROTECTION_BLOCKED,
            HttpProtection.detect(403, mapOf("server" to "cloudflare"), body),
        )
    }

    @Test
    fun `non 403 503 response is not protection`() {
        assertEquals(
            HttpProtection.PROTECTION_NOT_DETECTED,
            HttpProtection.detect(200, emptyMap(), "<html>ok</html>"),
        )
        assertEquals(
            HttpProtection.PROTECTION_NOT_DETECTED,
            HttpProtection.detect(404, emptyMap(), "<html>not found</html>"),
        )
    }

    @Test
    fun `verified user agent overrides parser user agent for same host`() {
        val url = "https://01.apkomik.com/manga/test/"
        val defaultAgent = "Mozilla/5.0 (Linux; Android 14) Chrome/124 Mobile"
        val desktopAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124"
        assertEquals(
            desktopAgent,
            resolveUserAgent(url, mapOf("User-Agent" to desktopAgent)),
        )
        HttpClientConfig.setVerifiedUserAgent(url, defaultAgent)
        assertEquals(
            defaultAgent,
            resolveUserAgent(url, mapOf("User-Agent" to desktopAgent)),
        )
        assertTrue(HttpProtection.isCloudFlareCookie("cf_clearance"))
        assertTrue(HttpProtection.isCloudFlareCookie("__cf_bm"))
        assertNull(HttpClientConfig.getVerifiedUserAgent("https://other.example/"))
    }
}
