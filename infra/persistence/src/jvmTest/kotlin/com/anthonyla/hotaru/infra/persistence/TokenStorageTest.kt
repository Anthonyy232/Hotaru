package com.anthonyla.hotaru.infra.persistence

import androidx.room3.Room
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.UserId
import com.anthonyla.hotaru.testing.FakeClock
import com.anthonyla.hotaru.testing.FakeServerConnectionFactory
import com.anthonyla.hotaru.testing.InMemorySecureStore
import com.anthonyla.hotaru.testing.NoopLogger
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class TokenStorageTest {
    @Test
    fun `signing in writes the access token to the secure store and nowhere in the database`() = runTest {
        val dir = createTempDirectory("hotaru-token").toFile()
        try {
            val token = "access-token-7f3a9c"
            val secure = InMemorySecureStore()
            val clock = FakeClock()
            val db = openDatabase(Room.databaseBuilder<HotaruDatabase>(dir.resolve("hotaru.db").path))
            val sessions = SessionManager(
                FakeServerConnectionFactory(),
                RoomServerStore(db.servers()),
                RoomAccountStore(db.accounts()),
                RoomSettingsStore(db.preferences()),
                secure,
                ItemCache(clock),
                clock,
                NoopLogger,
            )
            val server = Server(ServerId("s1"), "Home", "http://jf.local:8096", Instant.fromEpochMilliseconds(1_700_000_000_000))
            val account = Account(server.id, UserId("u1"), "Quest", DeviceId("dev-1"))

            sessions.activate(server, Session(account, token))
            db.close()

            assertEquals(listOf(token), secure.map.values.toList())
            assertTrue(dir.resolve("hotaru.db").length() > 0)
            dir.listFiles().orEmpty().forEach { file ->
                assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains(token), "token found in ${file.name}")
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
