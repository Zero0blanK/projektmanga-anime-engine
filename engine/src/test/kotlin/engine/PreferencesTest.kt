package engine

import androidx.preference.ListPreference
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.PreferenceScreen
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import rx.Observable
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PreferencesTest {
    companion object {
        // Koin and Suwayomi's config can start only once per JVM.
        private val booted by lazy { bootstrapSuwayomi(Files.createTempDirectory("anime-engine-prefs-")) }
    }

    private open class PlainSource(
        override val id: Long,
    ) : AnimeCatalogueSource {
        override val name = "Plain"
        override val lang = "en"
        override val supportsLatest = false

        override fun getFilterList() = AnimeFilterList()

        @Deprecated("Deprecated in interface")
        override fun fetchPopularAnime(page: Int): Observable<AnimesPage> = throw UnsupportedOperationException()

        @Deprecated("Deprecated in interface")
        override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): Observable<AnimesPage> =
            throw UnsupportedOperationException()

        @Deprecated("Deprecated in interface")
        override fun fetchLatestUpdates(page: Int): Observable<AnimesPage> = throw UnsupportedOperationException()
    }

    private class SettingsSource(id: Long) : PlainSource(id), ConfigurableAnimeSource {
        override fun setupPreferenceScreen(screen: PreferenceScreen) {
            screen.addPreference(
                SwitchPreferenceCompat(screen.context).apply {
                    key = "hd"
                    title = "HD"
                    setDefaultValue(false)
                },
            )
            screen.addPreference(
                ListPreference(screen.context).apply {
                    key = "quality"
                    title = "Quality"
                    entries = arrayOf("1080p", "720p")
                    entryValues = arrayOf("1080", "720")
                    setDefaultValue("1080")
                },
            )
        }
    }

    @Test
    fun `lists, saves and validates source preferences`() {
        booted
        val source = SettingsSource(id = 777_001L)

        val listed = listSourcePreferences(source)
        assertEquals(listOf("switch", "list"), listed.map { it.type })
        assertEquals(listOf("1080", "720"), listed[1].entryValues)

        assertTrue(updateSourcePreference(source, PreferenceUpdateBody(key = "hd", value = JsonPrimitive(true))))
        assertTrue(updateSourcePreference(source, PreferenceUpdateBody(position = 1, value = JsonPrimitive("720"))))
        val saved = listSourcePreferences(source)
        assertEquals(JsonPrimitive(true), saved[0].value)
        assertEquals(JsonPrimitive("720"), saved[1].value)

        assertFailsWith<IllegalArgumentException> {
            updateSourcePreference(source, PreferenceUpdateBody(key = "quality", value = JsonPrimitive("4k")))
        }
        assertFailsWith<IllegalArgumentException> {
            updateSourcePreference(source, PreferenceUpdateBody(key = "hd", value = buildJsonArray { add(JsonPrimitive("x")) }))
        }
        assertFailsWith<IllegalArgumentException> {
            updateSourcePreference(source, PreferenceUpdateBody(key = "missing", value = JsonPrimitive("x")))
        }
        assertFailsWith<IllegalArgumentException> {
            updateSourcePreference(source, PreferenceUpdateBody(position = 9, value = JsonPrimitive("x")))
        }
    }

    @Test
    fun `sources without settings list nothing and refuse updates`() {
        val plain = PlainSource(id = 777_002L)
        assertEquals(emptyList(), listSourcePreferences(plain))
        assertFailsWith<IllegalArgumentException> {
            updateSourcePreference(plain, PreferenceUpdateBody(key = "hd", value = JsonPrimitive(true)))
        }
    }
}
