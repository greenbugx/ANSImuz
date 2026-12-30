package com.greenbugx.ansimuz.home

/** Home section title owned by the Monochrome EP recommendation row. */
internal const val RECOMMENDED_EPS_TITLE = "Recommended EP's"

/** Home section title owned by the Monochrome album recommendation row. */
internal const val RECOMMENDED_ALBUMS_TITLE = "Recommended albums"

internal fun isRecommendedEpsTitle(title: String): Boolean {
    val clean = title.trim()
    return clean.equals(RECOMMENDED_EPS_TITLE, ignoreCase = true) ||
        clean.equals("Recommended EPs", ignoreCase = true)
}

/**
 * Places `Recommended EP's` immediately above `Recommended albums` and locates
 * them immediately before the last remaining Home section while keeping every
 * other section in its existing order. When `Recommended EP's` is absent, legacy
 * `Recommended albums`-only placement is preserved.
 */
internal fun <T> orderRecommendedAlbumsBeforeLast(
    sections: List<T>,
    titleOf: (T) -> String,
): List<T> {
    if (sections.size < 2) return sections
    val epIndex = sections.indexOfFirst { isRecommendedEpsTitle(titleOf(it)) }
    val albumIndex =
        sections.indexOfFirst {
            titleOf(it).trim().equals(RECOMMENDED_ALBUMS_TITLE, ignoreCase = true)
        }
    return if (epIndex < 0) {
        orderLegacyAlbumsOnly(sections, albumIndex)
    } else {
        orderEpsAndAlbums(sections, epIndex, albumIndex)
    }
}

private fun <T> orderLegacyAlbumsOnly(
    sections: List<T>,
    albumIndex: Int,
): List<T> {
    if (albumIndex < 0 || albumIndex == sections.lastIndex) return sections
    val without = sections.filterIndexed { i, _ -> i != albumIndex }
    val target = without.lastIndex
    return if (albumIndex == target) {
        sections
    } else {
        without.toMutableList().also { it.add(target, sections[albumIndex]) }
    }
}

private fun <T> orderEpsAndAlbums(
    sections: List<T>,
    epIndex: Int,
    albumIndex: Int,
): List<T> {
    val recommended =
        listOfNotNull(
            sections[epIndex],
            albumIndex.takeIf { it >= 0 }?.let { sections[it] },
        )
    val others = sections.filterIndexed { i, _ -> i != epIndex && i != albumIndex }
    if (others.isEmpty()) return recommended
    val lastRecIdx = maxOf(epIndex, albumIndex)
    return if (others.size == 1 && lastRecIdx == sections.lastIndex) {
        others + recommended
    } else {
        others.toMutableList().also { it.addAll(others.lastIndex, recommended) }
    }
}
