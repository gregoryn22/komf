package snd.komf.providers.mangabaka

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import snd.komf.mangabaka.external.MangaBakaApiClient
import snd.komf.mangabaka.external.MangaBakaDbDownloader
import snd.komf.mangabaka.external.importCatalog
import snd.komf.mangabaka.external.importV2Catalog
import snd.komf.mangabaka.external.latestArchive
import snd.komf.mangabaka.model.MangaBakaContentRating
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaSeriesTag
import snd.komf.mangabaka.model.MangaBakaSourceId
import snd.komf.mangabaka.model.MangaBakaTagId
import snd.komf.mangabaka.repository.MangaBakaRepository
import snd.komf.model.DownloadProgress
import snd.komf.model.KomgaSeriesId
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.DriverManager
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MangaBakaV2ImportTest {
    private fun v2(path: Path) {
        DriverManager.getConnection("jdbc:sqlite:$path").use { db ->
            db.createStatement().use { stmt ->
                val sql = """
                    CREATE TABLE meta(key, value);
                    INSERT INTO meta VALUES ('schema_version','2.0'), ('generated_at','2026-12-18T03:10:00Z');
                    CREATE TABLE legal(name, content);
                    INSERT INTO legal VALUES ('LICENSE.txt','license');
                    CREATE TABLE series(id, canonical_url, authors, artists, description, published_start_date,
                        published_end_date, published_start_date_is_estimated, published_end_date_is_estimated,
                        status, is_licensed, content_rating, type, original_language, last_updated_at, final_volume,
                        total_chapters, cover_url_template, cover_raw, cover_blurhash, cover_width, cover_height,
                        anime_exists, anime_start, anime_end);
                    INSERT INTO series VALUES(5,'https://mangabaka.org/5','["Writer"]','["Artist"]','Summary',
                        '2020-01-02',null,0,null,'completed',1,'safe','manga','ja',null,12.0,100.5,
                        'https://example.org/{width}.{format}',null,null,640,900,1,null,null);
                    CREATE TABLE series_merged(id, merged_with);
                    INSERT INTO series_merged VALUES(1,4),(4,5);
                    CREATE TABLE series_stats(series_id,rating);
                    INSERT INTO series_stats VALUES(5,88.3);
                    CREATE TABLE series_sources(series_id,provider,id,rating,rating_normalized);
                    INSERT INTO series_sources VALUES(5,'anilist','30025',8,80),(5,'manga_updates','8q91xb4',null,null);
                    CREATE TABLE series_titles(series_id,position,language,traits,title,note,is_primary);
                    INSERT INTO series_titles VALUES(5,0,'en','["official"]','Replacement',null,1);
                    CREATE TABLE series_publishers(series_id,position,publisher_id,language,note);
                    CREATE TABLE publishers(id,name);
                    INSERT INTO publishers VALUES(20,'Local'),(21,'Translation');
                    INSERT INTO series_publishers VALUES(5,0,20,'ja',null),(5,1,21,'en',null);
                    CREATE TABLE series_links(series_id,position,id,url,name,name_display,type,language);
                    INSERT INTO series_links VALUES(5,0,'link','https://example.org','site','Site','info','en');
                    CREATE TABLE series_relationships(series_id,position,id,to_series_id,relation_type,is_manual,note,chronology);
                    INSERT INTO series_relationships VALUES(5,0,'rel',99,'sequel',0,null,'unknown');
                    CREATE TABLE tags(id,merged_with,is_genre,parent_id,name,level,name_path,series_count,description,content_rating);
                    INSERT INTO tags VALUES(7,null,1,null,'Drama',1,'Drama',1,null,'safe');
                    CREATE TABLE series_tags(series_id,position,tag_id,is_spoiler,is_explicit,implied_by_tag_ids,weight);
                    INSERT INTO series_tags VALUES(5,0,7,null,0,'[]','core');
                    CREATE TABLE series_images(id, series_id, work_id, index_numeric, type, language, image_url_template,
                        image_raw_url, image_raw_width, image_raw_height, image_raw_size, image_raw_format);
                    INSERT INTO series_images VALUES(12,5,'edition',1,'volume','en','https://example.org/{width}.{format}',
                        null,900,1200,null,null);
                """
                sql.split(';').filter { it.isNotBlank() }.forEach { stmt.execute(it) }
            }
        }
    }

    private fun manifest(size: Int, sha: String) = """{"days":[{"date":"2026-12-18","schema_version":"2.0",
        "series_count":1,"files":[{"format":"zip","file":"series.v2.2026-12-18.zip","size":$size,"sha256":"$sha"}]}]}"""

    @Test
    fun rejectsUnknownManifestAndFilenames() {
        val text = manifest(123, "a".repeat(64))
        assertFailsWith<IllegalStateException> { latestArchive(text.replace("2.0", "3.0")) }
        assertFailsWith<IllegalStateException> { latestArchive(text.replace("series.v2", "../series.v2")) }
    }

    @Test
    fun switchVersionsAndRollback() = runBlocking {
        val dir = createTempDirectory("komf-v2")
        val source = dir.resolve("new.db")
        val legacy = dir.resolve("legacy.db")
        val ds = SQLiteDataSource(SQLiteConfig().apply {
            enforceForeignKeys(true)
            setJournalMode(SQLiteConfig.JournalMode.WAL)
        }).apply { url = "jdbc:sqlite:${dir.resolve("live.db")}" }
        try {
            Flyway.configure().dataSource(ds).locations("db/mangabaka").load().migrate()
            val db = Database.connect(datasource = ds)
            val repo = MangaBakaRepository(db)
            v2(source)
            DriverManager.getConnection("jdbc:sqlite:$legacy").use { connection ->
                connection.createStatement().use { stmt ->
                    createSourceTable(stmt)
                    stmt.execute("""INSERT INTO series(id,state,type,status,content_rating,has_anime,is_licensed,
                        last_updated_at,canonical_url,titles,relationships_v2)
                        VALUES(1,'active','manga','completed','safe',0,1,'2026-01-01T00:00:00Z','example',
                          '[{"title":"Original","language":"en","traits":[],"is_primary":true}]',
                          '[{"id":"old","to_series_id":42,"chronology":"unknown","relation_type":"other","is_manual":false}]')""")
                }
            }
            val tags = listOf(MangaBakaSeriesTag(MangaBakaTagId(7), MangaBakaContentRating.SAFE,
                level = 1, name = "Drama", namePath = "Drama", seriesCount = 1))
            importCatalog(db, legacy, tags, "legacy")
            ds.connection.use { connection ->
                connection.createStatement().use {
                    it.execute("ALTER TABLE relationships DROP COLUMN to_series_id")
                    it.execute("DELETE FROM import_metadata WHERE key='catalog_version'")
                }
            }
            val old = MangaBakaSeriesId(1)
            val manual = KomgaSeriesId("manual")
            repo.link(manual, old)
            repo.volumeCache.put("works/1", "saved", old, setOf("9781974725762"))
            assertEquals("Original", repo.get(old).titles!!.single().title)
            assertFailsWith<IllegalStateException> { importV2Catalog(db, source, "bad", 2) }
            assertFailsWith<IllegalStateException> {
                importV2Catalog(db, source, "interrupted", 1) {
                    if (it == "creating search index") {
                        ds.connection.use { reader ->
                            val result = reader.createStatement().executeQuery("SELECT title FROM titles_fts")
                            assertTrue(result.next())
                            assertEquals("Original", result.getString(1))
                        }
                        error("stop before commit")
                    }
                }
            }
            assertEquals("legacy", repo.getImportMetadata()?.checksum)
            assertEquals(old, repo.search("Original").single().id)
            assertEquals(old, repo.find(manual)?.mangaBaka?.id)

            val bytes = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zip ->
                    zip.putNextEntry(ZipEntry("LICENSE.txt"))
                    zip.write("license".toByteArray())
                    zip.putNextEntry(ZipEntry("series.sqlite"))
                    zip.write(source.readBytes())
                }
            }.toByteArray()
            val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
            var sha = "0".repeat(64)
            var downloads = 0
            val engine = MockEngine { request ->
                when (request.url.encodedPath) {
                    "/v2/database/manifest.json" -> respond(manifest(bytes.size, sha))
                    "/v2/database/series.v2.2026-12-18.zip" -> { downloads++; respond(bytes) }
                    else -> error("unexpected endpoint ${request.url}")
                }
            }
            HttpClient(engine).use { http ->
                suspend fun refresh(version: Int?) = withTimeout(15000) {
                    MangaBakaDbDownloader(http, MangaBakaApiClient(http), dir, db) {}
                        .launchDownload(version).first { it !is DownloadProgress.ProgressEvent }
                }
                assertTrue(refresh(2) is DownloadProgress.ErrorEvent)
                assertEquals("legacy", repo.getImportMetadata()?.checksum)
                sha = digest
                assertEquals(DownloadProgress.FinishedEvent, refresh(2))
                assertEquals(DownloadProgress.FinishedEvent, refresh(null))
                assertEquals(2, downloads)
            }
            assertEquals(digest, repo.getImportMetadata()?.checksum)
            val result = repo.search("Replacement").single()
            assertEquals(5L, result.id.value)
            assertEquals(result.id, repo.find(manual)?.mangaBaka?.id)
            assertEquals(result.id, repo.bySource(MangaBakaSourceId.parse("anilist.co/manga/30025")!!).single().id)
            assertEquals("8q91xb4", result.source.mangaUpdates.id)
            assertEquals("12", result.finalVolume)
            assertEquals("100.5", result.totalChapters)
            assertEquals("https://example.org/360.jpg", result.cover.x350?.x1)
            assertEquals("Writer", result.authors?.single())
            assertEquals("Drama", result.tagsV2?.single()?.name)
            assertEquals(99L, result.relationshipsV2?.single()?.toSeriesId?.value)
            assertEquals(listOf("Original", "English"), result.publishers?.map { it.type })
            assertEquals(12L, MangaBakaDetails(null, repo.volumeCache).images(result.id, "en").single().id)
            assertEquals("saved", repo.volumeCache.get("works/1")?.payload)
            assertEquals(listOf(old), repo.volumeCache.lookup("9781974725762"))

            importCatalog(db, legacy, tags, "reverted")
            assertEquals(old, repo.find(manual)?.mangaBaka?.id)
            assertEquals(42L, repo.get(old).relationshipsV2?.single()?.toSeriesId?.value)
            assertNull(repo.volumeCache.catalogImages(result.id, "en"))
            assertEquals("saved", repo.volumeCache.get("works/1")?.payload)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
