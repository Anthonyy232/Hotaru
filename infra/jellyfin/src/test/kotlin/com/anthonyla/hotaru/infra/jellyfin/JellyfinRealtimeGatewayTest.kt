package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.ports.PlaystateCommand
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.ItemId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.jellyfin.sdk.model.api.GeneralCommand
import org.jellyfin.sdk.model.api.GeneralCommandMessage
import org.jellyfin.sdk.model.api.GeneralCommandType
import org.jellyfin.sdk.model.api.LibraryChangedMessage
import org.jellyfin.sdk.model.api.LibraryUpdateInfo
import org.jellyfin.sdk.model.api.PlayCommand
import org.jellyfin.sdk.model.api.PlayMessage
import org.jellyfin.sdk.model.api.PlayRequest
import org.jellyfin.sdk.model.api.PlaystateCommand as SdkPlaystateCommand
import org.jellyfin.sdk.model.api.PlaystateMessage
import org.jellyfin.sdk.model.api.PlaystateRequest
import org.jellyfin.sdk.model.api.ServerRestartingMessage
import org.jellyfin.sdk.model.api.UserDataChangeInfo
import org.jellyfin.sdk.model.api.UserDataChangedMessage
import org.jellyfin.sdk.model.api.UserItemDataDto

class JellyfinRealtimeGatewayTest {
    @Test
    fun `a malformed id is dropped and the rest of the change set still arrives`() {
        val message =
            LibraryChangedMessage(
                LibraryUpdateInfo(
                    foldersAddedTo = listOf("01234567-89AB-CDEF-0123-456789ABCDEF"),
                    foldersRemovedFrom = emptyList(),
                    itemsAdded = listOf("not-an-id", "0123456789abcdef0123456789abcdef"),
                    itemsRemoved = emptyList(),
                    itemsUpdated = listOf("123456789ABCDEF0123456789ABCDEF0"),
                    collectionFolders = emptyList(),
                    isEmpty = false,
                ),
                UUID.randomUUID(),
            )
        val ids = setOf(ItemId("01234567-89ab-cdef-0123-456789abcdef"), ItemId("12345678-9abc-def0-1234-56789abcdef0"))
        assertEquals(ServerEvent.LibraryChanged(ids), serverEvent(message))
    }

    @Test
    fun `a mixed socket sequence preserves casts, controls and the last watch update per item`() {
        val id = UUID.randomUUID()
        val item = ItemId(id.toString())
        val data =
            UserItemDataDto(
                playbackPositionTicks = 0,
                playCount = 0,
                isFavorite = false,
                played = false,
                key = "k",
                itemId = id,
            )
        val sequence =
            listOf(
                    PlayMessage(
                        PlayRequest(
                            itemIds = listOf(id, id),
                            playCommand = PlayCommand.PLAY_NOW,
                            controllingUserId = id,
                        ),
                        id,
                    ),
                    PlaystateMessage(PlaystateRequest(SdkPlaystateCommand.PAUSE), id),
                    UserDataChangedMessage(UserDataChangeInfo(id, listOf(data, data.copy(played = true))), id),
                    ServerRestartingMessage(id),
                )
                .mapNotNull(::serverEvent)
        assertEquals(listOf(item, item), assertIs<ServerEvent.Play>(sequence[0]).itemIds)
        assertEquals(PlaystateCommand.Pause, assertIs<ServerEvent.Playstate>(sequence[1]).command)
        assertEquals(true, assertIs<ServerEvent.UserDataChanged>(sequence[2]).changes[item]?.isPlayed)
        assertEquals(ServerEvent.ServerStopping, sequence[3])
    }

    @Test
    fun `subtitle commands read -1 as off and skip an unreadable index`() {
        val id = UUID.randomUUID()
        fun select(index: String): ServerEvent? {
            val command = GeneralCommand(GeneralCommandType.SET_SUBTITLE_STREAM_INDEX, id, mapOf("Index" to index))
            return serverEvent(GeneralCommandMessage(command, id))
        }
        assertEquals(ServerEvent.SelectSubtitle(null), select("-1"))
        assertEquals(ServerEvent.SelectSubtitle(3), select("3"))
        assertNull(select("three"))
    }
}
