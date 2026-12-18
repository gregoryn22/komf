package snd.komf.providers.mangabaka

import snd.komf.mangabaka.model.MangaBakaSeries
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaType
import snd.komf.mangabaka.model.MangaBakaSourceId
import snd.komf.mangabaka.repository.MangaBakaRepository

class MangaBakaDbDataSource(private val repository: MangaBakaRepository) : MangaBakaDataSource {

    override suspend fun bySource(source: MangaBakaSourceId) = repository.bySource(source)

    override suspend fun match(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ) = repository.search(title, types, typesNot)

    override suspend fun fuzzySearch(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ) = repository.search(title, types, typesNot, fuzzy = true)

    override suspend fun search(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ): List<MangaBakaSeries> {
        return repository.search(title, types, typesNot)
    }

    override suspend fun getSeries(id: MangaBakaSeriesId): MangaBakaSeries {
        return repository.get(id)
    }
}
