package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.library.BrowseView
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.Page
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.withUserData
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.ViewModel
import com.anthonyla.hotaru.presentation.userMessage
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val LOAD_MORE_THRESHOLD = 12

data class LibraryViewState(
    val view: LibraryView,
    val items: List<MediaItem> = emptyList(),
    val nextIndex: Int? = null,
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val sort: LibrarySort = LibrarySort.Name,
    val isUnplayedOnly: Boolean = false,
    val isFavoritesOnly: Boolean = false,
    val error: String? = null,
    val nextPageError: String? = null,
) {
    val isLandscape: Boolean
        get() = items.firstOrNull()?.hasLandscapeCard == true

    val showEmpty: Boolean
        get() = !isLoading && items.isEmpty() && error == null

    val emptyMessage: String
        get() = if (isUnplayedOnly || isFavoritesOnly) "Try clearing the filters." else "This library has no items."

    val sortLabel: String
        get() =
            when (sort) {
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

    private var changesDuringPage: MutableMap<ItemId, UserData>? = null
    private val positions = HashMap<String, Int>()
    private val nextPage = task { st, isRunning -> st.copy(isLoadingMore = isRunning) }

    private val firstPage =
        loader(
            connectivity,
            reloadsStale = false,
            onStart = {
                nextPage.cancel()
                positions.clear()
                update {
                    it.copy(isLoading = true, items = emptyList(), nextIndex = null, error = null, nextPageError = null)
                }
            },
            onResult = { r ->
                when (r) {
                    is Outcome.Success -> append(r.value, startIndex = 0)
                    is Outcome.Failure -> update { it.copy(isLoading = false, error = r.error.userMessage()) }
                }
            },
        ) {
            page(startIndex = 0)
        }

    init {
        launch {
            settings.settings
                .map { it.librarySort }
                .distinctUntilChanged()
                .collect { sort ->
                    update { it.copy(sort = sort) }
                    firstPage.load()
                }
        }
        launch {
            userDataEvents.changes.collect { changes ->
                val state = current
                val items = state.items
                var updated: MutableList<MediaItem>? = null
                for ((id, data) in changes) {
                    val index = positions[id.value]
                    if (state.isFavoritesOnly || state.isUnplayedOnly) {
                        val matches =
                            (!state.isFavoritesOnly || data.isFavorite) && (!state.isUnplayedOnly || !data.isPlayed)
                        val membershipChanged =
                            if (index == null) matches || state.isLoading || state.isLoadingMore else !matches
                        if (membershipChanged) {
                            firstPage.invalidate()
                            return@collect
                        }
                    }
                    if (index == null) {
                        changesDuringPage?.set(id, data)
                        continue
                    }
                    val item = items[index]
                    if (item.userData == data) continue
                    if (updated == null) updated = items.toMutableList()
                    updated[index] = item.withUserData(data)
                }
                if (updated != null) update { it.copy(items = updated) }
            }
        }
    }

    override fun onIntent(intent: LibraryViewIntent) {
        when (intent) {
            is LibraryViewIntent.Scrolled -> {
                val nearEnd = intent.lastVisibleIndex >= current.items.size - LOAD_MORE_THRESHOLD
                val idle = !current.isLoading && !current.isLoadingMore && current.nextPageError == null
                if (nearEnd && idle) loadNextPage()
            }
            LibraryViewIntent.NextSort ->
                launch {
                    settings.update {
                        it.copy(
                            librarySort = LibrarySort.entries[(it.librarySort.ordinal + 1) % LibrarySort.entries.size]
                        )
                    }
                }
            LibraryViewIntent.ToggleUnplayed -> {
                update { it.copy(isUnplayedOnly = !it.isUnplayedOnly) }
                firstPage.load()
            }
            LibraryViewIntent.ToggleFavorites -> {
                update { it.copy(isFavoritesOnly = !it.isFavoritesOnly) }
                firstPage.load()
            }
            is LibraryViewIntent.Open -> emit(ScreenEffect.OpenItem(intent.item.id))
            LibraryViewIntent.Retry -> if (current.error != null) firstPage.load() else loadNextPage()
        }
    }

    private fun append(page: Page<MediaItem>, startIndex: Int) {
        val end = startIndex + page.items.size
        val added = page.items.filter { positions.putIfAbsent(it.id.value, positions.size) == null }
        update { st ->
            st.copy(
                items = st.items + added,
                nextIndex = end.takeIf { page.items.isNotEmpty() && it < page.totalCount },
                isLoading = false,
            )
        }
    }

    private fun loadNextPage() {
        val startIndex = current.nextIndex ?: return
        nextPage.launch {
            update { it.copy(nextPageError = null) }
            val r = page(startIndex)
            ensureActive()
            when (r) {
                is Outcome.Success -> append(r.value, startIndex)
                is Outcome.Failure -> update { it.copy(nextPageError = r.error.userMessage()) }
            }
        }
    }

    private suspend fun page(startIndex: Int): Outcome<Page<MediaItem>> {
        val state = current
        val changes = mutableMapOf<ItemId, UserData>()
        changesDuringPage = changes
        try {
            return browse(state.view, state.sort, state.isUnplayedOnly, state.isFavoritesOnly, startIndex).map { page ->
                if (changes.isEmpty()) return@map page
                val conflicts =
                    page.items.mapNotNull { item ->
                        val change = changes.remove(item.id) ?: return@mapNotNull null
                        item.id.takeIf { change != item.userData }
                    }
                if (conflicts.isEmpty()) return@map page
                // HTTP and socket data have no shared revision. Only events during the recheck supersede it.
                changes.clear()
                browse.refresh(conflicts).onSuccess { items ->
                    for (item in items) item.userData?.let { changes.putIfAbsent(item.id, it) }
                }
                page.copy(items = page.items.withUserData(changes))
            }
        } finally {
            if (changesDuringPage === changes) changesDuringPage = null
        }
    }
}
