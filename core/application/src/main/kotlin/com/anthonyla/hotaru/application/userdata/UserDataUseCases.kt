package com.anthonyla.hotaru.application.userdata

import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.library.ItemCache
import com.anthonyla.hotaru.application.ports.UserDataGateway
import com.anthonyla.hotaru.application.session.ActiveSession
import com.anthonyla.hotaru.application.session.SessionManager
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.UserData
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

@Singleton
class UserDataEvents @Inject constructor(private val cache: ItemCache, private val sessions: SessionManager) {
    private val _changes = MutableSharedFlow<Pair<ItemId, UserData>>(extraBufferCapacity = 64)
    val changes: SharedFlow<Pair<ItemId, UserData>> = _changes.asSharedFlow()

    suspend fun publish(owner: ActiveSession, changes: Map<ItemId, UserData>) {
        cache.invalidate(owner.server.id, changes.keys)
        if (sessions.active.value !== owner) return
        changes.forEach { (id, data) -> _changes.emit(id to data) }
    }
}

class SetFavorite @Inject constructor(private val sessions: SessionManager, private val events: UserDataEvents) {
    suspend operator fun invoke(id: ItemId, favorite: Boolean): Outcome<UserData> =
        sessions.changeUserData(id, events) { it.setFavorite(id, favorite) }
}

class SetPlayed @Inject constructor(private val sessions: SessionManager, private val events: UserDataEvents) {
    suspend operator fun invoke(id: ItemId, played: Boolean): Outcome<UserData> =
        sessions.changeUserData(id, events) { it.setPlayed(id, played) }
}

/** Only this item changes here; parent counts refresh through the server's UserDataChanged event. */
private suspend inline fun SessionManager.changeUserData(
    id: ItemId,
    events: UserDataEvents,
    change: (UserDataGateway) -> Outcome<UserData>,
): Outcome<UserData> = withSession { active ->
    change(active.connection.userData).onSuccess { events.publish(active, mapOf(id to it)) }
}
