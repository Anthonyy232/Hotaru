package com.anthonyla.hotaru.infra.persistence

import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.DeviceId
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import jakarta.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.time.Instant

@ContributesBinding(AppScope::class)
class RoomServerStore(private val dao: ServerDao) : ServerStore {
    override fun observeAll(): Flow<List<Server>> = dao.observeAll().map { list -> list.map(::toDomain) }
    override suspend fun get(id: ServerId): Server? = dao.get(id.value)?.let(::toDomain)
    override suspend fun upsert(server: Server) = dao.upsert(
        ServerEntity(server.id.value, server.name, server.baseUrl, server.lastSeen.toEpochMilliseconds()),
    )
    override suspend fun remove(id: ServerId) = dao.delete(id.value)

    private fun toDomain(e: ServerEntity) = Server(ServerId(e.id), e.name, e.baseUrl, Instant.fromEpochMilliseconds(e.lastSeenEpochMs))
}

@ContributesBinding(AppScope::class)
class RoomAccountStore(private val dao: AccountDao) : AccountStore {
    override fun observeAll(): Flow<List<Account>> = dao.observeAll().map { it.map(::toDomain) }
    override suspend fun get(serverId: ServerId, userId: UserId): Account? = dao.get(serverId.value, userId.value)?.let(::toDomain)
    override suspend fun upsert(account: Account, lastUsed: Instant) = dao.upsert(
        AccountEntity(account.serverId.value, account.userId.value, account.name, account.deviceId.value, lastUsed.toEpochMilliseconds()),
    )
    override suspend fun remove(serverId: ServerId, userId: UserId) = dao.delete(serverId.value, userId.value)
    override suspend fun lastUsed(): Account? = dao.lastUsed()?.let(::toDomain)

    private fun toDomain(e: AccountEntity) = Account(
        serverId = ServerId(e.serverId), userId = UserId(e.userId), name = e.name,
        deviceId = DeviceId(e.deviceId),
    )
}

@Singleton
@ContributesBinding(AppScope::class)
class RoomSettingsStore(private val dao: PreferenceDao) : SettingsStore {
    // Another build's row: unknown keys ignored; missing fields and unknown enum values take defaults.
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true; coerceInputValues = true }
    private val mutex = Mutex()
    private val state = MutableStateFlow(runBlocking { load() })
    override val settings: StateFlow<Settings> = state.asStateFlow()

    // Unreadable row (truncated, wrong value type): defaults until the next change rewrites it.
    private suspend fun load(): Settings {
        val row = dao.get(KEY) ?: return Settings()
        return try {
            json.decodeFromString(Settings.serializer(), row)
        } catch (_: SerializationException) {
            Settings()
        }
    }

    private var stored = state.value

    // Readers see a change at once. Writes queue and store the latest settings, so a slider drag waits on no write and makes few.
    override suspend fun update(transform: (Settings) -> Settings) {
        state.update(transform)
        mutex.withLock {
            val latest = state.value
            if (latest != stored) dao.put(PreferenceEntity(KEY, json.encodeToString(Settings.serializer(), latest)))
            stored = latest
        }
    }

    companion object { private const val KEY = "settings" }
}
