package snd.komf.providers.mangabaka

import snd.komf.mangabaka.model.MangaBakaSeriesId

// A manual choice travels with the stored provider ID, never with an arbitrary image URL.
internal data class CoverChoice(val language: String, val imageId: Long) {
    override fun toString() = "$language:$imageId"
}

private const val languagePattern = "[a-zA-Z]{2,3}(?:-[a-zA-Z]{2,4}){0,2}"
private val coverQuery = Regex("#covers=($languagePattern)(?:/([0-9]+))?$")
private val savedCover = Regex("[0-9]+:($languagePattern):([0-9]+)")

internal fun coverFilter(url: String) = coverQuery.find(url.trim())?.let {
    it.groupValues[1].lowercase() to it.groupValues[2].toDoubleOrNull()
}

internal fun coverChoice(value: String) = savedCover.matchEntire(value)?.let {
    CoverChoice(it.groupValues[1], it.groupValues[2].toLong())
}

// matches both the site's page url (https://mangabaka.org/manga/602380/Salamander)
// and the short form komf writes into series links (https://mangabaka.org/602380)
private val seriesUrlRegex = Regex(
    """^(?:https?://)?(?:www\.)?mangabaka\.org/(?:(?:manga|novel|manhwa|manhua|oel|other)/)?(\d+)(?:[/?#].*)?$""",
    RegexOption.IGNORE_CASE
)

fun parseMangaBakaSeriesUrl(text: String): MangaBakaSeriesId? {
    val id = seriesUrlRegex.matchEntire(text.trim())?.groupValues?.get(1) ?: return null
    return id.toLongOrNull()?.let { MangaBakaSeriesId(it) }
}
