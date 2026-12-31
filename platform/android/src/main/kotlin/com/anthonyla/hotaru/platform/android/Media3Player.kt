package com.anthonyla.hotaru.platform.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.effect.OverlayEffect
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.sideLoadedSubtitles
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.extractor.DefaultExtractorsFactory
import com.anthonyla.hotaru.application.ports.Logger
import com.anthonyla.hotaru.application.ports.MediaPlayer
import com.anthonyla.hotaru.application.ports.PlaybackFailure
import com.anthonyla.hotaru.application.ports.PlayerFactory
import com.anthonyla.hotaru.application.ports.PlayerProgress
import com.anthonyla.hotaru.application.ports.PlayerState
import com.anthonyla.hotaru.application.ports.PlayerTrack
import com.anthonyla.hotaru.application.ports.PlayerTracks
import com.anthonyla.hotaru.application.ports.VideoRenderTarget
import com.anthonyla.hotaru.domain.PlaybackPlan
import com.anthonyla.hotaru.domain.Ticks
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

private val POSITION_POLL_INTERVAL = 250.milliseconds
private const val DIRECT_MIN_BUFFER_MS = 15_000
private const val DIRECT_MAX_BUFFER_MS = 30_000
private const val REWIND_BUFFER_MS = 10_000
private const val MAX_REWIND_BITRATE = 16_000_000

