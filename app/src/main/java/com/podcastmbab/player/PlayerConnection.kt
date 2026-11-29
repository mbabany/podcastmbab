package com.podcastmbab.player

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
    val connected: Boolean = false,
    val episodeId: Long? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    val speed: Float = 1f,
    val queue: List<Long> = emptyList(),
)

/** Côté UI : un MediaController connecté au [PlaybackService]. */
class PlayerConnection(private val context: Context) {
    private val scope = MainScope()
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
        future = f
        f.addListener({
            val c = runCatching { f.get() }.getOrNull() ?: run { future = null; return@addListener }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
            })
            pending.forEach { it(c) }
            pending.clear()
            refresh()
        }, MoreExecutors.directExecutor())

        scope.launch {
            while (isActive) {
                delay(500)
                if (controller?.isPlaying == true) refresh()
            }
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: 0
        _state.value = PlayerUiState(
            connected = true,
            episodeId = c.currentMediaItem?.mediaId?.toLongOrNull(),
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition,
            durationMs = dur,
            bufferedMs = c.bufferedPosition,
            speed = c.playbackParameters.speed,
            queue = (0 until c.mediaItemCount).mapNotNull { c.getMediaItemAt(it).mediaId.toLongOrNull() },
        )
    }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) action(c) else { pending += action; connect() }
    }

    private fun item(episodeId: Long) = MediaItem.Builder().setMediaId(episodeId.toString()).build()

    /**
     * Lance un épisode. [startMs] non nul = départ explicite (timestamp / chapitre, spec 06 AC4) ;
     * sinon le service applique reprise ou saut d'intro.
     */
    fun play(episodeId: Long, startMs: Long? = null) = withController { c ->
        if (c.currentMediaItem?.mediaId == episodeId.toString() &&
            c.playbackState != Player.STATE_IDLE && c.playbackState != Player.STATE_ENDED
        ) {
            if (startMs != null) c.seekTo(startMs)
            c.play()
            return@withController
        }
        if (startMs != null) c.setMediaItem(item(episodeId), startMs) else c.setMediaItem(item(episodeId))
        c.prepare()
        c.play()
    }

    fun playNext(episodeId: Long) = withController { c ->
        if (c.mediaItemCount == 0) { play(episodeId); return@withController }
        c.addMediaItem(c.currentMediaItemIndex + 1, item(episodeId))
    }

    fun addToQueue(episodeId: Long) = withController { c ->
        if (c.mediaItemCount == 0) { play(episodeId); return@withController }
        c.addMediaItem(item(episodeId))
    }

    fun togglePlayPause() = withController { if (it.isPlaying) it.pause() else it.play() }
    fun seekTo(ms: Long) = withController { it.seekTo(ms); refresh() }
    fun seekForward() = withController { it.seekForward(); refresh() }
    fun seekBack() = withController { it.seekBack(); refresh() }
    fun stop() = withController { it.stop(); it.clearMediaItems() }
}
