package com.greenbugx.ansimuz.playback

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import com.greenbugx.ansimuz.history.LikedSongEntity
import com.greenbugx.ansimuz.history.ListeningHistoryDao
import com.greenbugx.ansimuz.music.recommendation.NegativeSignalReason
import com.greenbugx.ansimuz.music.recommendation.QueueRecommendationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Coordinates Media3 notification / lock-screen custom buttons (Shuffle on left,
 * Like heart on right) and keeps Room `liked_song` + `ansimuz_ui_prefs`
 * synchronized in both directions between the notification and the app UI.
 */
@OptIn(UnstableApi::class)
internal class NotificationControlsCoordinator(
    private val appContext: Context,
    private val mainHandler: Handler,
    private val likedHistoryDao: ListeningHistoryDao?,
    private val onButtonsInvalidated: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var released = false
    private var likedTrackKeys: Set<String> = emptySet()
    private var lastPublishedSignature: String? = null

    fun start() {
        val dao = likedHistoryDao ?: return
        scope.launch {
            // Seed initial liked keys from SharedPreferences off the main thread
            // so even the brief window before Room emits matches persisted likes.
            val initialPrefsKeys =
                runCatching {
                    appContext
                        .getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                        .getStringSet(LIKED_TRACK_KEYS_PREF, null)
                        ?.toSet()
                        .orEmpty()
                }.getOrDefault(emptySet())
            if (initialPrefsKeys.isNotEmpty()) {
                mainHandler.post {
                    if (!released && likedTrackKeys.isEmpty()) {
                        likedTrackKeys = initialPrefsKeys
                        onButtonsInvalidated()
                    }
                }
            }

            dao
                .observeLikedSongs()
                .map { rows -> rows.mapTo(HashSet(rows.size)) { it.trackKey } }
                .distinctUntilChanged()
                .collect { keys ->
                    mainHandler.post {
                        if (!released) {
                            likedTrackKeys = keys
                            onButtonsInvalidated()
                        }
                    }
                }
        }
    }

    fun isEntryLiked(entry: QueueEntry?): Boolean {
        val key = entryLikeKey(entry)
        return key.isNotEmpty() && key in likedTrackKeys
    }

    fun buildButtons(
        shuffleEnabled: Boolean,
        currentEntry: QueueEntry?,
    ): List<CommandButton> {
        val isLiked = isEntryLiked(currentEntry)
        return buildNotificationCommandButtons(
            shuffleEnabled = shuffleEnabled,
            hasCurrentTrack = currentEntry != null,
            isCurrentTrackLiked = isLiked,
        )
    }

    fun refreshSessionButtons(
        session: MediaSession,
        shuffleEnabled: Boolean,
        currentEntry: QueueEntry?,
        force: Boolean = false,
    ) {
        if (released) return
        val isLiked = isEntryLiked(currentEntry)
        val hasTrack = currentEntry != null
        val signature = buttonSignature(shuffleEnabled, hasTrack, isLiked)
        if (!force && signature == lastPublishedSignature) return
        lastPublishedSignature = signature
        val buttons =
            buildNotificationCommandButtons(
                shuffleEnabled = shuffleEnabled,
                hasCurrentTrack = hasTrack,
                isCurrentTrackLiked = isLiked,
            )
        session.setMediaButtonPreferences(buttons)
        session.mediaNotificationControllerInfo?.let { controllerInfo ->
            session.setMediaButtonPreferences(controllerInfo, buttons)
        }
    }

    fun toggleCurrentTrackLike(
        entry: QueueEntry?,
        recommendationProvider: QueueRecommendationProvider?,
    ): Boolean {
        entry ?: return false
        val title = entry.title?.takeIf { it.isNotBlank() } ?: DEFAULT_TRACK_TITLE
        val key = PlaybackSessionContract.trackLikeKey(entry.mediaId, entry.sourceUrl, title)
        if (key.isEmpty()) return false

        val likedNow = key !in likedTrackKeys
        likedTrackKeys = if (likedNow) likedTrackKeys + key else likedTrackKeys - key
        onButtonsInvalidated()

        if (likedNow) {
            recommendationProvider?.clearNegativeSignal(entry.mediaId, title, entry.artist)
        } else {
            recommendationProvider?.recordNegativeSignal(
                videoId = entry.mediaId,
                title = title,
                artist = entry.artist,
                reason = NegativeSignalReason.DISLIKED_OR_REMOVED,
            )
        }

        val dao = likedHistoryDao
        scope.launch {
            if (dao != null) {
                if (likedNow) {
                    dao.upsertLikedSong(
                        LikedSongEntity(
                            trackKey = key,
                            videoId = entry.mediaId,
                            title = title,
                            artist = entry.artist.orEmpty(),
                            album = entry.album,
                            artworkUrl = entry.artworkUri,
                            sourceUrl = entry.sourceUrl,
                            durationMs = entry.durationMs,
                            likedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                } else {
                    dao.deleteLikedSong(key)
                }
            }
            // Preload SharedPreferences off the main thread, then apply the key delta
            // on mainHandler so reads/writes serialize with AnsimuzAppViewModel.
            val prefs =
                runCatching {
                    appContext.getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                }.getOrNull() ?: return@launch
            mainHandler.post {
                if (released) return@post
                val currentPrefsKeys = prefs.getStringSet(LIKED_TRACK_KEYS_PREF, null)?.toSet().orEmpty()
                val updatedPrefsKeys = if (likedNow) currentPrefsKeys + key else currentPrefsKeys - key
                if (updatedPrefsKeys != currentPrefsKeys) {
                    prefs.edit().putStringSet(LIKED_TRACK_KEYS_PREF, updatedPrefsKeys).apply()
                }
            }
        }
        return true
    }

    fun release() {
        released = true
        lastPublishedSignature = null
        scope.cancel()
    }

    private fun entryLikeKey(entry: QueueEntry?): String {
        entry ?: return ""
        val title = entry.title?.takeIf { it.isNotBlank() } ?: DEFAULT_TRACK_TITLE
        return PlaybackSessionContract.trackLikeKey(entry.mediaId, entry.sourceUrl, title)
    }

    companion object {
        private const val UI_PREFS_NAME = "ansimuz_ui_prefs"
        private const val LIKED_TRACK_KEYS_PREF = "liked_track_keys"
        private const val DEFAULT_TRACK_TITLE = "Track"

        internal fun buttonSignature(
            shuffleEnabled: Boolean,
            hasCurrentTrack: Boolean,
            isCurrentTrackLiked: Boolean,
        ): String =
            PlaybackTrackIdentity.notificationButtonSignature(
                shuffleEnabled = shuffleEnabled,
                hasCurrentTrack = hasCurrentTrack,
                isCurrentTrackLiked = isCurrentTrackLiked,
            )

        internal fun buildNotificationCommandButtons(
            shuffleEnabled: Boolean,
            hasCurrentTrack: Boolean,
            isCurrentTrackLiked: Boolean,
        ): List<CommandButton> {
            val shuffleButton =
                CommandButton
                    .Builder(
                        if (shuffleEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
                    ).setDisplayName(
                        if (shuffleEnabled) "Shuffle on" else "Shuffle off",
                    ).setSessionCommand(PlaybackSessionContract.COMMAND_NOTIFICATION_TOGGLE_SHUFFLE)
                    .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
                    .build()
            val likeButton =
                CommandButton
                    .Builder(
                        if (isCurrentTrackLiked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
                    ).setDisplayName(
                        if (isCurrentTrackLiked) "Unlike" else "Like",
                    ).setEnabled(hasCurrentTrack)
                    .setSessionCommand(PlaybackSessionContract.COMMAND_NOTIFICATION_TOGGLE_LIKE)
                    .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
                    .build()
            return listOf(shuffleButton, likeButton)
        }
    }
}
