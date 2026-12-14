package snd.komf.mediaserver.metadata

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import snd.komf.mediaserver.jobs.MetadataJobEvent.*
import snd.komf.mediaserver.model.MediaServerThumbnailId
import snd.komf.model.Image
import snd.komf.providers.CoreProviders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetadataRefreshTest {
    private val old = MediaServerThumbnailId("old")
    private val new = MediaServerThumbnailId("new")

    @Test
    fun `missing images and unsuccessful uploads retain existing covers`() = runBlocking {
        val deleted = mutableListOf<MediaServerThumbnailId>()
        updateThumbnail(old, null, false, { error("unexpected upload") }, { deleted.add(it) })
        updateThumbnail(old, Image(), false, { null }, { deleted.add(it) })
        updateThumbnail(old, Image(), false, { old }, { deleted.add(it) })
        assertFailsWith<IllegalStateException> {
            updateThumbnail(old, Image(), false, { error("failed") }, { deleted.add(it) })
        }
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun `confirmed replacements and explicit resets remove tracked covers`() = runBlocking {
        val events = mutableListOf<String>()
        val result = updateThumbnail(old, Image(), false, { events.add("upload"); new }, { events.add(it.value) })
        assertEquals(new, result)
        updateThumbnail(new, null, true, { error("unexpected upload") }, { events.add(it.value) })
        assertEquals(listOf("upload", "old", "new"), events)
    }

    @Test
    fun `scan counts errors even when followed by completion`() = runBlocking {
        val provider = ProviderErrorEvent(CoreProviders.MANGA_BAKA, "missing")
        assertTrue(flowOf(provider, PostProcessingStartEvent, CompletionEvent).hadScanErrors())
        assertTrue(flowOf(ProcessingErrorEvent("failed"), CompletionEvent).hadScanErrors())
        assertFalse(flowOf(PostProcessingStartEvent, CompletionEvent, provider).hadScanErrors())
    }
}
