package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.library.LoadItemDetail
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.userdata.SetFavorite
import com.anthonyla.hotaru.application.userdata.SetPlayed
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.DisplayTitles
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.ResumePolicy
import com.anthonyla.hotaru.domain.Season
import com.anthonyla.hotaru.domain.Series
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.nextUp
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.ViewModel
import com.anthonyla.hotaru.presentation.userMessage
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

data class DetailState(
    val itemId: ItemId,
    val item: MediaItem? = null,
    val children: List<MediaItem> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val similar: List<MediaItem> = emptyList(),
    val selectedSeasonId: ItemId? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val userDataError: String? = null,
) {
    val seasons: List<Season> by lazy { if (item is Series) children.filterIsInstance<Season>() else emptyList() }

    val listedEpisodes: List<Episode> by lazy { episodes.filter { it.seasonId == selectedSeasonId } }
    val showEmptySeason: Boolean
        get() = selectedSeasonId != null && !isLoading && error == null && listedEpisodes.isEmpty()

    val childCards: List<MediaItem>
        get() = if (item is Series) emptyList() else children

    val nextUp: Episode? by lazy { episodes.nextUp() }
    val summary: ItemSummary?
        get() = item?.let(ItemSummary::of)

    val isFavorite: Boolean
        get() = item?.isFavorite == true

    val isPlayed: Boolean
        get() = item?.isPlayed == true

    val playTarget: MediaItem?
        get() {
            val item = item ?: return null
            return if (item.isPlayable) item else nextUp ?: children.firstOrNull { it.isPlayable }
        }

    val canPlay: Boolean
        get() = playTarget != null

    private val resumePoint: Ticks?
        get() = playTarget?.let(ResumePolicy::resumePoint)

    val canPlayFromStart: Boolean
        get() = resumePoint != null

    val playLabel: String
        get() {
            val resume = resumePoint
            val next = nextUp
            return when {
                item?.isPlayable == false && next != null ->
                    "${if (resume != null) "Resume" else "Play"} ${DisplayTitles.episodeCode(next) ?: "next"}"
                resume != null -> "Resume ${DisplayTitles.clock(resume)}"
                else -> "Play"
            }
        }
}

sealed interface DetailIntent {
    data object Play : DetailIntent

    data object PlayFromStart : DetailIntent

    data object ToggleFavorite : DetailIntent

    data object TogglePlayed : DetailIntent

    data class PlayEpisode(val episode: Episode) : DetailIntent

    data class OpenChild(val item: MediaItem, val rawIndex: Int) : DetailIntent

    data class SelectSeason(val seasonId: ItemId) : DetailIntent

    data class OpenSimilar(val item: MediaItem) : DetailIntent

    data object Retry : DetailIntent
}

