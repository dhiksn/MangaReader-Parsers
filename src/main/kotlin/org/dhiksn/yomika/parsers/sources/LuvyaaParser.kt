package org.dhiksn.yomika.parsers.sources

import org.dhiksn.yomika.parsers.core.*
import org.dhiksn.yomika.parsers.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jsoup.nodes.Document
import java.net.URLEncoder

/**
 * Parser for https://v7.luvyaa.co
 *
 * Uses HTML scraping on /komik listings & detail pages plus JSON APIs for
 * paginated chapters and chapter images.
 */
class LuvyaaParser : MangaParser {

    override val id = "luvyaa"
    override val name = "Luvyaa"
    override val lang = "id"
    override val baseUrl = "https://v7.luvyaa.co"
    override val iconUrl = "https://v7.luvyaa.co/favicon.ico"
    override val isNsfw = false

    private val defaultHeaders: Map<String, String>
        get() = mapOf(
            "Referer" to "$baseUrl/",
            "User-Agent" to DESKTOP_UA,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
            "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7",
        )

    @Volatile private var genreCache: List<Genre>? = null

    override fun getSupportedSorts() = listOf(
        SortOption("latest", "Terbaru"),
        SortOption("popular", "Terpopuler"),
        SortOption("rating", "Rating"),
        SortOption("chapters", "Chapter Terbanyak"),
        SortOption("az", "A-Z"),
    )

    // ── Private helpers ────────────────────────────────────────────────────────

