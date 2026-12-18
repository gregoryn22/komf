package snd.komf.mangabaka.model

enum class MangaBakaSourceSite(val path: String, val pattern: Regex) {
    ANILIST("anilist", Regex("""anilist\.co/manga/(\d+)""")),
    MAL("my-anime-list", Regex("""myanimelist\.net/manga/(\d+)""")),
    KITSU("kitsu", Regex("""kitsu\.(?:app|io)/manga/(\d+)""")),
    ANIME_PLANET("anime-planet", Regex("""anime-planet\.com/manga/([a-z0-9_-]+)""")),
    MANGA_UPDATES("manga-updates", Regex("""mangaupdates\.com/series/([a-z0-9]+)"""))
}

data class MangaBakaSourceId(val site: MangaBakaSourceSite, val id: String) {
    companion object {
        private val url = Regex("""^(?:https?://)?(?:www\.)?([^/?#]+/[^/?#]+/[^/?#]+)(?:[/?#].*)?$""")

        fun parse(text: String): MangaBakaSourceId? {
            val path = url.matchEntire(text.trim().lowercase())?.groupValues?.get(1) ?: return null
            for (site in MangaBakaSourceSite.entries) {
                val id = site.pattern.matchEntire(path)?.groupValues?.get(1) ?: continue
                if (site != MangaBakaSourceSite.ANIME_PLANET && site != MangaBakaSourceSite.MANGA_UPDATES) {
                    return id.toIntOrNull()?.takeIf { it > 0 }?.let { MangaBakaSourceId(site, it.toString()) }
                }
                return MangaBakaSourceId(site, id)
            }
            return null
        }
    }
}
