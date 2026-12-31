package com.anthonyla.hotaru.infra.jellyfin

import com.anthonyla.hotaru.application.AppError
import com.anthonyla.hotaru.application.Outcome
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidContentException
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.exception.SecureConnectionException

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

    @Test
    fun `a rejected certificate is told apart from https sent to a plain http port`() = runTest {
        val untrusted =
            SSLHandshakeException("handshake failed").apply {
                initCause(CertificateException("Trust anchor for certification path not found."))
            }
        assertEquals(
            Outcome.Failure(AppError.UntrustedCertificate),
            sdk { throw SecureConnectionException("tls", untrusted) },
        )
        assertEquals(
            Outcome.Failure(AppError.UntrustedCertificate),
            sdk {
                throw SecureConnectionException("tls", SSLPeerUnverifiedException("Hostname jellyfin.lan not verified"))
            },
        )
        assertIs<AppError.Network>(
            assertIs<Outcome.Failure>(
                    sdk {
                        throw SecureConnectionException(
                            "tls",
                            SSLException("Unrecognized SSL message, plaintext connection?"),
                        )
                    }
                )
                .error
        )
    }

    @Test
    fun `a probe answered by something other than jellyfin says so, and a server error does not`() {
        assertEquals(AppError.NotJellyfin, probeError(InvalidStatusException(404)))
        assertEquals(AppError.NotJellyfin, probeError(InvalidStatusException(401)))
        assertEquals(AppError.NotJellyfin, probeError(InvalidContentException("not json")))
        assertEquals(AppError.Network("HTTP 503"), probeError(InvalidStatusException(503)))
    }
}
