package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.ItemId
import org.jellyfin.sdk.model.api.LibraryChangedMessage
import org.jellyfin.sdk.model.api.LibraryUpdateInfo
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class JellyfinRealtimeGatewayTest {
    @Test
    fun `a malformed id is dropped and the rest of the change set still arrives`() {
        val message = LibraryChangedMessage(
            LibraryUpdateInfo(
                foldersAddedTo = emptyList(), foldersRemovedFrom = emptyList(), itemsAdded = listOf("not-an-id", "0123456789abcdef0123456789abcdef"),
                itemsRemoved = emptyList(), itemsUpdated = emptyList(), collectionFolders = emptyList(), isEmpty = false,
            ),
            UUID.randomUUID(),
        )
        assertEquals(ServerEvent.LibraryChanged(setOf(ItemId("01234567-89ab-cdef-0123-456789abcdef"))), libraryChanged(message))
    }
}
