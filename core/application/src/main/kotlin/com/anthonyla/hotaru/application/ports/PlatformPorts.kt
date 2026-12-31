package com.anthonyla.hotaru.application.ports

import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceCapabilities
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.Environment
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserId
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

interface ServerStore {
    fun observeAll(): Flow<List<Server>>

    suspend fun get(id: ServerId): Server?

    suspend fun upsert(server: Server)

    suspend fun remove(id: ServerId)
}

data class StoredAccount(val account: Account, val lastUsed: Instant)

interface AccountStore {
    /** Accounts across all servers, most recently used first. */
    fun observeAll(): Flow<List<Account>>

    suspend fun get(serverId: ServerId, userId: UserId): StoredAccount?

    suspend fun upsert(account: Account, lastUsed: Instant)

    suspend fun remove(serverId: ServerId, userId: UserId)

    suspend fun lastUsed(): Account?
}

interface SettingsStore {
    val settings: StateFlow<Settings>

    suspend fun load(): Settings

    suspend fun update(transform: (Settings) -> Settings)
}

enum class AudioMode {
    DownmixStereo,
    ServerStereoAac,
}

enum class SegmentAction {
    Skip,
    Prompt,
    Ignore,
}

enum class SubtitleSize(val scale: Float) {
    Small(0.75f),
    Medium(1f),
    Large(1.4f),
    ExtraLarge(1.8f),
}

@Serializable
data class Settings(
    val maxStreamingBitrate: Int = 120_000_000,
    val audioMode: AudioMode = AudioMode.DownmixStereo,
    val isSdrForced: Boolean = false,
    val introAction: SegmentAction = SegmentAction.Prompt,
    val outroAction: SegmentAction = SegmentAction.Prompt,
    val recapAction: SegmentAction = SegmentAction.Prompt,
    val isAutoplayEnabled: Boolean = true,
    val subtitleSize: SubtitleSize = SubtitleSize.Medium,
    val librarySort: LibrarySort = LibrarySort.Name,
    val cinemaScreenWidthMeters: Float = 4.0f,
    val cinemaScreenPlacement: ScreenPlacement? = null,
    val cinemaEnvironment: Environment = Environment.Passthrough,
)

@Serializable
data class ScreenPlacement(
    val x: Float,
    val y: Float,
    val z: Float,
    val qw: Float,
    val qx: Float,
    val qy: Float,
    val qz: Float,
)

interface SecureStore {
    suspend fun read(key: String): String?

    suspend fun write(key: String, value: String)

    suspend fun delete(key: String)
}

data class ClientInfo(val name: String, val version: String)

interface DeviceIdentity {
    val baseDeviceId: DeviceId
    val deviceName: String
}

fun interface DeviceCapabilitiesProvider {
    suspend fun capabilities(): DeviceCapabilities
}

interface Logger {
    fun info(tag: String, message: () -> String)

    fun warn(tag: String, message: () -> String, error: Throwable? = null)

    fun error(tag: String, message: () -> String, error: Throwable? = null)
}

sealed interface PlayerState {
    data object Idle : PlayerState

    data object Loading : PlayerState

    data object Buffering : PlayerState

    data object Playing : PlayerState

    data object Paused : PlayerState

    data object Ended : PlayerState

    data class Error(val failure: PlaybackFailure) : PlayerState
}

enum class PlaybackFailure {
    Network,
    Unplayable,
    Other,
}

data class PlayerTrack(val id: String, val isSupported: Boolean)

data class PlayerTracks(val audio: List<PlayerTrack> = emptyList(), val subtitles: List<PlayerTrack> = emptyList())

data class VideoRenderTarget(val surface: Any, val width: Int, val height: Int)

data class PlayerProgress(val position: Ticks, val buffered: Ticks)

interface MediaPlayer {
    val state: StateFlow<PlayerState>
    val currentPosition: Ticks
    val progress: Flow<PlayerProgress>
    val duration: StateFlow<Ticks?>
    val tracks: StateFlow<PlayerTracks>

    fun positionsAt(boundaries: Set<Ticks>): Flow<Ticks>

    fun renderTo(target: VideoRenderTarget?)

    fun play()

    fun pause()

    fun seekTo(position: Ticks)

    fun selectAudio(trackId: String)

    fun selectSubtitle(trackId: String?)

    fun setSubtitleDelay(delay: Duration)

    fun setSubtitleLift(pictureHeightFraction: Float)

    fun setSpeed(multiplier: Float)

    /** App-level volume 0..1. Never touches system volume (Meta rule). */
    fun setVolume(fraction: Float)

    fun release()
}

fun interface PlayerFactory {
    fun create(plan: PlaybackPlan, headers: Map<String, String>, subtitleScale: Float): MediaPlayer
}