@OptIn(UnstableApi::class)
internal class Media3Player(
    context: Context,
    okHttp: OkHttpClient,
    private val logger: Logger,
    private val plan: PlaybackPlan,
    headers: Map<String, String>,
    subtitleScale: Float,
) : MediaPlayer {
    override val state = MutableStateFlow<PlayerState>(PlayerState.Loading)
    override val currentPosition
        get() = Ticks.ofMillis(player.currentPosition.coerceAtLeast(0))

    override val duration = MutableStateFlow(plan.runtime)
    override val tracks = MutableStateFlow(PlayerTracks())

    // The token goes only to the stream's origin: a subtitle can be an external URL. Parsed by OkHttp, which sends the
    // request, so no lookalike host passes; OkHttp also drops the token on a redirect elsewhere.
    private val streamUrl = plan.streamUrl.value.toHttpUrlOrNull()
    private val dataSource =
        ResolvingDataSource.Factory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(okHttp))) { spec ->
            val url = spec.uri.toString().toHttpUrlOrNull()
            if (
                url != null &&
                    streamUrl != null &&
                    url.scheme == streamUrl.scheme &&
                    url.host == streamUrl.host &&
                    url.port == streamUrl.port
            )
                spec.withAdditionalHeaders(headers)
            else spec
        }
    // Cue mode draws each line once. The overlay needs libass to render animated subtitles per frame.
    private val ass = AssHandler(AssRenderType.OVERLAY_CANVAS)
    private val assParsers = AssSubtitleParserFactory(ass)
    private val subtitleDelayUs = AtomicLong()
    private val startsWithSubtitles = plan.playerSubtitles.any { it.index == plan.subtitleStreamIndex }
    private val subtitleOverlay =
        if (startsWithSubtitles || !plan.isServerStream && plan.playerSubtitles.isNotEmpty()) {
            SubtitleOverlay(
                context,
                plan.stereo,
                plan.projection,
                plan.perEyeAspect,
                subtitleScale,
                ass,
                subtitleDelayUs,
            )
        } else null
    private var deferSubtitleEffect =
        subtitleOverlay != null && !startsWithSubtitles && plan.source.audioStreams.isNotEmpty()

    private val player: ExoPlayer =
        ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .apply {
                        if (!plan.isServerStream)
                            setBufferDurationsMsForStreaming(
                                DIRECT_MIN_BUFFER_MS,
                                DIRECT_MAX_BUFFER_MS,
                                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                            )
                        // The video renderer rejoins at the preceding keyframe. Keep it so enabling subtitles can reuse
                        // buffered samples.
                        val keepRewind = !plan.isServerStream && (plan.source.bitrate ?: 0) in 1..MAX_REWIND_BITRATE
                        if (keepRewind || deferSubtitleEffect)
                            setBackBuffer(if (keepRewind) REWIND_BUFFER_MS else 0, true)
                    }
                    .build()
            )
            .setHandleAudioBecomingNoisy(true)
            .setRenderersFactory(DelayedTextRenderers(context, subtitleDelayUs).withAssSupport(ass))
            .build()
            .also(ass::init)
            .apply {
                addListener(
                    object : Player.Listener {
                        override fun onEvents(player: Player, events: Player.Events) {
                            if (
                                events.containsAny(
                                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                                    Player.EVENT_IS_PLAYING_CHANGED,
                                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                                    Player.EVENT_PLAYER_ERROR,
                                )
                            )
                                publishState()
                            if (events.contains(Player.EVENT_TRACKS_CHANGED)) publishTracks(player.currentTracks)
                        }

                        override fun onCues(cueGroup: CueGroup) {
                            subtitleOverlay?.cues = cueGroup.cues
                        }

                        override fun onPlayerError(error: PlaybackException) =
                            logger.error(TAG, { "player error ${error.errorCodeName}" }, error)
                    }
                )
            }

    init {
        if (subtitleOverlay != null && !deferSubtitleEffect) player.setVideoEffects(subtitleEffects())
        if (!startsWithSubtitles) updateTrackSelection { setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true) }
        val media =
            DefaultMediaSourceFactory(dataSource, DefaultExtractorsFactory().withAssMkvSupport(assParsers, ass))
                .setSubtitleParserFactory(assParsers)
                // Only HLS needs naming; Media3 finds a file's container itself.
                .createMediaSource(
                    MediaItem.Builder()
                        .setUri(plan.streamUrl.value)
                        .setMimeType(MimeTypes.APPLICATION_M3U8.takeIf { plan.isHls })
                        .build()
                )
        val subtitles =
            plan.externalSubtitles.map {
                val format =
                    Format.Builder().setSampleMimeType(it.format.mimeType).setLanguage(it.stream.language).build()
                sideLoadedSubtitles(dataSource, assParsers, Uri.parse(it.url.value), format)
            }
        val source = if (subtitles.isEmpty()) media else MergingMediaSource(media, *subtitles.toTypedArray())
        player.setMediaSource(source, plan.startAt.milliseconds)
        player.prepare()
        logger.info(TAG) {
            "load ${plan.method} hls=${plan.isHls} start=${plan.startAt.milliseconds}ms audio=${plan.audioStreamIndex} subtitle=${plan.subtitleStreamIndex}"
        }
    }

    override val progress = callbackFlow {
        var polling: Job? = null
        fun sample() {
            trySend(PlayerProgress(currentPosition, Ticks.ofMillis(player.bufferedPosition.coerceAtLeast(0))))
        }
        fun update() {
            sample()
            if (!player.isPlaying && !player.isLoading) polling?.cancel()
            else if (polling?.isActive != true)
                polling = launch {
                    while (true) {
                        delay(POSITION_POLL_INTERVAL)
                        sample()
                    }
                }
        }
        val listener =
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (
                        events.containsAny(
                            Player.EVENT_IS_PLAYING_CHANGED,
                            Player.EVENT_IS_LOADING_CHANGED,
                            Player.EVENT_POSITION_DISCONTINUITY,
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                        )
                    )
                        update()
                }
            }
        player.addListener(listener)
        update()
        awaitClose { player.removeListener(listener) }
    }
        .conflate()

    override fun positionsAt(boundaries: Set<Ticks>) = callbackFlow {
        val listener =
            object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    trySend(currentPosition)
                }
            }
        val messages =
            boundaries
                .filter { it > Ticks.ZERO }
                .map { at ->
                    player
                        .createMessage { _, _ -> trySend(currentPosition) }
                        .setPosition(at.ceilingMilliseconds)
                        .setLooper(player.applicationLooper)
                        .setDeleteAfterDelivery(false)
                        .send()
                }
        player.addListener(listener)
        trySend(currentPosition)
        awaitClose {
            player.removeListener(listener)
            messages.forEach { it.cancel() }
        }
    }
        .conflate()

    private fun publishState() {
        val error = player.playerError
        state.value =
            when {
                error != null -> PlayerState.Error(failureOf(error))
                player.playbackState == Player.STATE_ENDED -> PlayerState.Ended
                player.playbackState == Player.STATE_BUFFERING && player.playWhenReady -> PlayerState.Buffering
                player.playbackState == Player.STATE_IDLE -> PlayerState.Idle
                player.isPlaying -> PlayerState.Playing
                else -> PlayerState.Paused
            }
        val d = player.duration
        if (d > 0) duration.value = Ticks.ofMillis(d)
    }

    // Media3 groups its error codes by thousands: 2xxx input/output, 3xxx parsing, 4xxx decoding.
    private fun failureOf(error: PlaybackException): PlaybackFailure =
        when (error.errorCode / 1000) {
            2 -> PlaybackFailure.Network
            3,
            4 -> PlaybackFailure.Unplayable
            else -> PlaybackFailure.Other
        }

    private fun publishTracks(t: Tracks) {
        // Media3 creates its effects pipeline only when enabling a fresh or reset video renderer.
        if (
            C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes &&
                !t.isTypeSelected(C.TRACK_TYPE_VIDEO)
        ) {
            for (index in 0 until player.rendererCount) {
                if (player.getRendererType(index) == C.TRACK_TYPE_VIDEO) {
                    player
                        .createMessage(player.getRenderer(index))
                        .setType(Renderer.MSG_SET_VIDEO_EFFECTS)
                        .setPayload(subtitleEffects())
                        .send()
                }
            }
            updateTrackSelection { setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false) }
        }
        tracks.value =
            PlayerTracks(audio = playerTracks(t, C.TRACK_TYPE_AUDIO), subtitles = playerTracks(t, C.TRACK_TYPE_TEXT))
    }

    private fun playerTracks(t: Tracks, type: Int): List<PlayerTrack> =
        t.groups
            .withIndex()
            .filter { it.value.type == type }
            .flatMap { (gi, group) ->
                (0 until group.length).map { i -> PlayerTrack("$gi:$i", group.isTrackSupported(i)) }
            }

    override fun renderTo(target: VideoRenderTarget?) {
        player.setVideoSurfaceHolder(target?.let { SizedSurface(it.surface as Surface, it.width, it.height) })
    }

    override fun play() {
        player.playWhenReady = true
    }

    override fun pause() {
        player.playWhenReady = false
    }

    override fun seekTo(position: Ticks) = player.seekTo(position.milliseconds)

    override fun selectAudio(trackId: String) = updateTrackSelection {
        trackOverride(C.TRACK_TYPE_AUDIO, trackId)?.let { setOverrideForType(it) }
    }

    override fun selectSubtitle(trackId: String?) {
        val track = trackId?.let { trackOverride(C.TRACK_TYPE_TEXT, it) ?: return }
        updateTrackSelection {
            if (track != null && deferSubtitleEffect) {
                deferSubtitleEffect = false
                setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            }
            setTrackTypeDisabled(C.TRACK_TYPE_TEXT, track == null)
            if (track != null) setOverrideForType(track)
        }
    }

    private fun subtitleEffects() = listOf(OverlayEffect(listOf(checkNotNull(subtitleOverlay))))

    private fun updateTrackSelection(change: TrackSelectionParameters.Builder.() -> Unit) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply(change).build()
    }

    private fun trackOverride(type: Int, trackId: String): TrackSelectionOverride? {
        val (gi, ti) = trackId.split(':').map { it.toInt() }
        val group = player.currentTracks.groups.getOrNull(gi)?.takeIf { it.type == type } ?: return null
        return TrackSelectionOverride(group.mediaTrackGroup, ti)
    }

    override fun setSubtitleDelay(delay: Duration) = subtitleDelayUs.set(delay.inWholeMicroseconds)

    override fun setSubtitleLift(pictureHeightFraction: Float) {
        subtitleOverlay?.lift = pictureHeightFraction
    }

    override fun setSpeed(multiplier: Float) = player.setPlaybackSpeed(multiplier)

    override fun setVolume(fraction: Float) {
        player.volume = fraction
    }

    override fun release() {
        player.release()
        ass.release()
        state.value = PlayerState.Idle
    }

    companion object {
        private const val TAG = "Media3Player"
    }
}

