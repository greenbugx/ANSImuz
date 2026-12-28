package com.greenbugx.ansimuz.home

/** Home section title owned by the Monochrome album recommendation row. */
internal const val RECOMMENDED_ALBUMS_TITLE = "Recommended albums"

/**
 * Places the `Recommended albums` section immediately before the last Home
 * section while keeping every other section in its existing order. A feed
 * where the section is already last (or the only section) is left untouched.
 */
internal fun <T> orderRecommendedAlbumsBeforeLast(
    sections: List<T>,
    titleOf: (T) -> String,
): List<T> {
    if (sections.size < 2) return sections
    val index =
        sections.indexOfFirst {
            titleOf(it).trim().equals(RECOMMENDED_ALBUMS_TITLE, ignoreCase = true)
        }
    if (index < 0 || index == sections.lastIndex) return sections
    val without = sections.filterIndexed { i, _ -> i != index }
    val target = without.lastIndex
    if (index == target) return sections
    return without.toMutableList().also { it.add(target, sections[index]) }
}
