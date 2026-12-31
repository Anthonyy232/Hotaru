package com.anthonyla.hotaru.application.library

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.onFailure
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.ports.EpisodeListing
import com.anthonyla.hotaru.application.ports.ItemQuery
import com.anthonyla.hotaru.application.ports.LibraryGateway
import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.Page
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.Connectivity
import com.anthonyla.hotaru.application.session.Loader
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.Series
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface HomeRow {
    val items: List<MediaItem>

    data class Resume(override val items: List<MediaItem>) : HomeRow

    data class NextUp(override val items: List<MediaItem>) : HomeRow

    data class Latest(val view: LibraryView, override val items: List<MediaItem>) : HomeRow
}

private const val HOME_ROW_LIMIT = 20
private const val LATEST_ROW_LIMIT = 16
private const val SIMILAR_LIMIT = 12
private const val SEARCH_LIMIT = 40
private const val FOLDER_PAGE_SIZE = 500
private const val PAGE_SIZE = 60
private const val FULL_SERIES_LIMIT = 60
private const val MIN_SEARCH_LENGTH = 2

@Singleton
class LibraryViews
@Inject
constructor(private val sessions: SessionManager, connectivity: Connectivity, scope: CoroutineScope) {
    private data class SessionViews(
        val session: ActiveSession,
        val loader: Loader<List<LibraryView>>,
        val views: List<LibraryView> = emptyList(),
    )

    private val current = MutableStateFlow<SessionViews?>(null)
    private val binding = combine(sessions.active, current, ::Pair)

    val views: Flow<List<LibraryView>> = binding.map { (active, state) ->
        state?.takeIf { it.session === active }?.views.orEmpty()
    }

    init {
        scope.launch {
            sessions.active.collectLatest { active ->
                if (active == null) {
                    current.value = null
                    return@collectLatest
                }
                coroutineScope {
                    val loader =
                        Loader(
                            this,
                            connectivity,
                            onResult = { result ->
                                result.onSuccess { views -> current.update { it?.copy(views = views) } }
                            },
                        ) {
                            active.connection.library.views()
                        }
                    current.value = SessionViews(active, loader)
                    loader.load()
                    awaitCancellation()
                }
            }
        }
    }

    suspend fun get(active: ActiveSession): Outcome<List<LibraryView>> {
        val (_, state) = binding.first { (session, state) -> session !== active || state?.session === active }
        if (sessions.active.value !== active) return AppError.Unauthorized.failure()
        return checkNotNull(state).loader.awaitFresh().flatMap {
            current.value?.takeIf { sessions.active.value === active && it.session === active }?.views?.success()
                ?: AppError.Unauthorized.failure()
        }
    }

    internal fun libraryChanged(active: ActiveSession) {
        current.value?.takeIf { it.session === active }?.loader?.refresh()
    }
}

class LoadHome
@Inject
constructor(
    private val sessions: SessionManager,
    private val libraryViews: LibraryViews,
    private val connectivity: Connectivity,
) {
    suspend operator fun invoke(): Outcome<List<HomeRow>> = sessions.withSession { active ->
        val library = active.connection.library
        coroutineScope {
            val reconnects = connectivity.reconnects.value
            val wasOnline = connectivity.isOnline.value
            val views = async { libraryViews.get(active) }
            fun earlyRow(request: suspend () -> Outcome<HomeRow>) = async {
                val row = request()
                if (row !is Outcome.Failure || row.error !is AppError.Network) return@async row
                if (views.await() is Outcome.Failure) return@async row
                if (connectivity.isOnline.value && (!wasOnline || reconnects != connectivity.reconnects.value))
                    request()
                else row
            }

            val resume = earlyRow { library.resume(HOME_ROW_LIMIT).map(HomeRow::Resume) }
            val nextUp = earlyRow { library.nextUp(HOME_ROW_LIMIT).map(HomeRow::NextUp) }
            views
                .await()
                .onFailure {
                    resume.cancel()
                    nextUp.cancel()
                }
                .flatMap { libraries ->
                    val latest =
                        libraries
                            .filter { it.collectionType.isVideo }
                            .map { view ->
                                async { library.latest(view.id, LATEST_ROW_LIMIT).map { HomeRow.Latest(view, it) } }
                            }

                    val rows = (listOf(resume, nextUp) + latest).awaitAll()
                    val failures = rows.filterIsInstance<Outcome.Failure>()
                    if (failures.size == rows.size) failures.first()
                    else rows.mapNotNull { it.getOrNull() }.filter { it.items.isNotEmpty() }.success()
                }
        }
    }
}

