package engine

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FiltersTest {
    private class TestSelect : AnimeFilter.Select<String>("Status", arrayOf("All", "Ongoing", "Completed"), 1)
    private class TestText : AnimeFilter.Text("Studio", "")
    private class TestCheckBox(name: String, state: Boolean = false) : AnimeFilter.CheckBox(name, state)
    private class TestTriState(name: String, state: Int = STATE_IGNORE) : AnimeFilter.TriState(name, state)
    private class TestSort : AnimeFilter.Sort("Sort", arrayOf("Popular", "Latest"), Selection(0, false))
    private class TestGroup(name: String, children: List<AnimeFilter<*>>) : AnimeFilter.Group<AnimeFilter<*>>(name, children)

    private val wireJson =
        Json {
            encodeDefaults = true
            classDiscriminator = "type"
        }

    @Test
    fun `serializes all Aniyomi filter types matching Projekt Manga wire contract`() {
        val list =
            AnimeFilterList(
                AnimeFilter.Header("General"),
                AnimeFilter.Separator(),
                TestSelect(),
                TestText(),
                TestCheckBox("Dubbed", false),
                TestTriState("Action", AnimeFilter.TriState.STATE_INCLUDE),
                TestSort(),
                TestGroup("Genres", listOf(TestTriState("Sci-Fi"), TestCheckBox("HD", true))),
            )

        val dtos = list.toDtos()
        assertEquals(8, dtos.size)
        assertEquals(FilterDto.Header("General"), dtos[0])
        assertEquals(FilterDto.Separator(""), dtos[1])
        assertEquals(FilterDto.Select("Status", listOf("All", "Ongoing", "Completed"), 1), dtos[2])
        assertEquals(FilterDto.Text("Studio", ""), dtos[3])
        assertEquals(FilterDto.CheckBox("Dubbed", false), dtos[4])
        assertEquals(FilterDto.TriState("Action", "INCLUDE"), dtos[5])
        assertEquals(FilterDto.Sort("Sort", listOf("Popular", "Latest"), SortSelectionDto(0, false)), dtos[6])

        val encoded = wireJson.encodeToString(ListSerializer(FilterDto.serializer()), dtos)
        assertTrue(encoded.contains("\"type\":\"select\""))
        assertTrue(encoded.contains("\"type\":\"tristate\""))
        assertTrue(encoded.contains("\"type\":\"group\""))
    }

    @Test
    fun `applies flat and nested group filter changes with bounds protection`() {
        val select = TestSelect()
        val text = TestText()
        val checkbox = TestCheckBox("Dubbed")
        val tri = TestTriState("Action")
        val sort = TestSort()
        val childTri = TestTriState("Sci-Fi")
        val childBox = TestCheckBox("HD", false)
        val group = TestGroup("Genres", listOf(childTri, childBox))
        val filters = listOf<AnimeFilter<*>>(select, text, checkbox, tri, sort, group)

        applyChangesTo(
            filters,
            listOf(
                FilterChangeDto(position = 0, selectState = 2),
                FilterChangeDto(position = 0, selectState = 99), // out of bounds -> ignored
                FilterChangeDto(position = 1, textState = "Bones"),
                FilterChangeDto(position = 2, checkBoxState = true),
                FilterChangeDto(position = 3, triState = "EXCLUDE"),
                FilterChangeDto(position = 4, sortState = SortSelectionDto(1, true)),
                FilterChangeDto(position = 5, groupChange = FilterChangeDto(position = 0, triState = "INCLUDE")),
                FilterChangeDto(position = 5, groupChange = FilterChangeDto(position = 1, checkBoxState = true)),
                FilterChangeDto(position = 99, textState = "ignored"),
            ),
        )

        assertEquals(2, select.state)
        assertEquals("Bones", text.state)
        assertTrue(checkbox.state)
        assertTrue(tri.isExcluded())
        assertEquals(AnimeFilter.Sort.Selection(1, true), sort.state)
        assertTrue(childTri.isIncluded())
        assertTrue(childBox.state)
        assertFalse(childTri.isExcluded())
    }
}
