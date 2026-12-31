package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.ports.EpisodeListing
import com.anthonyla.hotaru.application.ports.Page
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.GenericItem
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.Season
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.presentation.library.DetailIntent
import com.anthonyla.hotaru.presentation.library.EpisodeRowContent
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelTest {
    @Test
    fun `a failed episode listing offers retry and recovers the queue`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.fake.episodeListingFailing = true
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()
        assertEquals("Can't reach the server: fake episodes.", vm.state.value.error)
        assertFalse(vm.state.value.isLoading)

        h.fake.episodeListingFailing = false
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(Fixtures.episodes, vm.state.value.listedEpisodes)
    }

    @Test
    fun `an empty series loads without an error`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val series = Fixtures.signalLost.copy(id = ItemId("empty"))
        h.fake.items[series.id] = series
        h.signedIn()
        val vm = detailViewModel(h, series.id)
        runCurrent()
        assertEquals(series, vm.state.value.item)
        assertNull(vm.state.value.error)
        assertFalse(vm.state.value.canPlay)
    }

    @Test
    fun `only the selected empty season shows an empty message and the series stays playable`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val episode = h.addSecondSeason()
        h.fake.items.remove(episode.id)
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()

        vm.onIntent(DetailIntent.SelectSeason(vm.state.value.seasons.last().id))
        assertTrue(vm.state.value.showEmptySeason)
        assertEquals(Fixtures.episodes[1].id, vm.state.value.playTarget?.id)

        vm.onIntent(DetailIntent.SelectSeason(Fixtures.season1.id))
        assertFalse(vm.state.value.showEmptySeason)
        assertEquals(Fixtures.episodes, vm.state.value.listedEpisodes)
    }

    @Test
    fun `missing season tabs leave the queue playable and retry restores the tabs`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val episode = h.addSecondSeason()
        h.fake.seasonsFailing = true
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()
        assertTrue(vm.state.value.canPlay)
        assertEquals(Fixtures.episodes, vm.state.value.listedEpisodes)
        assertEquals("Can't reach the server: fake seasons.", vm.state.value.error)

        h.fake.seasonsFailing = false
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertNull(vm.state.value.error)
        val second = vm.state.value.seasons.last()
        vm.onIntent(DetailIntent.SelectSeason(second.id))
        runCurrent()
        assertEquals(episode, vm.state.value.listedEpisodes.single())

        h.fake.seasonsFailing = true
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertEquals(second, vm.state.value.seasons.last())
        assertEquals(episode, vm.state.value.listedEpisodes.single())
        assertEquals("Can't reach the server: fake seasons.", vm.state.value.error)

        h.fake.items.remove(episode.id)
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertEquals(Fixtures.episodes, vm.state.value.listedEpisodes)
        assertEquals(listOf(Fixtures.season1), vm.state.value.seasons)
    }

    @Test
    fun `a failed index refresh keeps the selected season and watch changes through automatic retries`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val episode = h.addSecondSeason()
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()
        vm.onIntent(DetailIntent.SelectSeason(requireNotNull(episode.seasonId)))
        runCurrent()
        h.fake.episodeListingFailing = true
        h.socketReconnects()
        runCurrent()
        assertNull(vm.state.value.error)
        h.setPlayed(episode.id, true)
        advanceTimeBy(8.seconds)
        runCurrent()

        assertEquals("Can't reach the server: fake episodes.", vm.state.value.error)
        assertTrue(vm.state.value.listedEpisodes.single().isPlayed)
        assertEquals(4, vm.state.value.episodes.size)
        assertEquals(2, vm.state.value.seasons.size)
    }

    private fun ApplicationHarness.addSecondSeason(): Episode {
        val series = Fixtures.signalLost.copy(seasonCount = 2, episodeCount = 99)
        val season = Season(ItemId("s2"), "Season 2")
        val episode = Fixtures.episodes.last().copy(id = ItemId("s2e1"), seasonId = season.id, parentIndexNumber = 2)
        fake.items[series.id] = series
        fake.items[season.id] = season
        fake.parents[season.id] = series.id
        fake.items[episode.id] = episode
        return episode
    }

    @Test
    fun `switching seasons cancels a pending artwork retry`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val episode = h.addSecondSeason()
        val seasonId = requireNotNull(episode.seasonId)
        h.fake.seasonDetailsFailing = true
        h.signedIn()
        runCurrent()
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()
        h.fake.seasonDetailsFailing = false
        vm.onIntent(DetailIntent.SelectSeason(seasonId))
        advanceTimeBy(8.seconds)
        runCurrent()

        assertEquals(episode.images, vm.state.value.listedEpisodes.single().images)
        assertEquals(
            listOf(
                EpisodeListing.Index,
                EpisodeListing.SeasonDetails(Fixtures.season1.id),
                EpisodeListing.SeasonDetails(seasonId),
            ),
            h.fake.episodeRequests,
        )
    }

    @Test
    fun `season artwork retries without replacing a watch update`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val series = Fixtures.signalLost.copy(seasonCount = 2, episodeCount = 99)
        h.fake.items[series.id] = series
        h.fake.seasonDetailsFailing = true
        h.signedIn()
        runCurrent()
        h.fake.events.emit(ServerEvent.Connection(isConnected = true))
        runCurrent()
        val vm = detailViewModel(h, series.id)
        runCurrent()
        val episode = Fixtures.episodes[1]
        assertEquals(2, h.fake.episodeRequests.size)
        h.setPlayed(episode.id, true)
        h.fake.seasonDetailsFailing = false
        advanceTimeBy(1.seconds)
        runCurrent()

        assertEquals(episode.images, vm.state.value.episodes[1].images)
        assertTrue(vm.state.value.episodes[1].isPlayed)
        assertEquals(3, h.fake.episodeRequests.size)
    }

    @Test
    fun `series detail plays the first unwatched episode and queues the rest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()
        val state = vm.state.value
        assertEquals(1, state.children.size)
        assertEquals(3, state.episodes.size)
        assertEquals(listOf<EpisodeListing>(EpisodeListing.Full), h.fake.episodeRequests)
        assertEquals(Fixtures.episodes[1].id, state.nextUp?.id)
        assertTrue(state.canPlay)
        assertEquals("Play S01E02", state.playLabel)
        val effects = effectsOf(vm)
        vm.onIntent(DetailIntent.Play)
        val play = assertIs<ScreenEffect.Play>(effects.single())
        assertEquals(Fixtures.episodes[1].id, play.item.id)
        assertEquals(Fixtures.episodes.map { it.id }, play.queue.map { it.id })

        vm.onIntent(DetailIntent.PlayEpisode(state.listedEpisodes.last()))
        assertEquals(ScreenEffect.Play(Fixtures.episodes.last(), queue = Fixtures.episodes), effects.last())
    }

    @Test
    fun `a large series keeps its queue and watch updates while loading only visited seasons`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val series = Fixtures.signalLost.copy(seasonCount = 3, episodeCount = 99)
        val seasons = listOf(Fixtures.season1, Season(ItemId("s2"), "Season 2"), Season(ItemId("s3"), "Specials"))
        h.fake.items[series.id] = series
        for (season in seasons) {
            h.fake.items[season.id] = season
            h.fake.parents[season.id] = series.id
        }
        val extra =
            List(96) { i ->
                val special = i == 0
                Episode(
                    ItemId("more-$i"),
                    "Episode $i",
                    overview = "Story $i",
                    indexNumber = i,
                    parentIndexNumber = if (special) 0 else 2,
                    seriesId = series.id,
                    seasonId = if (special) seasons[2].id else seasons[1].id,
                )
            }
        extra.forEach { h.fake.items[it.id] = it }
        h.fake.episodesDelay = 1.seconds
        h.signedIn()
        val vm = detailViewModel(h, series.id)
        runCurrent()
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(99, vm.state.value.episodes.size)
        assertEquals(Fixtures.episodes[1].id, vm.state.value.playTarget?.id)
        assertEquals(
            listOf(EpisodeListing.Index, EpisodeListing.SeasonDetails(seasons.first().id)),
            h.fake.episodeRequests,
        )

        vm.onIntent(DetailIntent.SelectSeason(seasons[1].id))
        runCurrent()
        vm.onIntent(DetailIntent.SelectSeason(seasons[1].id))
        runCurrent()
        assertEquals(3, h.fake.episodeRequests.size)
        h.setPlayed(extra[1].id, true)
        runCurrent()
        assertNull(vm.state.value.listedEpisodes.first().overview)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals("Story 1", vm.state.value.listedEpisodes.first().overview)
        assertTrue(vm.state.value.listedEpisodes.first().isPlayed)
        assertNull(vm.state.value.episodes.first { it.id == extra[0].id }.overview)
        val effects = effectsOf(vm)
        vm.onIntent(DetailIntent.Play)
        val queue = assertIs<ScreenEffect.Play>(effects.single()).queue
        assertEquals(99, queue.size)
        assertEquals(extra[0].id, queue.first().id)
        assertEquals(extra.last().id, queue.last().id)

        vm.onIntent(DetailIntent.SelectSeason(seasons[0].id))
        advanceTimeBy(1.seconds)
        runCurrent()
        vm.onIntent(DetailIntent.SelectSeason(seasons[1].id))
        runCurrent()
        assertEquals("Story 1", vm.state.value.listedEpisodes.first().overview)
        assertEquals(4, h.fake.episodeRequests.size)
    }

    @Test
    fun `a new series loads the selected season once and defers the rest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val series =
            Fixtures.signalLost.copy(seasonCount = 2, episodeCount = 63, userData = UserData(unplayedItemCount = 62))
        val season2 = Season(ItemId("s2"), "Season 2")
        h.fake.items[series.id] = series
        h.fake.items[season2.id] = season2
        h.fake.parents[season2.id] = series.id
        repeat(60) { n ->
            val id = ItemId("s2-$n")
            h.fake.items[id] =
                Episode(
                    id,
                    "Episode $n",
                    overview = "Part $n",
                    seriesId = series.id,
                    seasonId = season2.id,
                    parentIndexNumber = 2,
                    indexNumber = n + 1,
                )
        }
        h.signedIn()
        val vm = detailViewModel(h, series.id)
        runCurrent()
        assertEquals(
            listOf(EpisodeListing.Index, EpisodeListing.SeasonDetails(Fixtures.season1.id)),
            h.fake.episodeRequests,
        )
        assertEquals(Fixtures.episodes, vm.state.value.listedEpisodes)
        assertEquals(63, vm.state.value.episodes.size)
        assertNull(vm.state.value.episodes.last().overview)

        vm.onIntent(DetailIntent.SelectSeason(season2.id))
        runCurrent()
        assertEquals(EpisodeListing.SeasonDetails(season2.id), h.fake.episodeRequests.last())
        assertEquals("Part 59", vm.state.value.listedEpisodes.last().overview)
        assertEquals(60, vm.state.value.listedEpisodes.size)
        vm.onIntent(DetailIntent.SelectSeason(Fixtures.season1.id))
        runCurrent()
        assertEquals(Fixtures.episodes, vm.state.value.listedEpisodes)
        assertEquals(3, h.fake.episodeRequests.size)
    }

    @Test
    fun `play from start ignores the resume point`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val shell = shell(h)
        shell.backStack.push(Route.Item(Fixtures.auroraDrift.id))
        val vm =
            shell.viewModel(shell.backStack.state.value.stack.last()) { detailViewModel(h, Fixtures.auroraDrift.id) }
        runCurrent()
        vm.onIntent(DetailIntent.Play)
        runCurrent()
        assertEquals(Fixtures.auroraDrift.userData?.resumePosition, h.playback.current.value?.plan?.startAt)

        vm.onIntent(DetailIntent.PlayFromStart)
        runCurrent()
        assertEquals(Ticks.ZERO, h.playback.current.value?.plan?.startAt)
    }

    @Test
    fun `a watch change during folder loading survives in contents and the queue`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val folder = GenericItem(ItemId("trails"), ItemKind.Folder, "Trails", isFolder = true)
        val video = GenericItem(ItemId("ridge"), ItemKind.Video, "Ridge")
        h.fake.items += listOf(folder, video).associateBy { it.id }
        h.fake.parents[video.id] = folder.id
        h.signedIn()
        h.fake.itemDelay = 1.seconds
        val vm = detailViewModel(h, folder.id)
        val effects = effectsOf(vm)
        runCurrent()
        h.fake.events.emit(ServerEvent.UserDataChanged(mapOf(video.id to UserData(isPlayed = true))))
        advanceTimeBy(1.seconds)
        runCurrent()

        assertTrue(vm.state.value.childCards.single().isPlayed)
        vm.onIntent(DetailIntent.Play)
        assertTrue(assertIs<ScreenEffect.Play>(effects.single()).queue.single().isPlayed)
    }

    @Test
    fun `a cached folder with unavailable contents offers retry instead of appearing empty`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val folder = GenericItem(ItemId("parks"), ItemKind.Folder, "Parks", isFolder = true)
        h.fake.items[folder.id] = folder
        h.signedIn()
        h.loadItemDetail(folder.id)
        h.fake.isOffline = true
        val vm = detailViewModel(h, folder.id)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)

        h.fake.isOffline = false
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(folder, vm.state.value.item)
    }

    @Test
    fun `overlapping folder pages advance by raw count and queue each video once`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val folder = GenericItem(ItemId("parks"), ItemKind.Folder, "Parks", isFolder = true)
        val videos = (1..4).map { Movie(ItemId("park-$it"), "Park $it") }
        h.fake.items[folder.id] = folder
        h.fake.deliverPage = { query, _ ->
            when (query.startIndex) {
                0 -> Page(videos.take(2), 4)
                2 -> Page(videos.subList(1, 3), 5)
                4 -> Page(videos.takeLast(1), 5)
                else -> error("Unexpected offset ${query.startIndex}")
            }
        }
        h.signedIn()
        val vm = detailViewModel(h, folder.id)
        val effects = effectsOf(vm)
        runCurrent()
        assertEquals(videos, vm.state.value.childCards)
        vm.onIntent(DetailIntent.Play)
        assertEquals(ScreenEffect.Play(videos.first(), queue = videos), effects.single())
    }

    @Test
    fun `a playlist keeps both occurrences and plays from the selected card`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val playlist = GenericItem(ItemId("mix"), ItemKind.Playlist, "Mix", isFolder = true)
        val first = Fixtures.auroraDrift
        val last = Fixtures.neonTide
        val middle = Fixtures.glassOrbit3D
        val entries = listOf(first, Fixtures.signalLost, middle, first, last)
        h.fake.items[playlist.id] = playlist
        h.fake.deliverPage = { _, _ -> Page(entries, entries.size) }
        h.signedIn()
        val vm = detailViewModel(h, playlist.id)
        val effects = effectsOf(vm)
        runCurrent()
        assertEquals(entries, vm.state.value.childCards)
        vm.onIntent(DetailIntent.OpenChild(entries[0], 0))
        vm.onIntent(DetailIntent.OpenChild(entries[3], 3))
        assertEquals(
            listOf(
                ScreenEffect.Play(first, queue = listOf(first, middle, first, last)),
                ScreenEffect.Play(first, queue = listOf(first, last)),
            ),
            effects,
        )

        shell(h).handle(effects.last())
        runCurrent()
        h.playback.next()
        runCurrent()
        assertEquals(last.id, h.playback.current.value?.plan?.item?.id)
    }

    @Test
    fun `a folder lists and queues videos across the first 500 in server order`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val folder = GenericItem(ItemId("tours"), ItemKind.Folder, "Tours", isFolder = true)
        val videos = (1001..1501).map { GenericItem(ItemId("tour-$it"), ItemKind.Video, "Tour $it") }
        h.fake.items[folder.id] = folder
        h.fake.items += videos.reversed().associateBy { it.id }
        h.fake.parents += videos.associate { it.id to folder.id }
        h.signedIn()
        val vm = detailViewModel(h, folder.id)
        val effects = effectsOf(vm)
        runCurrent()

        val cards = vm.state.value.childCards
        assertEquals(videos, cards)
        vm.onIntent(DetailIntent.Play)
        vm.onIntent(DetailIntent.OpenChild(cards[499], 499))
        vm.onIntent(DetailIntent.OpenChild(cards.last(), cards.lastIndex))
        assertEquals(
            listOf(
                ScreenEffect.Play(videos.first(), queue = videos),
                ScreenEffect.Play(videos[499], queue = videos.takeLast(2)),
                ScreenEffect.Play(videos.last(), queue = listOf(videos.last())),
            ),
            effects,
        )
    }

    @Test
    fun `a collection plays and queues its videos, skipping folders, and opens a folder`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val box = GenericItem(ItemId("box"), ItemKind.BoxSet, "Box", isFolder = true)
        val extras = GenericItem(ItemId("box-extras"), ItemKind.Folder, "Extras", isFolder = true)
        val first = Movie(ItemId("box-first"), "First")
        val second = Movie(ItemId("box-second"), "Second")
        h.fake.items += listOf(box, extras, first, second).associateBy { it.id }
        h.fake.parents += listOf(extras, first, second).associate { it.id to box.id }
        h.signedIn()
        val vm = detailViewModel(h, box.id)
        val effects = effectsOf(vm)
        runCurrent()

        vm.onIntent(DetailIntent.Play)
        vm.onIntent(DetailIntent.OpenChild(second, 2))
        vm.onIntent(DetailIntent.OpenChild(extras, 0))
        val queue = listOf(first, second)
        assertEquals(
            listOf(
                ScreenEffect.Play(first, queue = queue),
                ScreenEffect.Play(second, queue = listOf(second)),
                ScreenEffect.OpenItem(extras.id),
            ),
            effects,
        )
    }

    @Test
    fun `a stopped playback moves the resume point with no server event, and a reconnect reloads the rest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.auroraDrift.id)
        runCurrent()
        h.play(PlaybackRequest(Fixtures.auroraDrift))
        runCurrent()

        h.players.last.seekTo(52.minutes.ticks)
        h.playback.stop()
        runCurrent()
        assertEquals(52.minutes.ticks, vm.state.value.item?.userData?.resumePosition)

        h.fake.updateUserData(Fixtures.auroraDrift.id) { it.copy(isFavorite = true) }
        h.socketReconnects()
        runCurrent()
        assertTrue(vm.state.value.isFavorite)
    }

    @Test
    fun `a detail parked under another tab waits until it shows again to reload after a reconnect`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val shell = shell(h)
        shell.backStack.replaceAll(Route.Home)
        shell.handle(ScreenEffect.OpenItem(Fixtures.auroraDrift.id))
        val vm =
            shell.viewModel(shell.backStack.state.value.stack.last()) {
                detailViewModel(h, Fixtures.auroraDrift.id, it)
            }
        runCurrent()
        shell.backStack.openTopLevel(Route.Search)

        h.fake.updateUserData(Fixtures.auroraDrift.id) { it.copy(isFavorite = true) }
        h.socketReconnects()
        runCurrent()
        assertFalse(vm.state.value.isFavorite)

        shell.backStack.openTopLevel(Route.Home)
        runCurrent()
        assertTrue(vm.state.value.isFavorite)
    }

    @Test
    fun `a refresh that finishes after a newer one is dropped`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.itemDelay = 2.seconds
        val vm = detailViewModel(h, Fixtures.auroraDrift.id)
        advanceTimeBy(1.seconds)
        runCurrent()

        h.fake.itemDelay = Duration.ZERO
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.item?.id)

        h.fake.items.remove(Fixtures.auroraDrift.id)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.item?.id)
    }

    @Test
    fun `a failed detail load can be retried, and a failed favorite says why`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.fake.isOffline = true
        val vm = detailViewModel(h, Fixtures.auroraDrift.id)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)

        h.fake.isOffline = false
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.item?.id)
        assertFalse(vm.state.value.isFavorite)

        h.fake.isOffline = true
        vm.onIntent(DetailIntent.ToggleFavorite)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.userDataError)
        h.fake.isOffline = false
        vm.onIntent(DetailIntent.ToggleFavorite)
        runCurrent()
        assertNull(vm.state.value.userDataError)
        assertTrue(vm.state.value.isFavorite)
    }

    @Test
    fun `series detail lists the next-up season's episodes under season tabs`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val series = Fixtures.signalLost
        val season2 = Season(ItemId("season-signal-2"), "Season 2")
        val echo =
            Episode(
                ItemId("ep-signal-2-1"),
                "Echo",
                indexNumber = 1,
                parentIndexNumber = 2,
                seriesId = series.id,
                seriesName = series.name,
                seasonId = season2.id,
            )
        listOf(season2, echo).forEach { h.fake.items[it.id] = it }
        h.fake.parents[season2.id] = series.id
        h.signedIn()
        val vm = detailViewModel(h, series.id)
        runCurrent()
        assertEquals(listOf(Fixtures.season1.id, season2.id), vm.state.value.seasons.map { it.id })
        assertTrue(vm.state.value.childCards.isEmpty())
        assertEquals(Fixtures.episodes.map { it.id }, vm.state.value.listedEpisodes.map { it.id })

        vm.onIntent(DetailIntent.SelectSeason(season2.id))
        assertEquals(listOf(echo.id), vm.state.value.listedEpisodes.map { it.id })
        assertEquals("1. Echo", EpisodeRowContent.of(vm.state.value.listedEpisodes.single()).title)

        vm.onIntent(DetailIntent.SelectSeason(Fixtures.season1.id))
        h.setPlayed(Fixtures.episodes[1].id, true)
        runCurrent()
        assertEquals(true, vm.state.value.listedEpisodes[1].userData?.isPlayed)
        assertEquals("Play S01E03", vm.state.value.playLabel)
    }
}
