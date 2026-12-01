package engine

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SortSelectionDto(
    val index: Int,
    val ascending: Boolean,
)

@Serializable
sealed interface FilterDto {
    val name: String

    @Serializable
    @SerialName("header")
    data class Header(override val name: String) : FilterDto

    @Serializable
    @SerialName("separator")
    data class Separator(override val name: String) : FilterDto

    @Serializable
    @SerialName("select")
    data class Select(
        override val name: String,
        val values: List<String>,
        val default: Int = 0,
    ) : FilterDto

    @Serializable
    @SerialName("text")
    data class Text(
        override val name: String,
        val default: String = "",
    ) : FilterDto

    @Serializable
    @SerialName("checkbox")
    data class CheckBox(
        override val name: String,
        val default: Boolean = false,
    ) : FilterDto

    @Serializable
    @SerialName("tristate")
    data class TriState(
        override val name: String,
        val default: String = "IGNORE",
    ) : FilterDto

    @Serializable
    @SerialName("sort")
    data class Sort(
        override val name: String,
        val values: List<String>,
        val default: SortSelectionDto? = null,
    ) : FilterDto

    @Serializable
    @SerialName("group")
    data class Group(
        override val name: String,
        val filters: List<FilterDto>,
    ) : FilterDto
}

@Serializable
data class FilterChangeDto(
    val position: Int,
    val selectState: Int? = null,
    val textState: String? = null,
    val checkBoxState: Boolean? = null,
    val triState: String? = null,
    val sortState: SortSelectionDto? = null,
    val groupChange: FilterChangeDto? = null,
)

@Serializable
data class SearchBody(
    val query: String = "",
    val filters: List<FilterChangeDto> = emptyList(),
)

/** Converts an [AnimeFilterList] into the positional DTO shape expected by Projekt Manga. */
fun serializeFilters(source: AnimeCatalogueSource): List<FilterDto> =
    runCatching { source.getFilterList().toDtos() }.getOrDefault(emptyList())

fun AnimeFilterList.toDtos(): List<FilterDto> = list.mapNotNull { it.toDto() }

private fun AnimeFilter<*>.toDto(): FilterDto? =
    when (this) {
        is AnimeFilter.Header -> FilterDto.Header(name)
        is AnimeFilter.Separator -> FilterDto.Separator(name)
        is AnimeFilter.Select<*> ->
            FilterDto.Select(
                name = name,
                values = values.map { it?.toString().orEmpty() },
                default = state.coerceIn(0, (values.size - 1).coerceAtLeast(0)),
            )
        is AnimeFilter.Text -> FilterDto.Text(name = name, default = state)
        is AnimeFilter.CheckBox -> FilterDto.CheckBox(name = name, default = state)
        is AnimeFilter.TriState -> FilterDto.TriState(name = name, default = triStateToWire(state))
        is AnimeFilter.Sort ->
            FilterDto.Sort(
                name = name,
                values = values.toList(),
                default = state?.let { SortSelectionDto(it.index, it.ascending) },
            )
        is AnimeFilter.Group<*> ->
            FilterDto.Group(
                name = name,
                filters = state.mapNotNull { (it as? AnimeFilter<*>)?.toDto() },
            )
    }

/**
 * Builds a fresh [AnimeFilterList] from [source] and applies [changes] safely by position.
 * Out-of-bounds positions or mismatched filter types are ignored rather than crashing the request.
 */
fun applyFilterChanges(
    source: AnimeCatalogueSource,
    changes: List<FilterChangeDto>,
): AnimeFilterList {
    val filterList = runCatching { source.getFilterList() }.getOrElse { return AnimeFilterList() }
    if (changes.isEmpty()) return filterList
    applyChangesTo(filterList.list, changes)
    return filterList
}

internal fun applyChangesTo(
    filters: List<AnimeFilter<*>>,
    changes: List<FilterChangeDto>,
) {
    for (change in changes) {
        val target = filters.getOrNull(change.position) ?: continue
        applyChange(target, change)
    }
}

private fun applyChange(
    filter: AnimeFilter<*>,
    change: FilterChangeDto,
) {
    when (filter) {
        is AnimeFilter.Select<*> -> {
            val next = change.selectState ?: return
            if (next in filter.values.indices) filter.state = next
        }
        is AnimeFilter.Text -> {
            val next = change.textState ?: return
            filter.state = next
        }
        is AnimeFilter.CheckBox -> {
            val next = change.checkBoxState ?: return
            filter.state = next
        }
        is AnimeFilter.TriState -> {
            val next = parseTriState(change.triState) ?: return
            filter.state = next
        }
        is AnimeFilter.Sort -> {
            val next = change.sortState ?: return
            if (next.index in filter.values.indices) {
                filter.state = AnimeFilter.Sort.Selection(next.index, next.ascending)
            }
        }
        is AnimeFilter.Group<*> -> {
            val nested = change.groupChange ?: return
            val children = filter.state.filterIsInstance<AnimeFilter<*>>()
            val target = children.getOrNull(nested.position) ?: return
            applyChange(target, nested)
        }
        is AnimeFilter.Header, is AnimeFilter.Separator -> Unit
    }
}

private fun triStateToWire(state: Int): String =
    when (state) {
        AnimeFilter.TriState.STATE_INCLUDE -> "INCLUDE"
        AnimeFilter.TriState.STATE_EXCLUDE -> "EXCLUDE"
        else -> "IGNORE"
    }

private fun parseTriState(raw: String?): Int? =
    when (raw?.trim()?.uppercase()) {
        "IGNORE", "0" -> AnimeFilter.TriState.STATE_IGNORE
        "INCLUDE", "1" -> AnimeFilter.TriState.STATE_INCLUDE
        "EXCLUDE", "2" -> AnimeFilter.TriState.STATE_EXCLUDE
        else -> null
    }
