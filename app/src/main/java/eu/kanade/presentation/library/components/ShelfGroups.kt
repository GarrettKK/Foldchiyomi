package eu.kanade.presentation.library.components

internal data class ShelfTitle(
    val source: Long,
    val language: String,
    val title: String,
    val magazine: Boolean = false,
)

private val volumeSuffix = Regex("""^(.+?)\s+(?:vol(?:ume)?\.?)\s*(\d{1,4})$""", RegexOption.IGNORE_CASE)

private data class SeriesKey(val source: Long, val language: String, val name: String)

// Only group explicit volume suffixes in the already filtered library. Bare numbers
// can belong to a title. Duplicate volume numbers may indicate different editions.
internal fun shelfGroups(titles: List<ShelfTitle>): List<List<Int>> {
    val numbers = mutableMapOf<Int, Int>()
    val candidates = mutableMapOf<SeriesKey, MutableList<Int>>()
    titles.forEachIndexed { index, title ->
        if (title.magazine) return@forEachIndexed
        val match = volumeSuffix.matchEntire(title.title.trim()) ?: return@forEachIndexed
        val key = SeriesKey(title.source, title.language, match.groupValues[1].trim().lowercase())
        numbers[index] = match.groupValues[2].toInt()
        candidates.getOrPut(key) { mutableListOf() }.add(index)
    }
    val byIndex = mutableMapOf<Int, List<Int>>()
    for (group in candidates.values) {
        if (group.size < 2 || group.distinctBy { numbers[it] }.size != group.size) continue
        val sorted = group.sortedBy { numbers.getValue(it) }
        for (index in group) byIndex[index] = sorted
    }
    val seen = mutableSetOf<Int>()
    return buildList {
        for (index in titles.indices) {
            val group = byIndex[index] ?: listOf(index)
            if (seen.add(group.first())) add(group)
        }
    }
}
