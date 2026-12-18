package snd.komf.providers.mangabaka

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.reactivecircus.cache4k.Cache
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import snd.komf.mangabaka.model.MangaBakaSeries
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaType
import snd.komf.mangabaka.model.MangaBakaSeriesState
import snd.komf.mangabaka.model.MangaBakaSourceId
import snd.komf.model.Image
import snd.komf.model.MatchQuery
import snd.komf.model.MediaType
import snd.komf.model.ProviderBookId
import snd.komf.model.ProviderBookMetadata
import snd.komf.model.ProviderSeriesId
import snd.komf.model.ProviderSeriesMetadata
import snd.komf.model.SeriesSearchResult
import snd.komf.providers.CoreProviders
import snd.komf.providers.MetadataProvider
import snd.komf.util.NameSimilarityMatcher
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

private val separators = Regex("""[\s\p{Pd}:：]+""")
internal fun normalizedTitle(title: String) = title.trim().lowercase().replace(separators, " ")

class MangaBakaMetadataProvider(
    private val dataSource: MangaBakaDataSource,
    private val metadataMapper: MangaBakaMetadataMapper,
    private val nameMatcher: NameSimilarityMatcher,
    private val coverFetchClient: HttpClient?,
    mediaType: MediaType,
) : MetadataProvider {
    private val typeExcludes: List<MangaBakaType>? = when (mediaType) {
        MediaType.MANGA -> listOf(MangaBakaType.NOVEL)
        else -> null
    }
    private val typeIncludes: List<MangaBakaType>? = when (mediaType) {
        MediaType.MANGA -> null
        MediaType.NOVEL -> listOf(MangaBakaType.NOVEL)
        MediaType.COMIC -> listOf(MangaBakaType.OEL, MangaBakaType.OTHER)
        MediaType.WEBTOON -> listOf(MangaBakaType.MANHUA, MangaBakaType.MANHWA)
    }

    private val cache = Cache.Builder<MangaBakaSeriesId, MangaBakaSeries>()
        .expireAfterWrite(30.minutes)
        .build()

    override fun providerName() = CoreProviders.MANGA_BAKA

    override suspend fun getSeriesMetadata(seriesId: ProviderSeriesId): ProviderSeriesMetadata {
        val id = seriesId.toMangaBakaId()
        val series = cache.get(id) { dataSource.getSeries(id) }
        val cover = fetchCover(series)

        return metadataMapper.toSeriesMetadata(series, cover)
    }

    override suspend fun getSeriesCover(seriesId: ProviderSeriesId): Image? {
        val id = seriesId.toMangaBakaId()
        val series = findSeries(id) ?: return null
        return fetchCover(series)
    }

    override suspend fun getBookMetadata(
        seriesId: ProviderSeriesId,
        bookId: ProviderBookId
    ): ProviderBookMetadata {
        TODO("Not yet implemented")
    }

    override suspend fun searchSeries(
        seriesName: String,
        limit: Int
    ): Collection<SeriesSearchResult> {
        parseMangaBakaSeriesUrl(seriesName)?.let { return searchById(it) }

        MangaBakaSourceId.parse(seriesName)?.let { source ->
            return dataSource.bySource(source).filter { it.state == MangaBakaSeriesState.ACTIVE }
                .distinctBy { it.id }.take(limit).map {
                    cache.put(it.id, it)
                    metadataMapper.toSeriesSearchResult(it)
                }
        }

        val results = dataSource.search(
            title = seriesName,
            types = typeIncludes,
            typesNot = typeExcludes,
        )
        results.forEach { cache.put(it.id, it) }

        return results.take(limit).map { metadataMapper.toSeriesSearchResult(it) }
    }

    // a pasted series url is an explicit pick, so media type filters are intentionally not applied
    private suspend fun searchById(id: MangaBakaSeriesId): Collection<SeriesSearchResult> {
        val series = findSeries(id) ?: return emptyList()
        return listOf(metadataMapper.toSeriesSearchResult(series))
    }

    private suspend fun findSeries(id: MangaBakaSeriesId): MangaBakaSeries? {
        return try {
            cache.get(id) { dataSource.getSeries(id) }
        } catch (e: ClientRequestException) {
            if (e.response.status != HttpStatusCode.NotFound) throw e
            null
        } catch (e: NoSuchElementException) {
            // local database has no row for this id
            null
        }
    }

    override suspend fun matchSeriesMetadata(matchQuery: MatchQuery): ProviderSeriesMetadata? {
        val series = identify(matchQuery) ?: return null
        cache.put(series.id, series)
        return metadataMapper.toSeriesMetadata(series, fetchCover(series))
    }

    private fun eligible(series: MangaBakaSeries) =
        series.state == MangaBakaSeriesState.ACTIVE &&
            typeIncludes?.contains(series.type) != false && typeExcludes?.contains(series.type) != true

    private suspend fun identify(query: MatchQuery): MangaBakaSeries? {
        val name = query.seriesName.trim()
        val links = listOf(name) + query.seriesLinks.map { it.url }
        val ids = links.mapNotNull(::parseMangaBakaSeriesUrl).distinct()
        if (ids.isNotEmpty()) {
            return ids.singleOrNull()?.let { findSeries(it) }?.takeIf(::eligible)
        }

        // A source can point to several editions. Independent links must agree.
        var linked: List<MangaBakaSeries>? = null
        for (source in links.mapNotNull(MangaBakaSourceId::parse).distinct()) {
            val rows = dataSource.bySource(source).distinctBy { it.id }
            if (rows.isEmpty()) continue
            val candidates = rows.filter(::eligible)
            linked = linked?.filter { row -> candidates.any { it.id == row.id } } ?: candidates
            if (linked.isEmpty()) return null
        }
        linked?.let { return it.singleOrNull() ?: bestMatch(query, it) }
        if (name.isBlank() || MangaBakaSourceId.parse(name) != null) return null

        val title = name.take(400)
        val matches = dataSource.match(title, typeIncludes, typeExcludes).filter(::eligible)
        val key = normalizedTitle(name)
        val exact = matches.filter { row -> row.titles.orEmpty().any { normalizedTitle(it.title) == key } }
        if (exact.isNotEmpty()) return bestMatch(query, exact)
        val fallback = dataSource.fuzzySearch(title, typeIncludes, typeExcludes)
        return bestMatch(query, (matches + fallback).filter(::eligible))
    }

    private fun bestMatch(query: MatchQuery, rows: List<MangaBakaSeries>): MangaBakaSeries? {
        val name = query.seriesName.trim()
        val ranked = rows.distinctBy { it.id }.mapNotNull { row ->
            val distance = row.titles.orEmpty().mapNotNull { alias ->
                if (nameMatcher.exactOnly || name.length <= 3) nameMatcher.distanceIfMatched(name, alias.title)
                else nameMatcher.distanceIfMatched(normalizedTitle(name), normalizedTitle(alias.title))
            }.minOrNull() ?: return@mapNotNull null
            row to distance
        }
        val best = ranked.minOfOrNull { it.second } ?: return null
        val tied = ranked.filter { it.second == best }.map { it.first }
        return tied.singleOrNull() ?: query.startYear?.let { year ->
            tied.singleOrNull { it.published?.startDate?.year == year }
        }
    }

    private suspend fun fetchCover(series: MangaBakaSeries): Image? {
        if (coverFetchClient == null || series.cover.x350?.x1 == null) return null
        val url = series.cover.x350.x1
        return try {
            val response = coverFetchClient.get(url)
            Image(
                response.body(),
                response.contentType()?.let { "${it.contentType}/${it.contentSubtype}" }
            )
        } catch (e: ClientRequestException) {
            if (e.response.status == HttpStatusCode.NotFound) {
                logger.warn { "Cover image not found for series ${series.id} (${e.response.status}), continuing without cover" }
                null
            } else throw e
        }
    }

    private fun ProviderSeriesId.toMangaBakaId() = MangaBakaSeriesId(this.value.toLong())
}
