package com.anthonyla.hotaru.application.session

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.ports.AccountGateway
import com.anthonyla.hotaru.application.ports.EpisodeListing
import com.anthonyla.hotaru.application.ports.ImageUrlResolver
import com.anthonyla.hotaru.application.ports.ItemQuery
import com.anthonyla.hotaru.application.ports.LibraryGateway
import com.anthonyla.hotaru.application.ports.PlaybackGateway
import com.anthonyla.hotaru.application.ports.PlaybackInfoRequest
import com.anthonyla.hotaru.application.ports.PlaybackReport
import com.anthonyla.hotaru.application.ports.RealtimeGateway
import com.anthonyla.hotaru.application.ports.ServerConnection
import com.anthonyla.hotaru.application.ports.UserDataGateway
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaSource
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.OpaqueUrl
import com.anthonyla.hotaru.domain.PlaySessionId
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class SessionConnection(
    initial: ServerConnection?,
    private val connect: suspend () -> Outcome<ServerConnection>,
    private val onUnauthorized: suspend () -> Unit,
) : ServerConnection {
    private val verified = MutableStateFlow(initial)
    private val verifying = Mutex()
    val isConnected: Boolean
        get() = verified.value != null

    @Volatile private var lastFailure: Outcome.Failure? = null

    private suspend fun ready(): Outcome<ServerConnection> {
        verified.value?.let {
            return it.success()
        }
        val previous = lastFailure
        return verifying.withLock {
            verified.value?.let {
                return it.success()
            }
            lastFailure
                ?.takeIf { it !== previous }
                ?.let {
                    return it
                }
            connect().also {
                when (it) {
                    is Outcome.Success -> verified.value = it.value
                    is Outcome.Failure -> lastFailure = it
                }
            }
        }
    }

    override val account =
        object : AccountGateway {
            override suspend fun currentUser() = request { it.account.currentUser() }

            override suspend fun logout() = request { it.account.logout() }
        }

    override val library =
        object : LibraryGateway {
            override suspend fun views() = request { it.library.views() }

            override suspend fun items(query: ItemQuery) = request { it.library.items(query) }

            override suspend fun itemsInOrder(ids: List<ItemId>) = request { it.library.itemsInOrder(ids) }

            override suspend fun item(id: ItemId) = request { it.library.item(id) }

            override suspend fun resume(limit: Int) = request { it.library.resume(limit) }

            override suspend fun nextUp(limit: Int) = request { it.library.nextUp(limit) }

            override suspend fun latest(viewId: ItemId, limit: Int) = request { it.library.latest(viewId, limit) }

            override suspend fun seasons(seriesId: ItemId) = request { it.library.seasons(seriesId) }

            override suspend fun episodes(seriesId: ItemId, listing: EpisodeListing) = request {
                it.library.episodes(seriesId, listing)
            }

            override suspend fun nextEpisode(seriesId: ItemId, currentId: ItemId) = request {
                it.library.nextEpisode(seriesId, currentId)
            }

            override suspend fun similar(itemId: ItemId, limit: Int) = request { it.library.similar(itemId, limit) }

            override suspend fun search(term: String, limit: Int) = request { it.library.search(term, limit) }
        }

    override val userData =
        object : UserDataGateway {
            override suspend fun get(id: ItemId) = request { it.userData.get(id) }

            override suspend fun setFavorite(id: ItemId, favorite: Boolean) = request {
                it.userData.setFavorite(id, favorite)
            }

            override suspend fun setPlayed(id: ItemId, played: Boolean) = request { it.userData.setPlayed(id, played) }
        }

    override val playback =
        object : PlaybackGateway {
            override suspend fun playbackInfo(request: PlaybackInfoRequest) = request {
                it.playback.playbackInfo(request)
            }

            override suspend fun reportStart(report: PlaybackReport) = request { it.playback.reportStart(report) }

            override suspend fun reportProgress(report: PlaybackReport) = request { it.playback.reportProgress(report) }

            override suspend fun reportStopped(report: PlaybackReport) = request { it.playback.reportStopped(report) }

            override suspend fun ping(playSessionId: PlaySessionId) = request { it.playback.ping(playSessionId) }

            override suspend fun timeline(itemId: ItemId, sourceId: MediaSourceId) = request {
                it.playback.timeline(itemId, sourceId)
            }

            override suspend fun segments(itemId: ItemId) = request { it.playback.segments(itemId) }

            override fun directPlayUrl(itemId: ItemId, source: MediaSource) =
                checkNotNull(verified.value).playback.directPlayUrl(itemId, source)

            override fun resolveServerUrl(url: OpaqueUrl) = checkNotNull(verified.value).playback.resolveServerUrl(url)

            override fun mediaRequestHeaders() = verified.value?.playback?.mediaRequestHeaders().orEmpty()
        }

    override val realtime =
        object : RealtimeGateway {
            override val events = flow {
                var wait = 1.seconds
                while (!isConnected) {
                    val result = ready()
                    if (result !is Outcome.Failure) break
                    if (result.error == AppError.ServerChanged || result.error == AppError.Unauthorized) return@flow
                    if (result.error !is AppError.Network) break
                    withTimeoutOrNull(wait) { verified.filterNotNull().first() }
                    wait = (wait * 2).coerceAtMost(30.seconds)
                }
                emitAll(verified.filterNotNull().first().realtime.events)
            }

            override suspend fun postCapabilities() = request { it.realtime.postCapabilities() }
        }

    override val images = ImageUrlResolver { ref, spec -> verified.value?.images?.url(ref, spec).orEmpty() }

    private suspend fun <T> request(block: suspend (ServerConnection) -> Outcome<T>): Outcome<T> =
        ready().flatMap { connection ->
            block(connection).also { if (it is Outcome.Failure && it.error is AppError.Unauthorized) onUnauthorized() }
        }
}
