package org.dhiksn.yomika.parsers.util

import org.jsoup.nodes.Element

/**
 * Utility functions for extracting cover and image URLs from HTML Elements.
 * Designed to handle lazy loading (data-src, data-lazy-src, data-cfsrc, etc.),
 * dummy SVG placeholders (data:image/svg+xml...), relative URLs, and responsive srcsets.
 */
object ImageUtils {

    private val CANDIDATE_ATTRIBUTES = arrayOf(
        "data-src",
        "data-cfsrc",
        "data-original",
        "data-cdn",
        "data-sizes",
        "data-lazy-src",
        "data-wpfc-original-src",
        "data-srcset",
        "srcset",
        "original-src",
        "abs:src",
        "src",
    )

    fun resolveAbsoluteUrl(url: String?, baseUrl: String? = null): String? {
        if (url.isNullOrBlank()) return null
        var trimmed = url.trim().trim('\'', '"')
        if (trimmed.startsWith("data:", ignoreCase = true)) return null
        if (trimmed.contains("flags/", ignoreCase = true) || trimmed.contains("flagcdn.com", ignoreCase = true)) return null

        if (trimmed.startsWith("//")) {
            return "https:$trimmed"
        }
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        if (!baseUrl.isNullOrBlank()) {
            val cleanBase = baseUrl.trimEnd('/')
            return if (trimmed.startsWith("/")) {
                val root = Regex("""^(https?://[^/]+)""", RegexOption.IGNORE_CASE).find(cleanBase)?.groupValues?.get(1) ?: cleanBase
                "$root$trimmed"
            } else {
                "$cleanBase/$trimmed"
            }
        }
        return trimmed
    }

    fun extractFromElement(element: Element?, baseUrl: String? = null): String? {
        if (element == null) return null

        // 1. If element itself is an <img>, extract directly from it
        if (element.tagName().equals("img", ignoreCase = true)) {
            val src = extractFromImgTag(element, baseUrl)
            if (src != null) return src
        }

        // 2. Otherwise search candidate images in prioritized order
        // Prioritize images marked with post-image / uploads / cover / thumbnail classes or attrs
        val prioritizedImages = element.select(
            "img.ts-post-image, img.wp-post-image, img.attachment-medium, " +
            "img[data-src*='upload'], img[src*='upload'], " +
            "img[data-src*='cover'], img[src*='cover'], " +
            "img[data-src*='manga'], img[src*='manga'], " +
            ".thumb img, .thumbook img, .limit img, noscript img"
        )
        for (img in prioritizedImages) {
            val src = extractFromImgTag(img, baseUrl)
            if (src != null) return src
        }

        // 3. Fallback: all images inside this element, ignoring flag icons
        val allImages = element.select("img")
        for (img in allImages) {
            val src = extractFromImgTag(img, baseUrl)
            if (src != null) return src
        }

        // 4. Check CSS background-image e.g. style="background-image: url('...')"
        val style = element.attr("style").trim()
        if (style.isNotBlank()) {
            val bgMatch = Regex("""background(?:-image)?\s*:\s*url\s*\(\s*['"]?([^'"]+)['"]?\s*\)""", RegexOption.IGNORE_CASE).find(style)
            if (bgMatch != null) {
                val bgUrl = resolveAbsoluteUrl(bgMatch.groupValues[1], baseUrl ?: element.baseUri())
                if (bgUrl != null) return bgUrl
            }
        }

        return null
    }

    private fun extractFromImgTag(img: Element, baseUrl: String?): String? {
        for (attr in CANDIDATE_ATTRIBUTES) {
            val raw = img.attr(attr).trim()
            if (raw.isBlank()) continue
            if (raw.startsWith("data:", ignoreCase = true)) continue
            if (raw.contains("flags/", ignoreCase = true) || raw.contains("flagcdn.com", ignoreCase = true)) continue

            val candidate = if ((attr.contains("srcset", ignoreCase = true)) && raw.contains(" ")) {
                raw.split(",")
                    .map { it.trim().substringBefore(" ").trim() }
                    .lastOrNull { it.isNotBlank() && !it.startsWith("data:", ignoreCase = true) } ?: raw
            } else {
                raw
            }

            val resolved = resolveAbsoluteUrl(candidate, baseUrl ?: img.baseUri())
            if (resolved != null && !resolved.startsWith("data:", ignoreCase = true)) {
                return resolved
            }
        }
        return null
    }
}

/**
 * Extension helper on Element to easily extract image/cover URL.
 */
fun Element?.extractCoverUrl(baseUrl: String? = null): String? =
    ImageUtils.extractFromElement(this, baseUrl)
