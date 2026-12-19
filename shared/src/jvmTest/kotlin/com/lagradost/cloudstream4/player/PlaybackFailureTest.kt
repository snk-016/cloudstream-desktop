package com.lagradost.cloudstream4.player

import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertPathBuilderException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.*

class PlaybackFailureTest {
    @Test fun strictTransportEvidence() {
        val peer = javax.net.ssl.SSLPeerUnverifiedException("untrusted text")
        assertEquals(PlaybackFailure.CERTIFICATE, upstreamFailure(peer))
        assertEquals(PlaybackFailure.UNKNOWN, upstreamFailure(java.io.IOException(peer.message)))
        val tls = SSLHandshakeException("untrusted text")
        assertEquals(PlaybackFailure.UNKNOWN, upstreamFailure(tls))
        tls.initCause(CertPathBuilderException())
        assertEquals(PlaybackFailure.CERTIFICATE, upstreamFailure(tls))
        assertEquals(PlaybackFailure.TIMEOUT, upstreamFailure(SocketTimeoutException()))
        assertEquals(PlaybackFailure.NETWORK, upstreamFailure(SocketException()))
        assertEquals(PlaybackFailure.UNKNOWN, upstreamFailure(java.io.IOException("403 Forbidden")))
        assertTrue(PlaybackFailure.entries.none { "untrusted text" in it.description })
    }
}
