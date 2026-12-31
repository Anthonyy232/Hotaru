package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.ClientInfo as AppClientInfo
import com.anthonyla.hotaru.application.ports.DeviceIdentity
import com.anthonyla.hotaru.application.ports.EpisodeListing
import com.anthonyla.hotaru.application.ports.ItemQuery
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.ImageRef
import com.anthonyla.hotaru.domain.ImageSpec
import com.anthonyla.hotaru.domain.ImageType
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.OpaqueUrl
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserId
import com.anthonyla.hotaru.testing.NoopLogger
import com.anthonyla.hotaru.testing.getOrThrow
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.createJellyfin
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.AuthenticationResult
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import org.jellyfin.sdk.model.api.UserDto

private const val BASE_URL = "https://jellyfin.test"

private fun api(status: Int = 200, body: String = "", inspect: (HttpUrl) -> Unit = {}): ApiClient {
    val okHttp =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                inspect(chain.request().url)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()
    val jellyfin = createJellyfin {
        clientInfo = ClientInfo("Hotaru", "test")
        apiClientFactory = OkHttpFactory(okHttp)
    }
    return jellyfin.createApi(baseUrl = BASE_URL, deviceInfo = DeviceInfo("device", "Quest"))
}

private val session = Session(Account(ServerId("server"), UserId("user"), "User"), "token")

class GatewaysTest {
    private val playback = JellyfinPlaybackGateway(api(), session)
    private val item = ItemId("01234567-89ab-cdef-0123-456789abcdef")
    private val source = MediaSourceId("0123456789abcdef0123456789abcdef")

    @Test
    fun `a server without an id or a name is not Jellyfin`() {
        val notJellyfin = Outcome.Failure(AppError.NotJellyfin)
        val jellyfin =
            PublicSystemInfo(id = "0123456789abcdef0123456789abcdef", version = "10.10.7", serverName = "Home")
        assertEquals(notJellyfin, serverInfo(jellyfin.copy(id = null)))
        assertEquals(notJellyfin, serverInfo(jellyfin.copy(id = " ")))
        assertEquals(notJellyfin, serverInfo(jellyfin.copy(serverName = null)))
    }

    @Test
    fun `a sign-in with a blank server id fails`() = runTest {
        val result =
            AuthenticationResult(
                user = UserDto(id = UUID.randomUUID(), name = "User"),
                serverId = " ",
                accessToken = "token",
            )
        val failure = assertIs<Outcome.Failure>(sdk { JellyfinPublicServer(api()).session(result) })
        assertIs<AppError.Network>(failure.error)
    }

    @Test
    fun `connections use the headset's device id for the signed-in user`() {
        val identity =
            object : DeviceIdentity {
                override val baseDeviceId = DeviceId("headset")
                override val deviceName = "Quest"
            }
        val factory = JellyfinConnectionFactory(identity, AppClientInfo("Hotaru", "test"), NoopLogger, OkHttpClient())
        for (user in listOf(UserId("first"), UserId("second"), UserId("first"))) {
            val account = session.account.copy(userId = user)
            val connection = factory.connect(BASE_URL, session.copy(account = account))
            val header = connection.playback.mediaRequestHeaders().getValue("Authorization")
            assertContains(header, identity.baseDeviceId.forUser(user).value)
        }
    }

    @Test
    fun `items asked for by id come back in that order, without the ones the server lacks`() = runTest {
        val (first, second, gone) = (1..3).map { ItemId("00000000-0000-0000-0000-00000000000$it") }
        val body =
            """{"Items":[{"Id":"${second.value}","Name":"B","Type":"Movie"},{"Id":"${first.value}","Name":"A","Type":"Movie"}],"TotalRecordCount":2,"StartIndex":0}"""
        val library =
            JellyfinLibraryGateway(
                api(body = body) {
                    val ids = it.queryParameterValues("ids")
                    assertEquals(3, ids.size)
                    assertEquals(setOf(first.value, second.value, gone.value), ids.toSet())
                    assertEquals("false", it.queryParameter("enableImages"))
                    assertEquals("false", it.queryParameter("enableTotalRecordCount"))
                }
            )
        assertTrue(library.itemsInOrder(emptyList()).getOrThrow().isEmpty())
        assertEquals(
            listOf(first, second, first),
            library.itemsInOrder(listOf(first, second, gone, first)).getOrNull()?.map { it.id },
        )
    }

