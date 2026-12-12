package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaSourceId
import com.anthonyla.hotaru.domain.OpaqueUrl
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.UserId
import kotlinx.coroutines.test.runTest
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
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val BASE_URL = "https://jellyfin.test"

private fun api(status: Int = 200, body: String = ""): ApiClient {
    val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("").body(body.toResponseBody()).build()
    }.build()
    val jellyfin = createJellyfin {
        clientInfo = ClientInfo("Hotaru", "test")
        apiClientFactory = OkHttpFactory(okHttp)
    }
    return jellyfin.createApi(baseUrl = BASE_URL, deviceInfo = DeviceInfo("device", "Quest"))
}

private val session = Session(Account(ServerId("server"), UserId("user"), "User", DeviceId("device")), "token")

class GatewaysTest {
    private val playback = JellyfinPlaybackGateway(api(), session)
    private val item = ItemId("01234567-89ab-cdef-0123-456789abcdef")
    private val source = MediaSourceId("0123456789abcdef0123456789abcdef")

    @Test
    fun `a server without an id or a name is not Jellyfin`() {
        val notJellyfin = Outcome.Failure(AppError.NotJellyfin)
        val jellyfin = PublicSystemInfo(id = "0123456789abcdef0123456789abcdef", version = "10.10.7", serverName = "Home")
        assertEquals(notJellyfin, serverInfo(jellyfin.copy(id = null)))
        assertEquals(notJellyfin, serverInfo(jellyfin.copy(id = " ")))
        assertEquals(notJellyfin, serverInfo(jellyfin.copy(serverName = null)))
    }

    @Test
    fun `a sign-in with a blank server id fails`() = runTest {
        val result = AuthenticationResult(user = UserDto(id = UUID.randomUUID(), name = "User"), serverId = " ", accessToken = "token")
        assertEquals(Outcome.Failure(AppError.Network("authentication without ServerId")), sdk { JellyfinPublicServer(api()).session(result) })
    }

    @Test
    fun `items asked for by id come back in that order, without the ones the server lacks`() = runTest {
        val (first, second, gone) = (1..3).map { ItemId("00000000-0000-0000-0000-00000000000$it") }
        val body = """{"Items":[{"Id":"${second.value}","Name":"B","Type":"Movie"},{"Id":"${first.value}","Name":"A","Type":"Movie"}],"TotalRecordCount":2,"StartIndex":0}"""
        val library = JellyfinLibraryGateway(api(body = body))
        assertEquals(listOf(first, second), library.itemsInOrder(listOf(first, second, gone)).getOrNull()?.map { it.id })
    }

    @Test
    fun `a quick connect code the server no longer knows has expired`() = runTest {
        assertEquals(Outcome.Success(QuickConnectState.Expired), JellyfinPublicServer(api(status = 404)).quickConnectState("secret"))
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
        fun sheets(count: Int) = playback.trickplay(item, source, TrickplayInfoDto(320, 180, 10, 10, count, 10_000, 0))?.sheets?.size
        assertEquals(2, sheets(200))
        assertEquals(3, sheets(201))
    }

    @Test
    fun `trickplay with invalid dimensions, interval or count is dropped`() {
        val valid = TrickplayInfoDto(320, 180, 10, 10, 200, 10_000, 0)
        assertNotNull(playback.trickplay(item, source, valid))
        listOf(valid.copy(width = 0), valid.copy(height = -1), valid.copy(interval = 0), valid.copy(tileWidth = 0), valid.copy(tileHeight = -1), valid.copy(thumbnailCount = 0))
            .forEach { assertNull(playback.trickplay(item, source, it), "$it") }
    }
}
