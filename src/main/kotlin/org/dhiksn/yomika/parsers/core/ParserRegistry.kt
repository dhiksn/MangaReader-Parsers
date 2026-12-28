package org.dhiksn.yomika.parsers.core

import org.dhiksn.yomika.parsers.sources.ApkomikParser
import org.dhiksn.yomika.parsers.sources.KomikuParser
import org.dhiksn.yomika.parsers.sources.LuvyaaParser

/**
 * Registry of all available parsers.
 * Call [all] to get every registered parser, or [get] to find one by id.
 */
object ParserRegistry {

    private val parsers: Map<String, MangaParser> by lazy {
        listOf(
            ApkomikParser(),
            KomikuParser(),
            LuvyaaParser(),
        ).associateBy { it.id }
    }

    /** Returns all registered parsers. */
    fun all(): List<MangaParser> = parsers.values.toList()

    /**
     * Returns the parser for the given [id] (case-insensitive),
     * or null if not found.
     */
    fun get(id: String): MangaParser? = parsers[id.lowercase()]

    /**
     * Returns source info list for all registered parsers.
     */
    fun listSources(): List<SourceInfo> = all().map { it.getInfo() }
}
