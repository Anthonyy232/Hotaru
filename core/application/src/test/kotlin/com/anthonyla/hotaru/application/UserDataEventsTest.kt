package com.anthonyla.hotaru.application

import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.testing.ApplicationHarness
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class UserDataEventsTest {

    @Test
    fun `every change of a large update reaches a screen`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val received = mutableListOf<ItemId>()
        backgroundScope.launch { h.userDataEvents.changes.collect { (id, _) -> received += id } }
        runCurrent()
        val changes = (1..200).associate { ItemId("episode-$it") to UserData(isPlayed = true) }

        h.userDataEvents.publish(h.fake.id, changes)
        runCurrent()

        assertEquals(changes.keys.toList(), received)
    }
}
