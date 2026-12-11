package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.playback.PlaybackRequest
import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.Episode
import com.anthonyla.hotaru.domain.GenericItem
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.ItemKind
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.Season
import com.anthonyla.hotaru.domain.Ticks
import com.anthonyla.hotaru.domain.ticks
import com.anthonyla.hotaru.presentation.library.DetailIntent
import com.anthonyla.hotaru.presentation.library.EpisodeRowContent
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelTest {
    @Test
    fun `series detail plays the first unwatched episode and queues the rest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.signalLost.id)
        runCurrent()
        val state = vm.state.value
        assertEquals(1, state.children.size)
        assertEquals(3, state.episodes.size)
        assertEquals(Fixtures.episodes[1].id, state.nextUp?.id)
        assertTrue(state.canPlay)
        assertEquals("Play S01E02", state.playLabel)
        val effects = effectsOf(vm)
        vm.onIntent(DetailIntent.Play)
        val play = assertIs<ScreenEffect.Play>(effects.single())
        assertEquals(Fixtures.episodes[1].id, play.item.id)
        assertEquals(Fixtures.episodes.map { it.id }, play.queue.map { it.id })
    }

    @Test
    fun `play from start ignores the resume point`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val shell = shell(h)
        shell.backStack.push(Route.Item(Fixtures.auroraDrift.id))
        val vm = shell.viewModel(shell.backStack.state.value.stack.last()) { detailViewModel(h, Fixtures.auroraDrift.id) }
        runCurrent()
        vm.onIntent(DetailIntent.Play)
        runCurrent()
        assertEquals(Fixtures.auroraDrift.userData?.resumePosition, h.playback.current.value?.plan?.startAt)

        vm.onIntent(DetailIntent.PlayFromStart)
        runCurrent()
        assertEquals(Ticks.ZERO, h.playback.current.value?.plan?.startAt)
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
        vm.onIntent(DetailIntent.OpenChild(second))
        vm.onIntent(DetailIntent.OpenChild(extras))
        val queue = listOf(first, second)
        assertEquals(
            listOf(ScreenEffect.Play(first, queue = queue), ScreenEffect.Play(second, queue = queue), ScreenEffect.OpenItem(extras.id)),
            effects,
        )
    }

    @Test
    fun `a stopped playback moves the resume point with no server event, and a reconnect reloads the rest`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = detailViewModel(h, Fixtures.auroraDrift.id)
        runCurrent()
        h.playback.play(PlaybackRequest(Fixtures.auroraDrift)).getOrThrow()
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
        val vm = shell.viewModel(shell.backStack.state.value.stack.last()) { detailViewModel(h, Fixtures.auroraDrift.id, it) }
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
        advanceTimeBy(1.seconds); runCurrent()

        h.fake.itemDelay = Duration.ZERO
        vm.onIntent(DetailIntent.Retry)
        runCurrent()
        assertEquals(Fixtures.auroraDrift.id, vm.state.value.item?.id)

        h.fake.items.remove(Fixtures.auroraDrift.id)
        advanceTimeBy(2.seconds); runCurrent()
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
        val echo = Episode(
            ItemId("ep-signal-2-1"), "Echo", indexNumber = 1, parentIndexNumber = 2,
            seriesId = series.id, seriesName = series.name, seasonId = season2.id,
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
