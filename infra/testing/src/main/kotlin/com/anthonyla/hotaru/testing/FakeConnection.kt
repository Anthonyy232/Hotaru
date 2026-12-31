package com.anthonyla.hotaru.testing

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
import com.anthonyla.hotaru.application.map
import com.anthonyla.hotaru.application.ports.AccountGateway
import com.anthonyla.hotaru.application.ports.EpisodeListing
import com.anthonyla.hotaru.application.ports.ImageUrlResolver
import com.anthonyla.hotaru.application.ports.ItemQuery
import com.anthonyla.hotaru.application.ports.ItemTimeline
import com.anthonyla.hotaru.application.ports.LibraryGateway
import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.Page
import com.anthonyla.hotaru.application.ports.PlaybackGateway
import com.anthonyla.hotaru.application.ports.PlaybackInfoRequest
import com.anthonyla.hotaru.application.ports.PlaybackInfoResult
import com.anthonyla.hotaru.application.ports.PlaybackReport
import com.anthonyla.hotaru.application.ports.PublicServer
import com.anthonyla.hotaru.application.ports.PublicUser
import com.anthonyla.hotaru.application.ports.QuickConnectCode
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.application.ports.RealtimeGateway
import com.anthonyla.hotaru.application.ports.ServerConnection
import com.anthonyla.hotaru.application.ports.ServerConnectionFactory
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.application.ports.UserDataGateway
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Chapter
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.ImageSet
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSegmentKind
import com.anthonyla.hotaru.domain.MediaSource
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.OpaqueUrl
import com.anthonyla.hotaru.domain.PlaySessionId
import com.anthonyla.hotaru.domain.Season
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.ServerInfo
import com.anthonyla.hotaru.domain.ServerVersion
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.UserId
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.domain.withUserData
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.yield

class FakeServer {
    var id = ServerId("fake-server")
    val name = "Fake Jellyfin"
    var version = ServerVersion(12, 2, 0)
    val items: MutableMap<ItemId, MediaItem> = Fixtures.all.associateBy { it.id }.toMutableMap()
    val parents: MutableMap<ItemId, ItemId> = Fixtures.parents.toMutableMap()
    val users =
        listOf(
            PublicUser(UserId("user-quest"), "Quest", avatarUrl = null),
            PublicUser(UserId("user-guest"), "Guest", avatarUrl = null),
        )
    val passwords = mapOf("Quest" to "quest", "Guest" to "guest")
    var beforeQuickConnectResponse: suspend () -> Unit = {}
    var beforeCurrentUserResponse: suspend () -> Unit = {}
    var quickConnectState: Outcome<QuickConnectState> = QuickConnectState.Pending.success()
    val validTokens = mutableSetOf<String>()
    val reports = mutableListOf<Pair<String, PlaybackReport>>()
    val pings = mutableListOf<PlaySessionId>()
    var capabilityPosts = 0
    val events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 32)
    var supportsDirectPlay = true
    var playbackInfo: (MediaItem) -> PlaybackInfoResult = { item ->
        PlaybackInfoResult.Playable(
            listOf(Fixtures.source(item, directPlay = supportsDirectPlay)),
            PlaySessionId("ps-${item.id.value}"),
        )
    }
    var isOffline = false
    var isNextUpFailing = false
    var nextUpRequests = 0
    val playbackInfoRequests = mutableListOf<PlaybackInfoRequest>()
    val lastPlaybackInfo: PlaybackInfoRequest?
        get() = playbackInfoRequests.lastOrNull()

    var views: suspend () -> List<LibraryView> = { Fixtures.views }
    var playbackInfoDelay = Duration.ZERO
    var episodeListingFailing = false
    var seasonsFailing = false
    var seasonDetailsFailing = false
    var episodesDelay = Duration.ZERO
    val episodeRequests = mutableListOf<EpisodeListing>()
    val itemBatches = mutableListOf<List<ItemId>>()
    var deliverPage: suspend (ItemQuery, Page<MediaItem>) -> Page<MediaItem> = { _, page -> page }
    var beforeItemsResponse: suspend () -> Unit = {}
    var itemDelay = Duration.ZERO
    var searchDelay = Duration.ZERO
    var probeDelay: (baseUrl: String) -> Duration = { Duration.ZERO }
    var probeError: (baseUrl: String) -> AppError? = { if ("fake" in it) null else AppError.Network("unreachable $it") }
    val segments =
        Fixtures.episodes.associateTo(mutableMapOf()) {
            it.id to listOf(MediaSegment(MediaSegmentKind.Intro, 30.seconds.ticks, 90.seconds.ticks))
        }

    private var nextToken = 0

    fun token(user: PublicUser): String = "tok-${user.id.value}-${nextToken++}".also { validTokens += it }

    fun updateUserData(id: ItemId, transform: (UserData) -> UserData): UserData {
        val item = items[id] ?: fail(AppError.NotFound)
        val data = transform(item.userData ?: UserData())
        items[id] = item.withUserData(data)
        return data
    }

    fun userData(id: ItemId): UserData = (items[id] ?: fail(AppError.NotFound)).userData ?: UserData()

    fun stopped(report: PlaybackReport) {
        val runtime = items[report.itemId]?.runtime ?: return
        val watched = report.position.fractionOf(runtime)
        updateUserData(report.itemId) {
            when {
                watched >= MAX_RESUME_FRACTION -> it.copy(isPlayed = true, resumePosition = null)
                watched < MIN_RESUME_FRACTION -> it.copy(resumePosition = null)
                else -> it.copy(resumePosition = report.position)
            }
        }
    }
}

