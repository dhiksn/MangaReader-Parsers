package org.dhiksn.yomika.parsers.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

private class WordSet(private vararg val words: String) {
    fun anyWordIn(dateString: String): Boolean = words.any { dateString.contains(it, ignoreCase = true) }
}

/**
 * Parse a relative Indonesian/English date string (e.g. "2 jam yang lalu", "3 days ago")
 * into a Unix timestamp in milliseconds. Returns 0L if unparseable.
 */
fun parseRelativeDate(text: String?): Long {
    if (text.isNullOrBlank()) return 0L
    val d = text.lowercase(Locale.ROOT).trim()

    if (d == "baru saja" || d == "just now" || d == "right now") {
        return System.currentTimeMillis()
    }

    if ("kemarin" in d || "yesterday" in d) {
        return Calendar.getInstance().apply {
            add(Calendar.DAY_OF_MONTH, -1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    if ("hari ini" in d || "today" in d) {
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    val number = Regex("""(\d+)""").find(d)?.value?.toIntOrNull() ?: return 0L
    val cal = Calendar.getInstance()
    return when {
        WordSet("detik", "second", "seconds", "sec", "secs", "seg", "giây").anyWordIn(d) ->
            cal.apply { add(Calendar.SECOND, -number) }.timeInMillis

        WordSet("menit", "minute", "minutes", "min", "mins", "mnt", "phút").anyWordIn(d) ||
            Regex("""\b\d+\s*m\b""").containsMatchIn(d) ->
            cal.apply { add(Calendar.MINUTE, -number) }.timeInMillis

        WordSet("jam", "hour", "hours", "heure", "hora", "horas", "saat", "giờ").anyWordIn(d) ||
            Regex("""\b\d+\s*h\b""").containsMatchIn(d) ->
            cal.apply { add(Calendar.HOUR, -number) }.timeInMillis

        WordSet("hari", "day", "days", "días", "día", "jour", "gün", "ngày").anyWordIn(d) ||
            Regex("""\b\d+\s*d\b""").containsMatchIn(d) ->
            cal.apply { add(Calendar.DAY_OF_MONTH, -number) }.timeInMillis

        WordSet("minggu", "week", "weeks", "mgg", "semana", "semaine", "hafta", "tuần").anyWordIn(d) ||
            Regex("""\b\d+\s*w\b""").containsMatchIn(d) ->
            cal.apply { add(Calendar.WEEK_OF_YEAR, -number) }.timeInMillis

        WordSet("bulan", "month", "months", "bln", "mes", "meses", "mois", "ay", "tháng").anyWordIn(d) ||
            Regex("""\b\d+\s*mo\b""").containsMatchIn(d) ->
            cal.apply { add(Calendar.MONTH, -number) }.timeInMillis

        WordSet("tahun", "year", "years", "thn", "año", "años", "an", "yıl", "năm").anyWordIn(d) ||
            Regex("""\b\d+\s*y\b""").containsMatchIn(d) ->
            cal.apply { add(Calendar.YEAR, -number) }.timeInMillis

        else -> 0L
    }
}

/**
 * Converts a relative or formatted chapter date string into a Unix epoch timestamp (milliseconds).
 * Returns 0L if unparseable.
 */
fun parseChapterDate(text: String?): Long {
    if (text.isNullOrBlank()) return 0L
    var s = text.trim()

    s.toLongOrNull()?.let { num ->
        return if (num < 10_000_000_000L) num * 1000L else num
    }

    val rel = parseRelativeDate(s)
    if (rel > 0L) return rel

    s = s.replace(Regex("""(?<=\d)(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE), "")
    s = s.replace(Regex(""",(?=\S)"""), ", ")
    s = s.replace(Regex("""\s+"""), " ").trim()

    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd",
        "dd/MM/yyyy",
        "dd-MM-yyyy",
        "MM/dd/yyyy",
        "MMM d, yyyy",
        "MMM dd, yyyy",
        "MMMM d, yyyy",
        "MMMM dd, yyyy",
        "d MMM yyyy",
        "dd MMM yyyy",
        "d MMMM yyyy",
        "dd MMMM yyyy",
        "yyyy/MM/dd",
        "yyyy.MM.dd",
        "dd.MM.yyyy",
        "d MMMM, yyyy",
    )

    val locales = listOf(Locale.US, Locale.ENGLISH, Locale.forLanguageTag("id-ID"))
    for (pat in patterns) {
        for (loc in locales) {
            try {
                val sdf = SimpleDateFormat(pat, loc).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                    isLenient = true
                }
                val parsed = sdf.parse(s)
                if (parsed != null && parsed.time > 0L) return parsed.time
            } catch (_: Exception) {}
        }
    }

    val monthMap = mapOf(
        "januari" to 1, "jan" to 1,
        "februari" to 2, "feb" to 2,
        "maret" to 3, "mar" to 3,
        "april" to 4, "apr" to 4,
        "mei" to 5, "may" to 5,
        "juni" to 6, "jun" to 6,
        "juli" to 7, "jul" to 7,
        "agustus" to 8, "agu" to 8, "agt" to 8, "aug" to 8, "august" to 8,
        "september" to 9, "sep" to 9, "sept" to 9,
        "oktober" to 10, "okt" to 10, "oct" to 10, "october" to 10,
        "november" to 11, "nov" to 11,
        "desember" to 12, "des" to 12, "dec" to 12, "december" to 12,
    )

    val lower = s.lowercase(Locale.ROOT)
    var detectedMonth: Int? = null
    for ((k, v) in monthMap) {
        if (Regex("""\b${Regex.escape(k)}\b""").containsMatchIn(lower)) {
            detectedMonth = v
            break
        }
    }

    if (detectedMonth != null) {
        val numbers = Regex("""\d+""").findAll(s).mapNotNull { it.value.toIntOrNull() }.toList()
        if (numbers.size >= 2) {
            var day = numbers[0]
            var year = numbers[1]
            if (day >= 1000) {
                val tmp = day
                day = year
                year = tmp
            }
            if (year < 100) year += 2000
            if (day in 1..31 && year in 1990..2100) {
                return Calendar.getInstance().apply {
                    set(year, detectedMonth - 1, day, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
        } else if (numbers.size == 1) {
            val day = numbers[0]
            val year = Calendar.getInstance().get(Calendar.YEAR)
            if (day in 1..31) {
                return Calendar.getInstance().apply {
                    set(year, detectedMonth - 1, day, 0, 0, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
        }
    }

    val slashNumbers = Regex("""\d+""").findAll(s).mapNotNull { it.value.toIntOrNull() }.toList()
    if (slashNumbers.size >= 3) {
        var y = slashNumbers[0]
        var m = slashNumbers[1]
        var d = slashNumbers[2]
        if (d >= 1000) {
            val tmpY = d
            d = if (m > 12) m else slashNumbers[0]
            m = if (slashNumbers[1] > 12) slashNumbers[0] else slashNumbers[1]
            y = tmpY
        }
        if (y < 100) y += 2000
        if (y in 1990..2100 && m in 1..12 && d in 1..31) {
            return Calendar.getInstance().apply {
                set(y, m - 1, d, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
    }

    val patternsWithoutYear = listOf(
        "d MMM",
        "d MMMM",
        "MMM d",
        "MMMM d",
        "dd/MM",
        "dd-MM",
    )
    val currentYear = Calendar.getInstance().get(Calendar.YEAR)

    for (pat in patternsWithoutYear) {
        for (loc in locales) {
            try {
                val sdf = SimpleDateFormat(pat, loc).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(s)
                if (parsed != null) {
                    val cal = Calendar.getInstance().apply {
                        time = parsed
                        set(Calendar.YEAR, currentYear)
                    }
                    if (cal.timeInMillis > 0L) return cal.timeInMillis
                }
            } catch (_: Exception) {}
        }
    }

    return 0L
}

/**
 * Normalizes any chapter upload date to an epoch timestamp string,
 * or returns null if unparseable/blank.
 */
fun normalizeChapterDate(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val parsed = parseChapterDate(text)
    if (parsed > 0L) {
        return parsed.toString()
    }
    return text.trim()
}
