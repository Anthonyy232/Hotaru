package com.anthonyla.hotaru.infra.persistence

import androidx.room3.Room
import com.anthonyla.hotaru.application.auth.RestoreSession
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.testing.FakeClock
import com.anthonyla.hotaru.testing.FakeServerConnectionFactory
import com.anthonyla.hotaru.testing.InMemorySecureStore
import com.anthonyla.hotaru.testing.NoopLogger
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.test.runTest

class TokenStorageTest {
    @Test
    fun `a session survives a restart with its token only in the secure store`() = runTest {
        val dir = createTempDirectory("hotaru-token").toFile()
        try {
            val secure = InMemorySecureStore()
            val clock = FakeClock()
            val connections = FakeServerConnectionFactory()
            val server = Server(connections.server.id, connections.server.name, "http://fake.local:8096", clock.now())
            val session = connections.publicServer(server.baseUrl).authenticateByName("Quest", "quest").getOrThrow()
            val path = dir.resolve(HotaruDatabase.FILE_NAME).path
            fun open() = openDatabase(Room.databaseBuilder<HotaruDatabase>(path))
            fun sessions(db: HotaruDatabase) =
                SessionManager(
                    connections,
                    RoomServerStore(db.servers()),
                    RoomAccountStore(db.accounts()),
                    RoomSettingsStore(db.preferences()),
                    secure,
                    ItemCache(clock),
                    clock,
                    NoopLogger,
                )

            val db = open()
            try {
                sessions(db).activate(server, session)
            } finally {
                db.close()
            }

            val reopened = open()
            try {
                val accounts = RoomAccountStore(reopened.accounts())
                val restore =
                    RestoreSession(sessions(reopened), RoomServerStore(reopened.servers()), accounts, backgroundScope)
                assertEquals(session.account, accounts.lastUsed())
                val restored = restore(server.id, session.account.userId).getOrThrow()
                assertEquals(server, restored.server)
                assertEquals(session.account, restored.account)
            } finally {
                reopened.close()
            }

            assertEquals(listOf(session.accessToken), secure.map.values.toList())
            dir.listFiles().orEmpty().forEach { file ->
                assertFalse(
                    String(file.readBytes(), Charsets.ISO_8859_1).contains(session.accessToken),
                    "token found in ${file.name}",
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
