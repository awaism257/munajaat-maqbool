package org.munajaat.maqbool.audio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.munajaat.maqbool.MainActivity
import org.munajaat.maqbool.R
import org.munajaat.maqbool.data.Content
import org.munajaat.maqbool.data.ContentRepository
import org.munajaat.maqbool.data.Day

/**
 * Plays a day's recitation in the background, with the notification and lock
 * screen controls. A day is one recording, so "previous" and "next" jump
 * between the duas marked in the content file.
 */
@OptIn(UnstableApi::class)
class AudioService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var content: Content? = null
    private var session: MediaSession? = null
    private lateinit var exoPlayer: ExoPlayer
    private var ticker: Job? = null
    private var shownDua: Pair<String, Int>? = null

    override fun onCreate() {
        super.onCreate()
        singleDua.value = null
        exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) startTicker() else ticker?.cancel()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) = showCurrentDua()

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) singleDua.value = null
            }

            override fun onPlayerError(error: PlaybackException) {
                singleDua.value = null
            }
        })
        session = MediaSession.Builder(this, DuaPlayer(exoPlayer))
            .setCallback(SessionCallback())
            .setSessionActivity(openAppIntent(null, 0))
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiping the app away keeps a playing recitation going, and otherwise ends the service. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val ongoing = exoPlayer.playWhenReady &&
            (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING)
        if (!ongoing) {
            exoPlayer.stop()
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        session?.release()
        session = null
        exoPlayer.release()
        singleDua.value = null
        super.onDestroy()
    }

    private fun currentDay(): Day? {
        val id = exoPlayer.currentMediaItem?.mediaId ?: return null
        return content?.days?.find { it.id == id }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                stopAfterSingleDua()
                showCurrentDua()
                delay(TICK_MS)
            }
        }
    }

    private fun stopAfterSingleDua() {
        val n = singleDua.value ?: return
        val end = currentDay()?.items?.find { it.n == n }?.let(DuaTimeline::endMs) ?: return
        val position = exoPlayer.currentPosition
        // The upper limit ignores a position from before a jump that is still on its way.
        if (end > 0 && position >= end - TICK_MS && position < end + 2_000) {
            exoPlayer.pause()
            singleDua.value = null
        }
    }

    /** Keeps the notification's title on the dua being recited. */
    private fun showCurrentDua() {
        val day = currentDay() ?: return
        val dua = DuaTimeline.itemAt(day, exoPlayer.currentPosition) ?: return
        if (shownDua == day.id to dua.n) return
        shownDua = day.id to dua.n
        val item = exoPlayer.currentMediaItem ?: return
        exoPlayer.replaceMediaItem(
            exoPlayer.currentMediaItemIndex,
            item.buildUpon().setMediaMetadata(metadata(day, dua.n)).build()
        )
        session?.setSessionActivity(openAppIntent(day.id, dua.n))
    }

    private fun metadata(day: Day, n: Int): MediaMetadata {
        val title = "${day.title} · Dua $n of ${day.items.size}"
        return MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(RECITER)
            .setAlbumTitle(getString(R.string.app_name))
            .setArtworkUri(Uri.parse("android.resource://$packageName/${R.drawable.media_artwork}"))
            .build()
    }

    private fun openAppIntent(dayId: String?, n: Int): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
        if (dayId != null) intent.putExtra(EXTRA_DAY, dayId).putExtra(EXTRA_DUA, n)
        return PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /** Callers ask for a day by its id; the address and titles are filled in here. */
    private inner class SessionCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val result = SettableFuture.create<MutableList<MediaItem>>()
            scope.launch {
                try {
                    val loaded = content ?: ContentRepository(applicationContext).load().also { content = it }
                    val resolved = mediaItems.map { requested ->
                        val day = loaded.days.first { it.id == requested.mediaId }
                        MediaItem.Builder()
                            .setMediaId(day.id)
                            .setUri("$AUDIO_BASE/${day.id}.mp3")
                            .setMediaMetadata(metadata(day, day.items.first().n))
                            .build()
                    }
                    shownDua = null
                    result.set(resolved.toMutableList())
                } catch (e: Exception) {
                    result.setException(e)
                }
            }
            return result
        }
    }

    /** Makes the previous and next buttons move by dua instead of by recording. */
    private inner class DuaPlayer(player: Player) : ForwardingSimpleBasePlayer(player) {
        override fun getState(): State {
            val state = super.getState()
            return state.buildUpon()
                .setAvailableCommands(
                    state.availableCommands.buildUpon()
                        .addAll(
                            Player.COMMAND_SEEK_TO_NEXT,
                            Player.COMMAND_SEEK_TO_PREVIOUS,
                            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                        )
                        .build()
                )
                .build()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            val now = exoPlayer.currentPosition
            val target = when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                    currentDay()?.let { DuaTimeline.next(it, now) }
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                    currentDay()?.let { DuaTimeline.previous(it, now) }
                else -> {
                    // Dragging the seek bar means "carry on from here".
                    if (seekCommand == Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) singleDua.value = null
                    return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
                }
            } ?: return Futures.immediateVoidFuture()
            if (singleDua.value != null) singleDua.value = target.n
            exoPlayer.seekTo(DuaTimeline.startMs(target))
            return Futures.immediateVoidFuture()
        }
    }

    companion object {
        const val EXTRA_DAY = "org.munajaat.maqbool.extra.DAY"
        const val EXTRA_DUA = "org.munajaat.maqbool.extra.DUA"
        private const val AUDIO_BASE = "https://audio.munajaat.app/islah_slow_v2"
        private const val RECITER = "Islah-ul-Muslmeen (YouTube)"
        private const val TICK_MS = 150L

        /** The dua being played on its own, after which playback stops; null when playing on. */
        val singleDua = MutableStateFlow<Int?>(null)
    }
}
