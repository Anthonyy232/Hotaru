package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.application.library.BrowseView
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.userMessage
import com.anthonyla.hotaru.presentation.ViewModel
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job

private const val LOAD_MORE_THRESHOLD = 12

data class LibraryViewState(
    val view: LibraryView,
    val items: List<MediaItem> = emptyList(),
    val total: Int = 0,
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val sort: LibrarySort = LibrarySort.Name,
    val isUnplayedOnly: Boolean = false,
    val isFavoritesOnly: Boolean = false,
    val error: String? = null,
    val nextPageError: String? = null,
) {
    val hasMore: Boolean get() = items.size < total
    val isLandscape: Boolean get() = items.firstOrNull()?.hasLandscapeCard == true
    val showEmpty: Boolean get() = !isLoading && items.isEmpty() && error == null
    val emptyMessage: String get() = if (isUnplayedOnly || isFavoritesOnly) "Try clearing the filters." else "This library has no items."
    val sortLabel: String get() = when (sort) {
        LibrarySort.Name -> "By name"
        LibrarySort.NewestAddedFirst -> "Recently added"
        LibrarySort.NewestReleaseFirst -> "Latest releases"
    }
}

sealed interface LibraryViewIntent {
    data class Scrolled(val lastVisibleIndex: Int) : LibraryViewIntent
    data object NextSort : LibraryViewIntent
    data object ToggleUnplayed : LibraryViewIntent
    data object ToggleFavorites : LibraryViewIntent
    data class Open(val item: MediaItem) : LibraryViewIntent
    data object Retry : LibraryViewIntent
}

@AssistedInject
class LibraryViewViewModel(
    @Assisted scope: CoroutineScope,
    @Assisted view: LibraryView,
    private val browse: BrowseView,
    private val settings: SettingsStore,
    userDataEvents: UserDataEvents,
    connectivity: Connectivity,
) : ViewModel<LibraryViewState, LibraryViewIntent>(LibraryViewState(view), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope, view: LibraryView): LibraryViewViewModel
    }

    private var nextPageJob: Job? = null

    private val firstPage = loader(
        connectivity,
        reloadsStale = false,
        onStart = {
            nextPageJob?.cancel()
            update { it.copy(isLoading = true, isLoadingMore = false, items = emptyList(), total = 0, error = null, nextPageError = null) }
        },
        onResult = { r ->
            when (r) {
                is Outcome.Success -> update { it.copy(isLoading = false, items = r.value.items, total = r.value.totalCount) }
                is Outcome.Failure -> update { it.copy(isLoading = false, error = r.error.userMessage()) }
            }
        },
    ) { page(startIndex = 0) }

    init {
        launch {
            settings.settings.map { it.librarySort }.distinctUntilChanged().collect { sort ->
                update { it.copy(sort = sort) }
                firstPage.load()
            }
        }
        launch {
            userDataEvents.changes.collect { (id, data) ->
                update { st -> st.copy(items = st.items.withUserData(id, data)) }
            }
        }
    }

    override fun onIntent(intent: LibraryViewIntent) {
        when (intent) {
            is LibraryViewIntent.Scrolled -> {
                val nearEnd = intent.lastVisibleIndex >= current.items.size - LOAD_MORE_THRESHOLD
                val idle = !current.isLoading && !current.isLoadingMore && current.nextPageError == null
                if (nearEnd && current.hasMore && idle) loadNextPage()
            }
            LibraryViewIntent.NextSort -> launch { settings.update { it.copy(librarySort = LibrarySort.entries[(it.librarySort.ordinal + 1) % LibrarySort.entries.size]) } }
            LibraryViewIntent.ToggleUnplayed -> { update { it.copy(isUnplayedOnly = !it.isUnplayedOnly) }; firstPage.load() }
            LibraryViewIntent.ToggleFavorites -> { update { it.copy(isFavoritesOnly = !it.isFavoritesOnly) }; firstPage.load() }
            is LibraryViewIntent.Open -> emit(ScreenEffect.OpenItem(intent.item.id))
            LibraryViewIntent.Retry -> if (current.error != null) firstPage.load() else loadNextPage()
        }
    }

    private fun loadNextPage() {
        val start = current.items.size
        update { it.copy(isLoadingMore = true, nextPageError = null) }
        nextPageJob = launch {
            when (val r = page(start)) {
                is Outcome.Success -> update { it.copy(isLoadingMore = false, items = (it.items + r.value.items).distinctBy { item -> item.id }, total = r.value.totalCount) }
                is Outcome.Failure -> update { it.copy(isLoadingMore = false, nextPageError = r.error.userMessage()) }
            }
        }
    }

    private suspend fun page(startIndex: Int) = browse(current.view, current.sort, current.isUnplayedOnly, current.isFavoritesOnly, startIndex)
}