@AssistedInject
class DetailViewModel(
    @Assisted scope: CoroutineScope,
    @Assisted itemId: ItemId,
    private val loadDetail: LoadItemDetail,
    private val setFavorite: SetFavorite,
    private val setPlayed: SetPlayed,
    userDataEvents: UserDataEvents,
    private val connectivity: Connectivity,
) : ViewModel<DetailState, DetailIntent>(DetailState(itemId), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope, itemId: ItemId): DetailViewModel
    }

    private val unloadedSeasons = mutableSetOf<ItemId>()
    private var seasonLoad: Job? = null
    private var changesDuringLoad: MutableMap<ItemId, UserData>? = null

    private val detail =
        loader(
            connectivity,
            onStart = { isSilent ->
                changesDuringLoad = mutableMapOf()
                if (!isSilent) update { it.copy(isLoading = true, error = null) }
            },
            onResult = { r ->
                val changes = changesDuringLoad.orEmpty()
                changesDuringLoad = null
                when (r) {
                    is Outcome.Success -> {
                        val d = r.value
                        unloadedSeasons.clear()
                        unloadedSeasons += d.unloadedSeasons
                        update { st ->
                            val children =
                                if (d.seasonError == null) d.children
                                else {
                                    val available = d.episodes.mapNotNullTo(mutableSetOf()) { it.seasonId }
                                    st.seasons.filter { it.id in available }
                                }
                            val loaded =
                                st.copy(
                                        item = d.item,
                                        children = children,
                                        episodes = d.episodes,
                                        similar = d.similar,
                                        isLoading = false,
                                        error = d.seasonError?.userMessage(),
                                    )
                                    .withUserData(changes)
                            val kept = st.selectedSeasonId?.takeIf { id -> loaded.seasons.any { it.id == id } }
                            loaded.copy(
                                selectedSeasonId = kept ?: loaded.nextUp?.seasonId ?: loaded.seasons.firstOrNull()?.id
                            )
                        }
                        loadSelectedSeason()
                    }
                    is Outcome.Failure -> update { it.copy(isLoading = false, error = r.error.userMessage()) }
                }
            },
        ) {
            loadDetail(current.itemId)
        }

    init {
        detail.load()
        launch {
            userDataEvents.changes.collect { changes ->
                changesDuringLoad?.putAll(changes)
                update { it.withUserData(changes) }
            }
        }
    }

    private fun DetailState.withUserData(changes: Map<ItemId, UserData>): DetailState =
        if (changes.isEmpty()) this
        else
            copy(
                item = item?.withUserData(changes),
                children = children.withUserData(changes),
                episodes = episodes.withUserData(changes),
                similar = similar.withUserData(changes),
            )

    override fun onIntent(intent: DetailIntent) {
        val item = current.item
        when (intent) {
            DetailIntent.Play -> current.playTarget?.let { play(it, fromStart = false) }
            DetailIntent.PlayFromStart -> current.playTarget?.let { play(it, fromStart = true) }
            DetailIntent.ToggleFavorite ->
                item?.let { i ->
                    val favorite = !current.isFavorite
                    changeUserData { setFavorite(i.id, favorite) }
                }
            DetailIntent.TogglePlayed ->
                item?.let { i ->
                    val played = !current.isPlayed
                    changeUserData { setPlayed(i.id, played) }
                }
            is DetailIntent.PlayEpisode -> play(intent.episode, fromStart = false)
            is DetailIntent.OpenChild ->
                if (intent.item.isPlayable) play(intent.item, fromStart = false, childIndex = intent.rawIndex)
                else emit(ScreenEffect.OpenItem(intent.item.id))
            is DetailIntent.SelectSeason -> {
                if (current.selectedSeasonId == intent.seasonId && seasonLoad?.isActive == true) return
                update { it.copy(selectedSeasonId = intent.seasonId) }
                loadSelectedSeason()
            }
            is DetailIntent.OpenSimilar -> emit(ScreenEffect.OpenItem(intent.item.id))
            DetailIntent.Retry -> detail.load()
        }
    }

    private fun loadSelectedSeason() {
        seasonLoad?.cancel()
        val id = current.selectedSeasonId ?: return
        if (id !in unloadedSeasons) return
        seasonLoad = launch {
            connectivity
                .retrying { loadDetail.seasonDetails(current.itemId, id) }
                .onSuccess { episodes ->
                    val details = episodes.associateBy { it.id }
                    unloadedSeasons.remove(id)
                    update { state ->
                        state.copy(
                            episodes =
                                state.episodes.map { episode ->
                                    val card = details[episode.id] ?: return@map episode
                                    episode.copy(overview = card.overview, images = card.images)
                                }
                        )
                    }
                }
        }
    }

    private fun changeUserData(change: suspend () -> Outcome<UserData>) {
        update { it.copy(userDataError = null) }
        launch { change().onFailure { e -> update { it.copy(userDataError = e.userMessage()) } } }
    }

    private fun play(item: MediaItem, fromStart: Boolean, childIndex: Int = 0) {
        val queue =
            if (current.item is Series) current.episodes
            else current.children.asSequence().drop(childIndex).filter { it.isPlayable }.toList()
        emit(ScreenEffect.Play(item, fromStart, queue))
    }
}
