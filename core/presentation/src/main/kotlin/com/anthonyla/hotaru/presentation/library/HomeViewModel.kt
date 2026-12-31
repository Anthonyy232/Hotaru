package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.library.HomeRow
import com.anthonyla.hotaru.application.library.LoadHome
import com.anthonyla.hotaru.application.playback.PlaybackCoordinator
import com.anthonyla.hotaru.application.realtime.RealtimeCoordinator
import com.anthonyla.hotaru.application.realtime.RealtimeNotice
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.ResumePolicy
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.ViewModel
import com.anthonyla.hotaru.presentation.userMessage
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

private val REFRESH_DEBOUNCE = 1.seconds

data class HomeRowState(val id: String, val title: String, val items: List<MediaItem>)

private fun HomeRow.toState(): HomeRowState =
    when (this) {
        is HomeRow.Resume -> HomeRowState("resume", "Continue Watching", items)
        is HomeRow.NextUp -> HomeRowState("nextup", "Next Up", items)
        is HomeRow.Latest -> HomeRowState("latest:${view.id}", "Latest ${view.name}", items)
    }

data class Hero(val item: MediaItem) {
    val summary: ItemSummary
        get() = ItemSummary.of(item)

    val playLabel: String?
        get() = item.takeIf { it.isPlayable }?.let { if (ResumePolicy.resumePoint(it) != null) "Resume" else "Play" }
}

private fun List<HomeRow>.hero(): Hero? =
    asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.images.backdrop != null }?.let(::Hero)

data class HomeState(
    val isLoading: Boolean = true,
    val rows: List<HomeRowState> = emptyList(),
    val hero: Hero? = null,
    val error: String? = null,
) {
    val showLoading: Boolean
        get() = isLoading && rows.isEmpty()

    val showEmpty: Boolean
        get() = !isLoading && rows.isEmpty() && error == null
}

sealed interface HomeIntent {
    data class Open(val item: MediaItem) : HomeIntent

    data class Play(val item: MediaItem) : HomeIntent

    data object Retry : HomeIntent
}

@AssistedInject
class HomeViewModel(
    @Assisted scope: CoroutineScope,
    loadHome: LoadHome,
    userDataEvents: UserDataEvents,
    realtime: RealtimeCoordinator,
    connectivity: Connectivity,
    playback: PlaybackCoordinator,
) : ViewModel<HomeState, HomeIntent>(HomeState(), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope): HomeViewModel
    }

    private val home =
        loader(
            connectivity,
            isShown = combine(isShown, playback.current) { shown, playing -> shown && playing == null },
            onStart = { isSilent -> if (!isSilent) update { it.copy(isLoading = true, error = null) } },
            onResult = { r ->
                when (r) {
                    is Outcome.Success ->
                        update {
                            it.copy(
                                isLoading = false,
                                rows = r.value.map { row -> row.toState() },
                                hero = r.value.hero(),
                                error = null,
                            )
                        }
                    is Outcome.Failure -> update { it.copy(isLoading = false, error = r.error.userMessage()) }
                }
            },
        ) {
            loadHome()
        }

    init {
        home.load()
        launch {
            val libraryChanges = realtime.notices.filterIsInstance<RealtimeNotice.LibraryChanged>()
            merge(libraryChanges.map { true }, userDataEvents.changes.map { false }).collectLatest { libraryChanged ->
                if (!libraryChanged || playback.current.value != null) {
                    playback.current.first { it == null }
                    delay(REFRESH_DEBOUNCE)
                }
                home.invalidate()
            }
        }
    }

    override fun onIntent(intent: HomeIntent) {
        when (intent) {
            is HomeIntent.Open -> emit(ScreenEffect.OpenItem(intent.item.id))
            is HomeIntent.Play -> emit(ScreenEffect.Play(intent.item))
            HomeIntent.Retry -> home.load()
        }
    }
}
