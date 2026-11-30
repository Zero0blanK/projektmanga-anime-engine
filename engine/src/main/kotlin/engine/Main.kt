package engine

import java.nio.file.Path
import kotlin.io.path.div

/**
 * The anime engine: runs installed Aniyomi extensions for the app and answers on the
 * loopback interface. Configured by the app through the environment:
 *   ANIME_ENGINE_DATA   folder for converted extensions and their preferences
 *   ANIME_ENGINE_TOKEN  bearer token every request must carry (required, 32+ characters)
 *   ANIME_ENGINE_PORT   port to listen on; 0 or absent picks a free one
 * Prints `ANIME_ENGINE_LISTENING port=<n> version=<v>` once ready, for the app to read.
 */
fun main() {
    val token =
        System.getenv("ANIME_ENGINE_TOKEN")?.takeIf { it.length >= 32 }
            ?: error("ANIME_ENGINE_TOKEN must be set to at least 32 characters")
    val data = Path.of(System.getenv("ANIME_ENGINE_DATA") ?: "anime-engine-data").toAbsolutePath()
    bootstrapSuwayomi(data)
    val extensions = Extensions(data / "extensions").also { it.loadAll() }
    val server = Api(extensions, token).start(System.getenv("ANIME_ENGINE_PORT")?.toIntOrNull() ?: 0)
    println("ANIME_ENGINE_LISTENING port=${server.address.port} version=$ENGINE_VERSION")
}
