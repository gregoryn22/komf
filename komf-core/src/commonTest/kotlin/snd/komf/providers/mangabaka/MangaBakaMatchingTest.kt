package snd.komf.providers.mangabaka

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.jdbc.Database
import org.sqlite.SQLiteDataSource
import snd.komf.mangabaka.external.MangaBakaApiClient
import snd.komf.mangabaka.external.importCatalog
import snd.komf.mangabaka.model.MangaBakaContentRating
import snd.komf.mangabaka.model.MangaBakaSeriesTag
import snd.komf.mangabaka.model.MangaBakaTagId
import snd.komf.mangabaka.repository.MangaBakaRepository
import snd.komf.model.MatchQuery
import snd.komf.model.MediaType
import snd.komf.model.TitleType
import snd.komf.model.WebLink
import snd.komf.providers.SeriesMetadataConfig
import snd.komf.util.NameSimilarityMatcher
import java.sql.DriverManager
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MangaBakaMatchingTest {
    internal data class Row(val id: Int, val title: String, val year: Int, val type: String = "manga") {
        val titles = """[{"language":"en","title":"$title","traits":[],"is_primary":true},
            {"language":"ja-Latn","title":"Romaji $id","traits":[],"is_primary":false}]"""
        fun json(): String {
            val source = listOf("anilist", "anime_news_network", "anime_planet", "kitsu",
                "manga_updates", "my_anime_list", "shikimori").joinToString {
                """"$it":{"id":null,"rating":null,"rating_normalized":null}"""
            }
            return """{"id":$id,"type":"$type","state":"active","titles":$titles,"source":{$source},
                "has_anime":false,"canonical_url":"https://mangabaka.org/$id","content_rating":"safe",
                "is_licensed":true,"cover":{},"published":{"start_date":"$year-01-01"},"status":"completed"}"""
        }
    }

    private val rows = listOf(
        Row(1, "Fullmetal Alchemyst", 1999),
        Row(8312, "Fullmetal Alchemist", 2001),
        Row(83600, "Fullmetal Alchemist", 2003, "novel"),
        Row(10, "Twin Stars", 2000), Row(11, "Twin Stars", 2012), Row(12, "86", 2017)
    )
    private val links = mapOf(
        "anilist.co/manga/30025" to "anilist/30025",
        "myanimelist.net/manga/25" to "my-anime-list/25",
        "kitsu.app/manga/66" to "kitsu/66",
        "www.anime-planet.com/manga/fullmetal-alchemist" to "anime-planet/fullmetal-alchemist",
        "www.mangaupdates.com/series/8q91xb4" to "manga-updates/8q91xb4"
    )

    private suspend fun checkMatching(source: MangaBakaDataSource) {
        fun provider(
            type: MediaType,
            mode: NameSimilarityMatcher.NameMatchingMode = NameSimilarityMatcher.NameMatchingMode.CLOSEST_MATCH
        ) = MangaBakaMetadataProvider(
            source, MangaBakaMetadataMapper(SeriesMetadataConfig(), emptyList(), emptyList()),
            NameSimilarityMatcher.nameSimilarityMatcher(mode),
            null, type
        )
        val manga = provider(MediaType.MANGA)
        fun query(name: String, year: Int? = null, urls: List<String> = emptyList()) =
            MatchQuery(name, year, null, null, urls.map { WebLink("", "https://$it") })

        val match = manga.matchSeriesMetadata(query("Fullmetal Alchemist"))!!
        assertEquals("8312", match.id.value)
        assertEquals(TitleType.ROMAJI, match.metadata.titles.single { it.language == "ja-ro" }.type)
        assertEquals("83600", provider(MediaType.NOVEL).matchSeriesMetadata(query("Fullmetal Alchemist"))?.id?.value)
        assertEquals("8312", manga.matchSeriesMetadata(query("Fullmetall Alchemist"))?.id?.value)
        val strict = provider(MediaType.MANGA, NameSimilarityMatcher.NameMatchingMode.EXACT)
        assertNull(strict.matchSeriesMetadata(query("fullmetal alchemist")))
        assertEquals("8312", manga.matchSeriesMetadata(query("Fullmetal-Alchemist"))?.id?.value)
        assertNull(manga.matchSeriesMetadata(query("Twin Stars")))
        assertEquals(2, manga.searchSeries("https://anilist.co/manga/888", 10).size)
        assertNull(manga.matchSeriesMetadata(query("Twin Stars", urls = listOf("anilist.co/manga/888"))))
        assertEquals("11", manga.matchSeriesMetadata(query("Twin Stars", 2012, listOf("anilist.co/manga/888")))?.id?.value)
        assertEquals("11", manga.matchSeriesMetadata(query("Twin Stars", 2012))?.id?.value)
        assertEquals("12", manga.matchSeriesMetadata(query("86"))?.id?.value)
        assertEquals("83600", manga.searchSeries("https://mangabaka.org/novel/83600/Fullmetal-Alchemist", 1).single().resultId)
        assertEquals("8312", manga.searchSeries("https://mangabaka.org/99", 1).single().resultId)
        for (link in links.keys) {
            assertEquals("8312", manga.searchSeries("https://$link/slug", 1).single().resultId)
            assertEquals("8312", manga.matchSeriesMetadata(query("86", urls = listOf(link)))?.id?.value)
        }
        assertNull(manga.matchSeriesMetadata(query("86", urls = listOf(links.keys.first(), "kitsu.io/manga/77"))))
    }

    @Test
    fun api() = runBlocking {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            paths.add(path)
            val data = when {
                path == "/v2/series/match" -> {
                    val q = request.url.parameters["q"]
                    if (q == "Fullmetal-Alchemist") return@MockEngine respond("schema changed",
                        headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    val type = request.url.parameters["type"] ?: "manga"
                    rows.filter { it.title == q && it.type == type }.joinToString(",", "[", "]") { it.json() }
                }
                path == "/v1/series/search" -> rows.joinToString(",", "[", "]") { it.json() }
                path == "/v1/source/anilist/888" -> {
                    val twins = rows.filter { it.title == "Twin Stars" }.joinToString { it.json() }
                    """{"series":[$twins]}"""
                }
                path.startsWith("/v1/source/") -> {
                    val id = when (path.removePrefix("/v1/source/")) {
                        in links.values -> 8312
                        "kitsu/77" -> 12
                        else -> error(path)
                    }
                    """{"series":[${rows.single { it.id == id }.json()}]}"""
                }
                path == "/v1/series/99" -> Row(99, "Old", 2001).json().replace(
                    """"active"""", """"merged","merged_with":8312""")
                else -> rows.single { path == "/v1/series/${it.id}" }.json()
            }
            respond("""{"status":200,"data":$data}""", headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        HttpClient(engine) {
            expectSuccess = true
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }.use { checkMatching(MangaBakaApiClient(it)) }
        assertEquals(3, paths.count { it == "/v1/series/search" })
        assertTrue("/v2/series/match" in paths)
    }

    @Test
    fun database() = runBlocking {
        val dir = createTempDirectory("komf-matching")
        try {
            val file = dir.resolve("source.db")
            DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
                db.createStatement().use { stmt ->
                    createSourceTable(stmt)
                    for (row in rows) {
                        stmt.execute("""INSERT INTO series(id,state,type,status,content_rating,has_anime,is_licensed,
                            last_updated_at,canonical_url,titles,published_start_date)
                            VALUES(${row.id},'active','${row.type}','completed','safe',0,1,
                            '2026-01-01T00:00:00Z','example','${row.titles}','${row.year}-01-01')""")
                    }
                    stmt.execute("""UPDATE series SET source_anilist_id=30025,source_my_anime_list_id=25,
                        source_kitsu_id=66,source_anime_planet_id='fullmetal-alchemist',
                        source_manga_updates_id='8q91xb4' WHERE id=8312""")
                    stmt.execute("UPDATE series SET source_kitsu_id=77 WHERE id=12")
                    stmt.execute("UPDATE series SET source_anilist_id=888 WHERE id IN (10,11)")
                    stmt.execute("INSERT INTO series(id,state,merged_with) VALUES(99,'merged',8312)")
                }
            }
            val source = SQLiteDataSource().apply { url = "jdbc:sqlite:${dir.resolve("live.db")}" }
            source.connection.use {
                it.createStatement().execute("CREATE TABLE import_metadata(key TEXT PRIMARY KEY, value TEXT)")
            }
            val db = Database.connect(datasource = source)
            val tag = MangaBakaSeriesTag(MangaBakaTagId(7), MangaBakaContentRating.SAFE, level = 1,
                name = "Drama", namePath = "Drama", seriesCount = 1)
            importCatalog(db, file, listOf(tag), "test")
            checkMatching(MangaBakaDbDataSource(MangaBakaRepository(db)))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
