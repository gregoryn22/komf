package snd.komf.mangabaka.repository

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.upsert
import snd.komf.mangabaka.model.MangaBakaSeriesId
import kotlin.time.Clock

private object CatalogImages : Table("catalog_images") {
    val series = long("series_id")
    val language = text("language")
    val payload = text("payload")
}

private object Details : Table("volume_cache") {
    val key = text("cache_key")
    val payload = text("payload")
    val fetchedAt = long("fetched_at")
    override val primaryKey = PrimaryKey(key)
}

private object Isbns : Table("volume_isbn") {
    val isbn = text("isbn")
    val series = long("series_id")
}

class MangaBakaVolumeCache(private val database: Database) {
    data class Entry(val payload: String, val fetchedAt: Long)

    fun catalogImages(id: MangaBakaSeriesId, language: String) = transaction(database) {
        val installed = exec("SELECT 1 FROM sqlite_master WHERE name='catalog_images'") { it.next() }
        if (installed != true) return@transaction null
        CatalogImages.selectAll().where {
            (CatalogImages.series eq id.value) and (CatalogImages.language eq language)
        }.singleOrNull()?.get(CatalogImages.payload)
    }

    fun get(key: String) = transaction(database) {
        Details.selectAll().where { Details.key eq key }.singleOrNull()?.let {
            Entry(it[Details.payload], it[Details.fetchedAt])
        }
    }

    fun lookup(isbn: String) = transaction(database) {
        Isbns.selectAll().where { Isbns.isbn eq isbn }.map { MangaBakaSeriesId(it[Isbns.series]) }
    }

    fun put(key: String, payload: String, series: MangaBakaSeriesId? = null, isbns: Set<String> = emptySet()) {
        transaction(database) {
            Details.upsert {
                it[Details.key] = key
                it[Details.payload] = payload
                it[fetchedAt] = Clock.System.now().epochSeconds
            }
            if (series != null) {
                Isbns.deleteWhere { Isbns.series eq series.value }
                for (isbn in isbns) Isbns.insert {
                    it[Isbns.isbn] = isbn
                    it[Isbns.series] = series.value
                }
            }
        }
    }
}
