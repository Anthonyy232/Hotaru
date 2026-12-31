package com.anthonyla.hotaru.application

import app.cash.turbine.test
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.MediaItem
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class UserDataEventsTest {

    @Test
    fun `every change of a large update reaches a screen`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.userDataEvents.changes.test {
            val changes = (1..200).associate { ItemId("episode-$it") to UserData(isPlayed = true) }

            h.userDataEvents.publish(h.active, changes)

            assertEquals(changes, awaitItem())
        }
    }

    @Test
    fun `a screen reacting to a change reads no stale item`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val user = h.active.account.userId
        val movie = Movie(ItemId("movie"), "Movie")
        h.cache.put(h.fake.id, user, movie)
        var cachedOnChange: MediaItem? = movie
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            h.userDataEvents.changes.collect { cachedOnChange = h.cache.get(h.fake.id, user, movie.id) }
        }

        h.userDataEvents.publish(h.active, mapOf(movie.id to UserData(isPlayed = true)))

        assertNull(cachedOnChange)
    }

    @Test
    fun `a change for an account no longer signed in drops its cached item but reaches no screen`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val owner = h.active
        val movie = Movie(ItemId("movie"), "Movie")
        h.cache.put(h.fake.id, owner.account.userId, movie)
        h.userDataEvents.changes.test {
            h.signIn(server, "Guest", "guest").getOrThrow()
            runCurrent()

            h.userDataEvents.publish(owner, mapOf(movie.id to UserData(isPlayed = true)))
            runCurrent()

            expectNoEvents()
            assertNull(h.cache.get(h.fake.id, owner.account.userId, movie.id))
        }
    }
}
