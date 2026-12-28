package org.dhiksn.yomika.parsers.util

import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.net.HttpURLConnection

/**
 * Detects HTTP 403/503 protection pages so the app can run the WebView
 * verification flow and retry the parser request afterwards.
 */
object HttpProtection {

    const val PROTECTION_NOT_DETECTED = 0
    const val PROTECTION_CAPTCHA = 1
    const val PROTECTION_BLOCKED = 2

    private const val CF_CLEARANCE = "cf_clearance"

    private val challengeSelectors = arrayOf(
        "#challenge-running",
        "#challenge-stage",
        "#cf-challenge-running",
        ".cf-browser-verification",
        "#turnstile-wrapper",
        "#cf-please-wait",
        "#challenge-error-title",
        "#challenge-error-text",
        "cf-turnstile",
        ".cf-turnstile",
        "script[src*='challenge-platform']",
        "script[src*='cdn-cgi/challenge-platform']",
    )

    fun detect(
        statusCode: Int,
        headers: Map<String, String>,
        body: String?,
    ): Int {
        if (statusCode != HttpURLConnection.HTTP_FORBIDDEN &&
            statusCode != HttpURLConnection.HTTP_UNAVAILABLE
        ) {
            return PROTECTION_NOT_DETECTED
        }

        val lowerHeaders = headers.entries.associate {
            it.key.lowercase() to it.value
        }
        val bodyLower = body?.lowercase().orEmpty()
        val document = body?.takeIf { it.isNotBlank() }?.let {
            runCatching { Jsoup.parse(it) }.getOrNull()
        }
        val title = document?.title()?.lowercase().orEmpty()

        val explicitlyBlocked = document?.selectFirst(
            "h2[data-translate=\"blocked_why_headline\"]"
        ) != null ||
            bodyLower.contains("you have been blocked") ||
            bodyLower.contains("error 1020") ||
            title.contains("access denied") ||
            (
                title.contains("attention required") &&
                    document?.selectFirst(
                        "#challenge-error-title, #challenge-error-text, " +
                            "#challenge-running, #challenge-stage, #turnstile-wrapper, " +
                            ".cf-browser-verification"
                    ) == null
                )
        if (explicitlyBlocked) return PROTECTION_BLOCKED

        val hasChallengeMarker = lowerHeaders["cf-mitigated"]
            ?.contains("challenge", ignoreCase = true) == true ||
            document?.selectFirst(challengeSelectors.joinToString(", ")) != null ||
            title.contains("just a moment") ||
            title.contains("un instant") ||
            title.contains("einen moment") ||
            title.contains("un momento") ||
            title.contains("один момент") ||
            bodyLower.contains("cf_chl_opt") ||
            bodyLower.contains("__cf_chl") ||
            bodyLower.contains("challenge-platform") ||
            bodyLower.contains("turnstile") ||
            bodyLower.contains("verifying you are human") ||
            bodyLower.contains("checking your browser")

        if (hasChallengeMarker) return PROTECTION_CAPTCHA

        // Any other HTML 403/503 is still routed through the verification page:
        // the page may be a custom captcha/challenge, and the retry will report
        // it as ineffective if verification does not unblock it.
        return PROTECTION_CAPTCHA
    }

    fun getClearanceCookie(cookieJar: CookieJar, url: String): String? {
        val httpUrl = url.toHttpUrlOrNull() ?: return null
        return cookieJar.loadForRequest(httpUrl)
            .firstOrNull { it.name == CF_CLEARANCE }
            ?.value
    }

    fun isCloudFlareCookie(name: String): Boolean {
        return name.startsWith("cf_") ||
            name.startsWith("_cf") ||
            name.startsWith("__cf") ||
            name == "csrftoken"
    }
}
