# Projekt Manga Anime Engine

Runs [Aniyomi](https://github.com/aniyomiorg/aniyomi) anime extensions (Android APKs) on a
desktop JVM, for [Projekt Manga](https://github.com/Zero0blanK/Projekt-Manga). Projekt Manga
downloads a release of this engine, starts it, and talks to it over a local JSON API, the
same way it manages its Suwayomi-based manga extension engine.

It builds inside a pinned [Suwayomi-Server](https://github.com/Suwayomi/Suwayomi-Server)
checkout, reusing its Android compatibility layer, network helpers and APK loader, plus
Aniyomi's anime source API, ported in `engine/src/main/kotlin/eu/kanade/tachiyomi/animesource`.

## Releases

Pushing a tag such as `v0.3.0` runs `.github/workflows/release.yml`, which builds two split jars
and publishes them with `.sha256` files as a GitHub release:

- `projektmanga-anime-engine-<version>.jar` — thin engine jar (~300 KB) containing only this
  repository's engine and source-API code.
- `projektmanga-anime-engine-libs.jar` — deterministic runtime libraries jar containing Suwayomi's
  compatibility layer and dependencies. Because its zip order and timestamps are normalized, its
  SHA-256 stays identical across engine-only updates, so Projekt Manga skips re-downloading it.

Projekt Manga verifies every downloaded asset against the SHA-256 digest recorded by GitHub.

## Build & Test

Needs JDK 21. The first build downloads Gradle and several hundred MB of libraries.

```powershell
.\setup.ps1        # or ./setup.sh on Linux/macOS
cd upstream
.\gradlew.bat :anime-engine:test :anime-engine:releaseAssets -PengineVersion=0.3.0
```

Both jars land in `engine/build/release/`. (To build a single self-contained fat jar locally, run
`:anime-engine:shadowJar`; it lands in `engine/build/fat/`.)

## Run

Projekt Manga starts it for you. To run the split jars by hand:

```powershell
$env:ANIME_ENGINE_TOKEN = "<32+ random characters>"
$env:ANIME_ENGINE_DATA = "<folder for installed extensions>"
java -cp "engine/build/release/projektmanga-anime-engine-0.3.0.jar;engine/build/release/projektmanga-anime-engine-libs.jar" engine.MainKt
```

Optional environment variables:

- `ANIME_ENGINE_PORT` — loopback port to bind (`0` or absent picks a free port)
- `ANIME_ENGINE_MAX_HOSTERS` — max hosters queried per episode (`1..24`, default `10`)
- `ANIME_ENGINE_REQUEST_TIMEOUT_MS` — per-request timeout in ms (default `45000`)
- `ANIME_ENGINE_VIDEOS_TIMEOUT_MS` — video resolution timeout in ms (default `90000`)
- `ANIME_ENGINE_CACHE_TTL_MS` — how long popular/latest pages and details are reused (`0..3600000`,
  default `300000`; `0` turns the cache off). Add `?fresh=1` to any of those requests to skip it.

It listens on 127.0.0.1 only and prints `ANIME_ENGINE_LISTENING port=<n> version=<v>` when
ready. Every request needs `Authorization: Bearer <token>`. JSON API:

| Method | Path | Body / query | Answer |
|---|---|---|---|
| GET | `/health` | | `{"ok":true,"version","uptimeMs","extensions","sources","failedExtensions","capabilities"}` |
| GET | `/extensions` | | installed extensions and their sources |
| POST | `/extensions` | `{"apkUrl","pkg"}` (https only, SSRF-checked; atomic upgrade with rollback) | the installed extension |
| DELETE | `/extensions/{pkg}` | | `{"ok":true}` |
| GET | `/extensions/{pkg}/icon` | | extracted APK launcher icon (`image/png`, `image/webp`, or `image/jpeg`) |
| GET | `/sources/{id}/popular`, `/latest` | `?page=`, `?fresh=1` | `{"animes":[…],"hasNextPage"}` |
| GET | `/sources/{id}/filters` | | Aniyomi `AnimeFilterList` serialized by position |
| GET | `/sources/{id}/search` | `?q=&page=` | `{"animes":[…],"hasNextPage"}` |
| POST | `/sources/{id}/search` | `?page=`, `{"query","filters":[…]}` | filtered search page |
| GET | `/sources/{id}/preferences` | | source `PreferenceScreen` entries (for `ConfigurableAnimeSource`) |
| POST | `/sources/{id}/preferences` | `{"position"\|"key","value"}` | updated preference entries (reloads source automatically) |
| POST | `/sources/{id}/details` | `?fresh=1`, `{"url","title","thumbnailUrl?"}` | anime metadata (with lib 17 `getAnimeEpisodeUpdate` fallback) |
| POST | `/sources/{id}/episodes` | `{"url","title"}` | episodes (`filler`, `summary`, `previewUrl`, `scanlator`, …) |
| POST | `/sources/{id}/seasons` | `{"url","title"}` | seasons (for `FetchType.Seasons` sources) |
| POST | `/sources/{id}/related` | `{"url","title"}` | related anime groups (for `supportsRelatedAnime` sources) |
| POST | `/sources/{id}/resolve-url` | `{"url"}` | resolved anime or episode (for `ResolvableAnimeSource`) |
| POST | `/sources/{id}/videos` | `?first=1` (answer once one hoster has a playable video), `{"url","name"}` (an episode) | concurrently resolved videos with `headers`, `subtitles`, `audioTracks`, `preferred`, `resolution`, `bitrate`, `timestamps`, `hoster` |

Errors are `{"error": "..."}`: 400 for a bad request or a refused APK, 401 for missing/invalid
bearer auth, 404 for an unknown source or missing icon, 413 for an oversized body, 502 when the
extension itself fails, and 504 when an upstream source times out.

## Probe one APK

```powershell
.\gradlew.bat :anime-engine:probe --args="<path or URL of an Aniyomi .apk>"
```

Prints `ok`/`FAIL` with elapsed time per step (manifest, dex2jar, class load, filters,
preferences, popular, episodes, videos with audio/subtitle/timestamp counts). A `FAIL` line
names the missing class or call.

Extensions are third-party code and run with your user's permissions: only install them
from repositories you trust.

## Licence

[MPL-2.0](LICENSE). See [NOTICE](NOTICE) for the code this builds on.
