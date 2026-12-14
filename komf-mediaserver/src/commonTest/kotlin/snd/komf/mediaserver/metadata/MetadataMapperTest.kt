package snd.komf.mediaserver.metadata

import snd.komf.mediaserver.model.MediaServerBook
import snd.komf.mediaserver.model.MediaServerBookId
import snd.komf.mediaserver.model.MediaServerBookMetadata
import snd.komf.mediaserver.model.MediaServerLibraryId
import snd.komf.mediaserver.model.MediaServerSeriesId
import snd.komf.mediaserver.model.MediaServerSeriesMetadata
import snd.komf.model.SeriesMetadata
import snd.komf.model.SeriesStatus
import snd.komf.model.SeriesTitle
import snd.komf.model.BookMetadata
import snd.komf.model.BookRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MetadataMapperTest {

    private fun book(numberLock: Boolean = false, numberSortLock: Boolean = false) = MediaServerBook(
        id = MediaServerBookId("1"),
        seriesId = MediaServerSeriesId("s1"),
        libraryId = MediaServerLibraryId("lib1"),
        seriesTitle = "Test Series",
        name = "Test Book",
        url = "/test",
        number = 1,
        oneshot = false,
        deleted = false,
        metadata = MediaServerBookMetadata(
            title = "Test Book",
            summary = null,
            number = "1",
            numberSort = "1.0",
            releaseDate = null,
            authors = emptyList(),
            tags = emptyList(),
            isbn = null,
            links = emptyList(),
            titleLock = false,
            summaryLock = false,
            numberLock = numberLock,
            numberSortLock = numberSortLock,
            releaseDateLock = false,
            authorsLock = false,
            tagsLock = false,
            isbnLock = false,
            linksLock = false,
        )
    )

    private val bookMetadata = BookMetadata(number = BookRange(5.0))

    @Test
    fun `respectBookNumberLock=false always writes number`() {
        val mapper = MetadataMapper(respectBookNumberLock = false)
        val result = mapper.toBookMetadataUpdate(bookMetadata, null, book(numberLock = true))
        assertEquals("5", result.number)
        assertEquals(5.0, result.numberSort)
    }

    @Test
    fun `respectBookNumberLock=true skips number when locked`() {
        val mapper = MetadataMapper(respectBookNumberLock = true)
        val result = mapper.toBookMetadataUpdate(bookMetadata, null, book(numberLock = true, numberSortLock = true))
        assertNull(result.number)
        assertNull(result.numberSort)
    }

    @Test
    fun `respectBookNumberLock=true writes number when not locked`() {
        val mapper = MetadataMapper(respectBookNumberLock = true)
        val result = mapper.toBookMetadataUpdate(bookMetadata, null, book(numberLock = false, numberSortLock = false))
        assertEquals("5", result.number)
        assertEquals(5.0, result.numberSort)
    }

    @Test
    fun `respectBookNumberLock=true skips number only, not numberSort independently`() {
        val mapper = MetadataMapper(respectBookNumberLock = true)
        val resultNumberLocked = mapper.toBookMetadataUpdate(bookMetadata, null, book(numberLock = true, numberSortLock = false))
        assertNull(resultNumberLocked.number)
        assertEquals(5.0, resultNumberLocked.numberSort)

        val resultSortLocked = mapper.toBookMetadataUpdate(bookMetadata, null, book(numberLock = false, numberSortLock = true))
        assertEquals("5", resultSortLocked.number)
        assertNull(resultSortLocked.numberSort)
    }

    @Test
    fun `sort field is independent of display number`() {
        val mapper = MetadataMapper(true)
        val patch = bookMetadata.copy(numberSort = 8.25)
        assertEquals(8.25, mapper.toBookMetadataUpdate(patch, null, book()).numberSort)
        val displayOnly = mapper.toBookMetadataUpdate(patch.copy(numberSort = null), null, book())
        assertNull(displayOnly.numberSort)
        assertEquals(false, displayOnly.numberSortLock)
        val sortOnly = mapper.toBookMetadataUpdate(patch.copy(number = null), null, book())
        assertEquals(8.25, sortOnly.numberSort)
        assertNull(sortOnly.number)
        assertEquals(true, sortOnly.numberSortLock)
        assertNull(mapper.toBookMetadataUpdate(patch, null, book(numberSortLock = true)).numberSort)
    }

    @Test
    fun `alternative title and sort title locks are independent`() {
        val series = MediaServerSeriesMetadata(
            status = SeriesStatus.ONGOING, title = "A", titleSort = "A", alternativeTitles = emptyList(),
            summary = "", readingDirection = null, publisher = null, alternativePublishers = emptySet(),
            ageRating = null, language = null, genres = emptyList(), tags = emptyList(), totalBookCount = null,
            authors = emptyList(), releaseYear = null, links = emptyList(), statusLock = false,
            titleLock = false, titleSortLock = false, alternativeTitlesLock = true, summaryLock = false,
            readingDirectionLock = false, publisherLock = false, ageRatingLock = false, languageLock = false,
            genresLock = false, tagsLock = false, totalBookCountLock = false, authorsLock = false,
            releaseYearLock = false, linksLock = false
        )
        val patch = SeriesMetadata(title = SeriesTitle("Main", null, "en"), titles = listOf(SeriesTitle("Alt", null, "en")))
        val mapper = MetadataMapper()
        val locked = mapper.toSeriesMetadataUpdate(patch, series)
        assertNull(locked.alternativeTitles)
        assertEquals(patch.title, locked.titleSort)
        val unlocked = mapper.toSeriesMetadataUpdate(patch, series.copy(alternativeTitlesLock = false, titleSortLock = true))
        assertEquals(patch.titles, unlocked.alternativeTitles)
        assertNull(unlocked.titleSort)
    }
}
