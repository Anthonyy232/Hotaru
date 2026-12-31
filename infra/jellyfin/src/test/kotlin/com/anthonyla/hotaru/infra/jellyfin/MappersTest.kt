package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.domain.CollectionType
import com.anthonyla.hotaru.domain.ImageRef
import com.anthonyla.hotaru.domain.ImageType
import com.anthonyla.hotaru.domain.SubtitleChoice
import com.anthonyla.hotaru.domain.SubtitleStream
import com.anthonyla.hotaru.domain.TextSubtitleFormat
import com.anthonyla.hotaru.infra.jellyfin.Mappers.itemId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType as SdkCollectionType
import org.jellyfin.sdk.model.api.ImageType as SdkImageType
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.UserItemDataDto

class MappersTest {
    private fun dto(type: BaseItemKind = BaseItemKind.MOVIE) =
        BaseItemDto(id = UUID.randomUUID(), type = type, name = "Item")

    @Test
    fun `position zero is no resume point`() {
        val data =
            UserItemDataDto(
                playbackPositionTicks = 0,
                playCount = 0,
                isFavorite = false,
                played = false,
                key = "k",
                itemId = UUID.randomUUID(),
            )
        assertNull(Mappers.userData(data).resumePosition)
    }

    @Test
    fun `runtime zero is no runtime`() {
        assertNull(Mappers.item(dto(BaseItemKind.SERIES).copy(runTimeTicks = 0)).runtime)
    }

    @Test
    fun `subtitle choices round trip through the server index`() {
        assertEquals(SubtitleChoice.Default, Mappers.subtitleChoice(null))
        assertEquals(SubtitleChoice.Off, Mappers.subtitleChoice(-1))
        assertEquals(SubtitleChoice.Stream(2), Mappers.subtitleChoice(2))
        listOf(null, -1, 2).forEach { assertEquals(it, Mappers.subtitleIndex(Mappers.subtitleChoice(it))) }
    }

    @Test
    fun `primary image falls back to the series, then the parent`() {
        val series = UUID.randomUUID()
        val parent = UUID.randomUUID()
        val episode =
            dto(BaseItemKind.EPISODE).copy(parentPrimaryImageItemId = parent, parentPrimaryImageTag = "parent")
        assertEquals(ImageRef(parent.itemId(), ImageType.Primary, "parent"), Mappers.images(episode).primary)
        val withSeries = episode.copy(seriesId = series, seriesPrimaryImageTag = "series")
        assertEquals(ImageRef(series.itemId(), ImageType.Primary, "series"), Mappers.images(withSeries).primary)
        val own = withSeries.copy(imageTags = mapOf(SdkImageType.PRIMARY to "own"))
        assertEquals(ImageRef(own.id.itemId(), ImageType.Primary, "own"), Mappers.images(own).primary)
    }

    @Test
    fun `backdrop is the item's own first, else its parent's`() {
        val parent = UUID.randomUUID()
        val episode =
            dto(BaseItemKind.EPISODE)
                .copy(parentBackdropItemId = parent, parentBackdropImageTags = listOf("parent", "parent-2"))
        assertEquals(ImageRef(parent.itemId(), ImageType.Backdrop, "parent"), Mappers.images(episode).backdrop)
        val own = episode.copy(backdropImageTags = listOf("own", "own-2"))
        assertEquals(ImageRef(own.id.itemId(), ImageType.Backdrop, "own"), Mappers.images(own).backdrop)
    }

    @Test
    fun `thumb is the item's own first, else its parent's`() {
        val parent = UUID.randomUUID()
        val episode = dto(BaseItemKind.EPISODE).copy(parentThumbItemId = parent, parentThumbImageTag = "parent")
        assertEquals(ImageRef(parent.itemId(), ImageType.Thumb, "parent"), Mappers.images(episode).thumb)
        val own = episode.copy(imageTags = mapOf(SdkImageType.THUMB to "own"))
        assertEquals(ImageRef(own.id.itemId(), ImageType.Thumb, "own"), Mappers.images(own).thumb)
    }

    @Test
    fun `libraries with nothing to watch are left out`() {
        listOf(SdkCollectionType.MUSIC, SdkCollectionType.BOOKS, SdkCollectionType.PHOTOS, SdkCollectionType.LIVETV)
            .forEach {
                assertNull(Mappers.view(dto(BaseItemKind.COLLECTION_FOLDER).copy(collectionType = it)), "$it")
            }
        assertEquals(CollectionType.Mixed, Mappers.view(dto(BaseItemKind.COLLECTION_FOLDER))?.collectionType)
    }

    @Test
    fun `subtitle format comes from the delivery url's extension, not its query`() {
        val stream =
            MediaStream(
                type = MediaStreamType.SUBTITLE,
                index = 3,
                isInterlaced = false,
                isDefault = false,
                isForced = false,
                isHearingImpaired = false,
                isOriginal = false,
                isExternal = true,
                isTextSubtitleStream = true,
                supportsExternalStream = true,
                deliveryUrl = "/Videos/abc/abc/Subtitles/3/0/Stream.srt?ApiKey=x.vtt",
            )
        assertEquals(TextSubtitleFormat.SubRip, assertIs<SubtitleStream>(Mappers.stream(stream)).deliveryFormat)
    }

    @Test
    fun `only a file on this server is local`() {
        val file =
            MediaSourceInfo(
                protocol = MediaProtocol.FILE,
                id = "source",
                type = MediaSourceType.DEFAULT,
                isRemote = false,
                readAtNativeFramerate = false,
                ignoreDts = false,
                ignoreIndex = false,
                genPtsInput = false,
                supportsTranscoding = true,
                supportsDirectStream = true,
                supportsDirectPlay = true,
                isInfiniteStream = false,
                requiresOpening = false,
                requiresClosing = false,
                requiresLooping = false,
                supportsProbing = true,
                hasSegments = false,
                transcodingSubProtocol = MediaStreamProtocol.HTTP,
            )
        assertTrue(Mappers.source(file).isLocalFile)
        assertEquals(8_000_000, Mappers.source(file.copy(bitrate = 8_000_000)).bitrate)
        assertFalse(Mappers.source(file.copy(isRemote = true)).isLocalFile)
        assertFalse(Mappers.source(file.copy(protocol = MediaProtocol.HTTP)).isLocalFile)
    }
}
