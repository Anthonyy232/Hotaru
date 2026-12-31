package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.flatMap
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
import com.anthonyla.hotaru.application.ports.PlaybackRefusal
import com.anthonyla.hotaru.application.ports.PlaybackReport
import com.anthonyla.hotaru.application.ports.PublicServer
import com.anthonyla.hotaru.application.ports.PublicUser
import com.anthonyla.hotaru.application.ports.QuickConnectCode
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.application.ports.UserDataGateway
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.ImageRef
import com.anthonyla.hotaru.domain.ImageSpec
import com.anthonyla.hotaru.domain.ImageType
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.LibraryView
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.MediaSegment
import com.anthonyla.hotaru.domain.MediaSource
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.OpaqueUrl
import com.anthonyla.hotaru.domain.PlayMethod
import com.anthonyla.hotaru.domain.PlaySessionId
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.ServerInfo
import com.anthonyla.hotaru.domain.ServerVersion
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.Trickplay
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.infra.jellyfin.Mappers.userId
import com.anthonyla.hotaru.infra.jellyfin.Mappers.uuid
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.authenticationApi
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.mediaSegmentApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.api.client.extensions.showApi
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.api.client.extensions.trickPlayApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.api.client.extensions.userDataApi
import org.jellyfin.sdk.api.client.extensions.userViewApi
import org.jellyfin.sdk.api.client.extensions.videoApi
import org.jellyfin.sdk.api.client.util.AuthorizationHeaderBuilder
import org.jellyfin.sdk.model.api.AuthenticateUserByName
import org.jellyfin.sdk.model.api.AuthenticationResult
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ImageFormat
import org.jellyfin.sdk.model.api.ImageType as SdkImageType
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.PlayMethod as SdkPlayMethod
import org.jellyfin.sdk.model.api.PlaybackErrorCode
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.jellyfin.sdk.model.api.QuickConnectDto
import org.jellyfin.sdk.model.api.RepeatMode
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import org.jellyfin.sdk.model.api.request.GetEpisodesRequest
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.api.request.GetLatestMediaRequest
import org.jellyfin.sdk.model.api.request.GetNextUpRequest
import org.jellyfin.sdk.model.api.request.GetResumeItemsRequest
import org.jellyfin.sdk.model.api.request.GetSeasonsRequest
import org.jellyfin.sdk.model.api.request.GetSimilarItemsRequest

private const val IMAGE_QUALITY = 88
private const val IMAGE_TYPE_LIMIT = 1
private const val PREVIEW_WIDTH = 320

private val HOME_FIELDS = listOf(ItemFields.OVERVIEW, ItemFields.GENRES)
private val DETAIL_FIELDS =
    HOME_FIELDS +
        listOf(ItemFields.PEOPLE, ItemFields.TAGLINES, ItemFields.CHILD_COUNT, ItemFields.RECURSIVE_ITEM_COUNT)
private val TIMELINE_FIELDS = listOf(ItemFields.CHAPTERS, ItemFields.TRICKPLAY)
private val POSTER = listOf(SdkImageType.PRIMARY)
private val CARD_IMAGES = listOf(SdkImageType.PRIMARY, SdkImageType.THUMB, SdkImageType.BACKDROP)

internal fun serverInfo(info: PublicSystemInfo): Outcome<ServerInfo> {
    val id = info.id?.ifBlank { null }
    val name = info.serverName
    val version = info.version?.let(ServerVersion::parse)
    if (id == null || name == null || version == null) return AppError.NotJellyfin.failure()
    return ServerInfo(ServerId(id), name, version).success()
}

internal fun probeError(e: ApiClientException): AppError =
    if (e is InvalidContentException || e is InvalidStatusException && e.status in 400..499) AppError.NotJellyfin
    else mapSdkError(e)

internal class JellyfinPublicServer(private val api: ApiClient) : PublicServer {
    override suspend fun info(): Outcome<ServerInfo> =
        sdk(::probeError) { api.systemApi.getPublicSystemInfo().content }.flatMap(::serverInfo)

    internal fun session(result: AuthenticationResult): Session {
        val user = checkNotNull(result.user) { "authentication without User" }
        val account =
            Account(
                serverId =
                    ServerId(checkNotNull(result.serverId?.ifBlank { null }) { "authentication without ServerId" }),
                userId = user.id.userId(),
                name = checkNotNull(user.name) { "user without Name" },
            )
        return Session(account, checkNotNull(result.accessToken) { "authentication without AccessToken" })
    }

