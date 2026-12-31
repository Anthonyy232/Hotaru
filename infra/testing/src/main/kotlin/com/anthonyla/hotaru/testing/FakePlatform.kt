package com.anthonyla.hotaru.testing

import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.DeviceCapabilitiesProvider
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.PlayerFactory
import com.anthonyla.hotaru.application.ports.PlayerProgress
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlayerTrack
import com.anthonyla.hotaru.application.ports.PlayerTracks
import com.anthonyla.hotaru.application.ports.SecureStore
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.ports.StoredAccount
import com.anthonyla.hotaru.application.ports.VideoRenderTarget
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.AudioCodec
import com.anthonyla.hotaru.domain.DeviceCapabilities
import com.anthonyla.hotaru.domain.HdrFormat
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserId
import com.anthonyla.hotaru.domain.VideoCodec
import com.anthonyla.hotaru.domain.VideoCodecCapability
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class FakeClock : Clock {
    private var now: Instant = Instant.fromEpochSeconds(1_800_000_000)

    override fun now(): Instant = now

    fun advance(by: Duration) {
        now += by
    }
}

object NoopLogger : Logger {
    override fun info(tag: String, message: () -> String) = Unit

    override fun warn(tag: String, message: () -> String, error: Throwable?) = Unit

    override fun error(tag: String, message: () -> String, error: Throwable?) = Unit
}

class InMemoryServerStore : ServerStore {
    private val state = MutableStateFlow<Map<ServerId, Server>>(emptyMap())

    override fun observeAll(): Flow<List<Server>> = state.map { it.values.sortedByDescending { s -> s.lastSeen } }

    override suspend fun get(id: ServerId): Server? = state.value[id]

    override suspend fun upsert(server: Server) {
        state.update { it + (server.id to server) }
    }

    override suspend fun remove(id: ServerId) {
        state.update { it - id }
    }
}

class InMemoryAccountStore : AccountStore {
    private val state = MutableStateFlow<Map<Pair<ServerId, UserId>, StoredAccount>>(emptyMap())

    override fun observeAll(): Flow<List<Account>> = state.map {
        it.values.sortedByDescending { it.lastUsed }.map { it.account }
    }

    override suspend fun get(serverId: ServerId, userId: UserId): StoredAccount? = state.value[serverId to userId]

    override suspend fun upsert(account: Account, lastUsed: Instant) {
        state.update { it + ((account.serverId to account.userId) to StoredAccount(account, lastUsed)) }
    }

    override suspend fun remove(serverId: ServerId, userId: UserId) {
        state.update { it - (serverId to userId) }
    }

    override suspend fun lastUsed(): Account? = state.value.values.maxByOrNull { it.lastUsed }?.account

    val size: Int
        get() = state.value.size
}

class InMemorySettingsStore : SettingsStore {
    private val state = MutableStateFlow(Settings())
    override val settings: StateFlow<Settings> = state
    var beforeLoad: suspend () -> Unit = {}

    override suspend fun load(): Settings {
        beforeLoad()
        return state.value
    }

    override suspend fun update(transform: (Settings) -> Settings) {
        state.update(transform)
    }
}

class InMemorySecureStore : SecureStore {
    val map = mutableMapOf<String, String>()
    var afterWrite: suspend () -> Unit = {}

    override suspend fun read(key: String): String? = map[key]

    override suspend fun write(key: String, value: String) {
        map[key] = value
        afterWrite()
    }

    override suspend fun delete(key: String) {
        map.remove(key)
    }
}

class FakeCapabilitiesProvider : DeviceCapabilitiesProvider {
    override suspend fun capabilities(): DeviceCapabilities = quest3Like()

