package org.dhiksn.yomika.parsers.util

import android.content.Context
import android.content.SharedPreferences
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.HttpURLConnection
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Global HTTP client configuration. Allows setting the runtime User-Agent and DoH provider.
 */
object HttpClientConfig {
    private const val PREFS_NAME = "yomika_parser_http"
    private const val UA_KEY_PREFIX = "ua_"
    private const val COOKIE_KEY_PREFIX = "cookie_"

    @Volatile
    var defaultUserAgent: String? = null

    @Volatile
    var dohProvider: String = "none"

    @Volatile
    var customDohUrl: String? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    private val verifiedUserAgents = ConcurrentHashMap<String, String>()
    private val customCookies = ConcurrentHashMap<String, String>()

    fun init(context: Context) {
        val preferences = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = preferences
        preferences.all.forEach { (key, value) ->
            if (value !is String || value.isBlank()) return@forEach
            when {
                key.startsWith(UA_KEY_PREFIX) -> {
                    verifiedUserAgents[key.removePrefix(UA_KEY_PREFIX)] = value
                }
                key.startsWith(COOKIE_KEY_PREFIX) -> {
                    customCookies[key.removePrefix(COOKIE_KEY_PREFIX)] = value
                }
            }
        }
    }

    fun clearDnsCache() {
        SmartDns.clearCache()
    }

    fun effectiveDefaultUserAgent(): String = defaultUserAgent ?: UserAgents.CHROME_MOBILE

    fun getVerifiedUserAgent(url: String): String? {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return null
        return verifiedUserAgents[host]
    }

    fun setVerifiedUserAgent(url: String, userAgent: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return
        val clean = userAgent.trim()
        if (host.isEmpty() || clean.isEmpty()) return
        verifiedUserAgents[host] = clean
        runCatching {
            prefs?.edit()?.putString(UA_KEY_PREFIX + host, clean)?.apply()
        }
    }

    fun clearVerifiedUserAgent(url: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return
        verifiedUserAgents.remove(host)
        runCatching {
            prefs?.edit()?.remove(UA_KEY_PREFIX + host)?.apply()
        }
    }

    fun getCustomCookie(url: String): String? {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return null
        return customCookies[host]
    }

    fun setCustomCookie(url: String, cookie: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return
        val raw = cookie.trim()
        if (host.isEmpty() || raw.isEmpty()) return
        // If user pastes only the raw cf_clearance token without "name=value",
        // wrap it as "cf_clearance=<token>".
        val normalized = if (raw.contains("=")) raw else "cf_clearance=$raw"
        customCookies[host] = normalized
        runCatching {
            prefs?.edit()?.putString(COOKIE_KEY_PREFIX + host, normalized)?.apply()
        }
    }

    fun clearCustomCookie(url: String) {
        val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return
        customCookies.remove(host)
        runCatching {
            prefs?.edit()?.remove(COOKIE_KEY_PREFIX + host)?.apply()
        }
    }
}

internal fun resolveUserAgent(url: String, extraHeaders: Map<String, String>): String {
    val customUa = HttpClientConfig.getVerifiedUserAgent(url)
    if (!customUa.isNullOrBlank()) return customUa
    val headerUa = extraHeaders.entries
        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
        ?.value
        ?.trim()
    if (!headerUa.isNullOrBlank()) return headerUa
    return DEFAULT_UA
}

internal fun resolveCustomCookie(url: String): String? =
    HttpClientConfig.getCustomCookie(url)?.takeIf { it.isNotBlank() }

object UserAgents {
    const val CHROME_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.6367.82 Mobile Safari/537.36"
}

internal val DEFAULT_UA: String
    get() = HttpClientConfig.defaultUserAgent ?: UserAgents.CHROME_MOBILE

/**
 * Thread-safe in-memory cookie jar to retain session and challenge cookies
 * across requests and redirect chains.
 */
