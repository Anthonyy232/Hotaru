package com.anthonyla.hotaru.infra.persistence

import androidx.room3.Room
import com.anthonyla.hotaru.application.ports.AudioMode
import com.anthonyla.hotaru.application.ports.LibrarySort
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.application.ports.StoredAccount
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest

class RoomStoresTest {
    private val now = Instant.fromEpochMilliseconds(1_700_000_000_000)

    private fun inMemory(): HotaruDatabase = openDatabase(Room.inMemoryDatabaseBuilder<HotaruDatabase>())

    @Test
    fun `accounts come most recently used first, and using one again moves it up`() = runTest {
        val db = inMemory()
        val accounts = RoomAccountStore(db.accounts())
        val older = Account(ServerId("s1"), UserId("u1"), "Quest")
        val newer = Account(ServerId("s2"), UserId("u2"), "Guest")
        accounts.upsert(newer, now + 1.minutes)
        accounts.upsert(older, now)
        assertEquals(newer, accounts.lastUsed())
        assertEquals(listOf(newer, older), accounts.observeAll().first())

        val renamed = older.copy(name = "Quest 3")
        accounts.upsert(renamed, now + 2.minutes)

        assertEquals(renamed, accounts.lastUsed())
        assertEquals(listOf(renamed, newer), accounts.observeAll().first())
        assertEquals(StoredAccount(renamed, now + 2.minutes), accounts.get(older.serverId, older.userId))

        accounts.remove(renamed.serverId, renamed.userId)
        assertEquals(newer, accounts.lastUsed())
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
        assertEquals(kept, servers.get(kept.id))
        assertEquals(listOf(kept), servers.observeAll().first())
        db.close()
    }

    @Test
    fun `settings load once after construction and the first edit waits for saved values`() = runTest {
        var reads = 0
        var writes = 0
        lateinit var saved: CompletableDeferred<String>
        val store =
            RoomSettingsStore(
                object : PreferenceDao {
                    override suspend fun get(key: String): String {
                        reads++
                        return saved.await()
                    }

                    override suspend fun put(entity: PreferenceEntity) {
                        writes++
                    }
                }
            )
        assertEquals(0, reads)
        saved = CompletableDeferred()
        val load = async(start = CoroutineStart.UNDISPATCHED) { store.load() }
        val edit =
            async(start = CoroutineStart.UNDISPATCHED) { store.update { it.copy(cinemaScreenWidthMeters = 6.5f) } }
        assertEquals(0, writes)
        saved.complete("""{"isAutoplayEnabled":false}""")
        assertEquals(Settings(isAutoplayEnabled = false), load.await())
        edit.await()
        assertEquals(Settings(isAutoplayEnabled = false, cinemaScreenWidthMeters = 6.5f), store.load())
        assertEquals(1, reads)
        assertEquals(1, writes)
    }

    @Test
    fun `settings persist across store instances for every library sort`() = runTest {
        val db = inMemory()
        for (sort in LibrarySort.entries) {
            val expected =
                Settings(audioMode = AudioMode.ServerStereoAac, librarySort = sort, cinemaScreenWidthMeters = 6.5f)
            RoomSettingsStore(db.preferences()).update { expected }
            assertEquals(expected, RoomSettingsStore(db.preferences()).load())
        }
        db.close()
    }

    @Test
    fun `settings from another build keep what still fits and default the rest`() = runTest {
        val db = inMemory()
        db.preferences()
            .put(
                PreferenceEntity(
                    "settings",
                    """{"audioMode":"Removed","isAutoplayEnabled":false,"cinemaScreenWidthMeters":6.5,"removedField":1}""",
                )
            )

        val settings = RoomSettingsStore(db.preferences()).load()

        assertEquals(Settings(isAutoplayEnabled = false, cinemaScreenWidthMeters = 6.5f), settings)
        db.close()
    }

    @Test
    fun `settings that cannot be read load as defaults and are replaced by the next change`() = runTest {
        val db = inMemory()
        for (row in
            listOf("""{"isAutoplayEnabled":fa""", """{"isAutoplayEnabled":"yes","cinemaScreenWidthMeters":6.5}""")) {
            db.preferences().put(PreferenceEntity("settings", row))
            val store = RoomSettingsStore(db.preferences())
            assertEquals(Settings(), store.load())

            store.update { it.copy(isAutoplayEnabled = false) }
            assertEquals(Settings(isAutoplayEnabled = false), RoomSettingsStore(db.preferences()).load())
        }
        db.close()
    }
}
