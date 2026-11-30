// Ported from aniyomiorg/aniyomi source-api (Apache-2.0), commit 97414446b8a9. See NOTICE.
package eu.kanade.tachiyomi.animesource

/**
 * A factory for creating sources at runtime.
 */
interface AnimeSourceFactory {
    /**
     * Create a new copy of the sources
     * @return The created sources
     */
    fun createSources(): List<AnimeSource>
}