private const val MIN_RESUME_FRACTION = 0.05
private const val MAX_RESUME_FRACTION = 0.9

class FakeServerConnectionFactory : ServerConnectionFactory {
    val server = FakeServer()
    val authenticatedAddresses = mutableListOf<String>()
    var candidates: (String) -> List<String> = { listOf(it) }

    override fun addressCandidates(input: String): List<String> = candidates(input)

    override fun publicServer(baseUrl: String): PublicServer = FakePublicServer(server, baseUrl)

    override fun connect(baseUrl: String, session: Session): ServerConnection =
        FakeServerConnection(server, baseUrl, session).also { authenticatedAddresses += baseUrl }
}

private class FakeError(val error: AppError) : Exception()

private fun fail(error: AppError): Nothing = throw FakeError(error)

private inline fun <T> FakeServer.call(block: () -> T): Outcome<T> {
    if (isOffline) return AppError.Network("fake offline").failure()
    return try {
        block().success()
    } catch (e: FakeError) {
        e.error.failure()
    }
}

private class FakePublicServer(private val fake: FakeServer, private val baseUrl: String) : PublicServer {
    private fun session(user: PublicUser) = Session(Account(fake.id, user.id, user.name), fake.token(user))

    override suspend fun info(): Outcome<ServerInfo> {
        delay(fake.probeDelay(baseUrl))
        return fake.call {
            fake.probeError(baseUrl)?.let(::fail)
            ServerInfo(fake.id, fake.name, fake.version)
        }
    }

    override suspend fun users(): Outcome<List<PublicUser>> = fake.call { fake.users }

    override suspend fun authenticateByName(username: String, password: String): Outcome<Session> = fake.call {
        val user = fake.users.firstOrNull { it.name.equals(username, ignoreCase = true) } ?: fail(AppError.Unauthorized)
        if (fake.passwords[user.name] != password) fail(AppError.Unauthorized)
        session(user)
    }

    override suspend fun quickConnectEnabled(): Outcome<Boolean> = fake.call { true }

    override suspend fun quickConnectInitiate(): Outcome<QuickConnectCode> = fake.call {
        QuickConnectCode("secret-1", "123456")
    }

    override suspend fun quickConnectState(secret: String): Outcome<QuickConnectState> =
        fake.call { fake.quickConnectState }.flatMap { it }

    override suspend fun authenticateWithQuickConnect(secret: String): Outcome<Session> =
        fake.call { session(fake.users.first()) }.also { fake.beforeQuickConnectResponse() }
}

