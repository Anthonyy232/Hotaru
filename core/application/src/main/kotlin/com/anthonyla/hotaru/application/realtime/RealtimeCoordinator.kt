package com.anthonyla.hotaru.application.realtime

import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.library.LibraryViews
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.seekBy
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VolumeCommand
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.Ticks
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch

private val REWIND_STEP = 10.seconds
private val FAST_FORWARD_STEP = 30.seconds
private const val VOLUME_STEP = 0.1f

sealed interface RealtimeNotice {
    data class Message(val header: String?, val text: String) : RealtimeNotice

    data object LibraryChanged : RealtimeNotice

    data object ServerRestarting : RealtimeNotice
}

@Singleton
class RealtimeCoordinator
@Inject
constructor(
    private val sessions: SessionManager,
    private val playback: PlaybackCoordinator,
    private val cache: ItemCache,
    private val libraryViews: LibraryViews,
    private val userDataEvents: UserDataEvents,
    private val connectivity: Connectivity,
    scope: CoroutineScope,
    private val logger: Logger,
) {
    private val _notices =
        MutableSharedFlow<RealtimeNotice>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<RealtimeNotice> = _notices.asSharedFlow()

    init {
        scope.launch {
            sessions.active.collectLatest { active ->
                if (active != null) run(active)
            }
        }
    }

    private suspend fun run(active: ActiveSession) = coroutineScope {
        val realtime = active.connection.realtime
        var announcing: Job? = null

        val refreshes = Channel<Unit>(Channel.CONFLATED)
        launch {
            for (refresh in refreshes) {
                libraryViews.libraryChanged(active)
                _notices.emit(RealtimeNotice.LibraryChanged)
                delay(1.seconds)
            }
        }

        realtime.events
            .onCompletion {
                refreshes.close()
                connectivity.disconnected(active)
            }
            .collect { event ->
                when (event) {
                    is ServerEvent.UserDataChanged -> userDataEvents.publish(active, event.changes)
                    is ServerEvent.LibraryChanged -> {
                        cache.invalidate(active.server.id, event.ids)
                        refreshes.trySend(Unit)
                    }
                    is ServerEvent.Play ->
                        playback.play(event.itemIds, event.startIndex ?: 0) {
                            PlaybackRequest(
                                item = it,
                                startAt = event.startAt,
                                audioStreamIndex = event.audioStreamIndex,
                                subtitles = event.subtitles,
                            )
                        }
                    is ServerEvent.Playstate -> handlePlaystate(event)
                    is ServerEvent.DisplayMessage -> _notices.emit(RealtimeNotice.Message(event.header, event.text))
                    is ServerEvent.SelectAudio ->
                        playback.selectAudio(event.index).logFailure(logger, TAG, "remote track change")
                    is ServerEvent.SelectSubtitle ->
                        playback.selectSubtitle(event.index).logFailure(logger, TAG, "remote track change")
                    is ServerEvent.SetVolume -> playback.setVolume(event.percent / 100f)
                    is ServerEvent.Volume ->
                        playback.setVolume(volumeAfter(event.command, playback.tuning.value.volumeFraction))
                    ServerEvent.ServerStopping -> _notices.emit(RealtimeNotice.ServerRestarting)
                    is ServerEvent.Connection -> {
                        announcing?.cancel()
                        if (event.isConnected) {
                            forgetChangesMissedWhileDisconnected(active)
                            connectivity.connected(active)
                            announcing = announceCastSupport(active)
                        } else {
                            connectivity.disconnected(active)
                        }
                    }
                }
            }
    }

    private fun forgetChangesMissedWhileDisconnected(active: ActiveSession) =
        cache.forget(active.server.id, active.account.userId)

    private fun CoroutineScope.announceCastSupport(active: ActiveSession): Job = launch {
        connectivity
            .retrying { active.connection.realtime.postCapabilities() }
            .logFailure(logger, TAG, "capabilities post")
    }

    private fun volumeAfter(command: VolumeCommand, volume: Float) =
        when (command) {
            VolumeCommand.Mute -> 0f
            VolumeCommand.Unmute -> 1f
            VolumeCommand.ToggleMute -> if (volume > 0f) 0f else 1f
            VolumeCommand.Up -> (volume + VOLUME_STEP).coerceAtMost(1f)
            VolumeCommand.Down -> (volume - VOLUME_STEP).coerceAtLeast(0f)
        }

    private suspend fun handlePlaystate(event: ServerEvent.Playstate) {
        val player = playback.current.value?.player
        when (event.command) {
            PlaystateCommand.Stop -> playback.stop()
            PlaystateCommand.Pause -> playback.pause()
            PlaystateCommand.Unpause -> playback.resume()
            PlaystateCommand.PlayPause -> playback.togglePlayPause()
            PlaystateCommand.Seek -> event.seekTo?.let { player?.seekTo(it) }
            PlaystateCommand.Rewind -> player?.seekBy(-REWIND_STEP)
            PlaystateCommand.FastForward -> player?.seekBy(FAST_FORWARD_STEP)
            PlaystateCommand.NextTrack -> playback.next()
            PlaystateCommand.PreviousTrack -> player?.seekTo(Ticks.ZERO)
        }
    }

    companion object {
        private const val TAG = "Realtime"
    }
}
