package org.dhiksn.yomika.parsers.sources

import org.dhiksn.yomika.parsers.core.*
import org.dhiksn.yomika.parsers.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

/**
 * Parser for https://komiku.to
 *
 * Uses Komiku's public JSON REST API (/api/comics/...).
 */
class KomikuParser : MangaParser {

    override val id = "komiku"
    override val name = "Komiku"
    override val lang = "id"
    override val baseUrl = "https://komiku.to"
    override val iconUrl = "https://thumbnail.komiku.to/pub/site/0/01MAKA5PZN2AVXN6883K4DMQ35/w183.webp?w=96"
    override val isNsfw = false

    private val apiBase = "$baseUrl/api"
    private val perPage = 24

    private val defaultHeaders: Map<String, String>
        get() = mapOf(
            "Accept" to "application/json",
            "Referer" to "$baseUrl/",
        )

    @Volatile private var genreCache: List<Genre>? = null
    @Volatile private var genreCacheExpiresAt: Long = 0L

    override fun getSupportedSorts() = listOf(
        SortOption("latest", "Terbaru"),
        SortOption("new", "Diperbarui"),
        SortOption("popular", "Populer"),
        SortOption("trending", "Trending"),
        SortOption("az", "A-Z"),
    )

    // ── Private helpers ────────────────────────────────────────────────────────

    private fun parseStatus(obj: JsonObject?, key: String = "status"): String {
        val el = obj?.get(key)
        val raw = when (el) {
            is JsonObject -> el["slug"].stringOrNull() ?: el["name"].stringOrNull()
            else -> el.stringOrNull()
        }?.lowercase().orEmpty()
        return when (raw) {
            "completed" -> "completed"
            "hiatus" -> "hiatus"
            else -> "ongoing"
        }
    }

    private fun parseType(obj: JsonObject?, key: String = "type"): String? {
        val el = obj?.get(key)
        val raw = when (el) {
            is JsonObject -> el["slug"].stringOrNull() ?: el["name"].stringOrNull()
            else -> el.stringOrNull()
        }?.lowercase()
        return raw?.ifBlank { null }
    }

    private fun extractCover(item: JsonObject): String? {
        val variants = item["thumbnail"]?.jsonObjectOrNull()?.get("variants")?.jsonObjectOrNull()
        if (variants != null) {
            for (value in variants.values) {
                val url = value.stringOrNull()
                if (!url.isNullOrBlank()) return url
            }
        }
        return item["cover_photo"].stringOrNull()
    }

    private fun formatNumber(num: Double): String =
        if (num % 1.0 == 0.0) num.toInt().toString() else num.toString()

