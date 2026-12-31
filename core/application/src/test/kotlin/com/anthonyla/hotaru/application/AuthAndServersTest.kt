package com.anthonyla.hotaru.application

import app.cash.turbine.test
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.application.servers.Opened
import com.anthonyla.hotaru.application.session.SessionEvent
import com.anthonyla.hotaru.domain.Account
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.domain.ServerVersion
import com.anthonyla.hotaru.domain.Session
import com.anthonyla.hotaru.domain.UserId
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.Fixtures
import com.anthonyla.hotaru.testing.getOrThrow
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class AuthAndServersTest {

    @Test
    fun `interrupted activation after the database reset cannot restore a legacy token`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val session = h.connections.publicServer(server.baseUrl).authenticateByName("Quest", "quest").getOrThrow()
        val account = session.account
        h.secure.write("token:${server.id.value}:${account.userId.value}", session.accessToken)
        h.accounts.upsert(account, h.clock.now())

        assertEquals(Outcome.Failure(AppError.Unauthorized), h.restoreSession(server.id, account.userId))
        assertNull(h.sessions.active.value)
    }

    @Test
    fun `a sign-in becomes active only after settings are ready`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val ready = CompletableDeferred<Unit>()
        h.settings.beforeLoad = { ready.await() }
        h.sessions.events.test {
            assertNull(awaitItem())
            val signIn = launch { h.signedIn() }
            runCurrent()
            assertNull(h.sessions.active.value)
            expectNoEvents()
            ready.complete(Unit)
            signIn.join()
            assertNotNull(h.sessions.active.value)
            assertIs<SessionEvent.SignedIn>(awaitItem())
        }
    }

    @Test
    fun `adding rejects servers older than 12`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.fake.version = ServerVersion(10, 11, 11)
        val error = assertIs<Outcome.Failure>(h.addServer("http://fake")).error
        assertIs<AppError.ServerIncompatible>(error)
        assertEquals(ServerVersion(10, 11, 11), error.found)
    }

    @Test
    fun `adding reports an unreachable server as a network error`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        assertIs<AppError.Network>(assertIs<Outcome.Failure>(h.addServer("nowhere.local")).error)
    }

    @Test
    fun `adding takes the first candidate that answers`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.connections.candidates = { listOf("http://nowhere:8096", "https://fake/", "http://fake:8096") }

        val server = h.addServer("fake").getOrThrow().server

        assertEquals("https://fake", server.baseUrl)
        assertEquals(listOf(server), h.servers.observeAll().first())
    }

    @Test
    fun `adding asks every candidate at once and keeps the most preferred that answers`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.connections.candidates = { listOf("https://fake", "http://nowhere:8096", "http://fake:8096") }
        h.fake.probeDelay = { if (it == "http://fake:8096") 1.seconds else 6.seconds }

        assertEquals("https://fake", h.addServer("fake").getOrThrow().server.baseUrl)
        assertEquals(6.seconds.inWholeMilliseconds, currentTime)
    }

    @Test
    fun `adding an address where nothing answers takes one connect timeout, not one per candidate`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.connections.candidates = { listOf("https://nowhere", "http://nowhere", "http://nowhere:8096") }
        h.fake.probeDelay = { 6.seconds }

        assertIs<AppError.Network>(assertIs<Outcome.Failure>(h.addServer("nowhere")).error)
        assertEquals(6.seconds.inWholeMilliseconds, currentTime)
    }

    @Test
    fun `adding reports what the most telling candidate found, not the last one`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.connections.candidates = { listOf("https://box", "http://box", "http://box:8096") }
        h.fake.probeError = {
            if (it == "https://box") AppError.UntrustedCertificate
            else if (it == "http://box") AppError.NotJellyfin else AppError.Network("refused")
        }
        assertEquals(AppError.UntrustedCertificate, assertIs<Outcome.Failure>(h.addServer("box")).error)

        h.fake.probeError = { if (it == "http://box") AppError.NotJellyfin else AppError.Network("refused") }
        assertEquals(AppError.NotJellyfin, assertIs<Outcome.Failure>(h.addServer("box")).error)
    }

    @Test
    fun `a server found at another address moves there only once its saved address stops answering as it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        assertEquals(server, h.openServer(server) { "http://fake-moved:8096" }.server)

        h.fake.probeError = { if (it == "http://fake-moved:8096") null else AppError.Network("no route to host") }
        assertEquals(server, h.openServer(server) { "http://fake-elsewhere:8096" }.server)

        val moved = h.openServer(server) { "http://fake-moved:8096/" }.server
        assertEquals(server.copy(baseUrl = "http://fake-moved:8096", lastSeen = moved.lastSeen), moved)
        assertEquals(listOf(moved), h.servers.observeAll().first())
    }

    @Test
    fun `a saved address that still answers is the only one probed`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val probed = mutableListOf<String>()
        h.fake.probeError = {
            probed += it
            null
        }
        assertEquals(server, h.openServer(server) { "http://fake-moved:8096" }.server)
        assertEquals(listOf(server.baseUrl), probed)
    }

    @Test
    fun `a saved https address gives way to plain http only once it answers as something else`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.addServer("https://fake").getOrThrow().server

        h.fake.probeError = { if (it == "http://fake-moved:8096") null else AppError.Network("timed out") }
        assertEquals(server, h.openServer(server) { "http://fake-moved:8096" }.server)
        assertEquals(server, h.addServer("http://fake-moved:8096").getOrThrow().server)

        h.fake.probeError = { if (it == "http://fake-moved:8096") null else AppError.NotJellyfin }
        assertEquals("http://fake-moved:8096", h.openServer(server) { "http://fake-moved:8096" }.server.baseUrl)
    }

    @Test
    fun `a server found nowhere else opens offline at its saved address without waiting for it to answer`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        h.fake.probeDelay = { 6.seconds }
        h.fake.probeError = { AppError.Network("timed out") }

        assertEquals(server.baseUrl, h.restoreLastUsed().server.baseUrl)
        assertEquals(0, currentTime)
        h.signOut(forgetAccount = false)
        assertIs<Opened.SignedIn>(h.openServer(server) { null })
        assertEquals(0, currentTime)
    }

    @Test
    fun `a different server at the saved address cannot use or invalidate the saved sign-in`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val account = h.active.account
        h.signOut(forgetAccount = false)
        h.connections.authenticatedAddresses.clear()
        h.fake.id = ServerId("replacement")

        assertEquals(Opened.Failed(server, AppError.ServerChanged), h.openServer.lastUsed())
        assertEquals(Opened.Failed(server, AppError.ServerChanged), h.openServer(server) { "http://nowhere" })
        assertNull(h.sessions.active.value)
        assertTrue(h.connections.authenticatedAddresses.isEmpty())

        h.fake.id = server.id
        assertEquals(account, h.restoreLastUsed().account)
    }

    @Test
    fun `a missing token cannot open sign-in on a replacement even with an invalid hint`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        h.secure.map.clear()
        h.fake.id = ServerId("replacement")

        assertEquals(Opened.Failed(server, AppError.ServerChanged), h.openServer(server) { "http://nowhere" })
        assertNull(h.sessions.active.value)
    }

    @Test
    fun `a pending identity check allows local access without connecting Home or realtime to a replacement`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            val server = h.signedIn()
            h.signOut(forgetAccount = false)
            h.connections.authenticatedAddresses.clear()
            h.fake.probeDelay = { 2.seconds }
            h.fake.id = ServerId("replacement")

            val local = h.restoreLastUsed()
            runCurrent()
            assertEquals(0, currentTime)
            assertEquals(local, h.sessions.active.value)
            assertTrue(local.connection.playback.mediaRequestHeaders().isEmpty())
            advanceTimeBy(2.seconds)
            runCurrent()

            assertEquals(SessionEvent.ServerChanged(server), h.sessions.events.value)
            assertNull(h.sessions.active.value)
            assertTrue(h.connections.authenticatedAddresses.isEmpty())
            assertEquals(1, h.secure.map.size)
        }

    @Test
    fun `an offline restore verifies the server when a library request retries`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.signOut(forgetAccount = false)
        h.connections.authenticatedAddresses.clear()
        h.fake.isOffline = true
        val local = h.restoreLastUsed()
        runCurrent()
        assertTrue(h.connections.authenticatedAddresses.isEmpty())

        h.fake.isOffline = false
        assertEquals(Fixtures.views, local.connection.library.views().getOrThrow())
        runCurrent()
        assertEquals(1, h.fake.events.subscriptionCount.value)
    }

    @Test
    fun `signing out during offline recovery stops probing the old server`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.signOut(forgetAccount = false)
        h.fake.isOffline = true
        h.restoreLastUsed()
        runCurrent()
        h.signOut(forgetAccount = false)
        h.fake.isOffline = false
        val probes = mutableListOf<String>()
        h.fake.probeError = {
            probes += it
            null
        }
        advanceTimeBy(60.seconds)

        assertTrue(probes.isEmpty())
        assertEquals(0, h.fake.events.subscriptionCount.value)
    }

    @Test
    fun `removing a reassigned server forgets locally without sending logout to its replacement`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.connections.authenticatedAddresses.clear()
        h.fake.id = ServerId("replacement")

        h.sessions.removeServer(server)

        assertTrue(h.connections.authenticatedAddresses.isEmpty())
        assertTrue(h.secure.map.isEmpty())
    }

    @Test
    fun `adding an address with no candidate is a bad address`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.connections.candidates = { emptyList() }
        assertEquals(AppError.BadAddress, assertIs<Outcome.Failure>(h.addServer("fake")).error)
    }

    @Test
    fun `password sign in stores the token per user and activates the session`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val active = assertNotNull(h.sessions.active.value)
        assertEquals("Quest", active.account.name)
        assertEquals(server.id, active.server.id)
        assertEquals(1, h.secure.map.size)
        assertEquals(1, h.accounts.size)
    }

    @Test
    fun `switching user keeps the token, forgetting the account revokes it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.signOut(forgetAccount = false)
        assertEquals(1, h.fake.validTokens.size)
        h.restoreLastUsed()
        h.signOut(forgetAccount = true)
        assertTrue(h.fake.validTokens.isEmpty())
    }

    @Test
    fun `a second sign-out of an ended session leaves the next one alone`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val ended = h.active
        h.sessions.signOut(ended, forgetAccount = true)
        val next = h.signIn(server, "Quest", "quest").getOrThrow()

        h.sessions.signOut(ended, forgetAccount = true)

        assertEquals(next, h.sessions.active.value)
        assertEquals(1, h.fake.validTokens.size)
        assertEquals(1, h.secure.map.size)
    }

    @Test
    fun `picking a user of a server restores that user's own token`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val quest = h.active.account
        val questToken = h.secure.map.values.single()
        h.signIn(server, "Guest", "guest").getOrThrow()
        h.signOut(forgetAccount = false)

        h.restoreSession(server.id, quest.userId).getOrThrow()

        assertEquals(quest, h.active.account)
        assertContains(h.active.connection.playback.mediaRequestHeaders().getValue("Authorization"), questToken)
    }

    @Test
    fun `restoring at launch picks the account used last, signed in or picked`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val quest = h.active.account
        h.clock.advance(1.minutes)
        h.signIn(server, "Guest", "guest").getOrThrow()
        h.signOut(forgetAccount = false)
        assertEquals("Guest", h.restoreLastUsed().account.name)

        h.clock.advance(1.minutes)
        h.restoreSession(server.id, quest.userId).getOrThrow()
        h.signOut(forgetAccount = false)
        assertEquals(quest, h.restoreLastUsed().account)
    }

    @Test
    fun `quick connect polls through network failures until approved`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val code = h.connections.publicServer(server.baseUrl).quickConnectInitiate().getOrThrow()
        var outcome: Outcome<*>? = null
        val job = launch { outcome = h.quickConnect(server, code) }
        advanceTimeBy(12.seconds)
        h.fake.isOffline = true
        advanceTimeBy(12.seconds)
        assertNull(outcome)
        h.fake.isOffline = false
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        advanceTimeBy(5.seconds)
        job.join()
        assertIs<Outcome.Success<*>>(outcome)
        assertNotNull(h.sessions.active.value)
    }

    @Test
    fun `quick connect ends when the server expires the code or fails it for another reason`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val code = h.connections.publicServer(server.baseUrl).quickConnectInitiate().getOrThrow()

        h.fake.quickConnectState = QuickConnectState.Expired.success()
        assertEquals(
            AppError.QuickConnectExpired,
            assertIs<Outcome.Failure>(withTimeout(1.minutes) { h.quickConnect(server, code) }).error,
        )

        h.fake.quickConnectState = AppError.Forbidden.failure()
        assertEquals(
            AppError.Forbidden,
            assertIs<Outcome.Failure>(withTimeout(1.minutes) { h.quickConnect(server, code) }).error,
        )
        assertNull(h.sessions.active.value)
    }

    @Test
    fun `restore session validates the token and survives offline`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.signOut(forgetAccount = false)
        assertNull(h.sessions.active.value)

        h.restoreLastUsed()
        assertNotNull(h.sessions.active.value)

        h.signOut(forgetAccount = false)
        h.fake.isOffline = true
        h.restoreLastUsed()
        h.fake.isOffline = false

        h.fake.validTokens.clear()
        h.signOut(forgetAccount = false)
        assertIs<Opened.NeedsSignIn>(h.openServer.lastUsed())
        assertIs<SessionEvent.Unauthorized>(h.sessions.events.value)
        assertTrue(h.secure.map.isEmpty())
    }

    @Test
    fun `startup restores the most recent account without waiting for discovery`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        h.clock.advance(1.minutes)
        val guest = h.signIn(server, "Guest", "guest").getOrThrow()
        h.signOut(forgetAccount = false)

        assertEquals(guest.account, h.restoreLastUsed().account)
        assertEquals(0, currentTime)
    }

    @Test
    fun `a successful restore response cannot bring back a forgotten account`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        h.signOut(forgetAccount = false)
        val release = CompletableDeferred<Unit>()
        val responded = CompletableDeferred<Unit>()
        h.fake.beforeCurrentUserResponse = {
            responded.complete(Unit)
            release.await()
        }
        val restore = launch { h.openServer.lastUsed() }
        responded.await()
        h.signOut(forgetAccount = true)
        release.complete(Unit)
        restore.join()

        assertTrue(h.accounts.observeAll().first().isEmpty())
        assertNull(h.openServer.lastUsed())
    }

    @Test
    fun `a successful restore response cannot displace a later login at startup`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        val release = CompletableDeferred<Unit>()
        val responded = CompletableDeferred<Unit>()
        h.fake.beforeCurrentUserResponse = {
            responded.complete(Unit)
            release.await()
        }
        val restore = launch { h.openServer.lastUsed() }
        responded.await()
        h.clock.advance(1.minutes)
        val guest = h.signIn(server, "Guest", "guest").getOrThrow()
        h.clock.advance(1.minutes)
        release.complete(Unit)
        restore.join()

        assertEquals(guest.account, h.accounts.lastUsed())
    }

    @Test
    fun `a restore whose screen is cancelled on activation still records the account as used last`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val quest = h.active.account
        h.clock.advance(1.minutes)
        h.signIn(server, "Guest", "guest").getOrThrow()
        h.signOut(forgetAccount = false)
        h.clock.advance(1.minutes)
        val restore = launch(start = CoroutineStart.LAZY) { h.restoreSession(server.id, quest.userId) }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            h.sessions.events.first { it is SessionEvent.SignedIn }
            restore.cancel()
        }

        restore.start()
        runCurrent()

        assertTrue(restore.isCancelled)
        assertEquals(quest, h.accounts.lastUsed())
    }

    @Test
    fun `a 401 mid-session ends it, but not a newer session that replaced it`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val stale = assertNotNull(h.sessions.active.value)
        val staleToken = h.secure.map.values.single()
        h.signIn(server, "Quest", "quest").getOrThrow()
        h.fake.validTokens.remove(staleToken)
        assertIs<AppError.Unauthorized>(assertIs<Outcome.Failure>(stale.connection.library.views()).error)
        assertNotNull(h.sessions.active.value)

        h.fake.validTokens.clear()
        assertIs<AppError.Unauthorized>(assertIs<Outcome.Failure>(h.loadHome()).error)
        assertNull(h.sessions.active.value)
        assertIs<SessionEvent.Unauthorized>(h.sessions.events.value)
    }

    @Test
    fun `forgetting an offline account clears its local session, token and cached items`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val account = checkNotNull(h.sessions.active.value).account
        h.cache.put(server.id, account.userId, Fixtures.auroraDrift)
        h.fake.isOffline = true
        h.signOut(forgetAccount = true)
        assertNull(h.sessions.active.value)
        assertTrue(h.secure.map.isEmpty())
        assertEquals(0, h.accounts.size)
        assertNull(h.cache.get(server.id, account.userId, Fixtures.auroraDrift.id))
    }

    @Test
    fun `forgetting an account finishes revocation after its screen is cancelled`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val signOut = launch(start = CoroutineStart.LAZY) { h.signOut(forgetAccount = true) }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            h.sessions.events.first { it is SessionEvent.SignedOut }
            signOut.cancel()
        }

        signOut.start()
        runCurrent()

        assertTrue(signOut.isCancelled)
        assertTrue(h.fake.validTokens.isEmpty())
        assertTrue(h.secure.map.isEmpty())
        assertEquals(0, h.accounts.size)
    }

    @Test
    fun `removing a server forgets its accounts, tokens and cached items and leaves another server's alone`() =
        runTest {
            val h = ApplicationHarness(backgroundScope)
            val server = h.signedIn()
            val gone = checkNotNull(h.sessions.active.value).account
            h.signIn(server, "Guest", "guest").getOrThrow()
            val other = server.copy(id = ServerId("other"))
            val kept = Account(other.id, UserId("user-quest"), "Quest")
            h.fake.validTokens += "kept-token"
            h.sessions.activate(other, Session(kept, "kept-token"))
            val item = Fixtures.auroraDrift
            h.cache.put(server.id, gone.userId, item)
            h.cache.put(other.id, kept.userId, item)

            h.sessions.removeServer(server)

            assertEquals(listOf(other.id), h.servers.observeAll().first().map { it.id })
            assertEquals(listOf(kept), h.accounts.observeAll().first())
            assertEquals(listOf("kept-token"), h.secure.map.values.toList())
            assertEquals(setOf("kept-token"), h.fake.validTokens)
            assertNull(h.cache.get(server.id, gone.userId, item.id))
            assertNotNull(h.cache.get(other.id, kept.userId, item.id))
            assertEquals(kept, h.sessions.active.value?.account)
        }

    @Test
    fun `removing a server finishes revocation after its screen is cancelled`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        val remove = launch(start = CoroutineStart.LAZY) { h.sessions.removeServer(server) }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            h.sessions.events.first { it is SessionEvent.SignedOut }
            remove.cancel()
        }

        remove.start()
        runCurrent()

        assertTrue(remove.isCancelled)
        assertTrue(h.fake.validTokens.isEmpty())
    }

    @Test
    fun `removing an unreachable server still forgets it locally`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.fake.isOffline = true

        h.sessions.removeServer(server)

        assertTrue(h.servers.observeAll().first().isEmpty())
        assertEquals(0, h.accounts.size)
        assertTrue(h.secure.map.isEmpty())
    }

    @Test
    fun `removing the server of the active session ends it and leaves nothing to restore`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()

        h.sessions.removeServer(server)

        assertNull(h.sessions.active.value)
        assertEquals(SessionEvent.SignedOut(server, isAccountForgotten = true), h.sessions.events.value)
        assertNull(h.openServer.lastUsed())
    }

    @Test
    fun `an account stored without its server leaves nothing to restore`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.accounts.upsert(Account(ServerId("gone"), UserId("user-quest"), "Quest"), h.clock.now())

        assertNull(h.openServer.lastUsed())
    }
}
