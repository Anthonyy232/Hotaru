package com.anthonyla.hotaru.presentation.library

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.withUserData

internal fun MediaItem.withUserData(changes: Map<ItemId, UserData>): MediaItem {
    val data = changes[id] ?: return this
    return if (data == userData) this else withUserData(data)
}

internal inline fun <reified T : MediaItem> List<T>.withUserData(changes: Map<ItemId, UserData>): List<T> {
    var updated: MutableList<T>? = null
    forEachIndexed { index, item ->
        val next = item.withUserData(changes)
        if (next !== item) {
            if (updated == null) updated = toMutableList()
            updated[index] = next as T
        }
    }
    return updated ?: this
}
