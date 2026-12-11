package com.anthonyla.hotaru.application.library

import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.ItemQuery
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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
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
private const val FOLDER_CHILDREN_LIMIT = 500
private const val PAGE_SIZE = 60
private const val MIN_SEARCH_LENGTH = 2

@Singleton
class LibraryViews @Inject constructor(sessions: SessionManager, connectivity: Connectivity, scope: CoroutineScope) {
    private class SessionViews(val session: ActiveSession, val loader: Loader<List<LibraryView>>)

    private val fetched = MutableStateFlow<Pair<ActiveSession, List<LibraryView>>?>(null)
    @Volatile private var current: SessionViews? = null

    val views: Flow<List<LibraryView>> = combine(sessions.active, fetched) { active, fetched ->
        fetched?.takeIf { it.first === active }?.second.orEmpty()
    }

    init {
        scope.launch {
            sessions.active.collectLatest { active ->
                if (active == null) return@collectLatest
                coroutineScope {
                    val loader = Loader(this, connectivity, onResult = { r -> r.onSuccess { fetched.value = active to it } }) { active.connection.library.views() }
                    current = SessionViews(active, loader)
                    loader.load()
                    awaitCancellation()
                }
            }
        }
    }

    suspend fun get(active: ActiveSession): Outcome<List<LibraryView>> = loaderOf(active)?.fresh() ?: active.connection.library.views()

    internal fun libraryChanged(active: ActiveSession) {
        loaderOf(active)?.refresh()
    }

    private fun loaderOf(active: ActiveSession) = current?.takeIf { it.session === active }?.loader
}

class LoadHome @Inject constructor(private val sessions: SessionManager, private val libraryViews: LibraryViews) {
    suspend operator fun invoke(): Outcome<List<HomeRow>> = sessions.withSession { active ->
        val library = active.connection.library
        libraryViews.get(active).flatMap { views ->
            coroutineScope {
                val resume = async { library.resume(HOME_ROW_LIMIT).map(HomeRow::Resume) }
                val nextUp = async { library.nextUp(HOME_ROW_LIMIT).map(HomeRow::NextUp) }
                val latest = views.filter { it.collectionType.isVideo }
                    .map { view -> async { library.latest(view.id, LATEST_ROW_LIMIT).map { HomeRow.Latest(view, it) } } }

                val rows = (listOf(resume, nextUp) + latest).awaitAll()
                val failures = rows.filterIsInstance<Outcome.Failure>()
                if (failures.size == rows.size) failures.first()
                else rows.mapNotNull { it.getOrNull() }.filter { it.items.isNotEmpty() }.success()
            }
        }
    }
}

class BrowseView @Inject constructor(private val sessions: SessionManager) {
    suspend operator fun invoke(view: LibraryView, sort: LibrarySort, unplayedOnly: Boolean, favoritesOnly: Boolean, startIndex: Int): Outcome<Page<MediaItem>> {
        val kinds = view.collectionType.browseKinds
        val query = ItemQuery(
            parentId = view.id, kinds = kinds, isRecursive = kinds.isNotEmpty(),
            isPlayed = if (unplayedOnly) false else null,
            isFavorite = if (favoritesOnly) true else null,
            sort = sort, startIndex = startIndex, limit = PAGE_SIZE,
        )
        return sessions.withSession { it.connection.library.items(query) }
    }
}

/** Only this full fetch fills the cache: list endpoints return partial items (no people, at most overview and genres). */
class GetItem @Inject constructor(private val sessions: SessionManager, private val cache: ItemCache) {
    suspend operator fun invoke(id: ItemId): Outcome<MediaItem> = sessions.withSession { active ->
        val serverId = active.server.id
        val userId = active.account.userId
        cache.get(serverId, userId, id)?.let { return it.success() }
        active.connection.library.item(id).onSuccess { cache.put(serverId, userId, it) }
    }
}

data class ItemDetail(
    val item: MediaItem,
    val children: List<MediaItem>,
    val episodes: List<Episode>,
    val similar: List<MediaItem>,
)

class LoadItemDetail @Inject constructor(private val sessions: SessionManager, private val getItem: GetItem) {
    suspend operator fun invoke(id: ItemId): Outcome<ItemDetail> = getItem(id).flatMap { item ->
        sessions.withSession { active ->
            val library = active.connection.library
            coroutineScope {
                val children = async {
                    when {
                        !item.isFolder -> emptyList()
                        item is Series -> library.seasons(item.id).getOrNull().orEmpty()
                        else -> library.items(ItemQuery(parentId = item.id, isRecursive = false, limit = FOLDER_CHILDREN_LIMIT)).getOrNull()?.items.orEmpty()
                    }
                }
                val episodes = async { if (item is Series) library.episodes(item.id).getOrNull().orEmpty() else emptyList() }
                val similar = async {
                    if (item.kind == ItemKind.Movie || item.kind == ItemKind.Series) library.similar(item.id, SIMILAR_LIMIT).getOrNull().orEmpty() else emptyList()
                }
                ItemDetail(
                    item = item,
                    children = children.await(),
                    episodes = episodes.await(),
                    similar = similar.await(),
                ).success()
            }
        }
    }
}

class Search @Inject constructor(private val sessions: SessionManager) {
    suspend operator fun invoke(term: String): Outcome<List<MediaItem>> = sessions.withSession { it.connection.library.search(term, SEARCH_LIMIT) }

    companion object {
        fun term(query: String): String? = query.trim().takeIf { it.length >= MIN_SEARCH_LENGTH }
    }
}
