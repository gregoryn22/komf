package snd.komf.mangabaka.external

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.nio.file.Path
import kotlin.time.Instant

// Project the normalized dump into Komf's existing catalog. User-owned tables and
// the independent works cache are outside the replacement set.
internal suspend fun importV2Catalog(
    database: Database,
    file: Path,
    checksum: String,
    expectedSeries: Long,
    progress: suspend (String) -> Unit = {},
) = replaceCatalog(database, file, checksum, 2, progress) {
    val schema = exec("SELECT value FROM import_db.meta WHERE key='schema_version'") {
        if (it.next()) it.getString(1) else null
    }
    check(schema == "2.0") { "Unsupported MangaBaka dump schema: $schema" }
    val generated = exec("SELECT value FROM import_db.meta WHERE key='generated_at'") {
        if (it.next()) Instant.parse(it.getString(1)) else null
    } ?: error("Missing MangaBaka generation timestamp")
    check(expectedSeries > 0 && countRows("import_db.series") == expectedSeries) {
        "MangaBaka series count differs from the manifest"
    }
    exec("CREATE TABLE catalog_legal AS SELECT name, content FROM import_db.legal")
    exec("INSERT INTO series_redirects SELECT id, merged_with FROM import_db.series_merged")
    progress("importing series and source IDs")
    importSeries(generated)

    for (role in listOf("authors", "artists")) {
        exec("""INSERT INTO main.$role SELECT s.id, person.value
                FROM import_db.series s, json_each(s.$role) person WHERE person.type = 'text'""")
    }
    progress("importing titles and publishers")
    exec("""INSERT INTO main.titles SELECT series_id, title, language, traits, is_primary, note
            FROM import_db.series_titles ORDER BY series_id, position""")
    check(countRows("main.series") == expectedSeries &&
        countRows("main.titles", "DISTINCT id") == expectedSeries) { "Incomplete MangaBaka titles" }
    exec("""INSERT INTO main.publishers
            SELECT sp.series_id, p.name, CASE WHEN sp.language = s.original_language THEN 'Original'
                WHEN sp.language = 'en' THEN 'English' ELSE coalesce(sp.language, 'Unknown') END, sp.note
            FROM import_db.series_publishers sp
            JOIN import_db.publishers p ON p.id = sp.publisher_id
            JOIN import_db.series s ON s.id = sp.series_id
            ORDER BY sp.series_id, sp.position""")
    exec("""INSERT INTO main.links SELECT series_id, name, name_display, language, upper(type), url, id
            FROM import_db.series_links ORDER BY series_id, position""")
    exec("""INSERT INTO main.relationships
            SELECT series_id, upper(chronology), is_manual, note, upper(relation_type), id, to_series_id
            FROM import_db.series_relationships ORDER BY series_id, position""")

    progress("importing tags")
    // v2 supplies spoiler flags per association, not on the tag definition.
    exec("""INSERT INTO main.tags
            SELECT id, parent_id, merged_with, name, name_path, description, 0, is_genre,
                   upper(content_rating), series_count, level FROM import_db.tags""")
    check(countRows("main.tags") > 0) { "Empty MangaBaka tag catalog" }
    exec("""INSERT INTO main.series_tags
            SELECT series_id, tag_id, coalesce(is_spoiler, 0), is_explicit, implied_by_tag_ids, upper(weight)
            FROM import_db.series_tags""")

    progress("importing volume covers")
    // Keep dump-backed images separate from downloaded API responses. A switch
    // back to v1 can discard this table without losing any cached editions.
    exec("""CREATE TABLE catalog_images (
            series_id INTEGER NOT NULL, language TEXT NOT NULL, payload TEXT NOT NULL,
            PRIMARY KEY(series_id, language)) WITHOUT ROWID""")
    exec("""INSERT INTO catalog_images
            SELECT series_id, language, json_group_array(json_object(
                'id', id, 'series_id', series_id, 'work_id', work_id, 'index_numeric', index_numeric,
                'type', type, 'language', language,
                'image', json_object('url_template', image_url_template,
                    'raw', json_object('url', image_raw_url, 'width', image_raw_width, 'height', image_raw_height,
                        'size', image_raw_size, 'format', image_raw_format))))
            FROM import_db.series_images WHERE type = 'volume' GROUP BY series_id, language""")
}

private fun JdbcTransaction.countRows(table: String, expression: String = "*") =
    checkNotNull(exec("SELECT count($expression) FROM $table") { it.next(); it.getLong(1) })

private fun JdbcTransaction.importSeries(generated: Instant) {
    // Each (series_id, provider) is a primary key, so these joins cannot multiply rows.
    val providers = listOf("kitsu", "anilist", "shikimori", "anime_planet", "manga_updates",
        "my_anime_list", "anime_news_network")
    val columns = providers.joinToString { "source_${it}_id, source_${it}_rating, source_${it}_rating_normalized" }
    val values = providers.joinToString { "$it.id, $it.rating, $it.rating_normalized" }
    val joins = providers.joinToString("\n") {
        "LEFT JOIN import_db.series_sources $it ON $it.series_id = s.id AND $it.provider = '$it'"
    }
    // Preserve integral counts as integer strings for the existing metadata mapper.
    fun count(column: String) = "CASE WHEN $column = cast($column AS INTEGER) THEN cast($column AS INTEGER) ELSE $column END"
    exec("""INSERT INTO main.series (
            id, type, rating, status, description, content_rating, has_anime, anime_start, anime_end,
            is_licensed, total_chapters, final_volume, published_start_date, published_start_date_is_estimated,
            published_end_date, published_end_date_is_estimated, original_language, state, last_updated_at,
            canonical_url, cover_raw_url, cover_raw_width, cover_raw_height, cover_raw_blurhash, cover_x350_x1,
            $columns)
        SELECT s.id, upper(s.type), stats.rating, upper(s.status), s.description, s.content_rating,
            s.anime_exists, s.anime_start, s.anime_end, s.is_licensed,
            ${count("s.total_chapters")}, ${count("s.final_volume")},
            s.published_start_date, s.published_start_date_is_estimated, s.published_end_date,
            s.published_end_date_is_estimated, s.original_language, 'ACTIVE', coalesce(s.last_updated_at, '$generated'),
            s.canonical_url, s.cover_raw, s.cover_width, s.cover_height, s.cover_blurhash,
            coalesce(replace(replace(s.cover_url_template, '{width}', '360'), '{format}', 'jpg'), s.cover_raw),
            $values
        FROM import_db.series s
        LEFT JOIN import_db.series_stats stats ON stats.series_id = s.id
        $joins""")
}