class BrowseView @Inject constructor(private val sessions: SessionManager) {
    suspend fun refresh(ids: List<ItemId>) = sessions.withSession { it.connection.library.itemsInOrder(ids) }

    suspend operator fun invoke(
        view: LibraryView,
        sort: LibrarySort,
        unplayedOnly: Boolean,
        favoritesOnly: Boolean,
        startIndex: Int,
    ): Outcome<Page<MediaItem>> {
        val kinds = view.collectionType.browseKinds
        val query =
            ItemQuery(
                parentId = view.id,
                kinds = kinds,
                isRecursive = kinds.isNotEmpty(),
                isPlayed = if (unplayedOnly) false else null,
                isFavorite = if (favoritesOnly) true else null,
                sort = sort,
                startIndex = startIndex,
                limit = PAGE_SIZE,
            )
        return sessions.withSession { it.connection.library.items(query) }
    }
}

data class ItemDetail(
    val item: MediaItem,
    val children: List<MediaItem>,
    val episodes: List<Episode>,
    val similar: List<MediaItem>,
    val unloadedSeasons: Set<ItemId>,
    val seasonError: AppError?,
)

class LoadItemDetail @Inject constructor(private val sessions: SessionManager, private val cache: ItemCache) {
    // List responses omit detail fields such as people and must stay out of the cache.
    private suspend fun fullItem(active: ActiveSession, id: ItemId): Outcome<MediaItem> {
        return cache.getOrLoad(active.server.id, active.account.userId, id) {
            active.connection.library.item(id).onSuccess {
                if (sessions.active.value !== active) return@getOrLoad AppError.Unauthorized.failure()
            }
        }
    }

    private fun Series.listing(): EpisodeListing =
        if ((seasonCount ?: 0) > 1 && (episodeCount ?: 0) > FULL_SERIES_LIMIT) EpisodeListing.Index
        else EpisodeListing.Full

    private suspend fun LibraryGateway.folderChildren(folder: MediaItem): Outcome<List<MediaItem>> {
        val children = mutableListOf<MediaItem>()
        while (true) {
            val query =
                ItemQuery(
                    parentId = folder.id,
                    isRecursive = false,
                    startIndex = children.size,
                    limit = FOLDER_PAGE_SIZE,
                )
            val page =
                when (val result = items(query)) {
                    is Outcome.Success -> result.value
                    is Outcome.Failure -> return result
                }
            children += page.items
            if (children.size >= page.totalCount) {
                return if (folder.kind == ItemKind.Folder) children.distinctBy { it.id }.success()
                else children.success()
            }
            if (page.items.isEmpty()) return AppError.Network("Incomplete folder contents").failure()
        }
    }

    suspend fun seasonDetails(seriesId: ItemId, seasonId: ItemId): Outcome<List<Episode>> = sessions.withSession {
        it.connection.library.episodes(seriesId, EpisodeListing.SeasonDetails(seasonId))
    }

    suspend operator fun invoke(id: ItemId): Outcome<ItemDetail> = sessions.withSession { active ->
        fullItem(active, id).flatMap { item ->
            val library = active.connection.library
            coroutineScope {
                val listing = (item as? Series)?.listing()
                val episodes = async {
                    if (listing == null) emptyList<Episode>().success() else library.episodes(item.id, listing)
                }
                val similar = async {
                    if (item.kind == ItemKind.Movie || item.kind == ItemKind.Series)
                        library.similar(item.id, SIMILAR_LIMIT).getOrNull().orEmpty()
                    else emptyList()
                }
                val children =
                    when {
                        !item.isFolder -> emptyList<MediaItem>().success()
                        item is Series -> library.seasons(item.id)
                        else -> library.folderChildren(item)
                    }
                if (children is Outcome.Failure && item !is Series) return@coroutineScope children
                val queue =
                    when (val result = episodes.await()) {
                        is Outcome.Success -> result.value
                        is Outcome.Failure -> return@coroutineScope result
                    }
                ItemDetail(
                        item = item,
                        children = children.getOrNull().orEmpty(),
                        seasonError = (children as? Outcome.Failure)?.error,
                        episodes = queue,
                        similar = similar.await(),
                        unloadedSeasons =
                            if (listing == EpisodeListing.Index) queue.mapNotNullTo(mutableSetOf()) { it.seasonId }
                            else emptySet(),
                    )
                    .success()
            }
        }
    }
}

class Search @Inject constructor(private val sessions: SessionManager) {
    suspend operator fun invoke(term: String): Outcome<List<MediaItem>> = sessions.withSession {
        it.connection.library.search(term, SEARCH_LIMIT)
    }

    companion object {
        fun term(query: String): String? = query.trim().takeIf { it.length >= MIN_SEARCH_LENGTH }
    }
}
