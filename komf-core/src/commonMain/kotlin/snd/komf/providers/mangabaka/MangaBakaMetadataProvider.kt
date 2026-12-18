package snd.komf.providers.mangabaka

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.reactivecircus.cache4k.Cache
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import snd.komf.mangabaka.model.MangaBakaCover
import snd.komf.mangabaka.model.MangaBakaImage
import snd.komf.mangabaka.model.MangaBakaWork
import snd.komf.mangabaka.model.isbn13
import snd.komf.model.BookMetadata
import snd.komf.model.BookRange
import snd.komf.model.SeriesBook
import snd.komf.model.WebLink
import snd.komf.providers.MangaBakaConfig
import snd.komf.providers.MetadataConfigApplier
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
    private val config: MangaBakaConfig = MangaBakaConfig(),
    private val details: MangaBakaDetails = MangaBakaDetails(null, null),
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
        return metadata(series, coverChoice(seriesId.value))
    }

    override suspend fun getSeriesCover(seriesId: ProviderSeriesId): Image? {
        val id = seriesId.toMangaBakaId()
        val series = findSeries(id) ?: return null
        return fetchCover(series, coverChoice(seriesId.value))
    }

    override suspend fun getBookMetadata(
        seriesId: ProviderSeriesId,
        bookId: ProviderBookId
    ): ProviderBookMetadata {
        val id = seriesId.toMangaBakaId()
        check(volumesEnabled) { "MangaBaka volume metadata is disabled" }
        val work = details.work(id, bookId.id)
            ?: throw NoSuchElementException("No matching MangaBaka volume in series $id")
        val metadata = BookMetadata(
            title = work.subtitle?.takeIf { it.isNotBlank() },
            summary = work.description?.desc?.takeIf { it.isNotBlank() },
            number = work.number?.let { BookRange(it) },
            releaseDate = work.releaseDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            isbn = work.isbn,
            links = work.links.orEmpty().filter { it.link.startsWith("https://") }.map { WebLink(it.type, it.link) },
            thumbnail = if (config.bookMetadata.thumbnail) volumeCover(work) else null
        )
        return MetadataConfigApplier.apply(ProviderBookMetadata(bookId, seriesId, metadata), config.bookMetadata)
            .copy(seriesId = seriesId)
    }

    private val volumesEnabled = config.volumeMetadata && config.seriesMetadata.books

    private suspend fun volumes(id: MangaBakaSeriesId) =
        if (volumesEnabled) details.works(id) else emptyList()

    private fun MangaBakaWork.asBook() = SeriesBook(
        ProviderBookId(id), number?.let { BookRange(it) }, subtitle ?: "Volume ${number?.let { BookRange(it) }}", "volume",
        collections.orEmpty().firstOrNull { it.type == "volume" }?.medium
    )

    private suspend fun metadata(series: MangaBakaSeries, choice: CoverChoice? = null): ProviderSeriesMetadata {
        val record = metadataMapper.toSeriesMetadata(series, fetchCover(series, choice))
        return record.copy(books = volumes(series.id).map { it.asBook() })
    }

    suspend fun matchVolume(
        seriesId: ProviderSeriesId, isbn: String?, number: BookRange?, edition: String?
    ): SeriesBook? {
        if (!volumesEnabled) return null
        val id = seriesId.toMangaBakaId()
        val rows = volumes(id)
        if (!isbn.isNullOrBlank()) {
            // An ISBN identifies an edition. Never replace an unmatched ISBN with another edition's.
            val normalized = isbn13(isbn) ?: return null
            val matching = rows.filter { it.isbn == normalized }
            if (matching.isNotEmpty()) return matching.singleOrNull()?.asBook()
            return details.byIsbn(normalized).singleOrNull { it.seriesId == id }?.asBook()
        }
        if (number == null || number.start != number.end) return null
        val medium = edition?.takeIf { it.isNotBlank() } ?: config.volumeMedium
        return rows.singleOrNull { row ->
            row.number == number.start && row.collections.orEmpty().any {
                it.type == "volume" && it.language?.iso.equals(config.volumeLanguage, true) &&
                    it.medium.equals(medium, true)
            }
        }?.asBook()
    }

    override suspend fun searchSeries(
        seriesName: String,
        limit: Int
    ): Collection<SeriesSearchResult> {
        parseMangaBakaSeriesUrl(seriesName)?.let { id ->
            val filter = coverFilter(seriesName) ?: return searchById(id)
            val series = findSeries(id) ?: return emptyList()
            val (language, volume) = filter
            val base = metadataMapper.toSeriesSearchResult(series)
            return details.images(series.id, language)
                .filter { it.id != null && (volume == null || it.number == volume) }
                .sortedBy { it.number }
                .take(limit)
                .map { row ->
                    val label = row.number?.let { "Vol. ${BookRange(it)}" } ?: "Cover"
                    base.copy(
                        resultId = "${series.id}:${CoverChoice(language, row.id!!)}",
                        title = "${base.title} — $label ($language)",
                        imageUrl = row.image.x350?.x1 ?: row.image.resizedUrl() ?: row.image.raw?.url
                    )
                }
        }

        MangaBakaSourceId.parse(seriesName)?.let { source ->
            return dataSource.bySource(source).filter { it.state == MangaBakaSeriesState.ACTIVE }
                .distinctBy { it.id }.take(limit).map {
                    cache.put(it.id, it)
                    metadataMapper.toSeriesSearchResult(it)
                }
        }

        if (volumesEnabled) isbn13(seriesName)?.let { isbn ->
            return details.byIsbn(isbn).map { it.seriesId }.distinct().take(limit)
                .mapNotNull { findSeries(it) }.map { metadataMapper.toSeriesSearchResult(it) }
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
        return metadata(series)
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
        if (volumesEnabled) {
            val isbn = isbn13(query.bookQualifier?.isbn) ?: isbn13(name)
            if (isbn != null) {
                val seriesIds = details.byIsbn(isbn).map { it.seriesId }.distinct()
                if (seriesIds.isNotEmpty()) return seriesIds.singleOrNull()?.let { findSeries(it) }?.takeIf(::eligible)
            }
        }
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

    private suspend fun fetchCover(series: MangaBakaSeries, choice: CoverChoice?): Image? {
        if (coverFetchClient == null || !config.seriesMetadata.thumbnail) return null
        if (choice != null) {
            val selected = details.images(series.id, choice.language).singleOrNull { it.id == choice.imageId }
            // Preserve the existing poster if a saved selection is temporarily unavailable.
            return selected?.let { download(it.image, highResolution = true) }
        }
        for (preference in config.coverLanguages.distinct()) {
            val language = if (preference == "original") series.originalLanguage ?: continue else preference.lowercase()
            val images = details.images(series.id, language).filter { it.number == 1.0 }
            bestCover(images)?.let { return it }
        }
        return download(series.cover, highResolution = config.coverLanguages.isNotEmpty())
    }

    private suspend fun volumeCover(work: MangaBakaWork): Image? {
        if (coverFetchClient == null) return null
        bestCover(work.images.orEmpty().filter {
            it.seriesId == work.seriesId && it.type == "volume" && (it.workId == null || it.workId == work.id)
        })?.let { return it }
        val language = work.collections.orEmpty().firstOrNull { it.type == "volume" }?.language?.iso ?: return null
        val images = details.images(work.seriesId, language)
        return bestCover(images.filter { it.workId == work.id })
            ?: bestCover(images.filter { it.workId == null && it.number == work.number })
    }

    private suspend fun bestCover(images: List<MangaBakaImage>): Image? {
        for (row in images.sortedByDescending { it.image.raw?.width ?: 0 }) {
            download(row.image, highResolution = true)?.let { return it }
        }
        return null
    }

    private suspend fun download(cover: MangaBakaCover, highResolution: Boolean): Image? {
        val client = coverFetchClient ?: return null
        val resized = cover.resizedUrl()
        val urls = if (highResolution) listOf(resized, cover.raw?.url, cover.x350?.x1)
            else listOf(cover.x350?.x1, resized, cover.raw?.url)
        for (url in urls.filterNotNull().distinct()) {
            try {
                val response = client.get(url)
                val type = response.contentType()
                if (response.status.value !in 200..299 || (type != null && type.contentType != "image")) continue
                val bytes = response.body<ByteArray>()
                if (bytes.isNotEmpty()) return Image(bytes, type?.let { "${it.contentType}/${it.contentSubtype}" })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug(e) { "MangaBaka cover unavailable, trying next image" }
            }
        }
        return null
    }

    private fun MangaBakaCover.resizedUrl() = urlTemplate?.replace("{width}", "960")?.replace("{format}", "jpg")

    private fun ProviderSeriesId.toMangaBakaId(): MangaBakaSeriesId {
        require(':' !in value || coverChoice(value) != null) { "Invalid MangaBaka cover selection" }
        return MangaBakaSeriesId(value.substringBefore(':').toLong())
    }
}
