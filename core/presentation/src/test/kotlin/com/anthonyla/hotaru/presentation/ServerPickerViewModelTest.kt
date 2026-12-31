package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.ports.DiscoveredServer
import com.anthonyla.hotaru.application.ports.NetworkDiscovery
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.presentation.connect.ServerPickerIntent
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ServerPickerViewModelTest {
    @Test
    fun `done with no address does nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = serverPickerViewModel(h)
        vm.onIntent(ServerPickerIntent.AddressChanged(" "))
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        assertFalse(vm.state.value.isBusy)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `connecting says why it failed, then opens the server's sign-in once however often it is tapped`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = serverPickerViewModel(h)
        val effects = effectsOf(vm)
        vm.onIntent(ServerPickerIntent.AddressChanged("fake"))
        h.fake.isOffline = true
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        assertEquals(
            "No Jellyfin server answers at that address. Check it, and that the server is running.",
            vm.state.value.error,
        )
        assertFalse(vm.state.value.isBusy)

        h.fake.isOffline = false
        vm.onIntent(ServerPickerIntent.Connect)
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(listOf<ScreenEffect>(ScreenEffect.SignIn(vm.state.value.servers.single())), effects)
    }

    @Test
    fun `a connect that is taking long can be cancelled`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.fake.probeDelay = { 6.seconds }
        val vm = serverPickerViewModel(h)
        val effects = effectsOf(vm)
        vm.onIntent(ServerPickerIntent.AddressChanged("fake"))
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        assertTrue(vm.state.value.isBusy)

        vm.onIntent(ServerPickerIntent.CancelConnect)
        advanceTimeBy(10.seconds)
        runCurrent()
        assertFalse(vm.state.value.isBusy)
        assertNull(vm.state.value.error)
        assertTrue(effects.isEmpty())
        assertTrue(vm.state.value.servers.isEmpty())
    }

    @Test
    fun `a connect started again right after a cancel stays busy until the new one ends`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.fake.probeDelay = { 6.seconds }
        val vm = serverPickerViewModel(h)
        val effects = effectsOf(vm)
        vm.onIntent(ServerPickerIntent.AddressChanged("fake"))
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()

        vm.onIntent(ServerPickerIntent.CancelConnect)
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        assertTrue(vm.state.value.isBusy)

        advanceTimeBy(7.seconds)
        runCurrent()
        assertFalse(vm.state.value.isBusy)
        assertEquals(listOf<ScreenEffect>(ScreenEffect.SignIn(vm.state.value.servers.single())), effects)
    }

    @Test
    fun `picking a server while one connects is ignored`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val saved = h.server()
        val vm = serverPickerViewModel(h)
        val effects = effectsOf(vm)
        vm.onIntent(ServerPickerIntent.AddressChanged("fake"))
        vm.onIntent(ServerPickerIntent.Connect)
        vm.onIntent(ServerPickerIntent.Pick(saved))
        runCurrent()
        assertEquals(listOf<ScreenEffect>(ScreenEffect.SignIn(saved)), effects)
    }

    @Test
    fun `the picker shows and restores the last account used on the chosen server`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val quest = h.active.account
        h.clock.advance(1.seconds)
        h.signIn(server, "Guest", "guest").getOrThrow()
        val guest = h.active.account
        h.signOut(forgetAccount = false)
        h.clock.advance(1.seconds)
        h.accounts.upsert(quest.copy(serverId = ServerId("other")), h.clock.now())

        val vm = serverPickerViewModel(h)
        runCurrent()
        assertEquals(guest, vm.state.value.lastAccountFor(server))
        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertEquals(guest, h.sessions.active.value?.account)
    }

    @Test
    fun `picking a server resumes its saved account and asks to sign in when the token is rejected`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        val vm = serverPickerViewModel(h)
        val effects = effectsOf(vm)
        runCurrent()
        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertEquals("Quest", h.sessions.active.value?.account?.name)
        assertTrue(effects.isEmpty())

        h.signOut(forgetAccount = false)
        h.fake.validTokens.clear()
        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertNull(h.sessions.active.value)
        assertEquals(listOf<ScreenEffect>(ScreenEffect.SignIn(server)), effects)
    }

    @Test
    fun `a forgotten account leaves a saved server that must match before sign-in`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = true)
        h.fake.id = ServerId("replacement")
        val vm = serverPickerViewModel(h)
        val effects = effectsOf(vm)

        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertTrue(effects.isEmpty())
        assertEquals(AppError.ServerChanged.userMessage(), vm.state.value.error)
        assertEquals(server, vm.state.value.servers.single())

        h.fake.id = server.id
        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals(listOf<ScreenEffect>(ScreenEffect.SignIn(server)), effects)
    }

    @Test
    fun `picking a saved server that discovery found at a new address moves it there and resumes`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        h.fake.probeError = { if (it == server.baseUrl) AppError.Network("no route to host") else null }
        val vm =
            serverPickerViewModel(
                h,
                NetworkDiscovery { flowOf(DiscoveredServer(server.id.value, server.name, "http://fake-moved:8096")) },
            )
        val effects = effectsOf(vm)
        runCurrent()

        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertEquals("http://fake-moved:8096", h.sessions.active.value?.server?.baseUrl)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun `adding a saved server at its new address moves it there once the old one stops answering, and resumes its account`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            val server = h.signedIn()
            h.signOut(forgetAccount = false)
            h.fake.probeError = { if (it == server.baseUrl) AppError.Network("no route to host") else null }
            val vm = serverPickerViewModel(h)
            val effects = effectsOf(vm)
            runCurrent()

            vm.onIntent(ServerPickerIntent.AddressChanged("http://fake-moved:8096"))
            vm.onIntent(ServerPickerIntent.Connect)
            runCurrent()
            assertEquals("http://fake-moved:8096", h.sessions.active.value?.server?.baseUrl)
            assertEquals(listOf("http://fake-moved:8096"), vm.state.value.servers.map { it.baseUrl })
            assertTrue(effects.isEmpty())
        }

    @Test
    fun `a working saved server opens while the picker keeps discovering others`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val release = CompletableDeferred<Unit>()
        val other = DiscoveredServer("den", "Den", "http://10.0.0.2:8096")
        val vm =
            serverPickerViewModel(
                h,
                NetworkDiscovery {
                    flow {
                        release.await()
                        emit(other)
                    }
                },
            )
        val effects = effectsOf(vm)
        runCurrent()

        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertEquals(listOf<ScreenEffect>(ScreenEffect.SignIn(server)), effects)
        assertFalse(vm.state.value.isBusy)
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(other), vm.state.value.unsaved)
    }

    @Test
    fun `cancelling a pick ignores a later address from the running scan`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val release = CompletableDeferred<Unit>()
        h.fake.probeError = { if (it == server.baseUrl) AppError.Network("offline") else null }
        val moved = DiscoveredServer(server.id.value, server.name, "http://fake-moved:8096")
        val vm =
            serverPickerViewModel(
                h,
                NetworkDiscovery {
                    flow {
                        release.await()
                        emit(moved)
                    }
                },
            )
        val effects = effectsOf(vm)
        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertTrue(vm.state.value.isBusy)
        vm.onIntent(ServerPickerIntent.CancelConnect)
        release.complete(Unit)
        runCurrent()
        assertTrue(effects.isEmpty())
        assertEquals(listOf(server), vm.state.value.servers)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `picking a saved server before discovery found it still finds it at its new address`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        h.fake.probeError = { if (it == server.baseUrl) AppError.Network("no route to host") else null }
        val moved = DiscoveredServer(server.id.value, server.name, "http://fake-moved:8096")
        val release = CompletableDeferred<Unit>()
        var scans = 0
        val vm =
            serverPickerViewModel(
                h,
                NetworkDiscovery {
                    flow {
                        scans++
                        release.await()
                        emit(moved)
                    }
                },
            )
        val effects = effectsOf(vm)
        runCurrent()

        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(1, scans)
        assertEquals("http://fake-moved:8096", h.sessions.active.value?.server?.baseUrl)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun `looking up a missing saved server keeps earlier discoveries until an explicit rescan`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val den = DiscoveredServer("den", "Den", "http://10.0.0.2:8096")
        val moved = DiscoveredServer(server.id.value, server.name, "http://fake-moved:8096")
        var answers = listOf(den)
        val vm = serverPickerViewModel(h, NetworkDiscovery { answers.asFlow() })
        val effects = effectsOf(vm)
        runCurrent()

        answers = listOf(moved)
        h.fake.probeError = { if (it == server.baseUrl) AppError.Network("offline") else null }
        vm.onIntent(ServerPickerIntent.Pick(server))
        runCurrent()
        assertEquals(moved.address, (effects.single() as ScreenEffect.SignIn).server.baseUrl)
        assertEquals(listOf(den), vm.state.value.unsaved)

        vm.onIntent(ServerPickerIntent.Discover)
        runCurrent()
        assertTrue(vm.state.value.unsaved.isEmpty())
    }

    @Test
    fun `the network can be searched again for servers that were not found`() = runTest {
        val den = DiscoveredServer("den", "Den", "http://10.0.0.2:8096")
        var answers = emptyList<DiscoveredServer>()
        val vm = serverPickerViewModel(ApplicationHarness(backgroundScope), NetworkDiscovery { answers.asFlow() })
        runCurrent()
        assertTrue(vm.state.value.discovered.isEmpty())
        assertFalse(vm.state.value.isDiscovering)

        answers = listOf(den)
        vm.onIntent(ServerPickerIntent.Discover)
        runCurrent()
        assertEquals(listOf(den), vm.state.value.discovered)
    }

    @Test
    fun `a server that answers discovery twice is listed once`() = runTest {
        val den = DiscoveredServer("den", "Den", "http://10.0.0.2:8096")
        val attic = DiscoveredServer("attic", "Attic", "http://10.0.0.3:8096")
        val vm =
            serverPickerViewModel(
                ApplicationHarness(backgroundScope),
                NetworkDiscovery { flowOf(den, attic, den.copy(address = "http://den.local:8096")) },
            )
        runCurrent()
        assertEquals(listOf(den, attic), vm.state.value.discovered)
    }

    @Test
    fun `a saved server found on the network is not offered again`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val saved = h.server()
        val den = DiscoveredServer("den", "Den", "http://10.0.0.2:8096")
        val vm =
            serverPickerViewModel(
                h,
                NetworkDiscovery { flowOf(DiscoveredServer(saved.id.value, saved.name, "http://10.0.0.9:8096"), den) },
            )
        runCurrent()
        assertEquals(listOf(den), vm.state.value.unsaved)
    }
}
