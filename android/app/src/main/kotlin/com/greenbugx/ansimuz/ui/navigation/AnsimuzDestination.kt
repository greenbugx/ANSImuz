package com.greenbugx.ansimuz.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable

sealed interface AnsimuzDestination {
    val route: String

    data object Home : AnsimuzDestination {
        override val route: String = "home"
    }

    data object Search : AnsimuzDestination {
        override val route: String = "search"
    }

    data object Settings : AnsimuzDestination {
        override val route: String = "settings"
    }

    data object Queue : AnsimuzDestination {
        override val route: String = "queue"
    }

    data class Artist(val artistId: String) : AnsimuzDestination {
        override val route: String = "artist:$artistId"
    }

    data class Album(val albumId: String) : AnsimuzDestination {
        override val route: String = "album:$albumId"
    }

    data class Playlist(val playlistId: String) : AnsimuzDestination {
        override val route: String = "playlist:$playlistId"
    }

    companion object {
        fun fromRoute(route: String): AnsimuzDestination? = when {
            route == Home.route -> Home
            route == Search.route -> Search
            route == Settings.route -> Settings
            route == Queue.route -> Queue
            route.startsWith("artist:") -> route.removePrefix("artist:").takeIf { it.isNotBlank() }?.let(::Artist)
            route.startsWith("album:") -> route.removePrefix("album:").takeIf { it.isNotBlank() }?.let(::Album)
            route.startsWith("playlist:") -> route.removePrefix("playlist:").takeIf { it.isNotBlank() }?.let(::Playlist)
            else -> null
        }
    }
}

@Stable
class AnsimuzNavigator internal constructor(
    initialBackStack: List<AnsimuzDestination>,
) {
    private val backStack = mutableStateListOf<AnsimuzDestination>().apply {
        addAll(initialBackStack.ifEmpty { listOf(AnsimuzDestination.Home) })
    }

    val currentDestination: AnsimuzDestination
        get() = backStack.last()

    val canNavigateBack: Boolean
        get() = backStack.size > 1

    fun navigate(destination: AnsimuzDestination) {
        if (currentDestination != destination) {
            backStack.add(destination)
        }
    }

    fun selectTopTab(tab: AnsimuzDestination) {
        if (currentDestination == tab) return
        backStack.clear()
        if (tab != AnsimuzDestination.Home) {
            backStack.add(AnsimuzDestination.Home)
        }
        backStack.add(tab)
    }

    fun popBackStack(): Boolean {
        if (!canNavigateBack) {
            return false
        }
        backStack.removeAt(backStack.lastIndex)
        return true
    }

    companion object {
        val Saver: Saver<AnsimuzNavigator, ArrayList<String>> = Saver(
            save = { navigator -> ArrayList(navigator.backStack.map { it.route }) },
            restore = { savedRoutes ->
                val destinations = savedRoutes.mapNotNull(AnsimuzDestination::fromRoute)
                AnsimuzNavigator(destinations.ifEmpty { listOf(AnsimuzDestination.Home) })
            },
        )
    }
}

@Composable
fun rememberAnsimuzNavigator(
    initialDestination: AnsimuzDestination = AnsimuzDestination.Home,
): AnsimuzNavigator = rememberSaveable(saver = AnsimuzNavigator.Saver) {
    AnsimuzNavigator(listOf(initialDestination))
}
