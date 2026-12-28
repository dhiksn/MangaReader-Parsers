package org.dhiksn.yomika.parsers

import org.dhiksn.yomika.parsers.core.ParserRegistry
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Live integration tests — require internet connection.
 * Each test hits the actual website and validates the response shape.
 *
 * Run: .\gradlew.bat test
 */
class ParserTest {

    // ── Registry ──────────────────────────────────────────────────────────────

    @Test
    fun `registry has apkomik and luvyaa only`() {
        val ids = ParserRegistry.all().map { it.id }.toSet()
        println("\n=== Registered Sources ===")
        ParserRegistry.all().forEach { println("  • ${it.id} → ${it.name} (${it.lang})") }
        assertEquals(setOf("apkomik", "luvyaa"), ids)
    }

    // ── Apkomik ───────────────────────────────────────────────────────────────

    @Test
    fun `apkomik - getPopular returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("apkomik")!!
        val result = parser.getPopular(page = 1)
        printResult("Apkomik Popular", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Popular list should not be empty")
        result.data.first().let {
            assertNotNull(it.title, "Title should not be null")
            assertNotNull(it.slug, "Slug should not be null")
        }
    }

    @Test
    fun `apkomik - getLatest returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("apkomik")!!
        val result = parser.getLatest(page = 1)
        printResult("Apkomik Latest", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Latest list should not be empty")
    }

    @Test
    fun `apkomik - search returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("apkomik")!!
        val result = parser.search("martial peak", page = 1)
        printResult("Apkomik Search 'martial peak'", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Search should return results")
    }

    @Test
    fun `apkomik - getGenres returns list`(): Unit = runBlocking {
        val parser = ParserRegistry.get("apkomik")!!
        val genres = parser.getGenres()
        println("\n=== Apkomik Genres (${genres.size}) ===")
        genres.take(5).forEach { println("  • ${it.name} (${it.slug})") }
        assertTrue(genres.isNotEmpty(), "Genres should not be empty")
    }

    @Test
    fun `apkomik - getDetails and getPages`(): Unit = runBlocking {
        val parser = ParserRegistry.get("apkomik")!!
        val slug = "martial-peak"
        val detail = parser.getDetails(slug)
        printDetail("Apkomik Detail", detail)
        assertNotNull(detail.title)
        assertTrue(detail.chapters.isNotEmpty(), "Chapters should not be empty")

        val chSlug = detail.chapters.last().slug
        println("\n  Fetching pages for chapter: $chSlug")
        val pages = parser.getPages(slug, chSlug)
        println("  Pages count: ${pages.totalPages}")
        assertTrue(pages.pages.isNotEmpty(), "Pages should not be empty")
        println("  Page 1 URL: ${pages.pages.first().url}")
        println("  Display title: ${pages.title}")
    }

    // ── Luvyaa ────────────────────────────────────────────────────────────────

    @Test
    fun `luvyaa - getLatest returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("luvyaa")!!
        val result = parser.getLatest(page = 1)
        printResult("Luvyaa Latest", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Latest list should not be empty")
    }

    @Test
    fun `luvyaa - getPopular returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("luvyaa")!!
        val result = parser.getPopular(page = 1)
        printResult("Luvyaa Popular", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Popular list should not be empty")
    }

    @Test
    fun `luvyaa - getByType pornhwa returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("luvyaa")!!
        assertTrue(parser.getTypes().contains("pornhwa"), "Types must contain pornhwa")
        val result = parser.getByType("pornhwa", page = 1)
        printResult("Luvyaa Pornhwa", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Pornhwa list should not be empty")
    }

    @Test
    fun `luvyaa - search returns items`(): Unit = runBlocking {
        val parser = ParserRegistry.get("luvyaa")!!
        val result = parser.search("magic", page = 1)
        printResult("Luvyaa Search (magic)", result.data.take(3))
        assertTrue(result.data.isNotEmpty(), "Search list should not be empty")
    }

    @Test
    fun `luvyaa - getDetails returns details and chapters`(): Unit = runBlocking {
        val parser = ParserRegistry.get("luvyaa")!!
        val latest = parser.getLatest(page = 1)
        val firstSlug = latest.data.first().slug
        val detail = parser.getDetails(firstSlug)
        printDetail("Luvyaa Details ($firstSlug)", detail)
        assertTrue(detail.title.isNotBlank())
        assertTrue(detail.chapters.isNotEmpty())
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun printResult(label: String, items: List<org.dhiksn.yomika.parsers.core.MangaItem>) {
        println("\n=== $label ===")
        items.forEach { item ->
            println("  • [${item.slug}] ${item.title}")
            println("    cover : ${item.cover?.take(60)}")
            println("    type  : ${item.type} | status: ${item.status} | ch: ${item.latestChapter}")
            println("    genres: ${item.genres.joinToString()}")
        }
    }

    private fun printDetail(label: String, detail: org.dhiksn.yomika.parsers.core.MangaDetails) {
        println("\n=== $label ===")
        println("  Title   : ${detail.title}")
        println("  Alt     : ${detail.altTitle}")
        println("  Author  : ${detail.author}")
        println("  Status  : ${detail.status} | Type: ${detail.type}")
        println("  Genres  : ${detail.genres.joinToString { it.name }}")
        println("  Synopsis: ${detail.synopsis?.take(80)}...")
        println("  Chapters: ${detail.totalChapters} total")
        detail.chapters.takeLast(3).forEach { ch ->
            println("    - [${ch.slug}] ${ch.title} (${ch.uploadDate})")
        }
        println("  Similar : ${detail.similar.size} items")
        detail.similar.take(5).forEach { sim ->
            println("    - [${sim.slug}] ${sim.title} (${sim.type}) cover: ${sim.cover?.take(40)}")
        }
    }
}
