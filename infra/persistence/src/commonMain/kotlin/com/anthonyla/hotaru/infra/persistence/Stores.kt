package com.anthonyla.hotaru.infra.persistence

import com.anthonyla.hotaru.application.ports.AccountStore
import com.anthonyla.hotaru.application.ports.ServerStore
import com.anthonyla.hotaru.application.ports.Settings
import com.anthonyla.hotaru.application.ports.SettingsStore
import com.anthonyla.hotaru.application.ports.StoredAccount
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.Server
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import jakarta.inject.Singleton
import kotlin.concurrent.Volatile
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@ContributesBinding(AppScope::class)
class RoomServerStore(private val dao: ServerDao) : ServerStore {
    override fun observeAll(): Flow<List<Server>> = dao.observeAll().map { list -> list.map(::toDomain) }

    override suspend fun get(id: ServerId): Server? = dao.get(id.value)?.let(::toDomain)

    override suspend fun upsert(server: Server) =
        dao.upsert(ServerEntity(server.id.value, server.name, server.baseUrl, server.lastSeen.toEpochMilliseconds()))

    override suspend fun remove(id: ServerId) = dao.delete(id.value)

    private fun toDomain(e: ServerEntity) =
        Server(ServerId(e.id), e.name, e.baseUrl, Instant.fromEpochMilliseconds(e.lastSeenEpochMs))
}

@ContributesBinding(AppScope::class)
class RoomAccountStore(private val dao: AccountDao) : AccountStore {
    override fun observeAll(): Flow<List<Account>> = dao.observeAll().map { it.map(::toDomain) }

    override suspend fun get(serverId: ServerId, userId: UserId): StoredAccount? =
        dao.get(serverId.value, userId.value)?.let {
            StoredAccount(toDomain(it), Instant.fromEpochMilliseconds(it.lastUsedEpochMs))
        }

    override suspend fun upsert(account: Account, lastUsed: Instant) =
        dao.upsert(
            AccountEntity(account.serverId.value, account.userId.value, account.name, lastUsed.toEpochMilliseconds())
        )

    override suspend fun remove(serverId: ServerId, userId: UserId) = dao.delete(serverId.value, userId.value)

    override suspend fun lastUsed(): Account? = dao.lastUsed()?.let(::toDomain)

    private fun toDomain(e: AccountEntity) = Account(ServerId(e.serverId), UserId(e.userId), e.name)
}

private const val KEY = "settings"

@Singleton
@ContributesBinding(AppScope::class)
class RoomSettingsStore(private val dao: PreferenceDao) : SettingsStore {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val mutex = Mutex()
    private val state = MutableStateFlow(Settings())
    override val settings: StateFlow<Settings> = state.asStateFlow()
    @Volatile private var stored: Settings? = null

    override suspend fun load(): Settings = mutex.withLock {
        if (stored == null) {
            val initial = read()
            state.value = initial
            stored = initial
        }
        state.value
    }

    private suspend fun read(): Settings {
        val row = dao.get(KEY) ?: return Settings()
        return try {
            json.decodeFromString(Settings.serializer(), row)
        } catch (_: SerializationException) {
            Settings()
        }
    }

    override suspend fun update(transform: (Settings) -> Settings) {
        if (stored == null) load()
        state.update(transform)
        mutex.withLock {
            val latest = state.value
            if (latest != stored) dao.put(PreferenceEntity(KEY, json.encodeToString(Settings.serializer(), latest)))
            stored = latest
        }
    }
}
