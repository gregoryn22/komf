# Komga and Kavita Metadata Fetcher

> **Note:** This is a fork of [Snd-R/komf](https://github.com/Snd-R/komf) with additional
> features and fixes (see [What's different in this fork](#whats-different-in-this-fork)).
> Prebuilt Docker images are published to GitHub Container Registry at
> [`ghcr.io/gregoryn22/komf`](https://github.com/gregoryn22/komf/pkgs/container/komf).
> For the original project, see [Snd-R/komf releases](https://github.com/Snd-R/komf/releases).

## What's different in this fork

Compared to upstream, this fork adds:

- **GHCR Docker images** — `ghcr.io/gregoryn22/komf:latest` built automatically from `master`,
  so you can pull and run without building the JAR yourself.
- **Title sanitization** (`postProcessing.titleSanitization`) — strip publisher suffixes,
  release-group tags, and other noise from a series name before it is sent to providers,
  improving match rates. Supports explicit suffixes and regex patterns.
- **Respect book number lock** (`postProcessing.respectBookNumberLock`) — skip overwriting a
  book's number / numberSort when that field is locked in the media server. Also settable via
  the `KOMF_KOMGA_RESPECT_BOOK_NUMBER_LOCK` env var.
- **Provider error isolation** — a single failing metadata provider no longer aborts the whole
  search / match / aggregate; the error is reported and remaining providers continue.
- **Improved manga book ordering** — volume/chapter parsing order and regex patterns reworked,
  with a warning when multiple books resolve to the same sort number.
- **MangaBaka & parser robustness fixes** — lenient JSON parsing, nullable-field handling,
  404 cover handling, and BookNameParser improvements (incl. upstream PRs #273 and #294).
- **Replace grayscale series covers** (`replaceGrayscaleSeriesCovers`, *experimental*) — upload
  the provider's cover only for series whose current poster looks like an interior manga page.
  See [Replacing interior-page posters](#replacing-interior-page-posters-experimental).
- **Series cover fallback for books** (`fallbackUseSeriesCoverForBook`) — when both `bookCovers`
  and `seriesCovers` are enabled and a provider has no cover for a book, use the series cover
  instead of leaving the first page. From upstream PR 281 by mjoetodd.
- **MangaUpdates English title matching** — MangaUpdates lists most series under a romanized
  title (e.g. "Shingeki no Kyojin"). Matching now also accepts the alternate name the search
  hit (e.g. "Attack on Titan"), so English-named series match without extra requests. Idea from
  upstream PR 339 by xxxarmitagexxx.
- **Identify by MangaBaka URL** — paste a MangaBaka series URL (e.g.
  `https://mangabaka.org/manga/602380/Salamander`) into the manual search to get that exact
  series as the MangaBaka result, bypassing name matching. Identifying from it is remembered for
  future automatic matches like any other manual pick.
- **MangaBaka matching in API and DATABASE modes** supports manga and novel URLs, plus
  series links from AniList, MyAnimeList, Kitsu (numeric IDs), Anime-Planet and MangaUpdates
  (short codes). Paste a link in manual search to see all matching records. Automatic matching
  uses existing series links first, respects library type, and uses publication year to break
  title ties. Unresolved ties are left for manual identification. API mode tries MangaBaka's
  beta title matcher before falling back to v1 search. Database mode searches the installed
  catalog locally. The next catalog refresh adds indexes for faster provider ID lookups.

## Overview
Komga and Kavita Metadata Fetcher is a tool that fetches metadata and thumbnails for your digital comic book library.\
It
can automatically pick up added series and update their metadata and thumbnail.\
You can also manually search and
identify series, or match the entire library or a series.

### Komga and Kavita webui integration
Browser web extension will let configure komf and identify series directly from komga or kavita webui
- [Chrome download]( https://chromewebstore.google.com/detail/komf/bhppjldobkpocplgfcimljjhdjgbpdnh)
- [Firefox download](https://addons.mozilla.org/en-US/firefox/addon/komf/)
- deprecated [Komf userscript](https://github.com/Snd-R/komf-userscript) is still functional, but it will not receive new updates

## Building

To build the application, follow these steps:

1. Run `./gradlew :komf-app:clean :komf-app:shadowjar`.
2. The output will be in `komf-app/build/libs`.

## Running

To run the application, you can either use the JAR file or Docker Compose.

### Running with JAR

To run the application using the JAR file, follow these steps:

1. Ensure you have Java 17 or higher installed on your system.
2. Run `java -jar komf-1.0-SNAPSHOT-all.jar <path to config>`.

### Running with Docker Compose

To run the application using Docker Compose, use the following YAML configuration:

```yml
version: "3.7"
services:
  komf:
    image: ghcr.io/gregoryn22/komf:latest # fork image; upstream is sndxr/komf:latest
    container_name: komf
    ports:
      - "8085:8085"
    user: "1000:1000"
    environment:
      - KOMF_KOMGA_BASE_URI=http://komga:25600
      - KOMF_KOMGA_USER=admin@example.org
      - KOMF_KOMGA_PASSWORD=admin
      - KOMF_KAVITA_BASE_URI=http://kavita:5000
      - KOMF_KAVITA_API_KEY=16707507-d05d-4696-b126-c3976ae14ffb
      - KOMF_LOG_LEVEL=INFO
      # optional jvm options. Example config for low memory usage. Runs guaranteed cleanup up every 3600000ms(1hour)
      - JAVA_TOOL_OPTIONS=-XX:+UnlockExperimentalVMOptions -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=compact -XX:ShenandoahGuaranteedGCInterval=3600000 -XX:TrimNativeHeapInterval=3600000
    volumes:
      - /path/to/config:/config #path to directory with application.yml and database file
    restart: unless-stopped
```

### Running with Docker Create

```
docker create \
  --name komf \
  -p 8085:8085 \
  -u 1000:1000 \
  -e KOMF_KOMGA_BASE_URI=http://komga:25600 \
  -e KOMF_KOMGA_USER=admin@example.org \
  -e KOMF_KOMGA_PASSWORD=admin \
  -e KOMF_KAVITA_BASE_URI=http://kavita:5000 \
  -e KOMF_KAVITA_API_KEY=16707507-d05d-4696-b126-c3976ae14ffb \
  -e KOMF_LOG_LEVEL=INFO \
  -v /path/to/config:/config \
  --restart unless-stopped \
  ghcr.io/gregoryn22/komf:latest
```

- if you don't already have a komga or kavita network you'll need to network create a new one
    - `docker network create my_network`
- attach komf and media server to new network:
    - `docker network connect my_network komga_or_kavita`
    - `docker network connect my_network komf`
- start the container `docker start komf`

## Example `application.yml` Config

```yml
komga:
  baseUri: http://localhost:25600 #or env:KOMF_KOMGA_BASE_URI
  komgaUser: admin@example.org #or env:KOMF_KOMGA_USER
  komgaPassword: admin #or env:KOMF_KOMGA_PASSWORD
  eventListener:
    enabled: false # if disabled will not connect to komga and won't pick up newly added entries
    metadataLibraryFilter: [ ]  # listen to all events if empty
    metadataSeriesExcludeFilter: [ ]
    notificationsLibraryFilter: [ ] # Will send notifications if any notification source is enabled. If empty will send notifications for all libraries
  metadataUpdate:
    default:
      libraryType: "MANGA" # Can be "MANGA", "NOVEL", "COMIC" or "WEBTOON". Hint to help better match book numbers
      updateModes: [ API ] # can use multiple options at once. available options are API, COMIC_INFO
      aggregate: false # if enabled will search and aggregate metadata from all configured providers
      mergeTags: false # if true and aggregate is enabled will merge tags from all providers
      mergeGenres: false # if true and aggregate is enabled will merge genres from all providers
      bookCovers: false # update book thumbnails
      seriesCovers: false # update series thumbnails
      fallbackUseSeriesCoverForBook: false # If updating series cover and book cover, and no book cover exists, use the series cover for the book cover.
      overrideExistingCovers: true # if false will upload but not select new cover if another cover already exists
      replaceGrayscaleSeriesCovers: false # experimental. upload series cover if the current poster looks like a black and white interior page
      overrideComicInfo: false # Replace existing ComicInfo file. If false, only append additional data
      postProcessing:
        seriesTitle: false # update series title
        seriesTitleLanguage: "en" # series title update language. If empty chose first matching title
        fallbackToAltTitle: false # fallback to first alternative tile if series title is not found
        alternativeSeriesTitles: false # use other title types as alternative title option
        alternativeSeriesTitleLanguages: # alternative title languages
          - "en"
          - "ja"
          - "ja-ro"
        orderBooks: false # will order books using parsed volume or chapter number
        respectBookNumberLock: false # if true, skip overwriting book number/numberSort when locked in komga (env:KOMF_KOMGA_RESPECT_BOOK_NUMBER_LOCK)
        titleSanitization: # strip noise from series name before provider search (improves matching)
          enabled: false
          stripSuffixes: [ ] # case-insensitive literal suffixes removed from the end, e.g. ["(Digital)", "- Manga"]
          stripPatterns: [ ] # regex patterns removed anywhere in the title, e.g. ["\\s*\\[[^\\]]*\\]"] to drop bracketed tags
        scoreTagName: "score" # adds score tag of specified format e.g. "score: 8" only uses integer part of rating. Can be used in search using query: tag:"score: 8" in komga
        readingDirectionValue: # override reading direction for all series. should be one of these: LEFT_TO_RIGHT, RIGHT_TO_LEFT, VERTICAL, WEBTOON
        languageValue: # set default language for series. Must use BCP 47 format e.g. "en"
        #TagName: if specified and if provider has data about publisher in that language then additional tag will be added using format ({TagName}: publisherName)
        #e.g. originalPublisherTagName: "Original Publisher" will add tag "Original Publisher: Shueisha"
        originalPublisherTagName:
        #publisherTagNames:
        #  - tagName: "English Publisher"
        #    language: "en"

kavita:
  baseUri: "http://localhost:5000" #or env:KOMF_KAVITA_BASE_URI
  apiKey: "16707507-d05d-4696-b126-c3976ae14ffb" #or env:KOMF_KAVITA_API_KEY
  eventListener:
    enabled: false # if disabled will not connect to kavita and won't pick up newly added entries
    metadataLibraryFilter: [ ]  # listen to all events if empty
    metadataSeriesExcludeFilter: [ ]
    notificationsLibraryFilter: [ ] # Will send notifications if any notification source is enabled. If empty will send notifications for all libraries
  metadataUpdate:
    default:
      libraryType: "MANGA" # Can be "MANGA", "NOVEL", "COMIC" or "WEBTOON". Hint to help better match book numbers
      updateModes: [ API ] # can use multiple options at once. available options are API, COMIC_INFO
      aggregate: false # if enabled will search and aggregate metadata from all configured providers
      mergeTags: false # if true and aggregate is enabled will merge tags from all providers
      mergeGenres: false # if true and aggregate is enabled will merge genres from all providers
      bookCovers: false #update book thumbnails
      seriesCovers: false #update series thumbnails
      fallbackUseSeriesCoverForBook: false # If updating series cover and book cover, and no book cover exists, use the series cover for the book cover.
      overrideExistingCovers: true # if false will upload but not select new cover if another cover already exists
      lockCovers: true # lock cover images so that kavita does not change them
      postProcessing:
        seriesTitle: false #update series title
        seriesTitleLanguage: "en" # series title update language. If empty chose first matching title
        alternativeSeriesTitles: false # use other title types as alternative title option
        alternativeSeriesTitleLanguages: # alternative title language. Only first language is used. Use single value for consistency
          - "ja-ro"
        orderBooks: false # will order books using parsed volume or chapter number. works only with COMIC_INFO
        respectBookNumberLock: false # if true, skip overwriting book number/numberSort when locked
        titleSanitization: # strip noise from series name before provider search (improves matching)
          enabled: false
          stripSuffixes: [ ] # case-insensitive literal suffixes removed from the end
          stripPatterns: [ ] # regex patterns removed anywhere in the title
        languageValue: # set default language for series. Must use BCP 47 format e.g. "en"

notifications:
  templatesDirectory: "./" # path to a directory with templates
  discord:
    # List of discord webhook urls. Will call these webhooks after series or books were added. 
    webhooks: # config example: webhooks: ["https://discord.com/api/webhooks/9..."] (env:KOMF_DISCORD_WEBHOOKS - comma separated list of webhooks)
    seriesCover: false # include series cover in message
    embedColor: "1F8B4C"
  apprise:
    # List of apprise urls. Will call these after series or books were added. 
    urls:
    seriesCover: false # include series cover as attachment

database:
  file: ./database.sqlite # database file location.

metadataProviders:
  malClientId: "" # required for mal provider. See https://myanimelist.net/forum/?topicid=1973077 env:KOMF_METADATA_PROVIDERS_MAL_CLIENT_ID
  comicVineApiKey: # required for comicVine provider https://comicvine.gamespot.com/api/ env:KOMF_METADATA_PROVIDERS_COMIC_VINE_API_KEY
  comicVineSearchLimit: # define ComicVine search result Limit, default is 10
  comicVineIssueName: # string that contains "{number}" which will be replaced by the issue number ie. "Issue #{number}". Used when an issue has no name on ComicVine, default is null
  comicVineIdFormat: # string that contains "{id}" which will serve to parse the ComicVine volume of a given book from its title or folder name ie. "[cv-{id}]" which will correctly identify '.../Uncanny X-Men Omnibus (2006) [cv-27512]' as being [4050-27512](https://comicvine.gamespot.com/uncanny-x-men-omnibus/4050-27512/)
  bangumiToken: # bangumi provider require a token to show nsfw items https://next.bgm.tv/demo/access-token  env:KOMF_METADATA_PROVIDERS_BANGUMI_TOKEN
  defaultProviders:
    mangaUpdates:
      priority: 10
      enabled: true
      mediaType: "MANGA" # filter used in matching. Can be NOVEL, MANGA or WEBTOON. MANGA type includes everything except novels
      authorRoles: [ "WRITER" ] # roles that will be mapped to author role
      artistRoles: [ "PENCILLER","INKER","COLORIST","LETTERER","COVER" ] # roles that will be mapped to artist role
    mal:
      priority: 20
      enabled: false
      mediaType: "MANGA" # filter used in matching. Can be NOVEL, MANGA or WEBTOON. MANGA type includes everything except novels
    nautiljon:
      priority: 30
      enabled: false
    aniList:
      priority: 40
      enabled: false
      mediaType: "MANGA" # filter used in matching. Can be NOVEL, MANGA or WEBTOON. MANGA type includes everything except novels
      tagsScoreThreshold: 60 # tags with this score or higher will be included
      tagsSizeLimit: 15 # amount of tags that will be included
    yenPress:
      priority: 50
      enabled: false
      mediaType: "MANGA" # filter used in matching. Can be NOVEL or MANGA.
    kodansha:
      priority: 60
      enabled: false
    viz:
      priority: 70
      enabled: false
    bookWalker:
      priority: 80
      enabled: false
      mediaType: "MANGA" # filter used in matching. Can be NOVEL, MANGA or WEBTOON.
    mangaDex:
      priority: 90
      enabled: false
      coverLanguages:
        - "en"
        - "ja"
    bangumi: # Chinese metadata provider. https://bgm.tv/
      priority: 100
      enabled: false
    comicVine: # https://comicvine.gamespot.com/ requires API key. Experimental provider, can mismatch issue numbers
      priority: 110
      enabled: false
    hentag:
      priority: 120
      enabled: false
    webtoons:
      priority: 130
      enabled: false
    mangaBaka:
      priority: 140
      enabled: false
      # Datasource used for metadata retrieval. DATABASE mode will only work if MangaBaka database is installed
      # API or DATABASE 
      mode: API
      # Optional MangaBaka volume and cover settings
      volumeMetadata: false
      volumeLanguage: en
      volumeMedium: digital
      coverLanguages: []
      fetchMissingDetails: false

server:
  port: 8085 # or env:KOMF_SERVER_PORT

logLevel: INFO # or env:KOMF_LOG_LEVEL
```

## MangaBaka database versions

Komf reads existing `mangabaka2.sqlite` files without a new download. Fresh installations
and v1 catalogs keep using v1 until you select v2. The catalog is shared across libraries.

| Refresh request | Effect |
| --- | --- |
| `POST /api/update-manga-baka-db?version=2` | Import the latest [MangaBaka v2 dump](https://mangabaka.org/developers/dumps). |
| `POST /api/update-manga-baka-db` | Refresh the last successfully imported version. |
| `POST /api/update-manga-baka-db?version=1` | Import the latest v1 catalog and resume v1 refreshes. |

In the Kotlin client, collect the flow returned by `updateMangaBakaDb(version = 2)`.
Wait for the final success or error event before switching versions.

The v2 importer supports schema 2.0. It checks ZIP size, SHA-256, schema, series count
and title coverage. Komf replaces the catalog, search index and version preference in
one transaction. A failed import leaves the previous snapshot readable. Both directions
retain saved Komga links and the separate volume and ISBN cache. Allow several GB of
free space for the archive, extracted database and SQLite writes during refresh.

V2 includes tags and volume cover URLs. Komf can select covers locally, then fetch
image bytes from the CDN. Switching back to v1 removes the v2-only cover index.
Komf keeps the v2 data license and terms in the `catalog_legal` table.

## MangaBaka volumes and alternate covers

Set `volumeMetadata: true` with `seriesMetadata.books` enabled to use MangaBaka's beta
works data. An existing ISBN-13 takes priority over the filename. You can also paste an
ISBN-13 in manual search. Komf checks the checksum and series ID and skips books with
unmatched or ambiguous ISBNs. Without an ISBN, an explicit volume number such as `v01`
must match a single edition in the configured language and medium. Choose `digital` or
`paperback` to match your library. Chapter numbers and multi-volume ranges are skipped.

Volume data can include subtitle, summary, number, release date, ISBN, links and cover.
Use the provider's `bookMetadata` field settings to disable individual fields. Coverage varies
by series and edition. Existing metadata locks and cover upload settings still apply.

For automatic posters, set `coverLanguages: [en, original]` to try English volume 1,
then volume 1 in the original language, then the default poster. An empty list keeps the
usual poster. For manual selection, paste `https://mangabaka.org/1995#covers=en` into
Komf search, or use `https://mangabaka.org/1995#covers=en/2` for volume 2 only.
These fragments are Komf search options. Identifying a result saves the image choice
with the manual match. The regular series URL restores default selection.

API mode saves work records, ISBN lookups and cover URLs in SQLite for seven days.
Database mode uses saved details even after expiry. Neither dump includes ISBN or
work records, and v1 also lacks alternate covers. To populate missing details on demand
in database mode, set `fetchMissingDetails: true`. This allows MangaBaka API requests for
those details while keeping series search local. Switching it off retains the cache.
Catalog refreshes preserve this data. Downloading the image bytes still requires network access.

## Metadata update config for a library

You can configure a set of metadata update options that will only be used with specified library. If no options are
specified for a library
then default options will be used. kavita or komga library ids are used as library identifiers

```yaml
komga_or_kavita:
  metadataUpdate:
    default:
      aggregate: false
    library:
      09PERX1TW8GEK:
        updateModes: [ API ]
        aggregate: false
        bookCovers: false
        seriesCovers: false
        fallbackUseSeriesCoverForBook: false
        postProcessing:
          seriesTitle: false
          titleType: LOCALIZED
          alternativeSeriesTitles: false
          languageValue:
      123:
        aggregate: true
        seriesCovers: true
```

### Replacing interior-page posters (experimental)

> **Experimental:** the detection is a simple heuristic and its behavior or thresholds may change.

When a series has no cover of its own, Komga uses the first page of its first book as the poster. For
volume releases that is usually the volume cover, but for chapter releases it is often a black and white
interior page. `replaceGrayscaleSeriesCovers: true` makes komf check the current poster during a metadata
update and, if it is effectively black and white, upload and select the provider's cover, even when
`seriesCovers` is `false` and `overrideExistingCovers` is `false`.

- Series with a user uploaded or sidecar cover are never touched.
- Detection measures how much of the downscaled poster is colored, ignoring overall tint so yellowed or sepia
  scans still count as black and white. Posters with under ~3% colored pixels are replaced.
- Known misses: colored interior pages (e.g. color opening pages, credit pages) are not detected, and real
  covers drawn in black and white will be replaced. The replacement is the provider's cover, so the worst case
  is usually a different cover of the same series.
- Once a poster has been replaced, komf keeps refreshing its own cover on later updates instead of re-checking.
- Intended for Komga. Kavita does not expose which covers were uploaded, so the protection for manually
  uploaded covers does not apply there.

Per-library settings replace the default ones, so set it on each library that should use it:

```yaml
komga:
  metadataUpdate:
    library:
      0E24F01GT2D2P:
        seriesCovers: false
        overrideExistingCovers: false
        replaceGrayscaleSeriesCovers: true
```

## Providers config for a library

You can configure a set of metadata providers that will only be used with specified library. If no providers are
specified for a library
then default providers will be used. kavita or komga library ids are used as library identifiers

```yaml
metadataProviders:
  defaultProviders:
    mangaUpdates:
      priority: 10
      enabled: true
  libraryProviders:
    09PERX1TW8GEK:
      mangaUpdates:
        priority: 10
        enabled: true
      bookWalker:
        priority: 20
        enabled: true
    123:
      aniList:
        priority: 10
        enabled: true
      mal:
        priority: 20
        enabled: true
```

## Metadata aggregation

By default, all metadata will be fetched from the first positive match in configured providers by order of priority. If
you want to enable metadata aggregation from multiple sources you need to set `aggregateMetadata` to true in the config.

If enabled, initial metadata will be taken from the first positive match in configured providers. Additional search
request will be made to all the other configured providers and metadata will be aggregated from the results. Metadata
fields will only be set from another provider if previous provider did not have any data for that particular field. For
example provider1 did not return thumbnail in that case thumbnail will be taken from provider2

You can configure which fields each provider will have in the config both for series and books. By default, all
available fields will be fetched. Example of default fields configuration

```yml
metadataProviders:
  default:
    mangaUpdates:
      priority: 10
      enabled: true
      authorRoles: [ "WRITER" ]
      artistRoles: [ "PENCILLER","INKER","COLORIST","LETTERER","COVER" ]
      seriesMetadata:
        status: true
        title: true
        titleSort: true
        summary: true
        publisher: true
        readingDirection: true
        ageRating: true
        language: true
        genres: true
        tags: true
        totalBookCount: true
        authors: true
        thumbnail: true
        releaseDate: true
        links: true
        score: true
        books: true
        useOriginalPublisher: true # prefer original publisher and volume information if source has data about multiple providers. If false will use english or other available publisher
      bookMetadata:
        title: true
        summary: true
        number: true
        numberSort: true
        releaseDate: true
        authors: true
        tags: true
        isbn: true
        links: true
        thumbnail: true
```

If you want to disable particular field you just need to set the field value to false

```yml
metadataProviders:
  default:
    mangaUpdates:
      priority: 10
      enabled: true
      seriesMetadata:
        thumbnail: false
```

## Notifications

if any webhook urls are specified then after new book is added a call to webhooks will be triggered. You can change
message format by providing your own template files and specifying directory path in `templatesDirectory/discord` or
`templatesDirectory/apprise`.
For docker deployments templates should be
placed in mounted `/config/<discord or apprise>` directory without specifying `templatesDirectory`

### Discord template file names:

- title.vm
- title_url.vm
- description.vm
- footer.vm
- field_<index>_name<_inline>.vm
- field_<index>_value.vm

### Apprise template file names:

- apprise_title.vm
- apprise_body.vm

Templates are written using Apache Velocity ([link to docs](https://velocity.apache.org/engine/2.3/user-guide.html)).

```velocity
## Example of the default description template
**$series.name**

#if ($series.metadata.summary != "")
    $series.metadata.summary

#end
#if($books.size() == 1)
***new book was added to library $library.name:***
#else
***new books were added to library $library.name:***
#end
#foreach ($book in $books)
**$book.name**
#end
```

### Template variables
```typescript
// Variables available in templates:
interface Webhook {
    library: {
        id: string,
        name: string
    },
    series: {
        id: string,
        name: string,
        bookCount: number,
        metadata: {
            status: string,
            title: string,
            titleSort: string,
            alternativeTitles: { label: string, title: string }[],
            summary: string,
            readingDirection?: string,
            publisher?: string,
            alternativePublishers: string[],
            ageRating?: number,
            language?: string,
            genres: string[],
            tags: string[],
            totalBookCount?: number,
            authors: { name: string, role: string }[],
            releaseYear: number,
            liks: { label: string, url: string }[],
        }
    },
    books: {
        id: string,
        name: string,
        number: int,
        metadata: {
            title: string,
            summary: string,
            number: string,
            releaseDate: string,
            authors: { name: string, role: string }
            tags: string[],
            isbn?: string,
            links: { label: string, url: string }[]
        }
    }[],
    mediaServer: string //can be `KOMGA` or `KAVITA`
}
```

## HTTP Endpoints

Use Komga or Kavita in place of `{media-server}`.

### Providers

Use the following HTTP endpoints to get information about enabled metadata providers:

- `GET /{media-server}/providers`: list of enabled metadata providers. Optional `libraryId` parameter can be used for
  library providers.

### Search

Use the following HTTP endpoint to search for metadata:

- `GET /{media-server}/search?name=...`: search results from enabled metadata providers. Optional `libraryId` parameter
  can be used for library providers.

### Identify

Use the following HTTP endpoint to set series metadata from specified provider:

- `POST /{media-server}/identify`:

```json
{
  "libraryId": "09TDSWK3Q0XRA",
  "seriesId": "07XF6HKAWHHV4",
  "provider": "MANGA_UPDATES",
  "providerSeriesId": "1"
}

```

- `POST /{media-server}/match/library/{libraryId}/series/{seriesId}`: Attempts to match the specified series in the
  specified library.
- `POST /{media-server}/match/library/{libraryId}`: Attempts to match all series in the specified library.
- `POST /{media-server}/reset/library/{libraryId}/series/{seriesId}`: Resets all metadata for the specified series in
  the specified library.
- `POST /{media-server}/reset/library/{libraryId}`: Resets all metadata for all series in the specified library.
