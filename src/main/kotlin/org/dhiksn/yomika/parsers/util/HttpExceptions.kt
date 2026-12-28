package org.dhiksn.yomika.parsers.util

import okhttp3.Headers

class HttpVerificationRequiredException(
    val url: String,
    val statusCode: Int,
    val reason: String,
    val requestHeaders: Map<String, String>,
) : Exception("HTTP $statusCode verification required for $url")

class HttpBlockedException(
    val url: String,
    val statusCode: Int,
    val requestHeaders: Map<String, String>,
) : Exception("HTTP $statusCode blocked for $url")

internal fun Headers.toHeaderMap(): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    for (i in 0 until size) {
        val name = name(i)
        if (!result.containsKey(name)) result[name] = value(i)
    }
    return result
}
