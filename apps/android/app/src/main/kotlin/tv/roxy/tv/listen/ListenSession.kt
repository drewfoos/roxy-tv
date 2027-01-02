package tv.roxy.tv.listen

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * What the system's controls see of the listening player: one thing, as long as the whole of
 * it, with ten seconds back and thirty on where music has the song before and the one after.
 * A headset's and a car's "next" and "previous" are the same two: nobody wants to be thrown
 * out of an episode by a press on the wheel.
 *
 * Every press goes to [ListenPlayer], which has the rules (a little back after a pause, the
 * server asked where another device went); nothing is played from here.
 */
@OptIn(UnstableApi::class)
class ListenSessionPlayer(private val player: ListenPlayer, looper: Looper, private val cover: (String) -> Uri?) : SimpleBasePlayer(looper) {

    /** The listening player's state is another: whoever follows the session is told. */
    fun changed() = invalidateState()

    override fun getState(): State {
        val now = player.state.value
        val item = now.item
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_RELEASE,
        ).build()
        val b = State.Builder().setAvailableCommands(commands)
            .setSeekBackIncrementMs(ListenPlayer.BACK_MS).setSeekForwardIncrementMs(ListenPlayer.AHEAD_MS)
            .setPlaybackParameters(PlaybackParameters(now.speed))
        if (item == null) return b.setPlaybackState(Player.STATE_IDLE).setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
        val length = player.lengthMs
        val said = MediaMetadata.Builder().setTitle(item.title).setArtist(byOf(item)).setAlbumTitle(item.series.orEmpty().takeIf { item.isBook && it.isNotEmpty() })
            .setArtworkUri(item.image?.let(cover)).setMediaType(if (item.isBook) MediaMetadata.MEDIA_TYPE_AUDIO_BOOK else MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
            .setIsPlayable(true).setIsBrowsable(false).setDurationMs(length.takeIf { it > 0 }).build()
        return b
            .setPlaylist(
                listOf(
                    MediaItemData.Builder(item.id).setMediaItem(MediaItem.Builder().setMediaId(item.id).setMediaMetadata(said).build()).setMediaMetadata(said)
                        .setDurationUs(if (length > 0) length * 1000 else C.TIME_UNSET).setIsSeekable(true).build(),
                ),
            )
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(if (now.playing && !now.waiting && !now.held) PositionSupplier.getExtrapolating(player.positionMs, now.speed) else PositionSupplier.getConstant(player.positionMs))
            .setPlayWhenReady(now.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackSuppressionReason(if (now.held) Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS else Player.PLAYBACK_SUPPRESSION_REASON_NONE)
            .setPlaybackState(if (now.waiting) Player.STATE_BUFFERING else Player.STATE_READY)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> = done { if (playWhenReady) { if (!player.state.value.pauses) player.toggle() } else player.pause() }
    override fun handlePrepare(): ListenableFuture<*> = done { }
    override fun handleStop(): ListenableFuture<*> = done { player.pause() }
    override fun handleRelease(): ListenableFuture<*> = done { }
    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> = done { player.setSpeed(playbackParameters.speed) }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> = done {
        when (seekCommand) {
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> player.skip(-ListenPlayer.BACK_MS)
            Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> player.skip(ListenPlayer.AHEAD_MS)
            else -> if (positionMs != C.TIME_UNSET) player.seek(positionMs)
        }
    }

    private fun done(what: () -> Unit): ListenableFuture<*> { what(); return Futures.immediateVoidFuture() }
}
