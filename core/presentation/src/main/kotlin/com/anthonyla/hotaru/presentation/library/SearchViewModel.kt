package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.library.Search
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.ViewModel
import com.anthonyla.hotaru.presentation.userMessage
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val SEARCH_DEBOUNCE = 250.milliseconds

data class SearchState(
    val query: String = "",
    val results: List<MediaItem> = emptyList(),
    val isSearching: Boolean = false,
    val searchedTerm: String? = null,
    val error: String? = null,
) {
    val noResultsMessage: String?
        get() = searchedTerm?.takeIf { !isSearching && results.isEmpty() }?.let { "Nothing matches “$it”." }

    private val grouped by lazy { results.partition { it.hasLandscapeCard } }
    val posterResults: List<MediaItem>
        get() = grouped.second

    val episodeResults: List<MediaItem>
        get() = grouped.first
}

sealed interface SearchIntent {
    data class QueryChanged(val value: String) : SearchIntent

    data class Open(val item: MediaItem) : SearchIntent

    data object Submit : SearchIntent

    data object Retry : SearchIntent
}

@OptIn(FlowPreview::class)
@AssistedInject
class SearchViewModel(
    @Assisted scope: CoroutineScope,
    search: Search,
    userDataEvents: UserDataEvents,
    connectivity: Connectivity,
) : ViewModel<SearchState, SearchIntent>(SearchState(), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope): SearchViewModel
    }

    private var requested: String? = null

    private val results =
        loader(
            connectivity,
            onStart = { isSilent -> if (!isSilent) update { it.copy(isSearching = true, error = null) } },
            onResult = { r ->
                when (r) {
                    is Outcome.Success ->
                        update { it.copy(results = r.value.second, isSearching = false, searchedTerm = r.value.first) }
                    is Outcome.Failure ->
                        update {
                            it.copy(
                                results = emptyList(),
                                isSearching = false,
                                searchedTerm = null,
                                error = r.error.userMessage(),
                            )
                        }
                }
            },
        ) {
            val term = checkNotNull(requested)
            search(term).map { term to it }
        }

    init {
        launch {
            state
                .map { Search.term(it.query) }
                .distinctUntilChanged()
                .debounce(SEARCH_DEBOUNCE)
                .collect { runSearch(it) }
        }
        launch {
            userDataEvents.changes.collect { changes ->
                update { st -> st.copy(results = st.results.withUserData(changes)) }
            }
        }
    }

    override fun onIntent(intent: SearchIntent) {
        when (intent) {
            is SearchIntent.QueryChanged -> update { it.copy(query = intent.value) }
            is SearchIntent.Open -> emit(ScreenEffect.OpenItem(intent.item.id))
            SearchIntent.Submit -> runSearch(Search.term(current.query))
            SearchIntent.Retry -> runSearch(Search.term(current.query), retry = true)
        }
    }

    private fun runSearch(term: String?, retry: Boolean = false) {
        if (!retry && term == requested) return
        requested = term
        if (term != null) {
            results.load()
        } else {
            results.clear()
            update { it.copy(results = emptyList(), isSearching = false, searchedTerm = null, error = null) }
        }
    }
}
