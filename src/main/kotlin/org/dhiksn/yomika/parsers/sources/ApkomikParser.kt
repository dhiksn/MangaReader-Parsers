package org.dhiksn.yomika.parsers.sources

import org.dhiksn.yomika.parsers.core.*
import org.dhiksn.yomika.parsers.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * Parser for https://01.apkomik.com
 *
 * Apkomik runs on a WordPress Mangastream/Themesia theme with ts_reader
 * for chapter image delivery. Cards link to detail pages and images use
 * inline ts_reader.run JSON.
 */
class ApkomikParser : MangaParser {

    override val id = "apkomik"
    override val name = "Apkomik"
    override val lang = "id"
    override val baseUrl = "https://01.apkomik.com"
    override val iconUrl = "https://01.apkomik.com/wp-content/uploads/2024/02/logo.png"
    override val isNsfw = false

    private val defaultHeaders: Map<String, String>
        get() = mapOf(
            "Referer" to "$baseUrl/",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
            "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7",
        )

    private val mangaCache = ConcurrentHashMap<String, CachedMangaInfo>()

    private data class CachedMangaInfo(
        val title: String,
        val chapters: List<Chapter>,
        val cachedAt: Long = System.currentTimeMillis(),
    )

    @Volatile private var genreCache: List<Genre>? = null
    @Volatile private var genreCacheExpiresAt: Long = 0L
    private val genreIdMap = ConcurrentHashMap<String, String>() // slug / lowercase name / id -> term ID

    override fun getSupportedSorts() = listOf(
        SortOption("latest", "Terbaru"),
        SortOption("newest", "Diperbarui"),
        SortOption("popular", "Populer"),
        SortOption("az", "A-Z"),
        SortOption("za", "Z-A"),
    )

    // ── Static Genres Fallback (Apkomik term IDs) ─────────────────────────

    private val staticGenres = listOf(
        GenreTag("2268", "4-Koma", "4-koma"),
        GenreTag("14", "Action", "action"),
        GenreTag("11229", "Adult", "adult"),
        GenreTag("15", "Adventure", "adventure"),
        GenreTag("8996", "apocalypse", "apocalypse"),
        GenreTag("2", "Comedy", "comedy"),
        GenreTag("772", "Cooking", "cooking"),
        GenreTag("3741", "Crime", "crime"),
        GenreTag("45", "Demons", "demons"),
        GenreTag("3722", "Doujinshi", "doujinshi"),
        GenreTag("11", "Drama", "drama"),
        GenreTag("8803", "dungeons", "dungeons"),
        GenreTag("28", "Ecchi", "ecchi"),
        GenreTag("16", "Fantasy", "fantasy"),
        GenreTag("84", "Game", "game"),
        GenreTag("74", "Gender bender", "gender-bender"),
        GenreTag("3354", "Gore", "gore"),
        GenreTag("29", "Harem", "harem"),
        GenreTag("24", "Historical", "historical"),
        GenreTag("136", "Horror", "horror"),
        GenreTag("17", "Isekai", "isekai"),
        GenreTag("1155", "Josei", "josei"),
        GenreTag("3991", "Lolicon", "lolicon"),
        GenreTag("41", "Magic", "magic"),
        GenreTag("18", "Martial Arts", "martial-arts"),
        GenreTag("43", "Mature", "mature"),
        GenreTag("111", "Mecha", "mecha"),
        GenreTag("3386", "Medical", "medical"),
        GenreTag("1476", "Military", "military"),
        GenreTag("9299", "monsters", "monsters"),
        GenreTag("146", "Music", "music"),
        GenreTag("99", "Mystery", "mystery"),
        GenreTag("50", "One-Shot", "one-shot"),
        GenreTag("372", "Parody", "parody"),
        GenreTag("1048", "Police", "police"),
        GenreTag("6646", "Post apocalyptic", "post-apocalyptic"),
        GenreTag("90", "Psychological", "psychological"),
        GenreTag("8798", "Regression", "regression"),
        GenreTag("4017", "Reincarnation", "reincarnation"),
        GenreTag("3", "Romance", "romance"),
        GenreTag("12", "School", "school"),
        GenreTag("566", "School Life", "school-life"),
        GenreTag("85", "Sci-Fi", "sci-fi"),
        GenreTag("36", "Seinen", "seinen"),
        GenreTag("4626", "sepernatural", "sepernatural"),
        GenreTag("11883", "sh", "sh"),
        GenreTag("10359", "Shotacon", "shotacon"),
        GenreTag("53", "Shoujo", "shoujo"),
        GenreTag("31", "Shoujo Ai", "shoujo-ai"),
        GenreTag("5", "Shounen", "shounen"),
        GenreTag("2479", "Shounen Ai", "shounen-ai"),
        GenreTag("3717", "Si-fi", "si-fi"),
        GenreTag("13", "Slice of Life", "slice-of-life"),
        GenreTag("3760", "Smut", "smut"),
        GenreTag("265", "Sports", "sports"),
        GenreTag("103", "Super Power", "super-power"),
        GenreTag("19", "Supernatural", "supernatural"),
        GenreTag("6781", "Superpowers", "superpowers"),
        GenreTag("143", "Thriller", "thriller"),
        GenreTag("20", "Tragedy", "tragedy"),
        GenreTag("634", "Vampire", "vampire"),
        GenreTag("75", "Yuri", "yuri"),
        GenreTag("3894", "Zombies", "zombies"),
    )

