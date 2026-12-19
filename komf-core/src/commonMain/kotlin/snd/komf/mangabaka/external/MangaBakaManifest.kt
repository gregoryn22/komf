package snd.komf.mangabaka.external

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val v2Directory = "https://api.mangabaka.org/v2/database"

internal data class CatalogArchive(
    val url: String,
    val checksum: String,
    val size: Long? = null,
    val seriesCount: Long? = null,
)

@Serializable
private data class Manifest(val days: List<Day>)

@Serializable
private data class Day(
    val date: LocalDate,
    @SerialName("schema_version") val schema: String,
    @SerialName("series_count") val count: Long,
    val files: List<ArchiveFile>,
)

@Serializable
private data class ArchiveFile(val format: String, val file: String, val size: Long, val sha256: String)

internal fun latestArchive(manifest: String): CatalogArchive {
    val day = Json { ignoreUnknownKeys = true }.decodeFromString<Manifest>(manifest)
        .days.maxByOrNull { it.date } ?: error("Empty MangaBaka manifest")
    check(day.schema == "2.0") { "Unsupported MangaBaka dump schema: ${day.schema}" }
    val zip = day.files.single { it.format == "zip" }
    check(zip.file == "series.v2.${day.date}.zip" && zip.size > 0 && day.count > 0 &&
        zip.sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Invalid MangaBaka manifest entry" }
    return CatalogArchive("$v2Directory/${zip.file}", zip.sha256.lowercase(), zip.size, day.count)
}