    override suspend fun users(): Outcome<List<PublicUser>> = sdk {
        api.userApi.getPublicUsers().content.map {
            PublicUser(
                it.id.userId(),
                checkNotNull(it.name) { "user without Name" },
                it.primaryImageTag?.let { tag -> api.imageApi.getUserImageUrl(it.id, tag) },
            )
        }
    }

    override suspend fun authenticateByName(username: String, password: String): Outcome<Session> = sdk {
        session(api.authenticationApi.authenticateUserByName(AuthenticateUserByName(username, password)).content)
    }

    override suspend fun quickConnectEnabled(): Outcome<Boolean> = sdk {
        api.authenticationApi.getQuickConnectEnabled().content
    }

    override suspend fun quickConnectInitiate(): Outcome<QuickConnectCode> = sdk {
        val r = api.authenticationApi.initiateQuickConnect().content
        QuickConnectCode(r.secret, r.code)
    }

    /** The server answers 404 once a code has expired. */
    override suspend fun quickConnectState(secret: String): Outcome<QuickConnectState> =
        when (val r = sdk { api.authenticationApi.getQuickConnectState(secret).content }) {
            is Outcome.Success ->
                Outcome.Success(if (r.value.authenticated) QuickConnectState.Authorized else QuickConnectState.Pending)
            is Outcome.Failure -> if (r.error is AppError.NotFound) Outcome.Success(QuickConnectState.Expired) else r
        }

    override suspend fun authenticateWithQuickConnect(secret: String): Outcome<Session> = sdk {
        session(api.authenticationApi.authenticateWithQuickConnect(QuickConnectDto(secret)).content)
    }
}

internal class JellyfinAccountGateway(private val api: ApiClient, private val session: Session) : AccountGateway {
    override suspend fun currentUser(): Outcome<Account> = sdk {
        session.account.copy(name = checkNotNull(api.userApi.getCurrentUser().content.name) { "user without Name" })
    }

    override suspend fun logout(): Outcome<Unit> = sdk { api.sessionApi.reportSessionEnded() }
}

private suspend fun <T : Any> ApiClient.itemFields(
    id: ItemId,
    fields: List<ItemFields>,
    includeArtworkAndUserData: Boolean,
    transform: (BaseItemDto) -> T,
): Outcome<T> = sdk {
    val uuid = id.uuid()
    libraryApi
        .getItems(
            GetItemsRequest(
                ids = listOf(uuid),
                fields = fields,
                enableTotalRecordCount = false,
                enableUserData = includeArtworkAndUserData,
                enableImages = includeArtworkAndUserData,
                enableImageTypes = CARD_IMAGES.takeIf { includeArtworkAndUserData },
                imageTypeLimit = IMAGE_TYPE_LIMIT,
            )
        )
        .content
        .items
        .firstOrNull { it.id == uuid }
        ?.let(transform)
}
    .flatMap { it?.success() ?: AppError.NotFound.failure() }

internal class JellyfinLibraryGateway(private val api: ApiClient) : LibraryGateway {
    override suspend fun views(): Outcome<List<LibraryView>> = sdk {
        api.userViewApi.getUserViews().content.items.mapNotNull(Mappers::view)
    }

    override suspend fun items(query: ItemQuery): Outcome<Page<MediaItem>> = sdk {
        val (sortBy, sortOrder) =
            when (query.sort) {
                LibrarySort.Name -> listOf(ItemSortBy.SORT_NAME) to listOf(SortOrder.ASCENDING)
                LibrarySort.NewestAddedFirst ->
                    listOf(ItemSortBy.DATE_CREATED, ItemSortBy.SORT_NAME) to
                        listOf(SortOrder.DESCENDING, SortOrder.ASCENDING)
                LibrarySort.NewestReleaseFirst ->
                    listOf(ItemSortBy.PREMIERE_DATE, ItemSortBy.SORT_NAME) to
                        listOf(SortOrder.DESCENDING, SortOrder.ASCENDING)
            }
        val result =
            api.libraryApi
                .getItems(
                    GetItemsRequest(
                        parentId = query.parentId.uuid(),
                        includeItemTypes = query.kinds.map(Mappers::sdkKind).ifEmpty { null },
                        recursive = query.isRecursive,
                        isPlayed = query.isPlayed,
                        isFavorite = query.isFavorite,
                        sortBy = sortBy,
                        sortOrder = sortOrder,
                        startIndex = query.startIndex,
                        limit = query.limit,
                        enableImageTypes =
                            if (query.kinds.isEmpty() || ItemKind.Episode in query.kinds) CARD_IMAGES else POSTER,
                        imageTypeLimit = IMAGE_TYPE_LIMIT,
                    )
                )
                .content
        Page(result.items.map(Mappers::item), result.totalRecordCount)
    }

