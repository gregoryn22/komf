package snd.komf.mangabaka.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MangaBakaWork(
    val id: String,
    @SerialName("series_id") val seriesId: MangaBakaSeriesId,
    @SerialName("count_type") val countType: String? = null,
    @SerialName("sub_title") val subtitle: String? = null,
    @SerialName("sequence_numeric") val number: Double? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    val description: Description? = null,
    val identifiers: List<Identifier>? = null,
    val collections: List<Edition>? = null,
    val images: List<MangaBakaImage>? = null,
    val links: List<Link>? = null,
) {
    @Serializable data class Description(val desc: String? = null)
    @Serializable data class Identifier(val name: String, val id: String)
    @Serializable data class Edition(val type: String?, val medium: String?, val language: Language?)
    @Serializable data class Language(val iso: String)
    @Serializable data class Link(val type: String, val link: String)

    val isbn: String? get() = identifiers.orEmpty().filter { it.name.equals("isbn", true) }
        .mapNotNull { isbn13(it.id) }.distinct().singleOrNull()

    val isVolume: Boolean get() = countType == "main" && number != null && number >= 0 &&
        collections.orEmpty().any { it.type == "volume" }
}

@Serializable
data class MangaBakaImage(
    val id: Long? = null,
    @SerialName("series_id") val seriesId: MangaBakaSeriesId,
    @SerialName("work_id") val workId: String? = null,
    @SerialName("index_numeric") val number: Double? = null,
    val type: String? = null,
    val language: String? = null,
    val image: MangaBakaCover
)

fun isbn13(input: String?): String? {
    val digits = input?.filterNot { it == '-' || it.isWhitespace() } ?: return null
    if (digits.length != 13 || digits.any { it !in '0'..'9' }) return null
    if (!digits.startsWith("978") && !digits.startsWith("979")) return null
    val sum = digits.mapIndexed { i, c -> c.digitToInt() * if (i % 2 == 0) 1 else 3 }.sum()
    return digits.takeIf { sum % 10 == 0 }
}
