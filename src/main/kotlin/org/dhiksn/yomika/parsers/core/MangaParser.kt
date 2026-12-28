package org.dhiksn.yomika.parsers.core

/**
 * Base interface every manga parser must implement.
 *
 * All suspend functions are coroutine-friendly and safe to call from any
 * CoroutineScope (IO dispatcher recommended).
 */
interface MangaParser {

    /** Unique lowercase id, e.g. "softkomik". Matches the source id used in routes. */
    val id: String

    /** Human-readable display name, e.g. "Softkomik". */
    val name: String

    /** BCP-47 language tag, e.g. "id". */
    val lang: String

    /** Base website URL without trailing slash. */
    val baseUrl: String

    /** Icon/logo URL for this source. */
    val iconUrl: String

    /** Whether this source contains adult/NSFW content by default. */
    val isNsfw: Boolean get() = false

    /** Sort options supported by this source. */
    fun getSupportedSorts(): List<SortOption>

    // ── List pages ───────────────────────────────────────────────────────────

    /**
     * Popular / trending manga list.
     * @param page 1-indexed page number
     */
    suspend fun getPopular(page: Int = 1): PagedResult<MangaItem>

    /**
     * Latest / recently updated manga list.
     * @param page 1-indexed page number
     * @param category Optional category filter (source-specific, e.g. "normal", "nsfw")
     */
    suspend fun getLatest(page: Int = 1, category: String = "all"): PagedResult<MangaItem>

    /**
     * Search manga by title query.
     */
    suspend fun search(query: String, page: Int = 1): PagedResult<MangaItem>

    // ── Filters ──────────────────────────────────────────────────────────────

    /**
     * All genres available for this source.
     */
    suspend fun getGenres(): List<Genre>

    /**
     * Manga list filtered by a single genre.
     */
    suspend fun getByGenre(genre: String, page: Int = 1): PagedResult<MangaItem>

    /**
     * Supported comic types (e.g. ["manga", "manhwa", "manhua"]).
     */
    suspend fun getTypes(): List<String>

    /**
     * Manga list filtered by type.
     */
    suspend fun getByType(type: String, page: Int = 1): PagedResult<MangaItem>

    /**
     * General manga query supporting combined filters: sort, status, genre, type, category.
     * Sources can override this to support combined filtering.
     * Default implementation delegates to getByGenre, getByType, getPopular, or getLatest.
     */
    suspend fun getList(
        page: Int = 1,
        sort: String? = null,
        status: String? = null,
        genre: String? = null,
        type: String? = null,
        category: String? = null,
    ): PagedResult<MangaItem> {
        return when {
            !genre.isNullOrEmpty() -> getByGenre(genre, page)
            !type.isNullOrEmpty() -> getByType(type, page)
            sort?.equals("popular", ignoreCase = true) == true -> getPopular(page)
            else -> getLatest(page, category ?: "all")
        }
    }

    // ── Detail & pages ───────────────────────────────────────────────────────

    /**
     * Full manga detail: synopsis, genres, chapter list, similar comics.
     * @param slug The manga slug as returned in [MangaItem.slug]
     */
    suspend fun getDetails(slug: String): MangaDetails

    /**
     * Image pages for a specific chapter.
     * @param slug   The manga slug
     * @param chapter The chapter slug/number from [Chapter.slug]
     * @param server Optional CDN server number (1-based). Ignored by sources that don't support it.
     */
    suspend fun getPages(slug: String, chapter: String, server: Int = 1): ChapterPages

    // ── Metadata ─────────────────────────────────────────────────────────────

    fun getInfo(): SourceInfo = SourceInfo(
        id = id,
        name = name,
        lang = lang,
        baseUrl = baseUrl,
        iconUrl = iconUrl,
        sorts = getSupportedSorts(),
        isNsfw = isNsfw,
    )
}