private class FakeServerConnection(
    private val fake: FakeServer,
    private val baseUrl: String,
    private val session: Session,
) : ServerConnection {

    private inline fun <T> authed(block: () -> T): Outcome<T> = fake.call {
        if (session.accessToken !in fake.validTokens) fail(AppError.Unauthorized)
        block()
    }

    override val account: AccountGateway =
        object : AccountGateway {
            override suspend fun currentUser(): Outcome<Account> {
                yield()
                return authed { session.account }.also { fake.beforeCurrentUserResponse() }
            }

            override suspend fun logout(): Outcome<Unit> {
                yield()
                return fake.call { fake.validTokens -= session.accessToken }
            }
        }

    override val library: LibraryGateway =
        object : LibraryGateway {
            override suspend fun views(): Outcome<List<LibraryView>> = authed { fake.views() }

            override suspend fun items(query: ItemQuery): Outcome<Page<MediaItem>> = authed {
                var list =
                    fake.items.values.asSequence().filter {
                        if (query.isRecursive) ancestorOf(it, query.parentId) else fake.parents[it.id] == query.parentId
                    }
                if (query.kinds.isNotEmpty()) list = list.filter { it.kind in query.kinds }
                query.isFavorite?.let { fav -> list = list.filter { it.isFavorite == fav } }
                query.isPlayed?.let { p -> list = list.filter { it.isPlayed == p } }
                val sorted =
                    when (query.sort) {
                        LibrarySort.Name -> list.sortedBy { it.name }.toList()
                        LibrarySort.NewestAddedFirst -> list.toList().asReversed()
                        LibrarySort.NewestReleaseFirst -> list.sortedByDescending { it.productionYear }.toList()
                    }
                fake.deliverPage(query, Page(sorted.drop(query.startIndex).take(query.limit), sorted.size))
            }

            override suspend fun itemsInOrder(ids: List<ItemId>): Outcome<List<MediaItem>> = authed {
                fake.itemBatches += ids
                delay(fake.itemDelay)
                ids.mapNotNull { fake.items[it] }.also { fake.beforeItemsResponse() }
            }

            override suspend fun item(id: ItemId): Outcome<MediaItem> = authed {
                delay(fake.itemDelay)
                fake.items[id] ?: fail(AppError.NotFound)
            }

            override suspend fun resume(limit: Int): Outcome<List<MediaItem>> = authed {
                fake.items.values.filter { it.userData?.resumePosition != null }.take(limit)
            }

            override suspend fun nextUp(limit: Int): Outcome<List<MediaItem>> = authed {
                fake.nextUpRequests++
                if (fake.isNextUpFailing) fail(AppError.Network("fake next up"))
                fake.items.values
                    .filterIsInstance<Episode>()
                    .filterNot { it.isPlayed }
                    .sortedBy { it.indexNumber }
                    .take(1)
            }

            override suspend fun latest(viewId: ItemId, limit: Int): Outcome<List<MediaItem>> = authed {
                fake.items.values.filter { fake.parents[it.id] == viewId }.take(limit)
            }

            override suspend fun seasons(seriesId: ItemId): Outcome<List<MediaItem>> = authed {
                if (fake.seasonsFailing) fail(AppError.Network("fake seasons"))
                fake.items.values.filterIsInstance<Season>().filter { fake.parents[it.id] == seriesId }
            }

            override suspend fun episodes(seriesId: ItemId, listing: EpisodeListing): Outcome<List<Episode>> = authed {
                fake.episodeRequests += listing
                if (listing !is EpisodeListing.SeasonDetails && fake.episodeListingFailing)
                    fail(AppError.Network("fake episodes"))
                if (listing is EpisodeListing.SeasonDetails && fake.seasonDetailsFailing)
                    fail(AppError.Network("fake season"))
                delay(fake.episodesDelay)
                val episodes =
                    fake.items.values
                        .filterIsInstance<Episode>()
                        .filter { it.seriesId == seriesId }
                        .sortedWith(compareBy({ it.parentIndexNumber }, { it.indexNumber }))
                when (listing) {
                    EpisodeListing.Full -> episodes
                    EpisodeListing.Index -> episodes.map { it.copy(overview = null, images = ImageSet()) }
                    is EpisodeListing.SeasonDetails ->
                        episodes.filter { it.seasonId == listing.seasonId }.map { it.copy(userData = null) }
                }
            }

            override suspend fun nextEpisode(seriesId: ItemId, currentId: ItemId) =
                episodes(seriesId, EpisodeListing.Full).map { episodes ->
                    val index = episodes.indexOfFirst { it.id == currentId }
                    if (index < 0) null else episodes.getOrNull(index + 1)
                }

            override suspend fun similar(itemId: ItemId, limit: Int): Outcome<List<MediaItem>> = authed {
                fake.items.values.filter { it.id != itemId && it.kind == ItemKind.Movie }.take(limit)
            }

            override suspend fun search(term: String, limit: Int): Outcome<List<MediaItem>> = authed {
                delay(fake.searchDelay)
                fake.items.values.filter { it.name.contains(term, ignoreCase = true) }.take(limit)
            }

            private fun ancestorOf(item: MediaItem, ancestor: ItemId): Boolean =
                generateSequence(fake.parents[item.id]) { fake.parents[it] }.any { it == ancestor }
        }

    override val userData: UserDataGateway =
        object : UserDataGateway {
            override suspend fun get(id: ItemId): Outcome<UserData> = authed { fake.userData(id) }

            override suspend fun setFavorite(id: ItemId, favorite: Boolean): Outcome<UserData> = authed {
                fake.updateUserData(id) { it.copy(isFavorite = favorite) }
            }

            override suspend fun setPlayed(id: ItemId, played: Boolean): Outcome<UserData> = authed {
                fake.updateUserData(id) { it.copy(isPlayed = played, resumePosition = null) }
            }
        }

    override val playback: PlaybackGateway =
        object : PlaybackGateway {
            override suspend fun playbackInfo(request: PlaybackInfoRequest): Outcome<PlaybackInfoResult> = authed {
                delay(fake.playbackInfoDelay)
                fake.playbackInfoRequests += request
                fake.playbackInfo(fake.items[request.itemId] ?: fail(AppError.NotFound))
            }

            override fun directPlayUrl(itemId: ItemId, source: MediaSource): OpaqueUrl =
                OpaqueUrl(
                    "$baseUrl/Videos/${itemId.value}/stream?static=true&mediaSourceId=${source.id.value}&tag=${source.eTag}"
                )

            override fun resolveServerUrl(url: OpaqueUrl): OpaqueUrl = OpaqueUrl(baseUrl + url.value)

            override suspend fun reportStart(report: PlaybackReport): Outcome<Unit> = authed {
                fake.reports += "start" to report
            }

            override suspend fun reportProgress(report: PlaybackReport): Outcome<Unit> = authed {
                fake.reports += "progress" to report
            }

            override suspend fun reportStopped(report: PlaybackReport): Outcome<Unit> = authed {
                fake.reports += "stopped" to report
                fake.stopped(report)
            }

            override suspend fun ping(playSessionId: PlaySessionId): Outcome<Unit> = authed {
                fake.pings += playSessionId
            }

            override fun mediaRequestHeaders(): Map<String, String> =
                mapOf("Authorization" to "MediaBrowser Token=\"${session.accessToken}\"")

            override suspend fun timeline(itemId: ItemId, sourceId: MediaSourceId): Outcome<ItemTimeline> = authed {
                ItemTimeline(
                    (0 until 5).map { i -> Chapter("Chapter ${i + 1}", (i * 20).minutes.ticks) },
                    trickplay = null,
                )
            }

            override suspend fun segments(itemId: ItemId): Outcome<List<MediaSegment>> = authed {
                fake.segments[itemId].orEmpty()
            }
        }

    override val realtime: RealtimeGateway =
        object : RealtimeGateway {
            override val events: Flow<ServerEvent>
                get() = fake.events

            override suspend fun postCapabilities(): Outcome<Unit> = authed { fake.capabilityPosts++ }
        }

    override val images: ImageUrlResolver = ImageUrlResolver { ref, _ ->
        "$baseUrl/Items/${ref.itemId.value}/Images/${ref.type}?tag=${ref.tag}"
    }
}
