package com.andrerinas.openheadunit.aap

/**
 * Rules for the cleartext part of the AAP handshake: the version exchange and the TLS records
 * that follow it on channel 0. Ported from upstream Open Headunit (68c2bbb5, 489df5de).
 *
 * A slow peer answers every version request it was sent, an abandoned handshake's included, and
 * the extra answers land in the TLS phase. The SSLEngine fails on them, so the reader skips them.
 */
object HandshakeMessagePolicy {
    /** [header] is the 6-byte AAP header: channel, flags, length (2), type (2). */
    fun isLateVersionResponse(header: ByteArray): Boolean =
        header.size >= 6 &&
            header[0] == 0.toByte() &&
            header[4] == 0.toByte() &&
            header[5] == 2.toByte()

    /**
     * TCP delivers a request or drops the link, so a resend there reaches the peer only as a
     * duplicate, and after one Android Auto's head unit server stops answering everyone.
     * USB can lose a request, so it keeps its retries.
     */
    fun versionRequests(isUsb: Boolean): Int = if (isUsb) 3 else 1
}
