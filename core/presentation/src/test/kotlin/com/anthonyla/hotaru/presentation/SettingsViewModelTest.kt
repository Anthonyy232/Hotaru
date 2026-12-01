package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.application.ports.ClientInfo
import com.anthonyla.hotaru.presentation.settings.SettingsIntent
import com.anthonyla.hotaru.presentation.settings.SettingsViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private fun TestScope.settingsViewModel(h: ApplicationHarness) =
        SettingsViewModel(backgroundScope, h.settings, h.sessions, ClientInfo("Hotaru", "1.0"))

    @Test
    fun `a change is saved and shown`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = settingsViewModel(h)
        vm.onIntent(SettingsIntent.Update { it.copy(maxStreamingBitrate = 40_000_000) })
        runCurrent()
        assertEquals(40_000_000, h.settings.settings.value.maxStreamingBitrate)
        assertEquals(40_000_000, vm.state.value.settings.maxStreamingBitrate)
    }

    @Test
    fun `sign out tapped twice signs out once`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        h.signedIn()
        val vm = settingsViewModel(h)
        vm.onIntent(SettingsIntent.SignOut(forget = true))
        vm.onIntent(SettingsIntent.SignOut(forget = true))
        runCurrent()
        assertNull(h.sessions.active.value)
    }

    @Test
    fun `sign out with no session left does nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = settingsViewModel(h)
        vm.onIntent(SettingsIntent.SignOut(forget = false))
        runCurrent()
    }
}
