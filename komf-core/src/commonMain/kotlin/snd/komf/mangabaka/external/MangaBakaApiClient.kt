package snd.komf.mangabaka.external

import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import snd.komf.mangabaka.model.MangaBakaSeriesState
import snd.komf.mangabaka.model.MangaBakaSourceId
import snd.komf.providers.mangabaka.normalizedTitle
import snd.komf.mangabaka.model.MangaBakaContentRating
import snd.komf.mangabaka.model.MangaBakaImage
import snd.komf.mangabaka.model.MangaBakaWork
import snd.komf.mangabaka.model.MangaBakaResponse
import snd.komf.mangabaka.model.MangaBakaSearchResponse
import snd.komf.mangabaka.model.MangaBakaSeries
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaSeriesTag
import snd.komf.mangabaka.model.MangaBakaTagId
import snd.komf.mangabaka.model.MangaBakaType
import snd.komf.providers.mangabaka.MangaBakaDataSource

private val logger = KotlinLogging.logger {}

@Serializable
private data class SourceResult(val series: List<MangaBakaSeries>)

@Serializable
private data class MatchResult(val id: MangaBakaSeriesId, val titles: List<Alias>)

@Serializable
private data class Alias(val title: String)

class MangaBakaApiClient(private val ktor: HttpClient) : MangaBakaDataSource {
    private val baseUrl = "https://api.mangabaka.org"

    override suspend fun search(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ): List<MangaBakaSeries> {
        return ktor.get("${baseUrl}/v1/series/search") {
            parameter("q", title)
            types?.forEach { parameter("type", it.name.lowercase()) }
            typesNot?.forEach { parameter("type_not", it.name.lowercase()) }
        }.body<MangaBakaSearchResponse>().data
    }

    override suspend fun getSeries(id: MangaBakaSeriesId): MangaBakaSeries {
        val seen = mutableSetOf<MangaBakaSeriesId>()
        var current = id
        while (seen.add(current)) {
            val series = ktor.get("$baseUrl/v1/series/$current").body<MangaBakaResponse<MangaBakaSeries>>().data
            if (series.state == MangaBakaSeriesState.ACTIVE) return series
            if (series.state != MangaBakaSeriesState.MERGED) break
            current = MangaBakaSeriesId(series.mergedWith ?: break)
        }
        throw NoSuchElementException("MangaBaka series $id is unavailable")
    }

    override suspend fun bySource(source: MangaBakaSourceId): List<MangaBakaSeries> {
        return try {
            ktor.get("$baseUrl/v1/source/${source.site.path}/${source.id}")
                .body<MangaBakaResponse<SourceResult>>().data.series
        } catch (e: ClientRequestException) {
            if (e.response.status != HttpStatusCode.NotFound) throw e
            emptyList()
        }
    }

    override suspend fun match(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ): List<MangaBakaSeries> {
        // v2 is beta. Use its aliases for discovery only and cache complete v1 records.
        val matches = try {
            ktor.get("$baseUrl/v2/series/match") {
                parameter("q", title)
                parameter("schema", "full")
                types?.forEach { parameter("type", it.name.lowercase()) }
                typesNot?.forEach { parameter("type_not", it.name.lowercase()) }
            }.body<MangaBakaResponse<List<MatchResult>>>().data
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug(e) { "Using v1 MangaBaka search" }
            return emptyList()
        }
        val key = normalizedTitle(title)
        val ids = matches.filter { row -> row.titles.any { normalizedTitle(it.title) == key } }
            .map { it.id }.distinct()
        return ids.map { getSeries(it) }
    }

    suspend fun works(id: MangaBakaSeriesId) =
        pages<MangaBakaWork>("series/$id/works").filter { it.seriesId == id }

    suspend fun byIsbn(isbn: String) =
        ktor.get("$baseUrl/v1/works/identifiers") { parameter("identifier", isbn) }
            .body<MangaBakaResponse<List<MangaBakaWork>>>().data.filter { it.isbn == isbn }

    suspend fun images(id: MangaBakaSeriesId, language: String) =
        pages<MangaBakaImage>("series/$id/images", language).filter { it.seriesId == id }

    private suspend inline fun <reified T> pages(path: String, language: String? = null): List<T> {
        val rows = mutableListOf<T>()
        var page = 1
        do {
            val response = ktor.get("$baseUrl/v1/$path") {
                parameter("page", page++)
                parameter("limit", 50)
                if (language != null) {
                    parameter("language", language)
                    parameter("type", "volume")
                }
            }.body<MangaBakaResponse<List<T>>>()
            rows.addAll(response.data)
        } while (response.pagination?.next != null && response.data.isNotEmpty() && page <= 100)
        return rows
    }

    suspend fun getTags(
        query: String? = null,
        ids: List<MangaBakaTagId>? = null,
        parent: MangaBakaTagId? = null,
        depth: Int? = null,
        contentRatings: List<MangaBakaContentRating>? = null,
        isGenre: Boolean? = null,
        page: Int? = null,
        limit: Int? = null
    ): List<MangaBakaSeriesTag> {
        val response: MangaBakaResponse<List<MangaBakaSeriesTag>> = ktor.get("${baseUrl}/v1/tags") {
            query?.let { parameter("q", it) }
            ids?.forEach { parameter("id", it.value) }
            parent?.let { parameter("parent", it.value) }
            depth?.let { parameter("depth", it) }
            contentRatings?.forEach { parameter("content_rating", it.name.lowercase()) }
            isGenre?.let { parameter("is_genre", it) }
            page?.let { parameter("page", it) }
            limit?.let { parameter("limit", it) }
        }.body()
        return response.data
    }
}
