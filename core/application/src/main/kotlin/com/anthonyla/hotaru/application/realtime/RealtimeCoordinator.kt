package com.anthonyla.hotaru.application.realtime

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.logFailure
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.playback.seekBy
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VolumeCommand
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.Ticks
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val REWIND_STEP = 10.seconds
private val FAST_FORWARD_STEP = 30.seconds
private const val VOLUME_STEP = 0.1f
private val FIRST_RETRY_DELAY = 1.seconds
private val LAST_RETRY_DELAY = 4.seconds

sealed interface RealtimeNotice {
    data class Message(val header: String?, val text: String) : RealtimeNotice
    data object LibraryChanged : RealtimeNotice
    data object ServerRestarting : RealtimeNotice
    data class PlayFailed(val error: AppError) : RealtimeNotice
}

@Singleton
class RealtimeCoordinator @Inject constructor(
    private val sessions: SessionManager,
    private val playback: PlaybackCoordinator,
    private val cache: ItemCache,
    private val userDataEvents: UserDataEvents,
    scope: CoroutineScope,
    private val logger: Logger,
) {
    private val _notices = MutableSharedFlow<RealtimeNotice>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<RealtimeNotice> = _notices.asSharedFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    /** Each time the socket comes up after collection starts: what was loaded while it was down may be stale or missing. */
    val reconnects: Flow<Unit> = isConnected.drop(1).filter { it }.map { }

    init {
        scope.launch {
            sessions.active.collectLatest { active ->
                if (active != null) run(active)
            }
        }
    }

    /** A network failure while the socket is up is most likely a blip, such as Wi-Fi rejoining after sleep. */
    suspend fun <T> retryWhileConnected(request: suspend () -> Outcome<T>): Outcome<T> {
        var wait = FIRST_RETRY_DELAY
        while (true) {
            val result = request()
            if (result !is Outcome.Failure || result.error !is AppError.Network || !isConnected.value || wait > LAST_RETRY_DELAY) return result
            delay(wait)
            wait *= 2
        }
    }

    private suspend fun run(active: ActiveSession) = coroutineScope {
        val realtime = active.connection.realtime
        var announcing: Job? = null

        realtime.events.onCompletion { _isConnected.value = false }.collect { event ->
            when (event) {
                is ServerEvent.UserDataChanged -> userDataEvents.publish(active.server.id, event.changes)
                is ServerEvent.LibraryChanged -> {
                    cache.invalidate(active.server.id, event.ids)
                    _notices.emit(RealtimeNotice.LibraryChanged)
                }
                is ServerEvent.Play -> handlePlay(active, event)
                is ServerEvent.Playstate -> handlePlaystate(event)
                is ServerEvent.DisplayMessage -> _notices.emit(RealtimeNotice.Message(event.header, event.text))
                is ServerEvent.SelectAudio -> playback.selectAudio(event.index).logFailure(logger, TAG, "remote track change")
                is ServerEvent.SelectSubtitle -> playback.selectSubtitle(event.index).logFailure(logger, TAG, "remote track change")
                is ServerEvent.SetVolume -> playback.setVolume(event.percent / 100f)
                is ServerEvent.Volume -> playback.setVolume(volumeAfter(event.command, playback.tuning.value.volumeFraction))
                ServerEvent.ServerStopping -> _notices.emit(RealtimeNotice.ServerRestarting)
                is ServerEvent.Connection -> {
                    _isConnected.value = event.isConnected
                    announcing?.cancel()
                    if (event.isConnected) {
                        // The cache stays fresh only through change events, and those sent while the socket was down are lost.
                        cache.forget(active.server.id, active.account.userId)
                        // Casting needs them on the socket's session, which a server restart or a long drop starts afresh.
                        announcing = launch { retryWhileConnected { realtime.postCapabilities() }.logFailure(logger, TAG, "capabilities post") }
                    }
                }
            }
        }
    }

    private suspend fun handlePlay(active: ActiveSession, event: ServerEvent.Play) {
        if (event.itemIds.isEmpty()) return
        val startId = event.itemIds[(event.startIndex ?: 0).coerceIn(0, event.itemIds.lastIndex)]
        active.connection.library.items(event.itemIds).flatMap { queue ->
            val first = queue.firstOrNull { it.id == startId } ?: return@flatMap AppError.NotFound.failure()
            playback.play(PlaybackRequest(item = first, startAt = event.startAt, audioStreamIndex = event.audioStreamIndex, subtitles = event.subtitles), queue)
        }.onFailure { _notices.emit(RealtimeNotice.PlayFailed(it)) }
    }

    private fun volumeAfter(command: VolumeCommand, volume: Float) = when (command) {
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

    companion object { private const val TAG = "Realtime" }
}