    companion object {
        fun quest3Like() =
            DeviceCapabilities(
                videoCodecs =
                    listOf(
                        VideoCodecCapability(
                            VideoCodec.H264,
                            setOf("baseline", "main", "high"),
                            52,
                            4096,
                            2304,
                            8,
                            emptySet(),
                        ),
                        VideoCodecCapability(
                            VideoCodec.HEVC,
                            setOf("main", "main 10"),
                            183,
                            8192,
                            4352,
                            10,
                            setOf(HdrFormat.HDR10),
                        ),
                        VideoCodecCapability(VideoCodec.AV1, setOf("main"), 15, 8192, 4352, 10, setOf(HdrFormat.HDR10)),
                        VideoCodecCapability(VideoCodec.VP9, setOf("profile 0"), null, 4096, 2304, 8, emptySet()),
                        VideoCodecCapability(VideoCodec.MPEG2, emptySet(), null, 1920, 1088, 8, emptySet()),
                    ),
                audioCodecs =
                    setOf(
                        AudioCodec.AAC,
                        AudioCodec.AC3,
                        AudioCodec.EAC3,
                        AudioCodec.AC4,
                        AudioCodec.Opus,
                        AudioCodec.FLAC,
                        AudioCodec.MP3,
                        AudioCodec.Vorbis,
                        AudioCodec.DTS,
                        AudioCodec.TrueHD,
                        AudioCodec.PcmS16LE,
                        AudioCodec.PcmS24LE,
                    ),
                containers = setOf("mp4", "m4v", "mkv", "webm", "mov", "ts"),
                maxAudioChannels = 8,
            )
    }
}

class FakeMediaPlayer(val plan: PlaybackPlan, val headers: Map<String, String>) : MediaPlayer {
    override val state = MutableStateFlow<PlayerState>(PlayerState.Loading)
    val position = MutableStateFlow(plan.startAt)
    override val duration = MutableStateFlow(plan.runtime)
    val buffered = MutableStateFlow(Ticks.ZERO)
    override val currentPosition
        get() = position.value

    override val progress = combine(position, buffered, ::PlayerProgress)
    override val tracks = MutableStateFlow(PlayerTracks())

    var boundaries = emptySet<Ticks>()
        private set

    var target: VideoRenderTarget? = null
    var isReleased = false
    var selectedAudio: String? = null
    var selectedSubtitle: String? = null
    var subtitleDelay = Duration.ZERO
        private set

    var subtitleLift = 0f
        private set

    var speed = 1f
        private set

    var volume = 1f
        private set

    override fun positionsAt(boundaries: Set<Ticks>): Flow<Ticks> {
        this.boundaries = boundaries
        return position
    }

    override fun renderTo(target: VideoRenderTarget?) {
        this.target = target
    }

    override fun play() {
        if (!isReleased) state.value = PlayerState.Playing
    }

    override fun pause() {
        if (state.value.let { it is PlayerState.Playing || it is PlayerState.Buffering || it is PlayerState.Loading })
            state.value = PlayerState.Paused
    }

    override fun seekTo(position: Ticks) {
        this.position.value = position
    }

    override fun selectAudio(trackId: String) {
        selectedAudio = trackId
    }

    override fun selectSubtitle(trackId: String?) {
        selectedSubtitle = trackId
    }

    override fun setSubtitleDelay(delay: Duration) {
        subtitleDelay = delay
    }

    override fun setSubtitleLift(pictureHeightFraction: Float) {
        subtitleLift = pictureHeightFraction
    }

    override fun setSpeed(multiplier: Float) {
        speed = multiplier
    }

    override fun setVolume(fraction: Float) {
        volume = fraction
    }

    override fun release() {
        isReleased = true
        state.value = PlayerState.Idle
    }

    fun advance(by: Duration) {
        position.value = position.value + by
    }

    fun listTracks(
        audio: List<PlayerTrack> = List(plan.deliveredAudio.size) { PlayerTrack("a$it", isSupported = true) },
        subtitles: List<PlayerTrack> = List(plan.playerSubtitles.size) { PlayerTrack("s$it", isSupported = true) },
    ) {
        tracks.value = PlayerTracks(audio, subtitles)
    }
}

class FakePlayerFactory : PlayerFactory {
    lateinit var last: FakeMediaPlayer
        private set

    override fun create(plan: PlaybackPlan, headers: Map<String, String>, subtitleScale: Float): MediaPlayer =
        FakeMediaPlayer(plan, headers).also { last = it }
}
