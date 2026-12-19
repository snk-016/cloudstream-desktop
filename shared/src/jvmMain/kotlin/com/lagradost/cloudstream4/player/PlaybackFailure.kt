// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.player

import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.cert.CertPathBuilderException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** No upstream messages, addresses or request details cross the UI boundary. */
enum class PlaybackFailure(val description: String) {
    TIMEOUT("The connection timed out."),
    CERTIFICATE("The server certificate could not be verified."),
    ACCESS("Access denied."),
    PROTECTED("Protected DASH playback is not supported."),
    HLS("The protected HLS playlist is invalid or uses unsupported features."),
    ENCRYPTION("Encrypted HLS and DRM are unsupported by secure playback."),
    SERVICE("The media service is temporarily unavailable. Try again later."),
    INTERRUPTED("Media delivery was interrupted repeatedly. Retry or choose another source."),
    STALLED("Playback stopped advancing. Retry or choose another source."),
    NETWORK("The network connection failed."),
    FORMAT("The media format is unsupported or unreadable."),
    UNKNOWN("Playback failed for an unknown reason.")
}

internal fun upstreamFailure(error: java.io.IOException): PlaybackFailure {
    val causes = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
    return when {
        // OkHttp reports a rejected peer identity after the TLS handshake separately.
        error is SSLPeerUnverifiedException -> PlaybackFailure.CERTIFICATE
        error is SSLHandshakeException && causes.any {
            it is CertificateException || it is CertPathBuilderException || it is CertPathValidatorException
        } -> PlaybackFailure.CERTIFICATE
        causes.any { it is SocketTimeoutException } -> PlaybackFailure.TIMEOUT
        error is SocketException -> PlaybackFailure.NETWORK
        else -> PlaybackFailure.UNKNOWN
    }
}
