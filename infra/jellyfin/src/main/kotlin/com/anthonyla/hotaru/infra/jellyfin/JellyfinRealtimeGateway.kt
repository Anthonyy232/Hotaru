package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.RealtimeGateway
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.VolumeCommand
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.infra.jellyfin.Mappers.itemId
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.sockets.SocketApiState
import org.jellyfin.sdk.api.sockets.subscribe
import org.jellyfin.sdk.model.api.ClientCapabilitiesDto
import org.jellyfin.sdk.model.api.GeneralCommandMessage
import org.jellyfin.sdk.model.api.GeneralCommandType as SdkGeneralCommandType
import org.jellyfin.sdk.model.api.LibraryChangedMessage
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.OutboundWebSocketMessage
import org.jellyfin.sdk.model.api.PlayCommand as SdkPlayCommand
import org.jellyfin.sdk.model.api.PlayMessage
import org.jellyfin.sdk.model.api.PlaystateCommand as SdkPlaystateCommand
import org.jellyfin.sdk.model.api.PlaystateMessage
import org.jellyfin.sdk.model.api.ServerRestartingMessage
import org.jellyfin.sdk.model.api.ServerShuttingDownMessage
import org.jellyfin.sdk.model.api.UserDataChangedMessage

private val GENERAL_COMMANDS: Map<SdkGeneralCommandType, (Map<String, String>) -> ServerEvent?> =
    mapOf(
        SdkGeneralCommandType.DISPLAY_MESSAGE to
            { args ->
                args["Text"]?.let { ServerEvent.DisplayMessage(args["Header"], it) }
            },
        SdkGeneralCommandType.SET_AUDIO_STREAM_INDEX to
            { args ->
                args["Index"]?.toIntOrNull()?.let(ServerEvent::SelectAudio)
            },
        SdkGeneralCommandType.SET_SUBTITLE_STREAM_INDEX to
            { args ->
                args["Index"]?.toIntOrNull()?.let { ServerEvent.SelectSubtitle(Mappers.subtitleStream(it)) }
            },
        SdkGeneralCommandType.SET_VOLUME to { args -> args["Volume"]?.toIntOrNull()?.let(ServerEvent::SetVolume) },
        SdkGeneralCommandType.MUTE to { ServerEvent.Volume(VolumeCommand.Mute) },
        SdkGeneralCommandType.UNMUTE to { ServerEvent.Volume(VolumeCommand.Unmute) },
        SdkGeneralCommandType.TOGGLE_MUTE to { ServerEvent.Volume(VolumeCommand.ToggleMute) },
        SdkGeneralCommandType.VOLUME_UP to { ServerEvent.Volume(VolumeCommand.Up) },
        SdkGeneralCommandType.VOLUME_DOWN to { ServerEvent.Volume(VolumeCommand.Down) },
    )

// LibraryChanged can omit the dashes in UUIDs used as cache keys.
private fun libraryChanged(m: LibraryChangedMessage): ServerEvent? {
    val d = m.data ?: return null
    val ids = HashSet<ItemId>()
    for (changes in listOf(d.itemsAdded, d.itemsRemoved, d.itemsUpdated, d.foldersAddedTo, d.foldersRemovedFrom)) {
        changes.mapNotNullTo(ids) { id -> Uuid.parseOrNull(id)?.let { ItemId(it.toString()) } }
    }
    return ServerEvent.LibraryChanged(ids)
}

internal fun serverEvent(m: OutboundWebSocketMessage): ServerEvent? =
    when (m) {
        is UserDataChangedMessage ->
            m.data?.let { data ->
                ServerEvent.UserDataChanged(data.userDataList.associateBy({ it.itemId.itemId() }, Mappers::userData))
            }
        is LibraryChangedMessage -> libraryChanged(m)
        is PlayMessage ->
            m.data
                ?.takeIf { it.playCommand == SdkPlayCommand.PLAY_NOW }
                ?.let { r ->
                    ServerEvent.Play(
                        itemIds = r.itemIds.orEmpty().map { it.itemId() },
                        startAt = r.startPositionTicks?.let(::Ticks),
                        startIndex = r.startIndex,
                        audioStreamIndex = r.audioStreamIndex,
                        subtitles = Mappers.subtitleChoice(r.subtitleStreamIndex),
                    )
                }
        is PlaystateMessage ->
            m.data?.let { r ->
                ServerEvent.Playstate(
                    command =
                        when (r.command) {
                            SdkPlaystateCommand.STOP -> PlaystateCommand.Stop
                            SdkPlaystateCommand.PAUSE -> PlaystateCommand.Pause
                            SdkPlaystateCommand.UNPAUSE -> PlaystateCommand.Unpause
                            SdkPlaystateCommand.NEXT_TRACK -> PlaystateCommand.NextTrack
                            SdkPlaystateCommand.PREVIOUS_TRACK -> PlaystateCommand.PreviousTrack
                            SdkPlaystateCommand.SEEK -> PlaystateCommand.Seek
                            SdkPlaystateCommand.REWIND -> PlaystateCommand.Rewind
                            SdkPlaystateCommand.FAST_FORWARD -> PlaystateCommand.FastForward
                            SdkPlaystateCommand.PLAY_PAUSE -> PlaystateCommand.PlayPause
                        },
                    seekTo = r.seekPositionTicks?.let(::Ticks),
                )
            }
        is GeneralCommandMessage -> m.data?.let { GENERAL_COMMANDS[it.name]?.invoke(it.arguments) }
        is ServerRestartingMessage,
        is ServerShuttingDownMessage -> ServerEvent.ServerStopping
        else -> null
    }

/** The SDK socket connects while subscriptions exist, answers ForceKeepAlive and reconnects on credential changes. */
internal class JellyfinRealtimeGateway(private val api: ApiClient, private val logger: Logger) : RealtimeGateway {

    override val events: Flow<ServerEvent> =
        merge(
                api.webSocket.subscribe<OutboundWebSocketMessage>().mapNotNull(::serverEvent),
                api.webSocket.state.map { ServerEvent.Connection(it is SocketApiState.Connected) },
            )
            .flowOn(Dispatchers.Default)
            .catch { e -> logger.warn(TAG, { "socket stream failed: ${e.message}" }, e) }

    override suspend fun postCapabilities(): Outcome<Unit> = sdk {
        api.sessionApi.postFullCapabilities(
            data =
                ClientCapabilitiesDto(
                    playableMediaTypes = listOf(MediaType.VIDEO),
                    supportedCommands =
                        GENERAL_COMMANDS.keys.toList() + SdkGeneralCommandType.PLAY_STATE + SdkGeneralCommandType.PLAY,
                    supportsMediaControl = true,
                    supportsPersistentIdentifier = true,
                )
        )
    }

    companion object {
        private const val TAG = "Realtime"
    }
}
