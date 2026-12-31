package com.anthonyla.hotaru.domain

import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

object DisplayTitles {
    fun headline(item: MediaItem): String = (item as? Episode)?.seriesName ?: item.name

    fun episodeCode(episode: Episode): String? {
        val season = episode.parentIndexNumber ?: return null
        val index = episode.indexNumber ?: return null
        val end = episode.indexNumberEnd
        val code = "S${pad2(season)}E${pad2(index)}"
        return if (end != null && end > index) "$code-${pad2(end)}" else code
    }

    fun episodeTitle(episode: Episode): String {
        val code = episodeCode(episode)
        return if (code != null) "$code · ${episode.name}" else episode.name
    }

    fun runtime(ticks: Ticks?): String? {
        ticks ?: return null
        return (ticks.toDuration() + 59.seconds).toComponents { h, m, _, _ -> if (h > 0) "${h}h ${m}m" else "${m}m" }
    }

    fun clock(ticks: Ticks): String =
        ticks.toDuration().coerceAtLeast(Duration.ZERO).toComponents { h, m, s, _ ->
            if (h > 0) "$h:${pad2(m)}:${pad2(s)}" else "$m:${pad2(s)}"
        }

    private fun pad2(n: Number) = n.toString().padStart(2, '0')

    fun episodeContext(episode: Episode): String? {
        val code = episodeCode(episode)
        return listOfNotNull(episode.seriesName, code).takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}

private val NAME_TOKEN = Regex("""[^\p{L}\p{N}°]+""")
private val FIELD_MARKER = Regex("""(?:vr(180|360)|(180|360)(?:vr|°)|(180|360)x180)""")
private val LAYOUT_TOKENS =
    setOf(
        "vr",
        "sbs",
        "lr",
        "rl",
        "tb",
        "bt",
        "ou",
        "ab",
        "3dh",
        "3dv",
        "mono",
        "stereo",
        "equirect",
        "equirectangular",
        "eqr",
    )
private val EQUIRECT_FRAME_ASPECTS = listOf(0.5f, 1f, 2f)
private const val FRAME_ASPECT_TOLERANCE = 0.03f

object StereoRules {
    const val DEFAULT_ASPECT = 16f / 9f

    fun layoutFor(format: Video3DFormat?): StereoLayout =
        when (format) {
            Video3DFormat.HalfSideBySide,
            Video3DFormat.FullSideBySide -> StereoLayout.SideBySide
            Video3DFormat.HalfTopAndBottom,
            Video3DFormat.FullTopAndBottom -> StereoLayout.TopBottom
            Video3DFormat.MVC,
            null -> StereoLayout.Mono
        }

    fun perEyeAspect(format: Video3DFormat?, width: Int?, height: Int?): Float {
        if (width == null || width <= 0 || height == null || height <= 0) return DEFAULT_ASPECT
        return when (format) {
            Video3DFormat.FullSideBySide -> (width / 2f) / height
            Video3DFormat.FullTopAndBottom -> width / (height / 2f)
            Video3DFormat.HalfSideBySide,
            Video3DFormat.HalfTopAndBottom,
            Video3DFormat.MVC,
            null -> width.toFloat() / height
        }
    }

    fun projectionFor(name: String, frameWidth: Int?, frameHeight: Int?): Projection {
        val tokens = name.lowercase().split(NAME_TOKEN)
        tokens
            .firstNotNullOfOrNull {
                FIELD_MARKER.matchEntire(it)?.groupValues?.drop(1)?.firstOrNull(String::isNotEmpty)
            }
            ?.let {
                return projectionOf(it)
            }
        val bare = tokens.withIndex().filter { (_, t) -> t == "180" || t == "360" }
        bare
            .firstOrNull { (i, _) ->
                tokens.getOrNull(i - 1) in LAYOUT_TOKENS || tokens.getOrNull(i + 1) in LAYOUT_TOKENS
            }
            ?.let {
                return projectionOf(it.value)
            }
        val first = bare.firstOrNull()?.value ?: return Projection.Rectilinear
        return if (isEquirectFrame(frameWidth, frameHeight)) projectionOf(first) else Projection.Rectilinear
    }

    private fun projectionOf(degrees: String) = if (degrees == "360") Projection.Equirect360 else Projection.Equirect180

    private fun isEquirectFrame(width: Int?, height: Int?): Boolean {
        if (width == null || height == null || height == 0) return false
        val aspect = width.toFloat() / height
        return EQUIRECT_FRAME_ASPECTS.any { abs(aspect / it - 1f) <= FRAME_ASPECT_TOLERANCE }
    }
}

object TrackRules {
    fun <S : TrackStream> follow(index: Int, previous: List<S>, next: List<S>): Int? {
        val place = previous.indexOfFirst { it.index == index }
        if (place < 0) return null
        val was = previous[place]
        return next
            .withIndex()
            .map { (i, stream) -> stream to likeness(was, stream, isSamePlace = i == place) }
            .filter { (_, score) -> score > 0 }
            .maxByOrNull { (_, score) -> score }
            ?.first
            ?.index
    }

    private fun likeness(was: TrackStream, stream: TrackStream, isSamePlace: Boolean): Int {
        val wasLanguage = was.language.knownLanguage()
        val language = stream.language.knownLanguage()
        if (wasLanguage != null && language != null && !wasLanguage.equals(language, ignoreCase = true)) return 0
        val isSameLanguage = wasLanguage != null && language != null
        val isSameTitle = was.displayTitle != null && was.displayTitle == stream.displayTitle
        if (!isSameLanguage && !isSameTitle) return 0
        return (if (isSameLanguage) 4 else 0) + (if (isSameTitle) 2 else 0) + (if (isSamePlace) 1 else 0)
    }

    private fun String?.knownLanguage(): String? =
        this?.takeUnless { it.isBlank() || it.equals("und", ignoreCase = true) }
}

private val MIN_RESUME = 30.seconds.ticks
private val TAIL_GUARD = 2.minutes.ticks

object ResumePolicy {
    fun resumePoint(item: MediaItem): Ticks? {
        val pos = item.userData?.resumePosition ?: return null
        val runtime = item.runtime
        if (pos < MIN_RESUME) return null
        if (runtime != null && runtime > TAIL_GUARD && pos > runtime - TAIL_GUARD) return null
        return pos
    }

    fun progressFraction(item: MediaItem): Float? {
        val pos = item.userData?.resumePosition ?: return null
        val runtime = item.runtime ?: return null
        return pos.fractionOf(runtime).toFloat().takeIf { it > 0f }
    }
}
