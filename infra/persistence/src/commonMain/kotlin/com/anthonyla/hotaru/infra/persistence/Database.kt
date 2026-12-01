package com.anthonyla.hotaru.infra.persistence

import androidx.room3.AutoMigration
import androidx.room3.ConstructedBy
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.DeleteColumn
import androidx.room3.DeleteTable
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.room3.Upsert
import androidx.room3.migration.AutoMigrationSpec
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "server")
data class ServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val baseUrl: String,
    val lastSeenEpochMs: Long,
)

@Entity(tableName = "account", primaryKeys = ["serverId", "userId"])
data class AccountEntity(
    val serverId: String,
    val userId: String,
    val name: String,
    val deviceId: String,
    val lastUsedEpochMs: Long,
)

@Entity(tableName = "preference")
data class PreferenceEntity(@PrimaryKey val key: String, val json: String)

@Dao
interface ServerDao {
    @Query("SELECT * FROM server ORDER BY lastSeenEpochMs DESC") fun observeAll(): Flow<List<ServerEntity>>
    @Query("SELECT * FROM server WHERE id = :id") suspend fun get(id: String): ServerEntity?
    @Upsert suspend fun upsert(server: ServerEntity)
    @Query("DELETE FROM server WHERE id = :id") suspend fun delete(id: String)
}

@Dao
interface AccountDao {
    @Query("SELECT * FROM account ORDER BY lastUsedEpochMs DESC") fun observeAll(): Flow<List<AccountEntity>>
    @Query("SELECT * FROM account WHERE serverId = :serverId AND userId = :userId") suspend fun get(serverId: String, userId: String): AccountEntity?
    @Query("SELECT * FROM account ORDER BY lastUsedEpochMs DESC LIMIT 1") suspend fun lastUsed(): AccountEntity?
    @Upsert suspend fun upsert(account: AccountEntity)
    @Query("DELETE FROM account WHERE serverId = :serverId AND userId = :userId") suspend fun delete(serverId: String, userId: String)
}

@Dao
interface PreferenceDao {
    @Query("SELECT json FROM preference WHERE `key` = :key") suspend fun get(key: String): String?
    @Upsert suspend fun put(entity: PreferenceEntity)
}

@DeleteTable(tableName = "item_cache")
@DeleteColumn(tableName = "server", columnName = "version")
class DropItemCacheAndServerVersion : AutoMigrationSpec

@Database(
    entities = [ServerEntity::class, AccountEntity::class, PreferenceEntity::class],
    version = 15,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 14, to = 15, spec = DropItemCacheAndServerVersion::class)],
)
@ConstructedBy(HotaruDatabaseConstructor::class)
abstract class HotaruDatabase : RoomDatabase() {
    abstract fun servers(): ServerDao
    abstract fun accounts(): AccountDao
    abstract fun preferences(): PreferenceDao
}

@Suppress("KotlinNoActualForExpect")
expect object HotaruDatabaseConstructor : RoomDatabaseConstructor<HotaruDatabase> {
    override fun initialize(): HotaruDatabase
}

fun openDatabase(builder: RoomDatabase.Builder<HotaruDatabase>): HotaruDatabase =
    builder
        .setDriver(BundledSQLiteDriver())
        .build()
