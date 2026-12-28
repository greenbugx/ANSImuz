package com.greenbugx.ansimuz.history

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Read side of the local listening history used by the Home feed.
 *
 * All queries run on [Dispatchers.IO] and use only the Room database, so the
 * personal Home rows never make a network request and work right after the app
 * restarts.
 */
class ListeningHistoryRepository(
    context: Context,
) {
    private val dao = ListeningHistoryDatabase.getInstance(context).listeningHistoryDao()

    suspend fun loadHomeRows(nowEpochMs: Long = System.currentTimeMillis()): HomeHistoryRows =
        withContext(Dispatchers.IO) {
            HomeHistoryRows(
                speedDial =
                    dao.speedDial(
                        sinceEpochMs = nowEpochMs - SPEED_DIAL_WINDOW_MS,
                        limit = SPEED_DIAL_LIMIT,
                    ),
                recentlyPlayed = dao.recentlyPlayed(limit = ROW_LIMIT),
                onRepeat =
                    dao.onRepeat(
                        sinceEpochMs = nowEpochMs - REPEAT_WINDOW_MS,
                        minPlays = REPEAT_MIN_PLAYS,
                        limit = ROW_LIMIT,
                    ),
                forgottenFavourites =
                    dao.forgottenFavourites(
                        beforeEpochMs = nowEpochMs - FORGOTTEN_WINDOW_MS,
                        minPlays = FORGOTTEN_MIN_PLAYS,
                        limit = ROW_LIMIT,
                    ),
            )
        }

    /**
     * Emits fresh [HomeHistoryRows] whenever Room's `play` or `track` tables
     * change so Home history shelves update live as plays are recorded.
     */
    fun observeHomeRows(clock: () -> Long = { System.currentTimeMillis() }): Flow<HomeHistoryRows> =
        dao
            .observeRecentlyPlayed(limit = ROW_LIMIT)
            .map { recentlyPlayed ->
                val nowEpochMs = clock()
                HomeHistoryRows(
                    speedDial =
                        dao.speedDial(
                            sinceEpochMs = nowEpochMs - SPEED_DIAL_WINDOW_MS,
                            limit = SPEED_DIAL_LIMIT,
                        ),
                    recentlyPlayed = recentlyPlayed,
                    onRepeat =
                        dao.onRepeat(
                            sinceEpochMs = nowEpochMs - REPEAT_WINDOW_MS,
                            minPlays = REPEAT_MIN_PLAYS,
                            limit = ROW_LIMIT,
                        ),
                    forgottenFavourites =
                        dao.forgottenFavourites(
                            beforeEpochMs = nowEpochMs - FORGOTTEN_WINDOW_MS,
                            minPlays = FORGOTTEN_MIN_PLAYS,
                            limit = ROW_LIMIT,
                        ),
                )
            }.flowOn(Dispatchers.IO)

    companion object {
        /** A Home history or radio row is hidden below this many items. */
        const val MIN_ROW_ITEMS = 4
        const val MAX_RECENT_ITEMS = 12

        private const val SPEED_DIAL_LIMIT = 9
        private const val ROW_LIMIT = MAX_RECENT_ITEMS
        private const val SPEED_DIAL_WINDOW_MS = 30L * 24L * 60L * 60L * 1000L
        private const val REPEAT_WINDOW_MS = 7L * 24L * 60L * 60L * 1000L
        private const val FORGOTTEN_WINDOW_MS = 21L * 24L * 60L * 60L * 1000L
        private const val REPEAT_MIN_PLAYS = 3
        private const val FORGOTTEN_MIN_PLAYS = 5
    }
}

/** Local history rows for the personalized Home feed, newest query snapshot. */
data class HomeHistoryRows(
    val speedDial: List<TrackPlayRow> = emptyList(),
    val recentlyPlayed: List<TrackPlayRow> = emptyList(),
    val onRepeat: List<TrackPlayRow> = emptyList(),
    val forgottenFavourites: List<TrackPlayRow> = emptyList(),
) {
    val isEmpty: Boolean
        get() =
            speedDial.isEmpty() &&
                recentlyPlayed.isEmpty() &&
                onRepeat.isEmpty() &&
                forgottenFavourites.isEmpty()
}
