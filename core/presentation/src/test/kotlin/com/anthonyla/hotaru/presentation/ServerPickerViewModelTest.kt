package com.anthonyla.hotaru.presentation

import com.anthonyla.hotaru.presentation.connect.ServerPickerIntent
import com.anthonyla.hotaru.presentation.connect.ServerPickerViewModel
import com.anthonyla.hotaru.testing.ApplicationHarness
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerPickerViewModelTest {
    @Test
    fun `done with no address does nothing`() = runTest {
        val h = ApplicationHarness(backgroundScope)
        val vm = ServerPickerViewModel(backgroundScope, h.servers, h.accounts, { emptyFlow() }, h.addServer, h.restoreSession, h.sessions)
        vm.onIntent(ServerPickerIntent.AddressChanged(" "))
        vm.onIntent(ServerPickerIntent.Connect)
        runCurrent()
        assertFalse(vm.state.value.busy)
        assertNull(vm.state.value.error)
    }
}
