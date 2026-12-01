package com.anthonyla.hotaru.application.library

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val ITEM_FRESHNESS = 10.minutes

/** Per user: an item carries its user's favourite, played state and resume point. */
@Singleton
class ItemCache @Inject constructor(private val clock: Clock) {
    private data class Key(val serverId: ServerId, val userId: UserId, val itemId: ItemId)
    private class Entry(val item: MediaItem, val fetchedAt: Instant)

    private val entries = ConcurrentHashMap<Key, Entry>()

    fun get(serverId: ServerId, userId: UserId, id: ItemId): MediaItem? =
        entries[Key(serverId, userId, id)]?.takeIf { clock.now() - it.fetchedAt < ITEM_FRESHNESS }?.item

    fun put(serverId: ServerId, userId: UserId, item: MediaItem) {
        entries[Key(serverId, userId, item.id)] = Entry(item, clock.now())
    }

    /** Drops [ids] for every user of the server. */
    fun invalidate(serverId: ServerId, ids: Set<ItemId>) {
        entries.keys.removeIf { it.serverId == serverId && it.itemId in ids }
    }

    fun forget(serverId: ServerId, userId: UserId) {
        entries.keys.removeIf { it.serverId == serverId && it.userId == userId }
    }
}
