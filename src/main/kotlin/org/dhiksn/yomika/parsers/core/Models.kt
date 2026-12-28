package org.dhiksn.yomika.parsers.core

/**
 * Lightweight manga card shown in list/browse pages.
 */
data class MangaItem(
    val title: String,
    val slug: String,
    val cover: String? = null,
    val type: String? = null,
    val status: String? = null,
    val latestChapter: String? = null,
    val rating: Double? = null,
    val contentRating: String? = null,
    val updatedAt: String? = null,
    val source: String,
    val genres: List<String> = emptyList(),
    val id: String? = null,
)

/**
 * Genre tag.
 */
data class Genre(
    val name: String,
    val slug: String,
)

/**
 * Chapter entry inside MangaDetails.
 */
data class Chapter(
    /** Internal id used to fetch pages (UUID for some sources, chapter number for others). */
    val id: String?,
    /** Used as the URL parameter when calling getPages(). */
    val slug: String,
    val chapterNumber: Float?,
    val title: String,
    val uploadDate: String?,
)

/**
 * Series / multi-part reference entry inside MangaDetails.
 */
data class SeriesItem(
    val title: String,
    val slug: String? = null,
)

/**
 * Full manga detail page.
 */
data class MangaDetails(
    val source: String,
    val title: String,
    val slug: String,
    val altTitle: String?,
    val cover: String?,
    val synopsis: String?,
    val author: String?,
    val year: String?,
    val status: String?,
    val type: String?,
    val rating: Double?,
    val genres: List<Genre>,
    val totalChapters: Int,
    val chapters: List<Chapter>,
    val similar: List<MangaItem>,
    val id: String? = null,
    val series: List<SeriesItem> = emptyList(),
)

/**
 * Single image page inside a chapter.
 */
data class MangaPage(
    val page: Int,
    val url: String,
)

/**
 * Chapter pages response.
 */
data class ChapterPages(
    val source: String,
    val title: String,
    val slug: String,
    val chapter: String,
    val totalPages: Int,
    val pages: List<MangaPage>,
    /** Referer header required when loading images, if any. */
    val referer: String? = null,
)

/**
 * Paginated list result.
 */
data class PagedResult<T>(
    val source: String,
    val page: Int,
    val hasNextPage: Boolean,
    val data: List<T>,
)

/**
 * Source metadata shown in the source catalog.
 */
data class SourceInfo(
    val id: String,
    val name: String,
    val lang: String,
    val baseUrl: String,
    val iconUrl: String,
    val sorts: List<SortOption>,
    val isNsfw: Boolean = false,
)

data class SortOption(
    val id: String,
    val name: String,
)
