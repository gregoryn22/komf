package snd.komf.providers.mangabaka

import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import snd.komf.mangabaka.external.importCatalog
import snd.komf.mangabaka.external.verifyArchiveChecksum
import snd.komf.mangabaka.model.MangaBakaContentRating
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaSeriesTag
import snd.komf.mangabaka.model.MangaBakaTagId
import snd.komf.mangabaka.repository.MangaBakaRepository
import snd.komf.model.KomgaSeriesId
import java.sql.DriverManager
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CatalogImportTest {
    @Test
    fun `verify the downloaded bytes against the archive checksum file`() {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest("abc".toByteArray())
        val sha1 = "a9993e364706816aba3e25717850c26c9cd0d89d"
        verifyArchiveChecksum("$sha1  series.sqlite.tar.gz", digest)
        verifyArchiveChecksum(sha1, digest)
        assertFailsWith<IllegalStateException> { verifyArchiveChecksum("0".repeat(40), digest) }
    }

    @Test
    fun `refresh preserves a readable snapshot on failure and follows merged ids`() = runBlocking {
        val dir = createTempDirectory("komf-test")
        val file = dir.resolve("source's.db")
        val source = SQLiteDataSource(SQLiteConfig().apply {
            enforceForeignKeys(true)
            setJournalMode(SQLiteConfig.JournalMode.WAL)
        }).apply { url = "jdbc:sqlite:${dir.resolve("live.db")}" }
        val database = Database.connect(datasource = source)
        val repo = MangaBakaRepository(database)
        val tags = listOf(MangaBakaSeriesTag(
            MangaBakaTagId(7), MangaBakaContentRating.SAFE, level = 1,
            name = "Drama", namePath = "Drama", seriesCount = 1
        ))
        try {
            source.connection.use {
                val stmt = it.createStatement()
                stmt.execute("CREATE TABLE import_metadata(key TEXT PRIMARY KEY, value TEXT)")
                stmt.execute("CREATE TABLE komga_series(komga_id TEXT, mangabaka_id TEXT, PRIMARY KEY(komga_id, mangabaka_id))")
                stmt.execute("INSERT INTO komga_series VALUES('manual','3'), ('missing','100')")
            }
            assertEquals(null, repo.findById(MangaBakaSeriesId(1)))
            DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
                db.createStatement().use { stmt ->
                    stmt.execute("""
                        CREATE TABLE series(
                            id INTEGER, type, rating, status, description, content_rating, has_anime, anime_start,
                            anime_end, is_licensed, total_chapters, final_volume, published_start_date,
                            published_start_date_is_estimated, published_end_date, published_end_date_is_estimated,
                            original_language, state, merged_with, last_updated_at, canonical_url, cover_raw_url,
                            cover_raw_size, cover_raw_width, cover_raw_height, cover_raw_format, cover_raw_blurhash,
                            cover_raw_thumbhash, cover_x350_x1, source_kitsu_id, source_kitsu_rating,
                            source_kitsu_rating_normalized, source_anilist_id, source_anilist_rating,
                            source_anilist_rating_normalized, source_shikimori_id, source_shikimori_rating,
                            source_shikimori_rating_normalized, source_anime_planet_id, source_anime_planet_rating,
                            source_anime_planet_rating_normalized, source_manga_updates_id,
                            source_manga_updates_rating, source_manga_updates_rating_normalized,
                            source_my_anime_list_id, source_my_anime_list_rating,
                            source_my_anime_list_rating_normalized, source_anime_news_network_id,
                            source_anime_news_network_rating, source_anime_news_network_rating_normalized, artists,
                            authors, links_v2, publishers, relationships_v2, titles, tags_v2
                        )
                    """)
                    stmt.execute("""
                        INSERT INTO series(id,state,type,status,content_rating,has_anime,is_licensed,
                            last_updated_at,canonical_url,titles,tags_v2)
                        VALUES(1,'active','manga','completed','safe',0,1,'2026-01-01T00:00:00Z','example',
                            '[{"title":"Original","language":"en","traits":[],"is_primary":true}]',
                            '[{"id":7,"is_spoiler":false,"is_explicit":false,"implied_by_tag_ids":[],"weight":"core"},{"id":99}]')
                    """)
                    stmt.execute("INSERT INTO series(id,state,merged_with) VALUES(2,'merged',1),(3,'merged',2),(4,'merged',4)")
                }
            }
            importCatalog(database, file, tags, "first")
            assertEquals(null, repo.findById(MangaBakaSeriesId(999)))
            val result = repo.get(MangaBakaSeriesId(3))
            assertEquals(1L, result.id.value)
            assertEquals(1L, repo.find(KomgaSeriesId("manual"))?.mangaBaka?.id?.value)
            assertEquals(null, repo.find(KomgaSeriesId("missing")))
            assertEquals(7L, result.tagsV2!!.single().id.value)
            for (id in listOf(4L, 10L)) {
                val error = assertFailsWith<NoSuchElementException> { repo.get(MangaBakaSeriesId(id)) }
                assertTrue(error.message!!.contains("series $id"))
            }
            DriverManager.getConnection("jdbc:sqlite:$file").use {
                it.createStatement().execute("UPDATE series SET titles = replace(titles,'Original','Replacement')")
            }
            val failure = assertFailsWith<IllegalStateException> {
                importCatalog(database, file, tags, "second") { step ->
                    if (step == "creating search index") {
                        source.connection.use { reader ->
                            val rows = reader.createStatement().executeQuery("SELECT title FROM titles_fts")
                            assertTrue(rows.next())
                            assertEquals("Original", rows.getString(1))
                        }
                        error("interrupted")
                    }
                }
            }
            assertEquals("interrupted", failure.message)
            assertEquals(1, repo.search("Original").size)
            source.connection.use {
                val rows = it.createStatement().executeQuery("SELECT value FROM import_metadata WHERE key='checksum'")
                assertTrue(rows.next())
                assertEquals("first", rows.getString(1))
            }
            importCatalog(database, file, tags, "second")
            assertEquals(1, repo.search("Replacement").size)
            assertTrue(repo.search("Original").isEmpty())
            DriverManager.getConnection("jdbc:sqlite:$file").use {
                it.createStatement().execute("DELETE FROM series")
            }
            assertFailsWith<IllegalStateException> { importCatalog(database, file, tags, "empty") }
            assertEquals(1, repo.search("Replacement").size)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
