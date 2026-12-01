package com.anthonyla.hotaru.infra.persistence

import androidx.room3.Room
import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.io.path.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class MigrationTest {
    @Test
    fun `servers, sign-ins and unrenamed settings survive the upgrade from 14, and renamed ones reset`() = runTest {
        val dir = createTempDirectory("hotaru-migration").toFile()
        try {
            val path = dir.resolve("hotaru.db").path
            val helper = MigrationTestHelper(Path("schemas"), Path(path), BundledSQLiteDriver(), HotaruDatabase::class, HotaruDatabaseConstructor::initialize)
            helper.createDatabase(14).use { db ->
                db.execSQL("INSERT INTO server VALUES ('s1', 'Home', 'http://jf.local:8096', '10.11.2', 1700000000000)")
                db.execSQL("INSERT INTO account VALUES ('s1', 'u1', 'Quest', 'dev-1', 1700000000000)")
                db.execSQL("INSERT INTO account VALUES ('s1', 'u2', 'Guest', 'dev-2', 1700000005000)")
                db.execSQL("""INSERT INTO preference VALUES ('settings', '{"autoplayNext":false,"cinemaScreenWidthMeters":6.5}')""")
                db.execSQL("INSERT INTO item_cache VALUES ('s1', 'u1', 'i1', '{}', 1700000000000)")
            }

            val db = openDatabase(Room.databaseBuilder<HotaruDatabase>(path))
            try {
                val home = Server(ServerId("s1"), "Home", "http://jf.local:8096", Instant.fromEpochMilliseconds(1_700_000_000_000))
                assertEquals(listOf(home), RoomServerStore(db.servers()).observeAll().first())
                assertEquals(
                    listOf(
                        Account(ServerId("s1"), UserId("u2"), "Guest", DeviceId("dev-2")),
                        Account(ServerId("s1"), UserId("u1"), "Quest", DeviceId("dev-1")),
                    ),
                    RoomAccountStore(db.accounts()).observeAll().first(),
                )
                val settings = RoomSettingsStore(db.preferences()).settings.value
                assertTrue(settings.isAutoplayEnabled)
                assertEquals(6.5f, settings.cinemaScreenWidthMeters)
            } finally {
                db.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