    private data class GenreTag(val id: String, val name: String, val slug: String)

    init {
        for (g in staticGenres) {
            genreIdMap[g.slug] = g.id
            genreIdMap[g.name.lowercase()] = g.id
            genreIdMap[g.id] = g.id
        }
    }

    // ── Helper Parsing Methods ──────────────────────────────────────────────

    private fun cleanCoverUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url.replace(Regex("""[?&](resize|fit|w|h|width|height)=[^&]*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[?&]$"""), "")
    }

    private fun extractImgSrc(el: Element?): String? =
        cleanCoverUrl(el.extractCoverUrl(baseUrl))

    private val ignoredSlugs = setOf("feed", "list-mode", "category", "page", "genres", "genre")

    private fun slugFromDetailUrl(href: String?): String? {
        if (href.isNullOrBlank()) return null
        val match = Regex("""/manga/([^/?#]+)/?$""").find(href)
        val candidate = match?.groupValues?.get(1)?.trim() ?: return null
        if (candidate.isBlank() || candidate.startsWith("?") || candidate in ignoredSlugs) return null
        return candidate
    }

    private fun parseCardList(root: Element): List<MangaItem> {
        val items = mutableListOf<MangaItem>()
        val seen = mutableSetOf<String>()

        val elements = root.select("div.listupd .bsx")
        for (el in elements) {
            val a = el.selectFirst("a") ?: continue
            val href = a.attr("href").trim()
            val slug = slugFromDetailUrl(href) ?: continue
            if (!seen.add(slug)) continue

            val title = el.selectFirst(".tt")?.text()?.trim()
                ?.ifBlank { null }
                ?: a.attr("title").trim().ifBlank { slug }

            val cover = cleanCoverUrl(el.extractCoverUrl(baseUrl))

            // apkomik uses span.type (not span.typename like komikindo)
            val type = el.selectFirst("span.type")?.text()?.trim()?.lowercase()?.ifBlank { null }
            val statusRaw = el.selectFirst("span.status")?.text()?.trim()?.lowercase()
            val status = statusRaw?.ifBlank { null } ?: "ongoing"

            val latestChText = el.selectFirst(".epxs")?.text()?.trim()
            val latestChMatch = latestChText?.let { Regex("""Chapter\s+([0-9.]+)""", RegexOption.IGNORE_CASE).find(it) }
            val latestChapter = latestChMatch?.groupValues?.get(1)?.ifBlank { null } ?: latestChText?.ifBlank { null }

            val ratingRaw = el.selectFirst(".numscore")?.text()?.trim()
            val rating = ratingRaw?.toDoubleOrNull()

            items.add(
                MangaItem(
                    title = title,
                    slug = slug,
                    cover = cover,
                    type = type,
                    status = status,
                    latestChapter = latestChapter,
                    rating = rating,
                    source = id,
                )
            )
        }
        return items
    }

    private fun parsePagination(doc: Document, currentPage: Int): Pair<Int, Boolean> {
        val hasNext = doc.select("div.hpage a.r").isNotEmpty() ||
                      doc.select("div.pagination a.next").isNotEmpty() ||
                      doc.select("div.pagination a.r").isNotEmpty()
        val maxPage = if (hasNext) currentPage + 1 else currentPage
        return Pair(maxPage, hasNext)
    }

    // ── Public Endpoints ────────────────────────────────────────────────────

    override suspend fun getPopular(page: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = maxOf(1, page)
        val url = "$baseUrl/manga/?order=popular&page=$pageNum"
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)
        val data = parseCardList(doc)
        val (maxPage, hasNext) = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNext, data = data)
    }

    override suspend fun getLatest(page: Int, category: String): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = maxOf(1, page)
        val url = "$baseUrl/manga/?order=update&page=$pageNum"
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)
        val data = parseCardList(doc)
        val (maxPage, hasNext) = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNext, data = data)
    }

    override suspend fun search(query: String, page: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = maxOf(1, page)
        val cleanQuery = query.trim()
        val encodedQuery = java.net.URLEncoder.encode(cleanQuery, "UTF-8")
        val url = if (pageNum == 1) {
            "$baseUrl/?s=$encodedQuery"
        } else {
            "$baseUrl/page/$pageNum/?s=$encodedQuery"
        }
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)
        val data = parseCardList(doc)
        val (maxPage, hasNext) = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNext, data = data)
    }

    override suspend fun getGenres(): List<Genre> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        genreCache?.takeIf { now < genreCacheExpiresAt }?.let { return@withContext it }

        val list = mutableListOf<Genre>()
        val seenIds = mutableSetOf<String>()
        try {
            val doc = getDocument("$baseUrl/manga/", defaultHeaders, webViewVerification = false)
            doc.select("input[name='genre[]']").forEach { input ->
                val idVal = input.attr("value").trim()
                if (idVal.isBlank() || !seenIds.add(idVal)) return@forEach
                val labelEl = doc.selectFirst("label[for='${input.id()}']")
                    ?: input.nextElementSibling()
                    ?: input.closest("li")
                val label = labelEl?.text()?.trim().orEmpty()
                if (label.isNotBlank()) {
                    val slug = label.lowercase().replace(Regex("""\s+"""), "-").replace(Regex("""[^a-z0-9-]"""), "")
                    genreIdMap[slug] = idVal
                    genreIdMap[label.lowercase()] = idVal
                    genreIdMap[idVal] = idVal
                    list.add(Genre(name = label, slug = slug))
                }
            }
        } catch (e: Exception) {
            // fallback handled below
        }

        if (list.isEmpty()) {
            staticGenres.forEach { g ->
                list.add(Genre(name = g.name, slug = g.slug))
            }
        }

        list.sortBy { it.name.lowercase() }
        genreCache = list
        genreCacheExpiresAt = now + 24L * 60L * 60L * 1000L
        list
    }

    override suspend fun getByGenre(genre: String, page: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = maxOf(1, page)
        val keys = genre.split(',').map { it.trim().lowercase() }.filter { it.isNotBlank() }
        if (genreCache == null) getGenres()
        val genreParams = keys.map { key ->
            val genreId = genreIdMap[key] ?: key
            "genre%5B%5D=${java.net.URLEncoder.encode(genreId, "UTF-8")}"
        }.joinToString("&")
        val url = "$baseUrl/manga/?$genreParams&order=update&page=$pageNum"
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)
        val data = parseCardList(doc)
        val (maxPage, hasNext) = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNext, data = data)
    }

    override suspend fun getTypes(): List<String> = listOf("manga", "manhwa", "manhua")

    override suspend fun getByType(type: String, page: Int): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = maxOf(1, page)
        val cleanType = type.trim().lowercase()
        val encodedType = java.net.URLEncoder.encode(cleanType, "UTF-8")
        val url = "$baseUrl/manga/?type=$encodedType&order=update&page=$pageNum"
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)
        val data = parseCardList(doc)
        val (maxPage, hasNext) = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNext, data = data)
    }

    override suspend fun getList(
        page: Int,
        sort: String?,
        status: String?,
        genre: String?,
        type: String?,
        category: String?,
    ): PagedResult<MangaItem> = withContext(Dispatchers.IO) {
        val pageNum = maxOf(1, page)
        val order = when (sort?.lowercase()) {
            "popular" -> "popular"
            "newest" -> "latest"
            "az", "title" -> "title"
            "za", "titlereverse" -> "titlereverse"
            else -> "update"
        }

        val queryParams = mutableListOf<String>()
        if (!status.isNullOrBlank()) queryParams.add("status=${java.net.URLEncoder.encode(status.lowercase(), "UTF-8")}")
        if (!type.isNullOrBlank()) queryParams.add("type=${java.net.URLEncoder.encode(type.lowercase(), "UTF-8")}")
        if (!genre.isNullOrBlank()) {
            if (genreCache == null) getGenres()
            val genreId = genreIdMap[genre.lowercase()] ?: genre
            queryParams.add("genre%5B%5D=${java.net.URLEncoder.encode(genreId, "UTF-8")}")
        }
        queryParams.add("order=$order")
        queryParams.add("page=$pageNum")

        val url = "$baseUrl/manga/?${queryParams.joinToString("&")}"
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)
        val data = parseCardList(doc)
        val (maxPage, hasNext) = parsePagination(doc, pageNum)
        PagedResult(source = id, page = pageNum, hasNextPage = hasNext, data = data)
    }

    override suspend fun getDetails(slug: String): MangaDetails = withContext(Dispatchers.IO) {
        val cleanSlug = slug.trim()
            .replace(Regex("""^https?://[^/]+/?(manga/)?|^manga/|^/+|/+$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^/+|/+$"""), "")

        require(cleanSlug.isNotBlank()) { "Parameter slug wajib diisi" }

        val url = "$baseUrl/manga/$cleanSlug/"
        val doc = getDocument(url, defaultHeaders, webViewVerification = true)

        val title = doc.selectFirst("div.infox h1.entry-title[itemprop='name']")?.text()?.trim()
            ?: doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: cleanSlug

        val altTitle = doc.select("div.infox div.wd-full").firstOrNull {
            it.selectFirst("b")?.text()?.contains("Alternative", ignoreCase = true) == true
        }?.selectFirst("span")?.text()?.trim()?.ifBlank { null }

        val cover = cleanCoverUrl(
            doc.selectFirst("div.thumbook, div.thumb")?.extractCoverUrl(baseUrl)
                ?: doc.selectFirst("div.thumbook div.thumb img, div.thumb img")?.extractCoverUrl(baseUrl)
        )

        val synopsis = doc.selectFirst("div.infox div.entry-content-single[itemprop='description'] p")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("div.infox div.entry-content-single[itemprop='description']")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()?.ifBlank { null }

        var status: String = "ongoing"
        var type: String? = null
        var year: String? = null
        var author: String? = null

        doc.select("div.tsinfo .imptdt").forEach { impt ->
            val text = impt.text().trim()
            if (text.startsWith("status", ignoreCase = true)) {
                status = impt.selectFirst("i")?.text()?.trim()?.lowercase()?.ifBlank { null } ?: "ongoing"
            } else if (text.startsWith("type", ignoreCase = true)) {
                type = impt.selectFirst("a")?.text()?.trim()?.lowercase()
            }
        }

        doc.select("div.flex-wrap div.fmed").forEach { fmed ->
            val label = fmed.selectFirst("b")?.text()?.trim()?.lowercase() ?: ""
            val value = fmed.selectFirst("span")?.text()?.trim() ?: ""
            if (value.isNotBlank() && value != "-") {
                if (label.contains("author")) {
                    author = value
                } else if (label.contains("released")) {
                    year = Regex("""\d{4}""").find(value)?.value
                }
            }
        }

        val ratingText = doc.selectFirst("[itemprop='ratingValue']")?.attr("content")?.ifBlank { null }
            ?: doc.selectFirst("[itemprop='ratingValue']")?.text()?.trim()
            ?: doc.selectFirst(".numscore")?.text()?.trim()
        val rating = ratingText?.toDoubleOrNull()

        val genres = mutableListOf<Genre>()
        doc.select("div.infox span.mgen a[rel='tag']").forEach { el ->
            val href = el.attr("href").trim()
            val gSlug = Regex("""/genres/([^/]+)/?$""").find(href)?.groupValues?.get(1)
                ?: el.text().trim().lowercase().replace(Regex("""\s+"""), "-")
            val name = el.text().trim()
            if (name.isNotBlank()) genres.add(Genre(name = name, slug = gSlug))
        }

        val chapters = mutableListOf<Chapter>()
        doc.select("#chapterlist > ul > li[data-num]").forEach { li ->
            val a = li.selectFirst(".eph-num a") ?: li.selectFirst("a") ?: return@forEach
            val href = a.attr("href").trim()
            val chSlug = href
                .replace(Regex("""^https?://[^/]+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""^/+|/+$"""), "")

            val chNumText = li.selectFirst(".chapternum")?.text()?.trim() ?: a.text().trim()
            val chDate = li.selectFirst(".chapterdate")?.text()?.trim()

            val chNumMatch = Regex("""Chapter\s+([0-9.]+)""", RegexOption.IGNORE_CASE).find(chNumText)
            val chNum = chNumMatch?.groupValues?.get(1)?.toFloatOrNull()
                ?: li.attr("data-num").toFloatOrNull()

            chapters.add(
                Chapter(
                    id = chSlug,
                    slug = chSlug,
                    chapterNumber = chNum,
                    title = chNumText.ifBlank { "Chapter ${chNum ?: "?"}" },
                    uploadDate = chDate?.ifBlank { null },
                )
            )
        }

        mangaCache[cleanSlug] = CachedMangaInfo(title = title, chapters = chapters)

        val similar = mutableListOf<MangaItem>()
        doc.select("div.bixbox").forEach { box ->
            val heading = box.selectFirst("h2, h3")?.text()?.trim()?.lowercase() ?: ""
            if (heading.contains("related") || heading.contains("terkait")) {
                similar.addAll(parseCardList(box))
            }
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
            rating = rating,
            genres = genres,
            totalChapters = chapters.size,
            chapters = chapters,
            similar = similar,
            id = cleanSlug,
        )
    }

    override suspend fun getPages(slug: String, chapter: String, server: Int): ChapterPages = withContext(Dispatchers.IO) {
        val rawSlug = slug.trim()
        val cleanSlug = rawSlug
            .replace(Regex("""^https?://[^/]+/?(manga/)?|^manga/|^/+|/+$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^/+|/+$"""), "")
        val rawChapter = chapter.trim()

        require(cleanSlug.isNotBlank() && rawChapter.isNotBlank()) {
            "Parameter slug dan chapter wajib diisi"
        }

        var mangaTitle = cleanSlug
        var matched: Chapter? = null
        val targetUrl = if (rawSlug.startsWith("http")) {
            rawSlug
        } else if (rawChapter.startsWith("http")) {
            rawChapter
        } else {
            var cached = mangaCache[cleanSlug]
            if (cached == null) {
                getDetails(cleanSlug)
                cached = mangaCache[cleanSlug]
            }

            val chapters = cached?.chapters ?: emptyList()
            mangaTitle = cached?.title ?: cleanSlug

            // Find matching chapter in list
            val cleanChNum = rawChapter.replace(Regex("""(?i)^chapter-?"""), "").toFloatOrNull()
            matched = chapters.find { ch ->
                ch.slug.equals(rawChapter, ignoreCase = true) ||
                (cleanChNum != null && ch.chapterNumber == cleanChNum) ||
                ch.slug.equals("$cleanSlug-chapter-$rawChapter", ignoreCase = true) ||
                ch.slug.endsWith("-chapter-$rawChapter", ignoreCase = true)
            }

            if (matched != null) {
                "$baseUrl/${matched.slug}/"
            } else {
                val chParam = rawChapter.replace(Regex("""(?i)^chapter-?"""), "")
                "$baseUrl/$cleanSlug-chapter-$chParam/"
            }
        }

        val html = getHtml(targetUrl, defaultHeaders, webViewVerification = true)
        val doc = Jsoup.parse(html)

        val pageH1 = doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()

        var displayTitle = pageH1 ?: (matched?.title ?: "Chapter $rawChapter")
        if (displayTitle.matches(Regex("""(?i)^\s*chapter\s*[\d.]+\s*$"""))) {
            displayTitle = "$mangaTitle $displayTitle"
        }

        val imageUrls = mutableListOf<String>()

        for (script in doc.select("script")) {
            if (imageUrls.isNotEmpty()) break

            val data = script.data()
            if (data.contains("ts_reader.run")) {
                val jsonMatch = Regex("""ts_reader\.run\s*\(\s*(\{[\s\S]*?\})\s*\)\s*;""").find(data)
                    ?: Regex("""ts_reader\.run\((.*?)\);""", RegexOption.DOT_MATCHES_ALL).find(data)
                if (jsonMatch != null) {
                    try {
                        val root = jsonMatch.groupValues[1].parseJson().jsonObjectOrNull()
                        val sources = root?.get("sources")?.jsonArrayOrNull()
                        val serverIdx = maxOf(0, server - 1)
                        val pickedSource = sources?.let {
                            if (it.isNotEmpty()) it[minOf(serverIdx, it.size - 1)].jsonObjectOrNull() else null
                        } ?: sources?.firstOrNull()?.jsonObjectOrNull()

                        val images = pickedSource?.get("images")?.jsonArrayOrNull()
                        images?.forEach { img ->
                            val u = img.stringOrNull()?.trim()
                            if (!u.isNullOrBlank() && !imageUrls.contains(u)) {
                                imageUrls.add(u)
                            }
                        }
                    } catch (e: Exception) {
                        // ignore JSON parse error, fallback
                    }
                }
            }
        }

        // Fallback: img tags inside #readerarea
        if (imageUrls.isEmpty()) {
            doc.select("#readerarea img, div.reader-area img").forEach { img ->
                val src = extractImgSrc(img)
                if (!src.isNullOrBlank() && !imageUrls.contains(src)) {
                    imageUrls.add(src)
                }
            }
        }

        val pages = imageUrls.mapIndexed { idx, u ->
            MangaPage(page = idx + 1, url = u)
        }

        ChapterPages(
            source = id,
            title = displayTitle,
            slug = cleanSlug,
            chapter = rawChapter,
            totalPages = pages.size,
            pages = pages,
            referer = "$baseUrl/",
        )
    }
}