    private fun absUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        return if (trimmed.startsWith("/")) "$baseUrl$trimmed" else "$baseUrl/$trimmed"
    }

    private fun slugFromUrl(href: String?): String? {
        if (href.isNullOrBlank()) return null
        return Regex("""/komik/([^/?#]+)""").find(href)?.groupValues?.get(1)?.ifBlank { null }
    }

    private fun resolveSort(raw: String?): String = when (raw?.lowercase()?.trim()) {
        "latest", "update", "newest", "new" -> ""
        "popular", "popularity" -> "popular"
        "rating" -> "rating"
        "chapters" -> "chapters"
        "az", "title" -> "title"
        else -> ""
    }

    private fun parseTypeFromText(text: String?): String? {
        val lower = text?.lowercase() ?: return null
        return when {
            "manhwa" in lower -> "manhwa"
            "manhua" in lower -> "manhua"
            "manga" in lower -> "manga"
            else -> null
        }
    }

    private fun parseStatusFromText(text: String?): String? {
        val lower = text?.lowercase() ?: return null
        return when {
            "ongoing" in lower -> "ongoing"
            "completed" in lower || "tamat" in lower -> "completed"
            "hiatus" in lower -> "hiatus"
            "cancelled" in lower || "dibatalkan" in lower -> "cancelled"
            else -> null
        }
    }

    private fun parsePagination(doc: Document, currentPage: Int): Boolean {
        var maxPage = currentPage
        val pageLinks = doc.select("a[href*='page=']")
        for (el in pageLinks) {
            val match = Regex("""[?&]page=(\d+)""").find(el.attr("href"))
            val n = match?.groupValues?.get(1)?.toIntOrNull()
            if (n != null && n > maxPage) maxPage = n
        }
        val hasNextText = pageLinks.any { Regex("""berikutnya|next""", RegexOption.IGNORE_CASE).containsMatchIn(it.text()) }
        return hasNextText || maxPage > currentPage
    }

    private fun parseCardList(doc: Document): List<MangaItem> {
        val items = mutableListOf<MangaItem>()
        val seen = mutableSetOf<String>()

        for (el in doc.select("article.ui-card")) {
            val link = el.selectFirst("a[href*='/komik/']") ?: continue
            val href = link.attr("href")
            val slug = slugFromUrl(href) ?: continue
            if (!seen.add(slug)) continue

            val title = el.selectFirst("h3 a")?.text()?.trim()?.ifBlank { null }
                ?: el.selectFirst("img")?.attr("alt")?.trim()?.ifBlank { null }
                ?: continue

            val rawCover = el.selectFirst("img.ui-card-media, img")?.attr("src")?.ifBlank { null }
                ?: el.selectFirst("img")?.attr("data-src")?.ifBlank { null }
            val cover = absUrl(rawCover)

            val typeLabel = el.selectFirst("span[title]")?.attr("title")
            val type = parseTypeFromText(typeLabel)

            val chText = el.selectFirst("a[href*='/baca/']")?.text()?.trim()?.ifBlank { null }
                ?: el.select("span").firstOrNull { Regex("""\d+\s*Ch\b""", RegexOption.IGNORE_CASE).containsMatchIn(it.text()) }?.text()?.trim()
                ?: ""
            val latestChapter = Regex("""(?:Ch\.?\s*)?([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
                .find(chText)?.groupValues?.get(1)

            items.add(
                MangaItem(
                    title = title,
                    slug = slug,
                    cover = cover,
                    type = type,
                    latestChapter = latestChapter,
                    source = id,
                )
            )
        }

        return items
    }

    private suspend fun fetchListing(url: String, pageNum: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val doc = getDocument(url, defaultHeaders)
        val data = parseCardList(doc)
        val hasNextPage = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNextPage, data = data)
    }

    private fun buildListingUrl(
        pageNum: Int,
        sort: String? = null,
        status: String? = null,
        type: String? = null,
        genre: String? = null,
        query: String? = null,
    ): String {
        val params = mutableListOf("isNsfw=true")
        val resolvedSort = resolveSort(sort)
        if (resolvedSort.isNotEmpty()) params.add("sort=${resolvedSort.encodeUrl()}")
        status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { params.add("status=${it.encodeUrl()}") }
        type?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { params.add("type=${it.encodeUrl()}") }
        query?.trim()?.takeIf { it.isNotEmpty() }?.let { params.add("q=${it.encodeUrl()}") }
        genre?.split(',')?.firstOrNull()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let {
            params.add("genre=${it.encodeUrl()}")
        }
        if (pageNum > 1) params.add("page=$pageNum")
        return "$baseUrl/komik?${params.joinToString("&")}"
    }

    // ── Public endpoints ────────────────────────────────────────────────────────

    override suspend fun getPopular(page: Int): PagedResult<MangaItem> {
        val pageNum = page.coerceAtLeast(1)
        return fetchListing(buildListingUrl(pageNum = pageNum, sort = "popular"), pageNum)
    }

    override suspend fun getLatest(page: Int, category: String): PagedResult<MangaItem> {
        val pageNum = page.coerceAtLeast(1)
        return fetchListing(buildListingUrl(pageNum = pageNum), pageNum)
    }

    override suspend fun search(query: String, page: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = page.coerceAtLeast(1)
        val q = query.trim()
        val apiUrl = "$baseUrl/api/v1/comics?search=${q.encodeUrl()}&isNsfw=true&page=$pageNum&limit=24"
        val headers = mapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "$baseUrl/",
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7",
        )
        val body = getHtml(apiUrl, headers)
        val root = body.parseJsonOrNull()?.jsonObjectOrNull()
            ?: error("Gagal mencari komik di Luvyaa")
        val itemsArr = root["data"]?.jsonArrayOrNull()

        val data = itemsArr?.mapNotNull { itemEl ->
            val obj = itemEl.jsonObjectOrNull() ?: return@mapNotNull null
            val slug = obj["publicId"].stringOrNull() ?: return@mapNotNull null
            val title = obj["title"].stringOrNull() ?: slug
            val cover = absUrl(obj["coverPath"].stringOrNull())
            val type = obj["type"].stringOrNull()?.lowercase()
            val status = obj["status"].stringOrNull()?.lowercase()
            val chNumPrim = obj["latestChapter"]?.jsonObjectOrNull()?.get("chapterNumber")
            val chNumDouble = chNumPrim?.jsonPrimitive?.doubleOrNull
            val latestChapter = if (chNumDouble != null) {
                if (chNumDouble % 1.0 == 0.0) chNumDouble.toInt().toString() else chNumDouble.toString()
            } else {
                chNumPrim.stringOrNull()
            }

            MangaItem(
                title = title,
                slug = slug,
                cover = cover,
                type = type,
                status = status,
                latestChapter = latestChapter,
                source = id,
            )
        } ?: emptyList()

        val totalPages = root["pagination"]?.jsonObjectOrNull()?.get("totalPages")?.jsonPrimitive?.intOrNull
        val hasNextPage = totalPages != null && pageNum < totalPages
        PagedResult(source = id, page = pageNum, hasNextPage = hasNextPage, data = data)
    }

    override suspend fun getGenres(): List<Genre> = withContext(Dispatchers.IO) {
        genreCache?.let { return@withContext it }
        val doc = getDocument("$baseUrl/komik?isNsfw=true", defaultHeaders)
        val genres = mutableListOf<Genre>()
        val seen = mutableSetOf<String>()

        for (el in doc.select("a[href*='/komik?genre=']")) {
            val href = el.attr("href")
            val encodedSlug = Regex("""genre=([^&]+)""").find(href)?.groupValues?.get(1) ?: continue
            val slug = runCatching { java.net.URLDecoder.decode(encodedSlug, "UTF-8") }
                .getOrDefault(encodedSlug).trim().lowercase()
            val name = el.text().trim()
            if (slug.isBlank() || name.isBlank() || !seen.add(slug)) continue
            genres.add(Genre(name = name, slug = slug))
        }

        genres.sortBy { it.name.lowercase() }
        if (genres.isNotEmpty()) {
            genreCache = genres
        }
        genres
    }

    override suspend fun getByGenre(genre: String, page: Int): PagedResult<MangaItem> {
        val pageNum = page.coerceAtLeast(1)
        val cleanGenre = genre.split(',').firstOrNull()?.trim()?.lowercase().orEmpty()
        require(cleanGenre.isNotBlank()) { "Parameter 'genre' wajib diisi" }
        return fetchListing(buildListingUrl(pageNum = pageNum, genre = cleanGenre), pageNum)
    }

    override suspend fun getTypes(): List<String> = listOf("manga", "manhwa", "manhua")

    override suspend fun getByType(type: String, page: Int): PagedResult<MangaItem> {
        val pageNum = page.coerceAtLeast(1)
        val cleanType = type.trim().lowercase()
        require(cleanType.isNotBlank()) { "Parameter 'type' wajib diisi" }
        return fetchListing(buildListingUrl(pageNum = pageNum, type = cleanType), pageNum)
    }

    override suspend fun getList(
        page: Int,
        sort: String?,
        status: String?,
        genre: String?,
        type: String?,
        category: String?,
    ): PagedResult<MangaItem> {
        val pageNum = page.coerceAtLeast(1)
        val url = buildListingUrl(
            pageNum = pageNum,
            sort = sort,
            status = status,
            type = type,
            genre = genre,
        )
        return fetchListing(url, pageNum)
    }

    override suspend fun getDetails(slug: String): MangaDetails = withContext(Dispatchers.IO) {
        val cleanSlug = slug.trim().trim('/').substringAfterLast('/').ifBlank {
            error("Parameter 'slug' wajib diisi")
        }
        val url = "$baseUrl/komik/${cleanSlug.encodeUrl()}"
        val doc = getDocument(url, defaultHeaders)

        val h1 = doc.selectFirst("h1")
        val title = h1?.text()?.trim()?.ifBlank { null } ?: cleanSlug
        val h1Next = h1?.nextElementSibling()
        val altTitleEl = if (h1Next != null && h1Next.tagName() == "p") h1Next else null
        val altTitle = altTitleEl?.text()?.replace(Regex("""\s+"""), " ")?.trim()?.ifBlank { null }

        val cover = absUrl(
            doc.selectFirst(".ui-detail-poster img")?.attr("src")?.ifBlank { null }
                ?: doc.selectFirst("img[alt='${title.replace("'", "\\'")}']")?.attr("src")?.ifBlank { null }
        )

        val synopsis = doc.selectFirst("p.whitespace-pre-line")?.text()?.replace(Regex("""\s+"""), " ")?.trim()?.ifBlank { null }
            ?: doc.select("p").firstOrNull { el ->
                if (altTitleEl != null && el === altTitleEl) return@firstOrNull false
                val t = el.text().trim()
                t.length > 40 && !el.hasClass("hidden") && !t.startsWith("Baca Komik Manga")
            }?.text()?.replace(Regex("""\s+"""), " ")?.trim()?.ifBlank { null }

        var type = parseTypeFromText(doc.selectFirst("span[title]")?.attr("title"))
        var status: String? = null
        var author: String? = null
        var year: String? = null

        for (dt in doc.select("dt")) {
            val label = dt.text().trim().lowercase()
            val dd = dt.nextElementSibling()
            if (dd == null || dd.tagName() != "dd") continue
            val value = dd.text().replace(Regex("""\s+"""), " ").trim()
            if (value.isBlank() || value == "-") continue
            when {
                label == "tipe" || label == "type" -> type = parseTypeFromText(value) ?: value.lowercase()
                label == "status" -> status = parseStatusFromText(value)
                label == "penulis" || label == "author" -> author = value
                label.contains("tahun") || label == "released" -> {
                    Regex("""\d{4}""").find(value)?.value?.let { year = it }
                }
            }
        }

        if (status == null) {
            for (span in doc.select("section span")) {
                val parsed = parseStatusFromText(span.text().trim())
                if (parsed != null) {
                    status = parsed
                    break
                }
            }
        }

        val genres = mutableListOf<Genre>()
        val seenGenres = mutableSetOf<String>()
        for (el in doc.select("a[href^='/genre/']")) {
            val name = el.text().trim()
            val genreSlug = el.attr("href")
                .replace(Regex("""^/genre/|/+$"""), "")
                .lowercase()
            if (name.isBlank() || genreSlug.isBlank() || !seenGenres.add(genreSlug)) continue
            genres.add(Genre(name = name, slug = genreSlug))
        }

        // Chapters from a.ui-chapter-row
        val chapters = mutableListOf<Chapter>()
        val seenCh = mutableSetOf<String>()
        for (el in doc.select("a.ui-chapter-row")) {
            val href = el.attr("href")
            val chId = el.attr("data-chapter-public-id").trim().ifBlank {
                href.replace(Regex("""^/baca/|/+$"""), "")
            }
            if (chId.isBlank() || !seenCh.add(chId)) continue

            val rawNum = el.attr("data-chapter-num").trim()
            val chTitleText = el.selectFirst(".chapter-title-wrap span")?.text()?.trim() ?: ""
            val chMatch = Regex("""Ch\.?\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE).find(chTitleText)
            val chNumStr = rawNum.ifBlank { chMatch?.groupValues?.get(1) ?: chId }
            val chNumFloat = chNumStr.toFloatOrNull()
            val dateRaw = el.selectFirst("time")?.text()?.trim()?.ifBlank { null }
                ?: el.selectFirst("time")?.attr("title")?.trim()?.ifBlank { null }

            chapters.add(
                Chapter(
                    id = chId,
                    slug = chId,
                    chapterNumber = chNumFloat,
                    title = "Chapter $chNumStr",
                    uploadDate = dateRaw,
                )
            )
        }

        // If chapter list is paginated, fetch remaining pages via JSON API
        if (doc.selectFirst("#chapter-load-more-btn") != null) {
            var chPage = 2
            var hasMore = true
            while (hasMore && chPage <= 20) {
                val ok = runCatching {
                    val apiUrl = "$baseUrl/api/v1/comics/${cleanSlug.encodeUrl()}/chapters?page=$chPage"
                    val body = getHtml(apiUrl, defaultHeaders)
                    val dataObj = body.parseJsonOrNull()?.jsonObjectOrNull()?.get("data")?.jsonObjectOrNull()
                    val itemsArr = dataObj?.get("items")?.jsonArrayOrNull()
                    if (itemsArr.isNullOrEmpty()) return@runCatching false

                    for (itemEl in itemsArr) {
                        val obj = itemEl.jsonObjectOrNull() ?: continue
                        val chId = obj["publicId"].stringOrNull() ?: continue
                        if (!seenCh.add(chId)) continue

                        val chNumDouble = obj["chapterNumber"]?.jsonPrimitive?.doubleOrNull
                        val chNumStr = if (chNumDouble != null) {
                            if (chNumDouble % 1.0 == 0.0) chNumDouble.toInt().toString() else chNumDouble.toString()
                        } else {
                            obj["chapterNumber"].stringOrNull() ?: chId
                        }
                        val chNumFloat = chNumStr.toFloatOrNull()
                        val createdAt = obj["createdAt"].stringOrNull()
                        val formattedDate = createdAt?.let { iso ->
                            val m = Regex("""^(\d{4})-(\d{2})-(\d{2})""").find(iso)
                            if (m != null) {
                                val months = arrayOf("", "Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des")
                                val year = m.groupValues[1]
                                val monthIdx = m.groupValues[2].toIntOrNull() ?: 0
                                val day = m.groupValues[3].toIntOrNull() ?: 0
                                if (monthIdx in 1..12 && day > 0) "$day ${months[monthIdx]} $year" else iso
                            } else {
                                iso
                            }
                        }

                        chapters.add(
                            Chapter(
                                id = chId,
                                slug = chId,
                                chapterNumber = chNumFloat,
                                title = "Chapter $chNumStr",
                                uploadDate = formattedDate,
                            )
                        )
                    }
                    hasMore = dataObj["hasMore"]?.jsonPrimitive?.booleanOrNull == true
                    chPage += 1
                    true
                }.getOrDefault(false)
                if (!ok) break
            }
        }

        // Related comics
        val similar = mutableListOf<MangaItem>()
        val seenRel = mutableSetOf<String>()
        for (el in doc.select("article.ui-card")) {
            val relHref = el.selectFirst("a[href*='/komik/']")?.attr("href") ?: continue
            val relSlug = slugFromUrl(relHref) ?: continue
            if (relSlug == cleanSlug || !seenRel.add(relSlug)) continue
            val relTitle = el.selectFirst("h3 a")?.text()?.trim()?.ifBlank { null } ?: continue
            val relCover = absUrl(el.selectFirst("img")?.attr("src")?.ifBlank { null })
            val relType = parseTypeFromText(el.selectFirst("span[title]")?.attr("title"))
            similar.add(
                MangaItem(
                    title = relTitle,
                    slug = relSlug,
                    cover = relCover,
                    type = relType,
                    source = id,
                )
            )
        }

        MangaDetails(
            source = id,
            title = title,
            slug = cleanSlug,
            altTitle = altTitle,
            cover = cover,
            synopsis = synopsis,
            author = author,
            year = year,
            status = status,
            type = type,
            rating = null,
            genres = genres,
            totalChapters = chapters.size,
            chapters = chapters,
            similar = similar,
        )
    }

    override suspend fun getPages(slug: String, chapter: String, server: Int): ChapterPages = withContext(Dispatchers.IO) {
        val rawSlug = slug.trim()
        val rawChapter = chapter.trim()
        require(rawSlug.isNotBlank()) { "Parameter 'slug' wajib diisi" }

        val chapterId: String? = when {
            rawSlug.startsWith("http") || rawSlug.startsWith("/baca/") ->
                Regex("""/baca/([^/?#]+)""").find(rawSlug)?.groupValues?.get(1)
            rawChapter.startsWith("http") || rawChapter.startsWith("/baca/") ->
                Regex("""/baca/([^/?#]+)""").find(rawChapter)?.groupValues?.get(1)
            rawChapter.isNotBlank() && !Regex("""^(?:chapter[-_\s]*)?[0-9]+(?:\.[0-9]+)?$""", RegexOption.IGNORE_CASE).matches(rawChapter) ->
                rawChapter
            rawChapter.isNotBlank() -> {
                val targetNum = rawChapter.replace(Regex("""^chapter-?""", RegexOption.IGNORE_CASE), "").toFloatOrNull()
                val details = getDetails(rawSlug)
                details.chapters.firstOrNull { ch ->
                    (targetNum != null && ch.chapterNumber == targetNum) ||
                        ch.slug.equals(rawChapter, ignoreCase = true)
                }?.slug
            }
            else -> null
        }

        if (chapterId.isNullOrBlank()) {
            throw NotFoundException("Chapter tidak ditemukan di Luvyaa")
        }

        val apiUrl = "$baseUrl/api/v1/chapters/${chapterId.encodeUrl()}/images"
        val headers = mapOf(
            "User-Agent" to DESKTOP_UA,
            "x-view-ctx" to "0",
            "Referer" to "$baseUrl/baca/$chapterId",
            "Accept" to "application/json, text/plain, */*",
            "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7",
        )

        val body = getHtml(apiUrl, headers)
        val dataObj = body.parseJsonOrNull()?.jsonObjectOrNull()?.get("data")?.jsonObjectOrNull()
            ?: error("Gagal memproses data gambar chapter dari Luvyaa")

        val imagesArr = dataObj["images"]?.jsonArrayOrNull()
        if (imagesArr.isNullOrEmpty()) {
            error("Tidak ada gambar untuk chapter ini di Luvyaa")
        }

        val pages = imagesArr.mapIndexedNotNull { idx, itemEl ->
            val imgObj = itemEl.jsonObjectOrNull()
            val rawUrl = imgObj?.get("url").stringOrNull() ?: itemEl.stringOrNull()
            var absImg = absUrl(rawUrl) ?: return@mapIndexedNotNull null

            // Preserve/append scramble param (?sc=v2_... or ?sc=v1_...) so the image loader
            // can descramble via LuvyaaDescramble.descrambleIfNeeded(url, bytes).
            if (!Regex("""[?&]sc=""").containsMatchIn(absImg)) {
                val scObj = imgObj?.get("scramble")?.jsonObjectOrNull()
                if (scObj != null) {
                    val v = scObj["v"]?.jsonPrimitive?.intOrNull
                    val s = scObj["s"]?.jsonPrimitive?.longOrNull
                    val scParam = when (v) {
                        2 -> {
                            val c = scObj["c"]?.jsonPrimitive?.intOrNull
                            val r = scObj["r"]?.jsonPrimitive?.intOrNull
                            if (s != null && c != null && r != null) "v2_${(s and 0xFFFFFFFFL).toString(16)}_${c}x${r}" else null
                        }
                        1 -> {
                            val n = scObj["n"]?.jsonPrimitive?.intOrNull
                            if (s != null && n != null) "v1_${(s and 0xFFFFFFFFL).toString(16)}_${n}" else null
                        }
                        else -> null
                    }
                    if (scParam != null) {
                        val sep = if ('?' in absImg) '&' else '?'
                        absImg = "$absImg${sep}sc=$scParam"
                    }
                }
            }

            val pageNum = imgObj?.get("pageNumber")?.jsonPrimitive?.intOrNull ?: (idx + 1)
            MangaPage(page = pageNum, url = absImg)
        }

        if (pages.isEmpty()) {
            error("Tidak ada gambar untuk chapter ini di Luvyaa")
        }

        val comicTitle = dataObj["comic"]?.jsonObjectOrNull()?.get("title").stringOrNull().orEmpty()
        val chNumPrim = dataObj["chapterNumber"]
        val chNumDouble = chNumPrim?.jsonPrimitive?.doubleOrNull
        val chNum = if (chNumDouble != null) {
            if (chNumDouble % 1.0 == 0.0) chNumDouble.toInt().toString() else chNumDouble.toString()
        } else {
            chNumPrim.stringOrNull().orEmpty()
        }
        val pageTitle = if (comicTitle.isNotBlank()) {
            "$comicTitle Chapter $chNum".trim()
        } else {
            "Chapter $chNum".trim()
        }

        ChapterPages(
            source = id,
            title = pageTitle,
            slug = rawSlug,
            chapter = rawChapter,
            totalPages = pages.size,
            pages = pages,
            referer = "$baseUrl/",
        )
    }

    /**
     * Descramble raw image bytes for a Luvyaa chapter image URL containing `?sc=...`.
     * Call this from the app's image loader / OkHttp interceptor when loading Luvyaa pages.
     */
    fun descrambleImage(url: String, inputBytes: ByteArray): ByteArray =
        LuvyaaDescramble.descrambleIfNeeded(url, inputBytes)

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}

private fun String.encodeUrl(): String = URLEncoder.encode(this, "UTF-8")
