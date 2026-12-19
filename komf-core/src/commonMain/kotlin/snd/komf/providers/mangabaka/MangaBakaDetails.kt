package snd.komf.providers.mangabaka

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.reactivecircus.cache4k.Cache
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import snd.komf.mangabaka.external.MangaBakaApiClient
import snd.komf.mangabaka.model.MangaBakaImage
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaWork
import snd.komf.mangabaka.repository.MangaBakaVolumeCache
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

// A null API keeps database-only lookups local, even when a cached snapshot has expired.
class MangaBakaDetails(
    private val api: MangaBakaApiClient?,
    private val store: MangaBakaVolumeCache?,
    private val preferCatalog: Boolean = api == null,
) {
    private val works = Cache.Builder<MangaBakaSeriesId, List<MangaBakaWork>>()
        .maximumCacheSize(100).expireAfterWrite(30.minutes).build()
    private val isbnWorks = Cache.Builder<Pair<MangaBakaSeriesId, String>, MangaBakaWork>()
        .maximumCacheSize(500).expireAfterWrite(30.minutes).build()
    private val images = Cache.Builder<String, List<MangaBakaImage>>()
        .maximumCacheSize(100).expireAfterWrite(30.minutes).build()

    suspend fun works(id: MangaBakaSeriesId) = works.get(id) {
        cached<MangaBakaWork>("works/$id", id) { works(id) }.filter { it.isVolume && it.seriesId == id }
    }

    suspend fun images(id: MangaBakaSeriesId, language: String): List<MangaBakaImage> {
        val key = "images/$id/$language"
        return images.get(key) {
            val local = if (preferCatalog) optional {
                store?.catalogImages(id, language)?.let { Json.decodeFromString<List<MangaBakaImage>>(it) }
            } else null
            (local ?: cached<MangaBakaImage>(key) { images(id, language) })
                .filter { it.seriesId == id && it.language == language && it.type == "volume" }
        }
    }

    suspend fun work(seriesId: MangaBakaSeriesId, workId: String) =
        works(seriesId).singleOrNull { it.id == workId } ?: isbnWorks.get(seriesId to workId)

    suspend fun byIsbn(isbn: String): List<MangaBakaWork> {
        val local = optional { store?.lookup(isbn) }.orEmpty().flatMap { works(it) }.filter { it.isbn == isbn }
        if (local.isNotEmpty()) return local
        return cached<MangaBakaWork>("isbn/$isbn") { byIsbn(isbn) }
            .filter { it.isbn == isbn && it.isVolume }
            .onEach { isbnWorks.put(it.seriesId to it.id, it) }
    }

    private suspend inline fun <reified T> cached(
        key: String,
        series: MangaBakaSeriesId? = null,
        fetch: MangaBakaApiClient.() -> List<T>
    ): List<T> {
        val saved = optional { store?.get(key) }
        val previous = saved?.let { optional { Json.decodeFromString<List<T>>(it.payload) } }
        if (api == null) return previous.orEmpty()
        if (previous != null && Clock.System.now().epochSeconds - saved.fetchedAt < 7.days.inWholeSeconds) {
            return previous
        }
        val rows = optional { api.fetch() } ?: return previous.orEmpty()
        optional {
            val isbns = rows.filterIsInstance<MangaBakaWork>().filter { it.isVolume }.mapNotNull { it.isbn }.toSet()
            store?.put(key, Json.encodeToString(rows), series, isbns)
        }
        return rows
    }

    private inline fun <T> optional(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warn(e) { "Optional MangaBaka volume or cover data unavailable" }
        null
    }
}