    override suspend fun itemsInOrder(ids: List<ItemId>): Outcome<List<MediaItem>> = sdk {
        if (ids.isEmpty()) return@sdk emptyList()
        val found =
            api.libraryApi
                .getItems(
                    GetItemsRequest(
                        ids = ids.distinct().map { it.uuid() },
                        enableImages = false,
                        enableTotalRecordCount = false,
                    )
                )
                .content
                .items
                .asSequence()
                .map(Mappers::item)
                .associateBy { it.id }
        ids.mapNotNull(found::get)
    }

    override suspend fun item(id: ItemId): Outcome<MediaItem> =
        api.itemFields(id, DETAIL_FIELDS, includeArtworkAndUserData = true, Mappers::item)

    override suspend fun resume(limit: Int): Outcome<List<MediaItem>> = sdk {
        api.libraryApi
            .getResumeItems(
                GetResumeItemsRequest(
                    limit = limit,
                    fields = HOME_FIELDS,
                    imageTypeLimit = IMAGE_TYPE_LIMIT,
                    enableImageTypes = CARD_IMAGES,
                    enableTotalRecordCount = false,
                    includeItemTypes = ItemKind.playableKinds.map(Mappers::sdkKind),
                )
            )
            .content
            .items
            .map(Mappers::item)
    }

    override suspend fun nextUp(limit: Int): Outcome<List<MediaItem>> = sdk {
        api.showApi
            .getNextUp(
                GetNextUpRequest(
                    limit = limit,
                    fields = HOME_FIELDS,
                    imageTypeLimit = IMAGE_TYPE_LIMIT,
                    enableImageTypes = CARD_IMAGES,
                    enableTotalRecordCount = false,
                    enableResumable = false,
                )
            )
            .content
            .items
            .map(Mappers::item)
    }

    override suspend fun latest(viewId: ItemId, limit: Int): Outcome<List<MediaItem>> = sdk {
        api.libraryApi
            .getLatestMedia(
                GetLatestMediaRequest(
                    parentId = viewId.uuid(),
                    limit = limit,
                    fields = HOME_FIELDS,
                    imageTypeLimit = IMAGE_TYPE_LIMIT,
                    enableImageTypes = CARD_IMAGES,
                )
            )
            .content
            .map(Mappers::item)
    }

    override suspend fun seasons(seriesId: ItemId): Outcome<List<MediaItem>> = sdk {
        api.showApi
            .getSeasons(
                GetSeasonsRequest(
                    seriesId = seriesId.uuid(),
                    enableImages = false,
                    enableUserData = false,
                    isMissing = false,
                )
            )
            .content
            .items
            .map(Mappers::item)
    }

    override suspend fun episodes(seriesId: ItemId, listing: EpisodeListing): Outcome<List<Episode>> = sdk {
        val details = listing != EpisodeListing.Index
        api.showApi
            .getEpisodes(
                GetEpisodesRequest(
                    seriesId = seriesId.uuid(),
                    seasonId = (listing as? EpisodeListing.SeasonDetails)?.seasonId?.uuid(),
                    isMissing = false,
                    fields = if (details) listOf(ItemFields.OVERVIEW) else null,
                    enableUserData = listing !is EpisodeListing.SeasonDetails,
                    enableImages = details,
                    imageTypeLimit = IMAGE_TYPE_LIMIT,
                    enableImageTypes = CARD_IMAGES.takeIf { details },
                )
            )
            .content
            .items
            .map(::episode)
    }

    override suspend fun nextEpisode(seriesId: ItemId, currentId: ItemId): Outcome<Episode?> = sdk {
        api.showApi
            .getEpisodes(
                GetEpisodesRequest(
                    seriesId = seriesId.uuid(),
                    startItemId = currentId.uuid(),
                    startIndex = 1,
                    limit = 1,
                    isMissing = false,
                    enableImages = false,
                    enableUserData = false,
                )
            )
            .content
            .items
            .singleOrNull()
            ?.let(::episode)
    }

    private fun episode(dto: BaseItemDto) =
        checkNotNull(Mappers.item(dto) as? Episode) { "episode list with a ${dto.type}" }

    override suspend fun similar(itemId: ItemId, limit: Int): Outcome<List<MediaItem>> = sdk {
        api.libraryApi
            .getSimilarItems(GetSimilarItemsRequest(itemId = itemId.uuid(), limit = limit))
            .content
            .items
            .map(Mappers::item)
    }

