package com.anthonyla.hotaru.application.ports

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Chapter
import com.anthonyla.hotaru.domain.DeviceCapabilities
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.ImageRef
import com.anthonyla.hotaru.domain.ImageSpec
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSource
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.OpaqueUrl
import com.anthonyla.hotaru.domain.PlayMethod
import com.anthonyla.hotaru.domain.PlaySessionId
import com.anthonyla.hotaru.domain.ServerInfo
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.Trickplay
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.UserId
import kotlinx.coroutines.flow.Flow

data class QuickConnectCode(val secret: String, val code: String)

enum class QuickConnectState {
    Pending,
    Authorized,
    Expired,
}

data class PublicUser(val id: UserId, val name: String, val avatarUrl: String?)

interface PublicServer {
    suspend fun info(): Outcome<ServerInfo>

    suspend fun users(): Outcome<List<PublicUser>>

    suspend fun authenticateByName(username: String, password: String): Outcome<Session>

    suspend fun quickConnectEnabled(): Outcome<Boolean>

    suspend fun quickConnectInitiate(): Outcome<QuickConnectCode>

    suspend fun quickConnectState(secret: String): Outcome<QuickConnectState>

    suspend fun authenticateWithQuickConnect(secret: String): Outcome<Session>
}

interface AccountGateway {
    suspend fun currentUser(): Outcome<Account>

    suspend fun logout(): Outcome<Unit>
}

enum class LibrarySort {
    Name,
    NewestAddedFirst,
    NewestReleaseFirst,
}

data class ItemQuery(
    val parentId: ItemId,
    val kinds: Set<ItemKind> = emptySet(),
    val isRecursive: Boolean,
    val isPlayed: Boolean? = null,
    val isFavorite: Boolean? = null,
    val sort: LibrarySort = LibrarySort.Name,
    val startIndex: Int = 0,
    val limit: Int,
)

data class Page<T>(val items: List<T>, val totalCount: Int)

sealed interface EpisodeListing {
    data object Full : EpisodeListing

    data object Index : EpisodeListing

    data class SeasonDetails(val seasonId: ItemId) : EpisodeListing
}

interface LibraryGateway {
    suspend fun views(): Outcome<List<LibraryView>>

    suspend fun items(query: ItemQuery): Outcome<Page<MediaItem>>

    suspend fun itemsInOrder(ids: List<ItemId>): Outcome<List<MediaItem>>

    suspend fun item(id: ItemId): Outcome<MediaItem>

    suspend fun resume(limit: Int): Outcome<List<MediaItem>>

    suspend fun nextUp(limit: Int): Outcome<List<MediaItem>>

    suspend fun latest(viewId: ItemId, limit: Int): Outcome<List<MediaItem>>

    suspend fun seasons(seriesId: ItemId): Outcome<List<MediaItem>>

    suspend fun episodes(seriesId: ItemId, listing: EpisodeListing): Outcome<List<Episode>>

    suspend fun nextEpisode(seriesId: ItemId, currentId: ItemId): Outcome<Episode?>

    suspend fun similar(itemId: ItemId, limit: Int): Outcome<List<MediaItem>>

    suspend fun search(term: String, limit: Int): Outcome<List<MediaItem>>
}

interface UserDataGateway {
    suspend fun get(id: ItemId): Outcome<UserData>

    suspend fun setFavorite(id: ItemId, favorite: Boolean): Outcome<UserData>

    suspend fun setPlayed(id: ItemId, played: Boolean): Outcome<UserData>
}

data class PlaybackInfoRequest(
    val itemId: ItemId,
    val startAt: Ticks,
    val audioStreamIndex: Int?,
    val subtitles: SubtitleChoice,
    val maxStreamingBitrate: Int,
    val capabilities: DeviceCapabilities,
)

sealed interface PlaybackInfoResult {
    data class Playable(val sources: List<MediaSource>, val playSessionId: PlaySessionId) : PlaybackInfoResult

    data class Refused(val reason: PlaybackRefusal) : PlaybackInfoResult
}

enum class PlaybackRefusal {
    NotAllowed,
    NoCompatibleStream,
    RateLimitExceeded,
}

data class PlaybackReport(
    val itemId: ItemId,
    val mediaSourceId: MediaSourceId,
    val playSessionId: PlaySessionId,
    val position: Ticks,
    val isPaused: Boolean,
    val isMuted: Boolean,
    val volume: Int,
    val audioStreamIndex: Int?,
    val subtitleStreamIndex: Int?,
    val method: PlayMethod,
)

data class ItemTimeline(val chapters: List<Chapter> = emptyList(), val trickplay: Trickplay? = null)

interface PlaybackGateway {
    suspend fun playbackInfo(request: PlaybackInfoRequest): Outcome<PlaybackInfoResult>

    fun directPlayUrl(itemId: ItemId, source: MediaSource): OpaqueUrl

    fun resolveServerUrl(url: OpaqueUrl): OpaqueUrl

    suspend fun reportStart(report: PlaybackReport): Outcome<Unit>

    suspend fun reportProgress(report: PlaybackReport): Outcome<Unit>

    suspend fun reportStopped(report: PlaybackReport): Outcome<Unit>

    suspend fun ping(playSessionId: PlaySessionId): Outcome<Unit>

    fun mediaRequestHeaders(): Map<String, String>

    suspend fun timeline(itemId: ItemId, sourceId: MediaSourceId): Outcome<ItemTimeline>

    suspend fun segments(itemId: ItemId): Outcome<List<MediaSegment>>
}

fun interface ImageUrlResolver {
    fun url(ref: ImageRef, spec: ImageSpec): String
}

enum class PlaystateCommand {
    Stop,
    Pause,
    Unpause,
    NextTrack,
    PreviousTrack,
    Seek,
    Rewind,
    FastForward,
    PlayPause,
}

enum class VolumeCommand {
    Mute,
    Unmute,
    ToggleMute,
    Up,
    Down,
}

sealed interface ServerEvent {
    data class UserDataChanged(val changes: Map<ItemId, UserData>) : ServerEvent

    data class LibraryChanged(val ids: Set<ItemId>) : ServerEvent

    data class Play(
        val itemIds: List<ItemId>,
        val startAt: Ticks?,
        val startIndex: Int?,
        val audioStreamIndex: Int?,
        val subtitles: SubtitleChoice,
    ) : ServerEvent

    data class Playstate(val command: PlaystateCommand, val seekTo: Ticks?) : ServerEvent

    data class DisplayMessage(val header: String?, val text: String) : ServerEvent

    data class SelectAudio(val index: Int) : ServerEvent

    data class SelectSubtitle(val index: Int?) : ServerEvent

    data class SetVolume(val percent: Int) : ServerEvent

    data class Volume(val command: VolumeCommand) : ServerEvent

    data object ServerStopping : ServerEvent

    data class Connection(val isConnected: Boolean) : ServerEvent
}

interface RealtimeGateway {
    val events: Flow<ServerEvent>

    suspend fun postCapabilities(): Outcome<Unit>
}

interface ServerConnection {
    val account: AccountGateway
    val library: LibraryGateway
    val userData: UserDataGateway
    val playback: PlaybackGateway
    val realtime: RealtimeGateway
    val images: ImageUrlResolver
}

interface ServerConnectionFactory {
    fun addressCandidates(input: String): List<String>

    fun publicServer(baseUrl: String): PublicServer

    fun connect(baseUrl: String, session: Session): ServerConnection
}

data class DiscoveredServer(val id: String, val name: String, val address: String)

fun interface NetworkDiscovery {
    fun discover(): Flow<DiscoveredServer>
}
