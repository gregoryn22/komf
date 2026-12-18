package snd.komf.providers.mangabaka

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.sqlite.SQLiteDataSource
import snd.komf.mangabaka.external.MangaBakaApiClient
import snd.komf.mangabaka.external.importCatalog
import snd.komf.mangabaka.model.MangaBakaContentRating
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaSeriesTag
import snd.komf.mangabaka.model.MangaBakaTagId
import snd.komf.mangabaka.model.isbn13
import snd.komf.mangabaka.repository.MangaBakaRepository
import snd.komf.model.BookQualifier
import snd.komf.model.BookRange
import snd.komf.model.MatchQuery
import snd.komf.model.MediaType
import snd.komf.model.ProviderSeriesId
import snd.komf.providers.MangaBakaConfig
import snd.komf.util.NameSimilarityMatcher
import java.sql.DriverManager
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MangaBakaVolumeTest {
    private val id = MangaBakaSeriesId(1995)
    private val series = ProviderSeriesId("1995")
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
    private fun client(engine: MockEngine) = HttpClient(engine) {
        expectSuccess = true
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }

    private fun work(medium: String, isbn: String) = """
        {"id":"$medium","series_id":1995,"count_type":"main","sequence_numeric":1,
         "release_date":"2021-11-09","description":{"desc":"A journey"},"sub_title":"Part one",
         "identifiers":[{"name":"isbn","id":"$isbn"}],
         "collections":[{"language":{"iso":"en"},"type":"volume","medium":"$medium"}]}
    """.trimIndent()

    private val print = work("paperback", "9781974725762")
    private val digital = work("digital", "9781974729548")
    private val image = """{"id":5446,"series_id":1995,"type":"volume","language":"en","index_numeric":1,
        "work_id":"digital","image":{"url_template":"https://cdn.example/{width}.{format}",
        "x350":{"x1":"https://cdn.example/small"}}}"""

    @Test
    fun validatesIsbn() {
        assertEquals("9781974725762", isbn13("978-1-9747-2576-2"))
        assertNull(isbn13("9781974725763"))
        assertNull(isbn13("0000000000000"))
        assertNull(isbn13("1974725766"))
    }

    @Test
    fun apiKeepsSeriesAndIsbnMatchWhenWorksUnavailable() = runBlocking {
        val engine = MockEngine { request ->
            val data = when (request.url.encodedPath) {
                "/v1/series/1995" -> MangaBakaMatchingTest.Row(1995, "Frieren", 2020).json()
                "/v1/series/1995/works" -> return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
                "/v1/works/identifiers" -> "[$print]"
                else -> error(request.url.toString())
            }
            respond("""{"status":200,"data":$data}""", headers = jsonHeaders)
        }
        client(engine).use { http ->
            val api = MangaBakaApiClient(http)
            val config = MangaBakaConfig(volumeMetadata = true)
            val provider = MangaBakaMetadataProvider(
                api, MangaBakaMetadataMapper(config.seriesMetadata, emptyList(), emptyList()),
                NameSimilarityMatcher.nameSimilarityMatcher(NameSimilarityMatcher.NameMatchingMode.CLOSEST_MATCH),
                null, MediaType.MANGA, config, MangaBakaDetails(api, null)
            )
            assertEquals(series, provider.getSeriesMetadata(series).id)
            assertNull(provider.matchVolume(series, null, BookRange(1), null))
            val book = provider.matchVolume(series, "978-1-9747-2576-2", null, null)!!
            assertEquals("9781974725762", provider.getBookMetadata(series, book.id).metadata.isbn)
        }
    }

    @Test
    fun editionsAndCoversSurviveCatalogRefresh() = runBlocking {
        val dir = createTempDirectory("komf-editions")
        val file = dir.resolve("source.db")
        val ds = SQLiteDataSource().apply { url = "jdbc:sqlite:${dir.resolve("live.db")}" }
        val calls = mutableListOf<String>()
        val engine = MockEngine { request ->
            val path = request.url.encodedPath
            calls.add(path)
            val data = when (path) {
                "/v1/works/identifiers" -> when (request.url.parameters["identifier"]) {
                    "9781974725762" -> "[$print]"
                    "9781974731213" -> "[${digital.replace("1995", "1001").replace("9781974729548", "9781974731213")}]"
                    else -> error("Unexpected identifier")
                }
                "/v1/series/1995/works" -> {
                    if (request.url.parameters["page"] == "1") return@MockEngine respond(
                        """{"status":200,"data":[$digital],"pagination":{"count":2,"limit":1,"previous":null,"next":"next"}}""",
                        headers = jsonHeaders
                    )
                    "[$print]"
                }
                "/v1/series/1995/images" -> {
                    assertEquals("en", request.url.parameters["language"])
                    "[$image]"
                }
                "/960.jpg" -> return@MockEngine respond("", HttpStatusCode.NotFound)
                "/small" -> return@MockEngine respond("cover", headers = headersOf(HttpHeaders.ContentType, "image/jpeg"))
                else -> error(path)
            }
            respond("""{"status":200,"data":$data}""", headers = jsonHeaders)
        }
        try {
            Flyway.configure().dataSource(ds).locations("db/mangabaka").load().migrate()
            val db = Database.connect(datasource = ds)
            val repo = MangaBakaRepository(db)
            DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
                connection.createStatement().use { stmt ->
                    createSourceTable(stmt)
                    stmt.execute("""INSERT INTO series(id,state,type,status,content_rating,has_anime,is_licensed,
                        last_updated_at,canonical_url,titles)
                        VALUES(1995,'active','manga','releasing','safe',0,1,'2026-01-01T00:00:00Z','example',
                        '[{"title":"Frieren","language":"en","traits":[],"is_primary":true}]')""")
                }
            }
            val tag = MangaBakaSeriesTag(MangaBakaTagId(7), MangaBakaContentRating.SAFE, level = 1,
                name = "Drama", namePath = "Drama", seriesCount = 1)
            importCatalog(db, file, listOf(tag), "initial")
            client(engine).use { http ->
                val api = MangaBakaApiClient(http)
                val config = MangaBakaConfig(volumeMetadata = true, coverLanguages = listOf("en"))
                fun provider(details: MangaBakaDetails, settings: MangaBakaConfig = config) = MangaBakaMetadataProvider(
                    MangaBakaDbDataSource(repo),
                    MangaBakaMetadataMapper(settings.seriesMetadata, emptyList(), emptyList()),
                    NameSimilarityMatcher.nameSimilarityMatcher(NameSimilarityMatcher.NameMatchingMode.CLOSEST_MATCH),
                    http, MediaType.MANGA, settings, details
                )
                val online = MangaBakaDetails(api, repo.volumeCache)
                val disabled = provider(online, MangaBakaConfig())
                assertTrue(disabled.getSeriesMetadata(series).books.isEmpty())
                assertTrue(calls.isEmpty())
                val first = provider(online)
                val query = MatchQuery("Unknown", null, BookQualifier("v1", BookRange(1), null, "978-1-9747-2576-2"), null)
                val result = first.matchSeriesMetadata(query)!!
                assertEquals(series, result.id)
                assertEquals(2, result.books.size)
                assertEquals("cover", result.metadata.thumbnail?.bytes?.decodeToString())
                assertEquals(2, calls.count { it.endsWith("/works") })
                assertTrue("/960.jpg" in calls)
                importCatalog(db, file, listOf(tag), "refreshed")
                assertNull(first.matchVolume(series, "9781974731213", BookRange(1), null))
                calls.clear()
                val offline = provider(MangaBakaDetails(null, MangaBakaRepository(db).volumeCache))
                for (p in listOf(first, offline)) {
                    val choice = p.searchSeries("https://mangabaka.org/1995#covers=en/1").single()
                    assertEquals("1995:en:5446", choice.resultId)
                    val manual = ProviderSeriesId(choice.resultId)
                    assertEquals("cover", p.getSeriesCover(manual)?.bytes?.decodeToString())
                    assertEquals(series, p.getSeriesMetadata(manual).id)
                    assertNull(p.getSeriesCover(ProviderSeriesId("1995:en:999")))
                    assertEquals("1995", p.searchSeries("9781974729548").single().resultId)
                    val book = p.matchVolume(series, "9781974725762", BookRange(2), null)!!
                    assertEquals("paperback", book.id.id)
                    val metadata = p.getBookMetadata(series, book.id).metadata
                    assertEquals("9781974725762", metadata.isbn)
                    assertEquals("2021-11-09", metadata.releaseDate.toString())
                    assertEquals("A journey", metadata.summary)
                    assertNull(metadata.thumbnail)
                    assertNull(p.matchVolume(series, "9781974731213", BookRange(1), null))
                    assertNull(p.matchVolume(series, null, BookRange(1.0, 2.0), null))
                    val volume = p.matchVolume(series, null, BookRange(1), null)!!
                    assertEquals("digital", volume.id.id)
                    assertEquals("cover", p.getBookMetadata(series, volume.id).metadata.thumbnail?.bytes?.decodeToString())
                }
                assertTrue(calls.none { it.startsWith("/v1/") })
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