internal class MemoryCookieJar : CookieJar {
    private val allCookies = Collections.synchronizedList(mutableListOf<Cookie>())

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(allCookies) {
            val now = System.currentTimeMillis()
            for (newCookie in cookies) {
                allCookies.removeAll { it.name == newCookie.name && (it.domain == newCookie.domain || it.matches(url)) }
                if (newCookie.expiresAt > now) {
                    allCookies.add(newCookie)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()
        synchronized(allCookies) {
            val iterator = allCookies.iterator()
            while (iterator.hasNext()) {
                val c = iterator.next()
                if (c.expiresAt <= now) {
                    iterator.remove()
                } else if (c.matches(url)) {
                    result.add(c)
                }
            }
        }
        return result
    }
}

/**
 * Composite CookieJar combining Android WebView's CookieManager
 * with in-memory cookie storage for JVM/fallback environments.
 */
internal class AppCookieJar : CookieJar {
    private val memoryJar = MemoryCookieJar()

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val list = mutableListOf<Cookie>()
        val cm = runCatching { android.webkit.CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            val raw = runCatching { cm.getCookie(url.toString()) }.getOrNull()
            if (!raw.isNullOrBlank()) {
                list.addAll(raw.split(';').mapNotNull { Cookie.parse(url, it.trim()) })
            }
        }
        val mem = memoryJar.loadForRequest(url)
        for (c in mem) {
            if (list.none { it.name == c.name }) {
                list.add(c)
            }
        }
        return list
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        memoryJar.saveFromResponse(url, cookies)
        val cm = runCatching { android.webkit.CookieManager.getInstance() }.getOrNull()
        if (cm != null) {
            val urlString = url.toString()
            for (c in cookies) {
                runCatching { cm.setCookie(urlString, c.toString()) }
            }
        }
    }
}

internal val sharedCookieJar: CookieJar = AppCookieJar()

/**
 * Intelligent DNS resolver with DNS-over-HTTPS (DoH) support and automatic
 * ISP hijacking detection.
 */
internal object SmartDns : Dns {
    private val cache = ConcurrentHashMap<String, List<InetAddress>>()

    private val staticFallbacks = mapOf(
        "dns.google" to listOf("8.8.8.8", "8.8.4.4"),
        "cloudflare-dns.com" to listOf("162.159.36.1", "162.159.46.1", "162.159.132.53"),
        "dns.adguard-dns.com" to listOf("94.140.14.140", "94.140.14.141"),
    )

    private val bootstrapClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private fun tryGetByIp(ip: String): InetAddress? =
        runCatching { InetAddress.getByName(ip) }.getOrNull()

    private val cloudflareDns: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .resolvePrivateAddresses(true)
            .bootstrapDnsHosts(
                listOfNotNull(
                    tryGetByIp("162.159.36.1"),
                    tryGetByIp("162.159.46.1"),
                    tryGetByIp("162.159.132.53"),
                    tryGetByIp("1.1.1.1"),
                    tryGetByIp("1.0.0.1"),
                )
            )
            .build()
    }

