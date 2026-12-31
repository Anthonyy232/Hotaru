package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.failure
import com.anthonyla.hotaru.application.ports.QuickConnectState
import com.anthonyla.hotaru.application.success
import com.anthonyla.hotaru.domain.ServerId
import com.anthonyla.hotaru.presentation.connect.SignInIntent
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class SignInViewModelTest {
    @Test
    fun `sign in view model starts quick connect and signs in on approval`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val vm = signInViewModel(h, server)
        runCurrent()
        val s = vm.state.value
        assertEquals("123456", s.quickConnectCode?.code)
        assertEquals(2, s.users.size)
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        advanceTimeBy(5.seconds)
        runCurrent()
        assertEquals("Quest", h.sessions.active.value?.account?.name)
    }

    @Test
    fun `a refused quick connect reads as a failed sign-in`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = signInViewModel(h, h.server())
        runCurrent()
        h.fake.quickConnectState = AppError.Unauthorized.failure()
        advanceTimeBy(5.seconds)
        runCurrent()
        assertEquals("Sign-in failed. Check the name and password.", vm.state.value.error)
    }

    @Test
    fun `a change of server while the form is open blocks both authentication methods`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = signInViewModel(h, h.server())
        runCurrent()
        assertEquals("123456", vm.state.value.shownQuickConnectCode?.code)
        h.fake.id = ServerId("replacement")
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        advanceTimeBy(5.seconds)
        runCurrent()
        assertEquals(AppError.ServerChanged.userMessage(), vm.state.value.error)

        vm.onIntent(SignInIntent.UsernameChanged("Quest"))
        vm.onIntent(SignInIntent.PasswordChanged("quest"))
        vm.onIntent(SignInIntent.Submit)
        runCurrent()
        assertEquals(AppError.ServerChanged.userMessage(), vm.state.value.error)
        assertTrue(h.fake.validTokens.isEmpty())
        assertNull(h.sessions.active.value)
    }

    @Test
    fun `a saved user resumes with one tap, another goes to the password until tapped again`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.signOut(forgetAccount = false)
        val vm = signInViewModel(h, server)
        runCurrent()
        val (quest, guest) = vm.state.value.users

        vm.onIntent(SignInIntent.SelectUser(guest))
        runCurrent()
        assertNull(h.sessions.active.value)
        assertEquals(guest, vm.state.value.selectedUser)
        assertNull(vm.state.value.shownQuickConnectCode)
        vm.onIntent(SignInIntent.SelectUser(guest))
        assertNull(vm.state.value.selectedUser)

        vm.onIntent(SignInIntent.SelectUser(quest))
        runCurrent()
        assertEquals("Quest", h.sessions.active.value?.account?.name)
    }

    @Test
    fun `a quick connect code that can't be fetched shows why and can be asked for again`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val vm = signInViewModel(h, server)
        runCurrent()
        h.fake.isOffline = true
        vm.onIntent(SignInIntent.UseQuickConnect)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.error)
        assertTrue(vm.state.value.canUseQuickConnect)

        h.fake.isOffline = false
        vm.onIntent(SignInIntent.UseQuickConnect)
        runCurrent()
        assertNull(vm.state.value.error)
        assertEquals("123456", vm.state.value.shownQuickConnectCode?.code)
    }

    @Test
    fun `a server unreachable on opening says so, and retrying brings the users and quick connect`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        h.fake.isOffline = true
        val vm = signInViewModel(h, server)
        runCurrent()
        assertEquals(OFFLINE_MESSAGE, vm.state.value.loadError)
        assertTrue(vm.state.value.users.isEmpty())
        assertFalse(vm.state.value.canUseQuickConnect)

        h.fake.isOffline = false
        vm.onIntent(SignInIntent.Retry)
        runCurrent()
        assertNull(vm.state.value.loadError)
        assertEquals(2, vm.state.value.users.size)
        assertTrue(vm.state.value.canUseQuickConnect)
    }

    @Test
    fun `switching to password discards an approval exchange already in flight`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val release = CompletableDeferred<Unit>()
        h.fake.beforeQuickConnectResponse = { withContext(NonCancellable) { release.await() } }
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        val vm = signInViewModel(h, h.server())
        runCurrent()
        assertEquals("123456", vm.state.value.shownQuickConnectCode?.code)

        vm.onIntent(SignInIntent.UsePassword)
        release.complete(Unit)
        runCurrent()

        assertNull(vm.state.value.quickConnectCode)
        assertNull(h.sessions.active.value)
        assertTrue(h.secure.map.isEmpty())
    }

    @Test
    fun `cancelling after a quick connect token write leaves no account to restore`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val release = CompletableDeferred<Unit>()
        h.secure.afterWrite = { release.await() }
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        val vm = signInViewModel(h, server)
        runCurrent()
        assertEquals(1, h.secure.map.size)

        vm.onIntent(SignInIntent.UsePassword)
        release.complete(Unit)
        runCurrent()

        assertNull(h.sessions.active.value)
        assertTrue(h.secure.map.isEmpty())
        assertNull(h.openServer.lastUsed())
    }

    @Test
    fun `cancelling a replacement token preserves the previous sign-ins and startup order`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.signedIn()
        h.clock.advance(1.seconds)
        val guest = h.signIn(server, "Guest", "guest").getOrThrow().account
        h.signOut(forgetAccount = false)
        val saved = h.secure.map.toMap()
        h.clock.advance(1.seconds)
        val release = CompletableDeferred<Unit>()
        h.secure.afterWrite = { withContext(NonCancellable) { release.await() } }
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        val vm = signInViewModel(h, server)
        runCurrent()
        assertTrue(h.secure.map != saved)

        vm.onIntent(SignInIntent.UsePassword)
        release.complete(Unit)
        runCurrent()

        assertNull(h.sessions.active.value)
        assertEquals(saved, h.secure.map)
        assertEquals(listOf("Guest", "Quest"), h.accounts.observeAll().first().map { it.name })
        assertEquals(guest, h.restoreLastUsed().account)
    }

    @Test
    fun `selecting an unsaved user ends polling even if the old code is approved`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = signInViewModel(h, h.server())
        runCurrent()
        val guest = vm.state.value.users.last()
        vm.onIntent(SignInIntent.SelectUser(guest))
        h.fake.quickConnectState = QuickConnectState.Authorized.success()
        advanceTimeBy(6.seconds)

        assertNull(h.sessions.active.value)
        assertEquals(guest, vm.state.value.selectedUser)
    }

    @Test
    fun `replacing a code clears it immediately and expiry cannot reach the password form`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = signInViewModel(h, h.server())
        runCurrent()
        vm.onIntent(SignInIntent.UseQuickConnect)
        assertNull(vm.state.value.shownQuickConnectCode)
        runCurrent()
        vm.onIntent(SignInIntent.UsePassword)
        h.fake.quickConnectState = QuickConnectState.Expired.success()
        advanceTimeBy(6.seconds)

        assertNull(vm.state.value.error)
    }

    @Test
    fun `password path replaces quick connect`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val server = h.server()
        val vm = signInViewModel(h, server)
        runCurrent()
        vm.onIntent(SignInIntent.SelectUser(vm.state.value.users.first()))
        assertNull(vm.state.value.shownQuickConnectCode)
        assertTrue(vm.state.value.canUseQuickConnect)
        vm.onIntent(SignInIntent.UseQuickConnect)
        runCurrent()
        assertEquals("123456", vm.state.value.shownQuickConnectCode?.code)
        vm.onIntent(SignInIntent.UsePassword)
        vm.onIntent(SignInIntent.PasswordChanged("wrong"))
        vm.onIntent(SignInIntent.Submit)
        runCurrent()
        assertEquals("Sign-in failed. Check the name and password.", vm.state.value.error)
        vm.onIntent(SignInIntent.PasswordChanged("quest"))
        vm.onIntent(SignInIntent.Submit)
        runCurrent()
        assertEquals("Quest", h.sessions.active.value?.account?.name)
    }

    @Test
    fun `done with no username does nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = signInViewModel(h, h.server())
        runCurrent()
        vm.onIntent(SignInIntent.UsernameChanged(" "))
        vm.onIntent(SignInIntent.Submit)
        runCurrent()
        assertFalse(vm.state.value.isBusy)
        assertNull(vm.state.value.error)
    }
}
