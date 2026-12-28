# manga-parsers (Kotlin)

Kotlin library yang berisi parser untuk berbagai sumber manga Indonesia.
Port dari Node.js REST API di `../src/sources/`.

## Sources yang tersedia

| ID | Nama | Tipe | NSFW |
|---|---|---|---|
| `softkomik` | Softkomik | Next.js + AES decrypt | ✓ (optional) |
| `hwago` | Hwago | HTML scraping (Jsoup) | ✓ (genre adult) |
| `komiku` | Komiku | WordPress API | - |
| `shinigami` | Shinigami | JSON REST API | - |
| `doujindesu` | DoujinDesu | JSON API + XOR decrypt | ✓ |

## Struktur

```
src/main/kotlin/org/dhiksn/yomika/parsers/
├── core/
│   ├── Models.kt          # Data classes: MangaItem, MangaDetails, Chapter, dll
│   ├── MangaParser.kt     # Interface yang harus di-implement setiap parser
│   └── ParserRegistry.kt  # Registry semua parser (singleton)
├── sources/
│   ├── SoftkomikParser.kt
│   ├── HwagoParser.kt
│   ├── KomikuParser.kt
│   ├── ShinigamiParser.kt
│   └── DoujindesuParser.kt
└── util/
    ├── HttpClient.kt      # OkHttp wrapper (getHtml, getRaw, getDocument)
    ├── CryptoUtils.kt     # AES-CBC (Softkomik) + rolling-XOR (Doujindesu)
    ├── DateUtils.kt       # parseRelativeDate, formatRelativeTime, formatDateId
    └── JsonUtils.kt       # kotlinx.serialization helpers
```

## Usage

```kotlin
import org.dhiksn.yomika.parsers.core.ParserRegistry
import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    // Daftar semua source
    val sources = ParserRegistry.listSources()

    // Ambil parser spesifik
    val parser = ParserRegistry.get("softkomik")!!

    // Popular list
    val popular = parser.getPopular(page = 1)
    println(popular.data.first().title)

    // Detail manga
    val detail = parser.getDetails("one-piece-bahasa-indonesia")
    println(detail.chapters.size)

    // Pages chapter
    val pages = parser.getPages("one-piece-bahasa-indonesia", "1100")
    println(pages.pages.first().url)
}
```

## Dependency di Android project

Tambahkan sebagai local module di `settings.gradle.kts` Android project:

```kotlin
// settings.gradle.kts
include(":manga-parsers")
project(":manga-parsers").projectDir = file("../MangaReader-parsers/kotlin-parsers")
```

Lalu di `build.gradle.kts` app:

```kotlin
dependencies {
    implementation(project(":manga-parsers"))
}
```

## Build

```bash
# Windows
.\gradlew.bat compileKotlin

# Dengan JDK 17 (jika default JDK terlalu baru)
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot"
.\gradlew.bat compileKotlin
```
