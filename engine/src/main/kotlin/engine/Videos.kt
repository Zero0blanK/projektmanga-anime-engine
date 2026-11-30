package engine

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource

/** How many servers ("hosters") of one episode are asked for their videos. */
private const val MAX_HOSTERS = 8

/**
 * An episode's playable videos the way Aniyomi asks for them. Extensions on lib 16 list
 * servers first and then each server's videos, some still needing [AnimeHttpSource.resolveVideo];
 * asking such an extension for getVideoList(episode) falls through to a bad default request.
 * Older extensions answer getVideoList(episode) directly. A server that fails costs only
 * its own videos.
 */
suspend fun videosOf(source: AnimeSource, episode: SEpisode): List<Video> {
    val hosters =
        try {
            source.getHosterList(episode)
        } catch (notUsed: IllegalStateException) {
            return source.getVideoList(episode)
        }
    return hosters.take(MAX_HOSTERS).flatMap { hoster ->
        val listed = runCatching { hoster.videoList ?: source.getVideoList(hoster) }.getOrDefault(emptyList())
        listed.mapNotNull { video ->
            if (video.initialized || source !is AnimeHttpSource) video else runCatching { source.resolveVideo(video) }.getOrNull()
        }
    }
}