    override suspend fun search(term: String, limit: Int): Outcome<List<MediaItem>> = sdk {
        api.libraryApi
            .getItems(
                GetItemsRequest(
                    searchTerm = term,
                    recursive = true,
                    limit = limit,
                    enableTotalRecordCount = false,
                    enableImageTypes = CARD_IMAGES,
                    imageTypeLimit = IMAGE_TYPE_LIMIT,
                    includeItemTypes = ItemKind.searchKinds.map(Mappers::sdkKind),
                )
            )
            .content
            .items
            .map(Mappers::item)
    }
}

internal class JellyfinUserDataGateway(private val api: ApiClient) : UserDataGateway {
    override suspend fun get(id: ItemId): Outcome<UserData> = sdk {
        Mappers.userData(api.userDataApi.getItemUserData(id.uuid()).content)
    }

    override suspend fun setFavorite(id: ItemId, favorite: Boolean): Outcome<UserData> = sdk {
        val dto =
            if (favorite) api.userDataApi.markFavoriteItem(id.uuid()).content
            else api.userDataApi.unmarkFavoriteItem(id.uuid()).content
        Mappers.userData(dto)
    }

    override suspend fun setPlayed(id: ItemId, played: Boolean): Outcome<UserData> = sdk {
        val dto =
            if (played) api.userDataApi.markPlayedItem(id.uuid()).content
            else api.userDataApi.markUnplayedItem(id.uuid()).content
        Mappers.userData(dto)
    }
}

internal class JellyfinPlaybackGateway(private val api: ApiClient, private val session: Session) : PlaybackGateway {
    override suspend fun playbackInfo(request: PlaybackInfoRequest): Outcome<PlaybackInfoResult> = sdk {
        val response =
            api.mediaInfoApi
                .getPostedPlaybackInfo(
                    request.itemId.uuid(),
                    PlaybackInfoDto(
                        maxStreamingBitrate = request.maxStreamingBitrate,
                        startTimeTicks = request.startAt.value,
                        audioStreamIndex = request.audioStreamIndex,
                        subtitleStreamIndex = Mappers.subtitleIndex(request.subtitles),
                        maxAudioChannels = request.capabilities.maxAudioChannels,
                        deviceProfile = JellyfinDeviceProfile.build(request.capabilities, api.clientInfo.name),
                    ),
                )
                .content
        response.errorCode?.let {
            PlaybackInfoResult.Refused(
                when (it) {
                    PlaybackErrorCode.NOT_ALLOWED -> PlaybackRefusal.NotAllowed
                    PlaybackErrorCode.NO_COMPATIBLE_STREAM -> PlaybackRefusal.NoCompatibleStream
                    PlaybackErrorCode.RATE_LIMIT_EXCEEDED -> PlaybackRefusal.RateLimitExceeded
                }
            )
        }
            ?: PlaybackInfoResult.Playable(
                response.mediaSources.map(Mappers::source),
                PlaySessionId(checkNotNull(response.playSessionId) { "playback info without PlaySessionId" }),
            )
    }

    override fun directPlayUrl(itemId: ItemId, source: MediaSource): OpaqueUrl =
        OpaqueUrl(
            api.videoApi.getVideoStreamUrl(
                itemId = itemId.uuid(),
                static = true,
                mediaSourceId = source.id.value,
                tag = source.eTag,
            )
        )

    override fun resolveServerUrl(url: OpaqueUrl): OpaqueUrl {
        val raw = url.value
        // External-URL subtitle streams (IsExternalUrl) are delivered as absolute URLs.
        if (raw.startsWith("http://") || raw.startsWith("https://")) return url
        // TranscodingUrl already carries its own query (PlaySessionId, ...); keep it opaque.
        return OpaqueUrl(api.createUrl(raw, ignorePathParameters = true))
    }

    override suspend fun reportStart(report: PlaybackReport): Outcome<Unit> = sdk {
        api.sessionApi.reportPlaybackStart(
            PlaybackStartInfo(
                canSeek = true,
                itemId = report.itemId.uuid(),
                mediaSourceId = report.mediaSourceId.value,
                audioStreamIndex = report.audioStreamIndex,
                subtitleStreamIndex = report.subtitleStreamIndex,
                isPaused = report.isPaused,
                isMuted = report.isMuted,
                positionTicks = report.position.value,
                volumeLevel = report.volume,
                playMethod = method(report.method),
                playSessionId = report.playSessionId.value,
                repeatMode = RepeatMode.REPEAT_NONE,
                playbackOrder = PlaybackOrder.DEFAULT,
            )
        )
    }

