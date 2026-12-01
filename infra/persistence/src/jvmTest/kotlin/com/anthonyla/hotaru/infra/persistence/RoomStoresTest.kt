package com.anthonyla.hotaru.infra.persistence

import androidx.room3.Room
import com.anthonyla.hotaru.application.ports.AudioMode
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class RoomStoresTest {
    private val now = Instant.fromEpochMilliseconds(1_700_000_000_000)
    private fun inMemory(): HotaruDatabase = openDatabase(Room.inMemoryDatabaseBuilder<HotaruDatabase>())

    @Test
    fun `servers and accounts round trip`() = runTest {
        val db = inMemory()
        val servers = RoomServerStore(db.servers())
        val accounts = RoomAccountStore(db.accounts())
        val server = Server(ServerId("s1"), "Home", "http://jf.local:8096", now)
        servers.upsert(server)
        assertEquals(server, servers.get(ServerId("s1")))
        assertEquals(listOf(server), servers.observeAll().first())

        val account = Account(ServerId("s1"), UserId("u1"), "Quest", DeviceId("dev-1"))
        accounts.upsert(account, now)
        assertEquals(account, accounts.lastUsed())
        accounts.remove(ServerId("s1"), UserId("u1"))
        assertNull(accounts.lastUsed())
        db.close()
    }

    @Test
    fun `accounts come most recently used first, and using one again moves it up`() = runTest {
        val db = inMemory()
        val accounts = RoomAccountStore(db.accounts())
        val older = Account(ServerId("s1"), UserId("u1"), "Quest", DeviceId("dev-1"))
        val newer = Account(ServerId("s2"), UserId("u2"), "Guest", DeviceId("dev-2"))
        accounts.upsert(newer, now + 1.minutes)
        accounts.upsert(older, now)
        assertEquals(newer, accounts.lastUsed())
        assertEquals(listOf(newer, older), accounts.observeAll().first())

        val renamed = older.copy(name = "Quest 3")
        accounts.upsert(renamed, now + 2.minutes)

        assertEquals(renamed, accounts.lastUsed())
        assertEquals(listOf(renamed, newer), accounts.observeAll().first())
        assertEquals(renamed, accounts.get(older.serverId, older.userId))
        db.close()
    }

    @Test
    fun `removing a server leaves the others`() = runTest {
        val db = inMemory()
        val servers = RoomServerStore(db.servers())
        val gone = Server(ServerId("s1"), "Old", "http://old.local:8096", now)
        val kept = gone.copy(id = ServerId("s2"), name = "Home")
        servers.upsert(gone)
        servers.upsert(kept)

        servers.remove(gone.id)

        assertNull(servers.get(gone.id))
        assertEquals(listOf(kept), servers.observeAll().first())
        db.close()
    }

    @Test
    fun `settings persist across store instances`() = runTest {
        val db = inMemory()
        RoomSettingsStore(db.preferences()).update { it.copy(audioMode = AudioMode.ServerStereoAac, cinemaScreenWidthMeters = 6.5f) }
        val settings = RoomSettingsStore(db.preferences()).settings.value
        assertEquals(AudioMode.ServerStereoAac, settings.audioMode)
        assertEquals(6.5f, settings.cinemaScreenWidthMeters)
        db.close()
    }

    @Test
    fun `settings from another build keep what still fits and default the rest`() = runTest {
        val db = inMemory()
        db.preferences().put(PreferenceEntity("settings", """{"audioMode":"Removed","isAutoplayEnabled":false,"cinemaScreenWidthMeters":6.5,"removedField":1}"""))

        val settings = RoomSettingsStore(db.preferences()).settings.value

        assertEquals(Settings(isAutoplayEnabled = false, cinemaScreenWidthMeters = 6.5f), settings)
        db.close()
    }

    @Test
    fun `settings that cannot be read load as defaults and are replaced by the next change`() = runTest {
        val db = inMemory()
        for (row in listOf("""{"isAutoplayEnabled":fa""", """{"isAutoplayEnabled":"yes","cinemaScreenWidthMeters":6.5}""")) {
            db.preferences().put(PreferenceEntity("settings", row))
            val store = RoomSettingsStore(db.preferences())
            assertEquals(Settings(), store.settings.value)

            store.update { it.copy(isAutoplayEnabled = false) }
            assertEquals(Settings(isAutoplayEnabled = false), RoomSettingsStore(db.preferences()).settings.value)
        }
        db.close()
    }
}