    private fun formatRelativeDate(iso: String?): String? {
        if (iso.isNullOrBlank()) return null
        val epochMs = parseChapterDate(iso)
        if (epochMs <= 0L) return iso.substringBefore('T').ifBlank { iso }

        val diffMs = System.currentTimeMillis() - epochMs
        if (diffMs < 0L) return "Baru saja"

        val diffSec = diffMs / 1000L
        val diffMin = diffSec / 60L
        val diffHour = diffMin / 60L
        val diffDay = diffHour / 24L

        return when {
            diffSec < 60L -> "Baru saja"
            diffMin < 60L -> "$diffMin menit lalu"
            diffHour < 24L -> "$diffHour jam lalu"
            diffDay < 7L -> "$diffDay hari lalu"
            else -> SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(epochMs))
        }
    }

    private fun mapListItem(item: JsonObject): MangaItem? {
        val slug = item["slug"].stringOrNull() ?: return null
        val title = item["title"].stringOrNull() ?: slug
        val cover = extractCover(item)
        val type = parseType(item)
        val status = parseStatus(item)
        val rating = item["stats"]?.jsonObjectOrNull()?.get("rating_avg")?.jsonPrimitive?.doubleOrNull
        val latestChEl = item["latest_chapter"]?.jsonObjectOrNull()?.get("number")
        val latestChDouble = latestChEl?.jsonPrimitive?.doubleOrNull
        val latestChapter = if (latestChDouble != null) {
            formatNumber(latestChDouble)
        } else {
            latestChEl.stringOrNull()
        }
        val updatedAtRaw = item["latest_chapter"]?.jsonObjectOrNull()?.get("published_at").stringOrNull()
            ?: item["updated_at"].stringOrNull()
        val updatedAt = formatRelativeDate(updatedAtRaw)
        val genres = item["genres"]?.jsonArrayOrNull()
            ?.mapNotNull { it.jsonObjectOrNull()?.get("name").stringOrNull() }
            .orEmpty()

        return MangaItem(
            title = title,
            slug = slug,
            cover = cover,
            type = type,
            status = status,
            latestChapter = latestChapter,
            rating = rating,
            updatedAt = updatedAt,
            source = id,
            genres = genres,
        )
    }

    private fun resolveSort(raw: String?): String = when (raw?.lowercase()?.trim()) {
        "latest", "update", "terbaru" -> "latest"
        "new", "newest", "baru" -> "new"
        "popular", "popularity", "views" -> "popular"
        "trending", "hot" -> "trending"
        "title", "az", "alphabetical" -> "title"
        else -> "latest"
    }

    private suspend fun fetchList(
        page: Int,
        sort: String? = null,
        type: String? = null,
        status: String? = null,
        query: String? = null,
        genres: List<String> = emptyList(),
    ): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = page.coerceAtLeast(1)
        val params = mutableListOf("page=$pageNum")
        sort?.takeIf { it.isNotBlank() }?.let { params.add("sort=${it.encodeUrl()}") }
        type?.takeIf { it.isNotBlank() }?.let { params.add("type=${it.encodeUrl()}") }
        status?.takeIf { it.isNotBlank() }?.let { params.add("status=${it.encodeUrl()}") }
        query?.takeIf { it.isNotBlank() }?.let { params.add("search=${it.encodeUrl()}") }
        for (g in genres) {
            if (g.isNotBlank()) params.add("genre=${g.encodeUrl()}")
        }

        val url = "$apiBase/comics?${params.joinToString("&")}"
        val body = getHtml(url, defaultHeaders)
        val root = body.parseJsonOrNull()?.jsonObjectOrNull()
            ?: error("Gagal memproses response dari Komiku")

        val itemsArr = root["items"]?.jsonArrayOrNull()
        val data = itemsArr?.mapNotNull { it.jsonObjectOrNull()?.let(::mapListItem) }.orEmpty()
        val total = root["total"]?.jsonPrimitive?.intOrNull ?: 0
        val maxPage = if (total > 0) ceil(total.toDouble() / perPage).toInt() else 1
        val hasNextPage = pageNum < maxPage

        // Populate genre cache from filters response when available
        val now = System.currentTimeMillis()
        if (genreCache == null || now >= genreCacheExpiresAt) {
            val filterGenres = root["filters"]?.jsonObjectOrNull()?.get("genres")?.jsonArrayOrNull()
            if (!filterGenres.isNullOrEmpty()) {
                val parsedGenres = filterGenres.mapNotNull { el ->
                    val gObj = el.jsonObjectOrNull() ?: return@mapNotNull null
                    val gName = gObj["name"].stringOrNull() ?: return@mapNotNull null
                    val gSlug = gObj["slug"].stringOrNull() ?: return@mapNotNull null
                    Genre(name = gName, slug = gSlug)
                }.sortedBy { it.name.lowercase() }
                if (parsedGenres.isNotEmpty()) {
                    genreCache = parsedGenres
                    genreCacheExpiresAt = now + 24L * 60L * 60L * 1000L
                }
            }
        }

        PagedResult(
            source = id,
            page = pageNum,
            hasNextPage = hasNextPage,
            data = data,
        )
    }

    private suspend fun resolveGenreSlugs(inputs: List<String>): List<String> {
        val genres = getGenres()
        return inputs.map { input ->
            val clean = input.trim().lowercase().replace(Regex("""\s+"""), "-")
            genres.firstOrNull { g ->
                g.slug.equals(clean, ignoreCase = true) ||
                    g.slug.equals(input.trim(), ignoreCase = true) ||
                    g.name.equals(input.trim(), ignoreCase = true)
            }?.slug ?: input.trim()
        }
    }

    // ── Public endpoints ────────────────────────────────────────────────────────

    override suspend fun getPopular(page: Int): PagedResult<MangaItem> =
        fetchList(page = page, sort = "popular")

    override suspend fun getLatest(page: Int, category: String): PagedResult<MangaItem> =
        fetchList(page = page, sort = "latest")

    override suspend fun search(query: String, page: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = page.coerceAtLeast(1)
        val q = query.trim()
        require(q.isNotBlank()) { "Parameter 'q' wajib diisi" }
        require(q.length >= 2) { "Ketik minimal 2 karakter" }

        val url = "$apiBase/search?q=${q.encodeUrl()}&page=$pageNum"
        val body = getHtml(url, defaultHeaders)
        val root = body.parseJsonOrNull()?.jsonObjectOrNull()
            ?: error("Gagal memproses response pencarian dari Komiku")

        val itemsArr = root["items"]?.jsonArrayOrNull()
        val data = itemsArr?.mapNotNull { it.jsonObjectOrNull()?.let(::mapListItem) }.orEmpty()
        val total = root["total"]?.jsonPrimitive?.intOrNull ?: 0
        val effectivePerPage = root["per_page"]?.jsonPrimitive?.intOrNull ?: perPage
        val maxPage = if (total > 0) ceil(total.toDouble() / effectivePerPage).toInt() else 1
        val hasNextPage = pageNum < maxPage

        PagedResult(
            source = id,
            page = pageNum,
            hasNextPage = hasNextPage,
            data = data,
        )
    }

    override suspend fun getGenres(): List<Genre> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        genreCache?.takeIf { now < genreCacheExpiresAt }?.let { return@withContext it }
        runCatching { fetchList(page = 1) }
        genreCache.orEmpty()
    }

    override suspend fun getTypes(): List<String> = listOf("manga", "manhwa", "manhua")

    override suspend fun getByGenre(genre: String, page: Int): PagedResult<MangaItem> {
        val rawGenres = genre.split(',').map { it.trim() }.filter { it.isNotBlank() }
        require(rawGenres.isNotEmpty()) { "Parameter 'genre' wajib diisi" }
        val slugs = resolveGenreSlugs(rawGenres)
        return fetchList(page = page, sort = "latest", genres = slugs)
    }

    override suspend fun getByType(type: String, page: Int): PagedResult<MangaItem> {
        val cleanType = type.trim().lowercase()
        require(cleanType.isNotBlank()) { "Parameter 'type' wajib diisi" }
        return fetchList(page = page, sort = "latest", type = cleanType)
    }

    override suspend fun getList(
        page: Int,
        sort: String?,
        status: String?,
        genre: String?,
        type: String?,
        category: String?,
    ): PagedResult<MangaItem> {
        val resolvedSort = resolveSort(sort)
        val genreList = if (!genre.isNullOrBlank()) {
            resolveGenreSlugs(genre.split(',').map { it.trim() }.filter { it.isNotBlank() })
        } else {
            emptyList()
        }
        return fetchList(
            page = page,
            sort = resolvedSort,
            type = type?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            status = status?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
            genres = genreList,
        )
    }

    override suspend fun getDetails(slug: String): MangaDetails = withContext(Dispatchers.IO) {
        val cleanSlug = slug.trim().trim('/').substringBefore('/').ifBlank {
            error("Parameter 'slug' wajib diisi")
        }

        val body = getHtml("$apiBase/comics/${cleanSlug.encodeUrl()}", defaultHeaders)
        val root = body.parseJsonOrNull()?.jsonObjectOrNull()
            ?: error("Gagal memproses detail manga '$cleanSlug' dari Komiku")
        val d = root["comic"]?.jsonObjectOrNull() ?: root
        val meta = d["stats"]?.jsonObjectOrNull()

        val title = d["title"].stringOrNull() ?: cleanSlug
        val altTitle = when (val alt = d["alt_titles"]) {
            is JsonArray -> alt.mapNotNull { it.stringOrNull() }.joinToString("; ").ifBlank { null }
            else -> alt.stringOrNull()
        }
        val cover = extractCover(d)
        val synopsis = d["synopsis"].stringOrNull() ?: d["summary"].stringOrNull()
        val status = parseStatus(d)
        val type = parseType(d)
        val author = d["creator"]?.jsonObjectOrNull()?.get("name").stringOrNull()
        val rating = meta?.get("rating_avg")?.jsonPrimitive?.doubleOrNull

        val genresArr = d["genres"]?.jsonArrayOrNull()
            ?: d["terms"]?.jsonObjectOrNull()?.get("genre")?.jsonArrayOrNull()
        val genres = genresArr?.mapNotNull { el ->
            val gObj = el.jsonObjectOrNull() ?: return@mapNotNull null
            val gName = gObj["name"].stringOrNull() ?: return@mapNotNull null
            val gSlug = gObj["slug"].stringOrNull()
                ?: gName.lowercase().replace(Regex("""\s+"""), "-").replace(Regex("""[^a-z0-9-]"""), "")
            Genre(name = gName, slug = gSlug)
        }.orEmpty()

        // Chapter list
        val chapters = runCatching {
            val chBody = getHtml("$apiBase/comics/${cleanSlug.encodeUrl()}/chapters", defaultHeaders)
            val chArr = chBody.parseJsonOrNull()?.jsonObjectOrNull()?.get("chapters")?.jsonArrayOrNull()
            chArr?.mapNotNull { el ->
                val ch = el.jsonObjectOrNull() ?: return@mapNotNull null
                val numDouble = ch["number"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val numStr = formatNumber(numDouble)
                val label = ch["label"].stringOrNull()
                val chTitle = if (!label.isNullOrBlank()) "Chapter $numStr - $label" else "Chapter $numStr"
                val publishedAt = ch["published_at"].stringOrNull()

                Chapter(
                    id = numStr,
                    slug = numStr,
                    chapterNumber = numDouble.toFloat(),
                    title = chTitle,
                    uploadDate = formatRelativeDate(publishedAt),
                )
            }?.sortedByDescending { it.chapterNumber ?: 0f }.orEmpty()
        }.getOrDefault(emptyList())

        // Related comics
        val similar = runCatching {
            val relBody = getHtml("$apiBase/comics/${cleanSlug.encodeUrl()}/related", defaultHeaders)
            val relArr = relBody.parseJsonOrNull()?.jsonObjectOrNull()?.get("items")?.jsonArrayOrNull()
            relArr?.mapNotNull { it.jsonObjectOrNull()?.let(::mapListItem) }.orEmpty()
        }.getOrDefault(emptyList())

        val totalChapters = meta?.get("chapter_count")?.jsonPrimitive?.intOrNull ?: chapters.size

        MangaDetails(
            source = id,
            title = title,
            slug = cleanSlug,
            altTitle = altTitle,
            cover = cover,
            synopsis = synopsis,
            author = author,
            year = null,
            status = status,
            type = type,
            rating = rating,
            genres = genres,
            totalChapters = totalChapters,
            chapters = chapters,
            similar = similar,
        )
    }

    override suspend fun getPages(slug: String, chapter: String, server: Int): ChapterPages = withContext(Dispatchers.IO) {
        val mangaSlug = slug.trim().trim('/').substringBefore('/')
        val chNum = chapter.trim().replace(Regex("""^chapter-?""", RegexOption.IGNORE_CASE), "").trim()
        require(mangaSlug.isNotBlank() && chNum.isNotBlank()) { "Parameter 'slug' dan 'chapter' wajib diisi" }
        require(chNum.toDoubleOrNull() != null) { "Chapter '$chNum' harus berupa angka" }

        val url = "$apiBase/comics/${mangaSlug.encodeUrl()}/chapters/${chNum.encodeUrl()}/pages"
        val body = getHtml(url, defaultHeaders)
        val pagesArr = body.parseJsonOrNull()?.jsonObjectOrNull()?.get("pages")?.jsonArrayOrNull()
            ?: error("Gagal memproses halaman chapter dari Komiku")

        data class RawPage(val pageNumber: Int, val part: Int, val src: String)

        val sorted = pagesArr.mapNotNull { el ->
            val obj = el.jsonObjectOrNull() ?: return@mapNotNull null
            val src = obj["src"].stringOrNull() ?: return@mapNotNull null
            val pageNumber = obj["page_number"]?.jsonPrimitive?.intOrNull ?: 0
            val part = obj["part"]?.jsonPrimitive?.intOrNull ?: 1
            RawPage(pageNumber = pageNumber, part = part, src = src)
        }.sortedWith(compareBy({ it.pageNumber }, { it.part }))

        if (sorted.isEmpty()) {
            error("Tidak ada gambar untuk chapter ini")
        }

        val pages = sorted.mapIndexed { idx, p ->
            MangaPage(page = idx + 1, url = p.src)
        }

        ChapterPages(
            source = id,
            title = "Chapter $chNum",
            slug = mangaSlug,
            chapter = chNum,
            totalPages = pages.size,
            pages = pages,
            // Komiku CDN does not require Referer (and blocks requests that send one).
            referer = null,
        )
    }

}

private fun String.encodeUrl(): String = URLEncoder.encode(this, "UTF-8")
