package com.anthonyla.hotaru.domain

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

object DisplayTitles {
    fun headline(item: MediaItem): String = (item as? Episode)?.seriesName ?: item.name

    fun episodeCode(episode: Episode): String? {
        val season = episode.parentIndexNumber ?: return null
        val index = episode.indexNumber ?: return null
        val end = episode.indexNumberEnd
        val ep = if (end != null && end > index) "E${pad2(index)}-${pad2(end)}" else "E${pad2(index)}"
        return "S${pad2(season)}$ep"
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

private val PROJECTION_TAGS = listOf(
    Regex("""(?<![A-Za-z0-9])(360|vr360)(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE) to Projection.Equirect360,
    Regex("""(?<![A-Za-z0-9])(180|vr180)(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE) to Projection.Equirect180,
)

object StereoRules {
    const val DEFAULT_ASPECT = 16f / 9f

    fun layoutFor(format: Video3DFormat?): StereoLayout = when (format) {
        Video3DFormat.HalfSideBySide, Video3DFormat.FullSideBySide -> StereoLayout.SideBySide
        Video3DFormat.HalfTopAndBottom, Video3DFormat.FullTopAndBottom -> StereoLayout.TopBottom
        Video3DFormat.MVC, null -> StereoLayout.Mono
    }

    fun perEyeAspect(format: Video3DFormat?, width: Int?, height: Int?): Float {
        if (width == null || height == null) return DEFAULT_ASPECT
        return when (format) {
            Video3DFormat.FullSideBySide -> (width / 2f) / height
            Video3DFormat.FullTopAndBottom -> width / (height / 2f)
            Video3DFormat.HalfSideBySide, Video3DFormat.HalfTopAndBottom, Video3DFormat.MVC, null -> width.toFloat() / height
        }
    }

    /** Projection is not a Jellyfin field, and a flat 2:1 film has an equirect frame's shape; only the name/path tags users rely on tell. */
    fun projectionFor(nameOrPath: String): Projection =
        PROJECTION_TAGS.firstOrNull { (regex, _) -> regex.containsMatchIn(nameOrPath) }?.second ?: Projection.Rectilinear
}

object TrackRules {
    fun <S : TrackStream> follow(index: Int, previous: List<S>, next: List<S>): Int? {
        val place = previous.indexOfFirst { it.index == index }
        if (place < 0) return null
        val was = previous[place]
        return next.withIndex()
            .map { (i, stream) -> stream to likeness(was, stream, isSamePlace = i == place) }
            .filter { (_, score) -> score > 0 }
            .maxByOrNull { (_, score) -> score }
            ?.first?.index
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

    private fun String?.knownLanguage(): String? = this?.takeUnless { it.isBlank() || it.equals("und", ignoreCase = true) }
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