    @Test
    fun `artwork uses WebP at the requested size and changes URL with the tag`() {
        val resolver = JellyfinImageUrlResolver(api())
        for (type in ImageType.entries) {
            val spec = ImageSpec(336, 504)
            val ref = ImageRef(item, type, "cover")
            val url = resolver.url(ref, spec).toHttpUrl()
            val compact = ItemId(item.value.replace("-", ""))
            assertEquals(url, resolver.url(ref.copy(itemId = compact), spec).toHttpUrl())
            assertEquals("updated", resolver.url(ref.copy(tag = "updated"), spec).toHttpUrl().queryParameter("tag"))
            assertEquals("Webp", url.queryParameter("format"))
            assertEquals("336", url.queryParameter("fillWidth"))
            assertEquals("504", url.queryParameter("fillHeight"))
            assertEquals("cover", url.queryParameter("tag"))
        }
    }

    @Test
    fun `grids keep counts and only request artwork used by their cards`() = runTest {
        val requests = mutableListOf<HttpUrl>()
        val body = """{"Items":[],"TotalRecordCount":85,"StartIndex":0}"""
        val library = JellyfinLibraryGateway(api(body = body) { requests += it })
        val grid = ItemQuery(item, setOf(ItemKind.Movie), isRecursive = true, limit = 60)
        assertEquals(85, library.items(grid).getOrNull()?.totalCount)
        library.items(grid.copy(kinds = emptySet()))
        library.search("test", 40)
        assertEquals(listOf("Primary"), requests.first().queryParameterValues("enableImageTypes"))
        assertNull(requests.first().queryParameter("fields"))
        for (request in requests.drop(1)) {
            assertEquals(
                setOf("Primary", "Thumb", "Backdrop"),
                request.queryParameterValues("enableImageTypes").toSet(),
            )
            assertEquals("1", request.queryParameter("imageTypeLimit"))
        }
        assertEquals("false", requests.last().queryParameter("enableTotalRecordCount"))
    }

    @Test
    fun `detail and timeline request only their own fields for the same item`() = runTest {
        val requests = mutableListOf<HttpUrl>()
        val body =
            """{"Items":[{"Id":"${item.value}","Type":"Movie","Name":"A","Overview":"Story",
            "Chapters":[{"Name":"Arrival","StartPositionTicks":123,"ImageDateModified":"0001-01-01T00:00:00Z"}],
            "Trickplay":{"${source.value}":{
                "640":{"Width":640,"Height":360,"TileWidth":10,"TileHeight":10,"ThumbnailCount":66,"Interval":10000,"Bandwidth":900},
                "320":{"Width":320,"Height":180,"TileWidth":10,"TileHeight":10,"ThumbnailCount":66,"Interval":10000,"Bandwidth":300}
            }}}],"TotalRecordCount":1,"StartIndex":0}"""
        val client = api(body = body) { requests += it }
        assertEquals("Story", JellyfinLibraryGateway(client).item(item).getOrThrow().overview)
        val timeline = JellyfinPlaybackGateway(client, session).timeline(item, source).getOrThrow()
        assertEquals(Ticks(123), timeline.chapters.single().start)
        assertEquals(320, timeline.trickplay?.thumbnailWidth)
        assertEquals(
            setOf("Overview", "Genres", "People", "Taglines", "ChildCount", "RecursiveItemCount"),
            requests.first().queryParameterValues("fields").toSet(),
        )
        assertEquals(setOf("Chapters", "Trickplay"), requests.last().queryParameterValues("fields").toSet())
        requests.forEach {
            assertEquals(item.value, it.queryParameter("ids"))
            assertEquals("false", it.queryParameter("enableTotalRecordCount"))
        }
        assertEquals("true", requests.first().queryParameter("enableImages"))
        assertEquals("true", requests.first().queryParameter("enableUserData"))
        assertEquals("false", requests.last().queryParameter("enableImages"))
        assertEquals("false", requests.last().queryParameter("enableUserData"))
    }

    @Test
    fun `an empty or unrelated item returned for an id is not found`() = runTest {
        for (items in listOf("[]", """[{"Id":"00000000-0000-0000-0000-000000000001","Type":"Movie","Name":"B"}]""")) {
            val client = api(body = """{"Items":$items,"TotalRecordCount":0,"StartIndex":0}""")
            assertEquals(Outcome.Failure(AppError.NotFound), JellyfinLibraryGateway(client).item(item))
            assertEquals(
                Outcome.Failure(AppError.NotFound),
                JellyfinPlaybackGateway(client, session).timeline(item, source),
            )
        }
    }

