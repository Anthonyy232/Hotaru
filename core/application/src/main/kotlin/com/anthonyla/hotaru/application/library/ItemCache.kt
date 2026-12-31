package com.anthonyla.hotaru.application.library

import com.anthonyla.hotaru.application.Outcome
import com.anthonyla.hotaru.application.onSuccess
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.UserId
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MAX_ITEMS = 128
private val ITEM_FRESHNESS = 10.minutes

@Singleton
class ItemCache @Inject constructor(private val clock: Clock) {
    private data class Key(val serverId: ServerId, val userId: UserId, val itemId: ItemId)

    private class Entry(val item: MediaItem, val fetchedAt: Instant)

    private val pending = mutableMapOf<Key, Any>()
    private val entries =
        object : LinkedHashMap<Key, Entry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ItemCache.Entry>): Boolean =
                size > MAX_ITEMS
        }

    internal suspend fun getOrLoad(
        serverId: ServerId,
        userId: UserId,
        id: ItemId,
        load: suspend () -> Outcome<MediaItem>,
    ): Outcome<MediaItem> {
        val key = Key(serverId, userId, id)
        val request =
            synchronized(this) {
                get(key)?.let {
                    return it.success()
                }
                Any().also { pending[key] = it }
            }
        try {
            return load().onSuccess { item ->
                synchronized(this) {
                    if (pending[key] === request) put(serverId, userId, item)
                }
            }
        } finally {
            synchronized(this) { pending.remove(key, request) }
        }
    }

    @Synchronized
    internal fun get(serverId: ServerId, userId: UserId, id: ItemId): MediaItem? = get(Key(serverId, userId, id))

    private fun get(key: Key): MediaItem? {
        val entry = entries[key] ?: return null
        if (clock.now() - entry.fetchedAt < ITEM_FRESHNESS) return entry.item
        entries.remove(key)
        return null
    }

    @Synchronized
    internal fun put(serverId: ServerId, userId: UserId, item: MediaItem) {
        entries[Key(serverId, userId, item.id)] = Entry(item, clock.now())
    }

    private fun discard(matches: (Key) -> Boolean) {
        entries.keys.removeIf(matches)
        pending.keys.removeIf(matches)
    }

    @Synchronized
    fun invalidate(serverId: ServerId, ids: Set<ItemId>) {
        discard { it.serverId == serverId && it.itemId in ids }
    }

    @Synchronized
    fun forget(serverId: ServerId, userId: UserId) {
        discard { it.serverId == serverId && it.userId == userId }
    }
}
