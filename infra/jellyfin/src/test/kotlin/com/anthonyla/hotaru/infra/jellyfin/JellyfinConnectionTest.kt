package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JellyfinConnectionTest {
    @Test
    fun `a payload that breaks the server contract becomes a network error`() = runTest {
        assertEquals(Outcome.Failure(AppError.Network("missing")), sdk { throw IllegalStateException("missing") })
        assertEquals(Outcome.Failure(AppError.Network("bad id")), sdk { throw IllegalArgumentException("bad id") })
    }

    @Test
    fun `cancellation is not turned into an error`() = runTest {
        assertFailsWith<CancellationException> { sdk { throw CancellationException("cancelled") } }
    }

    @Test
    fun `a 401 is unauthorized, which ends the session`() = runTest {
        assertEquals(Outcome.Failure(AppError.Unauthorized), sdk { throw InvalidStatusException(401) })
    }
}
