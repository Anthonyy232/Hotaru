package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.ports.ClientInfo
import com.anthonyla.hotaru.presentation.settings.SettingsIntent
import com.anthonyla.hotaru.presentation.settings.SettingsViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import com.anthonyla.hotaru.testing.getOrThrow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private fun TestScope.settingsViewModel(h: ApplicationHarness) =
        SettingsViewModel(backgroundScope, h.settings, h.sessions, ClientInfo("Hotaru", "1.0"))

    @Test
    fun `a change reaches the store and a change made elsewhere is shown`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = settingsViewModel(h)
        vm.onIntent(SettingsIntent.Update { it.copy(maxStreamingBitrate = 40_000_000) })
        runCurrent()
        assertEquals(40_000_000, h.settings.settings.value.maxStreamingBitrate)

        h.settings.update { it.copy(maxStreamingBitrate = 80_000_000) }
        runCurrent()
        assertEquals(80_000_000, vm.state.value.settings.maxStreamingBitrate)
    }

    @Test
    fun `signing out ends the session and forgets the account only when asked`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = settingsViewModel(h)
        h.signedIn()
        runCurrent()
        assertEquals("Sign out and forget Quest?", vm.state.value.forgetPrompt)
        vm.onIntent(SettingsIntent.SignOut(forgetAccount = false))
        runCurrent()
        assertNull(h.sessions.active.value)
        assertNull(vm.state.value.account)
        assertEquals(1, h.accounts.size)
        assertEquals(1, h.secure.map.size)

        h.restoreSession().getOrThrow()
        vm.onIntent(SettingsIntent.SignOut(forgetAccount = true))
        runCurrent()
        assertNull(h.sessions.active.value)
        assertEquals(0, h.accounts.size)
        assertTrue(h.secure.map.isEmpty())
    }
}
