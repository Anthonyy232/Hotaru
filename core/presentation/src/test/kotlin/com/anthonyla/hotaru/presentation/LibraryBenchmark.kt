package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.ports.ServerEvent
import com.anthonyla.hotaru.domain.ItemId
import com.anthonyla.hotaru.domain.Movie
import com.anthonyla.hotaru.domain.UserData
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryBenchmark {
    @Test
    fun replay() = runTest {
        val h = ApplicationHarness(backgroundScope)
        repeat(6000) {
            val movie = Movie(ItemId("movie-$it"), "Movie $it")
            h.fake.items[movie.id] = movie
            h.fake.parents[movie.id] = Fixtures.moviesView.id
        }
        h.signedIn()
        val vm = libraryViewViewModel(h, Fixtures.moviesView)
        runCurrent()
        scrollToEnd(vm)
        assertEquals(
            h.fake.parents.filterValues { it == Fixtures.moviesView.id }.keys,
            vm.state.value.items.map { it.id }.toSet(),
        )
        val bean = ManagementFactory.getThreadMXBean()
        val memory =
            (bean as? com.sun.management.ThreadMXBean)?.takeIf {
                it.isThreadAllocatedMemorySupported && it.isThreadAllocatedMemoryEnabled
            }
        val timer = bean.takeIf { it.isCurrentThreadCpuTimeSupported && it.isThreadCpuTimeEnabled }
        for (size in listOf(200, 1000)) {
            val events =
                listOf(true, false).map { played ->
                    ServerEvent.UserDataChanged(
                        (0 until size).associate { ItemId("movie-$it") to UserData(isPlayed = played) }
                    )
                }
            fun replayBatch(round: Int) {
                check(h.fake.events.tryEmit(events[round % 2]))
                runCurrent()
            }
            repeat(20, ::replayBatch)
            val times = LongArray(5000)
            var rounds = 0
            val allocated = memory?.currentThreadAllocatedBytes
            val cpu = timer?.currentThreadCpuTime
            val start = System.nanoTime()
            do {
                val before = System.nanoTime()
                replayBatch(rounds)
                times[rounds++] = System.nanoTime() - before
            } while (rounds < times.size && System.nanoTime() - start < 750_000_000L)
            val cpuNs = cpu?.let { (timer.currentThreadCpuTime - it) / rounds }
            val bytes = allocated?.let { (memory.currentThreadAllocatedBytes - it) / rounds }
            val median = times.copyOf(rounds).sorted()[rounds / 2]
            events.forEachIndexed { index, event ->
                replayBatch(index)
                assertEquals(
                    size,
                    vm.state.value.items.count { it.id in event.changes && it.userData == event.changes[it.id] },
                )
            }
            if (bytes != null) assertTrue(bytes in 1..512_000, "Allocated $bytes bytes per $size-item batch")
            println("$size median ns=$median mean CPU ns=$cpuNs allocated bytes=$bytes rounds=$rounds")
        }
    }
}