    private val googleDns: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns.google/dns-query".toHttpUrl())
            .resolvePrivateAddresses(true)
            .bootstrapDnsHosts(
                listOfNotNull(
                    tryGetByIp("8.8.8.8"),
                    tryGetByIp("8.8.4.4"),
                )
            )
            .build()
    }

    private val adguardDns: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns-unfiltered.adguard.com/dns-query".toHttpUrl())
            .resolvePrivateAddresses(true)
            .bootstrapDnsHosts(
                listOfNotNull(
                    tryGetByIp("94.140.14.140"),
                    tryGetByIp("94.140.14.141"),
                )
            )
            .build()
    }

    fun clearCache() {
        cache.clear()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val cached = cache[hostname]
        if (cached != null) return cached

        val hostLower = hostname.lowercase()

        // 1. Explicit DoH provider selection
        val dohClient = when (HttpClientConfig.dohProvider) {
            "cloudflare" -> cloudflareDns
            "google" -> googleDns
            "adguard" -> adguardDns
            "custom" -> buildCustomDoh() ?: cloudflareDns
            else -> null
        }

        if (dohClient != null) {
            resolveWithDoh(dohClient, hostname, hostLower)?.let { return it }
        }

        // 2. System DNS with automatic ISP hijacking detection
        return try {
            val systemResult = Dns.SYSTEM.lookup(hostname)
            val isHijacked = systemResult.any { addr ->
                val ip = addr.hostAddress ?: ""
                ip.startsWith("202.3.218.") || ip.startsWith("36.86.63.") || ip.startsWith("118.98.") ||
                    ip.startsWith("180.250.") || ip.startsWith("103.116.") || ip == "127.0.0.1" || ip == "0.0.0.0" || ip == "::1"
            }
            if (isHijacked) {
                resolveWithDoh(cloudflareDns, hostname, hostLower)?.let { return it }
            }
            systemResult
        } catch (e: Exception) {
            resolveWithDoh(cloudflareDns, hostname, hostLower) ?: throw e
        }
    }

    private fun resolveWithDoh(primary: Dns, hostname: String, hostLower: String): List<InetAddress>? {
        val result = runCatching { primary.lookup(hostname) }.getOrNull()
        if (!result.isNullOrEmpty()) {
            cache[hostname] = result
            return result
        }
        val secondary = runCatching { googleDns.lookup(hostname) }.getOrNull()
        if (!secondary.isNullOrEmpty()) {
            cache[hostname] = secondary
            return secondary
        }
        val fb = staticFallbacks[hostLower]?.mapNotNull { tryGetByIp(it) }
        if (!fb.isNullOrEmpty()) {
            cache[hostname] = fb
            return fb
        }
        return null
    }

    private fun buildCustomDoh(): Dns? {
        val urlStr = HttpClientConfig.customDohUrl?.trim() ?: return null
        return runCatching {
            DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url(urlStr.toHttpUrl())
                .resolvePrivateAddresses(true)
                .build()
        }.getOrNull()
    }
}

/**
 * Shared OkHttp client with sensible defaults for connection pooling.
 */
internal val httpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .dns(SmartDns)
        .cookieJar(sharedCookieJar)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
}

private fun handleFailedResponse(res: okhttp3.Response, url: String): Nothing {
    if (res.code == HttpURLConnection.HTTP_NOT_FOUND) {
        throw NotFoundException("404 Not Found: $url")
    }
    error("HTTP ${res.code} for $url")
}

/**
 * Fetches the URL and returns raw HTML string.
 */
internal fun getHtml(
    url: String,
    extraHeaders: Map<String, String> = emptyMap(),
): String {
    val requestHeaders = LinkedHashMap<String, String>()
    extraHeaders.forEach { (k, v) ->
        if (!k.equals("User-Agent", ignoreCase = true)) requestHeaders[k] = v
    }
    requestHeaders["User-Agent"] = resolveUserAgent(url, extraHeaders)
    resolveCustomCookie(url)?.let { cookie ->
        if (requestHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            requestHeaders["Cookie"] = cookie
        }
    }
    val reqBuilder = Request.Builder().url(url)
    requestHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
    val req = reqBuilder.build()

    return httpClient.newCall(req).execute().use { res ->
        if (!res.isSuccessful) handleFailedResponse(res, url)
        res.body?.string() ?: error("Empty body for $url")
    }
}

/**
 * Fetches URL and parses as Jsoup Document.
 */
internal fun getDocument(
    url: String,
    extraHeaders: Map<String, String> = emptyMap(),
): Document = Jsoup.parse(getHtml(url, extraHeaders), url)

/**
 * Fetches raw bytes (e.g. for images) using the shared OkHttp client with DoH,
 * cookies, and User-Agent resolution.
 */
fun downloadBytes(
    url: String,
    extraHeaders: Map<String, String> = emptyMap(),
): ByteArray {
    val requestHeaders = LinkedHashMap<String, String>()
    extraHeaders.forEach { (k, v) ->
        if (!k.equals("User-Agent", ignoreCase = true)) requestHeaders[k] = v
    }
    requestHeaders["User-Agent"] = resolveUserAgent(url, extraHeaders)
    resolveCustomCookie(url)?.let { cookie ->
        if (requestHeaders.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            requestHeaders["Cookie"] = cookie
        }
    }
    val reqBuilder = Request.Builder()
        .url(url)
        .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
    requestHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

    return httpClient.newCall(reqBuilder.build()).execute().use { res ->
        if (!res.isSuccessful) handleFailedResponse(res, url)
        res.body?.bytes() ?: error("Empty body for $url")
    }
}

class NotFoundException(message: String) : Exception(message)