@ContributesBinding(AppScope::class)
class Media3PlayerFactory(private val context: Context, private val okHttp: OkHttpClient, private val logger: Logger) :
    PlayerFactory {
    override fun create(plan: PlaybackPlan, headers: Map<String, String>, subtitleScale: Float): MediaPlayer =
        Media3Player(context, okHttp, logger, plan, headers, subtitleScale)
}

/** Media3 has no subtitle delay, so the text renderer is told a position [delayUs] behind the real one. */
@OptIn(UnstableApi::class)
private class DelayedTextRenderers(context: Context, private val delayUs: AtomicLong) :
    DefaultRenderersFactory(context) {
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        out +=
            object : ForwardingRenderer(TextRenderer(output, outputLooper)) {
                override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
                    super.render(positionUs - delayUs.get(), elapsedRealtimeUs)

                // Media3 only ends bare TextRenderers with the video. A longer cue can keep this wrapper playing.
                override fun isEnded() = super.isEnded() || isCurrentStreamFinal
            }
    }
}

/** Media3 needs the surface size on the first frame after a window switch or the subtitle effect fails. */
private class SizedSurface(private val surface: Surface, width: Int, height: Int) : SurfaceHolder {
    private val frame = Rect(0, 0, width, height)

    override fun getSurface() = surface

    override fun getSurfaceFrame() = frame

    override fun isCreating() = false

    override fun addCallback(callback: SurfaceHolder.Callback) = Unit

    override fun removeCallback(callback: SurfaceHolder.Callback) = Unit

    @Deprecated("Ignored by every surface since API 11") override fun setType(type: Int) = Unit

    override fun setFixedSize(width: Int, height: Int) = Unit

    override fun setSizeFromLayout() = Unit

    override fun setFormat(format: Int) = Unit

    override fun setKeepScreenOn(screenOn: Boolean) = Unit

    override fun lockCanvas(): Canvas? = null

    override fun lockCanvas(dirty: Rect?): Canvas? = null

    override fun unlockCanvasAndPost(canvas: Canvas) = Unit
}