    @Test
    fun `the episode index keeps watch status and the season request fills only the selected rows`() = runTest {
        val requests = mutableListOf<HttpUrl>()
        val body = """{"Items":[],"TotalRecordCount":0,"StartIndex":0}"""
        val library = JellyfinLibraryGateway(api(body = body) { requests += it })
        val season = ItemId("00000000-0000-0000-0000-000000000001")
        library.episodes(item, EpisodeListing.Index).getOrThrow()
        library.episodes(item, EpisodeListing.SeasonDetails(season)).getOrThrow()
        assertNull(requests.first().queryParameter("fields"))
        assertEquals("false", requests.first().queryParameter("enableImages"))
        assertEquals("true", requests.first().queryParameter("enableUserData"))
        assertEquals(season.value, requests.last().queryParameter("seasonId"))
        assertEquals("Overview", requests.last().queryParameter("fields"))
        assertEquals("true", requests.last().queryParameter("enableImages"))
        assertEquals("false", requests.last().queryParameter("enableUserData"))
    }

    @Test
    fun `the queue takes its episode order from one complete index request`() = runTest {
        val requests = mutableListOf<HttpUrl>()
        val second = ItemId("00000000-0000-0000-0000-000000000002")
        val body =
            """{"Items":[{"Id":"${second.value}","Type":"Episode","Name":"B"},{"Id":"${item.value}","Type":"Episode","Name":"A"}],"TotalRecordCount":2,"StartIndex":0}"""
        val library = JellyfinLibraryGateway(api(body = body) { requests += it })
        val episodes = library.episodes(item, EpisodeListing.Index).getOrThrow()
        assertEquals(listOf(second, item), episodes.map { it.id })
        val request = requests.single()
        assertNull(request.queryParameter("limit"))
        assertEquals("0", request.queryParameter("startIndex") ?: "0")
    }

    @Test
    fun `autoplay bounds the episode response while details still request the full series`() = runTest {
        val requests = mutableListOf<HttpUrl>()
        val body = """{"Items":[],"TotalRecordCount":0,"StartIndex":0}"""
        val library = JellyfinLibraryGateway(api(body = body) { requests += it })
        val series = ItemId("00000000-0000-0000-0000-000000000001")
        assertEquals(Outcome.Success(null), library.nextEpisode(series, item))
        assertEquals(emptyList(), library.episodes(series, EpisodeListing.Full).getOrNull())
        assertEquals(item.value.replace("-", ""), requests.first().queryParameter("startItemId")?.replace("-", ""))
        assertEquals("1", requests.first().queryParameter("startIndex"))
        assertEquals("1", requests.first().queryParameter("limit"))
        assertEquals("false", requests.first().queryParameter("enableImages"))
        assertEquals("false", requests.first().queryParameter("enableUserData"))
        assertNull(requests.last().queryParameter("startItemId"))
        assertNull(requests.last().queryParameter("limit"))
    }

    @Test
    fun `a quick connect code the server no longer knows has expired`() = runTest {
        assertEquals(
            Outcome.Success(QuickConnectState.Expired),
            JellyfinPublicServer(api(status = 404)).quickConnectState("secret"),
        )
    }

    @Test
    fun `absolute urls pass through and server paths keep their query`() {
        val external = OpaqueUrl("https://subs.example/track.vtt")
        assertEquals(external, playback.resolveServerUrl(external))
        assertEquals(
            OpaqueUrl("$BASE_URL/videos/abc/master.m3u8?PlaySessionId=1&api_key=x"),
            playback.resolveServerUrl(OpaqueUrl("/videos/abc/master.m3u8?PlaySessionId=1&api_key=x")),
        )
    }

    @Test
    fun `trickplay sheets cover every thumbnail without an empty one`() {
        fun last(count: Int) =
            assertNotNull(playback.trickplay(item, source, TrickplayInfoDto(320, 180, 10, 10, count, 10_000, 0)))
                .thumbnailAt(Ticks(Long.MAX_VALUE))
                .sheet
                .value
        assertTrue("/1.jpg" in last(200))
        assertTrue("/2.jpg" in last(201))
        assertTrue("/21474836.jpg" in last(Int.MAX_VALUE))
    }

    @Test
    fun `trickplay with invalid dimensions, interval or count is dropped`() {
        val valid = TrickplayInfoDto(320, 180, 10, 10, 200, 10_000, 0)
        assertNotNull(playback.trickplay(item, source, valid))
        listOf(
                valid.copy(width = 0),
                valid.copy(height = -1),
                valid.copy(interval = 0),
                valid.copy(tileWidth = 0),
                valid.copy(tileHeight = -1),
                valid.copy(thumbnailCount = 0),
                valid.copy(tileHeight = Int.MAX_VALUE),
                valid.copy(width = Int.MAX_VALUE),
            )
            .forEach { assertNull(playback.trickplay(item, source, it), "$it") }
    }
}
