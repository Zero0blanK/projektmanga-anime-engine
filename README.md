# Projekt Manga Anime Engine

Runs [Aniyomi](https://github.com/aniyomiorg/aniyomi) anime extensions (Android APKs) on a
desktop JVM, for [Projekt Manga](https://github.com/Zero0blanK/Projekt-Manga). Projekt Manga
downloads a release of this engine, starts it, and talks to it over a local JSON API, the
same way it manages its Suwayomi-based manga extension engine.

It builds inside a pinned [Suwayomi-Server](https://github.com/Suwayomi/Suwayomi-Server)
checkout, reusing its Android compatibility layer, network helpers and APK loader, plus
Aniyomi's anime source API, ported in `engine/src/main/kotlin/eu/kanade/tachiyomi/animesource`.

## Releases

Pushing a tag such as `v0.1.0` runs `.github/workflows/release.yml`, which builds
`projektmanga-anime-engine-<version>.jar` and publishes it with a `.sha256` file as a GitHub
release. Projekt Manga pins the release it was tested with and checks the jar against the
SHA-256 GitHub records for the asset.

## Build

Needs JDK 21. The first build downloads Gradle and several hundred MB of libraries.

```powershell
.\setup.ps1        # or ./setup.sh on Linux/macOS
cd upstream
.\gradlew.bat :anime-engine:shadowJar -PengineVersion=0.1.0
```

The jar lands in `engine/build/release/`.

## Run

Projekt Manga starts it for you. To run it by hand:

```powershell
$env:ANIME_ENGINE_TOKEN = "<32+ random characters>"
$env:ANIME_ENGINE_DATA = "<folder for installed extensions>"
java -jar engine/build/release/projektmanga-anime-engine-0.1.0.jar
```

It listens on 127.0.0.1 only (`ANIME_ENGINE_PORT`, or a free port) and prints
`ANIME_ENGINE_LISTENING port=<n> version=<v>` when ready. Every request needs
`Authorization: Bearer <token>`. JSON API:

| Method | Path | Body / query | Answer |
|---|---|---|---|
| GET | `/health` | | `{"ok":true,"version"}` |
| GET | `/extensions` | | installed extensions and their sources |
| POST | `/extensions` | `{"apkUrl","pkg"}` (https only; the APK must be that package) | the installed extension |
| DELETE | `/extensions/{pkg}` | | `{"ok":true}` |
| GET | `/sources/{id}/popular`, `/latest` | `?page=` | `{"animes":[…],"hasNextPage"}` |
| GET | `/sources/{id}/search` | `?q=&page=` | same |
| POST | `/sources/{id}/details` | `{"url","title"}` | one anime |
| POST | `/sources/{id}/episodes` | `{"url","title"}` | episodes |
| POST | `/sources/{id}/videos` | `{"url","name"}` (an episode) | videos with `headers` and `subtitles` |

Errors are `{"error": "..."}`: 400 for a bad request or a refused APK, 404 for an unknown
source, 502 when the extension itself fails.

## Probe one APK

```powershell
.\gradlew.bat :anime-engine:probe --args="<path or URL of an Aniyomi .apk>"
```

Prints `ok`/`FAIL` per step (manifest, dex2jar, class load, popular, episodes, videos). A
`FAIL` line names the missing class or call.

Extensions are third-party code and run with your user's permissions: only install them
from repositories you trust.

## Licence

[MPL-2.0](LICENSE). See [NOTICE](NOTICE) for the code this builds on.
