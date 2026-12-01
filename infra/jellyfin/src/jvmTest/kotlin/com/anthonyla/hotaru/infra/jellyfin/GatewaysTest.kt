package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.okhttp.OkHttpFactory
import org.jellyfin.sdk.createJellyfin
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.DeviceInfo
import org.jellyfin.sdk.model.api.AuthenticationResult
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.jellyfin.sdk.model.api.UserDto
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

private const val BASE_URL = "https://jellyfin.test"

private fun api(): ApiClient {
    val jellyfin = createJellyfin {
        clientInfo = ClientInfo("Hotaru", "test")
        apiClientFactory = OkHttpFactory(OkHttpClient())
    }
    return jellyfin.createApi(baseUrl = BASE_URL, deviceInfo = DeviceInfo("device", "Quest"))
}

class GatewaysTest {
    @Test
    fun `a server without an id or a name is not Jellyfin`() {
        val notJellyfin = Outcome.Failure(AppError.Network("Not a Jellyfin server"))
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
}
