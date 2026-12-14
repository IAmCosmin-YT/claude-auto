package com.claudeauto.net

import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * TLS to the PC companion is authenticated by pinning the SHA-256 fingerprint of its
 * self-signed certificate (received during pairing). Any other certificate is rejected, so the
 * connection cannot be intercepted even on public networks.
 */
object PinnedTls {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Trust manager that accepts exactly one certificate; [expected] empty = capture mode for pairing. */
    class PinningTrustManager(private val expected: String) : X509TrustManager {
        @Volatile var seenFingerprint: String = ""
            private set

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) {
            if (chain.isEmpty()) throw CertificateException("No server certificate")
            val fp = sha256Hex(chain[0].encoded)
            seenFingerprint = fp
            if (expected.isNotEmpty() && !fp.equals(expected, ignoreCase = true)) {
                throw CertificateException("Certificate does not match the paired PC")
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String?) =
            throw CertificateException("Client certificates are not used")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun client(fingerprint: String, readTimeoutSec: Long = 30): Pair<OkHttpClient, PinningTrustManager> {
        val tm = PinningTrustManager(fingerprint)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        val client = OkHttpClient.Builder()
            .sslSocketFactory(ctx.socketFactory, tm)
            // The certificate itself is pinned; the PC is reached by IP, so hostnames are not checked.
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
        return client to tm
    }

    /** "ABCD-EF01-2345-6789": the short form the PC shows, for manual comparison. */
    fun short(fp: String): String =
        fp.take(16).uppercase().chunked(4).joinToString("-")
}
