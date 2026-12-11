package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.application.library.Search
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.userdata.UserDataEvents
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.presentation.ScreenEffect
import com.anthonyla.hotaru.presentation.userMessage
import com.anthonyla.hotaru.presentation.ViewModel
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlin.time.Duration.Companion.milliseconds

private val SEARCH_DEBOUNCE = 250.milliseconds

data class SearchState(
    val query: String = "",
    val results: List<MediaItem> = emptyList(),
    val isSearching: Boolean = false,
    val searchedTerm: String? = null,
    val error: String? = null,
) {
    val noResultsMessage: String? get() = searchedTerm?.takeIf { !isSearching && results.isEmpty() }?.let { "Nothing matches “$it”." }

    val posterResults: List<MediaItem> get() = results.filterNot { it.hasLandscapeCard }
    val episodeResults: List<MediaItem> get() = results.filter { it.hasLandscapeCard }
}

sealed interface SearchIntent {
    data class QueryChanged(val value: String) : SearchIntent
    data class Open(val item: MediaItem) : SearchIntent
    data object Submit : SearchIntent
    data object Retry : SearchIntent
}

@OptIn(FlowPreview::class)
@AssistedInject
class SearchViewModel(@Assisted scope: CoroutineScope, private val search: Search, userDataEvents: UserDataEvents) :
    ViewModel<SearchState, SearchIntent>(SearchState(), scope) {

    @AssistedFactory
    fun interface Factory {
        fun create(scope: CoroutineScope): SearchViewModel
    }

    private var searchJob: Job? = null
    private var requested: String? = null

    init {
        launch { state.map { Search.term(it.query) }.debounce(SEARCH_DEBOUNCE).collect { if (it != requested) runSearch(it) } }
        launch {
            userDataEvents.changes.collect { (id, data) ->
                update { st -> st.copy(results = st.results.withUserData(id, data)) }
            }
        }
    }

    override fun onIntent(intent: SearchIntent) {
        when (intent) {
            is SearchIntent.QueryChanged -> update { it.copy(query = intent.value) }
            is SearchIntent.Open -> emit(ScreenEffect.OpenItem(intent.item.id))
            SearchIntent.Submit -> Search.term(current.query).let { if (it != requested) runSearch(it) }
            SearchIntent.Retry -> runSearch(Search.term(current.query))
        }
    }

    private fun runSearch(term: String?) {
        searchJob?.cancel()
        requested = term
        if (term == null) {
            update { it.copy(results = emptyList(), isSearching = false, searchedTerm = null, error = null) }
            return
        }
        update { it.copy(isSearching = true, error = null) }
        searchJob = launch {
            when (val r = search(term)) {
                is Outcome.Success -> update { it.copy(results = r.value, isSearching = false, searchedTerm = term) }
                is Outcome.Failure -> update { it.copy(results = emptyList(), isSearching = false, searchedTerm = null, error = r.error.userMessage()) }
            }
        }
    }
}
