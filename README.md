# Anime engine

Runs Aniyomi anime extensions (Android APKs) on the JVM for the app, as described in
[the anime engine plan](../../docs/anime-engine-plan.md). It builds inside a pinned
Suwayomi-Server checkout, reusing its Android compatibility layer, network helpers and APK
loader, plus Aniyomi's anime source API ported in `engine/src/main/kotlin/eu/kanade/tachiyomi/animesource`.

## Set up

Needs JDK 21. The first build downloads Gradle and several hundred MB of libraries.

```powershell
.\apps\anime-engine\setup.ps1
cd apps\anime-engine\upstream
```

## Run the engine

```powershell
$env:ANIME_ENGINE_TOKEN = "<32+ random characters>"
$env:ANIME_ENGINE_DATA = "<folder for installed extensions>"
.\gradlew.bat :anime-engine:run
```

It listens on 127.0.0.1 only (`ANIME_ENGINE_PORT`, or a free port) and prints
`ANIME_ENGINE_LISTENING port=<n>` when ready. Every request needs
`Authorization: Bearer <token>`. JSON API:

| Method | Path | Body / query | Answer |
|---|---|---|---|
| GET | `/health` | | `{"ok":true}` |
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

Prints `ok`/`FAIL` for each step: manifest, dex2jar, class load, popular anime, episodes,
videos. A `FAIL` line names the missing class or call.

Extensions are third-party code and run with your user's permissions: only install them
from a repository you trust.

Licences: see [NOTICE](NOTICE).