    override suspend fun reportProgress(report: PlaybackReport): Outcome<Unit> = sdk {
        api.sessionApi.reportPlaybackProgress(
            PlaybackProgressInfo(
                canSeek = true,
                itemId = report.itemId.uuid(),
                mediaSourceId = report.mediaSourceId.value,
                audioStreamIndex = report.audioStreamIndex,
                subtitleStreamIndex = report.subtitleStreamIndex,
                isPaused = report.isPaused,
                isMuted = report.isMuted,
                positionTicks = report.position.value,
                volumeLevel = report.volume,
                playMethod = method(report.method),
                playSessionId = report.playSessionId.value,
                repeatMode = RepeatMode.REPEAT_NONE,
                playbackOrder = PlaybackOrder.DEFAULT,
            )
        )
    }

    override suspend fun reportStopped(report: PlaybackReport): Outcome<Unit> = sdk {
        api.sessionApi.reportPlaybackStopped(
            PlaybackStopInfo(
                itemId = report.itemId.uuid(),
                mediaSourceId = report.mediaSourceId.value,
                positionTicks = report.position.value,
                playSessionId = report.playSessionId.value,
                failed = false,
            )
        )
    }

    override suspend fun ping(playSessionId: PlaySessionId): Outcome<Unit> = sdk {
        api.sessionApi.pingPlaybackSession(playSessionId.value)
    }

    override fun mediaRequestHeaders(): Map<String, String> =
        mapOf(
            "Authorization" to
                AuthorizationHeaderBuilder.buildHeader(
                    api.clientInfo.name,
                    api.clientInfo.version,
                    api.deviceInfo.id,
                    api.deviceInfo.name,
                    session.accessToken,
                )
        )

    override suspend fun timeline(itemId: ItemId, sourceId: MediaSourceId): Outcome<ItemTimeline> =
        api.itemFields(itemId, TIMELINE_FIELDS, includeArtworkAndUserData = false) { item ->
            val previews = item.trickplay?.get(sourceId.value)?.values.orEmpty()
            val best =
                previews.filter { it.width >= PREVIEW_WIDTH }.minByOrNull { it.width }
                    ?: previews.maxByOrNull { it.width }
            ItemTimeline(item.chapters.orEmpty().map(Mappers::chapter), best?.let { trickplay(itemId, sourceId, it) })
        }

    internal fun trickplay(itemId: ItemId, sourceId: MediaSourceId, info: TrickplayInfoDto): Trickplay? {
        if (
            info.width <= 0 ||
                info.height <= 0 ||
                info.interval <= 0 ||
                info.tileWidth <= 0 ||
                info.tileHeight <= 0 ||
                info.thumbnailCount <= 0
        )
            return null
        val perSheet = info.tileWidth.toLong() * info.tileHeight
        if (
            perSheet > Int.MAX_VALUE ||
                info.tileWidth > Int.MAX_VALUE / info.width ||
                info.tileHeight > Int.MAX_VALUE / info.height
        )
            return null
        val id = itemId.uuid()
        val media = Uuid.parseOrNull(sourceId.value)?.toJavaUuid() ?: return null
        val tiles = api.trickPlayApi
        return Trickplay(
            sheetUrl = { OpaqueUrl(tiles.getTrickplayTileImageUrl(id, info.width, it, media)) },
            headers = mediaRequestHeaders(),
            columns = info.tileWidth,
            perSheet = perSheet.toInt(),
            count = info.thumbnailCount,
            interval = Ticks.ofMillis(info.interval.toLong()),
            thumbnailWidth = info.width,
            thumbnailHeight = info.height,
        )
    }

    override suspend fun segments(itemId: ItemId): Outcome<List<MediaSegment>> = sdk {
        api.mediaSegmentApi.getItemSegments(itemId.uuid()).content.items.map(Mappers::segment)
    }

    private fun method(m: PlayMethod): SdkPlayMethod =
        when (m) {
            PlayMethod.DirectPlay -> SdkPlayMethod.DIRECT_PLAY
            PlayMethod.DirectStream -> SdkPlayMethod.DIRECT_STREAM
            PlayMethod.Transcode -> SdkPlayMethod.TRANSCODE
        }
}

internal class JellyfinImageUrlResolver(private val api: ApiClient) : ImageUrlResolver {
    override fun url(ref: ImageRef, spec: ImageSpec): String {
        val type =
            when (ref.type) {
                ImageType.Primary -> SdkImageType.PRIMARY
                ImageType.Backdrop -> SdkImageType.BACKDROP
                ImageType.Thumb -> SdkImageType.THUMB
            }
        return api.imageApi.getItemImageUrl(
            itemId = ref.itemId.uuid(),
            imageType = type,
            format = ImageFormat.WEBP,
            fillWidth = spec.fillWidth,
            fillHeight = spec.fillHeight,
            quality = IMAGE_QUALITY,
            tag = ref.tag,
        )
    }
}
