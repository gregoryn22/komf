package snd.komf.providers.mangabaka

import snd.komf.mangabaka.model.MangaBakaSeries
import snd.komf.mangabaka.model.MangaBakaSeriesId
import snd.komf.mangabaka.model.MangaBakaType
import snd.komf.mangabaka.model.MangaBakaSourceId

interface MangaBakaDataSource {
    suspend fun search(
        title: String,
        types: List<MangaBakaType>? = null,
        typesNot: List<MangaBakaType>? = null,
    ): List<MangaBakaSeries>

    suspend fun fuzzySearch(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ): List<MangaBakaSeries> = search(title, types, typesNot)

    suspend fun bySource(source: MangaBakaSourceId): List<MangaBakaSeries>

    suspend fun match(
        title: String,
        types: List<MangaBakaType>?,
        typesNot: List<MangaBakaType>?
    ): List<MangaBakaSeries>

    suspend fun getSeries(id: MangaBakaSeriesId): MangaBakaSeries
}
